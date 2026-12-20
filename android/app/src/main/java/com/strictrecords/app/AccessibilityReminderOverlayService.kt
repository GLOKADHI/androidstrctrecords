package com.strictrecords.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Lightweight system-wide Accessibility Reminder overlay service.
 * Reappears every 30 seconds over ordinary apps when daily Accessibility
 * disables exceed 10, overlay permission is granted, and the screen is interactive.
 */
class AccessibilityReminderOverlayService : Service() {

    companion object {
        const val CHANNEL_ID = "sr_accessibility_reminder_overlay"
        const val NOTIF_ID = 9411
        const val REMINDER_INTERVAL_MS = 30_000L
        const val THRESHOLD_COUNT = 10
        const val EXTRA_IMMEDIATE = "immediate"

        @Volatile
        private var isRunning = false

        fun startIfEligible(context: Context, immediate: Boolean = false) {
            val app = context.applicationContext
            if (isRunning && !immediate) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(app)) return
            val snap = AccessibilityOffCounter.getSnapshot(app)
            if (snap.isActive) return
            if (!snap.exceedsDailyThreshold) return
            val intent = Intent(app, AccessibilityReminderOverlayService::class.java).apply {
                if (immediate) putExtra(EXTRA_IMMEDIATE, true)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, AccessibilityReminderOverlayService::class.java)
                )
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var nextReminderElapsedMs: Long = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            val ctx = this@AccessibilityReminderOverlayService
            val snap = AccessibilityOffCounter.getSnapshot(ctx)
            if (snap.isActive || !snap.exceedsDailyThreshold) {
                removeOverlay()
                stopSelf()
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(ctx)) {
                removeOverlay()
                stopSelf()
                return
            }
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val interactive = pm?.isInteractive ?: true
            val examActive = runCatching { ExamProtectionManager.isSuspended(ctx) }.getOrDefault(false)
            val now = SystemClock.elapsedRealtime()
            if (interactive && !examActive && overlayView == null && now >= nextReminderElapsedMs) {
                showOverlay(snap.disabledToday, snap.lifetimeDisabled, snap.lastDisabledLabel)
            }
            handler.postDelayed(this, 5_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        startForeground(NOTIF_ID, buildNotification())
        nextReminderElapsedMs = 0L
        handler.post(tickRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra(EXTRA_IMMEDIATE, false) == true) {
            nextReminderElapsedMs = 0L
            handler.removeCallbacks(tickRunnable)
            handler.post(tickRunnable)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        removeOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Accessibility Reminder Overlay",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { setShowBadge(false) }
            )
        }
        val pi = PendingIntent.getActivity(
            this,
            NOTIF_ID,
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return b
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Accessibility Required")
            .setContentText("System-wide reminder active while Accessibility is off.")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun showOverlay(daily: Int, lifetime: Int, lastDisabledLabel: String) {
        if (overlayView != null) return
        val wm = windowManager ?: return
        val backdrop = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F007180E"))
            setPadding(dp(20), dp(24), dp(20), dp(24))
            setOnClickListener {
                // Tapping outside the card temporarily closes this occurrence; next shows in 30s.
                removeOverlay()
                nextReminderElapsedMs = SystemClock.elapsedRealtime() + REMINDER_INTERVAL_MS
            }
        }
        val cardBg = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor("#0F291C"))
            cornerRadius = dp(20).toFloat()
            setStroke(dp(1), Color.parseColor("#D9B56D"))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(dp(20), dp(20), dp(20), dp(22))
            isClickable = true
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        val pillBg = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor("#3A1D19"))
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.parseColor("#C87970"))
        }
        card.addView(TextView(this).apply {
            text = "Threshold Reached · $daily/$THRESHOLD_COUNT"
            textSize = 12f
            setTextColor(Color.parseColor("#E6A39B"))
            background = pillBg
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        })
        card.addView(TextView(this).apply {
            text = "Accessibility Required"
            textSize = 23f
            typeface = android.graphics.Typeface.SERIF
            setTextColor(Color.parseColor("#E4EDE4"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        })
        card.addView(TextView(this).apply {
            text = "Enable StrictRecords Accessibility to restore the required application functionality."
            textSize = 14f
            setTextColor(Color.parseColor("#C6D6C8"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        })
        card.addView(TextView(this).apply {
            val lastLabel = lastDisabledLabel.ifBlank { "Just now" }
            text = "Disabled today: $daily/$THRESHOLD_COUNT\nLifetime disabled count: $lifetime\nLast disabled: $lastLabel"
            textSize = 13.5f
            setTextColor(Color.parseColor("#B5C9BA"))
            setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        })
        card.addView(TextView(this).apply {
            text = "App controls and Dismiss remain disabled until Accessibility is actually enabled. No negative points or penalties are applied."
            textSize = 13f
            setTextColor(Color.parseColor("#91A99A"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(20) }
        })
        val goldBtnBg = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor("#D9B56D"))
            cornerRadius = dp(26).toFloat()
        }
        card.addView(TextView(this).apply {
            text = "Open Accessibility Settings"
            textSize = 15f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#07180E"))
            background = goldBtnBg
            minimumHeight = dp(52)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            setOnClickListener {
                removeOverlay()
                nextReminderElapsedMs = SystemClock.elapsedRealtime() + REMINDER_INTERVAL_MS
                runCatching {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            }
        })
        val disabledBtnBg = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.parseColor("#173A26"))
            cornerRadius = dp(26).toFloat()
            setStroke(dp(1), Color.parseColor("#2B523B"))
        }
        card.addView(TextView(this).apply {
            text = "Dismiss (Enable Accessibility First)"
            textSize = 14.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6F8877"))
            background = disabledBtnBg
            minimumHeight = dp(50)
            isEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        backdrop.addView(card)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        runCatching {
            wm.addView(backdrop, params)
            overlayView = backdrop
        }
    }

    private fun removeOverlay() {
        val v = overlayView ?: return
        runCatching { windowManager?.removeView(v) }
        overlayView = null
    }
}
