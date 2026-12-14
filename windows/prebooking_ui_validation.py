"""Exercise the shipped components in native WebView2 with an isolated real SQLite/API.

No live session, production database, scores or privacy permissions are used.
"""
import base64
import json
import threading
import time
import os
from datetime import datetime,timedelta,timezone
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit,parse_qs


def run(api_class,directory):
    import webview
    from core.database import StrictRecordsDB
    from core.prebooking_api import dispatch,read_body
    from core.prebooking_ui import augment
    from core.full_page_capture_ui import augment as capture_ui
    from windows.page_capture import capture_native
    out=Path(directory).resolve();out.mkdir(parents=True,exist_ok=True)
    db=StrictRecordsDB(str(out/'isolated-ui.db'))
    html=capture_ui(augment('''<!doctype html><html><head><meta charset="utf-8"><style>
    *{box-sizing:border-box}body{margin:0;background:#0b1117;color:#eef4fa;font:15px system-ui;height:100vh;display:flex;flex-direction:column;overflow:hidden}header{height:64px;padding:18px 24px;background:#111b23;flex-shrink:0}main{display:flex;flex:1;min-height:0}aside{width:205px;flex-shrink:0;background:#111a22;padding:24px}#page-events{overflow-y:auto;flex:1;min-width:0;padding:22px}button,input{font:inherit}
    </style></head><body><header>StrictRecords · Attachment prebooking verification · ISOLATED TEST</header><main><aside>Dashboard<br><br><strong>Official Events</strong><br><br>No live data</aside><section id="page-events"></section></main></body></html>'''))
    actual_dashboard=os.environ.get('STRICTRECORDS_VERIFY_FULL_DASHBOARD')=='1'
    if actual_dashboard:
        from core.ui_dashboard import DASHBOARD_HTML
        html=DASHBOARD_HTML
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args):pass
        def _send_json(self,result,status=200):
            data=json.dumps(result).encode();self.send_response(status);self.send_header('Content-Type','application/json');self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data)
        def do_GET(self):
            url=urlsplit(self.path)
            if dispatch(self,'GET',url.path,parse_qs(url.query)):return
            if url.path.startswith('/api/'):
                self._send_json({'success':True,'records':[],'activities':[],'items':[],'score':0,'notifications':[],'is_test':True});return
            data=html.encode();self.send_response(200);self.send_header('Content-Type','text/html; charset=utf-8');self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data)
        def do_POST(self):
            url=urlsplit(self.path)
            try:body=read_body(self)
            except ValueError as e:self._send_json({'error':str(e)},400);return
            dispatch(self,'POST',url.path,parse_qs(url.query),body)
    Handler.db=db
    server=ThreadingHTTPServer(('127.0.0.1',0),Handler)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    api=api_class(port=server.server_port)
    # Save diagnostic captures into this isolated report directory.
    def capture(width,height):
        try:return capture_native(api._window,width,height,out)
        except Exception as e:return {'success':False,'error':str(e)}
    api.capture_full_page=capture
    window=webview.create_window('StrictRecords · Prebooking verification',f'http://127.0.0.1:{server.server_port}/',js_api=api,width=1280,height=720)
    api._window=window
    report={'success':False,'production_data_opened':False,'actual_webview2':True,'components':['core/prebooking_ui.py','core/full_page_capture_ui.py','windows/page_capture.py']}
    def wait(expression,timeout=35):
        end=time.monotonic()+timeout
        while time.monotonic()<end:
            value=window.evaluate_js(expression)
            if value:return value
            time.sleep(.15)
        raise TimeoutError(expression)
    def check():
        try:
            wait("!!document.getElementById('pb-files') && !!window.pywebview?.api")
            if actual_dashboard:
                window.evaluate_js("document.querySelectorAll('.app-page').forEach(e=>{e.classList.remove('active');e.style.display='none'});const events=document.getElementById('page-events');events.classList.add('active');events.style.display='block'")
                report['actual_dashboard_shell']=True
            events=''
            for n in range(4):
                day=(datetime.now(timezone.utc)+timedelta(days=n+2)).strftime('%Y%m%d')
                events+=f'BEGIN:VEVENT\nUID:UI-TEST-{n}\nSUMMARY:Test examination {n+1}\nDTSTART:{day}T090000Z\nDTEND:{day}T110000Z\nEND:VEVENT\n'
            payload=base64.b64encode(('BEGIN:VCALENDAR\nVERSION:2.0\n'+events+'END:VCALENDAR\n').encode()).decode()
            window.evaluate_js("""(()=>{const bytes=Uint8Array.from(atob(%s),c=>c.charCodeAt(0));const data=new DataTransfer();data.items.add(new File([bytes],'EXPLICIT-TEST-timetable.ics',{type:'text/calendar'}));const input=document.getElementById('pb-files');input.files=data.files;input.dispatchEvent(new Event('change'));document.getElementById('pb-import').requestSubmit();})()"""%json.dumps(payload))
            wait("document.querySelectorAll('#pb-records article').length===4")
            window.evaluate_js("document.querySelectorAll('#pb-records input[name=candidate]').forEach(x=>{x.checked=true;x.dispatchEvent(new Event('change'))});document.getElementById('pb-optin').checked=true;document.getElementById('pb-review').requestSubmit()")
            wait("document.querySelectorAll('#pb-timeline article').length===4")
            report['real_ics_import_and_four_schedule_confirmation']=True
            report['viewports']=[]
            for width,height in ((1280,720),(1366,768),(1600,900),(1920,1080)):
                window.resize(width,height)
                # Test exact CSS viewports even when the physical monitor caps native window size.
                from System import Action
                pending=threading.Event();result={}
                def override():
                    try:result['task']=window.native.browser.webview.CoreWebView2.CallDevToolsProtocolMethodAsync('Emulation.setDeviceMetricsOverride',json.dumps({'width':width,'height':height,'deviceScaleFactor':1,'mobile':False}))
                    except Exception as e:result['error']=str(e)
                    finally:pending.set()
                window.native.BeginInvoke(Action(override));assert pending.wait(10)
                if 'error' in result:raise RuntimeError(result['error'])
                assert result['task'].Wait(10000)
                time.sleep(.35)
                state=window.evaluate_js("(()=>{const p=document.getElementById('page-events');const bad=[...p.querySelectorAll('button,input')].filter(e=>{const r=e.getBoundingClientRect();return r.width>0&&(r.right>innerWidth+2||r.left<0)});return {width:innerWidth,height:innerHeight,horizontalOverflow:document.documentElement.scrollWidth>innerWidth+2,clippedControls:bad.length,scrollHeight:p.scrollHeight,clientHeight:p.clientHeight}})()")
                assert not state['horizontalOverflow'] and state['clippedControls']==0,state
                assert state['width']==width and state['height']==height,state
                report['viewports'].append(state)
            reset=threading.Event()
            def clear():
                window.native.browser.webview.CoreWebView2.CallDevToolsProtocolMethodAsync('Emulation.clearDeviceMetricsOverride','{}');reset.set()
            window.native.BeginInvoke(Action(clear));assert reset.wait(10)
            window.resize(1280,720);time.sleep(.3)
            window.evaluate_js("(()=>{let p=document.getElementById('page-events');while(p&&p.scrollHeight<=p.clientHeight+2)p=p.parentElement;window.__captureTestScroll=p||document.scrollingElement;window.__captureTestScroll.scrollTop=285;document.getElementById('srCapturePage').click()})()")
            text=wait("(()=>{const t=document.getElementById('srCaptureFeedback').textContent;return t.startsWith('Saved complete page:')?t:(t.includes('failed')||t.includes('not ready')?t:false)})()",60)
            assert text.startswith('Saved complete page:'),text
            wait("!document.getElementById('srCapturePage').disabled")
            restored=window.evaluate_js("window.__captureTestScroll.scrollTop")
            assert abs(restored-285)<2,restored
            path=text.split(': ',1)[1]
            from PIL import Image
            with Image.open(path) as image:
                report['full_page_capture']={'path':path,'width':image.width,'height':image.height,'scroll_restored':restored}
                assert image.height>1000
            with db._connect() as c:
                assert c.execute('SELECT COUNT(*) FROM prebooking_records').fetchone()[0]==4
                report['score_events_created']=c.execute('SELECT COUNT(*) FROM score_events').fetchone()[0]
                assert report['score_events_created']==0
            report['success']=True
        except Exception as error:
            import traceback
            report.update(error=str(error),traceback=traceback.format_exc())
        finally:
            (out/'native-ui-verification.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
            window.destroy();server.shutdown()
    webview.start(check,gui='edgechromium',debug=False)
