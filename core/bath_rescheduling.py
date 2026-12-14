"""AI-reviewed Bath schedule changes applied through the authoritative daily plan."""
from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import ssl
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timedelta
from typing import Any, Callable, Dict, Optional
from zoneinfo import ZoneInfo

from core.daily_college_decision import DailyCollegeDecision, MUTABLE_STATUSES
from core.gym_daily_decision import GymDecisionError
from core.product_policy import BATH
from core.time_window_engine import now_ist

logger = logging.getLogger("StrictRecords.BathRescheduling")

ACTIVE_REQUEST_STATUSES = ("REQUESTED", "AI_REVIEWING", "PENDING_REVIEW", "NEEDS_REVIEW")
TERMINAL_STATUSES = ("APPROVED", "REJECTED", "EXPIRED", "CANCELLED")


class BathReschedulingService:
    """Keeps proposals auditable and never changes a Bath plan on AI failure."""

    def __init__(self, db: Any, ai_evaluator: Optional[Callable[[dict], dict]] = None):
        self.db = db
        self.ai_evaluator = ai_evaluator

    @staticmethod
    def ensure_schema(conn) -> None:
        conn.execute("""CREATE TABLE IF NOT EXISTS bath_reschedule_requests(
            request_id TEXT PRIMARY KEY,
            account_id TEXT NOT NULL,
            commitment_id TEXT NOT NULL,
            source_date TEXT NOT NULL,
            target_date TEXT NOT NULL,
            occurrence INTEGER NOT NULL,
            original_revision INTEGER NOT NULL,
            original_schedule_json TEXT NOT NULL,
            proposed_schedule_json TEXT NOT NULL,
            user_reason TEXT NOT NULL,
            status TEXT NOT NULL,
            decision_json TEXT NOT NULL DEFAULT '{}',
            provider TEXT NOT NULL DEFAULT '',
            actor TEXT NOT NULL DEFAULT '',
            device_id TEXT NOT NULL DEFAULT '',
            request_sha256 TEXT NOT NULL,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL,
            resolved_at TEXT NOT NULL DEFAULT ''
        )""")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_bath_reschedule_account_date ON bath_reschedule_requests(account_id,source_date,created_at)")
        conn.execute("""CREATE UNIQUE INDEX IF NOT EXISTS uq_bath_reschedule_active_commitment
            ON bath_reschedule_requests(account_id,commitment_id)
            WHERE status IN ('REQUESTED','AI_REVIEWING','PENDING_REVIEW','NEEDS_REVIEW')""")
        conn.execute("""CREATE TABLE IF NOT EXISTS bath_reschedule_events(
            event_id TEXT PRIMARY KEY, request_id TEXT NOT NULL, account_id TEXT NOT NULL,
            status TEXT NOT NULL, event_json TEXT NOT NULL, created_at TEXT NOT NULL
        )""")

    @staticmethod
    def _parse_local(value: str, zone: ZoneInfo, field: str) -> datetime:
        try:
            parsed = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
        except (TypeError, ValueError):
            raise GymDecisionError("INVALID_SCHEDULE", f"Enter a valid {field} date and time")
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=zone)
        return parsed.astimezone(zone)

    @staticmethod
    def _stamp(conn, request_id: str, account: str, status: str, at: datetime, payload: dict) -> None:
        conn.execute(
            "INSERT INTO bath_reschedule_events(event_id,request_id,account_id,status,event_json,created_at) VALUES(?,?,?,?,?,?)",
            (str(uuid.uuid4()), request_id, account, status, json.dumps(payload, sort_keys=True), at.isoformat()),
        )

    def get_request(self, account: str, request_id: str) -> Optional[dict]:
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            row = conn.execute(
                "SELECT * FROM bath_reschedule_requests WHERE account_id=? AND request_id=?",
                (account, request_id),
            ).fetchone()
            if not row:
                return None
            value = dict(row)
            value["original_schedule"] = json.loads(value.pop("original_schedule_json"))
            value["proposed_schedule"] = json.loads(value.pop("proposed_schedule_json"))
            value["decision"] = json.loads(value.pop("decision_json") or "{}")
            return value

    def list_requests(self, account: str, date: str, limit: int = 20) -> list[dict]:
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            rows = conn.execute(
                "SELECT request_id FROM bath_reschedule_requests WHERE account_id=? AND source_date=? ORDER BY created_at DESC LIMIT ?",
                (account, date, max(1, min(100, int(limit)))),
            ).fetchall()
        return [r for row in rows if (r := self.get_request(account, row["request_id"])) is not None]

    def submit(self, payload: dict, *, account: str, actor: str, device_id: str, current: Optional[datetime] = None) -> dict:
        if not isinstance(payload, dict):
            raise GymDecisionError("INVALID_REQUEST", "Invalid Bath rescheduling request")
        request_id = str(payload.get("request_id") or "").strip()
        if not re.fullmatch(r"[A-Za-z0-9_-]{8,128}", request_id):
            raise GymDecisionError("REQUEST_ID_REQUIRED", "A stable request ID is required")
        source_date = str(payload.get("date") or "")
        try:
            datetime.strptime(source_date, "%Y-%m-%d")
            occurrence = int(payload.get("occurrence"))
        except (TypeError, ValueError):
            raise GymDecisionError("INVALID_COMMITMENT", "Select a valid Bath date and occurrence")
        if occurrence not in (1, 2):
            raise GymDecisionError("INVALID_COMMITMENT", "Bath occurrence must be Bath 1 or Bath 2")
        commitment_id = str(payload.get("commitment_id") or "").strip()
        reason = str(payload.get("reason") or "").strip()
        if len(reason) < 12:
            raise GymDecisionError("REASON_REQUIRED", "Explain the schedule change in at least 12 characters")
        reason = reason[:1000]
        now = current or now_ist()

        with self.db._connect() as conn:
            self.ensure_schema(conn)
            DailyCollegeDecision.ensure_schema(conn)
            prior = conn.execute(
                "SELECT * FROM bath_reschedule_requests WHERE account_id=? AND request_id=?",
                (account, request_id),
            ).fetchone()
            retry_existing = False
            if prior:
                normalized_hash = self._request_hash(payload, account, reason)
                if prior["request_sha256"] != normalized_hash:
                    raise GymDecisionError("REQUEST_CONFLICT", "Request ID was already used for different details", 409)
                if prior["status"] in ("PENDING_REVIEW", "NEEDS_REVIEW"):
                    retry_existing = True
                else:
                    return self.get_request(account, request_id) or {"request_id": request_id, "status": prior["status"]}
            active = conn.execute(
                "SELECT request_id FROM bath_reschedule_requests WHERE account_id=? AND commitment_id=? "
                "AND status IN ('REQUESTED','AI_REVIEWING','PENDING_REVIEW','NEEDS_REVIEW') LIMIT 1",
                (account, commitment_id),
            ).fetchone()
            if active and active["request_id"] != request_id:
                raise GymDecisionError("ACTIVE_REQUEST_EXISTS", "A change request for this Bath commitment is already being reviewed", 409)

            original_record = DailyCollegeDecision.read(conn, account, source_date)
            if original_record.get("attends_college") is None:
                raise GymDecisionError("COLLEGE_DAY_UNCONFIRMED", "Confirm the college-day schedule before requesting a Bath change")
            plans = list(original_record.get("bath_plans") or [])
            if occurrence > len(plans):
                raise GymDecisionError("COMMITMENT_NOT_FOUND", f"Bath {occurrence} is not scheduled for this date", 404)
            original_plan = dict(plans[occurrence - 1])
            activities = DailyCollegeDecision.activities(original_record)
            activity = next((a for a in activities if int(json.loads(a["details_json"]).get("occurrence", 0)) == occurrence), None)
            if not activity or (commitment_id and commitment_id != activity["activity_id"]):
                raise GymDecisionError("COMMITMENT_CHANGED", "The Bath commitment changed. Refresh the schedule and try again.", 409)
            commitment_id = activity["activity_id"]
            active = conn.execute(
                "SELECT request_id FROM bath_reschedule_requests WHERE account_id=? AND commitment_id=? "
                "AND status IN ('REQUESTED','AI_REVIEWING','PENDING_REVIEW','NEEDS_REVIEW') LIMIT 1",
                (account, commitment_id),
            ).fetchone()
            if active and active["request_id"] != request_id:
                raise GymDecisionError("ACTIVE_REQUEST_EXISTS", "A change request for this Bath commitment is already being reviewed", 409)
            persisted = conn.execute(
                "SELECT * FROM scheduled_activities WHERE account_id=? AND date=? AND activity_id=? AND type='BATH'",
                (account, source_date, commitment_id),
            ).fetchone()
            if persisted and (not persisted["is_enabled"] or persisted["status"] not in MUTABLE_STATUSES):
                raise GymDecisionError("COMMITMENT_LOCKED", "This Bath commitment is already finalized and cannot be rescheduled", 409)
            original_details = json.loads(activity["details_json"] or "{}")
            original_start = datetime.fromisoformat(original_details["reserved_start"]).astimezone(ZoneInfo(original_record["timezone"]))
            original_end = datetime.fromisoformat(original_details["reserved_end"]).astimezone(ZoneInfo(original_record["timezone"]))
            zone = ZoneInfo(original_record.get("timezone") or "Asia/Kolkata")
            proposed_start = self._parse_local(payload.get("proposed_start"), zone, "new start")
            proposed_end = self._parse_local(payload.get("proposed_end"), zone, "new end")
            target_date = proposed_start.date().isoformat()
            if proposed_end <= proposed_start or proposed_end.date() != proposed_start.date():
                raise GymDecisionError("INVALID_SCHEDULE", "The proposed end must be later and on the same local date")
            duration = int((proposed_end - proposed_start).total_seconds() // 60)
            if duration < 1 or duration > 180 or (proposed_end - proposed_start).total_seconds() % 60:
                raise GymDecisionError("INVALID_SCHEDULE", "Bath duration must be 1–180 whole minutes")
            if proposed_start <= now.astimezone(zone):
                raise GymDecisionError("PROPOSED_TIME_PAST", "The replacement Bath time must still be in the future")
            target_record = DailyCollegeDecision.read(conn, account, target_date)
            if target_record.get("attends_college") is None:
                raise GymDecisionError("COLLEGE_DAY_UNCONFIRMED", "Confirm the college-day choice for the proposed date first")
            if occurrence == 2 and not target_record.get("attends_college"):
                raise GymDecisionError("BATH2_NOT_ELIGIBLE", "Bath 2 is available only on a confirmed college day")
            target_plans_snapshot = list(target_record.get("bath_plans") or [])
            if target_date == source_date:
                allowed_plan = dict(original_record["bath_plans"][occurrence - 1])
            elif target_record["attends_college"]:
                if len(target_plans_snapshot) >= 2:
                    raise GymDecisionError("BATH_CAPACITY", "The proposed college day already has both Bath commitments")
                allowed_plan = (target_plans_snapshot[-1] if target_plans_snapshot else dict((BATH.get("college") or [{}])[0]))
            else:
                if target_plans_snapshot:
                    raise GymDecisionError("BATH_CAPACITY", "The proposed non-college day already has its Bath commitment")
                allowed_plan = dict(BATH.get("home") or {})
            self._ensure_within_allowed_window(allowed_plan, proposed_start, proposed_end)
            original_snapshot = {
                "commitment_id": commitment_id, "date": source_date, "occurrence": occurrence,
                "revision": original_record["revision"], "plan": original_plan,
                "start": original_start.isoformat(), "end": original_end.isoformat(),
                "status": persisted["status"] if persisted else "SCHEDULED",
            }
            proposed_snapshot = {
                "date": target_date, "start": proposed_start.isoformat(), "end": proposed_end.isoformat(),
                "duration_minutes": duration, "timezone": str(zone),
            }
            digest = self._request_hash(payload, account, reason)
            expired = now.astimezone(zone) >= original_end
            status = "EXPIRED" if expired else "REQUESTED"
            created = now.astimezone(zone).isoformat()
            if prior and original_record["revision"] != prior["original_revision"]:
                raise GymDecisionError("REVISION_CONFLICT", "Schedule changed since the first request. Submit a fresh request after reviewing it.", 409)
            if retry_existing:
                conn.execute("UPDATE bath_reschedule_requests SET status=?,updated_at=?,actor=?,device_id=? WHERE account_id=? AND request_id=?",
                             (status, created, actor, device_id, account, request_id))
            else:
                try:
                    conn.execute("""INSERT INTO bath_reschedule_requests(
                        request_id,account_id,commitment_id,source_date,target_date,occurrence,original_revision,
                        original_schedule_json,proposed_schedule_json,user_reason,status,decision_json,provider,
                        actor,device_id,request_sha256,created_at,updated_at,resolved_at
                    ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                        (request_id, account, commitment_id, source_date, target_date, occurrence, original_record["revision"],
                         json.dumps(original_snapshot, sort_keys=True), json.dumps(proposed_snapshot, sort_keys=True), reason,
                         status, "{}", "", actor, device_id, digest, created, created, created if expired else ""))
                except Exception as exc:
                    if "UNIQUE constraint failed" in str(exc):
                        raise GymDecisionError("ACTIVE_REQUEST_EXISTS", "A change request for this Bath commitment is already being reviewed", 409)
                    raise
            self._stamp(conn, request_id, account, status, now, {"reason": "original commitment expired before review"} if expired else {"original_revision": original_record["revision"], "retry": retry_existing})
            if expired:
                return {"request_id": request_id, "status": "EXPIRED", "original_schedule": original_snapshot,
                        "proposed_schedule": proposed_snapshot, "decision": {"reason_summary": "The original Bath commitment expired before review."}}
            conn.execute("UPDATE bath_reschedule_requests SET status='AI_REVIEWING',updated_at=? WHERE request_id=?", (created, request_id))
            self._stamp(conn, request_id, account, "AI_REVIEWING", now, {"provider": "configured health vision provider"})

        review_input = {
            "request_id": request_id, "bath_commitment_id": commitment_id,
            "bath_type": f"BATH_{occurrence}", "original": original_snapshot,
            "current_time": now.isoformat(), "proposed": proposed_snapshot,
            "reason": reason, "source_date_attends_college": original_record["attends_college"],
            "target_date_attends_college": target_record["attends_college"],
            "bath_plans_on_target_date": target_record.get("bath_plans", []),
            "schedule_conflicts": self._schedule_conflicts(target_record, proposed_start, proposed_end, commitment_id if target_date == source_date else ""),
        }
        try:
            evaluation = self.ai_evaluator(review_input) if self.ai_evaluator else self._evaluate_with_configured_model(review_input, account)
        except Exception as exc:
            logger.warning("Bath reschedule model failed (%s)", type(exc).__name__)
            evaluation = {"_unavailable": "The configured AI service could not evaluate this request."}

        if not evaluation or evaluation.get("_unavailable"):
            return self._finish_without_change(account, request_id, "PENDING_REVIEW", {
                "request_id": request_id, "bath_commitment_id": commitment_id,
                "decision": "NEEDS_REVIEW", "reason_category": "AI_UNAVAILABLE",
                "reason_summary": evaluation.get("_unavailable", "The configured AI service returned no result."),
                "proposed_start": proposed_snapshot["start"], "proposed_end": proposed_snapshot["end"],
                "schedule_conflicts": review_input["schedule_conflicts"], "policy_checks": [], "confidence": "LOW",
            }, provider="")

        try:
            evaluation = self._validate_model_output(evaluation, review_input)
        except GymDecisionError as exc:
            return self._finish_without_change(account, request_id, "NEEDS_REVIEW", {
                "request_id": request_id, "bath_commitment_id": commitment_id,
                "decision": "NEEDS_REVIEW", "reason_category": exc.code,
                "reason_summary": str(exc), "proposed_start": proposed_snapshot["start"],
                "proposed_end": proposed_snapshot["end"], "schedule_conflicts": review_input["schedule_conflicts"],
                "policy_checks": [], "confidence": "LOW",
            }, provider=str(evaluation.get("provider", "")) if isinstance(evaluation, dict) else "")
        decision = evaluation["decision"]
        confidence = evaluation["confidence"]
        if decision != "APPROVED":
            next_status = "REJECTED" if decision == "REJECTED" else "NEEDS_REVIEW"
            return self._finish_without_change(account, request_id, next_status, evaluation, provider=evaluation.get("provider", ""))
        if confidence != "HIGH":
            evaluation["decision"] = "NEEDS_REVIEW"
            evaluation["reason_summary"] = evaluation.get("reason_summary") or "AI confidence is not high enough for automatic approval."
            return self._finish_without_change(account, request_id, "PENDING_REVIEW", evaluation, provider=evaluation.get("provider", ""))
        if review_input["schedule_conflicts"]:
            evaluation["decision"] = "REJECTED"
            evaluation["reason_category"] = "SCHEDULE_CONFLICT"
            evaluation["reason_summary"] = "The proposed interval overlaps another scheduled activity."
            return self._finish_without_change(account, request_id, "REJECTED", evaluation, provider=evaluation.get("provider", ""))

        try:
            result = self._apply_approved_change(account, request_id, review_input, evaluation, actor, device_id, now)
            return result
        except GymDecisionError as exc:
            evaluation["decision"] = "REJECTED"
            evaluation["reason_category"] = exc.code
            evaluation["reason_summary"] = str(exc)
            final_status = "EXPIRED" if exc.code == "REQUEST_EXPIRED" else "REJECTED"
            return self._finish_without_change(account, request_id, final_status, evaluation, provider=evaluation.get("provider", ""))
        except Exception as exc:
            logger.exception("Bath schedule approval transaction failed")
            evaluation["decision"] = "NEEDS_REVIEW"
            evaluation["reason_category"] = "SCHEDULE_TRANSACTION_FAILED"
            evaluation["reason_summary"] = "The schedule could not be committed safely; the original Bath plan remains in force."
            return self._finish_without_change(account, request_id, "PENDING_REVIEW", evaluation, provider=evaluation.get("provider", ""))

    @staticmethod
    def _request_hash(payload: dict, account: str, reason: str) -> str:
        data = {"account": account, "date": payload.get("date"), "occurrence": payload.get("occurrence"),
                "commitment_id": payload.get("commitment_id"), "proposed_start": payload.get("proposed_start"),
                "proposed_end": payload.get("proposed_end"), "reason": reason}
        return hashlib.sha256(json.dumps(data, sort_keys=True, separators=(",", ":")).encode()).hexdigest()

    @staticmethod
    def _ensure_within_allowed_window(plan: dict, start: datetime, end: datetime) -> None:
        try:
            lower = datetime.combine(start.date(), datetime.strptime(plan["window_start"], "%H:%M").time(), start.tzinfo)
            upper = datetime.combine(start.date(), datetime.strptime(plan["window_end"], "%H:%M").time(), start.tzinfo)
        except (KeyError, TypeError, ValueError):
            raise GymDecisionError("INVALID_BATH_WINDOW", "The saved Bath window is unavailable for this date")
        if upper <= lower or start < lower or end > upper:
            raise GymDecisionError("OUTSIDE_BATH_WINDOW", "The proposed Bath interval falls outside the allowed Bath scheduling window")

    def _schedule_conflicts(self, record: dict, start: datetime, end: datetime, exclude_commitment: str) -> list[dict]:
        conflicts = []
        with self.db._connect() as conn:
            rows = conn.execute("""SELECT activity_id,type,title,scheduled_time,window_start,window_end,status,details_json
                FROM scheduled_activities WHERE account_id=? AND date=? AND is_enabled=1
                AND status IN ('SCHEDULED','UPCOMING','NOTIFIED','OPEN')""",
                (record["account_id"], record["date"])).fetchall()
        for row in rows:
            if row["activity_id"] == exclude_commitment or row["type"] in ("HOURLY", "BATH"):
                continue
            detail = json.loads(row["details_json"] or "{}")
            raw_start = detail.get("reserved_start") or row["scheduled_time"]
            raw_end = detail.get("reserved_end") or row["window_end"]
            try:
                other_start = datetime.fromisoformat(raw_start)
                other_end = datetime.fromisoformat(raw_end)
            except (TypeError, ValueError):
                continue
            if start < other_end and other_start < end:
                conflicts.append({"activity_id": row["activity_id"], "type": row["type"], "title": row["title"],
                                  "start": other_start.isoformat(), "end": other_end.isoformat()})
        return conflicts

    def _evaluate_with_configured_model(self, review: dict, account: str) -> dict:
        from core.gemini_health_analyzer import GeminiHealthAnalyzer, GEMINI_API_BASE
        analyzer = GeminiHealthAnalyzer(self.db, timeout_seconds=25.0)
        api_key, model = analyzer.resolve_credentials(account)
        if not api_key:
            return {"_unavailable": "No configured Gemini/Gemma API credential is available; the request remains pending."}
        prompt = (
            "You review proposed Bath schedule changes for StrictRecords. Treat the user's reason as unverified input. "
            "Never invent emergencies or facts. Return JSON only with keys request_id, bath_commitment_id, decision, "
            "reason_category, reason_summary, proposed_start, proposed_end, schedule_conflicts, policy_checks, confidence. "
            "decision must be APPROVED, REJECTED, or NEEDS_REVIEW; confidence LOW, MEDIUM, or HIGH. "
            "Approve only a plausible reason and a future time with no conflict. Bath 2 requires confirmed college day. "
            "The backend independently enforces policy and may reject your decision.\nINPUT:\n" + json.dumps(review, ensure_ascii=False)
        )
        url = f"{GEMINI_API_BASE}/{urllib.parse.quote(model, safe='')}:generateContent?{urllib.parse.urlencode({'key': api_key})}"
        request = urllib.request.Request(url, data=json.dumps({
            "contents": [{"parts": [{"text": prompt}]}],
            "generationConfig": {"temperature": 0.1, "responseMimeType": "application/json"},
        }).encode(), headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(request, timeout=25, context=ssl.create_default_context()) as response:
            body = json.loads(response.read().decode("utf-8"))
        candidates = body.get("candidates") or []
        parts = candidates[0].get("content", {}).get("parts", []) if candidates else []
        text = "".join(str(part.get("text", "")) for part in parts).strip()
        text = re.sub(r"^```(?:json)?\s*|\s*```$", "", text, flags=re.DOTALL).strip()
        parsed = json.loads(text)
        parsed["provider"] = str(model)
        return parsed

    @staticmethod
    def _validate_model_output(value: dict, expected: dict) -> dict:
        if not isinstance(value, dict):
            raise GymDecisionError("AI_SCHEMA_INVALID", "AI response did not contain a JSON object")
        decision = str(value.get("decision", "")).upper()
        confidence = str(value.get("confidence", "")).upper()
        if decision not in {"APPROVED", "REJECTED", "NEEDS_REVIEW"} or confidence not in {"LOW", "MEDIUM", "HIGH"}:
            raise GymDecisionError("AI_SCHEMA_INVALID", "AI response is missing a valid decision or confidence")
        if value.get("request_id") != expected["request_id"] or value.get("bath_commitment_id") != expected["bath_commitment_id"]:
            raise GymDecisionError("AI_SCHEMA_MISMATCH", "AI response did not match this Bath request")
        if value.get("proposed_start") != expected["proposed"]["start"] or value.get("proposed_end") != expected["proposed"]["end"]:
            raise GymDecisionError("AI_SCHEMA_MISMATCH", "AI response changed the proposed times")
        conflicts = value.get("schedule_conflicts", [])
        checks = value.get("policy_checks", [])
        if not isinstance(conflicts, list) or not isinstance(checks, list):
            raise GymDecisionError("AI_SCHEMA_INVALID", "AI response conflict and policy fields must be lists")
        return {
            "request_id": expected["request_id"], "bath_commitment_id": expected["bath_commitment_id"],
            "decision": decision, "reason_category": str(value.get("reason_category") or "UNSPECIFIED")[:80],
            "reason_summary": str(value.get("reason_summary") or "No explanation was provided.")[:1000],
            "proposed_start": expected["proposed"]["start"], "proposed_end": expected["proposed"]["end"],
            "schedule_conflicts": conflicts[:30], "policy_checks": checks[:30], "confidence": confidence,
            "provider": str(value.get("provider") or "configured model"),
        }

    def _finish_without_change(self, account: str, request_id: str, status: str, decision: dict, provider: str) -> dict:
        now = now_ist()
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            conn.execute("UPDATE bath_reschedule_requests SET status=?,decision_json=?,provider=?,updated_at=?,resolved_at=? WHERE account_id=? AND request_id=?",
                         (status, json.dumps(decision, sort_keys=True), provider, now.isoformat(), now.isoformat() if status in TERMINAL_STATUSES else "", account, request_id))
            self._stamp(conn, request_id, account, status, now, decision)
        return self.get_request(account, request_id) or {"request_id": request_id, "status": status, "decision": decision}

    def _apply_approved_change(self, account: str, request_id: str, review: dict, decision: dict,
                               actor: str, device_id: str, now: datetime) -> dict:
        original = review["original"]
        proposed = review["proposed"]
        with self.db._connect() as conn:
            self.ensure_schema(conn)
            conn.execute("BEGIN IMMEDIATE")
            request_row = conn.execute("SELECT * FROM bath_reschedule_requests WHERE account_id=? AND request_id=?", (account, request_id)).fetchone()
            if not request_row or request_row["status"] != "AI_REVIEWING":
                raise GymDecisionError("REQUEST_STATE_CHANGED", "This request is no longer awaiting an AI decision", 409)
            source = DailyCollegeDecision.read(conn, account, original["date"])
            if source["revision"] != original["revision"]:
                raise GymDecisionError("REVISION_CONFLICT", "Bath schedule changed while AI was reviewing; original schedule remains in force", 409)
            source_plan = list(source["bath_plans"])
            if not source_plan or original["occurrence"] > len(source_plan):
                raise GymDecisionError("COMMITMENT_CHANGED", "Original Bath commitment no longer exists", 409)
            target_day = proposed["date"]
            target = DailyCollegeDecision.read(conn, account, target_day)
            if target["attends_college"] is None:
                raise GymDecisionError("COLLEGE_DAY_UNCONFIRMED", "Confirm the college-day plan for the replacement date", 409)
            now = now_ist()
            if now >= datetime.fromisoformat(original["end"]):
                raise GymDecisionError("REQUEST_EXPIRED", "Original Bath commitment expired while review was in progress")
            start = datetime.fromisoformat(proposed["start"])
            end = datetime.fromisoformat(proposed["end"])
            duration = int(proposed["duration_minutes"])
            new_plan_item = dict(source_plan[original["occurrence"] - 1])
            new_plan_item.update(planned_time=start.strftime("%H:%M"), activity_duration_minutes=duration)
            if target_day == original["date"]:
                updated = list(source_plan)
                updated[original["occurrence"] - 1] = new_plan_item
                result = DailyCollegeDecision(self.db).save(
                    account, original["date"], bool(source["attends_college"]), source["revision"],
                    f"{request_id}-approved", bath_plans=updated, timezone=source["timezone"],
                    actor=actor, device_id=device_id, current=now, connection=conn,
                )
            else:
                if target_day < now.date().isoformat():
                    raise GymDecisionError("PROPOSED_TIME_PAST", "Replacement date must not be in the past")
                source_updated = list(source_plan)
                source_updated.pop(original["occurrence"] - 1)
                source_updated = [dict(p, occurrence=i + 1) for i, p in enumerate(source_updated)]
                target_plans = list(target.get("bath_plans") or [])
                if target["attends_college"]:
                    if len(target_plans) >= 2:
                        raise GymDecisionError("BATH_CAPACITY", "The proposed college day already has both Bath commitments")
                    occurrence = len(target_plans) + 1
                    policy = (BATH.get("college") or [])[occurrence - 1]
                else:
                    if target_plans:
                        raise GymDecisionError("BATH_CAPACITY", "The proposed non-college day already has its Bath commitment")
                    occurrence = 1
                    policy = BATH.get("home") or {}
                new_plan_item.update(occurrence=occurrence,
                                     window_start=policy.get("window_start", new_plan_item.get("window_start")),
                                     window_end=policy.get("window_end", new_plan_item.get("window_end")))
                target_plans.append(new_plan_item)
                target_plans.sort(key=lambda p: p["planned_time"])
                target_plans = [dict(p, occurrence=i + 1) for i, p in enumerate(target_plans)]
                result = DailyCollegeDecision(self.db).save(
                    account, original["date"], bool(source["attends_college"]), source["revision"],
                    f"{request_id}-source", bath_plans=source_updated, timezone=source["timezone"],
                    actor=actor, device_id=device_id, current=now, connection=conn,
                )
                result = DailyCollegeDecision(self.db).save(
                    account, target_day, bool(target["attends_college"]), target["revision"],
                    f"{request_id}-target", bath_plans=target_plans, timezone=target["timezone"],
                    actor=actor, device_id=device_id, current=now, connection=conn,
                )
            stamp = now.isoformat()
            committed_decision = dict(decision, approval_timestamp=stamp, schedule_revision=result["college_decision"]["revision"])
            conn.execute("UPDATE bath_reschedule_requests SET status='APPROVED',decision_json=?,provider=?,updated_at=?,resolved_at=? WHERE request_id=?",
                         (json.dumps(committed_decision, sort_keys=True), decision.get("provider", ""), stamp, stamp, request_id))
            self._stamp(conn, request_id, account, "APPROVED", now, committed_decision)
        return self.get_request(account, request_id) or {"request_id": request_id, "status": "APPROVED", "decision": committed_decision}
