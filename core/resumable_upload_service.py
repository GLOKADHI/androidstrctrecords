"""
StrictRecords — Resumable / Chunked Evidence Upload & Asynchronous Server Validation Service
=============================================================================================
Implements Part B (Sections 7–12):
- Chunked/resumable evidence upload with byte-offset tracking and SHA-256 verification.
- Idempotent submission handling via `submission_id`.
- Decoupled server-side AI validation (Taufa AI primary -> Official OpenAI API fallback)
  so the Android phone does not need to stay awake after upload completion.
- Automatic reconciliation endpoint for APK resume / network restoration.
"""

import base64
import hashlib
import json
import logging
import os
import threading
import time
import uuid
from datetime import datetime, timezone, timedelta
from typing import Any, Dict, List, Optional

from core.database import get_connection, DATA_DIR
from core.ai_health_coordinator import ai_health_coordinator

logger = logging.getLogger("StrictRecords.ResumableUploadService")

IST = timezone(timedelta(hours=5, minutes=30))
ALLOWED_MIME_TYPES = {"image/jpeg", "image/jpg", "image/png", "image/webp", "image/gif"}
UPLOADS_DIR = os.path.join(DATA_DIR, "resumable_proof_uploads")
os.makedirs(UPLOADS_DIR, exist_ok=True)


class ResumableUploadService:
    """
    Manages resumable chunked uploads and server-side asynchronous AI validation.
    """

    STATES = (
        "CREATED",
        "QUEUED",
        "UPLOADING",
        "UPLOAD_PAUSED",
        "UPLOAD_RETRY_PENDING",
        "UPLOADED",
        "SERVER_PROCESSING",
        "AI_VALIDATION_PENDING",
        "AI_VALIDATING",
        "APPROVED",
        "REJECTED",
        "MANUAL_REVIEW",
        "COMPLETED",
    )

    ANALYSIS_STAGES = (
        "UPLOADING_IMAGES",
        "WAITING_FOR_SERVER_ACK",
        "GEMMA_GEMINI_ANALYSIS",
        "MULTI_IMAGE_CONSISTENCY_CHECKING",
        "DATABASE_SAVE",
        "POINTS_LEDGER_PROCESSING",
        "COMPLETED",
    )

    _instance = None
    _instance_lock = threading.Lock()

    def __new__(cls):
        with cls._instance_lock:
            if cls._instance is None:
                cls._instance = super(ResumableUploadService, cls).__new__(cls)
                cls._instance._initialized = False
            return cls._instance

    def __init__(self):
        if getattr(self, "_initialized", False):
            return
        self._lock = threading.RLock()
        self._validating = set()
        self._ensure_tables()
        self._initialized = True

    @staticmethod
    def _now_iso() -> str:
        return datetime.now(IST).isoformat()

    def _ensure_tables(self) -> None:
        with self._lock:
            conn = get_connection()
            cur = conn.cursor()
            cur.execute(
                """
                CREATE TABLE IF NOT EXISTS resumable_proof_uploads (
                    submission_id TEXT PRIMARY KEY,
                    session_id TEXT NOT NULL DEFAULT '',
                    activity_id TEXT NOT NULL DEFAULT '',
                    task_type TEXT NOT NULL DEFAULT 'HOURLY',
                    date TEXT NOT NULL DEFAULT '',
                    category TEXT NOT NULL DEFAULT 'STUDY',
                    description TEXT NOT NULL DEFAULT '',
                    filename TEXT NOT NULL DEFAULT 'evidence.jpg',
                    mime_type TEXT NOT NULL DEFAULT 'image/jpeg',
                    file_size INTEGER NOT NULL DEFAULT 0,
                    sha256_checksum TEXT NOT NULL DEFAULT '',
                    upload_offset INTEGER NOT NULL DEFAULT 0,
                    retry_count INTEGER NOT NULL DEFAULT 0,
                    last_upload_error TEXT NOT NULL DEFAULT '',
                    state TEXT NOT NULL DEFAULT 'CREATED',
                    server_acknowledgement TEXT NOT NULL DEFAULT '',
                    ai_validation_status TEXT NOT NULL DEFAULT 'PENDING',
                    ai_provider TEXT NOT NULL DEFAULT '',
                    ai_score INTEGER,
                    ai_reason TEXT NOT NULL DEFAULT '',
                    points_awarded INTEGER NOT NULL DEFAULT 0,
                    points_transaction_status TEXT NOT NULL DEFAULT 'PENDING',
                    temp_file_path TEXT NOT NULL DEFAULT '',
                    final_file_path TEXT NOT NULL DEFAULT '',
                    batch_id TEXT NOT NULL DEFAULT '',
                    evidence_id TEXT NOT NULL DEFAULT '',
                    image_index INTEGER NOT NULL DEFAULT 1,
                    total_images INTEGER NOT NULL DEFAULT 1,
                    analysis_stage TEXT NOT NULL DEFAULT 'UPLOADING_IMAGES',
                    stalled_since TEXT NOT NULL DEFAULT '',
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
                """
            )
            cur.execute("PRAGMA table_info(resumable_proof_uploads)")
            existing_cols = {row[1] for row in cur.fetchall()}
            migrations = {
                "batch_id": "TEXT NOT NULL DEFAULT ''",
                "evidence_id": "TEXT NOT NULL DEFAULT ''",
                "image_index": "INTEGER NOT NULL DEFAULT 1",
                "total_images": "INTEGER NOT NULL DEFAULT 1",
                "analysis_stage": "TEXT NOT NULL DEFAULT 'UPLOADING_IMAGES'",
                "stalled_since": "TEXT NOT NULL DEFAULT ''",
            }
            for col_name, col_def in migrations.items():
                if col_name not in existing_cols:
                    cur.execute(f"ALTER TABLE resumable_proof_uploads ADD COLUMN {col_name} {col_def}")
            conn.commit()
            conn.close()

    @staticmethod
    def compute_upload_percent(upload_offset: int, file_size: int, state: str = "") -> int:
        if state in ("UPLOADED", "SERVER_PROCESSING", "AI_VALIDATION_PENDING", "AI_VALIDATING", "APPROVED", "REJECTED", "MANUAL_REVIEW", "COMPLETED"):
            return 100
        if file_size <= 0:
            return 0
        pct = int((max(0, upload_offset) * 100) // file_size)
        return max(0, min(100, pct))

    @staticmethod
    def resolve_analysis_stage(row: Dict[str, Any]) -> str:
        explicit = str(row.get("analysis_stage") or "").strip()
        state = str(row.get("state") or "").upper()
        pts_tx = str(row.get("points_transaction_status") or "").upper()
        if state == "COMPLETED" or pts_tx in ("CREDITED", "COMMITTED", "ZERO_POINTS_COMMITTED"):
            return "COMPLETED"
        if explicit in ResumableUploadService.ANALYSIS_STAGES:
            return explicit
        if state in ("CREATED", "QUEUED", "UPLOADING", "UPLOAD_PAUSED", "UPLOAD_RETRY_PENDING"):
            return "UPLOADING_IMAGES"
        if state in ("UPLOADED", "SERVER_PROCESSING"):
            return "WAITING_FOR_SERVER_ACK"
        if state in ("AI_VALIDATION_PENDING", "AI_VALIDATING"):
            return "GEMMA_GEMINI_ANALYSIS"
        if state == "APPROVED":
            return "POINTS_LEDGER_PROCESSING" if pts_tx == "PENDING_LEDGER_COMMIT" else "COMPLETED"
        if state in ("REJECTED", "MANUAL_REVIEW"):
            return "COMPLETED"
        return "UPLOADING_IMAGES"

    def _row_to_dict(self, row) -> Dict[str, Any]:
        if row is None:
            return {}
        d = dict(row)
        file_size = int(d.get("file_size") or 0)
        upload_offset = int(d.get("upload_offset") or 0)
        state = d.get("state", "CREATED")
        out = {
            "submission_id": d.get("submission_id", ""),
            "batch_id": d.get("batch_id", "") or d.get("submission_id", ""),
            "evidence_id": d.get("evidence_id", "") or d.get("submission_id", ""),
            "image_index": int(d.get("image_index") or 1),
            "total_images": int(d.get("total_images") or 1),
            "session_id": d.get("session_id", ""),
            "activity_id": d.get("activity_id", ""),
            "task_type": d.get("task_type", "HOURLY"),
            "date": d.get("date", ""),
            "category": d.get("category", "STUDY"),
            "description": d.get("description", ""),
            "filename": d.get("filename", "evidence.jpg"),
            "mime_type": d.get("mime_type", "image/jpeg"),
            "file_size": file_size,
            "sha256_checksum": d.get("sha256_checksum", ""),
            "upload_offset": upload_offset,
            "upload_percent": self.compute_upload_percent(upload_offset, file_size, state),
            "retry_count": int(d.get("retry_count") or 0),
            "last_upload_error": d.get("last_upload_error", ""),
            "stalled_since": d.get("stalled_since", ""),
            "state": state,
            "server_acknowledgement": d.get("server_acknowledgement", ""),
            "ai_validation_status": d.get("ai_validation_status", "PENDING"),
            "ai_provider": d.get("ai_provider", ""),
            "ai_score": d.get("ai_score"),
            "ai_reason": d.get("ai_reason", ""),
            "points_awarded": int(d.get("points_awarded") or 0),
            "points_transaction_status": d.get("points_transaction_status", "PENDING"),
            "final_file_path": d.get("final_file_path", ""),
            "created_at": d.get("created_at", ""),
            "updated_at": d.get("updated_at", ""),
        }
        out["analysis_stage"] = self.resolve_analysis_stage({**d, **out})
        return out

    def get_submission(self, submission_id: str) -> Optional[Dict[str, Any]]:
        if not submission_id:
            return None
        with self._lock:
            conn = get_connection()
            cur = conn.cursor()
            cur.execute(
                "SELECT * FROM resumable_proof_uploads WHERE submission_id = ?",
                (submission_id,),
            )
            row = cur.fetchone()
            conn.close()
            return self._row_to_dict(row) if row else None

    def init_upload(self, payload: Dict[str, Any]) -> Dict[str, Any]:
        """
        Initializes or resumes a chunked upload session for `submission_id`.
        Idempotent: if `submission_id` already exists, returns current `upload_offset` and `state`.
        """
        submission_id = str(payload.get("submission_id") or "").strip()
        if not submission_id:
            return {"success": False, "error": "submission_id is required", "code": "MISSING_SUBMISSION_ID"}

        mime_type = str(payload.get("mime_type") or "image/jpeg").strip().lower()
        if mime_type not in ALLOWED_MIME_TYPES:
            return {
                "success": False,
                "error": f"Unsupported MIME type: {mime_type}",
                "code": "INVALID_MIME_TYPE",
            }

        file_size = int(payload.get("file_size") or 0)
        sha256_checksum = str(payload.get("sha256_checksum") or "").strip().lower()
        if file_size <= 0 or not sha256_checksum:
            return {
                "success": False,
                "error": "Positive file_size and sha256_checksum are required",
                "code": "INVALID_FILE_METADATA",
            }

        with self._lock:
            existing = self.get_submission(submission_id)
            if existing:
                # Verify actual bytes on disk if still uploading
                part_path = os.path.join(UPLOADS_DIR, f"{submission_id}.part")
                if existing["state"] in ("CREATED", "QUEUED", "UPLOADING", "UPLOAD_PAUSED", "UPLOAD_RETRY_PENDING"):
                    disk_offset = os.path.getsize(part_path) if os.path.exists(part_path) else 0
                    if disk_offset != existing["upload_offset"]:
                        conn = get_connection()
                        conn.execute(
                            "UPDATE resumable_proof_uploads SET upload_offset = ?, updated_at = ? WHERE submission_id = ?",
                            (disk_offset, self._now_iso(), submission_id),
                        )
                        conn.commit()
                        conn.close()
                        existing["upload_offset"] = disk_offset
                return {
                    "success": True,
                    "resumed": True,
                    "acknowledged": True,
                    "submission_id": submission_id,
                    "batch_id": existing["batch_id"],
                    "evidence_id": existing["evidence_id"],
                    "upload_offset": existing["upload_offset"],
                    "file_size": existing["file_size"],
                    "upload_percent": self.compute_upload_percent(existing["upload_offset"], existing["file_size"], existing["state"]),
                    "state": existing["state"],
                    "analysis_stage": existing["analysis_stage"],
                    "record": existing,
                }

            now_iso = self._now_iso()
            part_path = os.path.join(UPLOADS_DIR, f"{submission_id}.part")
            # Ensure fresh part file
            with open(part_path, "wb") as _:
                pass

            batch_id = str(payload.get("batch_id") or submission_id).strip()
            evidence_id = str(payload.get("evidence_id") or f"ev_{submission_id}").strip()
            image_index = max(1, int(payload.get("image_index") or 1))
            total_images = max(image_index, int(payload.get("total_images") or 1))

            ack_id = f"ack_init_{uuid.uuid4().hex[:12]}"
            conn = get_connection()
            conn.execute(
                """
                INSERT INTO resumable_proof_uploads (
                    submission_id, session_id, activity_id, task_type, date,
                    category, description, filename, mime_type, file_size,
                    sha256_checksum, upload_offset, retry_count, last_upload_error,
                    state, server_acknowledgement, ai_validation_status,
                    points_transaction_status, temp_file_path,
                    batch_id, evidence_id, image_index, total_images, analysis_stage,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, '', 'UPLOADING', ?, 'PENDING', 'PENDING', ?, ?, ?, ?, ?, 'UPLOADING_IMAGES', ?, ?)
                """,
                (
                    submission_id,
                    str(payload.get("session_id") or ""),
                    str(payload.get("activity_id") or ""),
                    str(payload.get("task_type") or "HOURLY").upper(),
                    str(payload.get("date") or datetime.now(IST).strftime("%Y-%m-%d")),
                    str(payload.get("category") or "STUDY").upper(),
                    str(payload.get("description") or ""),
                    str(payload.get("filename") or "evidence.jpg"),
                    mime_type,
                    file_size,
                    sha256_checksum,
                    ack_id,
                    part_path,
                    batch_id,
                    evidence_id,
                    image_index,
                    total_images,
                    now_iso,
                    now_iso,
                ),
            )
            conn.commit()
            conn.close()

            record = self.get_submission(submission_id)
            return {
                "success": True,
                "resumed": False,
                "acknowledged": True,
                "submission_id": submission_id,
                "batch_id": batch_id,
                "evidence_id": evidence_id,
                "upload_offset": 0,
                "file_size": file_size,
                "upload_percent": 0,
                "state": "UPLOADING",
                "analysis_stage": "UPLOADING_IMAGES",
                "server_acknowledgement": ack_id,
                "record": record,
            }

    def upload_chunk(self, payload: Dict[str, Any]) -> Dict[str, Any]:
        """
        Appends a chunk at `offset` for `submission_id`.
        Supports resumption if client retries from an earlier/current offset.
        """
        submission_id = str(payload.get("submission_id") or "").strip()
        if not submission_id:
            return {"success": False, "error": "submission_id is required", "code": "MISSING_SUBMISSION_ID"}

        with self._lock:
            record = self.get_submission(submission_id)
            if not record:
                return {"success": False, "error": "Upload session not initialized", "code": "NOT_INITIALIZED"}

            if record["state"] in ("UPLOADED", "SERVER_PROCESSING", "AI_VALIDATION_PENDING", "AI_VALIDATING", "APPROVED", "REJECTED", "MANUAL_REVIEW", "COMPLETED"):
                return {
                    "success": True,
                    "submission_id": submission_id,
                    "upload_offset": record["file_size"],
                    "file_size": record["file_size"],
                    "state": record["state"],
                    "already_completed": True,
                }

            offset = int(payload.get("offset") or 0)
            chunk_b64 = str(payload.get("chunk_base64") or "")
            try:
                chunk_bytes = base64.b64decode(chunk_b64) if chunk_b64 else b""
            except Exception as exc:
                return {"success": False, "error": f"Invalid base64 chunk: {exc}", "code": "INVALID_CHUNK"}

            part_path = os.path.join(UPLOADS_DIR, f"{submission_id}.part")
            current_disk_offset = os.path.getsize(part_path) if os.path.exists(part_path) else 0

            # If client is retrying an already-written chunk, or offset < current_disk_offset, seek to offset
            if offset > current_disk_offset:
                return {
                    "success": False,
                    "error": f"Chunk offset {offset} exceeds confirmed server offset {current_disk_offset}",
                    "code": "OFFSET_MISMATCH",
                    "upload_offset": current_disk_offset,
                }

            mode = "r+b" if os.path.exists(part_path) else "wb"
            with open(part_path, mode) as f:
                f.seek(offset)
                f.write(chunk_bytes)
                f.truncate(offset + len(chunk_bytes))

            new_offset = offset + len(chunk_bytes)
            now_iso = self._now_iso()
            conn = get_connection()
            conn.execute(
                """
                UPDATE resumable_proof_uploads
                SET upload_offset = ?, state = 'UPLOADING', analysis_stage = 'UPLOADING_IMAGES',
                    last_upload_error = '', stalled_since = '', updated_at = ?
                WHERE submission_id = ?
                """,
                (new_offset, now_iso, submission_id),
            )
            conn.commit()
            conn.close()

            return {
                "success": True,
                "submission_id": submission_id,
                "batch_id": record["batch_id"],
                "evidence_id": record["evidence_id"],
                "upload_offset": new_offset,
                "file_size": record["file_size"],
                "upload_percent": self.compute_upload_percent(new_offset, record["file_size"], "UPLOADING"),
                "state": "UPLOADING",
                "analysis_stage": "UPLOADING_IMAGES",
            }

    def complete_upload(self, payload: Dict[str, Any], async_validation: bool = True) -> Dict[str, Any]:
        """
        Verifies total byte size and SHA-256 checksum, marks submission `UPLOADED`,
        and triggers server-side AI validation without requiring the phone to stay awake.
        """
        submission_id = str(payload.get("submission_id") or "").strip()
        if not submission_id:
            return {"success": False, "error": "submission_id is required", "code": "MISSING_SUBMISSION_ID"}

        with self._lock:
            record = self.get_submission(submission_id)
            if not record:
                return {"success": False, "error": "Upload session not found", "code": "NOT_FOUND"}

            if record["state"] in ("UPLOADED", "SERVER_PROCESSING", "AI_VALIDATION_PENDING", "AI_VALIDATING", "APPROVED", "REJECTED", "MANUAL_REVIEW", "COMPLETED"):
                return {
                    "success": True,
                    "submission_id": submission_id,
                    "state": record["state"],
                    "server_acknowledgement": record["server_acknowledgement"],
                    "record": record,
                }

            part_path = os.path.join(UPLOADS_DIR, f"{submission_id}.part")
            if not os.path.exists(part_path):
                return {"success": False, "error": "Uploaded part file missing on server", "code": "PART_MISSING"}

            actual_size = os.path.getsize(part_path)
            if actual_size != record["file_size"]:
                return {
                    "success": False,
                    "error": f"Incomplete upload: received {actual_size} of {record['file_size']} bytes",
                    "code": "INCOMPLETE_UPLOAD",
                    "upload_offset": actual_size,
                }

            with open(part_path, "rb") as f:
                file_bytes = f.read()

            actual_sha256 = hashlib.sha256(file_bytes).hexdigest().lower()
            expected_sha256 = record["sha256_checksum"].lower()
            if actual_sha256 != expected_sha256:
                return {
                    "success": False,
                    "error": f"SHA-256 mismatch: expected {expected_sha256}, got {actual_sha256}",
                    "code": "CHECKSUM_MISMATCH",
                    "upload_offset": 0,
                }

            ext = os.path.splitext(record["filename"])[1].lower() or ".jpg"
            final_path = os.path.join(UPLOADS_DIR, f"{submission_id}{ext}")
            try:
                if os.path.exists(final_path):
                    os.remove(final_path)
                os.replace(part_path, final_path)
            except Exception:
                with open(final_path, "wb") as out_f:
                    out_f.write(file_bytes)

            ack = f"ack_complete_{uuid.uuid4().hex[:16]}"
            now_iso = self._now_iso()
            conn = get_connection()
            conn.execute(
                """
                UPDATE resumable_proof_uploads
                SET upload_offset = ?,
                    state = 'AI_VALIDATION_PENDING',
                    analysis_stage = 'WAITING_FOR_SERVER_ACK',
                    server_acknowledgement = ?,
                    ai_validation_status = 'AI_VALIDATION_PENDING',
                    stalled_since = '',
                    final_file_path = ?,
                    updated_at = ?
                WHERE submission_id = ?
                """,
                (actual_size, ack, final_path, now_iso, submission_id),
            )
            conn.commit()
            conn.close()

        if async_validation:
            threading.Thread(
                target=self._run_server_side_validation,
                args=(submission_id, file_bytes),
                daemon=True,
                name=f"ServerProofValidate-{submission_id[:12]}",
            ).start()
        else:
            self._run_server_side_validation(submission_id, file_bytes)

        updated = self.get_submission(submission_id)
        return {
            "success": True,
            "acknowledged": True,
            "submission_id": submission_id,
            "batch_id": (updated or record).get("batch_id", submission_id),
            "evidence_id": (updated or record).get("evidence_id", f"ev_{submission_id}"),
            "state": updated["state"] if updated else "AI_VALIDATION_PENDING",
            "analysis_stage": updated["analysis_stage"] if updated else "WAITING_FOR_SERVER_ACK",
            "server_acknowledgement": ack,
            "sha256_verified": True,
            "record": updated,
        }

    def _run_server_side_validation(self, submission_id: str, file_bytes: Optional[bytes] = None) -> Dict[str, Any]:
        with self._lock:
            if submission_id in self._validating:
                return self.get_submission(submission_id) or {}
            self._validating.add(submission_id)
        try:
            return self._validate_submission_once(submission_id, file_bytes)
        finally:
            with self._lock:
                self._validating.discard(submission_id)

    def _update_analysis_stage(self, submission_id: str, analysis_stage: str, state: Optional[str] = None) -> None:
        if analysis_stage not in self.ANALYSIS_STAGES:
            return
        with self._lock:
            conn = get_connection()
            if state:
                conn.execute(
                    """
                    UPDATE resumable_proof_uploads
                    SET analysis_stage = ?, state = ?, updated_at = ?
                    WHERE submission_id = ?
                    """,
                    (analysis_stage, state, self._now_iso(), submission_id),
                )
            else:
                conn.execute(
                    """
                    UPDATE resumable_proof_uploads
                    SET analysis_stage = ?, updated_at = ?
                    WHERE submission_id = ?
                    """,
                    (analysis_stage, self._now_iso(), submission_id),
                )
            conn.commit()
            conn.close()

    def mark_stalled(self, submission_id: str, reason: str = "Transfer stalled — retrying") -> Optional[Dict[str, Any]]:
        if not submission_id:
            return None
        now_iso = self._now_iso()
        with self._lock:
            conn = get_connection()
            conn.execute(
                """
                UPDATE resumable_proof_uploads
                SET state = 'UPLOAD_RETRY_PENDING',
                    stalled_since = COALESCE(NULLIF(stalled_since, ''), ?),
                    last_upload_error = ?,
                    analysis_stage = 'UPLOADING_IMAGES',
                    updated_at = ?
                WHERE submission_id = ?
                  AND state IN ('CREATED', 'QUEUED', 'UPLOADING', 'UPLOAD_PAUSED', 'UPLOAD_RETRY_PENDING')
                """,
                (now_iso, reason, now_iso, submission_id),
            )
            conn.commit()
            conn.close()
        return self.get_submission(submission_id)

    def confirm_points_ledger_commit(
        self,
        submission_id: str,
        points_awarded: int,
        transaction_status: str = "CREDITED",
    ) -> Optional[Dict[str, Any]]:
        if not submission_id:
            return None
        now_iso = self._now_iso()
        with self._lock:
            conn = get_connection()
            conn.execute(
                """
                UPDATE resumable_proof_uploads
                SET state = 'COMPLETED',
                    points_awarded = ?,
                    points_transaction_status = ?,
                    analysis_stage = 'COMPLETED',
                    updated_at = ?
                WHERE submission_id = ?
                """,
                (max(0, int(points_awarded)), transaction_status, now_iso, submission_id),
            )
            conn.commit()
            conn.close()
        return self.get_submission(submission_id)

    def get_batch_progress(self, batch_id: str) -> Dict[str, Any]:
        if not batch_id:
            return {
                "batch_id": "",
                "total_images": 0,
                "uploaded_images": 0,
                "remaining_images": 0,
                "total_bytes": 0,
                "uploaded_bytes": 0,
                "overall_percent": 0,
                "analysis_stage": "UPLOADING_IMAGES",
                "items": [],
            }
        with self._lock:
            conn = get_connection()
            cur = conn.cursor()
            cur.execute(
                """
                SELECT * FROM resumable_proof_uploads
                WHERE batch_id = ? OR submission_id = ?
                ORDER BY image_index ASC, created_at ASC
                """,
                (batch_id, batch_id),
            )
            items = [self._row_to_dict(r) for r in cur.fetchall()]
            conn.close()

        uploaded_states = {
            "UPLOADED", "SERVER_PROCESSING", "AI_VALIDATION_PENDING",
            "AI_VALIDATING", "APPROVED", "REJECTED", "MANUAL_REVIEW", "COMPLETED",
        }
        total_images = len(items)
        uploaded_images = sum(1 for item in items if item["state"] in uploaded_states)
        remaining_images = max(0, total_images - uploaded_images)
        total_bytes = sum(max(0, int(item["file_size"])) for item in items)
        uploaded_bytes = sum(
            max(0, int(item["file_size"])) if item["state"] in uploaded_states
            else max(0, min(int(item["upload_offset"]), int(item["file_size"])))
            for item in items
        )
        overall_percent = (
            max(0, min(100, int((uploaded_bytes * 100) // total_bytes)))
            if total_bytes > 0
            else (100 if total_images > 0 and remaining_images == 0 else 0)
        )
        stage_order = {s: idx for idx, s in enumerate(self.ANALYSIS_STAGES)}
        if not items:
            batch_stage = "UPLOADING_IMAGES"
        elif remaining_images > 0:
            batch_stage = "UPLOADING_IMAGES"
        else:
            batch_stage = min(
                (item["analysis_stage"] for item in items),
                key=lambda s: stage_order.get(s, 0),
            )
        return {
            "batch_id": batch_id,
            "total_images": total_images,
            "uploaded_images": uploaded_images,
            "remaining_images": remaining_images,
            "total_bytes": total_bytes,
            "uploaded_bytes": uploaded_bytes,
            "overall_percent": overall_percent,
            "analysis_stage": batch_stage,
            "items": items,
        }

    def _validate_submission_once(self, submission_id: str, file_bytes: Optional[bytes] = None) -> Dict[str, Any]:
        """
        Runs AI validation on the server using `ai_health_coordinator` (Taufa AI primary ->
        Official OpenAI API fallback) and updates the submission record + points transaction.
        """
        record = self.get_submission(submission_id)
        if not record:
            return {}

        with self._lock:
            conn = get_connection()
            conn.execute(
                """
                UPDATE resumable_proof_uploads
                SET state = 'AI_VALIDATING',
                    ai_validation_status = 'AI_VALIDATING',
                    analysis_stage = 'GEMMA_GEMINI_ANALYSIS',
                    updated_at = ?
                WHERE submission_id = ?
                """,
                (self._now_iso(), submission_id),
            )
            conn.commit()
            conn.close()

        if file_bytes is None:
            fpath = record.get("final_file_path") or ""
            if fpath and os.path.exists(fpath):
                with open(fpath, "rb") as f:
                    file_bytes = f.read()
            else:
                file_bytes = b""

        task_type = str(record.get("task_type") or "HOURLY").upper()
        category = str(record.get("category") or "STUDY").upper()
        description = str(record.get("description") or "Completed scheduled study activity")
        if len(description.strip()) < 6:
            description = f"Completed {category} session ({description.strip() or 'verified evidence'})"

        try:
            if task_type == "HOURLY":
                val_res = ai_health_coordinator.validate_hourly_submission_with_fallback(
                    submission_id=submission_id,
                    category=category,
                    description=description,
                    images=[file_bytes],
                    schedule_context=f"Activity {record.get('activity_id')}: {category}",
                    task_type="HOURLY",
                    filenames=[record.get("filename") or "evidence.jpg"],
                )
                # Multi-image consistency stage when part of a batch
                batch_id = record.get("batch_id") or submission_id
                if int(record.get("total_images") or 1) > 1 or batch_id != submission_id:
                    self._update_analysis_stage(submission_id, "MULTI_IMAGE_CONSISTENCY_CHECKING")

                self._update_analysis_stage(submission_id, "DATABASE_SAVE")

                if val_res.validator_status in ("UNCONFIGURED", "FAILED_RETRYABLE", "DISABLED"):
                    new_state = "AI_VALIDATION_PENDING"
                    ai_status = "PENDING_VALIDATION"
                    pts = 0
                    pts_tx = "PENDING_AI_RECOVERY"
                    reason = val_res.reason or "AI provider temporarily unavailable; queued for retry."
                    provider = val_res.validation_provider or "UNAVAILABLE"
                    score = None
                    final_stage = "GEMMA_GEMINI_ANALYSIS"
                elif val_res.is_valid and val_res.qualifies_for_points and (val_res.score or 0) > 0:
                    pts = int(val_res.score or 0)
                    score = pts
                    new_state = "APPROVED"
                    ai_status = "APPROVED"
                    # A model verdict is not a committed score event. The canonical
                    # proof-approval transaction must reconcile this evidence first.
                    pts_tx = "PENDING_LEDGER_COMMIT"
                    pts = 0
                    reason = val_res.reason or f"AI approved ({score}/8); canonical ledger reconciliation pending."
                    provider = val_res.validation_provider or "TAUFA_AI"
                    final_stage = "POINTS_LEDGER_PROCESSING"
                elif val_res.validator_status in ("REVIEW_REQUIRED", "NEEDS_REVIEW", "AWAITING_APPROVAL"):
                    pts = 0
                    score = val_res.score
                    new_state = "MANUAL_REVIEW"
                    ai_status = "MANUAL_REVIEW"
                    pts_tx = "PENDING_REVIEW"
                    reason = val_res.reason or "Flagged for manual review"
                    provider = val_res.validation_provider or "TAUFA_AI"
                    final_stage = "COMPLETED"
                else:
                    pts = 0
                    score = int(val_res.score or 0)
                    new_state = "REJECTED"
                    ai_status = "REJECTED"
                    pts_tx = "ZERO_POINTS_COMMITTED"
                    reason = val_res.reason or "Evidence rejected (0 pts)"
                    provider = val_res.validation_provider or "TAUFA_AI"
                    final_stage = "COMPLETED"
            else:
                # Storing an image alone cannot establish physical task completion.
                self._update_analysis_stage(submission_id, "DATABASE_SAVE")
                pts = 0
                score = None
                new_state = "MANUAL_REVIEW"
                ai_status = "MANUAL_REVIEW"
                pts_tx = "PENDING_REVIEW"
                reason = f"{task_type} evidence retained; requires the canonical task verification workflow."
                provider = "TASK_VERIFICATION_REQUIRED"
                final_stage = "COMPLETED"

            with self._lock:
                conn = get_connection()
                conn.execute(
                    """
                    UPDATE resumable_proof_uploads
                    SET state = ?,
                        ai_validation_status = ?,
                        ai_provider = ?,
                        ai_score = ?,
                        ai_reason = ?,
                        points_awarded = ?,
                        points_transaction_status = ?,
                        analysis_stage = ?,
                        updated_at = ?
                    WHERE submission_id = ?
                    """,
                    (
                        new_state,
                        ai_status,
                        provider,
                        score,
                        reason,
                        pts,
                        pts_tx,
                        final_stage,
                        self._now_iso(),
                        submission_id,
                    ),
                )
                conn.commit()
                conn.close()
        except Exception as exc:
            logger.error("Server-side AI validation error for %s: %s", submission_id, exc)
            with self._lock:
                conn = get_connection()
                conn.execute(
                    """
                    UPDATE resumable_proof_uploads
                    SET state = 'AI_VALIDATION_PENDING',
                        ai_validation_status = 'PENDING_VALIDATION',
                        ai_reason = ?,
                        points_transaction_status = 'PENDING_AI_RECOVERY',
                        analysis_stage = 'GEMMA_GEMINI_ANALYSIS',
                        updated_at = ?
                    WHERE submission_id = ?
                    """,
                    (f"Server validation deferred: {exc}", self._now_iso(), submission_id),
                )
                conn.commit()
                conn.close()

        return self.get_submission(submission_id) or {}

    def reconcile_submissions(self, submission_ids: Any = None) -> Dict[str, Any]:
        """
        Returns authoritative server states for a list of `submission_ids` (or recent uploads)
        so the Android APK can reconcile any pending/uploading/validating items upon resume.
        Also retries any items stuck in `AI_VALIDATION_PENDING` if an AI provider is now healthy.
        """
        if isinstance(submission_ids, dict):
            submission_ids = submission_ids.get("submission_ids") or []
        with self._lock:
            conn = get_connection()
            cur = conn.cursor()
            if submission_ids:
                placeholders = ",".join(["?"] * len(submission_ids))
                cur.execute(
                    f"SELECT * FROM resumable_proof_uploads WHERE submission_id IN ({placeholders}) ORDER BY updated_at DESC",
                    tuple(submission_ids),
                )
            else:
                cur.execute(
                    "SELECT * FROM resumable_proof_uploads ORDER BY updated_at DESC LIMIT 50"
                )
            rows = [self._row_to_dict(r) for r in cur.fetchall()]
            conn.close()

        # Opportunistically retry any AI_VALIDATION_PENDING items if AI provider is healthy
        health = ai_health_coordinator.get_health_status(refresh_if_stale=False)
        if health.get("active_provider") in ("TAUFA_AI", "OPENAI_FALLBACK"):
            for r in rows:
                if r.get("state") == "AI_VALIDATION_PENDING":
                    threading.Thread(
                        target=self._run_server_side_validation,
                        args=(r["submission_id"], None),
                        daemon=True,
                    ).start()

        batch_ids = []
        seen_batches = set()
        for r in rows:
            bid = r.get("batch_id") or r.get("submission_id")
            if bid and bid not in seen_batches:
                seen_batches.add(bid)
                batch_ids.append(bid)
        batch_summaries = [self.get_batch_progress(bid) for bid in batch_ids]

        return {
            "success": True,
            "submissions": rows,
            "count": len(rows),
            "batch_summaries": batch_summaries,
            "ai_health": health,
        }


resumable_upload_service = ResumableUploadService()
