"""Regression tests for Cloudflare Quick Tunnel link generation and optional iOS mode."""
import io
import json
from types import SimpleNamespace
from unittest.mock import Mock

import pytest

from core.database import StrictRecordsDB
from core.models import StrictSessionState
from core.proctoring_portal_api import ProctoringPortalManager, dispatch_proctor_api
from windows.cloudflare_tunnel_manager import (
    CLOUDFLARE_TRY_URL_REGEX,
    CloudflareTunnelManager,
    is_valid_trycloudflare_origin,
)
from windows.strict_demo_workflow import DemoStudyWorkflow
from windows.strict_prerequisite_engine import PrerequisiteCategory, PrerequisiteState, StrictPrerequisiteEngine
from windows.strict_session_manager import StrictSessionManager
from windows.strict_session_preparation import StrictSessionPreparation


@pytest.mark.parametrize(
    "url,expected",
    [
        ("https://rapidly-camel-thank-licenses.trycloudflare.com", True),
        ("https://api-helper-tunnel.trycloudflare.com", True),
        ("https://api.trycloudflare.com", False),
        ("https://www.trycloudflare.com", False),
        ("https://dash.trycloudflare.com", False),
        ("http://rapidly-camel-thank-licenses.trycloudflare.com", False),
        ("https://a.b.trycloudflare.com", False),
        ("", False),
    ],
)
def test_trycloudflare_url_validator_rejects_control_plane(url, expected):
    assert is_valid_trycloudflare_origin(url) is expected
    regex_hit = CLOUDFLARE_TRY_URL_REGEX.search(url)
    if not expected and url.startswith("https://") and url.count(".") == 2:
        assert regex_hit is None


def test_cloudflare_stderr_reader_skips_api_url_and_picks_tunnel_url(monkeypatch):
    CloudflareTunnelManager._instance = None
    mgr = CloudflareTunnelManager(db=None, local_port=9443)
    mgr._origin_ready_event = __import__("threading").Event()
    monkeypatch.setattr(mgr, "_probe_public_https", lambda: True)

    fake_stderr = io.StringIO(
        "INF Requesting new quick Tunnel on https://api.trycloudflare.com...\n"
        "2026-12-10T11:00:00Z INF +--------------------------------------------------------------------------------------------+\n"
        "2026-12-10T11:00:00Z INF |  https://green-river-test-box.trycloudflare.com                                            |\n"
    )
    fake_proc = SimpleNamespace(stderr=fake_stderr)
    mgr._read_process_stderr(fake_proc)

    assert mgr.public_origin == "https://green-river-test-box.trycloudflare.com"
    assert mgr._origin_ready_event.is_set()
    CloudflareTunnelManager._instance = None


def test_ensure_public_origin_scrubs_api_url_and_waits(monkeypatch):
    CloudflareTunnelManager._instance = None
    mgr = CloudflareTunnelManager(db=None, local_port=9443)
    mgr._mode = "QUICK"
    mgr._public_origin = "https://api.trycloudflare.com"

    def fake_start():
        mgr._process = SimpleNamespace(poll=lambda: None)
        mgr._public_origin = "https://blue-lake-wind.trycloudflare.com"
        return True

    monkeypatch.setattr("windows.cloudflare_tunnel_manager.find_cloudflared_binary", lambda: "cloudflared.exe")
    monkeypatch.setattr(mgr, "start_tunnel", fake_start)

    resolved = mgr.ensure_public_origin(timeout_sec=2.0)
    assert resolved == "https://blue-lake-wind.trycloudflare.com"
    CloudflareTunnelManager._instance = None


def test_strict_preparation_invite_uses_cloudflare_origin_for_ios_and_android(tmp_path, monkeypatch):
    from core.server import StrictRecordsRequestHandler

    db = StrictRecordsDB(str(tmp_path / "invite.db"))
    prep = StrictSessionPreparation(db, lambda _refresh=False: {"ready": True})
    mgr = SimpleNamespace(
        db=db,
        preparation=prep,
        ios_camera_gateway=SimpleNamespace(ready=False, origin="", error="Warming up", verification_details={}),
        ios_camera_configuration_error="",
        ensure_cloudflare_camera_gateway=Mock(),
    )
    cf_mgr = SimpleNamespace(
        mode="QUICK",
        public_origin="https://blue-lake-wind.trycloudflare.com",
        ensure_public_origin=lambda timeout_sec=10.0: "https://blue-lake-wind.trycloudflare.com",
    )
    monkeypatch.setattr(CloudflareTunnelManager, "get_instance", classmethod(lambda cls, db=None, local_port=9443: cf_mgr))

    sent = []
    handler = object.__new__(StrictRecordsRequestHandler)
    handler.db = db
    handler.strict_session_manager = mgr
    handler.server = SimpleNamespace(server_port=8765)
    handler.headers = {"Origin": "http://127.0.0.1:8765"}
    handler._strict_study_local_action = lambda: True
    handler._send_json = lambda payload, status=200: sent.append((status, payload))

    for role in ("IOS", "ANDROID"):
        handler._strict_preparation_action("invite", {"role": role})
        status_code, res = sent[-1]
        assert status_code == 200
        assert res["success"] is True
        inv = res["invitation"]
        assert inv["url"].startswith("https://blue-lake-wind.trycloudflare.com/strict-session/companion?")
        if role == "IOS":
            assert inv["https_verified"] is True


def test_proctor_portal_create_uses_cloudflare_origin(monkeypatch):
    ProctoringPortalManager._instance = None
    cf_mgr = SimpleNamespace(
        mode="QUICK",
        public_origin="https://blue-lake-wind.trycloudflare.com",
        ensure_public_origin=lambda timeout_sec=8.0: "https://blue-lake-wind.trycloudflare.com",
    )
    monkeypatch.setattr(CloudflareTunnelManager, "get_instance", classmethod(lambda cls, db=None, local_port=9443: cf_mgr))

    sent = []
    handler = SimpleNamespace(
        headers={"Host": "localhost:8765", "Content-Length": "2"},
        rfile=io.BytesIO(b"{}"),
        _send_json=lambda payload, status=200: sent.append((status, payload)),
    )
    assert dispatch_proctor_api(handler, "POST", "/api/proctor/session/create", {}) is True
    assert sent[0][0] == 200
    assert sent[0][1]["pairing_url"].startswith("https://blue-lake-wind.trycloudflare.com/proctor/join?token=")
    ProctoringPortalManager._instance = None


def test_ios_is_optional_by_default_across_preparation_and_engine(tmp_path, monkeypatch):
    monkeypatch.delenv("STRICTRECORDS_IOS_REQUIRED", raising=False)
    db = StrictRecordsDB(str(tmp_path / "opt.db"))
    prep = StrictSessionPreparation(
        db,
        lambda _refresh=False: {"ready": True, "mode": "DEMO", "internet": True, "secure_browser": True, "allowlist_configured": True},
        camera_observer=lambda *_: {"ready": False, "front_camera_verified": False, "screen_share_verified": False},
        android_observer=lambda *_, **__: {"ready": True, "state": "ANDROID_READY_ACKNOWLEDGED", "status": "Connected"},
    )
    pid = prep.current("user_lok")["preparation_id"]
    prep.host_report("user_lok", pid, {"camera": True, "camera_native_id": "a" * 64, "visible": True, "secure_context": True, "online": True})

    state = prep.state("user_lok")
    assert state["ready"] is True
    assert state["devices"]["IOS"]["optional"] is True
    assert state["devices"]["IOS"]["required"] is False
    assert state["devices"]["IOS"]["camera_required"] is False
    assert state["final_gate"]["IOS_OPTIONAL"] is True
    assert state["final_gate"]["all_prerequisites_passed"] is True
    assert prep.authorize_start("user_lok", pid)["ready"] is True

    engine = StrictPrerequisiteEngine(db=db)
    assert engine.ios_required is False
    for cid in ("ios_invitation", "ios_session_sync", "ios_camera", "ios_screen_share"):
        assert engine.checks[cid].category == PrerequisiteCategory.OPTIONAL
    engine.check_ios(prep, pid)
    assert engine.checks["ios_session_sync"].state == PrerequisiteState.NOT_REQUIRED
    for c in engine.checks.values():
        if c.category == PrerequisiteCategory.MANDATORY:
            c.set_result(PrerequisiteState.PASSED, "Verified")
    readiness = engine.evaluate_readiness()
    assert readiness["ready"] is True
    assert readiness["device_statuses"]["IOS"] == "OPTIONAL"


def test_demo_and_strict_manager_start_without_ios(tmp_path, monkeypatch):
    monkeypatch.delenv("STRICTRECORDS_IOS_REQUIRED", raising=False)
    db = StrictRecordsDB(str(tmp_path / "demo.db"))
    demo = DemoStudyWorkflow(db)
    demo.begin("demo-1", "user_lok", None, activate=False)
    demo.activate()
    assert demo.view()["state"] == "ACTIVE_FOCUS"

    for name in (
        "_apply_registry_policies",
        "_restore_registry_policies",
        "_install_keyboard_hook",
        "_uninstall_keyboard_hook",
        "_hide_taskbar",
        "_show_taskbar",
        "_start_supervisor",
        "_sync_study_authority",
        "_trigger_android_session_activation",
    ):
        monkeypatch.setattr(StrictSessionManager, name, Mock(return_value=True))
    mgr = StrictSessionManager(db=db, data_dir=str(tmp_path))
    mgr.study_hardware = SimpleNamespace(
        start=lambda **_: {"success": True},
        stop=Mock(),
        view=lambda: {"monitoring_ok": True},
        enable_session_integrity=Mock(),
    )
    mgr.notification_filter = SimpleNamespace(start=lambda: {"active": True}, status=lambda: {"active": True}, restore=Mock())
    mgr.network_policy_manager = SimpleNamespace(apply_policy=Mock(return_value=True), restore_network=Mock(), entertainment_domains=[])
    mgr.embedded_focus = SimpleNamespace(open=Mock(return_value={"success": True}), close=Mock(), update=Mock())
    app_term = Mock()
    app_term.run_external_browser_cleanup.return_value = {"passed": True}
    app_term.scan_prohibited_applications.return_value = {"prohibited_apps": []}
    mgr.app_terminator = app_term
    mgr.get_android_prerequisite_status = Mock(return_value={"ready": True, "state": "ANDROID_READY_ACKNOWLEDGED"})
    mgr.run_precheck = Mock(return_value={"all_passed": True})
    mgr.evaluate_privilege = Mock(return_value={"allowed": False})
    mgr.study = SimpleNamespace(mode="DEMO", s=None, begin=lambda *_a, **_k: None, activate=lambda: None, abort=lambda *_a, **_k: None, view=lambda: {"state": "ACTIVE_FOCUS"})

    prep = mgr.preparation
    prep.environment = lambda *_a, **_k: {"ready": True, "mode": "DEMO", "internet": True, "secure_browser": True, "allowlist_configured": True}
    pid = prep.current(mgr.user_id)["preparation_id"]
    prep.host_report(mgr.user_id, pid, {"camera": True, "camera_native_id": "a" * 64, "visible": True, "secure_context": True, "online": True})
    # Explicitly confirm iOS is unjoined & unstreaming, yet start_session succeeds
    mgr.ios_camera_gateway = SimpleNamespace(ready=False, origin="", preview=lambda *_: {"status": {"streaming": False}})

    res = mgr.start_session(monitoring_consent=True, preparation_id=pid)
    assert res["success"] is True
    assert mgr.state != StrictSessionState.NORMAL
    mgr.user_end_session()
