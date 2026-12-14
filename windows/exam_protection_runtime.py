"""Minimal persistent exam lifecycle observer; no force termination or process enumeration."""
import json
import logging
import threading
from datetime import datetime,timezone

from core.exam_protection import current_protection,confirmed_exam_records
from core.prebooking_schedule import PrebookingSchedule

log=logging.getLogger('StrictRecords.ExamProtection')


class ExamProtectionRuntime:
    def __init__(self,db,stop_event=None):
        self.db=db;self.stop_event=stop_event or threading.Event();self.store=PrebookingSchedule(db)
        from windows.neo_exam_monitor import NeoExamBrowserMonitor
        NeoExamBrowserMonitor.get_instance(db=db)
        self.previous=None;self.thread=None;self.applied_versions=None
    def tick(self):
        records=self.store.list_records('user_lok')
        versions={r['booking_id']:r['version'] for r in records}
        if versions!=self.applied_versions:
            self.store.device_ack('user_lok','windows_pc',{'applied_versions':versions,'full_process_exit':'BLOCKED_UNTIL_SIGNING_CONFIGURED'})
            self.applied_versions=versions
        window=current_protection(self.db)
        identity=json.dumps(window,sort_keys=True) if window else None
        if identity==self.previous:return
        prior=self.previous;self.previous=identity
        event='AUTHORIZED_EXAM_SUSPENSION' if window else 'AUTHORIZED_EXAM_RESUMED'
        if not window and prior is None:return
        state={'event':event,'at':datetime.now(timezone.utc).isoformat(),'protection':window,
               'full_process_exit':'BLOCKED_UNTIL_SIGNING_CONFIGURED','resume_task_registered':False,
               'notifications_suppressed':window is not None,'monitoring_paused':window is not None}
        with self.db._connect() as c:
            ids=(window or json.loads(prior)).get('exam_ids',[])
            for booking in ids:self.store._audit(c,'user_lok',booking,event,state)
        self.store.device_ack('user_lok','windows_pc',{**state,'applied_versions':versions})
        log.info('%s exam_ids=%s full_process_exit=BLOCKED_UNTIL_SIGNING_CONFIGURED',event,ids)
    def start(self):
        if self.thread and self.thread.is_alive():return
        def run():
            while not self.stop_event.is_set():
                try:self.tick()
                except Exception as error:log.warning('Exam lifecycle reconciliation pending: %s',type(error).__name__)
                self.stop_event.wait(1)
        self.thread=threading.Thread(target=run,daemon=True,name='ExamProtectionLifecycle');self.thread.start()
