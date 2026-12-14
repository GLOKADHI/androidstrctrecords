"""Swarm Agent 8 verification: Firebase + Google Login on Windows EXE & Android."""

import base64
import hashlib
import json
import sys
import tempfile
import time
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from core import firebase_desktop_auth as fda
from core.account_scope import resolve_canonical_account_id
from core.database import StrictRecordsDB


class _MockResponse:
    def __init__(self, status_code: int, data: dict):
        self.status_code = status_code
        self._data = data

    def json(self):
        return dict(self._data)


class _FakeHttpClient:
    def __init__(self):
        self.calls = []

    def post(self, url: str, data=None, json=None, timeout=15):
        self.calls.append((url, data, json))
        if "oauth2.googleapis.com/token" in url:
            return _MockResponse(200, {"id_token": "google_oidc_jwt_123", "access_token": "goog_acc_123"})
        if "accounts:signInWithIdp" in url:
            return _MockResponse(
                200,
                {
                    "localId": "fb_uid_lok_001",
                    "idToken": "fb_id_token_abc",
                    "refreshToken": "fb_refresh_xyz",
                    "expiresIn": "3600",
                    "email": "lok@strictrecords.app",
                    "displayName": "Lok Adhithya",
                    "federatedId": "google_sub_999",
                },
            )
        if "securetoken.googleapis.com/v1/token" in url:
            return _MockResponse(
                200,
                {
                    "user_id": "fb_uid_lok_001",
                    "id_token": "fb_id_token_refreshed",
                    "refresh_token": "fb_refresh_new",
                    "expires_in": "3600",
                },
            )
        return _MockResponse(404, {})


def test_pkce_s256_redirect_uri_and_state_csrf_validation():
    verifier, challenge = fda.generate_pkce_s256()
    expected_digest = hashlib.sha256(verifier.encode("ascii")).digest()
    expected_challenge = base64.urlsafe_b64encode(expected_digest).decode("ascii").rstrip("=")
    assert challenge == expected_challenge
    assert len(verifier) >= 43

    mgr = fda.FirebaseDesktopAuthManager(
        firebase_api_key="AIzaSyTestFakeKeyForUnitTest12345",
        google_client_id="123456-desktop.apps.googleusercontent.com",
    )
    url = mgr.build_pkce_auth_url(
        redirect_uri="http://127.0.0.1:54321/oauth/callback",
        code_challenge=challenge,
        state="csrf_tok_777",
    )
    assert "code_challenge_method=S256" in url
    assert "127.0.0.1" in url

    # Valid callback passes
    code = mgr.validate_loopback_callback(
        callback_url="http://127.0.0.1:54321/oauth/callback?code=auth_code_9&state=csrf_tok_777",
        expected_state="csrf_tok_777",
    )
    assert code == "auth_code_9"

    # Mismatched CSRF state or unexpected host fails
    with pytest.raises(PermissionError):
        mgr.validate_loopback_callback(
            callback_url="http://127.0.0.1:54321/oauth/callback?code=auth_code_9&state=evil_csrf",
            expected_state="csrf_tok_777",
        )
    with pytest.raises(PermissionError):
        mgr.validate_loopback_callback(
            callback_url="https://attacker.example/oauth/callback?code=auth_code_9&state=csrf_tok_777",
            expected_state="csrf_tok_777",
        )


def test_dpapi_encrypted_session_firebase_idp_exchange_and_silent_refresh():
    with tempfile.TemporaryDirectory() as td:
        db = StrictRecordsDB(str(Path(td) / "auth_test.db"))
        session_file = str(Path(td) / "fb_session.dpapi")
        fake_http = _FakeHttpClient()
        mgr = fda.FirebaseDesktopAuthManager(
            db=db,
            session_file=session_file,
            firebase_api_key="AIzaSyTestFakeKeyForUnitTest12345",
            google_client_id="123456-desktop.apps.googleusercontent.com",
            http_client=fake_http,
        )

        # Exchange Google authorization code -> Firebase UID, id_token, refresh_token
        session = mgr.exchange_google_code_for_firebase(
            code="google_auth_code_1",
            code_verifier="pkce_ver_1",
            redirect_uri="http://127.0.0.1:50000/oauth/callback",
        )
        assert session.uid == "fb_uid_lok_001"
        assert mgr.get_status()["login_state"] == fda.LOGIN_STATE_SESSION_ESTABLISHED
        assert mgr.get_status()["can_sync"] is True

        # Session file must NEVER contain raw JSON tokens in plaintext
        raw_disk = Path(session_file).read_bytes()
        assert b"fb_refresh_xyz" not in raw_disk
        assert b"fb_id_token_abc" not in raw_disk

        # Offline startup restore preserves cached identity safely in OFFLINE state
        offline_status = mgr.restore_session(online=False)
        assert offline_status["login_state"] == fda.LOGIN_STATE_OFFLINE
        assert offline_status["uid"] == "fb_uid_lok_001"

        # Expired token online triggers silent Firebase refresh -> Firebase session established
        session.expires_at = time.time() - 600
        mgr.save_encrypted_session(session)
        online_status = mgr.restore_session(online=True)
        assert online_status["login_state"] == fda.LOGIN_STATE_SESSION_ESTABLISHED
        assert mgr.session.id_token == "fb_id_token_refreshed"

        # Sign-out wipes DPAPI credential file
        signout_status = mgr.sign_out()
        assert signout_status["authenticated"] is False
        assert not Path(session_file).exists()


def test_cross_device_unified_uid_deduplication_and_ownership_guard():
    with tempfile.TemporaryDirectory() as td:
        db = StrictRecordsDB(str(Path(td) / "unified_uid.db"))

        # Android and Windows sign in with same Google email/UID -> merged under single profile
        p_android = fda.resolve_unified_identity_profile(
            db,
            firebase_uid="fb_uid_shared",
            email="lok@strictrecords.app",
            google_sub="sub_101",
            display_name="Lok",
            platform="ANDROID",
        )
        p_win = fda.resolve_unified_identity_profile(
            db,
            firebase_uid="fb_uid_shared",
            email="lok@strictrecords.app",
            google_sub="sub_101",
            display_name="Lok",
            platform="WINDOWS",
        )
        assert p_android["firebase_uid"] == p_win["firebase_uid"] == "fb_uid_shared"
        assert p_win["platforms"] == ["ANDROID", "WINDOWS"]

        with db._connect() as conn:
            assert resolve_canonical_account_id(conn) == "fb_uid_shared"

        # Mismatched UID attempting to create a duplicate profile for same email is blocked
        with pytest.raises(PermissionError):
            fda.resolve_unified_identity_profile(
                db,
                firebase_uid="fb_uid_duplicate",
                email="lok@strictrecords.app",
                google_sub="sub_101",
                platform="WINDOWS",
            )

        # Record ownership enforcement
        assert fda.authorize_user_record_access("fb_uid_shared", "fb_uid_shared") == (True, 200, "AUTHORIZED")
        assert fda.authorize_user_record_access("fb_uid_shared", "other_uid") == (False, 403, "RECORD_OWNER_MISMATCH")
        assert fda.authorize_user_record_access("", "fb_uid_shared") == (False, 401, "UNAUTHENTICATED")


def test_android_google_auth_modules_present_and_exposed():
    coord_kt = (
        ROOT / "android/app/src/main/java/com/strictrecords/app/GoogleSignInCoordinator.kt"
    ).read_text(encoding="utf-8")
    for label in fda.ALL_LOGIN_STATES:
        assert label in coord_kt, f"Missing login state label {label!r} in GoogleSignInCoordinator.kt"
    assert "GET_SIGNING_CERTIFICATES" in coord_kt
    assert "AndroidKeyStore" in coord_kt
    assert "OAuthProvider.newBuilder(\"google.com\")" in coord_kt


def test_desktop_google_session_bridges_to_sync_client_and_migrates_user_lok():
    from core.firebase_sync_client import WindowsFirebaseSyncClient
    with tempfile.TemporaryDirectory() as td:
        db = StrictRecordsDB(str(Path(td) / "bridge_test.db"))
        with db._connect() as conn:
            conn.execute(
                "INSERT INTO scheduled_activities (activity_id, account_id, type, title, date, scheduled_time, notification_time, window_start, window_end, status) "
                "VALUES ('act_legacy_1', 'user_lok', 'STUDY', 'Legacy Study', '2026-12-12', '10:00', '2026-12-12T10:00:00+05:30', '2026-12-12T10:00:00+05:30', '2026-12-12T11:00:00+05:30', 'UPCOMING')"
            )
            conn.commit()
        session_file = str(Path(td) / "fb_bridge.dpapi")
        fake_http = _FakeHttpClient()
        mgr = fda.FirebaseDesktopAuthManager(
            db=db,
            session_file=session_file,
            firebase_api_key="AIzaSyTestFakeKeyForUnitTest12345",
            google_client_id="123456-desktop.apps.googleusercontent.com",
            http_client=fake_http,
        )
        session = mgr.exchange_google_code_for_firebase(
            code="google_auth_code_2",
            code_verifier="pkce_ver_2",
            redirect_uri="http://127.0.0.1:50001/oauth/callback",
        )
        sync_cli = WindowsFirebaseSyncClient(db)
        creds = sync_cli._get_credentials()
        assert creds["uid"] == "fb_uid_lok_001"
        assert creds["id_token"] == "fb_id_token_abc"
        assert creds["workspace_id"] == "fb_uid_lok_001"

        with db._connect() as conn:
            row = conn.execute("SELECT account_id FROM scheduled_activities WHERE activity_id='act_legacy_1'").fetchone()
            assert row[0] == "fb_uid_lok_001"
            assert resolve_canonical_account_id(conn) == "fb_uid_lok_001"

        # Sign-out clears sync credentials cleanly too
        mgr.sign_out()
        cleared = sync_cli._get_credentials()
        assert cleared["id_token"] == ""
        assert cleared["uid"] == ""

