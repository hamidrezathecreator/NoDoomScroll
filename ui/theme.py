"""Design tokens (spec 11.1)."""
from pathlib import Path

from kivy.utils import get_color_from_hex

_NAMES = "bg surface raised text muted accent on_accent success warning error".split()
_DARK = "0E0F13 181A20 22252D F4F5F7 A3A8B5 FF5A36 0E0F13 3DD68C FFB84D FF6B78"
_LIGHT = "F6F6F4 FFFFFF ECECE8 15171C 565B66 B83216 FFFFFF 13784A 8A5300 B4232F"
_FOREST = "091610 112219 193023 F0F7F1 B4C9BC 7DE3A5 091610 7DE3A5 FFD083 FFA6AE"
_OCEAN = "091320 102033 192D43 F1F6FC B6C8DD 84C5FF 091320 7DE3A5 FFD083 FFA6AE"
_AMOLED = "000000 080808 171717 FFFFFF B8B8B8 FF967B 000000 7DE3A5 FFD083 FFA6AE"
THEME_NAMES = ("dark", "light", "forest", "ocean", "amoled")
THEMES = {name: {k: get_color_from_hex(v) for k, v in zip(_NAMES, values.split())}
          for name, values in zip(THEME_NAMES, (_DARK, _LIGHT, _FOREST, _OCEAN, _AMOLED))}

SIZE = {"display": "40sp", "timer": "30sp", "title": "24sp", "section": "18sp", "body": "16sp", "caption": "13sp"}
CARD_RADIUS, BUTTON_RADIUS = 20, 14
_FONTS = Path(__file__).parent / "fonts"
REGULAR = str(_FONTS / "Inter-Regular.otf")
BOLD = str(_FONTS / "Inter-SemiBold.otf")
