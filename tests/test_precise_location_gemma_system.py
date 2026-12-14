"""Comprehensive tests for Precise GPS Location Registration, Map Verification, Versioning, Offline Queue & Gemma Validation."""
from __future__ import annotations

import base64
import hashlib
import json
import os
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock, patch

from core.database import StrictRecordsDB
from core.face_places_api import dispatch as fp_dispatch
from core.global_location_engine import (
    evaluate_location_for_activity,
    search_places,
    verify_location_evidence_with_gemma,
)
from core.ui_dashboard import DASHBOARD_HTML


class _StubHandler:
    def __init__(self, db: StrictRecordsDB):
        self.db = db
        self.client_address = ("127.0.0.1", 55220)
        self.headers = {}
        self.last_status = None
        self.last_body = None

    def _send_json(self, body, status=200):
        self.last_status = status
        self.last_body = body


class TestPreciseLocationGemmaSystem(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.db = StrictRecordsDB(os.path.join(self._tmp.name, "precise_loc.db"))
        self.h = _StubHandler(self.db)

    def tearDown(self):
        self._tmp.cleanup()

    def test_01_default_geofence_150m_and_admin_configurable_radius(self):
        self.assertEqual(self.db.get_default_geofence_radius_meters(), 150.0)

        # Registering a place without explicit radius defaults to 150m
        fp_dispatch(
            self.h,
            "POST",
            "/api/places/confirm",
            {},
            {
                "place_id": "place_college_sathyabama",
                "place_name": "Sathyabama Institute of Science and Technology",
                "address": "Semmencheri, Rajiv Gandhi Salai (OMR), Chennai, Tamil Nadu",
                "category": "COLLEGE",
                "latitude": 12.87292,
                "longitude": 80.22215,
                "external_place_id": "osm_way_102938",
                "gps_accuracy_meters": 11.5,
                "confirmation_status": "CONFIRMED",
            },
        )
        self.assertEqual(self.h.last_status, 200)
        saved_place = self.h.last_body["place"]
        self.assertEqual(saved_place["geofence_radius_meters"], 150.0)
        self.assertEqual(saved_place["version"], 1)
        self.assertEqual(saved_place["external_place_id"], "osm_way_102938")

        # Admin configures default radius to 220m via /api/places/config
        fp_dispatch(
            self.h,
            "POST",
            "/api/places/config",
            {},
            {"default_geofence_radius_meters": 220.0, "admin_authorized": True},
        )
        self.assertEqual(self.h.last_status, 200)
        self.assertEqual(self.db.get_default_geofence_radius_meters(), 220.0)

    def test_02_search_this_area_viewbox_and_multiple_places_registry(self):
        fake_nominatim = json.dumps(
            [
                {
                    "osm_type": "way",
                    "osm_id": 884120,
                    "name": "Sathyabama Institute of Science and Technology",
                    "display_name": "Sathyabama Institute of Science and Technology, Semmencheri, Chennai, 600119",
                    "lat": "12.87292",
                    "lon": "80.22215",
                    "type": "university",
                    "class": "amenity",
                }
            ]
        ).encode("utf-8")

        class _FakeResp:
            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self):
                return fake_nominatim

        captured_urls = []

        def _fake_urlopen(req, timeout=4.5):
            captured_urls.append(req.full_url if hasattr(req, "full_url") else str(req))
            return _FakeResp()

        with patch("core.global_location_engine.urllib.request.urlopen", side_effect=_fake_urlopen):
            fp_dispatch(
                self.h,
                "GET",
                "/api/places/search",
                {
                    "q": ["Sathyabama"],
                    "lat": ["12.8730"],
                    "lon": ["80.2220"],
                    "viewbox": ["80.2000,12.8900,80.2400,12.8500"],
                },
                {},
            )

        self.assertEqual(self.h.last_status, 200)
        self.assertTrue(any("viewbox=" in u for u in captured_urls))
        cand = self.h.last_body["candidates"][0]
        self.assertEqual(cand["external_place_id"], "osm_way_884120")
        self.assertEqual(cand["category"], "COLLEGE")
        self.assertIn("Semmencheri", cand["address"])

        # Register multiple categories (College, Gym, Home, Office, Travel, Other) without duplication
        for pid, name, cat, lat, lon in [
            ("pl_col", "Sathyabama Campus", "COLLEGE", 12.8729, 80.2221),
            ("pl_gym", "Slam Fitness OMR", "GYM", 12.8912, 80.2275),
            ("pl_home", "Sholinganallur Home", "HOME", 12.9010, 80.2279),
            ("pl_off", "TIDEL Park Office", "OFFICE", 12.9896, 80.2485),
            ("pl_trv", "Chennai Central", "TRAVEL", 13.0827, 80.2707),
            ("pl_oth", "Study Library", "CUSTOM", 12.9120, 80.2290),
        ]:
            self.db.upsert_verified_place(
                place_id=pid,
                place_name=name,
                category=cat,
                latitude=lat,
                longitude=lon,
                geofence_radius_meters=150.0,
                gps_accuracy_meters=12.0,
            )

        fp_dispatch(self.h, "GET", "/api/places", {}, {})
        self.assertEqual(self.h.last_status, 200)
        self.assertEqual(len(self.h.last_body["places"]), 6)

    def test_03_geofence_inside_outside_inaccurate_stale_and_mock_gps_protection(self):
        self.db.upsert_verified_place(
            place_id="pl_sath",
            place_name="Sathyabama Institute of Science and Technology",
            category="COLLEGE",
            latitude=12.87290,
            longitude=80.22210,
            geofence_radius_meters=150.0,
            gps_accuracy_meters=10.0,
        )
        now_utc = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

        # 1. Inside 150m geofence (~35m away) -> LOCATION MATCHED
        inside = evaluate_location_for_activity(
            self.db,
            activity_type="COLLEGE",
            selected_place_id="pl_sath",
            gps_fix={
                "latitude": 12.87315,
                "longitude": 80.22225,
                "accuracy_meters": 14.0,
                "captured_at_utc": now_utc,
            },
            check_freshness=True,
        )
        self.assertTrue(inside["verified"])
        self.assertEqual(inside["ui_status"], "LOCATION MATCHED")
        self.assertLess(inside["distance_meters"], 150.0)

        # 2. Outside 150m geofence (~900m away) -> LOCATION MISMATCH
        outside = evaluate_location_for_activity(
            self.db,
            activity_type="COLLEGE",
            selected_place_id="pl_sath",
            gps_fix={
                "latitude": 12.88100,
                "longitude": 80.22210,
                "accuracy_meters": 12.0,
                "captured_at_utc": now_utc,
            },
            check_freshness=True,
        )
        self.assertFalse(outside["verified"])
        self.assertEqual(outside["ui_status"], "LOCATION MISMATCH")
        self.assertEqual(outside["status"], "OUTSIDE_REGISTERED_GEOFENCE")

        # 3. Poor horizontal accuracy (> 500m) -> ACCURACY INSUFFICIENT
        poor_acc = evaluate_location_for_activity(
            self.db,
            activity_type="COLLEGE",
            selected_place_id="pl_sath",
            gps_fix={
                "latitude": 12.87290,
                "longitude": 80.22210,
                "accuracy_meters": 680.0,
                "captured_at_utc": now_utc,
            },
            check_freshness=True,
        )
        self.assertFalse(poor_acc["verified"])
        self.assertEqual(poor_acc["ui_status"], "ACCURACY INSUFFICIENT")

        # 4. Stale live GPS fix (15 minutes old) -> rejected when check_freshness=True
        stale_utc = (datetime.now(timezone.utc) - timedelta(minutes=15)).strftime("%Y-%m-%dT%H:%M:%SZ")
        stale = evaluate_location_for_activity(
            self.db,
            activity_type="COLLEGE",
            selected_place_id="pl_sath",
            gps_fix={
                "latitude": 12.87290,
                "longitude": 80.22210,
                "accuracy_meters": 10.0,
                "captured_at_utc": stale_utc,
            },
            check_freshness=True,
        )
        self.assertFalse(stale["verified"])
        self.assertEqual(stale["reason"], "STALE_GPS_FIX")
        self.assertEqual(stale["ui_status"], "ACCURACY INSUFFICIENT")

        # 5. Mocked / simulated GPS fix -> rejected immediately
        mocked = evaluate_location_for_activity(
            self.db,
            activity_type="COLLEGE",
            selected_place_id="pl_sath",
            gps_fix={
                "latitude": 12.87290,
                "longitude": 80.22210,
                "accuracy_meters": 5.0,
                "captured_at_utc": now_utc,
                "is_mock": True,
            },
            check_freshness=True,
        )
        self.assertFalse(mocked["verified"])
        self.assertEqual(mocked["reason"], "MOCK_LOCATION_REJECTED")
        self.assertEqual(mocked["ui_status"], "LOCATION MISMATCH")

    def test_04_gemma_evidence_validation_never_overrides_failed_gps_and_preserves_versioned_history(self):
        self.db.upsert_verified_place(
            place_id="pl_sath_v",
            place_name="Sathyabama Main Arch",
            address="Semmencheri, Chennai",
            category="COLLEGE",
            latitude=12.87290,
            longitude=80.22210,
            geofence_radius_meters=150.0,
            gps_accuracy_meters=12.0,
        )
        now_utc = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        jpeg_bytes = b"\xff\xd8\xff\xe0" + b"CAMPUS_PHOTO_DATA_" * 30 + b"\xff\xd9"
        sha256_hex = hashlib.sha256(jpeg_bytes).hexdigest()
        b64_img = base64.b64encode(jpeg_bytes).decode("ascii")

        fake_gemma = MagicMock()
        fake_gemma.probe.return_value = {"ok": True, "vision_ready": True, "model_name": "gemma-4-E2B-it"}
        fake_gemma.infer_json.return_value = {
            "verdict": "APPROVED",
            "activity_consistent": True,
            "surroundings_relevant": True,
            "metadata_consistent": True,
            "confidence": 0.89,
            "explanation": "Campus academic block visible in daylight.",
        }

        # Case A: Inside geofence + Gemma APPROVED -> final verdict APPROVED (version 1)
        with patch("core.lmstudio_validator.LMStudioValidator", return_value=fake_gemma):
            fp_dispatch(
                self.h,
                "POST",
                "/api/places/verify_evidence",
                {},
                {
                    "evidence_id": "loc_ev_inside_001",
                    "activity_type": "COLLEGE",
                    "place_id": "pl_sath_v",
                    "latitude": 12.87300,
                    "longitude": 80.22215,
                    "accuracy_meters": 11.0,
                    "captured_at_utc": now_utc,
                    "image_base64": b64_img,
                    "image_sha256": sha256_hex,
                    "live_capture": True,
                },
            )
        self.assertEqual(self.h.last_status, 200)
        self.assertEqual(self.h.last_body["verdict"], "APPROVED")
        self.assertEqual(self.h.last_body["ui_status"], "APPROVED")
        self.assertTrue(self.h.last_body["gps_verified"])
        self.assertEqual(self.h.last_body["record"]["place_version"], 1)
        # Raw photo bytes were sent to Gemma vision
        self.assertEqual(fake_gemma.infer_json.call_args.kwargs["images"][0], jpeg_bytes)

        # Idempotent upload replay with same evidence_id does not duplicate records
        fp_dispatch(
            self.h,
            "POST",
            "/api/places/verify_evidence",
            {},
            {
                "evidence_id": "loc_ev_inside_001",
                "activity_type": "COLLEGE",
                "place_id": "pl_sath_v",
                "latitude": 12.87300,
                "longitude": 80.22215,
                "accuracy_meters": 11.0,
                "captured_at_utc": now_utc,
                "image_base64": b64_img,
                "image_sha256": sha256_hex,
            },
        )
        self.assertEqual(self.h.last_status, 200)
        self.assertTrue(self.h.last_body["idempotent_replay"])

        # Case B: Outside geofence + Gemma says APPROVED -> deterministic GPS wins, verdict MUST be REJECTED!
        with patch("core.lmstudio_validator.LMStudioValidator", return_value=fake_gemma):
            res_outside = verify_location_evidence_with_gemma(
                self.db,
                account_id="user_lok",
                activity_type="COLLEGE",
                selected_place_id="pl_sath_v",
                gps_fix={
                    "latitude": 12.95000,
                    "longitude": 80.25000,
                    "accuracy_meters": 10.0,
                    "captured_at_utc": now_utc,
                },
                image_bytes=jpeg_bytes,
                evidence_id="loc_ev_outside_002",
                check_freshness=True,
            )
        self.assertFalse(res_outside["gps_verified"])
        self.assertEqual(res_outside["gemma_verdict"], "APPROVED")
        self.assertEqual(res_outside["verdict"], "REJECTED")
        self.assertEqual(res_outside["ui_status"], "LOCATION MISMATCH")

        # Case C: Gemma offline/unavailable -> preserved as PENDING_MODEL (never fabricated approval or discarded!)
        offline_gemma = MagicMock()
        offline_gemma.probe.return_value = {"ok": False, "vision_ready": False}
        with patch("core.lmstudio_validator.LMStudioValidator", return_value=offline_gemma):
            res_pending = verify_location_evidence_with_gemma(
                self.db,
                account_id="user_lok",
                activity_type="COLLEGE",
                selected_place_id="pl_sath_v",
                gps_fix={
                    "latitude": 12.87300,
                    "longitude": 80.22215,
                    "accuracy_meters": 12.0,
                    "captured_at_utc": now_utc,
                },
                image_bytes=jpeg_bytes,
                evidence_id="loc_ev_pending_003",
                check_freshness=True,
            )
        self.assertTrue(res_pending["gps_verified"])
        self.assertEqual(res_pending["gemma_verdict"], "PENDING_MODEL")
        self.assertEqual(res_pending["verdict"], "PENDING_MODEL")

        # Case D: Edit registered place coordinates (v1 -> v2) and verify conflict detection + frozen v1 evidence!
        fp_dispatch(
            self.h,
            "POST",
            "/api/places/confirm",
            {},
            {
                "place_id": "pl_sath_v",
                "place_name": "Sathyabama Research Park Gate",
                "category": "COLLEGE",
                "latitude": 12.87550,
                "longitude": 80.22550,
                "geofence_radius_meters": 180.0,
                "expected_version": 1,
                "confirmation_status": "CONFIRMED",
            },
        )
        self.assertEqual(self.h.last_status, 200)
        self.assertEqual(self.h.last_body["place"]["version"], 2)

        # Stale expected_version=1 now returns HTTP 409 conflict
        fp_dispatch(
            self.h,
            "POST",
            "/api/places/confirm",
            {},
            {
                "place_id": "pl_sath_v",
                "place_name": "Stale Edit",
                "category": "COLLEGE",
                "latitude": 12.87600,
                "longitude": 80.22600,
                "expected_version": 1,
            },
        )
        self.assertEqual(self.h.last_status, 409)

        # Historical evidence loc_ev_inside_001 STILL retains original v1 coordinates (12.87290, 80.22210)!
        ev_rows = self.db.list_location_evidence_submissions(account_id="user_lok")
        ev1 = next(e for e in ev_rows if e["evidence_id"] == "loc_ev_inside_001")
        self.assertEqual(ev1["place_version"], 1)
        self.assertAlmostEqual(ev1["place_snapshot"]["latitude"], 12.87290, places=5)
        self.assertAlmostEqual(ev1["place_snapshot"]["longitude"], 80.22210, places=5)

    def test_05_offline_location_evidence_sync_batch_and_shared_dashboard_ui(self):
        self.db.upsert_verified_place(
            place_id="pl_gym_1",
            place_name="Iron Temple Gym",
            category="GYM",
            latitude=12.9010,
            longitude=80.2279,
            geofence_radius_meters=150.0,
            gps_accuracy_meters=10.0,
        )
        jpeg_bytes = b"\xff\xd8\xff\xe0" + b"GYM_OFFLINE_SNAPSHOT_" * 20 + b"\xff\xd9"
        sha = hashlib.sha256(jpeg_bytes).hexdigest()

        offline_gemma = MagicMock()
        offline_gemma.probe.return_value = {"ok": False, "vision_ready": False}
        with patch("core.lmstudio_validator.LMStudioValidator", return_value=offline_gemma):
            batch = self.db.process_sync_events_batch(
                "android_a55",
                [
                    {
                        "event_id": "evt_loc_ev_sync_01",
                        "event_type": "LOCATION_EVIDENCE_VERIFY",
                        "timestamp": "2026-12-10T11:00:00Z",
                        "payload": {
                            "evidence_id": "loc_ev_offline_gym_01",
                            "activity_type": "GYM",
                            "place_id": "pl_gym_1",
                            "location_fix": {
                                "latitude": 12.9011,
                                "longitude": 80.2280,
                                "accuracy_meters": 13.0,
                                "captured_at_utc": "2026-12-10T10:58:00Z",
                            },
                            "image_base64": base64.b64encode(jpeg_bytes).decode("ascii"),
                            "image_sha256": sha,
                            "offline_gemma_result": {
                                "verdict": "APPROVED",
                                "explanation": "Evaluated offline on Android Gemma 4 E2B.",
                                "confidence": 0.84,
                            },
                        },
                    }
                ],
            )
        self.assertIn("evt_loc_ev_sync_01", batch["processed_event_ids"])

        # Shared /api/places endpoint returns both registered places and synced evidence for APK, EXE & Web
        fp_dispatch(self.h, "GET", "/api/places", {}, {})
        self.assertEqual(self.h.last_status, 200)
        self.assertTrue(any(e["evidence_id"] == "loc_ev_offline_gym_01" for e in self.h.last_body["recent_evidence"]))

        # Shared Web/EXE DASHBOARD_HTML exposes interactive Leaflet map controls & IME-safe search
        self.assertIn("overviewPlacesMapContainer", DASHBOARD_HTML)
        self.assertIn("fitAllWebPlaceMarkers", DASHBOARD_HTML)
        self.assertIn("searchWebPlacesThisArea", DASHBOARD_HTML)
        self.assertIn("webPlaceConfirmPinCheckbox", DASHBOARD_HTML)
        self.assertIn("event.isComposing || event.keyCode === 229", DASHBOARD_HTML)


if __name__ == "__main__":
    unittest.main()
