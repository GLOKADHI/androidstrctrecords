"""
Tests for Family Mode REST API endpoints.
"""

import json
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo
import pytest

from core.database import StrictRecordsDB
from core.family_mode_api import dispatch
from core.family_mode_schedule import dt_to_iso

IST = ZoneInfo("Asia/Kolkata")


class FakeHttpHandler:
    def __init__(self, db, body=None, headers=None):
        self.db = db
        self.headers = headers or {}
        self._body = body or {}
        self.response_code = 0
        self.response_headers = {}
        self.response_data = None

    def send_response(self, code):
        self.response_code = code

    def send_header(self, key, value):
        self.response_headers[key] = value

    def end_headers(self):
        pass

    @property
    def wfile(self):
        class WFile:
            def __init__(outer):
                outer.data = b""
            def write(outer, b):
                self.response_data = b
        return WFile()


@pytest.fixture
def api_db(tmp_path):
    db_file = tmp_path / "test_api.db"
    db = StrictRecordsDB(db_path=str(db_file))
    db.register_or_heartbeat_device(
        device_id="windows_lok_pc",
        device_name="Lok PC",
        platform="WINDOWS",
        sync_status="ONLINE",
    )
    return db


def test_api_immediate_activation_and_state(api_db):
    now = datetime(2026, 11, 13, 11, 0, 0, tzinfo=IST)

    # 1. Activate immediate session
    body = {
        "account_id": "user_lok",
        "duration_minutes": 45,
        "description": "Short Family Break",
        "pc_device_id": "windows_lok_pc",
    }
    handler = FakeHttpHandler(api_db, body=body)
    handled = dispatch(handler, "POST", "/api/family_mode/activate_immediate", {}, body)
    assert handled is True
    assert handler.response_code == 201
    resp = json.loads(handler.response_data.decode("utf-8"))
    assert resp["success"] is True
    session_id = resp["session"]["session_id"]
    assert resp["session"]["duration_minutes"] == 45
    assert resp["session"]["status"] == "ACTIVE"

    # 2. Query state
    handler_state = FakeHttpHandler(api_db)
    handled_state = dispatch(handler_state, "GET", "/api/family_mode/state", {"account_id": ["user_lok"]})
    assert handled_state is True
    assert handler_state.response_code == 200
    state_resp = json.loads(handler_state.response_data.decode("utf-8"))
    assert state_resp["has_active_session"] is True
    assert state_resp["active_session"]["session_id"] == session_id

    # 3. Send PC heartbeat
    heartbeat_body = {
        "account_id": "user_lok",
        "device_id": "windows_lok_pc",
        "device_type": "WINDOWS_PC",
        "idle_seconds": 60.0,
        "active_process": "explorer.exe",
        "window_title": "Pictures",
    }
    handler_hb = FakeHttpHandler(api_db, body=heartbeat_body)
    handled_hb = dispatch(handler_hb, "POST", "/api/family_mode/heartbeat", {}, heartbeat_body)
    assert handled_hb is True
    assert handler_hb.response_code == 200
    hb_resp = json.loads(handler_hb.response_data.decode("utf-8"))
    assert hb_resp["has_active_session"] is True

    # 4. Report PC activity interruption
    interrupt_body = {
        "session_id": session_id,
        "process_name": "chrome.exe",
        "window_title": "YouTube",
        "pid": 9876,
        "idle_seconds": 0.2,
        "pc_device_id": "windows_lok_pc",
        "pc_device_name": "Lok PC",
        "reason": "Mouse movement and keyboard interaction",
    }
    handler_int = FakeHttpHandler(api_db, body=interrupt_body)
    handled_int = dispatch(handler_int, "POST", "/api/family_mode/interrupt", {}, interrupt_body)
    assert handled_int is True
    assert handler_int.response_code == 200
    int_resp = json.loads(handler_int.response_data.decode("utf-8"))
    assert int_resp["interrupted"] is True
    assert int_resp["status"] == "INTERRUPTED_PC_ACTIVITY"

    # 5. Verify state after interruption
    handler_post_int = FakeHttpHandler(api_db)
    dispatch(handler_post_int, "GET", "/api/family_mode/state", {"account_id": ["user_lok"]})
    post_int_state = json.loads(handler_post_int.response_data.decode("utf-8"))
    assert post_int_state["has_active_session"] is False  # No longer active!
