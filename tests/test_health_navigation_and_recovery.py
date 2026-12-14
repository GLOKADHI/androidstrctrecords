import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
import shutil

from core.database import StrictRecordsDB
from core.health_maintenance_engine import HealthMaintenanceEngine


class TestHealthNavigationAndRecovery(unittest.TestCase):

    def setUp(self):
        self.temp_dir = TemporaryDirectory()
        self.db_path = Path(self.temp_dir.name) / "test_health_nav.db"
        self.db = StrictRecordsDB(self.db_path)
        self.engine = HealthMaintenanceEngine(self.db)
        self.account_id = "test_user_nav"
        self.date_str = "2026-11-14"

    def tearDown(self):
        try:
            shutil.rmtree(self.temp_dir.name, ignore_errors=True)
        except Exception:
            pass

    def test_versioned_navigation_profiles(self):
        res = self.engine.get_navigation_profiles()
        self.assertTrue(res["success"])
        profiles = res["profiles"]

        self.assertIn("MIFITNESS_DEFAULT_NAV_V1", profiles)
        mifitness = profiles["MIFITNESS_DEFAULT_NAV_V1"]
        self.assertEqual(mifitness["application"], "MI_FITNESS")
        self.assertEqual(mifitness["package"], "com.xiaomi.wearable")
        self.assertTrue(mifitness["read_only"])
        self.assertIn("HEALTH_TAB_VERIFIED", mifitness["workflow"])
        self.assertIn("CAPTURE_HEALTH_OVERVIEW", mifitness["workflow"])
        self.assertIn("SCROLL_HEALTH_DASHBOARD", mifitness["workflow"])
        self.assertIn("OPEN_SLEEP_IF_AVAILABLE", mifitness["workflow"])
        self.assertIn("OPEN_BLOOD_PRESSURE_IF_AVAILABLE", mifitness["workflow"])
        self.assertIn("OPEN_STRESS_IF_AVAILABLE", mifitness["workflow"])
        self.assertIn("MIFITNESS_COLLECTION_COMPLETE", mifitness["workflow"])

        self.assertIn("SWEATCOIN_DEFAULT_NAV_V1", profiles)
        sweatcoin = profiles["SWEATCOIN_DEFAULT_NAV_V1"]
        self.assertEqual(sweatcoin["application"], "SWEATCOIN")
        self.assertEqual(sweatcoin["package"], "in.sweatco.app")
        self.assertTrue(sweatcoin["read_only"])
        self.assertIn("HOME_VERIFIED", sweatcoin["workflow"])
        self.assertIn("CAPTURE_MY_STATS", sweatcoin["workflow"])
        self.assertIn("LOCATE_ACCOUNT_BALANCE", sweatcoin["workflow"])
        self.assertIn("WAIT_FOR_MINTING", sweatcoin["workflow"])
        self.assertIn("CAPTURE_BALANCE", sweatcoin["workflow"])
        self.assertIn("CAPTURE_TODAY_TRANSACTIONS", sweatcoin["workflow"])
        self.assertIn("SWEATCOIN_COLLECTION_COMPLETE", sweatcoin["workflow"])

    def test_gemma_recovery_on_mifitness_blood_pressure_error(self):
        # In the recording, Blood Pressure card triggered components.exceptionView.runtimeError
        res = self.engine.analyze_health_recovery(
            application="MI_FITNESS",
            expected_step="OPEN_BLOOD_PRESSURE",
            expected_page="Blood pressure",
            last_action="OPEN_BLOOD_PRESSURE",
            visible_texts=[
                "components.exceptionView.runtimeError",
                "components.exceptionView.runtimeError.description",
                "Back",
            ],
            navigation_history=["HEALTH_TAB_VERIFIED", "CAPTURE_HEALTH_OVERVIEW", "OPEN_BLOOD_PRESSURE"],
            error_message="runtimeError",
        )
        self.assertTrue(res["success"])
        dec = res["decision"]
        self.assertEqual(dec["application"], "MI_FITNESS")
        self.assertEqual(dec["current_page"], "ERROR_PAGE")
        self.assertEqual(dec["loading_state"], "ERROR")
        self.assertEqual(dec["recommended_action"]["type"], "BACK")
        self.assertEqual(dec["confidence"], "HIGH")
        self.assertFalse(dec["requires_user_action"])
        self.assertIn("exception/runtime error", dec["reason"].lower())

    def test_gemma_recovery_on_sweatcoin_minting_coins_loader(self):
        # In the recording, tapping balance momentarily displays "Minting coins" loader
        res = self.engine.analyze_health_recovery(
            application="SWEATCOIN",
            expected_step="VERIFY_BALANCE_PAGE",
            expected_page="Balance",
            last_action="OPEN_BALANCE_PAGE",
            visible_texts=["Minting coins", "Please wait", "Sweatcoin"],
            navigation_history=["HOME_VERIFIED", "CAPTURE_MY_STATS", "OPEN_BALANCE_PAGE"],
        )
        self.assertTrue(res["success"])
        dec = res["decision"]
        self.assertEqual(dec["application"], "SWEATCOIN")
        self.assertEqual(dec["current_page"], "LOADING_PAGE")
        self.assertEqual(dec["loading_state"], "LOADING")
        self.assertEqual(dec["recommended_action"]["type"], "WAIT")
        self.assertEqual(dec["confidence"], "HIGH")
        self.assertFalse(dec["requires_user_action"])
        self.assertIn("loading or minting", dec["reason"].lower())

    def test_gemma_recovery_unrecognized_screen_triggers_user_assistance(self):
        res = self.engine.analyze_health_recovery(
            application="MI_FITNESS",
            expected_step="CAPTURE_HEALTH_OVERVIEW",
            expected_page="Health",
            last_action="MIFITNESS_LAUNCH",
            visible_texts=["Unknown advertising prompt", "Special promotional discount"],
            navigation_history=["MIFITNESS_LAUNCH"],
        )
        self.assertTrue(res["success"])
        dec = res["decision"]
        self.assertEqual(dec["recommended_action"]["type"], "ASK_USER")
        self.assertEqual(dec["confidence"], "LOW")
        self.assertTrue(dec["requires_user_action"])


if __name__ == "__main__":
    unittest.main()
