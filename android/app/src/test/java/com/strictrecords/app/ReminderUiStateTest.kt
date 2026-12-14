package com.strictrecords.app

import org.junit.Assert.*
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class ReminderUiStateTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private fun utcTime(value: String): Long = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
        timeZone = utc
        isLenient = false
    }.parse(value)!!.time

    private val start = utcTime("2026-11-10 16:00")
    private val end = utcTime("2026-11-10 17:00")
    private val task = ReminderSchedule("Hourly Discipline Check", start, end)
    private fun state(now: Long, openingDuration: Long = 60_000L) = ReminderUiState.from(
        task, now, openingDurationMs = openingDuration, locale = Locale.US, timeZone = utc
    )

    @Test fun sixtySecondsUsesSingularMinuteAndActualWindow() {
        val state = state(start - 60_000L)
        assertEquals(ReminderUiState.Phase.UPCOMING, state.phase)
        assertEquals("Opens in 1 minute", state.headerSubtitle)
        assertEquals("Next activity opens in", state.timingPrefix)
        assertEquals("1 minute", state.remainingLabel)
        assertEquals("01:00", state.countdownLabel)
        assertEquals("16:00 – 17:00", state.scheduleLabel)
        assertEquals(1_000, state.progress)
    }

    @Test fun fractionalSecondsRoundUpWithoutResettingCountdown() {
        val almostMinute = state(start - 59_500L)
        assertEquals("01:00", almostMinute.countdownLabel)
        assertEquals("1 minute", almostMinute.remainingLabel)
        assertEquals(992, almostMinute.progress)
        val belowMinute = state(start - 58_999L)
        assertEquals("00:59", belowMinute.countdownLabel)
        assertEquals("59 seconds", belowMinute.remainingLabel)
    }

    @Test fun finalMillisecondBeforeStartRemainsUpcoming() {
        val state = state(start - 1L)
        assertEquals(ReminderUiState.Phase.UPCOMING, state.phase)
        assertEquals("1 second", state.remainingLabel)
        assertEquals("00:01", state.countdownLabel)
    }

    @Test fun exactStartUsesTimeUntilTheRealWindowEnd() {
        val state = state(start)
        assertEquals(ReminderUiState.Phase.OPEN, state.phase)
        assertEquals("Open now", state.headerSubtitle)
        assertEquals("Activity closes in", state.timingPrefix)
        assertEquals("1 hour", state.remainingLabel)
        assertEquals("1:00:00", state.countdownLabel)
        assertEquals(1_000, state.progress)
    }

    @Test fun openWindowProgressUsesTheWindowDuration() {
        val state = state(start + 30 * 60_000L)
        assertEquals(ReminderUiState.Phase.OPEN, state.phase)
        assertEquals("30 minutes", state.remainingLabel)
        assertEquals("30:00", state.countdownLabel)
        assertEquals(500, state.progress)
    }

    @Test fun exactEndAndLatePresentationStayAtZero() {
        for (now in listOf(end, end + 1L, end + 60_000L)) {
            val state = state(now)
            assertEquals(ReminderUiState.Phase.ENDED, state.phase)
            assertEquals("Window ended", state.headerSubtitle)
            assertEquals("0 seconds", state.remainingLabel)
            assertEquals("00:00", state.countdownLabel)
            assertEquals(0, state.progress)
        }
    }

    @Test fun lastFractionalOpenSecondDoesNotClaimWindowEnded() {
        val state = state(end - 1L)
        assertEquals(ReminderUiState.Phase.OPEN, state.phase)
        assertEquals("1 second", state.remainingLabel)
        assertEquals("00:01", state.countdownLabel)
    }

    @Test fun unknownScheduleShowsMessageWithoutInventingOneMinute() {
        val state = ReminderUiState.from(null, start, fallbackMessage = "Your saved reminder", locale = Locale.US, timeZone = utc)
        assertEquals(ReminderUiState.Phase.UNKNOWN, state.phase)
        assertEquals("Your saved reminder", state.activityName)
        assertEquals("Time unavailable", state.remainingLabel)
        assertEquals("—", state.countdownLabel)
        assertEquals("Schedule unavailable", state.scheduleLabel)
        assertEquals(0, state.progress)
        assertFalse(state.headerSubtitle.contains("1 minute"))
    }

    @Test fun invalidWindowsAndNamesAreUnknown() {
        for (schedule in listOf(
            ReminderSchedule("Task", start, start),
            ReminderSchedule("Task", end, start),
            ReminderSchedule("Task", -1L, end),
            ReminderSchedule(" ", start, end)
        )) {
            assertEquals(ReminderUiState.Phase.UNKNOWN, ReminderUiState.from(schedule, start).phase)
        }
    }

    @Test fun explicitTimeZoneOverridesDeviceDefaultsAndFormatsBothEnds() {
        val state = ReminderUiState.from(task, start - 60_000L, locale = Locale.FRANCE,
            timeZone = TimeZone.getTimeZone("Asia/Tokyo"))
        assertEquals("01:00 – 02:00", state.scheduleLabel)
        assertEquals("01:00", state.countdownLabel)
    }

    @Test fun savedRoutineTimeZoneWinsWhenPhoneTimeZoneDiffers() {
        val originalTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(utc)
            val savedSchedule = task.copy(timeZoneId = "Asia/Kolkata")
            val state = ReminderUiState.from(savedSchedule, start - 60_000L, locale = Locale.US)
            assertEquals("21:30 – 22:30", state.scheduleLabel)
            assertEquals("01:00", state.countdownLabel)
            val explicitlyOverridden = ReminderUiState.from(savedSchedule, start - 60_000L,
                locale = Locale.US, timeZone = TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals("01:00 – 02:00", explicitlyOverridden.scheduleLabel)
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test fun explicitLocaleFormatsCountdownAndScheduleDigits() {
        val state = ReminderUiState.from(task, start - 60_000L, locale = Locale.forLanguageTag("ar-EG"),
            timeZone = TimeZone.getTimeZone("Asia/Tokyo"))
        assertEquals("٠١:٠٠", state.countdownLabel)
        assertEquals("٠١:٠٠ – ٠٢:٠٠", state.scheduleLabel)
        assertEquals("١ minute", state.remainingLabel)
    }

    @Test fun longCountdownIncludesHoursAndCorrectUnitGrammar() {
        val delta = (2 * 3_600L + 3 * 60L + 4L) * 1_000L + 500L
        val state = state(start - delta)
        assertEquals("2:03:05", state.countdownLabel)
        assertEquals("2 hours 3 minutes 5 seconds", state.remainingLabel)
        assertEquals(1_000, state.progress)
        assertEquals("1 minute 1 second", state(start - 61_000L).remainingLabel)
    }

    @Test fun fiveMinuteLeadAndInvalidLeadKeepProgressBounded() {
        assertEquals(500, state(start - 150_000L, 300_000L).progress)
        assertEquals(1_000, state(start - 600_000L, 300_000L).progress)
        assertEquals(500, state(start - 30_000L, 0L).progress)
        assertEquals(500, state(start - 30_000L, -1L).progress)
    }
}
