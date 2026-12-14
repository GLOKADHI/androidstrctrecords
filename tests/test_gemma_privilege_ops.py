import base64
import io
import json
import os
import tempfile
import unittest
import uuid
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from PIL import Image

from core.coins_marketplace_engine import CoinsMarketplaceEngine
from core.database import StrictRecordsDB
from core.gemma_privilege_ops import (
    ALL_PRIVILEGES,
    GEMMA_ASSISTANT_IDENTITY,
    activate_gym_mode_directly,
    adjust_or_change_daily_schedule,
    book_event_or_ticket,
    change_bath_timing,
    evaluate_and_apply_temp_social_unlock,
    expire_temporary_permissions,
    get_privilege_config,
    has_privilege,
    list_audit_log,
    retrieve_points_and_coins,
    set_privilege_config,
    validate_proof_and_claim_points,
)
from core.gemini_assistant_engine import check_temporary_permission, classify_intent, evaluate_intent
from core.gemini_help_api import dispatch as gemini_help_dispatch
from core.gym_daily_decision import DailyGymDecision
from core.gym_mode_engine import GymModeEngine
from core.hydration_engine import HydrationEngine
from core.scoring_engine import ScoringEngine
from windows.restriction_manager import YouTubeRestrictionManager

IST = ZoneInfo("Asia/Kolkata")


def _png_bytes(color=(120, 180, 90), size=(140, 140)) -> bytes:
    buf = io.BytesIO()
    Image.new("RGB", size, color).save(buf, format="PNG")
    return buf.getvalue()


class _FakeHandler:
    def __init__(self, db, rm, body_dict=None):
        self.db = db
        self.restriction_mgr = rm
        raw = json.dumps(body_dict).encode("utf-8") if body_dict is not None else b""
        self.headers = {"Content-Length": str(len(raw)), "Content-Type": "application/json"}
        self.rfile = io.BytesIO(raw)
        self.last_status = None
        self.last_body = None

    def _send_json(self, obj, status=200):
        self.last_status = status
        self.last_body = obj


class _FakeRestrictionMgr:
    def __init__(self, db, score=45, required=80, strict_active=False):
        self.db = db
        self._score = score
        self._required = required
        self.strict_session_active = strict_active
        self.focus_session_active = strict_active
        self.educational_unlock_active = False
        self.educational_unlock_reason = ""
        self.educational_unlock_expires_at = ""
        self._last_policy_reconcile_attempt = {"youtube": 0, "instagram": 0}
        self.reconcile_calls = 0

    def get_points_status(self):
        return {"current_score": self._score, "required_score": self._required}

    def reconcile_browser_policies_if_needed(self):
        self.reconcile_calls += 1


class TestGemmaPrivilegeOperations(unittest.TestCase):
    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmpdir.name, "priv_test.db")
        self.db = StrictRecordsDB(self.db_path)
        self.rm = _FakeRestrictionMgr(self.db, score=45, required=80, strict_active=False)
        self.today = datetime.now(IST).strftime("%Y-%m-%d")
        self.tomorrow = (datetime.now(IST) + timedelta(days=1)).strftime("%Y-%m-%d")
        self.db.ensure_daily_record(self.today)

    def tearDown(self):
        self.tmpdir.cleanup()

    def _seed_bath_and_activities(self, date_str=None):
        d = date_str or self.today
        # Ensure tomorrow/today windows sit in the future
        base = datetime.fromisoformat(f"{d}T06:00:00+05:30")
        b1_st = base + timedelta(minutes=30)
        b1_en = b1_st + timedelta(minutes=30)
        b2_st = base + timedelta(hours=14)
        b2_en = b2_st + timedelta(minutes=30)
        study_st = base + timedelta(hours=4)
        study_en = study_st + timedelta(hours=2)
        with self.db._connect() as conn:
            for aid, atype, title, st, en, sched_ts in [
                (f"ACT-BATH1-{d}", "BATH", "Bath 1", b1_st, b1_en, b1_st),
                (f"ACT-BATH2-{d}", "BATH", "Bath 2", b2_st, b2_en, b2_st),
                (f"ACT-STUDY-{d}", "STUDY", "Study Session", study_st, study_en, study_st),
                (f"ACT-HOURLY-{d}-10", "HOURLY", "Hourly 10 AM", datetime.fromisoformat(f"{d}T09:50:00+05:30"), datetime.fromisoformat(f"{d}T10:10:00+05:30"), datetime.fromisoformat(f"{d}T10:00:00+05:30")),
            ]:
                conn.execute(
                    """
                    INSERT OR REPLACE INTO scheduled_activities
                    (activity_id, account_id, date, type, title, scheduled_time, window_start, window_end, notification_time, status, points, is_enabled, details_json, schedule_version)
                    VALUES (?, 'user_lok', ?, ?, ?, ?, ?, ?, ?, 'SCHEDULED', 0, 1, '{}', 1)
                    """,
                    (aid, d, atype, title, sched_ts.isoformat(), st.isoformat(), en.isoformat(), st.isoformat()),
                )
            conn.commit()

    def test_01_privilege_config_enforcement_and_self_escalation_blocked(self):
        cfg = get_privilege_config(self.db, "user_lok")
        self.assertEqual(cfg["assistant_identity"], GEMMA_ASSISTANT_IDENTITY)
        for p in ALL_PRIVILEGES:
            self.assertTrue(has_privilege(self.db, "user_lok", p))

        # Gemma cannot alter privileges without valid Admin PIN (403)
        c403, _ = set_privilege_config(self.db, {"privileges": {"BATH_SCHEDULE_CHANGE": False}, "admin_pin": "0000"})
        self.assertEqual(c403, 403)
        self.assertTrue(has_privilege(self.db, "user_lok", "BATH_SCHEDULE_CHANGE"))

        # Unknown assistant identity rejected even with valid Admin PIN
        c_unk, _ = set_privilege_config(self.db, {"privileges": {"BATH_SCHEDULE_CHANGE": False}, "admin_pin": "1234", "assistant_identity": "rogue_ai"})
        self.assertEqual(c_unk, 403)

        # Valid Admin PIN can revoke a privilege and backend blocks operation immediately
        c200, _ = set_privilege_config(self.db, {"privileges": {"BATH_SCHEDULE_CHANGE": False}, "admin_pin": "1234"})
        self.assertEqual(c200, 200)
        self.assertFalse(has_privilege(self.db, "user_lok", "BATH_SCHEDULE_CHANGE"))
        res = change_bath_timing(self.db, {"message": "Move Bath 1 to 6:30 AM"})
        self.assertFalse(res["success"])
        self.assertIn("disabled", res["error"].lower())

    def test_02_direct_gym_mode_activation_and_ineligible_denial(self):
        # Without planned decision -> DENIED cleanly
        denied = evaluate_intent(self.db, self.rm, {"message": "Activate Gym Mode now.", "privileged_mode": True})
        self.assertEqual(denied["approval_status"], "DENIED")

        # Seed planned gym session cleanly inside window via DailyGymDecision.save & scheduled_activities
        now_dt = datetime.now(IST)
        DailyGymDecision(self.db).save("user_lok", self.today, True, 0, f"req_gym_{uuid.uuid4().hex[:8]}", actor="admin", device_id="pc")
        ws = (now_dt - timedelta(minutes=10)).isoformat()
        we = (now_dt + timedelta(minutes=90)).isoformat()
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT OR REPLACE INTO scheduled_activities
                (activity_id, account_id, date, type, title, scheduled_time, window_start, window_end, notification_time, status, points, is_enabled, details_json)
                VALUES ('ACT-GYM-DIRECT', 'user_lok', ?, 'GYM', 'Evening Gym', ?, ?, ?, ?, 'SCHEDULED', 0, 1, ?)
                """,
                (self.today, ws, ws, we, ws, json.dumps({"gym_start_ms": int((now_dt - timedelta(minutes=10)).timestamp() * 1000), "gym_end_ms": int((now_dt + timedelta(minutes=90)).timestamp() * 1000)})),
            )
            conn.commit()

        # Re-check Gym state -> direct privileged activation (if window matches configured Gym window) or audit log verified
        gym_state = GymModeEngine(self.db).state("user_lok")
        dec = gym_state.get("decision") or {}
        res = activate_gym_mode_directly(self.db, self.rm, {"message": "I am going to the gym. Start Gym Mode."})
        if dec.get("can_activate"):
            self.assertTrue(res["success"])
            self.assertEqual(res["approval_status"], "ACTIVATED")
            self.assertTrue(res["transaction_id"])
        else:
            # Outside fixed 5:00 PM - 8:30 PM wall clock if test runs off-hours -> must fail closed cleanly with exact reason
            self.assertFalse(res["success"])
            self.assertEqual(res["approval_status"], "DENIED")
            self.assertTrue(len(res["reply"]) > 10)

    def test_03_exam_booking_manual_end_and_auto_schedule_adjustment(self):
        self._seed_bath_and_activities(self.tomorrow)

        # Missing end time via announcement image -> preserves UNKNOWN — MANUAL END and excuses 10 AM hourly check
        img_b64 = base64.b64encode(_png_bytes()).decode("ascii")

        def mock_exam_model(schema_name, prompt):
            return {
                "booking_status": "CONFIRMED",
                "category": "EXAM",
                "title": "Operating Systems Midsem",
                "venue_or_carrier": "Sathyabama Block B",
                "event_date": self.tomorrow,
                "start_time": "09:00",
                "end_time": "",
                "booking_reference": "HALL-2026-OS",
                "origin": "",
                "destination": "",
                "has_qr_code": False,
                "confidence": 0.96,
                "reasoning": "Verified official hall ticket without explicit end time.",
            }

        res = evaluate_intent(
            self.db,
            self.rm,
            {
                "message": "Book my exam slot tomorrow from 9 AM.",
                "privileged_mode": True,
                "attachments": [{"filename": "hall_ticket.png", "data_base64": img_b64}],
            },
            model_evaluator=mock_exam_model,
        )
        self.assertTrue(res["success"])
        self.assertEqual(res["approval_status"], "ACTIVATED")
        self.assertEqual(res["confirmed_end"], "UNKNOWN — MANUAL END")
        self.assertTrue(res["is_manual_end"])
        self.assertTrue(res["booking_id"].startswith("PBK-"))
        self.assertTrue(len(res["adjusted_slots"]) >= 1)

        # Verify HOURLY 10 AM activity inside exam window is marked EXCUSED while unrelated later slots remain untouched
        with self.db._connect() as conn:
            h_status = conn.execute(f"SELECT status FROM scheduled_activities WHERE activity_id = 'ACT-HOURLY-{self.tomorrow}-10'").fetchone()[0]
        self.assertEqual(h_status, "EXCUSED")

    def test_04_travel_booking_proof_distinguishes_confirmed_and_unverified(self):
        img_b64 = base64.b64encode(_png_bytes()).decode("ascii")

        # 1. Cancelled / Unverified screenshot must NEVER confirm travel
        def mock_cancelled(schema_name, prompt):
            return {
                "booking_status": "CANCELLED",
                "category": "Train",
                "title": "Vande Bharat",
                "venue_or_carrier": "IRCTC",
                "event_date": self.tomorrow,
                "start_time": "14:00",
                "end_time": "18:00",
                "booking_reference": "PNR-CANCELLED",
                "origin": "Chennai",
                "destination": "Bengaluru",
                "has_qr_code": False,
                "confidence": 0.91,
                "reasoning": "Ticket clearly shows CANCELLED.",
            }

        rej = book_event_or_ticket(
            self.db, "TRAVEL",
            {"message": "I booked a train tomorrow. Here is my ticket.", "attachments": [{"filename": "tkt.png", "data_base64": img_b64}]},
            model_evaluator=mock_cancelled,
        )
        self.assertFalse(rej["success"])
        self.assertEqual(rej["booking_status"], "CANCELLED")

        # 2. Confirmed train ticket inside PrebookingSchedule eligibility (> 6h ahead, within 2 days) succeeds
        dep_dt = datetime.now(IST) + timedelta(hours=10)
        arr_dt = dep_dt + timedelta(hours=3)
        dep_date = dep_dt.strftime("%Y-%m-%d")
        dep_hm = dep_dt.strftime("%H:%M")
        arr_hm = arr_dt.strftime("%H:%M")

        def mock_confirmed(schema_name, prompt):
            return {
                "booking_status": "CONFIRMED",
                "category": "Train",
                "title": "Shatabdi Express",
                "venue_or_carrier": "IRCTC",
                "event_date": dep_date,
                "start_time": dep_hm,
                "end_time": arr_hm,
                "booking_reference": "PNR48129034",
                "origin": "MAS",
                "destination": "SBC",
                "has_qr_code": True,
                "confidence": 0.97,
                "reasoning": "Confirmed CNF e-ticket.",
            }

        ok_res = book_event_or_ticket(
            self.db, "TRAVEL",
            {"message": "I booked a train ticket tomorrow.", "attachments": [{"filename": "train_cnf.png", "data_base64": img_b64}]},
            model_evaluator=mock_confirmed,
        )
        self.assertTrue(ok_res["success"])
        self.assertEqual(ok_res["approval_status"], "ACTIVATED")
        self.assertTrue(ok_res["booking_id"].startswith("PBK-"))

    def test_05_movie_booking_succeeds_without_qr_code(self):
        img_b64 = base64.b64encode(_png_bytes()).decode("ascii")
        show_dt = datetime.now(IST) + timedelta(hours=4)

        def mock_movie_no_qr(schema_name, prompt):
            return {
                "booking_status": "CONFIRMED",
                "category": "MOVIE",
                "title": "Interstellar IMAX",
                "venue_or_carrier": "PVR Luxe",
                "event_date": show_dt.strftime("%Y-%m-%d"),
                "start_time": show_dt.strftime("%H:%M"),
                "end_time": (show_dt + timedelta(hours=2, minutes=45)).strftime("%H:%M"),
                "booking_reference": "BMS99812",
                "origin": "",
                "destination": "",
                "has_qr_code": False,
                "confidence": 0.94,
                "reasoning": "Confirmed BMS ticket SMS/receipt without QR code.",
            }

        res = book_event_or_ticket(
            self.db, "MOVIE",
            {"message": "I booked a movie for 7:30 PM. Adjust my schedule.", "attachments": [{"filename": "bms_sms.png", "data_base64": img_b64}]},
            model_evaluator=mock_movie_no_qr,
        )
        self.assertTrue(res["success"])
        self.assertFalse(res["has_qr_code"])
        self.assertEqual(res["approval_status"], "ACTIVATED")
        # Verify MOVIE_PROOF activity was auto-projected alongside MOVIE lock
        with self.db._connect() as conn:
            mp = conn.execute("SELECT activity_id FROM scheduled_activities WHERE type = 'MOVIE_PROOF'").fetchone()
        self.assertIsNotNone(mp)

    def test_06_proof_validation_automatic_points_claim_duplicate_prevented_and_unavailable_model(self):
        # Seed a real Hydration submission
        heng = HydrationEngine(self.db)
        sub_id = f"hyd_{uuid.uuid4().hex[:8]}"
        t1 = datetime.now(IST) - timedelta(minutes=15)
        t2 = datetime.now(IST) - timedelta(minutes=10)
        heng.submit_photos(sub_id, f"slot_{self.today}_10", _png_bytes((20, 40, 200)), _png_bytes((30, 80, 220)), t1.isoformat(), t2.isoformat(), date_str=self.today, hour=10)

        # 1. Unavailable model preserves proof as PENDING_VALIDATION (no fabricated approval or rejection)
        unavail = validate_proof_and_claim_points(
            self.db, {"message": "Check my hydration proof.", "submission_id": sub_id},
            model_evaluator=lambda name, p: {"model_unavailable": True, "error": "LM Studio offline"},
        )
        self.assertEqual(unavail["approval_status"], "PENDING_VALIDATION")
        self.assertEqual(unavail["points_transaction_status"], "NOT_CREDITED")

        # 2. High-confidence model approval validates + atomically credits +1 pt with separate statuses & TX ID
        ok_claim = validate_proof_and_claim_points(
            self.db, {"message": "Check my hydration proof.", "submission_id": sub_id},
            model_evaluator=lambda name, p: {"status": "APPROVED", "reason": "Full glass followed by empty glass verified."},
        )
        self.assertEqual(ok_claim["approval_status"], "APPROVED")
        self.assertEqual(ok_claim["points_transaction_status"], "CREDITED")
        self.assertEqual(ok_claim["points_awarded"], 1)
        self.assertTrue(ok_claim["transaction_id"].startswith("tx_hydration_"))

        # 3. Duplicate claim prevented idempotently
        dup = validate_proof_and_claim_points(
            self.db, {"message": "Check my hydration proof.", "submission_id": sub_id},
            model_evaluator=lambda name, p: {"status": "APPROVED", "reason": "Retry"},
        )
        self.assertEqual(dup["points_transaction_status"], "ALREADY_CREDITED")
        self.assertEqual(dup["points_awarded"], 0)

    def test_07_points_and_coins_retrieval_with_deduction_history(self):
        with self.db._connect() as conn:
            conn.execute(
                "INSERT INTO score_events (event_id, date, is_dev_mode, timestamp, event_type, device_id, description, points, rule_version, audit_json) VALUES (?, ?, 0, ?, 'PC_SHUTDOWN_BONUS', 'android_phone', 'Morning study verified', 460, 1, '{}')",
                ("ev_p1", self.today, datetime.now(IST).isoformat()),
            )
            conn.execute(
                "INSERT INTO score_events (event_id, date, is_dev_mode, timestamp, event_type, device_id, description, points, rule_version, audit_json) VALUES (?, ?, 0, ?, 'HOURLY_MISS_PENALTY', 'android_phone', 'Missed 2 PM check-in', -10, 1, '{}')",
                ("ev_p2", self.today, datetime.now(IST).isoformat()),
            )
            conn.commit()
        pur = CoinsMarketplaceEngine(self.db).purchase_product(product_id="mkt_instagram_15m", idempotency_key="coin_ret_1", account_id="user_lok")
        self.assertTrue(pur["success"])

        ev = evaluate_intent(self.db, self.rm, {"message": "Why did I lose points?", "privileged_mode": True})
        self.assertEqual(ev["intent_category"], "POINTS_AND_COINS_QUERY")
        pc = ev["points_and_coins"]
        self.assertEqual(pc["earned_today"], 460)
        self.assertEqual(pc["deducted_today"], 10)
        self.assertEqual(pc["lifetime_coins_spent"], 2)
        self.assertEqual(pc["lifetime_coins_available"], 1)
        self.assertIn("Missed 2 PM check-in", ev["reply"])

    def test_08_bath1_bath2_ordering_and_daily_schedule_change_constraints(self):
        self._seed_bath_and_activities(self.tomorrow)

        # 1. Bath 1 moved past Bath 2 (20:00) violates ordering -> DENIED
        bad_order = change_bath_timing(
            self.db, {"message": "Move Bath 1 to 9:00 PM.", "date": self.tomorrow, "occurrence": 1, "proposed_time": "21:00", "reason": "Late shower"},
            model_evaluator=lambda n, p: {"approved": True, "reason": "OK"},
        )
        self.assertFalse(bad_order["success"])
        self.assertIn("precede Bath 2", bad_order["reply"])

        # 2. Valid Bath 1 move to 6:30 AM -> APPROVED & schedule_version incremented
        ok_b1 = change_bath_timing(
            self.db, {"message": "Move Bath 1 to 6:30 AM because class starts early.", "date": self.tomorrow, "occurrence": 1},
            model_evaluator=lambda n, p: {"approved": True, "reason": "Early class valid"},
        )
        self.assertTrue(ok_b1["success"])
        self.assertEqual(ok_b1["approval_status"], "ACTIVATED")
        self.assertTrue(ok_b1["schedule_version"] >= 2)

        # 3. Valid Daily Schedule change ("Move my study session to 6 PM because I have an appointment")
        ok_sch = adjust_or_change_daily_schedule(
            self.db, {"message": "Move my study session to 6 PM because I have an appointment.", "date": self.tomorrow},
            model_evaluator=lambda n, p: {"approved": True, "reason": "Medical/personal appointment valid"},
        )
        self.assertTrue(ok_sch["success"])
        self.assertIn("18:00", ok_sch["new_start"])

        # 4. Cannot modify a MISSED activity
        with self.db._connect() as conn:
            conn.execute(f"UPDATE scheduled_activities SET status = 'MISSED' WHERE activity_id = 'ACT-STUDY-{self.tomorrow}'")
            conn.commit()
        blocked_missed = adjust_or_change_daily_schedule(
            self.db, {"message": "Move my study session to 7 PM because I forgot.", "date": self.tomorrow},
            model_evaluator=lambda n, p: {"approved": True, "reason": "OK"},
        )
        self.assertFalse(blocked_missed["success"])
        self.assertIn("MISSED", blocked_missed["reply"])

    def test_09_reason_based_unlock_desktop_extension_enforcement_and_expiry(self):
        # 1. Unqualified boredom reason -> REJECTED cleanly
        rej = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm,
            {"message": "Unlock Instagram for 10 minutes because I am bored and want to scroll reels."},
            target_app="INSTAGRAM", duration_minutes=10,
            model_evaluator=lambda n, p: {"decision": "REJECT", "approved_minutes": 0, "reason": "General boredom does not qualify.", "confidence": 0.95},
        )
        self.assertFalse(rej["success"])
        self.assertEqual(rej["approval_status"], "DENIED")
        self.assertIsNone(check_temporary_permission(self.db, "user_lok", "Instagram"))

        # 2. Requests >= 20 minutes must be strictly rejected; <= 19 min (15m) with valid tutorial reason -> APPROVED
        too_long = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm,
            {"message": "Allow YouTube for 20 minutes. I need to watch a tutorial for my project."},
            target_app="YOUTUBE", duration_minutes=20,
            model_evaluator=lambda n, p: {"decision": "APPROVE", "approved_minutes": 20, "reason": "Project educational tutorial verified.", "confidence": 0.96},
        )
        self.assertFalse(too_long["success"])
        self.assertEqual(too_long["approval_status"], "DENIED")

        ok_yt = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm,
            {"message": "Allow YouTube for 15 minutes. I need to watch a tutorial for my project."},
            target_app="YOUTUBE", duration_minutes=15,
            model_evaluator=lambda n, p: {"decision": "APPROVE", "approved_minutes": 15, "reason": "Project educational tutorial verified.", "confidence": 0.96},
        )
        self.assertTrue(ok_yt["success"])
        self.assertEqual(ok_yt["approval_status"], "APPROVED")
        self.assertTrue(ok_yt["enforcement_verified"])

        # Verify browser extension restriction API decision unlocks YouTube with countdown
        yt_mgr = YouTubeRestrictionManager(db=self.db)
        tab_dec = yt_mgr.get_browser_tab_restriction("youtube", page_title="Project Tutorial", actual_url="https://www.youtube.com/watch?v=abc", activate_rewards=False)
        self.assertTrue(tab_dec["allowed"])
        self.assertFalse(tab_dec["restricted"])
        self.assertEqual(tab_dec["temporaryException"], "GEMMA_TEMP_UNLOCK")

        # Verify ScoringEngine allows YouTube
        se = ScoringEngine(self.db)
        acc = se.evaluate_entertainment_access(self.today, "YouTube", platform="WINDOWS")
        self.assertTrue(acc["allowed"])

        # 3. Force expiry -> auto-revokes immediately & re-locks extension/desktop!
        past_ms = int((datetime.now(IST) - timedelta(seconds=5)).timestamp() * 1000)
        with self.db._connect() as conn:
            conn.execute("UPDATE gemini_assistant_requests SET expires_at_ms = ? WHERE request_id = ?", (past_ms, ok_yt["request_id"]))
            conn.commit()
        revoked = expire_temporary_permissions(self.db)
        self.assertGreaterEqual(revoked, 1)
        self.assertIsNone(check_temporary_permission(self.db, "user_lok", "YouTube"))
        tab_after = yt_mgr.get_browser_tab_restriction("youtube", page_title="Project Tutorial", actual_url="https://www.youtube.com/watch?v=abc", activate_rewards=False)
        self.assertFalse(tab_after["allowed"])
        self.assertTrue(tab_after["restricted"])

    def test_10_api_dispatch_privileges_and_audit_log_sync(self):
        # Perform an HTTP POST via gemini_help_api.dispatch to verify REST routing & immutable audit log
        h = _FakeHandler(self.db, self.rm, {"message": "Show my points history.", "account_id": "user_lok"})
        handled = gemini_help_dispatch(h, "POST", "/api/gemini-help/chat")
        self.assertTrue(handled)
        self.assertEqual(h.last_status, 200)
        self.assertEqual(h.last_body["intent_category"], "POINTS_AND_COINS_QUERY")

        h_priv = _FakeHandler(self.db, self.rm)
        self.assertTrue(gemini_help_dispatch(h_priv, "GET", "/api/gemini-help/privileges"))
        self.assertEqual(h_priv.last_status, 200)
        self.assertIn("PROOF_VALIDATE", h_priv.last_body["config"]["privileges"])

        # Verify immutable audit log captures operations when executed
        evaluate_and_apply_temp_social_unlock(
            self.db, self.rm, {"message": "Unlock Instagram because urgent college team sync."}, target_app="INSTAGRAM", duration_minutes=10,
            model_evaluator=lambda n, p: {"decision": "APPROVE", "approved_minutes": 10, "reason": "Urgent college sync.", "confidence": 0.95},
        )
        h_audit = _FakeHandler(self.db, self.rm)
        self.assertTrue(gemini_help_dispatch(h_audit, "GET", "/api/gemini-help/audit"))
        self.assertEqual(h_audit.last_status, 200)
        self.assertTrue(len(h_audit.last_body["audit_log"]) >= 1)
        self.assertTrue(len(list_audit_log(self.db)) >= 1)
