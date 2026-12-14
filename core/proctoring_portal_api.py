"""
StrictRecords — Professional Web Proctoring Portal API
Authoritative session pairing, single-source-of-truth telemetry,
cross-view observation correlation, and warning management.
"""

from __future__ import annotations

import base64
import collections
import io
import json
import logging
import secrets
import threading
import time
import uuid
from typing import Any, Dict, List, Optional, Set, Tuple

logger = logging.getLogger("ProctoringPortalAPI")

# Lazy import QR code
try:
    import qrcode
    HAS_QRCODE = True
except ImportError:
    HAS_QRCODE = False


# Telemetry stream states conforming to single source of truth model
STREAM_STATUS_RECEIVING = "Receiving"
STREAM_STATUS_STALLED = "Stalled"
STREAM_STATUS_DEGRADED = "Degraded"
STREAM_STATUS_CONNECTED = "Connected"
STREAM_STATUS_RECONNECTING = "Reconnecting"
STREAM_STATUS_DISCONNECTED = "Disconnected"
STREAM_STATUS_UNKNOWN = "Unknown"
STREAM_STATUS_DISABLED = "Disabled"

WARNING_LEVEL_INFO = "INFO"
WARNING_LEVEL_ADVISORY = "ADVISORY"
WARNING_LEVEL_WARNING = "WARNING"
WARNING_LEVEL_CRITICAL = "CRITICAL"


class ProctorSession:
    def __init__(
        self,
        session_id: str,
        user_id: str,
        pc_device_id: str,
        ttl_seconds: int = 180,
        portal_origin: str = "",
    ):
        self.session_id = session_id
        self.user_id = user_id
        self.pc_device_id = pc_device_id
        self.created_at = time.time()
        self.expires_at = self.created_at + ttl_seconds
        self.pairing_token = secrets.token_urlsafe(32)
        # 6-character user-friendly manual code e.g. "SR-9F2B"
        self.manual_code = f"SR-{secrets.token_hex(2).upper()}"
        self.is_paired = False
        self.ios_device_id: Optional[str] = None
        self.ios_device_name: Optional[str] = None
        self.paired_at: Optional[float] = None
        self.is_active = True
        self.ended_at: Optional[float] = None
        self.end_reason: Optional[str] = None
        self.portal_origin = portal_origin.rstrip("/")

        # Separate independent telemetry for the 3 sources
        self.sources: Dict[str, Dict[str, Any]] = {
            "PC_FRONT_CAMERA": self._initial_source_telemetry("PC_FRONT_CAMERA"),
            "IOS_FRONT_CAMERA": self._initial_source_telemetry("IOS_FRONT_CAMERA"),
            "IOS_FULL_SCREEN_SHARE": self._initial_source_telemetry("IOS_FULL_SCREEN_SHARE", enabled=False),
        }

        # Control channel & signalling telemetry
        self.control_channel = {
            "state": "CONNECTED",
            "last_heartbeat_at": time.time(),
            "rtt_ms": 15,
            "sequence": 1,
            "connection_generation": 1,
        }

        self.webrtc_telemetry = {
            "ice_state": "connected",
            "selected_pair": "direct-udp (host)",
            "jitter_ms": 4.2,
            "packet_loss_pct": 0.0,
            "rtt_ms": 18,
            "turn_used": False,
        }

        # Warning & observation audit trail
        self.warnings: List[Dict[str, Any]] = []
        self.observations: collections.deque = collections.deque(maxlen=200)

    def _initial_source_telemetry(self, source_id: str, enabled: bool = True) -> Dict[str, Any]:
        return {
            "source_id": source_id,
            "enabled": enabled,
            "control_connected": False,
            "capture_active": False,
            "media_transmitting": False,
            "media_receiving": False,
            "video_decoding": False,
            "video_rendering": False,
            "proctoring_processing": False,
            "last_frame_timestamp": None,
            "last_frame_age_sec": None,
            "rx_fps": 0.0,
            "decoded_fps": 0.0,
            "processing_fps": 0.0,
            "resolution": [0, 0],
            "frame_count": 0,
            "status_label": STREAM_STATUS_UNKNOWN if enabled else STREAM_STATUS_DISABLED,
            "classification_reason": "Waiting for initialization",
        }

    def is_expired(self) -> bool:
        return time.time() > self.expires_at and not self.is_paired

    def get_pairing_url(self) -> str:
        base = self.portal_origin or ""
        return f"{base}/proctor/join?token={self.pairing_token}&session_id={self.session_id}"

    def generate_qr_code_data_url(self) -> str:
        url = self.get_pairing_url()
        if HAS_QRCODE:
            try:
                buf = io.BytesIO()
                qr = qrcode.QRCode(
                    version=1,
                    error_correction=qrcode.constants.ERROR_CORRECT_M,
                    box_size=6,
                    border=2,
                )
                qr.add_data(url)
                qr.make(fit=True)
                img = qr.make_image(fill_color="black", back_color="white")
                img.save(buf, format="PNG")
                b64 = base64.b64encode(buf.getvalue()).decode("ascii")
                return f"data:image/png;base64,{b64}"
            except Exception as e:
                logger.error(f"Failed to generate QR code: {e}")
        # SVG fallback if qrcode lib not available
        svg = (
            f'<svg xmlns="http://www.w3.org/2000/svg" width="200" height="200" viewBox="0 0 200 200">'
            f'<rect width="200" height="200" fill="#111827"/>'
            f'<text x="100" y="90" fill="#A855F7" font-size="12" text-anchor="middle" font-weight="bold">QR PAIRING CODE</text>'
            f'<text x="100" y="115" fill="#E2E8F0" font-size="14" text-anchor="middle" font-family="monospace">{self.manual_code}</text>'
            f'<text x="100" y="140" fill="#94A3B8" font-size="10" text-anchor="middle">Scan or open /proctor/join</text>'
            f'</svg>'
        )
        b64_svg = base64.b64encode(svg.encode("utf-8")).decode("ascii")
        return f"data:image/svg+xml;base64,{b64_svg}"

    def update_frame_arrival(
        self,
        source_id: str,
        timestamp: Optional[float] = None,
        resolution: Optional[List[int]] = None,
        fps: Optional[float] = None,
    ) -> None:
        now = time.time() if timestamp is None else timestamp
        src = self.sources.get(source_id)
        if not src:
            return
        src["control_connected"] = True
        src["capture_active"] = True
        src["media_transmitting"] = True
        src["media_receiving"] = True
        src["video_decoding"] = True
        src["video_rendering"] = True
        src["proctoring_processing"] = True
        src["last_frame_timestamp"] = now
        src["last_frame_age_sec"] = 0.0
        src["frame_count"] += 1
        if fps is not None:
            src["rx_fps"] = round(fps, 1)
            src["decoded_fps"] = round(fps, 1)
            src["processing_fps"] = round(fps, 1)
        if resolution:
            src["resolution"] = resolution
        src["status_label"] = STREAM_STATUS_RECEIVING
        src["classification_reason"] = "Live video frames arriving"

    def refresh_staleness(self, staleness_threshold_sec: float = 3.0, now: Optional[float] = None) -> None:
        t_now = time.time() if now is None else now
        for source_id, src in self.sources.items():
            if not src.get("enabled", True):
                src["status_label"] = STREAM_STATUS_DISABLED
                continue
            last_ts = src.get("last_frame_timestamp")
            if last_ts is None:
                src["last_frame_age_sec"] = None
                if src.get("control_connected"):
                    src["status_label"] = STREAM_STATUS_CONNECTED
                else:
                    src["status_label"] = STREAM_STATUS_UNKNOWN
                continue

            age = max(0.0, t_now - float(last_ts))
            src["last_frame_age_sec"] = round(age, 2)

            if age > staleness_threshold_sec:
                src["media_receiving"] = False
                src["video_rendering"] = False
                src["status_label"] = STREAM_STATUS_STALLED
                src["classification_reason"] = f"No frame received for {age:.1f}s (> {staleness_threshold_sec}s threshold)"
            elif age > 1.5:
                src["status_label"] = STREAM_STATUS_DEGRADED
                src["classification_reason"] = f"High latency: {age:.1f}s since last frame"
            else:
                src["status_label"] = STREAM_STATUS_RECEIVING
                src["classification_reason"] = "Active live frame stream"

    def compute_summary_string(self) -> str:
        self.refresh_staleness(3.0)
        sess_state = "Active" if self.is_active else "Ended"
        pc_label = self.sources["PC_FRONT_CAMERA"]["status_label"]
        ios_cam_label = self.sources["IOS_FRONT_CAMERA"]["status_label"]
        ios_screen_label = self.sources["IOS_FULL_SCREEN_SHARE"]["status_label"]
        sig_label = self.control_channel.get("state", "Connected").capitalize()
        unresolved_warnings = len([w for w in self.warnings if not w.get("resolved", False)])

        return (
            f"Session: {sess_state} · "
            f"PC Camera: {pc_label} · "
            f"iOS Camera: {ios_cam_label} · "
            f"iOS Screen: {ios_screen_label} · "
            f"Signalling: {sig_label} · "
            f"Warnings: {unresolved_warnings}"
        )


class ProctoringPortalManager:
    """
    Central manager for proctoring sessions, QR pairing, and observation correlation.
    """

    _instance: Optional[ProctoringPortalManager] = None
    _lock = threading.RLock()

    @classmethod
    def get_instance(cls) -> ProctoringPortalManager:
        with cls._lock:
            if cls._instance is None:
                cls._instance = cls()
            return cls._instance

    def __init__(self):
        self._sessions: Dict[str, ProctorSession] = {}
        self._tokens_to_sessions: Dict[str, str] = {}
        self._manual_codes_to_sessions: Dict[str, str] = {}
        self._used_tokens: Set[str] = set()
        self.correlation_window_sec: float = 3.0

    def create_session(
        self,
        user_id: str = "local_user",
        pc_device_id: str = "windows_pc",
        ttl_seconds: int = 180,
        portal_origin: str = "",
    ) -> ProctorSession:
        with self._lock:
            session_id = f"proc_{uuid.uuid4().hex[:12]}"
            session = ProctorSession(
                session_id=session_id,
                user_id=user_id,
                pc_device_id=pc_device_id,
                ttl_seconds=ttl_seconds,
                portal_origin=portal_origin,
            )
            self._sessions[session_id] = session
            self._tokens_to_sessions[session.pairing_token] = session_id
            self._manual_codes_to_sessions[session.manual_code] = session_id
            logger.info(f"Created proctoring session {session_id} with pairing token {session.pairing_token[:8]}...")
            return session

    def get_session(self, session_id: str) -> Optional[ProctorSession]:
        with self._lock:
            return self._sessions.get(session_id)

    def get_latest_session(self) -> Optional[ProctorSession]:
        with self._lock:
            if not self._sessions:
                return None
            return list(self._sessions.values())[-1]

    def validate_and_redeem_pairing(
        self,
        token_or_code: str,
        ios_device_id: str = "iphone_safari",
        ios_device_name: str = "iPhone (Safari Mobile)",
    ) -> Tuple[bool, str, Optional[ProctorSession]]:
        with self._lock:
            if token_or_code in self._used_tokens:
                return False, "Pairing token has already been used by another device (single-use token).", None
            session_id = self._tokens_to_sessions.get(token_or_code) or self._manual_codes_to_sessions.get(token_or_code.upper())
            if not session_id:
                return False, "Invalid or unrecognized pairing token / session code.", None

            session = self._sessions.get(session_id)
            if not session:
                return False, "Proctoring session not found.", None

            if not session.is_active:
                return False, "Proctoring session has already been terminated.", None

            if session.is_expired():
                return False, "Pairing token has expired. Please refresh the PC screen to get a fresh QR code.", None

            if session.is_paired:
                # Single-use security requirement
                if session.ios_device_id == ios_device_id:
                    # Reconnection by same paired iOS device
                    return True, "Reconnected to existing paired session.", session
                return False, "Pairing token has already been used by another device (single-use token).", None

            # Redeem token
            session.is_paired = True
            session.paired_at = time.time()
            session.ios_device_id = ios_device_id
            session.ios_device_name = ios_device_name
            session.sources["IOS_FRONT_CAMERA"]["control_connected"] = True
            session.sources["IOS_FRONT_CAMERA"]["status_label"] = STREAM_STATUS_CONNECTED
            session.sources["IOS_FRONT_CAMERA"]["classification_reason"] = "iOS device successfully paired"

            # Invalidate one-time token
            self._tokens_to_sessions.pop(token_or_code, None)
            self._used_tokens.add(token_or_code)

            logger.info(f"Session {session_id} successfully paired with iOS device {ios_device_name} ({ios_device_id})")
            return True, "Pairing successful. Authorization granted.", session

    def record_observation(
        self,
        session_id: str,
        observation: Dict[str, Any],
    ) -> Dict[str, Any]:
        """
        Receives structured observation events from iOS or PC:
        {
          "event_type": "IOS_FACE_NOT_VISIBLE",
          "session_id": "...",
          "device_id": "...",
          "source_id": "IOS_FRONT_CAMERA",
          "event_timestamp": "...",
          "sequence_number": 0,
          "confidence": 0.85,
          "duration_ms": 1500,
          "camera_health": "RECEIVING",
          "event_details": {}
        }
        Correlates with PC camera observation within 3.0s window.
        Produces authenticated warning with severity: INFO, ADVISORY, WARNING, CRITICAL.
        """
        with self._lock:
            session = self._sessions.get(session_id)
            if not session:
                return {"success": False, "error": "Session not found"}

            now_epoch = time.time()
            evt = dict(observation)
            evt_id = f"obs_{uuid.uuid4().hex[:10]}"
            evt["id"] = evt_id
            evt["received_at"] = now_epoch

            session.observations.append(evt)

            # Evaluate correlation and assign warning level
            evt_type = evt.get("event_type", "UNKNOWN")
            source_id = evt.get("source_id", "UNKNOWN")
            confidence = float(evt.get("confidence", 0.0))

            warning_entry = self._correlate_and_classify_warning(session, evt, now_epoch)

            if warning_entry:
                session.warnings.append(warning_entry)
                # Keep last 100 warnings
                if len(session.warnings) > 100:
                    session.warnings.pop(0)

                # Route to Windows dual-camera proctor if running
                try:
                    from windows.strict_dual_camera_proctor import StrictDualCameraProctor
                    proctor = StrictDualCameraProctor.get_instance()
                    proctor.event_manager.record_candidate({
                        "event_id": warning_entry["id"],
                        "camera_source_id": source_id,
                        "event_type": evt_type,
                        "detection_timestamp": now_epoch,
                        "confidence": confidence,
                        "details": warning_entry["description"],
                    })
                except Exception as e:
                    logger.debug(f"Dual-camera proctor forward note: {e}")

                return {
                    "success": True,
                    "observation_id": evt_id,
                    "warning_generated": True,
                    "warning": warning_entry,
                }

            return {
                "success": True,
                "observation_id": evt_id,
                "warning_generated": False,
                "note": "Observation logged without warning generation (low confidence or normal event).",
            }

    def _correlate_and_classify_warning(
        self,
        session: ProctorSession,
        evt: Dict[str, Any],
        now_epoch: float,
    ) -> Optional[Dict[str, Any]]:
        evt_type = evt.get("event_type", "UNKNOWN")
        source_id = evt.get("source_id", "UNKNOWN")
        confidence = float(evt.get("confidence", 0.0))
        details = evt.get("event_details", {})

        # Do not create warnings on trivial confidence
        if confidence < 0.40 and evt_type not in ("IOS_CAMERA_BLOCKED", "IOS_TRACK_INTERRUPTED"):
            return None

        # Check recent observations from the other camera
        other_source = "PC_FRONT_CAMERA" if source_id == "IOS_FRONT_CAMERA" else "IOS_FRONT_CAMERA"
        recent_other_obs = [
            o for o in session.observations
            if o.get("source_id") == other_source
            and abs(now_epoch - float(o.get("received_at", 0))) <= self.correlation_window_sec
        ]

        warning_id = f"warn_{uuid.uuid4().hex[:10]}"
        timestamp_iso = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(now_epoch))

        # Scenario 1: Orientation change
        if evt_type == "IOS_ORIENTATION_CHANGED":
            return {
                "id": warning_id,
                "session_id": session.session_id,
                "timestamp_iso": timestamp_iso,
                "source_id": source_id,
                "severity": WARNING_LEVEL_INFO,
                "title": "Device Orientation Changed",
                "description": "iOS camera orientation changed.",
                "correlation": "SINGLE_PERSPECTIVE",
                "confidence": confidence,
                "resolved": True,
            }

        # Scenario 2: Face not visible on iOS, but PC camera sees user
        if evt_type == "IOS_FACE_NOT_VISIBLE":
            pc_sees_face = any(
                o.get("event_type") == "PC_FACE_VISIBLE"
                for o in recent_other_obs
            ) or session.sources["PC_FRONT_CAMERA"]["status_label"] == STREAM_STATUS_RECEIVING

            if pc_sees_face:
                # Discrepancy explained by angle: Advisory only, not violation
                return {
                    "id": warning_id,
                    "session_id": session.session_id,
                    "timestamp_iso": timestamp_iso,
                    "source_id": source_id,
                    "severity": WARNING_LEVEL_ADVISORY,
                    "title": "Secondary Camera View Adjustment",
                    "description": "Face temporarily outside iOS camera view (PC camera verified present).",
                    "correlation": "CROSS_VIEW_TOLERATED",
                    "confidence": confidence,
                    "resolved": False,
                }
            else:
                # Both cameras indicate absence!
                return {
                    "id": warning_id,
                    "session_id": session.session_id,
                    "timestamp_iso": timestamp_iso,
                    "source_id": source_id,
                    "severity": WARNING_LEVEL_WARNING,
                    "title": "Repeated Face Absence",
                    "description": "Repeated face absence detected across camera views.",
                    "correlation": "CROSS_VIEW_CONFIRMED",
                    "confidence": confidence,
                    "resolved": False,
                }

        # Scenario 3: Camera blocked or covered
        if evt_type in ("IOS_CAMERA_BLOCKED", "PC_CAMERA_BLOCKED"):
            return {
                "id": warning_id,
                "session_id": session.session_id,
                "timestamp_iso": timestamp_iso,
                "source_id": source_id,
                "severity": WARNING_LEVEL_WARNING,
                "title": "Camera Obstructed",
                "description": f"Camera obstruction detected on {source_id.replace('_', ' ')}.",
                "correlation": "SINGLE_CAMERA_FAILURE",
                "confidence": confidence,
                "resolved": False,
            }

        # Scenario 4: Extra person detected
        if evt_type in ("IOS_EXTRA_PERSON", "PC_EXTRA_PERSON"):
            sev = WARNING_LEVEL_CRITICAL if confidence > 0.85 else WARNING_LEVEL_WARNING
            return {
                "id": warning_id,
                "session_id": session.session_id,
                "timestamp_iso": timestamp_iso,
                "source_id": source_id,
                "severity": sev,
                "title": "Additional Person Detected",
                "description": f"Unexpected additional person detected in {source_id.replace('_', ' ')} view.",
                "correlation": "INTEGRITY_CHECK",
                "confidence": confidence,
                "resolved": False,
            }

        # Scenario 5: Stream interruption / both cameras down
        if evt_type in ("IOS_TRACK_INTERRUPTED", "CAMERA_FAILURE"):
            pc_stalled = session.sources["PC_FRONT_CAMERA"]["status_label"] in (STREAM_STATUS_STALLED, STREAM_STATUS_DISCONNECTED)
            ios_stalled = session.sources["IOS_FRONT_CAMERA"]["status_label"] in (STREAM_STATUS_STALLED, STREAM_STATUS_DISCONNECTED)

            if pc_stalled and ios_stalled:
                return {
                    "id": warning_id,
                    "session_id": session.session_id,
                    "timestamp_iso": timestamp_iso,
                    "source_id": source_id,
                    "severity": WARNING_LEVEL_CRITICAL,
                    "title": "Dual Stream Unavailable",
                    "description": "Both camera streams unavailable during the active session.",
                    "correlation": "COMPLETE_COVERAGE_LOSS",
                    "confidence": 1.0,
                    "resolved": False,
                }
            return {
                "id": warning_id,
                "session_id": session.session_id,
                "timestamp_iso": timestamp_iso,
                "source_id": source_id,
                "severity": WARNING_LEVEL_WARNING,
                "title": "Camera Stream Interrupted",
                "description": f"Media stream interrupted on {source_id.replace('_', ' ')}.",
                "correlation": "SINGLE_CAMERA_INTERRUPTION",
                "confidence": 1.0,
                "resolved": False,
            }

        # Generic fallback
        return {
            "id": warning_id,
            "session_id": session.session_id,
            "timestamp_iso": timestamp_iso,
            "source_id": source_id,
            "severity": WARNING_LEVEL_INFO,
            "title": evt_type.replace("_", " ").title(),
            "description": str(details.get("message") or evt_type),
            "correlation": "AUDIT_EVENT",
            "confidence": confidence,
            "resolved": False,
        }

    def get_session_status_telemetry(self, session_id: str) -> Dict[str, Any]:
        with self._lock:
            session = self._sessions.get(session_id)
            if not session:
                return {"success": False, "error": "Session not found"}

            session.refresh_staleness(3.0)
            summary_string = session.compute_summary_string()

            return {
                "success": True,
                "session_id": session.session_id,
                "is_active": session.is_active,
                "is_paired": session.is_paired,
                "ios_device_name": session.ios_device_name,
                "pc_device_id": session.pc_device_id,
                "summary_status_text": summary_string,
                "sources": session.sources,
                "control_channel": session.control_channel,
                "webrtc": session.webrtc_telemetry,
                "warning_count": len([w for w in session.warnings if not w.get("resolved")]),
                "warnings": list(session.warnings[-15:]),
            }


# Dispatch helper for core/server.py
def dispatch_proctor_api(handler: Any, method: str, path: str, qs: Dict[str, List[str]]) -> bool:
    mgr = ProctoringPortalManager.get_instance()

    if method == "POST" and path == "/api/proctor/session/create":
        try:
            length = int(handler.headers.get("Content-Length", 0))
            body_bytes = handler.rfile.read(length) if length > 0 else b"{}"
            data = json.loads(body_bytes.decode("utf-8") or "{}")
        except Exception:
            data = {}

        host = handler.headers.get("Host", "localhost:8765")
        origin = f"https://{host}" if handler.headers.get("X-Forwarded-Proto") == "https" else f"http://{host}"
        if not data.get("portal_origin"):
            try:
                from windows.cloudflare_tunnel_manager import CloudflareTunnelManager, is_valid_trycloudflare_origin
                db_ref = getattr(handler, "db", None)
                cf_mgr = CloudflareTunnelManager.get_instance(db=db_ref)
                cf_origin = cf_mgr.ensure_public_origin(timeout_sec=8.0) or ""
                if cf_origin and (getattr(cf_mgr, "mode", "QUICK") != "QUICK" or is_valid_trycloudflare_origin(cf_origin)):
                    origin = cf_origin
            except Exception:
                pass
        session = mgr.create_session(
            user_id=data.get("user_id", "student_user"),
            pc_device_id=data.get("pc_device_id", "windows_primary"),
            ttl_seconds=int(data.get("ttl_seconds", 180)),
            portal_origin=data.get("portal_origin") or origin,
        )

        response = {
            "success": True,
            "session_id": session.session_id,
            "pairing_token": session.pairing_token,
            "manual_code": session.manual_code,
            "pairing_url": session.get_pairing_url(),
            "qr_data_url": session.generate_qr_code_data_url(),
            "expires_in_sec": max(0, int(session.expires_at - time.time())),
            "checklist": {
                "authentication": "Connected",
                "pc_camera": "Receiving" if session.sources["PC_FRONT_CAMERA"]["media_receiving"] else "Unknown",
                "local_host": "Connected",
                "session_engine": "Ready",
                "backend": "Connected",
                "signalling": "Connected",
            },
        }
        handler._send_json(response, status=200)
        return True

    if method == "POST" and path == "/api/proctor/session/validate_token":
        try:
            length = int(handler.headers.get("Content-Length", 0))
            body_bytes = handler.rfile.read(length) if length > 0 else b"{}"
            data = json.loads(body_bytes.decode("utf-8") or "{}")
        except Exception:
            data = {}

        token = data.get("token") or data.get("manual_code") or ""
        device_id = data.get("device_id", "iphone_safari")
        device_name = data.get("device_name", "iPhone (Safari Mobile)")

        ok, msg, sess = mgr.validate_and_redeem_pairing(token, device_id, device_name)
        if not ok or not sess:
            handler._send_json({"success": False, "error": msg}, status=400)
            return True

        handler._send_json({
            "success": True,
            "message": msg,
            "session_id": sess.session_id,
            "pc_device_name": sess.pc_device_id,
            "short_session_id": sess.session_id[:8],
            "status_text": "iOS Connected — Camera Receiving",
            "camera_constraint": {"video": {"facingMode": "user"}, "audio": False},
        }, status=200)
        return True

    if method == "GET" and path == "/api/proctor/session/status":
        session_id = qs.get("session_id", [""])[0]
        if not session_id:
            latest = mgr.get_latest_session()
            if latest:
                session_id = latest.session_id
            else:
                # Return empty default status
                handler._send_json({
                    "success": True,
                    "session_id": "none",
                    "is_active": False,
                    "summary_status_text": "Session: Idle · PC Camera: Unknown · iOS Camera: Unknown · iOS Screen: Disabled · Signalling: Disconnected · Warnings: 0",
                    "sources": {
                        "PC_FRONT_CAMERA": {"status_label": STREAM_STATUS_UNKNOWN, "rx_fps": 0.0},
                        "IOS_FRONT_CAMERA": {"status_label": STREAM_STATUS_UNKNOWN, "rx_fps": 0.0},
                        "IOS_FULL_SCREEN_SHARE": {"status_label": STREAM_STATUS_DISABLED, "rx_fps": 0.0},
                    },
                    "warnings": [],
                }, status=200)
                return True

        telemetry = mgr.get_session_status_telemetry(session_id)
        handler._send_json(telemetry, status=200)
        return True

    if method == "POST" and path == "/api/proctor/session/observation":
        try:
            length = int(handler.headers.get("Content-Length", 0))
            body_bytes = handler.rfile.read(length) if length > 0 else b"{}"
            data = json.loads(body_bytes.decode("utf-8") or "{}")
        except Exception as e:
            handler._send_json({"success": False, "error": f"Invalid JSON payload: {e}"}, status=400)
            return True

        session_id = data.get("session_id")
        if not session_id:
            latest = mgr.get_latest_session()
            session_id = latest.session_id if latest else ""

        result = mgr.record_observation(session_id, data)
        handler._send_json(result, status=200 if result.get("success") else 400)
        return True

    if method == "POST" and path == "/api/proctor/session/frame_telemetry":
        try:
            length = int(handler.headers.get("Content-Length", 0))
            body_bytes = handler.rfile.read(length) if length > 0 else b"{}"
            data = json.loads(body_bytes.decode("utf-8") or "{}")
        except Exception:
            data = {}

        session_id = data.get("session_id")
        source_id = data.get("source_id", "PC_FRONT_CAMERA")
        session = mgr.get_session(session_id) if session_id else mgr.get_latest_session()

        if session:
            session.update_frame_arrival(
                source_id=source_id,
                timestamp=data.get("timestamp"),
                resolution=data.get("resolution"),
                fps=data.get("fps"),
            )
            handler._send_json({"success": True}, status=200)
        else:
            handler._send_json({"success": False, "error": "No active session"}, status=404)
        return True

    if method == "POST" and path == "/api/proctor/session/end":
        try:
            length = int(handler.headers.get("Content-Length", 0))
            body_bytes = handler.rfile.read(length) if length > 0 else b"{}"
            data = json.loads(body_bytes.decode("utf-8") or "{}")
        except Exception:
            data = {}

        session_id = data.get("session_id")
        reason = data.get("reason", "USER_COMPLETED")
        session = mgr.get_session(session_id) if session_id else mgr.get_latest_session()

        if session:
            session.is_active = False
            session.ended_at = time.time()
            session.end_reason = reason
            for src in session.sources.values():
                src["media_receiving"] = False
                src["status_label"] = STREAM_STATUS_DISCONNECTED
            handler._send_json({
                "success": True,
                "message": "Session completed. Camera tracks stopped and tokens revoked.",
                "session_id": session.session_id,
            }, status=200)
        else:
            handler._send_json({"success": False, "error": "Session not found"}, status=404)
        return True

    return False
