"""StrictRecords Windows/Backend Firebase Cloud Firestore bidirectional synchronization client."""

from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from typing import Any, Callable, Dict, List, Optional
from zoneinfo import ZoneInfo

logger = logging.getLogger("StrictRecords.FirebaseSyncClient")

IST_TZ = ZoneInfo("Asia/Kolkata")


def ist_today() -> str:
    """Return current calendar date in Asia/Kolkata (YYYY-MM-DD)."""
    return datetime.now(IST_TZ).strftime("%Y-%m-%d")


def utc_now_iso() -> str:
    """Return current UTC timestamp in ISO-8601 format."""
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def sanitize_doc_id(raw: str) -> str:
    clean = re.sub(r"\s+", "_", (raw or "").strip().replace("/", "_"))
    if not clean or clean in {".", ".."}:
        return f"doc_{int(time.time() * 1000)}"
    return clean[:240]


def to_firestore_value(value: Any) -> Dict[str, Any]:
    if value is None:
        return {"nullValue": None}
    if isinstance(value, bool):
        return {"booleanValue": value}
    if isinstance(value, int):
        return {"integerValue": str(value)}
    if isinstance(value, float):
        return {"doubleValue": value}
    if isinstance(value, dict):
        return {"mapValue": {"fields": {str(k): to_firestore_value(v) for k, v in value.items()}}}
    if isinstance(value, (list, tuple)):
        return {"arrayValue": {"values": [to_firestore_value(v) for v in value]}}
    return {"stringValue": str(value)}


def to_firestore_fields(data: Dict[str, Any]) -> Dict[str, Any]:
    return {str(k): to_firestore_value(v) for k, v in data.items()}


def from_firestore_value(val_obj: Any) -> Any:
    if not isinstance(val_obj, dict):
        return val_obj
    if "nullValue" in val_obj:
        return None
    if "booleanValue" in val_obj:
        return bool(val_obj["booleanValue"])
    if "integerValue" in val_obj:
        try:
            return int(val_obj["integerValue"])
        except Exception:
            return 0
    if "doubleValue" in val_obj:
        try:
            return float(val_obj["doubleValue"])
        except Exception:
            return 0.0
    if "stringValue" in val_obj:
        return str(val_obj["stringValue"])
    if "timestampValue" in val_obj:
        return str(val_obj["timestampValue"])
    if "mapValue" in val_obj:
        fields = (val_obj.get("mapValue") or {}).get("fields") or {}
        return {str(k): from_firestore_value(v) for k, v in fields.items()}
    if "arrayValue" in val_obj:
        vals = (val_obj.get("arrayValue") or {}).get("values") or []
        return [from_firestore_value(v) for v in vals]
    return None


def from_firestore_document(doc: Dict[str, Any]) -> Dict[str, Any]:
    fields = doc.get("fields") or {}
    parsed = {str(k): from_firestore_value(v) for k, v in fields.items()}
    name = str(doc.get("name") or "")
    if name and "entity_key" not in parsed:
        parsed["entity_key"] = name.rsplit("/", 1)[-1]
    return parsed


class WindowsFirebaseSyncClient:
    """Authoritative sync client between local Windows SQLite DB and Firebase Cloud Firestore."""

    DEFAULT_COLLECTIONS = (
        "user_settings",
        "schedules",
        "evidence",
        "points_transactions",
        "strict_sessions",
        "rewards",
        "family_mode",
        "device_heartbeats",
        "verified_places",
        "health_domain_records",
    )

    def __init__(
        self,
        db: Any,
        *,
        project_id: Optional[str] = None,
        api_key: Optional[str] = None,
        app_id: Optional[str] = None,
        workspace_id: Optional[str] = None,
        id_token: Optional[str] = None,
        refresh_token: Optional[str] = None,
        device_id: str = "windows_pc",
        user_id: str = "user_lok",
        should_defer_fn: Optional[Callable[[], bool]] = None,
    ):
        self.db = db
        self.override_project_id = project_id
        self.override_api_key = api_key
        self.override_app_id = app_id
        self.override_workspace_id = workspace_id
        self.override_id_token = id_token
        self.override_refresh_token = refresh_token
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
        if self.db is not None and not self.override_id_token:
            try:
                from core.firebase_desktop_auth import FirebaseDesktopAuthManager
                dm = FirebaseDesktopAuthManager(db=self.db)
                dm.restore_session(online=False)
                creds = dm.get_status()
                if dm.session and dm.session.uid:
                    dm._bridge_session_to_sync_state(dm.session)
                    self.user_id = dm.session.uid
            except Exception:
                pass

    def _ensure_schema(self) -> None:
        try:
            with self.db._connect() as conn:
                conn.execute(
                    """
                    CREATE TABLE IF NOT EXISTS windows_firebase_sync_state (
                        state_key TEXT PRIMARY KEY,
                        state_value TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    )
                    """
                )
                row = conn.execute(
                    "SELECT state_value FROM windows_firebase_sync_state WHERE state_key = 'last_pulled_version'"
                ).fetchone()
                if row:
                    self.last_pulled_version = int(row[0] or 0)
        except Exception:
            pass

    def _read_cfg(self) -> Dict[str, Any]:
        try:
            if hasattr(self.db, "read_system_config"):
                return self.db.read_system_config() or {}
        except Exception:
            pass
        return {}

    def _save_state_kv(self, key: str, value: str, *, conn: Optional[Any] = None) -> None:
        sql = """
            INSERT INTO windows_firebase_sync_state (state_key, state_value, updated_at)
            VALUES (?, ?, ?)
            ON CONFLICT(state_key) DO UPDATE SET state_value=excluded.state_value, updated_at=excluded.updated_at
        """
        args = (key, str(value), utc_now_iso())
        try:
            if conn is not None:
                conn.execute(sql, args)
            else:
                with self.db._connect() as owned_conn:
                    owned_conn.execute(sql, args)
        except Exception:
            pass

    def _read_state_kv(self, key: str, default: str = "") -> str:
        try:
            with self.db._connect() as conn:
                row = conn.execute(
                    "SELECT state_value FROM windows_firebase_sync_state WHERE state_key = ?",
                    (key,),
                ).fetchone()
                if row and row[0] is not None:
                    return str(row[0])
        except Exception:
            pass
        return default

    def _get_credentials(self) -> Dict[str, str]:
        cfg = self._read_cfg()
        project_id = (
            self.override_project_id
            or self._read_state_kv("firebase_project_id")
            or cfg.get("firebase_project_id")
            or os.environ.get("FIREBASE_PROJECT_ID")
            or ""
        ).strip()
        api_key = (
            self.override_api_key
            or self._read_state_kv("firebase_api_key")
            or cfg.get("firebase_api_key")
            or os.environ.get("FIREBASE_API_KEY")
            or ""
        ).strip()
        app_id = (
            self.override_app_id
            or self._read_state_kv("firebase_app_id")
            or cfg.get("firebase_app_id")
            or os.environ.get("FIREBASE_APP_ID")
            or ""
        ).strip()
        workspace_id = (
            self.override_workspace_id
            or self._read_state_kv("firebase_workspace_id")
            or cfg.get("firebase_workspace_id")
            or os.environ.get("FIREBASE_WORKSPACE_ID")
            or self.user_id
            or "user_lok"
        ).strip()
        id_token = (
            self.override_id_token
            or self._read_state_kv("firebase_id_token")
            or os.environ.get("FIREBASE_ID_TOKEN")
            or ""
        ).strip()
        refresh_token = (
            self.override_refresh_token
            or self._read_state_kv("firebase_refresh_token")
            or os.environ.get("FIREBASE_REFRESH_TOKEN")
            or ""
        ).strip()
        storage_bucket = (
            self._read_state_kv("firebase_storage_bucket")
            or cfg.get("firebase_storage_bucket")
            or os.environ.get("FIREBASE_STORAGE_BUCKET")
            or (f"{project_id}.firebasestorage.app" if project_id else "")
        ).strip()
        return {
            "project_id": project_id,
            "api_key": api_key,
            "app_id": app_id,
            "storage_bucket": storage_bucket,
            "workspace_id": sanitize_doc_id(workspace_id),
            "id_token": id_token,
            "refresh_token": refresh_token,
            "uid": self._read_state_kv("firebase_uid", ""),
            "email": self._read_state_kv("firebase_email", ""),
            "is_anonymous": self._read_state_kv("firebase_is_anonymous", "0") == "1",
        }

    def seed_from_bundled_config(self, config_path: Optional[str] = None) -> bool:
        """Auto-populate Firebase project Web config from bundled JSON when unconfigured."""
        if self.is_configured():
            return True
        path = config_path or os.path.join(os.path.dirname(os.path.abspath(__file__)), "firebase_client_config.json")
        if not os.path.isfile(path):
            return False
        try:
            with open(path, "r", encoding="utf-8") as fh:
                data = json.load(fh)
            pid = str(data.get("project_id") or "").strip()
            api_key = str(data.get("api_key") or "").strip()
            app_id = str(data.get("app_id") or "").strip()
            bucket = str(data.get("storage_bucket") or "").strip()
            if pid and api_key:
                self._save_state_kv("firebase_project_id", pid)
                self._save_state_kv("firebase_api_key", api_key)
                if app_id:
                    self._save_state_kv("firebase_app_id", app_id)
                if bucket:
                    self._save_state_kv("firebase_storage_bucket", bucket)
                if not self._read_state_kv("firebase_workspace_id"):
                    self._save_state_kv("firebase_workspace_id", sanitize_doc_id(self.user_id))
                return True
        except Exception as exc:
            logger.debug("seed_from_bundled_config failed: %s", exc)
        return False

    def is_configured(self) -> bool:
        creds = self._get_credentials()
        return bool(creds["project_id"] and creds["api_key"])

    @property
    def configured(self) -> bool:
        return self.is_configured()

    def configure(
        self,
        *,
        project_id: str,
        api_key: str,
        app_id: str = "",
        storage_bucket: str = "",
        workspace_id: str = "user_lok",
        email: str = "",
        password: str = "",
    ) -> Dict[str, Any]:
        clean_pid = project_id.strip()
        clean_key = api_key.strip()
        if not clean_pid or not clean_key:
            return {"success": False, "error": "project_id and api_key are required"}

        self._save_state_kv("firebase_project_id", clean_pid)
        self._save_state_kv("firebase_api_key", clean_key)
        self._save_state_kv("firebase_app_id", app_id.strip())
        if storage_bucket.strip():
            self._save_state_kv("firebase_storage_bucket", storage_bucket.strip())
        self._save_state_kv("firebase_workspace_id", sanitize_doc_id(workspace_id or self.user_id))
        if email.strip():
            self._save_state_kv("firebase_email", email.strip())

        if email.strip() and password:
            auth_res = self.sign_in_with_password(email.strip(), password)
            if not auth_res.get("success"):
                return auth_res

        return {"success": True, "configured": self.is_configured(), **self.get_status()}

    def _auth_request(self, action: str, payload: Dict[str, Any], *, is_anonymous: bool = False) -> Dict[str, Any]:
        creds = self._get_credentials()
        if not creds["api_key"]:
            return {"success": False, "error": "Firebase api_key not configured"}
        url = f"https://identitytoolkit.googleapis.com/v1/accounts:{action}?key={urllib.parse.quote(creds['api_key'])}"
        body = json.dumps(payload).encode("utf-8")
        req = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"}, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=12.0) as resp:
                data = json.loads(resp.read().decode("utf-8"))
                id_tok = str(data.get("idToken") or "")
                ref_tok = str(data.get("refreshToken") or "")
                uid = str(data.get("localId") or "")
                user_email = str(data.get("email") or "")
                exp_sec = int(data.get("expiresIn") or 3600)
                if id_tok:
                    self._save_state_kv("firebase_id_token", id_tok)
                    self._save_state_kv("firebase_token_expires_ms", str(int(time.time() * 1000) + exp_sec * 1000))
                if ref_tok:
                    self._save_state_kv("firebase_refresh_token", ref_tok)
                if uid:
                    prev_anon = self._read_state_kv("firebase_is_anonymous", "0") == "1"
                    self._save_state_kv("firebase_uid", uid)
                    cur_ws = self._read_state_kv("firebase_workspace_id", "")
                    if not cur_ws or cur_ws == "user_lok" or (not is_anonymous and prev_anon):
                        self._save_state_kv("firebase_workspace_id", sanitize_doc_id(uid))
                    if not is_anonymous:
                        self.user_id = uid
                        try:
                            from core.firebase_desktop_auth import resolve_unified_identity_profile
                            resolve_unified_identity_profile(
                                self.db,
                                firebase_uid=uid,
                                email=user_email,
                                platform="WINDOWS",
                            )
                            if hasattr(self.db, "migrate_legacy_account_scope"):
                                self.db.migrate_legacy_account_scope(uid)
                        except Exception:
                            pass
                if user_email:
                    self._save_state_kv("firebase_email", user_email)
                self._save_state_kv("firebase_is_anonymous", "1" if is_anonymous else "0")
                self.last_error = None
                self.ensure_workspace_registered()
                return {"success": True, "uid": uid, "email": user_email, "is_anonymous": is_anonymous, "workspace_id": self._get_credentials()["workspace_id"]}
        except urllib.error.HTTPError as exc:
            err = exc.read().decode("utf-8", errors="replace")[:300]
            self.last_error = f"Firebase Auth HTTP {exc.code}: {err}"
            return {"success": False, "error": self.last_error}
        except Exception as exc:
            self.last_error = str(exc)
            return {"success": False, "error": self.last_error}

    def sign_in_with_password(self, email: str, password: str, *, create_if_missing: bool = False) -> Dict[str, Any]:
        res = self._auth_request(
            "signInWithPassword",
            {"email": email.strip(), "password": password, "returnSecureToken": True},
        )
        if not res.get("success") and create_if_missing:
            err = str(res.get("error") or "")
            if any(code in err for code in ("EMAIL_NOT_FOUND", "INVALID_LOGIN_CREDENTIALS")):
                sign_up_res = self.sign_up_with_password(email, password)
                if not sign_up_res.get("success") and "EMAIL_EXISTS" in str(sign_up_res.get("error") or ""):
                    return {
                        "success": False,
                        "error": f"Incorrect password for {email.strip()}. Check password or click Forgot Password.",
                    }
                return sign_up_res
        return res

    def sign_up_with_password(self, email: str, password: str) -> Dict[str, Any]:
        return self._auth_request(
            "signUp",
            {"email": email.strip(), "password": password, "returnSecureToken": True},
        )

    def send_password_reset(self, email: str) -> Dict[str, Any]:
        clean_email = (email or "").strip()
        if not clean_email or "@" not in clean_email:
            return {"success": False, "error": "Enter a valid email address first."}
        creds = self._get_credentials()
        if not creds["api_key"]:
            return {"success": False, "error": "Firebase api_key not configured"}
        url = f"https://identitytoolkit.googleapis.com/v1/accounts:sendOobCode?key={urllib.parse.quote(creds['api_key'])}"
        body = json.dumps({"requestType": "PASSWORD_RESET", "email": clean_email}).encode("utf-8")
        req = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"}, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=12.0) as resp:
                data = json.loads(resp.read().decode("utf-8"))
                return {"success": True, "email": str(data.get("email") or clean_email)}
        except urllib.error.HTTPError as exc:
            err_body = exc.read().decode("utf-8", errors="replace")
            try:
                err_msg = json.loads(err_body).get("error", {}).get("message", err_body)
            except Exception:
                err_msg = err_body
            return {"success": False, "error": str(err_msg)[:240]}
        except Exception as exc:
            return {"success": False, "error": str(exc)[:240]}

    def sign_in_anonymously(self) -> Dict[str, Any]:
        return self._auth_request("signUp", {"returnSecureToken": True}, is_anonymous=True)

    def sign_out(self) -> Dict[str, Any]:
        for k in ("firebase_id_token", "firebase_refresh_token", "firebase_token_expires_ms", "firebase_uid", "firebase_email", "firebase_is_anonymous"):
            self._save_state_kv(k, "")
        try:
            if not self.override_id_token:
                from core.firebase_desktop_auth import FirebaseDesktopAuthManager
                FirebaseDesktopAuthManager(db=self.db).sign_out()
        except Exception:
            pass
        return {"success": True, **self.get_status()}

    def ensure_workspace_registered(self) -> bool:
        if not self.is_configured():
            return False
        creds = self._get_credentials()
        if not (creds["id_token"] or creds["refresh_token"]):
            return False
        ws = creds["workspace_id"]
        owner_uid = creds["uid"] or ws
        payload = {
            "workspace_id": ws,
            "owner_uid": owner_uid,
            "display_name": (os.environ.get("COMPUTERNAME") or "StrictRecords Workspace")[:120],
            "active": True,
            "updated_at": utc_now_iso(),
            "server_version_ms": int(time.time() * 1000),
        }
        res = self._firestore_request(
            "PATCH",
            f"/workspaces/{urllib.parse.quote(ws)}",
            payload={"fields": to_firestore_fields(payload)},
        )
        return res is not None

    def register_member_uid(self, member_uid: str, device_name: str = "Android Companion") -> bool:
        clean_uid = sanitize_doc_id(member_uid)
        if not clean_uid or not self.is_configured():
            return False
        creds = self._get_credentials()
        ws = creds["workspace_id"]
        now_ms = int(time.time() * 1000)
        payload = {
            "uid": clean_uid,
            "member_uid": clean_uid,
            "workspace_id": ws,
            "role": "device",
            "device_name": str(device_name or "Android Companion")[:120],
            "active": True,
            "joined_at": utc_now_iso(),
            "joined_at_ms": now_ms,
            "updated_at": utc_now_iso(),
            "server_version_ms": now_ms,
        }
        res = self._firestore_request(
            "PATCH",
            f"/workspaces/{urllib.parse.quote(ws)}/members/{urllib.parse.quote(clean_uid)}",
            payload={"fields": to_firestore_fields(payload)},
        )
        return res is not None

    def create_cloud_pair_code(self, ttl_minutes: int = 15) -> Dict[str, Any]:
        if not self.is_configured():
            return {"success": False, "error": "Firebase not configured"}
        creds = self._get_credentials()
        if not (creds["id_token"] or creds["refresh_token"]):
            return {"success": False, "error": "Sign in on PC first to create a Cloud Pair Code"}
        import secrets
        alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        code = "".join(secrets.choice(alphabet) for _ in range(6))
        now_ms = int(time.time() * 1000)
        expires_ms = now_ms + max(5, min(1440, int(ttl_minutes))) * 60_000
        self.ensure_workspace_registered()
        payload = {
            "code": code,
            "workspace_id": creds["workspace_id"],
            "owner_uid": creds["uid"] or creds["workspace_id"],
            "device_name": (os.environ.get("COMPUTERNAME") or self.device_id)[:120],
            "role": "device",
            "used": False,
            "created_at": utc_now_iso(),
            "created_at_ms": now_ms,
            "expires_at_ms": expires_ms,
            "server_version_ms": now_ms,
        }
        res = self._firestore_request(
            "PATCH",
            f"/pair_codes/{code}",
            payload={"fields": to_firestore_fields(payload)},
        )
        if res is None:
            return {"success": False, "error": self.last_error or "Could not publish pair code"}
        self._save_state_kv("firebase_pair_code", code)
        self._save_state_kv("firebase_pair_code_expires_ms", str(expires_ms))
        return {"success": True, **payload}

    def _ensure_valid_id_token(self) -> str:
        creds = self._get_credentials()
        tok = creds["id_token"]
        ref_tok = creds["refresh_token"]
        exp_ms_raw = self._read_state_kv("firebase_token_expires_ms", "0")
        try:
            exp_ms = int(exp_ms_raw)
        except Exception:
            exp_ms = 0
        now_ms = int(time.time() * 1000)
        if tok and (exp_ms == 0 or exp_ms > now_ms + 60_000):
            return tok
        if ref_tok and creds["api_key"]:
            url = f"https://securetoken.googleapis.com/v1/token?key={urllib.parse.quote(creds['api_key'])}"
            form = urllib.parse.urlencode({"grant_type": "refresh_token", "refresh_token": ref_tok}).encode("utf-8")
            req = urllib.request.Request(
                url,
                data=form,
                headers={"Content-Type": "application/x-www-form-urlencoded"},
                method="POST",
            )
            try:
                with urllib.request.urlopen(req, timeout=12.0) as resp:
                    data = json.loads(resp.read().decode("utf-8"))
                    new_tok = str(data.get("id_token") or "")
                    new_ref = str(data.get("refresh_token") or ref_tok)
                    exp_s = int(data.get("expires_in") or 3600)
                    if new_tok:
                        self._save_state_kv("firebase_id_token", new_tok)
                        self._save_state_kv("firebase_refresh_token", new_ref)
                        self._save_state_kv("firebase_token_expires_ms", str(now_ms + exp_s * 1000))
                        return new_tok
            except Exception as exc:
                self.last_error = f"Firebase token refresh failed: {exc}"
        return tok

    def _firestore_request(
        self,
        method: str,
        relative_path: str,
        payload: Optional[Any] = None,
        timeout: float = 12.0,
    ) -> Optional[Any]:
        creds = self._get_credentials()
        if not creds["project_id"]:
            return None
        base = f"https://firestore.googleapis.com/v1/projects/{urllib.parse.quote(creds['project_id'])}/databases/(default)/documents"
        sep = "&" if "?" in relative_path else "?"
        url = f"{base}{relative_path}"
        if creds["api_key"]:
            url = f"{url}{sep}key={urllib.parse.quote(creds['api_key'])}"
        headers = {"Content-Type": "application/json; charset=UTF-8"}
        id_tok = self._ensure_valid_id_token()
        if id_tok:
            headers["Authorization"] = f"Bearer {id_tok}"
        data = json.dumps(payload).encode("utf-8") if payload is not None else None
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw) if raw.strip() else {}
        except urllib.error.HTTPError as exc:
            err_text = exc.read().decode("utf-8", errors="replace")[:300]
            self.last_error = f"HTTP {exc.code}: {err_text}"
            logger.warning("Firestore %s %s failed: %s", method, relative_path, self.last_error)
            return None
        except Exception as exc:
            self.last_error = str(exc)
            logger.debug("Firestore %s %s unreachable: %s", method, relative_path, exc)
            return None

    def _upsert_document(self, collection: str, doc_id: str, data: Dict[str, Any]) -> bool:
        creds = self._get_credentials()
        ws = creds["workspace_id"]
        clean_id = sanitize_doc_id(doc_id)
        enriched = dict(data)
        enriched.setdefault("entity_table", collection)
        enriched.setdefault("entity_key", doc_id)
        enriched.setdefault("source_device_id", self.device_id)
        enriched.setdefault("user_id", ws)
        enriched.setdefault("is_deleted", False)
        enriched["server_version_ms"] = int(time.time() * 1000)
        res = self._firestore_request(
            "PATCH",
            f"/workspaces/{urllib.parse.quote(ws)}/{urllib.parse.quote(collection)}/{urllib.parse.quote(clean_id)}",
            payload={"fields": to_firestore_fields(enriched)},
        )
        return res is not None

    def call_notification_function(self, name: str, data: Optional[Dict[str, Any]] = None) -> Dict[str, Any]:
        """Calls an authenticated Firebase callable; provider secrets never enter this client."""
        allowed = {
            "getNotificationSettings", "updateNotificationSettings", "getNotificationDeliveryStatus",
            "sendEmailVerificationCode", "sendSmsVerificationCode", "verifyNotificationContactCode",
            "optOutSmsNotifications", "recordNotificationOpen",
        }
        if name not in allowed:
            return {"success": False, "error": "Unsupported notification action"}
        creds = self._get_credentials()
        if not creds["project_id"]:
            return {"success": False, "configured": False, "error": "Firebase project not configured"}
        token = self._ensure_valid_id_token()
        if not token:
            return {"success": False, "configured": False, "error": "Sign in to Firebase on this Windows account first"}
        region = (os.environ.get("STRICTRECORDS_FIREBASE_FUNCTIONS_REGION") or "us-central1").strip()
        if not re.fullmatch(r"[a-z0-9-]{2,40}", region):
            return {"success": False, "error": "Invalid Firebase Functions region setting"}
        url = f"https://{region}-{urllib.parse.quote(creds['project_id'])}.cloudfunctions.net/{name}"
        payload = dict(data or {})
        payload.setdefault("workspace_id", creds["workspace_id"])
        req = urllib.request.Request(
            url,
            data=json.dumps({"data": payload}).encode("utf-8"),
            headers={"Content-Type": "application/json", "Authorization": f"Bearer {token}"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=18.0) as response:
                body = json.loads(response.read().decode("utf-8") or "{}")
            if isinstance(body.get("result"), dict):
                return {"success": True, "data": body["result"]}
            return {"success": False, "error": "Firebase callable returned an unexpected response"}
        except urllib.error.HTTPError as exc:
            try:
                body = json.loads(exc.read().decode("utf-8", errors="replace") or "{}")
                detail = body.get("error") or {}
                message = str(detail.get("message") or detail or "")
                code = str(detail.get("status") or exc.code)
            except Exception:
                message, code = "", str(exc.code)
            if exc.code == 404:
                message = "Firebase notification functions are not deployed yet"
            self.last_error = f"Callable {name} failed ({code})"
            return {"success": False, "error": message[:240] or "Notification function call failed", "code": code}
        except Exception as exc:
            self.last_error = f"Callable {name} unavailable: {exc}"
            return {"success": False, "error": "Firebase notification functions are currently unavailable", "code": "UNAVAILABLE"}

    def get_notification_delivery_history(self, limit: int = 100) -> List[Dict[str, Any]]:
        if not self.is_configured():
            return []
        creds = self._get_credentials()
        page_size = max(1, min(100, int(limit)))
        response = self._firestore_request(
            "GET",
            f"/workspaces/{urllib.parse.quote(creds['workspace_id'])}/notification_delivery_logs?pageSize={page_size}",
        )
        if not isinstance(response, dict):
            return []
        docs = response.get("documents") or []
        result = [from_firestore_document(doc) for doc in docs if isinstance(doc, dict)]
        result.sort(key=lambda row: str(row.get("accepted_at") or row.get("updated_at") or ""), reverse=True)
        return result[:page_size]

    def pull_notification_events(self, limit: int = 100) -> int:
        """Mirror sanitized cloud events into the existing Windows notification center."""
        if not self.is_configured() or not hasattr(self.db, "save_notification_center_event"):
            return 0
        creds = self._get_credentials()
        page_size = max(1, min(100, int(limit)))
        query = {"structuredQuery": {
            "from": [{"collectionId": "notification_events"}],
            "orderBy": [{"field": {"fieldPath": "created_at_ms"}, "direction": "DESCENDING"}],
            "limit": page_size,
        }}
        response = self._firestore_request("POST", f"/workspaces/{urllib.parse.quote(creds['workspace_id'])}:runQuery", payload=query)
        if not isinstance(response, list):
            return 0
        imported = 0
        for entry in response:
            document = entry.get("document") if isinstance(entry, dict) else None
            if not isinstance(document, dict):
                continue
            row = from_firestore_document(document)
            event_id = str(row.get("notification_id") or row.get("entity_key") or "").strip()
            if not event_id or (row.get("source") == "windows_backend" and row.get("source_device_id") == self.device_id):
                continue
            key = f"firebase_notification_{event_id}"[:240]
            try:
                with self.db._connect() as conn:
                    exists = conn.execute("SELECT 1 FROM notification_center WHERE notification_key = ? LIMIT 1", (key,)).fetchone()
                if exists:
                    continue
                self.db.save_notification_center_event(
                    notification_key=key,
                    title=str(row.get("title") or row.get("event_type") or "StrictRecords update")[:160],
                    message=str(row.get("safe_message") or "Open StrictRecords to review this update.")[:500],
                    category=str(row.get("category") or "TASKS").upper()[:32],
                    event_type=str(row.get("event_type") or "")[:96],
                    source="FIREBASE_NOTIFICATION",
                    timestamp=str(row.get("created_at") or row.get("timestamp") or utc_now_iso()),
                )
                imported += 1
            except Exception as exc:
                logger.debug("could not import Firebase notification %s: %s", event_id[:24], exc)
        return imported

    @staticmethod
    def _notification_event_type(row: Dict[str, Any]) -> Optional[str]:
        category = str(row.get("category") or "").upper()
        event_type = str(row.get("event_type") or "").upper()
        source = str(row.get("source") or "").upper()
        if source == "FIREBASE_NOTIFICATION" or category == "ANDROID" or "ANDROID" in source:
            return None
        if "ACCESSIBILITY" in event_type and any(word in event_type for word in ("REVOK", "DISABLE", "OFF")):
            return "ACCESSIBILITY_DISABLED"
        if "ACCESSIBILITY" in event_type and any(word in event_type for word in ("ENABLE", "RESTOR", "ON")):
            return "ACCESSIBILITY_ENABLED"
        if "PROOF" in event_type and any(word in event_type for word in ("REJECT", "RESUBMIT")):
            return "PROOF_REJECTED"
        if "PROOF" in event_type and "APPROV" in event_type:
            return "PROOF_APPROVED"
        if "PROOF" in event_type and "SUBMIT" in event_type:
            return "PROOF_SUBMITTED"
        if "UPLOAD" in event_type and "FAIL" in event_type:
            return "EVIDENCE_UPLOAD_FAILED"
        if "FOCUS" in event_type and any(word in event_type for word in ("INTERRUPT", "FAIL")):
            return "FOCUS_SESSION_INTERRUPTED"
        if "FOCUS" in event_type and "START" in event_type:
            return "FOCUS_SESSION_STARTED"
        if "FOCUS" in event_type and any(word in event_type for word in ("COMPLETE", "END")):
            return "FOCUS_SESSION_COMPLETED"
        if "EXTENSION" in event_type and any(word in event_type for word in ("DISCONNECT", "LOST", "OFFLINE")):
            return "BROWSER_EXTENSION_DISCONNECTED"
        if "WINDOWS" in event_type and "STOP" in event_type:
            return "WINDOWS_SERVICE_STOPPED"
        if "ENFORCEMENT" in event_type or ("RESTRICTION" in event_type and "FAIL" in event_type):
            return "ENFORCEMENT_FAILURE"
        if "SYNC" in event_type or "FIREBASE" in event_type or category == "SYNC":
            return "POLICY_SYNC_FAILED"
        if ("DEVICE" in event_type or "HEARTBEAT" in event_type) and any(word in event_type for word in ("RECONNECT", "RECOVER")):
            return "DEVICE_RECONNECTED"
        if "DEVICE" in event_type or "HEARTBEAT" in event_type or category == "DEVICE":
            return "DEVICE_HEARTBEAT_LOST"
        if category == "PROOF":
            return "MANUAL_REVIEW_COMPLETED"
        if category == "POINTS":
            return "POINTS_LEDGER_UPDATED"
        if category == "PRIVILEGES":
            return "RESTRICTION_ENFORCEMENT_FAILED"
        if category in {"TASKS", "FOCUS"}:
            return "SYSTEM_INFORMATIONAL"
        return None

    def push_notification_events(self, limit: int = 100) -> int:
        """Mirror recent local event summaries to Firestore; evidence and Android notification text are excluded."""
        if not self.is_configured():
            return 0
        try:
            cutoff = datetime.now(timezone.utc).timestamp() - 14 * 86400
            with self.db._connect() as conn:
                rows = conn.execute(
                    "SELECT notification_key,title,category,event_type,source,timestamp FROM notification_center ORDER BY timestamp DESC LIMIT ?",
                    (max(1, min(200, int(limit))),),
                ).fetchall()
        except Exception as exc:
            logger.debug("notification event snapshot unavailable: %s", exc)
            return 0
        creds = self._get_credentials()
        pushed = 0
        title_by_type = {
            "ACCESSIBILITY_DISABLED": ("Accessibility monitoring disabled", "Android explicitly reported Accessibility monitoring as disabled."),
            "ACCESSIBILITY_ENABLED": ("Accessibility monitoring restored", "Android explicitly reported Accessibility monitoring as enabled."),
            "PROOF_REJECTED": ("Proof needs attention", "A proof decision needs your attention. Open StrictRecords for details."),
            "PROOF_APPROVED": ("Proof approved", "A proof review was approved. Open StrictRecords for details."),
            "PROOF_SUBMITTED": ("Proof submitted", "A proof was submitted for review."),
            "EVIDENCE_UPLOAD_FAILED": ("Evidence upload failed", "Evidence could not be uploaded. Open StrictRecords to retry."),
            "MANUAL_REVIEW_COMPLETED": ("Proof review completed", "A manual review was completed. Open StrictRecords for details."),
            "FOCUS_SESSION_INTERRUPTED": ("Focus Session interrupted", "A Focus Session was interrupted."),
            "FOCUS_SESSION_STARTED": ("Focus Session started", "A Focus Session started."),
            "FOCUS_SESSION_COMPLETED": ("Focus Session completed", "A Focus Session completed."),
            "WINDOWS_SERVICE_STOPPED": ("Windows service stopped", "The Windows service stopped reporting."),
            "BROWSER_EXTENSION_DISCONNECTED": ("Browser extension disconnected", "The browser extension connection was lost."),
            "ENFORCEMENT_FAILURE": ("Enforcement check failed", "An enforcement check needs attention."),
            "POLICY_SYNC_FAILED": ("Policy sync failed", "A policy sync needs attention."),
            "DEVICE_HEARTBEAT_LOST": ("Device status needs attention", "A device connection status needs attention."),
            "POINTS_LEDGER_UPDATED": ("Points ledger updated", "Your points ledger has a new update. Open StrictRecords to review it."),
            "RESTRICTION_ENFORCEMENT_FAILED": ("Restriction status changed", "A restriction status changed. Open StrictRecords for details."),
            "SYSTEM_INFORMATIONAL": ("StrictRecords update", "There is a new StrictRecords update."),
        }
        for raw in rows:
            row = dict(raw)
            event_id = str(row.get("notification_key") or "").strip()
            if not event_id:
                continue
            kind = self._notification_event_type(row)
            if not kind or kind not in title_by_type:
                continue
            try:
                stamp = datetime.fromisoformat(str(row.get("timestamp") or "").replace("Z", "+00:00"))
                if stamp.tzinfo is None:
                    stamp = stamp.replace(tzinfo=IST_TZ)
                if stamp.timestamp() < cutoff:
                    continue
            except Exception:
                continue
            title, safe_message = title_by_type[kind]
            stable_id = "evt_" + hashlib.sha256(event_id.encode("utf-8")).hexdigest()[:48]
            payload = {
                "notification_id": stable_id,
                "user_id": creds["workspace_id"],
                "actor_uid": creds.get("uid") or creds["workspace_id"],
                "source": "windows_backend",
                "source_device_id": self.device_id,
                "event_type": kind,
                "category": str(row.get("category") or "TASKS").lower()[:32],
                "title": title,
                "priority": "IMPORTANT" if kind in {"PROOF_REJECTED", "FOCUS_SESSION_INTERRUPTED", "WINDOWS_SERVICE_STOPPED", "ENFORCEMENT_FAILURE", "POLICY_SYNC_FAILED", "DEVICE_HEARTBEAT_LOST"} else "INFORMATIONAL",
                "verification_state": "LOCAL_BACKEND_EVENT",
                "safe_message": safe_message,
                "payload_reference": "/notifications",
                "synchronization_state": "SYNCED_TO_FIRESTORE",
                "idempotency_key": stable_id,
                "created_at": str(row.get("timestamp") or utc_now_iso()),
                "created_at_ms": int(stamp.timestamp() * 1000),
            }
            digest = self._payload_digest(payload)
            if not self._changed_since_last_push("notification_events", stable_id, digest):
                continue
            if self._upsert_document("notification_events", stable_id, payload):
                self._record_pushed_digest("notification_events", stable_id, digest)
                pushed += 1
        return pushed

    def push_daily_point_summaries(self, days: int = 7) -> int:
        """Publish finalized prior-day totals computed from the existing authoritative SQLite ledger."""
        if not self.is_configured() or not hasattr(self.db, "get_point_ledger_summary"):
            return 0
        from zoneinfo import ZoneInfo
        try:
            from core.android_ledger import reporting_timezone
            timezone_name = str(reporting_timezone(self.db, self.user_id) or "Asia/Kolkata")
            tz = ZoneInfo(timezone_name)
        except Exception:
            timezone_name, tz = "Asia/Kolkata", IST_TZ
        today = datetime.now(tz).date()
        pushed = 0
        try:
            with self.db._connect() as conn:
                generation = self._read_ledger_generation(conn)
        except Exception:
            generation = 1
        for offset in range(1, max(2, min(8, int(days) + 1))):
            target = (today - timedelta(days=offset)).strftime("%Y-%m-%d")
            try:
                ledger = self.db.get_point_ledger_summary(date=target, is_dev_mode=False, account_id=self.user_id)
                if not isinstance(ledger, dict) or ledger.get("date") != target:
                    continue
                payload = self._daily_summary_payload(target, ledger, generation, timezone_name)
            except Exception as exc:
                logger.debug("could not build daily point summary for %s: %s", target, exc)
                continue
            payload["workspace_id"] = self._get_credentials()["workspace_id"]
            digest = self._payload_digest(payload)
            if not self._changed_since_last_push("daily_point_summaries", target, digest):
                continue
            if self._upsert_document("daily_point_summaries", target, payload):
                self._record_pushed_digest("daily_point_summaries", target, digest)
                pushed += 1
        return pushed

    @staticmethod
    def _daily_summary_payload(target: str, ledger: Dict[str, Any], generation: int, timezone_name: str) -> Dict[str, Any]:
        """Project summary fields from the authoritative ledger without recounting score events."""
        from datetime import datetime, time
        from zoneinfo import ZoneInfo
        tz = ZoneInfo(timezone_name)
        end_of_day = datetime.combine(datetime.strptime(target, "%Y-%m-%d").date(), time(23, 59, 59), tzinfo=tz)
        closing = int(ledger.get("raw_verified_points", ledger.get("verified_points", 0)) or 0)
        return {
            "date": target,
            "timezone": timezone_name,
            "opening_balance": 0,
            "points_earned": max(0, int(ledger.get("verified_earned_points", 0) or 0)),
            "points_deducted": max(0, int(ledger.get("verified_deducted_points", 0) or 0)),
            "closing_balance": closing,
            "pending_transactions": max(0, int(ledger.get("pending_transactions", 0) or 0)),
            "coin_balance": None,
            "ledger_generation": int(generation),
            "finalized": True,
            "finalized_at": end_of_day.isoformat(),
            "source": "authoritative_windows_ledger",
        }

    def _push_notification_workspace_settings(self) -> None:
        """Preferences are written only by updateNotificationSettings callable; provider secrets stay server-side."""
        return None

    def push_session_notes(self, session_id: Optional[str] = None) -> int:
        if not self.is_configured():
            return 0
        pushed = 0
        try:
            notes = self.db.list_session_notes(session_id=session_id) if hasattr(self.db, "list_session_notes") else []
            for note in notes[:30]:
                note_id = str(note.get("note_id") or "")
                if not note_id:
                    continue
                payload = {
                    "note_id": note_id,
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
                if self._upsert_document("strict_session_notes", note_id, payload):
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
                snap_id = str(snap.get("snapshot_id") or "")
                if not snap_id:
                    continue
                ev_json = snap.get("ai_evaluation_json") or snap.get("evaluation_json")
                if isinstance(ev_json, str):
                    try:
                        ev_json = json.loads(ev_json)
                    except Exception:
                        ev_json = {}
                payload = {
                    "snapshot_id": snap_id,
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
                if self._upsert_document("strict_session_note_snapshots", snap_id, payload):
                    pushed += 1
        except Exception as exc:
            logger.debug("push_note_snapshots error: %s", exc)
        return pushed

    @staticmethod
    def _is_syncable_setting_key(key: str) -> bool:
        k = (key or "").strip()
        if not k:
            return False
        blocked_prefixes = (
            "firebase_",
            "supabase_",
            "diag_",
            "last_independent_heartbeat",
            "last_transport_health",
            "admin_pin",
        )
        blocked_exact = {"last_sync_time", "server_endpoint", "pairing_secret", "device_token"}
        return (k not in blocked_exact) and not any(k.startswith(p) for p in blocked_prefixes)

    @staticmethod
    def _payload_digest(obj: Any) -> str:
        raw = json.dumps(obj, sort_keys=True, ensure_ascii=False, default=str)
        return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:24]

    def _changed_since_last_push(self, kind: str, entity_id: str, digest: str) -> bool:
        prev = self._read_state_kv(f"pushed_hash::{kind}::{entity_id}", "")
        return prev != digest

    def _record_pushed_digest(self, kind: str, entity_id: str, digest: str, *, conn: Optional[Any] = None) -> None:
        self._save_state_kv(f"pushed_hash::{kind}::{entity_id}", digest, conn=conn)

    def _read_ledger_generation(self, conn: Any, account_id: str = "user_lok") -> int:
        try:
            from core.database import read_system_config
            raw = read_system_config(conn, f"ledger_generation:{account_id}:0")
            return max(1, int(raw)) if raw is not None else 1
        except Exception:
            return 1

    def _write_sys_cfg(self, conn: Any, key: str, value: str) -> None:
        try:
            from core.database import write_system_config
            write_system_config(conn, key, value, utc_now_iso())
        except Exception:
            pass

    def _apply_remote_ledger_generation(self, conn: Any, target_gen: int, reason: str = "") -> int:
        cur_gen = self._read_ledger_generation(conn)
        if target_gen <= cur_gen:
            return 0
        try:
            conn.execute(
                "UPDATE score_events SET hidden_by_reset_gen = ? WHERE is_dev_mode = 0 AND COALESCE(hidden_by_reset_gen, 0) = 0",
                (target_gen,),
            )
        except Exception:
            pass
        try:
            conn.execute("DELETE FROM daily_records WHERE is_dev_mode = 0")
        except Exception:
            pass
        self._write_sys_cfg(conn, "ledger_generation:user_lok:0", str(target_gen))
        for sk in ("server_shared_score", "server_verified_points", "server_streak_days", "server_provisional_points"):
            self._write_sys_cfg(conn, sk, "0")
        return 1

    def push_workspace_records(self) -> Dict[str, int]:
        counts = {
            "settings": 0,
            "schedules": 0,
            "points": 0,
            "evidence": 0,
            "sessions": 0,
            "family_mode": 0,
            "places": 0,
            "profile": 0,
            "heartbeat": 0,
        }
        if not self.is_configured():
            return counts
        cfg_rows: List[Any] = []
        lock_rows: List[Any] = []
        sched_rows: List[Any] = []
        pt_rows: List[Any] = []
        pr_rows: List[Any] = []
        hyd_rows: List[Any] = []
        place_rows: List[Any] = []
        ss_rows: List[Any] = []
        fm_rows: List[Any] = []
        local_gen = 1
        confirmed_score = 0
        today_str = ist_today()
        try:
            with self.db._connect() as conn:
                local_gen = self._read_ledger_generation(conn)
                try:
                    s_row = conn.execute(
                        "SELECT COALESCE(SUM(points), 0) FROM score_events WHERE date = ? AND is_dev_mode = 0 AND COALESCE(hidden_by_reset_gen, 0) = 0",
                        (today_str,),
                    ).fetchone()
                    confirmed_score = max(0, int(s_row[0] or 0)) if s_row else 0
                except Exception:
                    try:
                        s_row = conn.execute(
                            "SELECT COALESCE(SUM(points), 0) FROM score_events WHERE date = ? AND is_dev_mode = 0",
                            (today_str,),
                        ).fetchone()
                        confirmed_score = max(0, int(s_row[0] or 0)) if s_row else 0
                    except Exception:
                        confirmed_score = 0
                try:
                    cfg_rows = conn.execute("SELECT config_key, config_value, updated_at FROM system_config").fetchall()
                except Exception:
                    cfg_rows = []
                try:
                    lock_rows = conn.execute("SELECT app_key, is_locked FROM device_app_controls").fetchall()
                except Exception:
                    lock_rows = []
                try:
                    sched_rows = conn.execute(
                        """
                        SELECT schedule_id, account_id, schedule_version, schedule_date, timezone, status,
                               wake_up_time, bath_time, gym_time, gym_enabled, gym_required_by_admin,
                               custom_activities_json, confirmed_at, confirmed_by_device, locked_at, updated_at
                        FROM routine_schedules
                        ORDER BY updated_at DESC LIMIT 20
                        """
                    ).fetchall()
                except Exception:
                    sched_rows = []
                try:
                    pt_rows = conn.execute(
                        """
                        SELECT event_id, date, timestamp, event_type, device_id, description, points, rule_version, audit_json
                        FROM score_events
                        WHERE is_dev_mode = 0 AND COALESCE(hidden_by_reset_gen, 0) = 0
                        ORDER BY timestamp DESC LIMIT 50
                        """
                    ).fetchall()
                except Exception:
                    try:
                        pt_rows = conn.execute(
                            """
                            SELECT event_id, date, timestamp, event_type, device_id, description, points, rule_version, audit_json
                            FROM score_events
                            WHERE is_dev_mode = 0
                            ORDER BY timestamp DESC LIMIT 50
                            """
                        ).fetchall()
                    except Exception:
                        pt_rows = []
                try:
                    pr_rows = conn.execute(
                        """
                        SELECT pr.evidence_id, pr.date, pr.task_code, pr.hour_slot, pr.status,
                               pr.submitted_at, pr.reviewed_at, pr.reviewed_by, pr.decision,
                               pr.reason_note, pr.points_awarded, pr.signals_json,
                               COALESCE(ef.sha256_hash, ''), COALESCE(ef.device_id, '')
                        FROM proof_reviews pr
                        LEFT JOIN evidence_files ef ON ef.evidence_id = pr.evidence_id
                        ORDER BY pr.submitted_at DESC LIMIT 80
                        """
                    ).fetchall()
                except Exception:
                    try:
                        pr_rows = conn.execute(
                            """
                            SELECT evidence_id, date, task_code, hour_slot, status,
                                   submitted_at, reviewed_at, reviewed_by, decision,
                                   reason_note, points_awarded, signals_json, '', ''
                            FROM proof_reviews
                            ORDER BY submitted_at DESC LIMIT 80
                            """
                        ).fetchall()
                    except Exception:
                        pr_rows = []
                try:
                    hyd_rows = conn.execute(
                        """
                        SELECT submission_id, slot_id, date, hour, status, points_awarded,
                               gemma_response_json, before_photo_sha256, updated_at
                        FROM hydration_submissions
                        ORDER BY updated_at DESC LIMIT 40
                        """
                    ).fetchall()
                except Exception:
                    hyd_rows = []
                try:
                    place_rows = conn.execute(
                        """
                        SELECT place_id, account_id, place_name, category, latitude, longitude,
                               geofence_radius_meters, gps_accuracy_meters, confirmed_at,
                               last_verified_at, user_id, device_id, is_active, updated_at,
                               COALESCE(address, ''), COALESCE(notes, ''),
                               COALESCE(confirmation_status, 'CONFIRMED'),
                               COALESCE(confirmed_at_utc, ''), COALESCE(last_verified_at_utc, ''),
                               COALESCE(version, 1), COALESCE(location_source, 'UNAVAILABLE'),
                               COALESCE(gps_provider, ''), COALESCE(registration_captured_at_ms, 0)
                        FROM verified_places
                        ORDER BY updated_at DESC LIMIT 50
                        """
                    ).fetchall()
                except Exception:
                    place_rows = []
                try:
                    ss_rows = conn.execute(
                        """
                        SELECT session_id, user_id, device_id, policy_version, state, start_time, end_time, exit_reason
                        FROM strict_sessions
                        ORDER BY start_time DESC LIMIT 10
                        """
                    ).fetchall()
                except Exception:
                    ss_rows = []
                try:
                    fm_rows = conn.execute(
                        """
                        SELECT session_id, account_id, date, start_time, end_time, start_ms, end_ms,
                               duration_minutes, description, pc_device_id, pc_device_name, status, updated_at
                        FROM family_mode_sessions
                        ORDER BY updated_at DESC LIMIT 10
                        """
                    ).fetchall()
                except Exception:
                    fm_rows = []
        except Exception as exc:
            logger.debug("push_workspace_records snapshot error: %s", exc)
            return counts

        # 1. Syncable system_config settings
        for k, v, upd in cfg_rows:
            key_s = str(k or "")
            if not self._is_syncable_setting_key(key_s):
                continue
            val_s = str(v or "")
            digest = self._payload_digest({"v": val_s})
            if not self._changed_since_last_push("user_settings", key_s, digest):
                continue
            payload = {
                "setting_key": key_s,
                "setting_value": {"value": val_s},
                "authority": "SHARED",
                "client_updated_at": str(upd or utc_now_iso()),
            }
            if self._upsert_document("user_settings", key_s, payload):
                self._record_pushed_digest("user_settings", key_s, digest)
                counts["settings"] += 1

        # 1b. Android remote app locks snapshot -> user_settings/android_app_locks
        if lock_rows:
            locks_map = {str(r[0]): bool(r[1]) for r in lock_rows if r[0]}
            locks_json = json.dumps(locks_map, sort_keys=True)
            digest = self._payload_digest(locks_map)
            if self._changed_since_last_push("user_settings", "android_app_locks", digest):
                payload = {
                    "setting_key": "android_app_locks",
                    "setting_value": {"value": locks_json},
                    "authority": "PC",
                    "client_updated_at": utc_now_iso(),
                }
                if self._upsert_document("user_settings", "android_app_locks", payload):
                    self._record_pushed_digest("user_settings", "android_app_locks", digest)
                    counts["settings"] += 1

        # 2. Routine schedules
        for r in sched_rows:
            sid = str(r[0] or "")
            if not sid:
                continue
            try:
                custom_acts = json.loads(r[11] or "[]")
            except Exception:
                custom_acts = []
            payload = {
                "schedule_id": sid,
                "user_id": str(r[1] or self.user_id),
                "schedule_version": int(r[2] or 1),
                "schedule_date": str(r[3] or ist_today()),
                "timezone": str(r[4] or "Asia/Kolkata"),
                "status": str(r[5] or "DRAFT"),
                "wake_up_time": str(r[6] or "07:00"),
                "bath_time": str(r[7] or "07:30"),
                "gym_time": str(r[8] or "18:30"),
                "gym_enabled": bool(r[9]),
                "gym_required_by_admin": bool(r[10]),
                "custom_activities": custom_acts if isinstance(custom_acts, list) else [],
                "confirmed_at": str(r[12] or ""),
                "confirmed_by_device": str(r[13] or ""),
                "is_locked": bool(r[14]),
                "updated_at": str(r[15] or utc_now_iso()),
            }
            digest = self._payload_digest(payload)
            if not self._changed_since_last_push("schedules", sid, digest):
                continue
            if self._upsert_document("schedules", sid, payload):
                self._record_pushed_digest("schedules", sid, digest)
                counts["schedules"] += 1

        # 3. Production score_events -> points_transactions
        for r in pt_rows:
            eid = str(r[0] or "")
            if not eid:
                continue
            try:
                audit_obj = json.loads(r[8] or "{}")
            except Exception:
                audit_obj = {}
            ledger_state = str((audit_obj or {}).get("ledger_state") or "CONFIRMED").upper()
            payload = {
                "event_id": eid,
                "tx_date": str(r[1] or ist_today()),
                "created_at": str(r[2] or utc_now_iso()),
                "event_type": str(r[3] or "SYNC_EVENT"),
                "device_id": str(r[4] or self.device_id),
                "description": str(r[5] or ""),
                "points": int(r[6] or 0),
                "rule_version": int(r[7] or 1),
                "ledger_generation": local_gen,
                "ledger_state": ledger_state,
                "audit": audit_obj if isinstance(audit_obj, dict) else {},
            }
            digest = self._payload_digest(payload)
            if not self._changed_since_last_push("points_transactions", eid, digest):
                continue
            if self._upsert_document("points_transactions", eid, payload):
                self._record_pushed_digest("points_transactions", eid, digest)
                counts["points"] += 1

        # 3b. Proof reviews & hydration submissions -> evidence
        for r in pr_rows:
            ev_id = str(r[0] or "").strip()
            if not ev_id:
                continue
            try:
                sigs = json.loads(r[11] or "{}")
            except Exception:
                sigs = {}
            sub_id = str((sigs.get("submission_id") if isinstance(sigs, dict) else "") or ev_id)
            ev_payload = {
                "evidence_id": ev_id,
                "submission_id": sub_id,
                "date": str(r[1] or today_str),
                "task_code": str(r[2] or "HOURLY"),
                "hour_slot": str(r[3] or ""),
                "validation_status": str(r[4] or "PENDING"),
                "submitted_at": str(r[5] or ""),
                "reviewed_at": str(r[6] or ""),
                "reviewed_by": str(r[7] or ""),
                "decision": str(r[8] or r[4] or ""),
                "reason_note": str(r[9] or ""),
                "points_awarded": int(r[10] or 0),
                "sha256_hash": str(r[12] or ""),
                "device_id": str(r[13] or self.device_id),
                "updated_at": str(r[6] or r[5] or utc_now_iso()),
            }
            if isinstance(sigs, dict) and sigs.get("storage_path"):
                ev_payload["storage_path"] = str(sigs["storage_path"])
            digest = self._payload_digest(ev_payload)
            if not self._changed_since_last_push("evidence", sub_id, digest):
                continue
            if self._upsert_document("evidence", sub_id, ev_payload):
                self._record_pushed_digest("evidence", sub_id, digest)
                counts["evidence"] += 1

        for r in hyd_rows:
            sub_id = str(r[0] or "").strip()
            if not sub_id:
                continue
            ev_payload = {
                "evidence_id": sub_id,
                "submission_id": sub_id,
                "slot_id": str(r[1] or ""),
                "date": str(r[2] or today_str),
                "hour": int(r[3] or 0),
                "task_code": "HYDRATION",
                "validation_status": str(r[4] or "PENDING_VALIDATION"),
                "points_awarded": int(r[5] or 0),
                "sha256_hash": str(r[7] or ""),
                "updated_at": str(r[8] or utc_now_iso()),
                "device_id": self.device_id,
            }
            digest = self._payload_digest(ev_payload)
            if not self._changed_since_last_push("evidence", sub_id, digest):
                continue
            if self._upsert_document("evidence", sub_id, ev_payload):
                self._record_pushed_digest("evidence", sub_id, digest)
                counts["evidence"] += 1

        # 3c. Verified places -> dedicated verified_places collection
        for r in place_rows:
            pid = str(r[0] or "").strip()
            if not pid:
                continue
            is_act = bool(r[12] if r[12] is not None else 1)
            place_payload = {
                "place_id": pid,
                "account_id": str(r[1] or "user_lok"),
                "place_name": str(r[2] or ""),
                "category": str(r[3] or "CUSTOM"),
                "latitude": float(r[4] or 0.0),
                "longitude": float(r[5] or 0.0),
                "geofence_radius_meters": float(r[6] or 350.0),
                "gps_accuracy_meters": float(r[7]) if r[7] is not None else 0.0,
                "confirmed_at": str(r[8] or ""),
                "last_verified_at": str(r[9] or ""),
                "user_id": str(r[10] or "user_lok"),
                "device_id": str(r[11] or self.device_id),
                "is_active": is_act,
                "is_deleted": not is_act,
                "source": "windows_pc",
                "updated_at": str(r[13] or utc_now_iso()),
                "address": str(r[14] or "") if len(r) > 14 else "",
                "notes": str(r[15] or "") if len(r) > 15 else "",
                "confirmation_status": str(r[16] or "CONFIRMED") if len(r) > 16 else "CONFIRMED",
                "confirmed_at_utc": str(r[17] or "") if len(r) > 17 else "",
                "last_verified_at_utc": str(r[18] or "") if len(r) > 18 else "",
                "sync_version": int(r[19] or 1) if len(r) > 19 else 1,
                "location_source": str(r[20] or "UNAVAILABLE") if len(r) > 20 else "UNAVAILABLE",
                "gps_provider": str(r[21] or "") if len(r) > 21 else "",
                "captured_at_ms": int(r[22] or 0) if len(r) > 22 else 0,
            }
            digest = self._payload_digest(place_payload)
            if not self._changed_since_last_push("verified_places", pid, digest):
                continue
            if self._upsert_document("verified_places", pid, place_payload):
                self._record_pushed_digest("verified_places", pid, digest)
                counts["places"] += 1

        # 3d. Meta profile summary (authoritative score & ledger_generation reset boundary)
        creds_meta = self._get_credentials()
        profile_payload = {
            "confirmed_score": confirmed_score,
            "score_date": today_str,
            "ledger_generation": local_gen,
            "points_ledger_generation": local_gen,
            "student_email": str(creds_meta.get("email") or "").strip().lower(),
            "updated_by_device": self.device_id,
            "updated_at": utc_now_iso(),
        }
        profile_digest = self._payload_digest({
            "confirmed_score": confirmed_score,
            "score_date": today_str,
            "ledger_generation": local_gen,
        })
        if self._changed_since_last_push("meta", "profile", profile_digest):
            if self._upsert_document("meta", "profile", profile_payload):
                self._record_pushed_digest("meta", "profile", profile_digest)
                counts["profile"] = 1

        # 4. Strict Sessions -> strict_sessions
        for r in ss_rows:
            ssid = str(r[0] or "")
            if not ssid:
                continue
            state_s = str(r[4] or "OFF").upper()
            payload = {
                "session_id": ssid,
                "account_id": str(r[1] or self.user_id)[:128],
                "device_id": str(r[2] or self.device_id)[:128],
                "status": "ACTIVE" if state_s in ("ACTIVE", "LOCKED", "STRICT_ACTIVE") else ("STOPPED" if r[6] else state_s),
                "session_phase": state_s[:60],
                "started_at": str(r[5] or "")[:64],
                "ended_at": str(r[6] or "")[:64],
                "config": {
                    "policy_version": str(r[3] or ""),
                    "exit_reason": str(r[7] or ""),
                },
                "updated_at": utc_now_iso(),
            }
            digest = self._payload_digest({k: v for k, v in payload.items() if k != "updated_at"})
            if not self._changed_since_last_push("strict_sessions", ssid, digest):
                continue
            if self._upsert_document("strict_sessions", ssid, payload):
                self._record_pushed_digest("strict_sessions", ssid, digest)
                counts["sessions"] += 1

        # 5. Family Mode sessions -> family_mode
        for r in fm_rows:
            fmid = str(r[0] or "")
            if not fmid:
                continue
            status_s = str(r[11] or "NOT_SCHEDULED").upper()
            payload = {
                "session_id": fmid,
                "account_id": str(r[1] or self.user_id)[:128],
                "device_id": str(r[9] or self.device_id)[:128],
                "schedule_date": str(r[2] or ist_today())[:32],
                "start_time": str(r[3] or "")[:64],
                "end_time": str(r[4] or "")[:64],
                "start_ms": max(0, int(r[5] or 0)),
                "end_ms": max(0, int(r[6] or 0)),
                "reason": str(r[8] or "")[:240],
                "status": status_s[:40],
                "active": status_s == "ACTIVE",
                "policy": {
                    "duration_minutes": int(r[7] or 0),
                    "pc_device_name": str(r[10] or "Windows PC"),
                },
                "updated_at": str(r[12] or utc_now_iso())[:64],
            }
            digest = self._payload_digest(payload)
            if not self._changed_since_last_push("family_mode", fmid, digest):
                continue
            if self._upsert_document("family_mode", fmid, payload):
                self._record_pushed_digest("family_mode", fmid, digest)
                counts["family_mode"] += 1

        # 6. Windows PC Heartbeat & device record (only when signed in so rules allow writes cleanly)
        try:
            creds = self._get_credentials()
            if creds["id_token"] or creds["refresh_token"]:
                comp_name = (os.environ.get("COMPUTERNAME") or "Windows PC")[:120]
                hb_payload = {
                    "device_id": self.device_id,
                    "active_capture_state": "ONLINE",
                    "device_connectivity": "WINDOWS_ONLINE",
                    "last_frame_at": utc_now_iso(),
                    "power_profile": comp_name[:64],
                    "updated_at": utc_now_iso(),
                }
                if self._upsert_document("device_heartbeats", self.device_id, hb_payload):
                    counts["heartbeat"] = 1
                dev_payload = {
                    "device_id": self.device_id,
                    "device_name": comp_name,
                    "platform": "WINDOWS",
                    "status": "REGISTERED",
                    "active": True,
                    "last_seen_at": utc_now_iso(),
                    "last_seen_ms": int(time.time() * 1000),
                    "updated_at": utc_now_iso(),
                }
                self._upsert_document("devices", self.device_id, dev_payload)
        except Exception as exc:
            logger.debug("push pc heartbeat error: %s", exc)

        return counts

    def _apply_pulled_changes(self, changes: Dict[str, List[Dict[str, Any]]]) -> int:
        applied = 0
        try:
            with self.db._connect() as conn:
                # 0. meta/profile reset boundary & score reconciliation
                for prof in changes.get("_profile", []):
                    try:
                        r_gen = int(prof.get("ledger_generation") or prof.get("points_ledger_generation") or 1)
                        reason = str(prof.get("last_reset_reason") or "Cloud reset boundary sync")
                        if self._apply_remote_ledger_generation(conn, r_gen, reason):
                            applied += 1
                    except Exception:
                        pass

                # 1. user_settings
                for row in changes.get("user_settings", []):
                    if str(row.get("source_device_id") or "") == self.device_id:
                        continue
                    key_s = str(row.get("setting_key") or row.get("entity_key") or "").strip()
                    if not self._is_syncable_setting_key(key_s):
                        continue
                    if row.get("is_deleted"):
                        conn.execute("DELETE FROM system_config WHERE config_key = ?", (key_s,))
                        applied += 1
                    else:
                        sv = row.get("setting_value")
                        raw_val = str(sv.get("value") if isinstance(sv, dict) and "value" in sv else (sv or ""))
                        conn.execute(
                            """
                            INSERT INTO system_config (config_key, config_value, updated_at)
                            VALUES (?, ?, ?)
                            ON CONFLICT(config_key) DO UPDATE SET config_value=excluded.config_value, updated_at=excluded.updated_at
                            """,
                            (key_s, raw_val, utc_now_iso()),
                        )
                        self._record_pushed_digest("user_settings", key_s, self._payload_digest({"v": raw_val}), conn=conn)
                        applied += 1

                # 2. schedules
                for row in changes.get("schedules", []):
                    if str(row.get("source_device_id") or "") == self.device_id:
                        continue
                    sid = str(row.get("schedule_id") or row.get("entity_key") or "").strip()
                    if not sid:
                        continue
                    existing_locked = conn.execute(
                        "SELECT locked_at FROM routine_schedules WHERE schedule_id = ?", (sid,)
                    ).fetchone()
                    if existing_locked and existing_locked[0] and not row.get("is_locked"):
                        continue
                    custom_json = json.dumps(row.get("custom_activities") or [])
                    locked_at = (row.get("confirmed_at") or utc_now_iso()) if row.get("is_locked") else ""
                    now_iso = str(row.get("updated_at") or utc_now_iso())
                    conn.execute(
                        """
                        INSERT INTO routine_schedules (
                            schedule_id, account_id, schedule_version, schedule_date, timezone, status,
                            wake_up_time, bath_time, gym_time, gym_enabled, gym_required_by_admin,
                            custom_activities_json, created_at, updated_at, confirmed_at, confirmed_by_device, locked_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT(schedule_id) DO UPDATE SET
                            schedule_version=excluded.schedule_version,
                            status=excluded.status,
                            wake_up_time=excluded.wake_up_time,
                            bath_time=excluded.bath_time,
                            gym_time=excluded.gym_time,
                            gym_enabled=excluded.gym_enabled,
                            gym_required_by_admin=excluded.gym_required_by_admin,
                            custom_activities_json=excluded.custom_activities_json,
                            updated_at=excluded.updated_at,
                            confirmed_at=excluded.confirmed_at,
                            confirmed_by_device=excluded.confirmed_by_device,
                            locked_at=CASE WHEN excluded.locked_at != '' THEN excluded.locked_at ELSE routine_schedules.locked_at END
                        """,
                        (
                            sid,
                            str(row.get("user_id") or self.user_id),
                            int(row.get("schedule_version") or 1),
                            str(row.get("schedule_date") or ist_today()),
                            str(row.get("timezone") or "Asia/Kolkata"),
                            str(row.get("status") or "DRAFT"),
                            str(row.get("wake_up_time") or "07:00"),
                            str(row.get("bath_time") or "07:30"),
                            str(row.get("gym_time") or "18:30"),
                            1 if row.get("gym_enabled", True) else 0,
                            1 if row.get("gym_required_by_admin", False) else 0,
                            custom_json,
                            now_iso,
                            now_iso,
                            str(row.get("confirmed_at") or ""),
                            str(row.get("confirmed_by_device") or ""),
                            locked_at,
                        ),
                    )
                    applied += 1

                # 2.5 evidence -> upsert proof_reviews & hydration_hourly_slots before points_transactions
                for row in changes.get("evidence", []):
                    ev_id = str(row.get("evidence_id") or row.get("submission_id") or row.get("entity_key") or "").strip()
                    if not ev_id:
                        continue
                    sub_id = str(row.get("submission_id") or ev_id).strip()
                    val_st = str(row.get("validation_status") or row.get("status") or "PENDING").upper()
                    mapped_status = (
                        "APPROVED" if val_st in ("APPROVED", "VERIFIED", "AUTO_APPROVED", "ACCEPTED")
                        else ("REJECTED" if val_st in ("REJECTED", "FAILED") else "NEEDS_REVIEW" if "REVIEW" in val_st else "PENDING")
                    )
                    sigs = {
                        "submission_id": sub_id,
                        "storage_path": str(row.get("storage_path") or ""),
                        "device_id": str(row.get("device_id") or row.get("source_device_id") or ""),
                        "cloud_synced": True,
                    }
                    try:
                        conn.execute(
                            """
                            INSERT INTO proof_reviews (
                                review_id, evidence_id, user_id, task_code, date, hour_slot,
                                status, submitted_at, reviewed_at, reviewed_by, decision,
                                reason_note, points_awarded, signals_json
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(evidence_id) DO UPDATE SET
                                status=excluded.status,
                                reviewed_at=excluded.reviewed_at,
                                reviewed_by=excluded.reviewed_by,
                                decision=excluded.decision,
                                reason_note=excluded.reason_note,
                                points_awarded=excluded.points_awarded,
                                signals_json=excluded.signals_json
                            """,
                            (
                                f"rev_{ev_id}",
                                ev_id,
                                str(row.get("user_id") or "user_lok"),
                                str(row.get("task_code") or "HOURLY"),
                                str(row.get("date") or ist_today()),
                                str(row.get("hour_slot") or ""),
                                mapped_status,
                                str(row.get("submitted_at") or row.get("updated_at") or utc_now_iso()),
                                str(row.get("reviewed_at") or row.get("updated_at") or utc_now_iso()),
                                str(row.get("reviewed_by") or "CloudSync"),
                                str(row.get("decision") or mapped_status),
                                str(row.get("reason_note") or ""),
                                int(row.get("points_awarded") or 0),
                                json.dumps(sigs),
                            ),
                        )
                        applied += 1
                    except Exception:
                        pass
                    slot_id = str(row.get("slot_id") or "").strip()
                    if slot_id:
                        try:
                            slot_st = "ACCEPTED" if mapped_status == "APPROVED" else ("REJECTED" if mapped_status == "REJECTED" else "PENDING_REVIEW")
                            conn.execute(
                                "UPDATE hydration_hourly_slots SET status = ?, points_awarded = ?, submission_id = ?, updated_at = ? WHERE slot_id = ?",
                                (slot_st, int(row.get("points_awarded") or 0), sub_id, utc_now_iso(), slot_id),
                            )
                        except Exception:
                            pass

                # 3. points_transactions -> reset-aware append-only score_events
                current_gen = self._read_ledger_generation(conn)
                for row in changes.get("points_transactions", []):
                    ev_type = str(row.get("event_type") or "SYNC_EVENT")
                    tx_gen = int(row.get("ledger_generation") or row.get("reset_generation") or 0)
                    if ev_type.upper() == "POINTS_RESET":
                        target_gen = tx_gen if tx_gen > 0 else (current_gen + 1)
                        if self._apply_remote_ledger_generation(conn, target_gen, str(row.get("description") or "")):
                            current_gen = target_gen
                            applied += 1
                        continue
                    if row.get("is_deleted"):
                        continue
                    if 0 < tx_gen < current_gen:
                        continue
                    eid = str(row.get("event_id") or row.get("entity_key") or "").strip()
                    if not eid:
                        continue
                    raw_audit = row.get("audit")
                    if isinstance(raw_audit, dict):
                        audit_str = json.dumps(raw_audit)
                    elif isinstance(row.get("audit_json"), str):
                        audit_str = row["audit_json"]
                    else:
                        audit_str = "{}"
                    try:
                        conn.execute(
                            """
                            INSERT OR IGNORE INTO score_events (
                                event_id, date, is_dev_mode, timestamp, event_type, device_id,
                                description, points, rule_version, audit_json
                            ) VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, ?)
                            """,
                            (
                                eid,
                                str(row.get("tx_date") or row.get("date") or ist_today()),
                                str(row.get("created_at") or row.get("timestamp") or utc_now_iso()),
                                ev_type,
                                str(row.get("device_id") or row.get("source_device_id") or ""),
                                str(row.get("description") or ""),
                                int(row.get("points") or 0),
                                int(row.get("rule_version") or 1),
                                audit_str,
                            ),
                        )
                        self._record_pushed_digest("points_transactions", eid, eid, conn=conn)
                        applied += 1
                    except Exception:
                        pass

                # 4. device_heartbeats -> sync Android live telemetry even across remote networks
                for row in changes.get("device_heartbeats", []):
                    src_dev = str(row.get("device_id") or row.get("source_device_id") or row.get("entity_key") or "").strip()
                    if not src_dev or src_dev == self.device_id:
                        continue
                    conn_tag = str(row.get("device_connectivity") or "")
                    if "WINDOWS" in conn_tag.upper():
                        continue
                    platform = str(row.get("platform") or "ANDROID").upper()
                    dev_name = str(row.get("device_name") or row.get("model") or row.get("power_profile") or "Android Device")
                    raw_bat = row.get("battery_pct") if row.get("battery_pct") is not None else (row.get("battery") if row.get("battery") is not None else row.get("battery_level"))
                    bat = int(raw_bat) if (raw_bat is not None and int(raw_bat) >= 0) else 100
                    now_s = str(row.get("last_frame_at") or row.get("last_seen") or row.get("updated_at") or row.get("timestamp") or utc_now_iso())
                    try:
                        conn.execute(
                            """
                            INSERT INTO devices (
                                device_id, user_id, device_name, platform, app_version,
                                battery_level, storage_free_mb, pairing_state, last_seen, sync_status, status
                            ) VALUES (?, ?, ?, ?, ?, ?, 4096, 'PAIRED', ?, 'CLOUD_ONLINE', 'REGISTERED')
                            ON CONFLICT(device_id) DO UPDATE SET
                                battery_level=excluded.battery_level,
                                last_seen=excluded.last_seen,
                                sync_status='CLOUD_ONLINE'
                            """,
                            (src_dev, str(row.get("user_id") or self.user_id), dev_name, platform, str(row.get("app_version") or "1.18.35"), bat, now_s),
                        )
                        self._save_state_kv("firebase_last_android_device_id", src_dev, conn=conn)
                        self._save_state_kv("firebase_last_android_heartbeat_at", now_s, conn=conn)
                        self._save_state_kv("firebase_last_android_heartbeat_json", json.dumps(row, default=str), conn=conn)
                        applied += 1
                    except Exception:
                        pass

                # 5. family_mode -> sync Family Mode sessions from Android to Windows
                for row in changes.get("family_mode", []):
                    if str(row.get("source_device_id") or "") == self.device_id:
                        continue
                    fmid = str(row.get("session_id") or row.get("entity_key") or "").strip()
                    if not fmid:
                        continue
                    policy = row.get("policy") if isinstance(row.get("policy"), dict) else {}
                    dur_min = int(row.get("duration_minutes") or policy.get("duration_minutes") or 0)
                    pc_name = str(row.get("pc_device_name") or policy.get("pc_device_name") or "Windows PC")
                    try:
                        conn.execute(
                            """
                            INSERT INTO family_mode_sessions (
                                session_id, account_id, date, start_time, end_time, start_ms, end_ms,
                                duration_minutes, description, pc_device_id, pc_device_name, status,
                                created_at, updated_at
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(session_id) DO UPDATE SET
                                status=excluded.status,
                                updated_at=excluded.updated_at,
                                end_time=excluded.end_time,
                                end_ms=excluded.end_ms
                            """,
                            (
                                fmid,
                                str(row.get("account_id") or row.get("user_id") or self.user_id),
                                str(row.get("schedule_date") or row.get("date") or ist_today()),
                                str(row.get("start_time") or ""),
                                str(row.get("end_time") or ""),
                                int(row.get("start_ms") or 0),
                                int(row.get("end_ms") or 0),
                                dur_min,
                                str(row.get("reason") or row.get("description") or ""),
                                str(row.get("device_id") or row.get("pc_device_id") or self.device_id),
                                pc_name,
                                str(row.get("status") or ("ACTIVE" if row.get("active") else "STOPPED")),
                                str(row.get("updated_at") or utc_now_iso()),
                                str(row.get("updated_at") or utc_now_iso()),
                            ),
                        )
                        applied += 1
                    except Exception:
                        pass
                # 6. verified_places & legacy health_domain_records -> verified_places
                place_rows_in = list(changes.get("verified_places", []))
                for row in changes.get("health_domain_records", []):
                    rtype = str(row.get("record_type") or "")
                    ekey = str(row.get("entity_key") or "")
                    if rtype == "verified_place" or ekey.startswith("verified_place_"):
                        place_rows_in.append(row)
                for row in place_rows_in:
                    if str(row.get("source_device_id") or "") == self.device_id:
                        continue
                    ekey = str(row.get("entity_key") or "")
                    pid = str(row.get("place_id") or ekey.replace("verified_place_", "")).strip()
                    if not pid:
                        continue
                    try:
                        if row.get("is_deleted") or (row.get("is_active") is False):
                            conn.execute("UPDATE verified_places SET is_active = 0, updated_at = ? WHERE place_id = ?", (utc_now_iso(), pid))
                        else:
                            from core.global_location_engine import normalize_place_category
                            now_s = str(row.get("updated_at") or utc_now_iso())
                            norm_cat = normalize_place_category(str(row.get("category") or "CUSTOM"))
                            conn.execute(
                                """
                                INSERT INTO verified_places (
                                    place_id, account_id, place_name, category, latitude, longitude,
                                    geofence_radius_meters, gps_accuracy_meters, confirmed_at,
                                    last_verified_at, user_id, device_id, is_active, created_at, updated_at,
                                    address, notes, confirmation_status, confirmed_at_utc, last_verified_at_utc,
                                    location_source, gps_provider, registration_captured_at_ms
                                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                ON CONFLICT(place_id) DO UPDATE SET
                                    place_name=excluded.place_name,
                                    category=excluded.category,
                                    latitude=excluded.latitude,
                                    longitude=excluded.longitude,
                                    geofence_radius_meters=excluded.geofence_radius_meters,
                                    gps_accuracy_meters=excluded.gps_accuracy_meters,
                                    last_verified_at=CASE WHEN excluded.last_verified_at != '' THEN excluded.last_verified_at ELSE verified_places.last_verified_at END,
                                    device_id=excluded.device_id,
                                    address=excluded.address,
                                    notes=excluded.notes,
                                    confirmation_status=excluded.confirmation_status,
                                    confirmed_at_utc=excluded.confirmed_at_utc,
                                    last_verified_at_utc=CASE WHEN excluded.last_verified_at_utc != '' THEN excluded.last_verified_at_utc ELSE verified_places.last_verified_at_utc END,
                                    location_source=excluded.location_source,
                                    gps_provider=excluded.gps_provider,
                                    registration_captured_at_ms=excluded.registration_captured_at_ms,
                                    is_active=1,
                                    updated_at=excluded.updated_at
                                """,
                                (
                                    pid,
                                    str(row.get("account_id") or "user_lok"),
                                    str(row.get("place_name") or "Saved Place"),
                                    norm_cat,
                                    float(row.get("latitude") or 0.0),
                                    float(row.get("longitude") or 0.0),
                                    float(row.get("geofence_radius_meters") or 350.0),
                                    float(row.get("gps_accuracy_meters") or 0.0),
                                    str(row.get("confirmed_at") or now_s),
                                    str(row.get("last_verified_at") or ""),
                                    str(row.get("user_id") or "user_lok"),
                                    str(row.get("device_id") or row.get("source_device_id") or ""),
                                    now_s,
                                    now_s,
                                    str(row.get("address") or ""),
                                    str(row.get("notes") or ""),
                                    str(row.get("confirmation_status") or "CONFIRMED"),
                                    str(row.get("confirmed_at_utc") or now_s),
                                    str(row.get("last_verified_at_utc") or ""),
                                    str(row.get("location_source") or "UNAVAILABLE"),
                                    str(row.get("gps_provider") or ""),
                                    int(row.get("captured_at_ms") or row.get("registration_captured_at_ms") or 0),
                                ),
                            )
                        applied += 1
                    except Exception:
                        pass
                conn.commit()
        except Exception as exc:
            logger.debug("_apply_pulled_changes error: %s", exc)
        return applied

    def pull_delta_changes(self) -> Dict[str, Any]:
        if not self.is_configured():
            return {"success": False, "configured": False}
        creds = self._get_credentials()
        ws = creds["workspace_id"]
        since_ver = int(self.last_pulled_version or 0)
        max_ver = since_ver
        changes: Dict[str, List[Dict[str, Any]]] = {}

        # Fetch meta/profile first so any authoritative ledger_generation reset applies before points_transactions
        try:
            prof_doc = self._firestore_request(
                "GET",
                f"/workspaces/{urllib.parse.quote(ws)}/meta/profile",
            )
            if isinstance(prof_doc, dict) and prof_doc.get("fields"):
                changes["_profile"] = [from_firestore_document(prof_doc)]
        except Exception:
            pass

        for col in self.DEFAULT_COLLECTIONS:
            query_payload = {
                "structuredQuery": {
                    "from": [{"collectionId": col}],
                    "where": {
                        "fieldFilter": {
                            "field": {"fieldPath": "server_version_ms"},
                            "op": "GREATER_THAN",
                            "value": {"integerValue": str(since_ver)},
                        }
                    },
                    "orderBy": [{"field": {"fieldPath": "server_version_ms"}, "direction": "ASCENDING"}],
                    "limit": 200,
                }
            }
            resp = self._firestore_request(
                "POST",
                f"/workspaces/{urllib.parse.quote(ws)}:runQuery",
                payload=query_payload,
            )
            if resp is None:
                return {"success": False, "configured": True, "error": self.last_error}
            rows: List[Dict[str, Any]] = []
            if isinstance(resp, list):
                for entry in resp:
                    doc = entry.get("document") if isinstance(entry, dict) else None
                    if not isinstance(doc, dict):
                        continue
                    parsed = from_firestore_document(doc)
                    ver = int(parsed.get("server_version_ms") or 0)
                    if ver > max_ver:
                        max_ver = ver
                    rows.append(parsed)
            changes[col] = rows

        applied_count = self._apply_pulled_changes(changes)
        if max_ver > self.last_pulled_version:
            self.last_pulled_version = max_ver
            self._save_state_kv("last_pulled_version", str(max_ver))

        return {
            "success": True,
            "configured": True,
            "latest_version": self.last_pulled_version,
            "applied_count": applied_count,
            "changes": changes,
        }

    def poll_and_execute_admin_commands(self) -> int:
        """Fetch QUEUED admin commands from Firestore, execute locally on Windows, and report status."""
        if not self.is_configured():
            return 0
        creds = self._get_credentials()
        ws = creds["workspace_id"]
        query_payload = {
            "structuredQuery": {
                "from": [{"collectionId": "admin_commands"}],
                "where": {
                    "fieldFilter": {
                        "field": {"fieldPath": "status"},
                        "op": "EQUAL",
                        "value": {"stringValue": "QUEUED"},
                    }
                },
                "limit": 20,
            }
        }
        resp = self._firestore_request(
            "POST",
            f"/workspaces/{urllib.parse.quote(ws)}:runQuery",
            payload=query_payload,
        )
        if not isinstance(resp, list):
            return 0

        executed_count = 0
        for entry in resp:
            doc = entry.get("document") if isinstance(entry, dict) else None
            if not isinstance(doc, dict):
                continue
            cmd = from_firestore_document(doc)
            cmd_id = str(cmd.get("command_id") or cmd.get("entity_key") or "").strip()
            cmd_type = str(cmd.get("command_type") or "").strip().upper()
            creator = str(cmd.get("created_by_uid") or "").strip()
            if not cmd_id or not cmd_type or not creator:
                continue
            if self._read_state_kv(f"admin_cmd_done:{cmd_id}") == "1":
                continue

            status_out = "EXECUTED"
            result_msg = ""
            error_msg = ""
            try:
                payload = cmd.get("payload") if isinstance(cmd.get("payload"), dict) else {}
                if cmd_type == "UNLOCK_BROWSER_EXTENSION":
                    from windows.browser_setup import get_browser_extension_setup
                    res = get_browser_extension_setup().authorize_remote_admin_unlock(
                        duration_minutes=int(payload.get("duration_minutes") or 10),
                        authorized_by=creator,
                    )
                    if not res.get("success"):
                        status_out = "FAILED"
                        error_msg = str(res.get("error") or "Extension unlock failed")
                    else:
                        result_msg = str(res.get("message") or "Extension unlocked")
                elif cmd_type == "LOCK_BROWSER_EXTENSION":
                    from windows.browser_setup import get_browser_extension_setup
                    get_browser_extension_setup().lock_extension()
                    result_msg = "Extension locked"
                elif cmd_type == "REFRESH_DEVICE_POLICY":
                    from windows.browser_setup import get_browser_extension_setup
                    res = get_browser_extension_setup().protect_installed_extensions()
                    result_msg = f"Repaired={len((res or {}).get('repaired') or [])}"
                elif cmd_type == "SYNC_NOW":
                    result_msg = "Immediate workspace sync triggered"
                else:
                    status_out = "FAILED"
                    error_msg = f"Unsupported command_type: {cmd_type}"
            except Exception as exc:
                status_out = "FAILED"
                error_msg = str(exc)[:240]

            now_iso = utc_now_iso()
            update_fields = {
                "command_id": cmd_id,
                "command_type": cmd_type,
                "created_by_uid": creator,
                "created_at": str(cmd.get("created_at") or now_iso),
                "created_at_ms": int(cmd.get("created_at_ms") or 0),
                "payload": cmd.get("payload") if isinstance(cmd.get("payload"), dict) else {},
                "status": status_out,
                "executed_at": now_iso,
                "executed_by_device": self.device_id,
                "result": result_msg[:500],
                "error": error_msg[:500],
                "updated_at": now_iso,
                "server_version_ms": int(time.time() * 1000),
            }
            patch_res = self._firestore_request(
                "PATCH",
                f"/workspaces/{urllib.parse.quote(ws)}/admin_commands/{urllib.parse.quote(cmd_id)}",
                payload={"fields": to_firestore_fields(update_fields)},
            )
            if patch_res is not None:
                self._save_state_kv(f"admin_cmd_done:{cmd_id}", "1")
                executed_count += 1
                try:
                    self.db.record_admin_audit(
                        action_type=f"WINDOWS_COMMAND_{status_out}",
                        admin_user=str(cmd.get("created_by_email") or creator),
                        field_changed=f"{cmd_type}:{cmd_id}",
                        old_value="QUEUED",
                        new_value=status_out,
                        reason=result_msg or error_msg or "Executed via Firestore admin_commands queue",
                    )
                except Exception:
                    pass
        return executed_count

    def get_ui_preferences(self) -> Dict[str, Any]:
        mode = str(self._read_state_kv("ui_theme_mode", "dark") or "dark").strip().lower()
        if mode not in ("light", "dark"):
            mode = "dark"
        updated_ms = int(self._read_state_kv("ui_theme_updated_at_ms", "0") or 0)
        return {"theme_mode": mode, "updated_at_ms": updated_ms}

    def set_ui_preferences(self, theme_mode: str, *, push_cloud: bool = True) -> Dict[str, Any]:
        normalized = "light" if str(theme_mode or "").strip().lower() == "light" else "dark"
        now_ms = int(time.time() * 1000)
        self._save_state_kv("ui_theme_mode", normalized)
        self._save_state_kv("ui_theme_updated_at_ms", str(now_ms))
        synced = False
        if push_cloud and self.is_configured():
            synced = self._upsert_document(
                "preferences",
                "ui",
                {
                    "pref_id": "ui",
                    "theme_mode": normalized,
                    "client_updated_ms": now_ms,
                    "updated_at": utc_now_iso(),
                },
            )
        return {"success": True, "theme_mode": normalized, "updated_at_ms": now_ms, "cloud_synced": synced}

    def sync_ui_preferences(self) -> Dict[str, Any]:
        local = self.get_ui_preferences()
        if not self.is_configured():
            return local
        creds = self._get_credentials()
        ws = creds["workspace_id"]
        remote_doc = self._firestore_request(
            "GET",
            f"/workspaces/{urllib.parse.quote(ws)}/preferences/ui",
        )
        if isinstance(remote_doc, dict) and remote_doc.get("fields"):
            parsed = from_firestore_document(remote_doc)
            r_mode = str(parsed.get("theme_mode") or "").strip().lower()
            r_ms = int(parsed.get("client_updated_ms") or parsed.get("server_version_ms") or 0)
            if r_mode in ("light", "dark") and r_ms > local["updated_at_ms"]:
                self._save_state_kv("ui_theme_mode", r_mode)
                self._save_state_kv("ui_theme_updated_at_ms", str(r_ms))
                return {"theme_mode": r_mode, "updated_at_ms": r_ms}
        if local["updated_at_ms"] > 0:
            self._upsert_document(
                "preferences",
                "ui",
                {
                    "pref_id": "ui",
                    "theme_mode": local["theme_mode"],
                    "client_updated_ms": local["updated_at_ms"],
                    "updated_at": utc_now_iso(),
                },
            )
        return local

    def sync_once(self) -> Dict[str, Any]:
        if not self.is_configured():
            return {"success": False, "configured": False, "message": "Firebase Firestore not configured"}
        commands_executed = self.poll_and_execute_admin_commands()
        self.sync_ui_preferences()
        notes_pushed = self.push_session_notes()
        snaps_pushed = self.push_note_snapshots()
        workspace_counts = self.push_workspace_records()
        extended_counts: Dict[str, int] = {}
        try:
            from core.child_full_sync import push_extended_child_records
            extended_counts = push_extended_child_records(self)
        except Exception as exc:
            logger.debug("push_extended_child_records skipped: %s", exc)
        notification_events_pushed = self.push_notification_events()
        daily_summaries_pushed = self.push_daily_point_summaries()
        notification_events_pulled = self.pull_notification_events()
        pull_res = self.pull_delta_changes()
        self.last_sync_at = utc_now_iso()
        return {
            "success": bool(pull_res.get("success")),
            "configured": True,
            "provider": "firebase_firestore",
            "commands_executed": commands_executed,
            "notes_pushed": notes_pushed,
            "snapshots_pushed": snaps_pushed,
            "settings_pushed": workspace_counts["settings"],
            "schedules_pushed": workspace_counts["schedules"],
            "points_pushed": workspace_counts["points"],
            "evidence_pushed": workspace_counts.get("evidence", 0),
            "places_pushed": workspace_counts.get("places", 0),
            "extended_pushed": extended_counts,
            "notification_events_pushed": notification_events_pushed,
            "daily_summaries_pushed": daily_summaries_pushed,
            "notification_events_pulled": notification_events_pulled,
            "pulled_applied": pull_res.get("applied_count", 0),
            "latest_version": pull_res.get("latest_version", self.last_pulled_version),
            "last_sync_at": self.last_sync_at,
            "ist_date": ist_today(),
        }

    def get_public_config(self) -> Dict[str, Any]:
        creds = self._get_credentials()
        pid = creds["project_id"]
        bucket = creds["storage_bucket"] or (f"{pid}.firebasestorage.app" if pid else "")
        return {
            "configured": self.is_configured(),
            "project_id": pid,
            "api_key": creds["api_key"],
            "app_id": creds["app_id"],
            "storage_bucket": bucket,
            "workspace_id": creds["workspace_id"],
            "signed_in": bool(creds["id_token"] or creds["refresh_token"]),
            "owner_uid": creds["uid"],
        }

    def get_status(self) -> Dict[str, Any]:
        creds = self._get_credentials()
        android_hb_raw = self._read_state_kv("firebase_last_android_heartbeat_json", "")
        try:
            android_hb = json.loads(android_hb_raw) if android_hb_raw else None
        except Exception:
            android_hb = None
        google_oauth_configured = False
        login_state = "Offline"
        try:
            from core.firebase_desktop_auth import FirebaseDesktopAuthManager
            dm = FirebaseDesktopAuthManager(db=self.db)
            google_oauth_configured = bool(dm.google_client_id)
            login_state = "Firebase session established" if (creds["id_token"] or creds["refresh_token"]) else dm.login_state
        except Exception:
            pass
        return {
            "provider": "firebase_firestore",
            "configured": self.is_configured(),
            "google_oauth_configured": google_oauth_configured,
            "login_state": login_state,
            "project_id": creds["project_id"],
            "app_id": creds["app_id"],
            "storage_bucket": creds["storage_bucket"],
            "workspace_id": creds["workspace_id"],
            "signed_in": bool(creds["id_token"] or creds["refresh_token"]),
            "uid": creds["uid"],
            "email": creds["email"],
            "is_anonymous": creds["is_anonymous"],
            "device_id": self.device_id,
            "last_pulled_version": self.last_pulled_version,
            "last_sync_at": self.last_sync_at,
            "last_error": self.last_error,
            "pair_code": self._read_state_kv("firebase_pair_code", ""),
            "pair_code_expires_ms": int(self._read_state_kv("firebase_pair_code_expires_ms", "0") or 0),
            "last_android_device_id": self._read_state_kv("firebase_last_android_device_id", ""),
            "last_android_heartbeat_at": self._read_state_kv("firebase_last_android_heartbeat_at", ""),
            "android_heartbeat": android_hb,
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
                name="WindowsFirebaseSync",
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
                logger.debug("WindowsFirebaseSync loop error: %s", exc)
