"""Tests covering Matrix A-J, Shared Backend decoupling from Windows EXE, 7-component health,
evidence upload + analysis pipeline, and 15 Gemma tools."""

from __future__ import annotations

import base64
import json
import os
import tempfile
import unittest
from datetime import datetime, timedelta
from unittest.mock import patch

from core.database import StrictRecordsDB
from core.gym_daily_decision import DailyGymDecision
from core.gemma_privilege_ops import (
    activate_gym_mode_directly,
    ensure_privilege_tables,
    evaluate_and_apply_temp_social_unlock,
    list_audit_log,
    retrieve_points_and_coins,
)
from core.gemma_tools import execute_tool, list_tool_schemas
from core.gemini_assistant_engine import evaluate_intent
from core.gym_mode_engine import GymModeEngine
from core.service_health_matrix import (
    collect_health_matrix,
    list_pending_windows_sync,
    reconcile_windows_sync,
    record_component_heartbeat,
    store_uploaded_evidence,
)
from core.time_window_engine import IST

SAMPLE_PNG_B64 = base64.b64encode(
    b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x02\x00\x00\x00\x02\x08\x02\x00\x00\x00\xfd\xd4\x9as"
    b"\x00\x00\x00\x12IDATx\x9cc`\xf8\xcf\xc0\xc0\x00\x02\x02\x02\x00\x05\x00\x01\r\n-\xb4\x00\x00\x00\x00IEND\xaeB`\x82"
).decode("ascii")


def _active_gym_dt() -> datetime:
    now_dt = datetime.now(IST)
    return now_dt.replace(hour=18, minute=15, second=0, microsecond=0)


class TestGemmaSharedBackendAndHealthMatrix(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmp.name, "strict_matrix.db")
        self.db = StrictRecordsDB(self.db_path)
        ensure_privilege_tables(self.db)
        self.today = _active_gym_dt().strftime("%Y-%m-%d")

    def tearDown(self):
        self.tmp.cleanup()

    def _seed_planned_gym(self, act_id: str = "gym_today_1800"):
        now_dt = _active_gym_dt()
        ws = (now_dt - timedelta(minutes=15)).isoformat()
        we = now_dt.replace(hour=20, minute=30).isoformat()
        DailyGymDecision(self.db).save("user_lok", self.today, True, 0, f"req_gym_seed_{act_id}", actor="admin", device_id="pc")
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT OR REPLACE INTO scheduled_activities
                (activity_id, account_id, date, type, title, scheduled_time, window_start, window_end, notification_time, status, points, is_enabled, details_json)
                VALUES (?, 'user_lok', ?, 'GYM', 'Evening Gym Workout', ?, ?, ?, ?, 'SCHEDULED', 0, 1, '{}')
                """,
                (act_id, self.today, ws, ws, we, ws),
            )
            conn.commit()
        return act_id

    def test_scenario_exact_repro_windows_offline_shared_backend_online_gym_with_proof(self):
        """Exact screenshot repro: Gemma online + Shared Backend online + Windows EXE offline
        + 'Activate Gym Mode for me.' + proof attachment -> Gym Mode activates in backend!"""
        self._seed_planned_gym()
        record_component_heartbeat(self.db, "windows_exe", "OFFLINE", {"reason": "pc_asleep"}, seen_online=False)
        record_component_heartbeat(self.db, "android_client", "ONLINE", {"device": "Pixel"}, seen_online=True)

        fake_now = _active_gym_dt()
        with patch("core.gemma_privilege_ops._now_ist", return_value=fake_now), patch(
            "core.gemini_assistant_engine._now_ist", return_value=fake_now
        ), patch(
            "core.gym_mode_engine.now_ist", return_value=fake_now
        ), patch(
            "core.service_health_matrix._run_gemma_vision_evidence_analysis",
            return_value={
                "ok": True,
                "verdict": "APPROVED",
                "category_match": True,
                "summary": "Gym dumbbell rack & treadmills visible.",
                "confidence": 0.94,
                "reasoning": "Valid workout photo.",
            },
        ):
            out = evaluate_intent(
                self.db,
                None,  # Windows restriction_mgr is completely offline!
                {
                    "message": "Activate Gym Mode for me.",
                    "privileged_mode": True,
                    "user_image_consent_granted": True,
                    "image_attachment": {
                        "file_name": "gym_selfie.png",
                        "mime_type": "image/png",
                        "image_base64": SAMPLE_PNG_B64,
                    },
                },
            )

        self.assertTrue(out["success"])
        self.assertEqual(out["approval_status"], "ACTIVATED")
        self.assertEqual(out["windows_sync_status"], "PENDING_WINDOWS_SYNC")
        card = out["action_card"]
        self.assertEqual(card["title"], "GYM MODE ACTIVATION")
        row_text = json.dumps(card["rows"])
        self.assertNotIn("Cached Coins", row_text)
        self.assertNotIn("80 pts", row_text)
        self.assertNotIn("15 minutes", row_text)
        self.assertIn("Pending Windows sync", row_text)

        # Windows queue contains the pending enforcement action!
        pending = list_pending_windows_sync(self.db, "user_lok")
        self.assertEqual(len(pending), 1)
        self.assertEqual(pending[0]["action_type"], "ACTIVATE_GYM_MODE")

        # Audit record persisted
        aud = list_audit_log(self.db, "user_lok")
        self.assertGreaterEqual(len(aud), 1)
        self.assertEqual(aud[0]["decision"], "APPROVED")

        # Scenario I: Windows reconnects and reconciles idempotently
        rec = reconcile_windows_sync(self.db, {"account_id": "user_lok", "device_id": "windows_pc"})
        self.assertTrue(rec["success"])
        self.assertEqual(rec["reconciled_count"], 1)
        self.assertEqual(rec["remaining_pending"], 0)

        # Re-reconcile is idempotent (0 new reconciles)
        rec2 = reconcile_windows_sync(self.db, {"account_id": "user_lok", "device_id": "windows_pc"})
        self.assertEqual(rec2["reconciled_count"], 0)

    def test_scenario_a_to_e_health_matrix_decouples_all_seven_services(self):
        """Health matrix separates all 7 components with live timestamps and never conflates Gemma/Backend/Windows."""
        record_component_heartbeat(self.db, "windows_exe", "OFFLINE", {}, seen_online=False)
        snap = collect_health_matrix(
            self.db,
            None,
            gemma_probe_fn=lambda: {"ok": True, "model_name": "google/gemma-4-e4b", "vision": True},
        )
        comps = snap["components"]
        self.assertEqual(len(comps), 7)
        self.assertTrue(comps["gemma_model"]["online"])
        self.assertTrue(comps["shared_backend"]["online"])
        self.assertTrue(comps["evidence_upload"]["online"])
        self.assertTrue(comps["evidence_analysis"]["online"])
        self.assertFalse(comps["windows_exe"]["online"])
        self.assertFalse(snap["windows_required_for_backend_actions"])

        # Model without vision support -> reports NO_VISION honestly
        snap_novis = collect_health_matrix(
            self.db,
            None,
            gemma_probe_fn=lambda: {"ok": True, "model_name": "text-only-llm-7b", "vision": False},
        )
        self.assertTrue(snap_novis["components"]["gemma_model"]["online"])
        self.assertEqual(snap_novis["components"]["evidence_analysis"]["status"], "NO_VISION")
        self.assertFalse(snap_novis["components"]["evidence_analysis"]["online"])

    def test_scenario_f_and_g_gym_policy_ineligible_and_duplicate_idempotency(self):
        """Out-of-window Gym request returns exact policy reason; duplicate activation is safe."""
        self._seed_planned_gym()
        late_dt = _active_gym_dt().replace(hour=21, minute=10)
        with patch("core.gemma_privilege_ops._now_ist", return_value=late_dt), patch(
            "core.gym_mode_engine.now_ist", return_value=late_dt
        ):
            denied = activate_gym_mode_directly(self.db, None, {"message": "Activate Gym Mode"})
        self.assertFalse(denied["success"])
        self.assertEqual(denied["approval_status"], "DENIED")
        self.assertIn("5:00 PM", denied["reply"])

        # Now activate in valid window twice -> second call recognizes already active without duplicate session
        ok_dt = _active_gym_dt()
        with patch("core.gemma_privilege_ops._now_ist", return_value=ok_dt), patch(
            "core.gym_mode_engine.now_ist", return_value=ok_dt
        ):
            first = activate_gym_mode_directly(self.db, None, {"message": "Activate Gym Mode"}, request_id="dup_1")
            second = activate_gym_mode_directly(self.db, None, {"message": "Activate Gym Mode"}, request_id="dup_2")
        self.assertTrue(first["success"])
        self.assertTrue(second["success"])
        self.assertEqual(first["session_id"], second["session_id"])

    def test_scenario_c_and_h_upload_validation_and_bad_payload_errors(self):
        """Image upload rejects corrupt payloads and persists valid bytes cleanly."""
        bad = store_uploaded_evidence(self.db, {"image_base64": "!!!not_base64!!!"})
        self.assertFalse(bad["success"])
        self.assertEqual(bad["stage"], "UPLOAD_FAILED")

        ok = store_uploaded_evidence(
            self.db,
            {"image_base64": SAMPLE_PNG_B64, "file_name": "proof.png", "category": "GYM"},
            vision_analyzer=lambda raw, mime, cat: {"ok": True, "verdict": "APPROVED", "summary": "Verified gym"},
        )
        self.assertTrue(ok["success"])
        self.assertEqual(ok["stage"], "VALIDATION_APPROVED")
        self.assertTrue(os.path.isfile(ok["file_path"]))

    def test_15_gemma_tools_registry_and_windows_offline_unlock(self):
        """All 17 structured tools are registered and executable; offline Windows never fakes enforcement."""
        schemas = list_tool_schemas()
        self.assertEqual(len(schemas), 17)

        bal = execute_tool(self.db, None, "get_coin_balance", {})
        self.assertTrue(bal["success"])
        self.assertIn("lifetime_coins_available", bal)

        pts = execute_tool(self.db, None, "get_points_balance", {})
        self.assertTrue(pts["success"])
        self.assertIn("current_points", pts)

        # Temp social unlock when Windows EXE is offline -> APPROVED in backend, PENDING_WINDOWS_SYNC!
        ul = evaluate_and_apply_temp_social_unlock(
            self.db,
            None,
            {"message": "Unlock YouTube for 15 minutes for DBMS lecture."},
            target_app="YOUTUBE",
            duration_minutes=15,
            model_evaluator=lambda n, p: {"decision": "APPROVE", "approved_minutes": 15, "reason": "Academic lecture", "confidence": 0.95},
        )
        self.assertTrue(ul["success"])
        self.assertEqual(ul["approval_status"], "APPROVED")
        self.assertEqual(ul["windows_sync_status"], "PENDING_WINDOWS_SYNC")
        self.assertFalse(ul["enforcement_verified"])
