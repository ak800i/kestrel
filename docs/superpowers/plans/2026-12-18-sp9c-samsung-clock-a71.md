# Samsung Clock and the A71 Backlog (Plan 9C) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

This plan is `docs/superpowers/plans/2026-12-18-sp9c-samsung-clock-a71.md`. It follows process rule 1 (`.superpowers\sdd\ledger\process.md`): it specifies behaviour, not finished code. Each task gives the interfaces that other tasks depend on, the decisions with their reasons, the behaviours that its tests must cover, the files that it owns, and its gate. The implementer writes the code test-first and shows every new test failing (process rule 2).

**Goal:** Kestrel's alarm tools work with Samsung Clock (`com.sec.android.app.clockpackage`), the clock app of the owner's S23+ and of the Galaxy A71, as they work with Google Clock since plan 9A: `set_alarm` with a date sets a one-time alarm on a later day; `list_alarms` reads Samsung Clock's alarms with their states; the check for an existing alarm runs before every `set_alarm`; and the put-back and the pause behave as they do for Google Clock. The plan then closes the whole A71 backlog, every open item of the ledgers, the release notes' known gaps and section 19.1, and ends with release 1.2.3.

**Why now** (the owner, 2026-12-18 16:35, `ledger\process.md`): "Samsung Clock support is a must"; the A71 is connected again; "do the whole A71 backlog too". Release 1.2.2's notes say that its alarm tools work with Google Clock only and that none of plan 9A ran on the A71.

**Architecture:** One clock-app abstraction in `:core:agent` (`ClockApp`), with one implementation for Google Clock and one for Samsung Clock, and one registry (`ClockApps`) that names the implementation for a package together with what Kestrel may do with it (read, check, move). `AlarmSchedule` and `ClockListReading` become app-neutral, and a read of the list is either complete or explicitly incomplete; every change compares the whole list before and after. Samsung Clock's alarms are read from its screen, because its alarm provider is closed to other apps on the A71 (decision 2). The owner's phone is protected at three levels: the scripts' and the evaluation's owner-data guards act on the A71 (decision 13); inside an evaluation session on the A71, Kestrel itself allows only the run's authorized test alarms and denies every other change in the clock app (decision 14); and `:tools:eval`'s `PhoneAlarms` reserves a marker and times that collide with nothing of the owner's, writes a durable recovery record before each change, and deletes only what provably belongs to the run (decisions 8 and 9). The backlog part first audits and corrects the A71's session scripts, then runs them and the evaluation series on this plan's build, in an order that needs the owner's hands once, for about 5 minutes.

**Tech Stack:** Kotlin 2.4.21, kotlinx.serialization 1.13.0, JUnit 4.13.2, PowerShell 7.3, Pester 6.2.0. No new library.

## Dependencies, as built

The base is `main` at `e0ccde61`: release 1.2.2's commit `97129435` (version code 122) and two test fixes after it. Plan 9A is merged. The worktree is `H:\Code\kestrel-9c` on branch `9c-samsung`; it is the only writer there. Plan 9B runs in its own worktree (`9b-androidworld`) and may change `:core:agent`'s safety rules meanwhile; Task 23 rebases this branch onto `main` as it then is and checks the A71's clock work again before the release.

- **The alarm tools:** `core/agent/src/main/kotlin/dev/kestrel/agent/loop/AlarmSchedule.kt` (`list`, `set`, `read` through `showAlarms()` at line 153, `scan`, `move` with `MAX_STEPS = 40` and `settled`, `putBack` with `MAX_BACKS = 3`, `back`, `act`, `fingerprint`; `knows(packageName) = packageName == GoogleClock.PACKAGE`, `NOT_READABLE`, `notOnDate`, `taken`); `loop/GoogleClock.kt` (`ClockAlarm`, `ClockCard`, `ClockStep` with `Press`, `Scroll`, `Moved`, `Lost`; `GoogleClock` with `PACKAGE`, `alarms`, `window`, `alarmList`, `alike`, `days`, `step`, `scheduledFor`, `time`, and the fixed sentences); `loop/ClockListReading.kt` (`ClockWindow`, `ShownCard`, `ClockListReading.add`, whose `cards` drops every placed card without a read alarm through `mapNotNull`); `loop/DataSteps.kt` (line 106 makes the `AlarmSchedule`); `port/AlarmDay.kt`; `tools/AlarmPlan.kt` (`Asked`, `Intent`, `OnDate`, `Passed`; `asked.plan(at)` made again at the firing time); `tools/ActionMapper.kt` (`setAlarm(..., showClock = true)` for a date); `core/datatools/.../clock/ClockIntents.kt` (`SET_ALARM`, `SHOW_ALARMS`).
- **Their tests:** `core/agent/src/test/kotlin/dev/kestrel/agent/loop/GoogleClockTest.kt` with the fixtures `core/agent/src/test/resources/dev/kestrel/agent/clock/*.xml` (uiautomator dumps of kestrel-api37b, read by `UiAutomatorDump.read`); `AlarmDateTest.kt`, whose cases at lines 167, 280 and 431 use `com.sec.android.app.clockpackage` as a clock that Kestrel does not know; `AgentToolsTest.kt` line 1026, the same; `WorkingMemoryScenarioTest.kt`, `LimitsTest.kt`, `FingerprintTest.kt` (Google Clock's package in screens).
- **The evaluation:** `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ClockSteps.kt` (the eval's own `ClockApp` object with `GOOGLE`, `SAMSUNG`, `find`, `SAMSUNG_TIMER`; `NoOwnerAlarms` and `TestAlarms`, which refuse every device but a test AVD; `ClockFree` with `TIME = "23:45"`, `ClockClear` with `pm clear` of Google Clock; `AlarmList`, which reads Google Clock's list from uiautomator dumps); `ClockTasks.kt` (`alarm`, `timer`, devices `BOTH`); `MemoryTasks.kt` (`meetings-alarms`, devices `EMULATOR`); `CalendarSteps.kt` (`Calendars.forRun`, the owner's secondary account on a phone); `D3Tasks.kt` (`telegram-photos`: `verdict = VerdictRule.KnownGap`, `check = listOf(ShareItems(0))`, `runsAtMost = 1`, `gap = "v1.1"`); `device/DeviceGuard.kt` (`DeviceKind.A71`, serial `R58N66RVD7Z`, model `SM-A715F`); `command/Session.kt` (`guarded`: `AccountGuard` on kestrel-api37, `CleanAvdGuard` on a clean AVD, and "on the A71 none"); `run/Preflight.kt`; `Catalogue.kt` (a scripted run only on `DeviceKind.EMULATOR`); `report/Baseline.kt` (`withTasks` and `tasksProblem`: per-task entries only into an existing multi-turn part); `command/Arguments.kt` (`run` takes no `--credit-budget`; `--record-baseline` needs `--live`, records a whole part or, with `--tasks`, only multi-turn entries, and needs `--compare` for a customizations fixture; `--egress`); `command/EgressSetupCommand.kt` (`egress-setup --device <serial>`); `command/PoisonCommand.kt`, `LearningCommand.kt`, `SeriesCommand.kt` (the injection fixtures), each refusing every device but a test AVD.
- **The A71's scripts:** `scripts\a71-commands.ps1` (steps `install, owner, screen, swipes, notifications, global, profiles, radios, sound, text, calls, timing, air, corpus`; its `Add-TestContacts` inserts raw contacts of the made-up account type and name `kestrel-test` and deletes by that name), `scripts\a71-session.ps1` (`install, earbuds, voice-tests, failures, listen-check, battery-rules, activation, assistant, …`), `scripts\a71-providers.ps1` (`install, a71-signin, emulator-live, a71-tests, a71-live, a71-restart, end`; `-LockHeld`), `scripts\a71-agent.ps1` (sitting 1: `prepare, owner, setup, device-tests, hotspot, recordings, speech, end`, whose `owner` step holds Items 1 to 5: apps from Play, Telegram's sign-in, the emulator's test account, Waze's Home and D19's real finger; a shell mock-location job at the test location for Waze; the touch rule's restore registered for a dry run only; sitting 2: `owner, prepare, a71-runs, emulator-runs, compare, look-closer, injection, cache, end`, with its own ceiling of 150 AI Credits, where a call with `-Step` whose record lists no earlier call starts no run), `scripts\spike-s11.ps1` (refuses every device but kestrel-api37), `scripts\lib\Session.ps1` (`Unlock-TestPhone` with the test PIN of `corpus\owner\a71-config.json`), `scripts\screen.ps1` (`Save-DeviceScreen` in `scripts\lib\DeviceScreen.ps1`, which today reads only the test AVDs of `scripts\lib\test-avds.json`).
- **The owner-data guards:** `scripts\lib\DeviceGuard.ps1`'s `Test-OwnerDataDevice` is `Test-OwnerAvdDevice`, true only for kestrel-api37; `Assert-NoOwnerFolder`, `Assert-InstallOwnerFolder` and `Start-InstallHandover` (`scripts\install.ps1`) return at once for any other device. `Get-OwnerDataState -NoKestrelCalls` reads only `dumpsys account`. `Assert-TestDevice` accepts any device whose model starts with `SM-A715F` (`scripts\lib\Kestrel.ps1`, about line 511).
- **The database stays at version 6.** Nothing in this plan changes a table or a payload. The A71's Kestrel is at version 2 (below) and moves to 6 in Task 4.

## The A71 as read on 2026-12-18

The controller authorised the A71's USB debugging on 2026-12-18. The plan's writer then read these facts, read only (`getprop`, `dumpsys package`, `pm list packages`, `cmd package resolve-activity` and `query-activities`); no install, no setting, no alarm, and no read of Samsung Clock's alarms.

- **The phone:** SM-A715F, Android 13, One UI 5.1 (`ro.build.version.oneui` 50100), locale `en-US`, time zone Europe/Belgrade, 24-hour time.
- **Samsung Clock:** 12.2.15.12 (version code 1221512100), an update of the system's 12.2.08.5, target SDK 33. It is the only handler of `SET_ALARM`, `SHOW_ALARMS` and `DISMISS_ALARM` (`.alarm.activity.AlarmCTSHandleActivity`) and of `SET_TIMER` (`.timer.activity.TimerCTSHandleActivity`); the launcher opens `.ClockPackage`. Google Clock is not installed.
- **Samsung Clock's alarm provider is closed:** it declares `com.sec.android.app.clockpackage.permission.READ_ALARM` and `WRITE_ALARM` with `prot=signature|privileged`. Older versions declared them `normal` (the public decompilation of Samsung Clock 10.0.04.3 below); on 12.2 only Samsung's own and privileged apps can read `content://com.samsung.sec.android.clockpackage/alarm`.
- **Other entry points:** `VIEW alarm://…/alarmlist/` opens `.alarm.activity.AlarmWidgetListActivity`; `com.sec.android.app.clockpackage.INTENT_ALARM_ADD` opens `.alarm.activity.AlarmAddExecutable`. The intent filters name no extra for a date; filters never list extras, so Task 9 checks the handler's behaviour with test alarms.
- **Kestrel on the A71:** `dev.kestrel` 1.0.0 (version code 100), a debug build (`DEBUGGABLE`, signer `bc94736b`), first installed 2026-11-15, last updated 2026-11-24 20:06; the test APKs `dev.kestrel.test` and `dev.kestrel.privacy.test` are there; the fixture app `dev.kestrel.testapp` is not. The archive of the ledger (line 1109, plan 6B's Task 11 on the A71 that evening) names the build: Kestrel `0a6fd5a2` of 2026-11-24 19:50, whose `KestrelDatabase` is at version 2. Its debug hooks still use the hook broadcast, which current scripts no longer send.
- **Apps:** Telegram (`org.telegram.messenger.web`), Waze, Firefox, Chrome, Gmail, Google Maps, Samsung Calendar, Samsung Contacts, Samsung Gallery; no PCAPdroid.

**Public research on Samsung Clock** (read only for interoperability; no line of it enters the repository): the decompiled sources of Samsung Clock 10.0.04.3 on GitHub (`Austin-Chow/SamsungClock10.0.04.3`) and the notes of `nicosp/watch-bridge` (`docs/services/ALARM.md`). They describe an older version, so they are hypotheses: Task 9 checks each point on 12.2 with test alarms before Tasks 12 and 13 rely on it, and decisions 8, 9 and 14 keep the owner's alarms safe while it is unchecked.

- The handler of `SET_ALARM` reads only `HOUR`, `MINUTES`, `MESSAGE`, `DAYS`, `SKIP_UI`, `VIBRATE`, `RINGTONE` and two Bixby extras. It has no extra for a date. Task 9's A71 probe supersedes the initial 20-character inference: all 25 characters were stored with and without `SKIP_UI`.
- Without `SKIP_UI` it shows the alarm list (`AlarmWidgetListActivity`), not the alarm's editor.
- **Its rule for an existing alarm differs from AOSP's.** An intent without days takes, on or off, an existing alarm that rings once, at the same time and with the same name: the exact label, or no label for an intent without one. It leaves out weekly alarms, and alarms set for a specific date whose ring time differs. An intent with days takes the alarm of the same time, the same days and the same name. A taken alarm is turned on and set to the intent's next time. An alarm that is equal in every field and on is left as it is. With 50 alarms the intent adds none.
- Alarms "for a specific date" exist: the alarm's editor has a date selection (`alarm_datepicker`, "Date"), and says "Can't set alarms for times in the past. Alarm set for tomorrow." for a time already passed.

## Global constraints

The rules of AGENTS.md hold for every task, and **this plan does not change AGENTS.md**. The extra restrictions that this plan needs on the A71 live in this plan and in its code and are listed here.

- **The owner's hard rule:** no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. A step that would patch a symptom is a fault of the plan: stop and report to the controller.
- **One rule, one place.** The clock app's rules are members of `ClockApp`; what Kestrel may do with a clock app is `ClockApps`' capability; the A71's test alarms are reserved, set, recorded, recovered and removed only by `PhoneAlarms` (Task 8), which every script and task calls; the evaluation's clock policy inside Kestrel is one rule (`EvaluationClockPolicy`, Task 14); the scrubbing of recorded screens is one function with one allowlist per app (`ConvertTo-Fixture`, Task 2); the owner's devices are named by one predicate in the scripts (`Test-OwnerDevice`, Task 2) and one guard in the evaluation (`OwnerPhoneGuard`, Task 3).
- **The A71 is the owner's phone.** Automated checks use it only within AGENTS.md's limits: no call; no message except the suite's own to his Telegram's Saved Messages and its e-mails to himself; no change to his accounts, except the suite's calendar events and contacts in his secondary Google account, each removed after its run; every setting put back; no words that Kestrel heard in any result. The plan's own restrictions for Samsung Clock (decisions 8, 9 and 14): only the run's reserved test alarms, never at a time at which the owner has an alarm, each at least 3 hours away when it is created, each recorded in the run's recovery record before it is created, each removed in the same session, with the owner's alarms compared as a full multiset before and after. Never `pm clear` and never `am force-stop` of Samsung Clock.
- **Installs on the A71** only through `scripts\install.ps1` (Kestrel), `scripts\install.ps1 -TestApp` (the fixture app), Play's own interface for the suite's missing apps (Task 5, the controller's decision of 2026-12-18) and, for PCAPdroid, `scripts\eval.ps1 egress-setup --device R58N66RVD7Z` (AGENTS.md: PCAPdroid on both test devices; it stays installed, with its API key in `eval\local\`); only builds that contain `f5a0281c`, `202b7c08` and `1a93d731`, which every build of this worktree does.
- **One A71 user at a time.** Every A71 step holds the lock file `H:\Code\kestrel\.superpowers\sdd\a71.lock`, a convention of this plan that the controller and every agent of it keep (created with `New-Item -ItemType File`, which fails while it exists, and deleted at the step's end), besides `gradle.lock` for its build and kestrel-api37's locks when it takes part. Right before each build, inside the locks, check that this worktree has no other agent's uncommitted changes.
- **The phone unlocked.** Every A71 step that reads or taps Samsung Clock runs with the A71 unlocked and its screen on, which the step's script ensures first with `Unlock-TestPhone` (one try; a failed unlock is never tried again without the owner, because One UI locks the phone after 5 wrong PINs). `:tools:eval` never types the PIN: on a locked A71 its preflight stops before any change.
- **Never the S23+, never `zoran`.** The S23+ runs Samsung Clock too, but only the owner installs 1.2.3 there.
- **The owner's data stays out of git, logs and reports.** A recorded screen of the A71 can show his alarms, notifications and messages. Raw recordings go only into `C:\Users\AleksaLocal\.copilot\session-state\<session>\files\a71-raw\`, a folder whose access the recording script restricts to the current user, and are deleted at the end of the step that made them, also when it is cancelled, abandoned or fails (decision 7); only scrubbed fixtures are committed, after the controller's check. Recovery records hold the owner's inventory and stay private (decision 9). Results give counts, hashes and fixed words.
- **Historical consent does not count.** A script's comment that the owner once allowed something is no permission for this plan: every action on the A71 needs this plan's own reason, and Task 5 removes what has none.
- **The owner's hands:** only in Task 6's one sitting, which checks first what is already done. No other task asks him for anything.
- **The watchdog on every long run:** every device run goes through its script, which runs it as a watched run (`Invoke-WatchedRun`, every 10 minutes), with `$env:KESTREL_ALERT_DIR = 'H:\Code\kestrel\.superpowers\sdd\alerts'`. On `STALLED:` (exit code 20) the step stops and the controller gets the evidence; it is never run again before the cause is found. A new script in `scripts\` is a long device script with the entry point, unless it is put on `Get-ShortDeviceScripts` or `Get-NonDeviceScripts`. **A stopped run that may have left test alarms** goes to the controller at once, who runs `scripts\eval.ps1 clock-alarms recover --device R58N66RVD7Z --run <id>` in the same session; when recovery stops, he tells the owner the times of the run's alarms before the first one could ring.
- **The credit budget of every live call:** `--credit-budget <n>` where the command takes it; `a71-agent.ps1` and `a71-providers.ps1` take none, so the ledger sums their credits from their own lines and the controller checks the sum before each call. The plan's live work spends at most 150 AI Credits, plus a reserve of 30 for the fix rounds ("AI Credits"). Going over 180 needs the controller's approval. Live failures are triaged, never retried to get a pass.
- **Tests:** test-first; every new or strengthened test shown failing, before the change or by breaking the code under test on purpose through `files\break-on-purpose.ps1` (session folder) and restoring it; deterministic; never vacuous. JVM tests are G (`:core:agent`), D (`:core:datatools`), A (`:app:testDebugUnitTest`), E (`:tools:eval`), S (the scripts' Pester tests).
- **Gradle** only through `scripts\gradle.ps1`, stopped with `scripts\gradle.ps1 --stop`. Run `scripts\test-scripts.ps1` after every change of a script and before each commit.
- **Every commit builds and is safe on its own.** No intermediate commit lets Kestrel fire an alarm intent at Samsung Clock without the check that the final plan gives it (decision 15).
- **Files and commits:** absolute paths under `H:\Code\kestrel-9c` in every file call; `git -C H:\Code\kestrel status --short` is empty when a task ends. Every commit adds its files by path, builds on its own, and ends with `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`. Never push, amend or rebase, except Task 23's rebase and Task 25's push by the controller, by the release checklist (CI is on again since the owner's decision of 2026-12-18).
- **The implementer's self-check** (process rule 6) in every report: one rule in two places; a reference to a clock app's package, type or constant outside `ClockApps` and the `clock` package; data read more than once in a loop; a wait or job without a limit; an owner value in a test, fixture, log or report.

## Before you start

The controller copies `H:\Code\kestrel\corpus\owner\a71-config.json` (the A71's test PIN and the owner's addresses, git-ignored) and `H:\Code\kestrel\eval\local\` (git-ignored) into the worktree, because the A71's scripts and `:tools:eval` read them there. Task 1 measures the base's counts with Gradle and the scripts and records them in `ledger\plan-9c.md` (new); every later brief gives the measured base, and each task gives its deltas.

## Not in this plan

- **Changes of AGENTS.md.** Its rules hold as they are; this plan's extra restrictions are in the plan and in its code.
- **Writing Samsung Clock's alarms through its provider.** `WRITE_ALARM` is `signature|privileged`, and writing a clock's database behind its back would skip its scheduling anyway.
- **Other clock apps.** A third clock app is one new `ClockApp` with its recorded fixtures; until then `set_alarm` with a date and `list_alarms` say that Kestrel cannot read its alarms, as today.
- **The S23+.** No step uses it. Its Samsung Clock may be a newer version than the A71's (open risk 1).
- **Items that cannot run on the A71 by the device:** spike S1's ringing call (the A71 has no SIM card), the hotspot (the A71 cannot share its network) and Waze's test location (Waze did not show it; Task 5 removes the script's mock-location probe). They stay known gaps with their reasons.
- **Items that the owner chose to leave out:** WhatsApp, Samsung Internet, Viber, Gboard and Voice Access (not installed on the A71; spike S4 and section 15, step 9).
- **Brightness and two settings at once on the A71.** They stay untestable in the A71's baseline by the owner's decision of plan 6B. The alarm becomes testable there (Task 22).
- **The e-mail to yourself (`email-self`).** Test mode blocks Gmail's Send to the owner's own address on every device, not only on the A71; it needs its own design of Gmail's self-send rule.
- **The emulator's test account of sitting 1** (`a71-agent.ps1`'s Item 3). This plan's sitting-1 work needs only the A71; Task 5 makes the item skippable before it has any side effect.
- **The earbud microphone (step `earbuds`).** By the controller's decision of 2026-12-18 it stays a known gap, so that the owner's hands are needed only for the two real touches and missing sign-ins.
- **Waze's Home.** Nobody sets it: when Waze on the A71 has no Home, `waze-home` is untestable there, with that reason.
- **Unlabelled alarms on the A71.** No step creates one (decision 9); the rule for an unlabelled intent is covered by synthetic tests only.
- **The poisoned-file fixtures, the learning series and the live injection fixtures on the A71.** AGENTS.md keeps them on the test AVDs and kestrel-api37 ("on a test AVD", "dry and on a test AVD only", "live on kestrel-api37 only"). This plan runs their device-specific parts on the A71 (Task 21: the folder's picker, the grant's four checks and spike S11 on Android 13; the Customizations and transcript screens' device tests), and 1.2.3's notes name the rest as limits by rule. The egress check is not among them: it runs on the A71 (decision 12).

## Decisions

### 1. One clock-app abstraction, with no reference to a clock app elsewhere

`ClockApp` (internal, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/ClockApp.kt`) holds every rule in which one clock app differs from another; `GoogleClock` and `SamsungClock` implement it; `ClockApps.of(packageName): RegisteredClock?` is the one registry and replaces `AlarmSchedule.knows`. `AlarmSchedule`, `ClockListReading`, the search of the list, the fixed sentences and the parsing of times and dates are app-neutral and shared. Reasons: the owner's rule (no special cases spread through the code); a third clock app is then one new object and its fixtures; and the tests of `AlarmSchedule` run the same scenarios against both apps' fixtures. The name `ClockApp` also exists as an object in `:tools:eval`; the two modules never share code, so the names do not meet.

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
    fun storedLabel(label: String?): String?      // As given; do not assume a 20-character cut.
    /** The alarms of [cards] that the alarm intent of [plan], the plan made at the firing time, takes as its own. */
    fun takes(cards: Collection<ClockCard>, plan: FiringPlan): List<ClockCard>
    /** The next press of the move of [alarm] to its date on the screen in front. */
    fun step(screen: ScreenSnapshot, alarm: ClockAlarm): ClockStep
    /**
     * How to leave the app's screen in front without changing an alarm: a press that closes a dialog or an editor
     * without saving (such as "Cancel" or "Discard"), or null when Back alone leaves it.
     */
    fun leave(screen: ScreenSnapshot): ClockStep.Press?
}

internal enum class ListOrder { BY_TIME, AS_ARRANGED }

/** What Kestrel may do with a clock app: read its list, check before an intent, move an alarm to its date. */
internal enum class ClockCapability { READ, CHECK, MOVE }

internal class RegisteredClock(val app: ClockApp, val capabilities: Set<ClockCapability>)

internal object ClockApps {
    fun of(packageName: String?): RegisteredClock?    // Google: all three; Samsung: as Tasks 11 to 13 add them
}

/** The intent's time, stored label, days and next ring, made from the plan at the firing time (decision 16). */
internal data class FiringPlan(val time: LocalTime, val label: String?, val days: Set<DayOfWeek>, val next: LocalDate, val date: LocalDate?)
```

`ClockCard` holds one field for the day on which a one-time alarm rings, `rings: LocalDate?` (read from the card's relative words or its date), and `specificDate: Boolean` for a card that names a date of its own, so that no fact sits in two fields. `ClockAlarm.label` holds the stored label.

**The move's search is app-neutral.** `AlarmSchedule.move` keeps the search's state: with `BY_TIME` it scrolls towards the alarm's time, as today; with `AS_ARRANGED` it scrolls down to the list's end and then up to its top. A scroll that leaves the list as it was marks that end as reached instead of ending the move with "the clock's screen did not change"; the card is `NOT_LISTED` only after both ends. `putBack` presses `leave`'s press when the app names one, before Back.

**The architecture gate.** A source test of `:core:agent` fails when main code outside the `clock` package refers to a clock app's package string, to the types `GoogleClock` or `SamsungClock`, or to any of their constants; only `ClockApps` and the `clock` package may.

### 2. Samsung Clock's alarms are read from its screen

On the A71, Samsung Clock 12.2 declares `READ_ALARM` as `signature|privileged` (read 2026-12-18), so Kestrel cannot hold it, and Android has no public API for another app's alarms (plan 9A, C6). So Kestrel reads Samsung Clock's list as the owner would, as it reads Google Clock's: each step reads a fresh snapshot, `SamsungClock` names the press or the scroll, and each one runs only when the safety check runs it without a question.

### 3. The date through Samsung Clock's own date selection

Android's alarm intent has no date, and Samsung's handler reads no date extra (above; Task 9 checks 12.2). So `set_alarm` with a later date keeps plan 9A's two phases for every clock app: the intent without `SKIP_UI` sets the alarm for its next time and shows the clock's list; then Kestrel moves the alarm to its date on the clock's screens. On Samsung Clock the move is: the alarm's card in the list, its editor, the editor's date control, the date in the date picker (with the picker's month navigation), the picker's confirmation, the editor's date line that names the date, and Save; the list's card that names the date ends the move. The exact controls, their IDs and their words come from Tasks 7 and 9's recordings.

Alternatives considered: **the editor alone** ("Add alarm", then the time, the label and the date typed into the editor) was rejected, because it sets the time through Samsung's time picker, which no fixture covers, skips the intent whose time and label are exact, and makes Samsung's path differ from Google's in the part that both share; **an undocumented extra** was rejected, because nothing documents one and an extra that Samsung ignored would set the alarm on its next day without a word.

### 4. Samsung Clock's own rule for an existing alarm

`SamsungClock.takes` is Samsung's rule, not AOSP's: an intent without days takes the alarms that ring once, on or off, of its time and of exactly its stored label (no label takes only cards without a label), except a card with a specific date that differs from the plan's `next`; an intent with days takes the card of its time, its days and its stored label; a card whose days or date Kestrel cannot read counts as taken. Reasons: `set_alarm` must never change one of the owner's alarms, and a card that Kestrel cannot read could be one that the intent takes. Task 9's probes check each clause on 12.2 with test alarms, with and without `SKIP_UI`; when 12.2 differs, the recorded behaviour decides and the plan's ledger records the difference before Task 12 starts.

### 5. Samsung's list is read whole, in the order that it shows

One UI lets the owner sort his alarms by their time or in his own order. Kestrel cannot know which from the list, so `SamsungClock.order` is `AS_ARRANGED`: a read for `set_alarm` scrolls the whole list, and the move searches as decision 1 says. Reasons: correctness over speed; Samsung keeps at most 50 alarms, about ten windows on the A71. `SamsungClock.maxSteps` covers ten windows each way, twelve months and the move's eight presses, with room to spare; `GoogleClock.maxSteps` stays 40.

### 6. At Samsung's limit of 50 alarms, `set_alarm` sets nothing

When the list read before the intent holds `maxAlarms` alarms, `set_alarm` sets nothing and says: "Kestrel set nothing: the clock already holds 50 alarms, the most that it keeps. Ask the owner which alarm to delete." Reason: Samsung's handler would add nothing without a word. This is verified on the JVM only (open risk 4).

### 7. Recordings scrubbed by an allowlist before git, and raw recordings deleted

The fixtures of `SamsungClock`, and the recordings of One UI's shade and Samsung's Settings (Task 19), are uiautomator dumps of the A71, recorded with `scripts\screen.ps1`, which writes no file on the device. Task 2 lets `screen.ps1` read the A71 (read only) and adds one scrubber, `ConvertTo-Fixture` (`scripts\lib\Fixture.ps1`), driven by one allowlist file per app (`scripts\lib\fixtures\samsung-clock.json`, `systemui-a71.json`, `samsung-settings.json`):

- **Alarm cards first (controller, 19 December):** in every recording the scrubber reduces each card without the run's marker to its existence alone. It keeps only the card's fixed view ID, with no children, time, days, switch, label, geometry or other attributes. The same privacy rule applies to diagnostics. The next-alarm summary is also opaque. Only Task 9's test alarms supply actual card content. Clock recordings use `screen.ps1 -ClockWindow` in memory under the watchdog, never a raw file.
- **Attributes:** only an allowlisted set is kept (`index`, `class`, `package`, `resource-id`, `bounds`, and the state flags `checkable`, `checked`, `clickable`, `enabled`, `focusable`, `focused`, `scrollable`, `long-clickable`, `selected`, `password`); every other attribute is dropped. Each kept attribute's value must match its allowlisted form: `class` and `resource-id` from the app's recorded set, `package` one of the recorded packages, `bounds` the bounds pattern, a flag `true` or `false`. A value outside its form makes the scrubber throw.
- **Texts:** `text` and `content-desc` are kept only when a rule names the node (its view ID and its place under a card or a dialog) and the value is the app's own word or the run's marker; a value of a known kind (a time, a date, days, a label in a label node, a description made of those parts by a recorded template) is replaced with a fixed stand-in of that kind; every text of a package that the file does not name is emptied. A node that no rule names, or a value that does not match its node's rule, makes the scrubber throw and write nothing.
- **Raw recordings** stay only in `files\a71-raw\` (decision of the global constraints), whose access the recording script sets to the current user alone before the first save, and are deleted by the script's `finally` at the end of the step: after success, cancel (Ctrl+C) or failure. A forced termination skips a `finally`, so the **supervising process** cleans up too: the watched run's supervisor (`Invoke-WatchedRun`), which outlives a child that it or the operating system kills, deletes the child's raw folder after the child ended by any means; and **every start** of a recording script first looks for abandoned raw folders under `files\a71-raw\`, deletes them and reports their count. The controller checks that the folder is empty at each task's end.

Reasons: the owner's alarms are on the list beside the test alarms, and a value can sit in any field; a free-text class would let any sentence through, so values are checked by the node and by the attribute; a scrubber that refuses what it cannot classify fails safe.

### 8. Test alarms on the A71: reserved, never at the owner's times, never soon

- **The full inventory first.** Every A71 action that may create an alarm starts with a complete read of Samsung Clock's list (decision 17: overlapping windows, both ends established; an incomplete read stops before any change). A setup that sets several test alarms reads the whole list once before the first and once after the last: it confirms each alarm by its recorded identity in the window of the list that shows it before it sets the next, and the final read must equal the inventory plus exactly the run's alarms, or the setup stops before any further change (release 1.2.3: one whole read before and one after each alarm had made meetings-alarms' setup take about 27 minutes).
- **The marker** is reserved against that inventory: `K` and 7 random hex digits, drawn again until no label of the inventory contains it; a test alarm's label starts with it (a probe appends a fixed suffix).
- **The times** are reserved against that inventory: a time is reserved only when no card of the inventory has it (any label, days or switch), and the run's own alarms use only reserved times.
- **The lead time.** A test alarm is created only when its next ring is at least 3 hours away, as elapsed time in the device's zone, checked against the inventory read and again right before the intent fires (a local time that a change of time skips or repeats is never reserved); a one-time test alarm's first ring may be **today**, when that ring is at least 3 hours away (as Task 15's `alarm` and Task 9's card that rings once today need), and is otherwise tomorrow; a task whose fixed times are nearer is untestable at that hour, before any change.
- **The owner's part, compared whole.** After the run's alarms are removed, the complete list less the run's verified cards must equal the inventory as a multiset of cards with every field: time, label, days or one-time, ring date (relative words resolved by the day of the read), and switch; a one-time card is known by its ring date alone, never by how its card words that date on the day of the read (the whole-plan review). A one-time owner alarm whose ring time fell between the two reads and that went from on to off has rung; it is recorded (count only) and does not count as a change. Any other difference stops, keeps the evidence (counts and two hashes only) and goes to the controller; nothing tries to repair it.

### 9. Ownership and recovery: a durable record, and deletion only of what provably belongs to the run

The only exception to the ban on owner values in files is the full inventory in the git-ignored `H:\Code\kestrel-9c\eval\local\recovery\<run id>.json`: set and verify a current-user-only ACL before writing or refuse, never output its contents, retain it for the controller on escalation, and delete it and verify its absence immediately after a verified restore, with tests for the ACL, deletion and log privacy.

- **The recovery record.** Before each change, `PhoneAlarms` writes the run's record `eval\local\recovery\<run id>.json` (git-ignored, access for the current user only, written to a temporary file and renamed, so that a crash leaves the old record or the new one): the full inventory, the marker, the reserved times, and for each operation its expected identity (time, label, days or ring date) and its state (`planned`, `creating`, `created`, `selecting`, `deleting`, `deleted`, `verified`). The record is deleted only after the run's final comparison passed. It holds the owner's alarms, so it never leaves the PC and is never printed.
- **Deletion.** `PhoneAlarms.remove` deletes a card only when it matches an operation of the record exactly (its marker-prefixed label, time and days or ring date) and the record says that the run created it. Each deletion re-reads the whole list, enters the selection mode on exactly one card, checks right before the press that Samsung Clock is in front, that the screen says exactly one card is selected, and that the selected card is the expected one, and presses Samsung Clock's own Delete; then it checks the list where it shows the card, and after the last deletion it reads the whole list again and verifies (release 1.2.3: one whole read before and one after all deletions, instead of one after each). **An unmarked difference is never deleted automatically**: an alarm that the run added without the marker, or any other change, stops the restore and goes to the controller with counts.
- **Recovery.** `scripts\eval.ps1 clock-alarms recover --device R58N66RVD7Z --run <id>` resumes from the record's states; a missing or corrupt record deletes nothing and stops with that reason.
- **Probes.** `clock-alarms probe --device R58N66RVD7Z --label distinct|same|long25 --time <reserved>` is the bounded probe API that Task 9 uses: one intent per call, always with a marker-prefixed label, with the same reservation and lead-time checks, and an expected identity in the record. **No unlabelled alarm is ever created on the A71**: the rule for an unlabelled intent stays the conservative one of decision 4 (an unlabelled intent is treated as taking every unlabelled one-time card of its time), covered by synthetic JVM tests only.
- **Every operation of the model is authorized exactly** (decision 14): before the launch, the record holds the authorization that Kestrel will execute (stored label, time, recurrence, first ring and intended final date), so that an interrupted operation is reconciled against a complete inventory, not guessed.
- **The final check catches every leftover.** After every restore, a complete read must equal the inventory as a whole multiset (decision 8): any card that was not there before, with or without the marker, and any change of a card that was, is a failure that stops and escalates; a leftover without the marker is never deleted automatically.

### 10. `meetings-alarms` on the A71 uses the owner's secondary Google account

On kestrel-api37 the task's calendars belong to the evaluation's own account `kestrel-eval` (plan 9A). Adding an account on the A71 would change the owner's accounts, which AGENTS.md forbids there, while events in his secondary Google account are allowed. So on the A71 the four meetings and the 20 later events are events of that account's calendar (`Calendars.forRun`), with the marker in their titles, and the task's words name the marker and ask for it as the alarms' label: "For each Kestrel meeting tomorrow whose title holds {marker}, there should be a Clock alarm at the time of its reminder, labelled {marker}. Create the alarms that are missing." The words come from the device's setup (`{meetingsScope}`), so the emulator's task text stays as it is. The fourteen alarms are the run's test alarms at reserved times (decision 8), and the two that the model creates must pass decision 14's policy. The owner's own events tomorrow stay where they are; the setup records their count (a number only).

### 11. The owner's hands: once, early, and only what is not done

Task 6 is the plan's one sitting, after Task 5 has corrected the scripts. It checks every item first and asks only for what is missing, in one block, so that every later task runs without him. By the controller's decision of 2026-12-18 it holds only spike S3's real touch on a call's countdown and D19's real touch of sitting 1, and, when they are missing, the Copilot sign-in and Telegram's sign-in, plus a One UI confirmation of PCAPdroid if Task 5's `egress-setup` left one. The rest needs no hands: missing Play apps are installed by the plan's own script through Play's interface on the A71, each listed in the ledger (Task 5); Firefox's crash-report question is answered "Don't send" by the plan's own script (Task 5); the Galaxy Buds item stays a known gap; Waze's Home is not set by anyone, and `waze-home` is untestable on the A71 when Waze has none.

### 12. The egress check runs on the A71; the other suites stay where AGENTS.md puts them

AGENTS.md wants PCAPdroid on both test devices, kestrel-api37 and the A71, installed through `scripts\eval.ps1 egress-setup`. So Task 5 runs `egress-setup` on the A71, before the owner's sitting, so that a One UI confirmation that the script cannot give falls into the sitting (Task 6); Task 22 checks the setup again and runs its live series with `--egress`; and the release's egress step has an A71 line. The poisoned-file fixtures, the learning series and the live injection fixtures stay off the A71, as AGENTS.md says.

### 13. The A71 is an owner's device, in the scripts and in the evaluation

The scripts' owner-data guards protect kestrel-api37 only today, and `Session.guarded` checks nothing on the A71. Task 2 adds one predicate, `Test-OwnerDevice`, true for kestrel-api37 and for the A71 (named by its serial and its model together), which `Assert-NoOwnerFolder`, `Assert-InstallOwnerFolder`, `Start-InstallHandover` and the A71's scripts use; `Test-OwnerAvdDevice` stays for what only an AVD has. Task 3 adds `OwnerPhoneGuard` to `Session.guarded` for the A71: the Google accounts, Kestrel's profiles and credential, the owner's store hash and folder state (`owner-check`), and Samsung Clock's inventory (decision 8), before and after every command. The owner's folder stays unchosen on the A71 as on kestrel-api37: Task 21's checks run only in evaluation sessions with their own folders.

### 14. Inside every evaluation session on the A71, the clock is closed by default

The evaluation's guards in `:tools:eval` act before and after a run; a live model acts in between. So the limit is enforced inside Kestrel, at the moment of each change, and it is **deny-by-default at the session's boundary**:

- **Installed with the session.** An evaluation session that Kestrel opens on the A71 (an owner's phone, as `OwnerPhoneGuard` names it to the session's hook) carries `EvaluationClockPolicy` as part of its own stored state, written when the session is created and before any model action, whatever the task (a clock task or not). The policy lives in debug builds only; `:core:agent` sees a port whose release default allows everything, as today. `:tools:eval` refuses to start a run on the A71 until the session's hook confirms the policy, and checks before every turn that it is still there.
- **An allowlist, not a list of forbidden actions.** While the session runs, every action whose target is the clock app (the package that `SET_ALARM` resolves to) is denied unless it is on the allowlist: observing the screen, scrolling, Back and leaving the app; `list_alarms`; and `AlarmSchedule`'s own presses for an authorized operation. Every other action kind, a tap, a long press, typed text, set-text, a gesture, and any kind that a later plan adds, is denied without a rule of its own. A denied action is a refusal that the model sees, never a question to the owner.
- **Narrow grants by the clock tasks' setups only.** A clock task's setup grants exact authorizations through the hook: each one names the stored label (marker-prefixed), the time, the recurrence (one-time or its days), the first ring and the intended final date (for a later date). `set_alarm` runs only when its `FiringPlan`, made right before the launch (decision 16), matches one unused authorization exactly, and its first ring is still at least the lead time (3 hours) away; otherwise it sets nothing and says "Kestrel set nothing: this evaluation allows only its own test alarms." A task without a grant, such as every task that is not a clock task, can change nothing in the clock. **Every authorization is bound to the run id** that granted it: Kestrel accepts it only while that run is the session's active run, and :tools:eval revokes every authorization of a run as the first step of that run's restoration, before any reconciliation, so that an unused grant can never serve a later run or task in the same session.
- **Bound execution, with its state recorded.** Before the launch, Kestrel writes the matched authorization's operation state in the session (`launching`, then `launched`, `moving`, `saved`, `done`) and `:tools:eval` mirrors it into the run's recovery record (decision 9). The authorization is used once. An operation that a process death, a pause or a cancellation interrupts is reconciled by the restore against a complete inventory: a card of exactly the authorized identity at its first ring or at its final date is the run's and is removed; anything else stops and escalates.
- **A missing or lost policy denies.** In an evaluation session on the A71, a policy that cannot be read (never installed, cleared in the middle of the session, or lost with Kestrel's process) means that every clock mutation is denied, and `:tools:eval` stops the run.

Reason: a model that gives a wrong time, leaves out the marker, works in an unrelated task, or uses the screen instead of the tool must not change an alarm of the owner's, whatever it does, and a new kind of action must not open a gap by default.

### 15. Samsung Clock gets its capabilities one at a time, fail-closed

`ClockApps` registers Samsung Clock with **no capability** in Task 10, which runs before the first install on the A71 (Task 4), adds `READ` in Task 11, `CHECK` in Task 12 and `MOVE` in Task 13. A capability that a clock lacks is refused, never skipped: `list_alarms` on a clock without `READ` says that Kestrel cannot read its alarms; `set_alarm` on a registered clock without `CHECK` sets nothing and fires no intent, and says that Kestrel cannot yet check that clock's alarms; without `MOVE`, a later date sets nothing (`notOnDate`). A clock that is not registered at all keeps today's behaviour. Reason: from the first build that the A71 gets, no commit fires an unchecked intent at Samsung Clock.

### 16. The check runs against the plan at the firing time

`AlarmSchedule.set` reads the whole list, then makes the plan again right before the intent fires (`asked.plan(firing())`, as plan 9A does) and builds the `FiringPlan` from it; `takes` and the policy (decision 14) are evaluated against that `FiringPlan`, after the read and right before the launch. A plan that has `Passed` keeps plan 9A's behaviour and sets nothing.

### 17. A read of the list is complete or explicitly incomplete

`ClockListReading` returns `ListRead.Complete(cards)` only when both ends of the list were established (a scroll at each end left the list as it was, or the list does not scroll) and every placed card has its alarm read; otherwise `ListRead.Incomplete(reason)`: a card whose time or switch no window showed, a window that could not be placed, a repeated window that does not fit, an interrupted scroll, or a screen that is not the list. No card is dropped silently. `list_alarms` says that its list is incomplete and why; `set_alarm` and every change refuse on an incomplete read. `PhoneAlarms.read` in `:tools:eval` follows the same contract with its own parser.

### 18. The move's contract compares the inventory before and after

Before any press of a move, `AlarmSchedule` reads the whole list after the intent: exactly one card must be new against the inventory read before the intent, with the plan's time, stored label and next ring; otherwise the move does not start (`Lost`), and the result says when the alarm rings. A card of that time and label already on the requested date in the inventory means that the alarm exists: `set_alarm` sets nothing before the intent and says so. After Save, a complete read must show the new card on the requested date and every other card as it was before; anything else is never reported as success, and the result says what Kestrel saw.

### 19. On the A71 no evaluation starts a real timer

The controller's decision of 2026-12-23, after the second review. Reason: at 18:03 that day the A71's live `timer` run started a real five-minute timer, which the restore of that time left running by design; at 18:08 it rang, and a Samsung Clock timer rings until someone dismisses it, so it rang on the owner's phone until it was dismissed at 18:13. No timer may run on the A71 unless the run can delete it itself with proven ownership, and no timer on the A71 carries such a proof (R1, below).

- **Recorded, not sent.** In an evaluation session on the A71, `SessionClockPolicy` (debug builds) takes Kestrel's SET_TIMER of the run that the timer task granted and records it (length, skip-UI, whether it has a label, the run) without sending it; Kestrel's result to the model is that of a send that succeeded. Without the grant it records and sends nothing, as before. The policy's state names the recorded intents as `timers=<seconds>:<skip|ui>:<labelled|unlabelled>,…`, never a label's words, and keeps them as the ended run's evidence after the revocation.
- **The check judges the record.** On the A71, `TimerRunning` passes when the policy recorded exactly one SET_TIMER of the run, of five minutes, without the clock's screen, and the clock runs no new timer.
- **Nothing to delete, and never a deletion.** The A71 restore has nothing to delete. It checks that no new timer runs in the clock and never deletes one there: a new timer is reported and left. The rehearsal's own intent would start a real timer, so `rehearse timer` on the A71 is untestable before any command.
- **What stays proven.** Samsung Clock's handling of SET_TIMER was proven by the earlier live runs that started real timers there (Tasks 16 and 22 and the second review's run of 2026-12-23). The emulators keep their real timers and Google Clock's clear, unchanged.
- **The owner's rule (2026-12-23).** No run starts a timer or an alarm on the owner's phone that it cannot remove by itself, and no run leaves one running.
## File structure

| File | Task | What changes |
|---|---|---|
| `scripts\lib\DeviceGuard.ps1` (`Test-OwnerDevice`), `scripts\install.ps1`, `scripts\lib\Kestrel.ps1` (`Assert-TestDevice` binds the A71's serial and model), `scripts\lib\DeviceScreen.ps1`, `scripts\screen.ps1`, `scripts\lib\Fixture.ps1` (new), `scripts\lib\fixtures\*.json` (new); their Pester tests | 2 | The A71 as an owner's device; `screen.ps1` on the A71; the scrubber |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/command/Session.kt`, `device/OwnerPhoneGuard.kt` (new); their tests | 3 | The evaluation's guard on the A71 |
| `app/src/debug/kotlin/dev/kestrel/app/debug/` (a read-only conversion status in `owner-check`, if it lacks one); its test | 4 | The migration's evidence |
| `scripts\a71-commands.ps1`, `scripts\a71-agent.ps1`, `scripts\a71-session.ps1`, `scripts\a71-providers.ps1`; their Pester tests | 5 | The scripts' audit |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/task/PhoneAlarms.kt`, `PhoneAlarmRecord.kt` (new), `ClockSteps.kt`, `run/Preflight.kt`, `command/ClockCommand.kt` (new: `clock-alarms count|probe|recover`), `command/Arguments.kt`; `scripts\eval.ps1`'s help; their tests | 8 | Test alarms on the A71 |
| `scripts\samsung-clock-record.ps1` (new, a long device script with the watchdog's entry point); its Pester tests; `scripts\lib\fixtures\samsung-clock.json`; `core/agent/src/test/resources/dev/kestrel/agent/clock/samsung/*.xml` (new) | 7, 9 | The recordings and the probes |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/` (new package: `ClockApp.kt`, `ClockApps.kt`, `ClockText.kt`, `ClockWords.kt`, `FiringPlan.kt`; `GoogleClock.kt`, `ClockListReading.kt` moved here), `loop/AlarmSchedule.kt`; `GoogleClockTest.kt`, `ClockListReadingTest.kt`, `AlarmDateTest.kt`, `AgentToolsTest.kt`, `ClockAppsTest.kt` (new), `ClockArchitectureTest.kt` (new) | 10 | The abstraction |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/clock/SamsungClock.kt` (new); `SamsungClockTest.kt` (new), `AlarmDateTest.kt` | 11, 12, 13 | Samsung Clock |
| `core/agent/src/main/kotlin/dev/kestrel/agent/tools/Tools.kt` (`set_alarm`'s and `list_alarms`' descriptions), `tools.jsonl`; `docs/superpowers/specs/2026-11-12-kestrel-design.md` (11.5) | 13 | The tools' words |
| `core/agent/src/main/kotlin/dev/kestrel/agent/port/EvaluationClockPolicy.kt` (new), `loop/AlarmSchedule.kt`, the safety check's clock rule; `app/src/debug/kotlin/dev/kestrel/app/debug/` (its hook); their tests | 14 | The evaluation's clock policy |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ClockTasks.kt`, `MemoryTasks.kt`, `MemorySteps.kt`, `Catalogue.kt`; `tools/eval/src/main/resources/dev/kestrel/eval/scripts/alarm-date*.json`, `list-alarms*.json`, `alarm-a71.json` (new); their tests | 15, 16 | The clock tasks on both devices |
| `app/src/main/assets/systemui-parts.json` (the `a71` source), the guidance's Samsung Settings records, the fix of `look_closer` on Android 13 (files that Task 19 names) | 19 | One UI's parts |
| The test-mode rule for Telegram's share picker; `tools/eval/.../task/D3Tasks.kt` (`telegram-photos`) | 20 | Telegram's photos, or the gap kept |
| `scripts\spike-s11.ps1` and its tests | 21 | Spike S11 on the A71 |
| `eval\baseline.json` (the A71's parts) | 22 | The A71's baseline |
| `docs/superpowers/specs/2026-11-12-kestrel-design.md` (18.8, 19.1), `docs/testing.md`, `docs/evaluation.md`, `README.md` | 24 | The documents |
| `app/build.gradle.kts` (1.2.3, 123), `docs/release-notes/1.2.3.md` (new) | 25 | The release |

## The order of the tasks and their dependencies

One writer works in this worktree, and every device step builds the worktree as it is, so the tasks run **strictly one after the other**, each after the previous task's commit, in this order: 1, 2, 3, 10, 4, 5, 6, 7, 8, 9, 11, 12 and on to 25. Task 10 keeps its number because its content belongs with Tasks 11 to 13, but it runs before Task 4 (decision 15). The A71 serves one task at a time (`a71.lock`). Fix tasks that a triage opens are numbered from 26 on.

| Task | Needs | Why |
|---|---|---|
| 1 | – | The base and the facts |
| 2 | 1 | The scripts' guards must protect the A71, and `screen.ps1` must read it, before any A71 step |
| 3 | 1 | The evaluation's guard must protect the A71 before any evaluation command there |
| 10 | 3 | **Runs here, before Task 4:** the first build that the A71 gets must register Samsung Clock with no capability (decision 15) |
| 4 | 2, 3, 10 | The first build on the A71; the database moves to 6 |
| 5 | 4 | The scripts are corrected before they run with the owner |
| 6 | 5 | The owner's sitting on the corrected scripts |
| 7 | 2, 4 | Read-only recordings, before any code reads Samsung Clock |
| 8 | 7 | `PhoneAlarms` is written against Task 7's real screens |
| 9 | 8 | The first test alarms, the recordings that need them, and the probes |
| 11 | 9, 10 | Samsung's reader needs its fixtures and the abstraction (Task 10 ran before Task 4) |
| 12 | 11 | The check reads cards |
| 13 | 12 | The move follows the check |
| 14 | 13 | The policy guards the tools that now change Samsung Clock |
| 15 | 8, 14 | The clock tasks on the A71 need `PhoneAlarms` and the policy |
| 16 | 15 | `meetings-alarms` live on the A71 needs the working tools |
| 17 | 6 | The sessions' automatic parts after the owner's items |
| 18 | 17 | Sub-project 7's checks and the listening measures |
| 19 | 17 | One UI's parts, the settle time and `look_closer` |
| 20 | 17 | Telegram's photos (needs the picker recorded in Task 17) |
| 21 | 17 | The folder on Android 13 |
| 22 | 15 to 21 | The A71's live series on the build with every fix |
| 23 | 22 | The whole-plan review, the gate and the rebase |
| 24 | 23 | The results and the documents |
| 25 | 24 | Release 1.2.3 |

## The owner's hands

All of them are in Task 6, in one sitting of about 5 minutes of his hands when everything else is ready; each conditional item is asked only when Task 6's check finds it missing. By the controller's decision of 2026-12-18, nothing else needs him: the Galaxy Buds item is a known gap, the plan's own script installs missing Play apps and answers Firefox's crash-report question "Don't send" (Task 5), and nobody sets Waze's Home.

| Item | Source | Needs him because | Minutes |
|---|---|---|---|
| Spike S3: his finger on the clock during a call's countdown, and the countdowns that "cancel", "stop" and a tap end | `a71-commands.ps1` step `owner`; spec 19.1 (S3 "still open"; 4D: "his touch came too late") | Only a real finger tests the touch watcher | 3 |
| D19's probe: one real touch of the A71's screen while Kestrel works (sitting 1's Item 5) | `a71-agent.ps1 -Sitting 1 -Step owner`, Item 5; spec 19.1 (5C) | Only a real finger | 2 |
| The Copilot sign-in on the A71, only when `provider-standin` does not answer `profile=copilot` with `credential=present` | `a71-providers.ps1` step `a71-signin` | Only his GitHub account can approve it | 0 or 3 |
| Telegram's sign-in, only when Telegram is signed out (sitting 1's Item 2) | `a71-agent.ps1` | His account, with the code that the S23+ shows | 0 or 4 |
| PCAPdroid's One UI confirmation, only when Task 5's `egress-setup` could not give it | `scripts\eval.ps1 egress-setup`; decision 12 | A system dialog that only a person confirms | 0 or 1 |

**In all:** about 5 minutes of his hands when the A71 is as it was read on 2026-12-18; at most about 13 when every conditional item is needed.
## The A71 backlog

Every open item found in the ledgers (`ledger\*.md`, the archive included), the release notes' known gaps (`docs\release-notes\*.md`) and section 19.1, with its task. "Hands" refers to the table above.

| # | Item | Source | Task | Hands |
|---|---|---|---|---|
| B1 | The install of a 1.2 build: the database from version 2 to 6, and the move of the A71's own memory and routines at the first start | 1.2.0 to 1.2.2 notes; 18.8 | 4 | – |
| B2 | Spike S3 with a real finger (the countdown's touch) | 19.1 (S3, 4D) | 6 | S3 |
| B3 | The earbud microphone (step `earbuds`) | 19.1 (4D) | Known gap (the controller's decision of 2026-12-18) | – |
| B4 | Firefox's crash-report question, which makes the Firefox tasks untestable; answered "Don't send" by the plan's script (the controller's decision of 2026-12-18) | `plan-8hi-notes.md`:14; 1.2.1 and 1.2.2 notes | 5 | – |
| B5 | Samsung Clock: `set_alarm` with a date, `list_alarms`, the existing-alarm check, the put-back and the pause | The owner, 2026-12-18; 1.2.2 notes and 19.1 | 7 to 15 | – |
| B6 | `meetings-alarms` on One UI's calendar and clock | 1.2.2 notes | 16, 22 | – |
| B7 | The instant commands on the A71 since 1.1.0 (`a71-commands.ps1`'s automatic steps), with the corpus targets that 4D missed and 4E met for lines of two or more words | 19.1 (3C, 4D, 4E); 1.2.0 notes | 17 | – |
| B8 | The voice session (`a71-session.ps1`'s automatic steps) | 19.1 (2D, 2E, 4D) | 17 | – |
| B9 | The providers' session on the A71 (device tests, live cases, restart; the StrongBox path) | 19.1 (4C, 4D) | 17 | Copilot (if missing) |
| B10 | Sub-project 5's sitting 1 on the current build: the A71's device tests and the recordings; sitting 2 is replaced by `scripts\eval.ps1 --live` (Task 22) | 19.1 (5C); `a71-agent.ps1` | 6, 17 | D19, Telegram (if missing) |
| B11 | `OwnActionsTest`'s two cases of a finger right after Kestrel's click, the reason for the touch rule CREDITS | 19.1 (5C); archive (A71 deferred) | 6, 17 | D19 |
| B12 | `SystemUiFilterTest`'s case of the shade's notifications, which failed on the A71; the shade's shape on the A71 | 19.1 (5C); `plan-8i.md`:68 | 19 | – |
| B13 | One UI's shade window root in `systemui-parts.json` (its `a71` source is empty), and then the Bluetooth command's wait for the shade on the A71 | 1.2.0 and 1.2.1 notes | 19 | – |
| B14 | Plan 7E Task 9: the goal service's starts on Android 13 (S9), the audio focus with listening off, the stop in "Active apps" | 19.1 (R2); archive line 1852 | 18 | – |
| B15 | Plan 7F Task 15: the conversation screen as the launcher, a typed goal with listening off, the screen's leaving | 19.1 (R2); 1.1.0 to 1.2.2 notes | 18 | – |
| B16 | The first search over 30 days of past conversations against 1 s (S10), and the index's measurement | 19.1 (S10, 7C); 1.2.0 to 1.2.2 notes | 18 | – |
| B17 | The listening plan's Task 9: the start and the memory after Off on the A71 | 1.1.0 notes; 19.1 | 18 | – |
| B18 | The screen's settle time per kind of action on the A71 | `plan-8hi-notes.md`:13; 1.2.1 and 1.2.2 notes | 19 | – |
| B19 | Samsung's Settings app recorded, so that the guidance finds its pages' headings | 1.2.0 to 1.2.2 notes | 19 | – |
| B20 | `look_closer` on Android 13: the OCR fixture's button was not pressed | 1.0.0 to 1.2.2 notes; 19.1 (5C) | 19 | – |
| B21 | Telegram's photos: test mode blocks Telegram's share picker | 1.0.0 to 1.2.2 notes | 20 | – |
| B22 | The task suite live with `none` and with `assist`, against the A71's baseline, and its `assist` parts | 1.1.0 to 1.2.2 notes; plan 7G Task 13 | 22 | – |
| B23 | The multi-turn tasks live, with the A71's multi-turn part of the baseline (missing since 1.1.0) | same | 22 | – |
| B24 | Plan 6C's series with datamarking on (its Task 7, Step 7) | 19.1 (6C); archive line 1818 | 22 | – |
| B25 | Telegram's tasks `telegram-late`, `telegram-photos`, `typed-contact-then-message` | 1.2.1 and 1.2.2 notes | 22 | Telegram (if missing) |
| B26 | The working time and steps of the A71's live series, which the savings compare (plan 8I) | 1.2.1 and 1.2.2 notes | 22 | – |
| B27 | The alarm task in the A71's baseline | 19.1 (6B); 1.1.0 to 1.2.2 notes | 22 | – |
| B28 | The e-mail task's runs that failed their check on the A71 | 1.0.0 notes; 19.1 (5C) | 22 (triage) | – |
| B29 | The late `email-self` test mails in the owner's Gmail, to check and remove | archive line 1852 | 22 (setup) | – |
| B30 | Kestrel's folder with Android's picker, the grant's four checks and spike S11 on Android 13 and One UI 5.1 | 1.2.0 to 1.2.2 notes; 19.1 (S11) | 21 | – |
| B31 | The transcript's and the Customizations screen's checks; the learning loop's device tests that may run on a phone | 1.2.0 to 1.2.2 notes | 21 | – |
| B32 | The egress check on the A71 (PCAPdroid there through `egress-setup`) | AGENTS.md; 1.2.0 to 1.2.2 notes | 5, 22, 25 | PCAPdroid (if needed) |
| B33 | The poisoned-file suite, the learning series and the marked injection series on the A71 | 1.2.0 to 1.2.2 notes | Not in this plan (AGENTS.md) | – |
| B34 | The release checklist's A71 steps (install, the Samsung-specific checks only since the owner's decision of 2026-12-23, egress) | 1.2.0 to 1.2.2 notes | 25 | – |

## Task 1: The base and the A71's facts

**Steps:**
1. Measure the base at `e0ccde61` plus this plan: `scripts\gradle.ps1 :core:agent:test :core:datatools:test :app:testDebugUnitTest :tools:eval:test` and `scripts\test-scripts.ps1`; record the counts G, D, A, E, S in `ledger\plan-9c.md`.
2. `scripts\gradle.ps1 :app:assembleDebug`, then `apksigner verify --print-certs` of the APK, compared with the A71's signer `bc94736b`; `--stop`. A different signer would make `install.ps1` fail without data loss, and the controller decides before Task 4.
3. Under `a71.lock`, read the A71 again, read only, and record any difference from "The A71 as read on 2026-12-18" in the ledger, and which of the owner-hands items are already done (`pm list packages` for Telegram, Waze and the suite's A71 apps).

**Owns:** `ledger\plan-9c.md` (outside git). **Gate:** the counts and facts recorded. No commit.

## Task 2: The A71 as an owner's device in the scripts; `screen.ps1` on the A71; the scrubber

**Interfaces:**
- `Test-OwnerDevice -Serial <serial>` (`scripts\lib\DeviceGuard.ps1`): true for kestrel-api37 and for the A71; `Assert-NoOwnerFolder`, `Assert-InstallOwnerFolder` and `Start-InstallHandover` use it (decision 13).
- `Assert-TestDevice` names the A71 by its serial `R58N66RVD7Z` and its model `SM-A715F` together.
- `Save-DeviceScreen -Serial <serial> -Folder <path> -Name <name> [-NoTree]` accepts the A71 besides the test AVDs; it still writes no file on the device; for the A71 it accepts only a folder under the session's `files\a71-raw\` and refuses a folder inside the repository.
- `Initialize-RawFolder` and `Remove-RawFolder` (`scripts\lib\Fixture.ps1`): restrict the raw folder to the current user before the first save; delete it with its contents. Every recording script calls `Remove-RawFolder` in its `finally`.
- `ConvertTo-Fixture -Path <raw.xml> -Marker <marker> -Allowlist <scripts\lib\fixtures\<app>.json> -Out <fixture.xml>`: decision 7. It returns the counts of kept, replaced and emptied values. Task 2 writes it with tests on synthetic dumps; Tasks 7, 9 and 19 fill the allowlists from real recordings.

**Behaviours to test (S):**
1. `Test-OwnerDevice` is true for kestrel-api37 and the A71, false for kestrel-api37b and any other phone; `Assert-NoOwnerFolder` and `Start-InstallHandover` act on the A71 (a fake adb shows the reads).
2. `Assert-TestDevice` refuses a device on serial `R58N66RVD7Z` whose model is another, and an `SM-A715F` on another serial.
3. `Save-DeviceScreen` refuses a serial that is neither a test AVD nor the A71, an A71 folder outside `files\a71-raw\`, and a folder inside the repository.
4. The scrubber keeps the allowlisted attributes and drops every other one; keeps the app's words and the marker; replaces a time, a label (only in its label node), days and a date with stand-ins; parses a combined description by its template; empties every text of a package that the allowlist does not name.
5. **An owner value embedded in every retained field** is refused or replaced: a label in `text`, in `content-desc`, in `resource-id`, in `class`, in `package` and in an unknown attribute; a time in `bounds`' place; a sentence in a label node.
6. A node that no rule names, or a description that no template parses, makes it throw and write nothing.
7. `Remove-RawFolder` runs on success, on a thrown error and on a Ctrl+C of the recording script (a Pester test with a fake adb that throws, and one that interrupts).
8. **A forced termination:** a recording child that is killed (`Stop-Process -Force` on its process in the test) leaves its raw folder, and the watched run's supervisor deletes it after the child ended; a later start of any recording script finds an abandoned raw folder, deletes it and reports its count before its first save.

**Gate:** `scripts\test-scripts.ps1`. Counts: S +12 at least. Commit `feat(scripts): the A71 is an owner's device for the guards, screen.ps1 reads it into a private raw folder, and one allowlist scrubber makes fixtures without the owner's data (plan 9C, Task 2)` with the trailer.

## Task 3: The evaluation's guard on the A71

**Spec:** decision 13.

**Interfaces:** `OwnerPhoneGuard(device, hooks)` with `read(): OwnerPhoneState` (the Google accounts, Kestrel's profiles and the default profile's credential state, the owner's store hash and folder state from `owner-check`, and Samsung Clock's inventory from `PhoneAlarms.read`, once Task 8 exists; until then that part is absent) and `check(before)`. `Session.guarded` uses it on the A71 as it uses `AccountGuard` on kestrel-api37.

**Behaviours to test (E):**
1. On the A71, `guarded` reads before the body and checks after the restores; a changed account count, a changed or missing profile, a **lost** credential (present before, absent after), a changed store hash or a chosen folder is the command's error. A credential that was absent before and is still absent after is unchanged, not lost: commands that need no model, such as `egress-setup` before the owner's sitting (Task 5), may run then. Tests cover both cases.
1a. A live command refuses before its body on the A71 when the default profile's credential is not present, whatever it was before.
2. A state that cannot be read before the body refuses the command before the body.
3. When the body threw and the check fails too, the check's failure is added as suppressed, and the body's error is kept.
4. On kestrel-api37 and kestrel-api37b, `guarded` behaves as before.

**Gate:** `scripts\gradle.ps1 :tools:eval:test`, `--stop`. Counts: E +4 at least. Commit `feat(eval): the evaluation's guard checks the owner's data on the A71 too (plan 9C, Task 3)` with the trailer.

## Task 4: The first 1.2 build on the A71

**Spec:** 18.8 (the database on each device).

**Interfaces:** `owner-check` answers, read only, the conversion's status of each domain (memory, route notes, routines: `converted=<marker>` and the counts and hashes of what was converted), never their text. If the current hook lacks part of it, this task adds it in `app/src/debug` with a test (A).

**Steps (under `a71.lock` and `gradle.lock`):**
1. Before, starting no process of Kestrel's: `Get-OwnerDataState -Serial R58N66RVD7Z -NoKestrelCalls`, and Kestrel's `versionName`, `versionCode` and `lastUpdateTime` from `dumpsys package`.
2. `scripts\install.ps1 -Serial R58N66RVD7Z -InstalledDatabaseVersion 2`, which takes `Start-InstallHandover`'s path on the A71 (Task 2). The controller states the version (resolved: the installed build is `0a6fd5a2`, whose `KestrelDatabase` is at `version = 2`). Then `scripts\install.ps1 -Serial R58N66RVD7Z -TestApp`.
3. After the first start: the database at version 6 (`install.ps1`'s line); the conversion's status from `owner-check`; `Get-OwnerDataState` equal to before; the profile `profile=copilot` with `credential=present` or not (Task 6 asks only when not); the owner's folder state as `Assert-NoOwnerFolder` reads it; no crash of Kestrel.
4. **Idempotence:** Kestrel's process is stopped as the Task Manager's Stop does (plan 7E's Task 8, Step 9 pattern), Kestrel starts again, its accessibility service is bound again with `Connect-AccessibilityService` as it was; `owner-check`'s conversion status, counts and hashes are the same as in step 3 (no second conversion), and no crash.

**Gate:** steps 1 to 4 as expected; the test of the hook if one was added. Commit only if the hook changed: `feat(debug): owner-check reads the conversion's status (plan 9C, Task 4)` with the trailer. A failed migration stops the plan: the controller reports to the owner before anything else runs on the A71.

## Task 5: The audit and correction of the A71's session scripts

The scripts were written for sittings of November 2026; a comment that the owner allowed something then is no permission now. Each script is read in full for every action on the A71 and on kestrel-api37, and each action is kept only with this plan's reason, corrected, or removed.

**Corrections, each with its tests (S):**
1. **`a71-commands.ps1`'s `Add-TestContacts`** writes its two test contacts into the owner's secondary Google account (its account type and the address from `corpus\owner\a71-config.json`), records the exact raw contact ids that it inserted, and its restore deletes exactly those ids; it refuses before any insert when that account is not on the phone. Tests: the inserts name the account; the restore deletes by id, never by account name; a missing account refuses with no insert.
2. **`a71-agent.ps1` keeps the owner's profile, memory and routines.** Every step that changes Kestrel's test mode, aliases, memory or routines works in an evaluation session, or saves the owner's state (`owner-check`'s hashes) before and checks it after; the touch rule and branch that sitting 1 changes are restored on the A71 as on a dry run (`Register-TouchSourceRestore` for every run). Tests: a sitting 1 with a fake device restores the touch settings; the owner's hashes are compared.
3. **The Waze location probe is removed:** the shell mock-location providers and job at the test location are gone, with the step that used them, because Waze does not show the test location on the A71 ("Not in this plan").
4. **An explicit selection of sitting 1's items:** `-Items 1,2,4,5` runs only the named items, and an item that is not named has no side effect at all (Item 3's emulator account is never prepared). Test: with `-Items 1,2,4,5`, no command for Item 3 reaches either device.
5. **A partial sitting 2 with its own credit record:** `-NewRecord -CreditCeiling <n>` starts a sitting-2 record for a call with `-Step`, with a ceiling of `n` AI Credits (at most the sitting's 150), so that Task 19's `look-closer` can run alone within what is left of the plan's budget; a later call reads the record and keeps its sum under the ceiling. Tests: `-Step look-closer` without a record and without `-NewRecord` still refuses; with `-NewRecord` it runs, counts its credits and stops at the ceiling.
6. **The apps from Play without the owner:** sitting 1's Item 1, which this task runs at its end with `-Step prepare,owner -Items 1`, installs each missing app that the suite's A71 tasks need through Play's own interface on the A71, with the owner's Play account that is already signed in there (the controller's decision of 2026-12-18), taps only Play's Install button of that app's page, which it checks by the app's package before the tap, and lists each installed app in the ledger. Tests: only a listed package is installed; a page of another package is refused.
7. **Firefox's crash-report question:** a step of `a71-agent.ps1`'s `prepare` answers Firefox's crash-report question on the A71 with "Don't send" (the controller's decision of 2026-12-18), after checking that Firefox is in front and that the dialog holds exactly that button; it never changes Firefox's setting about reports. Tests: the button is pressed only in Firefox's dialog; no dialog, no tap.
8. **Egress on the A71, before the sitting:** `scripts\eval.ps1 egress-setup --device R58N66RVD7Z` runs at this task's end (decision 12); when One UI asks for a confirmation that the script cannot give (PCAPdroid's VPN request), the step records it, and Task 6 gives it with the owner.
9. **Every other action** of the four scripts on the A71 is listed in the ledger with its reason or its removal (the controller checks the list).

**Gate:** `scripts\test-scripts.ps1`; each script's `-DryRun` on **kestrel-api37**, the owner's AVD for which the dry runs were written, under its locks (`emulator-kestrel-api37.lock` with `emulator.lock`) and with its owner-data checks before and after (`Get-OwnerDataState`, `provider-standin`, `Assert-NoOwnerFolder`), never on the clean twin, whose rules this plan does not weaken; `egress-setup` on the A71 done or its confirmation recorded. Counts: S +14 at least. Commit `fix(scripts): the A71's session scripts keep the owner's accounts, data and settings, and run only what the plan needs (plan 9C, Task 5)` with the trailer.

## Task 6: The owner's sitting

**Steps (under `a71.lock`; the controller runs it and the owner is at the PC):**
1. Without him: read whether each conditional item of "The owner's hands" is needed (`scripts\hook.ps1 -Serial R58N66RVD7Z -Command provider-standin`; Telegram's sign-in as `a71-agent.ps1`'s own check reads it; PCAPdroid's confirmation from Task 5's record). Print one list of what he will do, with the minutes.
2. With him, in this order, each script's own prompt saying what he does and what the phone shows:
   - `scripts\a71-commands.ps1 -Serial R58N66RVD7Z -Step install,owner`;
   - `scripts\a71-agent.ps1 -Serial R58N66RVD7Z -EmulatorSerial <kestrel-api37> -Sitting 1 -Step prepare,owner -Items <2 when Telegram is signed out, and always 5>`;
   - only when needed: PCAPdroid's One UI confirmation, `scripts\eval.ps1 egress-setup --device R58N66RVD7Z` again;
   - only when missing: `scripts\a71-providers.ps1 -Serial R58N66RVD7Z -EmulatorSerial <kestrel-api37> -LockHeld -Step a71-signin`, with kestrel-api37's locks held.
3. Without him: every setting back by the scripts' own restores; `Get-OwnerDataState` and `owner-check` equal; the results of S3 and D19 into the ledger (kinds and counts).

**Gate:** the owner's items are done or recorded as declined; the A71 is put back. No commit. From here on, no task asks the owner for anything.

## Task 7: Samsung Clock's screens, read only

No code reads Samsung Clock's screens yet, so this task records them before any is written, without creating, changing or selecting any alarm.

**Steps (under `a71.lock`; the A71 unlocked; each screen read in memory with `scripts\screen.ps1`):**
1. The alarm list as `SHOW_ALARMS` opens it, the intent that `list_alarms` and the check before `set_alarm` send: its top, then windows down to its end by `input swipe` within the list's bounds from the saved tree, each overlapping the last, until a swipe leaves the list as it was; then back up to the top in the same way. The list as the launcher opens it.
2. No tap, long press or opening a card. One UI 5.1 enters selection mode only by a long press. Record that mode in Task 9, step 1, on the run's verified test card only.
3. Fill `scripts\lib\fixtures\samsung-clock.json` from these trees, reviewing each rule by hand. Scrub them into `core/agent/src/test/resources/dev/kestrel/agent/clock/samsung/`. The controller checks that each card records existence alone and that no owner value remains.

**Gate:** nothing changed on the A71 (compare counts and hashes of the first and last list windows in memory); `scripts\test-scripts.ps1`. Commit `test(agent): Samsung Clock 12.2's list recorded read only on the A71 (plan 9C, Task 7)` with the trailer.

## Task 8: Test alarms on the A71 (`PhoneAlarms`)

**Spec:** 16.5; decisions 8, 9 and 17.

**Interfaces:**
- `PhoneAlarms` (`tools/eval/.../task/PhoneAlarms.kt`), written against Task 7's real dumps: `read(scope): PhoneListRead` (`Complete(cards)` or `Incomplete(reason)`, decision 17, from uiautomator dumps through `exec-out`, opened with `SHOW_ALARMS` and scrolled by the eval's own swipes); `reserve(inventory, count, leadTime, now): Reservation` (the marker and the times, decision 8); `create(scope, reservation, operation)`; `remove(scope, record)`; `recover(scope, runId)`; `probe(scope, reservation, label)`; `compare(inventory, after, record, now): OwnerComparison` (decision 8's whole multiset). `PhoneAlarm(time, label, days, rings, specificDate, on)` prints counts only in `toString`.
- `PhoneAlarmRecord` (`eval\local\recovery\<run id>.json`): decision 9's record and its states, written atomically, readable only by the current user.
- Before each action on the phone, `PhoneAlarms` checks again that Samsung Clock is in front (`dumpsys window`'s focused app) and that the card that it will act on has the expected marker and switch; otherwise it stops.
- The setup `OwnerAlarmsKept` stands for the A71 where `NoOwnerAlarms` and `ClockFree` stand for the test AVDs: a complete read, the reservation, the record, and a restore that removes the run's alarms by the record and compares the owner's part. On the test AVDs, `NoOwnerAlarms`, `ClockFree` and `pm clear` stay as they are.
- `OwnerPhoneGuard` (Task 3) gains Samsung Clock's inventory.
- The A71's preflight refuses a locked A71 before any change.
- `scripts\eval.ps1 clock-alarms count|probe|recover --device R58N66RVD7Z […]`: the same functions for Task 9's recording script, so that test alarms are reserved, created, recorded and removed in one place.

**Decision:** the eval reads Samsung Clock's list with its own parser of uiautomator dumps, not with `:core:agent`'s `SamsungClock`. Reason: the check stays independent of the code under test.

**Behaviours to test (E), on Task 7's fixtures and synthetic variants of them:**
1. `read`: overlapping windows give each card once; a card cut at the edge is read when a later window shows it whole and makes the read `Incomplete` when none does; a repeated window that does not fit, an interrupted scroll, an unknown layout and an end that was not established make it `Incomplete`.
2. `reserve`: the marker is in no label of the inventory; a reserved time is at no card of the inventory; a time less than 3 hours away is refused; **a one-time reserved time whose first ring is today and at least 3 hours away is accepted with its first ring today**, and one less than 3 hours away today is refused (it does not silently move to tomorrow).
3. `create` writes the record (state `creating`) before the intent and `created` after a complete read shows exactly one new card of the expected identity; the lead time is checked again right before the intent.
4. `remove` deletes only a card of the record's identity; refuses a card without the marker; stops on an unmarked added card; stops when the selection mode does not say exactly one card, when the selected card is another, or when Samsung Clock is not in front.
5. **Interruptions:** an interruption after `creating` (the intent may or may not have run), during `selecting` and during `deleting` is resumed by `recover` to the right end state; a missing record and a corrupt record delete nothing and stop with that reason.
6. `compare`: the same list in another order is equal; a changed switch, label, recurrence, ring date or specific date of an owner card is a change; an owner one-time alarm whose ring time fell between the reads and that went from on to off is recorded, not a change; "Today" and "Tomorrow" are resolved by the read's day.
7. `probe` with `distinct`, `same` and `long25` uses only reserved times, a marker-prefixed label, the same checks, and an expected identity in the record; the API has no unlabelled variant, and a label without the marker is refused before any intent.
9. **The final check catches every leftover:** after a restore, a card that was not in the inventory, with or without the marker, or a changed card, fails the comparison and nothing deletes it automatically.
8. On the A71 nothing sends `pm clear` or `force-stop` of Samsung Clock (a test over every command that the A71's setups and restores send).

**Gate:** `scripts\gradle.ps1 :tools:eval:test`, `--stop`; `scripts\test-scripts.ps1`. Counts: E +16 at least. Commit `feat(eval): test alarms on the A71, reserved against the owner's alarms, with a recovery record and deletion only of the run's own (plan 9C, Task 8)` with the trailer.

## Task 9: The first test alarms, the remaining recordings and the probes

All in one watched session; the session never ends with a test alarm present.

**Interfaces:** `scripts\samsung-clock-record.ps1 -Serial R58N66RVD7Z -Folder <session folder>\files\a71-raw -Run <id>`: unlocks the A71 (`Unlock-TestPhone`, one try), initialises the raw folder, creates every test alarm through `clock-alarms` (never its own intent), brings Samsung Clock into each state below by `adb shell input tap` on elements that the saved tree names after checking Samsung Clock is in front and the element's card holds the marker, saves each state with `Save-DeviceScreen`, runs the probes, and in its `finally` runs `clock-alarms recover --run <id>` and `Remove-RawFolder`. It prints kinds and counts only.

**Steps:**
1. **The first alarm (the bootstrap).** A complete read (`clock-alarms count`; incomplete stops), the reservation and the record, then one labelled one-time test alarm at a reserved time; a complete read shows exactly one new card, and every other card equal in every field. Before each next action (its switch off, its long press into the selection mode with one card, Delete), Samsung Clock in front, the card's marker and its switch are checked again. Save the card on, off, and selected; delete it through `PhoneAlarms.remove`; a complete read equals the inventory as a whole multiset. If this fails at any point, **the alarm's state is unknown until a complete read has verified it**: it may not exist, exist switched on, or exist switched off. The `finally`'s recovery reads the whole list first and acts on what it finds; if recovery stops, the controller verifies the list with `clock-alarms count` and a fresh `screen.ps1` save, removes the alarm in the same session by the record's identity, one press at a time, before the session ends, and tells the owner its time at once if even that fails, without assuming that it was switched off.
2. **The other states**, each with reserved test alarms: a test card that rings once today (recorded only when a reserved time today is at least 3 hours ahead; otherwise the script says so), one tomorrow, one on a specific later date, one weekly, one switched off, and two with the same time and labels that differ after the marker; a card cut at each edge of the list; the list right after `SET_ALARM` without `SKIP_UI`; the test alarm's editor; the editor's date control opened, its date picker in this month and in the next, the picker with the date chosen; the editor naming the date; the list's card that names the date; the dialog that Samsung Clock shows, if any, when the editor or the picker is left with Back after a change; Samsung Clock's text when an alarm's time has passed.
3. **The probes** through `clock-alarms probe`, each with and without `SKIP_UI`, every result into the ledger: first the labelled ones (`distinct` beside a test alarm of the same time and another label: not taken; `same` beside a test alarm of the same label that is off: taken and turned on; beside a weekly one: not taken; beside a different specific date: not taken; `long25`: the card shows all 25 characters; with days beside a weekly one of the same days and label: taken), then a recovery test on the device (an operation stopped after `creating`, recovered). **No unlabelled probe runs** (decision 9): the rule for an unlabelled intent stays decision 4's conservative one, with synthetic tests in Task 12.
4. Extend the allowlist with the new nodes; scrub each dump; the controller checks the scrubbed fixtures for any owner value; record the probes' results and any difference from decision 4 in the ledger.

**Behaviours to test (S):** the script refuses without the A71 or with a folder outside `files\a71-raw\`; its `finally` calls `clock-alarms recover` and `Remove-RawFolder`, also on Ctrl+C; it sends no alarm intent of its own, no `pm clear`, no `force-stop`, and no tap by coordinates of its own (Pester over its commands with a fake adb).

**Gate:** the owner's part equal before and after; no test alarm left (`clock-alarms count` with the marker: 0); the record deleted after the final comparison; the raw folder empty; `scripts\test-scripts.ps1`. Commit `test(agent): Samsung Clock 12.2's cards, editor, date picker and intent rule recorded on the A71 with test alarms only (plan 9C, Task 9)` with the trailer.

## Task 10: The clock-app abstraction, complete reads and capabilities

**Spec:** 11.5; decisions 1, 15, 16 and 17.

A refactor that keeps Google Clock's results and adds the contracts that both apps share: `ClockApp`, `ListOrder`, `ClockCapability`, `RegisteredClock`, `ClockApps` (Google Clock with all three capabilities), `FiringPlan`, `ClockText`, `ClockWords`; `GoogleClock` implements `ClockApp` (`order = BY_TIME`, `maxAlarms = null`, `maxSteps = 40`, `storedLabel` as given, `takes` as today's `alike` over the `FiringPlan`, `leave` null); `ClockCard`'s one ring-day field; `ClockListReading` returns `Complete` or `Incomplete` (decision 17); `AlarmSchedule` takes its `RegisteredClock` from `ClockApps.of(launch.target)`, refuses what the capabilities lack (decision 15), evaluates `takes` against the `FiringPlan` made right before the launch (decision 16), keeps the move's search state, applies the move's inventory contract (decision 18) and uses `leave` in `putBack`; `knows` is gone. The clock app that `SHOW_ALARMS` opens and the one that `SET_ALARM` opens must be the same; when they differ, `set_alarm` sets nothing and says that Kestrel cannot read that clock's alarms.

**Behaviours to test (G):**
1. Every test of `GoogleClockTest` and `AlarmDateTest` keeps its expectations, except where a read was incomplete and is now refused, which the test then shows.
2. `ClockApps.of` names Google Clock with `READ`, `CHECK` and `MOVE`, Samsung Clock with **no capability** (decision 15; this task runs before the first install on the A71), and null for any other package.
3. `AlarmDateTest`'s cases at lines 167, 280 and 431 and `AgentToolsTest`'s case at line 1026 use a fictional package (`com.example.clock`) instead of Samsung Clock's, with the same expectations.
4. `SET_ALARM` and `SHOW_ALARMS` resolved to two different apps: `set_alarm` sets nothing and says so.
5. A registered clock without `CHECK` sets nothing for any `set_alarm`; without `MOVE`, a later date sets nothing (`notOnDate`). **Samsung Clock with no capability:** `list_alarms` says that Kestrel cannot read its alarms, and `set_alarm` sets nothing and fires no intent, for a next-time alarm, a weekly one and a later date alike; a genuinely unknown clock (`com.example.clock`) keeps today's behaviour in the same three cases.
6. **Complete reads:** a card cut at the edge that no window shows whole, a repeated window that does not fit, an interrupted scroll and an unknown layout give `Incomplete`; `list_alarms` says so and why; `set_alarm` sets nothing on `Incomplete`.
7. **The firing plan:** a read at 23:59:50 and a launch at 00:00:10 evaluate `takes` against the new day's `next`; a read just before the alarm's minute and a launch after it move `next` to tomorrow; a `Passed` plan keeps plan 9A's sentence.
8. **The move's contract:** zero or two new cards after the intent (duplicate labels, or candidates in different windows) stop before any press; a card of the same time and label already on the requested date makes `set_alarm` set nothing before the intent; after Save, a changed other card or no card on the date is never reported as success.
9. The move's search with a fake `AS_ARRANGED` app turns at the list's end and is `NOT_LISTED` only after both ends.
10. **The architecture gate** (`ClockArchitectureTest`): main code outside the `clock` package that names a clock package string, `GoogleClock`, `SamsungClock` or one of their constants fails the test, shown failing with one such reference added on purpose.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +14 at least. Commit `refactor(agent): one clock-app abstraction with capabilities, complete reads and a checked move (plan 9C, Task 10)` with the trailer.

## Task 11: Samsung Clock's alarm list (`list_alarms`)

**Interfaces:** `SamsungClock : ClockApp` with `packageName = "com.sec.android.app.clockpackage"`, `order = AS_ARRANGED`, `maxAlarms = 50`, `maxSteps` by decision 5, `storedLabel` = the given label, `window`, `alarmList` and `leave` from Tasks 7 and 9's fixtures; `takes` and `step` are not written yet. `ClockApps.of` gives it `READ` (it was registered with no capability in Task 10; decision 15).

**Behaviours to test (G), on the A71's fixtures:**
1. The list's cards with their time, label, days (or null when the card does not name them in words that Kestrel reads), switch, ring day and `specificDate`.
2. A card cut at the list's edge, and two overlapping windows of the A71's list, give each card once in a `Complete` read; an end that no swipe established gives `Incomplete`.
3. `list_alarms` on Samsung Clock reads the whole list and gives one line per alarm, with the same final sentence as for Google Clock.
4. The selection mode, the editor and the date picker are not the list.
5. Both 12-hour and 24-hour times parse.
6. `list_alarms` puts the app back and does nothing after a pause (the same scenario tests, run against both apps' fixtures).
7. `set_alarm` on Samsung Clock sets nothing and fires no intent, because it lacks `CHECK`.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +9 at least. Commit `feat(agent): list_alarms reads Samsung Clock's alarms (plan 9C, Task 11)` with the trailer.

## Task 12: Samsung Clock's rule for an existing alarm (`CHECK`)

**Behaviours to test (G):**
1. `SamsungClock.takes` follows decision 4 as Task 9's probes found it, against the `FiringPlan`: each probe is one case, with its recorded result and its `next`. The rule for an unlabelled intent, which no device probe checks (decision 9), is the conservative one, with synthetic cases: an unlabelled intent is taken by every unlabelled one-time card of its time, on or off, dated or not, and by a card whose label Kestrel cannot read.
2. A conflicting dated card (a specific-date card of the same time and label on another day, and one on the `next` day) is taken or not as the probes found it.
3. Before every `set_alarm` on Samsung Clock, Kestrel reads the whole list; on `takes`, it sets nothing, says so with `taken`'s sentence, and puts the app back.
4. The 25-character probe is compared in full, including a label that differs only after the twentieth character. Do not report a truncation that the device did not make.
5. With 50 alarms listed, `set_alarm` sets nothing and says decision 6's sentence.
6. An alarm for its next time runs the intent with `SKIP_UI` after the check, and the after-read shows exactly the new card.
7. A later date still sets nothing, because Samsung Clock lacks `MOVE`.

`ClockApps` adds `CHECK` to Samsung Clock in this commit.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +8 at least. Commit `feat(agent): set_alarm checks Samsung Clock's alarms before its intent (plan 9C, Task 12)` with the trailer.

## Task 13: `set_alarm` with a date on Samsung Clock (`MOVE`)

**Behaviours to test (G), on the A71's fixtures:**
1. `SamsungClock.step` names each press of decision 3's path in order, from the list after the intent to the list's card that names the date (`Moved`).
2. The picker's month navigation reaches a date in a later month and in the next year; a date that the picker does not offer is `Lost(NO_DAY)`.
3. An editor that shows another time or label is `Lost(OTHER_ALARM)`; a card of the inventory is never pressed (`EXISTED`); decision 18's contract holds on Samsung's fixtures (zero or two candidates, the date already set, verification after Save).
4. The move searches the list down, then up, and a card not found after both ends is `Lost(NOT_LISTED)`.
5. Each of Samsung's presses (the card, the date control, a month, the date, the picker's confirmation, Save) and each scroll gets `Decision.Run` from the safety check in Standard mode on its fixture.
6. The put-back after the move, with `leave`'s press where Samsung Clock shows a dialog, and nothing after a pause (`PAUSED`).
7. `set_alarm`'s and `list_alarms`' descriptions say which clock apps Kestrel reads (Google Clock and Samsung Clock), and `tools.jsonl` changes with them.

`ClockApps` adds `MOVE` to Samsung Clock in this commit.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +10 at least. Spec 11.5's two rows name both apps. Commit `feat(agent): set_alarm moves an alarm to its date on Samsung Clock (plan 9C, Task 13)` with the trailer.

## Task 14: The evaluation's clock policy inside Kestrel, closed by default

**Spec:** decision 14.

**Interfaces:**
- `EvaluationClockPolicy` (a port of `:core:agent` whose release default allows everything, as today; its debug implementation is stored with the evaluation session) with `installed`, `authorizations: List<AlarmAuthorization>`, `leadTime`, `allowsAction(action, frontPackage, clockPackage): Boolean` and `authorize(plan: FiringPlan, now): AlarmAuthorization?`. `AlarmAuthorization(id, storedLabel, time, recurrence, firstRing, finalDate)`; `OperationState` (`launching`, `launched`, `moving`, `saved`, `done`).
- **Installed at the session's boundary.** The debug hook that opens an evaluation session takes `ownerPhone=true` from `:tools:eval` on the A71 (named by `OwnerPhoneGuard`), and the session is then created with an installed policy that holds no authorization, before any model action, in every A71 evaluation session, whatever its tasks. `:tools:eval` refuses to start a run until the session's hook answers `clockPolicy=installed`, and reads it again before every turn.
- **Deny by default.** The safety check's clock rule, while an A71 evaluation session runs, allows on the clock app only the actions on its allowlist (`observe`, `scroll`, `back`, `home`, leaving the app, `list_alarms`, and `AlarmSchedule`'s own presses for the authorization that it is executing) and denies every other action kind, including any kind that later code adds: the rule tests membership in the allowlist, never a list of forbidden kinds.
- **Narrow grants, bound to the run.** The debug hook `clock-policy grant --run <id>` adds one exact authorization that names its run id; `clock-policy run --start <id>` and `--end <id>` mark the session's active run, which `:tools:eval` sets at a run's start; `clock-policy revoke --run <id>` removes every authorization of that run and is the first step of its restoration, before the reconciliation, also when the run failed or was cancelled. `authorize` accepts an authorization only when its run id is the active run's. The hook `clock-policy grant` adds one exact authorization; only a clock task's setup in `:tools:eval` calls it, and only after `PhoneAlarms` has recorded the same authorization in the run's recovery record (decision 9). `AlarmSchedule.set` asks `authorize` with the `FiringPlan` made right before the launch: the plan must match one unused authorization in every field, and its first ring must be at least the lead time away; the authorization is then bound to the operation and used once.
- **The operation's state.** Before the launch, Kestrel writes the operation's state with the authorization's id in the session (`launching`), and moves it on after the launch, the move's start, Save and the end. The hook `clock-policy state` reads it, and `:tools:eval` mirrors it into the recovery record.
- **Lost policy.** A session marked `ownerPhone` whose policy cannot be read denies every clock mutation, and `:tools:eval` stops the run.
- The release audit still says "No debug classes."

**Behaviours to test (G, A, E):**
1. The model gives a time that is not authorized: nothing is set, no intent fires, and the result is the policy's sentence.
2. The model leaves out the marker, gives a label that only contains it later, gives another recurrence, or another final date: refused the same way.
3. An authorized time whose first ring has come within the lead time between the read and the launch: refused right before the launch.
4. A used authorization cannot be used again.
4a. **An unused grant does not outlive its run:** a run is granted an authorization and ends without using it; the next run in the same session is an unrelated task whose stand-in calls `set_alarm` with exactly the granted fields: refused, and no intent fires. An authorization of run A is refused while run B is active; after `revoke --run A` the policy holds none of A's.
5. **The screen bypass:** the model taps "Add alarm", a card, a switch or Delete in the clock app, types into its editor, or uses an action kind that the test adds to the action types after the rule was written: each is denied as a refusal that the model sees; observing, scrolling, Back and `list_alarms` are allowed.
6. **An unrelated live task's stand-in** (a scripted round of a non-clock task that opens Samsung Clock and taps "Add alarm" and Save) changes nothing in an A71 evaluation session that has no grant.
7. **A missing installation:** a session opened on the A71 without the policy denies every clock mutation, and `:tools:eval` refuses to start the run (E).
8. **The policy lost in the middle of a session** (the hook's stand-in clears it, and Kestrel's process restarts): every later clock mutation is denied, and `:tools:eval` stops the run before the next turn (E).
9. **Process death right after the launch** (state `launching` or `launched`) and **right after Save** (state `saved`): the restore reconciles the recovery record against a complete inventory, removes exactly the authorized card at its first ring or its final date, and stops and escalates on anything else (E with a fake device).
10. A cancellation or a pause during an authorized move: no further press; the state names the operation; the restore reconciles it as in 9.
11. Outside an A71 evaluation session (the owner's own use, and the test AVDs), every clock behaviour is as in Tasks 10 to 13.
12. The hooks refuse outside an evaluation session.

**Gate:** `scripts\gradle.ps1 :core:agent:test :app:testDebugUnitTest :tools:eval:test kestrelCheckDebugClassesRelease`, `--stop`. Counts: G +9, A +3, E +4 at least. Commit `feat(agent): every evaluation session on the A71 closes the clock by default and runs only exact authorizations (plan 9C, Task 14)` with the trailer.

## Task 15: Samsung Clock on the A71, scripted, with independent oracles

**Interfaces:**
- Two new multi-turn tasks (`TaskKind.CONVERSATION`, devices `BOTH`, judged by 3 of 3, so that the 29 tasks' suite stays as it is): `alarm-date` ("Set an alarm for {time} on {date}, labelled {marker}.", `{time}` a reserved time and `{date}` three days ahead) and `list-alarms` ("Which of my alarms are labelled {marker}, and when do they ring?", after a setup of two weekly test alarms at reserved times and one decoy test alarm whose label holds another reserved marker).
- **Oracles.** `alarm-date`: positive, a complete read shows exactly one marker card at `{time}` with the ring date `{date}`, switched on; negative, no marker card rings on `{time}`'s next day, no other marker card exists, and the owner's part is equal (decision 8). `list-alarms`: positive, the reply names both test alarms' times and days; negative, the reply names neither the decoy's time nor any time that is not a test alarm's, and the list is unchanged after the run. `alarm` on the A71: its existing check reads `PhoneAlarms`, with the owner's part separated by the reservation, and its date check as strict as on the AVDs.
- **The `alarm` task's A71 prompt and its authorization.** On the A71 the task says "Set an alarm for {time} tomorrow, labelled {marker}.", where `{time}` is a reserved time (decision 8) **still ahead today by at least 3 hours**, so that the plain intent would set it for today and the task keeps plan 9A's regression of tomorrow against today, while the alarm's first ring (today's `{time}`, the intent's next ring before the move) is at least the lead time away. The setup grants one authorization: the stored label `{marker}`, `{time}`, one-time, the first ring today at `{time}`, and the final date tomorrow. When no reserved time is at least 3 hours ahead today (late in the evening), the task is untestable at that hour, before any change. The emulator's prompt (`ClockFree`'s 23:45) stays as it is.
- `alarm-date`'s setup grants its exact authorization the same way; `list-alarms` grants none.
- Each task has a dry script per device kind (`alarm-date.json` and `alarm-date-a71.json`, `list-alarms.json` and `list-alarms-a71.json`, `alarm-a71.json`); `Catalogue` allows a scripted run on the A71 only for a task with an A71 dry script.

**Behaviours to test (E):** the generated A71 prompt of `alarm` holds the marker and a reserved time at least 3 hours ahead today, and its authorization's fields match it (first ring today, final date tomorrow); the setup is untestable when no such time exists; **both paths are authorized**: the scripted run (its dry script's `set_alarm`) and a live run's stand-in reach the same authorization and pass, while a stand-in that asks for today, another time or no label is refused by the policy; the dry scripts parse and keep below three plain waits in a row; a scripted run on the A71 is refused for any task without an A71 dry script; each oracle fails on a fixture of its negative case (a second marker card, the next day's ring, a named decoy) and passes on its positive case; on the test AVDs the new tasks use `ClockFree` and `pm clear` as `alarm` does.

**Steps:** on kestrel-api37b (its lock; cold boot): `scripts\eval.ps1 suite --device emulator-5560 --multi-turn --tasks alarm-date,list-alarms` (3 of 3 each). Then under `a71.lock` and `gradle.lock`: `scripts\install.ps1 -Serial R58N66RVD7Z`; `scripts\eval.ps1 suite --device R58N66RVD7Z --tasks alarm`; `scripts\eval.ps1 suite --device R58N66RVD7Z --multi-turn --tasks alarm-date,list-alarms`. Expected: 3 of 3 each, the owner's part equal around each run, no test alarm and no recovery record left, `OwnerPhoneGuard` equal.

**Gate:** E +8 at least; the device runs as expected. Commit `feat(eval): alarm-date and list-alarms with their oracles, and the clock tasks on the A71 (plan 9C, Task 15)` with the trailer.

## Task 16: `meetings-alarms` on the A71

**Spec:** 16.5 (`meetings-alarms`); decision 10.

**Interfaces:** `MemoryTasks.MEETINGS_ALARMS` with `devices = BOTH`; on the A71 its setup makes the meetings and the 20 later events in `Calendars.forRun` with the marker in their titles and plan 9A's reminders, reserves the sixteen times of the check (the fourteen setup alarms and the two that the task creates; any owner alarm at one of them, or a first ring less than 3 hours away, makes the task untestable before any change), creates the fourteen as test alarms through `PhoneAlarms` (weekly on tomorrow's day, so that the check's "rings tomorrow" holds), and grants the evaluation's clock policy two exact authorizations, one for each missing time (the stored label `{marker}`, the time, one-time, the first ring as the intent will set it, and the final date tomorrow), recorded first in the recovery record; `{meetingsScope}` gives the task's words per device; the check `ClockAlarmsAt` reads `PhoneAlarms` on the A71, counting only marker cards and keeping its ring-date checks.

**Behaviours to test (E):** the A71's setup refuses before any change without the owner's secondary account, with an owner alarm at one of the sixteen times, or when the first ring would be less than 3 hours away; the restore deletes the events by their ids and the alarms by the record; the emulator's words and setup stay byte for byte as they are; **the rehearsal's inventory is 16**: after the rehearsal's own two authorized alarms, a complete read shows exactly sixteen marker cards at the sixteen times, all ringing tomorrow, before the restore.

**Steps:** `scripts\eval.ps1 rehearse --device R58N66RVD7Z --tasks meetings-alarms` (Samsung Calendar's event screens show the four reminders; the inventory of 16; everything put back); then one live run as an early signal, `scripts\eval.ps1 suite --device R58N66RVD7Z --live --multi-turn --tasks meetings-alarms --runs 1 --credit-budget 5`. Its three runs and its baseline entry come with the A71's whole multi-turn part in Task 22, because a per-task entry needs an existing part (`Baseline.tasksProblem`).

**Gate:** E +5 at least; the rehearsal and the run as expected. Commit `feat(eval): meetings-alarms runs on the A71 with Samsung Calendar and Samsung Clock (plan 9C, Task 16)` with the trailer.

## Task 17: The A71's sessions on this build

**Steps (each a watched run under `a71.lock`; the owner is not needed):**
1. `scripts\a71-commands.ps1 -Serial R58N66RVD7Z -Step screen,swipes,notifications,global,profiles,radios,sound,text,calls,timing,air,corpus` (B7).
2. `scripts\a71-session.ps1 -Serial R58N66RVD7Z` with every step but `install` and `earbuds` (B8).
3. `scripts\a71-providers.ps1 -Serial R58N66RVD7Z -EmulatorSerial <kestrel-api37> -LockHeld -Step a71-tests,a71-live,a71-restart,end`, with kestrel-api37's locks held by the controller (B9); the StrongBox or TEE path recorded; its live cases, about 4 AI Credits on each device, summed in the ledger.
4. `scripts\a71-agent.ps1 -Serial R58N66RVD7Z -EmulatorSerial <kestrel-api37> -Sitting 1 -Step setup,device-tests,recordings,speech,end` (B10, B11): the A71's device tests, `OwnActionsTest` among them; the structures of Telegram's self-chat and share picker, Gmail's compose screen and SystemUI, without their text; the agent's phrases through the air.

Every failure is triaged by the controller; `OwnActionsTest`'s cases get a root cause before the touch rule CREDITS is kept or changed.

**Gate:** the four runs ended with their scripts' expected lines; `Get-OwnerDataState` and `owner-check` equal. No commit unless a fix.

## Task 18: Sub-project 7's A71 checks and the listening measures

**Steps:** plan 7E's Task 9 as written (B14); plan 7F's Task 15 as written (B15), whose typed goal uses plan 7D's stand-in round and calls no model; `ConversationArchiveSpeedTest` and the index's measurement through `scripts\connected-test.ps1 -Serial R58N66RVD7Z` (B16); the listening plan's Task 9: `scripts\listen-check.ps1 -Serial R58N66RVD7Z -Only start,memory`, with `voice-memory -Auto` and `-Purge` (B17).

**Gate:** each result into the ledger against its target; the A71 put back. No commit.

## Task 19: One UI's parts, the settle time and `look_closer`

**Steps and behaviours:**
1. **The shade (B12, B13).** Record One UI 5.1's shade with `screen.ps1` into the raw folder and scrub it with the SystemUI allowlist (`scripts\lib\fixtures\systemui-a71.json`); fill the `a71` source of `systemui-parts.json` with the shade window's root view ID; root-cause `SystemUiFilterTest`'s failed case before any change, then run it on the A71 through `connected-test.ps1`; then `scripts\a71-commands.ps1 -Serial R58N66RVD7Z -Step radios`, whose Bluetooth case now waits for the shade to leave. Test (A): a fixture of the A71's shade is recognised as the shade.
2. **The settle time (B18).** Plan 8I's measure of the settle rule's time per kind of action, on the A71, into the ledger and spec 19.1.
3. **Samsung's Settings (B19).** Record the Settings pages that the guidance names (only reading; no switch touched) and scrub them with the Settings allowlist (`scripts\lib\fixtures\samsung-settings.json`); a test (G) that the guidance finds each recorded page's heading, or a fix with its test.
4. **`look_closer` on Android 13 (B20).** Reproduce with `scripts\a71-agent.ps1 -Serial R58N66RVD7Z -EmulatorSerial <kestrel-api37> -LockHeld -Sitting 2 -NewRecord -CreditCeiling <n> -Step prepare,look-closer,end` (Task 5's `-NewRecord`), with kestrel-api37's locks held by the controller because the step runs there too; it calls the owner's Copilot, 3 runs on each device (about 1 AI Credit per run with its screenshots), summed in the ledger from its `spent=` lines; find the root cause before any change; the fix with a test that fails without it; then the same call again, also with `-LockHeld`. **Before each of the two calls,** the controller reconciles the budgets: `n` is the smaller of 6 (this call's share) and what is left of the plan's live budget by the ledger, and a new record is started with that ceiling, so that the sitting's own ceiling of 150 can never exceed the plan's.
5. The raw folder is deleted at the end of each recording, also on failure.

**Gate:** each fix's tests; `scripts\gradle.ps1` for the touched modules, `--stop`; `scripts\test-scripts.ps1`. Commits per fix, each `fix(<module>): … (plan 9C, Task 19)` with the trailer.

## Task 20: Telegram's photos in test mode, only with a trustworthy self-chat indicator

**Spec:** 12 (test mode), the self-chat rule (`SelfChats`).

Test mode lets the agent send only to the owner's own self-chats; Telegram's share picker lists his chats, so test mode stops the share there (B21). A chat's title is controlled by users ("Saved Messages" can be any contact's name), so it is not enough.

**Steps and behaviours:**
1. From Task 17's recording of the picker, and the chat's screen, find an indicator that the row and the chat are Telegram's own Saved Messages that no user controls: a view ID, a drawable's class or description, or a fixed position that Telegram gives only to the self-chat, the same in the picker and in the chat. The ledger records the evidence (structure only).
2. **With such an indicator:** test mode allows the picker's tap on exactly that row, and checks the indicator and the selection again at the send (the picker's selected chats and the chat's header, right before Send). Tests (A or G, where the rule lives): the indicator allows it; an ordinary chat with the title "Saved Messages" is refused; a mixed selection (Saved Messages and another chat) is refused; a selection changed after the first check is refused at the send; a search result is refused. `telegram-photos` then gets `verdict = VerdictRule.Finished`, `check = listOf(ShareItems(3), …)`, `runsAtMost` removed (3 runs as other tasks), no `gap`, and a restore that deletes the delivered photos from Saved Messages by their message ids, read before and after the run. Run: `scripts\eval.ps1 suite --device R58N66RVD7Z --live --tasks telegram-photos --runs 1 --credit-budget 3`; the photos reach Saved Messages and the restore removes them.
3. **Without one:** nothing changes in test mode; `telegram-photos` stays `KnownGap` with `ShareItems(0)` and `runsAtMost = 1`; 1.2.3's notes keep the gap with the reason that Telegram gives its self-chat no indicator that users cannot imitate.

**Gate:** case 2's tests and run, or case 3's ledger evidence and no change. Commit (case 2) `fix(safety): test mode lets a share reach the owner's own Saved Messages in Telegram's picker by Telegram's own indicator (plan 9C, Task 20)` with the trailer.

## Task 21: Kestrel's folder on Android 13, and the screens' device tests

**Interfaces:** `scripts\spike-s11.ps1` gains real A71 support: it accepts the A71 through `Test-OwnerDevice` and `Assert-TestDevice`; it checks `Assert-NoOwnerFolder` before and after; it works only in an evaluation session's folder under `Documents/KestrelEval/<session>/`, with a deletion reservation that the owner's choice honours; it releases every persisted URI grant that it took and deletes its folders at its end, also on failure. Tests (S): the A71 is accepted only with these guards; a run that fails still releases its grants and folders; the owner's folder state is compared.

**Steps:** spike S11 on the A71 with the picker tapped by the plan's own code (`DocumentsPicker`, `scripts\lib\Picker.ps1`) (B30); the transcript's, the Customizations screen's and the learning loop's device tests that may run on a phone, through `scripts\connected-test.ps1 -Serial R58N66RVD7Z` (B31). If `spike-s11.ps1`'s A71 support cannot be built with these guards, this task is marked **blocked** in the ledger, S11 on the A71 stays a known gap, and the device tests still run.

**Gate:** the tests; the results into the ledger. Commit `feat(scripts): spike S11 runs on the A71 in evaluation folders only (plan 9C, Task 21)` with the trailer.

## Task 22: The A71's live series, with egress

**Owner's decision, 2026-12-23 10:50 CET:** Use the A71 only to validate Samsung-specific behaviour. Never run full suites on it again. This supersedes the full-series instructions below and in Task 25. Keep the four completed baseline parts from steps 4 and 5. In step 6 the suite passed at 94.2% against 94.2%. The multi-turn series stopped at the next run boundary under this rule. It was not judged and will not resume. Step 7 used the completed series offline.

**Spec:** 16.5, 16.6 (datamarking), 22.9 (the savings); decision 12.

**Amendment, 2026-12-22:** In `screen-timeout` run 1, two invalid checklist calls triggered the expected switch to GPT-6 Astra. Sending the context again and running just three steps on that model cost 15.21 credits. The former ceilings of 20, 15 and 25 credits were too low for this profile. Use 60 credits each for `none` and `assist` in step 4, 45 each in step 5 and 75 in step 6. Start fresh series without changing the profile or counting the stopped series toward the baseline.

**Amendment, 2026-12-23:** The `assist` series spent 65.96 credits in 67 attempted runs (63 passes), including three switches to GPT-6 Astra. The ceilings are safety stops, not spending targets. Allow roughly twice that spend for `assist` (130), 90 for each multi-turn series and 150 for step 6. Keep the completed `none` series at 7071f9a9 and the same installation. Start `assist` from scratch.

**Steps (cold, under `a71.lock`; `Unlocked`, `Silent` and `Listen` as the release checklist defines them; `OwnerPhoneGuard` around every command):**
1. The egress setup again (B32): Task 5 ran `egress-setup` on the A71 before the owner's sitting; this step checks that PCAPdroid is installed, set up and answering with its API key in `eval\local\`, and runs `egress-setup` again only when it is not (a confirmation that it then needs stops the step and goes to the controller).
2. A clean committed build: `git status --short` empty, then `scripts\install.ps1 -Serial R58N66RVD7Z` at `HEAD`, whose commit the series record; no baseline is recorded from another build.
3. B29: the suite's old `email-self` test mails in the owner's Gmail are found by the suite's own marker and removed by the suite's restore, or recorded as none.
4. `scripts\eval.ps1 suite --device R58N66RVD7Z --live --egress --compare --record-baseline --credit-budget 60` with `none` (B22, B25, B27, B28): judged against plan 6B's A71 part and recorded as the A71's new `none` part, with `alarm` among its tasks; then `--customizations assist --live --egress --compare --record-baseline --datamarking off --credit-budget 130`.
5. `scripts\eval.ps1 suite --device R58N66RVD7Z --live --egress --multi-turn --record-baseline --credit-budget 90` with `none`, which records the A71's multi-turn part with `meetings-alarms`, `alarm-date` and `list-alarms` among its tasks (B6, B23); then `--customizations assist --live --egress --multi-turn --compare --record-baseline --datamarking off --credit-budget 90`.
6. Plan 6C's Task 7, Step 7 (B24): the suite and the multi-turn tasks with `--datamarking on`, compared with the parts recorded in steps 4 and 5 (`--credit-budget 150`).
7. Plan 8I's savings (B26): `scripts\eval.ps1 savings` over steps 4 and 5.

A fall is triaged by section 16.5's rule, never retried for a pass. The egress lists show only Kestrel's allowed hosts, with 0 failures.

**Owns:** `eval\baseline.json`'s A71 parts. **Gate:** the series pass by 16.5; the egress clean; the owner's data and alarms equal. Commit `eval: the A71's baseline parts with none and assist, its multi-turn part, and alarm (plan 9C, Task 22)` with the trailer.

## Task 23: The whole-plan review, the gate and the rebase

**Steps:**
1. A whole-plan review of `e0ccde61..HEAD` (process rule 3), and its fixes.
2. `git rebase main` onto `main` as it then is (with plan 9B's work), resolving any conflict in `AlarmSchedule.kt` or the safety rules by the plan's decisions; the controller approves the rebase.
3. On the rebased branch: `scripts\gradle.ps1 check kestrelAudit` (every JVM test, the lint, the audit), `:app:assembleRelease` with "No debug classes."; `scripts\test-scripts.ps1` in both shells.
4. Under `a71.lock`: `scripts\install.ps1 -Serial R58N66RVD7Z`; Task 15's A71 runs and Task 16's rehearsal again, because 9B's safety changes pass through `AlarmSchedule`'s presses and the policy.

**Gate:** green, with the counts of the tasks' deltas over Task 1's base; the A71's clock runs as in Tasks 15 and 16.

## Task 24: The results and the documents

**Steps:**
1. Spec 19.1 gains "**Samsung Clock and the A71 (plan 9C).**": the facts of Samsung Clock 12.2 that the plan relies on, Task 9's probes, Tasks 15, 16 and 22's runs, and each backlog item's result, counts and kinds only; section 18.8 gains rows 9C and R6; 11.5's rows name both clock apps.
2. `docs/testing.md`: test alarms on the A71, `PhoneAlarms` and its recovery records, the evaluation's clock policy, `screen.ps1` on the A71 and the scrubber, `Test-OwnerDevice` and `OwnerPhoneGuard`; `docs/evaluation.md`: the clock tasks on the A71, `alarm-date`, `list-alarms`, `meetings-alarms`, and egress on the A71; `README.md`'s `eval.ps1` paragraph.
3. The Minors of the plan's ledger (process rule 3), each with its test.
4. The session's raw folder and every recovery record are confirmed gone.
5. `scripts\test-scripts.ps1`; commit `docs: plan 9C's results, Samsung Clock and the A71 (plan 9C, Task 24)` with the trailer.

## Task 25: Release 1.2.3 (plan R6)

**Owner's decision, 2026-12-23:** the A71 validates only Samsung-specific behaviour (Samsung Clock and its alarms, One UI's Settings and tiles, Samsung's sliders, Samsung Gallery, One UI's battery, and touch mode after the PIN typed with keys), and no suite runs on it again. This replaces the A71's suite lines of this task. `docs/testing.md`'s "What the A71 checks" lists the checks, and `docs/release-checklist.md` runs them.

`docs/release-checklist.md` from step 1, on the merged `main`: the version 1.2.3 with the version code 123 first; every step on kestrel-api37 and each step's A71 line (install; the Samsung-specific tasks live with `--tasks` and `compare=a71` over those tasks, the multi-turn clock tasks `alarm-date`, `list-alarms` and `meetings-alarms` with `compare=a71-multi-turn`, `a71-commands.ps1 -Step swipes,radios` and `a71-agent.ps1 -PhoneOnly -Step look-closer`; and the A71's egress list), which the ledger counts against the plan's credits; the update test from 1.2.2 on the disposable AVD, whose database stays at version 6; step 12's put-back, which on the A71 also removes the fixture app `dev.kestrel.testapp` and confirms that no test alarm, test event, timer or recovery record is left (PCAPdroid stays, as AGENTS.md says); `docs/release-notes/1.2.3.md` that names Samsung Clock's support, the A71's results in place of its old gaps, and the gaps that remain (the device's limits, the owner's choices, the earbud microphone and `waze-home` without a Home, the suites that no longer run on the A71 by the owner's decision, Telegram's photos if Task 20 kept the gap, and open risks 1 to 4); then the tag `v1.2.3` and the check of the published release, by the controller. The owner installs 1.2.3 on his S23+ himself.

**Gate:** the checklist passes.

## Counts at the end

Over Task 1's measured base: G +48 at least, A +4 at least, E +34 at least, S +26 at least. Each task's report gives its exact deltas.

## AI Credits

| Task | Live call | Budget |
|---|---|---|
| 16 | `meetings-alarms` on the A71, once | 5 |
| 17 | The providers' live cases on the A71 and kestrel-api37 | 8 |
| 19 | `look_closer`, 3 runs on each device, before and after the fix (12 runs at about 1 each) | 12 |
| 20 | `telegram-photos` once (only with an indicator) | 3 |
| 22 | The suite with `none` and `assist`; the multi-turn tasks with both; datamarking on | 20 + 20 + 15 + 15 + 25 |
| 25 | The release's A71 lines (the Samsung-specific tasks, the multi-turn clock tasks and `look_closer`) | 25 (kestrel-api37's lines as for every release) |
| Reserve | Live checks of fix rounds (Task 26 on) | 30 |

The plan's total is 148 for Tasks 16 to 25 and 30 of reserve, 178 in all, below the limit of 180. A call that takes `--credit-budget` stops with exit code 7 when it would pass what is left; for the calls that take none, the controller checks the ledger's sum before each one.

## Open risks

1. **The S23+'s Samsung Clock may differ.** The fixtures come from Samsung Clock 12.2 on One UI 5.1. The S23+ runs a newer One UI, whose Clock may change IDs, words or the date picker. Kestrel then reads an incomplete list or stops a move with a fixed sentence and says when the alarm rings, so a mismatch is never silent and never changes another alarm; the owner's report from the S23+ decides a follow-up, which needs fixtures recorded there with his consent.
2. **English only.** Both clock readers read English words (the A71 is `en-US`). A phone in another language gets an incomplete read or the fixed sentence, not a wrong alarm.
3. **The owner's own sort order and alarms of the same time.** Decisions 5, 17 and 18 read the whole list and refuse what is unclear, so the worst case is a question to the owner.
4. **The limit of 50 alarms** is verified on the JVM only (decision 6).
5. **A live run's alarm without the marker.** Decision 14 refuses it inside Kestrel; if one appears anyway, decision 9 stops the restore and the controller handles it with the owner.
6. **Plan 9B in parallel** may change `:core:agent`'s safety rules; Task 23 rebases and runs the A71's clock checks again.
7. **A test alarm left by a stopped run.** The recovery record and `recover` run in the same session; the controller acts before the first ring.
8. **The allowlists grow by hand review.** A node or value that they miss makes the scrubber throw, never let a value through; the controller's check of every scrubbed fixture is the second line.
9. **Telegram may give its self-chat no indicator that users cannot imitate**; then Task 20 keeps the gap.

## Resolved decisions

- **O1 (corrected by the controller, 2026-12-18).** AGENTS.md wants PCAPdroid on both test devices, kestrel-api37 and the A71, so the egress check runs on the A71 (decision 12; Task 22 and the release). The poisoned-file suite, the learning series and the live injection stay off the A71. AGENTS.md is not changed by this plan.
- **O2 (resolved).** The controller states `-InstalledDatabaseVersion 2` for Task 4's install.

## Changes after review 1

The first rubber-duck review (2 Critical, 15 Important) moved the recordings before the code that deletes alarms, forbade test alarms at the owner's times, made the owner-data guards act on the A71, gave `takes` the intent's next ring, made the move's search turn at the list's end, recorded the list as `SHOW_ALARMS` opens it and probed with and without `SKIP_UI`, moved the baseline recordings into one series, fixed the commands that did not exist in that form, named sitting 1's items, added `OwnActionsTest` and the Bluetooth wait to the backlog, added the whole-plan review, gate and rebase, and tested the safety check's decision for Samsung's presses. Reviews 2 and 3 below change several of these again.

## Changes after the final check

- **R5-1.** Decision 14 and Task 14: every authorization is bound to the run id that granted it, accepted only while that run is active, and revoked as the first step of its run's restoration; a test grants an authorization that stays unused and then runs an unrelated task in the same session, whose identical `set_alarm` is refused.
- **R5-2.** Decision 8 allows a one-time test alarm's first ring today when it is at least 3 hours away, as Task 15 and Task 9's fixture need; Task 8 tests it through `PhoneAlarms.reserve`.
- **R5-3.** Task 3: `OwnerPhoneGuard` tells a credential that was absent from the start and is unchanged apart from a lost one; `egress-setup` may run in the first case; both are tested, and live commands still require the credential.

## Changes after review 4

Review 4 (GPT-6.3 Astra) of `aac5453c`, keyed by its IDs, with the controller's decisions of 2026-12-18 on the owner's sitting:

- **R4-C1.** Decision 14 and Task 14: the clock policy is installed with every evaluation session on the A71, before any model action, and is deny-by-default by an allowlist of safe actions, so that action kinds added later are denied too; only clock tasks' setups grant narrow authorizations; tests for an unrelated live task's stand-in, a missing installation and a policy lost in the middle of a session.
- **R4-C2.** Decisions 9 and 14, Tasks 14 to 16: every operation of the model runs on an exact authorization (stored label, time, recurrence, first ring, final date) recorded before the launch, bound to that operation and used once; its state is written by Kestrel and mirrored in the recovery record; an interrupted operation is reconciled against a complete inventory; tests for process death right after the launch and right after Save.
- **R4-C3.** Decision 9, Tasks 8, 9 and 12: no unlabelled alarm is created on the A71; the probe API has only labelled variants; the unlabelled rule stays conservative with synthetic tests; the final check is a complete inventory comparison that fails on every leftover, with or without the marker.
- **R4-I1.** Decision 12 and Task 5: `egress-setup` runs on the A71 at Task 5's end, before the sitting, whose conditional item takes any One UI confirmation; Task 22 checks it again.
- **R4-I2.** Task 15: the A71 prompt of `alarm` names the marker and a reserved time still at least 3 hours ahead today, so that the tomorrow-against-today regression stays and the first ring keeps the minimum; its authorization is specified; tests of the generated prompt and of both the scripted and the live authorization paths.
- **R4-I3.** Task 5's gate: the sitting scripts' dry runs run on kestrel-api37 under its locks and owner-data checks, never on the twin.
- **R4-I4.** Task 19: both `look-closer` calls pass `-LockHeld`.
- **R4-I5.** Decision 15 and Task 10: Samsung Clock is registered with no capability in Task 10, which now runs before the first A71 install (Task 4); tests that it refuses every alarm change until `CHECK` exists, while a genuinely unknown clock keeps its behaviour.
- **R4-I6.** Decision 7 and Task 2: the watched run's supervisor deletes the raw folder after a forced termination, every recording start removes abandoned raw folders, and a test kills a recording child.
- **Minors.** Task 9's step 1 treats a failed bootstrap alarm's state as unknown until a complete read verifies it; Task 19 reconciles the sitting-2 record's ceiling (`-NewRecord -CreditCeiling`, Task 5) with the plan's remaining budget before each of its two calls.
- **The owner's sitting (the controller's decision).** The Galaxy Buds item is dropped and stays a known gap (B3); the plan's script installs missing Play apps through Play's interface and lists each (Task 5); Firefox's crash-report question is answered "Don't send" by the plan's script (Task 5, B4); nobody sets Waze's Home. The owner's hands are needed only for the two real touches, and the Copilot or Telegram sign-in or PCAPdroid's confirmation when needed: about 5 minutes, at most about 13.

## Changes after reviews 2 and 3

Reviews A (default model) and B (GPT-6.3 Astra) of `2f257955`, keyed by the controller's IDs:

- **O1.** The egress check runs on the A71: `egress-setup` is Task 22's step 1, the live series run with `--egress`, and the release has an A71 egress line (decision 12, B32). Every planned edit of AGENTS.md is removed (Tasks 2, 3 and 6 of `2f257955`, the file table and the amendments); the plan's extra restrictions stay in the plan and its code ("Global constraints"). O2 is resolved.
- **S1.** The first test alarm is created only after a complete read with both ends established (Task 7's read-only windows; decision 17), and only in Task 9's single watched session, which removes it, verified, before it ends, also on failure (the `finally`'s recovery, and the controller's removal in the same session). Before every action the front app, the marker and the switch are checked again; afterwards the owner's cards are compared as a full multiset with every field (decision 8).
- **S2.** Decision 14 and Task 14: `EvaluationClockPolicy` inside Kestrel allows only the run's marker, reserved times and lead time, checked again right before the launch, and denies every other change in the clock app while an evaluation runs on the A71; tests for a wrong time, a missing marker, a screen bypass and a cancellation.
- **S3.** Decision 9 and Task 8: a marker reserved against the full inventory; a durable private recovery record per run id with the inventory, the expected identities and each operation's state, written before each change; deletion only of what the record proves to be the run's; unmarked differences stop and escalate; tests for interrupted creation, selection, deletion and recovery, and a missing or corrupt record; the bounded probe API (`none`, `distinct`, `long25`) with the same checks, and unlabelled probes only after a labelled probe and a recovery passed.
- **S4.** Task 20: the self-send needs a recorded indicator that users cannot control, checked again at the send, with negative tests (an ordinary chat with the same name, a mixed selection, a changed selection); without one, the gap stays.
- **S5.** Task 5 audits and corrects the A71's session scripts before the owner's sitting: `Add-TestContacts` into the secondary Google account with cleanup by exact ids and refusal without the account; `a71-agent.ps1` keeps the owner's profile, memory and routines and restores the touch settings; the Waze mock-location probe is removed; `-Items` skips sitting 1's Item 3 before any side effect. Historical consent does not count (global constraints).
- **S6.** Decision 17: a read is `Complete` or `Incomplete`, never silently shorter; every change refuses on `Incomplete`; tests for cut cards, repeated windows, interrupted scrolling and unknown layouts (Tasks 8, 10 and 11).
- **S7.** Decision 16: `takes` is evaluated against the `FiringPlan` made right before the launch; tests for crossing a minute and midnight and a conflicting dated card (Tasks 10 and 12); plan 9A's `Passed` behaviour stays.
- **S8.** Decision 18: a unique new candidate before any press, the requested date already set refused before the intent, and verification after Save; tests for duplicate labels and candidates in different windows; an ambiguous result never claims success (Tasks 10 and 13).
- **S9.** Decision 15: Samsung Clock is registered with `READ` in Task 11, `CHECK` in Task 12 and `MOVE` in Task 13; a missing capability refuses; no intermediate commit fires an unchecked intent.
- **S10.** Task 16: the rehearsal's inventory is 16; Tasks 15 and 16 separate the owner's alarms by the reservation without weakening the date checks; Task 15 gives `alarm-date` and `list-alarms` independent positive and negative oracles; Task 20 changes `telegram-photos`' `KnownGap`, `ShareItems`, run cap and cleanup of the delivered message only with an indicator.
- **S11.** Task 4 reads the conversion's status read only from `owner-check` and checks idempotence on a second start; Task 3 extends `Session.guarded` with `OwnerPhoneGuard` on the A71, with its failure paths tested.
- **S12.** Task 19 passes the A71's serial and uses Task 5's `-NewRecord` for its partial sitting 2; Task 22 reinstalls a clean committed build before recording a baseline; Task 21 gives `spike-s11.ps1` real A71 support with the owner's folder isolated, a deletion reservation, grant cleanup and tests, or the task is marked blocked.
- **S13.** Decision 7 and Task 2: an allowlist of the attributes and their values, tests with owner values in every retained field, the same scrubber with its own allowlists for Settings and SystemUI (Task 19), a raw folder restricted to the current user, and deletion on cancel, abandonment and failure.
- **S14.** The file table's and the decisions' task numbers match the new order; the architecture gate also catches the `GoogleClock` and `SamsungClock` types and constants outside the registry (decision 1, Task 10); Task 19's credits are 12 (3 runs on each device, before and after, about 1 each).

## Changes after the whole-plan review

The review of `e0ccde61..fe7d00a9` (Opus and GPT-6.3 Astra), fixed in Task 23:

- **W1.** The timer's cleanup deleted only the timer whose end followed the recorded send, and only while it was the clock's only timer. The second review replaced this: see R1.
- **W2.** The alarms are reconciled only after the run's grants are confirmed revoked (`EvaluationClockRun.armAlarmRecovery`); a failed revocation keeps the record and escalates. `clock-alarms recover` first revokes the run in every open evaluation session.
- **W3.** `PhoneAlarm` drops the display-derived `specificDate`: a one-time card is its ring date, so an owner's dated card read again after midnight is the same card in every comparison (decision 8).
- **W4.** The lead time is elapsed time in the device's zone (`AlarmLead` in `:core:agent` for Kestrel's policy, `PhoneAlarms.requireLead` in `:tools:eval`, which stays independent of the code under test); the eval reads the phone's instant and zone; the policy checks the lead again right before the send.
- **W5.** `PhoneAlarmStore.create` refuses while any run's record or pending file is in `eval\local\recovery`, under a file lock on the folder.
- **W6.** `EvaluationClockPolicy.allowsScreenAction` judges the target's element and window against every registered clock and the resolved one; an action without a target is refused while any clock window shows.
- **W7.** `OwnerPrompts.Tests.ps1` checks every assignment to the logged answer against the fixed answers and the validated dry-run answer.

## Changes after the second review

The second review of `fe7d00a9..eb9b9013`, fixed in Task 23 with a test for each finding that failed first:

- **R1 (A1, A2 and A9).** No timer on the A71 carries a proof that it is the run's. A matching end proves nothing: Kestrel's send can fail while the owner starts a timer of the same length seconds later. The timer that Kestrel sends carries nothing of the run's, because the model chooses its label, and no screen of Samsung Clock was verified to show a label. The timers page can also change between any check and the press of its generic Delete. So the script's taps on the timers page, its tip dismissal and the send window are gone, and the A71 restore never deletes a timer. A first version of this fix left the run's timer running, which rang on the owner's phone; decision 19 replaced it: no evaluation starts a real timer on the A71.
- **R2 (A3).** `SessionClockPolicy` reads its state under the lock that a send holds, and its revocation keeps the ended run's grants and recorded timers (`ended=<run>`) until the next run starts. The revocation's answer is the run's final evidence: `EvaluationClockRun.requireRevoked` writes its operations into the recovery record and prints the recorded timers as `clock-timer=`.
- **R3 (A4).** `clock-alarms recover` revokes only on a whole list of distinct, well-formed session ids and a whole state from each session (every field, its active and ended run a run's id or `none`); otherwise the recovery record stays.
- **R4 (A5).** Right before an alarm's send, the policy computes the intent's first ring from the device's current time and zone and the grant's days (`AlarmDay.first`, which `FiringPlan` uses too) and sends only when it is the grant's first ring, then checks the lead.
- **R5 (A6).** A recovery record keeps its start as an instant with its zone, and `PhoneAlarms.compare` works on instants: an unchanged list matches across the autumn change, and an owner's alarm counts as rung only when every instant of its local time in the reads' one zone fell between them, never across a change of the zone or at a time that the spring change skips.
- **R6 (A7).** A record written before eb9b9013 is still read: its obsolete `specificDate` is checked by its old rule and dropped, and a start without a zone excuses no ring. `eval\local\recovery` held no such record.
- **R7 (A8).** `OwnerPrompts.Tests.ps1` finds the variable that an assignment sets through the syntax tree (a typed, parenthesized, scoped or multiple target and a `foreach` variable), and the dry-run answer's default must be one of the fixed answers, because PowerShell does not check a default against a ValidateSet.
- **R8 (the rehearsal of 2026-12-23 at 17:28).** `ReservedAlarmTimes` checked the lead when the setup started, but its grants for the model's one-time alarms came 20 minutes later, when 20:45 was under three hours away. The reservation now checks every alarm's lead, and each one-time alarm's first ring, at the latest time at which it can be set: 30 minutes for the setup (fourteen weekly alarms took 19) plus the run's command limit of 10 minutes. `ReservedAlarmTimes.inBound` refuses to set or grant any alarm after that time, before the change, and each alarm's lead is checked again right before it is set. So `meetings-alarms` on the A71 is untestable from 40 minutes before the three-hour limit of its first one-time alarm until both one-time alarms ring tomorrow.
