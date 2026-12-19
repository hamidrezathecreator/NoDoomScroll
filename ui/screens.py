"""All screens. `app` supplies state (a dict), send(), theme dict and navigation."""
from datetime import date, timedelta

from kivy.graphics import Color, Line, RoundedRectangle
from kivy.metrics import dp
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.image import Image
from kivy.uix.modalview import ModalView
from kivy.uix.scrollview import ScrollView
from kivy.uix.textinput import TextInput
from kivy.uix.widget import Widget

from . import components as c
from . import theme as T
from .compare import history, weeks

DAYS = "Mon Tue Wed Thu Fri Sat Sun".split()
SOCIAL = {"com.instagram.android", "com.facebook.katana", "com.snapchat.android",
          "com.twitter.android", "com.reddit.frontpage"}
VIDEO = {"com.google.android.youtube", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"}
WAITS = ("10 s", "2 min", "5 min")
LIMITS = ("You can get around blocking by disabling the service, force stopping or uninstalling the app, "
          "clearing its data, using safe mode, another device or a website. Some phones stop background "
          "services. Offline, a clock moved forward around a reboot cannot be reliably detected.")
DISCLOSURE = ("NoDoomScroll uses an Accessibility service to see which apps are on screen and to cover "
              "the ones you block. Android lets such a service read window content. This app reads only "
              "the app’s package name. It keeps usage counts for protected apps and common substitutes (video, social, browsers) on this phone and sends nothing anywhere.")
RESTRICTED = ("Switch greyed out? Open App info for NoDoomScroll, tap the menu, choose "
              "Allow restricted settings, then try again.")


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
        key, at = line.split("\t")
        kind, _, what = key.partition(":")
        name = apps(app.state).get(what, (what,))[0]
        label = {"app": f"Unprotect {name}", "window": "Window change", "ENABLE": "Turn protection off",
                 "BUDGET": "Raise budget", "RESET": "Change reset time", "WAIT": "Shorter wait"}[kind]
        card = c.Card(app.t, "raised")
        card.add_widget(c.text(app.t, f"{label} takes effect {at}", color="warning"))
        card.add_widget(c.button(app.t, "Cancel change", "text", lambda k=key: app.send("cancel", k)))
        page.add_widget(card)


def home(app, page):
    s, t = app.state, app.t
    starting = s["enabled"] and not s["connected"]
    detail = ("NoDoomScroll can’t reach its protection service. Close and reopen the app." if s.get("unreachable")
              else "Stored settings are damaged. Protected apps stay blocked." if s["faulted"]
              else "Advanced Protection prevents blocking." if s["advanced"]
              else "Protection is turned off." if s["connected"]
              else "The accessibility service is starting. Open this app again in a moment." if starting
              else "Accessibility service is off.")
    ok = s["protected"] and not s["advanced"]
    if ok or s["faulted"] or s["advanced"] or s.get("unreachable"):
        fix = None  # nothing a button here could repair
    elif s["connected"]:
        fix = lambda: app.change("ENABLE", value=1)
    else:
        fix = app.open_accessibility
    day = s["baselineDay"]
    watching = s["baseline"].startswith("2") and not s["activated"] and s["connected"] and not s["on"]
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
    if s["trial"]:
        page.add_widget(c.state_card(t, "Trial", f"Strict rules begin {s['trial']}.", "warning"))
    page.add_widget(c.Ring(t, s["remaining"], s["budget"]))
    card = c.Card(t)
    if s["closes"]:
        card.add_widget(c.text(t, "Open now", color="success", bold=True))
        card.add_widget(c.text(t, f"Closes {s['closes']}", "section", bold=True))
    else:
        card.add_widget(c.text(t, "Next window", color="muted"))
        card.add_widget(c.text(t, s["next"] or "None set", "section", bold=True))
    card.add_widget(Lanes(t, windows(s), [date.fromisoformat(s["today"]).weekday()], s["nowMinute"]))
    card.add_widget(c.text(t, f"Today, midnight to midnight. Apps protected: {len(s['selected'])}.",
                           "caption", "muted"))
    page.add_widget(card)
    pending(app, page)


def app_list(app, page):
    s, t = app.state, app.t
    known, chosen, browsers = apps(s), set(s["selected"]), set(s["browsers"])
    if chosen & (SOCIAL | VIDEO):
        for p in sorted((VIDEO | browsers) & known.keys() - chosen):
            page.add_widget(c.button(t, f"Also protect {known[p][0]}", "secondary",
                                     lambda p=p: app.change("PROTECT", app=p)))
    search = TextInput(text=app.query, hint_text="Search apps", multiline=False, size_hint_y=None, height=dp(48),
                       background_color=t["surface"], background_normal="", background_active="",
                       foreground_color=t["text"], hint_text_color=t["muted"], font_name=T.REGULAR,
                       padding=(dp(12), dp(12)))
    listing = c.Card(t)

    def fill(*_):
        listing.clear_widgets()
        app.query = search.text
        q = search.text.lower()
        found = sorted((p for p in known if q in known[p][0].lower()),
                       key=lambda p: (p not in chosen, known[p][0].lower()))
        for p in found[:app.shown]:
            name, icon = known[p]
            line = c.app_row(t, name, p + (" · browser" if p in browsers else ""), p in chosen)
            line.children[0].changed = lambda on, p=p: app.change("PROTECT" if on else "UNPROTECT", app=p)
            if icon:
                line.add_widget(Image(source=icon, size_hint_x=None, width=dp(36)), index=len(line.children))
            listing.add_widget(line)
        if len(found) > app.shown:
            listing.add_widget(c.button(t, "Show more", "text", lambda: (setattr(app, "shown", app.shown + 60), fill())))
        if not found:
            listing.add_widget(c.text(t, "No apps match.", color="muted"))

    search.bind(text=lambda *_: (setattr(app, "shown", 60), fill()))
    fill()
    page.add_widget(search)
    page.add_widget(c.text(t, "Blocking an app does not block its website. Protect your browsers too.",
                           "caption", "muted"))
    page.add_widget(listing)


def editor(app, ident, start=1080, end=1140, mask=31, on=1):
    t, v = app.t, dict(start=start, end=end, days=mask, enabled=on)
    sheet = ModalView(size_hint=(1, None), height=dp(620), pos_hint={"y": 0},
                      background="", background_color=(0, 0, 0, .6))
    body = c.Card(t, "raised")

    def draw():
        body.clear_widgets()
        put = lambda k, x: (v.__setitem__(k, x), draw())
        for key, title in (("start", "Starts"), ("end", "Ends")):
            body.add_widget(stepper(app, title, v[key], hhmm(v[key]), 15, 0, 1425, lambda x, k=key: put(k, x)))
        picks = [c.button(t, d, "primary" if v["days"] & 1 << i else "secondary",
                          lambda i=i: put("days", v["days"] ^ 1 << i)) for i, d in enumerate(DAYS)]
        group = c.Card(t)  # surface tone, so unselected choices stay visible
        body.add_widget(group)
        group.add_widget(row(*picks[:4]))  # two rows keep every day at least 48 dp wide
        group.add_widget(row(*picks[4:], Widget()))
        group.add_widget(chips(app, ("Off", "On"), v["enabled"], lambda i: put("enabled", i)))
        if v["start"] == v["end"]:
            body.add_widget(c.text(t, "Start and end must differ.", color="error"))
        elif not v["days"]:
            body.add_widget(c.text(t, "Pick at least one day.", color="error"))
        else:
            body.add_widget(c.button(t, "Save window", on_press=lambda: (
                sheet.dismiss(), app.change("WINDOW", value=ident, **v))))
        body.add_widget(c.button(t, "Close", "text", sheet.dismiss))

    draw()
    holder = ScrollView()
    holder.add_widget(body)
    sheet.add_widget(holder)
    sheet.open(animation=app.motion())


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
    page.add_widget(stepper(app, "Budget resets at", s["reset"], hhmm(s["reset"]), 30, 0, 1410,
                            lambda v: app.change("RESET", value=v)))
    page.add_widget(c.text(t, "Theme", color="muted"))
    page.add_widget(chips(app, ("Dark", "Light"), int(app.theme == "light"), app.set_theme))
    state = lambda ok: "OK" if ok else "Needs attention"
    service = ("OK" if s["connected"] else "Starting, open this app again in a moment" if s["enabled"]
               else "Off. Turn it on in Accessibility settings")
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
    ready = True
    if n == 0:
        say("Pick the apps that pull you in and the times you allow them. Outside those times they are "
            "blocked. Changes that loosen the rules wait 24 hours, after a 3-day trial.")
    elif n == 1:
        app_list(app, page)
        ready = bool(s["selected"])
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
        ready = s["connected"]
    elif n == 6:
        ready = s["connected"] and not s["faulted"] and not s["advanced"]
        page.add_widget(c.state_card(t, "✓ Service connected" if ready else "▲ Not working yet",
                        "Blocking can start." if ready else "Go back and enable the service.",
                        "success" if ready else "error"))
    else:
        say("Watch your usage for 7 days without blocking, or start blocking now. "
            "Starting now begins your one 3-day trial.")
        page.add_widget(c.button(t, "Activate protection now", on_press=lambda: (
            app.send("baseline", "skip"), app.change("ENABLE", value=1), app.finish())))
        page.add_widget(c.button(t, "Observe for 7 days first", "secondary", lambda: (
            app.send("baseline", "start"), app.finish())))
    if n < 7 and ready:
        page.add_widget(c.button(t, "I agree" if n == 4 else "Continue", on_press=lambda: app.go_step(n + 1)))
    if n:
        page.add_widget(c.button(t, "No thanks" if n == 4 else "Back", "text", lambda: app.go_step(n - 1)))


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
    root = BoxLayout(orientation="vertical")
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
    root.add_widget(scroll)
    if app.step >= 8:
        nav = BoxLayout(size_hint_y=None, height=dp(64))
        c.paint(nav, t["surface"], 0)
        for name in SCREENS:
            nav.add_widget(NavItem(t, name, name == app.tab, app.go_tab))
        root.add_widget(nav)
    return root, scroll, page
