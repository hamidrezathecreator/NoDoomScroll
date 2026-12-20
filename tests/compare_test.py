import sys
from datetime import date, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent.parent))
from ui.compare import (history, weeks, by_app, daily, summary, nudge, app_nudges,
                        quiet_streaks, emergency_free, milestone)

start = date(2026, 1, 1)
data = {(start + timedelta(i), "millis"): (60 if i < 7 else 30) * 60000 for i in range(21)}
got = weeks(data, "2026-01-01T10:00:00Z", "2026-01-08", date(2026, 1, 18))
assert got == [("Baseline", 60, 0, 7), ("Week 1", 30, 0, 7), ("Week 2", 30, 0, 3)], got
assert weeks(data, "skipped", "2026-01-08", date(2026, 1, 15)) == [("Week 1", 30, 0, 7)]
assert weeks(data, "skipped", "", start) == []
assert weeks(data, "2026-01-01", "2026-01-04", date(2026, 1, 9))[0][3] == 3  # baseline cut short
h = {(date(2026, 1, 9), "requests"): 3, (date(2026, 1, 9), "sessions"): 2,
     (date(2026, 1, 7), "requests"): 1, (date(2026, 1, 1), "sessions"): 5}
assert history(h, date(2026, 1, 9)) == [(date(2026, 1, 9), 3, 2), (date(2026, 1, 7), 1, 0)]  # 7-day window
assert history({}, date(2026, 1, 9)) == []

# Nudges compare the latest week with the baseline (or week 1).
s = summary(got)
assert s == ("Week 2", 30, "Baseline", 60, -50), s
assert nudge(got) == "Week 2: 30 min a day \u2014 50% less than your baseline (60 min)."
no_baseline = weeks(data, "skipped", "2026-01-08", date(2026, 1, 22))
assert nudge(no_baseline) == "Week 2: 30 min a day \u2014 about the same as week 1 (30 min)."
assert summary([("Week 1", 30, 0, 7)]) is None and nudge([("Week 1", 30, 0, 7)]) is None
assert summary([("Baseline", 0, 0, 7), ("Week 1", 10, 0, 7)])[4] is None  # no baseline minutes to compare

rows = []
for i in range(17):
    day = (date(2026, 1, 1) + timedelta(i)).isoformat()
    rows.append(f"{day},com.ig,millis,{60 * 60000 if i < 7 else 30 * 60000}")
rows += ["2026-01-10,com.ig,opens,2", "2026-01-14,com.ig,opens,1",
         "2026-01-10,com.ig,sessions,1", "2026-01-14,com.ig,sessions,1"]
parsed = by_app(rows)
assert parsed[(date(2026, 1, 10), "com.ig", "opens")] == 2
assert daily(rows)[(date(2026, 1, 10), "sessions")] == 1
found = app_nudges(rows, ["com.ig", "com.yt"], "2026-01-01T10:00:00Z", "2026-01-08", date(2026, 1, 18))
assert found == [("com.ig", "30 min a day \u2014 50% less than your baseline")], found

# Streaks count completed days (ending yesterday) from activation.
assert quiet_streaks(rows, ["com.ig"], date(2026, 1, 18), "") == []
assert quiet_streaks(rows, ["com.ig"], date(2026, 1, 18), "2026-01-08") == [("com.ig", 3, 3)]
assert emergency_free(rows, date(2026, 1, 18), "2026-01-08") == (3, 3)
assert emergency_free(rows, date(2026, 1, 18), "") == (0, 0)
print("compare: 22 checks passed")

# Streak goals never run out, and the previous goal is always below the current count.
assert milestone(0) == (0, 1) and milestone(2) == (1, 3) and milestone(7) == (7, 14)
assert milestone(365) == (365, 400) and milestone(1000) == (1000, 1100)
for n in range(0, 3000):
    low, high = milestone(n)
    assert low <= n < high, n
print("streak goals ok")
