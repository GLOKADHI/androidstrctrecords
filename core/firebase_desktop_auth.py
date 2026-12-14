"""
StrictRecords Windows Desktop Firebase + Google Authentication Manager.

Implements:
- Explicit 6-state login state machine shared with Android:
  1. Connecting to Google
  2. Authenticating
  3. Firebase session established
  4. Restoring session
  5. Login failed
  6. Offline
- RFC 7636 PKCE (S256) + CSRF `state` validation + RFC 8252 loopback HTTP callback
  (`http://127.0.0.1:<port>/oauth/callback`).
- Google authorization-code exchange -> Firebase Identity Toolkit
  (`accounts:signInWithIdp`) returning an authoritative Firebase UID, ID token,
  and refresh token.
- Silent refresh via Firebase Secure Token API (`securetoken.googleapis.com/v1/token`).
- OS-protected Windows DPAPI credential storage (`ctypes.windll.crypt32.CryptProtectData`
  / `CryptUnprotectData`), with chmod-0600 protection on non-Windows hosts.
- Cross-device unified Firebase UID binding & backend user ownership authorization.
"""

from __future__ import annotations

import base64
import ctypes
from ctypes import wintypes
import hashlib
import html
import json
import logging
import os
import secrets
import threading
import time
import urllib.parse
from dataclasses import dataclass
from http.server import BaseHTTPRequestHandler, HTTPServer
from typing import Any, Callable, Dict, Optional, Tuple

import requests

logger = logging.getLogger("StrictRecords.FirebaseDesktopAuth")

GOOGLE_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token"
FIREBASE_SIGN_IN_WITH_IDP_URL = "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp"
FIREBASE_REFRESH_TOKEN_URL = "https://securetoken.googleapis.com/v1/token"

# Shared 6-state UX labels (exact match with Android GoogleSignInCoordinator)
LOGIN_STATE_CONNECTING_TO_GOOGLE = "Connecting to Google"
LOGIN_STATE_AUTHENTICATING = "Authenticating"
LOGIN_STATE_SESSION_ESTABLISHED = "Firebase session established"
LOGIN_STATE_RESTORING_SESSION = "Restoring session"
LOGIN_STATE_FAILED = "Login failed"
LOGIN_STATE_OFFLINE = "Offline"

ALL_LOGIN_STATES = (
    LOGIN_STATE_CONNECTING_TO_GOOGLE,
    LOGIN_STATE_AUTHENTICATING,
    LOGIN_STATE_SESSION_ESTABLISHED,
    LOGIN_STATE_RESTORING_SESSION,
    LOGIN_STATE_FAILED,
    LOGIN_STATE_OFFLINE,
)


def _load_default_firebase_web_config() -> Dict[str, Any]:
    cfg_path = os.path.join(os.path.dirname(__file__), "firebase_client_config.json")
    if os.path.isfile(cfg_path):
        try:
            with open(cfg_path, "r", encoding="utf-8") as fp:
                data = json.load(fp)
            if isinstance(data, dict):
                return data
        except Exception:
            pass
    return {
        "project_id": "strict-records-6d0ab",
        "api_key": "",
        "app_id": "",
        "auth_domain": "strict-records-6d0ab.firebaseapp.com",
    }


def generate_pkce_s256() -> Tuple[str, str]:
    """Generates RFC 7636 PKCE (code_verifier, S256 code_challenge)."""
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(64)).decode("ascii").rstrip("=")
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    challenge = base64.urlsafe_b64encode(digest).decode("ascii").rstrip("=")
    return verifier, challenge


class _DATA_BLOB(ctypes.Structure):
    _fields_ = [
        ("cbData", wintypes.DWORD),
        ("pbData", ctypes.POINTER(ctypes.c_byte)),
    ]


def _dpapi_protect_bytes(raw_bytes: bytes) -> bytes:
    """Encrypts bytes using Windows DPAPI CryptProtectData (no external dependencies required)."""
    if os.name == "nt":
        crypt32 = ctypes.windll.crypt32
        kernel32 = ctypes.windll.kernel32
        buf = ctypes.create_string_buffer(raw_bytes, len(raw_bytes))
        blob_in = _DATA_BLOB(
            len(raw_bytes),
            ctypes.cast(buf, ctypes.POINTER(ctypes.c_byte)),
        )
        blob_out = _DATA_BLOB()
        ok = crypt32.CryptProtectData(
            ctypes.byref(blob_in),
            "StrictRecords Firebase Session",
            None,
            None,
            None,
            0x01,  # CRYPTPROTECT_UI_FORBIDDEN
            ctypes.byref(blob_out),
        )
        if not ok:
            raise RuntimeError(f"Windows DPAPI CryptProtectData failed (win32 err={ctypes.GetLastError()})")
        try:
            encrypted = ctypes.string_at(blob_out.pbData, blob_out.cbData)
            return b"DPAPI1:" + encrypted
        finally:
            kernel32.LocalFree(blob_out.pbData)
    # Non-Windows CI/Linux hosts: prefix cleanly so tests never store plaintext JSON directly
    return b"OBF0600:" + base64.urlsafe_b64encode(raw_bytes)


def _dpapi_unprotect_bytes(cipher_bytes: bytes) -> bytes:
    """Decrypts bytes protected by `_dpapi_protect_bytes`."""
    if cipher_bytes.startswith(b"DPAPI1:"):
        if os.name != "nt":
            raise RuntimeError("DPAPI1 ciphertext can only be decrypted on Windows.")
        payload = cipher_bytes[len(b"DPAPI1:") :]
        crypt32 = ctypes.windll.crypt32
        kernel32 = ctypes.windll.kernel32
        buf = ctypes.create_string_buffer(payload, len(payload))
        blob_in = _DATA_BLOB(
            len(payload),
            ctypes.cast(buf, ctypes.POINTER(ctypes.c_byte)),
        )
        blob_out = _DATA_BLOB()
        ok = crypt32.CryptUnprotectData(
            ctypes.byref(blob_in),
            None,
            None,
            None,
            None,
            0x01,
            ctypes.byref(blob_out),
        )
        if not ok:
            raise RuntimeError(f"Windows DPAPI CryptUnprotectData failed (win32 err={ctypes.GetLastError()})")
        try:
            return ctypes.string_at(blob_out.pbData, blob_out.cbData)
        finally:
            kernel32.LocalFree(blob_out.pbData)
    if cipher_bytes.startswith(b"OBF0600:"):
        return base64.urlsafe_b64decode(cipher_bytes[len(b"OBF0600:") :])
    raise ValueError("Unrecognized encrypted session envelope.")


def default_firebase_session_path(db_path: Optional[str] = None) -> str:
    if os.name == "nt" and os.environ.get("LOCALAPPDATA"):
        base_dir = os.path.join(os.environ["LOCALAPPDATA"], "StrictRecords", "FirebaseAuth")
    elif db_path:
        base_dir = os.path.dirname(os.path.abspath(db_path))
    else:
        base_dir = os.path.join(os.getcwd(), "data")
    return os.path.join(base_dir, "firebase_desktop_session.dpapi")


class _FirebaseLoopbackCallbackHandler(BaseHTTPRequestHandler):
    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path not in ("/oauth/callback", "/callback"):
            self.send_error(404)
            return
        query = urllib.parse.parse_qs(parsed.query)
        state = query.get("state", [""])[0]
        expected_state = getattr(self.server, "expected_state", "")
        if not expected_state or not secrets.compare_digest(state, expected_state):
            self.send_error(400, "Invalid OAuth CSRF state parameter.")
            return
        code = query.get("code", [None])[0]
        error = query.get("error", [None])[0]
        if not code and not error:
            self.send_error(400, "Missing authorization code or error.")
            return
        if self.server.auth_result is not None:
            self.send_error(409, "OAuth callback already processed.")
            return
        self.server.auth_result = {
            "code": code,
            "state": state,
            "error": error,
            "received_redirect_uri": f"http://127.0.0.1:{self.server.server_port}{parsed.path}",
        }
        body_msg = (
            f"Google returned error: {html.escape(str(error))}"
            if error
            else "Authorization code received. StrictRecords is completing Firebase authentication..."
        )
        page = (
            "<!doctype html><html><head><meta charset='utf-8'><title>StrictRecords Sign-In</title>"
            "<style>body{background:#090d0c;color:#f1f6f2;font:16px system-ui,sans-serif;max-width:540px;margin:12vh auto;padding:24px}</style>"
            f"</head><body><h1>StrictRecords Desktop Login</h1><p>{body_msg}</p></body></html>"
        )
        self.send_response(400 if error else 200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(page.encode("utf-8"))

    def log_message(self, format: str, *args: Any) -> None:
        pass


@dataclass
class DesktopFirebaseSession:
    uid: str
    email: str
    display_name: str
    google_sub: str
    id_token: str
    refresh_token: str
    expires_at: float
    provider_id: str = "google.com"

    def is_expired(self, leeway_seconds: int = 120) -> bool:
        return time.time() >= (float(self.expires_at) - leeway_seconds)

    def to_public_dict(self) -> Dict[str, Any]:
        return {
            "uid": self.uid,
            "email": self.email,
            "display_name": self.display_name,
            "google_sub": self.google_sub,
            "provider_id": self.provider_id,
            "expires_at": self.expires_at,
            "expired": self.is_expired(0),
        }

    def to_storage_dict(self) -> Dict[str, Any]:
        return {
            "uid": self.uid,
            "email": self.email,
            "display_name": self.display_name,
            "google_sub": self.google_sub,
            "id_token": self.id_token,
            "refresh_token": self.refresh_token,
            "expires_at": self.expires_at,
            "provider_id": self.provider_id,
        }

    @classmethod
    def from_dict(cls, data: Dict[str, Any]) -> "DesktopFirebaseSession":
        return cls(
            uid=str(data.get("uid") or "").strip(),
            email=str(data.get("email") or "").strip().lower(),
            display_name=str(data.get("display_name") or "").strip(),
            google_sub=str(data.get("google_sub") or "").strip(),
            id_token=str(data.get("id_token") or "").strip(),
            refresh_token=str(data.get("refresh_token") or "").strip(),
            expires_at=float(data.get("expires_at") or 0.0),
            provider_id=str(data.get("provider_id") or "google.com"),
        )


def resolve_unified_identity_profile(
    db: Any,
    *,
    firebase_uid: str,
    email: str = "",
    google_sub: str = "",
    display_name: str = "",
    platform: str = "WINDOWS",
) -> Dict[str, Any]:
    """
    Guarantees that Android APK and Windows EXE resolve to a single unified
    Firebase identity and never create duplicate user profiles for the same Google account.
    """
    uid = str(firebase_uid or "").strip()
    if not uid:
        raise ValueError("firebase_uid is required to resolve unified identity.")
    norm_email = str(email or "").strip().lower()
    sub = str(google_sub or "").strip()

    with db._connect() as conn:
        from core.database import read_system_config, write_system_config, system_config_columns

        kcol, vcol = system_config_columns(conn)
        # Inspect existing Firebase identity bindings for matching UID, email, or google_sub
        rows = conn.execute(
            f"SELECT {kcol}, {vcol} FROM system_config WHERE {kcol} LIKE 'unified_firebase_profile:%'"
        ).fetchall()
        matched_record: Optional[Dict[str, Any]] = None
        for r in rows:
            try:
                rec = json.loads(r[1] or "{}")
            except Exception:
                continue
            if not isinstance(rec, dict):
                continue
            if (
                rec.get("firebase_uid") == uid
                or (norm_email and rec.get("email", "").lower() == norm_email)
                or (sub and rec.get("google_sub") == sub)
            ):
                matched_record = rec
                break

        canonical_uid = str((matched_record or {}).get("firebase_uid") or uid)
        if matched_record and matched_record.get("firebase_uid") and matched_record["firebase_uid"] != uid:
            raise PermissionError(
                f"Google identity ({norm_email or sub}) is already bound to Firebase UID {canonical_uid}; refusing duplicate profile."
            )

        platforms = set((matched_record or {}).get("platforms") or [])
        platforms.add(platform.upper())
        profile = {
            "firebase_uid": canonical_uid,
            "email": norm_email or str((matched_record or {}).get("email") or ""),
            "google_sub": sub or str((matched_record or {}).get("google_sub") or ""),
            "display_name": display_name or str((matched_record or {}).get("display_name") or ""),
            "platforms": sorted(platforms),
            "workspace_id": canonical_uid,
            "updated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        }
        write_system_config(conn, f"unified_firebase_profile:{canonical_uid}", json.dumps(profile))
        write_system_config(conn, "active_firebase_uid", canonical_uid)
        conn.commit()
        return profile


def authorize_user_record_access(
    authenticated_uid: Optional[str],
    record_owner_uid: Optional[str],
    *,
    is_admin: bool = False,
) -> Tuple[bool, int, str]:
    """Enforces backend record ownership checks on cross-device synced records."""
    auth_uid = str(authenticated_uid or "").strip()
    owner_uid = str(record_owner_uid or "").strip()
    if not auth_uid:
        return False, 401, "UNAUTHENTICATED"
    if is_admin:
        return True, 200, "ADMIN_AUTHORIZED"
    if owner_uid and owner_uid != auth_uid:
        return False, 403, "RECORD_OWNER_MISMATCH"
    return True, 200, "AUTHORIZED"


class FirebaseDesktopAuthManager:
    """
    Coordinates Windows OAuth 2.0 + PKCE -> Firebase Identity Toolkit sign-in,
    DPAPI credential storage, silent refresh, and the 6-state login state machine.
    """

    def __init__(
        self,
        *,
        db: Any = None,
        session_file: Optional[str] = None,
        firebase_api_key: Optional[str] = None,
        google_client_id: Optional[str] = None,
        google_client_secret: Optional[str] = None,
        http_client: Any = None,
    ):
        cfg = _load_default_firebase_web_config()
        self.db = db
        self.project_id = str(cfg.get("project_id") or "strict-records-6d0ab")
        self.firebase_api_key = str(
            firebase_api_key
            or os.environ.get("STRICTRECORDS_FIREBASE_API_KEY")
            or cfg.get("api_key")
            or ""
        ).strip()
        self.google_client_id = str(
            google_client_id or os.environ.get("STRICTRECORDS_GOOGLE_CLIENT_ID") or ""
        ).strip()
        # Never hardcode client secret in source; optional OS env / desktop JSON only
        self.google_client_secret = str(
            google_client_secret or os.environ.get("STRICTRECORDS_GOOGLE_CLIENT_SECRET") or ""
        ).strip()
        if not self.google_client_id:
            self._load_google_desktop_client_from_files()
        self.session_file = session_file or default_firebase_session_path(getattr(db, "db_path", None))
        self.http = http_client or requests
        self._lock = threading.RLock()
        self.login_state: str = LOGIN_STATE_OFFLINE
        self.last_error: str = ""
        self.session: Optional[DesktopFirebaseSession] = None

    def get_status(self) -> Dict[str, Any]:
        with self._lock:
            return {
                "login_state": self.login_state,
                "authenticated": bool(self.session and self.session.uid and not self.session.is_expired(0)),
                "uid": self.session.uid if self.session else "",
                "email": self.session.email if self.session else "",
                "display_name": self.session.display_name if self.session else "",
                "last_error": self.last_error,
                "can_sync": bool(self.login_state == LOGIN_STATE_SESSION_ESTABLISHED and self.session and self.session.uid),
                "project_id": self.project_id,
                "configured_google_client": bool(self.google_client_id),
                "configured_firebase_api_key": bool(self.firebase_api_key),
            }

    def _load_google_desktop_client_from_files(self) -> None:
        """Load optional Google Desktop OAuth client_id/secret from system_config or data/google_client_config.json."""
        placeholder_id = "891283897103-strictrecords.apps.googleusercontent.com"
        candidates: list[Dict[str, Any]] = []
        if self.db is not None:
            try:
                from core.database import read_system_config
                with self.db._connect() as conn:
                    raw_cfg = read_system_config(conn, "google_desktop_client_config", "")
                if raw_cfg:
                    parsed = json.loads(raw_cfg)
                    if isinstance(parsed, dict):
                        candidates.append(parsed)
            except Exception:
                pass
        cfg_paths = [
            os.path.join(os.path.dirname(os.path.dirname(__file__)), "data", "google_client_config.json"),
            os.path.join(os.getcwd(), "data", "google_client_config.json"),
        ]
        if self.db is not None and getattr(self.db, "db_path", None):
            cfg_paths.insert(0, os.path.join(os.path.dirname(os.path.abspath(self.db.db_path)), "google_client_config.json"))
        for p in cfg_paths:
            if os.path.isfile(p):
                try:
                    with open(p, "r", encoding="utf-8") as fp:
                        parsed = json.load(fp)
                    if isinstance(parsed, dict):
                        candidates.append(parsed)
                except Exception:
                    pass
        for doc in candidates:
            vals = doc.get("installed", doc) if isinstance(doc, dict) else {}
            if not isinstance(vals, dict):
                continue
            cid = str(vals.get("client_id") or "").strip()
            csec = str(vals.get("client_secret") or "").strip()
            if cid and cid != placeholder_id and cid.endswith(".apps.googleusercontent.com"):
                self.google_client_id = cid
                if csec and not self.google_client_secret:
                    self.google_client_secret = csec
                return

    def import_google_desktop_client_config(self, raw_json_or_client_id: str, client_secret: str = "") -> Dict[str, Any]:
        """Validate and persist a Google Desktop OAuth configuration for loopback PKCE sign-in."""
        text = str(raw_json_or_client_id or "").strip()
        if not text:
            return {"success": False, "error": "Provide a Google Desktop OAuth JSON or client_id."}
        cid = ""
        csec = str(client_secret or "").strip()
        if text.startswith("{"):
            try:
                doc = json.loads(text)
            except Exception as exc:
                return {"success": False, "error": f"Invalid OAuth JSON: {exc}"}
            if not isinstance(doc, dict) or "web" in doc and "installed" not in doc:
                return {"success": False, "error": "Upload a Desktop app OAuth JSON (containing 'installed'), not a Web app JSON."}
            vals = doc.get("installed", doc)
            if not isinstance(vals, dict):
                return {"success": False, "error": "Invalid Desktop OAuth JSON structure."}
            cid = str(vals.get("client_id") or "").strip()
            csec = str(vals.get("client_secret") or csec or "").strip()
        else:
            cid = text
        if not cid.endswith(".apps.googleusercontent.com") or any(ch.isspace() for ch in cid):
            return {"success": False, "error": "Invalid Google Desktop OAuth client_id."}
        payload = {
            "installed": {
                "client_id": cid,
                "client_secret": csec,
                "auth_uri": GOOGLE_AUTH_URL,
                "token_uri": GOOGLE_TOKEN_URL,
            }
        }
        target_dir = os.path.join(os.path.dirname(os.path.dirname(__file__)), "data")
        os.makedirs(target_dir, exist_ok=True)
        cfg_file = os.path.join(target_dir, "google_client_config.json")
        with open(cfg_file, "w", encoding="utf-8") as fp:
            json.dump(payload, fp, indent=2)
        if self.db is not None:
            try:
                from core.database import write_system_config
                with self.db._connect() as conn:
                    write_system_config(conn, "google_desktop_client_config", json.dumps(payload))
                    conn.commit()
            except Exception:
                pass
        self.google_client_id = cid
        self.google_client_secret = csec
        return {"success": True, "configured_google_client": True, "client_id": cid}

    def _bridge_session_to_sync_state(self, session: DesktopFirebaseSession) -> None:
        """Synchronize authenticated Google/Firebase session credentials into WindowsFirebaseSyncClient SQLite state."""
        if self.db is None or not session.uid:
            return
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
                now_iso = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
                cur_ws_row = conn.execute(
                    "SELECT state_value FROM windows_firebase_sync_state WHERE state_key = 'firebase_workspace_id'"
                ).fetchone()
                cur_ws = str(cur_ws_row[0]) if cur_ws_row and cur_ws_row[0] is not None else ""
                pin_row = conn.execute(
                    "SELECT state_value FROM windows_firebase_sync_state WHERE state_key = 'firebase_workspace_pinned_by_pair'"
                ).fetchone()
                is_pinned = bool(pin_row and str(pin_row[0]) == "1")
                target_ws = cur_ws if (is_pinned and cur_ws and cur_ws != "user_lok") else session.uid
                pairs = {
                    "firebase_project_id": self.project_id,
                    "firebase_api_key": self.firebase_api_key,
                    "firebase_uid": session.uid,
                    "firebase_email": session.email,
                    "firebase_id_token": session.id_token,
                    "firebase_refresh_token": session.refresh_token,
                    "firebase_token_expires_ms": str(int(float(session.expires_at or 0.0) * 1000)),
                    "firebase_is_anonymous": "0",
                    "firebase_workspace_id": target_ws,
                }
                for k, v in pairs.items():
                    if k == "firebase_api_key" and not v:
                        continue
                    conn.execute(
                        "INSERT INTO windows_firebase_sync_state (state_key, state_value, updated_at) VALUES (?, ?, ?) "
                        "ON CONFLICT(state_key) DO UPDATE SET state_value=excluded.state_value, updated_at=excluded.updated_at",
                        (k, str(v), now_iso),
                    )
                conn.commit()
            if hasattr(self.db, "migrate_legacy_account_scope"):
                self.db.migrate_legacy_account_scope(session.uid)
        except Exception as exc:
            logger.debug("Could not bridge session to windows_firebase_sync_state: %s", exc)

    def _clear_sync_state_auth(self) -> None:
        if self.db is None:
            return
        try:
            with self.db._connect() as conn:
                exists = conn.execute(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='windows_firebase_sync_state'"
                ).fetchone()
                if not exists:
                    return
                now_iso = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
                for k in (
                    "firebase_id_token",
                    "firebase_refresh_token",
                    "firebase_token_expires_ms",
                    "firebase_uid",
                    "firebase_email",
                    "firebase_is_anonymous",
                ):
                    conn.execute(
                        "INSERT INTO windows_firebase_sync_state (state_key, state_value, updated_at) VALUES (?, '', ?) "
                        "ON CONFLICT(state_key) DO UPDATE SET state_value='', updated_at=excluded.updated_at",
                        (k, now_iso),
                    )
                conn.commit()
        except Exception:
            pass

    def save_encrypted_session(self, session: DesktopFirebaseSession) -> None:
        with self._lock:
            os.makedirs(os.path.dirname(self.session_file) or ".", exist_ok=True)
            raw = json.dumps(session.to_storage_dict()).encode("utf-8")
            encrypted = _dpapi_protect_bytes(raw)
            tmp_path = f"{self.session_file}.tmp"
            with open(tmp_path, "wb") as fp:
                fp.write(encrypted)
            if os.name != "nt":
                try:
                    os.chmod(tmp_path, 0o600)
                except OSError:
                    pass
            os.replace(tmp_path, self.session_file)
            self.session = session

    def load_encrypted_session(self) -> Optional[DesktopFirebaseSession]:
        with self._lock:
            if not os.path.isfile(self.session_file):
                return None
            with open(self.session_file, "rb") as fp:
                cipher = fp.read()
            raw = _dpapi_unprotect_bytes(cipher)
            data = json.loads(raw.decode("utf-8"))
            self.session = DesktopFirebaseSession.from_dict(data)
            return self.session

    def sign_out(self) -> Dict[str, Any]:
        with self._lock:
            self.session = None
            self.last_error = ""
            self.login_state = LOGIN_STATE_OFFLINE
            if os.path.isfile(self.session_file):
                try:
                    os.remove(self.session_file)
                except OSError as exc:
                    logger.warning(f"Could not delete DPAPI session file: {exc}")
            self._clear_sync_state_auth()
            return self.get_status()

    def build_pkce_auth_url(self, *, redirect_uri: str, code_challenge: str, state: str) -> str:
        if not self.google_client_id:
            raise ValueError("Desktop Google OAuth client ID is not configured.")
        parsed = urllib.parse.urlparse(redirect_uri)
        if parsed.scheme != "http" or parsed.hostname not in ("127.0.0.1", "localhost"):
            raise ValueError(f"Unsupported desktop loopback redirect URI: {redirect_uri}")
        params = {
            "client_id": self.google_client_id,
            "redirect_uri": redirect_uri,
            "response_type": "code",
            "scope": "openid email profile",
            "code_challenge": code_challenge,
            "code_challenge_method": "S256",
            "state": state,
            "access_type": "offline",
            "prompt": "select_account",
        }
        return f"{GOOGLE_AUTH_URL}?{urllib.parse.urlencode(params)}"

    def validate_loopback_callback(
        self,
        *,
        callback_url: str,
        expected_state: str,
        expected_redirect_prefix: str = "http://127.0.0.1:",
    ) -> str:
        if not callback_url.startswith(expected_redirect_prefix):
            raise PermissionError("Loopback redirect URI host/port mismatch.")
        parsed = urllib.parse.urlparse(callback_url)
        if parsed.path not in ("/oauth/callback", "/callback"):
            raise PermissionError(f"Unexpected OAuth callback path: {parsed.path}")
        qs = urllib.parse.parse_qs(parsed.query)
        state = qs.get("state", [""])[0]
        if not expected_state or not secrets.compare_digest(state, expected_state):
            raise PermissionError("OAuth CSRF state validation failed.")
        if qs.get("error"):
            raise PermissionError(f"Google authorization denied: {qs['error'][0]}")
        code = qs.get("code", [""])[0]
        if not code:
            raise ValueError("Missing OAuth authorization code in callback.")
        return code

    def exchange_google_code_for_firebase(
        self,
        *,
        code: str,
        code_verifier: str,
        redirect_uri: str,
    ) -> DesktopFirebaseSession:
        with self._lock:
            self.login_state = LOGIN_STATE_AUTHENTICATING
            self.last_error = ""

        if not self.firebase_api_key:
            with self._lock:
                self.login_state = LOGIN_STATE_FAILED
                self.last_error = "Firebase Web API key is missing."
            raise ValueError(self.last_error)

        try:
            token_payload = {
                "client_id": self.google_client_id,
                "code": code,
                "code_verifier": code_verifier,
                "redirect_uri": redirect_uri,
                "grant_type": "authorization_code",
            }
            if self.google_client_secret:
                token_payload["client_secret"] = self.google_client_secret

            google_resp = self.http.post(GOOGLE_TOKEN_URL, data=token_payload, timeout=15)
            if google_resp.status_code != 200:
                raise RuntimeError(f"Google code exchange failed (HTTP {google_resp.status_code})")
            google_tokens = google_resp.json()
            google_id_token = str(google_tokens.get("id_token") or "").strip()
            if not google_id_token:
                raise RuntimeError("Google token response did not include an OIDC id_token.")

            idp_url = f"{FIREBASE_SIGN_IN_WITH_IDP_URL}?key={self.firebase_api_key}"
            idp_payload = {
                "postBody": f"id_token={urllib.parse.quote(google_id_token)}&providerId=google.com",
                "requestUri": "http://localhost",
                "returnIdpCredential": True,
                "returnSecureToken": True,
            }
            fb_resp = self.http.post(idp_url, json=idp_payload, timeout=15)
            if fb_resp.status_code != 200:
                raise RuntimeError(f"Firebase signInWithIdp failed (HTTP {fb_resp.status_code})")
            fb_data = fb_resp.json()
            uid = str(fb_data.get("localId") or "").strip()
            fb_id_token = str(fb_data.get("idToken") or "").strip()
            fb_refresh_token = str(fb_data.get("refreshToken") or "").strip()
            expires_in = int(fb_data.get("expiresIn") or 3600)
            email = str(fb_data.get("email") or "").strip().lower()
            display_name = str(fb_data.get("displayName") or fb_data.get("fullName") or email)
            google_sub = str(fb_data.get("federatedId") or "").strip()

            if not uid or not fb_id_token:
                raise RuntimeError("Firebase signInWithIdp response missing localId/idToken.")

            if self.db is not None:
                resolve_unified_identity_profile(
                    self.db,
                    firebase_uid=uid,
                    email=email,
                    google_sub=google_sub,
                    display_name=display_name,
                    platform="WINDOWS",
                )

            session = DesktopFirebaseSession(
                uid=uid,
                email=email,
                display_name=display_name,
                google_sub=google_sub,
                id_token=fb_id_token,
                refresh_token=fb_refresh_token,
                expires_at=time.time() + expires_in,
                provider_id="google.com",
            )
            self.save_encrypted_session(session)
            self._bridge_session_to_sync_state(session)
            with self._lock:
                self.login_state = LOGIN_STATE_SESSION_ESTABLISHED
                self.last_error = ""
            return session
        except requests.RequestException as exc:
            with self._lock:
                self.login_state = LOGIN_STATE_OFFLINE
                self.last_error = f"Network error during sign-in: {exc}"
            raise
        except Exception as exc:
            with self._lock:
                self.login_state = LOGIN_STATE_FAILED
                self.last_error = str(exc)
            raise

    def restore_session(self, *, online: bool = True) -> Dict[str, Any]:
        with self._lock:
            self.login_state = LOGIN_STATE_RESTORING_SESSION
            self.last_error = ""

        try:
            loaded = self.load_encrypted_session()
        except Exception as exc:
            with self._lock:
                self.login_state = LOGIN_STATE_FAILED
                self.last_error = f"Unable to decrypt stored session: {exc}"
            return self.get_status()

        if not loaded or not loaded.uid:
            with self._lock:
                self.login_state = LOGIN_STATE_OFFLINE if not online else LOGIN_STATE_FAILED
                self.last_error = "No saved Firebase desktop session."
            return self.get_status()

        if not online:
            with self._lock:
                self.login_state = LOGIN_STATE_OFFLINE
                self.last_error = "Offline: restored cached identity; token refresh deferred."
            return self.get_status()

        if not loaded.is_expired():
            self._bridge_session_to_sync_state(loaded)
            with self._lock:
                self.login_state = LOGIN_STATE_SESSION_ESTABLISHED
            return self.get_status()

        if not loaded.refresh_token or not self.firebase_api_key:
            with self._lock:
                self.login_state = LOGIN_STATE_FAILED
                self.last_error = "Saved session expired and cannot refresh without refresh token."
            return self.get_status()

        try:
            url = f"{FIREBASE_REFRESH_TOKEN_URL}?key={self.firebase_api_key}"
            resp = self.http.post(
                url,
                data={"grant_type": "refresh_token", "refresh_token": loaded.refresh_token},
                timeout=15,
            )
            if resp.status_code != 200:
                raise RuntimeError(f"Firebase session expired (HTTP {resp.status_code})")
            payload = resp.json()
            refreshed = DesktopFirebaseSession(
                uid=str(payload.get("user_id") or loaded.uid),
                email=loaded.email,
                display_name=loaded.display_name,
                google_sub=loaded.google_sub,
                id_token=str(payload.get("id_token") or ""),
                refresh_token=str(payload.get("refresh_token") or loaded.refresh_token),
                expires_at=time.time() + int(payload.get("expires_in") or 3600),
                provider_id=loaded.provider_id,
            )
            self.save_encrypted_session(refreshed)
            self._bridge_session_to_sync_state(refreshed)
            with self._lock:
                self.login_state = LOGIN_STATE_SESSION_ESTABLISHED
                self.last_error = ""
            return self.get_status()
        except requests.RequestException as exc:
            with self._lock:
                self.login_state = LOGIN_STATE_OFFLINE
                self.last_error = f"Offline while refreshing Firebase session: {exc}"
            return self.get_status()
        except Exception as exc:
            with self._lock:
                self.login_state = LOGIN_STATE_FAILED
                self.last_error = str(exc)
            return self.get_status()

    def start_system_browser_login(self, *, timeout_seconds: int = 120, open_browser: bool = True) -> Dict[str, Any]:
        verifier, challenge = generate_pkce_s256()
        state = secrets.token_urlsafe(24)

        server = HTTPServer(("127.0.0.1", 0), _FirebaseLoopbackCallbackHandler)
        server.expected_state = state  # type: ignore[attr-defined]
        server.auth_result = None  # type: ignore[attr-defined]
        server.timeout = 0.5
        redirect_uri = f"http://127.0.0.1:{server.server_port}/oauth/callback"

        with self._lock:
            self.login_state = LOGIN_STATE_CONNECTING_TO_GOOGLE
            self.last_error = ""

        auth_url = self.build_pkce_auth_url(
            redirect_uri=redirect_uri,
            code_challenge=challenge,
            state=state,
        )
        if open_browser:
            import webbrowser
            webbrowser.open(auth_url)

        deadline = time.time() + timeout_seconds
        try:
            while time.time() < deadline and getattr(server, "auth_result", None) is None:
                server.handle_request()
        finally:
            server.server_close()

        result = getattr(server, "auth_result", None)
        if not result:
            with self._lock:
                self.login_state = LOGIN_STATE_FAILED
                self.last_error = "Google login timed out before authorization callback completed."
            return self.get_status()

        if result.get("error"):
            with self._lock:
                self.login_state = LOGIN_STATE_FAILED
                self.last_error = f"Google authorization error: {result['error']}"
            return self.get_status()

        self.exchange_google_code_for_firebase(
            code=str(result["code"]),
            code_verifier=verifier,
            redirect_uri=redirect_uri,
        )
        return self.get_status()
