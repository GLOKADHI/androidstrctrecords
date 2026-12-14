"""
StrictRecords — Hourly Water Intake Engine
==========================================
Manages hourly water intake checks, two-photo proof tracking,
Gemma vision validation, schedule exemption handling, and authoritative
+1 point ledger rewards.
"""

from __future__ import annotations

import hashlib
import json
import logging
import os
import sqlite3
from datetime import datetime, timezone, timedelta
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from core.database import StrictRecordsDB
from core.models import ScoreEventType

logger = logging.getLogger("StrictRecords.HydrationEngine")

IST = timezone(timedelta(hours=5, minutes=30))


def get_now_ist() -> datetime:
    """Returns current datetime in Asia/Kolkata timezone."""
    return datetime.now(timezone.utc).astimezone(IST)


def format_hour_label(hour: int) -> str:
    """Formats 24-hour integer to 12-hour AM/PM label (e.g. 8 -> '8:00 AM', 13 -> '1:00 PM')."""
    period = "AM" if hour < 12 else "PM"
    display_hour = hour % 12
    if display_hour == 0:
        display_hour = 12
    return f"{display_hour}:00 {period}"


class HydrationEngine:
    """
    Authoritative backend engine for Hourly Water Intake tracking.
    Enforces:
      - 1 check per configured active hour (default 8:00 AM - 10:00 PM IST).
      - Zero penalty/heart deduction for missed checks (wellness tracking).
      - Exemption for Exam Protection, Family Mode, and Bath intervals (no penalty, no points).
      - Two distinct photos: Photo 1 (water-filled), Photo 2 (empty glass).
      - Valid before-and-after sequence (Photo 2 timestamp >= Photo 1).
      - Checksum difference verification (cannot submit identical photo twice).
      - Gemma vision multimodal validation.
      - Exactly +1 point awarded only upon confirmed APPROVED verdict.
      - Idempotent points ledger transactions with submission-based transaction ID.
    """

    def __init__(self, db: Optional[StrictRecordsDB] = None, storage_root: Optional[str] = None):
        self.db = db or StrictRecordsDB()
        self.storage_root = storage_root or os.path.join(os.getcwd(), "data", "hydration_photos")
        os.makedirs(self.storage_root, exist_ok=True)
        self._ensure_tables()

    def _ensure_tables(self) -> None:
        """Ensures the hydration tables exist in the database."""
        with self.db._connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS hydration_hourly_slots (
                    slot_id TEXT PRIMARY KEY,
                    account_id TEXT NOT NULL,
                    date TEXT NOT NULL,
                    hour INTEGER NOT NULL,
                    time_label TEXT NOT NULL,
                    window_start TEXT NOT NULL,
                    window_end TEXT NOT NULL,
                    status TEXT NOT NULL,
                    submission_id TEXT,
                    points_awarded INTEGER DEFAULT 0,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL,
                    UNIQUE(account_id, date, hour)
                );

                CREATE TABLE IF NOT EXISTS hydration_submissions (
                    submission_id TEXT PRIMARY KEY,
                    account_id TEXT NOT NULL,
                    slot_id TEXT NOT NULL,
                    date TEXT NOT NULL,
                    hour INTEGER NOT NULL,
                    before_photo_path TEXT,
                    before_photo_sha256 TEXT,
                    before_captured_at TEXT,
                    after_photo_path TEXT,
                    after_photo_sha256 TEXT,
                    after_captured_at TEXT,
                    status TEXT NOT NULL,
                    gemma_response_json TEXT,
                    points_awarded INTEGER DEFAULT 0,
                    points_transaction_id TEXT,
                    upload_status TEXT DEFAULT 'COMPLETED',
                    source TEXT DEFAULT 'PHOTO_PROOF',
                    location_status TEXT DEFAULT 'NOT_REQUIRED',
                    location_confirmed INTEGER DEFAULT 0,
                    detected_location_label TEXT DEFAULT '',
                    latitude REAL,
                    longitude REAL,
                    accuracy_meters REAL,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_hydration_slots_date ON hydration_hourly_slots(account_id, date);
                CREATE INDEX IF NOT EXISTS idx_hydration_sub_slot ON hydration_submissions(slot_id);
                """
            )
            cols = {r["name"] for r in conn.execute("PRAGMA table_info(hydration_submissions)").fetchall()}
            migrations = {
                "source": "TEXT DEFAULT 'PHOTO_PROOF'",
                "location_status": "TEXT DEFAULT 'NOT_REQUIRED'",
                "location_confirmed": "INTEGER DEFAULT 0",
                "detected_location_label": "TEXT DEFAULT ''",
                "latitude": "REAL",
                "longitude": "REAL",
                "accuracy_meters": "REAL",
                "container_type": "TEXT DEFAULT 'GLASS'",
                "clip_frames_json": "TEXT DEFAULT '[]'",
                "verified_place_id": "TEXT DEFAULT ''",
                "verified_place_name": "TEXT DEFAULT ''",
                "verified_place_category": "TEXT DEFAULT ''",
            }
            for col_name, col_def in migrations.items():
                if col_name not in cols:
                    conn.execute(f"ALTER TABLE hydration_submissions ADD COLUMN {col_name} {col_def}")
            conn.commit()

    def is_hour_exempt(self, date_str: str, hour: int, account_id: str = "user_lok") -> Tuple[bool, str]:
        """
        Determines whether a given hour is exempt under Exam Protection, Family Mode, or Bath intervals.
        Returns (is_exempt, exemption_reason).
        """
        try:
            hour_start = f"{hour:02d}:00"
            hour_end = f"{hour:02d}:59"
            with self.db._connect() as conn:
                # 1. Check Family Mode (real table: family_mode_sessions + legacy family_mode_records)
                try:
                    family_row = conn.execute(
                        """
                        SELECT description, start_time, end_time FROM family_mode_sessions
                        WHERE account_id = ? AND date = ?
                          AND status IN ('ACTIVE', 'COMPLETED')
                          AND start_time <= ? AND end_time >= ?
                        LIMIT 1
                        """,
                        (account_id, date_str, hour_end, hour_start),
                    ).fetchone()
                    if family_row:
                        return True, f"Family Mode: {family_row['description'] or 'Protected Family Time'}"
                except Exception:
                    pass
                try:
                    family_legacy = conn.execute(
                        """
                        SELECT description FROM family_mode_records
                        WHERE date = ? AND is_active = 1
                          AND (? BETWEEN start_hour AND end_hour OR ? BETWEEN start_time AND end_time)
                        LIMIT 1
                        """,
                        (date_str, hour, hour_start),
                    ).fetchone()
                    if family_legacy:
                        return True, f"Family Mode: {family_legacy['description'] or 'Protected Family Time'}"
                except Exception:
                    pass

                # 2. Check Exam Protection / Prebooking (real table: exam_prebookings)
                try:
                    exam_row = conn.execute(
                        """
                        SELECT exam_name, official_start_time, official_end_time FROM exam_prebookings
                        WHERE (account_id = ? OR account_id = 'user_default')
                          AND exam_date = ?
                          AND status IN ('EXAM_APPROVED', 'CONFIRMED', 'APPROVED', 'ACTIVE')
                          AND official_start_time <= ? AND official_end_time >= ?
                        LIMIT 1
                        """,
                        (account_id, date_str, hour_end, hour_start),
                    ).fetchone()
                    if exam_row:
                        return True, f"Exam Protection: {exam_row['exam_name']}"
                except Exception:
                    pass

                # 3. Check Bath Intervals (real tables: scheduled_activities type='BATH' or bath_records)
                try:
                    bath_act = conn.execute(
                        """
                        SELECT title FROM scheduled_activities
                        WHERE date = ? AND type = 'BATH'
                          AND status IN ('ACTIVE', 'VERIFIED', 'EXEMPT', 'EXCUSED', 'IN_PROGRESS', 'PENDING')
                          AND time(window_start) <= time(?) AND time(window_end) >= time(?)
                        LIMIT 1
                        """,
                        (date_str, f"{hour:02d}:59:59", f"{hour:02d}:00:00"),
                    ).fetchone()
                    if bath_act:
                        return True, "Authorized Bath Interval"
                except Exception:
                    pass

                try:
                    bath_rec = conn.execute(
                        """
                        SELECT status FROM bath_records
                        WHERE date = ? AND status IN ('ACTIVE', 'AUTHORIZED', 'COMPLETED')
                          AND CAST(substr(COALESCE(window_start, started_at, '00:00'), 1, 2) AS INTEGER) <= ?
                          AND CAST(substr(COALESCE(window_end, completed_at, window_start, '00:00'), 1, 2) AS INTEGER) >= ?
                        LIMIT 1
                        """,
                        (date_str, hour, hour),
                    ).fetchone()
                    if bath_rec:
                        return True, "Authorized Bath Interval"
                except Exception:
                    pass
        except Exception as exc:
            logger.debug("Schedule exemption check error (defaulting non-exempt): %s", exc)

        return False, ""

    def generate_daily_slots(
        self,
        date_str: str,
        start_hour: int = 8,
        end_hour: int = 22,
        account_id: str = "user_lok",
    ) -> List[Dict[str, Any]]:
        """
        Generates and persists the authoritative hourly water-intake slots for the given date.
        Respects existing submission records, exemptions, and current IST time.
        """
        now_dt = get_now_ist()
        today_str = now_dt.strftime("%Y-%m-%d")
        current_hour = now_dt.hour
        now_ts = now_dt.strftime("%Y-%m-%d %H:%M:%S")

        slots: List[Dict[str, Any]] = []

        with self.db._connect() as conn:
            for hour in range(start_hour, end_hour + 1):
                slot_id = f"hydration_{account_id}_{date_str}_{hour:02d}"
                time_label = format_hour_label(hour)
                window_start = f"{date_str} {hour:02d}:00:00"
                window_end = f"{date_str} {hour:02d}:59:59"

                existing = conn.execute(
                    "SELECT * FROM hydration_hourly_slots WHERE slot_id = ?",
                    (slot_id,),
                ).fetchone()

                if existing:
                    # Slot already exists; check if status needs updating from UPCOMING to OPEN or MISSED
                    cur_status = existing["status"]
                    updated_status = cur_status

                    if cur_status not in ("ACCEPTED", "PENDING_VALIDATION", "REJECTED", "EXEMPT"):
                        is_exempt, _ = self.is_hour_exempt(date_str, hour, account_id)
                        if is_exempt:
                            updated_status = "EXEMPT"
                        elif date_str == today_str:
                            if hour == current_hour:
                                updated_status = "OPEN"
                            elif hour < current_hour and cur_status == "UPCOMING":
                                updated_status = "MISSED"
                            elif hour > current_hour:
                                updated_status = "UPCOMING"
                        elif date_str < today_str:
                            if cur_status == "UPCOMING":
                                updated_status = "MISSED"

                    if updated_status != cur_status:
                        conn.execute(
                            "UPDATE hydration_hourly_slots SET status = ?, updated_at = ? WHERE slot_id = ?",
                            (updated_status, now_ts, slot_id),
                        )
                        conn.commit()

                    slot_data = dict(existing)
                    slot_data["status"] = updated_status
                    slots.append(slot_data)
                else:
                    # New slot to create
                    is_exempt, _ = self.is_hour_exempt(date_str, hour, account_id)
                    if is_exempt:
                        status = "EXEMPT"
                    elif date_str == today_str:
                        if hour == current_hour:
                            status = "OPEN"
                        elif hour < current_hour:
                            status = "MISSED"
                        else:
                            status = "UPCOMING"
                    elif date_str < today_str:
                        status = "MISSED"
                    else:
                        status = "UPCOMING"

                    conn.execute(
                        """
                        INSERT INTO hydration_hourly_slots
                        (slot_id, account_id, date, hour, time_label, window_start, window_end,
                         status, submission_id, points_awarded, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, 0, ?, ?)
                        """,
                        (slot_id, account_id, date_str, hour, time_label, window_start, window_end,
                         status, now_ts, now_ts),
                    )
                    conn.commit()

                    slots.append({
                        "slot_id": slot_id,
                        "account_id": account_id,
                        "date": date_str,
                        "hour": hour,
                        "time_label": time_label,
                        "window_start": window_start,
                        "window_end": window_end,
                        "status": status,
                        "submission_id": None,
                        "points_awarded": 0,
                        "created_at": now_ts,
                        "updated_at": now_ts,
                    })

        return slots

    def get_daily_slots(self, date_str: str, account_id: str = "user_lok") -> List[Dict[str, Any]]:
        """Returns the full list of hourly slots for the given date, creating them if not present."""
        return self.generate_daily_slots(date_str, account_id=account_id)

    def evaluate_location_policy(
        self,
        date_str: Optional[str] = None,
        hour: Optional[int] = None,
        account_id: str = "user_lok",
        location_context: Optional[Dict[str, Any]] = None,
        now_dt: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """Evaluates My Verified Places and 9AM-3PM / after-3PM / after-4PM IST location rules without background GPS."""
        ist_now = now_dt.astimezone(IST) if now_dt is not None else get_now_ist()
        target_date = date_str or ist_now.strftime("%Y-%m-%d")
        eff_hour = int(hour) if hour is not None else int(ist_now.hour)
        in_9am_to_3pm = 9 <= eff_hour < 15
        after_3pm = eff_hour >= 15
        after_4pm = eff_hour >= 16

        # Daily college schedule indicator (informational only; never replaces verified coordinates)
        is_college_day = False
        try:
            with self.db._connect() as conn:
                dr = conn.execute(
                    "SELECT attends_college FROM daily_records WHERE date = ? LIMIT 1",
                    (target_date,),
                ).fetchone()
                if dr and int(dr["attends_college"] or 0) == 1:
                    is_college_day = True
                dec_row = conn.execute(
                    "SELECT attends_college, status FROM daily_college_decisions WHERE date = ? AND account_id = ? LIMIT 1",
                    (target_date, account_id),
                ).fetchone()
                if dec_row and (int(dec_row["attends_college"] or 0) == 1 or str(dec_row["status"] or "").upper() == "COLLEGE"):
                    is_college_day = True
        except Exception:
            pass

        saved_places_res = self.db.list_verified_places(account_id=account_id, active_only=True) if hasattr(self.db, "list_verified_places") else {"places": [], "suggested_places": []}
        saved_places = list(saved_places_res.get("places") or [])

        ctx = dict(location_context or {})
        permission_denied = bool(ctx.get("permission_denied"))
        lat = ctx.get("latitude")
        lon = ctx.get("longitude")
        acc = ctx.get("accuracy_meters")
        user_confirmed = bool(ctx.get("location_confirmed"))
        confirmed_place = str(ctx.get("confirmed_location") or "").strip().upper()
        detected_label = str(ctx.get("detected_location_label") or "").strip()

        within_campus = False
        distance_m = None
        matched_place: Optional[Dict[str, Any]] = None

        if lat is not None and lon is not None and not permission_denied:
            try:
                from core.college_attendance_engine import SATHYABAMA_LAT, SATHYABAMA_LNG, SATHYABAMA_RADIUS_METERS, haversine_distance_meters
                f_lat, f_lon = float(lat), float(lon)
                best_dist = None
                for pl in saved_places:
                    d = haversine_distance_meters(f_lat, f_lon, float(pl["latitude"]), float(pl["longitude"]))
                    rad = float(pl.get("geofence_radius_meters") or 350.0)
                    if d <= rad and (best_dist is None or d < best_dist):
                        best_dist = d
                        matched_place = pl
                if matched_place is not None and best_dist is not None:
                    distance_m = round(best_dist, 1)
                    within_campus = matched_place.get("category") == "COLLEGE"
                    if not detected_label:
                        acc_note = f"±{float(acc):.0f}m" if acc is not None else "accuracy n/a"
                        detected_label = f"{matched_place['place_name']} ({matched_place['category']}, ~{distance_m:.0f}m, {acc_note})"
                elif not saved_places:
                    # Legacy campus check only when user explicitly submitted campus GPS & no saved places exist yet
                    d_legacy = round(haversine_distance_meters(f_lat, f_lon, SATHYABAMA_LAT, SATHYABAMA_LNG), 1)
                    if d_legacy <= SATHYABAMA_RADIUS_METERS and confirmed_place in ("COLLEGE", "AT_COLLEGE"):
                        distance_m = d_legacy
                        within_campus = True
                        matched_place = {
                            "place_id": "legacy_campus",
                            "place_name": "Sathyabama Institute of Science and Technology",
                            "category": "COLLEGE",
                            "geofence_radius_meters": SATHYABAMA_RADIUS_METERS,
                        }
                        if not detected_label:
                            detected_label = f"College Campus (~{distance_m:.0f}m, acc ±{acc or '?'}m)"
                else:
                    # Compute nearest saved place distance for clear feedback
                    nearest_d = min(haversine_distance_meters(f_lat, f_lon, float(pl["latitude"]), float(pl["longitude"])) for pl in saved_places)
                    distance_m = round(nearest_d, 1)
                    if not detected_label:
                        acc_note = f"±{float(acc):.0f}m" if acc is not None else "accuracy n/a"
                        detected_label = f"Outside confirmed places (~{distance_m:.0f}m away, {acc_note})"
            except Exception:
                pass

        location_state = "LOCATION_UNAVAILABLE"
        if permission_denied:
            location_status = "PERMISSION_DENIED"
            location_state = "PERMISSION_DENIED"
            detected_label = detected_label or "Location permission denied"
            message = "Location could not be verified because location permission was denied."
        elif lat is not None and lon is not None:
            if acc is not None and float(acc) > 500.0:
                location_status = "GPS_INACCURATE"
                location_state = "GPS_INACCURATE"
                message = f"Location could not be verified reliably (GPS accuracy ±{float(acc):.0f}m exceeds 500m threshold)."
            elif matched_place is not None:
                cat = str(matched_place.get("category") or "OTHER").upper()
                location_state = "LOCATION_VERIFIED"
                if hasattr(self.db, "touch_verified_place") and matched_place.get("place_id") not in (None, "", "legacy_campus"):
                    try:
                        self.db.touch_verified_place(matched_place["place_id"], ist_now.strftime("%Y-%m-%d %H:%M:%S"), acc)
                    except Exception:
                        pass
                location_status = (
                    "AT_COLLEGE" if cat == "COLLEGE"
                    else ("AT_HOME" if cat == "HOME" else f"AT_{cat}")
                )
                message = f"Location verified: {matched_place.get('place_name')} ({cat})."
            else:
                location_status = "OUTSIDE_CONFIRMED_PLACE"
                location_state = "LOCATION_UNAVAILABLE" if not saved_places else "OUTSIDE_CONFIRMED_PLACE"
                message = detected_label or "Outside confirmed College/Office/Travel places — standard hydration proof applies."
        else:
            location_status = "LOCATION_UNAVAILABLE"
            location_state = "LOCATION_UNAVAILABLE"
            if not saved_places:
                detected_label = detected_label or "No confirmed places or GPS coordinates"
                message = "Add and confirm your College/Office/Travel location in My Verified Places."
            else:
                detected_label = detected_label or "GPS coordinates unavailable"
                message = "Location unavailable — could not verify without foreground GPS fix."

        matched_category = str(matched_place.get("category") or "").upper() if (matched_place and location_state == "LOCATION_VERIFIED") else ""
        at_college_verified = location_status == "AT_COLLEGE"
        at_verified_mobile_site = matched_category in ("COLLEGE", "OFFICE", "TRAVEL")
        # 9 AM-3 PM at confirmed College/Office/Travel allows Live Drinking Capture without forcing transparent bottle
        allow_live_drinking_at_verified_place = bool(in_9am_to_3pm and at_verified_mobile_site)
        requires_location_confirmation = after_4pm and not (
            user_confirmed and (location_state == "LOCATION_VERIFIED" or confirmed_place in ("COLLEGE", "OFFICE", "TRAVEL", "HOME", "OTHER"))
        )
        allow_photo_free_college_registration = bool(at_college_verified and (not after_4pm or user_confirmed or within_campus))

        return {
            "date": target_date,
            "hour": eff_hour,
            "in_9am_to_3pm_window": in_9am_to_3pm,
            "after_3pm_ist": after_3pm,
            "after_4pm_ist": after_4pm,
            "is_college_day": is_college_day,
            "at_college": at_college_verified,
            "at_verified_work_or_college": at_verified_mobile_site,
            "allow_live_drinking_at_verified_place": allow_live_drinking_at_verified_place,
            "within_campus_geofence": within_campus,
            "matched_place_id": matched_place.get("place_id", "") if (matched_place and location_state == "LOCATION_VERIFIED") else "",
            "matched_place_name": matched_place.get("place_name", "") if (matched_place and location_state == "LOCATION_VERIFIED") else "",
            "matched_place_category": matched_category,
            "validation_state": (
                "GPS_ACCURACY_INSUFFICIENT" if location_state == "GPS_INACCURATE"
                else ("LOCATION_MATCHED" if location_state == "LOCATION_VERIFIED"
                      else ("LOCATION_OUTSIDE_GEOFENCE" if location_state == "OUTSIDE_CONFIRMED_PLACE" else "GPS_UNAVAILABLE"))
            ),
            "distance_meters": distance_m,
            "accuracy_meters": float(acc) if acc is not None else None,
            "latitude": float(lat) if lat is not None else None,
            "longitude": float(lon) if lon is not None else None,
            "location_state": location_state,
            "location_status": location_status,
            "location_confirmed": user_confirmed,
            "detected_location_label": detected_label,
            "requires_location_confirmation": requires_location_confirmation,
            "allow_photo_free_college_registration": allow_photo_free_college_registration,
            "has_confirmed_places": len(saved_places) > 0,
            "saved_places_count": len(saved_places),
            "suggested_places": saved_places_res.get("suggested_places") or [],
            "message": message,
        }

    def register_college_hydration(
        self,
        slot_id: str,
        date_str: Optional[str] = None,
        hour: Optional[int] = None,
        account_id: str = "user_lok",
        source: str = "COLLEGE_PRESENCE",
        location_context: Optional[Dict[str, Any]] = None,
        now_dt: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """Registers college hydration cleanly without forcing photo uploads, respecting post-4PM location checks."""
        from core.scoring_engine import ScoringEngine
        ist_now = now_dt.astimezone(IST) if now_dt is not None else get_now_ist()
        target_date = date_str or ist_now.strftime("%Y-%m-%d")
        eff_hour = int(hour) if hour is not None else int(ist_now.hour)
        now_ts = ist_now.strftime("%Y-%m-%d %H:%M:%S")
        policy = self.evaluate_location_policy(
            date_str=target_date,
            hour=eff_hour,
            account_id=account_id,
            location_context=location_context,
            now_dt=ist_now,
        )
        if policy["after_4pm_ist"] and not policy["location_confirmed"] and not policy["within_campus_geofence"]:
            return {
                "success": False,
                "status": "LOCATION_CONFIRMATION_REQUIRED",
                "requires_location_confirmation": True,
                "location_policy": policy,
                "error": "After 4:00 PM IST, confirm your location before registering hydration.",
            }
        if not policy["at_college"]:
            return {
                "success": False,
                "status": "LOCATION_NOT_VERIFIED",
                "requires_location_confirmation": policy["after_4pm_ist"],
                "location_policy": policy,
                "error": policy["message"] or "Location could not be verified as at college; photo proof is required.",
            }

        sub_id = f"hy_college_{account_id}_{target_date}_{eff_hour:02d}"
        tx_id = f"tx_hydration_{slot_id}"
        with self.db._connect() as conn:
            slot_row = conn.execute("SELECT * FROM hydration_hourly_slots WHERE slot_id = ?", (slot_id,)).fetchone()
            if not slot_row:
                win_start = f"{target_date} {eff_hour:02d}:00:00"
                win_end = f"{target_date} {eff_hour:02d}:59:59"
                conn.execute(
                    """
                    INSERT OR IGNORE INTO hydration_hourly_slots
                    (slot_id, account_id, date, hour, time_label, window_start, window_end,
                     status, submission_id, points_awarded, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', NULL, 0, ?, ?)
                    """,
                    (slot_id, account_id, target_date, eff_hour, format_hour_label(eff_hour), win_start, win_end, now_ts, now_ts),
                )
                conn.commit()
                slot_row = conn.execute("SELECT * FROM hydration_hourly_slots WHERE slot_id = ?", (slot_id,)).fetchone()

            if slot_row and int(slot_row["points_awarded"] or 0) > 0:
                return {
                    "success": True,
                    "status": "ALREADY_ACCEPTED",
                    "slot_id": slot_id,
                    "submission_id": slot_row["submission_id"],
                    "points_awarded": 1,
                    "new_points_credited": 0,
                    "source": source,
                    "location_policy": policy,
                    "message": "Hydration for this hourly slot was already registered and credited.",
                }

            try:
                ScoringEngine(self.db, storage_root=self.storage_root).record_score_event(
                    date=target_date,
                    event_type=ScoreEventType.HOURLY_WATER_INTAKE.value,
                    points=1,
                    device_id="android_client",
                    description=f"College Hydration Registered ({source}, {slot_id})",
                    evidence_id=sub_id,
                    event_id=tx_id,
                    audit_details={
                        "source": source,
                        "location_status": policy["location_status"],
                        "detected_location_label": policy["detected_location_label"],
                        "location_confirmed": policy["location_confirmed"],
                        "accuracy_meters": policy["accuracy_meters"],
                    },
                    timestamp=now_ts,
                )
            except Exception as score_exc:
                logger.warning("College hydration scoring event notice: %s", score_exc)

            conn.execute(
                """
                INSERT OR REPLACE INTO hydration_submissions
                (submission_id, account_id, slot_id, date, hour,
                 before_photo_path, before_photo_sha256, before_captured_at,
                 after_photo_path, after_photo_sha256, after_captured_at,
                 status, gemma_response_json, points_awarded, points_transaction_id,
                 upload_status, source, location_status, location_confirmed, detected_location_label,
                 latitude, longitude, accuracy_meters, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, NULL, '', ?, NULL, '', ?, 'APPROVED', ?, 1, ?, 'COLLEGE_REGISTERED',
                        ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    sub_id, account_id, slot_id, target_date, eff_hour,
                    now_ts, now_ts, json.dumps({"validation_status": "APPROVED", "source": source, "location_policy": policy}),
                    tx_id, source, policy["location_status"], 1 if policy["location_confirmed"] else 0,
                    policy["detected_location_label"], policy["latitude"], policy["longitude"], policy["accuracy_meters"],
                    now_ts, now_ts,
                ),
            )
            conn.execute(
                """
                UPDATE hydration_hourly_slots
                SET status = 'ACCEPTED', points_awarded = 1, submission_id = ?, updated_at = ?
                WHERE slot_id = ?
                """,
                (sub_id, now_ts, slot_id),
            )
            conn.commit()

        return {
            "success": True,
            "status": "ACCEPTED",
            "validation_status": "APPROVED",
            "slot_id": slot_id,
            "submission_id": sub_id,
            "points_awarded": 1,
            "new_points_credited": 1,
            "points_transaction_id": tx_id,
            "source": source,
            "timestamp": now_ts,
            "location_status": policy["location_status"],
            "location_confirmed": policy["location_confirmed"],
            "location_policy": policy,
            "message": "College hydration registered (+1 point).",
        }

    def get_hydration_status(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        """
        Returns full summary metrics for the Home Dashboard and Hydration Tracker:
          - Total accepted checks
          - Total points earned today from hydration
          - Pending validations
          - Current hourly slot
          - Next reminder
          - Slot timeline list
        """
        now_dt = get_now_ist()
        if not date_str:
            date_str = now_dt.strftime("%Y-%m-%d")

        slots = self.get_daily_slots(date_str, account_id=account_id)

        accepted_count = sum(1 for s in slots if s.get("status") == "ACCEPTED" or s.get("points_awarded", 0) > 0)
        pending_count = sum(1 for s in slots if s.get("status") == "PENDING_VALIDATION")
        rejected_count = sum(1 for s in slots if s.get("status") == "REJECTED")
        exempt_count = sum(1 for s in slots if s.get("status") == "EXEMPT")
        points_today = sum(s.get("points_awarded", 0) for s in slots)

        current_hour = now_dt.hour
        current_slot = next((s for s in slots if s["hour"] == current_hour), None)

        # Find next reminder: first UPCOMING or OPEN slot from current hour onward
        next_slot = next((s for s in slots if s["hour"] >= current_hour and s["status"] in ("OPEN", "UPCOMING")), None)
        next_reminder_label = next_slot["time_label"] if next_slot else "Tomorrow 8:00 AM"

        # Get last successful submission
        last_submission = None
        with self.db._connect() as conn:
            last_sub_row = conn.execute(
                """
                SELECT * FROM hydration_submissions
                WHERE account_id = ? AND status = 'APPROVED'
                ORDER BY created_at DESC LIMIT 1
                """,
                (account_id,),
            ).fetchone()
            if last_sub_row:
                last_submission = dict(last_sub_row)

        return {
            "date": date_str,
            "account_id": account_id,
            "accepted_checks": accepted_count,
            "pending_checks": pending_count,
            "rejected_checks": rejected_count,
            "exempt_checks": exempt_count,
            "points_earned_today": points_today,
            "next_reminder": next_reminder_label,
            "current_slot": current_slot,
            "last_successful_submission": last_submission,
            "location_policy": self.evaluate_location_policy(date_str=date_str, hour=current_hour, account_id=account_id, now_dt=now_dt),
            "slots": slots,
        }

    def submit_photos(
        self,
        submission_id: str,
        slot_id: str,
        before_bytes: bytes,
        after_bytes: bytes,
        before_captured_at: str,
        after_captured_at: str,
        date_str: Optional[str] = None,
        hour: Optional[int] = None,
        account_id: str = "user_lok",
        before_sha256: Optional[str] = None,
        after_sha256: Optional[str] = None,
        location_context: Optional[Dict[str, Any]] = None,
        require_location_confirmation_after_4pm: bool = False,
        now_dt_override: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        Receives two photos for an hourly slot, performs cryptographic and sequence preflight checks,
        evaluates after-4:00 PM IST location confirmation policy when enabled/provided,
        saves the files to disk, and enqueues the submission for Gemma validation.
        """
        now_dt = now_dt_override.astimezone(IST) if now_dt_override is not None else get_now_ist()
        now_ts = now_dt.strftime("%Y-%m-%d %H:%M:%S")
        loc_policy = self.evaluate_location_policy(
            date_str=date_str or now_dt.strftime("%Y-%m-%d"),
            hour=hour if hour is not None else now_dt.hour,
            account_id=account_id,
            location_context=location_context,
            now_dt=now_dt,
        )
        if (require_location_confirmation_after_4pm or location_context is not None) and loc_policy["requires_location_confirmation"]:
            return {
                "success": False,
                "status": "LOCATION_CONFIRMATION_REQUIRED",
                "requires_location_confirmation": True,
                "location_policy": loc_policy,
                "error": "After 4:00 PM IST, confirm your location before submitting hydration proof.",
            }

        # 1. Preflight check: Images must be present
        if not before_bytes or len(before_bytes) == 0:
            return {"success": False, "status": "INVALID_EVIDENCE", "error": "Water-filled glass photograph is missing."}
        if not after_bytes or len(after_bytes) == 0:
            return {"success": False, "status": "INVALID_EVIDENCE", "error": "Empty glass photograph is missing."}

        # 2. Preflight check: Cryptographic checksum difference
        b_hash = before_sha256 or hashlib.sha256(before_bytes).hexdigest()
        a_hash = after_sha256 or hashlib.sha256(after_bytes).hexdigest()
        if b_hash == a_hash:
            return {
                "success": False,
                "status": "DUPLICATE_IMAGE",
                "error": "Same image used twice. Two distinct photographs required (water-filled then empty).",
            }

        # 3. Preflight check: Sequence validation (Photo 2 timestamp >= Photo 1 timestamp)
        try:
            # Parse ISO or standard timestamps
            dt_before = datetime.fromisoformat(before_captured_at.replace("Z", "+00:00"))
            dt_after = datetime.fromisoformat(after_captured_at.replace("Z", "+00:00"))
            if dt_after < dt_before:
                return {
                    "success": False,
                    "status": "INVALID_SEQUENCE",
                    "error": "Sequence consistency invalid: empty glass photograph was captured before the water-filled glass photograph.",
                }
        except Exception:
            # Fallback string comparison if ISO parsing fails
            if str(after_captured_at) < str(before_captured_at):
                return {
                    "success": False,
                    "status": "INVALID_SEQUENCE",
                    "error": "Sequence consistency invalid: empty glass photograph was captured before the water-filled glass photograph.",
                }

        # 4. Resolve slot and date/hour metadata if not explicitly provided
        with self.db._connect() as conn:
            date_val = date_str or now_dt.strftime("%Y-%m-%d")
            hour_val = hour if hour is not None else now_dt.hour

            slot_row = conn.execute("SELECT * FROM hydration_hourly_slots WHERE slot_id = ?", (slot_id,)).fetchone()
            if not slot_row:
                time_lbl = format_hour_label(hour_val)
                win_start = f"{date_val} {hour_val:02d}:00:00"
                win_end = f"{date_val} {hour_val:02d}:59:59"
                conn.execute(
                    """
                    INSERT OR IGNORE INTO hydration_hourly_slots
                    (slot_id, account_id, date, hour, time_label, window_start, window_end,
                     status, submission_id, points_awarded, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', NULL, 0, ?, ?)
                    """,
                    (slot_id, account_id, date_val, hour_val, time_lbl, win_start, win_end, now_ts, now_ts),
                )
                conn.commit()
                slot_row = conn.execute("SELECT * FROM hydration_hourly_slots WHERE slot_id = ?", (slot_id,)).fetchone()

            if slot_row:
                date_val = slot_row["date"]
                hour_val = slot_row["hour"]

            # Check if this slot already awarded a point
            if slot_row and slot_row["points_awarded"] > 0:
                return {
                    "success": False,
                    "status": "ALREADY_ACCEPTED",
                    "error": "This hourly slot has already been completed and awarded a point.",
                    "slot_id": slot_id,
                }

            # 5. Save image files
            before_filename = f"{submission_id}_before.jpg"
            after_filename = f"{submission_id}_after.jpg"
            before_path = os.path.join(self.storage_root, before_filename)
            after_path = os.path.join(self.storage_root, after_filename)

            with open(before_path, "wb") as f:
                f.write(before_bytes)
            with open(after_path, "wb") as f:
                f.write(after_bytes)

            # 6. Save or update submission in database with separate location & hydration fields
            conn.execute(
                """
                INSERT OR REPLACE INTO hydration_submissions
                (submission_id, account_id, slot_id, date, hour,
                 before_photo_path, before_photo_sha256, before_captured_at,
                 after_photo_path, after_photo_sha256, after_captured_at,
                 status, gemma_response_json, points_awarded, points_transaction_id,
                 upload_status, source, location_status, location_confirmed, detected_location_label,
                 latitude, longitude, accuracy_meters, container_type,
                 verified_place_id, verified_place_name, verified_place_category,
                 created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING_VALIDATION', NULL, 0, NULL, 'COMPLETED',
                        'PHOTO_PROOF', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    submission_id, account_id, slot_id, date_val, hour_val,
                    before_path, b_hash, before_captured_at,
                    after_path, a_hash, after_captured_at,
                    loc_policy["location_status"], 1 if loc_policy["location_confirmed"] else 0,
                    loc_policy["detected_location_label"], loc_policy["latitude"], loc_policy["longitude"],
                    loc_policy["accuracy_meters"],
                    str((location_context or {}).get("container_type") or "TRANSPARENT_OR_GLASS"),
                    loc_policy.get("matched_place_id", ""), loc_policy.get("matched_place_name", ""),
                    loc_policy.get("matched_place_category", ""),
                    now_ts, now_ts,
                ),
            )

            # 7. Update slot to PENDING_VALIDATION
            conn.execute(
                """
                UPDATE hydration_hourly_slots
                SET status = 'PENDING_VALIDATION', submission_id = ?, updated_at = ?
                WHERE slot_id = ?
                """,
                (submission_id, now_ts, slot_id),
            )
            conn.commit()

        return {
            "success": True,
            "status": "PENDING_VALIDATION",
            "submission_id": submission_id,
            "slot_id": slot_id,
            "location_policy": loc_policy,
            "message": "Photographs received and queued for Gemma AI vision validation.",
        }

    def validate_submission(
        self,
        submission_id: str,
        account_id: str = "user_lok",
        simulate_status: Optional[str] = None,
        explanation_hint: Optional[str] = None,
    ) -> Dict[str, Any]:
        """
        Executes Gemma AI validation for a hydration submission.
        If APPROVED:
          - Atomically commits +1 point transaction to the authoritative points ledger.
          - Updates submission and slot records to APPROVED / ACCEPTED.
        If REJECTED or NEEDS_REVIEW:
          - Updates records with 0 points awarded.
        Guarantees idempotency via submission ID.
        """
        from core.gemini_health_analyzer import GeminiHealthAnalyzer
        from core.scoring_engine import ScoringEngine

        now_dt = get_now_ist()
        now_ts = now_dt.strftime("%Y-%m-%d %H:%M:%S")

        with self.db._connect() as conn:
            sub = conn.execute(
                "SELECT * FROM hydration_submissions WHERE submission_id = ?",
                (submission_id,),
            ).fetchone()

        if not sub:
            return {"success": False, "status": "NOT_FOUND", "error": f"Submission {submission_id} not found."}

        slot_id = sub["slot_id"]
        date_str = sub["date"]

        # Read the stored images
        before_bytes = b""
        after_bytes = b""
        if sub["before_photo_path"] and os.path.exists(sub["before_photo_path"]):
            with open(sub["before_photo_path"], "rb") as f:
                before_bytes = f.read()
        if sub["after_photo_path"] and os.path.exists(sub["after_photo_path"]):
            with open(sub["after_photo_path"], "rb") as f:
                after_bytes = f.read()

        analyzer = GeminiHealthAnalyzer(db=self.db)
        decision = analyzer.analyze_hydration_photos(
            submission_id=submission_id,
            hourly_slot_id=slot_id,
            before_bytes=before_bytes,
            after_bytes=after_bytes,
            account_id=account_id,
            before_sha256=sub["before_photo_sha256"],
            after_sha256=sub["after_photo_sha256"],
            simulate_status=simulate_status,
            explanation_hint=explanation_hint,
        )

        validation_status = decision.get("validation_status", "NEEDS_REVIEW")
        tx_id = f"tx_hydration_{submission_id}"
        points_awarded = 0

        with self.db._connect() as conn:
            # Check if points were already awarded for this slot or submission (idempotency check)
            slot_row = conn.execute(
                "SELECT points_awarded FROM hydration_hourly_slots WHERE slot_id = ?",
                (slot_id,),
            ).fetchone()
            already_awarded = (slot_row and slot_row["points_awarded"] > 0) or (sub["points_awarded"] > 0)

            if validation_status == "APPROVED":
                if not already_awarded:
                    # Award exactly +1 point via ScoringEngine
                    try:
                        scoring_eng = ScoringEngine(self.db, storage_root=self.storage_root)
                        scoring_eng.record_score_event(
                            date=date_str,
                            event_type=ScoreEventType.HOURLY_WATER_INTAKE.value,
                            points=1,
                            device_id="android_client",
                            description=f"Hourly Water Intake validated by Gemma AI ({slot_id})",
                            evidence_id=submission_id,
                            event_id=tx_id,
                        )
                    except Exception as score_exc:
                        logger.warning("ScoringEngine event recording notice: %s", score_exc)

                    points_awarded = 1
                    decision["new_points_credited"] = 1
                else:
                    points_awarded = 1  # Preserve the existing 1 point for the slot/submission
                    decision["new_points_credited"] = 0

                # Update submission record
                conn.execute(
                    """
                    UPDATE hydration_submissions
                    SET status = 'APPROVED',
                        gemma_response_json = ?,
                        points_awarded = ?,
                        points_transaction_id = ?,
                        updated_at = ?
                    WHERE submission_id = ?
                    """,
                    (json.dumps(decision), points_awarded, tx_id, now_ts, submission_id),
                )

                # Update slot record
                conn.execute(
                    """
                    UPDATE hydration_hourly_slots
                    SET status = 'ACCEPTED',
                        points_awarded = ?,
                        submission_id = ?,
                        updated_at = ?
                    WHERE slot_id = ?
                    """,
                    (points_awarded, submission_id, now_ts, slot_id),
                )
            elif validation_status == "REJECTED":
                conn.execute(
                    """
                    UPDATE hydration_submissions
                    SET status = 'REJECTED',
                        gemma_response_json = ?,
                        points_awarded = 0,
                        updated_at = ?
                    WHERE submission_id = ?
                    """,
                    (json.dumps(decision), now_ts, submission_id),
                )
                conn.execute(
                    """
                    UPDATE hydration_hourly_slots
                    SET status = 'REJECTED',
                        submission_id = ?,
                        updated_at = ?
                    WHERE slot_id = ?
                    """,
                    (submission_id, now_ts, slot_id),
                )
            else:  # NEEDS_REVIEW
                conn.execute(
                    """
                    UPDATE hydration_submissions
                    SET status = 'NEEDS_REVIEW',
                        gemma_response_json = ?,
                        points_awarded = 0,
                        updated_at = ?
                    WHERE submission_id = ?
                    """,
                    (json.dumps(decision), now_ts, submission_id),
                )

            conn.commit()

        decision["points_awarded"] = points_awarded
        decision["points_transaction_id"] = tx_id if points_awarded > 0 else None
        return decision

    def submit_hourly_water(
        self,
        submission_id: str,
        slot_id: str,
        before_bytes: bytes,
        after_bytes: bytes,
        before_captured_at: Optional[str] = None,
        after_captured_at: Optional[str] = None,
        date_str: Optional[str] = None,
        hour: Optional[int] = None,
        account_id: str = "user_lok",
        simulate_status: Optional[str] = None,
    ) -> Dict[str, Any]:
        """
        Convenience end-to-end method combining 2-photo submission and AI validation.
        Enforces idempotency: re-submissions on already completed slots award 0 new points.
        """
        now_dt = get_now_ist()
        b_time = before_captured_at or now_dt.strftime("%Y-%m-%d %H:%M:%S")
        a_time = after_captured_at or (now_dt + timedelta(minutes=5)).strftime("%Y-%m-%d %H:%M:%S")

        sub_res = self.submit_photos(
            submission_id=submission_id,
            slot_id=slot_id,
            before_bytes=before_bytes,
            after_bytes=after_bytes,
            before_captured_at=b_time,
            after_captured_at=a_time,
            date_str=date_str,
            hour=hour,
            account_id=account_id,
        )

        if sub_res.get("status") == "ALREADY_ACCEPTED":
            return {
                "success": True,
                "status": "ALREADY_ACCEPTED",
                "points_awarded": 1,
                "new_points_credited": 0,
                "decision": {"new_points_credited": 0, "status": "ALREADY_ACCEPTED", "success": True},
            }

        if not sub_res.get("success"):
            return sub_res

        val = self.validate_submission(
            submission_id=submission_id,
            account_id=account_id,
            simulate_status=simulate_status,
        )
        val["submission_res"] = sub_res
        val["decision"] = dict(val)
        val.setdefault("success", val.get("validation_status") == "APPROVED")
        return val

    def submit_live_drinking(
        self,
        *,
        submission_id: str,
        slot_id: str,
        frame_bytes_list: List[bytes],
        container_type: str = "OPAQUE_BOTTLE",
        captured_at: Optional[str] = None,
        date_str: Optional[str] = None,
        hour: Optional[int] = None,
        account_id: str = "user_lok",
        frame_hashes: Optional[List[str]] = None,
        client_signals: Optional[Dict[str, Any]] = None,
        location_context: Optional[Dict[str, Any]] = None,
        require_location_confirmation_after_4pm: bool = True,
        simulate_status: Optional[str] = None,
        explanation_hint: Optional[str] = None,
        now_dt_override: Optional[datetime] = None,
    ) -> Dict[str, Any]:
        """
        Live Drinking Capture pipeline for opaque bottles, glasses, or 9 AM-3 PM verified places.
        - Never treats location alone as proof of drinking water.
        - Never fabricates millilitres or calories consumed.
        - Enforces post-4 PM location confirmation and single +1 ledger credit per slot.
        """
        from core.gemini_health_analyzer import GeminiHealthAnalyzer
        from core.scoring_engine import ScoringEngine

        now_dt = now_dt_override.astimezone(IST) if now_dt_override is not None else get_now_ist()
        now_ts = now_dt.strftime("%Y-%m-%d %H:%M:%S")
        cap_ts = captured_at or now_ts
        date_val = date_str or now_dt.strftime("%Y-%m-%d")
        hour_val = int(hour) if hour is not None else int(now_dt.hour)

        loc_policy = self.evaluate_location_policy(
            date_str=date_val,
            hour=hour_val,
            account_id=account_id,
            location_context=location_context,
            now_dt=now_dt,
        )
        if require_location_confirmation_after_4pm and loc_policy["requires_location_confirmation"]:
            return {
                "success": False,
                "status": "LOCATION_CONFIRMATION_REQUIRED",
                "requires_location_confirmation": True,
                "location_policy": loc_policy,
                "error": "After 4:00 PM IST, confirm your location before submitting live drinking capture.",
            }

        with self.db._connect() as conn:
            slot_row = conn.execute("SELECT * FROM hydration_hourly_slots WHERE slot_id = ?", (slot_id,)).fetchone()
            if not slot_row:
                win_start = f"{date_val} {hour_val:02d}:00:00"
                win_end = f"{date_val} {hour_val:02d}:59:59"
                conn.execute(
                    """
                    INSERT OR IGNORE INTO hydration_hourly_slots
                    (slot_id, account_id, date, hour, time_label, window_start, window_end,
                     status, submission_id, points_awarded, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', NULL, 0, ?, ?)
                    """,
                    (slot_id, account_id, date_val, hour_val, format_hour_label(hour_val), win_start, win_end, now_ts, now_ts),
                )
                conn.commit()
                slot_row = conn.execute("SELECT * FROM hydration_hourly_slots WHERE slot_id = ?", (slot_id,)).fetchone()

            if slot_row:
                date_val = slot_row["date"]
                hour_val = int(slot_row["hour"])

            if slot_row and int(slot_row["points_awarded"] or 0) > 0:
                return {
                    "success": False,
                    "status": "ALREADY_ACCEPTED",
                    "slot_id": slot_id,
                    "points_awarded": 1,
                    "new_points_credited": 0,
                    "location_policy": loc_policy,
                    "error": "This hourly slot has already been completed and awarded a point.",
                }

        # Persist distinct sampled clip frames to disk
        if not frame_bytes_list or len(frame_bytes_list) < 3:
            return {
                "success": False,
                "status": "INSUFFICIENT_FRAMES",
                "error": "Capture at least 3 live drinking sequence frames before submitting.",
                "location_policy": loc_policy,
            }

        saved_paths: List[str] = []
        computed_hashes: List[str] = []
        for idx, fb in enumerate(frame_bytes_list[:6]):
            h = (frame_hashes[idx] if frame_hashes and idx < len(frame_hashes) and frame_hashes[idx] else hashlib.sha256(fb).hexdigest())
            computed_hashes.append(h)
            fpath = os.path.join(self.storage_root, f"{submission_id}_clip_{idx}.jpg")
            with open(fpath, "wb") as f:
                f.write(fb)
            saved_paths.append(fpath)

        if len(set(computed_hashes)) < len(computed_hashes):
            return {
                "success": False,
                "status": "DUPLICATE_FRAMES",
                "validation_status": "REJECTED",
                "error": "Duplicate frames rejected — record a genuine drinking motion.",
                "location_policy": loc_policy,
            }

        analyzer = GeminiHealthAnalyzer(db=self.db)
        decision = analyzer.analyze_live_drinking_frames(
            submission_id=submission_id,
            hourly_slot_id=slot_id,
            frame_bytes_list=frame_bytes_list[:6],
            container_type=container_type,
            account_id=account_id,
            frame_hashes=computed_hashes,
            client_signals=client_signals,
            simulate_status=simulate_status,
            explanation_hint=explanation_hint,
        )

        validation_status = str(decision.get("validation_status") or "NEEDS_RETRY").upper()
        tx_id = f"tx_hydration_{submission_id}"
        points_awarded = 0
        new_points_credited = 0

        with self.db._connect() as conn:
            slot_check = conn.execute("SELECT points_awarded FROM hydration_hourly_slots WHERE slot_id = ?", (slot_id,)).fetchone()
            already_awarded = bool(slot_check and int(slot_check["points_awarded"] or 0) > 0)

            if validation_status == "APPROVED":
                if not already_awarded:
                    try:
                        ScoringEngine(self.db, storage_root=self.storage_root).record_score_event(
                            date=date_val,
                            event_type=ScoreEventType.HOURLY_WATER_INTAKE.value,
                            points=1,
                            device_id=str((location_context or {}).get("device_id") or "android_client"),
                            description=f"Live Drinking Capture verified ({container_type}, {slot_id})",
                            evidence_id=submission_id,
                            event_id=tx_id,
                            audit_details={
                                "source": "LIVE_DRINKING_CAPTURE",
                                "container_type": container_type,
                                "location_status": loc_policy["location_status"],
                                "location_confirmed": loc_policy["location_confirmed"],
                                "verified_place_id": loc_policy.get("matched_place_id", ""),
                                "accuracy_meters": loc_policy.get("accuracy_meters"),
                            },
                            timestamp=now_ts,
                        )
                    except Exception as score_exc:
                        logger.warning("Live drinking scoring event notice: %s", score_exc)
                    points_awarded = 1
                    new_points_credited = 1
                else:
                    points_awarded = 1
                    new_points_credited = 0

                db_slot_status = "ACCEPTED"
            elif validation_status == "REJECTED":
                db_slot_status = "REJECTED"
            else:
                db_slot_status = "PENDING_VALIDATION"

            conn.execute(
                """
                INSERT OR REPLACE INTO hydration_submissions
                (submission_id, account_id, slot_id, date, hour,
                 before_photo_path, before_photo_sha256, before_captured_at,
                 after_photo_path, after_photo_sha256, after_captured_at,
                 status, gemma_response_json, points_awarded, points_transaction_id,
                 upload_status, source, location_status, location_confirmed, detected_location_label,
                 latitude, longitude, accuracy_meters, container_type, clip_frames_json,
                 verified_place_id, verified_place_name, verified_place_category,
                 created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'COMPLETED',
                        'LIVE_DRINKING_CAPTURE', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    submission_id, account_id, slot_id, date_val, hour_val,
                    saved_paths[0], computed_hashes[0], cap_ts,
                    saved_paths[-1], computed_hashes[-1], cap_ts,
                    validation_status, json.dumps(decision), points_awarded,
                    tx_id if points_awarded > 0 else None,
                    loc_policy["location_status"], 1 if loc_policy["location_confirmed"] else 0,
                    loc_policy["detected_location_label"], loc_policy["latitude"], loc_policy["longitude"],
                    loc_policy["accuracy_meters"], container_type, json.dumps(saved_paths),
                    loc_policy.get("matched_place_id", ""), loc_policy.get("matched_place_name", ""),
                    loc_policy.get("matched_place_category", ""),
                    now_ts, now_ts,
                ),
            )
            conn.execute(
                """
                UPDATE hydration_hourly_slots
                SET status = ?, points_awarded = CASE WHEN points_awarded > 0 THEN points_awarded ELSE ? END,
                    submission_id = ?, updated_at = ?
                WHERE slot_id = ?
                """,
                (db_slot_status, points_awarded, submission_id, now_ts, slot_id),
            )
            conn.commit()

        decision["success"] = True
        decision["source"] = "LIVE_DRINKING_CAPTURE"
        decision["container_type"] = container_type
        decision["points_awarded"] = points_awarded
        decision["new_points_credited"] = new_points_credited
        decision["points_transaction_id"] = tx_id if points_awarded > 0 else None
        decision["location_policy"] = loc_policy
        return decision

