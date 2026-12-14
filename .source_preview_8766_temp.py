from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from core.ui_dashboard import DASHBOARD_HTML
class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == '/' or self.path.startswith('/?'):
            body = DASHBOARD_HTML.encode('utf-8')
            self.send_response(200); self.send_header('Content-Type','text/html; charset=utf-8'); self.send_header('Content-Length', str(len(body))); self.end_headers(); self.wfile.write(body); return
        if self.path.startswith('/api/'):
            body = json.dumps({'ok':False,'error':'Source preview only: backend data and writes are disconnected.'}).encode()
            self.send_response(503); self.send_header('Content-Type','application/json'); self.send_header('Content-Length',str(len(body))); self.end_headers(); self.wfile.write(body); return
        self.send_error(404)
    def do_POST(self):
        length = int(self.headers.get('Content-Length','0')); self.rfile.read(length)
        body = json.dumps({'ok':False,'error':'Source preview only: writes are disabled.'}).encode()
        self.send_response(503); self.send_header('Content-Type','application/json'); self.send_header('Content-Length',str(len(body))); self.end_headers(); self.wfile.write(body)
    def log_message(self, fmt, *args): pass
ThreadingHTTPServer(('127.0.0.1',8766), Handler).serve_forever()
