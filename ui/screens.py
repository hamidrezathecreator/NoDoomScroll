"""All screens. `app` supplies state (a dict), send(), theme dict and navigation."""
from datetime import date, timedelta
import json

from kivy.graphics import Color, Line, RoundedRectangle
from kivy.metrics import dp
from kivy.uix.boxlayout import BoxLayout
from kivy.clock import Clock
from kivy.core.window import Window
from kivy.uix.image import Image
from kivy.uix.modalview import ModalView
from kivy.uix.scrollview import ScrollView
from kivy.uix.widget import Widget
from kivy.uix.textinput import TextInput

from . import components as c
from . import theme as T
from .compare import history, weeks
from .wheel import ROW, SHOWN, TimeWheels
from . import health

DAYS = "Mon Tue Wed Thu Fri Sat Sun".split()
START, END = "success", "accent"  # theme colours that tell the two window times apart
WAITS = ("10 s", "2 min", "5 min")
LIMITS = ("You can get around blocking by disabling the service, force stopping or uninstalling the app, "
          "clearing its data, using safe mode, another device or a website. Some phones stop background "
          "services. Offline, a clock moved forward around a reboot cannot be reliably detected.")
DISCLOSURE = ("NoDoomScroll uses an Accessibility service to see which apps are on screen and to cover "
              "the ones you block. Android lets such a service read window content. This app reads only "
              "the app’s package name. It keeps usage counts for protected apps and common substitutes (video, social, browsers) on this phone and sends nothing anywhere.")
RESTRICTED = ("Switch greyed out? Open App info for NoDoomScroll, tap the menu, choose "
              "Allow restricted settings, then try again.")


def hexcolor(rgba):
    return "".join(f"{round(x * 255):02x}" for x in rgba[:3])


def hhmm(m):
    return f"{m // 60:02}:{m % 60:02}"


def windows(s):
    return [tuple(map(int, w.split(","))) for w in s["windows"]]


def apps(s):
    return {p: (n, i) for p, n, i in (a.split("\t") for a in s["apps"])}


def row(*widgets, height=52):
    box = BoxLayout(size_hint_y=None, height=dp(height), spacing=dp(8))
    for w in widgets:
        box.add_widget(w)
    return box


def chips(app, names, current, pick):
    return row(*(c.button(app.t, n, "primary" if i == current else "secondary", lambda i=i: pick(i))
                 for i, n in enumerate(names)))


def stepper(app, title, value, shown, step, low, high, save):
    card = c.Card(app.t)
    card.add_widget(c.text(app.t, title, color="muted"))
    less, more = (c.button(app.t, sign, "secondary", press) for sign, press in (
        ("−", lambda: save(max(low, value - step))), ("+", lambda: save(min(high, value + step)))))
    less.size_hint_x = more.size_hint_x = .6  # leaves the value room at large text
    card.add_widget(row(less,
                        c.text(app.t, shown, "title", bold=True, align="center", pos_hint={"center_y": .5}),
                        more))
    return card


class Lanes(Widget):
    """Access time on a midnight-to-midnight track, one lane per weekday, with a now mark."""
    def __init__(self, t, wins, days, now=None, **kw):
        super().__init__(size_hint_y=None, height=dp(20 * len(days)), **kw)
        self.t, self.wins, self.days, self.now = t, wins, days, now
        self.bind(pos=self.draw, size=self.draw)

    def draw(self, *_):
        self.canvas.clear()
        with self.canvas:
            for lane, day in enumerate(self.days):
                y = self.top - dp(20) * (lane + 1) + dp(4)
                Color(*self.t["raised"])
                RoundedRectangle(pos=(self.x, y), size=(self.width, dp(12)), radius=[dp(6)])
                Color(*self.t["accent"])
                for _, start, end, mask, on in self.wins:
                    spans = [(day, start, end if end > start else 1440)]
                    if end < start:
                        spans.append(((day - 1) % 7, 0, end))
                    for owner, a, b in spans:
                        if on and mask & 1 << owner and b > a:
                            RoundedRectangle(pos=(self.x + self.width * a / 1440, y),
                                             size=(self.width * (b - a) / 1440, dp(12)), radius=[dp(3)])
                if self.now is not None:
                    Color(*self.t["text"])
                    x = self.x + self.width * self.now / 1440
                    Line(points=[x, y - dp(3), x, y + dp(15)], width=dp(1))


def pending(app, page):
    for line in app.state["pendingList"]:
        key, at, *rest = line.split("\t")
        kind, _, what = key.partition(":")
        name = apps(app.state).get(what, (what,))[0]
        label = {"app": f"Unprotect {name}", "window": "Window change", "ENABLE": "Turn protection off",
                 "BUDGET": "Raise budget", "RESET": "Change reset time", "WAIT": "Shorter wait",
                 "limit": f"Raise or remove daily limit for {name}"}[kind]
        card = c.Card(app.t, "raised")
        note = c.text(app.t, "", color="warning")
        card.add_widget(c.text(app.t, f"{label} takes effect {at}", color="warning"))
        card.add_widget(note)
        if rest:
            app.watch(note, lambda end=int(rest[0]): f"In {c.span(end - app.now_epoch())}")
        card.add_widget(c.button(app.t, "Cancel change", "text", lambda k=key: app.send("cancel", k)))
        page.add_widget(card)


def until(app, key, prefix):
    """A function giving 'Closes in 1h 06m 40s', for app.watch."""
    return lambda: f"{prefix} {c.span(app.state[key] - app.now_epoch())}".strip()


def home(app, page):
    s, t = app.state, app.t
    detail = health.status_detail(s, app.health_age(), app.now_epoch())
    ok = app.current_protection()
    if ok or s["faulted"] or s["advanced"] or s.get("unreachable"):
        fix = None  # nothing a button here could repair
    elif health.healthy(s, app.health_age()):
        fix = lambda: app.change("ENABLE", value=1)
    else:
        fix = app.open_accessibility
    day = s["baselineDay"]
    watching = (s["baseline"].startswith("2") and not s["activated"] and not s["on"]
                and health.healthy(s, app.health_age()) and not s["faulted"] and not ok)
    if watching:
        done = day > 7
        card = c.Card(t)
        card.add_widget(c.text(t, "Baseline complete" if done else f"● Observing, day {day} of 7", "title",
                               "success" if done else "warning", True))
        card.add_widget(c.text(t, "You have a week of data to compare with. Nothing is blocked until you start."
                               if done else "Nothing is blocked yet. NoDoomScroll is recording how much you use "
                               "the apps you chose.", color="muted"))
        card.add_widget(c.text(t, "Starting protection begins your one 3-day trial.", "caption", "muted"))
        card.add_widget(c.button(t, "Start protection now", on_press=lambda: app.change("ENABLE", value=1)))
        page.add_widget(card)
    else:
        page.add_widget(c.status_card(t, ok, fix, detail))
    if s["trialEpoch"]:
        card = c.Card(t)
        card.add_widget(c.text(t, "Trial", "section", "warning", True))
        left = c.text(t, "", "title", bold=True)
        card.add_widget(left)
        app.watch(left, until(app, "trialEpoch", "Strict rules in"))
        card.add_widget(c.text(t, f"Until then, loosening changes apply at once. Strict from {s['trial']}.",
                               "caption", "muted"))
        page.add_widget(card)
    page.add_widget(c.Ring(t, s["remaining"], s["budget"]))

    card = c.Card(t)
    big = c.text(t, "", "timer", bold=True)
    if s["restrictEnd"]:
        card.add_widget(c.text(t, "Focus lock, unlocks in", color="warning", bold=True))
        card.add_widget(big)
        app.watch(big, until(app, "restrictEnd", ""))
        card.add_widget(c.text(t, "Protected apps are blocked, whatever your windows say.", "caption", "muted"))
    elif s["closes"]:
        card.add_widget(c.text(t, "Open now, closes in", color="success", bold=True))
        card.add_widget(big)
        app.watch(big, until(app, "closesEpoch", ""))
        card.add_widget(c.text(t, f"At {s['closes']}", "caption", "muted"))
    else:
        card.add_widget(c.text(t, "Next window opens in", color="muted"))
        if s["nextEpoch"]:
            card.add_widget(big)
            app.watch(big, until(app, "nextEpoch", ""))
            card.add_widget(c.text(t, f"At {s['next']}", "caption", "muted"))
        else:
            card.add_widget(c.text(t, "None set", "section", bold=True))
    card.add_widget(Lanes(t, windows(s), [date.fromisoformat(s["today"]).weekday()], s["nowMinute"]))
    card.add_widget(c.text(t, f"Today, midnight to midnight. Apps protected: {len(s['selected'])}.",
                           "caption", "muted"))
    page.add_widget(card)

    if s["sessionEnd"]:
        card = c.Card(t, "raised")
        card.add_widget(c.text(t, "Emergency access running", color="warning", bold=True))
        left = c.text(t, "", "title", bold=True)
        card.add_widget(left)
        app.watch(left, until(app, "sessionEnd", ""))
        card.add_widget(c.text(t, "left, then the app is blocked again.", "caption", "muted"))
        page.add_widget(card)

    if s["selected"]:
        page.add_widget(c.button(t, "Extend focus lock" if s["restrictEnd"] else "Restrict me now",
                                 on_press=lambda: restrict_sheet(app)))
    else:
        page.add_widget(c.text(t, "Protect at least one app to use Restrict me now.", "caption", "muted"))
    pending(app, page)


def app_list(app, page):
    """Search sits above the scrolling list, so it is always in reach and the keyboard cannot hide it."""
    s, t = app.state, app.t
    known, chosen, browsers = apps(s), set(s["selected"]), set(s["browsers"])
    listing = c.stack(0)
    pending_fill = []

    def fill(*_):
        listing.clear_widgets()
        app.query = search.input.text
        q = app.query.strip().lower()
        if not known and not app.apps_ready:
            listing.add_widget(c.text(t, "Loading your apps…", color="muted"))
            return
        found = sorted((p for p in known if q in known[p][0].lower() or (q and q in p)),
                       key=lambda p: (p not in chosen, known[p][0].lower()))
        limits = app_limits(app.state)
        for p in found[:app.shown]:
            name, icon = known[p]
            line = c.app_row(t, name, p + (" · browser" if p in browsers else ""), p in chosen)
            line.children[0].changed = lambda on, p=p: toggle(p, on)
            if icon:
                line.add_widget(Image(source=icon, size_hint_x=None, width=dp(36)), index=len(line.children))
            listing.add_widget(line)
            if p in chosen or p in limits:
                cap = limits.get(p)
                detail = "Daily limit: none" if cap is None else f"Daily limit: {cap[0]} min · {max(0, (cap[1] + 59999) // 60000)} min left"
                listing.add_widget(c.button(t, detail, "secondary", lambda p=p: limit_sheet(app, p)))
        if len(found) > app.shown:
            listing.add_widget(c.button(t, f"Show more ({len(found) - app.shown} left)", "text",
                                        lambda: (setattr(app, "shown", app.shown + 30), fill())))
        if not found:
            listing.add_widget(c.text(t, "No apps match.", color="muted"))

    def toggle(p, on):
        (chosen.add if on else chosen.discard)(p)
        app.change("PROTECT" if on else "UNPROTECT", redraw=False, app=p)

    def typed(_value):  # wait for a pause in typing, so each keystroke does not rebuild the list
        for event in pending_fill:
            event.cancel()
        pending_fill[:] = [Clock.schedule_once(lambda dt: (setattr(app, "shown", 30), fill()), .15)]

    search = c.SearchBox(t, app.query, typed)
    app.pinned = c.stack(0)
    app.pinned.padding = (dp(16), dp(12), dp(16), dp(4))
    app.pinned.add_widget(search)
    app.on_apps = lambda: refresh_known()

    def refresh_known():
        known.clear()
        known.update(apps(app.state))
        chosen.clear()
        chosen.update(app.state["selected"])
        browsers.clear()
        browsers.update(app.state["browsers"])
        fill()

    page.add_widget(c.text(t, "Blocking an app does not block its website. Protect your browsers too.",
                           "caption", "muted"))
    page.add_widget(c.button(t, "Manage app groups", "secondary", lambda: groups_sheet(app)))
    fill()
    page.add_widget(listing)


def app_limits(state):
    return {parts[0]: (int(parts[1]), int(parts[2])) for line in state.get("appLimits", [])
            for parts in [line.split("\t")]}


def limit_sheet(app, package):
    t = app.t
    cap = app_limits(app.state).get(package)
    value = dict(minutes=cap[0] if cap else 30)
    view, panel = sheet(app, 550)
    panel.add_widget(c.text(t, apps(app.state).get(package, (package,))[0], "section", bold=True))
    lower = scrolling(panel)
    lower.add_widget(c.text(t, "Daily app limit counts visible use during windows and emergency access. "
                            "The app must be protected. Zero blocks all access. It resets with your daily budget.",
                            color="muted"))
    controls = c.stack()

    def update(minutes):
        value["minutes"] = minutes
        controls.clear_widgets()
        controls.add_widget(stepper(app, "Daily app limit", minutes, f"{minutes} min", 5, 0, 1440, update))
        controls.add_widget(row(c.button(t, "-1 min", "secondary", lambda: update(max(0, value["minutes"] - 1))),
                                c.button(t, "+1 min", "secondary", lambda: update(min(1440, value["minutes"] + 1)))))

    update(value["minutes"])
    lower.add_widget(controls)
    lower.add_widget(c.text(t, "After the trial, raising or removing a limit waits 24 hours. "
                            "Lowering it applies immediately.", "caption", "muted"))
    lower.add_widget(c.button(t, "Save daily limit", on_press=lambda: (
        view.dismiss(), app.change("APP_LIMIT", app=package, value=value["minutes"]))))
    if cap is not None:
        lower.add_widget(c.button(t, "Remove daily limit", "text", lambda: (
            view.dismiss(), app.change("REMOVE_LIMIT", app=package))))
    lower.add_widget(c.button(t, "Close", "text", view.dismiss))
    view.open(animation=app.motion())
    return view


def groups_sheet(app):
    t = app.t
    view, panel = sheet(app, 640)
    panel.add_widget(c.text(t, "App groups", "section", bold=True))
    lower = scrolling(panel)
    lower.add_widget(c.text(t, "Organize apps and change protection together. Each app keeps its own daily limit. "
                            "Unprotecting still follows the 24-hour delay. Deleting a group leaves protection in place.",
                            "caption", "muted"))
    groups = json.loads(app.state.get("groupsJson", "{}"))
    for name, members in sorted(groups.items()):
        card = c.Card(t)
        card.add_widget(c.text(t, f"{name} · {len(members)} apps", "section", bold=True))
        card.add_widget(row(c.button(t, "Protect all", "secondary", lambda n=name: (
            view.dismiss(), app.protect_group(n, True))),
            c.button(t, "Unprotect all", "secondary", lambda n=name: (
                view.dismiss(), app.protect_group(n, False)))))
        card.add_widget(c.button(t, "Edit group", "text", lambda n=name: (
            view.dismiss(), group_editor(app, n))))
        lower.add_widget(card)
    if not groups:
        lower.add_widget(c.text(t, "No groups yet. Try Social, Video, or Games.", color="muted"))
    lower.add_widget(c.button(t, "Create group", on_press=lambda: (view.dismiss(), group_editor(app))))
    lower.add_widget(c.button(t, "Close", "text", view.dismiss))
    view.open(animation=app.motion())
    return view


def group_editor(app, original=None):
    t = app.t
    groups = json.loads(app.state.get("groupsJson", "{}"))
    members = set(groups.get(original, []))
    known = apps(app.state)
    for package in members:
        known.setdefault(package, (package, ""))
    view, panel = sheet(app, 700)
    panel.add_widget(c.text(t, "Edit group" if original else "Create group", "section", bold=True))
    name = TextInput(text=original or "", hint_text="Group name", multiline=False, size_hint_y=None,
                     height=dp(52), font_name=T.REGULAR, font_size="16sp", foreground_color=t["text"],
                     background_color=t["surface"], cursor_color=t["accent"])
    panel.add_widget(name)
    listing = c.stack()
    count = c.text(t, "", "caption", "muted")
    shown = dict(rows=30)

    def toggle(package, on):
        (members.add if on else members.discard)(package)
        count.text = f"{len(members)} selected"

    def fill(_query=""):
        listing.clear_widgets()
        query = search.input.text.strip().lower()
        found = sorted((package for package in known if query in known[package][0].lower() or query in package.lower()),
                       key=lambda package: (package not in members, known[package][0].lower()))
        for package in found[:shown["rows"]]:
            line = c.app_row(t, known[package][0], package, package in members)
            line.children[0].changed = lambda on, package=package: toggle(package, on)
            listing.add_widget(line)
        if len(found) > shown["rows"]:
            listing.add_widget(c.button(t, "Show more", "text", lambda: (
                shown.update(rows=shown["rows"] + 30), fill())))
        count.text = f"{len(members)} selected"

    search = c.SearchBox(t, "", fill)
    panel.add_widget(search)
    panel.add_widget(count)
    lower = scrolling(panel)
    lower.add_widget(listing)
    message = c.text(t, "", "caption", "error")
    panel.add_widget(message)

    def save_group():
        title = name.text.strip()
        if not title or len(title) > 40 or any(ord(char) < 32 for char in title):
            message.text = "Use a group name of 1 to 40 characters."
        elif title != original and title in groups:
            message.text = "That group name is already used."
        elif not members or len(members) > 200:
            message.text = "Choose between 1 and 200 apps."
        else:
            view.dismiss()
            app.save_group(title, members, original)

    panel.add_widget(c.button(t, "Save group", on_press=save_group))
    if original:
        panel.add_widget(c.button(t, "Delete group", "text", lambda: (
            view.dismiss(), app.save_group(original, None, original))))
    panel.add_widget(c.button(t, "Close", "text", view.dismiss))
    fill()
    view.open(animation=app.motion())
    return view


def sheet(app, height):
    """A panel rising from the bottom. Returns the view and the panel to fill."""
    view = ModalView(size_hint=(1, None), height=min(dp(height), Window.height * .96), pos_hint={"y": 0},
                     background="", background_color=(0, 0, 0, .6))
    panel = BoxLayout(orientation="vertical", padding=dp(16), spacing=dp(8))
    c.paint(panel, app.t["raised"], T.CARD_RADIUS)
    view.add_widget(panel)
    return view, panel


def scrolling(panel):
    """The part of a sheet under the wheels. It scrolls; the wheels do not, so a drag on a wheel is never
    mistaken for a scroll."""
    lower = c.stack()
    holder = ScrollView()
    holder.add_widget(lower)
    panel.add_widget(holder)
    return lower


def wheel_column(t, title, wheels, tone="muted"):
    column = BoxLayout(orientation="vertical", spacing=dp(2))
    column.add_widget(c.text(t, title, "caption", tone, True, align="center"))
    column.add_widget(wheels)
    return column


def editor(app, ident, start=1080, end=1140, mask=31, on=1):
    t, v = app.t, dict(start=start, end=end, days=mask, enabled=on)
    view, panel = sheet(app, 680)
    panel.add_widget(c.text(t, "Access window", "section", bold=True))
    columns = BoxLayout(spacing=dp(16), size_hint_y=None, height=ROW * SHOWN + dp(26))
    for key, title, tone in (("start", "▶ STARTS", START), ("end", "■ ENDS", END)):
        columns.add_widget(wheel_column(t, title, TimeWheels(
            t, v[key], on_change=lambda m, k=key: (v.__setitem__(k, m), tail()), tone=tone), tone)
        )
    panel.add_widget(columns)
    lower = scrolling(panel)
    tail_box = c.stack()

    def days():
        picks = [c.button(t, d, "primary" if v["days"] & 1 << i else "secondary",
                          lambda i=i: (v.__setitem__("days", v["days"] ^ 1 << i), days_box_fill()))
                 for i, d in enumerate(DAYS)]
        group = c.Card(t)  # surface tone, so unselected choices stay visible
        group.add_widget(row(*picks[:4]))  # two rows keep every day at least 48 dp wide
        group.add_widget(row(*picks[4:], Widget()))
        group.add_widget(chips(app, ("Off", "On"), v["enabled"],
                               lambda i: (v.__setitem__("enabled", i), days_box_fill())))
        return group

    days_box = c.stack()

    def days_box_fill():
        days_box.clear_widgets()
        days_box.add_widget(days())
        tail()

    def tail():
        tail_box.clear_widgets()
        if v["start"] == v["end"]:
            tail_box.add_widget(c.text(t, "Start and end must differ.", color="error"))
        elif not v["days"]:
            tail_box.add_widget(c.text(t, "Pick at least one day.", color="error"))
        else:
            crossing = " (next day)" if v["end"] < v["start"] else ""
            summary = c.text(t, f"[color={hexcolor(t[START])}]Starts {hhmm(v['start'])}[/color]  →  "
                                f"[color={hexcolor(t[END])}]Ends {hhmm(v['end'])}[/color]{crossing}",
                             "caption", "muted", True, align="center", markup=True)
            tail_box.add_widget(summary)
            tail_box.add_widget(c.button(t, "Save window", on_press=lambda: (
                view.dismiss(), app.change("WINDOW", value=ident, **v))))
        tail_box.add_widget(c.button(t, "Close", "text", view.dismiss))

    lower.add_widget(days_box)
    lower.add_widget(tail_box)
    days_box_fill()
    view.open(animation=app.motion())


def time_sheet(app, title, minutes, save, note=""):
    """One time of day on wheels."""
    t, v = app.t, dict(m=minutes)
    view, panel = sheet(app, 520)
    panel.add_widget(c.text(t, title, "section", bold=True))
    wheels = TimeWheels(t, minutes, on_change=lambda m: v.__setitem__("m", m))
    panel.add_widget(wheels)
    if note:
        panel.add_widget(c.text(t, note, "caption", "muted"))
    lower = scrolling(panel)
    lower.add_widget(c.button(t, "Save", on_press=lambda: (view.dismiss(), save(wheels.minutes))))
    lower.add_widget(c.button(t, "Close", "text", view.dismiss))
    view.open(animation=app.motion())


PRESETS = ((15, "15 min"), (30, "30 min"), (60, "1 h"), (120, "2 h"), (240, "4 h"))


def restrict_sheet(app):
    """Block every protected app now, for a length picked on wheels. It cannot be cancelled."""
    t = app.t
    view, panel = sheet(app, 700)
    panel.add_widget(c.text(t, "Restrict me now", "section", bold=True))
    panel.add_widget(c.text(t, "Protected apps are blocked for this long, even inside an access window. "
                            "You can’t cancel it. Emergency access still works.", "caption", "muted"))
    wheels = TimeWheels(t, 60, hours=13, step=5, on_change=lambda _: tail())
    labels = BoxLayout(size_hint_y=None, height=dp(22))
    labels.add_widget(c.text(t, "hours", "caption", "muted", align="center"))
    labels.add_widget(c.text(t, "minutes", "caption", "muted", align="center"))
    panel.add_widget(labels)
    panel.add_widget(wheels)
    lower = scrolling(panel)
    quick = BoxLayout(size_hint_y=None, height=dp(44), spacing=dp(6))
    for minutes, name in PRESETS:
        b = c.button(t, name, "secondary", lambda m=minutes: wheels.set(m))
        b.height = dp(44)
        quick.add_widget(b)
    lower.add_widget(quick)
    tail_box = c.stack()
    lower.add_widget(tail_box)

    def tail():
        tail_box.clear_widgets()
        m = wheels.minutes
        if m < 5:
            tail_box.add_widget(c.text(t, "Pick at least 5 minutes.", color="error"))
        else:
            tail_box.add_widget(c.button(t, f"Lock for {m // 60} h {m % 60:02d} min", on_press=lambda: (
                view.dismiss(), app.restrict(m))))
        tail_box.add_widget(c.button(t, "Close", "text", view.dismiss))

    tail()
    view.open(animation=app.motion())


def schedule(app, page):
    t, wins = app.t, windows(app.state)
    week = c.Card(t)
    week.add_widget(c.text(t, "Your week, Monday to Sunday", color="muted"))
    week.add_widget(Lanes(t, wins, range(7)))
    page.add_widget(week)
    for ident, start, end, mask, on in wins:
        card = c.schedule_card(t, f"{hhmm(start)} to {hhmm(end)}" + ("" if on else " (off)"),
                               [i for i in range(7) if mask & 1 << i])
        card.add_widget(row(
            c.button(t, "Edit", "secondary", lambda w=(ident, start, end, mask, on): editor(app, *w)),
            c.button(t, "Remove", "text", lambda i=ident: app.change("REMOVE_WINDOW", value=i))))
        page.add_widget(card)
    if not wins:
        page.add_widget(c.state_card(t, "No windows yet", "Protected apps stay blocked until you add one."))
    new = max((w[0] for w in wins), default=0) + 1
    page.add_widget(c.button(t, "Add window", on_press=lambda: editor(app, new)))


def budget(app, page):
    s = app.state
    page.add_widget(stepper(app, "Daily emergency budget", s["budget"], f"{s['budget']} min", 5, 0, 1440,
                            lambda v: app.change("BUDGET", value=v)))
    page.add_widget(c.text(app.t, "First emergency wait. Each use in a day raises it.", color="muted"))
    page.add_widget(chips(app, WAITS, s["level"], lambda i: app.change("WAIT", value=i)))


def totals(lines):
    data = {}
    for line in lines:
        day, _, metric, value = line.split(",")
        key = (date.fromisoformat(day), metric)
        data[key] = data.get(key, 0) + int(value)
    return data


def sessions_card(app, page):
    """Emergency history for the last 7 days (spec 10, Budget)."""
    t = app.t
    found = history(totals(app.state["stats"]), date.fromisoformat(app.state["today"]))
    card = c.Card(t)
    card.add_widget(c.text(t, "Emergency use, last 7 days", "section", bold=True))
    if not found:
        card.add_widget(c.text(t, "None.", color="muted"))
    for day, asked, used in found:
        card.add_widget(row(c.text(t, day.strftime("%a %d %b")),
                            c.text(t, f"{used} used, {asked} asked", align="right"), height=40))
    page.add_widget(card)


def stats(app, page):
    s, t = app.state, app.t
    data = totals(s["stats"])
    today = date.fromisoformat(s["today"])
    span = 7 if app.week else 1
    page.add_widget(chips(app, ("Day", "Week"), int(app.week), app.set_week))
    total = lambda m: sum(data.get((today - timedelta(i), m), 0) for i in range(span))
    if not data:
        page.add_widget(c.state_card(t, "Nothing recorded yet", "Numbers appear once protected apps are used."))
        return
    card = c.Card(t)
    card.add_widget(c.text(t, f"{total('millis') // 60000} min", "display", bold=True))
    card.add_widget(c.text(t, "in protected apps " + ("over 7 days" if app.week else "today"), color="muted"))
    values = [data.get((today - timedelta(i), "millis"), 0) for i in range(6, -1, -1)]
    card.add_widget(c.Bars(t, values))
    card.add_widget(c.text(t, "Last 7 days, today on the right", "caption", "muted"))
    page.add_widget(card)
    card = c.Card(t)
    for metric, name in (("opens", "Openings"), ("blocked", "Blocked attempts"), ("leave", "Chose Leave"),
                         ("requests", "Emergency requests"), ("cancelled", "Cancelled waits"),
                         ("sessions", "Emergency sessions")):
        card.add_widget(row(c.text(t, name), c.text(t, str(total(metric)), "section", bold=True,
                                                    align="right"), height=40))
    page.add_widget(card)
    extra = sum(int(v) for d, p, m, v in (line.split(",") for line in s["stats"])
                if m == "millis" and p not in s["selected"] and 0 <= (today - date.fromisoformat(d)).days < span)
    page.add_widget(c.text(t, f"{extra // 60000} min of that was in apps you have not protected.",
                           "caption", "muted"))
    card = c.Card(t)
    card.add_widget(c.text(t, "Daily average by week", "section", bold=True))
    if not s["baseline"].startswith("2"):
        card.add_widget(c.text(t, "No baseline, so compare with week 1.", color="muted"))
    found = weeks(data, s["baseline"], s["activated"], today)
    for label, minutes, opens, days in found:
        short = "" if days == 7 else f" ({days} d)"
        card.add_widget(row(c.text(t, label + short), c.text(t, f"{minutes} min, {opens} opens",
                                                             align="right"), height=40))
    if not found:
        card.add_widget(c.text(t, "The first average appears tomorrow.", color="muted"))
    page.add_widget(card)


MAKERS = {"xiaomi": "In App info, turn on Autostart and set Battery saver to No restrictions.",
          "samsung": "In Battery settings, keep NoDoomScroll out of Sleeping and Deep sleeping apps.",
          "huawei": "In App launch, manage NoDoomScroll manually and allow all three switches.",
          "oneplus": "In App info, allow background activity and turn off battery optimisation."}


def settings(app, page):
    s, t = app.state, app.t
    budget(app, page)
    sessions_card(app, page)
    card = c.Card(t)
    card.add_widget(c.text(t, "Budget resets at", color="muted"))
    card.add_widget(c.text(t, hhmm(s["reset"]), "title", bold=True))
    card.add_widget(c.button(t, "Change time", "secondary", lambda: time_sheet(
        app, "Budget resets at", s["reset"], lambda m: app.change("RESET", value=m),
        "The emergency budget refills at this time every day.")))
    page.add_widget(card)
    page.add_widget(c.text(t, "Theme", color="muted"))
    for start in (0, 3):
        page.add_widget(row(*(c.button(t, theme.title(), "primary" if app.theme == theme else "secondary",
                                      lambda index=index: app.set_theme(index))
                              for index, theme in enumerate(T.THEME_NAMES) if start <= index < start + 3)))
    page.add_widget(c.text(t, "Applies to the app, block screen, and status widget.", "caption", "muted"))
    card = c.Card(t)
    card.add_widget(c.text(t, "Session-ending reminders", "section", bold=True))
    card.add_widget(c.text(t, "A brief on-screen reminder during the last minute of a window, "
                            "emergency session, or daily app allowance. Blocking still happens at the deadline.",
                            "caption", "muted"))
    card.add_widget(c.Toggle(t, s.get("reminders", True), app.set_reminders))
    page.add_widget(card)
    page.add_widget(c.state_card(t, "Home-screen status widget", "Long-press your home screen, choose Widgets, "
                                "then NoDoomScroll status. It shows the last check, its age, and the emergency "
                                "budget at that check. Tap it to open current status."))
    quotes = c.Card(t)
    top = BoxLayout(size_hint_y=None, spacing=dp(16))
    names = BoxLayout(orientation="vertical", spacing=dp(6), size_hint_y=None)
    names.bind(minimum_height=names.setter("height"))
    names.add_widget(c.text(t, "Stoic quotes", "section", bold=True))
    names.add_widget(c.text(t, "Show a quote from Seneca, Marcus Aurelius or Epictetus on the block screen. "
                            "Off: a plain \u201cWhy are you here?\u201d", "body", "muted"))
    top.bind(minimum_height=top.setter("height"))  # grows with the text, so large font sizes never overlap
    top.add_widget(names)
    top.add_widget(c.Toggle(t, s["stoic"], app.set_stoic, pos_hint={"center_y": .5}))
    quotes.add_widget(top)
    page.add_widget(quotes)
    state = lambda ok: "OK" if ok else "Needs attention"
    service = health.status_detail(s, app.health_age(), app.now_epoch())
    page.add_widget(c.state_card(t, "Health", f"Accessibility service: {service}\n"
                    f"Stored data: {state(not s['faulted'])}\n"
                    f"Advanced Protection: {'On, blocking cannot work' if s['advanced'] else 'Off'}\n"
                    f"Warnings: {'On' if s['notifications'] else 'Off. Allow notifications in App info.'}"))
    if s["faulted"]:
        page.add_widget(c.state_card(t, "▲ Settings are damaged", "Protected apps stay blocked. To reset, "
                        "clear this app’s data in App info. History is lost.", "error"))
    page.add_widget(c.state_card(t, "Keep it running", MAKERS.get(
        app.maker(), "Some phones stop background apps. Set battery use to unrestricted.")
        + " Menu names vary by model."))
    page.add_widget(c.button(t, "Battery settings", "secondary", app.open_battery))
    page.add_widget(c.button(t, "Accessibility settings", "secondary", app.open_accessibility))
    page.add_widget(c.button(t, "Refresh connection", "secondary", app.retry_connection))
    page.add_widget(c.state_card(t, "Diagnostics", "A local report contains device and app versions, service "
                    "health, and recent error types. It excludes screen content, app lists, and usage history. "
                    "Nothing is sent automatically."))
    page.add_widget(c.button(t, "Copy diagnostic report", "secondary", app.copy_diagnostics))
    page.add_widget(c.state_card(t, "Limitations", LIMITS))
    page.add_widget(c.state_card(t, "Privacy", "Everything stays on this phone. No account, no analytics, "
                                 "no network."))
    if s["on"]:
        page.add_widget(c.button(t, "Turn protection off", "text", lambda: app.change("ENABLE", value=0)))


TITLES = ("Stop doomscrolling", "Choose apps", "Set access windows", "Set emergency budget",
          "Before you allow access", "Enable the service", "Check it works", "How to start")


def onboarding(app, page):
    s, t, n = app.state, app.t, app.step
    page.add_widget(c.Bars(t, [int(i <= n) for i in range(8)], opacity=1))
    page.children[0].height = dp(6)
    page.add_widget(c.text(t, f"Step {n + 1} of {len(TITLES)}", "caption", "muted"))
    page.add_widget(c.text(t, TITLES[n], "title", bold=True))
    say = lambda x: page.add_widget(c.text(t, x, color="muted"))
    ready = lambda: True
    if n == 0:
        say("Pick the apps that pull you in and the times you allow them. Outside those times they are "
            "blocked. Changes that loosen the rules wait 24 hours, after a 3-day trial.")
    elif n == 1:
        app_list(app, page)
        ready = lambda: bool(app.state["selected"])
    elif n == 2:
        schedule(app, page)
    elif n == 3:
        budget(app, page)
    elif n == 4:
        say(DISCLOSURE)
        say(LIMITS)
    elif n == 5:
        say("In Accessibility settings, open NoDoomScroll and switch it on. Then come back here.")
        say(RESTRICTED)
        page.add_widget(c.button(t, "Open Accessibility settings", on_press=app.open_accessibility))
        if not s["notifications"]:
            say("Optional: allow notifications so NoDoomScroll can warn you if protection stops.")
            page.add_widget(c.button(t, "Allow notifications", "secondary", app.ask_notifications))
        ready = lambda: app.state["connected"]
    elif n == 6:
        good = s["connected"] and not s["faulted"] and not s["advanced"]
        ready = lambda: good
        page.add_widget(c.state_card(t, "✓ Service connected" if good else "▲ Not working yet",
                        "Blocking can start." if good else "Go back and enable the service.",
                        "success" if good else "error"))
    else:
        say("Watch your usage for 7 days without blocking, or start blocking now. "
            "Starting now begins your one 3-day trial.")
        page.add_widget(c.button(t, "Activate protection now", on_press=lambda: (
            app.send("baseline", "skip"), app.change("ENABLE", value=1), app.finish())))
        page.add_widget(c.button(t, "Observe for 7 days first", "secondary", lambda: (
            app.send("baseline", "start"), app.finish())))

    # Continue and Back stay on screen below the list, however long it is.
    foot = c.stack()
    foot.padding = (dp(16), dp(8), dp(16), dp(12))
    app.footer = foot

    def refill():
        foot.clear_widgets()
        if n < 7:
            if ready():
                foot.add_widget(c.button(t, "I agree" if n == 4 else "Continue", on_press=lambda: app.go_step(n + 1)))
            elif n == 1:
                foot.add_widget(c.text(t, "Pick at least one app to continue.", "caption", "muted", align="center"))
        if n:
            foot.add_widget(c.button(t, "No thanks" if n == 4 else "Back", "text", lambda: app.go_step(n - 1)))

    app.refresh = refill
    refill()


SCREENS = {"Home": home, "Apps": app_list, "Schedule": schedule, "Stats": stats, "Settings": settings}


class NavItem(c.Tap):
    """Outline icon above its name; the current one is accented and underlined."""
    SHAPES = {"Home": [(2, 11, 12, 20, 22, 11), (5, 13, 5, 3, 19, 3, 19, 13)],
              "Apps": [(x, y, x + 7, y, x + 7, y + 7, x, y + 7, x, y) for x in (3, 14) for y in (3, 14)],
              "Schedule": [(3, 4, 21, 4, 21, 19, 3, 19, 3, 4), (3, 15, 21, 15), (8, 17, 8, 22), (16, 17, 16, 22)],
              "Stats": [(5, 3, 5, 11), (12, 3, 12, 21), (19, 3, 19, 15)],
              "Settings": [(3, 7, 21, 7), (3, 17, 21, 17), (8, 4, 8, 10), (16, 14, 16, 20)]}

    def __init__(self, t, name, on, go):
        super().__init__(orientation="vertical", padding=(0, dp(6)))
        self.t, self.name, self.on = t, name, on
        self.add_widget(Widget())
        self.add_widget(c.text(t, name, "caption", "text" if on else "muted", on, "center"))
        self.bind(on_release=lambda *_: go(name), pos=self.draw, size=self.draw)

    def draw(self, *_):
        self.canvas.before.clear()
        with self.canvas.before:
            Color(*self.t["accent" if self.on else "muted"])
            x, y = self.center_x - dp(12), self.top - dp(32)
            for shape in self.SHAPES[self.name]:
                Line(points=[(x if i % 2 == 0 else y) + dp(v) for i, v in enumerate(shape)], width=dp(1.2))


def render(app):
    t = app.t
    app.pinned = app.footer = None
    root = BoxLayout(orientation="vertical")
    feedback = c.text(t, "", "caption", "warning")
    app.watch(feedback, app.feedback_text)
    root.add_widget(feedback)
    page = BoxLayout(orientation="vertical", padding=dp(16), spacing=dp(12), size_hint_y=None)
    page.bind(minimum_height=page.setter("height"))
    if app.step < 8:
        onboarding(app, page)
    else:
        if app.tab != "Home":
            page.add_widget(c.text(t, app.tab, "title", bold=True))
            pending(app, page)  # Home shows them in its own place
        if app.state.get("error"):
            page.add_widget(c.state_card(t, "Not changed", app.state["error"], "error"))
        SCREENS[app.tab](app, page)
    scroll = ScrollView()
    scroll.add_widget(page)
    if app.pinned:
        root.add_widget(app.pinned)
    root.add_widget(scroll)
    if app.footer:
        root.add_widget(app.footer)
    if app.step >= 8:
        nav = BoxLayout(size_hint_y=None, height=dp(64))
        c.paint(nav, t["surface"], 0)
        for name in SCREENS:
            nav.add_widget(NavItem(t, name, name == app.tab, app.go_tab))
        root.add_widget(nav)
    return root, scroll, page
