import json
import os
import tempfile
import unittest
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from core.college_attendance_engine import CollegeAttendanceStore
from core.database import StrictRecordsDB
from core.face_places_api import dispatch as places_dispatch
from core.gemma_privilege_ops import mark_hourly_slot_as_travel
from core.global_location_engine import (
    STATUS_LOCATION_REQUIRED,
    STATUS_OUTSIDE_GEOFENCE,
    STATUS_VERIFIED,
    evaluate_location_for_activity,
)
from core.gym_daily_decision import DailyGymDecision
from core.gym_mode_engine import GymModeEngine
from core.hydration_engine import HydrationEngine

IST = ZoneInfo("Asia/Kolkata")


class _StubHandler:
    def __init__(self, db):
        self.db = db
        self.client_address = ("127.0.0.1", 55000)
        self.headers = {}
        self.last_status = None
        self.last_body = None

    def _send_json(self, body, status=200):
        self.last_status = status
        self.last_body = body


class TestGlobalLocationSystem(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.db = StrictRecordsDB(os.path.join(self._tmp.name, "test_global_loc.db"))
        self.now = datetime.now(IST)
        self.today = self.now.strftime("%Y-%m-%d")

    def tearDown(self):
        self._tmp.cleanup()

    def test_01_sathyabama_suggested_unconfirmed_until_coordinates_confirmed_and_all_6_categories(self):
        initial = self.db.list_verified_places(account_id="user_lok")
        self.assertEqual(initial["places_count"], 0)
        self.assertEqual(len(initial["suggested_places"]), 1)
        sug = initial["suggested_places"][0]
        self.assertEqual(sug["place_name"], "Sathyabama Institute of Science and Technology")
        self.assertFalse(sug["coordinates_confirmed"])
        self.assertIsNone(sug["latitude"])

        # Register Sathyabama + all remaining 5 global categories via /api/places/confirm
        h = _StubHandler(self.db)
        places_dispatch(
            h,
            "POST",
            "/api/places/confirm",
            {},
            {
                "place_id": "place_college_sathyabama",
                "place_name": "Sathyabama Institute of Science and Technology",
                "category": "COLLEGE",
                "latitude": 12.8718,
                "longitude": 80.2209,
                "geofence_radius_meters": 500.0,
                "gps_accuracy_meters": 11.5,
                "address": "Jeppiaar Nagar, Rajiv Gandhi Salai, Chennai",
                "notes": "Main Engineering Campus",
                "device_id": "android_a55",
            },
        )
        self.assertEqual(h.last_status, 200)
        pl = h.last_body["place"]
        self.assertEqual(pl["category"], "COLLEGE")
        self.assertEqual(pl["confirmation_status"], "CONFIRMED")
        self.assertEqual(pl["address"], "Jeppiaar Nagar, Rajiv Gandhi Salai, Chennai")
        self.assertTrue(pl["confirmed_at_utc"].endswith("+00:00"))
        self.assertIn("IST", pl["confirmed_at_ist"])

        for pid, name, cat in [
            ("place_office_1", "OMR Tech Park", "OFFICE"),
            ("place_gym_1", "IronCore Gym", "GYM"),
            ("place_home_1", "Adyar Residence", "HOME"),
            ("place_travel_1", "Chennai Central", "TRAVEL"),
            ("place_custom_1", "Central Library", "CUSTOM"),
        ]:
            res = self.db.upsert_verified_place(
                place_id=pid,
                place_name=name,
                category=cat,
                latitude=13.0,
                longitude=80.2,
                geofence_radius_meters=350.0,
                gps_accuracy_meters=12.0,
                device_id="android_a55",
            )
            self.assertTrue(res["success"], f"Category {cat} failed: {res}")

        listed = self.db.list_verified_places(account_id="user_lok")
        self.assertEqual(listed["places_count"], 6)
        self.assertEqual(listed["suggested_places"], [])
        self.assertEqual({p["category"] for p in listed["places"]}, {"COLLEGE", "OFFICE", "GYM", "HOME", "TRAVEL", "CUSTOM"})

    def test_02_college_attendance_uses_registered_place_and_distinguishes_live_vs_retrospective(self):
        self.db.upsert_verified_place(
            place_id="place_college_main",
            place_name="Sathyabama Institute of Science and Technology",
            category="COLLEGE",
            latitude=12.8718,
            longitude=80.2209,
            geofence_radius_meters=400.0,
            gps_accuracy_meters=9.0,
            device_id="android_a55",
        )
        store = CollegeAttendanceStore(self.db, root_dir=os.path.join(self._tmp.name, "pb"))
        sub_dt = datetime(2026, 12, 9, 16, 0, tzinfo=IST)
        live_res = store.create_claim(
            account_id="user_lok",
            attendance_date="2026-12-09",
            attendance_mode="NORMAL",
            claimed_start="2026-12-09T09:00:00+05:30",
            claimed_end="2026-12-09T15:15:00+05:30",
            photo_1_raw=b"college_live_1",
            photo_1_meta={"filename": "c1.jpg", "capture_timestamp": "2026-12-09T09:10:00+05:30", "gps": {"latitude": 12.8719, "longitude": 80.2210, "accuracy": 10.0}},
            photo_2_raw=b"college_live_2",
            photo_2_meta={"filename": "c2.jpg", "capture_timestamp": "2026-12-09T15:05:00+05:30", "gps": {"latitude": 12.8720, "longitude": 80.2211, "accuracy": 12.0}},
            submission_dt=sub_dt,
            place_id="place_college_main",
            place_category="COLLEGE",
            evidence_capture_mode="LIVE_CAPTURED",
            require_registered_place=True,
        )
        self.assertEqual(live_res["gemma_decision"], "APPROVED")
        self.assertEqual(live_res["evidence_capture_mode"], "LIVE_CAPTURED")
        self.assertEqual(live_res["place_id"], "place_college_main")
        self.assertEqual(live_res["points_awarded"], 56)

        retro_res = store.create_claim(
            account_id="user_lok",
            attendance_date="2026-12-08",
            attendance_mode="NORMAL",
            claimed_start="2026-12-08T09:00:00+05:30",
            claimed_end="2026-12-08T15:15:00+05:30",
            photo_1_raw=b"college_retro_1",
            photo_1_meta={"filename": "r1.jpg", "capture_timestamp": "2026-12-08T09:15:00+05:30", "gps": {"latitude": 12.8718, "longitude": 80.2209, "accuracy": 10.0}},
            photo_2_raw=b"college_retro_2",
            photo_2_meta={"filename": "r2.jpg", "capture_timestamp": "2026-12-08T15:05:00+05:30", "gps": {"latitude": 12.8719, "longitude": 80.2208, "accuracy": 14.0}},
            is_retrospective=True,
            retrospective_reason="Uploaded before 6 PM cutoff",
            submission_dt=datetime(2026, 12, 8, 17, 10, tzinfo=IST),
            place_id="place_college_main",
            place_category="COLLEGE",
            evidence_capture_mode="RETROSPECTIVE_SUBMITTED",
            require_registered_place=True,
        )
        self.assertEqual(retro_res["gemma_decision"], "APPROVED")
        self.assertTrue(retro_res["is_retrospective"])
        self.assertEqual(retro_res["evidence_capture_mode"], "RETROSPECTIVE_SUBMITTED")

    def test_03_register_gym_and_activate_gym_mode_with_location(self):
        self.db.upsert_verified_place(
            place_id="place_gym_fitness",
            place_name="IronCore Fitness Studio",
            category="GYM",
            latitude=12.9050,
            longitude=80.2270,
            geofence_radius_meters=300.0,
            gps_accuracy_meters=8.0,
            device_id="android_a55",
        )
        act_dt = datetime(2026, 12, 9, 18, 0, tzinfo=IST)
        act_date = act_dt.strftime("%Y-%m-%d")
        gym_act_id = f"ACT-{act_date.replace('-', '')}-1800-GYM"
        with self.db._connect() as conn:
            DailyGymDecision.ensure_schema(conn)
            DailyGymDecision(self.db).save("user_lok", act_date, True, 0, "dec_gym_1", actor="fixture", device_id="fixture", current=act_dt, connection=conn)
            conn.execute(
                "INSERT OR REPLACE INTO scheduled_activities (activity_id, account_id, type, title, date, scheduled_time, window_start, window_end, notification_time, status, is_enabled) "
                "VALUES (?, 'user_lok', 'GYM', 'Gym Workout', ?, ?, ?, ?, ?, 'SCHEDULED', 1)",
                (gym_act_id, act_date, act_dt.isoformat(), act_dt.isoformat(), (act_dt + timedelta(hours=2)).isoformat(), act_dt.isoformat()),
            )
        eng = GymModeEngine(self.db)
        dec = DailyGymDecision(self.db).get("user_lok", act_date)
        res = eng.activate_session(
            gym_act_id,
            account_id="user_lok",
            dt=act_dt,
            expected_revision=dec["revision"],
            request_id="req_gym_loc_1234",
            gym_place_id="place_gym_fitness",
            location_context={
                "verified_place_id": "place_gym_fitness",
                "latitude": 12.9051,
                "longitude": 80.2271,
                "accuracy_meters": 9.0,
                "provider": "gps",
            },
        )
        self.assertTrue(res["success"], res)
        with self.db._connect() as conn:
            row = conn.execute("SELECT gym_place_id, gym_place_name, location_status FROM gym_mode_sessions WHERE session_id=?", (res["session_id"],)).fetchone()
        self.assertEqual(row["gym_place_id"], "place_gym_fitness")
        self.assertEqual(row["gym_place_name"], "IronCore Fitness Studio")
        self.assertEqual(row["location_status"], STATUS_VERIFIED)

    def test_04_travel_destination_and_origin_associated_with_travel_slot(self):
        self.db.upsert_verified_place(
            place_id="place_home_origin",
            place_name="Adyar Home",
            category="HOME",
            latitude=13.0012,
            longitude=80.2565,
        )
        self.db.upsert_verified_place(
            place_id="place_travel_dest",
            place_name="Chennai Central",
            category="TRAVEL",
            latitude=13.0827,
            longitude=80.2750,
            geofence_radius_meters=500.0,
        )
        target_hr = min(22, self.now.hour + 1)
        res = mark_hourly_slot_as_travel(
            self.db,
            {
                "date": self.today,
                "hour": target_hr,
                "reason": "Train travel to Chennai Central",
                "destination_place_id": "place_travel_dest",
                "destination_name": "Chennai Central",
                "origin_place_id": "place_home_origin",
                "origin_name": "Adyar Home",
            },
        )
        self.assertTrue(res["success"])
        with self.db._connect() as conn:
            row = conn.execute("SELECT status, details_json FROM scheduled_activities WHERE activity_id=?", (res["activity_id"],)).fetchone()
        details = json.loads(row["details_json"])
        self.assertEqual(row["status"], "EXCUSED")
        self.assertEqual(details["destination_place_id"], "place_travel_dest")
        self.assertEqual(details["origin_place_id"], "place_home_origin")

    def test_05_hydration_at_registered_place_and_4pm_policy(self):
        self.db.upsert_verified_place(
            place_id="place_office_global",
            place_name="OMR Tech Office",
            category="OFFICE",
            latitude=12.9120,
            longitude=80.2280,
            geofence_radius_meters=400.0,
        )
        eng = HydrationEngine(self.db, storage_root=os.path.join(self._tmp.name, "hyd"))
        pol_11am = eng.evaluate_location_policy(
            date_str=self.today,
            hour=11,
            location_context={"latitude": 12.9121, "longitude": 80.2281, "accuracy_meters": 15.0},
            now_dt=datetime(2026, 12, 9, 11, 15, tzinfo=IST),
        )
        self.assertEqual(pol_11am["location_state"], "LOCATION_VERIFIED")
        self.assertEqual(pol_11am["matched_place_id"], "place_office_global")
        self.assertTrue(pol_11am["allow_live_drinking_at_verified_place"])

        # After 4 PM IST without user confirmation -> blocked with LOCATION_CONFIRMATION_REQUIRED
        res_4pm = eng.submit_photos(
            submission_id="sub_hyd_4pm_test",
            slot_id=f"hydration_user_lok_{self.today}_17",
            before_bytes=b"before_water_bytes",
            after_bytes=b"after_water_bytes",
            before_captured_at=f"{self.today}T17:05:00+05:30",
            after_captured_at=f"{self.today}T17:06:00+05:30",
            date_str=self.today,
            hour=17,
            location_context={"latitude": 12.9121, "longitude": 80.2281, "accuracy_meters": 15.0, "location_confirmed": False},
            require_location_confirmation_after_4pm=True,
            now_dt_override=datetime(2026, 12, 9, 17, 7, tzinfo=IST),
        )
        self.assertFalse(res_4pm["success"])
        self.assertEqual(res_4pm["status"], "LOCATION_CONFIRMATION_REQUIRED")

    def test_06_location_dependent_proof_without_location_remains_LOCATION_REQUIRED_zero_points(self):
        self.db.upsert_verified_place(
            place_id="place_gym_req",
            place_name="Alpha Gym",
            category="GYM",
            latitude=12.90,
            longitude=80.20,
            geofence_radius_meters=300.0,
        )
        ev = evaluate_location_for_activity(
            self.db,
            account_id="user_lok",
            activity_type="GYM",
            selected_place_id="place_gym_req",
            expected_categories=["GYM"],
            gps_fix={"gps_unavailable": True},
            require_location=True,
            activity_id="ACT-TEST-GYM",
            submission_id="sub_no_gps_1",
            record_event=True,
        )
        self.assertEqual(ev["status"], STATUS_LOCATION_REQUIRED)
        self.assertFalse(ev["approved"])
        self.assertFalse(ev["points_allowed"])

        outside = evaluate_location_for_activity(
            self.db,
            account_id="user_lok",
            activity_type="GYM",
            selected_place_id="place_gym_req",
            expected_categories=["GYM"],
            gps_fix={"latitude": 13.08, "longitude": 80.27, "accuracy_meters": 10.0},
            require_location=True,
            activity_id="ACT-TEST-GYM",
            submission_id="sub_far_1",
            record_event=True,
        )
        self.assertEqual(outside["status"], STATUS_OUTSIDE_GEOFENCE)
        self.assertFalse(outside["points_allowed"])

        boundary = evaluate_location_for_activity(
            self.db,
            account_id="user_lok",
            activity_type="GYM",
            selected_place_id="place_gym_req",
            expected_categories=["GYM"],
            gps_fix={"latitude": 12.90285, "longitude": 80.20, "accuracy_meters": 20.0},
            require_location=True,
            activity_id="ACT-TEST-GYM",
            submission_id="sub_boundary_1",
        )
        self.assertEqual(boundary["validation_state"], "GEOFENCE_BOUNDARY_UNCERTAIN")
        self.assertFalse(boundary["approved"])
        self.assertFalse(boundary["points_allowed"])

        # College claim missing GPS -> preserved as LOCATION_REQUIRED with 0 points (not rejected as fraud)
        store = CollegeAttendanceStore(self.db, root_dir=os.path.join(self._tmp.name, "pb2"))
        claim_no_gps = store.create_claim(
            account_id="user_lok",
            attendance_date="2026-12-09",
            attendance_mode="NORMAL",
            claimed_start="2026-12-09T09:00:00+05:30",
            claimed_end="2026-12-09T15:15:00+05:30",
            photo_1_raw=b"nogps_photo_1",
            photo_1_meta={"filename": "n1.jpg", "capture_timestamp": "2026-12-09T09:10:00+05:30", "gps": None},
            photo_2_raw=b"nogps_photo_2",
            photo_2_meta={"filename": "n2.jpg", "capture_timestamp": "2026-12-09T15:05:00+05:30", "gps": None},
            submission_dt=datetime(2026, 12, 9, 16, 0, tzinfo=IST),
            place_id="place_gym_req",  # or no confirmed college
            require_registered_place=False,
        )
        self.assertEqual(claim_no_gps["gemma_decision"], "LOCATION_REQUIRED")
        self.assertEqual(claim_no_gps["points_awarded"], 0)
        self.assertIsNone(claim_no_gps["ledger_tx_id"])

    def test_06a_college_live_claim_without_per_photo_capture_time_is_review_only(self):
        self.db.upsert_verified_place(
            place_id="place_college_timestamp_test",
            place_name="Test College",
            category="COLLEGE",
            latitude=12.8718,
            longitude=80.2209,
            geofence_radius_meters=400.0,
        )
        store = CollegeAttendanceStore(self.db, root_dir=os.path.join(self._tmp.name, "pb_timestamp"))
        claim = store.create_claim(
            account_id="user_lok",
            attendance_date="2026-12-10",
            attendance_mode="NORMAL",
            claimed_start="2026-12-10T09:00:00+05:30",
            claimed_end="2026-12-10T15:15:00+05:30",
            photo_1_raw=b"attendance-photo-one",
            photo_1_meta={"filename": "one.jpg", "gps": {"latitude": 12.8718, "longitude": 80.2209, "accuracy": 10.0}},
            photo_2_raw=b"attendance-photo-two",
            photo_2_meta={"filename": "two.jpg", "gps": {"latitude": 12.8719, "longitude": 80.2210, "accuracy": 10.0}},
            submission_dt=datetime(2026, 12, 10, 16, 0, tzinfo=IST),
            place_id="place_college_timestamp_test",
            require_registered_place=True,
            evidence_capture_mode="LIVE_CAPTURED",
        )
        self.assertEqual(claim["gemma_decision"], "NEEDS_MANUAL_REVIEW")
        self.assertEqual(claim["points_awarded"], 0)
        self.assertFalse(claim["validation_details"]["timestamp_consistency"])

    def test_07_offline_sync_events_place_upsert_idempotent_cross_device(self):
        ev = {
            "event_id": "evt_place_up_offline_1",
            "event_type": "LOCATION_PLACE_UPSERT",
            "timestamp": datetime.now(IST).isoformat(),
            "payload": {
                "place_id": "place_gym_synced_1",
                "account_id": "user_lok",
                "place_name": "CrossFit Harbor",
                "category": "GYM",
                "latitude": 12.9200,
                "longitude": 80.2300,
                "geofence_radius_meters": 250.0,
                "gps_accuracy_meters": 14.0,
                "address": "OMR Sholinganallur",
                "notes": "2nd floor",
                "device_id": "android_a55",
            },
        }
        self.db.process_sync_events_batch(device_id="android_a55", events=[ev], account_id="user_lok")
        # Replay exact duplicate idempotency key
        self.db.process_sync_events_batch(device_id="android_a55", events=[ev], account_id="user_lok")

        h = _StubHandler(self.db)
        places_dispatch(h, "GET", "/api/places", {"account_id": ["user_lok"]}, {})
        self.assertEqual(h.last_status, 200)
        matches = [p for p in h.last_body["places"] if p["place_id"] == "place_gym_synced_1"]
        self.assertEqual(len(matches), 1)
        self.assertEqual(matches[0]["place_name"], "CrossFit Harbor")
        self.assertEqual(matches[0]["notes"], "2nd floor")
