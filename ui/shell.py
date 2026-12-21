"""Navigation and saved UI preferences. Subclasses provide call()."""
import json
import time
from pathlib import Path

from kivy.animation import Animation
from kivy.app import App
from kivy.clock import Clock
from kivy.core.window import Window
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.textinput import TextInput

from . import screens
from .theme import THEMES, THEME_NAMES
from . import health


EMPTY = dict(
    apps=[], browsers=[], windows=[], selected=[], pendingList=[], stats=[], appLimits=[], groupsJson="{}",
    locks=[], pools=[], gaps=[],
    baseline="", next="", closes="", trial="", today="1970-01-01", activated="", error="", nextApp="", closesApp="",
    remaining=0, budget=0, reset=0, level=0, nowMinute=0, baselineDay=0, cooldown=5,
    nowEpoch=0, closesEpoch=0, nextEpoch=0, restrictEnd=0, sessionEnd=0, trialEpoch=0, cooldownEnd=0,
    protected=False, connected=False, enabled=False, faulted=False, advanced=False, on=False,
    notifications=True, stoic=True, unreachable=False, healthy=False, serviceState="starting",
    heartbeatAge=-1, healthObserved=-1, stateObserved=0, reminders=True, theme="dark", lockForever=False, lockScheduled=False)

# Deadlines the Home screen counts down to. When one passes, the service is asked what happens next.
DEADLINES = ("closesEpoch", "nextEpoch", "restrictEnd", "sessionEnd", "trialEpoch", "cooldownEnd")
# Change on every reply without changing anything on screen (the screen counts time itself).
VOLATILE = ("nowEpoch", "nowMinute", "stateObserved", "healthObserved", "heartbeatAge")


class Shell(App):
    def build(self):
        self.path = Path(self.user_data_dir) / "ui.json"
        try:
            saved = json.loads(self.path.read_text())
        except (OSError, ValueError):
            saved = {}
        self.theme, self.step = saved.get("theme", "dark"), saved.get("step", 0)
        if self.theme not in THEMES:
            self.theme = "dark"
        self.tab, self.week, self.scroll, self.where, self.query = "Home", False, None, None, ""
        self.shown = 30  # rows of the app list on screen; survives redraws so a toggle does not collapse it
        self.pinned = self.footer = self.refresh = self.on_apps = None
        self.live, self.apps_ready, self.ticks = [], False, 0
        self.history_ready = False
        self.box = BoxLayout()
        self.drawn_signature = None
        self.draw_later = Clock.create_trigger(lambda _dt: self.draw())
        Window.softinput_mode = "resize"  # the keyboard shrinks the screen, so a pinned search box stays visible
        self.stamp = time.monotonic()
        self.state = self.call("state")  # quick. The slow app list loads after the first screen is up.
        self.stamp = time.monotonic()
        self.draw()
        self.load_apps()
        if self.step >= 8:
            self.send("stats")
        Window.bind(on_keyboard=self.on_key)
        Clock.schedule_interval(self.tick, 1)
        return self.box

    def on_key(self, window, key, *_):
        """Android Back: step back through setup, or to Home, before leaving the app."""
        if key != 27:
            return False
        for root in Window.children:
            for widget in root.walk():
                if isinstance(widget, TextInput) and widget.focus:
                    widget.focus = False
                    return True
        if 0 < self.step < 8:
            self.go_step(self.step - 1)
            return True
        if self.step >= 8 and self.tab != "Home":
            self.go_tab("Home")
            return True
        return False

    def draw(self, force=False):
        where = (self.step, self.tab)
        if not force and where == self.where and getattr(self, "drawn_theme", None) == self.theme:
            focused = [widget for root in Window.children for widget in root.walk()
                       if isinstance(widget, TextInput) and widget.focus]
            if focused:
                self.redraw_pending = True
                for widget in focused:
                    widget.bind(focus=self.input_blurred)
                return
        self.redraw_pending = False
        self.drawn_theme = self.theme
        self.t = THEMES[self.theme]
        Window.clearcolor = self.t["bg"]
        where = (self.step, self.tab)
        keep = self.scroll.scroll_y if self.scroll and where == self.where else 1
        self.live, self.refresh, self.on_apps = [], None, None
        root, self.scroll, self.page = screens.render(self)
        moved = self.where is not None and where != self.where
        self.scroll.scroll_y, self.where = keep, where
        self.box.clear_widgets()
        self.box.add_widget(root)
        self.drawn_signature = self.signature()
        if moved and self.motion():
            self.page.opacity = 0
            Animation(opacity=1, duration=.18, t="out_quad").start(self.page)

    def signature(self):
        """Everything the screen is built from, except values that tick without changing what is shown.
        Large cached lists are compared by identity/length so hashing hundreds of stat rows on every
        health reply cannot stall the UI thread."""
        big = ("apps", "browsers", "stats", "gaps")
        return (tuple(sorted((key, (len(value), id(value)) if key in big and isinstance(value, list)
                             else tuple(value) if isinstance(value, list) else value)
                             for key, value in self.state.items() if key not in VOLATILE)),
                self.theme, self.apps_ready, self.history_ready,
                getattr(self, "request_error", ""), getattr(self, "diagnostic_message", ""))

    def request_draw(self):
        """Redraw on the next frame, once however many replies arrive, and only if something shown has changed.
        Nothing is built while the app is in the background; the first reply after coming back catches up."""
        if getattr(self, "paused", False) or self.signature() == self.drawn_signature:
            return
        self.draw_later()

    def input_blurred(self, widget, focused):
        widget.unbind(focus=self.input_blurred)
        if not focused and getattr(self, "redraw_pending", False):
            Clock.schedule_once(lambda _dt: self.draw())

    def on_pause(self):
        self.paused = True
        return True

    def on_resume(self):
        self.paused = False
        self.poll_health()
        self.send("state")

    # live countdowns -------------------------------------------------------

    def now_epoch(self):
        """The service's trusted time, carried forward by this phone's stopwatch since it was read."""
        return self.state["nowEpoch"] + int(time.monotonic() - self.stamp)

    def watch(self, label, fn):
        """Keep `label` showing fn(), refreshed every second without redrawing the screen."""
        label.text = fn()
        self.live.append((label, fn))

    def tick(self, _dt):
        if getattr(self, "paused", False):
            return
        self.ticks += 1
        if self.ticks % 5 == 0:
            self.poll_health()
        for label, fn in self.live:
            text = fn()
            if label.text != text:
                label.text = text
        if self.step < 8 or self.state.get("unreachable") or not self.state["nowEpoch"]:
            if self.ticks % 5 == 0:
                self.send("state")
            return
        now = self.now_epoch()
        passed = any(0 < self.state[k] <= now for k in DEADLINES)
        if passed or self.ticks % 30 == 0:  # something just changed, or a periodic check against the service
            before = tuple(self.state[k] for k in DEADLINES + ("protected", "remaining"))
            self.send("state")
            if before != tuple(self.state[k] for k in DEADLINES + ("protected", "remaining")):
                self.draw()
            return
    # services supplied by the platform layer -------------------------------

    def motion(self):
        return True

    def maker(self):
        return ""

    def poll_health(self):
        pass

    def health_age(self):
        return 0

    def current_protection(self):
        return health.protected(self.state, self.health_age(), self.now_epoch())

    def request_status(self):
        return dict(pending=0, saving=False, slow=False)

    def feedback_text(self):
        pending = self.request_status()
        if pending["slow"]:
            return "The service is taking longer than expected. Pending changes may still complete; wait before retrying."
        if pending["saving"]:
            return "Saving changes... Waiting for confirmation."
        if getattr(self, "request_error", ""):
            return self.request_error
        if self.state.get("unreachable"):
            return "Connecting to the protection service. Retrying automatically..."
        if not self.apps_ready and pending["pending"]:
            return "Loading your apps..."
        return getattr(self, "diagnostic_message", "")

    def retry_connection(self):
        self.request_error = ""
        self.poll_health()
        self.send("state")

    def copy_diagnostics(self):
        self.diagnostic_message = "Diagnostics are available in the Android app."
        self.draw()

    def open_battery(self):
        pass

    def open_app_info(self):
        pass

    def ask_notifications(self):
        pass

    def open_notifications(self):
        pass

    def load_apps(self):
        """Fetch installed apps. The platform layer does this off the UI thread."""
        self.apps_loaded(self.call("apps"))

    def apps_loaded(self, state):
        self.apps_ready = True
        self.history_ready = True
        for key in ("apps", "browsers", "stats"):
            self.state[key] = state[key]
        if self.on_apps:
            self.on_apps()

    def send(self, method, arg=None, **extras):
        self.state = self.call(method, arg, **extras)
        self.stamp = time.monotonic()

    def change(self, kind, redraw=True, **extras):
        before = self.state["pendingList"]
        self.send("change", kind, **extras)
        if redraw or self.state.get("error") or self.state["pendingList"] != before:
            self.draw()
        elif self.refresh:
            self.refresh()

    def restrict(self, minutes):
        self.send("restrict", value=minutes)
        self.draw()

    def save(self):
        self.path.write_text(json.dumps({"theme": self.theme, "step": self.step}))
        self.draw()

    def go_step(self, step):
        self.step = step
        self.save()

    def finish(self):
        self.go_step(8)

    def set_stoic(self, on):
        """Block-screen quotes: Stoic quotes when on, a plain \u201cWhy are you here?\u201d when off. Not a protection setting, so no delay."""
        self.send("stoic", value=int(on))

    def set_theme(self, i):
        self.theme = THEME_NAMES[i]
        self.send("theme", self.theme)
        self.save()

    def set_reminders(self, on):
        self.send("reminders", value=int(on))
        self.draw()

    def save_group(self, name, members, original=None):
        self.send("groups", json.dumps(dict(name=name, members=None if members is None else sorted(members),
                                            original=original)))
        self.draw()

    def protect_group(self, name, on):
        self.send("groupProtect", name, value=int(on))
        self.draw()

    def set_week(self, i):
        self.week = bool(i)
        self.draw()

    def go_tab(self, name):
        self.tab = name
        # "state" is cheap. The app list is refreshed when the app resumes (that is when installs happen),
        # and only Stats and Settings (emergency history) need fresh history.
        self.send("stats" if name in ("Stats", "Settings") else "state")
        self.draw()
