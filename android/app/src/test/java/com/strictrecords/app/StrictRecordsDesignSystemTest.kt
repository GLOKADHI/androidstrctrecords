package com.strictrecords.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StrictRecordsDesignSystemTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun designTokensMatchLivingForestSpec() {
        assertEquals("#07180E", StrictRecordsDesignSystem.Tokens.FOREST_BG)
        assertEquals("#0F291C", StrictRecordsDesignSystem.Tokens.SURFACE)
        assertEquals("#82C77D", StrictRecordsDesignSystem.Tokens.PRIMARY_EMERALD)
        assertEquals("#D9B56D", StrictRecordsDesignSystem.Tokens.PRIMARY_GOLD)
        assertEquals("#E4EDE4", StrictRecordsDesignSystem.Tokens.TEXT_PRIMARY)
        assertEquals(48f, StrictRecordsDesignSystem.Tokens.MIN_TOUCH_TARGET_DP, 0.01f)
    }

    @Test
    fun srButtonEnforcesTouchTargetDebounceAndDisabledStates() {
        var clicks = 0
        val primary = StrictRecordsDesignSystem.srButton(
            context = context,
            label = "Submit Proof",
            variant = StrictRecordsDesignSystem.ButtonVariant.PRIMARY,
            debounceMs = 600L
        ) { clicks++ }

        assertTrue(primary.isEnabled)
        assertTrue(primary.isClickable)
        assertTrue(primary.minimumHeight >= 48)

        // Rapid double-tap should debounce to 1 invocation
        primary.performClick()
        primary.performClick()
        assertEquals(1, clicks)

        val disabled = StrictRecordsDesignSystem.srButton(
            context = context,
            label = "Unavailable",
            variant = StrictRecordsDesignSystem.ButtonVariant.DISABLED
        )
        assertFalse(disabled.isEnabled)
        assertFalse(disabled.isClickable)

        val loading = StrictRecordsDesignSystem.srButton(
            context = context,
            label = "Uploading...",
            variant = StrictRecordsDesignSystem.ButtonVariant.LOADING
        )
        assertFalse(loading.isEnabled)
        assertEquals(2, loading.childCount) // ProgressBar + TextView
    }

    @Test
    fun srComponentsRenderCleanly() {
        val badge = StrictRecordsDesignSystem.srStatusBadge(
            context,
            "WINDOW OPEN",
            StrictRecordsDesignSystem.StatusTone.SUCCESS
        )
        assertEquals("WINDOW OPEN", badge.text.toString())

        val metric = StrictRecordsDesignSystem.srMetricCard(
            context = context,
            title = "Sleep",
            value = "8h 3m",
            unit = "score 81",
            subtitle = "Mi Fitness · Collected",
            statusLabel = "Collected",
            statusTone = StrictRecordsDesignSystem.StatusTone.SUCCESS
        )
        assertNotNull(metric)
        assertTrue(metric.childCount >= 3)

        val empty = StrictRecordsDesignSystem.srEmptyState(
            context = context,
            title = "No records yet",
            message = "Sync Mi Fitness or submit proof to populate this view.",
            actionLabel = "Refresh"
        ) {}
        assertNotNull(empty)

        val err = StrictRecordsDesignSystem.srErrorState(
            context = context,
            title = "Sync Failed",
            errorMessage = "Network unavailable"
        ) {}
        assertNotNull(err)
    }
}
