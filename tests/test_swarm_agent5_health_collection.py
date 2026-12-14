"""Swarm Agent 5 tests: Mi Fitness & Sweatcoin collection, >=15s wait contract, 4-stage lifecycle, and Sweatcoin bonus rules."""
import base64
import hashlib
import io
import json
from pathlib import Path
from types import SimpleNamespace

from PIL import Image, ImageDraw

from core import health_api
from core.database import StrictRecordsDB
from core.health_maintenance_engine import HealthMaintenanceEngine


def _make_png_bytes(lines):
    img = Image.new("RGB", (640, 1100), (16, 22, 18))
    draw = ImageDraw.Draw(img)
    y = 100
    for line in lines:
        draw.text((40, y), line, fill=(240, 248, 242))
        y += 50
    buf = io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


def test_navigation_profiles_enforce_15s_minimum_wait_and_required_sections(tmp_path):
    eng = HealthMaintenanceEngine(StrictRecordsDB(str(tmp_path / "nav.db")))
    res = eng.get_navigation_profiles()
    assert res["success"] is True
    profiles = res["profiles"]

    mi = profiles["MIFITNESS_DEFAULT_NAV_V1"]
    assert mi["read_only"] is True
    assert mi["min_screen_load_wait_ms"] >= 15000
    for step in (
        "CAPTURE_HEALTH_OVERVIEW",
        "OPEN_STEPS_IF_AVAILABLE",
        "OPEN_CALORIES_IF_AVAILABLE",
        "OPEN_SLEEP_IF_AVAILABLE",
        "OPEN_HEART_RATE_IF_AVAILABLE",
        "OPEN_WORKOUTS_IF_AVAILABLE",
    ):
        assert step in mi["workflow"]

    sw = profiles["SWEATCOIN_DEFAULT_NAV_V1"]
    assert sw["read_only"] is True
    assert sw["min_screen_load_wait_ms"] >= 15000
    for step in ("HOME_VERIFIED", "WAIT_FOR_MINTING", "CAPTURE_BALANCE", "CAPTURE_TODAY_TRANSACTIONS"):
        assert step in sw["workflow"]


def test_mifitness_capture_receipt_ack_and_four_stage_lifecycle(tmp_path, monkeypatch):
    monkeypatch.setattr("core.health_maintenance_engine._private_media_dir", lambda: tmp_path / "media")
    monkeypatch.setenv("STRICTRECORDS_LM_STUDIO_ENABLED", "0")
    monkeypatch.delenv("STRICTRECORDS_HEALTH_GEMMA_MODEL", raising=False)
    monkeypatch.setenv("STRICTRECORDS_HEALTH_OCR_FALLBACK", "1")

    db = StrictRecordsDB(str(tmp_path / "lifecycle.db"))
    eng = HealthMaintenanceEngine(db)
    date_str = "2026-12-11"

    ov_bytes = _make_png_bytes(["Health", "1243 6676 47", "/400 kcal /6000 steps /30 mins", "Sleep 7 hrs 42 mins", "Heart rate 96 BPM"])
    st_bytes = _make_png_bytes(["Steps", "Daily summary", "6676 steps"])
    ov_sha = hashlib.sha256(ov_bytes).hexdigest()

    # Checksum mismatch must be rejected without faking receipt
    bad = eng.save_mifitness_screenshot("", "DAILY_OVERVIEW", ov_bytes, date_str=date_str, expected_sha256="0" * 64)
    assert bad["success"] is False
    assert bad["acknowledged"] is False

    # Valid upload returns explicit receipt acknowledgement in UPLOADED stage (NOT ANALYZED / SYNCHRONIZED)
    ok = eng.save_mifitness_screenshot("", "DAILY_OVERVIEW", ov_bytes, date_str=date_str, expected_sha256=ov_sha)
    ok2 = eng.save_mifitness_screenshot("", "STEPS", st_bytes, date_str=date_str)
    assert ok2["success"] is True and ok2["acknowledged"] is True
    assert ok["success"] is True
    assert ok["acknowledged"] is True
    assert ok["receipt_id"] == ok["capture_id"]
    assert ok["sha256"] == ov_sha
    assert ok["file_size_bytes"] == len(ov_bytes)
    assert ok["lifecycle_state"] == "UPLOADED"

    # Report before submit must report UPLOADED, analyzed=False, synchronized=False
    rep_before = eng.get_mifitness_daily_report(date_str)
    assert rep_before["lifecycle_state"] == "UPLOADED"
    assert rep_before["analyzed"] is False
    assert rep_before["synchronized"] is False

    # Submit when analysis unavailable stays UPLOADED (never falsely marks ANALYZED or SYNCHRONIZED)
    monkeypatch.setenv("STRICTRECORDS_HEALTH_OCR_FALLBACK", "0")
    sub_pending = eng.submit_mifitness_daily_report("", date_str=date_str, allow_partial=True)
    assert sub_pending["success"] is True
    assert sub_pending["analyzed"] is False
    assert sub_pending["synchronized"] is False
    assert sub_pending["lifecycle_state"] == "UPLOADED"

    # Submit with OCR fallback active completes analysis and transitions to SYNCHRONIZED without fabricating missing metrics
    monkeypatch.setenv("STRICTRECORDS_HEALTH_OCR_FALLBACK", "1")
    sub_done = eng.submit_mifitness_daily_report("", date_str=date_str, allow_partial=True)
    assert sub_done["success"] is True
    assert sub_done["gemma_status"] == "COMPLETED"
    assert sub_done["analyzed"] is True
    assert sub_done["synchronized"] is True
    assert sub_done["lifecycle_state"] == "SYNCHRONIZED"
    assert sub_done["analysis"]["steps"] == 6676
    assert sub_done["analysis"]["resting_heart_rate_bpm"] is None
    assert sub_done["analysis"]["exercise_sessions_count"] is None


def test_sweatcoin_comparison_rules_and_idempotent_bonus(tmp_path, monkeypatch):
    monkeypatch.setattr("core.health_maintenance_engine._private_media_dir", lambda: tmp_path / "media")
    monkeypatch.setenv("STRICTRECORDS_LM_STUDIO_ENABLED", "0")
    monkeypatch.setenv("STRICTRECORDS_HEALTH_OCR_FALLBACK", "1")

    db = StrictRecordsDB(str(tmp_path / "sweat.db"))
    eng = HealthMaintenanceEngine(db)

    # HTTP dispatch test for Sweatcoin capture receipt
    sent = {}

    class FakeHandler:
        def __init__(self):
            self.db = db
            self.client_address = ("127.0.0.1", 5555)
            self.headers = {}

        def _send_json(self, payload, status=200):
            sent["status"] = status
            sent["payload"] = payload

    sw_bytes = _make_png_bytes(["My Stats", "11500", "Goal achieved"])
    sw_sha = hashlib.sha256(sw_bytes).hexdigest()
    handled = health_api.dispatch(
        FakeHandler(),
        "POST",
        "/api/health/sweatcoin/capture",
        {},
        {
            "date": "2026-12-11",
            "screen_category": "DAILY_OVERVIEW",
            "image_base64": base64.b64encode(sw_bytes).decode("ascii"),
            "sha256": sw_sha,
        },
    )
    assert handled is True
    assert sent["status"] == 200
    assert sent["payload"]["acknowledged"] is True
    assert sent["payload"]["lifecycle_state"] == "UPLOADED"
    assert sent["payload"]["receipt_id"]

    # 1. Missing yesterday baseline -> never fabricates delta or bonus
    no_base = eng.evaluate_sweatcoin_activity_comparison(date_str="2026-12-11", today_steps=11500)
    assert no_base["comparison_status"] == "MISSING_YESTERDAY_BASELINE"
    assert no_base["delta_percentage"] is None
    assert no_base["bonus_eligible"] is False
    assert no_base["bonus_points_awarded"] == 0

    # 2. Seed yesterday = 10,000 steps; today = 11,000 (+10.0%, NOT strictly > 10%) -> no bonus
    eng.evaluate_sweatcoin_activity_comparison(date_str="2026-12-10", today_steps=10000)
    exact_10 = eng.evaluate_sweatcoin_activity_comparison(date_str="2026-12-11", today_steps=11000)
    assert exact_10["delta_percentage"] == 10.0
    assert exact_10["bonus_eligible"] is False
    assert exact_10["bonus_points_awarded"] == 0

    # 3. Today = 11,500 (+15.0% > 10%) -> +5 bonus points awarded idempotently
    first = eng.evaluate_sweatcoin_activity_comparison(date_str="2026-12-11", today_steps=11500)
    assert first["delta_percentage"] == 15.0
    assert first["bonus_eligible"] is True
    assert first["bonus_points_awarded"] == 5
    assert first["new_points_credited"] == 5
    assert first["bonus_tx_id"]

    second = eng.evaluate_sweatcoin_activity_comparison(date_str="2026-12-11", today_steps=11500)
    assert second["bonus_points_awarded"] == 5
    assert second["new_points_credited"] == 0
    assert second["bonus_tx_id"] == first["bonus_tx_id"]


def test_zero_fabricated_metrics_when_screenshots_empty_or_unloaded(tmp_path):
    db = StrictRecordsDB(str(tmp_path / "empty.db"))
    eng = HealthMaintenanceEngine(db)
    summary = eng.get_global_daily_health_summary("2026-12-11")
    assert summary["activity"]["steps"]["value"] == 0
    assert summary["recovery"]["sleep_duration_minutes"] == 0
    assert summary["recovery"]["resting_heart_rate_bpm"] is None
    assert summary["recovery"]["average_heart_rate_bpm"] is None
    assert summary["recovery"]["source"] == "PENDING_SYNC"


def test_android_contract_checks_for_15s_wait_gate_lifecycle_and_ui_disclosure():
    root = Path(__file__).resolve().parent.parent / "android" / "app" / "src" / "main" / "java" / "com" / "strictrecords" / "app"

    policy_src = (root / "HealthNavigationPolicy.kt").read_text(encoding="utf-8")
    assert "MIN_SCREEN_LOAD_WAIT_MS: Long = 15_000L" in policy_src
    assert "ENABLED_ACCESSIBILITY_SERVICES" in policy_src
    assert "evaluateNavigationGate" in policy_src

    auto_src = (root / "HealthCaptureAutomationEngine.kt").read_text(encoding="utf-8")
    assert "MIN_SCREEN_LOAD_WAIT_MS" in auto_src
    assert "verifyPageLoaded" in auto_src
    assert "evaluateNavigationGate" in auto_src

    sm_src = (root / "HealthEvidenceNavigationStateMachine.kt").read_text(encoding="utf-8")
    assert "MIN_SCREEN_LOAD_WAIT_MS" in sm_src
    assert "ANALYZED" in sm_src
    assert "ANALYSED" not in sm_src

    upload_src = (root / "HealthCaptureUploadManager.kt").read_text(encoding="utf-8")
    for stage in ("CAPTURED", "UPLOADED", "ANALYZED", "SYNCHRONIZED"):
        assert stage in upload_src
    assert "getEvidenceStorageDirectory" in upload_src

    diet_src = (root / "DietAndHealthUi.kt").read_text(encoding="utf-8")
    assert "Upload Evidence" in diet_src
    assert "ACTION_ACCESSIBILITY_SETTINGS" in diet_src
    assert "MY VERIFIED PLACES & POLICY" not in diet_src
    assert "renderVerifiedPlacesHydrationPanel" not in diet_src

    hist_src = (root / "UnifiedHealthEvidenceHistoryDialog.kt").read_text(encoding="utf-8")
    assert "Upload Evidence" in hist_src
    assert "getEvidenceStorageDirectory" in hist_src
