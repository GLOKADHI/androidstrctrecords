"""Comprehensive Test Suite for College / Exam Attendance, Retrospective Claims,
Hourly Slot Calculation, 6:00 PM Deadline Enforcement, and Gemma Validation.
"""
import base64
import hashlib
import json
import os
import shutil
import tempfile
import unittest
from datetime import datetime, time, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

from core.database import StrictRecordsDB
from core.models import ScoreEventType
from core.prebooking_documents import AttachmentImporter, GemmaDocumentExtractor
from core.prebooking_schedule import PrebookingSchedule
from core.college_attendance_engine import (
    CollegeAttendanceStore,
    GemmaCollegeValidator,
    calculate_hourly_attendance_slots,
    get_attendance_deadline,
    haversine_distance_meters,
    SATHYABAMA_LAT,
    SATHYABAMA_LNG,
    SATHYABAMA_RADIUS_METERS,
    TZ_KOLKATA
)


class TestCollegeAttendanceValidation(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.mkdtemp()
        self.db_path = os.path.join(self.tmpdir, "test_strictrecords.db")
        self.db = StrictRecordsDB(self.db_path)
        self.test_img = Path(r"C:\Users\lokad\.gemini\antigravity\brain\74513626-5251-439c-a049-0c8dbdca23ff\.user_uploaded\media_1794756036854_f7b90ed0.jpg")
        self.store = CollegeAttendanceStore(self.db, root_dir=Path(self.tmpdir) / "docs")

    def tearDown(self):
        shutil.rmtree(self.tmpdir, ignore_errors=True)

    def test_01_hourly_slots_calculation_7_and_8_slots(self):
        """Verify 7 slots = 56 points (9:00 AM - 3:15 PM) and 8 slots = 64 points (9:00 AM - 4:15 PM)."""
        # Scenario 1: 9:00 AM to 3:15 PM (7 slots: 9-10, 10-11, 11-12, 12-1, 1-2, 2-3, 3-4)
        start1 = datetime(2026, 11, 16, 9, 0, tzinfo=TZ_KOLKATA)
        end1 = datetime(2026, 11, 16, 15, 15, tzinfo=TZ_KOLKATA)
        res1 = calculate_hourly_attendance_slots(start1, end1)

        self.assertEqual(res1["slot_count"], 7, "9:00 to 15:15 must yield exactly 7 covered slots")
        self.assertEqual(res1["points"], 56, "7 slots must yield exactly 56 points (+8 pts/slot)")
        self.assertIn("09:00-10:00", res1["eligible_slots"])
        self.assertIn("15:00-16:00", res1["eligible_slots"])
        self.assertNotIn("16:00-17:00", res1["eligible_slots"])

        # Scenario 2: 9:00 AM to 4:15 PM (8 slots)
        start2 = datetime(2026, 11, 16, 9, 0, tzinfo=TZ_KOLKATA)
        end2 = datetime(2026, 11, 16, 16, 15, tzinfo=TZ_KOLKATA)
        res2 = calculate_hourly_attendance_slots(start2, end2)

        self.assertEqual(res2["slot_count"], 8, "9:00 to 16:15 must yield exactly 8 covered slots")
        self.assertEqual(res2["points"], 64, "8 slots must yield exactly 64 points (+8 pts/slot)")
        self.assertIn("16:00-17:00", res2["eligible_slots"])

        # Scenario 3: 9:00 AM to 5:00 PM (8 full slots)
        start3 = datetime(2026, 11, 16, 9, 0, tzinfo=TZ_KOLKATA)
        end3 = datetime(2026, 11, 16, 17, 0, tzinfo=TZ_KOLKATA)
        res3 = calculate_hourly_attendance_slots(start3, end3)
        self.assertEqual(res3["slot_count"], 8)
        self.assertEqual(res3["points"], 64)

    def test_02_strict_6pm_deadline_enforcement(self):
        """Verify deadline calculation and rejection if submitted at or after 6:00 PM."""
        # 5:30 PM: On-time
        now_ontime = datetime(2026, 11, 16, 17, 30, tzinfo=TZ_KOLKATA)
        d_ontime = get_attendance_deadline("2026-11-16", now_ontime)
        self.assertEqual(d_ontime["status"], "SUBMISSION_WINDOW_OPEN")
        self.assertFalse(d_ontime["is_expired"])
        self.assertEqual(d_ontime["seconds_remaining"], 1800)

        # 6:00:01 PM: Expired
        now_late = datetime(2026, 11, 16, 18, 0, 1, tzinfo=TZ_KOLKATA)
        d_late = get_attendance_deadline("2026-11-16", now_late)
        self.assertEqual(d_late["status"], "DEADLINE_EXPIRED")
        self.assertTrue(d_late["is_expired"])
        self.assertEqual(d_late["seconds_remaining"], 0)

        # 6:15 PM submission via store -> marked DEADLINE_EXPIRED
        p1 = b"photo_dummy_1_bytes"
        p2 = b"photo_dummy_2_bytes"
        ann = b"announcement_bytes Sathyabama 16.11.2026"
        res = self.store.create_claim(
            account_id="user_lok",
            attendance_date="2026-11-16",
            attendance_mode="EXAM",
            claimed_start="2026-11-16T09:00:00+05:30",
            claimed_end="2026-11-16T15:15:00+05:30",
            photo_1_raw=p1,
            photo_1_meta={"filename": "p1.jpg", "capture_timestamp": "2026-11-16T09:05:00+05:30", "gps": {"latitude": 12.8718, "longitude": 80.2209}},
            photo_2_raw=p2,
            photo_2_meta={"filename": "p2.jpg", "capture_timestamp": "2026-11-16T15:10:00+05:30", "gps": {"latitude": 12.8720, "longitude": 80.2212}},
            announcement_raw=ann,
            submission_dt=now_late
        )
        self.assertEqual(res["deadline_status"], "DEADLINE_EXPIRED")
        self.assertEqual(res["gemma_decision"], "DEADLINE_EXPIRED")
        self.assertEqual(res["points_awarded"], 0, "No automatic points when deadline expired")

    def test_03_prebook_extract_and_manual_end_exam_attendance(self):
        """Scenario 1-5: Prebook exam, extract via Gemma, unknown end time, manual end."""
        self.assertTrue(self.test_img.exists())
        raw = self.test_img.read_bytes()

        prebook_store = PrebookingSchedule(
            self.db,
            root=Path(self.tmpdir) / "prebooking_docs",
            now=lambda: datetime(2026, 11, 15, 12, 0, tzinfo=TZ_KOLKATA)
        )
        report = prebook_store.import_files("user_lok", "COLLEGE_ATTENDANCE", [(self.test_img.name, raw)])
        self.assertTrue(report.get("success"))
        candidate = report["records"][0]
        self.assertIn("Infocepts", candidate["fields"]["organization"]["normalized"])
        self.assertIn("Sathyabama", candidate["fields"]["institution"]["normalized"])
        self.assertEqual(candidate["fields"]["start"]["normalized"], "2026-11-16T09:00:00+05:30")
        self.assertTrue(candidate["fields"]["is_manual_end"]["value"])

        # Confirm prebooking with manual end
        confirm_res = prebook_store.confirm(
            account="user_lok",
            import_id=report["import_id"],
            selections=[{"candidate_id": candidate["candidate_id"], "is_manual_end": True}],
            request_id="req_college_001",
            opted_in=True
        )
        booking = confirm_res["records"][0]
        self.assertEqual(booking["kind"], "COLLEGE_ATTENDANCE")
        self.assertTrue(booking["is_manual_end"])
        self.assertEqual(booking["end"], "UNKNOWN — MANUAL END")

        # Manually end exam attendance at 15:15
        end_res = prebook_store.end_exam("user_lok", booking["booking_id"], actual_end_time="2026-11-16T15:15:00+05:30")
        self.assertTrue(end_res["success"])
        self.assertEqual(end_res["record"]["status"], "MANUALLY_COMPLETED")
        self.assertEqual(end_res["record"]["end"], "2026-11-16T15:15:00+05:30")

    def test_04_exam_attendance_claim_validation_and_56_points(self):
        """Scenario 6-9: Upload announcement + 2 location photos, validate, award 56 pts."""
        submission_time = datetime(2026, 11, 16, 16, 0, tzinfo=TZ_KOLKATA)  # 4:00 PM (before 6:00 PM)

        p1_bytes = b"location_photo_1_sathyabama_campus"
        p2_bytes = b"location_photo_2_sathyabama_gate"
        ann_bytes = b"Sathyabama Institute Campus Recruitment on 16.11.2026 at 9:00 AM"

        claim_res = self.store.create_claim(
            account_id="user_lok",
            attendance_date="2026-11-16",
            attendance_mode="EXAM",
            claimed_start="2026-11-16T09:00:00+05:30",
            claimed_end="2026-11-16T15:15:00+05:30",
            photo_1_raw=p1_bytes,
            photo_1_meta={
                "filename": "campus_p1.jpg",
                "capture_timestamp": "2026-11-16T09:10:00+05:30",
                "gps": {"latitude": 12.8718, "longitude": 80.2209, "accuracy": 10.0}
            },
            photo_2_raw=p2_bytes,
            photo_2_meta={
                "filename": "campus_p2.jpg",
                "capture_timestamp": "2026-11-16T15:05:00+05:30",
                "gps": {"latitude": 12.8722, "longitude": 80.2215, "accuracy": 12.0}
            },
            announcement_raw=ann_bytes,
            announcement_meta={"filename": "infocepts_email.png", "text": "Sathyabama Institute Infocepts Recruitment 16.11.2026"},
            submission_dt=submission_time
        )

        self.assertEqual(claim_res["deadline_status"], "ON_TIME")
        self.assertEqual(claim_res["gemma_decision"], "APPROVED")
        self.assertEqual(claim_res["points_awarded"], 56)
        self.assertEqual(claim_res["slots_calculation"]["slot_count"], 7)
        self.assertIsNotNone(claim_res["ledger_tx_id"])

        # Verify authoritative ledger entry in score_events and daily_records
        with self.db._connect() as c:
            se = c.execute("SELECT points, description FROM score_events WHERE event_id=?", (claim_res["ledger_tx_id"],)).fetchone()
            self.assertIsNotNone(se)
            self.assertEqual(se[0], 56)
            self.assertIn("College Attendance Verified", se[1])

            dr = c.execute("SELECT positive_points, final_score FROM daily_records WHERE date='2026-11-16'").fetchone()
            self.assertIsNotNone(dr)
            self.assertGreaterEqual(dr[0], 56)

    def test_05_normal_college_attendance_mode_and_64_points(self):
        """Scenario 10-11: Normal college attendance (no announcement email, 2 photos, 8 slots = 64 pts)."""
        submission_time = datetime(2026, 11, 16, 17, 0, tzinfo=TZ_KOLKATA)

        p1_bytes = b"normal_academic_lab_photo_1"
        p2_bytes = b"normal_academic_library_photo_2"

        # 9:00 AM to 4:30 PM (8 slots)
        claim_res = self.store.create_claim(
            account_id="user_lok",
            attendance_date="2026-11-16",
            attendance_mode="NORMAL",
            claimed_start="2026-11-16T09:00:00+05:30",
            claimed_end="2026-11-16T16:30:00+05:30",
            photo_1_raw=p1_bytes,
            photo_1_meta={
                "filename": "lab.jpg",
                "capture_timestamp": "2026-11-16T09:20:00+05:30",
                "gps": {"latitude": 12.8719, "longitude": 80.2208, "accuracy": 8.0}
            },
            photo_2_raw=p2_bytes,
            photo_2_meta={
                "filename": "library.jpg",
                "capture_timestamp": "2026-11-16T16:15:00+05:30",
                "gps": {"latitude": 12.8725, "longitude": 80.2210, "accuracy": 10.0}
            },
            announcement_raw=None,  # No announcement required for Normal mode
            submission_dt=submission_time
        )

        self.assertEqual(claim_res["attendance_mode"], "NORMAL")
        self.assertEqual(claim_res["gemma_decision"], "APPROVED")
        self.assertEqual(claim_res["slots_calculation"]["slot_count"], 8)
        self.assertEqual(claim_res["points_awarded"], 64)

    def test_06_retrospective_attendance_claim(self):
        """Scenario 12: Retrospective claim without prior booking."""
        submission_time = datetime(2026, 11, 15, 17, 15, tzinfo=TZ_KOLKATA)

        p1_bytes = b"retro_photo_1_bytes"
        p2_bytes = b"retro_photo_2_bytes"

        claim_res = self.store.create_claim(
            account_id="user_lok",
            attendance_date="2026-11-15",
            attendance_mode="NORMAL",
            claimed_start="2026-11-15T09:00:00+05:30",
            claimed_end="2026-11-15T15:15:00+05:30",
            photo_1_raw=p1_bytes,
            photo_1_meta={
                "filename": "retro_p1.jpg",
                "capture_timestamp": "2026-11-15T09:15:00+05:30",
                "gps": {"latitude": 12.8718, "longitude": 80.2209, "accuracy": 15.0}
            },
            photo_2_raw=p2_bytes,
            photo_2_meta={
                "filename": "retro_p2.jpg",
                "capture_timestamp": "2026-11-15T15:00:00+05:30",
                "gps": {"latitude": 12.8717, "longitude": 80.2210, "accuracy": 12.0}
            },
            is_retrospective=True,
            retrospective_reason="Forgot to prebook before morning transit to campus",
            submission_dt=submission_time
        )

        self.assertTrue(claim_res["is_retrospective"])
        self.assertEqual(claim_res["gemma_decision"], "APPROVED")
        self.assertEqual(claim_res["points_awarded"], 56)

    def test_07_fraud_prevention_identical_duplicate_photos(self):
        """Scenario 15: Uploading identical duplicate photos is rejected."""
        same_bytes = b"exact_same_image_bytes"

        with self.assertRaises(ValueError) as ctx:
            self.store.create_claim(
                account_id="user_lok",
                attendance_date="2026-11-16",
                attendance_mode="NORMAL",
                claimed_start="2026-11-16T09:00:00+05:30",
                claimed_end="2026-11-16T15:15:00+05:30",
                photo_1_raw=same_bytes,
                photo_1_meta={"filename": "p1.jpg"},
                photo_2_raw=same_bytes,
                photo_2_meta={"filename": "p2.jpg"}
            )
        self.assertIn("distinct photographs", str(ctx.exception))

    def test_08_location_mismatch_rejection(self):
        """Scenario 14: Photos captured far outside Sathyabama campus are rejected."""
        p1_bytes = b"remote_photo_1"
        p2_bytes = b"remote_photo_2"

        # Bangalore coordinates (approx 12.9716, 77.5946) -> ~300 km from Sathyabama!
        claim_res = self.store.create_claim(
            account_id="user_lok",
            attendance_date="2026-11-16",
            attendance_mode="NORMAL",
            claimed_start="2026-11-16T09:00:00+05:30",
            claimed_end="2026-11-16T15:15:00+05:30",
            photo_1_raw=p1_bytes,
            photo_1_meta={
                "filename": "p1.jpg",
                "capture_timestamp": "2026-11-16T09:15:00+05:30",
                "gps": {"latitude": 12.9716, "longitude": 77.5946, "accuracy": 10.0}
            },
            photo_2_raw=p2_bytes,
            photo_2_meta={
                "filename": "p2.jpg",
                "capture_timestamp": "2026-11-16T15:00:00+05:30",
                "gps": {"latitude": 12.9717, "longitude": 77.5948, "accuracy": 10.0}
            },
            submission_dt=datetime(2026, 11, 16, 16, 0, tzinfo=TZ_KOLKATA)
        )

        self.assertEqual(claim_res["gemma_decision"], "REJECTED")
        self.assertFalse(claim_res["validation_details"]["location_consistency"])
        self.assertEqual(claim_res["points_awarded"], 0)


if __name__ == "__main__":
    unittest.main()
