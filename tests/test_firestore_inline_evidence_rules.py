"""Static/structural contract checks for Firestore inline evidence rules, indexes, and Android sync parity."""

import json
import re
import subprocess
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
FIRESTORE_RULES_PATH = REPO_ROOT / "firestore.rules"
FIRESTORE_INDEXES_PATH = REPO_ROOT / "firestore.indexes.json"
SYNC_ENGINE_PATH = (
    REPO_ROOT
    / "android"
    / "app"
    / "src"
    / "main"
    / "java"
    / "com"
    / "strictrecords"
    / "app"
    / "FirebaseFirestoreSyncEngine.kt"
)


def _extract_block(text: str, start_marker: str) -> str:
    idx = text.find(start_marker)
    assert idx != -1, f"Marker not found: {start_marker}"
    if start_marker.endswith("{"):
        brace_start = idx + len(start_marker) - 1
    else:
        brace_start = text.find("{", idx + len(start_marker))
    assert brace_start != -1, f"Opening brace not found after: {start_marker}"
    depth = 0
    for pos in range(brace_start, len(text)):
        ch = text[pos]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[brace_start : pos + 1]
    raise AssertionError(f"Unclosed block for {start_marker}")


def _extract_rules_evidence_allowed_fields(rules_text: str) -> list[str]:
    fn_block = _extract_block(rules_text, "function isValidEvidenceDoc(data)")
    match = re.search(r"let\s+allowed\s*=\s*\[(.*?)\];", fn_block, flags=re.DOTALL)
    assert match is not None, "allowed list not found in isValidEvidenceDoc"
    return re.findall(r"'([^']+)'", match.group(1))


def _extract_kotlin_allowed_evidence_fields(sync_text: str) -> list[str]:
    match = re.search(
        r"val\s+ALLOWED_EVIDENCE_FIELDS\s*:\s*Set<String>\s*=\s*setOf\((.*?)\)",
        sync_text,
        flags=re.DOTALL,
    )
    assert match is not None, "ALLOWED_EVIDENCE_FIELDS not found in FirebaseFirestoreSyncEngine.kt"
    return re.findall(r'"([^"]+)"', match.group(1))


def test_firestore_indexes_exempts_inline_payload_fields_from_indexing():
    data = json.loads(FIRESTORE_INDEXES_PATH.read_text(encoding="utf-8"))
    overrides = data.get("fieldOverrides", [])
    assert isinstance(overrides, list) and len(overrides) >= 2

    by_field = {
        (item.get("collectionGroup"), item.get("fieldPath")): item
        for item in overrides
    }
    for field_name in ("inline_payload_b64", "inline_preview_b64"):
        entry = by_field.get(("evidence", field_name))
        assert entry is not None, f"Missing fieldOverride for evidence.{field_name}"
        assert entry.get("indexes") == [], f"evidence.{field_name} must disable all single-field indexes"


def test_exact_allowlist_parity_between_firestore_rules_and_sync_engine():
    rules_text = FIRESTORE_RULES_PATH.read_text(encoding="utf-8")
    sync_text = SYNC_ENGINE_PATH.read_text(encoding="utf-8")

    rules_fields = _extract_rules_evidence_allowed_fields(rules_text)
    kotlin_fields = _extract_kotlin_allowed_evidence_fields(sync_text)

    assert len(rules_fields) == len(set(rules_fields)), "Duplicate fields in firestore.rules isValidEvidenceDoc"
    assert len(kotlin_fields) == len(set(kotlin_fields)), "Duplicate fields in ALLOWED_EVIDENCE_FIELDS"

    rules_set = set(rules_fields)
    kotlin_set = set(kotlin_fields)
    assert rules_set == kotlin_set, (
        f"Allowlist drift between firestore.rules and FirebaseFirestoreSyncEngine.kt: "
        f"only_in_rules={sorted(rules_set - kotlin_set)}, "
        f"only_in_kotlin={sorted(kotlin_set - rules_set)}"
    )

    required_inline_fields = {
        "owner_uid",
        "evidence_id",
        "submission_id",
        "batch_id",
        "upload_provider",
        "storage_mode",
        "sync_fidelity",
        "payload_format",
        "inline_payload_b64",
        "inline_preview_b64",
        "original_byte_size",
        "stored_byte_size",
        "original_sha256",
        "derivative_sha256",
        "transformation_type",
        "acknowledged_at",
        "acknowledged_at_ms",
        "analysis_job_id",
        "analysis_state",
        "analysis_provider",
        "analysis_requested_at",
        "analysis_completed_at",
    }
    missing = required_inline_fields - rules_set
    assert not missing, f"Missing required inline evidence fields: {sorted(missing)}"

    # Ensure sync engine filters using ALLOWED_EVIDENCE_FIELDS rather than an ad-hoc subset
    assert "k in ALLOWED_EVIDENCE_FIELDS" in sync_text
    assert "sanitizeEvidenceDocMap" in sync_text


def test_firestore_rules_evidence_security_ownership_and_bounds():
    rules_text = FIRESTORE_RULES_PATH.read_text(encoding="utf-8")

    evidence_match_block = _extract_block(rules_text, "match /evidence/{evidenceId} {")
    assert "allow read: if isWorkspaceAuthorized(workspaceId);" in evidence_match_block
    assert "allow read: if true" not in evidence_match_block

    # Create enforces owner_uid == request.auth.uid when owner_uid or inline payloads are written
    assert "allow create: if isWorkspaceAuthorized(workspaceId) &&" in evidence_match_block
    assert "isValidEvidenceDoc(request.resource.data)" in evidence_match_block
    assert "'inline_payload_b64' in request.resource.data" in evidence_match_block
    assert "'inline_preview_b64' in request.resource.data" in evidence_match_block
    assert "request.resource.data.owner_uid == request.auth.uid" in evidence_match_block

    # Update preserves SetOptions.merge() for paired workspace members while protecting inline payloads & immutable IDs
    assert "allow update: if isWorkspaceAuthorized(workspaceId) &&" in evidence_match_block
    assert "areImmutableFieldsUnchanged(['evidence_id', 'submission_id'])" in evidence_match_block
    assert "areImmutableFieldsUnchanged(['owner_uid'])" in evidence_match_block
    assert "!isInlinePayloadModifiedOnUpdate()" in evidence_match_block

    inline_mod_fn = _extract_block(rules_text, "function isInlinePayloadModifiedOnUpdate()")
    assert "'inline_payload_b64'" in inline_mod_fn
    assert "'inline_preview_b64'" in inline_mod_fn

    # Storage path traversal rejection and inline storage_mode binding
    storage_path_fn = _extract_block(rules_text, "function isValidEvidenceStoragePath(data, pathVal)")
    assert '!pathVal.matches(".*\\\\.\\\\..*")' in storage_path_fn
    assert "pathVal.matches(\"^firestore_inline/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$\")" in storage_path_fn
    assert "data.get('storage_mode', '') in ['firestore_inline', 'firestore_inline_spark']" in storage_path_fn
    assert "('inline_payload_b64' in data || 'inline_preview_b64' in data)" in storage_path_fn

    # Inline payload size bounds (<= 750000) and optional sync_fidelity for legacy/Cloud Storage docs
    valid_doc_fn = _extract_block(rules_text, "function isValidEvidenceDoc(data)")
    assert "isValidEvidenceStoragePath(data, data.storage_path)" in valid_doc_fn
    assert "data.inline_payload_b64.size() <= 750000" in valid_doc_fn
    assert "data.inline_preview_b64.size() <= 750000" in valid_doc_fn
    assert (
        "!('sync_fidelity' in data) || data.sync_fidelity in ['ORIGINAL_EVIDENCE_SYNCED', 'INLINE_PREVIEW_SYNCED']"
        in valid_doc_fn
    )

    # Sync envelope key count cap (<= 60)
    envelope_fn = _extract_block(rules_text, "function isValidSyncEnvelope(data)")
    assert "data.keys().size() <= 60" in envelope_fn


def test_firestore_indexes_json_is_not_gitignored():
    gitignore_text = (REPO_ROOT / ".gitignore").read_text(encoding="utf-8")
    lines = {line.strip() for line in gitignore_text.splitlines()}
    assert "!/firestore.indexes.json" in lines
    assert "!/firestore.rules" in lines

    proc = subprocess.run(
        ["git", "check-ignore", "firestore.indexes.json"],
        cwd=REPO_ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    assert proc.returncode != 0, f"firestore.indexes.json must not be gitignored: {proc.stdout}"
