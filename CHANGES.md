## v4 (version 0.0.2)
- Apps screen: removed all "Also protect ..." suggestion buttons. Users choose apps from the main list.
- Access window editor: Starts is green and Ends is orange (labels, wheel outline, selected digits, summary line).
- App icon: new launcher icon (legacy and adaptive) in `icons/`, set in `buildozer.spec`.

# Changes, round 3: Stoic quotes

- **Block screen shows a Stoic quote** from `ui/quotes.json` (25 quotes: Seneca, Marcus Aurelius, Epictetus),
  with the author and the work and section underneath, e.g. "Meditations \u00B7 2.5". `Quotes.java` reads `work` and
  `section` when they are there; older files with only text and author still load.
- **Settings > Stoic quotes** (on by default). Off shows a plain "Why are you here?" instead of a quote. It is a
  display preference, stored in the enforcement process (`Bridge` method `stoic`, state key `stoic`), so it
  applies at once and is not subject to the delay for loosening changes.
- **Block screen type and spacing:** the quote is set in Regular at 28/24/21 sp (by length) with 1.3x line
  spacing and balanced line breaks, author at 16 sp, source at 13 sp. Content is centred vertically when it is
  short and scrolls when it is long (large font sizes). More space between the quote, the app icon, the reason
  and the countdown. The reason and facts lines got 1.25x line spacing.
- Tests: `QuotesTest` (11) now also checks the source line and that the shipped file gives 25 quotes. The test
  class was renamed from `QT` to match its file name. Compiled against an API 33 `android.jar`; not run on a device.

# Changes, round 2 (after first device test)

Feedback: slow, no search in setup, window times too hard to set, no way to lock myself now, no countdowns,
and quotes instead of the old block-screen headline.

## Speed
- The installed-app list (icons, labels, history) loads on a background thread. The first screen no longer
  waits for it; the list shows "Loading your apps…" until it arrives.
- Toggling an app no longer rebuilds the whole page. List is 30 rows at a time, search waits for a pause in typing.
- `Engine` keeps the week as a precomputed minute bitmap, rebuilt only when settings change. "Next window" and
  "closes at" were minute-by-minute scans through streams on every Bridge call and every second of the block
  screen. `Bridge` reads trusted time once per call instead of 13 times.
- Accessibility events are debounced (one check per 120 ms burst). The block screen no longer reads the
  database before drawing.

## Interface
- Search is pinned above the list in setup and on the Apps tab, outlined, with an icon and a clear button. The
  keyboard resizes the window instead of covering it. Continue and Back are pinned below the list in setup.
- Window times use scrolling wheels (hours and minutes), like a phone alarm. Drag, flick or tap a row.
  Budget reset time uses the same wheels. The wheels sit outside the scrolling part of the sheet.
- **Restrict me now** (Home): pick a length on wheels (5 minutes to 12 hours, presets 15 m to 4 h). Every
  protected app is blocked for that long, inside a window or not, even with protection off. It cannot be
  cancelled or shortened, only extended. Emergency access still works. It survives reboot (state format v2,
  v1 still loads). Counted as a tightening change, so it applies at once.
- Live countdowns, ticking each second without redrawing: time to window close or open, focus lock, emergency
  session, trial end, each pending change. The block screen shows time until access returns.
  The service sends deadlines as epoch seconds on trusted time; the UI only subtracts.

## Block screen
- The "STOP. WHY ARE YOU HERE?" headlines are gone. A quote from `ui/quotes.json` is shown instead, with its
  author. `Quotes.java` accepts a list of strings, a list of objects (`quote`/`text`/`content`, `author`/`by`/
  `source`) or an object holding such a list. Over-long entries (more than 320 characters) are skipped.
  Built-in lines are used until the file has been unpacked.
  **`ui/quotes.json` is a six-line placeholder. Replace it with your file.**

## Tests
- `EngineTest`: 68 checks (16 new: focus lock, codec, session end). `QuotesTest.java` (9, needs org.json).
  `ui_interact_test.py` (needs Kivy and a display): search filtering, toggle without redraw, wheel drag.
- Java compiles against an API 33 `android.jar`. Still not run on a device.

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
