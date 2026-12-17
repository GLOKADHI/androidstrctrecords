"""
Unit tests for GYM Mode Engine (Windows / Server / Restriction components)
"""

from datetime import datetime
import pytest

from core.database import StrictRecordsDB
from core.gym_mode_engine import (
    GymModeEngine,
    calculate_access_expiry,
    format_lives_badge,
    get_iso_week_key,
    is_within_activation_window,
)
from core.time_window_engine import IST


def test_activation_window_boundaries():
    # 4:59 PM (16:59) -> False
    t_459 = datetime(2026, 10, 19, 16, 59, tzinfo=IST)
    assert not is_within_activation_window(t_459)

    # 5:00 PM (17:00) -> True
    t_500 = datetime(2026, 10, 19, 17, 0, tzinfo=IST)
    assert is_within_activation_window(t_500)

    # 6:00 PM (18:00) -> True
    t_600 = datetime(2026, 10, 19, 18, 0, tzinfo=IST)
    assert is_within_activation_window(t_600)

    # 8:29 PM (20:29) -> True
    t_829 = datetime(2026, 10, 19, 20, 29, tzinfo=IST)
    assert is_within_activation_window(t_829)

    # 8:30 PM (20:30) -> False
    t_830 = datetime(2026, 10, 19, 20, 30, tzinfo=IST)
    assert not is_within_activation_window(t_830)

    # 9:00 PM (21:00) -> False
    t_900 = datetime(2026, 10, 19, 21, 0, tzinfo=IST)
    assert not is_within_activation_window(t_900)


def test_duration_and_cutoff_calculation():
    # 5:00 PM -> 8:30 PM (3.5 hours / daily cutoff)
    t_500 = datetime(2026, 10, 19, 17, 0, tzinfo=IST)
    exp_500 = calculate_access_expiry(t_500)
    assert exp_500 == datetime(2026, 10, 19, 20, 30, tzinfo=IST)

    # 5:30 PM -> 8:30 PM (capped at 8:30 PM daily cutoff)
    t_530 = datetime(2026, 10, 19, 17, 30, tzinfo=IST)
    exp_530 = calculate_access_expiry(t_530)
    assert exp_530 == datetime(2026, 10, 19, 20, 30, tzinfo=IST)

    # 7:00 PM -> 8:30 PM (1h 30m, capped at 8:30 PM)
    t_700 = datetime(2026, 10, 19, 19, 0, tzinfo=IST)
    exp_700 = calculate_access_expiry(t_700)
    assert exp_700 == datetime(2026, 10, 19, 20, 30, tzinfo=IST)

    # 8:00 PM -> 8:30 PM (30m, capped at 8:30 PM)
    t_800 = datetime(2026, 10, 19, 20, 0, tzinfo=IST)
    exp_800 = calculate_access_expiry(t_800)
    assert exp_800 == datetime(2026, 10, 19, 20, 30, tzinfo=IST)

    # 8:29 PM -> 8:30 PM (1m)
    t_829 = datetime(2026, 10, 19, 20, 29, tzinfo=IST)
    exp_829 = calculate_access_expiry(t_829)
    assert exp_829 == datetime(2026, 10, 19, 20, 30, tzinfo=IST)


def test_format_lives_badge():
    assert format_lives_badge(3) == "♥ ♥ ♥ — 3/3 lives"
    assert format_lives_badge(2) == "♥ ♥ ♡ — 2/3 lives"
    assert format_lives_badge(1) == "♥ ♡ ♡ — 1/3 lives"
    assert format_lives_badge(0) == "♡ ♡ ♡ — 0/3 lives"


def test_gym_mode_database_and_engine(tmp_path):
    db_file = str(tmp_path / "test_gym_mode.db")
    db = StrictRecordsDB(db_file)
    engine = GymModeEngine(db)

    # Initial state
    st = db.get_gym_mode_state("user_lok")
    assert not st["is_active"]
    assert st["lives_balance"] == 3

    # Activation outside window
    t_early = datetime(2026, 10, 19, 15, 0, tzinfo=IST)
    res_early = engine.activate_session("ACT-20261019-GYM", dt=t_early)
    assert not res_early["success"]

    # Valid activation at 5:00 PM
    t_valid = datetime(2026, 10, 19, 17, 0, tzinfo=IST)
    from core.gym_daily_decision import DailyGymDecision
    DailyGymDecision(db).save('user_lok','2026-10-19',True,0,'fixture-gym-choice',actor='fixture',device_id='fixture',current=t_early)
    with db._connect() as conn:
        conn.execute("INSERT INTO scheduled_activities(activity_id,account_id,type,date,scheduled_time,window_start,window_end,notification_time,status) VALUES('ACT-20261019-GYM','user_lok','GYM','2026-10-19','2026-10-19T17:00:00+05:30','2026-10-19T18:30:00+05:30','2026-10-19T19:00:00+05:30','2026-10-19T17:00:00+05:30','SCHEDULED')")
    res_valid = engine.activate_session("ACT-20261019-GYM", dt=t_valid)
    assert res_valid["success"]
    assert "session_id" in res_valid

    # Check database active status at 5:00 PM
    valid_ms = int(t_valid.timestamp() * 1000)
    assert db.is_gym_mode_music_active("user_lok", now_ms=valid_ms)
    st_active = db.get_gym_mode_state("user_lok", now_ms=valid_ms)
    assert st_active["is_active"]
    assert st_active["lives_balance"] == 3

    # Cannot activate again while active
    res_dup = engine.activate_session("ACT-20261019-GYM-2", dt=t_valid)
    assert not res_dup["success"]

    # Deactivate early
    deact_res = engine.deactivate_early(dt=t_valid)
    assert deact_res["success"]

    # Should no longer be active
    assert not db.is_gym_mode_music_active("user_lok")


def test_gym_mode_sync_events_batch(tmp_path):
    db_file = str(tmp_path / "test_sync_gym.db")
    db = StrictRecordsDB(db_file)

    # Android syncs active session
    events = [
        {
            "event_id": "sync_1",
            "event_type": "GYM_MODE_SESSION_UPDATE",
            "timestamp": "2026-10-19T17:00:00",
            "payload": {
                "session_id": "sess_100",
                "gym_activity_id": "ACT-20261019-GYM",
                "activation_time_ms": int(datetime(2026, 10, 19, 17, 0, tzinfo=IST).timestamp() * 1000),
                "access_expiry_ms": int(datetime(2026, 10, 19, 19, 0, tzinfo=IST).timestamp() * 1000),
                "proof_deadline_ms": int(datetime(2026, 10, 19, 19, 30, tzinfo=IST).timestamp() * 1000),
                "status": "ACTIVE",
                "lives_balance": 3,
            },
        }
    ]
    db.process_sync_events_batch("android_device_1", events, "user_lok")
    st = db.get_gym_mode_state("user_lok")
    assert st["lives_balance"] == 3

    # Android syncs life deduction
    deduct_event = [
        {
            "event_id": "sync_2",
            "event_type": "GYM_MODE_LIFE_DEDUCTED",
            "timestamp": "2026-10-19T20:00:00",
            "payload": {
                "gym_activity_id": "ACT-20261019-GYM",
                "reason": "Proof deadline expired",
                "remaining_lives": 2,
            },
        }
    ]
    db.process_sync_events_batch("android_device_1", deduct_event, "user_lok")
    st_deducted = db.get_gym_mode_state("user_lok")
    # Legacy client claims cannot mutate the canonical life balance.
    assert st_deducted["lives_balance"] == 3
    assert not st_deducted['is_active']
    with db._connect() as conn:
        assert conn.execute("SELECT count(*) FROM sync_events WHERE sync_status='PENDING_RECONCILIATION'").fetchone()[0]==2


def test_purchased_hearts_weekly_first_and_monday_reset(tmp_path):
    """R3: Separate weekly/purchased balances, no 3-heart total clamp, weekly-first consumption, Monday 00:00 reset."""
    from core.coins_marketplace_engine import CoinsMarketplaceEngine

    db = StrictRecordsDB(str(tmp_path / "test_hearts.db"))
    gym = GymModeEngine(db)
    mkt = CoinsMarketplaceEngine(db)

    # Credit 900 eligible points -> 6 Coins
    with db._connect() as conn:
        conn.execute(
            """
            INSERT INTO score_events
            (event_id, date, is_dev_mode, timestamp, event_type, device_id, description, points, rule_version, audit_json)
            VALUES ('ev_pts_900', '2026-12-17', 0, '2026-12-17 09:00:00', 'PC_SHUTDOWN_BONUS', 'android', 'Verified', 900, 1, '{}')
            """
        )

    # Buy 2 Gym Hearts (6 Coins total)
    p1 = mkt.purchase_product(product_id="mkt_gym_heart_1", idempotency_key="idem_h1")
    p2 = mkt.purchase_product(product_id="mkt_gym_heart_1", idempotency_key="idem_h2")
    assert p1["success"] and p2["success"]

    # State has 3 weekly + 2 purchased = 5 total (no 3-heart total clamp!)
    t_thu = datetime(2026, 12, 17, 17, 0, tzinfo=IST)  # 2026-W51 Thursday
    st = gym.state("user_lok", dt=t_thu)
    assert st["lives_balance"] == 5
    assert st["weekly_included_hearts"] == 3
    assert st["used_weekly_hearts"] == 0
    assert st["remaining_weekly_hearts"] == 3
    assert st["lifetime_purchased_hearts"] == 2
    assert st["lifetime_purchased_hearts_consumed"] == 0
    assert st["available_purchased_hearts"] == 2
    assert st["total_available_hearts"] == 5
    assert "2 purchased" in format_lives_badge(
        st["total_available_hearts"],
        weekly_remaining=st["remaining_weekly_hearts"],
        purchased_available=st["available_purchased_hearts"],
    )

    # Deduct 4 hearts sequentially: first 3 must come from WEEKLY_INCLUDED, 4th from PURCHASED
    with db._connect() as conn:
        sources = []
        for idx in range(4):
            res = GymModeEngine.consume_one_heart(conn, "user_lok", reference_id=f"ref_{idx}", now_iso=t_thu.isoformat())
            assert res["consumed"]
            sources.append(res["heart_source"])
        assert sources == ["WEEKLY_INCLUDED", "WEEKLY_INCLUDED", "WEEKLY_INCLUDED", "PURCHASED"]

    st_after = gym.state("user_lok", dt=t_thu)
    assert st_after["remaining_weekly_hearts"] == 0
    assert st_after["used_weekly_hearts"] == 3
    assert st_after["lifetime_purchased_hearts"] == 2
    assert st_after["lifetime_purchased_hearts_consumed"] == 1
    assert st_after["available_purchased_hearts"] == 1
    assert st_after["total_available_hearts"] == 1
    assert st_after["lives_balance"] == 1

    # Next Monday 00:00 (2026-12-21, 2026-W52): weekly resets to 3, purchased (1 remaining) persists -> 4 total!
    t_mon = datetime(2026, 12, 21, 0, 5, tzinfo=IST)
    st_mon = gym.state("user_lok", dt=t_mon)
    assert st_mon["weekly_included_hearts"] == 3
    assert st_mon["used_weekly_hearts"] == 0
    assert st_mon["remaining_weekly_hearts"] == 3
    assert st_mon["lifetime_purchased_hearts"] == 2
    assert st_mon["lifetime_purchased_hearts_consumed"] == 1
    assert st_mon["available_purchased_hearts"] == 1
    assert st_mon["total_available_hearts"] == 4
    assert st_mon["lives_balance"] == 4

