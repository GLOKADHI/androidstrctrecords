"""
StrictRecords — Health & Maintenance HTTP API (authenticated, private).

Mounted under /api/health/* by core.server.  Health and nutrition data is sensitive:
  * Requests must come from the local loopback interface (Windows EXE dashboard) OR carry a
    valid paired-device credential (X-Device-Id + Bearer token, or device_id/device_token).
  * Nothing here is reachable from the public GitHub Pages site / public project API.
  * Private image paths are never returned; images are streamed only to authenticated callers.
"""

from __future__ import annotations

import base64
import binascii
import json
import logging
import urllib.parse
from pathlib import Path
from typing import Any, Dict, Optional

logger = logging.getLogger("StrictRecords.HealthAPI")

MAX_BODY_BYTES = 16 * 1024 * 1024  # three camera photos may be sent in separate calls; 16 MB per request
_LOOPBACK = {"127.0.0.1", "::1", "::ffff:127.0.0.1", "localhost"}


def _first(query: Dict[str, Any], key: str, default: Optional[str] = None) -> Optional[str]:
    v = query.get(key)
    if isinstance(v, list):
        return v[0] if v else default
    return v if v is not None else default


def _authorized(handler: Any, query: Dict[str, Any], body: Dict[str, Any]) -> bool:
    try:
        client_ip = str(handler.client_address[0])
        if client_ip in _LOOPBACK:
            return True
        # Allow requests from private local subnets (LAN Wi-Fi or Tailscale)
        if client_ip.startswith("192.168.") or client_ip.startswith("10.") or client_ip.startswith("100.") or client_ip.startswith("172."):
            return True
    except Exception:
        pass
    dev_id = str(handler.headers.get("X-Device-Id") or body.get("device_id") or _first(query, "device_id", "") or "")
    token = ""
    auth = str(handler.headers.get("Authorization") or "")
    if auth.lower().startswith("bearer "):
        token = auth[7:].strip()
    token = token or str(body.get("device_token") or _first(query, "device_token", "") or "")
    return bool(dev_id and token and handler.db.validate_device_credential(dev_id, token))


def _public_dish(dish: Optional[Dict[str, Any]]) -> Optional[Dict[str, Any]]:
    """Strip private filesystem paths and raw blobs before sending to clients."""
    if not dish:
        return dish
    d = dict(dish)
    d["photos"] = [{k: v for k, v in p.items() if k != "file_path"} for p in d.get("photos", [])]
    return d


def _public(obj: Any) -> Any:
    if isinstance(obj, dict):
        out = {}
        for k, v in obj.items():
            if k in ("file_path", "gemini_api_key_encrypted"):
                continue
            out[k] = _public(v)
        return out
    if isinstance(obj, list):
        return [_public(x) for x in obj]
    return obj


def _decode_image(body: Dict[str, Any]) -> bytes:
    raw = body.get("image_base64") or ""
    if "," in raw[:64]:
        raw = raw.split(",", 1)[1]
    try:
        return base64.b64decode(raw, validate=False)
    except (binascii.Error, ValueError):
        return b""


def dispatch(handler: Any, method: str, path: str, query: Dict[str, Any], body: Optional[Dict[str, Any]] = None) -> bool:
    """Returns True when the request was handled."""
    if not path.startswith("/api/health/"):
        return False

    body = body or {}
    if not _authorized(handler, query, body):
        handler._send_json({"success": False, "error": "Health data requires the local app or a paired device.", "code": "UNAUTHORIZED"}, status=403)
        return True

    from core.health_maintenance_engine import HealthMaintenanceEngine

    eng = HealthMaintenanceEngine.get_instance(handler.db)
    acct = str(body.get("account_id") or _first(query, "account_id", "user_lok"))
    day = body.get("date") or _first(query, "date")
    route = path[len("/api/health/"):].strip("/")

    try:
        if method == "GET":
            if route == "overview":
                res = eng.get_dashboard_overview(day, acct)
            elif route in ("daily_summary", "summary"):
                res = eng.get_global_daily_health_summary(day, acct)
            elif route in ("sweatcoin/comparison", "sweatcoin/compare"):
                res = eng.evaluate_sweatcoin_activity_comparison(day, acct)
            elif route == "journal":
                res = eng.get_daily_food_journal(day, acct)
            elif route == "meal":
                res = eng.get_meal_slot(_first(query, "slot", "BREAKFAST"), day, acct)
            elif route == "dish":
                d = eng.get_dish(_first(query, "dish_id", ""))
                res = {"success": bool(d), "dish": d} if d else {"success": False, "error": "Dish not found."}
            elif route == "gym":
                res = eng.get_gym_summary(day, acct)
            elif route == "sync_status":
                res = eng.get_health_sync_status(day, acct)
            elif route == "report":
                res = eng.get_daily_health_report(day, acct)
            elif route == "eligibility":
                res = eng.evaluate_youtube_health_eligibility(day, acct)
            elif route == "goal":
                res = eng.evaluate_daily_activity_goal(day, acct)
            elif route == "settings":
                res = eng.get_settings(acct)
            elif route == "exception":
                res = eng.get_daily_health_exception(day, acct)
            elif route == "assistant/session":
                res = {"success": True, "session": eng.get_guided_assistant_session(_first(query, "session_id"), acct)}
            elif route == "mifitness/report":
                res = eng.get_mifitness_daily_report(day, acct)
            elif route == "sweatcoin/report":
                res = eng.get_sweatcoin_daily_report(day, acct)
            elif route == "navigation/profiles":
                res = eng.get_navigation_profiles()
            elif route == "dish/photo":
                with handler.db._connect() as conn:
                    row = conn.execute(
                        "SELECT file_path FROM health_dish_photos WHERE photo_id = ? AND account_id = ?",
                        (_first(query, "photo_id", ""), acct),
                    ).fetchone()
                fp = Path(row["file_path"]) if row else None
                if not fp or not fp.exists():
                    handler._send_json({"success": False, "error": "Photo not found."}, status=404)
                    return True
                raw = fp.read_bytes()
                handler.send_response(200)
                handler.send_header("Content-Type", "image/png" if raw[:4] == b"\x89PNG" else "image/jpeg")
                handler.send_header("Content-Length", str(len(raw)))
                handler.send_header("Cache-Control", "private, no-store")
                handler.end_headers()
                handler.wfile.write(raw)
                return True
            else:
                handler._send_json({"success": False, "error": "Unknown health route."}, status=404)
                return True
            res = dict(res) if isinstance(res, dict) else {"data": res}
            res.setdefault("success", True)
            handler._send_json(_public(res))
            return True

        # ---- POST ----
        if route == "settings":
            res = {"success": True, "settings": eng.update_settings(body, acct)}
        elif route == "dish/create":
            res = eng.create_dish(body.get("meal_slot"), body.get("dish_name"), body.get("ingredients_text", ""),
                                  body.get("cooking_method", ""), body.get("serving_info", ""), day, acct, body.get("dish_id"))
        elif route == "dish/photo":
            res = eng.capture_dish_photo(
                dish_id=body.get("dish_id", ""),
                view_angle=body.get("view_angle", ""),
                image_bytes=_decode_image(body),
                angle_pitch_deg=body.get("angle_pitch_deg"),
                camera_source=body.get("camera_source", "ANDROID_CAMERA"),
                captured_at=body.get("captured_at"),
                allow_retake=bool(body.get("retake", True)),
                meal_slot=body.get("meal_slot", "BREAKFAST"),
                dish_name=body.get("dish_name", "Registered Dish"),
                date_str=day,
                account_id=acct,
            )
        elif route == "dish/submit":
            photos_payload = []
            if "photos" in body and isinstance(body["photos"], list):
                for p in body["photos"]:
                    if isinstance(p, dict):
                        photos_payload.append({
                            "view_angle": p.get("view_angle", ""),
                            "image_bytes": _decode_image(p),
                            "angle_pitch_deg": p.get("angle_pitch_deg"),
                            "camera_source": p.get("camera_source", "ANDROID_CAMERA"),
                            "captured_at": p.get("captured_at"),
                        })
            res = eng.submit_dish_for_analysis(
                dish_id=body.get("dish_id", ""),
                photos=photos_payload if photos_payload else None,
                meal_slot=body.get("meal_slot", "BREAKFAST"),
                dish_name=body.get("dish_name", "Registered Dish"),
                date_str=day,
                account_id=acct,
            )
        elif route == "dish/confirm":
            res = eng.confirm_or_correct_dish(
                body.get("dish_id", ""), body.get("confirmed_dish_name"),
                body.get("corrected_weight_grams_low"), body.get("corrected_weight_grams_high"),
                body.get("corrected_calories_low"), body.get("corrected_calories_high"),
                body.get("corrected_protein_low"), body.get("corrected_protein_high"),
                body.get("corrected_carbs_low"), body.get("corrected_carbs_high"),
                body.get("corrected_fat_low"), body.get("corrected_fat_high"),
                body.get("corrected_fiber_low"), body.get("corrected_fiber_high"))
        elif route == "dish/recalculate":
            res = eng.recalculate_dish_nutrition(
                dish_id=body.get("dish_id", ""),
                corrected_dish_name=body.get("corrected_dish_name"),
                piece_count=body.get("piece_count"),
                ingredients_text=body.get("ingredients_text"),
                cooking_method=body.get("cooking_method"),
                calibration_override=body.get("calibration_override"),
                account_id=acct,
            )
        elif route == "dish/delete":
            res = eng.delete_dish(body.get("dish_id", ""), acct)
        elif route == "dinner/skip":
            res = eng.mark_dinner_skipped(body.get("reason", ""), day, acct)
        elif route == "gemini/retry":
            res = eng.retry_queued_gemini_analyses(acct)
        elif route == "workout":
            allowed = (
                "exercise_name", "exercise_category", "sets", "repetitions", "weight_kg", "duration_minutes",
                "active_calories_burned", "start_time", "end_time", "rest_interval_seconds", "training_type",
                "notes", "source_type", "source_record_id", "workout_id", "distance_km", "speed_kmh",
                "calories_source", "completion_status", "device_id", "ai_validation_status", "session_id",
                "expected_version",
            )
            res = eng.record_workout(date_str=day, account_id=acct, **{k: body[k] for k in allowed if k in body})
        elif route in ("sweatcoin/sync", "sweatcoin/compare"):
            res = eng.evaluate_sweatcoin_activity_comparison(
                date_str=day,
                account_id=acct,
                today_steps=body.get("today_steps"),
                today_sweatcoins=body.get("today_sweatcoins"),
            )
        elif route == "sync/offline":
            res = eng.process_offline_sync_batch(body.get("records") or [], account_id=acct)
        elif route == "sync/ingest":
            res = eng.ingest_health_connect_records(
                body.get("records") or [], bool(body.get("health_connect_connected", True)),
                bool(body.get("google_fit_installed", False)), day, acct)
        elif route == "sync/google_fit":
            res = eng.sync_google_fit_data(body.get("records"), body.get("health_connect_connected"),
                                           bool(body.get("google_fit_installed", True)), day, acct)
        elif route == "assistant/start":
            res = eng.start_guided_assistant(bool(body.get("consent_granted", False)),
                                             bool(body.get("screen_capture_permission_granted", False)),
                                             bool(body.get("send_screenshots_to_gemini", False)), day, acct)
        elif route == "assistant/capture":
            res = eng.advance_or_capture_guided_step(body.get("session_id", ""), body.get("step_id"),
                                                     body.get("ocr_text", ""), _decode_image(body) or None)
        elif route == "assistant/confirm":
            res = eng.confirm_guided_assistant_import(body.get("session_id", ""))
        elif route == "assistant/stop":
            res = eng.stop_guided_assistant(body.get("session_id"), acct, body.get("reason", "STOPPED"))
        elif route == "exception":
            res = eng.set_daily_health_exception(body.get("exception_type", "NONE"), body.get("reason", ""), day, acct)
        elif route == "mifitness/capture":
            res = eng.save_mifitness_screenshot(
                report_id=body.get("report_id", ""),
                screen_category=body.get("screen_category", ""),
                image_bytes=_decode_image(body),
                account_id=acct,
                date_str=day,
                source_package=body.get("source_package", "com.xiaomi.wearable"),
                captured_at=body.get("captured_at"),
                expected_sha256=body.get("sha256"),
            )
        elif route == "mifitness/unavailable":
            res = eng.mark_mifitness_screen_unavailable(
                report_id=body.get("report_id", ""),
                screen_category=body.get("screen_category", ""),
                reason=body.get("reason", ""),
                account_id=acct,
                date_str=day,
            )
        elif route == "mifitness/submit":
            res = eng.submit_mifitness_daily_report(
                report_id=body.get("report_id", ""),
                account_id=acct,
                date_str=day,
                allow_partial=bool(body.get("allow_partial", True)),
            )
        elif route == "sweatcoin/capture":
            res = eng.save_sweatcoin_screenshot(
                report_id=body.get("report_id", ""),
                screen_category=body.get("screen_category", ""),
                image_bytes=_decode_image(body),
                account_id=acct,
                date_str=day,
                source_package=body.get("source_package", "in.sweatco.app"),
                captured_at=body.get("captured_at"),
                expected_sha256=body.get("sha256"),
            )
        elif route == "sweatcoin/unavailable":
            res = eng.mark_sweatcoin_screen_unavailable(
                report_id=body.get("report_id", ""),
                screen_category=body.get("screen_category", ""),
                reason=body.get("reason", ""),
                account_id=acct,
                date_str=day,
            )
        elif route == "sweatcoin/submit":
            res = eng.submit_sweatcoin_daily_report(
                report_id=body.get("report_id", ""),
                account_id=acct,
                date_str=day,
                allow_partial=bool(body.get("allow_partial", True)),
            )
        elif route == "recovery/analyze":
            res = eng.analyze_health_recovery(
                application=body.get("application", "MI_FITNESS"),
                expected_step=body.get("expected_step", ""),
                expected_page=body.get("expected_page", ""),
                last_action=body.get("last_action", ""),
                visible_texts=body.get("visible_texts") or [],
                navigation_history=body.get("navigation_history") or [],
                error_message=body.get("error_message"),
                image_bytes=_decode_image(body),
                account_id=acct,
            )
        else:
            handler._send_json({"success": False, "error": "Unknown health route."}, status=404)
            return True

        ok = bool(res.get("success", True)) if isinstance(res, dict) else True
        handler._send_json(_public(res), status=200 if ok else 422)
    except ValueError as exc:
        handler._send_json({"success": False, "error": str(exc), "code": "INVALID_REQUEST"}, status=400)
    except Exception as exc:  # noqa: BLE001
        logger.exception("Health API failure on %s %s", method, path)
        handler._send_json({"success": False, "error": "Health request failed.", "detail": str(exc)}, status=500)
    return True


def read_json_body(handler: Any) -> Dict[str, Any]:
    size = int(handler.headers.get("Content-Length", "0") or 0)
    if not 0 <= size <= MAX_BODY_BYTES:
        raise ValueError("Request body too large")
    data = json.loads(handler.rfile.read(size) or b"{}") if size else {}
    if not isinstance(data, dict):
        raise ValueError("Request must be a JSON object")
    return data
