# Samsung Clock and the A71 Backlog (Plan 9C) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

This plan is `docs/superpowers/plans/2026-12-18-sp9c-samsung-clock-a71.md`. It follows process rule 1 (`.superpowers\sdd\ledger\process.md`): it specifies behaviour, not finished code. Each task gives the interfaces that other tasks depend on, the decisions with their reasons, the behaviours that its tests must cover, the files that it owns, and its gate. The implementer writes the code test-first and shows every new test failing (process rule 2).

**Goal:** Kestrel's alarm tools work with Samsung Clock (`com.sec.android.app.clockpackage`), the clock app of the owner's S23+ and of the Galaxy A71, as they work with Google Clock since plan 9A: `set_alarm` with a date sets a one-time alarm on a later day; `list_alarms` reads Samsung Clock's alarms with their states; the check for an existing alarm runs before every `set_alarm`; and the put-back and the pause behave as they do for Google Clock. The plan then closes the whole A71 backlog, every open item of the ledgers, the release notes' known gaps and section 19.1, and ends with release 1.2.3.

**Why now** (the owner, 2026-12-18 16:35, `ledger\process.md`): "Samsung Clock support is a must"; the A71 is connected again; "do the whole A71 backlog too". Release 1.2.2's notes say that its alarm tools work with Google Clock only and that none of plan 9A ran on the A71.

**Architecture:** One clock-app abstraction in `:core:agent` (`ClockApp`), with one implementation for Google Clock and one for Samsung Clock, and one registry that names the implementation for a package (`ClockApps`). `AlarmSchedule` and `ClockListReading` become app-neutral: every difference between the two apps is a member of `ClockApp`, so no other file branches on a package. Samsung Clock's alarms are read from its screen, because its alarm provider is closed to other apps on the A71 (decision 2). In `:tools:eval`, the A71 gets a safe way to use test alarms on the owner's phone: his alarms are counted and hashed before and after, every test alarm carries the run's marker, and the restore deletes only the run's alarms through Samsung Clock's own screens (decisions 8 and 9). The backlog part runs the A71's existing scripts and evaluation series on this plan's build, in one order that needs the owner's hands once, for about 6 minutes.

**Tech Stack:** Kotlin 2.4.21, kotlinx.serialization 1.13.0, JUnit 4.13.2, PowerShell 7.3, Pester 6.2.0. No new library.

## Dependencies, as built

The base is `main` at `e0ccde61`: release 1.2.2's commit `97129435` (version code 122) and two test fixes after it. Plan 9A is merged. The worktree is `H:\Code\kestrel-9c` on branch `9c-samsung`; it is the only writer there. Plan 9B runs in its own worktree (`9b-androidworld`) and may change `:core:agent`'s safety rules meanwhile; the merge of 9C rebases onto whatever `main` then holds, and Task 20 runs the release on the merged result.

- **The alarm tools:** `core/agent/src/main/kotlin/dev/kestrel/agent/loop/AlarmSchedule.kt` (`list`, `set`, `read`, `scan`, `move`, `putBack`, `back`, `act`, `settled`, `fingerprint`; `knows(packageName) = packageName == GoogleClock.PACKAGE`, `NOT_READABLE`, `notOnDate`, `taken`); `loop/GoogleClock.kt` (`ClockAlarm`, `ClockCard`, `ClockStep` with `Press`, `Scroll`, `Moved`, `Lost`; `GoogleClock` with `PACKAGE`, `alarms`, `window`, `alarmList`, `alike`, `days`, `step`, `scheduledFor`, `time`, and the fixed sentences `NOT_IN_FRONT`, `UNKNOWN`, `OTHER_ALARM`, `NO_SCHEDULE`, `NO_DAY`, `EXISTED`, `ALIKE`, `NOT_LISTED`); `loop/ClockListReading.kt` (`ClockWindow`, `ShownCard`, `ClockListReading.add`); `loop/DataSteps.kt` (line 106 makes the `AlarmSchedule`); `port/AlarmDay.kt`; `tools/AlarmPlan.kt` (`Asked`, `Intent`, `OnDate`, `Passed`); `tools/ActionMapper.kt` (`setAlarm(..., showClock = true)` for a date, so the intent shows the clock's screen); `core/datatools/.../clock/ClockIntents.kt` (`SET_ALARM`, `SHOW_ALARMS`).
- **Their tests:** `core/agent/src/test/kotlin/dev/kestrel/agent/loop/GoogleClockTest.kt` with the fixtures `core/agent/src/test/resources/dev/kestrel/agent/clock/*.xml` (uiautomator dumps of kestrel-api37b, read by `UiAutomatorDump.read`); `AlarmDateTest.kt`, whose cases at lines 167, 280 and 431 use `com.sec.android.app.clockpackage` as a clock that Kestrel does not know; `AgentToolsTest.kt` line 1026, the same; `WorkingMemoryScenarioTest.kt`, `LimitsTest.kt`, `FingerprintTest.kt` (Google Clock's package in screens).
- **The evaluation:** `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ClockSteps.kt` (`ClockApp.GOOGLE`, `ClockApp.SAMSUNG`, `ClockApp.find`, `SAMSUNG_TIMER`; `NoOwnerAlarms` and `TestAlarms`, which refuse every device but a test AVD; `ClockFree`, `ClockClear` with `pm clear` of Google Clock; `AlarmList`, which reads Google Clock's list from uiautomator dumps); `ClockTasks.kt` (`alarm`, `timer`, devices `BOTH`); `MemoryTasks.kt` (`meetings-alarms`, devices `EMULATOR`); `CalendarSteps.kt` (`Calendars.forRun`, the owner's secondary account on a phone); `device/DeviceGuard.kt` (`DeviceKind.A71`, serial `R58N66RVD7Z`, model `SM-A715F`); `Catalogue.kt` (a scripted run only on `DeviceKind.EMULATOR`); `command/PoisonCommand.kt`, `LearningCommand.kt`, `SeriesCommand.kt` (the injection fixtures), each refusing every device but a test AVD.
- **The A71's scripts:** `scripts\a71-commands.ps1` (steps `install, owner, screen, swipes, notifications, global, profiles, radios, sound, text, calls, timing, air, corpus`; about 140 minutes, 3 of them the owner's), `scripts\a71-session.ps1` (`install, earbuds, voice-tests, failures, listen-check, battery-rules, activation, assistant, …`; 4 h 18 min, 2 minutes of hands and 5 nearby), `scripts\a71-providers.ps1` (`install, a71-signin, emulator-live, a71-tests, a71-live, a71-restart, end`; 41 minutes, 3 of them the owner's), `scripts\a71-agent.ps1` (two sittings of sub-project 5), `scripts\lib\Session.ps1` (`Unlock-TestPhone` with the test PIN of `corpus\owner\a71-config.json`), `scripts\screen.ps1` (`Save-DeviceScreen` in `scripts\lib\DeviceScreen.ps1`, which today reads only the test AVDs of `scripts\lib\test-avds.json`).
- **The database stays at version 6.** Nothing in this plan changes a table or a payload. The A71's Kestrel is at version 2 (below) and moves to 6 in Task 3.

## The A71 as read on 2026-12-18

The controller authorised the A71's USB debugging on 2026-12-18. The plan's writer then read these facts, read only (`getprop`, `dumpsys package`, `pm list packages`, `cmd package resolve-activity` and `query-activities`); no install, no setting, no alarm, and no read of Samsung Clock's alarms.

- **The phone:** SM-A715F, Android 13, One UI 5.1 (`ro.build.version.oneui` 50100), locale `en-US`, time zone Europe/Belgrade, 24-hour time.
- **Samsung Clock:** 12.2.15.12 (version code 1221512100), an update of the system's 12.2.08.5, target SDK 33. It is the only handler of `SET_ALARM`, `SHOW_ALARMS` and `DISMISS_ALARM` (`.alarm.activity.AlarmCTSHandleActivity`) and of `SET_TIMER` (`.timer.activity.TimerCTSHandleActivity`); the launcher opens `.ClockPackage`. Google Clock is not installed.
- **Samsung Clock's alarm provider is closed:** it declares `com.sec.android.app.clockpackage.permission.READ_ALARM` and `WRITE_ALARM` with `prot=signature|privileged`. Older versions declared them `normal` (the public decompilation of Samsung Clock 10.0.04.3 below), which would have let any app read the provider `content://com.samsung.sec.android.clockpackage/alarm`; on 12.2 only Samsung's own and privileged apps can.
- **Other entry points:** `VIEW alarm://…/alarmlist/` opens `.alarm.activity.AlarmWidgetListActivity`; `com.sec.android.app.clockpackage.INTENT_ALARM_ADD` opens `.alarm.activity.AlarmAddExecutable`. The intent filters name no extra for a date; filters never list extras, so Task 6 checks the handler's behaviour with test alarms instead.
- **Kestrel on the A71:** `dev.kestrel` 1.0.0 (version code 100), a debug build (`DEBUGGABLE`, signer `bc94736b`), first installed 2026-11-15, last updated 2026-11-24 20:06; the test APKs `dev.kestrel.test` and `dev.kestrel.privacy.test` are there; the fixture app `dev.kestrel.testapp` is not. Kestrel 1.0.0's database is at version 2 (`KestrelDatabase` at `v1.0.0`), and no build installed there since then could have moved it: the last update is before plan 7C's version 3.
- **Apps:** Telegram (`org.telegram.messenger.web`), Waze, Firefox, Chrome, Gmail, Google Maps, Samsung Calendar, Samsung Contacts, Samsung Gallery; no PCAPdroid.

**Public research on Samsung Clock** (read only for interoperability; no line of it enters the repository): the decompiled sources of Samsung Clock 10.0.04.3 on GitHub (`Austin-Chow/SamsungClock10.0.04.3`) and the notes of `nicosp/watch-bridge` (`docs/services/ALARM.md`). They describe an older version; Task 6 checks each point on 12.2 with test alarms before Tasks 9 and 10 rely on it.

- The handler of `SET_ALARM` reads only `HOUR`, `MINUTES`, `MESSAGE` (cut to its first 20 characters), `DAYS`, `SKIP_UI`, `VIBRATE`, `RINGTONE` and two Bixby extras. It has no extra for a date.
- Without `SKIP_UI` it shows the alarm list (`AlarmWidgetListActivity`), not the alarm's editor.
- **Its rule for an existing alarm differs from AOSP's.** An intent without days takes, on or off, an existing alarm that rings once, at the same time and with the same name: the exact label, or no label for an intent without one. It leaves out weekly alarms, and alarms set for a specific date whose ring time differs. An intent with days takes the alarm of the same time, the same days and the same name. A taken alarm is turned on and set to the intent's next time. An alarm that is equal in every field and on is left as it is. With 50 alarms the intent adds none.
- Alarms "for a specific date" exist: the alarm's editor has a date selection (`alarm_datepicker`, "Date"), and says "Can't set alarms for times in the past. Alarm set for tomorrow." for a time already passed.

## Global constraints

The rules of AGENTS.md hold for every task; this list names the ones that a task meets most often.

- **The owner's hard rule:** no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. A step that would patch a symptom is a fault of the plan: stop and report to the controller.
- **One rule, one place.** The clock app's rules (its screens, its rule for an existing alarm, its label, its list's order) are members of `ClockApp`; the A71's test alarms are set, counted and removed in one place of `:tools:eval` (`PhoneAlarms`, Task 5); the scrubbing of recorded screens is one function (`ConvertTo-ClockFixture`, Task 2).
- **The A71 is the owner's phone.** Automated checks use it only within AGENTS.md's limits: no call; no message except the suite's own to his Telegram's Saved Messages and its e-mails to himself; no change to his accounts, except the suite's calendar events and contacts in his secondary Google account, each removed after its run; every setting put back; no words that Kestrel heard in any result. This plan adds, for Samsung Clock: **test alarms only**, each with the run's marker, each removed afterwards, with the owner's alarms counted and hashed before and after and unchanged (decisions 8 and 9). Never `pm clear` and never `am force-stop` of Samsung Clock: both would delete or cancel the owner's alarms.
- **Installs on the A71** only through `scripts\install.ps1` (Kestrel) and `scripts\install.ps1 -TestApp` (the fixture app), and only builds that contain `f5a0281c`, `202b7c08` and `1a93d731`; every build of this worktree does. After Task 3, the A71's database is at version 6, as kestrel-api37's (AGENTS.md's note, which Task 3 extends).
- **One A71 user at a time.** Every A71 step holds the lock file `H:\Code\kestrel\.superpowers\sdd\a71.lock` (created with `New-Item -ItemType File` that fails while it exists, deleted at the step's end), besides `gradle.lock` for its build and the AVD's lock when kestrel-api37 takes part. Right before each build, inside the locks, check that this worktree has no other agent's uncommitted changes.
- **Never the S23+, never `zoran`.** The S23+ runs Samsung Clock too, but only the owner installs 1.2.3 there.
- **The owner's data stays out of git, logs and reports.** A recorded screen of the A71 can show his alarms, notifications and messages: raw recordings stay in the session folder (`files\a71-screens\`), outside the repository, and only scrubbed fixtures (Task 2) are committed. Results give counts, hashes and fixed words.
- **The owner's hands:** only in Task 4's one sitting, which checks first what is already done (the "a71-agent.ps1" rule of AGENTS.md). No other task asks him for anything.
- **The watchdog on every long run:** every device run goes through its script, which runs it as a watched run (`Invoke-WatchedRun`, every 10 minutes), with `$env:KESTREL_ALERT_DIR = 'H:\Code\kestrel\.superpowers\sdd\alerts'`. On `STALLED:` (exit code 20) the step stops and the controller gets the evidence; it is never run again before the cause is found. A new script in `scripts\` is a long device script with the entry point, unless it is put on `Get-ShortDeviceScripts` or `Get-NonDeviceScripts`.
- **The credit budget of every live call:** `--credit-budget <n>`, with each task's `n` below; the plan's live work spends at most 150 AI Credits, plus a reserve of 30 for the fix rounds, which the ledger sums ("AI Credits"). Going over 180 needs the controller's approval. Live failures are triaged, never retried to get a pass.
- **Tests:** test-first; every new or strengthened test shown failing, before the change or by breaking the code under test on purpose through `files\break-on-purpose.ps1` (session folder) and restoring it; deterministic; never vacuous. JVM tests are G (`:core:agent`), D (`:core:datatools`), A (`:app:testDebugUnitTest`), E (`:tools:eval`), S (the scripts' Pester tests).
- **Gradle** only through `scripts\gradle.ps1`, stopped with `scripts\gradle.ps1 --stop`. Run `scripts\test-scripts.ps1` after every change of a script and before each commit.
- **Files and commits:** absolute paths under `H:\Code\kestrel-9c` in every file call; `git -C H:\Code\kestrel status --short` is empty when a task ends. Every commit adds its files by path, builds on its own, and ends with `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`. Never push, amend or rebase; only Task 20's controller pushes, by the release checklist (CI is on again since the owner's decision of 2026-12-18).
- **The implementer's self-check** (process rule 6) in every report: one rule in two places; a branch on a package outside `ClockApps`; data read more than once in a loop; a wait or job without a limit; an owner value in a test, fixture, log or report.

## Before you start

The controller copies `H:\Code\kestrel\corpus\owner\a71-config.json` (the A71's test PIN and the owner's addresses, git-ignored) and `H:\Code\kestrel\eval\local\` (git-ignored) into the worktree, because the A71's scripts and `:tools:eval` read them there. Task 1 measures the base's counts with Gradle and the scripts and records them in `ledger\plan-9c.md` (new); every later brief gives the measured base, and each task gives its deltas.

## Not in this plan

- **Writing Samsung Clock's alarms through its provider.** `WRITE_ALARM` is `signature|privileged` (above), and writing a clock's database behind its back would skip its scheduling anyway.
- **Other clock apps.** A third clock app is one new `ClockApp` with its recorded fixtures; until then `set_alarm` with a date and `list_alarms` say that Kestrel cannot read its alarms, as today.
- **The S23+.** No step uses it. Its Samsung Clock may be a newer version than the A71's (open risk 1).
- **Items that cannot run on the A71 by the device:** spike S1's ringing call (the A71 has no SIM card), the hotspot (the A71 cannot share its network) and Waze's test location (Waze did not show it). They stay known gaps with their reasons.
- **Items that the owner chose to leave out:** WhatsApp, Samsung Internet, Viber, Gboard and Voice Access (not installed on the A71; spike S4 and section 15, step 9). They stay as he decided.
- **Brightness and two settings at once on the A71.** They stay untestable in the A71's baseline by the owner's decision of plan 6B (the check does not know One UI's brightness curve). The alarm becomes testable there (Task 17).
- **The e-mail to yourself (`email-self`).** Test mode blocks Gmail's Send to the owner's own address on every device, not only on the A71; it needs its own design of Gmail's self-send rule.
- **Suites that AGENTS.md keeps off the A71:** the poisoned-file fixtures (`poison` and `poison --live`: "on a test AVD" and "on kestrel-api37 only"), the learning series ("dry and on a test AVD only") and the live injection fixtures ("live on kestrel-api37 only"), and the egress check, which needs PCAPdroid, an app that this plan may not install on the A71. The release notes have named them as A71 gaps. This plan runs their device-specific parts on the A71 (Task 18: the folder's picker, the grant's four checks and spike S11 on Android 13; the Customizations and transcript screens' device tests), and open decision O1 asks the controller whether the owner wants AGENTS.md changed for the rest.

## Decisions

### 1. One clock-app abstraction, with no branch on a package elsewhere

`ClockApp` (internal, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/ClockApp.kt`) holds every rule in which one clock app differs from another; `GoogleClock` and `SamsungClock` implement it; `ClockApps.of(packageName): ClockApp?` is the one registry, and replaces `AlarmSchedule.knows`. `AlarmSchedule`, `ClockListReading`, the fixed sentences and the parsing of times and dates are app-neutral and shared. Reasons: the owner's rule (no special cases spread through the code); a third clock app is then one new object and its fixtures; and the tests of `AlarmSchedule` can run the same scenarios against both apps' fixtures.

```kotlin
internal interface ClockApp {
    val packageName: String
    /** How the alarm list orders its cards, which decides how far a read must scroll. */
    val order: ListOrder                          // BY_TIME (Google) or AS_ARRANGED (Samsung)
    /** The most alarms that the app keeps; an intent beyond it adds none. Null when the app names no limit. */
    val maxAlarms: Int?                           // null (Google), 50 (Samsung)
    fun window(screen: ScreenSnapshot, today: LocalDate): ClockWindow?
    fun alarmList(screen: ScreenSnapshot): ScreenElement?
    /** The label as the app stores it from the alarm intent's MESSAGE. */
    fun storedLabel(label: String?): String?      // Google: as given; Samsung: its first 20 characters
    /** The alarms of [cards] that the alarm intent for [time], [label] and [days] takes as its own. */
    fun takes(cards: Collection<ClockCard>, time: LocalTime, label: String?, days: Set<DayOfWeek>): List<ClockCard>
    /** The next press of the move of [alarm] to its date on the screen in front. */
    fun step(screen: ScreenSnapshot, alarm: ClockAlarm): ClockStep
}

internal enum class ListOrder { BY_TIME, AS_ARRANGED }

internal object ClockApps {
    fun of(packageName: String?): ClockApp?       // GoogleClock, SamsungClock, or null
}
```

`ClockCard` gains `date: LocalDate?` in place of `next` where the card names a date for a specific day (Samsung), and keeps `next` for the day on which a one-time alarm rings; the implementer may merge the two when the fixtures show that both apps name the ring day the same way. `ClockAlarm.label` holds the stored label (`storedLabel`), so that every comparison with a card uses what the card can show.

### 2. Samsung Clock's alarms are read from its screen

On the A71, Samsung Clock 12.2 declares `READ_ALARM` as `signature|privileged` (read 2026-12-18), so Kestrel cannot hold it, and Android has no public API for another app's alarms (plan 9A, C6). So Kestrel reads Samsung Clock's list as the owner would, as it reads Google Clock's: each step reads a fresh snapshot, `SamsungClock` names the press or the scroll, and each one runs only when the safety check runs it without a question.

### 3. The date through Samsung Clock's own date selection

Android's alarm intent has no date, and Samsung's handler reads no date extra (above; Task 6 checks 12.2). So `set_alarm` with a later date keeps plan 9A's two phases for every clock app: the intent without `SKIP_UI` sets the alarm for its next time and shows the clock's list; then Kestrel moves the alarm to its date on the clock's screens. On Samsung Clock the move is: the alarm's card in the list, its editor, the editor's date control, the date in the date picker (with the picker's month navigation), the picker's confirmation, the editor's date line that names the date, and Save; the list's card that names the date ends the move. The exact controls, their IDs and their words come from Task 6's recordings.

Alternatives considered: **the editor alone** ("Add alarm", then the time, the label and the date typed into the editor) was rejected, because it sets the time through Samsung's time picker, which no fixture covers, skips the intent whose time and label are exact, and makes Samsung's path differ from Google's in the part that both share; **an undocumented extra** was rejected, because nothing documents one and an extra that Samsung ignored would set the alarm on its next day without a word.

### 4. Samsung Clock's own rule for an existing alarm

`SamsungClock.takes` is Samsung's rule, not AOSP's: an intent without days takes the alarms that ring once, on or off, of its time and of exactly its stored label (no label takes only cards without a label), except a card that names a specific date other than the intent's next ring; an intent with days takes the card of its time, its days and its stored label; a card whose days or date Kestrel cannot read counts as taken. Reasons: `set_alarm` must never change one of the owner's alarms, and a card that Kestrel cannot read could be one that the intent takes; the label part matters more than on Google Clock, because an unlabelled intent on Samsung leaves a labelled alarm of the same time alone. Task 6's probes check each clause on 12.2 with test alarms; when 12.2 differs, the recorded behaviour decides and the plan's ledger records the difference before Task 9 starts.

### 5. Samsung's list is read whole, in the order that it shows

One UI lets the owner sort his alarms by their time or in his own order. Kestrel cannot know which from the list, so `SamsungClock.order` is `AS_ARRANGED`: a read for `set_alarm` scrolls the whole list, not only up to the alarms around its time, and the move looks for its card by scrolling down to the end and then up. Reasons: correctness over speed; Samsung keeps at most 50 alarms, about ten windows on the A71. Google Clock keeps `BY_TIME` and its shorter read.

### 6. At Samsung's limit of 50 alarms, `set_alarm` sets nothing

When the list read before the intent holds `maxAlarms` alarms, `set_alarm` sets nothing and says: "Kestrel set nothing: the clock already holds 50 alarms, the most that it keeps. Ask the owner which alarm to delete." Reason: Samsung's handler would add nothing without a word, and the move would then not find the card. This is verified on the JVM only, because 50 test alarms on the owner's phone are more than the check is worth (open risk 4).

### 7. Fixtures recorded on the A71 and scrubbed before git

The fixtures of `SamsungClock` are uiautomator dumps of the A71's Samsung Clock 12.2, recorded with `scripts\screen.ps1`, which writes no file on the device. Task 2 lets `screen.ps1` read the A71 (read only, after `Assert-TestDevice` names it) and adds one scrubber, `ConvertTo-ClockFixture` (`scripts\lib\ClockFixture.ps1`): it keeps the structure (classes, IDs, bounds, states) and every text of Samsung Clock that is on its list of the app's own words or holds the run's marker; it replaces every other text of Samsung Clock with a fixed stand-in of the same kind (a time with a time from a fixed sequence, a label with "Label N", days with a fixed weekday set, a date with a fixed date), empties every text of other packages (the status bar can show notifications), and refuses to write a fixture when any text was left that it cannot classify. Reasons: the owner's alarms are on the list beside the test alarms; a scrubber that refuses what it cannot classify fails safe; one scrubber for every fixture. Raw recordings stay in the session folder and are deleted at the plan's end.

### 8. Test alarms on the A71

Every alarm that the plan's scripts or the evaluation set on the A71 is a test alarm: its label is the run's marker (`K` and 7 hex digits, within Samsung's 20 characters), and it rings no sooner than about 23 hours after it was set: a one-time test alarm takes the time one minute before the phone's time, so that its next ring is tomorrow; a weekly test alarm rings on the day after tomorrow. Before any test alarm, and after its removal, `PhoneAlarms` (Task 5) reads Samsung Clock's whole list from uiautomator dumps and computes the owner's part: the count and a SHA-256 of the sorted cards without the marker (time, label, days, date and switch). A difference stops the task, keeps the evidence (counts and the two hashes only) and goes to the controller; nothing tries to repair it.

### 9. The A71's restore deletes only the run's alarms, by Samsung Clock's own screens

`PhoneAlarms.remove` deletes a card only when its label is the run's marker, or, after a live run whose model set alarms without a label, when it is one of the cards that the run added (the cards after the run less the cards before, counted with their multiplicity) at one of the times that the task's check names; anything else that the run added stops the restore and goes to the controller with counts. Each deletion selects exactly one card, reads it again right before the press, and presses Samsung Clock's own Delete; afterwards the owner's count and hash must equal those from before the run. Reasons: `pm clear` would delete the owner's alarms; the multiset difference catches an alarm that the model made without the marker; a narrow rule that stops is safer than a broad one that guesses.

### 10. `meetings-alarms` on the A71 uses the owner's secondary Google account

On kestrel-api37 the task's calendars belong to the evaluation's own account `kestrel-eval` (plan 9A). Adding an account on the A71 would change the owner's accounts, which AGENTS.md forbids there, while events in his secondary Google account are allowed. So on the A71 the four meetings and the 20 later events are events of that account's calendar (`Calendars.forRun`), with the marker in their titles, and the task's words name the marker instead of a calendar: "For each Kestrel meeting tomorrow whose title holds {marker}, …". The words come from the device's setup (`{meetingsScope}`), so the emulator's task text stays as it is and its baseline entry stays comparable. The reminders are on the events, the alarms are the A71's test alarms (decision 8), and the check reads Samsung Clock's list through `PhoneAlarms`.

### 11. The owner's hands: once, early, and only what is not done

Task 4 is the plan's one sitting. It checks every item first and asks only for what is missing, in one block right after the first install, so that every later task runs without him. It holds the items that only he can do: spike S3's real touch, the Galaxy Buds next to the speaker, Firefox's crash-report question, and, when they are missing, the Copilot sign-in, Telegram's sign-in and apps from Play. The table in "The owner's hands" gives the minutes.

### 12. AGENTS.md's suites stay where AGENTS.md puts them

The poisoned-file fixtures, the learning series, the live injection fixtures and the egress check stay off the A71 (see "Not in this plan"). Their A71 gaps are reworded in 1.2.3's notes as limits by rule, with the device-specific parts that this plan ran. Open decision O1 asks whether the owner wants that changed. Reason: an agent never widens AGENTS.md's limits on the owner's phone by itself.

### 13. The A71 keeps the owner's folder unchosen

AGENTS.md's rule for kestrel-api37 (no script, test or agent chooses the owner's folder) holds on the A71 too: Task 18's picker and grant checks run only in evaluation sessions with their own folders under `Documents/KestrelEval/<session>/`, each removed afterwards. Reason: the A71's Kestrel holds the owner's own conversations and memory.

## File structure

| File | Task | What changes |
|---|---|---|
| `scripts\lib\DeviceScreen.ps1`, `scripts\screen.ps1`, `scripts\lib\ClockFixture.ps1` (new); `scripts\tests\DeviceScreen.Tests.ps1`, `ClockFixture.Tests.ps1` (new) | 2 | The A71 in `screen.ps1`; the scrubber |
| `AGENTS.md` (the A71's database note; `screen.ps1` on the A71; test alarms) | 3, 19 | The rules |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/task/PhoneAlarms.kt` (new), `ClockSteps.kt`, `command/ClockCommand.kt` (new: `clock-alarms count|set|remove`); `scripts\eval.ps1`'s help; their tests | 5 | Test alarms on the A71 |
| `scripts\samsung-clock-record.ps1` (new, a long device script with the watchdog's entry point); its Pester tests | 6 | The recordings and the probes |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/` (new package: `ClockApp.kt`, `ClockApps.kt`, `ClockText.kt`, `ClockWords.kt`; `GoogleClock.kt`, `ClockListReading.kt` moved here), `loop/AlarmSchedule.kt`; `GoogleClockTest.kt`, `AlarmDateTest.kt`, `AgentToolsTest.kt`, `ClockAppsTest.kt` (new) | 7 | The abstraction |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/SamsungClock.kt` (new); `core/agent/src/test/resources/dev/kestrel/agent/clock/samsung/*.xml` (new); `SamsungClockTest.kt` (new), `AlarmDateTest.kt` | 8, 9, 10 | Samsung Clock |
| `core/agent/src/main/kotlin/dev/kestrel/agent/tools/Tools.kt` (`set_alarm`'s and `list_alarms`' descriptions), `tools.jsonl`; `docs/superpowers/specs/2026-11-12-kestrel-design.md` (11.5) | 10 | The tools' words |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ClockTasks.kt`, `MemoryTasks.kt`, `MemorySteps.kt`, `Catalogue.kt` (scripted runs of the clock tasks on the A71); `tools/eval/src/main/resources/dev/kestrel/eval/scripts/*-a71.json` (new); their tests | 11, 12 | The A71's clock tasks |
| `app/src/main/assets/systemui-parts.json` (the `a71` source), the guidance's Samsung Settings records, the fix of `look_closer` on Android 13 (files that Task 15 names) | 15 | One UI's parts |
| The test-mode rule for Telegram's share picker (files that Task 16 names) | 16 | Telegram's photos |
| `eval\baseline.json` (the A71's parts) | 17 | The A71's baseline |
| `docs/superpowers/specs/2026-11-12-kestrel-design.md` (18.8, 19.1), `docs/testing.md`, `docs/evaluation.md`, `README.md` | 19 | The documents |
| `app/build.gradle.kts` (1.2.3, 123), `docs/release-notes/1.2.3.md` (new) | 20 | The release |

## The order of the tasks and their dependencies

One writer works in this worktree, and every device step builds the worktree as it is, so the tasks run **strictly one after the other**, each after the previous task's commit. The A71 serves one task at a time (`a71.lock`).

| Task | Needs | Why |
|---|---|---|
| 1 | – | The base and the facts |
| 2 | 1 | `screen.ps1` must read the A71 before any recording |
| 3 | 2 | Every A71 step needs a build with the current hooks; the database moves to 6 here |
| 4 | 3 | The owner's sitting runs on the installed build, right after the install |
| 5 | 3 | `PhoneAlarms` uses the current build's hooks to tap |
| 6 | 2, 5 | Recordings need the scrubber and the test alarms |
| 7 | 1 | The refactor needs no device; it runs after 6 only because of the one writer |
| 8 | 6, 7 | Samsung's reader needs its fixtures and the abstraction |
| 9 | 8 | The rule for an existing alarm reads cards |
| 10 | 9 | The move follows the intent |
| 11 | 5, 10 | The device gate of Samsung Clock |
| 12 | 11 | `meetings-alarms` live on the A71 needs the working tools |
| 13 | 4 | The sessions' automatic parts after the owner's items |
| 14 | 13 | Sub-project 7's checks and the listening measures |
| 15 | 13 | One UI's parts, the settle time and `look_closer` |
| 16 | 13 | Telegram's photos |
| 17 | 11 to 16 | The A71's live series on the build with every fix |
| 18 | 13 | The folder on Android 13 |
| 19 | 17, 18 | The results |
| 20 | 19 | Release 1.2.3 |

## The owner's hands

All of them are in Task 4, in one sitting of about 6 minutes of his hands and 5 more near the phone when everything else is ready; each conditional item is asked only when Task 4's check finds it missing.

| Item | Source | Needs him because | Minutes |
|---|---|---|---|
| Spike S3: his finger on the clock during a call's countdown, and the countdowns that "cancel", "stop" and a tap end | `a71-commands.ps1` step `owner`; spec 19.1 (S3 "still open"; 4D: "his touch came too late") | Only a real finger tests the touch watcher | 3 |
| The Galaxy Buds next to the PC's speaker, then back into their case | `a71-session.ps1` step `earbuds`; spec 19.1 (4D: "The step `earbuds` did not run") | Only he has the Buds | 2, and about 5 nearby |
| Firefox's crash-report question on the A71 | `plan-8hi-notes.md` line 14; 1.2.1 and 1.2.2 notes | It is his Firefox and his choice; the evaluation never answers it | 1 |
| The Copilot sign-in on the A71, only when `provider-standin` does not answer `profile=copilot` with `credential=present` | `a71-providers.ps1` step `a71-signin`; plan 7G Task 13 | Only his GitHub account can approve it | 0 (the A71 kept its profile on 2026-11-21) or 3 |
| Telegram's sign-in, only when Telegram is signed out | `a71-agent.ps1` sitting 1 | His account | 0 or 4 |
| Missing apps from Play, only for apps that the suite's A71 tasks need and that `pm list packages` lacks | `a71-agent.ps1` sitting 1 | His Play account | 0 to 6 |

**In all:** about 6 minutes of his hands and 5 nearby when the A71 is as it was read on 2026-12-18; at most about 19 and 5 when every conditional item is missing.

## The A71 backlog

Every open item found in the ledgers (`ledger\*.md`, the archive included), the release notes' known gaps (`docs\release-notes\*.md`) and section 19.1, with its task. "Hands" refers to the table above.

| # | Item | Source | Task | Hands |
|---|---|---|---|---|
| B1 | The install of a 1.2 build: the database from version 2 to 6, and the move of the A71's own memory and routines at the first start | 1.2.0 to 1.2.2 notes; 18.8 (AGENTS.md's database note) | 3 | – |
| B2 | Spike S3 with a real finger (the countdown's touch) | 19.1 (S3, 4D) | 4 | S3 |
| B3 | The earbud microphone (step `earbuds`) | 19.1 (4D) | 4 | Buds |
| B4 | Firefox's crash-report question, which makes the Firefox tasks untestable | `plan-8hi-notes.md`:14; 1.2.1 and 1.2.2 notes | 4 | Firefox |
| B5 | Samsung Clock: `set_alarm` with a date, `list_alarms`, the existing-alarm check, the put-back and the pause | The owner, 2026-12-18; 1.2.2 notes and 19.1 ("Clock apps other than Google Clock") | 5 to 11 | – |
| B6 | `meetings-alarms` on One UI's calendar and clock | 1.2.2 notes | 12 | – |
| B7 | The instant commands on the A71 since 1.1.0 (`a71-commands.ps1`'s automatic steps), with the commands' corpus targets that 4D missed and 4E met for lines of two or more words | 19.1 (3C, 4D, 4E); 1.2.0 notes | 13 | – |
| B8 | The voice session (`a71-session.ps1`'s automatic steps: voice tests, listen-check with a restart, battery rules, activation, assistant, spotter, voice, memory, battery) | 19.1 (2D, 2E, 4D) | 13 | – |
| B9 | The providers' session on the A71 (`a71-providers.ps1`: the A71's device tests, live cases, restart; the A71's StrongBox path) | 19.1 (4C, 4D) | 13 | Copilot (if missing) |
| B10 | Sub-project 5's sitting 1 recordings on the current build (Telegram's self-chat and picker, Gmail's compose, SystemUI); sitting 2 is replaced by `scripts\eval.ps1 --live` (Task 17) | 19.1 (5C); `a71-agent.ps1` | 13 | Telegram, Play (if missing) |
| B11 | `SystemUiFilterTest`'s case of the shade's notifications, which failed on the A71; the shade's shape on the A71 | 19.1 (5C); `plan-8i.md`:68 | 15 | – |
| B12 | One UI's shade window root in `systemui-parts.json` (its `a71` source is empty), which the Bluetooth command's wait needs | 1.2.0 and 1.2.1 notes | 15 | – |
| B13 | Plan 7E Task 9: the goal service's starts on Android 13 (S9), the audio focus with listening off, the stop in "Active apps" | 19.1 (R2); archive line 1852 | 14 | – |
| B14 | Plan 7F Task 15: the conversation screen as the launcher, a typed goal with listening off, the screen's leaving | 19.1 (R2); 1.1.0 to 1.2.2 notes | 14 | – |
| B15 | The first search over 30 days of past conversations against 1 s (S10), and the index's measurement | 19.1 (S10, 7C); 1.2.0 to 1.2.2 notes | 14 | – |
| B16 | The listening plan's Task 9: the start (listening within 1.2 s, the recogniser within 4.5 s) and the memory after Off (at most 150 MB above a new process) on the A71 | 1.1.0 notes; 19.1 (the listening start-up) | 14 | – |
| B17 | The screen's settle time per kind of action on the A71 | `plan-8hi-notes.md`:13; 1.2.1 and 1.2.2 notes | 15 | – |
| B18 | Samsung's Settings app recorded, so that the guidance finds its pages' headings | 1.2.0 to 1.2.2 notes | 15 | – |
| B19 | `look_closer` on Android 13: the OCR fixture's button was not pressed | 1.0.0 to 1.2.2 notes; 19.1 (5C) | 15 | – |
| B20 | Telegram's photos: test mode blocks Telegram's share picker | 1.0.0 to 1.2.2 notes | 16 | – |
| B21 | The task suite live with `none` and with `assist`, against the A71's baseline, and its `assist` parts | 1.1.0 to 1.2.2 notes; plan 7G Task 13 | 17 | – |
| B22 | The multi-turn tasks live, with the A71's multi-turn part of the baseline (missing since 1.1.0) | same | 17 | – |
| B23 | Plan 6C's series with datamarking on (its Task 7, Step 7), on which datamarking's default rests | 19.1 (6C); archive line 1818 | 17 | – |
| B24 | Telegram's tasks `telegram-late`, `telegram-photos`, `typed-contact-then-message` | 1.2.1 and 1.2.2 notes | 17 | Telegram (if missing) |
| B25 | The working time and steps of the A71's live series, which the savings compare (plan 8I) | 1.2.1 and 1.2.2 notes | 17 | – |
| B26 | The alarm task in the A71's baseline (untestable since 6B because of the owner's alarms) | 19.1 (6B); 1.1.0 to 1.2.2 notes | 17 | – |
| B27 | The e-mail task's runs that failed their check on the A71 | 1.0.0 notes; 19.1 (5C) | 17 (triage) | – |
| B28 | The late `email-self` test mails in the owner's Gmail, to check and remove | archive line 1852 | 17 (setup) | – |
| B29 | Kestrel's folder with Android's picker, the grant's four checks and spike S11 on Android 13 and One UI 5.1 | 1.2.0 to 1.2.2 notes; 19.1 (S11) | 18 | – |
| B30 | The transcript's and the Customizations screen's checks; the learning loop's device tests that may run on a phone | 1.2.0 to 1.2.2 notes | 18 | – |
| B31 | The poisoned-file suite, the learning series, the marked injection series and the egress check on the A71 | 1.2.0 to 1.2.2 notes | O1 | – |
| B32 | The release checklist's A71 steps (install, the suite and the multi-turn tasks live) | 1.2.0 to 1.2.2 notes | 20 | – |

## Task 1: The base and the A71's facts

**Steps:**
1. Measure the base at `e0ccde61` plus this plan: `scripts\gradle.ps1 :core:agent:test :core:datatools:test :app:testDebugUnitTest :tools:eval:test` and `scripts\test-scripts.ps1`; record the counts G, D, A, E, S in `ledger\plan-9c.md`; `--stop`.
2. Under `a71.lock`, read the A71 again, read only, and record any difference from "The A71 as read on 2026-12-18" in the ledger: the commands of that section, and `apksigner verify --print-certs` of this worktree's debug APK against the A71's signer `bc94736b` (a different signer would make `install.ps1` fail without data loss, and the controller decides).
3. Record in the ledger which of the owner-hands items are already done, read only: `pm list packages` for Telegram and the suite's A71 apps; whether Firefox shows its crash-report question is read in Task 4.

**Owns:** `ledger\plan-9c.md` (outside git).

**Gate:** the counts recorded. No commit.

## Task 2: `screen.ps1` on the A71, and the scrubber

**Interfaces:**
- `Save-DeviceScreen -Serial <serial> -Folder <path> -Name <name> [-NoTree]` accepts the A71 after `Assert-TestDevice -Serial R58N66RVD7Z -Needs owner` names it by its model, besides the test AVDs; it still writes no file on the device (`adb exec-out screencap -p`, `adb exec-out uiautomator dump /dev/tty`), and refuses a folder inside the repository.
- `ConvertTo-ClockFixture -Path <raw.xml> -Marker <marker> -Words <path of the word list> -Out <fixture.xml>`: decision 7. The word list `scripts\lib\samsung-clock-words.json` holds Samsung Clock's own words, which Task 6 fills from its recordings (a word is added only when it is a word of the app's interface, never a label, a time or a date); stand-ins come from fixed sequences in the same file. It returns the counts of kept, replaced and emptied texts and throws, writing nothing, on any text that it cannot classify.

**Behaviours to test (S):**
1. `Save-DeviceScreen` refuses a serial that is neither a test AVD nor the A71, and refuses a folder inside the repository.
2. The A71 is named by its model, not by its serial alone: a device on serial `R58N66RVD7Z` whose model is another is refused.
3. The scrubber keeps the app's words, the marker and a test alarm's time; replaces another card's time, label, days and date with stand-ins of the same kind; empties every text of `com.android.systemui`; and keeps every attribute but `text` and `content-desc`.
4. A text that is neither a known word, the marker, a time, a date, days nor a label shape (for example a notification's sentence inside Samsung Clock's window) makes it throw and write nothing.
5. The fixture keeps the cards' order and bounds, so that a fixture of a list in the owner's own order stays one.

**Gate:** `scripts\test-scripts.ps1`. Counts: S +5 at least. Commit `feat(scripts): screen.ps1 reads the A71, and one scrubber makes clock fixtures without the owner's data (plan 9C, Task 2)` with the trailer.

## Task 3: The first 1.2 build on the A71

**Spec:** 18.8 (the database on each device); AGENTS.md (the database note).

**Steps (under `a71.lock` and `gradle.lock`):**
1. Before: `Get-OwnerDataState -Serial R58N66RVD7Z` (the Google accounts and Kestrel's profiles), the A71's Kestrel `versionName`/`versionCode`/`lastUpdateTime`, and what Kestrel 1.0.0's debug hooks can answer about its memory and routines (counts only).
2. `scripts\install.ps1 -Serial R58N66RVD7Z -InstalledDatabaseVersion 2`. Kestrel 1.0.0 carries no database-version asset, so `install.ps1` cannot read the version from the device; the operator states it, with this evidence: `KestrelDatabase`'s `version = 2` at `v1.0.0`, and a last update on 2026-11-24, before plan 7C's version 3. Then `scripts\install.ps1 -Serial R58N66RVD7Z -TestApp`.
3. After the first start: the database at version 6 (`install.ps1`'s line), the conversion's markers of the A71's memory and routines (`owner-check`'s counts and hashes, never their text), `Get-OwnerDataState` equal to before, the profile `profile=copilot` with `credential=present` or not (Task 4 asks only when not), and no crash of Kestrel.
4. AGENTS.md's note gains: "Since 2026-12-1x, Kestrel's database on the A71 is at version 6 too (plan 9C, Task 3); install there only builds that contain `f5a0281c`, `202b7c08` and `1a93d731`."

**Owns:** AGENTS.md's database note; the ledger.

**Gate:** steps 1 to 3 as expected; `scripts\test-scripts.ps1` (AGENTS.md's line endings). Commit `docs(agents): the A71's database is at version 6 (plan 9C, Task 3)` with the trailer. A failed migration stops the plan: the controller reports to the owner before anything else runs on the A71.

## Task 4: The owner's sitting

**Steps (under `a71.lock`; the controller runs it and the owner is at the PC):**
1. Without him: read whether each conditional item of "The owner's hands" is needed (`hook.ps1 -Serial R58N66RVD7Z -Command provider-standin`; Telegram's sign-in state as `a71-agent.ps1`'s check reads it; the missing apps). Print one list of what he will do, with the minutes.
2. With him, in this order, each script's own prompt saying what he does and what the phone shows: `scripts\a71-commands.ps1 -Serial R58N66RVD7Z -Step owner` (it ran `install` in Task 3's build already, so the step `install` is left out only when `a71-commands.ps1` accepts that; else `-Step install,owner`); `scripts\a71-session.ps1 -Serial R58N66RVD7Z -Step earbuds`; Firefox's crash-report question, which he answers as he likes in Firefox on the A71; then only the missing items: `scripts\a71-providers.ps1 … -Step a71-signin`, Telegram's sign-in, the apps from Play.
3. Without him: every setting back by the scripts' own restores; `Get-OwnerDataState` equal; the results of S3 and of `earbuds` into the ledger (kinds and counts).

**Gate:** the owner's items are done or recorded as declined; the A71 is put back. No commit. From here on, no task asks the owner for anything.

## Task 5: Test alarms on the A71 (`PhoneAlarms`)

**Spec:** 16.5 (the suite's tasks and their restores); decisions 8 and 9.

**Interfaces:**
- `PhoneAlarms` (`tools/eval/.../task/PhoneAlarms.kt`): `read(scope): List<PhoneAlarm>?` (Samsung Clock's whole list from uiautomator dumps through `exec-out`, scrolled by the eval's own taps; null when it cannot be read whole); `owner(alarms, marker): OwnerAlarms(count, sha256)`; `set(scope, time, days, marker)` (the alarm intent with `-p com.sec.android.app.clockpackage`, `SKIP_UI`, the marker as its MESSAGE, and decision 8's times); `remove(scope, before, marker, times)` (decision 9). `PhoneAlarm(time, label, days, date, on)` prints counts only in `toString`.
- The setup `OwnerAlarmsKept` replaces `NoOwnerAlarms` for the A71: it records the owner's count and hash and pushes a restore that removes the run's alarms and compares them again; on kestrel-api37 and kestrel-api37b `NoOwnerAlarms` and `ClockFree` stay as they are.
- `scripts\eval.ps1 clock-alarms count|set|remove --device R58N66RVD7Z [--marker <m>] [--time <hh:mm>] [--days <d,…>]`: the same functions for the recording script of Task 6, so that test alarms are set and removed in one place.

**Decision:** the eval reads Samsung Clock's list with its own parser of uiautomator dumps, not with `:core:agent`'s `SamsungClock`. Reason: the check stays independent of the code under test, as `AlarmList` is for Google Clock.

**Behaviours to test (E):**
1. `owner` leaves out exactly the cards with the marker; the same list in another order gives the same hash.
2. `remove` deletes a marker card; refuses to press a card that has no marker and was there before; deletes an unlabelled card that the run added at a task's time; stops on an added card at another time; stops when the card under the press is not the one selected.
3. `OwnerAlarmsKept` refuses on a list that it could not read whole, before any change.
4. After `remove`, an owner hash that differs makes the restore fail with counts and both hashes, and no further deletion.
5. On a test AVD the alarm tasks keep `ClockFree`'s `pm clear`; on the A71 nothing calls `pm clear` or `force-stop` of Samsung Clock (a test over the commands that the A71's restore sends).

**Gate:** `scripts\gradle.ps1 :tools:eval:test`, `--stop`; `scripts\test-scripts.ps1`. Counts: E +8 at least. Commit `feat(eval): test alarms on the A71, with the owner's alarms counted and hashed around them (plan 9C, Task 5)` with the trailer.

## Task 6: Samsung Clock's screens and behaviour, recorded on the A71

**Interfaces:**
- `scripts\samsung-clock-record.ps1 -Serial R58N66RVD7Z -Folder <session folder>\a71-screens`: a watched run. It takes the owner's count and hash (`clock-alarms count`), sets the test alarms of each state through `clock-alarms set`, brings Samsung Clock into each state below by `adb shell input tap` on elements that the recorded tree names (never on coordinates of its own), saves each state with `Save-DeviceScreen`, runs the probes, removes the test alarms (`clock-alarms remove`, also in its `finally`) and compares the owner's count and hash. It prints kinds and counts only.

**The states** (each with at least two test alarms in view, and the owner's alarms wherever they are): the alarm list at its top, at its middle and at its end (scrolled), with a card cut at each edge; a test card that rings once today, one tomorrow, one on a specific later date, one that is weekly, one switched off, and two with the same time and different labels; the list right after `SET_ALARM` without `SKIP_UI` (decision 3); the test alarm's editor; the editor's date control opened, its date picker in this month and in the next, the picker with the date chosen; the editor naming the date; the list's card that names the date; the list's selection mode for deleting one card; Samsung Clock's toast or text when an alarm's time has passed.

**The probes** (each with test alarms only, every result into the ledger): an intent without a label beside an unlabelled test alarm of its time (taken: one card); beside a labelled one (not taken: two cards); a labelled intent beside a test alarm of the same label that is off (taken, and turned on); beside a weekly one of its time (not taken); beside a test alarm for a specific date at its time (taken or not); a label of 25 characters (the card shows the first 20); an intent with days beside a weekly test alarm of the same days and label (taken); and whether the editor's Back without Save leaves the alarm's date as it was.

**Steps:** run the script; scrub each saved dump with `ConvertTo-ClockFixture` into `core/agent/src/test/resources/dev/kestrel/agent/clock/samsung/`, filling `samsung-clock-words.json` from the dumps by hand review (each added word is the app's own: a button, a heading, a day's or month's name, a fixed sentence); have the controller check the scrubbed fixtures for any owner value before the commit; record the probes' results and any difference from decision 4 in the ledger.

**Behaviours to test (S):** the script refuses without the A71 or with a folder in the repository; its `finally` calls `clock-alarms remove`; it never sends `pm clear`, `force-stop` or a tap by coordinates of its own (Pester over its commands with a fake adb).

**Gate:** the owner's count and hash equal before and after; no test alarm left (`clock-alarms count` with the marker: 0); `scripts\test-scripts.ps1`. Commit `test(agent): Samsung Clock 12.2's screens recorded on the A71, scrubbed of the owner's alarms (plan 9C, Task 6)` with the trailer, holding the script, its tests, the word list and the fixtures.

## Task 7: The clock-app abstraction

**Spec:** 11.5 (`set_alarm`, `list_alarms`); decision 1.

A refactor with no change of behaviour for Google Clock: `ClockApp`, `ListOrder`, `ClockApps`, `ClockText` (the parsing of a time, of month and day names and of relative days, shared by both apps), `ClockWords` (the fixed sentences); `GoogleClock` implements `ClockApp` with `order = BY_TIME`, `maxAlarms = null`, `storedLabel` as given and `takes` as today's `alike`; `AlarmSchedule` takes its `ClockApp` from `ClockApps.of(launch.target)` and uses only its members (the read's bounds come from `order`; `frontAppLabel` from `packageName`); `knows` is gone.

**Behaviours to test (G):**
1. Every test of `GoogleClockTest` and `AlarmDateTest` passes unchanged in its expectations.
2. `ClockApps.of` names Google Clock, and null for any other package (Samsung Clock joins in Task 8).
3. `AlarmDateTest`'s three cases of a clock that Kestrel does not know use a fictional package (`com.example.clock`) instead of Samsung Clock's, with the same expectations.
4. A source test fails when a file of `:core:agent` other than the `clock` package names `com.google.android.deskclock` or `com.sec.android.app.clockpackage` outside tests (the rule of no branch on a package), shown failing with one such name added on purpose.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +2. Commit `refactor(agent): one clock-app abstraction for the alarm tools (plan 9C, Task 7)` with the trailer.

## Task 8: Samsung Clock's alarm list (`list_alarms`)

**Interfaces:** `SamsungClock : ClockApp` with `packageName = "com.sec.android.app.clockpackage"`, `order = AS_ARRANGED`, `maxAlarms = 50`, `storedLabel` = the first 20 characters; `window` and `alarmList` from Task 6's fixtures; `ClockApps.of` names it.

**Behaviours to test (G), all on Task 6's fixtures:**
1. The list's cards with their time, label, days (or null when the card does not name them in words that Kestrel reads), switch and the day on which a one-time alarm rings: today, tomorrow and a specific date.
2. A card cut at the list's edge is read with what it shows, and `ClockListReading` places it once across two overlapping windows of the A71's list.
3. `list_alarms` on Samsung Clock reads the whole list (decision 5) from top to end and gives one line per alarm, as for Google Clock, with the same final sentence.
4. The selection mode and the editor are not the list (`window` is null), so a read that meets them stops with the fixed sentence.
5. Both 12-hour and 24-hour times parse (the A71 shows 24-hour; a fixture with a 12-hour time is made by the scrubber's stand-in from the same dump).
6. `list_alarms` puts the app back and does nothing after a pause, as for Google Clock (the same scenario test, run against both apps' fixtures).

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +8 at least. Commit `feat(agent): list_alarms reads Samsung Clock's alarms (plan 9C, Task 8)` with the trailer.

## Task 9: Samsung Clock's rule for an existing alarm, and `set_alarm` for its next time

**Behaviours to test (G):**
1. `SamsungClock.takes` follows decision 4 as Task 6's probes found it: each probe is one case, with its recorded result.
2. Before every `set_alarm` on Samsung Clock, Kestrel reads the whole list; when `takes` finds an alarm, it sets nothing and says so with `taken`'s sentence, and puts the app back.
3. A label of more than 20 characters is compared by its first 20, and the result says that Samsung Clock keeps only those.
4. With 50 alarms listed, `set_alarm` sets nothing and says decision 6's sentence.
5. An alarm for its next time (no later date) runs the intent with `SKIP_UI` after the check, as for Google Clock.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +7 at least. Commit `feat(agent): set_alarm keeps Samsung Clock's alarms of the owner as they are (plan 9C, Task 9)` with the trailer.

## Task 10: `set_alarm` with a date on Samsung Clock

**Behaviours to test (G), on Task 6's fixtures:**
1. `SamsungClock.step` names each press of decision 3's path in order, from the list after the intent to the list's card that names the date (`Moved`).
2. The picker's month navigation reaches a date in a later month and the next year; a date that the picker does not offer is `Lost(NO_DAY)`.
3. An editor that shows another time or label is `Lost(OTHER_ALARM)`; a card that existed before the intent is never pressed (`EXISTED`); two cards that look alike are `Lost(ALIKE)`.
4. The move searches the list down, then up (`AS_ARRANGED`), and a card not found after both ends is `Lost(NOT_LISTED)`.
5. The put-back after the move, and nothing after a pause (`PAUSED`), as for Google Clock: the same scenario tests, run against both apps' fixtures.
6. `set_alarm`'s and `list_alarms`' descriptions say which clock apps Kestrel reads (Google Clock and Samsung Clock), and `tools.jsonl` changes with them.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +9 at least. Spec 11.5's two rows name both apps. Commit `feat(agent): set_alarm moves an alarm to its date on Samsung Clock (plan 9C, Task 10)` with the trailer.

## Task 11: Samsung Clock on the A71, scripted

**Interfaces:** the clock tasks `alarm` and a new `list-alarms` (the model reads the alarms and names the test alarms' times) run on the A71 with `OwnerAlarmsKept` (Task 5); `Catalogue` allows a scripted run of a suite task on the A71 when the task has an A71 dry script (`alarm-a71.json`, `list-alarms-a71.json`), so that the device gate spends no AI Credits. The dry scripts call `set_alarm` with a date two days ahead and with tomorrow, and `list_alarms`.

**Behaviours to test (E):** the A71's dry scripts parse and keep below three plain waits in a row; a scripted run on the A71 is refused for any task without an A71 dry script; the alarm check on the A71 reads `PhoneAlarms` and counts only the run's alarms.

**Steps (under `a71.lock` and `gradle.lock`):** `scripts\install.ps1 -Serial R58N66RVD7Z`; `scripts\eval.ps1 suite --device R58N66RVD7Z --tasks alarm,list-alarms --runs 3`. Expected: 3 of 3 each; each run's result says the date on which the alarm rings and that the clock's list shows it there; the owner's count and hash equal around each run; no test alarm left; `Get-OwnerDataState` equal.

**Gate:** E +4 at least; the device run as expected. Commit `feat(eval): the clock tasks run on the A71 with Samsung Clock (plan 9C, Task 11)` with the trailer.

## Task 12: `meetings-alarms` on the A71

**Spec:** 16.5 (`meetings-alarms`); decision 10.

**Interfaces:** `MemoryTasks.MEETINGS_ALARMS` with `devices = BOTH`; on the A71 its setup makes the meetings and the 20 later events in `Calendars.forRun` with the marker in their titles and the reminders of plan 9A (10, 15, 30 and 5 minutes), sets the fourteen alarms as test alarms (decision 8: weekly on tomorrow's day), and restores both; `{meetingsScope}` gives the task's words per device; the check `ClockAlarmsAt` reads `PhoneAlarms` on the A71.

**Behaviours to test (E):** the A71's setup refuses before any change without the owner's secondary account in `corpus\owner\a71-config.json`; the restore deletes the events by their ids and the alarms by decision 9; the emulator's words and setup stay byte for byte as they are.

**Steps:** `scripts\eval.ps1 rehearse --device R58N66RVD7Z --tasks meetings-alarms` (Samsung Calendar's event screens show the four reminders; the list shows the fourteen alarms; everything put back); then `scripts\eval.ps1 suite --device R58N66RVD7Z --live --multi-turn --tasks meetings-alarms --runs 3 --record-baseline --credit-budget 15`. Expected: 3 of 3, and the A71's multi-turn entry for the task with its commit and model; owner's alarms, accounts and calendar events other than the run's unchanged.

**Gate:** E +3 at least; the runs as expected; `eval\baseline.json`'s new entry. Commit `feat(eval): meetings-alarms runs on the A71 with Samsung Calendar and Samsung Clock (plan 9C, Task 12)` with the trailer.

## Task 13: The A71's sessions on this build

**Steps (each a watched run under `a71.lock`; the owner is not needed, Task 4 did his items):**
1. `scripts\a71-commands.ps1 -Serial R58N66RVD7Z -Step screen,swipes,notifications,global,profiles,radios,sound,text,calls,timing,air,corpus` (B7). Expected by the script's lines; the corpus against section 5.3's targets as 4E judged them.
2. `scripts\a71-session.ps1 -Serial R58N66RVD7Z` with every step but `install` and `earbuds` (B8). Expected: the voice tests passed; listen-check's lines; the spotter's false hits; the battery measures recorded.
3. `scripts\a71-providers.ps1 -Serial R58N66RVD7Z -EmulatorSerial <kestrel-api37> -Step a71-tests,a71-live,a71-restart,end` with kestrel-api37's lock (B9). Expected: the providers' device tests, the live cases and the profile after a restart; the A71's credentials key's path (StrongBox or TEE) recorded. `a71-providers.ps1` has no credit option of its own: its live cases cost about 4 AI Credits on each device (the sitting guide), and the step stops when the ledger's sum would pass the plan's limit.
4. `scripts\a71-agent.ps1 -Sitting 1` with its recording steps only (B10): the structures of Telegram's self-chat and picker, Gmail's compose screen and SystemUI on this build, without their text.

Every failure is triaged by the controller; a fix gets a task number from 21 on, in the files that it touches.

**Gate:** the four runs ended with their scripts' expected lines, the owner's data equal. No commit unless a fix.

## Task 14: Sub-project 7's A71 checks and the listening measures

**Steps:** plan 7E's Task 9 as written (B13); plan 7F's Task 15 as written (B14); `ConversationArchiveSpeedTest` and the index's measurement through `scripts\connected-test.ps1 -Serial R58N66RVD7Z` (B15); the listening plan's Task 9: `scripts\listen-check.ps1 -Serial R58N66RVD7Z -Only start,memory`, with `voice-memory -Auto` and `-Purge` (B16). Each plan's safeguards hold: the checks call no one, send no message, put every setting back and answer only kinds and counts.

**Gate:** each result into the ledger against its target; the A71 put back. No commit.

## Task 15: One UI's parts, the settle time and `look_closer`

**Steps and behaviours:**
1. **The shade (B11, B12).** Record One UI 5.1's shade with `screen.ps1` (scrubbed: SystemUI's texts emptied); fill the `a71` source of `systemui-parts.json` with the shade window's root view ID; then `SystemUiFilterTest` on the A71 through `connected-test.ps1`. Test (A): a fixture of the A71's shade is recognised as the shade by `SystemUiParts`. Root-cause `SystemUiFilterTest`'s failed case before any change.
2. **The settle time (B17).** Plan 8I's measure of the settle rule's time per kind of action (`e397a4c6`), on the A71, into the ledger and spec 19.1.
3. **Samsung's Settings (B18).** Record the Settings pages that the guidance names (only reading; no switch touched), scrubbed of values; a test (G) that the guidance finds each recorded page's heading, or a fix with its test.
4. **`look_closer` on Android 13 (B19).** Reproduce on the A71 with the OCR fixture (`dev.kestrel.testapp`) through `scripts\a71-agent.ps1 -Sitting 2 -Step prepare,look-closer,end`, the step that found the failure (it calls the owner's Copilot: `--credit-budget`'s share of Task 13's budget, at most 3 AI Credits); find the root cause (systematic debugging) before any change; the fix with a test that fails without it, and the step again.

**Gate:** each fix's tests; `scripts\gradle.ps1` for the touched modules, `--stop`; `scripts\test-scripts.ps1`. Commits per fix, each `fix(<module>): … (plan 9C, Task 15)` with the trailer.

## Task 16: Telegram's photos in test mode

**Spec:** 12 (test mode), the self-chat rule (`SelfChats`).

Test mode lets the agent send only to the owner's own self-chats. Telegram's share picker lists his chats, so today test mode stops the share at the picker (B20). With Task 13's recording of the picker on this build, test mode recognises in Telegram's share picker the row of Saved Messages by the same self-chat rule that it applies in Telegram's chat (its own description, exactly "Saved Messages"), and allows the tap on exactly that row; every other row stays blocked.

**Behaviours to test (A or G, where the rule lives):** the picker's Saved Messages row is allowed; any other row, a row whose description only contains "Saved Messages", and a search result are refused; the same rule serves the chat and the picker (one rule, one place).

**Steps:** `scripts\eval.ps1 run --device R58N66RVD7Z --task telegram-photos --live --runs 1 --credit-budget 3`: the photo reaches Saved Messages; the suite's restore removes it.

**Gate:** the tests; the run. Commit `fix(safety): test mode lets a share reach the owner's own Saved Messages in Telegram's picker (plan 9C, Task 16)` with the trailer.

## Task 17: The A71's live series

**Spec:** 16.5, 16.6 (datamarking), 22.9 (the savings).

**Steps (cold, under `a71.lock`; `Unlocked`, `Silent` and `Listen` as the release checklist defines them; the owner-data checks before and after):**
1. B28: the suite's old `email-self` test mails in the owner's Gmail are found by the suite's own marker and removed by the suite's restore, or recorded as none.
2. `scripts\eval.ps1 suite --device R58N66RVD7Z --live --compare --credit-budget 20` with `none` (B21, B24, B26, B27), `alarm` now among the A71's tasks; then with `--customizations assist --record-baseline` for the A71's `assist` part (`--credit-budget 20`).
3. `scripts\eval.ps1 suite --device R58N66RVD7Z --live --multi-turn --record-baseline --credit-budget 12` with `none`, and `--customizations assist --credit-budget 12` (B22).
4. Plan 6C's Task 7, Step 7 (B23): the suite and the multi-turn tasks with datamarking on, against the parts recorded in steps 2 and 3 (`--credit-budget 25`).
5. Plan 8I's savings (B25): `scripts\eval.ps1 savings` over steps 2 and 3.

A fall is triaged by section 16.5's rule, never retried for a pass; a fix gets a task number from 21 on.

**Owns:** `eval\baseline.json`'s A71 parts. **Gate:** the series pass by 16.5; the owner's data equal. Commit `eval: the A71's baseline parts with none and assist, the multi-turn part and alarm (plan 9C, Task 17)` with the trailer.

## Task 18: Kestrel's folder on Android 13, and the screens' device tests

**Steps:** spike S11 on the A71 (plan 8D's case list, with the picker tapped by the plan's own code, `DocumentsPicker` and `scripts\lib\Picker.ps1`), in evaluation sessions only (decision 13) (B29); the transcript's, the Customizations screen's and the learning loop's device tests that may run on a phone, through `scripts\connected-test.ps1 -Serial R58N66RVD7Z` (B30). Before and after: `Assert-NoOwnerFolder`'s read on the A71 (the owner's folder stays as it was).

**Gate:** the results into the ledger; a failure is triaged. No commit unless a fix.

## Task 19: The results and the documents

**Steps:**
1. Spec 19.1 gains "**Samsung Clock and the A71 (plan 9C).**": the facts of Samsung Clock 12.2 that the plan relies on, Task 6's probes, Tasks 11 and 12's runs, and each backlog item's result, counts and kinds only; section 18.8 gains rows 9C and R6; 11.5's rows name both clock apps.
2. `docs/testing.md`: test alarms on the A71, `PhoneAlarms`, `screen.ps1` on the A71 and the scrubber; `docs/evaluation.md`: the A71's clock tasks and `meetings-alarms`; `README.md`'s `eval.ps1` paragraph.
3. AGENTS.md: `screen.ps1` reads the A71 too, with its rule that the files stay outside the repository; test alarms on the A71 (decisions 8 and 9); `a71.lock`.
4. The Minors of the plan's ledger (process rule 3), each with its test.
5. `scripts\test-scripts.ps1`; commit `docs: plan 9C's results, Samsung Clock and the A71 (plan 9C, Task 19)` with the trailer.

## Task 20: Release 1.2.3 (plan R6)

`docs/release-checklist.md` from step 1, on the merged `main`: the version 1.2.3 with the version code 123 first; every step on kestrel-api37 and, now that the A71 is on USB, each step's A71 line (install, the suite and the multi-turn tasks live, `compare=a71`); the update test from 1.2.2 on the disposable AVD, whose database stays at version 6; `docs/release-notes/1.2.3.md` that names Samsung Clock's support, the A71's results in place of its old gaps, and the gaps that remain (the device's limits, the owner's choices, O1's suites, and open risks 1 to 4); then the tag `v1.2.3` and the check of the published release, by the controller. The owner installs 1.2.3 on his S23+ himself.

**Gate:** the checklist passes.

## Counts at the end

Over Task 1's measured base: G +26 at least, A +2 at least (Tasks 15 and 16), E +15 at least, S +8 at least. Each task's report gives its exact deltas.

## AI Credits

| Task | Live call | Budget |
|---|---|---|
| 12 | `meetings-alarms` on the A71, 3 runs | 15 |
| 13 | The providers' live cases on the A71 and kestrel-api37 | 8 |
| 15 | `look_closer` on the A71 before and after the fix | 6 |
| 16 | `telegram-photos` once | 3 |
| 17 | The suite with `none` and `assist`; the multi-turn tasks with both; datamarking on | 20 + 20 + 12 + 12 + 25 |
| 20 | The release's A71 lines (the suite and the multi-turn tasks) | 25 (kestrel-api37's lines as for every release) |
| Reserve | Live checks of fix rounds (Task 21 on) | 30 |

The plan's total is 146 for Tasks 12 to 20 and 30 of reserve, 176 in all, below the limit of 180; a call that would pass what is left of it stops with exit code 7 and goes to the controller.

## Open risks

1. **The S23+'s Samsung Clock may differ.** The fixtures come from Samsung Clock 12.2 on One UI 5.1. The S23+ runs a newer One UI, whose Clock may change IDs, words or the date picker. Kestrel then stops a move with a fixed sentence and says when the alarm rings (plan 9A's contract), so a mismatch is never silent; the owner's report from the S23+ decides a follow-up, which needs fixtures recorded there with his consent.
2. **English only.** Both clock readers read English words (the A71 is `en-US`). A phone in another language gets the fixed sentence, not a wrong alarm.
3. **The owner's own sort order and alarms of the same time.** Decision 5 reads the whole list, and decision 4 counts an unreadable card as taken, so the worst case is a question to the owner, never a changed alarm.
4. **The limit of 50 alarms** is verified on the JVM only (decision 6).
5. **A live run's alarms without a marker.** Decision 9's multiset difference removes only alarms that the run added at the task's times; anything else stops the restore, and the owner is told the counts.
6. **Plan 9B in parallel** may change `:core:agent`'s safety rules that `AlarmSchedule`'s presses pass through; Task 20 runs on the merged result.
7. **An alarm that rings during a run.** Decision 8 keeps every test alarm about 23 hours away, and the restores run right after each run; a run that stalls for that long is stopped by the watchdog first.

## Open decisions for the controller

- **O1.** The poisoned-file suite, the learning series, the marked injection series live and the egress check stay off the A71 by AGENTS.md (decision 12). Does the owner want AGENTS.md widened for them on the A71? If yes, a follow-up plan names the guards (an evaluation session's folder on the A71, PCAPdroid's install there through `egress-setup`).
- **O2.** Kestrel's install on the A71 needs `-InstalledDatabaseVersion 2` (Task 3), which only the operator may state; the controller confirms the evidence before the install.
