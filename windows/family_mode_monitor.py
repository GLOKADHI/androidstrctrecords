"""
StrictRecords Windows EXE — Independent PC Inactivity Monitor for Family Mode
(Sections 5, 6, 7)

Features:
- Minimal background watchdog running inside Windows Desktop EXE.
- Does NOT exit during Family Mode.
- Monitors genuine interactive user activity via Win32 GetLastInputInfo and GetForegroundWindow.
- Enforces a 5-second activation grace period to ignore initial activation clicks.
- Filters out background tasks (antivirus, Windows updates, downloads, screensaver, lock screen).
- Detects genuine interactive PC use: mouse movement, clicks, keyboard input, active foreground applications.
- Does NOT capture keystrokes, passwords, screenshots, or private documents.
- Immediately reports confirmed PC activity interruption to backend and deduplicates reports.
- Emits periodic 5-second heartbeats to maintain cross-device connection health.
"""

from __future__ import annotations

import json
import logging
import os
import sys
import threading
import time
from datetime import datetime
from typing import Any, Dict, Optional
from zoneinfo import ZoneInfo

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if ROOT_DIR not in sys.path:
    sys.path.insert(0, ROOT_DIR)

from core.family_mode_schedule import FamilyModeSchedule, dt_to_iso, dt_to_ms, now_ist
from windows.agent import WindowsWin32Inspector, SAFE_SYSTEM_PROCESSES

logger = logging.getLogger("StrictRecords.FamilyModeMonitor")
IST = ZoneInfo("Asia/Kolkata")

# Processes that indicate lock screen, screensaver, or desktop idle
LOCK_OR_IDLE_PROCESSES = {
    "lockapp.exe",
    "logonui.exe",
    "screensaver.scr",
    "dwm.exe",
    "idle",
    "idle.exe",
    "system",
    "applicationframehost.exe",
    "shellexperiencehost.exe",
    "searchapp.exe",
    "startmenuexperiencehost.exe",
}

# Background system services to ignore (antivirus, update workers, spooler, search)
BACKGROUND_SERVICES = {
    "msmpeng.exe",
    "nissrv.exe",
    "tiworker.exe",
    "trustedinstaller.exe",
    "spoolsv.exe",
    "searchindexer.exe",
    "smartscreen.exe",
    "compattelrunner.exe",
    "sedlauncher.exe",
    "usoclient.exe",
    "mousocoreworker.exe",
    "taskhostw.exe",
    "sihost.exe",
    "conhost.exe",
    "werfault.exe",
}

IGNORABLE_TITLES = {
    "",
    "program manager",
    "windows default lock screen",
    "lockapp",
    "task switching",
    "cortana",
    "search",
}


class FamilyModeMonitor:
    """
    Independent Windows PC inactivity monitor for Family Mode.
    Runs inside the desktop EXE as a lightweight background thread.
    """

    def __init__(
        self,
        db,
        account_id: str = "user_lok",
        device_id: str = "windows_lok_pc",
        device_name: str = "Lok PC",
        stop_event: Optional[threading.Event] = None,
        grace_period_seconds: float = 5.0,
        idle_threshold_seconds: float = 5.0,
    ):
        self.db = db
        self.account_id = account_id
        self.device_id = device_id
        self.device_name = device_name
        self.stop_event = stop_event or threading.Event()
        self.grace_period_seconds = grace_period_seconds
        self.idle_threshold_seconds = idle_threshold_seconds
        self.schedule_engine = FamilyModeSchedule(db)

        self._thread: Optional[threading.Thread] = None
        self._last_heartbeat_time = 0.0
        self._interrupted_sessions: set[str] = set()

    def is_interactive_activity(
        self,
        idle_seconds: float,
        process_name: str,
        window_title: str,
    ) -> bool:
        """
        Determines whether the current PC state represents genuine interactive user activity.
        Returns True only if user performed recent input AND is interacting with a non-ignorable application.
        """
        # If user has not moved mouse or typed in idle_threshold_seconds, considered non-interactive
        if idle_seconds > self.idle_threshold_seconds:
            return False

        proc_lower = (process_name or "").lower().strip()
        title_lower = (window_title or "").lower().strip()

        # Ignore lock screen, screensaver, system background processes
        if proc_lower in LOCK_OR_IDLE_PROCESSES:
            return False
        if proc_lower in BACKGROUND_SERVICES:
            return False
        if proc_lower == "explorer.exe" and title_lower in IGNORABLE_TITLES:
            return False
        if title_lower in IGNORABLE_TITLES and idle_seconds > 2.0:
            return False

        # If it's StrictRecords dashboard itself performing quiet background tasks, ignore if idle > 2s
        if "strictroutines" in proc_lower or "strictrecords" in proc_lower or "python" in proc_lower:
            if idle_seconds > 3.0:
                return False

        # Genuine user input detected in an interactive application!
        return True

    def check_and_evaluate(self, now: Optional[datetime] = None) -> Optional[Dict[str, Any]]:
        """
        Runs one evaluation cycle.
        Returns interruption dict if interactive PC usage detected during active Family Mode, else None.
        """
        cur_now = now or now_ist()
        active_session = self.schedule_engine.get_current_active_session(self.account_id, cur_now)
        if not active_session:
            return None

        session_id = active_session["session_id"]
        # Skip if this session was already marked interrupted by this monitor
        if session_id in self._interrupted_sessions:
            return None

        # Check activation grace period (5 seconds after session start)
        session_start_ms = active_session["start_ms"]
        now_ms = dt_to_ms(cur_now)
        elapsed_seconds = (now_ms - session_start_ms) / 1000.0

        if elapsed_seconds < self.grace_period_seconds:
            logger.debug(
                "Family Mode session %s within activation grace period (%.1fs < %.1fs)",
                session_id, elapsed_seconds, self.grace_period_seconds
            )
            return None

        # Inspect PC activity via Win32 API
        idle_seconds = WindowsWin32Inspector.get_idle_duration_seconds()
        win_info = WindowsWin32Inspector.get_active_window_info()
        process_name = win_info.get("process_name", "")
        window_title = win_info.get("window_title", "")
        pid = win_info.get("pid", 0)

        # Check if activity is interactive
        if not self.is_interactive_activity(idle_seconds, process_name, window_title):
            return None

        # Interactive PC usage confirmed!
        logger.warning(
            "FAMILY MODE PC ACTIVITY DETECTED: '%s' (%s, PID %d, idle %.1fs) during session %s",
            window_title, process_name, pid, idle_seconds, session_id
        )

        self._interrupted_sessions.add(session_id)
        result = self.schedule_engine.record_pc_activity_interruption(
            session_id=session_id,
            event_timestamp=dt_to_iso(cur_now),
            process_name=process_name,
            window_title=window_title,
            pid=pid,
            idle_seconds=idle_seconds,
            pc_device_id=self.device_id,
            pc_device_name=self.device_name,
            reason=f"Interactive user activity detected in '{process_name}' (idle {idle_seconds:.1f}s)",
            now=cur_now,
        )

        return result

    def send_heartbeat(self, now: Optional[datetime] = None) -> None:
        """
        Emits 5-second heartbeat with current PC state.
        """
        cur_now = now or now_ist()
        idle_seconds = WindowsWin32Inspector.get_idle_duration_seconds()
        win_info = WindowsWin32Inspector.get_active_window_info()
        proc_name = win_info.get("process_name", "")
        win_title = win_info.get("window_title", "")

        try:
            self.schedule_engine.record_heartbeat(
                account_id=self.account_id,
                device_id=self.device_id,
                device_type="WINDOWS_PC",
                idle_seconds=idle_seconds,
                active_process=proc_name,
                window_title=win_title,
                status="RUNNING",
                now=cur_now,
            )
        except Exception as exc:
            logger.debug("Family Mode heartbeat error: %s", exc)

    def tick(self) -> None:
        """One monitoring iteration."""
        now = time.time()
        # Send heartbeat every 5 seconds
        if now - self._last_heartbeat_time >= 5.0:
            self.send_heartbeat()
            self._last_heartbeat_time = now

        # Evaluate PC activity against active Family Mode session
        self.check_and_evaluate()

    def start(self) -> None:
        if self._thread and self._thread.is_alive():
            return

        def _loop():
            logger.info("FamilyModeMonitor started on %s (%s)", self.device_name, self.device_id)
            while not self.stop_event.is_set():
                try:
                    self.tick()
                except Exception as exc:
                    logger.warning("Error in FamilyModeMonitor loop: %s", exc)
                self.stop_event.wait(1.0)
            logger.info("FamilyModeMonitor stopped")

        self._thread = threading.Thread(target=_loop, daemon=True, name="SR_FamilyModeMonitor")
        self._thread.start()

    def stop(self) -> None:
        self.stop_event.set()
        if self._thread and self._thread.is_alive():
            self._thread.join(timeout=2.0)
