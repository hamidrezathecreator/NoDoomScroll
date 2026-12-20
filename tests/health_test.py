import sys
from pathlib import Path
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from ui import health


class HealthTest(unittest.TestCase):
    def setUp(self):
        self.state = dict(healthy=True, connected=True, enabled=True, on=True, nowEpoch=100,
                          heartbeatAge=0, serviceState="active", restrictEnd=0)

    def test_connection_without_a_successful_check_is_not_protected(self):
        self.state.update(healthy=False, serviceState="starting")
        self.assertFalse(health.protected(self.state))
        self.assertIn("first successful", health.status_detail(self.state))

    def test_success_requires_configuration_and_fresh_health(self):
        self.assertTrue(health.protected(self.state))
        self.assertFalse(health.protected(self.state, sample_age=11))
        self.state["heartbeatAge"] = 9000
        self.assertFalse(health.protected(self.state, sample_age=2))

    def test_focus_lock_is_protected_when_normal_protection_is_off(self):
        self.state.update(on=False, restrictEnd=200)
        self.assertTrue(health.protected(self.state))
        self.state["restrictEnd"] = 100
        self.assertFalse(health.protected(self.state))
        self.state["restrictEnd"] = 200
        self.assertFalse(health.protected(self.state, now_epoch=201))

    def test_failure_overrides_recent_success(self):
        for flag in ("faulted", "advanced", "unreachable"):
            with self.subTest(flag=flag):
                self.assertFalse(health.protected(dict(self.state, **{flag: True})))

    def test_recovery_instructions_distinguish_failures(self):
        for changes, expected in (
                (dict(enabled=False), "Enable NoDoomScroll"),
                (dict(connected=False), "disconnected"),
                (dict(serviceState="stalled"), "stopped responding"),
                (dict(serviceState="error", healthy=False), "last protection check failed"),
                (dict(unreachable=True), "Retrying automatically"),
                (dict(on=False), "turned off")):
            with self.subTest(changes=changes):
                self.assertIn(expected, health.status_detail(dict(self.state, **changes)))


if __name__ == "__main__":
    unittest.main()
