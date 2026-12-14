"""Swarm Agent 7 verification: Admin Console separation & strict server-side Firebase RBAC."""

import sys
import tempfile
import time
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from core import admin_auth_guard
from core.admin_console_sanitizer import strip_embedded_admin_console
from core.database import StrictRecordsDB
from core.hourly_admin_service import HourlyAdminService
from core.hourly_submission_service import HourlySubmissionError
from core.ai_robot_admin import StrictBotAIReviewer
from core.gemma_privilege_ops import admin_rollback_exception_usage


def _make_handler(headers=None, path="/api/admin/audit_logs", db=None):
    return SimpleNamespace(headers=headers or {}, path=path, db=db)


def test_unauthenticated_and_non_admin_requests_are_rejected_and_audited():
    with tempfile.TemporaryDirectory() as td:
        db = StrictRecordsDB(os_path := str(Path(td) / "test_admin.db"))
        assert os_path
        future_exp = int(time.time()) + 3600

        def fake_verifier(tok: str):
            if tok == "valid_user_tok":
                return {
                    "aud": admin_auth_guard.FIREBASE_PROJECT_ID,
                    "iss": admin_auth_guard.FIREBASE_ISSUER,
                    "sub": "user_uid_123",
                    "email": "student@example.com",
                    "email_verified": True,
                    "exp": future_exp,
                    "iat": int(time.time()) - 10,
                }
            if tok == "valid_admin_tok":
                return {
                    "aud": admin_auth_guard.FIREBASE_PROJECT_ID,
                    "iss": admin_auth_guard.FIREBASE_ISSUER,
                    "sub": "admin_uid_001",
                    "email": "admin@strictrecords.app",
                    "email_verified": True,
                    "admin": True,
                    "exp": future_exp,
                    "iat": int(time.time()) - 10,
                }
            raise admin_auth_guard.AdminAuthError("Bad token", status_code=401, code="INVALID_FIREBASE_TOKEN")

        admin_auth_guard.set_token_verifier_for_testing(fake_verifier)
        try:
            # 1. Missing Bearer token -> 401 UNAUTHENTICATED even if client lies about is_admin
            ok1, payload1, status1 = admin_auth_guard.verify_admin_request(
                _make_handler(headers={}, db=db),
                body={"is_admin": True},
                action_name="ADMIN_METRICS",
                db=db,
            )
            assert ok1 is False
            assert status1 == 401
            assert payload1["code"] == "UNAUTHENTICATED"

            # 2. Valid authenticated normal user without admin claim -> 403 ADMIN_ROLE_REQUIRED
            ok2, payload2, status2 = admin_auth_guard.verify_admin_request(
                _make_handler(headers={"Authorization": "Bearer valid_user_tok"}, db=db),
                body={"is_admin": True},
                action_name="SCORE_ADJUST",
                db=db,
            )
            assert ok2 is False
            assert status2 == 403
            assert payload2["code"] == "ADMIN_ROLE_REQUIRED"

            # 3. Valid admin user with Firebase custom claim admin=True -> 200 OK
            ok3, payload3, status3 = admin_auth_guard.verify_admin_request(
                _make_handler(headers={"Authorization": "Bearer valid_admin_tok"}, db=db),
                action_name="SCORE_ADJUST",
                db=db,
            )
            assert ok3 is True
            assert status3 == 200
            assert payload3["role"] == "admin"
            assert payload3["uid"] == "admin_uid_001"
            assert payload3["auth_method"] == "firebase_custom_claim"

            # Verify immutable audit log captured all 3 attempts (2 denied, 1 granted)
            logs = db.get_admin_audit_logs(limit=20)
            action_types = [entry["action_type"] for entry in logs]
            assert action_types.count("ADMIN_AUTH_DENIED") == 2
            assert action_types.count("ADMIN_ACTION_AUTHORIZED") == 1
        finally:
            admin_auth_guard.set_token_verifier_for_testing(None)


def test_service_layer_enforces_server_side_admin_verification():
    with tempfile.TemporaryDirectory() as td:
        db = StrictRecordsDB(str(Path(td) / "test_svc.db"))
        future_exp = int(time.time()) + 3600

        def fake_verifier(tok: str):
            return {
                "aud": admin_auth_guard.FIREBASE_PROJECT_ID,
                "iss": admin_auth_guard.FIREBASE_ISSUER,
                "sub": "normal_uid",
                "email": "normal@example.com",
                "email_verified": True,
                "exp": future_exp,
                "iat": int(time.time()) - 5,
            }

        admin_auth_guard.set_token_verifier_for_testing(fake_verifier)
        try:
            svc = HourlyAdminService(db, None)
            with pytest.raises(admin_auth_guard.AdminAuthError) as exc_info:
                svc.award_hourly_points(
                    activity_id="act_1",
                    admin_user="spoofed_admin",
                    points_to_award=5,
                    auth_handler=_make_handler(headers={"Authorization": "Bearer normal_tok"}, db=db),
                )
            assert exc_info.value.status_code == 403

            with pytest.raises(admin_auth_guard.AdminAuthError):
                StrictBotAIReviewer.authorize_manual_admin_override(
                    db, admin_context={"role": "admin", "uid": "forged_client_claim"}
                )

            with pytest.raises(admin_auth_guard.AdminAuthError):
                admin_rollback_exception_usage(
                    db,
                    "req_1",
                    "forged_admin",
                    admin_context={"firebase_id_token": "normal_tok"},
                )
        finally:
            admin_auth_guard.set_token_verifier_for_testing(None)


def test_strip_embedded_admin_console_removes_user_nav_and_preserves_user_pages():
    sample_html = """<!DOCTYPE html>
<html><head><title>StrictRecords</title></head><body>
  <aside>
    <button type="button" class="secondary-route-item" data-route-id="settings" onclick="navAppPage('settings')">Settings</button>
    <button type="button" class="secondary-route-item" data-route-id="admin" onclick="navAppPage('admin')"><span>Admin console</span></button>
    <span id="nav-item-admin" class="nav-item"></span>
  </aside>
  <main>
    <section class="app-page" id="page-home">Home Content</section>
    <!-- ADMIN CONSOLE -->
    <section class="app-page" id="page-admin">
      <h2>Administrative Control Center</h2>
      <button onclick="adminLogout()">Admin Logout</button>
    </section>
  </main>
</body></html>"""

    sanitized = strip_embedded_admin_console(sample_html)
    assert 'data-route-id="admin"' not in sanitized.split('<style id="sr-separated-admin-style">')[0] or "onclick=\"navAppPage('admin')\"" not in sanitized
    assert "Administrative Control Center" not in sanitized
    assert "Standalone Admin Console Required" in sanitized
    assert "Home Content" in sanitized
    assert 'data-route-id="settings"' in sanitized
    # Idempotency check
    assert strip_embedded_admin_console(sanitized) == sanitized


def test_standalone_admin_console_has_zero_secrets_and_android_notice_updated():
    console_dir = ROOT / "strictrecords-admin-console"
    assert (console_dir / "index.html").is_file()
    assert (console_dir / "package.json").is_file()
    assert (console_dir / "src" / "main.js").is_file()
    assert (console_dir / "src" / "apiClient.js").is_file()
    assert (console_dir / ".github" / "workflows" / "deploy-admin.yml").is_file()

    forbidden_terms = ("PRIVATE KEY", "service_account", "X-Admin-PIN", "1234", "ADMIN_SECRET")
    for src_file in [
        console_dir / "index.html",
        console_dir / "src" / "main.js",
        console_dir / "src" / "apiClient.js",
        console_dir / "src" / "firebaseClient.js",
    ]:
        text = src_file.read_text(encoding="utf-8")
        for term in forbidden_terms:
            assert term not in text, f"Forbidden secret/legacy term {term!r} found in {src_file.name}"

    admin_ext_kt = (
        ROOT / "android/app/src/main/java/com/strictrecords/app/MainActivityAdminExtensions.kt"
    ).read_text(encoding="utf-8")
    assert "STANDALONE ADMIN CONSOLE REQUIRED" in admin_ext_kt
    assert "isAdminMode = false" in admin_ext_kt


def test_vercel_admin_api_bundle_and_windows_command_queue_execution():
    from core.firebase_sync_client import WindowsFirebaseSyncClient, to_firestore_fields
    console_dir = ROOT / "strictrecords-admin-console"
    for rel in (
        "vercel.json",
        "api/_lib/firebaseAdmin.js",
        "api/admin/verify_session.js",
        "api/admin/dashboard.js",
        "api/admin/proofs/pending.js",
        "api/admin/proof/approve.js",
        "api/admin/proof/reject.js",
        "api/admin/score/adjust.js",
        "api/admin/points/reset.js",
        "api/admin/windows_command.js",
        "api/admin/pin.js",
        "scripts/set-admin-claim.mjs",
    ):
        assert (console_dir / rel).is_file(), f"Missing Vercel admin API file: {rel}"

    with tempfile.TemporaryDirectory() as td:
        db = StrictRecordsDB(str(Path(td) / "cmd_queue.db"))
        cli = WindowsFirebaseSyncClient(
            db,
            project_id="strict-records-6d0ab",
            api_key="AIzaSyTestFakeKey1234567890",
            workspace_id="admin_uid_001",
            id_token="tok_valid",
        )
        patched_calls = []

        def fake_req(method, relative_path, payload=None, timeout=12.0):
            if method == "POST" and relative_path.endswith(":runQuery"):
                return [
                    {
                        "document": {
                            "name": "projects/p/databases/(default)/documents/workspaces/admin_uid_001/admin_commands/cmd_sync_1",
                            "fields": to_firestore_fields({
                                "command_id": "cmd_sync_1",
                                "command_type": "SYNC_NOW",
                                "created_by_uid": "admin_uid_001",
                                "created_by_email": "admin@strictrecords.app",
                                "status": "QUEUED",
                                "created_at_ms": 1700000000000,
                                "payload": {},
                            }),
                        }
                    }
                ]
            if method == "PATCH":
                patched_calls.append((relative_path, payload))
                return {"name": relative_path}
            return None

        cli._firestore_request = fake_req
        count = cli.poll_and_execute_admin_commands()
        assert count == 1
        assert len(patched_calls) == 1
        assert "cmd_sync_1" in patched_calls[0][0]
        assert patched_calls[0][1]["fields"]["status"]["stringValue"] == "EXECUTED"

        # Re-running the same poll must be idempotent
        assert cli.poll_and_execute_admin_commands() == 0
