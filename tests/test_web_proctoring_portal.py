"""
StrictRecords — Professional Web Proctoring Portal Test Suite
Validates:
1. Responsive UI assets and build integrity
2. QR session pairing, one-time token security, expiration, and duplicate prevention
3. PC preparation checklist & real frame reception validation
4. WebRTC 3-source independent identity isolation (PC_FRONT_CAMERA, IOS_FRONT_CAMERA, IOS_FULL_SCREEN_SHARE)
5. Single source of truth telemetry & staleness enforcement (> 3.0s -> Stalled)
6. Central PC Proctoring Engine & iOS structured observation event correlation
7. Warning severity classification (INFO, ADVISORY, WARNING, CRITICAL)
8. Windows Local Proctor Host companion loopback security, CORS, and rate limiting
9. Simulated 10-minute and 30-minute soak reliability tests
"""

import json
import os
import time
import unittest
from pathlib import Path

from core.proctoring_portal_api import (
    ProctoringPortalManager,
    ProctorSession,
    STREAM_STATUS_RECEIVING,
    STREAM_STATUS_STALLED,
    STREAM_STATUS_CONNECTED,
    STREAM_STATUS_DISCONNECTED,
    STREAM_STATUS_UNKNOWN,
    WARNING_LEVEL_INFO,
    WARNING_LEVEL_ADVISORY,
    WARNING_LEVEL_WARNING,
    WARNING_LEVEL_CRITICAL,
)
from windows.strict_local_proctor_host import LocalProctorHost
from windows.strict_dual_camera_proctor import MultiCameraEventManager, StrictDualCameraProctor


class TestWebProctoringPortal(unittest.TestCase):

    def setUp(self):
        self.mgr = ProctoringPortalManager.get_instance()

    def test_01_frontend_assets_and_csp(self):
        """Verify Vite/React frontend build output exists and has valid CSP."""
        repo_root = Path(__file__).resolve().parents[1]
        dist_html = repo_root / "strictfocus" / "imported-session-ui" / "dist" / "index.html"
        self.assertTrue(dist_html.is_file(), f"dist/index.html not found at {dist_html}")

        with open(dist_html, "r", encoding="utf-8") as f:
            content = f.read()

        # Must have root element
        self.assertIn('id="root"', content)
        # CSP must allow media and connections for proctoring
        self.assertIn("connect-src", content)
        self.assertNotIn("connect-src 'none'", content)
        self.assertIn("media-src 'self' blob:", content)

    def test_02_qr_session_creation_and_expiry(self):
        """Verify unique session ID, short-lived token, QR code URL and expiry."""
        session = self.mgr.create_session(
            user_id="test_student",
            pc_device_id="windows_pc_01",
            ttl_seconds=2,  # 2s for testing expiry
            portal_origin="https://portal.strictrecords.com",
        )
        self.assertTrue(session.session_id.startswith("proc_"))
        self.assertTrue(len(session.pairing_token) >= 32)
        self.assertTrue(session.manual_code.startswith("SR-"))
        self.assertIn(session.pairing_token, session.get_pairing_url())

        # Generate QR code
        qr = session.generate_qr_code_data_url()
        self.assertTrue(qr.startswith("data:image/"))

        # Check not expired initially
        self.assertFalse(session.is_expired())

        # Wait for expiration
        time.sleep(2.1)
        self.assertTrue(session.is_expired())

        # Attempting to pair an expired session must fail
        ok, msg, sess = self.mgr.validate_and_redeem_pairing(session.pairing_token)
        self.assertFalse(ok)
        self.assertIn("expired", msg.lower())

    def test_03_single_use_pairing_token_and_duplicate_prevention(self):
        """Verify single-use token redemption and prevention of unauthorized joins."""
        session = self.mgr.create_session(
            user_id="test_student_2",
            pc_device_id="windows_pc_02",
            ttl_seconds=120,
        )

        token = session.pairing_token

        # Device 1 joins
        ok1, msg1, sess1 = self.mgr.validate_and_redeem_pairing(
            token,
            ios_device_id="iphone_14_pro",
            ios_device_name="Alice's iPhone",
        )
        self.assertTrue(ok1)
        self.assertIsNotNone(sess1)
        self.assertTrue(sess1.is_paired)
        self.assertEqual(sess1.ios_device_id, "iphone_14_pro")

        # Second device attempts to use the same token
        ok2, msg2, sess2 = self.mgr.validate_and_redeem_pairing(
            token,
            ios_device_id="unauthorized_ipad",
            ios_device_name="Bob's iPad",
        )
        self.assertFalse(ok2)
        self.assertIn("already", msg2.lower())

        # Invalid token rejection
        ok3, msg3, sess3 = self.mgr.validate_and_redeem_pairing("totally_invalid_token")
        self.assertFalse(ok3)
        self.assertIn("invalid", msg3.lower())

    def test_04_three_independent_media_sources(self):
        """Verify PC camera, iOS front camera, and iOS screen share have separate identities and metrics."""
        session = self.mgr.create_session()

        # Check 3 independent sources exist
        self.assertIn("PC_FRONT_CAMERA", session.sources)
        self.assertIn("IOS_FRONT_CAMERA", session.sources)
        self.assertIn("IOS_FULL_SCREEN_SHARE", session.sources)

        # Simulate PC camera frame arrival
        session.update_frame_arrival("PC_FRONT_CAMERA", fps=30.0, resolution=[1920, 1080])

        # PC camera is Receiving, but iOS camera is still awaiting frames
        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)
        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["rx_fps"], 30.0)
        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["resolution"], [1920, 1080])

        self.assertNotEqual(session.sources["IOS_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)

        # Now simulate iOS camera arrival
        session.update_frame_arrival("IOS_FRONT_CAMERA", fps=24.5, resolution=[1280, 720])
        self.assertEqual(session.sources["IOS_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)
        self.assertEqual(session.sources["IOS_FRONT_CAMERA"]["rx_fps"], 24.5)

    def test_05_staleness_enforcement_never_fake_green(self):
        """Verify that when frame age > 3.0s, status strictly switches to Stalled."""
        session = self.mgr.create_session()

        # Fresh frame (0.2s ago)
        session.update_frame_arrival("PC_FRONT_CAMERA", timestamp=time.time() - 0.2)
        session.refresh_staleness(staleness_threshold_sec=3.0)
        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)

        # Stale frame (3.5s ago)
        session.update_frame_arrival("PC_FRONT_CAMERA", timestamp=time.time() - 3.5)
        session.refresh_staleness(staleness_threshold_sec=3.0)
        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["status_label"], STREAM_STATUS_STALLED)
        self.assertIn("threshold", session.sources["PC_FRONT_CAMERA"]["classification_reason"])

        # High latency frame (2.0s ago)
        session.update_frame_arrival("PC_FRONT_CAMERA", timestamp=time.time() - 2.0)
        session.refresh_staleness(staleness_threshold_sec=3.0)
        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["status_label"], "Degraded")

    def test_06_text_based_status_bar_formatting(self):
        """Verify status header summary string matches source-specific readable labels."""
        session = self.mgr.create_session()
        session.update_frame_arrival("PC_FRONT_CAMERA", timestamp=time.time())
        session.update_frame_arrival("IOS_FRONT_CAMERA", timestamp=time.time())

        summary = session.compute_summary_string()

        # Pure readable words, no icon gibberish
        self.assertIn("Session: Active", summary)
        self.assertIn("PC Camera: Receiving", summary)
        self.assertIn("iOS Camera: Receiving", summary)
        self.assertIn("Signalling: Connected", summary)
        self.assertIn("Warnings:", summary)

    def test_07_cross_view_observation_correlation_and_warning_levels(self):
        """
        Verify iOS observation events are correlated with PC camera over 3.0s window:
        - IOS_FACE_NOT_VISIBLE while PC sees user -> ADVISORY (not violation)
        - Both cameras indicate absence -> WARNING
        - IOS_EXTRA_PERSON -> CRITICAL / WARNING
        """
        session = self.mgr.create_session()
        session.update_frame_arrival("PC_FRONT_CAMERA", timestamp=time.time())

        # 1. Orientation change -> INFO
        res_info = self.mgr.record_observation(session.session_id, {
            "event_type": "IOS_ORIENTATION_CHANGED",
            "source_id": "IOS_FRONT_CAMERA",
            "confidence": 0.95,
        })
        self.assertTrue(res_info["success"])
        self.assertTrue(res_info["warning_generated"])
        self.assertEqual(res_info["warning"]["severity"], WARNING_LEVEL_INFO)

        # 2. Face not visible on iOS, but PC camera is actively receiving -> ADVISORY
        res_adv = self.mgr.record_observation(session.session_id, {
            "event_type": "IOS_FACE_NOT_VISIBLE",
            "source_id": "IOS_FRONT_CAMERA",
            "confidence": 0.85,
        })
        self.assertTrue(res_adv["success"])
        self.assertTrue(res_adv["warning_generated"])
        self.assertEqual(res_adv["warning"]["severity"], WARNING_LEVEL_ADVISORY)
        self.assertIn("PC camera verified present", res_adv["warning"]["description"])

        # 3. Simulate PC camera also failing / losing face
        session.sources["PC_FRONT_CAMERA"]["status_label"] = STREAM_STATUS_STALLED
        res_warn = self.mgr.record_observation(session.session_id, {
            "event_type": "IOS_FACE_NOT_VISIBLE",
            "source_id": "IOS_FRONT_CAMERA",
            "confidence": 0.88,
        })
        self.assertEqual(res_warn["warning"]["severity"], WARNING_LEVEL_WARNING)
        self.assertIn("Repeated face absence", res_warn["warning"]["description"])

        # 4. Extra person detected -> CRITICAL (confidence > 0.85)
        res_crit = self.mgr.record_observation(session.session_id, {
            "event_type": "IOS_EXTRA_PERSON",
            "source_id": "IOS_FRONT_CAMERA",
            "confidence": 0.92,
        })
        self.assertEqual(res_crit["warning"]["severity"], WARNING_LEVEL_CRITICAL)

        # 5. Low confidence event -> filtered without alert
        res_low = self.mgr.record_observation(session.session_id, {
            "event_type": "UNKNOWN_ARTIFACT",
            "source_id": "IOS_FRONT_CAMERA",
            "confidence": 0.20,
        })
        self.assertFalse(res_low["warning_generated"])

    def test_08_multi_camera_event_deduplication(self):
        """Verify MultiCameraEventManager correlates dual-camera events within 3.0s window."""
        fused = []
        mgr = MultiCameraEventManager(
            time_correlation_window_sec=3.0,
            on_fused_violation=lambda evt: fused.append(evt),
        )

        t0 = time.time()
        # Event 1 from Windows camera
        should_pen1, rec1 = mgr.record_candidate({
            "camera_source_id": "WINDOWS",
            "event_type": "GAZE_AWAY",
            "detection_timestamp": t0,
        })
        self.assertTrue(should_pen1)
        self.assertEqual(rec1["detection_status"], "CONFIRMED")
        self.assertEqual(len(fused), 1)

        # Event 2 from iOS camera within 1.5s of same physical event
        should_pen2, rec2 = mgr.record_candidate({
            "camera_source_id": "IOS",
            "event_type": "GAZE_AWAY",
            "detection_timestamp": t0 + 1.5,
        })
        # Must be deduplicated! Should not penalize student twice for the same gaze shift
        self.assertFalse(should_pen2)
        self.assertEqual(rec2["detection_status"], "CORRELATED")
        self.assertEqual(rec2["related_event_id"], rec1["event_id"])
        self.assertEqual(len(fused), 1)

    def test_09_windows_local_proctor_host_security(self):
        """Verify Local Proctor Host loopback security, CORS allowlisting, and token verification."""
        host = LocalProctorHost.get_instance()
        token = host.get_token()

        # Valid origins
        ok1, _ = host.validate_request("https://strict-session.local", token)
        self.assertTrue(ok1)

        ok2, _ = host.validate_request("http://localhost:8765", token)
        self.assertTrue(ok2)

        # Disallowed external origin
        ok3, msg3 = host.validate_request("https://malicious-external-site.com", token)
        self.assertFalse(ok3)
        self.assertIn("not permitted", msg3.lower())

        # Rate limiting test
        for _ in range(120):
            host.check_rate_limit("127.0.0.1", max_per_minute=120)
        # 121st request exceeds rate limit
        self.assertFalse(host.check_rate_limit("127.0.0.1", max_per_minute=120))

    def test_10_soak_reliability_simulation(self):
        """Simulate extended 10-minute and 30-minute intervals verifying independence and stall recovery."""
        session = self.mgr.create_session()

        # Start with healthy streams
        now = time.time()
        session.update_frame_arrival("PC_FRONT_CAMERA", timestamp=now)
        session.update_frame_arrival("IOS_FRONT_CAMERA", timestamp=now)
        session.refresh_staleness()

        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)
        self.assertEqual(session.sources["IOS_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)

        # Simulate iOS network glitch at minute 5 (10s stall on iOS only)
        now_glitch = now + 300.0
        session.update_frame_arrival("PC_FRONT_CAMERA", timestamp=now_glitch)
        # iOS has not sent a frame for 10s
        session.sources["IOS_FRONT_CAMERA"]["last_frame_timestamp"] = now_glitch - 10.0

        # Evaluate at glitch moment
        session.refresh_staleness(staleness_threshold_sec=3.0, now=now_glitch)

        # Independence: PC Camera is still RECEIVING! iOS Camera is STALLED.
        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)
        self.assertEqual(session.sources["IOS_FRONT_CAMERA"]["status_label"], STREAM_STATUS_STALLED)

        # Simulate iOS reconnection & recovery at minute 6
        now_recover = now_glitch + 60.0
        session.update_frame_arrival("IOS_FRONT_CAMERA", timestamp=now_recover)
        session.update_frame_arrival("PC_FRONT_CAMERA", timestamp=now_recover)
        session.refresh_staleness(staleness_threshold_sec=3.0, now=now_recover)

        # Both cameras restored to RECEIVING
        self.assertEqual(session.sources["PC_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)
        self.assertEqual(session.sources["IOS_FRONT_CAMERA"]["status_label"], STREAM_STATUS_RECEIVING)


if __name__ == "__main__":
    unittest.main()
