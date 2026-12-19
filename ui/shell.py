"""Navigation and saved UI preferences. Subclasses provide call()."""
import json
from pathlib import Path

from kivy.animation import Animation
from kivy.app import App
from kivy.core.window import Window
from kivy.uix.boxlayout import BoxLayout

from . import screens
from .theme import THEMES


EMPTY = dict(
    apps=[], browsers=[], windows=[], selected=[], pendingList=[], stats=[],
    baseline="", next="", closes="", trial="", today="1970-01-01", activated="", error="",
    remaining=0, budget=0, reset=0, level=0, nowMinute=0, baselineDay=0,
    protected=False, connected=False, enabled=False, faulted=False, advanced=False, on=False,
    notifications=True, unreachable=False)


class Shell(App):
    def build(self):
        self.path = Path(self.user_data_dir) / "ui.json"
        try:
            saved = json.loads(self.path.read_text())
        except (OSError, ValueError):
            saved = {}
        self.theme, self.step = saved.get("theme", "dark"), saved.get("step", 0)
        self.tab, self.week, self.scroll, self.where, self.query = "Home", False, None, None, ""
        self.shown = 60  # rows of the app list on screen; survives redraws so a toggle does not collapse it
        self.box = BoxLayout()
        self.state = self.call("apps")
        self.draw()
        Window.bind(on_keyboard=self.on_key)
        return self.box

    def on_key(self, window, key, *_):
        """Android Back: step back through setup, or to Home, before leaving the app."""
        if key != 27:
            return False
        if 0 < self.step < 8:
            self.go_step(self.step - 1)
            return True
        if self.step >= 8 and self.tab != "Home":
            self.go_tab("Home")
            return True
        return False

    def draw(self):
        self.t = THEMES[self.theme]
        Window.clearcolor = self.t["bg"]
        where = (self.step, self.tab)
        keep = self.scroll.scroll_y if self.scroll and where == self.where else 1
        root, self.scroll, self.page = screens.render(self)
        moved = self.where is not None and where != self.where
        self.scroll.scroll_y, self.where = keep, where
        self.box.clear_widgets()
        self.box.add_widget(root)
        if moved and self.motion():
            self.page.opacity = 0
            Animation(opacity=1, duration=.18, t="out_quad").start(self.page)

    def motion(self):
        return True

    def maker(self):
        return ""

    def open_battery(self):
        pass

    def ask_notifications(self):
        pass

    def send(self, method, arg=None, **extras):
        self.state = self.call(method, arg, **extras)

    def change(self, kind, **extras):
        self.send("change", kind, **extras)
        self.draw()

    def save(self):
        self.path.write_text(json.dumps({"theme": self.theme, "step": self.step}))
        self.draw()

    def go_step(self, step):
        self.step = step
        self.save()

    def finish(self):
        self.go_step(8)

    def set_theme(self, i):
        self.theme = ("dark", "light")[i]
        self.save()

    def set_week(self, i):
        self.week = bool(i)
        self.draw()

    def go_tab(self, name):
        self.tab = name
        # "state" is cheap. The app list is refreshed when the app resumes (that is when installs happen),
        # and only Stats and Settings (emergency history) need fresh history.
        self.send("stats" if name in ("Stats", "Settings") else "state")
        self.draw()
