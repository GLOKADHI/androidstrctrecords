"""Two read-only OpenCV viewers for the existing authorized iOS media receiver.

Does not open a camera, request permissions, record media or change session state.
Close individual windows independently; Escape closes both.
"""
import argparse
import base64
import json
import logging
from pathlib import Path
import threading
import time
import urllib.request

import cv2
import numpy as np

SOURCES = ('IOS_FRONT_CAMERA', 'IOS_FULL_SCREEN_SHARE')
TITLES = {SOURCES[0]: 'StrictRoutines - iOS Front Camera + Monitoring Engine',
          SOURCES[1]: 'StrictRoutines - iPad Screen Share + Monitoring Engine'}


def request(path, payload):
    req = urllib.request.Request('http://127.0.0.1:8765'+path,
        data=json.dumps(payload).encode(), headers={
            'Content-Type': 'application/json', 'X-StrictRoutines-Study': '1'})
    with urllib.request.urlopen(req, timeout=3) as response:
        return json.load(response)


def decode(value):
    if not isinstance(value, str) or len(value) > 3_000_000:
        return None
    try:
        return cv2.imdecode(np.frombuffer(base64.b64decode(value, validate=True), np.uint8), cv2.IMREAD_COLOR)
    except Exception:
        return None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--preparation-id', required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    logging.basicConfig(filename=str(args.output.with_suffix('.log')), level=logging.INFO)
    lock, stopped = threading.Lock(), threading.Event()
    latest = {'at': 0, 'preview': {}, 'health': {}, 'error': 'Waiting for receiver'}

    def observe():
        last_health = 0
        while not stopped.is_set():
            try:
                preview = request('/api/strict_session/preparation/camera_status',
                                  {'preparation_id': args.preparation_id})
                health = None
                if time.monotonic()-last_health > 1:
                    health = request('/api/strict_session/predemo/report', {}).get('media_health', {})
                    last_health = time.monotonic()
                with lock:
                    latest.update(at=time.time(), preview=preview, error='')
                    if health is not None:
                        latest['health'] = health
            except Exception as error:
                with lock:
                    latest['error'] = type(error).__name__
            stopped.wait(.3)

    threading.Thread(target=observe, daemon=True, name='ReadOnlyIOSPreview').start()
    active = set(SOURCES)
    for index, source in enumerate(SOURCES):
        cv2.namedWindow(TITLES[source], cv2.WINDOW_NORMAL)
        cv2.resizeWindow(TITLES[source], 880, 660)
        cv2.moveWindow(TITLES[source], 25+index*905, 100)
    last_saved = 0
    try:
        while active:
            with lock:
                snapshot = dict(latest)
            now = time.time()
            preview, health = snapshot['preview'], snapshot['health']
            control = health.get('control', {})
            diagnostics = health.get('expandable_diagnostics', {})
            summary = {}
            for source in tuple(active):
                try:
                    if cv2.getWindowProperty(TITLES[source], cv2.WND_PROP_VISIBLE) < 1:
                        active.remove(source)
                        continue
                except cv2.error:
                    active.remove(source)
                    continue
                detail = diagnostics.get(source, {})
                rx = detail.get('receiver_stats', {})
                camera = source == SOURCES[0]
                data = preview.get('preview' if camera else 'ipad_screen_share') or {}
                stamp = data.get('observed_at' if camera else 'last_frame_epoch')
                age = max(0, now-stamp) if isinstance(stamp, (int, float)) else None
                fresh = age is not None and age < 3 and now-snapshot['at'] < 3
                frame = decode(data.get('jpeg' if camera else 'preview_jpeg')) if fresh else None
                canvas = np.full((660, 880, 3), (20, 16, 12), np.uint8)
                if frame is not None:
                    height, width = frame.shape[:2]
                    scale = min(880/width, 460/height)
                    image = cv2.resize(frame, (max(1,int(width*scale)), max(1,int(height*scale))))
                    h, w = image.shape[:2]
                    canvas[195:195+h, (880-w)//2:(880-w)//2+w] = image
                else:
                    cv2.putText(canvas, 'NO CURRENT SOURCE FRAMES', (180,400),
                                cv2.FONT_HERSHEY_SIMPLEX, .7, (70,170,240), 2)
                def number(key):
                    value = rx.get(key)
                    return f'{value:.1f}' if isinstance(value,(int,float)) else 'N/A'
                lines = [source,
                    f"Control: {control.get('state','UNKNOWN')} | ACK seq: {control.get('sequence','N/A')}",
                    f"Engine: {detail.get('classification','IOS_STATUS_UNKNOWN')}",
                    f"Rx {number('rx_fps')} | Decode {number('decoded_fps')} | Process {number('processing_fps')} FPS",
                    f"Frame age: {age:.1f}s" if age is not None else 'Frame age: no decoded frame received',
                    (f"Face: {data.get('face_presence','UNVERIFIED')} | Gaze: {data.get('gaze_status','UNVERIFIED')}" if camera else
                     f"Screen activity: {data.get('activity_level','UNKNOWN')} | Resolution: {data.get('resolution','UNKNOWN')}"),
                    'READ ONLY | No microphone | No recording | Esc closes both']
                for index, line in enumerate(lines):
                    cv2.putText(canvas, line, (12,23+index*25), cv2.FONT_HERSHEY_SIMPLEX,
                                .48 if index else .6, (180,225,230), 1, cv2.LINE_AA)
                cv2.imshow(TITLES[source], canvas)
                summary[source] = dict(fresh_frame_displayed=frame is not None, frame_age=age,
                    classification=detail.get('classification'), receiver=rx)
            if now-last_saved > 2:
                args.output.write_text(json.dumps(dict(at=now, control=control.get('state'),
                    sources=summary, error=snapshot['error'], read_only=True), indent=2), encoding='utf-8')
                last_saved = now
            if cv2.waitKey(40) & 0xff == 27:
                break
    finally:
        stopped.set()
        cv2.destroyAllWindows()


if __name__ == '__main__':
    try:
        main()
    except Exception:
        logging.exception('OpenCV viewer failed')
        raise
