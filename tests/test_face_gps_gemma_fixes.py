"""End-to-end tests for Part A (Face), Part B (GPS & Place Search), Part C (Gemma Vision), and Part D (Global Sync) fixes."""
from __future__ import annotations

import json
import os
import tempfile
import unittest
from datetime import datetime
from unittest.mock import MagicMock, patch
from zoneinfo import ZoneInfo

from core.college_attendance_engine import CollegeAttendanceStore
from core.database import StrictRecordsDB
from core.face_places_api import dispatch as fp_dispatch
from core.global_location_engine import (
    evaluate_location_for_activity,
    search_places,
)
from core.hydration_engine import HydrationEngine
from core.scoring_engine import ScoringEngine
from core.service_health_matrix import _run_gemma_vision_evidence_analysis

IST = ZoneInfo("Asia/Kolkata")


class _StubHandler:
    def __init__(self, db):
        self.db = db
        self.client_address = ("127.0.0.1", 55110)
        self.headers = {}
        self.last_status = None
        self.last_body = None

    def _send_json(self, body, status=200):
        self.last_status = status
        self.last_body = body


class TestFaceGpsGemmaFixes(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.db = StrictRecordsDB(os.path.join(self._tmp.name, "test_fixes.db"))
        self.today = datetime.now(IST).strftime("%Y-%m-%d")

    def tearDown(self):
        self._tmp.cleanup()

    # ── PART A: FACE VERIFICATION ──

    def test_01_face_verify_endpoint_and_scoring_enforce_registered_single_face(self):
        h = _StubHandler(self.db)

        # Before registration -> fails cleanly
        fp_dispatch(h, "POST", "/api/face/verify", {}, {"face_count": 1, "matched": True})
        self.assertEqual(h.last_status, 400)
        self.assertEqual(h.last_body["code"], "FACE_NOT_REGISTERED")

        # Enroll real template for user_lok
        reg = self.db.register_face_profile(
            user_id="user_lok",
            template_id="tpl_lok_01",
            model_name="MLKit-16.1.7-AlignedCraniofacial128",
            frame_count=4,
            embedding_digest_sha256="a" * 64,
            encrypted_template_envelope={"v": 2, "user_id": "user_lok", "cipher_b64": "x" * 24},
            reference_image_bytes=b"\xff\xd8\xff\xe0" + b"JFIF_REF_" * 40,
            device_id="android_test",
        )
        self.assertTrue(reg["success"])

        # Multiple faces -> fail 400 MULTIPLE_FACES
        fp_dispatch(h, "POST", "/api/face/verify", {}, {"face_count": 2, "matched": True, "template_id": "tpl_lok_01"})
        self.assertEqual(h.last_status, 400)
        self.assertEqual(h.last_body["code"], "MULTIPLE_FACES")

        # Zero faces -> fail 400 NO_FACE
        fp_dispatch(h, "POST", "/api/face/verify", {}, {"face_count": 0, "matched": True, "template_id": "tpl_lok_01"})
        self.assertEqual(h.last_status, 400)
        self.assertEqual(h.last_body["code"], "NO_FACE")

        # Different person -> fail 403 IDENTITY_MISMATCH
        fp_dispatch(h, "POST", "/api/face/verify", {}, {"face_count": 1, "matched": False, "template_id": "tpl_lok_01"})
        self.assertEqual(h.last_status, 403)
        self.assertEqual(h.last_body["code"], "IDENTITY_MISMATCH")

        # Different enrolled template ID -> fail 403 TEMPLATE_USER_MISMATCH
        fp_dispatch(h, "POST", "/api/face/verify", {}, {"face_count": 1, "matched": True, "template_id": "tpl_other"})
        self.assertEqual(h.last_status, 403)
        self.assertEqual(h.last_body["code"], "TEMPLATE_USER_MISMATCH")

        # Registered user -> passes 200 VERIFICATION_COMPLETE
        fp_dispatch(h, "POST", "/api/face/verify", {}, {"face_count": 1, "matched": True, "template_id": "tpl_lok_01"})
        self.assertEqual(h.last_status, 200)
        self.assertTrue(h.last_body["verified"])
        self.assertEqual(h.last_body["stage"], "VERIFICATION_COMPLETE")

        # ScoringEngine also rejects multiple faces or mismatched identity when template is enrolled
        se = ScoringEngine(self.db)
        se.trigger_wakeup_alarm(self.today, timestamp=f"{self.today} 07:00:00")
        se.start_wakeup_task(self.today, timestamp=f"{self.today} 07:00:10")
        fake_jpeg = b"\xff\xd8\xff\xe0" + b"\x00" * 512 + b"\xff\xd9"
        r_multi = se.verify_wakeup_step1_camera(
            self.today,
            image_bytes=fake_jpeg,
            face_count=2,
            identity_verified=True,
            template_id="tpl_lok_01",
            face_detected=True,
            eyes_detected=True,
            liveness_duration_sec=22.0,
            valid_observation_ratio=0.95,
            liveness_status="PASSED",
            timestamp=f"{self.today} 07:01:00",
        )
        self.assertFalse(r_multi["camera_verified"])
        self.assertEqual(r_multi["code"], "MULTIPLE_FACES")

        r_mismatch = se.verify_wakeup_step1_camera(
            self.today,
            image_bytes=fake_jpeg,
            face_count=1,
            identity_verified=False,
            template_id="tpl_lok_01",
            face_detected=True,
            eyes_detected=True,
            liveness_duration_sec=22.0,
            valid_observation_ratio=0.95,
            liveness_status="PASSED",
            timestamp=f"{self.today} 07:01:10",
        )
        self.assertFalse(r_mismatch["camera_verified"])
        self.assertEqual(r_mismatch["code"], "IDENTITY_MISMATCH")

        r_ok = se.verify_wakeup_step1_camera(
            self.today,
            image_bytes=fake_jpeg,
            face_count=1,
            identity_verified=True,
            template_id="tpl_lok_01",
            face_detected=True,
            eyes_detected=True,
            liveness_duration_sec=22.0,
            valid_observation_ratio=0.95,
            liveness_status="PASSED",
            timestamp=f"{self.today} 07:01:20",
        )
        self.assertTrue(r_ok["camera_verified"])

    # ── PART B: PLACE SEARCH, REAL GPS FIX, INACCURATE GPS, OFFLINE SYNC ──

    def test_02_place_search_resolves_sathyabama_as_reference_only_and_rejects_fake_zero_coords(self):
        fake_nom = json.dumps([
            {
                "name": "Sathyabama Institute of Science and Technology",
                "display_name": "Sathyabama Institute of Science and Technology, OMR, Semmancheri, Chennai, Tamil Nadu, India",
                "lat": "12.8730",
                "lon": "80.2219",
            }
        ]).encode("utf-8")

        class _FakeResp:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self):
                return fake_nom

        h = _StubHandler(self.db)
        with patch("core.global_location_engine.urllib.request.urlopen", return_value=_FakeResp()):
            fp_dispatch(h, "GET", "/api/places/search", {"q": ["Sathyabama"]}, {})

        self.assertEqual(h.last_status, 200)
        self.assertEqual(h.last_body["validation_state"], "PLACE_NAME_RESOLVED")
        self.assertTrue(h.last_body["gps_proof_required"])
        self.assertEqual(len(h.last_body["candidates"]), 1)
        self.assertTrue(h.last_body["candidates"][0]["reference_only"])

        # Attempting to confirm place with 0,0 coords fails 400
        fp_dispatch(
            h,
            "POST",
            "/api/places/confirm",
            {},
            {
                "place_name": "Sathyabama Institute of Science and Technology",
                "category": "COLLEGE",
                "latitude": 0.0,
                "longitude": 0.0,
                "confirmation_status": "CONFIRMED",
            },
        )
        self.assertEqual(h.last_status, 400)

        # Registering genuine device GPS fix succeeds
        fp_dispatch(
            h,
            "POST",
            "/api/places/confirm",
            {},
            {
                "place_id": "place_sath_real",
                "place_name": "Sathyabama Institute of Science and Technology",
                "category": "COLLEGE",
                "latitude": 12.8730,
                "longitude": 80.2219,
                "geofence_radius_meters": 400.0,
                "gps_accuracy_meters": 14.0,
                "confirmation_status": "CONFIRMED",
            },
        )
        self.assertEqual(h.last_status, 200)
        self.assertTrue(h.last_body["success"])

        # Inaccurate GPS (> 500m) and missing accuracy return GPS_ACCURACY_INSUFFICIENT
        ev_inacc = evaluate_location_for_activity(
            self.db,
            activity_type="COLLEGE_ATTENDANCE",
            selected_place_id="place_sath_real",
            gps_fix={"latitude": 12.8730, "longitude": 80.2219, "accuracy_meters": 820.0},
        )
        self.assertFalse(ev_inacc["verified"])
        self.assertEqual(ev_inacc["validation_state"], "GPS_ACCURACY_INSUFFICIENT")

        ev_no_acc = evaluate_location_for_activity(
            self.db,
            activity_type="COLLEGE_ATTENDANCE",
            selected_place_id="place_sath_real",
            gps_fix={"latitude": 12.8730, "longitude": 80.2219},
        )
        self.assertFalse(ev_no_acc["verified"])
        self.assertEqual(ev_no_acc["validation_state"], "GPS_ACCURACY_INSUFFICIENT")

        # Typed college name alone (without GPS) fails physical attendance verification
        store = CollegeAttendanceStore(self.db)
        claim = store.create_claim(
            account_id="user_lok",
            attendance_date=self.today,
            attendance_mode="NORMAL",
            claimed_start=f"{self.today}T09:00:00+05:30",
            claimed_end=f"{self.today}T15:15:00+05:30",
            photo_1_raw=b"photo1_no_gps_real_bytes",
            photo_1_meta={"filename": "p1.jpg", "capture_timestamp": f"{self.today}T09:05:00+05:30", "gps": None},
            photo_2_raw=b"photo2_no_gps_real_bytes",
            photo_2_meta={"filename": "p2.jpg", "capture_timestamp": f"{self.today}T15:10:00+05:30", "gps": None},
            place_id="place_sath_real",
            require_registered_place=True,
        )
        self.assertEqual(claim["gemma_decision"], "LOCATION_REQUIRED")
        self.assertEqual(claim["points_awarded"], 0)

        # Inaccurate GPS in attendance claim returns NEEDS_REVIEW / GPS_ACCURACY_INSUFFICIENT (never APPROVED!)
        claim_coarse = store.create_claim(
            account_id="user_lok",
            attendance_date=self.today,
            attendance_mode="NORMAL",
            claimed_start=f"{self.today}T09:00:00+05:30",
            claimed_end=f"{self.today}T15:15:00+05:30",
            photo_1_raw=b"photo1_coarse_bytes",
            photo_1_meta={
                "filename": "p1.jpg",
                "capture_timestamp": f"{self.today}T09:05:00+05:30",
                "gps": {"latitude": 12.8730, "longitude": 80.2219, "accuracy": 950.0},
            },
            photo_2_raw=b"photo2_coarse_bytes",
            photo_2_meta={
                "filename": "p2.jpg",
                "capture_timestamp": f"{self.today}T15:10:00+05:30",
                "gps": {"latitude": 12.8731, "longitude": 80.2220, "accuracy": 950.0},
            },
            place_id="place_sath_real",
            require_registered_place=True,
        )
        self.assertEqual(claim_coarse["gemma_decision"], "NEEDS_REVIEW")
        self.assertEqual(claim_coarse["validation_details"]["location_status"], "GPS_ACCURACY_INSUFFICIENT")
        self.assertEqual(claim_coarse["points_awarded"], 0)

    def test_03_hydration_college_day_cannot_bypass_geofence_and_offline_sync_events_apply(self):
        self.db.upsert_verified_place(
            place_id="place_sath_hyd",
            place_name="Sathyabama Institute of Science and Technology",
            category="COLLEGE",
            latitude=12.8730,
            longitude=80.2219,
            geofence_radius_meters=350.0,
            gps_accuracy_meters=12.0,
        )
        hyd = HydrationEngine(self.db)
        # Monday at 11 AM while user is 15km away -> location_confirmed=True must NOT grant college hydration!
        mon_11am = datetime(2026, 12, 7, 11, 15, tzinfo=IST)
        res_outside = hyd.register_college_hydration(
            slot_id=f"hydration_user_lok_2026-12-07_11",
            date_str="2026-12-07",
            hour=11,
            location_context={"latitude": 13.08, "longitude": 80.27, "accuracy_meters": 15.0, "location_confirmed": True},
            now_dt=mon_11am,
        )
        self.assertFalse(res_outside["success"])
        self.assertEqual(res_outside["status"], "LOCATION_NOT_VERIFIED")

        # Offline place upsert event syncs via process_sync_events_batch
        batch_res = self.db.process_sync_events_batch(
            "android_test",
            [
                {
                    "event_id": "evt_off_place_1",
                    "event_type": "LOCATION_PLACE_UPSERT",
                    "timestamp": "2026-12-10T10:00:00+05:30",
                    "payload": {
                        "place_id": "place_offline_office",
                        "place_name": "Offline Office Pin",
                        "category": "OFFICE",
                        "latitude": 13.01,
                        "longitude": 80.25,
                        "geofence_radius_meters": 300.0,
                        "gps_accuracy_meters": 16.0,
                        "confirmation_status": "CONFIRMED",
                    },
                }
            ],
        )
        self.assertIn("evt_off_place_1", batch_res["processed_event_ids"])
        places = self.db.list_verified_places(account_id="user_lok")["places"]
        self.assertTrue(any(p["place_id"] == "place_offline_office" for p in places))

    # ── PART C & D: GEMMA VISION BYTES & PRIVILEGE OPS EXPLANATION ──

    def test_04_service_health_matrix_sends_raw_bytes_to_lmstudio_validator(self):
        fake_validator = MagicMock()
        fake_validator.probe.return_value = {"ok": True, "model_name": "gemma-4-E2B-it-vision"}
        fake_validator.infer_json.return_value = {
            "verdict": "APPROVED",
            "category_match": True,
            "summary": "Clear workout proof.",
            "confidence": 0.91,
            "reasoning": "Gym visible.",
        }
        sample_bytes = b"\xff\xd8\xff\xe0" + b"JPEGDATA" * 8
        with patch("core.lmstudio_validator.LMStudioValidator", return_value=fake_validator):
            res = _run_gemma_vision_evidence_analysis(sample_bytes, "image/jpeg", "GYM", "leg day")

        self.assertTrue(res["ok"])
        self.assertEqual(res["verdict"], "APPROVED")
        kwargs = fake_validator.infer_json.call_args.kwargs
        self.assertIsInstance(kwargs["images"][0], bytes)
        self.assertEqual(kwargs["images"][0], sample_bytes)

    def test_05_prebooking_ui_contains_no_hardcoded_sathyabama_gps(self):
        from pathlib import Path
        src = Path("core/prebooking_ui.py").read_text(encoding="utf-8")
        self.assertNotIn("latitude:12.8718", src)
        self.assertNotIn("longitude:80.2209", src)


if __name__ == "__main__":
    unittest.main()
