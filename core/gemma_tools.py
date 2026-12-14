"""
StrictRecords — Explicit Gemma Backend Tool Definitions & Strict Server Dispatcher
==================================================================================
Provides 15 structured JSON-schema tools callable by Gemma / Assistant clients.
Every tool verifies privileges, validates arguments strictly, executes only through
authoritative backend engines, writes audit logs, and enqueues Windows sync cleanly.
"""

from __future__ import annotations

import logging
import uuid
from typing import Any, Callable, Dict, List

logger = logging.getLogger("StrictRecords.GemmaTools")

GEMMA_TOOL_SCHEMAS: List[Dict[str, Any]] = [
    {"name": "activate_gym_mode", "privilege": "GYM_MODE_ACTIVATE", "description": "Check Gym policy/schedule/lives/window and activate Gym Mode directly.", "parameters": {"gym_activity_id": "string?", "evidence_id": "string?"}},
    {"name": "book_exam_slot", "privilege": "EXAM_SLOT_BOOK", "description": "Create or book a validated exam slot.", "parameters": {"date": "YYYY-MM-DD", "start_time": "HH:MM", "end_time": "HH:MM", "title": "string"}},
    {"name": "book_travel", "privilege": "TRAVEL_BOOK", "description": "Create a validated travel booking with schedule adjustment.", "parameters": {"date": "YYYY-MM-DD", "origin": "string", "destination": "string"}},
    {"name": "book_movie", "privilege": "MOVIE_BOOK", "description": "Create a validated movie slot booking.", "parameters": {"date": "YYYY-MM-DD", "start_time": "HH:MM", "end_time": "HH:MM", "title": "string"}},
    {"name": "analyse_booking_proof", "privilege": "BOOKING_PROOF_ANALYSE", "description": "Analyze attached travel/movie/exam ticket proof.", "parameters": {"kind": "EXAM|TRAVEL|MOVIE", "evidence_id": "string?"}},
    {"name": "adjust_schedule", "privilege": "SCHEDULE_AUTO_ADJUST", "description": "Auto-adjust daily schedule around verified booking.", "parameters": {"date": "YYYY-MM-DD", "reason": "string"}},
    {"name": "validate_evidence", "privilege": "PROOF_VALIDATE", "description": "Validate submitted proof image using configured vision pipeline.", "parameters": {"evidence_id": "string", "category": "string"}},
    {"name": "claim_eligible_points", "privilege": "POINTS_CLAIM", "description": "Claim points strictly for server-validated eligible proof.", "parameters": {"evidence_id": "string"}},
    {"name": "get_points_balance", "privilege": "POINTS_RETRIEVE", "description": "Retrieve authoritative earned & daily points balance.", "parameters": {}},
    {"name": "get_coin_balance", "privilege": "COINS_RETRIEVE", "description": "Retrieve authoritative Coins wallet balance.", "parameters": {}},
    {"name": "change_bath_schedule", "privilege": "BATH_SCHEDULE_CHANGE", "description": "Reschedule Bath 1 or Bath 2 timing within policy rules.", "parameters": {"occurrence": "1|2", "new_time": "HH:MM", "reason": "string"}},
    {"name": "request_schedule_change", "privilege": "DAILY_SCHEDULE_CHANGE", "description": "Modify daily schedule item with valid reason.", "parameters": {"activity_id": "string?", "title": "string", "new_time": "HH:MM", "reason": "string"}},
    {"name": "mark_travel_slot", "privilege": "TRAVEL_SLOT_CHANGE", "description": "Mark the current hour or a specified hourly schedule slot (HH:MM or 0-23) as Travel (EXCUSED) so hourly proof is excused without altering completed/missed history.", "parameters": {"date": "TODAY|TOMORROW|YYYY-MM-DD?", "hour": "int?", "proposed_time": "HH:MM?", "reason": "string?"}},
    {"name": "get_schedule", "privilege": "SCHEDULE_RETRIEVE", "description": "Retrieve today's and/or tomorrow's scheduled activities and check conflicts for a proposed time window.", "parameters": {"date": "TODAY|TOMORROW|BOTH|YYYY-MM-DD?", "proposed_start": "HH:MM?", "proposed_end": "HH:MM?"}},
    {"name": "evaluate_social_unlock", "privilege": "UNLOCK_REASON_VALIDATE", "description": "Validate user justification for temporary social or music app unlock (< 20 min, max 2/day per category).", "parameters": {"target": "YOUTUBE|INSTAGRAM|SPOTIFY|SAMSUNG_MUSIC|YT_MUSIC", "reason": "string", "duration_minutes": "int?"}},
    {"name": "create_temporary_entitlement", "privilege": "SOCIAL_MEDIA_TEMP_UNLOCK", "description": "Create scoped temporary app entitlement (< 20 min, max 2/day per category) after justification validation.", "parameters": {"target": "YOUTUBE|INSTAGRAM|SPOTIFY|SAMSUNG_MUSIC|YT_MUSIC", "reason": "string", "duration_minutes": "int"}},
    {"name": "get_request_status", "privilege": None, "description": "Retrieve proof sync status, active temporary entitlements, or assistant request status.", "parameters": {"request_id": "string?"}},
]

TOOL_ALIASES: Dict[str, str] = {
    "activate_gym": "activate_gym_mode",
    "book_exam": "book_exam_slot",
    "analyze_booking_proof": "analyse_booking_proof",
    "claim_points": "claim_eligible_points",
    "get_points": "get_points_balance",
    "get_coins": "get_coin_balance",
    "update_bath_timings": "change_bath_schedule",
    "change_travel_slot": "mark_travel_slot",
    "travel_slot_change": "mark_travel_slot",
    "set_travel_slot": "mark_travel_slot",
    "get_today_schedule": "get_schedule",
    "check_schedule": "get_schedule",
    "check_schedule_conflicts": "get_schedule",
    "unlock_social_app": "create_temporary_entitlement",
    "unlock_music_playback": "create_temporary_entitlement",
    "get_proof_sync_status": "get_request_status",
}


def list_tool_schemas() -> List[Dict[str, Any]]:
    return [dict(item) for item in GEMMA_TOOL_SCHEMAS]


def openai_tool_schemas() -> List[Dict[str, Any]]:
    """OpenAI-compatible function tool schemas for local Gemma 4 E4B tool calling."""
    out: List[Dict[str, Any]] = []
    for item in GEMMA_TOOL_SCHEMAS:
        props: Dict[str, Any] = {}
        required: List[str] = []
        for pname, pdesc in (item.get("parameters") or {}).items():
            is_opt = str(pdesc).endswith("?")
            ptype = "integer" if "int" in str(pdesc).lower() else "string"
            props[pname] = {"type": ptype, "description": str(pdesc)}
            if not is_opt:
                required.append(pname)
        out.append({
            "type": "function",
            "function": {
                "name": item["name"],
                "description": item["description"],
                "parameters": {
                    "type": "object",
                    "properties": props,
                    "required": required,
                },
            },
        })
    return out


def execute_tool(
    db: Any,
    restriction_mgr: Any,
    tool_name: str,
    arguments: Optional[Dict[str, Any]] = None,
    *,
    account_id: str = "user_lok",
    user_id: str = "local_device_owner",
    device_id: str = "android_phone",
    request_id: str = "",
) -> Dict[str, Any]:
    """Validate and execute one registered Gemma backend tool through authoritative services."""
    if db is None:
        return {"success": False, "error": "Authoritative backend database unavailable."}

    raw_name = str(tool_name or "").strip().lower()
    name = TOOL_ALIASES.get(raw_name, raw_name)
    args = dict(arguments or {})
    req_id = request_id or f"tool_{uuid.uuid4().hex[:12]}"
    spec = next((s for s in GEMMA_TOOL_SCHEMAS if s["name"] == name), None)
    if spec is None:
        return {"success": False, "error": f"Unknown Gemma tool: {raw_name}", "tool": raw_name}

    from core.gemma_privilege_ops import (
        activate_gym_mode_directly,
        adjust_or_change_daily_schedule,
        book_event_or_ticket,
        change_bath_timing,
        evaluate_and_apply_temp_social_unlock,
        get_schedule_overview,
        has_privilege,
        mark_hourly_slot_as_travel,
        retrieve_points_and_coins,
        validate_proof_and_claim_points,
    )
    from core.gemini_assistant_engine import list_requests

    priv = spec.get("privilege")
    if priv and not has_privilege(db, account_id, priv):
        return {
            "success": False,
            "approval_status": "DENIED",
            "tool": name,
            "request_id": req_id,
            "error": f"Privilege {priv} is disabled for this assistant identity.",
        }

    payload = dict(args)
    payload.setdefault("account_id", account_id)
    payload.setdefault("user_id", user_id)
    payload.setdefault("device_id", device_id)
    if "reason" in args and "message" not in payload:
        payload["message"] = str(args["reason"])

    if name == "activate_gym_mode":
        return activate_gym_mode_directly(
            db, restriction_mgr, payload, account_id=account_id, user_id=user_id, device_id=device_id, request_id=req_id
        )

    if name in ("book_exam_slot", "book_travel", "book_movie", "analyse_booking_proof"):
        kind = {
            "book_exam_slot": "EXAM",
            "book_travel": "TRAVEL",
            "book_movie": "MOVIE",
            "analyse_booking_proof": str(args.get("kind") or "TRAVEL").upper(),
        }[name]
        return book_event_or_ticket(
            db, kind, payload, account_id=account_id, user_id=user_id, device_id=device_id, request_id=req_id
        )

    if name in ("validate_evidence", "claim_eligible_points"):
        return validate_proof_and_claim_points(
            db, payload, account_id=account_id, user_id=user_id, device_id=device_id, request_id=req_id
        )

    if name in ("get_points_balance", "get_coin_balance"):
        bal = retrieve_points_and_coins(db, restriction_mgr, account_id=account_id)
        return {"success": True, "tool": name, "request_id": req_id, **bal}

    if name == "change_bath_schedule":
        return change_bath_timing(
            db, payload, account_id=account_id, user_id=user_id, device_id=device_id, request_id=req_id
        )

    if name in ("adjust_schedule", "request_schedule_change"):
        return adjust_or_change_daily_schedule(
            db, payload, account_id=account_id, user_id=user_id, device_id=device_id, request_id=req_id
        )

    if name == "mark_travel_slot":
        return mark_hourly_slot_as_travel(
            db, payload, account_id=account_id, user_id=user_id, device_id=device_id, request_id=req_id
        )

    if name == "get_schedule":
        return get_schedule_overview(db, payload, account_id=account_id)

    if name in ("evaluate_social_unlock", "create_temporary_entitlement"):
        target = str(args.get("target") or args.get("target_app") or ("SPOTIFY" if raw_name == "unlock_music_playback" else "YOUTUBE")).upper()
        dur_raw = args.get("duration_minutes")
        dur_val = int(dur_raw) if dur_raw is not None and str(dur_raw).strip() != "" else None
        return evaluate_and_apply_temp_social_unlock(
            db, restriction_mgr, payload,
            account_id=account_id, user_id=user_id, device_id=device_id, request_id=req_id,
            target_app=target, duration_minutes=dur_val,
        )

    if name == "get_request_status":
        items = list_requests(db, account_id=account_id, limit=int(args.get("limit") or 20))
        from core.service_health_matrix import list_pending_windows_sync
        pending_sync = list_pending_windows_sync(db, account_id=account_id)
        target_id = str(args.get("request_id") or "").strip()
        if target_id:
            match = next((x for x in items if x.get("request_id") == target_id), None)
            return {"success": match is not None, "tool": name, "request": match, "requests": items, "pending_windows_sync": pending_sync}
        return {"success": True, "tool": name, "requests": items, "pending_windows_sync": pending_sync}

    return {"success": False, "error": f"Unhandled tool: {name}"}
