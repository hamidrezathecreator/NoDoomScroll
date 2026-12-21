# NoDoomScroll

Android app blocker: Java enforcement, Python/Kivy screens. Specification in SPEC.md, rule tests in RULES.md.

## State
Checked on Windows (21 Dec 2026), not on a phone:
- 68 engine checks, 412 reliability checks, 76 feature checks and 2958 advanced checks pass, covering limits,
  groups, reminders, per-app schedules, budget pools, cooldown, scheduled focus locks (including a
  minute-by-minute equivalence check for the indexed week), heartbeat/session transitions, diagnostics,
  atomic state loading, every truncated prefix of a saved state, and legacy state compatibility (versions
  1 to 3).
- Background request/recovery and health-label tests pass, along with comparison (22 checks), contrast, and build-hook checks.
- All Java compiles with `javac --release 17` against Google's locally installed Android API 35 SDK.
- Real Kivy UI smoke tests render setup, app tabs, and feature sheets in all five themes, at normal and 1.3x font scale.
- Widget resources and the patched manifest compile and link with Android's AAPT2.

Round 2 changes (wheels, focus lock, countdowns, quotes, async app list), round 3 (Stoic quotes with a Settings toggle, block-screen spacing), round 4 (widget rebuild, per-app schedules, budget pools, cooldown, scheduled focus locks, stats nudges and streaks, emergency notification) and the 21 Dec service-stability fixes (main-thread overlay, indexed lock week, crash recovery, faster state requests) are described in CHANGES.md.

Not checked locally: no APK built, nothing run on a device or emulator. Android service/overlay behavior
and compatibility lint on the generated Gradle project still need the Android build and phone checks.
CI runs portable and UI checks before building the APK, then runs Android API compatibility lint.
See TESTING.md and CHANGES.md.

## Daily features
- **Polished Home and loading:** the existing brand icon replaces the default startup image; app loading
  has an animated brand indicator. Home shows the current time, a labeled timeline with a live now marker,
  and a plain-text emergency-free streak (big day count, bar to the next goal, no artwork) as the last item on Home. Calls pause and resume the UI; focused search survives background refreshes.
- **Local access reminders:** with reminders and notifications enabled, receive one alert halfway through
  each access window and one in its final minute. They run through the accessibility service while other
  apps are visible; Android sleep restrictions may delay them. See TESTING.md for the call and widget checks.
- **Per-app limits:** Apps > protect an app > Daily limit. Choose 0–1440 minutes, or remove the cap.
  Visible use counts during scheduled and emergency access, including visible split-screen/PiP apps.
  Limits share the emergency budget's reset time. Zero blocks all access; missing limits are unlimited.
  After the trial, increasing/removing a cap waits 24 hours; lowering it applies immediately.
- **Per-app schedules:** Schedule > Add window (or an app's sheet > Add an access window for this app) >
  Applies to > Choose apps (or use a group). An app with its own windows ignores the shared windows, so
  "Instagram: weekends only, YouTube: evenings only" works. Loosening changes wait 24 hours after the trial.
- **App groups:** Apps > Manage app groups. Create, rename, edit, or delete Social/Video/Games groups,
  and protect/unprotect members together. Each member keeps its own cap; groups do not share a budget.
  Unprotecting follows the existing delay. Removing a group does not unprotect its members.
- **Budget pools:** Settings > Budget pools. Give a set of apps its own daily emergency budget (for
  example Social 5 min while the global budget stays 10 min). Pools are disjoint; apps not in a pool use
  the global budget. Wait levels rise per pool; the daily reset refills every pool. Raising any protected
  app's effective allowance waits 24 hours; lowering it applies immediately.
- **Cooldown after emergency access:** Settings > Cooldown after an emergency session (0–60 min, default 5).
  When an emergency session ends, emergency access is unavailable until the cooldown passes. It is
  derived from the persisted session end, so a reboot does not escape it. A shorter cooldown waits 24
  hours after the trial; a longer one applies immediately.
- **Scheduled focus lock:** Schedule > Focus lock schedule. Block every protected app on repeating
  hours (for example every night 22:00–07:00), even inside access windows and while protection is off.
  Emergency access still works. Adding or extending a lock applies at once; removing or shortening one
  waits 24 hours after the trial.
- **Session-ending reminders:** Settings toggle. A brief on-screen reminder appears in the last minute
  before a window, emergency session, or app allowance ends. Reminders do not extend access.
- **Stats nudges and quiet streaks:** Stats shows a calm "This week" comparison with the baseline week
  (or week 1), per-app lines, emergency-free and no-opening streaks, and the longest gap between opens
  this week. All factual, on the phone only.
- **Emergency notification:** while an app is blocked, a notification offers Emergency access. It runs
  the same wait, then offers the same 1, 2 or 5 minute choices and the same budget deduction. If
  notifications are denied, the block screen flow is unchanged.
- **Status widget:** Long-press the home screen > Widgets > NoDoomScroll status. Shows whether a window
  is open (and for which app), a live countdown to it closing or opening, a ring with emergency minutes
  left, pool minutes when pools exist, and today's wins ("3 days emergency-free" or "walked away N×
  today"). No check-age jargon. If protection is off it says so plainly.
- **Themes:** Settings > Dark, Light, Forest, Ocean, or AMOLED. Saved across launches and applied to
  the app, native block screen, and widget. All five palettes pass the text contrast checks.

Limits are sampled while enforcement is running and saved every five seconds during visible use,
at the cap, and when the screen turns off or the service disconnects. An abrupt process kill can lose
the last unsaved samples; time while the service is stopped is not counted. Existing version 1/2/3
state is migrated on load. Older app versions cannot read the new version 4 state; do not downgrade
an installation with active settings.

## Auto-enable and crash fixes (version 0.0.4)
Android never lets an app switch on its own accessibility service unless it holds WRITE_SECURE_SETTINGS,
which only adb can grant. Grant it once after installing:

    adb shell pm grant org.nodoomscroll android.permission.WRITE_SECURE_SETTINGS

With that grant the service is switched on when the app opens or resumes, after a reboot or an update, and
at the setup step. Without it nothing changes except that "Open Accessibility settings" now jumps straight to
NoDoomScroll's entry. Turning the service off by hand still works; it comes back the next time the app opens
or the phone restarts while protection is on.

Crash fixes: the UI now talks to the enforcement process through an unstable provider client, so Android
killing that process no longer kills the UI with it. Opening a settings screen the phone does not have
falls back instead of raising. Any other error inside a screen or callback is logged and survived.

## Updating over an installed copy
Android updates an app in place only if the new APK is signed with the same key as the installed one, otherwise it
says "App not installed as package conflicts with an existing package". Every build now uses the fixed key in
signing/debug.keystore (installed by hook.py), so builds update over each other. This is the debug key: it protects
nothing, it only keeps the signature the same. The first install of a build signed with it needs the old copy
removed once; after that, updates keep your data. After a fresh install, run the adb grant for auto-enable again.

## Build
See BUILD.md (GitHub Actions needs no installs). On Linux or WSL with JDK 17:
    pip install buildozer==1.6.0 cython
    python3 tools/patch_buildozer.py
    buildozer android debug

## Tests
    python3 -m pip install -r requirements-test.txt
    python3 tools/verify.py

JDK 17+ is required; set JAVA_HOME or pass `--java-home`. To also compile all Android sources:

    python3 tools/verify.py --android-jar /path/to/sdk/platforms/android-36/android.jar

With Kivy 2.3.1 installed (`xvfb-run -a` before Python on a headless Linux machine):

    python3 tests/ui_smoke_test.py

## Reliability fixes (20 Dec 2026)
Enforcement and health checks now run outside Android's main thread. App enumeration and icon loading no
longer hold the engine lock. UI requests run in order on a background thread, with retries after a service
connection failure. Health polling and diagnostic export have separate workers so a slow settings request
cannot block them. Collection factories requiring API 30/31 were replaced for the API 29 minimum.

Protection is verified only after a successful enforcement check, expiring after 10 seconds without a
fresh check. Service disconnects and failed checks invalidate health. Session tokens prevent old cleanup
from disconnecting a newer binding. Failed state loads leave existing engine/clock data untouched.

Settings includes refresh and diagnostic-copy actions. Reports contain a maximum of 64 local service
events, device/app versions, and error types; they exclude screen content, app lists, schedules, and usage
history. Saving/loading feedback distinguishes pending changes from unconfirmed failures. Slow changes
are kept in order and never automatically replayed. See PRIVACY.md and TESTING.md.

Rebuild and install the updated APK over the existing installation using the same signing key. Turn
NoDoomScroll off and back on in Android Accessibility settings to reconnect the updated service.
Keep app data so schedules and budgets survive. If Android still reports a broken service, capture
the report from Settings > Copy diagnostic report and the exact warning. If the app cannot open, use
`adb logcat -b crash -d` and include the phone model and Android version.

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
