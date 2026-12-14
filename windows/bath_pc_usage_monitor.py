"""
StrictRecords Windows Agent — Interactive PC Usage Monitor for Bath 2 Sessions.
Enforces Section: Dual Bath Sessions, College-Day Eligibility & False Activity Detection.

Features:
- Monitors interactive PC usage during active Bath 2 intervals.
- Distinguishes real interactive use (GetLastInputInfo < 45s, active foreground window)
  from background operations (downloads, updates, antivirus, idle desktop, locked session).
- Automatically marks Bath 2 as FALSE_ACTIVITY_SCHEDULE when interactive usage is confirmed.
- Atomically unsuppresses / restores overlapping hourly activities.
- Preserves Bath 1 validity (Bath 1 is never affected).
- Idempotent: reports each incident once without repeated modifications.
"""

import json
import logging
import os
import sys
from datetime import datetime
from typing import Any, Dict, Optional

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if ROOT_DIR not in sys.path:
    sys.path.insert(0, ROOT_DIR)

from core.database import StrictRecordsDB
from core.daily_college_decision import DailyCollegeDecision
from core.time_window_engine import now_ist
from windows.agent import WindowsWin32Inspector, SAFE_SYSTEM_PROCESSES

logger = logging.getLogger("BathPcUsageMonitor")

# Processes that indicate lock screen, screensaver, or system background state
LOCK_OR_IDLE_PROCESSES = {
    "lockapp.exe",
    "logonui.exe",
    "screensaver.scr",
    "dwm.exe",
    "idle",
    "idle.exe",
    "system",
    "applicationframehost.exe",
}

# Background system services to ignore (antivirus, update workers, spooler)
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
}

IGNORABLE_TITLES = {
    "",
    "program manager",
    "windows default lock screen",
    "lockapp",
    "task switching",
}


class BathPcUsageMonitor:
    """
    Monitors PC usage during Bath 2.
    If interactive use is detected during an active Bath 2 session, marks the activity FALSE_ACTIVITY_SCHEDULE.
    """

    def __init__(self, db: StrictRecordsDB):
        self.db = db
        self.decision_engine = DailyCollegeDecision(db)

    def check_bath2_pc_usage(self, now_dt: Optional[datetime] = None) -> Optional[Dict[str, Any]]:
        """
        Runs one evaluation cycle.
        Returns detection incident dictionary if false activity was detected, else None.
        """
        cur_dt = now_dt or now_ist()
        today = cur_dt.date().isoformat()
        cur_iso = cur_dt.isoformat()

        # 1. Look for today's Bath 2 activity
        with self.db._connect() as conn:
            self.decision_engine.ensure_schema(conn)
            row = conn.execute(
                """
                SELECT * FROM scheduled_activities
                WHERE date = ? AND type = 'BATH'
                  AND (activity_id LIKE '%-BATH-2' OR details_json LIKE '%"occurrence": 2%')
                LIMIT 1
                """,
                (today,)
            ).fetchone()

        if not row:
            return None

        act_id = row["activity_id"]
        status = row["status"]

        # If already marked false or cancelled, skip
        if status in ("FALSE_ACTIVITY_SCHEDULE", "CANCELLED", "COMPLETED", "EXCUSED"):
            return None

        # 2. Check if current time falls within Bath 2 interval
        window_start = row["window_start"]
        window_end = row["window_end"]
        details = json.loads(row["details_json"] or "{}")
        res_start = details.get("reserved_start") or window_start
        res_end = details.get("reserved_end") or window_end

        try:
            start_dt = datetime.fromisoformat(res_start)
            end_dt = datetime.fromisoformat(res_end)
        except Exception:
            return None

        if not (start_dt <= cur_dt <= end_dt):
            return None

        # 3. Check interactive PC usage
        idle_seconds = WindowsWin32Inspector.get_idle_duration_seconds()
        # If user has not touched keyboard or mouse in 45 seconds, considered idle / non-interactive
        if idle_seconds > 45.0:
            return None

        win_info = WindowsWin32Inspector.get_active_window_info()
        process_name = (win_info.get("process_name") or "").lower()
        window_title = (win_info.get("window_title") or "").strip()
        pid = win_info.get("pid", 0)

        # 4. Filter out lock screen, idle desktop, and background services
        if process_name in LOCK_OR_IDLE_PROCESSES:
            return None
        if process_name in BACKGROUND_SERVICES:
            return None
        if process_name == "explorer.exe" and window_title.lower() in IGNORABLE_TITLES:
            return None
        if window_title.lower() in IGNORABLE_TITLES and idle_seconds > 10.0:
            return None

        # Interactive usage detected!
        detection_info = {
            "timestamp": cur_iso,
            "process_name": process_name,
            "window_title": window_title,
            "pid": pid,
            "idle_seconds": idle_seconds,
            "bath_activity_id": act_id,
            "bath_interval": f"{res_start} - {res_end}",
            "reason": "Active user input and interactive foreground application detected during Bath 2 interval"
        }

        logger.warning(
            "FALSE BATH 2 DETECTED: Active PC usage in '%s' (%s, PID %d, idle %.1fs) during Bath 2 [%s to %s]",
            window_title, process_name, pid, idle_seconds, res_start, res_end
        )

        # Record false activity
        result = self.decision_engine.record_bath2_false_activity(
            account=row["account_id"],
            date=today,
            activity_id=act_id,
            detection_info=detection_info
        )

        return result
