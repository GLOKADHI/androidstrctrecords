"""Project confirmed records into existing activities without touching any score/history table."""
import json
from datetime import timedelta

from core.prebooking_schedule import timestamp,protection_windows


TERMINAL={'VERIFIED','COMPLETED','SUBMITTED','VALIDATING','AI_PROVISIONAL','REJECTED','MISSED','CLOSED'}


def _columns(c,table):return {r[1] for r in c.execute('PRAGMA table_info('+table+')')}


def project_record(c,r):
    columns=_columns(c,'scheduled_activities')
    if not columns:return
    start=timestamp(r['start'])
    is_manual=bool(r.get('is_manual_end') or r.get('end')=='UNKNOWN — MANUAL END')
    if is_manual:
        if r.get('actual_end_time'):
            end=timestamp(r['actual_end_time'])
        else:
            end=start+timedelta(hours=12)
    else:
        end=timestamp(r['end'])
    kind=r['kind'];key='ACT-'+r['booking_id']
    fields=r['fields'];value=lambda k:fields.get(k,{}).get('normalized') or ''
    title=value('exam_name') or value('movie_title') or f"{value('origin')} → {value('destination')}"
    details={'is_prebooked':True,'prebooking_id':r['booking_id'],'booking_id':r['booking_id'],
             'backend_prebooking_version':r['version'],'source_import_id':r['source_import_id'],
             'original_fields':fields,'booking_status':r['status'],'confirmed_exam_policy':kind=='EXAM'}
    begin=start;finish=end;activity_status='SCHEDULED';validation='DOCUMENT_GEMMA_CONFIRMED';configured=0
    if kind=='MOVIE':
        begin=start-timedelta(minutes=90);finish=end+timedelta(minutes=90)
        details.update(lock_start_ms=int(begin.timestamp()*1000),lock_end_ms=int(finish.timestamp()*1000),
            movie_booking_id=r['booking_id'],movie_title=value('movie_title'),cinema_name=value('cinema_name'),
            proof_window_open_ms=int((end-timedelta(minutes=5)).timestamp()*1000),proof_window_deadline_ms=int((end+timedelta(hours=1)).timestamp()*1000))
        activity_status='CONFIRMED'
    elif kind=='TRAVEL':
        begin=end;finish=end+timedelta(hours=2);configured=10
        details.update(departure_ms=int(start.timestamp()*1000),travel_end_ms=int(end.timestamp()*1000),
            proof_window_start_ms=int(begin.timestamp()*1000),proof_window_end_ms=int(finish.timestamp()*1000),
            duration_hours=(end-start).total_seconds()/3600,description=title,
            destination=value('destination'),origin=value('origin'),
            destination_place_id=value('destination_place_id'),origin_place_id=value('origin_place_id'))
    else:
        activity_status='EXCUSED' # Informational exam record; never an extra attendance obligation.
        resume_dt=(timestamp(r['actual_end_time']) if is_manual and r.get('actual_end_time') else end)+timedelta(minutes=30)
        details.update(protection_start_ms=int(start.timestamp()*1000),resume_at_ms=int(resume_dt.timestamp()*1000),is_manual_end=is_manual,actual_end_time=r.get('actual_end_time'))
    if r['status']=='CANCELLED':activity_status='CANCELLED'
    old=c.execute('SELECT status,points,details_json FROM scheduled_activities WHERE activity_id=?',(key,)).fetchone()
    points=old[1] if old else 0
    if old:
        prior=json.loads(old[2] or '{}')
        if prior.get('backend_prebooking_version',0)>=r['version']:return
        prior.update(details);details=prior
        if old[0] in TERMINAL:activity_status=old[0]
    row={'activity_id':key,'account_id':r['account_id'],'type':kind,'title':title,'date':start.date().isoformat(),
         'scheduled_time':start.isoformat(),'window_start':begin.isoformat(),'window_end':finish.isoformat(),
         'notification_time':begin.isoformat(),'status':activity_status,'points':points,'configured_points':configured,
         'validation_rule':validation,'details_json':json.dumps(details),'schedule_version':r['version'],
         'proof_requirements':'NONE' if kind in ('EXAM','MOVIE') else 'REQUIRED','is_enabled':0 if kind=='EXAM' else 1}
    row={k:v for k,v in row.items() if k in columns}
    if old:
        keys=[k for k in row if k!='activity_id']
        c.execute('UPDATE scheduled_activities SET '+','.join(k+'=?' for k in keys)+' WHERE activity_id=?',tuple(row[k] for k in keys)+(key,))
    else:c.execute('INSERT INTO scheduled_activities ('+','.join(row)+') VALUES ('+','.join('?' for _ in row)+')',tuple(row.values()))
    if kind=='MOVIE':
        proof_key=key+'-PROOF';copy=dict(row);copy.update(activity_id=proof_key,type='MOVIE_PROOF',title='Movie proof: '+title,
            window_start=(end-timedelta(minutes=5)).isoformat(),window_end=(end+timedelta(hours=1)).isoformat(),
            scheduled_time=(end-timedelta(minutes=5)).isoformat(),notification_time=(end-timedelta(minutes=5)).isoformat(),
            status='CANCELLED' if r['status']=='CANCELLED' else 'SCHEDULED',proof_requirements='REQUIRED')
        copy={k:v for k,v in copy.items() if k in columns}
        existing=c.execute('SELECT status FROM scheduled_activities WHERE activity_id=?',(proof_key,)).fetchone()
        if existing and existing[0] in TERMINAL:return
        if existing:
            keys=[k for k in copy if k!='activity_id'];c.execute('UPDATE scheduled_activities SET '+','.join(k+'=?' for k in keys)+' WHERE activity_id=?',tuple(copy[k] for k in keys)+(proof_key,))
        else:c.execute('INSERT INTO scheduled_activities ('+','.join(copy)+') VALUES ('+','.join('?' for _ in copy)+')',tuple(copy.values()))


def reconcile_excuses(c,account,records):
    if not _columns(c,'scheduled_activities'):return
    windows=protection_windows(records)
    cursor=c.execute("SELECT activity_id,type,scheduled_time,window_start,window_end,status,details_json FROM scheduled_activities WHERE account_id=? AND type IN ('HOURLY','BATH','GYM')",(account,))
    for row in cursor.fetchall():
        key,kind,target,ws,we,status,raw=row
        details=json.loads(raw or '{}')
        if status in TERMINAL:continue
        try:
            if kind=='HOURLY':finish=timestamp(target);begin=finish-timedelta(hours=1)
            else:
                # Explicit planned activity boundaries only, never a guessed duration or a later proof window.
                start_ms=details.get('activity_start_ms') or details.get('bath_start_ms') or details.get('gym_start_ms')
                end_ms=details.get('activity_end_ms') or details.get('bath_end_ms') or details.get('gym_end_ms')
                if not start_ms or not end_ms:continue
                from datetime import datetime,timezone
                begin=datetime.fromtimestamp(start_ms/1000,timezone.utc);finish=datetime.fromtimestamp(end_ms/1000,timezone.utc)
            start_ms=int(begin.timestamp()*1000);end_ms=int(finish.timestamp()*1000)
            covering=next((w for w in windows if w['start_ms']<=start_ms and end_ms<=w['resume_ms']),None)
        except (ValueError,TypeError):continue
        was=details.get('suppressed_by_confirmed_exam',False)
        if covering:
            if was and status=='EXCUSED' and details.get('exam_protection_ids')==covering['exam_ids']:continue
            if not was:details.update(exam_protection_previous_status=status,exam_protection_previous_points=c.execute('SELECT points FROM scheduled_activities WHERE activity_id=?',(key,)).fetchone()[0])
            details.update(suppressed_by_confirmed_exam=True,exam_protection_ids=covering['exam_ids'],suppression_reason='Excused — confirmed examination protection')
            c.execute("UPDATE scheduled_activities SET status='EXCUSED',points=0,details_json=? WHERE activity_id=?",(json.dumps(details),key))
        elif was:
            from datetime import datetime,timezone
            if finish<=datetime.now(timezone.utc):continue
            prior=details.pop('exam_protection_previous_status','SCHEDULED');points=details.pop('exam_protection_previous_points',0)
            details.pop('suppressed_by_confirmed_exam',None);details.pop('exam_protection_ids',None)
            if details.get('suppression_reason')=='Excused — confirmed examination protection':details.pop('suppression_reason',None)
            c.execute('UPDATE scheduled_activities SET status=?,points=?,details_json=? WHERE activity_id=?',(prior,points,json.dumps(details),key))
