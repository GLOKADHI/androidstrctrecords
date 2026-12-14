"""Lightweight Windows Supabase REST/RPC bidirectional synchronization client."""

from __future__ import annotations

import json
import logging
import os
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from typing import Any, Callable, Dict, List, Optional
from zoneinfo import ZoneInfo

logger = logging.getLogger("StrictRecords.SupabaseSyncClient")

IST_TZ = ZoneInfo("Asia/Kolkata")


def ist_today() -> str:
    """Return current calendar date in Asia/Kolkata (YYYY-MM-DD)."""
    return datetime.now(IST_TZ).strftime("%Y-%m-%d")


def utc_now_iso() -> str:
    """Return current UTC timestamp in ISO-8601 format."""
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


class WindowsSupabaseSyncClient:
    """Authoritative sync client between local SQLite DB and Supabase Postgres."""

    def __init__(
        self,
        db: Any,
        *,
        url: Optional[str] = None,
        anon_key: Optional[str] = None,
        access_token: Optional[str] = None,
        device_id: str = "windows_pc",
        user_id: str = "user_lok",
        should_defer_fn: Optional[Callable[[], bool]] = None,
    ):
        self.db = db
        self.override_url = url
        self.override_anon_key = anon_key
        self.override_access_token = access_token
        self.device_id = device_id
        self.user_id = user_id
        self.should_defer_fn = should_defer_fn or (lambda: False)
        self._lock = threading.Lock()
        self._stop_event = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self.last_sync_at: Optional[str] = None
        self.last_error: Optional[str] = None
        self.last_pulled_version: int = 0
        self._ensure_schema()

    def _ensure_schema(self) -> None:
        try:
            with self.db._connect() as conn:
                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS windows_supabase_sync_state (
                        state_key TEXT PRIMARY KEY,
                        state_value TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    )
                    """
                )
                row = conn.execute(
                    "SELECT state_value FROM windows_supabase_sync_state WHERE state_key = 'last_pulled_version'"
                ).fetchone()
                if row:
                    self.last_pulled_version = int(row[0] or 0)
        except Exception:
            pass

    def _get_credentials(self) -> Dict[str, str]:
        cfg = {}
        try:
            if hasattr(self.db, "read_system_config"):
                cfg = self.db.read_system_config() or {}
        except Exception:
            cfg = {}
        url = (self.override_url or cfg.get("supabase_url") or os.environ.get("SUPABASE_URL") or "").strip().rstrip("/")
        key = (self.override_anon_key or cfg.get("supabase_anon_key") or os.environ.get("SUPABASE_ANON_KEY") or "").strip()
        token = (
            self.override_access_token
            or cfg.get("supabase_access_token")
            or os.environ.get("SUPABASE_ACCESS_TOKEN")
            or key
        ).strip()
        return {"url": url, "anon_key": key, "access_token": token}

    def is_configured(self) -> bool:
        creds = self._get_credentials()
        return bool(creds["url"].startswith("https://") and creds["anon_key"] and creds["access_token"])

    def _request_json(
        self,
        method: str,
        path: str,
        payload: Optional[Any] = None,
        extra_headers: Optional[Dict[str, str]] = None,
        timeout: float = 12.0,
    ) -> Optional[Any]:
        creds = self._get_credentials()
        if not (creds["url"] and creds["anon_key"] and creds["access_token"]):
            return None
        headers = {
            "Content-Type": "application/json; charset=UTF-8",
            "apikey": creds["anon_key"],
            "Authorization": f"Bearer {creds['access_token']}",
        }
        if extra_headers:
            headers.update(extra_headers)
        data = json.dumps(payload).encode("utf-8") if payload is not None else None
        req = urllib.request.Request(f"{creds['url']}{path}", data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw) if raw.strip() else {}
        except urllib.error.HTTPError as exc:
            err_text = exc.read().decode("utf-8", errors="replace")[:300]
            self.last_error = f"HTTP {exc.code}: {err_text}"
            logger.warning("Supabase %s %s failed: %s", method, path, self.last_error)
            return None
        except Exception as exc:
            self.last_error = str(exc)
            logger.debug("Supabase %s %s unreachable: %s", method, path, exc)
            return None

    def push_session_notes(self, session_id: Optional[str] = None) -> int:
        if not self.is_configured():
            return 0
        pushed = 0
        try:
            notes = self.db.list_session_notes(session_id=session_id) if hasattr(self.db, "list_session_notes") else []
            for note in notes[:30]:
                payload = {
                    "note_id": note.get("note_id"),
                    "user_id": note.get("user_id") or self.user_id,
                    "session_id": note.get("session_id") or "session_default",
                    "device_id": note.get("device_id") or self.device_id,
                    "hourly_slot_id": note.get("hourly_slot_id") or "",
                    "subject": note.get("subject") or "General Study",
                    "title": note.get("title") or "Study Notes",
                    "content_md": note.get("content_md") or "",
                    "include_in_evidence": bool(note.get("include_in_evidence", 1)),
                    "sync_status": "SYNCED",
                    "updated_at": utc_now_iso(),
                }
                res = self._request_json(
                    "POST",
                    "/rest/v1/strict_session_notes?on_conflict=note_id",
                    payload=payload,
                    extra_headers={"Prefer": "resolution=merge-duplicates,return=minimal"},
                )
                if res is not None:
                    pushed += 1
        except Exception as exc:
            logger.debug("push_session_notes error: %s", exc)
        return pushed

    def push_note_snapshots(self, session_id: Optional[str] = None) -> int:
        if not self.is_configured():
            return 0
        pushed = 0
        try:
            snaps = self.db.list_note_snapshots(session_id=session_id) if hasattr(self.db, "list_note_snapshots") else []
            for snap in snaps[:40]:
                ev_json = snap.get("ai_evaluation_json") or snap.get("evaluation_json")
                if isinstance(ev_json, str):
                    try:
                        ev_json = json.loads(ev_json)
                    except Exception:
                        ev_json = {}
                payload = {
                    "snapshot_id": snap.get("snapshot_id"),
                    "note_id": snap.get("note_id"),
                    "user_id": snap.get("user_id") or self.user_id,
                    "session_id": snap.get("session_id") or "",
                    "hourly_slot_id": snap.get("hourly_slot_id") or "",
                    "evidence_id": snap.get("evidence_id") or "",
                    "revision_id": int(snap.get("revision_id") or 1),
                    "content_md": snap.get("content_md") or "",
                    "sha256_hash": snap.get("sha256_hash") or "",
                    "ai_evaluation_status": snap.get("ai_evaluation_status") or "",
                    "ai_evaluation": ev_json if isinstance(ev_json, dict) else {},
                    "created_at": snap.get("created_at") or utc_now_iso(),
                }
                res = self._request_json(
                    "POST",
                    "/rest/v1/strict_session_note_snapshots?on_conflict=snapshot_id",
                    payload=payload,
                    extra_headers={"Prefer": "resolution=merge-duplicates,return=minimal"},
                )
                if res is not None:
                    pushed += 1
        except Exception as exc:
            logger.debug("push_note_snapshots error: %s", exc)
        return pushed

    def pull_delta_changes(self) -> Dict[str, Any]:
        if not self.is_configured():
            return {"success": False, "configured": False}
        resp = self._request_json(
            "POST",
            "/rest/v1/rpc/sync_pull_changes",
            payload={
                "p_device_id": self.device_id,
                "p_since_version": self.last_pulled_version,
                "p_limit": 200,
            },
        )
        if not isinstance(resp, dict):
            return {"success": False, "configured": True, "error": self.last_error}
        latest_ver = int(resp.get("latest_version") or self.last_pulled_version)
        if latest_ver > self.last_pulled_version:
            self.last_pulled_version = latest_ver
            try:
                with self.db._connect() as conn:
                    conn.execute(
                        """
                        INSERT INTO windows_supabase_sync_state (state_key, state_value, updated_at)
                        VALUES ('last_pulled_version', ?, ?)
                        ON CONFLICT(state_key) DO UPDATE SET state_value=excluded.state_value, updated_at=excluded.updated_at
                        """,
                        (str(latest_ver), utc_now_iso()),
                    )
            except Exception:
                pass
        return {"success": True, "configured": True, "latest_version": latest_ver, "changes": resp.get("changes", {})}

    def sync_once(self) -> Dict[str, Any]:
        if not self.is_configured():
            return {"success": False, "configured": False, "message": "Supabase not configured"}
        notes_pushed = self.push_session_notes()
        snaps_pushed = self.push_note_snapshots()
        pull_res = self.pull_delta_changes()
        self.last_sync_at = utc_now_iso()
        return {
            "success": bool(pull_res.get("success")),
            "configured": True,
            "notes_pushed": notes_pushed,
            "snapshots_pushed": snaps_pushed,
            "latest_version": pull_res.get("latest_version", self.last_pulled_version),
            "last_sync_at": self.last_sync_at,
            "ist_date": ist_today(),
        }

    def get_status(self) -> Dict[str, Any]:
        return {
            "configured": self.is_configured(),
            "device_id": self.device_id,
            "last_pulled_version": self.last_pulled_version,
            "last_sync_at": self.last_sync_at,
            "last_error": self.last_error,
            "ist_date": ist_today(),
        }

    def start(self, interval_sec: float = 60.0) -> None:
        with self._lock:
            if self._thread and self._thread.is_alive():
                return
            self._stop_event.clear()
            self._thread = threading.Thread(
                target=self._loop,
                args=(max(15.0, float(interval_sec)),),
                daemon=True,
                name="WindowsSupabaseSync",
            )
            self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._thread and self._thread.is_alive():
            self._thread.join(timeout=2.0)

    def _loop(self, interval_sec: float) -> None:
        while not self._stop_event.wait(interval_sec):
            try:
                if self.should_defer_fn():
                    continue
                if self.is_configured():
                    self.sync_once()
            except Exception as exc:
                logger.debug("WindowsSupabaseSync loop error: %s", exc)
