"""Styled building blocks. Every widget takes its colours from a theme dict."""
from pathlib import Path

from kivy.clock import Clock
from kivy.graphics import Color, Line, RoundedRectangle
from kivy.metrics import dp
from kivy.uix.anchorlayout import AnchorLayout
from kivy.uix.behaviors import ButtonBehavior
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.label import Label
from kivy.uix.image import Image
from kivy.uix.textinput import TextInput
from kivy.uix.widget import Widget

from . import theme as T
from .compare import milestone


def text(t, value, size="body", color="text", bold=False, align="left", **kw):
    label = Label(text=value, font_size=T.SIZE[size], color=t[color], halign=align, valign="middle",
                  font_name=T.BOLD if bold else T.REGULAR, size_hint_y=None, height=0, **kw)
    label.bind(width=lambda w, v: setattr(w, "text_size", (v, None)),
               texture_size=lambda w, v: setattr(w, "height", v[1]))
    return label


def paint(widget, color, radius):
    with widget.canvas.before:
        Color(*color)
        shape = RoundedRectangle(radius=[dp(radius)])
    widget.bind(pos=lambda w, v: setattr(shape, "pos", v), size=lambda w, v: setattr(shape, "size", v))


class Card(BoxLayout):
    def __init__(self, t, color="surface", **kw):
        super().__init__(orientation="vertical", padding=dp(16), spacing=dp(8), size_hint_y=None, **kw)
        self.bind(minimum_height=self.setter("height"))
        paint(self, t[color], T.CARD_RADIUS)


class BrandLoader(BoxLayout):
    def __init__(self, t, animated=True, title="Getting your apps ready", detail="Just a moment", **kw):
        super().__init__(orientation="vertical", size_hint_y=None, height=dp(148), spacing=dp(8), **kw)
        self.t, self.angle, self.animated, self.event = t, 0, animated, None
        self.mark = Image(source=str(Path(__file__).resolve().parent.parent / "icons/icon.png"),
                          size_hint=(None, None), size=(dp(88), dp(88)), pos_hint={"center_x": .5})
        self.add_widget(self.mark)
        self.add_widget(text(t, title, "section", bold=True, align="center"))
        self.add_widget(text(t, detail, "caption", "muted", align="center"))
        self.mark.bind(pos=self.draw, size=self.draw)

    def on_parent(self, _widget, parent):
        if self.event:
            self.event.cancel()
            self.event = None
        if parent is not None and self.animated:
            self.event = Clock.schedule_interval(self.advance, 1 / 30)

    def advance(self, dt):
        if self.get_root_window() is None:
            self.event = None
            return False
        self.angle = (self.angle + dt * 180) % 360
        self.draw()

    def draw(self, *_):
        self.mark.canvas.after.clear()
        with self.mark.canvas.after:
            Color(*self.t["raised"])
            Line(circle=(*self.mark.center, dp(43)), width=dp(2))
            Color(*self.t["accent"])
            Line(circle=(*self.mark.center, dp(43), self.angle, self.angle + 90), width=dp(2), cap="round")


def streak_card(t, days, best):
    """A big day count and a bar to the next milestone. Text and colour only, no artwork, and no upper limit."""
    card = Card(t)
    card.add_widget(text(t, "Emergency-free streak", "caption", "muted"))
    card.add_widget(text(t, f"{days} day{'s' if days != 1 else ''}", "display", "accent", True))
    _, high = milestone(days)
    track = BoxLayout(size_hint_y=None, height=dp(10))
    paint(track, t["raised"], 5)
    fraction = days / high
    if fraction > 0:
        fill = Widget(size_hint_x=fraction)
        paint(fill, t["accent"], 5)
        track.add_widget(fill)
    if fraction < 1:
        track.add_widget(Widget(size_hint_x=1 - fraction))
    card.add_widget(track)
    to_go = high - days
    card.add_widget(text(t, f"{to_go} more day{'s' if to_go != 1 else ''} to reach {high}" if days else
                         "Your next quiet day starts a streak.", "caption", "muted"))
    if days and days >= best and days > 1:
        card.add_widget(text(t, "Your longest streak yet.", "caption", "accent", True))
    else:
        card.add_widget(text(t, f"Best: {best} day{'s' if best != 1 else ''}", "caption", "muted"))
    return card


class Tap(ButtonBehavior, BoxLayout):
    pass


def button(t, value, kind="primary", on_press=None):
    b = Tap(size_hint_y=None, height=dp(52))
    fill = {"primary": "accent", "secondary": "raised"}.get(kind)
    if fill:
        paint(b, t[fill], T.BUTTON_RADIUS)
    label = text(t, value, color={"primary": "on_accent", "text": "accent"}.get(kind, "text"),
                 bold=True, align="center", pos_hint={"center_y": .5})
    b.add_widget(label)
    if on_press:
        b.bind(on_release=lambda *_: on_press())
    return b


def status_card(t, protected, fix=None, detail="Accessibility service is off."):
    card = Card(t)
    color = "success" if protected else "error"
    card.add_widget(text(t, "● Protected" if protected else "▲ Not protected", "title", color, True))
    card.add_widget(text(t, "Blocking is active." if protected else detail,
                         color="muted"))
    if fix:
        card.add_widget(button(t, "Fix", on_press=fix))
    return card


class Ring(AnchorLayout):
    """Emergency budget ring. The ring is drawn from this widget's own position and size, and its text is
    centred by the layout, so it stays in the middle of the row wherever the row ends up."""
    STROKE, RADIUS = dp(7), dp(82)

    def __init__(self, t, left, total, **kw):
        super().__init__(anchor_x="center", anchor_y="center", size_hint_y=None, height=dp(180), **kw)
        self.t, self.fraction = t, max(0.0, min(1.0, left / total)) if total else 0
        with self.canvas.before:
            Color(*t["raised"])
            self.track = Line(circle=(0, 0, 1), width=self.STROKE)
            self.arc_color = Color(*t["accent"][:3], 1 if self.fraction else 0)
            self.arc = Line(circle=(0, 0, 1, 0, 0), width=self.STROKE)
        # The number alone is big; the unit is small, so "1440" still fits inside the ring at 1.3x text.
        self.label = text(t, f"{left}", "display", bold=True, align="center")
        self.caption = text(t, f"min left of {total}" if total else "No emergency minutes", "caption", "muted",
                            align="center")
        inner = BoxLayout(orientation="vertical", size_hint=(None, None), width=dp(130), spacing=dp(2))
        inner.bind(minimum_height=inner.setter("height"))
        inner.add_widget(self.label)
        inner.add_widget(self.caption)
        self.add_widget(inner)
        self.later = Clock.create_trigger(self.draw)  # safety net: once more after the next layout pass
        self.bind(pos=self.draw, size=self.draw, parent=lambda *_: self.later())

    def draw(self, *_):
        cx, cy = self.center
        radius = max(dp(20), min(self.RADIUS, (min(self.width, self.height) - self.STROKE) / 2))
        self.track.circle = (cx, cy, radius)
        self.arc.circle = (cx, cy, radius, 0, 360 * self.fraction)
        self.arc_color.a = 1 if self.fraction else 0


class Toggle(ButtonBehavior, Widget):
    def __init__(self, t, on, changed=None, **kw):
        super().__init__(size_hint=(None, None), size=(dp(52), dp(48)), **kw)
        self.t, self.on, self.changed = t, on, changed
        self.bind(pos=self.draw, size=self.draw)

    def on_release(self):
        self.on = not self.on
        self.draw()
        if self.changed:
            self.changed(self.on)

    def draw(self, *_):
        self.canvas.clear()
        with self.canvas:
            Color(*self.t["accent" if self.on else "raised"])
            RoundedRectangle(pos=(self.x, self.y + dp(9)), size=(dp(52), dp(30)), radius=[dp(15)])
            Color(*self.t["on_accent" if self.on else "muted"])
            x = self.x + (dp(25) if self.on else dp(3))
            RoundedRectangle(pos=(x, self.y + dp(12)), size=(dp(24), dp(24)), radius=[dp(12)])


def app_row(t, name, package, on):
    row = BoxLayout(size_hint_y=None, height=dp(72), spacing=dp(12))
    names = BoxLayout(orientation="vertical")
    names.add_widget(text(t, name))
    names.add_widget(text(t, package, "caption", "muted"))
    row.add_widget(names)
    row.add_widget(Toggle(t, on, pos_hint={"center_y": .5}))
    return row


def schedule_card(t, times, days):
    card = Card(t)
    card.add_widget(text(t, times, "title", bold=True))
    chips = BoxLayout(size_hint_y=None, height=dp(32), spacing=dp(4))
    for i, letter in enumerate("MTWTFSS"):
        on = i in days
        chip = BoxLayout()
        paint(chip, t["accent" if on else "raised"], 16)
        chip.add_widget(text(t, letter, "caption", "on_accent" if on else "muted", on,
                             "center", pos_hint={"center_y": .5}))
        chips.add_widget(chip)
    card.add_widget(chips)
    return card


class Bars(Widget):
    """Bar chart and, with 24 values, the day timeline."""
    def __init__(self, t, values, **kw):
        super().__init__(size_hint_y=None, height=dp(72), **kw)
        self.t, self.values = t, values
        self.bind(pos=self.draw, size=self.draw)

    def draw(self, *_):
        top, step = max(self.values) or 1, self.width / len(self.values)
        self.canvas.clear()
        with self.canvas:
            for i, v in enumerate(self.values):
                Color(*self.t["accent" if v else "raised"])
                RoundedRectangle(pos=(self.x + i * step, self.y), radius=[dp(3)],
                                 size=(step - dp(3), max(dp(6), self.height * v / top)))


def banner(t, value):
    card = Card(t, "raised")
    card.add_widget(text(t, "Pending change", "caption", "warning", True))
    card.add_widget(text(t, value))
    card.add_widget(button(t, "Cancel change", "text"))
    return card


def state_card(t, title, detail, color="text"):
    """Empty, loading and error states."""
    card = Card(t)
    card.add_widget(text(t, title, "section", color, True))
    card.add_widget(text(t, detail, color="muted"))
    return card


def bottom_sheet(t):
    sheet = Card(t)
    sheet.add_widget(text(t, "Emergency access", "section", bold=True))
    for minutes in (1, 2, 5):
        sheet.add_widget(button(t, f"{minutes} min", "secondary" if minutes < 5 else "primary"))
    return sheet


def span(seconds):
    """4000 -> '1h 06m 40s'. Used for every countdown, so they all read the same."""
    seconds = max(0, int(seconds))
    d, h, m, x = seconds // 86400, seconds % 86400 // 3600, seconds % 3600 // 60, seconds % 60
    if d:
        return f"{d}d {h}h {m:02d}m"
    if h:
        return f"{h}h {m:02d}m {x:02d}s"
    if m:
        return f"{m}m {x:02d}s"
    return f"{x}s"


def stack(spacing=8):
    box = BoxLayout(orientation="vertical", spacing=dp(spacing), size_hint_y=None)
    box.bind(minimum_height=box.setter("height"))
    return box


class Glass(Widget):
    """Magnifying glass, drawn so it needs no icon font."""
    def __init__(self, color, **kw):
        super().__init__(size_hint=(None, None), size=(dp(24), dp(24)), pos_hint={"center_y": .5}, **kw)
        self.color = color
        self.bind(pos=self.draw, size=self.draw)

    def draw(self, *_):
        self.canvas.clear()
        x, y = self.x, self.y
        with self.canvas:
            Color(*self.color)
            Line(circle=(x + dp(10), y + dp(14), dp(7)), width=dp(1.6))
            Line(points=[x + dp(15), y + dp(9), x + dp(21), y + dp(3)], width=dp(1.8), cap="round")


class SearchBox(BoxLayout):
    """Outlined search field with an icon and a clear button. Calls on_text(query) as the person types."""
    def __init__(self, t, text, on_text, hint="Search apps", **kw):
        super().__init__(size_hint_y=None, height=dp(52), spacing=dp(8), padding=(dp(14), 0, dp(4), 0), **kw)
        self.t = t
        paint(self, t["surface"], 14)
        self.add_widget(Glass(t["muted"]))
        self.input = TextInput(text=text, hint_text=hint, multiline=False, write_tab=False,
                               background_color=(0, 0, 0, 0), background_normal="", background_active="",
                               foreground_color=t["text"], hint_text_color=t["muted"], cursor_color=t["accent"],
                               font_name=T.REGULAR, font_size="16sp", padding=(0, dp(15), 0, dp(15)),
                               input_type="text")
        self.input.bind(text=lambda w, v: (self.clear.setter("opacity")(self.clear, 1 if v else 0), on_text(v)),
                        focus=lambda *_: self.outline())
        self.add_widget(self.input)
        self.clear = Tap(size_hint=(None, 1), width=dp(44), opacity=1 if text else 0)
        self.clear.add_widget(text_label(t, "×"))
        self.clear.bind(on_release=lambda *_: setattr(self.input, "text", ""))
        self.add_widget(self.clear)
        self.bind(pos=self.outline, size=self.outline)

    def outline(self, *_):
        self.canvas.after.clear()
        with self.canvas.after:
            Color(*self.t["accent" if self.input.focus else "raised"])
            Line(rounded_rectangle=(self.x, self.y, self.width, self.height, dp(14)), width=dp(1.4))


def text_label(t, value):
    return text(t, value, "title", "muted", align="center", pos_hint={"center_y": .5})
