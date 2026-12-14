@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full-screen lock-screen alarm fallback when Accessibility / Usage Access remains
 * disabled past the grace deadline while the device screen is locked/off.
 *
 * Uses Android's supported Activity lock-screen flags + `KeyguardManager.requestDismissKeyguard()`
 * instead of relying on TYPE_APPLICATION_OVERLAY (which Android blocks over secure keyguards).
 */
class AccessibilityLockScreenAlarmActivity : Activity() {

    private val uiHandler = Handler(Looper.getMainLooper())
    private var missingAccessType: String = AccessibilityGraceManager.MISSING_TYPE_ACCESSIBILITY
    private var deadlineWallMs: Long = 0L
    private lateinit var countdownLabel: TextView
    private lateinit var openSettingsBtn: TextView

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val status = AccessibilityGraceManager.checkAccessibilityState(this@AccessibilityLockScreenAlarmActivity)
            if (!status.isInterrupted) {
                finish()
                return
            }
            val now = System.currentTimeMillis()
            val overdueSec = maxOf(0L, (now - deadlineWallMs) / 1000L)
            val mm = overdueSec / 60L
            val ss = overdueSec % 60L
            countdownLabel.text = "OVERDUE -%02d:%02d • Grace deadline expired".format(mm, ss)
            uiHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        missingAccessType = intent.getStringExtra(EXTRA_MISSING_TYPE)
            ?: AccessibilityGraceManager.MISSING_TYPE_ACCESSIBILITY
        deadlineWallMs = intent.getLongExtra(EXTRA_DEADLINE_WALL_MS, System.currentTimeMillis())

        buildUi()
        uiHandler.post(tickRunnable)
    }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val pal = EverydayTropicalTheme.palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor(pal.bg))
            setPadding(dp(24f), dp(32f), dp(24f), dp(32f))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(24f), dp(22f), dp(24f))
            background = GradientDrawable().apply {
                cornerRadius = dp(20f).toFloat()
                setColor(Color.parseColor(pal.surfaceSolid))
                setStroke(dp(1.5f), Color.parseColor(pal.error))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        card.addView(TextView(this).apply {
            text = "STRICTRECORDS • PERMISSION REQUIRED"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(pal.error))
            letterSpacing = 0.08f
        })

        card.addView(TextView(this).apply {
            text = when (missingAccessType) {
                AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS -> "Usage Access Disabled"
                AccessibilityGraceManager.MISSING_TYPE_BOTH -> "Accessibility & Usage Access OFF"
                else -> "Accessibility Service Turned OFF"
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = EverydayTropicalTheme.serifBold(this@AccessibilityLockScreenAlarmActivity)
            setTextColor(Color.parseColor(pal.textPrimary))
            setPadding(0, dp(8f), 0, dp(6f))
        })

        countdownLabel = TextView(this).apply {
            text = "OVERDUE -00:00"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(EverydayTropicalTheme.monoRegular(this@AccessibilityLockScreenAlarmActivity), Typeface.BOLD)
            setTextColor(Color.parseColor(pal.amber))
            setPadding(0, 0, 0, dp(12f))
        }
        card.addView(countdownLabel)

        card.addView(TextView(this).apply {
            text = "StrictRecords monitoring cannot run while Accessibility is turned off. Re-enable it in Android Settings to clear this alert."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Color.parseColor(pal.textSecondary))
            setPadding(0, 0, 0, dp(18f))
        })

        openSettingsBtn = TropicalDesignComponents.primaryButton(
            context = this,
            label = "Open Accessibility Settings",
            useGold = true
        ) {
            openSettingsAfterKeyguardDismiss()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10f) }
        }
        card.addView(openSettingsBtn)

        card.addView(
            TropicalDesignComponents.secondaryButton(this, "Dismiss Screen") {
                finish()
            }
        )

        root.addView(card)
        setContentView(root)
    }

    private fun openSettingsAfterKeyguardDismiss() {
        val action = if (missingAccessType == AccessibilityGraceManager.MISSING_TYPE_USAGE_ACCESS) {
            Settings.ACTION_USAGE_ACCESS_SETTINGS
        } else {
            Settings.ACTION_ACCESSIBILITY_SETTINGS
        }
        val launch = {
            runCatching {
                startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            finish()
        }
        val km = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        if (km == null || !km.isKeyguardLocked) {
            launch()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() { launch() }
                override fun onDismissCancelled() {}
                override fun onDismissError() {}
            })
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_MISSING_TYPE = "missing_access_type"
        const val EXTRA_DEADLINE_WALL_MS = "deadline_wall_ms"
    }
}
