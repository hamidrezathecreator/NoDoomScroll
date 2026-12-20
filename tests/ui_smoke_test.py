"""Render setup and app screens with real Kivy widgets (use xvfb-run on Linux)."""
import os
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

os.environ["KIVY_NO_ARGS"] = "1"
os.environ["KIVY_NO_CONSOLELOG"] = "1"
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from kivy.config import Config

Config.set("graphics", "width", "360")
Config.set("graphics", "height", "760")
from kivy.base import EventLoop
from kivy.clock import Clock
from kivy.core.window import Window
from kivy.uix.floatlayout import FloatLayout
from ui.shell import EMPTY, Shell
from ui import screens
from ui.theme import THEME_NAMES
from ui import components


class Preview(Shell):
    def call(self, *args, **kwargs):
        return dict(EMPTY, apps=["example.app\tExample app\t"], selected=["example.app"],
                    windows=["1\t600\t660\t127\t1\t"], locks=["1\t1320\t420\t127\t1"],
                    pools=["Social\t5\texample.app\t3"], nowEpoch=1_797_500_000, today="2026-12-17",
                    budget=10, remaining=10, enabled=True, connected=True, healthy=True,
                    serviceState="active", on=True, protected=True, heartbeatAge=0)

    def motion(self):
        return False

    def open_accessibility(self):
        pass


def labels(widget):
    found = [widget.text] if hasattr(widget, "text") else []
    for child in widget.children:
        found.extend(labels(child))
    return found


def descendants(widget):
    yield widget
    for child in widget.children:
        yield from descendants(child)


class ScreensTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.data = tempfile.TemporaryDirectory(prefix="nodoomscroll-ui-")
        Preview.user_data_dir = cls.data.name
        cls.app = Preview()
        EventLoop.ensure_window()
        cls.root = cls.app.build()
        cls.root.size = (360, 760)
        Window.add_widget(cls.root)

    @classmethod
    def tearDownClass(cls):
        Clock.unschedule(cls.app.tick)
        Window.remove_widget(cls.root)
        cls.data.cleanup()

    def setUp(self):
        self.app.state = self.app.call("state")
        self.app.request_error = ""
        self.app.diagnostic_message = ""
        self.app.request_status = lambda: dict(pending=0, saving=False, slow=False)

    def draw(self, step, tab="Home"):
        self.app.step, self.app.tab = step, tab
        self.app.draw()
        Clock.tick()
        self.root.do_layout()
        self.assertGreater(self.app.page.height, 0)

    def test_every_setup_and_app_screen_in_both_themes(self):
        for theme in THEME_NAMES:
            self.app.theme = theme
            for step in range(8):
                with self.subTest(theme=theme, step=step):
                    self.draw(step)
            for tab in screens.SCREENS:
                with self.subTest(theme=theme, tab=tab):
                    self.draw(8, tab)

    def test_daily_limits_groups_and_theme_controls(self):
        self.app.state.update(appLimits=["example.app\t15\t120000"], groupsJson='{"Social":["example.app"]}')
        self.draw(8, "Apps")
        self.assertIn("Manage app groups", labels(self.app.page))
        self.assertIn("Daily limit: 15 min · 2 min left", labels(self.app.page))
        self.draw(8, "Settings")
        text = labels(self.app.page)
        for theme in THEME_NAMES:
            self.assertIn(theme.title(), text)
        self.assertIn("Session-ending reminders", text)
        self.assertIn("Home-screen status widget", text)
        self.assertIn("Budget pools", text)
        self.assertIn("Cooldown after an emergency session", text)
        self.draw(8, "Schedule")
        schedule_text = labels(self.app.page)
        self.assertIn("Focus lock schedule", schedule_text)
        self.assertIn("Applies to: All protected apps", schedule_text)
        self.draw(8, "Home")
        self.assertIn("Budget pools", labels(self.app.page))

    def test_feature_sheets_open_in_every_theme(self):
        for theme in THEME_NAMES:
            self.app.theme = theme
            self.draw(8, "Apps")
            for create in (lambda: screens.limit_sheet(self.app, "example.app"),
                           lambda: screens.groups_sheet(self.app), lambda: screens.group_editor(self.app),
                           lambda: screens.scope_sheet(self.app, (), lambda picked: None),
                           lambda: screens.editor(self.app, 1, lock=True),
                           lambda: screens.pools_sheet(self.app), lambda: screens.pool_editor(self.app)):
                with self.subTest(theme=theme, create=create):
                    view = create()
                    Clock.tick()
                    self.assertGreater(view.height, 0)
                    view.dismiss(animation=False)

    def test_schedule_editor_saves_scope_and_lock(self):
        self.draw(8, "Schedule")
        with patch.object(self.app, "change") as change:
            view = screens.editor(self.app, 3, scope=("example.app",))
            save = next(widget for widget in descendants(view) if isinstance(widget, components.Tap)
                        and "Save window" in labels(widget))
            save.dispatch("on_release")
            change.assert_called_once_with("WINDOW", value=3, start=1080, end=1140, days=31, enabled=1,
                                           apps="example.app")
        with patch.object(self.app, "change") as change:
            view = screens.editor(self.app, 2, 1320, 420, 127, 1, lock=True)
            save = next(widget for widget in descendants(view) if isinstance(widget, components.Tap)
                        and "Save focus lock" in labels(widget))
            save.dispatch("on_release")
            change.assert_called_once_with("LOCK", value=2, start=1320, end=420, days=127, enabled=1)

    def test_feature_controls_send_native_changes(self):
        self.draw(8, "Settings")
        with patch.object(self.app, "send") as send:
            for index, theme in enumerate(THEME_NAMES):
                self.app.set_theme(index)
                send.assert_called_with("theme", theme)
                self.assertEqual(json.loads(self.app.path.read_text())["theme"], theme)
            self.app.set_reminders(False)
            send.assert_called_with("reminders", value=0)
            self.app.save_group("Social", {"example.app"})
            self.assertEqual(send.call_args.args[0], "groups")
            self.assertEqual(json.loads(send.call_args.args[1]),
                             dict(name="Social", members=["example.app"], original=None))
            self.app.protect_group("Social", False)
            send.assert_called_with("groupProtect", "Social", value=0)
            self.app.change("POOL", app="Social", value=5, apps="example.app")
            send.assert_called_with("change", "POOL", app="Social", value=5, apps="example.app")
            self.app.change("COOLDOWN", value=10)
            send.assert_called_with("change", "COOLDOWN", value=10)

    def test_limit_and_group_editors_save_selected_values(self):
        self.draw(8, "Apps")
        with patch.object(self.app, "change") as change:
            view = screens.limit_sheet(self.app, "example.app")
            save = next(widget for widget in descendants(view) if isinstance(widget, components.Tap)
                        and "Save daily limit" in labels(widget))
            save.dispatch("on_release")
            change.assert_called_once_with("APP_LIMIT", app="example.app", value=30)
        with patch.object(self.app, "save_group") as save_group:
            view = screens.group_editor(self.app)
            widgets = list(descendants(view))
            field = next(widget for widget in widgets if getattr(widget, "hint_text", None) == "Group name")
            field.text = "Social"
            toggle = next(widget for widget in widgets if isinstance(widget, components.Toggle))
            toggle.on_release()
            save = next(widget for widget in widgets if isinstance(widget, components.Tap) and "Save group" in labels(widget))
            save.dispatch("on_release")
            save_group.assert_called_once_with("Social", {"example.app"}, None)

    def test_recovery_and_diagnostic_controls_are_visible(self):
        self.draw(8, "Settings")
        text = labels(self.app.page)
        self.assertIn("Copy diagnostic report", text)
        self.assertIn("Refresh connection", text)
        self.assertIn("Accessibility settings", text)

    def test_failed_and_stale_checks_never_show_protected(self):
        for service_state in ("starting", "error", "stalled", "disconnected"):
            with self.subTest(state=service_state):
                self.app.state.update(healthy=False, serviceState=service_state)
                if service_state == "disconnected":
                    self.app.state["connected"] = False
                self.draw(8)
                text = "\n".join(labels(self.app.page))
                self.assertIn("Not protected", text)
                self.assertNotIn("Blocking is active.", text)

    def test_app_list_update_preserves_search_widget_and_confirmed_selection(self):
        self.draw(8, "Apps")
        pinned = self.app.pinned
        self.app.state["selected"] = []
        self.app.on_apps()
        self.assertIs(self.app.pinned, pinned)
        self.assertTrue(self.app.on_apps)

    def test_focused_search_survives_background_redraws(self):
        self.draw(8, "Apps")
        search = self.app.pinned.children[0]
        search.input.focus = True
        search.input.text = "exam"
        try:
            for _ in range(3):
                self.app.draw()
                self.assertIs(self.app.pinned.children[0], search)
                self.assertTrue(search.input.focus)
            self.assertTrue(self.app.redraw_pending)
            search.input.focus = False
            Clock.tick()
            self.assertFalse(self.app.redraw_pending)
            self.assertEqual(self.app.pinned.children[0].input.text, "exam")
        finally:
            search.input.focus = False

    def test_phone_interruption_keeps_app_alive_and_resumes_polling(self):
        with patch.object(self.app, "poll_health") as health, patch.object(self.app, "send") as send:
            self.assertTrue(self.app.on_pause())
            self.app.tick(1)
            health.assert_not_called()
            send.assert_not_called()
            self.app.on_resume()
            self.assertFalse(self.app.paused)
            health.assert_called_once()
            send.assert_called_once_with("state")

    def test_home_has_time_axis_and_streak(self):
        self.app.state.update(activated="2026-12-10", stats=[])
        self.app.history_ready = True
        self.draw(8, "Home")
        content = labels(self.app.page)
        for hour in ("00:00", "06:00", "12:00", "18:00", "24:00"):
            self.assertIn(hour, content)
        self.assertIn("Emergency-free streak", content)
        self.assertFalse(hasattr(components, "Medal"))  # numbers and a bar only: no medal, stars or other art
        timeline = next(widget for widget in descendants(self.app.page) if isinstance(widget, screens.Lanes))
        timeline.draw()
        for label in timeline.ticks:
            self.assertIn(label.canvas, timeline.canvas.children)

    def test_streak_is_last_on_home_and_stats_and_ring_is_not(self):
        self.app.state.update(activated="2026-12-10", stats=["2026-12-16,example.app,millis,60000"])
        self.app.history_ready = True
        for tab in ("Home", "Stats"):
            self.draw(8, tab)
            cards = [w for w in self.app.page.children[::-1] if isinstance(w, components.Card)]
            self.assertIn("Emergency-free streak", labels(cards[-1]), tab)
        self.draw(8, "Home")
        children = self.app.page.children[::-1]
        ring = next(i for i, w in enumerate(children) if isinstance(w, components.Ring))
        streak = max(i for i, w in enumerate(children) if "Emergency-free streak" in labels(w))
        self.assertLess(ring, 4)  # near the top, under the clock and the status card
        self.assertEqual(streak, len(children) - 1)

    def test_ring_stays_centred_when_its_row_moves_or_resizes(self):
        ring = components.Ring(self.app.t, 7, 10)
        holder = FloatLayout()  # a row that does not move it for us, so only the ring's own bindings count
        holder.add_widget(ring)
        Window.add_widget(holder)
        self.addCleanup(Window.remove_widget, holder)

        def bounds(line):  # Kivy cannot read a circle back, so measure the points it produced
            xs, ys = line.points[0::2], line.points[1::2]
            return (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2, (max(xs) - min(xs)) / 2
        for size in ((328, 180), (260, 180), (640, 300)):
            ring.size_hint = (None, None)
            ring.pos, ring.size = (13, 77), size
            for _ in range(3):
                EventLoop.idle()
            cx, cy, radius = bounds(ring.track)
            self.assertAlmostEqual(cx, 13 + size[0] / 2, delta=1)
            self.assertAlmostEqual(cy, 77 + size[1] / 2, delta=1)
            self.assertLessEqual(2 * radius, min(size))  # never wider than the row, so never off screen
            self.assertAlmostEqual(bounds(ring.arc)[0], cx, delta=ring.STROKE)
            inner = ring.children[0]
            self.assertAlmostEqual(inner.center_x, cx, delta=1)
            self.assertAlmostEqual(inner.center_y, cy, delta=1)

    def test_replies_redraw_once_and_only_when_something_shown_changed(self):
        self.draw(8, "Home")
        drawn = []
        with patch.object(self.app, "draw", side_effect=lambda *a, **k: drawn.append(1)):
            self.app.state["nowEpoch"] += 5  # time alone ticks without changing the screen
            self.app.state["heartbeatAge"] = 123
            self.app.request_draw()
            EventLoop.idle()
            self.assertEqual(drawn, [])
            self.app.state["remaining"] -= 1  # a real change; three replies in one frame still draw once
            for _ in range(3):
                self.app.request_draw()
            EventLoop.idle()
            self.assertEqual(len(drawn), 1)
            self.app.paused = True  # in the background nothing is built
            self.app.state["remaining"] -= 1
            self.app.request_draw()
            EventLoop.idle()
            self.assertEqual(len(drawn), 1)
            self.app.paused = False

    def test_empty_feedback_does_not_reserve_header_space(self):
        self.draw(8, "Home")
        feedback = self.root.children[0].children[-1]
        self.assertEqual(feedback.text, "")
        self.assertEqual(feedback.height, 0)

    def test_loading_uses_bundled_brand(self):
        self.app.state["apps"] = []
        self.app.apps_ready = False
        try:
            self.draw(8, "Apps")
            loader = next(widget for widget in descendants(self.app.page) if isinstance(widget, components.BrandLoader))
            self.assertTrue(Path(loader.mark.source).is_file())
            self.assertEqual(Path(loader.mark.source).name, "icon.png")
        finally:
            self.app.apps_ready = True

    def test_saving_slow_and_failed_requests_have_feedback(self):
        for status, expected in ((dict(pending=1, saving=True, slow=False), "Saving changes"),
                                 (dict(pending=1, saving=True, slow=True), "Pending changes may still complete")):
            with self.subTest(status=status):
                self.app.request_status = lambda status=status: status
                self.draw(8)
                self.assertIn(expected, "\n".join(labels(self.root)))
        self.app.request_status = lambda: dict(pending=0, saving=False, slow=False)
        self.app.request_error = "Could not confirm this change."
        self.draw(8)
        self.assertIn(self.app.request_error, labels(self.root))


if __name__ == "__main__":
    unittest.main(testRunner=unittest.TextTestRunner(stream=sys.__stderr__))
