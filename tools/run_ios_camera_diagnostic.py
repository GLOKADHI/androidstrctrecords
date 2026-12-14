"""Isolated 15-minute iOS test: in-memory authority, sanitized logs, no recording.

Uses the production camera client, gateway and native WebRTC decoder. It never
opens the production database or starts an authoritative Strict Session.
"""
from __future__ import annotations

import argparse
import asyncio
import json
from pathlib import Path
import re
import secrets
import sys
import time
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / 'tools'))

from aiohttp import web
from core.strict_ios_camera import trusted_origin
from core.strict_ios_camera_client import HTML, JS
from run_ios_camera_preview import Preview
from windows.strict_ios_receiver import IOSVideoReceiver


class DiagnosticPreview(Preview):
    def __init__(self, origin, directory, port=54411, lifetime=900, resume_manifest=None):
        super().__init__(origin)
        self.directory = Path(directory)
        self.directory.mkdir(parents=True, exist_ok=True)
        self.port, self.lifetime = port, lifetime
        self.diagnostic_credential = secrets.token_urlsafe(32)
        self.config['diagnostic_sink'] = self.record
        self.client_event_count = 0
        self.last_frame_log = 0
        self.last_ack = 0
        self.last_sequence = 0
        self.manager._companion_timer = self.timer_snapshot
        if resume_manifest:
            manifest = json.loads(Path(resume_manifest).read_text(encoding='utf-8'))
            parts = urlsplit(manifest['url'])
            if ('https://' + parts.netloc != origin or not parts.fragment or
                    time.time() >= manifest['test_expires_at']):
                raise ValueError('Same-link diagnostic is expired or has a different origin.')
            self.entry = parts.fragment
            self.created = manifest['test_expires_at'] - lifetime
            with self.db._connect() as connection:
                connection.execute('UPDATE strict_preparations SET expires_at=?', (manifest['test_expires_at'],))
        self.record({'event': 'diagnostic_created', 'lifetime_seconds': lifetime})

    def timer_snapshot(self, preparation_id, account_id):
        if (preparation_id, account_id) != (self.pid, 'preview'):
            raise PermissionError('Wrong diagnostic timer.')
        return {'session_id': self.sid, 'running': True,
                'remaining_seconds': max(0, 600 - (time.time() - (self.joined_at or time.time()))),
                'label': 'Isolated diagnostic timer · no points'}

    def record(self, data):
        # Only explicitly selected metadata reaches this sink, never raw bodies.
        record = {'observed_at': time.time(), 'side': 'windows', **data}
        with (self.directory / 'events.jsonl').open('a', encoding='utf-8') as output:
            output.write(json.dumps(record, sort_keys=True) + '\n')

    async def _page(self, request):
        self.record({'event': 'diagnostic_page_requested'})
        page = HTML.replace('/ios-camera/client.js', '/ios-camera/client.js?bootstrap=1')
        page = page.replace('iPhone Camera Companion', 'iOS Signaling Diagnostic')
        page = page.replace('<section class="session-box">',
            '<p class="fine">ISOLATED DIAGNOSTIC — no study session or points. '
            'Connection events and frame counts are logged on Windows; video is '
            'not recorded. Start Camera explicitly to send video only.</p>'
            '<section class="session-box">')
        page = page.replace('id="screenShareSection"', 'id="screenShareSection" hidden style="display:none"')
        return web.Response(text=page, content_type='text/html')

    async def _script(self, request):
        self.record({'event': 'camera_script_requested', 'bootstrap': 'bootstrap' in request.query})
        if 'bootstrap' not in request.query:
            return web.Response(text=JS, content_type='application/javascript')
        return web.Response(content_type='application/javascript', text=r'''
(async()=>{
 const token=location.hash.slice(1);history.replaceState(null,'',location.pathname);
 try {
  const r=await fetch('/preview/enroll',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({token})});
  const data=await r.json();if(!r.ok)throw Error(data.error||'Diagnostic invitation expired');
  window.strictIOSTimerBinding=data.binding;
  window.strictIOSDiagnostics={endpoint:'/preview/events',credential:data.diagnostic_credential};
  history.replaceState(null,'','/ios-camera?preparation_id='+encodeURIComponent(data.binding.preparation_id)+'#'+data.camera_token);
  await import('/ios-camera/client.js');
 } catch(error) {
  document.getElementById('cameraState').textContent='Diagnostic enrollment failed';
  document.getElementById('cameraHelp').textContent=error.message;
 }
})();''')

    async def enroll(self, request):
        response = await super().enroll(request)
        if response.status == 200:
            data = json.loads(response.text)
            data['diagnostic_credential'] = self.diagnostic_credential
            self.record({'event': 'invitation_enrolled'})
            return web.json_response(data)
        return response

    async def client_event(self, request):
        body = await self._body(request)
        if not secrets.compare_digest(str(body.get('diagnostic_credential', '')), self.diagnostic_credential):
            raise PermissionError('Diagnostic authorization required.')
        if time.time() >= self.created + self.lifetime:
            raise PermissionError('Diagnostic expired.')
        self.client_event_count += 1
        if self.client_event_count > 1000:
            return web.Response(status=429)
        event = body.get('event')
        if not isinstance(event, dict):
            raise ValueError('Diagnostic object required.')
        clean = {}
        for key in ('event', 'state', 'stage', 'error_name', 'peer_state', 'signaling_state'):
            value = event.get(key)
            if isinstance(value, str) and re.fullmatch(r'[a-zA-Z0-9_ .:-]{1,90}', value):
                clean[key] = value
        for key in ('elapsed_ms', 'attempt', 'close_code', 'clean', 'success'):
            value = event.get(key)
            if isinstance(value, (int, float, bool)) and abs(value) < 1e12:
                clean[key] = value
        self.record({'side': 'ios', **clean})
        return web.json_response({'success': True})

    async def timer(self, request):
        response = await super().timer(request)
        data = json.loads(response.text)
        data['timer']['label'] = 'Isolated diagnostic timer · no points'
        return web.json_response(data)

    async def status(self, request):
        if request.remote not in ('127.0.0.1', '::1') or request.host != f'127.0.0.1:{self.port}':
            return web.Response(status=403)
        state = self.store.status('preview', self.pid)
        return web.json_response({
            'diagnostic': True, 'gateway_ready': self.ready,
            'joined': self.entry_used, 'state': state.get('state'),
            'streaming': state.get('streaming', False),
            'frames_received': state.get('frame_sequence', 0),
            'last_frame_at': state.get('last_frame_at'),
            'microphone_present': (state.get('diagnostics') or {}).get('audio_tracks_present', False),
            'client_events_received': self.client_event_count,
            'expires_at': self.created + self.lifetime,
        })

    async def frame(self, identity, pixels):
        # Actual native decoder callback. Pixels are discarded, never written.
        observed = self.store.receiver_identity(identity['camera_id'])
        self.last_sequence = observed['frame_sequence']
        now = time.time()
        if now - self.last_frame_log >= 5:
            self.record({'event': 'frames_decoded', 'frames_received': self.last_sequence})
            self.last_frame_log = now
        ws = self.sockets.get(identity['camera_id'])
        if ws and not ws.closed and now - self.last_ack >= .25:
            await ws.send_json({'type': 'receiver_frames', 'session_id': self.sid,
                                'frames_received': self.last_sequence, 'last_frame_at': now})
            self.last_ack = now

    async def run(self):
        @web.middleware
        async def security(request, handler):
            if request.path == '/preview/local-status':
                return await handler(request)
            if request.host != self.origin.removeprefix('https://'):
                return web.Response(status=403)
            if (request.method != 'GET' or request.path.endswith('/signaling')) and request.headers.get('Origin') != self.origin:
                return web.Response(status=403)
            try:
                response = await handler(request)
            except (PermissionError, ValueError, TypeError, KeyError) as error:
                self.record({'event': 'http_request_rejected', 'error_name': type(error).__name__})
                response = web.json_response({'success': False, 'error': 'Diagnostic authorization failed or link expired.'}, status=403)
            self._headers(response)
            return response

        app = web.Application(client_max_size=32768, middlewares=[security])
        for path, handler in [('/', self._page), ('/ios-camera', self._page), ('/strict-session/companion', self._page),
            ('/ios-camera/client.js', self._script), ('/ios-camera/client.css', self._style),
            ('/ios-camera/health', self._health), ('/ios-camera/signaling', self._signal),
            ('/preview/local-status', self.status)]:
            app.router.add_get(path, handler)
        for path, handler in [('/preview/enroll', self.enroll), ('/preview/events', self.client_event),
            ('/ios-camera/redeem', self._redeem), ('/ios-camera/opened', self._opened),
            ('/ios-camera/refresh', self._refresh), ('/ios-camera/status', self._status),
            ('/api/strict_session/preparation/heartbeat', self.timer)]:
            app.router.add_post(path, handler)
        self.receiver = IOSVideoReceiver(self.store, on_frame=self.frame)
        self.runner = web.AppRunner(app, access_log=None)
        await self.runner.setup()
        await web.TCPSite(self.runner, '127.0.0.1', self.port).start()
        await self._verify_tls()
        if not self.ready:
            raise RuntimeError('Diagnostic HTTPS verification failed.')
        import qrcode
        self.entry_expires = min(time.time() + 600, self.created + self.lifetime)
        url = self.origin + '/#' + self.entry
        qrcode.make(url).save(self.directory / 'ios-diagnostic-qr.png')
        manifest = {'url': url, 'invitation_expires_at': self.entry_expires,
            'test_expires_at': self.created + self.lifetime,
            'local_status': f'http://127.0.0.1:{self.port}/preview/local-status',
            'logs': str(self.directory / 'events.jsonl'), 'production_database_used': False}
        (self.directory / 'invitation.json').write_text(json.dumps(manifest, indent=2), encoding='utf-8')
        self.record({'event': 'diagnostic_ready'})
        print('DIAGNOSTIC_READY', flush=True)
        try:
            await asyncio.sleep(max(0, self.created + self.lifetime - time.time()))
        finally:
            self.store.stop_session(self.sid)
            await self.receiver.close()
            await self.runner.cleanup()
            self.record({'event': 'diagnostic_ended', 'frames_received': self.last_sequence})


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--origin', required=True)
    parser.add_argument('--report-dir', required=True)
    parser.add_argument('--resume-manifest')
    args = parser.parse_args()
    asyncio.run(DiagnosticPreview(trusted_origin(args.origin), args.report_dir,
                                resume_manifest=args.resume_manifest).run())
