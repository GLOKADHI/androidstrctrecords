@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * Premium dark-green UI builder for the StrictRecords Hourly Activity Check-In screen.
 * Preserves all existing scheduling, StrictBot speech, media attachment, AI review, and submission hooks.
 */
internal object HourlyCheckInUi {

    private data class ThemeColors(
        val isLight: Boolean,
        val bg: String,
        val card: String,
        val cardSecondary: String,
        val topBarBg: String,
        val actionBarBg: String,
        val headerGradTop: String,
        val reminderGradTop: String,
        val primaryGreen: String,
        val submitEndGreen: String,
        val onGreen: String,
        val warningAmber: String,
        val errorRed: String,
        val textPrimary: String,
        val textSecondary: String,
        val hintText: String,
        val border: String,
        val borderInput: String,
        val greenTint: String,
        val amberTint: String,
        val redTint: String,
        val neutralTint: String,
        val scrimColors: IntArray,
        val backdropAlpha: Float,
        val geminiChipBg: String,
        val geminiChipStroke: String,
        val geminiChipText: String
    )

    private fun themeColors(context: Context): ThemeColors {
        val p = EverydayTropicalTheme.palette(context)
        return if (p.isLight) {
            ThemeColors(
                isLight = true,
                bg = p.bg,
                card = p.surface,
                cardSecondary = p.surfaceAlt,
                topBarBg = "#F5F5EFE3",
                actionBarBg = "#F5F5EFE3",
                headerGradTop = p.greenSoft,
                reminderGradTop = p.surfaceLow,
                primaryGreen = p.green,
                submitEndGreen = p.green,
                onGreen = p.onForest,
                warningAmber = p.amber,
                errorRed = p.error,
                textPrimary = p.textPrimary,
                textSecondary = p.textSecondary,
                hintText = p.textDim,
                border = p.border,
                borderInput = p.borderInput,
                greenTint = p.greenSoft,
                amberTint = p.amberSoft,
                redTint = p.errorSoft,
                neutralTint = p.floating,
                scrimColors = intArrayOf(
                    Color.parseColor("#E6F5EFE3"),
                    Color.parseColor("#F0F5EFE3"),
                    Color.parseColor("#FAF5EFE3")
                ),
                backdropAlpha = 0.08f,
                geminiChipBg = "#E7ECFF",
                geminiChipStroke = "#4260D6",
                geminiChipText = "#223A99"
            )
        } else {
            ThemeColors(
                isLight = false,
                bg = HourlyCheckInState.Colors.BG,
                card = HourlyCheckInState.Colors.CARD,
                cardSecondary = HourlyCheckInState.Colors.CARD_SECONDARY,
                topBarBg = "#E607120D",
                actionBarBg = "#EB07120D",
                headerGradTop = "#0F241A",
                reminderGradTop = "#10281D",
                primaryGreen = HourlyCheckInState.Colors.NEON_GREEN,
                submitEndGreen = "#1ED760",
                onGreen = HourlyCheckInState.Colors.DARK_ON_GREEN,
                warningAmber = HourlyCheckInState.Colors.WARNING_AMBER,
                errorRed = HourlyCheckInState.Colors.ERROR_RED,
                textPrimary = HourlyCheckInState.Colors.TEXT_PRIMARY,
                textSecondary = HourlyCheckInState.Colors.TEXT_SECONDARY,
                hintText = "#6E877A",
                border = HourlyCheckInState.Colors.BORDER,
                borderInput = HourlyCheckInState.Colors.BORDER,
                greenTint = HourlyCheckInState.Colors.GREEN_TINT,
                amberTint = HourlyCheckInState.Colors.AMBER_TINT,
                redTint = HourlyCheckInState.Colors.RED_TINT,
                neutralTint = HourlyCheckInState.Colors.NEUTRAL_TINT,
                scrimColors = intArrayOf(
                    Color.parseColor("#B8030907"),
                    Color.parseColor("#CC030907"),
                    Color.parseColor("#DE030907")
                ),
                backdropAlpha = 0.88f,
                geminiChipBg = "#1C2545",
                geminiChipStroke = "#5D7DFB",
                geminiChipText = "#8FA8FF"
            )
        }
    }

    data class Config(
        val actId: String,
        val schedVer: Int,
        val activityTitle: String,
        val activityType: String,
        val isActivityProof: Boolean,
        val isGym: Boolean,
        val isTravel: Boolean,
        val isBath: Boolean,
        val slotDisplay: String,
        val windowStartLabel: String,
        val windowEndLabel: String,
        val isAlreadySubmitted: Boolean,
        val isApproved: Boolean,
        val isRejected: Boolean,
        val initialCategory: String,
        val initialDescription: String,
        val reminderEventKey: String,
        val onClose: () -> Unit,
        val onCategorySelected: (String) -> Unit,
        val onDescriptionChanged: (String) -> Unit,
        val onChooseOrCapturePhoto: () -> Unit,
        val onQuickCamera: () -> Unit,
        val onQuickGallery: () -> Unit,
        val onReplacePhoto: (Int) -> Unit,
        val onRemovePhoto: (Int) -> Unit,
        val onRetryUpload: () -> Unit,
        val onRetryAiReview: () -> Unit,
        val onSubmit: () -> Unit,
        val onOpenGeminiHelp: () -> Unit = {}
    )

    class ViewHolder(
        val root: ViewGroup,
        val scrollView: ScrollView,
        val countdownCard: LinearLayout,
        val countdownHeadline: TextView,
        val countdownSubtitle: TextView,
        val reminderMessageView: TextView,
        val voiceStatusView: TextView,
        val speakButton: TextView,
        val muteButton: TextView,
        val aiProgressHolder: LinearLayout,
        val categoryChips: Map<String, TextView>,
        val descInput: EditText,
        val charCounter: TextView,
        val descHintError: TextView,
        val photoBadge: TextView,
        val photoStatusLabel: TextView,
        val btnPrimaryAttach: TextView,
        val quickMediaRow: LinearLayout,
        val previewsBlurHost: FrameLayout,
        val previewsScroll: HorizontalScrollView,
        val previewsContainer: LinearLayout,
        val uploadProgressBox: LinearLayout,
        val uploadProgressLabel: TextView,
        val uploadErrorBanner: LinearLayout,
        val uploadErrorText: TextView,
        val aiReadinessBadge: TextView,
        val evidenceStatusBadge: TextView,
        val evidenceStatusDetail: TextView,
        val evidenceStatusCard: LinearLayout,
        val btnRetryReview: TextView,
        val btnCancel: TextView,
        val btnSubmit: TextView,
        val speechController: ReminderSpeechController
    )

    class ReminderSpeechController(
        private val context: Context,
        private var message: String,
        private val eventKey: String,
        private val voiceStatusView: TextView,
        private val speakButton: TextView,
        private val muteButton: TextView
    ) {
        private var speech: StrictBotPopupSpeech? = null
        private var preparing = false
        private var speaking = false

        private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

        fun bind() {
            speakButton.setOnClickListener {
                StrictBotPopupSpeech.setVoiceEnabled(context, true)
                updateVoiceUi()
                ensureSpeech().speak(message, eventKey, manual = true)
            }
            muteButton.setOnClickListener {
                val nextEnabled = !StrictBotPopupSpeech.isVoiceEnabled(context)
                StrictBotPopupSpeech.setVoiceEnabled(context, nextEnabled)
                updateVoiceUi()
                if (nextEnabled) {
                    ensureSpeech().speak(message, eventKey, manual = true)
                } else {
                    speech?.stop()
                    speaking = false
                    preparing = false
                    voiceStatusView.text = "Voice muted"
                    updateVoiceUi()
                }
            }
            updateVoiceUi()
        }

        fun setMessage(newMessage: String) {
            message = newMessage
        }

        fun announceIfEnabled() {
            if (!StrictBotPopupSpeech.isVoiceEnabled(context)) {
                voiceStatusView.text = "Voice muted"
                updateVoiceUi()
                return
            }
            ensureSpeech().speak(message, eventKey, manual = false)
        }

        fun release() {
            speech?.close()
            speech = null
            speaking = false
            preparing = false
        }

        private fun ensureSpeech(): StrictBotPopupSpeech {
            return speech ?: StrictBotPopupSpeech(
                context = context,
                onSpeaking = { active ->
                    speaking = active
                    preparing = false
                    updateVoiceUi()
                },
                onStatus = { st ->
                    voiceStatusView.text = st
                    preparing = st.contains("Preparing", ignoreCase = true)
                    updateVoiceUi()
                }
            ).also { speech = it }
        }

        fun updateVoiceUi() {
            val c = themeColors(context)
            val enabled = StrictBotPopupSpeech.isVoiceEnabled(context)
            speakButton.text = when {
                preparing -> "Preparing…"
                speaking -> "Speaking…"
                else -> "Speak reminder"
            }
            speakButton.isEnabled = !preparing
            muteButton.text = if (enabled) "Mute" else "Unmute"
            muteButton.contentDescription = if (enabled) "Mute StrictBot voice reminder" else "Unmute StrictBot voice reminder"
            if (!speaking && !preparing) {
                voiceStatusView.text = if (enabled) "Voice reminder active" else "Voice muted"
            }
            val muteBg = if (enabled) c.cardSecondary else c.amberTint
            val muteStroke = if (enabled) c.border else c.warningAmber
            val muteText = if (enabled) c.textPrimary else c.warningAmber
            muteButton.background = roundedBox(context, muteBg, 12, muteStroke, 1)
            muteButton.setTextColor(Color.parseColor(muteText))
            val speakBg = if (enabled) c.greenTint else c.cardSecondary
            val speakStroke = if (enabled) c.primaryGreen else c.border
            val speakText = if (enabled) c.primaryGreen else c.textSecondary
            speakButton.background = roundedBox(context, speakBg, 12, speakStroke, 1)
            speakButton.setTextColor(Color.parseColor(speakText))
        }
    }

    fun build(context: Context, config: Config): ViewHolder {
        val c = themeColors(context)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor(c.bg))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFocusableInTouchMode = true
        }

        // Full-bleed botanical backdrop with theme-aware atmospheric scrim
        root.addView(ImageView(context).apply {
            setImageResource(R.drawable.img_botanical_setup_bg)
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = c.backdropAlpha
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        root.addView(View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                c.scrimColors
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        })

        val mainColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(mainColumn)

        // 1. TOP BAR (Pinned)
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(14), dp(14))
            setBackgroundColor(Color.parseColor(c.topBarBg))
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleStack.addView(TextView(context).apply {
            text = "STRICTRECORDS"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.14f
            setTextColor(Color.parseColor(c.primaryGreen))
        })
        titleStack.addView(TextView(context).apply {
            text = if (config.isActivityProof) "${config.activityType.uppercase(Locale.US)} CHECK-IN" else "HOURLY ACTIVITY CHECK-IN"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
            setPadding(0, dp(2), 0, 0)
        })
        topBar.addView(titleStack)

        val geminiHelpBtn = TextView(context).apply {
            text = "✦ Gemini"
            tag = "hourly_checkin_ask_gemini_btn"
            contentDescription = "Ask Gemini AI Live Help about evidence submission"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#3B55CC"), Color.parseColor("#6A46CC"))
            ).apply {
                cornerRadius = dp(99).toFloat()
            }
            setOnClickListener { config.onOpenGeminiHelp() }
        }
        topBar.addView(
            geminiHelpBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { rightMargin = dp(8) }
        )

        val closeBtn = TextView(context).apply {
            text = "✕"
            contentDescription = "Close check-in screen"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textSecondary))
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            background = roundedBox(context, c.cardSecondary, 12, c.border, 1)
            setOnClickListener { config.onClose() }
        }
        topBar.addView(closeBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        mainColumn.addView(topBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mainColumn.addView(hairline(context))

        // 2. SCROLLABLE CONTENT
        val contentColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(24))
        }

        // 2A. HEADER METADATA + PROMINENT COUNTDOWN CARD
        val headerMetaCard = cardContainer(context, gradientTop = c.headerGradTop, gradientBottom = c.card).apply {
            layoutParams = sectionParams(context, bottomDp = 14)
        }
        val slotTitle = TextView(context).apply {
            text = if (config.isActivityProof) config.activityTitle else "Activity slot: ${config.slotDisplay}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
        }
        headerMetaCard.addView(slotTitle)

        val windowRow = TextView(context).apply {
            text = "Submission window: ${config.windowStartLabel} – ${config.windowEndLabel}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor(c.textSecondary))
            setPadding(0, dp(4), 0, 0)
        }
        headerMetaCard.addView(windowRow)

        val idRow = TextView(context).apply {
            text = "Activity ID: ${config.actId}  ·  v${config.schedVer}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(c.textSecondary))
            alpha = 0.9f
            setPadding(0, dp(3), 0, dp(12))
        }
        headerMetaCard.addView(idRow)

        // Prominent Countdown Container inside header card
        val countdownCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBox(
                context,
                c.greenTint,
                14,
                c.primaryGreen,
                1
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val countdownHeadline = TextView(context).apply {
            text = "CALCULATING…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.04f
            setTextColor(Color.parseColor(c.primaryGreen))
        }
        val countdownSubtitle = TextView(context).apply {
            text = "Submission window open until ${config.windowEndLabel}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(c.textSecondary))
            setPadding(0, dp(2), 0, 0)
        }
        countdownCard.addView(countdownHeadline)
        countdownCard.addView(countdownSubtitle)
        headerMetaCard.addView(countdownCard)
        contentColumn.addView(headerMetaCard)

        // 2B. STRICTBOT REMINDER CARD
        val reminderCard = cardContainer(context, gradientTop = c.reminderGradTop, gradientBottom = c.card).apply {
            layoutParams = sectionParams(context, bottomDp = 14)
        }
        val botHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val botAvatarFrame = FrameLayout(context).apply {
            background = roundedBox(context, c.cardSecondary, 14, c.border, 1)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val botImg = ImageView(context).apply {
            setImageResource(R.drawable.strictbot_head)
            contentDescription = "StrictBot assistant"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        botAvatarFrame.addView(botImg, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
        botHeader.addView(botAvatarFrame, LinearLayout.LayoutParams(dp(46), dp(46)).apply { rightMargin = dp(12) })

        val botTitleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        botTitleCol.addView(TextView(context).apply {
            text = "StrictBot Reminder"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
        })
        val voiceStatusView = TextView(context).apply {
            text = if (StrictBotPopupSpeech.isVoiceEnabled(context)) "Voice reminder active" else "Voice muted"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor(c.primaryGreen))
            setPadding(0, dp(2), 0, 0)
        }
        botTitleCol.addView(voiceStatusView)
        botHeader.addView(botTitleCol)
        reminderCard.addView(botHeader)

        val initialReminderText = HourlyCheckInState.buildReminderMessage(
            isActivityProof = config.isActivityProof,
            activityTitle = config.activityTitle,
            windowEndLabel = config.windowEndLabel,
            isAlreadySubmitted = config.isAlreadySubmitted,
            isApproved = config.isApproved,
            isRejected = config.isRejected
        )
        val reminderMessageView = TextView(context).apply {
            text = initialReminderText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextColor(Color.parseColor(c.textPrimary))
            setPadding(0, dp(10), 0, dp(12))
        }
        reminderCard.addView(reminderMessageView)

        val botControlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val speakButton = TextView(context).apply {
            text = "Speak reminder"
            contentDescription = "Speak StrictBot reminder"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val muteButton = TextView(context).apply {
            text = "Mute"
            contentDescription = "Mute StrictBot reminder"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        botControlsRow.addView(speakButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f).apply { rightMargin = dp(10) })
        botControlsRow.addView(muteButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f))
        reminderCard.addView(botControlsRow)
        contentColumn.addView(reminderCard)

        val speechController = ReminderSpeechController(
            context = context,
            message = initialReminderText,
            eventKey = config.reminderEventKey,
            voiceStatusView = voiceStatusView,
            speakButton = speakButton,
            muteButton = muteButton
        ).apply { bind() }

        // 2C. LIVE AI REVIEW PROGRESS HOLDER (Existing pipeline view when submitted)
        val aiProgressHolder = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = sectionParams(context, bottomDp = 12)
            visibility = View.GONE
        }
        contentColumn.addView(aiProgressHolder)

        // 2D. ACTIVITY CATEGORY SELECTION CARD
        val categoryChips = linkedMapOf<String, TextView>()
        if (!config.isActivityProof) {
            val categoryCard = cardContainer(context, gradientBottom = c.card).apply {
                layoutParams = sectionParams(context, bottomDp = 14)
            }
            categoryCard.addView(TextView(context).apply {
                text = "How did you spend the last hour?"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor(c.textPrimary))
            })
            categoryCard.addView(TextView(context).apply {
                text = "Select the category that best matches your completed hour."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor(c.textSecondary))
                setPadding(0, dp(3), 0, dp(12))
            })

            // Two balanced rows so all 5 chips fit cleanly without horizontal clipping on Galaxy A55
            val rows = listOf(
                HourlyCheckInState.CATEGORY_OPTIONS.take(3),
                HourlyCheckInState.CATEGORY_OPTIONS.drop(3)
            )
            rows.forEachIndexed { rowIdx, rowItems ->
                val chipRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { if (rowIdx > 0) topMargin = dp(8) }
                }
                rowItems.forEachIndexed { colIdx, opt ->
                    val chip = TextView(context).apply {
                        text = opt.displayLabel
                        tag = opt.backendId
                        contentDescription = "Select activity category ${opt.displayLabel}"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTypeface(typeface, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        minHeight = dp(48)
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                        if (config.isAlreadySubmitted) {
                            isEnabled = false
                        } else {
                            setOnClickListener {
                                updateCategorySelection(context, categoryChips, opt.backendId, locked = false)
                                config.onCategorySelected(opt.backendId)
                            }
                        }
                    }
                    categoryChips[opt.backendId] = chip
                    chipRow.addView(
                        chip,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (colIdx < rowItems.lastIndex) rightMargin = dp(8)
                        }
                    )
                }
                if (rowItems.size == 2) {
                    // Keep balanced spacing on row 2 without stretching too wide
                    chipRow.addView(View(context), LinearLayout.LayoutParams(0, dp(1), 0.35f))
                }
                categoryCard.addView(chipRow)
            }
            updateCategorySelection(context, categoryChips, config.initialCategory, locked = config.isAlreadySubmitted)
            contentColumn.addView(categoryCard)
        }

        // 2E. ACTIVITY DESCRIPTION CARD
        val descCard = cardContainer(context, gradientBottom = c.card).apply {
            layoutParams = sectionParams(context, bottomDp = 14)
            visibility = if (config.isGym || config.isBath) View.GONE else View.VISIBLE
        }
        val descHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        descHeaderRow.addView(TextView(context).apply {
            text = when {
                config.isTravel -> "Travel details"
                config.isActivityProof -> "${config.activityType.lowercase(Locale.US).replaceFirstChar { it.titlecase(Locale.US) }} details"
                else -> "Activity details"
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val charCounter = TextView(context).apply {
            text = "${config.initialDescription.length} / ${HourlyCheckInState.MAX_DESCRIPTION_LENGTH}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
            setTextColor(Color.parseColor(c.textSecondary))
        }
        descHeaderRow.addView(charCounter)
        descCard.addView(descHeaderRow)

        val descHintError = TextView(context).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor(c.warningAmber))
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }

        val descInput = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(InputFilter.LengthFilter(HourlyCheckInState.MAX_DESCRIPTION_LENGTH))
            hint = when {
                config.isTravel -> "Enter travel details, commute route, or destination..."
                config.isActivityProof -> "Briefly describe your completed ${config.activityType.lowercase(Locale.US)}..."
                else -> "Briefly describe what you worked on or accomplished during this hour..."
            }
            setHintTextColor(Color.parseColor(c.hintText))
            setTextColor(Color.parseColor(c.textPrimary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            background = roundedBox(context, c.cardSecondary, 12, c.borderInput, 1)
            if (config.initialDescription.isNotBlank()) {
                setText(config.initialDescription)
                setSelection(config.initialDescription.length)
            }
            if (config.isAlreadySubmitted) {
                isEnabled = false
                isFocusable = false
                alpha = 0.72f
            } else {
                setOnFocusChangeListener { _, hasFocus ->
                    background = roundedBox(
                        context,
                        c.cardSecondary,
                        12,
                        if (hasFocus) c.primaryGreen else c.borderInput,
                        1
                    )
                }
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) {
                        val txt = s?.toString().orEmpty()
                        charCounter.text = "${txt.length} / ${HourlyCheckInState.MAX_DESCRIPTION_LENGTH}"
                        val trimmed = txt.trim()
                        if (trimmed.isNotEmpty() && !config.isActivityProof) {
                            val valid = TaufaAiValidator.validateDescription(trimmed)
                            if (!valid.first) {
                                descHintError.text = valid.second
                                descHintError.visibility = View.VISIBLE
                                charCounter.setTextColor(Color.parseColor(c.warningAmber))
                            } else {
                                descHintError.visibility = View.GONE
                                charCounter.setTextColor(Color.parseColor(c.primaryGreen))
                            }
                        } else {
                            descHintError.visibility = View.GONE
                            charCounter.setTextColor(Color.parseColor(c.textSecondary))
                        }
                        config.onDescriptionChanged(txt)
                    }
                })
            }
        }
        descCard.addView(descInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        descCard.addView(descHintError)
        contentColumn.addView(descCard)

        if (config.isBath) {
            val bathNote = cardContainer(context, gradientBottom = c.card).apply {
                layoutParams = sectionParams(context, bottomDp = 14)
            }
            bathNote.addView(TextView(context).apply {
                text = "Attach a photo proof of your bath routine. No text description is required."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor(c.textSecondary))
            })
            contentColumn.addView(bathNote)
        }

        // 2F. PHOTO EVIDENCE CARD
        val photoCard = cardContainer(context, gradientBottom = c.card).apply {
            layoutParams = sectionParams(context, bottomDp = 14)
        }
        val photoHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        photoHeaderRow.addView(TextView(context).apply {
            text = "Photo evidence (required)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val photoBadge = TextView(context).apply {
            text = "REQUIRED"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setTextColor(Color.parseColor(c.warningAmber))
            background = roundedBox(context, c.amberTint, 10, c.warningAmber, 1)
        }
        photoHeaderRow.addView(photoBadge)
        photoCard.addView(photoHeaderRow)

        val photoStatusLabel = TextView(context).apply {
            text = "Attach at least one clear photo of your completed work."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor(c.textSecondary))
            setPadding(0, 0, 0, dp(12))
        }
        photoCard.addView(photoStatusLabel)

        val btnPrimaryAttach = TextView(context).apply {
            text = if (config.isAlreadySubmitted) "Evidence submitted & locked" else "Capture photo or choose image"
            contentDescription = "Capture photo or choose image for evidence"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(50)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            if (config.isAlreadySubmitted) {
                isEnabled = false
                alpha = 0.55f
                setTextColor(Color.parseColor(c.textSecondary))
                background = roundedBox(context, c.cardSecondary, 12, c.border, 1)
            } else {
                setTextColor(Color.parseColor(c.primaryGreen))
                background = roundedBox(context, c.greenTint, 12, c.primaryGreen, 1)
                setOnClickListener { config.onChooseOrCapturePhoto() }
            }
        }
        photoCard.addView(
            btnPrimaryAttach,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val quickMediaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = if (config.isAlreadySubmitted) View.GONE else View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val btnQuickCamera = TextView(context).apply {
            text = "Camera"
            contentDescription = "Take photo with camera"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = roundedBox(context, c.cardSecondary, 12, c.borderInput, 1)
            setOnClickListener { config.onQuickCamera() }
        }
        val btnQuickGallery = TextView(context).apply {
            text = "Gallery"
            contentDescription = "Choose photo from gallery"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = roundedBox(context, c.cardSecondary, 12, c.borderInput, 1)
            setOnClickListener { config.onQuickGallery() }
        }
        quickMediaRow.addView(btnQuickCamera, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        quickMediaRow.addView(btnQuickGallery, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        photoCard.addView(quickMediaRow)

        val previewsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val previewsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(previewsContainer)
        }
        val previewsBlurHost = FrameLayout(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            addView(previewsScroll)
        }
        photoCard.addView(previewsBlurHost)

        // Upload progress bar
        val uploadProgressBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBox(context, c.amberTint, 12, c.warningAmber, 1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val uploadProgressLabel = TextView(context).apply {
            text = "Uploading photo evidence…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.warningAmber))
            setPadding(0, 0, 0, dp(6))
        }
        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6))
        }
        uploadProgressBox.addView(uploadProgressLabel)
        uploadProgressBox.addView(progressBar)
        photoCard.addView(uploadProgressBox)

        // Upload failure & retry banner
        val uploadErrorBanner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBox(context, c.redTint, 12, c.errorRed, 1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val uploadErrorText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor(c.textPrimary))
        }
        val btnRetryUpload = TextView(context).apply {
            text = "Retry submission"
            contentDescription = "Retry evidence upload and submission"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.errorRed))
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedBox(context, c.cardSecondary, 10, c.errorRed, 1)
            setOnClickListener { config.onRetryUpload() }
        }
        uploadErrorBanner.addView(uploadErrorText)
        uploadErrorBanner.addView(
            btnRetryUpload,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        )
        photoCard.addView(uploadErrorBanner)

        contentColumn.addView(photoCard)

        // 2G. AI REVIEW STATUS BANNER
        val aiReadinessBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = sectionParams(context, bottomDp = 14)
        }
        contentColumn.addView(aiReadinessBadge)

        // 2H. DEDICATED EVIDENCE STATUS SECTION
        val evidenceStatusCard = cardContainer(context, gradientBottom = c.card).apply {
            layoutParams = sectionParams(context, bottomDp = 8)
        }
        val statusHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        statusHeaderRow.addView(TextView(context).apply {
            text = "Evidence status"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val evidenceStatusBadge = TextView(context).apply {
            text = HourlyCheckInState.EvidenceStatusKind.AWAITING_EVIDENCE.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        statusHeaderRow.addView(evidenceStatusBadge)
        evidenceStatusCard.addView(statusHeaderRow)

        val evidenceStatusDetail = TextView(context).apply {
            text = "Attach at least one photo of your work before submitting."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            setTextColor(Color.parseColor(c.textSecondary))
        }
        evidenceStatusCard.addView(evidenceStatusDetail)

        val btnRetryReview = TextView(context).apply {
            text = "Retry AI review"
            contentDescription = "Retry AI review for submitted evidence"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.primaryGreen))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = roundedBox(context, c.greenTint, 12, c.primaryGreen, 1)
            visibility = View.GONE
            setOnClickListener { config.onRetryAiReview() }
        }
        evidenceStatusCard.addView(
            btnRetryReview,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        )
        val btnAskGeminiProof = TextView(context).apply {
            text = "✦ Ask Gemini about this proof"
            tag = "hourly_checkin_status_ask_gemini_btn"
            contentDescription = "Ask Gemini why this proof is pending or rejected"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.geminiChipText))
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedBox(context, c.geminiChipBg, 12, c.geminiChipStroke, 1)
            setOnClickListener { config.onOpenGeminiHelp() }
        }
        evidenceStatusCard.addView(
            btnAskGeminiProof,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        )
        contentColumn.addView(evidenceStatusCard)

        val scrollView = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            setBackgroundColor(Color.TRANSPARENT)
            addView(contentColumn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        mainColumn.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 3. BOTTOM PINNED ACTION BAR
        mainColumn.addView(hairline(context))
        val actionBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(14))
            setBackgroundColor(Color.parseColor(c.actionBarBg))
        }
        val btnCancel = TextView(context).apply {
            text = "Cancel"
            contentDescription = "Cancel hourly activity check-in"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.textPrimary))
            gravity = Gravity.CENTER
            minHeight = dp(50)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = roundedBox(context, c.cardSecondary, 14, c.borderInput, 1)
            setOnClickListener { config.onClose() }
        }
        val btnSubmit = TextView(context).apply {
            text = "Submit for review"
            contentDescription = "Submit hourly check-in for review"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(c.onGreen))
            gravity = Gravity.CENTER
            minHeight = dp(50)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = primarySubmitDrawable(context, enabled = true)
            setOnClickListener { config.onSubmit() }
        }
        actionBar.addView(btnCancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.72f).apply { rightMargin = dp(10) })
        actionBar.addView(btnSubmit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f))
        mainColumn.addView(actionBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return ViewHolder(
            root = root,
            scrollView = scrollView,
            countdownCard = countdownCard,
            countdownHeadline = countdownHeadline,
            countdownSubtitle = countdownSubtitle,
            reminderMessageView = reminderMessageView,
            voiceStatusView = voiceStatusView,
            speakButton = speakButton,
            muteButton = muteButton,
            aiProgressHolder = aiProgressHolder,
            categoryChips = categoryChips,
            descInput = descInput,
            charCounter = charCounter,
            descHintError = descHintError,
            photoBadge = photoBadge,
            photoStatusLabel = photoStatusLabel,
            btnPrimaryAttach = btnPrimaryAttach,
            quickMediaRow = quickMediaRow,
            previewsBlurHost = previewsBlurHost,
            previewsScroll = previewsScroll,
            previewsContainer = previewsContainer,
            uploadProgressBox = uploadProgressBox,
            uploadProgressLabel = uploadProgressLabel,
            uploadErrorBanner = uploadErrorBanner,
            uploadErrorText = uploadErrorText,
            aiReadinessBadge = aiReadinessBadge,
            evidenceStatusBadge = evidenceStatusBadge,
            evidenceStatusDetail = evidenceStatusDetail,
            evidenceStatusCard = evidenceStatusCard,
            btnRetryReview = btnRetryReview,
            btnCancel = btnCancel,
            btnSubmit = btnSubmit,
            speechController = speechController
        )
    }

    fun renderCountdown(
        context: Context,
        holder: ViewHolder,
        presentation: HourlyCheckInState.CountdownPresentation,
        isSubmitting: Boolean,
        isAlreadySubmitted: Boolean
    ) {
        val c = themeColors(context)
        holder.countdownHeadline.text = presentation.headline
        holder.countdownSubtitle.text = presentation.subtitle

        val (fg, fill, stroke) = when (presentation.tone) {
            HourlyCheckInState.CountdownTone.OPEN,
            HourlyCheckInState.CountdownTone.SUBMITTED_APPROVED,
            HourlyCheckInState.CountdownTone.HABIT_PROOF -> Triple(
                c.primaryGreen,
                c.greenTint,
                c.primaryGreen
            )
            HourlyCheckInState.CountdownTone.APPROACHING,
            HourlyCheckInState.CountdownTone.NOT_OPEN,
            HourlyCheckInState.CountdownTone.SUBMITTED_PENDING -> Triple(
                c.warningAmber,
                c.amberTint,
                c.warningAmber
            )
            HourlyCheckInState.CountdownTone.EXPIRED,
            HourlyCheckInState.CountdownTone.SUBMITTED_REJECTED -> Triple(
                c.errorRed,
                c.redTint,
                c.errorRed
            )
        }
        holder.countdownHeadline.setTextColor(Color.parseColor(fg))
        holder.countdownCard.background = roundedBox(context, fill, 14, stroke, 1)

        renderSubmitButton(
            context = context,
            holder = holder,
            countdown = presentation,
            isSubmitting = isSubmitting,
            isAlreadySubmitted = isAlreadySubmitted
        )
    }

    fun renderSubmitButton(
        context: Context,
        holder: ViewHolder,
        countdown: HourlyCheckInState.CountdownPresentation,
        isSubmitting: Boolean,
        isAlreadySubmitted: Boolean
    ) {
        val c = themeColors(context)
        val btn = holder.btnSubmit
        when {
            isSubmitting -> {
                btn.isEnabled = false
                btn.text = "Submitting…"
                btn.background = roundedBox(context, c.amberTint, 14, c.warningAmber, 1)
                btn.setTextColor(Color.parseColor(c.warningAmber))
            }
            isAlreadySubmitted -> {
                btn.isEnabled = false
                when (countdown.tone) {
                    HourlyCheckInState.CountdownTone.SUBMITTED_APPROVED -> {
                        btn.text = countdown.headline
                        btn.background = roundedBox(context, c.greenTint, 14, c.primaryGreen, 1)
                        btn.setTextColor(Color.parseColor(c.primaryGreen))
                    }
                    HourlyCheckInState.CountdownTone.SUBMITTED_REJECTED -> {
                        btn.text = countdown.headline
                        btn.background = roundedBox(context, c.redTint, 14, c.errorRed, 1)
                        btn.setTextColor(Color.parseColor(c.errorRed))
                    }
                    else -> {
                        btn.text = "Submitted · Awaiting review"
                        btn.background = roundedBox(context, c.amberTint, 14, c.warningAmber, 1)
                        btn.setTextColor(Color.parseColor(c.warningAmber))
                    }
                }
            }
            !countdown.canSubmitByTime -> {
                btn.isEnabled = false
                btn.text = if (countdown.tone == HourlyCheckInState.CountdownTone.NOT_OPEN) {
                    "Window not open"
                } else {
                    "Window expired"
                }
                btn.background = roundedBox(context, c.cardSecondary, 14, c.border, 1)
                btn.setTextColor(Color.parseColor(c.textSecondary))
            }
            else -> {
                btn.isEnabled = true
                btn.text = "Submit for review"
                btn.background = primarySubmitDrawable(context, enabled = true)
                btn.setTextColor(Color.parseColor(c.onGreen))
            }
        }
    }

    fun renderEvidenceStatus(
        context: Context,
        holder: ViewHolder,
        status: HourlyCheckInState.EvidenceStatusPresentation
    ) {
        val c = themeColors(context)
        val (fg, fill, stroke) = when (status.tone) {
            HourlyCheckInState.EvidenceStatusTone.GREEN -> Triple(
                c.primaryGreen,
                c.greenTint,
                c.primaryGreen
            )
            HourlyCheckInState.EvidenceStatusTone.AMBER -> Triple(
                c.warningAmber,
                c.amberTint,
                c.warningAmber
            )
            HourlyCheckInState.EvidenceStatusTone.RED -> Triple(
                c.errorRed,
                c.redTint,
                c.errorRed
            )
            HourlyCheckInState.EvidenceStatusTone.NEUTRAL -> Triple(
                c.textSecondary,
                c.neutralTint,
                c.border
            )
        }
        holder.evidenceStatusBadge.text = status.badgeText
        holder.evidenceStatusBadge.setTextColor(Color.parseColor(fg))
        holder.evidenceStatusBadge.background = roundedBox(context, fill, 10, stroke, 1)
        holder.evidenceStatusDetail.text = status.detailText
        holder.btnRetryReview.visibility = if (status.canRetryReview) View.VISIBLE else View.GONE
    }

    fun renderPhotoAttachments(
        context: Context,
        holder: ViewHolder,
        attachments: List<MainActivity.AttachedProof>,
        isLocked: Boolean,
        onReplace: (Int) -> Unit,
        onRemove: (Int) -> Unit
    ) {
        val c = themeColors(context)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val count = attachments.size
        val totalBytes = attachments.sumOf { it.bytes.size.toLong() }
        val sizeStr = if (totalBytes < 1024L * 1024L) {
            String.format(Locale.US, "%d KB", (totalBytes + 1023L) / 1024L)
        } else {
            String.format(Locale.US, "%.1f MB", totalBytes / (1024.0 * 1024.0))
        }

        when {
            isLocked -> {
                holder.photoBadge.text = "SUBMITTED"
                holder.photoBadge.setTextColor(Color.parseColor(c.primaryGreen))
                holder.photoBadge.background = roundedBox(context, c.greenTint, 10, c.primaryGreen, 1)
                holder.photoStatusLabel.text = "Photo evidence has been submitted and locked for review."
                holder.photoStatusLabel.setTextColor(Color.parseColor(c.primaryGreen))
            }
            count == 0 -> {
                holder.photoBadge.text = "REQUIRED"
                holder.photoBadge.setTextColor(Color.parseColor(c.warningAmber))
                holder.photoBadge.background = roundedBox(context, c.amberTint, 10, c.warningAmber, 1)
                holder.photoStatusLabel.text = "Attach at least one clear photo of your completed work."
                holder.photoStatusLabel.setTextColor(Color.parseColor(c.textSecondary))
                holder.btnPrimaryAttach.text = "Capture photo or choose image"
            }
            else -> {
                holder.photoBadge.text = if (count == 1) "1 ATTACHED" else "$count/${HourlyCheckInState.MAX_PHOTOS} ATTACHED"
                holder.photoBadge.setTextColor(Color.parseColor(c.primaryGreen))
                holder.photoBadge.background = roundedBox(context, c.greenTint, 10, c.primaryGreen, 1)
                val desc = if (count == 1) {
                    "Attached: ${attachments[0].name} ($sizeStr)"
                } else {
                    "$count photos attached ($sizeStr total)"
                }
                holder.photoStatusLabel.text = desc
                holder.photoStatusLabel.setTextColor(Color.parseColor(c.primaryGreen))
                holder.btnPrimaryAttach.text = if (count < HourlyCheckInState.MAX_PHOTOS) {
                    "Add another photo ($count/${HourlyCheckInState.MAX_PHOTOS})"
                } else {
                    "Maximum ${HourlyCheckInState.MAX_PHOTOS} photos attached"
                }
            }
        }

        holder.previewsContainer.removeAllViews()
        if (attachments.isEmpty()) {
            holder.previewsScroll.visibility = View.GONE
            holder.previewsBlurHost.visibility = View.GONE
            return
        }
        holder.previewsScroll.visibility = View.VISIBLE
        holder.previewsBlurHost.visibility = View.VISIBLE

        attachments.forEachIndexed { index, item ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = roundedBox(context, c.cardSecondary, 14, c.border, 1)
                layoutParams = LinearLayout.LayoutParams(dp(156), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = dp(10)
                }
            }

            val imgView = ImageView(context).apply {
                contentDescription = "Attached evidence photo ${index + 1}: ${item.name}"
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = roundedBox(context, c.bg, 10, c.border, 1)
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(104))
                decodeThumbnail(item.bytes)?.let { setImageBitmap(it) }
            }
            card.addView(imgView)

            val fileKb = ((item.bytes.size + 1023) / 1024).coerceAtLeast(1)
            card.addView(TextView(context).apply {
                text = "${item.name.take(18)} · ${fileKb}KB"
                maxLines = 1
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(Color.parseColor(c.textSecondary))
                setPadding(0, dp(6), 0, dp(6))
            })

            if (!isLocked) {
                val btnRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                val btnReplace = TextView(context).apply {
                    text = "Replace"
                    contentDescription = "Replace photo ${index + 1}"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor(c.primaryGreen))
                    gravity = Gravity.CENTER
                    minHeight = dp(38)
                    background = roundedBox(context, c.greenTint, 8, c.border, 1)
                    setOnClickListener { onReplace(index) }
                }
                val btnRemove = TextView(context).apply {
                    text = "Remove"
                    contentDescription = "Remove photo ${index + 1}"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(Color.parseColor(c.errorRed))
                    gravity = Gravity.CENTER
                    minHeight = dp(38)
                    background = roundedBox(context, c.redTint, 8, c.errorRed, 1)
                    setOnClickListener { onRemove(index) }
                }
                btnRow.addView(btnReplace, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) })
                btnRow.addView(btnRemove, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(btnRow)
            }
            holder.previewsContainer.addView(card)
        }
    }

    fun updateCategorySelection(
        context: Context,
        chips: Map<String, TextView>,
        selectedBackendId: String,
        locked: Boolean
    ) {
        val c = themeColors(context)
        val norm = selectedBackendId.trim().uppercase(Locale.US)
        chips.forEach { (backendId, chip) ->
            val selected = backendId.equals(norm, ignoreCase = true)
            chip.isSelected = selected
            if (selected) {
                chip.setTextColor(Color.parseColor(c.primaryGreen))
                chip.background = roundedBox(
                    context,
                    c.greenTint,
                    12,
                    c.primaryGreen,
                    2
                )
            } else {
                chip.setTextColor(Color.parseColor(c.textSecondary))
                chip.background = roundedBox(
                    context,
                    c.cardSecondary,
                    12,
                    c.border,
                    1
                )
            }
            chip.alpha = if (locked && !selected) 0.42f else 1f
        }
    }

    private fun decodeThumbnail(bytes: ByteArray): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            val rotation = try {
                val exif = ExifInterface(ByteArrayInputStream(bytes))
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } catch (_: Throwable) {
                0f
            }
            if (rotation != 0f) {
                val matrix = Matrix().apply { postRotate(rotation) }
                Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            } else {
                bmp
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun cardContainer(
        context: Context,
        gradientTop: String? = null,
        gradientBottom: String = themeColors(context).card
    ): LinearLayout {
        val c = themeColors(context)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = if (gradientTop != null) {
                val topAlpha = if (gradientTop.length == 7 && !c.isLight) "#E6${gradientTop.substring(1)}" else gradientTop
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.parseColor(topAlpha), Color.parseColor(gradientBottom))
                ).apply {
                    cornerRadius = 18f * density
                    setStroke(dp(1).coerceAtLeast(1), Color.parseColor(c.border))
                }
            } else {
                roundedBox(context, gradientBottom, 18, c.border, 1)
            }
        }
    }

    private fun sectionParams(context: Context, bottomDp: Int): LinearLayout.LayoutParams {
        val density = context.resources.displayMetrics.density
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = (bottomDp * density).toInt()
        }
    }

    private fun hairline(context: Context): View {
        val c = themeColors(context)
        return View(context).apply {
            setBackgroundColor(Color.parseColor(c.border))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                context.resources.displayMetrics.density.toInt().coerceAtLeast(1)
            )
        }
    }

    private fun roundedBox(
        context: Context,
        fillHex: String,
        radiusDp: Int,
        strokeHex: String? = null,
        strokeDp: Int = 1
    ): GradientDrawable {
        val density = context.resources.displayMetrics.density
        return GradientDrawable().apply {
            cornerRadius = radiusDp * density
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null && strokeDp > 0) {
                setStroke((strokeDp * density).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
            }
        }
    }

    private fun primarySubmitDrawable(context: Context, enabled: Boolean): GradientDrawable {
        val c = themeColors(context)
        val density = context.resources.displayMetrics.density
        return if (enabled) {
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor(c.primaryGreen),
                    Color.parseColor(c.submitEndGreen)
                )
            ).apply {
                cornerRadius = 14f * density
            }
        } else {
            roundedBox(context, c.cardSecondary, 14, c.border, 1)
        }
    }
}
