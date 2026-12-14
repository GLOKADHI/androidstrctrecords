"""Authenticated API bridge for StrictRecords notification preferences and delivery history."""

from __future__ import annotations

import json
import re
from typing import Any, Dict


DEFAULT_SETTINGS: Dict[str, Any] = {
    "preferences": {
        "channels": {"push": True, "email": False, "sms": False},
        "categories": {},
        "dailyDigest": {"enabled": False, "time": "20:00", "timezone": "Asia/Kolkata"},
        "quietHours": {"enabled": False, "start": "22:00", "end": "07:00"},
        "allowCriticalOutsideQuietHours": False,
    },
    "contact": {"email": "", "email_verified": False, "phone_e164": "", "phone_verified": False, "sms_opt_in": False},
}


def _read_body(handler: Any) -> Dict[str, Any]:
    length = min(32_768, max(0, int(handler.headers.get("Content-Length", "0") or 0)))
    raw = handler.rfile.read(length).decode("utf-8") if length else "{}"
    value = json.loads(raw or "{}")
    if not isinstance(value, dict):
        raise ValueError("Expected a JSON object.")
    return value


def _client(handler: Any) -> Any:
    return getattr(handler, "firebase_sync_client", None)


def _safe_function_error(result: Dict[str, Any]) -> str:
    raw = str(result.get("error") or result.get("message") or "Notification backend is unavailable.")
    raw = re.sub(r"https?://\S+", "", raw)
    return raw[:240]


def dispatch(handler: Any, method: str, path: str, qs: Dict[str, Any]) -> bool:
    if path == "/api/notification-settings" and method == "GET":
        cli = _client(handler)
        if not cli or not cli.is_configured():
            handler._send_json({**DEFAULT_SETTINGS, "backend": "firebase_not_configured", "provider_status": {}})
            return True
        settings = cli.call_notification_function("getNotificationSettings", {})
        status = cli.call_notification_function("getNotificationDeliveryStatus", {})
        if not settings.get("success"):
            handler._send_json({**DEFAULT_SETTINGS, "backend": "functions_unavailable", "provider_status": {}, "error": _safe_function_error(settings)})
            return True
        data = settings.get("data") or {}
        handler._send_json({
            "success": True,
            "backend": "deployed",
            "preferences": data.get("preferences") or DEFAULT_SETTINGS["preferences"],
            "contact": data.get("contact") or DEFAULT_SETTINGS["contact"],
            "provider_status": status.get("data") or {},
        })
        return True

    if path == "/api/notification-delivery-history" and method == "GET":
        cli = _client(handler)
        if not cli or not cli.is_configured():
            handler._send_json({"success": False, "events": [], "error": "Firebase notification delivery is not configured."}, status=503)
            return True
        limit = 100
        try:
            limit = max(1, min(100, int((qs.get("limit") or [100])[0])))
        except (TypeError, ValueError):
            pass
        channel = str((qs.get("channel") or [""])[0]).strip().lower()
        category = str((qs.get("category") or [""])[0]).strip().lower()
        events = cli.get_notification_delivery_history(limit=limit)
        if channel:
            events = [item for item in events if str(item.get("channel") or "").lower() == channel]
        if category:
            events = [item for item in events if str(item.get("category") or "").lower() == category]
        handler._send_json({"success": True, "events": events})
        return True

    if method != "POST" or not path.startswith("/api/notification-settings/"):
        return False

    cli = _client(handler)
    if not cli or not cli.is_configured():
        handler._send_json({"success": False, "error": "Sign in to Firebase on Windows before saving notification settings."}, status=503)
        return True
    try:
        body = _read_body(handler)
    except (ValueError, UnicodeDecodeError) as exc:
        handler._send_json({"success": False, "error": str(exc)}, status=400)
        return True

    function_by_path = {
        "/api/notification-settings/save": "updateNotificationSettings",
        "/api/notification-settings/send-email-code": "sendEmailVerificationCode",
        "/api/notification-settings/send-sms-code": "sendSmsVerificationCode",
        "/api/notification-settings/verify-code": "verifyNotificationContactCode",
        "/api/notification-settings/opt-out-sms": "optOutSmsNotifications",
    }
    function_name = function_by_path.get(path)
    if not function_name:
        handler._send_json({"success": False, "error": "Unknown notification settings action."}, status=404)
        return True
    if path.endswith("/save"):
        contact = body.get("contact") if isinstance(body.get("contact"), dict) else {}
        email = str(contact.get("email") or "").strip().lower()
        phone = str(contact.get("phone_e164") or "").strip()
        if email and not re.fullmatch(r"[^\s@]+@[^\s@]+\.[^\s@]+", email):
            handler._send_json({"success": False, "error": "Enter a valid email address."}, status=400)
            return True
        if phone and not re.fullmatch(r"\+[1-9]\d{7,14}", phone):
            handler._send_json({"success": False, "error": "Use E.164 format, for example +919876543210."}, status=400)
            return True
    result = cli.call_notification_function(function_name, body)
    if result.get("success"):
        handler._send_json({"success": True, "data": result.get("data") or {}})
    else:
        handler._send_json({"success": False, "error": _safe_function_error(result), "code": result.get("code", "BACKEND_UNAVAILABLE")}, status=503)
    return True
