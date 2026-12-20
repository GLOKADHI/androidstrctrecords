@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors

/** Native picker/share target. Imported facts are never scheduled without an explicit review action. */
class PrebookingImportActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: FrameLayout
    private lateinit var shell: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private lateinit var dynamicContainer: LinearLayout
    private lateinit var progress: TextView
    private lateinit var action: LinearLayout
    private lateinit var timezoneInput: EditText
    private val typeChips = mutableMapOf<String, TextView>()

    private var kind = "COLLEGE_ATTENDANCE"
    private var busy = false
    private var imported: JSONObject? = null
    private var attachments = emptyList<PrebookingClient.Attachment>()
    private val reviews = mutableListOf<Review>()
    private var reviewed: CheckBox? = null
    private var requestId = UUID.randomUUID().toString()
    private var latestRecords = JSONArray()

    private data class Review(
        val record: JSONObject,
        val selected: CheckBox,
        val editors: Map<String, () -> String>,
        val manualEndCheck: CheckBox?,
        val update: () -> JSONObject?
    )

    private data class ForestColors(
        val bg: String,
        val surface: String,
        val surfaceElevated: String,
        val inputBg: String,
        val border: String,
        val borderSoft: String,
        val emerald: String,
        val gold: String,
        val textPrimary: String,
        val textSecondary: String,
        val textMuted: String,
        val error: String,
        val success: String
    )

    private fun colors(): ForestColors {
        val pal = EverydayTropicalTheme.palette(this)
        return if (pal.isLight) {
            ForestColors(
                bg = pal.bg,
                surface = pal.surfaceSolid,
                surfaceElevated = pal.surfaceLow,
                inputBg = pal.surfaceLow,
                border = pal.border,
                borderSoft = pal.borderInput,
                emerald = pal.green,
                gold = pal.accentGoldText,
                textPrimary = pal.textPrimary,
                textSecondary = pal.textSecondary,
                textMuted = pal.textDim,
                error = pal.error,
                success = pal.green
            )
        } else {
            ForestColors(
                bg = StrictRecordsDesignSystem.Tokens.FOREST_BG,
                surface = StrictRecordsDesignSystem.Tokens.SURFACE,
                surfaceElevated = StrictRecordsDesignSystem.Tokens.ELEVATED_SURFACE,
                inputBg = StrictRecordsDesignSystem.Tokens.SECONDARY_BG,
                border = StrictRecordsDesignSystem.Tokens.BORDER,
                borderSoft = StrictRecordsDesignSystem.Tokens.BORDER_SOFT,
                emerald = StrictRecordsDesignSystem.Tokens.PRIMARY_EMERALD,
                gold = StrictRecordsDesignSystem.Tokens.PRIMARY_GOLD,
                textPrimary = StrictRecordsDesignSystem.Tokens.TEXT_PRIMARY,
                textSecondary = StrictRecordsDesignSystem.Tokens.TEXT_SECONDARY,
                textMuted = StrictRecordsDesignSystem.Tokens.TEXT_MUTED,
                error = StrictRecordsDesignSystem.Tokens.STATUS_ERROR,
                success = StrictRecordsDesignSystem.Tokens.STATUS_SUCCESS
            )
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(EverydayTropicalTheme.compactDisplayContext(newBase))
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }

    private fun cardContainer(
        elevated: Boolean = false,
        goldBorder: Boolean = false,
        topMarginDp: Int = 0,
        bottomMarginDp: Int = 10
    ): LinearLayout {
        val c = colors()
        return column().apply {
            background = StrictRecordsDesignSystem.surfaceDrawable(
                context = this@PrebookingImportActivity,
                fillHex = if (elevated) c.surfaceElevated else c.surface,
                strokeHex = if (goldBorder) c.gold else c.borderSoft,
                cornerDp = StrictRecordsDesignSystem.Tokens.RADIUS_CARD_DP
            )
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(topMarginDp)
                bottomMargin = dp(bottomMarginDp)
            }
        }
    }

    private fun styledText(
        value: String,
        size: Float = 13.5f,
        muted: Boolean = false,
        bold: Boolean = false,
        serif: Boolean = false,
        colorHex: String? = null
    ): TextView {
        val c = colors()
        return TextView(this).apply {
            text = value
            textSize = size
            typeface = when {
                serif -> EverydayTropicalTheme.serifBold(this@PrebookingImportActivity)
                bold -> EverydayTropicalTheme.sansBold(this@PrebookingImportActivity)
                else -> EverydayTropicalTheme.sansRegular(this@PrebookingImportActivity)
            }
            setTextColor(Color.parseColor(colorHex ?: if (muted) c.textSecondary else c.textPrimary))
            setPadding(0, dp(3), 0, dp(3))
        }
    }

    private fun styledInput(value: String, description: String, singleLine: Boolean = false): EditText {
        val c = colors()
        return EditText(this).apply {
            setText(value)
            textSize = 14.5f
            typeface = EverydayTropicalTheme.sansRegular(this@PrebookingImportActivity)
            setTextColor(Color.parseColor(c.textPrimary))
            setHintTextColor(Color.parseColor(c.textMuted))
            isSingleLine = singleLine
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = StrictRecordsDesignSystem.surfaceDrawable(
                context = this@PrebookingImportActivity,
                fillHex = c.inputBg,
                strokeHex = c.borderSoft,
                cornerDp = StrictRecordsDesignSystem.Tokens.RADIUS_CONTROL_DP
            )
            contentDescription = description
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(6)
            }
        }
    }

    private fun srActionButton(
        label: String,
        variant: StrictRecordsDesignSystem.ButtonVariant = StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
        topMarginDp: Int = 6,
        bottomMarginDp: Int = 2,
        clicked: () -> Unit
    ): LinearLayout {
        return StrictRecordsDesignSystem.srButton(
            context = this,
            label = label,
            variant = variant,
            debounceMs = 350L
        ) {
            if (!busy) clicked()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(topMarginDp)
                bottomMargin = dp(bottomMarginDp)
            }
        }
    }

    private fun setSrButtonText(btn: LinearLayout, label: String) {
        for (i in 0 until btn.childCount) {
            val child = btn.getChildAt(i)
            if (child is TextView) {
                child.text = label
                break
            }
        }
    }

    private fun setSrButtonEnabled(btn: LinearLayout, enabled: Boolean) {
        btn.isEnabled = enabled
        btn.isClickable = enabled
        btn.alpha = if (enabled) 1f else 0.55f
    }

    private fun applySystemBars() {
        val isLight = EverydayTropicalTheme.isLight(this)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.decorView.post {
                runCatching {
                    window.insetsController?.setSystemBarsAppearance(if (isLight) mask else 0, mask)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        EverydayTropicalTheme.ensureInitialized(this)
        applySystemBars()

        kind = intent.getStringExtra("PREBOOK_KIND")
            ?.takeIf { it in setOf("MOVIE", "EXAM", "TRAVEL", "COLLEGE_ATTENDANCE") }
            ?: "COLLEGE_ATTENDANCE"

        val c = colors()
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(c.bg))
        }

        shell = column().apply {
            setPadding(dp(14), dp(8), dp(14), dp(12))
        }

        val (sectionTitle, sectionSubtitle, heroTag) = when (kind) {
            "MOVIE" -> Triple(
                "Movie Prebooking",
                "Cinema plan, showtime, ticket evidence & booking timeline",
                "CINEMATIC BOOKING"
            )
            "TRAVEL" -> Triple(
                "Travel Booking",
                "Journey route, transport, document extraction & emergency travel",
                "JOURNEY MANAGEMENT"
            )
            else -> Triple(
                "College & Exam",
                "Academic attendance, exam schedule, hall ticket & proof review",
                "ACADEMIC EXPERIENCE"
            )
        }
        val header = StrictRecordsDesignSystem.srPageHeader(
            context = this,
            title = sectionTitle,
            subtitle = sectionSubtitle,
            onBack = { finish() }
        )
        shell.addView(header)
        shell.addView(TextView(this).apply {
            text = heroTag
            textSize = 10f
            letterSpacing = 0.08f
            typeface = EverydayTropicalTheme.sansBold(this@PrebookingImportActivity)
            setTextColor(Color.parseColor(when (kind) {
                "MOVIE" -> "#D9B56D"
                "TRAVEL" -> "#82B4A0"
                else -> "#82C77D"
            }))
            setPadding(dp(4), dp(2), dp(4), dp(6))
        })

        scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        body = column().apply {
            setPadding(0, dp(2), 0, dp(8))
        }
        scroll.addView(body)
        shell.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        root.setOnApplyWindowInsetsListener { _, insets ->
            val topInset: Int
            val bottomInset: Int
            val leftInset: Int
            val rightInset: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val top = insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
                val bottom = insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.ime())
                topInset = top.top
                bottomInset = bottom.bottom
                leftInset = top.left
                rightInset = top.right
            } else {
                @Suppress("DEPRECATION")
                topInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottomInset = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION")
                leftInset = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                rightInset = insets.systemWindowInsetRight
            }
            shell.setPadding(
                dp(14) + leftInset,
                topInset + dp(8),
                dp(14) + rightInset,
                bottomInset + dp(12)
            )
            insets
        }

        // 1. Status banner card
        val statusCard = cardContainer(elevated = true, goldBorder = false, bottomMarginDp = 10)
        statusCard.addView(
            StrictRecordsDesignSystem.srStatusBadge(
                context = this,
                label = "LOCAL EVIDENCE REVIEW",
                tone = StrictRecordsDesignSystem.StatusTone.INFO
            )
        )
        progress = styledText(
            value = "Import a supplied attachment, review its source, then confirm. No mailbox access is used.",
            size = 13f,
            muted = true
        ).apply {
            setPadding(0, dp(6), 0, 0)
        }
        statusCard.addView(progress)
        body.addView(statusCard)

        // 2. Booking category & document timezone card
        val setupCard = cardContainer(bottomMarginDp = 10)
        setupCard.addView(StrictRecordsDesignSystem.srSectionHeader(this, "Booking Category"))
        val typesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }
        val categories = listOf(
            "COLLEGE_ATTENDANCE" to "College / Exam",
            "MOVIE" to "Movie",
            "TRAVEL" to "Travel"
        )
        categories.forEachIndexed { index, (value, label) ->
            val selected = kind == value || (value == "COLLEGE_ATTENDANCE" && kind == "EXAM")
            val chip = StrictRecordsDesignSystem.srNavigationChip(this, label, selected) {
                if (!busy) {
                    kind = value
                    imported = null
                    requestId = UUID.randomUUID().toString()
                    setSrButtonText(action, "Extract with Gemma")
                    updateTypeChips()
                }
            }
            typeChips[value] = chip
            typesRow.addView(
                chip,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index < categories.lastIndex) marginEnd = dp(6)
                }
            )
        }
        setupCard.addView(typesRow)

        setupCard.addView(styledText("Document timezone", size = 12f, muted = true, bold = true))
        timezoneInput = styledInput(
            value = "Asia/Kolkata",
            description = "Document timezone when the source has no timezone",
            singleLine = true
        )
        setupCard.addView(timezoneInput)
        body.addView(setupCard)

        // 3. Attachments & Extraction card
        val sourceCard = cardContainer(bottomMarginDp = 10)
        sourceCard.addView(StrictRecordsDesignSystem.srSectionHeader(this, "Source Attachments"))
        sourceCard.addView(
            styledText(
                value = "PDF, JPG/PNG/WEBP, DOCX/XLSX, CSV, ICS and EML. Legacy DOC/MSG require a configured PC parser. Up to 10 files, 25 MiB each and 60 MiB total.",
                size = 12f,
                muted = true
            )
        )
        sourceCard.addView(
            srActionButton(
                label = "Choose attachments",
                variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                topMarginDp = 8,
                bottomMarginDp = 4
            ) { choose() }
        )
        action = srActionButton(
            label = "Extract with Gemma",
            variant = StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
            topMarginDp = 6,
            bottomMarginDp = 2
        ) {
            if (imported == null) extract() else confirm()
        }
        sourceCard.addView(action)
        body.addView(sourceCard)

        // 4. Dynamic review / confirmed timeline container
        dynamicContainer = column().apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        body.addView(dynamicContainer)

        // 5. Timeline & Document Capture section card
        val toolsCard = cardContainer(elevated = false, goldBorder = true, topMarginDp = 2, bottomMarginDp = 6)
        toolsCard.addView(StrictRecordsDesignSystem.srSectionHeader(this, "Document Capture & Timeline"))
        toolsCard.addView(
            styledText(
                value = "Synchronize confirmed schedules or save a complete image of this prebooking page.",
                size = 12f,
                muted = true
            )
        )
        toolsCard.addView(
            srActionButton(
                label = "Refresh confirmed timeline",
                variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                topMarginDp = 8,
                bottomMarginDp = 4
            ) { loadTimeline() }
        )

        root.addView(shell)
        setContentView(root)

        // Attach FullPageCapture and place its button inside the Document Capture card rather than floating.
        FullPageCapture.attach(this, root, scroll) { "prebooking-$kind" }
        val captureBtn = (root.getChildAt(root.childCount - 1) as? TextView)
        if (captureBtn != null && captureBtn.parent === root) {
            root.removeView(captureBtn)
            captureBtn.text = "Capture Page"
            captureBtn.textSize = 13f
            captureBtn.typeface = EverydayTropicalTheme.sansBold(this)
            captureBtn.setTextColor(Color.parseColor(c.gold))
            captureBtn.elevation = 0f
            captureBtn.minHeight = dp(48)
            captureBtn.background = StrictRecordsDesignSystem.surfaceDrawable(
                context = this,
                fillHex = c.inputBg,
                strokeHex = c.gold,
                cornerDp = StrictRecordsDesignSystem.Tokens.RADIUS_CONTROL_DP
            )
            StrictRecordsDesignSystem.Motion.applySubtlePressFeedback(captureBtn, this)
            toolsCard.addView(
                captureBtn,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(6)
                }
            )
        }
        body.addView(toolsCard)

        val supplied = mutableListOf<Uri>()
        if (intent.action == Intent.ACTION_SEND) {
            intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { supplied.add(it) }
        }
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            supplied.addAll(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList())
        }
        if (intent.action == Intent.ACTION_VIEW) {
            intent.data?.let { supplied.add(it) }
        }
        if (supplied.isNotEmpty()) retain(supplied) else restoreDraft()
        ExamProtectionManager.scheduleSync(this)
    }

    private fun updateTypeChips() {
        val pal = EverydayTropicalTheme.palette(this)
        typeChips.forEach { (value, chip) ->
            val selected = kind == value || (value == "COLLEGE_ATTENDANCE" && kind == "EXAM")
            chip.setTextColor(Color.parseColor(if (selected) pal.onForest else pal.textPrimary))
            chip.background = StrictRecordsDesignSystem.surfaceDrawable(
                context = this,
                fillHex = if (selected) pal.green else pal.surfaceSolid,
                strokeHex = if (selected) pal.green else pal.border,
                cornerDp = StrictRecordsDesignSystem.Tokens.RADIUS_CHIP_DP
            )
        }
    }

    private fun choose() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf(
                        "application/pdf",
                        "image/jpeg",
                        "image/png",
                        "image/webp",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/msword",
                        "text/csv",
                        "text/calendar",
                        "application/ics",
                        "message/rfc822",
                        "application/vnd.ms-outlook"
                    )
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            9817
        )
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != 9817 || result != RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
        }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        retain(uris)
    }

    private fun runJob(message: String, job: () -> Unit) {
        if (busy) return
        busy = true
        setSrButtonEnabled(action, false)
        progress.text = message
        io.execute {
            try {
                job()
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isFinishing) {
                        progress.text = e.message ?: "Operation failed. Originals remain available."
                    }
                }
            } finally {
                runOnUiThread {
                    busy = false
                    setSrButtonEnabled(action, true)
                }
            }
        }
    }

    private fun retain(uris: List<Uri>) = runJob("Preserving original attachments…") {
        require(uris.size in 1..10) { "Select 1–10 attachments" }
        val files = uris.distinct().map { PrebookingClient.retain(applicationContext, it) }
        require(files.sumOf { it.original.length() } <= 60L * 1024 * 1024) { "Batch exceeds 60 MiB" }
        attachments = files
        imported = null
        requestId = UUID.randomUUID().toString()
        runOnUiThread {
            progress.text = "Status: Evidence Uploaded\n" +
                files.joinToString("\n") { it.name + " · original retained" }
            setSrButtonText(action, "Extract with Gemma")
        }
    }

    private fun extract() {
        if (attachments.isEmpty()) {
            progress.text = "Choose at least one attachment first."
            return
        }
        val zone = timezoneInput.text.toString().trim()
        val selectedKind = kind
        runJob("Status: Gemma Processing… reading original document evidence") {
            latestRecords = PrebookingClient.sync(applicationContext).optJSONArray("records") ?: JSONArray()
            val report = PrebookingClient.import(applicationContext, selectedKind, attachments, zone)
            imported = report
            requestId = UUID.randomUUID().toString()
            runOnUiThread {
                if (!isFinishing) {
                    render(report)
                    saveDraft()
                }
            }
        }
    }

    private fun render(report: JSONObject) {
        val c = colors()
        reviews.clear()
        reviewed = null
        dynamicContainer.removeAllViews()

        val records = report.optJSONArray("records") ?: JSONArray()
        progress.text = report.optString("error").takeUnless { it.isBlank() || it == "null" }
            ?: "Status: Details Extracted · Awaiting Confirmation\n${records.length()} record(s). Select up to ${if (kind == "EXAM") 4 else 20}; review actual start and end separately from reporting time."

        dynamicContainer.addView(StrictRecordsDesignSystem.srSectionHeader(this, "Extracted Records"))

        for (i in 0 until records.length()) {
            val record = records.getJSONObject(i)
            val facts = record.optJSONObject("fields") ?: JSONObject()
            val card = cardContainer(bottomMarginDp = 12)

            val select = CheckBox(this).apply {
                text = "Select record ${i + 1} · ${record.optString("status")}"
                textSize = 14f
                typeface = EverydayTropicalTheme.sansBold(this@PrebookingImportActivity)
                setTextColor(Color.parseColor(c.emerald))
                buttonTintList = ColorStateList.valueOf(Color.parseColor(c.emerald))
            }
            card.addView(select)

            val existing = (0 until latestRecords.length())
                .map { latestRecords.getJSONObject(it) }
                .filter { it.optString("kind") == kind && it.optString("status") != "CANCELLED" }
            val update = Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@PrebookingImportActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    listOf("Create a new booking") + existing.map {
                        "Update ${it.optString("start")} · ${it.optString("booking_id")}"
                    }
                )
                contentDescription = "Create new or update an existing booking"
                background = StrictRecordsDesignSystem.surfaceDrawable(
                    context = this@PrebookingImportActivity,
                    fillHex = c.inputBg,
                    strokeHex = c.borderSoft,
                    cornerDp = StrictRecordsDesignSystem.Tokens.RADIUS_CONTROL_DP
                )
                minimumHeight = dp(44)
                setPadding(dp(8), dp(4), dp(8), dp(4))
            }
            if (existing.isNotEmpty()) {
                card.addView(styledText("Schedule identity", size = 12f, muted = true, bold = true))
                card.addView(update)
            }

            var manualEndCheck: CheckBox? = null
            if (kind in setOf("EXAM", "COLLEGE_ATTENDANCE")) {
                val isManualDefault = record.optBoolean("is_manual_end") ||
                    facts.optJSONObject("is_manual_end")?.optBoolean("value") == true ||
                    facts.optJSONObject("end")?.optString("normalized")?.startsWith("UNKNOWN") == true ||
                    facts.optJSONObject("end")?.optString("value")?.contains("MANUAL") == true
                manualEndCheck = CheckBox(this).apply {
                    text = "Manual End (Unknown end time — session remains active until END EXAM is tapped)"
                    textSize = 12f
                    typeface = EverydayTropicalTheme.sansRegular(this@PrebookingImportActivity)
                    setTextColor(Color.parseColor(c.gold))
                    buttonTintList = ColorStateList.valueOf(Color.parseColor(c.gold))
                    isChecked = isManualDefault
                }
                card.addView(manualEndCheck)
            }

            val keys = linkedSetOf("start", "end")
            keys.addAll(
                when (kind) {
                    "EXAM", "COLLEGE_ATTENDANCE" -> listOf(
                        "exam_name", "organization", "institution", "venue",
                        "interview_date", "additional_instructions", "reporting_time"
                    )
                    "MOVIE" -> listOf("movie_title", "cinema_name", "venue")
                    else -> listOf("origin", "destination", "origin_terminal", "destination_terminal")
                }
            )
            facts.keys().forEach { keys.add(it) }

            val editors = linkedMapOf<String, () -> String>()
            for (key in keys) {
                if (key == "is_manual_end") continue
                val fact = facts.optJSONObject(key) ?: JSONObject()
                val value = fact.optString("draft_value", fact.optString("normalized"))
                    .takeUnless { it == "null" }
                    .orEmpty()
                card.addView(
                    styledText(
                        value = when (key) {
                            "start" -> "Actual start"
                            "end" -> "Actual end"
                            "interview_date" -> "Interview date (instructions)"
                            else -> key.replace('_', ' ').replaceFirstChar { it.uppercase() }
                        },
                        size = 12f,
                        muted = true,
                        bold = true
                    )
                )
                if (key == "start" || key == "end") {
                    val zoneName = facts.optJSONObject(
                        if (kind == "TRAVEL") {
                            if (key == "start") "departure_timezone" else "arrival_timezone"
                        } else {
                            "timezone"
                        }
                    )?.optString("normalized")
                        ?.takeIf { it in TimeZone.getAvailableIDs() }
                        ?: report.optString("default_timezone", "Asia/Kolkata")
                    val timeGetter = timeEditor(card, value, TimeZone.getTimeZone(zoneName))
                    editors[key] = {
                        if (key == "end" && manualEndCheck?.isChecked == true) "UNKNOWN — MANUAL END"
                        else timeGetter()
                    }
                } else {
                    val input = styledInput(value, key.replace('_', ' '))
                    card.addView(input)
                    editors[key] = { input.text.toString().trim() }
                }
                if (fact.has("document_id")) {
                    val confidenceLabel = if (fact.optBoolean("uncertain")) {
                        "Needs review"
                    } else {
                        "${(fact.optDouble("confidence") * 100).toInt()}% confidence"
                    }
                    card.addView(
                        styledText(
                            value = "${fact.optString("filename")} · Page ${fact.optInt("page")} · $confidenceLabel",
                            size = 11f,
                            muted = true,
                            colorHex = if (fact.optBoolean("uncertain")) c.gold else c.textMuted
                        )
                    )
                }
            }

            val source = facts.keys().asSequence().mapNotNull { facts.optJSONObject(it) }
                .firstOrNull { it.has("document_id") }
            if (source != null) {
                card.addView(
                    srActionButton(
                        label = "View original source page",
                        variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                        topMarginDp = 8
                    ) { showSource(report, source) }
                )
            }

            dynamicContainer.addView(card)
            reviews.add(
                Review(record, select, editors, manualEndCheck) {
                    existing.getOrNull(update.selectedItemPosition - 1)
                }
            )
        }

        val confirmCard = cardContainer(elevated = true, goldBorder = true, bottomMarginDp = 10)
        reviewed = CheckBox(this).apply {
            text = "I reviewed the selected original records and want to create their schedules."
            textSize = 13.5f
            typeface = EverydayTropicalTheme.sansRegular(this@PrebookingImportActivity)
            setTextColor(Color.parseColor(c.textPrimary))
            buttonTintList = ColorStateList.valueOf(Color.parseColor(c.emerald))
        }
        confirmCard.addView(reviewed)
        confirmCard.addView(
            srActionButton(
                label = "Confirm selected schedules",
                variant = StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
                topMarginDp = 8
            ) { confirm() }
        )
        dynamicContainer.addView(confirmCard)
        setSrButtonText(action, "Confirm selected schedules")
    }

    private fun timeEditor(parent: LinearLayout, value: String, tz: TimeZone): () -> String {
        val cal = Calendar.getInstance(tz)
        var hasDate = false
        var hasTime = false
        if (value.isNotBlank()) {
            val parsed = StrictRecordsLocalDb.getInstance(this).parseIsoToMs(value)
            if (parsed > 0) {
                cal.timeInMillis = parsed
                hasDate = true
                hasTime = true
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val dateBtn = StrictRecordsDesignSystem.srButton(
            context = this,
            label = "Select date",
            variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
            debounceMs = 200L
        ) {}
        val timeBtn = StrictRecordsDesignSystem.srButton(
            context = this,
            label = "Select time",
            variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
            debounceMs = 200L
        ) {}

        fun show() {
            setSrButtonText(
                dateBtn,
                if (hasDate) SimpleDateFormat("dd MMM yyyy", Locale.US).apply { timeZone = tz }.format(cal.time)
                else "Select date"
            )
            setSrButtonText(
                timeBtn,
                if (hasTime) SimpleDateFormat("h:mm a", Locale.US).apply { timeZone = tz }.format(cal.time)
                else "Select time"
            )
        }

        dateBtn.setOnClickListener {
            DatePickerDialog(
                this,
                { _, y, m, d ->
                    cal.set(y, m, d)
                    hasDate = true
                    show()
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }
        timeBtn.setOnClickListener {
            TimePickerDialog(
                this,
                { _, h, m ->
                    cal.set(Calendar.HOUR_OF_DAY, h)
                    cal.set(Calendar.MINUTE, m)
                    cal.set(Calendar.SECOND, 0)
                    cal.set(Calendar.MILLISECOND, 0)
                    hasTime = true
                    show()
                },
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE),
                false
            ).show()
        }

        row.addView(
            dateBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        )
        row.addView(
            timeBtn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        parent.addView(row)
        parent.addView(styledText(tz.id, size = 11f, muted = true))
        show()

        return {
            if (!hasDate || !hasTime) ""
            else SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
                timeZone = tz
                isLenient = false
            }.format(cal.time)
        }
    }

    private fun showSource(report: JSONObject, source: JSONObject) {
        val content = column()
        val loading = styledText("Loading the original source page…")
        content.addView(loading)
        val dialog = AlertDialog.Builder(this)
            .setTitle("${source.optString("filename")} · Page ${source.optInt("page")}")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("Close", null)
            .create()
        dialog.show()
        io.execute {
            try {
                val result = PrebookingClient.sourcePage(
                    applicationContext,
                    report.getString("import_id"),
                    source.getString("document_id"),
                    source.getInt("page")
                )
                val image = result.first?.let { bytes ->
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
                    BitmapFactory.decodeByteArray(
                        bytes,
                        0,
                        bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample }
                    )
                }
                runOnUiThread {
                    if (!dialog.isShowing) {
                        image?.recycle()
                        return@runOnUiThread
                    }
                    content.removeAllViews()
                    if (image != null) {
                        content.addView(
                            ImageView(this).apply {
                                setImageBitmap(image)
                                adjustViewBounds = true
                            }
                        )
                        dialog.setOnDismissListener { image.recycle() }
                    } else {
                        content.addView(styledText(result.second).apply { setTextIsSelectable(true) })
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (dialog.isShowing) {
                        loading.text = e.message ?: "Source page unavailable. Original remains retained."
                    }
                }
            }
        }
    }

    private fun confirm() {
        val report = imported ?: return
        val selected = reviews.filter { it.selected.isChecked }
        val maxAllowed = if (kind in setOf("EXAM", "COLLEGE_ATTENDANCE")) 4 else 20
        if (selected.isEmpty() || selected.size > maxAllowed || reviewed?.isChecked != true) {
            progress.text = "Select the permitted records and confirm that you reviewed their original details."
            return
        }
        val payload = JSONArray()
        for (review in selected) {
            val fields = review.record.getJSONObject("fields")
            val corrections = JSONObject()
            val isManual = review.manualEndCheck?.isChecked == true
            if (isManual) {
                corrections.put("is_manual_end", true)
                corrections.put("end", "UNKNOWN — MANUAL END")
            }
            for ((key, read) in review.editors) {
                if (isManual && key == "end") continue
                val value = read()
                val old = fields.optJSONObject(key)
                if (value != old?.optString("normalized").orEmpty() || old?.optBoolean("uncertain") == true) {
                    corrections.put(key, value)
                }
            }
            val item = JSONObject()
                .put("candidate_id", review.record.getString("candidate_id"))
                .put("corrections", corrections)
                .put("is_manual_end", isManual)
            review.update()?.let {
                item.put("booking_id", it.getString("booking_id"))
                    .put("expected_version", it.getInt("version"))
            }
            payload.put(item)
        }
        if (kind == "TRAVEL") {
            val restriction = StrictRecordsLocalDb.getInstance(this).getTravelPrebookingRestriction()
            if (restriction.isRestricted) {
                progress.text = "Travel prebooking is restricted until ${restriction.lockUntilDateStr} after consecutive missed proofs."
                return
            }
        }
        saveDraft()
        runJob("Submitting the reviewed schedules to the authoritative backend…") {
            val result = PrebookingClient.request(
                applicationContext,
                "/api/prebooking/confirm",
                JSONObject()
                    .put("import_id", report.getString("import_id"))
                    .put("request_id", requestId)
                    .put("opted_in", true)
                    .put("selections", payload)
            )
            val state = PrebookingClient.sync(applicationContext)
            runOnUiThread {
                progress.text = "Status: Prebooked · ${result.getJSONArray("records").length()} schedule(s) confirmed."
                draftFile().delete()
                renderTimeline(state)
            }
        }
    }

    private fun loadTimeline() = runJob("Synchronizing confirmed schedules…") {
        val state = PrebookingClient.sync(applicationContext)
        runOnUiThread {
            if (!isFinishing) renderTimeline(state)
        }
    }

    private fun renderTimeline(state: JSONObject) {
        val c = colors()
        dynamicContainer.removeAllViews()
        val records = state.optJSONArray("records") ?: JSONArray()
        latestRecords = records

        dynamicContainer.addView(StrictRecordsDesignSystem.srSectionHeader(this, "Confirmed Timeline"))

        val activeSession = state.optJSONObject("active_protection")
        val activeExamIds = (0 until (activeSession?.optJSONArray("exam_ids")?.length() ?: 0))
            .map { activeSession!!.optJSONArray("exam_ids").getString(it) }
            .toSet()

        if (Build.VERSION.SDK_INT >= 31) {
            val alarms = getSystemService(ALARM_SERVICE) as android.app.AlarmManager
            if (!alarms.canScheduleExactAlarms()) {
                val alarmCard = cardContainer(elevated = true, goldBorder = true, bottomMarginDp = 10)
                alarmCard.addView(
                    styledText(
                        value = "Exam timing uses Android's persistent fallback. Android may delay it in battery saving. Optional Alarms & reminders access allows precise boundaries.",
                        size = 12f,
                        muted = true
                    )
                )
                alarmCard.addView(
                    srActionButton(
                        label = "Configure precise exam timing",
                        variant = StrictRecordsDesignSystem.ButtonVariant.SECONDARY,
                        topMarginDp = 6
                    ) {
                        AlertDialog.Builder(this)
                            .setTitle("Precise exam boundaries")
                            .setMessage("Allow StrictRecords to schedule the confirmed exam start and end + 30 minutes. This does not grant camera, app usage or other permissions.")
                            .setNegativeButton("Keep fallback", null)
                            .setPositiveButton("Open Android settings") { _, _ ->
                                startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:$packageName")
                                    )
                                )
                            }
                            .show()
                    }
                )
                dynamicContainer.addView(alarmCard)
            }
        }

        if (records.length() == 0) {
            dynamicContainer.addView(
                StrictRecordsDesignSystem.srEmptyState(
                    context = this,
                    title = "No Confirmed Bookings",
                    message = "Upload an exam, movie, or travel document above to extract and confirm schedules."
                )
            )
        }

        for (i in 0 until records.length()) {
            val r = records.getJSONObject(i)
            val fields = r.optJSONObject("fields") ?: JSONObject()
            val bId = r.optString("booking_id")
            val isExam = r.optString("kind") in setOf("EXAM", "COLLEGE_ATTENDANCE")
            val isManual = r.optBoolean("is_manual_end") || r.optString("end").contains("MANUAL")
            val hasEnded = r.has("actual_end_time") && r.optString("actual_end_time").isNotBlank()
            val isActive = bId in activeExamIds ||
                (isExam && isManual && !hasEnded && r.optString("status") in setOf("CONFIRMED", "SCHEDULED", "ACTIVE"))
            val isCompleted = r.optString("status") == "MANUALLY_COMPLETED" || (isExam && hasEnded)

            val statusLabel = when {
                isActive -> "Active · Exam in progress"
                isCompleted -> "Manually Completed"
                r.optString("status") == "CANCELLED" -> "Cancelled"
                else -> "Prebooked"
            }
            val statusTone = when {
                isActive -> StrictRecordsDesignSystem.StatusTone.ERROR
                isCompleted -> StrictRecordsDesignSystem.StatusTone.SUCCESS
                r.optString("status") == "CANCELLED" -> StrictRecordsDesignSystem.StatusTone.NEUTRAL
                else -> StrictRecordsDesignSystem.StatusTone.INFO
            }

            val card = cardContainer(goldBorder = isActive, bottomMarginDp = 10)
            val name = fields.optJSONObject("exam_name")?.optString("normalized")
                ?: fields.optJSONObject("movie_title")?.optString("normalized")
                ?: "${r.optString("kind")} booking"

            card.addView(styledText(name, size = 16.5f, serif = true))
            card.addView(styledText("${r.optString("start")} → ${r.optString("end")}", size = 13.5f))
            card.addView(
                StrictRecordsDesignSystem.srStatusBadge(this, statusLabel, statusTone).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(4)
                        bottomMargin = dp(6)
                    }
                }
            )
            card.addView(
                styledText(
                    value = "Submitted: ${r.optString("submitted_at")}\nDeadline: ${r.optJSONObject("eligibility")?.optString("deadline")}\nBackend: ${r.optString("submission_status")} · Schedule: ${r.optString("schedule_status")}",
                    size = 12f,
                    muted = true
                )
            )
            if (isExam) {
                if (isManual && !hasEnded) {
                    card.addView(
                        styledText(
                            value = "Manual End: Exam protection runs until you tap END EXAM",
                            size = 12f,
                            colorHex = c.gold
                        )
                    )
                } else if (r.has("resume_at")) {
                    card.addView(styledText("Monitoring resumes: ${r.optString("resume_at")}", size = 12f, muted = true))
                }
            }
            card.addView(styledText("Sync: ${r.optString("sync_status")}", size = 12f, muted = true))

            if (isActive) {
                card.addView(
                    srActionButton(
                        label = "END EXAM",
                        variant = StrictRecordsDesignSystem.ButtonVariant.DESTRUCTIVE,
                        topMarginDp = 8
                    ) {
                        AlertDialog.Builder(this)
                            .setTitle("End Examination Session?")
                            .setMessage("Are you sure? Ordinary notifications and discipline monitoring will resume.")
                            .setNegativeButton("Keep Active", null)
                            .setPositiveButton("END EXAM") { _, _ ->
                                runJob("Ending examination session…") {
                                    PrebookingClient.request(
                                        applicationContext,
                                        "/api/prebooking/end_exam",
                                        JSONObject().put("booking_id", bId)
                                    )
                                    ExamProtectionManager.reconcile(applicationContext, "user_manual_end")
                                    val fresh = PrebookingClient.sync(applicationContext)
                                    runOnUiThread {
                                        renderTimeline(fresh)
                                        progress.text = "Status: Manually Completed"
                                    }
                                }
                            }
                            .show()
                    }
                )
            }
            if (r.optString("status") != "CANCELLED" && !isCompleted && !isActive) {
                card.addView(
                    srActionButton(
                        label = "Cancel booking",
                        variant = StrictRecordsDesignSystem.ButtonVariant.DESTRUCTIVE,
                        topMarginDp = 8
                    ) {
                        AlertDialog.Builder(this)
                            .setTitle("Cancel this booking?")
                            .setMessage("The authoritative schedule and protection will be cancelled on synchronized devices.")
                            .setNegativeButton("Keep booking", null)
                            .setPositiveButton("Cancel booking") { _, _ ->
                                runJob("Cancelling schedule…") {
                                    PrebookingClient.request(
                                        applicationContext,
                                        "/api/prebooking/cancel",
                                        JSONObject()
                                            .put("booking_id", r.getString("booking_id"))
                                            .put("expected_version", r.getInt("version"))
                                    )
                                    val fresh = PrebookingClient.sync(applicationContext)
                                    runOnUiThread {
                                        renderTimeline(fresh)
                                        progress.text = "Booking cancelled."
                                    }
                                }
                            }
                            .show()
                    }
                )
            }
            dynamicContainer.addView(card)
        }
        imported = null
        setSrButtonText(action, "Extract with Gemma")
    }

    private fun draftFile(): File = File(filesDir, "prebooking-draft-$kind.json")

    private fun saveDraft() {
        val draft = JSONObject()
            .put("kind", kind)
            .put("request_id", requestId)
            .put("timezone", timezoneInput.text.toString())
            .put(
                "files",
                JSONArray().apply {
                    attachments.forEach {
                        put(JSONObject().put("name", it.name).put("document_id", it.documentId))
                    }
                }
            )
            .put("latest_records", latestRecords)
        imported?.let { draft.put("report", it) }
        val edits = JSONArray()
        reviews.forEach { r ->
            edits.put(
                JSONObject()
                    .put("selected", r.selected.isChecked)
                    .put("candidate_id", r.record.optString("candidate_id"))
                    .put(
                        "values",
                        JSONObject().apply {
                            r.editors.forEach { (key, read) -> put(key, read()) }
                        }
                    )
            )
        }
        draft.put("edits", edits)
        runCatching {
            val temp = File(draftFile().path + ".tmp")
            temp.writeText(draft.toString())
            check(temp.renameTo(draftFile()))
        }
    }

    private fun restoreDraft() {
        runCatching {
            val file = draftFile()
            if (!file.exists()) return
            val saved = JSONObject(file.readText())
            requestId = saved.getString("request_id")
            timezoneInput.setText(saved.optString("timezone", "Asia/Kolkata"))
            latestRecords = saved.optJSONArray("latest_records") ?: JSONArray()
            val files = saved.optJSONArray("files") ?: JSONArray()
            attachments = (0 until files.length()).mapNotNull { i ->
                val item = files.getJSONObject(i)
                val id = item.getString("document_id")
                if (!id.matches(Regex("doc_[0-9a-f]{64}"))) {
                    null
                } else {
                    File(filesDir, "prebooking_documents/${id.removePrefix("doc_")}/original")
                        .takeIf { it.isFile }
                        ?.let { PrebookingClient.Attachment(item.getString("name"), id, it) }
                }
            }
            imported = saved.optJSONObject("report")
            imported?.let { report ->
                val edits = saved.optJSONArray("edits") ?: JSONArray()
                for (i in 0 until edits.length()) {
                    val edit = edits.getJSONObject(i)
                    val records = report.optJSONArray("records") ?: continue
                    for (n in 0 until records.length()) {
                        val row = records.getJSONObject(n)
                        if (row.optString("candidate_id") == edit.optString("candidate_id")) {
                            val values = edit.getJSONObject("values")
                            val fields = row.getJSONObject("fields")
                            values.keys().forEach { key ->
                                val fact = fields.optJSONObject(key) ?: JSONObject()
                                fact.put("draft_value", values.getString(key))
                                fields.put(key, fact)
                            }
                        }
                    }
                }
                render(report)
                for (i in 0 until minOf(edits.length(), reviews.size)) {
                    reviews[i].selected.isChecked = edits.getJSONObject(i).optBoolean("selected")
                }
            }
            progress.text = "Saved import restored. Review and opt in again before confirmation. Originals remain on this phone."
        }
    }

    override fun onPause() {
        saveDraft()
        super.onPause()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }
}
