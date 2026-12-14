import contextlib
import json
import sqlite3
from datetime import datetime,timezone,timedelta

import pytest

from core.prebooking_schedule import PrebookingSchedule,protection_windows,active_protection
from core.prebooking_documents import GemmaDocumentExtractor


class DB:
    def __init__(self,path):self.db_path=str(path)
    @contextlib.contextmanager
    def _connect(self):
        c=sqlite3.connect(self.db_path)
        try:
            yield c;c.commit()
        except Exception:c.rollback();raise
        finally:c.close()


def record(name,start,end,**extras):
    return dict(booking_id=name,version=1,kind='EXAM',status='CONFIRMED',start=start,end=end,**extras)


def test_exact_start_and_thirty_minute_resume_without_prep_buffer():
    rows=[record('A','2026-11-14T09:00:00+05:30','2026-11-14T11:00:00+05:30')]
    at=lambda h,m:int(datetime(2026,11,14,h,m,tzinfo=timezone(timedelta(hours=5,minutes=30))).timestamp()*1000)
    assert active_protection(rows,at(8,59)) is None
    assert active_protection(rows,at(9,0))
    assert active_protection(rows,at(11,29))
    assert active_protection(rows,at(11,30)) is None


def test_overlapping_buffers_merge_but_later_exam_is_independent():
    rows=[record('A','2026-11-14T09:00:00Z','2026-11-14T11:00:00Z'),
          record('B','2026-11-14T11:15:00Z','2026-11-14T12:00:00Z'),
          record('C','2026-11-14T14:00:00Z','2026-11-14T16:00:00Z')]
    windows=protection_windows(rows)
    assert len(windows)==2 and windows[0]['exam_ids']==['A','B']
    assert windows[0]['resume_ms']==int(datetime(2026,11,14,12,30,tzinfo=timezone.utc).timestamp()*1000)
    rows[1]['status']='CANCELLED';assert protection_windows(rows)[0]['exam_ids']==['A']


def timetable(count=1):
    events=''
    for n in range(count):
        events+=f'BEGIN:VEVENT\nUID:exam-{n}\nSUMMARY:Exam {n}\nDTSTART:202611{14+n:02}T090000Z\nDTEND:202611{14+n:02}T110000Z\nEND:VEVENT\n'
    return ('BEGIN:VCALENDAR\nVERSION:2.0\n'+events+'END:VCALENDAR\n').encode()


def store(tmp_path,count=1):
    db=DB(tmp_path/'bookings.db');now=datetime(2026,11,13,12,tzinfo=timezone.utc)
    scheduler=PrebookingSchedule(db,now=lambda:now)
    imported=scheduler.import_files('acct','EXAM',[('exam.ics',timetable(count))])
    selections=[{'candidate_id':x['candidate_id']} for x in imported['records']]
    return scheduler,imported,selections


def test_confirm_then_restart_retry_is_durable_and_creates_no_point_table(tmp_path):
    s,doc,selection=store(tmp_path)
    assert s.list_records('acct')==[]
    with pytest.raises(ValueError):s.confirm('acct',doc['import_id'],selection,'req',False)
    result=s.confirm('acct',doc['import_id'],selection,'req',True)
    r=result['records'][0]
    assert r['start']=='2026-11-14T09:00:00+00:00' and r['resume_at']=='2026-11-14T11:30:00+00:00'
    assert r['application_status']=='SUBMITTED' and r['schedule_status']=='SCHEDULED'
    restarted=PrebookingSchedule(s.db,now=lambda:datetime(2026,11,15,tzinfo=timezone.utc))
    assert restarted.confirm('acct',doc['import_id'],selection,'req',True)==result
    assert len(restarted.list_records('acct'))==1
    with s.db._connect() as c:
        tables={r[0] for r in c.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    assert 'score_events' not in tables


def test_more_than_four_requires_selection_and_all_or_nothing(tmp_path):
    s,doc,selection=store(tmp_path,5)
    assert len(doc['records'])==5
    with pytest.raises(ValueError):s.confirm('acct',doc['import_id'],selection,'too-many',True)
    assert s.list_records('acct')==[]
    assert len(s.confirm('acct',doc['import_id'],selection[:4],'four',True)['records'])==4


def test_cancel_and_changed_time_keep_stable_id_and_increment_version(tmp_path):
    s,doc,selection=store(tmp_path)
    original=s.confirm('acct',doc['import_id'],selection,'first',True)['records'][0]
    update=[dict(selection[0],booking_id=original['booking_id'],expected_version=1,
        corrections={'start':'2026-11-14T10:00:00Z','end':'2026-11-14T12:00:00Z'})]
    changed=s.confirm('acct',doc['import_id'],update,'changed',True)['records'][0]
    assert changed['version']==2 and changed['booking_id']==original['booking_id']
    with pytest.raises(ValueError):s.cancel('acct',original['booking_id'],1)
    assert s.cancel('acct',original['booking_id'],2)['version']==3
    assert s.state('acct')['protection_windows']==[]


def test_cross_account_import_and_request_reuse_rejected(tmp_path):
    s,doc,selection=store(tmp_path)
    with pytest.raises(ValueError):s.confirm('other',doc['import_id'],selection,'req',True)
    s.confirm('acct',doc['import_id'],selection,'req',True)
    with pytest.raises(ValueError):s.confirm('acct',doc['import_id'],[dict(selection[0],corrections={'exam_name':'Different'})],'req',True)


def test_overlapping_real_exams_blocked_without_partial_batch(tmp_path):
    s,doc,selection=store(tmp_path,2)
    selection[1]['corrections']={'start':'2026-11-14T10:00:00Z','end':'2026-11-14T12:00:00Z'}
    with pytest.raises(ValueError,match='conflict'):s.confirm('acct',doc['import_id'],selection,'conflict',True)
    assert s.list_records('acct')==[]


def test_overnight_and_timezone_offsets_are_compared_as_instants():
    w=protection_windows([record('A','2026-11-14T23:00:00+05:30','2026-11-15T01:00:00+05:30')])[0]
    assert w['resume_ms']-w['start_ms']==150*60000
    assert protection_windows([dict(record('x','2026-11-14T09:00:00Z','2026-11-14T11:00:00Z'),status='NEEDS_REVIEW')])==[]
