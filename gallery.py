"""Screenshots of every screen in both themes with sample data. Development tool."""
import os
import tempfile

os.environ["KIVY_NO_ARGS"] = "1"
from kivy.config import Config

Config.set("graphics", "width", "360")
Config.set("graphics", "height", "760")
from kivy.clock import Clock
from kivy.core.window import Window

from ui import screens
from ui.shell import Shell

NOW = 1_797_500_000
STATE = dict(
    apps=["com.instagram.android\tInstagram\t", "com.google.android.youtube\tYouTube\t",
          "com.android.chrome\tChrome\t"],
    browsers=["com.android.chrome"], selected=["com.instagram.android"],
    windows=["1\t720\t780\t31\t1\t", "2\t1080\t1200\t127\t1\tcom.instagram.android"],
    locks=["1\t1320\t420\t127\t1"], pools=["Social\t5\tcom.instagram.android\t3"],
    gaps=["com.instagram.android\t14400"],
    pendingList=[f"BUDGET\tFri 14:00\t{NOW + 83000}"],
    stats=[f"2026-12-{d:02},com.instagram.android,{m},{v}" for d in range(5, 18)
           for m, v in (("millis", (30 - d) * 90000), ("opens", 6), ("blocked", 3), ("leave", 2),
                         ("requests", d % 3), ("sessions", d % 2))],
    baseline="2026-12-05T10:00:00Z", next="Thu 18:00", nextEpoch=NOW + 8400, trial="", trialEpoch=0, today="2026-12-17",
    nowEpoch=NOW, closesEpoch=0, restrictEnd=0, sessionEnd=0,
    remaining=7, budget=10, reset=240, level=0, nowMinute=940, cooldown=5, cooldownEnd=0,
    activated="2026-12-12", closes="", enabled=True, baselineDay=0, error="", unreachable=False, notifications=True,
    protected=True, connected=True, faulted=False, advanced=False, on=True, stoic=True, lockForever=False,
    lockScheduled=False, nextApp="", closesApp="")
SHOTS = [(i, "Home") for i in range(8)] + [(8, n) for n in ("Home", "Apps", "Schedule", "Stats", "Settings")]


if os.environ.get("EXTRA"):
    SHOTS = [(8, n) for n in ("Home", "Apps", "Editor", "Schedule", "Settings", "Broken", "Observing", "OpenNow",
                              "BigBudget", "Pending", "Restrict", "Locked", "Trial", "Session", "ResetTime")]


class Gallery(Shell):
    user_data_dir = tempfile.mkdtemp()

    def call(self, *_, **__):
        if self.tab == "Broken":
            return dict(STATE, protected=False, connected=False, remaining=0, windows=[], next="",
                        pendingList=[], selected=[])
        if self.tab == "Observing":
            return dict(STATE, on=False, protected=False, activated="", trial="", baselineDay=4,
                        budget=10, baseline="2026-12-14T10:00:00Z")
        if self.tab == "OpenNow":
            return dict(STATE, closes="Thu 18:00", closesEpoch=NOW + 4500, next="", nextEpoch=0)
        if self.tab == "Locked":
            return dict(STATE, restrictEnd=NOW + 5400, next="Thu 18:00", nextEpoch=NOW + 5400)
        if self.tab == "Trial":
            return dict(STATE, trial="Sat 10:00", trialEpoch=NOW + 190000, closes="Thu 18:00", closesEpoch=NOW + 4500)
        if self.tab == "Session":
            return dict(STATE, sessionEnd=NOW + 187)
        if self.tab == "BigBudget":
            return dict(STATE, remaining=1440, budget=1440)
        if self.step == 5:
            return dict(STATE, notifications=False, connected=False)
        return dict(STATE)

    def motion(self):
        return False

    def open_accessibility(self):
        pass

    def on_start(self):
        self.queue = [(th, s, n) for th in ("dark", "light") for s, n in SHOTS]
        os.makedirs("shots", exist_ok=True)
        Clock.schedule_once(self.shoot, 1.5)

    def shoot(self, *_):
        if not self.queue:
            return self.stop()
        self.theme, self.step, self.tab = self.queue.pop(0)
        shot, sheet = self.tab, self.tab == "Editor"
        self.tab = {"Editor": "Schedule", "Pending": "Schedule"}.get(shot, shot)
        if shot in ("Restrict", "ResetTime"):
            self.tab = "Home" if shot == "Restrict" else "Settings"
        if shot in ("Broken", "Observing", "OpenNow", "BigBudget", "Locked", "Trial", "Session"):
            self.tab = shot
            self.state = self.call()
            self.tab = "Home"
        else:
            self.state = self.call()
        self.draw()
        if sheet:
            screens.editor(self, 1)
        if shot == "Restrict":
            screens.restrict_sheet(self)
        if shot == "ResetTime":
            screens.time_sheet(self, "Budget resets at", 240, lambda m: None, "The emergency budget refills at this time every day.")

        def grab(*_):
            Window.screenshot(name=f"shots/{self.theme}_{self.step}_{shot}.png")
            for w in list(Window.children):
                if w is not self.root:
                    w.dismiss(animation=False)
            self.shoot()
        Clock.schedule_once(grab, .5)


Gallery().run()
