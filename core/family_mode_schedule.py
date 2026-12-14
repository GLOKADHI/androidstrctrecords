"""
StrictRecords — Family Mode Schedule & State Engine
Enforces:
1. Family Mode session persistence (immediate or scheduled).
2. Hourly schedule classification: overlapping hourly slots mapped to FAMILY_TIME.
3. Early interruption handling: preserves completed slots, marks current as FAMILY_TIME_INTERRUPTED, unexcuses future slots.
4. Windows PC inactivity monitoring coordination & heartbeat tracking.
5. Idempotent state transitions: NOT_SCHEDULED, SCHEDULED, PREPARING, MICROPHONE_PRIVACY_PENDING,
   CONNECTION_CHECK_PENDING, ACTIVE, COMPLETED, INTERRUPTED_PC_ACTIVITY, INTERRUPTED_CONNECTION_LOST,
   FAMILY_TIME_UNVERIFIED, CANCELLED, EXPIRED.
"""

from __future__ import annotations

import json
import sqlite3
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any, Dict, List, Optional, Tuple
from zoneinfo import ZoneInfo

IST = ZoneInfo("Asia/Kolkata")


def now_ist() -> datetime:
    return datetime.now(IST)


def dt_to_iso(dt: datetime) -> str:
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=IST)
    return dt.isoformat()


def iso_to_dt(iso_str: str) -> datetime:
    dt = datetime.fromisoformat(iso_str)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=IST)
    return dt


def dt_to_ms(dt: datetime) -> int:
    return int(dt.timestamp() * 1000)


def ms_to_dt(ms: int) -> datetime:
    return datetime.fromtimestamp(ms / 1000.0, tz=timezone.utc).astimezone(IST)


class FamilyModeSchedule:
    """
    Authoritative backend store and schedule coordinator for Family Mode.
    """

    def __init__(self, db):
        self.db = db
        self._ensure_schema()

    def _ensure_schema(self) -> None:
        with self.db._connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS family_mode_sessions (
                    session_id TEXT PRIMARY KEY,
                    account_id TEXT NOT NULL,
                    date TEXT NOT NULL,
                    start_time TEXT NOT NULL,
                    end_time TEXT NOT NULL,
                    start_ms INTEGER NOT NULL,
                    end_ms INTEGER NOT NULL,
                    duration_minutes INTEGER NOT NULL,
                    description TEXT NOT NULL DEFAULT '',
                    microphone_requirement TEXT NOT NULL DEFAULT 'REQUIRED',
                    microphone_status TEXT NOT NULL DEFAULT 'MICROPHONE_STATUS_UNVERIFIED',
                    pc_device_id TEXT NOT NULL DEFAULT '',
                    pc_device_name TEXT NOT NULL DEFAULT '',
                    pc_monitoring_enabled INTEGER NOT NULL DEFAULT 1,
                    status TEXT NOT NULL DEFAULT 'NOT_SCHEDULED',
                    interruption_json TEXT NOT NULL DEFAULT '{}',
                    affected_slots_json TEXT NOT NULL DEFAULT '[]',
                    policy_version INTEGER NOT NULL DEFAULT 1,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_family_mode_interval 
                    ON family_mode_sessions(account_id, start_ms, end_ms);

                CREATE TABLE IF NOT EXISTS family_mode_events (
                    event_id TEXT PRIMARY KEY,
                    session_id TEXT NOT NULL,
                    account_id TEXT NOT NULL,
                    event_type TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    timestamp TEXT NOT NULL
                );

                CREATE TABLE IF NOT EXISTS family_mode_device_state (
                    account_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    device_type TEXT NOT NULL,
                    last_heartbeat_at TEXT NOT NULL,
                    last_heartbeat_ms INTEGER NOT NULL,
                    pc_idle_seconds REAL NOT NULL DEFAULT 0.0,
                    pc_active_process TEXT NOT NULL DEFAULT '',
                    pc_window_title TEXT NOT NULL DEFAULT '',
                    status TEXT NOT NULL DEFAULT 'IDLE',
                    PRIMARY KEY(account_id, device_id)
                );
                """
            )

    def calculate_affected_hourly_slots(
        self,
        start_dt: datetime,
        end_dt: datetime,
        anchor_minute: int = 0,
    ) -> List[Dict[str, Any]]:
        """
        Calculates all hourly schedule slots overlapping with [start_dt, end_dt].
        Each slot spans [H-1:anchor, H:anchor] or standard clock hour.
        Returns list of slot metadata dicts.
        """
        affected = []
        # Expand evaluation window from start date through end date
        cur_date = start_dt.date()
        end_date = end_dt.date()

        # Check all hourly slots across all covered dates from 00:00 to 24:00
        day_count = (end_date - cur_date).days + 1
        for d in range(day_count):
            day_dt = cur_date + timedelta(days=d)
            for h in range(1, 25):  # 1 through 24
                # Slot spans (h-1) to h
                slot_start = datetime(day_dt.year, day_dt.month, day_dt.day, (h - 1) % 24, anchor_minute, tzinfo=IST)
                if h == 24:
                    slot_end = datetime(day_dt.year, day_dt.month, day_dt.day, 0, anchor_minute, tzinfo=IST) + timedelta(days=1)
                else:
                    slot_end = datetime(day_dt.year, day_dt.month, day_dt.day, h, anchor_minute, tzinfo=IST)

                # Check if slot overlaps with [start_dt, end_dt]
                if slot_start < end_dt and slot_end > start_dt:
                    slot_code = f"{(h-1)%24:02d}:00-{h%24 if h!=24 else 24:02d}:00"
                    act_id = f"ACT-{day_dt.isoformat().replace('-', '')}-{h%24:02d}{anchor_minute:02d}-HOURLY"
                    affected.append({
                        "slot_code": slot_code,
                        "activity_id": act_id,
                        "date": day_dt.isoformat(),
                        "slot_start": dt_to_iso(slot_start),
                        "slot_end": dt_to_iso(slot_end),
                        "slot_start_ms": dt_to_ms(slot_start),
                        "slot_end_ms": dt_to_ms(slot_end),
                        "classification": "FAMILY_TIME",
                    })

        return affected

    def create_session(
        self,
        account_id: str,
        start_time_iso: str,
        end_time_iso: str,
        duration_minutes: Optional[int] = None,
        description: str = "",
        microphone_requirement: str = "REQUIRED",
        pc_device_id: str = "",
        pc_device_name: str = "",
        pc_monitoring_enabled: bool = True,
        is_immediate: bool = False,
        now: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        Creates or schedules a Family Mode session.
        Validates:
        - start_time < end_time
        - No conflicting overlapping active/scheduled Family Mode sessions
        - Registered PC connection if PC monitoring is enabled
        """
        cur_now = now or now_ist()
        start_dt = iso_to_dt(start_time_iso)
        end_dt = iso_to_dt(end_time_iso)

        if end_dt <= start_dt:
            raise ValueError("Family Mode end time must be after start time.")

        calc_duration = int((end_dt - start_dt).total_seconds() / 60)
        if duration_minutes is None or duration_minutes <= 0:
            duration_minutes = calc_duration

        start_ms = dt_to_ms(start_dt)
        end_ms = dt_to_ms(end_dt)
        now_ms = dt_to_ms(cur_now)

        # Check PC connection if PC monitoring enabled
        if pc_monitoring_enabled and pc_device_id:
            pc_state = self.get_device_state(account_id, pc_device_id)
            if not pc_state:
                # Allow activation if device is registered in main devices table
                dev = None
                if hasattr(self.db, "get_device_by_id"):
                    dev = self.db.get_device_by_id(pc_device_id)
                elif hasattr(self.db, "get_device"):
                    dev = self.db.get_device(pc_device_id)
                if not dev:
                    with self.db._connect() as conn:
                        dev = conn.execute("SELECT * FROM devices WHERE device_id = ?", (pc_device_id,)).fetchone()
                if not dev:
                    raise ValueError(f"Selected Windows PC '{pc_device_id}' is not registered with StrictRecords.")

        # Check for overlapping sessions
        with self.db._connect() as conn:
            overlap = conn.execute(
                """
                SELECT session_id, start_time, end_time, status FROM family_mode_sessions
                WHERE account_id = ?
                  AND status IN ('SCHEDULED', 'PREPARING', 'ACTIVE')
                  AND start_ms < ? AND end_ms > ?
                LIMIT 1
                """,
                (account_id, end_ms, start_ms),
            ).fetchone()

            if overlap:
                raise ValueError(
                    f"Conflicting Family Mode session already exists: {overlap['session_id']} "
                    f"({overlap['start_time']} - {overlap['end_time']}) status={overlap['status']}"
                )

        affected_slots = self.calculate_affected_hourly_slots(start_dt, end_dt)

        initial_status = "ACTIVE" if is_immediate or (start_ms <= now_ms < end_ms) else "SCHEDULED"
        session_id = f"fms-{uuid.uuid4().hex[:12]}"
        created_at = dt_to_iso(cur_now)

        session_record = {
            "session_id": session_id,
            "account_id": account_id,
            "date": start_dt.date().isoformat(),
            "start_time": dt_to_iso(start_dt),
            "end_time": dt_to_iso(end_dt),
            "start_ms": start_ms,
            "end_ms": end_ms,
            "duration_minutes": duration_minutes,
            "description": description,
            "microphone_requirement": microphone_requirement,
            "microphone_status": "MICROPHONE_STATUS_UNVERIFIED",
            "pc_device_id": pc_device_id,
            "pc_device_name": pc_device_name or "Windows PC",
            "pc_monitoring_enabled": 1 if pc_monitoring_enabled else 0,
            "status": initial_status,
            "interruption_json": "{}",
            "affected_slots_json": json.dumps(affected_slots),
            "policy_version": 1,
            "created_at": created_at,
            "updated_at": created_at,
        }

        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO family_mode_sessions (
                    session_id, account_id, date, start_time, end_time, start_ms, end_ms,
                    duration_minutes, description, microphone_requirement, microphone_status,
                    pc_device_id, pc_device_name, pc_monitoring_enabled, status,
                    interruption_json, affected_slots_json, policy_version, created_at, updated_at
                ) VALUES (
                    :session_id, :account_id, :date, :start_time, :end_time, :start_ms, :end_ms,
                    :duration_minutes, :description, :microphone_requirement, :microphone_status,
                    :pc_device_id, :pc_device_name, :pc_monitoring_enabled, :status,
                    :interruption_json, :affected_slots_json, :policy_version, :created_at, :updated_at
                )
                """,
                session_record,
            )
            self._log_event(conn, session_id, account_id, "CREATED", session_record)
            if initial_status == "ACTIVE":
                self._log_event(conn, session_id, account_id, "ACTIVATED", {"activated_at": created_at})
                self._apply_schedule_exemptions(conn, session_record, affected_slots)

        return session_record

    def get_session(self, session_id: str) -> Optional[Dict[str, Any]]:
        with self.db._connect() as conn:
            row = conn.execute("SELECT * FROM family_mode_sessions WHERE session_id = ?", (session_id,)).fetchone()
            return self._row_to_dict(row) if row else None

    def get_current_active_session(
        self,
        account_id: str = "user_lok",
        now: Optional[datetime] = None,
    ) -> Optional[Dict[str, Any]]:
        cur_now = now or now_ist()
        now_ms = dt_to_ms(cur_now)
        with self.db._connect() as conn:
            row = conn.execute(
                """
                SELECT * FROM family_mode_sessions
                WHERE account_id = ?
                  AND status = 'ACTIVE'
                  AND start_ms <= ? AND end_ms > ?
                ORDER BY start_ms DESC LIMIT 1
                """,
                (account_id, now_ms, now_ms),
            ).fetchone()
            return self._row_to_dict(row) if row else None

    def get_next_scheduled_session(
        self,
        account_id: str = "user_lok",
        now: Optional[datetime] = None,
    ) -> Optional[Dict[str, Any]]:
        cur_now = now or now_ist()
        now_ms = dt_to_ms(cur_now)
        with self.db._connect() as conn:
            row = conn.execute(
                """
                SELECT * FROM family_mode_sessions
                WHERE account_id = ?
                  AND status IN ('SCHEDULED', 'PREPARING')
                  AND end_ms > ?
                ORDER BY start_ms ASC LIMIT 1
                """,
                (account_id, now_ms),
            ).fetchone()
            return self._row_to_dict(row) if row else None

    def list_sessions(
        self,
        account_id: str = "user_lok",
        limit: int = 50,
    ) -> List[Dict[str, Any]]:
        with self.db._connect() as conn:
            rows = conn.execute(
                """
                SELECT * FROM family_mode_sessions
                WHERE account_id = ?
                ORDER BY start_ms DESC LIMIT ?
                """,
                (account_id, limit),
            ).fetchall()
            return [self._row_to_dict(r) for r in rows]

    def record_heartbeat(
        self,
        account_id: str,
        device_id: str,
        device_type: str = "WINDOWS_PC",
        idle_seconds: float = 0.0,
        active_process: str = "",
        window_title: str = "",
        status: str = "RUNNING",
        now: Optional[datetime] = None,
    ) -> None:
        cur_now = now or now_ist()
        now_iso = dt_to_iso(cur_now)
        now_ms = dt_to_ms(cur_now)

        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO family_mode_device_state (
                    account_id, device_id, device_type, last_heartbeat_at, last_heartbeat_ms,
                    pc_idle_seconds, pc_active_process, pc_window_title, status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(account_id, device_id) DO UPDATE SET
                    last_heartbeat_at = excluded.last_heartbeat_at,
                    last_heartbeat_ms = excluded.last_heartbeat_ms,
                    pc_idle_seconds = excluded.pc_idle_seconds,
                    pc_active_process = excluded.pc_active_process,
                    pc_window_title = excluded.pc_window_title,
                    status = excluded.status
                """,
                (
                    account_id, device_id, device_type, now_iso, now_ms,
                    float(idle_seconds), active_process, window_title, status,
                ),
            )

    def get_device_state(self, account_id: str, device_id: str) -> Optional[Dict[str, Any]]:
        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM family_mode_device_state WHERE account_id = ? AND device_id = ?",
                (account_id, device_id),
            ).fetchone()
            if not row:
                return None
            return {
                "account_id": row["account_id"],
                "device_id": row["device_id"],
                "device_type": row["device_type"],
                "last_heartbeat_at": row["last_heartbeat_at"],
                "last_heartbeat_ms": row["last_heartbeat_ms"],
                "pc_idle_seconds": row["pc_idle_seconds"],
                "pc_active_process": row["pc_active_process"],
                "pc_window_title": row["pc_window_title"],
                "status": row["status"],
            }

    def update_microphone_status(
        self,
        session_id: str,
        status: str,
        verified_at: Optional[datetime] = None,
    ) -> bool:
        """
        Updates verified microphone privacy status:
        MICROPHONE_PRIVACY_DISABLED, MICROPHONE_PRIVACY_ENABLED,
        MICROPHONE_STATUS_UNVERIFIED, MICROPHONE_TOGGLE_UNSUPPORTED
        """
        valid_statuses = {
            "MICROPHONE_PRIVACY_DISABLED",
            "MICROPHONE_PRIVACY_ENABLED",
            "MICROPHONE_STATUS_UNVERIFIED",
            "MICROPHONE_TOGGLE_UNSUPPORTED",
        }
        if status not in valid_statuses:
            raise ValueError(f"Invalid microphone status: {status}")

        cur_now = verified_at or now_ist()
        with self.db._connect() as conn:
            res = conn.execute(
                """
                UPDATE family_mode_sessions
                SET microphone_status = ?, updated_at = ?
                WHERE session_id = ?
                """,
                (status, dt_to_iso(cur_now), session_id),
            )
            if res.rowcount > 0:
                self._log_event(conn, session_id, "user_lok", "MIC_UPDATED", {"microphone_status": status})
                return True
        return False

    def record_pc_activity_interruption(
        self,
        session_id: str,
        event_timestamp: str,
        process_name: str,
        window_title: str,
        pid: int = 0,
        idle_seconds: float = 0.0,
        pc_device_id: str = "",
        pc_device_name: str = "",
        reason: str = "Active interactive user input detected on PC",
        now: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        Called when Windows EXE confirms interactive user activity on PC during Family Mode.
        Idempotent: reports exactly once per session.
        Transitions session to INTERRUPTED_PC_ACTIVITY.
        Reconciles hourly schedule slots:
        - Past completed slots remain FAMILY_TIME.
        - Currently active slot marked FAMILY_TIME_INTERRUPTED.
        - Future slots unexcused and restored to SCHEDULED.
        """
        cur_now = now or now_ist()
        now_iso = dt_to_iso(cur_now)
        interrupt_dt = iso_to_dt(event_timestamp)

        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM family_mode_sessions WHERE session_id = ?",
                (session_id,),
            ).fetchone()
            if not row:
                raise ValueError(f"Family Mode session {session_id} not found.")

            session = self._row_to_dict(row)
            # Idempotency: if already interrupted or completed, do not re-interrupt
            if session["status"] in ("INTERRUPTED_PC_ACTIVITY", "INTERRUPTED_CONNECTION_LOST", "COMPLETED", "CANCELLED"):
                return {
                    "session_id": session_id,
                    "status": session["status"],
                    "interrupted": False,
                    "already_terminal": True,
                    "interruption": json.loads(session["interruption_json"] or "{}"),
                }

            interruption_id = f"fmi-{uuid.uuid4().hex[:12]}"
            interruption_payload = {
                "interruption_id": interruption_id,
                "timestamp": event_timestamp,
                "process_name": process_name,
                "window_title": window_title,
                "pid": pid,
                "idle_seconds": idle_seconds,
                "pc_device_id": pc_device_id or session.get("pc_device_id", ""),
                "pc_device_name": pc_device_name or session.get("pc_device_name", ""),
                "reason": reason,
                "recorded_at": now_iso,
            }

            # Reconcile affected slots based on interruption time
            affected_slots = json.loads(session["affected_slots_json"] or "[]")
            interrupt_ms = dt_to_ms(interrupt_dt)

            updated_slots = []
            for slot in affected_slots:
                s_start_ms = slot["slot_start_ms"]
                s_end_ms = slot["slot_end_ms"]

                if s_end_ms <= interrupt_ms:
                    # Slot already finished before interruption: preserve FAMILY_TIME
                    slot["classification"] = "FAMILY_TIME"
                    updated_slots.append(slot)
                elif s_start_ms <= interrupt_ms < s_end_ms:
                    # Currently affected slot at the time of interruption: mark INTERRUPTED
                    slot["classification"] = "FAMILY_TIME_INTERRUPTED"
                    updated_slots.append(slot)
                else:
                    # Future slot: remove exemption, mark RESTORED
                    slot["classification"] = "RESTORED"
                    updated_slots.append(slot)

            conn.execute(
                """
                UPDATE family_mode_sessions
                SET status = 'INTERRUPTED_PC_ACTIVITY',
                    interruption_json = ?,
                    affected_slots_json = ?,
                    updated_at = ?
                WHERE session_id = ?
                """,
                (json.dumps(interruption_payload), json.dumps(updated_slots), now_iso, session_id),
            )

            self._log_event(conn, session_id, session["account_id"], "INTERRUPTED", interruption_payload)
            self._reconcile_schedule_interruption(conn, session, updated_slots, interrupt_dt)

        return {
            "session_id": session_id,
            "status": "INTERRUPTED_PC_ACTIVITY",
            "interrupted": True,
            "interruption": interruption_payload,
            "affected_slots": updated_slots,
        }

    def record_connection_lost_interruption(
        self,
        session_id: str,
        reason: str = "Windows PC connection lost during active Family Mode",
        now: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        Called when Windows EXE connection is permanently lost past grace period.
        """
        cur_now = now or now_ist()
        now_iso = dt_to_iso(cur_now)

        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM family_mode_sessions WHERE session_id = ?",
                (session_id,),
            ).fetchone()
            if not row:
                raise ValueError(f"Family Mode session {session_id} not found.")

            session = self._row_to_dict(row)
            if session["status"] in ("INTERRUPTED_PC_ACTIVITY", "INTERRUPTED_CONNECTION_LOST", "COMPLETED", "CANCELLED"):
                return {"session_id": session_id, "status": session["status"], "already_terminal": True}

            interruption_id = f"fmi-conn-{uuid.uuid4().hex[:12]}"
            interruption_payload = {
                "interruption_id": interruption_id,
                "timestamp": now_iso,
                "reason": reason,
                "recorded_at": now_iso,
            }

            conn.execute(
                """
                UPDATE family_mode_sessions
                SET status = 'INTERRUPTED_CONNECTION_LOST',
                    interruption_json = ?,
                    updated_at = ?
                WHERE session_id = ?
                """,
                (json.dumps(interruption_payload), now_iso, session_id),
            )
            self._log_event(conn, session_id, session["account_id"], "INTERRUPTED_CONNECTION_LOST", interruption_payload)

        return {"session_id": session_id, "status": "INTERRUPTED_CONNECTION_LOST", "interrupted": True}

    def complete_session(
        self,
        session_id: str,
        now: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        Marks session as COMPLETED when configured end time is reached without interruption.
        """
        cur_now = now or now_ist()
        now_iso = dt_to_iso(cur_now)

        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM family_mode_sessions WHERE session_id = ?",
                (session_id,),
            ).fetchone()
            if not row:
                raise ValueError(f"Family Mode session {session_id} not found.")

            session = self._row_to_dict(row)
            if session["status"] in ("COMPLETED", "INTERRUPTED_PC_ACTIVITY", "INTERRUPTED_CONNECTION_LOST", "CANCELLED"):
                return {"session_id": session_id, "status": session["status"], "already_terminal": True}

            conn.execute(
                """
                UPDATE family_mode_sessions
                SET status = 'COMPLETED', updated_at = ?
                WHERE session_id = ?
                """,
                (now_iso, session_id),
            )
            self._log_event(conn, session_id, session["account_id"], "COMPLETED", {"completed_at": now_iso})
            self._finalize_schedule_completion(conn, session)

        return {"session_id": session_id, "status": "COMPLETED"}

    def cancel_session(
        self,
        session_id: str,
        reason: str = "User cancelled Family Mode",
        now: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        Cancels a scheduled or active Family Mode session.
        """
        cur_now = now or now_ist()
        now_iso = dt_to_iso(cur_now)

        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM family_mode_sessions WHERE session_id = ?",
                (session_id,),
            ).fetchone()
            if not row:
                raise ValueError(f"Family Mode session {session_id} not found.")

            session = self._row_to_dict(row)
            if session["status"] in ("COMPLETED", "INTERRUPTED_PC_ACTIVITY", "INTERRUPTED_CONNECTION_LOST", "CANCELLED"):
                return {"session_id": session_id, "status": session["status"], "already_terminal": True}

            conn.execute(
                """
                UPDATE family_mode_sessions
                SET status = 'CANCELLED', updated_at = ?
                WHERE session_id = ?
                """,
                (now_iso, session_id),
            )
            self._log_event(conn, session_id, session["account_id"], "CANCELLED", {"reason": reason, "cancelled_at": now_iso})
            self._restore_schedule_from_cancellation(conn, session)

        return {"session_id": session_id, "status": "CANCELLED"}

    # Schedule Reconciliations
    def _apply_schedule_exemptions(
        self,
        conn: sqlite3.Connection,
        session: Dict[str, Any],
        affected_slots: List[Dict[str, Any]],
    ) -> None:
        """
        Excuses overlapping scheduled_activities and marks hourly_records as FAMILY_TIME.
        """
        session_id = session["session_id"]
        account_id = session["account_id"]

        for slot in affected_slots:
            slot_code = slot["slot_code"]
            date_str = slot["date"]

            # Update scheduled_activities: set status to EXCUSED and mark attendance_status to FAMILY_TIME
            conn.execute(
                """
                UPDATE scheduled_activities
                SET status = 'EXCUSED', attendance_status = 'FAMILY_TIME'
                WHERE account_id = ? AND date = ? AND type = 'HOURLY'
                  AND details_json LIKE ?
                """,
                (account_id, date_str, f'%"{slot_code}"%'),
            )

            # Insert or update hourly_records
            conn.execute(
                """
                INSERT INTO hourly_records (
                    hourly_id, date, is_dev_mode, hour_slot, checkpoint_time,
                    primary_activity, status, verification_result
                ) VALUES (?, ?, 0, ?, ?, 'FAMILY_TIME', 'FAMILY_TIME', 'FAMILY_MODE_EXCUSED')
                ON CONFLICT(date, is_dev_mode, hour_slot) DO UPDATE SET
                    status = 'FAMILY_TIME',
                    primary_activity = 'FAMILY_TIME',
                    verification_result = 'FAMILY_MODE_EXCUSED'
                """,
                (f"hr-{date_str}-{slot_code}", date_str, slot_code, slot["slot_start"]),
            )

    def _reconcile_schedule_interruption(
        self,
        conn: sqlite3.Connection,
        session: Dict[str, Any],
        updated_slots: List[Dict[str, Any]],
        interrupt_dt: datetime,
    ) -> None:
        account_id = session["account_id"]

        for slot in updated_slots:
            slot_code = slot["slot_code"]
            date_str = slot["date"]
            classification = slot["classification"]

            if classification == "FAMILY_TIME_INTERRUPTED":
                # Currently active slot when interruption occurred
                conn.execute(
                    """
                    UPDATE scheduled_activities
                    SET attendance_status = 'FAMILY_TIME_INTERRUPTED'
                    WHERE account_id = ? AND date = ? AND type = 'HOURLY'
                      AND details_json LIKE ?
                    """,
                    (account_id, date_str, f'%"{slot_code}"%'),
                )
                conn.execute(
                    """
                    UPDATE hourly_records
                    SET status = 'FAMILY_TIME_INTERRUPTED', verification_result = 'INTERRUPTED_PC_ACTIVITY'
                    WHERE date = ? AND is_dev_mode = 0 AND hour_slot = ?
                    """,
                    (date_str, slot_code),
                )
            elif classification == "RESTORED":
                # Future slot: restore normal scheduling
                conn.execute(
                    """
                    UPDATE scheduled_activities
                    SET status = 'SCHEDULED', attendance_status = 'UPCOMING'
                    WHERE account_id = ? AND date = ? AND type = 'HOURLY'
                      AND details_json LIKE ? AND status = 'EXCUSED'
                    """,
                    (account_id, date_str, f'%"{slot_code}"%'),
                )
                conn.execute(
                    """
                    UPDATE hourly_records
                    SET status = 'UPCOMING', primary_activity = NULL, verification_result = NULL
                    WHERE date = ? AND is_dev_mode = 0 AND hour_slot = ?
                    """,
                    (date_str, slot_code),
                )

    def _finalize_schedule_completion(
        self,
        conn: sqlite3.Connection,
        session: Dict[str, Any],
    ) -> None:
        account_id = session["account_id"]
        affected_slots = json.loads(session["affected_slots_json"] or "[]")
        for slot in affected_slots:
            slot_code = slot["slot_code"]
            date_str = slot["date"]
            conn.execute(
                """
                UPDATE scheduled_activities
                SET status = 'EXCUSED', attendance_status = 'FAMILY_TIME'
                WHERE account_id = ? AND date = ? AND type = 'HOURLY'
                  AND details_json LIKE ?
                """,
                (account_id, date_str, f'%"{slot_code}"%'),
            )
            conn.execute(
                """
                UPDATE hourly_records
                SET status = 'FAMILY_TIME', primary_activity = 'FAMILY_TIME', verification_result = 'FAMILY_MODE_COMPLETED'
                WHERE date = ? AND is_dev_mode = 0 AND hour_slot = ?
                """,
                (date_str, slot_code),
            )

    def _restore_schedule_from_cancellation(
        self,
        conn: sqlite3.Connection,
        session: Dict[str, Any],
    ) -> None:
        account_id = session["account_id"]
        affected_slots = json.loads(session["affected_slots_json"] or "[]")
        for slot in affected_slots:
            slot_code = slot["slot_code"]
            date_str = slot["date"]
            conn.execute(
                """
                UPDATE scheduled_activities
                SET status = 'SCHEDULED', attendance_status = 'UPCOMING'
                WHERE account_id = ? AND date = ? AND type = 'HOURLY'
                  AND details_json LIKE ? AND status = 'EXCUSED'
                """,
                (account_id, date_str, f'%"{slot_code}"%'),
            )
            conn.execute(
                """
                UPDATE hourly_records
                SET status = 'UPCOMING', primary_activity = NULL, verification_result = NULL
                WHERE date = ? AND is_dev_mode = 0 AND hour_slot = ? AND status = 'FAMILY_TIME'
                """,
                (date_str, slot_code),
            )

    def _log_event(
        self,
        conn: sqlite3.Connection,
        session_id: str,
        account_id: str,
        event_type: str,
        payload: Dict[str, Any],
    ) -> None:
        event_id = f"fme-{uuid.uuid4().hex[:12]}"
        conn.execute(
            """
            INSERT INTO family_mode_events (event_id, session_id, account_id, event_type, payload_json, timestamp)
            VALUES (?, ?, ?, ?, ?, ?)
            """,
            (event_id, session_id, account_id, event_type, json.dumps(payload), dt_to_iso(now_ist())),
        )

    def _row_to_dict(self, row: sqlite3.Row) -> Dict[str, Any]:
        return {k: row[k] for k in row.keys()}
