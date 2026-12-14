package com.strictrecords.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleTasksDashboardTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
    }

    private fun collectTexts(view: View): List<String> {
        if (view.visibility != View.VISIBLE) return emptyList()
        val out = mutableListOf<String>()
        if (view is TextView) {
            out.add(view.text.toString())
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                out.addAll(collectTexts(view.getChildAt(i)))
            }
        }
        return out
    }

    private fun findTextViewContaining(view: View, needle: String): TextView? {
        if (view is TextView && view.text.toString().contains(needle, ignoreCase = true)) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findTextViewContaining(view.getChildAt(i), needle)?.let { return it }
            }
        }
        return null
    }

    private fun findViewContainingClickableText(view: View, needle: String): View? {
        if (view is TextView && view.text.toString().contains(needle, ignoreCase = true)) {
            var cur: View? = view
            while (cur != null) {
                if (cur.isClickable) return cur
                cur = cur.parent as? View
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findViewContainingClickableText(view.getChildAt(i), needle)?.let { return it }
            }
        }
        return null
    }

    private fun countVerticalScrollViews(view: View): Int {
        var count = if (view is ScrollView) 1 else 0
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                count += countVerticalScrollViews(view.getChildAt(i))
            }
        }
        return count
    }

    private fun baseOverview(
        verifiedScore: Int = 72,
        provisional: Int = 0,
        strictActive: Boolean = false,
        windowsConnected: Boolean = true,
        isOffline: Boolean = false
    ) = ScheduleTasksState.OverviewState(
        dateLabel = "2026-12-04",
        verifiedScore = verifiedScore,
        provisionalPoints = provisional,
        deductionPoints = 0,
        dailyProgressPercent = 60,
        completedCount = 3,
        totalActionableCount = 5,
        strictSessionActive = strictActive,
        strictSessionLabel = if (strictActive) "Active · Monitoring" else "Idle",
        strictSessionDetail = if (strictActive) "Enforcement active across session" else "No active Windows Strict Session",
        strictSessionId = if (strictActive) "sess_live_42" else "",
        hasUsagePermission = true,
        windowsConnected = windowsConnected,
        windowsStatusLabel = if (windowsConnected) "Connected" else "Disconnected",
        windowsPcName = if (windowsConnected) "WORKSTATION-WIN11" else "DESKTOP-MAIN",
        windowsConnectionTone = if (windowsConnected) ScheduleTasksState.StatusTone.SUCCESS else ScheduleTasksState.StatusTone.WARNING,
        nextScheduledLabel = "Hourly Discipline Check · 1:00 PM – 2:00 PM",
        isOffline = isOffline
    )

    private fun baseWakeUp(
        completed: Boolean = false,
        eyeDone: Boolean = false,
        btDone: Boolean = false,
        trackDone: Boolean = false
    ) = ScheduleTasksState.WakeUpPanelState(
        scheduledTimeLabel = "6:00 AM – 6:30 AM",
        verificationStateLabel = when {
            completed -> "Verified"
            eyeDone || btDone || trackDone -> "In progress"
            else -> "Action required"
        },
        tone = if (completed) ScheduleTasksState.StatusTone.SUCCESS else ScheduleTasksState.StatusTone.WARNING,
        isCompleted = completed,
        isSubmittedPending = false,
        isWindowOpen = !completed,
        eyeScanDone = eyeDone || completed,
        eyeScanStatus = if (eyeDone || completed) "Eye-scan verified" else "20s live eye-scan",
        bluetoothDone = btDone || completed,
        bluetoothLabel = if (btDone || completed) "Earbuds verified" else "Sony WF-1000XM5",
        trackDone = trackDone || completed,
        trackStatus = if (trackDone || completed) "Track completed" else "Motivation audio",
        trackProgressPercent = if (trackDone || completed) 100 else 0,
        primaryActionLabel = if (completed) "View Verification" else "Continue Verification"
    )

    private fun sampleEntry(
        id: String,
        title: String,
        start: String,
        end: String,
        dayPart: String,
        status: ScheduleTasksState.ActivityStatus,
        statusLabel: String = status.displayLabel,
        isExcused: Boolean = status == ScheduleTasksState.ActivityStatus.EXCUSED,
        canSubmit: Boolean = false,
        pointsLabel: String = "+8 pts",
        type: String = "HOURLY"
    ) = ScheduleTasksState.TimelineEntry(
        activityId = id,
        type = type,
        dayPart = dayPart,
        startTimeLabel = start,
        endTimeLabel = end,
        timeRangeLabel = "$start – $end",
        sortKey = start,
        title = title,
        shortDescription = "Scheduled activity check",
        status = status,
        statusLabel = statusLabel,
        tone = status.tone,
        pointsLabel = pointsLabel,
        detailLines = listOf("Activity ID" to id, "Window" to "$start – $end"),
        primaryActionLabel = if (canSubmit) "Submit Proof" else null,
        isExcused = isExcused,
        canSubmit = canSubmit
    )

    @Test
    fun scenario1_noScheduledActivities_rendersCleanEmptyPlanner() {
        val wake = baseWakeUp(completed = true)
        val next = ScheduleTasksState.selectNextAction(null, emptyList(), wake)
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(verifiedScore = 0).copy(completedCount = 0, totalActionableCount = 0, dailyProgressPercent = 0),
            nextAction = next,
            wakeUp = wake,
            timeline = emptyList(),
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        val view = ScheduleTasksUi.createView(context, snapshot)
        val texts = collectTexts(view).joinToString(" | ")
        assertTrue(texts.contains("No scheduled activities today"))
        assertTrue(texts.contains("No activities scheduled for today yet."))
        assertTrue(texts.contains("No activity or violation records today"))
    }

    @Test
    fun scenario2_multipleHourlyActivities_renderChronologicallyWithoutDuplication() {
        val entries = listOf(
            sampleEntry("hr_09", "9 AM Deep Study", "9:00 AM", "10:00 AM", "Morning", ScheduleTasksState.ActivityStatus.COMPLETED),
            sampleEntry("hr_10", "10 AM Architecture Review", "10:00 AM", "11:00 AM", "Morning", ScheduleTasksState.ActivityStatus.COMPLETED),
            sampleEntry("hr_13", "1 PM Core Coding", "1:00 PM", "2:00 PM", "Afternoon", ScheduleTasksState.ActivityStatus.PENDING, "Open Now", canSubmit = true),
            sampleEntry("hr_18", "6 PM Reading Block", "6:00 PM", "7:00 PM", "Evening", ScheduleTasksState.ActivityStatus.UPCOMING)
        )
        val next = ScheduleTasksState.selectNextAction(null, entries, baseWakeUp(completed = true))
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(),
            nextAction = next,
            wakeUp = baseWakeUp(completed = true),
            timeline = entries,
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        val view = ScheduleTasksUi.createView(context, snapshot)
        val timelineBox = view.findViewWithTag<View>("timeline_items_container")
        assertNotNull(timelineBox)
        val timelineTexts = collectTexts(timelineBox!!)
        assertEquals(1, timelineTexts.count { it == "9 AM Deep Study" })
        assertEquals(1, timelineTexts.count { it == "10 AM Architecture Review" })
        assertEquals(1, timelineTexts.count { it == "1 PM Core Coding" })
        assertEquals(1, timelineTexts.count { it == "6 PM Reading Block" })
        assertTrue(timelineTexts.contains("MORNING"))
        assertTrue(timelineTexts.contains("AFTERNOON"))
        assertTrue(timelineTexts.contains("EVENING"))
    }

    @Test
    fun scenario3_completedAndPendingProof_filterAccurately() {
        val entries = listOf(
            sampleEntry("hr_09", "Morning Focus", "9:00 AM", "10:00 AM", "Morning", ScheduleTasksState.ActivityStatus.COMPLETED),
            sampleEntry("hr_11", "Midday Proof", "11:00 AM", "12:00 PM", "Morning", ScheduleTasksState.ActivityStatus.PENDING, "Pending Review"),
            sampleEntry("hr_14", "Afternoon Review", "2:00 PM", "3:00 PM", "Afternoon", ScheduleTasksState.ActivityStatus.NEEDS_REVIEW, "Needs Review")
        )
        assertEquals(1, ScheduleTasksState.filterTimelineEntries(entries, ScheduleTasksState.ProtocolFilter.VERIFIED).size)
        assertEquals(2, ScheduleTasksState.filterTimelineEntries(entries, ScheduleTasksState.ProtocolFilter.PENDING).size)

        var selectedFilter: ScheduleTasksState.ProtocolFilter? = null
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(provisional = 16),
            nextAction = ScheduleTasksState.selectNextAction(null, entries, baseWakeUp(completed = true)),
            wakeUp = baseWakeUp(completed = true),
            timeline = entries,
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        val view = ScheduleTasksUi.createView(
            context,
            snapshot,
            ScheduleTasksUi.Callbacks(onFilterChanged = { selectedFilter = it })
        )
        val pendingPill = findTextViewContaining(view, "Pending (2)")
        assertNotNull(pendingPill)
        pendingPill!!.performClick()

        assertEquals(ScheduleTasksState.ProtocolFilter.PENDING, selectedFilter)
        val timelineTexts = collectTexts(view.findViewWithTag("timeline_items_container")).joinToString(" | ")
        assertTrue(timelineTexts.contains("Midday Proof"))
        assertTrue(timelineTexts.contains("Afternoon Review"))
        assertFalse(timelineTexts.contains("Morning Focus"))
    }

    @Test
    fun scenario4_excusedActivities_neverShownAsMissed() {
        val bathExcused = ScheduleTasksState.resolveActivityStatus(
            rawState = "MISSED",
            isExcused = true,
            isBath = false
        )
        val examExcused = ScheduleTasksState.resolveActivityStatus(
            rawState = "EXCUSED_BY_EXAM",
            isExcused = false
        )
        val bathSlot = ScheduleTasksState.resolveActivityStatus(
            rawState = "SCHEDULED",
            isExcused = false,
            isBath = true
        )
        assertEquals(ScheduleTasksState.ActivityStatus.EXCUSED, bathExcused)
        assertEquals(ScheduleTasksState.ActivityStatus.EXCUSED, examExcused)
        assertEquals(ScheduleTasksState.ActivityStatus.EXCUSED, bathSlot)

        val entries = listOf(
            sampleEntry("hr_15", "3 PM Slot", "3:00 PM", "4:00 PM", "Afternoon", ScheduleTasksState.ActivityStatus.EXCUSED, "Excused · Bath", isExcused = true, pointsLabel = "Exempt"),
            sampleEntry("hr_16", "4 PM Exam Slot", "4:00 PM", "5:00 PM", "Afternoon", ScheduleTasksState.ActivityStatus.EXCUSED, "Excused · Exam", isExcused = true, pointsLabel = "Exempt")
        )
        assertEquals(0, ScheduleTasksState.filterTimelineEntries(entries, ScheduleTasksState.ProtocolFilter.MISSED).size)
        val counts = ScheduleTasksState.computeProtocolCounts(entries)
        assertEquals(0, counts.missed)
        assertEquals(2, counts.excused)
    }

    @Test
    fun scenario5_missedActivities_labeledAndFilteredCorrectly() {
        val entries = listOf(
            sampleEntry("hr_08", "8 AM Missed Check", "8:00 AM", "9:00 AM", "Morning", ScheduleTasksState.ActivityStatus.MISSED, "Missed", pointsLabel = ""),
            sampleEntry("hr_09", "9 AM Verified Check", "9:00 AM", "10:00 AM", "Morning", ScheduleTasksState.ActivityStatus.COMPLETED)
        )
        val missedOnly = ScheduleTasksState.filterTimelineEntries(entries, ScheduleTasksState.ProtocolFilter.MISSED)
        assertEquals(1, missedOnly.size)
        assertEquals("8 AM Missed Check", missedOnly.first().title)

        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(),
            nextAction = ScheduleTasksState.selectNextAction(null, entries, baseWakeUp(completed = true)),
            wakeUp = baseWakeUp(completed = true),
            timeline = entries,
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0,
            initialFilter = ScheduleTasksState.ProtocolFilter.MISSED
        )
        val view = ScheduleTasksUi.createView(context, snapshot)
        val timelineTexts = collectTexts(view.findViewWithTag("timeline_items_container")).joinToString(" | ")
        assertTrue(timelineTexts.contains("8 AM Missed Check"))
        assertTrue(timelineTexts.contains("Missed"))
        assertFalse(timelineTexts.contains("9 AM Verified Check"))
    }

    @Test
    fun scenario6_wakeUpVerification_displaysProgressAndTriggersCallbacks() {
        var openedWake = false
        var verifiedBt = false
        var playedTrack = false

        val wake = baseWakeUp(completed = false, eyeDone = true, btDone = false, trackDone = false)
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(),
            nextAction = ScheduleTasksState.selectNextAction(null, emptyList(), wake),
            wakeUp = wake,
            timeline = emptyList(),
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        val view = ScheduleTasksUi.createView(
            context,
            snapshot,
            ScheduleTasksUi.Callbacks(
                onOpenWakeUpVerification = { openedWake = true },
                onVerifyBluetooth = { verifiedBt = true },
                onPlayMotivationTrack = { playedTrack = true }
            )
        )

        val wakeSection = view.findViewWithTag<View>("section_wakeup_verification")
        assertNotNull(wakeSection)
        val wakeTexts = collectTexts(wakeSection!!).joinToString(" | ")
        assertTrue(wakeTexts.contains("6:00 AM – 6:30 AM"))
        assertTrue(wakeTexts.contains("In progress"))
        assertTrue(wakeTexts.contains("Eye-Scan ✓"))
        assertTrue(wakeTexts.contains("Sony WF-1000XM5"))

        findViewContainingClickableText(wakeSection, "Sony WF-1000XM5")!!.performClick()
        findViewContainingClickableText(wakeSection, "Motivation audio")!!.performClick()
        findViewContainingClickableText(wakeSection, "Continue Verification")!!.performClick()

        assertTrue(verifiedBt)
        assertTrue(playedTrack)
        assertTrue(openedWake)
    }

    @Test
    fun scenario7_activeStrictSession_visibleAndInteractiveInOverview() {
        var openedSessionId: String? = null
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(strictActive = true),
            nextAction = ScheduleTasksState.selectNextAction(null, emptyList(), baseWakeUp(completed = true)),
            wakeUp = baseWakeUp(completed = true),
            timeline = emptyList(),
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        val view = ScheduleTasksUi.createView(
            context,
            snapshot,
            ScheduleTasksUi.Callbacks(onOpenStrictSession = { openedSessionId = it })
        )
        val overviewSection = view.findViewWithTag<View>("section_todays_overview")!!
        val texts = collectTexts(overviewSection).joinToString(" | ")
        assertTrue(texts.contains("Active · Monitoring"))
        assertTrue(texts.contains("Enforcement active across session"))

        findViewContainingClickableText(overviewSection, "Active · Monitoring")!!.performClick()
        assertEquals("sess_live_42", openedSessionId)
    }

    @Test
    fun scenario8_disconnectedWindowsDevice_showsRealDisconnectedAndOfflineState() {
        var openedDevices = false
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(windowsConnected = false, isOffline = true),
            nextAction = ScheduleTasksState.selectNextAction(null, emptyList(), baseWakeUp(completed = true)),
            wakeUp = baseWakeUp(completed = true),
            timeline = emptyList(),
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        val view = ScheduleTasksUi.createView(
            context,
            snapshot,
            ScheduleTasksUi.Callbacks(onOpenDevices = { openedDevices = true })
        )
        val overviewSection = view.findViewWithTag<View>("section_todays_overview")!!
        val texts = collectTexts(overviewSection).joinToString(" | ")
        assertTrue(texts.contains("Disconnected"))
        assertTrue(texts.contains("DESKTOP-MAIN"))
        assertTrue(texts.contains("Offline mode"))

        findViewContainingClickableText(overviewSection, "Disconnected")!!.performClick()
        assertTrue(openedDevices)
    }

    @Test
    fun scenario9_collegeAndExamBookings_renderTilesDeadlineAndCallback() {
        var bookedCollegeExam = false
        var openedEvidence = false
        val booking = ScheduleTasksState.QuickBookingSummary(
            examCount = 2,
            activeExamLabel = "Operating Systems · 2026-12-04",
            collegeDeadlineText = "College claim deadline: 2h 15m left",
            collegeDeadlineExpired = false,
            upcomingChips = listOf(
                ScheduleTasksState.QuickBookingChip(
                    id = "exam_1",
                    category = "EXAM",
                    title = "Operating Systems Mid-Sem",
                    subtitle = "2026-12-04",
                    statusLabel = "Opted-in",
                    tone = ScheduleTasksState.StatusTone.INFO
                )
            )
        )
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(),
            nextAction = ScheduleTasksState.selectNextAction(null, emptyList(), baseWakeUp(completed = true)),
            wakeUp = baseWakeUp(completed = true),
            timeline = emptyList(),
            quickBooking = booking,
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        val view = ScheduleTasksUi.createView(
            context,
            snapshot,
            ScheduleTasksUi.Callbacks(
                onQuickBookCollegeExam = { bookedCollegeExam = true },
                onOpenCollegeEvidence = { openedEvidence = true }
            )
        )
        val bookingSection = view.findViewWithTag<View>("section_quick_booking")!!
        val texts = collectTexts(bookingSection).joinToString(" | ")
        assertTrue(texts.contains("College / Exam (2)"))
        assertTrue(texts.contains("Operating Systems Mid-Sem"))
        assertTrue(texts.contains("College claim deadline: 2h 15m left"))

        findViewContainingClickableText(bookingSection, "College / Exam")!!.performClick()
        findViewContainingClickableText(bookingSection, "Submit Evidence")!!.performClick()
        assertTrue(bookedCollegeExam)
        assertTrue(openedEvidence)
    }

    @Test
    fun scenario10_travelAndMovieBookings_renderTilesAndMovieDetailCallback() {
        var bookedMovie = false
        var bookedTravel = false
        var bookedEmergency = false
        var openedMovieTitle: String? = null
        val movieJson = JSONObject().put("movie_title", "Interstellar IMAX").put("booking_id", "mov_99")

        val booking = ScheduleTasksState.QuickBookingSummary(
            movieCount = 1,
            travelCount = 1,
            emergencyTravelCount = 1,
            upcomingChips = listOf(
                ScheduleTasksState.QuickBookingChip(
                    id = "mov_99",
                    category = "MOVIE",
                    title = "Interstellar IMAX",
                    subtitle = "2026-12-04 · 7:30 PM",
                    statusLabel = "Booked",
                    tone = ScheduleTasksState.StatusTone.GOLD,
                    rawMovieJson = movieJson
                ),
                ScheduleTasksState.QuickBookingChip(
                    id = "trv_12",
                    category = "TRAVEL",
                    title = "Chennai to Bengaluru",
                    subtitle = "2026-12-05 · 6:00 AM",
                    statusLabel = "Prebooked",
                    tone = ScheduleTasksState.StatusTone.INFO
                )
            )
        )
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(),
            nextAction = ScheduleTasksState.selectNextAction(null, emptyList(), baseWakeUp(completed = true)),
            wakeUp = baseWakeUp(completed = true),
            timeline = listOf(
                sampleEntry("trv_12", "Chennai to Bengaluru", "6:00 AM", "11:00 AM", "Morning", ScheduleTasksState.ActivityStatus.UPCOMING, "Prebooked", type = "TRAVEL")
            ),
            quickBooking = booking,
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        val view = ScheduleTasksUi.createView(
            context,
            snapshot,
            ScheduleTasksUi.Callbacks(
                onQuickBookMovie = { bookedMovie = true },
                onQuickBookTravel = { bookedTravel = true },
                onQuickBookEmergencyTravel = { bookedEmergency = true },
                onOpenMovieBookingDetails = { openedMovieTitle = it.optString("movie_title") }
            )
        )
        val bookingSection = view.findViewWithTag<View>("section_quick_booking")!!
        findViewContainingClickableText(bookingSection, "Movie (1)")!!.performClick()
        findViewContainingClickableText(bookingSection, "Travel (1)")!!.performClick()
        findViewContainingClickableText(bookingSection, "Emergency Travel (1)")!!.performClick()
        findViewContainingClickableText(bookingSection, "Interstellar IMAX")!!.performClick()

        assertTrue(bookedMovie)
        assertTrue(bookedTravel)
        assertTrue(bookedEmergency)
        assertEquals("Interstellar IMAX", openedMovieTitle)
    }

    @Test
    fun scenario11_repeatedViolationEvents_humanizedGroupedAndPreservingEveryRecord() {
        assertEquals("Restricted application detected", ScheduleTasksState.humanizeEventType("RESTRICTED_APP_PENALTY"))
        assertEquals("Application restriction enforced", ScheduleTasksState.humanizeEventType("APP_RESTRICTION_ENFORCED"))
        assertEquals("Monitoring interruption", ScheduleTasksState.humanizeEventType("MONITORING_INTERRUPTION"))
        assertEquals("Device disconnected", ScheduleTasksState.humanizeEventType("DEVICE_DISCONNECTED"))

        val rawItems = listOf(
            ScheduleTasksState.HistoryEventItem(
                recordId = "ev_101",
                rawEventType = "RESTRICTED_APP_PENALTY",
                readableTitle = ScheduleTasksState.humanizeEventType("RESTRICTED_APP_PENALTY"),
                description = "Instagram opened during active window",
                timestampLabel = "10:15 AM",
                pointsImpact = -10,
                statusLabel = "Penalty",
                tone = ScheduleTasksState.StatusTone.ERROR
            ),
            ScheduleTasksState.HistoryEventItem(
                recordId = "ev_102",
                rawEventType = "RESTRICTED_APP_PENALTY",
                readableTitle = ScheduleTasksState.humanizeEventType("RESTRICTED_APP_PENALTY"),
                description = "YouTube Shorts opened during active window",
                timestampLabel = "10:22 AM",
                pointsImpact = -10,
                statusLabel = "Penalty",
                tone = ScheduleTasksState.StatusTone.ERROR
            ),
            ScheduleTasksState.HistoryEventItem(
                recordId = "ev_103",
                rawEventType = "RESTRICTED_APP_PENALTY",
                readableTitle = ScheduleTasksState.humanizeEventType("RESTRICTED_APP_PENALTY"),
                description = "Instagram opened again",
                timestampLabel = "10:31 AM",
                pointsImpact = -10,
                statusLabel = "Penalty",
                tone = ScheduleTasksState.StatusTone.ERROR
            )
        )

        val groups = ScheduleTasksState.groupHistoryEvents(rawItems)
        assertEquals(1, groups.size)
        assertEquals(3, groups.first().count)
        assertEquals(-30, groups.first().totalPointsImpact)
        assertEquals(3, groups.first().entries.size)

        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(),
            nextAction = ScheduleTasksState.selectNextAction(null, emptyList(), baseWakeUp(completed = true)),
            wakeUp = baseWakeUp(completed = true),
            timeline = emptyList(),
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = groups,
            rawHistoryCount = 3
        )

        val view = ScheduleTasksUi.createView(context, snapshot)
        val historySection = view.findViewWithTag<View>("section_activity_history")!!
        val collapsedTexts = collectTexts(historySection).joinToString(" | ")
        assertTrue(collapsedTexts.contains("Restricted application detected (×3)"))
        assertTrue(collapsedTexts.contains("-30 pts"))
        assertFalse(collapsedTexts.contains("RESTRICTED_APP_PENALTY"))

        // Tap to expand: must reveal ALL 3 individual timestamps, penalties, raw event_type, and record IDs
        findViewContainingClickableText(historySection, "Restricted application detected")!!.performClick()
        val expandedTexts = collectTexts(historySection).joinToString(" | ")
        assertTrue(expandedTexts.contains("10:15 AM"))
        assertTrue(expandedTexts.contains("10:22 AM"))
        assertTrue(expandedTexts.contains("10:31 AM"))
        assertTrue(expandedTexts.contains("RESTRICTED_APP_PENALTY"))
        assertTrue(expandedTexts.contains("ev_101"))
        assertTrue(expandedTexts.contains("ev_102"))
        assertTrue(expandedTexts.contains("ev_103"))
    }

    @Test
    fun scenario12_darkAndLightThemes_compactWidthAndZeroNestedScrollViews() {
        val snapshot = ScheduleTasksState.Snapshot(
            overview = baseOverview(),
            nextAction = ScheduleTasksState.selectNextAction(
                null,
                listOf(sampleEntry("hr_12", "Noon Focus", "12:00 PM", "1:00 PM", "Afternoon", ScheduleTasksState.ActivityStatus.PENDING, "Open Now", canSubmit = true)),
                baseWakeUp(completed = false)
            ),
            wakeUp = baseWakeUp(completed = false),
            timeline = listOf(
                sampleEntry("hr_12", "Noon Focus", "12:00 PM", "1:00 PM", "Afternoon", ScheduleTasksState.ActivityStatus.PENDING, "Open Now", canSubmit = true)
            ),
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0
        )

        // Dark mode (Tropical Monsoon)
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
        val darkView = ScheduleTasksUi.createView(context, snapshot)
        assertEquals(Color.TRANSPARENT, (darkView.background as ColorDrawable).color)
        assertEquals(0, countVerticalScrollViews(darkView))

        // Light mode (Summer Day) + compact 320dp screen width
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.LIGHT_SUMMER_DAY)
        val compactConfig = Configuration(context.resources.configuration).apply { screenWidthDp = 320 }
        val compactContext = context.createConfigurationContext(compactConfig)
        val lightCompactView = ScheduleTasksUi.createView(compactContext, snapshot)
        assertEquals(Color.TRANSPARENT, (lightCompactView.background as ColorDrawable).color)
        assertEquals(0, countVerticalScrollViews(lightCompactView))
        assertTrue(collectTexts(lightCompactView).joinToString(" | ").contains("Daily Timeline"))
    }

    @Test
    fun summerDay_usesDistinctBrightBackgroundsFromTropicalMonsoon() {
        val pairedDayNightScenes = listOf(
            EverydayTropicalTheme.TropicalScene.HOME_DASHBOARD,
            EverydayTropicalTheme.TropicalScene.TASKS_SCHEDULE,
            EverydayTropicalTheme.TropicalScene.DEVICES,
            EverydayTropicalTheme.TropicalScene.STRICT_SESSION,
            EverydayTropicalTheme.TropicalScene.ROUTINE_SETUP,
            EverydayTropicalTheme.TropicalScene.MARKETPLACE,
            EverydayTropicalTheme.TropicalScene.DIET_HEALTH,
            EverydayTropicalTheme.TropicalScene.FAMILY_MODE,
            EverydayTropicalTheme.TropicalScene.EVIDENCE_HISTORY,
            EverydayTropicalTheme.TropicalScene.SETTINGS
        )
        pairedDayNightScenes.forEach { scene ->
            val daySpec = EverydayTropicalTheme.backdropFor(scene, light = true)
            val monsoonSpec = EverydayTropicalTheme.backdropFor(scene, light = false)
            assertTrue(
                "Summer Day and Tropical Monsoon should have distinct backgrounds for $scene",
                daySpec.drawableResId != monsoonSpec.drawableResId
            )
        }
    }
}
