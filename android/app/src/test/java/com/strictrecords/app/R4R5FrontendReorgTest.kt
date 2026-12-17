package com.strictrecords.app

import android.content.ContentValues
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class R4R5FrontendReorgTest {

    private lateinit var context: Context
    private lateinit var db: StrictRecordsLocalDb

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(StrictRecordsLocalDb.DATABASE_NAME)
        StrictRecordsLocalDb.resetForTesting()
        CoinsMarketplaceManager.resetForTesting(context)
        GymModeWeeklyResetManager.resetForTesting(context)
        CollegeCheckpointManager.resetForTesting(context)
        CollegeMusicPassManager.resetForTesting(context)
        EverydayTropicalTheme.setMode(context, EverydayTropicalTheme.ThemeMode.DARK_TROPICAL_MONSOON)
        db = StrictRecordsLocalDb.getInstance(context)
    }

    @After
    fun tearDown() {
        CollegeCheckpointManager.resetForTesting(context)
        CollegeMusicPassManager.resetForTesting(context)
        CoinsMarketplaceManager.resetForTesting(context)
        GymModeWeeklyResetManager.resetForTesting(context)
        StrictRecordsLocalDb.resetForTesting()
    }

    @Test
    fun rewardsDashboard_rendersGymHeartProductSeparateInventoryReceiptCallbackAndZeroStreaks() {
        val wallet = CoinsMarketplaceManager.CoinWallet.calculate(
            currentEligiblePointsBalance = 750,
            conversionThresholdPoints = 150,
            lifetimeCoinsSpent = 0
        ) // 5 available coins
        val overview = JSONObject().apply {
            put("success", true)
            put("wallet", JSONObject().apply {
                put("current_eligible_points_balance", 750)
                put("conversion_threshold_points", 150)
                put("lifetime_coins_spent", 0)
                put("available_coins", 5)
                put("coin_debt", 0)
            })
            put("products", JSONArray().apply {
                put(JSONObject().apply {
                    put("product_id", CoinsMarketplaceManager.PRODUCT_GYM_HEART_1)
                    put("name", "Gym Mode Heart (+1)")
                    put("price_coins", 3)
                    put("activation_mode", CoinsMarketplaceManager.ACTIVATION_MODE_IMMEDIATE_INVENTORY)
                    put("quantity_granted", 1)
                })
            })
            put("purchases", JSONArray())
            put("gym_hearts", JSONObject().apply {
                put("weekly_included_hearts", 3)
                put("used_weekly_hearts", 1)
                put("remaining_weekly_hearts", 2)
                put("lifetime_purchased_hearts", 2)
                put("lifetime_purchased_hearts_consumed", 0)
                put("available_purchased_hearts", 2)
                put("total_available_hearts", 4)
                put("last_reset_week_key", "2026-12-14")
            })
        }
        val hero = RewardsDashboardState.buildCoinsHeroState(wallet, RewardsDashboardState.MarketplaceSyncState.SYNCED, 1)
        val products = RewardsDashboardState.extractMarketplaceProducts(overview, wallet, isOffline = false)
        val receipt = RewardsDashboardState.GymHeartReceiptItem(
            purchaseId = "mkt_pur_r5_01",
            txId = "coin_tx_r5_01",
            idempotencyKey = "idem_r5_01",
            productName = "Gym Mode Heart (+1)",
            coinsSpent = 3,
            heartsReceived = 1,
            purchasedAtLabel = "11:30 AM",
            status = "PURCHASED",
            balanceAfter = RewardsDashboardState.GymHeartInventoryState(
                weeklyIncludedHearts = 3,
                usedWeeklyHearts = 1,
                remainingWeeklyHearts = 2,
                lifetimePurchasedHearts = 2,
                lifetimePurchasedHeartsConsumed = 0,
                availablePurchasedHearts = 2,
                totalAvailableHearts = 4,
                lastResetWeekKey = "2026-12-14"
            )
        )
        val timing = GymModeRules.calculateTiming("18:00", "2026-12-17", "Asia/Kolkata")
        val gym = RewardsDashboardState.buildGymModeState(
            nowMs = timing.activationAvailableMs + 60_000L,
            timing = timing,
            isPlannedToday = true,
            planReason = "",
            activeSession = null,
            isMusicActive = false,
            isAlreadyUsedToday = false,
            heartsRemaining = 4,
            livesRemaining = 4,
            syncStatus = "SYNCED",
            nextResetLabel = "Mon, Dec 21",
            weeklyFreeHearts = 2,
            availablePurchasedHearts = 2,
            receipts = listOf(receipt)
        )
        val perms = RewardsDashboardState.buildPermissionsEnforcementState(
            hasUsageAccess = true,
            monitoringSummary = "Monitoring 2 apps",
            accessibilityEnabled = true,
            accessibilityConnected = true,
            graceStatus = AccessibilityGraceManager.AccessibilityStatus(
                statusText = "Accessibility active",
                isInterrupted = false,
                interruptedAtWallMs = 0L,
                graceDeadlineWallMs = 0L,
                remainingGraceMs = 0L,
                confirmedUsageDurationMs = 0L,
                recordedPenaltyPoints = 0,
                canOpenAccessibilitySettings = false
            )
        )
        val snapshot = RewardsDashboardUi.Snapshot(
            statusLabel = "StrictRecords Active",
            displayDate = "Thu, Dec 17",
            verifiedScore = 80,
            coinsHero = hero,
            products = products,
            purchases = emptyList(),
            coinHistory = emptyList(),
            rewardEligibility = RewardsDashboardState.buildRewardEligibilityState(
                policy = null,
                policyState = YouTubeRewardManager.PolicySyncState.POLICY_UNAVAILABLE,
                isYouTubeActive = false,
                activeRemainingSeconds = 0,
                fallbackVerifiedScore = 80
            ),
            gymMode = gym,
            gymTiming = timing,
            activeGymSession = null,
            todayGymActivityId = "gym_2026-12-17",
            targetGymActivity = null,
            pointActivity = emptyList(),
            permissions = perms,
            rewardPath = RewardsDashboardState.buildRewardPathState(
                verifiedScore = 80,
                privileges = listOf(RewardsDashboardState.PrivilegeUnlockEntry("YouTube", 80, true, ""))
            ),
            todayIsoDate = "2026-12-17",
            youtubePolicy = null,
            youtubePolicyState = YouTubeRewardManager.PolicySyncState.POLICY_VERIFIED
        )

        var openedReceipt: RewardsDashboardState.GymHeartReceiptItem? = null
        val root = RewardsDashboardUi.createView(
            context = context,
            initialSnapshot = snapshot,
            callbacks = RewardsDashboardUi.Callbacks(
                autoLiveRefresh = false,
                onShowReceipt = { openedReceipt = it }
            )
        )

        assertNull(root.findViewWithTag<View>("rewards_section_streaks"))
        val texts = collectTexts(root)
        assertFalse(texts.any { it.contains("streak milestone", ignoreCase = true) })
        assertFalse(texts.any { it.contains("Recruit", ignoreCase = true) })
        assertTrue(texts.any { it.contains("Gym Mode Heart (+1)") })
        assertTrue(texts.any { it.contains("3 Coins") })
        assertTrue(texts.any { it.contains("Weekly Free: 2/3") && it.contains("Purchased: 2") && it.contains("Total Available: 4") })

        // Expand heart history and tap View Receipt
        val historyToggle = root.findViewWithTag<View>("rewards_gym_heart_history_toggle")
        assertNotNull(historyToggle)
        historyToggle!!.performClick()

        val receiptBtn = root.findViewWithTag<View>("rewards_view_receipt_mkt_pur_r5_01")
        assertNotNull(receiptBtn)
        receiptBtn!!.performClick()
        assertNotNull(openedReceipt)
        assertEquals("coin_tx_r5_01", openedReceipt!!.txId)
        assertEquals("idem_r5_01", openedReceipt!!.idempotencyKey)
    }

    @Test
    fun homeAndTasksCards_renderCollegeCheckpointsAndMusicPassStatesHonestly() {
        val nowMs = 1_797_400_000_000L
        val college = VerifiedPlacesManager.VerifiedPlace(
            placeId = "place_college_sathyabama",
            placeName = "Sathyabama Institute",
            category = VerifiedPlacesManager.PlaceCategory.COLLEGE,
            latitude = 12.87290,
            longitude = 80.22210,
            geofenceRadiusMeters = 150.0,
            gpsAccuracyMeters = 12.0,
            confirmedAt = "2026-12-17 09:00:00",
            confirmedAtUtc = "2026-12-17T03:30:00Z",
            confirmationStatus = "CONFIRMED",
            capturedAtMs = nowMs - 10_000L
        )
        val cpSnap = CollegeCheckpointManager.CollegeSessionUiSnapshot(
            hasActiveSession = true,
            session = CollegeAttendanceSession(
                sessionId = "COL_SES_20261217_01",
                attendanceDate = "2026-12-17",
                placeId = college.placeId,
                placeName = college.placeName,
                startedAtMs = nowMs - 900_000L,
                status = CollegeCheckpointManager.STATUS_ACTIVE,
                gpsState = CollegeCheckpointManager.GPS_AUTHORIZED,
                lastCheckpointIndex = 1,
                nextCheckpointDueMs = nowMs + 2_700_000L
            ),
            currentCheckpoint = CollegeAttendanceCheckpoint(
                checkpointId = "COL_CHK_COL_SES_20261217_01_01",
                sessionId = "COL_SES_20261217_01",
                checkpointIndex = 1,
                windowStartMs = nowMs - 900_000L,
                dueAtMs = nowMs + 2_700_000L,
                status = CollegeCheckpointManager.CP_OPEN
            ),
            checkpoints = emptyList(),
            completedCount = 2,
            missedCount = 0,
            remainingMs = 2_700_000L,
            formattedCountdown = "45:00",
            pendingEvidenceState = "DRAFT_SAVED",
            placeId = college.placeId,
            placeName = college.placeName,
            statusLabel = CollegeCheckpointManager.STATUS_ACTIVE,
            gpsState = CollegeCheckpointManager.GPS_AUTHORIZED,
            lastSyncedAtMs = nowMs
        )
        val passMissingPerm = CollegeMusicPassManager.DailyCollegeMusicPass(
            dateIso = "2026-12-17",
            collegePlaceId = college.placeId,
            state = CollegeMusicPassManager.PassState.MUSIC_UNLOCKED,
            isAudioActivelyPlaying = false,
            playbackState = CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE,
            mediaAccessStatus = MediaAccessProbe.MediaAccessStatus.LISTENER_PERMISSION_MISSING
        )

        var checkpointTapped = false
        var grantAccessTapped = false
        val homeCard = HomeDashboardUi.buildCollegeAttendanceQuickCard(
            context = context,
            data = HomeDashboardUi.CollegeQuickVerifyData(
                collegePlace = college,
                hasLocationPermission = true,
                isChecking = false,
                lastFix = null,
                musicPass = passMissingPerm,
                remainingSeconds = 5400L,
                pendingSyncCount = 0,
                checkpointSnapshot = cpSnap,
                nextMidnightResetLabel = "18 Dec, 00:00 IST"
            ),
            onVerifyCollegeLocation = {},
            onRegisterCollege = {},
            onGrantPermission = {},
            onManagePlaces = {},
            onSubmitCheckpoint = { checkpointTapped = true },
            onGrantNotificationAccess = { grantAccessTapped = true }
        )

        val homeTexts = collectTexts(homeCard)
        assertTrue(homeTexts.any { it.contains("Sathyabama Institute") })
        assertTrue(homeTexts.any { it.contains("Interval #1") })
        assertTrue(homeTexts.any { it.contains("45:00") })
        assertTrue(homeTexts.any { it.contains("2 completed") })
        assertTrue(homeTexts.any { it.contains("DRAFT_SAVED") })
        assertTrue(homeTexts.any { it.contains("Notification Access required") })
        assertTrue(homeTexts.any { it.contains("18 Dec, 00:00 IST") })

        val submitBtn = homeCard.findViewWithTag<View>("home_submit_college_checkpoint_btn")
        assertNotNull(submitBtn)
        submitBtn!!.performClick()
        assertTrue(checkpointTapped)

        val grantBtn = homeCard.findViewWithTag<View>("home_grant_notification_access_btn")
        assertNotNull(grantBtn)
        grantBtn!!.performClick()
        assertTrue(grantAccessTapped)

        // Standalone Music Pass card with DETECTION_UNAVAILABLE
        val standaloneMusicCard = HomeDashboardUi.buildMusicPassCard(
            context = context,
            uiState = CollegeMusicPassManager.CollegeMusicPassUiState(
                pass = passMissingPerm.copy(
                    activePlaybackPackage = "com.spotify.music",
                    mediaAccessStatus = MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED
                ),
                mediaAccessStatus = MediaAccessProbe.MediaAccessStatus.UNAVAILABLE_UNEXPOSED,
                activePackage = "com.spotify.music",
                activePackageDisplayName = "Spotify",
                playbackState = CollegeMusicPassManager.PlaybackDetectionState.DETECTION_UNAVAILABLE,
                isTimerRunning = false,
                remainingSeconds = 5400L,
                usedSeconds = 1800L,
                dailyAllowanceSeconds = 7200L,
                nextMidnightResetLabel = "18 Dec, 00:00 IST",
                configuredTimeZoneId = "Asia/Kolkata",
                statusLine = "Detection Unavailable · Timer paused"
            )
        )
        val musicTexts = collectTexts(standaloneMusicCard)
        assertTrue(musicTexts.any { it.contains("120m daily allowance") })
        assertTrue(musicTexts.any { it.contains("Detection Unavailable") })
        assertTrue(musicTexts.any { it.contains("Spotify") })
        assertTrue(musicTexts.any { it.contains("18 Dec, 00:00 IST") })

        // Tasks & Routine college checkpoint section
        val tasksSnap = ScheduleTasksState.Snapshot(
            overview = ScheduleTasksState.OverviewState(
                dateLabel = "2026-12-17",
                verifiedScore = 75,
                provisionalPoints = 0,
                deductionPoints = 0,
                dailyProgressPercent = 60,
                completedCount = 3,
                totalActionableCount = 5,
                strictSessionActive = false,
                strictSessionLabel = "Idle",
                strictSessionDetail = "No active session",
                strictSessionId = "",
                hasUsagePermission = true,
                windowsConnected = true,
                windowsStatusLabel = "Connected",
                windowsPcName = "Workstation",
                windowsConnectionTone = ScheduleTasksState.StatusTone.SUCCESS,
                nextScheduledLabel = "Checkpoint #1"
            ),
            nextAction = ScheduleTasksState.NextActionState(
                hasAction = false,
                activityId = null,
                activityType = "NONE",
                title = "No pending actions",
                scheduledTimeLabel = "",
                deadlineLabel = "",
                countdownLabel = "",
                status = ScheduleTasksState.ActivityStatus.UPCOMING,
                statusBadge = "Clear",
                actionLabel = null,
                isUrgent = false,
                canTriggerAction = false
            ),
            wakeUp = ScheduleTasksState.WakeUpPanelState(
                scheduledTimeLabel = "06:30 AM",
                verificationStateLabel = "Verified",
                tone = ScheduleTasksState.StatusTone.SUCCESS,
                isCompleted = true,
                isSubmittedPending = false,
                isWindowOpen = false,
                eyeScanDone = true,
                eyeScanStatus = "Verified",
                bluetoothDone = true,
                bluetoothLabel = "Verified",
                trackDone = true,
                trackStatus = "Completed",
                trackProgressPercent = 100,
                primaryActionLabel = "View"
            ),
            timeline = emptyList(),
            quickBooking = ScheduleTasksState.QuickBookingSummary(),
            historyGroups = emptyList(),
            rawHistoryCount = 0,
            collegeCheckpoint = cpSnap
        )
        var tasksSubmitTapped = false
        val tasksView = ScheduleTasksUi.createView(
            context = context,
            snapshot = tasksSnap,
            callbacks = ScheduleTasksUi.Callbacks(
                onSubmitCollegeCheckpoint = { tasksSubmitTapped = true }
            )
        )
        val cpSection = tasksView.findViewWithTag<View>("section_college_checkpoints")
        assertNotNull(cpSection)
        val tasksCpBtn = tasksView.findViewWithTag<View>("tasks_submit_college_checkpoint_btn")
        assertNotNull(tasksCpBtn)
        tasksCpBtn!!.performClick()
        assertTrue(tasksSubmitTapped)
    }

    @Test
    fun localDb_r4DisablesActiveStreaksWhilePreservingHistoricalStreakBonusLedger() {
        val today = db.nowDate()
        db.ensureDay(today, false)
        // Insert a historical STREAK_BONUS event into score_events
        val cv = ContentValues().apply {
            put("event_id", "hist_streak_bonus_20261201")
            put("date", today)
            put("is_dev_mode", 0)
            put("timestamp", "${today}T09:00:00+05:30")
            put("event_type", "STREAK_BONUS")
            put("description", "Historical 7-day consistency bonus")
            put("points", 10)
            put("audit_json", "{}")
        }
        val insertedRowId = db.writableDatabase.insert("score_events", null, cv)
        assertTrue("Historical STREAK_BONUS insert must succeed", insertedRowId > 0L)

        assertEquals(0, db.calculateStreakDays(false))
        assertEquals("STARTER", DisciplineScoringRules.evaluateDisciplineLevel(100, currentStreak = 30))
        assertEquals("Consistency bonus awarded", ScheduleTasksState.humanizeEventType("STREAK_BONUS"))

        val events = db.getScoreEvents(today, false)
        var foundHistorical = false
        for (i in 0 until events.length()) {
            val ev = events.getJSONObject(i)
            if (ev.optString("event_id") == "hist_streak_bonus_20261201") {
                foundHistorical = true
                assertEquals(10, ev.optInt("points"))
                assertEquals("STREAK_BONUS", ev.optString("event_type"))
            }
        }
        assertTrue("Historical STREAK_BONUS ledger record must remain readable", foundHistorical)
    }

    private fun collectTexts(root: View): List<String> {
        val out = mutableListOf<String>()
        if (root is TextView && root.visibility == View.VISIBLE) {
            out.add(root.text.toString())
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                out.addAll(collectTexts(root.getChildAt(i)))
            }
        }
        return out
    }
}
