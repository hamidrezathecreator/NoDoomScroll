# Changes in this revision

## Latest
- First CI run: tests passed; the build stopped in buildozer's SDK setup (it chose pre-release
  `build-tools;38.0.0rc2`, which sdkmanager cannot install). Added `tools/patch_buildozer.py` (skips
  pre-releases, idempotent, tested in `tests/patch_test.py`) and run it in the workflow.
- Emergency history (spec 10, Budget): the last 7 days of requests and sessions, shown in Settings.
  Pure function `ui/compare.history`, tested.
- Notification permission is now asked in setup, step 6, with the reason shown, only when it is missing.
  It is no longer requested at first launch.
- `hook.py` checked against the real python-for-android 2026.5.9 templates: the manifest has exactly one
  `<application` and `</application>`, there is no existing `<queries>`, the Gradle file pins
  `JavaVersion.VERSION_1_8` (patched to 17), AGP is 8.11.0 (desugars records), and `before_apk_assemble`
  runs after the manifest and Gradle file are written. The patch is idempotent.
- BUILD.md: step-by-step build for people without a Linux machine.

## Enforcement (Java)
- Block screen: `blocked` is set only after the overlay is attached. If it cannot attach, the user is sent
  Home instead of the app staying usable and the service believing a screen exists. `hide()` and PiP
  removal no longer throw on a view that is not attached.
- Block screen is built faster: Inter loaded once, not about ten times; the database write for "blocked"
  now happens after the screen is drawn.
- Reason line is honest: outside window / budget used up / settings damaged (no emergency budget shown
  when damaged). Long waits show `m:ss`, not "Wait 300 s".
- Accessibility nodes and windows are recycled (leak on API 29-32). Screen-off also removes the PiP cover.
- Bridge: refused changes come back as a message instead of an exception in the UI process; app list and
  history are built only when asked for; browsers are found with a host-less URI (before, any app that
  handles web links, such as messengers, counted as a browser); icon cache is written atomically and the
  bitmap recycled; new fields `enabled`, `closes`, `error`.
- `Engine.closesAt`, tested. Core no longer rewrites a preference on every clock read.

## Interface (Python)
- Baseline week now has UI: day count, neutral status instead of red "Not protected", start button.
- Home says "Open now, closes ..." while a window is open (it said "in 0 min").
- Pending changes show on every tab, not only Home. A refused change shows an error card.
- Budget ring fits four digits and 1.3x text. Fix button only where it can fix something. Distinguishes
  "service starting" from "service off", and a UI that cannot reach the service no longer crashes.
- Android Back steps back through setup and tabs. "Show more" survives toggling an app. A window needs
  at least one weekday. Setup shows "Step n of 8". Tab switches no longer rescan every installed app.

## Build and tests
- `hook.py` raises Gradle's Java level to 17 (records); tests for the hook, contrast and new engine rules;
  CI runs them.

## Known and unchanged
No device test exists for any of it. `Nothing else is known to be open besides device verification and 200-app scrolling.
