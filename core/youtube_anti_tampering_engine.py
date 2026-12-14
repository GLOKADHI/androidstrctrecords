"""
STRICTRECORDS — Centralized YouTube Alternate-Day Rewards, Extension Anti-Tampering,
and EXE Shutdown Penalty Engine.

Authoritative Controller for:
1. Alternate-day YouTube reward schedule (Every 2 calendar days at 9:30 PM IST).
2. Regular points-based YouTube unlock between scheduled nights.
3. Extension disablement / uninstallation detection & 72-hour tampering penalty.
4. Recovery Sunday calculation and schedule re-anchoring.
5. Windows EXE unexpected exit detection & 168-hour (7-day) lock.
6. Centralized YouTube access evaluation & precedence hierarchy.
7. Automatic YouTube tab closure across monitored browsers.
8. Durable incident & reward entitlement ledger.
"""

from __future__ import annotations

import json
import logging
import os
import re
import sys
import threading
import time
import uuid
from datetime import date, datetime, time as dtime, timedelta, timezone
from typing import Any, Dict, List, Optional, Tuple

logger = logging.getLogger("YouTubeAntiTamperingEngine")

# Timezone: Asia/Kolkata (IST = UTC+5:30)
ASIA_KOLKATA = timezone(timedelta(hours=5, minutes=30))
IST = ASIA_KOLKATA

# Schedule Constants
UNLOCK_HOUR = 21
UNLOCK_MINUTE = 30
UNLOCK_TIME_HHMM = "21:30"
REWARD_DURATION_SECONDS = 1200  # 20 minutes

# Penalty Durations
TAMPER_LOCK_EXTENSION_SECONDS = 72 * 3600  # 72 hours (3 days) = 259,200s
TAMPER_LOCK_UNCLEAN_EXIT_SECONDS = 168 * 3600  # 168 hours (7 days) = 604,800s
PENALTY_HOURS_EXTENSION_TAMPER = 72
PENALTY_HOURS_UNCLEAN_SHUTDOWN = 168

# Event Types
EVENT_EXTENSION_TAMPER = "YOUTUBE_EXTENSION_TAMPER_LOCK"
EVENT_UNCLEAN_EXIT = "YOUTUBE_UNCLEAN_EXIT_LOCK"

# Extension Status Types
STATUS_ENABLED = "EXTENSION_ENABLED"
STATUS_DISABLED = "EXTENSION_DISABLED_CONFIRMED"
STATUS_UNINSTALLED = "EXTENSION_UNINSTALLED_CONFIRMED"
STATUS_COMM_FAILED = "EXTENSION_COMMUNICATION_FAILED"
STATUS_BROWSER_CLOSED = "BROWSER_CLOSED"
STATUS_BROWSER_OFFLINE = "BROWSER_OFFLINE"
STATUS_UNKNOWN = "EXTENSION_STATUS_UNKNOWN"

MONITORED_BROWSERS = {
    "chrome.exe", "msedge.exe", "brave.exe", "comet.exe",
    "firefox.exe", "opera.exe", "vivaldi.exe", "arc.exe", "ccleanerbrowser.exe"
}


def now_ist() -> datetime:
    """Returns the current datetime in Asia/Kolkata timezone."""
    return datetime.now(timezone.utc).astimezone(ASIA_KOLKATA)


def to_ist(dt: datetime) -> datetime:
    """Converts any datetime to Asia/Kolkata timezone."""
    if dt.tzinfo is None:
        return dt.replace(tzinfo=ASIA_KOLKATA)
    return dt.astimezone(ASIA_KOLKATA)


def parse_ist_iso(iso_str: str) -> datetime:
    """Parses an ISO format string into an IST datetime."""
    if not iso_str:
        return now_ist()
    clean_str = iso_str.replace("Z", "+00:00")
    try:
        dt = datetime.fromisoformat(clean_str)
        return to_ist(dt)
    except Exception:
        # Fallback for '%Y-%m-%d %H:%M:%S'
        try:
            dt = datetime.strptime(iso_str[:19], "%Y-%m-%d %H:%M:%S")
            return dt.replace(tzinfo=ASIA_KOLKATA)
        except Exception:
            return now_ist()


def is_alternate_day(target_date: Any, anchor_date: Any) -> bool:
    """
    Calculates whether target_date is an alternate day relative to anchor_date.
    Uses calendar day difference: (target_date - anchor_date).days % 2 == 0.
    Immune to month boundaries, leap years, and calendar lengths.
    Accepts date objects or ISO strings (YYYY-MM-DD).
    """
    if isinstance(target_date, str):
        target_date = date.fromisoformat(target_date[:10])
    if isinstance(anchor_date, str):
        anchor_date = date.fromisoformat(anchor_date[:10])
    diff_days = (target_date - anchor_date).days
    return diff_days % 2 == 0


def get_next_eligible_date(from_date: Any, anchor_date: Any) -> date:
    """
    Returns the next eligible date >= from_date where (d - anchor_date).days % 2 == 0.
    Accepts date objects or ISO strings (YYYY-MM-DD).
    """
    if isinstance(from_date, str):
        from_date = date.fromisoformat(from_date[:10])
    if isinstance(anchor_date, str):
        anchor_date = date.fromisoformat(anchor_date[:10])
    if is_alternate_day(from_date, anchor_date):
        return from_date
    return from_date + timedelta(days=1)


def advance_schedule_date(current_date: Any, anchor_date: Any = None) -> date:
    """Advances from current_date by 2 calendar days."""
    if isinstance(current_date, str):
        current_date = date.fromisoformat(current_date[:10])
    return current_date + timedelta(days=2)


def calculate_recovery_sunday(after_dt: datetime) -> date:
    """
    Finds the first Sunday whose 9:30 PM (21:30) IST occurs strictly after after_dt.
    
    Rules:
    - If after_dt is a Sunday:
      - If time is strictly before 21:30 IST: that Sunday is eligible.
      - Else (21:30 has passed): use the following Sunday (7 days later).
    - If after_dt is Monday-Saturday:
      - Advance to the upcoming Sunday.
    """
    dt_ist = to_ist(after_dt)
    weekday = dt_ist.weekday()  # Monday = 0, ..., Sunday = 6
    if weekday == 6:
        # It is Sunday
        unlock_time = dtime(UNLOCK_HOUR, UNLOCK_MINUTE, 0)
        if dt_ist.time() < unlock_time:
            return dt_ist.date()
        else:
            return dt_ist.date() + timedelta(days=7)
    else:
        days_ahead = 6 - weekday
        return dt_ist.date() + timedelta(days=days_ahead)


class YouTubeAntiTamperingEngine:
    _instance: Optional[YouTubeAntiTamperingEngine] = None
    _lock = threading.RLock()

    @classmethod
    def get_instance(cls, db=None) -> YouTubeAntiTamperingEngine:
        with cls._lock:
            if cls._instance is None:
                if db is None:
                    from core.database import StrictRecordsDB
                    db = StrictRecordsDB()
                cls._instance = cls(db)
            elif db is not None:
                cls._instance.db = db
            return cls._instance

    def __init__(self, db):
        self.db = db
        self._last_heartbeat_mono = 0.0
        self._last_heartbeat_time = 0.0
        self._last_heartbeat_browser = ""
        self._last_heartbeat_version = ""
        self._last_confirmed_state = STATUS_UNKNOWN
        self._state_lock = threading.RLock()

    # ── Alternate-Day Schedule State ──

    def get_or_init_schedule_state(
        self, account_id: str = "user_lok", now_dt: Optional[datetime] = None
    ) -> Dict[str, Any]:
        """
        Retrieves or initializes the alternate-day reward schedule state.
        Ensures the schedule is anchored to a persisted eligible date and calculates
        the next eligible date using persisted previous date + 2 calendar days.
        """
        cur_dt = to_ist(now_dt) if now_dt else now_ist()
        today = cur_dt.date()

        with self._state_lock:
            saved = self.db.get_youtube_scheduled_state(account_id)
            if not saved or not saved.get("anchor_date"):
                # Initialize new schedule anchored to today
                anchor_d = today
                state = {
                    "id": f"sched_{account_id}",
                    "account_id": account_id,
                    "anchor_date": anchor_d.isoformat(),
                    "last_scheduled_date": anchor_d.isoformat(),
                    "next_eligible_date": anchor_d.isoformat(),
                    "unlock_time_hhmm": UNLOCK_TIME_HHMM,
                    "timezone": "Asia/Kolkata",
                    "last_claimed_date": "",
                    "last_claimed_at": "",
                    "last_claim_type": "",
                }
                self.db.save_youtube_scheduled_state(state)
            else:
                state = dict(saved)

            try:
                anchor_d = date.fromisoformat(state["anchor_date"])
            except Exception:
                anchor_d = today
                state["anchor_date"] = anchor_d.isoformat()

            try:
                next_d = date.fromisoformat(state.get("next_eligible_date") or anchor_d.isoformat())
            except Exception:
                next_d = anchor_d

            # Reconcile if next_eligible_date has passed
            if next_d < today:
                next_d = get_next_eligible_date(today, anchor_d)
                state["next_eligible_date"] = next_d.isoformat()
                self.db.save_youtube_scheduled_state(state)

            is_today_eligible = is_alternate_day(today, anchor_d)
            unlock_time = dtime(UNLOCK_HOUR, UNLOCK_MINUTE, 0)
            is_unlock_time_reached = is_today_eligible and (cur_dt.time() >= unlock_time)
            claimed_today = (state.get("last_claimed_date") == today.isoformat())

            # A scheduled entitlement is available if today is eligible,
            # time is >= 21:30 IST, and not yet claimed today
            can_claim_scheduled = is_unlock_time_reached and not claimed_today

            # Calculate remaining time until next scheduled reward unlock
            if is_today_eligible and (cur_dt.time() < unlock_time):
                target_dt = datetime.combine(today, unlock_time, tzinfo=ASIA_KOLKATA)
                seconds_until = max(0, int((target_dt - cur_dt).total_seconds()))
                next_unlock_date = today
            elif is_today_eligible and is_unlock_time_reached and not claimed_today:
                seconds_until = 0
                next_unlock_date = today
            else:
                # Next scheduled reward is on a future eligible date
                future_d = get_next_eligible_date(today + timedelta(days=1), anchor_d)
                target_dt = datetime.combine(future_d, unlock_time, tzinfo=ASIA_KOLKATA)
                seconds_until = max(0, int((target_dt - cur_dt).total_seconds()))
                next_unlock_date = future_d

            return {
                "account_id": account_id,
                "anchor_date": anchor_d.isoformat(),
                "next_eligible_date": next_unlock_date.isoformat(),
                "unlock_time_hhmm": UNLOCK_TIME_HHMM,
                "timezone": "Asia/Kolkata",
                "is_today_eligible": is_today_eligible,
                "is_unlock_time_reached": is_unlock_time_reached,
                "can_claim_scheduled": can_claim_scheduled,
                "claimed_today": claimed_today,
                "seconds_until_next_unlock": seconds_until,
                "last_claimed_date": state.get("last_claimed_date", ""),
                "last_claimed_at": state.get("last_claimed_at", ""),
                "last_claim_type": state.get("last_claim_type", ""),
            }

    # ── Tampering Penalties & Active Status ──

    def get_active_penalties(self, now_dt: Optional[datetime] = None) -> Dict[str, Any]:
        """
        Retrieves all currently active, non-overridden tampering penalties.
        Calculates effective combined restrictions.
        """
        cur_dt = to_ist(now_dt) if now_dt else now_ist()
        now_iso = cur_dt.isoformat()

        incidents = self.db.get_active_youtube_tampering_incidents(now_iso)

        ext_active = False
        ext_incident = None
        ext_rem_sec = 0
        ext_expires_at = ""
        ext_recovery_sunday = ""

        unclean_active = False
        unclean_incident = None
        unclean_rem_sec = 0
        unclean_expires_at = ""

        for inc in incidents:
            exp_dt = parse_ist_iso(inc["penalty_expires_at"])
            rem = max(0, int((exp_dt - cur_dt).total_seconds()))
            if rem <= 0:
                continue

            event_type = inc.get("event_type")
            if event_type == EVENT_EXTENSION_TAMPER:
                if rem > ext_rem_sec:
                    ext_active = True
                    ext_incident = inc
                    ext_rem_sec = rem
                    ext_expires_at = inc["penalty_expires_at"]
                    ext_recovery_sunday = inc.get("recovery_eligible_date", "")
            elif event_type == EVENT_UNCLEAN_EXIT:
                if rem > unclean_rem_sec:
                    unclean_active = True
                    unclean_incident = inc
                    unclean_rem_sec = rem
                    unclean_expires_at = inc["penalty_expires_at"]

        effective_active = ext_active or unclean_active
        effective_rem_sec = max(ext_rem_sec, unclean_rem_sec)

        reasons = []
        if ext_active:
            hrs = ext_rem_sec // 3600
            mins = (ext_rem_sec % 3600) // 60
            reasons.append(f"Extension Tamper Lock: {hrs}h {mins}m remaining (Recovery Sunday: {ext_recovery_sunday})")
        if unclean_active:
            hrs = unclean_rem_sec // 3600
            mins = (unclean_rem_sec % 3600) // 60
            reasons.append(f"EXE Unclean Exit Lock: {hrs}h {mins}m remaining")

        effective_reason = " & ".join(reasons) if reasons else "No active tampering penalties."

        return {
            "effective_lock_active": effective_active,
            "effective_lock_reason": effective_reason,
            "effective_lock_remaining_seconds": effective_rem_sec,
            "extension_lock_active": ext_active,
            "extension_lock_remaining_seconds": ext_rem_sec,
            "unclean_exit_lock_active": unclean_active,
            "unclean_exit_lock_remaining_seconds": unclean_rem_sec,
            "recovery_sunday": ext_recovery_sunday,
            "extension_tamper": {
                "active": ext_active,
                "remaining_seconds": ext_rem_sec,
                "expires_at": ext_expires_at,
                "recovery_sunday": ext_recovery_sunday,
                "incident_id": ext_incident.get("incident_id") if ext_incident else None,
            },
            "unclean_exit": {
                "active": unclean_active,
                "remaining_seconds": unclean_rem_sec,
                "expires_at": unclean_expires_at,
                "incident_id": unclean_incident.get("incident_id") if unclean_incident else None,
            },
            "incidents": incidents,
        }

    # ── Centralized Decision Hierarchy ──
    def get_health_qualification_state(self, account_id="user_lok", current_score=0, required_score=80, now_dt=None):
        """Returns (enforce_enabled, eligibility dict) from HealthMaintenanceEngine."""
        cur_dt = to_ist(now_dt) if now_dt else now_ist()
        try:
            from core.health_maintenance_engine import HealthMaintenanceEngine
            hm = HealthMaintenanceEngine.get_instance(self.db)
            enforce = bool(hm.get_settings(account_id).get("enforce_youtube_health_qualification"))
            if not enforce:
                return False, {"eligible": True, "status": "NOT_ENFORCED"}
            return True, hm.evaluate_youtube_health_eligibility(
                date_str=cur_dt.date().isoformat(), account_id=account_id,
                current_score=current_score, required_score=required_score)
        except Exception as exc:
            logger.warning("Health qualification evaluation failed: %s", exc)
            return False, {"eligible": True, "status": "EVALUATION_ERROR"}


    def evaluate_youtube_access(
        self,
        current_score: int,
        required_score: int = 80,
        account_id: str = "user_lok",
        now_dt: Optional[datetime] = None,
        enforce_health_qualification: Optional[bool] = None,
    ) -> Dict[str, Any]:
        """
        Centralized YouTube eligibility decision engine implementing the exact priority hierarchy:
        1. Active tampering penalty: BLOCKED.
        2. Valid active reward entitlement (in-progress): ALLOWED.
        3. Valid scheduled alternate-night entitlement (after 9:30 PM): ALLOWED.
        4. Valid normal points-based entitlement (sufficient points): ALLOWED.
        5. Otherwise: BLOCKED.
        """
        cur_dt = to_ist(now_dt) if now_dt else now_ist()
        now_iso = cur_dt.isoformat()

        # Priority 1: Check active tampering penalties
        penalties = self.get_active_penalties(cur_dt)
        if penalties["effective_lock_active"]:
            rem_sec = penalties["effective_lock_remaining_seconds"]
            hrs = rem_sec // 3600
            mins = (rem_sec % 3600) // 60
            reason = (
                f"YouTube is locked due to active anti-tampering penalty: "
                f"{penalties['effective_lock_reason']} ({hrs}h {mins}m remaining)."
            )
            return {
                "service": "youtube",
                "appName": "YouTube",
                "allowed": False,
                "decision": "BLOCK",
                "reason": reason,
                "statusText": reason,
                "restricted": True,
                "currentScore": current_score,
                "requiredScore": required_score,
                "scoreEligible": False,
                "penalty_active": True,
                "penalties": penalties,
                "can_claim_scheduled": False,
                "remaining_seconds": 0,
            }

        # Priority 2: Check active in-progress reward session
        active_ent = self.db.get_active_youtube_reward_entitlement(account_id, now_iso)
        if active_ent:
            exp_dt = parse_ist_iso(active_ent["expiry_timestamp"])
            rem_sec = max(0, int((exp_dt - cur_dt).total_seconds()))
            if rem_sec > 0:
                source = active_ent.get("reward_source", "SCHEDULED")
                reason = f"YouTube Reward Active ({rem_sec}s remaining · Source: {source})."
                return {
                    "service": "youtube",
                    "appName": "YouTube",
                    "allowed": True,
                    "decision": "ALLOW",
                    "reason": reason,
                    "statusText": reason,
                    "restricted": False,
                    "currentScore": current_score,
                    "requiredScore": required_score,
                    "scoreEligible": True,
                    "penalty_active": False,
                    "active_entitlement": active_ent,
                    "remaining_seconds": rem_sec,
                    "reward_source": source,
                }

        # Priority 2.5: Health & Maintenance qualification (opt-in; never bypasses P1/P2 or later rules)
        cfg_enforce, health_qual = self.get_health_qualification_state(
            account_id=account_id, current_score=current_score,
            required_score=required_score, now_dt=cur_dt,
        )
        must_enforce_health = cfg_enforce if enforce_health_qualification is None else bool(enforce_health_qualification)
        if must_enforce_health and not health_qual.get("eligible"):
            missing = health_qual.get("missing_requirements") or ["Complete 3 meals and the daily activity goal."]
            reason = f"Health & Maintenance qualification required ({health_qual.get('status', 'NOT_ELIGIBLE')}): {missing[0]}"
            return {
                "service": "youtube", "appName": "YouTube", "allowed": False, "decision": "BLOCK",
                "reason": reason, "statusText": reason, "restricted": True,
                "currentScore": current_score, "requiredScore": required_score,
                "scoreEligible": current_score >= required_score, "penalty_active": False,
                "can_claim_scheduled": False, "remaining_seconds": 0,
                "health_qualification": health_qual,
            }

        # Priority 3: Check scheduled alternate-night entitlement
        sched = self.get_or_init_schedule_state(account_id, cur_dt)
        if sched["can_claim_scheduled"]:
            reason = (
                f"Scheduled Alternate-Day Reward Available: Unlocked after 9:30 PM IST. "
                f"Points requirement bypassed for this scheduled night."
            )
            return {
                "service": "youtube",
                "appName": "YouTube",
                "allowed": True,
                "decision": "ALLOW",
                "reason": reason,
                "statusText": reason,
                "restricted": False,
                "currentScore": current_score,
                "requiredScore": required_score,
                "scoreEligible": True,
                "penalty_active": False,
                "can_claim_scheduled": True,
                "schedule": sched,
                "remaining_seconds": 1200,
                "reward_source": "SCHEDULED",
            }

        # Priority 4: Normal points-based entitlement
        score_eligible = (current_score >= required_score)
        if score_eligible:
            reason = f"Allowed by points policy (Score {current_score}/{required_score})."
            return {
                "service": "youtube",
                "appName": "YouTube",
                "allowed": True,
                "decision": "ALLOW",
                "reason": reason,
                "statusText": reason,
                "restricted": False,
                "currentScore": current_score,
                "requiredScore": required_score,
                "scoreEligible": True,
                "penalty_active": False,
                "can_claim_scheduled": False,
                "remaining_seconds": 0,
                "reward_source": "POINTS_BASED",
            }

        # Priority 5: Otherwise BLOCKED
        next_date_str = sched.get("next_eligible_date", "")
        reason = (
            f"Score {current_score}/{required_score} is below threshold ({required_score} pts needed). "
            f"Next scheduled reward: {next_date_str} at 9:30 PM IST."
        )
        return {
            "service": "youtube",
            "appName": "YouTube",
            "allowed": False,
            "decision": "BLOCK",
            "reason": reason,
            "statusText": reason,
            "restricted": True,
            "currentScore": current_score,
            "requiredScore": required_score,
            "scoreEligible": False,
            "penalty_active": False,
            "can_claim_scheduled": False,
            "schedule": sched,
            "remaining_seconds": 0,
        }

    # ── Claiming Rewards ──

    def claim_scheduled_reward(
        self,
        account_id: str = "user_lok",
        client_id: str = "WINDOWS_EXE",
        current_score: int = 0,
        now_dt: Optional[datetime] = None,
        claim_request_id: Optional[str] = None,
    ) -> Dict[str, Any]:
        """
        Claims the scheduled alternate-day YouTube reward.
        Permits access even when points are below normal threshold.
        Enforces one entitlement per eligible date with no stacking.
        Advances next scheduled date by 2 calendar days.
        """
        cur_dt = to_ist(now_dt) if now_dt else now_ist()
        today = cur_dt.date()
        now_iso = cur_dt.isoformat()

        # 0. Idempotent re-entry check for claim_request_id
        if claim_request_id:
            try:
                with self.db._connect() as conn:
                    row = conn.execute(
                        "SELECT * FROM youtube_reward_entitlements WHERE metadata_json LIKE ? ORDER BY created_at DESC LIMIT 1",
                        (f'%"{claim_request_id}"%',)
                    ).fetchone()
                    if row:
                        ent = dict(row)
                        return {
                            "success": True,
                            "entitlement_id": ent["entitlement_id"],
                            "reward_source": ent["reward_source"],
                            "duration_seconds": ent["duration_seconds"],
                            "expiry_timestamp": ent["expiry_timestamp"],
                            "idempotent_reentry": True,
                        }
            except Exception as e:
                logger.warning("Failed to check claim_request_id idempotency: %s", e)

        # 1. Verify no tampering penalty is active
        penalties = self.get_active_penalties(cur_dt)
        if penalties["effective_lock_active"]:
            return {
                "success": False,
                "error": f"Cannot claim reward while anti-tampering penalty is active: {penalties['effective_lock_reason']}",
                "blocked": True,
            }

        # 2. Check for conflicting active entitlement
        active_ent = self.db.get_active_youtube_reward_entitlement(account_id, now_iso)
        if active_ent:
            return {
                "success": False,
                "error": f"An active YouTube reward session is already running (expires {active_ent.get('expiry_timestamp')}).",
                "active_entitlement": active_ent,
            }

        # 3. Verify schedule eligibility
        sched = self.get_or_init_schedule_state(account_id, cur_dt)
        if not sched["is_today_eligible"]:
            return {
                "success": False,
                "error": f"Today ({today}) is not an eligible scheduled reward date. Next: {sched['next_eligible_date']}.",
            }

        if not sched["is_unlock_time_reached"]:
            return {
                "success": False,
                "error": f"Scheduled reward unlocks at 9:30 PM IST ({sched['seconds_until_next_unlock']}s remaining).",
            }

        if sched["claimed_today"]:
            return {
                "success": False,
                "error": "Scheduled reward has already been claimed for today.",
            }

        # 4. Create scheduled reward entitlement (exactly 20 minutes = 1200s)
        exp_dt = cur_dt + timedelta(seconds=REWARD_DURATION_SECONDS)
        exp_iso = exp_dt.isoformat()
        entitlement_id = f"yt_sched_{today.strftime('%Y%m%d')}_{uuid.uuid4().hex[:8]}"

        meta = {"client_id": client_id, "anchor_date": sched["anchor_date"]}
        if claim_request_id:
            meta["claim_request_id"] = claim_request_id

        self.db.create_youtube_reward_entitlement({
            "entitlement_id": entitlement_id,
            "account_id": account_id,
            "reward_source": "SCHEDULED",
            "eligible_date": today.isoformat(),
            "eligible_timestamp": now_iso,
            "points_at_claim": current_score,
            "claim_timestamp": now_iso,
            "duration_seconds": REWARD_DURATION_SECONDS,
            "state": "ACTIVE",
            "activation_timestamp": now_iso,
            "expiry_timestamp": exp_iso,
            "consumption_seconds": 0,
            "metadata": meta,
        })

        # 5. Advance next scheduled date by 2 calendar days
        anchor_d = date.fromisoformat(sched["anchor_date"])
        next_d = advance_schedule_date(today, anchor_d)
        updated_state = {
            "account_id": account_id,
            "anchor_date": sched["anchor_date"],
            "last_scheduled_date": today.isoformat(),
            "next_eligible_date": next_d.isoformat(),
            "unlock_time_hhmm": UNLOCK_TIME_HHMM,
            "timezone": "Asia/Kolkata",
            "last_claimed_date": today.isoformat(),
            "last_claimed_at": now_iso,
            "last_claim_type": "SCHEDULED",
        }
        self.db.save_youtube_scheduled_state(updated_state)

        logger.info(
            "Scheduled YouTube reward claimed successfully: %s (expires %s IST, next eligible: %s)",
            entitlement_id, exp_iso, next_d.isoformat()
        )

        return {
            "success": True,
            "entitlement_id": entitlement_id,
            "reward_source": "SCHEDULED",
            "duration_seconds": REWARD_DURATION_SECONDS,
            "expiry_timestamp": exp_iso,
            "next_eligible_date": next_d.isoformat(),
        }

    def claim_points_based_reward(
        self,
        account_id: str = "user_lok",
        current_score: int = 0,
        required_score: int = 80,
        client_id: str = "WINDOWS_EXE",
        now_dt: Optional[datetime] = None,
        claim_request_id: Optional[str] = None,
    ) -> Dict[str, Any]:
        """
        Claims a normal points-based YouTube reward between scheduled nights.
        Requires current_score >= required_score and no active penalties.
        """
        cur_dt = to_ist(now_dt) if now_dt else now_ist()
        today = cur_dt.date()
        now_iso = cur_dt.isoformat()

        # 0. Idempotent re-entry check for claim_request_id
        if claim_request_id:
            try:
                with self.db._connect() as conn:
                    row = conn.execute(
                        "SELECT * FROM youtube_reward_entitlements WHERE metadata_json LIKE ? ORDER BY created_at DESC LIMIT 1",
                        (f'%"{claim_request_id}"%',)
                    ).fetchone()
                    if row:
                        ent = dict(row)
                        return {
                            "success": True,
                            "entitlement_id": ent["entitlement_id"],
                            "reward_source": ent["reward_source"],
                            "duration_seconds": ent["duration_seconds"],
                            "expiry_timestamp": ent["expiry_timestamp"],
                            "idempotent_reentry": True,
                        }
            except Exception as e:
                logger.warning("Failed to check claim_request_id idempotency: %s", e)

        # 1. Verify no tampering penalty is active
        penalties = self.get_active_penalties(cur_dt)
        if penalties["effective_lock_active"]:
            return {
                "success": False,
                "error": f"Cannot claim reward while anti-tampering penalty is active: {penalties['effective_lock_reason']}",
                "blocked": True,
            }

        # 2. Check for conflicting active entitlement
        active_ent = self.db.get_active_youtube_reward_entitlement(account_id, now_iso)
        if active_ent:
            return {
                "success": False,
                "error": f"An active YouTube reward session is already running (expires {active_ent.get('expiry_timestamp')}).",
                "active_entitlement": active_ent,
            }

        # 3. Verify score requirement strictly
        if current_score < required_score:
            remaining = max(0, required_score - current_score)
            return {
                "success": False,
                "error": f"Insufficient confirmed points ({current_score}/{required_score}). You need {required_score} points to unlock YouTube ({remaining} points needed).",
                "current_score": current_score,
                "required_score": required_score,
                "remaining_points_needed": remaining,
            }

        # 4. Create points-based reward entitlement
        exp_dt = cur_dt + timedelta(seconds=REWARD_DURATION_SECONDS)
        exp_iso = exp_dt.isoformat()
        entitlement_id = f"yt_points_{today.strftime('%Y%m%d')}_{uuid.uuid4().hex[:8]}"

        meta = {"client_id": client_id}
        if claim_request_id:
            meta["claim_request_id"] = claim_request_id

        self.db.create_youtube_reward_entitlement({
            "entitlement_id": entitlement_id,
            "account_id": account_id,
            "reward_source": "POINTS_BASED",
            "eligible_date": today.isoformat(),
            "eligible_timestamp": now_iso,
            "points_at_claim": current_score,
            "claim_timestamp": now_iso,
            "duration_seconds": REWARD_DURATION_SECONDS,
            "state": "ACTIVE",
            "activation_timestamp": now_iso,
            "expiry_timestamp": exp_iso,
            "consumption_seconds": 0,
            "metadata": meta,
        })

        logger.info(
            "Points-based YouTube reward claimed: %s (score %d/%d, expires %s IST)",
            entitlement_id, current_score, required_score, exp_iso
        )

        return {
            "success": True,
            "entitlement_id": entitlement_id,
            "reward_source": "POINTS_BASED",
            "duration_seconds": REWARD_DURATION_SECONDS,
            "expiry_timestamp": exp_iso,
        }

    # ── Extension Tampering Recording & Recovery ──

    def record_extension_tampering(
        self,
        event_status: str = STATUS_DISABLED,
        evidence: Any = None,
        browser_name: str = "",
        extension_id: str = "iincmekgilffpjmmmcgloliadppioajc",
        extension_version: str = "1.3.0",
        now_dt: Optional[datetime] = None,
        **kwargs,
    ) -> Dict[str, Any]:
        """
        Records a confirmed extension disablement or uninstallation event.
        Applies YOUTUBE_EXTENSION_TAMPER_LOCK for 72 continuous hours.
        Sets recovery Sunday after penalty expires as the new anchor date.
        Immediately dispatches YouTube tab closure.
        """
        if "event_type" in kwargs:
            event_status = kwargs["event_type"]
        if "browser" in kwargs and not browser_name:
            browser_name = kwargs["browser"]
        if "details" in kwargs and evidence is None:
            evidence = kwargs["details"]

        # Normalize status
        if event_status in ("EXTENSION_DISABLED", STATUS_DISABLED):
            canonical_status = STATUS_DISABLED
        elif event_status in ("EXTENSION_UNINSTALLED", STATUS_UNINSTALLED):
            canonical_status = STATUS_UNINSTALLED
        else:
            return {
                "success": False,
                "error": f"Status '{event_status}' is not a confirmed tampering event. Penalty withheld.",
            }

        cur_dt = to_ist(now_dt) if now_dt else now_ist()
        now_iso = cur_dt.isoformat()

        # Idempotency check: If an extension tamper lock is already active,
        # return existing without shortening or duplicating
        active_penalties = self.get_active_penalties(cur_dt)
        if active_penalties["extension_tamper"]["active"]:
            logger.info("Extension tamper penalty is already active; preserving existing restriction.")
            return {
                "success": True,
                "incident_id": active_penalties["extension_tamper"]["incident_id"],
                "expires_at": active_penalties["extension_tamper"]["expires_at"],
                "recovery_sunday": active_penalties["extension_tamper"]["recovery_sunday"],
                "retained_existing": True,
            }

        # Duration: 72 continuous hours (3 days)
        expires_dt = cur_dt + timedelta(seconds=TAMPER_LOCK_EXTENSION_SECONDS)
        expires_iso = expires_dt.isoformat()

        # Recovery Sunday calculation: First Sunday whose 9:30 PM occurs AFTER penalty expires
        recovery_sunday = calculate_recovery_sunday(expires_dt)

        incident_id = f"yt_ext_tamper_{cur_dt.strftime('%Y%m%d_%H%M%S')}_{uuid.uuid4().hex[:6]}"

        self.db.record_youtube_tampering_incident({
            "incident_id": incident_id,
            "event_type": EVENT_EXTENSION_TAMPER,
            "device_id": "windows_lok_pc",
            "session_id": getattr(self.db, "current_process_session_id", "current_session") or "session_main",
            "browser_name": browser_name or "Chrome",
            "extension_id": extension_id,
            "extension_version": extension_version,
            "incident_timestamp": now_iso,
            "detection_source": "EXTENSION_MONITOR",
            "evidence": evidence,
            "penalty_duration_seconds": TAMPER_LOCK_EXTENSION_SECONDS,
            "penalty_expires_at": expires_iso,
            "recovery_eligible_date": recovery_sunday.isoformat(),
            "previous_policy_version": 1,
            "current_policy_version": 2,
            "admin_override": 0,
        })

        # Re-anchor the alternate-day schedule to the recovery Sunday
        self.db.save_youtube_scheduled_state({
            "account_id": "user_lok",
            "anchor_date": recovery_sunday.isoformat(),
            "last_scheduled_date": recovery_sunday.isoformat(),
            "next_eligible_date": recovery_sunday.isoformat(),
            "unlock_time_hhmm": UNLOCK_TIME_HHMM,
            "timezone": "Asia/Kolkata",
            "last_claimed_date": "",
            "last_claimed_at": "",
            "last_claim_type": "",
        })

        # Close open YouTube tabs across all monitored browsers
        closed_count = self.close_open_youtube_tabs(reason="Extension tampering confirmed: 72-hour YouTube lock active.")
        self.set_confirmed_extension_state(canonical_status, browser_name or "chrome.exe")

        logger.warning(
            "Confirmed extension tampering applied: %s (%s). YouTube locked for 72h until %s. Recovery Sunday: %s. Closed %d YouTube tabs.",
            incident_id, canonical_status, expires_iso, recovery_sunday.isoformat(), closed_count
        )

        return {
            "success": True,
            "incident_id": incident_id,
            "event_type": EVENT_EXTENSION_TAMPER,
            "incident_type": canonical_status,
            "penalty_duration_hours": 72,
            "penalty_duration_seconds": TAMPER_LOCK_EXTENSION_SECONDS,
            "expires_at": expires_iso,
            "recovery_sunday": recovery_sunday.isoformat(),
            "closed_tabs": closed_count,
            "is_active": 1,
        }

    # ── Unexpected EXE Shutdown Recording ──

    def record_unclean_exit(
        self,
        session_id: str = None,
        evidence: Any = None,
        now_dt: Optional[datetime] = None,
        **kwargs,
    ) -> Dict[str, Any]:
        if session_id is None:
            session_id = str(kwargs.get("last_session_id", "session_unclean"))
        if evidence is None:
            evidence = kwargs.get("details", {"reason": "Process exited unexpectedly without clean shutdown marker"})
        """
        Records an unexpected / disruptive Windows EXE shutdown incident.
        Applies YOUTUBE_UNCLEAN_EXIT_LOCK for 168 continuous hours (7 days).
        Immediately dispatches YouTube tab closure.
        """
        cur_dt = to_ist(now_dt) if now_dt else now_ist()
        now_iso = cur_dt.isoformat()

        # Idempotency check: Do not shorten or duplicate if already active
        active_penalties = self.get_active_penalties(cur_dt)
        if active_penalties["unclean_exit"]["active"]:
            logger.info("Unclean exit penalty is already active; preserving existing restriction.")
            return {
                "success": True,
                "incident_id": active_penalties["unclean_exit"]["incident_id"],
                "expires_at": active_penalties["unclean_exit"]["expires_at"],
                "retained_existing": True,
            }

        expires_dt = cur_dt + timedelta(seconds=TAMPER_LOCK_UNCLEAN_EXIT_SECONDS)
        expires_iso = expires_dt.isoformat()

        incident_id = f"yt_unclean_exit_{cur_dt.strftime('%Y%m%d_%H%M%S')}_{uuid.uuid4().hex[:6]}"

        self.db.record_youtube_tampering_incident({
            "incident_id": incident_id,
            "event_type": EVENT_UNCLEAN_EXIT,
            "device_id": "windows_lok_pc",
            "session_id": session_id or "proc_unknown",
            "browser_name": "",
            "extension_id": "",
            "extension_version": "",
            "incident_timestamp": now_iso,
            "detection_source": "PROCESS_INTEGRITY_WATCHDOG",
            "evidence": evidence,
            "penalty_duration_seconds": TAMPER_LOCK_UNCLEAN_EXIT_SECONDS,
            "penalty_expires_at": expires_iso,
            "recovery_eligible_date": "",
            "previous_policy_version": 1,
            "current_policy_version": 2,
            "admin_override": 0,
        })

        closed_count = self.close_open_youtube_tabs(reason="Unexpected EXE termination: 7-day YouTube lock active.")

        logger.warning(
            "Unexpected EXE exit penalty applied: %s (session %s). YouTube locked for 168h until %s. Closed %d YouTube tabs.",
            incident_id, session_id, expires_iso, closed_count
        )

        return {
            "success": True,
            "incident_id": incident_id,
            "event_type": EVENT_UNCLEAN_EXIT,
            "penalty_duration_seconds": TAMPER_LOCK_UNCLEAN_EXIT_SECONDS,
            "expires_at": expires_iso,
            "closed_tabs": closed_count,
        }

    def check_startup_shutdown_integrity(
        self, current_session_id: str, now_dt: Optional[datetime] = None
    ) -> Optional[Dict[str, Any]]:
        """
        Validates shutdown integrity on EXE startup.
        Inspects the last process session in app_process_sessions.
        If previous session had clean_exit == 0 and was not cleanly shut down or an OS reboot:
        records STRICTRECORDS_UNEXPECTED_EXIT and applies 7-day lock.
        """
        cur_dt = to_ist(now_dt) if now_dt else now_ist()

        unclean = self.db.get_last_unclean_process_session(current_session_id=current_session_id)
        if not unclean:
            return None

        # Verify status is not clean or OS shutdown
        status = unclean.get("status", "")
        clean_exit = unclean.get("clean_exit", 0)
        exit_type = unclean.get("exit_type", "")

        if clean_exit == 1 or status in ("CLEAN_SHUTDOWN", "OS_SHUTDOWN", "RECOVERED") or exit_type == "NORMAL":
            return None

        evidence = {
            "prior_session_id": unclean.get("session_id"),
            "pid": unclean.get("pid"),
            "started_at": unclean.get("started_at"),
            "status": status,
            "exit_type": exit_type,
            "detection": "STARTUP_INTEGRITY_CHECK",
        }

        # Apply 7-day penalty
        res = self.record_unclean_exit(
            session_id=unclean.get("session_id", "unclean_prior"),
            evidence=evidence,
            now_dt=cur_dt,
        )

        # Mark previous session as INTERRUPTED
        with self.db._connect() as conn:
            conn.execute(
                "UPDATE app_process_sessions SET status = 'INTERRUPTED' WHERE session_id = ?",
                (unclean.get("session_id"),)
            )

        return res

    def record_graceful_shutdown_intent(self, session_id: str = None, **kwargs) -> bool:
        """Records shutdown intent during deliberate exit."""
        if not session_id:
            session_id = getattr(self.db, "current_process_session_id", None) or kwargs.get("last_session_id")
        if not session_id:
            with self.db._connect() as conn:
                r = conn.execute("SELECT session_id FROM app_process_sessions ORDER BY start_timestamp DESC LIMIT 1").fetchone()
                if r:
                    session_id = r[0]
        if not session_id:
            return False
        with self.db._connect() as conn:
            conn.execute(
                "UPDATE app_process_sessions SET status = 'SHUTTING_DOWN' WHERE session_id = ?",
                (session_id,)
            )
        return True

    def record_graceful_shutdown_complete(self, session_id: str = None, exit_type: str = "NORMAL", **kwargs) -> bool:
        """Records confirmed clean shutdown completion. Never creates a YouTube penalty."""
        if not session_id:
            session_id = getattr(self.db, "current_process_session_id", None) or kwargs.get("last_session_id")
        if not session_id:
            with self.db._connect() as conn:
                r = conn.execute("SELECT session_id FROM app_process_sessions ORDER BY start_timestamp DESC LIMIT 1").fetchone()
                if r:
                    session_id = r[0]
        if not session_id:
            return False
        return self.db.record_process_session_clean_exit(session_id=session_id, exit_type=exit_type)

    # ── YouTube Tab Closure & Window Enforcement ──

    def close_open_youtube_tabs(self, reason: str = "YouTube restricted") -> int:
        """
        Scans managed browser windows and closes open YouTube watch/player tabs.
        Does not terminate browser processes or close unrelated tabs.
        """
        closed_count = 0
        if sys.platform != "win32":
            return closed_count

        try:
            import win32gui
            import win32process
        except ImportError:
            return closed_count

        try:
            from windows.native_browser_bridge import NativeBrowserBridge
            bridge = NativeBrowserBridge()
        except Exception:
            bridge = None

        def enum_window_callback(hwnd, extra):
            nonlocal closed_count
            if not win32gui.IsWindowVisible(hwnd):
                return True

            title = win32gui.GetWindowText(hwnd)
            if not title:
                return True

            _, pid = win32process.GetWindowThreadProcessId(hwnd)
            try:
                import psutil
                proc = psutil.Process(pid)
                proc_name = proc.name().lower()
            except Exception:
                proc_name = ""

            if proc_name not in MONITORED_BROWSERS:
                return True

            title_lower = title.lower()
            if "youtube" in title_lower or "youtu.be" in title_lower:
                logger.info("Found open YouTube tab window: HWND=%d, PID=%d, Proc=%s, Title='%s'", hwnd, pid, proc_name, title)
                # 1. Try NativeBrowserBridge single tab closure
                closed = False
                if bridge and bridge.connected:
                    try:
                        snapshot = bridge.inspect(hwnd, proc_name)
                        if snapshot.get("supported") and snapshot.get("target") == "youtube":
                            bridge.close(snapshot)
                            closed = True
                            closed_count += 1
                            logger.info("Closed YouTube tab via NativeBrowserBridge: HWND=%d", hwnd)
                    except Exception as err:
                        logger.debug("NativeBrowserBridge close failed: %s", err)

                # 2. Safe tab-close fallback: send WM_KEYDOWN/WM_KEYUP VK_CONTROL+W to tab window
                if not closed:
                    try:
                        import win32con
                        win32gui.PostMessage(hwnd, win32con.WM_KEYDOWN, ord('W'), 0x00110001)
                        win32gui.PostMessage(hwnd, win32con.WM_KEYUP, ord('W'), 0xC0110001)
                        closed_count += 1
                        logger.info("Dispatched Ctrl+W to YouTube tab: HWND=%d", hwnd)
                    except Exception as err:
                        logger.warning("Tab close fallback failed: %s", err)
            return True

        try:
            win32gui.EnumWindows(enum_window_callback, None)
        except Exception as e:
            logger.warning("Error enumerating windows for tab closure: %s", e)

        return closed_count

    # ── Extension Heartbeat & State Evaluation ──

    def note_extension_heartbeat(
        self, browser: str = "", version: str = "", monotonic_ts: Optional[float] = None
    ) -> None:
        """Records an authenticated heartbeat from the browser extension."""
        with self._state_lock:
            self._last_heartbeat_mono = monotonic_ts or time.monotonic()
            self._last_heartbeat_time = time.time()
            self._last_heartbeat_browser = browser or self._last_heartbeat_browser or "Chrome"
            self._last_heartbeat_version = version or self._last_heartbeat_version or "1.3.0"
            self._last_confirmed_state = STATUS_ENABLED

    def get_extension_integrity_status(
        self, max_staleness_seconds: float = 45.0, now_mono: Optional[float] = None
    ) -> Dict[str, Any]:
        """
        Evaluates the current browser extension health state.
        Properly distinguishes:
        - EXTENSION_ENABLED
        - EXTENSION_DISABLED_CONFIRMED
        - EXTENSION_UNINSTALLED_CONFIRMED
        - EXTENSION_COMMUNICATION_FAILED
        - BROWSER_CLOSED
        - BROWSER_OFFLINE
        - EXTENSION_STATUS_UNKNOWN
        """
        now = now_mono if now_mono is not None else time.monotonic()

        # Check if any monitored browser is running
        browser_running = False
        running_browsers = []
        try:
            import psutil
            for p in psutil.process_iter(attrs=["name"]):
                try:
                    name = p.info["name"].lower()
                    if name in MONITORED_BROWSERS:
                        browser_running = True
                        if name not in running_browsers:
                            running_browsers.append(name)
                except Exception:
                    pass
        except Exception:
            # Fallback
            browser_running = True

        with self._state_lock:
            last_mono = self._last_heartbeat_mono
            last_ts = self._last_heartbeat_time
            last_browser = self._last_heartbeat_browser or (running_browsers[0] if running_browsers else "Chrome")
            last_version = self._last_heartbeat_version or "1.3.0"
            confirmed_state = self._last_confirmed_state

            if confirmed_state:
                return {
                    "status": confirmed_state,
                    "state": confirmed_state,
                    "status_label": confirmed_state,
                    "installed": (confirmed_state != STATUS_UNINSTALLED),
                    "enabled": (confirmed_state == STATUS_ENABLED),
                    "connected": (confirmed_state == STATUS_ENABLED),
                    "browser": last_browser,
                    "monitored_browser": last_browser,
                    "version": last_version,
                    "last_heartbeat": datetime.fromtimestamp(last_ts).isoformat() if last_ts else "",
                    "running_browsers": running_browsers,
                }

            if not browser_running:
                # Browser is closed. Not a disablement incident!
                return {
                    "state": STATUS_BROWSER_CLOSED,
                    "status_label": "Browser Closed",
                    "installed": True,
                    "enabled": True,
                    "connected": False,
                    "browser": last_browser,
                    "version": last_version,
                    "last_heartbeat_iso": datetime.fromtimestamp(last_ts).isoformat() if last_ts else "",
                    "running_browsers": [],
                }

            # If an explicit disable or uninstall was confirmed via management API:
            if confirmed_state in (STATUS_DISABLED, STATUS_UNINSTALLED):
                return {
                    "state": confirmed_state,
                    "status_label": "Extension Tampering Confirmed" if confirmed_state == STATUS_DISABLED else "Extension Uninstalled",
                    "installed": (confirmed_state != STATUS_UNINSTALLED),
                    "enabled": False,
                    "connected": False,
                    "browser": last_browser,
                    "version": last_version,
                    "last_heartbeat_iso": datetime.fromtimestamp(last_ts).isoformat() if last_ts else "",
                    "running_browsers": running_browsers,
                }

            # Browser is running: check heartbeat staleness
            time_since_hb = (now - last_mono) if last_mono > 0 else 999999.0
            if last_mono > 0 and time_since_hb <= max_staleness_seconds:
                return {
                    "state": STATUS_ENABLED,
                    "status_label": "Extension Active & Communicating",
                    "installed": True,
                    "enabled": True,
                    "connected": True,
                    "browser": last_browser,
                    "version": last_version,
                    "last_heartbeat_iso": datetime.fromtimestamp(last_ts).isoformat() if last_ts else "",
                    "time_since_heartbeat_seconds": int(time_since_hb),
                    "running_browsers": running_browsers,
                }
            else:
                # Browser open, but heartbeat not received within 45s:
                # Treated as COMMUNICATION_FAILED, NOT DELIBERATE TAMPERING!
                return {
                    "state": STATUS_COMM_FAILED,
                    "status_label": "Extension Communication Awaiting Check",
                    "installed": True,
                    "enabled": True,
                    "connected": False,
                    "browser": last_browser,
                    "version": last_version,
                    "last_heartbeat_iso": datetime.fromtimestamp(last_ts).isoformat() if last_ts else "",
                    "time_since_heartbeat_seconds": int(time_since_hb) if last_mono > 0 else None,
                    "running_browsers": running_browsers,
                }

    def set_confirmed_extension_state(self, state: str, browser_name: str = "") -> None:
        """Sets confirmed state from management API or observation."""
        with self._state_lock:
            self._last_confirmed_state = state
            if browser_name:
                self._last_monitored_browser = browser_name
