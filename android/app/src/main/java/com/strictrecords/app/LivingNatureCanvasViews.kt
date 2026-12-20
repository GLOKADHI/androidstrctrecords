@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Ambient atmospheric living environment canvas placed strictly BEHIND dashboard cards:
 * - Time-of-day gradient & soft sunlight shaft (Morning, Afternoon, Evening sunset, Night forest)
 * - 3 slow multi-depth horizontal cloud layers (soft transparency, never crossing over card text)
 * - Subtle swaying corner botanical leaves with staggered phase angles
 * - Restrained pool of ambient particles (<=12 normal, <=6 battery saver, 0 reduce motion)
 */
class LivingAtmosphereBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), LivingEnvironmentAnimator.AmbientTicker.Listener {

    private val density: Float = resources.displayMetrics.density

    private var elapsedSec: Float = 0f
    private var isSubscribed: Boolean = false
    private var windowVisibleFlag: Boolean = true
    private var timeOverrideHourMinute: Pair<Int, Int>? = null

    private var cachedWidth: Int = 0
    private var cachedHeight: Int = 0
    private var cachedPhase: LivingEnvironmentAnimator.TimeOfDayPhase? = null
    private var currentLighting: LivingEnvironmentAnimator.AtmosphericLighting =
        LivingEnvironmentAnimator.resolveLightingForLocalTime()

    // Pre-allocated paints & geometry
    private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudLightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leafBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leafVeinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val cloudRect = RectF()
    private val leafPath = Path()
    private val veinPath = Path()

    // 3 Cloud layers drifting RIGHT TO LEFT: speedDpPerSec, yFraction, widthDp, heightDp, baseAlpha, phaseOffset
    private val cloudSpeeds = floatArrayOf(11.5f, 17.8f, 25.4f)
    private val cloudYFrac = floatArrayOf(0.11f, 0.23f, 0.06f)
    private val cloudWidthDp = floatArrayOf(156f, 126f, 102f)
    private val cloudHeightDp = floatArrayOf(36f, 28f, 24f)
    private val cloudAlpha = intArrayOf(40, 52, 36)
    private val cloudInitFrac = floatArrayOf(0.18f, 0.56f, 0.84f)

    // 12 pre-allocated subtle environmental particles (gold fireflies & cool water mist motes)
    private val particleXFrac = floatArrayOf(0.08f, 0.17f, 0.26f, 0.37f, 0.48f, 0.59f, 0.68f, 0.77f, 0.86f, 0.93f, 0.14f, 0.82f)
    private val particleYFrac = floatArrayOf(0.16f, 0.42f, 0.72f, 0.25f, 0.56f, 0.14f, 0.47f, 0.79f, 0.21f, 0.63f, 0.88f, 0.34f)
    private val particleDriftSpeed = floatArrayOf(0.011f, 0.014f, 0.009f, 0.016f, 0.010f, 0.015f, 0.012f, 0.008f, 0.013f, 0.010f, 0.012f, 0.014f)
    private val particleRadiusDp = floatArrayOf(2.0f, 1.5f, 2.3f, 1.6f, 1.9f, 2.2f, 1.4f, 2.0f, 1.7f, 1.5f, 1.8f, 2.1f)
    private val particleIsDew = booleanArrayOf(false, true, false, true, false, false, true, false, true, false, true, false)

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setTimeOverrideForTest(hour24: Int?, minute: Int? = 0) {
        timeOverrideHourMinute = if (hour24 != null && minute != null) hour24 to minute else null
        refreshLightingAndShaders()
        invalidate()
    }

    fun currentLightingSnapshot(): LivingEnvironmentAnimator.AtmosphericLighting = currentLighting

    fun activeParticleDrawLimit(): Int {
        return LivingEnvironmentAnimator.evaluateCachedMotionPolicy(context).maxParticleCount
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowVisibleFlag = true
        refreshLightingAndShaders()
        updateSubscription()
    }

    override fun onDetachedFromWindow() {
        unsubscribe()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisibleFlag = (visibility == VISIBLE)
        if (windowVisibleFlag) {
            refreshLightingAndShaders()
            updateSubscription()
        } else {
            unsubscribe()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) updateSubscription() else unsubscribe()
    }

    private fun updateSubscription() {
        val policy = LivingEnvironmentAnimator.evaluateCachedMotionPolicy(context)
        if (isAttachedToWindow && windowVisibleFlag && visibility == VISIBLE && policy.isAmbientEnabled) {
            if (!isSubscribed) {
                isSubscribed = true
                LivingEnvironmentAnimator.sharedAmbientTicker.subscribe(context, this)
            }
        } else {
            unsubscribe()
        }
    }

    private fun unsubscribe() {
        if (isSubscribed) {
            isSubscribed = false
            LivingEnvironmentAnimator.sharedAmbientTicker.unsubscribe(this)
        }
    }

    override fun onAmbientTick(elapsedSec: Float, deltaSec: Float) {
        val policy = LivingEnvironmentAnimator.evaluateCachedMotionPolicy(context)
        if (!policy.isAmbientEnabled || !isAttachedToWindow || !windowVisibleFlag || visibility != VISIBLE) {
            unsubscribe()
            return
        }
        val dt = if (deltaSec > 0f) deltaSec else 0.016f
        this.elapsedSec += dt * policy.motionScale
        // Re-check local time gently only once every ~30s of accumulated ambient time
        if ((this.elapsedSec.toInt() % 30) == 0 && timeOverrideHourMinute == null) {
            refreshLightingAndShaders(force = false)
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedWidth = w
        cachedHeight = h
        refreshLightingAndShaders(force = true)
    }

    private fun refreshLightingAndShaders(force: Boolean = true) {
        val override = timeOverrideHourMinute
        currentLighting = if (override != null) {
            LivingEnvironmentAnimator.resolveLightingForLocalTime(override.first, override.second)
        } else {
            val cal = Calendar.getInstance()
            LivingEnvironmentAnimator.resolveLightingForLocalTime(
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE)
            )
        }

        if (!force && cachedPhase == currentLighting.phase) return
        cachedPhase = currentLighting.phase

        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                LivingEnvironmentAnimator.withAlpha(currentLighting.skyTintTop, 0.95f),
                LivingEnvironmentAnimator.withAlpha(currentLighting.skyTintBottom, 0.85f),
                Color.parseColor(DietHealthDashboardState.BG)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        sunPaint.shader = RadialGradient(
            w * 0.86f,
            h * 0.08f,
            maxOf(w, h) * 0.72f,
            intArrayOf(
                LivingEnvironmentAnimator.withAlpha(currentLighting.sunlightGlow, currentLighting.ambientIntensity * 0.42f),
                LivingEnvironmentAnimator.withAlpha(currentLighting.sunlightGlow, currentLighting.ambientIntensity * 0.14f),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (cachedWidth != width || cachedHeight != height) {
            onSizeChanged(width, height, cachedWidth, cachedHeight)
        }

        // 1. Deep forest & daylight atmospheric sky backdrop
        canvas.drawRect(0f, 0f, w, h, skyPaint)

        // 2. Soft breathing sunlight glow along upper corner
        val sunBreathe = (0.86f + 0.14f * sin(elapsedSec * 0.35f)).coerceIn(0.6f, 1f)
        sunPaint.alpha = (255f * sunBreathe).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, h, sunPaint)

        // 3. Multi-depth clouds drifting smoothly RIGHT TO LEFT behind cards
        for (i in cloudSpeeds.indices) {
            val cw = cloudWidthDp[i] * density
            val ch = cloudHeightDp[i] * density
            val travelSpan = w + cw * 1.4f
            val distance = (cloudInitFrac[i] * travelSpan + elapsedSec * cloudSpeeds[i] * density) % travelSpan
            val xPos = (travelSpan - distance) - cw * 0.7f
            val yPos = (h * cloudYFrac[i]) + sin(elapsedSec * 0.25f + i * 1.8f) * (2.5f * density)
            val breathe = 0.78f + 0.22f * ((sin(elapsedSec * 0.45f + i * 1.3f) + 1f) * 0.5f)
            val effAlpha = (cloudAlpha[i] * breathe).toInt().coerceIn(18, 68)

            cloudShadowPaint.color = currentLighting.cloudShadow
            cloudShadowPaint.alpha = (effAlpha * 0.72f).toInt()
            cloudLightPaint.color = currentLighting.cloudLight
            cloudLightPaint.alpha = effAlpha

            // Layered soft organic cloud silhouette (shadow under-puff + upper highlight lobes)
            cloudRect.set(xPos, yPos + ch * 0.22f, xPos + cw, yPos + ch)
            canvas.drawRoundRect(cloudRect, ch * 0.5f, ch * 0.5f, cloudShadowPaint)

            cloudRect.set(xPos + cw * 0.12f, yPos, xPos + cw * 0.66f, yPos + ch * 0.84f)
            canvas.drawRoundRect(cloudRect, ch * 0.45f, ch * 0.45f, cloudLightPaint)

            cloudRect.set(xPos + cw * 0.42f, yPos + ch * 0.10f, xPos + cw * 0.92f, yPos + ch * 0.88f)
            canvas.drawRoundRect(cloudRect, ch * 0.42f, ch * 0.42f, cloudLightPaint)
        }

        // 4. Subtle botanical swaying leaves anchored strictly at outer corners
        drawSwayingBotanicalFrond(canvas, anchorX = w - 4f * density, anchorY = 12f * density, lengthDp = 76f, baseAngleDeg = 144f, swayPhaseOffset = 0.2f, mirror = false)
        drawSwayingBotanicalFrond(canvas, anchorX = w - 2f * density, anchorY = 42f * density, lengthDp = 58f, baseAngleDeg = 166f, swayPhaseOffset = 1.6f, mirror = false)
        drawSwayingBotanicalFrond(canvas, anchorX = 4f * density, anchorY = h - 14f * density, lengthDp = 64f, baseAngleDeg = -32f, swayPhaseOffset = 2.8f, mirror = true)

        // 5. Restrained floating ambient particles (0 in Reduce Motion, <=6 in battery saver, <=12 normal)
        val particleLimit = activeParticleDrawLimit().coerceIn(0, particleXFrac.size)
        for (i in 0 until particleLimit) {
            val speed = particleDriftSpeed[i]
            val pyFrac = (particleYFrac[i] - (elapsedSec * speed) % 1f + 1f) % 1f
            val px = (particleXFrac[i] * w) + sin(elapsedSec * 0.65f + i * 1.9f) * (8f * density)
            val py = pyFrac * h
            val twinkle = 0.25f + 0.75f * ((sin(elapsedSec * 0.95f + i * 2.1f) + 1f) * 0.5f)
            val baseCol = if (particleIsDew[i]) currentLighting.particleDew else currentLighting.particleGold
            particlePaint.color = baseCol
            particlePaint.alpha = (twinkle * 74f).toInt().coerceIn(8, 86)
            val r = particleRadiusDp[i] * density
            canvas.drawCircle(px, py, r, particlePaint)
        }
    }

    private fun drawSwayingBotanicalFrond(
        canvas: Canvas,
        anchorX: Float,
        anchorY: Float,
        lengthDp: Float,
        baseAngleDeg: Float,
        swayPhaseOffset: Float,
        mirror: Boolean
    ) {
        val len = lengthDp * density
        val width = len * 0.34f
        val sway = sin(elapsedSec * 0.72f + swayPhaseOffset) * 3.4f +
            cos(elapsedSec * 0.41f + swayPhaseOffset) * 1.4f

        canvas.save()
        canvas.translate(anchorX, anchorY)
        canvas.rotate(baseAngleDeg + sway)

        leafPath.reset()
        leafPath.moveTo(0f, 0f)
        leafPath.cubicTo(len * 0.28f, -width, len * 0.76f, -width * 0.75f, len, 0f)
        leafPath.cubicTo(len * 0.76f, width * 0.75f, len * 0.28f, width, 0f, 0f)
        leafPath.close()

        leafBodyPaint.color = if (mirror) currentLighting.leafDeep else currentLighting.leafHighlight
        leafBodyPaint.alpha = if (mirror) 105 else 92
        canvas.drawPath(leafPath, leafBodyPaint)

        veinPath.reset()
        veinPath.moveTo(0f, 0f)
        veinPath.lineTo(len * 0.90f, 0f)
        leafVeinPaint.color = currentLighting.sunlightGlow
        leafVeinPaint.alpha = 46
        canvas.drawPath(veinPath, leafVeinPaint)

        canvas.restore()
    }
}

/**
 * Custom animated circular progress ring for Daily Activity Goal (0..100%).
 * Animates smoothly ONLY when real verified activity increases/changes; never fabricates values.
 */
class LivingActivityRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density: Float = resources.displayMetrics.density
    private var displayedPct: Float = 0f
    private var targetPct: Int = 0
    private var isEligible: Boolean = false
    private var milestonePulse: Float = 0f

    private var ringAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    private val arcRect = RectF()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#1B372B")
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor(DietHealthDashboardState.ACCENT_GREEN)
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pctTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(DietHealthDashboardState.TEXT_PRIMARY)
        textSize = 14f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(DietHealthDashboardState.TEXT_SECONDARY)
        textSize = 8.5f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    fun setProgress(
        pct: Int,
        eligible: Boolean,
        animate: Boolean = true,
        previousPctOverride: Int? = null
    ) {
        val prev = (previousPctOverride?.toFloat() ?: displayedPct).coerceIn(0f, 100f)
        targetPct = pct.coerceIn(0, 100)
        isEligible = eligible
        contentDescription = "Daily activity progress $targetPct percent"

        val crossedMilestone = (prev < 70f && targetPct >= 70) || (prev < 100f && targetPct >= 100)
        val durMs = if (animate) LivingEnvironmentAnimator.effectiveDuration(context, 650L) else 0L

        ringAnimator?.cancel()
        if (durMs <= 0L || kotlin.math.abs(prev - targetPct.toFloat()) < 0.5f) {
            displayedPct = targetPct.toFloat()
            invalidate()
        } else {
            displayedPct = prev
            ringAnimator = ValueAnimator.ofFloat(prev, targetPct.toFloat()).apply {
                duration = durMs
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener {
                    displayedPct = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        if (crossedMilestone && durMs > 0L) {
            pulseAnimator?.cancel()
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = LivingEnvironmentAnimator.effectiveDuration(context, 950L).coerceAtLeast(1L)
                addUpdateListener {
                    val p = it.animatedValue as Float
                    milestonePulse = sin(p * PI.toFloat()).coerceIn(0f, 1f)
                    invalidate()
                }
                start()
            }
        }
    }

    fun getDisplayedPct(): Float = displayedPct
    fun getTargetPct(): Int = targetPct

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            ringAnimator?.cancel()
            pulseAnimator?.cancel()
        }
    }

    override fun onDetachedFromWindow() {
        ringAnimator?.cancel()
        pulseAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return

        val stroke = 5.5f * density
        val pad = stroke + 4f * density
        val left = (width - size) * 0.5f + pad
        val top = (height - size) * 0.5f + pad
        arcRect.set(left, top, left + size - pad * 2f, top + size - pad * 2f)

        trackPaint.strokeWidth = stroke
        canvas.drawArc(arcRect, 0f, 360f, false, trackPaint)

        val sweep = (displayedPct.coerceIn(0f, 100f) / 100f) * 360f
        val accentColor = Color.parseColor(
            if (isEligible || displayedPct >= 70f) DietHealthDashboardState.ACCENT_GREEN else DietHealthDashboardState.WARNING
        )

        if (isEligible || milestonePulse > 0.02f) {
            haloPaint.color = accentColor
            haloPaint.strokeWidth = stroke + (4.5f + milestonePulse * 3.5f) * density
            haloPaint.alpha = ((48f + milestonePulse * 95f)).toInt().coerceIn(0, 150)
            canvas.drawArc(arcRect, -90f, sweep, false, haloPaint)
        }

        progressPaint.color = accentColor
        progressPaint.strokeWidth = stroke
        if (sweep > 0.5f) {
            canvas.drawArc(arcRect, -90f, sweep, false, progressPaint)
        }

        val cx = width * 0.5f
        val cy = height * 0.5f
        pctTextPaint.color = accentColor
        canvas.drawText("${displayedPct.toInt().coerceIn(0, 100)}%", cx, cy + 3f * density, pctTextPaint)
        canvas.drawText(if (isEligible) "GOAL OK" else "70% GATE", cx, cy + 14f * density, subTextPaint)
    }
}

/**
 * Compact synchronization status ring for Mi Fitness & Sweatcoin cards:
 * - SYNCING: smooth rotating orbital arc while capture/upload runs
 * - SUCCESS: brief emerald pulse after real captured/uploaded increase
 * - WARNING: subtle error halo & damped shake when capture/sync fails (never shows success on error)
 */
class LivingSyncPulseIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), LivingEnvironmentAnimator.AmbientTicker.Listener {

    enum class SyncVisualState {
        IDLE,
        SYNCING,
        SUCCESS,
        WARNING
    }

    private val density: Float = resources.displayMetrics.density
    private var state: SyncVisualState = SyncVisualState.IDLE
    private var orbitDeg: Float = 0f
    private var pulseFraction: Float = 0f
    private var isSubscribed: Boolean = false
    private var windowVisibleFlag: Boolean = true
    private var oneShotAnimator: ValueAnimator? = null

    private val rect = RectF()
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.2f * density
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setSyncState(newState: SyncVisualState, triggerFeedback: Boolean = false) {
        state = newState
        updateTicker()
        if (triggerFeedback && (newState == SyncVisualState.SUCCESS || newState == SyncVisualState.WARNING)) {
            val dur = LivingEnvironmentAnimator.effectiveDuration(context, 780L)
            oneShotAnimator?.cancel()
            if (dur > 0L) {
                oneShotAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = dur
                    addUpdateListener {
                        pulseFraction = it.animatedValue as Float
                        if (newState == SyncVisualState.WARNING) {
                            // Subtle damped lateral shake on failure — clearly distinct from success
                            val damped = (1f - pulseFraction)
                            translationX = sin(pulseFraction * 5f * PI.toFloat()) * (3.5f * density) * damped
                        } else {
                            translationX = 0f
                        }
                        invalidate()
                    }
                    start()
                }
            } else {
                translationX = 0f
                pulseFraction = 0f
                invalidate()
            }
        } else {
            translationX = 0f
            invalidate()
        }
    }

    fun currentState(): SyncVisualState = state

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowVisibleFlag = true
        updateTicker()
    }

    override fun onDetachedFromWindow() {
        oneShotAnimator?.cancel()
        unsubscribe()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisibleFlag = (visibility == VISIBLE)
        if (windowVisibleFlag) {
            updateTicker()
        } else {
            oneShotAnimator?.cancel()
            unsubscribe()
        }
    }

    private fun updateTicker() {
        val policy = LivingEnvironmentAnimator.evaluateCachedMotionPolicy(context)
        if (isAttachedToWindow && windowVisibleFlag && visibility == VISIBLE &&
            state == SyncVisualState.SYNCING && policy.isAmbientEnabled
        ) {
            if (!isSubscribed) {
                isSubscribed = true
                LivingEnvironmentAnimator.sharedAmbientTicker.subscribe(context, this)
            }
        } else {
            unsubscribe()
        }
    }

    private fun unsubscribe() {
        if (isSubscribed) {
            isSubscribed = false
            LivingEnvironmentAnimator.sharedAmbientTicker.unsubscribe(this)
        }
    }

    override fun onAmbientTick(elapsedSec: Float, deltaSec: Float) {
        val policy = LivingEnvironmentAnimator.evaluateCachedMotionPolicy(context)
        if (!policy.isAmbientEnabled || !isAttachedToWindow || !windowVisibleFlag ||
            visibility != VISIBLE || state != SyncVisualState.SYNCING
        ) {
            unsubscribe()
            return
        }
        val dt = if (deltaSec > 0f) deltaSec else 0.016f
        orbitDeg = (orbitDeg + dt * 220f * policy.motionScale) % 360f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width, height).toFloat()
        if (s <= 0f) return
        val pad = 3f * density
        val left = (width - s) * 0.5f + pad
        val top = (height - s) * 0.5f + pad
        rect.set(left, top, left + s - pad * 2f, top + s - pad * 2f)

        val cx = width * 0.5f
        val cy = height * 0.5f

        when (state) {
            SyncVisualState.SYNCING -> {
                ringPaint.color = Color.parseColor("#3348B8FF")
                canvas.drawOval(rect, ringPaint)
                ringPaint.color = Color.parseColor(DietHealthDashboardState.WATER_BLUE)
                canvas.drawArc(rect, orbitDeg, 125f, false, ringPaint)
                corePaint.color = Color.parseColor(DietHealthDashboardState.WATER_BLUE)
                canvas.drawCircle(cx, cy, 2.5f * density, corePaint)
            }
            SyncVisualState.SUCCESS -> {
                val glowAlpha = (110 + (sin(pulseFraction * PI.toFloat()) * 145f)).toInt().coerceIn(80, 255)
                ringPaint.color = Color.parseColor(DietHealthDashboardState.ACCENT_GREEN)
                ringPaint.alpha = glowAlpha
                canvas.drawOval(rect, ringPaint)
                corePaint.color = Color.parseColor(DietHealthDashboardState.ACCENT_GREEN)
                corePaint.alpha = glowAlpha
                canvas.drawCircle(cx, cy, 3.2f * density, corePaint)
            }
            SyncVisualState.WARNING -> {
                ringPaint.color = Color.parseColor(DietHealthDashboardState.ERROR)
                ringPaint.alpha = 220
                canvas.drawOval(rect, ringPaint)
                corePaint.color = Color.parseColor(DietHealthDashboardState.WARNING)
                corePaint.alpha = 235
                canvas.drawCircle(cx, cy, 3.0f * density, corePaint)
            }
            SyncVisualState.IDLE -> {
                ringPaint.color = Color.parseColor(DietHealthDashboardState.BORDER)
                ringPaint.alpha = 180
                canvas.drawOval(rect, ringPaint)
                corePaint.color = Color.parseColor(DietHealthDashboardState.TEXT_SECONDARY)
                corePaint.alpha = 160
                canvas.drawCircle(cx, cy, 2.0f * density, corePaint)
            }
        }
    }
}
