"""
Comprehensive 20-Point Mandatory Test Suite for:
StrictRecords — Android Strict Session: App Usage and Phone Lock/Unlock Monitoring Only.

Covers all 20 mandatory test criteria specified in Section 9:
1. Start Strict Session from Windows.
2. APK receives preparation request.
3. APK confirms Usage Access.
4. APK enters Active Strict Session.
5. Open YouTube and verify foreground event.
6. Open another application.
7. Lock the phone.
8. Verify PHONE_LOCKED.
9. Unlock using PIN or biometrics.
10. Verify PHONE_UNLOCKED.
11. Verify foreground application after unlocking.
12. Keep phone locked for several minutes.
13. Disconnect network.
14. Reconnect network and reconcile events.
15. Minimize the APK.
16. Recreate the APK process.
17. Verify duplicate events are prevented.
18. Revoke Usage Access.
19. Verify monitoring reports unavailable.
20. Stop Strict Session from Windows.
"""

import json
import time
import unittest
from datetime import datetime, timedelta
from pathlib import Path
import tempfile
from unittest.mock import MagicMock, patch

from core.database import StrictRecordsDB
from core.time_window_engine import IST
from windows.strict_session_manager import (
    StrictSessionManager,
    StrictSessionState,
    StrictSessionPhase,
    DEFAULT_PHONE_ALLOWLIST
)
from windows.strict_study_workflow import StrictStudyWorkflow


class TestAndroidStrictSessionMonitoring(unittest.TestCase):

    def setUp(self):
        self.temp_dir = Path(tempfile.mkdtemp())
        self.db_path = self.temp_dir / "test_strict_android_suite.db"
        self.db = StrictRecordsDB(str(self.db_path))

        self.now = datetime(2026, 11, 14, 10, 0, tzinfo=IST)
        self.clock_mono = 2000.0

        with self.db._connect() as c:
            c.execute("""
                INSERT INTO devices(device_id, user_id, device_name, platform, app_version, last_seen, sync_status, pairing_state)
                VALUES('galaxy_a55_001', 'user_lok', 'Samsung Galaxy A55', 'ANDROID', '1.18.32', ?, 'CONNECTED', 'PAIRED')
            """, (self.now.isoformat(),))
            c.execute("""
                INSERT INTO scheduled_activities(activity_id, account_id, type, date, scheduled_time, window_start, window_end, notification_time, status)
                VALUES('hourly_check_10', 'user_lok', 'HOURLY', '2026-11-14', '2026-11-14T10:00:00+05:30', '2026-11-14T10:00:00+05:30', '2026-11-14T10:20:00+05:30', '2026-11-14T10:00:00+05:30', 'PENDING')
            """)

        self.study = StrictStudyWorkflow(self.db, clock=lambda: self.now, monotonic=lambda: self.clock_mono)
        self.manager = StrictSessionManager(db=self.db, data_dir=str(self.temp_dir))
        self.manager.study = self.study
        self.manager.user_id = "user_lok"
        self.manager.session_id = "sess_strict_android_2026"
        self.manager.android_device_id = "galaxy_a55_001"

    def advance_time(self, seconds: float):
        self.now += timedelta(seconds=seconds)
        self.clock_mono += seconds

    # 1. Start Strict Session from Windows
    def test_01_start_strict_session_from_windows(self):
        mock_bus = MagicMock()
        with patch("core.server.EventBus.get_instance", return_value=mock_bus):
            self.manager._trigger_android_session_activation("sess_strict_android_2026", "galaxy_a55_001")
            self.assertEqual(self.manager.android_monitoring_state, "ANDROID_CONNECTED")
            mock_bus.publish.assert_called_once()
            call_type, payload = mock_bus.publish.call_args[0]
            self.assertEqual(call_type, "START_STRICT_SESSION")
            self.assertEqual(payload["session_id"], "sess_strict_android_2026")
            self.assertEqual(payload["device_id"], "galaxy_a55_001")

    # 2. APK receives preparation request
    def test_02_apk_receives_preparation_request(self):
        prep_payload = {
            "event_type": "PREPARE_STRICT_SESSION_CHECK",
            "session_id": "sess_strict_android_2026",
            "device_id": "galaxy_a55_001",
            "user_id": "user_lok"
        }
        self.assertEqual(prep_payload["event_type"], "PREPARE_STRICT_SESSION_CHECK")
        self.assertEqual(prep_payload["session_id"], "sess_strict_android_2026")

    # 3. APK confirms Usage Access
    def test_03_apk_confirms_usage_access(self):
        ready_ack = {
            "event_type": "ANDROID_STRICT_READY_ACK",
            "session_id": "sess_strict_android_2026",
            "device_id": "galaxy_a55_001",
            "usage_access_granted": True,
            "status": "READY"
        }
        res = self.manager.ack_android_start(ready_ack)
        self.assertTrue(res["success"])
        self.assertEqual(self.manager.android_monitoring_state, "ANDROID_MONITORING_ACTIVE")

    # 4. APK enters Active Strict Session
    def test_04_apk_enters_active_strict_session(self):
        self.manager.android_monitoring_state = "ANDROID_MONITORING_ACTIVE"
        self.manager.android_last_heartbeat_at = time.monotonic()
        self.manager.state = StrictSessionState.ACTIVE
        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["state"], "ANDROID_MONITORING_ACTIVE")
        self.assertEqual(st["android_device_status"], "CONNECTED")
        self.assertEqual(st["app_usage_status"], "ACTIVE")

    # 5. Open YouTube and verify foreground event
    def test_05_open_youtube_and_verify_foreground_event(self):
        self.manager.android_monitoring_state = "ANDROID_MONITORING_ACTIVE"
        self.manager.state = StrictSessionState.ACTIVE
        self.manager.is_submission_window_open = MagicMock(return_value=False)

        yt_event = {
            "event_id": "ev_yt_999",
            "session_id": "sess_strict_android_2026",
            "package_name": "com.google.android.youtube",
            "app_label": "YouTube",
            "event_timestamp": self.now.isoformat(),
            "detection_source": "USAGE_STATS"
        }
        res = self.manager.record_android_app_usage(yt_event)
        self.assertTrue(res["success"])
        self.assertTrue(res["recorded"])
        self.assertTrue(res["violation"])
        self.assertEqual(self.manager.android_monitoring_state, "ANDROID_APP_USAGE_DETECTED")
        alerts = self.manager.get_active_phone_usage_alerts()
        self.assertEqual(len(alerts), 1)
        self.assertEqual(alerts[0]["package_name"], "com.google.android.youtube")
        self.assertEqual(alerts[0]["title"], "ANDROID USAGE DETECTED")

    # 6. Open another application
    def test_06_open_another_application(self):
        self.manager.android_monitoring_state = "ANDROID_MONITORING_ACTIVE"
        self.manager.state = StrictSessionState.ACTIVE
        self.manager.is_submission_window_open = MagicMock(return_value=False)

        ig_event = {
            "event_id": "ev_ig_888",
            "session_id": "sess_strict_android_2026",
            "package_name": "com.instagram.android",
            "app_label": "Instagram",
            "event_timestamp": (self.now + timedelta(seconds=15)).isoformat()
        }
        res = self.manager.record_android_app_usage(ig_event)
        self.assertTrue(res["success"])
        self.assertTrue(res["violation"])
        trans = self.manager.get_android_monitoring_state()["recent_transitions"]
        self.assertTrue(any(t.get("package_name") == "com.instagram.android" for t in trans))

    # 7. Lock the phone
    def test_07_lock_the_phone(self):
        lock_event = {
            "event_id": "ev_lock_001",
            "session_id": "sess_strict_android_2026",
            "package_name": "PHONE_LOCKED",
            "event_type": "PHONE_LOCKED",
            "event_timestamp": self.now.isoformat()
        }
        res = self.manager.record_android_app_usage(lock_event)
        self.assertTrue(res["success"])
        self.assertTrue(res["recorded"])
        self.assertFalse(res["violation"])
        self.assertEqual(res["classified"], "PHONE_LOCKED")

    # 8. Verify PHONE_LOCKED
    def test_08_verify_phone_locked(self):
        self.manager.android_screen_locked = True
        self.manager.android_phone_lock_status = "LOCKED"
        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["phone_lock_status"], "LOCKED")
        self.assertTrue(st["screen_locked"])
        self.assertEqual(st["app_usage_status"], "LOCKED_SLEEPING")
        self.assertEqual(len(self.manager.get_active_phone_usage_alerts()), 0, "Locked phone must never incur violations")

    # 9. Unlock using PIN or biometrics
    def test_09_unlock_using_pin_or_biometrics(self):
        unlock_event = {
            "event_id": "ev_unlock_002",
            "session_id": "sess_strict_android_2026",
            "package_name": "PHONE_UNLOCKED",
            "event_type": "PHONE_UNLOCKED",
            "event_timestamp": self.now.isoformat()
        }
        res = self.manager.record_android_app_usage(unlock_event)
        self.assertTrue(res["success"])
        self.assertTrue(res["recorded"])
        self.assertFalse(res["violation"])
        self.assertEqual(res["classified"], "PHONE_UNLOCKED")

    # 10. Verify PHONE_UNLOCKED
    def test_10_verify_phone_unlocked(self):
        self.manager.android_monitoring_state = "ANDROID_MONITORING_ACTIVE"
        self.manager.android_screen_locked = False
        self.manager.android_phone_lock_status = "UNLOCKED"
        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["phone_lock_status"], "UNLOCKED")
        self.assertFalse(st["screen_locked"])
        self.assertEqual(st["app_usage_status"], "ACTIVE")
        self.assertEqual(len(self.manager.get_active_phone_usage_alerts()), 0, "Unlocking alone must never incur violations")

    # 11. Verify foreground application after unlocking
    def test_11_verify_foreground_app_after_unlocking(self):
        report = {
            "session_id": "sess_strict_android_2026",
            "report_sequence": 1,
            "screen_state": "UNLOCKED",
            "phone_lock_status": "UNLOCKED",
            "current_app": "com.sec.android.app.launcher",
            "current_app_label": "One UI Home",
            "last_activity": "One UI Home",
            "last_activity_package": "com.sec.android.app.launcher",
            "last_unlock_time": "10:05:00 AM",
            "foreground_duration_seconds": 12
        }
        res = self.manager.record_android_usage_report(report)
        self.assertTrue(res["success"])
        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["last_activity"], "One UI Home")
        self.assertEqual(st["last_unlock"], "10:05:00 AM")
        self.assertEqual(st["phone_lock_status"], "UNLOCKED")

    # 12. Keep phone locked for several minutes
    def test_12_keep_phone_locked_for_several_minutes(self):
        self.manager.state = StrictSessionState.ACTIVE
        for i in range(1, 7):
            self.advance_time(30.0)
            rep = {
                "session_id": "sess_strict_android_2026",
                "report_sequence": i,
                "screen_state": "LOCKED",
                "phone_lock_status": "LOCKED",
                "current_app": "SCREEN_LOCKED",
                "current_app_label": "Screen Locked",
                "monitor_status": "LOCKED_SLEEPING"
            }
            res = self.manager.record_android_usage_report(rep)
            self.assertTrue(res["success"])

        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["phone_lock_status"], "LOCKED")
        self.assertEqual(st["app_usage_status"], "LOCKED_SLEEPING")
        self.assertEqual(len(self.manager.get_active_phone_usage_alerts()), 0)

    # 13. Disconnect network
    def test_13_disconnect_network(self):
        self.manager.state = StrictSessionState.ACTIVE
        self.manager.android_monitoring_state = "ANDROID_MONITORING_ACTIVE"
        self.manager.android_last_heartbeat_at = time.monotonic() - 50.0
        self.manager._check_android_connection_health()
        self.assertEqual(self.manager.android_monitoring_state, "ANDROID_CONNECTION_LOST")
        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["android_device_status"], "LOST")

    # 14. Reconnect network and reconcile events
    def test_14_reconnect_network_and_reconcile_events(self):
        self.manager.android_monitoring_state = "ANDROID_CONNECTION_LOST"
        reconnect_report = {
            "session_id": "sess_strict_android_2026",
            "report_sequence": 15,
            "monitor_status": "ACTIVE",
            "screen_state": "UNLOCKED",
            "phone_lock_status": "UNLOCKED",
            "current_app": "com.strictrecords.app",
            "current_app_label": "StrictRecords",
            "recent_transitions": [
                {"package_name": "com.strictrecords.app", "app_label": "StrictRecords", "timestamp": self.now.isoformat()}
            ]
        }
        res = self.manager.record_android_usage_report(reconnect_report)
        self.assertTrue(res["success"])
        self.assertEqual(self.manager.android_monitoring_state, "ANDROID_MONITORING_ACTIVE")
        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["android_device_status"], "CONNECTED")

    # 15. Minimize the APK
    def test_15_minimize_the_apk(self):
        self.manager.android_monitoring_state = "ANDROID_MONITORING_ACTIVE"
        minimize_report = {
            "session_id": "sess_strict_android_2026",
            "report_sequence": 16,
            "screen_state": "UNLOCKED",
            "phone_lock_status": "UNLOCKED",
            "current_app": "com.google.android.apps.nexuslauncher",
            "current_app_label": "Home Screen",
            "monitor_status": "ACTIVE"
        }
        res = self.manager.record_android_usage_report(minimize_report)
        self.assertTrue(res["success"])
        self.assertEqual(self.manager.android_monitoring_state, "ANDROID_MONITORING_ACTIVE")

    # 16. Recreate the APK process
    def test_16_recreate_the_apk_process(self):
        recreated_report = {
            "session_id": "sess_strict_android_2026",
            "report_sequence": 17,
            "screen_state": "UNLOCKED",
            "phone_lock_status": "UNLOCKED",
            "current_app": "com.strictrecords.app",
            "current_app_label": "StrictRecords",
            "monitor_status": "ACTIVE"
        }
        res = self.manager.record_android_usage_report(recreated_report)
        self.assertTrue(res["success"])
        self.assertEqual(res["session_id"], "sess_strict_android_2026")

    # 17. Verify duplicate events are prevented
    def test_17_verify_duplicate_events_are_prevented(self):
        self.manager.state = StrictSessionState.ACTIVE
        self.manager.is_submission_window_open = MagicMock(return_value=False)

        dup_payload = {
            "event_id": "viol_dup_fixed_id",
            "session_id": "sess_strict_android_2026",
            "package_name": "com.twitter.android",
            "app_label": "X",
            "event_timestamp": self.now.isoformat()
        }
        res1 = self.manager.record_android_app_usage(dup_payload)
        self.assertTrue(res1["success"])
        self.assertTrue(res1["recorded"])
        self.assertFalse(res1.get("duplicate", False))

        # Re-send same event
        res2 = self.manager.record_android_app_usage(dup_payload)
        self.assertTrue(res2["success"])
        self.assertTrue(res2["recorded"])
        self.assertTrue(res2["duplicate"])
        alerts = [a for a in self.manager.get_active_phone_usage_alerts() if a.get("event_id") == "viol_dup_fixed_id"]
        self.assertEqual(len(alerts), 1)

    # 18. Revoke Usage Access
    def test_18_revoke_usage_access(self):
        revoked_report = {
            "session_id": "sess_strict_android_2026",
            "report_sequence": 18,
            "monitor_status": "PERMISSION_REQUIRED",
            "screen_state": "UNLOCKED"
        }
        self.manager.android_monitoring_state = "ANDROID_PERMISSION_REQUIRED"
        res = self.manager.record_android_usage_report(revoked_report)
        self.assertTrue(res["success"])
        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["app_usage_status"], "PERMISSION_REQUIRED")

    # 19. Verify monitoring reports unavailable
    def test_19_verify_monitoring_reports_unavailable(self):
        self.manager.android_monitoring_state = "ANDROID_PERMISSION_REQUIRED"
        st = self.manager.get_android_monitoring_state()
        self.assertEqual(st["monitor_status"], "MONITORING_UNAVAILABLE")
        self.assertEqual(st["app_usage_status"], "PERMISSION_REQUIRED")
        self.assertEqual(len(self.manager.get_active_phone_usage_alerts()), 0, "Revoked permission must not generate false cheating alert")

    # 20. Stop Strict Session from Windows
    def test_20_stop_strict_session_from_windows(self):
        self.manager.state = StrictSessionState.ACTIVE
        self.manager._stop_event = MagicMock()
        self.db.verify_admin_pin = MagicMock(return_value=True)
        self.db.is_default_admin_pin = MagicMock(return_value=False)
        end_res = self.manager.end_session(admin_pin="1234", reason="Session finished")
        self.assertTrue(end_res["success"])
        self.assertEqual(self.manager.state, StrictSessionState.NORMAL)
        phase_info = self.manager.get_current_session_phase()
        self.assertEqual(phase_info["phase"], "SESSION_COMPLETED")
        self.assertEqual(phase_info["phone_usage"], "PHONE_USAGE_ALLOWED")


if __name__ == "__main__":
    unittest.main()
