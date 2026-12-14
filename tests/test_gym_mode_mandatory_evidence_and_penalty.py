"""
StrictRecords — Mandatory Gym Evidence & No-Submission Penalty Test Suite
========================================================================
Validates all 12 mandatory scenarios required by the Gym Mode enforcement specification:
  1. Gym Mode activated and evidence submitted successfully.
  2. Gym Mode activated but absolutely no evidence submitted (1 heart + 5 points penalty).
  3. Evidence submitted just before deadline.
  4. Evidence submitted after deadline.
  5. Evidence upload interrupted by network failure (PENDING_SYNC).
  6. Evidence submitted but AI validation pending (PENDING_REVIEW).
  7. Evidence rejected under existing validation policy (no zero-submission penalty).
  8. Gym activity cancelled with authorization (CANCELLED_WITH_AUTHORIZATION).
  9. Windows EXE restarted during active commitment.
  10. Android device offline during evidence window (no false penalty from stale connection).
  11. Duplicate deadline-processing events (idempotent, single deduction guarantee).
  12. Multiple gym commitments on different dates.
"""

from datetime import datetime, timedelta
import json
import pytest

from core.database import StrictRecordsDB
from core.gym_commitment_manager import (
    GymCommitmentManager,
    STATUS_CANCELLED_WITH_AUTHORIZATION,
    STATUS_EVIDENCE_PENDING,
    STATUS_EVIDENCE_SUBMITTED,
    STATUS_EVIDENCE_VERIFIED,
    STATUS_FAILED_NO_EVIDENCE,
    STATUS_GYM_ACTIVE,
    STATUS_PENDING_REVIEW,
    STATUS_PENDING_SYNC,
    STATUS_REJECTED,
    MSG_BEFORE_GYM,
    MSG_DURING_ACTIVITY,
    MSG_SUBMITTED,
    MSG_FAILED_NO_EVIDENCE,
    MSG_CANCELLED,
    PENALTY_HEARTS,
    PENALTY_POINTS,
    PENALTY_REASON,
)
from core.gym_mode_engine import GymModeEngine
from core.scoring_engine import ScoringEngine
from core.time_window_engine import IST


@pytest.fixture
def test_db(tmp_path):
    """Provides a fresh isolated database with all schemas initialized."""
    db_file = str(tmp_path / "strict_records_gym_test.db")
    db = StrictRecordsDB(db_path=db_file)
    with db._connect() as conn:
        GymCommitmentManager.ensure_schema(conn)
    return db


def _setup_gym_activity(db, account_id="user_lok", date="2026-11-11", activity_id="gym_act_001"):
    """Helper to create a scheduled gym activity in the database."""
    with db._connect() as conn:
        conn.execute(
            """
            INSERT OR REPLACE INTO scheduled_activities (
                activity_id, account_id, type, title, date,
                scheduled_time, window_start, window_end,
                notification_time, status, is_enabled
            ) VALUES (?, ?, 'GYM', 'Chest & Arms Gym Workout', ?, '17:00', '18:30', '19:00', '16:50', 'SCHEDULED', 1)
            """,
            (activity_id, account_id, date),
        )


def test_01_gym_mode_activated_and_evidence_submitted(test_db):
    """1. Gym Mode activated and evidence submitted successfully before deadline."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_01"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    now_dt = datetime(2026, 11, 11, 17, 5, 0, tzinfo=IST)
    deadline_iso = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST).isoformat()

    # Activate commitment
    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        start_time="17:00",
        end_time="18:30",
        deadline_iso=deadline_iso,
        dt=now_dt,
    )
    assert commit["commitment_status"] == STATUS_GYM_ACTIVE
    assert commit["evidence_status"] == STATUS_EVIDENCE_PENDING
    assert commit["points_deducted"] == 0
    assert commit["hearts_deducted"] == 0

    # Dashboard status during workout
    dash_during = manager.get_dashboard_status(account_id, date=date_str, dt=now_dt)
    assert dash_during["message"] == MSG_DURING_ACTIVITY

    # Submit evidence at 18:45 (before 19:00 deadline)
    sub_dt = datetime(2026, 11, 11, 18, 45, 0, tzinfo=IST)
    sub_res = manager.submit_evidence(
        commitment_id_or_activity_id=commit["commitment_id"],
        account_id=account_id,
        evidence_id="ev_photo_01",
        file_path="C:/Evidence/gym_workout_01.jpg",
        sha256_hash="hash_evidence_001",
        ai_pending=False,
        dt=sub_dt,
    )
    assert sub_res["success"] is True
    assert sub_res["status"] == STATUS_EVIDENCE_SUBMITTED
    assert sub_res["message"] == MSG_SUBMITTED

    # Check dashboard status after submission
    dash_after = manager.get_dashboard_status(account_id, date=date_str, dt=sub_dt)
    assert dash_after["message"] == MSG_SUBMITTED

    # Advance time past deadline to 19:30 and evaluate deadlines
    eval_dt = datetime(2026, 11, 11, 19, 30, 0, tzinfo=IST)
    eval_res = manager.evaluate_deadlines(account_id, dt=eval_dt)
    assert len(eval_res) >= 1
    assert eval_res[0]["action"] == "EVIDENCE_SUBMITTED_NO_PENALTY"

    # Verify no penalties applied
    final_commit = manager.get_commitment(commit["commitment_id"], account_id)
    assert final_commit["points_deducted"] == 0
    assert final_commit["hearts_deducted"] == 0
    assert final_commit["penalty_transaction_status"] == "NOT_APPLICABLE"


def test_02_gym_mode_activated_no_evidence_penalty(test_db):
    """2. Gym Mode activated but absolutely no evidence submitted -> 1 heart + 5 points penalty."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_02"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    now_dt = datetime(2026, 11, 11, 17, 10, 0, tzinfo=IST)
    deadline_iso = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST).isoformat()

    # Initial lives balance = 3
    with test_db._connect() as conn:
        conn.execute("INSERT OR REPLACE INTO gym_mode_state(account_id, lives_balance, updated_at) VALUES (?, 3, ?)", (account_id, now_dt.isoformat()))

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        start_time="17:00",
        end_time="18:30",
        deadline_iso=deadline_iso,
        dt=now_dt,
    )

    # Time passes: 19:05 (5 mins past deadline) without any evidence
    eval_dt = datetime(2026, 11, 11, 19, 5, 0, tzinfo=IST)
    eval_res = manager.evaluate_deadlines(account_id, dt=eval_dt)
    assert len(eval_res) == 1
    pen = eval_res[0]
    assert pen["action"] == "PENALTY_APPLIED"
    assert pen["points_deducted"] == PENALTY_POINTS
    assert pen["hearts_deducted"] == PENALTY_HEARTS
    assert pen["previous_hearts"] == 3
    assert pen["new_hearts"] == 2
    assert pen["status"] == STATUS_FAILED_NO_EVIDENCE

    # Check updated commitment in DB
    updated = manager.get_commitment(commit["commitment_id"], account_id)
    assert updated["commitment_status"] == STATUS_FAILED_NO_EVIDENCE
    assert updated["evidence_status"] == STATUS_FAILED_NO_EVIDENCE
    assert updated["penalty_transaction_status"] == "DEDUCTED"
    assert updated["points_deducted"] == 5
    assert updated["hearts_deducted"] == 1
    assert updated["failure_reason"] == PENALTY_REASON

    # Check score_events has -5 points with GYM_NO_EVIDENCE
    with test_db._connect() as conn:
        se = conn.execute("SELECT * FROM score_events WHERE related_task_id = ? AND event_type = ?", (act_id, PENALTY_REASON)).fetchone()
        assert se is not None
        assert se["points"] == -5
        assert se["event_type"] == "GYM_NO_EVIDENCE"

        # Check gym_penalty_transactions table
        tx = conn.execute("SELECT * FROM gym_penalty_transactions WHERE commitment_id = ?", (commit["commitment_id"],)).fetchone()
        assert tx is not None
        assert tx["points_deducted"] == 5
        assert tx["hearts_deducted"] == 1
        assert tx["status"] == "CONFIRMED"

        # Check gym_mode_state lives balance deducted by 1 (3 -> 2)
        lives = conn.execute("SELECT lives_balance FROM gym_mode_state WHERE account_id = ?", (account_id,)).fetchone()[0]
        assert lives == 2

    # Check dashboard status message
    dash = manager.get_dashboard_status(account_id, date=date_str, dt=eval_dt)
    assert dash["status"] == STATUS_FAILED_NO_EVIDENCE
    assert dash["message"] == MSG_FAILED_NO_EVIDENCE
    assert dash["transaction_id"] is not None


def test_03_evidence_submitted_just_before_deadline(test_db):
    """3. Evidence submitted just before the deadline (e.g. 5 seconds before)."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_03"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)
    deadline_iso = deadline_dt.isoformat()

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_iso,
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )

    # Submit at 18:59:55 (5 seconds before deadline)
    sub_dt = deadline_dt - timedelta(seconds=5)
    res = manager.submit_evidence(
        commit["commitment_id"],
        account_id=account_id,
        evidence_id="ev_last_sec",
        dt=sub_dt,
    )
    assert res["success"] is True

    # Evaluate at 19:00:05 (5 seconds after deadline)
    eval_dt = deadline_dt + timedelta(seconds=5)
    eval_res = manager.evaluate_deadlines(account_id, dt=eval_dt)
    assert len(eval_res) == 1
    assert eval_res[0]["action"] == "EVIDENCE_SUBMITTED_NO_PENALTY"

    updated = manager.get_commitment(commit["commitment_id"], account_id)
    assert updated["points_deducted"] == 0
    assert updated["hearts_deducted"] == 0


def test_04_evidence_submitted_after_deadline(test_db):
    """4. Evidence submitted after the deadline when penalty was already applied."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_04"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)
    deadline_iso = deadline_dt.isoformat()

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_iso,
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )

    # 19:10: deadline expired, evaluate penalties
    past_dt = datetime(2026, 11, 11, 19, 10, 0, tzinfo=IST)
    manager.evaluate_deadlines(account_id, dt=past_dt)

    updated = manager.get_commitment(commit["commitment_id"], account_id)
    assert updated["commitment_status"] == STATUS_FAILED_NO_EVIDENCE

    # Late submission attempt at 19:15
    late_dt = datetime(2026, 11, 11, 19, 15, 0, tzinfo=IST)
    late_res = manager.submit_evidence(
        commit["commitment_id"],
        account_id=account_id,
        evidence_id="ev_late",
        dt=late_dt,
    )
    assert late_res["success"] is False
    assert late_res["code"] == "DEADLINE_EXPIRED"

    # Verify penalty remains intact
    post_commit = manager.get_commitment(commit["commitment_id"], account_id)
    assert post_commit["commitment_status"] == STATUS_FAILED_NO_EVIDENCE
    assert post_commit["points_deducted"] == 5
    assert post_commit["hearts_deducted"] == 1


def test_05_evidence_upload_interrupted_by_network_failure(test_db):
    """5. Evidence upload interrupted by network failure -> PENDING_SYNC, no false penalty."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_05"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_dt.isoformat(),
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )

    # Network failure during upload at 18:50
    sub_res = manager.submit_evidence(
        commit["commitment_id"],
        account_id=account_id,
        evidence_id="ev_offline_05",
        sync_failed=True,
        is_offline=True,
        dt=datetime(2026, 11, 11, 18, 50, 0, tzinfo=IST),
    )
    assert sub_res["success"] is True
    assert sub_res["status"] == STATUS_PENDING_SYNC

    # Time reaches 19:15 (past deadline)
    eval_dt = datetime(2026, 11, 11, 19, 15, 0, tzinfo=IST)
    eval_res = manager.evaluate_deadlines(account_id, dt=eval_dt)
    assert len(eval_res) == 1
    assert eval_res[0]["action"] == "HOLD_FOR_SYNC"

    # No penalty applied due to technical network interruption
    updated = manager.get_commitment(commit["commitment_id"], account_id)
    assert updated["commitment_status"] == STATUS_PENDING_SYNC
    assert updated["points_deducted"] == 0
    assert updated["hearts_deducted"] == 0


def test_06_evidence_submitted_ai_validation_pending(test_db):
    """6. Evidence submitted but AI validation pending -> PENDING_REVIEW, no missing-evidence penalty."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_06"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_dt.isoformat(),
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )

    # Submit at 18:30 with ai_pending=True
    sub_res = manager.submit_evidence(
        commit["commitment_id"],
        account_id=account_id,
        evidence_id="ev_ai_06",
        ai_pending=True,
        dt=datetime(2026, 11, 11, 18, 30, 0, tzinfo=IST),
    )
    assert sub_res["status"] == STATUS_PENDING_REVIEW

    # Past deadline at 19:15
    eval_dt = datetime(2026, 11, 11, 19, 15, 0, tzinfo=IST)
    eval_res = manager.evaluate_deadlines(account_id, dt=eval_dt)
    assert len(eval_res) == 1
    assert eval_res[0]["action"] == "EVIDENCE_SUBMITTED_NO_PENALTY"

    updated = manager.get_commitment(commit["commitment_id"], account_id)
    assert updated["points_deducted"] == 0
    assert updated["hearts_deducted"] == 0


def test_07_evidence_rejected_under_existing_policy(test_db):
    """7. Evidence rejected under existing validation policy -> no zero-submissions penalty."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_07"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_dt.isoformat(),
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )

    # Submit evidence
    manager.submit_evidence(commit["commitment_id"], account_id, evidence_id="ev_rej_07", dt=datetime(2026, 11, 11, 18, 30, 0, tzinfo=IST))

    # AI rejects the image (e.g. BLURRED_PHOTO)
    manager.resolve_evidence_review(
        commit["commitment_id"],
        evidence_id="ev_rej_07",
        review_status="REJECTED",
        reason_category="BLURRED_PHOTO",
    )

    # Evaluate at 19:15 (past deadline)
    eval_dt = datetime(2026, 11, 11, 19, 15, 0, tzinfo=IST)
    eval_res = manager.evaluate_deadlines(account_id, dt=eval_dt)
    assert len(eval_res) == 1
    assert eval_res[0]["action"] == "EVIDENCE_SUBMITTED_NO_PENALTY"

    # User is not penalized with GYM_NO_EVIDENCE
    updated = manager.get_commitment(commit["commitment_id"], account_id)
    assert updated["commitment_status"] == STATUS_REJECTED
    assert updated["points_deducted"] == 0
    assert updated["hearts_deducted"] == 0


def test_08_gym_activity_cancelled_with_authorization(test_db):
    """8. Gym activity cancelled with authorization -> no penalty."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_08"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_dt.isoformat(),
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )

    # Cancel with authorization at 17:30
    cancel_res = manager.cancel_commitment_with_authorization(
        commit["commitment_id"],
        account_id=account_id,
        reason="Medical rest day authorized by doctor",
        actor="admin",
        dt=datetime(2026, 11, 11, 17, 30, 0, tzinfo=IST),
    )
    assert cancel_res["success"] is True
    assert cancel_res["status"] == STATUS_CANCELLED_WITH_AUTHORIZATION
    assert cancel_res["message"] == MSG_CANCELLED

    # Evaluate at 19:15 (past deadline)
    eval_dt = datetime(2026, 11, 11, 19, 15, 0, tzinfo=IST)
    eval_res = manager.evaluate_deadlines(account_id, dt=eval_dt)
    assert len(eval_res) == 0  # Cancelled commitment not evaluated for penalty

    updated = manager.get_commitment(commit["commitment_id"], account_id)
    assert updated["commitment_status"] == STATUS_CANCELLED_WITH_AUTHORIZATION
    assert updated["points_deducted"] == 0
    assert updated["hearts_deducted"] == 0


def test_09_windows_exe_restarted_during_active_commitment(test_db):
    """9. Windows EXE restarted during active commitment preserves state & evaluates correctly."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_09"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    # Instance 1: Creates commitment
    mgr1 = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)
    commit = mgr1.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_dt.isoformat(),
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )
    cid = commit["commitment_id"]

    # "Simulate EXE Restart": Create brand new GymCommitmentManager instance
    mgr2 = GymCommitmentManager(test_db)
    restored = mgr2.get_commitment(cid, account_id)
    assert restored is not None
    assert restored["commitment_status"] == STATUS_GYM_ACTIVE

    # At 18:00 (mid-session before deadline), status is active
    dash = mgr2.get_dashboard_status(account_id, date=date_str, dt=datetime(2026, 11, 11, 18, 0, 0, tzinfo=IST))
    assert dash["status"] == STATUS_GYM_ACTIVE

    # At 19:05 (past deadline), mgr2 evaluates deadlines
    eval_res = mgr2.evaluate_deadlines(account_id, dt=datetime(2026, 11, 11, 19, 5, 0, tzinfo=IST))
    assert len(eval_res) == 1
    assert eval_res[0]["action"] == "PENALTY_APPLIED"

    final = mgr2.get_commitment(cid, account_id)
    assert final["commitment_status"] == STATUS_FAILED_NO_EVIDENCE
    assert final["points_deducted"] == 5
    assert final["hearts_deducted"] == 1


def test_10_android_device_offline_during_evidence_window(test_db):
    """10. Android device offline during evidence window -> preserves queue, no deduction on missing heartbeat alone."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_10"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_dt.isoformat(),
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )

    # Android queues evidence locally while offline
    manager.submit_evidence(
        commit["commitment_id"],
        account_id=account_id,
        evidence_id="ev_android_offline",
        device_id="android_offline_device",
        is_offline=True,
        sync_failed=True,
        dt=datetime(2026, 11, 11, 18, 40, 0, tzinfo=IST),
    )

    # Windows evaluates at 19:10 (past deadline)
    eval_res = manager.evaluate_deadlines(account_id, dt=datetime(2026, 11, 11, 19, 10, 0, tzinfo=IST))
    assert len(eval_res) == 1
    assert eval_res[0]["action"] == "HOLD_FOR_SYNC"

    # When Android comes back online, it confirms the sync
    manager.submit_evidence(
        commit["commitment_id"],
        account_id=account_id,
        evidence_id="ev_android_offline",
        device_id="android_synced",
        is_offline=False,
        sync_failed=False,
        ai_pending=True,
        dt=datetime(2026, 11, 11, 19, 20, 0, tzinfo=IST),
    )
    final = manager.get_commitment(commit["commitment_id"], account_id)
    assert final["commitment_status"] == STATUS_PENDING_REVIEW
    assert final["points_deducted"] == 0
    assert final["hearts_deducted"] == 0


def test_11_duplicate_deadline_processing_events(test_db):
    """11. Duplicate deadline-processing events execute penalty AT MOST ONCE (strict idempotency)."""
    account_id = "user_lok"
    date_str = "2026-11-11"
    act_id = "act_11"
    _setup_gym_activity(test_db, account_id, date_str, act_id)

    manager = GymCommitmentManager(test_db)
    deadline_dt = datetime(2026, 11, 11, 19, 0, 0, tzinfo=IST)

    with test_db._connect() as conn:
        conn.execute("INSERT OR REPLACE INTO gym_mode_state(account_id, lives_balance, updated_at) VALUES (?, 3, ?)", (account_id, deadline_dt.isoformat()))

    commit = manager.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id=act_id,
        scheduled_date=date_str,
        deadline_iso=deadline_dt.isoformat(),
        dt=datetime(2026, 11, 11, 17, 0, 0, tzinfo=IST),
    )

    eval_dt = datetime(2026, 11, 11, 19, 5, 0, tzinfo=IST)

    # First execution: penalty applied
    run1 = manager.evaluate_deadlines(account_id, dt=eval_dt)
    assert len(run1) == 1
    assert run1[0]["action"] == "PENALTY_APPLIED"
    assert run1[0]["deduplicated"] is False

    # Second execution (e.g. duplicate worker or concurrent timer): should be skipped / deduplicated
    run2 = manager.evaluate_deadlines(account_id, dt=eval_dt + timedelta(minutes=1))
    assert len(run2) == 0  # No longer in active status

    # Direct re-invocation of internal penalty check
    with test_db._connect() as conn:
        run3 = manager._apply_no_evidence_penalty(conn, commit, eval_dt)
        assert run3["action"] == "PENALTY_ALREADY_APPLIED"
        assert run3["deduplicated"] is True

        # Verify ledger has exactly 1 transaction
        tx_count = conn.execute("SELECT COUNT(*) FROM gym_penalty_transactions WHERE commitment_id = ?", (commit["commitment_id"],)).fetchone()[0]
        assert tx_count == 1

        # Verify score_events has exactly 1 GYM_NO_EVIDENCE event
        se_count = conn.execute("SELECT COUNT(*) FROM score_events WHERE related_task_id = ? AND event_type = ?", (act_id, PENALTY_REASON)).fetchone()[0]
        assert se_count == 1

        # Verify lives deducted only once (3 -> 2, NOT 3 -> 1)
        lives = conn.execute("SELECT lives_balance FROM gym_mode_state WHERE account_id = ?", (account_id,)).fetchone()[0]
        assert lives == 2


def test_12_multiple_gym_commitments_on_different_dates(test_db):
    """12. Multiple gym commitments on different dates maintain isolated statuses and balances."""
    account_id = "user_lok"
    mgr = GymCommitmentManager(test_db)

    # Date 1: Tuesday Nov 10
    _setup_gym_activity(test_db, account_id, "2026-11-10", "act_day1")
    c1 = mgr.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id="act_day1",
        scheduled_date="2026-11-10",
        deadline_iso="2026-11-10T19:00:00+05:30",
        dt=datetime(2026, 11, 10, 17, 0, 0, tzinfo=IST),
    )
    # Day 1 submits evidence
    mgr.submit_evidence(c1["commitment_id"], account_id, evidence_id="ev_day1", dt=datetime(2026, 11, 10, 18, 0, 0, tzinfo=IST))
    mgr.evaluate_deadlines(account_id, dt=datetime(2026, 11, 10, 19, 30, 0, tzinfo=IST))

    # Date 2: Thursday Nov 12
    _setup_gym_activity(test_db, account_id, "2026-11-12", "act_day2")
    c2 = mgr.create_or_activate_commitment(
        account_id=account_id,
        gym_activity_id="act_day2",
        scheduled_date="2026-11-12",
        deadline_iso="2026-11-12T19:00:00+05:30",
        dt=datetime(2026, 11, 12, 17, 0, 0, tzinfo=IST),
    )
    # Day 2 misses evidence
    mgr.evaluate_deadlines(account_id, dt=datetime(2026, 11, 12, 19, 30, 0, tzinfo=IST))

    # Verify Day 1 is verified/submitted, 0 penalties
    res1 = mgr.get_commitment(c1["commitment_id"], account_id)
    assert res1["points_deducted"] == 0
    assert res1["hearts_deducted"] == 0
    assert res1["commitment_status"] in (STATUS_EVIDENCE_SUBMITTED, STATUS_PENDING_REVIEW, STATUS_EVIDENCE_VERIFIED)

    # Verify Day 2 is FAILED_NO_EVIDENCE, 5 points + 1 heart deducted
    res2 = mgr.get_commitment(c2["commitment_id"], account_id)
    assert res2["points_deducted"] == 5
    assert res2["hearts_deducted"] == 1
    assert res2["commitment_status"] == STATUS_FAILED_NO_EVIDENCE

    # Check activity history shows both
    hist = mgr.get_activity_history(account_id)
    assert len(hist) == 2
    cids = [h["commitment_id"] for h in hist]
    assert c1["commitment_id"] in cids
    assert c2["commitment_id"] in cids
