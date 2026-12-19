"""Works around buildozer 1.6.0 choosing a pre-release build-tools (for example 38.0.0rc2), which sdkmanager
cannot install ("Failed to find package build-tools;38.0.0rc2", then "Aidl not found").
Makes buildozer ignore pre-release versions. Safe to run twice.
Usage: python3 tools/patch_buildozer.py            (patches the installed buildozer)
       python3 tools/patch_buildozer.py FILE.py    (patches that file; used by the test)"""
import sys
from pathlib import Path

OLD = "            build_tools_versions.append(parse(version))\n"
NEW = ("            if parse(version).is_prerelease:  # patched: sdkmanager cannot install release candidates\n"
       "                continue\n" + OLD)


def patch(text):
    if "patched: sdkmanager" in text:
        return text
    if text.count(OLD) != 1:
        raise RuntimeError("buildozer changed: cannot apply the build-tools patch (fixed upstream?)")
    return text.replace(OLD, NEW)


if __name__ == "__main__":
    if len(sys.argv) > 1:
        target = Path(sys.argv[1])
    else:
        import buildozer.targets.android as android
        target = Path(android.__file__)
    target.write_text(patch(target.read_text()))
    print("patched", target)
