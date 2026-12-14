"""Authoritative, versioned prebooking records and exam protection intervals.

This module writes booking/sync/audit state only. It never credits, resets or
deletes points and never grants an exemption merely because a file was imported.
"""
from __future__ import annotations

import hashlib
import json
import sqlite3
import uuid
import calendar
from datetime import datetime, timedelta, timezone
from pathlib import Path
from zoneinfo import ZoneInfo

from core.prebooking_documents import AttachmentImporter, GemmaDocumentExtractor, flatten_documents, FIELDS, strict_local_datetime

CONFIRMED = {"CONFIRMED", "SCHEDULED", "ACTIVE", "MANUALLY_COMPLETED"}


def utc_now(): return datetime.now(timezone.utc)


def timestamp(value: str) -> datetime:
    dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if dt.tzinfo is None: raise ValueError("A confirmed timestamp requires an explicit timezone offset")
    return dt


def protection_windows(records: list[dict]) -> list[dict]:
    intervals=[]
    for r in records:
        if r.get("kind") not in ("EXAM", "COLLEGE_ATTENDANCE") or r.get("status") not in CONFIRMED: continue
        try:
            start=timestamp(r["start"])
            start_ms=int(start.timestamp()*1000)
            is_manual=bool(r.get("is_manual_end") or r.get("fields",{}).get("is_manual_end",{}).get("value") or r.get("end")=="UNKNOWN — MANUAL END")
            if is_manual:
                if r.get("actual_end_time"):
                    end=timestamp(r["actual_end_time"])
                    resume_ms=int((end+timedelta(minutes=30)).timestamp()*1000)
                else:
                    resume_ms=int((start+timedelta(hours=12)).timestamp()*1000)
            else:
                end=timestamp(r["end"])
                if not timedelta(0)<end-start<=timedelta(days=1): continue
                resume_ms=int((end+timedelta(minutes=30)).timestamp()*1000)
            intervals.append({"start_ms":start_ms,"resume_ms":resume_ms,
                              "exam_ids":[r["booking_id"]],"versions":{r["booking_id"]:r.get("version",1)},
                              "is_manual_end":is_manual,"actual_end_time":r.get("actual_end_time")})
        except Exception:
            continue
    merged=[]
    for item in sorted(intervals,key=lambda r:r["start_ms"]):
        if merged and item["start_ms"]<=merged[-1]["resume_ms"]:
            previous=merged[-1];previous["resume_ms"]=max(previous["resume_ms"],item["resume_ms"])
            previous["exam_ids"]+=item["exam_ids"];previous["versions"].update(item["versions"])
        else: merged.append(item)
    return merged


def active_protection(records: list[dict], now_ms: int) -> dict | None:
    for w in protection_windows(records):
        if w["start_ms"]<=now_ms<w["resume_ms"]:
            res=dict(w)
            rec=next((r for r in records if r.get("booking_id") in w["exam_ids"]),None)
            if rec and (rec.get("is_manual_end") or rec.get("end")=="UNKNOWN — MANUAL END") and not rec.get("actual_end_time"):
                res["awaiting_manual_end"]=True
                res["booking_id"]=rec["booking_id"]
                res["exam_name"]=rec.get("fields",{}).get("exam_name",{}).get("normalized") or "Examination"
            return res
    return None


class PrebookingSchedule:
    def __init__(self, db, root=None, extractor=None, now=utc_now):
        self.db=db
        self.root=Path(root or Path(db.db_path).resolve().parent/"prebooking_documents")
        self.importer=AttachmentImporter(self.root)
        self.extractor=extractor or GemmaDocumentExtractor()
        self.now=now
        with db._connect() as c:
            c.executescript("""
                CREATE TABLE IF NOT EXISTS prebooking_imports (
                    import_id TEXT PRIMARY KEY, account_id TEXT NOT NULL, kind TEXT NOT NULL,
                    report_json TEXT NOT NULL, created_at TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS prebooking_records (
                    booking_id TEXT PRIMARY KEY, account_id TEXT NOT NULL, kind TEXT NOT NULL,
                    version INTEGER NOT NULL, status TEXT NOT NULL, start_ms INTEGER NOT NULL,
                    end_ms INTEGER NOT NULL, payload_json TEXT NOT NULL, updated_at TEXT NOT NULL);
                CREATE INDEX IF NOT EXISTS prebooking_account_interval ON prebooking_records(account_id,start_ms,end_ms);
                CREATE TABLE IF NOT EXISTS prebooking_audit (
                    event_id TEXT PRIMARY KEY, account_id TEXT NOT NULL, booking_id TEXT NOT NULL,
                    event_type TEXT NOT NULL, payload_json TEXT NOT NULL, timestamp TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS prebooking_requests (
                    request_id TEXT PRIMARY KEY, account_id TEXT NOT NULL, request_sha TEXT NOT NULL,
                    response_json TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS prebooking_device_state (
                    account_id TEXT NOT NULL, device_id TEXT NOT NULL, payload_json TEXT NOT NULL,
                    updated_at TEXT NOT NULL, PRIMARY KEY(account_id,device_id));
            """)

    def import_files(self, account: str, kind: str, files: list[tuple[str,bytes]], timezone_name="Asia/Kolkata"):
        if not 1<=len(files)<=10: raise ValueError("Select 1–10 attachments")
        if sum(len(data) for _,data in files)>60*1024*1024: raise ValueError("Attachment batch exceeds 60 MiB")
        docs=[self.importer.read(data,name,timezone_name) for name,data in files]
        report=self.extractor.extract(kind,docs,timezone_name)
        import_id="import_"+uuid.uuid4().hex
        report.update(import_id=import_id,default_timezone=timezone_name)
        with self.db._connect() as c:
            c.execute("INSERT INTO prebooking_imports VALUES(?,?,?,?,?)",(import_id,account,kind,json.dumps(report),self.now().isoformat()))
        return report

    def get_import(self, account, import_id):
        with self.db._connect() as c:
            row=c.execute("SELECT report_json FROM prebooking_imports WHERE import_id=? AND account_id=?",(import_id,account)).fetchone()
        if not row: raise ValueError("Import not found for this account")
        return json.loads(row[0])

    def list_records(self, account):
        with self.db._connect() as c:
            rows=c.execute("SELECT payload_json FROM prebooking_records WHERE account_id=? ORDER BY start_ms,booking_id",(account,)).fetchall()
        return [json.loads(row[0]) for row in rows]

    def state(self, account, now_ms=None):
        now_ms=now_ms if now_ms is not None else int(self.now().timestamp()*1000)
        records=self.list_records(account)
        active=active_protection(records,now_ms)
        active_exam=None
        if active and active.get("exam_ids"):
            rec=next((r for r in records if r["booking_id"] in active["exam_ids"]),None)
            if rec:
                active_exam={
                    "booking_id":rec["booking_id"],
                    "exam_name":rec.get("fields",{}).get("exam_name",{}).get("normalized") or "Examination",
                    "start":rec["start"],
                    "end":rec.get("end"),
                    "is_manual_end":bool(rec.get("is_manual_end")),
                    "actual_end_time":rec.get("actual_end_time"),
                    "active":True
                }
        return {"account_id":account,"records":records,"protection_windows":protection_windows(records),
                "active_protection":active,"active_exam_session":active_exam,
                "server_time":self.now().isoformat(),"authority":"BACKEND","full_snapshot":True,
                "windows_process_exit":{"enabled":False,"status":"BLOCKED_UNTIL_SIGNING_CONFIGURED"}}

    @staticmethod
    def eligibility(kind, start, now):
        if kind=="TRAVEL":
            opens=datetime.combine(start.date()-timedelta(days=2),datetime.min.time(),tzinfo=start.tzinfo)
            deadline=start-timedelta(hours=6)
        else:
            opens=start-timedelta(days=30);deadline=start
        return {"status":"ELIGIBLE" if opens<=now<=deadline and now<start else "NOT_ELIGIBLE",
                "opens_at":opens.isoformat(),"deadline":deadline.isoformat()}

    def confirm(self, account: str, import_id: str, selections: list[dict], request_id: str, opted_in: bool):
        if not opted_in: raise ValueError("Review and explicit opt-in are required")
        if not request_id or len(request_id)>200: raise ValueError("A stable confirmation request ID is required")
        imported=self.get_import(account,import_id)
        kind=imported["kind"]
        is_exam_like = kind in ("EXAM", "COLLEGE_ATTENDANCE")
        if not selections or len(selections)>(4 if is_exam_like else 20):
            raise ValueError("Select 1–4 examinations per batch" if is_exam_like else "Select 1–20 separate bookings or journey legs")
        request_sha=hashlib.sha256(json.dumps([import_id,selections],sort_keys=True).encode()).hexdigest()
        with self.db._connect() as c:
            prior=c.execute("SELECT account_id,request_sha,response_json FROM prebooking_requests WHERE request_id=?",(request_id,)).fetchone()
        if prior:
            if prior[0]!=account or prior[1]!=request_sha:raise ValueError("Confirmation request conflicts with a previous submission")
            return json.loads(prior[2]) # A durable retry also succeeds after the original deadline.
        if len({s.get("candidate_id") for s in selections})!=len(selections):raise ValueError("Select each extracted record only once")
        now=self.now(); prepared=[]
        candidates={r["candidate_id"]:r for r in imported["records"]}
        for selection in selections:
            candidate=candidates.get(selection.get("candidate_id"))
            if not candidate: raise ValueError("Select an extracted record from this import")
            if candidate.get('cancelled'):raise ValueError('This is a cancellation notice. Cancel the matching existing booking from its confirmed timeline.')
            fields=json.loads(json.dumps(candidate["fields"]))
            corrections=selection.get("corrections") or {}
            if set(corrections)-set(FIELDS[kind]): raise ValueError("Unknown correction field")
            for key,value in corrections.items():
                previous=fields.get(key,{})
                fields[key]={**previous,"value":value,"normalized":value,"uncertain":False,
                    "status":"MANUALLY_REVIEWED","manual_correction":True,"previous_value":previous.get("normalized")}
            for key in ("start","end"):
                if key in corrections:
                    tzkey="departure_timezone" if kind=="TRAVEL" and key=="start" else "arrival_timezone" if kind=="TRAVEL" else "timezone"
                    tzname=fields.get(tzkey,{}).get("normalized") or imported["default_timezone"]
                    fields[key]["normalized"]=strict_local_datetime(str(corrections[key]),ZoneInfo(tzname)).isoformat()
            def value(k):return fields.get(k,{}).get("normalized")
            is_manual = bool(is_exam_like and (
                selection.get("is_manual_end") or
                corrections.get("is_manual_end") or
                fields.get("is_manual_end", {}).get("value") or
                str(value("end") or "").upper().startswith("UNKNOWN") or
                "MANUAL" in str(value("end") or "").upper() or
                not value("end")
            ))
            start = timestamp(str(value("start") or ""))
            if is_manual:
                end_str = "UNKNOWN — MANUAL END"
                fields["is_manual_end"] = {"value": True, "normalized": True, "uncertain": False, "status": "CONFIRMED"}
                fields["end"] = {"value": "UNKNOWN — MANUAL END", "normalized": "UNKNOWN — MANUAL END", "uncertain": False, "status": "CONFIRMED"}
                required = ("start", "exam_name")
            else:
                end = timestamp(str(value("end") or ""))
                end_str = end.isoformat()
                limit = timedelta(days=1 if is_exam_like else 7)
                if not timedelta(0) < end - start <= limit: raise ValueError("End must follow start within the supported duration")
                required = ("start", "end", "exam_name") if is_exam_like else ("start", "end", "origin", "destination") if kind=="TRAVEL" else ("start", "end", "movie_title", "cinema_name")

            if any(not value(k) or fields.get(k,{}).get("uncertain",True) for k in required):
                raise ValueError("Correct all uncertain required fields before confirming")
            eligibility=self.eligibility(kind,start,now)
            if eligibility["status"]!="ELIGIBLE": raise ValueError("This record is outside its existing prebooking window")
            supporting=selection.get("supporting_document_ids") or sorted({f.get("document_id") for f in fields.values() if f.get("document_id")})
            known={d["document_id"] for d in imported["documents"]}
            def child_ids(d):return [x["document_id"] for x in d.get("children",[])]+[y for x in d.get("children",[]) for y in child_ids(x)]
            known.update(x for d in imported["documents"] for x in child_ids(d))
            if not set(supporting)<=known or len(supporting)>(5 if is_exam_like else 20):
                raise ValueError("Each test supports up to five original supporting documents")
            if is_exam_like:
                def leaves(items):return [x for d in items for x in [d]+leaves(d.get('children',[]))]
                meta={d['document_id']:d for d in leaves(imported['documents'])}
                images={(f.get('document_id'),f.get('page')) for f in fields.values() if any(p['page']==f.get('page') and p.get('has_image') for p in meta.get(f.get('document_id'),{}).get('pages',[]))}
                if len(images)>5:raise ValueError('Each examination supports up to five source images or rendered pages')
            stable=selection.get("booking_id")
            external=candidate.get("external_uid") or value("test_id") or value("booking_reference")
            identity=[account,kind,external or value("exam_name") or value("movie_title") or [value("origin"),value("destination")],
                value("course_code") or value("subject") or "",start.date().isoformat()]
            if kind=="TRAVEL":identity+=[value("origin"),value("destination"),value("leg_index") or start.isoformat()]
            if not stable:stable="PBK-"+hashlib.sha256(json.dumps(identity,sort_keys=True).encode()).hexdigest()[:28]
            prepared.append({"booking_id":stable,"account_id":account,"kind":kind,"start":start.isoformat(),"end":end_str,
                "is_manual_end":is_manual,"actual_end_time":None,
                "fields":fields,"source_import_id":import_id,"candidate_id":candidate["candidate_id"],"supporting_document_ids":supporting,
                "eligibility":eligibility,"opt_in_status":"OPTED-IN","application_status":"SUBMITTED","status":"CONFIRMED",
                "submission_status":"SUBMITTED","schedule_status":"SCHEDULED","sync_status":"PENDING_DEVICE_ACK",
                "submitted_at":now.isoformat(),"confirmed_at":now.isoformat(),"provider":candidate["provider"],
                "expected_version":selection.get("expected_version"),"batch_id":request_id,"timezone":imported["default_timezone"],
                "suspend_at":start.isoformat() if is_exam_like else None,
                "resume_at":None if is_manual else (end+timedelta(minutes=30)).isoformat() if is_exam_like else None})
        # One transaction prevents double-tap/restart duplicates and partial multi-test schedules.
        with self.db._connect() as c:
            c.execute("BEGIN IMMEDIATE")
            prior=c.execute("SELECT account_id,request_sha,response_json FROM prebooking_requests WHERE request_id=?",(request_id,)).fetchone()
            if prior:
                if prior[0]!=account or prior[1]!=request_sha:raise ValueError("Confirmation request conflicts with a previous submission")
                return json.loads(prior[2])
            existing=[json.loads(r[0]) for r in c.execute("SELECT payload_json FROM prebooking_records WHERE account_id=?",(account,))]
            if kind=='TRAVEL':self._check_travel_failure_cooldown(c,account,now)
            for i,record in enumerate(prepared):
                owner=c.execute("SELECT account_id FROM prebooking_records WHERE booking_id=?",(record["booking_id"],)).fetchone()
                if owner and owner[0]!=account:raise ValueError("Booking identity belongs to another account")
                old=next((r for r in existing if r["booking_id"]==record["booking_id"]),None)
                if old and record["expected_version"] is None:
                    if old["start"]==record["start"] and old["end"]==record["end"] and old["status"]=="CONFIRMED":
                        prepared[i]=old;continue
                    raise ValueError("Review the existing booking version before changing its timetable")
                if old and record["expected_version"]!=old["version"]:raise ValueError("Schedule changed; refresh before saving")
                others=[r for r in existing+prepared[:i] if r["booking_id"]!=record["booking_id"] and r["status"] in CONFIRMED]
                start=timestamp(record["start"])
                if record.get("is_manual_end") and (record.get("end")=="UNKNOWN — MANUAL END" or not record.get("actual_end_time")):
                    end_target=start+timedelta(hours=12)
                else:
                    end_target=timestamp(record["end"])
                lock_start=start-timedelta(minutes=90) if kind=="MOVIE" else start
                lock_end=end_target+timedelta(minutes=90) if kind=="MOVIE" else end_target
                for other in others:
                    os=timestamp(other["start"])
                    oe=timestamp(other["end"]) if other["end"]!="UNKNOWN — MANUAL END" else os+timedelta(hours=12)
                    if other["kind"]=="MOVIE":os-=timedelta(minutes=90);oe+=timedelta(minutes=90)
                    if max(lock_start,os)<min(lock_end,oe):raise ValueError("Schedule conflict with "+other["booking_id"])
                # Preserve conflicts with older confirmed manual bookings too. Routine tasks are
                # reconciled as explicit excuses, rather than blocking legitimate exam imports.
                if c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='scheduled_activities'").fetchone():
                    for legacy in c.execute("SELECT activity_id,type,window_start,window_end,details_json FROM scheduled_activities WHERE account_id=? AND type IN ('MOVIE','EXAM','TRAVEL','STRICT_SESSION') AND status NOT IN ('CANCELLED','REJECTED','MISSED','CLOSED')",(account,)):
                        detail=json.loads(legacy[4] or '{}')
                        if detail.get('prebooking_id'):continue
                        try:
                            os=timestamp(legacy[2]);oe=timestamp(legacy[3])
                            if legacy[1]=='TRAVEL' and detail.get('departure_ms'):
                                os=datetime.fromtimestamp(detail['departure_ms']/1000,timezone.utc)
                            if max(lock_start,os)<min(lock_end,oe):raise ValueError('Schedule conflict with existing booking '+legacy[0])
                        except (TypeError,KeyError):continue
                record.pop("expected_version",None);record["version"]=(old or {}).get("version",0)+1
                c.execute("INSERT OR REPLACE INTO prebooking_records VALUES(?,?,?,?,?,?,?,?,?)",
                    (record["booking_id"],account,kind,record["version"],record["status"],int(start.timestamp()*1000),int(end_target.timestamp()*1000),json.dumps(record),now.isoformat()))
                self._audit(c,account,record["booking_id"],"PREBOOK_CONFIRMED",record)
            from core.prebooking_projection import project_record,reconcile_excuses
            for record in prepared:project_record(c,record)
            current=[json.loads(r[0]) for r in c.execute("SELECT payload_json FROM prebooking_records WHERE account_id=?",(account,))]
            reconcile_excuses(c,account,current)
            result={"success":True,"records":prepared,"authority":"BACKEND","request_id":request_id}
            c.execute("INSERT INTO prebooking_requests VALUES(?,?,?,?)",(request_id,account,request_sha,json.dumps(result)))
        return result

    def cancel(self, account, booking_id, expected_version):
        with self.db._connect() as c:
            c.execute("BEGIN IMMEDIATE")
            row=c.execute("SELECT payload_json FROM prebooking_records WHERE account_id=? AND booking_id=?",(account,booking_id)).fetchone()
            if not row:raise ValueError("Booking not found")
            record=json.loads(row[0])
            if record["version"]!=expected_version:raise ValueError("Refresh the latest schedule before cancelling")
            if record["status"]=="CANCELLED":return record
            record.update(status="CANCELLED",application_status="CANCELLED",schedule_status="CANCELLED",version=record["version"]+1)
            c.execute("UPDATE prebooking_records SET status='CANCELLED',version=?,payload_json=?,updated_at=? WHERE booking_id=?",
                (record["version"],json.dumps(record),self.now().isoformat(),booking_id))
            self._audit(c,account,booking_id,"PREBOOK_CANCELLED",record)
            from core.prebooking_projection import project_record,reconcile_excuses
            project_record(c,record)
            current=[json.loads(r[0]) for r in c.execute("SELECT payload_json FROM prebooking_records WHERE account_id=?",(account,))]
            reconcile_excuses(c,account,current)
        return record

    def end_exam(self, account: str, booking_id: str, actual_end_time: str | None = None):
        with self.db._connect() as c:
            c.execute("BEGIN IMMEDIATE")
            row = c.execute("SELECT payload_json FROM prebooking_records WHERE account_id=? AND booking_id=?", (account, booking_id)).fetchone()
            if not row:
                raise ValueError("Exam booking not found for this account")
            record = json.loads(row[0])
            if record.get("kind") not in ("EXAM", "COLLEGE_ATTENDANCE"):
                raise ValueError("Manual completion is only applicable to examinations or college attendance")
            if record.get("status") == "CANCELLED":
                raise ValueError("Cannot end a cancelled examination")
            end_dt = timestamp(actual_end_time) if actual_end_time else self.now()
            start_dt = timestamp(record["start"])
            if end_dt <= start_dt:
                end_dt = start_dt + timedelta(minutes=1)
            record["actual_end_time"] = end_dt.isoformat()
            record["end"] = end_dt.isoformat()
            record["status"] = "MANUALLY_COMPLETED"
            record["schedule_status"] = "MANUALLY_COMPLETED"
            record["resume_at"] = (end_dt + timedelta(minutes=30)).isoformat()
            record["version"] = record.get("version", 0) + 1
            record["updated_at"] = self.now().isoformat()
            end_ms = int(end_dt.timestamp() * 1000)
            c.execute("UPDATE prebooking_records SET status='MANUALLY_COMPLETED', end_ms=?, version=?, payload_json=?, updated_at=? WHERE booking_id=?",
                      (end_ms, record["version"], json.dumps(record), self.now().isoformat(), booking_id))
            self._audit(c, account, booking_id, "EXAM_MANUALLY_COMPLETED", record)
            from core.prebooking_projection import project_record, reconcile_excuses
            project_record(c, record)
            current = [json.loads(r[0]) for r in c.execute("SELECT payload_json FROM prebooking_records WHERE account_id=?", (account,))]
            reconcile_excuses(c, account, current)
            if c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='exam_prebookings'").fetchone():
                c.execute("UPDATE exam_prebookings SET status='EXAM_COMPLETED', actual_end_time=?, updated_at=? WHERE booking_id=?",
                          (end_dt.strftime("%H:%M:%S"), self.now().isoformat(), booking_id))
        return {"success": True, "record": record, "booking_id": booking_id, "actual_end_time": end_dt.isoformat()}

    def device_ack(self,account,device,payload):
        with self.db._connect() as c:
            applied=payload.get('applied_versions',{})
            if not isinstance(applied,dict):raise ValueError('Invalid applied schedule versions')
            for booking,version in applied.items():
                row=c.execute('SELECT version,payload_json FROM prebooking_records WHERE account_id=? AND booking_id=?',(account,booking)).fetchone()
                if not row or row[0]!=version:raise ValueError('Acknowledgment does not match the current schedule version')
            for booking,version in applied.items():
                row=c.execute('SELECT payload_json FROM prebooking_records WHERE booking_id=?',(booking,)).fetchone()
                record=json.loads(row[0]);acks=record.setdefault('device_acknowledgments',{})
                acks[device]={'version':version,'applied_at':self.now().isoformat()}
                record['sync_status']='APPLIED_ON_'+str(len(acks))+'_DEVICE'+('S' if len(acks)!=1 else '')
                c.execute('UPDATE prebooking_records SET payload_json=? WHERE booking_id=?',(json.dumps(record),booking))
            c.execute("INSERT OR REPLACE INTO prebooking_device_state VALUES(?,?,?,?)",(account,device,json.dumps(payload),self.now().isoformat()))

    @staticmethod
    def _check_travel_failure_cooldown(c,account,now):
        if not c.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='scheduled_activities'").fetchone():return
        failures=[];locked_until=None
        rows=c.execute("SELECT activity_id,status,window_end,details_json,title FROM scheduled_activities WHERE account_id=? AND type='TRAVEL' AND status!='CANCELLED' ORDER BY window_end",(account,))
        for key,status,deadline,raw,title in rows:
            details=json.loads(raw or '{}')
            if details.get('is_demo') or 'DEMO' in (title or '').upper() or not (details.get('is_prebooked') or details.get('booking_status')=='CONFIRMED'):continue
            end=timestamp(deadline)
            if status in ('VERIFIED','APPROVED','COMPLETED'):
                failures=[];continue
            if status in ('SUBMITTED','VALIDATING','PENDING_SYNC','AI_PROVISIONAL','PENDING_REVIEW'):continue
            if status in ('MISSED','EXPIRED','REJECTED','REJECTED_LATE') or end<=now and not details.get('travel_proof_submitted'):
                failures.append(key)
                if len(failures)==3:
                    month=end.month+3;year=end.year+(month-1)//12;month=(month-1)%12+1
                    cutoff=end.replace(year=year,month=month,day=min(end.day,calendar.monthrange(year,month)[1]))
                    if now<cutoff:locked_until=cutoff
                    else:failures=[]
        if locked_until:raise ValueError('Travel prebooking is restricted until '+locked_until.isoformat()+' after three consecutive missed travel proofs')

    def _audit(self,c,account,booking,event,payload):
        c.execute("INSERT INTO prebooking_audit VALUES(?,?,?,?,?,?)",("pba_"+uuid.uuid4().hex,account,booking,event,json.dumps(payload),self.now().isoformat()))
