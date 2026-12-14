@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** One responsive visual component; its hosts retain all alarm and navigation ownership. */
internal class StrictBotReminderCardView(
    context: Context,
    private val message: String,
    eventKey: String,
    private val schedule: ReminderSchedule?,
    private val now: () -> Long,
    allowWhileLocked: Boolean = false,
    onOpen: () -> Unit,
    onDismiss: () -> Unit
) : LinearLayout(context) {
    private fun dp(value: Int) = ReminderUiStyle.dp(context, value)
    private val main = Handler(Looper.getMainLooper())
    private val initialNow = now()
    private val openingDuration = maxOf(60_000L, (schedule?.startMs ?: initialNow) - initialNow)
    private val subtitle = ReminderUiStyle.label(context, 13f, ReminderUiStyle.secondary)
    private val timing = ReminderUiStyle.label(context, 16f, bold = true)
    private val activityName = ReminderUiStyle.label(context, 17f, bold = true)
    private val scheduleLabel = ReminderUiStyle.label(context, 13f, ReminderUiStyle.secondary)
    private val countdown = ReminderUiStyle.label(context, 14f, ReminderUiStyle.blue, true)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val header = LinearLayout(context)
    private val brand = LinearLayout(context)
    private val reminderBadge = ReminderUiStyle.label(context, 11f, ReminderUiStyle.secondary)
    private var compactHeader: Boolean? = null
    private var openPending = false
    private var dismissRequested = false
    private var ticking = false
    internal val announcement: StrictBotAnnouncementView
    internal val openButton: Button = ReminderActionButton(context)
    internal val dismissButton: Button = ReminderActionButton(context)
    private val ticker = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || windowVisibility != View.VISIBLE) { ticking = false; return }
            refreshCountdown()
            main.postDelayed(this, 1_000L)
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(20), dp(22), dp(20), dp(20))
        background = ReminderUiStyle.background(context, "#18232F", "#101923", 24)
        elevation = dp(10).toFloat()
        clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        header.gravity = Gravity.CENTER_VERTICAL
        brand.orientation = VERTICAL; brand.gravity = Gravity.CENTER_VERTICAL
        brand.addView(ReminderUiStyle.label(context, 22f, bold = true).apply {
            text = "StrictRoutines"
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                ReminderIconDrawable(context, ReminderIconDrawable.Kind.CALENDAR, ReminderUiStyle.blue), null, null, null)
            compoundDrawablePadding = dp(10)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        brand.addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        header.addView(brand)
        reminderBadge.apply {
            text = "•  Reminder"
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = ReminderUiStyle.background(context, "#1C2A38", radius = 20)
            contentDescription = "Reminder active"
        }
        header.addView(reminderBadge)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val activity = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = ReminderUiStyle.background(context, "#1C2A39", "#182432", 18)
        }
        timing.setCompoundDrawablesRelativeWithIntrinsicBounds(
            ReminderIconDrawable(context, ReminderIconDrawable.Kind.CLOCK, ReminderUiStyle.blue), null, null, null)
        timing.compoundDrawablePadding = dp(8)
        activity.addView(timing, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        activity.addView(activityName, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        activity.addView(scheduleLabel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val progressRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        progress.apply {
            isIndeterminate = false; max = 1_000
            val track = ReminderUiStyle.background(context, "#2C3C50", radius = 4, stroke = false)
            val fill = ClipDrawable(ReminderUiStyle.background(context, "#77B8F1", "#579ADC", 4, false), Gravity.START, ClipDrawable.HORIZONTAL)
            progressDrawable = LayerDrawable(arrayOf(track, fill)).apply {
                setId(0, android.R.id.background); setId(1, android.R.id.progress)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        progressRow.addView(progress, LayoutParams(0, dp(6), 1f))
        countdown.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        progressRow.addView(countdown, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
        activity.addView(progressRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        announcement = StrictBotAnnouncementView(context, message, eventKey, allowWhileLocked,
            reminderStyle = true, reminderContent = activity)
        addView(announcement, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })

        val information = ReminderUiStyle.label(context, 12f, ReminderUiStyle.secondary).apply {
            text = "Unlock to open your task. This reminder closes automatically."
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                ReminderIconDrawable(context, ReminderIconDrawable.Kind.INFO, ReminderUiStyle.blue), null, null, null)
            compoundDrawablePadding = dp(10)
        }
        addView(information, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18); bottomMargin = dp(18) })
        addView(View(context).apply { setBackgroundColor(Color.parseColor("#263647")) },
            LayoutParams(LayoutParams.MATCH_PARENT, dp(1)).apply { bottomMargin = dp(16) })
        ReminderUiStyle.styleButton(openButton, true)
        openButton.text = "OPEN TASK"
        openButton.contentDescription = "Open task"
        openButton.minimumHeight = dp(56)
        ReminderUiStyle.icon(openButton, ReminderIconDrawable.Kind.ARROW, end = true)
        ReminderUiStyle.click(openButton) {
            if (!openPending && !dismissRequested) { setOpenPending(true); onOpen() }
        }
        addView(openButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        ReminderUiStyle.styleButton(dismissButton, false)
        dismissButton.text = "DISMISS REMINDER"
        dismissButton.contentDescription = "Dismiss reminder"
        ReminderUiStyle.icon(dismissButton, ReminderIconDrawable.Kind.CLOSE)
        ReminderUiStyle.click(dismissButton) {
            if (!dismissRequested) { dismissRequested = true; dismissButton.isEnabled = false; onDismiss() }
        }
        addView(dismissButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        refreshCountdown()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val compact = available < dp(280) || resources.configuration.fontScale > 1.2f
        if (compactHeader != compact) {
            compactHeader = compact
            header.orientation = if (compact) VERTICAL else HORIZONTAL
            brand.layoutParams = LayoutParams(if (compact) LayoutParams.MATCH_PARENT else 0, LayoutParams.WRAP_CONTENT,
                if (compact) 0f else 1f)
            reminderBadge.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                if (compact) topMargin = dp(8) else marginStart = dp(12)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
    internal fun refreshCountdown() {
        val state = ReminderUiState.from(schedule, now(), openingDuration, message)
        subtitle.text = state.headerSubtitle
        val combined = when (state.phase) {
            ReminderUiState.Phase.ENDED, ReminderUiState.Phase.UNKNOWN -> state.timingPrefix
            else -> "${state.timingPrefix} ${state.remainingLabel}"
        }
        timing.text = SpannableString(combined).apply {
            if (state.phase == ReminderUiState.Phase.UPCOMING || state.phase == ReminderUiState.Phase.OPEN)
                setSpan(ForegroundColorSpan(ReminderUiStyle.blue), state.timingPrefix.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        activityName.text = state.activityName
        scheduleLabel.text = state.scheduleLabel
        countdown.text = state.countdownLabel
        countdown.contentDescription = "${state.remainingLabel} remaining"
        progress.setProgress(state.progress, isAttachedToWindow)
    }
    internal fun setOpenPending(pending: Boolean) {
        openPending = pending
        openButton.isEnabled = !pending && !dismissRequested
        openButton.text = if (pending) "Opening task…" else "OPEN TASK"
        openButton.contentDescription = if (pending) "Opening task" else "Open task"
    }
    internal fun resetOpenPending() = setOpenPending(false)
    private fun startTicker() { if (!ticking) { ticking = true; ticker.run() } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); startTicker() }
    override fun onDetachedFromWindow() { main.removeCallbacks(ticker); ticking = false; super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && isAttachedToWindow) startTicker()
        else { main.removeCallbacks(ticker); ticking = false }
    }
}
