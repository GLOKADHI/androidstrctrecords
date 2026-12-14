"""Read-only QR-session check. Never starts a session, captures media or changes points."""
import argparse
from datetime import datetime
import json
from pathlib import Path
import time
import urllib.request
from zoneinfo import ZoneInfo


def status():
    request = urllib.request.Request('http://127.0.0.1:8765/api/strict_session/predemo/report',
        data=b'{}', headers={'Content-Type': 'application/json', 'X-StrictRoutines-Study': '1'})
    with urllib.request.urlopen(request, timeout=4) as response:
        return json.load(response)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--seconds', type=int, default=120)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    deadline, ready_since = time.monotonic() + args.seconds, None
    samples, previous = [], None
    while time.monotonic() < deadline:
        row = {'time': datetime.now(ZoneInfo('Asia/Kolkata')).isoformat()}
        try:
            report = status()
            health = report.get('media_health', {})
            control = health.get('control', {})
            row['control'] = {k: control.get(k) for k in ('state', 'sequence', 'age_seconds', 'channel',
                'rtt_ms', 'last_client_ack_sequence', 'consecutive_missed_heartbeats', 'device_id', 'session_id')}
            row['sources'] = {}
            ready = control.get('state') == 'CONNECTED'
            for source in ('IOS_FRONT_CAMERA', 'IOS_FULL_SCREEN_SHARE'):
                detail = health.get('expandable_diagnostics', {}).get(source, {})
                rx = detail.get('receiver_stats', {})
                row['sources'][source] = dict(classification=detail.get('classification'),
                    reason=detail.get('classification_reason'), receiver={key: rx.get(key) for key in (
                        'rx_fps', 'decoded_fps', 'processing_fps', 'rx_frames_count', 'decoded_frames_count',
                        'processed_frames_count', 'last_rx_epoch', 'last_decoded_epoch', 'last_processed_epoch',
                        'resolution', 'connection_id', 'connection_generation', 'receiver_state',
                        'packetsReceived', 'packetsLost', 'jitter', 'rttMs')})
                ready = ready and detail.get('classification') == 'IOS_SHARING_ACTIVE_AND_RECEIVING'
            ready_since = (ready_since or time.monotonic()) if ready else None
            row['both_receiving_seconds'] = round(time.monotonic() - ready_since, 1) if ready_since else 0
            compact = dict(control=control.get('state'), sources={k: dict(
                state=v['classification'], rx=v['receiver']['rx_fps'], process=v['receiver']['processing_fps'])
                for k, v in row['sources'].items()})
            encoded = json.dumps(compact)
            if encoded != previous:
                print(row['time'], encoded, flush=True)
                previous = encoded
        except Exception as error:
            row['error'] = type(error).__name__
            ready_since = None
        samples.append(row)
        args.output.write_text(json.dumps(dict(samples=samples,
            sustained_initial_reception_verified=bool(ready_since and time.monotonic()-ready_since >= 20),
            actual_session_transition='NOT VERIFIED', ten_minute_stability='NOT VERIFIED',
            thirty_minute_stability='NOT VERIFIED'), indent=2), encoding='utf-8')
        if ready_since and time.monotonic() - ready_since >= 20:
            print('Both sources delivered current received/decoded/processed frames for 20 seconds.', flush=True)
            return
        time.sleep(5)
    print('Observation ended; see the measured results. Missing streams remain NOT VERIFIED.', flush=True)


if __name__ == '__main__':
    main()
