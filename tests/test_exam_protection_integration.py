import json
from datetime import datetime,timezone,timedelta
from pathlib import Path
from xml.etree import ElementTree as ET

import pytest

from core.database import StrictRecordsDB
from core.prebooking_schedule import PrebookingSchedule
from core.exam_protection import current_protection,reconcile_confirmed_activity_excuses
from windows.exam_protection import WindowsExamResume,task_xml,NS


def exam_store(tmp_path):
    db=StrictRecordsDB(str(tmp_path/'actual-schema.db'))
    now=datetime(2026,11,13,12,tzinfo=timezone.utc)
    store=PrebookingSchedule(db,now=lambda:now)
    text=b'BEGIN:VCALENDAR\nVERSION:2.0\nBEGIN:VEVENT\nUID:protected-exam\nSUMMARY:Data Structures\nDTSTART:20261114T090000Z\nDTEND:20261114T110000Z\nEND:VEVENT\nEND:VCALENDAR\n'
    report=store.import_files('user_lok','EXAM',[('timetable.ics',text)])
    return db,store,report


def ledger_snapshot(db):
    with db._connect() as c:
        tables=[r[0] for r in c.execute("SELECT name FROM sqlite_master WHERE type='table'") if any(s in r[0] for s in ('score','point','penalt','reward'))]
        return {t:[tuple(r) for r in c.execute('SELECT * FROM "'+t+'" ORDER BY rowid')] for t in tables}


def test_real_schema_projection_offline_boundaries_cancellation_and_ledger(tmp_path):
    db,s,doc=exam_store(tmp_path)
    with db._connect() as c:
        for hour in (8,10,12):
            target=f'2026-11-14T{hour:02}:00:00+00:00'
            c.execute("INSERT INTO scheduled_activities(activity_id,account_id,type,date,scheduled_time,window_start,window_end,notification_time,status,points) VALUES(?, 'user_lok','HOURLY','2026-11-14',?,?,?,?, 'SCHEDULED',0)",(f'HOURLY-{hour}',target,target,target,target))
    before=ledger_snapshot(db)
    r=s.confirm('user_lok',doc['import_id'],[{'candidate_id':doc['records'][0]['candidate_id']}],'confirm-test',True)['records'][0]
    assert ledger_snapshot(db)==before
    with db._connect() as c:
        assert c.execute('SELECT type FROM scheduled_activities WHERE activity_id=?',('ACT-'+r['booking_id'],)).fetchone()[0]=='EXAM'
        assert c.execute("SELECT status FROM scheduled_activities WHERE activity_id='HOURLY-10'").fetchone()[0]=='EXCUSED'
        assert c.execute("SELECT status FROM scheduled_activities WHERE activity_id='HOURLY-8'").fetchone()[0]=='SCHEDULED'
    assert current_protection(db,datetime(2026,11,14,8,59,tzinfo=timezone.utc)) is None
    assert current_protection(db,datetime(2026,11,14,9,tzinfo=timezone.utc))
    assert current_protection(db,datetime(2026,11,14,11,29,tzinfo=timezone.utc))
    assert current_protection(db,datetime(2026,11,14,11,30,tzinfo=timezone.utc)) is None
    restarted=PrebookingSchedule(StrictRecordsDB(db.db_path),now=s.now)
    restarted.device_ack('user_lok','A55',{'applied_versions':{r['booking_id']:1}})
    assert restarted.list_records('user_lok')[0]['device_acknowledgments']['A55']['version']==1
    restarted.cancel('user_lok',r['booking_id'],1)
    assert current_protection(db,datetime(2026,11,14,10,tzinfo=timezone.utc)) is None
    assert ledger_snapshot(db)==before


def test_resume_task_uses_user_context_exact_verified_path_and_recovery():
    xml=ET.fromstring(task_xml('C:/Apps/StrictRecords/StrictRoutines.exe',datetime(2026,11,14,11,30,tzinfo=timezone.utc),'a'*32,'S-1-5-21-123'))
    find=lambda name:xml.find('.//{'+NS+'}'+name).text
    assert find('LogonType')=='InteractiveToken' and find('RunLevel')=='LeastPrivilege'
    assert find('StartWhenAvailable')=='true' and find('WakeToRun')=='true'
    assert find('MultipleInstancesPolicy')=='IgnoreNew'
    assert find('Command')=='C:/Apps/StrictRecords/StrictRoutines.exe'
    assert find('Arguments')=='--exam-resume '+'a'*32
    assert find('StartBoundary')=='2026-11-14T11:30:00+00:00'


def test_unsigned_executable_cannot_register_task_or_authorize_exit(tmp_path):
    exe=tmp_path/'StrictRoutines.exe';exe.write_bytes(b'unsigned fixture')
    calls=[]
    class Process:returncode=0;stdout='NotSigned'
    resume=WindowsExamResume(tmp_path/'state',run=lambda *a,**k:(calls.append(a),Process())[1])
    with pytest.raises(ValueError,match='signed'):
        resume.prepare(exe,exe,{'resume_ms':1000},'S-1-5-21-123')
    assert len(calls)==1 and not list((tmp_path/'state').glob('*.json'))


def test_stale_device_ack_does_not_claim_sync(tmp_path):
    db,s,doc=exam_store(tmp_path)
    r=s.confirm('user_lok',doc['import_id'],[{'candidate_id':doc['records'][0]['candidate_id']}],'r',True)['records'][0]
    with pytest.raises(ValueError):s.device_ack('user_lok','A55',{'applied_versions':{r['booking_id']:99}})
    assert s.list_records('user_lok')[0]['sync_status']=='PENDING_DEVICE_ACK'
