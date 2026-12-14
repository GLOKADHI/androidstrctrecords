@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Shared voice owner. Reminder styling is opt-in; other announcement surfaces retain their UI. */
internal class StrictBotAnnouncementView(
    context: Context,
    message: String,
    private var eventKey: String,
    private val allowWhileLocked: Boolean = false,
    private val reminderStyle: Boolean = false,
    private val reminderContent: View? = null
) : LinearLayout(context) {
    val bot = DisciplineBotWalkingView(context)
    private var spokenMessage = message
    private var speech: StrictBotPopupSpeech? = null
    private var announceOnShow = true
    private val messageLabel = TextView(context)
    private val status = TextView(context)
    internal val speakButton: Button = if (reminderStyle) ReminderActionButton(context) else Button(context)
    internal val voiceButton: Button = if (reminderStyle) ReminderActionButton(context) else Button(context)
    private var preparing = false
    private var speaking = false
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    init {
        orientation = VERTICAL
        if (reminderStyle) buildReminder() else buildOriginal()
        val speak = {
            StrictBotPopupSpeech.setVoiceEnabled(context, true)
            updateVoiceLabel()
            ensureSpeech().speak(spokenMessage, eventKey, manual = true)
        }
        val toggle = {
            val enabled = !StrictBotPopupSpeech.isVoiceEnabled(context)
            StrictBotPopupSpeech.setVoiceEnabled(context, enabled)
            updateVoiceLabel()
            if (enabled) ensureSpeech().speak(spokenMessage, eventKey, manual = true)
            else { pauseSpeech(); status.text = "Voice muted" }
        }
        if (reminderStyle) {
            ReminderUiStyle.click(speakButton, speak)
            ReminderUiStyle.click(voiceButton, toggle)
        } else {
            speakButton.setOnClickListener { speak() }
            voiceButton.setOnClickListener { toggle() }
        }
        updateVoiceLabel()
    }

    private fun buildOriginal() {
        setPadding(dp(10), dp(6), dp(10), dp(8))
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#0B2028")); cornerRadius = dp(12).toFloat()
            setStroke(dp(1), Color.parseColor("#20566B"))
        }
        val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bot.contentDescription = "StrictBot assistant"
        bot.setPresentation(scale = 1.15f, stationary = true)
        row.addView(bot, LayoutParams(dp(112), dp(96)))
        row.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(TextView(context).apply {
                text = "StrictBot"; textSize = 14f; setTextColor(Color.parseColor("#56DCED"))
                setTypeface(typeface, Typeface.BOLD)
            })
            status.textSize = 11f; status.setTextColor(Color.parseColor("#B1C7D3"))
            status.text = "Your routine companion"
            addView(status)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        messageLabel.text = spokenMessage; messageLabel.textSize = 13f; messageLabel.setTextColor(Color.WHITE)
        messageLabel.setPadding(0, 0, 0, dp(6))
        addView(messageLabel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val controls = LinearLayout(context).apply { orientation = HORIZONTAL }
        fun style(button: Button) {
            button.textSize = 11f; button.isAllCaps = false; button.minWidth = 0
            button.minimumWidth = 0; button.minimumHeight = dp(44)
            button.setPadding(dp(8), dp(4), dp(8), dp(4))
            button.setTextColor(Color.parseColor("#59E4C2"))
            button.background = GradientDrawable().apply { setColor(Color.parseColor("#102F35")); cornerRadius = dp(8).toFloat() }
        }
        style(speakButton); speakButton.text = "Speak"; speakButton.contentDescription = "Hear this StrictBot message"
        controls.addView(speakButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
        style(voiceButton)
        controls.addView(voiceButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildReminder() {
        val identity = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(14), dp(8))
            background = ReminderUiStyle.background(context, "#192634", "#17222F", 18)
        }
        bot.contentDescription = "StrictBot, crowned routine companion"
        bot.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        bot.setPresentation(.8f, stationary = true)
        identity.addView(bot, LayoutParams(dp(68), dp(78)).apply { marginEnd = dp(12) })
        identity.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(ReminderUiStyle.label(context, 20f, bold = true).apply { text = "StrictBot" })
            addView(ReminderUiStyle.label(context, 13f, ReminderUiStyle.secondary).apply {
                text = "Your routine companion"; setPadding(0, dp(5), 0, 0)
            })
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(identity, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val content = reminderContent ?: ReminderUiStyle.label(context, 16f).apply { text = spokenMessage }
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        val controls = LinearLayout(context).apply { orientation = HORIZONTAL }
        ReminderUiStyle.styleButton(speakButton, true)
        speakButton.text = "Speak"; speakButton.contentDescription = "Hear this StrictBot message"
        ReminderUiStyle.icon(speakButton, ReminderIconDrawable.Kind.SPEAK)
        controls.addView(speakButton, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(10) })
        ReminderUiStyle.styleButton(voiceButton, false)
        controls.addView(voiceButton, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        status.apply {
            textSize = 12f; setTextColor(ReminderUiStyle.secondary); includeFontPadding = false
            text = if (StrictBotPopupSpeech.isVoiceEnabled(context)) "Voice on" else "Voice muted"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7) })
    }

    private fun updateVoiceLabel() {
        val enabled = StrictBotPopupSpeech.isVoiceEnabled(context)
        voiceButton.text = if (enabled) "Mute" else if (reminderStyle) "Unmute" else "Voice off"
        voiceButton.contentDescription = if (enabled) "Mute popup speech" else "Enable popup speech"
        if (reminderStyle) {
            // Make the currently useful voice action primary in both voice states.
            ReminderUiStyle.styleButton(speakButton, enabled)
            ReminderUiStyle.styleButton(voiceButton, !enabled)
            speakButton.isActivated = enabled
            voiceButton.isActivated = !enabled
            ReminderUiStyle.icon(voiceButton, if (enabled) ReminderIconDrawable.Kind.MUTE else ReminderIconDrawable.Kind.SPEAK)
        }
    }
    private fun renderSpeechState() {
        if (!reminderStyle) return
        speakButton.text = if (preparing) "Preparing…" else "Speak"
        speakButton.isEnabled = !preparing
        if (speaking) bot.startAnimation() else bot.stopAnimation()
    }
    private fun ensureSpeech(): StrictBotPopupSpeech = speech ?: StrictBotPopupSpeech(context,
        onSpeaking = {
            speaking = it; preparing = false; bot.setSpeaking(it); renderSpeechState()
        },
        onStatus = {
            status.text = it
            preparing = it == "Preparing voice…"
            renderSpeechState()
        }, allowWhileLocked = allowWhileLocked).also { speech = it }

    fun setMessage(message: String, key: String = eventKey) {
        if (message != spokenMessage || key != eventKey) pauseSpeech()
        spokenMessage = message; eventKey = key; messageLabel.text = message
    }
    fun pauseSpeech() {
        speech?.stop(); preparing = false; speaking = false; bot.setSpeaking(false); renderSpeechState()
    }
    fun setAutoSpeak(enabled: Boolean) {
        announceOnShow = enabled
        if (!enabled) pauseSpeech() else if (isAttachedToWindow) announce()
    }
    fun releaseSpeech() {
        speech?.close(); speech = null; preparing = false; speaking = false; bot.setSpeaking(false); renderSpeechState()
    }
    private fun announce() {
        updateVoiceLabel()
        if (announceOnShow && isShown) ensureSpeech().speak(spokenMessage, eventKey)
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!reminderStyle) bot.startAnimation()
        post { if (isAttachedToWindow) { announce(); renderSpeechState() } }
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) { pauseSpeech(); bot.stopAnimation() }
        else if (isAttachedToWindow) {
            if (!reminderStyle) bot.startAnimation()
            announce()
            if (reminderStyle) post { renderSpeechState() }
        }
    }
    override fun onDetachedFromWindow() { releaseSpeech(); super.onDetachedFromWindow() }
}
