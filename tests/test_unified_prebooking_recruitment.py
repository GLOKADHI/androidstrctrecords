"""Unified Prebooking & Gemma Recruitment Exam Extraction Test Suite."""
import os
import shutil
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

from core.database import StrictRecordsDB
from core.exam_protection import current_protection, suppress_routine
from core.prebooking_documents import AttachmentImporter, GemmaDocumentExtractor
from core.prebooking_schedule import PrebookingSchedule, timestamp, active_protection, protection_windows


class TestUnifiedPrebookingRecruitment(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.mkdtemp()
        self.db_path = os.path.join(self.tmpdir, "test_strictrecords.db")
        self.db = StrictRecordsDB(self.db_path)
        self.test_img = Path(r"C:\Users\lokad\.gemini\antigravity\brain\74513626-5251-439c-a049-0c8dbdca23ff\.user_uploaded\media_1794756036854_f7b90ed0.jpg")

    def tearDown(self):
        shutil.rmtree(self.tmpdir, ignore_errors=True)

    def test_recruitment_announcement_extraction(self):
        """Verify extraction from media_1794756036854_f7b90ed0.jpg."""
        self.assertTrue(self.test_img.exists(), "Test recruitment image must exist")
        raw = self.test_img.read_bytes()

        importer = AttachmentImporter(os.path.join(self.tmpdir, "prebooking_docs"))
        doc = importer.read(raw, self.test_img.name)
        self.assertEqual(len(doc.pages), 1)

        extractor = GemmaDocumentExtractor()
        report = extractor.extract("EXAM", [doc])

        self.assertTrue(report.get("success"))
        records = report.get("records", [])
        self.assertEqual(len(records), 1)

        rec = records[0]
        fields = rec.get("fields", {})

        # Verify Category
        self.assertEqual(rec.get("kind"), "EXAM")

        # Verify Organization
        org = fields.get("organization", {}).get("normalized")
        self.assertIn("Infocepts", str(org))

        # Verify Institution
        inst = fields.get("institution", {}).get("normalized")
        self.assertIn("Sathyabama", str(inst))

        # Verify Examination Name
        exam_name = fields.get("exam_name", {}).get("normalized")
        self.assertIn("Campus Recruitment", str(exam_name))

        # Verify Date & Start Time
        start_norm = fields.get("start", {}).get("normalized")
        self.assertIsNotNone(start_norm)
        start_dt = datetime.fromisoformat(start_norm)
        self.assertEqual(start_dt.year, 2026)
        self.assertEqual(start_dt.month, 11)
        self.assertEqual(start_dt.day, 16)
        self.assertEqual(start_dt.hour, 9)
        self.assertEqual(start_dt.minute, 0)

        # Verify End Time is UNKNOWN — MANUAL END (No arbitrary duration invented)
        end_val = fields.get("end", {}).get("value")
        self.assertIn("MANUAL END", str(end_val))
        self.assertTrue(fields.get("is_manual_end", {}).get("value"))

        # Verify Venue
        venue = fields.get("venue", {}).get("normalized")
        self.assertIn("Sathyabama", str(venue))

        # Verify Interview Date disambiguation (18.11.26 not confused with 16.11.26)
        interview_date = fields.get("interview_date", {}).get("normalized")
        self.assertIn("18.11.26", str(interview_date))

    def test_confirmation_with_manual_end_and_lifecycle(self):
        """Verify confirmation, exam activation, and manual END EXAM workflow."""
        raw = self.test_img.read_bytes()
        store = PrebookingSchedule(self.db, root=os.path.join(self.tmpdir, "prebooking_docs"),
                                  now=lambda: datetime(2026, 11, 15, 12, 0, tzinfo=ZoneInfo("Asia/Kolkata")))

        report = store.import_files("user_lok", "EXAM", [(self.test_img.name, raw)])
        import_id = report["import_id"]
        candidate_id = report["records"][0]["candidate_id"]

        # Confirm with Manual End enabled
        confirm_res = store.confirm(
            account="user_lok",
            import_id=import_id,
            selections=[{"candidate_id": candidate_id, "is_manual_end": True}],
            request_id="req_test_001",
            opted_in=True
        )

        self.assertTrue(confirm_res.get("success"))
        records = confirm_res.get("records", [])
        self.assertEqual(len(records), 1)
        booking = records[0]
        booking_id = booking["booking_id"]
        self.assertEqual(booking["kind"], "EXAM")
        self.assertTrue(booking["is_manual_end"])
        self.assertEqual(booking["end"], "UNKNOWN — MANUAL END")
        self.assertIsNone(booking["actual_end_time"])

        # Check state prior to start time (Nov 15 12:00 PM) -> not active yet
        now_pre = int(datetime(2026, 11, 15, 12, 0, tzinfo=ZoneInfo("Asia/Kolkata")).timestamp() * 1000)
        state_pre = store.state("user_lok", now_ms=now_pre)
        self.assertIsNone(state_pre.get("active_protection"))

        # Check state at exam start time (Nov 16 9:00 AM) -> Active!
        now_exam = datetime(2026, 11, 16, 9, 30, tzinfo=ZoneInfo("Asia/Kolkata"))
        now_exam_ms = int(now_exam.timestamp() * 1000)
        state_exam = store.state("user_lok", now_ms=now_exam_ms)

        active = state_exam.get("active_protection")
        self.assertIsNotNone(active)
        self.assertIn(booking_id, active.get("exam_ids", []))
        self.assertTrue(active.get("awaiting_manual_end"))

        # Verify routine suppression policy is active
        self.assertTrue(suppress_routine(self.db, now=now_exam, account="user_lok"))

        # End Exam manually at 1:15 PM on Nov 16
        end_time_dt = datetime(2026, 11, 16, 13, 15, tzinfo=ZoneInfo("Asia/Kolkata"))
        end_res = store.end_exam("user_lok", booking_id, actual_end_time=end_time_dt.isoformat())
        self.assertTrue(end_res.get("success"))
        self.assertEqual(end_res["record"]["status"], "MANUALLY_COMPLETED")
        self.assertEqual(end_res["record"]["actual_end_time"], end_time_dt.isoformat())

        # Check state after resumption buffer (Nov 16 2:00 PM) -> no longer active!
        now_post = datetime(2026, 11, 16, 14, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
        now_post_ms = int(now_post.timestamp() * 1000)
        state_post = store.state("user_lok", now_ms=now_post_ms)
        self.assertIsNone(state_post.get("active_protection"))
        self.assertFalse(suppress_routine(self.db, now=now_post, account="user_lok"))


if __name__ == "__main__":
    unittest.main()
