@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.ValueAnimator
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Premium dark-green security dashboard UI for the StrictRoutines Setup screen.
 *
 * Visual tokens follow the dark-green security specification:
 * - Background: #030907
 * - Main card: #071710
 * - Secondary card: #0D1B17
 * - Primary accent / Success: #35F36A
 * - Secondary accent: #12C95A
 * - Warning: #FFBD42
 * - Error: #FF505B
 * - Primary text: #F4F8F5
 * - Secondary text: #9AAFA4
 * - Border: #263F34
 *
 * Preserves all existing permission verification, consent, and navigation callbacks in
 * [DisciplinePermissionManager] and [MainActivity].
 */
object StrictRoutinesSetupUi {

    // ── Tropical Forest Security Dashboard Tokens ────────────────────────
    const val BG_DEEP_CHARCOAL = "#071B13"
    const val BG_TOP_WASH = "#0D271C"
    const val SURFACE_MAIN_CARD = "#102B20"
    const val SURFACE_MAIN_CARD_TOP = "#143528"
    const val SURFACE_SECONDARY_CARD = "#173C2D"
    const val SURFACE_CARD_TRANSLUCENT = "#102B20"

    const val ACCENT_PRIMARY = "#A6D69A"
    const val ACCENT_SECONDARY = "#D4B56B"
    const val ACCENT_BAR_GREEN = "#A6D69A"

    const val STATUS_GRANTED = "#A6D69A"
    const val STATUS_WARN = "#D4B56B"
    const val STATUS_ERROR = "#E07A68"
    const val STATUS_OPTIONAL = "#93A697"

    const val TEXT_PRIMARY = "#F1F0E7"
    const val TEXT_SECONDARY = "#C2CDC0"
    const val TEXT_MUTED = "#93A697"
    const val TEXT_ON_ACCENT = "#071B13"

    const val BORDER_DEFAULT = "#2D5240"
    const val BORDER_CARD_BOTANICAL = "#2D5240"
    const val BORDER_SUCCESS = "#427858"
    const val BORDER_WARN = "#7C6634"
    const val BORDER_ERROR = "#7F443A"

    const val NAV_BLUR_BG = "#F2071B13"
    const val NAV_BLUR_DIVIDER = "#244735"
    const val NAV_BLUR_ACTIVE_GREEN = "#A6D69A"
    const val NAV_BLUR_INACTIVE_SAGE = "#93A697"

    private const val PROGRESS_TRACK_HEX = "#1D4031"
    private const val GREEN_SOFT_HEX = "#193829"
    private const val AMBER_SOFT_HEX = "#2E2615"
    const val RED_SOFT_HEX = "#341C19"
    private const val GREY_SOFT_HEX = "#183026"

    private var lastRenderedProgressPct: Int = -1

    enum class SetupNavDestination(val label: String, val iconKind: IconKind, val mainTabKey: String) {
        HOME("Home", IconKind.NAV_HOME, "HOME"),
        ROUTINES("Routines", IconKind.NAV_ROUTINES, "CHALLENGES"),
        FOCUS("Focus", IconKind.NAV_FOCUS, "DEVICES"),
        REPORTS("Reports", IconKind.NAV_REPORTS, "TRANSACTIONS"),
        REWARDS("Rewards", IconKind.NAV_REWARDS, "REWARDS"),
        SETTINGS("Settings", IconKind.NAV_SETTINGS, "PROFILE")
    }

    private fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()

    private fun displayBold(context: Context): Typeface = EverydayTropicalTheme.sansBold(context)
    private fun bodyBold(context: Context): Typeface = EverydayTropicalTheme.sansBold(context)
    private fun bodyNormal(context: Context): Typeface = EverydayTropicalTheme.sansRegular(context)
    private fun monoBold(context: Context): Typeface = EverydayTropicalTheme.monoBold(context)

    // ── Crisp Custom Vector Icons ────────────────────────────────────────

    enum class IconKind {
        CALENDAR,
        CLOCK,
        BELL_BADGE,
        PROFILE,
        CAMERA,
        BLUETOOTH,
        APP_GRID,
        NOTIFICATIONS,
        BATTERY,
        WIFI,
        CHECK_BADGE,
        SHIELD,
        REFRESH,
        NAV_HOME,
        NAV_ROUTINES,
        NAV_FOCUS,
        NAV_REPORTS,
        NAV_REWARDS,
        NAV_SETTINGS
    }

    class SetupVectorIconView(
        context: Context,
        private val kind: IconKind,
        private val strokeColor: Int = Color.parseColor(TEXT_PRIMARY),
        private val strokeWidthDp: Float = 1.75f
    ) : View(context) {

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = strokeColor
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = strokeColor
        }

        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor(ACCENT_PRIMARY)
        }

        private val rect = RectF()
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val sw = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                strokeWidthDp,
                resources.displayMetrics
            )
            strokePaint.strokeWidth = sw
            strokePaint.color = strokeColor
            fillPaint.color = strokeColor

            val s = minOf(w, h)
            val ox = (w - s) / 2f
            val oy = (h - s) / 2f
            val p = sw * 0.9f

            when (kind) {
                IconKind.CALENDAR -> {
                    rect.set(ox + p, oy + s * 0.2f, ox + s - p, oy + s - p)
                    canvas.drawRoundRect(rect, s * 0.14f, s * 0.14f, strokePaint)
                    canvas.drawLine(ox + p, oy + s * 0.42f, ox + s - p, oy + s * 0.42f, strokePaint)
                    canvas.drawLine(ox + s * 0.32f, oy + p, ox + s * 0.32f, oy + s * 0.27f, strokePaint)
                    canvas.drawLine(ox + s * 0.68f, oy + p, ox + s * 0.68f, oy + s * 0.27f, strokePaint)
                    val r = s * 0.045f
                    for (yy in floatArrayOf(0.58f, 0.74f)) {
                        for (xx in floatArrayOf(0.32f, 0.50f, 0.68f)) {
                            canvas.drawCircle(ox + s * xx, oy + s * yy, r, fillPaint)
                        }
                    }
                }

                IconKind.CLOCK -> {
                    val cx = ox + s * 0.5f
                    val cy = oy + s * 0.5f
                    val r = s * 0.42f
                    canvas.drawCircle(cx, cy, r, strokePaint)
                    canvas.drawLine(cx, cy, cx, cy - r * 0.52f, strokePaint)
                    canvas.drawLine(cx, cy, cx + r * 0.40f, cy + r * 0.22f, strokePaint)
                }

                IconKind.BELL_BADGE -> {
                    drawBellPath(canvas, ox, oy, s)
                    canvas.drawCircle(ox + s * 0.77f, oy + s * 0.24f, s * 0.12f, dotPaint)
                }

                IconKind.NOTIFICATIONS -> {
                    drawBellPath(canvas, ox, oy, s)
                }

                IconKind.PROFILE -> {
                    canvas.drawCircle(ox + s * 0.50f, oy + s * 0.34f, s * 0.17f, strokePaint)
                    rect.set(ox + s * 0.18f, oy + s * 0.58f, ox + s * 0.82f, oy + s * 1.06f)
                    canvas.drawArc(rect, 195f, 150f, false, strokePaint)
                }

                IconKind.CAMERA -> {
                    rect.set(ox + p, oy + s * 0.26f, ox + s - p, oy + s * 0.84f)
                    canvas.drawRoundRect(rect, s * 0.14f, s * 0.14f, strokePaint)
                    path.reset()
                    path.moveTo(ox + s * 0.30f, oy + s * 0.26f)
                    path.lineTo(ox + s * 0.38f, oy + s * 0.14f)
                    path.lineTo(ox + s * 0.62f, oy + s * 0.14f)
                    path.lineTo(ox + s * 0.70f, oy + s * 0.26f)
                    canvas.drawPath(path, strokePaint)
                    canvas.drawCircle(ox + s * 0.50f, oy + s * 0.55f, s * 0.15f, strokePaint)
                }

                IconKind.BLUETOOTH -> {
                    path.reset()
                    path.moveTo(ox + s * 0.30f, oy + s * 0.32f)
                    path.lineTo(ox + s * 0.72f, oy + s * 0.68f)
                    path.lineTo(ox + s * 0.50f, oy + s * 0.86f)
                    path.lineTo(ox + s * 0.50f, oy + s * 0.14f)
                    path.lineTo(ox + s * 0.72f, oy + s * 0.32f)
                    path.lineTo(ox + s * 0.30f, oy + s * 0.68f)
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.APP_GRID -> {
                    val gap = s * 0.10f
                    val pad = s * 0.15f
                    val box = (s - pad * 2f - gap) / 2f
                    val rad = s * 0.08f
                    for (r in 0..1) {
                        for (c in 0..1) {
                            val left = ox + pad + c * (box + gap)
                            val top = oy + pad + r * (box + gap)
                            rect.set(left, top, left + box, top + box)
                            canvas.drawRoundRect(rect, rad, rad, strokePaint)
                        }
                    }
                }

                IconKind.BATTERY -> {
                    rect.set(ox + s * 0.28f, oy + s * 0.20f, ox + s * 0.72f, oy + s * 0.88f)
                    canvas.drawRoundRect(rect, s * 0.10f, s * 0.10f, strokePaint)
                    canvas.drawLine(ox + s * 0.40f, oy + s * 0.12f, ox + s * 0.60f, oy + s * 0.12f, strokePaint)
                    val barLeft = ox + s * 0.38f
                    val barRight = ox + s * 0.62f
                    canvas.drawLine(barLeft, oy + s * 0.42f, barRight, oy + s * 0.42f, strokePaint)
                    canvas.drawLine(barLeft, oy + s * 0.58f, barRight, oy + s * 0.58f, strokePaint)
                    canvas.drawLine(barLeft, oy + s * 0.74f, barRight, oy + s * 0.74f, strokePaint)
                }

                IconKind.WIFI -> {
                    val cx = ox + s * 0.50f
                    val cy = oy + s * 0.76f
                    val r1 = s * 0.56f
                    val r2 = s * 0.38f
                    val r3 = s * 0.21f
                    rect.set(cx - r1, cy - r1, cx + r1, cy + r1)
                    canvas.drawArc(rect, -135f, 90f, false, strokePaint)
                    rect.set(cx - r2, cy - r2, cx + r2, cy + r2)
                    canvas.drawArc(rect, -135f, 90f, false, strokePaint)
                    rect.set(cx - r3, cy - r3, cx + r3, cy + r3)
                    canvas.drawArc(rect, -135f, 90f, false, strokePaint)
                    canvas.drawCircle(cx, cy + s * 0.03f, s * 0.06f, fillPaint)
                }

                IconKind.CHECK_BADGE -> {
                    fillPaint.color = Color.parseColor(STATUS_GRANTED)
                    rect.set(ox + s * 0.06f, oy + s * 0.06f, ox + s * 0.94f, oy + s * 0.94f)
                    canvas.drawRoundRect(rect, s * 0.24f, s * 0.24f, fillPaint)
                    strokePaint.color = Color.parseColor(TEXT_ON_ACCENT)
                    strokePaint.strokeWidth = sw * 1.15f
                    path.reset()
                    path.moveTo(ox + s * 0.28f, oy + s * 0.52f)
                    path.lineTo(ox + s * 0.44f, oy + s * 0.68f)
                    path.lineTo(ox + s * 0.74f, oy + s * 0.34f)
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.SHIELD -> {
                    path.reset()
                    path.moveTo(ox + s * 0.50f, oy + s * 0.12f)
                    path.lineTo(ox + s * 0.84f, oy + s * 0.25f)
                    path.lineTo(ox + s * 0.84f, oy + s * 0.52f)
                    path.quadTo(ox + s * 0.84f, oy + s * 0.78f, ox + s * 0.50f, oy + s * 0.90f)
                    path.quadTo(ox + s * 0.16f, oy + s * 0.78f, ox + s * 0.16f, oy + s * 0.52f)
                    path.lineTo(ox + s * 0.16f, oy + s * 0.25f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.REFRESH -> {
                    rect.set(ox + s * 0.18f, oy + s * 0.18f, ox + s * 0.82f, oy + s * 0.82f)
                    canvas.drawArc(rect, -60f, 285f, false, strokePaint)
                    path.reset()
                    path.moveTo(ox + s * 0.70f, oy + s * 0.14f)
                    path.lineTo(ox + s * 0.84f, oy + s * 0.26f)
                    path.lineTo(ox + s * 0.68f, oy + s * 0.34f)
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.NAV_HOME -> {
                    path.reset()
                    path.moveTo(ox + s * 0.16f, oy + s * 0.48f)
                    path.lineTo(ox + s * 0.50f, oy + s * 0.18f)
                    path.lineTo(ox + s * 0.84f, oy + s * 0.48f)
                    path.moveTo(ox + s * 0.26f, oy + s * 0.44f)
                    path.lineTo(ox + s * 0.26f, oy + s * 0.82f)
                    path.lineTo(ox + s * 0.74f, oy + s * 0.82f)
                    path.lineTo(ox + s * 0.74f, oy + s * 0.44f)
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.NAV_ROUTINES -> {
                    rect.set(ox + s * 0.16f, oy + s * 0.16f, ox + s * 0.84f, oy + s * 0.84f)
                    canvas.drawRoundRect(rect, s * 0.16f, s * 0.16f, strokePaint)
                    path.reset()
                    path.moveTo(ox + s * 0.32f, oy + s * 0.52f)
                    path.lineTo(ox + s * 0.45f, oy + s * 0.65f)
                    path.lineTo(ox + s * 0.69f, oy + s * 0.37f)
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.NAV_FOCUS -> {
                    val cx = ox + s * 0.50f
                    val cy = oy + s * 0.50f
                    canvas.drawCircle(cx, cy, s * 0.35f, strokePaint)
                    canvas.drawCircle(cx, cy, s * 0.17f, strokePaint)
                    canvas.drawCircle(cx, cy, s * 0.05f, fillPaint)
                }

                IconKind.NAV_REPORTS -> {
                    canvas.drawLine(ox + s * 0.26f, oy + s * 0.78f, ox + s * 0.26f, oy + s * 0.52f, strokePaint)
                    canvas.drawLine(ox + s * 0.50f, oy + s * 0.78f, ox + s * 0.50f, oy + s * 0.26f, strokePaint)
                    canvas.drawLine(ox + s * 0.74f, oy + s * 0.78f, ox + s * 0.74f, oy + s * 0.40f, strokePaint)
                    canvas.drawLine(ox + s * 0.14f, oy + s * 0.82f, ox + s * 0.86f, oy + s * 0.82f, strokePaint)
                }

                IconKind.NAV_REWARDS -> {
                    path.reset()
                    path.moveTo(ox + s * 0.50f, oy + s * 0.14f)
                    path.lineTo(ox + s * 0.61f, oy + s * 0.38f)
                    path.lineTo(ox + s * 0.86f, oy + s * 0.41f)
                    path.lineTo(ox + s * 0.67f, oy + s * 0.58f)
                    path.lineTo(ox + s * 0.72f, oy + s * 0.84f)
                    path.lineTo(ox + s * 0.50f, oy + s * 0.71f)
                    path.lineTo(ox + s * 0.28f, oy + s * 0.84f)
                    path.lineTo(ox + s * 0.33f, oy + s * 0.58f)
                    path.lineTo(ox + s * 0.14f, oy + s * 0.41f)
                    path.lineTo(ox + s * 0.39f, oy + s * 0.38f)
                    path.close()
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.NAV_SETTINGS -> {
                    val cx = ox + s * 0.50f
                    val cy = oy + s * 0.50f
                    canvas.drawCircle(cx, cy, s * 0.14f, strokePaint)
                    canvas.drawCircle(cx, cy, s * 0.31f, strokePaint)
                    for (deg in 0 until 360 step 60) {
                        val rad = Math.toRadians(deg.toDouble())
                        val x1 = cx + (s * 0.31f * kotlin.math.cos(rad)).toFloat()
                        val y1 = cy + (s * 0.31f * kotlin.math.sin(rad)).toFloat()
                        val x2 = cx + (s * 0.41f * kotlin.math.cos(rad)).toFloat()
                        val y2 = cy + (s * 0.41f * kotlin.math.sin(rad)).toFloat()
                        canvas.drawLine(x1, y1, x2, y2, strokePaint)
                    }
                }
            }
        }

        private fun drawBellPath(canvas: Canvas, ox: Float, oy: Float, s: Float) {
            path.reset()
            path.moveTo(ox + s * 0.24f, oy + s * 0.68f)
            path.lineTo(ox + s * 0.24f, oy + s * 0.46f)
            rect.set(ox + s * 0.24f, oy + s * 0.20f, ox + s * 0.76f, oy + s * 0.72f)
            path.arcTo(rect, 180f, 180f, false)
            path.lineTo(ox + s * 0.76f, oy + s * 0.68f)
            path.lineTo(ox + s * 0.84f, oy + s * 0.76f)
            path.lineTo(ox + s * 0.16f, oy + s * 0.76f)
            path.close()
            canvas.drawPath(path, strokePaint)
            canvas.drawLine(ox + s * 0.50f, oy + s * 0.13f, ox + s * 0.50f, oy + s * 0.20f, strokePaint)
            rect.set(ox + s * 0.41f, oy + s * 0.76f, ox + s * 0.59f, oy + s * 0.89f)
            canvas.drawArc(rect, 0f, 180f, false, strokePaint)
        }
    }

    // ── Circular Setup Progress Ring ─────────────────────────────────────

    class SetupCircularProgressView(context: Context) : View(context) {
        private var animatedPercent: Float = 0f
        private var targetPercent: Float = 0f
        private var ringAccentColor: Int = Color.parseColor(ACCENT_PRIMARY)
        private var ringSecondaryColor: Int = Color.parseColor(ACCENT_SECONDARY)

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.parseColor(PROGRESS_TRACK_HEX)
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(TEXT_PRIMARY)
            textAlign = Paint.Align.CENTER
            typeface = monoBold(context)
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(TEXT_SECONDARY)
            textAlign = Paint.Align.CENTER
            typeface = bodyBold(context)
        }
        private val arcRect = RectF()
        private var animator: ValueAnimator? = null

        fun setProgress(percent: Int, fromPercent: Int = percent, accentHex: String = ACCENT_PRIMARY) {
            val clampedTo = percent.coerceIn(0, 100).toFloat()
            val clampedFrom = fromPercent.coerceIn(0, 100).toFloat()
            targetPercent = clampedTo
            ringAccentColor = Color.parseColor(accentHex)
            ringSecondaryColor = if (accentHex == ACCENT_PRIMARY) Color.parseColor(ACCENT_SECONDARY) else ringAccentColor
            animator?.cancel()
            if (clampedFrom == clampedTo) {
                animatedPercent = clampedTo
                invalidate()
            } else {
                animator = ValueAnimator.ofFloat(clampedFrom, clampedTo).apply {
                    duration = 380L
                    interpolator = DecelerateInterpolator(1.6f)
                    addUpdateListener {
                        animatedPercent = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = minOf(width, height).toFloat()
            if (s <= 0f) return
            val stroke = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 7.5f, resources.displayMetrics)
            trackPaint.strokeWidth = stroke
            arcPaint.strokeWidth = stroke
            arcPaint.shader = LinearGradient(
                0f, 0f, s, s,
                ringAccentColor, ringSecondaryColor,
                Shader.TileMode.CLAMP
            )

            val pad = stroke * 0.7f
            val ox = (width - s) / 2f
            val oy = (height - s) / 2f
            arcRect.set(ox + pad, oy + pad, ox + s - pad, oy + s - pad)

            canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)
            val sweep = (animatedPercent / 100f) * 360f
            if (sweep > 0.5f) {
                canvas.drawArc(arcRect, -90f, sweep, false, arcPaint)
            }

            pctPaint.textSize = s * 0.25f
            subPaint.textSize = s * 0.115f
            val cx = width / 2f
            val cy = height / 2f
            canvas.drawText("${animatedPercent.toInt()}%", cx, cy + pctPaint.textSize * 0.15f, pctPaint)
            canvas.drawText("READY", cx, cy + pctPaint.textSize * 0.72f, subPaint)
        }
    }

    // ── Legacy-Compatible Header Class (kept so callers stay binary-compatible) ──

    class SetupDateTimeHeaderView(
        context: Context,
        onBellClicked: () -> Unit = {}
    ) : LinearLayout(context) {
        private var receiverRegistered = false
        private val timeReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                refreshNow()
            }
        }
        var onRefreshTick: (() -> Unit)? = null

        init {
            orientation = HORIZONTAL
            visibility = View.GONE
            layoutParams = LayoutParams(0, 0)
        }

        fun refreshNow() {
            onRefreshTick?.invoke()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (!receiverRegistered) {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_TIME_TICK)
                    addAction(Intent.ACTION_TIME_CHANGED)
                    addAction(Intent.ACTION_TIMEZONE_CHANGED)
                }
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        context.registerReceiver(timeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                    } else {
                        context.registerReceiver(timeReceiver, filter)
                    }
                    receiverRegistered = true
                }
            }
        }

        override fun onDetachedFromWindow() {
            if (receiverRegistered) {
                runCatching { context.unregisterReceiver(timeReceiver) }
                receiverRegistered = false
            }
            super.onDetachedFromWindow()
        }
    }

    // ── Full-Bleed Dark-Green Security Shell + Modern Bottom Navigation ──

    data class BotanicalShellHandle(
        val rootView: FrameLayout,
        val scrollView: ScrollView,
        val contentHost: LinearLayout,
        val bottomNavContainer: LinearLayout
    )

    fun createBotanicalShell(
        activity: Activity,
        reservedBottomNavPx: Int,
        onNavSelected: ((SetupNavDestination) -> Unit)? = null,
        isSecondaryMode: Boolean = DisciplinePermissionManager.isPermissionGatePassed(activity)
    ): BotanicalShellHandle {
        val root = FrameLayout(activity).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor(BG_TOP_WASH),
                    Color.parseColor(BG_DEEP_CHARCOAL),
                    Color.parseColor(BG_DEEP_CHARCOAL)
                )
            )
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val centerFrame = FrameLayout(activity).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val maxContentWidthPx = dp(activity, 580f)
        val screenWidthPx = activity.resources.displayMetrics.widthPixels
        val targetWidth = if (screenWidthPx > maxContentWidthPx) {
            maxContentWidthPx
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }

        val contentHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                targetWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL
            )
        }

        val navBarHeightPx = dp(activity, 64f)
        val bottomNavContainer = buildSetupBottomNavBar(activity, SetupNavDestination.ROUTINES) { dest ->
            onNavSelected?.invoke(dest)
        }

        val secondaryHeader: LinearLayout? = if (isSecondaryMode) {
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor(BG_DEEP_CHARCOAL))
                setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 16f), dp(activity, 10f))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                addView(TextView(activity).apply {
                    text = "← Back"
                    textSize = 14f
                    typeface = bodyBold(activity)
                    setTextColor(Color.parseColor(ACCENT_PRIMARY))
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(activity, 44f)
                    setPadding(dp(activity, 12f), dp(activity, 6f), dp(activity, 12f), dp(activity, 6f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 12f).toFloat()
                        setColor(Color.parseColor(SURFACE_SECONDARY_CARD))
                        setStroke(dp(activity, 1f), Color.parseColor(BORDER_DEFAULT))
                    }
                    setOnClickListener {
                        if (onNavSelected != null) {
                            onNavSelected(SetupNavDestination.SETTINGS)
                        } else {
                            activity.onBackPressed()
                        }
                    }
                })
                addView(TextView(activity).apply {
                    text = "Permissions & Setup"
                    textSize = 17f
                    typeface = displayBold(activity)
                    setTextColor(Color.parseColor(TEXT_PRIMARY))
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(activity, 12f), 0, 0, 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
            }
        } else {
            null
        }

        val showBottomNav = !isSecondaryMode && onNavSelected != null
        val sidePad = dp(activity, 16f)
        val baseTopPad = dp(activity, 14f)
        val baseBottomPad = (if (showBottomNav) navBarHeightPx else if (isSecondaryMode) 0 else reservedBottomNavPx) + dp(activity, 24f)
        scroll.setPadding(sidePad, baseTopPad, sidePad, baseBottomPad)

        root.setOnApplyWindowInsetsListener { _, insets ->
            val topInset: Int
            val bottomInset: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sysBars = insets.getInsets(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
                )
                val navBars = insets.getInsets(WindowInsets.Type.navigationBars())
                topInset = sysBars.top
                bottomInset = navBars.bottom
            } else {
                @Suppress("DEPRECATION")
                topInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottomInset = insets.systemWindowInsetBottom
            }
            if (secondaryHeader != null) {
                secondaryHeader.setPadding(
                    dp(activity, 12f),
                    topInset + dp(activity, 10f),
                    dp(activity, 16f),
                    dp(activity, 10f)
                )
                scroll.setPadding(
                    sidePad,
                    dp(activity, 10f),
                    sidePad,
                    bottomInset + dp(activity, 24f)
                )
            } else if (bottomNavContainer.visibility == View.VISIBLE) {
                bottomNavContainer.setPadding(0, 0, 0, bottomInset)
                scroll.setPadding(
                    sidePad,
                    topInset + dp(activity, 12f),
                    sidePad,
                    navBarHeightPx + bottomInset + dp(activity, 24f)
                )
            } else {
                scroll.setPadding(
                    sidePad,
                    topInset + dp(activity, 12f),
                    sidePad,
                    reservedBottomNavPx + bottomInset + dp(activity, 24f)
                )
            }
            insets
        }

        centerFrame.addView(contentHost)
        scroll.addView(centerFrame)
        if (secondaryHeader != null) {
            bottomNavContainer.visibility = View.GONE
            val pageColumn = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            pageColumn.addView(secondaryHeader)
            pageColumn.addView(
                scroll,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            root.addView(pageColumn)
        } else {
            root.addView(scroll)
            if (onNavSelected != null) {
                root.addView(bottomNavContainer)
            } else {
                bottomNavContainer.visibility = View.GONE
            }
        }
        root.requestApplyInsets()

        return BotanicalShellHandle(root, scroll, contentHost, bottomNavContainer)
    }

    private fun buildSetupBottomNavBar(
        context: Context,
        activeDest: SetupNavDestination,
        onSelect: (SetupNavDestination) -> Unit
    ): LinearLayout {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F5050E0A"))
            elevation = dp(context, 10f).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        // Thin illuminated top border
        bar.addView(View(context).apply {
            setBackgroundColor(Color.parseColor(BORDER_DEFAULT))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 1f)
            )
        })

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 6f), dp(context, 6f), dp(context, 6f), dp(context, 6f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 62f)
            )
        }

        for (dest in SetupNavDestination.values()) {
            val isActive = dest == activeDest
            val itemView = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = dest.label
                minimumHeight = dp(context, 48f)
                setPadding(dp(context, 2f), dp(context, 4f), dp(context, 2f), dp(context, 4f))
                if (isActive) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(context, 12f).toFloat()
                        setColor(Color.parseColor(GREEN_SOFT_HEX))
                        setStroke(dp(context, 1f), Color.parseColor(BORDER_SUCCESS))
                    }
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    leftMargin = dp(context, 2f)
                    rightMargin = dp(context, 2f)
                }
                setOnClickListener { onSelect(dest) }
            }

            val tintHex = if (isActive) ACCENT_PRIMARY else NAV_BLUR_INACTIVE_SAGE
            itemView.addView(
                SetupVectorIconView(context, dest.iconKind, Color.parseColor(tintHex), if (isActive) 1.95f else 1.6f).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(context, 19f), dp(context, 19f)).apply {
                        bottomMargin = dp(context, 3f)
                    }
                }
            )
            itemView.addView(TextView(context).apply {
                text = dest.label
                textSize = 13f
                typeface = if (isActive) bodyBold(context) else bodyNormal(context)
                setTextColor(Color.parseColor(tintHex))
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            })
            row.addView(itemView)
        }

        bar.addView(row)
        return bar
    }

    // ── Step 2: StrictRoutines Setup Dashboard ───────────────────────────

    fun populateStrictRoutinesSetupStep(
        activity: Activity,
        container: LinearLayout,
        db: StrictRecordsLocalDb,
        scrollView: ScrollView? = null,
        onRefreshStep: () -> Unit,
        onContinueToDeviceSetup: () -> Unit,
        onProfileClicked: (() -> Unit)? = null
    ): SetupDateTimeHeaderView {
        container.removeAllViews()

        val snapshot = StrictRoutinesSetupEvaluator.collectLiveSnapshot(activity, db)
        val evaluation = StrictRoutinesSetupEvaluator.evaluate(snapshot)
        val progress = evaluation.progress

        // Lifecycle-compatible hook container (zero visual footprint)
        val headerHook = SetupDateTimeHeaderView(activity)
        container.addView(headerHook)

        // 1. HEADER: StrictRecords Logo + Branding + Notification & Profile Icons
        container.addView(
            buildDashboardHeader(
                activity = activity,
                notificationsReady = snapshot.notificationPermissionGranted && snapshot.notificationsEnabledInOs,
                onBellClick = {
                    val notifCard = evaluation.cards.firstOrNull { it.capability == PermissionCapability.NOTIFICATIONS }
                    if (notifCard != null && notifCard.tone != StrictRoutinesSetupEvaluator.SetupStatusTone.GREEN) {
                        executeCapabilityAction(activity, notifCard.primaryActionType, db, onRefreshStep)
                    } else {
                        Toast.makeText(activity, "Notifications & alarms are active.", Toast.LENGTH_SHORT).show()
                    }
                },
                onProfileClick = {
                    if (onProfileClicked != null) {
                        onProfileClicked()
                    } else {
                        Toast.makeText(
                            activity,
                            "Required: ${progress.requiredGranted}/${progress.requiredTotal} ready · Optional: ${progress.optionalConfiguredCount}/${progress.optionalTotal} active",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        )

        // 2. MAIN TITLE & SUBTITLE
        container.addView(buildSetupTitleBlock(activity))

        // 3. PROMINENT SETUP PROGRESS CARD
        val prevPct = if (lastRenderedProgressPct in 0..100) lastRenderedProgressPct else progress.progressPercent
        container.addView(buildProgressCard(activity, progress, prevPct))
        lastRenderedProgressPct = progress.progressPercent

        // 4. PERMISSION CARDS (Required group + Optional group)
        val cardViewsByCapability = mutableMapOf<PermissionCapability, View>()

        val requiredCards = evaluation.cards.filter { it.isRequired }
        val optionalCards = evaluation.cards.filter { !it.isRequired }

        container.addView(buildSectionLabel(activity, "REQUIRED CAPABILITIES", "${progress.requiredGranted}/${progress.requiredTotal} READY"))
        for (cardState in requiredCards) {
            val view = buildCapabilityCard(activity, cardState, db, onRefreshStep)
            cardViewsByCapability[cardState.capability] = view
            container.addView(view)
        }

        container.addView(buildSectionLabel(activity, "OPTIONAL & SYSTEM CAPABILITIES", "${progress.optionalConfiguredCount}/${progress.optionalTotal} ACTIVE"))
        for (cardState in optionalCards) {
            val view = buildCapabilityCard(activity, cardState, db, onRefreshStep)
            cardViewsByCapability[cardState.capability] = view
            container.addView(view)
        }

        // 5. SETUP ACTION CONTROLS (Inline missing banner + Recheck + Continue Setup)
        val missingBanner = TextView(activity).apply {
            textSize = 12f
            typeface = bodyNormal(activity)
            setTextColor(Color.parseColor(STATUS_WARN))
            setPadding(dp(activity, 13f), dp(activity, 10f), dp(activity, 13f), dp(activity, 10f))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 12f).toFloat()
                setColor(Color.parseColor(AMBER_SOFT_HEX))
                setStroke(dp(activity, 1f), Color.parseColor(BORDER_WARN))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(activity, 4f)
                bottomMargin = dp(activity, 10f)
            }
            if (progress.canContinueSetup) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                text = "Required before continuing: ${progress.missingMandatoryCapabilities.joinToString(", ")}"
            }
        }
        container.addView(missingBanner)

        val controlsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(activity, 4f)
                bottomMargin = dp(activity, 8f)
            }
        }

        // Secondary Button: Recheck (never triggers permission dialogs)
        val recheckBtn = buildSecondaryActionButton(activity, "Recheck") {
            TargetAppMonitoringPolicy.invalidateInstalledPackages()
            val refreshed = StrictRoutinesSetupEvaluator.evaluate(
                StrictRoutinesSetupEvaluator.collectLiveSnapshot(activity, db)
            )
            onRefreshStep()
            Toast.makeText(
                activity,
                "Rechecked: ${refreshed.progress.requiredGranted}/${refreshed.progress.requiredTotal} required ready",
                Toast.LENGTH_SHORT
            ).show()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.38f).apply {
                rightMargin = dp(activity, 10f)
            }
        }
        controlsRow.addView(recheckBtn)

        // Primary Button: Continue Setup
        val continueBtn = buildContinueSetupButton(
            context = activity,
            ready = progress.canContinueSetup,
            label = "Continue Setup"
        ) {
            // Re-evaluate live states on tap before deciding progression
            TargetAppMonitoringPolicy.invalidateInstalledPackages()
            val liveEval = StrictRoutinesSetupEvaluator.evaluate(
                StrictRoutinesSetupEvaluator.collectLiveSnapshot(activity, db)
            )
            if (liveEval.progress.canContinueSetup && DisciplinePermissionManager.areRequiredCapabilitiesVerified(activity)) {
                onContinueToDeviceSetup()
            } else {
                val missing = liveEval.progress.missingMandatoryCapabilities
                val msg = if (missing.isNotEmpty()) {
                    "Complete mandatory requirements first: ${missing.joinToString(", ")}"
                } else {
                    "Complete required capabilities above to continue."
                }
                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                onRefreshStep()
                val firstMissingCap = liveEval.cards.firstOrNull { it.isRequired && !it.isMandatoryPrerequisiteMet }?.capability
                val targetView = firstMissingCap?.let { cardViewsByCapability[it] }
                if (targetView != null && scrollView != null) {
                    scrollView.post {
                        scrollView.smoothScrollTo(0, (targetView.top - dp(activity, 12f)).coerceAtLeast(0))
                    }
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.62f)
        }
        controlsRow.addView(continueBtn)
        container.addView(controlsRow)

        return headerHook
    }

    // ── Header Component (Section 3) ─────────────────────────────────────

    private fun buildDashboardHeader(
        activity: Activity,
        notificationsReady: Boolean,
        onBellClick: () -> Unit,
        onProfileClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 16f)
            }
        }

        // StrictRecords logo tile
        val logoFrame = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 12f).toFloat()
                setColor(Color.parseColor(SURFACE_SECONDARY_CARD))
                setStroke(dp(activity, 1f), Color.parseColor(BORDER_SUCCESS))
            }
            layoutParams = LinearLayout.LayoutParams(dp(activity, 40f), dp(activity, 40f)).apply {
                rightMargin = dp(activity, 11f)
            }
        }
        logoFrame.addView(ImageView(activity).apply {
            setImageResource(R.drawable.app_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "StrictRecords logo"
            layoutParams = FrameLayout.LayoutParams(dp(activity, 26f), dp(activity, 26f), Gravity.CENTER)
        })
        row.addView(logoFrame)

        // Brand title + tagline
        val brandCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(activity, 8f)
            }
        }
        brandCol.addView(TextView(activity).apply {
            text = "StrictRecords"
            textSize = 20f
            typeface = displayBold(activity)
            setTextColor(Color.parseColor(TEXT_PRIMARY))
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        brandCol.addView(TextView(activity).apply {
            text = "Discipline · Focus · Verification"
            textSize = 13f
            typeface = bodyNormal(activity)
            setTextColor(Color.parseColor(TEXT_SECONDARY))
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(activity, 2f), 0, 0)
        })
        row.addView(brandCol)

        // Notification icon button (48dp touch target)
        row.addView(
            buildHeaderCircleButton(
                context = activity,
                iconKind = if (notificationsReady) IconKind.NOTIFICATIONS else IconKind.BELL_BADGE,
                iconColorHex = if (notificationsReady) TEXT_PRIMARY else STATUS_WARN,
                contentDesc = "Notification capability status",
                onClick = onBellClick
            ).apply {
                (layoutParams as LinearLayout.LayoutParams).rightMargin = dp(activity, 6f)
            }
        )

        // Profile icon button (48dp touch target)
        row.addView(
            buildHeaderCircleButton(
                context = activity,
                iconKind = IconKind.PROFILE,
                iconColorHex = TEXT_PRIMARY,
                contentDesc = "Profile and setup settings",
                onClick = onProfileClick
            )
        )

        return row
    }

    private fun buildHeaderCircleButton(
        context: Context,
        iconKind: IconKind,
        iconColorHex: String,
        contentDesc: String,
        onClick: () -> Unit
    ): FrameLayout {
        val container = FrameLayout(context).apply {
            contentDescription = contentDesc
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(context, 48f), dp(context, 48f))
            setOnClickListener { onClick() }
        }
        val circle = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(SURFACE_SECONDARY_CARD))
                setStroke(dp(context, 1f), Color.parseColor(BORDER_DEFAULT))
            }
            layoutParams = FrameLayout.LayoutParams(dp(context, 40f), dp(context, 40f), Gravity.CENTER)
        }
        circle.addView(
            SetupVectorIconView(context, iconKind, Color.parseColor(iconColorHex), 1.65f).apply {
                layoutParams = FrameLayout.LayoutParams(dp(context, 18f), dp(context, 18f), Gravity.CENTER)
            }
        )
        container.addView(circle)
        return container
    }

    private fun buildSetupTitleBlock(activity: Activity): LinearLayout {
        val block = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 14f)
            }
        }

        val headingRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headingRow.addView(View(activity).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 99f).toFloat()
                setColor(Color.parseColor(ACCENT_PRIMARY))
            }
            layoutParams = LinearLayout.LayoutParams(dp(activity, 3.5f), dp(activity, 20f)).apply {
                rightMargin = dp(activity, 10f)
            }
        })
        headingRow.addView(TextView(activity).apply {
            text = "STRICTROUTINES SETUP"
            textSize = 20f
            typeface = displayBold(activity)
            setTextColor(Color.parseColor(TEXT_PRIMARY))
            letterSpacing = 0.03f
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        block.addView(headingRow)

        block.addView(TextView(activity).apply {
            text = "Configure required capabilities for monitoring and verification."
            textSize = 13f
            typeface = bodyNormal(activity)
            setTextColor(Color.parseColor(TEXT_SECONDARY))
            setLineSpacing(dp(activity, 2f).toFloat(), 1f)
            setPadding(0, dp(activity, 6f), 0, 0)
        })
        return block
    }

    // ── Setup Progress Card (Section 4) ──────────────────────────────────

    private fun buildProgressCard(
        context: Context,
        progress: StrictRoutinesSetupEvaluator.SetupProgressSummary,
        previousPercent: Int
    ): LinearLayout {
        val borderHex = when {
            progress.requiredActionCount == 0 -> BORDER_SUCCESS
            progress.canContinueSetup -> BORDER_WARN
            else -> BORDER_DEFAULT
        }
        val ringAccent = when {
            progress.requiredActionCount == 0 -> STATUS_GRANTED
            progress.requiredGranted > 0 -> ACCENT_PRIMARY
            else -> STATUS_WARN
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 16f), dp(context, 16f), dp(context, 16f), dp(context, 16f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor(SURFACE_MAIN_CARD_TOP),
                    Color.parseColor(SURFACE_MAIN_CARD)
                )
            ).apply {
                cornerRadius = dp(context, 18f).toFloat()
                setStroke(dp(context, 1f), Color.parseColor(borderHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 16f)
            }
        }

        val ring = SetupCircularProgressView(context).apply {
            contentDescription = "Setup readiness ${progress.progressPercent} percent"
            layoutParams = LinearLayout.LayoutParams(dp(context, 84f), dp(context, 84f)).apply {
                rightMargin = dp(context, 16f)
            }
            setProgress(progress.progressPercent, previousPercent, ringAccent)
        }
        card.addView(ring)

        val statsCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statsCol.addView(TextView(context).apply {
            text = "SETUP PROGRESS"
            textSize = 13f
            typeface = bodyBold(context)
            setTextColor(Color.parseColor(ACCENT_PRIMARY))
            letterSpacing = 0.06f
            includeFontPadding = false
            setPadding(0, 0, 0, dp(context, 8f))
        })

        statsCol.addView(
            buildProgressStatRow(
                context = context,
                dotHex = STATUS_GRANTED,
                label = "Required Granted",
                value = "${progress.requiredGranted} / ${progress.requiredTotal}",
                valueHex = STATUS_GRANTED
            )
        )
        statsCol.addView(
            buildProgressStatRow(
                context = context,
                dotHex = if (progress.requiredActionCount > 0) STATUS_WARN else STATUS_GRANTED,
                label = "Requiring Action",
                value = "${progress.requiredActionCount}",
                valueHex = if (progress.requiredActionCount > 0) STATUS_WARN else STATUS_GRANTED
            )
        )
        statsCol.addView(
            buildProgressStatRow(
                context = context,
                dotHex = STATUS_OPTIONAL,
                label = "Optional Capabilities",
                value = "${progress.optionalConfiguredCount} / ${progress.optionalTotal}",
                valueHex = TEXT_SECONDARY
            )
        )

        card.addView(statsCol)
        return card
    }

    private fun buildProgressStatRow(
        context: Context,
        dotHex: String,
        label: String,
        value: String,
        valueHex: String
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 3f), 0, dp(context, 3f))
        }
        row.addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(dotHex))
            }
            layoutParams = LinearLayout.LayoutParams(dp(context, 7f), dp(context, 7f)).apply {
                rightMargin = dp(context, 8f)
            }
        })
        row.addView(TextView(context).apply {
            text = label
            textSize = 13.5f
            typeface = bodyNormal(context)
            setTextColor(Color.parseColor(TEXT_SECONDARY))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(context).apply {
            text = value
            textSize = 14f
            typeface = monoBold(context)
            setTextColor(Color.parseColor(valueHex))
            includeFontPadding = false
        })
        return row
    }

    private fun buildSectionLabel(context: Context, title: String, rightSummary: String): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(context, 6f)
                bottomMargin = dp(context, 8f)
            }
        }
        row.addView(TextView(context).apply {
            text = title
            textSize = 13f
            typeface = bodyBold(context)
            setTextColor(Color.parseColor(TEXT_MUTED))
            letterSpacing = 0.06f
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(context).apply {
            text = rightSummary
            textSize = 13f
            typeface = monoBold(context)
            setTextColor(Color.parseColor(TEXT_SECONDARY))
            includeFontPadding = false
        })
        return row
    }

    // ── Individual Capability Card (Sections 5 & 6) ──────────────────────

    private fun buildCapabilityCard(
        activity: Activity,
        state: StrictRoutinesSetupEvaluator.SetupCardState,
        db: StrictRecordsLocalDb,
        onRefreshStep: () -> Unit
    ): LinearLayout {
        val (accentHex, softBgHex, borderHex) = colorsForTone(state.tone)

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 14f), dp(activity, 13f), dp(activity, 14f), dp(activity, 13f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor(SURFACE_MAIN_CARD_TOP),
                    Color.parseColor(SURFACE_MAIN_CARD)
                )
            ).apply {
                cornerRadius = dp(activity, 16f).toFloat()
                setStroke(dp(activity, 1f), Color.parseColor(borderHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 11f)
            }
        }

        // Top Row: Icon + Capability Name + Required/Optional tag + Status badge
        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val iconTile = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 11f).toFloat()
                setColor(Color.parseColor(SURFACE_SECONDARY_CARD))
                setStroke(dp(activity, 1f), Color.parseColor(borderHex))
            }
            layoutParams = LinearLayout.LayoutParams(dp(activity, 38f), dp(activity, 38f)).apply {
                rightMargin = dp(activity, 11f)
            }
        }
        iconTile.addView(
            SetupVectorIconView(
                activity,
                iconForCapability(state.capability),
                Color.parseColor(accentHex),
                1.7f
            ).apply {
                contentDescription = state.title
                layoutParams = FrameLayout.LayoutParams(dp(activity, 19f), dp(activity, 19f), Gravity.CENTER)
            }
        )
        topRow.addView(iconTile)

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(activity, 8f)
            }
        }
        titleCol.addView(TextView(activity).apply {
            text = state.title
            textSize = 17f
            typeface = bodyBold(activity)
            setTextColor(Color.parseColor(TEXT_PRIMARY))
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        titleCol.addView(TextView(activity).apply {
            text = if (state.isRequired) "REQUIRED" else "OPTIONAL"
            textSize = 13f
            typeface = bodyBold(activity)
            setTextColor(Color.parseColor(if (state.isRequired) ACCENT_PRIMARY else TEXT_MUTED))
            letterSpacing = 0.04f
            includeFontPadding = false
            setPadding(0, dp(activity, 3f), 0, 0)
        })
        topRow.addView(titleCol)

        topRow.addView(buildStatusPill(activity, state.statusBadge, accentHex, softBgHex, borderHex))
        card.addView(topRow)

        // Short explanation
        card.addView(TextView(activity).apply {
            text = state.explanation
            textSize = 14f
            typeface = bodyNormal(activity)
            setTextColor(Color.parseColor(TEXT_SECONDARY))
            setLineSpacing(dp(activity, 2f).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(activity, 9f)
            }
        })

        // Secondary telemetry inset card showing live Android states
        if (state.telemetry.isNotEmpty()) {
            val inset = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 12f), dp(activity, 10f), dp(activity, 12f), dp(activity, 10f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 12f).toFloat()
                    setColor(Color.parseColor(SURFACE_SECONDARY_CARD))
                    setStroke(dp(activity, 0.75f), Color.parseColor(BORDER_DEFAULT))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(activity, 9f)
                }
            }

            // Layout telemetry cleanly in compact 2-column rows
            val chunks = state.telemetry.chunked(2)
            chunks.forEachIndexed { idx, rowItems ->
                val gridRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx > 0) topMargin = dp(activity, 6f)
                    }
                }
                rowItems.forEachIndexed { colIdx, item ->
                    val (itemColor, _, _) = colorsForTone(item.tone)
                    val cell = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (colIdx == 0 && rowItems.size > 1) rightMargin = dp(activity, 8f)
                        }
                    }
                    cell.addView(TextView(activity).apply {
                        text = item.label.uppercase(Locale.US)
                        textSize = 13f
                        typeface = bodyBold(activity)
                        setTextColor(Color.parseColor(TEXT_MUTED))
                        letterSpacing = 0.04f
                        includeFontPadding = false
                    })
                    cell.addView(TextView(activity).apply {
                        text = item.value
                        textSize = 14f
                        typeface = bodyBold(activity)
                        setTextColor(Color.parseColor(itemColor))
                        includeFontPadding = false
                        setPadding(0, dp(activity, 2f), 0, 0)
                    })
                    gridRow.addView(cell)
                }
                if (rowItems.size == 1) {
                    gridRow.addView(View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    })
                }
                inset.addView(gridRow)
            }
            card.addView(inset)
        }

        // Optional diagnostic message
        if (!state.diagnosticMessage.isNullOrBlank()) {
            val diagColor = when (state.tone) {
                StrictRoutinesSetupEvaluator.SetupStatusTone.RED -> STATUS_ERROR
                StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER -> STATUS_WARN
                StrictRoutinesSetupEvaluator.SetupStatusTone.GREEN -> TEXT_SECONDARY
                StrictRoutinesSetupEvaluator.SetupStatusTone.GREY -> TEXT_MUTED
            }
            val diagRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(activity, 8f)
                }
            }
            diagRow.addView(View(activity).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 99f).toFloat()
                    setColor(Color.parseColor(accentHex))
                }
                layoutParams = LinearLayout.LayoutParams(dp(activity, 2.5f), dp(activity, 24f)).apply {
                    rightMargin = dp(activity, 8f)
                }
            })
            diagRow.addView(TextView(activity).apply {
                text = state.diagnosticMessage
                textSize = 13.5f
                typeface = bodyNormal(activity)
                setTextColor(Color.parseColor(diagColor))
                setLineSpacing(dp(activity, 2f).toFloat(), 1f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            card.addView(diagRow)
        }

        // Action row
        val actionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(activity, 10f)
            }
        }

        if (!state.secondaryActionLabel.isNullOrBlank() && state.secondaryActionType != null) {
            actionRow.addView(
                buildCompactActionPill(
                    context = activity,
                    label = state.secondaryActionLabel,
                    emphasized = false
                ) {
                    executeCapabilityAction(activity, state.secondaryActionType, db, onRefreshStep)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = dp(activity, 8f) }
                }
            )
        }

        val emphasizePrimary = state.tone == StrictRoutinesSetupEvaluator.SetupStatusTone.RED ||
            (state.isRequired && state.tone == StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER)
        actionRow.addView(
            buildCompactActionPill(
                context = activity,
                label = state.primaryActionLabel,
                emphasized = emphasizePrimary
            ) {
                executeCapabilityAction(activity, state.primaryActionType, db, onRefreshStep)
            }
        )
        card.addView(actionRow)

        return card
    }

    private fun buildStatusPill(
        context: Context,
        label: String,
        accentHex: String,
        bgHex: String,
        borderHex: String
    ): LinearLayout {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 8f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 99f).toFloat()
                setColor(Color.parseColor(bgHex))
                setStroke(dp(context, 0.9f), Color.parseColor(borderHex))
            }
        }
        pill.addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(accentHex))
            }
            layoutParams = LinearLayout.LayoutParams(dp(context, 6f), dp(context, 6f)).apply {
                rightMargin = dp(context, 5f)
            }
        })
        pill.addView(TextView(context).apply {
            text = label
            textSize = 13f
            typeface = bodyBold(context)
            setTextColor(Color.parseColor(accentHex))
            letterSpacing = 0.03f
            includeFontPadding = false
            maxLines = 1
        })
        return pill
    }

    private fun executeCapabilityAction(
        activity: Activity,
        actionType: StrictRoutinesSetupEvaluator.CapabilityActionType,
        db: StrictRecordsLocalDb,
        onRefreshStep: () -> Unit
    ) {
        when (actionType) {
            StrictRoutinesSetupEvaluator.CapabilityActionType.GRANT_CAMERA -> {
                DisciplinePermissionManager.requestCapabilityFromSystem(
                    activity = activity,
                    capability = PermissionCapability.CAMERA,
                    onGranted = { onRefreshStep() }
                )
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.OPEN_APP_SETTINGS -> {
                DisciplinePermissionManager.openAppSettings(activity) { onRefreshStep() }
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.RETEST_CAMERA -> {
                CameraFaceAnalysisEngine.showCameraAndFaceCheckDialog(
                    activity = activity,
                    onAuditComplete = { summary ->
                        StrictRoutinesSetupEvaluator.recordLiveCameraCheckResult(
                            context = activity,
                            passed = summary.passed,
                            summary = summary.summaryMessage
                        )
                        onRefreshStep()
                    }
                )
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.GRANT_BLUETOOTH_PERMISSION -> {
                DisciplinePermissionManager.requestCapabilityFromSystem(
                    activity = activity,
                    capability = PermissionCapability.BLUETOOTH,
                    onGranted = { onRefreshStep() }
                )
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.ENABLE_BLUETOOTH -> {
                DisciplinePermissionManager.requestEnableBluetooth(activity) { onRefreshStep() }
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.CONNECT_BLUETOOTH_EARBUDS -> {
                DisciplinePermissionManager.showEarbudsSelectionDialog(activity) { onRefreshStep() }
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.CHOOSE_MONITORED_APPS -> {
                DisciplinePermissionManager.showTargetAppMonitoringSettings(
                    activity = activity,
                    onChanged = { onRefreshStep() }
                )
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.GRANT_NOTIFICATIONS -> {
                DisciplinePermissionManager.requestCapabilityFromSystem(
                    activity = activity,
                    capability = PermissionCapability.NOTIFICATIONS,
                    onGranted = { onRefreshStep() }
                )
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.OPEN_NOTIFICATION_SETTINGS -> {
                DisciplinePermissionManager.openAppNotificationSettings(activity) { onRefreshStep() }
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.GRANT_EXACT_ALARM -> {
                DisciplinePermissionManager.requestCapabilityFromSystem(
                    activity = activity,
                    capability = PermissionCapability.EXACT_ALARM,
                    onGranted = { onRefreshStep() }
                )
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.CONFIGURE_BATTERY -> {
                DisciplinePermissionManager.requestCapabilityFromSystem(
                    activity = activity,
                    capability = PermissionCapability.BATTERY_OPTIMIZATION,
                    onGranted = { onRefreshStep() }
                )
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.CONFIGURE_WIFI_SYNC -> {
                DisciplinePermissionManager.requestCapabilityFromSystem(
                    activity = activity,
                    capability = PermissionCapability.LOCAL_NETWORK_SYNC,
                    onGranted = { onRefreshStep() }
                )
            }

            StrictRoutinesSetupEvaluator.CapabilityActionType.RECHECK_SYNC -> {
                val mainAct = activity as? MainActivity
                if (mainAct != null && db.isDeviceRegistered()) {
                    mainAct.triggerSyncFromSetup { onRefreshStep() }
                } else {
                    onRefreshStep()
                    Toast.makeText(activity, "Network and sync status rechecked.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun colorsForTone(tone: StrictRoutinesSetupEvaluator.SetupStatusTone): Triple<String, String, String> =
        when (tone) {
            StrictRoutinesSetupEvaluator.SetupStatusTone.GREEN -> Triple(STATUS_GRANTED, GREEN_SOFT_HEX, BORDER_SUCCESS)
            StrictRoutinesSetupEvaluator.SetupStatusTone.AMBER -> Triple(STATUS_WARN, AMBER_SOFT_HEX, BORDER_WARN)
            StrictRoutinesSetupEvaluator.SetupStatusTone.RED -> Triple(STATUS_ERROR, RED_SOFT_HEX, BORDER_ERROR)
            StrictRoutinesSetupEvaluator.SetupStatusTone.GREY -> Triple(STATUS_OPTIONAL, GREY_SOFT_HEX, BORDER_DEFAULT)
        }

    private fun iconForCapability(cap: PermissionCapability): IconKind = when (cap) {
        PermissionCapability.CAMERA -> IconKind.CAMERA
        PermissionCapability.BLUETOOTH -> IconKind.BLUETOOTH
        PermissionCapability.USAGE_STATS -> IconKind.APP_GRID
        PermissionCapability.NOTIFICATIONS -> IconKind.NOTIFICATIONS
        PermissionCapability.BATTERY_OPTIMIZATION -> IconKind.BATTERY
        PermissionCapability.LOCAL_NETWORK_SYNC -> IconKind.WIFI
        else -> IconKind.SHIELD
    }

    // ── Reusable Buttons & Cards ─────────────────────────────────────────

    fun buildCompactActionPill(
        context: Context,
        label: String,
        emphasized: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val normalBg = GradientDrawable().apply {
            cornerRadius = dp(context, 10f).toFloat()
            if (emphasized) {
                setColor(Color.parseColor(GREEN_SOFT_HEX))
                setStroke(dp(context, 1f), Color.parseColor(ACCENT_PRIMARY))
            } else {
                setColor(Color.parseColor(SURFACE_SECONDARY_CARD))
                setStroke(dp(context, 1f), Color.parseColor(BORDER_DEFAULT))
            }
        }
        val pressedBg = GradientDrawable().apply {
            cornerRadius = dp(context, 10f).toFloat()
            setColor(Color.parseColor("#183827"))
            setStroke(dp(context, 1f), Color.parseColor(ACCENT_PRIMARY))
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedBg)
            addState(intArrayOf(), normalBg)
        }

        return TextView(context).apply {
            text = label
            textSize = 14f
            typeface = bodyBold(context)
            setTextColor(Color.parseColor(if (emphasized) ACCENT_PRIMARY else TEXT_PRIMARY))
            gravity = Gravity.CENTER
            includeFontPadding = false
            minimumHeight = dp(context, 48f)
            minWidth = dp(context, 96f)
            setPadding(dp(context, 16f), dp(context, 10f), dp(context, 16f), dp(context, 10f))
            background = states
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun buildSecondaryActionButton(
        context: Context,
        label: String,
        onClick: () -> Unit
    ): TextView {
        val normalBg = GradientDrawable().apply {
            cornerRadius = dp(context, 14f).toFloat()
            setColor(Color.parseColor(SURFACE_SECONDARY_CARD))
            setStroke(dp(context, 1f), Color.parseColor(BORDER_DEFAULT))
        }
        val pressedBg = GradientDrawable().apply {
            cornerRadius = dp(context, 14f).toFloat()
            setColor(Color.parseColor("#142B22"))
            setStroke(dp(context, 1f), Color.parseColor(ACCENT_PRIMARY))
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedBg)
            addState(intArrayOf(), normalBg)
        }
        return TextView(context).apply {
            text = label
            textSize = 13.5f
            typeface = bodyBold(context)
            setTextColor(Color.parseColor(TEXT_PRIMARY))
            gravity = Gravity.CENTER
            includeFontPadding = false
            minimumHeight = dp(context, 50f)
            setPadding(dp(context, 14f), dp(context, 13f), dp(context, 14f), dp(context, 13f))
            background = states
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun buildContinueSetupButton(
        context: Context,
        ready: Boolean,
        label: String,
        onClick: () -> Unit
    ): TextView {
        val readyBg = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(
                Color.parseColor(ACCENT_PRIMARY),
                Color.parseColor(ACCENT_SECONDARY)
            )
        ).apply {
            cornerRadius = dp(context, 14f).toFloat()
        }
        val pressedBg = GradientDrawable().apply {
            cornerRadius = dp(context, 14f).toFloat()
            setColor(Color.parseColor(ACCENT_SECONDARY))
        }
        val blockedBg = GradientDrawable().apply {
            cornerRadius = dp(context, 14f).toFloat()
            setColor(Color.parseColor("#10231B"))
            setStroke(dp(context, 1f), Color.parseColor(BORDER_DEFAULT))
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), if (ready) pressedBg else blockedBg)
            addState(intArrayOf(), if (ready) readyBg else blockedBg)
        }
        return TextView(context).apply {
            text = label
            textSize = 14f
            typeface = bodyBold(context)
            setTextColor(Color.parseColor(if (ready) TEXT_ON_ACCENT else TEXT_SECONDARY))
            gravity = Gravity.CENTER
            includeFontPadding = false
            minimumHeight = dp(context, 50f)
            setPadding(dp(context, 18f), dp(context, 13f), dp(context, 18f), dp(context, 13f))
            background = states
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun buildPrimaryContinueButton(
        context: Context,
        enabled: Boolean,
        label: String,
        onClick: () -> Unit
    ): TextView {
        val enabledBg = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(
                Color.parseColor(ACCENT_PRIMARY),
                Color.parseColor(ACCENT_SECONDARY)
            )
        ).apply {
            cornerRadius = dp(context, 14f).toFloat()
        }
        val pressedBg = GradientDrawable().apply {
            cornerRadius = dp(context, 14f).toFloat()
            setColor(Color.parseColor(ACCENT_SECONDARY))
        }
        val disabledBg = GradientDrawable().apply {
            cornerRadius = dp(context, 14f).toFloat()
            setColor(Color.parseColor("#10231B"))
            setStroke(dp(context, 1f), Color.parseColor(BORDER_DEFAULT))
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), disabledBg)
            addState(intArrayOf(android.R.attr.state_pressed), pressedBg)
            addState(intArrayOf(), enabledBg)
        }
        return TextView(context).apply {
            text = label
            textSize = 14f
            typeface = bodyBold(context)
            setTextColor(Color.parseColor(if (enabled) TEXT_ON_ACCENT else TEXT_MUTED))
            gravity = Gravity.CENTER
            includeFontPadding = false
            letterSpacing = 0.02f
            minimumHeight = dp(context, 50f)
            setPadding(dp(context, 20f), dp(context, 13f), dp(context, 20f), dp(context, 13f))
            background = states
            isEnabled = enabled
            isClickable = enabled
            isFocusable = enabled
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(context, 10f)
                bottomMargin = dp(context, 6f)
            }
            if (enabled) setOnClickListener { onClick() }
        }
    }

    fun buildBotanicalCard(context: Context, borderHex: String = BORDER_DEFAULT): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16f), dp(context, 14f), dp(context, 16f), dp(context, 14f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor(SURFACE_MAIN_CARD_TOP),
                    Color.parseColor(SURFACE_MAIN_CARD)
                )
            ).apply {
                cornerRadius = dp(context, 16f).toFloat()
                setStroke(dp(context, 1f), Color.parseColor(borderHex))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 14f)
            }
        }

    fun buildStepHeadingRow(context: Context, title: String): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(context, 10f)
                bottomMargin = dp(context, 6f)
            }
            addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 99f).toFloat()
                    setColor(Color.parseColor(ACCENT_PRIMARY))
                }
                layoutParams = LinearLayout.LayoutParams(dp(context, 3.5f), dp(context, 20f)).apply {
                    rightMargin = dp(context, 10f)
                }
            })
            addView(TextView(context).apply {
                text = title
                textSize = 19.5f
                typeface = displayBold(context)
                setTextColor(Color.parseColor(TEXT_PRIMARY))
                includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
}
