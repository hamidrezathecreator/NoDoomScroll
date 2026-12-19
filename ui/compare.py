"""Weekly averages against the baseline (spec 6A). Pure Python, so it can be tested."""
from datetime import date, timedelta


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
