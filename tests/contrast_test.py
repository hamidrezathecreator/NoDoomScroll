"""Spec 11.4: text contrast at least 4.5:1, in both themes. Reads the tokens from ui/theme.py as text,
so it runs without Kivy."""
import re
from pathlib import Path

src = (Path(__file__).parent.parent / "ui" / "theme.py").read_text()
names = re.search(r'_NAMES = "([^"]+)"', src).group(1).split()
themes = {n: dict(zip(names, re.search(rf'_{n.upper()} = "([^"]+)"', src).group(1).split()))
          for n in ("dark", "light", "forest", "ocean", "amoled")}


def luminance(hex6):
    rgb = [int(hex6[i:i + 2], 16) / 255 for i in (0, 2, 4)]
    lin = [c / 12.92 if c <= .03928 else ((c + .055) / 1.055) ** 2.4 for c in rgb]
    return .2126 * lin[0] + .7152 * lin[1] + .0722 * lin[2]


def ratio(a, b):
    hi, lo = sorted((luminance(a), luminance(b)), reverse=True)
    return (hi + .05) / (lo + .05)


# Every text colour the UI draws, on every surface it is drawn on (components.py, screens.py).
TEXT = ("text", "muted", "accent", "success", "warning", "error")
SURFACES = ("bg", "surface", "raised")
failed = checked = 0
for theme, t in themes.items():
    pairs = [(fg, bg) for fg in TEXT for bg in SURFACES] + [("on_accent", "accent")]
    for fg, bg in pairs:
        checked += 1
        r = ratio(t[fg], t[bg])
        if r < 4.5:
            failed += 1
            print(f"FAIL {theme}: {fg} {t[fg]} on {bg} {t[bg]} = {r:.2f}")
print(f"contrast: {checked} pairs, {failed} below 4.5:1")
raise SystemExit(1 if failed else 0)
