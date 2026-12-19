# NoDoomScroll

Android app blocker: Java enforcement, Python/Kivy screens. Specification in SPEC.md, rule tests in RULES.md.

## State
Checked in a Linux sandbox (17 Dec 2026), not on a phone:
- Engine tests pass (68 checks), `tests/compare_test.py` (6), `tests/contrast_test.py` (38 text/background pairs
  at 4.5:1 or better in both themes), `tests/hook_test.py` (8).
- All Java compiles with `javac --release 17` against an API 36 `android.jar` (a community build of the AOSP
  stubs, not Google's SDK; the Gradle build is the authoritative check).
- Kivy screens render headless with sample data (`python3 gallery.py`, `EXTRA=1` for more states), also at
  1.3x font scale (`KIVY_METRICS_FONTSCALE=1.3`).

Round 2 changes (wheels, focus lock, countdowns, quotes, async app list) and round 3 (Stoic quotes with a Settings toggle, block-screen spacing) are described in CHANGES.md.

Not checked: no APK built, nothing run on a device or emulator. The block screen, its failure path, the
Bridge and every Android API call are unexecuted. `hook.py` raises Gradle's Java level to 17 because the code
uses records; whether p4a's template needed that is unconfirmed until a first build. Open: 200-app scrolling.
See TESTING.md and CHANGES.md.

## Build
See BUILD.md (GitHub Actions needs no installs). On Linux or WSL with JDK 17:
    pip install buildozer==1.6.0 cython
    python3 tools/patch_buildozer.py
    buildozer android debug

## Tests
    javac -d out java/org/nodoomscroll/core/*.java tests/EngineTest.java
    java -cp out org.nodoomscroll.core.EngineTest
    python3 tests/compare_test.py && python3 tests/contrast_test.py && python3 tests/hook_test.py

After `buildozer android release`:
    python3 tools/check_16kb.py bin/*.apk

## Check on a real phone
Protect one unimportant app first. Turning protection on starts the one 3-day trial.
1. Accept the disclosure and enable the service.
2. The protected app is blocked; Leave goes Home; Back does not dismiss the block.
3. Still blocked after swiping NoDoomScroll away, and after a reboot.
4. Emergency access: countdown, duration choice, blocked again at the end, budget not restored by reboot.
5. An app already open is blocked when a window ends.
6. 100 launches: at least 95 blocked within 500 ms.
7. Split screen and picture-in-picture are covered (audio keeps playing in PiP).
8. Change clock and time zone; disable the service and check for the warning.
