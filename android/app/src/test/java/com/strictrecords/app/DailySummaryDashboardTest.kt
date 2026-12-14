package com.strictrecords.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DailySummaryDashboardTest {

    private fun baseSummary(
        date: String = "2026-12-08",
        scheduled: Int = 0,
        verified: Int = 0,
        pending: Int = 0,
        missed: Int = 0,
        approved: Int = 0,
        rejected: Int = 0,
        proofsSubmitted: Int = 0,
        focusCount: Int = 0,
        focusMinutes: Int = 0,
        verifiedScore: Int = 0,
        isMissingHistory: Boolean = false,
        snapshotVersion: Int = 1
    ): JSONObject {
        return JSONObject().apply {
            put("date", date)
            put("timezone", "Asia/Kolkata")
            put("snapshot_version", snapshotVersion)
            put("snapshot_hash", "83c717b421abcdef")
            put("has_saved_snapshot", !isMissingHistory && snapshotVersion > 0)
            put("is_missing_history", isMissingHistory)
            put("activity_overview", JSONObject().apply {
                put("scheduled_tasks", scheduled)
                put("verified_tasks", verified)
                put("pending_review", pending)
                put("missed_tasks", missed)
            })
            put("productivity_breakdown", JSONObject().apply {
                put("tracked_focus_sessions", focusCount)
                put("tracked_focus_minutes", focusMinutes)
                put("exercise_gym_status", if (isMissingHistory) "" else "UPCOMING")
            })
            put("evidence_review", JSONObject().apply {
                put("proofs_submitted", proofsSubmitted)
                put("admin_approved", approved)
                put("admin_rejected", rejected)
                put("awaiting_review", pending)
                put("ocr_completed", approved)
                put("duplicate_warnings", 0)
            })
            put("score_and_rewards", JSONObject().apply {
                put("verified_score", verifiedScore)
                put("provisional_points", pending * 8)
                put("penalties", missed * 5)
                put("current_privilege", if (verifiedScore >= 80) "REWARD UNLOCKED" else "STRICT LOCKED")
            })
            put("strictbot_summary", if (isMissingHistory) "" else "Saved snapshot for $date.")
        }
    }

    private fun sampleAct(
        id: String,
        title: String,
        windowStart: String,
        status: String,
        type: String = "HOURLY",
        points: Int = 0,
        submittedAt: String? = null
    ) = DisciplineScoringRules.ScheduledActivityItem(
        activityId = id,
        type = type,
        date = "2026-12-08",
        title = title,
        scheduledTime = windowStart,
        windowStart = windowStart,
        windowEnd = windowStart,
        status = status,
        submittedAt = submittedAt,
        points = points
    )

    @Test
    fun scenario1And4_completedStudyDay_computesAccurateMetricsAndGate2() {
        val acts = listOf(
            sampleAct("a1", "DSA Coding Practice (06:00-07:00)", "06:00", "VERIFIED", points = 8, submittedAt = "06:45"),
            sampleAct("a2", "Aptitude Quant Drill (07:00-08:00)", "07:00", "COMPLETED", points = 8, submittedAt = "07:50"),
            sampleAct("a3", "Core OS Study (08:00-09:00)", "08:00", "VERIFIED", points = 8, submittedAt = "08:55"),
            sampleAct("a4", "Core DBMS Study (09:00-10:00)", "09:00", "MISSED")
        )
        val model = DailySummaryMapper.build(
            date = "2026-12-08",
            todayDate = "2026-12-08",
            summaryJson = baseSummary(
                scheduled = 4, verified = 3, missed = 1, approved = 3,
                proofsSubmitted = 3, focusCount = 2, focusMinutes = 90, verifiedScore = 24
            ),
            activities = acts,
            proofReviews = emptyList(),
            scoreEvents = JSONArray()
        )
        assertEquals(75, model.hero.overallPct)
        assertTrue(model.hero.gate2Eligible)
        assertEquals("9:40 PM – 10:00 PM IST", model.hero.youtubeOverrideWindow)
        assertEquals("891a3c1e-eed2-460e-bc05-6b8ac94bec5b", model.hero.designatedTaufaChatId)
        assertEquals("1h 30m", model.kpi.studyTimeLabel)
        assertEquals(3, model.kpi.verifiedSessions)
        assertEquals(3, model.kpi.approvedProofs)
        assertEquals(1, model.kpi.missedCheckpoints)
        assertEquals("1/1 completed", model.categories.first { it.name == "Technical / Coding" }.displayCount)
        assertEquals("1/1 completed", model.categories.first { it.name == "Aptitude" }.displayCount)
        assertEquals("Not scheduled", model.categories.first { it.name == "Reasoning" }.displayCount)
        assertEquals("Not scheduled", model.categories.first { it.name == "English" }.displayCount)
        assertEquals("1/2 completed", model.categories.first { it.name == "Core Academic Subjects" }.displayCount)
        assertFalse(model.canNavigateNext)
    }

    @Test
    fun scenario2And7_historicalNavigationAndMissingHistoryNeverFabricates() {
        val model = DailySummaryMapper.build(
            date = "2026-12-01",
            todayDate = "2026-12-08",
            summaryJson = baseSummary(date = "2026-12-01", isMissingHistory = true, snapshotVersion = 0),
            activities = emptyList(),
            proofReviews = emptyList(),
            scoreEvents = JSONArray()
        )
        assertTrue(model.canNavigateNext)
        assertTrue(model.isMissingHistory)
        assertFalse(model.isSavedSnapshot)
        assertEquals(0, model.hero.overallPct)
        assertFalse(model.hero.gate2Eligible)
        assertEquals("Asia/Kolkata", model.timezone)
        assertTrue(model.timelineSlots.all { it.status == DailySummaryMapper.TimelineSlotStatus.NOT_SCHEDULED })
    }

    @Test
    fun scenario3_emptyStudyDayNeverHardcodes75OrFakeMissed() {
        val model = DailySummaryMapper.build(
            date = "2026-12-08",
            todayDate = "2026-12-08",
            summaryJson = baseSummary(scheduled = 0, verified = 0),
            activities = emptyList(),
            proofReviews = emptyList(),
            scoreEvents = JSONArray()
        )
        assertTrue(model.isEmptyStudyDay)
        assertEquals(0, model.hero.overallPct)
        assertFalse(model.hero.gate2Eligible)
        assertTrue(model.categories.all { it.displayCount == "Not scheduled" })
        assertTrue(model.timelineSlots.none { it.status == DailySummaryMapper.TimelineSlotStatus.MISSED })
    }

    @Test
    fun scenario5And6_pendingRejectedMissedAndExcusedMappedAccurately() {
        val acts = listOf(
            sampleAct("p1", "English Reading (06:00-07:00)", "06:00", "SUBMITTED", submittedAt = "06:40"),
            sampleAct("r1", "Reasoning Set (07:00-08:00)", "07:00", "REJECTED", submittedAt = "07:35"),
            sampleAct("e1", "College Lecture (08:00-09:00)", "08:00", "EXCUSED"),
            sampleAct("m1", "Study Block (09:00-10:00)", "09:00", "MISSED", points = -5)
        )
        val reviews = listOf(
            JSONObject().put("activity_id", "r1").put("status", "REJECTED").put("reason_note", "Blurry page").put("evidence_id", "ev_r1")
        )
        val model = DailySummaryMapper.build(
            date = "2026-12-08",
            todayDate = "2026-12-08",
            summaryJson = baseSummary(scheduled = 4, pending = 1, rejected = 1, missed = 1, proofsSubmitted = 2),
            activities = acts,
            proofReviews = reviews,
            scoreEvents = JSONArray()
        )
        val slotMap = model.timelineSlots.associateBy { it.timeRange }
        assertEquals(DailySummaryMapper.TimelineSlotStatus.PENDING, slotMap["06:00-07:00"]?.status)
        assertEquals(DailySummaryMapper.TimelineSlotStatus.REJECTED, slotMap["07:00-08:00"]?.status)
        assertEquals("Blurry page", slotMap["07:00-08:00"]?.reviewNote)
        assertEquals(DailySummaryMapper.TimelineSlotStatus.EXCUSED, slotMap["08:00-09:00"]?.status)
        assertEquals(DailySummaryMapper.TimelineSlotStatus.MISSED, slotMap["09:00-10:00"]?.status)
        assertEquals(DailySummaryMapper.TimelineSlotStatus.NOT_SCHEDULED, slotMap["10:00-11:00"]?.status)
    }

    @Test
    fun scenario8And9And10_offlineStateLongTimelineAndWeeklyTrendThreshold() {
        val manyActs = (6..21).map { hr ->
            val slot = String.format("%02d:00-%02d:00", hr, hr + 1)
            sampleAct("h_$hr", "Study Slot $slot", String.format("%02d:00", hr), "VERIFIED", points = 8)
        }
        val singleTrend = listOf(
            JSONObject().put("date", "2026-12-08").put("productivity_pct", 100).put("verified_score", 80)
        )
        val offlineModel = DailySummaryMapper.build(
            date = "2026-12-08",
            todayDate = "2026-12-08",
            summaryJson = baseSummary(scheduled = 16, verified = 16, approved = 16),
            activities = manyActs,
            proofReviews = emptyList(),
            scoreEvents = JSONArray(),
            trendRows = singleTrend,
            deviceSync = DailySummaryMapper.DeviceSyncAnalytics(
                windowsDeviceName = "DESKTOP-TEST",
                pairingStatus = "REGISTERED",
                lastSyncAt = "2026-12-08T18:00:00",
                lastSyncError = "Timeout",
                aiStatusLabel = "OFFLINE",
                isOffline = true
            )
        )
        assertEquals(16, offlineModel.timelineSlots.size)
        assertTrue(offlineModel.analytics.deviceSync?.isOffline == true)
        assertFalse(offlineModel.weeklyTrend.hasEnoughHistory)

        val multiTrend = listOf(
            JSONObject().put("date", "2026-12-07").put("productivity_pct", 60).put("verified_score", 48),
            JSONObject().put("date", "2026-12-08").put("productivity_pct", 100).put("verified_score", 80)
        )
        val trendModel = DailySummaryMapper.build(
            date = "2026-12-08",
            todayDate = "2026-12-08",
            summaryJson = baseSummary(scheduled = 16, verified = 16),
            activities = manyActs,
            proofReviews = emptyList(),
            scoreEvents = JSONArray(),
            trendRows = multiTrend
        )
        assertTrue(trendModel.weeklyTrend.hasEnoughHistory)
        assertEquals(2, trendModel.weeklyTrend.points.size)
    }

    @Test
    fun scenario11_isoTimestampWindowsFormatAsCleanHhMmAndSortChronologically() {
        val acts = listOf(
            sampleAct("w1", "Wake-Up Protocol (07:00)", "2026-12-08T07:00:00+05:30", "MISSED", type = "WAKE_UP")
                .copy(windowEnd = "2026-12-08T07:20:00+05:30"),
            sampleAct("h22", "Hourly Discipline Check (22:00-23:00)", "2026-12-08T22:00:00+05:30", "SCHEDULED", type = "HOURLY")
                .copy(windowEnd = "2026-12-08T23:00:00+05:30")
        )
        val model = DailySummaryMapper.build(
            date = "2026-12-08",
            todayDate = "2026-12-08",
            summaryJson = baseSummary(scheduled = 2, missed = 1),
            activities = acts,
            proofReviews = emptyList(),
            scoreEvents = JSONArray()
        )
        val wakeRow = model.timelineSlots.first { it.id == "w1" }
        assertEquals("07:00-07:20", wakeRow.timeRange)
        assertEquals(DailySummaryMapper.TimelineSlotStatus.MISSED, wakeRow.status)

        val h22Row = model.timelineSlots.first { it.id == "h22" }
        assertEquals("22:00-23:00", h22Row.timeRange)
        assertEquals(DailySummaryMapper.TimelineSlotStatus.PENDING, h22Row.status)
    }
}
