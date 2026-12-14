"""Swarm Agent 2 tests: byte-accurate batch upload progress, stall marking, 7-stage analysis, and ledger sync."""

import base64
import hashlib
import os
import sqlite3
import tempfile
from types import SimpleNamespace
from unittest.mock import patch

import pytest

from core.reconcile_submissions import sync_resumable_upload_ledger_states
from core.resumable_upload_service import ResumableUploadService


@pytest.fixture()
def isolated_upload_env(tmp_path):
    db_path = tmp_path / "upload_progress.db"
    uploads_dir = tmp_path / "uploads"
    uploads_dir.mkdir(parents=True, exist_ok=True)

    def get_conn():
        conn = sqlite3.connect(str(db_path))
        conn.row_factory = sqlite3.Row
        return conn

    with patch("core.resumable_upload_service.get_connection", side_effect=get_conn), \
         patch("core.resumable_upload_service.UPLOADS_DIR", str(uploads_dir)):
        svc = ResumableUploadService()
        svc._ensure_tables()
        yield svc, get_conn, str(uploads_dir)


def test_batch_byte_accounting_and_partial_upload_summary(isolated_upload_env):
    svc, get_conn, _ = isolated_upload_env
    batch_id = "batch_hourly_001"

    img1 = b"A" * (1200 * 1024)  # ~1.17 MB
    img2 = b"B" * (2048 * 1024)  # 2.0 MB
    img3 = b"C" * (1024 * 1024)  # 1.0 MB

    # Image 1: complete upload
    s1 = "sub_batch_1"
    r1 = svc.init_upload({
        "submission_id": s1,
        "batch_id": batch_id,
        "evidence_id": "ev_batch_1",
        "image_index": 1,
        "total_images": 3,
        "file_size": len(img1),
        "sha256_checksum": hashlib.sha256(img1).hexdigest(),
    })
    assert r1["success"] and r1["acknowledged"]
    c1 = svc.upload_chunk({
        "submission_id": s1,
        "offset": 0,
        "chunk_base64": base64.b64encode(img1).decode("ascii"),
    })
    assert c1["upload_percent"] == 100
    with patch.object(svc, "_run_server_side_validation", return_value={}):
        comp1 = svc.complete_upload({"submission_id": s1}, async_validation=False)
    assert comp1["acknowledged"] is True
    assert comp1["evidence_id"] == "ev_batch_1"
    assert comp1["sha256_verified"] is True

    # Image 2: partial upload (650 KB of 2048 KB = 31%)
    s2 = "sub_batch_2"
    svc.init_upload({
        "submission_id": s2,
        "batch_id": batch_id,
        "evidence_id": "ev_batch_2",
        "image_index": 2,
        "total_images": 3,
        "file_size": len(img2),
        "sha256_checksum": hashlib.sha256(img2).hexdigest(),
    })
    partial = img2[: 650 * 1024]
    c2 = svc.upload_chunk({
        "submission_id": s2,
        "offset": 0,
        "chunk_base64": base64.b64encode(partial).decode("ascii"),
    })
    assert c2["success"]
    assert c2["upload_offset"] == 650 * 1024
    assert c2["upload_percent"] == int((650 * 1024 * 100) // len(img2))

    # Image 3: initialized at 0 bytes (waiting)
    s3 = "sub_batch_3"
    svc.init_upload({
        "submission_id": s3,
        "batch_id": batch_id,
        "evidence_id": "ev_batch_3",
        "image_index": 3,
        "total_images": 3,
        "file_size": len(img3),
        "sha256_checksum": hashlib.sha256(img3).hexdigest(),
    })

    summary = svc.get_batch_progress(batch_id)
    assert summary["total_images"] == 3
    assert summary["uploaded_images"] == 1
    assert summary["remaining_images"] == 2
    expected_total = len(img1) + len(img2) + len(img3)
    expected_uploaded = len(img1) + (650 * 1024)
    assert summary["total_bytes"] == expected_total
    assert summary["uploaded_bytes"] == expected_uploaded
    assert summary["overall_percent"] == int((expected_uploaded * 100) // expected_total)
    assert summary["analysis_stage"] == "UPLOADING_IMAGES"


def test_stall_detection_preserves_uploaded_offset_and_siblings(isolated_upload_env):
    svc, _, _ = isolated_upload_env
    batch_id = "batch_stall_001"
    img1 = b"1" * 1024
    img2 = b"2" * 4096

    svc.init_upload({
        "submission_id": "s_ok",
        "batch_id": batch_id,
        "evidence_id": "ev_ok",
        "image_index": 1,
        "total_images": 2,
        "file_size": len(img1),
        "sha256_checksum": hashlib.sha256(img1).hexdigest(),
    })
    svc.upload_chunk({"submission_id": "s_ok", "offset": 0, "chunk_base64": base64.b64encode(img1).decode("ascii")})
    with patch.object(svc, "_run_server_side_validation", return_value={}):
        svc.complete_upload({"submission_id": "s_ok"}, async_validation=False)

    svc.init_upload({
        "submission_id": "s_stall",
        "batch_id": batch_id,
        "evidence_id": "ev_stall",
        "image_index": 2,
        "total_images": 2,
        "file_size": len(img2),
        "sha256_checksum": hashlib.sha256(img2).hexdigest(),
    })
    svc.upload_chunk({"submission_id": "s_stall", "offset": 0, "chunk_base64": base64.b64encode(img2[:1024]).decode("ascii")})

    stalled = svc.mark_stalled("s_stall", "STALLED_RETRYING: No progress for 20s")
    assert stalled["state"] == "UPLOAD_RETRY_PENDING"
    assert stalled["upload_offset"] == 1024
    assert stalled["stalled_since"] != ""

    # Sibling s_ok remains untouched in AI_VALIDATION_PENDING
    ok_rec = svc.get_submission("s_ok")
    assert ok_rec["state"] == "AI_VALIDATION_PENDING"
    assert ok_rec["upload_offset"] == len(img1)


def test_seven_stage_analysis_and_ledger_reconciliation(isolated_upload_env):
    svc, get_conn, _ = isolated_upload_env
    batch_id = "batch_stage_001"
    img1 = b"X" * 2048
    img2 = b"Y" * 2048

    for idx, (sid, data) in enumerate([("s_st_1", img1), ("s_st_2", img2)], start=1):
        svc.init_upload({
            "submission_id": sid,
            "batch_id": batch_id,
            "evidence_id": f"ev_st_{idx}",
            "image_index": idx,
            "total_images": 2,
            "task_type": "HOURLY",
            "file_size": len(data),
            "sha256_checksum": hashlib.sha256(data).hexdigest(),
        })
        svc.upload_chunk({"submission_id": sid, "offset": 0, "chunk_base64": base64.b64encode(data).decode("ascii")})

    observed_stages = []
    orig_update = svc._update_analysis_stage

    def spy_stage(submission_id, analysis_stage, state=None):
        observed_stages.append((submission_id, analysis_stage))
        return orig_update(submission_id, analysis_stage, state)

    verdict = SimpleNamespace(
        validator_status="COMPLETED",
        is_valid=True,
        qualifies_for_points=True,
        score=8,
        reason="Genuine study evidence across both photos.",
        validation_provider="GEMMA_GEMINI",
    )
    with patch.object(svc, "_update_analysis_stage", side_effect=spy_stage), \
         patch("core.ai_health_coordinator.ai_health_coordinator.validate_hourly_submission_with_fallback", return_value=verdict):
        comp1 = svc.complete_upload({"submission_id": "s_st_1"}, async_validation=False)
        comp2 = svc.complete_upload({"submission_id": "s_st_2"}, async_validation=False)

    assert ("s_st_1", "MULTI_IMAGE_CONSISTENCY_CHECKING") in observed_stages
    assert ("s_st_1", "DATABASE_SAVE") in observed_stages
    assert comp1["record"]["analysis_stage"] == "POINTS_LEDGER_PROCESSING"
    assert comp1["record"]["points_transaction_status"] == "PENDING_LEDGER_COMMIT"

    # Reconcile endpoint includes batch_summaries
    rec_resp = svc.reconcile_submissions(["s_st_1", "s_st_2"])
    assert rec_resp["success"] is True
    assert len(rec_resp["batch_summaries"]) == 1
    assert rec_resp["batch_summaries"][0]["overall_percent"] == 100
    assert rec_resp["batch_summaries"][0]["analysis_stage"] == "POINTS_LEDGER_PROCESSING"

    # Create score_events table in same SQLite DB and verify sync_resumable_upload_ledger_states
    conn = get_conn()
    conn.execute(
        """
        CREATE TABLE IF NOT EXISTS score_events (
            event_id TEXT PRIMARY KEY,
            date TEXT NOT NULL,
            is_dev_mode INTEGER NOT NULL DEFAULT 0,
            event_type TEXT NOT NULL,
            points INTEGER NOT NULL,
            evidence_id TEXT NOT NULL DEFAULT '',
            audit_json TEXT NOT NULL DEFAULT '{}'
        )
        """
    )
    conn.commit()
    conn.close()

    class _FakeDb:
        def _connect(self):
            return get_conn()

    # Before score_event commit, nothing is credited yet
    pre_sync = sync_resumable_upload_ledger_states(_FakeDb(), resumable_service=svc)
    assert pre_sync["checked"] == 2
    assert pre_sync["credited"] == 0

    # Commit authoritative score_event for s_st_1
    conn = get_conn()
    conn.execute(
        "INSERT INTO score_events (event_id, date, is_dev_mode, event_type, points, evidence_id, audit_json) VALUES (?, ?, 0, 'PROOF_APPROVED', 8, ?, ?)",
        ("pts_award_s_st_1", "2026-12-11", "ev_st_1", '{"submission_id": "s_st_1"}'),
    )
    conn.commit()
    conn.close()

    post_sync = sync_resumable_upload_ledger_states(_FakeDb(), resumable_service=svc)
    assert post_sync["credited"] == 1
    assert "s_st_1" in post_sync["credited_submission_ids"]

    updated = svc.get_submission("s_st_1")
    assert updated["state"] == "COMPLETED"
    assert updated["points_transaction_status"] == "CREDITED"
    assert updated["points_awarded"] == 8
    assert updated["analysis_stage"] == "COMPLETED"
