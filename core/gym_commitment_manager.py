"""
StrictRecords — Gym Commitment & Mandatory Evidence Enforcement Manager
=======================================================================
Implements the authoritative Gym Mode commitment lifecycle and enforcement rules:
  1. Persistent Gym Commitment record on Gym Mode activation / confirmation.
  2. Mandatory Evidence requirement (photos, workout logs, wearable records).
  3. Strict No-Evidence Penalty:
     - Deduct exactly 1 heart from lives_balance.
     - Deduct exactly 5 points (score_events).
     - Reason: GYM_NO_EVIDENCE.
     - Status: FAILED_NO_EVIDENCE.
     - Atomic, idempotent points-and-hearts ledger transaction (applied at most once).
  4. Authoritative server timestamps and deadline evaluation (Asia/Kolkata).
  5. Distinction of missing evidence from technical failures (PENDING_SYNC, PENDING_REVIEW).
  6. Authorized cancellation before deadline (CANCELLED_WITH_AUTHORIZATION).
  7. Cross-device synchronization and dashboard notifications.
"""

from __future__ import annotations

import contextlib
import hashlib
import json
import logging
import uuid
from datetime import datetime, timedelta
from typing import Any, Dict, List, Optional, Tuple

from core.models import ScoreEventType
from core.time_window_engine import IST, iso_to_dt, now_ist

logger = logging.getLogger("GymCommitmentManager")

# Commitment & Evidence Statuses
STATUS_GYM_SCHEDULED = "GYM_SCHEDULED"
STATUS_GYM_ACTIVE = "GYM_ACTIVE"
STATUS_EVIDENCE_PENDING = "EVIDENCE_PENDING"
STATUS_EVIDENCE_SUBMITTED = "EVIDENCE_SUBMITTED"
STATUS_EVIDENCE_VERIFIED = "EVIDENCE_VERIFIED"
STATUS_FAILED_NO_EVIDENCE = "FAILED_NO_EVIDENCE"
STATUS_CANCELLED_WITH_AUTHORIZATION = "CANCELLED_WITH_AUTHORIZATION"
STATUS_PENDING_SYNC = "PENDING_SYNC"
STATUS_PENDING_REVIEW = "PENDING_REVIEW"
STATUS_REJECTED = "REJECTED"

# Standard Dashboard Messages
MSG_BEFORE_GYM = "Gym Mode activated. Your workout evidence is required."
MSG_DURING_ACTIVITY = "Gym commitment active. Evidence submission pending."
MSG_SUBMITTED = "Gym evidence submitted successfully."
MSG_FAILED_NO_EVIDENCE = "Gym commitment failed. 1 heart and 5 points deducted due to missing evidence."
MSG_CANCELLED = "Gym commitment cancelled with authorization."
MSG_PENDING_SYNC = "Gym evidence upload pending sync due to connection."
MSG_PENDING_REVIEW = "Gym evidence submitted. AI validation in progress."
MSG_NO_COMMITMENT = "No active gym commitment."

# Enforcement Penalties
PENALTY_HEARTS = 1
PENALTY_POINTS = 5
PENALTY_REASON = "GYM_NO_EVIDENCE"


class GymCommitmentManager:
    """Authoritative controller for persistent Gym Commitments, evidence tracking, and penalties."""

    def __init__(self, db):
        self.db = db

    @staticmethod
    def ensure_schema(conn):
        """Ensures the required tables and indexes exist for Gym Commitments."""
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gym_commitments (
                commitment_id TEXT PRIMARY KEY,
                account_id TEXT NOT NULL DEFAULT 'user_lok',
                device_id TEXT NOT NULL DEFAULT 'windows_lok_pc',
                gym_activity_id TEXT NOT NULL,
                session_id TEXT,
                scheduled_date TEXT NOT NULL,
                start_time TEXT NOT NULL,
                end_time TEXT NOT NULL,
                activation_timestamp TEXT NOT NULL,
                evidence_deadline TEXT NOT NULL,
                evidence_deadline_ms INTEGER NOT NULL,
                commitment_status TEXT NOT NULL DEFAULT 'GYM_ACTIVE',
                evidence_status TEXT NOT NULL DEFAULT 'EVIDENCE_PENDING',
                penalty_transaction_status TEXT NOT NULL DEFAULT 'NOT_APPLICABLE',
                points_deducted INTEGER NOT NULL DEFAULT 0,
                hearts_deducted INTEGER NOT NULL DEFAULT 0,
                penalty_applied_at TEXT,
                penalty_event_id TEXT,
                evidence_id TEXT,
                cancellation_reason TEXT,
                failure_reason TEXT,
                notes TEXT,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );
            """
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_gym_comm_acct_date ON gym_commitments(account_id, scheduled_date);")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_gym_comm_status ON gym_commitments(commitment_status, evidence_status);")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_gym_comm_deadline ON gym_commitments(evidence_deadline_ms, commitment_status);")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_gym_comm_act ON gym_commitments(gym_activity_id);")

        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gym_penalty_transactions (
                transaction_id TEXT PRIMARY KEY,
                commitment_id TEXT NOT NULL UNIQUE,
                account_id TEXT NOT NULL,
                device_id TEXT NOT NULL,
                scheduled_date TEXT NOT NULL,
                penalty_type TEXT NOT NULL DEFAULT 'GYM_NO_EVIDENCE',
                points_deducted INTEGER NOT NULL DEFAULT 5,
                hearts_deducted INTEGER NOT NULL DEFAULT 1,
                score_event_id TEXT NOT NULL,
                previous_hearts INTEGER NOT NULL,
                new_hearts INTEGER NOT NULL,
                previous_score INTEGER NOT NULL,
                new_score INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'CONFIRMED',
                timestamp TEXT NOT NULL,
                created_at TEXT NOT NULL
            );
            """
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_gym_pen_commit ON gym_penalty_transactions(commitment_id);")

        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gym_evidence_submissions (
                submission_id TEXT PRIMARY KEY,
                commitment_id TEXT NOT NULL,
                account_id TEXT NOT NULL,
                device_id TEXT NOT NULL,
                evidence_type TEXT NOT NULL DEFAULT 'PHOTO',
                evidence_id TEXT,
                file_path TEXT,
                sha256_hash TEXT,
                wearable_workout_id TEXT,
                status TEXT NOT NULL DEFAULT 'SUBMITTED',
                rejection_reason TEXT,
                submitted_at TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );
            """
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_gym_ev_commit ON gym_evidence_submissions(commitment_id);")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_gym_ev_sha ON gym_evidence_submissions(sha256_hash);")

    @contextlib.contextmanager
    def _get_connection(self, conn=None):
        if conn is not None:
            yield conn
        else:
            with self.db._connect() as c:
                yield c

    def create_or_activate_commitment(
        self,
        account_id: str,
        gym_activity_id: str,
        session_id: Optional[str] = None,
        scheduled_date: Optional[str] = None,
        device_id: str = "windows_lok_pc",
        start_time: Optional[str] = None,
        end_time: Optional[str] = None,
        activation_timestamp: Optional[str] = None,
        deadline_iso: Optional[str] = None,
        dt: Optional[datetime] = None,
        conn: Optional[Any] = None,
    ) -> Dict[str, Any]:
        """
        Creates or updates a persistent Gym Commitment when Gym Mode is activated / confirmed.
        """
        eval_now = (dt or now_ist()).astimezone(IST)
        act_ts = activation_timestamp or eval_now.isoformat()
        date_str = scheduled_date or eval_now.strftime("%Y-%m-%d")

        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)

            # Check existing commitment by account & activity
            existing = connection.execute(
                "SELECT * FROM gym_commitments WHERE account_id = ? AND gym_activity_id = ?",
                (account_id, gym_activity_id),
            ).fetchone()

            if existing:
                row = dict(existing)
                # If already active, update session_id and timestamp if needed
                if row["commitment_status"] in (STATUS_GYM_ACTIVE, STATUS_EVIDENCE_PENDING, STATUS_GYM_SCHEDULED):
                    connection.execute(
                        """
                        UPDATE gym_commitments
                        SET session_id = COALESCE(?, session_id),
                            activation_timestamp = COALESCE(?, activation_timestamp),
                            commitment_status = ?,
                            updated_at = ?
                        WHERE commitment_id = ?
                        """,
                        (session_id, act_ts, STATUS_GYM_ACTIVE, eval_now.isoformat(), row["commitment_id"]),
                    )
                    row["commitment_status"] = STATUS_GYM_ACTIVE
                    row["session_id"] = session_id or row["session_id"]
                return row

            # Query activity details from scheduled_activities if available
            act_row = connection.execute(
                "SELECT * FROM scheduled_activities WHERE account_id = ? AND activity_id = ?",
                (account_id, gym_activity_id),
            ).fetchone()

            st_time = start_time or (act_row["scheduled_time"] if act_row and act_row["scheduled_time"] else "17:00")
            ed_time = end_time or (act_row["window_start"] if act_row and act_row["window_start"] else "18:30")

            # Determine authoritative evidence deadline
            if deadline_iso:
                final_deadline_iso = deadline_iso
                final_deadline_dt = iso_to_dt(deadline_iso)
            elif act_row and act_row["window_end"]:
                final_deadline_iso = act_row["window_end"]
                final_deadline_dt = iso_to_dt(act_row["window_end"])
            else:
                # Default: 60 minutes after scheduled end time (or 20:30 IST)
                try:
                    if "T" in ed_time:
                        base_dt = iso_to_dt(ed_time)
                    else:
                        parts = ed_time.split(":")
                        base_dt = eval_now.replace(hour=int(parts[0]), minute=int(parts[1]), second=0, microsecond=0)
                    final_deadline_dt = base_dt + timedelta(minutes=30)
                except Exception:
                    final_deadline_dt = eval_now.replace(hour=20, minute=30, second=0, microsecond=0)
                final_deadline_iso = final_deadline_dt.isoformat()

            deadline_ms = int(final_deadline_dt.timestamp() * 1000)
            commitment_id = f"gym_commit_{account_id}_{gym_activity_id}"

            connection.execute(
                """
                INSERT INTO gym_commitments (
                    commitment_id, account_id, device_id, gym_activity_id, session_id,
                    scheduled_date, start_time, end_time, activation_timestamp,
                    evidence_deadline, evidence_deadline_ms, commitment_status,
                    evidence_status, penalty_transaction_status, points_deducted,
                    hearts_deducted, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?)
                """,
                (
                    commitment_id, account_id, device_id, gym_activity_id, session_id,
                    date_str, st_time, ed_time, act_ts, final_deadline_iso, deadline_ms,
                    STATUS_GYM_ACTIVE, STATUS_EVIDENCE_PENDING, "NOT_APPLICABLE",
                    eval_now.isoformat(), eval_now.isoformat(),
                ),
            )

            row = connection.execute(
                "SELECT * FROM gym_commitments WHERE commitment_id = ?",
                (commitment_id,),
            ).fetchone()
            return dict(row)


    def get_commitment(
        self,
        commitment_id_or_activity_id: str,
        account_id: str = "user_lok",
        conn: Optional[Any] = None,
    ) -> Optional[Dict[str, Any]]:
        """Retrieves commitment by commitment_id or gym_activity_id."""
        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)
            row = connection.execute(
                """
                SELECT * FROM gym_commitments
                WHERE (commitment_id = ? OR gym_activity_id = ?) AND account_id = ?
                ORDER BY created_at DESC LIMIT 1
                """,
                (commitment_id_or_activity_id, commitment_id_or_activity_id, account_id),
            ).fetchone()
            return dict(row) if row else None


    def get_active_commitment(
        self,
        account_id: str = "user_lok",
        date: Optional[str] = None,
        conn: Optional[Any] = None,
    ) -> Optional[Dict[str, Any]]:
        """Retrieves the active gym commitment for the given date (default today)."""
        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)
            target_date = date or now_ist().strftime("%Y-%m-%d")
            row = connection.execute(
                """
                SELECT * FROM gym_commitments
                WHERE account_id = ? AND scheduled_date = ?
                  AND commitment_status NOT IN ('CANCELLED_WITH_AUTHORIZATION')
                ORDER BY created_at DESC LIMIT 1
                """,
                (account_id, target_date),
            ).fetchone()
            return dict(row) if row else None


    def submit_evidence(
        self,
        commitment_id_or_activity_id: str,
        account_id: str = "user_lok",
        evidence_id: Optional[str] = None,
        file_path: Optional[str] = None,
        sha256_hash: Optional[str] = None,
        evidence_type: str = "PHOTO",
        wearable_workout_id: Optional[str] = None,
        device_id: str = "windows_lok_pc",
        is_offline: bool = False,
        sync_failed: bool = False,
        ai_pending: bool = True,
        dt: Optional[datetime] = None,
        conn: Optional[Any] = None,
    ) -> Dict[str, Any]:
        """
        Submits gym evidence (photo, workout log, or wearable record) against a commitment.
        Enforces:
        - Association with correct commitment ID and date.
        - Rejection of duplicate or stale evidence hashes from prior commitments.
        - Preservation of PENDING_SYNC on technical upload failures.
        - PENDING_REVIEW when awaiting AI validation.
        """
        eval_now = (dt or now_ist()).astimezone(IST)
        now_ts = eval_now.isoformat()
        now_ms = int(eval_now.timestamp() * 1000)

        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)
            commit = self.get_commitment(commitment_id_or_activity_id, account_id, conn=connection)
            if not commit:
                return {
                    "success": False,
                    "code": "COMMITMENT_NOT_FOUND",
                    "error": "No gym commitment found for the specified identifier.",
                }

            if commit["commitment_status"] == STATUS_CANCELLED_WITH_AUTHORIZATION:
                return {
                    "success": False,
                    "code": "COMMITMENT_CANCELLED",
                    "error": "This gym commitment was already cancelled with authorization.",
                }

            # Duplicate / Stale Evidence Hash Check
            if sha256_hash:
                prior_dup = connection.execute(
                    """
                    SELECT s.*, c.scheduled_date FROM gym_evidence_submissions s
                    JOIN gym_commitments c ON c.commitment_id = s.commitment_id
                    WHERE s.sha256_hash = ? AND s.commitment_id != ? AND s.account_id = ?
                    """,
                    (sha256_hash, commit["commitment_id"], account_id),
                ).fetchone()
                if prior_dup:
                    return {
                        "success": False,
                        "code": "DUPLICATE_STALE_EVIDENCE",
                        "error": f"This evidence was previously submitted for commitment on {prior_dup['scheduled_date']}. Duplicate or stale evidence is rejected.",
                    }

            # Check if deadline already passed AND already penalized
            if commit["commitment_status"] == STATUS_FAILED_NO_EVIDENCE:
                return {
                    "success": False,
                    "code": "DEADLINE_EXPIRED",
                    "error": "Evidence submission deadline has expired. Commitment was already penalized.",
                    "commitment": commit,
                }

            # Determine submission status
            sub_id = f"sub_{uuid.uuid4().hex[:16]}"
            ev_id = evidence_id or f"ev_{uuid.uuid4().hex[:16]}"

            if sync_failed or is_offline:
                submission_status = STATUS_PENDING_SYNC
                target_commit_status = STATUS_PENDING_SYNC
                target_ev_status = STATUS_PENDING_SYNC
                msg = MSG_PENDING_SYNC
            elif ai_pending:
                submission_status = STATUS_PENDING_REVIEW
                target_commit_status = STATUS_PENDING_REVIEW
                target_ev_status = STATUS_PENDING_REVIEW
                msg = MSG_SUBMITTED
            else:
                submission_status = STATUS_EVIDENCE_SUBMITTED
                target_commit_status = STATUS_EVIDENCE_SUBMITTED
                target_ev_status = STATUS_EVIDENCE_SUBMITTED
                msg = MSG_SUBMITTED

            # Record in gym_evidence_submissions
            connection.execute(
                """
                INSERT INTO gym_evidence_submissions (
                    submission_id, commitment_id, account_id, device_id, evidence_type,
                    evidence_id, file_path, sha256_hash, wearable_workout_id, status,
                    submitted_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    sub_id, commit["commitment_id"], account_id, device_id, evidence_type,
                    ev_id, file_path, sha256_hash, wearable_workout_id, submission_status,
                    now_ts, now_ts, now_ts,
                ),
            )

            # Update gym_commitments
            connection.execute(
                """
                UPDATE gym_commitments
                SET commitment_status = ?,
                    evidence_status = ?,
                    evidence_id = COALESCE(?, evidence_id),
                    updated_at = ?
                WHERE commitment_id = ?
                """,
                (target_commit_status, target_ev_status, ev_id, now_ts, commit["commitment_id"]),
            )

            updated = self.get_commitment(commit["commitment_id"], account_id, conn=connection)

            ret_res = {
                "success": True,
                "submission_id": sub_id,
                "evidence_id": ev_id,
                "commitment_id": commit["commitment_id"],
                "status": target_commit_status,
                "evidence_status": target_ev_status,
                "message": msg,
                "commitment": updated,
            }

        try:
            from core.health_maintenance_engine import HealthMaintenanceEngine
            HealthMaintenanceEngine.get_instance(self.db).sync_gym_session_to_health(
                date_str=commit.get("scheduled_date") or date.today().isoformat(),
                account_id=account_id,
                session_id=commit.get("session_id") or commit["commitment_id"],
                exercise_name=commit.get("session_id") or "Gym Commitment",
                duration_minutes=45.0,
                active_calories_burned=45.0 * 6.5,
                calories_source="ESTIMATED",
                start_time=commit.get("start_time"),
                end_time=commit.get("end_time"),
                photo_paths=[file_path] if file_path else [],
                source_record_id=commit["commitment_id"],
                completion_status=target_commit_status,
                device_id=device_id,
                ai_validation_status="PENDING" if ai_pending else "APPROVED",
            )
        except Exception as _gym_sync_exc:
            logger.warning("Gym commitment sync to health error: %s", _gym_sync_exc)

        return ret_res


    def resolve_evidence_review(
        self,
        commitment_id_or_activity_id: str,
        evidence_id: str,
        review_status: str,
        reviewed_by: Optional[str] = None,
        reason_category: Optional[str] = None,
        dt: Optional[datetime] = None,
        conn: Optional[Any] = None,
    ) -> Dict[str, Any]:
        """
        Updates commitment and evidence submission following AI or Admin validation.
        Critical rule (Section 5):
        If an image is rejected by AI, follow existing gym evidence rejection policy.
        Do NOT classify it as zero submissions or automatically apply the no-evidence penalty.
        """
        eval_now = (dt or now_ist()).astimezone(IST)
        now_ts = eval_now.isoformat()

        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)
            commit = self.get_commitment(commitment_id_or_activity_id, conn=connection)
            if not commit:
                return {"success": False, "error": "Commitment not found"}

            clean_st = str(review_status).strip().upper()
            if clean_st in ("APPROVED", "VERIFIED"):
                new_commit_status = STATUS_EVIDENCE_VERIFIED
                new_ev_status = STATUS_EVIDENCE_VERIFIED
            elif clean_st in ("REJECTED", "FAILED"):
                # Evidence was submitted, but failed quality/verification
                new_commit_status = STATUS_REJECTED
                new_ev_status = STATUS_REJECTED
            else:
                new_commit_status = STATUS_PENDING_REVIEW
                new_ev_status = STATUS_PENDING_REVIEW

            connection.execute(
                """
                UPDATE gym_evidence_submissions
                SET status = ?, rejection_reason = ?, updated_at = ?
                WHERE evidence_id = ? OR commitment_id = ?
                """,
                (new_ev_status, reason_category or "", now_ts, evidence_id, commit["commitment_id"]),
            )

            connection.execute(
                """
                UPDATE gym_commitments
                SET commitment_status = ?,
                    evidence_status = ?,
                    failure_reason = CASE WHEN ? = 'REJECTED' THEN ? ELSE failure_reason END,
                    updated_at = ?
                WHERE commitment_id = ?
                """,
                (new_commit_status, new_ev_status, clean_st, reason_category or "AI_REJECTED", now_ts, commit["commitment_id"]),
            )

            updated = self.get_commitment(commit["commitment_id"], conn=connection)
            return {"success": True, "commitment": updated}


    def cancel_commitment_with_authorization(
        self,
        commitment_id_or_activity_id: str,
        account_id: str = "user_lok",
        reason: str = "Authorized cancellation by administrator or user before deadline.",
        actor: str = "admin",
        dt: Optional[datetime] = None,
        conn: Optional[Any] = None,
    ) -> Dict[str, Any]:
        """
        Explicitly authorized cancellation before deadline.
        Guarantees that no-evidence penalty is NOT applied.
        """
        eval_now = (dt or now_ist()).astimezone(IST)
        now_ts = eval_now.isoformat()

        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)
            commit = self.get_commitment(commitment_id_or_activity_id, account_id, conn=connection)
            if not commit:
                return {"success": False, "code": "COMMITMENT_NOT_FOUND", "error": "Commitment not found."}

            if commit["commitment_status"] == STATUS_FAILED_NO_EVIDENCE:
                return {
                    "success": False,
                    "code": "ALREADY_FINALIZED",
                    "error": "Commitment deadline has already expired and penalty was applied.",
                }

            connection.execute(
                """
                UPDATE gym_commitments
                SET commitment_status = ?,
                    penalty_transaction_status = 'EXCUSED',
                    cancellation_reason = ?,
                    updated_at = ?
                WHERE commitment_id = ?
                """,
                (STATUS_CANCELLED_WITH_AUTHORIZATION, f"{actor}: {reason}", now_ts, commit["commitment_id"]),
            )

            updated = self.get_commitment(commit["commitment_id"], account_id, conn=connection)

            return {
                "success": True,
                "commitment_id": commit["commitment_id"],
                "status": STATUS_CANCELLED_WITH_AUTHORIZATION,
                "message": MSG_CANCELLED,
                "commitment": updated,
            }


    def evaluate_deadlines(
        self,
        account_id: str = "user_lok",
        dt: Optional[datetime] = None,
        conn: Optional[Any] = None,
    ) -> List[Dict[str, Any]]:
        """
        Evaluates deadlines for active gym commitments.
        Enforces the mandatory evidence rule:
        - If deadline has expired with ABSOLUTELY NO evidence submitted:
          * Deducts exactly 1 heart from gym_mode_state.lives_balance.
          * Deducts exactly 5 points in score_events.
          * Records atomic transaction in gym_penalty_transactions.
          * Marks commitment as FAILED_NO_EVIDENCE.
          * Applied only once per gym commitment (idempotent).
        - If evidence was submitted, awaiting AI (PENDING_REVIEW), pending sync (PENDING_SYNC),
          or cancelled with authorization: NO penalty is applied.
        - If deadline has not expired yet: NO penalty is applied.
        """
        eval_now = (dt or now_ist()).astimezone(IST)
        now_ms = int(eval_now.timestamp() * 1000)
        now_ts = eval_now.isoformat()

        evaluated_results = []
        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)

            # Query all commitments that are active or pending evaluation
            rows = connection.execute(
                """
                SELECT * FROM gym_commitments
                WHERE account_id = ?
                  AND commitment_status NOT IN ('CANCELLED_WITH_AUTHORIZATION', 'FAILED_NO_EVIDENCE')
                """,
                (account_id,),
            ).fetchall()

            for r in rows:
                commit = dict(r)
                cid = commit["commitment_id"]
                deadline_ms = commit["evidence_deadline_ms"]

                # 1. Has the deadline expired?
                if now_ms < deadline_ms:
                    # Deadline still in future; preserve active commitment
                    evaluated_results.append({
                        "commitment_id": cid,
                        "status": commit["commitment_status"],
                        "action": "PENDING_DEADLINE",
                        "remaining_seconds": max(0, int((deadline_ms - now_ms) / 1000)),
                    })
                    continue

                # 2. Check for submitted evidence across all sources
                # (photo evidence submissions, proof_reviews, wearable records, scheduled_activities)
                ev_sub = connection.execute(
                    "SELECT * FROM gym_evidence_submissions WHERE commitment_id = ? ORDER BY created_at DESC LIMIT 1",
                    (cid,),
                ).fetchone()

                has_ev_sub = bool(ev_sub)
                ev_status = ev_sub["status"] if ev_sub else commit["evidence_status"]

                # Check wearable workout records for the same date and user
                wearable_row = connection.execute(
                    """
                    SELECT * FROM health_gym_workouts
                    WHERE account_id = ? AND date = ? AND is_deduplicated_shadow = 0
                    LIMIT 1
                    """,
                    (account_id, commit["scheduled_date"]),
                ).fetchone()

                # Check scheduled_activities submitted_at or proof_reviews
                act_row = connection.execute(
                    """
                    SELECT * FROM scheduled_activities
                    WHERE account_id = ? AND activity_id = ? AND (status IN ('SUBMITTED','VERIFIED','APPROVED','COMPLETED') OR submitted_at IS NOT NULL)
                    """,
                    (account_id, commit["gym_activity_id"]),
                ).fetchone()

                # Check proof_reviews
                review_row = connection.execute(
                    """
                    SELECT * FROM proof_reviews
                    WHERE user_id = ? AND date = ? AND UPPER(task_code) = 'GYM'
                    LIMIT 1
                    """,
                    (account_id, commit["scheduled_date"]),
                ).fetchone()

                # Classification of evidence presence:
                if ev_status == STATUS_PENDING_SYNC or (has_ev_sub and ev_sub["status"] == STATUS_PENDING_SYNC):
                    # Technical upload failure / offline queue. NOT user non-submission!
                    connection.execute(
                        "UPDATE gym_commitments SET commitment_status = ?, evidence_status = ?, updated_at = ? WHERE commitment_id = ?",
                        (STATUS_PENDING_SYNC, STATUS_PENDING_SYNC, now_ts, cid),
                    )
                    evaluated_results.append({
                        "commitment_id": cid,
                        "status": STATUS_PENDING_SYNC,
                        "action": "HOLD_FOR_SYNC",
                        "reason": "Preserving evidence queue; technical upload failure is not user non-submission.",
                    })
                    continue

                if (
                    has_ev_sub
                    or wearable_row
                    or act_row
                    or review_row
                    or ev_status in (STATUS_EVIDENCE_SUBMITTED, STATUS_PENDING_REVIEW, STATUS_EVIDENCE_VERIFIED, STATUS_REJECTED)
                ):
                    # User DID submit evidence!
                    if review_row and review_row["status"] in ("APPROVED", "VERIFIED"):
                        final_st = STATUS_EVIDENCE_VERIFIED
                    elif ev_status == STATUS_REJECTED or (review_row and review_row["status"] == "REJECTED"):
                        # Rejected under existing policy — NOT a zero submission
                        final_st = STATUS_REJECTED
                    elif ev_status == STATUS_EVIDENCE_VERIFIED:
                        final_st = STATUS_EVIDENCE_VERIFIED
                    elif ev_status == STATUS_EVIDENCE_SUBMITTED:
                        final_st = STATUS_EVIDENCE_SUBMITTED
                    else:
                        # Submitted, pending review
                        final_st = STATUS_PENDING_REVIEW

                    connection.execute(
                        "UPDATE gym_commitments SET commitment_status = ?, evidence_status = ?, updated_at = ? WHERE commitment_id = ?",
                        (final_st, final_st, now_ts, cid),
                    )
                    evaluated_results.append({
                        "commitment_id": cid,
                        "status": final_st,
                        "action": "EVIDENCE_SUBMITTED_NO_PENALTY",
                        "reason": "Evidence was submitted within or before deadline.",
                    })
                    continue

                # 3. ABSOLUTELY NO EVIDENCE SUBMITTED BY DEADLINE
                # Apply atomic, idempotent penalty transaction: 1 heart + 5 points
                penalty_res = self._apply_no_evidence_penalty(connection, commit, eval_now)
                evaluated_results.append(penalty_res)

            return evaluated_results


    def _apply_no_evidence_penalty(
        self,
        connection: Any,
        commit: Dict[str, Any],
        eval_now: datetime,
    ) -> Dict[str, Any]:
        """
        Executes the atomic, idempotent 1-heart and 5-points deduction for zero evidence submission.
        Guaranteed to execute exactly once per commitment.
        """
        cid = commit["commitment_id"]
        account_id = commit["account_id"]
        date_str = commit["scheduled_date"]
        device_id = commit["device_id"]
        now_ts = eval_now.isoformat()

        # Idempotency check 1: check gym_penalty_transactions table
        existing_tx = connection.execute(
            "SELECT * FROM gym_penalty_transactions WHERE commitment_id = ?",
            (cid,),
        ).fetchone()

        if existing_tx:
            # Already penalized! Do not duplicate
            connection.execute(
                """
                UPDATE gym_commitments
                SET commitment_status = ?,
                    evidence_status = ?,
                    penalty_transaction_status = 'DEDUCTED',
                    points_deducted = 5,
                    hearts_deducted = 1,
                    updated_at = ?
                WHERE commitment_id = ?
                """,
                (STATUS_FAILED_NO_EVIDENCE, STATUS_FAILED_NO_EVIDENCE, now_ts, cid),
            )
            return {
                "commitment_id": cid,
                "status": STATUS_FAILED_NO_EVIDENCE,
                "action": "PENALTY_ALREADY_APPLIED",
                "transaction_id": existing_tx["transaction_id"],
                "points_deducted": 5,
                "hearts_deducted": 1,
                "deduplicated": True,
            }

        # Retrieve current hearts/lives balance
        lives_row = connection.execute(
            "SELECT lives_balance FROM gym_mode_state WHERE account_id = ?",
            (account_id,),
        ).fetchone()
        prev_hearts = lives_row[0] if lives_row else 3
        new_hearts = max(0, prev_hearts - PENALTY_HEARTS)

        # 1. Deduct exactly 1 heart from gym_mode_state
        if lives_row:
            connection.execute(
                "UPDATE gym_mode_state SET lives_balance = ?, updated_at = ? WHERE account_id = ?",
                (new_hearts, now_ts, account_id),
            )
        else:
            connection.execute(
                "INSERT INTO gym_mode_state(account_id, lives_balance, last_reset_week, last_reset_time_ms, updated_at) VALUES(?, ?, '', 0, ?)",
                (account_id, new_hearts, now_ts),
            )

        # 2. Deduct exactly 5 points in score_events
        score_event_id = f"se_gym_no_ev_{cid}"
        rule_version = 1
        if hasattr(self.db, "get_current_rule_version"):
            try:
                rule_version = self.db.get_current_rule_version()
            except Exception:
                pass

        audit_data = {
            "commitment_id": cid,
            "gym_activity_id": commit["gym_activity_id"],
            "reason": PENALTY_REASON,
            "points_deducted": PENALTY_POINTS,
            "hearts_deducted": PENALTY_HEARTS,
            "previous_hearts": prev_hearts,
            "new_hearts": new_hearts,
            "applied_at": now_ts,
        }

        connection.execute(
            """
            INSERT OR IGNORE INTO score_events (
                event_id, date, is_dev_mode, timestamp, event_type,
                device_id, description, points, rule_version,
                related_task_id, audit_json
            ) VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                score_event_id, date_str, now_ts, PENALTY_REASON,
                device_id, MSG_FAILED_NO_EVIDENCE, -PENALTY_POINTS,
                rule_version, commit["gym_activity_id"], json.dumps(audit_data),
            ),
        )

        # 3. Insert atomic ledger record in gym_penalty_transactions
        tx_id = f"gptx_{cid}"
        connection.execute(
            """
            INSERT INTO gym_penalty_transactions (
                transaction_id, commitment_id, account_id, device_id,
                scheduled_date, penalty_type, points_deducted, hearts_deducted,
                score_event_id, previous_hearts, new_hearts, previous_score,
                new_score, status, timestamp, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 'CONFIRMED', ?, ?)
            """,
            (
                tx_id, cid, account_id, device_id, date_str,
                PENALTY_REASON, PENALTY_POINTS, PENALTY_HEARTS,
                score_event_id, prev_hearts, new_hearts, now_ts, now_ts,
            ),
        )

        # 4. Update gym_commitments record
        connection.execute(
            """
            UPDATE gym_commitments
            SET commitment_status = ?,
                evidence_status = ?,
                penalty_transaction_status = 'DEDUCTED',
                points_deducted = ?,
                hearts_deducted = ?,
                penalty_applied_at = ?,
                penalty_event_id = ?,
                failure_reason = ?,
                updated_at = ?
            WHERE commitment_id = ?
            """,
            (
                STATUS_FAILED_NO_EVIDENCE, STATUS_FAILED_NO_EVIDENCE,
                PENALTY_POINTS, PENALTY_HEARTS, now_ts, score_event_id,
                PENALTY_REASON, now_ts, cid,
            ),
        )

        # 5. Mark corresponding gym_mode_sessions status='FAILED'
        connection.execute(
            "UPDATE gym_mode_sessions SET status = 'FAILED', updated_at = ? WHERE account_id = ? AND gym_activity_id = ?",
            (now_ts, account_id, commit["gym_activity_id"]),
        )

        # 6. Recalculate daily score
        new_score = 0
        try:
            from core.scoring_engine import ScoringEngine
            scorer = ScoringEngine(db=self.db)
            rec = scorer.recalculate_daily_score(date_str, user_id=account_id)
            new_score = rec.get("final_score", 0)
            connection.execute(
                "UPDATE gym_penalty_transactions SET new_score = ? WHERE transaction_id = ?",
                (new_score, tx_id),
            )
        except Exception as e:
            logger.debug("Failed score recalculation: %s", e)

        logger.info(
            "Applied GYM_NO_EVIDENCE penalty for commitment %s: -%d points, -%d heart (lives: %d -> %d)",
            cid, PENALTY_POINTS, PENALTY_HEARTS, prev_hearts, new_hearts,
        )

        return {
            "commitment_id": cid,
            "status": STATUS_FAILED_NO_EVIDENCE,
            "action": "PENALTY_APPLIED",
            "transaction_id": tx_id,
            "points_deducted": PENALTY_POINTS,
            "hearts_deducted": PENALTY_HEARTS,
            "previous_hearts": prev_hearts,
            "new_hearts": new_hearts,
            "new_score": new_score,
            "timestamp": now_ts,
            "message": MSG_FAILED_NO_EVIDENCE,
            "deduplicated": False,
        }

    def get_dashboard_status(
        self,
        account_id: str = "user_lok",
        date: Optional[str] = None,
        dt: Optional[datetime] = None,
        conn: Optional[Any] = None,
    ) -> Dict[str, Any]:
        """
        Generates authoritative status and notifications for the Health & Maintenance dashboard:
        - Before gym: "Gym Mode activated. Your workout evidence is required."
        - During the activity: "Gym commitment active. Evidence submission pending."
        - After successful submission: "Gym evidence submitted successfully."
        - When the deadline expires without evidence: "Gym commitment failed. 1 heart and 5 points deducted due to missing evidence."
        """
        eval_now = (dt or now_ist()).astimezone(IST)
        now_ms = int(eval_now.timestamp() * 1000)
        target_date = date or eval_now.strftime("%Y-%m-%d")

        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)
            commit = self.get_active_commitment(account_id, target_date, conn=connection)

            if not commit:
                # Query most recent completed or failed commitment today
                commit_row = connection.execute(
                    """
                    SELECT * FROM gym_commitments
                    WHERE account_id = ? AND scheduled_date = ?
                    ORDER BY created_at DESC LIMIT 1
                    """,
                    (account_id, target_date),
                ).fetchone()
                commit = dict(commit_row) if commit_row else None

            if not commit:
                return {
                    "has_commitment": False,
                    "status": "NONE",
                    "message": MSG_NO_COMMITMENT,
                    "commitment": None,
                }

            st = commit["commitment_status"]
            ev_st = commit["evidence_status"]
            tx = connection.execute(
                "SELECT * FROM gym_penalty_transactions WHERE commitment_id = ?",
                (commit["commitment_id"],),
            ).fetchone()

            # Determine appropriate notification message
            if st == STATUS_FAILED_NO_EVIDENCE:
                msg = MSG_FAILED_NO_EVIDENCE
            elif st in (STATUS_EVIDENCE_SUBMITTED, STATUS_EVIDENCE_VERIFIED) or ev_st in (STATUS_EVIDENCE_SUBMITTED, STATUS_EVIDENCE_VERIFIED):
                msg = MSG_SUBMITTED
            elif st == STATUS_CANCELLED_WITH_AUTHORIZATION:
                msg = MSG_CANCELLED
            elif st == STATUS_PENDING_SYNC or ev_st == STATUS_PENDING_SYNC:
                msg = MSG_PENDING_SYNC
            elif st == STATUS_PENDING_REVIEW or ev_st == STATUS_PENDING_REVIEW:
                msg = MSG_PENDING_REVIEW
            else:
                # Active commitment pending evidence:
                # Distinguish "Before gym" vs "During activity"
                start_time_str = commit.get("start_time") or "17:00"
                try:
                    if "T" in start_time_str:
                        start_dt = iso_to_dt(start_time_str)
                    else:
                        parts = start_time_str.split(":")
                        start_dt = eval_now.replace(hour=int(parts[0]), minute=int(parts[1]), second=0, microsecond=0)
                    is_before = eval_now < start_dt
                except Exception:
                    is_before = False

                if is_before:
                    msg = MSG_BEFORE_GYM
                else:
                    msg = MSG_DURING_ACTIVITY

            deadline_ms = commit.get("evidence_deadline_ms", 0)
            rem_sec = max(0, int((deadline_ms - now_ms) / 1000)) if deadline_ms > now_ms else 0

            return {
                "has_commitment": True,
                "commitment_id": commit["commitment_id"],
                "status": st,
                "evidence_status": ev_st,
                "message": msg,
                "scheduled_date": commit["scheduled_date"],
                "start_time": commit["start_time"],
                "end_time": commit["end_time"],
                "evidence_deadline": commit["evidence_deadline"],
                "remaining_seconds": rem_sec,
                "is_expired": now_ms >= deadline_ms,
                "points_deducted": commit["points_deducted"],
                "hearts_deducted": commit["hearts_deducted"],
                "penalty_applied_at": commit["penalty_applied_at"],
                "transaction_id": tx["transaction_id"] if tx else None,
                "transaction_timestamp": tx["timestamp"] if tx else commit["penalty_applied_at"],
                "commitment": commit,
            }


    def get_activity_history(
        self,
        account_id: str = "user_lok",
        limit: int = 20,
        conn: Optional[Any] = None,
    ) -> List[Dict[str, Any]]:
        """
        Returns activity history of gym commitments and penalties.
        Displays actual transaction timestamps and commitment IDs.
        """
        with self._get_connection(conn) as connection:
            self.ensure_schema(connection)
            rows = connection.execute(
                """
                SELECT c.*, t.transaction_id, t.timestamp AS tx_timestamp, t.status AS tx_status
                FROM gym_commitments c
                LEFT JOIN gym_penalty_transactions t ON t.commitment_id = c.commitment_id
                WHERE c.account_id = ?
                ORDER BY c.created_at DESC
                LIMIT ?
                """,
                (account_id, limit),
            ).fetchall()

            history = []
            for r in rows:
                row = dict(r)
                st = row["commitment_status"]
                if st == STATUS_FAILED_NO_EVIDENCE:
                    msg = MSG_FAILED_NO_EVIDENCE
                elif st in (STATUS_EVIDENCE_SUBMITTED, STATUS_EVIDENCE_VERIFIED):
                    msg = MSG_SUBMITTED
                elif st == STATUS_CANCELLED_WITH_AUTHORIZATION:
                    msg = MSG_CANCELLED
                elif st == STATUS_PENDING_SYNC:
                    msg = MSG_PENDING_SYNC
                elif st == STATUS_PENDING_REVIEW:
                    msg = MSG_PENDING_REVIEW
                else:
                    msg = MSG_DURING_ACTIVITY

                history.append({
                    "commitment_id": row["commitment_id"],
                    "scheduled_date": row["scheduled_date"],
                    "gym_activity_id": row["gym_activity_id"],
                    "status": st,
                    "evidence_status": row["evidence_status"],
                    "message": msg,
                    "points_deducted": row["points_deducted"],
                    "hearts_deducted": row["hearts_deducted"],
                    "transaction_id": row.get("transaction_id"),
                    "transaction_timestamp": row.get("tx_timestamp") or row.get("penalty_applied_at"),
                    "created_at": row["created_at"],
                    "updated_at": row["updated_at"],
                })
            return history

