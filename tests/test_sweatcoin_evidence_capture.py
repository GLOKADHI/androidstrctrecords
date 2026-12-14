import base64
import json
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from core.database import StrictRecordsDB
from core.health_maintenance_engine import HealthMaintenanceEngine


import shutil


class TestSweatcoinEvidenceCapture(unittest.TestCase):

    def setUp(self):
        self.temp_dir = TemporaryDirectory()
        self.db_path = Path(self.temp_dir.name) / "test_health.db"
        self.db = StrictRecordsDB(self.db_path)
        self.engine = HealthMaintenanceEngine(self.db)
        self.account_id = "test_user_sweat"
        self.date_str = "2026-11-14"

    def tearDown(self):
        try:
            shutil.rmtree(self.temp_dir.name, ignore_errors=True)
        except Exception:
            pass

    def test_sweatcoin_report_initialization(self):
        report = self.engine.get_sweatcoin_daily_report(self.date_str, self.account_id)
        self.assertTrue(report["success"])
        self.assertEqual(report["account_id"], self.account_id)
        self.assertEqual(report["date"], self.date_str)
        self.assertEqual(report["status"], "IN_PROGRESS")
        self.assertEqual(report["required_count"], 4)
        self.assertEqual(report["captured_count"], 0)
        self.assertFalse(report["is_complete"])

        categories = [item["category"] for item in report["checklist"]]
        self.assertIn("DAILY_OVERVIEW", categories)
        self.assertIn("VERIFIED_STEPS", categories)
        self.assertIn("DAILY_EARNINGS", categories)
        self.assertIn("ACTIVITY_HISTORY", categories)

    def test_save_sweatcoin_screenshot(self):
        fake_png = b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x06\x00\x00\x00\x1f\x15c4"
        res = self.engine.save_sweatcoin_screenshot(
            report_id="",
            screen_category="DAILY_OVERVIEW",
            image_bytes=fake_png,
            account_id=self.account_id,
            date_str=self.date_str,
            source_package="in.sweatco.app",
        )
        self.assertTrue(res["success"])
        self.assertEqual(res["category"], "DAILY_OVERVIEW")
        self.assertTrue(len(res["sha256"]) == 64)

        report = self.engine.get_sweatcoin_daily_report(self.date_str, self.account_id)
        self.assertEqual(report["captured_count"], 1)
        overview_item = next(c for c in report["checklist"] if c["category"] == "DAILY_OVERVIEW")
        self.assertEqual(overview_item["status"], "CAPTURED")

    def test_mark_sweatcoin_screen_unavailable(self):
        res = self.engine.mark_sweatcoin_screen_unavailable(
            report_id="",
            screen_category="VERIFIED_STEPS",
            reason="App does not display verified step distinction on this version",
            account_id=self.account_id,
            date_str=self.date_str,
        )
        self.assertTrue(res["success"])

        report = self.engine.get_sweatcoin_daily_report(self.date_str, self.account_id)
        steps_item = next(c for c in report["checklist"] if c["category"] == "VERIFIED_STEPS")
        self.assertEqual(steps_item["status"], "UNAVAILABLE")
        self.assertIn("does not display", steps_item["reason"])

    def test_full_sweatcoin_completion_and_submission(self):
        fake_png = b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x06\x00\x00\x00\x1f\x15c4"
        for cat in ["DAILY_OVERVIEW", "VERIFIED_STEPS", "DAILY_EARNINGS", "ACTIVITY_HISTORY"]:
            self.engine.save_sweatcoin_screenshot(
                report_id="",
                screen_category=cat,
                image_bytes=fake_png,
                account_id=self.account_id,
                date_str=self.date_str,
            )

        report = self.engine.get_sweatcoin_daily_report(self.date_str, self.account_id)
        self.assertTrue(report["is_complete"])
        self.assertEqual(report["captured_count"], 4)

        sub_res = self.engine.submit_sweatcoin_daily_report(
            report_id=report["report_id"],
            account_id=self.account_id,
            date_str=self.date_str,
        )
        self.assertTrue(sub_res["success"])
        self.assertEqual(sub_res["status"], "SUBMITTED")


if __name__ == "__main__":
    unittest.main()
