@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Durable SQLite store for Gemini AI Live Help Chat conversations, messages, unsent drafts,
 * rate limiting, and tooltip preferences.
 *
 * Scoped strictly per authenticated user ID (`user_id`), bounded in history size,
 * and supports idempotent retries via stable `message_id` and `request_id`.
 */
class GeminiHelpChatStore private constructor(appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "strictrecords_gemini_help.db"
        private const val DB_VERSION = 3
        private const val PREFS_NAME = "strictrecords_gemini_help_prefs"
        private const val KEY_TOOLTIP_DISMISSED = "floating_tooltip_dismissed"
        private const val KEY_ACTIVE_CONVERSATION_PREFIX = "active_conv_"
        private const val MAX_MESSAGES_PER_CONVERSATION = 200
        private const val MAX_CONVERSATIONS_PER_USER = 40
        private const val MAX_INPUT_LENGTH = 2000

        @Volatile
        private var instance: GeminiHelpChatStore? = null

        fun getInstance(context: Context): GeminiHelpChatStore {
            return instance ?: synchronized(this) {
                instance ?: GeminiHelpChatStore(context.applicationContext).also { instance = it }
            }
        }

        internal fun resetForTesting() {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
            }
        }

        fun sanitizeUserInput(raw: String): String {
            val cleaned = buildString {
                for (ch in raw) {
                    if (ch == '\n' || ch == '\t' || !Character.isISOControl(ch)) {
                        append(ch)
                    }
                }
            }.trim()
            return if (cleaned.length > MAX_INPUT_LENGTH) cleaned.take(MAX_INPUT_LENGTH) else cleaned
        }

        fun sanitizeAssistantOutput(raw: String): String {
            return buildString {
                for (ch in raw) {
                    if (ch == '\n' || ch == '\t' || !Character.isISOControl(ch)) {
                        append(ch)
                    }
                }
            }.trim()
        }
    }

    private val recentSendTimestampsMs = ArrayDeque<Long>()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS gemini_help_conversations (
                conversation_id TEXT PRIMARY KEY,
                user_id TEXT NOT NULL,
                title TEXT NOT NULL,
                screen_context TEXT NOT NULL,
                evidence_submission_id TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                unsent_draft TEXT NOT NULL DEFAULT '',
                sync_status TEXT NOT NULL DEFAULT 'LOCAL_ONLY',
                is_deleted INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS gemini_help_messages (
                message_id TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                response_at_ms INTEGER,
                sending_state TEXT NOT NULL,
                error_message TEXT NOT NULL DEFAULT '',
                provider TEXT NOT NULL DEFAULT '',
                model TEXT NOT NULL DEFAULT '',
                prompt_tokens INTEGER NOT NULL DEFAULT 0,
                completion_tokens INTEGER NOT NULL DEFAULT 0,
                total_tokens INTEGER NOT NULL DEFAULT 0,
                has_image_attachment INTEGER NOT NULL DEFAULT 0,
                context_refs_json TEXT NOT NULL DEFAULT '[]',
                request_id TEXT NOT NULL DEFAULT '',
                seq_order INTEGER NOT NULL DEFAULT 0,
                sync_status TEXT NOT NULL DEFAULT 'LOCAL_ONLY',
                feedback_vote INTEGER NOT NULL DEFAULT 0,
                action_card_json TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_gh_conv_user ON gemini_help_conversations(user_id, is_deleted, updated_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_gh_msg_conv ON gemini_help_messages(conversation_id, user_id, seq_order ASC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL("ALTER TABLE gemini_help_messages ADD COLUMN feedback_vote INTEGER NOT NULL DEFAULT 0")
            }
        }
        if (oldVersion < 3) {
            runCatching {
                db.execSQL("ALTER TABLE gemini_help_messages ADD COLUMN action_card_json TEXT NOT NULL DEFAULT ''")
            }
        }
    }

    // ── Tooltip & Active Selection Prefs ──────────────────────────────────────

    fun isTooltipDismissed(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_TOOLTIP_DISMISSED, false)

    fun setTooltipDismissed(context: Context, dismissed: Boolean = true) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TOOLTIP_DISMISSED, dismissed).apply()
    }

    fun getPendingSlotState(context: Context, conversationId: String): JSONObject? {
        if (conversationId.isBlank()) return null
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("pending_slot_$conversationId", "").orEmpty()
        if (raw.isBlank()) return null
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val savedAt = parsed.optLong("saved_at_ms", 0L)
        if (savedAt > 0L && System.currentTimeMillis() - savedAt > 20 * 60_000L) {
            clearPendingSlotState(context, conversationId)
            return null
        }
        return parsed
    }

    fun savePendingSlotState(context: Context, conversationId: String, state: JSONObject) {
        if (conversationId.isBlank()) return
        val copy = JSONObject(state.toString()).put("saved_at_ms", System.currentTimeMillis())
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("pending_slot_$conversationId", copy.toString())
            .apply()
    }

    fun clearPendingSlotState(context: Context, conversationId: String) {
        if (conversationId.isBlank()) return
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove("pending_slot_$conversationId")
            .apply()
    }

    fun getLastActiveConversationId(context: Context, userId: String): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("$KEY_ACTIVE_CONVERSATION_PREFIX$userId", "").orEmpty()
    }

    fun setLastActiveConversationId(context: Context, userId: String, conversationId: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString("$KEY_ACTIVE_CONVERSATION_PREFIX$userId", conversationId).apply()
    }

    // ── Rate Limiter (client protection) ──────────────────────────────────────

    @Synchronized
    fun checkAndRecordSendAllowed(
        nowMs: Long = System.currentTimeMillis(),
        minIntervalMs: Long = 800L,
        maxPerMinute: Int = 15
    ): String? {
        while (recentSendTimestampsMs.isNotEmpty() && nowMs - recentSendTimestampsMs.first() > 60_000L) {
            recentSendTimestampsMs.removeFirst()
        }
        val last = recentSendTimestampsMs.lastOrNull()
        if (last != null && nowMs - last < minIntervalMs) {
            return "Please wait a moment before sending another message."
        }
        if (recentSendTimestampsMs.size >= maxPerMinute) {
            return "Too many messages sent in a short time. Please wait a minute before continuing."
        }
        recentSendTimestampsMs.addLast(nowMs)
        return null
    }

    @Synchronized
    internal fun clearRateLimitForTesting() {
        recentSendTimestampsMs.clear()
    }

    // ── Conversations ─────────────────────────────────────────────────────────

    @Synchronized
    fun getOrCreateConversation(
        context: Context,
        userId: String,
        screen: GeminiHelpChatModels.ScreenContext,
        evidenceSubmissionId: String = "",
        forceNew: Boolean = false
    ): GeminiHelpChatModels.ChatConversation {
        val now = System.currentTimeMillis()
        if (!forceNew) {
            if (evidenceSubmissionId.isNotBlank()) {
                findConversationForEvidence(userId, evidenceSubmissionId)?.let { existing ->
                    setLastActiveConversationId(context, userId, existing.conversationId)
                    return existing
                }
            } else {
                val lastId = getLastActiveConversationId(context, userId)
                if (lastId.isNotBlank()) {
                    getConversation(userId, lastId)?.let { return it }
                }
                listConversations(userId, limit = 1).firstOrNull()?.let { latest ->
                    setLastActiveConversationId(context, userId, latest.conversationId)
                    return latest
                }
            }
        }

        val convId = "ghconv_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val title = if (evidenceSubmissionId.isNotBlank()) {
            val shortSub = if (evidenceSubmissionId.length > 14) evidenceSubmissionId.take(12) + "…" else evidenceSubmissionId
            "Proof Help ($shortSub)"
        } else {
            "StrictRecords Help · ${screen.displayTitle}"
        }
        val cv = ContentValues().apply {
            put("conversation_id", convId)
            put("user_id", userId)
            put("title", title)
            put("screen_context", screen.wireKey)
            put("evidence_submission_id", evidenceSubmissionId)
            put("created_at_ms", now)
            put("updated_at_ms", now)
            put("unsent_draft", "")
            put("sync_status", "LOCAL_ONLY")
            put("is_deleted", 0)
        }
        writableDatabase.insertWithOnConflict("gemini_help_conversations", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        enforceConversationCap(userId)
        setLastActiveConversationId(context, userId, convId)
        return GeminiHelpChatModels.ChatConversation(
            conversationId = convId,
            userId = userId,
            title = title,
            screenContext = screen,
            evidenceSubmissionId = evidenceSubmissionId,
            createdAtMs = now,
            updatedAtMs = now,
            unsentDraft = "",
            syncStatus = "LOCAL_ONLY"
        )
    }

    @Synchronized
    fun getConversation(userId: String, conversationId: String): GeminiHelpChatModels.ChatConversation? {
        readableDatabase.rawQuery(
            "SELECT * FROM gemini_help_conversations WHERE conversation_id = ? AND user_id = ? AND is_deleted = 0 LIMIT 1",
            arrayOf(conversationId, userId)
        ).use { c ->
            return if (c.moveToFirst()) readConversation(c) else null
        }
    }

    @Synchronized
    fun findConversationForEvidence(userId: String, submissionId: String): GeminiHelpChatModels.ChatConversation? {
        readableDatabase.rawQuery(
            "SELECT * FROM gemini_help_conversations WHERE user_id = ? AND evidence_submission_id = ? AND is_deleted = 0 ORDER BY updated_at_ms DESC LIMIT 1",
            arrayOf(userId, submissionId)
        ).use { c ->
            return if (c.moveToFirst()) readConversation(c) else null
        }
    }

    @Synchronized
    fun listConversations(userId: String, limit: Int = MAX_CONVERSATIONS_PER_USER): List<GeminiHelpChatModels.ChatConversation> {
        val out = mutableListOf<GeminiHelpChatModels.ChatConversation>()
        readableDatabase.rawQuery(
            """
            SELECT c.*,
                (SELECT m.content FROM gemini_help_messages m
                 WHERE m.conversation_id = c.conversation_id AND m.user_id = c.user_id
                 ORDER BY m.seq_order DESC, m.created_at_ms DESC LIMIT 1) AS last_preview,
                (SELECT COUNT(*) FROM gemini_help_messages m
                 WHERE m.conversation_id = c.conversation_id AND m.user_id = c.user_id) AS msg_count
            FROM gemini_help_conversations c
            WHERE c.user_id = ? AND c.is_deleted = 0
            ORDER BY c.updated_at_ms DESC LIMIT ?
            """.trimIndent(),
            arrayOf(userId, limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readConversation(c))
        }
        return out
    }

    @Synchronized
    fun saveDraft(userId: String, conversationId: String, draft: String) {
        val cv = ContentValues().apply {
            put("unsent_draft", draft.take(MAX_INPUT_LENGTH))
        }
        writableDatabase.update(
            "gemini_help_conversations",
            cv,
            "conversation_id = ? AND user_id = ?",
            arrayOf(conversationId, userId)
        )
    }

    @Synchronized
    fun deleteConversation(userId: String, conversationId: String) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete(
                "gemini_help_messages",
                "conversation_id = ? AND user_id = ?",
                arrayOf(conversationId, userId)
            )
            writableDatabase.delete(
                "gemini_help_conversations",
                "conversation_id = ? AND user_id = ?",
                arrayOf(conversationId, userId)
            )
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    @Synchronized
    fun upsertSyncedConversation(conv: GeminiHelpChatModels.ChatConversation) {
        val cv = ContentValues().apply {
            put("conversation_id", conv.conversationId)
            put("user_id", conv.userId)
            put("title", conv.title)
            put("screen_context", conv.screenContext.wireKey)
            put("evidence_submission_id", conv.evidenceSubmissionId)
            put("created_at_ms", conv.createdAtMs)
            put("updated_at_ms", conv.updatedAtMs)
            put("unsent_draft", conv.unsentDraft)
            put("sync_status", conv.syncStatus)
            put("is_deleted", 0)
        }
        writableDatabase.insertWithOnConflict("gemini_help_conversations", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    // ── Messages ──────────────────────────────────────────────────────────────

    @Synchronized
    fun listMessages(userId: String, conversationId: String): List<GeminiHelpChatModels.ChatMessage> {
        val out = mutableListOf<GeminiHelpChatModels.ChatMessage>()
        readableDatabase.rawQuery(
            "SELECT * FROM gemini_help_messages WHERE conversation_id = ? AND user_id = ? ORDER BY seq_order ASC, created_at_ms ASC",
            arrayOf(conversationId, userId)
        ).use { c ->
            while (c.moveToNext()) out.add(readMessage(c))
        }
        return out
    }

    @Synchronized
    fun appendUserMessage(
        userId: String,
        conversationId: String,
        content: String,
        contextReferences: List<String>,
        hasImageAttachment: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): GeminiHelpChatModels.ChatMessage {
        val msgId = "ghmsg_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val reqId = "ghreq_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val seq = nextSeqOrder(conversationId, userId)
        val cleanContent = sanitizeUserInput(content)
        val msg = GeminiHelpChatModels.ChatMessage(
            messageId = msgId,
            conversationId = conversationId,
            userId = userId,
            role = GeminiHelpChatModels.MessageRole.USER,
            content = cleanContent,
            createdAtMs = nowMs,
            sendingState = GeminiHelpChatModels.SendingState.SENDING,
            hasImageAttachment = hasImageAttachment,
            contextReferences = contextReferences,
            requestId = reqId,
            seqOrder = seq,
            syncStatus = "PENDING_SYNC"
        )
        insertOrUpdateMessage(msg)
        updateConversationTimestamp(userId, conversationId, nowMs, updateTitleFromMessage = cleanContent)
        trimMessagesIfNeeded(userId, conversationId)
        return msg
    }

    /**
     * Marks an existing failed user message as SENDING again without inserting a duplicate row.
     */
    @Synchronized
    fun prepareRetryMessage(userId: String, messageId: String): GeminiHelpChatModels.ChatMessage? {
        val existing = getMessage(userId, messageId) ?: return null
        val updated = existing.copy(
            sendingState = GeminiHelpChatModels.SendingState.SENDING,
            errorMessage = ""
        )
        insertOrUpdateMessage(updated)
        return updated
    }

    @Synchronized
    fun markMessageSent(userId: String, messageId: String) {
        val cv = ContentValues().apply {
            put("sending_state", GeminiHelpChatModels.SendingState.SENT.wireValue)
            put("error_message", "")
        }
        writableDatabase.update(
            "gemini_help_messages",
            cv,
            "message_id = ? AND user_id = ?",
            arrayOf(messageId, userId)
        )
    }

    @Synchronized
    fun markMessageFailed(userId: String, messageId: String, error: String) {
        val cv = ContentValues().apply {
            put("sending_state", GeminiHelpChatModels.SendingState.FAILED.wireValue)
            put("error_message", error.take(400))
        }
        writableDatabase.update(
            "gemini_help_messages",
            cv,
            "message_id = ? AND user_id = ?",
            arrayOf(messageId, userId)
        )
    }

    @Synchronized
    fun saveAssistantResponse(
        userId: String,
        conversationId: String,
        requestId: String,
        content: String,
        provider: String,
        model: String,
        responseAtMs: Long,
        tokenUsage: GeminiHelpChatModels.TokenUsage?,
        contextReferences: List<String>,
        syncStatus: String = "PENDING_SYNC",
        actionCard: GeminiHelpChatModels.ActionCardModel? = null
    ): GeminiHelpChatModels.ChatMessage {
        // Idempotent by request_id for assistant role
        val existingId = readableDatabase.rawQuery(
            "SELECT message_id, seq_order FROM gemini_help_messages WHERE conversation_id = ? AND user_id = ? AND role = ? AND request_id = ? LIMIT 1",
            arrayOf(conversationId, userId, GeminiHelpChatModels.MessageRole.ASSISTANT.wireValue, requestId)
        ).use { c ->
            if (c.moveToFirst()) c.getString(0) to c.getInt(1) else null
        }

        val messageId = existingId?.first ?: "ghmsg_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val seq = existingId?.second ?: nextSeqOrder(conversationId, userId)
        val clean = sanitizeAssistantOutput(content)
        val msg = GeminiHelpChatModels.ChatMessage(
            messageId = messageId,
            conversationId = conversationId,
            userId = userId,
            role = GeminiHelpChatModels.MessageRole.ASSISTANT,
            content = clean,
            createdAtMs = responseAtMs,
            responseAtMs = responseAtMs,
            sendingState = GeminiHelpChatModels.SendingState.SENT,
            provider = provider,
            model = model,
            tokenUsage = tokenUsage,
            contextReferences = contextReferences,
            requestId = requestId,
            seqOrder = seq,
            syncStatus = syncStatus,
            actionCard = actionCard
        )
        insertOrUpdateMessage(msg)
        updateConversationTimestamp(userId, conversationId, responseAtMs, updateTitleFromMessage = null)
        trimMessagesIfNeeded(userId, conversationId)
        return msg
    }

    @Synchronized
    fun updateMessageActionCard(
        userId: String,
        messageId: String,
        actionCard: GeminiHelpChatModels.ActionCardModel,
        updatedContent: String? = null
    ) {
        val cv = ContentValues().apply {
            put("action_card_json", actionCard.toJson().toString())
            if (!updatedContent.isNullOrBlank()) {
                put("content", sanitizeAssistantOutput(updatedContent))
            }
        }
        writableDatabase.update(
            "gemini_help_messages",
            cv,
            "message_id = ? AND user_id = ?",
            arrayOf(messageId, userId)
        )
    }

    @Synchronized
    fun upsertSyncedMessage(msg: GeminiHelpChatModels.ChatMessage) {
        writableDatabase.insertWithOnConflict("gemini_help_messages", null, toContentValues(msg), SQLiteDatabase.CONFLICT_IGNORE)
    }

    @Synchronized
    fun markConversationSynced(userId: String, conversationId: String) {
        val cvConv = ContentValues().apply { put("sync_status", "SYNCED") }
        writableDatabase.update(
            "gemini_help_conversations",
            cvConv,
            "conversation_id = ? AND user_id = ?",
            arrayOf(conversationId, userId)
        )
        val cvMsg = ContentValues().apply { put("sync_status", "SYNCED") }
        writableDatabase.update(
            "gemini_help_messages",
            cvMsg,
            "conversation_id = ? AND user_id = ? AND sending_state = 'SENT'",
            arrayOf(conversationId, userId)
        )
    }

    @Synchronized
    fun setMessageFeedback(userId: String, messageId: String, vote: Int) {
        val normalized = when {
            vote > 0 -> 1
            vote < 0 -> -1
            else -> 0
        }
        val cv = ContentValues().apply {
            put("feedback_vote", normalized)
        }
        writableDatabase.update(
            "gemini_help_messages",
            cv,
            "message_id = ? AND user_id = ?",
            arrayOf(messageId, userId)
        )
    }

    @Synchronized
    fun getMessage(userId: String, messageId: String): GeminiHelpChatModels.ChatMessage? {
        readableDatabase.rawQuery(
            "SELECT * FROM gemini_help_messages WHERE message_id = ? AND user_id = ? LIMIT 1",
            arrayOf(messageId, userId)
        ).use { c ->
            return if (c.moveToFirst()) readMessage(c) else null
        }
    }

    private fun nextSeqOrder(conversationId: String, userId: String): Int {
        return readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(seq_order), 0) FROM gemini_help_messages WHERE conversation_id = ? AND user_id = ?",
            arrayOf(conversationId, userId)
        ).use { c ->
            if (c.moveToFirst()) c.getInt(0) + 1 else 1
        }
    }

    private fun insertOrUpdateMessage(msg: GeminiHelpChatModels.ChatMessage) {
        writableDatabase.insertWithOnConflict("gemini_help_messages", null, toContentValues(msg), SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun toContentValues(msg: GeminiHelpChatModels.ChatMessage): ContentValues = ContentValues().apply {
        put("message_id", msg.messageId)
        put("conversation_id", msg.conversationId)
        put("user_id", msg.userId)
        put("role", msg.role.wireValue)
        put("content", msg.content)
        put("created_at_ms", msg.createdAtMs)
        if (msg.responseAtMs != null) put("response_at_ms", msg.responseAtMs) else putNull("response_at_ms")
        put("sending_state", msg.sendingState.wireValue)
        put("error_message", msg.errorMessage)
        put("provider", msg.provider)
        put("model", msg.model)
        put("prompt_tokens", msg.tokenUsage?.promptTokens ?: 0)
        put("completion_tokens", msg.tokenUsage?.completionTokens ?: 0)
        put("total_tokens", msg.tokenUsage?.totalTokens ?: 0)
        put("has_image_attachment", if (msg.hasImageAttachment) 1 else 0)
        put("context_refs_json", JSONArray(msg.contextReferences).toString())
        put("request_id", msg.requestId)
        put("seq_order", msg.seqOrder)
        put("sync_status", msg.syncStatus)
        put("feedback_vote", msg.feedbackVote)
        put("action_card_json", msg.actionCard?.toJson()?.toString().orEmpty())
    }

    private fun updateConversationTimestamp(
        userId: String,
        conversationId: String,
        tsMs: Long,
        updateTitleFromMessage: String?
    ) {
        val conv = getConversation(userId, conversationId) ?: return
        val cv = ContentValues().apply {
            put("updated_at_ms", tsMs)
            put("sync_status", "PENDING_SYNC")
            if (!updateTitleFromMessage.isNullOrBlank() && conv.title.startsWith("StrictRecords Help")) {
                val trimmed = updateTitleFromMessage.replace("\n", " ").trim()
                val short = if (trimmed.length > 36) trimmed.take(34) + "…" else trimmed
                if (short.isNotBlank()) put("title", short)
            }
        }
        writableDatabase.update(
            "gemini_help_conversations",
            cv,
            "conversation_id = ? AND user_id = ?",
            arrayOf(conversationId, userId)
        )
    }

    private fun trimMessagesIfNeeded(userId: String, conversationId: String) {
        val count = readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM gemini_help_messages WHERE conversation_id = ? AND user_id = ?",
            arrayOf(conversationId, userId)
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        if (count > MAX_MESSAGES_PER_CONVERSATION) {
            val excess = count - MAX_MESSAGES_PER_CONVERSATION
            writableDatabase.execSQL(
                """
                DELETE FROM gemini_help_messages
                WHERE message_id IN (
                    SELECT message_id FROM gemini_help_messages
                    WHERE conversation_id = ? AND user_id = ?
                    ORDER BY seq_order ASC, created_at_ms ASC
                    LIMIT ?
                )
                """.trimIndent(),
                arrayOf<Any>(conversationId, userId, excess)
            )
        }
    }

    private fun enforceConversationCap(userId: String) {
        val convs = listConversations(userId, limit = MAX_CONVERSATIONS_PER_USER + 20)
        if (convs.size > MAX_CONVERSATIONS_PER_USER) {
            convs.drop(MAX_CONVERSATIONS_PER_USER).forEach { old ->
                deleteConversation(userId, old.conversationId)
            }
        }
    }

    private fun readConversation(c: android.database.Cursor): GeminiHelpChatModels.ChatConversation {
        val previewIdx = c.getColumnIndex("last_preview")
        val rawPreview = if (previewIdx >= 0 && !c.isNull(previewIdx)) {
            c.getString(previewIdx).orEmpty().replace("\n", " ").trim()
        } else ""
        val preview = if (rawPreview.length > 96) rawPreview.take(94) + "…" else rawPreview
        val countIdx = c.getColumnIndex("msg_count")
        val msgCount = if (countIdx >= 0 && !c.isNull(countIdx)) c.getInt(countIdx) else 0
        return GeminiHelpChatModels.ChatConversation(
            conversationId = c.getString(c.getColumnIndexOrThrow("conversation_id")),
            userId = c.getString(c.getColumnIndexOrThrow("user_id")),
            title = c.getString(c.getColumnIndexOrThrow("title")),
            screenContext = GeminiHelpChatModels.ScreenContext.fromWireKey(
                c.getString(c.getColumnIndexOrThrow("screen_context"))
            ),
            evidenceSubmissionId = c.getString(c.getColumnIndexOrThrow("evidence_submission_id")).orEmpty(),
            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
            updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
            unsentDraft = c.getString(c.getColumnIndexOrThrow("unsent_draft")).orEmpty(),
            syncStatus = c.getString(c.getColumnIndexOrThrow("sync_status")).orEmpty(),
            lastMessagePreview = preview,
            messageCount = msgCount
        )
    }

    private fun readMessage(c: android.database.Cursor): GeminiHelpChatModels.ChatMessage {
        val refsArr = runCatching {
            JSONArray(c.getString(c.getColumnIndexOrThrow("context_refs_json")).orEmpty())
        }.getOrNull()
        val refs = buildList {
            if (refsArr != null) {
                for (i in 0 until refsArr.length()) {
                    refsArr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }
        val pt = c.getInt(c.getColumnIndexOrThrow("prompt_tokens"))
        val ct = c.getInt(c.getColumnIndexOrThrow("completion_tokens"))
        val tt = c.getInt(c.getColumnIndexOrThrow("total_tokens"))
        val usage = if (pt > 0 || ct > 0 || tt > 0) GeminiHelpChatModels.TokenUsage(pt, ct, tt) else null
        val respIdx = c.getColumnIndexOrThrow("response_at_ms")
        val fbIdx = c.getColumnIndex("feedback_vote")
        val fbVote = if (fbIdx >= 0 && !c.isNull(fbIdx)) c.getInt(fbIdx) else 0
        val cardIdx = c.getColumnIndex("action_card_json")
        val cardJsonRaw = if (cardIdx >= 0 && !c.isNull(cardIdx)) c.getString(cardIdx).orEmpty() else ""
        val parsedCard = if (cardJsonRaw.isNotBlank()) {
            runCatching { GeminiHelpChatModels.ActionCardModel.fromJson(JSONObject(cardJsonRaw)) }.getOrNull()
        } else null
        return GeminiHelpChatModels.ChatMessage(
            messageId = c.getString(c.getColumnIndexOrThrow("message_id")),
            conversationId = c.getString(c.getColumnIndexOrThrow("conversation_id")),
            userId = c.getString(c.getColumnIndexOrThrow("user_id")),
            role = GeminiHelpChatModels.MessageRole.fromWire(c.getString(c.getColumnIndexOrThrow("role"))),
            content = c.getString(c.getColumnIndexOrThrow("content")),
            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
            responseAtMs = if (c.isNull(respIdx)) null else c.getLong(respIdx),
            sendingState = GeminiHelpChatModels.SendingState.fromWire(c.getString(c.getColumnIndexOrThrow("sending_state"))),
            errorMessage = c.getString(c.getColumnIndexOrThrow("error_message")).orEmpty(),
            provider = c.getString(c.getColumnIndexOrThrow("provider")).orEmpty(),
            model = c.getString(c.getColumnIndexOrThrow("model")).orEmpty(),
            tokenUsage = usage,
            hasImageAttachment = c.getInt(c.getColumnIndexOrThrow("has_image_attachment")) == 1,
            contextReferences = refs,
            requestId = c.getString(c.getColumnIndexOrThrow("request_id")).orEmpty(),
            seqOrder = c.getInt(c.getColumnIndexOrThrow("seq_order")),
            syncStatus = c.getString(c.getColumnIndexOrThrow("sync_status")).orEmpty(),
            feedbackVote = fbVote,
            actionCard = parsedCard
        )
    }
}
