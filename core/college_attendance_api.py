"""College / Exam Attendance API endpoints for Windows EXE and paired Android APK."""
from __future__ import annotations

import base64
import binascii
import json
from datetime import datetime
from typing import Any, Dict, Optional
from urllib.parse import parse_qs, urlsplit

from core.college_attendance_engine import CollegeAttendanceStore, get_attendance_deadline, now_ist

MAX_EVIDENCE_BODY = 80 * 1024 * 1024  # 80 MB for multiple high-res photos + attachments
LOOPBACK = {"127.0.0.1", "::1", "::ffff:127.0.0.1"}


def dispatch(handler, method: str, path: str, query: Dict[str, list[str]], body: Optional[Dict[str, Any]] = None) -> bool:
    if not path.startswith("/api/prebooking/college/"):
        return False

    body = body or {}

    try:
        # Determine account and device
        account = "user_lok"
        device = "windows_pc"

        if handler.client_address[0] in LOOPBACK:
            account = str(body.get("account_id") or (query.get("account_id", ["user_lok"])[0]))
        else:
            auth = handler.headers.get("Authorization", "")
            payload = dict(body)
            payload["device_id"] = handler.headers.get("X-Device-Id", "") or body.get("device_id", "") or query.get("device_id", [""])[0]
            payload["device_token"] = auth[7:] if auth.lower().startswith("bearer ") else body.get("device_token", "")
            dev, acc = handler._get_authenticated_request_device(payload)
            if not dev or not acc:
                raise PermissionError("A paired device credential is required")
            account = acc
            device = dev

        store = CollegeAttendanceStore(handler.db)

        if method == "POST" and path == "/api/prebooking/college/claim":
            # Ingest evidence
            attendance_date = str(body.get("attendance_date", "")).strip()
            if not attendance_date:
                raise ValueError("Attendance date is required (YYYY-MM-DD)")

            attendance_mode = str(body.get("attendance_mode", "EXAM")).strip().upper()
            claimed_start = str(body.get("claimed_start", "")).strip()
            claimed_end = str(body.get("claimed_end", "")).strip()
            if not claimed_start or not claimed_end:
                raise ValueError("Claimed arrival and departure times are required")

            # Photos
            p1_obj = body.get("photo_1")
            p2_obj = body.get("photo_2")
            if not isinstance(p1_obj, dict) or not isinstance(p2_obj, dict):
                raise ValueError("Two location photographs are required (photo_1 and photo_2)")

            p1_b64 = p1_obj.get("data_base64", "")
            p2_b64 = p2_obj.get("data_base64", "")
            if not p1_b64 or not p2_b64:
                raise ValueError("Photographs must contain image data")

            p1_bytes = base64.b64decode(p1_b64, validate=True)
            p2_bytes = base64.b64decode(p2_b64, validate=True)

            ann_bytes = None
            ann_meta = None
            ann_obj = body.get("announcement")
            if isinstance(ann_obj, dict) and ann_obj.get("data_base64"):
                ann_bytes = base64.b64decode(ann_obj.get("data_base64", ""), validate=True)
                ann_meta = {
                    "filename": ann_obj.get("filename", "announcement_email.png"),
                    "text": ann_obj.get("text", "")
                }

            booking_id = body.get("booking_id")
            is_retrospective = bool(body.get("is_retrospective", False))
            retrospective_reason = body.get("retrospective_reason")
            place_id = str(body.get("place_id") or body.get("verified_place_id") or "").strip()
            place_category = str(body.get("place_category") or "COLLEGE").strip().upper()
            evidence_capture_mode = str(
                body.get("evidence_capture_mode")
                or ("RETROSPECTIVE_SUBMITTED" if is_retrospective else "LIVE_CAPTURED")
            ).strip().upper()
            require_registered_place = bool(body.get("require_registered_place", True))

            claim = store.create_claim(
                account_id=account,
                attendance_date=attendance_date,
                attendance_mode=attendance_mode,
                claimed_start=claimed_start,
                claimed_end=claimed_end,
                photo_1_raw=p1_bytes,
                photo_1_meta=p1_obj,
                photo_2_raw=p2_bytes,
                photo_2_meta=p2_obj,
                announcement_raw=ann_bytes,
                announcement_meta=ann_meta,
                booking_id=booking_id,
                is_retrospective=is_retrospective,
                retrospective_reason=retrospective_reason,
                place_id=place_id,
                place_category=place_category,
                evidence_capture_mode=evidence_capture_mode,
                require_registered_place=require_registered_place,
            )
            handler._send_json(claim)
            return True

        elif method == "GET" and path == "/api/prebooking/college/claims":
            claims = store.list_claims(account)
            handler._send_json({"success": True, "claims": claims, "account_id": account})
            return True

        elif method == "GET" and path == "/api/prebooking/college/claim":
            claim_id = query.get("claim_id", [""])[0]
            if not claim_id:
                raise ValueError("claim_id query parameter is required")
            claim = store.get_claim(claim_id)
            if not claim:
                handler._send_json({"success": False, "error": "Claim not found"}, status=404)
                return True
            handler._send_json({"success": True, "claim": claim})
            return True

        elif method == "GET" and path == "/api/prebooking/college/deadline":
            target_date = query.get("date", [now_ist().strftime("%Y-%m-%d")])[0]
            deadline_info = get_attendance_deadline(target_date)
            handler._send_json({"success": True, **deadline_info})
            return True

        elif method == "POST" and path == "/api/prebooking/college/session/start":
            res = store.start_session(
                account_id=account,
                place_id=str(body.get("place_id") or body.get("verified_place_id") or "").strip(),
                place_name=str(body.get("place_name") or "").strip(),
                started_at_ms=int(body["started_at_ms"]) if body.get("started_at_ms") is not None else None,
                attendance_date=str(body.get("attendance_date") or "").strip() or None,
                timezone_id=str(body.get("timezone_id") or body.get("timezone") or "Asia/Kolkata").strip(),
                session_id=str(body.get("session_id") or "").strip() or None,
                gps_state=str(body.get("gps_state") or "AUTHORIZED").strip(),
                now_ms=int(body["now_ms"]) if body.get("now_ms") is not None else None,
            )
            handler._send_json(res)
            return True

        elif method == "POST" and path == "/api/prebooking/college/session/gps-state":
            res = store.update_gps_state(
                account_id=account,
                session_id=str(body.get("session_id") or "").strip(),
                gps_state=str(body.get("gps_state") or ""),
                now_ms=int(body["now_ms"]) if body.get("now_ms") is not None else None,
            )
            handler._send_json(res)
            return True

        elif method == "POST" and path == "/api/prebooking/college/checkpoint/complete":
            res = store.complete_checkpoint(
                account_id=account,
                session_id=str(body.get("session_id") or "").strip(),
                checkpoint_id=str(body.get("checkpoint_id") or "").strip(),
                evidence_id=str(body.get("evidence_id") or "").strip(),
                submission_status=str(body.get("submission_status") or body.get("status") or "SUBMITTED").strip(),
                points_awarded=int(body.get("points_awarded") or 0),
                approval_verified=bool(body.get("approval_verified", False)),
                now_ms=int(body["now_ms"]) if body.get("now_ms") is not None else None,
            )
            handler._send_json(res)
            return True

        elif method == "POST" and path == "/api/prebooking/college/session/end":
            res = store.end_session(
                account_id=account,
                session_id=str(body.get("session_id") or "").strip(),
                end_status=str(body.get("end_status") or body.get("status") or "COMPLETED").strip(),
                now_ms=int(body["now_ms"]) if body.get("now_ms") is not None else None,
            )
            handler._send_json(res)
            return True

        elif method == "GET" and path == "/api/prebooking/college/session/status":
            res = store.get_session_status(
                account_id=account,
                session_id=query.get("session_id", [""])[0].strip(),
                attendance_date=query.get("attendance_date", [query.get("date", [""])[0]])[0].strip() or None,
                now_ms=int(query["now_ms"][0]) if query.get("now_ms") and query["now_ms"][0] else None,
            )
            handler._send_json(res)
            return True

        else:
            handler._send_json({"success": False, "error": f"Unknown college attendance endpoint: {path}"}, status=404)
            return True

    except PermissionError as e:
        handler._send_json({"success": False, "error": str(e)}, status=403)
        return True
    except (ValueError, KeyError, TypeError, binascii.Error) as e:
        handler._send_json({"success": False, "error": str(e)}, status=400)
        return True
    except Exception as e:
        handler._send_json({"success": False, "error": f"Internal error in college attendance API: {str(e)}"}, status=500)
        return True
