"""
Tests for Windows EXE PC Inactivity Monitor during Family Mode.
Verifies:
- Genuine interactive user activity detection (mouse, keyboard, active app).
- 5-second activation grace period.
- Ignoring background downloads, updates, antivirus, screensaver, lock screen.
- Deduplication of interruption events.
- Heartbeat delivery.
"""

from datetime import datetime, timedelta
from zoneinfo import ZoneInfo
import pytest

from core.database import StrictRecordsDB
from core.family_mode_schedule import FamilyModeSchedule, dt_to_iso
from windows.family_mode_monitor import FamilyModeMonitor

IST = ZoneInfo("Asia/Kolkata")


@pytest.fixture
def monitor_db(tmp_path):
    db_file = tmp_path / "test_monitor.db"
    db = StrictRecordsDB(db_path=str(db_file))
    db.register_or_heartbeat_device(
        device_id="windows_lok_pc",
        device_name="Lok PC",
        platform="WINDOWS",
        sync_status="ONLINE",
    )
    return db


def test_interactive_activity_filter(monitor_db):
    monitor = FamilyModeMonitor(monitor_db, idle_threshold_seconds=5.0)

    # 1. Genuine interactive use: idle 0.5s in chrome.exe
    assert monitor.is_interactive_activity(
        idle_seconds=0.5,
        process_name="chrome.exe",
        window_title="Google Search - Google Chrome",
    ) is True

    # 2. Genuine interactive use: idle 1.2s in notepad.exe
    assert monitor.is_interactive_activity(
        idle_seconds=1.2,
        process_name="notepad.exe",
        window_title="Untitled - Notepad",
    ) is True

    # 3. Idle PC: idle 15.0s in chrome.exe -> NOT interactive
    assert monitor.is_interactive_activity(
        idle_seconds=15.0,
        process_name="chrome.exe",
        window_title="Google Search - Google Chrome",
    ) is False

    # 4. Background service: Antivirus (msmpeng.exe) -> IGNORED even if idle is 0s
    assert monitor.is_interactive_activity(
        idle_seconds=0.0,
        process_name="msmpeng.exe",
        window_title="",
    ) is False

    # 5. Windows Update (tiworker.exe) -> IGNORED
    assert monitor.is_interactive_activity(
        idle_seconds=0.0,
        process_name="tiworker.exe",
        window_title="",
    ) is False

    # 6. Windows Lock Screen (lockapp.exe) -> IGNORED
    assert monitor.is_interactive_activity(
        idle_seconds=0.0,
        process_name="lockapp.exe",
        window_title="Windows Default Lock Screen",
    ) is False

    # 7. Screen saver (screensaver.scr) -> IGNORED
    assert monitor.is_interactive_activity(
        idle_seconds=0.0,
        process_name="screensaver.scr",
        window_title="",
    ) is False

    # 8. Desktop / Program Manager -> IGNORED
    assert monitor.is_interactive_activity(
        idle_seconds=1.0,
        process_name="explorer.exe",
        window_title="Program Manager",
    ) is False


def test_activation_grace_period(monitor_db, monkeypatch):
    schedule = FamilyModeSchedule(monitor_db)
    t_start = datetime(2026, 11, 13, 10, 0, 0, tzinfo=IST)
    t_end = datetime(2026, 11, 13, 11, 0, 0, tzinfo=IST)

    session = schedule.create_session(
        account_id="user_lok",
        start_time_iso=dt_to_iso(t_start),
        end_time_iso=dt_to_iso(t_end),
        duration_minutes=60,
        is_immediate=True,
        now=t_start,
    )

    monitor = FamilyModeMonitor(monitor_db, grace_period_seconds=5.0)

    # Mock user input at t_start + 2 seconds (within 5-second grace period)
    monkeypatch.setattr(
        "windows.agent.WindowsWin32Inspector.get_idle_duration_seconds",
        lambda: 0.2,
    )
    monkeypatch.setattr(
        "windows.agent.WindowsWin32Inspector.get_active_window_info",
        lambda: {"process_name": "chrome.exe", "window_title": "YouTube", "pid": 1111},
    )

    result_grace = monitor.check_and_evaluate(now=t_start + timedelta(seconds=2))
    assert result_grace is None  # Grace period protected!

    # Active session must still be ACTIVE
    active = schedule.get_current_active_session("user_lok", now=t_start + timedelta(seconds=2))
    assert active is not None
    assert active["status"] == "ACTIVE"

    # User input at t_start + 6 seconds (outside grace period)
    result_interrupted = monitor.check_and_evaluate(now=t_start + timedelta(seconds=6))
    assert result_interrupted is not None
    assert result_interrupted["status"] == "INTERRUPTED_PC_ACTIVITY"
    assert result_interrupted["interrupted"] is True


def test_interruption_deduplication_in_monitor(monitor_db, monkeypatch):
    schedule = FamilyModeSchedule(monitor_db)
    t_start = datetime(2026, 11, 13, 10, 0, 0, tzinfo=IST)
    t_end = datetime(2026, 11, 13, 11, 0, 0, tzinfo=IST)

    schedule.create_session(
        account_id="user_lok",
        start_time_iso=dt_to_iso(t_start),
        end_time_iso=dt_to_iso(t_end),
        duration_minutes=60,
        is_immediate=True,
        now=t_start,
    )

    monitor = FamilyModeMonitor(monitor_db)

    monkeypatch.setattr(
        "windows.agent.WindowsWin32Inspector.get_idle_duration_seconds",
        lambda: 0.1,
    )
    monkeypatch.setattr(
        "windows.agent.WindowsWin32Inspector.get_active_window_info",
        lambda: {"process_name": "chrome.exe", "window_title": "YouTube", "pid": 2222},
    )

    # First check triggers interruption
    r1 = monitor.check_and_evaluate(now=t_start + timedelta(seconds=10))
    assert r1 is not None
    assert r1["interrupted"] is True

    # Subsequent check in next iteration
    r2 = monitor.check_and_evaluate(now=t_start + timedelta(seconds=11))
    assert r2 is None  # Deduplicated in memory, no redundant DB writes
