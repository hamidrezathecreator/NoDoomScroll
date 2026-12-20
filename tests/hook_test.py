import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent.parent))
import hook

MANIFEST = '<manifest>\n    <application android:label="x">\n    </application>\n</manifest>'
out = hook.patch_manifest(MANIFEST)
assert out.count("org.nodoomscroll.BlockerService") == 1
assert out.index("<queries>") < out.index("<application"), "queries must precede application"
assert out.index("BlockerService") < out.index("</application>"), "service must be inside application"
assert hook.patch_manifest(out) == out, "patching twice must change nothing"
assert out.count("BIND_ACCESSIBILITY_SERVICE") == 1 and 'android:exported="false"' in out
try:
    hook.patch_manifest("<application></application></application>")
    raise SystemExit("two </application> must be refused")
except RuntimeError:
    pass
assert "VERSION_17" in hook.patch_gradle("sourceCompatibility JavaVersion.VERSION_1_8")
assert "JavaVersion.VERSION_21" in hook.patch_gradle("JavaVersion.VERSION_21")
gradle = hook.patch_gradle("sourceCompatibility JavaVersion.VERSION_1_8")
assert "abortOnError true" in gradle and "'NewApi', 'InlinedApi'" in gradle
assert hook.patch_gradle(gradle) == gradle
import tempfile
with tempfile.TemporaryDirectory() as home:
    first = hook.pin_debug_key(home)
    assert first.read_bytes() == (hook.ROOT / "signing" / "debug.keystore").read_bytes(), "pinned key must be installed"
    first.write_bytes(b"some other key")
    hook.pin_debug_key(home)
    assert first.read_bytes() == (hook.ROOT / "signing" / "debug.keystore").read_bytes(), "a different key must be replaced"
    assert first.with_name("debug.keystore.bak").read_bytes() == b"some other key", "the old key must be kept as a backup"
print("hook: 13 checks passed")
