import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent.parent / "tools"))
from patch_buildozer import patch

SRC = """        for line in lines:
            version = package_name.split(';')[1]

            build_tools_versions.append(parse(version))

        return build_tools_versions
"""
out = patch(SRC)
assert "is_prerelease" in out and patch(out) == out  # applied once, idempotent
from packaging.version import parse
kept = [v for v in ("36.0.0", "37.0.0", "38.0.0rc2") if not parse(v).is_prerelease]
assert kept == ["36.0.0", "37.0.0"], kept
try:
    patch("nothing here")
    raise SystemExit("should refuse unknown source")
except RuntimeError:
    pass
print("patch: 3 checks passed")
