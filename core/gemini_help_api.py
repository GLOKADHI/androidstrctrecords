"""Local LM Studio backend endpoints for StrictRecords Gemini AI Live Help Chat."""

from __future__ import annotations

import json
import logging
import time
import urllib.parse
from typing import Any, Dict, List, Optional

logger = logging.getLogger("StrictRecords.GeminiHelpApi")

_MAX_CHAT_BODY_BYTES = 16 * 1024 * 1024


def _ensure_tables(db: Any) -> None:
    if db is None:
        return
    with db._connect() as conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gemini_help_conversations (
                conversation_id TEXT PRIMARY KEY,
                user_id TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT 'StrictRecords Help',
                screen_context TEXT NOT NULL DEFAULT 'HOME',
                evidence_submission_id TEXT NOT NULL DEFAULT '',
                updated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS gemini_help_messages (
                message_id TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                response_at_ms INTEGER,
                provider TEXT NOT NULL DEFAULT '',
                model TEXT NOT NULL DEFAULT '',
                request_id TEXT NOT NULL DEFAULT '',
                context_references_json TEXT NOT NULL DEFAULT '[]'
            )
            """
        )
        conn.commit()


def _read_json_body(handler: Any) -> Dict[str, Any]:
    raw_len = handler.headers.get("Content-Length") or "0"
    length = int(raw_len)
    if length <= 0 or length > _MAX_CHAT_BODY_BYTES:
        raise ValueError("Invalid request content length.")
    raw = handler.rfile.read(length)
    parsed = json.loads(raw.decode("utf-8"))
    if not isinstance(parsed, dict):
        raise ValueError("JSON object expected.")
    return parsed


def _build_messages(payload: Dict[str, Any]) -> List[Dict[str, Any]]:
    sys_parts = [
        str(payload.get("system_instruction") or "").strip()
        or (
            "You are StrictRecords Assistant powered directly by the local Gemma 4 E4B model. "
            "Understand natural English, informal phrasing, typos, Tamil-English mixed chat (Tanglish), "
            "and multi-turn follow-up questions cleanly. Ask brief clarifying questions when a request is ambiguous, "
            "and use the provided StrictRecords backend tools whenever the user wants live account actions or data."
        ),
        "STRICTRECORDS_CORE_RULES:\n"
        "- Schedule & Travel Slots: Authorized to inspect schedules (`get_schedule`) and mark current/future hourly slots as Travel (`mark_travel_slot`, `adjust_schedule`, `change_bath_schedule`). Never alter MISSED/VERIFIED/COMPLETED history.\n"
        "- Coins: 150 earned pts = 1 Coin; spending Coins never deducts points. Instagram/YouTube Coin pass timers start on first opening of the app. Financial coin purchases need explicit user confirmation.\n"
        "- Non-overridable locks: Active Strict Session Focus, Exam Protection, Family Mode, YouTube anti-tamper locks, manual Admin bans.\n"
        "- Temp Exceptions: 1-19 min ONLY (never >=20m), max 2/day in SEPARATE Social vs Music categories. Music unlocks ONLY the single named app (e.g. Spotify or Samsung Music). Valid reason required; expired/revoked still count.\n"
        "- Wake-Up: Step 1 Eye Calibration + 10s scan -> Step 2 3-direction calibrated eye-gaze (LEFT/RIGHT/UP) + Gemma vision.\n"
        "- Gym Mode: Backend activates immediately & queues Windows offline sync.\n"
        "Reply concisely (under 4 short sentences unless asked for detail) and honestly from tool results & CURRENT_APP_CONTEXT_JSON. Never fabricate approvals or data.",
    ]
    ctx = payload.get("context")
    if isinstance(ctx, dict) and ctx:
        ctx_text = json.dumps(ctx, ensure_ascii=False)
        if len(ctx_text) > 6000:
            ctx_text = ctx_text[:6000] + "..."
        sys_parts.append(f"CURRENT_APP_CONTEXT_JSON:\n{ctx_text}")

    messages: List[Dict[str, Any]] = [
        {"role": "system", "content": "\n\n".join(sys_parts)}
    ]
    for item in (payload.get("history") or [])[-10:]:
        if not isinstance(item, dict):
            continue
        content = str(item.get("content") or "").strip()
        if not content:
            continue
        role = "assistant" if item.get("role") == "assistant" else "user"
        messages.append({"role": role, "content": content})

    user_text = str(payload.get("message") or "").strip()
    img_obj = payload.get("image_attachment") if payload.get("user_image_consent_granted") else None
    b64 = str(img_obj.get("image_base64") or "").strip() if isinstance(img_obj, dict) else ""
    mime = str(img_obj.get("mime_type") or "image/jpeg").strip() if isinstance(img_obj, dict) else "image/jpeg"
    if b64:
        messages.append({
            "role": "user",
            "content": [
                {"type": "text", "text": user_text or "Explain the attached proof evidence."},
                {"type": "image_url", "image_url": {"url": f"data:{mime};base64,{b64}"}},
            ],
        })
    else:
        messages.append({"role": "user", "content": user_text})
    return messages


def _persist_turn(db: Any, payload: Dict[str, Any], reply_text: str, model_name: str, now_ms: int) -> None:
    if db is None:
        return
    conv_id = str(payload.get("conversation_id") or "").strip()
    if not conv_id:
        return
    _ensure_tables(db)
    user_id = str(payload.get("user_id") or "user_lok").strip()
    ctx = payload.get("context") if isinstance(payload.get("context"), dict) else {}
    screen = str(ctx.get("screen_context") or "HOME")
    sub_id = str(ctx.get("selected_submission_id") or "")
    msg_id = str(payload.get("message_id") or f"u_{now_ms}").strip()
    req_id = str(payload.get("request_id") or msg_id).strip()
    refs_json = json.dumps(payload.get("context_references") or [])

    with db._connect() as conn:
        conn.execute(
            """
            INSERT INTO gemini_help_conversations (conversation_id, user_id, title, screen_context, evidence_submission_id, updated_at_ms)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT(conversation_id) DO UPDATE SET
                screen_context=excluded.screen_context,
                updated_at_ms=excluded.updated_at_ms
            """,
            (conv_id, user_id, (str(payload.get("message") or "Live Help")[:48]).strip(), screen, sub_id, now_ms),
        )
        conn.execute(
            """
            INSERT OR REPLACE INTO gemini_help_messages
            (message_id, conversation_id, user_id, role, content, created_at_ms, provider, model, request_id, context_references_json)
            VALUES (?, ?, ?, 'user', ?, ?, '', '', ?, ?)
            """,
            (msg_id, conv_id, user_id, str(payload.get("message") or ""), int(payload.get("request_timestamp_ms") or now_ms), req_id, refs_json),
        )
        conn.execute(
            """
            INSERT OR REPLACE INTO gemini_help_messages
            (message_id, conversation_id, user_id, role, content, created_at_ms, response_at_ms, provider, model, request_id, context_references_json)
            VALUES (?, ?, ?, 'assistant', ?, ?, ?, 'lm_studio_local', ?, ?, ?)
            """,
            (f"a_{req_id}", conv_id, user_id, reply_text, now_ms, now_ms, model_name, req_id, refs_json),
        )
        conn.commit()


def _handle_chat(handler: Any, payload: Dict[str, Any]) -> None:
    user_text = str(payload.get("message") or "").strip()
    if not user_text:
        handler._send_json({"success": False, "error": "Message cannot be empty.", "status": 400}, status=400)
        return

    db = getattr(handler, "db", None) or getattr(getattr(handler, "server", None), "db", None)
    restriction_mgr = getattr(handler, "restriction_mgr", None) or getattr(getattr(handler, "server", None), "restriction_mgr", None)
    intent_eval: Optional[Dict[str, Any]] = None
    if db is not None:
        try:
            from core.gemini_assistant_engine import evaluate_intent
            priv_payload = dict(payload)
            if "privileged_mode" not in priv_payload:
                priv_payload["privileged_mode"] = True
            intent_eval = evaluate_intent(db, restriction_mgr, priv_payload)
        except Exception as exc:
            logger.warning("Assistant intent evaluation error: %s", exc)

    img_obj = payload.get("image_attachment") if isinstance(payload.get("image_attachment"), dict) else None
    consent_granted = bool(payload.get("user_image_consent_granted"))
    evidence_summary: Optional[Dict[str, Any]] = None
    if db is not None and img_obj and img_obj.get("image_base64") and consent_granted and (
        not intent_eval or intent_eval.get("intent_category") == "GENERAL_HELP"
    ):
        try:
            from core.service_health_matrix import store_uploaded_evidence
            up_res = store_uploaded_evidence(
                db,
                {
                    "account_id": str(payload.get("account_id") or "user_lok"),
                    "user_id": str(payload.get("user_id") or "local_device_owner"),
                    "device_id": str(payload.get("device_id") or "android_phone"),
                    "category": str((payload.get("context") or {}).get("screen_context") or "GENERAL").upper(),
                    "file_name": img_obj.get("file_name") or "chat_attachment.jpg",
                    "mime_type": img_obj.get("mime_type") or "image/jpeg",
                    "image_base64": img_obj.get("image_base64"),
                    "user_message": user_text,
                    "run_analysis": False,
                },
            )
            evidence_summary = {
                "has_attachment": True,
                "upload_status": "UPLOADED" if up_res.get("success") else "UPLOAD_FAILED",
                "upload_id": up_res.get("upload_id", ""),
                "evidence_id": up_res.get("evidence_id", ""),
                "sha256": up_res.get("sha256", ""),
                "stage": up_res.get("stage", ""),
            }
        except Exception as up_exc:
            evidence_summary = {"has_attachment": True, "upload_status": "UPLOAD_FAILED", "error": str(up_exc)}

    now_ms = int(time.time() * 1000)
    if intent_eval and (intent_eval.get("action_card") is not None or intent_eval.get("approval_status") == "NEEDS_CLARIFICATION" or intent_eval.get("intent_category") != "GENERAL_HELP"):
        reply_text = str(intent_eval.get("reply") or "").strip()
        if reply_text:
            try:
                _persist_turn(db, payload, reply_text, "strictrecords-rules-engine", now_ms)
            except Exception as db_err:
                logger.debug("Gemini help chat persistence skipped: %s", db_err)
            handler._send_json(
                {
                    "success": True,
                    "reply": reply_text,
                    "provider": "strictrecords_rules_engine",
                    "model": "authoritative-policy",
                    "response_timestamp_ms": now_ms,
                    "conversation_id": str(payload.get("conversation_id") or ""),
                    "request_id": intent_eval.get("request_id") or "",
                    "intent_category": intent_eval.get("intent_category") or "GENERAL_HELP",
                    "approval_status": intent_eval.get("approval_status") or "INFO_ONLY",
                    "requires_confirmation": bool(intent_eval.get("requires_confirmation")),
                    "action_card": intent_eval.get("action_card"),
                    "backend_status": intent_eval.get("backend_status") or intent_eval.get("approval_status"),
                    "windows_sync_status": intent_eval.get("windows_sync_status") or "",
                    "evidence_summary": intent_eval.get("evidence_summary") or evidence_summary,
                },
                status=200,
            )
            return

    from core.lmstudio_validator import LMStudioValidator
    validator = LMStudioValidator()
    audit = validator.model_audit()
    if not audit.get("ok"):
        handler._send_json(
            {
                "success": False,
                "error": audit.get("error") or "Local Gemma 4B model is not loaded.",
                "recovery_hint": audit.get("recovery_hint") or "Start LM Studio on port 1234 and load google/gemma-4-e4b.",
                "requires_model_recovery": True,
                "model_audit": audit,
                "evidence_summary": evidence_summary,
                "status": 503,
            },
            status=503,
        )
        return

    if img_obj and img_obj.get("image_base64") and consent_granted:
        try:
            from core.service_health_matrix import _model_supports_vision
            model_name = str(audit.get("model_name") or "")
            if not _model_supports_vision(model_name, audit):
                handler._send_json(
                    {
                        "success": False,
                        "error": f"Image uploaded safely, but configured Gemma model ({model_name}) does not support image analysis. Switch to a vision-capable Gemma model or ask for review.",
                        "model_audit": audit,
                        "evidence_summary": evidence_summary,
                        "status": 422,
                    },
                    status=422,
                )
                return
        except Exception:
            pass

    executed_tools: List[Dict[str, Any]] = []
    try:
        from core.gemma_tools import execute_tool, openai_tool_schemas
        messages = _build_messages(payload)
        tool_schemas = openai_tool_schemas() if db is not None else None
        res = validator.infer_chat_with_tools(messages=messages, tools=tool_schemas, max_tokens=300, timeout=70, temperature=0.2)

        # Up to 3 bounded tool-calling rounds executed purely via validated backend tools
        account_id = str(payload.get("account_id") or "user_lok")
        user_id = str(payload.get("user_id") or "local_device_owner")
        device_id = str(payload.get("device_id") or "android_phone")
        rounds = 0
        while res.get("tool_calls") and rounds < 3 and db is not None:
            rounds += 1
            messages.append(res.get("raw_message") or {"role": "assistant", "content": res.get("reply") or "", "tool_calls": res["tool_calls"]})
            for tc in res["tool_calls"]:
                fn = (tc.get("function") or {})
                t_name = str(fn.get("name") or "").strip()
                raw_args = fn.get("arguments") or "{}"
                try:
                    t_args = json.loads(raw_args) if isinstance(raw_args, str) else dict(raw_args)
                except Exception:
                    t_args = {}
                t_res = execute_tool(
                    db,
                    restriction_mgr,
                    t_name,
                    t_args,
                    account_id=account_id,
                    user_id=user_id,
                    device_id=device_id,
                    request_id=str(payload.get("request_id") or ""),
                )
                executed_tools.append({"tool": t_name, "arguments": t_args, "result": t_res})
                messages.append({
                    "role": "tool",
                    "tool_call_id": str(tc.get("id") or f"call_{rounds}_{t_name}"),
                    "name": t_name,
                    "content": json.dumps(t_res, ensure_ascii=False, default=str)[:4000],
                })
            next_tools = tool_schemas if rounds < 2 else None
            res = validator.infer_chat_with_tools(messages=messages, tools=next_tools, max_tokens=280, timeout=70, temperature=0.2)
    except Exception as exc:
        logger.warning("Local LM Studio Gemini Help chat unavailable: %s", exc)
        handler._send_json(
            {
                "success": False,
                "error": f"Local Gemma 4B model error ({type(exc).__name__}): {exc}",
                "recovery_hint": "Verify google/gemma-4-e4b is loaded and healthy in LM Studio on http://127.0.0.1:1234/v1.",
                "requires_model_recovery": True,
                "model_audit": validator.model_audit(),
                "evidence_summary": evidence_summary,
                "status": 503,
            },
            status=503,
        )
        return

    reply_text = str(res.get("reply") or "").strip()
    if not reply_text and executed_tools:
        reply_text = str((executed_tools[-1].get("result") or {}).get("reply") or "Completed backend action.").strip()
    if not reply_text:
        handler._send_json(
            {"success": False, "error": "Local Gemma 4B model returned an empty reply.", "model_audit": audit, "status": 502},
            status=502,
        )
        return

    model_name = str(res.get("model") or "google/gemma-4-e4b")
    try:
        _persist_turn(db, payload, reply_text, model_name, now_ms)
    except Exception as db_err:
        logger.debug("Gemini help chat persistence skipped: %s", db_err)

    usage = res.get("usage") or {}
    last_tool_res = (executed_tools[-1].get("result") or {}) if executed_tools else {}
    handler._send_json(
        {
            "success": True,
            "reply": reply_text,
            "provider": "lm_studio_local",
            "model": model_name,
            "model_audit": audit,
            "executed_tools": executed_tools,
            "response_timestamp_ms": now_ms,
            "conversation_id": str(payload.get("conversation_id") or ""),
            "request_id": last_tool_res.get("request_id") or str(payload.get("request_id") or ""),
            "intent_category": "TOOL_EXECUTED" if executed_tools else "GENERAL_HELP",
            "approval_status": last_tool_res.get("approval_status", "INFO_ONLY") if executed_tools else "INFO_ONLY",
            "transaction_id": last_tool_res.get("transaction_id") or last_tool_res.get("audit_id") or "",
            "backend_status": "ONLINE_SAVED" if (executed_tools and last_tool_res.get("success")) else last_tool_res.get("approval_status", ""),
            "windows_sync_status": last_tool_res.get("windows_sync_status") or "",
            "evidence_summary": evidence_summary,
            "token_usage": {
                "prompt_tokens": int(usage.get("prompt_tokens") or 0),
                "completion_tokens": int(usage.get("completion_tokens") or 0),
                "total_tokens": int(usage.get("total_tokens") or 0),
            },
        },
        status=200,
    )


def _handle_history(handler: Any, payload: Dict[str, Any]) -> None:
    db = getattr(handler, "db", None)
    if db is None:
        handler._send_json({"success": True, "conversations": [], "messages": []}, status=200)
        return
    _ensure_tables(db)
    action = str(payload.get("action") or "LIST_CONVERSATIONS").upper()
    user_id = str(payload.get("user_id") or "user_lok").strip()

    if action == "LIST_CONVERSATIONS":
        limit = max(1, min(100, int(payload.get("limit") or 40)))
        with db._connect() as conn:
            rows = conn.execute(
                """
                SELECT conversation_id, user_id, title, screen_context, evidence_submission_id, updated_at_ms
                FROM gemini_help_conversations
                WHERE user_id = ?
                ORDER BY updated_at_ms DESC
                LIMIT ?
                """,
                (user_id, limit),
            ).fetchall()
        convs = [
            {
                "conversation_id": r[0],
                "user_id": r[1],
                "title": r[2],
                "screen_context": r[3],
                "evidence_submission_id": r[4],
                "updated_at_ms": r[5],
            }
            for r in rows
        ]
        handler._send_json({"success": True, "conversations": convs}, status=200)
        return

    if action == "UPSERT_CONVERSATION":
        conv_id = str(payload.get("conversation_id") or "").strip()
        if conv_id:
            with db._connect() as conn:
                conn.execute(
                    """
                    INSERT OR REPLACE INTO gemini_help_conversations
                    (conversation_id, user_id, title, screen_context, evidence_submission_id, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    (
                        conv_id,
                        user_id,
                        str(payload.get("title") or "StrictRecords Help"),
                        str(payload.get("screen_context") or "HOME"),
                        str(payload.get("evidence_submission_id") or ""),
                        int(payload.get("updated_at_ms") or time.time() * 1000),
                    ),
                )
                for m in (payload.get("messages") or [])[-50:]:
                    if not isinstance(m, dict) or not m.get("message_id"):
                        continue
                    conn.execute(
                        """
                        INSERT OR REPLACE INTO gemini_help_messages
                        (message_id, conversation_id, user_id, role, content, created_at_ms, response_at_ms, provider, model, request_id, context_references_json)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        (
                            str(m.get("message_id")),
                            conv_id,
                            user_id,
                            str(m.get("role") or "user"),
                            str(m.get("content") or ""),
                            int(m.get("created_at_ms") or 0),
                            m.get("response_at_ms"),
                            str(m.get("provider") or ""),
                            str(m.get("model") or ""),
                            str(m.get("request_id") or ""),
                            json.dumps(m.get("context_references") or []),
                        ),
                    )
                conn.commit()
        handler._send_json({"success": True, "messages": []}, status=200)
        return

    if action == "DELETE_CONVERSATION":
        conv_id = str(payload.get("conversation_id") or "").strip()
        if conv_id:
            with db._connect() as conn:
                conn.execute("DELETE FROM gemini_help_messages WHERE conversation_id = ? AND user_id = ?", (conv_id, user_id))
                conn.execute("DELETE FROM gemini_help_conversations WHERE conversation_id = ? AND user_id = ?", (conv_id, user_id))
                conn.commit()
        handler._send_json({"success": True}, status=200)
        return

    handler._send_json({"success": False, "error": f"Unknown action: {action}"}, status=400)


def dispatch(handler: Any, method: str, path: str, qs: Optional[Dict[str, Any]] = None) -> bool:
    clean = urllib.parse.urlparse(path).path.rstrip("/")
    db = getattr(handler, "db", None) or getattr(getattr(handler, "server", None), "db", None)
    restriction_mgr = getattr(handler, "restriction_mgr", None) or getattr(getattr(handler, "server", None), "restriction_mgr", None)

    if method == "GET" and clean == "/api/gemini-help/requests":
        from core.gemini_assistant_engine import list_requests
        q = qs or {}
        account_id = str((q.get("account_id") or ["user_lok"])[0] or "user_lok")
        limit = int((q.get("limit") or ["50"])[0] or 50)
        handler._send_json({"success": True, "requests": list_requests(db, account_id=account_id, limit=limit)}, status=200)
        return True

    if method == "GET" and clean == "/api/gemini-help/privileges":
        from core.gemma_privilege_ops import get_privilege_config
        q = qs or {}
        account_id = str((q.get("account_id") or ["user_lok"])[0] or "user_lok")
        handler._send_json({"success": True, "config": get_privilege_config(db, account_id=account_id)}, status=200)
        return True

    if method == "GET" and clean == "/api/gemini-help/health":
        from core.service_health_matrix import collect_health_matrix
        handler._send_json(
            collect_health_matrix(
                db,
                restriction_mgr,
                firebase_sync_client=getattr(handler, "firebase_sync_client", None)
                or getattr(getattr(handler, "server", None), "firebase_sync_client", None),
                supabase_sync_client=getattr(handler, "supabase_sync_client", None)
                or getattr(getattr(handler, "server", None), "supabase_sync_client", None),
            ),
            status=200,
        )
        return True

    if method == "GET" and clean == "/api/gemini-help/model_audit":
        from core.lmstudio_validator import LMStudioValidator
        audit = LMStudioValidator().model_audit()
        handler._send_json({"success": bool(audit.get("ok")), "audit": audit}, status=200 if audit.get("ok") else 503)
        return True

    if method == "GET" and clean == "/api/gemini-help/tools":
        from core.gemma_tools import list_tool_schemas
        handler._send_json({"success": True, "tools": list_tool_schemas()}, status=200)
        return True

    if method == "GET" and clean == "/api/gemini-help/windows/pending":
        from core.service_health_matrix import list_pending_windows_sync
        q = qs or {}
        account_id = str((q.get("account_id") or ["user_lok"])[0] or "user_lok")
        handler._send_json({"success": True, "pending": list_pending_windows_sync(db, account_id=account_id)}, status=200)
        return True

    if method == "GET" and clean == "/api/gemini-help/audit":
        from core.gemma_privilege_ops import list_audit_log
        q = qs or {}
        account_id = str((q.get("account_id") or ["user_lok"])[0] or "user_lok")
        limit = int((q.get("limit") or ["50"])[0] or 50)
        handler._send_json({"success": True, "audit_log": list_audit_log(db, account_id=account_id, limit=limit)}, status=200)
        return True

    valid_posts = (
        "/api/gemini-help/chat",
        "/api/gemini-help/history",
        "/api/gemini-help/intent",
        "/api/gemini-help/action/execute",
        "/api/gemini-help/action/cancel",
        "/api/gemini-help/requests",
        "/api/gemini-help/requests/decide",
        "/api/gemini-help/privileges",
        "/api/gemini-help/evidence/upload",
        "/api/gemini-help/tools/execute",
        "/api/gemini-help/windows/heartbeat",
        "/api/gemini-help/windows/sync",
        "/api/gemini-help/android/heartbeat",
    )
    if method != "POST" or clean not in valid_posts:
        return False
    try:
        payload = _read_json_body(handler)
    except Exception as exc:
        handler._send_json({"success": False, "error": str(exc)}, status=400)
        return True

    if clean == "/api/gemini-help/chat":
        try:
            from core.service_health_matrix import record_component_heartbeat
            record_component_heartbeat(db, "android_client", "ONLINE", {"user_id": str(payload.get("user_id") or "local_device_owner")})
        except Exception:
            pass
        _handle_chat(handler, payload)
    elif clean == "/api/gemini-help/history":
        _handle_history(handler, payload)
    elif clean == "/api/gemini-help/intent":
        from core.gemini_assistant_engine import evaluate_intent
        if db is None:
            handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        else:
            handler._send_json(evaluate_intent(db, restriction_mgr, payload), status=200)
    elif clean == "/api/gemini-help/action/execute":
        from core.gemini_assistant_engine import execute_action
        if db is None:
            handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        else:
            res = execute_action(db, restriction_mgr, payload)
            handler._send_json(res, status=200 if res.get("success") else 400)
    elif clean == "/api/gemini-help/action/cancel":
        from core.gemini_assistant_engine import cancel_action
        if db is None:
            handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        else:
            res = cancel_action(db, payload)
            handler._send_json(res, status=200 if res.get("success") else 400)
    elif clean == "/api/gemini-help/requests":
        from core.gemini_assistant_engine import list_requests
        account_id = str(payload.get("account_id") or "user_lok")
        limit = int(payload.get("limit") or 50)
        handler._send_json({"success": True, "requests": list_requests(db, account_id=account_id, limit=limit)}, status=200)
    elif clean == "/api/gemini-help/requests/decide":
        from core.gemini_assistant_engine import decide_permission_request
        if db is None:
            handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        else:
            code, res = decide_permission_request(db, restriction_mgr, payload)
            handler._send_json(res, status=code)
    elif clean == "/api/gemini-help/privileges":
        from core.gemma_privilege_ops import set_privilege_config
        if db is None:
            handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        else:
            code, res = set_privilege_config(db, payload, account_id=str(payload.get("account_id") or "user_lok"))
            handler._send_json(res, status=code)
    elif clean == "/api/gemini-help/evidence/upload":
        from core.service_health_matrix import store_uploaded_evidence
        if db is None:
            handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        else:
            res = store_uploaded_evidence(db, payload)
            handler._send_json(res, status=200 if res.get("success") else 400)
    elif clean == "/api/gemini-help/tools/execute":
        from core.gemma_tools import execute_tool
        if db is None:
            handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        else:
            res = execute_tool(
                db,
                restriction_mgr,
                str(payload.get("tool") or payload.get("name") or ""),
                payload.get("arguments") or payload.get("params") or {},
                account_id=str(payload.get("account_id") or "user_lok"),
                user_id=str(payload.get("user_id") or "local_device_owner"),
                device_id=str(payload.get("device_id") or "android_phone"),
                request_id=str(payload.get("request_id") or ""),
            )
            handler._send_json(res, status=200 if res.get("success") else 400)
    elif clean == "/api/gemini-help/windows/heartbeat":
        from core.service_health_matrix import record_component_heartbeat
        st = str(payload.get("status") or "ONLINE").upper()
        hb = record_component_heartbeat(db, "windows_exe", st, payload, seen_online=(st == "ONLINE"))
        handler._send_json({"success": True, "heartbeat": hb}, status=200)
    elif clean == "/api/gemini-help/windows/sync":
        from core.service_health_matrix import reconcile_windows_sync
        if db is None:
            handler._send_json({"success": False, "error": "Database unavailable"}, status=503)
        else:
            handler._send_json(reconcile_windows_sync(db, payload, restriction_mgr=restriction_mgr), status=200)
    elif clean == "/api/gemini-help/android/heartbeat":
        from core.service_health_matrix import record_component_heartbeat
        st = str(payload.get("status") or "ONLINE").upper()
        hb = record_component_heartbeat(db, "android_client", st, payload, seen_online=(st == "ONLINE"))
        handler._send_json({"success": True, "heartbeat": hb}, status=200)
    return True
