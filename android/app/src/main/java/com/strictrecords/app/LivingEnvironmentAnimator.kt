@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.animation.LinearInterpolator
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos

/**
 * Core motion, battery-awareness, Reduce Motion compliance, and time-of-day
 * atmospheric lighting engine for StrictRecords' living nature interface.
 *
 * - Strictly runs only while subscribed Views are visible and attached.
 * - Never runs background services or continuous image processing.
 * - Respects Android's ANIMATOR_DURATION_SCALE / ValueAnimator.areAnimatorsEnabled()
 *   and PowerManager battery-saver mode.
 */
object LivingEnvironmentAnimator {

    enum class TimeOfDayPhase(val label: String) {
        MORNING("Morning Daylight"),
        AFTERNOON("Bright Coastal Day"),
        EVENING("Warm Sunset Glow"),
        NIGHT("Night Forest Canopy")
    }

    data class AtmosphericLighting(
        val phase: TimeOfDayPhase,
        val skyTintTop: Int,
        val skyTintBottom: Int,
        val sunlightGlow: Int,
        val cloudLight: Int,
        val cloudShadow: Int,
        val leafHighlight: Int,
        val leafDeep: Int,
        val particleGold: Int,
        val particleDew: Int,
        val ambientIntensity: Float
    )

    data class MotionPolicy(
        val reduceMotion: Boolean,
        val batterySaver: Boolean,
        val powerSuspended: Boolean,
        val motionScale: Float,
        val maxParticleCount: Int,
        val frameIntervalMs: Long
    ) {
        val isAmbientEnabled: Boolean get() = !reduceMotion && !batterySaver && !powerSuspended && motionScale > 0f
    }

    private data class PhaseAnchor(
        val phase: TimeOfDayPhase,
        val minuteOfDay: Int,
        val skyTop: Int,
        val skyBottom: Int,
        val sunGlow: Int,
        val cloudLight: Int,
        val cloudShadow: Int,
        val leafLight: Int,
        val leafDeep: Int,
        val particleGold: Int,
        val particleDew: Int,
        val intensity: Float
    )

    private val ANCHORS = listOf(
        // 02:00 Deep Forest Night
        PhaseAnchor(
            phase = TimeOfDayPhase.NIGHT,
            minuteOfDay = 2 * 60,
            skyTop = Color.parseColor("#04120D"),
            skyBottom = Color.parseColor("#0A2118"),
            sunGlow = Color.parseColor("#2E6D58"),
            cloudLight = Color.parseColor("#2A4A3E"),
            cloudShadow = Color.parseColor("#0E231B"),
            leafLight = Color.parseColor("#1E543D"),
            leafDeep = Color.parseColor("#081E15"),
            particleGold = Color.parseColor("#C7B476"),
            particleDew = Color.parseColor("#6AC6DA"),
            intensity = 0.24f
        ),
        // 07:30 Soft Morning Daylight
        PhaseAnchor(
            phase = TimeOfDayPhase.MORNING,
            minuteOfDay = 7 * 60 + 30,
            skyTop = Color.parseColor("#113428"),
            skyBottom = Color.parseColor("#1A4A3A"),
            sunGlow = Color.parseColor("#F2D99B"),
            cloudLight = Color.parseColor("#CBE8D8"),
            cloudShadow = Color.parseColor("#548673"),
            leafLight = Color.parseColor("#47A66E"),
            leafDeep = Color.parseColor("#133B2A"),
            particleGold = Color.parseColor("#F5DF9D"),
            particleDew = Color.parseColor("#79D4FA"),
            intensity = 0.34f
        ),
        // 13:30 Brighter Natural Afternoon Lighting
        PhaseAnchor(
            phase = TimeOfDayPhase.AFTERNOON,
            minuteOfDay = 13 * 60 + 30,
            skyTop = Color.parseColor("#103B2F"),
            skyBottom = Color.parseColor("#174C3F"),
            sunGlow = Color.parseColor("#D8F7E3"),
            cloudLight = Color.parseColor("#DCF3EB"),
            cloudShadow = Color.parseColor("#488878"),
            leafLight = Color.parseColor("#4CC47B"),
            leafDeep = Color.parseColor("#144530"),
            particleGold = Color.parseColor("#BEEFB8"),
            particleDew = Color.parseColor("#6CD0FF"),
            intensity = 0.38f
        ),
        // 18:15 Warm Sunset Evening Tones
        PhaseAnchor(
            phase = TimeOfDayPhase.EVENING,
            minuteOfDay = 18 * 60 + 15,
            skyTop = Color.parseColor("#172C22"),
            skyBottom = Color.parseColor("#243326"),
            sunGlow = Color.parseColor("#F2B879"),
            cloudLight = Color.parseColor("#E8BA8A"),
            cloudShadow = Color.parseColor("#4F5243"),
            leafLight = Color.parseColor("#58965A"),
            leafDeep = Color.parseColor("#122B1F"),
            particleGold = Color.parseColor("#F5C784"),
            particleDew = Color.parseColor("#7DC7E0"),
            intensity = 0.36f
        ),
        // 21:30 Night Transition
        PhaseAnchor(
            phase = TimeOfDayPhase.NIGHT,
            minuteOfDay = 21 * 60 + 30,
            skyTop = Color.parseColor("#05140E"),
            skyBottom = Color.parseColor("#0C251C"),
            sunGlow = Color.parseColor("#35745F"),
            cloudLight = Color.parseColor("#315346"),
            cloudShadow = Color.parseColor("#10261D"),
            leafLight = Color.parseColor("#235D43"),
            leafDeep = Color.parseColor("#092117"),
            particleGold = Color.parseColor("#D4B56B"),
            particleDew = Color.parseColor("#62BDD4"),
            intensity = 0.26f
        )
    )

    @Volatile
    private var testAnimatorScaleOverride: Float? = null

    @Volatile
    private var cachedPolicy: MotionPolicy? = null
    @Volatile
    private var cachedPolicyAtMs: Long = 0L
    @Volatile
    private var cachedPolicyScaleKey: Float? = null
    private const val POLICY_CACHE_TTL_MS = 1200L
    private const val IDLE_AMBIENT_TIMEOUT_MS = 3_500L

    @Volatile
    private var lastUserInteractionUptimeMs: Long = 0L

    private val mainHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()

    init {
        runCatching {
            ResourceAwareTaskCoordinator.registerThermalListener("living_env_animator") { level ->
                invalidatePolicyCache()
                if (level != ResourceAwareTaskCoordinator.ThermalPressureLevel.NORMAL) {
                    postStopTicker()
                }
            }
            ResourceAwareTaskCoordinator.registerMemoryTrimListener("living_env_animator") { level ->
                invalidatePolicyCache()
                if (level == ResourceAwareTaskCoordinator.MemoryPressureLevel.LOW ||
                    level == ResourceAwareTaskCoordinator.MemoryPressureLevel.CRITICAL
                ) {
                    postStopTicker()
                }
            }
        }
    }

    private fun postStopTicker() {
        val h = mainHandler
        if (h != null) {
            h.post { sharedAmbientTicker.stop() }
        } else {
            sharedAmbientTicker.stop()
        }
    }

    fun notifyUserInteraction(context: Context? = null) {
        val now = runCatching { SystemClock.uptimeMillis() }.getOrDefault(0L)
        val prev = lastUserInteractionUptimeMs
        lastUserInteractionUptimeMs = now
        if (context != null && (now - prev > 500L || !sharedAmbientTicker.isRunning())) {
            sharedAmbientTicker.resumeOnInteractionIfEligible(context)
        }
    }

    fun setTestAnimatorScaleOverride(scale: Float?) {
        testAnimatorScaleOverride = scale
        invalidatePolicyCache()
    }

    fun invalidatePolicyCache() {
        cachedPolicy = null
        cachedPolicyAtMs = 0L
        cachedPolicyScaleKey = null
    }

    fun phaseForHour(hour24: Int, minute: Int = 0): TimeOfDayPhase {
        val totalMinutes = (hour24.coerceIn(0, 23) * 60) + minute.coerceIn(0, 59)
        return when {
            totalMinutes in (6 * 60)..(11 * 60 + 59) -> TimeOfDayPhase.MORNING
            totalMinutes in (12 * 60)..(16 * 60 + 59) -> TimeOfDayPhase.AFTERNOON
            totalMinutes in (17 * 60)..(20 * 60 + 29) -> TimeOfDayPhase.EVENING
            else -> TimeOfDayPhase.NIGHT
        }
    }

    fun resolveLightingForLocalTime(
        hour24: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        minute: Int = Calendar.getInstance().get(Calendar.MINUTE)
    ): AtmosphericLighting {
        val minuteOfDay = (hour24.coerceIn(0, 23) * 60) + minute.coerceIn(0, 59)
        val phase = phaseForHour(hour24, minute)

        // Wrap-around interpolation across the 24h cycle for gradual transitions
        var prev = ANCHORS.last()
        var next = ANCHORS.first()
        var span = (next.minuteOfDay + 24 * 60) - prev.minuteOfDay
        var elapsed = if (minuteOfDay >= prev.minuteOfDay) {
            minuteOfDay - prev.minuteOfDay
        } else {
            minuteOfDay + 24 * 60 - prev.minuteOfDay
        }

        for (i in 0 until ANCHORS.size - 1) {
            val a = ANCHORS[i]
            val b = ANCHORS[i + 1]
            if (minuteOfDay in a.minuteOfDay..b.minuteOfDay) {
                prev = a
                next = b
                span = (b.minuteOfDay - a.minuteOfDay).coerceAtLeast(1)
                elapsed = minuteOfDay - a.minuteOfDay
                break
            }
        }

        val linearT = (elapsed.toFloat() / span.toFloat()).coerceIn(0f, 1f)
        // Cosine ease so boundary transitions stay ultra-gradual
        val t = ((1f - cos(linearT * PI.toFloat())) * 0.5f).coerceIn(0f, 1f)

        return AtmosphericLighting(
            phase = phase,
            skyTintTop = lerpColor(prev.skyTop, next.skyTop, t),
            skyTintBottom = lerpColor(prev.skyBottom, next.skyBottom, t),
            sunlightGlow = lerpColor(prev.sunGlow, next.sunGlow, t),
            cloudLight = lerpColor(prev.cloudLight, next.cloudLight, t),
            cloudShadow = lerpColor(prev.cloudShadow, next.cloudShadow, t),
            leafHighlight = lerpColor(prev.leafLight, next.leafLight, t),
            leafDeep = lerpColor(prev.leafDeep, next.leafDeep, t),
            particleGold = lerpColor(prev.particleGold, next.particleGold, t),
            particleDew = lerpColor(prev.particleDew, next.particleDew, t),
            ambientIntensity = prev.intensity + (next.intensity - prev.intensity) * t
        )
    }

    fun evaluateCachedMotionPolicy(context: Context): MotionPolicy {
        val nowMs = android.os.SystemClock.uptimeMillis()
        val existing = cachedPolicy
        val scaleOverride = testAnimatorScaleOverride
        if (existing != null &&
            cachedPolicyScaleKey == scaleOverride &&
            (nowMs - cachedPolicyAtMs) in 0L..POLICY_CACHE_TTL_MS
        ) {
            return existing
        }
        return evaluateMotionPolicy(context)
    }

    fun evaluateMotionPolicy(context: Context): MotionPolicy {
        val scaleOverride = testAnimatorScaleOverride
        val animScale = scaleOverride ?: runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        val systemAnimatorsEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(true)
        } else {
            true
        }
        val reduceMotion = animScale <= 0f || !systemAnimatorsEnabled

        val pm = runCatching { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }.getOrNull()
        val batterySaver = pm?.isPowerSaveMode == true
        val thermalElevated = runCatching {
            ResourceAwareTaskCoordinator.currentThermalPressure() != ResourceAwareTaskCoordinator.ThermalPressureLevel.NORMAL
        }.getOrDefault(false)
        val memoryConstrained = runCatching {
            ResourceAwareTaskCoordinator.currentMemoryPressure() >= ResourceAwareTaskCoordinator.MemoryPressureLevel.LOW
        }.getOrDefault(false)
        val lockedOrIdle = runCatching {
            ResourceAwareTaskCoordinator.isDeviceScreenLockedOrIdle()
        }.getOrDefault(false)
        val powerSuspended = runCatching { StrictRecordsPowerManager.isSuspended(context) }.getOrDefault(false) ||
            thermalElevated || memoryConstrained || lockedOrIdle

        val resolved = when {
            reduceMotion || powerSuspended -> MotionPolicy(
                reduceMotion = reduceMotion,
                batterySaver = batterySaver,
                powerSuspended = powerSuspended,
                motionScale = 0f,
                maxParticleCount = 0,
                frameIntervalMs = 0L
            )
            batterySaver -> MotionPolicy(
                reduceMotion = false,
                batterySaver = true,
                powerSuspended = false,
                motionScale = 0f,
                maxParticleCount = 0,
                frameIntervalMs = 0L
            )
            else -> MotionPolicy(
                reduceMotion = false,
                batterySaver = false,
                powerSuspended = false,
                motionScale = 1f,
                maxParticleCount = 12,
                frameIntervalMs = 33L // Smooth ~30 fps ambient cadence avoids HWUI saturation
            )
        }
        cachedPolicy = resolved
        cachedPolicyAtMs = android.os.SystemClock.uptimeMillis()
        cachedPolicyScaleKey = scaleOverride
        return resolved
    }

    fun effectiveDuration(context: Context, normalDurationMs: Long): Long {
        val policy = evaluateMotionPolicy(context)
        return when {
            policy.reduceMotion -> 0L
            policy.batterySaver -> (normalDurationMs * 0.70f).toLong().coerceAtLeast(110L)
            else -> normalDurationMs
        }
    }

    fun lerpColor(startColor: Int, endColor: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val a = (Color.alpha(startColor) + (Color.alpha(endColor) - Color.alpha(startColor)) * t).toInt()
        val r = (Color.red(startColor) + (Color.red(endColor) - Color.red(startColor)) * t).toInt()
        val g = (Color.green(startColor) + (Color.green(endColor) - Color.green(startColor)) * t).toInt()
        val b = (Color.blue(startColor) + (Color.blue(endColor) - Color.blue(startColor)) * t).toInt()
        return Color.argb(a, r, g, b)
    }

    fun withAlpha(color: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    /**
     * Shared vsync-aligned clock driving ambient water waves, clouds, leaf sway, and firefly particles.
     * Automatically starts when the first visible canvas subscribes and stops immediately when all detach
     * or become invisible — ensuring zero CPU/GPU wakeups off-screen or during camera capture.
     */
    class AmbientTicker {
        interface Listener {
            fun onAmbientTick(elapsedSec: Float, deltaSec: Float)
        }

        private val subscribers = linkedSetOf<Listener>()
        private var animator: ValueAnimator? = null
        private var lastContext: Context? = null
        private var accumulatedSec: Float = 0f
        private var lastTickMs: Long = 0L
        private var lastDrawMs: Long = 0L
        private var minIntervalMs: Long = 16L
        private var totalTicksEmitted: Long = 0L
        private var measuredFps: Float = 0f

        fun subscribe(context: Context, listener: Listener) {
            lastContext = context.applicationContext ?: context
            lastUserInteractionUptimeMs = runCatching { SystemClock.uptimeMillis() }.getOrDefault(0L)
            val policy = evaluateMotionPolicy(context)
            subscribers.add(listener)
            if (!policy.isAmbientEnabled) {
                stop()
                return
            }
            minIntervalMs = policy.frameIntervalMs.coerceAtLeast(16L)
            startIfNeeded()
        }

        fun unsubscribe(listener: Listener) {
            subscribers.remove(listener)
            if (subscribers.isEmpty()) {
                stop()
            }
        }

        fun refreshPolicy(context: Context) {
            lastContext = context.applicationContext ?: context
            invalidatePolicyCache()
            val policy = evaluateMotionPolicy(context)
            if (!policy.isAmbientEnabled || subscribers.isEmpty()) {
                stop()
            } else {
                minIntervalMs = policy.frameIntervalMs.coerceAtLeast(16L)
                startIfNeeded()
            }
        }

        fun resumeOnInteractionIfEligible(context: Context) {
            lastContext = context.applicationContext ?: context
            if (subscribers.isEmpty() || animator != null) return
            val policy = evaluateCachedMotionPolicy(context)
            if (policy.isAmbientEnabled) {
                minIntervalMs = policy.frameIntervalMs.coerceAtLeast(16L)
                startIfNeeded()
            }
        }

        private fun startIfNeeded() {
            if (animator != null || subscribers.isEmpty()) return
            val ctx = lastContext
            if (ctx != null && !evaluateCachedMotionPolicy(ctx).isAmbientEnabled) {
                stop()
                return
            }
            val nowUptime = android.os.SystemClock.uptimeMillis()
            lastTickMs = nowUptime
            lastDrawMs = 0L
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 10_000L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                interpolator = LinearInterpolator()
                addUpdateListener {
                    if (subscribers.isEmpty()) {
                        stop()
                        return@addUpdateListener
                    }
                    val activeCtx = lastContext
                    if (activeCtx != null && !evaluateCachedMotionPolicy(activeCtx).isAmbientEnabled) {
                        stop()
                        return@addUpdateListener
                    }
                    val now = android.os.SystemClock.uptimeMillis()
                    if (lastUserInteractionUptimeMs > 0L && (now - lastUserInteractionUptimeMs) > IDLE_AMBIENT_TIMEOUT_MS) {
                        stop()
                        return@addUpdateListener
                    }
                    if (lastDrawMs != 0L && (now - lastDrawMs) < (minIntervalMs - 1L)) {
                        return@addUpdateListener
                    }
                    val elapsedMs = (now - lastTickMs).coerceIn(1L, 120L)
                    val rawDt = elapsedMs / 1000f
                    lastTickMs = now
                    lastDrawMs = now
                    accumulatedSec += rawDt
                    totalTicksEmitted++
                    measuredFps = (1000f / elapsedMs.toFloat()).coerceIn(1f, 120f)
                    val snapshot = subscribers.toList()
                    snapshot.forEach { it.onAmbientTick(accumulatedSec, rawDt) }
                }
                start()
            }
        }

        fun stop() {
            animator?.cancel()
            animator = null
        }

        fun resetForTest() {
            stop()
            accumulatedSec = 0f
            totalTicksEmitted = 0L
            measuredFps = 0f
        }

        fun activeSubscriberCount(): Int = subscribers.size
        fun isRunning(): Boolean = animator?.isRunning == true
        fun currentElapsedSec(): Float = accumulatedSec
        fun totalTicks(): Long = totalTicksEmitted
        fun estimatedFps(): Float = measuredFps
    }

    val sharedAmbientTicker = AmbientTicker()
}
