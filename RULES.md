# Rules and tests

Numbers are spec sections. Run: javac -d out java/org/nodoomscroll/core/*.java tests/EngineTest.java && java -cp out org.nodoomscroll.core.EngineTest

- 4 start included
- 4 midnight belongs to start day
- 4 end excluded
- 4 equal start/end invalid
- 4 repeated DST hour allowed twice
- 5 added window delayed
- 5 applies after 24h
- 5 shorten is immediate
- 5 unprotect delayed
- 5 cancel
- 5 loosening delayed: ENABLE
- 5 loosening delayed: BUDGET
- 5 loosening delayed: RESET
- 5 shorter wait delayed, longer immediate
- 5 trial: loosening immediate
- 5 trial happens once
- 6 no session before wait
- 6 first wait 10s
- 6 session starts
- 6 retry charges once
- 8 emergency allowed
- 6 session is for the requested app
- 6 blocks at session end
- 6 reboot ends session
- 6 wait rises
- 6 cancel keeps level, charges nothing
- 8 exhausted
- 7 earlier day gives no refill
- 6 daily reset
- 6 wait level resets
- 3 exempt never blocked
- 8 fault blocks, no emergency
- 4 zone change needs both zones
- 4 new zone alone after 24h
- 7 manual change ignored
- 7 reboot never goes back
- 7 network time accepted
- 4 overlaps combine
- 4 closes: open window reports its end
- 4 closes: closed gives null
- 4 closes: touching windows are one
- 4 next open skips the current window
- 4 disabled window
- 4 skipped DST time is lost
- 6 remainder offered
- 5 tightening cancels pending
- 2.3 settings survive restart
- 6 budget survives restart
- 6 session survives process death
- 5 pending survives reboot
- 5 pending applies after reload
- 8 damaged state rejected

## Not verified
- Store.java (SQLite transactions, counters, 90-day pruning): compiled against API 23, never run.

## Implemented outside the engine, not run
- Storage and event recording from the service (6A).
- Fault flag and last known apps when loading fails.

## Outside the engine, run by script
- 11.4 contrast of every text/background pair, both themes: tests/contrast_test.py
- Manifest patch is idempotent, ordered correctly, Gradle level raised: tests/hook_test.py
