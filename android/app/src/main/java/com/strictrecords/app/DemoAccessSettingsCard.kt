@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

/**
 * Settings-only demo access card styled in the unified EverydayTropicalTheme.
 * Never alters real points or history records.
 */
object DemoAccessSettingsCard {
    private fun dp(context: Context, n: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, n, context.resources.displayMetrics).toInt()

    fun create(context: Context, actualPoints: () -> Int): View {
        val p = EverydayTropicalTheme.palette(context)
        val handler = Handler(Looper.getMainLooper())
        val card = TropicalDesignComponents.standardCard(
            context = context,
            paddingDp = EverydayTropicalTheme.Spacing.CARD_PADDING_DP,
            cornerDp = 18f,
            accentGoldBorder = true,
            bottomMarginDp = 14f
        )

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8f) }
        }
        headerRow.addView(TextView(context).apply {
            text = "Demo Access Mode"
            textSize = EverydayTropicalTheme.Typography.CARD_TITLE_SP
            typeface = EverydayTropicalTheme.serifBold(context)
            tag = "editorial_serif"
            setTextColor(Color.parseColor(p.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(
            TropicalDesignComponents.statusIndicator(
                context,
                "DEMO",
                TropicalDesignComponents.BadgeTone.GOLD
            )
        )
        card.addView(headerRow)

        card.addView(TextView(context).apply {
            text = "Temporarily simulate sufficient points (81) for 30 seconds to test entertainment-app unlocking. Real points and history remain untouched."
            textSize = EverydayTropicalTheme.Typography.SECONDARY_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(context, 10f))
        })

        val balance = TextView(context).apply {
            textSize = EverydayTropicalTheme.Typography.BODY_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.textPrimary))
            setPadding(0, 0, 0, dp(context, 4f))
        }
        val countdown = TextView(context).apply {
            textSize = EverydayTropicalTheme.Typography.KEY_NUMBER_SP
            typeface = EverydayTropicalTheme.monoBold(context)
            tag = "telemetry_type"
            setTextColor(Color.parseColor(p.green))
            setPadding(0, 0, 0, dp(context, 6f))
        }
        val dates = TextView(context).apply {
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansRegular(context)
            setTextColor(Color.parseColor(p.textSecondary))
            setLineSpacing(dp(context, 2f).toFloat(), 1f)
            setPadding(0, 0, 0, dp(context, 6f))
        }
        val status = TextView(context).apply {
            textSize = EverydayTropicalTheme.Typography.METADATA_SP
            typeface = EverydayTropicalTheme.sansBold(context)
            setTextColor(Color.parseColor(p.amber))
            setPadding(0, 0, 0, dp(context, 12f))
        }
        card.addView(balance)
        card.addView(countdown)
        card.addView(dates)
        card.addView(status)

        var previousActive = false
        var activateClick: () -> Unit = {}
        val activateBtn = TropicalDesignComponents.primaryButton(context, "Activate Demo Unlock", useGold = true) {
            activateClick()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8f) }
        }
        card.addView(activateBtn)

        var refreshClick: () -> Unit = {}
        val refreshBtn = TropicalDesignComponents.secondaryButton(context, "Refresh Availability") {
            refreshClick()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(refreshBtn)

        fun date(ms: Long) = if (ms <= 0) "Not used" else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

        fun update() {
            val state = DemoAccessManager.view(context)
            val active = state.optBoolean("active")
            balance.text = "Actual Points Balance: ${actualPoints()} pts"
            countdown.text = if (active) {
                "00:${((state.optLong("remaining_ms") + 999) / 1000).toString().padStart(2, '0')} · Demo Score 81"
            } else {
                "Inactive"
            }
            countdown.setTextColor(Color.parseColor(if (active) p.green else p.textSecondary))
            dates.text = "Last activation: ${date(state.optLong("last_successful_activation_ms"))}\nNext eligible: ${if (state.optLong("next_eligible_ms") > 0) date(state.optLong("next_eligible_ms")) else "Verify with service"}"
            if (!state.isNull("cooldown_remaining_ms") && state.optLong("cooldown_remaining_ms") > 0) {
                val seconds = state.optLong("cooldown_remaining_ms") / 1000
                dates.append("\nCooldown: ${seconds / 86400}d ${(seconds / 3600) % 24}h ${(seconds / 60) % 60}m")
            }
            status.text = state.optString("message")
            val canActivate = state.optBoolean("available") && !active
            activateBtn.isEnabled = canActivate
            activateBtn.alpha = if (canActivate) 1f else 0.45f
            val canRefresh = state.optBoolean("configured") && !state.optBoolean("busy")
            refreshBtn.isEnabled = canRefresh
            refreshBtn.alpha = if (canRefresh) 1f else 0.55f
            if (previousActive && !active) {
                Toast.makeText(
                    context,
                    "Demo access expired. Your original points balance and restrictions have been restored.",
                    Toast.LENGTH_LONG
                ).show()
            }
            previousActive = active
        }

        activateClick = {
            if (activateBtn.isEnabled) {
                TropicalDesignComponents.confirmationDialog(
                    context = context,
                    title = "Activate Demo Unlock?",
                    message = "Temporarily simulate an effective score of 81 for 30 seconds? Your real points and history will remain unchanged.",
                    confirmLabel = "Activate",
                    cancelLabel = "Cancel"
                ) {
                    activateBtn.isEnabled = false
                    DemoAccessManager.activate(context) { update() }
                }
            }
        }
        refreshClick = {
            if (refreshBtn.isEnabled) {
                refreshBtn.isEnabled = false
                DemoAccessManager.refresh(context) { update() }
            }
        }

        val tick = object : Runnable {
            override fun run() {
                if (card.isAttachedToWindow) {
                    update()
                    handler.postDelayed(this, 1000)
                }
            }
        }
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                update()
                DemoAccessManager.refresh(context) { if (card.isAttachedToWindow) update() }
                handler.post(tick)
            }

            override fun onViewDetachedFromWindow(v: View) {
                handler.removeCallbacks(tick)
            }
        })
        update()
        return card
    }
}
