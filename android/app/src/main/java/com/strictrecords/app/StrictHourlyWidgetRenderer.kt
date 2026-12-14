@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews

object StrictHourlyWidgetRenderer {

    fun forHost(
        context: Context,
        id: Int,
        data: StrictHourlyWidgetData,
        host: Bundle
    ): RemoteViews {
        if (Build.VERSION.SDK_INT >= 31) {
            val sizes = host.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                .orEmpty().filter { it.width >= 80 && it.height >= 80 }.distinct().take(8)
            if (sizes.isNotEmpty()) {
                return RemoteViews(sizes.associateWith { size ->
                    render(context, id, data, size.width.toInt(), size.height.toInt())
                })
            }
        }

        val minWidth = host.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
        val maxWidth = host.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, minWidth)
        val minHeight = host.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
        val maxHeight = host.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, minHeight)

        val portrait = render(context, id, data, minWidth, maxHeight)
        return if (minWidth == maxWidth && minHeight == maxHeight) portrait else
            RemoteViews(render(context, id, data, maxWidth, minHeight), portrait)
    }

    fun render(
        context: Context,
        widgetId: Int,
        data: StrictHourlyWidgetData,
        widthDp: Int = 250,
        heightDp: Int = 140
    ): RemoteViews {
        val isCompact = widthDp < 220 || heightDp < 140
        val isExpanded = heightDp >= 190 && !isCompact

        val layoutId = when {
            isCompact -> R.layout.strict_widget_hourly_compact
            isExpanded -> R.layout.strict_widget_hourly_expanded
            else -> R.layout.strict_widget_hourly_standard
        }

        val views = RemoteViews(context.packageName, layoutId)

        // 1. Branding and Labels
        views.setTextViewText(R.id.sw_brand, "◆ STRICTROUTINES")
        views.setTextViewText(R.id.sw_badge, data.badgeText)
        views.setTextColor(R.id.sw_badge, Color.parseColor(data.badgeColor))
        views.setTextViewText(R.id.sw_slot, data.slotDisplay)

        if (!isCompact) {
            views.setTextViewText(R.id.sw_title, data.title)
            views.setTextViewText(R.id.sw_sync_badge, if (data.isPendingSync) "⚡ Pending Sync" else "⚡ Synced")
            views.setTextColor(R.id.sw_sync_badge, Color.parseColor(if (data.isPendingSync) "#F59E0B" else "#94A3B8"))

            val footerText = when (data.state) {
                HourlyWidgetState.OPEN_NOW -> "Tap to submit proof immediately"
                HourlyWidgetState.UPCOMING -> "Tap to open StrictRoutines schedule"
                HourlyWidgetState.VERIFIED -> "Tap to review completed check"
                HourlyWidgetState.MISSED -> "Tap to review routine history"
                HourlyWidgetState.ALL_CLOSED -> "Tap to open StrictRoutines"
            }
            views.setTextViewText(R.id.sw_footer, footerText)

            if (data.hasActiveWindow) {
                views.setViewVisibility(R.id.sw_action_btn, View.VISIBLE)
                views.setTextViewText(R.id.sw_action_btn, "Submit Proof →")
            } else {
                views.setViewVisibility(R.id.sw_action_btn, View.GONE)
            }
        }

        views.setTextViewText(R.id.sw_proof_info, data.proofStatusText)

        // 2. Expanded layout specifics
        if (isExpanded) {
            views.setProgressBar(R.id.sw_progress, 100, data.progressPercent, false)
            views.setTextViewText(R.id.sw_deadline, "Upcoming proof deadline: ${data.deadlineText}")
            views.setTextViewText(R.id.sw_next_activity, data.nextActivityText ?: "")
        }

        // 3. Live Countdown via Native Chronometer
        val nowMs = System.currentTimeMillis()
        if (data.countdownTargetMs > nowMs) {
            views.setViewVisibility(R.id.sw_chronometer, View.VISIBLE)
            views.setViewVisibility(R.id.sw_countdown_label, View.VISIBLE)
            views.setViewVisibility(R.id.sw_status_badge, View.GONE)
            views.setTextViewText(R.id.sw_countdown_label, data.countdownPrefix)

            val remainingMs = data.countdownTargetMs - nowMs
            val chronometerBase = SystemClock.elapsedRealtime() + remainingMs
            views.setChronometerCountDown(R.id.sw_chronometer, true)
            views.setChronometer(R.id.sw_chronometer, chronometerBase, null, true)
        } else {
            views.setViewVisibility(R.id.sw_chronometer, View.GONE)
            views.setViewVisibility(R.id.sw_countdown_label, View.GONE)
            views.setViewVisibility(R.id.sw_status_badge, View.VISIBLE)
            views.setTextViewText(R.id.sw_status_badge, data.badgeText)
            views.setTextColor(R.id.sw_status_badge, Color.parseColor(data.badgeColor))
        }

        // 4. Interaction PendingIntents
        // Tapping card opens the app
        val openIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (data.hasActiveWindow) {
                putExtra("OPEN_TAB", "HOME")
                putExtra("OPEN_MODAL", "HOURLY_CHECK")
                if (!data.activityId.isNullOrBlank()) {
                    putExtra("ACTIVITY_ID", data.activityId)
                }
            } else {
                putExtra("OPEN_TAB", "TIMELINE")
            }
        }
        val pendingOpen = PendingIntent.getActivity(
            context,
            widgetId * 10 + 1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.sw_root, pendingOpen)
        if (!isCompact) {
            views.setOnClickPendingIntent(R.id.sw_action_btn, pendingOpen)
        }

        // Tapping refresh button triggers manual reload
        val refreshIntent = Intent(context, StrictHourlyWidgetProvider::class.java).apply {
            action = StrictHourlyWidgetProvider.ACTION_REFRESH
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        }
        val pendingRefresh = PendingIntent.getBroadcast(
            context,
            widgetId * 10 + 2,
            refreshIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.sw_refresh, pendingRefresh)

        return views
    }
}
