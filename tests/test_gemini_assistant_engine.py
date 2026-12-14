import json
import os
import tempfile
import unittest
import uuid
from datetime import datetime
from zoneinfo import ZoneInfo

from core.coins_marketplace_engine import CoinsMarketplaceEngine
from core.database import StrictRecordsDB
from core.gemini_assistant_engine import (
    cancel_action,
    check_temporary_permission,
    classify_intent,
    decide_permission_request,
    evaluate_intent,
    execute_action,
    list_requests,
)
from core.gym_daily_decision import DailyGymDecision
from core.gym_mode_engine import GymModeEngine

IST = ZoneInfo("Asia/Kolkata")


class DummyRestrictionManager:
    def __init__(self, score: int = 40, required: int = 80, strict_active: bool = False):
        self._score = score
        self._required = required
        self.strict_session_active = strict_active
        self.focus_session_active = strict_active
        self.educational_unlock_active = False
        self.educational_unlock_reason = ""
        self.educational_unlock_expires_at = ""
        self._last_policy_reconcile_attempt = {"youtube": 0}

    def get_points_status(self):
        return {"current_score": self._score, "required_score": self._required}

    def reconcile_browser_policies_if_needed(self):
        pass


class TestGeminiAssistantEngine(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmpdir.name, "test_assistant.db")
        self.db = StrictRecordsDB(self.db_path)
        self.rm = DummyRestrictionManager(score=45, required=80, strict_active=False)

    def tearDown(self):
        self.tmpdir.cleanup()

    def _credit_eligible_points(self, points: int):
        now_dt = datetime.now(IST)
        date_str = now_dt.strftime("%Y-%m-%d")
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO score_events
                (event_id, date, is_dev_mode, timestamp, event_type, device_id, description, points, rule_version, audit_json)
                VALUES (?, ?, 0, ?, 'PC_SHUTDOWN_BONUS', 'android_phone', 'Test bonus', ?, 1, '{}')
                """,
                (f"ev_{uuid.uuid4().hex[:10]}", date_str, now_dt.isoformat(), points),
            )
            conn.commit()

    def test_01_intent_classification_covers_all_10_categories_and_ambiguity(self):
        self.assertEqual(classify_intent("I want to activate Gym Mode now")["intent_category"], "GYM_MODE_REQUEST")
        self.assertEqual(classify_intent("Can I get permission to play music for 30 minutes?")["intent_category"], "MUSIC_PLAYBACK_REQUEST")
        self.assertEqual(classify_intent("Please unlock Instagram")["intent_category"], "INSTAGRAM_UNLOCK_REQUEST")
        self.assertEqual(classify_intent("Can I watch YouTube?")["intent_category"], "YOUTUBE_UNLOCK_REQUEST")
        self.assertEqual(classify_intent("I have enough Coins. Buy a 15-minute YouTube package.")["intent_category"], "MARKETPLACE_PACKAGE_PURCHASE")
        self.assertEqual(classify_intent("I need Instagram for an urgent message")["intent_category"], "TEMPORARY_PERMISSION_REQUEST")
        self.assertEqual(classify_intent("Please request temporary music access")["intent_category"], "TEMPORARY_PERMISSION_REQUEST")
        self.assertEqual(classify_intent("What happened to my Instagram request?")["intent_category"], "UNLOCK_STATUS_QUERY")
        self.assertEqual(classify_intent("Why is my YouTube still locked?")["intent_category"], "ELIGIBILITY_QUERY")
        self.assertEqual(classify_intent("How many Coins do I have?")["intent_category"], "POINTS_AND_COINS_QUERY")
        self.assertEqual(classify_intent("Why was my proof rejected?")["intent_category"], "GENERAL_HELP")

        ambig = classify_intent("unlock something")
        self.assertTrue(ambig["needs_clarification"])

    def test_02_instagram_marketplace_purchase_first_use_idempotency_and_cancel(self):
        self._credit_eligible_points(450)  # 450 / 150 = 3 Coins
        ev = evaluate_intent(self.db, self.rm, {"message": "I want to unlock Instagram for 15 minutes", "user_id": "u1"})
        card = ev["action_card"]
        self.assertIsNotNone(card)
        self.assertEqual(card["policy_result"], "ELIGIBLE")
        buy_action = next(a for a in card["actions"] if a["action_type"] == "MARKETPLACE_PURCHASE")

        # Must refuse execution without explicit confirmation
        unconfirmed = execute_action(
            self.db, self.rm,
            {"confirmed": False, "request_id": ev["request_id"], "action_type": "MARKETPLACE_PURCHASE", "action_payload": buy_action["payload"]},
        )
        self.assertFalse(unconfirmed["success"])

        # Confirmed execution debits Coins once & creates ACTIVATION_PENDING first-use pass
        idem = "idem_ig_test_1"
        ok_res = execute_action(
            self.db, self.rm,
            {
                "confirmed": True,
                "request_id": ev["request_id"],
                "action_type": "MARKETPLACE_PURCHASE",
                "idempotency_key": idem,
                "action_payload": buy_action["payload"],
                "user_id": "u1",
                "device_id": "android_test",
            },
        )
        self.assertTrue(ok_res["success"])
        self.assertEqual(ok_res["approval_status"], "PURCHASE_SUCCESSFUL")
        self.assertEqual(ok_res["wallet"]["available_coins"], 1)  # 3 - 2 = 1 Coin
        self.assertEqual(ok_res["purchase"]["status"], "ACTIVATION_PENDING")
        self.assertTrue(ok_res["transaction_id"].startswith("coin_tx_"))
        self.assertEqual(self.rm.get_points_status()["current_score"], 45)  # Score untouched

        # Duplicate replay returns idempotent result without second debit
        replay = execute_action(
            self.db, self.rm,
            {
                "confirmed": True,
                "request_id": ev["request_id"],
                "action_type": "MARKETPLACE_PURCHASE",
                "idempotency_key": idem,
                "action_payload": buy_action["payload"],
                "user_id": "u1",
            },
        )
        self.assertTrue(replay.get("idempotent_replay"))
        self.assertEqual(CoinsMarketplaceEngine(self.db).get_coin_wallet("u1" if False else "user_lok")["available_coins"], 1)

        # Verify Marketplace first-use access is armed (not yet countdown until foreground use)
        mkt = CoinsMarketplaceEngine(self.db)
        access = mkt.evaluate_app_access(app_name="Instagram", account_id="user_lok", device_id="android_test", activate_on_use=False)
        self.assertTrue(access["allowed"])
        self.assertEqual(access["status"], "ACTIVATION_PENDING")

        # Cancel path on fresh preview request
        ev2 = evaluate_intent(self.db, self.rm, {"message": "Unlock YouTube for 15 minutes", "user_id": "u1"})
        cancelled = cancel_action(self.db, {"request_id": ev2["request_id"]})
        self.assertTrue(cancelled["success"])
        self.assertEqual(cancelled["approval_status"], "CANCELLED")

    def test_03_insufficient_coins_and_music_threshold(self):
        ev = evaluate_intent(self.db, self.rm, {"message": "Buy an Instagram package"})
        self.assertEqual(ev["action_card"]["policy_result"], "NOT_ELIGIBLE")
        self.assertFalse(any(a["action_type"] == "MARKETPLACE_PURCHASE" for a in ev["action_card"]["actions"]))

        music = evaluate_intent(self.db, self.rm, {"message": "Can I play Spotify for 30 minutes?"})
        self.assertEqual(music["action_card"]["card_type"], "MUSIC_PLAYBACK")
        self.assertEqual(music["action_card"]["status_badge"], "Locked")
        self.assertFalse(any(a["action_type"] == "MARKETPLACE_PURCHASE" for a in music["action_card"]["actions"]))

    def test_04_temporary_permission_request_admin_approval_and_strict_session_block(self):
        # 1. Submit request -> AWAITING_APPROVAL (never auto-approved)
        ev = evaluate_intent(self.db, self.rm, {"message": "I need Instagram for an urgent message", "user_id": "u1"})
        perm_act = ev["action_card"]["actions"][0]
        sub = execute_action(
            self.db, self.rm,
            {
                "confirmed": True,
                "request_id": ev["request_id"],
                "action_type": "TEMPORARY_PERMISSION_REQUEST",
                "action_payload": perm_act["payload"],
                "user_id": "u1",
            },
        )
        self.assertTrue(sub["success"])
        self.assertEqual(sub["approval_status"], "AWAITING_APPROVAL")
        self.assertIsNone(check_temporary_permission(self.db, "user_lok", "Instagram"))

        # 2. Invalid admin PIN rejected (403)
        code, _ = decide_permission_request(self.db, self.rm, {"request_id": ev["request_id"], "decision": "APPROVED", "admin_pin": "9999"})
        self.assertEqual(code, 403)

        # 3. Valid admin PIN approves -> temporary permission active across engines
        code_ok, dec = decide_permission_request(self.db, self.rm, {"request_id": ev["request_id"], "decision": "APPROVED", "admin_pin": "1234", "reason": "Verified urgent"})
        self.assertEqual(code_ok, 200)
        self.assertEqual(dec["request"]["approval_status"], "APPROVED")
        self.assertIsNotNone(check_temporary_permission(self.db, "user_lok", "Instagram"))

        # 4. Request History status query finds it cleanly
        hist = list_requests(self.db, account_id="user_lok")
        self.assertTrue(any(r["request_id"] == ev["request_id"] and r["approval_status"] == "APPROVED" for r in hist))
        q = evaluate_intent(self.db, self.rm, {"message": "What happened to my Instagram request?"})
        self.assertEqual(q["approval_status"], "APPROVED")

        # 5. Strict Session FOCUS_ACTIVE blocks unlocks/requests strictly
        self._credit_eligible_points(450)
        strict_rm = DummyRestrictionManager(score=90, required=80, strict_active=True)
        blocked = evaluate_intent(self.db, strict_rm, {"message": "Unlock Instagram for 15 minutes"})
        self.assertEqual(blocked["approval_status"], "DENIED")

    def test_05_gym_mode_activation_only_with_real_confirmation_and_schedule(self):
        # Without planned decision, Gym Mode cannot activate
        ev_no = evaluate_intent(self.db, self.rm, {"message": "I want to activate Gym Mode now"})
        self.assertEqual(ev_no["action_card"]["policy_result"], "NOT_ELIGIBLE")
        self.assertFalse(any(a["action_type"] == "ACTIVATE_GYM_MODE" for a in ev_no["action_card"]["actions"]))
