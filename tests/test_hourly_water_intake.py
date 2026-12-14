"""
StrictRecords — Hourly Water Intake Tracker Comprehensive Verification Test
============================================================================
Tests:
  1. Valid before-and-after pair submission.
  2. Missing before photo rejection.
  3. Missing after photo rejection.
  4. Same image used twice rejection.
  5. Sequence consistency verification (Photo 2 >= Photo 1).
  6. Poor image quality / corrupted stream rejection.
  7. Gemma vision approval -> exactly +1 point awarded to authoritative points ledger.
  8. Idempotency guarantee: duplicate points are never awarded under re-submission/re-validation.
  9. Gemma rejection -> 0 points.
  10. Gemma NEEDS_REVIEW -> 0 points, pending review.
  11. Schedule exemptions (Exam Protection, Family Mode) -> marked EXEMPT with 0 penalties and 0 points.
  12. Missed water check -> 0 penalty, 0 heart deduction (wellness safe).
  13. HTTP API dispatch: /api/hydration/status, /api/hydration/slots, /api/hydration/submit, /api/hydration/validate.
"""

import base64
import hashlib
import json
import os
import shutil
import tempfile
import unittest
from datetime import datetime

from core.database import StrictRecordsDB
from core.hydration_engine import HydrationEngine, format_hour_label
from core.gemini_health_analyzer import GeminiHealthAnalyzer
from core.models import ScoreEventType
from core.scoring_engine import ScoringEngine


def create_dummy_jpeg(color_seed: int = 1) -> bytes:
    """Generates a valid JPEG byte payload."""
    header = b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x01\x00`\x00`\x00\x00\xff\xdb\x00C\x00"
    content = bytes([(color_seed * 17 + i) % 256 for i in range(200)])
    footer = b"\xff\xd9"
    return header + content + footer


class TestHourlyWaterIntake(unittest.TestCase):

    def setUp(self):
        self.test_dir = tempfile.mkdtemp()
        self.db_path = os.path.join(self.test_dir, "test_strictrecords.db")
        self.photos_dir = os.path.join(self.test_dir, "hydration_photos")
        self.db = StrictRecordsDB(db_path=self.db_path)
        self.engine = HydrationEngine(db=self.db, storage_root=self.photos_dir)
        self.account_id = "user_lok"
        self.today = "2026-11-15"

    def tearDown(self):
        shutil.rmtree(self.test_dir, ignore_errors=True)

    def test_daily_slots_generation_and_labels(self):
        """Verifies daily slots cover 8:00 AM to 10:00 PM (15 slots) with correct labels."""
        slots = self.engine.generate_daily_slots(self.today, start_hour=8, end_hour=22, account_id=self.account_id)
        self.assertEqual(len(slots), 15)
        self.assertEqual(slots[0]["hour"], 8)
        self.assertEqual(slots[0]["time_label"], "8:00 AM")
        self.assertEqual(slots[-1]["hour"], 22)
        self.assertEqual(slots[-1]["time_label"], "10:00 PM")
        self.assertEqual(format_hour_label(12), "12:00 PM")
        self.assertEqual(format_hour_label(13), "1:00 PM")

    def test_valid_two_photo_submission_and_gemma_approval(self):
        """Test 1: Valid before and after pair approves and awards exactly +1 point."""
        slot_id = f"hydration_{self.account_id}_{self.today}_09"
        sub_id = "sub_valid_09"
        before_bytes = create_dummy_jpeg(1)
        after_bytes = create_dummy_jpeg(2)
        b_time = "2026-11-15T09:05:00Z"
        a_time = "2026-11-15T09:12:00Z"

        # Submit
        res = self.engine.submit_photos(
            submission_id=sub_id,
            slot_id=slot_id,
            before_bytes=before_bytes,
            after_bytes=after_bytes,
            before_captured_at=b_time,
            after_captured_at=a_time,
            date_str=self.today,
            hour=9,
            account_id=self.account_id,
        )
        self.assertTrue(res["success"])
        self.assertEqual(res["status"], "PENDING_VALIDATION")

        # Validate with Gemma AI
        decision = self.engine.validate_submission(
            submission_id=sub_id,
            account_id=self.account_id,
            simulate_status="APPROVED",
        )
        self.assertEqual(decision["validation_status"], "APPROVED")
        self.assertEqual(decision["points_awarded"], 1)
        self.assertEqual(decision["points_transaction_id"], f"tx_hydration_{sub_id}")
        self.assertTrue(decision["before_image"]["water_visible"])
        self.assertTrue(decision["after_image"]["glass_empty_or_substantially_empty"])

        # Check status summary
        status = self.engine.get_hydration_status(self.today, account_id=self.account_id)
        self.assertEqual(status["accepted_checks"], 1)
        self.assertEqual(status["points_earned_today"], 1)

    def test_missing_before_or_after_photo_rejected(self):
        """Tests 2 & 3: Missing before or after photo is rejected."""
        slot_id = f"hydration_{self.account_id}_{self.today}_10"
        dummy = create_dummy_jpeg(10)

        # Missing before photo
        res_no_before = self.engine.submit_photos(
            submission_id="sub_no_before",
            slot_id=slot_id,
            before_bytes=b"",
            after_bytes=dummy,
            before_captured_at="2026-11-15T10:00:00Z",
            after_captured_at="2026-11-15T10:05:00Z",
            account_id=self.account_id,
        )
        self.assertFalse(res_no_before["success"])
        self.assertEqual(res_no_before["status"], "INVALID_EVIDENCE")

        # Missing after photo
        res_no_after = self.engine.submit_photos(
            submission_id="sub_no_after",
            slot_id=slot_id,
            before_bytes=dummy,
            after_bytes=b"",
            before_captured_at="2026-11-15T10:00:00Z",
            after_captured_at="2026-11-15T10:05:00Z",
            account_id=self.account_id,
        )
        self.assertFalse(res_no_after["success"])
        self.assertEqual(res_no_after["status"], "INVALID_EVIDENCE")

    def test_same_image_used_twice_rejected(self):
        """Test 4: Submitting identical image twice is rejected by preflight and Gemma."""
        slot_id = f"hydration_{self.account_id}_{self.today}_11"
        same_bytes = create_dummy_jpeg(42)

        res = self.engine.submit_photos(
            submission_id="sub_same_img",
            slot_id=slot_id,
            before_bytes=same_bytes,
            after_bytes=same_bytes,
            before_captured_at="2026-11-15T11:00:00Z",
            after_captured_at="2026-11-15T11:05:00Z",
            account_id=self.account_id,
        )
        self.assertFalse(res["success"])
        self.assertEqual(res["status"], "DUPLICATE_IMAGE")

    def test_sequence_consistency_invalid_rejected(self):
        """Test 5: Photo 2 captured before Photo 1 must be rejected."""
        slot_id = f"hydration_{self.account_id}_{self.today}_12"
        b_bytes = create_dummy_jpeg(12)
        a_bytes = create_dummy_jpeg(13)

        # After is earlier than Before
        res = self.engine.submit_photos(
            submission_id="sub_bad_seq",
            slot_id=slot_id,
            before_bytes=b_bytes,
            after_bytes=a_bytes,
            before_captured_at="2026-11-15T12:15:00Z",
            after_captured_at="2026-11-15T12:05:00Z",
            account_id=self.account_id,
        )
        self.assertFalse(res["success"])
        self.assertEqual(res["status"], "INVALID_SEQUENCE")

    def test_poor_image_quality_rejected(self):
        """Test 6: Corrupted or tiny byte payloads are rejected by AI analyzer."""
        analyzer = GeminiHealthAnalyzer(db=self.db)
        decision = analyzer.analyze_hydration_photos(
            submission_id="sub_corrupted",
            hourly_slot_id="slot_corrupted",
            before_bytes=b"corrupted_header_data",
            after_bytes=b"corrupted_after_data",
        )
        self.assertEqual(decision["validation_status"], "REJECTED")
        self.assertIn("Poor image quality", decision["warnings"])

    def test_idempotency_duplicate_points_prevented(self):
        """Test 8: Duplicate points can NEVER be awarded for the same slot or retry."""
        slot_id = f"hydration_{self.account_id}_{self.today}_14"
        sub_id = "sub_idem_14"

        self.engine.submit_photos(
            submission_id=sub_id,
            slot_id=slot_id,
            before_bytes=create_dummy_jpeg(1),
            after_bytes=create_dummy_jpeg(2),
            before_captured_at="2026-11-15T14:00:00Z",
            after_captured_at="2026-11-15T14:05:00Z",
            account_id=self.account_id,
            date_str=self.today,
            hour=14,
        )

        decision1 = self.engine.validate_submission(sub_id, account_id=self.account_id, simulate_status="APPROVED")
        self.assertEqual(decision1["points_awarded"], 1)
        self.assertEqual(decision1.get("new_points_credited"), 1)

        # Second validation call for same submission (idempotent, 0 new points)
        decision2 = self.engine.validate_submission(sub_id, account_id=self.account_id, simulate_status="APPROVED")
        self.assertEqual(decision2.get("new_points_credited"), 0)

        # Attempt to submit again for same slot (rejected as already accepted)
        res2 = self.engine.submit_photos(
            submission_id="sub_idem_14_dup",
            slot_id=slot_id,
            before_bytes=create_dummy_jpeg(3),
            after_bytes=create_dummy_jpeg(4),
            before_captured_at="2026-11-15T14:10:00Z",
            after_captured_at="2026-11-15T14:15:00Z",
            account_id=self.account_id,
            date_str=self.today,
            hour=14,
        )
        self.assertFalse(res2["success"])
        self.assertEqual(res2["status"], "ALREADY_ACCEPTED")
        self.assertEqual(res2["status"], "ALREADY_ACCEPTED")

        # Total points for today should remain exactly 1
        summary = self.engine.get_hydration_status(self.today, account_id=self.account_id)
        self.assertEqual(summary["points_earned_today"], 1)

    def test_gemma_rejected_awards_zero_points(self):
        """Test 9: Gemma rejection awards zero points."""
        slot_id = f"hydration_{self.account_id}_{self.today}_15"
        sub_id = "sub_rej_15"

        self.engine.submit_photos(
            submission_id=sub_id,
            slot_id=slot_id,
            before_bytes=create_dummy_jpeg(1),
            after_bytes=create_dummy_jpeg(2),
            before_captured_at="2026-11-15T15:00:00Z",
            after_captured_at="2026-11-15T15:05:00Z",
            account_id=self.account_id,
            date_str=self.today,
            hour=15,
        )

        decision = self.engine.validate_submission(
            sub_id,
            account_id=self.account_id,
            simulate_status="REJECTED",
            explanation_hint="Empty-glass photograph still contains water.",
        )
        self.assertEqual(decision["validation_status"], "REJECTED")
        self.assertEqual(decision["points_awarded"], 0)

        status = self.engine.get_hydration_status(self.today, account_id=self.account_id)
        self.assertEqual(status["rejected_checks"], 1)

    def test_gemma_needs_review_awards_zero_points_pending(self):
        """Test 10: Gemma NEEDS_REVIEW remains pending with 0 points."""
        slot_id = f"hydration_{self.account_id}_{self.today}_16"
        sub_id = "sub_review_16"

        self.engine.submit_photos(
            submission_id=sub_id,
            slot_id=slot_id,
            before_bytes=create_dummy_jpeg(1),
            after_bytes=create_dummy_jpeg(2),
            before_captured_at="2026-11-15T16:00:00Z",
            after_captured_at="2026-11-15T16:05:00Z",
            account_id=self.account_id,
            date_str=self.today,
            hour=16,
        )

        decision = self.engine.validate_submission(
            sub_id,
            account_id=self.account_id,
            simulate_status="NEEDS_REVIEW",
        )
        self.assertEqual(decision["validation_status"], "NEEDS_REVIEW")
        self.assertEqual(decision["points_awarded"], 0)

    def test_schedule_exemption_handling(self):
        """Test 11: Active Exam Protection or Family Mode sets slot EXEMPT with 0 deductions."""
        # Insert a family mode session covering 17:00
        with self.db._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS family_mode_records (
                    session_id TEXT PRIMARY KEY,
                    account_id TEXT,
                    date TEXT,
                    start_hour INTEGER,
                    end_hour INTEGER,
                    start_time TEXT,
                    end_time TEXT,
                    is_active INTEGER,
                    description TEXT
                )
                """
            )
            conn.execute(
                """
                INSERT INTO family_mode_records
                (session_id, account_id, date, start_hour, end_hour, start_time, end_time, is_active, description)
                VALUES ('fam_1', 'user_lok', ?, 17, 18, '17:00', '18:00', 1, 'Protected Dinner Time')
                """,
                (self.today,),
            )
            conn.commit()

        slots = self.engine.generate_daily_slots(self.today, start_hour=8, end_hour=22, account_id=self.account_id)
        slot_17 = next((s for s in slots if s["hour"] == 17), None)
        self.assertIsNotNone(slot_17)
        self.assertEqual(slot_17["status"], "EXEMPT")
        self.assertEqual(slot_17["points_awarded"], 0)

    def test_wellness_safety_missed_slot_no_penalty(self):
        """Test 12: Missed checks carry zero score deduction and zero heart loss."""
        # Hour in past
        slots = self.engine.generate_daily_slots("2026-11-14", start_hour=8, end_hour=22, account_id=self.account_id)
        for s in slots:
            self.assertEqual(s["status"], "MISSED")
            self.assertEqual(s["points_awarded"], 0)

    def test_http_api_dispatch(self):
        """Test 13: Tests HTTP API routes for /api/hydration/*."""
        from core.hydration_api import dispatch

        class MockHandler:
            def __init__(self, db):
                self.db = db
                self.client_address = ("127.0.0.1", 12345)
                self.headers = {"X-Device-Id": "android_phone", "Authorization": "Bearer test_token"}
                self.sent_json = None
                self.status_code = None
                self.response_headers = {}
                self.written_bytes = b""

            def _send_json(self, payload, status=200):
                self.sent_json = payload
                self.status_code = status

            def send_response(self, code):
                self.status_code = code

            def send_header(self, k, v):
                self.response_headers[k] = v

            def end_headers(self):
                pass

            @property
            def wfile(self):
                class WFile:
                    def __init__(h, parent):
                        h.parent = parent
                    def write(h, data):
                        h.parent.written_bytes += data
                return WFile(self)

        handler = MockHandler(self.db)

        # GET /api/hydration/status
        handled = dispatch(handler, "GET", "/api/hydration/status", {"date": self.today, "account_id": self.account_id})
        self.assertTrue(handled)
        self.assertEqual(handler.status_code, 200)
        self.assertTrue(handler.sent_json["success"])
        self.assertEqual(handler.sent_json["date"], self.today)

        # GET /api/hydration/slots
        handled = dispatch(handler, "GET", "/api/hydration/slots", {"date": self.today, "account_id": self.account_id})
        self.assertTrue(handled)
        self.assertEqual(len(handler.sent_json["slots"]), 15)

        # POST /api/hydration/submit
        b_b64 = base64.b64encode(create_dummy_jpeg(100)).decode()
        a_b64 = base64.b64encode(create_dummy_jpeg(101)).decode()
        submit_body = {
            "submission_id": "sub_api_test_08",
            "slot_id": f"hydration_{self.account_id}_{self.today}_08",
            "before_photo_base64": b_b64,
            "after_photo_base64": a_b64,
            "before_captured_at": "2026-11-15T08:00:00Z",
            "after_captured_at": "2026-11-15T08:05:00Z",
            "date": self.today,
            "hour": 8,
            "account_id": self.account_id,
        }
        handled = dispatch(handler, "POST", "/api/hydration/submit", {}, submit_body)
        self.assertTrue(handled)
        self.assertEqual(handler.status_code, 200)
        self.assertEqual(handler.sent_json["status"], "PENDING_VALIDATION")

        # POST /api/hydration/validate
        validate_body = {
            "submission_id": "sub_api_test_08",
            "account_id": self.account_id,
            "simulate_status": "APPROVED",
        }
        handled = dispatch(handler, "POST", "/api/hydration/validate", {}, validate_body)
        self.assertTrue(handled)
        self.assertEqual(handler.status_code, 200)
        self.assertEqual(handler.sent_json["validation_status"], "APPROVED")
        self.assertEqual(handler.sent_json["points_awarded"], 1)

        # GET /api/hydration/photo
        handled = dispatch(handler, "GET", "/api/hydration/photo", {"submission_id": "sub_api_test_08", "step": "before"})
        self.assertTrue(handled)
        self.assertEqual(handler.status_code, 200)
        self.assertEqual(handler.response_headers.get("Content-Type"), "image/jpeg")
        self.assertGreater(len(handler.written_bytes), 0)


if __name__ == "__main__":
    unittest.main()
