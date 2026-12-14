"""
StrictRecords Server-Side Administrator Authorization Guard.

Security contract (Non-negotiable):
- Never trusts client-supplied `is_admin`, hidden buttons, or client-side flags.
- Verifies Firebase ID tokens (`Authorization: Bearer <id_token>`) server-side:
  1. Validates JWT header/claims (`aud == strict-records-6d0ab`, `iss`, `exp`, `sub`).
  2. Verifies cryptographic RS256 signature against Google's X.509 certificates
     (or verifies live via Firebase Identity Toolkit `accounts:lookup` when
     local RSA libs are unavailable), with pluggable verifier hook for tests.
- Enforces trusted administrator authorization via:
  - Firebase custom claims (`admin === true`, `role === "admin"`, or `"admin" in roles`), OR
  - Server-side configured UID / verified-email allowlist (`STRICTRECORDS_ADMIN_UIDS`,
    `STRICTRECORDS_ADMIN_EMAILS`, or `system_config` keys `authorized_admin_uids` /
    `authorized_admin_emails`).
- Logs EVERY granted AND denied admin attempt to `db.record_admin_audit(...)`.
"""

from __future__ import annotations

import base64
import json
import logging
import os
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from typing import Any, Callable, Dict, Iterable, List, Optional, Tuple

logger = logging.getLogger("StrictRecords.AdminAuthGuard")

FIREBASE_PROJECT_ID = os.environ.get("STRICTRECORDS_FIREBASE_PROJECT_ID", "strict-records-6d0ab")
FIREBASE_ISSUER = f"https://securetoken.google.com/{FIREBASE_PROJECT_ID}"
GOOGLE_X509_CERTS_URL = (
    "https://www.googleapis.com/robot/v1/metadata/x509/"
    "securetoken@system.gserviceaccount.com"
)
IDENTITY_TOOLKIT_LOOKUP_URL = "https://identitytoolkit.googleapis.com/v1/accounts:lookup"

_CERT_CACHE: Dict[str, Any] = {"certs": {}, "expires_at": 0.0}
_CUSTOM_TOKEN_VERIFIER: Optional[Callable[[str], Dict[str, Any]]] = None


class AdminAuthError(Exception):
    """Structured authorization error carrying HTTP status code and technical error code."""

    def __init__(self, message: str, status_code: int = 401, code: str = "UNAUTHENTICATED"):
        super().__init__(message)
        self.message = message
        self.status_code = status_code
        self.code = code


@dataclass(frozen=True)
class AdminPrincipal:
    uid: str
    email: str = ""
    email_verified: bool = False
    name: str = ""
    role: str = "user"
    auth_method: str = "firebase_bearer"
    claims: Dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> Dict[str, Any]:
        return {
            "uid": self.uid,
            "email": self.email,
            "email_verified": self.email_verified,
            "name": self.name,
            "role": self.role,
            "auth_method": self.auth_method,
            "is_admin": self.role == "admin",
        }


def set_token_verifier_for_testing(verifier: Optional[Callable[[str], Dict[str, Any]]]) -> None:
    """Allows unit tests to inject deterministic Firebase ID token claim decoding."""
    global _CUSTOM_TOKEN_VERIFIER
    _CUSTOM_TOKEN_VERIFIER = verifier


def _b64url_decode(segment: str) -> bytes:
    padded = segment + "=" * ((4 - len(segment) % 4) % 4)
    return base64.urlsafe_b64decode(padded.encode("ascii"))


def parse_unverified_jwt(token: str) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    parts = (token or "").strip().split(".")
    if len(parts) != 3:
        raise AdminAuthError("Malformed Firebase ID token format.", status_code=401, code="MALFORMED_TOKEN")
    try:
        header = json.loads(_b64url_decode(parts[0]).decode("utf-8"))
        claims = json.loads(_b64url_decode(parts[1]).decode("utf-8"))
    except Exception as exc:
        raise AdminAuthError(f"Unable to decode Firebase ID token payload: {exc}", status_code=401, code="MALFORMED_TOKEN") from exc
    if not isinstance(header, dict) or not isinstance(claims, dict):
        raise AdminAuthError("Firebase ID token claims must be a JSON object.", status_code=401, code="MALFORMED_TOKEN")
    return header, claims


def _validate_standard_firebase_claims(claims: Dict[str, Any], now_ts: Optional[int] = None) -> None:
    now = int(time.time()) if now_ts is None else int(now_ts)
    aud = str(claims.get("aud") or "")
    iss = str(claims.get("iss") or "")
    sub = str(claims.get("sub") or claims.get("user_id") or "")
    exp = int(claims.get("exp") or 0)
    iat = int(claims.get("iat") or 0)

    if aud != FIREBASE_PROJECT_ID:
        raise AdminAuthError(
            f"Firebase token audience mismatch (expected {FIREBASE_PROJECT_ID}).",
            status_code=401,
            code="INVALID_TOKEN_AUDIENCE",
        )
    if iss != FIREBASE_ISSUER:
        raise AdminAuthError(
            f"Firebase token issuer mismatch (expected {FIREBASE_ISSUER}).",
            status_code=401,
            code="INVALID_TOKEN_ISSUER",
        )
    if not sub:
        raise AdminAuthError("Firebase token missing subject (uid).", status_code=401, code="MISSING_TOKEN_SUBJECT")
    if exp <= now - 30:
        raise AdminAuthError("Firebase ID token has expired.", status_code=401, code="TOKEN_EXPIRED")
    if iat > now + 300:
        raise AdminAuthError("Firebase ID token issued-at timestamp is invalid.", status_code=401, code="INVALID_TOKEN_IAT")


def _fetch_google_x509_certs(timeout: float = 4.0) -> Dict[str, str]:
    now = time.time()
    if _CERT_CACHE["certs"] and now < float(_CERT_CACHE["expires_at"]):
        return dict(_CERT_CACHE["certs"])

    req = urllib.request.Request(GOOGLE_X509_CERTS_URL, headers={"Accept": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8")
        certs = json.loads(raw)
        cc = str(resp.headers.get("Cache-Control") or "")
        max_age = 3600
        for part in cc.split(","):
            part = part.strip().lower()
            if part.startswith("max-age="):
                try:
                    max_age = max(60, int(part.split("=", 1)[1]))
                except ValueError:
                    pass
    _CERT_CACHE["certs"] = certs
    _CERT_CACHE["expires_at"] = now + max_age
    return dict(certs)


def _verify_jwt_rs256_with_x509(token: str, kid: str) -> Optional[Dict[str, Any]]:
    """Verifies JWT RS256 signature using cryptography / PyJWT if installed."""
    certs = _fetch_google_x509_certs()
    pem = certs.get(kid)
    if not pem:
        raise AdminAuthError("Unknown Firebase signing key ID (kid).", status_code=401, code="UNKNOWN_SIGNING_KEY")

    # Attempt 1: google-auth or pyjwt
    try:
        import jwt as pyjwt  # type: ignore
        from cryptography.x509 import load_pem_x509_certificate  # type: ignore

        cert_obj = load_pem_x509_certificate(pem.encode("utf-8"))
        decoded = pyjwt.decode(
            token,
            key=cert_obj.public_key(),
            algorithms=["RS256"],
            audience=FIREBASE_PROJECT_ID,
            issuer=FIREBASE_ISSUER,
        )
        return dict(decoded)
    except ImportError:
        pass
    except Exception as exc:
        raise AdminAuthError(f"Firebase JWT signature verification failed: {exc}", status_code=401, code="INVALID_SIGNATURE") from exc

    # Attempt 2: raw cryptography RS256 verification without PyJWT
    try:
        from cryptography.hazmat.primitives import hashes  # type: ignore
        from cryptography.hazmat.primitives.asymmetric import padding  # type: ignore
        from cryptography.x509 import load_pem_x509_certificate  # type: ignore

        signing_input, b64_sig = token.rsplit(".", 1)
        signature = _b64url_decode(b64_sig)
        cert_obj = load_pem_x509_certificate(pem.encode("utf-8"))
        cert_obj.public_key().verify(
            signature,
            signing_input.encode("ascii"),
            padding.PKCS1v15(),
            hashes.SHA256(),
        )
        _, claims = parse_unverified_jwt(token)
        _validate_standard_firebase_claims(claims)
        return claims
    except ImportError:
        return None
    except AdminAuthError:
        raise
    except Exception as exc:
        raise AdminAuthError(f"Cryptographic Firebase signature invalid: {exc}", status_code=401, code="INVALID_SIGNATURE") from exc


def _verify_via_firebase_lookup(id_token: str, api_key: Optional[str] = None) -> Dict[str, Any]:
    """Server-side verification fallback using Firebase Identity Toolkit accounts:lookup."""
    key = api_key or _resolve_firebase_web_api_key()
    if not key:
        raise AdminAuthError(
            "Server lacks RS256 verification libraries and FIREBASE_API_KEY to verify Firebase ID tokens.",
            status_code=503,
            code="TOKEN_VERIFIER_UNAVAILABLE",
        )
    url = f"{IDENTITY_TOOLKIT_LOOKUP_URL}?key={key}"
    payload = json.dumps({"idToken": id_token}).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=payload,
        headers={"Content-Type": "application/json", "Accept": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=5.0) as resp:
            data = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        raise AdminAuthError("Firebase rejected the supplied ID token.", status_code=401, code="INVALID_FIREBASE_TOKEN") from exc
    except Exception as exc:
        raise AdminAuthError(f"Firebase verification network error: {exc}", status_code=503, code="FIREBASE_VERIFY_UNREACHABLE") from exc

    users = data.get("users") or []
    if not users:
        raise AdminAuthError("No Firebase user found for supplied ID token.", status_code=401, code="USER_NOT_FOUND")
    user = users[0]
    _, jwt_claims = parse_unverified_jwt(id_token)
    _validate_standard_firebase_claims(jwt_claims)
    custom_attrs = {}
    if user.get("customAttributes"):
        try:
            custom_attrs = json.loads(user["customAttributes"])
        except Exception:
            custom_attrs = {}
    merged = dict(jwt_claims)
    merged.update(custom_attrs)
    merged["uid"] = str(user.get("localId") or merged.get("sub") or "")
    merged["sub"] = merged["uid"]
    merged["email"] = str(user.get("email") or merged.get("email") or "")
    merged["email_verified"] = bool(user.get("emailVerified", merged.get("email_verified", False)))
    return merged


def _resolve_firebase_web_api_key() -> str:
    env_key = os.environ.get("STRICTRECORDS_FIREBASE_API_KEY") or os.environ.get("FIREBASE_API_KEY") or ""
    if env_key.strip():
        return env_key.strip()
    cfg_path = os.path.join(os.path.dirname(__file__), "firebase_client_config.json")
    if os.path.isfile(cfg_path):
        try:
            with open(cfg_path, "r", encoding="utf-8") as fp:
                cfg = json.load(fp)
            return str(cfg.get("api_key") or "").strip()
        except Exception:
            pass
    return ""


def verify_firebase_id_token(id_token: str) -> Dict[str, Any]:
    """Verifies a Firebase ID token and returns its trusted claim dictionary."""
    token = (id_token or "").strip()
    if not token:
        raise AdminAuthError("Authorization Bearer Firebase ID token is required.", status_code=401, code="UNAUTHENTICATED")

    if _CUSTOM_TOKEN_VERIFIER is not None:
        claims = _CUSTOM_TOKEN_VERIFIER(token)
        if not isinstance(claims, dict):
            raise AdminAuthError("Invalid Firebase ID token.", status_code=401, code="INVALID_FIREBASE_TOKEN")
        _validate_standard_firebase_claims(claims)
        return dict(claims)

    header, unverified_claims = parse_unverified_jwt(token)
    _validate_standard_firebase_claims(unverified_claims)
    if header.get("alg") != "RS256" or not header.get("kid"):
        raise AdminAuthError("Unsigned or non-RS256 Firebase ID tokens are forbidden.", status_code=401, code="INVALID_TOKEN_ALG")

    try:
        verified = _verify_jwt_rs256_with_x509(token, str(header["kid"]))
        if verified is not None:
            return verified
    except AdminAuthError:
        raise
    except Exception:
        # Network certificate fetch may fail or offline; fall back to Firebase REST check only if reachable
        pass

    return _verify_via_firebase_lookup(token)


def _csv_set(raw: Optional[str]) -> set:
    if not raw:
        return set()
    return {item.strip().lower() for item in str(raw).split(",") if item.strip()}


def _server_allowlists(db: Any = None) -> Tuple[set, set]:
    uids = _csv_set(os.environ.get("STRICTRECORDS_ADMIN_UIDS"))
    emails = _csv_set(os.environ.get("STRICTRECORDS_ADMIN_EMAILS"))
    if db is not None:
        try:
            db_uids = db.get_config_value("authorized_admin_uids", "")
            db_emails = db.get_config_value("authorized_admin_emails", "")
            uids |= {item.strip() for item in str(db_uids).split(",") if item.strip()}
            emails |= _csv_set(db_emails)
        except Exception:
            pass
    return uids, emails


def evaluate_admin_claims(claims: Dict[str, Any], db: Any = None) -> AdminPrincipal:
    """Evaluates whether verified Firebase claims grant administrator authority."""
    uid = str(claims.get("sub") or claims.get("user_id") or claims.get("uid") or "").strip()
    email = str(claims.get("email") or "").strip().lower()
    email_verified = bool(claims.get("email_verified", False))
    name = str(claims.get("name") or email or uid)

    if not uid:
        raise AdminAuthError("Verified Firebase token has no user ID.", status_code=401, code="UNAUTHENTICATED")

    roles_claim = claims.get("roles")
    roles_norm = {str(r).strip().lower() for r in roles_claim} if isinstance(roles_claim, (list, tuple, set)) else set()
    role_str = str(claims.get("role") or "").strip().lower()
    has_custom_claim = bool(claims.get("admin") is True or role_str == "admin" or "admin" in roles_norm)

    allow_uids, allow_emails = _server_allowlists(db)
    in_uid_allowlist = uid in allow_uids or uid.lower() in allow_uids
    in_email_allowlist = bool(email and email_verified and email in allow_emails)

    if has_custom_claim:
        return AdminPrincipal(
            uid=uid,
            email=email,
            email_verified=email_verified,
            name=name,
            role="admin",
            auth_method="firebase_custom_claim",
            claims=claims,
        )

    if in_uid_allowlist or in_email_allowlist:
        return AdminPrincipal(
            uid=uid,
            email=email,
            email_verified=email_verified,
            name=name,
            role="admin",
            auth_method="server_allowlist",
            claims=claims,
        )

    raise AdminAuthError(
        "Authenticated Firebase user does not possess administrator privileges.",
        status_code=403,
        code="ADMIN_ROLE_REQUIRED",
    )


def extract_bearer_token(handler: Any) -> Optional[str]:
    headers = getattr(handler, "headers", None)
    if headers is None:
        return None
    auth_header = ""
    if hasattr(headers, "get"):
        auth_header = str(headers.get("Authorization") or headers.get("authorization") or "")
    if auth_header.lower().startswith("bearer "):
        return auth_header[7:].strip()
    return None


def _audit_admin_auth(
    db: Any,
    admin_user: str,
    action_type: str,
    field_changed: str,
    old_value: Any,
    new_value: Any,
    device_id: str = "standalone_admin_console",
) -> None:
    if db is None:
        return
    try:
        db.record_admin_audit(
            admin_user=admin_user,
            action_type=action_type,
            field_changed=field_changed,
            old_value=old_value,
            new_value=new_value,
            device_id=device_id,
        )
    except Exception as exc:
        logger.warning(f"Failed to persist admin audit entry ({action_type}): {exc}")


def verify_admin_request(
    handler: Any,
    body: Optional[Dict[str, Any]] = None,
    action_name: str = "",
    db: Any = None,
    device_id: str = "standalone_admin_console",
) -> Tuple[bool, Dict[str, Any], int]:
    """
    Strictly verifies incoming HTTP admin requests using server-side Firebase Bearer tokens
    and trusted custom claims / server-side allowlists.

    Never reads client-supplied `is_admin`, `admin_override`, or hidden UI flags.
    Records every granted and denied attempt in `admin_audit_logs`.
    """
    resolved_db = db or getattr(handler, "db", None)
    path = getattr(handler, "path", action_name or "/api/admin")
    action_label = action_name or str(path).split("?", 1)[0]
    token = extract_bearer_token(handler)

    if not token:
        err_payload = {
            "success": False,
            "error": "Administrator Firebase Bearer authentication is required.",
            "code": "UNAUTHENTICATED",
        }
        _audit_admin_auth(
            resolved_db,
            admin_user="unauthenticated",
            action_type="ADMIN_AUTH_DENIED",
            field_changed=action_label,
            old_value="NONE",
            new_value="401_MISSING_BEARER_TOKEN",
            device_id=device_id,
        )
        return False, err_payload, 401

    try:
        claims = verify_firebase_id_token(token)
        principal = evaluate_admin_claims(claims, db=resolved_db)
    except AdminAuthError as exc:
        sub_hint = "invalid_token"
        if exc.status_code == 403:
            _, unverified = parse_unverified_jwt(token) if "." in token else ({}, {})
            sub_hint = str(unverified.get("email") or unverified.get("sub") or "authenticated_non_admin")
        _audit_admin_auth(
            resolved_db,
            admin_user=sub_hint,
            action_type="ADMIN_AUTH_DENIED",
            field_changed=action_label,
            old_value=exc.code,
            new_value=f"{exc.status_code}:{exc.message}",
            device_id=device_id,
        )
        return False, {"success": False, "error": exc.message, "code": exc.code}, exc.status_code

    _audit_admin_auth(
        resolved_db,
        admin_user=principal.email or principal.uid,
        action_type="ADMIN_ACTION_AUTHORIZED",
        field_changed=action_label,
        old_value=principal.auth_method,
        new_value=f"uid={principal.uid}",
        device_id=device_id,
    )
    ctx = principal.to_dict()
    ctx["action"] = action_label
    ctx["success"] = True
    return True, ctx, 200


def enforce_admin_context_or_raise(
    *,
    handler: Any = None,
    admin_context: Optional[Dict[str, Any]] = None,
    db: Any = None,
    action_name: str = "PRIVILEGED_OPERATION",
) -> Dict[str, Any]:
    """
    Reusable guard for service layers (`HourlyAdminService`, `gemma_privilege_ops`, etc.).
    - If `handler` is supplied, validates Bearer token + claims via `verify_admin_request`.
    - If `admin_context` is supplied, validates verified server-issued admin context
      (never trusting raw unverified client `is_admin` dicts).
    """
    if handler is not None:
        ok, payload, status = verify_admin_request(handler, action_name=action_name, db=db)
        if not ok:
            raise AdminAuthError(
                payload.get("error", "Administrator authorization required."),
                status_code=status,
                code=payload.get("code", "UNAUTHORIZED"),
            )
        return payload

    if admin_context is not None:
        token = str(admin_context.get("firebase_id_token") or admin_context.get("id_token") or "").strip()
        if token:
            claims = verify_firebase_id_token(token)
            principal = evaluate_admin_claims(claims, db=db)
            return principal.to_dict()
        # Reject untrusted/client-forged admin_context missing server verification marker
        if admin_context.get("_server_verified") is True and admin_context.get("role") == "admin" and admin_context.get("uid"):
            return dict(admin_context)
        raise AdminAuthError(
            "Admin context is not backed by a server-verified Firebase admin session.",
            status_code=403,
            code="ADMIN_ROLE_REQUIRED",
        )

    raise AdminAuthError("Missing administrator authorization credentials.", status_code=401, code="UNAUTHENTICATED")
