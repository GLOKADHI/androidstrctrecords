"""
StrictRecords — Three-View AI Meal Registration & Gemma Vision Tests
=====================================================================
Covers all 24 mandatory checklist items from Section 11:
 1. Breakfast one-dish submission (3 views: Top, Side, Top-Side)
 2. Breakfast multiple-dish submission (9 photos total)
 3. Lunch multiple-dish submission (9 photos total)
 4. Dinner multiple-dish submission (9 photos total)
 5. Missing top view rejected
 6. Missing side view rejected
 7. Missing top-side view rejected
 8. Duplicate photograph rejected across angles
 9. Dosa countable identification
10. Chapathi countable identification
11. Idli countable identification
12. Roti countable identification
13. User correction of dish name (triggers recalculation)
14. User correction of countable piece quantity
15. Rice volume portion estimation
16. Oats volume portion estimation
17. Kanji volume portion estimation
18. Volume-based quantity correction rejection (VOLUME_BASED_QUANTITY_EDIT_REJECTED)
19. Calibration reference usage
20. Gemini uncertain identification (LOW confidence, needs confirmation)
21. Gemini recalculation (history preserved, original vs recalculated)
22. Background upload and durable photo storage with SHA-256
23. Single dish ID combined visual analysis (never sum views as separate servings)
24. Daily calorie-total calculation without double-counting photos
"""

import io
import json
import os
import random
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path
from PIL import Image, ImageDraw

from core.database import StrictRecordsDB
from core.health_maintenance_engine import HealthMaintenanceEngine
from core.gemini_health_analyzer import classify_food_category


def make_test_photo(seed: int, size=(640, 480), base_color=(200, 160, 90)) -> bytes:
    rnd = random.Random(seed)
    img = Image.new("RGB", size, (230, 230, 230))
    d = ImageDraw.Draw(img)
    for _ in range(40):
        x, y = rnd.randint(0, size[0]), rnd.randint(0, size[1])
        r = rnd.randint(15, 80)
        c = tuple(max(0, min(255, b + rnd.randint(-40, 40))) for b in base_color)
        d.ellipse((x - r, y - r, x + r, y + r), fill=c)
    buf = io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


class TestThreeViewDishAndGemmaNutrition(unittest.TestCase):
    def setUp(self):
        self.tmp_dir = tempfile.mkdtemp(prefix="sr_3view_")
        self._old_env = os.environ.get("LOCALAPPDATA")
        os.environ["LOCALAPPDATA"] = self.tmp_dir
        for k in ("GEMINI_API_KEY", "GOOGLE_API_KEY", "STRICTRECORDS_GEMINI_API_KEY"):
            os.environ.pop(k, None)
        self.db = StrictRecordsDB(os.path.join(self.tmp_dir, "test_3view.db"))
        self.eng = HealthMaintenanceEngine(self.db)
        self.eng.require_three_angles = True
        self.seed = 2000

    def tearDown(self):
        if self._old_env:
            os.environ["LOCALAPPDATA"] = self._old_env
        else:
            os.environ.pop("LOCALAPPDATA", None)

    def _next_photo(self, base_color=(200, 160, 90)) -> bytes:
        self.seed += 1
        return make_test_photo(self.seed, base_color=base_color)

    # 1. Breakfast one-dish submission (3 views: Top, Side, Top-Side)
    def test_01_breakfast_one_dish_three_views(self):
        dish_res = self.eng.create_dish("BREAKFAST", "Dosa", "rice batter, urad dal", "shallow fry", "1 plate")
        d_id = dish_res["dish_id"]

        cap1 = self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo(), angle_pitch_deg=90.0)
        self.assertTrue(cap1["success"])
        self.assertFalse(cap1["ready_to_submit"])

        cap2 = self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo(), angle_pitch_deg=10.0)
        self.assertTrue(cap2["success"])
        self.assertFalse(cap2["ready_to_submit"])

        cap3 = self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo(), angle_pitch_deg=45.0)
        self.assertTrue(cap3["success"])
        self.assertTrue(cap3["ready_to_submit"])

        sub = self.eng.submit_dish_for_analysis(d_id)
        self.assertTrue(sub["success"])
        analysis = sub["analysis"]
        self.assertEqual(analysis["food_category"], "COUNTABLE")
        self.assertTrue(analysis["views_received"]["top"])
        self.assertTrue(analysis["views_received"]["side"])
        self.assertTrue(analysis["views_received"]["top_side"])
        self.assertIn("minimum", analysis["nutrition"]["calories_kcal"])
        self.assertIn("maximum", analysis["nutrition"]["calories_kcal"])

    # 2. Breakfast multiple-dish submission (3 dishes = 9 photos total)
    def test_02_breakfast_multiple_dishes(self):
        d1 = self.eng.create_dish("BREAKFAST", "2 Idlis", "steamed rice cakes", "steamed")["dish_id"]
        d2 = self.eng.create_dish("BREAKFAST", "1 Dosa", "fermented batter", "crisp shallow fry")["dish_id"]
        d3 = self.eng.create_dish("BREAKFAST", "Coconut Chutney", "coconut, green chillies", "raw blended")["dish_id"]

        for d_id in (d1, d2, d3):
            self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo(), angle_pitch_deg=90.0)
            self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo(), angle_pitch_deg=12.0)
            self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo(), angle_pitch_deg=45.0)
            sub = self.eng.submit_dish_for_analysis(d_id)
            self.assertTrue(sub["success"])

        meal = self.eng.get_meal_slot("BREAKFAST")
        self.assertEqual(meal["dishes_count"], 3)
        self.assertEqual(meal["submitted_photos_count"], 9)
        self.assertEqual(meal["required_photos_count"], 9)

    # 3. Lunch multiple-dish submission (3 dishes = 9 photos total)
    def test_03_lunch_multiple_dishes(self):
        d1 = self.eng.create_dish("LUNCH", "Chicken Rice", "rice, chicken pieces", "cooked")["dish_id"]
        d2 = self.eng.create_dish("LUNCH", "Fish 65", "fish fillet", "deep fried")["dish_id"]
        d3 = self.eng.create_dish("LUNCH", "Vegetable Poriyal", "beans, carrots", "sauteed")["dish_id"]

        for d_id in (d1, d2, d3):
            self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo(), angle_pitch_deg=85.0)
            self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo(), angle_pitch_deg=8.0)
            self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo(), angle_pitch_deg=42.0)
            sub = self.eng.submit_dish_for_analysis(d_id)
            self.assertTrue(sub["success"])

        meal = self.eng.get_meal_slot("LUNCH")
        self.assertEqual(meal["dishes_count"], 3)
        self.assertEqual(meal["submitted_photos_count"], 9)

    # 4. Dinner multiple-dish submission (3 dishes = 9 photos total)
    def test_04_dinner_multiple_dishes(self):
        d1 = self.eng.create_dish("DINNER", "Chapathi", "whole wheat flour", "tava roasted")["dish_id"]
        d2 = self.eng.create_dish("DINNER", "Dal Fry", "yellow lentils, tomato", "boiled tadka")["dish_id"]
        d3 = self.eng.create_dish("DINNER", "Vegetable Curry", "mixed veg, gravy", "simmered")["dish_id"]

        for d_id in (d1, d2, d3):
            self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo(), angle_pitch_deg=90.0)
            self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo(), angle_pitch_deg=10.0)
            self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo(), angle_pitch_deg=45.0)
            sub = self.eng.submit_dish_for_analysis(d_id)
            self.assertTrue(sub["success"])

        meal = self.eng.get_meal_slot("DINNER")
        self.assertEqual(meal["dishes_count"], 3)
        self.assertEqual(meal["submitted_photos_count"], 9)

    # 5. Missing top view blocks submission
    def test_05_missing_top_view_rejected(self):
        d_id = self.eng.create_dish("BREAKFAST", "Dosa")["dish_id"]
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo(), angle_pitch_deg=10.0)
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo(), angle_pitch_deg=45.0)
        res = self.eng.submit_dish_for_analysis(d_id)
        self.assertFalse(res["success"])
        self.assertEqual(res["code"], "MISSING_REQUIRED_VIEWS")
        self.assertIn("TOP_VIEW", res["missing_angles"])

    # 6. Missing side view blocks submission
    def test_06_missing_side_view_rejected(self):
        d_id = self.eng.create_dish("BREAKFAST", "Idli")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo(), angle_pitch_deg=90.0)
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo(), angle_pitch_deg=45.0)
        res = self.eng.submit_dish_for_analysis(d_id)
        self.assertFalse(res["success"])
        self.assertEqual(res["code"], "MISSING_REQUIRED_VIEWS")
        self.assertIn("SIDE_VIEW", res["missing_angles"])

    # 7. Missing top-side view blocks submission
    def test_07_missing_top_side_view_rejected(self):
        d_id = self.eng.create_dish("LUNCH", "Rice")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo(), angle_pitch_deg=90.0)
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo(), angle_pitch_deg=10.0)
        res = self.eng.submit_dish_for_analysis(d_id)
        self.assertFalse(res["success"])
        self.assertEqual(res["code"], "MISSING_REQUIRED_VIEWS")
        self.assertIn("TOP_SIDE_VIEW", res["missing_angles"])

    # 8. Duplicate photograph rejected across angles
    def test_08_duplicate_photo_rejected(self):
        d_id = self.eng.create_dish("DINNER", "Chapathi")["dish_id"]
        img_bytes = self._next_photo()
        cap1 = self.eng.capture_dish_photo(d_id, "TOP_VIEW", img_bytes, angle_pitch_deg=90.0)
        self.assertTrue(cap1["success"])
        cap2 = self.eng.capture_dish_photo(d_id, "SIDE_VIEW", img_bytes, angle_pitch_deg=10.0)
        self.assertFalse(cap2["success"])
        self.assertEqual(cap2["code"], "REJECTED_DUPLICATE")

    # 9. Dosa countable identification
    def test_09_dosa_countable_identification(self):
        d_id = self.eng.create_dish("BREAKFAST", "Plain Dosa", "batter", "tava roast")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        self.assertTrue(sub["success"])
        analysis = sub["analysis"]
        self.assertEqual(analysis["food_category"], "COUNTABLE")
        self.assertEqual(analysis["quantity_estimation"]["unit"], "pieces")
        self.assertIsNotNone(analysis["dimensions_cm"]["estimated_thickness"])

    # 10. Chapathi countable identification
    def test_10_chapathi_countable_identification(self):
        d_id = self.eng.create_dish("DINNER", "Chapathi")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        self.assertTrue(sub["success"])
        self.assertEqual(sub["analysis"]["food_category"], "COUNTABLE")

    # 11. Idli countable identification
    def test_11_idli_countable_identification(self):
        d_id = self.eng.create_dish("BREAKFAST", "2 Idlis")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        self.assertTrue(sub["success"])
        self.assertEqual(sub["analysis"]["food_category"], "COUNTABLE")
        self.assertEqual(sub["analysis"]["quantity_estimation"]["estimated_count"], 2)

    # 12. Roti countable identification
    def test_12_roti_countable_identification(self):
        d_id = self.eng.create_dish("DINNER", "Tandoori Roti")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        self.assertTrue(sub["success"])
        self.assertEqual(sub["analysis"]["food_category"], "COUNTABLE")

    # 13. User correction of dish name (triggers recalculation)
    def test_13_user_correction_dish_name(self):
        d_id = self.eng.create_dish("BREAKFAST", "mystery dish")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        orig_analysis = sub["analysis"]

        recalc = self.eng.recalculate_dish_nutrition(d_id, corrected_dish_name="Dosa")
        self.assertTrue(recalc["success"])
        self.assertEqual(recalc["dish_id"], d_id)
        self.assertEqual(recalc["recalculated_analysis"]["dish_name"], "Dosa")
        self.assertEqual(recalc["recalculated_analysis"]["food_category"], "COUNTABLE")
        self.assertTrue(recalc["recalculated_analysis"]["user_corrected"])
        self.assertEqual(len(recalc["calculation_history"]), 1)
        self.assertEqual(recalc["calculation_history"][0]["dish_name"], "mystery dish")

    # 14. User correction of countable piece quantity
    def test_14_user_correction_countable_piece_quantity(self):
        d_id = self.eng.create_dish("BREAKFAST", "Dosa")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        orig_cal = sub["analysis"]["nutrition"]["calories_kcal"]["maximum"]

        recalc = self.eng.recalculate_dish_nutrition(d_id, piece_count=3)
        self.assertTrue(recalc["success"])
        new_cal = recalc["recalculated_analysis"]["nutrition"]["calories_kcal"]["maximum"]
        self.assertGreater(new_cal, orig_cal)
        self.assertEqual(recalc["recalculated_analysis"]["quantity_estimation"]["estimated_count"], 3)

    # 15. Rice portion estimation (volume-based)
    def test_15_rice_volume_portion_estimation(self):
        d_id = self.eng.create_dish("LUNCH", "Cooked Rice")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        analysis = sub["analysis"]
        self.assertEqual(analysis["food_category"], "VOLUME_BASED")
        self.assertIsNone(analysis["quantity_estimation"]["estimated_count"])
        self.assertGreater(analysis["geometry_analysis"]["calculated_volume_cm3"], 50)
        self.assertGreater(analysis["quantity_estimation"]["estimated_weight_range_g"]["minimum"], 50)

    # 16. Oats portion estimation (volume-based)
    def test_16_oats_volume_portion_estimation(self):
        d_id = self.eng.create_dish("BREAKFAST", "Oats Porridge")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        self.assertEqual(sub["analysis"]["food_category"], "VOLUME_BASED")

    # 17. Kanji portion estimation (volume-based)
    def test_17_kanji_volume_portion_estimation(self):
        d_id = self.eng.create_dish("DINNER", "Rice Kanji")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        self.assertEqual(sub["analysis"]["food_category"], "VOLUME_BASED")

    # 18. Volume-based quantity correction rejection
    def test_18_volume_based_quantity_correction_rejection(self):
        d_id = self.eng.create_dish("LUNCH", "Cooked Rice")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        self.eng.submit_dish_for_analysis(d_id)

        # Attempt manual weight / calorie edit on confirm
        res = self.eng.confirm_or_correct_dish(d_id, corrected_weight_grams_low=350, corrected_calories_low=400)
        self.assertFalse(res["success"])
        self.assertEqual(res["code"], "VOLUME_BASED_QUANTITY_EDIT_REJECTED")

        # Attempt piece count on recalculate
        res2 = self.eng.recalculate_dish_nutrition(d_id, piece_count=3)
        self.assertFalse(res2["success"])
        self.assertEqual(res2["code"], "VOLUME_BASED_QUANTITY_EDIT_REJECTED")

    # 19. Calibration reference usage
    def test_19_calibration_reference_usage(self):
        self.eng.update_settings({"plate_diameter_cm": 26.0, "bowl_diameter_cm": 15.0})
        d_id = self.eng.create_dish("LUNCH", "Cooked Rice")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        analysis = sub["analysis"]
        self.assertTrue(analysis["calibration_reference"]["reference_detected"])
        self.assertEqual(analysis["calibration_reference"]["reference_type"], "STANDARD_DINNER_PLATE_26CM")
        self.assertEqual(analysis["calibration_reference"]["reference_dimension_cm"], 26.0)

    # 20. Gemini uncertain identification (LOW confidence, needs confirmation)
    def test_20_gemini_uncertain_identification(self):
        d_id = self.eng.create_dish("BREAKFAST", "unidentified dish")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        self.assertEqual(sub["analysis"]["confidence"], "LOW")
        self.assertTrue(sub["analysis"]["requires_user_confirmation"])
        self.assertEqual(sub["status"], "NEEDS_USER_CONFIRMATION")

    # 21. Gemini recalculation
    def test_21_gemini_recalculation(self):
        d_id = self.eng.create_dish("BREAKFAST", "Idli")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        self.eng.submit_dish_for_analysis(d_id)

        recalc = self.eng.recalculate_dish_nutrition(d_id, corrected_dish_name="Dosa", piece_count=2)
        self.assertTrue(recalc["success"])
        self.assertIn("original_analysis", recalc)
        self.assertIn("recalculated_analysis", recalc)
        self.assertEqual(recalc["recalculated_analysis"]["dish_name"], "Dosa")
        self.assertEqual(len(recalc["calculation_history"]), 1)

    # 22. Background upload and durable photo storage with SHA-256
    def test_22_background_upload_and_storage(self):
        d_id = self.eng.create_dish("LUNCH", "Curd Rice")["dish_id"]
        img_bytes = self._next_photo()
        cap = self.eng.capture_dish_photo(d_id, "TOP_VIEW", img_bytes)
        self.assertTrue(cap["success"])
        self.assertTrue(len(cap["image_sha256"]) == 64)

        dish = self.eng.get_dish(d_id)
        photo_record = dish["photos"][0]
        self.assertEqual(photo_record["view_angle"], "TOP_VIEW")
        self.assertTrue(Path(photo_record["file_path"]).exists())
        self.assertEqual(Path(photo_record["file_path"]).read_bytes(), img_bytes)

    # 23. Single dish ID combined visual analysis (never sum views as separate servings)
    def test_23_single_dish_id_combined_visual_analysis(self):
        d_id = self.eng.create_dish("BREAKFAST", "1 Dosa")["dish_id"]
        self.eng.capture_dish_photo(d_id, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(d_id, "TOP_SIDE_VIEW", self._next_photo())
        sub = self.eng.submit_dish_for_analysis(d_id)
        analysis = sub["analysis"]
        # Calories for 1 dosa are ~165-215 kcal, not multiplied by 3 (which would be ~600 kcal)
        self.assertLess(analysis["nutrition"]["calories_kcal"]["maximum"], 350)
        self.assertEqual(analysis["dish_id"], d_id)

    # 24. Daily calorie-total calculation without double-counting photos
    def test_24_daily_calorie_total_calculation(self):
        # 1 dish for breakfast (3 photos)
        b1 = self.eng.create_dish("BREAKFAST", "Dosa")["dish_id"]
        self.eng.capture_dish_photo(b1, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(b1, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(b1, "TOP_SIDE_VIEW", self._next_photo())
        self.eng.submit_dish_for_analysis(b1)

        # 1 dish for lunch (3 photos)
        l1 = self.eng.create_dish("LUNCH", "Cooked Rice")["dish_id"]
        self.eng.capture_dish_photo(l1, "TOP_VIEW", self._next_photo())
        self.eng.capture_dish_photo(l1, "SIDE_VIEW", self._next_photo())
        self.eng.capture_dish_photo(l1, "TOP_SIDE_VIEW", self._next_photo())
        self.eng.submit_dish_for_analysis(l1)

        journal = self.eng.get_daily_food_journal()
        self.assertEqual(journal["total_dishes_count"], 2)
        self.assertEqual(journal["submitted_photos_count"], 6)
        daily_nut = journal["estimated_daily_nutrition"]
        self.assertGreater(daily_nut["calories_kcal"]["minimum"], 100)
        self.assertGreater(daily_nut["calories_kcal"]["maximum"], daily_nut["calories_kcal"]["minimum"])


if __name__ == "__main__":
    unittest.main()
