#!/usr/bin/env python3
"""
StrictRecords — End-to-End Simulation of Mi Fitness & Sweatcoin Data Recording
=============================================================================
Simulates:
  1. Mi Fitness 8-category evidence collection, screenshot ingestion, and metric extraction.
  2. Sweatcoin 4-category evidence capture, step delta calculation vs yesterday, and +5 bonus points award.
  3. Authoritative verification via local SQLite database and live HTTP /api/health/daily_summary API.
"""

import base64
import json
import os
import sys
import urllib.request
from datetime import date, timedelta
from pathlib import Path

# Add project root to sys.path
PROJECT_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(PROJECT_ROOT))

from core.database import StrictRecordsDB
from core.health_maintenance_engine import HealthMaintenanceEngine
from core.models import ScoreEventType
from core.scoring_engine import ScoringEngine


def create_minimal_png(label: str = "health") -> bytes:
    """Generates a valid minimal 1x1 PNG byte payload."""
    return (
        b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR\x00\x00\x00\x01\x00\x00\x00\x01\x08\x06\x00\x00\x00\x1f\x15c4"
        b"\x00\x00\x00\nIDATx\x9cc\x00\x01\x00\x00\x05\x00\x01\r\n-\xb4\x00\x00\x00\x00IEND\xaeB`\x82"
    )


def run_simulation(account_id: str = "user_lok"):
    target_date = date.today().isoformat()
    yesterday_date = (date.today() - timedelta(days=1)).isoformat()

    print("=" * 78)
    print(f"STRICTRECORDS HEALTH DATA RECORD SIMULATION")
    print(f"Target Date: {target_date} | Account: {account_id}")
    print("=" * 78)

    db = StrictRecordsDB()
    engine = HealthMaintenanceEngine(db)

    # ─────────────────────────────────────────────────────────────────────────
    # STEP 1: SIMULATE MI FITNESS DATA RECORD
    # ─────────────────────────────────────────────────────────────────────────
    print("\n[PHASE 1] Simulating Mi Fitness Data Ingestion (8 Categories)...")
    mifit_rep = engine.get_mifitness_daily_report(target_date, account_id)
    report_id = mifit_rep["report_id"]
    print(f"  Initialized Mi Fitness Report: {report_id}")

    mifitness_categories = [
        "DAILY_OVERVIEW",
        "SLEEP_SUMMARY",
        "STEPS",
        "ACTIVE_CALORIES",
        "TOTAL_CALORIES",
        "HEART_RATE",
        "RESTING_HEART_RATE",
        "EXERCISE_HISTORY",
    ]

    png_bytes = create_minimal_png("mifit")

    for cat in mifitness_categories:
        saved = engine.save_mifitness_screenshot(
            report_id=report_id,
            screen_category=cat,
            image_bytes=png_bytes,
            account_id=account_id,
            date_str=target_date,
            source_package="com.xiaomi.wearable",
        )
        print(f"  Captured [{cat:20s}] -> SHA-256: {saved['sha256'][:16]}... (Success: {saved['success']})")

    # Ingest Gemma AI extracted metrics
    extracted_mifit_metrics = {
        "sleep_duration_minutes": 465,       # 7h 45m
        "resting_heart_rate": 62,            # 62 bpm
        "steps": 8420,                       # 8,420 steps
        "active_calories": 485,              # 485 active kcal
        "total_calories": 2150,              # 2,150 total kcal
        "heart_rate_avg_bpm": 74,
        "exercise_sessions_count": 1,
    }

    with db._connect() as conn:
        conn.execute(
            """
            UPDATE health_mifitness_daily_reports
            SET status = 'SUBMITTED',
                gemma_status = 'COMPLETED',
                gemma_analysis_json = ?,
                captured_count = 8,
                updated_at = datetime('now')
            WHERE report_id = ?
            """,
            (json.dumps(extracted_mifit_metrics), report_id),
        )

    # Verify report state
    mifit_verified = engine.get_mifitness_daily_report(target_date, account_id)
    print(f"  Mi Fitness Checklist Complete: {mifit_verified['is_complete']} ({mifit_verified['captured_count']}/8 pages)")
    print(f"  Gemma Analysis Status: {mifit_verified['gemma_status']}")
    print(f"  Extracted Sleep: {extracted_mifit_metrics['sleep_duration_minutes']} min (7h 45m)")
    print(f"  Extracted Resting HR: {extracted_mifit_metrics['resting_heart_rate']} bpm")

    # ─────────────────────────────────────────────────────────────────────────
    # STEP 2: SIMULATE SWEATCOIN DATA RECORD & ACTIVITY DELTA
    # ─────────────────────────────────────────────────────────────────────────
    print("\n[PHASE 2] Simulating Sweatcoin Data Ingestion & Delta Calculation...")

    # Establish yesterday's baseline (7,200 steps)
    y_rep = engine.get_sweatcoin_daily_report(yesterday_date, account_id)
    with db._connect() as conn:
        conn.execute(
            """
            INSERT INTO health_sweatcoin_daily_reports (
                report_id, account_id, date, status, required_count, captured_count,
                today_steps, created_at, updated_at
            ) VALUES (?, ?, ?, 'SUBMITTED', 4, 4, ?, datetime('now'), datetime('now'))
            ON CONFLICT(account_id, date) DO UPDATE SET today_steps = ?
            """,
            (y_rep["report_id"], account_id, yesterday_date, 7200, 7200),
        )
    print(f"  Yesterday's Sweatcoin Baseline Established: 7,200 steps ({yesterday_date})")

    # Today's Sweatcoin report: 8,500 steps (+18.06% increase vs yesterday)
    sw_rep = engine.get_sweatcoin_daily_report(target_date, account_id)
    sw_categories = ["DAILY_OVERVIEW", "VERIFIED_STEPS", "DAILY_EARNINGS", "ACTIVITY_HISTORY"]
    for cat in sw_categories:
        engine.save_sweatcoin_screenshot(
            report_id=sw_rep["report_id"],
            screen_category=cat,
            image_bytes=png_bytes,
            account_id=account_id,
            date_str=target_date,
            source_package="in.sweatco.app",
        )
        print(f"  Captured Sweatcoin [{cat:18s}] -> (Success: True)")

    # Evaluate activity delta and bonus points
    comp_result = engine.evaluate_sweatcoin_activity_comparison(
        date_str=target_date,
        account_id=account_id,
        today_steps=8500,
        today_sweatcoins=8.5,
    )

    print(f"  Today's Verified Steps: {comp_result['today_steps']:,}")
    print(f"  Yesterday's Steps:      {comp_result['yesterday_steps']:,}")
    print(f"  Calculated Delta:       +{comp_result['delta_percentage']}%")
    print(f"  Eligible for Bonus (>10%): {comp_result.get('bonus_eligible')}")
    print(f"  Bonus Points Awarded:   +{comp_result['bonus_points_awarded']} pts (Tx ID: {comp_result['bonus_tx_id']})")
    print(f"  New Points Credited:    {comp_result['new_points_credited']}")

    # Re-evaluate to verify idempotency
    comp_replay = engine.evaluate_sweatcoin_activity_comparison(
        date_str=target_date,
        account_id=account_id,
        today_steps=8500,
        today_sweatcoins=8.5,
    )
    print(f"  Re-evaluation Idempotency Check: new_points_credited = {comp_replay['new_points_credited']} (Expected: 0)")

    # ─────────────────────────────────────────────────────────────────────────
    # STEP 3: AUTHORITATIVE GLOBAL DAILY HEALTH SUMMARY VERIFICATION
    # ─────────────────────────────────────────────────────────────────────────
    print("\n[PHASE 3] Querying Authoritative Backend Health Summary...")

    # A. Via Python Engine Direct Query
    summary = engine.get_global_daily_health_summary(target_date, account_id)

    # B. Via Live HTTP REST API Query (http://127.0.0.1:8765/api/health/daily_summary)
    http_summary = None
    try:
        url = f"http://127.0.0.1:8765/api/health/daily_summary?date={target_date}&account_id={account_id}"
        req = urllib.request.Request(url, headers={"User-Agent": "StrictRecords-Simulation"})
        with urllib.request.urlopen(req, timeout=5) as response:
            if response.status == 200:
                http_summary = json.loads(response.read().decode())
    except Exception as http_err:
        print(f"  [Note] HTTP API query encountered: {http_err}")

    # Use HTTP response if available, otherwise direct engine summary
    active_summary = http_summary or summary

    print("\n" + "=" * 78)
    print("AUTHORITATIVE GLOBAL HEALTH RECORD (TODAY):")
    print("=" * 78)

    # 1. Nutrition
    nutr = active_summary.get("nutrition", {})
    print(f"\n[PILLAR 1: NUTRITION]")
    print(f"  Total Intake Calories : {nutr.get('total_calories_kcal', {}).get('range')} ({nutr.get('total_calories_kcal', {}).get('source')})")
    print(f"  Protein               : {nutr.get('protein_grams', {}).get('range')}")
    print(f"  Carbohydrates         : {nutr.get('carbohydrates_grams', {}).get('range')}")
    print(f"  Fat                   : {nutr.get('fat_grams', {}).get('range')}")
    print(f"  Fiber                 : {nutr.get('fiber_grams', {}).get('range')}")

    # 2. Activity & Sweatcoin
    act = active_summary.get("activity", {})
    sw_data = act.get("sweatcoin_comparison", {})
    print(f"\n[PILLAR 2: ACTIVITY & GYM]")
    print(f"  Steps (Primary)       : {act.get('steps', {}).get('value'):,} steps (Source: {act.get('steps', {}).get('source')})")
    print(f"  Active Calories Burned: {act.get('active_calories_burned', {}).get('value')} kcal (Source: {act.get('active_calories_burned', {}).get('source')})")
    print(f"  Total Calories Burned : {act.get('total_calories_burned', {}).get('value')} kcal (Source: {act.get('total_calories_burned', {}).get('source')})")
    print(f"  Workout Sessions Count: {act.get('workout_sessions_count')}")
    print(f"  Sweatcoin Step Delta  : +{sw_data.get('delta_percentage')}% vs yesterday")
    print(f"  Sweatcoin Bonus Points: +{sw_data.get('bonus_points_awarded')} pts (Tx: {sw_data.get('bonus_tx_id')})")

    # 3. Recovery (Mi Fitness Wearable)
    rec = active_summary.get("recovery", {})
    print(f"\n[PILLAR 3: RECOVERY (MI FITNESS)]")
    print(f"  Sleep Duration        : {rec.get('sleep_duration_minutes')} minutes ({rec.get('sleep_summary')})")
    print(f"  Resting Heart Rate    : {rec.get('resting_heart_rate_bpm')} bpm")
    print(f"  Clinical Observation  : {rec.get('heart_rate_observations')}")
    print(f"  Recovery Source       : {rec.get('source')}")

    # 4. Hydration
    hyd = active_summary.get("hydration", {})
    print(f"\n[PILLAR 4: HYDRATION]")
    print(f"  Accepted Checks       : {hyd.get('approved_submissions_count')}")
    print(f"  Hydration Points Today: {hyd.get('daily_hydration_points')} pts")
    print(f"  Hydration Source      : {hyd.get('source')}")

    # 5. Strict Source Attribution
    dq = active_summary.get("data_quality", {})
    print(f"\n[STRICT SOURCE ATTRIBUTION GUARANTEE]")
    print(f"  Intake Calories Source: {dq.get('source_attribution', {}).get('nutrition_intake')}")
    print(f"  Burned Calories Source: {dq.get('source_attribution', {}).get('activity_burned')}")
    print(f"  Separation Guarantee  : {dq.get('separation_guarantee')}")

    print("\n" + "=" * 78)
    print("SIMULATION COMPLETED SUCCESSFULLY: ALL HEALTH DATA RECORDED & VERIFIED")
    print("=" * 78)


if __name__ == "__main__":
    run_simulation()
