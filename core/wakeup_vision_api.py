"""Local LM Studio vision analysis, durable upload acknowledgment, and points reconciliation endpoints for Wake-Up verification."""

from __future__ import annotations

import base64
import hashlib
import json
import logging
import os
import urllib.parse
import uuid
from datetime import datetime
from typing import Any, Dict, Optional, Set

from core.wakeup_attempt_validation import wakeup_evidence_payload_error
from core.wakeup_ledger_reconciler import (
    WakeUpLedgerReconciler,
    wakeup_idempotency_key,
    wakeup_transaction_id,
)

logger = logging.getLogger("StrictRecords.WakeUpVisionApi")

_MAX_BODY_BYTES = 16 * 1024 * 1024
_SESSION_FRAME_DIGESTS: Dict[str, Set[str]] = {}

_VISION_SCHEMA = {
    "type": "object",
    "additionalProperties": False,
    "properties": {
        "challenge_direction": {"type": "string", "enum": ["LEFT", "RIGHT", "UP", "DOWN", "CENTER"]},
        "face_detected": {"type": "boolean"},
        "both_eyes_visible": {"type": "boolean"},
        "image_quality": {"type": "string", "enum": ["HIGH", "MEDIUM", "LOW", "INSUFFICIENT"]},
        "eye_region_visibility": {"type": "string", "enum": ["CLEAR", "PARTIAL", "OBSCURED"]},
        "directional_visual_consistency": {"type": "boolean"},
        "duplicate_frame": {"type": "boolean"},
        "verdict": {"type": "string", "enum": ["APPROVED", "REJECTED", "NEEDS_RETRY", "NEEDS_REVIEW"]},
        "confidence": {"type": "number", "minimum": 0.0, "maximum": 1.0},
        "explanation": {"type": "string"},
        "observed_direction": {"type": "string", "enum": ["LEFT", "RIGHT", "UP", "DOWN", "CENTER", "UNCLEAR"]},
    },
    "required": [
        "challenge_direction",
        "face_detected",
        "both_eyes_visible",
        "image_quality",
        "eye_region_visibility",
        "directional_visual_consistency",
        "duplicate_frame",
        "verdict",
        "confidence",
        "explanation",
        "observed_direction",
    ],
}


def _resolve_evidence_dir(handler: Any, date_str: str) -> str:
    engine = getattr(handler, "engine", None)
    storage_root = getattr(engine, "storage_root", None) if engine else None
    if storage_root:
        target = os.path.join(storage_root, date_str, "WakeUp")
    else:
        from core.database import DATA_DIR
        target = os.path.join(DATA_DIR, "wakeup_evidence", date_str)
    os.makedirs(target, exist_ok=True)
    return target


def _persist_uploaded_evidence(
    handler: Any,
    date_str: str,
    evidence_id: str,
    submission_id: str,
    session_id: str,
    challenge_id: str,
    requested_dir: str,
    device_id: str,
    account_id: str,
    ch_bytes: bytes,
    ch_sha: str,
    is_dev_mode: bool = False,
) -> str:
    target_dir = _resolve_evidence_dir(handler, date_str)
    safe_ev = "".join(c for c in evidence_id if c.isalnum() or c in ("_", "-")) or f"wk_ev_{uuid.uuid4().hex[:12]}"
    dest_path = os.path.join(target_dir, f"{safe_ev}.jpg")
    tmp_path = f"{dest_path}.tmp"
    with open(tmp_path, "wb") as f:
        f.write(ch_bytes)
        f.flush()
    os.replace(tmp_path, dest_path)

    db = getattr(handler, "db", None)
    if db is not None and hasattr(db, "_connect"):
        now_iso = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
        try:
            with db._connect() as conn:
                conn.execute(
                    """
                    INSERT OR IGNORE INTO evidence_files (
                        evidence_id, date, is_dev_mode, record_type, related_record_id,
                        file_path, timestamp, device_id, file_size_bytes, sha256_hash,
                        metadata_json, is_deleted
                    ) VALUES (?, ?, ?, 'WakeUp', ?, ?, ?, ?, ?, ?, ?, 0)
                    """,
                    (
                        evidence_id,
                        date_str,
                        1 if is_dev_mode else 0,
                        submission_id,
                        dest_path,
                        now_iso,
                        device_id,
                        len(ch_bytes),
                        ch_sha,
                        json.dumps({
                            "verification_session_id": session_id,
                            "challenge_id": challenge_id,
                            "direction": requested_dir,
                            "submission_id": submission_id,
                            "account_id": account_id,
                            "sha256": ch_sha,
                        }),
                    ),
                )
            if hasattr(db, "ensure_proof_review_record"):
                db.ensure_proof_review_record(
                    evidence_id=evidence_id,
                    user_id=account_id,
                    task_code="WAKE_UP",
                    date=date_str,
                    signals={
                        "submission_id": submission_id,
                        "verification_session_id": session_id,
                        "challenge_id": challenge_id,
                        "direction": requested_dir,
                        "sha256": ch_sha,
                        "device_id": device_id,
                    },
                    status="PENDING",
                )
        except Exception as exc:
            logger.warning("Could not persist wake-up evidence metadata to DB: %s", exc)
    return dest_path


def dispatch(handler: Any, method: str, path: str, qs: Optional[Dict[str, Any]] = None) -> bool:
    clean = urllib.parse.urlparse(path).path.rstrip("/")
    supported_post = (
        "/api/wakeup/vision/upload",
        "/api/wakeup/vision/analyze",
        "/api/wakeup/points/reconcile",
    )
    supported_get = ("/api/wakeup/submission/status",)

    if method == "GET" and clean in supported_get:
        return _handle_submission_status(handler, qs or {})

    if method != "POST" or clean not in supported_post:
        return False

    try:
        raw_len = int(handler.headers.get("Content-Length") or "0")
        if raw_len <= 0 or raw_len > _MAX_BODY_BYTES:
            handler._send_json({"success": False, "error": "Invalid payload size"}, status=400)
            return True
        payload = json.loads(handler.rfile.read(raw_len).decode("utf-8"))
        if not isinstance(payload, dict):
            raise ValueError("JSON object expected")
    except Exception as exc:
        handler._send_json({"success": False, "error": str(exc)}, status=400)
        return True

    if clean == "/api/wakeup/points/reconcile":
        return _handle_points_reconcile(handler, payload)

    requested_dir = str(payload.get("requested_direction") or "CENTER").upper()
    if requested_dir not in ("LEFT", "RIGHT", "UP", "DOWN", "CENTER"):
        requested_dir = "CENTER"
    session_id = str(payload.get("verification_session_id") or "wake").strip()
    challenge_id = str(payload.get("challenge_id") or "ch").strip()
    date_str = str(payload.get("date") or datetime.now().strftime("%Y-%m-%d")).strip()
    date_compact = date_str.replace("-", "")
    evidence_id = str(payload.get("evidence_id") or "").strip() or f"wk_ev_{date_compact}_{uuid.uuid4().hex[:12]}"
    submission_id = str(payload.get("submission_id") or "").strip() or f"wk_sub_{date_compact}_{uuid.uuid4().hex[:12]}"
    device_id = str(payload.get("device_id") or handler.headers.get("X-Device-Id") or "android_lok_phone").strip()
    account_id = str(payload.get("account_id") or payload.get("user_id") or "user_lok").strip() or "user_lok"
    is_dev_mode = bool(payload.get("is_dev_mode") or payload.get("demo"))

    eye_info = payload.get("local_eye_tracking_result") or payload.get("local_head_pose_result") or {}
    ref_b64 = str(payload.get("reference_image_base64") or "").strip()
    ch_b64 = str(payload.get("challenge_image_base64") or payload.get("image_base64") or "").strip()
    if not ref_b64 or not ch_b64:
        handler._send_json({
            "success": False,
            "uploaded": False,
            "acknowledged": False,
            "evidence_id": evidence_id,
            "submission_id": submission_id,
            "challenge_direction": requested_dir,
            "verdict": "NEEDS_RETRY",
            "confidence": 0.0,
            "explanation": "Missing reference or challenge image",
        }, status=400)
        return True

    try:
        ref_bytes = base64.b64decode(ref_b64)
        ch_bytes = base64.b64decode(ch_b64)
    except Exception:
        handler._send_json({
            "success": False,
            "uploaded": False,
            "acknowledged": False,
            "evidence_id": evidence_id,
            "submission_id": submission_id,
            "challenge_direction": requested_dir,
            "verdict": "NEEDS_RETRY",
            "confidence": 0.0,
            "explanation": "Invalid base64 image",
        }, status=400)
        return True

    payload_check_err = wakeup_evidence_payload_error(
        {
            "evidence_id": evidence_id,
            "submission_id": submission_id,
            "image_checksum": payload.get("image_checksum") or payload.get("sha256"),
        },
        raw_bytes=ch_bytes,
    )
    if payload_check_err:
        handler._send_json({
            "success": False,
            "uploaded": False,
            "acknowledged": False,
            "evidence_id": evidence_id,
            "submission_id": submission_id,
            "error": payload_check_err,
            "explanation": f"Evidence integrity check failed: {payload_check_err}",
        }, status=400)
        return True

    ch_sha = hashlib.sha256(ch_bytes).hexdigest()
    storage_path = f"local_pc/{session_id}/{challenge_id}.jpg"

    if clean == "/api/wakeup/vision/upload":
        disk_path = _persist_uploaded_evidence(
            handler=handler,
            date_str=date_str,
            evidence_id=evidence_id,
            submission_id=submission_id,
            session_id=session_id,
            challenge_id=challenge_id,
            requested_dir=requested_dir,
            device_id=device_id,
            account_id=account_id,
            ch_bytes=ch_bytes,
            ch_sha=ch_sha,
            is_dev_mode=is_dev_mode,
        )
        handler._send_json({
            "success": True,
            "uploaded": True,
            "acknowledged": True,
            "evidence_id": evidence_id,
            "submission_id": submission_id,
            "verification_session_id": session_id,
            "challenge_id": challenge_id,
            "storage_path": disk_path or storage_path,
            "direction": requested_dir,
            "sha256": ch_sha,
            "state": "UPLOADED",
        }, status=200)
        return True

    seen_set = _SESSION_FRAME_DIGESTS.setdefault(session_id, set())
    is_dup = (ref_bytes == ch_bytes) or (ch_sha in seen_set)
    if len(_SESSION_FRAME_DIGESTS) > 200:
        _SESSION_FRAME_DIGESTS.clear()
        seen_set = _SESSION_FRAME_DIGESTS.setdefault(session_id, set())

    if is_dup:
        handler._send_json(
            {
                "success": True,
                "acknowledged": True,
                "evidence_id": evidence_id,
                "submission_id": submission_id,
                "challenge_direction": requested_dir,
                "face_detected": False,
                "both_eyes_visible": False,
                "image_quality": "INSUFFICIENT",
                "eye_region_visibility": "OBSCURED",
                "directional_visual_consistency": False,
                "duplicate_frame": True,
                "verdict": "REJECTED",
                "confidence": 0.99,
                "explanation": "Challenge frame is identical to a previously submitted reference or challenge frame.",
                "observed_direction": "UNCLEAR",
                "uploaded": True,
                "provider": "LM_STUDIO_LOCAL",
            },
            status=200,
        )
        return True
    seen_set.add(ch_sha)

    prompt = (
        f"You are evaluating a Wake-Up Calibrated Eye-Gaze Challenge (supplementary visual check).\n"
        f"Image 1 is the calibrated neutral straight-ahead reference frame.\n"
        f"Image 2 is the challenge capture requesting eye gaze direction: {requested_dir}.\n"
        f"Measured local eye-landmark / pupil-offset & head telemetry: {json.dumps(eye_info)}\n\n"
        "Compare Image 1 and Image 2 carefully:\n"
        "- Confirm face_detected=true and both_eyes_visible=true in Image 2 with clear eye_region_visibility (not obstructed or screen-photo spoofed).\n"
        "- Assess image_quality (HIGH, MEDIUM, LOW, INSUFFICIENT) and duplicate_frame (whether Image 2 looks unchanged/identical to Image 1).\n"
        f"- Set directional_visual_consistency=true and verdict=APPROVED if Image 2 clearly shows eye gaze shifted toward {requested_dir} relative to Image 1 (or aligns cleanly with reliable local eye telemetry without head-turn spoofing).\n"
        "- Return NEEDS_RETRY if eyes are blinking/closed, blurry, obscured, or unchanged from neutral.\n"
        "- Return NEEDS_REVIEW if ambiguous due to glare/glasses/angle.\n"
        "- Return REJECTED if visibly spoofed, duplicate/static frame, wrong subject, or opposite gaze direction.\n"
        "Note: Vision check is supplementary evidence only; never claim hardware biometric or 3D iris certification.\n"
        "Respond strictly matching the JSON schema."
    )

    try:
        from core.lmstudio_validator import LMStudioValidator
        parsed = LMStudioValidator().infer_json(
            prompt=prompt,
            images=[ref_bytes, ch_bytes],
            schema=_VISION_SCHEMA,
            schema_name="wakeup_challenge_vision",
            max_tokens=300,
            timeout=60,
            temperature=0,
            max_images=2,
        )
        parsed["success"] = True
        parsed["uploaded"] = True
        parsed["acknowledged"] = True
        parsed["evidence_id"] = evidence_id
        parsed["submission_id"] = submission_id
        parsed["sha256"] = ch_sha
        parsed["provider"] = "LM_STUDIO_LOCAL"
        parsed["storage_path"] = storage_path
        handler._send_json(parsed, status=200)
    except Exception as exc:
        logger.warning("Wake-up local LM Studio vision check unavailable: %s", exc)
        handler._send_json(
            {
                "success": False,
                "acknowledged": False,
                "evidence_id": evidence_id,
                "submission_id": submission_id,
                "verdict": "PENDING_OFFLINE",
                "confidence": 0.0,
                "explanation": "Local LM Studio Gemma model is unavailable; frame retained for retry.",
                "uploaded": False,
            },
            status=503,
        )
    return True


def _handle_points_reconcile(handler: Any, payload: Dict[str, Any]) -> bool:
    db = getattr(handler, "db", None)
    engine = getattr(handler, "engine", None)
    if db is None:
        handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        return True

    date_str = str(payload.get("date") or datetime.now().strftime("%Y-%m-%d")).strip()
    account_id = str(payload.get("account_id") or payload.get("user_id") or "user_lok").strip() or "user_lok"
    evidence_id = str(payload.get("evidence_id") or "").strip() or None
    submission_id = str(payload.get("submission_id") or "").strip() or None
    device_id = str(payload.get("device_id") or handler.headers.get("X-Device-Id") or "android_lok_phone").strip()
    completed_at = str(payload.get("completed_at") or "").strip() or None
    completed_hm = str(payload.get("completed_hm") or (completed_at.split(" ")[-1][:5] if completed_at and " " in completed_at else "07:30")).strip()
    validation_status = str(payload.get("validation_status") or "APPROVED").strip().upper()
    is_dev_mode = bool(payload.get("is_dev_mode") or payload.get("demo"))
    pts_override = payload.get("points_override")
    require_retained = bool(payload.get("require_retained_proof", True))

    reconciler = WakeUpLedgerReconciler(db, scoring_engine=engine)
    res = reconciler.reconcile_and_credit_wakeup(
        date=date_str,
        account_id=account_id,
        evidence_id=evidence_id,
        submission_id=submission_id,
        device_id=device_id,
        completed_hm=completed_hm,
        completed_ts=completed_at,
        validation_status=validation_status,
        points_override=int(pts_override) if pts_override is not None else None,
        is_dev_mode=is_dev_mode,
        require_retained_proof=require_retained,
    )
    if res.get("points_credit_error"):
        handler._send_json(res, status=500)
    elif not res.get("success"):
        handler._send_json(res, status=422)
    else:
        handler._send_json(res, status=200)
    return True


def _handle_submission_status(handler: Any, qs: Dict[str, Any]) -> bool:
    db = getattr(handler, "db", None)
    if db is None:
        handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        return True

    def _first(key: str, default: str = "") -> str:
        val = qs.get(key)
        if isinstance(val, list):
            return str(val[0] if val else default).strip()
        return str(val or default).strip()

    date_str = _first("date", datetime.now().strftime("%Y-%m-%d"))
    account_id = _first("account_id", "user_lok") or "user_lok"
    evidence_id = _first("evidence_id")
    submission_id = _first("submission_id")
    is_dev_mode = _first("is_dev_mode", "0") in ("1", "true", "True")

    reconciler = WakeUpLedgerReconciler(db)
    tx_id = wakeup_transaction_id(account_id, date_str, is_dev_mode)
    verified = reconciler.verify_transaction_in_ledger(tx_id, date_str, account_id, is_dev_mode)
    if not verified and (evidence_id or submission_id):
        with db._connect() as conn:
            found = reconciler.find_existing_credit(
                conn, account_id=account_id, date=date_str, is_dev_mode=is_dev_mode,
                evidence_id=evidence_id or None, submission_id=submission_id or None,
            )
        if found:
            verified = reconciler.verify_transaction_in_ledger(
                found["event_id"], date_str, account_id, is_dev_mode
            )

    proof_status = "PENDING"
    if evidence_id:
        with db._connect() as conn:
            row = conn.execute(
                "SELECT status, points_awarded FROM proof_reviews WHERE evidence_id = ?",
                (evidence_id,),
            ).fetchone()
            if row:
                proof_status = str(row["status"] or "PENDING").upper()

    handler._send_json({
        "success": True,
        "date": date_str,
        "account_id": account_id,
        "evidence_id": evidence_id,
        "submission_id": submission_id,
        "idempotency_key": wakeup_idempotency_key(account_id, date_str),
        "validation_status": proof_status,
        "transaction_verified": bool(verified),
        "transaction_id": verified["event_id"] if verified else None,
        "points_awarded": int(verified["points"]) if verified else 0,
    }, status=200)
    return True
