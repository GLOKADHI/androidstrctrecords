"""
StrictRecords — Family Mode REST API Handler
Provides JSON endpoints for Android APK, Windows Desktop EXE, and dashboard coordination.
"""

from __future__ import annotations

import json
from datetime import datetime, timedelta
from typing import Any, Dict
from zoneinfo import ZoneInfo

from core.family_mode_schedule import FamilyModeSchedule, dt_to_iso, dt_to_ms, now_ist

IST = ZoneInfo("Asia/Kolkata")


def read_json_body(handler) -> Dict[str, Any]:
    try:
        length = int(handler.headers.get("Content-Length") or 0)
        if length <= 0:
            return {}
        raw = handler.rfile.read(length)
        return json.loads(raw.decode("utf-8"))
    except Exception:
        return {}


def send_response(handler, status_code: int, data: Dict[str, Any]) -> None:
    body = json.dumps(data, indent=2, ensure_ascii=False).encode("utf-8")
    handler.send_response(status_code)
    handler.send_header("Content-Type", "application/json; charset=utf-8")
    handler.send_header("Content-Length", str(len(body)))
    handler.send_header("Access-Control-Allow-Origin", "*")
    handler.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
    handler.send_header("Access-Control-Allow-Headers", "Content-Type, Authorization")
    handler.end_headers()
    handler.wfile.write(body)


def dispatch(handler, method: str, path: str, qs: Dict[str, Any], body: Optional[Dict[str, Any]] = None) -> bool:
    """
    Dispatches /api/family_mode/* routes.
    Returns True if handled, False otherwise.
    """
    if not path.startswith("/api/family_mode/"):
        return False

    subpath = path[len("/api/family_mode/"):].rstrip("/")
    valid_get = {"state", "history"}
    valid_post = {"create", "activate_immediate", "heartbeat", "interrupt", "complete", "cancel", "microphone"}
    if (method == "GET" and subpath not in valid_get) or (method == "POST" and subpath not in valid_post) or (method not in ("GET", "POST")):
        return False

    db = getattr(handler, "db", None) or getattr(handler.server, "db", None)
    if not db:
        send_response(handler, 500, {"success": False, "error": "Database handle unavailable"})
        return True

    req_body = body if body is not None else (read_json_body(handler) if method == "POST" else {})
    client_addr = getattr(handler, "client_address", None)
    if client_addr:
        client_ip = str(client_addr[0])
        is_local = client_ip in {"127.0.0.1", "::1", "::ffff:127.0.0.1", "localhost"} or (
            client_ip.startswith("192.168.") or client_ip.startswith("10.") or client_ip.startswith("100.") or client_ip.startswith("172.")
        )
        if not is_local:
            headers = getattr(handler, "headers", {}) or {}
            dev_id = str(headers.get("X-Device-Id") or req_body.get("device_id") or "")
            auth = str(headers.get("Authorization") or "")
            token = auth[7:].strip() if auth.lower().startswith("bearer ") else ""
            token = token or str(req_body.get("device_token") or "")
            if not (dev_id and token and hasattr(db, "validate_device_credential") and db.validate_device_credential(dev_id, token)):
                send_response(handler, 403, {"success": False, "error": "Family Mode API requires local loopback or a paired device token."})
                return True

    engine = FamilyModeSchedule(db)

    try:
        # GET endpoints
        if method == "GET":
            account_id = (qs.get("account_id") or ["user_lok"])[0]

            if subpath == "state":
                now = now_ist()
                active = engine.get_current_active_session(account_id, now)
                next_sched = engine.get_next_scheduled_session(account_id, now)
                pc_id = (qs.get("pc_device_id") or ["windows_lok_pc"])[0]
                pc_state = engine.get_device_state(account_id, pc_id)

                now_ms = dt_to_ms(now)
                remaining_ms = 0
                if active:
                    remaining_ms = max(0, active["end_ms"] - now_ms)

                send_response(handler, 200, {
                    "success": True,
                    "account_id": account_id,
                    "current_time": dt_to_iso(now),
                    "current_time_ms": now_ms,
                    "has_active_session": active is not None,
                    "active_session": active,
                    "next_scheduled_session": next_sched,
                    "remaining_ms": remaining_ms,
                    "pc_state": pc_state,
                })
                return True

            elif subpath == "history":
                limit = int((qs.get("limit") or ["50"])[0])
                sessions = engine.list_sessions(account_id, limit)
                send_response(handler, 200, {
                    "success": True,
                    "account_id": account_id,
                    "sessions": sessions,
                })
                return True

            elif subpath.startswith("session/"):
                session_id = subpath[len("session/"):]
                session = engine.get_session(session_id)
                if not session:
                    send_response(handler, 404, {"success": False, "error": f"Session {session_id} not found"})
                else:
                    send_response(handler, 200, {"success": True, "session": session})
                return True

        # POST endpoints
        elif method == "POST":
            account_id = req_body.get("account_id") or "user_lok"

            if subpath == "create":
                start_iso = req_body.get("start_time")
                end_iso = req_body.get("end_time")
                if not start_iso or not end_iso:
                    send_response(handler, 400, {"success": False, "error": "Missing start_time or end_time"})
                    return True

                dur = req_body.get("duration_minutes")
                desc = req_body.get("description", "")
                mic_req = req_body.get("microphone_requirement", "REQUIRED")
                pc_id = req_body.get("pc_device_id", "windows_lok_pc")
                pc_name = req_body.get("pc_device_name", "Lok PC")
                pc_mon = bool(req_body.get("pc_monitoring_enabled", True))
                is_imm = bool(req_body.get("is_immediate", False))

                session = engine.create_session(
                    account_id=account_id,
                    start_time_iso=start_iso,
                    end_time_iso=end_iso,
                    duration_minutes=dur,
                    description=desc,
                    microphone_requirement=mic_req,
                    pc_device_id=pc_id,
                    pc_device_name=pc_name,
                    pc_monitoring_enabled=pc_mon,
                    is_immediate=is_imm,
                )
                send_response(handler, 201, {"success": True, "session": session})
                return True

            elif subpath == "activate_immediate":
                dur = int(req_body.get("duration_minutes") or 60)
                now = now_ist()
                start_iso = dt_to_iso(now)
                end_iso = dt_to_iso(now + timedelta(minutes=dur))
                desc = req_body.get("description", "Immediate Family Time")
                mic_req = req_body.get("microphone_requirement", "REQUIRED")
                pc_id = req_body.get("pc_device_id", "windows_lok_pc")
                pc_name = req_body.get("pc_device_name", "Lok PC")
                pc_mon = bool(req_body.get("pc_monitoring_enabled", True))

                session = engine.create_session(
                    account_id=account_id,
                    start_time_iso=start_iso,
                    end_time_iso=end_iso,
                    duration_minutes=dur,
                    description=desc,
                    microphone_requirement=mic_req,
                    pc_device_id=pc_id,
                    pc_device_name=pc_name,
                    pc_monitoring_enabled=pc_mon,
                    is_immediate=True,
                    now=now,
                )
                send_response(handler, 201, {"success": True, "session": session})
                return True

            elif subpath == "heartbeat":
                dev_id = req_body.get("device_id") or "windows_lok_pc"
                dev_type = req_body.get("device_type", "WINDOWS_PC")
                idle_sec = float(req_body.get("idle_seconds") or 0.0)
                proc_name = req_body.get("active_process", "")
                win_title = req_body.get("window_title", "")
                status = req_body.get("status", "RUNNING")

                engine.record_heartbeat(
                    account_id=account_id,
                    device_id=dev_id,
                    device_type=dev_type,
                    idle_seconds=idle_sec,
                    active_process=proc_name,
                    window_title=win_title,
                    status=status,
                )

                # Return active session if any so PC monitor stays synchronized
                active = engine.get_current_active_session(account_id)
                send_response(handler, 200, {
                    "success": True,
                    "has_active_session": active is not None,
                    "active_session": active,
                })
                return True

            elif subpath == "interrupt":
                session_id = req_body.get("session_id")
                if not session_id:
                    # Look up currently active session
                    active = engine.get_current_active_session(account_id)
                    if not active:
                        send_response(handler, 400, {"success": False, "error": "No active session to interrupt"})
                        return True
                    session_id = active["session_id"]

                ts = req_body.get("timestamp") or dt_to_iso(now_ist())
                proc = req_body.get("process_name", "")
                title = req_body.get("window_title", "")
                pid = int(req_body.get("pid") or 0)
                idle = float(req_body.get("idle_seconds") or 0.0)
                pc_id = req_body.get("pc_device_id", "")
                pc_name = req_body.get("pc_device_name", "")
                reason = req_body.get("reason", "Interactive PC activity detected")

                result = engine.record_pc_activity_interruption(
                    session_id=session_id,
                    event_timestamp=ts,
                    process_name=proc,
                    window_title=title,
                    pid=pid,
                    idle_seconds=idle,
                    pc_device_id=pc_id,
                    pc_device_name=pc_name,
                    reason=reason,
                )
                send_response(handler, 200, {"success": True, **result})
                return True

            elif subpath == "complete":
                session_id = req_body.get("session_id")
                if not session_id:
                    active = engine.get_current_active_session(account_id)
                    if not active:
                        send_response(handler, 400, {"success": False, "error": "No active session to complete"})
                        return True
                    session_id = active["session_id"]

                result = engine.complete_session(session_id)
                send_response(handler, 200, {"success": True, **result})
                return True

            elif subpath == "cancel":
                session_id = req_body.get("session_id")
                reason = req_body.get("reason", "User cancelled Family Mode")
                if not session_id:
                    active = engine.get_current_active_session(account_id)
                    if not active:
                        send_response(handler, 400, {"success": False, "error": "No active session to cancel"})
                        return True
                    session_id = active["session_id"]

                result = engine.cancel_session(session_id, reason)
                send_response(handler, 200, {"success": True, **result})
                return True

            elif subpath == "microphone":
                session_id = req_body.get("session_id")
                status = req_body.get("status")
                if not session_id or not status:
                    send_response(handler, 400, {"success": False, "error": "Missing session_id or status"})
                    return True

                ok = engine.update_microphone_status(session_id, status)
                send_response(handler, 200, {"success": ok, "microphone_status": status})
                return True

    except Exception as exc:
        send_response(handler, 400, {"success": False, "error": str(exc)})
        return True

    return False
