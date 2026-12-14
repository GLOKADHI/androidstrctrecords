"""Outages and stale measurements are diagnostic facts, never invented user intent."""
import base64
from types import SimpleNamespace
from unittest.mock import Mock

import pytest

from windows.strict_ios_media_health import IOSMediaHealthManager as Health
from windows.strict_ios_media_health import SOURCE_FRONT_CAMERA as CAMERA, SOURCE_SCREEN_SHARE as SCREEN
from windows.strict_media_stability import MediaStabilityRecorder
from windows.strict_zip_state import runtime_payload


def frames(health, source, now):
    health.record_receiver_stats(source, rx_fps=8, rx_frames_count=40,
        decoded_fps=8, decoded_frames_count=40, processing_fps=7, processed_frames_count=35,
        last_rx_epoch=now, last_decoded_epoch=now, last_processed_epoch=now)


def test_stale_positive_rates_cannot_keep_a_green_badge(monkeypatch):
    monkeypatch.setattr('windows.strict_ios_media_health.time.time', lambda: 100)
    h = Health()
    frames(h, CAMERA, 100)
    assert h.classify_source(CAMERA, 100)[0].value == 'IOS_SHARING_ACTIVE_AND_RECEIVING'
    assert h.classify_source(CAMERA, 110)[0].value == 'IOS_STATUS_UNKNOWN'
    monkeypatch.setattr('windows.strict_ios_media_health.time.time', lambda: 110)
    assert h.get_source_diagnostics(CAMERA)['receiver_stats']['rx_fps'] == 0


def test_inactive_track_and_missing_heartbeat_do_not_prove_user_stop():
    h = Health()
    h.record_heartbeat(SCREEN, dict(heartbeat_seq=1, user_sharing_enabled=False,
        capture_session_status='inactive', video_track_ready_state='ended'))
    assert h.classify_source(SCREEN)[0].value == 'IOS_STATUS_UNKNOWN'
    h.record_explicit_stop(SCREEN, dict(reason='CAPTURE_ENDED', user_initiated=False))
    assert h.classify_source(SCREEN)[0].value != 'IOS_SHARING_STOPPED_BY_USER'
    h.record_explicit_stop(SCREEN, dict(reason='USER_STOPPED', user_initiated=True, event_id='explicit-click'))
    assert h.classify_source(SCREEN)[0].value == 'IOS_SHARING_STOPPED_BY_USER'


def test_heartbeat_replay_and_device_change_are_scoped(monkeypatch):
    h = Health()
    identity = dict(camera_id='registered-device', session_id='prep-scope')
    h.record_control(identity, dict(heartbeat_seq=3, connection_generation=2), 'WSS')
    with pytest.raises(ValueError):
        h.record_control(identity, dict(heartbeat_seq=2, connection_generation=2), 'HTTPS')
    frames(h, CAMERA, 100)
    h.record_control(dict(camera_id='other-device', session_id='other-scope'),
        dict(heartbeat_seq=1, connection_generation=1), 'WSS')
    assert h.get_source_diagnostics(CAMERA)['receiver_stats']['rx_frames_count'] == 0


def test_camera_and_screen_have_independent_outage_episodes(monkeypatch):
    now = [100.]
    monkeypatch.setattr('windows.strict_ios_media_health.time.time', lambda: now[0])
    h = Health()
    for source in (CAMERA, SCREEN): frames(h, source, now[0])
    h.get_source_diagnostics(SCREEN)
    now[0] = 110
    frames(h, CAMERA, now[0])
    for _ in range(5):
        assert h.get_source_diagnostics(SCREEN)['incident']['incident_count'] == 1
    assert h.get_source_diagnostics(CAMERA)['classification'] == 'IOS_SHARING_ACTIVE_AND_RECEIVING'
    frames(h, SCREEN, now[0])
    assert h.get_source_diagnostics(SCREEN)['classification'] == 'IOS_STATUS_UNKNOWN'
    now[0] += 3.1
    frames(h, SCREEN, now[0])
    h._receiver_stats[SCREEN].rx_frames_count = 44
    assert h.get_source_diagnostics(SCREEN)['classification'] == 'IOS_SHARING_ACTIVE_AND_RECEIVING'


def test_fresh_packets_without_decoder_are_classified_separately(monkeypatch):
    monkeypatch.setattr('windows.strict_ios_media_health.time.time', lambda: 100)
    h = Health()
    h.record_transport(SCREEN, dict(packetsReceived=25))
    assert h.classify_source(SCREEN, 100)[0].value == 'WINDOWS_RECEIVING_BUT_NOT_DECODING'


def test_screen_portrait_preview_keeps_dimensions_and_expires(monkeypatch):
    monkeypatch.setattr('windows.strict_zip_state.time.time', lambda: 100)
    jpeg = base64.b64encode(b'\xff\xd8real-test-fixture\xff\xd9').decode()
    hw = dict(ios_screen_share=dict(last_frame_epoch=99, preview_jpeg=jpeg, width=540, height=720))
    result = runtime_payload({}, hw)['ios_screen']
    assert result['jpeg'] and (result['width'], result['height']) == (540, 720)
    hw['ios_screen_share']['last_frame_epoch'] = 90
    assert runtime_payload({}, hw)['ios_screen']['jpeg'] is None
    assert runtime_payload({}, hw, offline=True)['ios_screen']['jpeg'] is None


def test_short_observation_cannot_pass_ten_or_thirty_minute_soak(tmp_path):
    r = MediaStabilityRecorder(tmp_path/'journal.jsonl')
    payload = dict(control=dict(state='CONNECTED'), expandable_diagnostics={s:dict(
        classification='IOS_SHARING_ACTIVE_AND_RECEIVING', receiver_stats={}) for s in (CAMERA, SCREEN)})
    for now in range(100, 200, 5): r.sample('session-1', True, payload, now)
    assert r.report()['ten_minute_reception'] == 'NOT_VERIFIED'
    r.sample('session-1', False, payload, 205)
    assert r.report()['continuous_verified_seconds'] == 0
    assert r.report()['thirty_minute_reception'] == 'NOT_VERIFIED'


def test_webview_renderer_child_is_owned_but_unrelated_browser_is_not(monkeypatch):
    import os, psutil
    from windows.strict_zip_frontend import ZipStrictFocus
    focus = ZipStrictFocus(Mock())
    monkeypatch.setattr(psutil, 'Process', lambda _: SimpleNamespace(
        name=lambda:'msedgewebview2.exe', parents=lambda:[SimpleNamespace(pid=os.getpid())]))
    assert focus.owns_foreground(900001)
    monkeypatch.setattr(psutil, 'Process', lambda _: SimpleNamespace(
        name=lambda:'msedgewebview2.exe', parents=lambda:[SimpleNamespace(pid=900002)]))
    assert not focus.owns_foreground(900001)


def test_single_audio_detection_does_not_issue_a_strike_but_confirmed_device_does():
    from windows.strict_headphone_detector import StrictHeadphoneDetector
    detector = StrictHeadphoneDetector()
    observation = dict(detection_known=True, prohibited_connected=True, detected_device='Fixture headphones', bluetooth_devices=[])
    detector._apply_observation(observation)
    assert detector.violations_count == 0
    detector._apply_observation(dict(observation, prohibited_connected=False))
    detector._apply_observation(observation)
    assert detector.violations_count == 0
    detector._apply_observation(observation)
    assert detector.violations_count == 1
    detector._apply_observation(observation)
    assert detector.violations_count == 1


def test_predemo_cannot_reuse_old_passes_or_fabricate_recovery():
    from windows.strict_predemo_verifier import IOSPreDemoVerifier
    Health.reset_instance()
    verifier = IOSPreDemoVerifier()
    for result in verifier._test_results.values():
        result.update(passed=True, status='PASS')
    report = verifier.get_predemo_report()
    assert not report['all_passed'] and len(report['checklist']) == 8
    assert not report['initial_verification']
    assert report['checklist']['AUTOMATIC_RECOVERY']['status'] == 'NOT_VERIFIED'
    for result in report['checklist'].values():
        assert result['name'] and result['timestamp'] and result['message'] and result['status']


def test_stop_diagnostics_never_retain_bearer_credentials():
    h = Health()
    h.record_explicit_stop(SCREEN, dict(reason='USER_STOPPED', user_initiated=True,
        event_id='one-stop', credential='private-bearer'))
    assert 'credential' not in h.get_source_diagnostics(SCREEN)['explicit_stop']
