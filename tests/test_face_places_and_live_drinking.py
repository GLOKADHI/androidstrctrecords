import base64
import os
import tempfile
import unittest
from datetime import datetime
from zoneinfo import ZoneInfo

from core.database import StrictRecordsDB
from core.gemini_health_analyzer import GeminiHealthAnalyzer
from core.hydration_engine import HydrationEngine

IST = ZoneInfo("Asia/Kolkata")
_IMG_1 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAoAAAAKCAYAAACNMs+9AAAAFElEQVR42mP8z8BQz0AEYBxVSF+FABJADveWkH6oAAAAAElFTkSuQmCC"
)
_IMG_2 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAoAAAAKCAYAAACNMs+9AAAAFklEQVR42mNk+M9Qz0AEYBxVSF+FABJADveW7H1AAAAAAElFTkSuQmCC"
)
_IMG_3 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAoAAAAKCAYAAACNMs+9AAAAFklEQVR42mNgYPhfzwAEjDAGKhhVAAA0twH3vM9T4QAAAABJRU5ErkJggg=="
)


class TestFacePlacesAndLiveDrinking(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self._tmp.name, "test_sr.db")
        self.db = StrictRecordsDB(self.db_path)
        self.hyd = HydrationEngine(db=self.db, storage_root=os.path.join(self._tmp.name, "hyd"))
        self.today = datetime.now(IST).strftime("%Y-%m-%d")

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_01_face_registration_persistence_lock_replace_and_delete(self):
        init = self.db.get_face_registration_status("user_lok")
        self.assertFalse(init["registered"])
        self.assertEqual(init["status"], "NOT_REGISTERED")

        reg = self.db.register_face_profile(
            user_id="user_lok",
            template_id="face_abc123",
            model_name="MLKit-16.1.7-AlignedCraniofacial128",
            frame_count=4,
            embedding_digest_sha256="deadbeef01234567",
            encrypted_template_envelope={"alg": "AES-256-GCM", "iv_b64": "abc", "ciphertext_b64": "xyz123456789"},
            reference_image_bytes=_IMG_1 * 4,
            device_id="galaxy_a55",
        )
        self.assertTrue(reg["success"])
        self.assertTrue(reg["registered"])
        self.assertEqual(reg["status"], "REGISTERED")
        self.assertEqual(reg["device_id"], "galaxy_a55")
        self.assertNotIn("encrypted_template_envelope_json", reg)

        # Unapproved overwrite must fail and preserve original template_id
        blocked = self.db.register_face_profile(
            user_id="user_lok",
            template_id="face_evil999",
            model_name="MLKit-16.1.7-AlignedCraniofacial128",
            frame_count=4,
            embedding_digest_sha256="evil00001111",
            encrypted_template_envelope={"alg": "AES-256-GCM", "iv_b64": "e1", "ciphertext_b64": "e2"},
            reference_image_bytes=_IMG_2 * 4,
            device_id="other_phone",
            admin_replace_authorized=False,
        )
        self.assertFalse(blocked["success"])
        self.assertEqual(blocked["status"], "ALREADY_REGISTERED")
        self.assertEqual(self.db.get_face_registration_status("user_lok")["template_id"], "face_abc123")

        # Admin-authorized replace updates template & delete clears it
        rep = self.db.register_face_profile(
            user_id="user_lok",
            template_id="face_new456",
            model_name="MLKit-16.1.7-AlignedCraniofacial128",
            frame_count=4,
            embedding_digest_sha256="cafebabe01234567",
            encrypted_template_envelope={"alg": "AES-256-GCM", "iv_b64": "iv2", "ciphertext_b64": "ct234567890"},
            reference_image_bytes=_IMG_2 * 4,
            device_id="galaxy_a55",
            admin_replace_authorized=True,
            replace_reason="Admin re-enrollment",
        )
        self.assertTrue(rep["success"])
        self.assertEqual(rep["template_id"], "face_new456")

        d = self.db.delete_face_profile(user_id="user_lok", admin_authorized=True, reason="Test reset")
        self.assertTrue(d["success"])
        self.assertFalse(self.db.get_face_registration_status("user_lok")["registered"])

    def test_02_verified_places_suggests_sathyabama_without_assuming_coordinates(self):
        initial = self.db.list_verified_places("user_lok")
        self.assertEqual(initial["places"], [])
        self.assertEqual(len(initial["suggested_places"]), 1)
        sugg = initial["suggested_places"][0]
        self.assertEqual(sugg["place_name"], "Sathyabama Institute of Science and Technology")
        self.assertFalse(sugg["coordinates_confirmed"])
        self.assertIsNone(sugg["latitude"])
        self.assertIsNone(sugg["longitude"])

        # Save confirmed College & Office places
        saved = self.db.upsert_verified_place(
            place_name="Sathyabama Institute of Science and Technology",
            category="COLLEGE",
            latitude=12.8725,
            longitude=80.2215,
            geofence_radius_meters=500.0,
            gps_accuracy_meters=14.0,
            user_id="user_lok",
            device_id="galaxy_a55",
        )
        self.assertTrue(saved["success"])
        pid = saved["place"]["place_id"]

        listed = self.db.list_verified_places("user_lok")
        self.assertEqual(len(listed["places"]), 1)
        self.assertEqual(listed["suggested_places"], [])
        self.assertEqual(listed["places"][0]["gps_accuracy_meters"], 14.0)

        deleted = self.db.delete_verified_place(pid, "user_lok")
        self.assertTrue(deleted["deleted"])
        self.assertEqual(self.db.list_verified_places("user_lok")["places"], [])

    def test_place_registration_does_not_claim_a_live_gps_verification(self):
        saved = self.db.upsert_verified_place(
            place_id="photo_exif_place",
            place_name="Photo-tagged College",
            category="COLLEGE",
            latitude=12.9,
            longitude=80.2,
            location_source="PHOTO_EXIF",
            gps_provider="PHOTO_EXIF",
            registration_captured_at_ms=1_797_000_000_000,
        )
        self.assertTrue(saved["success"])
        place = saved["place"]
        self.assertEqual(place["location_source"], "PHOTO_EXIF")
        self.assertEqual(place["registration_captured_at_ms"], 1_797_000_000_000)
        self.assertEqual(place["last_verified_at_utc"], "")
        self.assertEqual(place["last_verified_at_ist"], "Not yet verified")

        self.db.touch_verified_place("photo_exif_place", verified_at="2026-12-13T10:00:00Z", accuracy_meters=12.0)
        updated = self.db.upsert_verified_place(
            place_id="photo_exif_place",
            place_name="Photo-tagged College",
            category="COLLEGE",
            latitude=12.9,
            longitude=80.2,
            location_source="MANUALLY_REGISTERED",
            gps_provider="map_pin",
        )
        self.assertTrue(updated["success"])
        self.assertEqual(updated["place"]["last_verified_at_utc"], "2026-12-13T10:00:00+00:00")

    def test_03_location_aware_9am_to_3pm_and_after_4pm_ist_rules(self):
        # Confirm Office place
        office = self.db.upsert_verified_place(
            place_name="Tech Park Office",
            category="OFFICE",
            latitude=13.0100,
            longitude=80.2100,
            geofence_radius_meters=300.0,
            gps_accuracy_meters=12.0,
            device_id="galaxy_a55",
        )["place"]

        dt_11am = datetime.strptime(f"{self.today} 11:15:00", "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST)
        # 1. At confirmed Office during 9AM-3PM -> live drinking allowed cleanly
        at_off = self.hyd.evaluate_location_policy(
            date_str=self.today,
            hour=11,
            location_context={"latitude": 13.0102, "longitude": 80.2101, "accuracy_meters": 15.0, "location_confirmed": True},
            now_dt=dt_11am,
        )
        self.assertEqual(at_off["location_state"], "LOCATION_VERIFIED")
        self.assertEqual(at_off["location_status"], "AT_OFFICE")
        self.assertTrue(at_off["in_9am_to_3pm_window"])
        self.assertTrue(at_off["allow_live_drinking_at_verified_place"])
        self.assertEqual(at_off["matched_place_id"], office["place_id"])

        # 2. Outside confirmed place during 9AM-3PM -> must NOT classify as college/office
        outside = self.hyd.evaluate_location_policy(
            date_str=self.today,
            hour=11,
            location_context={"latitude": 13.1500, "longitude": 80.3500, "accuracy_meters": 18.0},
            now_dt=dt_11am,
        )
        self.assertEqual(outside["location_status"], "OUTSIDE_CONFIRMED_PLACE")
        self.assertFalse(outside["allow_live_drinking_at_verified_place"])

        # 3. GPS inaccurate & permission denied & unavailable states
        inacc = self.hyd.evaluate_location_policy(
            date_str=self.today,
            hour=11,
            location_context={"latitude": 13.0102, "longitude": 80.2101, "accuracy_meters": 1200.0},
            now_dt=dt_11am,
        )
        self.assertEqual(inacc["location_state"], "GPS_INACCURATE")

        denied = self.hyd.evaluate_location_policy(
            date_str=self.today,
            hour=11,
            location_context={"permission_denied": True},
            now_dt=dt_11am,
        )
        self.assertEqual(denied["location_state"], "PERMISSION_DENIED")

        unavail = self.hyd.evaluate_location_policy(
            date_str=self.today,
            hour=11,
            location_context={},
            now_dt=dt_11am,
        )
        self.assertEqual(unavail["location_state"], "LOCATION_UNAVAILABLE")

        # 4. After 3 PM restores normal requirements; after 4 PM requires location confirmation
        dt_330pm = datetime.strptime(f"{self.today} 15:30:00", "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST)
        at_off_330 = self.hyd.evaluate_location_policy(
            date_str=self.today,
            hour=15,
            location_context={"latitude": 13.0102, "longitude": 80.2101, "accuracy_meters": 15.0},
            now_dt=dt_330pm,
        )
        self.assertTrue(at_off_330["after_3pm_ist"])
        self.assertFalse(at_off_330["allow_live_drinking_at_verified_place"])
        self.assertFalse(at_off_330["requires_location_confirmation"])

        dt_430pm = datetime.strptime(f"{self.today} 16:30:00", "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST)
        unconfirmed_4pm = self.hyd.evaluate_location_policy(
            date_str=self.today,
            hour=16,
            location_context={"latitude": 13.0102, "longitude": 80.2101, "accuracy_meters": 15.0, "location_confirmed": False},
            now_dt=dt_430pm,
        )
        self.assertTrue(unconfirmed_4pm["after_4pm_ist"])
        self.assertTrue(unconfirmed_4pm["requires_location_confirmation"])

    def test_04_live_drinking_capture_validates_without_ml_fabrication_and_awards_once(self):
        slot_id = f"hydration_user_lok_{self.today}_11"
        dt_11am = datetime.strptime(f"{self.today} 11:20:00", "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST)

        # Duplicate sequence frames must be rejected
        dup_res = self.hyd.submit_live_drinking(
            submission_id="sub_ld_dup",
            slot_id=slot_id,
            frame_bytes_list=[_IMG_1 * 4, _IMG_1 * 4, _IMG_2 * 4],
            container_type="OPAQUE_BOTTLE",
            now_dt_override=dt_11am,
        )
        self.assertFalse(dup_res["success"])
        self.assertEqual(dup_res["status"], "DUPLICATE_FRAMES")

        # Valid approved clip -> awards +1 exactly once in score_events
        ok_res = self.hyd.submit_live_drinking(
            submission_id="sub_ld_ok_1",
            slot_id=slot_id,
            frame_bytes_list=[_IMG_1 * 4, _IMG_2 * 4, _IMG_3 * 4],
            container_type="OPAQUE_BOTTLE",
            client_signals={"person_detected": True, "motion_toward_mouth": True},
            location_context={"permission_denied": False, "location_confirmed": True, "confirmed_location": "OFFICE"},
            simulate_status="APPROVED",
            now_dt_override=dt_11am,
        )
        self.assertTrue(ok_res["success"])
        self.assertEqual(ok_res["validation_status"], "APPROVED")
        self.assertEqual(ok_res["new_points_credited"], 1)
        self.assertNotIn("250ml", ok_res["explanation"].lower())

        # Retry/duplicate submission on same hourly slot must NOT award a second point
        dup_slot = self.hyd.submit_live_drinking(
            submission_id="sub_ld_ok_2",
            slot_id=slot_id,
            frame_bytes_list=[_IMG_1 * 4, _IMG_2 * 4, _IMG_3 * 4],
            container_type="OPAQUE_BOTTLE",
            simulate_status="APPROVED",
            now_dt_override=dt_11am,
        )
        self.assertFalse(dup_slot["success"])
        self.assertEqual(dup_slot["status"], "ALREADY_ACCEPTED")
        self.assertEqual(dup_slot["new_points_credited"], 0)

        with self.db._connect() as conn:
            cnt = conn.execute(
                "SELECT COUNT(*) FROM score_events WHERE event_type = 'HOURLY_WATER_INTAKE' AND date = ?",
                (self.today,),
            ).fetchone()[0]
        self.assertEqual(cnt, 1)

        # Offline vision model unavailable must NOT fabricate APPROVED
        analyzer = GeminiHealthAnalyzer(db=self.db)
        off_res = analyzer.analyze_live_drinking_frames(
            submission_id="sub_ld_off",
            hourly_slot_id="slot_x",
            frame_bytes_list=[_IMG_1 * 4, _IMG_2 * 4, _IMG_3 * 4],
            simulate_status="PROVIDER_UNAVAILABLE",
        )
        self.assertEqual(off_res["validation_status"], "NEEDS_RETRY")
        self.assertTrue(off_res["queued_for_retry"])

    def test_05_http_dispatch_routes_for_face_places_and_live_drinking(self):
        from core.face_places_api import dispatch as fp_dispatch
        from core.hydration_api import dispatch as hyd_dispatch

        class DummyHandler:
            def __init__(self, db):
                self.db = db
                self.client_address = ("127.0.0.1", 55555)
                self.headers = {"X-Device-Id": "galaxy_a55"}
                self.responses = []

            def _send_json(self, payload, status=200):
                self.responses.append((status, payload))

        h = DummyHandler(self.db)
        self.assertTrue(fp_dispatch(h, "GET", "/api/face/status", {}))
        st, body = h.responses[-1]
        self.assertEqual(st, 200)
        self.assertFalse(body["registered"])

        b64 = base64.b64encode(_IMG_1 * 4).decode("ascii")
        self.assertTrue(fp_dispatch(h, "POST", "/api/face/register", {}, {
            "template_id": "face_http_1",
            "model_name": "MLKit-16.1.7-AlignedCraniofacial128",
            "frame_count": 4,
            "embedding_digest_sha256": "abc123def456",
            "encrypted_template_envelope": {"alg": "AES-256-GCM", "iv_b64": "iv1", "ciphertext_b64": "cipher_payload_ok"},
            "reference_image_base64": b64,
        }))
        st, body = h.responses[-1]
        self.assertEqual(st, 200)
        self.assertEqual(body["status"], "REGISTERED")

        self.assertTrue(fp_dispatch(h, "POST", "/api/places/confirm", {}, {
            "place_name": "Sathyabama Institute of Science and Technology",
            "category": "COLLEGE",
            "latitude": 12.8725,
            "longitude": 80.2215,
            "geofence_radius_meters": 450,
            "gps_accuracy_meters": 15.0,
        }))
        st, body = h.responses[-1]
        self.assertEqual(st, 200)
        self.assertTrue(body["success"])

        dt_11am = datetime.strptime(f"{self.today} 11:30:00", "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST)
        slot_id = f"hydration_user_lok_{self.today}_11"
        b1 = base64.b64encode(_IMG_1 * 4).decode("ascii")
        b2 = base64.b64encode(_IMG_2 * 4).decode("ascii")
        b3 = base64.b64encode(_IMG_3 * 4).decode("ascii")
        self.assertTrue(hyd_dispatch(h, "POST", "/api/hydration/submit_live_drinking", {}, {
            "submission_id": "sub_http_ld_1",
            "slot_id": slot_id,
            "date": self.today,
            "hour": 11,
            "container_type": "OPAQUE_BOTTLE",
            "clip_frames_base64": [b1, b2, b3],
            "simulate_status": "APPROVED",
            "client_signals": {"person_detected": True, "motion_toward_mouth": True},
        }))
        st, body = h.responses[-1]
        self.assertEqual(st, 200)
        self.assertEqual(body["validation_status"], "APPROVED")
        self.assertEqual(body["new_points_credited"], 1)


if __name__ == "__main__":
    unittest.main()
