import unittest
from unittest.mock import patch

from windows.adaptive_resource_monitor import AdaptiveResourceMonitor


class AdaptiveResourceMonitorTests(unittest.TestCase):
    def test_high_load_defers_nonessential_work(self):
        mon = AdaptiveResourceMonitor(high_cpu_threshold=50.0, high_ram_threshold=90.0)
        with patch("psutil.cpu_percent", return_value=88.0), \
             patch("windows.adaptive_resource_monitor.get_workstation_idle_seconds", return_value=0.0), \
             patch("windows.adaptive_resource_monitor.is_workstation_locked", return_value=False):
            snap = mon.sample_once()
        self.assertTrue(snap["high_load"])
        self.assertTrue(mon.should_defer_nonessential())
        self.assertGreater(mon.recommended_poll_interval(10.0), 10.0)

    def test_idle_pause_only_when_strict_session_inactive(self):
        paused = []
        resumed = []
        active_flag = {"active": False}
        mon = AdaptiveResourceMonitor(
            idle_pause_seconds=60.0,
            session_active_fn=lambda: active_flag["active"],
        )
        mon.register_idle_hooks(
            on_pause=lambda: paused.append(1),
            on_resume=lambda: resumed.append(1),
        )
        with patch("psutil.cpu_percent", return_value=10.0), \
             patch("windows.adaptive_resource_monitor.get_workstation_idle_seconds", return_value=120.0), \
             patch("windows.adaptive_resource_monitor.is_workstation_locked", return_value=True):
            snap1 = mon.sample_once()
        self.assertTrue(snap1["idle_paused"])
        self.assertEqual(len(paused), 1)

        # Activating a Strict Session must resume immediately even if workstation was idle
        active_flag["active"] = True
        with patch("psutil.cpu_percent", return_value=10.0), \
             patch("windows.adaptive_resource_monitor.get_workstation_idle_seconds", return_value=120.0), \
             patch("windows.adaptive_resource_monitor.is_workstation_locked", return_value=True):
            snap2 = mon.sample_once()
        self.assertFalse(snap2["idle_paused"])
        self.assertEqual(len(resumed), 1)


if __name__ == "__main__":
    unittest.main()
