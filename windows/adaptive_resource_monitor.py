"""Adaptive system resource and workstation idle monitor for StrictRecords Windows EXE."""

from __future__ import annotations

import ctypes
import logging
import os
import threading
import time
from typing import Any, Callable, Dict, List, Optional

logger = logging.getLogger("AdaptiveResourceMonitor")

HAS_WIN32 = os.name == "nt"


class _LASTINPUTINFO(ctypes.Structure):
    _fields_ = [("cbSize", ctypes.c_uint), ("dwTime", ctypes.c_uint)]


def get_workstation_idle_seconds() -> float:
    """Return seconds since last user keyboard/mouse input on Windows."""
    if not HAS_WIN32:
        return 0.0
    try:
        info = _LASTINPUTINFO()
        info.cbSize = ctypes.sizeof(_LASTINPUTINFO)
        if ctypes.windll.user32.GetLastInputInfo(ctypes.byref(info)):
            tick = ctypes.windll.kernel32.GetTickCount()
            elapsed_ms = (tick - info.dwTime) & 0xFFFFFFFF
            return max(0.0, elapsed_ms / 1000.0)
    except Exception:
        pass
    return 0.0


def is_workstation_locked() -> bool:
    """Detect whether the Windows desktop is locked / screen saver desktop active."""
    if not HAS_WIN32:
        return False
    try:
        hdesk = ctypes.windll.user32.OpenInputDesktop(0, False, 0x0001)
        if not hdesk:
            return True
        ctypes.windll.user32.CloseDesktop(hdesk)
        return False
    except Exception:
        return False


class AdaptiveResourceMonitor:
    """Samples CPU, RAM, GPU, disk, and network load and pauses idle-safe subsystems."""

    def __init__(
        self,
        *,
        high_cpu_threshold: float = 82.0,
        high_ram_threshold: float = 85.0,
        idle_pause_seconds: float = 180.0,
        session_active_fn: Optional[Callable[[], bool]] = None,
    ):
        self.high_cpu_threshold = float(high_cpu_threshold)
        self.high_ram_threshold = float(high_ram_threshold)
        self.idle_pause_seconds = float(idle_pause_seconds)
        self.session_active_fn = session_active_fn or (lambda: False)

        self._lock = threading.Lock()
        self._stop_event = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._last_disk_counters: Optional[tuple] = None
        self._last_net_counters: Optional[tuple] = None
        self._last_sample_ts: float = 0.0
        self._idle_paused: bool = False
        self._pause_hooks: List[Callable[[], None]] = []
        self._resume_hooks: List[Callable[[], None]] = []
        self._snapshot: Dict[str, Any] = {
            "cpu_percent": 0.0,
            "ram_percent": 0.0,
            "ram_available_mb": 0.0,
            "process_rss_mb": 0.0,
            "gpu_percent": None,
            "disk_read_mb_s": 0.0,
            "disk_write_mb_s": 0.0,
            "disk_free_gb": 0.0,
            "net_rx_kb_s": 0.0,
            "net_tx_kb_s": 0.0,
            "idle_seconds": 0.0,
            "workstation_locked": False,
            "high_load": False,
            "idle_paused": False,
            "strict_session_active": False,
            "sampled_at": 0.0,
        }

    def register_idle_hooks(
        self,
        *,
        on_pause: Optional[Callable[[], None]] = None,
        on_resume: Optional[Callable[[], None]] = None,
    ) -> None:
        with self._lock:
            if on_pause:
                self._pause_hooks.append(on_pause)
            if on_resume:
                self._resume_hooks.append(on_resume)

    def _sample_gpu_best_effort(self) -> Optional[float]:
        # Only query lightweight Nvidia SMI when explicitly available via PATH; avoid heavy WMI queries.
        return None

    def sample_once(self) -> Dict[str, Any]:
        now = time.time()
        cpu_pct = 0.0
        ram_pct = 0.0
        ram_avail_mb = 0.0
        rss_mb = 0.0
        disk_r = 0.0
        disk_w = 0.0
        disk_free_gb = 0.0
        net_rx = 0.0
        net_tx = 0.0

        try:
            import psutil

            cpu_pct = float(psutil.cpu_percent(interval=None))
            vm = psutil.virtual_memory()
            ram_pct = float(vm.percent)
            ram_avail_mb = round(vm.available / (1024 * 1024), 1)
            rss_mb = round(psutil.Process(os.getpid()).memory_info().rss / (1024 * 1024), 2)

            dt = max(0.5, now - self._last_sample_ts) if self._last_sample_ts > 0 else 1.0
            dio = psutil.disk_io_counters()
            if dio is not None:
                cur_d = (dio.read_bytes, dio.write_bytes)
                if self._last_disk_counters is not None:
                    disk_r = round(max(0, cur_d[0] - self._last_disk_counters[0]) / dt / (1024 * 1024), 2)
                    disk_w = round(max(0, cur_d[1] - self._last_disk_counters[1]) / dt / (1024 * 1024), 2)
                self._last_disk_counters = cur_d
            du = psutil.disk_usage(os.getcwd())
            disk_free_gb = round(du.free / (1024 * 1024 * 1024), 2)

            nio = psutil.net_io_counters()
            if nio is not None:
                cur_n = (nio.bytes_recv, nio.bytes_sent)
                if self._last_net_counters is not None:
                    net_rx = round(max(0, cur_n[0] - self._last_net_counters[0]) / dt / 1024.0, 2)
                    net_tx = round(max(0, cur_n[1] - self._last_net_counters[1]) / dt / 1024.0, 2)
                self._last_net_counters = cur_n
        except Exception:
            pass

        idle_sec = round(get_workstation_idle_seconds(), 1)
        locked = is_workstation_locked()
        session_active = False
        try:
            session_active = bool(self.session_active_fn())
        except Exception:
            session_active = False

        high_load = (cpu_pct >= self.high_cpu_threshold) or (ram_pct >= self.high_ram_threshold)
        should_idle_pause = (not session_active) and (locked or idle_sec >= self.idle_pause_seconds)

        hooks_to_run: List[Callable[[], None]] = []
        with self._lock:
            self._last_sample_ts = now
            if should_idle_pause and not self._idle_paused:
                self._idle_paused = True
                hooks_to_run = list(self._pause_hooks)
            elif (not should_idle_pause) and self._idle_paused:
                self._idle_paused = False
                hooks_to_run = list(self._resume_hooks)

            self._snapshot = {
                "cpu_percent": round(cpu_pct, 1),
                "ram_percent": round(ram_pct, 1),
                "ram_available_mb": ram_avail_mb,
                "process_rss_mb": rss_mb,
                "gpu_percent": self._sample_gpu_best_effort(),
                "disk_read_mb_s": disk_r,
                "disk_write_mb_s": disk_w,
                "disk_free_gb": disk_free_gb,
                "net_rx_kb_s": net_rx,
                "net_tx_kb_s": net_tx,
                "idle_seconds": idle_sec,
                "workstation_locked": locked,
                "high_load": high_load,
                "idle_paused": self._idle_paused,
                "strict_session_active": session_active,
                "sampled_at": now,
            }
            snap = dict(self._snapshot)

        for fn in hooks_to_run:
            try:
                fn()
            except Exception as exc:
                logger.debug("AdaptiveResourceMonitor hook error: %s", exc)

        return snap

    def get_snapshot(self) -> Dict[str, Any]:
        with self._lock:
            return dict(self._snapshot)

    def should_defer_nonessential(self) -> bool:
        with self._lock:
            return bool(self._snapshot.get("high_load") or self._snapshot.get("idle_paused"))

    def recommended_poll_interval(self, base_seconds: float, max_seconds: float = 120.0) -> float:
        if self.should_defer_nonessential():
            return min(max_seconds, max(base_seconds, base_seconds * 2.5))
        return base_seconds

    def start(self, interval_sec: float = 15.0) -> None:
        with self._lock:
            if self._thread and self._thread.is_alive():
                return
            self._stop_event.clear()
            self._thread = threading.Thread(
                target=self._loop,
                args=(max(5.0, float(interval_sec)),),
                daemon=True,
                name="AdaptiveResourceMonitor",
            )
            self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._thread and self._thread.is_alive():
            self._thread.join(timeout=2.0)

    def _loop(self, interval_sec: float) -> None:
        self.sample_once()
        while not self._stop_event.wait(interval_sec):
            try:
                self.sample_once()
            except Exception as exc:
                logger.debug("AdaptiveResourceMonitor loop error: %s", exc)
