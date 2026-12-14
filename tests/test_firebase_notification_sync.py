from datetime import date

from core.firebase_sync_client import WindowsFirebaseSyncClient


def test_daily_summary_is_projected_from_authoritative_ledger_and_keeps_negative_balance():
    payload = WindowsFirebaseSyncClient._daily_summary_payload(
        "2026-12-10",
        {
            "date": "2026-12-10",
            "raw_verified_points": -1,
            "verified_earned_points": 8,
            "verified_deducted_points": 9,
            "pending_transactions": 2,
        },
        7,
        "Asia/Kolkata",
    )
    assert payload["opening_balance"] == 0
    assert payload["points_earned"] == 8
    assert payload["points_deducted"] == 9
    assert payload["closing_balance"] == -1
    assert payload["pending_transactions"] == 2
    assert payload["coin_balance"] is None
    assert payload["finalized"] is True
    assert payload["timezone"] == "Asia/Kolkata"
    assert payload["finalized_at"].endswith("+05:30")


def test_daily_summary_uses_timezone_offset_for_day_boundary():
    payload = WindowsFirebaseSyncClient._daily_summary_payload(
        "2026-11-01",
        {"raw_verified_points": 0, "verified_earned_points": 0, "verified_deducted_points": 0},
        1,
        "America/Los_Angeles",
    )
    assert payload["finalized_at"].endswith("-08:00")


def test_cloud_imported_notifications_are_not_republished_as_new_local_events():
    assert WindowsFirebaseSyncClient._notification_event_type({
        "source": "FIREBASE_NOTIFICATION", "category": "PROOF", "event_type": "PROOF_REJECTED"
    }) is None
    assert WindowsFirebaseSyncClient._notification_event_type({
        "source": "ANDROID", "category": "ACCESSIBILITY", "event_type": "ACCESSIBILITY_DISABLED"
    }) is None
    assert WindowsFirebaseSyncClient._notification_event_type({
        "source": "STRICTRECORDS", "category": "DEVICE", "event_type": "ANDROID_DISCONNECTED"
    }) == "DEVICE_HEARTBEAT_LOST"
