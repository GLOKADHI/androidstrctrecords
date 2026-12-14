"""Authoritative Wake-Up Points Ledger Reconciler & Idempotency Enforcement.

Enforces:
1. Deterministic idempotency key ``wakeup_award_<account_id>_<date>`` so retries,
   re-uploads, or duplicate sync events never double-credit wake-up points.
2. Strict post-commit verification that the credited transaction ID actually
   exists in ``score_events`` with positive points.
3. Explicit recoverable ``POINTS_CREDIT_RECONCILIATION_ERROR`` state (never
   returning a false success) if approval succeeded but the ledger write or
   verification fails.
"""
from __future__ import annotations

import json
import logging
from datetime import datetime
from typing import Any, Callable, Dict, Optional

from core.database import is_valid_retained_proof_file
from core.models import ScoreEventType

logger = logging.getLogger("StrictRecords.WakeUpLedgerReconciler")

STATUS_SAVED_LOCALLY = "SAVED_LOCALLY"
STATUS_UPLOADING = "UPLOADING"
STATUS_AWAITING_ACK = "AWAITING_ACK"
STATUS_ANALYZING_AI = "ANALYZING_AI"
STATUS_APPROVED_POINTS_CREDITED = "APPROVED_POINTS_CREDITED"
STATUS_APPROVED_POINTS_CREDIT_ERROR = "APPROVED_POINTS_CREDIT_ERROR"
STATUS_POINTS_CREDIT_RECONCILIATION_ERROR = "POINTS_CREDIT_RECONCILIATION_ERROR"
STATUS_REJECTED = "REJECTED"
STATUS_RETRY_PENDING = "RETRY_PENDING"


def wakeup_idempotency_key(account_id: str, date: str) -> str:
    """Returns canonical wake-up award idempotency key: wakeup_award_<account_id>_<date>."""
    clean_account = str(account_id or "user_lok").strip() or "user_lok"
    clean_date = str(date or "").strip()
    return f"wakeup_award_{clean_account}_{clean_date}"


def wakeup_transaction_id(account_id: str, date: str, is_dev_mode: bool = False) -> str:
    """Returns deterministic score_events primary key for wake-up points."""
    key = wakeup_idempotency_key(account_id, date)
    return f"pts_{key}_dev" if is_dev_mode else f"pts_{key}"


def wakeup_bonus_transaction_id(account_id: str, date: str, is_dev_mode: bool = False) -> str:
    """Returns deterministic score_events primary key for wake-up on-time bonus."""
    key = wakeup_idempotency_key(account_id, date)
    return f"pts_{key}_bonus_dev" if is_dev_mode else f"pts_{key}_bonus"


def compute_wakeup_points(
    db: Any,
    completed_hm: str,
    base_points_override: Optional[int] = None,
) -> Dict[str, Any]:
    """Computes wake-up base points and on-time bonus from StrictRecords settings."""
    settings = db.get_settings() if hasattr(db, "get_settings") else None
    default_base = int(getattr(settings, "wakeup_points", 15) if settings else 15)
    base_points = (
        int(base_points_override)
        if base_points_override is not None and int(base_points_override) > 0
        else default_base
    )
    on_time_limit = str(getattr(settings, "wakeup_on_time_limit", "07:05") if settings else "07:05")
    default_bonus = int(getattr(settings, "wakeup_on_time_bonus", 5) if settings else 5)
    on_time = bool(completed_hm) and str(completed_hm) <= on_time_limit
    on_time_bonus = default_bonus if on_time and default_bonus > 0 else 0
    return {
        "base_points": base_points,
        "on_time_bonus": on_time_bonus,
        "total_points": base_points + on_time_bonus,
        "on_time": on_time,
        "on_time_limit": on_time_limit,
    }


class WakeUpLedgerReconciler:
    """Reconciles approved wake-up verifications into the authoritative score_events ledger."""

    def __init__(self, db: Any, scoring_engine: Any = None):
        self.db = db
        self.scoring_engine = scoring_engine

    @staticmethod
    def _parse_audit(raw: Any) -> Dict[str, Any]:
        if isinstance(raw, dict):
            return dict(raw)
        try:
            parsed = json.loads(raw or "{}")
            return parsed if isinstance(parsed, dict) else {}
        except Exception:
            return {}

    def find_existing_credit(
        self,
        conn: Any,
        account_id: str,
        date: str,
        is_dev_mode: bool = False,
        evidence_id: Optional[str] = None,
        submission_id: Optional[str] = None,
    ) -> Optional[Dict[str, Any]]:
        """Finds any existing positive wake-up proof credit matching idempotency key or evidence/submission."""
        dev_flag = 1 if is_dev_mode else 0
        idem_key = wakeup_idempotency_key(account_id, date)
        tx_id = wakeup_transaction_id(account_id, date, is_dev_mode)
        rows = conn.execute(
            """
            SELECT * FROM score_events
            WHERE date = ? AND is_dev_mode = ? AND points > 0
              AND event_type IN ('PROOF_APPROVED', 'WAKEUP_COMPLETED')
            ORDER BY timestamp ASC, rowid ASC
            """,
            (date, dev_flag),
        ).fetchall()
        for row in rows:
            d = dict(row)
            audit = self._parse_audit(d.get("audit_json"))
            row_idem = str(audit.get("idempotency_key") or "").strip()
            row_task = str(d.get("related_task_id") or "").strip()
            row_ev = str(d.get("evidence_id") or audit.get("evidence_id") or "").strip()
            row_sub = str(audit.get("submission_id") or "").strip()
            row_acc = str(audit.get("account_id") or "").strip()
            if d.get("event_id") == tx_id or row_idem == idem_key or row_task == idem_key:
                return d
            if evidence_id and row_ev == evidence_id:
                return d
            if submission_id and row_sub == submission_id:
                return d
            if row_task in ("WAKE_UP", "WAKEUP") and (not row_acc or row_acc == account_id):
                return d
        return None

    def verify_transaction_in_ledger(
        self,
        transaction_id: str,
        date: str,
        account_id: str = "user_lok",
        is_dev_mode: bool = False,
    ) -> Optional[Dict[str, Any]]:
        """Verifies on a fresh read that `transaction_id` actually exists in score_events."""
        if not transaction_id:
            return None
        dev_flag = 1 if is_dev_mode else 0
        with self.db._connect() as conn:
            row = conn.execute(
                """
                SELECT * FROM score_events
                WHERE event_id = ? AND date = ? AND is_dev_mode = ? AND points > 0
                """,
                (transaction_id, date, dev_flag),
            ).fetchone()
            if not row:
                return None
            d = dict(row)
            d["audit"] = self._parse_audit(d.get("audit_json"))
            d["verified"] = True
            return d

    def reconcile_and_credit_wakeup(
        self,
        date: str,
        account_id: str = "user_lok",
        evidence_id: Optional[str] = None,
        submission_id: Optional[str] = None,
        device_id: str = "android_lok_phone",
        completed_hm: str = "07:30",
        completed_ts: Optional[str] = None,
        validation_status: str = "APPROVED",
        points_override: Optional[int] = None,
        is_dev_mode: bool = False,
        include_on_time_bonus: bool = True,
        require_retained_proof: bool = True,
        audit_extra: Optional[Dict[str, Any]] = None,
        ledger_writer: Optional[Callable[[Dict[str, Any]], Dict[str, Any]]] = None,
    ) -> Dict[str, Any]:
        """Atomically credits wake-up points (idempotent by wakeup_award_<account_id>_<date>)
        and verifies the transaction exists in score_events.
        """
        clean_account = str(account_id or "user_lok").strip() or "user_lok"
        idem_key = wakeup_idempotency_key(clean_account, date)
        tx_id = wakeup_transaction_id(clean_account, date, is_dev_mode)
        bonus_tx_id = wakeup_bonus_transaction_id(clean_account, date, is_dev_mode)
        dev_flag = 1 if is_dev_mode else 0
        ts = completed_ts or f"{date} {completed_hm}:00"

        if is_dev_mode:
            return {
                "success": True,
                "status": "DEMO_NO_CREDIT",
                "ui_state": "DEMO_NO_CREDIT",
                "validation_status": str(validation_status).upper(),
                "points_credit_error": False,
                "recoverable": False,
                "transaction_verified": False,
                "transaction_id": None,
                "bonus_transaction_id": None,
                "idempotency_key": idem_key,
                "points_awarded": 0,
                "on_time_bonus": 0,
            }

        norm_val = str(validation_status or "").strip().upper()
        if norm_val != "APPROVED":
            return {
                "success": False,
                "status": STATUS_REJECTED if norm_val == "REJECTED" else norm_val or "NOT_APPROVED",
                "ui_state": STATUS_REJECTED if norm_val == "REJECTED" else norm_val or "NOT_APPROVED",
                "validation_status": norm_val or "NOT_APPROVED",
                "points_credit_error": False,
                "recoverable": False,
                "transaction_verified": False,
                "transaction_id": None,
                "bonus_transaction_id": None,
                "idempotency_key": idem_key,
                "points_awarded": 0,
                "on_time_bonus": 0,
                "message": "Points can only be credited after approved wake-up verification.",
            }

        self.db.ensure_daily_record(date, user_id=clean_account, is_dev_mode=is_dev_mode)

        if require_retained_proof:
            with self.db._connect() as conn:
                approved = conn.execute(
                    """
                    SELECT ef.file_path, ef.record_type, ef.sha256_hash, pr.status, pr.points_awarded
                    FROM proof_reviews pr
                    JOIN evidence_files ef ON ef.evidence_id = pr.evidence_id
                    WHERE pr.evidence_id = ? AND pr.status = 'APPROVED' AND ef.is_deleted = 0
                    """,
                    (evidence_id or "",),
                ).fetchone()
                if (
                    not approved
                    or not approved["file_path"]
                    or not is_valid_retained_proof_file(
                        approved["file_path"], approved["record_type"], approved["sha256_hash"]
                    )
                ):
                    return {
                        "success": False,
                        "status": STATUS_POINTS_CREDIT_RECONCILIATION_ERROR,
                        "ui_state": STATUS_APPROVED_POINTS_CREDIT_ERROR,
                        "validation_status": "APPROVED",
                        "points_credit_error": True,
                        "recoverable": True,
                        "recovery_action": "Retry Points Credit",
                        "transaction_verified": False,
                        "transaction_id": None,
                        "bonus_transaction_id": None,
                        "idempotency_key": idem_key,
                        "points_awarded": 0,
                        "on_time_bonus": 0,
                        "error": "MISSING_APPROVED_RETAINED_PROOF",
                        "message": "Wake-up approved, but retained approved evidence record is missing in ledger.",
                    }

        # Check idempotency before writing
        with self.db._connect() as conn:
            existing = self.find_existing_credit(
                conn,
                account_id=clean_account,
                date=date,
                is_dev_mode=is_dev_mode,
                evidence_id=evidence_id,
                submission_id=submission_id,
            )
            if existing:
                verified = self.verify_transaction_in_ledger(
                    existing["event_id"], date, clean_account, is_dev_mode
                )
                if verified:
                    bonus_verified = self.verify_transaction_in_ledger(
                        bonus_tx_id, date, clean_account, is_dev_mode
                    )
                    return {
                        "success": True,
                        "deduplicated": True,
                        "already_credited": True,
                        "status": STATUS_APPROVED_POINTS_CREDITED,
                        "ui_state": STATUS_APPROVED_POINTS_CREDITED,
                        "validation_status": "APPROVED",
                        "points_credit_error": False,
                        "recoverable": False,
                        "transaction_verified": True,
                        "transaction_id": verified["event_id"],
                        "bonus_transaction_id": bonus_verified["event_id"] if bonus_verified else None,
                        "idempotency_key": idem_key,
                        "points_awarded": int(verified["points"]),
                        "points_awarded_now": 0,
                        "on_time_bonus": int(bonus_verified["points"]) if bonus_verified else 0,
                        "evidence_id": verified.get("evidence_id") or evidence_id,
                        "submission_id": submission_id or "",
                    }

        pts_info = compute_wakeup_points(self.db, completed_hm, base_points_override=points_override)
        base_points = pts_info["base_points"]
        bonus_points = pts_info["on_time_bonus"] if include_on_time_bonus else 0
        rule_ver = self.db.get_current_rule_version(clean_account) if hasattr(self.db, "get_current_rule_version") else 1

        audit_payload: Dict[str, Any] = {
            "idempotency_key": idem_key,
            "transaction_id": tx_id,
            "account_id": clean_account,
            "evidence_id": evidence_id or "",
            "submission_id": submission_id or "",
            "camera_verified": True,
            "completed_hm": completed_hm,
            "on_time_bonus": bonus_points,
            "rule_version": rule_ver,
            "therefore": f"+{base_points} points",
        }
        if audit_extra:
            audit_payload.update(audit_extra)

        write_spec = {
            "event_id": tx_id,
            "bonus_event_id": bonus_tx_id,
            "idempotency_key": idem_key,
            "date": date,
            "account_id": clean_account,
            "evidence_id": evidence_id,
            "submission_id": submission_id,
            "device_id": device_id,
            "points": base_points,
            "bonus_points": bonus_points,
            "timestamp": ts,
            "rule_version": rule_ver,
            "audit": audit_payload,
        }

        write_error = ""
        try:
            if ledger_writer is not None:
                writer_res = ledger_writer(write_spec) or {}
                if writer_res.get("success") is False:
                    raise RuntimeError(writer_res.get("error") or "Ledger writer rejected transaction")
                if writer_res.get("transaction_id"):
                    tx_id = str(writer_res["transaction_id"])
            else:
                with self.db._connect() as conn:
                    conn.execute("BEGIN IMMEDIATE")
                    # Re-check inside exclusive lock
                    existing_locked = self.find_existing_credit(
                        conn,
                        account_id=clean_account,
                        date=date,
                        is_dev_mode=is_dev_mode,
                        evidence_id=evidence_id,
                        submission_id=submission_id,
                    )
                    if existing_locked:
                        tx_id = existing_locked["event_id"]
                    else:
                        conn.execute(
                            """
                            INSERT OR IGNORE INTO score_events (
                                event_id, date, is_dev_mode, timestamp, event_type,
                                device_id, description, points, rule_version, evidence_id,
                                related_task_id, audit_json
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                            (
                                tx_id,
                                date,
                                dev_flag,
                                ts,
                                ScoreEventType.PROOF_APPROVED.value,
                                device_id,
                                "Wake-up camera liveness verification and retained proof approved",
                                base_points,
                                rule_ver,
                                evidence_id,
                                idem_key,
                                json.dumps(audit_payload),
                            ),
                        )
                        if bonus_points > 0:
                            bonus_audit = {
                                "idempotency_key": f"{idem_key}_bonus",
                                "parent_idempotency_key": idem_key,
                                "transaction_id": bonus_tx_id,
                                "account_id": clean_account,
                                "evidence_id": evidence_id or "",
                                "submission_id": submission_id or "",
                                "Target": getattr(self.db.get_settings(), "wakeup_time", "07:00"),
                                "On_Time_Threshold": pts_info["on_time_limit"],
                                "Actual_Completion": completed_hm,
                                "Device": device_id,
                                "Therefore": f"+{bonus_points} ON-TIME BONUS",
                            }
                            conn.execute(
                                """
                                INSERT OR IGNORE INTO score_events (
                                    event_id, date, is_dev_mode, timestamp, event_type,
                                    device_id, description, points, rule_version, evidence_id,
                                    related_task_id, audit_json
                                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                """,
                                (
                                    bonus_tx_id,
                                    date,
                                    dev_flag,
                                    ts,
                                    ScoreEventType.WAKEUP_ON_TIME_BONUS.value,
                                    device_id,
                                    f"On-time wake-up bonus (completed {completed_hm} <= {pts_info['on_time_limit']})",
                                    bonus_points,
                                    rule_ver,
                                    evidence_id,
                                    f"task_{date}_{dev_flag}_WAKEUP",
                                    json.dumps(bonus_audit),
                                ),
                            )

                if self.scoring_engine is not None and hasattr(self.scoring_engine, "recalculate_daily_score"):
                    self.scoring_engine.recalculate_daily_score(date, user_id=clean_account, is_dev_mode=is_dev_mode)
        except Exception as exc:
            write_error = str(exc) or exc.__class__.__name__
            logger.error("Wake-up ledger write failed (%s/%s): %s", clean_account, date, write_error)

        # Mandatory non-negotiable reconciliation check: transaction ID MUST exist in ledger
        verified_tx = None if write_error else self.verify_transaction_in_ledger(
            tx_id, date, clean_account, is_dev_mode
        )
        if write_error or not verified_tx:
            err_detail = write_error or f"Ledger verification failed: transaction {tx_id} not found in score_events"
            try:
                with self.db._connect() as conn:
                    conn.execute(
                        "UPDATE wake_up_sessions SET checklist_state = ? WHERE date = ? AND is_dev_mode = ?",
                        (STATUS_POINTS_CREDIT_RECONCILIATION_ERROR, date, dev_flag),
                    )
            except Exception:
                pass
            if hasattr(self.db, "log_event"):
                try:
                    self.db.log_event(
                        date=date,
                        event_code=STATUS_POINTS_CREDIT_RECONCILIATION_ERROR,
                        device_id=device_id,
                        details={
                            "idempotency_key": idem_key,
                            "expected_transaction_id": tx_id,
                            "evidence_id": evidence_id,
                            "error": err_detail,
                        },
                        is_dev_mode=is_dev_mode,
                        timestamp=ts,
                    )
                except Exception:
                    pass
            return {
                "success": False,
                "status": STATUS_POINTS_CREDIT_RECONCILIATION_ERROR,
                "ui_state": STATUS_APPROVED_POINTS_CREDIT_ERROR,
                "validation_status": "APPROVED",
                "points_credit_error": True,
                "recoverable": True,
                "recovery_action": "Retry Points Credit",
                "transaction_verified": False,
                "transaction_id": None,
                "bonus_transaction_id": None,
                "idempotency_key": idem_key,
                "points_awarded": 0,
                "points_awarded_now": 0,
                "expected_points": base_points,
                "on_time_bonus": 0,
                "error": err_detail,
                "message": (
                    f"Wake-up approved, but points ledger credit could not be verified ({err_detail}). "
                    "Use 'Retry Points Credit' to recover."
                ),
            }

        bonus_verified = self.verify_transaction_in_ledger(bonus_tx_id, date, clean_account, is_dev_mode)
        verified_pts = int(verified_tx["points"])
        verified_bonus = int(bonus_verified["points"]) if bonus_verified else 0
        return {
            "success": True,
            "deduplicated": False,
            "already_credited": False,
            "status": STATUS_APPROVED_POINTS_CREDITED,
            "ui_state": STATUS_APPROVED_POINTS_CREDITED,
            "validation_status": "APPROVED",
            "points_credit_error": False,
            "recoverable": False,
            "transaction_verified": True,
            "transaction_id": verified_tx["event_id"],
            "bonus_transaction_id": bonus_verified["event_id"] if bonus_verified else None,
            "idempotency_key": idem_key,
            "points_awarded": verified_pts,
            "points_awarded_now": verified_pts,
            "on_time_bonus": verified_bonus,
            "evidence_id": verified_tx.get("evidence_id") or evidence_id,
            "submission_id": submission_id or "",
        }
