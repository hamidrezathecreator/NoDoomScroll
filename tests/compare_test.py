import sys
from datetime import date, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent.parent))
from ui.compare import history, weeks

start = date(2026, 1, 1)
data = {(start + timedelta(i), "millis"): (60 if i < 7 else 30) * 60000 for i in range(20)}
got = weeks(data, "2026-01-01T10:00:00Z", "2026-01-08", date(2026, 1, 18))
assert got == [("Baseline", 60, 0, 7), ("Week 1", 30, 0, 7), ("Week 2", 30, 0, 3)], got
assert weeks(data, "skipped", "2026-01-08", date(2026, 1, 15)) == [("Week 1", 30, 0, 7)]
assert weeks(data, "skipped", "", start) == []
assert weeks(data, "2026-01-01", "2026-01-04", date(2026, 1, 9))[0][3] == 3  # baseline cut short
h = {(date(2026, 1, 9), "requests"): 3, (date(2026, 1, 9), "sessions"): 2,
     (date(2026, 1, 7), "requests"): 1, (date(2026, 1, 1), "sessions"): 5}
assert history(h, date(2026, 1, 9)) == [(date(2026, 1, 9), 3, 2), (date(2026, 1, 7), 1, 0)]  # 7-day window
assert history({}, date(2026, 1, 9)) == []
print("compare: 6 checks passed")
