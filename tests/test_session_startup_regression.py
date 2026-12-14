"""Real manager startup/persistence with isolated DB and mocked OS/device boundaries."""
import ast
import json
import sys
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

import pytest

from core.database import StrictRecordsDB
from core.models import StrictSessionState
from core.strict_session_lifecycle import StrictLifecycleController, StrictLifecycleState as L
from windows.strict_session_manager import StrictSessionManager


@pytest.fixture
def manager(tmp_path, monkeypatch):
    for name in ("_apply_registry_policies", "_restore_registry_policies", "_install_keyboard_hook",
                 "_uninstall_keyboard_hook", "_hide_taskbar", "_show_taskbar", "_start_supervisor",
                 "_sync_study_authority", "_trigger_android_session_activation"):
        monkeypatch.setattr(StrictSessionManager, name, Mock(return_value=True))
    for target in ("windows.strict_session_manager.StrictStudyHardware",
                   "windows.strict_session_manager.NetworkPolicyManager",
                   "windows.strict_session_manager.BrowserPolicyManager",
                   "windows.strict_notification_filter.StrictNotificationFilter",
                   "windows.strict_external_app_terminator.StrictExternalAppTerminator"):
        monkeypatch.setattr(target, Mock(return_value=Mock()))
    for target in ("windows.strict_ipad_camera_monitor.IPadCameraStreamMonitor.get_instance",
                   "windows.strict_ipad_screen_monitor.IPadScreenShareMonitor.get_instance",
                   "windows.strict_dual_camera_proctor.StrictDualCameraProctor.get_instance",
                   "windows.cloudflare_tunnel_manager.CloudflareTunnelManager.get_instance",
                   "windows.strict_violation_engine.get_strict_violation_engine"):
        monkeypatch.setattr(target, Mock(return_value=Mock()))
    monkeypatch.setattr("core.youtube_reward_cloud.client", lambda _: SimpleNamespace(configuration=lambda: None))
    bus = Mock()
    monkeypatch.setitem(sys.modules, "core.server", SimpleNamespace(EventBus=SimpleNamespace(get_instance=lambda: bus)))
    db = StrictRecordsDB(str(tmp_path / "fixture.db"))
    m = StrictSessionManager(db=db, data_dir=str(tmp_path))
    m.preparation = Mock()
    m.preparation.authorize_start.return_value = {"preparation_id": "fixture-preparation", "devices": {}}
    m._ios_camera_readiness = Mock(return_value={"ready": True, "screen_share_verified": True})
    m.get_android_prerequisite_status = Mock(return_value={"ready": True, "state": "ANDROID_READY_ACKNOWLEDGED"})
    m.app_terminator.run_external_browser_cleanup.return_value = {"passed": True}
    m.app_terminator.scan_prohibited_applications.return_value = {"prohibited_apps": []}
    m.study_hardware.start.return_value = {"success": True}
    m.study_hardware.view.return_value = {"monitoring_ok": True}
    m.notification_filter.start.return_value = {"active": True}
    m.network_policy_manager.apply_policy.return_value = True
    m.network_policy_manager.entertainment_domains = []
    m.run_precheck = Mock(return_value={"all_passed": True})
    m.evaluate_privilege = Mock(return_value={"allowed": False})
    m.embedded_focus = Mock()
    m.embedded_focus.open.return_value = {"success": True}
    m.study = Mock(mode="NORMAL", s=None)
    def begin(sid, *_args, **_kwargs):
        m.study.s = {"session_id": sid, "state": "PREPARING"}
    m.study.begin.side_effect = begin
    m.study.activate.side_effect = lambda: m.study.s.update(state="ACTIVE_FOCUS")
    m.study.abort.side_effect = lambda *_a, **_k: m.study.s.update(state="FAILED")
    m.test_bus = bus
    return m


def start(m):
    return m.start_session(monitoring_consent=True, preparation_id="fixture-preparation")


def test_start_stop_restart_and_persistence(manager):
    m = manager
    assert m.lifecycle_state is L.IDLE
    phases = []
    setter = m.set_lifecycle_state
    m.set_lifecycle_state = lambda state, *a, **k: (phases.append(state), setter(state, *a, **k))[1]
    result = start(m)
    assert result["success"]
    assert phases.index(L.SESSION_STARTING) < phases.index(L.SESSION_ACTIVE)
    assert m.lifecycle_state is L.SESSION_ACTIVE
    assert m.db.get_strict_session(m.session_id)["state"] == m.state.value
    assert json.loads(Path(m.state_file).read_text())["session_id"] == m.session_id
    m._trigger_android_session_activation.assert_called_once()
    first = m.session_id
    assert not start(m)["success"]
    assert m.session_id == first
    assert m.user_end_session()["success"]
    assert m.lifecycle_state is L.IDLE
    assert not Path(m.state_file).exists()
    assert any(call.args[0] == "STOP_STRICT_SESSION" for call in m.test_bus.publish.call_args_list)
    assert start(m)["success"]
    assert m.session_id != first
    assert m.user_end_session()["success"]


@pytest.mark.parametrize("stage", ["hardware", "network", "browser", "activation"])
def test_original_exception_unwinds_and_retry_succeeds(manager, stage):
    m = manager
    method = {"hardware": m.study_hardware.start, "network": m.network_policy_manager.apply_policy,
              "browser": m.embedded_focus.open, "activation": m.study.activate}[stage]
    method.side_effect = RuntimeError("fixture initialization error")
    result = start(m)
    assert not result["success"] and "fixture initialization error" in result["error"]
    assert m.lifecycle_state is L.SESSION_ERROR
    assert m.state is StrictSessionState.ERROR
    assert not m._session_start_in_progress
    m.study_hardware.stop.assert_called()
    method.side_effect = None
    if stage == "activation":
        method.side_effect = lambda: m.study.s.update(state="ACTIVE_FOCUS")
    assert start(m)["success"]
    assert m.user_end_session()["success"]


def test_reentrant_start_and_prerequisite_rejection(manager):
    m = manager
    nested = []
    m.study_hardware.start.side_effect = lambda **_: (nested.append(start(m)), {"success": True})[1]
    assert start(m)["success"]
    assert not nested[0]["success"]
    assert "already in progress" in nested[0]["error"]
    m.user_end_session()
    m.get_android_prerequisite_status.return_value = {"ready": False}
    m.study_hardware.start.reset_mock()
    assert not start(m)["success"]
    m.study_hardware.start.assert_not_called()
    assert m.lifecycle_state is not L.SESSION_STARTING


def test_reported_initialization_failure_does_not_stick_starting(manager):
    m = manager
    m.study_hardware.start.return_value = {"success": False, "error": "Camera disconnected"}
    result = start(m)
    assert result["error"] == "Camera disconnected"
    assert m.lifecycle_state is L.SESSION_ERROR
    assert m.session_id is None
    assert not Path(m.state_file).exists()
    m.study_hardware.start.return_value = {"success": True}
    assert start(m)["success"]
    m.user_end_session()


def test_cleanup_failure_preserves_original_error_and_releases_other_controls(manager):
    m = manager
    m.study.activate.side_effect = RuntimeError("Original activation failure")
    m.notification_filter.restore.side_effect = RuntimeError("Secondary cleanup failure")
    result = start(m)
    assert "Original activation failure" in result["error"]
    assert "Secondary cleanup failure" not in result["error"]
    assert m.lifecycle_state is L.SESSION_ERROR
    assert m.session_id is None
    assert not Path(m.state_file).exists()
    m.network_policy_manager.restore_network.assert_called()
    m.embedded_focus.close.assert_called()
    m.app_terminator.stop_monitoring.assert_called()
    with m.db._connect() as conn:
        row = conn.execute("SELECT state,exit_reason FROM strict_sessions").fetchone()
    assert row["state"] == StrictSessionState.ERROR.value
    assert row["exit_reason"] == "Original activation failure"


def test_application_restart_recovers_unclosed_session_and_stays_idle_after_stop(manager):
    m = manager
    assert start(m)["success"]
    session_id = m.session_id
    fresh = StrictSessionManager(db=m.db, data_dir=str(Path(m.state_file).parent))
    assert fresh.last_recovery_report["recovery_needed"]
    assert fresh.lifecycle_state is L.IDLE
    assert fresh.session_id is None
    assert not Path(m.state_file).exists()
    assert m.db.get_strict_session(session_id)["crash_recovered"]
    m.user_end_session()
    again = StrictSessionManager(db=m.db, data_dir=str(Path(m.state_file).parent))
    assert not again.last_recovery_report["recovery_needed"]
    assert again.lifecycle_state is L.IDLE


def test_canonical_members_and_invalid_target():
    assert L.SESSION_STOPPING is L.SESSION_ENDING
    assert L.SESSION_STOPPED is L.SESSION_COMPLETED
    assert L.SESSION_ERROR is L.SESSION_FAILED
    assert L.SESSION_STARTING.is_pre_session
    assert not L.SESSION_STARTING.allows_camera_watchdog
    controller = StrictLifecycleController()
    with pytest.raises(ValueError):
        controller.transition_to("SESSION_ACTIVE")
    assert controller.state is L.IDLE
    # Catch missing enum names in every current source caller before packaging.
    root = Path(__file__).resolve().parents[1]
    for folder in ("core", "windows"):
        for p in (root / folder).glob("*.py"):
            for node in ast.walk(ast.parse(p.read_text(encoding="utf-8-sig"))):
                if isinstance(node, ast.Attribute) and isinstance(node.value, ast.Name) and node.value.id == "StrictLifecycleState":
                    assert hasattr(L, node.attr), (p, node.attr)


def test_ios_media_outage_does_not_override_active_windows_monitoring(manager):
    m = manager
    assert start(m)['success']
    m._ios_camera_readiness.return_value = dict(camera={}, ready=False, within_grace=False)
    m.notification_filter.status.return_value = dict(active=True)
    live = m._live_study_hardware()
    assert live['monitoring_ok'] is True
    assert live['ios_monitoring_degraded'] is True
    assert m.lifecycle_state is L.SESSION_ACTIVE
    assert m.session_id
    m.user_end_session()
