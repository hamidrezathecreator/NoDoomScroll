"""Check widget registration, resource references, and matching native/UI palettes."""
from pathlib import Path
import re
import sys
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
import hook

ANDROID = "{http://schemas.android.com/apk/res/android}"


class ResourcesTest(unittest.TestCase):
    def test_widget_and_emergency_receiver_are_added_to_existing_service_manifests(self):
        original = '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application>' + hook.SERVICE + '</application></manifest>'
        patched = hook.patch_manifest(original)
        root = ET.fromstring(patched)
        widget = next(receiver for receiver in root.findall("application/receiver")
                      if receiver.get(ANDROID + "name") == "org.nodoomscroll.StatusWidget")
        self.assertEqual(widget.get(ANDROID + "process"), ":enforcement")
        self.assertEqual(widget.get(ANDROID + "exported"), "false")
        self.assertEqual(widget.find("meta-data").get(ANDROID + "resource"), "@xml/nds_widget_info")
        emergency = next(receiver for receiver in root.findall("application/receiver")
                         if receiver.get(ANDROID + "name") == "org.nodoomscroll.EmergencyReceiver")
        self.assertEqual(emergency.get(ANDROID + "process"), ":enforcement")
        self.assertEqual(emergency.get(ANDROID + "exported"), "false")
        self.assertEqual(hook.patch_manifest(patched), patched)

    def test_widget_shows_window_countdown_budget_and_reward_not_check_age(self):
        provider = ET.parse(ROOT / "res/xml/nds_widget_info.xml").getroot()
        self.assertEqual(provider.get(ANDROID + "initialLayout"), "@layout/nds_widget")
        self.assertEqual(provider.get(ANDROID + "description"), "@string/nds_widget_description")
        self.assertGreaterEqual(int(provider.get(ANDROID + "updatePeriodMillis")), 1_800_000)
        layout = ET.parse(ROOT / "res/layout/nds_widget.xml").getroot()
        ids = {element.get(ANDROID + "id", "").split("/")[-1] for element in layout.iter()}
        source = (ROOT / "java/org/nodoomscroll/StatusWidget.java").read_text(encoding="utf-8")
        references = set(re.findall(r'"(nds_widget(?:_[a-z_]+)?)"', source)) - {"nds_widget", "nds_widget_bg_"}
        self.assertTrue(references.issubset(ids), references - ids)
        self.assertIn("nds_widget_window", ids)
        self.assertIn("nds_widget_reward", ids)
        self.assertIn("nds_widget_budget", ids)
        self.assertNotIn("nds_widget_age", ids)
        timers = [element for element in layout.iter() if element.tag == "Chronometer"]
        self.assertEqual(len(timers), 1)
        self.assertEqual(timers[0].get(ANDROID + "id"), "@+id/nds_widget_timer")
        self.assertIn("setChronometerCountDown", source)
        self.assertIn("setOnClickPendingIntent", source)
        self.assertIn("FLAG_IMMUTABLE", source)
        self.assertNotIn("Last check", source)
        self.assertNotIn("Check age", source)

    def test_widget_background_drawables_match_theme_tokens(self):
        native = (ROOT / "java/org/nodoomscroll/Appearance.java").read_text()
        palettes = re.findall(r'\{((?:"#[0-9A-F]{6}"[, ]*)+)\}', native)
        for name, palette in zip(("dark", "light", "forest", "ocean", "amoled"), palettes):
            colors = re.findall(r'#[0-9A-F]{6}', palette)
            drawable = (ROOT / f"res/drawable/nds_widget_bg_{name}.xml").read_text()
            solid = re.search(r'<solid android:color="(#[0-9A-F]{6})"', drawable).group(1)
            stroke = re.search(r'<stroke[^>]*android:color="(#[0-9A-F]{6})"', drawable).group(1)
            self.assertEqual(solid, colors[1], name)  # surface
            self.assertEqual(stroke, colors[2], name)  # raised

    def test_string_resources_escape_apostrophes(self):
        # AAPT rejects an unescaped apostrophe in a string resource; catch it before the Android build does.
        for path in sorted((ROOT / "res/values").glob("*.xml")):
            root = ET.parse(path).getroot()
            for item in root.findall("string"):
                text = "".join(item.itertext())
                self.assertIsNone(re.search(r"(?<!\\)'", text),
                                  f"unescaped apostrophe in {path.name}:{item.get('name')}: {text}")

    def test_native_palettes_match_ui_colors(self):
        ui = (ROOT / "ui/theme.py").read_text()
        native = (ROOT / "java/org/nodoomscroll/Appearance.java").read_text()
        palettes = re.findall(r'\{((?:"#[0-9A-F]{6}"[, ]*)+)\}', native)
        self.assertEqual(len(palettes), 5)
        for name, palette in zip(("dark", "light", "forest", "ocean", "amoled"), palettes):
            colors = re.search(rf'_{name.upper()} = "([^"]+)"', ui).group(1).split()
            self.assertEqual(re.findall(r'#([0-9A-F]{6})', palette), [colors[index] for index in range(10)])


if __name__ == "__main__":
    unittest.main()
