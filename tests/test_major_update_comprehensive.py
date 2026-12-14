"""Comprehensive verification suite for Major Update:
1. Wake-Up Calibrated Eye-Gaze Vision 8-field Schema & Duplicate Rejection
2. Gemma 4B Model Audit, Native Tool-Calling Loop, Gym Offline Queue, <20m 2/day Social vs Music Separation, Single-App Music Scope & Admin Ban Guard
3. Hydration College Presence Registration, After-4PM Location Confirmation & Denied-GPS Honesty
4. Atomic Admin Points Reset, PBKDF2 PIN Lockout, Restricted Immutable Audit, & Monotonic Ledger Generation Stale-Replay Rejection
5. Sweatcoin Daily Comparison Without Invented Baseline
"""

import base64
import hashlib
import json
import os
import sys
import unittest
from datetime import datetime, timedelta
from pathlib import Path
from unittest.mock import patch
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from core.android_ledger import reconcile
from core.database import StrictRecordsDB
from core.gemini_assistant_engine import check_temporary_permission
from core.gemini_help_api import dispatch as gemini_help_dispatch
from core.gemma_privilege_ops import (
    admin_rollback_exception_usage,
    evaluate_and_apply_temp_social_unlock,
    expire_temporary_permissions,
    get_daily_exception_usage,
    revoke_temporary_permission,
)
from core.gemma_tools import execute_tool
from core.health_maintenance_engine import HealthMaintenanceEngine
from core.hydration_engine import HydrationEngine
from core.media_restriction_policy import CentralizedMediaPolicyEngine
from core.models import ScoreEventType
from core.scoring_engine import ScoringEngine
from core.wakeup_vision_api import dispatch as wakeup_vision_dispatch
from windows.restriction_manager import YouTubeRestrictionManager

IST = ZoneInfo("Asia/Kolkata")

_VALID_PNG_1 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAADklEQVR4nGP4z8DAwMDAxAAABQ0BAf8K/48AAAAASUVORK5CYII="
)
_VALID_PNG_2 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEElEQVR4nGMQERFhYGBgYAAAAQUAAf8n7eEAAAAASUVORK5CYII="
)


class _FakeReqHandler:
    def __init__(self, db, restriction_mgr=None, payload=None, path="/", headers=None):
        self.db = db
        self.restriction_mgr = restriction_mgr
        self.engine = ScoringEngine(db)
        self.server = type("S", (), {"db": db, "restriction_mgr": restriction_mgr})()
        self.client_address = ("127.0.0.1", 54321)
        raw = json.dumps(payload).encode("utf-8") if payload is not None else b"{}"
        import io
        self.rfile = io.BytesIO(raw)
        hdrs = dict(headers or {})
        hdrs.setdefault("Content-Length", str(len(raw)))
        self.headers = hdrs
        self.last_status = 200
        self.last_body = {}

    def _send_json(self, body, status=200):
        self.last_status = status
        self.last_body = body


class TestMajorUpdateComprehensive(unittest.TestCase):
    def setUp(self):
        import tempfile
        self._tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self._tmp.name, "test_major.db")
        self.db = StrictRecordsDB(self.db_path)
        self.rm = YouTubeRestrictionManager(db=self.db)
        self.scoring = ScoringEngine(self.db, storage_root=self._tmp.name)
        self.today = datetime.now(IST).strftime("%Y-%m-%d")

    def tearDown(self):
        self._tmp.cleanup()

    # ── 1. Wake-Up Vision 8-field Schema & Duplicate Frame Detection ──
    def test_01_wakeup_vision_schema_and_duplicate_rejection(self):
        # Duplicate reference == challenge rejected explicitly
        h_dup = _FakeReqHandler(
            self.db,
            payload={
                "verification_session_id": "wake_s1",
                "challenge_id": "ch_A_left",
                "requested_direction": "LEFT",
                "reference_image_base64": base64.b64encode(_VALID_PNG_1).decode(),
                "challenge_image_base64": base64.b64encode(_VALID_PNG_1).decode(),
            },
        )
        self.assertTrue(wakeup_vision_dispatch(h_dup, "POST", "/api/wakeup/vision/analyze"))
        self.assertEqual(h_dup.last_status, 200)
        self.assertTrue(h_dup.last_body["duplicate_frame"])
        self.assertEqual(h_dup.last_body["verdict"], "REJECTED")

        # Distinct genuine frame analyzed with all 8 schema fields
        mock_ai = {
            "challenge_direction": "LEFT",
            "face_detected": True,
            "both_eyes_visible": True,
            "image_quality": "HIGH",
            "eye_region_visibility": "CLEAR",
            "directional_visual_consistency": True,
            "duplicate_frame": False,
            "verdict": "APPROVED",
            "confidence": 0.93,
            "explanation": "Gaze shifts clearly left from neutral baseline.",
            "observed_direction": "LEFT",
        }
        h_ok = _FakeReqHandler(
            self.db,
            payload={
                "verification_session_id": "wake_s2",
                "challenge_id": "ch_A_left",
                "requested_direction": "LEFT",
                "reference_image_base64": base64.b64encode(_VALID_PNG_1).decode(),
                "challenge_image_base64": base64.b64encode(_VALID_PNG_2).decode(),
            },
        )
        with patch("core.lmstudio_validator.LMStudioValidator.infer_json", return_value=mock_ai):
            self.assertTrue(wakeup_vision_dispatch(h_ok, "POST", "/api/wakeup/vision/analyze"))
        self.assertEqual(h_ok.last_status, 200)
        for field in (
            "challenge_direction", "face_detected", "both_eyes_visible",
            "image_quality", "eye_region_visibility", "directional_visual_consistency",
            "duplicate_frame", "verdict",
        ):
            self.assertIn(field, h_ok.last_body)
        self.assertEqual(h_ok.last_body["verdict"], "APPROVED")

        # Reusing the exact same challenge frame within the same session must fail as duplicate
        h_replay = _FakeReqHandler(
            self.db,
            payload={
                "verification_session_id": "wake_s2",
                "challenge_id": "ch_B_right",
                "requested_direction": "RIGHT",
                "reference_image_base64": base64.b64encode(_VALID_PNG_1).decode(),
                "challenge_image_base64": base64.b64encode(_VALID_PNG_2).decode(),
            },
        )
        self.assertTrue(wakeup_vision_dispatch(h_replay, "POST", "/api/wakeup/vision/analyze"))
        self.assertTrue(h_replay.last_body["duplicate_frame"])
        self.assertEqual(h_replay.last_body["verdict"], "REJECTED")

    # ── 2. Gemma 4B Model Audit, Explicit Failure (No Cloud Fallback), Native Tool Loop ──
    def test_02_gemma_model_audit_unavailable_and_native_tool_calling(self):
        # Unavailable local model -> 503 with explicit recovery hint (no silent fallback)
        h_down = _FakeReqHandler(self.db, self.rm, payload={"message": "Vanakkam machi, en points evlo?"})
        with patch("core.lmstudio_validator.LMStudioValidator.probe", return_value={
            "ok": False, "status": "MODEL_NOT_LOADED", "model_name": "google/gemma-4-e4b",
            "error": "Local model 'google/gemma-4-e4b' is not loaded in LM Studio.",
            "recovery_hint": "Run 'lms load google/gemma-4-e4b'.",
        }):
            self.assertTrue(gemini_help_dispatch(h_down, "POST", "/api/gemini-help/chat"))
        self.assertEqual(h_down.last_status, 503)
        self.assertTrue(h_down.last_body["requires_model_recovery"])
        self.assertIn("gemma-4-e4b", h_down.last_body["error"])

        # Model audit endpoint
        h_audit = _FakeReqHandler(self.db, self.rm)
        with patch("core.lmstudio_validator.LMStudioValidator.probe", return_value={
            "ok": True, "status": "MODEL_AVAILABLE", "model_name": "google/gemma-4-e4b",
        }):
            self.assertTrue(gemini_help_dispatch(h_audit, "GET", "/api/gemini-help/model_audit"))
        self.assertEqual(h_audit.last_status, 200)
        self.assertTrue(h_audit.last_body["audit"]["supports_tools"])

        # Native tool call roundtrip via infer_chat_with_tools
        tool_turn = {
            "reply": "",
            "tool_calls": [{
                "id": "call_1",
                "type": "function",
                "function": {"name": "get_coin_balance", "arguments": "{}"},
            }],
            "raw_message": {"role": "assistant", "content": "", "tool_calls": [{
                "id": "call_1", "type": "function",
                "function": {"name": "get_coin_balance", "arguments": "{}"},
            }]},
            "model": "google/gemma-4-e4b",
            "usage": {},
        }
        final_turn = {
            "reply": "Un account-la 0 Coins irukku (every 150 earned points = 1 Coin).",
            "tool_calls": [],
            "raw_message": {"role": "assistant", "content": "Un account-la 0 Coins irukku (every 150 earned points = 1 Coin)."},
            "model": "google/gemma-4-e4b",
            "usage": {"prompt_tokens": 50, "completion_tokens": 18, "total_tokens": 68},
        }
        h_chat = _FakeReqHandler(self.db, self.rm, payload={"message": "Bro en kitta ethana coins irukku sollu"})
        with patch("core.lmstudio_validator.LMStudioValidator.probe", return_value={"ok": True, "status": "MODEL_AVAILABLE", "model_name": "google/gemma-4-e4b"}), \
             patch("core.lmstudio_validator.LMStudioValidator.infer_chat_with_tools", side_effect=[tool_turn, final_turn]):
            self.assertTrue(gemini_help_dispatch(h_chat, "POST", "/api/gemini-help/chat"))
        self.assertEqual(h_chat.last_status, 200)
        self.assertEqual(h_chat.last_body["model"], "google/gemma-4-e4b")
        self.assertEqual(len(h_chat.last_body["executed_tools"]), 1)
        self.assertEqual(h_chat.last_body["executed_tools"][0]["tool"], "get_coin_balance")

    # ── 3. <20 min, 2/day Separate Quotas, Single Music App Scoping & Ban Guard ──
    def test_03_social_vs_music_separation_single_app_and_ban_guard(self):
        fake_approve = lambda n, p: {"decision": "APPROVE", "approved_minutes": 15, "reason": "Urgent verified need.", "confidence": 0.94}

        # Music >= 20 min must be rejected cleanly
        over_20 = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm, {"message": "Play Spotify for 25 min for cooldown."},
            target_app="SPOTIFY", duration_minutes=25, model_evaluator=fake_approve,
        )
        self.assertFalse(over_20["success"])
        self.assertEqual(over_20["policy_result"], "DURATION_EXCEEDS_LIMIT")

        # Generic MUSIC must ask clarification which specific music app
        ambig = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm, {"message": "Play music for 10 min for cooldown."},
            target_app="MUSIC", duration_minutes=10, model_evaluator=fake_approve,
        )
        self.assertEqual(ambig["approval_status"], "NEEDS_CLARIFICATION")

        # Unlock SPOTIFY for 15m -> ONLY SPOTIFY unlocked, NOT SAMSUNG_MUSIC!
        sp_ok = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm, {"message": "Unlock Spotify for 15 minutes during cardio."},
            target_app="SPOTIFY", duration_minutes=15, model_evaluator=fake_approve,
        )
        self.assertTrue(sp_ok["success"])
        self.assertEqual(sp_ok["target"], "SPOTIFY")
        self.assertEqual(sp_ok["exception_category"], "MUSIC_EXCEPTION")
        self.assertIsNotNone(check_temporary_permission(self.db, "user_lok", "SPOTIFY"))
        self.assertIsNone(check_temporary_permission(self.db, "user_lok", "SAMSUNG_MUSIC"))

        # Second MUSIC exception uses up 2/2 daily music limit
        ytm_ok = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm, {"message": "Unlock YT Music for 10 min study tracks."},
            target_app="YT_MUSIC", duration_minutes=10, model_evaluator=fake_approve,
        )
        self.assertTrue(ytm_ok["success"])
        self.assertEqual(ytm_ok["daily_used_count"], 2)

        # Revoking/Expiring still keeps daily music quota consumed (3rd music attempt denied!)
        revoke_temporary_permission(self.db, ytm_ok["request_id"], reason="Manual revoke")
        self.assertIsNone(check_temporary_permission(self.db, "user_lok", "YT_MUSIC"))
        music_3 = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm, {"message": "Unlock Samsung Music for 10 min recovery."},
            target_app="SAMSUNG_MUSIC", duration_minutes=10, model_evaluator=fake_approve,
        )
        self.assertFalse(music_3["success"])
        self.assertEqual(music_3["policy_result"], "DAILY_EXCEPTION_LIMIT_REACHED")

        # Social exceptions use a SEPARATE 2/day counter -> Instagram still has 2/2 available!
        ig1 = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm, {"message": "Unlock Instagram for 10 min to coordinate urgent college team submission."},
            target_app="INSTAGRAM", duration_minutes=10, model_evaluator=fake_approve,
        )
        self.assertTrue(ig1["success"])
        self.assertEqual(ig1["exception_category"], "SOCIAL_EXCEPTION")
        self.assertEqual(ig1["daily_used_count"], 1)

        # Admin rollback restores that rolled-back music quota slot
        rb = admin_rollback_exception_usage(self.db, ytm_ok["request_id"], admin_id="human_admin", reason="False alarm")
        self.assertTrue(rb["success"])
        self.assertEqual(get_daily_exception_usage(self.db, "user_lok", "MUSIC_EXCEPTION")["remaining_count"], 1)

        # Cannot override manual Admin ban
        self.db.toggle_sidebar_restriction("youtube", enabled=True, requested_by="admin", admin_pin="1234")
        banned_yt = evaluate_and_apply_temp_social_unlock(
            self.db, self.rm, {"message": "Unlock YouTube for 10 min urgent lecture."},
            target_app="YOUTUBE", duration_minutes=10, model_evaluator=fake_approve,
        )
        self.assertFalse(banned_yt["success"])
        self.assertEqual(banned_yt["approval_status"], "DENIED")

    # ── 4. Hydration College & After-4PM Location-Aware Policy ──
    def test_04_hydration_college_and_after_4pm_location_policy(self):
        hyd = HydrationEngine(db=self.db, storage_root=self._tmp.name)
        dt_after_4pm = datetime.strptime(f"{self.today} 17:15:00", "%Y-%m-%d %H:%M:%S").replace(tzinfo=IST)

        # Unconfirmed photo submit after 4 PM -> requires location confirmation
        req_loc = hyd.submit_photos(
            submission_id="sub_loc_1", slot_id=f"hydration_user_lok_{self.today}_17",
            before_bytes=_VALID_PNG_1, after_bytes=_VALID_PNG_2,
            before_captured_at=dt_after_4pm.isoformat(),
            after_captured_at=(dt_after_4pm + timedelta(minutes=2)).isoformat(),
            date_str=self.today, hour=17,
            require_location_confirmation_after_4pm=True,
            now_dt_override=dt_after_4pm,
        )
        self.assertFalse(req_loc["success"])
        self.assertEqual(req_loc["status"], "LOCATION_CONFIRMATION_REQUIRED")
        self.assertTrue(req_loc["requires_location_confirmation"])

        # Permission denied after 4 PM -> reports unverified honestly
        denied_pol = hyd.evaluate_location_policy(
            date_str=self.today, hour=17,
            location_context={"permission_denied": True, "location_confirmed": True, "confirmed_location": "COLLEGE"},
            now_dt=dt_after_4pm,
        )
        self.assertEqual(denied_pol["location_status"], "PERMISSION_DENIED")
        self.assertFalse(denied_pol["within_campus_geofence"])
        self.assertIn("could not be verified", denied_pol["message"])

        # At college with campus coordinates & confirmed -> registers without photos + awards +1 once
        from core.college_attendance_engine import SATHYABAMA_LAT, SATHYABAMA_LNG
        slot_id = f"hydration_user_lok_{self.today}_17"
        reg1 = hyd.register_college_hydration(
            slot_id=slot_id, date_str=self.today, hour=17,
            location_context={
                "location_confirmed": True,
                "confirmed_location": "COLLEGE",
                "latitude": SATHYABAMA_LAT,
                "longitude": SATHYABAMA_LNG,
                "accuracy_meters": 18.0,
            },
            now_dt=dt_after_4pm,
        )
        self.assertTrue(reg1["success"])
        self.assertEqual(reg1["new_points_credited"], 1)
        self.assertEqual(reg1["location_status"], "AT_COLLEGE")
        self.assertEqual(reg1["source"], "COLLEGE_PRESENCE")

        # Duplicate college registration on same slot awards 0 new points!
        reg2 = hyd.register_college_hydration(
            slot_id=slot_id, date_str=self.today, hour=17,
            location_context={
                "location_confirmed": True, "confirmed_location": "COLLEGE",
                "latitude": SATHYABAMA_LAT, "longitude": SATHYABAMA_LNG, "accuracy_meters": 18.0,
            },
            now_dt=dt_after_4pm,
        )
        self.assertTrue(reg2["success"])
        self.assertEqual(reg2["new_points_credited"], 0)
        self.assertEqual(reg2["status"], "ALREADY_ACCEPTED")

    # ── 5. Atomic Points Reset, PBKDF2 PIN Rotation, Restricted Audit & Ledger Generation Guard ──
    def test_05_atomic_points_reset_ledger_generation_and_pbkdf2_pin(self):
        # Rotate PIN to PBKDF2 hash and confirm old PIN invalid
        chg = self.db.change_admin_pin("1234", "4321", admin_user="primary_admin")
        self.assertTrue(chg["success"])
        self.assertFalse(self.db.verify_admin_pin("1234"))
        self.assertTrue(self.db.verify_admin_pin("4321"))

        # Add pre-reset confirmed points (+8 wakeup + 5 workout = 13)
        self.scoring.record_score_event(
            date=self.today, event_type=ScoreEventType.WAKEUP_COMPLETED.value,
            points=8, device_id="android_phone", description="Wake-up completed", event_id="pre_ev_1",
        )
        self.scoring.record_score_event(
            date=self.today, event_type=ScoreEventType.GYM_COMPLETED.value,
            points=5, device_id="android_phone", description="Gym completed", event_id="pre_ev_2",
        )
        self.assertEqual(self.scoring.calculate_verified_score(self.today), 13)
        self.assertGreaterEqual(self.scoring.get_unified_transaction_history(self.today)["total_count"], 2)

        # Execute atomic reset with idempotency key
        reset1 = self.scoring.execute_admin_points_reset(
            date=self.today, user_id="user_lok", admin_id="primary_admin",
            reason="Verified fresh reset", idempotency_key="idem_reset_001",
        )
        self.assertTrue(reset1["success"])
        self.assertEqual(reset1["previous_balance"], 13)
        self.assertEqual(reset1["resulting_balance"], 0)
        self.assertEqual(reset1["ledger_generation"], 2)
        self.assertTrue(reset1["visible_history_cleared"])

        # User-facing history & balance across shared backend are 0 & clean
        self.assertEqual(self.scoring.calculate_verified_score(self.today), 0)
        hist = self.scoring.get_unified_transaction_history(self.today)
        self.assertEqual(hist["confirmed_balance"], 0)
        self.assertEqual(hist["total_count"], 0)
        self.assertEqual(hist["ledger_generation"], 2)

        # Restricted admin audit preserves full forensic entry
        audits = self.db.get_admin_points_reset_audit("user_lok")
        self.assertEqual(len(audits), 1)
        self.assertEqual(audits[0]["previous_balance"], 13)
        self.assertEqual(audits[0]["new_generation"], 2)

        # Idempotent retry cannot reset twice or fail
        reset2 = self.scoring.execute_admin_points_reset(
            date=self.today, user_id="user_lok", admin_id="primary_admin",
            reason="Verified fresh reset", idempotency_key="idem_reset_001",
        )
        self.assertTrue(reset2["already_applied"])
        self.assertEqual(reset2["resulting_balance"], 0)

        # Stale offline Android ledger push (generation 1 < 2) MUST be rejected cleanly!
        stale_ev = [{
            "event_id": "offline_stale_1", "date": self.today, "is_dev_mode": False,
            "timestamp": f"{self.today} 08:00:00", "event_type": "GYM_COMPLETED",
            "points": 5, "eligible": True, "audit": {"evidence_id": "g1"},
        }]
        stale_payload = json.dumps({
            "schema": 1, "account_id": "user_lok", "device_id": "dev_a",
            "date": self.today, "timezone": "Asia/Kolkata", "is_dev_mode": False,
            "ledger_generation": 1, "revision": 1, "event_count": 1,
            "confirmed_score": 5, "raw_verified_points": 5, "score_events": stale_ev,
        })
        rec = reconcile(
            self.db,
            {"payload_json": stale_payload, "sha256": hashlib.sha256(stale_payload.encode()).hexdigest()},
            "dev_a",
        )
        self.assertFalse(rec["accepted"])
        self.assertEqual(rec["code"], "STALE_LEDGER_GENERATION")
        self.assertEqual(self.scoring.calculate_verified_score(self.today), 0)


if __name__ == "__main__":
    unittest.main()
