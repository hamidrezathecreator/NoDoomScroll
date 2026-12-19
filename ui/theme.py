"""Design tokens (spec 11.1)."""
from pathlib import Path

from kivy.utils import get_color_from_hex

_NAMES = "bg surface raised text muted accent on_accent success warning error".split()
_DARK = "0E0F13 181A20 22252D F4F5F7 A3A8B5 FF5A36 0E0F13 3DD68C FFB84D FF6B78"
_LIGHT = "F6F6F4 FFFFFF ECECE8 15171C 565B66 B83216 FFFFFF 13784A 8A5300 B4232F"
THEMES = {name: {k: get_color_from_hex(v) for k, v in zip(_NAMES, values.split())}
          for name, values in (("dark", _DARK), ("light", _LIGHT))}

SIZE = {"display": "40sp", "timer": "30sp", "title": "24sp", "section": "18sp", "body": "16sp", "caption": "13sp"}
CARD_RADIUS, BUTTON_RADIUS = 20, 14
_FONTS = Path(__file__).parent / "fonts"
REGULAR = str(_FONTS / "Inter-Regular.otf")
BOLD = str(_FONTS / "Inter-SemiBold.otf")
