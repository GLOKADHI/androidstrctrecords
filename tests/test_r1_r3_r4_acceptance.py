"""Black-box acceptance tests for M1 requirements R1, R3, and R4."""

from datetime import datetime
import io
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from core import college_attendance_api, marketplace_api
from core.college_attendance_engine import CollegeAttendanceStore
from core.coins_marketplace_engine import CoinsMarketplaceEngine
from core.database import StrictRecordsDB
from core.gym_mode_engine import GymModeEngine
from core.models import ScoreEventType
from core.scoring_engine import ScoringEngine
from core.time_window_engine import IST


class _ApiHandler:
    def __init__(self, db: StrictRecordsDB):
        self.db = db
        self.client_address = ("127.0.0.1", 8080)
        self.headers = {}
        self.status = None
        self.payload = None
        self.wfile = io.BytesIO()

    def _send_json(self, payload, status=200):
        self.status = status
        self.payload = payload

    def send_response(self, code):
        self.status = code
        self.wfile = io.BytesIO()

    def send_header(self, _name, _value):
        pass

    def end_headers(self):
        pass

    @property
    def response_json(self):
        if self.payload is not None:
            return self.payload
        return json.loads(self.wfile.getvalue().decode("utf-8"))


class TestR1R3R4Acceptance(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db = StrictRecordsDB(str(Path(self.tmpdir.name) / "acceptance.db"))
        self.college = CollegeAttendanceStore(self.db)
        self.scoring = ScoringEngine(db=self.db, storage_root=str(Path(self.tmpdir.name) / "proofs"))
        self.mkt = CoinsMarketplaceEngine(self.db)
        self.gym = GymModeEngine(self.db)
        self.account = "user_lok"

    def tearDown(self):
        self.tmpdir.cleanup()

    def _seed_positive_points(self, points: int, event_id: str, event_type: str = "PC_SHUTDOWN_BONUS", date: str = "2026-12-17"):
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO score_events
                (event_id, date, is_dev_mode, timestamp, event_type, device_id, description, points, rule_version, audit_json)
                VALUES (?, ?, 0, ?, ?, 'android_phone', 'Seeded verified record', ?, 1, '{}')
                """,
                (event_id, date, f"{date} 09:00:00", event_type, points),
            )

    def test_r1_hourly_checkpoint_rolling_gps_pause_expiry_and_idempotency(self):
        t0 = 1_765_942_200_000
        hour_ms = 3_600_000

        # 60-minute rolling start + idempotent checkpoint ID
        started = self.college.start_session(
            account_id=self.account,
            place_id="place_sathyabama",
            place_name="Sathyabama University",
            started_at_ms=t0,
            attendance_date="2026-12-17",
            now_ms=t0,
        )
        self.assertTrue(started["success"])
        sid = started["session"]["session_id"]
        chk1 = started["current_checkpoint"]
        self.assertEqual(chk1["checkpoint_id"], f"COL_CHK_{sid}_01")
        self.assertEqual(chk1["due_at_ms"], t0 + hour_ms)
        self.assertEqual(chk1["points_awarded"], 0)

        # Duplicate start does not create duplicate checkpoint
        dup_start = self.college.start_session(
            account_id=self.account,
            place_id="place_sathyabama",
            place_name="Sathyabama University",
            started_at_ms=t0 + 120_000,
            attendance_date="2026-12-17",
            now_ms=t0 + 120_000,
        )
        self.assertEqual(dup_start["session"]["session_id"], sid)
        self.assertEqual(len(dup_start["checkpoints"]), 1)

        # GPS suspension freezes timer and blocks new checkpoint creation past original due time
        paused = self.college.update_gps_state(
            account_id=self.account, session_id=sid, gps_state="SUSPENDED", now_ms=t0 + 20 * 60_000
        )
        self.assertEqual(paused["session"]["status"], "PAUSED_GPS_SUSPENDED")
        self.assertEqual(paused["remaining_ms"], 40 * 60_000)

        still_paused = self.college.get_session_status(
            account_id=self.account, session_id=sid, now_ms=t0 + 100 * 60_000
        )
        self.assertEqual(still_paused["remaining_ms"], 40 * 60_000)
        self.assertEqual(len(still_paused["checkpoints"]), 1)

        # Resume after 30m pause -> due_at_ms shifts by 30m
        resumed = self.college.update_gps_state(
            account_id=self.account, session_id=sid, gps_state="AUTHORIZED", now_ms=t0 + 50 * 60_000
        )
        self.assertEqual(resumed["session"]["status"], "ACTIVE")
        self.assertEqual(resumed["current_checkpoint"]["due_at_ms"], t0 + hour_ms + 30 * 60_000)
        self.assertEqual(resumed["remaining_ms"], 40 * 60_000)

        # Timer expiry marks checkpoint MISSED_EXPIRED with 0 fake points and opens deterministic #2
        due1 = resumed["current_checkpoint"]["due_at_ms"]
        expired_view = self.college.get_session_status(
            account_id=self.account, session_id=sid, now_ms=due1 + 5 * 60_000
        )
        by_id = {c["checkpoint_id"]: c for c in expired_view["checkpoints"]}
        self.assertEqual(by_id[f"COL_CHK_{sid}_01"]["status"], "MISSED_EXPIRED")
        self.assertEqual(by_id[f"COL_CHK_{sid}_01"]["points_awarded"], 0)
        self.assertEqual(expired_view["current_checkpoint"]["checkpoint_id"], f"COL_CHK_{sid}_02")
        self.assertEqual(expired_view["current_checkpoint"]["points_awarded"], 0)

        # Completing checkpoint #2 with same idempotency/checkpoint ID never duplicates #3
        c2 = self.college.complete_checkpoint(
            account_id=self.account,
            session_id=sid,
            checkpoint_id=f"COL_CHK_{sid}_02",
            evidence_id="ev_col_02",
            submission_status="SUBMITTED",
            now_ms=due1 + 15 * 60_000,
        )
        self.assertEqual(c2["completed_checkpoint"]["status"], "SUBMITTED")
        self.assertEqual(c2["completed_checkpoint"]["points_awarded"], 0)
        self.assertEqual(c2["current_checkpoint"]["checkpoint_id"], f"COL_CHK_{sid}_03")

        # Unique constraint protects checkpoint_id / (session_id, checkpoint_index)
        with self.db._connect() as conn:
            with self.assertRaises(sqlite3.IntegrityError):
                conn.execute(
                    """
                    INSERT INTO college_attendance_checkpoints
                    (checkpoint_id, session_id, checkpoint_index, window_start_ms, due_at_ms, status, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, 'OPEN', ?)
                    """,
                    (f"COL_CHK_{sid}_DUP", sid, t0, t0 + hour_ms, t0),
                )

        # End session prevents further checkpoint creation
        handler = _ApiHandler(self.db)
        self.assertTrue(
            college_attendance_api.dispatch(
                handler,
                "POST",
                "/api/prebooking/college/session/end",
                {},
                {"account_id": self.account, "session_id": sid, "now_ms": due1 + 20 * 60_000},
            )
        )
        self.assertEqual(handler.status, 200)
        self.assertFalse(handler.payload["active"])
        post_end = self.college.get_session_status(
            account_id=self.account, session_id=sid, now_ms=due1 + 5 * hour_ms
        )
        self.assertEqual(len(post_end["checkpoints"]), 3)
        self.assertTrue(all(c["points_awarded"] == 0 for c in post_end["checkpoints"]))

    def test_r3_gym_heart_marketplace_purchase_receipt_reset_and_points_invariance(self):
        # 600 pts = 4 coins (enough for 1 heart @ 3 coins, leaving 1 coin -> insufficient for 2nd)
        self._seed_positive_points(600, "ev_r3_pts_600")
        handler = _ApiHandler(self.db)

        # Atomic 3-coin purchase via API dispatcher
        self.assertTrue(
            marketplace_api.dispatch(
                handler,
                "POST",
                "/api/marketplace/purchase",
                {},
                {
                    "account_id": self.account,
                    "product_id": "mkt_gym_heart_1",
                    "idempotency_key": "r3_accept_idem_1",
                },
            )
        )
        self.assertEqual(handler.status, 200)
        res = handler.response_json
        self.assertTrue(res["success"])
        self.assertEqual(res["wallet"]["available_coins"], 1)
        self.assertEqual(res["wallet"]["current_eligible_points_balance"], 600)

        # Verify complete receipt contract
        receipt = res["receipt"]
        for key in (
            "purchase_id",
            "product_id",
            "product_name",
            "price_coins_paid",
            "coin_delta",
            "coins",
            "tx_id",
            "idempotency_key",
            "status",
            "activation_mode",
            "gym_hearts_granted",
            "purchased_at",
            "balance_after",
        ):
            self.assertIn(key, receipt)
        self.assertEqual(receipt["product_id"], "mkt_gym_heart_1")
        self.assertEqual(receipt["price_coins_paid"], 3)
        self.assertEqual(receipt["coin_delta"], -3)
        self.assertEqual(receipt["coins"], -3)
        self.assertEqual(receipt["status"], "PURCHASED")
        self.assertEqual(receipt["activation_mode"], "IMMEDIATE_INVENTORY")
        self.assertEqual(receipt["gym_hearts_granted"], 1)
        self.assertEqual(receipt["idempotency_key"], "r3_accept_idem_1")
        for bal_key in (
            "weekly_included_hearts",
            "used_weekly_hearts",
            "remaining_weekly_hearts",
            "available_purchased_hearts",
            "lifetime_purchased_hearts",
            "lifetime_purchased_hearts_consumed",
            "total_available_hearts",
        ):
            self.assertIn(bal_key, receipt["balance_after"])
        self.assertEqual(receipt["balance_after"]["total_available_hearts"], 4)

        # Idempotent replay with same idempotency_key
        self.assertTrue(
            marketplace_api.dispatch(
                handler,
                "POST",
                "/api/marketplace/purchase",
                {},
                {
                    "account_id": self.account,
                    "product_id": "mkt_gym_heart_1",
                    "idempotency_key": "r3_accept_idem_1",
                },
            )
        )
        self.assertEqual(handler.status, 200)
        replay_json = handler.response_json
        self.assertTrue(replay_json.get("idempotent_replay"))
        self.assertEqual(replay_json["purchase"]["purchase_id"], res["purchase"]["purchase_id"])
        self.assertEqual(replay_json["wallet"]["available_coins"], 1)
        self.assertEqual(replay_json["gym_hearts"]["lifetime_purchased_hearts"], 1)

        # Insufficient coins (1 < 3) rejected with HTTP 400
        self.assertTrue(
            marketplace_api.dispatch(
                handler,
                "POST",
                "/api/marketplace/purchase",
                {},
                {
                    "account_id": self.account,
                    "product_id": "mkt_gym_heart_1",
                    "idempotency_key": "r3_accept_idem_2",
                },
            )
        )
        self.assertEqual(handler.status, 400)
        fail_json = handler.response_json
        self.assertFalse(fail_json["success"])
        self.assertEqual(fail_json["code"], "INSUFFICIENT_COINS")
        self.assertEqual(self.mkt.get_gym_heart_inventory(self.account)["lifetime_purchased_hearts"], 1)

        # Points ledger (score_events) untouched & strictly non-negative
        events = self.db.get_score_events("2026-12-17", is_dev_mode=False)
        self.assertEqual(len(events), 1)
        self.assertTrue(all(int(e["points"]) >= 0 for e in events))

        # Weekly-first consumption, then purchased heart survives Monday 00:00 reset
        t_fri = datetime(2026, 12, 18, 18, 0, tzinfo=IST)
        with self.db._connect() as conn:
            sources = [
                GymModeEngine.consume_one_heart(conn, self.account, reference_id=f"r3_use_{i}", now_iso=t_fri.isoformat())["heart_source"]
                for i in range(3)
            ]
        self.assertEqual(sources, ["WEEKLY_INCLUDED", "WEEKLY_INCLUDED", "WEEKLY_INCLUDED"])
        pre_reset = self.gym.state(self.account, dt=t_fri)
        self.assertEqual(pre_reset["remaining_weekly_hearts"], 0)
        self.assertEqual(pre_reset["available_purchased_hearts"], 1)
        self.assertEqual(pre_reset["total_available_hearts"], 1)

        t_mon = datetime(2026, 12, 21, 0, 1, tzinfo=IST)
        post_reset = self.gym.state(self.account, dt=t_mon)
        self.assertEqual(post_reset["weekly_included_hearts"], 3)
        self.assertEqual(post_reset["used_weekly_hearts"], 0)
        self.assertEqual(post_reset["available_purchased_hearts"], 1)
        self.assertEqual(post_reset["total_available_hearts"], 4)

    def test_r4_streak_bonus_rejected_while_historical_records_remain_readable(self):
        # Seed legacy historical STREAK_BONUS record
        self._seed_positive_points(
            150,
            "ev_legacy_streak_2026_11_01",
            event_type=ScoreEventType.STREAK_BONUS.value,
            date="2026-11-01",
        )

        # New STREAK_BONUS award is rejected
        award = self.scoring.record_score_event(
            date="2026-12-17",
            event_type=ScoreEventType.STREAK_BONUS.value,
            points=10,
            device_id="windows_pc",
            description="Should be rejected under R4",
        )
        self.assertFalse(award["awarded"])
        self.assertEqual(award["points"], 0)
        self.assertEqual(self.db.get_score_events("2026-12-17", is_dev_mode=False), [])

        # "7_DAY_STREAK" absent from analytics achievements
        analytics = self.scoring.get_analytics_and_reports("2026-12-17")
        self.assertNotIn("7_DAY_STREAK", {a["code"] for a in analytics["achievements"]})

        # Legacy historical STREAK_BONUS row remains readable in audit & wallet queries
        hist_events = self.db.get_score_events("2026-11-01", is_dev_mode=False)
        self.assertEqual(len(hist_events), 1)
        self.assertEqual(hist_events[0]["event_type"], "STREAK_BONUS")
        self.assertEqual(int(hist_events[0]["points"]), 150)
        self.assertEqual(self.mkt.get_coin_wallet(self.account)["current_eligible_points_balance"], 150)


if __name__ == "__main__":
    unittest.main()
