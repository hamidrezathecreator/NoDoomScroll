"""Styled building blocks. Every widget takes its colours from a theme dict."""
from kivy.graphics import Color, Line, RoundedRectangle
from kivy.metrics import dp
from kivy.uix.behaviors import ButtonBehavior
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.label import Label
from kivy.uix.textinput import TextInput
from kivy.uix.widget import Widget

from . import theme as T


def text(t, value, size="body", color="text", bold=False, align="left", **kw):
    label = Label(text=value, font_size=T.SIZE[size], color=t[color], halign=align, valign="middle",
                  font_name=T.BOLD if bold else T.REGULAR, size_hint_y=None, **kw)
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


class Ring(Widget):
    def __init__(self, t, left, total, **kw):
        super().__init__(size_hint_y=None, height=dp(180), **kw)
        self.t, self.fraction = t, left / total if total else 0
        # The number alone is big; the unit is small, so "1440" still fits inside the ring at 1.3x text.
        self.label = text(t, f"{left}", "display", bold=True, align="center")
        self.caption = text(t, f"min left of {total}" if total else "No emergency minutes", "caption", "muted",
                            align="center")
        self.add_widget(self.label)
        self.add_widget(self.caption)
        self.bind(pos=self.draw, size=self.draw)
        self.label.bind(height=self.draw)
        self.caption.bind(height=self.draw)

    def draw(self, *_):
        cx, cy = self.center
        self.canvas.before.clear()
        with self.canvas.before:
            Color(*self.t["raised"])
            Line(circle=(cx, cy, dp(82)), width=dp(7))
            if self.fraction:
                Color(*self.t["accent"])
                Line(circle=(cx, cy, dp(82), 0, 360 * self.fraction), width=dp(7))
        for label in (self.label, self.caption):
            label.width = dp(130)
        gap = dp(2)
        block = self.label.height + gap + self.caption.height  # centred as one unit, whatever the text size
        self.label.center_x = self.caption.center_x = cx
        self.label.top = cy + block / 2
        self.caption.top = self.label.y - gap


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
