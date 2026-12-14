"""Authenticated REST endpoints for AI-reviewed Bath schedule changes."""
from __future__ import annotations

import json
from urllib.parse import parse_qs, urlparse

from core.bath_rescheduling import BathReschedulingService
from core.gym_daily_decision import GymDecisionError


def _send(handler, status: int, value: dict) -> None:
    raw = json.dumps(value, ensure_ascii=False).encode("utf-8")
    handler.send_response(status)
    handler.send_header("Content-Type", "application/json; charset=utf-8")
    handler.send_header("Content-Length", str(len(raw)))
    handler.end_headers()
    handler.wfile.write(raw)


def _body(handler) -> dict:
    size = int(handler.headers.get("Content-Length") or 0)
    if size <= 0 or size > 64 * 1024:
        raise ValueError("Invalid Bath rescheduling request size")
    if handler.headers.get("Content-Type", "").split(";", 1)[0].strip() != "application/json":
        raise ValueError("Expected a JSON Bath rescheduling request")
    parsed = json.loads(handler.rfile.read(size).decode("utf-8"))
    if not isinstance(parsed, dict):
        raise ValueError("Expected a JSON request object")
    return parsed


def dispatch(handler, method: str, path: str, query: dict | None = None, body: dict | None = None) -> bool:
    if not path.startswith("/api/bath/reschedule"):
        return False
    query = query or parse_qs(urlparse(getattr(handler, "path", path)).query)
    try:
        principal = handler._gym_principal(body or {})
        if body and body.get("account_id") and body["account_id"] != principal.account_id:
            raise PermissionError("The Bath request belongs to a different authenticated account")
        service = BathReschedulingService(handler.db)
        if method == "POST" and path == "/api/bath/reschedule/request":
            request_body = body if body is not None else _body(handler)
            if request_body.get("account_id") and request_body["account_id"] != principal.account_id:
                raise PermissionError("The Bath request belongs to a different authenticated account")
            result = service.submit(
                request_body, account=principal.account_id, actor=principal.actor_id,
                device_id=principal.device_id,
            )
            _send(handler, 200, {"success": True, "request": result})
            return True
        if method == "GET" and path == "/api/bath/reschedule/request":
            request_id = (query.get("request_id") or [""])[0]
            date = (query.get("date") or [""])[0]
            if request_id:
                result = service.get_request(principal.account_id, request_id)
                if result is None:
                    _send(handler, 404, {"success": False, "error": "Bath rescheduling request not found"})
                else:
                    _send(handler, 200, {"success": True, "request": result})
            elif date:
                _send(handler, 200, {"success": True, "requests": service.list_requests(principal.account_id, date)})
            else:
                raise ValueError("Provide request_id or date")
            return True
        _send(handler, 404, {"success": False, "error": "Unknown Bath rescheduling endpoint"})
        return True
    except GymDecisionError as error:
        _send(handler, error.status, {"success": False, "code": error.code, "error": str(error)})
        return True
    except PermissionError as error:
        _send(handler, 403, {"success": False, "code": "UNAUTHORIZED", "error": str(error)})
        return True
    except (ValueError, TypeError, KeyError, json.JSONDecodeError) as error:
        _send(handler, 400, {"success": False, "code": "INVALID_REQUEST", "error": str(error)})
        return True
