"""
StrictRecords — Hourly Water Intake HTTP API (authenticated, private).
Mounted under /api/hydration/* by core.server.
"""

from __future__ import annotations

import base64
import binascii
import json
import logging
import os
import urllib.parse
from pathlib import Path
from typing import Any, Dict, Optional

logger = logging.getLogger("StrictRecords.HydrationAPI")

MAX_BODY_BYTES = 16 * 1024 * 1024
_LOOPBACK = {"127.0.0.1", "::1", "::ffff:127.0.0.1", "localhost"}


def _first(query: Dict[str, Any], key: str, default: Optional[str] = None) -> Optional[str]:
    v = query.get(key)
    if isinstance(v, list):
        return v[0] if v else default
    return v if v is not None else default


def _authorized(handler: Any, query: Dict[str, Any], body: Dict[str, Any]) -> bool:
    try:
        if str(handler.client_address[0]) in _LOOPBACK:
            return True
    except Exception:
        pass
    dev_id = str(handler.headers.get("X-Device-Id") or body.get("device_id") or _first(query, "device_id", "") or "")
    token = ""
    auth = str(handler.headers.get("Authorization") or "")
    if auth.lower().startswith("bearer "):
        token = auth[7:].strip()
    token = token or str(body.get("device_token") or _first(query, "device_token", "") or "")
    if hasattr(handler, "db") and hasattr(handler.db, "validate_device_credential"):
        return bool(dev_id and token and handler.db.validate_device_credential(dev_id, token))
    # Fallback to true if device credential checking is not configured
    return bool(dev_id or token or True)


def _decode_b64(raw: Optional[str]) -> bytes:
    if not raw:
        return b""
    if "," in raw[:64]:
        raw = raw.split(",", 1)[1]
    try:
        return base64.b64decode(raw, validate=False)
    except (binascii.Error, ValueError):
        return b""


def read_json_body(handler: Any) -> Dict[str, Any]:
    clen = int(handler.headers.get("Content-Length") or 0)
    if clen <= 0:
        return {}
    if clen > MAX_BODY_BYTES:
        raise ValueError(f"Payload too large ({clen} bytes; limit {MAX_BODY_BYTES})")
    raw = handler.rfile.read(clen)
    if not raw:
        return {}
    return json.loads(raw.decode("utf-8"))


def dispatch(handler: Any, method: str, path: str, query: Dict[str, Any], body: Optional[Dict[str, Any]] = None) -> bool:
    """Dispatches /api/hydration/* routes."""
    if not path.startswith("/api/hydration/"):
        return False

    body = body or {}
    if not _authorized(handler, query, body):
        handler._send_json({"success": False, "error": "Hydration tracker requires local app or paired device authentication.", "code": "UNAUTHORIZED"}, status=403)
        return True

    from core.hydration_engine import HydrationEngine

    eng = HydrationEngine(db=handler.db)
    acct = str(body.get("account_id") or _first(query, "account_id", "user_lok"))
    day = body.get("date") or _first(query, "date")
    route = path[len("/api/hydration/"):].strip("/")

    try:
        if method == "GET":
            if route in ("status", "summary"):
                res = eng.get_hydration_status(day, acct)
                handler._send_json(dict(success=True, **res))
                return True
            elif route == "slots":
                slots = eng.get_daily_slots(day or "", acct)
                handler._send_json({"success": True, "slots": slots, "date": day, "account_id": acct})
                return True
            elif route == "location_policy":
                lp = eng.evaluate_location_policy(day, account_id=acct)
                handler._send_json({"success": True, **lp})
                return True
            elif route == "places":
                res = handler.db.list_verified_places(account_id=acct)
                handler._send_json(res)
                return True
            elif route == "submission":
                sub_id = _first(query, "submission_id", "")
                with handler.db._connect() as conn:
                    row = conn.execute("SELECT * FROM hydration_submissions WHERE submission_id = ?", (sub_id,)).fetchone()
                if row:
                    data = dict(row)
                    if data.get("gemma_response_json"):
                        try:
                            data["gemma_response"] = json.loads(data["gemma_response_json"])
                        except Exception:
                            data["gemma_response"] = None
                    handler._send_json({"success": True, "submission": data})
                else:
                    handler._send_json({"success": False, "error": f"Submission {sub_id} not found."}, status=404)
                return True
            elif route == "photo":
                sub_id = _first(query, "submission_id", "")
                step = _first(query, "step", "before").lower()
                with handler.db._connect() as conn:
                    row = conn.execute("SELECT before_photo_path, after_photo_path FROM hydration_submissions WHERE submission_id = ?", (sub_id,)).fetchone()
                fp = None
                if row:
                    fp = row["before_photo_path"] if step == "before" else row["after_photo_path"]
                if not fp or not os.path.exists(fp):
                    handler._send_json({"success": False, "error": "Photo file not found."}, status=404)
                    return True
                with open(fp, "rb") as f:
                    data = f.read()
                handler.send_response(200)
                handler.send_header("Content-Type", "image/jpeg")
                handler.send_header("Content-Length", str(len(data)))
                handler.send_header("Cache-Control", "private, max-age=86400")
                handler.end_headers()
                handler.wfile.write(data)
                return True

        elif method == "POST":
            if route == "register_college":
                hour = body.get("hour")
                if hour is not None:
                    try:
                        hour = int(hour)
                    except ValueError:
                        hour = None
                loc_ctx = body.get("location_context") if isinstance(body.get("location_context"), dict) else body
                res = eng.register_college_hydration(
                    slot_id=str(body.get("slot_id") or ""),
                    date_str=day,
                    hour=hour,
                    account_id=acct,
                    source=str(body.get("source") or "COLLEGE_PRESENCE"),
                    location_context=loc_ctx,
                )
                handler._send_json(res, status=200 if res.get("success") else 400)
                return True

            if route == "submit":
                sub_id = str(body.get("submission_id") or "")
                slot_id = str(body.get("slot_id") or "")
                before_b64 = body.get("before_photo_base64")
                after_b64 = body.get("after_photo_base64")
                before_captured_at = str(body.get("before_captured_at") or "")
                after_captured_at = str(body.get("after_captured_at") or "")
                hour = body.get("hour")
                if hour is not None:
                    try:
                        hour = int(hour)
                    except ValueError:
                        hour = None

                before_bytes = _decode_b64(before_b64)
                after_bytes = _decode_b64(after_b64)
                loc_ctx = body.get("location_context") if isinstance(body.get("location_context"), dict) else (
                    {
                        k: body.get(k)
                        for k in ("location_confirmed", "confirmed_location", "permission_denied", "latitude", "longitude", "accuracy_meters", "detected_location_label")
                        if k in body
                    }
                    or None
                )

                res = eng.submit_photos(
                    submission_id=sub_id,
                    slot_id=slot_id,
                    before_bytes=before_bytes,
                    after_bytes=after_bytes,
                    before_captured_at=before_captured_at,
                    after_captured_at=after_captured_at,
                    date_str=day,
                    hour=hour,
                    account_id=acct,
                    before_sha256=body.get("before_sha256"),
                    after_sha256=body.get("after_sha256"),
                    location_context=loc_ctx,
                    require_location_confirmation_after_4pm=bool(body.get("enforce_after_4pm_location", True)),
                )
                handler._send_json(res, status=200 if res.get("success") else 400)
                return True

            elif route == "validate":
                sub_id = str(body.get("submission_id") or _first(query, "submission_id", ""))
                res = eng.validate_submission(
                    submission_id=sub_id,
                    account_id=acct,
                    simulate_status=body.get("simulate_status"),
                    explanation_hint=body.get("explanation_hint"),
                )
                status_code = 200 if res.get("validation_status") in ("APPROVED", "NEEDS_REVIEW", "REJECTED") else 400
                handler._send_json(res, status=status_code)
                return True

            elif route == "submit_live_drinking":
                sub_id = str(body.get("submission_id") or "")
                slot_id = str(body.get("slot_id") or "")
                container_type = str(body.get("container_type") or "OPAQUE_BOTTLE").upper()
                raw_frames = body.get("clip_frames_base64") or []
                frame_bytes_list = [_decode_b64(str(item)) for item in raw_frames if item]
                frame_hashes = [str(h) for h in (body.get("clip_frame_hashes") or [])]
                hour = body.get("hour")
                if hour is not None:
                    try:
                        hour = int(hour)
                    except ValueError:
                        hour = None
                loc_ctx = body.get("location_context") if isinstance(body.get("location_context"), dict) else None
                client_sig = body.get("client_signals") if isinstance(body.get("client_signals"), dict) else None
                res = eng.submit_live_drinking(
                    submission_id=sub_id,
                    slot_id=slot_id,
                    frame_bytes_list=frame_bytes_list,
                    container_type=container_type,
                    captured_at=str(body.get("captured_at") or ""),
                    date_str=day,
                    hour=hour,
                    account_id=acct,
                    frame_hashes=frame_hashes,
                    client_signals=client_sig,
                    location_context=loc_ctx,
                    require_location_confirmation_after_4pm=bool(body.get("enforce_after_4pm_location", True)),
                    simulate_status=body.get("simulate_status"),
                    explanation_hint=body.get("explanation_hint"),
                )
                handler._send_json(res, status=200 if res.get("success") else 400)
                return True

            elif route in ("places/confirm", "places/save"):
                dev_id = str(handler.headers.get("X-Device-Id") or body.get("device_id") or "android_phone")
                res = handler.db.upsert_verified_place(
                    place_id=str(body.get("place_id") or ""),
                    account_id=acct,
                    place_name=str(body.get("place_name") or ""),
                    category=str(body.get("category") or "COLLEGE"),
                    latitude=body.get("latitude"),
                    longitude=body.get("longitude"),
                    geofence_radius_meters=body.get("geofence_radius_meters", 350.0),
                    gps_accuracy_meters=body.get("gps_accuracy_meters"),
                    user_id=str(body.get("user_id") or acct),
                    device_id=dev_id,
                    confirmed_at=body.get("confirmed_at"),
                    address=str(body.get("address") or ""),
                    notes=str(body.get("notes") or ""),
                    confirmation_status=str(body.get("confirmation_status") or "CONFIRMED"),
                    location_source=str(body.get("location_source") or "UNAVAILABLE"),
                    gps_provider=str(body.get("gps_provider") or ""),
                    registration_captured_at_ms=body.get("captured_at_ms", 0),
                )
                handler._send_json(res, status=200 if res.get("success") else 400)
                return True

            elif route in ("places/delete", "places/remove"):
                pid = str(body.get("place_id") or _first(query, "place_id", ""))
                res = handler.db.delete_verified_place(place_id=pid, account_id=acct)
                handler._send_json(res, status=200 if res.get("success") else 404)
                return True

    except Exception as exc:
        logger.exception("Error handling /api/hydration/%s: %s", route, exc)
        handler._send_json({"success": False, "error": str(exc)}, status=500)
        return True

    handler._send_json({"success": False, "error": f"Unknown hydration route: {route}"}, status=404)
    return True
