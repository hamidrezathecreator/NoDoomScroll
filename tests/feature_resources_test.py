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
    def test_widget_is_added_to_existing_service_manifests(self):
        original = '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application>' + hook.SERVICE + '</application></manifest>'
        patched = hook.patch_manifest(original)
        root = ET.fromstring(patched)
        widget = next(receiver for receiver in root.findall("application/receiver")
                      if receiver.get(ANDROID + "name") == "org.nodoomscroll.StatusWidget")
        self.assertEqual(widget.get(ANDROID + "process"), ":enforcement")
        self.assertEqual(widget.get(ANDROID + "exported"), "false")
        self.assertEqual(widget.find("meta-data").get(ANDROID + "resource"), "@xml/nds_widget_info")
        self.assertEqual(hook.patch_manifest(patched), patched)

    def test_widget_has_tap_action_age_and_valid_resource_references(self):
        provider = ET.parse(ROOT / "res/xml/nds_widget_info.xml").getroot()
        self.assertEqual(provider.get(ANDROID + "initialLayout"), "@layout/nds_widget")
        self.assertGreaterEqual(int(provider.get(ANDROID + "updatePeriodMillis")), 1_800_000)
        layout = ET.parse(ROOT / "res/layout/nds_widget.xml").getroot()
        ids = {element.get(ANDROID + "id", "").split("/")[-1] for element in layout.iter()}
        source = (ROOT / "java/org/nodoomscroll/StatusWidget.java").read_text()
        references = set(re.findall(r'"(nds_widget_[a-z]+)"', source))
        self.assertTrue(references.issubset(ids))
        self.assertEqual(layout.find("Chronometer").get(ANDROID + "id"), "@+id/nds_widget_age")
        self.assertIn("setOnClickPendingIntent", source)
        self.assertIn("FLAG_IMMUTABLE", source)

    def test_native_palettes_match_ui_colors(self):
        ui = (ROOT / "ui/theme.py").read_text()
        native = (ROOT / "java/org/nodoomscroll/Appearance.java").read_text()
        palettes = re.findall(r'\{((?:"#[0-9A-F]{6}"[, ]*)+)\}', native)
        self.assertEqual(len(palettes), 5)
        for name, palette in zip(("dark", "light", "forest", "ocean", "amoled"), palettes):
            colors = re.search(rf'_{name.upper()} = "([^"]+)"', ui).group(1).split()
            self.assertEqual(re.findall(r'#([0-9A-F]{6})', palette), [colors[index] for index in (0, 1, 2, 3, 4, 5, 6, 8)])


if __name__ == "__main__":
    unittest.main()
