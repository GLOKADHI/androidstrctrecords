"""Full child-owned SQLite -> Firestore synchronization for StrictRecords Windows backend."""

from __future__ import annotations

import json
import sqlite3
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Sequence


@dataclass(frozen=True)
class SyncTableSpec:
    sqlite_table: str
    firestore_collection: str
    id_columns: Sequence[str]
    order_columns: Sequence[str] = ("updated_at", "timestamp", "created_at", "rowid")
    limit: int = 80
    record_kind: str = ""


SENSITIVE_SQLITE_KEYS = {
    "password",
    "passcode",
    "refresh_token",
    "id_token",
    "access_token",
    "api_key",
    "private_key",
    "client_secret",
    "device_token",
    "fcm_token",
    "secret",
    "pin_hash",
}

CHILD_SYNC_TABLE_SPECS: Sequence[SyncTableSpec] = (
    SyncTableSpec("youtube_video_rewards", "coins_rewards", ("reward_id", "video_id", "id"), record_kind="youtube_reward"),
    SyncTableSpec("youtube_reward_entitlements", "coins_rewards", ("entitlement_id", "id"), record_kind="youtube_entitlement"),
    SyncTableSpec("entertainment_entitlements", "coins_rewards", ("entitlement_id", "id"), record_kind="entertainment_entitlement"),
    SyncTableSpec("activity_journal_events", "nutrition_meals", ("event_id", "id"), record_kind="activity_journal"),
    SyncTableSpec("hydration_hourly_slots", "hydration_records", ("slot_id", "id"), record_kind="hydration_slot"),
    SyncTableSpec("hydration_submissions", "hydration_records", ("submission_id", "id"), record_kind="hydration_submission"),
    SyncTableSpec("gym_mode_sessions", "workouts", ("session_id", "id"), record_kind="gym_session"),
    SyncTableSpec("gym_mode_state", "workouts", ("id", "session_id", "date"), record_kind="gym_state"),
    SyncTableSpec("scheduled_activities", "attendance_records", ("activity_id", "id"), record_kind="scheduled_activity"),
    SyncTableSpec("location_evidence_submissions", "attendance_records", ("submission_id", "id"), record_kind="location_evidence"),
    SyncTableSpec("location_verification_events", "attendance_records", ("event_id", "id"), record_kind="location_verification"),
    SyncTableSpec("daily_practice_test_executions", "attendance_records", ("execution_id", "id"), record_kind="practice_test"),
    SyncTableSpec("exam_prebookings", "bookings", ("booking_id", "id"), record_kind="exam_prebooking"),
    SyncTableSpec("official_event_bookings", "bookings", ("event_id", "id"), record_kind="official_event"),
    SyncTableSpec("exam_attempts", "bookings", ("attempt_id", "id"), record_kind="exam_attempt"),
    SyncTableSpec("app_process_sessions", "focus_sessions", ("session_id", "id"), record_kind="app_process_session"),
    SyncTableSpec("pc_shutdown_events", "focus_sessions", ("event_id", "id"), record_kind="pc_shutdown"),
    SyncTableSpec("unexpected_exit_challenges", "focus_sessions", ("challenge_id", "id"), record_kind="unexpected_exit"),
    SyncTableSpec("daily_summary_snapshots", "daily_summary_snapshots", ("date", "snapshot_id", "id"), record_kind="daily_summary"),
    SyncTableSpec("device_app_controls", "browser_monitoring", ("control_id", "app_id", "package_name", "target", "id"), record_kind="app_control"),
    SyncTableSpec("device_restriction_policy_acks", "browser_monitoring", ("ack_id", "policy_id", "id"), record_kind="policy_ack"),
    SyncTableSpec("youtube_tampering_incidents", "restriction_events", ("incident_id", "id"), record_kind="tampering_incident"),
    SyncTableSpec("notification_center", "notifications_history", ("notification_key", "id"), record_kind="notification_center"),
    SyncTableSpec("android_notifications", "notifications_history", ("notification_id", "id"), record_kind="android_notification"),
    SyncTableSpec("admin_audit_logs", "audit_events", ("audit_id", "id"), record_kind="admin_audit"),
    SyncTableSpec("schedule_reschedule_audit", "audit_events", ("audit_id", "id"), record_kind="reschedule_audit"),
    SyncTableSpec("admin_points_reset_audit", "audit_events", ("reset_id", "audit_id", "id"), record_kind="points_reset_audit"),
)


def _utc_now() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _safe_json_value(val: Any) -> Any:
    if isinstance(val, (bytes, bytearray)):
        return f"<binary:{len(val)}>"
    if isinstance(val, str):
        stripped = val.strip()
        if len(stripped) > 4000:
            return stripped[:4000]
        if (stripped.startswith("{") and stripped.endswith("}")) or (stripped.startswith("[") and stripped.endswith("]")):
            try:
                parsed = json.loads(stripped)
                if isinstance(parsed, (dict, list)) and len(stripped) <= 3500:
                    return parsed
            except Exception:
                pass
    return val


def _table_columns(conn: sqlite3.Connection, table_name: str) -> List[str]:
    try:
        rows = conn.execute(f'PRAGMA table_info("{table_name}")').fetchall()
        return [str(r[1]) for r in rows if len(r) > 1]
    except Exception:
        return []


def _pick_collection_for_row(spec: SyncTableSpec, row_dict: Dict[str, Any]) -> str:
    if spec.sqlite_table == "activity_journal_events":
        domain = str(row_dict.get("domain") or row_dict.get("category") or "").upper()
        if "SLEEP" in domain:
            return "sleep_records"
        if "GYM" in domain or "WORKOUT" in domain:
            return "workouts"
        if "HYDRATION" in domain or "WATER" in domain:
            return "hydration_records"
        return "nutrition_meals"
    if spec.sqlite_table == "notification_center":
        ev = str(row_dict.get("event_type") or row_dict.get("category") or "").upper()
        if "ACCESSIBILITY" in ev:
            return "accessibility_history"
    return spec.firestore_collection


def push_extended_child_records(sync_client: Any, *, conn: Optional[sqlite3.Connection] = None) -> Dict[str, int]:
    """Push all child-owned SQLite categories into the authenticated student's Firestore workspace."""
    pushed_by_collection: Dict[str, int] = {}
    if not sync_client.is_configured():
        return pushed_by_collection

    creds = sync_client._get_credentials()
    student_uid = str(creds.get("workspace_id") or creds.get("uid") or sync_client.user_id or "").strip()
    if not student_uid or not (creds.get("id_token") or creds.get("refresh_token")):
        return pushed_by_collection

    def _run_with_conn(active_conn: sqlite3.Connection) -> None:
        for spec in CHILD_SYNC_TABLE_SPECS:
            cols = _table_columns(active_conn, spec.sqlite_table)
            if not cols:
                continue
            order_col = next((c for c in spec.order_columns if c in cols), "rowid")
            order_expr = f'"{order_col}" DESC' if order_col != "rowid" else "rowid DESC"
            try:
                rows = active_conn.execute(
                    f'SELECT rowid AS _sr_rowid, * FROM "{spec.sqlite_table}" ORDER BY {order_expr} LIMIT ?',
                    (int(spec.limit),),
                ).fetchall()
            except Exception:
                continue

            col_names = ["_sr_rowid"] + cols
            for row in rows:
                raw_dict = {col_names[idx]: row[idx] for idx in range(min(len(col_names), len(row)))}
                record_id = ""
                for candidate in spec.id_columns:
                    if candidate in raw_dict and str(raw_dict[candidate] or "").strip():
                        record_id = str(raw_dict[candidate]).strip()
                        break
                if not record_id:
                    record_id = f"{spec.sqlite_table}_{raw_dict.get('_sr_rowid', 0)}"

                doc_id = f"{spec.record_kind}_{record_id}" if spec.record_kind else record_id
                target_col = _pick_collection_for_row(spec, raw_dict)

                payload: Dict[str, Any] = {
                    "record_id": record_id,
                    "source_table": spec.sqlite_table,
                    "record_kind": spec.record_kind or spec.sqlite_table,
                    "owner_uid": student_uid,
                    "user_id": student_uid,
                    "account_id": student_uid,
                    "source_platform": "WINDOWS",
                    "source_device_id": sync_client.device_id,
                    "updated_at": str(
                        raw_dict.get("updated_at")
                        or raw_dict.get("timestamp")
                        or raw_dict.get("created_at")
                        or _utc_now()
                    ),
                }
                for key, val in raw_dict.items():
                    if key == "_sr_rowid" or key.lower() in SENSITIVE_SQLITE_KEYS:
                        continue
                    if key in ("user_id", "account_id") and str(val or "").strip() in ("", "user_lok", "user_default"):
                        payload[key] = student_uid
                        continue
                    payload[key] = _safe_json_value(val)

                digest = sync_client._payload_digest(payload)
                if not sync_client._changed_since_last_push(target_col, doc_id, digest):
                    continue
                if sync_client._upsert_document(target_col, doc_id, payload):
                    sync_client._record_pushed_digest(target_col, doc_id, digest, conn=active_conn)
                    pushed_by_collection[target_col] = pushed_by_collection.get(target_col, 0) + 1

    if conn is not None:
        _run_with_conn(conn)
    else:
        with sync_client.db._connect() as db_conn:
            _run_with_conn(db_conn)

    return pushed_by_collection
