# Polish regression checks, 20 Dec 2026

Desktop checks cover pause/resume polling, focused search identity through repeated background redraws,
deferred redraw after blur, independent app discovery and ordered settings snapshots, branded loading,
clock-axis canvases, empty feedback spacing, streak card (no artwork, always last), and reminder thresholds. Engine tests
compare a full week of indexed decisions with Window.contains, including scoped and disabled windows,
Sunday rollover, overlapping windows, continuous access and cache invalidation.

Rebuild and install with the existing signing key, preserving app data. On a phone:

1. Focus Apps search and type across several health/state polls. Answer an incoming call while typing;
   return, continue typing, and use Back once to dismiss the keyboard. Repeat with a settings sheet open.
2. Answer calls while the block overlay, emergency wait and active emergency session are visible.
   Call controls must stay usable; the wait cancels, and protection returns after the call. Check Settings
   health and diagnostics for fresh successful checks, then verify a protected app still blocks.
3. Allow notifications, enable reminders and create a four-minute access window. Expect one halfway
   notification after two minutes and one closing reminder in the last minute. Repeat with shared,
   overlapping, overnight and app-specific windows; reconnect the service after an alert and confirm
   it does not repeat. Check notifications with the app backgrounded. Deny notifications and disable
   reminders in separate runs: enforcement must still work. Android deep sleep may delay reminders.
4. Place the first widget before opening the app, resize it, then place a second instance. Confirm
   initial content arrives without waiting for the next periodic update and countdown/budget are current.
5. Check Home and loading in all five themes with large system text and reduced animations. Confirm
   midnight rollover, readable time labels, and the correct streak without an empty header gap.

No Android device was connected during these changes; these device checks are outstanding.

# Test record (spec 14), 17 Dec 2026

Phases 2 and 3: accepted by the owner as tested. No device, Android version or result was recorded,
and the builder ran none of it on a phone. Phase 4 changes are newer than that acceptance.

| Area | Evidence | Still to run on a phone |
|---|---|---|
| Scheduling, budget, trial, wait, delayed changes | EngineTest (see RULES.md) | reboot inside a window, DST on device |
| Weekly comparison | tests/compare_test.py | real data over several weeks |
| Screens | desktop renders | Phase 4 cards |
| Enforcement | none from the builder | launch, window end, fast switching, split screen, PiP, notifications, service off, force stop |
| Health warning (boot, update, hourly) | none | disable service; kill process; deny notifications |
| Lost or damaged database | none | delete or corrupt nds.db on a debug build: apps must stay blocked |
| Substitute recording | none | use an unprotected YouTube, check Stats |
| Block screen cannot attach | none | hard to force; confirm no code path leaves a protected app usable (it sends Home) |
| Block screen speed | none | 100 launches, spec 9.2 target 95 under 500 ms; font is now loaded once |
| Block reasons | none | outside window, budget used up, damaged settings each show their own sentence |
| Browser list | none | Apps screen: only real browsers say "browser"; messaging apps do not |
| Baseline | desktop render | observe 7 days: Home shows day count, no red status, "Start protection now" works |
| Home while a window is open | desktop render | "Open now, closes HH:MM" instead of a countdown |
| Android Back | none | in setup it goes back a step; on a tab it goes Home; on Home it leaves |

Devices: Android 10, 13, 15, 16, 17, Samsung, Xiaomi: none recorded.

## Reliability regression checks (20 Dec 2026)
- Install portable test dependencies with `python -m pip install -r requirements-test.txt` first.
  CI installs these before verification; `packaging` is required by the Buildozer patch regression test.
- `python tools/verify.py`: 68 engine checks, 393 reliability checks (including corrupt/truncated state,
  atomic reload, session replacement, heartbeat expiry, bounded diagnostics), request/recovery tests,
  health labels, 58 limit/group/reminder checks, 69 advanced checks (per-app windows, budget pools,
  cooldown, scheduled focus locks, gaps and streaks), widget registration/drawable/palette checks, and the
  existing comparison (22 checks)/contrast/build-hook checks. All 95 theme contrast pairs pass.
- `python tests/ui_smoke_test.py` with Kivy 2.3.1: real widgets for all setup steps, app tabs, and feature
  sheets (including scope picker, lock editor, budget pools and pool editor) in all five themes,
  recovery/diagnostic controls, saving/failure feedback, and unverified health states.
  Repeat with `KIVY_METRICS_FONTSCALE=1.3`; on headless Linux use `xvfb-run -a`.
- All Java sources compile locally with `--release 17` against Google's Android API 35 SDK; engine: 68/68.
- AAPT2 34 compiles all resources and links the injected manifest against Android API 35, including
  the widget layout, IDs, provider metadata, and receiver. Launcher behavior still needs a device.
- Android compatibility lint is configured for the API 29 minimum. Run `python tools/lint_android.py`
  after `buildozer android debug`; CI runs this and publishes lint reports. Not run locally without a generated APK project.
- On Android 10/11, enable the service, change a setting, then restart the app and service to exercise
  collection initialization and saved-state loading.
- On the affected phone, cold-start the app and rapidly switch protected apps while the app list loads.
  Check the overlay's Leave and emergency buttons, countdown, split screen, PiP, service off/on, and reboot.
- Kill only the enforcement process on a debug installation, return to the UI, and confirm it stays
  responsive and recovers when the service reconnects. Confirm failed app-list loads retry as well.
- No APK build, device run, or ANR/crash log from the affected phone was available for these fixes.

## Service stability checks (21 Dec 2026)

Rebuild and install the signed APK over the existing copy (version 0.0.6), keeping app data. On the phone:

1. Open a protected app outside its window. The block screen must respond immediately; tap Leave,
   Emergency access, and a duration button several times quickly. The wait countdown must appear, then
   the 1/2/5 minute choices once (not flicker/rebuild), and choosing a duration must unlock the app.
2. Create a scheduled focus lock (for example 22:00–07:00) and repeat. The phone must stay responsive,
   Home/Settings must not lag, and the block screen must say the app is locked.
3. Use split-screen and picture-in-picture with a blocked app. The PiP cover must appear and the app
   must stay blocked; switching apps quickly must not leave a stale cover.
4. Reboot with protection on. Open the app: Accessibility settings must not say "malfunctioning", and
   protection must return without the warning notification flashing. If the service is marked crashed
   and `WRITE_SECURE_SETTINGS` was granted over adb, opening NoDoomScroll or waiting for the 15-minute
   check should bring it back automatically; without the grant, toggle it in Accessibility settings.
5. Leave the phone idle overnight on Samsung/Xiaomi: the service should stay connected and the
   diagnostics report should show CONNECTED without repeated WINDOWS_UNAVAILABLE/EVALUATION_FAILED.
6. Kill only `org.nodoomscroll:enforcement` on a debug build; the UI must stay responsive and recovery
   must reconnect the service.

Automated: all portable checks (including 2958 advanced checks), Android API 35 compilation, Kivy smoke
tests at 1x and 1.3x text, and an ad-hoc app-list icon load pass. No phone was attached.

## Accessibility connection checks (20 Dec 2026)
Automated: 11 new gate checks in ReliabilityTest; all Java compiles against the Android API (33 stubs);
Kivy smoke tests pass at 1x and 1.3x text. The service's threading itself is not unit-tested.
On a phone, with one unimportant protected app and Settings > Health open:
1. Switch the service off and on five times quickly. Health must settle on "responding" each time, and
   the diagnostic report must show CONNECTED/DISCONNECTED pairs, not repeated WINDOWS_UNAVAILABLE.
2. Lock the screen for 10+ minutes, wake it. No "not protecting you" notification; Health is current
   within a few seconds.
3. Reboot with protection on. No warning notification flashes; the service connects on its own.
4. `adb shell am kill org.nodoomscroll:enforcement`. The service must reconnect and block again.
5. Open the protected app while Talkback or another accessibility feature is toggled: the block screen
   must stay up.
6. Force stop, open the app, then check `adb shell dumpsys alarm | grep nodoomscroll` shows the check.
7. Leave the phone idle overnight on Samsung/Xiaomi: record whether the service is still connected.

## Repeatable release matrix
Record the commit, app version, APK/signing identity, date, phone model, Android version, result,
and diagnostic report for each run. Desktop and portable checks do not complete these device gates.
Use one unimportant protected app first. Keep a previous signed APK for update testing.

| Scenario | Expected result | Device result |
|---|---|---|
| Enable service, then open Home | Starts unverified; Protected appears only after a successful check | Not run |
| Disable service | Protected disappears immediately after disconnection or the next health poll | Not run |
| Stall checks on a debug build | Health is stale after 10 seconds; UI remains responsive; refresh and diagnostics still work | Not run |
| Hold the engine lock during a health broadcast | Broadcast completes within its eight-second deadline; background work is bounded | Not run |
| Recover checks or rebind | Health returns only after a new successful check; old cleanup cannot invalidate the new session | Not run |
| Repeated enable/disable | No duplicate ticker, retained overlay, or stale emergency buttons | Not run |
| Overlay/PiP attachment failure in debugger | Home fallback is attempted, health fails, error type appears in diagnostics, next attachment can retry | Not run |
| Leave while storage writes fail | Home action still works; statistics failure cannot trap the user | Not run |
| Leave after emergency duration choices appear | Pending emergency request is cancelled; detached buttons cannot grant access | Not run |
| Save during slow/failing provider call | Saving/slow/unconfirmed feedback; changes remain ordered and are not silently replayed | Not run |
| Terminate enforcement process, then reconnect | UI stays responsive, cached protection expires, connection and app list recover | Not run |
| Same-key signed update and reboot | Selected apps, schedules, budgets, delayed changes, and active focus lock survive | Not run |
| Corrupt/lost state on debug build | Last known protected apps retained; damaged settings shown; no automatic overwrite with defaults | Not run |
| Copy diagnostics | Report contains versions, health and event/error types; no app lists, schedules, usage history or screen content | Not run |
| Normal/large text and screen reader | Status, saving feedback, settings and emergency controls remain readable/reachable | Not run |
| Per-app cap during window/emergency | Visible use counts, independent caps block at expiry; emergency cannot bypass the cap | Not run |
| Cap across reset/restart | Configured reset refills allowances; ordinary restart retains saved counters; record any unsaved seconds after abrupt kill | Not run |
| Split-screen/PiP app limits | Each visible allowed protected app accrues usage; cap blocks/cover applies; screen-off time is excluded | Not run |
| Group create/edit/rename/delete | Membership survives restart; deleting group preserves protection; protect/unprotect all respects delays | Not run |
| Increase/remove cap after trial | Pending change appears, survives restart, can be cancelled, applies after 24 hours | Not run |
| Session-ending reminders | One brief reminder near each deadline; Settings toggle disables reminders without extending access | Not run |
| Add/resize/tap status widget | Window state (open/partly/blocked/lock), live countdown to close/open, emergency ring, pools line, reward line; no check age; tap opens app; "Not protected" when unhealthy | Not run |
| Per-app schedules | Scoped window overrides shared for that app; other apps use shared; block screen and Home name the app; adding time waits 24h after trial | Not run |
| Budget pools | Pooled app spends only its pool; wait level rises per pool; reset refills; raising waits 24h, lowering applies at once; overlapping apps rejected with a message | Not run |
| Cooldown | After a session ends, block screen shows "Emergency access in m:ss" then the button returns; Home card counts down; reboot does not escape it; 0 disables | Not run |
| Scheduled focus lock | Locks inside a window and while protection is off; unlocks at the end; touching locks merge; adding immediate, removing waits 24h; emergency still works | Not run |
| Emergency notification | While blocked: Emergency access → wait countdown → 1/2/5 min buttons; Leave/screen-off cancels; denied notifications leave the block screen flow unchanged | Not run |
| Stats nudges and streaks | This week comparison, per-app lines, emergency-free/no-open streaks, longest gap between opens this week; days counted from activation | Not run |
| Upgrade from previous signed build (state v3 → v4) | Settings, windows, limits, pools (none), locks (none) and budgets survive; selected apps still blocked | Not run |
| All five themes | App, block screen, emergency sheet, and widget match; selection survives restart; controls work at 1.3x text | Not run |
| 100 launches and a week of use | At least 95 blocked within 500 ms; no ANRs/crashes; record battery comparison with protection off/on | Not run |

Run the matrix on API 29 and representative recent Android releases/manufacturers. Record failures and
limitations instead of marking a device supported based only on compilation.

## Cannot be prevented
Disabling the service, force stop (also removes the hourly warning), clearing data, uninstalling,
safe mode, another device, websites. A clock moved forward around an offline reboot. Manufacturer
background limits. Audio in picture-in-picture keeps playing. Vendor menu advice is unverified.


## Round 2 checks on a phone
1. Setup step 2: search box visible at the top, typing filters, keyboard does not cover it, Continue stays visible.
2. Cold start to first screen feels quick; the app list fills in a moment later.
3. Schedule, Edit: both time wheels scroll smoothly, flick settles on a row, saved times are what the wheels show.
4. Home, Restrict me now, 15 min: a protected app is blocked at once, even inside a window. Leave works. Reboot:
   still locked. The countdown on Home and on the block screen agree to the second.
5. Block screen shows a Stoic quote with author and source, a different one on most blocks. Settings > Stoic quotes
   off: the next block shows "Why are you here?" instead. At 1.3x font size the quote scrolls, buttons stay reachable.
6. Countdowns on Home tick each second; when one reaches zero the screen updates by itself.
