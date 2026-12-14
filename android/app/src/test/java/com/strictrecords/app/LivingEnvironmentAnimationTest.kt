package com.strictrecords.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Automated verification of StrictRecords Natural Motion & Living Environment Animation System:
 * - Time-of-day atmospheric lighting transitions (Morning, Afternoon, Evening, Night)
 * - Reduce Motion & Battery Saver compliance + lifecycle auto-pause
 * - Backend-verified-only water surface fill & confirmation pulse
 * - Atmospheric clouds/leaves/particles backdrop (strictly behind content, <=12 particles)
 * - Activity ring & Mi Fitness / Sweatcoin sync + warning animations
 * - Samsung Galaxy A55 (384x832dp portrait & landscape) layout, measure, and Canvas draw verification
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LivingEnvironmentAnimationTest {

    private lateinit var activity: Activity
    private lateinit var db: StrictRecordsLocalDb

    @Before
    fun setUp() {
        LivingEnvironmentAnimator.setTestAnimatorScaleOverride(1f)
        LivingEnvironmentAnimator.sharedAmbientTicker.resetForTest()
        activity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        db = StrictRecordsLocalDb.getInstance(activity)
        HydrationManager.clearDraft(activity)
    }

    @After
    fun tearDown() {
        LivingEnvironmentAnimator.setTestAnimatorScaleOverride(null)
        LivingEnvironmentAnimator.sharedAmbientTicker.resetForTest()
    }

    @Test
    fun `time of day lighting adapts smoothly across morning afternoon evening and night`() {
        val morning = LivingEnvironmentAnimator.resolveLightingForLocalTime(8, 0)
        val afternoon = LivingEnvironmentAnimator.resolveLightingForLocalTime(14, 0)
        val evening = LivingEnvironmentAnimator.resolveLightingForLocalTime(18, 30)
        val night = LivingEnvironmentAnimator.resolveLightingForLocalTime(23, 30)

        assertEquals(LivingEnvironmentAnimator.TimeOfDayPhase.MORNING, morning.phase)
        assertEquals(LivingEnvironmentAnimator.TimeOfDayPhase.AFTERNOON, afternoon.phase)
        assertEquals(LivingEnvironmentAnimator.TimeOfDayPhase.EVENING, evening.phase)
        assertEquals(LivingEnvironmentAnimator.TimeOfDayPhase.NIGHT, night.phase)

        assertNotEquals(morning.sunlightGlow, night.sunlightGlow)
        assertNotEquals(evening.cloudLight, afternoon.cloudLight)
        assertTrue(afternoon.ambientIntensity > night.ambientIntensity)
    }

    @Test
    fun `reduce motion and battery saver strictly cap particles and durations`() {
        val normalPolicy = LivingEnvironmentAnimator.evaluateMotionPolicy(activity)
        assertTrue(normalPolicy.isAmbientEnabled)
        assertEquals(12, normalPolicy.maxParticleCount)
        assertTrue(LivingEnvironmentAnimator.effectiveDuration(activity, 240L) == 240L)

        // Enable Battery Saver
        val pm = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
        Shadows.shadowOf(pm).setIsPowerSaveMode(true)
        LivingEnvironmentAnimator.invalidatePolicyCache()
        val saverPolicy = LivingEnvironmentAnimator.evaluateMotionPolicy(activity)
        assertTrue(saverPolicy.batterySaver)
        assertEquals(6, saverPolicy.maxParticleCount)
        assertTrue(saverPolicy.motionScale < normalPolicy.motionScale)

        // Enable Android Reduce Motion
        LivingEnvironmentAnimator.setTestAnimatorScaleOverride(0f)
        val reducePolicy = LivingEnvironmentAnimator.evaluateMotionPolicy(activity)
        assertTrue(reducePolicy.reduceMotion)
        assertFalse(reducePolicy.isAmbientEnabled)
        assertEquals(0, reducePolicy.maxParticleCount)
        assertEquals(0L, LivingEnvironmentAnimator.effectiveDuration(activity, 240L))
    }

    @Test
    fun `ambient canvas views and tropical backdrop pause ticker cleanly on invisible pause or detach`() {
        val visibleActivity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val container = FrameLayout(visibleActivity)
        visibleActivity.setContentView(container)
        val tropicalBackdrop = TropicalDesignComponents.TropicalBackdropView(
            visibleActivity,
            EverydayTropicalTheme.TropicalScene.DIET_HEALTH
        )
        val backdrop = LivingAtmosphereBackdropView(visibleActivity)
        val waterView = LivingWaterSurfaceView(visibleActivity)
        container.addView(tropicalBackdrop)
        container.addView(backdrop)
        container.addView(waterView)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(
            "Attached ambient canvases + scenic backdrop must register with AmbientTicker",
            LivingEnvironmentAnimator.sharedAmbientTicker.activeSubscriberCount() >= 3
        )

        // Activity pause hook stops TropicalBackdropView subscriber immediately
        tropicalBackdrop.onHostPause()
        assertEquals(2, LivingEnvironmentAnimator.sharedAmbientTicker.activeSubscriberCount())
        tropicalBackdrop.onHostResume()
        assertEquals(3, LivingEnvironmentAnimator.sharedAmbientTicker.activeSubscriberCount())

        // Hiding view visibility must unsubscribe immediately
        tropicalBackdrop.visibility = View.GONE
        backdrop.visibility = View.GONE
        waterView.visibility = View.GONE
        assertEquals(0, LivingEnvironmentAnimator.sharedAmbientTicker.activeSubscriberCount())

        // Restoring view visibility re-subscribes
        tropicalBackdrop.visibility = View.VISIBLE
        backdrop.visibility = View.VISIBLE
        waterView.visibility = View.VISIBLE
        assertEquals(3, LivingEnvironmentAnimator.sharedAmbientTicker.activeSubscriberCount())

        // Covering window (e.g. launching camera) must pause ambient motion cleanly
        container.dispatchWindowVisibilityChanged(View.GONE)
        assertEquals(0, LivingEnvironmentAnimator.sharedAmbientTicker.activeSubscriberCount())

        container.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertEquals(3, LivingEnvironmentAnimator.sharedAmbientTicker.activeSubscriberCount())

        // Detaching cleans up completely
        container.removeAllViews()
        assertEquals(0, LivingEnvironmentAnimator.sharedAmbientTicker.activeSubscriberCount())
    }

    @Test
    fun `tropical backdrop renders visible multi-second displacement in both cloud sky and water regions across 0s to 10s`() {
        val backdrop = TropicalDesignComponents.TropicalBackdropView(
            activity,
            EverydayTropicalTheme.TropicalScene.HOME_DASHBOARD
        )
        assertFalse(backdrop.livingScenicOverlay.isClickable)
        assertFalse(backdrop.livingScenicOverlay.isFocusable)

        val w = 720
        val h = 1280
        val sampleTimes = listOf(0f, 2f, 4f, 6f, 8f, 10f)
        val frames = sampleTimes.map { tSec ->
            backdrop.livingScenicOverlay.setElapsedTimeForTest(tSec)
            renderToBitmap(backdrop, w, h)
        }

        try {
            val base = frames[0]
            val skyTop = 0
            val skyBottom = (h * 0.36f).toInt()
            val waterTop = (h * 0.56f).toInt()
            val waterBottom = h

            for (idx in 1 until frames.size) {
                val skyDiff = regionDiffFraction(base, frames[idx], 0, skyTop, w, skyBottom)
                val waterDiff = regionDiffFraction(base, frames[idx], 0, waterTop, w, waterBottom)
                val stepSkyDiff = regionDiffFraction(frames[idx - 1], frames[idx], 0, skyTop, w, skyBottom)
                val stepWaterDiff = regionDiffFraction(frames[idx - 1], frames[idx], 0, waterTop, w, waterBottom)

                assertTrue(
                    "Expected visible cloud pixel motion at t=${sampleTimes[idx]}s vs 0s (diff=$skyDiff)",
                    skyDiff > 0.02f
                )
                assertTrue(
                    "Expected visible water wave pixel motion at t=${sampleTimes[idx]}s vs 0s (diff=$waterDiff)",
                    waterDiff > 0.04f
                )
                assertTrue(
                    "Expected continuous 2s step motion in clouds (${sampleTimes[idx - 1]}s->${sampleTimes[idx]}s diff=$stepSkyDiff)",
                    stepSkyDiff > 0.02f
                )
                assertTrue(
                    "Expected continuous 2s step motion in water (${sampleTimes[idx - 1]}s->${sampleTimes[idx]}s diff=$stepWaterDiff)",
                    stepWaterDiff > 0.04f
                )
            }
        } finally {
            frames.forEach { it.recycle() }
        }
    }

    @Test
    fun `animated backdrop stays behind foreground cards without altering foreground pixel sharpness`() {
        val root = FrameLayout(activity)
        val backdrop = TropicalDesignComponents.TropicalBackdropView(
            activity,
            EverydayTropicalTheme.TropicalScene.DIET_HEALTH
        )
        val card = android.widget.LinearLayout(activity).apply {
            setBackgroundColor(android.graphics.Color.parseColor("#FF102B20"))
            layoutParams = FrameLayout.LayoutParams(500, 320).apply {
                leftMargin = 100
                topMargin = 380
            }
        }
        root.addView(backdrop, FrameLayout.LayoutParams(720, 1280))
        root.addView(card)
        assertTrue(root.indexOfChild(backdrop) < root.indexOfChild(card))

        backdrop.livingScenicOverlay.setSceneMode(EverydayTropicalTheme.TropicalScene.DIET_HEALTH, light = false)
        backdrop.livingScenicOverlay.setElapsedTimeForTest(0f)
        val frame0 = renderToBitmap(root, 720, 1280)
        backdrop.livingScenicOverlay.setElapsedTimeForTest(4f)
        val frame4 = renderToBitmap(root, 720, 1280)

        try {
            val topSkyDiff = regionDiffFraction(frame0, frame4, 0, 0, 720, 320)
            val waterDiff = regionDiffFraction(frame0, frame4, 0, 760, 720, 1280)
            val cardInteriorDiff = regionDiffFraction(frame0, frame4, 140, 420, 560, 660)
            assertTrue("Tropical Monsoon sky above card must animate (diff=$topSkyDiff)", topSkyDiff > 0.02f)
            assertTrue("Tropical Monsoon water below card must animate (diff=$waterDiff)", waterDiff > 0.04f)
            assertEquals("Opaque foreground card pixels must never be covered by animation", 0f, cardInteriorDiff, 0.0001f)
        } finally {
            frame0.recycle()
            frame4.recycle()
        }
    }

    @Test
    fun `water surface reflects strictly backend verified progress and animates ripples even at 0 of 15 glasses`() {
        // Capture unverified draft photo — must NOT increase verified water level
        val draftFile = File(activity.cacheDir, "draft_before.jpg").apply { writeBytes("img".toByteArray()) }
        HydrationManager.saveDraftPhoto(activity, "BEFORE", "slot_1", draftFile.absolutePath, "abc123", "2026-12-04T09:00:00Z")

        val waterView = LivingWaterSurfaceView(activity)
        waterView.setWaterProgress(completed = 0, target = 15, animate = false, triggerVerifiedConfirmation = false)
        assertEquals(0f, waterView.getTargetFraction(), 0.001f)
        assertEquals(0, waterView.getCompletedGlasses())

        // Verify calm water waves animate smoothly at 0/15 without fabricating fill
        waterView.setElapsedTimeForTest(0f)
        val empty0 = renderToBitmap(waterView, 980, 280)
        waterView.setElapsedTimeForTest(2f)
        val empty2 = renderToBitmap(waterView, 980, 280)
        try {
            val rippleDiff = regionDiffFraction(empty0, empty2, 0, 200, 980, 280)
            assertTrue("Calm baseline water ripples must animate at 0/15 (diff=$rippleDiff)", rippleDiff > 0.01f)
        } finally {
            empty0.recycle()
            empty2.recycle()
        }

        // Backend confirms 3 glasses -> target becomes 3/15
        waterView.setWaterProgress(completed = 3, target = 15, animate = true, triggerVerifiedConfirmation = true)
        assertEquals(3f / 15f, waterView.getTargetFraction(), 0.001f)
        assertEquals(3, waterView.getCompletedGlasses())

        waterView.onAmbientTick(1.2f, 0.016f)
        measureLayoutAndDraw(waterView, 980, 280)
    }

    @Test
    fun `backdrop clouds leaves particles and activity sync rings draw cleanly across states`() {
        val backdrop = LivingAtmosphereBackdropView(activity)
        assertFalse(backdrop.isClickable)
        assertFalse(backdrop.isFocusable)
        assertTrue(backdrop.activeParticleDrawLimit() <= 12)

        listOf(8, 13, 18, 23).forEach { hr ->
            backdrop.setTimeOverrideForTest(hr, 15)
            backdrop.onAmbientTick(hr * 2.5f, 0.016f)
            measureLayoutAndDraw(backdrop, 1000, 620)
        }

        val ring = LivingActivityRingView(activity)
        ring.setProgress(pct = 75, eligible = true, animate = false, previousPctOverride = 40)
        assertEquals(75, ring.getTargetPct())
        measureLayoutAndDraw(ring, 180, 180)

        val syncOrb = LivingSyncPulseIndicatorView(activity)
        LivingSyncPulseIndicatorView.SyncVisualState.values().forEach { st ->
            syncOrb.setSyncState(st, triggerFeedback = true)
            assertEquals(st, syncOrb.currentState())
            if (st == LivingSyncPulseIndicatorView.SyncVisualState.SYNCING) {
                syncOrb.onAmbientTick(0.8f, 0.016f)
            }
            measureLayoutAndDraw(syncOrb, 56, 56)
        }
    }

    @Test
    fun `diet and health dashboard renders full animation views cleanly for Samsung Galaxy A55 portrait and landscape`() {
        // Apply Samsung Galaxy A55 viewport profile (1080x2340 px ~ 384x832 dp @ ~2.8125x)
        val portraitConfig = Configuration(activity.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_PORTRAIT
            screenWidthDp = 384
            screenHeightDp = 832
        }
        val dm = activity.resources.displayMetrics.apply {
            density = 2.8125f
            scaledDensity = 2.8125f
            widthPixels = 1080
            heightPixels = 2340
        }
        @Suppress("DEPRECATION")
        activity.resources.updateConfiguration(portraitConfig, dm)

        val portraitRoot = DietAndHealthUi.createView(activity, db)
        assertNotNull(portraitRoot)
        assertEquals(0, countScrollViews(portraitRoot))
        assertTrue(findViewsOfType(portraitRoot, LivingAtmosphereBackdropView::class.java).isNotEmpty())
        assertTrue(findViewsOfType(portraitRoot, LivingWaterSurfaceView::class.java).isNotEmpty())
        assertTrue(findViewsOfType(portraitRoot, LivingActivityRingView::class.java).isNotEmpty())
        assertTrue(findViewsOfType(portraitRoot, LivingSyncPulseIndicatorView::class.java).size >= 2)

        measureLayoutAndDraw(portraitRoot, 1080, 2600)

        // Galaxy A55 landscape verification
        val landscapeConfig = Configuration(portraitConfig).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 832
            screenHeightDp = 384
        }
        @Suppress("DEPRECATION")
        activity.resources.updateConfiguration(landscapeConfig, dm)
        val landscapeRoot = DietAndHealthUi.createView(activity, db)
        assertEquals(0, countScrollViews(landscapeRoot))
        measureLayoutAndDraw(landscapeRoot, 2340, 2400)
    }

    // ── Helpers ──

    private fun renderToBitmap(view: View, widthPx: Int, heightPx: Int): Bitmap {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, widthPx, heightPx)
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        view.draw(canvas)
        return bmp
    }

    private fun regionDiffFraction(a: Bitmap, b: Bitmap, left: Int, top: Int, right: Int, bottom: Int): Float {
        var changed = 0
        var total = 0
        val step = 4
        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                total++
                if (a.getPixel(x, y) != b.getPixel(x, y)) {
                    changed++
                }
                x += step
            }
            y += step
        }
        return if (total > 0) changed.toFloat() / total.toFloat() else 0f
    }

    private fun measureLayoutAndDraw(view: View, widthPx: Int, heightPx: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.AT_MOST)
        )
        val measuredH = view.measuredHeight.coerceAtLeast(1)
        view.layout(0, 0, view.measuredWidth.coerceAtLeast(1), measuredH)
        val bmp = Bitmap.createBitmap(
            view.measuredWidth.coerceAtLeast(1),
            measuredH.coerceAtMost(3000),
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(bmp)
        view.draw(canvas)
        bmp.recycle()
    }

    private fun countScrollViews(v: View): Int {
        var count = if (v is ScrollView) 1 else 0
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) count += countScrollViews(v.getChildAt(i))
        }
        return count
    }

    private fun <T : View> findViewsOfType(root: View, clazz: Class<T>): List<T> {
        val result = mutableListOf<T>()
        if (clazz.isInstance(root)) result.add(clazz.cast(root)!!)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                result.addAll(findViewsOfType(root.getChildAt(i), clazz))
            }
        }
        return result
    }
}
