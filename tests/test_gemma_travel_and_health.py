import os
import tempfile
import unittest
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from core.database import StrictRecordsDB
from core.gemini_assistant_engine import classify_intent, evaluate_intent, execute_action
from core.gemma_privilege_ops import (
    get_privilege_config,
    get_schedule_overview,
    mark_hourly_slot_as_travel,
    retrieve_points_and_coins,
)
from core.gemma_tools import execute_tool, list_tool_schemas
from core.service_health_matrix import collect_health_matrix

IST = ZoneInfo("Asia/Kolkata")


class _StubRestrictionMgr:
    def get_all_states(self):
        return {}


class TestGemmaTravelAndHealth(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.db = StrictRecordsDB(os.path.join(self._tmp.name, "test_strictrecords.db"))
        self.mgr = _StubRestrictionMgr()
        self.now = datetime.now(IST)
        self.today = self.now.strftime("%Y-%m-%d")
        self.tomorrow = (self.now + timedelta(days=1)).strftime("%Y-%m-%d")

        # Seed a modifiable future/current hourly slot and a past missed hourly slot
        cur_hr = self.now.hour
        nxt_hr = (cur_hr + 1) % 24
        st_cur = f"{self.today}T{cur_hr:02d}:00:00+05:30"
        en_cur = (datetime.fromisoformat(st_cur) + timedelta(hours=1)).isoformat()
        self.cur_activity_id = f"hourly_{self.today}_user_lok_{cur_hr:02d}"

        past_hr = max(0, cur_hr - 2)
        st_past = f"{self.today}T{past_hr:02d}:00:00+05:30"
        en_past = (datetime.fromisoformat(st_past) + timedelta(hours=1)).isoformat()
        self.past_activity_id = f"hourly_{self.today}_user_lok_{past_hr:02d}"

        with self.db._connect() as conn:
            conn.execute(
                """
                INSERT OR REPLACE INTO scheduled_activities (
                    activity_id, account_id, type, title, date, scheduled_time,
                    window_start, window_end, window_duration_minutes, notification_time,
                    status, points, penalty_points, proof_requirements, validation_rule,
                    is_enabled, required_by_admin, schedule_id, schedule_version,
                    attendance_status, validation_status, details_json
                ) VALUES (?, 'user_lok', 'HOURLY', 'Discipline Check', ?, ?, ?, ?, 60, ?,
                          'SCHEDULED', 0, 0, 'REQUIRED', 'STANDARD', 1, 1, 'SCHED-TEST', 1,
                          'UPCOMING', 'NOT_SUBMITTED', '{}')
                """,
                (self.cur_activity_id, self.today, st_cur, st_cur, en_cur, st_cur),
            )
            if past_hr < cur_hr:
                conn.execute(
                    """
                    INSERT OR REPLACE INTO scheduled_activities (
                        activity_id, account_id, type, title, date, scheduled_time,
                        window_start, window_end, window_duration_minutes, notification_time,
                        status, points, penalty_points, proof_requirements, validation_rule,
                        is_enabled, required_by_admin, schedule_id, schedule_version,
                        attendance_status, validation_status, details_json
                    ) VALUES (?, 'user_lok', 'HOURLY', 'Morning Check', ?, ?, ?, ?, 60, ?,
                              'MISSED', 0, -5, 'REQUIRED', 'STANDARD', 1, 1, 'SCHED-TEST', 1,
                              'MISSED', 'NOT_SUBMITTED', '{}')
                    """,
                    (self.past_activity_id, self.today, st_past, st_past, en_past, st_past),
                )
            conn.commit()

    def tearDown(self):
        self._tmp.cleanup()

    def test_collect_health_matrix_no_name_error_when_cloud_offline(self):
        health = collect_health_matrix(self.db, self.mgr)
        self.assertTrue(health["success"])
        self.assertTrue(health["authoritative_backend_ready"])
        self.assertFalse(health["windows_required_for_backend_actions"])
        self.assertTrue(health["components"]["shared_backend"]["online"])
        self.assertIn("synchronization", health["components"])
        self.assertIn("cloud_configured", health["components"]["synchronization"])

    def test_privilege_defaults_include_travel_and_schedule(self):
        cfg = get_privilege_config(self.db, account_id="user_lok")
        self.assertTrue(cfg["privileges"]["TRAVEL_SLOT_CHANGE"])
        self.assertTrue(cfg["privileges"]["SCHEDULE_RETRIEVE"])
        names = {t["name"] for t in list_tool_schemas()}
        self.assertIn("mark_travel_slot", names)
        self.assertIn("get_schedule", names)

    def test_classify_travel_slot_vs_travel_booking(self):
        cls_slot = classify_intent("I am going for travel this hour can you mark it as travel slot")
        self.assertEqual(cls_slot["intent_category"], "TRAVEL_SLOT_CHANGE_REQUEST")
        cls_book = classify_intent("Book my train ticket for tomorrow Chennai to Bangalore")
        self.assertEqual(cls_book["intent_category"], "TRAVEL_BOOKING_REQUEST")
        cls_sched = classify_intent("Check today's schedule and tomorrow's schedule")
        self.assertEqual(cls_sched["intent_category"], "SCHEDULE_QUERY_REQUEST")

    def test_mark_travel_slot_updates_db_and_works_without_windows_sync(self):
        ev = evaluate_intent(
            self.db,
            self.mgr,
            {
                "message": "I am going for travel this hour can you mark it as travel slot",
                "user_id": "u_test",
                "account_id": "user_lok",
            },
        )
        self.assertTrue(ev["success"])
        self.assertEqual(ev["intent_category"], "TRAVEL_SLOT_CHANGE_REQUEST")
        self.assertEqual(ev["approval_status"], "ACTIVATED")
        self.assertIsNotNone(ev.get("action_card"))
        self.assertEqual(ev["action_card"]["status_badge"], "Approved and Saved")

        with self.db._connect() as conn:
            row = conn.execute(
                "SELECT status, attendance_status, title FROM scheduled_activities WHERE activity_id = ?",
                (self.cur_activity_id,),
            ).fetchone()
        self.assertEqual(row["status"], "EXCUSED")
        self.assertEqual(row["attendance_status"], "EXCUSED")
        self.assertEqual(row["title"], "Travel (Excused)")

    def test_execute_tool_mark_travel_slot_and_get_schedule_tomorrow(self):
        res = execute_tool(
            self.db,
            self.mgr,
            "mark_travel_slot",
            {"date": "TOMORROW", "hour": 10, "reason": "Morning train commute"},
            account_id="user_lok",
        )
        self.assertTrue(res["success"])
        self.assertEqual(res["approval_status"], "ACTIVATED")
        self.assertEqual(res["date"], self.tomorrow)

        sched = execute_tool(
            self.db,
            self.mgr,
            "get_schedule",
            {"date": "TOMORROW", "proposed_start": "10:15", "proposed_end": "10:45"},
            account_id="user_lok",
        )
        self.assertTrue(sched["success"])
        self.assertTrue(sched["has_conflicts"])
        self.assertEqual(sched["schedules"][self.tomorrow][0]["title"], "Travel (Excused)")

    def test_past_or_missed_slot_blocked_by_policy(self):
        if self.now.hour >= 2:
            past_hr = self.now.hour - 2
            res = mark_hourly_slot_as_travel(
                self.db,
                {"date": self.today, "hour": past_hr, "message": f"Mark {past_hr:02d}:00 as travel slot"},
                account_id="user_lok",
            )
            self.assertFalse(res["success"])
            self.assertEqual(res["approval_status"], "DENIED")

    def test_execute_action_supports_travel_slot_change_idempotently(self):
        res1 = execute_action(
            self.db,
            self.mgr,
            {
                "confirmed": True,
                "request_id": "req_trv_1",
                "action_type": "TRAVEL_SLOT_CHANGE",
                "idempotency_key": "idem_trv_1",
                "action_payload": {"date": self.tomorrow, "hour": 14, "reason": "Client visit"},
            },
        )
        self.assertTrue(res1["success"])
        res2 = execute_action(
            self.db,
            self.mgr,
            {
                "confirmed": True,
                "request_id": "req_trv_1",
                "action_type": "TRAVEL_SLOT_CHANGE",
                "idempotency_key": "idem_trv_1",
                "action_payload": {"date": self.tomorrow, "hour": 14, "reason": "Client visit"},
            },
        )
        self.assertTrue(res2.get("idempotent_replay"))

    def test_retrieve_points_and_coins(self):
        bal = retrieve_points_and_coins(self.db, self.mgr, account_id="user_lok")
        self.assertIn("lifetime_coins_available", bal)
        self.assertIn("earned_today", bal)

    def test_http_dispatch_health_tools_and_travel_slot_route(self):
        import io
        import json
        from core.gemini_help_api import dispatch as api_dispatch

        class _FakeHTTP:
            def __init__(self, db, rm, body=None):
                self.db = db
                self.restriction_mgr = rm
                raw = json.dumps(body or {}).encode("utf-8")
                self.headers = {"Content-Length": str(len(raw))}
                self.rfile = io.BytesIO(raw)
                self.status = None
                self.body = None

            def _send_json(self, obj, status=200):
                self.status = status
                self.body = obj

        h1 = _FakeHTTP(self.db, self.mgr)
        self.assertTrue(api_dispatch(h1, "GET", "/api/gemini-help/health"))
        self.assertEqual(h1.status, 200)
        self.assertTrue(h1.body["success"])
        self.assertFalse(h1.body["windows_required_for_backend_actions"])

        h2 = _FakeHTTP(
            self.db,
            self.mgr,
            {
                "tool": "mark_travel_slot",
                "arguments": {"date": self.tomorrow, "hour": 11, "reason": "Bus commute"},
                "account_id": "user_lok",
            },
        )
        self.assertTrue(api_dispatch(h2, "POST", "/api/gemini-help/tools/execute"))
        self.assertEqual(h2.status, 200)
        self.assertEqual(h2.body["approval_status"], "ACTIVATED")
        self.assertEqual(h2.body["date"], self.tomorrow)


if __name__ == "__main__":
    unittest.main()
