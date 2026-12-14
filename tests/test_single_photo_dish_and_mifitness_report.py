"""
Unit tests for the new Single Photo Per Dish rule and Daily Mi Fitness Report system.
Verifies Phase 2 (Diet & Health single photo) and Phase 3 (Mi Fitness report & Gemma analysis).
"""
import io
import json
import os
import random
import shutil
import tempfile
import unittest
from pathlib import Path
from PIL import Image, ImageDraw

from core.database import StrictRecordsDB
from core.health_maintenance_engine import HealthMaintenanceEngine


def make_test_image(seed: int = 1, size=(400, 300), label: str = "") -> bytes:
    rnd = random.Random(seed)
    img = Image.new("RGB", size, (240, 240, 240))
    d = ImageDraw.Draw(img)
    for _ in range(25):
        x, y = rnd.randint(0, size[0]), rnd.randint(0, size[1])
        r = rnd.randint(10, 60)
        c = (rnd.randint(40, 240), rnd.randint(40, 240), rnd.randint(40, 240))
        d.ellipse((x - r, y - r, x + r, y + r), fill=c)
    if label:
        d.rectangle((20, 20, size[0] - 20, size[1] - 20), fill=(255, 255, 255), outline=(20, 20, 20))
        try:
            from PIL import ImageFont
            font = ImageFont.load_default(size=24)
        except Exception:
            font = None
        d.multiline_text((36, 48), label, fill=(10, 10, 10), font=font, spacing=10)
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


class SinglePhotoAndMiFitnessTests(unittest.TestCase):
    def setUp(self):
        self.tmp_dir = tempfile.mkdtemp(prefix="sr_single_photo_test_")
        self._old_env = os.environ.get("LOCALAPPDATA")
        os.environ["LOCALAPPDATA"] = self.tmp_dir
        self.db = StrictRecordsDB(os.path.join(self.tmp_dir, "t.db"))
        self.eng = HealthMaintenanceEngine(self.db)
        # Default is require_three_angles = False (single photo rule)
        self.assertFalse(self.eng.require_three_angles)
        self.seed = 2000

    def tearDown(self):
        if self._old_env is None:
            os.environ.pop("LOCALAPPDATA", None)
        else:
            os.environ["LOCALAPPDATA"] = self._old_env
        shutil.rmtree(self.tmp_dir, ignore_errors=True)

    def test_01_breakfast_one_dish_one_photo(self):
        """Breakfast with 1 dish requires exactly 1 photo."""
        r = self.eng.create_dish("BREAKFAST", "Oatmeal with Almonds")
        self.assertTrue(r["success"])
        did = r["dish"]["dish_id"]

        dish = self.eng.get_dish(did)
        self.assertEqual(dish["required_views_count"], 1)
        self.assertEqual(dish["status"], "CAPTURING")

        # Capture single photo
        cap = self.eng.capture_dish_photo(did, "PRIMARY_PHOTO", make_test_image(self.seed))
        self.assertTrue(cap["success"])
        self.assertTrue(cap["ready_to_submit"])

        dish_after = self.eng.get_dish(did)
        self.assertEqual(dish_after["status"], "READY_TO_SUBMIT")
        self.assertEqual(dish_after["captured_views_count"], 1)

        # Submit for analysis
        sub = self.eng.submit_dish_for_analysis(did)
        self.assertTrue(sub["success"])
        self.assertIn(sub["status"], ("ANALYZED", "NEEDS_USER_CONFIRMATION"))

    def test_02_lunch_two_dishes_two_photos(self):
        """Lunch with 2 dishes requires exactly 2 photos (1 per dish)."""
        r1 = self.eng.create_dish("LUNCH", "Steamed Brown Rice")
        r2 = self.eng.create_dish("LUNCH", "Yellow Lentil Dal")
        did1 = r1["dish"]["dish_id"]
        did2 = r2["dish"]["dish_id"]

        self.eng.capture_dish_photo(did1, "PRIMARY_PHOTO", make_test_image(self.seed + 1))
        self.eng.capture_dish_photo(did2, "PRIMARY_PHOTO", make_test_image(self.seed + 2))

        m = self.eng.get_meal_slot("LUNCH")
        self.assertEqual(m["dishes_count"], 2)
        self.assertEqual(m["required_photos_count"], 2)
        self.assertEqual(m["submitted_photos_count"], 2)

    def test_03_dinner_three_dishes_three_photos(self):
        """Dinner with 3 dishes requires exactly 3 photos (1 per dish)."""
        r1 = self.eng.create_dish("DINNER", "Chicken Rice")
        r2 = self.eng.create_dish("DINNER", "Fish 65")
        r3 = self.eng.create_dish("DINNER", "Chicken Lollipop")
        dids = [r1["dish"]["dish_id"], r2["dish"]["dish_id"], r3["dish"]["dish_id"]]

        for idx, did in enumerate(dids):
            cap = self.eng.capture_dish_photo(did, "PRIMARY_PHOTO", make_test_image(self.seed + 10 + idx))
            self.assertTrue(cap["success"])
            sub = self.eng.submit_dish_for_analysis(did)
            self.assertTrue(sub["success"])

        m = self.eng.get_meal_slot("DINNER")
        self.assertEqual(m["dishes_count"], 3)
        self.assertEqual(m["required_photos_count"], 3)
        self.assertEqual(m["submitted_photos_count"], 3)

    def test_04_mifitness_report_checklist_and_capture(self):
        """Tests Mi Fitness daily report checklist and screenshot storage."""
        rep = self.eng.get_mifitness_daily_report()
        self.assertTrue(rep["success"])
        self.assertEqual(rep["required_count"], 8)
        self.assertEqual(rep["captured_count"], 0)
        self.assertEqual(rep["missing_count"], 8)
        self.assertEqual(len(rep["checklist"]), 8)

        # Capture Daily Overview
        img1 = make_test_image(self.seed + 50)
        c1 = self.eng.save_mifitness_screenshot(rep["report_id"], "DAILY_OVERVIEW", img1)
        self.assertTrue(c1["success"])
        self.assertEqual(c1["category"], "DAILY_OVERVIEW")

        # Capture Sleep Summary
        img2 = make_test_image(self.seed + 51)
        c2 = self.eng.save_mifitness_screenshot(rep["report_id"], "SLEEP_SUMMARY", img2)
        self.assertTrue(c2["success"])

        # Capture Steps
        img3 = make_test_image(self.seed + 52)
        c3 = self.eng.save_mifitness_screenshot(rep["report_id"], "STEPS", img3)
        self.assertTrue(c3["success"])

        # Capture Active Calories
        img4 = make_test_image(self.seed + 53)
        c4 = self.eng.save_mifitness_screenshot(rep["report_id"], "ACTIVE_CALORIES", img4)
        self.assertTrue(c4["success"])

        rep_after = self.eng.get_mifitness_daily_report()
        self.assertEqual(rep_after["captured_count"], 4)
        self.assertEqual(rep_after["missing_count"], 4)

    def test_05_mifitness_mark_unavailable(self):
        """Allows marking an unsupported/unavailable screen category with a recorded reason."""
        rep = self.eng.get_mifitness_daily_report()
        u = self.eng.mark_mifitness_screen_unavailable(
            rep["report_id"], "RESTING_HEART_RATE", "Connected band does not support resting HR tracking"
        )
        self.assertTrue(u["success"])

        rep_after = self.eng.get_mifitness_daily_report()
        unavail_item = next(c for c in rep_after["checklist"] if c["category"] == "RESTING_HEART_RATE")
        self.assertEqual(unavail_item["status"], "UNAVAILABLE")
        self.assertIn("does not support", unavail_item["reason"])

    def test_06_mifitness_submit_and_gemma_analysis(self):
        """Submitting Mi Fitness screenshots triggers Gemma correlation and metric extraction."""
        rep = self.eng.get_mifitness_daily_report()
        # Add 4 screenshots and mark remaining as unavailable
        from datetime import datetime
        today_str = datetime.now().strftime("%Y-%m-%d")
        labels = {
            "DAILY_OVERVIEW": f"Mi Fitness\nDate: {today_str}\nDaily Overview\nSteps: 7420\nActive calories: 315 kcal",
            "SLEEP_SUMMARY": f"Mi Fitness\nDate: {today_str}\nSleep summary\nSleep: 420 minutes (7h 00m)",
            "STEPS": f"Mi Fitness\nDate: {today_str}\nSteps: 7420 steps",
            "ACTIVE_CALORIES": f"Mi Fitness\nDate: {today_str}\nActive calories: 315 kcal",
        }
        for idx, cat in enumerate(("DAILY_OVERVIEW", "SLEEP_SUMMARY", "STEPS", "ACTIVE_CALORIES"), start=1):
            self.eng.save_mifitness_screenshot(
                rep["report_id"], cat, make_test_image(self.seed + 100 + idx, size=(600, 400), label=labels[cat])
            )
        for cat in ("TOTAL_CALORIES", "HEART_RATE", "RESTING_HEART_RATE", "EXERCISE_HISTORY"):
            self.eng.mark_mifitness_screen_unavailable(rep["report_id"], cat, "Not supported on current band")

        sub = self.eng.submit_mifitness_daily_report(rep["report_id"])
        self.assertTrue(sub["success"])
        self.assertEqual(sub["status"], "SUBMITTED")
        self.assertEqual(sub["gemma_status"], "COMPLETED")
        self.assertIn("analysis", sub)
        analysis = sub["analysis"]
        self.assertEqual(analysis["report_id"], rep["report_id"])
        self.assertIsNotNone(analysis["steps"])
        self.assertIsNotNone(analysis["active_calories"])


if __name__ == "__main__":
    unittest.main()
