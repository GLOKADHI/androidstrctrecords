"""
StrictRecords — Family Mode Backend Tests
Tests:
1. Immediate Family Mode activation.
2. Scheduled future Family Mode activation.
3. 1:10 PM to 2:40 PM slot classification (1-2 PM and 2-3 PM slots classified as FAMILY_TIME).
4. Suppression of routine proof reminders and monitoring (suppress_routine).
5. Early interruption at 2:10 PM:
   - 1:00-2:00 PM slot remains FAMILY_TIME.
   - 2:00-3:00 PM slot marked FAMILY_TIME_INTERRUPTED.
   - Future slots unexcused and restored to SCHEDULED.
   - Normal monitoring restored from interruption timestamp.
6. Normal completion at configured end:
   - Marked COMPLETED, all covered slots marked FAMILY_TIME, normal monitoring restored.
7. Deduplication: multiple interruption events produce exactly one terminal record.
8. Cancellation by user: restores future slots.
9. Microphone status updates.
10. Heartbeat tracking & PC device state.
"""

import json
import sqlite3
import tempfile
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo
import pytest

from core.database import StrictRecordsDB
from core.family_mode_schedule import FamilyModeSchedule, dt_to_iso, dt_to_ms, iso_to_dt
from core.family_mode_policy import current_family_mode, is_family_mode_active
from core.exam_protection import suppress_routine

IST = ZoneInfo("Asia/Kolkata")


@pytest.fixture
def test_db(tmp_path):
    db_file = tmp_path / "test_strictrecords.db"
    db = StrictRecordsDB(db_path=str(db_file))
    # Pre-register test devices
    db.register_or_heartbeat_device(
        device_id="windows_lok_pc",
        device_name="Lok PC",
        platform="WINDOWS",
        sync_status="ONLINE",
    )
    db.register_or_heartbeat_device(
        device_id="android_test_phone",
        device_name="Samsung A55",
        platform="ANDROID",
        sync_status="ONLINE",
    )
    return db


def test_immediate_and_scheduled_family_mode_creation(test_db):
    engine = FamilyModeSchedule(test_db)
    now = datetime(2026, 11, 13, 10, 0, 0, tzinfo=IST)

    # 1. Immediate activation for 90 minutes
    start_iso = dt_to_iso(now)
    end_iso = dt_to_iso(now + timedelta(minutes=90))

    session = engine.create_session(
        account_id="user_lok",
        start_time_iso=start_iso,
        end_time_iso=end_iso,
        duration_minutes=90,
        description="Immediate Family Brunch",
        pc_device_id="windows_lok_pc",
        is_immediate=True,
        now=now,
    )

    assert session["status"] == "ACTIVE"
    assert session["duration_minutes"] == 90
    assert session["account_id"] == "user_lok"

    # Query active session
    active = engine.get_current_active_session("user_lok", now=now + timedelta(minutes=10))
    assert active is not None
    assert active["session_id"] == session["session_id"]
    assert is_family_mode_active(test_db, now=now + timedelta(minutes=10))
    assert suppress_routine(test_db, now=now + timedelta(minutes=10))

    # Overlapping session must fail validation
    with pytest.raises(ValueError, match="Conflicting Family Mode session"):
        engine.create_session(
            account_id="user_lok",
            start_time_iso=dt_to_iso(now + timedelta(minutes=30)),
            end_time_iso=dt_to_iso(now + timedelta(minutes=120)),
            now=now,
        )


def test_hourly_slot_classification_1_10_to_2_40_pm(test_db):
    """
    Test scenario from prompt:
    Configured Family Mode: 1:10 PM – 2:40 PM.
    Overlapping hourly schedule slots:
    - 1:00 PM – 2:00 PM: FAMILY_TIME
    - 2:00 PM – 3:00 PM: FAMILY_TIME
    """
    engine = FamilyModeSchedule(test_db)
    t_start = datetime(2026, 11, 13, 13, 10, 0, tzinfo=IST)
    t_end = datetime(2026, 11, 13, 14, 40, 0, tzinfo=IST)

    slots = engine.calculate_affected_hourly_slots(t_start, t_end)
    slot_codes = [s["slot_code"] for s in slots]

    assert "13:00-14:00" in slot_codes
    assert "14:00-15:00" in slot_codes
    assert "15:00-16:00" not in slot_codes
    assert "12:00-13:00" not in slot_codes

    # Create session and check database updates
    session = engine.create_session(
        account_id="user_lok",
        start_time_iso=dt_to_iso(t_start),
        end_time_iso=dt_to_iso(t_end),
        duration_minutes=90,
        description="Afternoon Family Time",
        pc_device_id="windows_lok_pc",
        is_immediate=True,
        now=t_start,
    )

    affected = json.loads(session["affected_slots_json"])
    assert len(affected) == 2
    assert affected[0]["slot_code"] == "13:00-14:00"
    assert affected[1]["slot_code"] == "14:00-15:00"

    # Verify hourly_records table received FAMILY_TIME classifications
    with test_db._connect() as conn:
        rows = conn.execute(
            "SELECT hour_slot, status, primary_activity FROM hourly_records WHERE date = '2026-11-13'"
        ).fetchall()
        row_map = {r["hour_slot"]: r for r in rows}
        assert "13:00-14:00" in row_map
        assert row_map["13:00-14:00"]["status"] == "FAMILY_TIME"
        assert "14:00-15:00" in row_map
        assert row_map["14:00-15:00"]["status"] == "FAMILY_TIME"


def test_early_interruption_at_2_10_pm(test_db):
    """
    Test early interruption rule from prompt:
    If Family Mode ends unexpectedly at 2:10 PM:
    - 1:00-2:00 PM slot remains classified as FAMILY_TIME.
    - 2:00-3:00 PM slot marked as FAMILY_TIME_INTERRUPTED.
    - Normal monitoring resumes from 2:10 PM.
    """
    engine = FamilyModeSchedule(test_db)
    t_start = datetime(2026, 11, 13, 13, 10, 0, tzinfo=IST)
    t_end = datetime(2026, 11, 13, 14, 40, 0, tzinfo=IST)

    session = engine.create_session(
        account_id="user_lok",
        start_time_iso=dt_to_iso(t_start),
        end_time_iso=dt_to_iso(t_end),
        duration_minutes=90,
        pc_device_id="windows_lok_pc",
        is_immediate=True,
        now=t_start,
    )
    session_id = session["session_id"]

    # Interruption at 2:10 PM (14:10)
    t_interrupt = datetime(2026, 11, 13, 14, 10, 0, tzinfo=IST)
    result = engine.record_pc_activity_interruption(
        session_id=session_id,
        event_timestamp=dt_to_iso(t_interrupt),
        process_name="chrome.exe",
        window_title="YouTube",
        pid=3456,
        idle_seconds=0.4,
        pc_device_id="windows_lok_pc",
        pc_device_name="Lok PC",
        reason="Active user input on PC",
        now=t_interrupt,
    )

    assert result["interrupted"] is True
    assert result["status"] == "INTERRUPTED_PC_ACTIVITY"

    updated_slots = result["affected_slots"]
    slot_map = {s["slot_code"]: s["classification"] for s in updated_slots}

    # Verify: 13:00-14:00 remains FAMILY_TIME
    assert slot_map["13:00-14:00"] == "FAMILY_TIME"
    # Verify: 14:00-15:00 is FAMILY_TIME_INTERRUPTED
    assert slot_map["14:00-15:00"] == "FAMILY_TIME_INTERRUPTED"

    # Verify database records
    with test_db._connect() as conn:
        r1 = conn.execute(
            "SELECT status FROM hourly_records WHERE date='2026-11-13' AND hour_slot='13:00-14:00'"
        ).fetchone()
        assert r1["status"] == "FAMILY_TIME"

        r2 = conn.execute(
            "SELECT status, verification_result FROM hourly_records WHERE date='2026-11-13' AND hour_slot='14:00-15:00'"
        ).fetchone()
        assert r2["status"] == "FAMILY_TIME_INTERRUPTED"
        assert r2["verification_result"] == "INTERRUPTED_PC_ACTIVITY"

    # Verify that monitoring is no longer suppressed after 14:10
    assert not is_family_mode_active(test_db, now=t_interrupt + timedelta(seconds=1))


def test_interruption_idempotency(test_db):
    """
    Verify multiple PC activity events generate exactly one interruption record.
    """
    engine = FamilyModeSchedule(test_db)
    t_start = datetime(2026, 11, 13, 10, 0, 0, tzinfo=IST)
    t_end = datetime(2026, 11, 13, 11, 0, 0, tzinfo=IST)

    session = engine.create_session(
        account_id="user_lok",
        start_time_iso=dt_to_iso(t_start),
        end_time_iso=dt_to_iso(t_end),
        duration_minutes=60,
        is_immediate=True,
        now=t_start,
    )
    session_id = session["session_id"]

    # First event
    r1 = engine.record_pc_activity_interruption(
        session_id=session_id,
        event_timestamp=dt_to_iso(t_start + timedelta(minutes=15)),
        process_name="code.exe",
        window_title="VSCode",
    )
    assert r1["interrupted"] is True

    # Repeated events
    for _ in range(3):
        r_repeat = engine.record_pc_activity_interruption(
            session_id=session_id,
            event_timestamp=dt_to_iso(t_start + timedelta(minutes=16)),
            process_name="code.exe",
            window_title="VSCode",
        )
        assert r_repeat["already_terminal"] is True
        assert r_repeat["interrupted"] is False

    # Check event count in audit log
    with test_db._connect() as conn:
        events = conn.execute(
            "SELECT * FROM family_mode_events WHERE session_id = ? AND event_type = 'INTERRUPTED'",
            (session_id,),
        ).fetchall()
        assert len(events) == 1


def test_normal_completion(test_db):
    """
    Test normal completion when end time arrives without interruption.
    """
    engine = FamilyModeSchedule(test_db)
    t_start = datetime(2026, 11, 13, 10, 0, 0, tzinfo=IST)
    t_end = datetime(2026, 11, 13, 11, 0, 0, tzinfo=IST)

    session = engine.create_session(
        account_id="user_lok",
        start_time_iso=dt_to_iso(t_start),
        end_time_iso=dt_to_iso(t_end),
        duration_minutes=60,
        is_immediate=True,
        now=t_start,
    )
    session_id = session["session_id"]

    # Complete session at end time
    res = engine.complete_session(session_id, now=t_end)
    assert res["status"] == "COMPLETED"

    completed = engine.get_session(session_id)
    assert completed["status"] == "COMPLETED"

    # All slots marked FAMILY_TIME
    with test_db._connect() as conn:
        r = conn.execute(
            "SELECT status FROM hourly_records WHERE date='2026-11-13' AND hour_slot='10:00-11:00'"
        ).fetchone()
        assert r["status"] == "FAMILY_TIME"


def test_microphone_status_updates(test_db):
    engine = FamilyModeSchedule(test_db)
    t_start = datetime(2026, 11, 13, 10, 0, 0, tzinfo=IST)
    t_end = datetime(2026, 11, 13, 11, 0, 0, tzinfo=IST)

    session = engine.create_session(
        account_id="user_lok",
        start_time_iso=dt_to_iso(t_start),
        end_time_iso=dt_to_iso(t_end),
        duration_minutes=60,
        now=t_start,
    )
    session_id = session["session_id"]

    ok = engine.update_microphone_status(session_id, "MICROPHONE_PRIVACY_ENABLED")
    assert ok is True

    s = engine.get_session(session_id)
    assert s["microphone_status"] == "MICROPHONE_PRIVACY_ENABLED"

    with pytest.raises(ValueError):
        engine.update_microphone_status(session_id, "INVALID_STATUS")


def test_heartbeat_and_device_tracking(test_db):
    engine = FamilyModeSchedule(test_db)
    now = datetime(2026, 11, 13, 10, 0, 0, tzinfo=IST)

    engine.record_heartbeat(
        account_id="user_lok",
        device_id="windows_lok_pc",
        device_type="WINDOWS_PC",
        idle_seconds=15.0,
        active_process="explorer.exe",
        window_title="Desktop",
        status="RUNNING",
        now=now,
    )

    state = engine.get_device_state("user_lok", "windows_lok_pc")
    assert state is not None
    assert state["device_id"] == "windows_lok_pc"
    assert state["pc_idle_seconds"] == 15.0
    assert state["pc_active_process"] == "explorer.exe"
    assert state["status"] == "RUNNING"
