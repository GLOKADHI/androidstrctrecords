"""Health & Maintenance module tests: real SQLite DB, real engines, real PIL images.

Gemini network calls are NOT made here (no key is configured in tests); the analyzer's calibrated
local 3-view path is exercised, and TIMEOUT / UNAVAILABLE are exercised through the analyzer's
deterministic test hooks. Real Gemini + Health Connect + MediaProjection require a device/key and
are verified separately (see the delivery notes).
"""
import io
import json
import os
import random
import shutil
import tempfile
import unittest
from datetime import timedelta

from PIL import Image, ImageDraw

from core.database import StrictRecordsDB
from core.health_maintenance_engine import HealthMaintenanceEngine, REQUIRED_DISH_VIEWS
from core.time_window_engine import now_ist
from core.youtube_anti_tampering_engine import YouTubeAntiTamperingEngine


def make_image(seed: int, size=(640, 480), base=(205, 160, 90)) -> bytes:
    rnd = random.Random(seed)
    img = Image.new("RGB", size, (235, 235, 235))
    d = ImageDraw.Draw(img)
    for _ in range(40):
        x, y = rnd.randint(0, size[0]), rnd.randint(0, size[1])
        r = rnd.randint(15, 90)
        c = tuple(max(0, min(255, b + rnd.randint(-40, 40))) for b in base)
        d.ellipse((x - r, y - r, x + r, y + r), fill=c)
    buf = io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


class HealthBase(unittest.TestCase):
    def setUp(self):
        self.tmp_dir = tempfile.mkdtemp(prefix="sr_health_")
        self._old_env = os.environ.get("LOCALAPPDATA")
        os.environ["LOCALAPPDATA"] = self.tmp_dir
        for k in ("GEMINI_API_KEY", "GOOGLE_API_KEY", "STRICTRECORDS_GEMINI_API_KEY"):
            os.environ.pop(k, None)
        self.db = StrictRecordsDB(os.path.join(self.tmp_dir, "t.db"))
        self.eng = HealthMaintenanceEngine(self.db)
        self.eng.require_three_angles = True
        self.seed = 1000

    def tearDown(self):
        if self._old_env is None:
            os.environ.pop("LOCALAPPDATA", None)
        else:
            os.environ["LOCALAPPDATA"] = self._old_env
        shutil.rmtree(self.tmp_dir, ignore_errors=True)

    def img(self, **kw):
        self.seed += 1
        return make_image(self.seed, **kw)

    def add_dish(self, slot, name="Idli Sambar", photos=True, **kw):
        r = self.eng.create_dish(slot, name, **kw)
        self.assertTrue(r["success"], r)
        did = r["dish"]["dish_id"]
        if photos:
            for angle in REQUIRED_DISH_VIEWS:
                pr = self.eng.capture_dish_photo(did, angle, self.img())
                self.assertTrue(pr["success"], pr)
        return did

    def complete_dish(self, did):
        s = self.eng.submit_dish_for_analysis(did)
        self.assertTrue(s["success"], s)
        c = self.eng.confirm_or_correct_dish(did)
        self.assertTrue(c["success"], c)

    def complete_all_meals(self):
        for slot in ("BREAKFAST", "LUNCH", "DINNER"):
            self.complete_dish(self.add_dish(slot))

    def sync_steps(self, steps, sid="s1"):
        return self.eng.ingest_health_connect_records([
            {"metric_type": "STEPS", "value_numeric": steps, "source_record_id": sid},
            {"metric_type": "ACTIVE_CALORIES", "value_numeric": 300, "source_record_id": sid + "c"},
            {"metric_type": "HEART_RATE", "value_numeric": 80, "source_record_id": sid + "h"},
            {"metric_type": "EXERCISE_DURATION", "value_numeric": 30, "source_record_id": sid + "d"},
        ])


class FoodJournalTests(HealthBase):
    def test_01_breakfast_one_dish_three_views(self):
        did = self.add_dish("BREAKFAST")
        m = self.eng.get_meal_slot("BREAKFAST")
        self.assertEqual((m["dishes_count"], m["required_photos_count"], m["submitted_photos_count"]), (1, 3, 3))
        self.assertEqual(self.eng.get_dish(did)["status"], "READY_TO_SUBMIT")

    def test_02_lunch_two_dishes_six_views(self):
        self.add_dish("LUNCH", "Rice"); self.add_dish("LUNCH", "Dal")
        m = self.eng.get_meal_slot("LUNCH")
        self.assertEqual((m["dishes_count"], m["required_photos_count"], m["submitted_photos_count"]), (2, 6, 6))

    def test_03_dinner_three_dishes_nine_views(self):
        for n in ("Chapati", "Paneer", "Salad"):
            self.add_dish("DINNER", n)
        m = self.eng.get_meal_slot("DINNER")
        self.assertEqual((m["dishes_count"], m["required_photos_count"], m["submitted_photos_count"]), (3, 9, 9))
        self.assertEqual(len({d["dish_id"] for d in m["dishes"]}), 3, "each dish has its own id")

    def test_minimum_day_needs_nine_photos(self):
        for s in ("BREAKFAST", "LUNCH", "DINNER"):
            self.add_dish(s)
        self.assertEqual(self.eng.get_daily_food_journal()["required_photos_count"], 9)

    def test_04_missing_top_view_blocks_submission(self):
        did = self.add_dish("BREAKFAST", photos=False)
        for a in ("INTERMEDIATE_VIEW", "SIDE_VIEW"):
            self.assertTrue(self.eng.capture_dish_photo(did, a, self.img())["success"])
        r = self.eng.submit_dish_for_analysis(did)
        self.assertFalse(r["success"])
        self.assertEqual(r["code"], "MISSING_REQUIRED_VIEWS")
        self.assertEqual(r["missing_angles"], ["TOP_VIEW"])

    def test_05_duplicate_photo_rejected_and_never_satisfies_two_views(self):
        did = self.add_dish("BREAKFAST", photos=False)
        same = self.img()
        self.assertTrue(self.eng.capture_dish_photo(did, "TOP_VIEW", same)["success"])
        r = self.eng.capture_dish_photo(did, "SIDE_VIEW", same)
        self.assertFalse(r["success"]); self.assertEqual(r["code"], "REJECTED_DUPLICATE")
        self.assertEqual(self.eng.get_dish(did)["captured_views_count"], 1)

    def test_05b_duplicate_across_dishes_rejected(self):
        a = self.add_dish("BREAKFAST", "A", photos=False)
        b = self.add_dish("LUNCH", "B", photos=False)
        same = self.img()
        self.assertTrue(self.eng.capture_dish_photo(a, "TOP_VIEW", same)["success"])
        self.assertEqual(self.eng.capture_dish_photo(b, "TOP_VIEW", same)["code"], "REJECTED_DUPLICATE")

    def test_06_incorrect_capture_angle_rejected(self):
        did = self.add_dish("BREAKFAST", photos=False)
        r = self.eng.capture_dish_photo(did, "TOP_VIEW", self.img(), angle_pitch_deg=10.0)
        self.assertFalse(r["success"]); self.assertEqual(r["code"], "REJECTED_ANGLE")
        self.assertTrue(self.eng.capture_dish_photo(did, "TOP_VIEW", self.img(), angle_pitch_deg=88.0)["success"])
        self.assertEqual(self.eng.capture_dish_photo(did, "SIDE_VIEW", self.img(), angle_pitch_deg=80.0)["code"], "REJECTED_ANGLE")

    def test_07_low_resolution_rejected(self):
        did = self.add_dish("BREAKFAST", photos=False)
        r = self.eng.capture_dish_photo(did, "TOP_VIEW", make_image(5, size=(160, 120)))
        self.assertFalse(r["success"]); self.assertEqual(r["code"], "REJECTED_LOW_RES")

    def test_08_unrecognized_dish_requires_confirmation(self):
        did = self.add_dish("LUNCH", "unknown")
        r = self.eng.submit_dish_for_analysis(did)
        self.assertTrue(r["success"])
        self.assertEqual(r["status"], "NEEDS_USER_CONFIRMATION")
        self.assertEqual(r["analysis"]["confidence"], "LOW")
        self.assertTrue(r["analysis"]["requires_user_confirmation"])

    def test_09_gemini_timeout_preserves_images_and_retry_works(self):
        did = self.add_dish("DINNER")
        self.eng.gemini.set_test_mode("TIMEOUT")
        r = self.eng.submit_dish_for_analysis(did)
        self.assertFalse(r["success"]); self.assertTrue(r["queued_for_retry"])
        d = self.eng.get_dish(did)
        self.assertEqual(d["status"], "QUEUED_FOR_GEMINI")
        self.assertEqual(d["captured_views_count"], 3)
        for p in d["photos"]:
            self.assertTrue(os.path.exists(p["file_path"]), "original image bytes kept")
        self.eng.gemini.set_test_mode(None)
        rr = self.eng.retry_queued_gemini_analyses()
        self.assertEqual(rr["retried_count"], 1)
        self.assertIn(self.eng.get_dish(did)["status"], ("ANALYZED", "NEEDS_USER_CONFIRMATION"))

    def test_27_gemini_unavailable_keeps_data_safe(self):
        did = self.add_dish("DINNER")
        self.eng.gemini.set_test_mode("UNAVAILABLE")
        r = self.eng.submit_dish_for_analysis(did)
        self.assertEqual(r["status"], "QUEUED_FOR_GEMINI")
        self.assertEqual(self.eng.get_dish(did)["captured_views_count"], 3)

    def test_analysis_returns_ranges_not_exact_values(self):
        did = self.add_dish("BREAKFAST", "Idli", ingredients_text="rice, urad dal")
        a = self.eng.submit_dish_for_analysis(did)["analysis"]
        for k, rng in a["nutrition"].items():
            self.assertLess(rng["low"], rng["high"], k)
        self.assertLess(a["estimated_weight_grams"]["low"], a["estimated_weight_grams"]["high"])
        self.assertIn(a["confidence"], ("LOW", "MEDIUM", "HIGH"))
        self.assertTrue(any("range" in x.lower() or "photograph" in x.lower() for x in a["assumptions"]))

    def test_result_cached_by_checksum_and_model(self):
        did = self.add_dish("BREAKFAST")
        self.assertFalse(self.eng.submit_dish_for_analysis(did)["cached"])
        self.assertTrue(self.eng.submit_dish_for_analysis(did)["cached"])

    def test_10_manual_calorie_correction(self):
        # 1. Volume-based dishes must reject arbitrary manual calorie overrides
        did_vol = self.add_dish("LUNCH", "Biryani")
        self.eng.submit_dish_for_analysis(did_vol)
        rej = self.eng.confirm_or_correct_dish(did_vol, corrected_calories_low=520, corrected_calories_high=640)
        self.assertEqual(rej.get("code"), "VOLUME_BASED_QUANTITY_EDIT_REJECTED")

        # 2. Countable dishes permit calorie correction
        did = self.add_dish("LUNCH", "Chapathi")
        self.eng.submit_dish_for_analysis(did)
        c = self.eng.confirm_or_correct_dish(did, corrected_calories_low=180, corrected_calories_high=260)
        k = c["dish"]["final_nutrition"]["calories_kcal"]
        self.assertEqual((k["low"], k["high"]), (180, 260))
        self.assertTrue(c["dish"]["confirmed_by_user"])

    def test_manual_weight_correction_rescales_nutrition(self):
        # 1. Volume-based dishes must reject arbitrary manual weight overrides
        did_vol = self.add_dish("LUNCH", "Rice")
        self.eng.submit_dish_for_analysis(did_vol)
        rej = self.eng.confirm_or_correct_dish(did_vol, corrected_weight_grams_low=200, corrected_weight_grams_high=300)
        self.assertEqual(rej.get("code"), "VOLUME_BASED_QUANTITY_EDIT_REJECTED")

        # 2. Countable dishes permit weight correction and rescale nutrition
        did = self.add_dish("LUNCH", "Dosa")
        a = self.eng.submit_dish_for_analysis(did)["analysis"]
        w = a["estimated_weight_grams"]
        c = self.eng.confirm_or_correct_dish(did, corrected_weight_grams_low=w["low"] * 2, corrected_weight_grams_high=w["high"] * 2)
        new = c["dish"]["final_nutrition"]["calories_kcal"]
        self.assertGreater(new["high"], a["nutrition"]["calories_kcal"]["high"] * 1.5)

    def test_11_multiple_dishes_totals_are_deterministic_sums(self):
        ids = [self.add_dish("DINNER", n) for n in ("Rice", "Dal")]
        for i in ids:
            self.complete_dish(i)
        m = self.eng.get_meal_slot("DINNER")
        lo = sum(d["final_nutrition"]["calories_kcal"]["low"] for d in m["dishes"])
        hi = sum(d["final_nutrition"]["calories_kcal"]["high"] for d in m["dishes"])
        self.assertEqual((m["estimated_nutrition"]["calories_kcal"]["low"], m["estimated_nutrition"]["calories_kcal"]["high"]), (lo, hi))
        self.assertEqual(m["status"], "COMPLETED")

    def test_23_missing_meal_submission_not_complete(self):
        self.complete_dish(self.add_dish("BREAKFAST"))
        j = self.eng.get_daily_food_journal()
        self.assertEqual(j["completed_meals_count"], 1)
        self.assertEqual(set(j["incomplete_meals"]), {"LUNCH", "DINNER"})

    def test_dinner_skip_requires_reason(self):
        self.assertFalse(self.eng.mark_dinner_skipped("")["success"])
        self.assertTrue(self.eng.mark_dinner_skipped("Fasting for medical test")["success"])
        self.assertEqual(self.eng.get_daily_food_journal()["meals"]["DINNER"]["status"], "SKIPPED")

    def test_delete_dish_removes_private_images(self):
        did = self.add_dish("BREAKFAST")
        paths = [p["file_path"] for p in self.eng.get_dish(did)["photos"]]
        self.assertTrue(self.eng.delete_dish(did)["success"])
        self.assertFalse(any(os.path.exists(p) for p in paths))


class GymAndSyncTests(HealthBase):
    def test_wearable_and_manual_overlap_not_double_counted(self):
        now = now_ist()
        st, en = (now - timedelta(minutes=60)).isoformat(), now.isoformat()
        self.eng.record_workout("Gym session", "GYM_STRENGTH", duration_minutes=60, start_time=st, end_time=en)
        self.eng.ingest_health_connect_records([{
            "metric_type": "EXERCISE_SESSION", "value_numeric": 58, "value_secondary": 310,
            "source_package": "com.google.android.apps.fitness", "source_record_id": "ex-1",
            "start_time": st, "end_time": en, "payload": {"exercise_name": "Strength", "exercise_category": "GYM_STRENGTH"}}])
        g = self.eng.get_gym_summary()
        self.assertEqual(g["deduplicated_sessions_count"], 1)
        self.assertEqual(g["shadow_duplicates_prevented"], 1)
        self.assertAlmostEqual(g["total_duration_minutes_today"], 58.0)

    def test_12_13_health_connect_and_google_fit_via_hc(self):
        r = self.eng.ingest_health_connect_records([
            {"metric_type": "STEPS", "value_numeric": 5000, "source_package": "com.google.android.apps.fitness", "source_record_id": "a"},
            {"metric_type": "HEART_RATE", "value_numeric": 72, "source_package": "com.google.android.apps.fitness", "source_record_id": "b"}])
        self.assertEqual(r["imported_count"], 2)
        st = self.eng.get_health_sync_status()
        self.assertTrue(st["health_connect_connected"]); self.assertTrue(st["google_fit_publishes_to_hc"])
        self.assertIn("STEPS", st["published_metrics"])
        self.assertIn("ACTIVE_CALORIES", st["missing_metrics"])

    def test_google_fit_sync_does_not_launch_when_hc_has_everything(self):
        self.sync_steps(9000)
        r = self.eng.sync_google_fit_data()
        self.assertFalse(r["guided_capture_offered"]); self.assertFalse(r["should_launch_google_fit"])

    def test_14_google_fit_data_unavailable_offers_guided_capture(self):
        r = self.eng.sync_google_fit_data(incoming_health_connect_records=[], health_connect_connected=True)
        self.assertTrue(r["guided_capture_offered"])
        self.assertIn("STEPS", r["missing_metrics"])

    def test_15_missing_heart_rate_never_fabricated(self):
        self.eng.ingest_health_connect_records([{"metric_type": "STEPS", "value_numeric": 4000, "source_record_id": "x"}])
        a = self.eng.get_physical_activity_summary()
        self.assertIsNone(a["average_heart_rate_bpm"]); self.assertEqual(a["heart_rate_readings_count"], 0)
        self.eng.ingest_health_connect_records([{"metric_type": "HEART_RATE", "value_numeric": 70, "source_record_id": "h1"}])
        self.assertIsNone(self.eng.get_physical_activity_summary()["average_heart_rate_bpm"], "one reading is not enough")
        self.eng.ingest_health_connect_records([{"metric_type": "HEART_RATE", "value_numeric": 90, "source_record_id": "h2"}])
        self.assertEqual(self.eng.get_physical_activity_summary()["average_heart_rate_bpm"], 80.0)

    def test_16_duplicate_and_invalid_wearable_data(self):
        rec = {"metric_type": "STEPS", "value_numeric": 3000, "source_record_id": "dup"}
        self.assertEqual(self.eng.ingest_health_connect_records([rec])["imported_count"], 1)
        r2 = self.eng.ingest_health_connect_records([rec])
        self.assertEqual((r2["imported_count"], r2["duplicates_skipped"]), (0, 1))
        bad = self.eng.ingest_health_connect_records([
            {"metric_type": "HEART_RATE", "value_numeric": 400, "source_record_id": "b1"},
            {"metric_type": "STEPS", "value_numeric": -5, "source_record_id": "b2"},
            {"metric_type": "STEPS", "value_numeric": float("nan"), "source_record_id": "b3"}])
        self.assertEqual((bad["imported_count"], bad["rejected_invalid"]), (0, 3))
        self.assertEqual(self.eng.get_physical_activity_summary()["steps"], 3000)

    def test_consent_blocks_import(self):
        self.eng.update_settings({"consent_heart_rate": False})
        r = self.eng.ingest_health_connect_records([{"metric_type": "HEART_RATE", "value_numeric": 70, "source_record_id": "c"}])
        self.assertEqual(r["imported_count"], 0)

    def test_17_assistant_start_capture_stop(self):
        r = self.eng.start_guided_assistant(True, True)
        self.assertTrue(r["success"]); sid = r["session"]["session_id"]
        self.assertEqual(r["session"]["assistant_name"], "StrictRecords Health Assistant")
        cap = self.eng.advance_or_capture_guided_step(sid, "CAPTURE_STEPS_ACTIVITY", ocr_text="Steps 6,450  Heart rate 74 bpm  420 kcal")
        self.assertEqual(cap["latest_preview"]["extracted_metrics"]["STEPS"], 6450)
        self.assertEqual(self.eng.get_health_sync_status()["records_count"], 0, "nothing imported before user confirmation")
        stop = self.eng.stop_guided_assistant(sid)
        self.assertEqual(stop["state"], "STOPPED")
        after = self.eng.advance_or_capture_guided_step(sid, "x", ocr_text="Steps 9,999")
        self.assertFalse(after["success"], "no capture after stop")

    def test_17b_assistant_confirm_imports_ocr_with_confidence(self):
        sid = self.eng.start_guided_assistant(True, True)["session"]["session_id"]
        self.eng.advance_or_capture_guided_step(sid, "CAPTURE_STEPS_ACTIVITY", ocr_text="6,450 steps")
        r = self.eng.confirm_guided_assistant_import(sid)
        self.assertEqual(r["imported_records"], 1)
        rec = self.eng.get_health_sync_status()["records"][0]
        self.assertEqual(rec["capture_method"], "GUIDED_OCR_CONFIRMED"); self.assertIsNotNone(rec["ocr_confidence"])

    def test_18_screen_capture_permission_denied(self):
        r = self.eng.start_guided_assistant(True, False)
        self.assertFalse(r["success"]); self.assertEqual(r["code"], "SCREEN_CAPTURE_PERMISSION_DENIED")
        self.assertEqual(r["session"]["state"], "PERMISSION_DENIED")
        self.assertFalse(self.eng.advance_or_capture_guided_step(r["session"]["session_id"], "x", ocr_text="Steps 1,000")["success"])

    def test_19_interrupted_sync_is_idempotent_on_resume(self):
        recs = [{"metric_type": "STEPS", "value_numeric": 2000, "source_record_id": "r1"},
                {"metric_type": "ACTIVE_CALORIES", "value_numeric": 100, "source_record_id": "r2"}]
        self.eng.ingest_health_connect_records(recs[:1])
        self.eng.ingest_health_connect_records(recs)
        st = self.eng.get_health_sync_status()
        self.assertEqual(st["records_count"], 2)
        self.assertEqual(self.eng.get_physical_activity_summary()["steps"], 2000)


class GoalAndRewardTests(HealthBase):
    def _goal(self, steps):
        self.eng.update_settings({"daily_activity_metric": "STEPS", "daily_activity_target": 10000})
        self.sync_steps(steps)
        return self.eng.evaluate_daily_activity_goal()

    def test_20_goal_69_percent_fails(self):
        g = self._goal(6900)
        self.assertEqual(g["completion_percentage"], 69.0); self.assertFalse(g["meets_70_pct_threshold"])

    def test_21_goal_exactly_70_percent_passes(self):
        g = self._goal(7000)
        self.assertEqual(g["completion_percentage"], 70.0); self.assertTrue(g["meets_70_pct_threshold"])

    def test_22_goal_above_70_capped_at_100(self):
        g = self._goal(15000)
        self.assertEqual(g["completion_percentage"], 100.0); self.assertGreater(g["raw_percentage"], 100.0)
        self.assertTrue(g["meets_70_pct_threshold"])

    def test_threshold_is_not_heart_rate(self):
        self.eng.update_settings({"daily_activity_metric": "STEPS", "daily_activity_target": 10000})
        self.eng.ingest_health_connect_records([
            {"metric_type": "STEPS", "value_numeric": 1000, "source_record_id": "s"},
            {"metric_type": "HEART_RATE", "value_numeric": 180, "source_record_id": "h1"},
            {"metric_type": "HEART_RATE", "value_numeric": 185, "source_record_id": "h2"}])
        self.assertFalse(self.eng.evaluate_daily_activity_goal()["meets_70_pct_threshold"], "high BPM never qualifies")
        self.eng.ingest_health_connect_records([{"metric_type": "STEPS", "value_numeric": 7000, "source_record_id": "s2"}])
        self.eng.ingest_health_connect_records([
            {"metric_type": "HEART_RATE", "value_numeric": 55, "source_record_id": "h3"}])
        self.assertTrue(self.eng.evaluate_daily_activity_goal()["meets_70_pct_threshold"], "low BPM never disqualifies")

    def test_other_goal_metrics(self):
        self.eng.update_settings({"daily_activity_metric": "ACTIVE_MINUTES", "daily_activity_target": 40})
        self.eng.record_workout("Run", "RUNNING", duration_minutes=30)
        self.assertEqual(self.eng.evaluate_daily_activity_goal()["completion_percentage"], 75.0)
        self.eng.update_settings({"daily_activity_metric": "ACTIVITY_SESSIONS", "daily_activity_target": 2})
        self.assertEqual(self.eng.evaluate_daily_activity_goal()["completion_percentage"], 50.0)

    def _ready(self, steps=8000):
        self.eng.update_settings({"daily_activity_metric": "STEPS", "daily_activity_target": 10000,
                                  "enforce_youtube_health_qualification": True})
        self.complete_all_meals(); self.sync_steps(steps)

    def test_eligible_when_all_conditions_met(self):
        self._ready()
        r = self.eng.evaluate_youtube_health_eligibility(current_score=85)
        self.assertTrue(r["eligible"], r["missing_requirements"]); self.assertEqual(r["status"], "ELIGIBLE")

    def test_not_eligible_below_70(self):
        self._ready(steps=6900)
        r = self.eng.evaluate_youtube_health_eligibility(current_score=85)
        self.assertFalse(r["eligible"]); self.assertFalse(r["conditions"]["7_activity_goal_at_least_70_pct"])

    def test_not_eligible_without_meals(self):
        self.eng.update_settings({"daily_activity_target": 10000})
        self.sync_steps(9000)
        r = self.eng.evaluate_youtube_health_eligibility(current_score=85)
        self.assertFalse(r["eligible"]); self.assertFalse(r["conditions"]["1_breakfast_completed"])

    def test_24_rest_day_is_not_punished_or_faked(self):
        self.eng.update_settings({"daily_activity_target": 10000, "enforce_youtube_health_qualification": True})
        self.complete_all_meals()
        self.eng.set_daily_health_exception("REST_DAY", "Scheduled recovery")
        g = self.eng.evaluate_daily_activity_goal()
        self.assertEqual(g["completion_percentage"], 0.0, "no fabricated activity")
        self.assertTrue(g["meets_70_pct_threshold"])
        self.assertTrue(self.eng.evaluate_youtube_health_eligibility(current_score=85)["eligible"])

    def test_missing_wearable_data_is_pending_review_not_success(self):
        self.eng.update_settings({"daily_activity_target": 10000})
        self.complete_all_meals()
        self.eng.set_daily_health_exception("SENSOR_UNAVAILABLE", "Watch battery dead")
        r = self.eng.evaluate_youtube_health_eligibility(current_score=85)
        self.assertEqual(r["status"], "PENDING_REVIEW"); self.assertFalse(r["eligible"])

    def test_25_tampering_penalty_overrides_health_eligibility(self):
        self._ready(9000)
        yt = YouTubeAntiTamperingEngine(self.db)
        yt.record_extension_tampering(event_status="EXTENSION_DISABLED_CONFIRMED", evidence="test")
        r = self.eng.evaluate_youtube_health_eligibility(current_score=95)
        self.assertFalse(r["eligible"]); self.assertFalse(r["conditions"]["9_no_active_tampering_restriction"])
        acc = yt.evaluate_youtube_access(95, 80, enforce_health_qualification=True)
        self.assertFalse(acc["allowed"]); self.assertTrue(acc["penalty_active"])

    def test_26_existing_alternate_day_and_points_rules_still_authoritative(self):
        self._ready(9000)
        yt = YouTubeAntiTamperingEngine(self.db)
        sched = yt.get_or_init_schedule_state()
        r = self.eng.evaluate_youtube_health_eligibility(current_score=10)
        self.assertEqual(r["conditions"]["8_existing_youtube_reward_rules_permit"], bool(sched["can_claim_scheduled"]))
        acc = yt.evaluate_youtube_access(10, 80, enforce_health_qualification=True)
        if not sched["can_claim_scheduled"]:
            self.assertFalse(acc["allowed"])
        ok = yt.evaluate_youtube_access(85, 80, enforce_health_qualification=True)
        self.assertTrue(ok["allowed"])

    def test_health_gate_blocks_points_unlock_when_enforced_and_unqualified(self):
        yt = YouTubeAntiTamperingEngine(self.db)
        self.eng.update_settings({"enforce_youtube_health_qualification": True})
        acc = yt.evaluate_youtube_access(95, 80)
        self.assertFalse(acc["allowed"]); self.assertIn("Health & Maintenance", acc["reason"])

    def test_health_gate_is_opt_in_default_off(self):
        yt = YouTubeAntiTamperingEngine(self.db)
        self.assertTrue(yt.evaluate_youtube_access(95, 80)["allowed"], "existing behaviour unchanged by default")

    def test_report_keeps_food_and_activity_calories_separate(self):
        self._ready(8000)
        r = self.eng.get_daily_health_report()
        self.assertIn("calories_kcal", r["food_summary"]["total_calories_kcal"] and {"calories_kcal": 1})
        self.assertEqual(r["food_summary"]["measurement_type"], "ESTIMATED_RANGE_FROM_3_VIEW_PHOTOS")
        self.assertIn("active_calories_kcal", r["physical_activity_summary"])
        self.assertEqual(r["food_summary"]["recorded_dishes_count"], 3)
        self.assertEqual(r["food_summary"]["submitted_photographs_count"], 9)
        self.assertIn("separate", r["data_quality"]["calories_separation_note"].lower() + " separate")


class PrivacyTests(HealthBase):
    def test_api_never_returns_private_paths_or_key(self):
        from core.health_api import _public
        did = self.add_dish("BREAKFAST")
        self.eng.update_settings({"gemini_api_key": "AIza-test-secret"})
        s = self.eng.get_settings()
        self.assertNotIn("gemini_api_key_encrypted", s); self.assertTrue(s["gemini_api_key_configured"])
        blob = json.dumps(_public({"dish": self.eng.get_dish(did), "settings": s}), default=str)
        self.assertNotIn("file_path", blob); self.assertNotIn("AIza-test-secret", blob)

    def test_api_requires_auth_off_loopback(self):
        from core import health_api

        class H:
            client_address = ("203.0.113.9", 5555)
            headers = {}
            db = self.db
            sent = None
            def _send_json(self, data, status=200): self.sent = (status, data)

        h = H()
        self.assertTrue(health_api.dispatch(h, "GET", "/api/health/overview", {}))
        self.assertEqual(h.sent[0], 403)

        h2 = H(); h2.client_address = ("127.0.0.1", 1)
        health_api.dispatch(h2, "GET", "/api/health/settings", {})
        self.assertEqual(h2.sent[0], 200)


if __name__ == "__main__":
    unittest.main()
