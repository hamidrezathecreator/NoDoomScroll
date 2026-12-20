# NoDoomScroll: Version 1 Build Specification

**Platform:** Android (minSdk 29, targetSdk 36 or the current Google Play requirement, if higher)
**UI:** Python + Kivy (KivyMD where useful)
**Enforcement:** Java
**Bridge:** Pyjnius
**Build:** Buildozer / python-for-android
**Network:** none. The app works fully offline, with no account, backend or analytics.

## 0. Instructions to the builder

1. Build one phase at a time, in the order in section 13. Do not start a phase until the previous one meets its exit criteria.
2. After each phase, stop and report what was built, what was tested, on which device or emulator, and what failed.
3. Never describe something as tested on a device unless it was. List the manual checks the owner must run.
4. If Android or the build tools make a requirement impossible, say so and propose an alternative. Do not silently weaken it or fake it.
5. Use only documented Android APIs. No hidden APIs, exploits or privilege escalation.
6. Verify current Android, Google Play and python-for-android requirements before relying on them.

## 1. Product

NoDoomScroll blocks chosen apps outside scheduled access windows. A small shared daily emergency budget allows deliberate exceptions.

**Principle:** restrictions are configured when the user is rational and enforced when the user is impulsive.

**Success means** unwanted scrolling is difficult to continue. It does not mean access is impossible.

## 2. Architecture

### 2.1 Ownership

| Layer | Language | Owns |
|---|---|---|
| Interface | Python / Kivy | Screens, navigation, input, display of state |
| Bridge | Pyjnius | Calls from Python into one small Java facade |
| Enforcement | Java | Policy engine, schedules, budget ledger, database, timers, blocking screen |

**Rules**

- Java is the only place where access decisions are made and the only writer of enforcement data.
- Python sends change requests and reads state. It never writes the database or computes a decision, countdown or remaining budget itself.
- Enforcement must work when the Kivy process has never started since boot or has been killed.

### 2.2 Processes

- Run the AccessibilityService and database in a separate process (`android:process=":enforcement"`).
- The UI talks to it through a non-exported ContentProvider or bound service in that process.
- Prove that Buildozer can declare these components in phase 0.

### 2.3 Storage

Use SQLite through Android's own database classes, with transactions. Set `allowBackup="false"` so a restore cannot bring back an old budget.

## 3. Protected apps

- List launchable apps with icon, name and package name, using a `<queries>` launcher intent. Do not request `QUERY_ALL_PACKAGES`.
- Keep selections across app updates and reinstalls. Ignore uninstalled apps without deleting their setting.
- **Never blockable:** NoDoomScroll, the default dialer, Settings, the launcher, System UI and the active keyboard.
- One policy applies to all protected apps in version 1.
- **Browsers:** during setup, explain that blocking an app does not block its website. List installed browsers and let the user protect them.
- **No suggestions:** the app list shows no "Also protect" shortcuts. The user picks every app from the main list; nothing is suggested or selected automatically.

## 4. Schedules

- Any number of windows, each with start time, end time, weekdays and an enabled flag.
- A window includes its start time and excludes its end time.
- Overlapping windows combine into their union.
- A window that crosses midnight belongs to the weekday on which it starts.
- Equal start and end times are invalid.
- Windows follow local clock time. A time skipped by daylight saving is lost. A repeated time is allowed both times.
- After a time-zone change, access is allowed for 24 hours only when both the old and new zones permit it.
- Opening an app late in a window does not extend it.

## 5. Changing settings

**Changes that tighten restrictions apply immediately. Changes that loosen them apply after 24 hours.**

| Loosening (delayed) | Tightening (immediate) |
|---|---|
| Unprotect an app | Protect an app |
| Add or extend a window, or add a weekday | Remove or shorten a window |
| Raise the daily budget | Lower the daily budget |
| Change the reset time | |
| Shorten the emergency wait | Lengthen the emergency wait |
| Turn protection off | Turn protection on |

- Initial setup applies immediately, until the user first activates protection.
- **3-day trial:** for 72 hours of trusted time after first activation, blocking is active but loosening changes also apply immediately. Show the time left and when strict rules begin. The trial happens once; turning protection off and on or rebooting does not restart it.
- Show pending changes with the time they take effect. The user can cancel them.
- The 24 hours are measured with trusted time (section 7).
- A change that both tightens and loosens is split or treated as loosening.

**Focus lock (Restrict me now).** The user can block all protected apps at once for 5 minutes to 12 hours. It
tightens, so it applies immediately, works inside windows and while protection is off, cannot be cancelled or
shortened (only extended), and ends at its trusted-time deadline, including across reboot. Emergency access
still applies.

## 6. Emergency budget

- One daily allowance in minutes, shared by all protected apps. Unused time never carries over.
- From the blocking screen, the user taps **Emergency access**, completes the wait (below), then picks 1, 2 or 5 minutes, or the remainder if smaller.
- The chosen time is deducted in full, in one transaction, when the session starts.
- The session unlocks only the requested app and counts down continuously, even if the user leaves the app or locks the phone.
- One session at a time. Starting another forfeits the rest of the current one.
- A reboot ends the session. There are no refunds.
- Double taps and retries must not deduct twice.
- When the session ends, block again at once.
- The allowance resets once per budget day at the configured local reset time.

**Emergency wait**

- The levels are 10 seconds, 2 minutes and 5 minutes. The user picks the starting level (default 10 seconds).
- Each emergency session started in a budget day raises the next wait by one level, up to 5 minutes. The level returns to the chosen one at the daily reset and survives reboot.
- The blocking screen shows the countdown and keeps the screen on. Leaving or locking the phone cancels the wait. A cancelled wait deducts nothing and does not raise the level.

## 6A. Baseline and measurement

- **Baseline week:** before first activation, offer 7 days of observation with no blocking. The user may skip it. Record openings and foreground time for the selected apps.
- **After activation:** record openings, time, blocked attempts, **Leave** choices, emergency requests, cancelled waits and emergency sessions.
- Keep daily totals for at least 90 days, on the device only.
- Show a weekly comparison with the baseline for at least the first six weeks. If there is no baseline, say so and compare with the first week.
- Count substitutes as well as the original app, so shifted use is visible.
- Do not claim that the app improves mental health.

## 7. Trusted time

- Measure durations with `SystemClock.elapsedRealtime()`.
- Store a wall-clock and monotonic anchor. Within one boot, derive the time from the anchor, so manual clock changes have no effect. Accept clock corrections when automatic network time is on.
- After a reboot, never accept a time earlier than the last stored time.
- A budget day that has already received its allowance never receives it again.
- **Known limitation:** offline, a clock moved forward before or during a reboot cannot be reliably detected. State this in diagnostics.

## 8. Policy engine

A single Java class with no Android UI dependencies, so it can be unit tested. Inputs: package name, trusted time, time zone, settings, budget and active session.

Decisions:

- `ALLOWED_NOT_PROTECTED`
- `ALLOWED_SCHEDULED`
- `ALLOWED_EMERGENCY`
- `BLOCKED_OUTSIDE_WINDOW`
- `BLOCKED_BUDGET_EXHAUSTED` (blocked, with no emergency option)

If stored state is unreadable or invalid, block the last known protected apps, offer no emergency access and report the fault.

## 9. Enforcement

### 9.1 AccessibilityService

- Detect which packages have visible windows and evaluate each.
- Request only the capabilities needed for that. Never read, store or log screen text or input.
- Do not set `isAccessibilityTool`.
- Re-evaluate on window changes, screen on, unlock, window end, session end, clock change and time-zone change. Do not rely on one timer surviving device sleep.
- Cover split-screen and picture-in-picture views of blocked apps. Report in phase 0 if this is not feasible.

### 9.2 Blocking screen

Native Java, drawn with `TYPE_ACCESSIBILITY_OVERLAY`, which needs no separate overlay permission. Do not request `SYSTEM_ALERT_WINDOW`.

It shows:

- NoDoomScroll branding
- A headline, rotating between **STOP. WHY ARE YOU HERE?**, **IS THIS WHAT YOU MEANT TO DO?** and **WHAT WERE YOU ABOUT TO DO?** so the same screen is not shown every time
- How many times this app was blocked today
- The blocked app's name and icon
- Why it is blocked and when the next window starts
- Remaining emergency budget
- **Leave** (primary button, goes Home)
- **Emergency access** (secondary, only when budget remains)

Follow section 11. High contrast, large type, no decorative animation, feed, quotes or other engagement features. Back and accidental touches must not dismiss it.

### 9.3 Setup and health

- Before opening Accessibility settings, show a separate, prominent disclosure of what the service does and what data it accesses. Require affirmative consent.
- Explain how to allow restricted settings for sideloaded installs.
- Show **Protected** only when the service is enabled, connected and able to read the database.
- Otherwise show what is broken and how to fix it, and notify the user where Android allows it.
- Detect Android Advanced Protection where the API exists and explain that it prevents this app's blocking from working.
- Handle notification permission being denied.
- After reboot and app update, reconcile time and session state.

### 9.4 Limits to disclose

A user can disable the service, force-stop the app, clear its data, uninstall it, use safe mode, or use another device or website. Some manufacturers also stop background services. The app must say this plainly during setup and must never claim access is impossible.

## 10. Interface (Kivy)

- **Dashboard:** protection status, protected app count, next window, remaining budget, pending changes.
- **Apps:** icon, name, package and protection toggle.
- **Schedule:** window list, weekday and time editing, enable toggle, weekly overview.
- **Budget:** allowance, emergency wait, reset time, remaining time, session history.
- **Statistics:** daily and weekly views of the measures in section 6A, compared with the baseline, recorded by the enforcement service.
- **Health:** service status, permissions, database, known limitations and diagnostics.

Count one blocked attempt per interruption, not per system event.

## 11. Visual design

**Direction:** calm, modern and serious. Dark by default, with a light theme. One accent colour, generous space, large numbers, no confetti and no medal, star or other streak artwork. The emergency-free streak is a gamified number and a progress bar to the next goal, never capped, and it is always the last item on Home and Stats.

### 11.1 Design tokens

Define these once and use them in both Kivy and the Java blocking screen.

| Token | Dark | Light |
|---|---|---|
| Background | `#0E0F13` | `#F6F6F4` |
| Surface | `#181A20` | `#FFFFFF` |
| Raised surface | `#22252D` | `#ECECE8` |
| Primary text | `#F4F5F7` | `#15171C` |
| Secondary text | `#A3A8B5` | `#565B66` |
| Accent | `#FF5A36` | `#B83216` |
| Text on accent | `#0E0F13` | `#FFFFFF` |
| Success | `#3DD68C` | `#13784A` |
| Warning | `#FFB84D` | `#8A5300` |
| Error | `#FF6B78` | `#B4232F` |

- **Type:** Inter, bundled with its licence. Sizes: 40 sp display, 24 sp title, 18 sp section, 16 sp body, 13 sp caption. Tabular digits for timers.
- **Spacing:** 4, 8, 12, 16, 24 and 32 dp.
- **Shape:** 20 dp card corners, 14 dp button corners, full pills for chips.
- **Depth:** separate surfaces by tone, not heavy shadows.
- **Icons:** one rounded outline set.
- **Motion:** 150 to 250 ms ease-out. Respect the system setting that removes animations.

### 11.2 Components

Primary, secondary and text buttons; status card; app row with switch; schedule card with weekday chips; budget ring; 24-hour timeline; bar chart; bottom sheet; pending-change banner; empty, loading and error states.

Do not ship default-looking KivyMD widgets. Style every component with the tokens.

### 11.3 Screens

Bottom navigation: **Home, Apps, Schedule, Stats, Settings**.

- **Home:** status card (green Protected or red Not protected, with a Fix button), a large budget ring showing time left, a countdown to the next window, today's 24-hour timeline and pending changes.
- **Apps:** search field, protected apps first, then all apps. Icon, name, small package name and switch.
- **Schedule:** weekly overview on top, window cards below, add button. Editing opens a bottom sheet with time pickers and weekday chips.
- **Stats:** day and week toggle, comparison with the baseline, protected-app time, Leave versus Emergency choices, with simple bar charts.
- **Settings:** emergency budget, reset time, theme, health and diagnostics, limitations, privacy.
- **Onboarding:** welcome, choose apps (with substitute suggestions), set windows, set budget and emergency wait, accessibility disclosure, enable service, verify, start the baseline week or activate now. One task per screen with a progress indicator.
- **Blocking screen:** full screen in the dark theme. App icon, large rotating headline, today's attempt count, reason, next window, remaining budget. A full-width **Leave** button near the bottom, with **Emergency access** as a quiet text button below it. The wait countdown replaces the emergency button, then duration choices open in a bottom sheet.

### 11.4 Quality bar

- Touch targets at least 48 dp.
- Text contrast at least 4.5:1.
- Status is never shown by colour alone.
- Layouts work at 360 dp width and 1.3x font scale.
- Smooth scrolling on a mid-range phone, including a list of 200 apps.

## 12. Build and release

- Commit `buildozer.spec` and pin Python, Kivy, KivyMD, python-for-android, SDK and NDK versions.
- All native libraries must support 16 KB memory pages. Check the release build automatically.
- Document every SDK and Gradle dependency.
- For Google Play: complete the AccessibilityService declaration, disclosure video, data safety form and privacy policy.
- Outside Google Play: register the developer and package under Android developer verification.
- Protect exported components. Export only what Android requires.

## 13. Phases

Give the builder this whole document, then one phase prompt at a time.

### Phase 0: Feasibility

**Scope:** Buildozer project, Java AccessibilityService in its own process, one hardcoded blocked app, a plain blocking screen, an empty Kivy app.

**Exit criteria:** blocking works on a real phone after the UI process is killed and after reboot. The release build passes the 16 KB check. Split-screen and picture-in-picture feasibility is reported.

> **Prompt:** Read the whole specification. Build Phase 0 only. Prove that the Java enforcement process works without Kivy. Report results and blockers, then stop.

### Phase 1: Policy engine and data

**Scope:** sections 4 to 8: database, schedules, delayed changes, 3-day trial, budget ledger, emergency wait, measurement storage, trusted time, policy engine.

**Exit criteria:** unit tests pass for every rule in those sections.

> **Prompt:** Build Phase 1 only, in Java, with unit tests. No UI work. List every rule and the test that covers it, then stop.

### Phase 2: Enforcement

**Scope:** sections 3 and 9: app discovery, protected list, detection, functional blocking screen, emergency waits and sessions, baseline observation, event recording, expiry, health states, bridge to Python.

**Exit criteria:** the block appears within 500 ms of detection in 95 of 100 launches. Apps already open are blocked when access ends.

> **Prompt:** Build Phase 2 only. Connect the Phase 1 engine to real enforcement. Keep the visuals basic. Report device test results, then stop.

### Phase 3: Design system and interface

**Scope:** sections 10 and 11: tokens, components, all screens, onboarding, consent, styled blocking screen.

**Exit criteria:** screenshots of every screen in both themes meet section 11. A new user can finish onboarding without help.

> **Prompt:** Build Phase 3 only. Create the tokens and components first and show me screenshots for approval. Then build the screens without changing enforcement behaviour.

### Phase 4: Reliability

**Scope:** recovery, health notifications, statistics and baseline comparison, manufacturer restrictions.

**Exit criteria:** the test matrix in section 14 is recorded, including what was not tested.

> **Prompt:** Build Phase 4 only. Try to break enforcement, fix what you can, document what you cannot, then stop.

### Phase 5: Release

**Scope:** section 12: performance, packaging, policy documents.

**Exit criteria:** signed AAB and APK, 16 KB check passed, release documents complete, section 16 satisfied.

> **Prompt:** Build Phase 5 only. Add no new features. Prepare the release and give me a checklist of actions I must do myself.

## 14. Tests

**Scheduling:** overlaps, midnight crossing, weekdays, daylight saving, time-zone change, reboot inside a window.

**Budget:** partial use, exhaustion, several apps, double tap, sleep, process death, reboot, clock moved back and forward, daily reset.

**Trial and wait:** trial end, no second trial, clock change during the trial, wait levels, cancelled wait, reset and reboot.

**Measurement:** baseline does not block, skipped baseline, Leave and Emergency counts, daily rollover.

**Delayed changes:** every row in section 5, including cancellation and reboot while pending.

**Enforcement:** launch while blocked and allowed, app open when a window ends, fast app switching, split screen, picture-in-picture, notifications, service disabled, force stop.

**Devices:** Android 10, 13, 15, 16 and 17, including a Samsung and a Xiaomi phone. Report any combination that was not tested.

## 15. Out of scope for version 1

- Device Owner or "maximum protection" mode
- Website blocking inside browsers
- Blocking only Reels inside Instagram
- Different rules for different apps
- `UsageStatsManager` integration
- Cloud sync, accounts and analytics

## 16. Done when

- Users can protect several apps and set several windows.
- Blocked apps are intercepted, including those already open when access ends.
- The shared budget cannot be refilled by closing the app or rebooting.
- Loosening changes wait 24 hours after the 3-day trial.
- The emergency wait grows with each use in a day.
- Substitute apps are suggested during setup.
- Use can be compared with a baseline week.
- Enforcement works without the Kivy process.
- Broken protection is never shown as protected.
- Known limitations are stated in the app.
- The app works without internet access.

## 17. Round 4 changes (version 0.0.3)

These amend sections 3, 4, 5, 6, 10 and 11.3:

- **Schedules per app (sections 3 and 4):** windows can be scoped to a set of apps. An app with its own
  windows follows only those; other protected apps follow the shared windows (empty scope). The week
  overview shows shared windows. "One policy applies to all protected apps" becomes "shared windows apply
  unless an app has its own".
- **Budget pools (section 6):** up to 10 disjoint named pools, each with its own daily emergency budget,
  wait level and session count. Apps not in a pool share the global budget. The daily reset refills every
  pool. Raising any protected app's effective allowance is loosening (24 h after the trial); lowering it
  applies immediately.
- **Cooldown (section 6):** after an emergency session ends, emergency access is unavailable for the
  configured cooldown (0–60 min, default 5). It is derived from the persisted session end, so reboot does
  not escape it; 0 disables it. Shorter cooldown is loosening; longer is tightening.
- **Scheduled focus lock (section 5):** recurring lock windows block every protected app inside windows
  and while protection is off; emergency access still works. Adding or extending is tightening; removing
  or shortening is loosening.
- **Widget (section 11.3):** shows window state and a live countdown, an emergency-minutes ring, pool
  minutes when pools exist, and a factual rewarding line (emergency-free streak or times walked away
  today). No check-age wording.
- **Emergency notification:** while an app is blocked, a notification can start the same emergency wait
  and then offer the same 1/2/5 minute choices; it never bypasses the wait or the budget.
- **Stats (sections 6A and 10):** calm factual weekly comparison lines, emergency-free and no-open
  streaks, and the longest gap between opens in the last 7 days. Opening timestamps are kept locally for
  90 days.
- **State:** format version 4; versions 1–3 load and migrate. Older builds cannot read version 4.
