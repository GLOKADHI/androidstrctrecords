package com.strictrecords.app

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SwarmThemeContrastAuditTest {

    private fun collectTextViews(view: View, out: MutableList<TextView> = mutableListOf()): List<TextView> {
        if (view is TextView) out.add(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectTextViews(view.getChildAt(i), out)
            }
        }
        return out
    }

    @Test
    fun bothPalettesPassWcagContrastForTextAndControls() {
        val palettes = listOf(
            "LIGHT" to EverydayTropicalTheme.LIGHT_PALETTE,
            "DARK" to EverydayTropicalTheme.DARK_PALETTE
        )
        for ((name, p) in palettes) {
            val surfaces = listOf(p.bg, p.surface, p.surfaceLow, p.surfaceAlt, p.modal)
            for (bg in surfaces) {
                val background = Color.parseColor(bg)
                assertTrue("$name textPrimary on $bg", EverydayTropicalTheme.contrastRatio(Color.parseColor(p.textPrimary), background) >= 4.5)
                assertTrue("$name textSecondary on $bg", EverydayTropicalTheme.contrastRatio(Color.parseColor(p.textSecondary), background) >= 4.5)
                assertTrue("$name textDim on $bg", EverydayTropicalTheme.contrastRatio(Color.parseColor(p.textDim), background) >= 4.5)
            }
            fun ratio(foreground: String, background: String) = EverydayTropicalTheme.contrastRatio(
                Color.parseColor(foreground), Color.parseColor(background)
            )
            assertTrue("$name onForest on surfaceForest", ratio(p.onForest, p.surfaceForest) >= 4.5)
            assertTrue("$name onAccent on accentGold", ratio(p.onAccent, p.accentGold) >= 4.5)
            assertTrue("$name green on greenSoft", ratio(p.green, p.greenSoft) >= 4.5)
            assertTrue("$name accentGoldText on accentGoldSoft", ratio(p.accentGoldText, p.accentGoldSoft) >= 4.5)
            assertTrue("$name amber on amberSoft", ratio(p.amber, p.amberSoft) >= 4.5)
            assertTrue("$name error on errorSoft", ratio(p.error, p.errorSoft) >= 4.5)
            assertTrue("$name borderInput on surfaceAlt", ratio(p.borderInput, p.surfaceAlt) >= 3.0)
        }
    }

    @Test
    fun lightModeRendersReadableInputsSpinnersButtonsAndCheckInUi() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        EverydayTropicalTheme.setMode(activity, EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY)
        val p = EverydayTropicalTheme.palette(activity)
        assertTrue(p.isLight)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(p.bg))
        }
        val legacyWhiteLabel = TextView(activity).apply {
            text = "Legacy light text"
            setTextColor(Color.WHITE)
        }
        val input = EditText(activity).apply {
            hint = "Enter notes"
            setText("Focus")
        }
        val spinner = Spinner(activity)
        val btn = TropicalDesignComponents.secondaryButton(activity, "Outline Action", accentGold = true) {}
        val switchCard = TropicalDesignComponents.themeSwitcherCard(activity) {}
        val db = StrictRecordsLocalDb.getInstance(activity)
        val homeCard = StrictCalendarUi.createHomeCalendarCard(activity, db) {}

        root.addView(legacyWhiteLabel)
        root.addView(input)
        root.addView(spinner)
        root.addView(btn)
        root.addView(switchCard)
        root.addView(homeCard)

        EverydayTropicalTheme.applyThemeToViewHierarchy(activity, root)

        // Legacy white text on light surface is remapped to high-contrast dark text
        val remappedColor = legacyWhiteLabel.currentTextColor
        assertTrue(
            "White text should remap to >= 4.5:1 on light bg",
            EverydayTropicalTheme.contrastRatio(
                remappedColor,
                Color.parseColor(p.bg)
            ) >= 4.5
        )
        assertEquals(Color.parseColor(p.textPrimary), input.currentTextColor)
        assertTrue("EditText should receive non-null themed background", input.background is GradientDrawable)
        assertTrue("Spinner should receive non-null themed background", spinner.background is GradientDrawable)

        // HourlyCheckInUi light mode renders light background and themed controls
        val checkInHolder = HourlyCheckInUi.build(
            activity,
            HourlyCheckInUi.Config(
                actId = "ACT-1",
                schedVer = 1,
                activityTitle = "Study Sprint",
                activityType = "HOURLY",
                isActivityProof = false,
                isGym = false,
                isTravel = false,
                isBath = false,
                slotDisplay = "10:00 AM",
                windowStartLabel = "10:00 AM",
                windowEndLabel = "10:15 AM",
                isAlreadySubmitted = false,
                isApproved = false,
                isRejected = false,
                initialCategory = "WORK",
                initialDescription = "",
                reminderEventKey = "k1",
                onClose = {},
                onCategorySelected = {},
                onDescriptionChanged = {},
                onChooseOrCapturePhoto = {},
                onQuickCamera = {},
                onQuickGallery = {},
                onReplacePhoto = {},
                onRemovePhoto = {},
                onRetryUpload = {},
                onRetryAiReview = {},
                onSubmit = {}
            )
        )
        val checkInBg = (checkInHolder.root as FrameLayout).background as ColorDrawable
        assertEquals(Color.parseColor(p.bg), checkInBg.color)
        assertEquals(Color.parseColor(p.textPrimary), checkInHolder.descInput.currentTextColor)

        val allTexts = collectTextViews(root) + collectTextViews(checkInHolder.root)
        val density = activity.resources.displayMetrics.scaledDensity
        allTexts.forEach { tv ->
            val sp = tv.textSize / density
            assertTrue("Text '${tv.text}' must be >= 10sp (was $sp)", sp >= 10f)
        }
    }
}
