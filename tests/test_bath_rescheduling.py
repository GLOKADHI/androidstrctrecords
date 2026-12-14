from datetime import datetime
import uuid
from unittest.mock import patch

import pytest

from core.bath_rescheduling import BathReschedulingService
from core.daily_college_decision import DailyCollegeDecision
from core.database import StrictRecordsDB
from core.gym_daily_decision import GymDecisionError
from core.time_window_engine import IST


NOW = datetime(2026, 10, 20, 10, 0, tzinfo=IST)
DAY = "2026-10-21"


@pytest.fixture
def bath_db(tmp_path):
    db = StrictRecordsDB(str(tmp_path / "bath-reschedule.sqlite"))
    decision = DailyCollegeDecision(db)
    result = decision.save(
        "user_lok", DAY, True, 0, str(uuid.uuid4()),
        bath_plans=[{
            "occurrence": 1, "planned_time": "07:30", "window_start": "07:30",
            "window_end": "08:30", "activity_duration_minutes": 30,
        }],
        timezone="Asia/Kolkata", actor="test", device_id="test", current=NOW,
    )
    record = result["college_decision"]
    activity = DailyCollegeDecision.activities(record)[0]
    return db, record, activity


def request_payload(activity, request_id=None, *, date=DAY, start="08:00", end="08:30", reason="Unexpected college schedule change"):
    return {
        "request_id": request_id or uuid.uuid4().hex,
        "date": date,
        "occurrence": 1,
        "commitment_id": activity["activity_id"],
        "proposed_start": f"{date}T{start}:00+05:30",
        "proposed_end": f"{date}T{end}:00+05:30",
        "reason": reason,
    }


def approving_model(review):
    return {
        "request_id": review["request_id"],
        "bath_commitment_id": review["bath_commitment_id"],
        "decision": "APPROVED",
        "reason_category": "SCHEDULE_CHANGE",
        "reason_summary": "The stated schedule conflict is plausible and the replacement remains within policy.",
        "proposed_start": review["proposed"]["start"],
        "proposed_end": review["proposed"]["end"],
        "schedule_conflicts": [],
        "policy_checks": ["future", "within_window", "college_day_eligible"],
        "confidence": "HIGH",
        "provider": "test-model",
    }


def test_approved_change_updates_authoritative_plan_and_keeps_original_record(bath_db):
    db, original, activity = bath_db
    service = BathReschedulingService(db, ai_evaluator=approving_model)
    with patch("core.bath_rescheduling.now_ist", return_value=NOW):
        result = service.submit(request_payload(activity), account="user_lok", actor="test", device_id="test", current=NOW)
    assert result["status"] == "APPROVED"
    assert result["original_schedule"]["start"].endswith("T07:30:00+05:30")
    assert result["decision"]["approval_timestamp"]
    updated = DailyCollegeDecision(db).get("user_lok", DAY)
    assert updated["revision"] == original["revision"] + 1
    assert updated["bath_plans"][0]["planned_time"] == "08:00"
    with db._connect() as conn:
        old = conn.execute("SELECT status,scheduled_time FROM scheduled_activities WHERE activity_id=?", (activity["activity_id"],)).fetchone()
        assert old["status"] == "CANCELLED"
        assert old["scheduled_time"].endswith("T07:30:00+05:30")


def test_ai_unavailable_stays_pending_and_retry_can_approve(bath_db):
    db, original, activity = bath_db
    payload = request_payload(activity)
    service = BathReschedulingService(db, ai_evaluator=lambda _: {"_unavailable": "provider unavailable"})
    with patch("core.bath_rescheduling.now_ist", return_value=NOW):
        pending = service.submit(payload, account="user_lok", actor="test", device_id="test", current=NOW)
    assert pending["status"] == "PENDING_REVIEW"
    assert DailyCollegeDecision(db).get("user_lok", DAY)["bath_plans"][0]["planned_time"] == "07:30"
    retry = BathReschedulingService(db, ai_evaluator=approving_model)
    with patch("core.bath_rescheduling.now_ist", return_value=NOW):
        approved = retry.submit(payload, account="user_lok", actor="test", device_id="test", current=NOW)
    assert approved["status"] == "APPROVED"
    assert DailyCollegeDecision(db).get("user_lok", DAY)["bath_plans"][0]["planned_time"] == "08:00"


def test_rejection_preserves_original_schedule_without_points_mutation(bath_db):
    db, original, activity = bath_db
    def reject(review):
        result = approving_model(review)
        result["decision"] = "REJECTED"
        result["reason_summary"] = "The explanation does not support this schedule change."
        return result
    with patch("core.bath_rescheduling.now_ist", return_value=NOW):
        result = BathReschedulingService(db, ai_evaluator=reject).submit(
            request_payload(activity), account="user_lok", actor="test", device_id="test", current=NOW)
    assert result["status"] == "REJECTED"
    assert DailyCollegeDecision(db).get("user_lok", DAY)["revision"] == original["revision"]
    assert DailyCollegeDecision(db).get("user_lok", DAY)["bath_plans"][0]["planned_time"] == "07:30"


def test_empty_reason_and_past_replacement_are_rejected_before_ai(bath_db):
    db, _, activity = bath_db
    service = BathReschedulingService(db, ai_evaluator=lambda _: pytest.fail("AI must not run"))
    with pytest.raises(GymDecisionError) as empty:
        service.submit(request_payload(activity, reason=" "), account="user_lok", actor="test", device_id="test", current=NOW)
    assert empty.value.code == "REASON_REQUIRED"
    with pytest.raises(GymDecisionError) as past:
        service.submit(request_payload(activity, start="06:00", end="06:30"), account="user_lok", actor="test", device_id="test", current=NOW)
    assert past.value.code == "OUTSIDE_BATH_WINDOW"


def test_duplicate_approval_is_idempotent(bath_db):
    db, original, activity = bath_db
    payload = request_payload(activity)
    service = BathReschedulingService(db, ai_evaluator=approving_model)
    with patch("core.bath_rescheduling.now_ist", return_value=NOW):
        first = service.submit(payload, account="user_lok", actor="test", device_id="test", current=NOW)
        second = service.submit(payload, account="user_lok", actor="test", device_id="test", current=NOW)
    assert first["status"] == second["status"] == "APPROVED"
    assert DailyCollegeDecision(db).get("user_lok", DAY)["revision"] == original["revision"] + 1


def test_second_active_request_for_same_commitment_is_blocked(bath_db):
    db, _, activity = bath_db
    service = BathReschedulingService(db, ai_evaluator=lambda _: {"_unavailable": "pending"})
    with patch("core.bath_rescheduling.now_ist", return_value=NOW):
        service.submit(request_payload(activity), account="user_lok", actor="test", device_id="test", current=NOW)
        with pytest.raises(GymDecisionError) as duplicate:
            service.submit(request_payload(activity), account="user_lok", actor="test", device_id="test", current=NOW)
    assert duplicate.value.code == "ACTIVE_REQUEST_EXISTS"
