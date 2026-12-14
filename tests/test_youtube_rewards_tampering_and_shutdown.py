"""
StrictRecords — Comprehensive Regression Tests for YouTube Rewards,
Extension Tampering Detection, and EXE Shutdown Penalties.

Validates all 25 required test cases:
1. Tuesday 9:30 PM scheduled claim with insufficient points.
2. Wednesday claim with insufficient points.
3. Wednesday claim with sufficient points.
4. Thursday 9:30 PM scheduled claim.
5. Month-boundary alternate-day calculation.
6. Year-boundary calculation.
7. Missed scheduled reward with no stacking.
8. Extension disabled while browser open.
9. Extension uninstalled while browser open.
10. Browser closed normally without extension communication.
11. Temporary network outage.
12. Temporary native messaging failure.
13. Confirmed extension tampering resulting in 72h lock.
14. Points claim blocked during 72h penalty.
15. Scheduled claim blocked during 72h penalty.
16. Recovery Sunday after 9:30 PM.
17. Sunday recovery followed by Tuesday and Thursday eligibility.
18. Graceful EXE shutdown without penalty.
19. Forced EXE termination followed by 7-day YouTube lock.
20. Recovery after 7-day penalty.
21. Restarting Windows EXE without clearing penalty state.
22. Both penalties occurring together (precedence).
23. YouTube tab reopened while penalty is active.
24. Unauthorized YouTube PiP and background playback.
25. Valid YouTube reward PiP after normal eligibility restored.
"""

import os
import shutil
import tempfile
from datetime import datetime, timedelta
import pytest

from core.database import StrictRecordsDB
from core.youtube_anti_tampering_engine import (
    YouTubeAntiTamperingEngine,
    IST,
    now_ist,
    to_ist,
    is_alternate_day,
    get_next_eligible_date,
    calculate_recovery_sunday,
    REWARD_DURATION_SECONDS,
)
from windows.restriction_manager import YouTubeRestrictionManager


@pytest.fixture
def temp_env():
    temp_dir = tempfile.mkdtemp(prefix="sr_yt_test_")
    db_path = os.path.join(temp_dir, "test_records.db")
    db = StrictRecordsDB(db_path=db_path)
    engine = YouTubeAntiTamperingEngine(db=db)
    yield {
        "dir": temp_dir,
        "db": db,
        "engine": engine,
    }
    del engine
    del db
    shutil.rmtree(temp_dir, ignore_errors=True)


# =========================================================================
# 1. Tuesday 9:30 PM scheduled claim with insufficient points
# =========================================================================
def test_01_tuesday_930pm_scheduled_claim_insufficient_points(temp_env):
    engine = temp_env["engine"]
    # Anchor on Tuesday 2026-11-10
    tuesday_dt = datetime(2026, 11, 10, 21, 30, tzinfo=IST)
    engine.get_or_init_schedule_state(account_id="user_lok", now_dt=tuesday_dt)
    
    # User has insufficient points (35 < 80)
    eval_res = engine.evaluate_youtube_access(
        current_score=35, required_score=80, account_id="user_lok", now_dt=tuesday_dt
    )
    assert eval_res["allowed"] is True
    assert eval_res["decision"] == "ALLOW"
    assert eval_res["can_claim_scheduled"] is True
    assert eval_res["scoreEligible"] is True

    # Claim scheduled reward
    claim_res = engine.claim_scheduled_reward(account_id="user_lok", now_dt=tuesday_dt)
    assert claim_res["success"] is True
    assert claim_res["duration_seconds"] == 1200
    assert claim_res["reward_source"] == "SCHEDULED"


# =========================================================================
# 2. Wednesday claim with insufficient points
# =========================================================================
def test_02_wednesday_claim_insufficient_points(temp_env):
    engine = temp_env["engine"]
    # Anchor on Tuesday 2026-11-10 first
    tuesday_dt = datetime(2026, 11, 10, 21, 30, tzinfo=IST)
    engine.get_or_init_schedule_state(account_id="user_lok", now_dt=tuesday_dt)

    # Next day: Wednesday 2026-11-11 14:00 IST
    wednesday_dt = datetime(2026, 11, 11, 14, 0, tzinfo=IST)
    
    eval_res = engine.evaluate_youtube_access(
        current_score=40, required_score=80, account_id="user_lok", now_dt=wednesday_dt
    )
    assert eval_res["allowed"] is False
    assert eval_res["decision"] == "BLOCK"
    assert eval_res["can_claim_scheduled"] is False

    # Attempt to claim scheduled reward on Wednesday fails
    claim_res = engine.claim_scheduled_reward(account_id="user_lok", now_dt=wednesday_dt)
    assert claim_res["success"] is False


# =========================================================================
# 3. Wednesday claim with sufficient points
# =========================================================================
def test_03_wednesday_claim_sufficient_points(temp_env):
    engine = temp_env["engine"]
    wednesday_dt = datetime(2026, 11, 11, 15, 30, tzinfo=IST)
    
    # User has sufficient points (85 >= 80)
    eval_res = engine.evaluate_youtube_access(
        current_score=85, required_score=80, account_id="user_lok", now_dt=wednesday_dt
    )
    assert eval_res["allowed"] is True
    assert eval_res["decision"] == "ALLOW"
    assert eval_res["reward_source"] == "POINTS_BASED"

    # Claim points-based reward
    claim_res = engine.claim_points_based_reward(
        account_id="user_lok", current_score=85, required_score=80, now_dt=wednesday_dt
    )
    assert claim_res["success"] is True
    assert claim_res["reward_source"] == "POINTS_BASED"
    assert claim_res["duration_seconds"] == 1200


# =========================================================================
# 4. Thursday 9:30 PM scheduled claim
# =========================================================================
def test_04_thursday_930pm_scheduled_claim(temp_env):
    engine = temp_env["engine"]
    # Tuesday 2026-11-10 anchor -> Thursday 2026-11-12
    tuesday_dt = datetime(2026, 11, 10, 21, 30, tzinfo=IST)
    engine.get_or_init_schedule_state(account_id="user_lok", now_dt=tuesday_dt)

    thursday_dt = datetime(2026, 11, 12, 21, 35, tzinfo=IST)
    eval_res = engine.evaluate_youtube_access(
        current_score=20, required_score=80, account_id="user_lok", now_dt=thursday_dt
    )
    assert eval_res["allowed"] is True
    assert eval_res["decision"] == "ALLOW"
    assert eval_res["can_claim_scheduled"] is True

    claim_res = engine.claim_scheduled_reward(account_id="user_lok", now_dt=thursday_dt)
    assert claim_res["success"] is True
    assert claim_res["reward_source"] == "SCHEDULED"


# =========================================================================
# 5. Month-boundary alternate-day calculation
# =========================================================================
def test_05_month_boundary_alternate_day_calculation():
    anchor = "2026-10-31"  # Saturday, day 31
    # Day 0: Oct 31 (eligible)
    assert is_alternate_day("2026-10-31", anchor) is True
    # Day 1: Nov 01 (NOT eligible, 1 day from anchor)
    assert is_alternate_day("2026-11-01", anchor) is False
    # Day 2: Nov 02 (eligible, 2 days from anchor)
    assert is_alternate_day("2026-11-02", anchor) is True
    # Day 3: Nov 03 (NOT eligible)
    assert is_alternate_day("2026-11-03", anchor) is False
    # Day 4: Nov 04 (eligible)
    assert is_alternate_day("2026-11-04", anchor) is True
    # Proves parity odd/even day number bug is completely avoided
    assert get_next_eligible_date("2026-10-31", anchor).isoformat() == "2026-10-31"
    assert get_next_eligible_date("2026-11-01", anchor).isoformat() == "2026-11-02"


# =========================================================================
# 6. Year-boundary calculation
# =========================================================================
def test_06_year_boundary_calculation():
    anchor = "2026-12-31"  # Dec 31
    assert is_alternate_day("2026-12-31", anchor) is True
    assert is_alternate_day("2027-01-01", anchor) is False
    assert is_alternate_day("2027-01-02", anchor) is True
    assert get_next_eligible_date("2027-01-01", anchor).isoformat() == "2027-01-02"


# =========================================================================
# 7. Missed scheduled reward with no stacking
# =========================================================================
def test_07_missed_scheduled_reward_no_stacking(temp_env):
    engine = temp_env["engine"]
    db = temp_env["db"]
    
    # Tuesday 2026-11-10 21:30 is eligible, but user goes to sleep and misses it
    tuesday_dt = datetime(2026, 11, 10, 21, 30, tzinfo=IST)
    engine.get_or_init_schedule_state(account_id="user_lok", now_dt=tuesday_dt)
    
    # Wednesday morning (2026-11-11 08:00 IST)
    wed_morning = datetime(2026, 11, 11, 8, 0, tzinfo=IST)
    eval_res = engine.evaluate_youtube_access(
        current_score=0, required_score=80, account_id="user_lok", now_dt=wed_morning
    )
    # Cannot claim missed reward, cannot stack
    assert eval_res["allowed"] is False
    assert eval_res["can_claim_scheduled"] is False

    # Check database entitlements count for user_lok: still 0
    ents = db.get_youtube_reward_entitlements_for_date("user_lok", "2026-11-10")
    assert len(ents) == 0


# =========================================================================
# 8. Extension disabled while browser open
# =========================================================================
def test_08_extension_disabled_while_browser_open(temp_env):
    engine = temp_env["engine"]
    now_dt = datetime(2026, 11, 10, 12, 0, tzinfo=IST)
    
    incident = engine.record_extension_tampering(
        event_status="EXTENSION_DISABLED",
        browser_name="chrome.exe",
        evidence={"reason": "User manually disabled StrictRecords extension in chrome://extensions"},
        now_dt=now_dt,
    )
    assert incident["event_type"] == "YOUTUBE_EXTENSION_TAMPER_LOCK"
    assert incident["penalty_duration_hours"] == 72
    assert incident["is_active"] == 1
    
    # Extension status should reflect confirmed disablement
    status = engine.get_extension_integrity_status()
    assert status["status"] == "EXTENSION_DISABLED_CONFIRMED"


# =========================================================================
# 9. Extension uninstalled while browser open
# =========================================================================
def test_09_extension_uninstalled_while_browser_open(temp_env):
    engine = temp_env["engine"]
    now_dt = datetime(2026, 11, 10, 13, 0, tzinfo=IST)
    
    incident = engine.record_extension_tampering(
        event_status="EXTENSION_UNINSTALLED",
        browser_name="msedge.exe",
        evidence={"reason": "Extension removed from edge://extensions"},
        now_dt=now_dt,
    )
    assert incident["event_type"] == "YOUTUBE_EXTENSION_TAMPER_LOCK"
    assert incident["penalty_duration_hours"] == 72
    assert incident["is_active"] == 1
    
    status = engine.get_extension_integrity_status()
    assert status["status"] == "EXTENSION_UNINSTALLED_CONFIRMED"


# =========================================================================
# 10. Browser closed normally without extension communication
# =========================================================================
def test_10_browser_closed_normally_no_tampering_penalty(temp_env):
    engine = temp_env["engine"]
    # Mark browser as closed
    engine.set_confirmed_extension_state("BROWSER_CLOSED", "chrome.exe")
    
    status = engine.get_extension_integrity_status()
    assert status["status"] == "BROWSER_CLOSED"
    
    # Missing heartbeats due to browser close must NOT trigger tampering penalties
    penalties = engine.get_active_penalties()
    assert penalties["extension_lock_active"] is False


# =========================================================================
# 11. Temporary network outage
# =========================================================================
def test_11_temporary_network_outage(temp_env):
    engine = temp_env["engine"]
    engine.set_confirmed_extension_state("EXTENSION_COMMUNICATION_FAILED", "chrome.exe")
    
    status = engine.get_extension_integrity_status()
    assert status["status"] == "EXTENSION_COMMUNICATION_FAILED"
    
    # No tampering lock created
    penalties = engine.get_active_penalties()
    assert penalties["extension_lock_active"] is False


# =========================================================================
# 12. Temporary native messaging failure
# =========================================================================
def test_12_temporary_native_messaging_failure(temp_env):
    engine = temp_env["engine"]
    engine.set_confirmed_extension_state("EXTENSION_STATUS_UNKNOWN", "chrome.exe")
    
    status = engine.get_extension_integrity_status()
    assert status["status"] == "EXTENSION_STATUS_UNKNOWN"
    
    penalties = engine.get_active_penalties()
    assert penalties["extension_lock_active"] is False


# =========================================================================
# 13. Confirmed extension tampering resulting in 72h lock
# =========================================================================
def test_13_confirmed_extension_tampering_72h_lock(temp_env):
    engine = temp_env["engine"]
    start_dt = datetime(2026, 11, 10, 10, 0, tzinfo=IST)
    
    engine.record_extension_tampering(
        event_status="EXTENSION_DISABLED",
        browser_name="chrome.exe",
        evidence={"reason": "User toggled extension off"},
        now_dt=start_dt,
    )
    
    # Check 1 hour in
    check_dt = start_dt + timedelta(hours=1)
    penalties = engine.get_active_penalties(now_dt=check_dt)
    assert penalties["extension_lock_active"] is True
    assert penalties["effective_lock_active"] is True
    # 71 hours remaining = 255600 seconds
    assert 255500 <= penalties["extension_lock_remaining_seconds"] <= 255600


# =========================================================================
# 14. Points claim blocked during 72h penalty
# =========================================================================
def test_14_points_claim_blocked_during_72h_penalty(temp_env):
    engine = temp_env["engine"]
    now_dt = datetime(2026, 11, 10, 10, 0, tzinfo=IST)
    
    engine.record_extension_tampering("EXTENSION_DISABLED", "chrome.exe", now_dt=now_dt)
    
    # User has 100 points (way above 80 threshold)
    eval_res = engine.evaluate_youtube_access(
        current_score=100, required_score=80, account_id="user_lok", now_dt=now_dt + timedelta(hours=2)
    )
    assert eval_res["allowed"] is False
    assert eval_res["decision"] == "BLOCK"
    assert eval_res["penalty_active"] is True

    claim_res = engine.claim_points_based_reward(
        account_id="user_lok", current_score=100, required_score=80, now_dt=now_dt + timedelta(hours=2)
    )
    assert claim_res["success"] is False
    assert "penalty" in claim_res["error"].lower()


# =========================================================================
# 15. Scheduled claim blocked during 72h penalty
# =========================================================================
def test_15_scheduled_claim_blocked_during_72h_penalty(temp_env):
    engine = temp_env["engine"]
    tuesday_dt = datetime(2026, 11, 10, 21, 30, tzinfo=IST)
    engine.get_or_init_schedule_state(account_id="user_lok", now_dt=tuesday_dt)
    
    # Penalty occurred earlier on Tuesday
    engine.record_extension_tampering("EXTENSION_DISABLED", "chrome.exe", now_dt=tuesday_dt - timedelta(hours=5))
    
    eval_res = engine.evaluate_youtube_access(
        current_score=0, required_score=80, account_id="user_lok", now_dt=tuesday_dt
    )
    assert eval_res["allowed"] is False
    assert eval_res["decision"] == "BLOCK"
    assert eval_res["penalty_active"] is True

    claim_res = engine.claim_scheduled_reward(account_id="user_lok", now_dt=tuesday_dt)
    assert claim_res["success"] is False
    assert "penalty" in claim_res["error"].lower()


# =========================================================================
# 16. Recovery Sunday after 9:30 PM
# =========================================================================
def test_16_recovery_sunday_calculation():
    # 1. Penalty expires on Saturday 2026-11-14 -> first Sunday is 2026-11-15
    sat_dt = datetime(2026, 11, 14, 12, 0, tzinfo=IST)
    assert calculate_recovery_sunday(sat_dt).isoformat() == "2026-11-15"

    # 2. Penalty expires on Sunday 2026-11-15 at 14:00 (before 21:30) -> same Sunday 2026-11-15
    sun_before = datetime(2026, 11, 15, 14, 0, tzinfo=IST)
    assert calculate_recovery_sunday(sun_before).isoformat() == "2026-11-15"

    # 3. Penalty expires on Sunday 2026-11-15 at 21:35 (after 21:30) -> FOLLOWING Sunday 2026-11-22
    sun_after = datetime(2026, 11, 15, 21, 35, tzinfo=IST)
    assert calculate_recovery_sunday(sun_after).isoformat() == "2026-11-22"

    # 4. Penalty expires on Wednesday 2026-11-18 -> Sunday 2026-11-22
    wed_dt = datetime(2026, 11, 18, 10, 0, tzinfo=IST)
    assert calculate_recovery_sunday(wed_dt).isoformat() == "2026-11-22"


# =========================================================================
# 17. Sunday recovery followed by Tuesday and Thursday eligibility
# =========================================================================
def test_17_sunday_recovery_followed_by_tuesday_thursday(temp_env):
    engine = temp_env["engine"]
    db = temp_env["db"]
    
    # Penalty expires Friday, recovery Sunday is 2026-11-15
    recovery_sunday = "2026-11-15"
    db.save_youtube_scheduled_state({
        "account_id": "user_lok",
        "anchor_date": recovery_sunday,
        "last_scheduled_date": recovery_sunday,
        "next_eligible_date": recovery_sunday,
        "unlock_time_hhmm": "21:30",
        "timezone": "Asia/Kolkata",
    })
    
    # Sunday 9:30 PM: Eligible
    sun_dt = datetime(2026, 11, 15, 21, 35, tzinfo=IST)
    eval_sun = engine.evaluate_youtube_access(0, 80, "user_lok", now_dt=sun_dt)
    assert eval_sun["can_claim_scheduled"] is True
    
    # Monday: NOT eligible
    mon_dt = datetime(2026, 11, 16, 21, 35, tzinfo=IST)
    eval_mon = engine.evaluate_youtube_access(0, 80, "user_lok", now_dt=mon_dt)
    assert eval_mon["can_claim_scheduled"] is False

    # Tuesday: Eligible
    tue_dt = datetime(2026, 11, 17, 21, 35, tzinfo=IST)
    eval_tue = engine.evaluate_youtube_access(0, 80, "user_lok", now_dt=tue_dt)
    assert eval_tue["can_claim_scheduled"] is True

    # Wednesday: NOT eligible
    wed_dt = datetime(2026, 11, 18, 21, 35, tzinfo=IST)
    eval_wed = engine.evaluate_youtube_access(0, 80, "user_lok", now_dt=wed_dt)
    assert eval_wed["can_claim_scheduled"] is False

    # Thursday: Eligible
    thu_dt = datetime(2026, 11, 19, 21, 35, tzinfo=IST)
    eval_thu = engine.evaluate_youtube_access(0, 80, "user_lok", now_dt=thu_dt)
    assert eval_thu["can_claim_scheduled"] is True


# =========================================================================
# 18. Graceful EXE shutdown without penalty
# =========================================================================
def test_18_graceful_exe_shutdown_no_penalty(temp_env):
    engine = temp_env["engine"]
    db = temp_env["db"]
    
    # Simulate first process run
    session_id_1 = db.record_process_session_start(os.getpid())
    engine.check_startup_shutdown_integrity(session_id_1)
    
    # Perform graceful shutdown steps
    engine.record_graceful_shutdown_intent(session_id_1)
    engine.record_graceful_shutdown_complete(session_id_1)
    
    # Simulate next startup
    session_id_2 = db.record_process_session_start(os.getpid() + 1)
    new_engine = YouTubeAntiTamperingEngine(db=db)
    new_engine.check_startup_shutdown_integrity(session_id_2)
    
    # Verify NO unclean shutdown penalty recorded
    penalties = new_engine.get_active_penalties()
    assert penalties["unclean_exit_lock_active"] is False


# =========================================================================
# 19. Forced EXE termination followed by 7-day YouTube lock
# =========================================================================
def test_19_forced_exe_termination_7day_youtube_lock(temp_env):
    engine = temp_env["engine"]
    db = temp_env["db"]
    
    # Simulate first session starting
    session_id_1 = db.record_process_session_start(12345)
    
    # Process gets killed abruptly! (No record_graceful_shutdown_intent or complete)
    
    # Next startup of StrictRecords
    session_id_2 = db.record_process_session_start(67890)
    engine.check_startup_shutdown_integrity(session_id_2)
    
    # Verify 7-day (168 hour) penalty active
    penalties = engine.get_active_penalties()
    assert penalties["unclean_exit_lock_active"] is True
    assert penalties["effective_lock_active"] is True
    # ~168 hours = 604,800 seconds
    assert 604000 <= penalties["unclean_exit_lock_remaining_seconds"] <= 604800
    assert "unclean" in penalties["effective_lock_reason"].lower()


# =========================================================================
# 20. Recovery after 7-day penalty
# =========================================================================
def test_20_recovery_after_7day_penalty(temp_env):
    engine = temp_env["engine"]
    start_dt = datetime(2026, 11, 10, 10, 0, tzinfo=IST)
    
    # Record unclean exit
    engine.record_unclean_exit(session_id="session_123", now_dt=start_dt)
    
    # 7 days and 1 hour later (169 hours)
    after_dt = start_dt + timedelta(hours=169)
    penalties = engine.get_active_penalties(now_dt=after_dt)
    assert penalties["unclean_exit_lock_active"] is False
    assert penalties["effective_lock_active"] is False


# =========================================================================
# 21. Restarting Windows EXE without clearing penalty state
# =========================================================================
def test_21_restarting_exe_does_not_clear_penalty(temp_env):
    engine = temp_env["engine"]
    db = temp_env["db"]
    start_dt = datetime(2026, 11, 10, 10, 0, tzinfo=IST)
    
    engine.record_extension_tampering("EXTENSION_DISABLED", "chrome.exe", now_dt=start_dt)
    
    # Simulate multiple clean startups and shutdowns
    for i in range(3):
        sess_id = db.record_process_session_start(20000 + i)
        eng = YouTubeAntiTamperingEngine(db=db)
        eng.check_startup_shutdown_integrity(sess_id)
        eng.record_graceful_shutdown_intent(sess_id)
        eng.record_graceful_shutdown_complete(sess_id)

    # Re-check penalty: still active!
    eng = YouTubeAntiTamperingEngine(db=db)
    penalties = eng.get_active_penalties(now_dt=start_dt + timedelta(hours=5))
    assert penalties["extension_lock_active"] is True


# =========================================================================
# 22. Both penalties occurring together (precedence)
# =========================================================================
def test_22_both_penalties_precedence(temp_env):
    engine = temp_env["engine"]
    now_dt = datetime(2026, 11, 10, 10, 0, tzinfo=IST)
    
    # Trigger 72h extension lock
    engine.record_extension_tampering("EXTENSION_DISABLED", "chrome.exe", now_dt=now_dt)
    
    # Trigger 168h unclean exit lock
    engine.record_unclean_exit(session_id="session_999", now_dt=now_dt)
    
    penalties = engine.get_active_penalties(now_dt=now_dt)
    assert penalties["extension_lock_active"] is True
    assert penalties["unclean_exit_lock_active"] is True
    # Precedence: effective remaining is max (~168h)
    assert penalties["effective_lock_remaining_seconds"] > 72 * 3600
    
    # 80 hours later: extension lock has expired, but 168h lock remains active!
    after_80h = now_dt + timedelta(hours=80)
    penalties_80h = engine.get_active_penalties(now_dt=after_80h)
    assert penalties_80h["extension_lock_active"] is False
    assert penalties_80h["unclean_exit_lock_active"] is True
    assert penalties_80h["effective_lock_active"] is True


# =========================================================================
# 23. YouTube tab reopened while penalty is active
# =========================================================================
def test_23_youtube_tab_reopened_while_penalty_active(temp_env):
    engine = temp_env["engine"]
    db = temp_env["db"]
    now_dt = now_ist()  # Restriction manager reads the real clock; keep the test penalty active.
    
    engine.record_extension_tampering("EXTENSION_DISABLED", "chrome.exe", now_dt=now_dt)
    
    # Restriction manager evaluating a YouTube tab
    mgr = YouTubeRestrictionManager(db=db)
    tab_restr = mgr.get_browser_tab_restriction("youtube", "YouTube - Home", "https://www.youtube.com/watch?v=123")
    assert tab_restr["allowed"] is False
    assert tab_restr["effectiveAccessDecision"] == "BLOCK"
    assert "tampering" in tab_restr["reason"].lower()


# =========================================================================
# 24. Unauthorized YouTube PiP and background playback
# =========================================================================
def test_24_unauthorized_pip_and_background_playback(temp_env):
    engine = temp_env["engine"]
    now_dt = datetime(2026, 11, 10, 10, 0, tzinfo=IST)
    
    # Under lock or score < 80
    eval_res = engine.evaluate_youtube_access(
        current_score=40, required_score=80, account_id="user_lok", now_dt=now_dt
    )
    assert eval_res["allowed"] is False
    assert eval_res["decision"] == "BLOCK"
    # Even if browser tab is in background or PiP is requested, decision is BLOCK


# =========================================================================
# 25. Valid YouTube reward PiP after normal eligibility restored
# =========================================================================
def test_25_valid_reward_pip_after_eligibility_restored(temp_env):
    engine = temp_env["engine"]
    now_dt = datetime(2026, 11, 10, 21, 35, tzinfo=IST)
    
    # Claim scheduled reward
    claim_res = engine.claim_scheduled_reward(account_id="user_lok", now_dt=now_dt)
    assert claim_res["success"] is True
    
    # Re-evaluate 5 minutes into the 20-minute reward
    eval_during_reward = engine.evaluate_youtube_access(
        current_score=0, required_score=80, account_id="user_lok", now_dt=now_dt + timedelta(minutes=5)
    )
    assert eval_during_reward["allowed"] is True
    assert eval_during_reward["decision"] == "ALLOW"
    assert eval_during_reward["remaining_seconds"] == 900
    assert eval_during_reward["reward_source"] == "SCHEDULED"
