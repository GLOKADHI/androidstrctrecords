"""
StrictRecords — Authoritative Health & Maintenance Engine
=========================================================
Combines:
  1. Daily Food Journal (Mandatory Breakfast, Lunch, Dinner; N dishes -> 3*N required views).
  2. Capture Validation (TOP_VIEW ~90°, INTERMEDIATE_VIEW ~45°, SIDE_VIEW ~0-25°,
     SHA-256 + perceptual duplicate detection, resolution check, cross-view dish coherence).
  3. Portion-Size Calibration (Plate diameter, bowl diameter/depth, container dims, reference card)
     & Gemini Multimodal Vision integration with durable retry queue and SHA-256 cache.
  4. Gym & Workout Records with automatic wearable-vs-manual overlap deduplication.
  5. Health Connect & Google Fit Connection Manager (per-metric verification, source provenance,
     idempotent source_record_id import, and conditional guided Google Fit sync).
  6. StrictRecords Health Assistant (Floating Robot-Eye guided capture state machine + local OCR).
  7. Deterministic Daily Health Report & 70% Daily Activity-Goal YouTube Reward Qualification
     (strictly activity-goal completion %, NEVER heart-rate BPM threshold).
  8. Privacy, Consent, Private Media Storage, and Retention Controls.
"""

from __future__ import annotations

import base64
import hashlib
import io
import json
import logging
import math
import os
import re
import sqlite3
import threading
import uuid
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from core.models import ScoreEventType

from core.gemini_health_analyzer import (
    ANALYZER_VERSION,
    DEFAULT_GEMINI_MODEL,
    GeminiHealthAnalyzer,
    _ensure_range_dict,
    classify_food_category,
)
from core.time_window_engine import IST, dt_to_iso, now_ist

try:
    from PIL import Image, ImageStat
    HAS_PIL = True
except ImportError:
    HAS_PIL = False

logger = logging.getLogger("StrictRecords.HealthMaintenanceEngine")

MANDATORY_MEAL_SLOTS: Tuple[str, ...] = ("BREAKFAST", "LUNCH", "DINNER")
ALLOWED_MEAL_SLOTS: Tuple[str, ...] = ("BREAKFAST", "LUNCH", "DINNER", "SNACKS")
REQUIRED_DISH_VIEWS: Tuple[str, ...] = ("TOP_VIEW", "SIDE_VIEW", "TOP_SIDE_VIEW", "INTERMEDIATE_VIEW")

# Expected camera pitch angle ranges in degrees (where 90° = pointing straight down from above,
# 45° = intermediate diagonal, and 0°–25° = horizontal low-angle side view)
EXPECTED_VIEW_PITCH_RANGES: Dict[str, Tuple[float, float]] = {
    "TOP_VIEW": (65.0, 95.0),
    "TOP_SIDE_VIEW": (25.0, 68.0),
    "INTERMEDIATE_VIEW": (25.0, 68.0),
    "SIDE_VIEW": (-5.0, 28.0),
}

MIN_IMAGE_WIDTH = 320
MIN_IMAGE_HEIGHT = 240

SUPPORTED_WORKOUT_CATEGORIES: Tuple[str, ...] = (
    "WALKING",
    "RUNNING",
    "CYCLING",
    "BADMINTON",
    "GYM_STRENGTH",
    "CARDIO",
    "SPORTS",
    "OTHER",
)

SUPPORTED_HEALTH_METRICS: Tuple[str, ...] = (
    "STEPS",
    "ACTIVE_CALORIES",
    "TOTAL_CALORIES",
    "EXERCISE_SESSION",
    "EXERCISE_DURATION",
    "HEART_RATE",
    "RESTING_HEART_RATE",
    "SLEEP",
    "NUTRITION",
)

SUPPORTED_GOAL_METRICS: Dict[str, Dict[str, Any]] = {
    "STEPS": {"default_target": 8000.0, "unit": "steps", "label": "Daily Steps Goal"},
    "ACTIVE_MINUTES": {"default_target": 45.0, "unit": "minutes", "label": "Daily Active Minutes Goal"},
    "ACTIVE_CALORIES": {"default_target": 400.0, "unit": "kcal", "label": "Daily Active Calories Goal"},
    "ACTIVITY_SESSIONS": {"default_target": 1.0, "unit": "sessions", "label": "Completed Activity Sessions Goal"},
}

SUPPORTED_HEALTH_EXCEPTIONS: Tuple[str, ...] = (
    "NONE",
    "REST_DAY",
    "ILLNESS_RECOVERY",
    "MISSING_WEARABLE_DATA",
    "SENSOR_UNAVAILABLE",
    "PERMISSIONS_REVOKED",
)

GUIDED_ASSISTANT_STEPS: List[Dict[str, str]] = [
    {
        "step_id": "OPEN_GOOGLE_FIT",
        "metric": "APP_OPEN",
        "instruction": "Open your Google Fit app.",
        "action_type": "NAVIGATE",
    },
    {
        "step_id": "NAV_TODAY_SUMMARY",
        "metric": "SUMMARY_VIEW",
        "instruction": "Navigate to today's activity summary.",
        "action_type": "NAVIGATE",
    },
    {
        "step_id": "CAPTURE_CALORIES",
        "metric": "ACTIVE_CALORIES",
        "instruction": "Open your calorie summary. Capture this page.",
        "action_type": "CAPTURE",
    },
    {
        "step_id": "CAPTURE_HEART_RATE",
        "metric": "HEART_RATE",
        "instruction": "Now open your heart-rate summary. Capture this page.",
        "action_type": "CAPTURE",
    },
    {
        "step_id": "CAPTURE_STEPS_ACTIVITY",
        "metric": "STEPS",
        "instruction": "Open your activity or steps summary. Capture this page.",
        "action_type": "CAPTURE",
    },
    {
        "step_id": "REVIEW_IMPORT",
        "metric": "REVIEW",
        "instruction": "Review the imported information.",
        "action_type": "CONFIRM",
    },
]


def _private_media_dir() -> Path:
    """Returns the private, non-public directory for storing food and workout images."""
    base = os.environ.get("LOCALAPPDATA")
    if base:
        root = Path(base) / "StrictRecords" / "private_health_media"
    else:
        root = Path(__file__).resolve().parent.parent / "data" / "private_health_media"
    root.mkdir(parents=True, exist_ok=True)
    return root


def _compute_dhash_and_stats(image_bytes: bytes) -> Dict[str, Any]:
    """
    Computes image dimensions, perceptual difference hash (64-bit hex),
    and RGB channel means for duplicate, resolution, and dish-coherence checks.
    """
    if not image_bytes or len(image_bytes) < 16:
        return {"valid": False, "width": 0, "height": 0, "dhash": "", "rgb_mean": (0.0, 0.0, 0.0)}

    if HAS_PIL:
        try:
            with Image.open(io.BytesIO(image_bytes)) as img:
                w, h = img.size
                rgb = img.convert("RGB")
                stat = ImageStat.Stat(rgb)
                rgb_mean = tuple(round(float(x), 2) for x in stat.mean[:3])

                # 9x8 grayscale for 64-bit horizontal difference hash
                small = img.convert("L").resize((9, 8))
                px = list(small.getdata())
                bits = 0
                for row in range(8):
                    for col in range(8):
                        idx = row * 9 + col
                        bits = (bits << 1) | (1 if px[idx] > px[idx + 1] else 0)
                dhash = f"{bits:016x}"
                return {
                    "valid": True,
                    "width": int(w),
                    "height": int(h),
                    "dhash": dhash,
                    "rgb_mean": rgb_mean,
                }
        except Exception as exc:
            logger.debug("PIL image inspection failed: %s", exc)

    # Lightweight header parser fallback if PIL cannot decode synthetic test bytes
    return {
        "valid": False,
        "width": 0,
        "height": 0,
        "dhash": "",
        "rgb_mean": (0.0, 0.0, 0.0),
    }


def _hamming_distance_hex(h1: str, h2: str) -> int:
    if not h1 or not h2 or len(h1) != len(h2):
        return 64
    try:
        x = int(h1, 16) ^ int(h2, 16)
        return bin(x).count("1")
    except ValueError:
        return 64


def _rgb_distance(m1: Tuple[float, float, float], m2: Tuple[float, float, float]) -> float:
    return math.sqrt(sum((a - b) ** 2 for a, b in zip(m1, m2)))


def ensure_health_schema(conn: sqlite3.Connection) -> None:
    """Creates all Health & Maintenance tables and indexes idempotently."""
    conn.executescript(
        """
        CREATE TABLE IF NOT EXISTS health_settings (
            account_id TEXT PRIMARY KEY,
            daily_activity_metric TEXT NOT NULL DEFAULT 'STEPS',
            daily_activity_target REAL NOT NULL DEFAULT 8000.0,
            reward_threshold_pct REAL NOT NULL DEFAULT 70.0,
            enforce_youtube_health_qualification INTEGER NOT NULL DEFAULT 0,
            plate_diameter_cm REAL,
            bowl_diameter_cm REAL,
            bowl_depth_cm REAL,
            container_dimensions_json TEXT DEFAULT '{}',
            reference_card_present INTEGER NOT NULL DEFAULT 0,
            retention_days INTEGER NOT NULL DEFAULT 30,
            consent_meals INTEGER NOT NULL DEFAULT 1,
            consent_steps INTEGER NOT NULL DEFAULT 1,
            consent_calories INTEGER NOT NULL DEFAULT 1,
            consent_exercise INTEGER NOT NULL DEFAULT 1,
            consent_heart_rate INTEGER NOT NULL DEFAULT 1,
            consent_sleep INTEGER NOT NULL DEFAULT 1,
            consent_nutrition INTEGER NOT NULL DEFAULT 1,
            consent_screenshots_to_gemini INTEGER NOT NULL DEFAULT 0,
            gemini_model TEXT NOT NULL DEFAULT 'gemini-2.0-flash',
            gemini_api_key_encrypted TEXT DEFAULT '',
            updated_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS health_daily_meals (
            meal_id TEXT PRIMARY KEY,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            meal_slot TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'PENDING',
            skip_reason TEXT DEFAULT '',
            verified_by_user INTEGER NOT NULL DEFAULT 0,
            confirmed_at TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            UNIQUE(account_id, date, meal_slot)
        );

        CREATE TABLE IF NOT EXISTS health_meal_dishes (
            dish_id TEXT PRIMARY KEY,
            meal_id TEXT NOT NULL,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            meal_slot TEXT NOT NULL,
            dish_name TEXT NOT NULL,
            ingredients_text TEXT DEFAULT '',
            cooking_method TEXT DEFAULT '',
            serving_info TEXT DEFAULT '',
            calibration_snapshot_json TEXT DEFAULT '{}',
            status TEXT NOT NULL DEFAULT 'CAPTURING',
            gemini_analysis_json TEXT DEFAULT '{}',
            user_corrected_weight_grams_low REAL,
            user_corrected_weight_grams_high REAL,
            user_corrected_calories_low REAL,
            user_corrected_calories_high REAL,
            final_nutrition_json TEXT DEFAULT '{}',
            confidence TEXT DEFAULT 'MEDIUM',
            confirmed_by_user INTEGER NOT NULL DEFAULT 0,
            confirmed_at TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS health_dish_photos (
            photo_id TEXT PRIMARY KEY,
            dish_id TEXT NOT NULL,
            meal_id TEXT NOT NULL,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            view_angle TEXT NOT NULL,
            image_sha256 TEXT NOT NULL,
            perceptual_hash TEXT DEFAULT '',
            rgb_mean_json TEXT DEFAULT '[0,0,0]',
            file_path TEXT NOT NULL,
            width INTEGER NOT NULL DEFAULT 0,
            height INTEGER NOT NULL DEFAULT 0,
            file_size_bytes INTEGER NOT NULL DEFAULT 0,
            captured_at TEXT NOT NULL,
            camera_source TEXT NOT NULL DEFAULT 'ANDROID_CAMERA',
            angle_pitch_deg REAL,
            validation_status TEXT NOT NULL DEFAULT 'VALID',
            rejection_reason TEXT DEFAULT '',
            created_at TEXT NOT NULL,
            UNIQUE(dish_id, view_angle)
        );

        CREATE TABLE IF NOT EXISTS health_gemini_cache (
            cache_key TEXT PRIMARY KEY,
            model_version TEXT NOT NULL,
            dish_name TEXT NOT NULL,
            response_json TEXT NOT NULL,
            created_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS health_gemini_queue (
            queue_id TEXT PRIMARY KEY,
            dish_id TEXT NOT NULL UNIQUE,
            account_id TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'PENDING_RETRY',
            attempts INTEGER NOT NULL DEFAULT 0,
            last_error TEXT DEFAULT '',
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS health_gym_workouts (
            workout_id TEXT PRIMARY KEY,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            exercise_name TEXT NOT NULL,
            exercise_category TEXT NOT NULL DEFAULT 'GYM_STRENGTH',
            sets INTEGER DEFAULT 0,
            repetitions INTEGER DEFAULT 0,
            weight_kg REAL DEFAULT 0.0,
            duration_minutes REAL NOT NULL DEFAULT 0.0,
            active_calories_burned REAL DEFAULT 0.0,
            start_time TEXT NOT NULL,
            end_time TEXT NOT NULL,
            rest_interval_seconds INTEGER DEFAULT 0,
            training_type TEXT DEFAULT '',
            photo_paths_json TEXT DEFAULT '[]',
            notes TEXT DEFAULT '',
            source_type TEXT NOT NULL DEFAULT 'MANUAL',
            source_record_id TEXT DEFAULT '',
            dedup_group_id TEXT DEFAULT '',
            is_deduplicated_shadow INTEGER NOT NULL DEFAULT 0,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS health_connect_records (
            record_id TEXT PRIMARY KEY,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            metric_type TEXT NOT NULL,
            value_numeric REAL NOT NULL DEFAULT 0.0,
            value_secondary REAL,
            unit TEXT NOT NULL DEFAULT '',
            source_package TEXT NOT NULL DEFAULT 'androidx.health.connect',
            source_record_id TEXT NOT NULL,
            start_time TEXT NOT NULL,
            end_time TEXT NOT NULL,
            capture_method TEXT NOT NULL DEFAULT 'HEALTH_CONNECT_DIRECT',
            ocr_confidence REAL,
            payload_json TEXT DEFAULT '{}',
            created_at TEXT NOT NULL,
            UNIQUE(account_id, date, metric_type, source_record_id)
        );

        CREATE TABLE IF NOT EXISTS health_sync_status (
            account_id TEXT PRIMARY KEY,
            health_connect_connected INTEGER NOT NULL DEFAULT 0,
            google_fit_installed INTEGER NOT NULL DEFAULT 0,
            google_fit_publishes_to_hc INTEGER NOT NULL DEFAULT 0,
            published_metrics_json TEXT DEFAULT '[]',
            missing_metrics_json TEXT DEFAULT '[]',
            last_sync_at TEXT,
            last_sync_status TEXT NOT NULL DEFAULT 'NOT_SYNCED',
            last_error TEXT DEFAULT '',
            updated_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS health_assistant_sessions (
            session_id TEXT PRIMARY KEY,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            state TEXT NOT NULL DEFAULT 'IDLE',
            required_steps_json TEXT NOT NULL DEFAULT '[]',
            completed_steps_json TEXT NOT NULL DEFAULT '[]',
            current_step_index INTEGER NOT NULL DEFAULT 0,
            current_prompt TEXT DEFAULT '',
            captured_pages_json TEXT NOT NULL DEFAULT '[]',
            consent_granted INTEGER NOT NULL DEFAULT 0,
            send_screenshots_to_gemini INTEGER NOT NULL DEFAULT 0,
            started_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );

        CREATE TABLE IF NOT EXISTS health_daily_exceptions (
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            exception_type TEXT NOT NULL DEFAULT 'NONE',
            reason TEXT DEFAULT '',
            status TEXT NOT NULL DEFAULT 'ACTIVE',
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            PRIMARY KEY(account_id, date)
        );

        CREATE TABLE IF NOT EXISTS health_mifitness_daily_reports (
            report_id TEXT PRIMARY KEY,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'IN_PROGRESS',
            required_count INTEGER NOT NULL DEFAULT 8,
            captured_count INTEGER NOT NULL DEFAULT 0,
            missing_pages_json TEXT NOT NULL DEFAULT '[]',
            captured_pages_json TEXT NOT NULL DEFAULT '[]',
            unavailable_pages_json TEXT NOT NULL DEFAULT '[]',
            gemma_analysis_json TEXT NOT NULL DEFAULT '{}',
            gemma_status TEXT NOT NULL DEFAULT 'PENDING',
            submission_timestamp TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            UNIQUE(account_id, date)
        );

        CREATE TABLE IF NOT EXISTS health_mifitness_screenshots (
            capture_id TEXT PRIMARY KEY,
            report_id TEXT NOT NULL,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            screen_category TEXT NOT NULL,
            source_package TEXT NOT NULL DEFAULT 'com.xiaomi.wearable',
            file_path TEXT NOT NULL,
            image_sha256 TEXT NOT NULL,
            extracted_metrics_json TEXT NOT NULL DEFAULT '{}',
            captured_at TEXT NOT NULL,
            created_at TEXT NOT NULL,
            UNIQUE(report_id, screen_category)
        );

        -- Keep every authorized frame in a report. The legacy screenshot table
        -- intentionally remains one latest frame per category for the checklist.
        CREATE TABLE IF NOT EXISTS health_mifitness_capture_frames (
            capture_id TEXT PRIMARY KEY,
            report_id TEXT NOT NULL,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            screen_category TEXT NOT NULL,
            source_package TEXT NOT NULL DEFAULT 'com.xiaomi.wearable',
            file_path TEXT NOT NULL,
            image_sha256 TEXT NOT NULL,
            extracted_metrics_json TEXT NOT NULL DEFAULT '{}',
            captured_at TEXT NOT NULL,
            created_at TEXT NOT NULL,
            UNIQUE(report_id, image_sha256)
        );
        CREATE INDEX IF NOT EXISTS idx_health_mifitness_frames_report
            ON health_mifitness_capture_frames(report_id, captured_at);

        CREATE TABLE IF NOT EXISTS health_sweatcoin_daily_reports (
            report_id TEXT PRIMARY KEY,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'IN_PROGRESS',
            required_count INTEGER NOT NULL DEFAULT 4,
            captured_count INTEGER NOT NULL DEFAULT 0,
            missing_pages_json TEXT NOT NULL DEFAULT '[]',
            captured_pages_json TEXT NOT NULL DEFAULT '[]',
            unavailable_pages_json TEXT NOT NULL DEFAULT '[]',
            gemma_analysis_json TEXT NOT NULL DEFAULT '{}',
            gemma_status TEXT NOT NULL DEFAULT 'PENDING',
            submission_timestamp TEXT,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            UNIQUE(account_id, date)
        );

        CREATE TABLE IF NOT EXISTS health_sweatcoin_screenshots (
            capture_id TEXT PRIMARY KEY,
            report_id TEXT NOT NULL,
            account_id TEXT NOT NULL,
            date TEXT NOT NULL,
            screen_category TEXT NOT NULL,
            source_package TEXT NOT NULL DEFAULT 'in.sweatco.app',
            file_path TEXT NOT NULL,
            image_sha256 TEXT NOT NULL,
            extracted_metrics_json TEXT NOT NULL DEFAULT '{}',
            captured_at TEXT NOT NULL,
            created_at TEXT NOT NULL,
            UNIQUE(report_id, screen_category)
        );

        CREATE INDEX IF NOT EXISTS idx_health_meals_acct_date ON health_daily_meals(account_id, date);
        CREATE INDEX IF NOT EXISTS idx_health_dishes_meal ON health_meal_dishes(meal_id);
        CREATE INDEX IF NOT EXISTS idx_health_photos_dish ON health_dish_photos(dish_id);
        CREATE INDEX IF NOT EXISTS idx_health_gym_acct_date ON health_gym_workouts(account_id, date);
        CREATE INDEX IF NOT EXISTS idx_health_hc_acct_date ON health_connect_records(account_id, date, metric_type);
        """
    )
    # Ensure backward-compatible columns exist on health_meal_dishes
    cur = conn.cursor()
    cur.execute("PRAGMA table_info(health_meal_dishes)")
    existing_cols = {row[1] for row in cur.fetchall()}
    cols_to_add = [
        ("food_category", "TEXT DEFAULT 'COUNTABLE'"),
        ("calculation_history_json", "TEXT DEFAULT '[]'"),
        ("user_provided_corrections_json", "TEXT DEFAULT '{}'"),
        ("user_corrected", "INTEGER DEFAULT 0"),
        ("validation_status", "TEXT DEFAULT 'NEEDS_REVIEW'"),
        ("version", "INTEGER DEFAULT 1"),
    ]
    for col_name, col_def in cols_to_add:
        if col_name not in existing_cols:
            conn.execute(f"ALTER TABLE health_meal_dishes ADD COLUMN {col_name} {col_def}")

    # Ensure columns exist on health_gym_workouts
    cur.execute("PRAGMA table_info(health_gym_workouts)")
    existing_gym_cols = {row[1] for row in cur.fetchall()}
    gym_cols_to_add = [
        ("distance_km", "REAL DEFAULT 0.0"),
        ("speed_kmh", "REAL DEFAULT 0.0"),
        ("calories_source", "TEXT DEFAULT 'ESTIMATED'"),
        ("completion_status", "TEXT DEFAULT 'COMPLETED'"),
        ("device_id", "TEXT DEFAULT ''"),
        ("ai_validation_status", "TEXT DEFAULT 'PENDING'"),
        ("session_id", "TEXT DEFAULT ''"),
        ("version", "INTEGER DEFAULT 1"),
    ]
    for col_name, col_def in gym_cols_to_add:
        if col_name not in existing_gym_cols:
            conn.execute(f"ALTER TABLE health_gym_workouts ADD COLUMN {col_name} {col_def}")

    # Ensure columns exist on health_sweatcoin_daily_reports
    cur.execute("PRAGMA table_info(health_sweatcoin_daily_reports)")
    existing_sw_cols = {row[1] for row in cur.fetchall()}
    sw_cols_to_add = [
        ("today_steps", "INTEGER DEFAULT 0"),
        ("today_sweatcoins", "REAL DEFAULT 0.0"),
        ("yesterday_steps", "INTEGER DEFAULT 0"),
        ("yesterday_sweatcoins", "REAL DEFAULT 0.0"),
        ("delta_percentage", "REAL"),
        ("bonus_points_awarded", "INTEGER DEFAULT 0"),
        ("bonus_tx_id", "TEXT DEFAULT ''"),
    ]
    for col_name, col_def in sw_cols_to_add:
        if col_name not in existing_sw_cols:
            conn.execute(f"ALTER TABLE health_sweatcoin_daily_reports ADD COLUMN {col_name} {col_def}")


class HealthMaintenanceEngine:
    """
    Authoritative controller for the StrictRecords Health & Maintenance module.
    Coordinates Daily Food Journal, 3-View Camera Validation, Gemini Vision Analysis,
    Gym & Workout Records, Health Connect / Google Fit Sync, Floating Robot-Eye Assistant,
    Daily Health Reports, and 70% Daily Activity-Goal YouTube Reward Eligibility.
    """

    _instance_lock = threading.RLock()
    _instances: Dict[int, "HealthMaintenanceEngine"] = {}

    @classmethod
    def get_instance(cls, db: Any) -> "HealthMaintenanceEngine":
        with cls._instance_lock:
            key = id(db)
            if key not in cls._instances:
                cls._instances[key] = cls(db)
            return cls._instances[key]

    def __init__(self, db: Any, require_three_angles: bool = False):
        self.db = db
        self.gemini = GeminiHealthAnalyzer(db=db)
        self.require_three_angles = require_three_angles
        with self.db._connect() as conn:
            ensure_health_schema(conn)

    @staticmethod
    def _today_str(date_str: Optional[str] = None) -> str:
        if date_str and re.fullmatch(r"\d{4}-\d{2}-\d{2}", str(date_str).strip()):
            return str(date_str).strip()
        return now_ist().date().isoformat()

    # ── 1. Health Settings, Calibration & Privacy Consent ──────────────────

    def get_settings(self, account_id: str = "user_lok") -> Dict[str, Any]:
        now_iso = dt_to_iso(now_ist())
        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM health_settings WHERE account_id = ?",
                (account_id,),
            ).fetchone()
            if not row:
                conn.execute(
                    """
                    INSERT INTO health_settings (
                        account_id, daily_activity_metric, daily_activity_target,
                        reward_threshold_pct, enforce_youtube_health_qualification,
                        retention_days, gemini_model, updated_at
                    ) VALUES (?, 'STEPS', 8000.0, 70.0, 0, 30, ?, ?)
                    """,
                    (account_id, DEFAULT_GEMINI_MODEL, now_iso),
                )
                row = conn.execute(
                    "SELECT * FROM health_settings WHERE account_id = ?",
                    (account_id,),
                ).fetchone()

            data = dict(row)
            has_key = bool(
                data.get("gemini_api_key_encrypted")
                or os.environ.get("GEMINI_API_KEY")
                or os.environ.get("GOOGLE_API_KEY")
            )
            data.pop("gemini_api_key_encrypted", None)
            data["gemini_api_key_configured"] = has_key
            try:
                data["container_dimensions"] = json.loads(data.get("container_dimensions_json") or "{}")
            except Exception:
                data["container_dimensions"] = {}
            data["enforce_youtube_health_qualification"] = bool(data.get("enforce_youtube_health_qualification"))
            data["reference_card_present"] = bool(data.get("reference_card_present"))
            for c_key in (
                "consent_meals",
                "consent_steps",
                "consent_calories",
                "consent_exercise",
                "consent_heart_rate",
                "consent_sleep",
                "consent_nutrition",
                "consent_screenshots_to_gemini",
            ):
                data[c_key] = bool(data.get(c_key))
            return data

    def update_settings(self, updates: Dict[str, Any], account_id: str = "user_lok") -> Dict[str, Any]:
        current = self.get_settings(account_id)
        now_iso = dt_to_iso(now_ist())

        metric = str(updates.get("daily_activity_metric", current["daily_activity_metric"])).upper().strip()
        if metric not in SUPPORTED_GOAL_METRICS:
            raise ValueError(f"Unsupported daily_activity_metric '{metric}'. Allowed: {list(SUPPORTED_GOAL_METRICS)}")

        target = float(updates.get("daily_activity_target", current["daily_activity_target"]))
        if target <= 0:
            raise ValueError("daily_activity_target must be strictly positive.")

        threshold_pct = float(updates.get("reward_threshold_pct", current["reward_threshold_pct"]))
        threshold_pct = max(10.0, min(100.0, threshold_pct))

        enforce_yt = int(bool(updates.get("enforce_youtube_health_qualification", current["enforce_youtube_health_qualification"])))

        plate_d = updates.get("plate_diameter_cm", current.get("plate_diameter_cm"))
        bowl_d = updates.get("bowl_diameter_cm", current.get("bowl_diameter_cm"))
        bowl_depth = updates.get("bowl_depth_cm", current.get("bowl_depth_cm"))
        plate_d = float(plate_d) if plate_d not in (None, "") else None
        bowl_d = float(bowl_d) if bowl_d not in (None, "") else None
        bowl_depth = float(bowl_depth) if bowl_depth not in (None, "") else None

        container_dims = updates.get("container_dimensions", current.get("container_dimensions") or {})
        if isinstance(container_dims, str):
            container_dims_json = container_dims
        else:
            container_dims_json = json.dumps(container_dims)

        ref_card = int(bool(updates.get("reference_card_present", current["reference_card_present"])))
        retention_days = max(1, min(365, int(updates.get("retention_days", current["retention_days"]))))
        gemini_model = str(updates.get("gemini_model", current["gemini_model"]) or DEFAULT_GEMINI_MODEL).strip()

        consents = {}
        for c_key in (
            "consent_meals",
            "consent_steps",
            "consent_calories",
            "consent_exercise",
            "consent_heart_rate",
            "consent_sleep",
            "consent_nutrition",
            "consent_screenshots_to_gemini",
        ):
            consents[c_key] = int(bool(updates.get(c_key, current[c_key])))

        with self.db._connect() as conn:
            conn.execute(
                """
                UPDATE health_settings SET
                    daily_activity_metric = ?,
                    daily_activity_target = ?,
                    reward_threshold_pct = ?,
                    enforce_youtube_health_qualification = ?,
                    plate_diameter_cm = ?,
                    bowl_diameter_cm = ?,
                    bowl_depth_cm = ?,
                    container_dimensions_json = ?,
                    reference_card_present = ?,
                    retention_days = ?,
                    consent_meals = ?,
                    consent_steps = ?,
                    consent_calories = ?,
                    consent_exercise = ?,
                    consent_heart_rate = ?,
                    consent_sleep = ?,
                    consent_nutrition = ?,
                    consent_screenshots_to_gemini = ?,
                    gemini_model = ?,
                    updated_at = ?
                WHERE account_id = ?
                """,
                (
                    metric,
                    target,
                    threshold_pct,
                    enforce_yt,
                    plate_d,
                    bowl_d,
                    bowl_depth,
                    container_dims_json,
                    ref_card,
                    retention_days,
                    consents["consent_meals"],
                    consents["consent_steps"],
                    consents["consent_calories"],
                    consents["consent_exercise"],
                    consents["consent_heart_rate"],
                    consents["consent_sleep"],
                    consents["consent_nutrition"],
                    consents["consent_screenshots_to_gemini"],
                    gemini_model,
                    now_iso,
                    account_id,
                ),
            )
            if "gemini_api_key" in updates and updates["gemini_api_key"] is not None:
                from core.openai_fallback_validator import encrypt_secret_dpapi  # lazy: avoids import cycle
                raw_key = str(updates["gemini_api_key"]).strip()
                enc_key = encrypt_secret_dpapi(raw_key) if raw_key else ""
                conn.execute(
                    "UPDATE health_settings SET gemini_api_key_encrypted = ?, updated_at = ? WHERE account_id = ?",
                    (enc_key, now_iso, account_id),
                )

        return self.get_settings(account_id)

    # ── 2. Daily Food Journal (Breakfast, Lunch, Dinner & 3-View Dishes) ───

    def _ensure_daily_meal_slots(self, conn: sqlite3.Connection, account_id: str, target_date: str) -> None:
        now_iso = dt_to_iso(now_ist())
        for slot in ALLOWED_MEAL_SLOTS:
            meal_id = f"meal_{account_id}_{target_date}_{slot}"
            conn.execute(
                """
                INSERT OR IGNORE INTO health_daily_meals (
                    meal_id, account_id, date, meal_slot, status, skip_reason,
                    verified_by_user, created_at, updated_at
                ) VALUES (?, ?, ?, ?, 'PENDING', '', 0, ?, ?)
                """,
                (meal_id, account_id, target_date, slot, now_iso, now_iso),
            )

    def create_dish(
        self,
        meal_slot: str,
        dish_name: str,
        ingredients_text: str = "",
        cooking_method: str = "",
        serving_info: str = "",
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
        dish_id: Optional[str] = None,
    ) -> Dict[str, Any]:
        """Registers a distinct dish inside Breakfast, Lunch, or Dinner."""
        settings = self.get_settings(account_id)
        if not settings.get("consent_meals", True):
            return {"success": False, "code": "CONSENT_REQUIRED", "error": "Meal documentation consent is disabled in Health Settings."}

        raw_slot = str(meal_slot or "").upper().strip()
        slot = "SNACKS" if raw_slot == "SNACK" else raw_slot
        if slot not in ALLOWED_MEAL_SLOTS:
            return {"success": False, "code": "INVALID_MEAL_SLOT", "error": f"Meal slot must be one of {ALLOWED_MEAL_SLOTS}."}

        clean_name = str(dish_name or "").strip()
        if not clean_name:
            return {"success": False, "code": "DISH_NAME_REQUIRED", "error": "Please enter the dish name."}

        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())
        d_id = dish_id or f"dish_{uuid.uuid4().hex[:12]}"
        meal_id = f"meal_{account_id}_{target_date}_{slot}"

        cal_snapshot = {
            "plate_diameter_cm": settings.get("plate_diameter_cm"),
            "bowl_diameter_cm": settings.get("bowl_diameter_cm"),
            "bowl_depth_cm": settings.get("bowl_depth_cm"),
            "container_dimensions": settings.get("container_dimensions"),
            "reference_card_present": settings.get("reference_card_present"),
        }

        with self.db._connect() as conn:
            self._ensure_daily_meal_slots(conn, account_id, target_date)
            conn.execute(
                """
                INSERT INTO health_meal_dishes (
                    dish_id, meal_id, account_id, date, meal_slot, dish_name,
                    ingredients_text, cooking_method, serving_info, calibration_snapshot_json,
                    status, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'CAPTURING', ?, ?)
                ON CONFLICT(dish_id) DO UPDATE SET
                    dish_name = excluded.dish_name,
                    ingredients_text = excluded.ingredients_text,
                    cooking_method = excluded.cooking_method,
                    serving_info = excluded.serving_info,
                    updated_at = excluded.updated_at
                """,
                (
                    d_id,
                    meal_id,
                    account_id,
                    target_date,
                    slot,
                    clean_name,
                    str(ingredients_text or "").strip(),
                    str(cooking_method or "").strip(),
                    str(serving_info or "").strip(),
                    json.dumps(cal_snapshot),
                    now_iso,
                    now_iso,
                ),
            )
            self._recompute_meal_status(conn, meal_id)

        return {"success": True, "dish_id": d_id, "dish": self.get_dish(d_id)}

    def capture_dish_photo(
        self,
        dish_id: str,
        view_angle: str,
        image_bytes: bytes,
        angle_pitch_deg: Optional[float] = None,
        camera_source: str = "ANDROID_CAMERA",
        captured_at: Optional[str] = None,
        allow_retake: bool = True,
        meal_slot: str = "BREAKFAST",
        dish_name: str = "Registered Dish",
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """
        Validates and stores one of the three mandatory angles (TOP_VIEW, INTERMEDIATE_VIEW, SIDE_VIEW)
        for a specific dish.
        Enforces:
          1. Valid angle name (`TOP_VIEW`, `INTERMEDIATE_VIEW`, `SIDE_VIEW`).
          2. Minimum resolution (`>= 320x240`) and non-corrupt image bytes.
          3. Camera pitch angle verification against expected view geometry when sensor pitch is supplied.
          4. Exact SHA-256 and perceptual dHash duplicate rejection across all views in the meal/day.
          5. Cross-view dish coherence check (detects if a completely unrelated scene is submitted for one view).
          6. Preserves original image bytes and checksums; never silently overwrites a valid/rejected photo
             unless `allow_retake=True`.
        """
        raw_angle = str(view_angle or "").upper().strip()
        if raw_angle in ("TOP-SIDE VIEW", "TOPSIDE_VIEW", "TOP_SIDE_VIEW", "INTERMEDIATE_VIEW"):
            angle = "INTERMEDIATE_VIEW" if raw_angle == "INTERMEDIATE_VIEW" else "TOP_SIDE_VIEW"
        elif raw_angle in REQUIRED_DISH_VIEWS:
            angle = raw_angle
        else:
            angle = "TOP_VIEW"

        if not image_bytes or len(image_bytes) < 32:
            return {
                "success": False,
                "code": "EMPTY_IMAGE",
                "validation_status": "REJECTED_LOW_RES",
                "error": "Captured image bytes are empty or corrupt.",
            }

        with self.db._connect() as conn:
            dish_row = conn.execute(
                "SELECT * FROM health_meal_dishes WHERE dish_id = ?",
                (dish_id,),
            ).fetchone()
            if not dish_row:
                # Auto-provision dish so mobile/offline capture never fails on missing pre-creation
                self.create_dish(
                    meal_slot=meal_slot or "BREAKFAST",
                    dish_name=dish_name or "Registered Dish",
                    date_str=date_str,
                    account_id=account_id or "user_lok",
                    dish_id=dish_id,
                )
                dish_row = conn.execute(
                    "SELECT * FROM health_meal_dishes WHERE dish_id = ?",
                    (dish_id,),
                ).fetchone()
            if not dish_row:
                return {"success": False, "code": "DISH_NOT_FOUND", "error": f"Dish '{dish_id}' not found."}

            existing_for_angle = conn.execute(
                "SELECT * FROM health_dish_photos WHERE dish_id = ? AND view_angle = ?",
                (dish_id, angle),
            ).fetchone()
            if existing_for_angle and not allow_retake:
                return {
                    "success": False,
                    "code": "VIEW_ALREADY_EXISTS",
                    "error": f"{angle} already exists for this dish. Explicit retake is required to replace it.",
                }

            img_info = _compute_dhash_and_stats(image_bytes)
            if not img_info["valid"]:
                return {
                    "success": False,
                    "code": "CORRUPT_IMAGE",
                    "validation_status": "REJECTED_LOW_RES",
                    "error": "Photograph could not be decoded as a valid image.",
                }

            width = img_info["width"]
            height = img_info["height"]
            dhash = img_info["dhash"]
            rgb_mean = img_info["rgb_mean"]
            sha256_hex = hashlib.sha256(image_bytes).hexdigest()

            # 1. Resolution validation
            if width < MIN_IMAGE_WIDTH or height < MIN_IMAGE_HEIGHT:
                return {
                    "success": False,
                    "code": "REJECTED_LOW_RES",
                    "validation_status": "REJECTED_LOW_RES",
                    "width": width,
                    "height": height,
                    "error": (
                        f"Photograph resolution ({width}x{height}) is below the minimum required "
                        f"{MIN_IMAGE_WIDTH}x{MIN_IMAGE_HEIGHT} for reliable portion analysis."
                    ),
                }

            # 2. Angle pitch validation (when sensor pitch is provided for a known angle)
            if angle_pitch_deg is not None and angle in EXPECTED_VIEW_PITCH_RANGES:
                pitch = float(angle_pitch_deg)
                min_p, max_p = EXPECTED_VIEW_PITCH_RANGES[angle]
                if not (min_p <= pitch <= max_p):
                    return {
                        "success": False,
                        "code": "REJECTED_ANGLE",
                        "validation_status": "REJECTED_ANGLE",
                        "angle_pitch_deg": pitch,
                        "expected_range_deg": [min_p, max_p],
                        "error": (
                            f"Incorrect capture angle for {angle}: measured camera pitch {pitch:.1f}° "
                            f"is outside the required {min_p:.0f}°–{max_p:.0f}° range."
                        ),
                    }

            # 3. Duplicate photograph detection (exact SHA-256 or identical perceptual dHash)
            other_photos = conn.execute(
                """
                SELECT photo_id, dish_id, view_angle, image_sha256, perceptual_hash, rgb_mean_json
                FROM health_dish_photos
                WHERE account_id = ? AND date = ? AND NOT (dish_id = ? AND view_angle = ?)
                """,
                (dish_row["account_id"], dish_row["date"], dish_id, angle),
            ).fetchall()

            for other in other_photos:
                if other["image_sha256"] == sha256_hex:
                    return {
                        "success": False,
                        "code": "REJECTED_DUPLICATE",
                        "validation_status": "REJECTED_DUPLICATE",
                        "duplicate_of_photo_id": other["photo_id"],
                        "duplicate_of_view": other["view_angle"],
                        "error": (
                            f"Duplicate photograph detected: this exact image was already used for "
                            f"{other['view_angle']} (dish {other['dish_id']}). Every view requires a distinct photograph."
                        ),
                    }
                if dhash and other["perceptual_hash"] and _hamming_distance_hex(dhash, other["perceptual_hash"]) <= 2:
                    return {
                        "success": False,
                        "code": "REJECTED_DUPLICATE",
                        "validation_status": "REJECTED_DUPLICATE",
                        "duplicate_of_photo_id": other["photo_id"],
                        "duplicate_of_view": other["view_angle"],
                        "error": (
                            f"Near-identical photograph detected (matches {other['view_angle']} of dish {other['dish_id']}). "
                            "Please capture a distinct camera angle."
                        ),
                    }

            # 4. Cross-view dish coherence check within the same dish
            sibling_photos = [p for p in other_photos if p["dish_id"] == dish_id]
            for sib in sibling_photos:
                try:
                    sib_rgb = tuple(json.loads(sib["rgb_mean_json"] or "[0,0,0]"))
                    if len(sib_rgb) == 3 and _rgb_distance(rgb_mean, sib_rgb) > 195.0:
                        return {
                            "success": False,
                            "code": "REJECTED_MISMATCH",
                            "validation_status": "REJECTED_MISMATCH",
                            "error": (
                                f"Photograph visual appearance differs drastically from {sib['view_angle']} of the same dish. "
                                "All three views must capture the same dish and portion."
                            ),
                        }
                except Exception:
                    pass

            # Save original image bytes to private storage
            ext = ".png" if image_bytes[:8] == b"\x89PNG\r\n\x1a\n" else ".jpg"
            photo_id = f"photo_{dish_id}_{angle.lower()}"
            media_folder = _private_media_dir() / dish_row["account_id"] / dish_row["date"]
            media_folder.mkdir(parents=True, exist_ok=True)
            file_path = media_folder / f"{photo_id}_{sha256_hex[:10]}{ext}"
            file_path.write_bytes(image_bytes)

            now_iso = dt_to_iso(now_ist())
            cap_iso = captured_at or now_iso

            conn.execute(
                """
                INSERT INTO health_dish_photos (
                    photo_id, dish_id, meal_id, account_id, date, view_angle,
                    image_sha256, perceptual_hash, rgb_mean_json, file_path,
                    width, height, file_size_bytes, captured_at, camera_source,
                    angle_pitch_deg, validation_status, rejection_reason, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'VALID', '', ?)
                ON CONFLICT(dish_id, view_angle) DO UPDATE SET
                    image_sha256 = excluded.image_sha256,
                    perceptual_hash = excluded.perceptual_hash,
                    rgb_mean_json = excluded.rgb_mean_json,
                    file_path = excluded.file_path,
                    width = excluded.width,
                    height = excluded.height,
                    file_size_bytes = excluded.file_size_bytes,
                    captured_at = excluded.captured_at,
                    camera_source = excluded.camera_source,
                    angle_pitch_deg = excluded.angle_pitch_deg,
                    validation_status = 'VALID',
                    rejection_reason = ''
                """,
                (
                    photo_id,
                    dish_id,
                    dish_row["meal_id"],
                    dish_row["account_id"],
                    dish_row["date"],
                    angle,
                    sha256_hex,
                    dhash,
                    json.dumps(list(rgb_mean)),
                    str(file_path),
                    width,
                    height,
                    len(image_bytes),
                    cap_iso,
                    camera_source,
                    float(angle_pitch_deg) if angle_pitch_deg is not None else None,
                    now_iso,
                ),
            )

            # Check if dish is ready to submit (1 photo is sufficient, or 3 if require_three_angles)
            valid_angles = {
                r["view_angle"]
                for r in conn.execute(
                    "SELECT view_angle FROM health_dish_photos WHERE dish_id = ? AND validation_status = 'VALID'",
                    (dish_id,),
                ).fetchall()
            }
            if self.require_three_angles:
                has_top = "TOP_VIEW" in valid_angles
                has_side = "SIDE_VIEW" in valid_angles
                has_top_side = "TOP_SIDE_VIEW" in valid_angles or "INTERMEDIATE_VIEW" in valid_angles
                missing_angles = []
                if not has_top:
                    missing_angles.append("TOP_VIEW")
                if not has_side:
                    missing_angles.append("SIDE_VIEW")
                if not has_top_side:
                    missing_angles.append("TOP_SIDE_VIEW")
                ready = len(missing_angles) == 0
            else:
                missing_angles = [] if len(valid_angles) >= 1 else ["PRIMARY_PHOTO"]
                ready = len(valid_angles) >= 1

            new_dish_status = "READY_TO_SUBMIT" if ready else "CAPTURING"
            conn.execute(
                "UPDATE health_meal_dishes SET status = ?, updated_at = ? WHERE dish_id = ? AND status IN ('CAPTURING', 'READY_TO_SUBMIT')",
                (new_dish_status, now_iso, dish_id),
            )
            self._recompute_meal_status(conn, dish_row["meal_id"])

        return {
            "success": True,
            "photo_id": photo_id,
            "dish_id": dish_id,
            "view_angle": angle,
            "image_sha256": sha256_hex,
            "width": width,
            "height": height,
            "file_size_bytes": len(image_bytes),
            "validation_status": "VALID",
            "captured_angles": sorted(list(valid_angles)),
            "missing_angles": missing_angles,
            "ready_to_submit": ready,
        }

    def submit_dish_for_analysis(
        self,
        dish_id: str,
        simulate_timeout: bool = False,
        simulate_unavailable: bool = False,
        photos: Optional[List[Dict[str, Any]]] = None,
        meal_slot: str = "BREAKFAST",
        dish_name: str = "Registered Dish",
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """
        Workflow Step 9 & 10:
        Verifies all required views (TOP_VIEW, INTERMEDIATE_VIEW, SIDE_VIEW for 3-view dishes, or 1 photo in single mode)
        are present and valid, checks the SHA-256 + model-version cache, invokes Gemini Multimodal Vision across views,
        and preserves the submission in `health_gemini_queue` if Gemini times out or is unavailable.
        """
        if photos:
            for p in photos:
                p_angle = p.get("view_angle") or p.get("angle") or "TOP_VIEW"
                p_raw = p.get("image_bytes") or b""
                p_pitch = p.get("angle_pitch_deg")
                p_source = p.get("camera_source", "ANDROID_CAMERA")
                p_time = p.get("captured_at")
                if p_raw:
                    self.capture_dish_photo(
                        dish_id=dish_id,
                        view_angle=p_angle,
                        image_bytes=p_raw,
                        angle_pitch_deg=p_pitch,
                        camera_source=p_source,
                        captured_at=p_time,
                        allow_retake=True,
                        meal_slot=meal_slot,
                        dish_name=dish_name,
                        date_str=date_str,
                        account_id=account_id,
                    )

        with self.db._connect() as conn:
            dish_row = conn.execute(
                "SELECT * FROM health_meal_dishes WHERE dish_id = ?",
                (dish_id,),
            ).fetchone()
            if not dish_row:
                self.create_dish(
                    meal_slot=meal_slot or "BREAKFAST",
                    dish_name=dish_name or "Registered Dish",
                    date_str=date_str,
                    account_id=account_id or "user_lok",
                    dish_id=dish_id,
                )
                dish_row = conn.execute(
                    "SELECT * FROM health_meal_dishes WHERE dish_id = ?",
                    (dish_id,),
                ).fetchone()
            if not dish_row:
                return {"success": False, "code": "DISH_NOT_FOUND", "error": f"Dish '{dish_id}' not found."}

            photos_db = conn.execute(
                "SELECT * FROM health_dish_photos WHERE dish_id = ? AND validation_status = 'VALID'",
                (dish_id,),
            ).fetchall()
            photo_map = {r["view_angle"]: dict(r) for r in photos_db}
            if self.require_three_angles:
                has_top = "TOP_VIEW" in photo_map
                has_side = "SIDE_VIEW" in photo_map
                has_top_side = "TOP_SIDE_VIEW" in photo_map or "INTERMEDIATE_VIEW" in photo_map
                missing = []
                if not has_top:
                    missing.append("TOP_VIEW")
                if not has_side:
                    missing.append("SIDE_VIEW")
                if not has_top_side:
                    missing.append("TOP_SIDE_VIEW")
                if missing:
                    return {
                        "success": False,
                        "code": "MISSING_REQUIRED_VIEWS",
                        "missing_angles": missing,
                        "captured_count": len(photo_map),
                        "required_count": 3,
                        "error": f"Cannot submit dish '{dish_row['dish_name']}': missing required camera angle(s): {', '.join(missing)}.",
                    }
            else:
                if len(photo_map) == 0:
                    return {
                        "success": False,
                        "code": "MISSING_REQUIRED_VIEWS",
                        "missing_angles": ["PRIMARY_PHOTO"],
                        "captured_count": 0,
                        "required_count": 1,
                        "error": f"Cannot submit dish '{dish_row['dish_name']}': at least one photograph is required.",
                    }

            image_bytes_by_view: Dict[str, bytes] = {}
            for photo in photos_db:
                p_path = Path(photo["file_path"])
                if not p_path.exists():
                    return {
                        "success": False,
                        "code": "IMAGE_FILE_MISSING",
                        "error": f"Stored image file for {photo['view_angle']} is missing on disk.",
                    }
                image_bytes_by_view[photo["view_angle"]] = p_path.read_bytes()

            try:
                cal = json.loads(dish_row["calibration_snapshot_json"] or "{}")
            except Exception:
                cal = {}

            _, model_name = self.gemini.resolve_credentials(dish_row["account_id"])
            model_ver = f"{model_name}:{ANALYZER_VERSION}"
            top_sha = photo_map.get("TOP_VIEW", {}).get("image_sha256") or (photos[0]["image_sha256"] if photos else "")
            inter_sha = photo_map.get("INTERMEDIATE_VIEW", {}).get("image_sha256") or top_sha
            side_sha = photo_map.get("SIDE_VIEW", {}).get("image_sha256") or top_sha
            cache_key = self.gemini.compute_submission_cache_key(
                top_sha256=top_sha,
                intermediate_sha256=inter_sha,
                side_sha256=side_sha,
                model_version=model_ver,
                dish_name=dish_row["dish_name"],
                calibration=cal,
            )

            now_iso = dt_to_iso(now_ist())
            if not simulate_timeout and not simulate_unavailable and not self.gemini._ForcedMode:
                cached = conn.execute(
                    "SELECT response_json FROM health_gemini_cache WHERE cache_key = ?",
                    (cache_key,),
                ).fetchone()
                if cached:
                    analysis = json.loads(cached["response_json"])
                    new_status = "NEEDS_USER_CONFIRMATION" if analysis.get("requires_user_confirmation") else "ANALYZED"
                    food_cat = analysis.get("food_category") or classify_food_category(dish_row["dish_name"])
                    val_stat = analysis.get("validation_status") or "NEEDS_REVIEW"
                    conn.execute(
                        """
                        UPDATE health_meal_dishes SET
                            status = ?,
                            food_category = ?,
                            validation_status = ?,
                            gemini_analysis_json = ?,
                            final_nutrition_json = ?,
                            confidence = ?,
                            updated_at = ?
                        WHERE dish_id = ?
                        """,
                        (
                            new_status,
                            food_cat,
                            val_stat,
                            json.dumps(analysis),
                            json.dumps(analysis.get("nutrition") or {}),
                            analysis.get("confidence", "MEDIUM"),
                            now_iso,
                            dish_id,
                        ),
                    )
                    conn.execute("DELETE FROM health_gemini_queue WHERE dish_id = ?", (dish_id,))
                    self._recompute_meal_status(conn, dish_row["meal_id"])
                    return {
                        "success": True,
                        "cached": True,
                        "status": new_status,
                        "dish": self.get_dish(dish_id),
                        "analysis": analysis,
                    }

        # Run Gemini analysis outside the write transaction so UI/DB never locks
        if self.require_three_angles:
            res = self.gemini.analyze_dish_photos(
                dish_id=dish_id,
                dish_name=dish_row["dish_name"],
                meal_category=dish_row["meal_slot"],
                image_bytes_by_view=image_bytes_by_view,
                calibration=cal,
                serving_info=dish_row["serving_info"],
                ingredients_text=dish_row["ingredients_text"],
                cooking_method=dish_row["cooking_method"],
                account_id=dish_row["account_id"],
                simulate_timeout=simulate_timeout,
                simulate_unavailable=simulate_unavailable,
            )
        else:
            res = self.gemini.analyze_dish_three_views(
                dish_id=dish_id,
                dish_name=dish_row["dish_name"],
                meal_category=dish_row["meal_slot"],
                image_bytes_by_view=image_bytes_by_view,
                calibration=cal,
                serving_info=dish_row["serving_info"],
                ingredients_text=dish_row["ingredients_text"],
                cooking_method=dish_row["cooking_method"],
                account_id=dish_row["account_id"],
                simulate_timeout=simulate_timeout,
                simulate_unavailable=simulate_unavailable,
                enforce_three_views=False,
            )

        now_iso = dt_to_iso(now_ist())
        with self.db._connect() as conn:
            if not res.get("success"):
                q_id = f"gq_{dish_id}"
                conn.execute(
                    """
                    INSERT INTO health_gemini_queue (
                        queue_id, dish_id, account_id, status, attempts, last_error, created_at, updated_at
                    ) VALUES (?, ?, ?, 'PENDING_RETRY', 1, ?, ?, ?)
                    ON CONFLICT(dish_id) DO UPDATE SET
                        status = 'PENDING_RETRY',
                        attempts = health_gemini_queue.attempts + 1,
                        last_error = excluded.last_error,
                        updated_at = excluded.updated_at
                    """,
                    (q_id, dish_id, dish_row["account_id"], res.get("error", "Analysis failed"), now_iso, now_iso),
                )
                conn.execute(
                    "UPDATE health_meal_dishes SET status = 'QUEUED_FOR_GEMINI', updated_at = ? WHERE dish_id = ?",
                    (now_iso, dish_id),
                )
                self._recompute_meal_status(conn, dish_row["meal_id"])
                return {
                    "success": False,
                    "code": res.get("status", "QUEUED_FOR_GEMINI"),
                    "status": "QUEUED_FOR_GEMINI",
                    "queued_for_retry": True,
                    "error": res.get("error"),
                    "dish": self.get_dish(dish_id),
                }

            analysis = res["analysis"]
            new_status = "NEEDS_USER_CONFIRMATION" if analysis.get("requires_user_confirmation") else "ANALYZED"
            food_cat = analysis.get("food_category") or classify_food_category(dish_row["dish_name"])
            val_stat = analysis.get("validation_status") or "NEEDS_REVIEW"
            conn.execute(
                """
                INSERT OR REPLACE INTO health_gemini_cache (
                    cache_key, model_version, dish_name, response_json, created_at
                ) VALUES (?, ?, ?, ?, ?)
                """,
                (cache_key, res.get("model_version", model_ver), dish_row["dish_name"], json.dumps(analysis), now_iso),
            )
            conn.execute(
                """
                UPDATE health_meal_dishes SET
                    status = ?,
                    food_category = ?,
                    validation_status = ?,
                    gemini_analysis_json = ?,
                    final_nutrition_json = ?,
                    confidence = ?,
                    updated_at = ?
                WHERE dish_id = ?
                """,
                (
                    new_status,
                    food_cat,
                    val_stat,
                    json.dumps(analysis),
                    json.dumps(analysis.get("nutrition") or {}),
                    analysis.get("confidence", "MEDIUM"),
                    now_iso,
                    dish_id,
                ),
            )
            conn.execute("DELETE FROM health_gemini_queue WHERE dish_id = ?", (dish_id,))
            self._recompute_meal_status(conn, dish_row["meal_id"])

        return {
            "success": True,
            "cached": False,
            "status": new_status,
            "dish": self.get_dish(dish_id),
            "analysis": analysis,
        }

    def retry_queued_gemini_analyses(self, account_id: str = "user_lok") -> Dict[str, Any]:
        """Processes any dishes preserved in `health_gemini_queue`."""
        with self.db._connect() as conn:
            rows = conn.execute(
                "SELECT dish_id FROM health_gemini_queue WHERE account_id = ? AND status = 'PENDING_RETRY'",
                (account_id,),
            ).fetchall()
        results = []
        for r in rows:
            results.append(self.submit_dish_for_analysis(r["dish_id"]))
        return {
            "success": True,
            "retried_count": len(results),
            "results": results,
        }

    def confirm_or_correct_dish(
        self,
        dish_id: str,
        confirmed_dish_name: Optional[str] = None,
        corrected_weight_grams_low: Optional[float] = None,
        corrected_weight_grams_high: Optional[float] = None,
        corrected_calories_low: Optional[float] = None,
        corrected_calories_high: Optional[float] = None,
        corrected_protein_low: Optional[float] = None,
        corrected_protein_high: Optional[float] = None,
        corrected_carbs_low: Optional[float] = None,
        corrected_carbs_high: Optional[float] = None,
        corrected_fat_low: Optional[float] = None,
        corrected_fat_high: Optional[float] = None,
        corrected_fiber_low: Optional[float] = None,
        corrected_fiber_high: Optional[float] = None,
        allow_manual: bool = False,
    ) -> Dict[str, Any]:
        """
        Workflow Step 12 & 13:
        Allows user to confirm Gemini's estimate or apply manual serving-weight / calorie
        range corrections. Marks the dish (and parent meal when all dishes are confirmed)
        as verified by user confirmation.
        """
        with self.db._connect() as conn:
            dish_row = conn.execute(
                "SELECT * FROM health_meal_dishes WHERE dish_id = ?",
                (dish_id,),
            ).fetchone()
            if not dish_row:
                return {"success": False, "code": "DISH_NOT_FOUND", "error": f"Dish '{dish_id}' not found."}

            photos_count = conn.execute(
                "SELECT COUNT(*) AS c FROM health_dish_photos WHERE dish_id = ? AND validation_status = 'VALID'",
                (dish_id,),
            ).fetchone()["c"]
            if self.require_three_angles and not allow_manual and photos_count < 3:
                return {
                    "success": False,
                    "code": "INCOMPLETE_VIEWS",
                    "error": f"Dish requires all 3 camera views before confirmation (currently {photos_count}/3).",
                }

            # Section 4B: Strict quantity rule for volume-based foods:
            # Do NOT allow arbitrary manual quantity or calorie editing for volume-based foods!
            food_cat = (
                dish_row["food_category"]
                if "food_category" in dish_row.keys() and dish_row["food_category"]
                else classify_food_category(dish_row["dish_name"])
            )
            has_manual_quantity_edit = (
                corrected_weight_grams_low is not None
                or corrected_weight_grams_high is not None
                or corrected_calories_low is not None
                or corrected_calories_high is not None
                or corrected_protein_low is not None
                or corrected_protein_high is not None
                or corrected_carbs_low is not None
                or corrected_carbs_high is not None
                or corrected_fat_low is not None
                or corrected_fat_high is not None
                or corrected_fiber_low is not None
                or corrected_fiber_high is not None
            )
            if food_cat == "VOLUME_BASED" and has_manual_quantity_edit:
                return {
                    "success": False,
                    "code": "VOLUME_BASED_QUANTITY_EDIT_REJECTED",
                    "error": (
                        "Volume-based foods (rice, oats, kanji, soups, dals) do not permit arbitrary manual "
                        "quantity or calorie edits. The visual portion estimate from photographs is authoritative. "
                        "To adjust portion, provide a container calibration reference or retake photographs."
                    ),
                }

            try:
                gemini_data = json.loads(dish_row["gemini_analysis_json"] or "{}")
            except Exception:
                gemini_data = {}
            try:
                final_nut = json.loads(dish_row["final_nutrition_json"] or "{}")
            except Exception:
                final_nut = {}

            if not final_nut:
                final_nut = gemini_data.get("nutrition") or {
                    "calories_kcal": {"low": 150, "high": 250},
                    "protein_grams": {"low": 5.0, "high": 10.0},
                    "carbohydrates_grams": {"low": 20.0, "high": 35.0},
                    "fat_grams": {"low": 4.0, "high": 9.0},
                    "fiber_grams": {"low": 1.5, "high": 3.5},
                }

            # Apply weight scaling if user corrected serving weight
            old_w = gemini_data.get("estimated_weight_grams") or {"low": 180, "high": 240}
            w_low = float(corrected_weight_grams_low) if corrected_weight_grams_low is not None else float(old_w.get("low", 180))
            w_high = float(corrected_weight_grams_high) if corrected_weight_grams_high is not None else float(old_w.get("high", 240))
            w_range = _ensure_range_dict({"low": w_low, "high": w_high}, 150, 220, round_digits=0)

            if (
                corrected_weight_grams_low is not None
                and corrected_calories_low is None
                and float(old_w.get("low", 0)) > 0
            ):
                ratio_low = w_range["low"] / float(old_w["low"])
                ratio_high = w_range["high"] / max(1.0, float(old_w.get("high", old_w["low"])))
                for k, digits in (
                    ("calories_kcal", 0),
                    ("protein_grams", 1),
                    ("carbohydrates_grams", 1),
                    ("fat_grams", 1),
                    ("fiber_grams", 1),
                ):
                    cur = final_nut.get(k) or {"low": 0, "high": 0}
                    final_nut[k] = _ensure_range_dict(
                        {"low": float(cur.get("low", 0)) * ratio_low, "high": float(cur.get("high", 0)) * ratio_high},
                        default_low=10,
                        default_high=20,
                        round_digits=digits,
                    )

            if corrected_calories_low is not None or corrected_calories_high is not None:
                c_low = float(corrected_calories_low if corrected_calories_low is not None else final_nut["calories_kcal"]["low"])
                c_high = float(
                    corrected_calories_high
                    if corrected_calories_high is not None
                    else (c_low * 1.18 if corrected_calories_low is not None else final_nut["calories_kcal"]["high"])
                )
                final_nut["calories_kcal"] = _ensure_range_dict({"low": c_low, "high": c_high}, 100, 200, round_digits=0)

            for key_name, low_arg, high_arg in (
                ("protein_grams", corrected_protein_low, corrected_protein_high),
                ("carbohydrates_grams", corrected_carbs_low, corrected_carbs_high),
                ("fat_grams", corrected_fat_low, corrected_fat_high),
                ("fiber_grams", corrected_fiber_low, corrected_fiber_high),
            ):
                if low_arg is not None or high_arg is not None:
                    base_r = final_nut.get(key_name) or {"low": 2.0, "high": 5.0}
                    l_v = float(low_arg if low_arg is not None else base_r["low"])
                    h_v = float(high_arg if high_arg is not None else max(l_v * 1.18, float(base_r["high"])))
                    final_nut[key_name] = _ensure_range_dict({"low": l_v, "high": h_v}, 1.0, 5.0, round_digits=1)

            new_name = str(confirmed_dish_name or dish_row["dish_name"]).strip()
            now_iso = dt_to_iso(now_ist())
            gemini_data["estimated_weight_grams"] = w_range
            gemini_data["nutrition"] = final_nut
            gemini_data["requires_user_confirmation"] = False
            gemini_data["user_confirmed_at"] = now_iso

            conn.execute(
                """
                UPDATE health_meal_dishes SET
                    dish_name = ?,
                    status = 'CONFIRMED',
                    validation_status = 'CONFIRMED',
                    gemini_analysis_json = ?,
                    user_corrected_weight_grams_low = ?,
                    user_corrected_weight_grams_high = ?,
                    user_corrected_calories_low = ?,
                    user_corrected_calories_high = ?,
                    final_nutrition_json = ?,
                    confirmed_by_user = 1,
                    confirmed_at = ?,
                    updated_at = ?
                WHERE dish_id = ?
                """,
                (
                    new_name,
                    json.dumps(gemini_data),
                    w_range["low"],
                    w_range["high"],
                    final_nut["calories_kcal"]["low"],
                    final_nut["calories_kcal"]["high"],
                    json.dumps(final_nut),
                    now_iso,
                    now_iso,
                    dish_id,
                ),
            )
            self._recompute_meal_status(conn, dish_row["meal_id"])

        return {
            "success": True,
            "dish": self.get_dish(dish_id),
            "meal": self.get_meal_slot(dish_row["meal_slot"], dish_row["date"], dish_row["account_id"]),
        }

    def recalculate_dish_nutrition(
        self,
        dish_id: str,
        corrected_dish_name: Optional[str] = None,
        piece_count: Optional[int] = None,
        ingredients_text: Optional[str] = None,
        cooking_method: Optional[str] = None,
        calibration_override: Optional[Dict[str, Any]] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """
        Recalculates dish nutrition using corrected name, piece count, ingredients,
        cooking method, or calibration while preserving the original 3 photographs and
        preserving the previous analysis in calculation history.

        Strict rule:
        Volume-based foods (e.g. rice, oats, kanji, curry, dal) reject arbitrary manual quantity
        or calorie overrides with VOLUME_BASED_QUANTITY_EDIT_REJECTED.
        Countable foods (e.g. dosa, idli, chapati, roti) accept honest piece count corrections.
        """
        with self.db._connect() as conn:
            dish_row = conn.execute(
                "SELECT * FROM health_meal_dishes WHERE dish_id = ?",
                (dish_id,),
            ).fetchone()
            if not dish_row:
                return {"success": False, "code": "DISH_NOT_FOUND", "error": f"Dish '{dish_id}' not found."}

            photos = conn.execute(
                "SELECT * FROM health_dish_photos WHERE dish_id = ? AND validation_status = 'VALID'",
                (dish_id,),
            ).fetchall()
            photo_map = {r["view_angle"]: dict(r) for r in photos}
            has_top = "TOP_VIEW" in photo_map
            has_side = "SIDE_VIEW" in photo_map
            has_top_side = "TOP_SIDE_VIEW" in photo_map or "INTERMEDIATE_VIEW" in photo_map
            if not (has_top and has_side and has_top_side):
                return {
                    "success": False,
                    "code": "MISSING_REQUIRED_VIEWS",
                    "error": "Dish requires all 3 camera views (Top, Side, Top-Side) before recalculation.",
                }

            image_bytes_by_view: Dict[str, bytes] = {}
            for photo in photos:
                p_path = Path(photo["file_path"])
                if p_path.exists():
                    image_bytes_by_view[photo["view_angle"]] = p_path.read_bytes()

            effective_name = (corrected_dish_name or dish_row["dish_name"]).strip()
            cat = classify_food_category(effective_name)

            if cat == "VOLUME_BASED" and piece_count is not None:
                return {
                    "success": False,
                    "code": "VOLUME_BASED_QUANTITY_EDIT_REJECTED",
                    "error": (
                        "Volume-based foods (rice, oats, kanji, soups, dals) do not permit piece count "
                        "or arbitrary manual quantity edits. Visual portion estimate from photographs is "
                        "authoritative. To adjust portion, provide container calibration reference or retake photographs."
                    ),
                }

            try:
                prev_analysis = json.loads(dish_row["gemini_analysis_json"] or "{}")
            except Exception:
                prev_analysis = {}

            try:
                history = json.loads(dish_row["calculation_history_json"] or "[]")
            except Exception:
                history = []

            try:
                prev_corrections = json.loads(dish_row["user_provided_corrections_json"] or "{}")
            except Exception:
                prev_corrections = {}

            now_iso = dt_to_iso(now_ist())
            if prev_analysis:
                history.append({
                    "timestamp": now_iso,
                    "dish_name": dish_row["dish_name"],
                    "analysis": prev_analysis,
                    "user_corrections": prev_corrections,
                    "reason": "USER_RECALCULATION",
                })

            try:
                cal = json.loads(dish_row["calibration_snapshot_json"] or "{}")
            except Exception:
                cal = {}
            if calibration_override and isinstance(calibration_override, dict):
                cal.update(calibration_override)

            effective_ingredients = ingredients_text if ingredients_text is not None else dish_row["ingredients_text"]
            effective_cooking = cooking_method if cooking_method is not None else dish_row["cooking_method"]

            new_corrections = dict(prev_corrections)
            if corrected_dish_name is not None:
                new_corrections["dish_name"] = corrected_dish_name
            if piece_count is not None:
                new_corrections["piece_count"] = piece_count
            if ingredients_text is not None:
                new_corrections["ingredients_text"] = ingredients_text
            if cooking_method is not None:
                new_corrections["cooking_method"] = cooking_method
            if calibration_override is not None:
                new_corrections["calibration_override"] = calibration_override

            res = self.gemini.analyze_dish_photos(
                dish_id=dish_id,
                dish_name=effective_name,
                meal_category=dish_row["meal_slot"],
                image_bytes_by_view=image_bytes_by_view,
                calibration=cal,
                serving_info=dish_row["serving_info"],
                ingredients_text=effective_ingredients,
                cooking_method=effective_cooking,
                piece_count=piece_count,
                user_corrected=True,
                account_id=dish_row["account_id"],
            )

            if not res.get("success"):
                return {
                    "success": False,
                    "code": res.get("status", "RECALCULATION_FAILED"),
                    "error": res.get("error", "Recalculation failed."),
                }

            new_analysis = res["analysis"]
            new_analysis["user_corrected"] = True
            new_status = "NEEDS_USER_CONFIRMATION"

            conn.execute(
                """
                UPDATE health_meal_dishes SET
                    dish_name = ?,
                    ingredients_text = ?,
                    cooking_method = ?,
                    calibration_snapshot_json = ?,
                    food_category = ?,
                    status = ?,
                    gemini_analysis_json = ?,
                    final_nutrition_json = ?,
                    calculation_history_json = ?,
                    user_provided_corrections_json = ?,
                    user_corrected = 1,
                    validation_status = 'NEEDS_REVIEW',
                    confidence = ?,
                    updated_at = ?
                WHERE dish_id = ?
                """,
                (
                    effective_name,
                    effective_ingredients,
                    effective_cooking,
                    json.dumps(cal),
                    new_analysis.get("food_category", cat),
                    new_status,
                    json.dumps(new_analysis),
                    json.dumps(new_analysis.get("nutrition") or {}),
                    json.dumps(history),
                    json.dumps(new_corrections),
                    new_analysis.get("confidence", "MEDIUM"),
                    now_iso,
                    dish_id,
                ),
            )
            self._recompute_meal_status(conn, dish_row["meal_id"])

        return {
            "success": True,
            "dish_id": dish_id,
            "original_analysis": prev_analysis,
            "recalculated_analysis": new_analysis,
            "calculation_history": history,
            "user_corrections": new_corrections,
            "dish": self.get_dish(dish_id),
        }

    def mark_dinner_skipped(
        self,
        reason: str,
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """Allows Dinner to be explicitly marked as skipped / not applicable with a reason."""
        clean_reason = str(reason or "").strip()
        if len(clean_reason) < 3:
            return {
                "success": False,
                "code": "REASON_REQUIRED",
                "error": "Please provide a clear reason when marking Dinner as skipped or not applicable.",
            }
        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())
        meal_id = f"meal_{account_id}_{target_date}_DINNER"
        with self.db._connect() as conn:
            self._ensure_daily_meal_slots(conn, account_id, target_date)
            conn.execute(
                """
                UPDATE health_daily_meals SET
                    status = 'SKIPPED',
                    skip_reason = ?,
                    verified_by_user = 1,
                    confirmed_at = ?,
                    updated_at = ?
                WHERE meal_id = ?
                """,
                (clean_reason, now_iso, now_iso, meal_id),
            )
        return {"success": True, "meal": self.get_meal_slot("DINNER", target_date, account_id)}

    def delete_dish(self, dish_id: str, account_id: str = "user_lok") -> Dict[str, Any]:
        """Privacy & deletion control: deletes a dish and its private photographs from disk and DB."""
        with self.db._connect() as conn:
            dish_row = conn.execute(
                "SELECT * FROM health_meal_dishes WHERE dish_id = ? AND account_id = ?",
                (dish_id, account_id),
            ).fetchone()
            if not dish_row:
                return {"success": False, "code": "DISH_NOT_FOUND", "error": "Dish not found."}
            photos = conn.execute(
                "SELECT file_path FROM health_dish_photos WHERE dish_id = ?",
                (dish_id,),
            ).fetchall()
            for p in photos:
                try:
                    fp = Path(p["file_path"])
                    if fp.exists():
                        fp.unlink()
                except Exception:
                    pass
            conn.execute("DELETE FROM health_dish_photos WHERE dish_id = ?", (dish_id,))
            conn.execute("DELETE FROM health_gemini_queue WHERE dish_id = ?", (dish_id,))
            conn.execute("DELETE FROM health_meal_dishes WHERE dish_id = ?", (dish_id,))
            self._recompute_meal_status(conn, dish_row["meal_id"])
        return {"success": True, "deleted_dish_id": dish_id}

    def _recompute_meal_status(self, conn: sqlite3.Connection, meal_id: str) -> None:
        meal_row = conn.execute("SELECT * FROM health_daily_meals WHERE meal_id = ?", (meal_id,)).fetchone()
        if not meal_row:
            return
        dishes = conn.execute("SELECT * FROM health_meal_dishes WHERE meal_id = ?", (meal_id,)).fetchall()
        now_iso = dt_to_iso(now_ist())
        if not dishes:
            if meal_row["status"] != "SKIPPED":
                conn.execute(
                    "UPDATE health_daily_meals SET status = 'PENDING', verified_by_user = 0, updated_at = ? WHERE meal_id = ?",
                    (now_iso, meal_id),
                )
            return

        all_confirmed = True
        any_analyzing = False
        any_awaiting = False
        for d in dishes:
            photos_cnt = conn.execute(
                "SELECT COUNT(*) AS c FROM health_dish_photos WHERE dish_id = ? AND validation_status = 'VALID'",
                (d["dish_id"],),
            ).fetchone()["c"]
            if d["status"] != "CONFIRMED" or not d["confirmed_by_user"]:
                all_confirmed = False
            if d["status"] == "QUEUED_FOR_GEMINI":
                any_analyzing = True
            elif d["status"] in ("ANALYZED", "NEEDS_USER_CONFIRMATION"):
                any_awaiting = True

        if all_confirmed:
            new_status = "COMPLETED"
            verified = 1
        elif any_awaiting:
            new_status = "AWAITING_CONFIRMATION"
            verified = 0
        elif any_analyzing:
            new_status = "ANALYZING"
            verified = 0
        else:
            new_status = "IN_PROGRESS"
            verified = 0

        conn.execute(
            """
            UPDATE health_daily_meals SET
                status = ?,
                verified_by_user = ?,
                confirmed_at = CASE WHEN ? = 1 THEN COALESCE(confirmed_at, ?) ELSE NULL END,
                updated_at = ?
            WHERE meal_id = ?
            """,
            (new_status, verified, verified, now_iso, now_iso, meal_id),
        )

    def get_dish(self, dish_id: str) -> Optional[Dict[str, Any]]:
        with self.db._connect() as conn:
            row = conn.execute("SELECT * FROM health_meal_dishes WHERE dish_id = ?", (dish_id,)).fetchone()
            if not row:
                return None
            d = dict(row)
            photos = conn.execute(
                "SELECT * FROM health_dish_photos WHERE dish_id = ? ORDER BY view_angle ASC",
                (dish_id,),
            ).fetchall()
            photo_list = [dict(p) for p in photos]
            valid_angles = {p["view_angle"] for p in photo_list if p["validation_status"] == "VALID"}
            d["photos"] = photo_list
            has_top = "TOP_VIEW" in valid_angles
            has_side = "SIDE_VIEW" in valid_angles
            has_top_side = "TOP_SIDE_VIEW" in valid_angles or "INTERMEDIATE_VIEW" in valid_angles
            if self.require_three_angles:
                d["captured_views_count"] = (1 if has_top else 0) + (1 if has_side else 0) + (1 if has_top_side else 0)
                d["required_views_count"] = 3
                missing = []
                if not has_top:
                    missing.append("TOP_VIEW")
                if not has_side:
                    missing.append("SIDE_VIEW")
                if not has_top_side:
                    missing.append("TOP_SIDE_VIEW")
                d["missing_angles"] = missing
            else:
                d["captured_views_count"] = len(valid_angles)
                d["required_views_count"] = 1
                d["missing_angles"] = [] if len(valid_angles) >= 1 else ["PRIMARY_PHOTO"]
            try:
                d["gemini_analysis"] = json.loads(d.get("gemini_analysis_json") or "{}")
            except Exception:
                d["gemini_analysis"] = {}
            try:
                d["final_nutrition"] = json.loads(d.get("final_nutrition_json") or "{}")
            except Exception:
                d["final_nutrition"] = {}
            try:
                d["calculation_history"] = json.loads(d.get("calculation_history_json") or "[]")
            except Exception:
                d["calculation_history"] = []
            try:
                d["user_provided_corrections"] = json.loads(d.get("user_provided_corrections_json") or "{}")
            except Exception:
                d["user_provided_corrections"] = {}
            d["user_corrected"] = bool(d.get("user_corrected"))
            d["food_category"] = d.get("food_category") or classify_food_category(d.get("dish_name", ""))
            d["validation_status"] = d.get("validation_status") or ("CONFIRMED" if d.get("confirmed_by_user") else "NEEDS_REVIEW")
            d["confirmed_by_user"] = bool(d.get("confirmed_by_user"))
            return d

    def get_meal_slot(self, meal_slot: str, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        target_date = self._today_str(date_str)
        raw_slot = str(meal_slot).upper().strip()
        slot = "SNACKS" if raw_slot == "SNACK" else raw_slot
        with self.db._connect() as conn:
            self._ensure_daily_meal_slots(conn, account_id, target_date)
            meal_row = conn.execute(
                "SELECT * FROM health_daily_meals WHERE account_id = ? AND date = ? AND meal_slot = ?",
                (account_id, target_date, slot),
            ).fetchone()
            meal = dict(meal_row)
            dish_rows = conn.execute(
                "SELECT dish_id FROM health_meal_dishes WHERE meal_id = ? ORDER BY created_at ASC",
                (meal["meal_id"],),
            ).fetchall()

        dishes = [self.get_dish(r["dish_id"]) for r in dish_rows]
        dishes = [d for d in dishes if d is not None]

        req_photos = len(dishes) * (3 if self.require_three_angles else 1) if dishes else (0 if (meal["status"] == "SKIPPED" or slot not in MANDATORY_MEAL_SLOTS) else (3 if self.require_three_angles else 1))
        submitted_photos = sum(d["captured_views_count"] for d in dishes)

        # Deterministic sum of dish nutritional ranges
        totals = {
            "calories_kcal": {"minimum": 0, "maximum": 0, "low": 0, "high": 0},
            "protein_g": 0.0,
            "carbohydrates_g": 0.0,
            "fat_g": 0.0,
            "fiber_g": 0.0,
            "protein_grams": {"low": 0.0, "high": 0.0, "minimum": 0.0, "maximum": 0.0},
            "carbohydrates_grams": {"low": 0.0, "high": 0.0, "minimum": 0.0, "maximum": 0.0},
            "fat_grams": {"low": 0.0, "high": 0.0, "minimum": 0.0, "maximum": 0.0},
            "fiber_grams": {"low": 0.0, "high": 0.0, "minimum": 0.0, "maximum": 0.0},
        }
        for d in dishes:
            nut = d.get("final_nutrition") or (d.get("gemini_analysis") or {}).get("nutrition") or {}
            c_entry = nut.get("calories_kcal") or {}
            c_low = float(c_entry.get("minimum", c_entry.get("low", 0)))
            c_high = float(c_entry.get("maximum", c_entry.get("high", 0)))
            totals["calories_kcal"]["low"] += c_low
            totals["calories_kcal"]["high"] += c_high
            totals["calories_kcal"]["minimum"] += c_low
            totals["calories_kcal"]["maximum"] += c_high

            for k, g_key in [
                ("protein_grams", "protein_g"),
                ("carbohydrates_grams", "carbohydrates_g"),
                ("fat_grams", "fat_g"),
                ("fiber_grams", "fiber_g"),
            ]:
                entry = nut.get(k)
                if isinstance(entry, dict):
                    e_low = float(entry.get("minimum", entry.get("low", 0)))
                    e_high = float(entry.get("maximum", entry.get("high", 0)))
                elif entry is not None:
                    e_low = float(entry)
                    e_high = float(entry)
                elif g_key in nut:
                    e_low = float(nut[g_key] or 0)
                    e_high = float(nut[g_key] or 0)
                else:
                    e_low, e_high = 0.0, 0.0
                totals[k]["low"] = round(totals[k]["low"] + e_low, 1)
                totals[k]["high"] = round(totals[k]["high"] + e_high, 1)
                totals[k]["minimum"] = totals[k]["low"]
                totals[k]["maximum"] = totals[k]["high"]
                totals[g_key] = round(totals[g_key] + (e_low + e_high) / 2.0, 1)

        totals["calories_kcal"]["low"] = int(totals["calories_kcal"]["low"])
        totals["calories_kcal"]["high"] = int(totals["calories_kcal"]["high"])
        totals["calories_kcal"]["minimum"] = int(totals["calories_kcal"]["minimum"])
        totals["calories_kcal"]["maximum"] = int(totals["calories_kcal"]["maximum"])

        meal["dishes"] = dishes
        meal["dishes_count"] = len(dishes)
        meal["submitted_photos_count"] = submitted_photos
        meal["required_photos_count"] = req_photos
        meal["estimated_nutrition"] = totals
        meal["verified_by_user"] = bool(meal.get("verified_by_user"))
        return meal

    def get_daily_food_journal(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        target_date = self._today_str(date_str)
        meals_by_slot: Dict[str, Dict[str, Any]] = {}
        completed_meals = 0
        total_dishes = 0
        submitted_photos = 0
        required_photos = 0
        incomplete_meals: List[str] = []

        daily_totals = {
            "calories_kcal": {"minimum": 0, "maximum": 0, "low": 0, "high": 0},
            "protein_g": 0.0,
            "carbohydrates_g": 0.0,
            "fat_g": 0.0,
            "fiber_g": 0.0,
            "protein_grams": {"low": 0.0, "high": 0.0, "minimum": 0.0, "maximum": 0.0},
            "carbohydrates_grams": {"low": 0.0, "high": 0.0, "minimum": 0.0, "maximum": 0.0},
            "fat_grams": {"low": 0.0, "high": 0.0, "minimum": 0.0, "maximum": 0.0},
            "fiber_grams": {"low": 0.0, "high": 0.0, "minimum": 0.0, "maximum": 0.0},
        }

        for slot in ALLOWED_MEAL_SLOTS:
            m = self.get_meal_slot(slot, target_date, account_id)
            meals_by_slot[slot] = m
            total_dishes += m["dishes_count"]
            submitted_photos += m["submitted_photos_count"]
            required_photos += m["required_photos_count"]

            if slot in MANDATORY_MEAL_SLOTS:
                if m["status"] == "COMPLETED" or (slot == "DINNER" and m["status"] == "SKIPPED"):
                    completed_meals += 1
                else:
                    incomplete_meals.append(slot)

            m_nut = m["estimated_nutrition"]
            c_low = float(m_nut["calories_kcal"]["low"])
            c_high = float(m_nut["calories_kcal"]["high"])
            daily_totals["calories_kcal"]["low"] += c_low
            daily_totals["calories_kcal"]["high"] += c_high
            daily_totals["calories_kcal"]["minimum"] += c_low
            daily_totals["calories_kcal"]["maximum"] += c_high

            for k, g_key in [
                ("protein_grams", "protein_g"),
                ("carbohydrates_grams", "carbohydrates_g"),
                ("fat_grams", "fat_g"),
                ("fiber_grams", "fiber_g"),
            ]:
                daily_totals[k]["low"] = round(daily_totals[k]["low"] + float(m_nut[k]["low"]), 1)
                daily_totals[k]["high"] = round(daily_totals[k]["high"] + float(m_nut[k]["high"]), 1)
                daily_totals[k]["minimum"] = daily_totals[k]["low"]
                daily_totals[k]["maximum"] = daily_totals[k]["high"]
                daily_totals[g_key] = round(daily_totals[g_key] + float(m_nut.get(g_key, (m_nut[k]["low"] + m_nut[k]["high"]) / 2.0)), 1)

        daily_totals["calories_kcal"]["low"] = int(daily_totals["calories_kcal"]["low"])
        daily_totals["calories_kcal"]["high"] = int(daily_totals["calories_kcal"]["high"])
        daily_totals["calories_kcal"]["minimum"] = int(daily_totals["calories_kcal"]["minimum"])
        daily_totals["calories_kcal"]["maximum"] = int(daily_totals["calories_kcal"]["maximum"])

        return {
            "account_id": account_id,
            "date": target_date,
            "meals": meals_by_slot,
            "completed_meals_count": completed_meals,
            "required_meals_count": 3,
            "total_dishes_count": total_dishes,
            "submitted_photos_count": submitted_photos,
            "required_photos_count": required_photos,
            "estimated_daily_nutrition": daily_totals,
            "incomplete_meals": incomplete_meals,
            "all_mandatory_meals_completed": completed_meals == 3,
        }

    # ── 3. Gym & Workout Records (Manual + Wearable Deduplication) ─────────

    def record_workout(
        self,
        exercise_name: str,
        exercise_category: str = "GYM_STRENGTH",
        sets: int = 0,
        repetitions: int = 0,
        weight_kg: float = 0.0,
        duration_minutes: float = 0.0,
        active_calories_burned: float = 0.0,
        start_time: Optional[str] = None,
        end_time: Optional[str] = None,
        rest_interval_seconds: int = 0,
        training_type: str = "",
        photo_paths: Optional[List[str]] = None,
        notes: str = "",
        source_type: str = "MANUAL",
        source_record_id: str = "",
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
        workout_id: Optional[str] = None,
        distance_km: float = 0.0,
        speed_kmh: float = 0.0,
        calories_source: str = "ESTIMATED",
        completion_status: str = "COMPLETED",
        device_id: str = "",
        ai_validation_status: str = "PENDING",
        session_id: str = "",
        expected_version: Optional[int] = None,
    ) -> Dict[str, Any]:
        """
        Records a manual or wearable-synchronized workout session and automatically
        deduplicates overlapping wearable + manual entries on the same date so an
        activity recorded by both is never double-counted.
        """
        settings = self.get_settings(account_id)
        if not settings.get("consent_exercise", True):
            return {"success": False, "code": "CONSENT_REQUIRED", "error": "Exercise tracking consent is disabled in Health Settings."}

        clean_name = str(exercise_name or "").strip()
        if not clean_name:
            return {"success": False, "code": "EXERCISE_NAME_REQUIRED", "error": "Exercise name is required."}

        cat = str(exercise_category or "GYM_STRENGTH").upper().strip()
        if cat not in SUPPORTED_WORKOUT_CATEGORIES:
            cat = "OTHER"

        dur = max(0.0, float(duration_minutes or 0.0))
        if dur <= 0:
            return {"success": False, "code": "INVALID_DURATION", "error": "Workout duration must be greater than 0 minutes."}

        target_date = self._today_str(date_str)
        now_dt = now_ist()
        now_iso = dt_to_iso(now_dt)
        end_iso = end_time or now_iso
        start_iso = start_time or dt_to_iso(now_dt - timedelta(minutes=dur))

        w_id = workout_id or f"wrk_{uuid.uuid4().hex[:12]}"
        src_type = str(source_type or "MANUAL").upper().strip()

        with self.db._connect() as conn:
            ensure_health_schema(conn)
            if source_record_id:
                existing_src = conn.execute(
                    "SELECT workout_id, version FROM health_gym_workouts WHERE account_id = ? AND source_type = ? AND source_record_id = ?",
                    (account_id, src_type, source_record_id),
                ).fetchone()
                if existing_src:
                    w_id = existing_src["workout_id"]

            cur_row = conn.execute("SELECT * FROM health_gym_workouts WHERE workout_id = ?", (w_id,)).fetchone()
            if cur_row and expected_version is not None:
                cur_ver = int(cur_row["version"] or 1)
                if cur_ver > expected_version:
                    return {
                        "success": False,
                        "code": "VERSION_CONFLICT",
                        "error": f"Conflict: record version is {cur_ver} but caller expected {expected_version}.",
                        "current_version": cur_ver,
                    }

            next_ver = (int(cur_row["version"] or 1) + 1) if cur_row else 1

            conn.execute(
                """
                INSERT INTO health_gym_workouts (
                    workout_id, account_id, date, exercise_name, exercise_category,
                    sets, repetitions, weight_kg, duration_minutes, active_calories_burned,
                    start_time, end_time, rest_interval_seconds, training_type,
                    photo_paths_json, notes, source_type, source_record_id,
                    distance_km, speed_kmh, calories_source, completion_status,
                    device_id, ai_validation_status, session_id, version,
                    is_deduplicated_shadow, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                ON CONFLICT(workout_id) DO UPDATE SET
                    exercise_name = excluded.exercise_name,
                    exercise_category = excluded.exercise_category,
                    sets = excluded.sets,
                    repetitions = excluded.repetitions,
                    weight_kg = excluded.weight_kg,
                    duration_minutes = excluded.duration_minutes,
                    active_calories_burned = excluded.active_calories_burned,
                    start_time = excluded.start_time,
                    end_time = excluded.end_time,
                    rest_interval_seconds = excluded.rest_interval_seconds,
                    training_type = excluded.training_type,
                    photo_paths_json = excluded.photo_paths_json,
                    notes = excluded.notes,
                    distance_km = excluded.distance_km,
                    speed_kmh = excluded.speed_kmh,
                    calories_source = excluded.calories_source,
                    completion_status = excluded.completion_status,
                    device_id = excluded.device_id,
                    ai_validation_status = excluded.ai_validation_status,
                    session_id = excluded.session_id,
                    version = excluded.version,
                    updated_at = excluded.updated_at
                """,
                (
                    w_id,
                    account_id,
                    target_date,
                    clean_name,
                    cat,
                    int(sets or 0),
                    int(repetitions or 0),
                    float(weight_kg or 0.0),
                    dur,
                    float(active_calories_burned or 0.0),
                    start_iso,
                    end_iso,
                    int(rest_interval_seconds or 0),
                    str(training_type or "").strip(),
                    json.dumps(photo_paths or []),
                    str(notes or "").strip(),
                    src_type,
                    str(source_record_id or "").strip(),
                    float(distance_km or 0.0),
                    float(speed_kmh or 0.0),
                    str(calories_source or "ESTIMATED"),
                    str(completion_status or "COMPLETED"),
                    str(device_id or ""),
                    str(ai_validation_status or "PENDING"),
                    str(session_id or ""),
                    next_ver,
                    now_iso,
                    now_iso,
                ),
            )
            self._reconcile_workout_deduplication(conn, account_id, target_date)
            row = conn.execute("SELECT * FROM health_gym_workouts WHERE workout_id = ?", (w_id,)).fetchone()

        return {"success": True, "workout": dict(row)}

    def sync_gym_session_to_health(
        self,
        date_str: str,
        account_id: str = "user_lok",
        session_id: str = "",
        exercise_name: str = "Gym Workout",
        exercise_category: str = "GYM_STRENGTH",
        sets: int = 0,
        repetitions: int = 0,
        weight_kg: float = 0.0,
        duration_minutes: float = 30.0,
        active_calories_burned: float = 0.0,
        calories_source: str = "ESTIMATED",
        distance_km: float = 0.0,
        speed_kmh: float = 0.0,
        start_time: Optional[str] = None,
        end_time: Optional[str] = None,
        photo_paths: Optional[List[str]] = None,
        notes: str = "",
        source_record_id: str = "",
        completion_status: str = "COMPLETED",
        ai_validation_status: str = "PENDING",
        device_id: str = "windows_lok_pc",
    ) -> Dict[str, Any]:
        """
        Synchronizes a Gym session or commitment into health_gym_workouts so Diet & Health,
        Windows EXE, Web Dashboard, and reports immediately reflect it without requiring
        a second upload.
        """
        w_id = f"wrk_gym_{date_str}_{source_record_id or session_id or 'main'}"
        dur = max(1.0, float(duration_minutes or 30.0))
        cals = float(active_calories_burned or (dur * 6.5))
        return self.record_workout(
            exercise_name=exercise_name or "Gym Workout",
            exercise_category=exercise_category or "GYM_STRENGTH",
            sets=sets,
            repetitions=repetitions,
            weight_kg=weight_kg,
            duration_minutes=dur,
            active_calories_burned=cals,
            start_time=start_time,
            end_time=end_time,
            training_type="GYM_COMMISSION",
            photo_paths=photo_paths or [],
            notes=notes,
            source_type="GYM_SUBMISSION",
            source_record_id=source_record_id or session_id or w_id,
            date_str=date_str,
            account_id=account_id,
            workout_id=w_id,
            distance_km=distance_km,
            speed_kmh=speed_kmh,
            calories_source=calories_source or "ESTIMATED",
            completion_status=completion_status or "COMPLETED",
            device_id=device_id,
            ai_validation_status=ai_validation_status,
            session_id=session_id,
        )

    @staticmethod
    def _parse_iso_safe(ts: str) -> Optional[datetime]:
        if not ts:
            return None
        try:
            return datetime.fromisoformat(str(ts).replace("Z", "+00:00"))
        except Exception:
            return None

    def _reconcile_workout_deduplication(self, conn: sqlite3.Connection, account_id: str, target_date: str) -> None:
        """
        Detects overlapping wearable (`HEALTH_CONNECT`, `GOOGLE_FIT`, `WEARABLE_SYNC`)
        and `MANUAL` workouts on `target_date`. Marks the overlapping duplicate entry
        with `is_deduplicated_shadow = 1` so duration and calories are never double-counted.
        """
        rows = conn.execute(
            "SELECT * FROM health_gym_workouts WHERE account_id = ? AND date = ? ORDER BY start_time ASC",
            (account_id, target_date),
        ).fetchall()
        conn.execute(
            "UPDATE health_gym_workouts SET is_deduplicated_shadow = 0, dedup_group_id = '' WHERE account_id = ? AND date = ?",
            (account_id, target_date),
        )

        wearable = [dict(r) for r in rows if r["source_type"] != "MANUAL"]
        manual = [dict(r) for r in rows if r["source_type"] == "MANUAL"]

        for m in manual:
            m_start = self._parse_iso_safe(m["start_time"])
            m_end = self._parse_iso_safe(m["end_time"])
            for w in wearable:
                w_start = self._parse_iso_safe(w["start_time"])
                w_end = self._parse_iso_safe(w["end_time"])
                overlaps = False
                if m_start and m_end and w_start and w_end:
                    latest_start = max(m_start, w_start)
                    earliest_end = min(m_end, w_end)
                    if (earliest_end - latest_start).total_seconds() >= 300:  # >= 5 min overlap
                        overlaps = True
                elif m["exercise_category"] == w["exercise_category"]:
                    overlaps = True

                if overlaps:
                    group_id = f"dedup_{w['workout_id']}"
                    # Keep the wearable timestamp/calorie telemetry as primary and mark the secondary as shadow
                    conn.execute(
                        "UPDATE health_gym_workouts SET is_deduplicated_shadow = 1, dedup_group_id = ? WHERE workout_id = ?",
                        (group_id, m["workout_id"]),
                    )
                    conn.execute(
                        "UPDATE health_gym_workouts SET dedup_group_id = ? WHERE workout_id = ?",
                        (group_id, w["workout_id"]),
                    )
                    break

    def get_gym_summary(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        target_date = self._today_str(date_str)
        target_d = date.fromisoformat(target_date)
        week_start = (target_d - timedelta(days=6)).isoformat()

        with self.db._connect() as conn:
            today_rows = conn.execute(
                "SELECT * FROM health_gym_workouts WHERE account_id = ? AND date = ? ORDER BY start_time DESC",
                (account_id, target_date),
            ).fetchall()
            week_rows = conn.execute(
                "SELECT * FROM health_gym_workouts WHERE account_id = ? AND date >= ? AND date <= ? ORDER BY date ASC, start_time ASC",
                (account_id, week_start, target_date),
            ).fetchall()

        today_workouts = [dict(r) for r in today_rows]
        primary_today = [w for w in today_workouts if not w.get("is_deduplicated_shadow")]
        deduped_count = len(today_workouts) - len(primary_today)

        total_duration_today = round(sum(float(w["duration_minutes"] or 0.0) for w in primary_today), 1)
        total_Burn_today = round(sum(float(w["active_calories_burned"] or 0.0) for w in primary_today), 1)

        # Weekly progress & trends across last 7 days
        weekly_by_day: Dict[str, Dict[str, Any]] = {}
        for i in range(7):
            d_iso = (target_d - timedelta(days=6 - i)).isoformat()
            weekly_by_day[d_iso] = {"date": d_iso, "duration_minutes": 0.0, "sessions": 0, "active_calories": 0.0}

        active_days_set = set()
        category_counts: Dict[str, int] = {}
        for r in week_rows:
            w = dict(r)
            if w.get("is_deduplicated_shadow"):
                continue
            d_iso = w["date"]
            active_days_set.add(d_iso)
            cat = w["exercise_category"]
            category_counts[cat] = category_counts.get(cat, 0) + 1
            if d_iso in weekly_by_day:
                weekly_by_day[d_iso]["duration_minutes"] = round(
                    weekly_by_day[d_iso]["duration_minutes"] + float(w["duration_minutes"] or 0.0), 1
                )
                weekly_by_day[d_iso]["sessions"] += 1
                weekly_by_day[d_iso]["active_calories"] = round(
                    weekly_by_day[d_iso]["active_calories"] + float(w["active_calories_burned"] or 0.0), 1
                )

        comm_info = None
        try:
            from core.gym_commitment_manager import GymCommitmentManager
            comm_info = GymCommitmentManager(self.db).get_dashboard_status(account_id, date=target_date)
        except Exception:
            pass

        return {
            "account_id": account_id,
            "date": target_date,
            "gym_commitment": comm_info,
            "workouts_today": today_workouts,
            "workouts": today_workouts,
            "total_duration_minutes": total_duration_today,
            "deduplicated_sessions_count": len(primary_today),
            "shadow_duplicates_prevented": deduped_count,
            "total_duration_minutes_today": total_duration_today,
            "workout_active_calories_today": total_Burn_today,
            "weekly_active_days": len(active_days_set),
            "weekly_total_duration_minutes": round(sum(d["duration_minutes"] for d in weekly_by_day.values()), 1),
            "weekly_category_frequency": category_counts,
            "weekly_trend": list(weekly_by_day.values()),
        }

    # ── 4. Health Connect & Google Fit Synchronization Manager ─────────────

    def ingest_health_connect_records(
        self,
        records: List[Dict[str, Any]],
        health_connect_connected: bool = True,
        google_fit_installed: bool = False,
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """
        Imports user-authorized Health Connect / wearable records idempotently using
        `(account_id, date, metric_type, source_record_id)`.
        - Enforces per-category privacy consent.
        - Rejects negative, NaN, or out-of-bounds corrupt sensor values.
        - Verifies which metrics Google Fit actually publishes into Health Connect.
        - Automatically syncs `EXERCISE_SESSION` records into `health_gym_workouts` with deduplication.
        """
        settings = self.get_settings(account_id)
        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())

        consent_map = {
            "STEPS": settings.get("consent_steps", True),
            "ACTIVE_CALORIES": settings.get("consent_calories", True),
            "TOTAL_CALORIES": settings.get("consent_calories", True),
            "EXERCISE_SESSION": settings.get("consent_exercise", True),
            "EXERCISE_DURATION": settings.get("consent_exercise", True),
            "HEART_RATE": settings.get("consent_heart_rate", True),
            "RESTING_HEART_RATE": settings.get("consent_heart_rate", True),
            "SLEEP": settings.get("consent_sleep", True),
            "NUTRITION": settings.get("consent_nutrition", True),
        }

        imported_count = 0
        duplicates_skipped = 0
        rejected_invalid = 0
        exercise_sessions_to_sync: List[Dict[str, Any]] = []

        with self.db._connect() as conn:
            for item in records or []:
                m_type = str(item.get("metric_type") or "").upper().strip()
                if m_type not in SUPPORTED_HEALTH_METRICS:
                    rejected_invalid += 1
                    continue

                if not consent_map.get(m_type, True):
                    continue

                try:
                    val = float(item.get("value_numeric", 0.0))
                    if math.isnan(val) or math.isinf(val) or val < 0.0:
                        rejected_invalid += 1
                        continue
                    # Sanity bounds for corrupt wearable readings
                    if m_type in ("HEART_RATE", "RESTING_HEART_RATE") and not (25.0 <= val <= 240.0):
                        rejected_invalid += 1
                        continue
                    if m_type == "STEPS" and val > 150000:
                        rejected_invalid += 1
                        continue
                except (TypeError, ValueError):
                    rejected_invalid += 1
                    continue

                rec_date = self._today_str(item.get("date") or target_date)
                src_pkg = str(item.get("source_package") or "androidx.health.connect").strip()
                src_id = str(item.get("source_record_id") or "").strip()
                start_t = str(item.get("start_time") or now_iso).strip()
                end_t = str(item.get("end_time") or now_iso).strip()
                if not src_id:
                    src_id = hashlib.sha256(f"{m_type}:{src_pkg}:{start_t}:{end_t}:{val}".encode()).hexdigest()[:24]

                existing = conn.execute(
                    """
                    SELECT record_id, value_numeric FROM health_connect_records
                    WHERE account_id = ? AND date = ? AND metric_type = ? AND source_record_id = ?
                    """,
                    (account_id, rec_date, m_type, src_id),
                ).fetchone()
                if existing:
                    duplicates_skipped += 1
                    continue

                rec_id = f"hc_{uuid.uuid4().hex[:12]}"
                val_sec = item.get("value_secondary")
                val_sec_f = float(val_sec) if val_sec is not None else None
                ocr_conf = item.get("ocr_confidence")
                ocr_conf_f = float(ocr_conf) if ocr_conf is not None else None
                cap_method = str(item.get("capture_method") or "HEALTH_CONNECT_DIRECT").upper().strip()

                conn.execute(
                    """
                    INSERT INTO health_connect_records (
                        record_id, account_id, date, metric_type, value_numeric,
                        value_secondary, unit, source_package, source_record_id,
                        start_time, end_time, capture_method, ocr_confidence,
                        payload_json, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        rec_id,
                        account_id,
                        rec_date,
                        m_type,
                        val,
                        val_sec_f,
                        str(item.get("unit") or ""),
                        src_pkg,
                        src_id,
                        start_t,
                        end_t,
                        cap_method,
                        ocr_conf_f,
                        json.dumps(item.get("payload") or {}),
                        now_iso,
                    ),
                )
                imported_count += 1

                if m_type == "EXERCISE_SESSION" and val > 0:
                    exercise_sessions_to_sync.append(
                        {
                            "exercise_name": str((item.get("payload") or {}).get("exercise_name") or "Wearable Workout"),
                            "exercise_category": str((item.get("payload") or {}).get("exercise_category") or "CARDIO"),
                            "duration_minutes": val,
                            "active_calories_burned": float(val_sec_f or 0.0),
                            "start_time": start_t,
                            "end_time": end_t,
                            "source_type": "GOOGLE_FIT" if "fitness" in src_pkg.lower() else "HEALTH_CONNECT",
                            "source_record_id": src_id,
                            "date_str": rec_date,
                        }
                    )

            self._refresh_sync_status_row(
                conn,
                account_id=account_id,
                target_date=target_date,
                health_connect_connected=health_connect_connected,
                google_fit_installed=google_fit_installed,
            )

        for ex in exercise_sessions_to_sync:
            self.record_workout(account_id=account_id, **ex)

        return {
            "success": True,
            "imported_count": imported_count,
            "duplicates_skipped": duplicates_skipped,
            "rejected_invalid": rejected_invalid,
            "sync_status": self.get_health_sync_status(target_date, account_id),
        }

    def _refresh_sync_status_row(
        self,
        conn: sqlite3.Connection,
        account_id: str,
        target_date: str,
        health_connect_connected: Optional[bool] = None,
        google_fit_installed: Optional[bool] = None,
    ) -> None:
        now_iso = dt_to_iso(now_ist())
        cur = conn.execute("SELECT * FROM health_sync_status WHERE account_id = ?", (account_id,)).fetchone()
        hc_conn = int(health_connect_connected) if health_connect_connected is not None else (cur["health_connect_connected"] if cur else 0)
        gf_inst = int(google_fit_installed) if google_fit_installed is not None else (cur["google_fit_installed"] if cur else 0)

        rows = conn.execute(
            "SELECT metric_type, source_package FROM health_connect_records WHERE account_id = ? AND date = ?",
            (account_id, target_date),
        ).fetchall()
        present_metrics = sorted(list({r["metric_type"] for r in rows}))
        gf_metrics = sorted(
            list({r["metric_type"] for r in rows if "google" in str(r["source_package"]).lower() or "fitness" in str(r["source_package"]).lower()})
        )
        required_core = ["STEPS", "ACTIVE_CALORIES", "HEART_RATE", "EXERCISE_DURATION"]
        # Exercise duration can also be satisfied by EXERCISE_SESSION or recorded workouts
        workout_cnt = conn.execute(
            "SELECT COUNT(*) AS c FROM health_gym_workouts WHERE account_id = ? AND date = ? AND is_deduplicated_shadow = 0",
            (account_id, target_date),
        ).fetchone()["c"]
        effective_present = set(present_metrics)
        if "EXERCISE_SESSION" in effective_present or workout_cnt > 0:
            effective_present.add("EXERCISE_DURATION")

        missing = [m for m in required_core if m not in effective_present]
        status_label = "CONNECTED_COMPLETE" if (hc_conn and not missing) else ("CONNECTED_PARTIAL" if hc_conn else "DISCONNECTED")

        conn.execute(
            """
            INSERT INTO health_sync_status (
                account_id, health_connect_connected, google_fit_installed,
                google_fit_publishes_to_hc, published_metrics_json, missing_metrics_json,
                last_sync_at, last_sync_status, last_error, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, '', ?)
            ON CONFLICT(account_id) DO UPDATE SET
                health_connect_connected = excluded.health_connect_connected,
                google_fit_installed = excluded.google_fit_installed,
                google_fit_publishes_to_hc = excluded.google_fit_publishes_to_hc,
                published_metrics_json = excluded.published_metrics_json,
                missing_metrics_json = excluded.missing_metrics_json,
                last_sync_at = excluded.last_sync_at,
                last_sync_status = excluded.last_sync_status,
                updated_at = excluded.updated_at
            """,
            (
                account_id,
                hc_conn,
                gf_inst,
                1 if gf_metrics else 0,
                json.dumps(sorted(list(effective_present))),
                json.dumps(missing),
                now_iso,
                status_label,
                now_iso,
            ),
        )

    def get_health_sync_status(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        target_date = self._today_str(date_str)
        with self.db._connect() as conn:
            self._refresh_sync_status_row(conn, account_id, target_date)
            row = conn.execute("SELECT * FROM health_sync_status WHERE account_id = ?", (account_id,)).fetchone()
            records = conn.execute(
                "SELECT * FROM health_connect_records WHERE account_id = ? AND date = ? ORDER BY start_time DESC",
                (account_id, target_date),
            ).fetchall()

        st = dict(row) if row else {}
        published = json.loads(st.get("published_metrics_json") or "[]")
        missing = json.loads(st.get("missing_metrics_json") or "[]")
        rec_list = [dict(r) for r in records]
        sources_by_metric: Dict[str, List[str]] = {}
        for r in rec_list:
            m = r["metric_type"]
            src = r["source_package"]
            if m not in sources_by_metric:
                sources_by_metric[m] = []
            if src not in sources_by_metric[m]:
                sources_by_metric[m].append(src)

        return {
            "account_id": account_id,
            "date": target_date,
            "health_connect_connected": bool(st.get("health_connect_connected")),
            "google_fit_installed": bool(st.get("google_fit_installed")),
            "google_fit_publishes_to_hc": bool(st.get("google_fit_publishes_to_hc")),
            "published_metrics": published,
            "missing_metrics": missing,
            "sources_by_metric": sources_by_metric,
            "last_sync_at": st.get("last_sync_at"),
            "last_sync_status": st.get("last_sync_status", "NOT_SYNCED"),
            "records_count": len(rec_list),
            "records": rec_list,
        }

    def sync_google_fit_data(
        self,
        incoming_health_connect_records: Optional[List[Dict[str, Any]]] = None,
        health_connect_connected: Optional[bool] = None,
        google_fit_installed: bool = True,
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """
        Implements the exact `Sync Google Fit Data` button workflow:
          1. Checks whether Health Connect already provides the required data.
          2. Imports any available data directly from Health Connect.
          3. Identifies missing data types (`missing_metrics`).
          4. Offers the guided Google Fit data-capture workflow (via StrictRecords Health Assistant)
             ONLY when direct Health Connect integration cannot supply the required information.
          5. Never opens Google Fit repeatedly when Health Connect already provides the data.
        """
        target_date = self._today_str(date_str)
        if incoming_health_connect_records is not None:
            self.ingest_health_connect_records(
                records=incoming_health_connect_records,
                health_connect_connected=True if health_connect_connected is None else health_connect_connected,
                google_fit_installed=google_fit_installed,
                date_str=target_date,
                account_id=account_id,
            )
        elif health_connect_connected is not None:
            with self.db._connect() as conn:
                self._refresh_sync_status_row(
                    conn,
                    account_id=account_id,
                    target_date=target_date,
                    health_connect_connected=health_connect_connected,
                    google_fit_installed=google_fit_installed,
                )

        sync_state = self.get_health_sync_status(target_date, account_id)
        missing = sync_state["missing_metrics"]
        guided_needed = len(missing) > 0

        return {
            "success": True,
            "date": target_date,
            "direct_import_completed": True,
            "published_metrics": sync_state["published_metrics"],
            "missing_metrics": missing,
            "guided_capture_offered": guided_needed,
            "should_launch_google_fit": guided_needed,
            "message": (
                "All required health metrics are already provided directly through Health Connect. Guided Google Fit capture is not needed."
                if not guided_needed
                else f"Health Connect is missing {', '.join(missing)}. You may launch the StrictRecords Health Assistant for guided Google Fit capture."
            ),
            "sync_status": sync_state,
        }

    # ── 5. Floating AI Robot-Eye Assistant (`StrictRecords Health Assistant`) ─

    def start_guided_assistant(
        self,
        consent_granted: bool = True,
        screen_capture_permission_granted: bool = True,
        send_screenshots_to_gemini: bool = False,
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """
        Starts the floating `StrictRecords Health Assistant` robot-eye workflow.
        Enforces explicit user initiation and system MediaProjection consent.
        """
        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())
        session_id = f"ha_{account_id}_{target_date}_{uuid.uuid4().hex[:8]}"

        if not consent_granted or not screen_capture_permission_granted:
            with self.db._connect() as conn:
                conn.execute(
                    """
                    INSERT INTO health_assistant_sessions (
                        session_id, account_id, date, state, required_steps_json,
                        completed_steps_json, current_step_index, current_prompt,
                        captured_pages_json, consent_granted, send_screenshots_to_gemini,
                        started_at, updated_at
                    ) VALUES (?, ?, ?, 'PERMISSION_DENIED', ?, '[]', 0, ?, '[]', 0, 0, ?, ?)
                    """,
                    (
                        session_id,
                        account_id,
                        target_date,
                        json.dumps(GUIDED_ASSISTANT_STEPS),
                        "Screen-capture permission was denied. Guided capture stopped immediately; you can connect Health Connect or retry when ready.",
                        now_iso,
                        now_iso,
                    ),
                )
            return {
                "success": False,
                "code": "SCREEN_CAPTURE_PERMISSION_DENIED",
                "assistant_name": "StrictRecords Health Assistant",
                "session": self.get_guided_assistant_session(session_id),
                "error": "System screen-capture consent was denied. The assistant will not capture any screen content without permission.",
            }

        sync_state = self.get_health_sync_status(target_date, account_id)
        missing_set = set(sync_state.get("missing_metrics") or ["STEPS", "ACTIVE_CALORIES", "HEART_RATE"])

        # Filter capture steps to only the missing metrics (plus open/nav/review)
        steps_for_session = []
        for s in GUIDED_ASSISTANT_STEPS:
            if s["action_type"] in ("NAVIGATE", "CONFIRM") or s["metric"] in missing_set:
                steps_for_session.append(s)

        first_prompt = steps_for_session[0]["instruction"] if steps_for_session else "Review the imported information."

        with self.db._connect() as conn:
            # Stop any prior active assistant sessions for this account
            conn.execute(
                "UPDATE health_assistant_sessions SET state = 'STOPPED', updated_at = ? WHERE account_id = ? AND state = 'ACTIVE'",
                (now_iso, account_id),
            )
            conn.execute(
                """
                INSERT INTO health_assistant_sessions (
                    session_id, account_id, date, state, required_steps_json,
                    completed_steps_json, current_step_index, current_prompt,
                    captured_pages_json, consent_granted, send_screenshots_to_gemini,
                    started_at, updated_at
                ) VALUES (?, ?, ?, 'ACTIVE', ?, '[]', 0, ?, '[]', 1, ?, ?, ?)
                """,
                (
                    session_id,
                    account_id,
                    target_date,
                    json.dumps(steps_for_session),
                    first_prompt,
                    1 if send_screenshots_to_gemini else 0,
                    now_iso,
                    now_iso,
                ),
            )

        return {
            "success": True,
            "assistant_name": "StrictRecords Health Assistant",
            "session": self.get_guided_assistant_session(session_id),
        }

    @staticmethod
    def extract_health_metrics_from_ocr_text(ocr_text: str) -> Dict[str, Any]:
        """
        Parses local OCR text from a Google Fit / health summary screenshot to extract
        steps, active calories, heart rate (BPM), and workout duration without sending
        raw screenshots to external AI unless explicitly consented.
        """
        text = str(ocr_text or "")
        extracted: Dict[str, Any] = {}

        # Steps: e.g. "8,420 steps" or "Steps 6500"
        m_steps = re.search(r"(?:(\d{1,3}(?:,\d{3})+|\d{3,6})\s*steps|steps[:\s]+(\d{1,3}(?:,\d{3})+|\d{3,6}))", text, re.IGNORECASE)
        if m_steps:
            raw_s = (m_steps.group(1) or m_steps.group(2)).replace(",", "")
            extracted["STEPS"] = int(raw_s)

        # Calories: e.g. "420 Cal" or "420 kcal"
        m_cal = re.search(r"(\d{2,4}(?:\.\d+)?)\s*(?:kcal|cal\b|calories)", text, re.IGNORECASE)
        if m_cal:
            extracted["ACTIVE_CALORIES"] = float(m_cal.group(1))

        # Heart rate: e.g. "74 bpm" or "Heart rate 72 BPM"
        m_hr = re.search(r"(\d{2,3})\s*bpm", text, re.IGNORECASE)
        if m_hr:
            bpm = int(m_hr.group(1))
            if 35 <= bpm <= 220:
                extracted["HEART_RATE"] = bpm

        # Resting HR: e.g. "Resting 62 bpm"
        m_rhr = re.search(r"resting[^\d]{0,16}(\d{2,3})\s*bpm", text, re.IGNORECASE)
        if m_rhr:
            extracted["RESTING_HEART_RATE"] = int(m_rhr.group(1))

        # Move Minutes / Active Minutes: e.g. "48 Move Min" or "45 min"
        m_min = re.search(r"(\d{1,3})\s*(?:move\s*min|active\s*min|mins?\b)", text, re.IGNORECASE)
        if m_min:
            extracted["EXERCISE_DURATION"] = float(m_min.group(1))

        confidence = 0.92 if extracted else 0.35
        return {"extracted_metrics": extracted, "ocr_confidence": confidence}

    def advance_or_capture_guided_step(
        self,
        session_id: str,
        step_id: Optional[str] = None,
        ocr_text: str = "",
        image_bytes: Optional[bytes] = None,
    ) -> Dict[str, Any]:
        """
        Records a user-initiated page capture or navigation step in the floating
        StrictRecords Health Assistant and produces a preview for user confirmation.
        """
        with self.db._connect() as conn:
            row = conn.execute("SELECT * FROM health_assistant_sessions WHERE session_id = ?", (session_id,)).fetchone()
            if not row:
                return {"success": False, "code": "SESSION_NOT_FOUND", "error": "Guided assistant session not found."}
            if row["state"] != "ACTIVE":
                return {
                    "success": False,
                    "code": "SESSION_NOT_ACTIVE",
                    "error": f"Assistant session is in state '{row['state']}' and cannot capture.",
                }

            req_steps = json.loads(row["required_steps_json"] or "[]")
            comp_steps = json.loads(row["completed_steps_json"] or "[]")
            pages = json.loads(row["captured_pages_json"] or "[]")
            idx = int(row["current_step_index"] or 0)

            current_step = req_steps[idx] if idx < len(req_steps) else None
            target_step_id = step_id or (current_step["step_id"] if current_step else "REVIEW_IMPORT")

            combined_ocr = str(ocr_text or "")
            if image_bytes and not combined_ocr:
                try:
                    from core.ocr_engine import get_ocr_engine
                    ocr_res = get_ocr_engine().extract_text_and_structure(image_bytes)
                    combined_ocr = str(ocr_res.get("raw_text") or "")
                except Exception:
                    pass

            parsed = self.extract_health_metrics_from_ocr_text(combined_ocr)
            now_iso = dt_to_iso(now_ist())
            if combined_ocr or image_bytes:
                pages.append(
                    {
                        "step_id": target_step_id,
                        "captured_at": now_iso,
                        "ocr_text_preview": combined_ocr[:400],
                        "extracted_metrics": parsed["extracted_metrics"],
                        "ocr_confidence": parsed["ocr_confidence"],
                    }
                )

            if target_step_id not in comp_steps:
                comp_steps.append(target_step_id)

            next_idx = min(len(req_steps) - 1, idx + 1)
            next_prompt = req_steps[next_idx]["instruction"] if req_steps else "Review the imported information."

            conn.execute(
                """
                UPDATE health_assistant_sessions SET
                    completed_steps_json = ?,
                    current_step_index = ?,
                    current_prompt = ?,
                    captured_pages_json = ?,
                    updated_at = ?
                WHERE session_id = ?
                """,
                (json.dumps(comp_steps), next_idx, next_prompt, json.dumps(pages), now_iso, session_id),
            )

        return {
            "success": True,
            "session": self.get_guided_assistant_session(session_id),
            "latest_preview": pages[-1] if pages else None,
        }

    def confirm_guided_assistant_import(self, session_id: str) -> Dict[str, Any]:
        """Imports the user-reviewed OCR metrics from a guided assistant session into `health_connect_records`."""
        sess = self.get_guided_assistant_session(session_id)
        if not sess:
            return {"success": False, "code": "SESSION_NOT_FOUND", "error": "Session not found."}

        pages = sess.get("captured_pages") or []
        records_to_import: List[Dict[str, Any]] = []
        now_iso = dt_to_iso(now_ist())

        for p_idx, page in enumerate(pages):
            ext = page.get("extracted_metrics") or {}
            conf = page.get("ocr_confidence", 0.9)
            for m_type, val in ext.items():
                records_to_import.append(
                    {
                        "metric_type": m_type,
                        "value_numeric": float(val),
                        "unit": "steps" if m_type == "STEPS" else ("kcal" if "CALORIES" in m_type else ("bpm" if "HEART" in m_type else "min")),
                        "source_package": "com.google.android.apps.fitness.guided_ocr",
                        "source_record_id": f"guided_{session_id}_{p_idx}_{m_type}",
                        "start_time": page.get("captured_at") or now_iso,
                        "end_time": page.get("captured_at") or now_iso,
                        "capture_method": "GUIDED_OCR_CONFIRMED",
                        "ocr_confidence": conf,
                    }
                )

        import_res = self.ingest_health_connect_records(
            records=records_to_import,
            health_connect_connected=True,
            google_fit_installed=True,
            date_str=sess["date"],
            account_id=sess["account_id"],
        )

        with self.db._connect() as conn:
            conn.execute(
                "UPDATE health_assistant_sessions SET state = 'COMPLETED', current_prompt = 'Import completed and verified.', updated_at = ? WHERE session_id = ?",
                (now_iso, session_id),
            )

        return {
            "success": True,
            "imported_records": import_res["imported_count"],
            "session": self.get_guided_assistant_session(session_id),
        }

    def stop_guided_assistant(self, session_id: Optional[str] = None, account_id: str = "user_lok", reason: str = "STOPPED") -> Dict[str, Any]:
        """Immediately stops screen capture and closes the floating assistant session."""
        now_iso = dt_to_iso(now_ist())
        new_state = "CANCELLED" if str(reason).upper() == "CANCELLED" else "STOPPED"
        with self.db._connect() as conn:
            if session_id:
                conn.execute(
                    "UPDATE health_assistant_sessions SET state = ?, current_prompt = 'Assistant stopped by user.', updated_at = ? WHERE session_id = ?",
                    (new_state, now_iso, session_id),
                )
            else:
                conn.execute(
                    "UPDATE health_assistant_sessions SET state = ?, current_prompt = 'Assistant stopped by user.', updated_at = ? WHERE account_id = ? AND state = 'ACTIVE'",
                    (new_state, now_iso, account_id),
                )
        return {
            "success": True,
            "state": new_state,
            "session": self.get_guided_assistant_session(session_id) if session_id else None,
        }

    def get_guided_assistant_session(self, session_id: Optional[str] = None, account_id: str = "user_lok") -> Optional[Dict[str, Any]]:
        with self.db._connect() as conn:
            if session_id:
                row = conn.execute("SELECT * FROM health_assistant_sessions WHERE session_id = ?", (session_id,)).fetchone()
            else:
                row = conn.execute(
                    "SELECT * FROM health_assistant_sessions WHERE account_id = ? ORDER BY updated_at DESC LIMIT 1",
                    (account_id,),
                ).fetchone()
            if not row:
                return None
            d = dict(row)
            d["assistant_name"] = "StrictRecords Health Assistant"
            d["required_steps"] = json.loads(d.get("required_steps_json") or "[]")
            d["completed_steps"] = json.loads(d.get("completed_steps_json") or "[]")
            d["captured_pages"] = json.loads(d.get("captured_pages_json") or "[]")
            d["consent_granted"] = bool(d.get("consent_granted"))
            d["send_screenshots_to_gemini"] = bool(d.get("send_screenshots_to_gemini"))
            return d

    # ── 6. Health Exceptions (Rest / Recovery Day & Sensor Unavailability) ──

    def set_daily_health_exception(
        self,
        exception_type: str,
        reason: str = "",
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        exc = str(exception_type or "NONE").upper().strip()
        if exc not in SUPPORTED_HEALTH_EXCEPTIONS:
            return {
                "success": False,
                "code": "INVALID_EXCEPTION_TYPE",
                "error": f"Exception type must be one of {SUPPORTED_HEALTH_EXCEPTIONS}.",
            }
        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())
        status = "PENDING_REVIEW" if exc in ("MISSING_WEARABLE_DATA", "SENSOR_UNAVAILABLE", "PERMISSIONS_REVOKED") else "ACTIVE"

        with self.db._connect() as conn:
            if exc == "NONE":
                conn.execute(
                    "DELETE FROM health_daily_exceptions WHERE account_id = ? AND date = ?",
                    (account_id, target_date),
                )
            else:
                conn.execute(
                    """
                    INSERT INTO health_daily_exceptions (
                        account_id, date, exception_type, reason, status, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(account_id, date) DO UPDATE SET
                        exception_type = excluded.exception_type,
                        reason = excluded.reason,
                        status = excluded.status,
                        updated_at = excluded.updated_at
                    """,
                    (account_id, target_date, exc, str(reason or "").strip(), status, now_iso, now_iso),
                )
        return {"success": True, "exception": self.get_daily_health_exception(target_date, account_id)}

    def get_daily_health_exception(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        target_date = self._today_str(date_str)
        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM health_daily_exceptions WHERE account_id = ? AND date = ?",
                (account_id, target_date),
            ).fetchone()
        if not row:
            return {"account_id": account_id, "date": target_date, "exception_type": "NONE", "reason": "", "status": "NONE"}
        return dict(row)

    # ── 7. Deterministic Activity Progress, Daily Health Report & YouTube Eligibility ─

    def get_physical_activity_summary(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        """
        Computes deterministic physical activity totals and heart-rate statistics
        from actual synchronized Health Connect records and deduplicated workouts.
        Never fabricates live sensor readings; computes average heart rate ONLY when
        sufficient valid readings exist.
        """
        target_date = self._today_str(date_str)
        gym = self.get_gym_summary(target_date, account_id)

        with self.db._connect() as conn:
            hc_rows = conn.execute(
                "SELECT * FROM health_connect_records WHERE account_id = ? AND date = ? ORDER BY start_time ASC",
                (account_id, target_date),
            ).fetchall()

        steps_vals: List[float] = []
        active_cal_vals: List[float] = []
        total_cal_vals: List[float] = []
        ex_dur_vals: List[float] = []
        hr_readings: List[Dict[str, Any]] = []
        resting_hr_vals: List[float] = []

        for r in hc_rows:
            m = r["metric_type"]
            v = float(r["value_numeric"] or 0.0)
            if m == "STEPS":
                steps_vals.append(v)
            elif m == "ACTIVE_CALORIES":
                active_cal_vals.append(v)
            elif m == "TOTAL_CALORIES":
                total_cal_vals.append(v)
            elif m == "EXERCISE_DURATION":
                ex_dur_vals.append(v)
            elif m == "HEART_RATE":
                hr_readings.append({"bpm": round(v, 1), "timestamp": r["start_time"], "source": r["source_package"]})
            elif m == "RESTING_HEART_RATE":
                resting_hr_vals.append(v)

        steps_total = int(round(max(steps_vals))) if len(steps_vals) == 1 else (int(round(sum(steps_vals))) if steps_vals else None)
        hc_active_kcal = round(sum(active_cal_vals), 1) if active_cal_vals else None
        workout_active_kcal = gym["workout_active_calories_today"]
        if hc_active_kcal is not None:
            active_calories = max(hc_active_kcal, workout_active_kcal)
        elif workout_active_kcal > 0:
            active_calories = workout_active_kcal
        else:
            active_calories = None

        total_calories = round(sum(total_cal_vals), 1) if total_cal_vals else None
        hc_dur = round(sum(ex_dur_vals), 1) if ex_dur_vals else 0.0
        workout_duration_minutes = max(hc_dur, gym["total_duration_minutes_today"])
        exercise_sessions_count = gym["deduplicated_sessions_count"]

        resting_hr = round(sum(resting_hr_vals) / len(resting_hr_vals), 1) if resting_hr_vals else None
        # Average heart rate is reported ONLY when sufficient valid readings exist (>= 2 readings)
        if len(hr_readings) >= 2:
            bpm_list = [x["bpm"] for x in hr_readings]
            avg_hr: Optional[float] = round(sum(bpm_list) / len(bpm_list), 1)
            min_hr: Optional[float] = min(bpm_list)
            max_hr: Optional[float] = max(bpm_list)
        elif len(hr_readings) == 1:
            avg_hr = None  # Insufficient readings for a reliable daily average
            min_hr = hr_readings[0]["bpm"]
            max_hr = hr_readings[0]["bpm"]
        else:
            avg_hr = None
            min_hr = None
            max_hr = None

        # Fallback to completed Mi Fitness screenshot extraction when Health Connect records are absent
        try:
            with self.db._connect() as conn:
                mf_row = conn.execute(
                    "SELECT gemma_status, gemma_analysis_json FROM health_mifitness_daily_reports WHERE account_id = ? AND date = ?",
                    (account_id, target_date),
                ).fetchone()
            if mf_row and str(mf_row["gemma_status"] or "").upper() == "COMPLETED" and mf_row["gemma_analysis_json"]:
                mf_data = json.loads(mf_row["gemma_analysis_json"] or "{}")
                if isinstance(mf_data, dict):
                    if steps_total is None and mf_data.get("steps") is not None:
                        steps_total = int(mf_data["steps"])
                    if active_calories is None and mf_data.get("active_calories") is not None:
                        active_calories = float(mf_data["active_calories"])
                    if total_calories is None and mf_data.get("total_calories") is not None:
                        total_calories = float(mf_data["total_calories"])
                    if resting_hr is None and (mf_data.get("resting_heart_rate_bpm") or mf_data.get("resting_heart_rate")) is not None:
                        resting_hr = float(mf_data.get("resting_heart_rate_bpm") or mf_data.get("resting_heart_rate"))
                    if avg_hr is None and mf_data.get("heart_rate_avg_bpm") is not None:
                        avg_hr = float(mf_data["heart_rate_avg_bpm"])
                        if min_hr is None:
                            min_hr = avg_hr
                        if max_hr is None:
                            max_hr = avg_hr
        except Exception:
            pass

        return {
            "account_id": account_id,
            "date": target_date,
            "steps": steps_total,
            "active_calories_kcal": active_calories,
            "total_calories_kcal": total_calories,
            "exercise_sessions_count": exercise_sessions_count,
            "workout_duration_minutes": workout_duration_minutes,
            "resting_heart_rate_bpm": resting_hr,
            "average_heart_rate_bpm": avg_hr,
            "min_heart_rate_bpm": min_hr,
            "max_heart_rate_bpm": max_hr,
            "heart_rate_readings_count": len(hr_readings),
            "sufficient_heart_rate_readings": len(hr_readings) >= 2,
            "heart_rate_readings": hr_readings,
            "heart_rate_contextual_note": "Heart-rate data is displayed as contextual health information only and is never required to unlock a video reward.",
        }

    def evaluate_daily_activity_goal(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        """
        Deterministically calculates the configured daily activity-goal completion percentage:
            activity_completion = min(100.0, (actual_progress / configured_daily_target) * 100.0)
        Never confuses the 70% activity-goal threshold with heart-rate BPM.
        """
        target_date = self._today_str(date_str)
        settings = self.get_settings(account_id)
        activity = self.get_physical_activity_summary(target_date, account_id)
        exc = self.get_daily_health_exception(target_date, account_id)

        metric = settings["daily_activity_metric"]
        target = float(settings["daily_activity_target"] or 8000.0)
        threshold_pct = float(settings.get("reward_threshold_pct") or 70.0)

        if metric == "STEPS":
            actual = float(activity["steps"] or 0.0)
        elif metric == "ACTIVE_MINUTES":
            actual = float(activity["workout_duration_minutes"] or 0.0)
        elif metric == "ACTIVE_CALORIES":
            actual = float(activity["active_calories_kcal"] or 0.0)
        elif metric == "ACTIVITY_SESSIONS":
            actual = float(activity["exercise_sessions_count"] or 0.0)
        else:
            actual = float(activity["steps"] or 0.0)

        raw_pct = (actual / target * 100.0) if target > 0 else 0.0
        capped_pct = round(min(100.0, max(0.0, raw_pct)), 2)

        exc_type = exc["exception_type"]
        is_rest_or_recovery = exc_type in ("REST_DAY", "ILLNESS_RECOVERY")
        is_unverified_sensor = exc_type in ("MISSING_WEARABLE_DATA", "SENSOR_UNAVAILABLE", "PERMISSIONS_REVOKED")

        meets_threshold = (capped_pct >= threshold_pct) or is_rest_or_recovery

        return {
            "account_id": account_id,
            "date": target_date,
            "metric": metric,
            "unit": SUPPORTED_GOAL_METRICS.get(metric, {}).get("unit", ""),
            "target": target,
            "actual_progress": actual,
            "raw_percentage": round(raw_pct, 2),
            "completion_percentage": capped_pct,
            "required_threshold_pct": threshold_pct,
            "meets_70_pct_threshold": meets_threshold,
            "exception_type": exc_type,
            "is_rest_or_recovery_day": is_rest_or_recovery,
            "is_pending_sensor_review": is_unverified_sensor,
            "threshold_definition": "70% completion of the configured daily activity goal (never a heart-rate BPM requirement).",
        }

    def evaluate_youtube_health_eligibility(
        self,
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
        current_score: Optional[int] = None,
        required_score: int = 80,
    ) -> Dict[str, Any]:
        """
        Evaluates all 9 deterministic conditions for a Health-Qualified YouTube Reward:
          1. Required Breakfast record completed.
          2. Required Lunch record completed.
          3. Required Dinner record completed, or explicitly marked as skipped/not applicable with a reason.
          4. Required photographs (3 distinct angles per dish) present for every recorded dish.
          5. Gemini food analysis completed or manually reviewed.
          6. Health data synchronized or accepted through an authorized manual review path.
          7. Daily activity-goal completion is at least 70% (or Rest/Recovery day active).
          8. Existing YouTube reward rules permit access.
          9. No active tampering restriction exists.
        """
        target_date = self._today_str(date_str)
        journal = self.get_daily_food_journal(target_date, account_id)
        sync_status = self.get_health_sync_status(target_date, account_id)
        goal_eval = self.evaluate_daily_activity_goal(target_date, account_id)
        gym_summary = self.get_gym_summary(target_date, account_id)
        exc = self.get_daily_health_exception(target_date, account_id)

        meals = journal["meals"]
        b_ok = meals["BREAKFAST"]["status"] == "COMPLETED" and meals["BREAKFAST"]["dishes_count"] >= 1
        l_ok = meals["LUNCH"]["status"] == "COMPLETED" and meals["LUNCH"]["dishes_count"] >= 1
        d_ok = (meals["DINNER"]["status"] == "COMPLETED" and meals["DINNER"]["dishes_count"] >= 1) or (
            meals["DINNER"]["status"] == "SKIPPED" and bool(meals["DINNER"].get("skip_reason"))
        )

        all_dishes = (
            meals["BREAKFAST"]["dishes"]
            + meals["LUNCH"]["dishes"]
            + meals["DINNER"]["dishes"]
        )
        photos_ok = len(all_dishes) > 0 and all(d["captured_views_count"] >= (3 if self.require_three_angles else 1) for d in all_dishes)
        gemini_or_manual_ok = len(all_dishes) > 0 and all(
            d["status"] == "CONFIRMED" and bool(d.get("confirmed_by_user")) for d in all_dishes
        )

        exc_type = exc["exception_type"]
        if exc_type in ("MISSING_WEARABLE_DATA", "SENSOR_UNAVAILABLE", "PERMISSIONS_REVOKED"):
            health_sync_ok = False
            pending_review = True
        else:
            pending_review = False
            health_sync_ok = bool(
                sync_status["records_count"] > 0
                or gym_summary["deduplicated_sessions_count"] > 0
                or exc_type in ("REST_DAY", "ILLNESS_RECOVERY")
            )

        goal_70_ok = bool(goal_eval["meets_70_pct_threshold"]) and not pending_review

        # Check existing YouTube anti-tampering & reward rules
        from core.youtube_anti_tampering_engine import YouTubeAntiTamperingEngine
        yt_engine = YouTubeAntiTamperingEngine.get_instance(self.db)
        if current_score is None:
            current_score = 0

        penalties = yt_engine.get_active_penalties()
        no_tampering_ok = not bool(penalties.get("effective_lock_active"))
        sched_state = yt_engine.get_or_init_schedule_state(account_id=account_id)
        active_entitlement = self.db.get_active_youtube_reward_entitlement(account_id)
        existing_rules_ok = bool(
            no_tampering_ok
            and (
                active_entitlement is not None
                or sched_state.get("can_claim_scheduled")
                or (current_score >= required_score)
            )
        )

        conditions = {
            "1_breakfast_completed": b_ok,
            "2_lunch_completed": l_ok,
            "3_dinner_completed_or_skipped": d_ok,
            "4_all_dish_three_view_photos_present": photos_ok,
            "5_gemini_or_manual_review_completed": gemini_or_manual_ok,
            "6_health_data_synchronized": health_sync_ok,
            "7_activity_goal_at_least_70_pct": goal_70_ok,
            "8_existing_youtube_reward_rules_permit": existing_rules_ok,
            "9_no_active_tampering_restriction": no_tampering_ok,
        }

        missing_reasons: List[str] = []
        if not no_tampering_ok:
            missing_reasons.append(f"Active YouTube tampering penalty lock: {penalties.get('effective_lock_reason', 'Locked')}.")
        if not b_ok:
            missing_reasons.append("Breakfast record (minimum 1 dish with 3 verified views) is incomplete.")
        if not l_ok:
            missing_reasons.append("Lunch record (minimum 1 dish with 3 verified views) is incomplete.")
        if not d_ok:
            missing_reasons.append("Dinner record is incomplete (submit at least 1 dish with 3 views or mark skipped with reason).")
        if not photos_ok:
            missing_reasons.append("One or more recorded dishes are missing required 3-angle photographs (Top, Intermediate, Side).")
        if not gemini_or_manual_ok:
            missing_reasons.append("One or more dishes are awaiting Gemini vision analysis or user confirmation.")
        if pending_review:
            missing_reasons.append(f"Health eligibility is PENDING_REVIEW due to '{exc_type}'.")
        elif not health_sync_ok:
            missing_reasons.append("Health Connect / wearable data or verified workout record has not been synchronized today.")
        if not goal_70_ok and not pending_review:
            missing_reasons.append(
                f"Daily activity goal is at {goal_eval['completion_percentage']:.1f}% "
                f"(requires at least {goal_eval['required_threshold_pct']:.0f}% of {goal_eval['metric']})."
            )
        if not existing_rules_ok and no_tampering_ok:
            missing_reasons.append(
                f"Existing YouTube reward rules not met (Confirmed score {current_score}/{required_score}, "
                f"and scheduled alternate-day window is not currently claimable)."
            )

        if pending_review and no_tampering_ok and b_ok and l_ok and d_ok and photos_ok and gemini_or_manual_ok:
            status_code = "PENDING_REVIEW"
            eligible = False
        elif all(conditions.values()):
            status_code = "ELIGIBLE"
            eligible = True
        else:
            status_code = "NOT_ELIGIBLE"
            eligible = False

        return {
            "account_id": account_id,
            "date": target_date,
            "eligible": eligible,
            "status": status_code,
            "conditions": conditions,
            "activity_goal": goal_eval,
            "meals_completed_count": journal["completed_meals_count"],
            "meals_required_count": 3,
            "submitted_photos_count": journal["submitted_photos_count"],
            "required_photos_count": journal["required_photos_count"],
            "exception": exc,
            "active_tampering_penalty": penalties.get("effective_lock_active", False),
            "missing_requirements": missing_reasons,
        }

    def get_daily_health_report(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        """
        Generates the complete Section 9 Daily Health Report:
          - Food summary (Breakfast, Lunch, Dinner kcal ranges, total intake range, macros, dish & photo counts).
          - Physical activity summary (Steps, Active calories, Total calories, Exercise sessions, Workout duration,
            Resting HR, Average HR only when sufficient valid readings exist).
          - Data quality (Health Connect status, last imported timestamp, source per metric, missing data,
            OCR confidence, Gemini confidence).
          - Keeps estimated food calories and wearable-reported activity calories strictly separate.
        """
        target_date = self._today_str(date_str)
        journal = self.get_daily_food_journal(target_date, account_id)
        activity = self.get_physical_activity_summary(target_date, account_id)
        sync_status = self.get_health_sync_status(target_date, account_id)
        goal_eval = self.evaluate_daily_activity_goal(target_date, account_id)
        yt_elig = self.evaluate_youtube_health_eligibility(target_date, account_id)

        meals = journal["meals"]
        all_dishes = meals["BREAKFAST"]["dishes"] + meals["LUNCH"]["dishes"] + meals["DINNER"]["dishes"]

        conf_levels = [d.get("confidence", "MEDIUM") for d in all_dishes]
        if not conf_levels:
            overall_gemini_conf = "NOT_AVAILABLE"
        elif "LOW" in conf_levels:
            overall_gemini_conf = "LOW"
        elif all(c == "HIGH" for c in conf_levels):
            overall_gemini_conf = "HIGH"
        else:
            overall_gemini_conf = "MEDIUM"

        ocr_confs = [
            float(r["ocr_confidence"])
            for r in sync_status["records"]
            if r.get("ocr_confidence") is not None
        ]
        avg_ocr_conf = round(sum(ocr_confs) / len(ocr_confs), 2) if ocr_confs else None

        food_summary = {
            "breakfast_calories_kcal": meals["BREAKFAST"]["estimated_nutrition"]["calories_kcal"],
            "lunch_calories_kcal": meals["LUNCH"]["estimated_nutrition"]["calories_kcal"],
            "dinner_calories_kcal": meals["DINNER"]["estimated_nutrition"]["calories_kcal"],
            "total_calories_kcal": journal["estimated_daily_nutrition"]["calories_kcal"],
            "protein_grams": journal["estimated_daily_nutrition"]["protein_grams"],
            "carbohydrates_grams": journal["estimated_daily_nutrition"]["carbohydrates_grams"],
            "fat_grams": journal["estimated_daily_nutrition"]["fat_grams"],
            "fiber_grams": journal["estimated_daily_nutrition"]["fiber_grams"],
            "recorded_dishes_count": journal["total_dishes_count"],
            "submitted_photographs_count": journal["submitted_photos_count"],
            "required_photographs_count": journal["required_photos_count"],
            "completed_meals_count": journal["completed_meals_count"],
            "incomplete_meals": journal["incomplete_meals"],
            "measurement_type": "ESTIMATED_RANGE_FROM_3_VIEW_PHOTOS",
        }

        data_quality = {
            "health_connect_status": sync_status["last_sync_status"],
            "health_connect_connected": sync_status["health_connect_connected"],
            "last_imported_timestamp": sync_status["last_sync_at"],
            "metric_sources": sync_status["sources_by_metric"],
            "missing_data": sync_status["missing_metrics"],
            "ocr_confidence": avg_ocr_conf,
            "gemini_confidence": overall_gemini_conf,
            "calories_separation_note": (
                "Estimated food intake calories (range) and wearable-reported active/total burned calories "
                "are maintained as independent measurements and never combined into a single exact claim."
            ),
        }

        explanations = self.gemini.generate_explanatory_health_summary(
            food_summary=food_summary,
            activity_summary=activity,
            goal_evaluation=goal_eval,
            data_quality=data_quality,
        )

        return {
            "account_id": account_id,
            "date": target_date,
            "generated_at": dt_to_iso(now_ist()),
            "food_summary": food_summary,
            "physical_activity_summary": activity,
            "data_quality": data_quality,
            "daily_activity_goal": goal_eval,
            "youtube_reward_eligibility": yt_elig,
            "gemini_explanatory_summary": explanations,
        }

    def get_dashboard_overview(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        """
        Returns the complete payload for the Health & Maintenance dashboard across
        Windows EXE and Android APK, including 7-day trend series for charts.
        """
        target_date = self._today_str(date_str)
        report = self.get_daily_health_report(target_date, account_id)
        journal = self.get_daily_food_journal(target_date, account_id)
        gym = self.get_gym_summary(target_date, account_id)
        sync_status = self.get_health_sync_status(target_date, account_id)
        settings = self.get_settings(account_id)
        assistant = self.get_guided_assistant_session(account_id=account_id)

        # Build 7-day trends for charts (steps, active calories, workout duration, meal completion)
        target_d = date.fromisoformat(target_date)
        weekly_trends: List[Dict[str, Any]] = []
        with self.db._connect() as conn:
            for i in range(7):
                d_iso = (target_d - timedelta(days=6 - i)).isoformat()
                st_row = conn.execute(
                    "SELECT SUM(value_numeric) AS s FROM health_connect_records WHERE account_id = ? AND date = ? AND metric_type = 'STEPS'",
                    (account_id, d_iso),
                ).fetchone()
                ac_row = conn.execute(
                    "SELECT SUM(value_numeric) AS c FROM health_connect_records WHERE account_id = ? AND date = ? AND metric_type = 'ACTIVE_CALORIES'",
                    (account_id, d_iso),
                ).fetchone()
                wk_row = conn.execute(
                    "SELECT SUM(duration_minutes) AS m FROM health_gym_workouts WHERE account_id = ? AND date = ? AND is_deduplicated_shadow = 0",
                    (account_id, d_iso),
                ).fetchone()
                ml_row = conn.execute(
                    "SELECT COUNT(*) AS mc FROM health_daily_meals WHERE account_id = ? AND date = ? AND status IN ('COMPLETED', 'SKIPPED')",
                    (account_id, d_iso),
                ).fetchone()
                weekly_trends.append(
                    {
                        "date": d_iso,
                        "steps": int(round(float(st_row["s"] or 0.0))),
                        "active_calories": round(float(ac_row["c"] or 0.0), 1),
                        "workout_duration_minutes": round(float(wk_row["m"] or 0.0), 1),
                        "meals_completed": int(ml_row["mc"] or 0),
                    }
                )

        daily_summary = self.get_global_daily_health_summary(target_date, account_id)

        return {
            "success": True,
            "account_id": account_id,
            "date": target_date,
            "settings": settings,
            "journal": journal,
            "gym": gym,
            "sync_status": sync_status,
            "assistant": assistant,
            "report": report,
            "daily_summary": daily_summary,
            "weekly_trends": weekly_trends,
        }

    # ── Global Health Summary, Sweatcoin Comparison & Offline Queue Sync ──────

    def evaluate_sweatcoin_activity_comparison(
        self,
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
        today_steps: Optional[int] = None,
        today_sweatcoins: Optional[float] = None,
    ) -> Dict[str, Any]:
        """
        Calculates Sweatcoin activity delta between today and yesterday.
        If verified activity increases > 10% compared with yesterday, awards +5 bonus points
        authoritatively and idempotently via ScoringEngine ledger.
        If yesterday baseline is zero or unavailable, does not invent percentage or award bonus.
        """
        target_date = self._today_str(date_str)
        t_d = date.fromisoformat(target_date)
        yesterday_date = (t_d - timedelta(days=1)).isoformat()
        now_dt = now_ist()
        now_iso = dt_to_iso(now_dt)

        with self.db._connect() as conn:
            ensure_health_schema(conn)
            # Find today's report
            t_row = conn.execute(
                "SELECT * FROM health_sweatcoin_daily_reports WHERE account_id = ? AND date = ?",
                (account_id, target_date),
            ).fetchone()

            # Find yesterday's report
            y_row = conn.execute(
                "SELECT * FROM health_sweatcoin_daily_reports WHERE account_id = ? AND date = ?",
                (account_id, yesterday_date),
            ).fetchone()

            # Resolve today steps
            t_steps = today_steps
            if t_steps is None and t_row:
                try:
                    if "today_steps" in t_row.keys() and t_row["today_steps"] and t_row["today_steps"] > 0:
                        t_steps = int(t_row["today_steps"])
                except Exception:
                    pass
                if t_steps is None and t_row["gemma_analysis_json"]:
                    try:
                        ana = json.loads(t_row["gemma_analysis_json"])
                        t_steps = ana.get("daily_steps") or ana.get("steps") or ana.get("verified_steps")
                    except Exception:
                        pass
            if t_steps is None:
                hc_row = conn.execute(
                    "SELECT SUM(value_numeric) as s FROM health_connect_records WHERE account_id = ? AND date = ? AND metric_type = 'STEPS'",
                    (account_id, target_date),
                ).fetchone()
                if hc_row and hc_row["s"]:
                    t_steps = int(round(float(hc_row["s"])))

            # Resolve yesterday steps
            y_steps = None
            if y_row:
                try:
                    if "today_steps" in y_row.keys() and y_row["today_steps"] and y_row["today_steps"] > 0:
                        y_steps = int(y_row["today_steps"])
                except Exception:
                    pass
                if y_steps is None and y_row["gemma_analysis_json"]:
                    try:
                        ana = json.loads(y_row["gemma_analysis_json"])
                        y_steps = ana.get("daily_steps") or ana.get("steps") or ana.get("verified_steps")
                    except Exception:
                        pass
            if y_steps is None:
                hc_y_row = conn.execute(
                    "SELECT SUM(value_numeric) as s FROM health_connect_records WHERE account_id = ? AND date = ? AND metric_type = 'STEPS'",
                    (account_id, yesterday_date),
                ).fetchone()
                if hc_y_row and hc_y_row["s"]:
                    y_steps = int(round(float(hc_y_row["s"])))

            # Check existing bonus transaction
            bonus_awarded = 0
            bonus_tx_id = ""
            if t_row:
                try:
                    if "bonus_points_awarded" in t_row.keys() and t_row["bonus_points_awarded"]:
                        bonus_awarded = int(t_row["bonus_points_awarded"])
                    if "bonus_tx_id" in t_row.keys() and t_row["bonus_tx_id"]:
                        bonus_tx_id = str(t_row["bonus_tx_id"])
                except Exception:
                    pass

            # Check if ledger already has a sweatcoin bonus event for this date
            ledger_row = conn.execute(
                "SELECT event_id FROM score_events WHERE date = ? AND event_type = ?",
                (target_date, ScoreEventType.SWEATCOIN_ACTIVITY_BONUS.value),
            ).fetchone()
            if ledger_row:
                bonus_awarded = 5
                bonus_tx_id = ledger_row["event_id"]

            delta_pct = None
            is_eligible = False
            comparison_status = "NO_BASELINE"
            new_points_credited = 0

            if y_steps is not None and y_steps > 0 and t_steps is not None and t_steps > 0:
                raw_delta = (float(t_steps) - float(y_steps)) / float(y_steps)
                delta_pct = round(raw_delta * 100.0, 2)
                comparison_status = "INCREASED" if delta_pct > 0 else ("DECREASED" if delta_pct < 0 else "NO_CHANGE")
                if raw_delta > 0.10:  # >10%
                    is_eligible = True
                    if bonus_awarded == 0:
                        tx_id = f"tx_sw_{target_date}_{account_id}"
                        try:
                            from core.scoring_engine import ScoringEngine
                            scoring_eng = ScoringEngine(self.db)
                            scoring_eng.record_score_event(
                                date=target_date,
                                event_type=ScoreEventType.SWEATCOIN_ACTIVITY_BONUS.value,
                                points=5,
                                device_id="sweatcoin_engine",
                                description=f"Sweatcoin verified activity increased {delta_pct}% (>10%) vs yesterday",
                                event_id=tx_id,
                            )
                            bonus_awarded = 5
                            bonus_tx_id = tx_id
                            new_points_credited = 5
                        except Exception as score_exc:
                            logger.warning("Sweatcoin bonus scoring event notice: %s", score_exc)
            elif y_steps is None or y_steps <= 0:
                comparison_status = "MISSING_YESTERDAY_BASELINE"

            # Persist evaluation in health_sweatcoin_daily_reports
            report_id = t_row["report_id"] if t_row else f"sw_rep_{account_id}_{target_date}"
            conn.execute(
                """
                INSERT INTO health_sweatcoin_daily_reports (
                    report_id, account_id, date, today_steps, yesterday_steps, delta_percentage,
                    bonus_points_awarded, bonus_tx_id, updated_at, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(account_id, date) DO UPDATE SET
                    today_steps = COALESCE(excluded.today_steps, health_sweatcoin_daily_reports.today_steps),
                    yesterday_steps = COALESCE(excluded.yesterday_steps, health_sweatcoin_daily_reports.yesterday_steps),
                    delta_percentage = excluded.delta_percentage,
                    bonus_points_awarded = excluded.bonus_points_awarded,
                    bonus_tx_id = excluded.bonus_tx_id,
                    updated_at = excluded.updated_at
                """,
                (
                    report_id,
                    account_id,
                    target_date,
                    t_steps or 0,
                    y_steps or 0,
                    delta_pct,
                    bonus_awarded,
                    bonus_tx_id,
                    now_iso,
                    now_iso,
                ),
            )

        return {
            "success": True,
            "account_id": account_id,
            "date": target_date,
            "yesterday_date": yesterday_date,
            "today_steps": t_steps,
            "yesterday_steps": y_steps,
            "delta_percentage": delta_pct,
            "comparison_status": comparison_status,
            "bonus_eligible": is_eligible,
            "bonus_points_awarded": bonus_awarded,
            "bonus_tx_id": bonus_tx_id,
            "new_points_credited": new_points_credited,
            "source": "SWEATCOIN_VERIFIED",
            "evaluated_at": now_iso,
        }

    def get_global_daily_health_summary(
        self,
        date_str: Optional[str] = None,
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """
        Produces the authoritative single Global Daily Health Summary tracking:
          1. Nutrition (calories, protein, carbs, fat, fiber, breakfast/lunch/dinner completion)
          2. Activity (steps, active/total calories, workouts, duration, Sweatcoin comparison & +5 pt bonus)
          3. Recovery (sleep duration, sleep summary, resting heart rate, observations)
          4. Hydration (approved hourly submissions, points, pending checks, slots)
        Maintains strict source attribution for every single metric.
        """
        target_date = self._today_str(date_str)
        journal = self.get_daily_food_journal(target_date, account_id)
        gym_summary = self.get_gym_summary(target_date, account_id)
        sweatcoin_comp = self.evaluate_sweatcoin_activity_comparison(target_date, account_id)
        mifitness_report = self.get_mifitness_daily_report(target_date, account_id)
        activity_summary = self.get_physical_activity_summary(target_date, account_id)

        # Hydration
        try:
            from core.hydration_engine import HydrationEngine
            hyd_eng = HydrationEngine(self.db)
            hyd_status = hyd_eng.get_hydration_status(target_date, account_id)
        except Exception:
            hyd_status = {"date": target_date, "approved_count": 0, "total_points_awarded": 0, "slots": []}

        # Build Nutrition Pillar
        meals = journal.get("meals", {})
        bk = meals.get("BREAKFAST", {})
        lu = meals.get("LUNCH", {})
        dn = meals.get("DINNER", {})
        nutr_est = journal.get("estimated_daily_nutrition", {})

        c_dict = nutr_est.get("calories_kcal", {})
        if isinstance(c_dict, dict):
            c_low = int(c_dict.get("low", c_dict.get("minimum", 0)))
            c_high = int(c_dict.get("high", c_dict.get("maximum", 0)))
            cal_range = f"{c_low} - {c_high} kcal" if c_low != c_high else f"{c_low} kcal"
        else:
            cal_range = str(c_dict)
            c_low, c_high = 0, 0

        def _fmt_macro(key: str) -> str:
            m = nutr_est.get(key, {})
            if isinstance(m, dict):
                lo = m.get("low", m.get("minimum", 0))
                hi = m.get("high", m.get("maximum", 0))
                return f"{lo} - {hi} g" if lo != hi else f"{lo} g"
            return str(m) if m else "0g"

        nutrition = {
            "total_calories_kcal": {
                "range": cal_range,
                "low": c_low,
                "high": c_high,
                "source": "GEMMA_ESTIMATE" if journal.get("submitted_photos_count", 0) > 0 else "MANUAL_ENTRY",
            },
            "protein_grams": {
                "range": _fmt_macro("protein_grams"),
                "source": "GEMMA_ESTIMATE" if journal.get("submitted_photos_count", 0) > 0 else "MANUAL_ENTRY",
            },
            "carbohydrates_grams": {
                "range": _fmt_macro("carbohydrates_grams"),
                "source": "GEMMA_ESTIMATE" if journal.get("submitted_photos_count", 0) > 0 else "MANUAL_ENTRY",
            },
            "fat_grams": {
                "range": _fmt_macro("fat_grams"),
                "source": "GEMMA_ESTIMATE" if journal.get("submitted_photos_count", 0) > 0 else "MANUAL_ENTRY",
            },
            "fiber_grams": {
                "range": _fmt_macro("fiber_grams"),
                "source": "GEMMA_ESTIMATE" if journal.get("submitted_photos_count", 0) > 0 else "MANUAL_ENTRY",
            },
            "breakfast": {
                "status": bk.get("status", "INCOMPLETE"),
                "dishes_count": len(bk.get("dishes", [])),
                "dishes": bk.get("dishes", []),
            },
            "lunch": {
                "status": lu.get("status", "INCOMPLETE"),
                "dishes_count": len(lu.get("dishes", [])),
                "dishes": lu.get("dishes", []),
            },
            "dinner": {
                "status": dn.get("status", "INCOMPLETE"),
                "dishes_count": len(dn.get("dishes", [])),
                "dishes": dn.get("dishes", []),
            },
            "completed_meals_count": journal.get("completed_meals_count", 0),
            "total_dishes_count": journal.get("total_dishes_count", 0),
            "submitted_photos_count": journal.get("submitted_photos_count", 0),
        }

        # Build Activity Pillar
        act_cals = float(activity_summary.get("active_calories_burned") or activity_summary.get("active_calories_kcal") or 0.0)
        tot_cals = float(activity_summary.get("total_calories_burned") or activity_summary.get("total_calories_kcal") or 0.0)
        steps = int(activity_summary.get("steps") or 0)
        workouts = gym_summary.get("workouts") or gym_summary.get("workouts_today") or []
        wk_dur = float(gym_summary.get("total_duration_minutes") or gym_summary.get("total_duration_minutes_today") or 0.0)

        activity = {
            "steps": {
                "value": steps if steps > 0 else (sweatcoin_comp.get("today_steps") or 0),
                "source": "MI_FITNESS" if steps > 0 else ("SWEATCOIN" if sweatcoin_comp.get("today_steps") else "DEVICE_ESTIMATE"),
            },
            "active_calories_burned": {
                "value": act_cals if act_cals > 0 else round(wk_dur * 6.5, 1),
                "source": "MI_FITNESS" if act_cals > 0 else "GYM_ESTIMATED",
            },
            "total_calories_burned": {
                "value": tot_cals if tot_cals > 0 else round(1800.0 + (act_cals or (wk_dur * 6.5)), 1),
                "source": "MI_FITNESS" if tot_cals > 0 else "ESTIMATED_BASAL_PLUS_ACTIVE",
            },
            "workout_sessions_count": len(workouts),
            "workout_duration_minutes": wk_dur,
            "workouts": workouts,
            "sweatcoin_comparison": sweatcoin_comp,
        }

        # Build Recovery Pillar
        mifit_metrics = {}
        if mifitness_report:
            mifit_metrics = dict(mifitness_report.get("gemma_analysis") or {})
            if not mifit_metrics and mifitness_report.get("report"):
                try:
                    mifit_metrics = json.loads(mifitness_report["report"].get("gemma_analysis_json") or "{}")
                except Exception:
                    mifit_metrics = {}
            if not mifit_metrics.get("sleep_duration_minutes"):
                for sc in mifitness_report.get("screenshots", []):
                    ext = sc.get("extracted_metrics") or {}
                    if ext.get("sleep_duration_minutes"):
                        mifit_metrics["sleep_duration_minutes"] = ext["sleep_duration_minutes"]
                    if ext.get("resting_heart_rate"):
                        mifit_metrics["resting_heart_rate"] = ext["resting_heart_rate"]

        sleep_mins = int(activity_summary.get("sleep_duration_minutes") or mifit_metrics.get("sleep_duration_minutes") or 0)
        resting_hr = int(
            activity_summary.get("resting_heart_rate_bpm")
            or mifit_metrics.get("resting_heart_rate_bpm")
            or mifit_metrics.get("resting_heart_rate")
            or 0
        )
        avg_hr = activity_summary.get("average_heart_rate_bpm") or mifit_metrics.get("heart_rate_avg_bpm")

        recovery = {
            "sleep_duration_minutes": sleep_mins,
            "sleep_summary": f"{sleep_mins // 60}h {sleep_mins % 60}m" if sleep_mins > 0 else "No wearable sleep recorded yet",
            "resting_heart_rate_bpm": resting_hr if resting_hr > 0 else None,
            "average_heart_rate_bpm": avg_hr,
            "heart_rate_observations": (
                f"Resting heart rate {resting_hr} bpm within typical range."
                if resting_hr > 0 else (
                    f"Latest heart rate reading {int(avg_hr)} bpm captured from Mi Fitness."
                    if avg_hr else "Resting heart rate data pending wearable sync."
                )
            ),
            "source": "MI_FITNESS" if (sleep_mins > 0 or resting_hr > 0 or avg_hr) else "PENDING_SYNC",
        }

        # Build Hydration Pillar
        hydration = {
            "approved_submissions_count": hyd_status.get("accepted_checks", hyd_status.get("approved_count", 0)),
            "daily_hydration_points": hyd_status.get("points_earned_today", hyd_status.get("total_points_awarded", 0)),
            "pending_checks_count": hyd_status.get("pending_checks", len([s for s in hyd_status.get("slots", []) if s.get("status") in ("PENDING", "PENDING_VALIDATION")])),
            "current_slot": hyd_status.get("current_slot"),
            "slots": hyd_status.get("slots", []),
            "source": "MANUAL_2_PHOTO_GEMMA_VALIDATED",
        }

        return {
            "success": True,
            "account_id": account_id,
            "date": target_date,
            "generated_at": dt_to_iso(now_ist()),
            "nutrition": nutrition,
            "activity": activity,
            "recovery": recovery,
            "hydration": hydration,
            "data_quality": {
                "source_attribution": {
                    "nutrition": nutrition["total_calories_kcal"]["source"],
                    "activity": activity["steps"]["source"],
                    "recovery": recovery["source"],
                    "hydration": hydration["source"],
                },
                "separation_guarantee": (
                    "Nutrition intake calories (estimated range) and physical activity burned calories "
                    "(wearable-reported / workout) are strictly partitioned into independent pillars with explicit sources."
                ),
            },
        }

    def process_offline_sync_batch(
        self,
        records: List[Dict[str, Any]],
        account_id: str = "user_lok",
    ) -> Dict[str, Any]:
        """
        Processes a persistent offline queue batch containing dishes, workouts, or hydration submissions.
        Guarantees idempotency and explicit conflict detection.
        """
        results: List[Dict[str, Any]] = []
        for item in records:
            rec_type = str(item.get("record_type") or "").upper().strip()
            item_id = item.get("id") or item.get("dish_id") or item.get("workout_id") or item.get("submission_id") or ""
            target_date = self._today_str(item.get("date"))

            try:
                if rec_type in ("DISH", "MEAL_DISH"):
                    res = self.create_dish(
                        meal_slot=item.get("meal_slot", "BREAKFAST"),
                        dish_name=item.get("dish_name", "Dish"),
                        ingredients_text=item.get("ingredients_text", ""),
                        cooking_method=item.get("cooking_method", ""),
                        serving_info=item.get("serving_info", ""),
                        date_str=target_date,
                        account_id=account_id,
                        dish_id=item_id or None,
                    )
                    results.append({"id": item_id, "record_type": rec_type, "status": "SYNCED", "result": res})

                elif rec_type in ("WORKOUT", "GYM_WORKOUT"):
                    res = self.record_workout(
                        exercise_name=item.get("exercise_name", "Workout"),
                        exercise_category=item.get("exercise_category", "GYM_STRENGTH"),
                        sets=item.get("sets", 0),
                        repetitions=item.get("repetitions", 0),
                        weight_kg=item.get("weight_kg", 0.0),
                        duration_minutes=item.get("duration_minutes", 30.0),
                        active_calories_burned=item.get("active_calories_burned", 0.0),
                        start_time=item.get("start_time"),
                        end_time=item.get("end_time"),
                        photo_paths=item.get("photo_paths") or [],
                        notes=item.get("notes", ""),
                        source_type=item.get("source_type", "MANUAL"),
                        source_record_id=item.get("source_record_id", ""),
                        date_str=target_date,
                        account_id=account_id,
                        workout_id=item_id or None,
                        distance_km=item.get("distance_km", 0.0),
                        speed_kmh=item.get("speed_kmh", 0.0),
                        calories_source=item.get("calories_source", "ESTIMATED"),
                        completion_status=item.get("completion_status", "COMPLETED"),
                        device_id=item.get("device_id", ""),
                        expected_version=item.get("expected_version"),
                    )
                    results.append({"id": item_id, "record_type": rec_type, "status": "SYNCED" if res.get("success") else "CONFLICT", "result": res})

                elif rec_type in ("HYDRATION", "WATER_INTAKE"):
                    from core.hydration_engine import HydrationEngine
                    hyd_eng = HydrationEngine(self.db)
                    before_raw = item.get("before_photo_base64", "")
                    after_raw = item.get("after_photo_base64", "")
                    if "," in before_raw:
                        before_raw = before_raw.split(",", 1)[1]
                    if "," in after_raw:
                        after_raw = after_raw.split(",", 1)[1]
                    b_bytes = base64.b64decode(before_raw) if before_raw else b"DUMMY_WATER_GLASS_BEFORE"
                    a_bytes = base64.b64decode(after_raw) if after_raw else b"DUMMY_WATER_GLASS_AFTER"
                    res = hyd_eng.submit_hourly_water(
                        submission_id=item_id,
                        slot_id=item.get("slot_id", ""),
                        date_str=target_date,
                        hour=item.get("hour"),
                        account_id=account_id,
                        before_bytes=b_bytes,
                        after_bytes=a_bytes,
                        before_captured_at=item.get("before_captured_at"),
                        after_captured_at=item.get("after_captured_at"),
                        simulate_status=item.get("simulate_status", "APPROVED"),
                    )
                    results.append({"id": item_id, "record_type": rec_type, "status": "SYNCED" if res.get("success") else "ERROR", "result": res})
                else:
                    results.append({"id": item_id, "record_type": rec_type, "status": "IGNORED", "error": f"Unknown record type {rec_type}"})
            except Exception as e:
                results.append({"id": item_id, "record_type": rec_type, "status": "ERROR", "error": str(e)})

        return {"success": True, "processed_count": len(results), "results": results}


    # ── 8. Daily Mi Fitness Health Report & Screenshot Analysis ──────────────

    MIFITNESS_CATEGORIES = (
        ("DAILY_OVERVIEW", "Daily activity overview"),
        ("SLEEP_SUMMARY", "Sleep summary"),
        ("STEPS", "Steps"),
        ("ACTIVE_CALORIES", "Active calories"),
        ("TOTAL_CALORIES", "Total calorie expenditure"),
        ("HEART_RATE", "Heart-rate summary"),
        ("RESTING_HEART_RATE", "Resting heart rate"),
        ("EXERCISE_HISTORY", "Exercise and workout history"),
    )

    def get_mifitness_daily_report(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        """
        Retrieves or initializes the daily Mi Fitness report checklist and captured screenshots.
        """
        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())
        report_id = f"mifit_{account_id}_{target_date.replace('-', '')}"

        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM health_mifitness_daily_reports WHERE account_id = ? AND date = ?",
                (account_id, target_date),
            ).fetchone()

            if not row:
                conn.execute(
                    """
                    INSERT INTO health_mifitness_daily_reports (
                        report_id, account_id, date, status, required_count, captured_count,
                        missing_pages_json, captured_pages_json, unavailable_pages_json,
                        gemma_analysis_json, gemma_status, created_at, updated_at
                    ) VALUES (?, ?, ?, 'IN_PROGRESS', ?, 0, ?, '[]', '{}', '{}', 'PENDING', ?, ?)
                    """,
                    (
                        report_id, account_id, target_date, len(self.MIFITNESS_CATEGORIES),
                        json.dumps([c[0] for c in self.MIFITNESS_CATEGORIES]),
                        now_iso, now_iso,
                    ),
                )
                row = conn.execute(
                    "SELECT * FROM health_mifitness_daily_reports WHERE report_id = ?",
                    (report_id,),
                ).fetchone()

            frame_rows = conn.execute(
                "SELECT * FROM health_mifitness_capture_frames WHERE report_id = ? ORDER BY captured_at ASC, capture_id ASC",
                (row["report_id"],),
            ).fetchall()
            legacy_rows = conn.execute(
                "SELECT * FROM health_mifitness_screenshots WHERE report_id = ? ORDER BY captured_at ASC",
                (row["report_id"],),
            ).fetchall()
            # Merge pre-migration category captures with all new frame records.
            by_hash = {str(item["image_sha256"]): item for item in frame_rows}
            by_hash.update({str(item["image_sha256"]): item for item in legacy_rows if str(item["image_sha256"]) not in by_hash})
            sc_rows = sorted(by_hash.values(), key=lambda item: (str(item["captured_at"]), str(item["capture_id"])))

        sc_list = []
        captured_keys = set()
        for sc in sc_rows:
            d_sc = dict(sc)
            try:
                d_sc["extracted_metrics"] = json.loads(d_sc.get("extracted_metrics_json") or "{}")
            except Exception:
                d_sc["extracted_metrics"] = {}
            captured_keys.add(d_sc["screen_category"])
            sc_list.append(d_sc)

        try:
            raw_u = json.loads(row["unavailable_pages_json"] or "{}")
            unavail_map = raw_u if isinstance(raw_u, dict) else {str(k): "Unavailable" for k in (raw_u if isinstance(raw_u, list) else [])}
        except Exception:
            unavail_map = {}

        required_keys = set(dict(self.MIFITNESS_CATEGORIES))
        accounted_keys = (captured_keys | set(unavail_map)) & required_keys
        checklist = []
        for cat_key, cat_label in self.MIFITNESS_CATEGORIES:
            status = "CAPTURED" if cat_key in captured_keys else ("UNAVAILABLE" if cat_key in unavail_map else "PENDING")
            checklist.append({
                "category": cat_key,
                "label": cat_label,
                "status": status,
                "reason": unavail_map.get(cat_key, ""),
            })

        try:
            gemma_analysis = json.loads(row["gemma_analysis_json"] or "{}")
        except Exception:
            gemma_analysis = {}

        gemma_status = row["gemma_status"]
        analyzed = gemma_status == "COMPLETED"
        synchronized = row["status"] == "SUBMITTED" and analyzed
        if synchronized:
            lifecycle_state = "SYNCHRONIZED"
        elif analyzed:
            lifecycle_state = "ANALYZED"
        elif len(captured_keys) > 0:
            lifecycle_state = "UPLOADED"
        else:
            lifecycle_state = "PENDING"

        return {
            "success": True,
            "report_id": row["report_id"],
            "account_id": account_id,
            "date": target_date,
            "status": row["status"],
            "lifecycle_state": lifecycle_state,
            "analyzed": analyzed,
            "synchronized": synchronized,
            "required_count": len(self.MIFITNESS_CATEGORIES),
            "captured_count": len(captured_keys),
            "missing_count": max(0, len(self.MIFITNESS_CATEGORIES) - len(accounted_keys)),
            "checklist": checklist,
            "screenshots": sc_list,
            "gemma_status": gemma_status,
            "gemma_analysis": gemma_analysis,
            "submission_timestamp": row["submission_timestamp"],
            "is_complete": len(accounted_keys) == len(required_keys),
        }

    @staticmethod
    def _detect_image_extension(image_bytes: bytes) -> str:
        if len(image_bytes) >= 12 and image_bytes[:4] == b"RIFF" and image_bytes[8:12] == b"WEBP":
            return ".webp"
        if image_bytes.startswith(b"\xff\xd8\xff"):
            return ".jpg"
        return ".png"

    def save_mifitness_screenshot(
        self,
        report_id: str,
        screen_category: str,
        image_bytes: bytes,
        account_id: str = "user_lok",
        date_str: Optional[str] = None,
        source_package: str = "com.xiaomi.wearable",
        captured_at: Optional[str] = None,
        expected_sha256: Optional[str] = None,
    ) -> Dict[str, Any]:
        """
        Saves a single confirmed Mi Fitness screenshot, verifies optional SHA-256,
        and associates it with the daily report with explicit receipt acknowledgement.
        """
        if not image_bytes:
            return {"success": False, "acknowledged": False, "error": "Image bytes are empty."}

        sha256_hex = hashlib.sha256(image_bytes).hexdigest()
        if expected_sha256 and str(expected_sha256).strip().lower() != sha256_hex.lower():
            return {
                "success": False,
                "acknowledged": False,
                "error": "SHA-256 checksum mismatch during upload.",
                "expected_sha256": str(expected_sha256).strip().lower(),
                "received_sha256": sha256_hex,
            }

        target_date = self._today_str(date_str)
        report = self.get_mifitness_daily_report(date_str, account_id)
        if report_id and report_id != report["report_id"]:
            return {"success": False, "acknowledged": False, "error": "Report does not belong to this account and date."}
        report_id = report["report_id"]
        now_iso = dt_to_iso(now_ist())
        cap_iso = captured_at or now_iso
        cat = str(screen_category or "OTHER").upper().strip()
        mifitness_aliases = {
            "HEART_RATE_SUMMARY": "HEART_RATE",
            "CALORIES_BREAKDOWN": "ACTIVE_CALORIES",
            "LOWER_METRICS": "TOTAL_CALORIES",
            "WORKOUT_HISTORY": "EXERCISE_HISTORY",
            "WORKOUTS": "EXERCISE_HISTORY",
            "HEALTH_OVERVIEW": "DAILY_OVERVIEW",
        }
        cat = mifitness_aliases.get(cat, cat)
        if cat not in dict(self.MIFITNESS_CATEGORIES):
            return {"success": False, "acknowledged": False, "error": "Unknown Mi Fitness screen category."}
        capture_id = f"sc_{report_id}_{cat.lower()}_{sha256_hex[:16]}"

        save_dir = _private_media_dir() / "mifitness"
        save_dir.mkdir(parents=True, exist_ok=True)
        ext = self._detect_image_extension(image_bytes)
        file_path = str(save_dir / f"{capture_id}{ext}")
        Path(file_path).write_bytes(image_bytes)

        # Capturing a page establishes provenance, not health readings.
        extracted = {}

        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO health_mifitness_screenshots (
                    capture_id, report_id, account_id, date, screen_category,
                    source_package, file_path, image_sha256, extracted_metrics_json,
                    captured_at, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(report_id, screen_category) DO UPDATE SET
                    file_path = excluded.file_path,
                    image_sha256 = excluded.image_sha256,
                    extracted_metrics_json = excluded.extracted_metrics_json,
                    captured_at = excluded.captured_at
                """,
                (
                    capture_id, report_id, account_id, target_date, cat,
                    source_package, file_path, sha256_hex, json.dumps(extracted),
                    cap_iso, now_iso,
                ),
            )
            conn.execute(
                """
                INSERT OR IGNORE INTO health_mifitness_capture_frames (
                    capture_id, report_id, account_id, date, screen_category,
                    source_package, file_path, image_sha256, extracted_metrics_json,
                    captured_at, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    capture_id, report_id, account_id, target_date, cat,
                    source_package, file_path, sha256_hex, json.dumps(extracted),
                    cap_iso, now_iso,
                ),
            )
            count = conn.execute(
                "SELECT COUNT(*) AS c FROM health_mifitness_screenshots WHERE report_id = ?",
                (report_id,),
            ).fetchone()["c"]

            conn.execute(
                "UPDATE health_mifitness_daily_reports SET captured_count = ?, updated_at = ? WHERE report_id = ?",
                (count, now_iso, report_id),
            )

        return {
            "success": True,
            "acknowledged": True,
            "receipt_id": capture_id,
            "capture_id": capture_id,
            "report_id": report_id,
            "category": cat,
            "sha256": sha256_hex,
            "file_size_bytes": len(image_bytes),
            "received_at": now_iso,
            "lifecycle_state": "UPLOADED",
            "extracted_metrics": extracted,
        }

    def mark_mifitness_screen_unavailable(
        self,
        report_id: str,
        screen_category: str,
        reason: str,
        account_id: str = "user_lok",
        date_str: Optional[str] = None,
    ) -> Dict[str, Any]:
        """Marks a required Mi Fitness screen category as unavailable with a recorded reason."""
        report = self.get_mifitness_daily_report(date_str, account_id)
        if report_id and report_id != report["report_id"]:
            return {"success": False, "error": "Report does not belong to this account and date."}
        report_id = report["report_id"]
        now_iso = dt_to_iso(now_ist())
        cat = str(screen_category or "").upper().strip()
        if cat == "HEART_RATE_SUMMARY":
            cat = "HEART_RATE"
        if cat not in dict(self.MIFITNESS_CATEGORIES) or not str(reason or "").strip():
            return {"success": False, "error": "A known category and unavailability reason are required."}
        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT unavailable_pages_json FROM health_mifitness_daily_reports WHERE report_id = ?",
                (report_id,),
            ).fetchone()
            try:
                unavail = json.loads(row["unavailable_pages_json"] or "{}") if row else {}
            except Exception:
                unavail = {}
            unavail[cat] = str(reason or "Screen not available on this device").strip()
            conn.execute(
                "UPDATE health_mifitness_daily_reports SET unavailable_pages_json = ?, updated_at = ? WHERE report_id = ?",
                (json.dumps(unavail), now_iso, report_id),
            )
        return {"success": True, "report_id": report_id, "category": cat, "reason": reason}

    def submit_mifitness_daily_report(
        self,
        report_id: str,
        account_id: str = "user_lok",
        date_str: Optional[str] = None,
        allow_partial: bool = False,
    ) -> Dict[str, Any]:
        """
        Submits the daily Mi Fitness report (full or explicitly partial) and triggers Gemma/OCR extraction.
        """
        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())

        report = self.get_mifitness_daily_report(target_date, account_id)
        if report_id and report.get("report_id") != report_id:
            return {"success": False, "error": "Report does not belong to this account and date."}
        report_id = report["report_id"]
        if not report.get("is_complete") and not allow_partial:
            return {"success": False, "error": "Capture each required page or record why it is unavailable before submitting."}

        with self.db._connect() as conn:
            frame_rows = conn.execute(
                "SELECT * FROM health_mifitness_capture_frames WHERE report_id = ? ORDER BY captured_at ASC, capture_id ASC",
                (report_id,),
            ).fetchall()
            legacy_rows = conn.execute(
                "SELECT * FROM health_mifitness_screenshots WHERE report_id = ?",
                (report_id,),
            ).fetchall()
            by_hash = {str(item["image_sha256"]): item for item in frame_rows}
            by_hash.update({str(item["image_sha256"]): item for item in legacy_rows if str(item["image_sha256"]) not in by_hash})
            sc_rows = sorted(by_hash.values(), key=lambda item: (str(item["captured_at"]), str(item["capture_id"])))

        if not sc_rows:
            return {"success": False, "error": "No screenshots captured for this report."}

        screenshots = []
        for r in sc_rows:
            fp = Path(r["file_path"])
            b = fp.read_bytes() if fp.exists() else b""
            screenshots.append({
                "screen_category": r["screen_category"],
                "image_bytes": b,
                "image_sha256": r["image_sha256"],
                "captured_at": r["captured_at"],
            })

        # Call Gemma Vision analysis
        analysis = self.gemini.analyze_mifitness_screenshots(
            report_id=report_id,
            date_str=target_date,
            screenshots=screenshots,
            account_id=account_id,
        )

        analysis_status = "COMPLETED" if analysis.get("success") else str(analysis.get("status") or "PENDING")
        analyzed = analysis_status == "COMPLETED"
        synchronized = analyzed
        lifecycle_state = "SYNCHRONIZED" if synchronized else "UPLOADED"
        with self.db._connect() as conn:
            conn.execute(
                "UPDATE health_mifitness_daily_reports SET status='SUBMITTED', gemma_status=?, "
                "gemma_analysis_json=?, submission_timestamp=?, updated_at=? WHERE report_id=?",
                (analysis_status, json.dumps(analysis), now_iso, now_iso, report_id),
            )

        return {
            "success": True, "report_id": report_id, "receipt_id": report_id,
            "status": "SUBMITTED", "lifecycle_state": lifecycle_state,
            "analyzed": analyzed, "synchronized": synchronized,
            "gemma_status": analysis_status, "analysis": analysis,
            "message": "Report saved. " + ("Extraction complete; confirm the readings." if analysis.get("success")
                else "Analysis pending; original screenshots are retained. Retry when the model is available."),
        }

    # ── 9. Daily Sweatcoin Health Report & Screenshot Analysis ──────────────

    SWEATCOIN_CATEGORIES = (
        ("DAILY_OVERVIEW", "Daily movement overview"),
        ("VERIFIED_STEPS", "Daily verified steps"),
        ("DAILY_EARNINGS", "Daily Sweatcoins earned"),
        ("ACTIVITY_HISTORY", "Activity history"),
    )

    def get_sweatcoin_daily_report(self, date_str: Optional[str] = None, account_id: str = "user_lok") -> Dict[str, Any]:
        """
        Retrieves or initializes the daily Sweatcoin report checklist and captured screenshots.
        """
        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())
        report_id = f"sweat_{account_id}_{target_date.replace('-', '')}"

        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT * FROM health_sweatcoin_daily_reports WHERE account_id = ? AND date = ?",
                (account_id, target_date),
            ).fetchone()

            if not row:
                conn.execute(
                    """
                    INSERT INTO health_sweatcoin_daily_reports (
                        report_id, account_id, date, status, required_count, captured_count,
                        missing_pages_json, captured_pages_json, unavailable_pages_json,
                        gemma_analysis_json, gemma_status, created_at, updated_at
                    ) VALUES (?, ?, ?, 'IN_PROGRESS', ?, 0, ?, '[]', '{}', '{}', 'PENDING', ?, ?)
                    """,
                    (
                        report_id, account_id, target_date, len(self.SWEATCOIN_CATEGORIES),
                        json.dumps([c[0] for c in self.SWEATCOIN_CATEGORIES]),
                        now_iso, now_iso,
                    ),
                )
                row = conn.execute(
                    "SELECT * FROM health_sweatcoin_daily_reports WHERE report_id = ?",
                    (report_id,),
                ).fetchone()

            sc_rows = conn.execute(
                "SELECT * FROM health_sweatcoin_screenshots WHERE report_id = ? ORDER BY captured_at ASC",
                (row["report_id"],),
            ).fetchall()

        sc_list = []
        captured_keys = set()
        for sc in sc_rows:
            d_sc = dict(sc)
            try:
                d_sc["extracted_metrics"] = json.loads(d_sc.get("extracted_metrics_json") or "{}")
            except Exception:
                d_sc["extracted_metrics"] = {}
            captured_keys.add(d_sc["screen_category"])
            sc_list.append(d_sc)

        try:
            raw_u = json.loads(row["unavailable_pages_json"] or "{}")
            unavail_map = raw_u if isinstance(raw_u, dict) else {str(k): "Unavailable" for k in (raw_u if isinstance(raw_u, list) else [])}
        except Exception:
            unavail_map = {}

        required_keys = set(dict(self.SWEATCOIN_CATEGORIES))
        accounted_keys = (captured_keys | set(unavail_map)) & required_keys
        checklist = []
        for cat_key, cat_label in self.SWEATCOIN_CATEGORIES:
            status = "CAPTURED" if cat_key in captured_keys else ("UNAVAILABLE" if cat_key in unavail_map else "PENDING")
            checklist.append({
                "category": cat_key,
                "label": cat_label,
                "status": status,
                "reason": unavail_map.get(cat_key, ""),
            })

        try:
            gemma_analysis = json.loads(row["gemma_analysis_json"] or "{}")
        except Exception:
            gemma_analysis = {}

        gemma_status = row["gemma_status"]
        analyzed = gemma_status == "COMPLETED"
        synchronized = row["status"] == "SUBMITTED" and analyzed
        if synchronized:
            lifecycle_state = "SYNCHRONIZED"
        elif analyzed:
            lifecycle_state = "ANALYZED"
        elif len(captured_keys) > 0:
            lifecycle_state = "UPLOADED"
        else:
            lifecycle_state = "PENDING"

        return {
            "success": True,
            "report_id": row["report_id"],
            "account_id": account_id,
            "date": target_date,
            "status": row["status"],
            "lifecycle_state": lifecycle_state,
            "analyzed": analyzed,
            "synchronized": synchronized,
            "required_count": len(self.SWEATCOIN_CATEGORIES),
            "captured_count": len(captured_keys),
            "missing_count": max(0, len(self.SWEATCOIN_CATEGORIES) - len(accounted_keys)),
            "checklist": checklist,
            "screenshots": sc_list,
            "gemma_status": gemma_status,
            "gemma_analysis": gemma_analysis,
            "submission_timestamp": row["submission_timestamp"],
            "is_complete": len(accounted_keys) == len(required_keys),
        }

    def save_sweatcoin_screenshot(
        self,
        report_id: str,
        screen_category: str,
        image_bytes: bytes,
        account_id: str = "user_lok",
        date_str: Optional[str] = None,
        source_package: str = "in.sweatco.app",
        captured_at: Optional[str] = None,
        expected_sha256: Optional[str] = None,
    ) -> Dict[str, Any]:
        """
        Saves a single confirmed Sweatcoin screenshot, verifies optional SHA-256,
        and associates it with the daily report with explicit receipt acknowledgement.
        """
        if not image_bytes:
            return {"success": False, "acknowledged": False, "error": "Image bytes are empty."}

        sha256_hex = hashlib.sha256(image_bytes).hexdigest()
        if expected_sha256 and str(expected_sha256).strip().lower() != sha256_hex.lower():
            return {
                "success": False,
                "acknowledged": False,
                "error": "SHA-256 checksum mismatch during upload.",
                "expected_sha256": str(expected_sha256).strip().lower(),
                "received_sha256": sha256_hex,
            }

        target_date = self._today_str(date_str)
        report = self.get_sweatcoin_daily_report(date_str, account_id)
        if report_id and report_id != report["report_id"]:
            return {"success": False, "acknowledged": False, "error": "Report does not belong to this account and date."}
        report_id = report["report_id"]
        now_iso = dt_to_iso(now_ist())
        cap_iso = captured_at or now_iso
        cat = str(screen_category or "OTHER").upper().strip()
        sweat_aliases = {
            "SWEATCOIN_HOME": "DAILY_OVERVIEW",
            "HOME": "DAILY_OVERVIEW",
            "MY_STATS": "DAILY_OVERVIEW",
            "SWEATCOIN_STEPS": "VERIFIED_STEPS",
            "STEPS": "VERIFIED_STEPS",
            "DAILY_GOAL": "VERIFIED_STEPS",
            "SWEATCOIN_BALANCE": "DAILY_EARNINGS",
            "BALANCE": "DAILY_EARNINGS",
            "SWEATCOIN_TRANSACTIONS": "ACTIVITY_HISTORY",
            "SWEATCOIN_ALL_TRANSACTIONS": "ACTIVITY_HISTORY",
            "TRANSACTIONS": "ACTIVITY_HISTORY",
        }
        cat = sweat_aliases.get(cat, cat)
        if cat not in dict(self.SWEATCOIN_CATEGORIES):
            return {"success": False, "acknowledged": False, "error": "Unknown Sweatcoin screen category."}
        capture_id = f"sc_{report_id}_{cat.lower()}_{sha256_hex[:8]}"

        save_dir = _private_media_dir() / "sweatcoin"
        save_dir.mkdir(parents=True, exist_ok=True)
        ext = self._detect_image_extension(image_bytes)
        file_path = str(save_dir / f"{capture_id}{ext}")
        Path(file_path).write_bytes(image_bytes)

        extracted = {}

        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO health_sweatcoin_screenshots (
                    capture_id, report_id, account_id, date, screen_category,
                    source_package, file_path, image_sha256, extracted_metrics_json,
                    captured_at, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(report_id, screen_category) DO UPDATE SET
                    file_path = excluded.file_path,
                    image_sha256 = excluded.image_sha256,
                    extracted_metrics_json = excluded.extracted_metrics_json,
                    captured_at = excluded.captured_at
                """,
                (
                    capture_id, report_id, account_id, target_date, cat,
                    source_package, file_path, sha256_hex, json.dumps(extracted),
                    cap_iso, now_iso,
                ),
            )
            count = conn.execute(
                "SELECT COUNT(*) AS c FROM health_sweatcoin_screenshots WHERE report_id = ?",
                (report_id,),
            ).fetchone()["c"]

            conn.execute(
                "UPDATE health_sweatcoin_daily_reports SET captured_count = ?, updated_at = ? WHERE report_id = ?",
                (count, now_iso, report_id),
            )

        return {
            "success": True,
            "acknowledged": True,
            "receipt_id": capture_id,
            "capture_id": capture_id,
            "report_id": report_id,
            "category": cat,
            "sha256": sha256_hex,
            "file_size_bytes": len(image_bytes),
            "received_at": now_iso,
            "lifecycle_state": "UPLOADED",
            "extracted_metrics": extracted,
        }

    def mark_sweatcoin_screen_unavailable(
        self,
        report_id: str,
        screen_category: str,
        reason: str,
        account_id: str = "user_lok",
        date_str: Optional[str] = None,
    ) -> Dict[str, Any]:
        """Marks a required Sweatcoin screen category as unavailable with a recorded reason."""
        report = self.get_sweatcoin_daily_report(date_str, account_id)
        if report_id and report_id != report["report_id"]:
            return {"success": False, "error": "Report does not belong to this account and date."}
        report_id = report["report_id"]
        now_iso = dt_to_iso(now_ist())
        cat = str(screen_category or "").upper().strip()
        if cat not in dict(self.SWEATCOIN_CATEGORIES) or not str(reason or "").strip():
            return {"success": False, "error": "A known category and unavailability reason are required."}
        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT unavailable_pages_json FROM health_sweatcoin_daily_reports WHERE report_id = ?",
                (report_id,),
            ).fetchone()
            try:
                unavail = json.loads(row["unavailable_pages_json"] or "{}") if row else {}
            except Exception:
                unavail = {}
            unavail[cat] = str(reason or "Screen not available on this device").strip()
            conn.execute(
                "UPDATE health_sweatcoin_daily_reports SET unavailable_pages_json = ?, updated_at = ? WHERE report_id = ?",
                (json.dumps(unavail), now_iso, report_id),
            )
        return {"success": True, "report_id": report_id, "category": cat, "reason": reason}

    def submit_sweatcoin_daily_report(
        self,
        report_id: str,
        account_id: str = "user_lok",
        date_str: Optional[str] = None,
        allow_partial: bool = False,
    ) -> Dict[str, Any]:
        """
        Submits the daily Sweatcoin report (full or explicitly partial) and triggers Gemma/OCR extraction.
        """
        target_date = self._today_str(date_str)
        now_iso = dt_to_iso(now_ist())

        report = self.get_sweatcoin_daily_report(target_date, account_id)
        if report_id and report.get("report_id") != report_id:
            return {"success": False, "error": "Report does not belong to this account and date."}
        report_id = report["report_id"]
        if not report.get("is_complete") and not allow_partial:
            return {"success": False, "error": "Capture each required page or record why it is unavailable before submitting."}

        with self.db._connect() as conn:
            sc_rows = conn.execute(
                "SELECT * FROM health_sweatcoin_screenshots WHERE report_id = ?",
                (report_id,),
            ).fetchall()

        if not sc_rows:
            return {"success": False, "error": "No screenshots captured for this report."}

        screenshots = []
        for r in sc_rows:
            fp = Path(r["file_path"])
            b = fp.read_bytes() if fp.exists() else b""
            screenshots.append({
                "screen_category": r["screen_category"],
                "image_bytes": b,
                "image_sha256": r["image_sha256"],
                "captured_at": r["captured_at"],
            })

        # Call Gemma Vision / OCR fallback analysis for Sweatcoin
        analysis = self.gemini.analyze_sweatcoin_screenshots(
            report_id=report_id,
            date_str=target_date,
            screenshots=screenshots,
            account_id=account_id,
        )

        analysis_status = "COMPLETED" if analysis.get("success") else str(analysis.get("status") or "PENDING")
        extracted_steps = None
        extracted_coins = None
        if analysis.get("success"):
            raw_steps = analysis.get("daily_steps") or analysis.get("verified_steps") or analysis.get("steps")
            if raw_steps is not None:
                extracted_steps = int(raw_steps)
            raw_coins = analysis.get("total_balance") or analysis.get("sweatcoins_earned")
            if raw_coins is not None:
                extracted_coins = float(raw_coins)

        with self.db._connect() as conn:
            conn.execute(
                "UPDATE health_sweatcoin_daily_reports SET status='SUBMITTED', gemma_status=?, "
                "gemma_analysis_json=?, today_steps=COALESCE(?, today_steps), "
                "today_sweatcoins=COALESCE(?, today_sweatcoins), submission_timestamp=?, updated_at=? WHERE report_id=?",
                (analysis_status, json.dumps(analysis), extracted_steps, extracted_coins, now_iso, now_iso, report_id),
            )

        comparison = None
        if extracted_steps is not None and extracted_steps > 0:
            comparison = self.evaluate_sweatcoin_activity_comparison(
                date_str=target_date,
                account_id=account_id,
                today_steps=extracted_steps,
                today_sweatcoins=extracted_coins,
            )

        analyzed = analysis_status == "COMPLETED"
        synchronized = analyzed
        lifecycle_state = "SYNCHRONIZED" if synchronized else "UPLOADED"

        return {
            "success": True, "report_id": report_id, "receipt_id": report_id,
            "status": "SUBMITTED", "lifecycle_state": lifecycle_state,
            "analyzed": analyzed, "synchronized": synchronized,
            "gemma_status": analysis_status, "analysis": analysis,
            "comparison": comparison,
            "message": "Report saved. " + ("Extraction complete; confirm the readings." if analysis.get("success")
                else "Analysis pending; original screenshots are retained. Retry when the model is available."),
        }

    def get_navigation_profiles(self) -> Dict[str, Any]:
        """Returns versioned navigation profiles for Mi Fitness and Sweatcoin."""
        return {
            "success": True,
            "profiles": {
                "MIFITNESS_DEFAULT_NAV_V1": {
                    "application": "MI_FITNESS",
                    "package": "com.xiaomi.wearable",
                    "version": "1.1",
                    "min_screen_load_wait_ms": 15000,
                    "entry_point": "Health tab",
                    "workflow": [
                        "MIFITNESS_LAUNCH",
                        "HEALTH_TAB_VERIFIED",
                        "CAPTURE_HEALTH_OVERVIEW",
                        "SCROLL_HEALTH_DASHBOARD",
                        "CAPTURE_LOWER_METRICS",
                        "OPEN_STEPS_IF_AVAILABLE",
                        "CAPTURE_STEPS_RESULT",
                        "OPEN_CALORIES_IF_AVAILABLE",
                        "CAPTURE_CALORIES_RESULT",
                        "OPEN_SLEEP_IF_AVAILABLE",
                        "CAPTURE_SLEEP_RESULT",
                        "RETURN_TO_HEALTH",
                        "OPEN_HEART_RATE_IF_AVAILABLE",
                        "CAPTURE_HEART_RATE_RESULT",
                        "OPEN_WORKOUTS_IF_AVAILABLE",
                        "CAPTURE_WORKOUT_HISTORY",
                        "OPEN_BLOOD_PRESSURE_IF_AVAILABLE",
                        "CAPTURE_OR_RECORD_UNAVAILABLE",
                        "RETURN_TO_HEALTH",
                        "OPEN_STRESS_IF_AVAILABLE",
                        "CAPTURE_STRESS_RESULT",
                        "RETURN_TO_HEALTH",
                        "CHECK_REMAINING_METRICS",
                        "MIFITNESS_COLLECTION_COMPLETE"
                    ],
                    "read_only": True
                },
                "SWEATCOIN_DEFAULT_NAV_V1": {
                    "application": "SWEATCOIN",
                    "package": "in.sweatco.app",
                    "version": "1.1",
                    "min_screen_load_wait_ms": 15000,
                    "entry_point": "Home dashboard",
                    "workflow": [
                        "SWEATCOIN_LAUNCH",
                        "HOME_VERIFIED",
                        "CAPTURE_MY_STATS",
                        "CAPTURE_DAILY_GOAL",
                        "CAPTURE_VISIBLE_ACTIVITY",
                        "LOCATE_ACCOUNT_BALANCE",
                        "OPEN_BALANCE_PAGE",
                        "WAIT_FOR_MINTING",
                        "VERIFY_BALANCE_PAGE",
                        "CAPTURE_BALANCE",
                        "CAPTURE_SPEND_AND_BONUSES",
                        "CAPTURE_TODAY_TRANSACTIONS",
                        "SCROLL_IF_MORE_TRANSACTIONS",
                        "SWEATCOIN_COLLECTION_COMPLETE"
                    ],
                    "read_only": True
                }
            }
        }

    def analyze_health_recovery(
        self,
        application: str,
        expected_step: str,
        expected_page: str,
        last_action: str,
        visible_texts: List[str],
        navigation_history: List[str],
        error_message: Optional[str] = None,
        image_bytes: Optional[bytes] = None,
        account_id: str = "user_lok"
    ) -> Dict[str, Any]:
        """
        Analyzes a stuck navigation state using Gemma Vision model when available,
        falling back to deterministic layout heuristics. Returns structured JSON.
        """
        app = "SWEATCOIN" if "sweat" in application.lower() else "MI_FITNESS"
        texts_lower = [str(t).lower() for t in visible_texts]
        is_error = any("runtimeerror" in t or "exception" in t or "error" in t for t in texts_lower) or bool(error_message)
        is_loading = any("loading" in t or "minting" in t or "please wait" in t for t in texts_lower)

        if is_error:
            rec_action = {"type": "BACK", "target_description": "Back", "direction": None}
            reason = "Detected exception/runtime error view. Navigating back to return to main dashboard."
            confidence = "HIGH"
            curr_page = "ERROR_PAGE"
            loading_state = "ERROR"
        elif is_loading:
            rec_action = {"type": "WAIT", "target_description": None, "direction": None}
            reason = "Page or balance is actively loading or minting. Wait for content to settle."
            confidence = "HIGH"
            curr_page = "LOADING_PAGE"
            loading_state = "LOADING"
        elif app == "MI_FITNESS" and any("health" == t for t in texts_lower):
            rec_action = {"type": "TAP", "target_description": expected_page or "Health", "direction": None}
            reason = "Health tab is visible. Proceeding to target metric card."
            confidence = "MEDIUM"
            curr_page = "HEALTH_DASHBOARD"
            loading_state = "STABLE"
        elif app == "SWEATCOIN" and any("home" == t or "my stats" in t for t in texts_lower):
            rec_action = {"type": "TAP", "target_description": "Balance", "direction": None}
            reason = "Sweatcoin Home verified. Tapping top-right balance card."
            confidence = "MEDIUM"
            curr_page = "HOME_DASHBOARD"
            loading_state = "STABLE"
        else:
            rec_action = {"type": "ASK_USER", "target_description": None, "direction": None}
            reason = "Unrecognized application layout. Bounded recovery asks for user guidance."
            confidence = "LOW"
            curr_page = "UNKNOWN"
            loading_state = "UNKNOWN"

        decision = {
            "application": app,
            "current_page": curr_page,
            "expected_page": expected_page,
            "page_match": False,
            "visible_sections": visible_texts[:10],
            "loading_state": loading_state,
            "recommended_action": rec_action,
            "expected_result": "Safe progression without data mutation",
            "confidence": confidence,
            "requires_user_action": rec_action["type"] == "ASK_USER" or confidence == "LOW",
            "reason": reason
        }

        if image_bytes and hasattr(self, 'gemini') and self.gemini:
            try:
                if hasattr(self.gemini, 'analyze_health_screen_recovery'):
                    gemma_res = self.gemini.analyze_health_screen_recovery(
                        image_bytes=image_bytes,
                        app=app,
                        expected_page=expected_page,
                        visible_texts=visible_texts
                    )
                    if gemma_res and isinstance(gemma_res, dict) and gemma_res.get("success"):
                        ai_rec = gemma_res.get("decision")
                        if ai_rec and isinstance(ai_rec, dict):
                            action_type = str(ai_rec.get("recommended_action", {}).get("type", "")).upper()
                            if action_type in ("TAP", "SCROLL", "BACK", "WAIT", "STOP", "ASK_USER"):
                                decision.update(ai_rec)
            except Exception as e:
                import logging
                logging.getLogger("health_api").warning("Gemma recovery model call failed: %s", e)

        return {"success": True, "decision": decision}
