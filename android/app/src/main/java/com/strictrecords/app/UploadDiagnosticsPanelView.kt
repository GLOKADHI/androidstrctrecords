@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max

/**
 * Expandable Technical Diagnostics Panel (R6).
 *
 * Displays all 12 required diagnostic fields from [EvidencePipelineRecord] while
 * strictly sanitizing errors and never exposing auth tokens, API keys, private keys,
 * admin PINs, or raw biometric templates.
 */
class UploadDiagnosticsPanelView(
    context: Context,
    initiallyExpanded: Boolean = false
) : LinearLayout(context) {

    companion object {
        private val REGEX_BEARER = Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=\\-]+")
        private val REGEX_GOOGLE_API_KEY = Regex("AIza[A-Za-z0-9_\\-]{12,}")
        private val REGEX_QUERY_SECRET = Regex(
            "(?i)(access_token|id_token|refresh_token|device_token|deviceToken|api_key|apiKey|private_key|privateKey|secret|admin_pin|adminPin|pin|token|auth|key)=[^&\\s\"'\\]\\}]+"
        )
        private val REGEX_SENSITIVE_HEADER = Regex(
            "(?i)(authorization|x-device-token|x-api-key|x-admin-pin|x-auth-token|cookie|set-cookie)\\s*:\\s*[^\\r\\n]+"
        )
        private val REGEX_PEM_KEY = Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----")
        private val SENSITIVE_JSON_KEYS =
            "access_token|id_token|refresh_token|device_token|deviceToken|api_key|apiKey|private_key|privateKey|secret|admin_pin|adminPin|pin|token|auth|key|biometric_template|face_descriptor|embedding|descriptor"
        private val REGEX_JSON_ESCAPED_SECRET = Regex(
            "(?i)\\\\\"($SENSITIVE_JSON_KEYS)\\\\\"\\s*:\\s*(?:\\\\\"(?:\\\\\\\\.|[^\\\\\"])*\\\\\"|\\[(?:[^\\[\\]]|\\[[^\\]]*\\])*\\]|\\{(?:[^{}]|\\{[^}]*\\})*\\}|[^\\s,\\]\\}\\\\]+)"
        )
        private val REGEX_JSON_SECRET = Regex(
            "(?i)\"($SENSITIVE_JSON_KEYS)\"\\s*:\\s*(?:\"(?:\\\\.|[^\"\\\\])*\"|\\[(?:[^\\[\\]]|\\[[^\\]]*\\])*\\]|\\{(?:[^{}]|\\{[^}]*\\})*\\}|[^\\s,\\]\\}]+)"
        )

        @JvmStatic
        fun sanitizeDiagnosticError(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            var out = raw.trim()
            out = REGEX_PEM_KEY.replace(out, "[REDACTED_PRIVATE_KEY]")
            out = REGEX_BEARER.replace(out, "Bearer [REDACTED]")
            out = REGEX_GOOGLE_API_KEY.replace(out, "[REDACTED_API_KEY]")
            out = REGEX_QUERY_SECRET.replace(out) { mr ->
                if (mr.value.contains("[REDACTED_API_KEY")) mr.value else "${mr.groupValues[1]}=[REDACTED]"
            }
            out = REGEX_SENSITIVE_HEADER.replace(out) { mr -> "${mr.groupValues[1]}: [REDACTED]" }
            out = REGEX_JSON_ESCAPED_SECRET.replace(out) { mr -> "\\\"${mr.groupValues[1]}\\\":\\\"[REDACTED]\\\"" }
            out = REGEX_JSON_SECRET.replace(out) { mr -> "\"${mr.groupValues[1]}\":\"[REDACTED]\"" }
            return out
        }

        @JvmStatic
        fun formatTimestampIst(epochMs: Long, emptyLabel: String = "Pending"): String {
            if (epochMs <= 0L) return emptyLabel
            val fmt = SimpleDateFormat("dd MMM yyyy, hh:mm:ss a 'IST'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Kolkata")
            }
            return fmt.format(Date(epochMs))
        }

        @JvmStatic
        fun formatOriginalFileSize(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            if (safe == 0L) return "0 bytes"
            val formatted = NumberFormat.getIntegerInstance(Locale.US).format(safe)
            return "$formatted bytes (${ImageUploadTelemetry.formatBytes(safe)})"
        }
    }

    private var expanded: Boolean = initiallyExpanded
    private var onToggleListener: ((Boolean) -> Unit)? = null

    private val headerRow: LinearLayout
    private val toggleLabel: TextView
    private val bodyContainer: LinearLayout

    private val tvSubmissionId: TextView
    private val tvEvidenceId: TextView
    private val tvOriginalFileSize: TextView
    private val tvSha256: TextView
    private val tvUploadProvider: TextView
    private val tvCurrentStage: TextView
    private val tvRetryCount: TextView
    private val tvLastRequestTs: TextView
    private val tvLastAckTs: TextView
    private val tvLastError: TextView
    private val tvFirestoreDocRef: TextView
    private val tvAnalysisJobRef: TextView
    private val tvSyncFidelity: TextView

    init {
        orientation = VERTICAL
        tag = "sr_upload_diagnostics_panel"
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        val p = EverydayTropicalTheme.palette(context)
        background = cardDrawable(p.surfaceAlt, p.border, cornerDp = 10f)
        setPadding(dp(12), dp(10), dp(12), dp(10))

        headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "sr_diagnostics_toggle"
            minimumHeight = dp(36)
            isClickable = true
            isFocusable = true
            contentDescription = "Toggle technical diagnostics details"
        }
        headerRow.addView(TextView(context).apply {
            text = "Technical Diagnostics"
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        toggleLabel = TextView(context).apply {
            text = if (expanded) "Hide Details ▴" else "Show Details ▾"
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.accentGoldText))
        }
        headerRow.addView(toggleLabel)
        headerRow.setOnClickListener {
            setExpanded(!expanded)
            onToggleListener?.invoke(expanded)
        }
        addView(headerRow)

        bodyContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            tag = "sr_diagnostics_body"
            visibility = if (expanded) View.VISIBLE else View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        fun addFieldRow(label: String, valueTag: String, selectable: Boolean = false): TextView {
            val row = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(0, dp(3), 0, dp(3))
            }
            row.addView(TextView(context).apply {
                text = label
                textSize = 10.5f
                typeface = EverydayTropicalTheme.sansBold(context)
                setTextColor(Color.parseColor(p.textDim))
            })
            val valTv = TextView(context).apply {
                tag = valueTag
                text = "—"
                textSize = 11.5f
                typeface = EverydayTropicalTheme.monoRegular(context)
                setTextColor(Color.parseColor(p.textPrimary))
                if (selectable) setTextIsSelectable(true)
            }
            row.addView(valTv)
            bodyContainer.addView(row)
            return valTv
        }

        tvSubmissionId = addFieldRow("Submission ID", "sr_diag_submission_id", selectable = true)
        tvEvidenceId = addFieldRow("Evidence ID", "sr_diag_evidence_id", selectable = true)
        tvOriginalFileSize = addFieldRow("Original File Size", "sr_diag_original_file_size")
        tvSha256 = addFieldRow("SHA-256 Checksum", "sr_diag_sha256", selectable = true)
        tvUploadProvider = addFieldRow("Upload Provider", "sr_diag_upload_provider")
        tvSyncFidelity = addFieldRow("Sync Fidelity", "sr_diag_sync_fidelity")
        tvCurrentStage = addFieldRow("Current Stage", "sr_diag_current_stage")
        tvRetryCount = addFieldRow("Retry Count", "sr_diag_retry_count")
        tvLastRequestTs = addFieldRow("Last Request Timestamp", "sr_diag_last_request_ts")
        tvLastAckTs = addFieldRow("Last Acknowledgement Timestamp", "sr_diag_last_ack_ts")
        tvLastError = addFieldRow("Last Error (Redacted)", "sr_diag_last_error")
        tvFirestoreDocRef = addFieldRow("Firestore Document Reference", "sr_diag_firestore_doc_ref", selectable = true)
        tvAnalysisJobRef = addFieldRow("Analysis Job Reference", "sr_diag_analysis_job_ref", selectable = true)

        addView(bodyContainer)
    }

    fun isExpanded(): Boolean = expanded

    fun setExpanded(expand: Boolean) {
        expanded = expand
        bodyContainer.visibility = if (expand) View.VISIBLE else View.GONE
        toggleLabel.text = if (expand) "Hide Details ▴" else "Show Details ▾"
    }

    fun setOnToggleListener(listener: ((Boolean) -> Unit)?) {
        onToggleListener = listener
    }

    fun bind(record: EvidencePipelineRecord) {
        val p = EverydayTropicalTheme.palette(context)
        tvSubmissionId.text = record.submissionId.ifBlank { "—" }
        tvEvidenceId.text = record.evidenceId.ifBlank { "—" }
        tvOriginalFileSize.text = formatOriginalFileSize(record.originalByteSize)
        tvSha256.text = record.originalSha256.ifBlank { "Pending" }

        val providerText = buildString {
            append(record.transport.provider.name)
            if (record.storageMode.isNotBlank()) append(" (${record.storageMode})")
        }
        tvUploadProvider.text = providerText

        tvSyncFidelity.text = when (record.transport.syncFidelity) {
            FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL ->
                "ORIGINAL_EVIDENCE_SYNCED (Exact original)"
            FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW ->
                "INLINE_PREVIEW_SYNCED (Preview Synced · Original Retained Locally)"
            else -> if (record.fullOriginalUploaded) "ORIGINAL_EVIDENCE_SYNCED" else "Pending sync"
        }

        tvCurrentStage.text = "Stage ${record.currentStage.stepNumber}/7: ${record.currentStage.displayName}"
        tvRetryCount.text = if (record.retryRequired) {
            "${record.retryCount} / ${record.maxAutoRetries} (Retry required)"
        } else {
            "${record.retryCount} / ${record.maxAutoRetries}"
        }
        tvLastRequestTs.text = formatTimestampIst(record.lastRequestAtMs, emptyLabel = "Not requested yet")
        tvLastAckTs.text = formatTimestampIst(record.acknowledgedAtMs, emptyLabel = "Pending")

        val sanitizedErr = sanitizeDiagnosticError(record.lastError)
        tvLastError.text = sanitizedErr.ifBlank { "None" }
        tvLastError.setTextColor(Color.parseColor(if (sanitizedErr.isNotBlank()) p.error else p.textSecondary))

        tvFirestoreDocRef.text = record.firestoreDocRef.ifBlank {
            val ws = runCatching { FirebaseConfig.getWorkspaceId(context) }.getOrDefault("")
            if (ws.isNotBlank() && record.submissionId.isNotBlank()) {
                "workspaces/$ws/evidence/${FirebaseFirestoreSyncEngine.sanitizeDocumentId(record.submissionId)} (pending)"
            } else {
                "Pending"
            }
        }
        tvAnalysisJobRef.text = record.aiJob?.let { job ->
            val errSuffix = if (job.errorMessage.isNotBlank()) {
                " — ${sanitizeDiagnosticError(job.errorMessage)}"
            } else ""
            "${job.jobId} (${job.processingState})$errSuffix"
        } ?: "Not queued yet (requires Stage 3/4 ack)"
    }

    fun bindFromBatchItem(item: ImageUploadItemProgress, snapshot: BatchUploadProgressSnapshot?) {
        val p = EverydayTropicalTheme.palette(context)
        tvSubmissionId.text = item.submissionId.ifBlank { "—" }
        tvEvidenceId.text = item.evidenceId.ifBlank { "—" }
        tvOriginalFileSize.text = formatOriginalFileSize(item.totalBytes)
        tvSha256.text = "Pending local hash"
        tvUploadProvider.text = item.uploadProvider.name
        tvSyncFidelity.text = when (item.syncFidelity) {
            FirestoreInlineEvidenceCodec.SYNC_FIDELITY_ORIGINAL -> "ORIGINAL_EVIDENCE_SYNCED"
            FirestoreInlineEvidenceCodec.SYNC_FIDELITY_PREVIEW -> "INLINE_PREVIEW_SYNCED (Preview Synced · Original Retained Locally)"
            else -> if (item.fullOriginalUploaded) "ORIGINAL_EVIDENCE_SYNCED" else "Pending sync"
        }
        tvCurrentStage.text = "Stage ${item.pipelineStage.stepNumber}/7: ${item.pipelineStage.displayName}"
        tvRetryCount.text = "${item.retryCount} / ${ImageUploadTelemetry.MAX_AUTO_RETRIES_BEFORE_FAILED}"
        tvLastRequestTs.text = formatTimestampIst(item.lastProgressAtMs, emptyLabel = "Not requested yet")
        tvLastAckTs.text = if (item.serverAcknowledgement.isNotBlank()) "Confirmed" else "Pending"

        val sanitizedErr = sanitizeDiagnosticError(item.lastError)
        tvLastError.text = sanitizedErr.ifBlank { "None" }
        tvLastError.setTextColor(Color.parseColor(if (sanitizedErr.isNotBlank()) p.error else p.textSecondary))

        tvFirestoreDocRef.text = if (item.serverAcknowledgement.isNotBlank()) item.serverAcknowledgement else "Pending"
        tvAnalysisJobRef.text = if (item.aiProvider.isNotBlank()) {
            "ai_${item.submissionId}_${item.evidenceId} (${item.aiProvider})"
        } else {
            "Not queued yet"
        }
    }

    private fun cardDrawable(
        fillHex: String,
        strokeHex: String,
        cornerDp: Float = 10f
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            cornerDp,
            context.resources.displayMetrics
        )
        setColor(Color.parseColor(fillHex))
        setStroke(max(1, dp(1)), Color.parseColor(strokeHex))
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
