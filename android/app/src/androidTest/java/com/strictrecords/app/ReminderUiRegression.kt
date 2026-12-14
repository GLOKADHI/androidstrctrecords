package com.strictrecords.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Real Android view measurements and button callbacks; no business DB or scheduling writes. */
object ReminderUiRegression {
    private data class Spec(val width: Int, val height: Int, val font: Float)
    private class Clock(var value: Long)
    private class PreferencesContext(base: Context) : ContextWrapper(base) {
        private val prefix = "reminder-ui-regression-${UUID.randomUUID()}-"
        private val names = linkedSetOf<String>()
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val key = prefix + name
            names += key
            return baseContext.getSharedPreferences(key, mode)
        }
        fun resetVoice(enabled: Boolean) {
            getSharedPreferences("strictbot_popup", Context.MODE_PRIVATE).edit()
                .putBoolean("voice_enabled", enabled).commit()
        }
        fun close() { names.forEach { baseContext.deleteSharedPreferences(it) } }
    }

    fun run(instrumentation: Instrumentation) {
        val output = File(instrumentation.targetContext.cacheDir, "reminder-ui-regression").apply { mkdirs() }
        val report = JSONObject()
            .put("scope", "Actual reminder View rendering and UI callback checks on Android runtime")
            .put("device", Build.MODEL).put("sdk", Build.VERSION.SDK_INT)
            .put("database_writes", false).put("scheduler_changes", false)
            .put("audible_tts", "Not asserted: existing audio/ringer/DND safety policy is preserved")
            .put("navigation", "Passed callbacks only; no real task or ledger action opened")
        val cases = JSONArray()
        val contexts = mutableListOf<PreferencesContext>()
        val announcements = mutableListOf<StrictBotAnnouncementView>()
        try {
            for (spec in listOf(Spec(320, 480, 2f), Spec(360, 740, 1f), Spec(740, 360, 1.3f), Spec(800, 1280, 1f))) {
                instrumentation.runOnMainSync {
                    val config = Configuration(instrumentation.targetContext.resources.configuration).apply {
                        fontScale = spec.font
                        screenWidthDp = spec.width
                        screenHeightDp = spec.height
                        smallestScreenWidthDp = minOf(spec.width, spec.height)
                        orientation = if (spec.width > spec.height) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                    }
                    val themed = ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(config), android.R.style.Theme_Material_NoActionBar)
                    val context = PreferencesContext(themed).also { contexts += it }
                    context.resetVoice(false)
                    val density = context.resources.displayMetrics.density
                    val clock = Clock(1_800_000_000_000L)
                    val schedule = ReminderSchedule("Hourly Discipline Check", clock.value + 60_000L, clock.value + 3_660_000L)
                    var openCalls = 0
                    var dismissCalls = 0
                    fun card(): StrictBotReminderCardView = StrictBotReminderCardView(
                        context = context,
                        message = "Next activity opens in 1 minute. Hourly Discipline Check.",
                        eventKey = "reminder-ui-regression:${spec.width}:$openCalls:$dismissCalls",
                        schedule = schedule,
                        now = { clock.value },
                        onOpen = { openCalls++ },
                        onDismiss = { dismissCalls++ }
                    ).also { it.announcement.setAutoSpeak(false); announcements += it.announcement }
                    val view = card()
                    val surface = RestrictionPopupSurface(context, view)
                    val insetPixels = (24 * density).toInt()
                    val insets = if (Build.VERSION.SDK_INT >= 30) WindowInsets.Builder()
                        .setInsets(WindowInsets.Type.systemBars(), Insets.of(0, insetPixels, 0, insetPixels)).build()
                    else {
                        @Suppress("DEPRECATION")
                        WindowInsets::class.java.getDeclaredConstructor(Rect::class.java)
                            .apply { isAccessible = true }.newInstance(Rect(0, insetPixels, 0, insetPixels))
                    }
                    surface.dispatchApplyWindowInsets(insets)
                    val width = (spec.width * density).toInt()
                    val height = (spec.height * density).toInt()
                    fun layout() {
                        surface.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                        surface.layout(0, 0, width, height)
                    }
                    layout()
                    val all = descendants(surface)
                    val buttons = all.filterIsInstance<Button>().filter { visibleInTree(it) }
                    check(buttons.size == 4) { "Expected Speak, Mute/Unmute, Open, Dismiss; got ${buttons.map { it.text }}" }
                    check(buttons.all { it.height + 1 >= 48 * density && it.width + 1 >= 48 * density }) { "Touch target below 48dp: ${buttons.map { "${it.text}:${it.width / density}x${it.height / density}" }}" }
                    check(view.width in 1..width) { "Card exceeds viewport" }
                    check(surface.paddingTop >= insetPixels && surface.paddingBottom >= insetPixels) { "System insets not respected" }
                    assertTextNotClipped(all.filterIsInstance<TextView>())
                    check(texts(surface).any { it.contains(schedule.activityName) }) { "Actual activity name absent" }
                    val before = texts(surface)
                    clock.value += 10_000L
                    view.refreshCountdown()
                    layout()
                    val after = texts(surface)
                    check(before != after) { "Countdown text did not update with clock" }
                    clock.value = schedule.startMs + 1_000L
                    view.refreshCountdown()
                    layout()
                    check(texts(surface).none { Regex("(^|\\s)-\\d+:\\d+").containsMatchIn(it) }) { "Negative countdown shown after window opens" }
                    assertTextNotClipped(descendants(surface).filterIsInstance<TextView>())
                    clock.value = schedule.endMs + 1_000L
                    view.refreshCountdown()
                    layout()
                    check(texts(surface).none { Regex("(^|\\s)-\\d+:\\d+").containsMatchIn(it) }) { "Negative countdown shown after window closes" }
                    assertTextNotClipped(descendants(surface).filterIsInstance<TextView>())
                    clock.value = schedule.startMs - 60_000L
                    view.refreshCountdown()
                    layout()
                    val scroll = surface.getChildAt(0) as ScrollView
                    scroll.scrollTo(0, view.height)
                    val dismissY = yInside(view.dismissButton, scroll)
                    check(dismissY >= scroll.paddingTop - 2 && dismissY + view.dismissButton.height <= scroll.height - scroll.paddingBottom + 2) {
                        "Dismiss action cannot be reached by scrolling: y=$dismissY scroll=${scroll.height} button=${view.dismissButton.height}"
                    }
                    scroll.scrollTo(0, 0)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    surface.draw(Canvas(bitmap))
                    val image = "reminder-${spec.width}x${spec.height}-font${spec.font}.png"
                    File(output, image).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()

                    view.announcement.speakButton.performClick()
                    check(StrictBotPopupSpeech.isVoiceEnabled(context)) { "Speak did not enable voice" }
                    check(view.announcement.speakButton.isActivated && !view.announcement.voiceButton.isActivated) { "Speak is not the primary voice action when enabled" }
                    view.announcement.voiceButton.performClick()
                    check(!StrictBotPopupSpeech.isVoiceEnabled(context)) { "Immediate independent Mute was suppressed" }
                    check(view.announcement.voiceButton.text.toString().contains("Unmute", ignoreCase = true)) { "Muted state does not offer Unmute" }
                    check(!view.announcement.speakButton.isActivated && view.announcement.voiceButton.isActivated) { "Unmute is not primary while muted" }
                    view.announcement.releaseSpeech()

                    context.resetVoice(false)
                    val unmute = card()
                    check(unmute.announcement.voiceButton.text.toString().contains("Unmute", ignoreCase = true))
                    unmute.announcement.voiceButton.performClick()
                    check(StrictBotPopupSpeech.isVoiceEnabled(context)) { "Unmute did not enable voice" }
                    check(unmute.announcement.voiceButton.text.toString().contains("Mute", ignoreCase = true))
                    check(unmute.announcement.speakButton.isActivated && !unmute.announcement.voiceButton.isActivated) { "Speak is not primary after unmuting" }
                    unmute.announcement.releaseSpeech()

                    view.openButton.performClick()
                    view.openButton.performClick()
                    check(openCalls == 1) { "Open callback ran $openCalls times on immediate double-tap" }
                    check(!view.openButton.isEnabled) { "Open does not remain disabled while pending" }
                    view.resetOpenPending()
                    check(view.openButton.isEnabled) { "Open pending state could not reset" }
                    val dismiss = card()
                    dismiss.dismissButton.performClick()
                    dismiss.dismissButton.performClick()
                    check(dismissCalls == 1) { "Dismiss callback ran $dismissCalls times on immediate double-tap" }
                    cases.put(JSONObject()
                        .put("width_dp", spec.width).put("height_dp", spec.height).put("font_scale", spec.font)
                        .put("touch_targets_48dp", true).put("text_not_clipped", true).put("insets_respected", true)
                        .put("dismiss_reachable", true).put("countdown_changed", true).put("no_negative_countdown", true)
                        .put("window_end_rendered", true)
                        .put("speak_mute_unmute", true).put("open_single_callback", true).put("dismiss_single_callback", true)
                        .put("pending_reset", true).put("image", image))
                }
            }
            report.put("cases", cases).put("status", "PASSED")
            File(output, "report.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_OK, Bundle().apply { putString("reminder_ui", report.toString()) })
        } catch (error: Throwable) {
            report.put("cases", cases).put("status", "FAILED").put("error", error.stackTraceToString())
            File(output, "report.json").writeText(report.toString(2))
            instrumentation.finish(Activity.RESULT_CANCELED, Bundle().apply { putString("reminder_ui", report.toString()) })
        } finally {
            instrumentation.runOnMainSync {
                announcements.forEach { it.releaseSpeech() }
                contexts.forEach { it.close() }
            }
        }
    }

    private fun descendants(root: View): List<View> {
        val result = mutableListOf<View>()
        fun visit(view: View) {
            result += view
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(root)
        return result
    }

    private fun texts(root: View) = descendants(root).filterIsInstance<TextView>()
        .filter { visibleInTree(it) }.map { it.text.toString() }

    private fun visibleInTree(view: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current.visibility != View.VISIBLE) return false
            current = current.parent as? View
        }
        return true
    }

    private fun assertTextNotClipped(views: List<TextView>) {
        for (view in views.filter { visibleInTree(it) && it.text.isNotEmpty() }) {
            val layout = view.layout ?: error("Text has no measured layout: ${view.text}")
            val availableHeight = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
            val availableWidth = view.width - view.compoundPaddingLeft - view.compoundPaddingRight
            check(layout.height <= availableHeight + 2) { "Text vertically clipped: ${view.text}" }
            for (line in 0 until layout.lineCount) {
                check(layout.getEllipsisCount(line) == 0) { "Text ellipsized: ${view.text}" }
                check(layout.getLineWidth(line) <= availableWidth + 2) { "Text horizontally clipped: ${view.text}" }
            }
        }
    }

    private fun yInside(view: View, scroll: ScrollView): Int {
        var y = view.top
        var parent = view.parent as? View
        while (parent != null && parent !== scroll) {
            y += parent.top - parent.scrollY
            parent = parent.parent as? View
        }
        check(parent === scroll) { "Action is outside the scrollable surface" }
        return y - scroll.scrollY
    }
}
