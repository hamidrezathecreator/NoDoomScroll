"""Scrolling wheel pickers, like the alarm on a phone: drag, flick, or tap a neighbouring row."""
import time

from kivy.animation import Animation
from kivy.graphics import Color, Line, RoundedRectangle
from kivy.metrics import dp, sp
from kivy.properties import NumericProperty
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.label import Label
from kivy.uix.widget import Widget

from . import components as c
from . import theme as T

ROW, SHOWN = dp(46), 5


class Wheel(Widget):
    """One column of values. `index` is the one in the middle band. Loops by default (hours, minutes).

    Only label text changes while it moves, never font size, so no text is re-rendered per frame."""
    place = NumericProperty(0.0)  # fractional index under the middle band

    def __init__(self, t, values, index=0, loop=True, on_change=None, tone=None, **kw):
        super().__init__(size_hint=(1, None), height=ROW * SHOWN, **kw)
        self.t, self.values, self.loop, self.on_change = t, list(values), loop, on_change
        self.tone = t[tone] if tone else None  # theme colour that marks this wheel (e.g. start vs end)
        self.place = float(index)
        self.shown = index
        self._anim, self._down = None, None
        with self.canvas.before:
            Color(*t["surface"])  # the sheets are "raised", so the band must differ from that
            self.band = RoundedRectangle(radius=[dp(12)])
            if self.tone:
                Color(*self.tone)
                self.outline = Line(width=dp(2))
        self.labels = []
        for _ in range(SHOWN + 2):
            label = Label(font_size=sp(24), font_name=T.BOLD, halign="center", valign="middle",
                          size_hint=(None, None), color=t["text"])
            self.labels.append(label)
            self.add_widget(label)
        self.bind(pos=self.layout, size=self.layout, place=self.layout)
        self.layout()

    @property
    def index(self):
        return self._wrap(round(self.place))

    def _wrap(self, i):
        n = len(self.values)
        return i % n if self.loop else max(0, min(n - 1, i))

    def jump(self, index, animate=True):
        """Move to `index`, the short way round on a looping wheel."""
        n = len(self.values)
        here = round(self.place)
        target = here + ((index - here + n // 2) % n - n // 2) if self.loop else index
        self.settle(target, .3 if animate else 0)

    def layout(self, *_):
        self.band.pos = (self.x, self.center_y - ROW / 2)
        self.band.size = (self.width, ROW)
        if self.tone:
            self.outline.rounded_rectangle = (self.x, self.center_y - ROW / 2, self.width, ROW, dp(12))
        base = round(self.place)
        for slot, label in enumerate(self.labels):
            i = base + slot - SHOWN // 2 - 1
            d = i - self.place
            fade = max(0.0, 1 - abs(d) / 2.2)
            label.size = (self.width, ROW)
            label.text_size = label.size
            label.center_x = self.center_x
            label.center_y = self.center_y - d * ROW
            real = i % len(self.values) if self.loop else i
            ok = 0 <= real < len(self.values)
            text = self.values[real] if ok else ""
            if label.text != text:
                label.text = text
            near = min(1.0, abs(d))
            base_color = (self.tone or self.t["text"]) if near < .5 else self.t["muted"]
            label.color = (*base_color[:3], (fade ** .8) if ok else 0)

    def settle(self, target, duration=.35):
        if not self.loop:
            target = max(0, min(len(self.values) - 1, target))
        if self._anim:
            self._anim.cancel(self)
        if duration:
            self._anim = Animation(place=float(target), duration=duration, t="out_cubic")
            self._anim.bind(on_complete=lambda *_: self.report())
            self._anim.start(self)
        else:
            self.place = float(target)
            self.report()

    def report(self):
        now = self.index
        if now != self.shown:
            self.shown = now
            if self.on_change:
                self.on_change(now)

    # touch ------------------------------------------------------------

    def on_touch_down(self, touch):
        if not self.collide_point(*touch.pos):
            return False
        if touch.button in ("scrollup", "scrolldown"):  # mouse wheel on a desktop
            self.settle(round(self.place) + (1 if touch.button == "scrolldown" else -1), .15)
            return True
        touch.grab(self)
        if self._anim:
            self._anim.cancel(self)
        self._down = dict(y0=touch.y, t0=time.monotonic(), last=(touch.y, time.monotonic()), v=0.0, moved=False)
        return True

    def on_touch_move(self, touch):
        if touch.grab_current is not self or not self._down:
            return False
        d, now = self._down, time.monotonic()
        dy = touch.y - d["last"][0]
        if abs(touch.y - d["y0"]) > dp(8):
            d["moved"] = True
        if d["moved"]:
            self.place = self.place + dy / ROW  # content follows the finger: dragging up moves later values up
            if not self.loop:
                self.place = max(-.4, min(len(self.values) - .6, self.place))
            dt = max(now - d["last"][1], 1e-3)
            d["v"] = .6 * d["v"] + .4 * (dy / ROW / dt)  # rows per second, smoothed
            self.report()
        d["last"] = (touch.y, now)
        return True

    def on_touch_up(self, touch):
        if touch.grab_current is not self:
            return False
        touch.ungrab(self)
        d, self._down = self._down, None
        if not d:
            return True
        if not d["moved"]:  # a tap: bring that row to the middle
            self.settle(round(self.place) + round((self.center_y - touch.y) / ROW))
            return True
        v = d["v"] if time.monotonic() - d["last"][1] < .08 else 0
        self.settle(round(self.place + max(-14, min(14, v)) * .25), .45 if abs(v) > 2 else .25)
        return True


def two_digits(n):
    return [f"{i:02d}" for i in range(n)]


class TimeWheels(BoxLayout):
    """Hours : minutes as two wheels. `minutes` is minutes since midnight (a time) or a length."""
    def __init__(self, t, minutes, hours=24, step=1, on_change=None, tone=None, **kw):
        super().__init__(spacing=dp(2), size_hint_y=None, height=ROW * SHOWN, **kw)
        self.step, self.on_change = step, on_change
        loop = hours >= 24
        self.hour = Wheel(t, two_digits(hours), minutes // 60, loop, lambda _: self.changed(), tone)
        self.minute = Wheel(t, two_digits(60)[::step], minutes % 60 // step, True, lambda _: self.changed(), tone)
        colon = c.text(t, ":", "title", bold=True, align="center", size_hint_x=None, width=dp(12),
                       pos_hint={"center_y": .5})
        for w in (self.hour, colon, self.minute):
            self.add_widget(w)

    @property
    def minutes(self):
        return self.hour.index * 60 + self.minute.index * self.step

    def set(self, minutes):
        self.hour.jump(minutes // 60 % len(self.hour.values))
        self.minute.jump(minutes % 60 // self.step)

    def changed(self):
        if self.on_change:
            self.on_change(self.minutes)
