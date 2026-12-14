"""Resolve legacy score-event ownership before exposing an account ledger."""
import json


def filter_account_score_events(conn, events, account_id):
    if account_id is None:
        return events
    activities = {row['activity_id']: row['account_id'] for row in conn.execute(
        'SELECT activity_id,account_id FROM scheduled_activities')}
    proofs = {row['evidence_id']: row['user_id'] for row in conn.execute(
        'SELECT evidence_id,user_id FROM proof_reviews')}
    devices = {row['device_id']: row['user_id'] for row in conn.execute(
        'SELECT device_id,user_id FROM devices')}
    selected = []
    for original in events:
        event = dict(original)
        try:
            audit = json.loads(event.get('audit_json') or '{}')
            audit = audit if isinstance(audit, dict) else {}
        except (TypeError, ValueError):
            audit = {}
        owner = audit.get('account_id') or audit.get('user_id')
        task = event.get('related_task_id') or audit.get('activity_id') or audit.get('scheduled_activity_id')
        owner = owner or activities.get(task) or proofs.get(event.get('evidence_id')) or devices.get(event.get('device_id'))
        # Events belong to the authenticated primary account or its migrated legacy alias.
        accepted_owners = {account_id}
        try:
            from core.database import read_system_config
            active_uid = str(read_system_config(conn, "active_firebase_uid", "") or "").strip()
            legacy_alias = str(read_system_config(conn, "legacy_account_alias", "user_lok") or "user_lok").strip()
            if active_uid and account_id in (active_uid, legacy_alias):
                accepted_owners.update({active_uid, legacy_alias})
        except Exception:
            pass
        if owner in accepted_owners:
            selected.append(original)
    return selected


def resolve_canonical_account_id(conn, authenticated_uid: str = "", fallback_account: str = "user_lok") -> str:
    """Maps a verified Firebase UID cleanly onto the single unified StrictRecords profile."""
    uid = str(authenticated_uid or "").strip()
    if uid:
        return uid
    try:
        from core.database import read_system_config
        active_uid = str(read_system_config(conn, "active_firebase_uid", "") or "").strip()
        if active_uid:
            return active_uid
    except Exception:
        pass
    return fallback_account
