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

        @Volatile
        private var isRunning = false

        fun startIfEligible(context: Context) {
            val app = context.applicationContext
            if (isRunning) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(app)) return
            val snap = AccessibilityOffCounter.getSnapshot(app)
            if (snap.isActive) return
            if (!snap.exceedsDailyThreshold) return
            val intent = Intent(app, AccessibilityReminderOverlayService::class.java)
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
                showOverlay(snap.disabledToday, snap.lifetimeDisabled)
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

    private fun showOverlay(daily: Int, lifetime: Int) {
        if (overlayView != null) return
        val wm = windowManager ?: return
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F291C"))
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        card.addView(TextView(this).apply {
            text = "Accessibility Required"
            textSize = 16f
            setTextColor(Color.parseColor("#E4EDE4"))
            setPadding(0, 0, 0, dp(4))
        })
        card.addView(TextView(this).apply {
            text = "Threshold exceeded (>10 disables today).\nToday: $daily · Lifetime: $lifetime"
            textSize = 12.5f
            setTextColor(Color.parseColor("#91A99A"))
            setPadding(0, 0, 0, dp(10))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextView(this).apply {
            text = "Open Settings"
            textSize = 13f
            setTextColor(Color.parseColor("#07180E"))
            setBackgroundColor(Color.parseColor("#82C77D"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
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
        row.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), 1)
        })
        row.addView(TextView(this).apply {
            text = "Dismiss"
            textSize = 13f
            setTextColor(Color.parseColor("#E4EDE4"))
            setBackgroundColor(Color.parseColor("#214B2F"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                removeOverlay()
                nextReminderElapsedMs = SystemClock.elapsedRealtime() + REMINDER_INTERVAL_MS
            }
        })
        card.addView(row)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }
        runCatching {
            wm.addView(card, params)
            overlayView = card
        }
    }

    private fun removeOverlay() {
        val v = overlayView ?: return
        runCatching { windowManager?.removeView(v) }
        overlayView = null
    }
}
