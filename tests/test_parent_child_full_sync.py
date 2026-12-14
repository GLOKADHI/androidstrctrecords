"""Automated tests for Parent-Child Data Sync & Identity Separation (StrictRecords)."""

from __future__ import annotations

import pathlib
import sqlite3
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from core.child_full_sync import push_extended_child_records
from core.firebase_sync_client import WindowsFirebaseSyncClient


class _InMemoryKV:
    def __init__(self):
        self.kv = {}


class _FakeSyncClient:
    def __init__(self, conn: sqlite3.Connection, *, configured: bool = True, uid: str = "student_uid_abc"):
        self.conn = conn
        self._configured = configured
        self.uid = uid
        self.user_id = uid
        self.device_id = "win_pc_01"
        self.digests = {}
        self.pushed = []

    def is_configured(self) -> bool:
        return self._configured

    def _get_credentials(self):
        return {
            "workspace_id": self.uid,
            "uid": self.uid,
            "email": "mdaadhithyalok@gmail.com",
            "id_token": "tok_student" if self._configured else "",
            "refresh_token": "ref_student" if self._configured else "",
        }

    def _payload_digest(self, payload):
        return WindowsFirebaseSyncClient._payload_digest(payload)

    def _changed_since_last_push(self, kind: str, entity_id: str, digest: str) -> bool:
        return self.digests.get((kind, entity_id)) != digest

    def _record_pushed_digest(self, kind: str, entity_id: str, digest: str, *, conn=None) -> None:
        self.digests[(kind, entity_id)] = digest

    def _upsert_document(self, collection: str, doc_id: str, data: dict) -> bool:
        self.pushed.append((collection, doc_id, data))
        return True


def _build_test_sqlite() -> sqlite3.Connection:
    conn = sqlite3.connect(":memory:")
    conn.execute("CREATE TABLE youtube_video_rewards (reward_id TEXT PRIMARY KEY, date TEXT, coins INTEGER, updated_at TEXT)")
    conn.execute("INSERT INTO youtube_video_rewards VALUES ('yr_1', '2026-12-12', 3, '2026-12-12T08:00:00Z')")

    conn.execute("CREATE TABLE activity_journal_events (event_id TEXT PRIMARY KEY, account_id TEXT, domain TEXT, title TEXT, calories INTEGER, updated_at TEXT)")
    conn.execute("INSERT INTO activity_journal_events VALUES ('meal_1', 'user_lok', 'NUTRITION', 'Breakfast Idli', 420, '2026-12-12T08:30:00Z')")
    conn.execute("INSERT INTO activity_journal_events VALUES ('slp_1', 'user_lok', 'SLEEP', 'Sleep 7.5h', 0, '2026-12-12T06:45:00Z')")

    conn.execute("CREATE TABLE hydration_hourly_slots (slot_id TEXT PRIMARY KEY, account_id TEXT, date TEXT, status TEXT, updated_at TEXT)")
    conn.execute("INSERT INTO hydration_hourly_slots VALUES ('hyd_09', 'user_lok', '2026-12-12', 'ACCEPTED', '2026-12-12T09:10:00Z')")

    conn.execute("CREATE TABLE gym_mode_sessions (session_id TEXT PRIMARY KEY, status TEXT, updated_at TEXT)")
    conn.execute("INSERT INTO gym_mode_sessions VALUES ('gym_1', 'COMPLETED', '2026-12-12T07:50:00Z')")

    conn.execute("CREATE TABLE scheduled_activities (activity_id TEXT PRIMARY KEY, account_id TEXT, type TEXT, date TEXT, status TEXT)")
    conn.execute("INSERT INTO scheduled_activities VALUES ('act_1', 'user_lok', 'COLLEGE', '2026-12-12', 'VERIFIED')")

    conn.execute("CREATE TABLE exam_prebookings (booking_id TEXT PRIMARY KEY, account_id TEXT, exam_name TEXT, exam_date TEXT, status TEXT, updated_at TEXT)")
    conn.execute("INSERT INTO exam_prebookings VALUES ('ex_1', 'user_lok', 'OS Final', '2026-12-15', 'EXAM_APPROVED', '2026-12-12T10:00:00Z')")

    conn.execute("CREATE TABLE daily_summary_snapshots (date TEXT PRIMARY KEY, account_id TEXT, productivity_pct INTEGER, snapshot_hash TEXT)")
    conn.execute("INSERT INTO daily_summary_snapshots VALUES ('2026-12-12', 'user_lok', 84, 'h123')")

    conn.execute("CREATE TABLE device_app_controls (control_id TEXT PRIMARY KEY, package_name TEXT, status TEXT, device_token TEXT, updated_at TEXT)")
    conn.execute("INSERT INTO device_app_controls VALUES ('ctl_1', 'chrome.exe', 'BLOCKED', 'SECRET_TOK_DO_NOT_SHARE', '2026-12-12T10:05:00Z')")

    conn.execute("CREATE TABLE notification_center (notification_key TEXT PRIMARY KEY, category TEXT, event_type TEXT, title TEXT, timestamp TEXT)")
    conn.execute("INSERT INTO notification_center VALUES ('nk_acc_1', 'SYSTEM', 'ACCESSIBILITY_DISABLED', 'Accessibility Off', '2026-12-12T11:00:00Z')")

    conn.execute("CREATE TABLE admin_audit_logs (audit_id TEXT PRIMARY KEY, action_type TEXT, reason TEXT, timestamp TEXT)")
    conn.execute("INSERT INTO admin_audit_logs VALUES ('aud_1', 'SCHEDULE_CONFIRMED', 'Confirmed morning plan', '2026-12-12T07:00:00Z')")
    return conn


def test_full_child_sync_exports_all_categories_dedups_and_strips_secrets():
    conn = _build_test_sqlite()
    fake = _FakeSyncClient(conn, configured=True, uid="student_uid_xyz")

    counts = push_extended_child_records(fake, conn=conn)

    expected_cols = {
        "coins_rewards",
        "nutrition_meals",
        "sleep_records",
        "hydration_records",
        "workouts",
        "attendance_records",
        "bookings",
        "daily_summary_snapshots",
        "browser_monitoring",
        "accessibility_history",
        "audit_events",
    }
    assert expected_cols.issubset(set(counts.keys()))

    # Verify legacy 'user_lok' normalized to student's Firebase UID & secrets stripped
    by_col = {col: data for col, _, data in fake.pushed}
    assert by_col["nutrition_meals"]["account_id"] == "student_uid_xyz"
    assert by_col["nutrition_meals"]["owner_uid"] == "student_uid_xyz"
    assert by_col["nutrition_meals"]["updated_at"] == "2026-12-12T08:30:00Z"
    assert "device_token" not in by_col["browser_monitoring"]

    # Second run with unchanged records must skip all duplicates!
    fake.pushed.clear()
    counts_second = push_extended_child_records(fake, conn=conn)
    assert counts_second == {}
    assert fake.pushed == []


def test_offline_or_unconfigured_sync_never_fakes_upload():
    conn = _build_test_sqlite()
    fake_offline = _FakeSyncClient(conn, configured=False, uid="student_uid_xyz")
    counts = push_extended_child_records(fake_offline, conn=conn)
    assert counts == {}
    assert fake_offline.pushed == []
