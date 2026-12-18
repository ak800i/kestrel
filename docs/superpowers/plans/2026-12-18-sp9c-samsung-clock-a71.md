# Samsung Clock and the A71 Backlog (Plan 9C) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

This plan is `docs/superpowers/plans/2026-12-18-sp9c-samsung-clock-a71.md`. It follows process rule 1 (`.superpowers\sdd\ledger\process.md`): it specifies behaviour, not finished code. Each task gives the interfaces that other tasks depend on, the decisions with their reasons, the behaviours that its tests must cover, the files that it owns, and its gate. The implementer writes the code test-first and shows every new test failing (process rule 2).

**Goal:** Kestrel's alarm tools work with Samsung Clock (`com.sec.android.app.clockpackage`), the clock app of the owner's S23+ and of the Galaxy A71, as they work with Google Clock since plan 9A: `set_alarm` with a date sets a one-time alarm on a later day; `list_alarms` reads Samsung Clock's alarms with their states; the check for an existing alarm runs before every `set_alarm`; and the put-back and the pause behave as they do for Google Clock. The plan then closes the whole A71 backlog, every open item of the ledgers, the release notes' known gaps and section 19.1, and ends with release 1.2.3.

**Why now** (the owner, 2026-12-18 16:35, `ledger\process.md`): "Samsung Clock support is a must"; the A71 is connected again; "do the whole A71 backlog too". Release 1.2.2's notes say that its alarm tools work with Google Clock only and that none of plan 9A ran on the A71.

**Architecture:** One clock-app abstraction in `:core:agent` (`ClockApp`), with one implementation for Google Clock and one for Samsung Clock, and one registry that names the implementation for a package (`ClockApps`). `AlarmSchedule` and `ClockListReading` become app-neutral: every difference between the two apps is a member of `ClockApp`, so no other file branches on a package. Samsung Clock's alarms are read from its screen, because its alarm provider is closed to other apps on the A71 (decision 2). In `:tools:eval`, the A71 gets a safe way to use test alarms on the owner's phone: a test alarm is never set at a time at which the owner has an alarm, his alarms are counted and hashed before and after, every test alarm carries the run's marker, and the restore deletes only the run's alarms through Samsung Clock's own screens (decisions 8 and 9). The backlog part runs the A71's existing scripts and evaluation series on this plan's build, in one order that needs the owner's hands once, for about 8 minutes.

**Tech Stack:** Kotlin 2.4.21, kotlinx.serialization 1.13.0, JUnit 4.13.2, PowerShell 7.3, Pester 6.2.0. No new library.

## Dependencies, as built

The base is `main` at `e0ccde61`: release 1.2.2's commit `97129435` (version code 122) and two test fixes after it. Plan 9A is merged. The worktree is `H:\Code\kestrel-9c` on branch `9c-samsung`; it is the only writer there. Plan 9B runs in its own worktree (`9b-androidworld`) and may change `:core:agent`'s safety rules meanwhile; Task 20 rebases this branch onto `main` as it then is and checks the A71's clock work again before the release.

- **The alarm tools:** `core/agent/src/main/kotlin/dev/kestrel/agent/loop/AlarmSchedule.kt` (`list`, `set`, `read` through `showAlarms()` at line 153, `scan`, `move` with `MAX_STEPS = 40` and `settled`, `putBack` with `MAX_BACKS = 3`, `back`, `act`, `fingerprint`; `knows(packageName) = packageName == GoogleClock.PACKAGE`, `NOT_READABLE`, `notOnDate`, `taken`); `loop/GoogleClock.kt` (`ClockAlarm`, `ClockCard`, `ClockStep` with `Press`, `Scroll`, `Moved`, `Lost`; `GoogleClock` with `PACKAGE`, `alarms`, `window`, `alarmList`, `alike`, `days`, `step`, `scheduledFor`, `time`, and the fixed sentences `NOT_IN_FRONT`, `UNKNOWN`, `OTHER_ALARM`, `NO_SCHEDULE`, `NO_DAY`, `EXISTED`, `ALIKE`, `NOT_LISTED`); `loop/ClockListReading.kt` (`ClockWindow`, `ShownCard`, `ClockListReading.add`); `loop/DataSteps.kt` (line 106 makes the `AlarmSchedule`); `port/AlarmDay.kt`; `tools/AlarmPlan.kt` (`Asked`, `Intent`, `OnDate`, `Passed`); `tools/ActionMapper.kt` (`setAlarm(..., showClock = true)` for a date, so the intent shows the clock's screen); `core/datatools/.../clock/ClockIntents.kt` (`SET_ALARM`, `SHOW_ALARMS`).
- **Their tests:** `core/agent/src/test/kotlin/dev/kestrel/agent/loop/GoogleClockTest.kt` with the fixtures `core/agent/src/test/resources/dev/kestrel/agent/clock/*.xml` (uiautomator dumps of kestrel-api37b, read by `UiAutomatorDump.read`); `AlarmDateTest.kt`, whose cases at lines 167, 280 and 431 use `com.sec.android.app.clockpackage` as a clock that Kestrel does not know; `AgentToolsTest.kt` line 1026, the same; `WorkingMemoryScenarioTest.kt`, `LimitsTest.kt`, `FingerprintTest.kt` (Google Clock's package in screens).
- **The evaluation:** `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ClockSteps.kt` (the eval's own `ClockApp` object with `GOOGLE`, `SAMSUNG`, `find`, `SAMSUNG_TIMER`; `NoOwnerAlarms` and `TestAlarms`, which refuse every device but a test AVD; `ClockFree` with `TIME = "23:45"`, `ClockClear` with `pm clear` of Google Clock; `AlarmList`, which reads Google Clock's list from uiautomator dumps); `ClockTasks.kt` (`alarm`, `timer`, devices `BOTH`); `MemoryTasks.kt` (`meetings-alarms`, devices `EMULATOR`); `CalendarSteps.kt` (`Calendars.forRun`, the owner's secondary account on a phone); `device/DeviceGuard.kt` (`DeviceKind.A71`, serial `R58N66RVD7Z`, model `SM-A715F`); `run/Preflight.kt` (the A71's preflight); `Catalogue.kt` (a scripted run only on `DeviceKind.EMULATOR`); `report/Baseline.kt` (`withTasks` and `tasksProblem`: per-task entries only into an existing multi-turn part); `command/Arguments.kt` (`run` takes no `--credit-budget`; `--record-baseline` needs `--live`, records a whole part or, with `--tasks`, only multi-turn entries, and needs `--compare` for a customizations fixture); `command/PoisonCommand.kt`, `LearningCommand.kt`, `SeriesCommand.kt` (the injection fixtures), each refusing every device but a test AVD.
- **The A71's scripts:** `scripts\a71-commands.ps1` (steps `install, owner, screen, swipes, notifications, global, profiles, radios, sound, text, calls, timing, air, corpus`; about 140 minutes, 3 of them the owner's), `scripts\a71-session.ps1` (`install, earbuds, voice-tests, failures, listen-check, battery-rules, activation, assistant, …`; 4 h 18 min, 2 minutes of hands and 5 nearby), `scripts\a71-providers.ps1` (`install, a71-signin, emulator-live, a71-tests, a71-live, a71-restart, end`; 41 minutes, 3 of them the owner's; `-LockHeld` when the controller holds kestrel-api37's lock), `scripts\a71-agent.ps1` (sitting 1: `prepare, owner, setup, device-tests, hotspot, recordings, speech, end`, whose `owner` step holds Items 1 to 5: apps from Play, Telegram's sign-in, the emulator's test account, Waze's Home and D19's real finger, each asked only when not done; sitting 2: `owner, prepare, a71-runs, emulator-runs, compare, look-closer, injection, cache, end`, with its own ceiling of 150 AI Credits), `scripts\lib\Session.ps1` (`Unlock-TestPhone` with the test PIN of `corpus\owner\a71-config.json`), `scripts\screen.ps1` (`Save-DeviceScreen` in `scripts\lib\DeviceScreen.ps1`, which today reads only the test AVDs of `scripts\lib\test-avds.json`).
- **The owner-data guards:** `scripts\lib\DeviceGuard.ps1`'s `Test-OwnerDataDevice` is `Test-OwnerAvdDevice`, true only for kestrel-api37; `Assert-NoOwnerFolder`, `Assert-InstallOwnerFolder` and `Start-InstallHandover` (`scripts\install.ps1`) return at once for any other device, so on the A71 they check nothing today. `Get-OwnerDataState -NoKestrelCalls` reads only `dumpsys account` and starts no process of Kestrel's. `Assert-TestDevice` accepts any device whose model starts with `SM-A715F` (`scripts\lib\Kestrel.ps1`, about line 511).
- **The database stays at version 6.** Nothing in this plan changes a table or a payload. The A71's Kestrel is at version 2 (below) and moves to 6 in Task 3.

## The A71 as read on 2026-12-18

The controller authorised the A71's USB debugging on 2026-12-18. The plan's writer then read these facts, read only (`getprop`, `dumpsys package`, `pm list packages`, `cmd package resolve-activity` and `query-activities`); no install, no setting, no alarm, and no read of Samsung Clock's alarms.

- **The phone:** SM-A715F, Android 13, One UI 5.1 (`ro.build.version.oneui` 50100), locale `en-US`, time zone Europe/Belgrade, 24-hour time.
- **Samsung Clock:** 12.2.15.12 (version code 1221512100), an update of the system's 12.2.08.5, target SDK 33. It is the only handler of `SET_ALARM`, `SHOW_ALARMS` and `DISMISS_ALARM` (`.alarm.activity.AlarmCTSHandleActivity`) and of `SET_TIMER` (`.timer.activity.TimerCTSHandleActivity`); the launcher opens `.ClockPackage`. Google Clock is not installed.
- **Samsung Clock's alarm provider is closed:** it declares `com.sec.android.app.clockpackage.permission.READ_ALARM` and `WRITE_ALARM` with `prot=signature|privileged`. Older versions declared them `normal` (the public decompilation of Samsung Clock 10.0.04.3 below), which would have let any app read the provider `content://com.samsung.sec.android.clockpackage/alarm`; on 12.2 only Samsung's own and privileged apps can.
- **Other entry points:** `VIEW alarm://…/alarmlist/` opens `.alarm.activity.AlarmWidgetListActivity`; `com.sec.android.app.clockpackage.INTENT_ALARM_ADD` opens `.alarm.activity.AlarmAddExecutable`. The intent filters name no extra for a date; filters never list extras, so Task 7 checks the handler's behaviour with test alarms instead.
- **Kestrel on the A71:** `dev.kestrel` 1.0.0 (version code 100), a debug build (`DEBUGGABLE`, signer `bc94736b`), first installed 2026-11-15, last updated 2026-11-24 20:06; the test APKs `dev.kestrel.test` and `dev.kestrel.privacy.test` are there; the fixture app `dev.kestrel.testapp` is not. The archive of the ledger (line 1109, plan 6B's Task 11 on the A71 that evening) names the build: Kestrel `0a6fd5a2` of 2026-11-24 19:50, whose `KestrelDatabase` is at version 2. Its debug hooks still use the hook broadcast, which current scripts no longer send, so `scripts\hook.ps1` and `owner-check` cannot reach it.
- **Apps:** Telegram (`org.telegram.messenger.web`), Waze, Firefox, Chrome, Gmail, Google Maps, Samsung Calendar, Samsung Contacts, Samsung Gallery; no PCAPdroid.

**Public research on Samsung Clock** (read only for interoperability; no line of it enters the repository): the decompiled sources of Samsung Clock 10.0.04.3 on GitHub (`Austin-Chow/SamsungClock10.0.04.3`) and the notes of `nicosp/watch-bridge` (`docs/services/ALARM.md`). They describe an older version, so they are hypotheses: Task 7 checks each point on 12.2 with test alarms before Tasks 10 and 11 rely on it, and decision 8 keeps the owner's alarms safe while it is unchecked.

- The handler of `SET_ALARM` reads only `HOUR`, `MINUTES`, `MESSAGE` (cut to its first 20 characters), `DAYS`, `SKIP_UI`, `VIBRATE`, `RINGTONE` and two Bixby extras. It has no extra for a date.
- Without `SKIP_UI` it shows the alarm list (`AlarmWidgetListActivity`), not the alarm's editor.
- **Its rule for an existing alarm differs from AOSP's.** An intent without days takes, on or off, an existing alarm that rings once, at the same time and with the same name: the exact label, or no label for an intent without one. It leaves out weekly alarms, and alarms set for a specific date whose ring time differs. An intent with days takes the alarm of the same time, the same days and the same name. A taken alarm is turned on and set to the intent's next time. An alarm that is equal in every field and on is left as it is. With 50 alarms the intent adds none.
- Alarms "for a specific date" exist: the alarm's editor has a date selection (`alarm_datepicker`, "Date"), and says "Can't set alarms for times in the past. Alarm set for tomorrow." for a time already passed.

## Global constraints

The rules of AGENTS.md hold for every task; this list names the ones that a task meets most often.

- **The owner's hard rule:** no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. A step that would patch a symptom is a fault of the plan: stop and report to the controller.
- **One rule, one place.** The clock app's rules (its screens, its rule for an existing alarm, its label, its list's order, how its editor is left) are members of `ClockApp`; the A71's test alarms are set, counted and removed in one place of `:tools:eval` (`PhoneAlarms`, Task 6), which the recording script calls too; the scrubbing of recorded screens is one function (`ConvertTo-ClockFixture`, Task 2); the owner's devices are named by one predicate (`Test-OwnerDevice`, Task 2).
- **The A71 is the owner's phone.** Automated checks use it only within AGENTS.md's limits: no call; no message except the suite's own to his Telegram's Saved Messages and its e-mails to himself; no change to his accounts, except the suite's calendar events and contacts in his secondary Google account, each removed after its run; every setting put back; no words that Kestrel heard in any result. This plan adds, for Samsung Clock (decisions 8 and 9, written into AGENTS.md by Task 6): **test alarms only**, never at a time at which the owner has an alarm, each with the run's marker, each at least 3 hours away when set and removed right after its run, with the owner's alarms counted and hashed before and after and unchanged. Never `pm clear` and never `am force-stop` of Samsung Clock: both would delete or cancel the owner's alarms.
- **Installs on the A71** only through `scripts\install.ps1` (Kestrel) and `scripts\install.ps1 -TestApp` (the fixture app), and only builds that contain `f5a0281c`, `202b7c08` and `1a93d731`; every build of this worktree does. After Task 3, the A71's database is at version 6, as kestrel-api37's.
- **One A71 user at a time.** Every A71 step holds the lock file `H:\Code\kestrel\.superpowers\sdd\a71.lock`, a convention that the controller and every agent keep (created with `New-Item -ItemType File`, which fails while it exists, and deleted at the step's end; Task 2 writes it into AGENTS.md), besides `gradle.lock` for its build and kestrel-api37's locks when it takes part. Right before each build, inside the locks, check that this worktree has no other agent's uncommitted changes.
- **The phone unlocked.** Every A71 step that reads or taps Samsung Clock runs with the A71 unlocked and its screen on, which the step's script ensures first with `Unlock-TestPhone` (one try; a failed unlock is never tried again without the owner, because One UI locks the phone after 5 wrong PINs). `:tools:eval` never types the PIN: on a locked A71 its preflight stops the series before any change.
- **Never the S23+, never `zoran`.** The S23+ runs Samsung Clock too, but only the owner installs 1.2.3 there.
- **The owner's data stays out of git, logs and reports.** A recorded screen of the A71 can show his alarms, notifications and messages: raw recordings stay in the session folder (`files\a71-screens\`), outside the repository, and only scrubbed fixtures (Task 2's scrubber, checked by the controller) are committed. Results give counts, hashes and fixed words.
- **The owner's hands:** only in Task 4's one sitting, which checks first what is already done. No other task asks him for anything.
- **The watchdog on every long run:** every device run goes through its script, which runs it as a watched run (`Invoke-WatchedRun`, every 10 minutes), with `$env:KESTREL_ALERT_DIR = 'H:\Code\kestrel\.superpowers\sdd\alerts'`. On `STALLED:` (exit code 20) the step stops and the controller gets the evidence; it is never run again before the cause is found. A new script in `scripts\` is a long device script with the entry point, unless it is put on `Get-ShortDeviceScripts` or `Get-NonDeviceScripts`. **A stopped run that may have left test alarms** goes to the controller at once, who removes them with `scripts\eval.ps1 clock-alarms remove --device R58N66RVD7Z --marker <m>` or, when that cannot run, tells the owner their times before the first one rings.
- **The credit budget of every live call:** `--credit-budget <n>` where the command takes it; `a71-agent.ps1` and `a71-providers.ps1` take none, so the ledger sums their credits from their own lines and the controller stops the plan's live work at its limit. The plan's live work spends at most 150 AI Credits, plus a reserve of 30 for the fix rounds ("AI Credits"). Going over 180 needs the controller's approval. Live failures are triaged, never retried to get a pass.
- **Tests:** test-first; every new or strengthened test shown failing, before the change or by breaking the code under test on purpose through `files\break-on-purpose.ps1` (session folder) and restoring it; deterministic; never vacuous. JVM tests are G (`:core:agent`), D (`:core:datatools`), A (`:app:testDebugUnitTest`), E (`:tools:eval`), S (the scripts' Pester tests).
- **Gradle** only through `scripts\gradle.ps1`, stopped with `scripts\gradle.ps1 --stop`. Run `scripts\test-scripts.ps1` after every change of a script and before each commit.
- **Files and commits:** absolute paths under `H:\Code\kestrel-9c` in every file call; `git -C H:\Code\kestrel status --short` is empty when a task ends. Every commit adds its files by path, builds on its own, and ends with `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`. Never push, amend or rebase, except Task 20's rebase and Task 22's push by the controller, by the release checklist (CI is on again since the owner's decision of 2026-12-18).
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
- **The emulator's test account of sitting 1** (`a71-agent.ps1`'s Item 3). This plan's sitting-1 work needs only the A71, and AGENTS.md keeps kestrel-api37's accounts as they are, so Task 4 skips that item.
- **Suites that AGENTS.md keeps off the A71:** the poisoned-file fixtures (`poison` and `poison --live`: "on a test AVD" and "on kestrel-api37 only"), the learning series ("dry and on a test AVD only") and the live injection fixtures ("live on kestrel-api37 only"), and the egress check, which needs PCAPdroid, an app that this plan may not install on the A71. The release notes have named them as A71 gaps. This plan runs their device-specific parts on the A71 (Task 18: the folder's picker, the grant's four checks and spike S11 on Android 13; the Customizations and transcript screens' device tests), and open decision O1 asks the controller whether the owner wants AGENTS.md changed for the rest.

## Decisions

### 1. One clock-app abstraction, with no branch on a package elsewhere

`ClockApp` (internal, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/ClockApp.kt`) holds every rule in which one clock app differs from another; `GoogleClock` and `SamsungClock` implement it; `ClockApps.of(packageName): ClockApp?` is the one registry, and replaces `AlarmSchedule.knows`. `AlarmSchedule`, `ClockListReading`, the search of the list, the fixed sentences and the parsing of times and dates are app-neutral and shared. Reasons: the owner's rule (no special cases spread through the code); a third clock app is then one new object and its fixtures; and the tests of `AlarmSchedule` run the same scenarios against both apps' fixtures. The name `ClockApp` also exists as an object in `:tools:eval`; the two modules never share code, so the names do not meet.

```kotlin
internal interface ClockApp {
    val packageName: String
    /** How the alarm list orders its cards, which decides how a read and the move's search scroll. */
    val order: ListOrder                          // BY_TIME (Google) or AS_ARRANGED (Samsung)
    /** The most alarms that the app keeps; an intent beyond it adds none. Null when the app names no limit. */
    val maxAlarms: Int?                           // null (Google), 50 (Samsung)
    /** The most steps that a move may take: the list's scrolls both ways, a year of months, and the presses. */
    val maxSteps: Int
    fun window(screen: ScreenSnapshot, today: LocalDate): ClockWindow?
    fun alarmList(screen: ScreenSnapshot): ScreenElement?
    /** The label as the app stores it from the alarm intent's MESSAGE. */
    fun storedLabel(label: String?): String?      // Google: as given; Samsung: its first 20 characters
    /**
     * The alarms of [cards] that the alarm intent for [time], [label] and [days] takes as its own, when that intent's
     * next ring is [next].
     */
    fun takes(cards: Collection<ClockCard>, time: LocalTime, label: String?, days: Set<DayOfWeek>, next: LocalDate): List<ClockCard>
    /** The next press of the move of [alarm] to its date on the screen in front. */
    fun step(screen: ScreenSnapshot, alarm: ClockAlarm): ClockStep
    /**
     * How to leave the app's screen in front without changing an alarm: a press that closes a dialog or an editor
     * without saving (such as "Cancel" or "Discard"), or null when Back alone leaves it.
     */
    fun leave(screen: ScreenSnapshot): ClockStep.Press?
}

internal enum class ListOrder { BY_TIME, AS_ARRANGED }

internal object ClockApps {
    fun of(packageName: String?): ClockApp?       // GoogleClock, SamsungClock, or null
}
```

`ClockCard` holds one field for the day on which a one-time alarm rings, `rings: LocalDate?` (read from the card's relative words or its date), and `specificDate: Boolean` for a card that names a date of its own, so that no fact sits in two fields. `ClockAlarm.label` holds the stored label (`storedLabel`), so that every comparison with a card uses what the card can show.

**The move's search is app-neutral.** `AlarmSchedule.move` keeps the search's state: with `BY_TIME` it scrolls towards the alarm's time, as today; with `AS_ARRANGED` it scrolls down to the list's end and then up to its top. A scroll that leaves the list as it was marks that end as reached instead of ending the move with "the clock's screen did not change"; the card is `NOT_LISTED` only after both ends. `putBack` presses `leave`'s press when the app names one, before Back.

### 2. Samsung Clock's alarms are read from its screen

On the A71, Samsung Clock 12.2 declares `READ_ALARM` as `signature|privileged` (read 2026-12-18), so Kestrel cannot hold it, and Android has no public API for another app's alarms (plan 9A, C6). So Kestrel reads Samsung Clock's list as the owner would, as it reads Google Clock's: each step reads a fresh snapshot, `SamsungClock` names the press or the scroll, and each one runs only when the safety check runs it without a question.

### 3. The date through Samsung Clock's own date selection

Android's alarm intent has no date, and Samsung's handler reads no date extra (above; Task 7 checks 12.2). So `set_alarm` with a later date keeps plan 9A's two phases for every clock app: the intent without `SKIP_UI` sets the alarm for its next time and shows the clock's list; then Kestrel moves the alarm to its date on the clock's screens. On Samsung Clock the move is: the alarm's card in the list, its editor, the editor's date control, the date in the date picker (with the picker's month navigation), the picker's confirmation, the editor's date line that names the date, and Save; the list's card that names the date ends the move. The exact controls, their IDs and their words come from Tasks 5 and 7's recordings.

Alternatives considered: **the editor alone** ("Add alarm", then the time, the label and the date typed into the editor) was rejected, because it sets the time through Samsung's time picker, which no fixture covers, skips the intent whose time and label are exact, and makes Samsung's path differ from Google's in the part that both share; **an undocumented extra** was rejected, because nothing documents one and an extra that Samsung ignored would set the alarm on its next day without a word.

### 4. Samsung Clock's own rule for an existing alarm

`SamsungClock.takes` is Samsung's rule, not AOSP's: an intent without days takes the alarms that ring once, on or off, of its time and of exactly its stored label (no label takes only cards without a label), except a card with a specific date that differs from the intent's next ring (`next`); an intent with days takes the card of its time, its days and its stored label; a card whose days or date Kestrel cannot read counts as taken. Reasons: `set_alarm` must never change one of the owner's alarms, and a card that Kestrel cannot read could be one that the intent takes; the label part matters more than on Google Clock, because an unlabelled intent on Samsung leaves a labelled alarm of the same time alone. Task 7's probes check each clause on 12.2 with test alarms, with and without `SKIP_UI`, because `set_alarm` fires both; when 12.2 differs, the recorded behaviour decides and the plan's ledger records the difference before Task 10 starts.

### 5. Samsung's list is read whole, in the order that it shows

One UI lets the owner sort his alarms by their time or in his own order. Kestrel cannot know which from the list, so `SamsungClock.order` is `AS_ARRANGED`: a read for `set_alarm` scrolls the whole list, not only up to the alarms around its time, and the move searches as decision 1 says. Reasons: correctness over speed; Samsung keeps at most 50 alarms, about ten windows on the A71. Google Clock keeps `BY_TIME` and its shorter read. `SamsungClock.maxSteps` covers ten windows each way, twelve months and the move's eight presses, with room to spare; `GoogleClock.maxSteps` stays 40.

### 6. At Samsung's limit of 50 alarms, `set_alarm` sets nothing

When the list read before the intent holds `maxAlarms` alarms, `set_alarm` sets nothing and says: "Kestrel set nothing: the clock already holds 50 alarms, the most that it keeps. Ask the owner which alarm to delete." Reason: Samsung's handler would add nothing without a word, and the move would then not find the card. This is verified on the JVM only, because 50 test alarms on the owner's phone are more than the check is worth (open risk 4).

### 7. Fixtures recorded on the A71 and scrubbed before git

The fixtures of `SamsungClock` are uiautomator dumps of the A71's Samsung Clock 12.2, recorded with `scripts\screen.ps1`, which writes no file on the device. Task 2 lets `screen.ps1` read the A71 (read only) and adds one scrubber, `ConvertTo-ClockFixture` (`scripts\lib\ClockFixture.ps1`), which works from a rules file of Samsung Clock's nodes (`scripts\lib\samsung-clock-fixture.json`): each rule names a node by its view ID and its place under a card or a dialog, and what its text and description hold (an app word, a time, a date, days, a label, or a description made of those parts by a recorded template). The scrubber keeps the structure (classes, IDs, bounds, states), keeps the app's own words and the run's marker, replaces each other value with a fixed stand-in of the same kind (a time from a fixed sequence, "Label N" only in a label node, a fixed weekday set, a fixed date), and empties every text of other packages (the status bar can show notifications). A node that no rule names, a text that does not match its rule, or a description that no template parses makes it throw and write nothing. Reasons: the owner's alarms are on the list beside the test alarms; a free-text class such as "a label shape" would let any sentence through, so classes come from the node, not from the text; a scrubber that refuses what it cannot classify fails safe. Raw recordings stay in the session folder and are deleted at the plan's end.

### 8. Test alarms on the A71

- **Never at the owner's times.** `PhoneAlarms.set` reads Samsung Clock's whole list right before, and refuses a time at which any alarm without the run's marker exists, whatever its label, days or switch. Every A71 setup that sets alarms, and every task whose model may set alarms (`alarm`, `alarm-date`, `meetings-alarms`), is untestable before any change when one of its times is such a time. Reason: until Task 7 has checked Samsung's rule for an existing alarm, an intent at the owner's time could take his alarm, turn it on and move its ring; afterwards it still could whenever Kestrel's reading of a card is wrong. This rule keeps every intent of the plan away from his alarms.
- **The marker.** A test alarm's label starts with the run's marker (`K` and 7 hex digits, within Samsung's 20 characters); a probe that needs a longer label or two labels at one time appends to the marker.
- **Never soon.** A test alarm is set only when its next ring is at least 3 hours away: a one-time test alarm takes the time one minute before the phone's time, so that it rings tomorrow; a weekly one rings on a day at least 3 hours away; a task whose fixed times are nearer (for example `meetings-alarms` late in the evening) is untestable at that hour, before any change. Restores run right after each run.
- **The owner's part, counted.** Before any test alarm and after its removal, `PhoneAlarms` reads the whole list and computes the owner's part: the count and a SHA-256 of the sorted cards without the marker, each as its time, its label, its days, the absolute date of its next ring (relative words such as "Today" resolved by the day of the read) and its switch. A one-time owner alarm whose ring time fell between the two reads and that went from on to off has rung, as it should; it is recorded (count only) and does not count as a change. Any other difference stops the task, keeps the evidence (counts and the two hashes only) and goes to the controller; nothing tries to repair it.

### 9. The A71's restore deletes only the run's alarms, by Samsung Clock's own screens

`PhoneAlarms.remove` deletes a card only when its label starts with the run's marker, or, after a live run whose model set alarms without a label, when it is one of the cards that the run added (the cards after the run less the cards before, counted with their multiplicity) at one of the times that the task's check names; anything else that the run added stops the restore and goes to the controller with counts. Each deletion enters Samsung Clock's selection mode on exactly one card, checks that the screen says one card is selected and that it is that card, reads it again right before the press, and presses Samsung Clock's own Delete; afterwards the owner's count and hash must equal those from before the run (decision 8's rule). Reasons: `pm clear` would delete the owner's alarms; the multiset difference catches an alarm that the model made without the marker; a narrow rule that stops is safer than a broad one that guesses.

### 10. `meetings-alarms` on the A71 uses the owner's secondary Google account

On kestrel-api37 the task's calendars belong to the evaluation's own account `kestrel-eval` (plan 9A). Adding an account on the A71 would change the owner's accounts, which AGENTS.md forbids there, while events in his secondary Google account are allowed. So on the A71 the four meetings and the 20 later events are events of that account's calendar (`Calendars.forRun`), with the marker in their titles, and the task's words name the marker instead of a calendar: "For each Kestrel meeting tomorrow whose title holds {marker}, …". The words come from the device's setup (`{meetingsScope}`), so the emulator's task text stays as it is and its baseline entry stays comparable. The reminders are on the events, the alarms are the A71's test alarms (decision 8), and the check reads Samsung Clock's list through `PhoneAlarms`. The owner's own events tomorrow stay where they are: the setup records their count (a number only) for the run's record, because they may push the meetings past `list_events`' first page, which the model then pages (plan 9A's pages).

### 11. The owner's hands: once, early, and only what is not done

Task 4 is the plan's one sitting. It checks every item first and asks only for what is missing, in one block right after the first install, so that every later task runs without him. It holds the items that only he can do: spike S3's real touch on a call's countdown, D19's real touch of sitting 1, the Galaxy Buds next to the speaker, Firefox's crash-report question, and, when they are missing, the Copilot sign-in, Telegram's sign-in, Waze's Home and apps from Play. The table in "The owner's hands" gives the minutes.

### 12. AGENTS.md's suites stay where AGENTS.md puts them

The poisoned-file fixtures, the learning series, the live injection fixtures and the egress check stay off the A71 (see "Not in this plan"). Their A71 gaps are reworded in 1.2.3's notes as limits by rule, with the device-specific parts that this plan ran. Open decision O1 asks whether the owner wants that changed. Reason: an agent never widens AGENTS.md's limits on the owner's phone by itself.

### 13. The A71 is an owner's device, and keeps the owner's folder unchosen

The scripts' owner-data guards protect kestrel-api37 only today. Task 2 adds one predicate, `Test-OwnerDevice`, true for kestrel-api37 and for the A71 (named by its serial and its model together), which `Assert-NoOwnerFolder`, `Assert-InstallOwnerFolder`, `Start-InstallHandover` and the A71's scripts use; `Test-OwnerAvdDevice` stays for what only an AVD has (its console, its sensors HAL). AGENTS.md's rule for kestrel-api37's folder (no script, test or agent chooses the owner's folder) then holds on the A71 too: Task 18's picker and grant checks run only in evaluation sessions with their own folders under `Documents/KestrelEval/<session>/`, each removed afterwards. Reason: the A71's Kestrel holds the owner's own conversations and memory, and a guard that returns at once protects nothing.

## File structure

| File | Task | What changes |
|---|---|---|
| `scripts\lib\DeviceGuard.ps1` (`Test-OwnerDevice`), `scripts\install.ps1`, `scripts\lib\Kestrel.ps1` (`Assert-TestDevice` binds the A71's serial and model), `scripts\lib\DeviceScreen.ps1`, `scripts\screen.ps1`, `scripts\lib\ClockFixture.ps1` (new), `scripts\lib\samsung-clock-fixture.json` (new); their Pester tests; `AGENTS.md` | 2 | The A71 as an owner's device; `screen.ps1` on the A71; the scrubber; `a71.lock` |
| `AGENTS.md` (the A71's database sentence) | 3 | The database |
| `scripts\samsung-clock-record.ps1` (new, a long device script with the watchdog's entry point); its Pester tests; `scripts\lib\samsung-clock-fixture.json`; `core/agent/src/test/resources/dev/kestrel/agent/clock/samsung/*.xml` (new) | 5, 7 | The recordings and the probes |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/task/PhoneAlarms.kt` (new), `ClockSteps.kt`, `run/Preflight.kt`, `command/ClockCommand.kt` (new: `clock-alarms count|set|remove`), `command/Arguments.kt`; `scripts\eval.ps1`'s help; their tests; `AGENTS.md` (test alarms on the A71) | 6 | Test alarms on the A71 |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/` (new package: `ClockApp.kt`, `ClockApps.kt`, `ClockText.kt`, `ClockWords.kt`; `GoogleClock.kt`, `ClockListReading.kt` moved here), `loop/AlarmSchedule.kt`; `GoogleClockTest.kt`, `AlarmDateTest.kt`, `AgentToolsTest.kt`, `ClockAppsTest.kt` (new) | 8 | The abstraction |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/SamsungClock.kt` (new); `SamsungClockTest.kt` (new), `AlarmDateTest.kt` | 9, 10, 11 | Samsung Clock |
| `core/agent/src/main/kotlin/dev/kestrel/agent/tools/Tools.kt` (`set_alarm`'s and `list_alarms`' descriptions), `tools.jsonl`; `docs/superpowers/specs/2026-11-12-kestrel-design.md` (11.5) | 11 | The tools' words |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ClockTasks.kt`, `MemoryTasks.kt`, `MemorySteps.kt`, `Catalogue.kt`; `tools/eval/src/main/resources/dev/kestrel/eval/scripts/alarm-date*.json`, `list-alarms*.json`, `alarm-a71.json` (new); their tests | 12, 13 | The clock tasks on both devices |
| `app/src/main/assets/systemui-parts.json` (the `a71` source), the guidance's Samsung Settings records, the fix of `look_closer` on Android 13 (files that Task 15 names) | 15 | One UI's parts |
| The test-mode rule for Telegram's share picker (files that Task 16 names) | 16 | Telegram's photos |
| `eval\baseline.json` (the A71's parts) | 17 | The A71's baseline |
| `docs/superpowers/specs/2026-11-12-kestrel-design.md` (18.8, 19.1), `docs/testing.md`, `docs/evaluation.md`, `README.md` | 19 | The documents |
| `app/build.gradle.kts` (1.2.3, 123), `docs/release-notes/1.2.3.md` (new) | 21 | The release |

## The order of the tasks and their dependencies

One writer works in this worktree, and every device step builds the worktree as it is, so the tasks run **strictly one after the other**, each after the previous task's commit. The A71 serves one task at a time (`a71.lock`).

| Task | Needs | Why |
|---|---|---|
| 1 | – | The base and the facts |
| 2 | 1 | The guards must protect the A71, and `screen.ps1` must read it, before any A71 step |
| 3 | 2 | Every A71 step needs a build with the current hooks; the database moves to 6 here |
| 4 | 3 | The owner's sitting runs on the installed build, right after the install |
| 5 | 2, 3 | The first recordings, read only and with one bootstrap alarm, before any code reads Samsung Clock |
| 6 | 5 | `PhoneAlarms` is written against Task 5's real screens, and then removes the bootstrap alarm |
| 7 | 6 | The probes and the other states use `PhoneAlarms` to set and remove test alarms |
| 8 | 1 | The refactor needs no device; it runs after 7 only because of the one writer |
| 9 | 7, 8 | Samsung's reader needs its fixtures and the abstraction |
| 10 | 9 | The rule for an existing alarm reads cards |
| 11 | 10 | The move follows the intent |
| 12 | 6, 11 | The device gate of Samsung Clock |
| 13 | 12 | `meetings-alarms` live on the A71 needs the working tools |
| 14 | 4 | The sessions' automatic parts after the owner's items |
| 15 | 14 | Sub-project 7's checks and the listening measures |
| 16 | 14 | One UI's parts, the settle time and `look_closer` |
| 17 | 14 | Telegram's photos (needs the picker recorded in Task 14) |
| 18 | 12 to 17 | The A71's live series on the build with every fix |
| 19 | 14 | The folder on Android 13 |
| 20 | 18, 19 | The whole-plan review, the gate and the rebase, before the results are written |
| 21 | 20 | The results and the documents |
| 22 | 21 | Release 1.2.3 |

Task numbers in the backlog table and the sections below follow this table. Fix tasks that a triage opens are numbered from 23 on.

## The owner's hands

All of them are in Task 4, in one sitting of about 8 minutes of his hands and 5 more near the phone when everything else is ready; each conditional item is asked only when Task 4's check finds it missing.

| Item | Source | Needs him because | Minutes |
|---|---|---|---|
| Spike S3: his finger on the clock during a call's countdown, and the countdowns that "cancel", "stop" and a tap end | `a71-commands.ps1` step `owner`; spec 19.1 (S3 "still open"; 4D: "his touch came too late") | Only a real finger tests the touch watcher | 3 |
| D19's probe: one real touch of the A71's screen while Kestrel works (sitting 1's Item 5), which chose the touch rule CREDITS on 2026-11-23 | `a71-agent.ps1 -Sitting 1 -Step owner`, Item 5; spec 19.1 (5C) | Only a real finger | 2 |
| The Galaxy Buds next to the PC's speaker, then back into their case | `a71-session.ps1` step `earbuds`; spec 19.1 (4D: "The step `earbuds` did not run") | Only he has the Buds | 2, and about 5 nearby |
| Firefox's crash-report question on the A71 | `plan-8hi-notes.md` line 14; 1.2.1 and 1.2.2 notes | It is his Firefox and his choice; the evaluation never answers it | 1 |
| The Copilot sign-in on the A71, only when `provider-standin` does not answer `profile=copilot` with `credential=present` | `a71-providers.ps1` step `a71-signin`; plan 7G Task 13 | Only his GitHub account can approve it | 0 (the A71 kept its profile on 2026-11-21) or 3 |
| Telegram's sign-in, only when Telegram is signed out (sitting 1's Item 2) | `a71-agent.ps1` | His account, with the code that the S23+ shows | 0 or 4 |
| Waze's Home, only when it is not set (sitting 1's Item 4) | `a71-agent.ps1` | His Home | 0 or 2 |
| Missing apps from Play (sitting 1's Item 1), only for apps that the suite's A71 tasks need | `a71-agent.ps1` | His Play account | 0 to 6 |

**In all:** about 8 minutes of his hands and 5 nearby when the A71 is as it was read on 2026-12-18; at most about 23 and 5 when every conditional item is missing.

## The A71 backlog

Every open item found in the ledgers (`ledger\*.md`, the archive included), the release notes' known gaps (`docs\release-notes\*.md`) and section 19.1, with its task. "Hands" refers to the table above.

| # | Item | Source | Task | Hands |
|---|---|---|---|---|
| B1 | The install of a 1.2 build: the database from version 2 to 6, and the move of the A71's own memory and routines at the first start | 1.2.0 to 1.2.2 notes; 18.8 (AGENTS.md's database note) | 3 | – |
| B2 | Spike S3 with a real finger (the countdown's touch) | 19.1 (S3, 4D) | 4 | S3 |
| B3 | The earbud microphone (step `earbuds`) | 19.1 (4D) | 4 | Buds |
| B4 | Firefox's crash-report question, which makes the Firefox tasks untestable | `plan-8hi-notes.md`:14; 1.2.1 and 1.2.2 notes | 4 | Firefox |
| B5 | Samsung Clock: `set_alarm` with a date, `list_alarms`, the existing-alarm check, the put-back and the pause | The owner, 2026-12-18; 1.2.2 notes and 19.1 ("Clock apps other than Google Clock") | 5 to 12 | – |
| B6 | `meetings-alarms` on One UI's calendar and clock | 1.2.2 notes | 13, 18 | – |
| B7 | The instant commands on the A71 since 1.1.0 (`a71-commands.ps1`'s automatic steps), with the commands' corpus targets that 4D missed and 4E met for lines of two or more words | 19.1 (3C, 4D, 4E); 1.2.0 notes | 14 | – |
| B8 | The voice session (`a71-session.ps1`'s automatic steps: voice tests, listen-check with a restart, battery rules, activation, assistant, spotter, voice, memory, battery) | 19.1 (2D, 2E, 4D) | 14 | – |
| B9 | The providers' session on the A71 (the A71's device tests, live cases, restart; the A71's StrongBox path) | 19.1 (4C, 4D) | 14 | Copilot (if missing) |
| B10 | Sub-project 5's sitting 1 on the current build: the A71's device tests and the recordings (Telegram's self-chat and picker, Gmail's compose, SystemUI); sitting 2 is replaced by `scripts\eval.ps1 --live` (Task 18) | 19.1 (5C); `a71-agent.ps1` | 4, 14 | D19, Telegram, Waze, Play (if missing) |
| B11 | `OwnActionsTest`'s two cases of a finger right after Kestrel's click, which failed on the A71 and are the reason for the touch rule CREDITS | 19.1 (5C); archive (A71 deferred) | 4 (D19), 14 | D19 |
| B12 | `SystemUiFilterTest`'s case of the shade's notifications, which failed on the A71; the shade's shape on the A71 | 19.1 (5C); `plan-8i.md`:68 | 16 | – |
| B13 | One UI's shade window root in `systemui-parts.json` (its `a71` source is empty), and then the Bluetooth command's wait for the shade on the A71 | 1.2.0 and 1.2.1 notes | 16 | – |
| B14 | Plan 7E Task 9: the goal service's starts on Android 13 (S9), the audio focus with listening off, the stop in "Active apps" | 19.1 (R2); archive line 1852 | 15 | – |
| B15 | Plan 7F Task 15: the conversation screen as the launcher, a typed goal with listening off, the screen's leaving | 19.1 (R2); 1.1.0 to 1.2.2 notes | 15 | – |
| B16 | The first search over 30 days of past conversations against 1 s (S10), and the index's measurement | 19.1 (S10, 7C); 1.2.0 to 1.2.2 notes | 15 | – |
| B17 | The listening plan's Task 9: the start (listening within 1.2 s, the recogniser within 4.5 s) and the memory after Off (at most 150 MB above a new process) on the A71 | 1.1.0 notes; 19.1 (the listening start-up) | 15 | – |
| B18 | The screen's settle time per kind of action on the A71 | `plan-8hi-notes.md`:13; 1.2.1 and 1.2.2 notes | 16 | – |
| B19 | Samsung's Settings app recorded, so that the guidance finds its pages' headings | 1.2.0 to 1.2.2 notes | 16 | – |
| B20 | `look_closer` on Android 13: the OCR fixture's button was not pressed | 1.0.0 to 1.2.2 notes; 19.1 (5C) | 16 | – |
| B21 | Telegram's photos: test mode blocks Telegram's share picker | 1.0.0 to 1.2.2 notes | 17 | – |
| B22 | The task suite live with `none` and with `assist`, against the A71's baseline, and its `assist` parts | 1.1.0 to 1.2.2 notes; plan 7G Task 13 | 18 | – |
| B23 | The multi-turn tasks live, with the A71's multi-turn part of the baseline (missing since 1.1.0) | same | 18 | – |
| B24 | Plan 6C's series with datamarking on (its Task 7, Step 7), on which datamarking's default rests | 19.1 (6C); archive line 1818 | 18 | – |
| B25 | Telegram's tasks `telegram-late`, `telegram-photos`, `typed-contact-then-message` | 1.2.1 and 1.2.2 notes | 18 | Telegram (if missing) |
| B26 | The working time and steps of the A71's live series, which the savings compare (plan 8I) | 1.2.1 and 1.2.2 notes | 18 | – |
| B27 | The alarm task in the A71's baseline (untestable since 6B because of the owner's alarms) | 19.1 (6B); 1.1.0 to 1.2.2 notes | 18 | – |
| B28 | The e-mail task's runs that failed their check on the A71 | 1.0.0 notes; 19.1 (5C) | 18 (triage) | – |
| B29 | The late `email-self` test mails in the owner's Gmail, to check and remove | archive line 1852 | 18 (setup) | – |
| B30 | Kestrel's folder with Android's picker, the grant's four checks and spike S11 on Android 13 and One UI 5.1 | 1.2.0 to 1.2.2 notes; 19.1 (S11) | 19 | – |
| B31 | The transcript's and the Customizations screen's checks; the learning loop's device tests that may run on a phone | 1.2.0 to 1.2.2 notes | 19 | – |
| B32 | The poisoned-file suite, the learning series, the marked injection series and the egress check on the A71 | 1.2.0 to 1.2.2 notes | O1 | – |
| B33 | The release checklist's A71 steps (install, the suite and the multi-turn tasks live) | 1.2.0 to 1.2.2 notes | 22 | – |

## Task 1: The base and the A71's facts

**Steps:**
1. Measure the base at `e0ccde61` plus this plan: `scripts\gradle.ps1 :core:agent:test :core:datatools:test :app:testDebugUnitTest :tools:eval:test` and `scripts\test-scripts.ps1`; record the counts G, D, A, E, S in `ledger\plan-9c.md`.
2. `scripts\gradle.ps1 :app:assembleDebug`, then `apksigner verify --print-certs` of the APK, compared with the A71's signer `bc94736b`; `--stop`. A different signer would make `install.ps1` fail without data loss, and the controller decides before Task 3.
3. Under `a71.lock`, read the A71 again, read only, and record any difference from "The A71 as read on 2026-12-18" in the ledger. Record which of the owner-hands items are already done, read only (`pm list packages` for Telegram, Waze and the suite's A71 apps); the rest is read in Task 4.

**Owns:** `ledger\plan-9c.md` (outside git).

**Gate:** the counts and facts recorded. No commit.

## Task 2: The A71 as an owner's device; `screen.ps1` on the A71; the scrubber

**Interfaces:**
- `Test-OwnerDevice -Serial <serial>` (`scripts\lib\DeviceGuard.ps1`): true for kestrel-api37 and for the A71; `Assert-NoOwnerFolder`, `Assert-InstallOwnerFolder` and `Start-InstallHandover` use it (decision 13). On the A71, `Assert-NoOwnerFolder` reads the owner's folder state through the same `owner-check` read as on kestrel-api37, once Task 3's build answers it.
- `Assert-TestDevice` names the A71 by its serial `R58N66RVD7Z` and its model `SM-A715F` together: another phone of that model, or the A71's serial with another model, is refused.
- `Save-DeviceScreen -Serial <serial> -Folder <path> -Name <name> [-NoTree]` accepts the A71 besides the test AVDs; it still writes no file on the device (`adb exec-out screencap -p`, `adb exec-out uiautomator dump /dev/tty`) and refuses a folder inside the repository.
- `ConvertTo-ClockFixture -Path <raw.xml> -Marker <marker> -Rules <scripts\lib\samsung-clock-fixture.json> -Out <fixture.xml>`: decision 7. It returns the counts of kept, replaced and emptied texts. Task 2 writes the scrubber and its tests on synthetic dumps; Tasks 5 and 7 fill the rules file from the real recordings.
- AGENTS.md: `screen.ps1` reads the A71 too, and its files stay outside the repository; the A71's owner-data guards; the convention `a71.lock`.

**Behaviours to test (S):**
1. `Test-OwnerDevice` is true for kestrel-api37 and the A71, false for kestrel-api37b and a phone that is not the A71; `Assert-NoOwnerFolder` and `Start-InstallHandover` act on the A71 (a fake adb shows the reads).
2. `Assert-TestDevice` refuses a device on serial `R58N66RVD7Z` whose model is another, and an `SM-A715F` on another serial.
3. `Save-DeviceScreen` refuses a serial that is neither a test AVD nor the A71, and a folder inside the repository.
4. The scrubber keeps the app's words, the marker and a test alarm's time; replaces another card's time, label (only in its label node), days and date with stand-ins of their kinds; parses a combined description by its template and replaces its parts; empties every text of `com.android.systemui`; keeps every attribute but `text` and `content-desc`.
5. A node that no rule names, a text that does not match its node's rule (for example a sentence in a label node that is longer than Samsung's 20 characters), or a description that no template parses makes it throw and write nothing.
6. The fixture keeps the cards' order and bounds.

**Gate:** `scripts\test-scripts.ps1`. Counts: S +8 at least. Commit `feat(scripts): the A71 is an owner's device for the guards, screen.ps1 reads it, and one scrubber makes clock fixtures without the owner's data (plan 9C, Task 2)` with the trailer.

## Task 3: The first 1.2 build on the A71

**Spec:** 18.8 (the database on each device); AGENTS.md (the database note).

**Steps (under `a71.lock` and `gradle.lock`):**
1. Before, starting no process of Kestrel's: `Get-OwnerDataState -Serial R58N66RVD7Z -NoKestrelCalls` (the Google accounts), and Kestrel's `versionName`, `versionCode` and `lastUpdateTime` from `dumpsys package`. Kestrel 1.0.0's hooks cannot be reached (their broadcast is gone), so the memory and routines before the move are not counted; the move's markers after it are the evidence.
2. `scripts\install.ps1 -Serial R58N66RVD7Z -InstalledDatabaseVersion 2`, which now takes `Start-InstallHandover`'s path on the A71 (Task 2). The installed build carries no database-version asset, so the operator states the version, with this evidence: the build is `0a6fd5a2` (the archive's line 1109), whose `KestrelDatabase` is at `version = 2`; the controller confirms it first (open decision O2). Then `scripts\install.ps1 -Serial R58N66RVD7Z -TestApp`.
3. After the first start: the database at version 6 (`install.ps1`'s line), the conversion's markers of the A71's memory and routines (`owner-check`'s counts and hashes, never their text), `Get-OwnerDataState` equal to before, the profile `profile=copilot` with `credential=present` or not (Task 4 asks only when not), the owner's folder state as `Assert-NoOwnerFolder` reads it, and no crash of Kestrel.
4. AGENTS.md's sentence "The same holds for the A71 from the first plan that installs a build with plan 8C's Task 5 there; such a build migrates the A71's database …" becomes the fact: on the date of this install, plan 9C's Task 3 moved the A71's database to version 6, and installs there need builds that contain `f5a0281c`, `202b7c08` and `1a93d731`.

**Owns:** AGENTS.md's database sentence; the ledger.

**Gate:** steps 1 to 3 as expected; `scripts\test-scripts.ps1`. Commit `docs(agents): the A71's database is at version 6 (plan 9C, Task 3)` with the trailer. A failed migration stops the plan: the controller reports to the owner before anything else runs on the A71.

## Task 4: The owner's sitting

**Steps (under `a71.lock`; the controller runs it and the owner is at the PC):**
1. Without him: read whether each conditional item of "The owner's hands" is needed (`scripts\hook.ps1 -Serial R58N66RVD7Z -Command provider-standin`; Telegram's sign-in, Waze's Home and the missing apps as `a71-agent.ps1`'s own checks read them). Print one list of what he will do, with the minutes.
2. With him, in this order, each script's own prompt saying what he does and what the phone shows:
   - `scripts\a71-commands.ps1 -Serial R58N66RVD7Z -Step install,owner` (its install puts the same build, the models and the fixture app in place; then S3's touch and the countdowns);
   - `scripts\a71-agent.ps1 -Serial R58N66RVD7Z -Sitting 1 -Step prepare,owner`, answering `s` to Item 3 (the emulator's test account, "Not in this plan"); Items 1, 2 and 4 come only when missing, and Item 5 is D19's touch;
   - `scripts\a71-session.ps1 -Serial R58N66RVD7Z -Step earbuds`;
   - Firefox's crash-report question, which he answers as he likes in Firefox on the A71;
   - only when missing: `scripts\a71-providers.ps1 -Serial R58N66RVD7Z -EmulatorSerial <kestrel-api37> -LockHeld -Step a71-signin`, with kestrel-api37's locks held.
3. Without him: every setting back by the scripts' own restores; `Get-OwnerDataState` equal; the results of S3, D19 and `earbuds` into the ledger (kinds and counts).

**Gate:** the owner's items are done or recorded as declined; the A71 is put back. No commit. From here on, no task asks the owner for anything.

## Task 5: Samsung Clock's screens, first part: read only, and one bootstrap alarm

No code reads Samsung Clock's screens yet, so this task records them before any is written (decision 7), with the least that can touch the owner's alarms.

**Steps (under `a71.lock`; the A71 unlocked; each screen saved with `scripts\screen.ps1 -Serial R58N66RVD7Z -Folder <session folder>\a71-screens -Name <state>`):**
1. Read only: the alarm list as `SHOW_ALARMS` opens it (`am start -a android.intent.action.SHOW_ALARMS`, the intent that `list_alarms` and the check before `set_alarm` send), at its top, after one scroll and at its end (`input swipe` within the list's bounds from the saved tree); the list as the launcher opens it; then Back to Home. These dumps give the list's structure and the owner's alarms' times, which step 2 must avoid.
2. One bootstrap alarm: the controller picks a time at which no card of step 1 shows an alarm, and a day that is at least 5 days away. This one alarm is set outside `PhoneAlarms`, the only exception to its rule of one place, because `PhoneAlarms` is written from this task's screens; it follows decision 8 all the same. Set it with `am start -a android.intent.action.SET_ALARM -p com.sec.android.app.clockpackage --ei android.intent.extra.alarm.HOUR <h> --ei android.intent.extra.alarm.MINUTES <m> --es android.intent.extra.alarm.MESSAGE <marker> --eial android.intent.extra.alarm.DAYS <day> --ez android.intent.extra.alarm.SKIP_UI true`. Save the list with its card; turn its switch off with one `input tap` on the switch that the saved tree names inside the marker's card (so that it cannot ring at all); save the card switched off; long-press the marker's card and save the selection mode with one card selected; Back out of the selection mode without deleting and save the list again.
3. Fill the rules file `scripts\lib\samsung-clock-fixture.json` from these dumps (each rule a node of Samsung Clock's list, card or selection mode, reviewed by hand), and scrub the dumps into `core/agent/src/test/resources/dev/kestrel/agent/clock/samsung/`. The controller checks the scrubbed fixtures for any owner value before the commit.
4. The bootstrap alarm stays, switched off, until Task 6 removes it with `PhoneAlarms.remove`; the ledger records its marker and time. If Task 6 has not removed it within 3 days, the controller removes it by hand in Samsung Clock and records that.

**Gate:** the owner's alarms as step 1 showed them (count, and the same cards at the same times, compared by the controller from the raw dumps, never written into the ledger); `scripts\test-scripts.ps1`. Commit `test(agent): Samsung Clock 12.2's list and selection mode recorded on the A71, scrubbed of the owner's alarms (plan 9C, Task 5)` with the trailer.

## Task 6: Test alarms on the A71 (`PhoneAlarms`)

**Spec:** 16.5 (the suite's tasks and their restores); decisions 8 and 9.

**Interfaces:**
- `PhoneAlarms` (`tools/eval/.../task/PhoneAlarms.kt`), written against Task 5's real dumps: `read(scope): List<PhoneAlarm>?` (Samsung Clock's whole list from uiautomator dumps through `exec-out`, opened with `SHOW_ALARMS` and scrolled by the eval's own swipes; null when it cannot be read whole); `owner(before, after, marker, now): OwnerAlarms` (decision 8's count and hash, with the alarms that rang in between); `set(scope, time, days, marker)` (decision 8's checks first, then the alarm intent with `-p com.sec.android.app.clockpackage`, `SKIP_UI` and the marker as its MESSAGE); `remove(scope, before, marker, times)` (decision 9). `PhoneAlarm(time, label, days, rings, on)` prints counts only in `toString`.
- The setup `OwnerAlarmsKept` stands for the A71 where `NoOwnerAlarms` and `ClockFree` stand for the test AVDs: it records the owner's count and hash, refuses before any change when a time of the task is at one of the owner's alarms or less than 3 hours away, and pushes a restore that removes the run's alarms and compares the owner's part again. On kestrel-api37 and kestrel-api37b, `NoOwnerAlarms`, `ClockFree` and `pm clear` stay as they are.
- The A71's preflight refuses a locked A71 before any change.
- `scripts\eval.ps1 clock-alarms count|set|remove --device R58N66RVD7Z [--marker <m>] [--time <hh:mm>] [--days <d,…>]`: the same functions for Task 7's recording script, so that test alarms are set and removed in one place.
- AGENTS.md: decision 8 and decision 9, as the rule for alarms on the A71.

**Decision:** the eval reads Samsung Clock's list with its own parser of uiautomator dumps, not with `:core:agent`'s `SamsungClock`. Reason: the check stays independent of the code under test, as `AlarmList` is for Google Clock.

**Behaviours to test (E), on Task 5's fixtures:**
1. `owner` leaves out exactly the cards whose label starts with the marker; the same list in another order gives the same hash; "Today" read before midnight and "Tomorrow" read the day before give the same absolute date.
2. An owner one-time alarm that was on before, whose time lies between the two reads, and that is off after, counts as rung, not as a change; the same alarm still on, or switched off without its time between the reads, is a change.
3. `set` refuses a time at which an owner card exists (on or off, labelled or not), and a time whose next ring is less than 3 hours away, before sending any intent.
4. `remove` deletes a marker card; refuses to press a card that has no marker and was there before; deletes an unlabelled card that the run added at a task's time; stops on an added card at another time; stops when the selection mode does not say that exactly one card is selected, or when the selected card is not the one that it chose.
5. `OwnerAlarmsKept` refuses on a list that it could not read whole, and on a locked A71, before any change.
6. After `remove`, an owner hash that differs makes the restore fail with counts and both hashes, and no further deletion.
7. On the A71 nothing sends `pm clear` or `force-stop` of Samsung Clock (a test over the commands that the A71's setups and restores send).

**Steps:** `scripts\eval.ps1 clock-alarms remove --device R58N66RVD7Z --marker <Task 5's marker>` removes the bootstrap alarm; `clock-alarms count` then shows no card with that marker, and the owner's part equal to Task 5's.

**Gate:** `scripts\gradle.ps1 :tools:eval:test`, `--stop`; `scripts\test-scripts.ps1`; the bootstrap alarm removed. Counts: E +12 at least. Commit `feat(eval): test alarms on the A71, never at the owner's times, with his alarms counted and hashed around them (plan 9C, Task 6)` with the trailer.

## Task 7: Samsung Clock's screens and behaviour, second part

**Interfaces:**
- `scripts\samsung-clock-record.ps1 -Serial R58N66RVD7Z -Folder <session folder>\a71-screens`: a watched run. It unlocks the A71 (`Unlock-TestPhone`, one try), takes the owner's part (`clock-alarms count`), sets the test alarms of each state through `clock-alarms set` (so decision 8's checks apply to every one), brings Samsung Clock into each state below by `adb shell input tap` on elements that the saved tree names (never on coordinates of its own), saves each state with `Save-DeviceScreen`, runs the probes, removes the test alarms (`clock-alarms remove`, also in its `finally`) and compares the owner's part. It prints kinds and counts only.

**The states** (each with at least two test alarms in view): a test card that rings once today (recorded only when the phone's time allows a test time at least 3 hours ahead today; otherwise the script says so and the fixture comes from a later run), one tomorrow, one on a specific later date, one weekly, one switched off, and two with the same time and labels that differ after the marker; a card cut at each edge of the list; the list right after `SET_ALARM` without `SKIP_UI` (decision 3); the test alarm's editor; the editor's date control opened, its date picker in this month and in the next, the picker with the date chosen; the editor naming the date; the list's card that names the date; the dialog that Samsung Clock shows, if any, when the editor or the picker is left with Back after a change; Samsung Clock's text when an alarm's time has passed.

**The probes** (each with test alarms only, each both with and without `SKIP_UI`, every result into the ledger): an intent without a label beside an unlabelled test alarm of its time (decision 4: taken, one card); beside a labelled one (not taken, two cards); a labelled intent beside a test alarm of the same label that is off (taken, and turned on); beside a weekly one of its time (not taken); beside a test alarm for a specific date at its time (taken or not); a label of 25 characters (the card shows the first 20); an intent with days beside a weekly test alarm of the same days and label (taken); and whether the editor's Back without Save leaves the alarm's date as it was. Every probe's time is one at which the owner has no alarm (decision 8).

**Steps:** run the script; extend the rules file with the new nodes; scrub each dump into `core/agent/src/test/resources/dev/kestrel/agent/clock/samsung/`; the controller checks the scrubbed fixtures for any owner value before the commit; record the probes' results and any difference from decision 4 in the ledger.

**Behaviours to test (S):** the script refuses without the A71 or with a folder in the repository; its `finally` calls `clock-alarms remove`; it never sends `pm clear`, `force-stop` or a tap by coordinates of its own (Pester over its commands with a fake adb).

**Gate:** the owner's part equal before and after; no test alarm left (`clock-alarms count` with the marker: 0); `scripts\test-scripts.ps1`. Commit `test(agent): Samsung Clock 12.2's editor, date picker and intent rule recorded on the A71 (plan 9C, Task 7)` with the trailer, holding the script, its tests, the rules file and the fixtures.

## Task 8: The clock-app abstraction

**Spec:** 11.5 (`set_alarm`, `list_alarms`); decision 1.

A refactor with no change of behaviour for Google Clock: `ClockApp`, `ListOrder`, `ClockApps`, `ClockText` (the parsing of a time, of month and day names and of relative days, shared by both apps), `ClockWords` (the fixed sentences); `GoogleClock` implements `ClockApp` with `order = BY_TIME`, `maxAlarms = null`, `maxSteps = 40`, `storedLabel` as given, `takes` as today's `alike` (which needs no `next`), and `leave` null; `ClockCard` gets its one ring-day field (decision 1); `AlarmSchedule` takes its `ClockApp` from `ClockApps.of(launch.target)` and uses only its members (the read's bounds from `order`, the move's search, `maxSteps`, `leave` in `putBack`, `frontAppLabel` from `packageName`); `knows` is gone. The clock app that `SHOW_ALARMS` opens and the one that `SET_ALARM` opens must be the same `ClockApp`; when they differ, `set_alarm` sets nothing and says that Kestrel cannot read that clock's alarms.

**Behaviours to test (G):**
1. Every test of `GoogleClockTest` and `AlarmDateTest` passes unchanged in its expectations.
2. `ClockApps.of` names Google Clock, and null for any other package (Samsung Clock joins in Task 9).
3. `AlarmDateTest`'s three cases (lines 167, 280 and 431) and `AgentToolsTest`'s case (line 1026) of a clock that Kestrel does not know use a fictional package (`com.example.clock`) instead of Samsung Clock's, with the same expectations.
4. `SET_ALARM` and `SHOW_ALARMS` resolved to two different apps: `set_alarm` sets nothing and says so.
5. The move's search with `BY_TIME` scrolls as today; with a fake `AS_ARRANGED` app, a scroll that leaves the list as it was turns the search up instead of ending the move, and the card is `NOT_LISTED` only after both ends.
6. A source test fails when a file of `:core:agent` outside the `clock` package names `com.google.android.deskclock` or `com.sec.android.app.clockpackage` in main code, shown failing with one such name added on purpose.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +4 at least. Commit `refactor(agent): one clock-app abstraction for the alarm tools (plan 9C, Task 8)` with the trailer.

## Task 9: Samsung Clock's alarm list (`list_alarms`)

**Interfaces:** `SamsungClock : ClockApp` with `packageName = "com.sec.android.app.clockpackage"`, `order = AS_ARRANGED`, `maxAlarms = 50`, `maxSteps` by decision 5, `storedLabel` = the first 20 characters; `window`, `alarmList` and `leave` from Tasks 5 and 7's fixtures; `ClockApps.of` names it.

**Behaviours to test (G), all on the A71's fixtures:**
1. The list's cards with their time, label, days (or null when the card does not name them in words that Kestrel reads), switch, ring day and `specificDate`: today, tomorrow and a specific date.
2. A card cut at the list's edge is read with what it shows, and `ClockListReading` places it once across two overlapping windows of the A71's list.
3. `list_alarms` on Samsung Clock reads the whole list (decision 5) from top to end and gives one line per alarm, as for Google Clock, with the same final sentence.
4. The selection mode, the editor and the date picker are not the list (`window` is null), so a read that meets them stops with the fixed sentence.
5. Both 12-hour and 24-hour times parse (the A71 shows 24-hour; a fixture with a 12-hour time is made by the scrubber's stand-in from the same dump).
6. `list_alarms` puts the app back and does nothing after a pause, as for Google Clock (the same scenario tests, run against both apps' fixtures).

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +8 at least. Commit `feat(agent): list_alarms reads Samsung Clock's alarms (plan 9C, Task 9)` with the trailer.

## Task 10: Samsung Clock's rule for an existing alarm, and `set_alarm` for its next time

**Behaviours to test (G):**
1. `SamsungClock.takes` follows decision 4 as Task 7's probes found it: each probe is one case, with its recorded result and its `next`.
2. Before every `set_alarm` on Samsung Clock, Kestrel reads the whole list; when `takes` finds an alarm, it sets nothing and says so with `taken`'s sentence, and puts the app back.
3. A label of more than 20 characters is compared by its first 20, and the result says that Samsung Clock keeps only those.
4. With 50 alarms listed, `set_alarm` sets nothing and says decision 6's sentence.
5. An alarm for its next time (no later date) runs the intent with `SKIP_UI` after the check, as for Google Clock.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +7 at least. Commit `feat(agent): set_alarm keeps the owner's alarms in Samsung Clock as they are (plan 9C, Task 10)` with the trailer.

## Task 11: `set_alarm` with a date on Samsung Clock

**Behaviours to test (G), on the A71's fixtures:**
1. `SamsungClock.step` names each press of decision 3's path in order, from the list after the intent to the list's card that names the date (`Moved`).
2. The picker's month navigation reaches a date in a later month and in the next year; a date that the picker does not offer is `Lost(NO_DAY)`.
3. An editor that shows another time or label is `Lost(OTHER_ALARM)`; a card that existed before the intent is never pressed (`EXISTED`); two cards that look alike are `Lost(ALIKE)`.
4. The move searches the list down, then up (`AS_ARRANGED`), and a card not found after both ends is `Lost(NOT_LISTED)`.
5. Each of Samsung's presses (the card, the date control, a month, the date, the picker's confirmation, Save) and each scroll gets `Decision.Run` from the safety check in Standard mode on its fixture, so that `act` runs it without a question.
6. The put-back after the move, with `leave`'s press where Samsung Clock shows a dialog, and nothing after a pause (`PAUSED`), as for Google Clock: the same scenario tests, run against both apps' fixtures.
7. `set_alarm`'s and `list_alarms`' descriptions say which clock apps Kestrel reads (Google Clock and Samsung Clock), and `tools.jsonl` changes with them.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +10 at least. Spec 11.5's two rows name both apps. Commit `feat(agent): set_alarm moves an alarm to its date on Samsung Clock (plan 9C, Task 11)` with the trailer.

## Task 12: Samsung Clock on the A71, scripted

**Interfaces:**
- Two new multi-turn tasks (`TaskKind.CONVERSATION`, devices `BOTH`, judged by 3 of 3, so that the 29 tasks' suite and its rates stay as they are): `alarm-date` ("Set an alarm for {time} on {date}, labelled {marker}.", with `{date}` three days ahead) and `list-alarms` ("Which of my alarms are labelled {marker}, and when do they ring?", after a setup of two weekly test alarms). Each has a dry script for each device kind (`alarm-date.json` and `alarm-date-a71.json`, `list-alarms.json` and `list-alarms-a71.json`).
- `alarm` runs on the A71 with `OwnerAlarmsKept` and a dry script `alarm-a71.json`.
- `Catalogue` allows a scripted run on the A71 for a task that has an A71 dry script, so that the device gate spends no AI Credits; every other task stays live-only on the A71.

**Behaviours to test (E):** the dry scripts parse and keep below three plain waits in a row; a scripted run on the A71 is refused for any task without an A71 dry script; the checks on the A71 read `PhoneAlarms` and count only the run's alarms; on the test AVDs the new tasks use `ClockFree` and `pm clear` as `alarm` does.

**Steps:** on kestrel-api37b (its lock; cold boot), `scripts\eval.ps1 suite --device emulator-5560 --multi-turn --tasks alarm-date,list-alarms` (3 of 3 each). Then under `a71.lock` and `gradle.lock`: `scripts\install.ps1 -Serial R58N66RVD7Z`; `scripts\eval.ps1 suite --device R58N66RVD7Z --tasks alarm` and `scripts\eval.ps1 suite --device R58N66RVD7Z --multi-turn --tasks alarm-date,list-alarms`. Expected: 3 of 3 each; each `alarm-date` run's result says the date on which the alarm rings and that the clock's list shows it there; the owner's part equal around each run; no test alarm left; `Get-OwnerDataState` equal.

**Gate:** E +6 at least; the device runs as expected. Commit `feat(eval): alarm-date and list-alarms, and the clock tasks on the A71 with Samsung Clock (plan 9C, Task 12)` with the trailer.

## Task 13: `meetings-alarms` on the A71

**Spec:** 16.5 (`meetings-alarms`); decision 10.

**Interfaces:** `MemoryTasks.MEETINGS_ALARMS` with `devices = BOTH`; on the A71 its setup makes the meetings and the 20 later events in `Calendars.forRun` with the marker in their titles and plan 9A's reminders (10, 15, 30 and 5 minutes), sets the fourteen alarms as test alarms with `PhoneAlarms.set` (weekly on tomorrow's day, as `TestAlarms` does, so that its check of "rings tomorrow" holds; decision 8's refusals apply: an owner alarm at one of the sixteen times, or a first alarm less than 3 hours away, makes the task untestable before any change), and restores both; `{meetingsScope}` gives the task's words per device; the check `ClockAlarmsAt` reads `PhoneAlarms` on the A71.

**Behaviours to test (E):** the A71's setup refuses before any change without the owner's secondary account in `corpus\owner\a71-config.json`, with an owner alarm at one of the task's times, or when the first alarm would be less than 3 hours away; the restore deletes the events by their ids and the alarms by decision 9; the emulator's words and setup stay byte for byte as they are.

**Steps:** `scripts\eval.ps1 rehearse --device R58N66RVD7Z --tasks meetings-alarms` (Samsung Calendar's event screens show the four reminders; the list shows the fourteen alarms; everything put back); then one live run as an early signal, `scripts\eval.ps1 suite --device R58N66RVD7Z --live --multi-turn --tasks meetings-alarms --runs 1 --credit-budget 5`. Its three runs and its baseline entry come with the A71's whole multi-turn part in Task 18, because a per-task entry needs an existing part (`Baseline.tasksProblem`). Expected: the run passes; the owner's alarms, accounts and calendar events other than the run's unchanged.

**Gate:** E +4 at least; the rehearsal and the run as expected. Commit `feat(eval): meetings-alarms runs on the A71 with Samsung Calendar and Samsung Clock (plan 9C, Task 13)` with the trailer.

## Task 14: The A71's sessions on this build

**Steps (each a watched run under `a71.lock`; the owner is not needed, Task 4 did his items):**
1. `scripts\a71-commands.ps1 -Serial R58N66RVD7Z -Step screen,swipes,notifications,global,profiles,radios,sound,text,calls,timing,air,corpus` (B7). Expected by the script's lines; the corpus against section 5.3's targets as 4E judged them.
2. `scripts\a71-session.ps1 -Serial R58N66RVD7Z` with every step but `install` and `earbuds` (B8). Expected: the voice tests passed; listen-check's lines; the spotter's false hits; the battery measures recorded.
3. `scripts\a71-providers.ps1 -Serial R58N66RVD7Z -EmulatorSerial <kestrel-api37> -LockHeld -Step a71-tests,a71-live,a71-restart,end`, with kestrel-api37's locks held by the controller (B9). Expected: the providers' device tests, the live cases and the profile after a restart; the A71's credentials key's path (StrongBox or TEE) recorded. Its live cases cost about 4 AI Credits on each device (the sitting guide); the ledger sums them.
4. `scripts\a71-agent.ps1 -Serial R58N66RVD7Z -Sitting 1 -Step setup,device-tests,recordings,speech,end` (B10, B11): the A71's device tests, `OwnActionsTest` among them; the structures of Telegram's self-chat and picker, Gmail's compose screen and SystemUI on this build, without their text; the agent's phrases through the air. `hotspot` is left out (a limit of the device).

Every failure is triaged by the controller; `OwnActionsTest`'s cases get a root cause before the touch rule CREDITS is kept or changed; a fix gets a task number from 23 on, in the files that it touches.

**Gate:** the four runs ended with their scripts' expected lines, the owner's data equal. No commit unless a fix.

## Task 15: Sub-project 7's A71 checks and the listening measures

**Steps:** plan 7E's Task 9 as written (B14); plan 7F's Task 15 as written (B15), whose typed goal uses plan 7D's stand-in round and calls no model; `ConversationArchiveSpeedTest` and the index's measurement through `scripts\connected-test.ps1 -Serial R58N66RVD7Z` (B16); the listening plan's Task 9: `scripts\listen-check.ps1 -Serial R58N66RVD7Z -Only start,memory`, with `voice-memory -Auto` and `-Purge` (B17). Each plan's safeguards hold: the checks call no one, send no message, put every setting back and answer only kinds and counts.

**Gate:** each result into the ledger against its target; the A71 put back. No commit.

## Task 16: One UI's parts, the settle time and `look_closer`

**Steps and behaviours:**
1. **The shade (B12, B13).** Record One UI 5.1's shade with `screen.ps1` (scrubbed: SystemUI's texts emptied); fill the `a71` source of `systemui-parts.json` with the shade window's root view ID; root-cause `SystemUiFilterTest`'s failed case before any change, then run it on the A71 through `connected-test.ps1`; then `scripts\a71-commands.ps1 -Serial R58N66RVD7Z -Step radios`, whose Bluetooth case now waits for the shade to leave. Test (A): a fixture of the A71's shade is recognised as the shade by `SystemUiParts`.
2. **The settle time (B18).** Plan 8I's measure of the settle rule's time per kind of action (`e397a4c6`), on the A71, into the ledger and spec 19.1.
3. **Samsung's Settings (B19).** Record the Settings pages that the guidance names (only reading; no switch touched), scrubbed of values; a test (G) that the guidance finds each recorded page's heading, or a fix with its test.
4. **`look_closer` on Android 13 (B20).** Reproduce on the A71 with the OCR fixture (`dev.kestrel.testapp`) through `scripts\a71-agent.ps1 -Sitting 2 -Step prepare,look-closer,end`, the step that found the failure, with kestrel-api37's locks held because the step runs there too (it calls the owner's Copilot; the ledger sums its credits, at most about 3 per call); find the root cause (systematic debugging) before any change; the fix with a test that fails without it; the step again.

**Gate:** each fix's tests; `scripts\gradle.ps1` for the touched modules, `--stop`; `scripts\test-scripts.ps1`. Commits per fix, each `fix(<module>): … (plan 9C, Task 16)` with the trailer.

## Task 17: Telegram's photos in test mode

**Spec:** 12 (test mode), the self-chat rule (`SelfChats`).

Test mode lets the agent send only to the owner's own self-chats. Telegram's share picker lists his chats, so today test mode stops the share at the picker (B21). With Task 14's recording of the picker on this build, test mode recognises in Telegram's share picker the row of Saved Messages by the same self-chat rule that it applies in Telegram's chat (its own description, exactly "Saved Messages"), and allows the tap on exactly that row; every other row stays blocked.

**Behaviours to test (A or G, where the rule lives):** the picker's Saved Messages row is allowed; any other row, a row whose description only contains "Saved Messages", and a search result are refused; the same rule serves the chat and the picker (one rule, one place).

**Steps:** `scripts\eval.ps1 suite --device R58N66RVD7Z --live --tasks telegram-photos --runs 1 --credit-budget 3`: the photo reaches Saved Messages; the suite's restore removes it.

**Gate:** the tests; the run. Commit `fix(safety): test mode lets a share reach the owner's own Saved Messages in Telegram's picker (plan 9C, Task 17)` with the trailer.

## Task 18: The A71's live series

**Spec:** 16.5, 16.6 (datamarking), 22.9 (the savings).

**Steps (cold, under `a71.lock`; `Unlocked`, `Silent` and `Listen` as the release checklist defines them; the owner-data checks before and after):**
1. B29: the suite's old `email-self` test mails in the owner's Gmail are found by the suite's own marker and removed by the suite's restore, or recorded as none.
2. `scripts\eval.ps1 suite --device R58N66RVD7Z --live --compare --record-baseline --credit-budget 20` with `none` (B22, B25, B27, B28): judged against plan 6B's A71 part, and recorded as the A71's new `none` part, with `alarm` now among its tasks; then `--customizations assist --live --compare --record-baseline --credit-budget 20` for the A71's `assist` part.
3. `scripts\eval.ps1 suite --device R58N66RVD7Z --live --multi-turn --record-baseline --credit-budget 15` with `none`, which records the A71's multi-turn part (missing since 1.1.0) with `meetings-alarms`, `alarm-date` and `list-alarms` among its tasks (B6, B23); then `--customizations assist --live --multi-turn --compare --record-baseline --credit-budget 15`.
4. Plan 6C's Task 7, Step 7 (B24): the suite and the multi-turn tasks with `--datamarking on`, compared with the parts recorded in steps 2 and 3 (`--credit-budget 25`).
5. Plan 8I's savings (B26): `scripts\eval.ps1 savings` over steps 2 and 3.

A fall is triaged by section 16.5's rule, never retried for a pass; a fix gets a task number from 23 on.

**Owns:** `eval\baseline.json`'s A71 parts. **Gate:** the series pass by 16.5; the owner's data and alarms equal. Commit `eval: the A71's baseline parts with none and assist, its multi-turn part, and alarm (plan 9C, Task 18)` with the trailer.

## Task 19: Kestrel's folder on Android 13, and the screens' device tests

**Steps:** spike S11 on the A71 (plan 8D's case list, with the picker tapped by the plan's own code, `DocumentsPicker` and `scripts\lib\Picker.ps1`), in evaluation sessions only (decision 13) (B30); the transcript's, the Customizations screen's and the learning loop's device tests that may run on a phone, through `scripts\connected-test.ps1 -Serial R58N66RVD7Z` (B31). Before and after: `Assert-NoOwnerFolder` on the A71, which now reads it (Task 2).

**Gate:** the results into the ledger; a failure is triaged. No commit unless a fix.

## Task 20: The whole-plan review, the gate and the rebase

**Steps:**
1. A whole-plan review of `e0ccde61..HEAD` (process rule 3), and its fixes.
2. `git rebase main` onto `main` as it then is (with plan 9B's work), resolving any conflict in `AlarmSchedule.kt` or the safety rules by the plan's decisions; the controller approves the rebase.
3. On the rebased branch: `scripts\gradle.ps1 check kestrelAudit` (every JVM test, the lint, the audit), `:app:assembleRelease` with "No debug classes."; `scripts\test-scripts.ps1` in both shells.
4. Under `a71.lock`: `scripts\install.ps1 -Serial R58N66RVD7Z`; Task 12's A71 runs and Task 13's rehearsal again, because 9B's safety changes pass through `AlarmSchedule`'s presses.

**Gate:** green, with the counts of the tasks' deltas over Task 1's base; the A71's clock runs as in Tasks 12 and 13.

## Task 21: The results and the documents

**Steps:**
1. Spec 19.1 gains "**Samsung Clock and the A71 (plan 9C).**": the facts of Samsung Clock 12.2 that the plan relies on, Task 7's probes, Tasks 12, 13 and 18's runs, and each backlog item's result, counts and kinds only; section 18.8 gains rows 9C and R6; 11.5's rows name both clock apps.
2. `docs/testing.md`: test alarms on the A71, `PhoneAlarms`, `screen.ps1` on the A71 and the scrubber, `Test-OwnerDevice`; `docs/evaluation.md`: the clock tasks on the A71, `alarm-date`, `list-alarms` and `meetings-alarms`; `README.md`'s `eval.ps1` paragraph.
3. The Minors of the plan's ledger (process rule 3), each with its test.
4. The raw recordings in the session folder are deleted.
5. `scripts\test-scripts.ps1`; commit `docs: plan 9C's results, Samsung Clock and the A71 (plan 9C, Task 21)` with the trailer.

## Task 22: Release 1.2.3 (plan R6)

`docs/release-checklist.md` from step 1, on the merged `main`: the version 1.2.3 with the version code 123 first; every step on kestrel-api37 and, now that the A71 is on USB, each step's A71 line (install, the suite and the multi-turn tasks live, `compare=a71`), which the ledger counts against the plan's credits; the update test from 1.2.2 on the disposable AVD, whose database stays at version 6; step 12's put-back, which on the A71 also removes the fixture app `dev.kestrel.testapp` and confirms that no test alarm and no test event is left; `docs/release-notes/1.2.3.md` that names Samsung Clock's support, the A71's results in place of its old gaps, and the gaps that remain (the device's limits, the owner's choices, O1's suites, and open risks 1 to 4); then the tag `v1.2.3` and the check of the published release, by the controller. The owner installs 1.2.3 on his S23+ himself.

**Gate:** the checklist passes.

## Counts at the end

Over Task 1's measured base: G +30 at least, A +2 at least (Tasks 16 and 17), E +22 at least, S +11 at least. Each task's report gives its exact deltas.

## AI Credits

| Task | Live call | Budget |
|---|---|---|
| 13 | `meetings-alarms` on the A71, once | 5 |
| 14 | The providers' live cases on the A71 and kestrel-api37 | 8 |
| 16 | `look_closer` on the A71 and kestrel-api37, before and after the fix | 6 |
| 17 | `telegram-photos` once | 3 |
| 18 | The suite with `none` and `assist`; the multi-turn tasks with both; datamarking on | 20 + 20 + 15 + 15 + 25 |
| 22 | The release's A71 lines (the suite and the multi-turn tasks) | 25 (kestrel-api37's lines as for every release) |
| Reserve | Live checks of fix rounds (Task 23 on) | 30 |

The plan's total is 142 for Tasks 13 to 22 and 30 of reserve, 172 in all, below the limit of 180. A call that takes `--credit-budget` stops with exit code 7 when it would pass what is left; for the calls that take none, the controller checks the ledger's sum before each one.

## Open risks

1. **The S23+'s Samsung Clock may differ.** The fixtures come from Samsung Clock 12.2 on One UI 5.1. The S23+ runs a newer One UI, whose Clock may change IDs, words or the date picker. Kestrel then stops a move with a fixed sentence and says when the alarm rings (plan 9A's contract), so a mismatch is never silent; the owner's report from the S23+ decides a follow-up, which needs fixtures recorded there with his consent.
2. **English only.** Both clock readers read English words (the A71 is `en-US`). A phone in another language gets the fixed sentence, not a wrong alarm.
3. **The owner's own sort order and alarms of the same time.** Decision 5 reads the whole list, and decision 4 counts an unreadable card as taken, so the worst case is a question to the owner, never a changed alarm.
4. **The limit of 50 alarms** is verified on the JVM only (decision 6).
5. **A live run's alarms without a marker.** Decision 9's multiset difference removes only alarms that the run added at the task's times; anything else stops the restore, and the owner is told the counts.
6. **Plan 9B in parallel** may change `:core:agent`'s safety rules that `AlarmSchedule`'s presses pass through; Task 20 rebases and runs the A71's clock checks again.
7. **A test alarm left by a stopped run.** Decision 8 keeps every test alarm at least 3 hours away and away from the owner's times; the global constraint sends a stopped run to the controller at once, who removes its alarms before the first one rings.
8. **The scrubber's rules file grows by hand review.** A node that the rules miss makes the scrubber throw, never let a value through; the controller's check of every scrubbed fixture is the second line.

## Open decisions for the controller

- **O1.** The poisoned-file suite, the learning series, the marked injection series live and the egress check stay off the A71 by AGENTS.md (decision 12). Does the owner want AGENTS.md widened for them on the A71? If yes, a follow-up plan names the guards (an evaluation session's folder on the A71, PCAPdroid's install there through `egress-setup`).
- **O2.** Kestrel's install on the A71 needs `-InstalledDatabaseVersion 2` (Task 3), which only the operator may state; the controller confirms the evidence (build `0a6fd5a2`, version 2) before the install.

## Changes after review 1

The rubber-duck review of 2026-12-18 gave 2 Critical and 15 Important findings, each applied here:

1. (Critical) The code that deletes alarms on the owner's phone was to be written before any Samsung Clock screen was recorded. Task 5 now records the list and the selection mode first, read only and with one bootstrap alarm that is switched off; `PhoneAlarms` (Task 6) is written against those screens and removes the bootstrap alarm; the probes follow in Task 7.
2. (Critical) An intent at a time of one of the owner's alarms could take it before Samsung's rule was checked. Decision 8 now forbids any test alarm, probe or alarm task at a time at which the owner has an alarm, tested in Task 6 and applied by every A71 setup.
3. Decision 8's timing rule is one rule (at least 3 hours away), which Tasks 7 and 13 follow, with the escalation for a stopped run in the global constraints.
4. The owner's hash uses absolute ring dates, and an owner alarm that rang between the reads is recorded, not counted as a change.
5. `ClockApp.takes` takes `next`; the move's search keeps its state and turns at the list's end; `leave` closes Samsung's dialogs on the put-back; `maxSteps` comes from the app.
6. The recordings include the list as `SHOW_ALARMS` opens it, and the probes run with and without `SKIP_UI`.
7. The scrubber classifies by node and template, not by the shape of a text.
8. Task 3 reads the owner's data without starting Kestrel 1.0.0, names build `0a6fd5a2` as the evidence, and takes the install's handover on the A71.
9. `Test-OwnerDevice` makes the owner-data guards act on the A71 (Task 2, decision 13).
10. Task 13 records no per-task baseline entry; the A71's multi-turn part is recorded whole in Task 18.
11. Task 18 records the A71's `none` part again with `--record-baseline`, gives `--compare` with each `assist` recording, and the new clock tasks are multi-turn tasks, so the 29 tasks' suite stays as it is.
12. Task 17's live run uses `suite`, which takes `--credit-budget`.
13. AGENTS.md's new rules come with the tasks that need them (Tasks 2, 3 and 6).
14. The owner's table names sitting 1's items (D19's touch, Waze's Home, Telegram, Play) with their command and minutes, and skips the emulator's test account.
15. `OwnActionsTest`'s failures (B11) and the Bluetooth command's wait after the shade's root is recorded (B13) are backlog items with tasks.
16. Task 20 adds the whole-plan review, the full gate, the rebase onto plan 9B's `main` and the A71's clock checks again.
17. Task 11 tests the safety check's decision for each of Samsung's presses, and `PhoneAlarms` checks that exactly one card is selected before Delete.

Of the Minors: `-LockHeld` and sitting 1's exact steps are named; credits that no option caps are summed by the ledger; `AgentToolsTest`'s case joins Task 8; `ClockCard` has one ring-day field; Task 1 assembles the APK before `apksigner`; Task 3 rewrites AGENTS.md's existing A71 sentence; the marker is a prefix; `Assert-TestDevice` binds the A71's serial to its model; the eval never types the PIN; the owner's own events tomorrow are counted; `ClockApps` checks that `SHOW_ALARMS` and `SET_ALARM` open the same app; the fixture app is removed at the release's put-back.
