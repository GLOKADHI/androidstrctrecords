@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-screen living nature atmospheric overlay rendered inside [TropicalDesignComponents.TropicalBackdropView]
 * directly over the static painted tropical scene and strictly BEHIND foreground UI cards, text, buttons,
 * status bars, and bottom navigation.
 *
 * Delivers genuine time-based continuous animation:
 * - Multi-depth parallax clouds drifting smoothly RIGHT TO LEFT across the upper sky with gentle opacity breathing.
 * - Three independently moving curved lagoon/lake wave layers with undulating surface crests, animated light
 *   reflections/caustics, and upward-drifting micro-bubbles.
 * - Subtle edge-anchored swaying foliage, drifting sunlight veil, and restrained environmental motes.
 *
 * Zero per-frame heap allocations inside [onDraw]; automatically pauses when off-screen, backgrounded, or
 * when Android Reduce Motion is active.
 */
class LivingScenicOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), LivingEnvironmentAnimator.AmbientTicker.Listener {

    private val density: Float = resources.displayMetrics.density

    private var elapsedSec: Float = 0f
    private var isSubscribed: Boolean = false
    private var windowVisibleFlag: Boolean = true
    private var hostResumedFlag: Boolean = true

    private var activeScene: EverydayTropicalTheme.TropicalScene = EverydayTropicalTheme.TropicalScene.HOME_DASHBOARD
    private var isLightTheme: Boolean = EverydayTropicalTheme.isLight(context)
    private var currentLighting: LivingEnvironmentAnimator.AtmosphericLighting =
        LivingEnvironmentAnimator.resolveLightingForLocalTime()

    private var viewW: Int = 0
    private var viewH: Int = 0
    private var shadersValid: Boolean = false

    // Pre-allocated Paints & Geometry (ZERO allocations in onDraw)
    private val sunBeamPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudLightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cloudRimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val waveBackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val waveMidPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val waveFrontPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val crestMidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.6f * density
    }
    private val crestFrontPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.2f * density
    }
    private val reflectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bubbleRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
    }
    private val leafBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leafVeinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var sunBeamShader: LinearGradient? = null
    private var waveBackShader: LinearGradient? = null
    private var waveMidShader: LinearGradient? = null
    private var waveFrontShader: LinearGradient? = null
    private val shaderMatrix = Matrix()

    private val cloudRect = RectF()
    private val reflectRect = RectF()
    private val waveBackPath = Path()
    private val waveMidPath = Path()
    private val waveFrontPath = Path()
    private val crestMidPath = Path()
    private val crestFrontPath = Path()
    private val leafPath = Path()
    private val veinPath = Path()

    // 5 right-to-left parallax cloud wisps across 3 depth layers
    // Speeds (dp/sec): 14..36 dp/sec => 140..360dp unmistakable horizontal drift within 10s
    private val cloudCount = 5
    private val cloudSpeedDp = floatArrayOf(14.5f, 22.0f, 29.0f, 18.0f, 35.5f)
    private val cloudYFrac = floatArrayOf(0.08f, 0.16f, 0.24f, 0.31f, 0.12f)
    private val cloudWidthDp = floatArrayOf(188f, 152f, 128f, 170f, 114f)
    private val cloudHeightDp = floatArrayOf(42f, 34f, 28f, 36f, 24f)
    private val cloudInitPhase = floatArrayOf(0.14f, 0.42f, 0.71f, 0.88f, 0.28f)
    private val cloudBaseAlpha = intArrayOf(112, 134, 118, 102, 128)

    // 9 shimmering water reflection ribbons across 0.59h..0.93h
    private val reflectionCount = 9
    private val reflXFrac = floatArrayOf(0.18f, 0.34f, 0.51f, 0.68f, 0.82f, 0.25f, 0.44f, 0.61f, 0.76f)
    private val reflYFrac = floatArrayOf(0.59f, 0.63f, 0.67f, 0.71f, 0.75f, 0.79f, 0.84f, 0.88f, 0.93f)
    private val reflWidthDp = floatArrayOf(36f, 52f, 64f, 48f, 40f, 58f, 70f, 50f, 42f)

    // 10 upward-drifting coastal lagoon bubbles / surface sparkles
    private val bubbleCount = 10
    private val bubbleXFrac = floatArrayOf(0.10f, 0.19f, 0.28f, 0.39f, 0.49f, 0.58f, 0.67f, 0.77f, 0.85f, 0.93f)
    private val bubbleInitY = floatArrayOf(0.15f, 0.58f, 0.32f, 0.76f, 0.44f, 0.89f, 0.21f, 0.65f, 0.38f, 0.82f)
    private val bubbleRiseRate = floatArrayOf(0.11f, 0.14f, 0.09f, 0.13f, 0.10f, 0.15f, 0.12f, 0.09f, 0.14f, 0.11f)
    private val bubbleRadiusDp = floatArrayOf(2.1f, 1.5f, 2.5f, 1.8f, 2.2f, 1.6f, 2.4f, 1.7f, 2.0f, 1.5f)

    // 10 subtle atmospheric firefly/mist motes
    private val particleCount = 10
    private val particleXFrac = floatArrayOf(0.09f, 0.18f, 0.29f, 0.41f, 0.52f, 0.63f, 0.72f, 0.81f, 0.89f, 0.95f)
    private val particleYFrac = floatArrayOf(0.22f, 0.46f, 0.68f, 0.19f, 0.52f, 0.35f, 0.74f, 0.28f, 0.61f, 0.42f)
    private val particleSpeed = floatArrayOf(0.012f, 0.016f, 0.010f, 0.015f, 0.011f, 0.014f, 0.013f, 0.009f, 0.016f, 0.011f)
    private val particleRadiusDp = floatArrayOf(1.9f, 1.5f, 2.2f, 1.6f, 2.0f, 1.8f, 1.5f, 2.1f, 1.7f, 1.6f)

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setSceneMode(scene: EverydayTropicalTheme.TropicalScene, light: Boolean) {
        if (activeScene == scene && isLightTheme == light && shadersValid) return
        activeScene = scene
        isLightTheme = light
        currentLighting = LivingEnvironmentAnimator.resolveLightingForLocalTime()
        shadersValid = false
        if (width > 0 && height > 0) {
            rebuildShaders(width.toFloat(), height.toFloat())
        }
        invalidate()
    }

    fun onHostResume() {
        hostResumedFlag = true
        LivingEnvironmentAnimator.invalidatePolicyCache()
        updateSubscription()
    }

    fun onHostPause() {
        hostResumedFlag = false
        unsubscribe()
    }

    /**
     * Allows Robolectric tests or diagnostic snapshots to inspect exact time-based positions
     * deterministically without sleeping real wall clock time.
     */
    fun setElapsedTimeForTest(elapsedSeconds: Float) {
        this.elapsedSec = elapsedSeconds.coerceAtLeast(0f)
        invalidate()
    }

    fun currentElapsedTime(): Float = elapsedSec

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowVisibleFlag = true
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
            updateSubscription()
        } else {
            unsubscribe()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && changedView.visibility == VISIBLE) {
            updateSubscription()
        } else {
            unsubscribe()
        }
    }

    private fun updateSubscription() {
        val policy = LivingEnvironmentAnimator.evaluateCachedMotionPolicy(context)
        if (isAttachedToWindow && windowVisibleFlag && hostResumedFlag && visibility == VISIBLE && policy.isAmbientEnabled) {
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
        if (!policy.isAmbientEnabled || !isAttachedToWindow || !windowVisibleFlag || !hostResumedFlag || visibility != VISIBLE) {
            unsubscribe()
            return
        }
        val effectiveDelta = if (deltaSec > 0f) deltaSec else (elapsedSec - this.elapsedSec).coerceIn(0.001f, 0.25f)
        this.elapsedSec += effectiveDelta * policy.motionScale
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        viewW = w
        viewH = h
        shadersValid = false
        if (w > 0 && h > 0) {
            rebuildShaders(w.toFloat(), h.toFloat())
        }
    }

    private fun rebuildShaders(w: Float, h: Float) {
        shadersValid = true
        val sunCol = if (isLightTheme) Color.parseColor("#FFF4D2") else currentLighting.sunlightGlow
        sunBeamShader = LinearGradient(
            0f, 0f, w, h * 0.65f,
            intArrayOf(
                Color.TRANSPARENT,
                LivingEnvironmentAnimator.withAlpha(sunCol, if (isLightTheme) 0.22f else 0.16f),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        sunBeamPaint.shader = sunBeamShader

        val waterStart = h * 0.50f
        if (isLightTheme) {
            waveBackShader = LinearGradient(
                0f, waterStart, 0f, h,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.parseColor("#421E88A8"),
                    Color.parseColor("#7811677E")
                ),
                floatArrayOf(0f, 0.20f, 1f),
                Shader.TileMode.CLAMP
            )
            waveMidShader = LinearGradient(
                0f, waterStart, 0f, h,
                intArrayOf(
                    Color.parseColor("#542AA6C7"),
                    Color.parseColor("#94137588")
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            waveFrontShader = LinearGradient(
                0f, waterStart + h * 0.08f, 0f, h,
                intArrayOf(
                    Color.parseColor("#6E33BBE0"),
                    Color.parseColor("#B0156475")
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            waveBackShader = LinearGradient(
                0f, waterStart, 0f, h,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.parseColor("#58125B6B"),
                    Color.parseColor("#880A3642")
                ),
                floatArrayOf(0f, 0.20f, 1f),
                Shader.TileMode.CLAMP
            )
            waveMidShader = LinearGradient(
                0f, waterStart, 0f, h,
                intArrayOf(
                    Color.parseColor("#6E1A7A8F"),
                    Color.parseColor("#A60E4958")
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            waveFrontShader = LinearGradient(
                0f, waterStart + h * 0.08f, 0f, h,
                intArrayOf(
                    Color.parseColor("#85269BB5"),
                    Color.parseColor("#BD0C3D4B")
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        waveBackPaint.shader = waveBackShader
        waveMidPaint.shader = waveMidShader
        waveFrontPaint.shader = waveFrontShader

        // Pre-build tiling periodic wave paths (2x screen width, exact integer cycles per w)
        // so onDraw can pan smoothly via Canvas translation without re-tessellating Skia Paths per frame.
        val densityAmp = 5.5f * density
        buildPeriodicWavePath(
            outPath = waveBackPath,
            crestOut = null,
            screenWidth = w,
            height = h + 18f * density,
            baselineY = h * 0.54f,
            amplitude = densityAmp * 0.75f,
            cyclesPerScreen = 2
        )
        buildPeriodicWavePath(
            outPath = waveMidPath,
            crestOut = crestMidPath,
            screenWidth = w,
            height = h + 18f * density,
            baselineY = h * 0.59f,
            amplitude = densityAmp * 0.92f,
            cyclesPerScreen = 2
        )
        buildPeriodicWavePath(
            outPath = waveFrontPath,
            crestOut = crestFrontPath,
            screenWidth = w,
            height = h + 18f * density,
            baselineY = h * 0.66f,
            amplitude = densityAmp * 1.08f,
            cyclesPerScreen = 3
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (!shadersValid || viewW != width || viewH != height) {
            viewW = width
            viewH = height
            rebuildShaders(w, h)
        }

        val t = elapsedSec
        val policy = LivingEnvironmentAnimator.evaluateCachedMotionPolicy(context)

        // 1. Drifting diagonal sunlit veil / cloud-shadow sweep across the upper sky & canopy
        val beamShiftX = sin(t * 0.22f) * (w * 0.14f)
        shaderMatrix.setTranslate(beamShiftX, cos(t * 0.17f) * (h * 0.04f))
        sunBeamShader?.setLocalMatrix(shaderMatrix)
        sunBeamPaint.alpha = (180f + 55f * sin(t * 0.38f)).toInt().coerceIn(110, 245)
        canvas.drawRect(0f, 0f, w, h * 0.65f, sunBeamPaint)

        // 2. Parallax clouds moving smoothly RIGHT TO LEFT across upper sky (0%..38% height)
        val cloudLightCol = if (isLightTheme) Color.parseColor("#FFFDF7") else Color.parseColor("#CFE8E0")
        val cloudShadowCol = if (isLightTheme) Color.parseColor("#C5DFDF") else Color.parseColor("#4B7A73")
        val cloudRimCol = if (isLightTheme) Color.parseColor("#FFFFFF") else Color.parseColor("#E6F6EF")

        for (i in 0 until cloudCount) {
            val cw = cloudWidthDp[i] * density
            val ch = cloudHeightDp[i] * density
            val span = w + cw * 1.45f
            val distance = (cloudInitPhase[i] * span + t * cloudSpeedDp[i] * density) % span
            // Monotonically moves right -> left and re-enters seamlessly beyond right margin
            val xPos = (span - distance) - cw * 0.72f
            val yPos = (h * cloudYFrac[i]) + sin(t * 0.30f + i * 1.7f) * (3.5f * density)

            val opacityBreathe = 0.76f + 0.24f * ((sin(t * 0.42f + i * 1.3f) + 1f) * 0.5f)
            val baseA = (cloudBaseAlpha[i] * opacityBreathe).toInt().coerceIn(48, 175)

            cloudShadowPaint.color = cloudShadowCol
            cloudShadowPaint.alpha = (baseA * 0.55f).toInt()
            cloudLightPaint.color = cloudLightCol
            cloudLightPaint.alpha = baseA
            cloudRimPaint.color = cloudRimCol
            cloudRimPaint.alpha = (baseA * 0.85f).toInt()

            // Base under-cloud mist bank
            cloudRect.set(xPos, yPos + ch * 0.28f, xPos + cw, yPos + ch)
            canvas.drawRoundRect(cloudRect, ch * 0.45f, ch * 0.45f, cloudShadowPaint)

            // Primary left dome
            cloudRect.set(xPos + cw * 0.08f, yPos + ch * 0.06f, xPos + cw * 0.62f, yPos + ch * 0.86f)
            canvas.drawRoundRect(cloudRect, ch * 0.44f, ch * 0.44f, cloudLightPaint)

            // Sunlit upper puff
            cloudRect.set(xPos + cw * 0.30f, yPos, xPos + cw * 0.78f, yPos + ch * 0.78f)
            canvas.drawRoundRect(cloudRect, ch * 0.42f, ch * 0.42f, cloudRimPaint)

            // Trailing right wisp
            cloudRect.set(xPos + cw * 0.52f, yPos + ch * 0.16f, xPos + cw * 0.96f, yPos + ch * 0.90f)
            canvas.drawRoundRect(cloudRect, ch * 0.40f, ch * 0.40f, cloudLightPaint)
        }

        // 3. Multi-layered coastal lake / lagoon water surface (bottom 54%..100%)
        // Pan pre-built periodic wave paths horizontally with subtle vertical breath (0 Path rebuilds/frame).
        val shiftBack = -(((t * 14f * density) % w + w) % w)
        val shiftMid = -(((w - (t * 21f * density) % w) + w) % w)
        val shiftFront = -(((t * 29f * density) % w + w) % w)
        val bobBack = sin(t * 0.65f) * (2.2f * density)
        val bobMid = cos(t * 0.85f) * (2.8f * density)
        val bobFront = sin(t * 1.10f + 1.2f) * (3.2f * density)

        canvas.save()
        canvas.translate(shiftBack, bobBack)
        canvas.drawPath(waveBackPath, waveBackPaint)
        canvas.restore()

        crestMidPaint.color = if (isLightTheme) Color.parseColor("#E3FAFF") else Color.parseColor("#88E3F6")
        crestMidPaint.alpha = if (isLightTheme) 138 else 118
        canvas.save()
        canvas.translate(shiftMid, bobMid)
        canvas.drawPath(waveMidPath, waveMidPaint)
        canvas.drawPath(crestMidPath, crestMidPaint)
        canvas.restore()

        crestFrontPaint.color = if (isLightTheme) Color.parseColor("#F5FDFF") else Color.parseColor("#ACEEFF")
        crestFrontPaint.alpha = if (isLightTheme) 168 else 142
        canvas.save()
        canvas.translate(shiftFront, bobFront)
        canvas.drawPath(waveFrontPath, waveFrontPaint)
        canvas.drawPath(crestFrontPath, crestFrontPaint)
        canvas.restore()

        // 4. Shimmering animated sunlight / moonlight reflections across water surface
        val reflBaseCol = if (isLightTheme) Color.parseColor("#FFF8DC") else Color.parseColor("#90E6D8")
        reflectionPaint.color = reflBaseCol
        for (i in 0 until reflectionCount) {
            val swayX = sin(t * (0.95f + (i % 3) * 0.28f) + i * 1.35f) * (18f * density)
            val shimmer = 0.35f + 0.65f * ((sin(t * 1.45f + i * 0.9f) + 1f) * 0.5f)
            val rx = reflXFrac[i] * w + swayX
            val ry = reflYFrac[i] * h + cos(t * 0.8f + i) * (2.2f * density)
            val rw = reflWidthDp[i] * density * (0.85f + 0.30f * shimmer)
            val rh = 3.2f * density
            reflectionPaint.alpha = (shimmer * (if (isLightTheme) 115f else 92f)).toInt().coerceIn(22, 130)
            reflectRect.set(rx - rw * 0.5f, ry - rh * 0.5f, rx + rw * 0.5f, ry + rh * 0.5f)
            canvas.drawRoundRect(reflectRect, rh * 0.5f, rh * 0.5f, reflectionPaint)
        }

        val waterTopMid = h * 0.59f

        // 5. Upward rising bubbles / translucent water glints inside water body
        val waterDepthSpan = (h - waterTopMid).coerceAtLeast(24f)
        bubblePaint.color = if (isLightTheme) Color.parseColor("#E8FBFF") else Color.parseColor("#B5F2FF")
        bubbleRimPaint.color = Color.WHITE
        for (i in 0 until bubbleCount) {
            val progress = (bubbleInitY[i] + t * bubbleRiseRate[i]) % 1.0f
            val by = h - (waterDepthSpan * (0.06f + 0.86f * progress))
            if (by > waterTopMid + 6f * density) {
                val bx = (bubbleXFrac[i] * w) + sin(t * 1.9f + i * 1.3f) * (5.5f * density)
                val r = bubbleRadiusDp[i] * density
                val a = ((1f - progress) * 145f).toInt().coerceIn(24, 150)
                bubblePaint.alpha = a
                bubbleRimPaint.alpha = (a + 35).coerceAtMost(195)
                canvas.drawCircle(bx, by, r, bubblePaint)
                canvas.drawCircle(bx, by, r, bubbleRimPaint)
            }
        }

        // 6. Gentle corner swaying botanical palm fronds (secondary motion, outer borders only)
        drawSwayingCornerLeaf(canvas, w - 2f * density, 14f * density, 92f, 142f, 0.2f, t, highlight = true)
        drawSwayingCornerLeaf(canvas, w - 2f * density, 54f * density, 74f, 162f, 1.5f, t, highlight = false)
        drawSwayingCornerLeaf(canvas, 2f * density, h * 0.44f, 68f, -18f, 2.6f, t, highlight = false)

        // 7. Restrained floating atmospheric motes (scaled cleanly by MotionPolicy)
        val drawLimit = (policy.maxParticleCount - 2).coerceIn(0, particleCount)
        val moteColor = if (isLightTheme) Color.parseColor("#FFF2B8") else currentLighting.particleGold
        particlePaint.color = moteColor
        for (i in 0 until drawLimit) {
            val pyFrac = (particleYFrac[i] - (t * particleSpeed[i]) % 1f + 1f) % 1f
            val px = (particleXFrac[i] * w) + sin(t * 0.72f + i * 1.8f) * (10f * density)
            val py = pyFrac * h
            val twinkle = 0.25f + 0.75f * ((sin(t * 1.15f + i * 2.0f) + 1f) * 0.5f)
            particlePaint.alpha = (twinkle * 95f).toInt().coerceIn(14, 105)
            canvas.drawCircle(px, py, particleRadiusDp[i] * density, particlePaint)
        }
    }

    private fun drawSwayingCornerLeaf(
        canvas: Canvas,
        anchorX: Float,
        anchorY: Float,
        lengthDp: Float,
        baseAngleDeg: Float,
        phaseOffset: Float,
        timeSec: Float,
        highlight: Boolean
    ) {
        val len = lengthDp * density
        val width = len * 0.30f
        val sway = sin(timeSec * 0.78f + phaseOffset) * 3.8f +
            cos(timeSec * 0.43f + phaseOffset) * 1.6f

        canvas.save()
        canvas.translate(anchorX, anchorY)
        canvas.rotate(baseAngleDeg + sway)

        leafPath.reset()
        leafPath.moveTo(0f, 0f)
        leafPath.cubicTo(len * 0.26f, -width, len * 0.74f, -width * 0.72f, len, 0f)
        leafPath.cubicTo(len * 0.74f, width * 0.72f, len * 0.26f, width, 0f, 0f)
        leafPath.close()

        leafBodyPaint.color = if (highlight) currentLighting.leafHighlight else currentLighting.leafDeep
        leafBodyPaint.alpha = if (isLightTheme) 96 else 112
        canvas.drawPath(leafPath, leafBodyPaint)

        veinPath.reset()
        veinPath.moveTo(0f, 0f)
        veinPath.lineTo(len * 0.88f, 0f)
        leafVeinPaint.color = currentLighting.sunlightGlow
        leafVeinPaint.alpha = 52
        canvas.drawPath(veinPath, leafVeinPaint)

        canvas.restore()
    }

    private fun buildPeriodicWavePath(
        outPath: Path,
        crestOut: Path?,
        screenWidth: Float,
        height: Float,
        baselineY: Float,
        amplitude: Float,
        cyclesPerScreen: Int
    ) {
        outPath.reset()
        crestOut?.reset()
        val totalW = screenWidth * 2f
        val steps = 48
        val dx = totalW / steps.toFloat()
        val twoPi = (2.0 * PI).toFloat()

        for (i in 0..steps) {
            val x = i * dx
            val screenX = x / screenWidth
            val y = baselineY +
                sin(screenX * twoPi * cyclesPerScreen) * amplitude +
                cos(screenX * twoPi * 1f - 0.8f) * (amplitude * 0.36f)
            if (i == 0) {
                outPath.moveTo(x, y)
                crestOut?.moveTo(x, y)
            } else {
                outPath.lineTo(x, y)
                crestOut?.lineTo(x, y)
            }
        }
        outPath.lineTo(totalW, height)
        outPath.lineTo(0f, height)
        outPath.close()
    }
}
