@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Custom Canvas view rendering a multi-layered natural water surface for the
 * Hourly Water Intake Tracker.
 *
 * Strictly tied to backend-confirmed hydration progress (never fills optimistically
 * before backend/Gemma verification). Zero per-frame allocations inside [onDraw].
 */
class LivingWaterSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), LivingEnvironmentAnimator.AmbientTicker.Listener {

    private val density: Float = resources.displayMetrics.density

    private var completedGlasses: Int = 0
    private var targetGlasses: Int = 15
    private var displayedFraction: Float = 0f
    private var targetFraction: Float = 0f

    private var wavePhaseSec: Float = 0f
    private var rippleProgress: Float = 0f // 0 = inactive, >0..1 active expanding ripple
    private var confirmBadgeAlpha: Float = 0f // 0..1 brief "+1 Verified" glow

    private var levelAnimator: ValueAnimator? = null
    private var rippleAnimator: ValueAnimator? = null
    private var confirmAnimator: ValueAnimator? = null

    private var viewW: Float = 0f
    private var viewH: Float = 0f
    private var isSubscribed: Boolean = false
    private var windowVisibleFlag: Boolean = true

    // Pre-allocated geometry & shaders (zero allocation in onDraw)
    private val clipPath = Path()
    private val outerRect = RectF()
    private val badgeRect = RectF()
    private val confirmRect = RectF()

    private val waveBackPath = Path()
    private val waveMidPath = Path()
    private val waveFrontPath = Path()
    private val crestPath = Path()

    private var bgGradient: LinearGradient? = null
    private var backWaveGradient: LinearGradient? = null
    private var midWaveGradient: LinearGradient? = null
    private var frontWaveGradient: LinearGradient? = null
    private val shaderMatrix = Matrix()

    // Bubble pool (8 pre-allocated rising translucent bubbles)
    private val bubbleCount = 8
    private val bubbleXNorm = floatArrayOf(0.11f, 0.24f, 0.38f, 0.52f, 0.63f, 0.76f, 0.86f, 0.92f)
    private val bubbleYProgress = floatArrayOf(0.18f, 0.64f, 0.35f, 0.82f, 0.49f, 0.12f, 0.72f, 0.41f)
    private val bubbleSpeed = floatArrayOf(0.16f, 0.12f, 0.19f, 0.11f, 0.15f, 0.18f, 0.13f, 0.14f)
    private val bubbleRadiusDp = floatArrayOf(2.6f, 1.8f, 3.2f, 2.1f, 2.8f, 1.6f, 2.4f, 2.0f)

    // Subtle surface droplet pool (4 droplets)
    private val dropCount = 4
    private val dropXNorm = floatArrayOf(0.22f, 0.47f, 0.68f, 0.83f)
    private val dropPhase = floatArrayOf(0.10f, 0.42f, 0.73f, 0.89f)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f * density
        color = Color.parseColor("#2A5949")
    }
    private val glowBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        color = Color.parseColor(DietHealthDashboardState.ACCENT_GREEN)
    }
    private val backWavePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val midWavePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frontWavePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val crestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = Color.parseColor("#B8ECFF")
        alpha = 155
    }
    private val reflectionBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
        color = Color.parseColor("#6CD4FF")
        alpha = 40
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#D8F5FF")
    }
    private val bubbleRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * density
        color = Color.WHITE
    }
    private val dropletPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#8FE5FF")
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
        color = Color.parseColor(DietHealthDashboardState.ACCENT_GREEN)
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#B805130E")
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(DietHealthDashboardState.TEXT_PRIMARY)
        textSize = 12f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B8E3D3")
        textSize = 10.5f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }
    private val confirmBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E6102F21")
    }
    private val confirmTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(DietHealthDashboardState.ACCENT_GREEN)
        textSize = 11f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /**
     * Updates water fill strictly from verified backend hydration counts.
     * Passing [triggerVerifiedConfirmation] true runs a gentle ripple + "+1 verified" aura.
     */
    fun setWaterProgress(
        completed: Int,
        target: Int,
        animate: Boolean = true,
        triggerVerifiedConfirmation: Boolean = false,
        initialStartFraction: Float? = null
    ) {
        val safeTarget = target.coerceAtLeast(1)
        val safeCompleted = completed.coerceIn(0, safeTarget)
        val prevFraction = initialStartFraction?.coerceIn(0f, 1f) ?: displayedFraction
        completedGlasses = safeCompleted
        targetGlasses = safeTarget
        targetFraction = (safeCompleted.toFloat() / safeTarget.toFloat()).coerceIn(0f, 1f)

        contentDescription = "Water intake progress: $completedGlasses of $targetGlasses glasses verified"

        val durationMs = if (animate) {
            LivingEnvironmentAnimator.effectiveDuration(context, 700L)
        } else {
            0L
        }

        levelAnimator?.cancel()
        if (durationMs <= 0L || kotlin.math.abs(prevFraction - targetFraction) < 0.002f) {
            displayedFraction = targetFraction
            invalidate()
        } else {
            displayedFraction = prevFraction
            levelAnimator = ValueAnimator.ofFloat(prevFraction, targetFraction).apply {
                duration = durationMs
                interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { anim ->
                    displayedFraction = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        if (triggerVerifiedConfirmation) {
            triggerConfirmationPulse()
        }
    }

    fun getDisplayedFraction(): Float = displayedFraction
    fun getTargetFraction(): Float = targetFraction
    fun getCompletedGlasses(): Int = completedGlasses
    fun getTargetGlasses(): Int = targetGlasses

    fun setElapsedTimeForTest(elapsedSeconds: Float) {
        wavePhaseSec = elapsedSeconds.coerceAtLeast(0f)
        for (i in 0 until bubbleCount) {
            bubbleYProgress[i] = (0.18f + i * 0.11f + elapsedSeconds * bubbleSpeed[i]) % 1.0f
        }
        for (i in 0 until dropCount) {
            dropPhase[i] = (0.10f + i * 0.23f + elapsedSeconds * 0.22f) % 1.0f
        }
        invalidate()
    }

    fun triggerConfirmationPulse() {
        val rippleDur = LivingEnvironmentAnimator.effectiveDuration(context, 920L)
        val confirmDur = LivingEnvironmentAnimator.effectiveDuration(context, 1400L)
        if (rippleDur <= 0L) {
            rippleProgress = 0f
            confirmBadgeAlpha = 0f
            invalidate()
            return
        }
        rippleAnimator?.cancel()
        rippleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = rippleDur
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener {
                rippleProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        confirmAnimator?.cancel()
        confirmAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = confirmDur
            addUpdateListener {
                val p = it.animatedValue as Float
                confirmBadgeAlpha = when {
                    p < 0.2f -> p / 0.2f
                    p < 0.75f -> 1f
                    else -> ((1f - p) / 0.25f).coerceIn(0f, 1f)
                }
                invalidate()
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowVisibleFlag = true
        updateTickerSubscription()
    }

    override fun onDetachedFromWindow() {
        levelAnimator?.cancel()
        rippleAnimator?.cancel()
        confirmAnimator?.cancel()
        unsubscribeTicker()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisibleFlag = (visibility == VISIBLE)
        if (windowVisibleFlag) {
            updateTickerSubscription()
        } else {
            unsubscribeTicker()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            updateTickerSubscription()
        } else {
            unsubscribeTicker()
        }
    }

    private fun updateTickerSubscription() {
        if (isAttachedToWindow && windowVisibleFlag && visibility == VISIBLE) {
            if (!isSubscribed) {
                isSubscribed = true
                LivingEnvironmentAnimator.sharedAmbientTicker.subscribe(context, this)
            }
        } else {
            unsubscribeTicker()
        }
    }

    private fun unsubscribeTicker() {
        if (isSubscribed) {
            isSubscribed = false
            LivingEnvironmentAnimator.sharedAmbientTicker.unsubscribe(this)
        }
    }

    override fun onAmbientTick(elapsedSec: Float, deltaSec: Float) {
        val policy = LivingEnvironmentAnimator.evaluateCachedMotionPolicy(context)
        if (!policy.isAmbientEnabled) {
            invalidate()
            return
        }
        val speedFactor = policy.motionScale
        val dt = if (deltaSec > 0f) deltaSec else 0.016f
        wavePhaseSec += dt * speedFactor

        for (i in 0 until bubbleCount) {
            bubbleYProgress[i] += dt * bubbleSpeed[i] * speedFactor
            if (bubbleYProgress[i] > 1.0f) {
                bubbleYProgress[i] -= 1.0f
            }
        }
        for (i in 0 until dropCount) {
            dropPhase[i] += dt * 0.22f * speedFactor
            if (dropPhase[i] > 1.0f) {
                dropPhase[i] -= 1.0f
            }
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        viewW = w.toFloat()
        viewH = h.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        val cornerR = 14f * density
        outerRect.set(0f, 0f, viewW, viewH)
        clipPath.reset()
        clipPath.addRoundRect(outerRect, cornerR, cornerR, Path.Direction.CW)

        bgGradient = LinearGradient(
            0f, 0f, 0f, viewH,
            intArrayOf(Color.parseColor("#071611"), Color.parseColor("#0B231D"), Color.parseColor("#081C21")),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        bgPaint.shader = bgGradient

        backWaveGradient = LinearGradient(
            0f, 0f, 0f, viewH,
            Color.parseColor("#8C0D4A4E"),
            Color.parseColor("#CC0A3038"),
            Shader.TileMode.CLAMP
        )
        midWaveGradient = LinearGradient(
            0f, 0f, 0f, viewH,
            Color.parseColor("#AD167293"),
            Color.parseColor("#E60D4858"),
            Shader.TileMode.CLAMP
        )
        frontWaveGradient = LinearGradient(
            0f, 0f, 0f, viewH,
            Color.parseColor("#CC34B7EB"),
            Color.parseColor("#F0136270"),
            Shader.TileMode.CLAMP
        )
        backWavePaint.shader = backWaveGradient
        midWavePaint.shader = midWaveGradient
        frontWavePaint.shader = frontWaveGradient
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (viewW != w || viewH != h) {
            onSizeChanged(width, height, viewW.toInt(), viewH.toInt())
        }

        val saveCount = canvas.save()
        canvas.clipPath(clipPath)

        // 1. Deep emerald-teal sky/tank backdrop
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 2. Water layers: shallow calm tidal baseline at 0/15, rising proportionally when verified >= 1
        val waterFraction = displayedFraction.coerceIn(0f, 1f)
        val hasVerifiedProgress = waterFraction > 0.001f
        val baseWaterTop = if (hasVerifiedProgress) {
            h - (h * (0.18f + 0.74f * waterFraction))
        } else {
            h * 0.85f
        }
        val waveAmp = if (hasVerifiedProgress) {
            (4.5f * density) * (0.68f + 0.32f * sin(wavePhaseSec * 0.75f))
        } else {
            (2.8f * density) * (0.72f + 0.28f * sin(wavePhaseSec * 0.75f))
        }

        buildWavePath(waveBackPath, w, h, baseWaterTop - 2.5f * density, waveAmp * 0.85f, wavePhaseSec * 0.95f + 1.2f, 1.8f)
        buildWavePath(waveMidPath, w, h, baseWaterTop, waveAmp * 0.95f, wavePhaseSec * -1.40f + 2.6f, 2.2f)
        buildWavePath(waveFrontPath, w, h, baseWaterTop + 1.5f * density, waveAmp, wavePhaseSec * 1.90f, 2.5f, crestOut = crestPath)

        shaderMatrix.setTranslate(0f, baseWaterTop * 0.2f)
        backWaveGradient?.setLocalMatrix(shaderMatrix)
        midWaveGradient?.setLocalMatrix(shaderMatrix)
        frontWaveGradient?.setLocalMatrix(shaderMatrix)

        canvas.drawPath(waveBackPath, backWavePaint)
        canvas.drawPath(waveMidPath, midWavePaint)
        canvas.drawPath(waveFrontPath, frontWavePaint)

        // Soft reflection band + crisp surface crest highlight
        canvas.drawPath(crestPath, reflectionBandPaint)
        canvas.drawPath(crestPath, crestPaint)

        // 3. Rising translucent bubbles strictly below water surface
        val waterDepth = (h - baseWaterTop).coerceAtLeast(1f)
        if (waterDepth > 8f * density) {
            for (i in 0 until bubbleCount) {
                val p = bubbleYProgress[i]
                val by = h - (waterDepth * (0.08f + 0.82f * p))
                if (by > baseWaterTop + 3f * density) {
                    val wobble = sin((wavePhaseSec * 2.1f) + i * 1.4f) * (3.2f * density)
                    val bx = (bubbleXNorm[i] * w) + wobble
                    val r = bubbleRadiusDp[i] * density * (if (hasVerifiedProgress) 1f else 0.78f)
                    val fadeAlpha = ((1f - p) * 145f).toInt().coerceIn(30, 145)
                    bubblePaint.alpha = fadeAlpha
                    bubbleRimPaint.alpha = (fadeAlpha + 40).coerceAtMost(210)
                    canvas.drawCircle(bx, by, r, bubblePaint)
                    canvas.drawCircle(bx, by, r, bubbleRimPaint)
                }
            }
        }

        // 4. Subtle mist/water droplets hovering gently above surface
        for (i in 0 until dropCount) {
            val dpProg = dropPhase[i]
            val arcAlpha = (sin(dpProg * PI.toFloat()) * 110f).toInt().coerceIn(0, 110)
            if (arcAlpha > 4) {
                val dx = dropXNorm[i] * w + cos(wavePhaseSec + i) * 2.5f * density
                val dy = baseWaterTop - (4f + 16f * dpProg) * density
                dropletPaint.alpha = arcAlpha
                canvas.drawCircle(dx, dy, 1.7f * density, dropletPaint)
            }
        }

        // 5. Verified ripple ring on newly approved glass
        if (rippleProgress > 0f && rippleProgress < 1f) {
            val rRadius = (12f + rippleProgress * (w * 0.42f)) * density.coerceAtMost(1.8f)
            ripplePaint.alpha = ((1f - rippleProgress) * 210f).toInt().coerceIn(0, 210)
            canvas.drawOval(
                w * 0.5f - rRadius,
                baseWaterTop - rRadius * 0.20f,
                w * 0.5f + rRadius,
                baseWaterTop + rRadius * 0.20f,
                ripplePaint
            )
        }

        canvas.restoreToCount(saveCount)

        // Subtle vessel border + green verification highlight if confirmation pulse active
        val cornerR = 14f * density
        canvas.drawRoundRect(outerRect, cornerR, cornerR, borderPaint)
        if (confirmBadgeAlpha > 0.01f) {
            glowBorderPaint.alpha = (confirmBadgeAlpha * 210f).toInt().coerceIn(0, 210)
            canvas.drawRoundRect(outerRect, cornerR, cornerR, glowBorderPaint)
        }

        // Crisp readable hydration pill anchored cleanly over dark frosted badge
        val pct = if (targetGlasses > 0) ((completedGlasses * 100f) / targetGlasses).toInt().coerceIn(0, 100) else 0
        val mainLabel = "$completedGlasses / $targetGlasses glasses"
        val subLabel = if (completedGlasses == 0) "0% verified · Capture Before & After" else "$pct% verified today"
        val padH = 10f * density
        val padV = 6f * density
        val textW = maxOf(badgeTextPaint.measureText(mainLabel), subTextPaint.measureText(subLabel))
        badgeRect.set(
            10f * density,
            10f * density,
            (10f * density) + textW + padH * 2f,
            (10f * density) + (34f * density) + padV
        )
        canvas.drawRoundRect(badgeRect, 10f * density, 10f * density, badgeBgPaint)
        canvas.drawText(mainLabel, badgeRect.left + padH, badgeRect.top + 15f * density, badgeTextPaint)
        canvas.drawText(subLabel, badgeRect.left + padH, badgeRect.top + 29f * density, subTextPaint)

        // Verified "+1 Confirmed" floating badge on real backend approval
        if (confirmBadgeAlpha > 0.02f) {
            val cLabel = "✓ Glass Verified"
            val cw = confirmTextPaint.measureText(cLabel) + 18f * density
            val ch = 26f * density
            confirmRect.set(w - cw - 10f * density, 10f * density, w - 10f * density, 10f * density + ch)
            confirmBgPaint.alpha = (confirmBadgeAlpha * 230f).toInt().coerceIn(0, 230)
            confirmTextPaint.alpha = (confirmBadgeAlpha * 255f).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(confirmRect, 13f * density, 13f * density, confirmBgPaint)
            canvas.drawText(cLabel, confirmRect.left + 9f * density, confirmRect.top + 17f * density, confirmTextPaint)
        }
    }

    private fun buildWavePath(
        outPath: Path,
        width: Float,
        height: Float,
        baselineY: Float,
        amplitude: Float,
        phaseRad: Float,
        cycles: Float,
        crestOut: Path? = null
    ) {
        outPath.reset()
        crestOut?.reset()
        val steps = 28
        val dx = width / steps.toFloat()
        val twoPi = (2.0 * PI).toFloat()

        for (i in 0..steps) {
            val x = i * dx
            val t = i.toFloat() / steps.toFloat()
            val y = baselineY +
                sin(t * twoPi * cycles + phaseRad) * amplitude +
                cos(t * twoPi * (cycles * 0.55f) - phaseRad * 0.7f) * (amplitude * 0.35f)
            if (i == 0) {
                outPath.moveTo(x, y)
                crestOut?.moveTo(x, y)
            } else {
                outPath.lineTo(x, y)
                crestOut?.lineTo(x, y)
            }
        }
        outPath.lineTo(width, height)
        outPath.lineTo(0f, height)
        outPath.close()
    }
}
