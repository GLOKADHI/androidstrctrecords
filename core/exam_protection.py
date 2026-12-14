"""Shared runtime policy for confirmed exam windows; contains no points writer."""
import json
import sqlite3
from datetime import datetime,timedelta,timezone
from zoneinfo import ZoneInfo

from core.prebooking_schedule import active_protection


def reconcile_confirmed_activity_excuses(conn,account):
    if not conn.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='prebooking_records'").fetchone():return
    from core.prebooking_projection import reconcile_excuses
    records=[json.loads(r[0]) for r in conn.execute('SELECT payload_json FROM prebooking_records WHERE account_id=?',(account,))]
    reconcile_excuses(conn,account,records)


def confirmed_exam_records(db,account=None):
    records=[]
    with db._connect() as c:
        if c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='prebooking_records'").fetchone():
            query="SELECT payload_json FROM prebooking_records"+(" WHERE account_id=?" if account else "")
            records=[json.loads(r[0]) for r in c.execute(query,(account,) if account else ())]
        # Existing approved exams are migrated as projections without modifying their historical records.
        if c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='exam_prebookings'").fetchone():
            cursor=c.execute("SELECT * FROM exam_prebookings WHERE status IN ('EXAM_APPROVED','EXAM_SCHEDULED','EXAM_ACTIVE','CONFIRMED')")
            names=[d[0] for d in cursor.description]
            for row in cursor:
                old=dict(zip(names,row));key=old['booking_id']
                if any(r['booking_id']==key for r in records) or account and old.get('account_id')!=account:continue
                try:
                    extracted=json.loads(old.get('extracted_data_json') or '{}')
                    tz=ZoneInfo(extracted.get('timezone') or 'Asia/Kolkata')
                    start=datetime.fromisoformat(old['exam_date']+'T'+old['official_start_time']).replace(tzinfo=tz)
                    end=datetime.fromisoformat(old['exam_date']+'T'+old['official_end_time']).replace(tzinfo=tz)
                    if end<=start:end+=timedelta(days=1)
                    records.append({'booking_id':key,'kind':'EXAM','status':'CONFIRMED','version':old.get('version',1),
                                    'start':start.isoformat(),'end':end.isoformat(),'legacy_projection':True})
                except (ValueError,TypeError,KeyError):continue
    return records


def current_protection(db,now=None,account='user_lok'):
    now=now or datetime.now(timezone.utc)
    if now.tzinfo is None:now=now.replace(tzinfo=ZoneInfo('Asia/Kolkata'))
    return active_protection(confirmed_exam_records(db,account),int(now.timestamp()*1000))


def suppress_routine(db,now=None,account='user_lok'):
    if current_protection(db,now,account) is not None:
        return True
    try:
        from core.family_mode_policy import is_family_mode_active
        if is_family_mode_active(db,now,account):
            return True
    except Exception:
        pass
    return False
