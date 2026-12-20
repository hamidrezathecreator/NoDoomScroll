"""Background IPC and retry checks; Android and Kivy are replaced with small adapters."""
import ast
import importlib.util
from pathlib import Path
from queue import Full, Queue
import sys
from threading import Event, get_ident
import types
import unittest
from unittest.mock import Mock, patch

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from ui.requests import RequestQueue


class RequestQueueTest(unittest.TestCase):
    def setUp(self):
        self.callbacks = Queue()
        self.requests = RequestQueue(self.callbacks.put)

    def complete(self):
        self.callbacks.get(timeout=3)()

    def test_blocked_request_does_not_block_caller_or_dispatch_on_worker(self):
        release = Event()
        caller = get_ident()
        received = []

        def work():
            self.assertNotEqual(get_ident(), caller)
            if not release.wait(3):
                raise TimeoutError("request was not released")
            return 42

        try:
            self.assertTrue(self.requests.submit("state", work,
                            lambda result, error: received.append((get_ident(), result, error))))
            self.assertEqual(received, [])
        finally:
            release.set()
        self.assertEqual(received, [])
        self.complete()
        self.assertEqual(received, [(caller, 42, None)])

    def test_reads_are_coalesced_until_delivery_and_can_retry(self):
        done = Mock()
        self.assertTrue(self.requests.submit("state", lambda: 1, done))
        self.assertFalse(self.requests.submit("state", lambda: 2, done))
        self.complete()
        self.assertTrue(self.requests.submit("state", lambda: 3, done))
        self.complete()
        self.assertEqual([call.args for call in done.call_args_list], [(1, None), (3, None)])

    def test_mutations_keep_order_and_failure_does_not_stop_queue(self):
        performed, received = [], []

        def fail():
            performed.append("failed")
            raise RuntimeError("provider restarting")

        self.requests.submit(None, fail, lambda result, error: received.append(error))
        for value in (1, 2):
            self.requests.submit(None, lambda value=value: performed.append(value),
                                 lambda result, error: received.append(error))
        for _ in range(3):
            self.complete()
        self.assertEqual(performed, ["failed", 1, 2])
        self.assertIsInstance(received[0], RuntimeError)
        self.assertEqual(received[1:], [None, None])

    def test_slow_changes_remain_pending_and_are_not_retried(self):
        clock = [0]
        requests = RequestQueue(self.callbacks.put, clock=lambda: clock[0])
        release = Event()
        performed = []

        def work():
            release.wait(3)
            performed.append("saved")

        try:
            requests.submit(None, work, Mock(), label="change")
            clock[0] = 11
            self.assertEqual(requests.status(), dict(pending=1, saving=True, slow=True))
        finally:
            release.set()
        self.complete()
        self.assertEqual(performed, ["saved"])
        self.assertEqual(requests.status(), dict(pending=0, saving=False, slow=False))

    def test_queue_is_bounded_even_before_results_are_delivered(self):
        for _ in range(32):
            self.requests.submit(None, lambda: None, Mock(), label="change")
        with self.assertRaises(Full):
            self.requests.submit(None, lambda: None, Mock(), label="change")
        for _ in range(32):
            self.complete()
        self.assertTrue(self.requests.submit("state", lambda: None, Mock()))
        self.complete()


class PlatformTest(unittest.TestCase):
    def setUp(self):
        self.callbacks = Queue()
        modules = {name: types.ModuleType(name) for name in
                   ("android", "android.permissions", "jnius", "kivy", "kivy.base", "kivy.clock", "kivy.logger",
                    "ui.shell")}
        modules["android.permissions"].Permission = object
        modules["android.permissions"].request_permissions = Mock()
        modules["jnius"].autoclass = lambda name: object
        modules["kivy.clock"].Clock = types.SimpleNamespace(
            schedule_once=lambda callback: self.callbacks.put(callback))
        modules["kivy.base"].ExceptionHandler = object
        modules["kivy.base"].ExceptionManager = types.SimpleNamespace(PASS="pass", add_handler=Mock())
        modules["kivy.logger"].Logger = Mock()
        modules["ui.shell"].Shell = object
        modules["ui.shell"].EMPTY = {}
        spec = importlib.util.spec_from_file_location("nds_platform_test", ROOT / "main.py")
        module = importlib.util.module_from_spec(spec)
        with patch.dict(sys.modules, modules):
            spec.loader.exec_module(module)
        self.module = module
        self.app = module.NoDoomScrollApp()
        self.app.state = dict(nowEpoch=40, apps=["existing"], browsers=[], stats=[],
                              unreachable=False, protected=True, connected=True, enabled=True,
                              on=True, healthy=True, serviceState="active", heartbeatAge=0)
        self.app.on_apps = None
        self.app.apps_ready = True
        self.app.draw = Mock()
        self.app.request_draw = Mock()  # Shell.request_draw: redraw once, on the next frame, if something changed
        self.app.apps_loaded = Mock()

    def complete(self):
        self.callbacks.get(timeout=3)(0)

    def test_a_dead_service_process_cannot_take_the_app_with_it(self):
        """call() on a stable provider kills the caller when the provider's process dies; the client must be unstable."""
        client = Mock()
        client.call.side_effect = RuntimeError("DeadObjectException")
        resolver = Mock()
        resolver.acquireUnstableContentProviderClient.return_value = client
        self.module.Activity = types.SimpleNamespace(mActivity=Mock(getContentResolver=Mock(return_value=resolver)))
        self.module.Bundle = Mock()
        self.module.Uri = Mock()
        with self.assertRaises(RuntimeError):
            self.app.request("state", None, {})
        resolver.acquireUnstableContentProviderClient.assert_called_once()
        resolver.call.assert_not_called()
        client.close.assert_called_once()

    def test_a_missing_settings_screen_does_not_crash(self):
        fallback = Mock()
        self.module.Activity = types.SimpleNamespace(mActivity=Mock(startActivity=Mock(side_effect=RuntimeError("no activity"))))
        self.assertFalse(self.app.launch(object(), fallback))
        fallback.assert_called_once()

    def test_errors_in_a_callback_are_survived(self):
        handler = self.module.Survive()
        self.assertEqual(handler.handle_exception(ValueError("x")), "pass")

    def test_enable_is_a_health_request(self):
        self.assertIn("enable", self.module.HEALTHLIKE)

    def test_failure_then_success_recovers_and_keeps_cached_lists(self):
        self.app.request = Mock(side_effect=[RuntimeError("provider died"),
                                            (dict(nowEpoch=50, unreachable=False,
                                                  protected=True, connected=True), 12)])
        self.app.call("state")
        self.complete()
        self.assertTrue(self.app.state["unreachable"])
        self.assertFalse(self.app.state["protected"])
        self.app.call("state")
        self.complete()
        self.assertFalse(self.app.state["unreachable"])
        self.assertTrue(self.app.state["protected"])
        self.assertEqual(self.app.state["nowEpoch"], 50)
        self.assertEqual(self.app.state["apps"], ["existing"])
        self.assertEqual(self.app.stamp, 12)

    def test_slow_app_discovery_does_not_delay_changes_or_overwrite_new_state(self):
        started, release = Event(), Event()

        def request(method, arg, extras):
            if method == "apps":
                started.set()
                if not release.wait(3):
                    raise TimeoutError("app discovery was not released")
                return dict(apps=["new"], nowEpoch=45, selected=[], stateObserved=100), 1
            return dict(nowEpoch=46, selected=["new"], stateObserved=200), 2

        self.app.request = request
        try:
            self.app.call("apps")
            self.assertTrue(started.wait(3))
            self.app.call("change", "PROTECT", app="new")
            self.complete()
            self.assertEqual(self.app.state["selected"], ["new"])
        finally:
            release.set()
        self.complete()
        self.assertEqual(self.app.state["apps"], ["new"])
        self.assertEqual(self.app.state["selected"], ["new"])
        self.assertEqual(self.app.state["nowEpoch"], 46)

    def test_failed_app_list_is_retried_after_state_recovers(self):
        self.app.request = Mock(side_effect=[RuntimeError("provider died"),
                                            (dict(nowEpoch=50, unreachable=False), 1),
                                            (dict(apps=["recovered"]), 2)])
        self.app.call("apps")
        self.complete()
        self.assertFalse(self.app.apps_ready)
        self.app.call("state")
        self.complete()
        self.complete()
        self.assertEqual(self.app.state["apps"], ["recovered"])
        self.assertEqual([call.args[0] for call in self.app.request.call_args_list], ["apps", "state", "apps"])

    def test_health_requests_are_not_blocked_by_a_pending_change(self):
        release = Event()

        def request(method, arg, extras):
            if method == "change":
                if not release.wait(3):
                    raise TimeoutError("change was not released")
                return dict(nowEpoch=50), 1
            return dict(healthy=False, serviceState="stalled", healthObserved=20, heartbeatAge=11_000), 2

        self.app.request = request
        try:
            self.app.call("change", "ENABLE", value=1)
            self.app.call("health")
            self.complete()
            self.assertEqual(self.app.state["serviceState"], "stalled")
            self.assertFalse(self.app.state["protected"])
            self.assertTrue(self.app.request_status()["saving"])
        finally:
            release.set()
        self.complete()

    def test_old_response_cannot_replace_new_health_snapshot(self):
        self.app.state["healthObserved"] = 200
        self.app.state["healthy"] = False
        self.app.state["serviceState"] = "error"
        self.app.request = Mock(return_value=(dict(healthObserved=100, healthy=True,
                                                  serviceState="active", nowEpoch=50), 1))
        self.app.call("state")
        self.complete()
        self.assertEqual(self.app.state["serviceState"], "error")
        self.assertEqual(self.app.state["healthObserved"], 200)
        self.assertFalse(self.app.state["protected"])
        self.assertEqual(self.app.state["nowEpoch"], 50)

    def test_failed_change_reports_uncertainty_and_is_not_replayed(self):
        self.app.request = Mock(side_effect=RuntimeError("reply lost"))
        self.app.call("change", "ENABLE", value=1)
        self.complete()
        self.assertIn("Could not confirm", self.app.request_error)
        self.assertEqual(self.app.request.call_count, 1)
        self.assertEqual(list(self.app.request_failures), ["change: RuntimeError"])

    def test_health_reply_keeps_settings_and_accounts_for_delayed_delivery(self):
        values = dict(healthy=True, enabled=True, connected=True, heartbeatAge=0,
                      healthObserved=100, serviceState="active")
        reply = types.SimpleNamespace(getBoolean=lambda key: values.get(key, False),
                                      getLong=lambda key: values.get(key, 0),
                                      getString=lambda key: values.get(key))
        client = types.SimpleNamespace(call=lambda *args: reply, close=lambda: None)
        resolver = types.SimpleNamespace(acquireUnstableContentProviderClient=lambda uri: client)
        self.module.Activity = types.SimpleNamespace(mActivity=types.SimpleNamespace(
            getContentResolver=lambda: resolver))
        self.module.Bundle = object
        self.module.Uri = types.SimpleNamespace(parse=lambda value: value)
        self.module.SystemClock = types.SimpleNamespace(elapsedRealtime=lambda: 11_101)
        state, stamp = self.app.request("health", None, {})
        self.assertNotIn("on", state)
        self.assertNotIn("selected", state)
        self.assertFalse(state["healthy"])
        self.assertEqual(state["serviceState"], "stalled")
        self.assertEqual(state["heartbeatAge"], 11_001)

    def test_diagnostics_copy_is_explicit_and_excludes_request_arguments(self):
        self.app.request = Mock(return_value=(dict(report="NoDoomScroll report\nEVALUATION_FAILED RuntimeException"), 1))
        clipboard = types.ModuleType("kivy.core.clipboard")
        clipboard.Clipboard = types.SimpleNamespace(copy=Mock())
        self.app.call("diagnostics", "private argument")
        self.app.request_failures.append("change: RuntimeError")
        with patch.dict(sys.modules, {"kivy.core.clipboard": clipboard}):
            self.complete()
        report = clipboard.Clipboard.copy.call_args.args[0]
        self.assertIn("change: RuntimeError", report)
        self.assertNotIn("private argument", report)
        self.assertNotIn("existing", report)
        self.assertIn("copied", self.app.diagnostic_message)

    def test_clipboard_failure_does_not_crash_ui(self):
        self.app.request = Mock(return_value=(dict(report="report"), 1))
        clipboard = types.ModuleType("kivy.core.clipboard")
        clipboard.Clipboard = types.SimpleNamespace(copy=Mock(side_effect=RuntimeError("clipboard unavailable")))
        self.app.call("diagnostics")
        with patch.dict(sys.modules, {"kivy.core.clipboard": clipboard}):
            self.complete()
        self.assertIn("Could not copy", self.app.diagnostic_message)


class RetryTest(unittest.TestCase):
    def test_polling_continues_during_setup_and_provider_failure(self):
        source = ast.parse((ROOT / "ui/shell.py").read_text())
        shell = next(item for item in source.body if isinstance(item, ast.ClassDef) and item.name == "Shell")
        tick = next(item for item in shell.body if isinstance(item, ast.FunctionDef) and item.name == "tick")
        namespace = {}
        exec(compile(ast.Module(body=[tick], type_ignores=[]), "tick", "exec"), namespace)
        for step, unreachable in ((2, False), (8, True)):
            with self.subTest(step=step, unreachable=unreachable):
                app = types.SimpleNamespace(step=step, ticks=0, state=dict(nowEpoch=0, unreachable=unreachable),
                                            send=Mock(), poll_health=Mock(), live=[])
                for _ in range(10):
                    namespace["tick"](app, 1)
                self.assertEqual(app.send.call_count, 2)
                app.send.assert_called_with("state")
                self.assertEqual(app.poll_health.call_count, 2)


if __name__ == "__main__":
    unittest.main()
