"""Evidence-only media soak accounting. This never changes session or score state."""
import json
import time
from pathlib import Path


class MediaStabilityRecorder:
    def __init__(self, path):
        self.path = Path(path)
        self.last_sample = 0
        self.session_id = None
        self.started = None
        self.samples = 0
        self.gaps = 0
        self.last_good = None

    def sample(self, session_id, active, health, now=None):
        now = time.time() if now is None else now
        if now - self.last_sample < 5:
            return
        elapsed = now - self.last_sample if self.last_sample else 0
        self.last_sample = now
        if session_id != self.session_id:
            self.session_id = session_id
            self.started = None
            self.samples = self.gaps = 0
        sources = health.get('expandable_diagnostics', {})
        control = health.get('control', {})
        good = bool(active and session_id and control.get('state') == 'CONNECTED')
        for source_id in ('IOS_FRONT_CAMERA', 'IOS_FULL_SCREEN_SHARE'):
            source = sources.get(source_id, {})
            rx = source.get('receiver_stats', {})
            good = good and source.get('classification') == 'IOS_SHARING_ACTIVE_AND_RECEIVING'
            row = dict(timestamp=now, session_id=session_id, device_id=control.get('device_id'),
                source_id=source_id, connection_generation=rx.get('connection_generation'),
                control_state=control.get('state'), heartbeat_channel=control.get('channel'),
                heartbeat_sequence=control.get('sequence'), heartbeat_rtt_ms=control.get('rtt_ms'),
                ice_state=rx.get('iceConnectionState'), received_fps=rx.get('rx_fps'),
                decoded_fps=rx.get('decoded_fps'), processing_fps=rx.get('processing_fps'),
                last_frame_age=now-rx['last_rx_epoch'] if rx.get('last_rx_epoch') else None,
                resolution=rx.get('resolution'), packet_loss=rx.get('packetsLost'),
                jitter=rx.get('jitter'), classification=source.get('classification'))
            self.path.parent.mkdir(parents=True, exist_ok=True)
            # Keep a bounded diagnostic journal without media, SDP or credentials.
            if not self.path.exists() or self.path.stat().st_size < 20_000_000:
                with self.path.open('a', encoding='utf-8') as stream:
                    stream.write(json.dumps(row) + '\n')
        if good and elapsed <= 10:
            self.started = self.started if self.started is not None else now
            self.samples += 1
            self.last_good = now
        else:
            if self.started is not None:
                self.gaps += 1
            self.started = None
            self.samples = 0

    def report(self):
        duration = max(0, self.last_good-self.started) if self.started is not None and self.last_good else 0
        return dict(continuous_verified_seconds=duration, samples=self.samples,
            interruptions=self.gaps, session_id=self.session_id, log_path=str(self.path),
            ten_minute_reception='PASS' if duration >= 600 and self.samples >= 121 else 'NOT_VERIFIED',
            thirty_minute_reception='PASS' if duration >= 1800 and self.samples >= 361 else 'NOT_VERIFIED',
            visual_confirmation='NOT_VERIFIED', controlled_network_recovery='NOT_VERIFIED',
            background_foreground_recovery='NOT_VERIFIED', orientation_check='NOT_VERIFIED')
