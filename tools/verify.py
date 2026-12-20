"""Run portable checks with JDK 17+; optionally compile every Android source."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parent.parent


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--android-jar", type=Path)
    parser.add_argument("--java-home", type=Path)
    args = parser.parse_args()
    java_home = args.java_home or (Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    suffix = ".exe" if os.name == "nt" else ""
    javac = str(java_home / "bin" / ("javac" + suffix)) if java_home else shutil.which("javac")
    java = str(java_home / "bin" / ("java" + suffix)) if java_home else shutil.which("java")
    if not java or not javac:
        parser.error("Install JDK 17+ or set --java-home / JAVA_HOME.")
    if args.android_jar and not args.android_jar.is_file():
        parser.error("--android-jar must point to an installed SDK's android.jar.")
    env = dict(os.environ, PYTHONDONTWRITEBYTECODE="1")

    def run(command):
        subprocess.run(command, cwd=ROOT, env=env, check=True)

    with tempfile.TemporaryDirectory(prefix="nodoomscroll-checks-") as classes:
        source_root = ROOT / "java" if args.android_jar else ROOT / "java/org/nodoomscroll/core"
        sources = sorted(source_root.rglob("*.java"))
        compile_args = [javac, "--release", "17", "-d", classes]
        if args.android_jar:
            compile_args += ["-cp", str(args.android_jar.resolve())]
        run(compile_args + [str(source) for source in sources]
            + ["tests/EngineTest.java", "tests/ReliabilityTest.java", "tests/FeatureTest.java",
               "tests/AdvancedTest.java"])
        for test in ("EngineTest", "ReliabilityTest", "FeatureTest", "AdvancedTest"):
            run([java, "-cp", classes, "org.nodoomscroll.core." + test])
    for test in ("compare_test.py", "contrast_test.py", "hook_test.py", "patch_test.py",
                 "request_test.py", "health_test.py", "feature_resources_test.py"):
        run([sys.executable, "tests/" + test])
    print("All portable checks passed." if not args.android_jar else "All checks and Android source compilation passed.")


if __name__ == "__main__":
    main()
