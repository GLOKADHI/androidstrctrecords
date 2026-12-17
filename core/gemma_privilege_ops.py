"""Gemma Privileged Operations Engine for StrictRecords.

Connects Gemma Live Chat directly to StrictRecords production workflows under explicit
backend-enforced privilege scopes, model-availability safeguards, idempotent atomic ledger
transactions, and immutable audit logging.

Gemma never edits database rows directly outside this backend boundary, never alters its
own privilege configuration, and never self-approves when the configured model is offline.
"""

from __future__ import annotations

import base64
import hashlib
import json
import logging
import re
import sqlite3
import tempfile
import uuid
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple
from zoneinfo import ZoneInfo

logger = logging.getLogger("StrictRecords.GemmaPrivilegeOps")
IST = ZoneInfo("Asia/Kolkata")

GEMMA_ASSISTANT_IDENTITY = "gemma_privileged_ops_v1"

ALL_PRIVILEGES: Tuple[str, ...] = (
    "GYM_MODE_ACTIVATE",
    "EXAM_SLOT_BOOK",
    "TRAVEL_BOOK",
    "MOVIE_BOOK",
    "BOOKING_PROOF_ANALYSE",
    "SCHEDULE_AUTO_ADJUST",
    "PROOF_VALIDATE",
    "POINTS_CLAIM",
    "POINTS_RETRIEVE",
    "COINS_RETRIEVE",
    "BATH_SCHEDULE_CHANGE",
    "DAILY_SCHEDULE_CHANGE",
    "TRAVEL_SLOT_CHANGE",
    "SCHEDULE_RETRIEVE",
    "SOCIAL_MEDIA_TEMP_UNLOCK",
    "UNLOCK_REASON_VALIDATE",
)

MAX_TEMP_EXCEPTION_MINUTES = 19
DEFAULT_DAILY_EXCEPTION_LIMIT = 2

SOCIAL_EXCEPTION_TARGETS = ("YOUTUBE", "INSTAGRAM", "REDDIT", "TWITTER", "X")
MUSIC_EXCEPTION_TARGETS = ("SPOTIFY", "SAMSUNG_MUSIC", "YT_MUSIC", "APPLE_MUSIC", "GAANA", "JIOSAAVN")

DEFAULT_APP_UNLOCK_LIMITS: Dict[str, int] = {
    "YOUTUBE": MAX_TEMP_EXCEPTION_MINUTES,
    "INSTAGRAM": MAX_TEMP_EXCEPTION_MINUTES,
    "SPOTIFY": MAX_TEMP_EXCEPTION_MINUTES,
    "SAMSUNG_MUSIC": MAX_TEMP_EXCEPTION_MINUTES,
    "YT_MUSIC": MAX_TEMP_EXCEPTION_MINUTES,
    "APPLE_MUSIC": MAX_TEMP_EXCEPTION_MINUTES,
    "MUSIC": MAX_TEMP_EXCEPTION_MINUTES,
}

_TIME_12H_RE = re.compile(r"\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b", re.IGNORECASE)
_TIME_24H_RE = re.compile(r"\b([01]?\d|2[0-3]):([0-5]\d)\b")
_ISO_DATE_RE = re.compile(r"\b(20\d{2}-\d{2}-\d{2})\b")
_PNR_RE = re.compile(r"\b(?:pnr|ref|booking(?:\s*id)?|ticket(?:\s*no\.?)?)[:#\s-]*([A-Z0-9-]{5,18})\b", re.IGNORECASE)


def _now_ms() -> int:
    return int(datetime.now(IST).timestamp() * 1000)


def _now_ist() -> datetime:
    return datetime.now(IST)


def exception_category_for_target(target: str) -> str:
    norm = (target or "").strip().upper()
    if norm == "MUSIC" or norm in MUSIC_EXCEPTION_TARGETS or "MUSIC" in norm or "SPOTIFY" in norm:
        return "MUSIC_EXCEPTION"
    return "SOCIAL_EXCEPTION"


def infer_specific_music_target(target: str, message: str = "") -> str:
    norm = (target or "").strip().upper()
    if norm in MUSIC_EXCEPTION_TARGETS:
        return norm
    low = (message or "").lower()
    if "spotify" in low:
        return "SPOTIFY"
    if "samsung" in low or "samsung music" in low:
        return "SAMSUNG_MUSIC"
    if "yt music" in low or "youtube music" in low:
        return "YT_MUSIC"
    if "apple music" in low:
        return "APPLE_MUSIC"
    if "gaana" in low:
        return "GAANA"
    if "jiosaavn" in low or "saavn" in low:
        return "JIOSAAVN"
    return norm


def ensure_privilege_tables(db: Any) -> None:
    if db is None:
        return
    with db._connect() as conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gemma_privilege_configs (
                account_id TEXT NOT NULL,
                assistant_identity TEXT NOT NULL,
                privilege_key TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                updated_by TEXT NOT NULL DEFAULT 'system_seed',
                updated_at_ms INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (account_id, assistant_identity, privilege_key)
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gemma_exception_daily_usage (
                usage_id TEXT PRIMARY KEY,
                account_id TEXT NOT NULL,
                date_ist TEXT NOT NULL,
                category TEXT NOT NULL,
                target_app TEXT NOT NULL,
                request_id TEXT NOT NULL,
                duration_minutes INTEGER NOT NULL,
                status TEXT NOT NULL DEFAULT 'APPROVED',
                reason TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER NOT NULL,
                rolled_back_by TEXT NOT NULL DEFAULT '',
                rollback_reason TEXT NOT NULL DEFAULT ''
            )
            """
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_gemma_ex_usage_acct_date ON gemma_exception_daily_usage(account_id, date_ist, category)"
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gemma_privilege_audit_log (
                audit_id TEXT PRIMARY KEY,
                user_id TEXT NOT NULL,
                account_id TEXT NOT NULL,
                assistant_identity TEXT NOT NULL,
                request_id TEXT NOT NULL,
                privilege_key TEXT NOT NULL,
                action_type TEXT NOT NULL,
                evidence_refs_json TEXT NOT NULL DEFAULT '[]',
                original_values_json TEXT NOT NULL DEFAULT '{}',
                proposed_values_json TEXT NOT NULL DEFAULT '{}',
                decision TEXT NOT NULL,
                reasoning TEXT NOT NULL DEFAULT '',
                execution_result_json TEXT NOT NULL DEFAULT '{}',
                idempotency_key TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL
            )
            """
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_gemma_audit_acct_time ON gemma_privilege_audit_log(account_id, created_at_ms DESC)"
        )
        now = _now_ms()
        for priv in ALL_PRIVILEGES:
            conn.execute(
                """
                INSERT OR IGNORE INTO gemma_privilege_configs
                (account_id, assistant_identity, privilege_key, enabled, updated_by, updated_at_ms)
                VALUES ('user_lok', ?, ?, 1, 'system_default', ?)
                """,
                (GEMMA_ASSISTANT_IDENTITY, priv, now),
            )
        conn.commit()


def get_privilege_config(
    db: Any,
    account_id: str = "user_lok",
    assistant_identity: str = GEMMA_ASSISTANT_IDENTITY,
) -> Dict[str, Any]:
    ensure_privilege_tables(db)
    acct = (account_id or "user_lok").strip()
    ident = (assistant_identity or GEMMA_ASSISTANT_IDENTITY).strip()
    now = _now_ms()
    privileges: Dict[str, bool] = {}
    with db._connect() as conn:
        for priv in ALL_PRIVILEGES:
            conn.execute(
                """
                INSERT OR IGNORE INTO gemma_privilege_configs
                (account_id, assistant_identity, privilege_key, enabled, updated_by, updated_at_ms)
                VALUES (?, ?, ?, 1, 'system_default', ?)
                """,
                (acct, ident, priv, now),
            )
        rows = conn.execute(
            """
            SELECT privilege_key, enabled FROM gemma_privilege_configs
            WHERE account_id = ? AND assistant_identity = ?
            """,
            (acct, ident),
        ).fetchall()
        conn.commit()
    for r in rows:
        privileges[str(r[0])] = bool(int(r[1]))

    limits = dict(DEFAULT_APP_UNLOCK_LIMITS)
    social_daily_limit = DEFAULT_DAILY_EXCEPTION_LIMIT
    music_daily_limit = DEFAULT_DAILY_EXCEPTION_LIMIT
    if db is not None and hasattr(db, "get_config"):
        for app_k, default_max in DEFAULT_APP_UNLOCK_LIMITS.items():
            try:
                raw_lim = db.get_config(f"temp_unlock_max_minutes_{app_k.lower()}")
                if raw_lim is not None:
                    limits[app_k] = max(1, min(MAX_TEMP_EXCEPTION_MINUTES, int(raw_lim)))
            except Exception:
                pass
        try:
            s_lim = db.get_config("social_exception_daily_limit")
            if s_lim is not None:
                social_daily_limit = max(0, min(10, int(s_lim)))
        except Exception:
            pass
        try:
            m_lim = db.get_config("music_exception_daily_limit")
            if m_lim is not None:
                music_daily_limit = max(0, min(10, int(m_lim)))
        except Exception:
            pass
    return {
        "assistant_identity": ident,
        "account_id": acct,
        "privileges": privileges,
        "app_unlock_limits_minutes": limits,
        "exception_daily_limits": {
            "SOCIAL_EXCEPTION": social_daily_limit,
            "MUSIC_EXCEPTION": music_daily_limit,
        },
        "max_temp_exception_minutes": MAX_TEMP_EXCEPTION_MINUTES,
    }


def set_privilege_config(
    db: Any,
    payload: Dict[str, Any],
    account_id: str = "user_lok",
) -> Tuple[int, Dict[str, Any]]:
    """Admin-PIN-gated update of Gemma privileges. Gemma itself cannot alter its privileges."""
    ensure_privilege_tables(db)
    admin_pin = str(payload.get("admin_pin") or payload.get("pin") or "").strip()
    if not hasattr(db, "verify_admin_pin") or not db.verify_admin_pin(admin_pin):
        return 403, {"success": False, "error": "Valid Administrator PIN is required to modify Gemma privileges."}
    updates = payload.get("privileges")
    if not isinstance(updates, dict) or not updates:
        return 400, {"success": False, "error": "privileges map is required."}
    ident = str(payload.get("assistant_identity") or GEMMA_ASSISTANT_IDENTITY).strip()
    if ident != GEMMA_ASSISTANT_IDENTITY:
        return 403, {"success": False, "error": f"Unknown assistant identity: {ident}"}
    now = _now_ms()
    changed: Dict[str, bool] = {}
    with db._connect() as conn:
        for k, v in updates.items():
            key = str(k).strip().upper()
            if key not in ALL_PRIVILEGES:
                return 400, {"success": False, "error": f"Unsupported privilege key: {k}"}
            conn.execute(
                """
                INSERT INTO gemma_privilege_configs
                (account_id, assistant_identity, privilege_key, enabled, updated_by, updated_at_ms)
                VALUES (?, ?, ?, ?, 'admin_pin', ?)
                ON CONFLICT(account_id, assistant_identity, privilege_key) DO UPDATE SET
                    enabled = excluded.enabled,
                    updated_by = 'admin_pin',
                    updated_at_ms = excluded.updated_at_ms
                """,
                (account_id, ident, key, 1 if bool(v) else 0, now),
            )
            changed[key] = bool(v)
        conn.commit()
    return 200, {"success": True, "updated": changed, "config": get_privilege_config(db, account_id, ident)}


def has_privilege(
    db: Any,
    account_id: str,
    privilege_key: str,
    assistant_identity: str = GEMMA_ASSISTANT_IDENTITY,
) -> bool:
    if privilege_key not in ALL_PRIVILEGES:
        return False
    if assistant_identity != GEMMA_ASSISTANT_IDENTITY:
        return False
    cfg = get_privilege_config(db, account_id, assistant_identity)
    return bool(cfg["privileges"].get(privilege_key, False))


def record_privilege_audit(
    db: Any,
    *,
    user_id: str,
    account_id: str,
    request_id: str,
    privilege_key: str,
    action_type: str,
    decision: str,
    reasoning: str,
    evidence_refs: Optional[List[Any]] = None,
    original_values: Optional[Dict[str, Any]] = None,
    proposed_values: Optional[Dict[str, Any]] = None,
    execution_result: Optional[Dict[str, Any]] = None,
    idempotency_key: str = "",
    assistant_identity: str = GEMMA_ASSISTANT_IDENTITY,
) -> str:
    ensure_privilege_tables(db)
    audit_id = f"gpriv_{uuid.uuid4().hex[:12]}"
    with db._connect() as conn:
        conn.execute(
            """
            INSERT INTO gemma_privilege_audit_log (
                audit_id, user_id, account_id, assistant_identity, request_id,
                privilege_key, action_type, evidence_refs_json, original_values_json,
                proposed_values_json, decision, reasoning, execution_result_json,
                idempotency_key, created_at_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                audit_id,
                user_id or "local_device_owner",
                account_id or "user_lok",
                assistant_identity,
                request_id,
                privilege_key,
                action_type,
                json.dumps(evidence_refs or []),
                json.dumps(original_values or {}),
                json.dumps(proposed_values or {}),
                decision,
                reasoning or "",
                json.dumps(execution_result or {}),
                idempotency_key or "",
                _now_ms(),
            ),
        )
        conn.commit()
    return audit_id


def list_audit_log(db: Any, account_id: str = "user_lok", limit: int = 50) -> List[Dict[str, Any]]:
    ensure_privilege_tables(db)
    lim = max(1, min(200, int(limit or 50)))
    with db._connect() as conn:
        rows = conn.execute(
            "SELECT * FROM gemma_privilege_audit_log WHERE account_id = ? ORDER BY created_at_ms DESC LIMIT ?",
            (account_id, lim),
        ).fetchall()
    out: List[Dict[str, Any]] = []
    for r in rows:
        d = dict(r)
        for jf in ("evidence_refs_json", "original_values_json", "proposed_values_json", "execution_result_json"):
            try:
                d[jf.replace("_json", "")] = json.loads(d.pop(jf) or ("[]" if "refs" in jf else "{}"))
            except Exception:
                d[jf.replace("_json", "")] = [] if "refs" in jf else {}
        out.append(d)
    return out


# ── Shared Parsing & Model Invocation Helpers ────────────────────────────────


def _decode_attachments(payload: Dict[str, Any]) -> List[Tuple[str, bytes, str]]:
    """Extracts uploaded attachments (base64 images/PDFs/tickets) with SHA-256 checksum."""
    out: List[Tuple[str, bytes, str]] = []
    raw_items: List[Dict[str, Any]] = []
    if isinstance(payload.get("attachments"), list):
        raw_items.extend([x for x in payload["attachments"] if isinstance(x, dict)])
    if isinstance(payload.get("image_attachment"), dict):
        raw_items.append(payload["image_attachment"])
    if isinstance(payload.get("evidence_files"), list):
        raw_items.extend([x for x in payload["evidence_files"] if isinstance(x, dict)])

    for idx, item in enumerate(raw_items[:10]):
        b64 = str(item.get("data_base64") or item.get("image_base64") or "").strip()
        if not b64:
            continue
        if "," in b64 and b64.lower().startswith("data:"):
            b64 = b64.split(",", 1)[1]
        raw = base64.b64decode(b64)
        if not raw:
            continue
        fname = str(item.get("filename") or item.get("file_name") or f"attachment_{idx + 1}.jpg").strip()
        sha = hashlib.sha256(raw).hexdigest()
        expected_sha = str(item.get("sha256_checksum") or "").strip().lower()
        if expected_sha and expected_sha != sha:
            raise ValueError(f"Checksum mismatch for attachment {fname}.")
        out.append((fname, raw, sha))
    return out


def _extract_date_from_text(text: str, now_dt: Optional[datetime] = None) -> Optional[str]:
    cur = now_dt or _now_ist()
    m = _ISO_DATE_RE.search(text or "")
    if m:
        return m.group(1)
    low = (text or "").lower()
    if "day after tomorrow" in low:
        return (cur + timedelta(days=2)).strftime("%Y-%m-%d")
    if "tomorrow" in low:
        return (cur + timedelta(days=1)).strftime("%Y-%m-%d")
    if "today" in low:
        return cur.strftime("%Y-%m-%d")
    return None


def _extract_times_from_text(text: str) -> List[str]:
    """Extracts ordered HH:MM 24h times from natural language."""
    matches: List[Tuple[int, str]] = []
    for m in _TIME_12H_RE.finditer(text or ""):
        hr = int(m.group(1))
        mn = int(m.group(2) or 0)
        ampm = m.group(3).lower()
        if hr < 1 or hr > 12 or mn > 59:
            continue
        if ampm == "pm" and hr != 12:
            hr += 12
        elif ampm == "am" and hr == 12:
            hr = 0
        matches.append((m.start(), f"{hr:02d}:{mn:02d}"))
    for m in _TIME_24H_RE.finditer(text or ""):
        # skip if overlapped by a 12h match
        if any(abs(m.start() - pos) <= 2 for pos, _ in matches):
            continue
        hr = int(m.group(1))
        mn = int(m.group(2))
        matches.append((m.start(), f"{hr:02d}:{mn:02d}"))
    matches.sort(key=lambda x: x[0])
    # Deduplicate preserving order
    seen: set[str] = set()
    ordered: List[str] = []
    for _, val in matches:
        if val not in seen:
            seen.add(val)
            ordered.append(val)
    return ordered


def _invoke_model_json(
    prompt: str,
    schema: Dict[str, Any],
    schema_name: str,
    model_evaluator: Optional[Callable[[str, str], Dict[str, Any]]] = None,
    images: Optional[List[bytes]] = None,
) -> Tuple[bool, Optional[Dict[str, Any]], str]:
    """Calls configured Gemma/LM Studio JSON evaluator; fails closed when unavailable."""
    if model_evaluator is not None:
        try:
            res = model_evaluator(schema_name, prompt)
            if not isinstance(res, dict) or res.get("model_unavailable"):
                return False, None, str((res or {}).get("error") or "Configured Gemma model is unavailable.")
            return True, res, "model_evaluator"
        except ConnectionError as exc:
            return False, None, str(exc) or "Configured Gemma model is unavailable."
        except Exception as exc:
            return False, None, f"Model evaluation failed: {exc}"

    try:
        from core.lmstudio_validator import LMStudioValidator
        val = LMStudioValidator()
        res = val.infer_json(prompt, images=images or None, schema=schema, schema_name=schema_name, timeout=45)
        if not isinstance(res, dict):
            return False, None, "Configured Gemma model returned invalid JSON."
        return True, res, f"LMStudio:{val.metadata().get('model_name')}"
    except Exception as exc:
        return False, None, str(exc) or "Local Gemma model is unavailable."


def _prebooking_root(db: Any) -> Path:
    db_path = getattr(db, "db_path", None)
    if db_path and db_path != ":memory:":
        p = Path(db_path).parent / "prebooking_evidence"
        p.mkdir(parents=True, exist_ok=True)
        return p
    d = Path(tempfile.gettempdir()) / "strictrecords_prebooking_gemma"
    d.mkdir(parents=True, exist_ok=True)
    return d


def _get_prebooking_schedule(db: Any, extractor: Any = None):
    from core.prebooking_schedule import PrebookingSchedule
    return PrebookingSchedule(db, root=_prebooking_root(db), extractor=extractor)


def _bump_and_sync_schedule(
    db: Any,
    *,
    schedule_date: str,
    account_id: str,
    device_id: str,
    reason: str,
    changes_summary: Dict[str, Any],
    new_version_override: Optional[int] = None,
) -> int:
    """Updates routine schedule version, records immutable audit, and enqueues cross-device sync."""
    now_iso = _now_ist().isoformat()
    sched = db.get_latest_routine_schedule(schedule_date, account_id) if hasattr(db, "get_latest_routine_schedule") else None
    old_ver = int(sched["schedule_version"]) if sched and sched.get("schedule_version") else 1
    new_ver = int(new_version_override) if new_version_override else (old_ver + 1)
    sched_id = (sched or {}).get("schedule_id") or f"SCHED-{schedule_date.replace('-', '')}-V{new_ver}"

    audit_entry = {
        "audit_id": f"RSCH-{uuid.uuid4().hex[:8].upper()}",
        "schedule_id": sched_id,
        "account_id": account_id,
        "schedule_date": schedule_date,
        "old_version": old_ver,
        "new_version": new_ver,
        "admin_actor": GEMMA_ASSISTANT_IDENTITY,
        "device_id": device_id or "gemma_chat",
        "reason": reason,
        "created_at": now_iso,
        "previous_schedule": changes_summary.get("original") or {},
        "new_schedule": changes_summary.get("updated") or {},
    }
    if hasattr(db, "record_schedule_reschedule_audit"):
        try:
            db.record_schedule_reschedule_audit(audit_entry)
        except Exception as exc:
            logger.debug("Schedule audit log skip: %s", exc)

    if sched and hasattr(db, "save_routine_schedule_record"):
        try:
            updated_sched = dict(sched)
            updated_sched["schedule_version"] = new_ver
            updated_sched["updated_at"] = now_iso
            logs = list(updated_sched.get("reschedule_audit_log") or [])
            logs.append(audit_entry)
            updated_sched["reschedule_audit_log"] = logs
            for fld in ("bath_time", "gym_time", "wake_up_time", "custom_activities"):
                if fld in (changes_summary.get("updated") or {}):
                    updated_sched[fld] = changes_summary["updated"][fld]
            db.save_routine_schedule_record(updated_sched)
        except Exception as exc:
            logger.debug("Routine schedule version update skipped: %s", exc)

    try:
        from core.time_window_engine import TimeWindowEngine
        twe = TimeWindowEngine(db)
        twe._enqueue_schedule_sync_event(
            {
                "schedule_id": sched_id,
                "account_id": account_id,
                "schedule_date": schedule_date,
                "schedule_version": new_ver,
                "status": (sched or {}).get("status", "SCHEDULED"),
            },
            device_id=device_id or "gemma_chat",
        )
    except Exception as exc:
        logger.debug("Enqueue schedule sync event skipped: %s", exc)

    return new_ver


# ── Capability 1: Direct Gym Mode Activation ──────────────────────────────────


def activate_gym_mode_directly(
    db: Any,
    restriction_mgr: Any,
    payload: Dict[str, Any],
    *,
    account_id: str = "user_lok",
    user_id: str = "local_device_owner",
    device_id: str = "android_phone",
    request_id: str = "",
) -> Dict[str, Any]:
    """Directly activate Gym Mode through Shared Authoritative Backend & queue Windows sync cleanly."""
    req_id = request_id or f"act_req_{uuid.uuid4().hex[:12]}"
    if not has_privilege(db, account_id, "GYM_MODE_ACTIVATE"):
        return {
            "success": False,
            "approval_status": "DENIED",
            "backend_status": "DENIED",
            "windows_sync_status": "NOT_APPLICABLE",
            "error": "Privilege GYM_MODE_ACTIVATE is disabled for Gemma.",
        }

    from core.gemini_assistant_engine import _extract_runtime_flags, _pick_scheduled_gym_activity
    from core.gym_mode_engine import GymModeEngine, is_within_activation_window
    from core.service_health_matrix import enqueue_windows_enforcement_sync, store_uploaded_evidence

    now_dt = _now_ist()
    today = now_dt.strftime("%Y-%m-%d")
    rt = _extract_runtime_flags(db, restriction_mgr, account_id, payload.get("context"))
    blocker = rt["hard_blocker"]
    gym_eng = GymModeEngine(db)
    gym_state = gym_eng.state(account_id, dt=now_dt)
    dec = gym_state.get("decision") or {}
    act = gym_state.get("active_session")
    lives_balance = int(gym_state.get("lives_balance") or 0)
    eligible = gym_state.get("eligible_sessions") or []
    req_activity_id = str(payload.get("gym_activity_id") or "").strip()
    planned: Optional[Dict[str, Any]] = None
    if req_activity_id:
        planned = next((s for s in eligible if str(s.get("activity_id") or "") == req_activity_id), None)
    if planned is None and eligible:
        planned = dict(eligible[0])
    if planned is None:
        planned = _pick_scheduled_gym_activity(db, account_id, today)

    # Process any consented attached proof image through upload + vision analysis first (never silently dropped)
    evidence_summary: Dict[str, Any] = {
        "has_attachment": False,
        "upload_status": "NONE",
        "analysis_status": "NOT_PROVIDED",
        "evidence_id": str(payload.get("evidence_id") or "").strip(),
    }
    img_obj = payload.get("image_attachment") if isinstance(payload.get("image_attachment"), dict) else None
    consent_granted = bool(payload.get("user_image_consent_granted"))
    if img_obj and img_obj.get("image_base64"):
        evidence_summary["has_attachment"] = True
        if not consent_granted:
            evidence_summary["upload_status"] = "CONSENT_REQUIRED"
            evidence_summary["analysis_status"] = "WAITING_USER_CONSENT"
        else:
            up_res = store_uploaded_evidence(
                db,
                {
                    "account_id": account_id,
                    "user_id": user_id,
                    "device_id": device_id,
                    "category": "GYM",
                    "activity_id": str((planned or {}).get("activity_id") or ""),
                    "file_name": img_obj.get("file_name") or "gym_proof.jpg",
                    "mime_type": img_obj.get("mime_type") or "image/jpeg",
                    "image_base64": img_obj.get("image_base64"),
                    "user_message": str(payload.get("message") or ""),
                    "run_analysis": True,
                },
            )
            evidence_summary = {
                "has_attachment": True,
                "upload_status": "UPLOADED" if up_res.get("success") else "UPLOAD_FAILED",
                "upload_id": up_res.get("upload_id", ""),
                "evidence_id": up_res.get("evidence_id", ""),
                "sha256": up_res.get("sha256", ""),
                "stage": up_res.get("stage", ""),
                "analysis_status": up_res.get("analysis_status", "NOT_RUN"),
                "analysis": up_res.get("analysis") or {},
                "error": up_res.get("error", ""),
            }

    if blocker:
        reason = f"Denied: cannot activate Gym Mode while {blocker.replace('_', ' ').title()} is active."
        record_privilege_audit(
            db, user_id=user_id, account_id=account_id, request_id=req_id,
            privilege_key="GYM_MODE_ACTIVATE", action_type="ACTIVATE_GYM_MODE",
            decision="DENIED", reasoning=reason, execution_result={"blocker": blocker, "evidence": evidence_summary},
        )
        return {
            "success": False,
            "approval_status": "DENIED",
            "backend_status": "DENIED",
            "windows_sync_status": "NOT_REQUIRED",
            "reply": reason,
            "request_id": req_id,
            "evidence_summary": evidence_summary,
            "gym_state": gym_state,
        }

    if act:
        sync_info = enqueue_windows_enforcement_sync(
            db,
            account_id=account_id,
            action_type="ACTIVATE_GYM_MODE",
            payload={"session_id": act.get("session_id"), "music_targets": ["spotify", "samsung_music"]},
            request_id=req_id,
            idempotency_key=f"gym_active_{act.get('session_id')}",
            restriction_mgr=restriction_mgr,
        )
        win_state = sync_info["enforcement_status"]
        win_note = (
            "Windows enforcement confirmed."
            if win_state == "ENFORCED"
            else "Windows PC is offline; enforcement queued for sync."
        )
        weekly_rem = gym_state.get("remaining_weekly_hearts", lives_balance)
        purchased_avail = gym_state.get("available_purchased_hearts", 0)
        reason = (
            f"Gym Mode is already active (session {act.get('session_id')}). Spotify & Samsung Music unlocked until 8:30 PM cutoff "
            f"({lives_balance} hearts: {weekly_rem}/3 weekly, {purchased_avail} purchased). {win_note}"
        )
        return {
            "success": True,
            "approval_status": "ACTIVATED",
            "backend_status": "ACTIVATED",
            "windows_sync_status": win_state,
            "sync_id": sync_info.get("sync_id", ""),
            "reply": reason,
            "request_id": req_id,
            "transaction_id": str(act.get("session_id") or ""),
            "session_id": act.get("session_id"),
            "evidence_summary": evidence_summary,
            "gym_state": gym_state,
        }

    # Check actual Gym policy rules (window 17:00-20:30 IST, lives > 0, planned Gym session)
    can_activate = False
    policy_reason = gym_state.get("message") or "Gym Mode is not currently eligible."
    if planned and planned.get("activity_id"):
        can_activate, can_msg = gym_eng.can_activate(str(planned.get("activity_id")), account_id=account_id, dt=now_dt)
        policy_reason = "Eligible under Gym policy." if can_activate else can_msg
    elif dec.get("gym_planned") is True and not is_within_activation_window(now_dt):
        policy_reason = "GYM Mode activation is permitted from 5:00 PM until strictly before 8:30 PM."
    elif dec.get("gym_planned") is True:
        policy_reason = "Gym is marked planned today, but no enabled Gym session slot is scheduled yet."

    if not can_activate:
        record_privilege_audit(
            db, user_id=user_id, account_id=account_id, request_id=req_id,
            privilege_key="GYM_MODE_ACTIVATE", action_type="ACTIVATE_GYM_MODE",
            decision="DENIED", reasoning=policy_reason, execution_result={"decision": dec, "evidence": evidence_summary},
        )
        return {
            "success": False,
            "approval_status": "DENIED",
            "backend_status": "DENIED",
            "windows_sync_status": "NOT_REQUIRED",
            "reply": policy_reason,
            "request_id": req_id,
            "evidence_summary": evidence_summary,
            "gym_state": gym_state,
        }

    exp_rev = int(dec.get("revision") or 0)
    res = gym_eng.activate_session(
        str(planned.get("activity_id") or ""),
        account_id=account_id,
        dt=now_dt,
        expected_revision=exp_rev,
        request_id=f"gemma_gym_{req_id}",
    )
    ok = bool(res.get("success"))
    win_sync_status = "NOT_REQUIRED"
    sync_id = ""
    if ok:
        sync_info = enqueue_windows_enforcement_sync(
            db,
            account_id=account_id,
            action_type="ACTIVATE_GYM_MODE",
            payload={
                "session_id": res.get("session_id"),
                "gym_activity_id": planned.get("activity_id"),
                "music_targets": ["spotify", "samsung_music"],
                "evidence_id": evidence_summary.get("evidence_id") or "",
            },
            request_id=req_id,
            idempotency_key=f"gym_sync_{req_id}",
            restriction_mgr=restriction_mgr,
        )
        win_sync_status = sync_info["enforcement_status"]
        sync_id = sync_info.get("sync_id", "")

    if ok:
        win_msg = (
            "Enforced on Windows PC."
            if win_sync_status == "ENFORCED"
            else "Windows PC is offline — desktop enforcement is queued for automatic sync on reconnect."
        )
        ev_note = ""
        if evidence_summary.get("has_attachment"):
            ev_note = f" Attached proof status: {evidence_summary.get('analysis_status')}."
        else:
            ev_note = " Submit workout proof before 8:30 PM cutoff to avoid a heart and point penalty."
        reply = f"Gym Mode activated in StrictRecords backend (session `{res.get('session_id')}`). Spotify & Samsung Music are unlocked until 8:30 PM cutoff. {win_msg}{ev_note}"
    else:
        reply = str(res.get("error") or "Gym Mode activation rejected by backend.")

    audit_id = record_privilege_audit(
        db, user_id=user_id, account_id=account_id, request_id=req_id,
        privilege_key="GYM_MODE_ACTIVATE", action_type="ACTIVATE_GYM_MODE",
        original_values={"planned_activity": planned.get("activity_id"), "status": dec.get("status")},
        proposed_values={"activate": True, "revision": exp_rev, "evidence_id": evidence_summary.get("evidence_id") or ""},
        decision="APPROVED" if ok else "DENIED", reasoning=reply,
        execution_result={**res, "windows_sync_status": win_sync_status, "evidence": evidence_summary},
        idempotency_key=f"gemma_gym_{req_id}",
    )
    return {
        "success": ok,
        "approval_status": "ACTIVATED" if ok else "DENIED",
        "backend_status": "ACTIVATED" if ok else "DENIED",
        "windows_sync_status": win_sync_status,
        "sync_id": sync_id,
        "request_id": req_id,
        "audit_id": audit_id,
        "transaction_id": str(res.get("session_id") or ""),
        "session_id": str(res.get("session_id") or ""),
        "reply": reply,
        "evidence_summary": evidence_summary,
        "gym_result": res,
        "gym_state": res.get("state") or gym_state,
    }


# ── Capability 2, 3, 4: Exam, Travel, Movie Booking & Proof Analysis ──────────


_TICKET_STATUS_SCHEMA: Dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "properties": {
        "booking_status": {"type": "string", "enum": ["CONFIRMED", "CANCELLED", "PENDING", "UNVERIFIED"]},
        "category": {"type": "string"},
        "title": {"type": "string"},
        "venue_or_carrier": {"type": "string"},
        "event_date": {"type": "string"},
        "start_time": {"type": "string"},
        "end_time": {"type": "string"},
        "booking_reference": {"type": "string"},
        "origin": {"type": "string"},
        "destination": {"type": "string"},
        "has_qr_code": {"type": "boolean"},
        "confidence": {"type": "number"},
        "reasoning": {"type": "string"},
    },
    "required": [
        "booking_status", "category", "title", "venue_or_carrier", "event_date",
        "start_time", "end_time", "booking_reference", "origin", "destination",
        "has_qr_code", "confidence", "reasoning",
    ],
}


def book_event_or_ticket(
    db: Any,
    kind: str,
    payload: Dict[str, Any],
    *,
    account_id: str = "user_lok",
    user_id: str = "local_device_owner",
    device_id: str = "android_phone",
    request_id: str = "",
    model_evaluator: Optional[Callable[[str, str], Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    """Handles EXAM, TRAVEL, and MOVIE bookings, optional proof analysis, and auto schedule adjustment."""
    req_id = request_id or f"act_req_{uuid.uuid4().hex[:12]}"
    kind = kind.upper()
    priv_map = {"EXAM": "EXAM_SLOT_BOOK", "TRAVEL": "TRAVEL_BOOK", "MOVIE": "MOVIE_BOOK"}
    priv_key = priv_map[kind]
    if not has_privilege(db, account_id, priv_key):
        return {"success": False, "approval_status": "DENIED", "error": f"Privilege {priv_key} is disabled for Gemma."}

    now_dt = _now_ist()
    message = str(payload.get("message") or "").strip()
    attachments = _decode_attachments(payload)
    evidence_text = str(payload.get("evidence_text") or payload.get("proof_text") or "").strip()
    evidence_refs = [{"filename": f, "sha256": sha} for f, _, sha in attachments]

    date_str = str(payload.get("date") or "").strip() or _extract_date_from_text(message, now_dt)
    times = _extract_times_from_text(message)
    start_hhmm = str(payload.get("start_time") or "").strip() or (times[0] if times else "")
    end_hhmm = str(payload.get("end_time") or "").strip() or (times[1] if len(times) > 1 else "")

    title = str(payload.get("title") or "").strip()
    venue = str(payload.get("institution") or payload.get("venue") or payload.get("cinema_name") or "").strip()
    origin = str(payload.get("origin") or "").strip()
    destination = str(payload.get("destination") or "").strip()
    travel_mode = str(payload.get("travel_mode") or "").strip()
    booking_ref = str(payload.get("booking_reference") or "").strip()
    has_qr = False
    model_used = "natural_language_validated"

    # Analyse ticket/announcement proof when attachments or evidence text are supplied
    if attachments or evidence_text:
        if not has_privilege(db, account_id, "BOOKING_PROOF_ANALYSE"):
            return {"success": False, "approval_status": "DENIED", "error": "Privilege BOOKING_PROOF_ANALYSE is disabled."}
        from core.prebooking_documents import AttachmentImporter
        importer = AttachmentImporter(_prebooking_root(db) / "imports")
        parsed_docs = []
        raw_texts = [evidence_text] if evidence_text else []
        image_bytes: List[bytes] = []
        for fname, raw, _ in attachments:
            doc = importer.read(raw, fname)
            parsed_docs.append(doc)
            if doc.mime.startswith("image/"):
                image_bytes.append(raw)
            for pg in doc.pages:
                if pg.text:
                    raw_texts.append(pg.text)
        combined_text = "\n".join(t for t in raw_texts if t).strip()
        prompt = (
            f"Analyze this {kind} booking/announcement evidence for StrictRecords. Extract exact dates/times/status. "
            f"Do NOT treat unverified/cancelled/draft text as CONFIRMED. Note whether a QR code appears.\n"
            f"User message: {message}\nExtracted document text:\n{combined_text[:4000]}"
        )
        ok_model, model_res, provider_note = _invoke_model_json(
            prompt, _TICKET_STATUS_SCHEMA, f"{kind.lower()}_proof_analysis",
            model_evaluator=model_evaluator, images=image_bytes[:2] if image_bytes else None,
        )
        if not ok_model or model_res is None:
            reason = f"{provider_note} Proof preserved safely with PENDING_REVIEW — no fabricated confirmation created."
            audit_id = record_privilege_audit(
                db, user_id=user_id, account_id=account_id, request_id=req_id,
                privilege_key="BOOKING_PROOF_ANALYSE", action_type=f"{kind}_PROOF_ANALYSIS",
                evidence_refs=evidence_refs, decision="PENDING_REVIEW", reasoning=reason,
            )
            return {
                "success": True,
                "approval_status": "PENDING_REVIEW",
                "request_id": req_id,
                "audit_id": audit_id,
                "reply": reason,
                "evidence_preserved": True,
            }
        model_used = provider_note
        b_status = str(model_res.get("booking_status") or "UNVERIFIED").upper()
        if model_res.get("has_qr_code"):
            has_qr = True
        if b_status in ("CANCELLED", "UNVERIFIED", "PENDING"):
            rej_status = "REJECTED" if b_status == "CANCELLED" else "PENDING_REVIEW"
            reason = f"{kind.title()} proof analyzed by {model_used}: status is **{b_status}** ({model_res.get('reasoning') or 'not confirmed'}). Not saved as confirmed booking."
            audit_id = record_privilege_audit(
                db, user_id=user_id, account_id=account_id, request_id=req_id,
                privilege_key="BOOKING_PROOF_ANALYSE", action_type=f"{kind}_PROOF_ANALYSIS",
                evidence_refs=evidence_refs, proposed_values=model_res, decision=rej_status, reasoning=reason,
            )
            return {"success": False, "approval_status": rej_status, "booking_status": b_status, "request_id": req_id, "audit_id": audit_id, "reply": reason}

        date_str = date_str or str(model_res.get("event_date") or "").strip() or _extract_date_from_text(combined_text, now_dt)
        ex_start = str(model_res.get("start_time") or "").strip()
        ex_end = str(model_res.get("end_time") or "").strip()
        if ex_start and re.match(r"^\d{2}:\d{2}$", ex_start):
            start_hhmm = start_hhmm or ex_start
        if ex_end and re.match(r"^\d{2}:\d{2}$", ex_end):
            end_hhmm = end_hhmm or ex_end
        title = title or str(model_res.get("title") or "").strip()
        venue = venue or str(model_res.get("venue_or_carrier") or "").strip()
        origin = origin or str(model_res.get("origin") or "").strip()
        destination = destination or str(model_res.get("destination") or "").strip()
        booking_ref = booking_ref or str(model_res.get("booking_reference") or "").strip()
        if not travel_mode:
            travel_mode = str(model_res.get("category") or "").strip()
        if not booking_ref:
            pm = _PNR_RE.search(combined_text)
            if pm:
                booking_ref = pm.group(1)

    if kind == "TRAVEL" and not (attachments or evidence_text):
        # Travel without proof cannot be treated as proof-verified unless user clearly attached confirmation
        if any(k in message.lower() for k in ("buy ticket", "purchase ticket", "book a ticket for me", "pay for")):
            return {
                "success": False,
                "approval_status": "DENIED",
                "request_id": req_id,
                "reply": "Gemma cannot purchase travel tickets or make external payments. Upload or attach your confirmed ticket to book protection & adjust your schedule.",
            }

    if not date_str or not start_hhmm:
        missing = [m for m, v in (("date", date_str), ("start_time", start_hhmm)) if not v]
        clar = f"Please specify the {' and '.join(missing)} for your {kind.lower()} booking."
        return {"success": True, "approval_status": "NEEDS_CLARIFICATION", "request_id": req_id, "reply": clar, "missing_fields": missing}

    is_manual_end = False
    if not end_hhmm:
        if kind == "EXAM":
            is_manual_end = True
        elif kind == "MOVIE":
            st_dt = datetime.fromisoformat(f"{date_str}T{start_hhmm}:00+05:30")
            end_hhmm = (st_dt + timedelta(hours=2, minutes=30)).strftime("%H:%M")
        else:
            st_dt = datetime.fromisoformat(f"{date_str}T{start_hhmm}:00+05:30")
            end_hhmm = (st_dt + timedelta(hours=2)).strftime("%H:%M")

    start_iso = f"{date_str}T{start_hhmm}:00+05:30"
    end_iso = "UNKNOWN — MANUAL END" if is_manual_end else f"{date_str}T{end_hhmm}:00+05:30"
    if not is_manual_end and end_hhmm <= start_hhmm:
        next_day = (datetime.fromisoformat(f"{date_str}T00:00:00+05:30") + timedelta(days=1)).strftime("%Y-%m-%d")
        end_iso = f"{next_day}T{end_hhmm}:00+05:30"

    if kind == "EXAM":
        title = title or "Scheduled Examination"
        venue = venue or "Institution / Exam Hall"
    elif kind == "MOVIE":
        title = title or "Movie Showtime"
        venue = venue or "Cinema Theatre"
    else:
        if not travel_mode:
            low = message.lower()
            travel_mode = "Flight" if "flight" in low else ("Bus" if "bus" in low else "Train")
        origin = origin or "Origin"
        destination = destination or "Destination"
        title = title or f"{travel_mode}: {origin} -> {destination}"

    # Build normalized candidate compatible with PrebookingSchedule.confirm()
    def mk_f(val: str) -> Dict[str, Any]:
        return {"normalized": val, "raw": val, "confidence": 0.95, "uncertain": False, "source": model_used}

    fields: Dict[str, Any] = {
        "start": mk_f(start_iso),
        "end": mk_f(end_iso) if not is_manual_end else {"normalized": "UNKNOWN — MANUAL END", "raw": "UNKNOWN — MANUAL END", "confidence": 0.95, "uncertain": False},
        "timezone": mk_f("Asia/Kolkata"),
        "booking_reference": mk_f(booking_ref or f"REF-{req_id[-6:].upper()}"),
    }
    if kind == "EXAM":
        fields.update({"exam_name": mk_f(title), "institution": mk_f(venue), "exam_date": mk_f(date_str)})
    elif kind == "MOVIE":
        fields.update({"movie_title": mk_f(title), "cinema_name": mk_f(venue), "has_qr_code": mk_f(str(has_qr).lower())})
    else:
        fields.update({"origin": mk_f(origin), "destination": mk_f(destination), "travel_mode": mk_f(travel_mode)})

    sched = _get_prebooking_schedule(db)
    cand_id = f"cand_{uuid.uuid4().hex[:10]}"
    imp_id = f"imp_{uuid.uuid4().hex[:10]}"
    report = {
        "import_id": imp_id,
        "kind": kind,
        "default_timezone": "Asia/Kolkata",
        "documents": [],
        "records": [
            {
                "candidate_id": cand_id,
                "kind": kind,
                "provider": model_used,
                "start": start_iso,
                "end": end_iso,
                "is_manual_end": is_manual_end,
                "fields": fields,
                "source_documents": evidence_refs or [{"filename": "gemma_chat_booking", "sha256": hashlib.sha256(message.encode()).hexdigest()}],
                "requires_confirmation": True,
            }
        ],
    }
    with db._connect() as conn:
        conn.execute(
            "INSERT INTO prebooking_imports (import_id, account_id, kind, report_json, created_at) VALUES (?, ?, ?, ?, ?)",
            (imp_id, account_id, kind, json.dumps(report), _now_ist().isoformat()),
        )
        conn.commit()

    # For TRAVEL bookings whose start is more than 2 days away OR urgent bookings from chat: check conflicts cleanly via confirm()
    # Note: PrebookingSchedule.eligibility(TRAVEL) enforces opens 2d ahead / 6h before deadline. If inside window -> confirm(), else report exact policy window!
    try:
        res = sched.confirm(
            account=account_id,
            import_id=imp_id,
            selections=[report["records"][0]],
            request_id=f"pb_{req_id}",
            opted_in=True,
        )
    except ValueError as exc:
        err = str(exc)
        audit_id = record_privilege_audit(
            db, user_id=user_id, account_id=account_id, request_id=req_id,
            privilege_key=priv_key, action_type=f"{kind}_BOOK",
            evidence_refs=evidence_refs, proposed_values=fields,
            decision="REJECTED", reasoning=err,
        )
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "audit_id": audit_id, "reply": f"{kind.title()} booking blocked: {err}"}

    record = (res.get("records") or [{}])[0]
    booking_id = str(record.get("booking_id") or "")

    # Auto-check any conflicting non-exempt slots when SCHEDULE_AUTO_ADJUST is enabled
    adjusted_slots: List[Dict[str, Any]] = []
    if has_privilege(db, account_id, "SCHEDULE_AUTO_ADJUST"):
        with db._connect() as conn:
            ex_rows = conn.execute(
                "SELECT activity_id, type, title, status FROM scheduled_activities WHERE date = ? AND account_id = ? AND status = 'EXCUSED'",
                (date_str, account_id),
            ).fetchall()
            for r in ex_rows:
                adjusted_slots.append({"activity_id": r[0], "type": r[1], "title": r[2], "new_status": r[3]})
        _bump_and_sync_schedule(
            db, schedule_date=date_str, account_id=account_id, device_id=device_id,
            reason=f"Auto-adjusted for confirmed {kind} booking ({booking_id})",
            changes_summary={"original": {}, "updated": {"booking_id": booking_id, "adjusted_slots": adjusted_slots}},
        )

    reply = (
        f"{kind.title()} booking confirmed (`{booking_id}`) for **{date_str}** "
        f"({start_hhmm} – {'UNKNOWN — MANUAL END' if is_manual_end else end_hhmm}). "
        + (f"Automatically adjusted {len(adjusted_slots)} overlapping schedule slot(s)." if adjusted_slots else "Schedule synchronized cleanly without disturbing unrelated activities.")
    )
    audit_id = record_privilege_audit(
        db, user_id=user_id, account_id=account_id, request_id=req_id,
        privilege_key=priv_key, action_type=f"{kind}_BOOK",
        evidence_refs=evidence_refs, proposed_values={"start": start_iso, "end": end_iso, "title": title},
        decision="APPROVED", reasoning=reply,
        execution_result={"booking_id": booking_id, "adjusted_slots": adjusted_slots, "has_qr_code": has_qr},
        idempotency_key=f"pb_{req_id}",
    )
    return {
        "success": True,
        "approval_status": "ACTIVATED",
        "request_id": req_id,
        "audit_id": audit_id,
        "booking_id": booking_id,
        "confirmed_start": start_iso,
        "confirmed_end": end_iso,
        "is_manual_end": is_manual_end,
        "has_qr_code": has_qr,
        "adjusted_slots": adjusted_slots,
        "booking": record,
        "reply": reply,
    }


# ── Capability 6 & 7: Proof Validation & Automatic Points Claim ─────────────


def validate_proof_and_claim_points(
    db: Any,
    payload: Dict[str, Any],
    *,
    account_id: str = "user_lok",
    user_id: str = "local_device_owner",
    device_id: str = "android_phone",
    request_id: str = "",
    model_evaluator: Optional[Callable[[str, str], Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    """Validates submitted evidence and credits points atomically without routine manual review."""
    req_id = request_id or f"act_req_{uuid.uuid4().hex[:12]}"
    if not has_privilege(db, account_id, "PROOF_VALIDATE"):
        return {"success": False, "approval_status": "DENIED", "error": "Privilege PROOF_VALIDATE is disabled for Gemma."}

    msg = str(payload.get("message") or "").lower()
    sub_id = str(payload.get("submission_id") or payload.get("evidence_id") or "").strip()
    if (
        not sub_id
        or "<" in sub_id
        or ">" in sub_id
        or sub_id.lower() in ("none", "null", "unknown", "placeholder", "n/a", "evidence_id_from_user")
    ):
        sub_id = ""

    # 0. If an inline consented chat proof photo was passed without prior upload, persist it now.
    img_obj = payload.get("image_attachment") if isinstance(payload.get("image_attachment"), dict) else None
    if not sub_id and img_obj and img_obj.get("image_base64") and bool(payload.get("user_image_consent_granted", True)):
        try:
            from core.service_health_matrix import store_uploaded_evidence
            cat_guess = str(payload.get("category") or "").strip().upper()
            if not cat_guess:
                cat_guess = "GYM" if ("gym" in msg or "workout" in msg) else ("TRAVEL" if "travel" in msg else "GENERAL")
            up = store_uploaded_evidence(
                db,
                {
                    "account_id": account_id,
                    "user_id": user_id,
                    "device_id": device_id,
                    "category": cat_guess,
                    "file_name": img_obj.get("file_name") or "chat_proof.jpg",
                    "mime_type": img_obj.get("mime_type") or "image/jpeg",
                    "image_base64": img_obj.get("image_base64"),
                    "user_message": str(payload.get("message") or ""),
                    "run_analysis": model_evaluator is None,
                },
            )
            if up.get("success") and up.get("evidence_id"):
                sub_id = str(up["evidence_id"])
        except Exception as _up_err:
            logger.debug("Inline chat proof upload skipped: %s", _up_err)

    # 1. Route Hydration claims to HydrationEngine if hydration mentioned or matching hydration_submissions
    with db._connect() as conn:
        hyd_row = None
        if sub_id:
            hyd_row = conn.execute("SELECT * FROM hydration_submissions WHERE submission_id = ? LIMIT 1", (sub_id,)).fetchone()
        elif "hydration" in msg or "water" in msg:
            hyd_row = conn.execute("SELECT * FROM hydration_submissions WHERE account_id = ? ORDER BY created_at DESC LIMIT 1", (account_id,)).fetchone()

    if hyd_row is not None:
        hyd_dict = dict(hyd_row)
        sid = str(hyd_dict["submission_id"])
        if int(hyd_dict.get("points_awarded") or 0) > 0:
            return {
                "success": True,
                "approval_status": "APPROVED",
                "points_transaction_status": "ALREADY_CREDITED",
                "points_awarded": 0,
                "request_id": req_id,
                "submission_id": sid,
                "reply": f"Hydration proof `{sid}` was already approved and credited ({hyd_dict['points_awarded']} pt). Duplicate claim prevented.",
            }
        if model_evaluator is not None:
            ok_m, m_res, _ = _invoke_model_json(
                f"Validate hydration before/after photos for submission {sid}",
                {"type": "object", "properties": {"status": {"type": "string"}, "reason": {"type": "string"}}, "required": ["status", "reason"]},
                "hydration_validation", model_evaluator=model_evaluator,
            )
            if not ok_m or m_res is None:
                return {
                    "success": True,
                    "approval_status": "PENDING_VALIDATION",
                    "points_transaction_status": "NOT_CREDITED",
                    "request_id": req_id,
                    "submission_id": sid,
                    "reply": "AI validation model is unavailable. Original hydration proof preserved with PENDING_VALIDATION — not rejected or falsely credited.",
                }
            sim_status = str(m_res.get("status") or "NEEDS_REVIEW").upper()
            hint = str(m_res.get("reason") or "")
        else:
            sim_status = None
            hint = None
        from core.hydration_engine import HydrationEngine
        h_eng = HydrationEngine(db)
        try:
            vres = h_eng.validate_submission(sid, account_id=account_id, simulate_status=sim_status, explanation_hint=hint)
        except Exception as exc:
            return {
                "success": True,
                "approval_status": "PENDING_VALIDATION",
                "points_transaction_status": "NOT_CREDITED",
                "request_id": req_id,
                "submission_id": sid,
                "reply": f"Validation service unavailable ({exc}). Evidence preserved as PENDING_VALIDATION.",
            }
        v_status = str(vres.get("validation_status") or vres.get("status") or "PENDING_VALIDATION").upper()
        pts_awarded = int(vres.get("points_awarded") or 0)
        tx_status = "CREDITED" if pts_awarded > 0 else "NOT_CREDITED"
        audit_id = record_privilege_audit(
            db, user_id=user_id, account_id=account_id, request_id=req_id,
            privilege_key="POINTS_CLAIM" if pts_awarded > 0 else "PROOF_VALIDATE",
            action_type="HYDRATION_PROOF_CLAIM",
            evidence_refs=[{"submission_id": sid}], decision=v_status,
            reasoning=str(vres.get("reason") or ""), execution_result=vres, idempotency_key=f"claim_{sid}",
        )
        return {
            "success": v_status in ("APPROVED", "PENDING_VALIDATION", "NEEDS_REVIEW"),
            "approval_status": v_status,
            "points_transaction_status": tx_status,
            "points_awarded": pts_awarded,
            "transaction_id": f"tx_hydration_{sid}" if pts_awarded > 0 else "",
            "request_id": req_id,
            "audit_id": audit_id,
            "submission_id": sid,
            "reply": f"Hydration proof `{sid}`: Approval = **{v_status}**, Points Claim = **{tx_status}** (+{pts_awarded} pts).",
        }

    # 2. Check College Attendance Claims
    with db._connect() as conn:
        col_row = None
        try:
            if sub_id:
                col_row = conn.execute("SELECT * FROM college_attendance_claims WHERE claim_id = ? LIMIT 1", (sub_id,)).fetchone()
            elif "college" in msg or "attendance" in msg:
                col_row = conn.execute("SELECT * FROM college_attendance_claims WHERE account_id = ? ORDER BY created_at DESC LIMIT 1", (account_id,)).fetchone()
        except sqlite3.OperationalError:
            col_row = None

    if col_row is not None:
        c_dict = dict(col_row)
        cid = str(c_dict["claim_id"])
        if str(c_dict.get("gemma_decision") or "").upper() == "APPROVED":
            pts = int(c_dict.get("points_awarded") or 0)
            return {
                "success": True,
                "approval_status": "APPROVED",
                "points_transaction_status": "CREDITED" if pts > 0 else "ALREADY_CREDITED",
                "points_awarded": pts,
                "transaction_id": f"se_col_{cid}",
                "request_id": req_id,
                "submission_id": cid,
                "reply": f"College attendance claim `{cid}` is **APPROVED** and credited (+{pts} pts, tx `se_col_{cid}`).",
            }
        # Evaluate pending college claim using model/validator
        pts = int(c_dict.get("recommended_points") or 8)
        if str(c_dict.get("deadline_status") or "ON_TIME") != "ON_TIME":
            return {
                "success": False, "approval_status": "REJECTED", "points_transaction_status": "NOT_CREDITED",
                "points_awarded": 0, "request_id": req_id, "submission_id": cid,
                "reply": f"College attendance claim `{cid}` rejected: 6:00 PM deadline expired.",
            }
        ok_m, m_res, _ = _invoke_model_json(
            f"Validate college attendance claim {cid}: mode={c_dict.get('attendance_mode')}, start={c_dict.get('claimed_start')}, end={c_dict.get('claimed_end')}",
            {"type": "object", "properties": {"decision": {"type": "string"}, "points": {"type": "integer"}, "reason": {"type": "string"}}, "required": ["decision", "reason"]},
            "college_attendance_validation", model_evaluator=model_evaluator,
        )
        if not ok_m or m_res is None:
            return {
                "success": True, "approval_status": "PENDING_REVIEW", "points_transaction_status": "NOT_CREDITED",
                "request_id": req_id, "submission_id": cid,
                "reply": "Validation model is unavailable; college attendance evidence preserved as PENDING_REVIEW.",
            }
        dec = str(m_res.get("decision") or "NEEDS_REVIEW").upper()
        pts_final = int(m_res.get("points") or pts) if dec == "APPROVED" else 0
        tx_id = ""
        tx_status = "NOT_CREDITED"
        if dec == "APPROVED" and has_privilege(db, account_id, "POINTS_CLAIM"):
            from core.college_attendance_engine import CollegeAttendanceStore
            store = CollegeAttendanceStore(db)
            tx_id = store._award_points(account_id, cid, str(c_dict["attendance_date"]), pts_final, max(1, pts_final // 8))
            tx_status = "CREDITED"
            with db._connect() as conn:
                conn.execute("UPDATE college_attendance_claims SET gemma_decision = 'APPROVED', points_awarded = ? WHERE claim_id = ?", (pts_final, cid))
                conn.commit()
        audit_id = record_privilege_audit(
            db, user_id=user_id, account_id=account_id, request_id=req_id,
            privilege_key="POINTS_CLAIM" if dec == "APPROVED" else "PROOF_VALIDATE",
            action_type="COLLEGE_ATTENDANCE_CLAIM", evidence_refs=[{"claim_id": cid}],
            decision=dec, reasoning=str(m_res.get("reason") or ""), execution_result={"tx_id": tx_id, "points": pts_final},
            idempotency_key=f"col_{cid}",
        )
        return {
            "success": dec in ("APPROVED", "NEEDS_REVIEW", "PENDING_REVIEW"),
            "approval_status": dec,
            "points_transaction_status": tx_status,
            "points_awarded": pts_final,
            "transaction_id": tx_id,
            "request_id": req_id,
            "audit_id": audit_id,
            "submission_id": cid,
            "reply": f"College attendance `{cid}`: Approval = **{dec}**, Points Claim = **{tx_status}** (+{pts_final} pts).",
        }

    # 3. Standard Evidence Proofs (evidence_files + proof_reviews: HOURLY, GYM, TRAVEL, WAKE_UP)
    with db._connect() as conn:
        ev_row = None
        if sub_id:
            ev_row = conn.execute(
                """
                SELECT ef.evidence_id, ef.record_type AS task_type, ef.date, ef.sha256_hash,
                       COALESCE(NULLIF(pr.activity_id, ''), ef.related_record_id, '') AS activity_id,
                       ef.metadata_json, ef.is_deleted, ef.timestamp,
                       pr.status AS review_status, pr.points_awarded, pr.review_id AS submission_id,
                       pr.reason_note, pr.verified_place_id, pr.location_status
                FROM evidence_files ef
                LEFT JOIN proof_reviews pr ON pr.evidence_id = ef.evidence_id
                WHERE ef.evidence_id = ? OR pr.review_id = ? OR ef.related_record_id = ?
                LIMIT 1
                """,
                (sub_id, sub_id, sub_id),
            ).fetchone()
        else:
            type_filter = "GYM" if ("gym" in msg or "workout" in msg) else ("TRAVEL" if "travel" in msg else "")
            if type_filter:
                ev_row = conn.execute(
                    """
                    SELECT ef.evidence_id, ef.record_type AS task_type, ef.date, ef.sha256_hash,
                           COALESCE(NULLIF(pr.activity_id, ''), ef.related_record_id, '') AS activity_id,
                           ef.metadata_json, ef.is_deleted, ef.timestamp,
                           pr.status AS review_status, pr.points_awarded, pr.review_id AS submission_id,
                           pr.reason_note, pr.verified_place_id, pr.location_status
                    FROM evidence_files ef
                    LEFT JOIN proof_reviews pr ON pr.evidence_id = ef.evidence_id
                    WHERE LOWER(ef.record_type) LIKE ? AND IFNULL(ef.is_deleted, 0) = 0
                    ORDER BY ef.timestamp DESC LIMIT 1
                    """,
                    (f"%{type_filter.lower()}%",),
                ).fetchone()
            is_new_submit_without_photo = (
                img_obj is None
                and any(k in msg for k in ("submitting proof", "submit proof", "uploading proof", "upload proof"))
            )
            if ev_row is None and not (is_new_submit_without_photo and type_filter):
                ev_row = conn.execute(
                    """
                    SELECT ef.evidence_id, ef.record_type AS task_type, ef.date, ef.sha256_hash,
                           COALESCE(NULLIF(pr.activity_id, ''), ef.related_record_id, '') AS activity_id,
                           ef.metadata_json, ef.is_deleted, ef.timestamp,
                           pr.status AS review_status, pr.points_awarded, pr.review_id AS submission_id,
                           pr.reason_note, pr.verified_place_id, pr.location_status
                    FROM evidence_files ef
                    LEFT JOIN proof_reviews pr ON pr.evidence_id = ef.evidence_id
                    WHERE IFNULL(ef.is_deleted, 0) = 0
                    ORDER BY ef.timestamp DESC LIMIT 1
                    """
                ).fetchone()

    if ev_row is None:
        cat_hint = f" {type_filter.lower()}" if not sub_id and ("gym" in msg or "workout" in msg or "travel" in msg) else ""
        return {
            "success": False,
            "approval_status": "NEEDS_INFO",
            "points_transaction_status": "NOT_CREDITED",
            "request_id": req_id,
            "reply": f"No submitted{cat_hint} proof photo was found yet. Tap the '+' button to attach your photo proof, then send again.",
        }

    ev = dict(ev_row)
    ev_id = str(ev["evidence_id"])
    ev_sub_id = str(ev.get("submission_id") or ev_id)
    act_id = str(ev.get("activity_id") or "")
    cur_rev = str(ev.get("review_status") or "PENDING").upper()
    ev_meta = {}
    try:
        ev_meta = json.loads(ev.get("metadata_json") or "{}") if isinstance(ev.get("metadata_json"), str) else (ev.get("metadata_json") or {})
    except Exception:
        ev_meta = {}
    ev_desc = str(ev.get("reason_note") or ev_meta.get("description") or payload.get("message") or "").strip()

    if int(ev.get("is_deleted") or 0) == 1:
        return {"success": False, "approval_status": "REJECTED", "points_transaction_status": "NOT_CREDITED", "request_id": req_id, "reply": f"Evidence `{ev_id}` is marked deleted/corrupted."}

    # Already approved & credited check (prevent duplicate claim using real score_events columns)
    with db._connect() as conn:
        prior_credit = conn.execute(
            """
            SELECT event_id, points FROM score_events
            WHERE points > 0 AND (
                event_id = ? OR parent_event_id = ? OR description LIKE ?
            ) LIMIT 1
            """,
            (f"pts_award_{ev_sub_id}", ev_id, f"%{ev_id}%"),
        ).fetchone()
    if cur_rev == "APPROVED" and prior_credit is not None:
        pts_done = int(prior_credit[1])
        return {
            "success": True,
            "approval_status": "APPROVED",
            "points_transaction_status": "ALREADY_CREDITED",
            "points_awarded": 0,
            "transaction_id": str(prior_credit[0]),
            "request_id": req_id,
            "evidence_id": ev_id,
            "reply": f"Proof `{ev_id}` is already **APPROVED** and points (+{pts_done} pts) were already credited (tx `{prior_credit[0]}`). Duplicate claim prevented.",
        }

    # Read-only status query guard: report current authoritative state without overwriting rejected/pending rows
    is_status_check_only = (
        img_obj is None
        and any(k in msg for k in ("check my latest proof", "check latest proof", "proof status"))
        and not any(k in msg for k in ("validate", "claim", "re-validate", "revalidate", "retry"))
    )
    if cur_rev == "REJECTED" and img_obj is None and not any(k in msg for k in ("re-validate", "revalidate", "retry")):
        return {
            "success": True,
            "approval_status": "REJECTED",
            "points_transaction_status": "NOT_CREDITED",
            "points_awarded": 0,
            "request_id": req_id,
            "evidence_id": ev_id,
            "reply": f"Latest proof `{ev_id}` ({ev.get('task_type') or 'GENERAL'}) is **REJECTED** ({ev_desc or 'see Proof History for details'}). Points Claim = **NOT_CREDITED**.",
        }
    if is_status_check_only and cur_rev in ("PENDING", "PENDING_VALIDATION", "NEEDS_REVIEW", "LOCATION_REQUIRED"):
        return {
            "success": True,
            "approval_status": cur_rev,
            "points_transaction_status": "NOT_CREDITED",
            "points_awarded": 0,
            "request_id": req_id,
            "evidence_id": ev_id,
            "reply": f"Latest proof `{ev_id}` ({ev.get('task_type') or 'GENERAL'}, {ev.get('date') or ''}) is currently **{cur_rev}**. Points Claim = **NOT_CREDITED** until verification succeeds.",
        }

    # Global Location Verification Gate when location_context is provided or required for location-dependent proof
    ev_cat = str(payload.get("category") or ev.get("task_type") or "").strip().upper()
    loc_ctx = payload.get("location_context") if isinstance(payload.get("location_context"), dict) else None
    if loc_ctx is not None or bool(payload.get("require_location", False)):
        if ev_cat in ("GYM", "TRAVEL", "COLLEGE", "OFFICE") or bool(payload.get("require_location", False)):
            from core.global_location_engine import evaluate_location_for_activity
            loc_eval = evaluate_location_for_activity(
                db,
                account_id=account_id,
                activity_type=ev_cat or "GENERAL",
                selected_place_id=str(payload.get("verified_place_id") or payload.get("place_id") or ev.get("verified_place_id") or ""),
                expected_categories=[ev_cat] if ev_cat in ("GYM", "TRAVEL", "COLLEGE", "OFFICE") else None,
                gps_fix=loc_ctx or payload,
                require_location=True,
                device_id=device_id,
                activity_id=act_id,
                submission_id=ev_sub_id,
            )
            if not loc_eval.get("verified"):
                loc_st = str(loc_eval.get("status") or "LOCATION_REQUIRED")
                loc_reason = (
                    loc_eval.get("explanation")
                    or loc_eval.get("reason")
                    or ", ".join(loc_eval.get("missing_reasons") or [])
                    or "Location verification required."
                )
                return {
                    "success": True,
                    "approval_status": loc_st,
                    "points_transaction_status": "NOT_CREDITED",
                    "points_awarded": 0,
                    "request_id": req_id,
                    "evidence_id": ev_id,
                    "location_evaluation": loc_eval,
                    "reply": f"Evidence `{ev_id}` preserved without awarding points ({loc_st}): {loc_reason}",
                }

    # Invoke AI validator (prefer existing real vision analysis from store_uploaded_evidence when available)
    stored_vision = ev_meta.get("analysis") if isinstance(ev_meta.get("analysis"), dict) else {}
    if model_evaluator is None and stored_vision.get("ok") and stored_vision.get("verdict"):
        ok_m = True
        m_res = {
            "decision": str(stored_vision.get("verdict") or "NEEDS_REVIEW").upper(),
            "reason": str(stored_vision.get("summary") or stored_vision.get("reason") or "Verified by Gemma Vision"),
            "confidence": float(stored_vision.get("confidence", 0.85) or 0.85),
            "points": 5,
        }
        mod_source = str(stored_vision.get("model") or "gemma_vision")
    else:
        ok_m, m_res, mod_source = _invoke_model_json(
            f"Validate StrictRecords {ev.get('task_type')} evidence id={ev_id} desc={ev_desc}",
            {"type": "object", "properties": {"decision": {"type": "string"}, "points": {"type": "integer"}, "reason": {"type": "string"}, "confidence": {"type": "number"}}, "required": ["decision", "reason"]},
            "proof_validation", model_evaluator=model_evaluator,
        )
    if not ok_m or m_res is None:
        with db._connect() as conn:
            conn.execute("UPDATE proof_reviews SET status = 'PENDING_VALIDATION' WHERE evidence_id = ? AND status NOT IN ('APPROVED','REJECTED')", (ev_id,))
            conn.commit()
        return {
            "success": True,
            "approval_status": "PENDING_VALIDATION",
            "points_transaction_status": "NOT_CREDITED",
            "request_id": req_id,
            "evidence_id": ev_id,
            "reply": f"AI validation model unavailable ({mod_source}). Evidence `{ev_id}` preserved as PENDING_VALIDATION; no fabricated approval or points issued.",
        }

    dec = str(m_res.get("decision") or "NEEDS_REVIEW").upper()
    if dec == "APPROVED" and float(m_res.get("confidence", 0.9)) < 0.65:
        dec = "NEEDS_REVIEW"

    if dec != "APPROVED":
        if dec == "REJECTED":
            with db._connect() as conn:
                conn.execute("UPDATE proof_reviews SET status = 'REJECTED' WHERE evidence_id = ?", (ev_id,))
                conn.commit()
        audit_id = record_privilege_audit(
            db, user_id=user_id, account_id=account_id, request_id=req_id,
            privilege_key="PROOF_VALIDATE", action_type="PROOF_VALIDATE",
            evidence_refs=[{"evidence_id": ev_id}], decision=dec, reasoning=str(m_res.get("reason") or ""),
        )
        return {
            "success": dec == "NEEDS_REVIEW",
            "approval_status": dec,
            "points_transaction_status": "NOT_CREDITED",
            "points_awarded": 0,
            "request_id": req_id,
            "audit_id": audit_id,
            "evidence_id": ev_id,
            "reply": f"Evidence `{ev_id}`: Approval = **{dec}** ({m_res.get('reason')}). Points Claim = **NOT_CREDITED**.",
        }

    if not has_privilege(db, account_id, "POINTS_CLAIM"):
        return {
            "success": True, "approval_status": "APPROVED", "points_transaction_status": "CLAIM_BLOCKED_PRIVILEGE",
            "points_awarded": 0, "request_id": req_id, "evidence_id": ev_id,
            "reply": f"Evidence `{ev_id}` APPROVED by validator, but privilege POINTS_CLAIM is disabled for Gemma.",
        }

    pts_to_claim = max(1, min(20, int(m_res.get("points") or 5)))
    # Ensure a proof_reviews row exists for uploaded evidence before atomic credit
    with db._connect() as conn:
        conn.execute(
            """
            INSERT OR IGNORE INTO proof_reviews
            (review_id, evidence_id, user_id, task_code, date, hour_slot, status, submitted_at, activity_id)
            VALUES (?, ?, ?, ?, ?, '', 'PENDING', ?, ?)
            """,
            (
                ev_sub_id if ev_sub_id.startswith("rev_") else f"rev_{ev_id}",
                ev_id,
                account_id,
                str(ev.get("task_type") or "GENERAL").upper(),
                str(ev.get("date") or _now_ist().strftime("%Y-%m-%d")),
                str(ev.get("timestamp") or _now_ist().isoformat()),
                act_id or f"ACT-{ev_id}",
            ),
        )
        conn.commit()
    from core.scoring_engine import ScoringEngine
    se = ScoringEngine(db)
    award_res = se.award_evidence_points_atomically(
        evidence_id=ev_id,
        activity_id=act_id or f"ACT-{ev_id}",
        submission_id=ev_sub_id,
        points=pts_to_claim,
        admin_id=GEMMA_ASSISTANT_IDENTITY,
        reason=str(m_res.get("reason") or f"Validated & claimed via {mod_source}"),
        date=str(ev.get("date") or _now_ist().strftime("%Y-%m-%d")),
        account_id=account_id,
        validator_result={"decision": "APPROVED", "provider": mod_source},
    )
    tx_id = str(award_res.get("tx_id") or f"pts_award_{ev_sub_id}")
    new_score = int(award_res.get("daily_score") or 0)
    audit_id = record_privilege_audit(
        db, user_id=user_id, account_id=account_id, request_id=req_id,
        privilege_key="POINTS_CLAIM", action_type="PROOF_VALIDATE_AND_CLAIM",
        evidence_refs=[{"evidence_id": ev_id, "submission_id": ev_sub_id}],
        proposed_values={"points": pts_to_claim}, decision="APPROVED",
        reasoning=str(m_res.get("reason") or "Validated cleanly"), execution_result=award_res,
        idempotency_key=f"claim_{ev_sub_id}",
    )
    return {
        "success": True,
        "approval_status": "APPROVED",
        "points_transaction_status": "ALREADY_CREDITED" if award_res.get("already_credited") else "CREDITED",
        "points_awarded": pts_to_claim,
        "daily_score": new_score,
        "transaction_id": tx_id,
        "request_id": req_id,
        "audit_id": audit_id,
        "evidence_id": ev_id,
        "reply": (
            f"Proof `{ev_id}` **APPROVED** · Points Claim **{'ALREADY_CREDITED' if award_res.get('already_credited') else 'CREDITED'}** "
            f"(+{pts_to_claim} pts, tx `{tx_id}`). Updated score: **{new_score} pts**."
        ),
    }


# ── Capability 8: Rich Points & Coins Retrieval ─────────────────────────────


def retrieve_points_and_coins(db: Any, restriction_mgr: Any, account_id: str = "user_lok") -> Dict[str, Any]:
    """Retrieves real points balance, earned/deducted ledger events, claims, lifetime Coins & Coin history."""
    from core.coins_marketplace_engine import CoinsMarketplaceEngine
    today = _now_ist().strftime("%Y-%m-%d")
    mkt = CoinsMarketplaceEngine(db)
    wallet = mkt.get_coin_wallet(account_id)
    purchases = mkt.list_purchases(account_id)

    score = 0
    if restriction_mgr is not None:
        try:
            score = int((restriction_mgr.get_points_status() or {}).get("current_score", 0) or 0)
        except Exception:
            score = 0
    if score == 0:
        dr = db.get_daily_record(today, is_dev_mode=False) if hasattr(db, "get_daily_record") else None
        if isinstance(dr, dict):
            score = int(dr.get("final_score", 0) or 0)

    earned_events: List[Dict[str, Any]] = []
    deducted_events: List[Dict[str, Any]] = []
    coin_txs: List[Dict[str, Any]] = []
    pending_claims = 0
    approved_claims = 0
    with db._connect() as conn:
        for r in conn.execute(
            "SELECT event_id, date, event_type, points, description, timestamp FROM score_events ORDER BY rowid DESC LIMIT 25"
        ).fetchall():
            d = dict(r)
            if int(d.get("points") or 0) < 0:
                deducted_events.append(d)
            else:
                earned_events.append(d)
        for r in conn.execute(
            "SELECT tx_id, tx_type, coins_delta AS amount_coins, description AS reason, created_at FROM coin_transactions WHERE account_id = ? ORDER BY created_at DESC LIMIT 10",
            (account_id,),
        ).fetchall():
            coin_txs.append(dict(r))
        pending_claims = int(
            (conn.execute("SELECT COUNT(*) FROM proof_reviews WHERE status IN ('PENDING','AI_QUEUED','AI_ANALYZING','PENDING_VALIDATION','PENDING_REVIEW','NEEDS_REVIEW')").fetchone() or [0])[0]
        )
        approved_claims = int(
            (conn.execute("SELECT COUNT(*) FROM proof_reviews WHERE status IN ('APPROVED','VERIFIED','MANUALLY_APPROVED')").fetchone() or [0])[0]
        )

    active_passes = [p for p in purchases if p.get("status") in ("ACTIVE", "PAUSED", "ACTIVATION_PENDING", "PURCHASED")]
    earned_today = sum(int(e["points"]) for e in earned_events if e.get("date") == today)
    deducted_today = sum(abs(int(e["points"])) for e in deducted_events if e.get("date") == today)

    return {
        "current_points": score,
        "earned_today": earned_today,
        "deducted_today": deducted_today,
        "lifetime_coins_available": int(wallet.get("available_coins", 0)),
        "lifetime_coins_spent": int(wallet.get("lifetime_coins_spent", 0)),
        "conversion_threshold_points": int(wallet.get("conversion_threshold_points", 150)),
        "points_to_next_coin": int(wallet.get("points_to_next_coin", 150)),
        "pending_claims": pending_claims,
        "approved_claims": approved_claims,
        "recent_earned_events": earned_events[:5],
        "recent_deducted_events": deducted_events[:5],
        "recent_coin_transactions": coin_txs[:5],
        "active_entitlements": active_passes,
    }


# ── Capability 9: Bath 1 & Bath 2 Timing Change ─────────────────────────────


def change_bath_timing(
    db: Any,
    payload: Dict[str, Any],
    *,
    account_id: str = "user_lok",
    user_id: str = "local_device_owner",
    device_id: str = "android_phone",
    request_id: str = "",
    model_evaluator: Optional[Callable[[str, str], Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    """Changes Bath 1 or Bath 2 timing preserving Bath1 < Bath2 ordering, no conflicts & reason validation."""
    req_id = request_id or f"act_req_{uuid.uuid4().hex[:12]}"
    if not has_privilege(db, account_id, "BATH_SCHEDULE_CHANGE"):
        return {"success": False, "approval_status": "DENIED", "error": "Privilege BATH_SCHEDULE_CHANGE is disabled for Gemma."}

    msg = str(payload.get("message") or "").strip()
    low = msg.lower()
    occ = int(payload.get("occurrence") or (2 if ("bath 2" in low or "bath2" in low or "second bath" in low) else 1))
    times = _extract_times_from_text(msg)
    prop_hm = str(payload.get("proposed_time") or payload.get("new_time") or "").strip() or (times[0] if times else "")
    if not prop_hm and any(token in low for token in ("now", "right now", "currently", "ippo", "ippove", "இப்போ")):
        prop_hm = _now_ist().strftime("%H:%M")
    reason = str(payload.get("reason") or payload.get("explanation") or msg).strip()
    date_str = str(payload.get("date") or "").strip() or _extract_date_from_text(msg) or _now_ist().strftime("%Y-%m-%d")

    if not prop_hm:
        return {"success": True, "approval_status": "NEEDS_CLARIFICATION", "request_id": req_id, "reply": f"What time would you like to move Bath {occ} to (e.g., 6:30 AM or 8:00 PM)?"}

    with db._connect() as conn:
        bath_rows = [
            dict(r)
            for r in conn.execute(
                "SELECT * FROM scheduled_activities WHERE date = ? AND account_id = ? AND type = 'BATH' ORDER BY scheduled_time ASC",
                (date_str, account_id),
            ).fetchall()
        ]
        other_rows = [
            dict(r)
            for r in conn.execute(
                "SELECT activity_id, type, title, window_start, window_end, status FROM scheduled_activities WHERE date = ? AND account_id = ? AND type NOT IN ('HOURLY','BATH') AND status IN ('SCHEDULED','UPCOMING','NOTIFIED','OPEN','CONFIRMED')",
                (date_str, account_id),
            ).fetchall()
        ]

    if not bath_rows:
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "reply": f"No Bath schedule slots found for {date_str}."}
    if occ == 2 and len(bath_rows) < 2:
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "reply": f"Bath 2 is not enabled/scheduled for {date_str}."}

    target_row = bath_rows[occ - 1]
    if str(target_row.get("status") or "").upper() in ("MISSED", "CLOSED", "COMPLETED", "VERIFIED"):
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "reply": f"Bath {occ} is already {target_row.get('status')} and cannot be rescheduled."}

    prop_start = datetime.fromisoformat(f"{date_str}T{prop_hm}:00+05:30")
    prop_end = prop_start + timedelta(minutes=30)

    # Check Bath 1 < Bath 2 strict ordering
    if occ == 1 and len(bath_rows) >= 2:
        b2_start = datetime.fromisoformat(str(bath_rows[1]["window_start"]).replace("Z", "+00:00"))
        if b2_start.tzinfo is None:
            b2_start = b2_start.replace(tzinfo=IST)
        if prop_end > b2_start:
            return {
                "success": False, "approval_status": "DENIED", "request_id": req_id,
                "reply": f"Order constraint: Bath 1 ({prop_start.strftime('%H:%M')}–{prop_end.strftime('%H:%M')}) must precede Bath 2 ({b2_start.astimezone(IST).strftime('%H:%M')}).",
            }
    if occ == 2:
        b1_end = datetime.fromisoformat(str(bath_rows[0]["window_end"]).replace("Z", "+00:00"))
        if b1_end.tzinfo is None:
            b1_end = b1_end.replace(tzinfo=IST)
        if prop_start < b1_end:
            return {
                "success": False, "approval_status": "DENIED", "request_id": req_id,
                "reply": f"Order constraint: Bath 2 ({prop_start.strftime('%H:%M')}) must start after Bath 1 ends ({b1_end.astimezone(IST).strftime('%H:%M')}).",
            }

    # Check conflicts with non-hourly/non-bath activities
    for act in other_rows:
        try:
            a_st = datetime.fromisoformat(str(act["window_start"]).replace("Z", "+00:00"))
            a_en = datetime.fromisoformat(str(act["window_end"]).replace("Z", "+00:00"))
            if a_st.tzinfo is None:
                a_st = a_st.replace(tzinfo=IST)
            if a_en.tzinfo is None:
                a_en = a_en.replace(tzinfo=IST)
            if prop_start < a_en and prop_end > a_st:
                return {
                    "success": False, "approval_status": "DENIED", "request_id": req_id,
                    "reply": f"Schedule conflict: proposed Bath {occ} ({prop_hm}) overlaps with {act.get('title') or act.get('type')}.",
                }
        except Exception:
            pass

    # If within active bath window (or explicit reason review required), validate reason via Gemma
    orig_st = datetime.fromisoformat(str(target_row["window_start"]).replace("Z", "+00:00"))
    orig_en = datetime.fromisoformat(str(target_row["window_end"]).replace("Z", "+00:00"))
    if orig_st.tzinfo is None:
        orig_st = orig_st.replace(tzinfo=IST)
    if orig_en.tzinfo is None:
        orig_en = orig_en.replace(tzinfo=IST)
    in_active_window = orig_st <= _now_ist() < orig_en
    if in_active_window and len(reason.strip()) < 10:
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "reply": "During an active Bath window, a clear valid reason is required to reschedule."}

    ok_m, m_res, _ = _invoke_model_json(
        f"Validate StrictRecords Bath {occ} reschedule to {prop_hm} on {date_str}. In active window={in_active_window}. User reason: {reason}. Reject trivial excuses or false activity evasion.",
        {"type": "object", "properties": {"approved": {"type": "boolean"}, "reason": {"type": "string"}}, "required": ["approved", "reason"]},
        "bath_reschedule_policy", model_evaluator=model_evaluator,
    )
    if not ok_m or m_res is None:
        return {
            "success": True, "approval_status": "PENDING_REVIEW", "request_id": req_id,
            "reply": f"AI reason validator is unavailable; Bath {occ} timing remains unchanged ({orig_st.strftime('%H:%M')}) with request saved as PENDING_REVIEW.",
        }
    if not bool(m_res.get("approved")):
        rej = str(m_res.get("reason") or "Reason did not meet Bath reschedule policy.")
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "reply": f"Bath {occ} timing kept at {orig_st.strftime('%H:%M')}: {rej}"}

    # Apply change atomically & preserve no-proof bath exemption
    act_id = str(target_row["activity_id"])
    with db._connect() as conn:
        details = json.loads(target_row.get("details_json") or "{}")
        details.update({"bath_start_ms": int(prop_start.timestamp() * 1000), "bath_end_ms": int(prop_end.timestamp() * 1000), "gemma_rescheduled": True, "reschedule_reason": reason})
        conn.execute(
            "UPDATE scheduled_activities SET scheduled_time = ?, window_start = ?, window_end = ?, details_json = ?, schedule_version = COALESCE(schedule_version, 1) + 1 WHERE activity_id = ?",
            (prop_start.isoformat(), prop_start.isoformat(), prop_end.isoformat(), json.dumps(details), act_id),
        )
        conn.commit()
    new_ver = _bump_and_sync_schedule(
        db, schedule_date=date_str, account_id=account_id, device_id=device_id,
        reason=f"Gemma Bath {occ} timing change: {reason}",
        changes_summary={"original": {"bath_time": orig_st.strftime("%H:%M")}, "updated": {"bath_time": prop_hm}},
    )
    reply = f"Bath {occ} moved to **{prop_hm}** on {date_str} (Schedule v{new_ver}). Bath1 < Bath2 ordering and no-proof exemption preserved."
    audit_id = record_privilege_audit(
        db, user_id=user_id, account_id=account_id, request_id=req_id,
        privilege_key="BATH_SCHEDULE_CHANGE", action_type="BATH_SCHEDULE_CHANGE",
        original_values={"activity_id": act_id, "start": orig_st.isoformat()},
        proposed_values={"start": prop_start.isoformat(), "end": prop_end.isoformat(), "reason": reason},
        decision="APPROVED", reasoning=reply, execution_result={"schedule_version": new_ver},
    )
    return {
        "success": True, "approval_status": "ACTIVATED", "request_id": req_id, "audit_id": audit_id,
        "schedule_version": new_ver, "new_start": prop_start.isoformat(), "new_end": prop_end.isoformat(), "reply": reply,
    }


# ── Capability 10: Instant Daily Schedule Change with Reason ────────────────


def adjust_or_change_daily_schedule(
    db: Any,
    payload: Dict[str, Any],
    *,
    account_id: str = "user_lok",
    user_id: str = "local_device_owner",
    device_id: str = "android_phone",
    request_id: str = "",
    model_evaluator: Optional[Callable[[str, str], Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    """Applies reason-validated daily schedule updates without altering missed/completed records."""
    req_id = request_id or f"act_req_{uuid.uuid4().hex[:12]}"
    if not has_privilege(db, account_id, "DAILY_SCHEDULE_CHANGE"):
        return {"success": False, "approval_status": "DENIED", "error": "Privilege DAILY_SCHEDULE_CHANGE is disabled."}

    msg = str(payload.get("message") or "").strip()
    low = msg.lower()
    date_str = str(payload.get("date") or "").strip() or _extract_date_from_text(msg) or _now_ist().strftime("%Y-%m-%d")
    times = _extract_times_from_text(msg)
    prop_hm = str(payload.get("proposed_time") or "").strip() or (times[0] if times else "")
    reason = str(payload.get("reason") or msg).strip()

    target_type = "STUDY" if "study" in low else ("GYM" if any(k in low for k in ("workout", "gym")) else "")
    if not target_type and "schedule" in low:
        target_type = "ANY"

    with db._connect() as conn:
        rows = [
            dict(r)
            for r in conn.execute(
                "SELECT * FROM scheduled_activities WHERE date = ? AND account_id = ? ORDER BY scheduled_time ASC",
                (date_str, account_id),
            ).fetchall()
        ]
    candidates = [
        r for r in rows
        if (target_type == "ANY" or target_type in str(r.get("type") or "").upper() or target_type.lower() in str(r.get("title") or "").lower())
        and str(r.get("type") or "").upper() != "HOURLY"
    ]
    if not candidates and rows:
        candidates = [r for r in rows if str(r.get("type") or "").upper() not in ("HOURLY", "WAKE_UP")]
    if not candidates:
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "reply": f"No matching modifiable schedule slot found on {date_str}."}

    target_row = candidates[0]
    st = str(target_row.get("status") or "").upper()
    if st in ("MISSED", "CLOSED", "REJECTED_LATE", "VERIFIED", "COMPLETED"):
        return {
            "success": False, "approval_status": "DENIED", "request_id": req_id,
            "reply": f"Cannot reschedule {target_row.get('title') or target_row.get('type')}: status is already {st}. Schedule changes cannot erase missed proofs or earned points.",
        }

    ok_m, m_res, _ = _invoke_model_json(
        f"Evaluate daily schedule change for '{target_row.get('title') or target_row.get('type')}' on {date_str} to {prop_hm or 'next available'}. Reason: {reason}. Reject evading deadlines/missed proofs.",
        {"type": "object", "properties": {"approved": {"type": "boolean"}, "reason": {"type": "string"}}, "required": ["approved", "reason"]},
        "daily_schedule_change_policy", model_evaluator=model_evaluator,
    )
    if not ok_m or m_res is None:
        return {"success": True, "approval_status": "PENDING_REVIEW", "request_id": req_id, "reply": "Model unavailable; original schedule retained safely in PENDING_REVIEW."}
    if not bool(m_res.get("approved")):
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "reply": f"Schedule change denied: {m_res.get('reason')}"}

    old_st = datetime.fromisoformat(str(target_row["window_start"]).replace("Z", "+00:00"))
    old_en = datetime.fromisoformat(str(target_row["window_end"]).replace("Z", "+00:00"))
    dur = max(timedelta(minutes=30), old_en - old_st)
    new_st = datetime.fromisoformat(f"{date_str}T{prop_hm}:00+05:30") if prop_hm else (old_st + timedelta(hours=1))
    new_en = new_st + dur
    act_id = str(target_row["activity_id"])

    with db._connect() as conn:
        details = json.loads(target_row.get("details_json") or "{}")
        details.update({"gemma_adjusted": True, "adjustment_reason": reason})
        conn.execute(
            "UPDATE scheduled_activities SET scheduled_time = ?, window_start = ?, window_end = ?, details_json = ?, schedule_version = COALESCE(schedule_version, 1) + 1 WHERE activity_id = ?",
            (new_st.isoformat(), new_st.isoformat(), new_en.isoformat(), json.dumps(details), act_id),
        )
        conn.commit()
    new_ver = _bump_and_sync_schedule(
        db, schedule_date=date_str, account_id=account_id, device_id=device_id,
        reason=f"Daily schedule change: {reason}",
        changes_summary={"original": {"activity_id": act_id, "start": old_st.isoformat()}, "updated": {"activity_id": act_id, "start": new_st.isoformat()}},
    )
    reply = f"Updated `{target_row.get('title') or target_row.get('type')}` on {date_str} to **{new_st.strftime('%H:%M')}–{new_en.strftime('%H:%M')}** (Schedule v{new_ver}). Unrelated slots and earned points preserved."
    audit_id = record_privilege_audit(
        db, user_id=user_id, account_id=account_id, request_id=req_id,
        privilege_key="DAILY_SCHEDULE_CHANGE", action_type="DAILY_SCHEDULE_CHANGE",
        original_values={"activity_id": act_id, "start": old_st.isoformat()},
        proposed_values={"start": new_st.isoformat(), "end": new_en.isoformat(), "reason": reason},
        decision="APPROVED", reasoning=reply, execution_result={"schedule_version": new_ver},
    )
    return {
        "success": True, "approval_status": "ACTIVATED", "request_id": req_id, "audit_id": audit_id,
        "activity_id": act_id, "schedule_version": new_ver, "new_start": new_st.isoformat(), "reply": reply,
    }


def _parse_schedule_date_arg(raw_date: Any, message: str = "") -> str:
    txt = str(raw_date or "").strip()
    low_txt = txt.lower()
    now_dt = _now_ist()
    if low_txt in ("today", ""):
        extracted = _extract_date_from_text(message, now_dt=now_dt) if message else None
        return extracted or now_dt.strftime("%Y-%m-%d")
    if low_txt == "tomorrow":
        return (now_dt + timedelta(days=1)).strftime("%Y-%m-%d")
    if _ISO_DATE_RE.search(txt):
        return _ISO_DATE_RE.search(txt).group(1)  # type: ignore[union-attr]
    return (_extract_date_from_text(message, now_dt=now_dt) or now_dt.strftime("%Y-%m-%d"))


def _hhmm_from_iso(iso_val: Any) -> str:
    s = str(iso_val or "").strip()
    if not s:
        return ""
    try:
        dt = datetime.fromisoformat(s.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=IST)
        else:
            dt = dt.astimezone(IST)
        return dt.strftime("%H:%M")
    except Exception:
        m = re.search(r"([01]\d|2[0-3]):([0-5]\d)", s)
        return m.group(0) if m else s[:5]


def get_schedule_overview(
    db: Any,
    payload: Dict[str, Any],
    *,
    account_id: str = "user_lok",
) -> Dict[str, Any]:
    """Retrieves authoritative today's/tomorrow's schedule slots and checks optional time conflicts."""
    if db is None:
        return {"success": False, "error": "Backend database unavailable."}

    req_date_raw = str(payload.get("date") or "").strip().lower()
    msg = str(payload.get("message") or "").lower()
    now_dt = _now_ist()
    today_str = now_dt.strftime("%Y-%m-%d")
    tomorrow_str = (now_dt + timedelta(days=1)).strftime("%Y-%m-%d")

    dates: List[str]
    if req_date_raw == "both" or ("today" in msg and "tomorrow" in msg):
        dates = [today_str, tomorrow_str]
    elif req_date_raw == "tomorrow" or ("tomorrow" in msg and "today" not in msg):
        dates = [tomorrow_str]
    elif req_date_raw and _ISO_DATE_RE.search(req_date_raw):
        dates = [_ISO_DATE_RE.search(req_date_raw).group(1)]  # type: ignore[union-attr]
    else:
        dates = [today_str]

    prop_start_hm = str(payload.get("proposed_start") or "").strip()
    prop_end_hm = str(payload.get("proposed_end") or "").strip()
    schedules: Dict[str, List[Dict[str, Any]]] = {}
    conflicts: List[Dict[str, Any]] = []

    with db._connect() as conn:
        for d in dates:
            rows = conn.execute(
                """
                SELECT activity_id, type, title, date, scheduled_time, window_start, window_end,
                       status, attendance_status, points, schedule_version, details_json
                FROM scheduled_activities
                WHERE date = ? AND account_id = ?
                ORDER BY scheduled_time ASC
                """,
                (d, account_id),
            ).fetchall()
            items: List[Dict[str, Any]] = []
            for r in rows:
                rd = dict(r)
                st_hm = _hhmm_from_iso(rd.get("window_start") or rd.get("scheduled_time"))
                en_hm = _hhmm_from_iso(rd.get("window_end") or rd.get("scheduled_time"))
                item = {
                    "activity_id": str(rd.get("activity_id") or ""),
                    "type": str(rd.get("type") or ""),
                    "title": str(rd.get("title") or rd.get("type") or ""),
                    "date": d,
                    "start_hhmm": st_hm,
                    "end_hhmm": en_hm,
                    "time_window": f"{st_hm}-{en_hm}" if st_hm and en_hm else st_hm,
                    "status": str(rd.get("status") or "SCHEDULED"),
                    "attendance_status": str(rd.get("attendance_status") or ""),
                    "points": int(rd.get("points") or 0),
                    "schedule_version": int(rd.get("schedule_version") or 1),
                }
                items.append(item)
                if prop_start_hm and st_hm and en_hm and str(rd.get("status") or "").upper() != "CANCELLED":
                    p_end = prop_end_hm or prop_start_hm
                    if prop_start_hm < en_hm and p_end > st_hm:
                        conflicts.append(item)
            schedules[d] = items

    total_slots = sum(len(v) for v in schedules.values())
    parts: List[str] = []
    for d, items in schedules.items():
        if not items:
            parts.append(f"{d}: No scheduled slots found.")
        else:
            preview = ", ".join(f"{x['start_hhmm']} {x['title']} ({x['status']})" for x in items[:6])
            more = f" (+{len(items) - 6} more)" if len(items) > 6 else ""
            parts.append(f"{d} ({len(items)} slots): {preview}{more}")
    if prop_start_hm:
        if conflicts:
            parts.append(f"Conflicts with {prop_start_hm}: " + ", ".join(f"{c['title']} ({c['time_window']})" for c in conflicts))
        else:
            parts.append(f"No conflicts found around {prop_start_hm}.")

    return {
        "success": True,
        "approval_status": "INFO_ONLY",
        "dates": dates,
        "schedules": schedules,
        "total_slots": total_slots,
        "conflicts": conflicts,
        "has_conflicts": len(conflicts) > 0,
        "reply": " | ".join(parts),
    }


def _resolve_target_hour_for_travel(payload: Dict[str, Any], message: str, now_dt: datetime) -> Tuple[Optional[int], bool]:
    """Returns (target_hour_0_23, is_current_hour_implied)."""
    explicit_hour = payload.get("hour")
    if explicit_hour is not None and str(explicit_hour).strip() != "":
        raw_h = str(explicit_hour).strip()
        if ":" in raw_h:
            times = _extract_times_from_text(raw_h)
            if times:
                return int(times[0].split(":")[0]), False
        try:
            h_int = int(raw_h)
            if 0 <= h_int <= 23:
                return h_int, False
        except Exception:
            pass

    prop_time = str(payload.get("proposed_time") or payload.get("slot_time") or "").strip()
    if prop_time:
        times = _extract_times_from_text(prop_time)
        if times:
            return int(times[0].split(":")[0]), False

    low = (message or "").lower()
    if any(p in low for p in ("this hour", "current hour", "right now", "now", "going for travel", "travel now")):
        return now_dt.hour, True

    times = _extract_times_from_text(message)
    if times:
        return int(times[0].split(":")[0]), False

    # Check bare "at 4" / "4pm" / "16"
    m_bare = re.search(r"\b(\d{1,2})\s*(?::\d{2})?\s*(?:slot|hr|hour)?\b", low)
    if "travel" in low and m_bare and any(k in low for k in ("this hour", "current")):
        return now_dt.hour, True

    # Default to current hour only when explicitly asking to mark ongoing travel without ambiguity
    if any(k in low for k in ("going for travel", "on travel", "travelling now", "traveling now", "mark it as travel", "mark as travel")):
        return now_dt.hour, True

    return None, False


def mark_hourly_slot_as_travel(
    db: Any,
    payload: Dict[str, Any],
    *,
    account_id: str = "user_lok",
    user_id: str = "local_device_owner",
    device_id: str = "android_phone",
    request_id: str = "",
    model_evaluator: Optional[Callable[[str, str], Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    """Marks a current or upcoming hourly slot as Travel (EXCUSED) atomically in backend SQLite."""
    ensure_privilege_tables(db)
    req_id = request_id or f"act_req_{uuid.uuid4().hex[:12]}"
    if not (has_privilege(db, account_id, "TRAVEL_SLOT_CHANGE") or has_privilege(db, account_id, "DAILY_SCHEDULE_CHANGE")):
        return {
            "success": False,
            "approval_status": "DENIED",
            "policy_result": "PRIVILEGE_DISABLED",
            "request_id": req_id,
            "error": "Privilege TRAVEL_SLOT_CHANGE is disabled.",
            "reply": "Travel slot management is disabled in Gemma privilege settings.",
        }

    now_dt = _now_ist()
    msg = str(payload.get("message") or "").strip()
    date_str = _parse_schedule_date_arg(payload.get("date"), message=msg)
    target_hour, implied_current = _resolve_target_hour_for_travel(payload, msg, now_dt)
    if target_hour is None:
        return {
            "success": False,
            "approval_status": "NEEDS_CLARIFICATION",
            "policy_result": "NEEDS_CLARIFICATION",
            "needs_clarification": True,
            "request_id": req_id,
            "reply": f"Which hourly slot on {date_str} would you like to mark as Travel (for example, 'this hour' or '4:00 PM')?",
        }

    slot_start = datetime.fromisoformat(f"{date_str}T{target_hour:02d}:00:00+05:30")
    slot_end = slot_start + timedelta(hours=1)
    hour_prefix = f"{date_str}T{target_hour:02d}:"
    next_hr = (target_hour + 1) % 24
    time_window_label = f"{target_hour:02d}:00–{next_hr:02d}:00"
    title_window_needle = f"{target_hour:02d}:00-{next_hr:02d}:00"
    reason = str(payload.get("reason") or msg or f"Marked {time_window_label} slot as Travel").strip()

    if date_str == now_dt.strftime("%Y-%m-%d") and slot_end <= now_dt:
        reply = f"Blocked by policy: {time_window_label} on {date_str} has already ended. Past slots cannot be converted to Travel."
        return {
            "success": False,
            "approval_status": "DENIED",
            "policy_result": "BLOCKED_PAST_SLOT",
            "request_id": req_id,
            "date": date_str,
            "time_window": time_window_label,
            "error": reply,
            "reply": reply,
        }

    if model_evaluator is not None:
        ok_m, m_res, _ = _invoke_model_json(
            f"Evaluate Travel slot request for {time_window_label} on {date_str}. Reason: {reason}. Reject evading missed/failed proofs.",
            {"type": "object", "properties": {"approved": {"type": "boolean"}, "reason": {"type": "string"}}, "required": ["approved", "reason"]},
            "travel_slot_policy",
            model_evaluator=model_evaluator,
        )
        if not ok_m or m_res is None:
            return {
                "success": False,
                "approval_status": "PENDING_REVIEW",
                "policy_result": "MODEL_UNAVAILABLE",
                "request_id": req_id,
                "reply": f"Policy evaluator unavailable; {time_window_label} retained unchanged.",
            }
        if not bool(m_res.get("approved")):
            rej = str(m_res.get("reason") or "Travel slot change denied by policy.")
            return {"success": False, "approval_status": "DENIED", "policy_result": "DENIED", "request_id": req_id, "error": rej, "reply": rej}

    with db._connect() as conn:
        rows = [
            dict(r)
            for r in conn.execute(
                "SELECT * FROM scheduled_activities WHERE date = ? AND account_id = ? ORDER BY scheduled_time ASC",
                (date_str, account_id),
            ).fetchall()
        ]
        # Match the actual [target_hour, target_hour+1) slot accurately:
        # StrictRecords names e.g. 09:00-10:00 as ACT-...-1000-HOURLY with window_start 09:50 & scheduled_time 10:00!
        def _matches_hour_slot(r: Dict[str, Any]) -> bool:
            if str(r.get("type") or "").upper() != "HOURLY":
                return False
            title_s = str(r.get("title") or "")
            if title_window_needle in title_s or time_window_label in title_s:
                return True
            if str(r.get("window_start") or "").startswith(hour_prefix):
                return True
            det_h = ""
            try:
                det_h = str((json.loads(r.get("details_json") or "{}")).get("hour_slot") or "")
            except Exception:
                pass
            if det_h.startswith(f"{target_hour:02d}:"):
                return True
            # Fallback only if synthetic row doesn't encode another hour range in title
            sched_s = str(r.get("scheduled_time") or "")
            if sched_s.startswith(hour_prefix) and not re.search(r"\b\d{2}:00-\d{2}:00\b", title_s):
                return True
            return False

        hourly_matches = [r for r in rows if _matches_hour_slot(r)]

        if not hourly_matches:
            # Materialize/insert an authoritative HOURLY Travel-excused slot row so the slot exists cleanly in DB
            act_id = f"hourly_{date_str}_{account_id}_{target_hour:02d}"
            sched_rec = db.get_latest_routine_schedule(date_str, account_id) if hasattr(db, "get_latest_routine_schedule") else None
            sched_id = str((sched_rec or {}).get("schedule_id") or f"SCHED-{date_str.replace('-', '')}")
            cur_ver = int((sched_rec or {}).get("schedule_version") or 1)
            details = {
                "hour_slot": f"{target_hour:02d}:00",
                "travel_slot": True,
                "excused_reason": reason,
                "destination_place_id": str(payload.get("destination_place_id") or payload.get("verified_place_id") or ""),
                "destination_name": str(payload.get("destination_name") or payload.get("destination") or ""),
                "origin_place_id": str(payload.get("origin_place_id") or ""),
                "origin_name": str(payload.get("origin_name") or payload.get("origin") or ""),
                "travel_marked_by": GEMMA_ASSISTANT_IDENTITY,
                "marked_at": now_dt.isoformat(),
                "implied_current_hour": implied_current,
            }
            conn.execute(
                """
                INSERT OR REPLACE INTO scheduled_activities (
                    activity_id, account_id, type, title, date, scheduled_time,
                    window_start, window_end, window_duration_minutes,
                    notification_time, closing_warning_time,
                    status, submitted_at, points, penalty_points,
                    proof_requirements, validation_rule, is_enabled, required_by_admin,
                    schedule_id, schedule_version, attendance_status, validation_status,
                    description, details_json
                ) VALUES (?, ?, 'HOURLY', 'Travel (Excused)', ?, ?, ?, ?, 60, ?, ?, 'EXCUSED', NULL, 0, 0,
                          'NONE', 'STANDARD', 1, 0, ?, ?, 'EXCUSED', 'NOT_REQUIRED', ?, ?)
                """,
                (
                    act_id, account_id, date_str, slot_start.isoformat(),
                    slot_start.isoformat(), slot_end.isoformat(),
                    slot_start.isoformat(), slot_end.isoformat(),
                    sched_id, cur_ver, f"Travel slot: {reason}", json.dumps(details),
                ),
            )
            old_status = "UNSCHEDULED"
        else:
            target_row = hourly_matches[0]
            act_id = str(target_row["activity_id"])
            old_status = str(target_row.get("status") or "SCHEDULED").upper()
            if old_status in ("MISSED", "CLOSED", "VERIFIED", "COMPLETED", "REJECTED", "REJECTED_LATE"):
                reply = (
                    f"Blocked by policy: {time_window_label} on {date_str} already has terminal status `{old_status}`. "
                    "Completed, verified, missed, or rejected checkpoints cannot be converted into Travel."
                )
                return {
                    "success": False,
                    "approval_status": "DENIED",
                    "policy_result": "BLOCKED_TERMINAL_SLOT",
                    "request_id": req_id,
                    "activity_id": act_id,
                    "date": date_str,
                    "time_window": time_window_label,
                    "error": reply,
                    "reply": reply,
                }
            details = json.loads(target_row.get("details_json") or "{}")
            already_travel = old_status == "EXCUSED" and bool(details.get("travel_slot"))
            if already_travel:
                return {
                    "success": True,
                    "approval_status": "ACTIVATED",
                    "policy_result": "APPROVED",
                    "already_marked": True,
                    "request_id": req_id,
                    "activity_id": act_id,
                    "date": date_str,
                    "time_window": time_window_label,
                    "schedule_version": int(target_row.get("schedule_version") or 1),
                    "windows_sync_status": "QUEUED",
                    "reply": f"{time_window_label} on {date_str} is already marked as Travel (Excused).",
                }
            details.update({
                "travel_slot": True,
                "excused_reason": reason,
                "destination_place_id": str(payload.get("destination_place_id") or payload.get("verified_place_id") or details.get("destination_place_id") or ""),
                "destination_name": str(payload.get("destination_name") or payload.get("destination") or details.get("destination_name") or ""),
                "origin_place_id": str(payload.get("origin_place_id") or details.get("origin_place_id") or ""),
                "origin_name": str(payload.get("origin_name") or payload.get("origin") or details.get("origin_name") or ""),
                "previous_status": old_status,
                "previous_title": str(target_row.get("title") or ""),
                "travel_marked_by": GEMMA_ASSISTANT_IDENTITY,
                "marked_at": now_dt.isoformat(),
                "implied_current_hour": implied_current,
            })
            conn.execute(
                """
                UPDATE scheduled_activities
                SET status = 'EXCUSED',
                    attendance_status = 'EXCUSED',
                    title = 'Travel (Excused)',
                    points = 0,
                    penalty_points = 0,
                    proof_requirements = 'NONE',
                    validation_status = 'NOT_REQUIRED',
                    description = ?,
                    details_json = ?,
                    schedule_version = COALESCE(schedule_version, 1) + 1
                WHERE activity_id = ?
                """,
                (f"Travel slot: {reason}", json.dumps(details), act_id),
            )

        # Keep hourly_records & scheduled_tasks synchronized when present
        try:
            conn.execute(
                "UPDATE hourly_records SET status = 'EXCUSED' WHERE date = ? AND (hour_slot = ? OR checkpoint_time = ?) AND status IN ('UPCOMING', 'PENDING', 'BLOCKED_WAKEUP', 'OPEN', 'IN_WINDOW')",
                (date_str, f"{target_hour:02d}:00", f"{target_hour:02d}:00"),
            )
            conn.execute(
                "UPDATE scheduled_tasks SET state = 'EXCUSED' WHERE date = ? AND task_code IN (?, ?) AND state IN ('UPCOMING', 'READY', 'PENDING', 'BLOCKED')",
                (date_str, f"HOURLY_{target_hour:02d}", f"HOURLY_{target_hour:02d}_00"),
            )
        except Exception:
            pass
        conn.commit()

        verified_row = conn.execute(
            "SELECT activity_id, title, status, attendance_status, schedule_version FROM scheduled_activities WHERE activity_id = ?",
            (act_id,),
        ).fetchone()
        if not verified_row or str(verified_row["status"]).upper() != "EXCUSED":
            return {
                "success": False,
                "approval_status": "DENIED",
                "policy_result": "DB_VERIFICATION_FAILED",
                "request_id": req_id,
                "error": "Travel slot update failed post-commit database verification.",
                "reply": "Backend database verification failed; Travel slot was not confirmed.",
            }

    # Persist an approved exception interval in routine_schedules so TimeWindowEngine preserves EXCUSED status
    new_ver = _bump_and_sync_schedule(
        db,
        schedule_date=date_str,
        account_id=account_id,
        device_id=device_id,
        reason=f"Travel slot marked ({time_window_label}): {reason}",
        changes_summary={
            "action": "APPROVED_SCHEDULE_CHANGE",
            "authorized_by": GEMMA_ASSISTANT_IDENTITY,
            "original": {"activity_id": act_id, "time_window": time_window_label, "status": old_status},
            "updated": {"activity_id": act_id, "time_window": time_window_label, "status": "EXCUSED", "title": "Travel (Excused)"},
        },
    )
    audit_id = record_privilege_audit(
        db,
        user_id=user_id,
        account_id=account_id,
        request_id=req_id,
        privilege_key="TRAVEL_SLOT_CHANGE",
        action_type="TRAVEL_SLOT_CHANGE",
        original_values={"activity_id": act_id, "date": date_str, "time_window": time_window_label, "status": old_status},
        proposed_values={"status": "EXCUSED", "title": "Travel (Excused)", "reason": reason},
        decision="APPROVED",
        reasoning=f"Marked {time_window_label} on {date_str} as Travel.",
        execution_result={"schedule_version": new_ver, "windows_sync_status": "QUEUED"},
    )
    reply = (
        f"Approved and saved: **{time_window_label}** on {date_str} is now marked as **Travel (Excused)** "
        f"(Schedule v{new_ver}, Audit `{audit_id}`). Hourly proof requirement is excused for this slot; Windows sync is queued."
    )
    return {
        "success": True,
        "approval_status": "ACTIVATED",
        "policy_result": "APPROVED",
        "request_id": req_id,
        "audit_id": audit_id,
        "transaction_id": audit_id,
        "activity_id": act_id,
        "date": date_str,
        "hour": target_hour,
        "time_window": time_window_label,
        "schedule_version": new_ver,
        "windows_sync_status": "QUEUED",
        "reply": reply,
    }


# ── Capability 12: Reason-Based Social Media Temporary Unlock ───────────────


_REASON_EVAL_SCHEMA: Dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "properties": {
        "decision": {"type": "string", "enum": ["APPROVE", "REJECT", "NEEDS_REVIEW"]},
        "approved_minutes": {"type": "integer"},
        "reason": {"type": "string"},
        "confidence": {"type": "number"},
    },
    "required": ["decision", "approved_minutes", "reason", "confidence"],
}


def get_daily_exception_usage(
    db: Any,
    account_id: str,
    category: str,
    date_ist: Optional[str] = None,
) -> Dict[str, Any]:
    """Counts consumed daily emergency exceptions per category (APPROVED, EXPIRED, REVOKED all count)."""
    ensure_privilege_tables(db)
    day = date_ist or _now_ist().strftime("%Y-%m-%d")
    cat = (category or "SOCIAL_EXCEPTION").strip().upper()
    cfg = get_privilege_config(db, account_id)
    daily_limit = int((cfg.get("exception_daily_limits") or {}).get(cat, DEFAULT_DAILY_EXCEPTION_LIMIT))
    used = 0
    rows_out: List[Dict[str, Any]] = []
    if db is not None:
        with db._connect() as conn:
            rows = conn.execute(
                """
                SELECT * FROM gemma_exception_daily_usage
                WHERE account_id = ? AND date_ist = ? AND category = ?
                  AND status IN ('APPROVED', 'EXPIRED', 'REVOKED')
                ORDER BY created_at_ms DESC
                """,
                (account_id, day, cat),
            ).fetchall()
            rows_out = [dict(r) for r in rows]
            used = len(rows_out)
    return {
        "date_ist": day,
        "category": cat,
        "used_count": used,
        "daily_limit": daily_limit,
        "remaining_count": max(0, daily_limit - used),
        "entries": rows_out,
    }


def admin_rollback_exception_usage(
    db: Any,
    request_id: str,
    admin_id: str,
    reason: str = "Admin-approved exception quota rollback",
    auth_handler: Any = None,
    admin_context: Optional[Dict[str, Any]] = None,
) -> Dict[str, Any]:
    """Explicit admin-approved rollback freeing a consumed daily exception slot."""
    from core.admin_auth_guard import enforce_admin_context_or_raise

    ensure_privilege_tables(db)
    if auth_handler is not None or admin_context is not None:
        principal = enforce_admin_context_or_raise(
            handler=auth_handler,
            admin_context=admin_context,
            db=db,
            action_name="GEMMA_EXCEPTION_ROLLBACK",
        )
        admin_id = str(principal.get("email") or principal.get("uid") or admin_id)
    if not admin_id or admin_id.lower() in ("system", "gemma", "auto"):
        return {"success": False, "error": "Explicit authenticated human admin identity is required."}
    with db._connect() as conn:
        cur = conn.execute(
            """
            UPDATE gemma_exception_daily_usage
            SET status = 'ADMIN_ROLLED_BACK', rolled_back_by = ?, rollback_reason = ?
            WHERE request_id = ?
            """,
            (admin_id, reason, request_id),
        )
        conn.commit()
    try:
        db.record_admin_audit(
            admin_user=admin_id,
            action_type="GEMMA_EXCEPTION_ROLLBACK",
            field_changed=request_id,
            old_value="CONSUMED",
            new_value=reason,
            device_id="standalone_admin_console",
        )
    except Exception:
        pass
    return {"success": cur.rowcount > 0, "request_id": request_id, "rolled_back": int(cur.rowcount or 0)}


def revoke_temporary_permission(
    db: Any,
    request_id: str,
    *,
    reason: str = "Revoked manually",
) -> Dict[str, Any]:
    """Revokes an active unlock immediately while keeping its daily quota usage consumed."""
    ensure_privilege_tables(db)
    now_ms = _now_ms()
    with db._connect() as conn:
        conn.execute(
            """
            UPDATE gemini_assistant_requests
            SET approval_status = 'REVOKED', decision_reason = ?, updated_at_ms = ?
            WHERE request_id = ? AND approval_status = 'APPROVED'
            """,
            (reason, now_ms, request_id),
        )
        cur = conn.execute(
            """
            UPDATE gemma_exception_daily_usage
            SET status = 'REVOKED'
            WHERE request_id = ? AND status IN ('APPROVED', 'EXPIRED')
            """,
            (request_id,),
        )
        conn.commit()
    return {"success": True, "request_id": request_id, "quota_still_consumed": True, "rows": int(cur.rowcount or 0)}


def evaluate_and_apply_temp_social_unlock(
    db: Any,
    restriction_mgr: Any,
    payload: Dict[str, Any],
    *,
    account_id: str = "user_lok",
    user_id: str = "local_device_owner",
    device_id: str = "android_phone",
    session_id: str = "",
    request_id: str = "",
    target_app: str = "",
    duration_minutes: Optional[int] = None,
    model_evaluator: Optional[Callable[[str, str], Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    """Reason-validated temporary unlock privilege (< 20 min, max 2/day per Social vs Music category)."""
    req_id = request_id or f"act_req_{uuid.uuid4().hex[:12]}"
    cfg = get_privilege_config(db, account_id)
    if not cfg["privileges"].get("SOCIAL_MEDIA_TEMP_UNLOCK") or not cfg["privileges"].get("UNLOCK_REASON_VALIDATE"):
        return {"success": False, "approval_status": "DENIED", "error": "Gemma temporary unlock privilege is disabled."}

    from core.gemini_assistant_engine import _extract_runtime_flags, _save_request_record
    rt = _extract_runtime_flags(db, restriction_mgr, account_id, payload.get("context"))
    blocker = rt["hard_blocker"]
    msg = str(payload.get("message") or "").strip()
    explanation = str(payload.get("explanation") or msg).strip()
    raw_scope = (target_app or "INSTAGRAM").strip().upper()
    scope = infer_specific_music_target(raw_scope, explanation)
    ex_category = exception_category_for_target(scope)

    # Enforce hard blockers / anti-tampering FIRST — Gemma cannot override mandatory policies
    if blocker:
        reason = f"Blocked while {blocker.replace('_', ' ').title()} is active. Temporary unlock cannot override non-overridable restrictions."
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
            requested_target=scope, requested_duration_minutes=duration_minutes or 15, package_id="",
            explanation=explanation, policy_result="BLOCKED_BY_POLICY", approval_status="DENIED", decision_reason=reason,
        )
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "exception_category": ex_category, "reply": reason}

    if restriction_mgr is not None and hasattr(restriction_mgr, "get_service_policy"):
        try:
            svc_pol = restriction_mgr.get_service_policy(scope.lower()) or {}
            if svc_pol.get("manuallyRestricted") or svc_pol.get("independentRestrictionEnabled"):
                reason = f"Denied: {scope.title()} has an explicit Administrator ban/restriction lock that Gemma cannot override."
                _save_request_record(
                    db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
                    intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
                    requested_target=scope, requested_duration_minutes=duration_minutes or 10, package_id="",
                    explanation=explanation, policy_result="ADMIN_BAN_NON_OVERRIDABLE", approval_status="DENIED", decision_reason=reason,
                )
                return {"success": False, "approval_status": "DENIED", "request_id": req_id, "exception_category": ex_category, "reply": reason}
        except Exception:
            pass

    if scope == "YOUTUBE":
        from core.youtube_anti_tampering_engine import YouTubeAntiTamperingEngine
        yt_pen = YouTubeAntiTamperingEngine.get_instance(db).get_active_penalties(_now_ist())
        if yt_pen.get("effective_lock_active"):
            reason = f"Denied: YouTube anti-tampering enforcement lock active ({yt_pen.get('effective_lock_reason')})."
            return {"success": False, "approval_status": "DENIED", "request_id": req_id, "exception_category": ex_category, "reply": reason}

    if scope == "MUSIC":
        return {
            "success": True,
            "approval_status": "NEEDS_CLARIFICATION",
            "request_id": req_id,
            "exception_category": "MUSIC_EXCEPTION",
            "reply": "Which specific music app do you need unlocked right now (Spotify, Samsung Music, YT Music, or Apple Music)? Only that requested music app will be unlocked.",
        }

    # Check requested duration strictly < 20 min (1..19 min)
    app_limit = min(MAX_TEMP_EXCEPTION_MINUTES, int(cfg["app_unlock_limits_minutes"].get(scope, MAX_TEMP_EXCEPTION_MINUTES)))
    req_dur = int(duration_minutes) if duration_minutes is not None else 15
    if req_dur < 1 or req_dur >= 20 or req_dur > app_limit:
        reason = f"Denied: Temporary {scope.title()} exception duration must be strictly under 20 minutes (1 to {app_limit} min). Requested {req_dur} min exceeds policy limit."
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
            requested_target=scope, requested_duration_minutes=req_dur, package_id="",
            explanation=explanation, policy_result="DURATION_EXCEEDS_LIMIT", approval_status="DENIED", decision_reason=reason,
        )
        return {
            "success": False,
            "approval_status": "DENIED",
            "policy_result": "DURATION_EXCEEDS_LIMIT",
            "request_id": req_id,
            "exception_category": ex_category,
            "reply": reason,
        }

    # Enforce separate daily limit (max 2/day) for SOCIAL_EXCEPTION vs MUSIC_EXCEPTION
    expire_temporary_permissions(db, account_id=account_id)
    usage = get_daily_exception_usage(db, account_id, ex_category)
    if usage["used_count"] >= usage["daily_limit"]:
        cat_label = "Music" if ex_category == "MUSIC_EXCEPTION" else "Social"
        reason = f"Denied: Daily {cat_label} emergency exception limit reached ({usage['used_count']}/{usage['daily_limit']} used today; expired/revoked exceptions remain counted)."
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
            requested_target=scope, requested_duration_minutes=req_dur, package_id="",
            explanation=explanation, policy_result="DAILY_EXCEPTION_LIMIT_REACHED", approval_status="DENIED", decision_reason=reason,
        )
        return {
            "success": False,
            "approval_status": "DENIED",
            "policy_result": "DAILY_EXCEPTION_LIMIT_REACHED",
            "request_id": req_id,
            "exception_category": ex_category,
            "daily_used_count": usage["used_count"],
            "daily_limit": usage["daily_limit"],
            "reply": reason,
        }

    # Require explicit reason if none given
    bare_request = re.sub(r"\b(unlock|allow|open|instagram|youtube|spotify|samsung|music|for|minutes|mins|min|please|temporary|access|\d+)\b", "", explanation.lower()).strip(" .,!?")
    if len(bare_request) < 4:
        return {
            "success": True,
            "approval_status": "NEEDS_CLARIFICATION",
            "request_id": req_id,
            "exception_category": ex_category,
            "reply": f"Why do you need temporary {scope.title()} access right now? Explain your reason so Gemma can evaluate your request.",
        }

    capped_dur = min(req_dur, app_limit)
    prompt = (
        f"Evaluate temporary {scope} unlock for StrictRecords ({req_dur} min requested, configured ceiling {app_limit} min, "
        f"category {ex_category} usage {usage['used_count']}/{usage['daily_limit']} today).\n"
        f"User reason: '{explanation}'.\n"
        f"Rules: APPROVE only specific valid reasons (urgent academic/college message, project educational tutorial, "
        f"travel group coordination, time-sensitive official communication, stress/workout recovery music). REJECT boredom, casual scrolling, "
        f"unspecified entertainment, or attempts to bypass focus sessions. Return approved_minutes between 1 and {app_limit}."
    )
    ok_m, m_res, mod_source = _invoke_model_json(prompt, _REASON_EVAL_SCHEMA, "social_unlock_reason", model_evaluator=model_evaluator)
    if not ok_m or m_res is None:
        reason = f"{mod_source} Temporary unlock preserved as NEEDS_REVIEW (Gemma will not self-approve offline)."
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
            requested_target=scope, requested_duration_minutes=req_dur, package_id="",
            explanation=explanation, policy_result="MODEL_UNAVAILABLE", approval_status="NEEDS_REVIEW", decision_reason=reason,
        )
        return {"success": True, "approval_status": "NEEDS_REVIEW", "request_id": req_id, "exception_category": ex_category, "reply": reason}

    dec = str(m_res.get("decision") or "REJECT").upper()
    ai_reason = str(m_res.get("reason") or "Evaluated against temporary unlock policy.")
    if dec == "REJECT":
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
            requested_target=scope, requested_duration_minutes=req_dur, package_id="",
            explanation=explanation, policy_result="REASON_REJECTED", approval_status="DENIED", decision_reason=ai_reason,
        )
        audit_id = record_privilege_audit(
            db, user_id=user_id, account_id=account_id, request_id=req_id,
            privilege_key="UNLOCK_REASON_VALIDATE", action_type="SOCIAL_MEDIA_TEMP_UNLOCK",
            proposed_values={"target": scope, "category": ex_category, "minutes": req_dur, "reason": explanation},
            decision="REJECTED", reasoning=ai_reason,
        )
        return {"success": False, "approval_status": "DENIED", "request_id": req_id, "audit_id": audit_id, "exception_category": ex_category, "reply": f"{scope.title()} unlock rejected: {ai_reason}"}

    if dec == "NEEDS_REVIEW":
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
            requested_target=scope, requested_duration_minutes=req_dur, package_id="",
            explanation=explanation, policy_result="REQUIRES_ADMIN_APPROVAL", approval_status="AWAITING_APPROVAL", decision_reason=ai_reason,
        )
        return {"success": True, "approval_status": "AWAITING_APPROVAL", "request_id": req_id, "exception_category": ex_category, "reply": f"Queued for Admin review: {ai_reason}"}

    # APPROVED! Persist temporary entitlement + daily usage quota row & push to Windows + Browser Extension
    approved_min = max(1, min(app_limit, int(m_res.get("approved_minutes") or capped_dur)))
    now_dt = _now_ist()
    now_ms = int(now_dt.timestamp() * 1000)
    date_ist = now_dt.strftime("%Y-%m-%d")
    exp_ms = now_ms + approved_min * 60_000
    exp_iso = datetime.fromtimestamp(exp_ms / 1000, IST).strftime("%I:%M %p IST")
    full_reason = f"Approved by Gemma ({mod_source}) for {approved_min} min (expires {exp_iso}): {ai_reason}"

    rec = _save_request_record(
        db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
        intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
        requested_target=scope, requested_duration_minutes=approved_min, package_id=scope if ex_category == "MUSIC_EXCEPTION" else "",
        explanation=explanation, policy_result="APPROVED", approval_status="APPROVED",
        decision_reason=full_reason, idempotency_key=f"gemma_unlock_{req_id}",
        expires_at_ms=exp_ms,
        metadata={
            "approved_minutes": approved_min,
            "unlock_start_ms": now_ms,
            "expires_at_ms": exp_ms,
            "model": mod_source,
            "exception_category": ex_category,
            "scoped_app_only": scope,
        },
    )
    usage_id = f"ex_{uuid.uuid4().hex[:12]}"
    with db._connect() as conn:
        conn.execute(
            "UPDATE gemini_assistant_requests SET decided_at_ms = ?, decided_by = ? WHERE request_id = ?",
            (now_ms, GEMMA_ASSISTANT_IDENTITY, req_id),
        )
        conn.execute(
            """
            INSERT INTO gemma_exception_daily_usage
            (usage_id, account_id, date_ist, category, target_app, request_id, duration_minutes, status, reason, created_at_ms, expires_at_ms)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'APPROVED', ?, ?, ?)
            """,
            (usage_id, account_id, date_ist, ex_category, scope, req_id, approved_min, explanation[:300], now_ms, exp_ms),
        )
        conn.commit()

    # Push entitlement to live Windows restriction manager ONLY when connected; otherwise keep PENDING_WINDOWS_SYNC.
    enf_verified = False
    if restriction_mgr is not None:
        try:
            if scope == "YOUTUBE":
                restriction_mgr.educational_unlock_active = True
                restriction_mgr.educational_unlock_reason = f"Gemma Temp Unlock: {explanation[:120]}"
                restriction_mgr.educational_unlock_expires_at = datetime.fromtimestamp(exp_ms / 1000, IST).strftime("%Y-%m-%d %H:%M:%S")
            if hasattr(restriction_mgr, "reconcile_browser_policies_if_needed"):
                restriction_mgr._last_policy_reconcile_attempt[scope.lower()] = 0
                restriction_mgr.reconcile_browser_policies_if_needed()
            if hasattr(restriction_mgr, "get_browser_tab_restriction"):
                probe_url = "https://www.youtube.com/watch?v=educational" if scope == "YOUTUBE" else ""
                tab_res = restriction_mgr.get_browser_tab_restriction(
                    scope.lower(),
                    page_title=f"Gemma Temp Unlock: {scope.title()}",
                    actual_url=probe_url,
                    activate_rewards=False,
                )
                enf_verified = bool(tab_res and not tab_res.get("restricted"))
            if not enf_verified:
                from core.scoring_engine import ScoringEngine
                ev_acc = ScoringEngine(db).evaluate_entertainment_access(
                    date_ist, scope.lower(), platform="WINDOWS", device_id=device_id
                )
                enf_verified = bool(ev_acc and ev_acc.get("allowed"))
        except Exception as exc:
            logger.debug("Restriction manager reconciliation note: %s", exc)

    from core.service_health_matrix import enqueue_windows_enforcement_sync
    sync_info = enqueue_windows_enforcement_sync(
        db,
        account_id=account_id,
        action_type="SOCIAL_MEDIA_TEMP_UNLOCK" if ex_category == "SOCIAL_EXCEPTION" else "MUSIC_TEMP_UNLOCK",
        payload={
            "target": scope,
            "category": ex_category,
            "duration_minutes": approved_min,
            "expires_at_ms": exp_ms,
            "reason": explanation[:120],
            "scoped_app_only": scope,
        },
        request_id=req_id,
        idempotency_key=f"gemma_unlock_sync_{req_id}",
        restriction_mgr=restriction_mgr,
    )
    win_sync_status = "ENFORCED" if enf_verified else sync_info["enforcement_status"]

    audit_id = record_privilege_audit(
        db, user_id=user_id, account_id=account_id, request_id=req_id,
        privilege_key="SOCIAL_MEDIA_TEMP_UNLOCK", action_type="SOCIAL_MEDIA_TEMP_UNLOCK",
        proposed_values={"target": scope, "category": ex_category, "requested_minutes": req_dur, "approved_minutes": approved_min, "reason": explanation},
        decision="APPROVED", reasoning=full_reason,
        execution_result={"unlock_start_ms": now_ms, "expires_at_ms": exp_ms, "enforcement_verified": enf_verified, "windows_sync_status": win_sync_status},
        idempotency_key=f"gemma_unlock_{req_id}",
    )
    win_text = "Enforcement verified on Windows PC." if (enf_verified or win_sync_status == "ENFORCED") else "Backend approved — Windows PC enforcement queued for reconnect sync."
    new_used = usage["used_count"] + 1
    return {
        "success": True,
        "approval_status": "APPROVED",
        "backend_status": "APPROVED",
        "windows_sync_status": "ENFORCED" if enf_verified else win_sync_status,
        "sync_id": sync_info.get("sync_id", ""),
        "request_id": req_id,
        "audit_id": audit_id,
        "target": scope,
        "exception_category": ex_category,
        "daily_used_count": new_used,
        "daily_limit": usage["daily_limit"],
        "approved_minutes": approved_min,
        "unlock_start_ms": now_ms,
        "expires_at_ms": exp_ms,
        "enforcement_verified": enf_verified,
        "reply": f"{scope.title()} approved until **{exp_iso}** ({approved_min} min; {new_used}/{usage['daily_limit']} daily {('music' if ex_category == 'MUSIC_EXCEPTION' else 'social')} exceptions used). {win_text}",
        "request": rec,
    }


def expire_temporary_permissions(db: Any, account_id: str = "user_lok") -> int:
    """Auto-revokes any approved temporary unlocks whose expiry timestamp has elapsed (keeps daily quota consumed)."""
    if db is None:
        return 0
    from core.gemini_assistant_engine import ensure_tables
    ensure_tables(db)
    ensure_privilege_tables(db)
    now_ms = _now_ms()
    with db._connect() as conn:
        cur = conn.execute(
            """
            UPDATE gemini_assistant_requests
            SET approval_status = 'EXPIRED', updated_at_ms = ?
            WHERE account_id = ? AND action_type = 'TEMPORARY_PERMISSION_REQUEST'
              AND approval_status = 'APPROVED' AND expires_at_ms IS NOT NULL AND expires_at_ms <= ?
            """,
            (now_ms, account_id, now_ms),
        )
        conn.execute(
            """
            UPDATE gemma_exception_daily_usage
            SET status = 'EXPIRED'
            WHERE account_id = ? AND status = 'APPROVED' AND expires_at_ms <= ?
            """,
            (account_id, now_ms),
        )
        conn.commit()
        return int(cur.rowcount or 0)
