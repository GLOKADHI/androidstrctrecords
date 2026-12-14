import http.server
import json
import os
import tempfile
import threading
import unittest
import urllib.request
from unittest.mock import patch

from core.database import StrictRecordsDB
from core.firebase_sync_client import (
    WindowsFirebaseSyncClient,
    from_firestore_document,
    ist_today,
    to_firestore_fields,
)
from core.server import StrictRecordsRequestHandler


class FirebaseSyncClientTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmp.name, "test.db")
        self.db = StrictRecordsDB(db_path=self.db_path)

    def tearDown(self):
        self.tmp.cleanup()

    def test_ist_today_format_and_unconfigured_client(self):
        today = ist_today()
        self.assertRegex(today, r"^\d{4}-\d{2}-\d{2}$")
        cli = WindowsFirebaseSyncClient(self.db, project_id="", api_key="")
        self.assertFalse(cli.is_configured())
        res = cli.sync_once()
        self.assertFalse(res["success"])
        self.assertFalse(res["configured"])
        self.assertEqual(cli.get_status()["provider"], "firebase_firestore")

    def test_firestore_typed_field_round_trip(self):
        payload = {
            "note_id": "n_1",
            "revision_id": 4,
            "score": 12.5,
            "locked": True,
            "nested": {"tag": "study"},
            "items": ["a", "b"],
            "nullable": None,
        }
        fields = to_firestore_fields(payload)
        parsed = from_firestore_document({
            "name": "projects/p/databases/(default)/documents/workspaces/user_lok/notes/n_1",
            "fields": fields,
        })
        self.assertEqual(parsed["note_id"], "n_1")
        self.assertEqual(parsed["revision_id"], 4)
        self.assertEqual(parsed["score"], 12.5)
        self.assertTrue(parsed["locked"])
        self.assertEqual(parsed["nested"]["tag"], "study")
        self.assertEqual(parsed["items"], ["a", "b"])
        self.assertIsNone(parsed["nullable"])

    def test_configure_push_notes_and_pull_delta(self):
        self.db.save_session_note({
            "note_id": "note_fb_1",
            "user_id": "user_lok",
            "session_id": "sess_fb_1",
            "device_id": "windows_pc",
            "subject": "Systems",
            "title": "Firestore Notes",
            "content_md": "## Offline first sync",
            "hourly_slot_id": "slot_10:00-11:00",
        })
        cli = WindowsFirebaseSyncClient(self.db)
        cfg_res = cli.configure(
            project_id="strictrecords-test",
            api_key="AIzaSyDummyFirebaseWebApiKey123456",
            app_id="1:123456:android:abc123",
            workspace_id="user_lok",
        )
        self.assertTrue(cfg_res["success"])
        self.assertTrue(cli.is_configured())

        calls = []

        def fake_firestore(method, path, payload=None, timeout=12.0):
            calls.append((method, path))
            if ":runQuery" in path:
                return [
                    {
                        "document": {
                            "name": "projects/strictrecords-test/databases/(default)/documents/workspaces/user_lok/user_settings/theme",
                            "fields": to_firestore_fields({
                                "setting_key": "theme",
                                "server_version_ms": 987654,
                            }),
                        }
                    }
                ]
            return {"name": path}

        with patch.object(cli, "_firestore_request", side_effect=fake_firestore):
            res = cli.sync_once()

        self.assertTrue(res["success"])
        self.assertEqual(res["provider"], "firebase_firestore")
        self.assertEqual(res["notes_pushed"], 1)
        self.assertEqual(res["latest_version"], 987654)
        self.assertEqual(cli.get_status()["last_pulled_version"], 987654)

    def test_http_firebase_sync_endpoints(self):
        cli = WindowsFirebaseSyncClient(self.db)

        class _TestHandler(StrictRecordsRequestHandler):
            firebase_sync_client = cli
            supabase_sync_client = cli
            db = self.db

            def log_message(self, format, *args):
                return

        srv = http.server.HTTPServer(("127.0.0.1", 0), _TestHandler)
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            base = f"http://127.0.0.1:{srv.server_port}"
            with urllib.request.urlopen(f"{base}/api/sync/firebase/status", timeout=5) as resp:
                st = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(st["success"])
            self.assertFalse(st["firebase"]["configured"])

            cfg_body = json.dumps({
                "project_id": "strictrecords-http",
                "api_key": "AIzaSyDummyFirebaseWebApiKey123456",
                "app_id": "1:123456:android:abc123",
                "workspace_id": "user_lok",
            }).encode("utf-8")
            req = urllib.request.Request(
                f"{base}/api/sync/firebase/configure",
                data=cfg_body,
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=5) as resp:
                cfg_res = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(cfg_res["success"])
            self.assertTrue(cfg_res["configured"])
            self.assertEqual(cfg_res["project_id"], "strictrecords-http")

            with urllib.request.urlopen(f"{base}/api/sync/firebase/public_config", timeout=5) as resp:
                pub = json.loads(resp.read().decode("utf-8"))
            self.assertTrue(pub["success"])
            self.assertTrue(pub["configured"])
            self.assertEqual(pub["project_id"], "strictrecords-http")
            self.assertEqual(pub["api_key"], "AIzaSyDummyFirebaseWebApiKey123456")

            with patch.object(cli, "_firestore_request", return_value=[]):
                sync_req = urllib.request.Request(f"{base}/api/sync/firebase/sync_now", data=b"{}", method="POST")
                with urllib.request.urlopen(sync_req, timeout=20) as resp:
                    sync_res = json.loads(resp.read().decode("utf-8"))
                self.assertTrue(sync_res["success"])
                self.assertEqual(sync_res["provider"], "firebase_firestore")
        finally:
            srv.shutdown()
            srv.server_close()

    def test_bidirectional_settings_schedules_and_points_sync(self):
        with self.db._connect() as conn:
            conn.execute(
                "INSERT INTO system_config (config_key, config_value, updated_at) VALUES (?, ?, ?)",
                ("wake_up_music_title", "Morning Flute", "2026-12-08T10:00:00Z"),
            )
            conn.execute(
                """
                INSERT INTO score_events (
                    event_id, date, is_dev_mode, timestamp, event_type, device_id,
                    description, points, rule_version, audit_json
                ) VALUES (?, ?, 0, ?, ?, ?, ?, ?, 1, '{}')
                """,
                ("ev_win_1", "2026-12-08", "2026-12-08T10:05:00Z", "STUDY_PROOF", "windows_pc", "Study", 10),
            )
            conn.commit()

        cli = WindowsFirebaseSyncClient(
            self.db,
            project_id="strictrecords-bi",
            api_key="AIzaSyDummyFirebaseWebApiKey123456",
            workspace_id="user_lok",
        )
        uploaded = []

        def fake_req(method, path, payload=None, timeout=12.0):
            if method == "PATCH":
                uploaded.append(path)
                return {"name": path}
            if ":runQuery" in path:
                if "user_settings" in json.dumps(payload):
                    return [{
                        "document": {
                            "name": "projects/p/databases/(default)/documents/workspaces/user_lok/user_settings/theme_mode",
                            "fields": to_firestore_fields({
                                "setting_key": "theme_mode",
                                "setting_value": {"value": "dark_botanical"},
                                "source_device_id": "android_a55",
                                "server_version_ms": 2000,
                            }),
                        }
                    }]
                if "points_transactions" in json.dumps(payload):
                    return [{
                        "document": {
                            "name": "projects/p/databases/(default)/documents/workspaces/user_lok/points_transactions/ev_and_1",
                            "fields": to_firestore_fields({
                                "event_id": "ev_and_1",
                                "tx_date": "2026-12-08",
                                "created_at": "2026-12-08T10:15:00Z",
                                "event_type": "WAKE_UP_VERIFIED",
                                "device_id": "android_a55",
                                "source_device_id": "android_a55",
                                "description": "Eye gaze passed",
                                "points": 5,
                                "server_version_ms": 2001,
                            }),
                        }
                    }]
                if "schedules" in json.dumps(payload):
                    return [{
                        "document": {
                            "name": "projects/p/databases/(default)/documents/workspaces/user_lok/schedules/sched_2026-12-09",
                            "fields": to_firestore_fields({
                                "schedule_id": "sched_2026-12-09",
                                "schedule_date": "2026-12-09",
                                "status": "CONFIRMED",
                                "wake_up_time": "06:30",
                                "is_locked": True,
                                "source_device_id": "android_a55",
                                "server_version_ms": 2002,
                            }),
                        }
                    }]
                return []
            return {}

        with patch.object(cli, "_firestore_request", side_effect=fake_req):
            res = cli.sync_once()

        self.assertTrue(res["success"])
        self.assertGreaterEqual(res["settings_pushed"], 1)
        self.assertEqual(res["points_pushed"], 1)
        self.assertEqual(res["pulled_applied"], 3)
        self.assertTrue(any("points_transactions/ev_win_1" in p for p in uploaded))

        with self.db._connect() as conn:
            theme_row = conn.execute("SELECT config_value FROM system_config WHERE config_key='theme_mode'").fetchone()
            self.assertEqual(theme_row[0], "dark_botanical")
            ev_row = conn.execute("SELECT points FROM score_events WHERE event_id='ev_and_1'").fetchone()
            self.assertEqual(ev_row[0], 5)
            sched_row = conn.execute("SELECT wake_up_time, locked_at FROM routine_schedules WHERE schedule_id='sched_2026-12-09'").fetchone()
            self.assertEqual(sched_row[0], "06:30")
            self.assertTrue(bool(sched_row[1]))

    def test_seed_from_bundled_config_preserves_unseeded_default_until_called(self):
        cli = WindowsFirebaseSyncClient(self.db)
        self.assertFalse(cli.is_configured())
        self.assertTrue(cli.seed_from_bundled_config())
        self.assertTrue(cli.is_configured())
        status = cli.get_status()
        self.assertEqual(status["project_id"], "strict-records-6d0ab")
        self.assertTrue(status["app_id"].startswith("1:"))

    def test_family_mode_app_locks_and_heartbeat_sync(self):
        from core.family_mode_schedule import FamilyModeSchedule
        FamilyModeSchedule(self.db)
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO family_mode_sessions (
                    session_id, account_id, date, start_time, end_time, start_ms, end_ms,
                    duration_minutes, description, pc_device_id, pc_device_name, status,
                    created_at, updated_at
                ) VALUES (?, 'user_lok', '2026-12-09', '2026-12-09T19:00:00', '2026-12-09T20:00:00', 1000, 3601000,
                          60, 'Dinner', 'windows_pc', 'PC', 'ACTIVE', '2026-12-09T13:30:00Z', '2026-12-09T13:30:00Z')
                """,
                ("fm_win_1",),
            )
            conn.commit()

        cli = WindowsFirebaseSyncClient(
            self.db,
            project_id="strict-records-6d0ab",
            api_key="AIzaSyDummyFirebaseWebApiKey123456",
            workspace_id="user_lok",
        )
        uploaded_paths = []

        def fake_req(method, path, payload=None, timeout=12.0):
            if method == "PATCH":
                uploaded_paths.append(path)
                return {"name": path}
            if ":runQuery" in path:
                raw_q = json.dumps(payload)
                if "device_heartbeats" in raw_q:
                    return [{
                        "document": {
                            "name": "projects/p/databases/(default)/documents/workspaces/user_lok/device_heartbeats/android_pixel",
                            "fields": to_firestore_fields({
                                "device_id": "android_pixel",
                                "device_connectivity": "ANDROID_ONLINE",
                                "battery_pct": 87,
                                "last_frame_at": "2026-12-09T13:35:00Z",
                                "power_profile": "Pixel 9",
                                "server_version_ms": 3001,
                            }),
                        }
                    }]
                if "family_mode" in raw_q:
                    return [{
                        "document": {
                            "name": "projects/p/databases/(default)/documents/workspaces/user_lok/family_mode/fm_and_1",
                            "fields": to_firestore_fields({
                                "session_id": "fm_and_1",
                                "account_id": "user_lok",
                                "schedule_date": "2026-12-09",
                                "start_time": "2026-12-09T20:00:00",
                                "end_time": "2026-12-09T21:00:00",
                                "start_ms": 4000,
                                "end_ms": 3604000,
                                "reason": "Family walk",
                                "status": "ACTIVE",
                                "active": True,
                                "policy": {"duration_minutes": 60, "pc_device_name": "Windows PC"},
                                "source_device_id": "android_pixel",
                                "server_version_ms": 3002,
                            }),
                        }
                    }]
                return []
            return {}

        with patch.object(cli, "_firestore_request", side_effect=fake_req):
            res = cli.sync_once()

        self.assertTrue(res["success"])
        self.assertTrue(any("user_settings/android_app_locks" in p for p in uploaded_paths))
        self.assertTrue(any("family_mode/fm_win_1" in p for p in uploaded_paths))

        with self.db._connect() as conn:
            dev_row = conn.execute("SELECT battery_level, sync_status FROM devices WHERE device_id='android_pixel'").fetchone()
            self.assertIsNotNone(dev_row)
            self.assertEqual(dev_row[0], 87)
            self.assertEqual(dev_row[1], "CLOUD_ONLINE")
            fm_row = conn.execute("SELECT duration_minutes, description, status FROM family_mode_sessions WHERE session_id='fm_and_1'").fetchone()
            self.assertIsNotNone(fm_row)
            self.assertEqual(fm_row[0], 60)
            self.assertEqual(fm_row[1], "Family walk")
            self.assertEqual(fm_row[2], "ACTIVE")

    def test_cloud_pair_code_and_auth_endpoints(self):
        cli = WindowsFirebaseSyncClient(
            self.db,
            project_id="strict-records-6d0ab",
            api_key="AIzaSyDummyFirebaseWebApiKey123456",
            workspace_id="ws_owner_1",
        )
        cli._save_state_kv("firebase_id_token", "tok_test_123")
        cli._save_state_kv("firebase_uid", "uid_pc_1")
        written = {}

        def fake_req(method, path, payload=None, timeout=12.0):
            written[path] = payload
            return {"name": path}

        with patch.object(cli, "_firestore_request", side_effect=fake_req):
            pair = cli.create_cloud_pair_code(ttl_minutes=15)
            self.assertTrue(pair["success"])
            self.assertEqual(len(pair["code"]), 6)
            self.assertIn(f"/pair_codes/{pair['code']}", written)
            self.assertEqual(written[f"/pair_codes/{pair['code']}"]["fields"]["role"]["stringValue"], "device")
            self.assertTrue(cli.register_member_uid("uid_android_1", "Galaxy S24"))
            member_fields = written["/workspaces/ws_owner_1/members/uid_android_1"]["fields"]
            self.assertEqual(member_fields["role"]["stringValue"], "device")
            self.assertEqual(member_fields["member_uid"]["stringValue"], "uid_android_1")


if __name__ == "__main__":
    unittest.main()
