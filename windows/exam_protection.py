"""Verified independent resume planning. Unsigned builds never authorize process exit."""
from __future__ import annotations

import hashlib
import json
import os
import subprocess
import uuid
from datetime import datetime,timezone
from pathlib import Path
from xml.etree import ElementTree as ET

NS='http://schemas.microsoft.com/windows/2004/02/mit/task'


def task_xml(executable,when,context_id,user_sid):
    if when.tzinfo is None:raise ValueError('Resume time must have an explicit timezone')
    if not user_sid.startswith('S-1-'):raise ValueError('A Windows user SID is required')
    root=ET.Element('Task',{'version':'1.4','xmlns':NS})
    def child(parent,tag,text=None):
        node=ET.SubElement(parent,tag)
        if text is not None:node.text=str(text)
        return node
    registration=child(root,'RegistrationInfo');child(registration,'Description','StrictRecords authorized exam resume '+context_id)
    trigger=child(child(root,'Triggers'),'TimeTrigger');child(trigger,'StartBoundary',when.isoformat());child(trigger,'Enabled','true')
    principal=child(child(root,'Principals'),'Principal');principal.set('id','User')
    child(principal,'UserId',user_sid);child(principal,'LogonType','InteractiveToken');child(principal,'RunLevel','LeastPrivilege')
    settings=child(root,'Settings')
    for tag,value in [('MultipleInstancesPolicy','IgnoreNew'),('DisallowStartIfOnBatteries','false'),('StopIfGoingOnBatteries','false'),
                      ('StartWhenAvailable','true'),('WakeToRun','true'),('ExecutionTimeLimit','PT0S')]:child(settings,tag,value)
    actions=child(root,'Actions');actions.set('Context','User');action=child(actions,'Exec')
    child(action,'Command',str(executable));child(action,'Arguments','--exam-resume '+context_id);child(action,'WorkingDirectory',str(Path(executable).parent))
    return ET.tostring(root,encoding='unicode')


class WindowsExamResume:
    def __init__(self,root,run=subprocess.run):
        self.root=Path(root).resolve();self.root.mkdir(parents=True,exist_ok=True);self.run=run
    def _powershell(self,script,env=None):
        process=self.run(['powershell.exe','-NoProfile','-NonInteractive','-Command',script],capture_output=True,text=True,
            timeout=30,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0),env={**os.environ,**(env or {})})
        if process.returncode:raise RuntimeError('Windows resume task preparation failed')
        return process.stdout.strip()
    def verify_executable(self,executable,expected_path):
        actual=Path(executable).resolve(strict=True);expected=Path(expected_path).resolve(strict=True)
        if actual!=expected or actual.suffix.lower()!='.exe':raise ValueError('Unexpected StrictRecords installation path')
        signature=self._powershell("$s=Get-AuthenticodeSignature -LiteralPath $env:SR_EXAM_EXE; $s.Status.ToString()",{'SR_EXAM_EXE':str(actual)})
        if signature!='Valid':raise ValueError('Full exam exit is blocked until a trusted signed StrictRecords executable is configured')
        return hashlib.sha256(actual.read_bytes()).hexdigest()
    def prepare(self,executable,expected_path,window,user_sid):
        digest=self.verify_executable(executable,expected_path)
        context_id=uuid.uuid4().hex
        name='StrictRecords-ExamResume-'+context_id
        when=datetime.fromtimestamp(window['resume_ms']/1000,timezone.utc)
        xml=task_xml(str(Path(executable).resolve()),when,context_id,user_sid)
        path=self.root/(context_id+'.xml');path.write_text(xml,encoding='utf-16')
        self._powershell("$x=Get-Content -LiteralPath $env:SR_EXAM_XML -Raw; Register-ScheduledTask -TaskName $env:SR_EXAM_TASK -Xml $x -Force -ErrorAction Stop | Out-Null",
            {'SR_EXAM_XML':str(path),'SR_EXAM_TASK':name})
        saved=self._powershell("Export-ScheduledTask -TaskName $env:SR_EXAM_TASK -ErrorAction Stop",{'SR_EXAM_TASK':name})
        parsed=ET.fromstring(saved)
        command=parsed.find('.//{'+NS+'}Command');arguments=parsed.find('.//{'+NS+'}Arguments')
        if command is None or Path(command.text).resolve()!=Path(executable).resolve() or arguments is None or arguments.text!='--exam-resume '+context_id:
            raise ValueError('Registered task action did not match the verified executable and context')
        state={'state':'AUTHORIZED_EXAM_SUSPENSION','context_id':context_id,'task_name':name,'exe_path':str(Path(executable).resolve()),
               'exe_sha256':digest,'window':window,'created_at':datetime.now(timezone.utc).isoformat(),'task_verified':True}
        self._persist(context_id,state)
        return state
    def _persist(self,context_id,state):
        target=self.root/(context_id+'.json');temporary=target.with_suffix('.tmp')
        temporary.write_text(json.dumps(state,indent=2),encoding='utf-8');temporary.replace(target)
    def validate_resume(self,context_id,now=None):
        if len(context_id)!=32 or any(c not in '0123456789abcdef' for c in context_id):raise ValueError('Invalid exam resume context')
        state=json.loads((self.root/(context_id+'.json')).read_text(encoding='utf-8'))
        now=now or datetime.now(timezone.utc)
        if not state.get('task_verified') or state['context_id']!=context_id:raise ValueError('Resume task identity is unverified')
        if int(now.timestamp()*1000)<state['window']['resume_ms']:raise ValueError('The protected examination interval has not ended')
        if self.verify_executable(state['exe_path'],state['exe_path'])!=state['exe_sha256']:raise ValueError('Executable changed since resume preparation')
        state.update(state='AUTHORIZED_EXAM_RESUMED',resumed_at=now.isoformat(),delayed_resume_ms=max(0,int(now.timestamp()*1000)-state['window']['resume_ms']))
        self._persist(context_id,state)
        return state
