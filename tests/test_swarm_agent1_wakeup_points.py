"""End-to-end tests for Agent 1: Wake-Up Verification & Points Ledger Reconciliation."""

import base64
import hashlib
import io
import json
import os
import tempfile
import unittest

from PIL import Image

from core.database import StrictRecordsDB
from core.scoring_engine import ScoringEngine
from core.wakeup_attempt_validation import wakeup_evidence_payload_error
from core.wakeup_ledger_reconciler import (
    STATUS_APPROVED_POINTS_CREDITED,
    STATUS_APPROVED_POINTS_CREDIT_ERROR,
    STATUS_POINTS_CREDIT_RECONCILIATION_ERROR,
    STATUS_REJECTED,
    WakeUpLedgerReconciler,
    wakeup_idempotency_key,
    wakeup_transaction_id,
)
from core.wakeup_state_machine import WakeUpState, WakeUpStateMachine
from core.wakeup_vision_api import dispatch as wakeup_vision_dispatch
from tests.test_daily_routine_gate import TRACK_SECONDS


class _MockHttpHandler:
    def __init__(self, db, engine, body_dict=None):
        raw = json.dumps(body_dict).encode("utf-8") if body_dict is not None else b""
        self.headers = {"Content-Length": str(len(raw)), "X-Device-Id": "android_test_phone"}
        self.rfile = io.BytesIO(raw)
        self.db = db
        self.engine = engine
        self.response_status = None
        self.response_body = None

    def _send_json(self, data, status=200):
        self.response_status = status
        self.response_body = data


def _make_jpeg_bytes(color=(120, 160, 190)):
    buf = io.BytesIO()
    Image.new("RGB", (140, 140), color).save(buf, format="JPEG")
    return buf.getvalue()


class WakeUpPointsPipelineTests(unittest.TestCase):
    date = "2026-12-11"
    account_id = "user_lok"

    def setUp(self):
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db = StrictRecordsDB(os.path.join(self.tmpdir.name, "wakeup_test.db"))
        self.scoring = ScoringEngine(self.db, storage_root=os.path.join(self.tmpdir.name, "storage"))
        self.db.ensure_daily_record(self.date, user_id=self.account_id)
        self.reconciler = WakeUpLedgerReconciler(self.db, scoring_engine=self.scoring)
        self.ref_bytes = _make_jpeg_bytes((110, 140, 170))
        self.ch_bytes = _make_jpeg_bytes((150, 180, 210))

    def tearDown(self):
        self.tmpdir.cleanup()

    def _seed_approved_wakeup_evidence(self, evidence_id="wk_ev_20261211_aabbccddeeff", hm="07:03"):
        ch_sha = hashlib.sha256(self.ch_bytes).hexdigest()
        handler = _MockHttpHandler(
            self.db,
            self.scoring,
            body_dict={
                "verification_session_id": "wake_sess_1",
                "challenge_id": "ch_A_left",
                "evidence_id": evidence_id,
                "submission_id": "wk_sub_20261211_112233445566",
                "date": self.date,
                "account_id": self.account_id,
                "requested_direction": "LEFT",
                "image_checksum": ch_sha,
                "reference_image_base64": base64.b64encode(self.ref_bytes).decode(),
                "challenge_image_base64": base64.b64encode(self.ch_bytes).decode(),
            },
        )
        handled = wakeup_vision_dispatch(handler, "POST", "/api/wakeup/vision/upload")
        self.assertTrue(handled)
        self.assertEqual(handler.response_status, 200)
        self.assertTrue(handler.response_body["acknowledged"])
        self.assertTrue(handler.response_body["uploaded"])
        self.assertEqual(handler.response_body["evidence_id"], evidence_id)
        self.assertEqual(handler.response_body["submission_id"], "wk_sub_20261211_112233445566")

        ts = f"{self.date} {hm}:00"
        playback = {
            "completed": True,
            "headset_connected": True,
            "volume_ok": True,
            "seek_attempts": 0,
            "audio_route": "BLUETOOTH_A2DP",
            "track_duration_sec": TRACK_SECONDS,
            "completed_duration_sec": TRACK_SECONDS,
        }
        with self.db._connect() as conn:
            conn.execute(
                "UPDATE evidence_files SET metadata_json=? WHERE evidence_id=?",
                (
                    json.dumps({
                        "liveness_status": "PASSED",
                        "liveness_duration_sec": 20,
                        "valid_observation_ratio": 0.95,
                        "eyes_detected": True,
                        "face_detected": True,
                    }),
                    evidence_id,
                ),
            )
            conn.execute(
                """UPDATE wake_up_sessions SET camera_verified=1, camera_evidence_id=?, bluetooth_verified=1,
                   active_audio_output_verified=1, bluetooth_device_name='Bluetooth earbuds', motivation_verified=1,
                   track_duration_sec=?, listened_duration_sec=?, completion_pct=100, completed_at=?, playback_session_json=?
                   WHERE date=? AND is_dev_mode=0""",
                (evidence_id, TRACK_SECONDS, TRACK_SECONDS, ts, json.dumps(playback), self.date),
            )
            conn.execute(
                "UPDATE proof_reviews SET status='APPROVED', reviewed_at=? WHERE evidence_id=?",
                (ts, evidence_id),
            )
        return evidence_id, ts

    def test_upload_acknowledgement_persists_evidence_and_rejects_checksum_mismatch(self):
        bad_handler = _MockHttpHandler(
            self.db,
            self.scoring,
            body_dict={
                "verification_session_id": "wake_sess_bad",
                "challenge_id": "ch_A_left",
                "evidence_id": "wk_ev_20261211_000011112222",
                "submission_id": "wk_sub_20261211_000011112222",
                "date": self.date,
                "account_id": self.account_id,
                "requested_direction": "LEFT",
                "image_checksum": "0" * 64,
                "reference_image_base64": base64.b64encode(self.ref_bytes).decode(),
                "challenge_image_base64": base64.b64encode(self.ch_bytes).decode(),
            },
        )
        wakeup_vision_dispatch(bad_handler, "POST", "/api/wakeup/vision/upload")
        self.assertEqual(bad_handler.response_status, 400)
        self.assertFalse(bad_handler.response_body["acknowledged"])
        self.assertEqual(bad_handler.response_body["error"], "CHECKSUM_MISMATCH")
        self.assertEqual(
            wakeup_evidence_payload_error({"evidence_id": "", "submission_id": "s"}),
            "EVIDENCE_ID_REQUIRED",
        )

        ev_id, _ = self._seed_approved_wakeup_evidence()
        with self.db._connect() as conn:
            ef = conn.execute("SELECT * FROM evidence_files WHERE evidence_id=?", (ev_id,)).fetchone()
            pr = conn.execute("SELECT * FROM proof_reviews WHERE evidence_id=?", (ev_id,)).fetchone()
        self.assertIsNotNone(ef)
        self.assertIsNotNone(pr)
        self.assertTrue(os.path.isfile(ef["file_path"]))
        self.assertEqual(ef["sha256_hash"], hashlib.sha256(self.ch_bytes).hexdigest())

    def test_approved_wakeup_creates_traceable_evidence_and_verified_ledger_transaction(self):
        ev_id, ts = self._seed_approved_wakeup_evidence(hm="07:02")
        final_res = self.scoring.finalize_wakeup_session(self.date, completed_at=ts, device_id="android_test_phone")
        self.assertTrue(final_res["wakeup_completed"])
        self.assertEqual(final_res["status"], STATUS_APPROVED_POINTS_CREDITED)
        self.assertTrue(final_res["transaction_verified"])
        expected_key = wakeup_idempotency_key(self.account_id, self.date)
        expected_tx = wakeup_transaction_id(self.account_id, self.date)
        self.assertEqual(final_res["idempotency_key"], expected_key)
        self.assertEqual(final_res["transaction_id"], expected_tx)
        self.assertEqual(final_res["points_awarded"], 15)
        self.assertEqual(final_res["on_time_bonus"], 5)

        verified = self.reconciler.verify_transaction_in_ledger(expected_tx, self.date, self.account_id)
        self.assertIsNotNone(verified)
        self.assertEqual(verified["points"], 15)
        self.assertEqual(verified["audit"]["idempotency_key"], expected_key)

        status_handler = _MockHttpHandler(self.db, self.scoring)
        wakeup_vision_dispatch(
            status_handler,
            "GET",
            "/api/wakeup/submission/status",
            qs={"date": [self.date], "account_id": [self.account_id], "evidence_id": [ev_id]},
        )
        self.assertEqual(status_handler.response_status, 200)
        self.assertTrue(status_handler.response_body["transaction_verified"])
        self.assertEqual(status_handler.response_body["transaction_id"], expected_tx)

    def test_duplicate_submission_idempotency_prevents_double_credit(self):
        ev_id, ts = self._seed_approved_wakeup_evidence(evidence_id="wk_ev_20261211_111111111111", hm="07:45")
        first = self.reconciler.reconcile_and_credit_wakeup(
            date=self.date,
            account_id=self.account_id,
            evidence_id=ev_id,
            submission_id="wk_sub_20261211_111111111111",
            completed_hm="07:45",
            completed_ts=ts,
            validation_status="APPROVED",
        )
        self.assertTrue(first["success"])
        self.assertTrue(first["transaction_verified"])
        self.assertEqual(first["points_awarded"], 15)

        # Retry/re-upload with a completely different evidence_id and submission_id for same account/date
        ev_id_2 = "wk_ev_20261211_222222222222"
        self._seed_approved_wakeup_evidence(evidence_id=ev_id_2, hm="07:46")
        second = self.reconciler.reconcile_and_credit_wakeup(
            date=self.date,
            account_id=self.account_id,
            evidence_id=ev_id_2,
            submission_id="wk_sub_20261211_222222222222",
            completed_hm="07:46",
            completed_ts=f"{self.date} 07:46:00",
            validation_status="APPROVED",
        )
        self.assertTrue(second["success"])
        self.assertTrue(second["deduplicated"])
        self.assertTrue(second["already_credited"])
        self.assertEqual(second["transaction_id"], first["transaction_id"])
        self.assertEqual(second["points_awarded_now"], 0)

        # Verify total positive score_events for the day is strictly 15
        total_pos = sum(max(0, e["points"]) for e in self.db.get_score_events(self.date))
        self.assertEqual(total_pos, 15)

    def test_recoverable_points_credit_reconciliation_error_when_ledger_write_fails(self):
        ev_id, ts = self._seed_approved_wakeup_evidence(hm="07:40")

        def failing_writer(_spec):
            raise RuntimeError("Simulated SQLite ledger write failure")

        failed_res = self.reconciler.reconcile_and_credit_wakeup(
            date=self.date,
            account_id=self.account_id,
            evidence_id=ev_id,
            submission_id="wk_sub_20261211_failtest",
            completed_hm="07:40",
            completed_ts=ts,
            validation_status="APPROVED",
            ledger_writer=failing_writer,
        )
        self.assertFalse(failed_res["success"])
        self.assertEqual(failed_res["status"], STATUS_POINTS_CREDIT_RECONCILIATION_ERROR)
        self.assertEqual(failed_res["ui_state"], STATUS_APPROVED_POINTS_CREDIT_ERROR)
        self.assertTrue(failed_res["points_credit_error"])
        self.assertTrue(failed_res["recoverable"])
        self.assertEqual(failed_res["recovery_action"], "Retry Points Credit")
        self.assertFalse(failed_res["transaction_verified"])
        self.assertIsNone(failed_res["transaction_id"])
        self.assertEqual(failed_res["points_awarded"], 0)

        sm = WakeUpStateMachine(db=self.db, date_str=self.date)
        checklist = sm.get_checklist_state()
        self.assertEqual(checklist["state"], WakeUpState.POINTS_CREDIT_RECONCILIATION_ERROR.value)
        self.assertFalse(checklist["is_completed"])

        # Now recover via Retry Points Credit
        recovered = self.scoring.retry_wakeup_points_credit(
            date=self.date,
            account_id=self.account_id,
            evidence_id=ev_id,
            device_id="android_test_phone",
        )
        self.assertTrue(recovered["wakeup_completed"])
        self.assertEqual(recovered["status"], STATUS_APPROVED_POINTS_CREDITED)
        self.assertTrue(recovered["transaction_verified"])
        self.assertEqual(recovered["points_awarded"], 15)

    def test_rejected_and_demo_never_credit_points_and_all_states_supported(self):
        for expected_state in (
            "SAVED_LOCALLY",
            "UPLOADING",
            "AWAITING_ACK",
            "ANALYZING_AI",
            "APPROVED_POINTS_CREDITED",
            "APPROVED_POINTS_CREDIT_ERROR",
            "POINTS_CREDIT_RECONCILIATION_ERROR",
            "REJECTED",
            "RETRY_PENDING",
        ):
            self.assertIn(expected_state, [s.value for s in WakeUpState])

        rej = self.reconciler.reconcile_and_credit_wakeup(
            date=self.date,
            account_id=self.account_id,
            validation_status="REJECTED",
        )
        self.assertFalse(rej["success"])
        self.assertEqual(rej["status"], STATUS_REJECTED)
        self.assertFalse(rej["transaction_verified"])
        self.assertEqual(rej["points_awarded"], 0)

        demo = self.reconciler.reconcile_and_credit_wakeup(
            date=self.date,
            account_id=self.account_id,
            validation_status="APPROVED",
            is_dev_mode=True,
        )
        self.assertEqual(demo["status"], "DEMO_NO_CREDIT")
        self.assertEqual(demo["points_awarded"], 0)
        self.assertEqual(self.db.get_score_events(self.date), [])
