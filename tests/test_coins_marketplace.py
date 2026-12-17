"""
Phase 2 Tests — Coins Economy, Marketplace, First-Use Activation,
Debt Clearance, Foreground Usage Timing, Exam/Family Precedence, & Refunds.
"""

import os
import tempfile
import unittest
from datetime import datetime, timedelta

from core.coins_marketplace_engine import CoinsMarketplaceEngine
from core.database import StrictRecordsDB
from core.scoring_engine import ScoringEngine


class TestCoinsMarketplace(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmpdir.name, "mkt.db")
        self.db = StrictRecordsDB(self.db_path)
        self.scoring = ScoringEngine(db=self.db, storage_root=os.path.join(self.tmpdir.name, "proofs"))
        self.mkt = CoinsMarketplaceEngine(self.db)
        self.account = "user_lok"

    def tearDown(self):
        self.tmpdir.cleanup()

    def _add_points(self, points: int, event_id: str, event_type: str = "PC_SHUTDOWN_BONUS"):
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO score_events
                (event_id, date, is_dev_mode, timestamp, event_type, device_id, description, points, rule_version, audit_json)
                VALUES (?, '2026-12-01', 0, '2026-12-01 10:00:00', ?, 'android_phone', 'Verified reward', ?, 1, '{}')
                """,
                (event_id, event_type, points),
            )

    def test_01_coin_entitlement_formula_and_no_duplicate_minting(self):
        self._add_points(149, "ev_149")
        w0 = self.mkt.get_coin_wallet(self.account)
        self.assertEqual(w0["eligible_coin_entitlement"], 0)
        self.assertEqual(w0["available_coins"], 0)

        self._add_points(1, "ev_1")  # total = 150
        w1 = self.mkt.get_coin_wallet(self.account)
        self.assertEqual(w1["current_eligible_points_balance"], 150)
        self.assertEqual(w1["eligible_coin_entitlement"], 1)
        self.assertEqual(w1["available_coins"], 1)

        # Repeated calls never duplicate coins
        w1_again = self.mkt.get_coin_wallet(self.account)
        self.assertEqual(w1_again["available_coins"], 1)

        self._add_points(150, "ev_300")  # total = 300
        w2 = self.mkt.get_coin_wallet(self.account)
        self.assertEqual(w2["eligible_coin_entitlement"], 2)
        self.assertEqual(w2["available_coins"], 2)

    def test_02_atomic_purchase_idempotency_and_points_unchanged(self):
        self._add_points(300, "ev_p300")
        p1 = self.mkt.purchase_product(product_id="mkt_youtube_15m", idempotency_key="idem_yt_1")
        self.assertTrue(p1["success"])
        self.assertEqual(p1["purchase"]["status"], "ACTIVATION_PENDING")
        self.assertEqual(p1["purchase"]["remaining_seconds_by_app"]["YOUTUBE"], 900)
        self.assertEqual(p1["wallet"]["available_coins"], 0)
        # Points are NEVER deducted by spending Coins
        self.assertEqual(p1["wallet"]["current_eligible_points_balance"], 300)

        # Replay with same idempotency_key returns original purchase without double spending
        replay = self.mkt.purchase_product(product_id="mkt_youtube_15m", idempotency_key="idem_yt_1")
        self.assertTrue(replay["success"])
        self.assertTrue(replay.get("idempotent_replay"))
        self.assertEqual(replay["purchase"]["purchase_id"], p1["purchase"]["purchase_id"])

        # Insufficient coins rejects cleanly
        fail = self.mkt.purchase_product(product_id="mkt_instagram_15m", idempotency_key="idem_ig_fail")
        self.assertFalse(fail["success"])
        self.assertEqual(fail["code"], "INSUFFICIENT_COINS")

    def test_03_coin_debt_on_points_deduction_and_existing_purchase_preserved(self):
        self._add_points(300, "ev_init_300")
        pur = self.mkt.purchase_product(product_id="mkt_youtube_15m", idempotency_key="idem_debt_1")
        self.assertTrue(pur["success"])

        # Deduct 200 points -> balance = 100 -> entitlement drops to 0 -> coin_debt = 2!
        self._add_points(-200, "ev_ded_200", event_type="SCORE_CORRECTION")
        w_debt = self.mkt.get_coin_wallet(self.account)
        self.assertEqual(w_debt["current_eligible_points_balance"], 100)
        self.assertEqual(w_debt["eligible_coin_entitlement"], 0)
        self.assertEqual(w_debt["coin_debt"], 2)
        self.assertEqual(w_debt["available_coins"], 0)

        # Existing purchase is NOT revoked!
        purchases = self.mkt.list_purchases(self.account)
        self.assertEqual(purchases[0]["status"], "ACTIVATION_PENDING")

        # Earning +200 points (total 300) clears debt to 0, still 0 spendable
        self._add_points(200, "ev_rec_200")
        w_clear = self.mkt.get_coin_wallet(self.account)
        self.assertEqual(w_clear["coin_debt"], 0)
        self.assertEqual(w_clear["available_coins"], 0)

        # Earning another +150 (total 450 -> entitlement 3) grants 1 available coin
        self._add_points(150, "ev_more_150")
        w_new = self.mkt.get_coin_wallet(self.account)
        self.assertEqual(w_new["available_coins"], 1)

    def test_04_first_use_activation_combo_foreground_pause_and_restart_recovery(self):
        self._add_points(450, "ev_450")  # 3 Coins
        pur = self.mkt.purchase_product(product_id="mkt_social_combo_15m", idempotency_key="idem_combo")
        self.assertTrue(pur["success"])
        pid = pur["purchase"]["purchase_id"]

        # Evaluating without foreground does NOT start the timer
        check_idle = self.mkt.evaluate_app_access(app_name="YouTube", activate_on_use=False, is_foreground=False)
        self.assertTrue(check_idle["allowed"])
        self.assertEqual(check_idle["status"], "ACTIVATION_PENDING")
        self.assertEqual(check_idle["remaining_seconds"], 900)

        # Genuine foreground YouTube activates only YOUTUBE timer
        t1 = self.mkt.tick_foreground_usage(app_name="YouTube", elapsed_seconds=120, is_foreground=True, device_id="win_pc")
        self.assertEqual(t1["purchase"]["status"], "ACTIVE")
        self.assertEqual(t1["purchase"]["remaining_seconds_by_app"]["YOUTUBE"], 780)
        self.assertEqual(t1["purchase"]["remaining_seconds_by_app"]["INSTAGRAM"], 900)

        # Switching away pauses timer
        t_bg = self.mkt.tick_foreground_usage(app_name="VS Code", elapsed_seconds=60, is_foreground=False, device_id="win_pc")
        self.assertEqual(t_bg["action"], "PAUSED")

        # Crash/restart recovery leaves remaining seconds intact in PAUSED
        self.mkt.reconcile_on_startup(self.account)
        after_boot = self.mkt.list_purchases(self.account)[0]
        self.assertEqual(after_boot["remaining_seconds_by_app"]["YOUTUBE"], 780)
        self.assertEqual(after_boot["remaining_seconds_by_app"]["INSTAGRAM"], 900)

        # Conflicting second device blocked if active on win_pc
        self.mkt.tick_foreground_usage(app_name="YouTube", elapsed_seconds=10, is_foreground=True, device_id="win_pc")
        other = self.mkt.evaluate_app_access(app_name="YouTube", device_id="android_phone", activate_on_use=True, is_foreground=True)
        self.assertFalse(other["allowed"])
        self.assertEqual(other["code"], "DEVICE_LEASE_CONFLICT")

        # Exhausting YouTube expires YouTube while Instagram stays 900s
        t_end_yt = self.mkt.tick_foreground_usage(app_name="YouTube", elapsed_seconds=800, is_foreground=True, device_id="win_pc")
        self.assertTrue(t_end_yt["app_exhausted"])
        self.assertEqual(t_end_yt["purchase"]["remaining_seconds_by_app"]["YOUTUBE"], 0)
        self.assertEqual(t_end_yt["purchase"]["remaining_seconds_by_app"]["INSTAGRAM"], 900)
        self.assertEqual(t_end_yt["purchase"]["status"], "PAUSED")

        # Exhausting Instagram transitions package to EXPIRED
        t_end_ig = self.mkt.tick_foreground_usage(app_name="Instagram", elapsed_seconds=950, is_foreground=True, device_id="win_pc")
        self.assertEqual(t_end_ig["purchase"]["status"], "EXPIRED")

    def test_05_exam_and_family_mode_cannot_be_bypassed(self):
        self._add_points(300, "ev_ex_300")
        self.mkt.purchase_product(product_id="mkt_youtube_15m", idempotency_key="idem_ex")
        now_ms = int(datetime.now().timestamp() * 1000)
        today = datetime.now().strftime("%Y-%m-%d")
        with self.db._connect() as conn:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS family_mode_sessions (
                    session_id TEXT PRIMARY KEY, account_id TEXT, status TEXT, start_ms INTEGER, end_ms INTEGER
                )
                """
            )
            conn.execute(
                "INSERT INTO family_mode_sessions VALUES ('fam_active', ?, 'ACTIVE', ?, ?)",
                (self.account, now_ms - 60000, now_ms + 600000),
            )
        blocked = self.mkt.evaluate_app_access(app_name="YouTube", activate_on_use=True, is_foreground=True)
        self.assertFalse(blocked["allowed"])
        self.assertEqual(blocked["blocked_by"], "FAMILY_MODE")

    def test_06_refund_unused_and_admin_configurable_pricing(self):
        self._add_points(300, "ev_ref_300")
        pur = self.mkt.purchase_product(product_id="mkt_instagram_15m", idempotency_key="idem_ref_p")
        pid = pur["purchase"]["purchase_id"]
        ref = self.mkt.refund_purchase(purchase_id=pid, idempotency_key="idem_ref_op")
        self.assertTrue(ref["success"])
        self.assertEqual(ref["purchase"]["status"], "REFUNDED")
        self.assertEqual(ref["wallet"]["available_coins"], 2)

        # Admin edits conversion threshold and prices
        adm = self.mkt.update_admin_settings(
            conversion_threshold_points=100,
            product_updates=[{"product_id": "mkt_youtube_15m", "price_coins": 1}],
        )
        self.assertTrue(adm["success"])
        self.assertEqual(adm["settings"]["conversion_threshold_points"], 100)
        self.assertEqual(self.mkt.get_coin_wallet(self.account)["eligible_coin_entitlement"], 3)

    def test_07_gym_heart_purchase_atomic_idempotent_nonrefundable_and_overview(self):
        """R3: 3 Coins = 1 Gym Mode Heart, status='PURCHASED', IMMEDIATE_INVENTORY, idempotent, non-refundable."""
        # 450 pts = 3 Coins (insufficient for 2nd heart)
        self._add_points(450, "ev_heart_450")
        ov0 = self.mkt.get_marketplace_overview(self.account)
        heart_prod = next((p for p in ov0["products"] if p["product_id"] == "mkt_gym_heart_1"), None)
        self.assertIsNotNone(heart_prod)
        self.assertEqual(heart_prod["price_coins"], 3)
        self.assertEqual(heart_prod["activation_mode"], "IMMEDIATE_INVENTORY")

        # Purchase 1 heart for 3 coins
        res = self.mkt.purchase_product(product_id="mkt_gym_heart_1", idempotency_key="idem_heart_01")
        self.assertTrue(res["success"])
        self.assertEqual(res["purchase"]["status"], "PURCHASED")
        self.assertEqual(res["purchase"]["activation_mode"], "IMMEDIATE_INVENTORY")
        self.assertEqual(res["purchase"]["price_coins_paid"], 3)
        self.assertEqual(res["wallet"]["available_coins"], 0)
        self.assertEqual(res["wallet"]["current_eligible_points_balance"], 450)
        self.assertEqual(res["gym_hearts"]["weekly_included_hearts"], 3)
        self.assertEqual(res["gym_hearts"]["available_purchased_hearts"], 1)
        self.assertEqual(res["gym_hearts"]["lifetime_purchased_hearts"], 1)
        self.assertEqual(res["gym_hearts"]["total_available_hearts"], 4)
        self.assertEqual(res["receipt"]["coin_delta"], -3)
        self.assertEqual(res["receipt"]["coins"], -3)
        self.assertEqual(res["receipt"]["gym_hearts_granted"], 1)

        # Replay with same idempotency_key does not double-spend or grant second heart
        rep = self.mkt.purchase_product(product_id="mkt_gym_heart_1", idempotency_key="idem_heart_01")
        self.assertTrue(rep["success"])
        self.assertTrue(rep.get("idempotent_replay"))
        self.assertEqual(rep["gym_hearts"]["lifetime_purchased_hearts"], 1)
        self.assertEqual(rep["gym_hearts"]["total_available_hearts"], 4)

        # Insufficient coins rejects cleanly without crediting heart
        fail = self.mkt.purchase_product(product_id="mkt_gym_heart_1", idempotency_key="idem_heart_02")
        self.assertFalse(fail["success"])
        self.assertEqual(fail["code"], "INSUFFICIENT_COINS")
        self.assertEqual(self.mkt.get_gym_heart_inventory(self.account)["lifetime_purchased_hearts"], 1)

        # Refund is blocked for immediate inventory gym heart purchase
        ref = self.mkt.refund_purchase(purchase_id=res["purchase"]["purchase_id"], idempotency_key="idem_ref_heart")
        self.assertFalse(ref["success"])
        self.assertEqual(ref["code"], "REFUND_NOT_ELIGIBLE")

        # Never expires in activation window sweep and does not unlock YouTube/Instagram
        with self.db._connect() as conn:
            self.mkt._expire_stale_activation_windows(conn, self.account, datetime.now().astimezone() + timedelta(days=30))
        purchases = self.mkt.list_purchases(self.account)
        self.assertEqual(purchases[0]["status"], "PURCHASED")
        yt = self.mkt.evaluate_app_access(app_name="YouTube", activate_on_use=True, is_foreground=True)
        self.assertFalse(yt["allowed"])

    def test_08_r4_streak_bonus_disabled_but_historical_preserved(self):
        """R4: New STREAK_BONUS awards & 7_DAY_STREAK removed; historical STREAK_BONUS rows still readable."""
        # Historical STREAK_BONUS row already in DB counts toward eligible points balance
        self._add_points(150, "ev_hist_streak", event_type="STREAK_BONUS")
        w = self.mkt.get_coin_wallet(self.account)
        self.assertEqual(w["current_eligible_points_balance"], 150)
        self.assertEqual(w["available_coins"], 1)

        # New STREAK_BONUS award is rejected by ScoringEngine
        from core.models import ScoreEventType
        award = self.scoring.record_score_event(
            date="2026-12-17",
            event_type=ScoreEventType.STREAK_BONUS.value,
            points=5,
            device_id="windows_pc",
            description="7-day streak bonus",
        )
        self.assertFalse(award["awarded"])
        self.assertEqual(award["points"], 0)
        self.assertIn("disabled", award["reason"].lower())

        # Analytics achievements exclude 7_DAY_STREAK and streak_metrics reports 0
        analytics = self.scoring.get_analytics_and_reports("2026-12-17")
        codes = {a["code"] for a in analytics["achievements"]}
        self.assertNotIn("7_DAY_STREAK", codes)
        streaks = self.scoring.calculate_streak_metrics()
        self.assertEqual(streaks["current_streak"], 0)
        self.assertEqual(streaks["longest_streak"], 0)


if __name__ == "__main__":
    unittest.main()
