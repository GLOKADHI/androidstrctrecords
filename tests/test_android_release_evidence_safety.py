"""Exercise actual backend boundaries with isolated files, SQLite and model responses."""
import io
import json
from types import SimpleNamespace
from unittest.mock import patch

import pytest

from core.gemini_health_analyzer import GeminiHealthAnalyzer


def test_unconfigured_health_model_never_invents_readings(monkeypatch):
    monkeypatch.delenv("STRICTRECORDS_HEALTH_GEMMA_MODEL", raising=False)
    monkeypatch.setenv("STRICTRECORDS_LM_STUDIO_ENABLED", "0")
    result = GeminiHealthAnalyzer().analyze_mifitness_screenshots(
        "report", "2026-11-13", [{"screen_category": "STEPS", "image_bytes": b"image"}])
    assert result["success"] is False
    assert result["queued_for_retry"] is True
    assert "steps" not in result


@pytest.mark.parametrize("overrides", [{"steps": True}, {"steps": -1}, {"heart_rate_avg_bpm": 10000}])
def test_health_model_output_is_validated(monkeypatch, overrides):
    monkeypatch.setenv("STRICTRECORDS_HEALTH_GEMMA_MODEL", "gemma3:4b")
    values = dict(sleep_duration_minutes=None, steps=None, active_calories=None, total_calories=None,
                  heart_rate_avg_bpm=None, resting_heart_rate_bpm=None, exercise_sessions_count=None)
    values.update(overrides)
    payload = json.dumps({"done": True, "message": {"content": json.dumps(values)}}).encode()
    with patch("urllib.request.urlopen", return_value=io.BytesIO(payload)):
        result = GeminiHealthAnalyzer().analyze_mifitness_screenshots(
            "report", "2026-11-13", [{"screen_category": "STEPS", "image_bytes": b"image"}])
    assert result["success"] is False
    assert result["status"] == "PROCESSING_ERROR"


def test_health_model_preserves_missing_values_and_reports_provider(monkeypatch):
    monkeypatch.setenv("STRICTRECORDS_HEALTH_GEMMA_MODEL", "gemma3:4b")
    values = dict(sleep_duration_minutes=None, steps=1234, active_calories=None, total_calories=None,
                  heart_rate_avg_bpm=None, resting_heart_rate_bpm=None, exercise_sessions_count=None)
    payload = json.dumps({"done": True, "message": {"content": json.dumps(values)}}).encode()
    with patch("urllib.request.urlopen", return_value=io.BytesIO(payload)) as call:
        result = GeminiHealthAnalyzer().analyze_mifitness_screenshots(
            "report", "2026-11-13", [{"screen_category": "STEPS", "image_bytes": b"image"}])
    assert result["steps"] == 1234
    assert result["sleep_duration_minutes"] is None
    assert result["analysis_provider"] == "OLLAMA_GEMMA_VISION"
    assert result["requires_user_confirmation"] is True
    body = json.loads(call.call_args.args[0].data)
    assert body["messages"][0]["images"] == ["aW1hZ2U="]
    assert body["stream"] is False


@pytest.mark.parametrize("task", ["GYM", "BATH", "UNKNOWN"])
def test_retaining_physical_task_image_does_not_approve_it(tmp_path, task):
    import sqlite3
    from core.resumable_upload_service import ResumableUploadService
    def connection():
        db = sqlite3.connect(tmp_path / "uploads.db")
        db.row_factory = sqlite3.Row
        return db
    with patch("core.resumable_upload_service.get_connection", side_effect=connection), \
         patch("core.resumable_upload_service.UPLOADS_DIR", str(tmp_path)):
        service = ResumableUploadService()
        service._ensure_tables()
        result = service.init_upload(dict(submission_id="s1", task_type=task,
            file_size=3, sha256_checksum="a" * 64))
        assert result["success"]
        result = service._run_server_side_validation("s1", b"img")
    assert result["state"] == "MANUAL_REVIEW"
    assert result["points_awarded"] == 0
    assert result["points_transaction_status"] == "PENDING_REVIEW"


def test_ai_verdict_does_not_claim_a_ledger_commit(tmp_path):
    import sqlite3
    from core.resumable_upload_service import ResumableUploadService
    def connection():
        db = sqlite3.connect(tmp_path / "uploads.db")
        db.row_factory = sqlite3.Row
        return db
    verdict = SimpleNamespace(validator_status="COMPLETED", is_valid=True, qualifies_for_points=True,
                              score=7, reason="", validation_provider="TEST")
    with patch("core.resumable_upload_service.get_connection", side_effect=connection), \
         patch("core.resumable_upload_service.UPLOADS_DIR", str(tmp_path)), \
         patch("core.ai_health_coordinator.ai_health_coordinator.validate_hourly_submission_with_fallback", return_value=verdict):
        service = ResumableUploadService()
        service._ensure_tables()
        service.init_upload(dict(submission_id="s1", task_type="HOURLY", file_size=3, sha256_checksum="b" * 64))
        result = service._run_server_side_validation("s1", b"img")
    assert result["ai_score"] == 7
    assert "7/8" in result["ai_reason"]
    assert result["points_awarded"] == 0
    assert result["points_transaction_status"] == "PENDING_LEDGER_COMMIT"


def test_health_capture_is_scoped_and_never_fills_synthetic_metrics(tmp_path, monkeypatch):
    from PIL import Image
    from core.database import StrictRecordsDB
    from core.health_maintenance_engine import HealthMaintenanceEngine
    monkeypatch.setattr("core.health_maintenance_engine._private_media_dir", lambda: tmp_path / "media")
    engine = HealthMaintenanceEngine(StrictRecordsDB(str(tmp_path / "health.db")))
    buffer = io.BytesIO()
    Image.new("RGB", (32, 32), "green").save(buffer, "PNG")
    result = engine.save_mifitness_screenshot("", "STEPS", buffer.getvalue(), date_str="2026-11-13")
    assert result["success"]
    assert result["extracted_metrics"] == {}
    report = engine.get_mifitness_daily_report("2026-11-13")
    assert report["captured_count"] == 1
    assert report["is_complete"] is False
    assert engine.save_mifitness_screenshot("wrong-account-report", "STEPS", buffer.getvalue(), date_str="2026-11-13")["success"] is False
    assert engine.mark_mifitness_screen_unavailable("", "UNKNOWN_PAGE", "Not visible", date_str="2026-11-13")["success"] is False
    assert engine.submit_mifitness_daily_report("", date_str="2026-11-13")["success"] is False


def test_complete_report_keeps_provider_outage_pending(tmp_path, monkeypatch):
    from PIL import Image
    from core.database import StrictRecordsDB
    from core.health_maintenance_engine import HealthMaintenanceEngine
    monkeypatch.delenv("STRICTRECORDS_HEALTH_GEMMA_MODEL", raising=False)
    monkeypatch.setenv("STRICTRECORDS_LM_STUDIO_ENABLED", "0")
    monkeypatch.setattr("core.health_maintenance_engine._private_media_dir", lambda: tmp_path / "media")
    engine = HealthMaintenanceEngine(StrictRecordsDB(str(tmp_path / "health.db")))
    buffer = io.BytesIO()
    Image.new("RGB", (32, 32), "green").save(buffer, "PNG")
    engine.save_mifitness_screenshot("", "STEPS", buffer.getvalue(), date_str="2026-11-13")
    for category, _ in engine.MIFITNESS_CATEGORIES:
        if category != "STEPS":
            engine.mark_mifitness_screen_unavailable("", category, "Unavailable in my wearable", date_str="2026-11-13")
    result = engine.submit_mifitness_daily_report("", date_str="2026-11-13")
    assert result["success"] is True  # Saved receipt, independently from extraction completion.
    assert result["gemma_status"] == "PROVIDER_UNAVAILABLE"
    assert result["analysis"]["success"] is False
