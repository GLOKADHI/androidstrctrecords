"""Attachment import and real review forms inside the existing EXE Events page."""
HTML=r'''
<style>
.pb-panel{background:#131c24;border:1px solid #2d3c48;border-radius:18px;padding:24px;margin-block-end:24px;color:#edf2f7}.pb-panel h2{font-size:1.35rem;margin:0 0 8px}.pb-muted{color:#a7b5c3;font-size:.85rem;line-height:1.5}.pb-row{display:flex;gap:12px;flex-wrap:wrap;align-items:center}.pb-panel button{min-height:48px;padding:10px 16px;border:1px solid #456052;background:#1c3027;color:#dcfae9;border-radius:10px;font:inherit;cursor:pointer}.pb-panel button:disabled{opacity:.65;cursor:progress}.pb-panel label{display:block;margin-block:10px 5px}.pb-panel input:not([type=checkbox]):not([type=radio]),.pb-panel select,.pb-panel textarea{box-sizing:border-box;min-height:48px;width:100%;border:1px solid #526371;border-radius:8px;background:#0c141c;color:#eef4f8;padding:10px;font:inherit;font-size:max(1rem,1em)}.pb-panel input[type=checkbox],.pb-panel input[type=radio]{accent-color:#30cd9a;min-width:20px;min-height:20px}.pb-panel :focus-visible{outline:2px solid #73dfb9;outline-offset:3px}.pb-panel :user-invalid{border-color:#f28b82!important}.pb-drop{border:1px dashed #607a8d;border-radius:12px;padding:20px;margin-block:16px}.pb-drop[data-drag=true]{background:#1e342e}.pb-card{border:1px solid #334550;border-radius:14px;padding:18px;margin-block:14px;background:#16222c}.pb-card fieldset{border:0;padding:0;margin:0}.pb-card legend{font-weight:700;padding-block:12px}.pb-badge{display:inline-block;padding:5px 9px;border-radius:20px;background:#293642;color:#bfccd7;font-size:.75rem;margin:3px}.pb-eligible{background:#123d2e;color:#76e5b3}.pb-opted{background:#48351d;color:#f2c274}.pb-danger{background:#5a1e1e;color:#ff9e9e}.pb-warning{background:#4a3915;color:#ffd166}.pb-source{font-size:.76rem;color:#a6b8c7;margin-block:4px 14px}.pb-source-preview{max-height:65vh;max-width:100%;object-fit:contain}.pb-review-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:0 18px}.pb-vh{position:absolute;clip-path:inset(50%);width:1px;height:1px;overflow:hidden;white-space:nowrap}.pb-error{color:#ffc1b7}.pb-status{min-height:1.5em;margin-block:12px;font-size:.9rem;overflow-wrap:anywhere}.pb-deadline-box{background:#182632;border:1px solid #385066;border-radius:12px;padding:14px 18px;margin-block:12px;display:flex;justify-content:space-between;align-items:center}.pb-tab-btn{background:#1e2933;border:1px solid #374756;color:#a0b2c4;border-radius:8px;padding:8px 16px;cursor:pointer}.pb-tab-btn.active{background:#1b4d3e;color:#76e5b3;border-color:#348d6c;font-weight:700}@media(max-width:900px){.pb-review-grid{grid-template-columns:1fr}.pb-panel{padding:16px}.pb-deadline-box{flex-direction:column;align-items:flex-start;gap:8px}}
</style>
<template id="pb-template"><section class="pb-panel" aria-labelledby="pb-title">
<h2 id="pb-title">Unified Prebooking & College Attendance</h2><p class="pb-muted">Schedule Movie, Travel, or College / Exam attendance. Upload original evidence, extract schedules with Gemma, or claim past attendance with 2 location photos before the strict 6:00 PM deadline.</p>

<div class="pb-deadline-box" id="pb-deadline-banner">
  <div>
    <strong style="color:#76e5b3;font-size:1.05rem">Strict 6:00 PM College Attendance Deadline</strong>
    <p class="pb-muted" style="margin:2px 0 0 0">All College / Exam attendance evidence and claims must be submitted before 6:00 PM (Asia/Kolkata) on the attendance date.</p>
  </div>
  <div style="text-align:right">
    <span class="pb-badge pb-eligible" id="pb-deadline-timer">Calculating deadline…</span>
  </div>
</div>

<div class="pb-row" style="margin-block:14px">
  <button type="button" class="pb-tab-btn active" id="pb-tab-prebook">Prebook Event</button>
  <button type="button" class="pb-tab-btn" id="pb-tab-evidence">Submit College Evidence</button>
  <button type="button" class="pb-tab-btn" id="pb-tab-retrospective">Claim Past Attendance</button>
</div>

<!-- SECTION 1: PREBOOK FORM -->
<div id="pb-sec-prebook">
<form id="pb-import" action="/api/prebooking/import" method="post" aria-labelledby="pb-title">
<fieldset style="border:0;padding:0"><legend>Prebooking Category</legend><div class="pb-row">
<label><input name="kind" type="radio" value="COLLEGE_ATTENDANCE" checked> College / Exam</label>
<label><input name="kind" type="radio" value="MOVIE"> Movie</label>
<label><input name="kind" type="radio" value="TRAVEL"> Travel</label>
</div></fieldset>

<div id="pb-attendance-mode-box" style="margin-block:10px;padding:12px;background:#0d161e;border-radius:10px;border:1px solid #283745">
  <strong style="color:#cbd7e2;font-size:.9rem">College Attendance Mode:</strong>
  <div class="pb-row" style="margin-top:6px">
    <label><input name="attendance_mode" type="radio" value="EXAM" checked> Mode A: Exam / College Attendance (Requires Announcement + 2 Location Photos)</label>
    <label><input name="attendance_mode" type="radio" value="NORMAL"> Mode B: Normal College Attendance (Requires 2 Location Photos)</label>
  </div>
</div>

<label for="pb-timezone">Document timezone</label><input id="pb-timezone" name="timezone" value="Asia/Kolkata" required autocomplete="off" spellcheck="false">
<div class="pb-drop" id="pb-drop"><label for="pb-files">Open attachments or drop them here</label><input id="pb-files" name="files" type="file" multiple accept=".pdf,.jpg,.jpeg,.png,.webp,.docx,.doc,.xlsx,.csv,.ics,.eml,.msg" aria-describedby="pb-file-help" required><p id="pb-file-help" class="pb-muted">Up to 10 files · 25 MiB each · 60 MiB total. PDF, images, announcements, tickets. Gemma extracts dates & times for your review.</p><ul id="pb-file-list"></ul></div>
<button type="submit" id="pb-extract">Extract document details</button></form>
</div>

<!-- SECTION 2: SUBMIT ATTENDANCE EVIDENCE (AFTER COLLEGE) -->
<div id="pb-sec-evidence" hidden>
<form id="pb-evidence-form">
  <h3 style="margin-top:0">College Attendance — Submit Evidence</h3>
  <p class="pb-muted">Submit your attendance proof before the strict 6:00 PM deadline (+8 points per verified hourly slot, 7 slots = 56 pts, 8 slots = 64 pts).</p>
  <div class="pb-review-grid">
    <div>
      <label for="pb-ev-booking">Prebooked Schedule (optional)</label>
      <select id="pb-ev-booking"><option value="">Select prebooked event or enter below</option></select>
    </div>
    <div>
      <label for="pb-ev-date">Attendance Date</label>
      <input type="date" id="pb-ev-date" required>
    </div>
    <div>
      <label for="pb-ev-mode">Attendance Mode</label>
      <select id="pb-ev-mode">
        <option value="EXAM">Mode A: Exam Attendance (Announcement + 2 Photos)</option>
        <option value="NORMAL">Mode B: Normal College Attendance (2 Photos only)</option>
      </select>
    </div>
    <div>
      <label for="pb-ev-start">Actual Arrival Time</label>
      <input type="time" id="pb-ev-start" value="09:00" required>
    </div>
    <div>
      <label for="pb-ev-end">Actual Departure Time</label>
      <input type="time" id="pb-ev-end" value="15:15" required>
    </div>
    <div id="pb-ev-ann-row">
      <label for="pb-ev-ann">1. Announcement Email Screenshot / PDF</label>
      <input type="file" id="pb-ev-ann" accept="image/*,.pdf">
    </div>
    <div>
      <label for="pb-ev-p1">2. Location Photograph 1 (at/near Sathyabama)</label>
      <input type="file" id="pb-ev-p1" accept="image/*" required>
    </div>
    <div>
      <label for="pb-ev-p2">3. Location Photograph 2 (at/near Sathyabama)</label>
      <input type="file" id="pb-ev-p2" accept="image/*" required>
    </div>
    <div>
      <label for="pb-ev-place">Registered College / Office Place</label>
      <select id="pb-ev-place"><option value="">Loading confirmed places…</option></select>
    </div>
    <div style="grid-column:1 / -1">
      <label><input type="checkbox" id="pb-ev-gps-toggle" checked> Acquire Live Browser/Device GPS (never uses hardcoded campus coordinates)</label>
    </div>
  </div>
  <div id="pb-ev-slot-preview" style="margin-block:12px;padding:12px;background:#0d161e;border-radius:10px;border:1px solid #283745">
    <span class="pb-badge pb-eligible" id="pb-ev-calc-badge">Estimated: 7 slots · 56 points</span>
    <span class="pb-muted" style="margin-left:8px" id="pb-ev-calc-detail">09:00 to 15:15 covers 7 hourly intervals</span>
  </div>
  <button type="submit" id="pb-ev-submit">Submit Evidence to Gemma</button>
</form>
</div>

<!-- SECTION 3: RETROSPECTIVE CLAIM FORM -->
<div id="pb-sec-retrospective" hidden>
<form id="pb-retro-form">
  <h3 style="margin-top:0">Claim Past College Attendance (Retrospective)</h3>
  <p class="pb-muted">If you forgot to prebook before attending college, submit your retrospective claim here. Must be submitted before 6:00 PM on the attendance date.</p>
  <div class="pb-review-grid">
    <div>
      <label for="pb-rt-date">Attendance Date</label>
      <input type="date" id="pb-rt-date" required>
    </div>
    <div>
      <label for="pb-rt-mode">Attendance Mode</label>
      <select id="pb-rt-mode">
        <option value="EXAM">Mode A: Exam Attendance (Announcement + 2 Photos)</option>
        <option value="NORMAL">Mode B: Normal College Attendance (2 Photos only)</option>
      </select>
    </div>
    <div>
      <label for="pb-rt-start">Arrival Time</label>
      <input type="time" id="pb-rt-start" value="09:00" required>
    </div>
    <div>
      <label for="pb-rt-end">Departure Time</label>
      <input type="time" id="pb-rt-end" value="16:15" required>
    </div>
    <div style="grid-column:1 / -1">
      <label for="pb-rt-reason">Why was prebooking missed?</label>
      <textarea id="pb-rt-reason" rows="2" placeholder="e.g. Last-minute exam schedule update; forgot to prebook before morning transit" required></textarea>
    </div>
    <div id="pb-rt-ann-row">
      <label for="pb-rt-ann">Announcement Email Screenshot / PDF</label>
      <input type="file" id="pb-rt-ann" accept="image/*,.pdf">
    </div>
    <div>
      <label for="pb-rt-p1">Location Photograph 1</label>
      <input type="file" id="pb-rt-p1" accept="image/*" required>
    </div>
    <div>
      <label for="pb-rt-p2">Location Photograph 2</label>
      <input type="file" id="pb-rt-p2" accept="image/*" required>
    </div>
    <div>
      <label for="pb-rt-place">Registered College / Office Place</label>
      <select id="pb-rt-place"><option value="">Loading confirmed places…</option></select>
    </div>
  </div>
  <button type="submit" id="pb-rt-submit" style="margin-top:14px">Submit Retrospective Claim</button>
</form>
</div>

<p class="pb-status" id="pb-status" role="status" aria-live="polite"></p>

<!-- PREBOOK REVIEW FORM -->
<form id="pb-review" action="/api/prebooking/confirm" method="post" hidden aria-labelledby="pb-review-title"><h3 id="pb-review-title" tabindex="-1">Review extracted records</h3><p class="pb-muted">Review extracted dates and times before creating the schedule. Reporting time never replaces exam start.</p><div id="pb-records"></div><label><input type="checkbox" id="pb-optin" name="opted_in" required> I reviewed the selected records and want to create their schedules.</label><button type="submit" id="pb-confirm">Confirm selected schedules</button></form>

<details id="pb-source-box" hidden><summary>Original source page</summary><div id="pb-source-content"></div></details>

<!-- ATTENDANCE CLAIMS TIMELINE -->
<div class="pb-row" style="margin-block-start:24px"><h3 style="flex:1">College Attendance Claims & Evidence</h3><button id="pb-refresh-claims" type="button">Refresh Claims</button></div>
<div id="pb-claims-timeline"></div>

<!-- CONFIRMED PREBOOKINGS TIMELINE -->
<div class="pb-row" style="margin-block-start:24px"><h3 style="flex:1">Confirmed Prebooking Schedules</h3><button id="pb-refresh" type="button">Refresh schedules</button></div><div id="pb-timeline"></div>
</section></template>

<script>
(()=>{
 const destination=document.getElementById('page-events');if(!destination)return;
 destination.prepend(document.getElementById('pb-template').content.cloneNode(true));
 const by=id=>document.getElementById(id),status=by('pb-status');let files=[],report=null,rows=[],requestId=null,confirmedRecords=[];

 // Tab Navigation
 const tabs=[
  {btn:by('pb-tab-prebook'),sec:by('pb-sec-prebook')},
  {btn:by('pb-tab-evidence'),sec:by('pb-sec-evidence')},
  {btn:by('pb-tab-retrospective'),sec:by('pb-sec-retrospective')}
 ];
 tabs.forEach(t=>{
  t.btn.addEventListener('click',()=>{
   tabs.forEach(x=>{x.btn.classList.toggle('active',x===t);x.sec.hidden=x!==t});
  });
 });

 // Deadline timer polling
 async function updateDeadline(){
  try{
   const todayStr=new Date().toLocaleDateString('en-CA');
   const res=await api('/api/prebooking/college/deadline?date='+todayStr);
   const t=by('pb-deadline-timer');
   if(res.is_expired){
    t.textContent='DEADLINE EXPIRED (6:00 PM Passed)';
    t.className='pb-badge pb-danger';
   }else{
    const m=Math.floor(res.seconds_remaining/60);
    const h=Math.floor(m/60);
    t.textContent=`Window Closes: 6:00 PM (${h}h ${m%60}m remaining)`;
    t.className='pb-badge pb-eligible';
   }
  }catch(e){}
 }
 setInterval(updateDeadline,30000);updateDeadline();

 // Attendance mode visibility toggle in Prebook form
 const kindRadios=document.querySelectorAll('input[name="kind"]');
 const attBox=by('pb-attendance-mode-box');
 kindRadios.forEach(r=>r.addEventListener('change',()=>{
  attBox.hidden=(r.value!=='COLLEGE_ATTENDANCE'&&r.value!=='EXAM');
 }));

 const names={exam_name:'Examination / Event',movie_title:'Movie title',cinema_name:'Cinema / theatre',start:'Actual start',end:'Actual end',reporting_time:'Reporting time',departure_timezone:'Departure timezone',arrival_timezone:'Arrival timezone',test_id:'Examination ID',booking_reference:'Booking reference',course_code:'Course / paper code',organization:'Organization / Company',institution:'Institution / College'};
 const title=k=>names[k]||k.replaceAll('_',' ').replace(/^./,x=>x.toUpperCase());
 const element=(tag,text,className)=>{const e=document.createElement(tag);if(text!==undefined)e.textContent=text;if(className)e.className=className;return e};
 const feedback=(message,error=false)=>{status.textContent=message;status.classList.toggle('pb-error',error)};
 async function api(path,data){const r=await fetch(path,{method:data?'POST':'GET',headers:data?{'Content-Type':'application/json'}:undefined,body:data?JSON.stringify(data):undefined});const result=await r.json();if(!r.ok||result.success===false)throw Error(result.error||'The request could not be completed.');return result}

 function base64(file){return new Promise((resolve,reject)=>{const reader=new FileReader();reader.onload=()=>resolve(String(reader.result).split(',')[1]);reader.onerror=()=>reject(Error('Cannot read '+file.name));reader.readAsDataURL(file)})}

 // Prebook File Selection & Extract
 function selectedFiles(items){files=[...items];by('pb-file-list').replaceChildren(...files.map(f=>element('li',`${f.name} · ${(f.size/1048576).toFixed(1)} MiB`)));by('pb-files').setCustomValidity(files.length?'':'Choose at least one attachment.');}
 by('pb-files').addEventListener('change',e=>selectedFiles(e.target.files));
 for(const name of ['dragover','drop'])by('pb-drop').addEventListener(name,e=>{e.preventDefault();by('pb-drop').dataset.drag=String(name==='dragover');if(name==='drop'){selectedFiles(e.dataTransfer.files);const transfer=new DataTransfer();files.forEach(f=>transfer.items.add(f));by('pb-files').files=transfer.files;}});
 by('pb-drop').addEventListener('dragleave',()=>by('pb-drop').dataset.drag='false');

 by('pb-import').addEventListener('submit',async e=>{
  e.preventDefault();const button=by('pb-extract');button.disabled=true;by('pb-import').setAttribute('aria-busy','true');
  try{
   if(files.length<1||files.length>10||files.some(f=>f.size>25*1048576)||files.reduce((s,f)=>s+f.size,0)>60*1048576)throw Error('Select 1–10 files, at most 25 MiB each and 60 MiB total.');
   feedback('Reading originals…');const payload=[];for(const file of files)payload.push({filename:file.name,data_base64:await base64(file)});
   const kindVal=by('pb-import').elements.kind.value;
   feedback('Gemma is extracting document details. Originals are retained; no booking created yet.');
   report=await api('/api/prebooking/import',{kind:kindVal,timezone:by('pb-timezone').value,files:payload});
   requestId=crypto.randomUUID();renderReview();feedback(report.error||`${report.records.length} record(s) extracted. Review and confirm.`,!!report.error);
  }catch(error){feedback(error.message,true)}finally{button.disabled=false;by('pb-import').removeAttribute('aria-busy')}
 });

 function renderReview(){
  rows=[];by('pb-records').replaceChildren();by('pb-review').hidden=!report.records.length;
  for(const [index,record]of report.records.entries()){
   const card=element('article',undefined,'pb-card'),pick=element('input');pick.type='checkbox';pick.id='pb-select-'+index;pick.name='candidate';
   const pickLabel=element('label',` Select record ${index+1}`);pickLabel.htmlFor=pick.id;const line=element('div',undefined,'pb-row');line.append(pick,pickLabel,element('span',record.status,'pb-badge'));card.append(line);
   const fieldset=element('fieldset'),legend=element('legend',record.fields.exam_name?.normalized||record.fields.movie_title?.normalized||[record.fields.origin?.normalized,record.fields.destination?.normalized].filter(Boolean).join(' → ')||`Record ${index+1}`);fieldset.append(legend);fieldset.disabled=true;
   const update=element('select');update.id='pb-update-'+index;update.style.cssText='width:100%;min-height:48px;background:#0c141c;color:#eef4f8;border:1px solid #526371;border-radius:8px;padding:8px';
   const updateLabel=element('label','Schedule identity');updateLabel.htmlFor=update.id;
   const first=element('option','Create a new booking');first.value='';update.append(first);
   for(const existing of confirmedRecords.filter(x=>x.kind===report.kind&&x.status!=='CANCELLED')){const option=element('option',`Update ${existing.start} · ${existing.booking_id}`);option.value=existing.booking_id;update.append(option)}
   fieldset.append(updateLabel,update);
   const grid=element('div',undefined,'pb-review-grid'),controls=new Map();
   let manualEndToggle=null;
   if(report.kind==='EXAM'||report.kind==='COLLEGE_ATTENDANCE'){
    const mGroup=element('div');mGroup.style.gridColumn='1 / -1';mGroup.style.margin='8px 0';
    const mLabel=element('label');const mCheck=element('input');mCheck.type='checkbox';mCheck.id=`pb-manual-${index}`;
    mCheck.checked=Boolean(record.fields.is_manual_end?.value || record.fields.end?.value==='UNKNOWN — MANUAL END' || !record.fields.end?.normalized);
    mLabel.append(mCheck,document.createTextNode(' Manual End (Unknown end time — attendance protection remains active until manually ended)'));
    mGroup.append(mLabel);grid.append(mGroup);manualEndToggle=mCheck;
   }
   const keys=[...new Set(['start','end',...((report.kind==='EXAM'||report.kind==='COLLEGE_ATTENDANCE')?['exam_name','organization','institution','venue','interview_date','additional_instructions','reporting_time','timezone']:report.kind==='MOVIE'?['movie_title','cinema_name','venue','timezone']:['origin','destination','origin_terminal','destination_terminal','departure_timezone','arrival_timezone']),...Object.keys(record.fields)])];
   for(const key of keys){
    if(key==='is_manual_end')continue;
    const fact=record.fields[key]||{},group=element('div'),label=element('label',title(key)),input=element('input');input.id=`pb-field-${index}-${key}`;input.name=key;input.value=fact.normalized??'';input.type='text';input.autocomplete='off';input.setAttribute('aria-invalid','false');label.htmlFor=input.id;
    if(['start','end'].includes(key)){input.type='datetime-local';input.step='60';const zone=record.fields[report.kind==='TRAVEL'?(key==='start'?'departure_timezone':'arrival_timezone'):'timezone']?.normalized||report.default_timezone;
     if(fact.normalized&&!String(fact.normalized).startsWith('UNKNOWN')){try{const parts=new Intl.DateTimeFormat('en-CA',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hourCycle:'h23'}).formatToParts(new Date(fact.normalized));const values=Object.fromEntries(parts.map(p=>[p.type,p.value]));input.value=`${values.year}-${values.month}-${values.day}T${values.hour}:${values.minute}`}catch{input.value=''}}
     if(key==='start'||!manualEndToggle?.checked)input.required=true;
     input.dataset.originalLocal=input.value;input.title='Time in '+zone;
     if(key==='end'&&manualEndToggle){
      const syncManual=()=>{if(manualEndToggle.checked){input.required=false;input.disabled=true;input.value='';input.placeholder='UNKNOWN — MANUAL END'}else{input.disabled=false;input.required=true;input.placeholder=''}};
      manualEndToggle.addEventListener('change',syncManual);syncManual();
     }
    }
    if(['exam_name','movie_title','cinema_name','origin','destination'].includes(key))input.required=true;
    const source=element('p',fact.document_id?`${fact.filename||'Attachment'} · Page ${fact.page} · ${fact.uncertain?'NEEDS REVIEW':Math.round((fact.confidence||0)*100)+'% confidence'}`:'No reliable source value. Correct this field.', 'pb-source');source.id=input.id+'-source';input.setAttribute('aria-describedby',source.id);
    input.addEventListener('input',()=>{input.setCustomValidity('');input.setAttribute('aria-invalid','false')});input.addEventListener('blur',()=>input.setAttribute('aria-invalid',String(!input.validity.valid)));
    controls.set(key,{input,fact});group.append(label,input,source);grid.append(group);
   }
   fieldset.append(grid);card.append(fieldset);pick.addEventListener('change',()=>fieldset.disabled=!pick.checked);
   rows.push({record,pick,controls,update,manualEndToggle});by('pb-records').append(card);
  }
  if(report.records.length)by('pb-review-title').focus({preventScroll:true});
 }

 by('pb-review').addEventListener('submit',async e=>{
  e.preventDefault();const button=by('pb-confirm');const chosen=rows.filter(r=>r.pick.checked);
  if(!chosen.length||chosen.length>((report.kind==='EXAM'||report.kind==='COLLEGE_ATTENDANCE')?4:20)){feedback('Select '+(report.kind==='EXAM'?'1–4 examinations.':'1–20 separate records.'),true);return}
  if(!by('pb-review').reportValidity())return;
  button.disabled=true;
  try{
   const selections=chosen.map(({record,controls,update,manualEndToggle})=>{
    const corrections={};
    if(manualEndToggle?.checked){corrections.is_manual_end=true;corrections.end='UNKNOWN — MANUAL END'}
    for(const [key,{input,fact}]of controls){
     if(manualEndToggle?.checked && key==='end')continue;
     let value=input.value;
     if(['start','end'].includes(key)){if(value!==input.dataset.originalLocal||fact.uncertain)corrections[key]=value;}
     else if(value!==String(fact.normalized??'')||fact.uncertain)corrections[key]=value;
    }
    const item={candidate_id:record.candidate_id,corrections,is_manual_end:Boolean(manualEndToggle?.checked)};
    if(update.value){const old=confirmedRecords.find(x=>x.booking_id===update.value);item.booking_id=old.booking_id;item.expected_version=old.version}
    return item;
   });
   const result=await api('/api/prebooking/confirm',{import_id:report.import_id,selections,request_id:requestId,opted_in:by('pb-optin').checked});
   feedback(`${result.records.length} schedule(s) confirmed. Status: Prebooked.`);by('pb-review').hidden=true;await timeline();
  }catch(error){feedback(error.message,true)}finally{button.disabled=false}
 });

 // Evidence Submission Form
 by('pb-evidence-form').addEventListener('submit',async e=>{
  e.preventDefault();const btn=by('pb-ev-submit');btn.disabled=true;
  try{
   const date=by('pb-ev-date').value;
   const mode=by('pb-ev-mode').value;
   const startTime=by('pb-ev-start').value;
   const endTime=by('pb-ev-end').value;
   const p1File=by('pb-ev-p1').files[0];
   const p2File=by('pb-ev-p2').files[0];
   const annFile=by('pb-ev-ann').files[0];

   if(!p1File||!p2File)throw Error('Two location photographs are required.');
   if(mode==='EXAM'&&!annFile)throw Error('Examination announcement email screenshot/PDF is required for Exam mode.');

   feedback('Acquiring live device GPS & encoding evidence photographs…');
   const acquireGps=()=>new Promise(res=>{
    if(!by('pb-ev-gps-toggle').checked||!navigator.geolocation){res(null);return;}
    navigator.geolocation.getCurrentPosition(
     pos=>res({latitude:pos.coords.latitude,longitude:pos.coords.longitude,accuracy:pos.coords.accuracy,provider:'browser_geolocation',captured_at_utc:new Date().toISOString()}),
     ()=>res(null),
     {enableHighAccuracy:true,timeout:6000,maximumAge:60000}
    );
   });
   const liveGps=await acquireGps();
   const p1_b64=await base64(p1File);
   const p2_b64=await base64(p2File);
   let ann_b64=null;if(annFile)ann_b64=await base64(annFile);

   const payload={
    attendance_date:date,
    attendance_mode:mode,
    claimed_start:`${date}T${startTime}:00+05:30`,
    claimed_end:`${date}T${endTime}:00+05:30`,
    booking_id:by('pb-ev-booking').value||undefined,
    place_id:by('pb-ev-place').value||undefined,
    require_registered_place:true,
    photo_1:{
     filename:p1File.name,
     data_base64:p1_b64,
     capture_timestamp:`${date}T${startTime}:30+05:30`,
     gps:liveGps
    },
    photo_2:{
     filename:p2File.name,
     data_base64:p2_b64,
     capture_timestamp:`${date}T${endTime}:00+05:30`,
     gps:liveGps
    },
    announcement:ann_b64?{filename:annFile.name,data_base64:ann_b64}:null
   };

   feedback(liveGps?'Submitting evidence with live GPS to Gemma…':'Browser GPS unavailable — submitting evidence as LOCATION_REQUIRED (0 points until GPS verified)…');
   const res=await api('/api/prebooking/college/claim',payload);
   feedback(`Claim submitted! Status: ${res.gemma_decision}. ${res.slots_calculation.slot_count} slots · Points awarded: ${res.points_awarded}.`);
   await loadClaims();
  }catch(err){feedback(err.message,true)}finally{btn.disabled=false}
 });

 // Retrospective Claim Form
 by('pb-retro-form').addEventListener('submit',async e=>{
  e.preventDefault();const btn=by('pb-rt-submit');btn.disabled=true;
  try{
   const date=by('pb-rt-date').value;
   const mode=by('pb-rt-mode').value;
   const startTime=by('pb-rt-start').value;
   const endTime=by('pb-rt-end').value;
   const reason=by('pb-rt-reason').value;
   const p1File=by('pb-rt-p1').files[0];
   const p2File=by('pb-rt-p2').files[0];
   const annFile=by('pb-rt-ann').files[0];

   if(!p1File||!p2File)throw Error('Two location photographs are required.');
   if(mode==='EXAM'&&!annFile)throw Error('Examination announcement is required for Exam mode.');

   feedback('Acquiring live GPS & encoding retrospective evidence…');
   const liveGps=await new Promise(res=>{
    if(!navigator.geolocation){res(null);return;}
    navigator.geolocation.getCurrentPosition(
     pos=>res({latitude:pos.coords.latitude,longitude:pos.coords.longitude,accuracy:pos.coords.accuracy,provider:'browser_geolocation',captured_at_utc:new Date().toISOString()}),
     ()=>res(null),
     {enableHighAccuracy:true,timeout:6000,maximumAge:60000}
    );
   });
   const p1_b64=await base64(p1File);
   const p2_b64=await base64(p2File);
   let ann_b64=null;if(annFile)ann_b64=await base64(annFile);

   const payload={
    attendance_date:date,
    attendance_mode:mode,
    is_retrospective:true,
    retrospective_reason:reason,
    claimed_start:`${date}T${startTime}:00+05:30`,
    claimed_end:`${date}T${endTime}:00+05:30`,
    place_id:by('pb-rt-place').value||undefined,
    require_registered_place:true,
    photo_1:{
     filename:p1File.name,
     data_base64:p1_b64,
     capture_timestamp:`${date}T${startTime}:15+05:30`,
     gps:liveGps
    },
    photo_2:{
     filename:p2File.name,
     data_base64:p2_b64,
     capture_timestamp:`${date}T${endTime}:10+05:30`,
     gps:liveGps
    },
    announcement:ann_b64?{filename:annFile.name,data_base64:ann_b64}:null
   };

   feedback('Submitting retrospective claim to Gemma…');
   const res=await api('/api/prebooking/college/claim',payload);
   feedback(`Retrospective claim submitted! Status: ${res.gemma_decision}. Points: ${res.points_awarded}.`);
   await loadClaims();
  }catch(err){feedback(err.message,true)}finally{btn.disabled=false}
 });

 // Timeline Rendering
 async function timeline(){
  const state=await api('/api/prebooking/state');confirmedRecords=state.records;by('pb-timeline').replaceChildren();
  if(!state.records.length)by('pb-timeline').append(element('p','No prebooking schedules submitted.','pb-muted'));

  // Update booking select dropdown in evidence form
  const bSelect=by('pb-ev-booking');
  while(bSelect.options.length>1)bSelect.remove(1);

  for(const record of state.records){
   if(record.kind==='EXAM'||record.kind==='COLLEGE_ATTENDANCE'){
    const opt=document.createElement('option');opt.value=record.booking_id;
    opt.textContent=`${record.start.slice(0,10)} · ${record.fields?.exam_name?.normalized||'College Attendance'}`;
    bSelect.appendChild(opt);
   }

   const card=element('article',undefined,'pb-card'),fields=record.fields||{};
   const isExam=record.kind==='EXAM'||record.kind==='COLLEGE_ATTENDANCE';
   const isManual=Boolean(record.is_manual_end||record.end==='UNKNOWN — MANUAL END');
   const isActive=(state.active_protection && state.active_protection.exam_ids.includes(record.booking_id)) || (isExam && isManual && !record.actual_end_time && record.status!=='CANCELLED');
   const isCompleted=record.status==='MANUALLY_COMPLETED';
   card.append(element('h4',fields.exam_name?.normalized||fields.movie_title?.normalized||[fields.origin?.normalized,fields.destination?.normalized].filter(Boolean).join(' → ')),element('p',`${record.start} → ${record.end}`));
   const badges=element('div');
   badges.append(element('span',record.kind==='COLLEGE_ATTENDANCE'?'College / Exam':record.kind,'pb-badge'));
   if(isActive){
    const activeBadge=element('span','Active · Attendance in progress','pb-badge');
    activeBadge.style.cssText='background:#c62828;color:#fff;font-weight:bold';
    badges.append(activeBadge);
   } else if(isCompleted){
    const compBadge=element('span','Manually Completed','pb-badge');
    compBadge.style.cssText='background:#2e7d32;color:#fff;font-weight:bold';
    badges.append(compBadge);
   } else {
    badges.append(element('span','Prebooked','pb-badge pb-eligible'));
   }
   badges.append(element('span',record.eligibility.status,'pb-badge pb-eligible'),element('span',record.opt_in_status,'pb-badge pb-opted'),element('span',record.status,'pb-badge'));
   card.append(badges);
   card.append(element('p',`Submitted: ${record.submitted_at} · Deadline: ${record.eligibility.deadline}`,'pb-muted'));
   if(isExam){
    if(isManual && !record.actual_end_time) card.append(element('p','Manual End: Attendance protection active until END EXAM is clicked.','pb-muted'));
    else if(record.resume_at) card.append(element('p',`Monitoring resumes: ${record.resume_at}.`,'pb-muted'));
   }
   if(isActive){
    const endBtn=element('button','END EXAM / ATTENDANCE');
    endBtn.type='button';
    endBtn.style.cssText='background:#d32f2f;color:#fff;font-weight:bold;margin-right:8px;padding:10px 18px';
    endBtn.addEventListener('click',async()=>{
     if(!confirm('End attendance session now? Routine monitoring will resume.'))return;
     try{
      await api('/api/prebooking/end_exam',{booking_id:record.booking_id});
      feedback('Attendance ended manually. Disciplinary schedule resumed.');
      await timeline();
     }catch(err){feedback(err.message,true)}
    });
    card.append(endBtn);
   }
   if(record.status!=='CANCELLED' && !isCompleted){
    const cancel=element('button','Cancel booking');cancel.type='button';cancel.addEventListener('click',async()=>{try{await api('/api/prebooking/cancel',{booking_id:record.booking_id,expected_version:record.version});await timeline()}catch(error){feedback(error.message,true)}});card.append(cancel);
   }
   by('pb-timeline').append(card);
  }
 }

 async function loadClaims(){
  try{
   const res=await api('/api/prebooking/college/claims');
   const container=by('pb-claims-timeline');container.replaceChildren();
   if(!res.claims.length){container.append(element('p','No college attendance claims submitted yet.','pb-muted'));return}
   for(const c of res.claims){
    const card=element('article',undefined,'pb-card');
    card.append(element('h4',`${c.attendance_date} · ${c.attendance_mode==='EXAM'?'Exam Attendance':'Normal College Attendance'}${c.is_retrospective?' (Retrospective)':''}`));
    card.append(element('p',`Interval: ${c.claimed_start.slice(11,16)} → ${c.claimed_end.slice(11,16)} · Submitted: ${c.submission_timestamp.slice(11,19)}`));
    const bRow=element('div');
    bRow.append(element('span',`Status: ${c.gemma_decision}`,c.gemma_decision==='APPROVED'?'pb-badge pb-eligible':c.gemma_decision==='REJECTED'?'pb-badge pb-danger':'pb-badge pb-warning'));
    bRow.append(element('span',`Deadline: ${c.deadline_status}`,c.deadline_status==='ON_TIME'?'pb-badge pb-eligible':'pb-badge pb-danger'));
    bRow.append(element('span',`Eligible Slots: ${c.eligible_hourly_slots.length}`,'pb-badge'));
    bRow.append(element('span',`Points: +${c.points_awarded}`,'pb-badge pb-opted'));
    card.append(bRow);
    if(c.gemma_result?.explanation)card.append(element('p',`Gemma: ${c.gemma_result.explanation}`,'pb-muted'));
    container.append(card);
   }
  }catch(e){}
 }

 async function loadPlaces(){
  try{
   const res=await api('/api/places');
   const places=(res.places||[]).filter(p=>p.is_active!==false);
   for(const selId of ['pb-ev-place','pb-rt-place']){
    const sel=by(selId);if(!sel)continue;
    sel.replaceChildren();
    if(!places.length){
     const opt=document.createElement('option');opt.value='';opt.textContent='No confirmed places yet — Register in Manage Places';sel.append(opt);
    }else{
     for(const pl of places){
      const opt=document.createElement('option');opt.value=pl.place_id;
      opt.textContent=`${pl.place_name} (${pl.category} · ${pl.confirmation_status})`;
      sel.append(opt);
     }
    }
   }
  }catch(e){}
 }

 by('pb-refresh').addEventListener('click',()=>timeline().catch(e=>feedback(e.message,true)));
 by('pb-refresh-claims').addEventListener('click',()=>loadClaims().catch(e=>feedback(e.message,true)));
 timeline().catch(e=>feedback(e.message,true));
 loadClaims().catch(e=>{});
 loadPlaces().catch(e=>{});
})();
</script>
'''

def augment(html):
    return html if 'id="pb-template"' in html else html.replace('</body>',HTML+'\n</body>')
