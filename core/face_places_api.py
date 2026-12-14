"""
StrictRecords — Face Registration & Verified Places HTTP API.
Mounted under /api/face/* and /api/places/* by core.server.
"""

from __future__ import annotations

import base64
import binascii
import json
import logging
from typing import Any, Dict, Optional

logger = logging.getLogger("StrictRecords.FacePlacesAPI")

MAX_BODY_BYTES = 12 * 1024 * 1024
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
    return False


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
        raise ValueError(f"Payload too large ({clen} bytes)")
    raw = handler.rfile.read(clen)
    return json.loads(raw.decode("utf-8")) if raw else {}


def dispatch(handler: Any, method: str, path: str, query: Dict[str, Any], body: Optional[Dict[str, Any]] = None) -> bool:
    if not (path.startswith("/api/face/") or path == "/api/places" or path.startswith("/api/places/")):
        return False

    body = body or {}
    if not _authorized(handler, query, body):
        handler._send_json({"success": False, "error": "Paired device authentication required.", "code": "UNAUTHORIZED"}, status=403)
        return True

    acct = str(body.get("account_id") or body.get("user_id") or _first(query, "account_id", "user_lok") or "user_lok")
    dev_id = str(handler.headers.get("X-Device-Id") or body.get("device_id") or "android_phone")

    if path.startswith("/api/face/"):
        route = path[len("/api/face/"):].strip("/")
        if method == "GET" and route == "status":
            handler._send_json(handler.db.get_face_registration_status(user_id=acct))
            return True

        if method == "POST" and route == "register":
            ref_bytes = _decode_b64(body.get("reference_image_base64"))
            admin_auth = bool(body.get("admin_replace_authorized", False))
            admin_pin = str(body.get("admin_pin") or "")
            if admin_auth and admin_pin and not handler.db.verify_admin_pin(admin_pin):
                handler._send_json({"success": False, "registered": False, "error": "Invalid Administrator PIN.", "code": "UNAUTHORIZED"}, status=403)
                return True

            res = handler.db.register_face_profile(
                user_id=acct,
                template_id=str(body.get("template_id") or ""),
                model_name=str(body.get("model_name") or "MLKit-16.1.7-AlignedCraniofacial128"),
                frame_count=int(body.get("frame_count") or 0),
                embedding_digest_sha256=str(body.get("embedding_digest_sha256") or ""),
                encrypted_template_envelope=body.get("encrypted_template_envelope") or {},
                reference_image_bytes=ref_bytes,
                device_id=dev_id,
                actor=str(body.get("actor") or acct),
                admin_replace_authorized=admin_auth,
                replace_reason=str(body.get("replace_reason") or ""),
            )
            if res.get("success"):
                cli = getattr(handler, "firebase_sync_client", None)
                if cli and hasattr(cli, "enqueue_async_sync"):
                    try:
                        cli.enqueue_async_sync()
                    except Exception:
                        pass
                handler._send_json(res, status=200)
            elif res.get("status") == "ALREADY_REGISTERED":
                handler._send_json(res, status=409)
            else:
                handler._send_json(res, status=400)
            return True

        if method == "POST" and route == "delete":
            admin_pin = str(body.get("admin_pin") or "")
            admin_auth = bool(body.get("admin_authorized", False))
            if admin_pin:
                admin_auth = bool(handler.db.verify_admin_pin(admin_pin))
            if not admin_auth:
                handler._send_json({"success": False, "error": "Administrator PIN or authorization required.", "code": "UNAUTHORIZED"}, status=403)
                return True
            res = handler.db.delete_face_profile(
                user_id=acct,
                admin_authorized=True,
                actor=str(body.get("actor") or "administrator"),
                reason=str(body.get("reason") or "Administrator biometric reset"),
                device_id=dev_id,
            )
            handler._send_json(res, status=200 if res.get("success") else 400)
            return True

        if method == "POST" and route == "verify":
            status = handler.db.get_face_registration_status(user_id=acct)
            face_count = body.get("face_count")
            matched = body.get("matched")
            req_tid = str(body.get("template_id") or "").strip()
            if not status.get("registered"):
                handler._send_json({
                    "success": False,
                    "verified": False,
                    "stage": "CAMERA_READY",
                    "code": "FACE_NOT_REGISTERED",
                    "error": "No registered face profile found for this user.",
                }, status=400)
                return True
            if face_count is not None and int(face_count) != 1:
                code = "MULTIPLE_FACES" if int(face_count) > 1 else "NO_FACE"
                handler._send_json({
                    "success": False,
                    "verified": False,
                    "stage": "FACE_DETECTED" if int(face_count) > 1 else "CAMERA_READY",
                    "code": code,
                    "error": "Exactly one visible face is required.",
                }, status=400)
                return True
            if req_tid and req_tid != status.get("template_id"):
                handler._send_json({
                    "success": False,
                    "verified": False,
                    "stage": "REGISTERED_TEMPLATE_LOADED",
                    "code": "TEMPLATE_USER_MISMATCH",
                    "error": "Enrolled face template belongs to a different user or template ID.",
                }, status=403)
                return True
            if matched is False:
                handler._send_json({
                    "success": False,
                    "verified": False,
                    "stage": "IDENTITY_MISMATCH",
                    "code": "IDENTITY_MISMATCH",
                    "error": "Live face embedding did not match registered template.",
                }, status=403)
                return True
            verified_flag = matched is True
            handler._send_json({
                "success": True,
                "verified": verified_flag,
                "stage": "VERIFICATION_COMPLETE" if verified_flag else "REGISTERED_TEMPLATE_LOADED",
                "template_id": status.get("template_id"),
                "user_id": acct,
                "model_name": status.get("model_name"),
            })
            return True

    if path == "/api/places" or path.startswith("/api/places/"):
        route = path[len("/api/places"):].strip("/")
        if method in ("GET", "POST") and route == "search":
            from core.global_location_engine import search_places

            q = str(body.get("q") or body.get("query") or _first(query, "q", "") or _first(query, "query", "")).strip()
            allow_remote = bool(body.get("allow_remote", True)) if body else True
            lat_raw = body.get("lat") if body and body.get("lat") is not None else _first(query, "lat", "")
            lon_raw = body.get("lon") if body and body.get("lon") is not None else _first(query, "lon", "")
            viewbox = str(body.get("viewbox") or _first(query, "viewbox", "")).strip()
            lat_b = float(lat_raw) if str(lat_raw).strip() else None
            lon_b = float(lon_raw) if str(lon_raw).strip() else None
            handler._send_json(
                search_places(
                    q,
                    db=handler.db,
                    account_id=acct,
                    allow_remote=allow_remote,
                    lat_bias=lat_b,
                    lon_bias=lon_b,
                    viewbox=viewbox,
                )
            )
            return True
        if method == "GET" and route in ("", "list"):
            handler._send_json(handler.db.list_verified_places(account_id=acct))
            return True
        if method == "GET" and route == "evidence":
            rows = handler.db.list_location_evidence_submissions(account_id=acct, limit=30)
            handler._send_json({"success": True, "account_id": acct, "evidence": rows})
            return True
        if method == "POST" and route == "config":
            admin_pin = str(body.get("admin_pin") or "")
            admin_auth = bool(body.get("admin_authorized", False))
            if admin_pin:
                admin_auth = bool(handler.db.verify_admin_pin(admin_pin))
            if not admin_auth and not _is_loopback(handler):
                handler._send_json({"success": False, "error": "Administrator authorization required.", "code": "UNAUTHORIZED"}, status=403)
                return True
            res = handler.db.set_default_geofence_radius_meters(
                radius_meters=body.get("default_geofence_radius_meters", 150.0),
                actor=str(body.get("actor") or acct),
            )
            handler._send_json(res, status=200 if res.get("success") else 400)
            return True
        if method == "POST" and route in ("confirm", "save"):
            conf_status = str(body.get("confirmation_status") or "CONFIRMED").strip().upper()
            lat_raw = body.get("latitude")
            lon_raw = body.get("longitude")
            if conf_status == "CONFIRMED":
                try:
                    lat_v = float(lat_raw)
                    lon_v = float(lon_raw)
                except (TypeError, ValueError):
                    handler._send_json({"success": False, "error": "Valid device GPS latitude and longitude are required to confirm a place."}, status=400)
                    return True
                if not (-90.0 <= lat_v <= 90.0 and -180.0 <= lon_v <= 180.0) or (lat_v == 0.0 and lon_v == 0.0):
                    handler._send_json({"success": False, "error": "Real non-zero GPS coordinates are required before confirming a place."}, status=400)
                    return True
            exp_ver = body.get("expected_version")
            res = handler.db.upsert_verified_place(
                place_id=str(body.get("place_id") or ""),
                account_id=acct,
                place_name=str(body.get("place_name") or ""),
                category=str(body.get("category") or "COLLEGE"),
                latitude=body.get("latitude"),
                longitude=body.get("longitude"),
                geofence_radius_meters=body.get("geofence_radius_meters"),
                gps_accuracy_meters=body.get("gps_accuracy_meters"),
                user_id=str(body.get("user_id") or acct),
                device_id=dev_id,
                confirmed_at=body.get("confirmed_at"),
                address=str(body.get("address") or ""),
                notes=str(body.get("notes") or ""),
                confirmation_status=conf_status,
                external_place_id=str(body.get("external_place_id") or ""),
                expected_version=int(exp_ver) if exp_ver is not None else None,
            )
            if res.get("success"):
                cli = getattr(handler, "firebase_sync_client", None)
                if cli and hasattr(cli, "enqueue_async_sync"):
                    try:
                        cli.enqueue_async_sync()
                    except Exception:
                        pass
                handler._send_json(res, status=200)
            elif res.get("code") == "REVISION_CONFLICT":
                handler._send_json(res, status=409)
            else:
                handler._send_json(res, status=400)
            return True
        if method == "POST" and route == "verify_evidence":
            from core.global_location_engine import verify_location_evidence_with_gemma

            img_b64 = str(body.get("image_base64") or "").strip()
            if "," in img_b64 and img_b64.startswith("data:"):
                img_b64 = img_b64.split(",", 1)[1]
            try:
                img_bytes = base64.b64decode(img_b64) if img_b64 else b""
            except Exception:
                handler._send_json({"success": False, "error": "Invalid base64 photograph payload."}, status=400)
                return True

            res = verify_location_evidence_with_gemma(
                handler.db,
                account_id=acct,
                user_id=str(body.get("user_id") or acct),
                device_id=dev_id,
                evidence_id=str(body.get("evidence_id") or ""),
                activity_type=str(body.get("activity_type") or "COLLEGE"),
                activity_id=str(body.get("activity_id") or ""),
                selected_place_id=str(body.get("place_id") or body.get("verified_place_id") or ""),
                gps_fix=body,
                image_bytes=img_bytes,
                image_sha256=str(body.get("image_sha256") or ""),
                user_note=str(body.get("notes") or body.get("user_note") or ""),
                offline_gemma_result=body.get("offline_gemma_result") if isinstance(body.get("offline_gemma_result"), dict) else None,
                place_snapshot_override=body.get("place_snapshot") if isinstance(body.get("place_snapshot"), dict) else None,
                check_freshness=bool(body.get("live_capture", False)),
            )
            handler._send_json(res, status=200 if res.get("success") else 400)
            return True
        if method == "POST" and route == "evaluate":
            from core.global_location_engine import evaluate_location_for_activity

            cats = body.get("expected_categories")
            if isinstance(cats, str):
                cats = [cats]
            ev = evaluate_location_for_activity(
                handler.db,
                account_id=acct,
                activity_type=str(body.get("activity_type") or "GENERAL"),
                selected_place_id=str(body.get("place_id") or body.get("verified_place_id") or ""),
                expected_categories=cats if isinstance(cats, list) else None,
                gps_fix=body,
                require_location=bool(body.get("require_location", False)),
                device_id=dev_id,
                activity_id=str(body.get("activity_id") or ""),
                submission_id=str(body.get("submission_id") or ""),
                record_event=bool(body.get("record_event", True)),
                check_freshness=bool(body.get("check_freshness", False)),
            )
            handler._send_json({"success": True, "evaluation": ev})
            return True
        if method == "POST" and route in ("delete", "remove"):
            pid = str(body.get("place_id") or _first(query, "place_id", ""))
            res = handler.db.delete_verified_place(place_id=pid, account_id=acct)
            if res.get("success"):
                cli = getattr(handler, "firebase_sync_client", None)
                if cli and hasattr(cli, "enqueue_async_sync"):
                    try:
                        cli.enqueue_async_sync()
                    except Exception:
                        pass
            handler._send_json(res, status=200 if res.get("success") else 404)
            return True

    handler._send_json({"success": False, "error": f"Unknown endpoint: {path}"}, status=404)
    return True
