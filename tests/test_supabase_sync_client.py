import os
import tempfile
import unittest
from unittest.mock import patch

from core.database import StrictRecordsDB
from core.supabase_sync_client import WindowsSupabaseSyncClient, ist_today


class SupabaseSyncClientTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmp.name, "test.db")
        self.db = StrictRecordsDB(db_path=self.db_path)

    def tearDown(self):
        self.tmp.cleanup()

    def test_ist_today_format_and_unconfigured_client(self):
        today = ist_today()
        self.assertRegex(today, r"^\d{4}-\d{2}-\d{2}$")
        cli = WindowsSupabaseSyncClient(self.db, url="", anon_key="", access_token="")
        self.assertFalse(cli.is_configured())
        res = cli.sync_once()
        self.assertFalse(res["success"])
        self.assertFalse(res["configured"])

    def test_push_notes_and_pull_delta(self):
        self.db.save_session_note({
            "note_id": "note_sync_1",
            "user_id": "user_lok",
            "session_id": "sess_sync_1",
            "device_id": "windows_pc",
            "subject": "Algorithms",
            "title": "DP Notes",
            "content_md": "## Recurrence\ndp[i] = min(dp[i-1])",
            "hourly_slot_id": "slot_10:00-11:00",
        })
        cli = WindowsSupabaseSyncClient(
            self.db,
            url="https://example.supabase.co",
            anon_key="anon-key",
            access_token="user-jwt",
        )
        self.assertTrue(cli.is_configured())

        calls = []

        def fake_req(method, path, payload=None, extra_headers=None, timeout=12.0):
            calls.append((method, path))
            if path.endswith("sync_pull_changes"):
                return {"latest_version": 42, "changes": {"user_settings": []}}
            return {}

        with patch.object(cli, "_request_json", side_effect=fake_req):
            res = cli.sync_once()

        self.assertTrue(res["success"])
        self.assertEqual(res["notes_pushed"], 1)
        self.assertEqual(res["latest_version"], 42)
        self.assertEqual(cli.get_status()["last_pulled_version"], 42)


if __name__ == "__main__":
    unittest.main()
