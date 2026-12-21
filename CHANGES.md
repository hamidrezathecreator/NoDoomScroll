## Service stability and responsiveness (21 Dec 2026)

The reports were: the accessibility service switches itself off and Android shows it as malfunctioning
(which happens when its process dies and Android marks it crashed), it does not survive a reboot, and the
UI freezes or is very slow. Reading the code found several causes:

- **The block screen was built and touched on a background thread.** `BlockerService` created the
  `WindowManager` overlay and the PiP cover on its enforcement `HandlerThread` and held the engine lock
  while building them. That thread is also the 1-second enforcement loop and contends with every UI
  request, so input on the block screen could stall long enough for Android to kill the process. All
  views, overlays and PiP covers now live on the main thread; the enforcement thread computes plain
  snapshots and posts them, and button presses are posted back without ever taking the engine lock on the
  main thread. Failures in any view callback are caught and recorded instead of ending the process.
- **Scheduled focus locks made every decision O(10080 minutes).** `Engine.lockAt`/`scheduledLockEnd` walked
  the week minute by minute (with `LocalDateTime` allocations) for every app, every second, every health
  request and every widget refresh; `Settings.loosenedBy` did the same per-minute scan for every window
  change. Both now use cached week bitmaps. A lock week bitmap matches the old minute-by-minute result,
  including overnight, touching and full-week locks.
- **The emergency duration sheet was rebuilt on every tick.** After the wait ended, the "wait finished"
  branch ran again on every check, clearing and re-creating the 1/2/5-minute buttons (and changing the
  request id). It is now shown once per wait with a stable request id; duplicate taps are ignored.
- **Engine lock contention.** `Bridge` no longer reads the whole stats table, computes gaps or captures
  the widget while holding the engine lock; the widget snapshot is queued on its own worker. `Core.boot`
  caches the boot count (it was a settings-provider call per app per check), and `EmergencyNotify` skips
  binder calls when nothing changed.
- **Window scans.** System windows are no longer asked for their accessibility root (that is a synchronous
  interaction with SystemUI, up to 5 s each, on every scan); fallback root lookups are cached per window.
  A refresh requested while a scan is in flight is remembered, and a slow in-flight scan keeps the block
  screen up instead of uncovering the blocked app or reporting a false failure. A snapshot taken before
  Leave or an emergency session is ignored.
- **Automatic recovery from Android's crashed state.** Android marks an enabled accessibility service as
  crashed after its process dies and then does not bind it again until it is removed from and added back
  to `ENABLED_ACCESSIBILITY_SERVICES`. With the adb-granted `WRITE_SECURE_SETTINGS` permission, `Health`
  now notices an enabled-but-not-running or stalled service (on app open/resume and the 15-minute check)
  and toggles that setting to clear the crashed state and rebind. `Health` still waits before toggling so
  normal boot/startup is not disturbed, and recovery stays within the broadcast deadline.
- **UI responsiveness.** App icons in the list load asynchronously, large cached lists are compared by
  identity in the redraw signature instead of hashing every stats row, the manufacturer lookup is cached,
  and "Refresh connection" now also asks the service to recover.

Verified: portable checks (now 412 reliability and 2958 advanced checks, including the indexed lock week
and loosening equivalence), all Android Java compiles against API 35, real Kivy UI smoke tests at 1x and
1.3x text, and an ad-hoc real icon load in the app list. Not verified on a phone; the existing device
checks in TESTING.md still apply, especially reboot, service off/on and long idle.

# Accessibility service stays connected (20 Dec 2026)

Causes found by reading the code, and what changed. Nothing here has run on a phone.

- **Loops could multiply.** The 1-second loop re-queued itself before checking whether the service was
  still running, so a reconnect during a pass left the old loop alive next to the new one. Each loop now
  belongs to one connection (its session number) and ends itself when that connection is replaced.
- **A second connection was ignored.** `onServiceConnected` returned early if the service still looked
  running. It now replaces the old session, whose loops and window reads then stop.
- **One lost window read silenced enforcement.** Reads were gated by a flag that was only cleared by the
  read itself. `core.Gate` replaces it: it reopens after 10 seconds, and a late finisher cannot release a
  newer read's hold.
- **False failures.** Every connect, and every wake from deep sleep, judged a missing or stale window
  snapshot before the new read had finished, so health flipped to "error" and logged a recovery. The
  loop now lets the read finish and checks afterwards; a short grace covers the first read.
- **`onInterrupt` was treated as a failure and uncovered blocked apps.** It is a feedback callback, not a
  disconnect. It now only re-reads the windows.
- **Health warning after sleep.** The check used a non-waking hourly alarm, so it fired the instant the
  phone woke, when the heartbeat is always old, and could warn "not protecting you" about a healthy
  service. It is now a 15-minute waking alarm and `Health.responding` waits up to 6 seconds, asking the
  live service for a fresh read, before warning. This also removes the warning flash after boot. The
  alarm is re-armed when the app asks for health, so a force stop no longer leaves it unarmed.
- **Crash paths in the service process.** An uncaught exception on any thread ends the process and with
  it the connection. Callbacks now catch exceptions (and `LinkageError`), including the disconnect cleanup,
  the reminder toast on the main thread, and the emergency receiver's worker.
- **Settings:** "App info" button and a note about "Pause app activity if unused", which can switch
  the service off on Android 11+.

Deliberately not done: re-enabling the service from the app. That needs the adb-only
WRITE_SECURE_SETTINGS permission and would fight a user who turns the service off on purpose.

# Polish and interruption recovery (20 Dec 2026)

- Keep Kivy alive when Android pauses it for a call. Suspend UI polling while paused and refresh health
  and state on return. Background redraws preserve a focused text field; Back dismisses the keyboard
  first. App discovery has its own request worker, and older replies cannot replace newer settings.
- Accessibility window scanning has a separate worker, bounded to one outstanding scan. Events supply
  window package names where possible, avoiding unnecessary root-node requests. Stale scans invalidate
  health without blocking overlay input. Call UI dismisses overlays and cancels emergency waits;
  enforcement resumes after the call. Old connection cleanup cannot remove a new connection's overlay.
- Build weekly schedule bitmaps directly from spans, share the bitmap for shared schedules, and look
  up boundaries with bit searches. Full-week comparisons check the optimized representation against
  the original window rules, including overnight, scoped, overlapping and disabled windows.
- Widget updates render cached data off the broadcast thread, then obtain a fresh initial snapshot
  asynchronously. Snapshot work is throttled during routine state reads, and broadcasts have a bounded
  completion deadline. The first placement no longer waits for a service tick to populate its data.
- Use the existing brand icon for the Android presplash and animated in-app loading. Home prioritizes
  its current clock, countdown and timeline, with hourly ticks, labeled six-hour intervals and a live
  now marker. Empty feedback no longer reserves a blank header. Gold medals, green progress segments
  and large streak counts replace plain streak text on Home and Stats, using all five theme palettes.
- Optional local notifications mark a window's halfway point and last minute, including while another
  app is visible. Shared windows are deduplicated and recent delivery identifiers survive restarts.
  Emergency/allowance ending messages remain available. Settings includes notification permission help.
  Reminders are checked by the accessibility service; Android sleep/background restrictions can delay
  delivery, and reminders do not run when that service is disabled. No exact-alarm permission is added.

Validated: portable checks, all Java against Android API 35, resource compilation, and real Kivy smoke
tests at normal and 1.3x font scale. No device was attached; incoming-call/ANR reproduction and actual
launcher placement still require the phone checks in TESTING.md. No APK was built in this workspace.

# Changes, round 4 (20 Dec 2026)

State format version 4 (v1–v3 still load; older builds cannot read v4). Android layer compiled against the
API 35 framework jar; portable and Kivy UI tests run locally.

## Status widget rebuilt
- Removed the check-age `Chronometer`, "Last check", "at check" and "Tap to check" wording.
- New layout: status pill (`● Protected` / `▲ Not protected`), window state (`Open now`, `Partly open`,
  `Blocked`, `Focus lock`) with the app name when the window is app-specific, a live countdown
  (`Chronometer` with `setChronometerCountDown`; static "in 2d 4h · Mon 10:00" fallback after reboot or
  for deadlines over 24 h), an emergency-minutes ring drawn to a bitmap, a pool minutes line when pools
  exist, and a rewarding footer ("✓ 3 days emergency-free", "✓ You walked away 5× today", "✓ Protected today").
- Themed rounded backgrounds for all five themes (`res/drawable/nds_widget_bg_*.xml`). `Appearance` now
  carries the same 10 tokens as `ui/theme.py` (success and error added; warning moved to index 8).
- If protection is not healthy when the widget renders, it says "Not protected" and shows no live countdown.
- Widget help text in Settings updated.

## Per-app schedules
- `Window` gained an app scope. An app with any scoped window follows only its own windows; other apps
  use the shared windows. Engine week bitmaps are per scope; `nextOpen`, `closesAt`, `accessEndsAt` and
  the block screen countdown are per app; app-less calls summarize across protected apps and report
  `nextApp` / `closesApp`.
- Loosening compares per-app allowed minutes: any minute gained for any app waits 24 hours after the trial.
- Schedule editor: "Applies to" card (All protected apps / Choose apps with search, plus "Add group").
  Window cards show their scope. App sheet has "Add an access window for this app". Week lanes show shared windows.

## Budget pools
- `Settings.pools`: up to 10 disjoint named pools, each with its own daily emergency budget. Apps not in
  a pool use the global budget. Per-pool spent and sessions counters; wait levels rise per pool; the daily
  reset clears every pool. `choices`, `beginWait`, `startSession`, `decide` and the block screen use the
  app's pool.
- Loosening compares each protected app's effective budget (pool or global).
- Settings > Budget pools sheet and pool editor (name, budget stepper, app picker, "Add group" shortcuts).
  Home shows pool remainings; the widget shows a compact pool line.

## Cooldown between emergency sessions
- `Settings.cooldown` (0–60 min, default 5). Derived from the persisted `sessionEnd`: active from session
  end for the cooldown length, survives reboot, replaced by a newer session, 0 disables it.
- `beginWait` and `startSession` refuse during cooldown; block screen shows "Emergency access in m:ss" and
  rebuilds when it ends; Home shows a cooldown card; Settings has the stepper. Shorter waits 24 hours after
  the trial; longer applies immediately.

## Scheduled focus lock
- `Settings.locks`: recurring lock windows (start, end, weekdays, enabled). `lockEnd` / `isLocked` combine
  the manual lock with the scheduled one; touching locks merge; a full-week lock returns `Instant.MAX`
  and shows "Locked". Lock blocks all protected apps inside windows and while protection is off; emergency
  access still works; `nextOpen` starts at lock end.
- Removing or shortening a lock waits 24 hours after the trial; adding or extending applies immediately.
- Schedule tab: Focus lock schedule section (Add / Edit / Remove, reusing the window editor in lock mode).
  Home labels it "Scheduled focus lock" and handles forever locks.

## Stats nudges and quiet streaks
- `ui/compare.py`: `by_app`, `daily`, `summary`, `nudge`, `app_nudges`, `quiet_streaks`, `emergency_free`.
- Stats: "This week" card comparing the latest week with the baseline (or week 1), per-app lines, and a
  "Quiet streaks" card: emergency-free days (current and longest), days without opening per protected app,
  and longest gap between opens this week.
- New `opens(ts, app)` SQLite table (Store version 2, onUpgrade creates it), recorded on each open from
  `track()`, pruned to 90 days. `core/Gaps.longest` computes the gap; Bridge sends `gaps` with the stats payload.

## Emergency notification
- While a protected app is blocked (outside window, budget left, no cooldown) a low-importance ongoing
  notification offers Emergency access. Tapping it starts the same wait; when the wait ends the
  notification offers the same 1/2/5 minute choices (idempotent request id), starts the session with the
  same deduction, saves, and cancels. Leave, screen-off, wait cancel or session start cancels it.
- New `EmergencyReceiver` (`:enforcement`, registered in `hook.py`) and `EmergencyNotify` helper.
  Nothing changes when notifications are denied.

## Tests and docs
- Build fix: the widget description string in `res/values/nds_strings.xml` had an unescaped apostrophe
  ("today's"), which AAPT rejects at `:mergeDebugResources` ("Invalid unicode escape sequence in string").
  Now escaped as `today\'s`; `feature_resources_test.py` checks string resources for unescaped apostrophes.
- New `tests/AdvancedTest.java` (69 checks): scoped windows, pools, cooldown, scheduled locks, gaps, streaks.
  `ReliabilityTest` legacy fixtures are explicit v1/v2/v3 byte streams; 393 checks (truncation loop covers v4).
- `compare_test.py` 22 checks; `feature_resources_test.py` checks the new widget ids, the countdown
  chronometer (and no check-age id), themed drawables, 10-token palettes and the emergency receiver.
- `ui_smoke_test.py`: new sheets open in every theme; scope and lock editors send the right changes.
- `tools/verify.py` runs AdvancedTest.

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

## Home, streak and app switching (latest)
- Emergency ring: drawn from its own position and size and centred by the layout (it was drawn from a position
  read once, which could be stale, leaving it at the bottom-left, partly off screen). It now sits under the status card.
- Streak: the medal and star drawing is gone for good. It is a big day count in the theme accent colour, a bar to
  the next goal (1, 3, 7, 14, 30, 60, 100, 150, 200, 365, then every 100 days, with no end) and a best/"longest yet" line.
  It is the last item on Home and on Stats.
- Switching apps and back: replies no longer rebuild the whole screen when nothing shown changed (only the clock
  and heartbeat age changed), several replies in a frame draw once, nothing is built while the app is in the
  background, and the animation-setting lookup (slow Java reflection) is cached for a minute instead of every redraw.
  Not confirmed on a device. If it still freezes, send the Android ANR trace or `adb logcat` around the freeze.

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
