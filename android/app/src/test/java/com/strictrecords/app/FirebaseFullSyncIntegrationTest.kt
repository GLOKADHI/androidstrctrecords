package com.strictrecords.app

import android.app.Activity
import android.content.ContentValues
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FirebaseFullSyncIntegrationTest {

    private lateinit var activity: Activity
    private lateinit var db: StrictRecordsLocalDb

    @Before
    fun setUp() {
        StrictRecordsLocalDb.resetForTesting()
        activity = Robolectric.buildActivity(Activity::class.java).create().resume().get()
        db = StrictRecordsLocalDb.getInstance(activity)
        // Ensure unit tests never mutate any live LAN PC database
        db.writableDatabase.delete("device_registration", null, null)
        db.writableDatabase.insert(
            "device_registration",
            null,
            ContentValues().apply {
                put("device_id", "test_android_unit")
                put("server_endpoint", "http://127.0.0.1:59999")
                put("device_token", "unit_test_tok")
                put("account_id", "user_lok")
                put("status", "REGISTERED")
            }
        )
        db.writableDatabase.delete("score_events", null, null)
        db.writableDatabase.delete("proof_reviews", null, null)
        db.writableDatabase.delete(SupabaseOutboxStore.TABLE_OUTBOX, null, null)
        db.setConfigValue("local_ledger_generation_prod", "1", syncToCloud = false)
        db.setConfigValue("firebase_initial_backfill_done_ws_user_lok", "", syncToCloud = false)
        VerifiedPlacesManager.savePlacesLocal(activity, emptyList())
    }

    @After
    fun tearDown() {
        StrictRecordsLocalDb.resetForTesting()
    }

    @Test
    fun `addScoreEvent enqueues firebase point transaction and profile summary`() {
        val today = db.nowDate()
        val evId = "se_unit_water_1"
        db.addScoreEvent(
            date = today,
            isDevMode = false,
            eventType = "HOURLY_WATER_INTAKE",
            description = "Water verified",
            points = 1,
            audit = JSONObject().put("event_id", evId).put("transaction_id", evId)
        )

        val pending = SupabaseOutboxStore.getPendingBatch(db, limit = 50)
        assertTrue(pending.any { it.entityTable == "points_transactions" && it.entityKey == evId })
        assertTrue(pending.any { it.entityTable == "meta" && it.entityKey == "profile" })
    }

    @Test
    fun `points reset bumps generation enqueues reset marker and blocks stale remote transactions`() {
        val today = db.nowDate()
        db.addScoreEvent(
            date = today,
            isDevMode = false,
            eventType = "HOURLY_WATER_INTAKE",
            description = "Before reset",
            points = 1,
            audit = JSONObject().put("event_id", "se_old_1")
        )
        assertTrue(db.getScore(today, false) >= 1)

        val res = db.executeAtomicFullPointsReset(targetGeneration = 3, isDevMode = false, reason = "Unit test reset")
        assertTrue(res.optBoolean("success", false))
        assertEquals(0, db.getScore(today, false))

        val pending = SupabaseOutboxStore.getPendingBatch(db, limit = 50)
        assertTrue(pending.any { it.entityTable == "points_transactions" && it.entityKey == "se_reset_gen_3" })
        assertTrue(pending.any { it.entityTable == "meta" && it.entityKey == "profile" })

        // Stale remote transaction from older generation (gen=2 < 3) must be rejected
        val acceptedStale = FirebaseFirestoreSyncEngine.applyRemotePointTransaction(
            db,
            JSONObject().apply {
                put("event_id", "se_stale_gen2")
                put("tx_date", today)
                put("event_type", "HOURLY_WATER_INTAKE")
                put("points", 1)
                put("ledger_generation", 2)
            }
        )
        assertFalse(acceptedStale)
        assertEquals(0, db.getScore(today, false))

        // Fresh transaction matching generation 3 is accepted
        val acceptedFresh = FirebaseFirestoreSyncEngine.applyRemotePointTransaction(
            db,
            JSONObject().apply {
                put("event_id", "se_fresh_gen3")
                put("tx_date", today)
                put("event_type", "HOURLY_WATER_INTAKE")
                put("points", 1)
                put("ledger_generation", 3)
            }
        )
        assertTrue(acceptedFresh)
        assertEquals(1, db.getScore(today, false))
    }

    @Test
    fun `remote approved evidence unlocks verified points even without local jpeg copy`() {
        val today = db.nowDate()
        FirebaseFirestoreSyncEngine.applyRemoteEvidence(
            db,
            JSONObject().apply {
                put("evidence_id", "ev_cloud_study_1")
                put("submission_id", "sub_cloud_study_1")
                put("date", today)
                put("task_code", "HOURLY")
                put("validation_status", "APPROVED")
                put("points_awarded", 2)
                put("storage_path", "evidence/user_lok/$today/sub_cloud_study_1.jpg")
            }
        )
        assertTrue(db.hasApprovedRetainedProof("ev_cloud_study_1"))

        val inserted = FirebaseFirestoreSyncEngine.applyRemotePointTransaction(
            db,
            JSONObject().apply {
                put("event_id", "se_cloud_study_1")
                put("tx_date", today)
                put("event_type", "PROOF_APPROVED")
                put("points", 2)
                put("ledger_generation", db.getLocalLedgerGeneration(false))
                put("audit", JSONObject().put("evidence_id", "ev_cloud_study_1"))
            }
        )
        assertTrue(inserted)
        assertEquals(2, db.getScore(today, false))
    }

    @Test
    fun `remote health domain record syncs verified places upsert and delete`() {
        FirebaseFirestoreSyncEngine.applyRemoteHealthDomainRecord(
            activity,
            db,
            JSONObject().apply {
                put("record_type", "verified_place")
                put("entity_key", "verified_place_sathyabama_1")
                put("place_id", "sathyabama_1")
                put("place_name", "Sathyabama Campus")
                put("category", "COLLEGE")
                put("latitude", 12.8731)
                put("longitude", 80.2219)
            }
        )
        val places = VerifiedPlacesManager.getSavedPlaces(activity)
        assertEquals(1, places.size)
        assertEquals("Sathyabama Campus", places[0].placeName)

        FirebaseFirestoreSyncEngine.applyRemoteHealthDomainRecord(
            activity,
            db,
            JSONObject().apply {
                put("record_type", "verified_place")
                put("entity_key", "verified_place_sathyabama_1")
                put("place_id", "sathyabama_1")
                put("is_deleted", true)
            }
        )
        assertTrue(VerifiedPlacesManager.getSavedPlaces(activity).isEmpty())
    }

    @Test
    fun `uploadProofAndSync and initial backfill seed existing local records idempotently`() {
        val today = db.nowDate()
        val f = File(activity.cacheDir, "proof_sample.jpg").apply { writeBytes("sample-jpg".toByteArray()) }
        val uploadThread = Thread {
            FirebaseFirestoreSyncEngine.uploadProofAndSync(
                context = activity,
                submissionId = "sub_local_99",
                evidenceId = "ev_local_99",
                date = today,
                taskCode = "HOURLY",
                validationStatus = "APPROVED",
                pointsAwarded = 2,
                localFiles = listOf(f)
            )
        }
        uploadThread.start()
        uploadThread.join(5000)
        assertTrue(SupabaseOutboxStore.getPendingBatch(db, limit = 50).any {
            it.entityTable == "evidence" && it.entityKey == "sub_local_99"
        })

        db.addScoreEvent(
            date = today,
            isDevMode = false,
            eventType = "HOURLY_WATER_INTAKE",
            description = "Seeded water",
            points = 1,
            audit = JSONObject().put("event_id", "se_seed_1")
        )
        VerifiedPlacesManager.savePlacesLocal(
            activity,
            listOf(
                VerifiedPlacesManager.VerifiedPlace(
                    placeId = "place_seed_1",
                    accountId = "user_lok",
                    placeName = "Library",
                    category = VerifiedPlacesManager.PlaceCategory.CUSTOM,
                    latitude = 12.9,
                    longitude = 80.1,
                    geofenceRadiusMeters = 250.0,
                    gpsAccuracyMeters = 10.0,
                    confirmedAt = db.nowIso(),
                    lastVerifiedAt = db.nowIso(),
                    userId = "user_lok",
                    deviceId = "test_android_unit"
                )
            )
        )

        val firstSeeded = FirebaseFirestoreSyncEngine.seedInitialLocalSyncBackfill(activity)
        val secondSeeded = FirebaseFirestoreSyncEngine.seedInitialLocalSyncBackfill(activity)
        assertTrue(firstSeeded >= 2)
        assertEquals(0, secondSeeded)
        assertTrue(SupabaseOutboxStore.getPendingBatch(db, limit = 50).any {
            it.entityTable == "health_domain_records" && it.entityKey == "verified_place_place_seed_1"
        })
    }
}
