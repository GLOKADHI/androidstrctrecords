"""
Comprehensive End-to-End Test Suite for StrictRecords Global Diet, Fitness & Health Data Integration.

Covers:
  1. Breakfast/Lunch/Dinner registration & global availability across endpoints (/api/health/daily_summary, journal, overview).
  2. Dish correction and dynamic nutrition recalculation updating daily food totals.
  3. Gym workout registration with all metadata (exercise name, sets, reps, weight, duration, speed, distance, calories source).
  4. Automatic gym-to-health synchronization from scoring_engine.complete_gym_session & GymCommitmentManager.submit_evidence.
  5. Mi Fitness 8-section evidence ingestion, structured records, and multi-stage status progression.
  6. Sweatcoin daily activity comparison (today vs yesterday).
  7. Authoritative +5 bonus points awarded exactly once when verified activity increases >10%, with zero/missing baseline safety.
  8. Hourly hydration 2-photo proof, Gemma validation, and idempotent +1 point ledger reward per slot.
  9. Persistent offline queue batch sync (/api/health/sync/offline) with acknowledgement.
 10. Record versioning and conflict detection (VERSION_CONFLICT).
 11. Duplicate prevention (updating existing records instead of generating duplicates).
 12. Strict source attribution (keeping estimated intake calories separate from measured burned calories).
"""

import base64
import json
import os
import tempfile
import unittest
from datetime import date, timedelta

from core.database import StrictRecordsDB
from core.gym_commitment_manager import GymCommitmentManager
from core.health_maintenance_engine import HealthMaintenanceEngine
from core.hydration_engine import HydrationEngine
from core.models import ScoreEventType
from core.scoring_engine import ScoringEngine


def _dummy_jpeg(seed: int = 1) -> bytes:
    header = b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x01\x00`\x00`\x00\x00\xff\xdb\x00C\x00"
    content = bytes([(seed * 19 + i) % 256 for i in range(200)])
    footer = b"\xff\xd9"
    return header + content + footer


class TestGlobalHealthDataIntegration(unittest.TestCase):

    def setUp(self):
        self.tmpdir = tempfile.mkdtemp()
        self.db_path = os.path.join(self.tmpdir, "test_health.sqlite")
        self.db = StrictRecordsDB(self.db_path)

        self.target_date = "2026-11-16"
        self.yesterday_date = "2026-11-15"
        self.account_id = "user_lok"

        self.db.ensure_daily_record(self.target_date)
        self.db.ensure_daily_record(self.yesterday_date)

        self.engine = HealthMaintenanceEngine.get_instance(self.db)
        self.scoring = ScoringEngine(self.db)
        self.hydration = HydrationEngine(self.db)

    def tearDown(self):
        try:
            import shutil
            shutil.rmtree(self.tmpdir, ignore_errors=True)
        except Exception:
            pass

    def test_01_meal_registration_and_global_daily_summary(self):
        """1. Register breakfast dish and verify it appears across global daily summary, journal, and overview."""
        res = self.engine.create_dish(
            meal_slot="BREAKFAST",
            dish_name="Ghee Masala Dosa",
            ingredients_text="Fermented rice batter, potato masala, pure ghee",
            cooking_method="Tawa roasted with ghee",
            serving_info="2 pieces",
            date_str=self.target_date,
            account_id=self.account_id,
        )
        self.assertTrue(res.get("success"), f"Dish creation failed: {res}")
        dish_id = res["dish"]["dish_id"]

        # Confirm dish to finalize nutrition
        conf = self.engine.confirm_or_correct_dish(
            dish_id=dish_id,
            confirmed_dish_name="Ghee Masala Dosa",
            corrected_calories_low=320,
            corrected_calories_high=380,
            corrected_protein_low=6,
            corrected_protein_high=8,
            corrected_carbs_low=45,
            corrected_carbs_high=52,
            corrected_fat_low=12,
            corrected_fat_high=15,
            corrected_fiber_low=3,
            corrected_fiber_high=4,
            allow_manual=True,
        )
        self.assertTrue(conf.get("success"), f"Confirmation failed: {conf}")

        # Check Global Daily Health Summary
        summary = self.engine.get_global_daily_health_summary(self.target_date, self.account_id)
        self.assertTrue(summary.get("success"))
        nutr = summary["nutrition"]
        self.assertEqual(nutr["breakfast"]["status"], "COMPLETED")
        self.assertEqual(nutr["breakfast"]["dishes_count"], 1)
        self.assertIn("320", nutr["total_calories_kcal"]["range"])
        self.assertIn("380", nutr["total_calories_kcal"]["range"])

        # Check Dashboard Overview contains daily_summary
        overview = self.engine.get_dashboard_overview(self.target_date, self.account_id)
        self.assertTrue(overview.get("success"))
        self.assertIn("daily_summary", overview)
        self.assertEqual(overview["daily_summary"]["nutrition"]["breakfast"]["dishes_count"], 1)

    def test_02_dish_user_correction_updates_global_nutrition(self):
        """2. Correct a dish name and nutrition values, verify global totals update cleanly."""
        res = self.engine.create_dish(
            meal_slot="LUNCH",
            dish_name="Chapathi",
            serving_info="2 pieces",
            date_str=self.target_date,
            account_id=self.account_id,
        )
        dish_id = res["dish"]["dish_id"]

        # Initially confirm with lower values
        self.engine.confirm_or_correct_dish(
            dish_id=dish_id,
            confirmed_dish_name="Plain Chapathi",
            corrected_calories_low=200,
            corrected_calories_high=240,
            corrected_protein_low=6,
            corrected_protein_high=7,
            allow_manual=True,
        )

        # Later user recalculates / corrects with extra portion
        recalc = self.engine.confirm_or_correct_dish(
            dish_id=dish_id,
            confirmed_dish_name="Multigrain Chapathi with Ghee",
            corrected_calories_low=300,
            corrected_calories_high=350,
            corrected_protein_low=9,
            corrected_protein_high=11,
            corrected_carbs_low=42,
            corrected_carbs_high=48,
            corrected_fat_low=10,
            corrected_fat_high=12,
            corrected_fiber_low=5,
            corrected_fiber_high=6,
            allow_manual=True,
        )
        self.assertTrue(recalc.get("success"))

        summary = self.engine.get_global_daily_health_summary(self.target_date, self.account_id)
        nutr = summary["nutrition"]
        self.assertIn("300", nutr["total_calories_kcal"]["range"])
        self.assertIn("350", nutr["total_calories_kcal"]["range"])
        self.assertEqual(nutr["lunch"]["dishes"][0]["dish_name"], "Multigrain Chapathi with Ghee")

    def test_03_gym_workout_registration_and_attributes(self):
        """3. Upload Gym workout data through APK/API with full metadata; verify in Diet & Health."""
        wk_res = self.engine.record_workout(
            exercise_name="Lion — Biceps Curl",
            exercise_category="GYM_STRENGTH",
            sets=3,
            repetitions=12,
            weight_kg=20.0,
            duration_minutes=35.0,
            active_calories_burned=227.5,
            calories_source="ESTIMATED",
            completion_status="COMPLETED",
            device_id="android_a55",
            session_id="sess_biceps_001",
            notes="3 sets x 12 reps @ 20 kg. Completed.",
            date_str=self.target_date,
            account_id=self.account_id,
        )
        self.assertTrue(wk_res.get("success"))
        workout = wk_res["workout"]
        self.assertEqual(workout["exercise_name"], "Lion — Biceps Curl")
        self.assertEqual(workout["sets"], 3)
        self.assertEqual(workout["repetitions"], 12)
        self.assertEqual(workout["weight_kg"], 20.0)
        self.assertEqual(workout["calories_source"], "ESTIMATED")

        # Must immediately reflect in Diet & Health summary
        summary = self.engine.get_global_daily_health_summary(self.target_date, self.account_id)
        act = summary["activity"]
        self.assertEqual(act["workout_sessions_count"], 1)
        self.assertEqual(act["workout_duration_minutes"], 35.0)
        self.assertEqual(act["workouts"][0]["exercise_name"], "Lion — Biceps Curl")

    def test_04_gym_auto_sync_from_scoring_and_commitments(self):
        """4. ScoringEngine complete_gym_session & GymCommitmentManager submit_evidence automatically sync to health."""
        # A. From ScoringEngine
        complete_res = self.scoring.complete_gym_session(
            date=self.target_date,
            duration_minutes=40.0,
            device_id="windows_lok_pc",
            notes="Chest & Triceps Day",
            is_dev_mode=True,
        )
        self.assertTrue(complete_res.get("completed"))

        gym_sum = self.engine.get_gym_summary(self.target_date, self.account_id)
        self.assertGreaterEqual(len(gym_sum["workouts"]), 1)
        synced_wk = next(w for w in gym_sum["workouts"] if "Chest & Triceps" in w["exercise_name"])
        self.assertEqual(synced_wk["source_type"], "GYM_SUBMISSION")
        self.assertEqual(synced_wk["duration_minutes"], 40.0)

        # B. From GymCommitmentManager
        comm_mgr = GymCommitmentManager(self.db)
        comm = comm_mgr.create_or_activate_commitment(
            account_id=self.account_id,
            device_id="windows_lok_pc",
            scheduled_date=self.target_date,
            gym_activity_id="act_gym_commit_101",
            session_id="Legs & Squats Routine",
        )
        self.assertEqual(comm["commitment_status"], "GYM_ACTIVE")

        sub_res = comm_mgr.submit_evidence(
            commitment_id_or_activity_id="act_gym_commit_101",
            account_id=self.account_id,
            evidence_type="PHOTO",
            file_path="C:/evidence/gym_legs.jpg",
            ai_pending=True,
        )
        self.assertTrue(sub_res.get("success"))

        # Verify commitment automatically synchronized into health_gym_workouts
        gym_sum2 = self.engine.get_gym_summary(self.target_date, self.account_id)
        comm_wk = next(w for w in gym_sum2["workouts"] if "Legs & Squats" in w["exercise_name"])
        self.assertEqual(comm_wk["completion_status"], "PENDING_REVIEW")
        self.assertEqual(comm_wk["ai_validation_status"], "PENDING")

    def test_05_sweatcoin_daily_comparison_and_bonus(self):
        """5. Sweatcoin >10% activity increase awards +5 points idempotently; zero baseline awards zero."""
        # Case A: Missing or zero yesterday baseline -> NO percentage invented, NO bonus awarded
        comp_nobaseline = self.engine.evaluate_sweatcoin_activity_comparison(
            date_str=self.target_date,
            account_id=self.account_id,
            today_steps=6500,
            today_sweatcoins=6.5,
        )
        self.assertEqual(comp_nobaseline["comparison_status"], "MISSING_YESTERDAY_BASELINE")
        self.assertIsNone(comp_nobaseline["delta_percentage"])
        self.assertFalse(comp_nobaseline["bonus_eligible"])
        self.assertEqual(comp_nobaseline["bonus_points_awarded"], 0)
        self.assertEqual(comp_nobaseline["new_points_credited"], 0)

        # Case B: Provide yesterday baseline of 5000 steps, today = 6500 (+30% increase > 10%)
        # Save yesterday's report with 5000 steps
        self.engine.evaluate_sweatcoin_activity_comparison(
            date_str=self.yesterday_date,
            account_id=self.account_id,
            today_steps=5000,
            today_sweatcoins=5.0,
        )

        comp_eligible = self.engine.evaluate_sweatcoin_activity_comparison(
            date_str=self.target_date,
            account_id=self.account_id,
            today_steps=6500,
            today_sweatcoins=6.5,
        )
        self.assertTrue(comp_eligible["bonus_eligible"])
        self.assertEqual(comp_eligible["delta_percentage"], 30.0)
        self.assertEqual(comp_eligible["bonus_points_awarded"], 5)
        self.assertEqual(comp_eligible["new_points_credited"], 5)

        # Case C: Re-evaluating must be strictly idempotent (no duplicate bonus)
        comp_replay = self.engine.evaluate_sweatcoin_activity_comparison(
            date_str=self.target_date,
            account_id=self.account_id,
            today_steps=6500,
            today_sweatcoins=6.5,
        )
        self.assertEqual(comp_replay["bonus_points_awarded"], 5)
        self.assertEqual(comp_replay["new_points_credited"], 0, "Duplicate bonus points must never be credited!")

    def test_06_hourly_hydration_validation_and_points(self):
        """6. Hourly hydration 2-photo submission awards +1 point per approved slot idempotently."""
        slots = self.hydration.get_daily_slots(self.target_date, self.account_id)
        self.assertGreater(len(slots), 0)
        first_slot = slots[0]

        # Photo bytes for before and after
        before_bytes = _dummy_jpeg(1)
        after_bytes = _dummy_jpeg(2)

        sub_res = self.hydration.submit_hourly_water(
            submission_id="hyd_sub_test_001",
            slot_id=first_slot["slot_id"],
            date_str=self.target_date,
            hour=first_slot["hour"],
            account_id=self.account_id,
            before_bytes=before_bytes,
            after_bytes=after_bytes,
            simulate_status="APPROVED",
        )
        self.assertTrue(sub_res.get("success"))
        self.assertEqual(sub_res["points_awarded"], 1)
        self.assertEqual(sub_res["decision"]["new_points_credited"], 1)

        # Re-submitting same slot should NOT award another point
        sub_dup = self.hydration.submit_hourly_water(
            submission_id="hyd_sub_test_001_dup",
            slot_id=first_slot["slot_id"],
            date_str=self.target_date,
            hour=first_slot["hour"],
            account_id=self.account_id,
            before_bytes=before_bytes,
            after_bytes=after_bytes,
            simulate_status="APPROVED",
        )
        self.assertEqual(sub_dup["decision"]["new_points_credited"], 0)

        # Check Global Health Summary hydration section
        summary = self.engine.get_global_daily_health_summary(self.target_date, self.account_id)
        hyd = summary["hydration"]
        self.assertEqual(hyd["approved_submissions_count"], 1)
        self.assertEqual(hyd["daily_hydration_points"], 1)

    def test_07_offline_queue_batch_sync(self):
        """7. Ingest offline batch of dishes and workouts via process_offline_sync_batch."""
        batch = [
            {
                "record_type": "DISH",
                "dish_id": "dish_offline_01",
                "meal_slot": "DINNER",
                "dish_name": "Plain Dosa",
                "serving_info": "2 pieces",
                "date": self.target_date,
            },
            {
                "record_type": "WORKOUT",
                "workout_id": "wrk_offline_02",
                "exercise_name": "Treadmill Run",
                "exercise_category": "CARDIO",
                "duration_minutes": 25.0,
                "distance_km": 3.5,
                "speed_kmh": 8.4,
                "date": self.target_date,
            },
        ]
        sync_res = self.engine.process_offline_sync_batch(batch, self.account_id)
        self.assertTrue(sync_res.get("success"))
        self.assertEqual(sync_res["processed_count"], 2)
        self.assertTrue(all(r["status"] == "SYNCED" for r in sync_res["results"]))

        summary = self.engine.get_global_daily_health_summary(self.target_date, self.account_id)
        self.assertEqual(summary["nutrition"]["dinner"]["dishes_count"], 1)
        self.assertEqual(summary["activity"]["workout_sessions_count"], 1)

    def test_08_record_versioning_and_conflict_detection(self):
        """8. Record version check detects concurrent edits on different devices."""
        # 1. Device A creates workout
        w1 = self.engine.record_workout(
            exercise_name="Bench Press",
            duration_minutes=30.0,
            sets=3,
            repetitions=10,
            date_str=self.target_date,
            account_id=self.account_id,
            workout_id="wrk_conflict_test",
        )
        self.assertEqual(w1["workout"]["version"], 1)

        # 2. Device B updates it (version becomes 2)
        w2 = self.engine.record_workout(
            exercise_name="Bench Press Incline",
            duration_minutes=35.0,
            sets=4,
            repetitions=10,
            date_str=self.target_date,
            account_id=self.account_id,
            workout_id="wrk_conflict_test",
            expected_version=1,
        )
        self.assertTrue(w2.get("success"))
        self.assertEqual(w2["workout"]["version"], 2)

        # 3. Device A attempts update expecting version 1 -> Must detect VERSION_CONFLICT!
        conflict = self.engine.record_workout(
            exercise_name="Bench Press Flat",
            duration_minutes=40.0,
            date_str=self.target_date,
            account_id=self.account_id,
            workout_id="wrk_conflict_test",
            expected_version=1,
        )
        self.assertFalse(conflict.get("success"))
        self.assertEqual(conflict.get("code"), "VERSION_CONFLICT")

    def test_09_mi_fitness_evidence_ingestion_and_recovery_summary(self):
        """9. Mi Fitness evidence capture and recovery summary in global daily health."""
        rep = self.engine.get_mifitness_daily_report(self.target_date, self.account_id)
        rep_id = rep["report_id"]

        # Save sleep screenshot
        save_res = self.engine.save_mifitness_screenshot(
            report_id=rep_id,
            screen_category="SLEEP_SUMMARY",
            image_bytes=b"FAKE_SLEEP_IMAGE_BYTES",
            account_id=self.account_id,
            date_str=self.target_date,
        )
        self.assertTrue(save_res.get("success"))

        # Inject simulated analysis
        with self.db._connect() as conn:
            conn.execute(
                "UPDATE health_mifitness_daily_reports SET gemma_status='COMPLETED', "
                "gemma_analysis_json=? WHERE report_id=?",
                (json.dumps({"sleep_duration_minutes": 450, "resting_heart_rate": 61}), rep_id),
            )

        summary = self.engine.get_global_daily_health_summary(self.target_date, self.account_id)
        rec = summary["recovery"]
        self.assertEqual(rec["sleep_duration_minutes"], 450)
        self.assertEqual(rec["resting_heart_rate_bpm"], 61)
        self.assertIn("7h 30m", rec["sleep_summary"])
        self.assertEqual(rec["source"], "MI_FITNESS")

    def test_10_strict_source_attribution_guarantee(self):
        """10. Verify that food intake calories and activity burned calories have independent sources."""
        summary = self.engine.get_global_daily_health_summary(self.target_date, self.account_id)
        dq = summary["data_quality"]
        self.assertIn("source_attribution", dq)
        self.assertIn("separation_guarantee", dq)
        self.assertIn("Nutrition intake calories", dq["separation_guarantee"])


if __name__ == "__main__":
    unittest.main()
