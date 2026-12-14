@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.TextView

/** Proof UI consumes current shared health, never a two-provider-only preflight switch. */
object ProofAiReadiness {
    enum class Tone { READY, WORKING, WARNING, ERROR }
    data class Presentation(val text: String, val tone: Tone)

    fun resolve(
        health: AiServiceHealthManager.HealthRecord,
        evaluating: Boolean = false,
        previousFailure: Boolean = false,
        hasBackendQueue: Boolean = true
    ): Presentation {
        if (evaluating) {
            return Presentation(
                "AI review in progress — checking your evidence for consistency.",
                Tone.WORKING
            )
        }
        val provider = when (health.activeProvider) {
            LocalAiFallbackPolicy.PROVIDER -> "Offline Gemma"
            "LM_STUDIO_FALLBACK" -> "LM Studio on PC"
            "OLLAMA_FALLBACK" -> "Ollama on PC"
            "OPENAI_FALLBACK" -> "OpenAI fallback"
            "TAUFA_AI" -> "Taufa AI"
            else -> "AI review"
        }
        if (health.isAvailable) {
            if (previousFailure) {
                return Presentation(
                    "Previous AI review attempt failed — $provider is ready to retry.",
                    Tone.WARNING
                )
            }
            return Presentation(
                "AI review available — your evidence will be checked for consistency.",
                Tone.READY
            )
        }
        if (previousFailure) {
            return if (hasBackendQueue) {
                Presentation(
                    "AI review failed — your submission is queued for retry and evidence is preserved.",
                    Tone.ERROR
                )
            } else {
                Presentation(
                    "AI review failed and no review queue is active. Retry when verification is available.",
                    Tone.ERROR
                )
            }
        }
        if (health.isChecking) {
            return Presentation(
                "Checking AI review availability — your evidence is protected.",
                Tone.WORKING
            )
        }
        return if (hasBackendQueue) {
            Presentation(
                "AI review currently unavailable. Your submission will be queued for review.",
                Tone.WARNING
            )
        } else {
            Presentation(
                "AI review unavailable and no review queue is active. Verification is not currently available.",
                Tone.ERROR
            )
        }
    }

    fun render(
        view: TextView,
        health: AiServiceHealthManager.HealthRecord,
        evaluating: Boolean = false,
        previousFailure: Boolean = false,
        hasBackendQueue: Boolean = true
    ) {
        val status = resolve(health, evaluating, previousFailure, hasBackendQueue)
        val (foreground, fill, stroke) = when (status.tone) {
            Tone.READY -> Triple(
                HourlyCheckInState.Colors.NEON_GREEN,
                HourlyCheckInState.Colors.GREEN_TINT,
                HourlyCheckInState.Colors.BORDER
            )
            Tone.WORKING -> Triple(
                HourlyCheckInState.Colors.NEON_GREEN,
                HourlyCheckInState.Colors.CARD_SECONDARY,
                HourlyCheckInState.Colors.BORDER
            )
            Tone.WARNING -> Triple(
                HourlyCheckInState.Colors.WARNING_AMBER,
                HourlyCheckInState.Colors.AMBER_TINT,
                HourlyCheckInState.Colors.WARNING_AMBER
            )
            Tone.ERROR -> Triple(
                HourlyCheckInState.Colors.ERROR_RED,
                HourlyCheckInState.Colors.RED_TINT,
                HourlyCheckInState.Colors.ERROR_RED
            )
        }
        val density = view.resources.displayMetrics.density
        view.text = status.text
        view.contentDescription = status.text
        view.setTypeface(view.typeface, Typeface.NORMAL)
        view.setTextColor(Color.parseColor(foreground))
        view.background = GradientDrawable().apply {
            cornerRadius = 12f * density
            setColor(Color.parseColor(fill))
            setStroke(density.toInt().coerceAtLeast(1), Color.parseColor(stroke))
        }
    }
}
