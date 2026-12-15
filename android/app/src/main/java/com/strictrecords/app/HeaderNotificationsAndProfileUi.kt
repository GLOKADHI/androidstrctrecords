@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists real in-app notification records (e.g. FCM alerts and system notifications)
 * with explicit read/unread state. Never counts all-time missed tasks or past schedules.
 */
object InAppNotificationStore {
    private const val PREFS_NAME = "strictrecords_in_app_notifications"
    private const val KEY_RECORDS_PREFIX = "records_"
    private const val MAX_RECORDS = 100

    data class NotificationRecord(
        val id: String,
        val title: String,
        val message: String,
        val timestampMs: Long,
        val category: String,
        val isRead: Boolean
    )

    private fun storageKey(context: Context): String {
        val uid = runCatching { FirebaseAuthManager.currentUserId(context) }.getOrDefault("").trim()
        val scope = uid.ifBlank { "local" }
        return KEY_RECORDS_PREFIX + scope
    }

    fun getAll(context: Context): List<NotificationRecord> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(storageKey(context), null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<NotificationRecord>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            if (id.isBlank()) continue
            out.add(
                NotificationRecord(
                    id = id,
                    title = obj.optString("title", "StrictRecords Alert").ifBlank { "StrictRecords Alert" },
                    message = obj.optString("message", ""),
                    timestampMs = obj.optLong("timestamp_ms", 0L),
                    category = obj.optString("category", "General").ifBlank { "General" },
                    isRead = obj.optBoolean("is_read", false)
                )
            )
        }
        return out.sortedByDescending { it.timestampMs }
    }

    fun getUnreadCount(context: Context): Int = getAll(context).count { !it.isRead }

    fun recordNotification(
        context: Context,
        id: String,
        title: String,
        message: String,
        category: String = "Alert",
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanId = id.trim()
        if (cleanId.isBlank()) return
        val existing = getAll(context).toMutableList()
        val idx = existing.indexOfFirst { it.id == cleanId }
        val wasRead = if (idx >= 0) existing[idx].isRead else false
        val updated = NotificationRecord(
            id = cleanId,
            title = title.trim().ifBlank { "StrictRecords Alert" },
            message = message.trim(),
            timestampMs = if (timestampMs > 0L) timestampMs else System.currentTimeMillis(),
            category = category.trim().ifBlank { "Alert" },
            isRead = wasRead
        )
        if (idx >= 0) {
            existing[idx] = updated
        } else {
            existing.add(0, updated)
        }
        saveAll(context, existing.sortedByDescending { it.timestampMs }.take(MAX_RECORDS))
    }

    fun markAsRead(context: Context, id: String) {
        val cleanId = id.trim()
        if (cleanId.isBlank()) return
        val current = getAll(context)
        var changed = false
        val updated = current.map { rec ->
            if (rec.id == cleanId && !rec.isRead) {
                changed = true
                rec.copy(isRead = true)
            } else {
                rec
            }
        }
        if (changed) {
            saveAll(context, updated)
            runCatching { FirebaseNotificationPushManager.recordOpened(context, cleanId) }
        }
    }

    fun markAllAsRead(context: Context) {
        val current = getAll(context)
        val unreadIds = current.filter { !it.isRead }.map { it.id }
        if (unreadIds.isEmpty()) return
        saveAll(context, current.map { it.copy(isRead = true) })
        unreadIds.forEach { id ->
            runCatching { FirebaseNotificationPushManager.recordOpened(context, id) }
        }
    }

    private fun saveAll(context: Context, records: List<NotificationRecord>) {
        val arr = JSONArray()
        for (rec in records) {
            arr.put(
                JSONObject().apply {
                    put("id", rec.id)
                    put("title", rec.title)
                    put("message", rec.message)
                    put("timestamp_ms", rec.timestampMs)
                    put("category", rec.category)
                    put("is_read", rec.isRead)
                }
            )
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(storageKey(context), arr.toString())
            .apply()
    }
}

/**
 * Phase 5 & Phase 6 UI:
 * - Notifications panel/dialog displaying real notification records with Mark as Read.
 * - Compact forest-green Profile Avatar account menu (Account Settings, My Profile, Sign Out).
 * - My Profile dialog and Sign Out confirmation dialog.
 */
object HeaderNotificationsAndProfileUi {

    private const val FOREST_BG = "#102820"
    private const val FOREST_SURFACE = "#16352A"
    private const val FOREST_BORDER = "#245242"
    private const val FOREST_TEXT_PRIMARY = "#F1F7F4"
    private const val FOREST_TEXT_SECONDARY = "#A9C7BA"
    private const val FOREST_GOLD = "#E5B85C"
    private const val FOREST_DANGER = "#E57373"
    private const val FOREST_DANGER_BG = "#331C1E"

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun roundedBg(
        context: Context,
        fillHex: String,
        radiusDp: Float,
        strokeHex: String? = null,
        strokeDp: Float = 1f
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(context, radiusDp).toFloat()
        setColor(Color.parseColor(fillHex))
        if (strokeHex != null) {
            setStroke(dp(context, strokeDp), Color.parseColor(strokeHex))
        }
    }

    private fun resolveUserIdentity(context: Context): Pair<String, String> {
        val app = FirebaseConfig.getOrInitFirebaseApp(context)
        val sdkUser = runCatching { app?.let { FirebaseAuth.getInstance(it).currentUser } }.getOrNull()
        val snapshot = runCatching { GoogleSignInCoordinator.loadSessionSnapshot(context) }.getOrNull()
        val email = sdkUser?.email?.takeIf { it.isNotBlank() }
            ?: snapshot?.email?.takeIf { it.isNotBlank() }
            ?: FirebaseAuthManager.currentUserEmail(context).takeIf { it.isNotBlank() }
            ?: ""
        val displayName = sdkUser?.displayName?.takeIf { it.isNotBlank() }
            ?: snapshot?.displayName?.takeIf { it.isNotBlank() }
            ?: email.substringBefore("@").takeIf { it.isNotBlank() }
            ?: if (FirebaseAuthManager.isAnonymous(context)) "Guest Account" else "Not Signed In"
        val displayEmail = email.ifBlank {
            if (FirebaseAuthManager.isSignedIn(context)) "No email linked" else "Sign in to sync your account"
        }
        return displayName to displayEmail
    }

    fun showNotificationsDialog(
        activity: Activity,
        onChanged: () -> Unit
    ) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(activity, FOREST_BG, 20f, FOREST_BORDER, 1.2f)
            setPadding(dp(activity, 18f), dp(activity, 18f), dp(activity, 18f), dp(activity, 16f))
        }

        val listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        val headerCountView = TextView(activity).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor(FOREST_GOLD))
            typeface = EverydayTropicalTheme.sansBold(activity)
        }

        val markAllBtn = TextView(activity).apply {
            text = "Mark all read"
            textSize = 12f
            setTextColor(Color.parseColor(FOREST_GOLD))
            typeface = EverydayTropicalTheme.sansBold(activity)
            setPadding(dp(activity, 10f), dp(activity, 6f), dp(activity, 10f), dp(activity, 6f))
            background = roundedBg(activity, FOREST_SURFACE, 10f, FOREST_BORDER, 1f)
        }

        fun renderRecords() {
            listContainer.removeAllViews()
            val records = InAppNotificationStore.getAll(activity)
            val unread = records.count { !it.isRead }
            headerCountView.text = if (unread > 0) "$unread unread" else "All caught up"
            markAllBtn.visibility = if (unread > 0) View.VISIBLE else View.GONE

            val notifStatus = DisciplinePermissionManager.evaluateCapabilityStatus(
                activity,
                PermissionCapability.NOTIFICATIONS
            )
            if (notifStatus != CapabilityStatus.GRANTED) {
                val permBanner = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg(activity, FOREST_SURFACE, 12f, FOREST_GOLD, 1f)
                    setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 12f), dp(activity, 10f))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(activity, 10f) }
                }
                permBanner.addView(TextView(activity).apply {
                    text = "System notifications are disabled."
                    textSize = 12f
                    setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                permBanner.addView(TextView(activity).apply {
                    text = "Enable"
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(FOREST_BG))
                    background = roundedBg(activity, FOREST_GOLD, 8f)
                    setPadding(dp(activity, 10f), dp(activity, 5f), dp(activity, 10f), dp(activity, 5f))
                    setOnClickListener {
                        DisciplinePermissionManager.requestCapabilityFromSystem(
                            activity,
                            PermissionCapability.NOTIFICATIONS,
                            onGranted = { renderRecords() }
                        )
                    }
                })
                listContainer.addView(permBanner)
            }

            if (records.isEmpty()) {
                val emptyBox = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(activity, 12f), dp(activity, 24f), dp(activity, 12f), dp(activity, 24f))
                }
                emptyBox.addView(TextView(activity).apply {
                    text = "No notifications yet"
                    textSize = 14.5f
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
                    gravity = Gravity.CENTER
                })
                emptyBox.addView(TextView(activity).apply {
                    text = "New alerts and updates will appear here."
                    textSize = 12.5f
                    setTextColor(Color.parseColor(FOREST_TEXT_SECONDARY))
                    gravity = Gravity.CENTER
                    setPadding(0, dp(activity, 4f), 0, 0)
                })
                listContainer.addView(emptyBox)
                return
            }

            val timeFmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
            for (rec in records) {
                val itemCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundedBg(
                        activity,
                        if (rec.isRead) FOREST_BG else FOREST_SURFACE,
                        14f,
                        if (rec.isRead) FOREST_BORDER else FOREST_GOLD,
                        if (rec.isRead) 0.8f else 1.1f
                    )
                    setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 12f), dp(activity, 10f))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(activity, 8f) }
                }

                val metaRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                if (!rec.isRead) {
                    metaRow.addView(View(activity).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.parseColor(FOREST_GOLD))
                        }
                        layoutParams = LinearLayout.LayoutParams(dp(activity, 7f), dp(activity, 7f)).apply {
                            rightMargin = dp(activity, 6f)
                        }
                    })
                }
                metaRow.addView(TextView(activity).apply {
                    text = rec.category.uppercase(Locale.getDefault())
                    textSize = 10f
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(FOREST_GOLD))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                metaRow.addView(TextView(activity).apply {
                    text = if (rec.timestampMs > 0L) timeFmt.format(Date(rec.timestampMs)) else ""
                    textSize = 10.5f
                    setTextColor(Color.parseColor(FOREST_TEXT_SECONDARY))
                })
                itemCard.addView(metaRow)

                itemCard.addView(TextView(activity).apply {
                    text = rec.title
                    textSize = 13.5f
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
                    setPadding(0, dp(activity, 4f), 0, dp(activity, 2f))
                })

                if (rec.message.isNotBlank()) {
                    itemCard.addView(TextView(activity).apply {
                        text = rec.message
                        textSize = 12.5f
                        setTextColor(Color.parseColor(FOREST_TEXT_SECONDARY))
                    })
                }

                val footerRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(activity, 6f), 0, 0)
                }
                footerRow.addView(TextView(activity).apply {
                    text = if (rec.isRead) "Read" else "Unread"
                    textSize = 11f
                    setTextColor(Color.parseColor(if (rec.isRead) FOREST_TEXT_SECONDARY else FOREST_GOLD))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (!rec.isRead) {
                    footerRow.addView(TextView(activity).apply {
                        text = "Mark as Read"
                        textSize = 11.5f
                        typeface = EverydayTropicalTheme.sansBold(activity)
                        setTextColor(Color.parseColor(FOREST_BG))
                        background = roundedBg(activity, FOREST_GOLD, 8f)
                        setPadding(dp(activity, 10f), dp(activity, 4f), dp(activity, 10f), dp(activity, 4f))
                        setOnClickListener {
                            InAppNotificationStore.markAsRead(activity, rec.id)
                            onChanged()
                            renderRecords()
                        }
                    })
                }
                itemCard.addView(footerRow)
                listContainer.addView(itemCard)
            }
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 12f) }
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(activity).apply {
            text = "Notifications"
            textSize = 17f
            typeface = EverydayTropicalTheme.serifBold(activity)
            setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
        })
        titleCol.addView(headerCountView)
        headerRow.addView(titleCol)
        markAllBtn.setOnClickListener {
            InAppNotificationStore.markAllAsRead(activity)
            onChanged()
            renderRecords()
        }
        headerRow.addView(markAllBtn)
        root.addView(headerRow)

        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(listContainer)
        }
        root.addView(scroll)

        val closeBtn = TextView(activity).apply {
            text = "Close"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
            gravity = Gravity.CENTER
            background = roundedBg(activity, FOREST_SURFACE, 12f, FOREST_BORDER, 1f)
            setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 12f), dp(activity, 10f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 10f) }
            setOnClickListener { runCatching { dialog.dismiss() } }
        }
        root.addView(closeBtn)

        renderRecords()

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val widthPx = (activity.resources.displayMetrics.widthPixels * 0.90f).toInt()
            val maxHeightPx = (activity.resources.displayMetrics.heightPixels * 0.72f).toInt()
            setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
            decorView.post {
                if (decorView.height > maxHeightPx) {
                    setLayout(widthPx, maxHeightPx)
                }
            }
        }
        runCatching { dialog.show() }
    }

    fun showAccountMenuDialog(
        activity: Activity,
        isAdminMode: Boolean,
        onOpenAccountSettings: () -> Unit,
        onSignedOut: () -> Unit
    ) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val (displayName, email) = resolveUserIdentity(activity)
        val signedIn = FirebaseAuthManager.isSignedIn(activity)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(activity, FOREST_BG, 20f, FOREST_BORDER, 1.2f)
            setPadding(dp(activity, 18f), dp(activity, 18f), dp(activity, 18f), dp(activity, 16f))
        }

        // User identity header
        val headerBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(activity, FOREST_SURFACE, 14f, FOREST_BORDER, 1f)
            setPadding(dp(activity, 14f), dp(activity, 12f), dp(activity, 14f), dp(activity, 12f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 12f) }
        }
        headerBox.addView(TextView(activity).apply {
            text = displayName
            textSize = 15.5f
            typeface = EverydayTropicalTheme.serifBold(activity)
            setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        headerBox.addView(TextView(activity).apply {
            text = email
            textSize = 12f
            setTextColor(Color.parseColor(FOREST_TEXT_SECONDARY))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(activity, 2f), 0, 0)
        })
        root.addView(headerBox)

        fun buildMenuRow(
            title: String,
            subtitle: String,
            isDanger: Boolean = false,
            onClick: () -> Unit
        ): LinearLayout {
            return LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(
                    activity,
                    if (isDanger) FOREST_DANGER_BG else FOREST_SURFACE,
                    12f,
                    if (isDanger) FOREST_DANGER else FOREST_BORDER,
                    1f
                )
                setPadding(dp(activity, 14f), dp(activity, 11f), dp(activity, 14f), dp(activity, 11f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(activity, 8f) }
                addView(TextView(activity).apply {
                    text = title
                    textSize = 13.5f
                    typeface = EverydayTropicalTheme.sansBold(activity)
                    setTextColor(Color.parseColor(if (isDanger) FOREST_DANGER else FOREST_TEXT_PRIMARY))
                })
                addView(TextView(activity).apply {
                    text = subtitle
                    textSize = 11.5f
                    setTextColor(Color.parseColor(FOREST_TEXT_SECONDARY))
                    setPadding(0, dp(activity, 2f), 0, 0)
                })
                setOnClickListener {
                    runCatching { dialog.dismiss() }
                    onClick()
                }
            }
        }

        // 1. Account Settings
        root.addView(
            buildMenuRow(
                title = "Account Settings",
                subtitle = "Open Settings, Account & Preferences"
            ) {
                onOpenAccountSettings()
            }
        )

        // 2. My Profile
        root.addView(
            buildMenuRow(
                title = "My Profile",
                subtitle = "View account identity, role, link & sync status"
            ) {
                showMyProfileDialog(activity, isAdminMode)
            }
        )

        // 3. Sign Out
        root.addView(
            buildMenuRow(
                title = if (signedIn) "Sign Out" else "Sign In",
                subtitle = if (signedIn) "End current session (queued evidence stays protected)" else "Sign in to your StrictRecords account",
                isDanger = signedIn
            ) {
                if (signedIn) {
                    showSignOutConfirmationDialog(activity, onSignedOut)
                } else {
                    FirebaseCloudSettingsUi.showConfigDialog(activity) {
                        onSignedOut()
                    }
                }
            }
        )

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.TOP or Gravity.END)
            val maxW = minOf(
                (activity.resources.displayMetrics.widthPixels * 0.86f).toInt(),
                dp(activity, 340f)
            )
            setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT)
            attributes = attributes.apply {
                x = dp(activity, 12f)
                y = dp(activity, 64f)
            }
        }
        runCatching { dialog.show() }
    }

    fun showMyProfileDialog(
        activity: Activity,
        isAdminMode: Boolean
    ) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val (displayName, email) = resolveUserIdentity(activity)
        val signedIn = FirebaseAuthManager.isSignedIn(activity)
        val isAnon = FirebaseAuthManager.isAnonymous(activity)
        val roleLabel = when {
            isAdminMode -> "Parent / Admin"
            !signedIn -> "Signed Out"
            isAnon -> "Child (Guest)"
            else -> "Child Account"
        }
        val workspaceId = runCatching { FirebaseConfig.getWorkspaceId(activity) }.getOrDefault("")
        val pinnedByPair = runCatching { FirebaseConfig.isWorkspacePinnedByPairCode(activity) }.getOrDefault(false)
        val linkStatus = when {
            !signedIn -> "Not linked (signed out)"
            pinnedByPair && workspaceId.isNotBlank() -> "Linked to Parent Workspace ($workspaceId)"
            workspaceId.isNotBlank() -> "Standalone Workspace ($workspaceId)"
            else -> "Not linked"
        }
        val db = StrictRecordsLocalDb.getInstance(activity)
        val lastSync = db.getConfigValue("firebase_last_sync_at", "Never")
        val pendingCount = runCatching { SupabaseOutboxStore.getPendingCount(db) }.getOrDefault(0)
        val syncEnabled = FirebaseConfig.isCloudSyncEnabled(activity)
        val syncStatus = when {
            !signedIn -> "Paused (signed out)"
            !syncEnabled -> "Cloud Sync disabled"
            pendingCount > 0 -> "Active · $pendingCount queued · Last: $lastSync"
            else -> "Active · Up to date · Last: $lastSync"
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(activity, FOREST_BG, 20f, FOREST_BORDER, 1.2f)
            setPadding(dp(activity, 18f), dp(activity, 18f), dp(activity, 18f), dp(activity, 16f))
        }

        root.addView(TextView(activity).apply {
            text = "My Profile"
            textSize = 17f
            typeface = EverydayTropicalTheme.serifBold(activity)
            setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 12f) }
        })

        fun addFieldRow(label: String, value: String) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(activity, FOREST_SURFACE, 12f, FOREST_BORDER, 0.9f)
                setPadding(dp(activity, 12f), dp(activity, 9f), dp(activity, 12f), dp(activity, 9f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(activity, 8f) }
            }
            row.addView(TextView(activity).apply {
                text = label.uppercase(Locale.getDefault())
                textSize = 10f
                typeface = EverydayTropicalTheme.sansBold(activity)
                setTextColor(Color.parseColor(FOREST_GOLD))
            })
            row.addView(TextView(activity).apply {
                text = value
                textSize = 13f
                setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
                setPadding(0, dp(activity, 2f), 0, 0)
            })
            root.addView(row)
        }

        addFieldRow("Display Name", displayName)
        addFieldRow("Email", email)
        addFieldRow("Role", roleLabel)
        addFieldRow("Parent-Child Link", linkStatus)
        addFieldRow("Sync Status", syncStatus)

        root.addView(TextView(activity).apply {
            text = "Close"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
            gravity = Gravity.CENTER
            background = roundedBg(activity, FOREST_SURFACE, 12f, FOREST_BORDER, 1f)
            setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 12f), dp(activity, 10f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 6f) }
            setOnClickListener { runCatching { dialog.dismiss() } }
        })

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val widthPx = (activity.resources.displayMetrics.widthPixels * 0.88f).toInt()
            setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        runCatching { dialog.show() }
    }

    fun showSignOutConfirmationDialog(
        activity: Activity,
        onSignedOut: () -> Unit
    ) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(activity, FOREST_BG, 20f, FOREST_BORDER, 1.2f)
            setPadding(dp(activity, 18f), dp(activity, 18f), dp(activity, 18f), dp(activity, 16f))
        }

        root.addView(TextView(activity).apply {
            text = "Sign Out?"
            textSize = 17f
            typeface = EverydayTropicalTheme.serifBold(activity)
            setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 8f) }
        })

        root.addView(TextView(activity).apply {
            text = "Signing out ends your current authenticated session. Any queued evidence remains preserved locally and stays bound to your original account so it cannot upload under another user."
            textSize = 13f
            setTextColor(Color.parseColor(FOREST_TEXT_SECONDARY))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 16f) }
        })

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        btnRow.addView(TextView(activity).apply {
            text = "Cancel"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
            background = roundedBg(activity, FOREST_SURFACE, 10f, FOREST_BORDER, 1f)
            setPadding(dp(activity, 14f), dp(activity, 9f), dp(activity, 14f), dp(activity, 9f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(activity, 8f) }
            setOnClickListener { runCatching { dialog.dismiss() } }
        })
        btnRow.addView(TextView(activity).apply {
            text = "Sign Out"
            textSize = 13f
            typeface = EverydayTropicalTheme.sansBold(activity)
            setTextColor(Color.parseColor(FOREST_TEXT_PRIMARY))
            background = roundedBg(activity, FOREST_DANGER_BG, 10f, FOREST_DANGER, 1.1f)
            setPadding(dp(activity, 14f), dp(activity, 9f), dp(activity, 14f), dp(activity, 9f))
            setOnClickListener {
                runCatching { dialog.dismiss() }
                FirebaseAuthManager.signOut(activity)
                runCatching { FirebaseRealtimeSyncClient.disconnect("sign_out") }
                Toast.makeText(activity, "Signed out", Toast.LENGTH_SHORT).show()
                onSignedOut()
            }
        })
        root.addView(btnRow)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val widthPx = (activity.resources.displayMetrics.widthPixels * 0.88f).toInt()
            setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        runCatching { dialog.show() }
    }
}
