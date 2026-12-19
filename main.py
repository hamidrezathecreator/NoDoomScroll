import threading

from android.permissions import Permission, request_permissions
from jnius import autoclass
from kivy.clock import Clock

from ui.shell import EMPTY, Shell

Activity = autoclass("org.kivy.android.PythonActivity")
Bundle = autoclass("android.os.Bundle")
Uri = autoclass("android.net.Uri")
Intent = autoclass("android.content.Intent")
AndroidSettings = autoclass("android.provider.Settings")

LISTS = ("apps", "browsers", "windows", "selected", "pendingList", "stats")
SLOW = ("apps", "browsers", "stats")  # only sent when asked for; the last copy is kept in between
STRINGS = ("baseline", "next", "closes", "trial", "today", "activated", "error")
LONGS = ("nowEpoch", "closesEpoch", "nextEpoch", "restrictEnd", "sessionEnd", "trialEpoch")
NUMBERS = ("remaining", "budget", "reset", "level", "nowMinute", "baselineDay")
FLAGS = ("protected", "connected", "enabled", "faulted", "advanced", "on", "notifications", "stoic")


class NoDoomScrollApp(Shell):
    def call(self, method, arg=None, **extras):
        data = Bundle()
        for key, value in extras.items():
            (data.putString if isinstance(value, str) else data.putInt)(key, value)
        before = getattr(self, "state", None) or dict(EMPTY)
        try:
            out = Activity.mActivity.getContentResolver().call(
                Uri.parse("content://org.nodoomscroll.enforcement"), method, arg, data)
            if out is None:
                raise RuntimeError("no reply")
        except Exception:  # the enforcement process may be starting or restarting
            return dict(before, unreachable=True, protected=False, connected=False)
        state = {k: out.getString(k) or "" for k in STRINGS}
        state.update({k: out.getInt(k) for k in NUMBERS})
        state.update({k: int(out.getLong(k)) for k in LONGS})
        state.update({k: out.getBoolean(k) for k in FLAGS})
        for key in LISTS:
            values = out.getStringArrayList(key)
            if values is not None:
                state[key] = [values.get(i) for i in range(values.size())]
            else:
                state[key] = before.get(key, []) if key in SLOW else []
        state["unreachable"] = False
        return state

    def motion(self):
        Global = autoclass("android.provider.Settings$Global")
        resolver = Activity.mActivity.getContentResolver()
        return Global.getFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1.0) > 0

    def maker(self):
        return autoclass("android.os.Build").MANUFACTURER.lower()

    def open_battery(self):
        Activity.mActivity.startActivity(
            Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

    def open_accessibility(self):
        Activity.mActivity.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))

    def ask_notifications(self):  # from setup, with a reason shown, not at first launch
        request_permissions([Permission.POST_NOTIFICATIONS], lambda *_: (self.send("state"), self.draw()))

    def load_apps(self):
        """Listing every installed app takes a while on a phone with many of them, so it runs off the UI thread."""
        if getattr(self, "loading", False):
            return
        self.loading = True

        def work():
            state = self.call("apps")
            Clock.schedule_once(lambda _dt: self.loaded(state))

        threading.Thread(target=work, daemon=True).start()

    def loaded(self, state):
        self.loading = False
        self.apps_loaded(state)

    def on_resume(self):
        self.send("state")
        self.draw()
        self.load_apps()  # installs and uninstalls happen while the app is away


if __name__ == "__main__":
    NoDoomScrollApp().run()
