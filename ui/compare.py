"""Weekly averages, calm nudges and streaks (spec 6A). Pure Python, so it can be tested."""
from datetime import date, timedelta


def by_app(lines):
    """{(date, app, metric): value} from the stats rows."""
    data = {}
    for line in lines:
        day, app, metric, value = line.split(",")
        key = (date.fromisoformat(day), app, metric)
        data[key] = data.get(key, 0) + int(value)
    return data


def daily(lines):
    """{(date, metric): value} summed across all apps."""
    data = {}
    for (day, _app, metric), value in by_app(lines).items():
        data[(day, metric)] = data.get((day, metric), 0) + value
    return data


def weeks(data, began, activated, today):
    """data: {(date, metric): value}. Returns [(label, minutes a day, openings a day, days)]."""
    watched = date.fromisoformat(began[:10]) if began.startswith("2") else None
    active = date.fromisoformat(activated) if activated else None
    out = []

    def add(label, start, end):
        end = min(end, today)  # today is unfinished, so it is left out
        days = (end - start).days
        if days > 0:
            avg = lambda m: sum(data.get((start + timedelta(i), m), 0) for i in range(days)) / days
            out.append((label, round(avg("millis") / 60000), round(avg("opens")), days))

    if watched:
        end = watched + timedelta(7)
        add("Baseline", watched, min(end, active) if active else end)
    if active:
        for n in range(13):  # 90 days of history
            start = active + timedelta(7 * n)
            add(f"Week {n + 1}", start, start + timedelta(7))
    return out


def history(data, today, days=7):
    """Emergency use per day, newest first: [(date, requests, sessions)], only days with any."""
    out = []
    for i in range(days):
        d = today - timedelta(i)
        r, n = data.get((d, "requests"), 0), data.get((d, "sessions"), 0)
        if r or n:
            out.append((d, r, n))
    return out


def summary(week_rows):
    """(current_label, current_min, reference_label, reference_min, percent) or None.

    Compares the latest week with the baseline, or with week 1 when there is no baseline.
    """
    if len(week_rows) < 2:
        return None
    ref, cur = week_rows[0], week_rows[-1]
    if ref[0] == cur[0] or ref[3] == 0:
        return None
    pct = None if ref[1] <= 0 else round((cur[1] - ref[1]) * 100 / ref[1])
    return cur[0], cur[1], ref[0], ref[1], pct


def _ref_name(label):
    return "your baseline" if label == "Baseline" else "week 1"


def _phrase(pct, ref_label):
    ref = _ref_name(ref_label)
    if pct is None:
        return f"up from none in {ref}"
    if abs(pct) < 5:
        return f"about the same as {ref}"
    return f"{abs(pct)}% {'less' if pct < 0 else 'more'} than {ref}"


def nudge(week_rows):
    """One calm, factual sentence for the whole week, or None."""
    s = summary(week_rows)
    if not s:
        return None
    label, cur, ref_label, ref, pct = s
    return f"{label}: {cur} min a day \u2014 {_phrase(pct, ref_label)} ({ref} min)."


def app_nudges(rows, selected, began, activated, today, limit=3):
    """[(app, sentence)] for protected apps with a comparison, largest change first."""
    data = by_app(rows)
    found = []
    for app in selected:
        mine = {(day, metric): value for (day, name, metric), value in data.items() if name == app}
        s = summary(weeks(mine, began, activated, today))
        if not s:
            continue
        label, cur, ref_label, ref, pct = s
        if cur == 0 and ref == 0:
            continue
        found.append((app, f"{cur} min a day \u2014 {_phrase(pct, ref_label)}", abs(pct or 0)))
    found.sort(key=lambda item: -item[2])
    return [(app, text) for app, text, _ in found[:limit]]


def _streak(data, quiet, start_date, last):
    """(current, longest) consecutive quiet days ending on `last`, bounded by `start_date`."""
    if last < start_date:
        return 0, 0
    current, day = 0, last
    while day >= start_date and quiet(day):
        current += 1
        day -= timedelta(days=1)
    longest, run, day = current, 0, start_date
    while day <= last:
        if quiet(day):
            run += 1
            longest = max(longest, run)
        else:
            run = 0
        day += timedelta(days=1)
    return current, longest


def quiet_streaks(rows, selected, today, activated):
    """[(app, current, longest)] days with no openings, ending yesterday. Empty before activation."""
    if not activated:
        return []
    data = by_app(rows)
    start_date = date.fromisoformat(activated)
    last = today - timedelta(days=1)
    return [(app, *_streak(data, lambda day: data.get((day, app, "opens"), 0) == 0, start_date, last))
            for app in selected]


def emergency_free(rows, today, activated):
    """(current, longest) days with no emergency session, ending yesterday. (0, 0) before activation."""
    if not activated:
        return 0, 0
    data = daily(rows)
    start_date = date.fromisoformat(activated)
    return _streak(data, lambda day: data.get((day, "sessions"), 0) == 0, start_date, today - timedelta(days=1))


MILESTONES = (1, 3, 7, 14, 30, 60, 100, 150, 200, 365)


def milestone(days):
    """(previous, next) goal around a streak of `days`. Never ends: after 365 the goals are every 100 days."""
    low = 0
    for goal in MILESTONES:
        if days < goal:
            return low, goal
        low = goal
    high = (days // 100 + 1) * 100
    return max(low, high - 100), high
