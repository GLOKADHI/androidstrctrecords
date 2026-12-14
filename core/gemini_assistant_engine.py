"""Authoritative Intent Classification, Policy Validation, Action Execution & Permission Request Engine for StrictRecords Gemini Help."""

from __future__ import annotations

import json
import logging
import re
import sqlite3
import time
import uuid
from datetime import datetime
from typing import Any, Callable, Dict, List, Optional, Tuple
from zoneinfo import ZoneInfo

logger = logging.getLogger("StrictRecords.GeminiAssistant")
IST = ZoneInfo("Asia/Kolkata")

INTENT_CATEGORIES = (
    "GYM_MODE_REQUEST",
    "MUSIC_PLAYBACK_REQUEST",
    "INSTAGRAM_UNLOCK_REQUEST",
    "YOUTUBE_UNLOCK_REQUEST",
    "MARKETPLACE_PACKAGE_PURCHASE",
    "TEMPORARY_PERMISSION_REQUEST",
    "EXAM_BOOKING_REQUEST",
    "TRAVEL_BOOKING_REQUEST",
    "MOVIE_BOOKING_REQUEST",
    "BATH_TIMING_CHANGE_REQUEST",
    "DAILY_SCHEDULE_CHANGE_REQUEST",
    "TRAVEL_SLOT_CHANGE_REQUEST",
    "SCHEDULE_QUERY_REQUEST",
    "PROOF_VALIDATION_AND_CLAIM_REQUEST",
    "UNLOCK_STATUS_QUERY",
    "ELIGIBILITY_QUERY",
    "POINTS_AND_COINS_QUERY",
    "GENERAL_HELP",
)

SUPPORTED_DURATION_RE = re.compile(r"\b(\d{1,3})\s*(?:min|mins|minute|minutes|m)\b", re.IGNORECASE)


def _now_ms() -> int:
    return int(time.time() * 1000)


def _now_ist() -> datetime:
    return datetime.now(IST)


def ensure_tables(db: Any) -> None:
    if db is None:
        return
    with db._connect() as conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gemini_assistant_requests (
                request_id TEXT PRIMARY KEY,
                user_id TEXT NOT NULL,
                account_id TEXT NOT NULL DEFAULT 'user_lok',
                device_id TEXT NOT NULL DEFAULT '',
                session_id TEXT NOT NULL DEFAULT '',
                intent_category TEXT NOT NULL,
                action_type TEXT NOT NULL,
                requested_target TEXT NOT NULL DEFAULT '',
                requested_duration_minutes INTEGER,
                package_id TEXT NOT NULL DEFAULT '',
                explanation TEXT NOT NULL DEFAULT '',
                policy_result TEXT NOT NULL DEFAULT '',
                approval_status TEXT NOT NULL DEFAULT 'PREVIEW',
                decision_reason TEXT NOT NULL DEFAULT '',
                idempotency_key TEXT NOT NULL DEFAULT '',
                transaction_id TEXT NOT NULL DEFAULT '',
                purchase_id TEXT NOT NULL DEFAULT '',
                metadata_json TEXT NOT NULL DEFAULT '{}',
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER,
                decided_by TEXT NOT NULL DEFAULT '',
                decided_at_ms INTEGER
            )
            """
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_ga_req_user_time ON gemini_assistant_requests(user_id, created_at_ms DESC)"
        )
        conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_ga_req_status ON gemini_assistant_requests(account_id, approval_status, updated_at_ms DESC)"
        )
        conn.commit()


def _parse_duration_minutes(text: str) -> Optional[int]:
    m = SUPPORTED_DURATION_RE.search(text or "")
    if not m:
        return None
    val = int(m.group(1))
    return val if 1 <= val <= 240 else None


def classify_intent(message: str, context: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
    """Deterministically classifies a natural-language user message into one of the 10 supported intents."""
    raw = (message or "").strip()
    low = raw.lower()
    dur = _parse_duration_minutes(raw)

    mentions_gym = any(k in low for k in ("gym", "workout", "fitness mode", "exercise mode"))
    mentions_music = any(k in low for k in ("music", "spotify", "song", "songs", "audio playback", "jiosaavn", "gaana"))
    mentions_ig = any(k in low for k in ("instagram", "insta", "ig ")) or low.endswith(" ig")
    mentions_yt = any(k in low for k in ("youtube", "yt ")) or low.endswith(" yt")
    mentions_combo = "combo" in low or (mentions_ig and mentions_yt)
    mentions_coins_pkg = any(k in low for k in ("coin", "coins", "package", "marketplace", "buy", "purchase", "pass", "spend"))

    # Privileged booking, schedule, bath & proof-claim signals
    mentions_exam = "exam" in low and any(k in low for k in ("book", "slot", "schedule", "tomorrow", "today", "am", "pm", "hall ticket", "announcement"))
    mentions_travel_slot = any(
        p in low
        for p in (
            "travel slot",
            "mark it as travel",
            "mark as travel",
            "mark this hour as travel",
            "mark this slot as travel",
            "going for travel",
            "slot to travel",
            "excuse this hour for travel",
            "convert to travel",
            "change slot to travel",
        )
    ) or (
        "travel" in low
        and any(k in low for k in ("slot", "this hour", "current hour", "mark ", "mark it", "going for"))
        and not any(k in low for k in ("train", "bus", "flight", "pnr", "ticket", "book my travel"))
    )
    mentions_travel = (
        not mentions_travel_slot
        and any(k in low for k in ("train", "bus", "flight", "travel"))
        and any(k in low for k in ("book", "ticket", "pnr", "schedule", "tomorrow", "today", "adjust", "confirm"))
    )
    mentions_movie = any(k in low for k in ("movie", "cinema", "showtime", "theatre", "theater")) and any(k in low for k in ("book", "ticket", "adjust", "schedule", "pm", "am", "show"))
    mentions_bath = "bath" in low and any(
        k in low
        for k in (
            "move", "change", "shift", "timing", "am", "pm", "reschedule",
            "early", "earlier", "late", "later", "now", "going for a bath",
            "going to bath", "taking a bath", "take a bath", "bathing",
        )
    )
    mentions_proof_claim = any(
        k in low
        for k in (
            "validate my",
            "claim my points",
            "claim points",
            "check my hydration",
            "analyse my workout",
            "analyze my workout",
            "update my points",
            "validate proof",
            "validate attendance",
            "submitting proof",
            "submit proof",
            "uploading proof",
            "upload proof",
            "gym proof",
            "workout proof",
            "proof for gym",
            "proof for travel",
            "proof for hydration",
            "proof for college",
            "proof for study",
            "check my latest proof",
            "check latest proof",
            "validate this photo",
            "validate attached",
            "analyze this attached proof",
            "analyse this attached proof",
        )
    )
    mentions_sched_change = (
        any(k in low for k in ("move my", "shift my", "change today's schedule", "change my schedule", "adjust my schedule", "reschedule my", "change slot", "change my slot"))
        and not mentions_bath and not mentions_exam and not mentions_movie and not mentions_travel and not mentions_travel_slot
    )
    mentions_sched_query = (
        (
            any(k in low for k in ("today's schedule", "tomorrow's schedule", "todays schedule", "tomorrows schedule", "today schedule", "tomorrow schedule", "check schedule", "show my schedule", "check my schedule", "schedule conflicts", "check conflicts", "what is my schedule"))
            or ("schedule" in low and any(k in low for k in ("check", "show", "today", "tomorrow", "list", "view", "what")))
        )
        and not mentions_sched_change and not mentions_travel_slot and not mentions_bath
    )

    if mentions_exam:
        return {"intent_category": "EXAM_BOOKING_REQUEST", "target": "EXAM", "duration_minutes": dur, "needs_clarification": False}
    if mentions_travel_slot:
        return {"intent_category": "TRAVEL_SLOT_CHANGE_REQUEST", "target": "TRAVEL_SLOT", "duration_minutes": dur, "needs_clarification": False}
    if mentions_travel:
        return {"intent_category": "TRAVEL_BOOKING_REQUEST", "target": "TRAVEL", "duration_minutes": dur, "needs_clarification": False}
    if mentions_movie:
        return {"intent_category": "MOVIE_BOOKING_REQUEST", "target": "MOVIE", "duration_minutes": dur, "needs_clarification": False}
    if mentions_bath:
        return {"intent_category": "BATH_TIMING_CHANGE_REQUEST", "target": "BATH", "duration_minutes": dur, "needs_clarification": False}
    if mentions_proof_claim:
        return {"intent_category": "PROOF_VALIDATION_AND_CLAIM_REQUEST", "target": "PROOF_CLAIM", "duration_minutes": dur, "needs_clarification": False}
    if mentions_sched_change:
        return {"intent_category": "DAILY_SCHEDULE_CHANGE_REQUEST", "target": "SCHEDULE", "duration_minutes": dur, "needs_clarification": False}
    if mentions_sched_query:
        return {"intent_category": "SCHEDULE_QUERY_REQUEST", "target": "SCHEDULE", "duration_minutes": dur, "needs_clarification": False}

    mentions_evidence_help = (
        any(k in low for k in ("proof", "evidence", "submission", "upload", "streak", "mi fitness", "qr pairing"))
        and not (mentions_gym or mentions_music or mentions_ig or mentions_yt or "coin" in low or "permission" in low or "unlock" in low)
    )
    if mentions_evidence_help:
        return {"intent_category": "GENERAL_HELP", "target": "", "duration_minutes": dur, "needs_clarification": False}

    mentions_status = any(
        k in low
        for k in (
            "what happened",
            "did my",
            "was my gym",
            "was my request",
            "was my purchase",
            "was my permission",
            "status of",
            "pending request",
            "request status",
            "request history",
            "my request",
            "still locked",
            "why is my",
            "why can't",
            "why cant",
        )
    )
    mentions_temp_reason = any(
        k in low
        for k in (
            "temporary",
            "exception",
            "urgent",
            "educational",
            "study video",
            "lecture",
            "tutorial",
            "because",
            "reason:",
            "need to reply",
            "need to respond",
            "need to watch",
            "need to contact",
            "college message",
            "project",
            "travel group",
            "request temporary",
        )
    )
    mentions_eligibility = any(k in low for k in ("eligible", "eligibility", "qualify", "when can i", "how can i unlock", "why unavailable"))
    mentions_unlock_verb = any(k in low for k in ("unlock", "open", "access", "watch", "play", "listen", "allow", "activate", "start", "turn on", "enable", "request"))

    target = ""
    if mentions_combo:
        target = "SOCIAL_COMBO"
    elif mentions_ig:
        target = "INSTAGRAM"
    elif mentions_yt:
        target = "YOUTUBE"
    elif mentions_music:
        target = "MUSIC"
    elif mentions_gym:
        target = "GYM_MODE"

    # 1. Explicit status / history questions about prior requests or current locks
    if any(k in low for k in ("what happened to my", "did my", "was my", "pending request", "request history", "check my request")):
        return {"intent_category": "UNLOCK_STATUS_QUERY", "target": target, "duration_minutes": dur, "needs_clarification": False}

    # 2. Coins / Points balances, history, losses & conversion rule questions
    if (any(
            k in low
            for k in (
                "how many coins", "coin balance", "coins do i have", "coins do i need",
                "coins are available", "points balance", "convert points", "my coins",
                "my points", "check points", "check coins", "check my points", "check my coins",
                "points and coins", "coins and points", "why no points", "no points",
                "my balance", "my score", "current score", "today's points", "todays points",
                "how many points", "points do i have", "points history", "lose points",
                "lost points", "earn today", "earned today", "show my points",
            )
        )
            and not mentions_ig and not mentions_yt and "buy" not in low and "purchase" not in low):
        return {"intent_category": "POINTS_AND_COINS_QUERY", "target": target or "COINS", "duration_minutes": dur, "needs_clarification": False}

    # 3. Why still locked / eligibility queries
    if (any(k in low for k in ("why is my", "still locked", "why can't", "why cant")) or mentions_eligibility) and not any(k in low for k in ("buy", "purchase", "activate")):
        if mentions_status and not target:
            return {"intent_category": "UNLOCK_STATUS_QUERY", "target": target, "duration_minutes": dur, "needs_clarification": False}
        return {"intent_category": "ELIGIBILITY_QUERY", "target": target, "duration_minutes": dur, "needs_clarification": False}

    # 4. Marketplace Coin purchase explicitly requested
    if mentions_coins_pkg and (mentions_ig or mentions_yt or mentions_combo or "marketplace" in low or "package" in low):
        if not target and ("buy" in low or "purchase" in low):
            return {
                "intent_category": "MARKETPLACE_PACKAGE_PURCHASE",
                "target": "",
                "duration_minutes": dur,
                "needs_clarification": True,
                "clarification_prompt": "Which Marketplace pass would you like to inspect or purchase: YouTube (15m), Instagram (15m), or Social Combo (15m each)?",
            }
        return {"intent_category": "MARKETPLACE_PACKAGE_PURCHASE", "target": target, "duration_minutes": dur, "needs_clarification": False}

    # 5. Temporary permission requests explicitly phrased
    if mentions_temp_reason and (mentions_ig or mentions_yt or mentions_music or "access" in low or "permission" in low):
        if not target:
            return {
                "intent_category": "TEMPORARY_PERMISSION_REQUEST",
                "target": "",
                "duration_minutes": dur,
                "needs_clarification": True,
                "clarification_prompt": "Which application are you requesting temporary access for (Instagram, YouTube, or Music)?",
            }
        return {"intent_category": "TEMPORARY_PERMISSION_REQUEST", "target": target, "duration_minutes": dur, "needs_clarification": False}

    # 6. Domain-specific intents
    if mentions_gym and (mentions_unlock_verb or "workout" in low or "gym mode" in low or "go to the gym" in low):
        return {"intent_category": "GYM_MODE_REQUEST", "target": "GYM_MODE", "duration_minutes": dur, "needs_clarification": False}

    if mentions_music:
        return {"intent_category": "MUSIC_PLAYBACK_REQUEST", "target": "MUSIC", "duration_minutes": dur, "needs_clarification": False}

    if mentions_ig:
        return {"intent_category": "INSTAGRAM_UNLOCK_REQUEST", "target": "INSTAGRAM", "duration_minutes": dur, "needs_clarification": False}

    if mentions_yt:
        return {"intent_category": "YOUTUBE_UNLOCK_REQUEST", "target": "YOUTUBE", "duration_minutes": dur, "needs_clarification": False}

    # 7. Ambiguous unlock / mode request without target
    if any(k in low for k in ("unlock", "activate", "permission", "exception")) and not any(k in low for k in ("proof", "evidence", "upload", "sync", "streak", "badge")):
        return {
            "intent_category": "ELIGIBILITY_QUERY",
            "target": "",
            "duration_minutes": dur,
            "needs_clarification": True,
            "clarification_prompt": "What would you like to request or unlock (Gym Mode, Music playback, Instagram, or YouTube)?",
        }

    return {"intent_category": "GENERAL_HELP", "target": target, "duration_minutes": dur, "needs_clarification": False}


def _extract_runtime_flags(db: Any, restriction_mgr: Any, account_id: str, client_ctx: Optional[Dict[str, Any]]) -> Dict[str, Any]:
    """Collects authoritative points, strict session, exam, family mode, and hard blockers."""
    ctx = client_ctx if isinstance(client_ctx, dict) else {}
    summary = ctx.get("screen_summary") if isinstance(ctx.get("screen_summary"), dict) else {}

    score = 0
    required_score = 80
    if restriction_mgr is not None:
        try:
            pts = restriction_mgr.get_points_status() or {}
            score = int(pts.get("current_score", 0) or 0)
            required_score = int(pts.get("required_score", 80) or 80)
        except Exception:
            pass
    elif "verified_points" in summary:
        score = int(summary.get("verified_points") or 0)

    strict_phase = str(ctx.get("strict_session_phase") or summary.get("session_phase") or "IDLE").upper()
    strict_running = summary.get("strict_session_running")
    strict_active = (strict_phase == "FOCUS_ACTIVE") and (strict_running is not False)
    if restriction_mgr is not None:
        try:
            if getattr(restriction_mgr, "strict_session_active", False) or getattr(restriction_mgr, "focus_session_active", False):
                strict_active = True
                strict_phase = "FOCUS_ACTIVE"
        except Exception:
            pass

    from core.coins_marketplace_engine import CoinsMarketplaceEngine
    mkt = CoinsMarketplaceEngine(db)
    hard_blocker = mkt._is_hard_restriction_active(account_id)
    wallet = mkt.get_coin_wallet(account_id)
    products = mkt.list_products(include_inactive=False)
    purchases = mkt.list_purchases(account_id)

    blocker = None
    if strict_active:
        blocker = "STRICT_SESSION_FOCUS"
    elif hard_blocker:
        blocker = hard_blocker

    return {
        "score": score,
        "required_score": required_score,
        "strict_phase": strict_phase,
        "strict_active": strict_active,
        "hard_blocker": blocker,
        "wallet": wallet,
        "products": products,
        "purchases": purchases,
        "marketplace": mkt,
    }


def _find_active_temp_permission(db: Any, account_id: str, target_key: str) -> Optional[Dict[str, Any]]:
    if db is None:
        return None
    ensure_tables(db)
    now_ms = _now_ms()
    norm = (target_key or "").strip().upper()
    with db._connect() as conn:
        rows = conn.execute(
            """
            SELECT * FROM gemini_assistant_requests
            WHERE account_id = ? AND action_type = 'TEMPORARY_PERMISSION_REQUEST'
              AND approval_status = 'APPROVED'
            ORDER BY decided_at_ms DESC
            """,
            (account_id,),
        ).fetchall()
        for r in rows:
            d = dict(r)
            exp = int(d.get("expires_at_ms") or 0)
            if exp > 0 and now_ms >= exp:
                conn.execute(
                    "UPDATE gemini_assistant_requests SET approval_status = 'EXPIRED', updated_at_ms = ? WHERE request_id = ?",
                    (now_ms, d["request_id"]),
                )
                conn.commit()
                continue
            rt = str(d.get("requested_target") or "").upper()
            # Scoped matching only: approving SPOTIFY must never unlock SAMSUNG_MUSIC or other apps
            if rt == norm:
                return d
    return None


def _save_request_record(
    db: Any,
    *,
    request_id: str,
    user_id: str,
    account_id: str,
    device_id: str,
    session_id: str,
    intent_category: str,
    action_type: str,
    requested_target: str,
    requested_duration_minutes: Optional[int],
    package_id: str,
    explanation: str,
    policy_result: str,
    approval_status: str,
    decision_reason: str = "",
    idempotency_key: str = "",
    transaction_id: str = "",
    purchase_id: str = "",
    metadata: Optional[Dict[str, Any]] = None,
    expires_at_ms: Optional[int] = None,
) -> Dict[str, Any]:
    ensure_tables(db)
    now_ms = _now_ms()
    meta_json = json.dumps(metadata or {}, ensure_ascii=False)
    with db._connect() as conn:
        conn.execute(
            """
            INSERT INTO gemini_assistant_requests (
                request_id, user_id, account_id, device_id, session_id,
                intent_category, action_type, requested_target, requested_duration_minutes,
                package_id, explanation, policy_result, approval_status, decision_reason,
                idempotency_key, transaction_id, purchase_id, metadata_json,
                created_at_ms, updated_at_ms, expires_at_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(request_id) DO UPDATE SET
                action_type = excluded.action_type,
                requested_target = excluded.requested_target,
                requested_duration_minutes = excluded.requested_duration_minutes,
                package_id = excluded.package_id,
                explanation = excluded.explanation,
                policy_result = excluded.policy_result,
                approval_status = excluded.approval_status,
                decision_reason = excluded.decision_reason,
                idempotency_key = CASE WHEN excluded.idempotency_key != '' THEN excluded.idempotency_key ELSE gemini_assistant_requests.idempotency_key END,
                transaction_id = CASE WHEN excluded.transaction_id != '' THEN excluded.transaction_id ELSE gemini_assistant_requests.transaction_id END,
                purchase_id = CASE WHEN excluded.purchase_id != '' THEN excluded.purchase_id ELSE gemini_assistant_requests.purchase_id END,
                metadata_json = excluded.metadata_json,
                updated_at_ms = excluded.updated_at_ms,
                expires_at_ms = COALESCE(excluded.expires_at_ms, gemini_assistant_requests.expires_at_ms)
            """,
            (
                request_id, user_id, account_id, device_id, session_id,
                intent_category, action_type, requested_target, requested_duration_minutes,
                package_id, explanation, policy_result, approval_status, decision_reason,
                idempotency_key, transaction_id, purchase_id, meta_json,
                now_ms, now_ms, expires_at_ms,
            ),
        )
        conn.commit()
        row = conn.execute("SELECT * FROM gemini_assistant_requests WHERE request_id = ?", (request_id,)).fetchone()
        return _hydrate_request_row(dict(row))


def _hydrate_request_row(d: Dict[str, Any]) -> Dict[str, Any]:
    try:
        d["metadata"] = json.loads(d.pop("metadata_json") or "{}")
    except Exception:
        d["metadata"] = {}
    return d


def list_requests(db: Any, account_id: str = "user_lok", limit: int = 50) -> List[Dict[str, Any]]:
    if db is None:
        return []
    ensure_tables(db)
    now_ms = _now_ms()
    with db._connect() as conn:
        conn.execute(
            """
            UPDATE gemini_assistant_requests
            SET approval_status = 'EXPIRED', updated_at_ms = ?
            WHERE account_id = ? AND approval_status = 'APPROVED' AND expires_at_ms IS NOT NULL AND expires_at_ms > 0 AND expires_at_ms <= ?
            """,
            (now_ms, account_id, now_ms),
        )
        conn.commit()
        rows = conn.execute(
            "SELECT * FROM gemini_assistant_requests WHERE account_id = ? ORDER BY created_at_ms DESC LIMIT ?",
            (account_id, max(1, min(200, int(limit)))),
        ).fetchall()
        return [_hydrate_request_row(dict(r)) for r in rows]


def _pick_scheduled_gym_activity(db: Any, account_id: str, today: str) -> Optional[Dict[str, Any]]:
    with db._connect() as conn:
        rows = conn.execute(
            """
            SELECT activity_id, title, window_start, window_end, status
            FROM scheduled_activities
            WHERE account_id = ? AND date = ? AND type = 'GYM' AND is_enabled = 1
            ORDER BY window_start ASC
            """,
            (account_id, today),
        ).fetchall()
    for r in rows:
        if r["status"] in ("SCHEDULED", "UPCOMING", "NOTIFIED", "OPEN", "BOOKED", "RESERVED"):
            return dict(r)
    return dict(rows[0]) if rows else None


def _build_package_options(products: List[Dict[str, Any]], scope_filter: Optional[str], available_coins: int, coin_debt: int) -> List[Dict[str, Any]]:
    opts: List[Dict[str, Any]] = []
    for prod in products:
        scopes = [str(s).upper() for s in (prod.get("app_scopes") or [])]
        if scope_filter and scope_filter != "SOCIAL_COMBO" and scope_filter not in scopes:
            continue
        if scope_filter == "SOCIAL_COMBO" and len(scopes) < 2:
            continue
        price = int(prod.get("price_coins") or 0)
        dur_min = max(1, int(prod.get("duration_seconds_per_app") or 900) // 60)
        eligible = coin_debt == 0 and available_coins >= price
        opts.append(
            {
                "product_id": prod["product_id"],
                "name": prod["name"],
                "duration_minutes": dur_min,
                "price_coins": price,
                "available_coins": available_coins,
                "balance_after_purchase": available_coins - price if eligible else available_coins,
                "eligible": eligible,
                "app_scopes": scopes,
                "description": prod.get("description") or f"{dur_min} minutes on first use",
            }
        )
    return opts


def _complete_bath_timing_followup(payload: Dict[str, Any]) -> Dict[str, Any]:
    """Turn a time-only reply to Gemma's bath-time question into a policy tool request."""
    message = str(payload.get("message") or "").strip()
    history = payload.get("history")
    if not message or not isinstance(history, list):
        return payload

    try:
        from core.gemma_privilege_ops import _extract_date_from_text, _extract_times_from_text, _now_ist
    except Exception:
        return payload

    low = message.lower()
    is_now = any(word in low for word in ("now", "right now", "currently", "ippo", "ippove", "இப்போ"))
    times = _extract_times_from_text(message)
    if not times and not is_now:
        return payload

    # Only consume a follow-up when the immediately preceding assistant turn asked
    # specifically for the new bath time. This avoids interpreting unrelated times
    # elsewhere in a long chat as schedule changes.
    prior_assistant_index: Optional[int] = None
    for idx in range(len(history) - 1, -1, -1):
        item = history[idx]
        if not isinstance(item, dict) or str(item.get("role") or "").lower() != "assistant":
            continue
        text = str(item.get("content") or "").lower()
        if "bath" in text and any(k in text for k in ("what time", "which time", "reply with a time", "move bath")):
            prior_assistant_index = idx
            break
    if prior_assistant_index is None:
        return payload

    prior_user: Optional[str] = None
    for idx in range(prior_assistant_index - 1, -1, -1):
        item = history[idx]
        if isinstance(item, dict) and str(item.get("role") or "").lower() == "user":
            candidate = str(item.get("content") or "").strip()
            if classify_intent(candidate).get("intent_category") == "BATH_TIMING_CHANGE_REQUEST":
                prior_user = candidate
                break
    if not prior_user:
        return payload

    prior_low = prior_user.lower()
    occurrence = 2 if any(token in prior_low for token in ("bath 2", "bath2", "second bath", "bath two", "2nd bath")) else 1
    if is_now:
        target_dt = _now_ist()
        target_date = target_dt.strftime("%Y-%m-%d")
        target_time = target_dt.strftime("%H:%M")
    else:
        target_date = _extract_date_from_text(prior_user) or _now_ist().strftime("%Y-%m-%d")
        target_time = times[0]

    completed = dict(payload)
    completed.update({
        "message": f"Move Bath {occurrence} to {target_time} on {target_date}. Reason: {prior_user}",
        "occurrence": occurrence,
        "date": target_date,
        "new_time": target_time,
        "proposed_time": target_time,
        "reason": prior_user,
    })
    return completed


def evaluate_intent(
    db: Any,
    restriction_mgr: Any,
    payload: Dict[str, Any],
    model_evaluator: Optional[Callable[[str, str], Dict[str, Any]]] = None,
) -> Dict[str, Any]:
    """Evaluates user request against authoritative StrictRecords state & executes delegated privileges."""
    ensure_tables(db)
    user_id = str(payload.get("user_id") or "local_device_owner").strip()
    account_id = str(payload.get("account_id") or "user_lok").strip()
    device_id = str(payload.get("device_id") or "android_phone").strip()
    session_id = str(payload.get("session_id") or "").strip()
    message = str(payload.get("message") or "").strip()
    payload = _complete_bath_timing_followup(payload)
    message = str(payload.get("message") or message).strip()
    privileged_mode = bool(payload.get("privileged_mode", False))
    client_ctx = payload.get("context") if isinstance(payload.get("context"), dict) else {}

    cls = classify_intent(message, client_ctx)
    intent = cls["intent_category"]
    target = cls.get("target") or ""
    dur = cls.get("duration_minutes")
    req_id = f"act_req_{uuid.uuid4().hex[:12]}"

    # If the user explicitly attached a consented proof photo (or uploaded evidence_id) with a brief caption,
    # route straight to proof validation/claim instead of failing with 503 when LM Studio is stopped.
    raw_ev_id = str(payload.get("evidence_id") or payload.get("submission_id") or "").strip()
    has_valid_ev_id = bool(raw_ev_id) and "<" not in raw_ev_id and ">" not in raw_ev_id
    img_att = payload.get("image_attachment") if isinstance(payload.get("image_attachment"), dict) else None
    has_consented_img = bool(img_att and img_att.get("image_base64") and payload.get("user_image_consent_granted", True))
    if intent == "GENERAL_HELP" and (has_valid_ev_id or has_consented_img):
        intent = "PROOF_VALIDATION_AND_CLAIM_REQUEST"
        target = "PROOF_CLAIM"

    # ── Privileged Booking / Bath / Schedule / Proof-Claim Operations ─────────
    if intent in ("EXAM_BOOKING_REQUEST", "TRAVEL_BOOKING_REQUEST", "MOVIE_BOOKING_REQUEST"):
        from core.gemma_privilege_ops import book_event_or_ticket
        kind = intent.split("_")[0]
        res = book_event_or_ticket(
            db, kind, payload, account_id=account_id, user_id=user_id,
            device_id=device_id, request_id=req_id, model_evaluator=model_evaluator,
        )
        st = res.get("approval_status") or ("ACTIVATED" if res.get("success") else "DENIED")
        rows = [{"label": "Action", "value": f"{kind.title()} Booking"}]
        if res.get("booking_id"):
            rows.append({"label": "Booking ID", "value": str(res["booking_id"])})
        if res.get("confirmed_start"):
            rows.append({"label": "Schedule", "value": f"{res['confirmed_start']} → {res.get('confirmed_end')}"})
        if kind == "MOVIE":
            rows.append({"label": "QR detected", "value": "Yes" if res.get("has_qr_code") else "No (optional — verified text)"})
        if res.get("adjusted_slots"):
            rows.append({"label": "Schedule adjustments", "value": f"{len(res['adjusted_slots'])} slot(s) updated"})
        rows.append({"label": "Status", "value": st})
        card = {
            "card_type": f"{kind}_BOOKING",
            "title": f"{kind} BOOKING",
            "target": kind,
            "status_badge": st.replace("_", " ").title(),
            "approval_status": st,
            "policy_result": st,
            "request_id": req_id,
            "rows": rows,
            "actions": [],
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type=f"{kind}_BOOK", requested_target=kind,
            requested_duration_minutes=dur, package_id=str(res.get("booking_id") or ""), explanation=message,
            policy_result=st, approval_status=st, decision_reason=str(res.get("reply") or ""), metadata=res,
        )
        return {
            "success": True, "request_id": req_id, "intent_category": intent, "approval_status": st,
            "requires_confirmation": False, "reply": str(res.get("reply") or ""), "action_card": card, **res,
        }

    if intent == "BATH_TIMING_CHANGE_REQUEST":
        from core.gemma_privilege_ops import change_bath_timing
        res = change_bath_timing(
            db, payload, account_id=account_id, user_id=user_id,
            device_id=device_id, request_id=req_id, model_evaluator=model_evaluator,
        )
        st = res.get("approval_status") or ("ACTIVATED" if res.get("success") else "DENIED")
        rows = [{"label": "Action", "value": "Bath Timing Change"}, {"label": "Status", "value": st}]
        if res.get("new_start"):
            rows.append({"label": "Updated window", "value": f"{res['new_start']} → {res.get('new_end')}"})
        if res.get("schedule_version"):
            rows.append({"label": "Schedule version", "value": f"v{res['schedule_version']}"})
        card = {
            "card_type": "BATH_SCHEDULE_CHANGE",
            "title": "BATH TIMING CHANGE",
            "target": "BATH",
            "status_badge": st.replace("_", " ").title(),
            "approval_status": st,
            "policy_result": st,
            "request_id": req_id,
            "rows": rows,
            "actions": [],
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type="BATH_SCHEDULE_CHANGE", requested_target="BATH",
            requested_duration_minutes=30, package_id="", explanation=message,
            policy_result=st, approval_status=st, decision_reason=str(res.get("reply") or ""), metadata=res,
        )
        return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": st, "requires_confirmation": False, "reply": str(res.get("reply") or ""), "action_card": card, **res}

    if intent == "DAILY_SCHEDULE_CHANGE_REQUEST":
        from core.gemma_privilege_ops import adjust_or_change_daily_schedule
        res = adjust_or_change_daily_schedule(
            db, payload, account_id=account_id, user_id=user_id,
            device_id=device_id, request_id=req_id, model_evaluator=model_evaluator,
        )
        st = res.get("approval_status") or ("ACTIVATED" if res.get("success") else "DENIED")
        rows = [{"label": "Action", "value": "Daily Schedule Adjustment"}, {"label": "Status", "value": st}]
        if res.get("activity_id"):
            rows.append({"label": "Activity", "value": str(res["activity_id"])})
        if res.get("new_start"):
            rows.append({"label": "New time", "value": str(res["new_start"])})
        if res.get("schedule_version"):
            rows.append({"label": "Schedule version", "value": f"v{res['schedule_version']}"})
        card = {
            "card_type": "DAILY_SCHEDULE_CHANGE",
            "title": "SCHEDULE ADJUSTMENT",
            "target": "SCHEDULE",
            "status_badge": st.replace("_", " ").title(),
            "approval_status": st,
            "policy_result": st,
            "request_id": req_id,
            "rows": rows,
            "actions": [],
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type="DAILY_SCHEDULE_CHANGE", requested_target="SCHEDULE",
            requested_duration_minutes=None, package_id="", explanation=message,
            policy_result=st, approval_status=st, decision_reason=str(res.get("reply") or ""), metadata=res,
        )
        return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": st, "requires_confirmation": False, "reply": str(res.get("reply") or ""), "action_card": card, **res}

    if intent == "PROOF_VALIDATION_AND_CLAIM_REQUEST":
        from core.gemma_privilege_ops import validate_proof_and_claim_points
        res = validate_proof_and_claim_points(
            db, payload, account_id=account_id, user_id=user_id,
            device_id=device_id, request_id=req_id, model_evaluator=model_evaluator,
        )
        st = str(res.get("approval_status") or "PENDING_VALIDATION")
        tx_st = str(res.get("points_transaction_status") or "NOT_CREDITED")
        tx_id = str(res.get("transaction_id") or "")
        rows = [
            {"label": "Approval status", "value": st},
            {"label": "Points claim", "value": tx_st},
            {"label": "Points awarded", "value": f"+{int(res.get('points_awarded') or 0)} pts"},
        ]
        if tx_id:
            rows.append({"label": "Transaction ID", "value": tx_id})
        if "daily_score" in res:
            rows.append({"label": "Updated score", "value": f"{res['daily_score']} pts"})
        card = {
            "card_type": "PROOF_VALIDATION_CLAIM",
            "title": "PROOF VALIDATION & POINTS CLAIM",
            "target": "PROOF_CLAIM",
            "status_badge": f"{st} · {tx_st}".replace("_", " ").title(),
            "approval_status": st,
            "policy_result": st,
            "request_id": req_id,
            "transaction_id": tx_id,
            "rows": rows,
            "actions": [],
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type="PROOF_VALIDATE_AND_CLAIM", requested_target="PROOF_CLAIM",
            requested_duration_minutes=None, package_id=str(res.get("evidence_id") or res.get("submission_id") or ""),
            explanation=message, policy_result=st, approval_status=st, decision_reason=str(res.get("reply") or ""),
            transaction_id=tx_id, metadata=res,
        )
        return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": st, "requires_confirmation": False, "reply": str(res.get("reply") or ""), "action_card": card, **res}

    if intent == "TRAVEL_SLOT_CHANGE_REQUEST":
        from core.gemma_privilege_ops import mark_hourly_slot_as_travel
        res = mark_hourly_slot_as_travel(
            db,
            payload,
            account_id=account_id,
            user_id=user_id,
            device_id=device_id,
            request_id=req_id,
            model_evaluator=model_evaluator,
        )
        st = str(res.get("approval_status") or ("ACTIVATED" if res.get("success") else "DENIED"))
        rows = [{"label": "Action", "value": "Mark Hourly Slot as Travel"}]
        if res.get("date"):
            rows.append({"label": "Date", "value": str(res["date"])})
        if res.get("time_window"):
            rows.append({"label": "Slot window", "value": str(res["time_window"])})
        if res.get("schedule_version"):
            rows.append({"label": "Schedule version", "value": f"v{res['schedule_version']}"})
        if res.get("windows_sync_status"):
            rows.append({"label": "Windows sync", "value": str(res["windows_sync_status"])})
        rows.append({"label": "Status", "value": st})
        card = {
            "card_type": "TRAVEL_SLOT_CHANGE",
            "title": "TRAVEL SLOT UPDATE",
            "target": "TRAVEL_SLOT",
            "status_badge": "Approved and Saved" if st == "ACTIVATED" else st.replace("_", " ").title(),
            "approval_status": st,
            "policy_result": str(res.get("policy_result") or st),
            "request_id": req_id,
            "transaction_id": str(res.get("transaction_id") or res.get("audit_id") or ""),
            "backend_status": "ONLINE_SAVED" if res.get("success") else st,
            "windows_status": str(res.get("windows_sync_status") or "QUEUED"),
            "rows": rows,
            "actions": [],
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type="TRAVEL_SLOT_CHANGE", requested_target="TRAVEL_SLOT",
            requested_duration_minutes=60, package_id=str(res.get("activity_id") or ""), explanation=message,
            policy_result=str(res.get("policy_result") or st), approval_status=st,
            decision_reason=str(res.get("reply") or ""), transaction_id=str(res.get("audit_id") or ""), metadata=res,
        )
        return {
            "success": True,
            "request_id": req_id,
            "intent_category": intent,
            "approval_status": st,
            "requires_confirmation": False,
            "reply": str(res.get("reply") or ""),
            "action_card": card,
            **res,
        }

    if intent == "SCHEDULE_QUERY_REQUEST":
        from core.gemma_privilege_ops import get_schedule_overview
        res = get_schedule_overview(db, payload, account_id=account_id)
        rows = [{"label": "Dates checked", "value": ", ".join(res.get("dates") or [])}, {"label": "Total slots", "value": str(res.get("total_slots", 0))}]
        for d, items in (res.get("schedules") or {}).items():
            summary_line = ", ".join(f"{it['start_hhmm']} {it['title']} [{it['status']}]" for it in items[:4]) or "No slots"
            rows.append({"label": d, "value": summary_line})
        card = {
            "card_type": "SCHEDULE_OVERVIEW",
            "title": "SCHEDULE OVERVIEW",
            "target": "SCHEDULE",
            "status_badge": "Retrieved",
            "approval_status": "INFO_ONLY",
            "policy_result": "INFO_ONLY",
            "request_id": req_id,
            "backend_status": "ONLINE",
            "rows": rows,
            "actions": [],
        }
        return {
            "success": True,
            "request_id": req_id,
            "intent_category": intent,
            "approval_status": "INFO_ONLY",
            "requires_confirmation": False,
            "reply": str(res.get("reply") or ""),
            "action_card": card,
            **res,
        }

    if cls.get("needs_clarification"):
        return {
            "success": True,
            "request_id": req_id,
            "intent_category": intent,
            "approval_status": "NEEDS_CLARIFICATION",
            "requires_confirmation": False,
            "reply": cls.get("clarification_prompt") or "Which StrictRecords app or mode would you like to check?",
            "action_card": None,
        }

    rt = _extract_runtime_flags(db, restriction_mgr, account_id, client_ctx)
    wallet = rt["wallet"]
    available_coins = int(wallet.get("available_coins") or 0)
    coin_debt = int(wallet.get("coin_debt") or 0)
    score = rt["score"]
    req_score = rt["required_score"]
    blocker = rt["hard_blocker"]
    purchases = rt["purchases"]
    products = rt["products"]
    now_dt = _now_ist()
    today = now_dt.strftime("%Y-%m-%d")

    # ── 1. GYM MODE REQUEST ────────────────────────────────────────────────────
    if intent == "GYM_MODE_REQUEST":
        if privileged_mode:
            from core.gemma_privilege_ops import activate_gym_mode_directly
            res = activate_gym_mode_directly(
                db, restriction_mgr, payload,
                account_id=account_id, user_id=user_id, device_id=device_id, request_id=req_id,
            )
            st = res.get("approval_status") or ("ACTIVATED" if res.get("success") else "DENIED")
            win_sync = str(res.get("windows_sync_status") or "PENDING_WINDOWS_SYNC")
            ev_sum = res.get("evidence_summary") if isinstance(res.get("evidence_summary"), dict) else {}
            ev_label = (
                f"{ev_sum.get('upload_status', 'NONE')} · {ev_sum.get('analysis_status', 'NOT_RUN')}"
                if ev_sum.get("has_attachment")
                else "No photo attached · workout proof due by 8:30 PM"
            )
            gym_st = res.get("gym_state") if isinstance(res.get("gym_state"), dict) else {}
            lives = int(gym_st.get("lives_balance", 3))
            card = {
                "card_type": "GYM_MODE_REQUEST",
                "title": "GYM MODE ACTIVATION",
                "target": "GYM_MODE",
                "status_badge": "Activated" if st == "ACTIVATED" else "Not Activated",
                "approval_status": st,
                "policy_result": st,
                "backend_status": str(res.get("backend_status") or st),
                "windows_status": win_sync,
                "evidence_status": str(ev_sum.get("analysis_status") or "NONE"),
                "request_id": req_id,
                "transaction_id": str(res.get("transaction_id") or ""),
                "rows": [
                    {"label": "Eligibility", "value": "Eligible (Gym policy)" if st == "ACTIVATED" else "Not eligible under Gym policy"},
                    {"label": "Evidence", "value": ev_label},
                    {"label": "Backend Status", "value": "Activated (Shared Backend)" if st == "ACTIVATED" else "Not activated"},
                    {"label": "Windows Sync", "value": (
                        "Enforced on Windows PC" if win_sync == "ENFORCED"
                        else ("Pending Windows sync (queued)" if win_sync == "PENDING_WINDOWS_SYNC" else "Not required (not activated)")
                    )},
                    {"label": "Gym Lives & Cutoff", "value": f"{lives}/3 lives · Music until 8:30 PM"},
                    {"label": "Detail", "value": str(res.get("reply") or "")},
                ],
                "actions": [],
            }
            _save_request_record(
                db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
                intent_category=intent, action_type="ACTIVATE_GYM_MODE", requested_target="GYM_MODE",
                requested_duration_minutes=None, package_id="", explanation=message,
                policy_result=st, approval_status=st, decision_reason=str(res.get("reply") or ""),
                transaction_id=str(res.get("transaction_id") or ""), metadata=res,
            )
            return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": st, "requires_confirmation": False, "reply": str(res.get("reply") or ""), "action_card": card, **res}

        from core.gym_mode_engine import GymModeEngine
        gym_engine = GymModeEngine(db)
        gym_state = gym_engine.state(account_id)
        decision = gym_state.get("decision") or {}
        activity = _pick_scheduled_gym_activity(db, account_id, today)
        revision = int(decision.get("revision") or 0)
        lives = int(gym_state.get("lives_balance") or 0)
        is_active = bool(gym_state.get("is_active"))

        can_activate = False
        reason = gym_state.get("message") or "Checking Gym Mode schedule."
        if blocker in ("STRICT_SESSION_FOCUS", "EXAM_PROTECTION"):
            reason = f"Blocked while {blocker.replace('_', ' ').title()} is active."
        elif is_active:
            reason = f"Gym Mode is already active ({int(gym_state.get('remaining_seconds') or 0) // 60}m remaining)."
        elif activity:
            can_activate, msg = gym_engine.can_activate(activity["activity_id"], account_id=account_id)
            reason = "Gym planned and within activation window (5:00 PM – 8:30 PM). Workout proof required before deadline." if can_activate else msg
        elif decision.get("gym_planned") is True:
            reason = "Gym is marked planned today, but no enabled GYM activity slot was found in today's schedule."

        policy_result = "ALREADY_ACTIVE" if is_active else ("ELIGIBLE" if can_activate else "NOT_ELIGIBLE")
        status = "ACTIVATED" if is_active else ("PREVIEW" if can_activate else "DENIED")

        actions = []
        if can_activate and activity:
            actions.append({
                "action_id": "confirm_gym_activate",
                "action_type": "ACTIVATE_GYM_MODE",
                "label": "Confirm & Activate Gym Mode",
                "style": "PRIMARY",
                "requires_confirmation": True,
                "confirmation_text": f"Activate Gym Mode for \"{activity.get('title') or 'Gym Session'}\"? Spotify/Samsung Music unlocks temporarily and workout proof is due by {activity.get('window_end', '')}.",
                "payload": {"gym_activity_id": activity["activity_id"], "expected_revision": revision},
            })
        elif not is_active and blocker is None and decision.get("gym_planned") is True:
            actions.append({"action_id": "view_gym", "action_type": "NAVIGATE", "target_screen": "GYM_MODE", "label": "Open Gym Schedule", "style": "SECONDARY"})

        card = {
            "card_type": "GYM_MODE_REQUEST",
            "title": "GYM MODE REQUEST",
            "target": "GYM_MODE",
            "status_badge": "Active" if is_active else ("Eligible" if can_activate else "Not eligible"),
            "approval_status": status,
            "policy_result": policy_result,
            "request_id": req_id,
            "rows": [
                {"label": "Current status", "value": "Active" if is_active else ("Planned today" if decision.get("gym_planned") is True else "Not active / Not planned")},
                {"label": "Requested time", "value": now_dt.strftime("%I:%M %p IST")},
                {"label": "Eligibility", "value": "Eligible" if can_activate else ("Already active" if is_active else "Not eligible")},
                {"label": "Gym Lives / Window", "value": f"{lives} lives · 5:00 PM – 8:30 PM"},
                {"label": "Requirements", "value": reason},
            ],
            "actions": actions,
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type="ACTIVATE_GYM_MODE", requested_target="GYM_MODE",
            requested_duration_minutes=dur or 90, package_id="", explanation=message,
            policy_result=policy_result, approval_status=status, decision_reason=reason, metadata=card,
        )
        reply = (
            f"Gym Mode can be activated now for your planned workout ({activity.get('title', 'Gym Session')}). Tap **Confirm & Activate Gym Mode** below to start."
            if can_activate else reason
        )
        return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": status, "requires_confirmation": can_activate, "reply": reply, "action_card": card}

    # ── 2. MUSIC PLAYBACK REQUEST ──────────────────────────────────────────────
    if intent == "MUSIC_PLAYBACK_REQUEST":
        music_thresh = 60
        gym_music = bool(db.is_gym_mode_music_active(account_id)) if hasattr(db, "is_gym_mode_music_active") else False
        temp_music = _find_active_temp_permission(db, account_id, "MUSIC")
        score_allowed = score >= music_thresh
        allowed_now = (blocker is None) and (score_allowed or gym_music or temp_music is not None)
        req_dur = dur or 30

        if blocker:
            source_reason = f"Blocked during active {blocker.replace('_', ' ').title()}."
        elif gym_music:
            source_reason = "Allowed now via active Gym Mode (Spotify / Samsung Music)."
        elif score_allowed:
            source_reason = f"Allowed now: earned score {score} pts meets the {music_thresh}-point threshold."
        elif temp_music:
            source_reason = f"Approved temporary music permission active until {datetime.fromtimestamp(temp_music['expires_at_ms'] / 1000, IST).strftime('%I:%M %p')}."
        else:
            source_reason = f"Music playback requires {music_thresh} points (you have {score} pts; {max(0, music_thresh - score)} pts remaining) or an active Gym Mode session. Marketplace sells YouTube/Instagram passes, not music passes."

        actions = []
        if not allowed_now and blocker is None:
            actions.append({
                "action_id": "request_temp_music",
                "action_type": "TEMPORARY_PERMISSION_REQUEST",
                "label": f"Request Temporary Music Access ({req_dur}m)",
                "style": "PRIMARY",
                "requires_confirmation": True,
                "confirmation_text": f"Submit a temporary permission request for Music playback ({req_dur} minutes)? Admin approval is required before playback unlocks.",
                "payload": {"target": "MUSIC", "duration_minutes": req_dur, "explanation": message},
            })

        status = "ACTIVATED" if allowed_now else ("DENIED" if blocker else "PREVIEW")
        card = {
            "card_type": "MUSIC_PLAYBACK",
            "title": "MUSIC PLAYBACK",
            "target": "MUSIC",
            "status_badge": "Unlocked" if allowed_now else "Locked",
            "approval_status": status,
            "policy_result": "ELIGIBLE" if allowed_now else ("BLOCKED" if blocker else "REQUIRES_ADMIN_APPROVAL"),
            "request_id": req_id,
            "rows": [
                {"label": "Current status", "value": "Allowed" if allowed_now else "Restricted"},
                {"label": "Score threshold", "value": f"{score} / {music_thresh} pts"},
                {"label": "Gym Mode music", "value": "Active" if gym_music else "Inactive"},
                {"label": "Requested duration", "value": f"{req_dur} minutes"},
                {"label": "Policy detail", "value": source_reason},
            ],
            "actions": actions,
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type="MUSIC_PLAYBACK_CHECK", requested_target="MUSIC",
            requested_duration_minutes=req_dur, package_id="", explanation=message,
            policy_result=card["policy_result"], approval_status=status, decision_reason=source_reason, metadata=card,
        )
        return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": status, "requires_confirmation": bool(actions), "reply": source_reason, "action_card": card}

    # ── 3. INSTAGRAM / YOUTUBE / MARKETPLACE PACKAGE UNLOCK ────────────────────
    if intent in ("INSTAGRAM_UNLOCK_REQUEST", "YOUTUBE_UNLOCK_REQUEST", "MARKETPLACE_PACKAGE_PURCHASE"):
        scope = target if target in ("INSTAGRAM", "YOUTUBE", "SOCIAL_COMBO") else ("YOUTUBE" if "youtube" in message.lower() else "INSTAGRAM")
        pkg_opts = _build_package_options(products, scope, available_coins, coin_debt)
        active_pkg = next(
            (
                p for p in purchases
                if p.get("status") in ("ACTIVE", "PAUSED", "ACTIVATION_PENDING", "PURCHASED")
                and (scope in (p.get("app_scopes") or []) or scope == "SOCIAL_COMBO")
            ),
            None,
        )
        temp_app = _find_active_temp_permission(db, account_id, scope)

        yt_info = None
        if scope in ("YOUTUBE", "SOCIAL_COMBO"):
            from core.youtube_anti_tampering_engine import YouTubeAntiTamperingEngine
            yt_eng = YouTubeAntiTamperingEngine.get_instance(db)
            yt_sched = yt_eng.get_or_init_schedule_state(account_id, now_dt)
            yt_pen = yt_eng.get_active_penalties(now_dt)
            yt_eval = yt_eng.evaluate_youtube_access(score, req_score, account_id, now_dt)
            yt_info = {
                "allowed": bool(yt_eval.get("allowed")),
                "reason": yt_eval.get("reason") or "",
                "can_claim_scheduled": bool(yt_sched.get("can_claim_scheduled")) and not blocker and not yt_pen.get("effective_lock_active"),
                "can_claim_points": (score >= req_score) and not blocker and not yt_pen.get("effective_lock_active") and not active_pkg,
                "next_eligible_date": yt_sched.get("next_eligible_date") or "",
                "tampering_locked": bool(yt_pen.get("effective_lock_active")),
                "tampering_reason": yt_pen.get("effective_lock_reason") or "",
            }

        best_pkg = next((o for o in pkg_opts if o["eligible"]), pkg_opts[0] if pkg_opts else None)
        can_buy = blocker is None and (yt_info is None or not yt_info["tampering_locked"]) and bool(best_pkg and best_pkg["eligible"])

        rows = [
            {"label": "Points balance", "value": f"{score} / {req_score} pts"},
            {"label": "Available Coins", "value": f"{available_coins} Coins" + (f" (Debt: {coin_debt})" if coin_debt > 0 else "")},
        ]
        if active_pkg:
            rem_map = active_pkg.get("remaining_seconds_by_app") or {}
            rem_sec = sum(int(v) for v in rem_map.values())
            rows.append({"label": "Existing package", "value": f"{active_pkg.get('product_name')} · {active_pkg.get('status')} ({rem_sec // 60}m left)"})
        if best_pkg:
            rows.append({"label": "Package duration", "value": f"{best_pkg['duration_minutes']} minutes (starts on first use)"})
            rows.append({"label": "Package Coin cost", "value": f"{best_pkg['price_coins']} Coins"})
            if can_buy:
                rows.append({"label": "Balance after purchase", "value": f"{best_pkg['balance_after_purchase']} Coins"})
        if yt_info:
            rows.append({"label": "Alternate-day schedule", "value": f"Next eligible: {yt_info['next_eligible_date']} (9:30 PM IST)"})
            if yt_info["tampering_locked"]:
                rows.append({"label": "Anti-tampering lock", "value": yt_info["tampering_reason"] or "Active"})
        if temp_app:
            rows.append({"label": "Temporary approval", "value": f"Active until {datetime.fromtimestamp(temp_app['expires_at_ms'] / 1000, IST).strftime('%I:%M %p')}"})

        actions: List[Dict[str, Any]] = []
        reason = ""
        if blocker:
            reason = f"Blocked while {blocker.replace('_', ' ').title()} is active. Chat requests cannot override active focus or protection modes."
        elif yt_info and yt_info["tampering_locked"]:
            reason = f"YouTube is locked due to anti-tampering enforcement ({yt_info['tampering_reason']}). Chat cannot override tampering penalties."
        elif active_pkg:
            reason = f"You already have {active_pkg.get('product_name')} ({active_pkg.get('status')}). Opening {scope.title()} starts/resumes your remaining timer."
        elif yt_info and yt_info["can_claim_points"]:
            reason = f"Your score ({score} pts) qualifies to claim the points-based YouTube reward without spending Coins."
            actions.append({
                "action_id": "claim_yt_points",
                "action_type": "CLAIM_YOUTUBE_POINTS",
                "label": "Claim Points YouTube Reward",
                "style": "PRIMARY",
                "requires_confirmation": True,
                "confirmation_text": "Claim your points-based YouTube reward now?",
                "payload": {},
            })
        elif yt_info and yt_info["can_claim_scheduled"]:
            reason = "Scheduled alternate-day YouTube reward window is open now."
            actions.append({
                "action_id": "claim_yt_sched",
                "action_type": "CLAIM_YOUTUBE_SCHEDULED",
                "label": "Claim Scheduled YouTube Reward",
                "style": "PRIMARY",
                "requires_confirmation": True,
                "confirmation_text": "Claim your scheduled 9:30 PM alternate-day YouTube reward now?",
                "payload": {},
            })

        if blocker is None and not (yt_info and yt_info["tampering_locked"]):
            for opt in pkg_opts:
                if opt["eligible"]:
                    actions.append({
                        "action_id": f"buy_{opt['product_id']}",
                        "action_type": "MARKETPLACE_PURCHASE",
                        "label": f"Buy {opt['name']} ({opt['price_coins']} Coins)",
                        "style": "PRIMARY" if not actions else "SECONDARY",
                        "requires_confirmation": True,
                        "confirmation_text": f"You're requesting {opt['name']} ({opt['duration_minutes']} minutes).\nCost: {opt['price_coins']} Coins.\nYour balance after purchase: {opt['balance_after_purchase']} Coins.",
                        "payload": {"product_id": opt["product_id"], "duration_minutes": opt["duration_minutes"], "price_coins": opt["price_coins"]},
                    })

        if not actions and blocker is None and not (yt_info and yt_info["tampering_locked"]) and not active_pkg:
            needed = (best_pkg["price_coins"] - available_coins) if best_pkg else 2
            reason = f"Insufficient Coins for {best_pkg['name'] if best_pkg else scope} (needs {best_pkg['price_coins'] if best_pkg else 2} Coins, you have {available_coins}). Earn {wallet.get('points_to_next_coin', 150)} pts for the next Coin or submit a temporary exception request."
            actions.append({
                "action_id": f"req_temp_{scope.lower()}",
                "action_type": "TEMPORARY_PERMISSION_REQUEST",
                "label": f"Request Temporary {scope.title()} Access",
                "style": "SECONDARY",
                "requires_confirmation": True,
                "confirmation_text": f"Submit a temporary {scope.title()} permission request ({dur or 15} minutes) to the Administrator approval queue?",
                "payload": {"target": scope, "duration_minutes": dur or 15, "explanation": message},
            })

        if not reason:
            reason = (
                f"{best_pkg['name']} is available for {best_pkg['price_coins']} Coins (timer starts on first use). Confirm below to purchase."
                if can_buy and best_pkg else f"Checked {scope.title()} eligibility and Coin packages."
            )

        elig_label = "Active" if active_pkg else ("Eligible" if actions and can_buy else ("Claimable" if actions else "Not eligible"))
        status = "INFO_ONLY" if active_pkg else ("PREVIEW" if actions else "DENIED")
        card = {
            "card_type": f"{scope}_ACCESS_PACKAGE",
            "title": f"{scope.replace('_', ' ')} ACCESS PACKAGE",
            "target": scope,
            "status_badge": elig_label,
            "approval_status": status,
            "policy_result": "ELIGIBLE" if can_buy or (yt_info and (yt_info["can_claim_points"] or yt_info["can_claim_scheduled"])) else ("ALREADY_ACTIVE" if active_pkg else "NOT_ELIGIBLE"),
            "request_id": req_id,
            "rows": rows,
            "packages": pkg_opts,
            "actions": actions + [{"action_id": "open_marketplace", "action_type": "NAVIGATE", "target_screen": "REWARDS", "label": "View Marketplace", "style": "TEXT"}],
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type="MARKETPLACE_PURCHASE" if can_buy else "ELIGIBILITY_CHECK",
            requested_target=scope, requested_duration_minutes=dur or (best_pkg["duration_minutes"] if best_pkg else 15),
            package_id=best_pkg["product_id"] if best_pkg else "", explanation=message,
            policy_result=card["policy_result"], approval_status=status, decision_reason=reason, metadata=card,
        )
        return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": status, "requires_confirmation": bool(actions), "reply": reason, "action_card": card}

    # ── 4. TEMPORARY PERMISSION REQUEST ────────────────────────────────────────
    if intent == "TEMPORARY_PERMISSION_REQUEST":
        clean_target = target or "INSTAGRAM"
        req_dur = dur or 15
        if privileged_mode:
            from core.gemma_privilege_ops import evaluate_and_apply_temp_social_unlock
            res = evaluate_and_apply_temp_social_unlock(
                db, restriction_mgr, payload,
                account_id=account_id, user_id=user_id, device_id=device_id, session_id=session_id,
                request_id=req_id, target_app=clean_target, duration_minutes=req_dur,
                model_evaluator=model_evaluator,
            )
            st = str(res.get("approval_status") or ("APPROVED" if res.get("success") else "DENIED"))
            card = {
                "card_type": "PERMISSION_REQUEST",
                "title": "TEMPORARY ACCESS PRIVILEGE",
                "target": clean_target,
                "status_badge": st.replace("_", " ").title(),
                "approval_status": st,
                "policy_result": st,
                "request_id": req_id,
                "rows": [
                    {"label": "Requested app", "value": clean_target.title()},
                    {"label": "Requested duration", "value": f"{req_dur} minutes"},
                    {"label": "Approved duration", "value": f"{res.get('approved_minutes', 0)} minutes" if st == "APPROVED" else "—"},
                    {"label": "Reason", "value": message},
                    {"label": "Enforcement", "value": "Verified (Desktop + Browser)" if res.get("enforcement_verified") else st},
                ],
                "actions": [],
            }
            return {
                "success": True,
                "request_id": req_id,
                "intent_category": intent,
                "approval_status": st,
                "requires_confirmation": False,
                "reply": str(res.get("reply") or ""),
                "action_card": card,
                **res,
            }

        if blocker:
            reason = f"Temporary permission requests cannot be submitted while {blocker.replace('_', ' ').title()} is active."
            card = {
                "card_type": "PERMISSION_REQUEST",
                "title": "PERMISSION REQUEST",
                "target": clean_target,
                "status_badge": "Denied",
                "approval_status": "DENIED",
                "policy_result": "BLOCKED_BY_POLICY",
                "request_id": req_id,
                "rows": [
                    {"label": "Requested app", "value": clean_target.title()},
                    {"label": "Requested duration", "value": f"{req_dur} minutes"},
                    {"label": "Status", "value": "Denied"},
                    {"label": "Reason", "value": reason},
                ],
                "actions": [],
            }
            _save_request_record(
                db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
                intent_category=intent, action_type="TEMPORARY_PERMISSION_REQUEST", requested_target=clean_target,
                requested_duration_minutes=req_dur, package_id="", explanation=message,
                policy_result="BLOCKED_BY_POLICY", approval_status="DENIED", decision_reason=reason, metadata=card,
            )
            return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": "DENIED", "requires_confirmation": False, "reply": reason, "action_card": card}

        if clean_target == "YOUTUBE":
            from core.youtube_anti_tampering_engine import YouTubeAntiTamperingEngine
            yt_pen = YouTubeAntiTamperingEngine.get_instance(db).get_active_penalties(now_dt)
            if yt_pen.get("effective_lock_active"):
                reason = f"Temporary YouTube access cannot bypass active anti-tampering enforcement ({yt_pen.get('effective_lock_reason')})."
                card = {
                    "card_type": "PERMISSION_REQUEST",
                    "title": "PERMISSION REQUEST",
                    "target": clean_target,
                    "status_badge": "Denied",
                    "approval_status": "DENIED",
                    "policy_result": "TAMPERING_LOCK",
                    "request_id": req_id,
                    "rows": [{"label": "Requested app", "value": "YouTube"}, {"label": "Status", "value": "Denied"}, {"label": "Reason", "value": reason}],
                    "actions": [],
                }
                _save_request_record(
                    db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
                    intent_category=intent, action_type="TEMPORARY_PERMISSION_REQUEST", requested_target=clean_target,
                    requested_duration_minutes=req_dur, package_id="", explanation=message,
                    policy_result="TAMPERING_LOCK", approval_status="DENIED", decision_reason=reason, metadata=card,
                )
                return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": "DENIED", "requires_confirmation": False, "reply": reason, "action_card": card}

        reason = "Requires Administrator approval. Confirm below to submit this temporary exception request."
        card = {
            "card_type": "PERMISSION_REQUEST",
            "title": "PERMISSION REQUEST",
            "target": clean_target,
            "status_badge": "Confirm Submit",
            "approval_status": "PREVIEW",
            "policy_result": "REQUIRES_ADMIN_APPROVAL",
            "request_id": req_id,
            "rows": [
                {"label": "Requested app", "value": clean_target.title()},
                {"label": "Requested duration", "value": f"{req_dur} minutes"},
                {"label": "Reason", "value": message},
                {"label": "Approval rule", "value": "Administrator approval required (Gemini never self-approves)"},
            ],
            "actions": [
                {
                    "action_id": "submit_perm_req",
                    "action_type": "TEMPORARY_PERMISSION_REQUEST",
                    "label": "Submit Permission Request",
                    "style": "PRIMARY",
                    "requires_confirmation": True,
                    "confirmation_text": f"Submit temporary {clean_target.title()} access request ({req_dur} minutes) to the Administrator approval queue?",
                    "payload": {"target": clean_target, "duration_minutes": req_dur, "explanation": message},
                }
            ],
        }
        _save_request_record(
            db, request_id=req_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=intent, action_type="TEMPORARY_PERMISSION_REQUEST", requested_target=clean_target,
            requested_duration_minutes=req_dur, package_id="", explanation=message,
            policy_result="REQUIRES_ADMIN_APPROVAL", approval_status="PREVIEW", decision_reason=reason, metadata=card,
        )
        return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": "PREVIEW", "requires_confirmation": True, "reply": reason, "action_card": card}

    # ── 5. UNLOCK STATUS QUERY ─────────────────────────────────────────────────
    if intent == "UNLOCK_STATUS_QUERY":
        history_rows = list_requests(db, account_id=account_id, limit=25)
        matched = [r for r in history_rows if not target or r.get("requested_target") == target or (target == "YOUTUBE" and "YOUTUBE" in r.get("requested_target", ""))]
        latest = matched[0] if matched else (history_rows[0] if history_rows else None)
        if not latest:
            reply = "No prior permission, Gym Mode, or Marketplace requests were found in your Request History yet."
            return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": "INFO_ONLY", "requires_confirmation": False, "reply": reply, "action_card": None}
        st_label = latest.get("approval_status", "UNKNOWN")
        reason = latest.get("decision_reason") or "Recorded in backend ledger."
        rows = [
            {"label": "Request", "value": f"{latest.get('action_type')} ({latest.get('requested_target') or 'General'})"},
            {"label": "Status", "value": st_label},
            {"label": "Duration", "value": f"{latest.get('requested_duration_minutes') or '-'} min"},
            {"label": "Detail", "value": reason},
        ]
        if latest.get("transaction_id"):
            rows.append({"label": "Transaction ID", "value": latest["transaction_id"]})
        card = {
            "card_type": "REQUEST_STATUS",
            "title": "REQUEST STATUS",
            "target": latest.get("requested_target") or target,
            "status_badge": st_label.replace("_", " ").title(),
            "approval_status": st_label,
            "policy_result": latest.get("policy_result") or st_label,
            "request_id": latest["request_id"],
            "transaction_id": latest.get("transaction_id") or "",
            "rows": rows,
            "actions": [],
        }
        reply = f"Your latest {latest.get('requested_target') or 'StrictRecords'} request (`{latest['request_id']}`) is **{st_label}**: {reason}"
        return {"success": True, "request_id": latest["request_id"], "intent_category": intent, "approval_status": st_label, "requires_confirmation": False, "reply": reply, "action_card": card}

    # ── 6. POINTS & COINS / ELIGIBILITY QUERIES ────────────────────────────────
    if intent in ("POINTS_AND_COINS_QUERY", "ELIGIBILITY_QUERY"):
        from core.gemma_privilege_ops import retrieve_points_and_coins
        pc = retrieve_points_and_coins(db, restriction_mgr, account_id)
        rows = [
            {"label": "Current points", "value": f"{pc['current_points']} / {req_score} pts"},
            {"label": "Earned / Deducted today", "value": f"+{pc['earned_today']} / -{pc['deducted_today']} pts"},
            {"label": "Available Coins", "value": f"{pc['lifetime_coins_available']} Coins (Spent: {pc['lifetime_coins_spent']})"},
            {"label": "Conversion rate", "value": f"1 Coin per {pc['conversion_threshold_points']} pts (Next: {pc['points_to_next_coin']} pts)"},
            {"label": "Claims queue", "value": f"{pc['pending_claims']} pending · {pc['approved_claims']} approved"},
            {"label": "Active passes", "value": f"{len(pc['active_entitlements'])} active"},
        ]
        if pc["recent_deducted_events"] and ("lose" in message.lower() or "lost" in message.lower() or "deduct" in message.lower() or "history" in message.lower()):
            last_loss = pc["recent_deducted_events"][0]
            rows.append({"label": "Latest deduction", "value": f"{last_loss.get('points')} pts · {last_loss.get('description') or last_loss.get('event_type')}"})
        card = {
            "card_type": "COINS_AND_ELIGIBILITY",
            "title": "POINTS & COINS BALANCE",
            "target": target or "COINS",
            "status_badge": f"{pc['current_points']} pts · {pc['lifetime_coins_available']} Coins",
            "approval_status": "INFO_ONLY",
            "policy_result": "ELIGIBLE" if pc["lifetime_coins_available"] > 0 else "INFO_ONLY",
            "request_id": req_id,
            "rows": rows,
            "actions": [{"action_id": "open_rewards", "action_type": "NAVIGATE", "target_screen": "REWARDS", "label": "View Marketplace", "style": "SECONDARY"}],
        }
        loss_note = (
            f" Latest deduction: {pc['recent_deducted_events'][0]['points']} pts ({pc['recent_deducted_events'][0].get('description') or pc['recent_deducted_events'][0].get('event_type')})."
            if pc["recent_deducted_events"] else ""
        )
        reply = (
            f"Current score: **{pc['current_points']}/{req_score} pts** (+{pc['earned_today']} earned, -{pc['deducted_today']} deducted today). "
            f"Available Coins: **{pc['lifetime_coins_available']}** ({pc['conversion_threshold_points']} pts/Coin, spent: {pc['lifetime_coins_spent']}; Marketplace purchases never deduct points). "
            f"Claims: {pc['pending_claims']} pending, {pc['approved_claims']} approved.{loss_note}"
        )
        return {"success": True, "request_id": req_id, "intent_category": intent, "approval_status": "INFO_ONLY", "requires_confirmation": False, "reply": reply, "action_card": card, "points_and_coins": pc}

    # ── 7. GENERAL HELP (pass through to Gemma / LM Studio explainer) ──────────
    return {
        "success": True,
        "request_id": req_id,
        "intent_category": "GENERAL_HELP",
        "approval_status": "INFO_ONLY",
        "requires_confirmation": False,
        "reply": "",
        "action_card": None,
    }


def execute_action(db: Any, restriction_mgr: Any, payload: Dict[str, Any]) -> Dict[str, Any]:
    """Authoritatively executes a user-confirmed request inside backend policy & transactional boundaries."""
    ensure_tables(db)
    if not bool(payload.get("confirmed")):
        return {"success": False, "approval_status": "CANCELLED", "error": "Explicit user confirmation is required before executing any action."}

    request_id = str(payload.get("request_id") or f"act_req_{uuid.uuid4().hex[:12]}").strip()
    action_type = str(payload.get("action_type") or "").strip().upper()
    account_id = str(payload.get("account_id") or "user_lok").strip()
    user_id = str(payload.get("user_id") or "local_device_owner").strip()
    device_id = str(payload.get("device_id") or "android_phone").strip()
    session_id = str(payload.get("session_id") or "").strip()
    idempotency_key = str(payload.get("idempotency_key") or f"ga_idem_{request_id}_{action_type}").strip()
    action_payload = payload.get("action_payload") if isinstance(payload.get("action_payload"), dict) else {}

    # Strict replay check: never double-execute or double-charge Coins
    with db._connect() as conn:
        prior = conn.execute(
            "SELECT * FROM gemini_assistant_requests WHERE idempotency_key = ? AND idempotency_key != '' LIMIT 1",
            (idempotency_key,),
        ).fetchone()
        if prior:
            p_dict = _hydrate_request_row(dict(prior))
            if p_dict["approval_status"] in ("PURCHASE_SUCCESSFUL", "ACTIVATED", "AWAITING_APPROVAL"):
                return {
                    "success": True,
                    "idempotent_replay": True,
                    "request_id": p_dict["request_id"],
                    "approval_status": p_dict["approval_status"],
                    "transaction_id": p_dict.get("transaction_id") or "",
                    "purchase_id": p_dict.get("purchase_id") or "",
                    "reply": f"Already processed ({p_dict['approval_status']}): {p_dict.get('decision_reason', '')}",
                    "request": p_dict,
                }

    rt = _extract_runtime_flags(db, restriction_mgr, account_id, payload.get("context"))
    blocker = rt["hard_blocker"]
    if blocker and action_type in ("MARKETPLACE_PURCHASE", "ACTIVATE_GYM_MODE", "CLAIM_YOUTUBE_POINTS", "CLAIM_YOUTUBE_SCHEDULED", "TEMPORARY_PERMISSION_REQUEST"):
        reason = f"Blocked while {blocker.replace('_', ' ').title()} is active."
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=action_type, action_type=action_type, requested_target=str(action_payload.get("target") or ""),
            requested_duration_minutes=action_payload.get("duration_minutes"), package_id=str(action_payload.get("product_id") or ""),
            explanation=str(action_payload.get("explanation") or ""), policy_result="BLOCKED_BY_POLICY",
            approval_status="DENIED", decision_reason=reason, idempotency_key=idempotency_key,
        )
        return {"success": False, "approval_status": "DENIED", "error": reason, "request": rec}

    # ── Purchase Marketplace Coin Package ──────────────────────────────────────
    if action_type == "MARKETPLACE_PURCHASE":
        product_id = str(action_payload.get("product_id") or payload.get("product_id") or "").strip()
        res = rt["marketplace"].purchase_product(
            product_id=product_id,
            idempotency_key=idempotency_key,
            account_id=account_id,
            device_id=device_id,
            actor_id=user_id,
        )
        ok = bool(res.get("success"))
        pur = res.get("purchase") or {}
        wallet = res.get("wallet") or rt["marketplace"].get_coin_wallet(account_id)
        tx_id = ""
        if ok:
            with db._connect() as conn:
                tx_row = conn.execute(
                    "SELECT tx_id FROM coin_transactions WHERE account_id = ? AND idempotency_key = ? LIMIT 1",
                    (account_id, idempotency_key),
                ).fetchone()
                if tx_row:
                    tx_id = str(tx_row[0])
            if restriction_mgr and hasattr(restriction_mgr, "reconcile_browser_policies_if_needed"):
                try:
                    restriction_mgr._last_policy_reconcile_attempt["youtube"] = 0
                    restriction_mgr.reconcile_browser_policies_if_needed()
                except Exception:
                    pass

        dur_min = max(1, int(pur.get("duration_seconds_per_app") or 900) // 60)
        reason = (
            f"Purchased {pur.get('product_name', product_id)} ({dur_min} min on first use) for {pur.get('price_coins_paid', 0)} Coins. Remaining balance: {wallet.get('available_coins', 0)} Coins."
            if ok else str(res.get("error") or "Purchase rejected by backend.")
        )
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="MARKETPLACE_PACKAGE_PURCHASE", action_type="MARKETPLACE_PURCHASE",
            requested_target=",".join(pur.get("app_scopes") or []) or product_id,
            requested_duration_minutes=dur_min, package_id=product_id, explanation="",
            policy_result="ELIGIBLE" if ok else str(res.get("code") or "REJECTED"),
            approval_status="PURCHASE_SUCCESSFUL" if ok else "PURCHASE_FAILED",
            decision_reason=reason, idempotency_key=idempotency_key, transaction_id=tx_id,
            purchase_id=str(pur.get("purchase_id") or ""), metadata={"wallet": wallet, "purchase": pur},
        )
        return {
            "success": ok,
            "approval_status": rec["approval_status"],
            "transaction_id": tx_id,
            "purchase": pur,
            "wallet": wallet,
            "reply": reason,
            "request": rec,
            **({} if ok else {"error": reason}),
        }

    # ── Activate Gym Mode ──────────────────────────────────────────────────────
    if action_type == "ACTIVATE_GYM_MODE":
        from core.gym_mode_engine import GymModeEngine
        gym_engine = GymModeEngine(db)
        act_id = str(action_payload.get("gym_activity_id") or "").strip()
        exp_rev = action_payload.get("expected_revision")
        if exp_rev is None:
            exp_rev = int((gym_engine.state(account_id).get("decision") or {}).get("revision") or 0)
        res = gym_engine.activate_session(
            act_id, account_id=account_id, expected_revision=int(exp_rev), request_id=idempotency_key,
        )
        ok = bool(res.get("success"))
        reason = (
            f"Gym Mode activated (session {res.get('session_id')}). Spotify & Samsung Music temporarily enabled until proof deadline."
            if ok else str(res.get("error") or "Gym Mode activation denied.")
        )
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="GYM_MODE_REQUEST", action_type="ACTIVATE_GYM_MODE", requested_target="GYM_MODE",
            requested_duration_minutes=90, package_id="", explanation="",
            policy_result="ELIGIBLE" if ok else "DENIED",
            approval_status="ACTIVATED" if ok else "DENIED", decision_reason=reason,
            idempotency_key=idempotency_key, metadata={"session_id": res.get("session_id"), "gym_state": res.get("state")},
        )
        return {"success": ok, "approval_status": rec["approval_status"], "reply": reason, "gym_result": res, "request": rec, **({} if ok else {"error": reason})}

    # ── Claim YouTube Reward (Scheduled / Points) ──────────────────────────────
    if action_type in ("CLAIM_YOUTUBE_SCHEDULED", "CLAIM_YOUTUBE_POINTS"):
        from core.youtube_anti_tampering_engine import YouTubeAntiTamperingEngine
        yt_eng = YouTubeAntiTamperingEngine.get_instance(db)
        if action_type == "CLAIM_YOUTUBE_SCHEDULED":
            res = yt_eng.claim_scheduled_reward(account_id=account_id, client_id=device_id, claim_request_id=idempotency_key)
        else:
            res = yt_eng.claim_points_based_reward(
                account_id=account_id, current_score=rt["score"], required_score=rt["required_score"],
                client_id=device_id, claim_request_id=idempotency_key,
            )
        ok = bool(res.get("success"))
        if ok and restriction_mgr and hasattr(restriction_mgr, "reconcile_browser_policies_if_needed"):
            try:
                restriction_mgr._last_policy_reconcile_attempt["youtube"] = 0
                restriction_mgr.reconcile_browser_policies_if_needed()
            except Exception:
                pass
        reason = res.get("message") or ("YouTube reward activated." if ok else res.get("error") or "YouTube claim denied.")
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="YOUTUBE_UNLOCK_REQUEST", action_type=action_type, requested_target="YOUTUBE",
            requested_duration_minutes=20, package_id="", explanation="",
            policy_result="ELIGIBLE" if ok else "DENIED",
            approval_status="ACTIVATED" if ok else "DENIED", decision_reason=reason,
            idempotency_key=idempotency_key, metadata=res,
        )
        return {"success": ok, "approval_status": rec["approval_status"], "reply": reason, "youtube_result": res, "request": rec, **({} if ok else {"error": reason})}

    # ── Submit Temporary Permission Request (Awaiting Admin Approval) ──────────
    if action_type == "TEMPORARY_PERMISSION_REQUEST":
        target_app = str(action_payload.get("target") or "INSTAGRAM").strip().upper()
        dur_min = max(5, min(120, int(action_payload.get("duration_minutes") or 15)))
        explanation = str(action_payload.get("explanation") or "").strip() or "User requested temporary access."
        if target_app == "YOUTUBE":
            from core.youtube_anti_tampering_engine import YouTubeAntiTamperingEngine
            yt_pen = YouTubeAntiTamperingEngine.get_instance(db).get_active_penalties(_now_ist())
            if yt_pen.get("effective_lock_active"):
                reason = f"Denied: active YouTube anti-tampering enforcement ({yt_pen.get('effective_lock_reason')})."
                rec = _save_request_record(
                    db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
                    intent_category="TEMPORARY_PERMISSION_REQUEST", action_type=action_type, requested_target=target_app,
                    requested_duration_minutes=dur_min, package_id="", explanation=explanation,
                    policy_result="TAMPERING_LOCK", approval_status="DENIED", decision_reason=reason, idempotency_key=idempotency_key,
                )
                return {"success": False, "approval_status": "DENIED", "error": reason, "request": rec}

        reason = f"Permission request submitted ({target_app.title()}, {dur_min} min). Status: Awaiting Administrator approval."
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="TEMPORARY_PERMISSION_REQUEST", action_type="TEMPORARY_PERMISSION_REQUEST",
            requested_target=target_app, requested_duration_minutes=dur_min, package_id="",
            explanation=explanation, policy_result="REQUIRES_ADMIN_APPROVAL",
            approval_status="AWAITING_APPROVAL", decision_reason=reason, idempotency_key=idempotency_key,
        )
        return {"success": True, "approval_status": "AWAITING_APPROVAL", "reply": reason, "request": rec}

    if action_type == "TRAVEL_SLOT_CHANGE":
        from core.gemma_privilege_ops import mark_hourly_slot_as_travel
        merged = dict(action_payload)
        merged.setdefault("account_id", account_id)
        merged.setdefault("user_id", user_id)
        merged.setdefault("device_id", device_id)
        if not merged.get("message"):
            merged["message"] = str(merged.get("explanation") or payload.get("reason") or "Mark travel slot")
        res = mark_hourly_slot_as_travel(
            db, merged, account_id=account_id, user_id=user_id, device_id=device_id, request_id=request_id,
        )
        st = str(res.get("approval_status") or ("ACTIVATED" if res.get("success") else "DENIED"))
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="TRAVEL_SLOT_CHANGE_REQUEST", action_type=action_type, requested_target="TRAVEL_SLOT",
            requested_duration_minutes=60, package_id=str(res.get("activity_id") or ""), explanation=str(merged.get("message") or ""),
            policy_result=str(res.get("policy_result") or st), approval_status=st,
            decision_reason=str(res.get("reply") or res.get("error") or ""),
            idempotency_key=idempotency_key, transaction_id=str(res.get("audit_id") or ""), metadata=res,
        )
        return {**res, "request": rec}

    if action_type in ("DAILY_SCHEDULE_CHANGE", "BATH_SCHEDULE_CHANGE"):
        from core.gemma_privilege_ops import adjust_or_change_daily_schedule, change_bath_timing
        merged = dict(action_payload)
        merged.setdefault("message", str(merged.get("explanation") or merged.get("reason") or ""))
        fn = change_bath_timing if action_type == "BATH_SCHEDULE_CHANGE" else adjust_or_change_daily_schedule
        res = fn(db, merged, account_id=account_id, user_id=user_id, device_id=device_id, request_id=request_id)
        st = str(res.get("approval_status") or ("ACTIVATED" if res.get("success") else "DENIED"))
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=f"{action_type}_REQUEST", action_type=action_type, requested_target="SCHEDULE",
            requested_duration_minutes=None, package_id="", explanation=str(merged.get("message") or ""),
            policy_result=st, approval_status=st, decision_reason=str(res.get("reply") or ""),
            idempotency_key=idempotency_key, transaction_id=str(res.get("audit_id") or ""), metadata=res,
        )
        return {**res, "request": rec}

    if action_type in ("EXAM_BOOK", "TRAVEL_BOOK", "MOVIE_BOOK", "EXAM_BOOKING_REQUEST", "TRAVEL_BOOKING_REQUEST", "MOVIE_BOOKING_REQUEST"):
        from core.gemma_privilege_ops import book_event_or_ticket
        kind = action_type.split("_")[0]
        merged = dict(action_payload)
        merged.setdefault("message", str(merged.get("explanation") or ""))
        res = book_event_or_ticket(db, kind, merged, account_id=account_id, user_id=user_id, device_id=device_id, request_id=request_id)
        st = str(res.get("approval_status") or ("ACTIVATED" if res.get("success") else "DENIED"))
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category=f"{kind}_BOOKING_REQUEST", action_type=f"{kind}_BOOK", requested_target=kind,
            requested_duration_minutes=None, package_id=str(res.get("booking_id") or ""), explanation=str(merged.get("message") or ""),
            policy_result=st, approval_status=st, decision_reason=str(res.get("reply") or ""),
            idempotency_key=idempotency_key, metadata=res,
        )
        return {**res, "request": rec}

    if action_type in ("PROOF_VALIDATE_AND_CLAIM", "PROOF_VALIDATION_AND_CLAIM_REQUEST", "VALIDATE_EVIDENCE"):
        from core.gemma_privilege_ops import validate_proof_and_claim_points
        merged = dict(action_payload)
        merged.setdefault("message", str(merged.get("explanation") or ""))
        res = validate_proof_and_claim_points(db, merged, account_id=account_id, user_id=user_id, device_id=device_id, request_id=request_id)
        st = str(res.get("approval_status") or "PENDING_VALIDATION")
        rec = _save_request_record(
            db, request_id=request_id, user_id=user_id, account_id=account_id, device_id=device_id, session_id=session_id,
            intent_category="PROOF_VALIDATION_AND_CLAIM_REQUEST", action_type="PROOF_VALIDATE_AND_CLAIM", requested_target="PROOF_CLAIM",
            requested_duration_minutes=None, package_id=str(res.get("evidence_id") or ""), explanation=str(merged.get("message") or ""),
            policy_result=st, approval_status=st, decision_reason=str(res.get("reply") or ""),
            idempotency_key=idempotency_key, transaction_id=str(res.get("transaction_id") or ""), metadata=res,
        )
        return {**res, "request": rec}

    return {"success": False, "approval_status": "PURCHASE_FAILED", "error": f"Unsupported action_type: {action_type}"}


def cancel_action(db: Any, payload: Dict[str, Any]) -> Dict[str, Any]:
    ensure_tables(db)
    request_id = str(payload.get("request_id") or "").strip()
    if not request_id:
        return {"success": False, "error": "request_id is required"}
    now_ms = _now_ms()
    with db._connect() as conn:
        row = conn.execute("SELECT * FROM gemini_assistant_requests WHERE request_id = ?", (request_id,)).fetchone()
        if not row:
            return {"success": True, "approval_status": "CANCELLED", "request_id": request_id}
        d = dict(row)
        if d["approval_status"] in ("PURCHASE_SUCCESSFUL", "ACTIVATED", "APPROVED"):
            return {"success": False, "error": f"Cannot cancel already {d['approval_status']} request."}
        conn.execute(
            "UPDATE gemini_assistant_requests SET approval_status = 'CANCELLED', decision_reason = 'Cancelled by user.', updated_at_ms = ? WHERE request_id = ?",
            (now_ms, request_id),
        )
        conn.commit()
    return {"success": True, "approval_status": "CANCELLED", "request_id": request_id, "reply": "Request cancelled. No Coins or modes were changed."}


def decide_permission_request(db: Any, restriction_mgr: Any, payload: Dict[str, Any]) -> Tuple[int, Dict[str, Any]]:
    """Admin-PIN-gated approval or denial of an AWAITING_APPROVAL permission request."""
    ensure_tables(db)
    admin_pin = str(payload.get("admin_pin") or "").strip()
    if not hasattr(db, "verify_admin_pin") or not db.verify_admin_pin(admin_pin):
        return 403, {"success": False, "error": "Valid Administrator PIN is required to approve or deny permission requests."}

    request_id = str(payload.get("request_id") or "").strip()
    decision = str(payload.get("decision") or "").strip().upper()
    reason = str(payload.get("reason") or "").strip()
    if decision not in ("APPROVED", "DENIED"):
        return 400, {"success": False, "error": "decision must be APPROVED or DENIED"}

    now_ms = _now_ms()
    with db._connect() as conn:
        row = conn.execute("SELECT * FROM gemini_assistant_requests WHERE request_id = ?", (request_id,)).fetchone()
        if not row:
            return 404, {"success": False, "error": "Permission request not found"}
        req = dict(row)
        if req["approval_status"] != "AWAITING_APPROVAL":
            return 409, {"success": False, "error": f"Request is already {req['approval_status']}"}

        dur_min = int(req.get("requested_duration_minutes") or 15)
        exp_ms = (now_ms + dur_min * 60_000) if decision == "APPROVED" else None
        final_reason = reason or (f"Approved by Administrator for {dur_min} minutes." if decision == "APPROVED" else "Denied by Administrator.")
        conn.execute(
            """
            UPDATE gemini_assistant_requests
            SET approval_status = ?, policy_result = ?, decision_reason = ?, expires_at_ms = ?,
                decided_by = 'admin', decided_at_ms = ?, updated_at_ms = ?
            WHERE request_id = ?
            """,
            (decision, decision, final_reason, exp_ms, now_ms, now_ms, request_id),
        )
        conn.commit()
        updated = _hydrate_request_row(dict(conn.execute("SELECT * FROM gemini_assistant_requests WHERE request_id = ?", (request_id,)).fetchone()))

    if decision == "APPROVED" and str(req.get("requested_target") or "").upper() == "YOUTUBE" and restriction_mgr:
        try:
            restriction_mgr.educational_unlock_active = True
            restriction_mgr.educational_unlock_reason = f"Admin Approved Request: {req.get('explanation') or final_reason}"
            restriction_mgr.educational_unlock_expires_at = datetime.fromtimestamp(exp_ms / 1000, IST).strftime("%Y-%m-%d %H:%M:%S")
        except Exception:
            pass
    if restriction_mgr and hasattr(restriction_mgr, "reconcile_browser_policies_if_needed"):
        try:
            restriction_mgr._last_policy_reconcile_attempt["youtube"] = 0
            restriction_mgr.reconcile_browser_policies_if_needed()
        except Exception:
            pass

    return 200, {"success": True, "request": updated}


def check_temporary_permission(db: Any, account_id: str, app_name: str) -> Optional[Dict[str, Any]]:
    """Used by ScoringEngine / RestrictionManager to honor admin-approved unexpired temporary unlocks."""
    if db is None:
        return None
    low = (app_name or "").lower()
    if "youtube music" in low or "yt_music" in low or "yt music" in low:
        key = "YT_MUSIC"
    elif "youtube" in low:
        key = "YOUTUBE"
    elif "instagram" in low:
        key = "INSTAGRAM"
    elif "spotify" in low:
        key = "SPOTIFY"
    elif "samsung" in low:
        key = "SAMSUNG_MUSIC"
    elif "apple music" in low or "apple_music" in low:
        key = "APPLE_MUSIC"
    elif "gaana" in low:
        key = "GAANA"
    elif "jiosaavn" in low or "saavn" in low:
        key = "JIOSAAVN"
    elif "music" in low:
        key = "MUSIC"
    else:
        return None
    return _find_active_temp_permission(db, account_id, key)
