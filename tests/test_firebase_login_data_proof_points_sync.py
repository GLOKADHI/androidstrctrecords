import http.server
import json
import os
import tempfile
import threading
import unittest
from unittest.mock import patch

from core.database import StrictRecordsDB, read_system_config
from core.firebase_sync_client import (
    WindowsFirebaseSyncClient,
    ist_today,
    to_firestore_fields,
)
from core.server import StrictRecordsRequestHandler


class FirebaseFullSyncTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmp.name, "test_full_sync.db")
        self.db = StrictRecordsDB(db_path=self.db_path)

    def tearDown(self):
        self.tmp.cleanup()

    def test_push_proofs_places_points_and_profile_meta(self):
        today = ist_today()
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO proof_reviews (
                    review_id, evidence_id, user_id, task_code, date, hour_slot, status,
                    submitted_at, reviewed_at, reviewed_by, decision, reason_note, points_awarded, signals_json
                ) VALUES (?, ?, 'user_lok', 'HOURLY', ?, '10:00-11:00', 'APPROVED',
                          '2026-12-09T10:15:00Z', '2026-12-09T10:16:00Z', 'Taufa_AI', 'APPROVED',
                          'Clean desk', 2, '{"submission_id":"sub_win_1"}')
                """,
                ("rev_ev_win_1", "ev_win_1", today),
            )
            conn.execute(
                """
                INSERT INTO verified_places (
                    place_id, account_id, place_name, category, latitude, longitude,
                    geofence_radius_meters, gps_accuracy_meters, confirmed_at,
                    last_verified_at, user_id, device_id, is_active, created_at, updated_at
                ) VALUES ('place_sathyabama', 'user_lok', 'Sathyabama', 'COLLEGE', 12.87, 80.22,
                          350.0, 12.0, '2026-12-09T09:00:00Z', '2026-12-09T09:00:00Z',
                          'user_lok', 'windows_pc', 1, '2026-12-09T09:00:00Z', '2026-12-09T09:00:00Z')
                """
            )
            conn.execute(
                """
                INSERT INTO score_events (
                    event_id, date, is_dev_mode, timestamp, event_type, device_id,
                    description, points, rule_version, audit_json, hidden_by_reset_gen
                ) VALUES
                    ('ev_active_1', ?, 0, '2026-12-09T10:16:00Z', 'PROOF_APPROVED', 'windows_pc', 'Active', 2, 1, '{}', 0),
                    ('ev_hidden_old', ?, 0, '2026-12-09T07:00:00Z', 'PROOF_APPROVED', 'windows_pc', 'Hidden', 5, 1, '{}', 2)
                """,
                (today, today),
            )
            conn.commit()

        cli = WindowsFirebaseSyncClient(
            self.db,
            project_id="strict-records-6d0ab",
            api_key="AIzaSyDummyFirebaseWebApiKey123456",
            workspace_id="user_lok",
        )
        patched = {}

        def fake_req(method, path, payload=None, timeout=12.0):
            if method == "PATCH":
                patched[path] = payload
                return {"name": path}
            if ":runQuery" in path:
                return []
            return {}

        with patch.object(cli, "_firestore_request", side_effect=fake_req):
            res = cli.sync_once()

        self.assertTrue(res["success"])
        self.assertEqual(res["points_pushed"], 1)
        self.assertGreaterEqual(res["evidence_pushed"], 1)
        self.assertGreaterEqual(res["places_pushed"], 1)
        self.assertTrue(any("/points_transactions/ev_active_1" in k for k in patched))
        self.assertFalse(any("/points_transactions/ev_hidden_old" in k for k in patched))
        self.assertTrue(any("/evidence/sub_win_1" in k for k in patched))
        self.assertTrue(any("/verified_places/place_sathyabama" in k for k in patched))
        self.assertTrue(any("/meta/profile" in k for k in patched))

    def test_pull_reset_generation_hides_old_and_rejects_stale_points_and_applies_proof(self):
        today = ist_today()
        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT INTO score_events (
                    event_id, date, is_dev_mode, timestamp, event_type, device_id,
                    description, points, rule_version, audit_json
                ) VALUES ('ev_before_reset', ?, 0, '2026-12-09T08:00:00Z', 'STUDY', 'windows_pc', 'Old', 10, 1, '{}')
                """,
                (today,),
            )
            conn.execute(
                """
                INSERT INTO hydration_hourly_slots (
                    slot_id, account_id, date, hour, time_label, window_start, window_end,
                    status, points_awarded, created_at, updated_at
                ) VALUES ('hyd_slot_10', 'user_lok', ?, 10, '10:00', '10:00', '10:59',
                          'OPEN', 0, '2026-12-09T10:00:00Z', '2026-12-09T10:00:00Z')
                """,
                (today,),
            )
            conn.commit()

        cli = WindowsFirebaseSyncClient(
            self.db,
            project_id="strict-records-6d0ab",
            api_key="AIzaSyDummyFirebaseWebApiKey123456",
            workspace_id="user_lok",
        )

        def fake_req(method, path, payload=None, timeout=12.0):
            if method == "GET" and path.endswith("/meta/profile"):
                return {
                    "name": "projects/p/databases/(default)/documents/workspaces/user_lok/meta/profile",
                    "fields": to_firestore_fields({
                        "confirmed_score": 1,
                        "ledger_generation": 4,
                        "last_reset_reason": "Admin reset from APK",
                    }),
                }
            if method == "PATCH":
                return {"name": path}
            if ":runQuery" in path:
                q = json.dumps(payload)
                if "points_transactions" in q:
                    return [
                        {
                            "document": {
                                "name": "projects/p/databases/(default)/documents/workspaces/user_lok/points_transactions/ev_stale_gen2",
                                "fields": to_firestore_fields({
                                    "event_id": "ev_stale_gen2",
                                    "tx_date": today,
                                    "event_type": "PROOF_APPROVED",
                                    "description": "Stale offline device score",
                                    "points": 25,
                                    "ledger_generation": 2,
                                    "server_version_ms": 5001,
                                }),
                            }
                        },
                        {
                            "document": {
                                "name": "projects/p/databases/(default)/documents/workspaces/user_lok/points_transactions/ev_fresh_gen4",
                                "fields": to_firestore_fields({
                                    "event_id": "ev_fresh_gen4",
                                    "tx_date": today,
                                    "event_type": "HOURLY_WATER_INTAKE",
                                    "description": "Fresh post-reset hydration",
                                    "points": 1,
                                    "ledger_generation": 4,
                                    "server_version_ms": 5002,
                                }),
                            }
                        },
                    ]
                if "evidence" in q:
                    return [{
                        "document": {
                            "name": "projects/p/databases/(default)/documents/workspaces/user_lok/evidence/sub_and_hyd_10",
                            "fields": to_firestore_fields({
                                "evidence_id": "sub_and_hyd_10",
                                "submission_id": "sub_and_hyd_10",
                                "slot_id": "hyd_slot_10",
                                "date": today,
                                "task_code": "HYDRATION",
                                "validation_status": "APPROVED",
                                "points_awarded": 1,
                                "storage_path": "evidence/user_lok/2026-12-09/sub_and_hyd_10.jpg",
                                "server_version_ms": 5000,
                            }),
                        }
                    }]
                if "health_domain_records" in q:
                    return [{
                        "document": {
                            "name": "projects/p/databases/(default)/documents/workspaces/user_lok/health_domain_records/verified_place_home1",
                            "fields": to_firestore_fields({
                                "record_type": "verified_place",
                                "place_id": "home1",
                                "place_name": "Home",
                                "category": "HOME",
                                "latitude": 13.0,
                                "longitude": 80.2,
                                "source_device_id": "android_a55",
                                "server_version_ms": 5003,
                            }),
                        }
                    }]
                return []
            return {}

        with patch.object(cli, "_firestore_request", side_effect=fake_req):
            res = cli.pull_delta_changes()

        self.assertTrue(res["success"])
        with self.db._connect() as conn:
            self.assertEqual(read_system_config(conn, "ledger_generation:user_lok:0"), "4")
            old_row = conn.execute("SELECT hidden_by_reset_gen FROM score_events WHERE event_id='ev_before_reset'").fetchone()
            self.assertEqual(old_row[0], 4)
            stale_row = conn.execute("SELECT 1 FROM score_events WHERE event_id='ev_stale_gen2'").fetchone()
            self.assertIsNone(stale_row)
            fresh_row = conn.execute("SELECT points FROM score_events WHERE event_id='ev_fresh_gen4'").fetchone()
            self.assertIsNotNone(fresh_row)
            self.assertEqual(fresh_row[0], 1)

            pr = conn.execute("SELECT status, points_awarded, signals_json FROM proof_reviews WHERE evidence_id='sub_and_hyd_10'").fetchone()
            self.assertEqual(pr[0], "APPROVED")
            self.assertEqual(pr[1], 1)
            self.assertIn("evidence/user_lok/2026-12-09/sub_and_hyd_10.jpg", pr[2])

            slot = conn.execute("SELECT status, points_awarded FROM hydration_hourly_slots WHERE slot_id='hyd_slot_10'").fetchone()
            self.assertEqual(slot[0], "ACCEPTED")
            self.assertEqual(slot[1], 1)

            pl = conn.execute("SELECT place_name, category FROM verified_places WHERE place_id='home1'").fetchone()
            self.assertEqual(pl[0], "Home")
            self.assertEqual(pl[1], "HOME")

    def test_exe_ui_and_password_reset_endpoint(self):
        from core.ui_dashboard import DASHBOARD_HTML
        self.assertIn("firebaseResetPasswordPC", DASHBOARD_HTML)
        self.assertIn("refreshAfterFirebaseCloudSync", DASHBOARD_HTML)

        cli = WindowsFirebaseSyncClient(
            self.db,
            project_id="strict-records-6d0ab",
            api_key="AIzaSyDummyFirebaseWebApiKey123456",
            workspace_id="user_lok",
        )

        class _Handler(StrictRecordsRequestHandler):
            firebase_sync_client = cli
            supabase_sync_client = cli
            db = self.db

            def log_message(self, format, *args):
                return

        srv = http.server.HTTPServer(("127.0.0.1", 0), _Handler)
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            import urllib.request
            base = f"http://127.0.0.1:{srv.server_port}"
            with patch.object(cli, "send_password_reset", return_value={"success": True, "email": "user@example.com"}) as mock_rst:
                req = urllib.request.Request(
                    f"{base}/api/sync/firebase/send_password_reset",
                    data=json.dumps({"email": "user@example.com"}).encode("utf-8"),
                    headers={"Content-Type": "application/json"},
                    method="POST",
                )
                with urllib.request.urlopen(req, timeout=5) as resp:
                    res = json.loads(resp.read().decode("utf-8"))
                self.assertTrue(res["success"])
                self.assertEqual(res["email"], "user@example.com")
                mock_rst.assert_called_once_with("user@example.com")
        finally:
            srv.shutdown()
            srv.server_close()


if __name__ == "__main__":
    unittest.main()
