import io
import json
import os
import tempfile
import unittest
from datetime import datetime
from PIL import Image

from core.daily_college_decision import DailyCollegeDecision
from core.daily_routine_gate import DailyRoutineGate
from core.database import StrictRecordsDB
from core.scoring_engine import ScoringEngine
from core.time_window_engine import IST, TimeWindowEngine
from core.wakeup_attempt_validation import android_attempt_error
from core.wakeup_state_machine import WakeUpStateMachine
from core.window_state import resolve_wakeup_window_end


class WakeUpCollegeHolidayWindowTests(unittest.TestCase):
    date = "2026-12-09"
    account_id = "user_lok"

    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.db = StrictRecordsDB(os.path.join(self.folder.name, "wakeup_window.db"))
        self.scoring = ScoringEngine(self.db, storage_root=os.path.join(self.folder.name, "proofs"))
        self.tw = TimeWindowEngine(self.db)
        self.gate = DailyRoutineGate(self.db)
        self.db.ensure_daily_record(self.date)
        buf = io.BytesIO()
        Image.new("RGB", (120, 120), (140, 160, 180)).save(buf, format="JPEG")
        self.photo = buf.getvalue()

    def tearDown(self):
        self.folder.cleanup()

    def _set_college(self, attends: bool, rev: int = 0, ref: datetime = None):
        return DailyCollegeDecision(self.db).save(
            account=self.account_id,
            date=self.date,
            attends=attends,
            expected_revision=rev,
            request_id=f"req-college-{attends}-{rev}",
            actor=self.account_id,
            device_id="test_device",
            current=ref or datetime(2026, 12, 9, 8, 30, tzinfo=IST),
        )

    def test_holiday_cutoff_is_0900(self):
        self._set_college(False, rev=0)
        self.assertEqual(resolve_wakeup_window_end(self.db, self.date, self.account_id), "09:00")

        ok_0859, _ = WakeUpStateMachine.is_within_wakeup_window(
            datetime(2026, 12, 9, 8, 59, tzinfo=IST), db=self.db, date_str=self.date, account_id=self.account_id
        )
        ok_0900, msg_0900 = WakeUpStateMachine.is_within_wakeup_window(
            datetime(2026, 12, 9, 9, 0, tzinfo=IST), db=self.db, date_str=self.date, account_id=self.account_id
        )
        self.assertTrue(ok_0859)
        self.assertFalse(ok_0900)
        self.assertIn("09:00 AM", msg_0900)

        acts = self.tw.ensure_activities_in_db(self.date, reference_now=datetime(2026, 12, 9, 8, 0, tzinfo=IST))
        wake = next(a for a in acts if a["type"] == "WAKE_UP")
        self.assertEqual(wake["window_end"], f"{self.date}T09:00:00+05:30")

        res_late = self.scoring.verify_wakeup_step1_camera(
            self.date,
            image_bytes=self.photo,
            timestamp=f"{self.date} 09:05:00",
            lighting_score=90.0,
            face_detected=True,
            eyes_detected=True,
            liveness_duration_sec=20.2,
            valid_observation_ratio=1.0,
            liveness_status="PASSED",
        )
        self.assertEqual(res_late["code"], "WAKEUP_WINDOW_CLOSED")
        self.assertIn("09:00 AM", res_late["message"])

    def test_college_day_cutoff_is_1100(self):
        self._set_college(True, rev=0)
        self.assertEqual(resolve_wakeup_window_end(self.db, self.date, self.account_id), "11:00")

        ok_1059, _ = WakeUpStateMachine.is_within_wakeup_window(
            datetime(2026, 12, 9, 10, 59, tzinfo=IST), db=self.db, date_str=self.date, account_id=self.account_id
        )
        ok_1100, msg_1100 = WakeUpStateMachine.is_within_wakeup_window(
            datetime(2026, 12, 9, 11, 0, tzinfo=IST), db=self.db, date_str=self.date, account_id=self.account_id
        )
        self.assertTrue(ok_1059)
        self.assertFalse(ok_1100)
        self.assertIn("11:00 AM", msg_1100)

        acts = self.tw.ensure_activities_in_db(self.date, reference_now=datetime(2026, 12, 9, 10, 30, tzinfo=IST))
        wake = next(a for a in acts if a["type"] == "WAKE_UP")
        self.assertEqual(wake["window_end"], f"{self.date}T11:00:00+05:30")
        self.assertEqual(wake["status"], "OPEN")

        res_ok = self.scoring.verify_wakeup_step1_camera(
            self.date,
            image_bytes=self.photo,
            timestamp=f"{self.date} 10:45:00",
            lighting_score=90.0,
            face_detected=True,
            eyes_detected=True,
            liveness_duration_sec=20.2,
            valid_observation_ratio=1.0,
            liveness_status="PASSED",
        )
        self.assertTrue(res_ok["camera_verified"])

        res_late = self.scoring.verify_wakeup_step1_camera(
            self.date,
            image_bytes=self.photo,
            timestamp=f"{self.date} 11:00:00",
            lighting_score=90.0,
            face_detected=True,
            eyes_detected=True,
            liveness_duration_sec=20.2,
            valid_observation_ratio=1.0,
            liveness_status="PASSED",
        )
        self.assertEqual(res_late["code"], "WAKEUP_WINDOW_CLOSED")
        self.assertIn("11:00 AM", res_late["message"])

    def test_switching_missed_holiday_to_college_before_1100_reopens_wakeup_window(self):
        self._set_college(False, rev=0, ref=datetime(2026, 12, 9, 8, 0, tzinfo=IST))
        acts_missed = self.tw.ensure_activities_in_db(self.date, reference_now=datetime(2026, 12, 9, 9, 15, tzinfo=IST))
        wake_missed = next(a for a in acts_missed if a["type"] == "WAKE_UP")
        self.assertEqual(wake_missed["status"], "MISSED")

        self._set_college(True, rev=1, ref=datetime(2026, 12, 9, 9, 20, tzinfo=IST))
        acts_reopened = self.tw.get_activities_for_date(self.date, self.account_id, reference_now=datetime(2026, 12, 9, 9, 25, tzinfo=IST))
        wake_reopened = next(a for a in acts_reopened if a["type"] == "WAKE_UP")
        self.assertEqual(wake_reopened["window_end"], f"{self.date}T11:00:00+05:30")
        self.assertEqual(wake_reopened["status"], "OPEN")


if __name__ == "__main__":
    unittest.main()
