"""
StrictRecords — Family Mode Runtime Policy
Provides fast in-memory and database queries to determine if Family Mode is active,
allowing automatic suppression of hourly proof reminders and enforcement.
"""

from __future__ import annotations

import json
from datetime import datetime, timezone
from typing import Any, Dict, Optional
from zoneinfo import ZoneInfo

IST = ZoneInfo("Asia/Kolkata")


def current_family_mode(db, now: Optional[datetime] = None, account: str = "user_lok") -> Optional[Dict[str, Any]]:
    """
    Returns active Family Mode session dict if one is currently active and within start_ms..end_ms.
    """
    now = now or datetime.now(IST)
    if now.tzinfo is None:
        now = now.replace(tzinfo=IST)
    now_ms = int(now.timestamp() * 1000)

    try:
        with db._connect() as conn:
            # Check if table exists
            table_check = conn.execute(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='family_mode_sessions'"
            ).fetchone()
            if not table_check:
                return None

            row = conn.execute(
                """
                SELECT * FROM family_mode_sessions
                WHERE account_id = ?
                  AND status = 'ACTIVE'
                  AND start_ms <= ? AND end_ms > ?
                LIMIT 1
                """,
                (account, now_ms, now_ms),
            ).fetchone()
            if not row:
                return None

            session = {k: row[k] for k in row.keys()}
            session["interruption"] = json.loads(session.get("interruption_json") or "{}")
            session["affected_slots"] = json.loads(session.get("affected_slots_json") or "[]")
            return session
    except Exception:
        return None


def is_family_mode_active(db, now: Optional[datetime] = None, account: str = "user_lok") -> bool:
    """
    Quick boolean check: returns True if Family Mode is active right now.
    """
    return current_family_mode(db, now, account) is not None
