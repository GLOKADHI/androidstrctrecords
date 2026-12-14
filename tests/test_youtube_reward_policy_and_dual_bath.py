"""
Comprehensive regression tests for:
1. YouTube Reward Authoritative Score, Strict Policy State, and Idempotent Claims.
2. Dual Bath Sessions, College-Day Eligibility, Ordering Validation, and False Activity Detection.
"""

import json
import os
import shutil
import tempfile
import uuid
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo
import pytest

from core.database import StrictRecordsDB
from core.daily_college_decision import DailyCollegeDecision, GymDecisionError
from core.youtube_anti_tampering_engine import (
    YouTubeAntiTamperingEngine,
    IST,
    now_ist,
    to_ist,
    REWARD_DURATION_SECONDS,
)
from windows.bath_pc_usage_monitor import BathPcUsageMonitor


@pytest.fixture
def temp_db():
    temp_dir = tempfile.mkdtemp()
    db_path = os.path.join(temp_dir, "test_strictrecords.db")
    db = StrictRecordsDB(db_path=db_path)
    yield db
    shutil.rmtree(temp_dir, ignore_errors=True)


class TestYouTubeRewardPolicyAndClaims:
    def test_authoritative_score_formula_and_rejection_for_zero_points(self, temp_db):
        """Zero points must result in remaining 80 points and rejection of points-based claim."""
        yt_engine = YouTubeAntiTamperingEngine(temp_db)
        account_id = "user_lok"

        # Current score = 0, required = 80
        eval_res = yt_engine.evaluate_youtube_access(
            current_score=0,
            required_score=80,
            account_id=account_id,
            now_dt=datetime(2026, 11, 18, 14, 0, tzinfo=IST) # Wednesday
        )
        assert eval_res["allowed"] is False
        assert eval_res["decision"] == "BLOCK"
        assert eval_res["scoreEligible"] is False
        assert eval_res["currentScore"] == 0
        assert eval_res["requiredScore"] == 80

        # Attempt claim with score = 0
        res = yt_engine.claim_points_based_reward(
            account_id=account_id,
            current_score=0,
            required_score=80,
            now_dt=datetime(2026, 11, 18, 14, 0, tzinfo=IST)
        )
        assert res["success"] is False
        assert "Insufficient confirmed points (0/80)" in res["error"]
        assert res["remaining_points_needed"] == 80

    def test_points_claim_succeeds_when_score_meets_threshold(self, temp_db):
        """Score >= 80 must allow points-based claim and create a 20-min entitlement."""
        yt_engine = YouTubeAntiTamperingEngine(temp_db)
        account_id = "user_lok"
        claim_time = datetime(2026, 11, 18, 14, 0, tzinfo=IST)

        res = yt_engine.claim_points_based_reward(
            account_id=account_id,
            current_score=85,
            required_score=80,
            now_dt=claim_time,
            claim_request_id="claim_req_001"
        )
        assert res["success"] is True
        assert res["reward_source"] == "POINTS_BASED"
        assert res["duration_seconds"] == 1200
        assert "entitlement_id" in res

    def test_idempotent_claim_reentry_with_request_id(self, temp_db):
        """Calling claim with the same claim_request_id returns the existing entitlement."""
        yt_engine = YouTubeAntiTamperingEngine(temp_db)
        account_id = "user_lok"
        claim_time = datetime(2026, 11, 18, 15, 0, tzinfo=IST)
        req_id = "idempotent_req_xyz"

        res1 = yt_engine.claim_points_based_reward(
            account_id=account_id,
            current_score=90,
            required_score=80,
            now_dt=claim_time,
            claim_request_id=req_id
        )
        assert res1["success"] is True
        ent_id = res1["entitlement_id"]

        # Re-entry with same claim_request_id
        res2 = yt_engine.claim_points_based_reward(
            account_id=account_id,
            current_score=90,
            required_score=80,
            now_dt=claim_time + timedelta(seconds=10),
            claim_request_id=req_id
        )
        assert res2["success"] is True
        assert res2["entitlement_id"] == ent_id
        assert res2.get("idempotent_reentry") is True

    def test_penalty_blocks_both_claims(self, temp_db):
        """Active anti-tampering penalty blocks points claim and scheduled claim."""
        yt_engine = YouTubeAntiTamperingEngine(temp_db)
        account_id = "user_lok"
        now_dt = datetime(2026, 11, 17, 21, 35, tzinfo=IST) # Tuesday 9:35 PM

        # Record tamper lock
        yt_engine.record_extension_tampering(now_dt=now_dt)

        # Points claim should be blocked
        res_pts = yt_engine.claim_points_based_reward(
            account_id=account_id,
            current_score=100,
            required_score=80,
            now_dt=now_dt
        )
        assert res_pts["success"] is False
        assert "anti-tampering penalty is active" in res_pts["error"]

        # Scheduled claim should be blocked
        res_sched = yt_engine.claim_scheduled_reward(
            account_id=account_id,
            current_score=100,
            now_dt=now_dt
        )
        assert res_sched["success"] is False
        assert "anti-tampering penalty is active" in res_sched["error"]


class TestDualBathSessionsAndCollegeDayEligibility:
    def test_non_college_day_rejects_bath_2(self, temp_db):
        """Non-college day must reject Bath 2 with explicit message."""
        dcd = DailyCollegeDecision(temp_db)
        plans = [
            {"occurrence": 1, "planned_time": "08:00", "window_start": "08:00", "window_end": "08:30", "activity_duration_minutes": 30},
            {"occurrence": 2, "planned_time": "16:00", "window_start": "16:00", "window_end": "16:30", "activity_duration_minutes": 30},
        ]
        with pytest.raises(GymDecisionError) as exc_info:
            dcd.save(
                account="user_lok",
                date="2026-11-20",
                attends=False, # NON-COLLEGE DAY
                expected_revision=0,
                request_id="req_bath_non_college",
                bath_plans=plans,
                actor="test",
                device_id="android_test",
                current=datetime(2026, 11, 20, 6, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
            )
        assert "Bath 2 unavailable — No confirmed college schedule for today" in str(exc_info.value)

    def test_college_day_allows_dual_baths_with_valid_ordering(self, temp_db):
        """College day allows both Bath 1 and Bath 2 when ordered correctly."""
        dcd = DailyCollegeDecision(temp_db)
        plans = [
            {"occurrence": 1, "planned_time": "07:30", "window_start": "07:30", "window_end": "08:00", "activity_duration_minutes": 30},
            {"occurrence": 2, "planned_time": "16:30", "window_start": "16:30", "window_end": "17:00", "activity_duration_minutes": 30},
        ]
        res = dcd.save(
            account="user_lok",
            date="2026-11-20",
            attends=True, # COLLEGE DAY
            expected_revision=0,
            request_id="req_bath_college_ok",
            bath_plans=plans,
            actor="test",
            device_id="android_test",
            current=datetime(2026, 11, 20, 6, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
        )
        assert res["success"] is True
        dec = res["college_decision"]
        assert dec["attends_college"] is True
        assert len(dec["bath_plans"]) == 2

    def test_rejects_overlapping_or_reversed_bath_intervals(self, temp_db):
        """Rejects schedule where Bath 1 start >= Bath 2 start or Bath 1 end > Bath 2 start."""
        dcd = DailyCollegeDecision(temp_db)

        # Reverse ordering
        reversed_plans = [
            {"occurrence": 1, "planned_time": "17:00", "window_start": "17:00", "window_end": "17:30", "activity_duration_minutes": 30},
            {"occurrence": 2, "planned_time": "08:00", "window_start": "08:00", "window_end": "08:30", "activity_duration_minutes": 30},
        ]
        with pytest.raises(GymDecisionError) as exc:
            dcd.save(
                account="user_lok",
                date="2026-11-20",
                attends=True,
                expected_revision=0,
                request_id="req_bath_rev",
                bath_plans=reversed_plans,
                actor="test",
                device_id="android_test",
                current=datetime(2026, 11, 20, 6, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
            )
        assert "Bath 1 must precede Bath 2" in str(exc.value)

        # Overlapping intervals: Bath 1: 08:00-08:45, Bath 2: 08:30-09:00
        overlap_plans = [
            {"occurrence": 1, "planned_time": "08:00", "window_start": "08:00", "window_end": "08:45", "activity_duration_minutes": 45},
            {"occurrence": 2, "planned_time": "08:30", "window_start": "08:30", "window_end": "09:00", "activity_duration_minutes": 30},
        ]
        with pytest.raises(GymDecisionError) as exc2:
            dcd.save(
                account="user_lok",
                date="2026-11-20",
                attends=True,
                expected_revision=0,
                request_id="req_bath_overlap",
                bath_plans=overlap_plans,
                actor="test",
                device_id="android_test",
                current=datetime(2026, 11, 20, 6, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
            )
        assert "must not overlap" in str(exc2.value)

    def test_bath_2_false_activity_detection_and_reconciliation(self, temp_db):
        """
        Detecting interactive PC usage during Bath 2 marks it FALSE_ACTIVITY_SCHEDULE,
        restores suppressed hourly windows, and leaves Bath 1 valid.
        """
        dcd = DailyCollegeDecision(temp_db)
        account = "user_lok"
        date_str = "2026-11-20"
        plans = [
            {"occurrence": 1, "planned_time": "07:30", "window_start": "07:30", "window_end": "08:00", "activity_duration_minutes": 30},
            {"occurrence": 2, "planned_time": "16:00", "window_start": "16:00", "window_end": "16:30", "activity_duration_minutes": 30},
        ]
        # Save valid college schedule with hourly slots
        dcd.save(
            account=account,
            date=date_str,
            attends=True,
            expected_revision=0,
            request_id="req_init_bath_false_test",
            bath_plans=plans,
            actor="test",
            device_id="pc",
            current=datetime(2026, 11, 20, 6, 0, tzinfo=ZoneInfo("Asia/Kolkata"))
        )

        with temp_db._connect() as conn:
            # Add an hourly activity that overlaps Bath 2 (16:00 - 16:20)
            conn.execute(
                """
                INSERT OR REPLACE INTO scheduled_activities (
                    activity_id, account_id, type, title, date, scheduled_time,
                    window_start, window_end, notification_time, window_duration_minutes,
                    points, status, is_enabled, details_json
                ) VALUES (
                    'ACT-20261120-1600-HOURLY', ?, 'HOURLY', 'Study Hour 16:00', ?, '2026-11-20T16:00:00+05:30',
                    '2026-11-20T16:00:00+05:30', '2026-11-20T16:20:00+05:30', '2026-11-20T15:59:00+05:30', 20,
                    8, 'SCHEDULED', 1, '{}'
                )
                """,
                (account, date_str)
            )
            # Reconcile so hourly activity gets excused by Bath 2
            dcd.reconcile_bath_reservations(conn, account, date_str, datetime(2026, 11, 20, 6, 0, tzinfo=ZoneInfo("Asia/Kolkata")))
            row = conn.execute("SELECT status, points FROM scheduled_activities WHERE activity_id='ACT-20261120-1600-HOURLY'").fetchone()
            assert row["status"] == "EXCUSED"
            assert row["points"] == 0

        # Now trigger false activity for Bath 2
        det_info = {
            "timestamp": "2026-11-20T16:10:00+05:30",
            "process_name": "chrome.exe",
            "window_title": "YouTube - Google Chrome",
            "pid": 12345,
            "idle_seconds": 2.5
        }
        res = dcd.record_bath2_false_activity(
            account=account,
            date=date_str,
            detection_info=det_info
        )
        assert res["success"] is True
        assert res["status"] == "FALSE_ACTIVITY_SCHEDULE"

        # Check DB states:
        with temp_db._connect() as conn:
            # 1. Bath 2 must be FALSE_ACTIVITY_SCHEDULE
            b2_row = conn.execute("SELECT status, details_json FROM scheduled_activities WHERE date=? AND type='BATH' AND activity_id LIKE '%-BATH-2'", (date_str,)).fetchone()
            assert b2_row["status"] == "FALSE_ACTIVITY_SCHEDULE"
            b2_det = json.loads(b2_row["details_json"])
            assert b2_det["false_activity_detected"] is True
            assert b2_det["false_activity_detection"]["process_name"] == "chrome.exe"

            # 2. Bath 1 must be SCHEDULED and valid!
            b1_row = conn.execute("SELECT status FROM scheduled_activities WHERE date=? AND type='BATH' AND activity_id LIKE '%-BATH-1'", (date_str,)).fetchone()
            assert b1_row["status"] == "SCHEDULED"

            # 3. Overlapping hourly activity must be UNEXCUSED / RESTORED with original points!
            h_row = conn.execute("SELECT status, points, details_json FROM scheduled_activities WHERE activity_id='ACT-20261120-1600-HOURLY'").fetchone()
            assert h_row["status"] != "EXCUSED"
            assert h_row["points"] == 8
            h_det = json.loads(h_row["details_json"])
            assert "suppressed_by_bath" not in h_det

        # 4. Idempotency test: calling record_bath2_false_activity again returns already_marked
        res_repeat = dcd.record_bath2_false_activity(
            account=account,
            date=date_str,
            detection_info=det_info
        )
        assert res_repeat["success"] is True
        assert res_repeat.get("already_marked") is True
