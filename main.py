import time
from collections import deque
from queue import Full

from android.permissions import Permission, request_permissions
from jnius import autoclass
from kivy.base import ExceptionHandler, ExceptionManager
from kivy.clock import Clock
from kivy.logger import Logger

from ui.shell import EMPTY, Shell
from ui.requests import RequestQueue
from ui import health

Activity = autoclass("org.kivy.android.PythonActivity")
Bundle = autoclass("android.os.Bundle")
Uri = autoclass("android.net.Uri")
Intent = autoclass("android.content.Intent")
AndroidSettings = autoclass("android.provider.Settings")
SystemClock = autoclass("android.os.SystemClock")

AUTHORITY = "content://org.nodoomscroll.enforcement"
HEALTHLIKE = ("health", "enable")  # replies that carry service health only, no settings


class Survive(ExceptionHandler):
    """An error in one screen or callback must not close the whole app. It is logged and the app carries on."""

    def handle_exception(self, exception):
        Logger.exception("NoDoomScroll: error survived: %r", exception)
        return ExceptionManager.PASS


ExceptionManager.add_handler(Survive())

LISTS = ("apps", "browsers", "windows", "selected", "pendingList", "stats", "appLimits",
         "locks", "pools", "gaps")
SLOW = ("apps", "browsers", "stats", "gaps")  # only sent when asked for; the last copy is kept in between
STRINGS = ("baseline", "next", "closes", "trial", "today", "activated", "error", "groupsJson", "theme",
           "nextApp", "closesApp")
LONGS = ("nowEpoch", "closesEpoch", "nextEpoch", "restrictEnd", "sessionEnd", "trialEpoch", "cooldownEnd", "stateObserved")
NUMBERS = ("remaining", "budget", "reset", "level", "nowMinute", "baselineDay", "cooldown")
FLAGS = ("protected", "connected", "enabled", "faulted", "advanced", "on", "notifications", "stoic",
         "reminders", "lockForever", "lockScheduled")
HEALTH_FLAGS = ("healthy", "enabled", "connected")
HEALTH_LONGS = ("heartbeatAge", "healthObserved")


class NoDoomScrollApp(Shell):
    def call(self, method, arg=None, **extras):
        if not hasattr(self, "requests"):
            dispatch = lambda callback: Clock.schedule_once(lambda _dt: callback())
            self.requests = RequestQueue(dispatch)
            self.health_requests = RequestQueue(dispatch)
            self.app_requests = RequestQueue(dispatch)
            self.request_failures = deque(maxlen=16)
        key = method if method in ("state", "health", "enable", "apps", "stats", "diagnostics") else None
        if method == "diagnostics" and not hasattr(self, "diagnostic_requests"):
            self.diagnostic_requests = RequestQueue(lambda callback: Clock.schedule_once(lambda _dt: callback()))
        queue = (self.health_requests if method in HEALTHLIKE else self.app_requests if method == "apps" else self.diagnostic_requests
                 if method == "diagnostics" else self.requests)
        try:
            queue.submit(key, lambda: self.request(method, arg, extras),
                         lambda result, error: self.received(method, arg, result, error), label=method)
        except Full:
            self.request_error = "Too many pending requests. Wait for the current changes to finish, then try again."
        return dict(getattr(self, "state", None) or dict(EMPTY, unreachable=True))

    def request(self, method, arg, extras):
        data = Bundle()
        for key, value in extras.items():
            (data.putString if isinstance(value, str) else data.putInt)(key, value)
        # An unstable client: if the :enforcement process dies, this raises an error here instead of
        # Android killing this (UI) process along with it, which is what a plain call() does.
        client = Activity.mActivity.getContentResolver().acquireUnstableContentProviderClient(Uri.parse(AUTHORITY))
        if client is None:
            raise RuntimeError("service process unavailable")
        try:
            out = client.call(method, arg, data)
        finally:
            client.close()
        if out is None:
            raise RuntimeError("no reply")
        state = {key: out.getBoolean(key) for key in HEALTH_FLAGS}
        state.update({key: int(out.getLong(key)) for key in HEALTH_LONGS})
        state["serviceState"] = out.getString("serviceState") or "starting"
        if state["heartbeatAge"] >= 0:
            state["heartbeatAge"] += max(0, int(SystemClock.elapsedRealtime()) - state["healthObserved"])
        if state["healthy"] and state["heartbeatAge"] > health.STALE_SECONDS * 1000:
            state.update(healthy=False, serviceState="stalled")
        if method == "diagnostics":
            state["report"] = out.getString("report") or ""
        elif method not in HEALTHLIKE:
            state.update(self.decode_state(out))
        state["unreachable"] = False
        return state, time.monotonic()

    def decode_state(self, out):
        state = {k: out.getString(k) or "" for k in STRINGS}
        state.update({k: out.getInt(k) for k in NUMBERS})
        state.update({k: int(out.getLong(k)) for k in LONGS})
        state.update({k: out.getBoolean(k) for k in FLAGS})
        for key in LISTS:
            values = out.getStringArrayList(key)
            if values is not None:
                state[key] = [values.get(i) for i in range(values.size())]
            elif key not in SLOW:
                state[key] = []
        return state

    def received(self, method, arg, result, error):
        health_keys = HEALTH_FLAGS + ("serviceState", "unreachable", "protected")
        previous_health = tuple(self.state.get(key) for key in health_keys)
        if error is not None:
            self.request_failures.append(f"{method}: {type(error).__name__}")
            if method in ("health", "state"):
                self.state.update(unreachable=True, protected=False)
            if method == "enable":
                pass
            elif method not in ("state", "health", "apps", "stats", "diagnostics"):
                self.request_error = "Could not confirm this change. Refresh to check whether it was saved before trying again."
            elif method == "apps":
                self.request_error = "Could not load apps. The app list will retry automatically."
            elif method == "diagnostics":
                self.diagnostic_message = "Could not prepare the report. Try again in a moment."
            if method == "apps":
                self.apps_ready = False
        else:
            state, received_at = result
            if "healthObserved" in state:
                if state["healthObserved"] < self.state.get("healthObserved", -1):
                    for key in HEALTH_FLAGS + HEALTH_LONGS + ("serviceState", "unreachable"):
                        state.pop(key, None)
                else:
                    self.health_stamp = received_at
            if state.get("stateObserved", 0) < self.state.get("stateObserved", 0):
                retained = set(SLOW + HEALTH_FLAGS + HEALTH_LONGS + ("serviceState", "unreachable", "report"))
                state = {key: value for key, value in state.items() if key in retained}
            if "nowEpoch" in state:
                self.stamp = received_at
            self.state.update(state)
            if method in ("stats", "apps"):
                self.history_ready = True
            if self.state.get("theme") in ("dark", "light", "forest", "ocean", "amoled"):
                self.theme = self.state["theme"]
            if method not in ("state", "health", "enable", "diagnostics"):
                self.request_error = ""
            self.state["protected"] = self.current_protection()
            if method == "diagnostics":
                report = state.get("report", "")
                report += "\nUI requests: " + str(self.requests.status())
                report += "\nRecent UI failures (operation and error type only):\n" + "\n".join(self.request_failures)
                try:
                    from kivy.core.clipboard import Clipboard
                    Clipboard.copy(report)
                    self.diagnostic_message = "Diagnostic report copied. Share it only with someone you choose."
                except Exception:
                    self.diagnostic_message = "Could not copy the report. Try again."
            if method == "apps":
                self.apps_loaded(self.state)
                if self.on_apps:
                    return
            elif method == "state" and not self.apps_ready:
                self.load_apps()
            if self.on_apps and method == "change" and arg in ("PROTECT", "UNPROTECT") and not self.state.get("error"):
                self.on_apps()
                return
        if method in HEALTHLIKE and previous_health == tuple(
                self.state.get(key) for key in health_keys):
            return
        self.request_draw()

    def send(self, method, arg=None, **extras):
        self.call(method, arg, **extras)

    def poll_health(self):
        was_protected = self.state.get("protected", False)
        self.state["protected"] = self.current_protection()
        if was_protected != self.state["protected"]:
            self.request_draw()
        self.call("health")

    def health_age(self):
        return time.monotonic() - getattr(self, "health_stamp", time.monotonic())

    def current_protection(self):
        age = max(0, time.monotonic() - getattr(self, "stamp", time.monotonic()))
        now = self.state.get("nowEpoch", 0) + int(age)
        return health.protected(self.state, self.health_age(), now)

    def request_status(self):
        if not hasattr(self, "requests"):
            return dict(pending=0, saving=False, slow=False)
        return self.requests.status()

    def copy_diagnostics(self):
        self.diagnostic_message = "Preparing diagnostic report..."
        self.call("diagnostics")
        self.draw()

    def motion(self):
        """Looking up the Settings class by reflection is slow, so it is read once a minute, not on every redraw."""
        now = time.monotonic()
        if now - getattr(self, "motion_read", -1e9) >= 60:
            try:
                Global = autoclass("android.provider.Settings$Global")
                resolver = Activity.mActivity.getContentResolver()
                self.motion_on = Global.getFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1.0) > 0
            except Exception:
                self.motion_on = True
            self.motion_read = now
        return self.motion_on

    def maker(self):
        if not hasattr(self, "_maker"):
            try:
                self._maker = autoclass("android.os.Build").MANUFACTURER.lower()
            except Exception:
                self._maker = ""
        return self._maker

    def launch(self, intent, fallback=None):
        """Settings screens differ between phones. A missing one must not crash the app."""
        try:
            Activity.mActivity.startActivity(intent)
            return True
        except Exception as failure:
            Logger.warning("NoDoomScroll: could not open settings: %r", failure)
            if fallback is not None:
                fallback()
            return False

    def open_battery(self):
        self.launch(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), self.open_app_info)

    def open_app_info(self):  # battery and "Pause app activity if unused" are both reached from here
        intent = Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS)
        intent.setData(Uri.fromParts("package", Activity.mActivity.getPackageName(), None))
        self.launch(intent)

    def open_accessibility(self):
        """Opens the list with NoDoomScroll highlighted where the phone supports it (one tap, then the switch)."""
        intent = Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)
        try:
            name = autoclass("android.content.ComponentName")(
                Activity.mActivity.getPackageName(), "org.nodoomscroll.BlockerService").flattenToString()
            args = Bundle()
            args.putString(":settings:fragment_args_key", name)
            intent.putExtra(":settings:fragment_args_key", name)
            intent.putExtra(":settings:show_fragment_args", args)
        except Exception:
            pass
        self.launch(intent)

    def open_notifications(self):
        intent = Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS)
        intent.putExtra("android.provider.extra.APP_PACKAGE", Activity.mActivity.getPackageName())
        self.launch(intent, self.open_app_info)

    def try_enable(self):
        """Switches the service on by itself when the phone allows it (see README, Auto-enable)."""
        self.call("enable")

    def ask_notifications(self):  # from setup, with a reason shown, not at first launch
        request_permissions([Permission.POST_NOTIFICATIONS], lambda *_: (self.send("state"), self.draw()))

    def load_apps(self):
        self.apps_requested_at = time.monotonic()
        self.call("apps")

    def on_start(self):
        self.try_enable()

    def on_resume(self):
        self.try_enable()
        super().on_resume()
        if time.monotonic() - getattr(self, "apps_requested_at", 0) >= 60:
            self.load_apps()

    def retry_connection(self):
        """Refresh asks the service process to bring a crashed service back when the phone allows it."""
        self.request_error = ""
        self.try_enable()
        self.poll_health()
        self.send("state")


if __name__ == "__main__":
    NoDoomScrollApp().run()
