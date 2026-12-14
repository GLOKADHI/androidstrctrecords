@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class StrictHourlyWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action in listOf(
                ACTION_REFRESH,
                ACTION_BOUNDARY,
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_MY_PACKAGE_REPLACED
            )
        ) {
            val pending = goAsync()
            val released = AtomicBoolean(false)
            val handler = Handler(Looper.getMainLooper())
            val release = Runnable {
                if (released.compareAndSet(false, true)) {
                    runCatching { pending.finish() }
                }
            }
            handler.postDelayed(release, 6_000L)

            worker.execute {
                try {
                    updateWidgets(context)
                } catch (_: Exception) {
                } finally {
                    handler.removeCallbacks(release)
                    release.run()
                }
            }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        worker.execute {
            runCatching { updateWidgets(context, ids) }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        options: Bundle
    ) {
        worker.execute {
            runCatching { updateWidgets(context, intArrayOf(id)) }
        }
    }

    override fun onDisabled(context: Context) {
        cancelBoundaryAlarm(context)
    }

    companion object {
        const val ACTION_REFRESH = "com.strictrecords.app.ACTION_HOURLY_WIDGET_REFRESH"
        const val ACTION_BOUNDARY = "com.strictrecords.app.ACTION_HOURLY_WIDGET_BOUNDARY"

        private val worker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "StrictHourlyWidgetWorker").apply { isDaemon = true }
        }

        fun updateAllWidgets(context: Context) {
            worker.execute {
                runCatching { updateWidgets(context.applicationContext) }
            }
        }

        private fun updateWidgets(context: Context, widgetIds: IntArray? = null) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = widgetIds ?: manager.getAppWidgetIds(ComponentName(context, StrictHourlyWidgetProvider::class.java))
            if (ids.isEmpty()) return

            val data = StrictHourlyWidgetRepository.load(context)

            for (id in ids) {
                val options = manager.getAppWidgetOptions(id) ?: Bundle()
                val views = StrictHourlyWidgetRenderer.forHost(context, id, data, options)
                manager.updateAppWidget(id, views)
            }

            scheduleBoundaryAlarm(context, data)
        }

        private fun boundaryPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, StrictHourlyWidgetProvider::class.java).apply {
                action = ACTION_BOUNDARY
            }
            return PendingIntent.getBroadcast(
                context,
                9201,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun scheduleBoundaryAlarm(context: Context, data: StrictHourlyWidgetData) {
            val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
            val nowMs = System.currentTimeMillis()

            if (data.countdownTargetMs > nowMs) {
                val targetMs = data.countdownTargetMs
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        targetMs,
                        boundaryPendingIntent(context)
                    )
                } else {
                    alarmManager.setExact(
                        AlarmManager.RTC_WAKEUP,
                        targetMs,
                        boundaryPendingIntent(context)
                    )
                }
            } else {
                cancelBoundaryAlarm(context)
            }
        }

        private fun cancelBoundaryAlarm(context: Context) {
            val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
            alarmManager.cancel(boundaryPendingIntent(context))
        }
    }
}
