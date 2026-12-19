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
