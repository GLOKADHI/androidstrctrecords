@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Calm circular countdown ring view for Family Mode.
 * Adapts smoothly to both Light Mode (Summer Day) and Dark Mode (Tropical Monsoon)
 * using restrained natural botanical green, antique gold tip, and muted terracotta warning.
 */
class FamilyModeCountdownRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var progress: Float = 0f // 0.0 to 1.0
    private var isWarning: Boolean = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(4f)
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(5f)
        strokeCap = Paint.Cap.ROUND
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val dotGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val boundsRect = RectF()

    init {
        refreshThemeColors()
    }

    fun refreshThemeColors() {
        val p = EverydayTropicalTheme.palette(context)
        trackPaint.color = if (p.isLight) Color.parseColor("#33284B37") else Color.parseColor("#33F4EFE4")
        val tintHex = if (isWarning) p.error else p.green
        val tintColor = Color.parseColor(tintHex)
        val tipColor = Color.parseColor(if (isWarning) p.error else p.accentGold)
        progressPaint.color = tintColor
        dotPaint.color = tipColor
        dotGlowPaint.color = Color.argb(
            75,
            Color.red(tipColor),
            Color.green(tipColor),
            Color.blue(tipColor)
        )
        invalidate()
    }

    fun setProgress(value: Float, warning: Boolean = false) {
        val clamped = value.coerceIn(0f, 1f)
        if (progress != clamped || isWarning != warning) {
            progress = clamped
            isWarning = warning
            refreshThemeColors()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val size = min(width, height).toFloat()
        if (size <= 0f) return

        val padding = dp(12f)
        val cx = width / 2f
        val cy = height / 2f
        val radius = (size / 2f) - padding

        boundsRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // 1. Background circle track
        canvas.drawCircle(cx, cy, radius, trackPaint)

        // 2. Progress arc starting from top (-90 deg)
        val sweepAngle = 360f * progress
        if (sweepAngle > 0f) {
            canvas.drawArc(boundsRect, -90f, sweepAngle, false, progressPaint)

            // 3. Restrained antique-gold tip marker
            val angleRad = Math.toRadians((-90f + sweepAngle).toDouble())
            val dotX = cx + radius * cos(angleRad).toFloat()
            val dotY = cy + radius * sin(angleRad).toFloat()

            canvas.drawCircle(dotX, dotY, dp(7f), dotGlowPaint)
            canvas.drawCircle(dotX, dotY, dp(4f), dotPaint)
        }
    }

    private fun dp(value: Float): Float {
        return value * resources.displayMetrics.density
    }
}
