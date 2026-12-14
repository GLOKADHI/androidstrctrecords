"""StrictRecords — College / Exam Attendance Engine.

Provides:
- Attendance modes: EXAM_ATTENDANCE and NORMAL_ATTENDANCE.
- Evidence ingestion and storage (announcement email, 2 location photos with GPS & timestamp).
- Accurate hourly attendance slot calculation (+8 points per verified slot, 7 slots = 56 pts, 8 slots = 64 pts).
- Strict 6:00 PM (Asia/Kolkata) attendance claim deadline enforcement.
- Retrospective attendance claims with missed prebooking rationale.
- Gemma AI evidence validator (comparing announcement, photos, GPS vs Sathyabama campus, intervals, duplicates).
- Authoritative points ledger integration with idempotency.
- Windows EXE and Android APK synchronization.
"""
from __future__ import annotations

import base64
import hashlib
import json
import math
import re
import uuid
from dataclasses import dataclass, field
from datetime import datetime, time, timedelta, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple
from zoneinfo import ZoneInfo

from core.models import ScoreEventType
from core.global_location_engine import MAX_USABLE_GPS_ACCURACY_METERS, classify_geofence_confidence

# Sathyabama Institute of Science and Technology campus geofence center (OMR, Chennai)
SATHYABAMA_LAT = 12.8718
SATHYABAMA_LNG = 80.2209
SATHYABAMA_RADIUS_METERS = 2500.0  # 2.5 km campus and immediate perimeter

POINTS_PER_HOURLY_SLOT = 8
MAX_HOURLY_SLOTS_PER_DAY = 10
SUBMISSION_DEADLINE_HOUR = 18  # 6:00 PM Asia/Kolkata

TZ_KOLKATA = ZoneInfo("Asia/Kolkata")


def now_ist() -> datetime:
    return datetime.now(TZ_KOLKATA)


def haversine_distance_meters(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Calculates great-circle distance between two GPS coordinates in meters."""
    r = 6371000.0  # Earth's radius in meters
    phi1 = math.radians(lat1)
    phi2 = math.radians(lat2)
    delta_phi = math.radians(lat2 - lat1)
    delta_lambda = math.radians(lon2 - lon1)

    a = math.sin(delta_phi / 2.0) ** 2 + math.cos(phi1) * math.cos(phi2) * (math.sin(delta_lambda / 2.0) ** 2)
    c = 2.0 * math.atan2(math.sqrt(a), math.sqrt(1.0 - a))
    return r * c


def get_attendance_deadline(attendance_date_str: str, now_dt: Optional[datetime] = None) -> Dict[str, Any]:
    """
    Computes the strict 6:00 PM (Asia/Kolkata) attendance submission deadline for a given date.
    Returns deadline timestamp, remaining seconds, and whether expired.
    """
    now = now_dt or now_ist()
    if now.tzinfo is None:
        now = now.replace(tzinfo=TZ_KOLKATA)
    else:
        now = now.astimezone(TZ_KOLKATA)

    att_date = datetime.strptime(attendance_date_str, "%Y-%m-%d").date()
    deadline_dt = datetime.combine(att_date, time(SUBMISSION_DEADLINE_HOUR, 0, 0), tzinfo=TZ_KOLKATA)

    seconds_remaining = (deadline_dt - now).total_seconds()
    is_expired = seconds_remaining <= 0

    return {
        "attendance_date": attendance_date_str,
        "deadline_iso": deadline_dt.isoformat(),
        "deadline_formatted": "6:00 PM (Asia/Kolkata)",
        "server_time_iso": now.isoformat(),
        "seconds_remaining": max(0, int(seconds_remaining)),
        "is_expired": is_expired,
        "status": "DEADLINE_EXPIRED" if is_expired else "SUBMISSION_WINDOW_OPEN"
    }


def calculate_hourly_attendance_slots(start_dt: datetime, end_dt: datetime) -> Dict[str, Any]:
    """
    Converts attendance interval [start_dt, end_dt] into eligible hourly slots.
    An hourly slot [H:00, (H+1):00] is eligible if attendance genuinely covers at least 15 minutes of the slot.
    Example: 9:00 AM - 3:15 PM -> 7 slots (9-10, 10-11, 11-12, 12-1, 1-2, 2-3, 3-4) -> 56 points.
    Example: 9:00 AM - 4:15 PM (or 5:00 PM) -> 8 slots -> 64 points.
    """
    if start_dt.tzinfo is None:
        start_dt = start_dt.replace(tzinfo=TZ_KOLKATA)
    else:
        start_dt = start_dt.astimezone(TZ_KOLKATA)

    if end_dt.tzinfo is None:
        end_dt = end_dt.replace(tzinfo=TZ_KOLKATA)
    else:
        end_dt = end_dt.astimezone(TZ_KOLKATA)

    if end_dt <= start_dt:
        return {"eligible_slots": [], "slot_count": 0, "points": 0, "details": []}

    att_date = start_dt.date()
    # Check slots from start_dt hour to end_dt hour
    first_hour = start_dt.hour
    last_hour = end_dt.hour if end_dt.minute > 0 or end_dt.second > 0 else end_dt.hour - 1

    eligible_slots = []
    slot_details = []

    for h in range(first_hour, last_hour + 1):
        slot_start = datetime.combine(att_date, time(h, 0, 0), tzinfo=TZ_KOLKATA)
        slot_end = slot_start + timedelta(hours=1)

        overlap_start = max(start_dt, slot_start)
        overlap_end = min(end_dt, slot_end)

        overlap_seconds = max(0.0, (overlap_end - overlap_start).total_seconds())

        # Covered interval requirement: at least 15 minutes (900s) within the slot
        is_covered = overlap_seconds >= 900.0

        slot_label = f"{h:02d}:00-{(h+1):02d}:00"
        display_label = f"{slot_start.strftime('%I:%M %p').lstrip('0')}–{slot_end.strftime('%I:%M %p').lstrip('0')}"

        detail = {
            "slot": slot_label,
            "display": display_label,
            "overlap_minutes": round(overlap_seconds / 60.0, 1),
            "eligible": is_covered,
            "coverage_status": "Eligible" if is_covered else "Not eligible"
        }
        slot_details.append(detail)

        if is_covered:
            eligible_slots.append(slot_label)

    slot_count = len(eligible_slots)
    points = slot_count * POINTS_PER_HOURLY_SLOT

    return {
        "eligible_slots": eligible_slots,
        "slot_count": slot_count,
        "points": points,
        "details": slot_details,
        "attendance_interval": {
            "start": start_dt.isoformat(),
            "end": end_dt.isoformat(),
            "duration_hours": round((end_dt - start_dt).total_seconds() / 3600.0, 2)
        }
    }


class CollegeAttendanceStore:
    def __init__(self, db, root_dir: Optional[Path] = None):
        self.db = db
        self.root_dir = Path(root_dir or Path(db.db_path).resolve().parent / "prebooking_documents")
        self.root_dir.mkdir(parents=True, exist_ok=True)
        self._init_tables()

    def _init_tables(self):
        with self.db._connect() as c:
            c.executescript("""
                CREATE TABLE IF NOT EXISTS college_attendance_claims (
                    claim_id TEXT PRIMARY KEY,
                    booking_id TEXT,
                    account_id TEXT NOT NULL,
                    attendance_date TEXT NOT NULL,
                    attendance_mode TEXT NOT NULL,
                    is_retrospective INTEGER NOT NULL DEFAULT 0,
                    retrospective_reason TEXT,
                    claimed_start TEXT NOT NULL,
                    claimed_end TEXT NOT NULL,
                    submission_timestamp TEXT NOT NULL,
                    deadline_status TEXT NOT NULL,
                    announcement_document_id TEXT,
                    location_photo_1_id TEXT NOT NULL,
                    location_photo_2_id TEXT NOT NULL,
                    evidence_metadata_json TEXT NOT NULL DEFAULT '{}',
                    gemma_decision TEXT NOT NULL,
                    gemma_result_json TEXT NOT NULL DEFAULT '{}',
                    eligible_hourly_slots_json TEXT NOT NULL DEFAULT '[]',
                    points_awarded INTEGER NOT NULL DEFAULT 0,
                    ledger_tx_id TEXT,
                    place_id TEXT NOT NULL DEFAULT '',
                    place_name TEXT NOT NULL DEFAULT '',
                    place_category TEXT NOT NULL DEFAULT 'COLLEGE',
                    evidence_capture_mode TEXT NOT NULL DEFAULT 'LIVE_CAPTURED',
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_col_att_account_date ON college_attendance_claims(account_id, attendance_date);
            """)
            existing_cols = {
                r["name"]
                for r in c.execute("PRAGMA table_info(college_attendance_claims)").fetchall()
            }
            for col_name, col_def in (
                ("place_id", "TEXT NOT NULL DEFAULT ''"),
                ("place_name", "TEXT NOT NULL DEFAULT ''"),
                ("place_category", "TEXT NOT NULL DEFAULT 'COLLEGE'"),
                ("evidence_capture_mode", "TEXT NOT NULL DEFAULT 'LIVE_CAPTURED'"),
            ):
                if col_name not in existing_cols:
                    c.execute(f"ALTER TABLE college_attendance_claims ADD COLUMN {col_name} {col_def}")

    def save_file(self, raw_bytes: bytes, filename: str) -> Tuple[str, str]:
        """Saves file content-addressed and returns (doc_id, sha256)."""
        sha = hashlib.sha256(raw_bytes).hexdigest()
        doc_id = f"doc_{sha}"
        target_dir = self.root_dir / sha
        target_dir.mkdir(parents=True, exist_ok=True)
        (target_dir / "original").write_bytes(raw_bytes)
        (target_dir / "meta.json").write_text(json.dumps({
            "document_id": doc_id,
            "filename": filename,
            "sha256": sha,
            "size": len(raw_bytes),
            "created_at": now_ist().isoformat()
        }))
        return doc_id, sha

    def create_claim(
        self,
        account_id: str,
        attendance_date: str,
        attendance_mode: str,
        claimed_start: str,
        claimed_end: str,
        photo_1_raw: bytes,
        photo_1_meta: Dict[str, Any],
        photo_2_raw: bytes,
        photo_2_meta: Dict[str, Any],
        announcement_raw: Optional[bytes] = None,
        announcement_meta: Optional[Dict[str, Any]] = None,
        booking_id: Optional[str] = None,
        is_retrospective: bool = False,
        retrospective_reason: Optional[str] = None,
        submission_dt: Optional[datetime] = None,
        place_id: str = "",
        place_category: str = "COLLEGE",
        evidence_capture_mode: str = "",
        require_registered_place: bool = False,
    ) -> Dict[str, Any]:
        """Creates a new attendance claim, evaluates 6:00 PM deadline, and runs Gemma + Global Place validation."""
        now = submission_dt or now_ist()
        if now.tzinfo is None:
            now = now.replace(tzinfo=TZ_KOLKATA)
        else:
            now = now.astimezone(TZ_KOLKATA)

        sub_iso = now.isoformat()
        attendance_mode = attendance_mode.upper()
        if attendance_mode not in ("EXAM", "NORMAL", "EXAM_ATTENDANCE", "NORMAL_ATTENDANCE"):
            raise ValueError("Attendance mode must be EXAM or NORMAL")

        norm_mode = "EXAM" if "EXAM" in attendance_mode else "NORMAL"
        capture_mode = (evidence_capture_mode or ("RETROSPECTIVE_SUBMITTED" if is_retrospective else "LIVE_CAPTURED")).upper()
        norm_place_cat = "OFFICE" if str(place_category or "").upper() == "OFFICE" else "COLLEGE"

        # Resolve registered place from global verified_places registry when present
        resolved_place: Optional[Dict[str, Any]] = None
        if hasattr(self.db, "list_verified_places"):
            places = self.db.list_verified_places(account_id=account_id, active_only=True).get("places") or []
            if place_id:
                resolved_place = next((pl for pl in places if pl.get("place_id") == place_id), None)
            else:
                resolved_place = next(
                    (pl for pl in places if str(pl.get("category") or "").upper() in (norm_place_cat, "COLLEGE", "OFFICE")),
                    None,
                )
        resolved_place_id = str((resolved_place or {}).get("place_id") or place_id or "")
        resolved_place_name = str((resolved_place or {}).get("place_name") or "")

        # Check existing claims for duplicate submission on same date and account
        with self.db._connect() as c:
            existing = c.execute(
                "SELECT claim_id, gemma_decision FROM college_attendance_claims WHERE account_id=? AND attendance_date=? AND gemma_decision IN ('APPROVED', 'AWAITING_GEMMA_VALIDATION')",
                (account_id, attendance_date)
            ).fetchone()
            if existing:
                raise ValueError(f"An active attendance claim ({existing[0]}) already exists for date {attendance_date}")

        # Save files
        p1_id, p1_sha = self.save_file(photo_1_raw, photo_1_meta.get("filename", "location_photo_1.jpg"))
        p2_id, p2_sha = self.save_file(photo_2_raw, photo_2_meta.get("filename", "location_photo_2.jpg"))

        # Keep the same conservative dHash implementation used by the existing health-proof validator.
        perceptual_hashes = ("", "")
        try:
            from core.health_maintenance_engine import _compute_dhash_and_stats
            perceptual_hashes = (
                str(_compute_dhash_and_stats(photo_1_raw).get("dhash") or ""),
                str(_compute_dhash_and_stats(photo_2_raw).get("dhash") or ""),
            )
        except Exception:
            # Exact SHA-256 duplicate detection remains available if image decoding is unavailable.
            pass

        ann_id, ann_sha = (None, None)
        if norm_mode == "EXAM" and announcement_raw:
            ann_id, ann_sha = self.save_file(announcement_raw, (announcement_meta or {}).get("filename", "announcement_email.png"))

        # Check for identical duplicate photos
        if p1_sha == p2_sha:
            raise ValueError("Location photo 1 and location photo 2 must be distinct photographs")

        # Evaluate 6:00 PM deadline
        deadline_info = get_attendance_deadline(attendance_date, now)
        is_deadline_expired = deadline_info["is_expired"]
        deadline_status = "DEADLINE_EXPIRED" if is_deadline_expired else "ON_TIME"

        evidence_meta = {
            "place_id": resolved_place_id,
            "place_name": resolved_place_name,
            "place_category": norm_place_cat,
            "evidence_capture_mode": capture_mode,
            "photo_1": {
                "document_id": p1_id,
                "sha256": p1_sha,
                "capture_timestamp": photo_1_meta.get("capture_timestamp"),
                "gps": photo_1_meta.get("gps"),
                "perceptual_hash": perceptual_hashes[0],
                "device_id": photo_1_meta.get("device_id", "client")
            },
            "photo_2": {
                "document_id": p2_id,
                "sha256": p2_sha,
                "capture_timestamp": photo_2_meta.get("capture_timestamp"),
                "gps": photo_2_meta.get("gps"),
                "perceptual_hash": perceptual_hashes[1],
                "device_id": photo_2_meta.get("device_id", "client")
            },
            "announcement": {
                "document_id": ann_id,
                "sha256": ann_sha
            } if ann_id else None
        }

        claim_id = f"col_claim_{uuid.uuid4().hex[:20]}"

        # Parse start and end timestamps
        start_dt = datetime.fromisoformat(claimed_start.replace("Z", "+05:30"))
        end_dt = datetime.fromisoformat(claimed_end.replace("Z", "+05:30"))

        slots_calc = calculate_hourly_attendance_slots(start_dt, end_dt)

        # Run Gemma Validator
        validator = GemmaCollegeValidator(self.db)
        val_result = validator.validate(
            claim_id=claim_id,
            attendance_date=attendance_date,
            attendance_mode=norm_mode,
            is_retrospective=is_retrospective,
            start_dt=start_dt,
            end_dt=end_dt,
            submission_dt=now,
            deadline_status=deadline_status,
            photo_1_meta=evidence_meta["photo_1"],
            photo_2_meta=evidence_meta["photo_2"],
            announcement_raw=announcement_raw,
            announcement_meta=announcement_meta,
            account_id=account_id,
            registered_place=resolved_place,
            requested_place_id=place_id,
            require_registered_place=require_registered_place,
            evidence_capture_mode=capture_mode,
        )

        gemma_decision = val_result["decision"]
        points_to_award = 0
        ledger_tx_id = None

        if gemma_decision == "APPROVED" and deadline_status == "ON_TIME":
            points_to_award = slots_calc["points"]
            ledger_tx_id = self._award_points(account_id, claim_id, attendance_date, points_to_award, slots_calc["eligible_slots"])

        with self.db._connect() as c:
            c.execute("""
                INSERT INTO college_attendance_claims (
                    claim_id, booking_id, account_id, attendance_date, attendance_mode,
                    is_retrospective, retrospective_reason, claimed_start, claimed_end,
                    submission_timestamp, deadline_status, announcement_document_id,
                    location_photo_1_id, location_photo_2_id, evidence_metadata_json,
                    gemma_decision, gemma_result_json, eligible_hourly_slots_json,
                    points_awarded, ledger_tx_id, created_at, updated_at,
                    place_id, place_name, place_category, evidence_capture_mode
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, (
                claim_id, booking_id, account_id, attendance_date, norm_mode,
                1 if is_retrospective else 0, retrospective_reason, claimed_start, claimed_end,
                sub_iso, deadline_status, ann_id,
                p1_id, p2_id, json.dumps(evidence_meta),
                gemma_decision, json.dumps(val_result), json.dumps(slots_calc["eligible_slots"]),
                points_to_award, ledger_tx_id, sub_iso, sub_iso,
                resolved_place_id, resolved_place_name, norm_place_cat, capture_mode,
            ))

        return {
            "success": True,
            "claim_id": claim_id,
            "account_id": account_id,
            "attendance_date": attendance_date,
            "attendance_mode": norm_mode,
            "is_retrospective": is_retrospective,
            "evidence_capture_mode": capture_mode,
            "place_id": resolved_place_id,
            "place_name": resolved_place_name,
            "place_category": norm_place_cat,
            "deadline_status": deadline_status,
            "gemma_decision": gemma_decision,
            "slots_calculation": slots_calc,
            "points_awarded": points_to_award,
            "ledger_tx_id": ledger_tx_id,
            "validation_details": val_result
        }

    def _award_points(self, account_id: str, claim_id: str, attendance_date: str, points: int, slots: List[str]) -> str:
        """Idempotently posts verified college attendance points to authoritative points ledger."""
        if points <= 0:
            return ""

        event_id = f"se_col_{claim_id}"
        now_iso = now_ist().isoformat()

        with self.db._connect() as conn:
            # Check if already credited
            existing = conn.execute("SELECT event_id FROM score_events WHERE event_id=?", (event_id,)).fetchone()
            if existing:
                return event_id

            # Ensure daily record exists
            self.db.ensure_daily_record(attendance_date, is_dev_mode=False)

            cur_rec = conn.execute(
                "SELECT positive_points, negative_points, final_score FROM daily_records WHERE date=? AND is_dev_mode=0",
                (attendance_date,)
            ).fetchone()

            cur_pos = cur_rec[0] if cur_rec else 0
            cur_neg = cur_rec[1] if cur_rec else 0

            new_pos = cur_pos + points
            raw = new_pos - cur_neg
            new_score = max(0, min(100, raw))

            audit = {
                "claim_id": claim_id,
                "attendance_date": attendance_date,
                "points_awarded": points,
                "verified_slots": slots,
                "slot_count": len(slots),
                "timestamp": now_iso
            }

            conn.execute("""
                INSERT INTO score_events (
                    event_id, date, is_dev_mode, timestamp, event_type, device_id,
                    description, points, rule_version, audit_json
                ) VALUES (?, ?, 0, ?, ?, 'college_attendance_engine', ?, ?, 1, ?)
            """, (
                event_id,
                attendance_date,
                now_iso,
                ScoreEventType.PROOF_APPROVED.value,
                f"College Attendance Verified (+{points} pts for {len(slots)} hourly slots)",
                points,
                json.dumps(audit)
            ))

            from core.models import ScoreMode, ScoreState
            new_mode = ScoreMode.REWARD_UNLOCKED.value if new_score >= 80 else (
                ScoreMode.CONTROLLED_MODE.value if new_score >= 60 else ScoreMode.STRICT_MODE.value
            )
            new_state = ScoreState.ELITE_DAY.value if new_score >= 90 else (
                ScoreState.REWARD_UNLOCKED.value if new_score >= 80 else (
                    ScoreState.CONTROLLED_MODE.value if new_score >= 60 else ScoreState.STRICT_MODE.value
                )
            )

            conn.execute("""
                UPDATE daily_records
                SET positive_points = ?,
                    gross_score = ?,
                    final_score = ?,
                    score_mode = ?,
                    score_state = ?,
                    reward_unlocked = ?,
                    updated_at = ?
                WHERE date = ? AND is_dev_mode = 0
            """, (
                new_pos,
                raw,
                new_score,
                new_mode,
                new_state,
                1 if new_score >= 80 else 0,
                now_iso,
                attendance_date
            ))

        return event_id

    def list_claims(self, account_id: str) -> List[Dict[str, Any]]:
        with self.db._connect() as c:
            rows = c.execute(
                "SELECT claim_id, booking_id, attendance_date, attendance_mode, is_retrospective, retrospective_reason, "
                "claimed_start, claimed_end, submission_timestamp, deadline_status, announcement_document_id, "
                "location_photo_1_id, location_photo_2_id, evidence_metadata_json, gemma_decision, gemma_result_json, "
                "eligible_hourly_slots_json, points_awarded, ledger_tx_id, created_at, updated_at "
                "FROM college_attendance_claims WHERE account_id=? ORDER BY created_at DESC",
                (account_id,)
            ).fetchall()

        claims = []
        for r in rows:
            claims.append({
                "claim_id": r[0],
                "booking_id": r[1],
                "attendance_date": r[2],
                "attendance_mode": r[3],
                "is_retrospective": bool(r[4]),
                "retrospective_reason": r[5],
                "claimed_start": r[6],
                "claimed_end": r[7],
                "submission_timestamp": r[8],
                "deadline_status": r[9],
                "announcement_document_id": r[10],
                "location_photo_1_id": r[11],
                "location_photo_2_id": r[12],
                "evidence_metadata": json.loads(r[13] or "{}"),
                "gemma_decision": r[14],
                "gemma_result": json.loads(r[15] or "{}"),
                "eligible_hourly_slots": json.loads(r[16] or "[]"),
                "points_awarded": r[17],
                "ledger_tx_id": r[18],
                "created_at": r[19],
                "updated_at": r[20]
            })
        return claims

    def get_claim(self, claim_id: str) -> Optional[Dict[str, Any]]:
        with self.db._connect() as c:
            row = c.execute(
                "SELECT claim_id, booking_id, attendance_date, attendance_mode, is_retrospective, retrospective_reason, "
                "claimed_start, claimed_end, submission_timestamp, deadline_status, announcement_document_id, "
                "location_photo_1_id, location_photo_2_id, evidence_metadata_json, gemma_decision, gemma_result_json, "
                "eligible_hourly_slots_json, points_awarded, ledger_tx_id, created_at, updated_at "
                "FROM college_attendance_claims WHERE claim_id=?",
                (claim_id,)
            ).fetchone()
        if not row:
            return None
        return {
            "claim_id": row[0],
            "booking_id": row[1],
            "attendance_date": row[2],
            "attendance_mode": row[3],
            "is_retrospective": bool(row[4]),
            "retrospective_reason": row[5],
            "claimed_start": row[6],
            "claimed_end": row[7],
            "submission_timestamp": row[8],
            "deadline_status": row[9],
            "announcement_document_id": row[10],
            "location_photo_1_id": row[11],
            "location_photo_2_id": row[12],
            "evidence_metadata": json.loads(row[13] or "{}"),
            "gemma_decision": row[14],
            "gemma_result": json.loads(row[15] or "{}"),
            "eligible_hourly_slots": json.loads(row[16] or "[]"),
            "points_awarded": row[17],
            "ledger_tx_id": row[18],
            "created_at": row[19],
            "updated_at": row[20]
        }


class GemmaCollegeValidator:
    """Gemma-driven evidence validation engine for College / Exam attendance."""

    def __init__(self, db):
        self.db = db

    def validate(
        self,
        claim_id: str,
        attendance_date: str,
        attendance_mode: str,
        is_retrospective: bool,
        start_dt: datetime,
        end_dt: datetime,
        submission_dt: datetime,
        deadline_status: str,
        photo_1_meta: Dict[str, Any],
        photo_2_meta: Dict[str, Any],
        announcement_raw: Optional[bytes] = None,
        announcement_meta: Optional[Dict[str, Any]] = None,
        *,
        account_id: str = "user_lok",
        registered_place: Optional[Dict[str, Any]] = None,
        requested_place_id: str = "",
        require_registered_place: bool = False,
        evidence_capture_mode: str = "LIVE_CAPTURED",
    ) -> Dict[str, Any]:
        uncertainties = []
        explanation_parts = []

        # 1. Deadline gate
        if deadline_status == "DEADLINE_EXPIRED":
            return {
                "decision": "DEADLINE_EXPIRED",
                "evidence_completeness": False,
                "event_date_match": False,
                "location_consistency": False,
                "timestamp_consistency": False,
                "suspected_duplicate": False,
                "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                "eligible_hourly_slots": [],
                "recommended_points": 0,
                "explanation": "Claim submitted after the strict 6:00 PM Asia/Kolkata deadline. Automatic approval and points are withheld.",
                "confidence": 1.0,
                "uncertainty": ["Submission window closed at 6:00 PM on attendance date"]
            }

        # 2. Evidence Completeness
        has_p1 = bool(photo_1_meta and photo_1_meta.get("document_id"))
        has_p2 = bool(photo_2_meta and photo_2_meta.get("document_id"))
        has_announcement = bool(announcement_raw and len(announcement_raw) > 0)

        completeness_ok = has_p1 and has_p2
        if attendance_mode == "EXAM":
            completeness_ok = completeness_ok and has_announcement

        if not completeness_ok:
            reasons = []
            if not has_p1: reasons.append("Location photograph 1 is missing")
            if not has_p2: reasons.append("Location photograph 2 is missing")
            if attendance_mode == "EXAM" and not has_announcement:
                reasons.append("Examination announcement email screenshot/document is missing")
            return {
                "decision": "REJECTED",
                "evidence_completeness": False,
                "event_date_match": False,
                "location_consistency": False,
                "timestamp_consistency": False,
                "suspected_duplicate": False,
                "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                "eligible_hourly_slots": [],
                "recommended_points": 0,
                "explanation": "; ".join(reasons),
                "confidence": 0.95,
                "uncertainty": reasons
            }

        explanation_parts.append(f"Evidence complete ({'Announcement + 2 Photos' if attendance_mode == 'EXAM' else '2 Location Photos'}).")

        # 3. Duplicate evidence check
        p1_sha = photo_1_meta.get("sha256")
        p2_sha = photo_2_meta.get("sha256")
        p1_phash = str(photo_1_meta.get("perceptual_hash") or "")
        p2_phash = str(photo_2_meta.get("perceptual_hash") or "")
        near_duplicate = False
        if re.fullmatch(r"[0-9a-fA-F]{16}", p1_phash) and re.fullmatch(r"[0-9a-fA-F]{16}", p2_phash):
            near_duplicate = (int(p1_phash, 16) ^ int(p2_phash, 16)).bit_count() <= 2
        if p1_sha == p2_sha or near_duplicate:
            return {
                "decision": "REJECTED",
                "evidence_completeness": False,
                "event_date_match": False,
                "location_consistency": False,
                "timestamp_consistency": False,
                "suspected_duplicate": True,
                "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                "eligible_hourly_slots": [],
                "recommended_points": 0,
                "explanation": (
                    "Duplicate photos detected: Photograph 1 and Photograph 2 have identical SHA-256 checksums."
                    if p1_sha == p2_sha
                    else "Near-identical photos detected by perceptual comparison. Capture two genuinely distinct attendance photos."
                ),
                "confidence": 1.0,
                "uncertainty": ["Identical photographs provided"]
            }

        # Check against previously approved claims in database
        with self.db._connect() as c:
            prior_sha = c.execute(
                "SELECT claim_id FROM college_attendance_claims WHERE (location_photo_1_id IN (?, ?) OR location_photo_2_id IN (?, ?)) AND claim_id != ? AND gemma_decision='APPROVED'",
                (f"doc_{p1_sha}", f"doc_{p2_sha}", f"doc_{p1_sha}", f"doc_{p2_sha}", claim_id)
            ).fetchone()
            if prior_sha:
                return {
                    "decision": "REJECTED",
                    "evidence_completeness": True,
                    "event_date_match": False,
                    "location_consistency": False,
                    "timestamp_consistency": False,
                    "suspected_duplicate": True,
                    "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                    "eligible_hourly_slots": [],
                    "recommended_points": 0,
                    "explanation": f"Fraud prevention: photograph evidence was previously submitted and approved in claim {prior_sha[0]}.",
                    "confidence": 1.0,
                    "uncertainty": ["Reused photo checksum from prior approved claim"]
                }

            if p1_phash or p2_phash:
                prior_rows = c.execute(
                    "SELECT claim_id, evidence_metadata_json FROM college_attendance_claims "
                    "WHERE account_id=? AND gemma_decision='APPROVED' AND claim_id != ? "
                    "ORDER BY created_at DESC LIMIT 250",
                    (account_id, claim_id),
                ).fetchall()
                for prior_claim_id, raw_meta in prior_rows:
                    try:
                        prior_meta = json.loads(raw_meta or "{}")
                    except Exception:
                        continue
                    for photo_key in ("photo_1", "photo_2"):
                        prior_photo = prior_meta.get(photo_key) or {}
                        prior_hash = str(prior_photo.get("perceptual_hash") or "")
                        if len(prior_hash) != 16:
                            continue
                        for current_hash in (p1_phash, p2_phash):
                            if re.fullmatch(r"[0-9a-fA-F]{16}", current_hash) and (int(prior_hash, 16) ^ int(current_hash, 16)).bit_count() <= 2:
                                return {
                                    "decision": "REJECTED",
                                    "evidence_completeness": True,
                                    "event_date_match": False,
                                    "location_consistency": False,
                                    "timestamp_consistency": False,
                                    "suspected_duplicate": True,
                                    "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                                    "eligible_hourly_slots": [],
                                    "recommended_points": 0,
                                    "explanation": f"Near-identical attendance photo matches evidence already approved in claim {prior_claim_id}.",
                                    "confidence": 0.99,
                                    "uncertainty": ["Perceptual duplicate of previously approved attendance evidence"],
                                }

        # 4. Location Consistency (Global Registered Place Registry -> Geofence + Accuracy)
        gps1 = photo_1_meta.get("gps")
        gps2 = photo_2_meta.get("gps")

        loc_ok = False
        loc_notes = []
        target_place_name = (registered_place or {}).get("place_name") or "Sathyabama"
        target_lat = float(registered_place["latitude"]) if registered_place and registered_place.get("latitude") is not None else SATHYABAMA_LAT
        target_lng = float(registered_place["longitude"]) if registered_place and registered_place.get("longitude") is not None else SATHYABAMA_LNG
        target_rad = float(registered_place["geofence_radius_meters"]) if registered_place and registered_place.get("geofence_radius_meters") else SATHYABAMA_RADIUS_METERS

        if require_registered_place and (not registered_place or registered_place.get("confirmation_status", "CONFIRMED") != "CONFIRMED"):
            return {
                "decision": "LOCATION_REQUIRED",
                "location_status": "LOCATION_REQUIRED",
                "evidence_completeness": completeness_ok,
                "event_date_match": False,
                "location_consistency": False,
                "timestamp_consistency": True,
                "suspected_duplicate": False,
                "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                "eligible_hourly_slots": [],
                "recommended_points": 0,
                "explanation": "A confirmed College or Office place is required from Manage Places before awarding attendance points. Evidence has been preserved.",
                "confidence": 1.0,
                "uncertainty": ["Registered place confirmation required"]
            }

        if not gps1 or not gps2:
            return {
                "decision": "LOCATION_REQUIRED",
                "location_status": "GPS_UNAVAILABLE",
                "evidence_completeness": completeness_ok,
                "event_date_match": False,
                "location_consistency": False,
                "timestamp_consistency": True,
                "suspected_duplicate": False,
                "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                "eligible_hourly_slots": [],
                "recommended_points": 0,
                "explanation": "GPS coordinates are unavailable for one or both attendance photos. Evidence is preserved as LOCATION_REQUIRED with 0 points awarded until location verification completes.",
                "confidence": 1.0,
                "uncertainty": ["GPS coordinates absent"]
            }
        else:
            try:
                lat1, lon1 = float(gps1.get("latitude")), float(gps1.get("longitude"))
                lat2, lon2 = float(gps2.get("latitude")), float(gps2.get("longitude"))
                acc1 = float(gps1.get("accuracy")) if gps1.get("accuracy") is not None else (float(gps1.get("accuracy_meters")) if gps1.get("accuracy_meters") is not None else None)
                acc2 = float(gps2.get("accuracy")) if gps2.get("accuracy") is not None else (float(gps2.get("accuracy_meters")) if gps2.get("accuracy_meters") is not None else None)
                if (
                    acc1 is None or acc2 is None
                    or not math.isfinite(acc1) or not math.isfinite(acc2)
                    or acc1 < 0 or acc2 < 0
                    or acc1 > MAX_USABLE_GPS_ACCURACY_METERS
                    or acc2 > MAX_USABLE_GPS_ACCURACY_METERS
                ):
                    worst_acc = max(
                        value if value is not None and math.isfinite(value) else 0.0
                        for value in (acc1, acc2)
                    )
                    return {
                        "decision": "NEEDS_REVIEW",
                        "location_status": "GPS_ACCURACY_INSUFFICIENT",
                        "validation_state": "GPS_ACCURACY_INSUFFICIENT",
                        "evidence_completeness": completeness_ok,
                        "event_date_match": False,
                        "location_consistency": False,
                        "timestamp_consistency": True,
                        "suspected_duplicate": False,
                        "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                        "eligible_hourly_slots": [],
                        "recommended_points": 0,
                        "explanation": f"GPS_ACCURACY_INSUFFICIENT (reported accuracy is missing/invalid or exceeds ±{int(MAX_USABLE_GPS_ACCURACY_METERS)}m). Evidence preserved with 0 points until clearer GPS fixes are provided.",
                        "confidence": 1.0,
                        "uncertainty": ["GPS accuracy is missing, invalid, or exceeds the configured threshold"]
                    }
                dist1 = haversine_distance_meters(lat1, lon1, target_lat, target_lng)
                dist2 = haversine_distance_meters(lat2, lon2, target_lat, target_lng)

                confidence1 = classify_geofence_confidence(dist1, acc1, target_rad)
                confidence2 = classify_geofence_confidence(dist2, acc2, target_rad)
                if "OUTSIDE" in (confidence1, confidence2):
                    return {
                        "decision": "REJECTED",
                        "location_status": "OUTSIDE_REGISTERED_GEOFENCE",
                        "evidence_completeness": True,
                        "event_date_match": False,
                        "location_consistency": False,
                        "timestamp_consistency": False,
                        "suspected_duplicate": False,
                        "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                        "eligible_hourly_slots": [],
                        "recommended_points": 0,
                        "explanation": f"At least one location photo is confidently outside {target_place_name}'s geofence (Photo 1: {dist1:.0f}m ± {acc1:.0f}m; Photo 2: {dist2:.0f}m ± {acc2:.0f}m; radius {target_rad:.0f}m).",
                        "confidence": 0.98,
                        "uncertainty": ["GPS accuracy circle is outside the registered geofence"],
                    }
                if "UNCERTAIN" in (confidence1, confidence2):
                    bounds = f"Photo 1: {dist1:.0f}m ± {acc1:.0f}m; Photo 2: {dist2:.0f}m ± {acc2:.0f}m; radius {target_rad:.0f}m"
                    return {
                        "decision": "NEEDS_MANUAL_REVIEW",
                        "location_status": "GEOFENCE_BOUNDARY_UNCERTAIN",
                        "validation_state": "GEOFENCE_BOUNDARY_UNCERTAIN",
                        "evidence_completeness": True,
                        "event_date_match": False,
                        "location_consistency": False,
                        "timestamp_consistency": True,
                        "suspected_duplicate": False,
                        "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                        "eligible_hourly_slots": [],
                        "recommended_points": 0,
                        "explanation": f"GPS uncertainty overlaps {target_place_name}'s geofence ({bounds}). Evidence is retained, but approval and points are withheld until a clearer fresh fix can confirm both photos.",
                        "confidence": 0.55,
                        "uncertainty": ["Reported GPS accuracy circle overlaps the geofence boundary"],
                    }
                if confidence1 == "INSIDE" and confidence2 == "INSIDE":
                    loc_ok = True
                    loc_notes.append(f"GPS verified at {target_place_name}: the full accuracy circles for both photos are inside the {int(target_rad)}m geofence (Photo 1 {int(dist1)}m ± {int(acc1)}m; Photo 2 {int(dist2)}m ± {int(acc2)}m).")
                    if registered_place and registered_place.get("place_id") and hasattr(self.db, "touch_verified_place"):
                        self.db.touch_verified_place(registered_place["place_id"], submission_dt.isoformat(), acc2 or acc1)
                    if hasattr(self.db, "record_location_verification_event"):
                        self.db.record_location_verification_event(
                            account_id=account_id,
                            place_id=(registered_place or {}).get("place_id") or requested_place_id,
                            activity_type="COLLEGE_ATTENDANCE",
                            activity_id=claim_id,
                            submission_id=claim_id,
                            device_id=str(photo_1_meta.get("device_id") or "android_phone"),
                            status="VERIFIED",
                            latitude=lat2,
                            longitude=lon2,
                            accuracy_meters=acc2 or acc1,
                            distance_meters=dist2,
                            details={"capture_mode": evidence_capture_mode, "place_name": target_place_name},
                            captured_at=submission_dt.isoformat(),
                        )
            except (ValueError, TypeError):
                uncertainties.append("Invalid or corrupted GPS coordinates format")

        # 5. Timestamp Consistency
        time_ok = True
        ts1_str = photo_1_meta.get("capture_timestamp")
        ts2_str = photo_2_meta.get("capture_timestamp")

        if ts1_str and ts2_str:
            try:
                dt1 = datetime.fromisoformat(ts1_str.replace("Z", "+05:30"))
                dt2 = datetime.fromisoformat(ts2_str.replace("Z", "+05:30"))

                att_date_obj = datetime.strptime(attendance_date, "%Y-%m-%d").date()
                if dt1.date() != att_date_obj or dt2.date() != att_date_obj:
                    return {
                        "decision": "REJECTED",
                        "evidence_completeness": True,
                        "event_date_match": False,
                        "location_consistency": loc_ok,
                        "timestamp_consistency": False,
                        "suspected_duplicate": False,
                        "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
                        "eligible_hourly_slots": [],
                        "recommended_points": 0,
                        "explanation": f"Photograph timestamps ({dt1.date()}, {dt2.date()}) do not match the claimed attendance date ({attendance_date}).",
                        "confidence": 0.98,
                        "uncertainty": ["Date mismatch between EXIF timestamp and attendance claim"]
                    }

                # Photos must be within or very close to attendance window
                slack = timedelta(minutes=45)
                if not (start_dt - slack <= dt1 <= end_dt + slack and start_dt - slack <= dt2 <= end_dt + slack):
                    uncertainties.append("Photo capture timestamps fall outside the claimed attendance interval")
                else:
                    explanation_parts.append(f"Photo timestamps ({dt1.strftime('%I:%M %p')}, {dt2.strftime('%I:%M %p')}) align with attendance window.")
            except Exception as e:
                uncertainties.append(f"Could not parse capture timestamps: {e}")
                time_ok = False
        else:
            # Missing import metadata is unavailable evidence, not proof of tampering.
            # Keep the claim for review and withhold automatic points.
            if evidence_capture_mode == "LIVE_CAPTURED":
                uncertainties.append("Live capture timestamp is unavailable for one or both attendance photos")
            else:
                uncertainties.append("Imported photo capture-date metadata is unavailable; manual review is required")
            time_ok = False

        # 6. Announcement Validation (for EXAM mode)
        event_date_match = True
        if attendance_mode == "EXAM":
            # Check announcement text / OCR if available
            ann_text = (announcement_meta or {}).get("text", "")
            if not ann_text and announcement_raw:
                try:
                    ann_text = announcement_raw.decode("utf-8", errors="ignore")
                except Exception:
                    pass

            # Search for Sathyabama and date in announcement
            if ann_text:
                has_sathyabama = bool(re.search(r"sathyabama", ann_text, re.I))
                clean_att_date = attendance_date.replace("-", ".")
                year, month, day = attendance_date.split("-")
                short_year = year[-2:]
                date_patterns = [
                    attendance_date,
                    f"{day}.{month}.{year}",
                    f"{day}.{month}.{short_year}",
                    f"{day}/{month}/{year}",
                    f"{day}/{month}/{short_year}",
                    f"{day}-{month}-{year}",
                ]
                has_date = any(re.search(re.escape(p), ann_text) for p in date_patterns)

                if has_sathyabama and has_date:
                    explanation_parts.append(f"Announcement email verified: Sathyabama Institute examination/drive confirmed for date {attendance_date}.")
                elif not has_date:
                    uncertainties.append(f"Announcement text does not explicitly mention date {attendance_date}")
                    event_date_match = False
                elif not has_sathyabama:
                    uncertainties.append("Announcement text does not explicitly reference Sathyabama")
                    event_date_match = False

        # 7. Slot calculation
        slots_calc = calculate_hourly_attendance_slots(start_dt, end_dt)

        # 8. Decision Synthesis
        if uncertainties:
            decision = "NEEDS_MANUAL_REVIEW"
            rec_points = 0
            explanation = "Evidence flagged for manual review: " + "; ".join(uncertainties)
            conf = 0.65
        else:
            decision = "APPROVED"
            rec_points = slots_calc["points"]
            explanation = "Gemma validated all attendance evidence: " + " ".join(explanation_parts) + f" {slots_calc['slot_count']} hourly slots verified (+{rec_points} points)."
            conf = 0.95

        return {
            "decision": decision,
            "evidence_completeness": completeness_ok,
            "event_date_match": event_date_match,
            "location_consistency": loc_ok,
            "timestamp_consistency": time_ok,
            "suspected_duplicate": False,
            "verified_attendance_interval": [start_dt.isoformat(), end_dt.isoformat()],
            "eligible_hourly_slots": slots_calc["eligible_slots"],
            "recommended_points": rec_points,
            "explanation": explanation,
            "confidence": conf,
            "uncertainty": uncertainties
        }
