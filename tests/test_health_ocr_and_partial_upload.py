"""Regression tests for health screenshot OCR extraction and partial upload workflows."""
import io
import json
from pathlib import Path
from PIL import Image, ImageDraw

from core.database import StrictRecordsDB
from core.gemini_health_analyzer import GeminiHealthAnalyzer
from core.health_maintenance_engine import HealthMaintenanceEngine


def _make_text_screenshot(lines, bg=(18, 22, 20), fg=(240, 248, 242), webp=True):
    img = Image.new("RGB", (720, 1280), bg)
    draw = ImageDraw.Draw(img)
    y = 140
    for line in lines:
        draw.text((48, y), line, fill=fg)
        y += 56
    buf = io.BytesIO()
    img.save(buf, "WEBP" if webp else "PNG")
    return buf.getvalue()


def test_mifitness_text_parser_extracts_real_fields_and_ignores_goals():
    metrics = {
        "sleep_duration_minutes": 1440,
        "steps": 200000,
        "active_calories": 20000,
        "total_calories": 30000,
        "heart_rate_avg_bpm": 300,
        "resting_heart_rate_bpm": 300,
        "exercise_sessions_count": 100,
    }
    parsed = {k: None for k in metrics}
    overview_ocr = (
        "Health\n"
        "Cal... Steps Acti...\n"
        "1243 6676 # £47\n"
        "/400 kcal /6000 steps /30 mins\n"
        "Breaks (9 hrs)\n"
        "Sleep Heart rate\n"
        "7 hrs 42 mins 96 BPM"
    )
    calories_ocr = "Calories 9 December 2026\nDaily summary\n1243 kcal\nTotal\nAbout calories"
    GeminiHealthAnalyzer._parse_mifitness_text(overview_ocr, "DAILY_OVERVIEW", parsed, metrics)
    GeminiHealthAnalyzer._parse_mifitness_text(calories_ocr, "TOTAL_CALORIES", parsed, metrics)

    assert parsed["steps"] == 6676
    assert parsed["active_calories"] == 1243
    assert parsed["total_calories"] == 1243
    assert parsed["sleep_duration_minutes"] == 462
    assert parsed["heart_rate_avg_bpm"] == 96
    assert parsed["resting_heart_rate_bpm"] is None
    assert parsed["exercise_sessions_count"] is None


def test_mifitness_sleep_detail_parser_extracts_only_explicitly_labeled_values():
    metrics = {
        "sleep_duration_minutes": 1440,
        "sleep_score": 100,
        "sleep_onset_minutes_after_midnight": 1439,
        "sleep_wake_time_minutes_after_midnight": 1439,
        "sleep_wakeups_count": 50,
        "sleep_wakeups_duration_minutes": 300,
        "sleep_rem_percent": 100,
        "sleep_rem_minutes": 1440,
        "sleep_light_percent": 100,
        "sleep_light_minutes": 1440,
        "sleep_deep_percent": 100,
        "sleep_deep_minutes": 1440,
        "sleep_heart_rate_avg_bpm": 300,
        "sleep_breathing_score": 100,
    }
    parsed = {key: None for key in metrics}
    GeminiHealthAnalyzer._parse_mifitness_text(
        "Sleep score 81\nSleep duration 8h 3m\nFell asleep 00:53\nWake-up 09:00\n"
        "2 wake-ups, 4 minutes\nREM 14% 1h 7m\nLight 56% 4h 32m\n"
        "Deep 30% 2h 24m\nSleep heart rate 67 BPM\nBreathing score 92",
        "SLEEP_SUMMARY",
        parsed,
        metrics,
    )
    assert parsed["sleep_duration_minutes"] == 483
    assert parsed["sleep_score"] == 81
    assert parsed["sleep_onset_minutes_after_midnight"] == 53
    assert parsed["sleep_wake_time_minutes_after_midnight"] == 540
    assert parsed["sleep_wakeups_count"] == 2
    assert parsed["sleep_wakeups_duration_minutes"] == 4
    assert parsed["sleep_rem_percent"] == 14
    assert parsed["sleep_rem_minutes"] == 67
    assert parsed["sleep_light_percent"] == 56
    assert parsed["sleep_light_minutes"] == 272
    assert parsed["sleep_deep_percent"] == 30
    assert parsed["sleep_deep_minutes"] == 144
    assert parsed["sleep_heart_rate_avg_bpm"] == 67
    assert parsed["sleep_breathing_score"] == 92


def test_self_app_text_is_rejected_by_ocr_classifier():
    assert GeminiHealthAnalyzer._is_self_app_ocr_text(
        "Diet & Health\nDAILY HEALTH EVIDENCE\nCapture Checklist (0/8)\nSTRICT ACTIVE"
    ) is True
    assert GeminiHealthAnalyzer._is_self_app_ocr_text(
        "Steps 9 December 2026\nDaily summary\n6676 steps"
    ) is False


def test_partial_mifitness_and_sweatcoin_submit_persist_webp_and_extract(tmp_path, monkeypatch):
    monkeypatch.delenv("STRICTRECORDS_HEALTH_GEMMA_MODEL", raising=False)
    monkeypatch.setenv("STRICTRECORDS_LM_STUDIO_ENABLED", "0")
    monkeypatch.setenv("STRICTRECORDS_HEALTH_OCR_FALLBACK", "1")
    monkeypatch.setattr("core.health_maintenance_engine._private_media_dir", lambda: tmp_path / "media")

    eng = HealthMaintenanceEngine(StrictRecordsDB(str(tmp_path / "health.db")))

    # Real pulled phone captures if present locally, otherwise synthetic high-contrast renders
    scratch_dir = Path(
        r"C:\Users\lokad\.gemini\antigravity\brain\79ee4489-2cbb-4c11-97cd-230a23c04a69\scratch\phone_health_captures"
    )
    mi_overview_path = scratch_dir / "health_external_display_mi_fitness_1796830442840_34572b.webp"
    mi_steps_path = scratch_dir / "health_external_display_mi_fitness_1796830446483_5c99b4.webp"
    mi_cal_path = scratch_dir / "health_external_display_mi_fitness_1796830449043_b59f74.webp"
    sw_home_path = scratch_dir / "health_external_display_sweatcoin_1796830487178_f6d027.webp"

    if mi_overview_path.exists() and mi_steps_path.exists() and mi_cal_path.exists() and sw_home_path.exists():
        mi_ov_bytes = mi_overview_path.read_bytes()
        mi_st_bytes = mi_steps_path.read_bytes()
        mi_cal_bytes = mi_cal_path.read_bytes()
        sw_bytes = sw_home_path.read_bytes()
    else:
        mi_ov_bytes = _make_text_screenshot(
            ["Health", "1243 6676 47", "/400 kcal /6000 steps /30 mins", "Sleep 7 hrs 42 mins", "Heart rate 96 BPM"]
        )
        mi_st_bytes = _make_text_screenshot(["Steps", "Daily summary", "6676 steps"])
        mi_cal_bytes = _make_text_screenshot(["Calories", "Daily summary", "1243 kcal", "Total"])
        sw_bytes = _make_text_screenshot(["My Stats", "7747", "Goal achieved"])

    s1 = eng.save_mifitness_screenshot("", "DAILY_OVERVIEW", mi_ov_bytes, date_str="2026-12-09")
    s2 = eng.save_mifitness_screenshot("", "STEPS", mi_st_bytes, date_str="2026-12-09")
    s3 = eng.save_mifitness_screenshot("", "TOTAL_CALORIES", mi_cal_bytes, date_str="2026-12-09")
    assert s1["success"] and s2["success"] and s3["success"]
    s4 = eng.save_mifitness_screenshot(
        "", "SLEEP_SUMMARY", _make_text_screenshot(["Sleep stages", "Deep sleep 30% 2h 24m"]), date_str="2026-12-09"
    )
    s5 = eng.save_mifitness_screenshot(
        "", "SLEEP_SUMMARY", _make_text_screenshot(["Sleep health", "Breathing score 92", "Sleep heart rate 67 BPM"]), date_str="2026-12-09"
    )
    assert s4["success"] and s5["success"]
    report = eng.get_mifitness_daily_report("2026-12-09")
    assert sum(1 for item in report["screenshots"] if item["screen_category"] == "SLEEP_SUMMARY") == 2

    # WebP magic bytes must be saved with .webp extension, not .png
    saved_files = list((tmp_path / "media" / "mifitness").glob("*"))
    assert saved_files and all(f.suffix == ".webp" for f in saved_files)

    # Strict default call (allow_partial=False) preserves completeness gate
    assert eng.submit_mifitness_daily_report("", date_str="2026-12-09", allow_partial=False)["success"] is False

    # Partial submission (allow_partial=True, used by HTTP API) extracts metrics cleanly
    sub = eng.submit_mifitness_daily_report("", date_str="2026-12-09", allow_partial=True)
    assert sub["success"] is True
    assert sub["gemma_status"] == "COMPLETED"
    ana = sub["analysis"]
    assert ana["steps"] == 6676
    assert ana["sleep_duration_minutes"] == 462
    assert ana["heart_rate_avg_bpm"] == 96
    assert ana["total_calories"] == 1243

    act = eng.get_physical_activity_summary("2026-12-09")
    assert act["steps"] == 6676

    # Sweatcoin partial capture & submit
    sw_save = eng.save_sweatcoin_screenshot("", "DAILY_OVERVIEW", sw_bytes, date_str="2026-12-09")
    assert sw_save["success"] is True
    sw_sub = eng.submit_sweatcoin_daily_report("", date_str="2026-12-09", allow_partial=True)
    assert sw_sub["success"] is True
    assert sw_sub["gemma_status"] == "COMPLETED"
    assert sw_sub["analysis"]["daily_steps"] == 7747
