# The Learning Loop (Plan 8H of Sub-project 8) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

This plan is `docs/superpowers/plans/2026-12-06-sp8h-learning-loop.md`. It follows process rule 1 (`.superpowers\sdd\ledger\process.md`): it specifies behaviour, not finished code. Each task gives the interfaces that other tasks depend on (signatures and stored shapes only), the decisions with their reasons, the behaviours that its tests must cover, the files that it owns, and its gate. The implementer writes the code test-first and shows every new test failing (process rule 2). Each task is a complete vertical slice: it compiles and passes on its own, with no temporary shim.

**Goal:** The learning loop of spec 22.8 works as one system. A verified task can suggest, besides 8E's route lines, a memory entry built from the owner's own words (`finish`'s new field `memory`) and a skill: Kestrel offers "Should I save this as a skill?" in fixed words, and only after the owner's yes does one call of the versatile model draft the skill's `routine.json` and `SKILL.md`, which wait as pending candidates until he approves them through the review's approval. Every memory entry, route line, instructions file, skill and routine has a stable identity in `customization_usage` with its provenance, which follows it through new revisions by the line diff. Kestrel counts each one's successful uses and the failed runs in which it was used, turns a routine off after two failures of its own replay in a row, lists "May be out of date" items with Edit, Delete and Keep, expires learned items after 60 days and 20 verified tasks without a successful use, with "Put back", lets use decide which entries of the skills index lose their descriptions, and has the switch "Suggest memories, instructions and skills". The owner's data on kestrel-api37 is read as it is (no conversion), and no device test changes it.

**The spec sections that this plan implements** (main spec `docs/superpowers/specs/2026-11-12-kestrel-design.md`; each task's brief names its own):
- 22.8 entirely: 22.8.1 (suggestions), 22.8.2 (use, failures and expiry), 22.8.3 (stable identities and provenance);
- 22.3.1 (each entry's and line's stable id), 22.3.2 (`customization_usage`'s payload; the learning switch outside the key), 22.3.4 (pending candidates, approval by compare and set, groups), 22.3.7 (the Review tab's learning parts), 22.5.5 (the memory question; the `memory` tool), 22.5.7 (the suggestions' lifecycle that 8E built), 22.6.2 (the index and use), 22.6.4 (the drafted `SKILL.md`), 22.9.1 (the learning loop off in the Evaluation context; the debug switch), 22.10 (`GuidancePort`'s reports; the learning loop's rules in `:core:customization`);
- section 11.1 (Kestrel's own "remember" and "forget"), 11.7 (stuck), 11.8 (the completion check), 11.9 (routines, the routine offer and its order: offer, one model call, read-back, save after yes; route notes), 12.3 (how the typing rule reads words), 18.8's row of 8H and its "Order", "The owner" and "Done when" lines, and the decisions D38, D39, D43, D44, D45, D47, D49 and D50 with the sources B71, B72 and B77.

**Architecture:** `:core:agent` keeps everything that runs (D50): what a run used and how it ended (`RunUse`, `RunCourse`) and the port that takes it (`UseRecorder`, which `GuidancePort` gains as `uses`), the presence rules in `RunGuidance` and `TaskMemory`, the replay's typed failure (`ReplayFailure`, `ReplayFault.of`), the command's words (`TaskRequest.commandWords`) and who asked for a memory write (`MemorySource`, read from the run's allowance), `finish`'s `memory` field and the owner-words rule of a memory proposal, the skill offer and the skill draft (`RoutineMaker.draft`), and the index's demotion order. `:core:customization` owns the policy: the usage payloads and their wire forms, the one reading of an item's lines, the stable identities through revisions (`UseRows.follow`, the commit's `LineOrigin`, `LineDiff.pairs`), the recording of a run's use (`UseLedger`), the routine's turning off, "May be out of date", expiry and "Put back", one ledger of waiting suggestions for the three kinds (`WaitingSuggestions`) behind one `Learning` (`SuggestionDesk`), and the drafted skill staged as candidates of the origin `drafted`. `:core:safety` reads one more category of the owner's command, `REMEMBERING` (`TaskAllowance`). `:core:conversation` builds the command's words for each round and asks the one spoken question. `:app` wires the scope of learning per context (the switch), the skill's draft outside a round, the removal of an expired skill folder after the command's end inside the folder's lock, the Review tab's and the cards' new parts, and the guard of the owner's store around every device test; the debug hooks answer the learning state by counts and drive the draft in an evaluation session.

**Tech Stack:** Kotlin 2.4.21 on Android (minSdk 33, target 37), Room 2.8.5, kotlinx.serialization 1.13.0, kotlinx.coroutines 1.11.0, java-diff-utils 4.18, Jetpack Compose with Material 3, JUnit 4.13.2, AndroidX Test, PowerShell 7.3, Pester 6.2.0. No new library.

## Dependencies: plans 8B and 8F as built

The base is `sp3` at `main` = `04159bdd` (plans 8A to 8G). The names below are HEAD's, checked with `git grep`; the notes that 8F's whole-plan review left for 8H (`.superpowers\sdd\ledger\plan-8hi-notes.md`, items 1 to 5 and the 8H items of the added list) are decided under "Changes to the design" and folded into their tasks.

- **The usage rows.** `customization_usage` rows are `UsageRow(id, payload)` through `CustomizationTables.usage/usages/putUsage/deleteUsage`; `RowCodec` (internal, `Json { ignoreUnknownKeys = true; encodeDefaults = true }`) holds one payload type per meaning, none with a default on its distinguishing fields; `UsageIds` has `NEW_PATHS`, `IMPORTS`, `PINS`, `ROUTE_PROPOSALS`, `SUGGESTIONS`, `REJECTED`, `ROUTINE_SIGNATURES`. `EntryUsage(item, line, provenance, proposals, failedRuns @SerialName("strikes"), converted)` (`store/EntryUsage.kt`) is one route line's row by a random id; `Provenance { LEARNED("learned"), OWNER("owner") }`; `EntryRows.of/put/lineFingerprint/carry/dropItem`, used by `StoreWrite.approve` (`carry`), `CustomizationStore.kt:329`, `conversion/ConversionState.kt:36,45`, `MemoryConversion.keep` (`:229-241`) and `SuggestionDesk.accepted` (`:164`).
- **The store.** `CustomizationStore(context, rows, clock, newId, gate)` with `writing { StoreWrite }`, `reading { Decoded }`, `kestrelWrites`, `commitKestrel`, `save(edit, privacy)`, `stage(name, files)` (an import: candidates of one group by `importId`, `Origin.Import(number, name)`), `approve(ref)` and `approveAll(importId, refs)` (each a compare and set), `dropImport`, `undo`, `delete(item, approved, folderFingerprints)`, `pin()`, `pinned(pin)`, `pinnedRevision(pin, id)`, `itemOfRevision(revision)`, `commandEnded(pin)`, `skills: SkillOperations` (`routineWrites`, `saveRoutine`, `countSignature`, `deleteSkill(name, shown, fingerprints)`, `folders()`); `StoreWrite.commit(item, path, bytes, origin, privacy, fingerprint)`; `Revision.item`; `Origin` (sealed: `Kestrel` "as a suggestion that the owner accepted (plan 8H)", `Model.kt:51`; `OwnerEditor`; `Folder`; `Conversion(domain)`; `Import(number, name)`); `LineDiff.of(base, text)` over java-diff-utils. `commitKestrel`/`KestrelWrites.commit` are also called from `app/src/androidTest/.../CustomizationsScreenTest.kt:240,257,366`, `app/src/debug/.../OwnerCanaries.kt:274`, `app/src/test/.../SkillsPartTest.kt:81`, `WriteToFolderTest.kt:89` and `app/src/testDebug/.../CustomizationHookAnswersTest.kt:503`.
- **The memory.** `MemoryFiles` (`memory/MemoryFiles.kt`) is the one reader of a memory item's entries: `MemoryFile.entries` are the entries in their order, and `IndexedEntry.index` (the Memory tab's `MemorySpot.index`) is the line's index among the file's text lines (`:35`, `:88-90`); `EntryText.line(entry)` is an entry's canonical written line. `MemoryChange` (`Add`, `Remember`, `Change`, `Remove`, `Edited`, `Deleted`), `MemoryWrites.check/apply(ready, author)`, `MemoryAuthor { KESTREL, OWNER }`; `app/src/main/kotlin/dev/kestrel/app/orchestrator/Requests.kt:418-428` parses Kestrel's own "remember that … is …" and "forget …" (English only; `NO_KEYS` holds the objects that name no key), and `LocalRequests` (`:core:conversation`) runs the parsed request with `MemoryAuthor.KESTREL`. `TaskAllowance.from` (`core/safety/.../TaskAllowance.kt`) reads verbs in a command position (the start, or after "and", "then", "please", "also", "kestrel") in English and Serbian (Latin, and Cyrillic through `Normalizer`); `Category` is in `core/safety/.../Proposal.kt`; `TaskAllowance.CARRIES` holds sending, calls and deleting.
- **The learning of 8E.** `Learning` (`proposeRoutes`, `answer`), `NoLearning`, `RouteDraft`, `SuggestionKind { ROUTE("route") }`, `SuggestionAnswer`, `SuggestionRef(id, kind, packageName, appLabel, path, line)`, `SuggestionOutcome { Accepted(path), Rejected, Gone }` (`guidance/Learning.kt`); `SuggestionDesk(store) : Learning` with `pending()`, `edit(id, takes)`, `SuggestionEdit`, `SuggestionEditing { Taken, Waits, Gone }`, `LIFETIME_MILLIS` (7 days) (`routes/SuggestionDesk.kt`); `StoreGuidance(store, pin, learns: Boolean)` gives `SuggestionDesk` or `NoLearning`, and is called with `learns = false` in `RoutineConversionDeviceTest.kt:100`; `CustomizationSpace.learns` (the owner's always, a session's by its debug switch), read in `EvaluationSessionsTest.kt:351-372` and `RoundCustomizationsTest.kt:171-179`; `MemoryTexts.suggestion(ref)`, `MemoryTexts.question(ready)`; `SuggestionReads` and `TranscriptSuggestions` (`:app` conversation screen), `SuggestionList` (`:app` customization screen); `GoalRunner.finish` (GoalRunner.kt:244-284), "the one exit of every round", returns before any question when `!ready.asksAfterReport` (`:261`; `asksAfterReport = !debuggable`, AppGoalEnvironment.kt:180), and otherwise asks the routine offer or, by voice, the first suggestion; `RoundEnd.suggestions` (ids).
- **The run.** `TaskRun.finish` (`:897`) verifies with `CompletionCheck`, then `memory.admitted(call.notes)` → `learning.proposeRoutes`, then `routineWrites.countSignature(signature) == OFFER_AT` (2) → `offerRoutine` (`:928`); `Ended(reason, …)` ends a run; `UNVERIFIED` is thrown by the gate before a finish (a lock or a call), by Kestrel's screen or an agent-free front at the finish, and by `Verdict.Unverifiable`; `STUCK` by the escalation (`ASK_STUCK` declined, `END_STUCK`) and by `FrontCheck` (Play services' hand-over, a crashed app). `Agent.end(run, result, report)` runs on every path under `NonCancellable` (Agent.kt:27-33). `RoutineReplayer.replay(match): String?` (RoutineReplayer.kt:42-89) fails at eleven sites (the screen before, the element, the arguments, the pause, `Outcome.Failed`, `Outcome.Refused(reason, rule)` with or without a rule, `Outcome.CheckFailed`, `PermissionRefused`, the screen after, "no app was in front", the title), and a touch or stop cancels it with an exception. `TaskMemory` (`load`, `context`, `alias`, `acted`, `admitted`). `RunGuidance` (`standing`, `atStart`, `afterStep`, `steered`, `beforeCall`, `indexed`, `named`, `load`, `loadFile`, `started`, `search`, the private `index()` sorted by name). `AgentCall.Finish(summary, evidence, signature, notes)`; `Tools.FINISH`'s schema; `ToolArguments`; `enum class CallRule` in `core/agent/src/main/kotlin/dev/kestrel/agent/StepNote.kt:86`. `TaskReport.offerRoutine`, `.suggestions`, `.recording`; `Recording(request, steps, signature, elapsed)`. `RoutineMaker(model, owner, routines, redactor, quoting, onCall, nowMillis)` with `save`, `offer`, `build` (whose `others` leaves out the approved routines of the same name, RoutineMaker.kt:79), `TOOL` (`make_routine`), `OFFER`, `NAME_QUESTION`.
- **The skills of 8F.** `PinnedSkill(name, path, revision, description, version, modelInvocable, userInvocable, body, links)`, `SkillLink`, `PinnedRoutine(path, revision, routine)`, `RoutineWrites` (`approved`, `save`, `countSignature`) (`guidance/Skills.kt`); `SkillFormat`, `SkillNames.slug(name, taken)`, `RoutineFormat.write/read` (strict, `format: 1`), `RoutineText.steps`, `Layout.skillPath/routinePath/skillOf`; `TraceEntry.Loaded(name)` holds a record-form name.
- **The screen.** `CustomizationsModel` (`openItem`, `save`, `delete`, `approve`, `approveAll`, `dropImport`, `accept`, `reject`, `editSuggestion`, `addEntry`, `changeEntry`, `removeEntry`), `ReviewGroup`, `SkillsPart.delete(name)` over `CustomizationsFolder.deletingItems(items, delete)` (`FolderSync.deletingItems` under the sync's lock), `CustomizationTexts`, `CustomizationsTab { …, REVIEW }`.
- **Settings.** `SettingKeys` in `AppGraph.kt` (`CUSTOMIZATION_CONVERTED`, `CUSTOMIZATION_FOLDER`, `FOUND_CONTACTS`); an evaluation session's settings live in its own database.
- **The hooks and the evaluation.** `customization-eval` (`CustomizationHooks`, `CustomizationHookAnswers`): `owner-check` answers `store= memory= settings= ownerFolder= folder=`; `suggestion-accept` answers `pending= accepted= lines= private=`; the debug `AgentScripts` holds the scripted model's replies of a dry script. `:tools:eval`: `LearningCommand`, `LearningTasks.ROUTE_SUGGESTION` (dry script `route-suggestion.json`), `RouteSuggestedAndAccepted`, `EvaluationSession.ownerHashes` (`store memory settings folder`), `Hooks.customizationOpen(…, learning)`.
- **Device tests in the owner's context.** Many `:app` device tests run goal rounds through the real `AppGraph` in the owner's context (for example `AgentEndToEndTest`, `ConversationScreenTest`, `TranscriptScreenTest`, the voice tests); `OwnerFoundContactsRule` keeps the found contacts around them. Nothing keeps the owner's store around them today, and 8E's route proposals and 8F's signature counts already reach it from such runs (Task 10). `:devicetest`'s `SyncAtRunStart` is set as the runner's `listener` by build-logic's `syncInstallsAtDeviceTestStart` (`DeviceTests.kt`).
- **The database stays at version 6.** Every new piece of data is a payload of `customization_usage` rows (an encrypted JSON blob by a random or fixed id), a drafted skill is candidates of the existing table, and the learning switch is a setting: no table or column changes, `core\privacy\database-version.txt` stays `6`, `ReleasedSchemaTest` keeps passing on `6.json`, and AGENTS.md's database line is not changed.

## Global constraints

The rules of AGENTS.md hold for every task; this list names the ones that a task meets most often.

- **The owner's hard rule:** no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. A step that would patch a symptom is a fault of the plan: stop and ask the controller.
- **Dependencies** (D50, 22.10): `:core:customization` → `:core:agent`, `:core:safety`, `:core:commands`; `:core:conversation` → `:core:agent`; `:core:agent` depends on none of the new code; `:core:customization` and `:core:conversation` do not depend on each other; `:app` wires them.
- **Every caller moves with its signature.** A task that changes a public signature of `:core:customization`, `:core:agent` or `:core:conversation` changes every caller in the same commit, `:app`'s main, debug, test, testDebug and androidTest sources included, and its gate runs `scripts\gradle.ps1 :app:testDebugUnitTest :app:assembleDebugAndroidTest`; each task's "Owns" names the callers that it knows at HEAD, and a caller found later belongs to the task too.
- **Fixed words for everything stored or answered:** every new payload field, kind, course, fault, origin and answer key is a fixed word (`wire`, `@SerialName`), never a name in the code. One meaning has one word: "failed runs since the last successful use" is stored as `strikes` in every payload. Code holds typed values (enums, sealed types) and maps them to their wires only where they are stored or answered.
- **Reading the owner's existing rows:** every new field of an existing payload has a default that reads an older row as it was meant (no uses, not stamped), so that the owner's 8E and 8F rows on kestrel-api37 are read as they are, with no conversion and no conversion window; every new payload type has a required field that no older payload has, so that no row of one kind is ever read as another (`RowCodec`'s rule).
- **No model call without the owner's consent:** the learning loop calls a model only for a skill's draft, and only after the owner's yes to its offer (11.9's order).
- **Privacy:** `toString` of every new type prints only kinds, ids, lengths and counts. No test, hook, script or report prints an entry, a line, a skill's text, a routine's labels or phrasings, or the owner's words; hooks answer counts and fixed words only. A device test that reads the owner's real data asserts counts, hashes or fixed words only (process rules). Never print a value of `corpus\owner\a71-config.json`.
- **Approval grants no power** (D39, D40, D43): a learned entry, line or skill is the owner's text like any approved revision; nothing that this plan stores changes what Kestrel asks or allows. The learning loop never writes without the owner's answer, except the counts and Kestrel's own removal at expiry, which "Put back" undoes; a drafted skill is a pending candidate until his approval.
- **Redacted once:** every text that enters a request is redacted exactly once, where it enters the run's messages; the skill draft's request is redacted as `RoutineMaker.save`'s is.
- **The owner's state is never a test's:** device tests, hooks and scripts never change the owner's store, settings of memory, found contacts, folder or grants. Every `:app` device test runs inside `OwnerStoreGuard` (Task 10), which keeps the owner's store as stored; `OwnerFoundContactsRule` keeps his found contacts where `find_contact` runs; every other device test of this plan works on a store of its own or in an evaluation session. No device test runs "Delete history" or "Delete all customizations" on the real graph. The owner's folder stays unchosen on kestrel-api37.
- **Device steps** run only on kestrel-api37, through the scripts AGENTS.md names, after the emulator's exact check (`. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }`; with another serial when `scripts\start-emulator.ps1` printed one), with `$before = Get-OwnerDataState -Serial emulator-5554` before and `Compare-OwnerData -Serial emulator-5554 -Before $before -During '<step>'` after (both from `scripts\lib\DeviceGuard.ps1`, which `scripts\lib\Kestrel.ps1` loads), `scripts\hook.ps1 -Serial emulator-5554 -Command provider-standin` before and after (the same `profile=copilot`, `id=` and `credential=present`), `scripts\hook.ps1 -Serial emulator-5554 -Command customization-eval -Do owner-check` before and after (every hash equal, `usage=` included from Task 10 on), the accessibility settings saved with `Get-AccessibilitySettings` and put back with `Restore-AccessibilitySettings` in a `finally` that spans every device command of the step, and a cold boot (`scripts\cold-boot.ps1 -Serial emulator-5554`) before each long suite. Every build that installs there contains `f5a0281c`, `202b7c08` and `1a93d731` (AGENTS.md), which HEAD does. Nothing needs the owner's hands: the Review tab and the cards are tapped by the device tests' own Compose rules or driven by the hooks, on kestrel-api37 only. The A71 is away: its parts are known gaps of 1.2.0.
- **Tests:** test-first; every new test shown to fail (process rule 2); deterministic; no wall-clock time (the store's `clock` and the agent's `ports.clock` are injected; a device test polls its condition with a deadline); never vacuous (an absence is checked only after the same thing's presence where it must be). JVM tests need no Windows, device or network, and no time zone or locale. Each numbered behaviour of a task is one test method unless it says otherwise, so that the task's counts follow from its list.
- **Gradle** only through `scripts\gradle.ps1` (taking `H:\Code\kestrel\.superpowers\sdd\gradle.lock` when agents run in parallel) and stopped with `scripts\gradle.ps1 --stop`; `check` builds the device-test APKs. The Kotlin linter runs with `check`. Run `scripts\test-scripts.ps1` before each commit and after every change of a script.
- **Files and commits:** absolute paths under `H:\Code\kestrel-sp3` in every file call; `git -C H:\Code\kestrel status --short` is empty when a task ends. Every commit adds its files by path; deleted files go with `git rm` in the same commit; after each commit `git status --short` shows nothing of the task. Every commit message ends with the line `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`. Never push, amend or rebase. Code comments name "plan 8H" and the spec section.

## Before you start

- **The counts at the base** (measured at `04159bdd`; the controller measures them again with Gradle at the start of Task 1 and gives them in each brief):

| Source set | Name | At the base |
|---|---|---|
| `:core:agent` | G | 525 |
| `:core:conversation` | C | 425 |
| `:core:customization` | U | 329 |
| `:core:privacy` JVM | P | 130 |
| `:core:safety` | K | 172 |
| `:app` JVM (`src/test`, `src/testDebug`) | A | 1253 |
| `:tools:eval` | E | 496 |
| `:build-logic:convention` | B | 61 |
| `:core:screen` | S | 132 |
| Pester (`scripts\tests`) | T | 740 |
| `:app` device (`@Test` in `app/src/androidTest`) | AD | 634 |
| `:core:privacy` device | PD | 61 |

  Every other module (`:core:commands`, `:core:providers`, `:core:screen-model`, `:core:datatools`, `:core:perception`, `:core:voice`, `:tools:catalog-sync`, `:repositories`) is unchanged by this plan; the controller takes their numbers from the base's gate reports, and Task 13 checks them. Each task gives its counts as deltas; a difference that this plan does not explain (a migrated test keeps its count; a test of removed code goes, and the implementer names it) is a cause to stop and ask the controller.
- **No conversion window.** This plan converts nothing: the owner's 8E route-line rows and 8F signature rows are read as they are, and the first recording transaction in his context stamps the rows that have no stamp yet (Task 3). So no install is forbidden between tasks; still, device steps run only in Tasks 12 and 13, after Task 10's `OwnerStoreGuard` and `usage=` exist, so that every device run of this plan keeps and checks the owner's store.
- In PowerShell, quote a Gradle property, as in `'-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.customization.LearningStoreDeviceTest'`.

## Not in this plan

- **The live runs** (plan 8I): the learning series stays dry and on kestrel-api37 only (`runsLive = false`), as 8E made it.
- **The A71's parts** (the learning series and the device tests there) are known gaps of 1.2.0 until the A71 is back.
- **8I's notes** (6 to 9 of `plan-8hi-notes.md`, and the 8I items of the added list) stay 8I's.
- **Plan R3** writes `docs/customizations.md` and the release notes; this plan updates the README's and the guides' existing sections only.

## Changes to the design that this plan makes

Each decision has its reason; Task 13 writes them into the spec with the date and "(plan 8H)".

1. **Identities by item, resolved inside the store** (22.8.3; note 1). The run reports what it used by the pinned paths and revision ids that it already holds (`GuidanceReference`, `PinnedSkill.revision`, `PinnedRoutine.revision`) and, for memory entries, by the entry's position in its pinned revision; the store maps a revision to its item (`Revision.item`) and an entry or line to its usage row inside the recording transaction. `PinnedSkill` and `PinnedRoutine` keep their fields: an item's id is the store's, and a rename never changes it, so keying by item id needs no rename rules, and `:core:agent` gains no store ids.
2. **The units that the loop counts** (22.8.2, 22.8.3). A memory entry (of a memory file or a `facts` item) and a route line (a line under "Routes" of an app file `instructions/apps/<package>.instructions.md`) are units of their own, each with an `EntryUsage` row; an instructions file is one unit for its own text, which is its non-blank lines outside the front matter, the headings and the "Routes" section, and a file without such text has no file unit; a skill (its `SKILL.md` item), a routine (its `routine.json` item) and an instructions file's own text each have an `ItemUsage` row keyed by the item's id. Reason: a run's presence is per file for an instructions file, so per-line counts of its prose would only repeat the file's and list each line apart on the Review tab, while route lines are the only instruction lines that Kestrel writes, learns and expires, and so need their own identity; 22.8.3's sentence "each line of an instructions file" becomes "each route line, and each instructions file".
3. **Rows exist where they say something** (22.8.3). A unit's row is made when it is learned (an accepted suggestion, an approved draft, a conversion's learned line), when a count first changes, or when the owner's change pairs it with a learned row; a unit without a row is the owner's, with no uses and no failed runs. `UseRows.follow`, inside the commit, is the one place that makes an entry's row. Reason: 5,000 converted facts would otherwise make 5,000 rows on the first start with no information in them; the row's random id is the unit's stable id from its first fact on.
4. **Provenance per line, given by the commit** (22.8.3; I6, I7). `StoreWrite.commit` takes a `LineOrigin`, with no default: `LineOrigin.All(provenance)`, or `LineOrigin.ByLine(default, seeds)`, where each seed (`LineSeed(provenance, proposals, strikes, converted)`) gives one written line its provenance and its first counts; a new or changed line takes its seed's provenance, else the default. **Learned** means proposed by the loop without the owner asking: an accepted route or memory suggestion, an approved drafted skill, "Put back", and the `memory` tool's `add` and `change` when the command's words did not ask for a memory write (decision 21). **The owner's** is everything else: his editor, an approved candidate of the folder or an import, an undo, "Kestrel, remember that …", a typed "Edit…", "save that as", and the `memory` tool's writes that he asked for. The conversion passes `ByLine` with the converted notes as seeds (its added lines learned, its joined lines the owner's), and an accepted route passes its seed with the suggestion's proposals and strikes; no caller writes an entry's row after a commit. A changed line that the diff pairs with an old one keeps its id and counts, and becomes the owner's only when its new provenance is the owner's. Reason: the origin says who wrote the bytes (an accepted suggestion is `Origin.Kestrel`, as `Model.kt:51` reserved, note 5), the provenance says whose idea the text is, one commit can hold both kinds (the conversion's), and expiry and "never removed" read the provenance.
5. **The line diff pairs lines in two passes** (22.8.3, B77). First every row whose line fingerprint the new revision still holds keeps its row (a line that moved stays itself, 8E's rule); then Myers' diff of the remaining old and new lines pairs, inside each changed block, the old lines with the new ones by position, as many as both sides have. Reason: a moved line is unchanged text, and a block that the owner rewrote line by line is the common case of an edit.
6. **A run's course decides what it counts** (22.8.2). `RunCourse` is set where the run ends, not read from `EndReason`: `VERIFIED` (a `finish` whose completion check passed), `REPLAYED` (a routine's replay that finished the task), `AGENT_FAILED` (the model's `fail`, `Verdict.Unverifiable`, or stuck by the escalation, also when the owner declined to keep trying), `OUTSIDE` (everything else, among them `UNVERIFIED` by the gate, Kestrel's screen or an agent-free front at the finish, `STUCK` by `FrontCheck`'s hand-over or crash, `INVALID_CALLS`, a provider's error, test mode's block, the owner's stop, cancel or touch, a limit's pause). Reason: `UNVERIFIED` and `STUCK` each have causes inside and outside the agent's course, which only the throw site knows; invalid calls are the model's format faults, which no file's content causes, as the spec's three own-course causes are not.
7. **Present means in a request that was sent** (22.8.2: "being included alone is no use"; 22.6.2's rule of what is loaded). A file, entry or skill is present in a run once a request that holds it went to the model; an alias that Kestrel's code resolved for a data tool is present when it resolves; a routine's replay counts only the routine. `RunUse.files` holds only `GuidanceKind.INSTRUCTIONS` references; a memory file's notes and entries that entered are `EntryUse`s. Reason: a standing block of a run that only replayed a routine, or guidance that arrived in the result of a step after which the run ended, never reached the model.
8. **A route line is used where the run acted** (22.8.2). For a failed run, a route line counts only when its file was present and a step of the run acted on an element in a window of its app (`tap`, `long_press`, `type_text`, `scroll`, `swipe`, `back`, `set_slider` in that app's window); `open_app` alone does not act in the app, and a data step acts in none. Reason: the spec's example ("followed Telegram's routes well and then failed in Gmail") attributes route lines by the app in which the run worked.
9. **A routine's own failures** (22.8.2, 11.9; I10). `RoutineReplayer` returns a typed `ReplayFailure` with its step and fault, and every failure site maps to one `ReplayFault` in one place: `ReplayFault.of(outcome)` is an exhaustive `when` over the step's `Outcome`, so that a new `Outcome` does not compile until it is classified. The routine's own (counted): the screen before a step not the recorded one (`SCREEN_BEFORE`), its element or its slot's element not on the screen (`NO_ELEMENT`), its arguments not fitting the screen, or the call's own form refused (`Refused` without a rule) (`ARGUMENTS`), `Outcome.Failed` and `Outcome.CheckFailed` (`STEP_FAILED`), the screen after a step not the recorded one (`SCREEN_AFTER`), no app in front for a title slot (`NO_APP`), and the screen's title not the asked one (`TITLE`). Not counted, where the step has an outcome: a pause (`PAUSED`), a safety rule's refusal (`Refused` with a rule, `REFUSED`) and a permission that Android refused (`PERMISSION`). Some ends of a replay have no step outcome at HEAD: test mode's block (`TaskRun.blocked` throws `Ended(TEST_MODE)`), a declined confirmation (`Ended(DECLINED)`), and a cancellation by a touch or a stop. Every `Ended` and every cancellation thrown while a replay runs gives `RoutineUse(outcome = NotCounted)` on `Agent.end`'s path, so `ReplayFault` has no value for them (review 2, m2). Two counted failures in a row, with no successful replay between (a replay that was not counted changes nothing), turn the routine off; the off state lives in its `ItemUsage` row, never in `routine.json` (note 4: `RoutineFormat` is strict at `format: 1`). An owner's new revision of an off routine (his editor, an approved candidate) turns it on again, because he changed the steps that failed.
10. **A verified task is a `VERIFIED` run** (22.8.2's 20 tasks). The store counts them in one fixed row (`verified-tasks`); a routine's replay has no completion check and is no verified task. Every usage row keeps a stamp (`since`): the time and the count of verified tasks at its last successful use, or at its creation. A row without a stamp (8E's and 8F's rows on kestrel-api37) is stamped by the first recording transaction of its context, all at once; expiry never reads an unstamped row. Reason: a row's age must start somewhere that the owner's past data does not fake, and stamping when Kestrel next works gives every old row a full period.
11. **The skill's last successful use is its `SKILL.md`'s** (22.6.2, 22.8.2; note 2). A skill is successfully used when its `SKILL.md` or a file that it links to was loaded, or it was started with `/`, in a `VERIFIED` run; a successful replay of the folder's routine counts the routine only, as 22.8.1 says of a replay.
12. **The index keeps its order by name; use decides only the demotions** (22.6.2; note 3). Within its 1,000 tokens the index is exactly 8F's. Past them, the entries that show their names only, and then those that the "N more" line counts, are the least recently used (by last successful use; never used last, among them by name); every line that is shown, in full or by name only, keeps its place in the order by name, so that full and name-only lines are interleaved; the same `INDEX_HEADER` and the same "N more; use skill with a query to find them." line close it. Reason: 22.6.2 sorts by name "so that the block stays stable for the caches"; ordering the whole index by use would change the standing block after every verified run that used a skill, also when everything fits.
13. **A memory suggestion asks its whole line** (22.8.1, 22.5.5, plan 8E's literal rule). Its spoken question and its card are the memory question of 22.5.5, "Remember this: '<the written line>'?", because the owner's yes authorizes exactly the line that Accept writes; 22.8.1's example question changes to that form. Its line goes into `memory/owner.md` (the `memory` tool's default file).
14. **The owner's words of a command** (22.8.1, 12.3). `TaskRequest.commandWords` are the owner's words of this command: its request and every answer and steering message that he gave in any round of its goal, never the conversation's earlier commands. A memory proposal is kept only when each of its words (folded as `TypedSource` folds them) is among them, or among the words of a contact name that `find_contact` returned for a query whose words are all his. An alias's separator and its value's leading `contact` (the alias form that `TaskMemory.alias` reads), and a fact's ` = `, are the entry's form, not words. A proposal is also dropped when the memory already defines its key, holds the same note, the owner rejected the line, or `MemoryWrites.check` refuses it as an `add` to `owner`.
15. **The skill: an offer in fixed words, a draft after the yes, approval of the draft** (22.8.1, 22.6.4, 11.9; I1 to I4; note 5). After a verified run whose signature's count (`RoutineWrites.countSignature` in the pin's context, unchanged) is at least `OFFER_AT` (2), `TaskRun.finish` asks `learning.offerSkill(signature, recording, conversation)`, which in `FULL` stores an **offer**: the signature, the recording, the conversation's id and the time, in the ledger of waiting suggestions, and never for a signature that has an offer waiting, a draft pending, was rejected, or became a skill already (M15: so a signature that passed 2 while the switch was off is offered at its next verified run). The offer's question and card are fixed words with no model text: "Should I save this as a skill?" with "Draft it" and "Reject"; there is no Edit, because there is no text yet. Only after the owner's yes (by voice, the card, or the Review tab) does one call of the versatile model draft the skill (`RoutineMaker.draft`, the tool `draft_skill`: the routine's slots, uses and phrasings as `make_routine` has them, and the skill's `name`, `description` and `instructions`); Kestrel checks the reply against **every** approved routine (a name equal to one by `Normalizer` or a phrasing that overlaps one refuses the draft, I4) and stages it as two **pending candidates** of the origin `Origin.Drafted(name)` (wire `drafted`), one group like an import's, at the first free slug: `skills/<slug>/routine.json` and `skills/<slug>/SKILL.md`, which Kestrel's code builds. A slug is free when no active item, no pending candidate, no document that the folder's records name (`ItemFolder`) and no ignored path of `new-paths` lies under `skills/<slug>/` (review 2, m7), so that a draft never meets a folder's file that was staged or ignored meanwhile. The owner reads them on the Review tab with the review's notices and approves them through the existing approval (each a compare and set; "Approve all" for the group; "Drop this draft"); an approved drafted file is private, learned and `Origin.Kestrel`'s revision, and the approval of a drafted `routine.json` refuses, with "A routine with this name or these phrasings exists now.", when an approved routine overlaps it by then. Reject of the offer, and "Drop this draft", store the signature's rejected fingerprint, because a model's draft differs each time and the offer's identity is the task's kind. By voice, the yes only starts the draft: Kestrel says "I drafted the skill '<name>'. Read it in Customizations and approve it to save it." (or "I couldn't draft the skill." when the draft fails, and the offer stays); **approving the draft needs the screen**, and no spoken answer saves it (I3). The draft's model is the versatile model of the model choice of the conversation in which the offer was made (D36: its pinned model's profile, or the owner's default profile with "Auto"), which the offer records by the conversation's id; when that conversation is gone, the owner's default profile's. Its request's `RequestMeta.taskId` is `skill-draft-<offer id>`; its call is logged in the activity log with its credits and counted in the month's spending, as a round's call is; it is no turn's step, so no turn's footer counts it, also by voice, where it runs after the turn's report (review 2, m5). Outside a round (the card, the Review tab), `:app`'s `SkillDrafting` runs it through the rounds' model port by that rule; by voice, `GoalRunner` runs it with the round's own model port, which is that model already. Reason: 11.9 asks before the model call; 22.6.4 wants the owner to read the drafted `SKILL.md` before it is used, which the review's pending candidates and their notices already do (D39); the owner spends his credits only on the skills that he wants. `RoutineMaker.offer`, `OFFER`, `NAME_QUESTION` and `TaskReport.offerRoutine` go; "save that as" keeps `save` and `make_routine` unchanged.
16. **One question by voice, in a fixed order** (22.8.1, 22.5.7). The turn's suggestions are ordered memory entries, route lines, then the skill offer, in `TaskReport.suggestions` and on the screen alike; by voice Kestrel asks the first one after its report (none when `asksAfterReport` is false, as today), and the others wait on the Review tab. Reason: the spec's example is a memory question; a skill's draft is read on the screen.
17. **The switch's reach** (22.8, D49). "Suggest memories, instructions and skills" (on by default, the owner's setting `learning-suggestions`) gates what Kestrel proposes or removes on its own: the suggestions and offers of every kind, the drafts, and expiry. The counts, "May be out of date" and the routine's turning off keep running, because they only report, and the turning off protects the owner from a replay that acts wrongly on the screen. Turning it off drops nothing that waits; waiting suggestions go after their 7 days as before, and they stay answerable: the owner's own Accept, or "Draft it" on a waiting offer, works with the switch off, because it is his explicit act and the switch stops only what Kestrel does on its own (review 2, m8). In code, a context has a `LearningScope`: `FULL` (the owner with the switch on, an evaluation session with its debug switch), `COUNTS` (the owner with the switch off) or `OFF` (an evaluation session without its switch, 22.8.3); only `FULL` has a `Learning` other than `NoLearning`, so `COUNTS` and `OFF` never offer and never draft.
18. **Removals** (22.8.2; I5, I9, M13). Expiry removes a learned memory entry or route line by Kestrel's own revision of its file without it (its file's privacy stands). A skill folder is removed only when **every** active member of it has a learned `ItemUsage` and all are due; a folder whose `SKILL.md` the owner edited, or to which he added a file, is never removed. The recording transaction only **marks** a due folder (`dueFolders` in the `removals` row); `:app`'s `LearningUpkeep` removes it after the command's end, outside the run, by the store's one deletion primitive inside the folder's sync lock, as the Skills tab's "Delete" does, and writes the removal record in the deletion's own transaction; a deletion that the store refuses (the folder changed) removes nothing, records nothing and unmarks the folder. Each removal keeps a record in the `removals` row (the line, or the folder's files with their paths, bytes and privacy, and the documents that the deletion recorded as ignored) for 30 days, at most 100 records (the oldest go first), which the Review tab lists with "Put back"; with a folder chosen, a skill's record also says "Delete skills/<name>/ in your file manager to remove the plain copies." (22.3.8). "Put back" writes a line again as Kestrel's revision, learned, with a fresh stamp, into its file or a new private file at its path; a skill comes back as new private items at its paths while no active item is under its folder (else "A skill of that name exists now.", and the record stays), and the ignored versions that the deletion recorded stay, so that the folder's old copies are not staged again. A record also goes when the owner deletes its item's path or puts it back. Reason: the spec names no lifetime for a removal's listing; 30 days keep it within reach of a month's use, and the record must not hold the owner's text forever after Kestrel removed it; folder I/O never runs inside the run's end (decision 23).
19. **The owner's store around every device test** (AGENTS.md; process rules; I11). From this plan on, a run in the owner's context records use into his store, and 8E's route proposals and 8F's signature counts already reach it from device tests that run goal rounds through the real graph. `OwnerStoreGuard` keeps every row of the owner's four customization tables, as stored, around **every** `:app` device test: `:app`'s instrumentation uses a runner builder (`OwnerStoreRunnerBuilder`, the runner's `runnerBuilder` argument) that runs each test class with the guard as its outermost rule, so no class can leave it out. The guard reads and writes through the process's one `KestrelDatabase` instance (`KestrelDatabase.kt:74`), so that Room's invalidation reaches the graph's flows, and builds no `AppGraph` of its own (review 2, m3). Before a test it writes the rows (still encrypted) to a snapshot file in Kestrel's no-backup storage, with the id of the run that `scripts\connected-test.ps1` passed as the instrumentation argument `kestrelRunId`, and fails the test before its body when they cannot be read or written; after the test, once the graph has no running goal round (30 s deadline; a round still running is stopped as the owner's stop does, and the test fails), it puts them back in one Room transaction, reads them again, and deletes the file only after that check. **A snapshot that a dead process left is restored only by the same invocation of `scripts\connected-test.ps1`, right after Gradle's run** (`customization-eval do=owner-store-restore --es run <id>`), because nothing can have written the owner's store between that test process's death and that call. Anywhere else a leftover is never restored automatically: the runner builder fails the run before any test with "A test run left the owner's store snapshot of run <id>; check it, then run scripts\connected-test.ps1 -RestoreOwnerStore <id>."; `connected-test.ps1` stops before Gradle's run with the same message; and the hook answers `restored=stale` for another run's id and changes nothing. The controller's explicit `-RestoreOwnerStore <id>` runs the same restore with that id. Checks read the snapshot's state with the read-only `customization-eval do=owner-store-state` (`snapshot=none`, or `snapshot=present run=<id>`). Reason: a device test must not change the owner's memory, skills or routines (expiry, a routine turned off and every count are such changes), restoring the rows as stored is the one strict restore that covers revisions as well as counts, the app's process is the instrumentation's, so only a file survives its death, and a snapshot restored after other writes (a poison series' canaries, a sitting in the emulator's window, a conversion) would overwrite the owner's newer data (review 2, N2).
20. **One source check of the device tests' sources** (the 8H item of the added list; M10). A JVM test fails when a source of any `androidTest` source set (`:app`, `:core:privacy`) or of `:devicetest` calls `getUiAutomation` outside comments and outside `DeviceAutomation` (gate-8f-94's concern). The owner's store needs no source check: decision 19's runner builder applies its guard to every class.
21. **Who asked for a memory write is the run's allowance** (22.5.5, 22.8, 12.3; I6; review 2, N1). The run's record of what the owner's command asks for is its `TaskSafety.allowance`, which `TaskAllowance.from` reads from verbs in a command position (the start, or after "and", "then", "please", "also", "kestrel"), never from nouns or screen text; it is seeded from the request (`OwnerWords.seeded`), joined by steering (`OwnerWords.steered`) and never by an answer to the model's question. A new category `Category.REMEMBERING("remembering")` joins it: no tool's action maps to it, it is not in `TaskAllowance.CARRIES` (so it never carries to a later command), and `allows()` reads it through its `else` branch; `describe()` is unchanged. `TaskAllowance.from` grants it when a word in a command position is: `remember`, `memorize`, `zapamti`, `upamti`, `zapamtite` or `upamtite`, **not** followed by `to`, `when`, `how`, `what`, `where`, `who`, `if` or `whether` (the reminder "remember to …" and the question forms; Serbian `da` is allowed, because "zapamti da je …" means "remember that …"); `note` followed by `that` or `down`; `keep` followed by `in mind`; `forget` followed by an object that is not one of `it`, `that`, `this`, `everything` or `about it` (the no-key forms of `Requests.kt`'s `NO_KEYS`), so that "forget my old address, it's X now" asks for a `change`. Words are folded by `Normalizer`, as for every other verb, so voice and typed commands read alike and Serbian in Cyrillic reads as in Latin. The languages are those that `TaskAllowance` handles at HEAD: English and Serbian (its `ANY_OBJECT` and `NAMED` verbs are English and Serbian, Latin, with Cyrillic through `Normalizer`'s transliteration); no other language is added. `MemorySteps` sets the `memory` tool's `MemorySource` to `OWNER_ASKED` exactly when `run.safety.allowance.allows(Category.REMEMBERING)` at that step, else `MODEL_PROPOSED`; the model cannot set it; the writer commits `OWNER_ASKED` as the owner's provenance and `MODEL_PROPOSED` as learned. `Requests.kt`'s grammar for "Kestrel, remember that … is …" stays as it is (an instant request, always the owner's). Reason: one reading of what the owner's command asks for, by the rule that already decides sends, calls and deletes; a verb inside a message, a reminder, a question, a negation or an answer that the model elicited never counts, while "keep in mind" and "note that" do.
22. **One ledger of waiting suggestions** (22.8.1, 22.5.7; I12). `WaitingSuggestions` owns, for the three kinds, the ids, the creation time and the 7 days (`LIFETIME_MILLIS`), the shared `rejected-suggestions` set of SHA-256 fingerprints, whose hash input starts with its kind (`memory\n<line>`, `skill\n<signature>`, and 8E's route input `<package>\n<key>` unchanged; an Android package always holds a dot, so it never equals `memory` or `skill`, and no two kinds' inputs can be equal; a hash is never read back, review 2, m1), the lookup of `answer(id)` and `edit(id)` across the kinds' rows, and the order (oldest first). Each kind supplies only its rules (`SuggestionKindRules`: `propose`, `accept`, `edit`, `fingerprint`), and its own row (`suggestions` for routes as 8E stored them, `memory-suggestions`, `skill-offers`). Reason: four concerns written once.
23. **The run's end stays bounded** (I9). `UseRecorder.record` runs in `Agent.end` (the course is known only there), in one store transaction with no folder I/O, within a 5 s bound: the recording runs in a child coroutine of a scope that `Agent` owns, and `Agent.end` awaits it with `withTimeoutOrNull`, so that the report goes on even when a blocked SQLite call keeps its thread (a timeout cancels only at a suspension point; review 2, m4); a recording that fails or passes the bound is logged by its class and changes neither the report nor the end. Folder work (an expired skill's removal) runs after the command's end (decision 18).
24. **One reading of a memory item's entries** (I13). `EntryUse.index` is the position in `MemoryFile.entries`; `ItemLines.of` reads a memory or `facts` item through `MemoryFiles`' one reading, in the same order; a memory entry's line fingerprint is its canonical `EntryText.line`, so that a formatting edit (`->` to `→`, a JSON string form) keeps its identity.
25. **The owner edits a routine in Kestrel's editor** (M6; 22.8.2's Edit of a stopped routine). `routine.json` is a text item that the editor opens like any other (`openItem`); a save that `RoutineFormat` refuses makes the routine "Not used" with its check, as 8F shows it; such a revision is the owner's (decision 9 turns an off routine on).

## File structure

| Module | New files | Changed files |
|---|---|---|
| `:core:agent` | `guidance/Uses.kt` (`RunUse`, `RunCourse`, `EntryUse`, `RoutineUse`, `ReplayOutcome`, `UseRecorder`, `NoUses`), `memory/ReplayFailure.kt`, `memory/MemoryProposals.kt`, `memory/SkillDraft.kt` | `guidance/GuidancePort.kt`, `guidance/Learning.kt`, `guidance/Skills.kt`, `guidance/Memory.kt` (`MemoryChange`'s source), `guidance/MemoryTexts.kt`, `TaskReport.kt`, `TaskRequest.kt`, `StepNote.kt` (`CallRule`), `Agent.kt`, `loop/TaskRun.kt`, `loop/RunGuidance.kt`, `loop/SkillSteps.kt`, `loop/MemorySteps.kt`, `loop/DataSteps.kt`, `loop/ScreenSteps.kt`, `loop/FrontCheck.kt`, `memory/TaskMemory.kt`, `memory/RoutineReplayer.kt`, `memory/RoutineMaker.kt`, `tools/Tools.kt`, `tools/ToolArguments.kt`, `tools/AgentCall.kt`, `testFixtures/…/Fakes.kt` |
| `:core:customization` | `store/UseRows.kt`, `store/ItemLines.kt`, `store/LineOrigin.kt`, `learning/UseLedger.kt`, `learning/LearningScope.kt`, `learning/LearningOperations.kt`, `learning/Expiry.kt`, `learning/Removals.kt`, `learning/WaitingSuggestions.kt`, `learning/MemorySuggestions.kt`, `learning/SkillOffers.kt`, `routes/RouteSuggestions.kt` | `store/EntryUsage.kt`, `store/RowCodec.kt`, `store/CustomizationRows.kt` (`UsageIds`), `store/Model.kt` (`Origin.Drafted`), `store/StoreViews.kt` (`ChangeResult.Overlaps`), `store/StoreWrite.kt`, `store/CustomizationStore.kt`, `store/Deletion.kt`, `review/LineDiff.kt`, `memory/MemoryWriter.kt`, `memory/FactsPublisher.kt`, `conversion/MemoryConversion.kt`, `conversion/ConversionState.kt`, `skills/SkillOperations.kt`, `routes/SuggestionDesk.kt`, `guidance/StoreGuidance.kt` |
| `:core:safety` | – | `Proposal.kt` (`Category.REMEMBERING`), `TaskAllowance.kt` |
| `:core:conversation` | – | `goal/GoalRunner.kt`, `goal/GoalRequests.kt`, `ConversationTexts.kt` |
| `:app` | `customization/LearningUpkeep.kt`, `customization/SkillDrafting.kt`, `customization/screen/LearningPart.kt`, `customization/screen/LearningViews.kt`; androidTest `OwnerStoreGuard.kt`, `OwnerStoreRunnerBuilder.kt`, `OwnerStoreGuardTest.kt`, `customization/LearningStoreDeviceTest.kt`; debug `OwnerStoreSnapshots.kt` (with the hooks `owner-store-restore` and `owner-store-state`); test `DeviceTestSourcesTest.kt` | `build.gradle.kts` (the runner builder), `AppGraph.kt` (`SettingKeys.LEARNING_SUGGESTIONS`), `customization/RoundCustomizations.kt`, `customization/screen/CustomizationsModel.kt`, `CustomizationsViews.kt`, `CustomizationTexts.kt`, `SuggestionViews.kt`, `conversation/screen/SuggestionReads.kt`, debug `CustomizationHooks.kt`, `CustomizationHookAnswers.kt`, `EvaluationSessions.kt`, `OwnerCanaries.kt`, `AgentScripts.kt`, `AgentTaskHooks.kt`; the tests that call the changed signatures |
| `:build-logic` | – | `DeviceTests.kt` (a module's own runner arguments beside `listener`) |
| `:tools:eval`, `eval/` | `eval/customizations/learning/…`, `eval/customizations/learning-routine/…`, dry scripts `memory-suggestion.json`, `skill-offer.json`, `skill-draft.json`, `routine-stopped.json`, `multi-app.json` | `task/LearningTasks.kt`, `command/LearningCommand.kt`, `hook/Hooks.kt`, `run/EvaluationSession.kt` |
| Scripts and docs | – | `scripts\hook.ps1`, `scripts\connected-test.ps1`, `scripts\tests\Hook.Tests.ps1`, `scripts\tests\ConnectedTest.Tests.ps1`, `docs/testing.md`, `docs/evaluation.md`, `README.md`, AGENTS.md (the `learning` series' sentence), the spec |

---

### Task 1: The usage rows: stamps, item usage, the verified count and the units' lines

**Spec:** 22.3.2 (`customization_usage`), 22.8.2, 22.8.3; Changes to the design 2, 3, 10 and 24.

**Interfaces** (`:core:customization`, `store`):
- `@Serializable class UseStamp(val time: Long, val tasks: Long)`: the wall time and the count of verified tasks at a unit's last successful use, or at its creation or first stamp.
- `EntryUsage` gains `val uses: Int = 0` and `val since: UseStamp? = null`; its first five fields keep no default, and `failedRuns` keeps its wire `strikes`.
- `@Serializable class ItemUsage(val of: String, val provenance: Provenance, val uses: Int = 0, val since: UseStamp? = null, @SerialName("strikes") val failedRuns: Int = 0, val replays: Replays? = null)`; `@Serializable class Replays(val failedInRow: Int, val off: RoutineOff? = null)`; `@Serializable class RoutineOff(val step: Int, val at: Long)`.
- `UsageIds.VERIFIED_TASKS = "verified-tasks"` with the payload `VerifiedTasks(val verified: Long)`; `UsageIds.REMOVALS = "removals"`, `MEMORY_SUGGESTIONS = "memory-suggestions"`, `SKILL_OFFERS = "skill-offers"` (their payloads are Tasks 5, 7 and 8's).
- `object UseRows` (replacing `EntryRows`, whose callers move to it): `entries(tables): Map<String, EntryUsage>`, `items(tables): Map<String, ItemUsage>`, `putEntry`, `putItem`, `itemRow(tables, item): Pair<String, ItemUsage>?`, `lineFingerprint(line)`, `dropItem(tables, item)` (both kinds), `verified(tables): Long`, `countVerified(tables): Long`.
- `object ItemLines { fun of(path: String, bytes: ByteArray): ItemLines.Lines }` with `class Lines(val entries: List<String>, val routes: List<String>, val own: Boolean)`: a memory file's and a `facts` item's entries as `MemoryFiles` reads them, in `MemoryFile.entries`' order, each as its canonical `EntryText.line` (decision 24); an app file's route lines (the lines under "Routes", as `RouteLines` reads them); and whether an instructions file has text of its own (decision 2).
- **Wire shapes** (JSON as `RowCodec` writes it):
  - `EntryUsage`: `{"item":…,"line":…,"provenance":"learned|owner","proposals":n,"strikes":n,"converted":[…],"uses":n,"since":{"time":ms,"tasks":n}|null}`.
  - `ItemUsage`: `{"of":…,"provenance":…,"uses":n,"since":…,"strikes":n,"replays":{"failedInRow":n,"off":{"step":n,"at":ms}|null}|null}`.
  - `VerifiedTasks`: `{"verified":n}`.

**Decisions:**
- Changes to the design 2, 3, 10 and 24.
- `strikes` means "failed runs since the last successful use" (22.8.2) in both payloads, as 8E's conversion made it for a converted note.
- `VerifiedTasks`' field is `verified`, not `count`, so that it is never read as `ImportCount`.

**Behaviours to test:**
1. An `EntryUsage` payload exactly as plan 8E wrote it (no `uses`, no `since`) reads with `uses` 0, `since` null and every other field as stored.
2. An `EntryUsage` with uses and a stamp writes the wire shape above and reads back equal.
3. An `ItemUsage` with `replays` and `off` writes its wire shape (`strikes` for its failed runs) and reads back equal; one without them reads `replays` null.
4. No payload decodes as another: an `ItemUsage` is no `EntryUsage`, an `EntryUsage` no `ItemUsage`, and neither is read from an `IgnoredVersions`, `Signatures`, `Suggestions`, `RouteProposals`, `ImportCount` or `VerifiedTasks` row, nor any of those from them.
5. `UseRows.verified` is 0 without the row; `countVerified` adds one and returns the new count.
6. `ItemLines.of` for a memory file: its entries in `MemoryFile.entries`' order, each as `EntryText.line`; an entry written with `->` and one with a JSON-string key give the canonical line.
7. `ItemLines.of` for a `facts` item: each fact's and alias's canonical line, in order.
8. `ItemLines.of` for an app file: its "Routes" lines as `routes`, `own` true with a sentence outside "Routes" and false when the file holds only its front matter, a heading and "Routes".
9. `UseRows.dropItem` drops the item's entry rows and its item row, and no other item's.
10. `toString` of `UseStamp`, `ItemUsage`, `Replays` and `RoutineOff` prints counts and kinds only (one test).
11. A memory file with a heading and a paragraph between its entries: `ItemLines.of(...).entries[1]` is the canonical line of `MemoryFile.entries[1]`.

**Owns:** `store/EntryUsage.kt`, new `store/UseRows.kt` (`EntryRows` goes; its callers move to `UseRows` unchanged in behaviour: `StoreWrite.kt`, `CustomizationStore.kt`, `conversion/ConversionState.kt`, `conversion/MemoryConversion.kt`, `routes/SuggestionDesk.kt`, and any `:app` caller), new `store/ItemLines.kt`, `store/RowCodec.kt`, `store/CustomizationRows.kt`; their tests in `core/customization/src/test/kotlin/dev/kestrel/customization/store/`.

**Gate:** `scripts\gradle.ps1 :core:customization:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `scripts\gradle.ps1 --stop`. Counts: U +11 (340). Commit:
```
feat(customization): the usage rows' stamps, item usage and the verified count (plan 8H, Task 1)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 2: Stable identities through revisions, provenance per line, and who asked for a memory write

**Spec:** 22.3.1 (each entry's stable id), 22.3.4 (Myers' diff), 22.5.5 (the `memory` tool), 22.8.3, section 11.1 (Kestrel's own "remember" and "forget"), 12.3 (the allowance; verbs in a command position); B77; Changes to the design 3, 4, 5, 14 (the command's words) and 21.

**Interfaces:**
- `:core:customization`: `sealed interface LineOrigin { data class All(val provenance: Provenance); data class ByLine(val default: Provenance, val seeds: Map<String, LineSeed>) }` and `class LineSeed(val provenance: Provenance, val proposals: Int = 0, val strikes: Int = 0, val converted: List<ConvertedNote> = emptyList())`, keyed by the line in the one form that `ItemLines` fingerprints (the canonical `EntryText.line` of a memory entry, the route line of an app file; review 2, m6), so that a seed always meets its line; `StoreWrite.commit(item, path, bytes, origin, privacy, lines: LineOrigin, fingerprint = …)`, with no default for `lines`; `CustomizationStore.commitKestrel(edit, privacy, lines)` and `KestrelWrites.commit(edit, privacy, lines)` take it too; `save(edit, privacy)` (the owner's editor) commits `All(OWNER)`.
- `LineDiff.pairs(old: List<String>, new: List<String>): Map<Int, Int>`: the old index of each line that a changed block pairs with a new one, by position (decision 5's second pass).
- `UseRows.follow(tables, item, before: ItemLines.Lines?, after: ItemLines.Lines, lines: LineOrigin, now: UseStamp)`: the one step that `StoreWrite.approve` runs in place of 8E's `carry`, and the only place that makes an entry's row.
- `:core:safety`: `Category.REMEMBERING("remembering")` in `Proposal.kt`'s `Category`; `TaskAllowance.from` grants it by decision 21's rule; `TaskAllowance.CARRIES` unchanged.(val wire: String) { OWNER_ASKED("owner-asked"), MODEL_PROPOSED("model-proposed") }`; `MemoryChange.Add(entry, file, source)` and `MemoryChange.Change(entry, replacement, source)` with `source` required.
- `:core:conversation`: `GoalRequests` builds `commandWords` from the command's record (its request, and the owner's answers and steering in every round of its goal).

**Decisions:**
- Changes to the design 3, 4, 5 and 21.
- Each caller's `LineOrigin`: `approveIn` (a folder's or an import's candidate) `All(OWNER)`; `save` `All(OWNER)`; `undo` `All(OWNER)`; `published` (bytes unchanged) `All(OWNER)`; `FactsPublisher` `All(OWNER)` (entries that move from a `facts` item into files are the owner's); `MemoryConversion` `ByLine(OWNER, …)` with each added line's `LineSeed(LEARNED, proposals, strikes, converted)` and each joined line's `LineSeed(OWNER, …)` (its `keep` goes: the seeds carry what it wrote); `SkillOperations.saveRoutine` ("save that as") `All(OWNER)`; `SuggestionDesk`'s accepted route `ByLine(OWNER, line → LineSeed(LEARNED, proposals, strikes))` (its own row's `put` after the commit goes); `MemoryWriter.apply` by the change: `Remember`, `Edited`, `Deleted` and `Remove` `All(OWNER)`, `Add` and `Change` `All(OWNER)` for `OWNER_ASKED` and `ByLine(OWNER, the new line → LineSeed(LEARNED))` for `MODEL_PROPOSED`; `OwnerCanaries` (debug) `All(OWNER)`, so that a canary makes no row.
- A new line with a learned seed or a learned default gets a new `EntryUsage` row, stamped `now`; a new line of the owner's gets none (decision 3). A changed line paired with an old row keeps its id and counts and takes the new provenance only when it is the owner's.
- An item's `ItemUsage` becomes the owner's when a commit with `All(OWNER)` makes a new revision of it, and keeps its provenance under a learned commit.
- A row whose line no later revision holds is deleted, as 8E's `carry` did; an item's deletion drops its rows of both kinds (`UseRows.dropItem`, from every deletion path, the single item's and the skill folder's).
- `MemorySteps` sets the `source` of `add` and `change` to `OWNER_ASKED` exactly when `run.safety.allowance.allows(Category.REMEMBERING)` at that step, else `MODEL_PROPOSED`, never from the model's arguments. The allowance is the run's own record: seeded from the request, joined by steering (`OwnerWords.steered`), never by an answer to `ask_user`, and never carried from an earlier command.

**Behaviours to test:**
1. An owner's edit that adds lines above an entry keeps the entry's row: its id, counts and provenance.
2. An owner's edit of a learned entry, which the diff pairs with its old line, keeps the row's id and counts and makes it the owner's.
3. A learned commit (`ByLine` with a learned seed) that changes a learned entry keeps it learned; one that changes the owner's entry keeps it the owner's.
4. A line that moves to another place with its text unchanged keeps its row (the first pass).
5. A changed block of two old lines and three new ones pairs the first two by position; the third new line has no row after an `All(OWNER)` commit, and a new learned row after a learned one.
6. A removed line's row is deleted.
7. `LineDiff.pairs` for an insert, a delete, a change of equal size and a change of unequal size.
8. `MemoryWriter.apply`'s provenance: `Remember` and `Edited` the owner's; `Add` and `Change` with `OWNER_ASKED` the owner's, with `MODEL_PROPOSED` learned (one test over the six).
9. The owner's new revision of a learned `SKILL.md` makes its `ItemUsage` the owner's; a Kestrel revision with a learned origin leaves it learned.
10. An undo that brings back an earlier line pairs it like any approval, as the owner's.
11. Deleting an item, and deleting a skill folder, leave no row of its entries or items.
12. The routes' conversion commits one app file in which its added lines are learned with their converted notes and its joined lines keep the owner's provenance, each line with one row.
13. An accepted route's row keeps the suggestion's proposals and strikes, and the line has exactly one row.
14. (K) `TaskAllowanceTest`: a table of phrases, one assertion each, for `REMEMBERING`. Granted: "remember that the gate code is blue", "Kestrel, remember Ana's number", "open Viber and remember that Ana is my sister", "keep in mind I prefer Waze", "note that I take Waze", "forget my old address, it's Main Street 5 now", "zapamti da je kapija plava", and in Cyrillic "запамти да је капија плава". Not granted: "remember to call mom", "send Ana on Viber: remember the milk", "tell Ana to remember the keys", "I can't remember Ana's number", "do you remember what I said", "don't remember that", "forget it", "remember when we met"; and `TaskAllowance.carried` never carries it.
15. (G) `MemorySteps`: an `add` in a run whose request granted `REMEMBERING` is `OWNER_ASKED`; in a run without it, `MODEL_PROPOSED`; after the owner's steering "and remember that …" it is `OWNER_ASKED` from that step on; after an `ask_user` answer "yes, remember it" it stays `MODEL_PROPOSED`; the model's arguments cannot set it.
16. (C) `GoalRequests` gives a later round of a goal the request, answers and steering of every earlier round as `commandWords`, and none of an earlier command.

**Owns:** new `store/LineOrigin.kt`, `store/StoreWrite.kt`, `store/UseRows.kt`, `store/CustomizationStore.kt`, `store/Deletion.kt`, `review/LineDiff.kt`, `memory/MemoryWriter.kt`, `memory/FactsPublisher.kt`, `conversion/MemoryConversion.kt` (the seeds; `keep` goes), `skills/SkillOperations.kt`, `routes/SuggestionDesk.kt` (the seed; the row's `put` goes); `:core:safety`'s `core/safety/src/main/kotlin/dev/kestrel/safety/Proposal.kt`, `TaskAllowance.kt` and `core/safety/src/test/.../TaskAllowanceTest.kt`; `:core:agent`'s `TaskRequest.kt`, `guidance/Memory.kt`, `loop/MemorySteps.kt`, `testFixtures/…/Fakes.kt`; `:core:conversation`'s `goal/GoalRequests.kt`; every exhaustive `when` over `Category` in any module; `:app`'s callers of `commitKestrel`/`KestrelWrites.commit` (`app/src/debug/.../OwnerCanaries.kt`, `app/src/androidTest/.../CustomizationsScreenTest.kt`, `app/src/test/.../SkillsPartTest.kt`, `WriteToFolderTest.kt`, `app/src/testDebug/.../CustomizationHookAnswersTest.kt`) and of `MemoryChange.Add`/`Change` (`app/src/debug/.../AgentTaskHooks.kt`, `EvaluationSessionsTest.kt`); their tests.

**Gate:** `scripts\gradle.ps1 :core:safety:test :core:agent:test :core:conversation:test :core:customization:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `--stop`. Counts: U +13 (353), K +1 (173), G +1 (526), C +1 (426). Commit:
```
feat(customization): stable identities through revisions, provenance per line, and who asked for a memory write (plan 8H, Task 2)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 3: Recording a run's use in the store; "May be out of date", Keep, and the routine turned off and on

**Spec:** 22.8.2 (all but expiry), 22.8.3 (the loop off in the Evaluation context), 22.3.7 (what the Review tab lists), 22.6.4 (the matcher reads the usable routines), 22.10; D47, D49; Changes to the design 1, 6, 9, 10, 11, 17, 23 and 24; notes 1, 2 and 4.

**Interfaces:**
- `:core:agent`, new `guidance/Uses.kt`:
  - `enum class RunCourse(val wire: String) { VERIFIED("verified"), REPLAYED("replayed"), AGENT_FAILED("agent-failed"), OUTSIDE("outside") }`
  - `class EntryUse(val path: String, val revision: String, val index: Int)`: the entry at position `index` of `MemoryFile.entries` of the pinned memory item `path` at `revision` (decision 24).
  - `sealed interface ReplayOutcome { data object Replayed; data class FailedAtOwnStep(val step: Int); data object NotCounted }`
  - `class RoutineUse(val path: String, val revision: String, val outcome: ReplayOutcome)`
  - `class RunUse(val course: RunCourse, val files: List<GuidanceReference>, val entries: List<EntryUse>, val skills: List<GuidanceReference>, val actedApps: Set<String>, val routine: RoutineUse?)`: `files` are instructions files only (`GuidanceKind.INSTRUCTIONS`), `skills` the `SKILL.md`s by their pinned path and revision.
  - `interface UseRecorder { suspend fun record(use: RunUse) }`, `object NoUses : UseRecorder`.
  - `GuidancePort` gains `val uses: UseRecorder` (`NoGuidance.uses = NoUses`).
- `:core:customization`, new package `learning`:
  - `enum class LearningScope { OFF, COUNTS, FULL }` (decision 17).
  - `class UseLedger(store: CustomizationStore) : UseRecorder`: one store transaction per `record`, with no folder I/O.
  - `class LearningOperations(store)`: `suspend fun view(): LearningView`, `suspend fun keep(unit: String): Boolean` (a usage row's id), `suspend fun turnOn(item: String): Boolean`.
  - `class LearningView(val outOfDate: List<OutOfDate>, val stopped: List<StoppedRoutine>)` (Task 5 adds `removals`); `class OutOfDate(val unit: String, val kind: UnitKind, val item: String, val path: String, val text: String, val failedRuns: Int)`; `enum class UnitKind(val wire: String) { ENTRY("entry"), ROUTE_LINE("route-line"), FILE("file"), SKILL("skill") }`; `class StoppedRoutine(val item: String, val path: String, val name: String, val step: Int)`.
  - `StoreGuidance(store, pin, scope: LearningScope)` replaces `learns: Boolean`: `uses` is `UseLedger` unless `OFF`; `learning` is `SuggestionDesk` only for `FULL`; `routines()` leaves out a routine that is off now.
- `:app`: `CustomizationSpace.scope: LearningScope` replaces `learns` (the owner's `FULL` until Task 9 adds the switch; a session's `FULL` with its debug switch, else `OFF`), and `RoundCustomizations.goal` passes it to `StoreGuidance`.

**Decisions:**
- Changes to the design 1, 6, 9, 10, 11, 17, 23 and 24.
- `record` in one transaction: it stamps every unstamped row of the store first (decision 10); then by course:
  - `VERIFIED`: the verified count grows by one; each present unit (every entry of `entries`; each route line and the own-text unit of each file of `files`; each skill of `skills`) gets `uses + 1`, `since` = now with the new count, and `strikes` 0.
  - `AGENT_FAILED`: each present entry, each file unit and each skill gets `strikes + 1`; a route line only when its file is in `files` and its app is in `actedApps` (decision 8); the count does not grow.
  - `REPLAYED` and `OUTSIDE`: no unit of `files`, `entries` or `skills` changes, and the count does not grow.
  - The routine, whatever the course: `Replayed` gives the routine `uses + 1`, `since` now and `failedInRow` 0; `FailedAtOwnStep(step)` gives `failedInRow + 1` and, at 2, `off = RoutineOff(step, now)`; `NotCounted` changes nothing.
- An entry is found by its pinned revision's `MemoryFile.entries[index]`, its canonical line's fingerprint and its item; a present unit without a row gets one, the owner's, only when its counts change; an entry or line whose text the item's approved revision no longer holds is left out; a revision that the store no longer has, or whose item is deleted, is left out.
- "May be out of date" lists the units with `strikes >= 3` (`MAY_BE_OUT_OF_DATE_AT = 3`), in the store's order of their items and then their lines' order; a routine is never listed there (it has its own rule). Keep sets the unit's `strikes` to 0. Turn on again clears `failedInRow` and `off`. A commit with `All(OWNER)` of a new revision of a routine that is off clears them too (decision 9), in `UseRows.follow`.
- `routines()` of a pin reads the off state now, not at the pin: turning off protects every later round of the command.

**Behaviours to test:**
1. A `VERIFIED` record: the verified count is 1; a present entry, a route line, a file unit and a skill each have `uses` 1, `since` (now, 1) and `strikes` 0, also one that had strikes.
2. An `AGENT_FAILED` record: present entries, file units and skills get one strike; the route lines of a present file whose app is in `actedApps` get one, those of a present file whose app is not get none; the count stays.
3. An `OUTSIDE` record changes no unit and no count, and a `REPLAYED` record changes only the routine.
4. Two `FailedAtOwnStep` records in a row turn the routine off with the second's step; `FailedAtOwnStep`, `Replayed`, `FailedAtOwnStep` does not; `FailedAtOwnStep`, `NotCounted`, `FailedAtOwnStep` does.
5. An entry without a row gets a row of the owner's only when its counts change; an entry whose line left the item's approved revision since the pin gets none.
6. A record whose revision the store no longer has, or whose item was deleted, changes nothing of it and still counts the rest.
7. The first record stamps every unstamped row of the store (an 8E route line's row included) with now and the count before this record's; a later record changes no stamp of a unit that it does not use.
8. `view().outOfDate` lists a unit at three strikes with its kind, path and text, and not at two; `keep` sets it to 0, and it leaves the list.
9. `view().stopped` lists an off routine with its name and step; `turnOn` clears it; an owner's new revision of the routine clears it too.
10. `StoreGuidance.routines()` leaves out a routine that went off after the pin, and gives it again after `turnOn`.
11. `StoreGuidance` with `OFF` has `NoUses` and `NoLearning`, with `COUNTS` a `UseLedger` and `NoLearning`, with `FULL` both.
12. The multi-app run in the store (22.8.2's test, with the `RunUse` that Task 4's behaviour 12 makes): `AGENT_FAILED` with the messenger's and Settings' app files, a third app's file present without a step there, a skill and an always-on note: the messenger's and Settings' route lines, the skill and the note have one strike, the third app's lines none; nothing is removed and no routine is off; then a `VERIFIED` run that used the messenger's file and the skill sets theirs to 0 and leaves Settings' at 1.
13. A memory file with a heading and a paragraph between its entries: an `EntryUse` of index 1 records against the second entry's row, not another's.

`RoundCustomizationsTest`'s test of `learns` (`:171-179`) migrates to the scope (the owner's rounds `FULL`, a session's `OFF`, a session with its debug switch `FULL`) and keeps its count.

**Owns:** new `core/agent/src/main/kotlin/dev/kestrel/agent/guidance/Uses.kt`, `guidance/GuidancePort.kt`, `core/agent/src/testFixtures/kotlin/dev/kestrel/agent/testing/Fakes.kt` (`FakeUses`, which records what it got); new `learning/UseLedger.kt`, `learning/LearningScope.kt`, `learning/LearningOperations.kt`, `guidance/StoreGuidance.kt`, `store/UseRows.kt`; `app/src/main/kotlin/dev/kestrel/app/customization/RoundCustomizations.kt`, debug `EvaluationSessions.kt` (the scope of a session), `app/src/test/.../RoundCustomizationsTest.kt`, `app/src/androidTest/.../RoutineConversionDeviceTest.kt` (`learns = false` becomes `LearningScope.OFF`), `app/src/androidTest/.../EvaluationSessionsTest.kt` (`learns` becomes `scope`); their tests.

**Gate:** `scripts\gradle.ps1 :core:agent:test :core:customization:test :core:conversation:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `--stop`. Counts: U +13 (366), A ±0 (1253). Commit:
```
feat(customization): a run's use in the store, May be out of date, Keep, and a routine turned off (plan 8H, Task 3)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 4: What a run used, and how it ended

**Spec:** 22.8.2 (successful use, the one attributed failure, what is only reported, no count), 22.6.2 ("What is loaded"), 22.5.3 (guidance's points), 22.5.5 (aliases, facts, recall), 11.7, 11.8, 11.9 (the replay); Changes to the design 6, 7, 8, 9, 11, 23 and 24; note 2.

**Interfaces** (`:core:agent`):
- `ReplayFailure(val step: Int, val total: Int, val fault: ReplayFault, val note: String)` and `enum class ReplayFault(val wire: String, val ownStep: Boolean)`: `SCREEN_BEFORE("screen-before", true)`, `NO_ELEMENT("no-element", true)`, `ARGUMENTS("arguments", true)`, `STEP_FAILED("step-failed", true)`, `SCREEN_AFTER("screen-after", true)`, `NO_APP("no-app", true)`, `TITLE("title", true)`, `PAUSED("paused", false)`, `REFUSED("refused", false)`, `PERMISSION("permission", false)` (an `Ended` or a cancellation during a replay has no fault: decision 9); `ReplayFault.of(outcome: Outcome): ReplayFault?` (null for an outcome that is no failure), an exhaustive `when`. `RoutineReplayer.replay(match): ReplayFailure?` (the note is the text that 8F returned, unchanged, for the agent).
- `TaskRun.Ended` carries the run's `RunCourse`, set at each throw site (decision 6).
- `TaskRun.use(report: TaskReport): RunUse`, which `Agent.end` gives to `ports.guidance.uses.record` on every path, after `recordEnd` and before `report`, within `RECORD_BOUND_MILLIS = 5_000`: in a child coroutine of a scope that `Agent` owns, awaited with `withTimeoutOrNull` (decision 23).
- `RunGuidance` keeps the references that a sent request held (`present(): List<GuidanceReference>` for instructions files only, and the skills loaded, started or whose files were loaded); `TaskMemory` keeps the present entries as `EntryUse`s by their position in `MemoryFile.entries` (the notes that the standing block held, a scoped memory file's entries that entered, the aliases and facts of the context, an alias that `find_contact`, `navigate` or a slot resolved, the entries that a `memory` recall returned), and the apps in whose windows a step acted.

**Decisions:**
- Changes to the design 6, 7, 8, 9, 11, 23 and 24.
- The run marks a part present when it builds and sends the next request that holds it; a load's result, a step's arriving guidance and a recall's result are present from the request after their step.
- A resumed run and the agent's run after a routine's failure report their own presence; the routine's outcome is the replay's, also when the agent then finishes or fails; a replay that a touch or a stop cancelled reports `NotCounted`.
- `TraceEntry.Loaded` and `CommandRecord.loaded` are unchanged (note 2): the use is built from `RunGuidance`'s own references, never from the record's redacted names.

**Behaviours to test:**
1. A `finish` whose check passed ends `VERIFIED`; one that the check refused and the run then finished is `VERIFIED` only at the passing finish.
2. A routine's replay that finished the task ends `REPLAYED`, its `RunUse` holds the routine with `Replayed` and no files, entries or skills (the standing block was made, but no request went).
3. `fail`, `Verdict.Unverifiable` and the escalation's stuck (the owner said no to keep trying, and `END_STUCK`) end `AGENT_FAILED` (one test over the four).
4. A provider's error, no profile and test mode's block end `OUTSIDE`.
5. The owner's stop, a touch, a lock or a call before the finish, Kestrel's screen and an agent-free app at the finish end `OUTSIDE`.
6. `FrontCheck`'s Play-services hand-over and a crashed app, `INVALID_CALLS` and a pause at the limit end `OUTSIDE`.
7. A scoped file that arrived in the result of a step after which the run ended without another request is not present; one that arrived and was followed by a request is; a memory file's guidance is never in `files`.
8. Entries: an always-on note is present; a fact that the request names is, an unnamed one is not; an alias that `find_contact` resolved is; an entry that a recall returned is; a scoped entry that an earlier key shadows is not; each by its position in `MemoryFile.entries`.
9. Skills: a skill loaded by name, one started with `/`, and one of which only a linked file was loaded are present; a skill that the index only lists is not.
10. `actedApps` holds the packages of the windows where a tap, a typing, a scroll or a back acted, not the app that `open_app` opened without another step there, and not a data step's.
11. Every own-step site of the replay gives `FailedAtOwnStep` with its step: the screen before, the element, the arguments, a `Refused` without a rule, `Outcome.Failed`, `Outcome.CheckFailed`, the screen after, no app in front, the title (one test, one assertion per site).
12. Every other end gives `NotCounted`: a pause, a `Refused` with a rule and `PermissionRefused` (outcomes), and test mode's block (`Ended(TEST_MODE)`), a declined confirmation (`Ended(DECLINED)`) and a touch that cancels the replay (no outcome; on `Agent.end`'s path); the agent's later finish leaves the routine's outcome as it was (one test, one assertion per site).
13. The multi-app run (22.8.2's test; JVM with the scripted model): a run that loads a skill, acts in the messenger fixture with its app file present, opens Settings and acts there, and fails, gives `AGENT_FAILED` with both app files and a third app's file that the request named, the skill, and `actedApps` of the messenger and Settings only.
14. `Agent.end` gives one `RunUse` on every path, a cancellation and a `KESTREL_ERROR` included, and a recorder that throws changes neither the report nor the end.
15. A recorder that never returns (it blocks its thread and never reaches a suspension point) does not hold back the report: after the bound, the failure is logged by its class and the report reaches its caller (the test drives the agent's clock).

**Owns:** new `memory/ReplayFailure.kt`; `Agent.kt`, `loop/TaskRun.kt`, `loop/RunGuidance.kt`, `loop/SkillSteps.kt`, `loop/MemorySteps.kt`, `loop/DataSteps.kt`, `loop/ScreenSteps.kt`, `loop/FrontCheck.kt`, `memory/TaskMemory.kt`, `memory/RoutineReplayer.kt`; their tests in `core/agent/src/test/`; any `:app` caller of `RoutineReplayer.replay`'s result.

**Gate:** `scripts\gradle.ps1 :core:agent:test :core:conversation:test :core:customization:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `--stop`. Counts: G +15 (541). Commit:
```
feat(agent): what a run used and how it ended, for the learning loop (plan 8H, Task 4)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 5: Expiry and "Put back"

**Spec:** 22.8.2 (expiry), 22.3.7 (removals with "Put back"), 22.3.8 (a skill's deletion inside the folder's lock; the plain copies' sentence), 22.4.5; D38, D49; Changes to the design 4, 10, 17, 18 and 23.

**Interfaces:**
- `:core:customization`, `learning`: `object Expiry { const val AFTER_MILLIS = 60L * 24 * 60 * 60 * 1000; const val AFTER_TASKS = 20L; fun due(since: UseStamp, now: Long, verified: Long): Boolean }`; `object Removals { const val LIFETIME_MILLIS = 30L * 24 * 60 * 60 * 1000; const val MAX = 100 }`.
- `UseLedger(store, scope)` expires lines and entries and marks due folders in its transaction; `LearningOperations.dueFolders(): List<DueFolder>` (`DueFolder(name, shown: Map<String, String?>)`, the members at the revisions that the mark saw) and `LearningOperations.removeDue(folder: DueFolder, fingerprints: Map<String, Set<String>>): Boolean` (the deletion primitive and the removal record in one transaction); `LearningView.removals: List<RemovalSummary>`; `LearningOperations.putBack(removal: String): PutBack` with `sealed interface PutBack { data object Done; data object NameTaken; data object Gone }`.
- **Stored shape** (`UsageIds.REMOVALS`): `{"removals":[{"id":…,"kind":"entry|route-line|skill","item":…,"path":…,"line":…|null,"files":[{"path":…,"bytes":"<base64>","private":true}]|null,"ignored":{"<path>":["<fingerprint>",…]}|null,"removed":ms}],"dueFolders":[{"name":…,"shown":{"<item>":"<revision>"}}]}`.
- `:app`: `LearningUpkeep(space)`, which `RoundCustomizations.ended(pin)` runs after `commandEnded` in its scope: for each due folder of the pin's context, `CustomizationsFolder.deletingItems(shown.keys) { fingerprints -> operations.removeDue(folder, fingerprints) }` (the owner's folder, or a session's own), and reports a failure by its class.

**Decisions:**
- Changes to the design 17, 18 and 23.
- Expiry runs in `FULL` only, in the recording transaction of a `VERIFIED` run, after the counts: a learned entry or route line whose `since` is due is removed by one Kestrel revision of its file without it (`All(LEARNED)`; its file's privacy stands); a skill folder whose active members all have learned `ItemUsage` rows that are all due is marked in `dueFolders`, never removed in the run.
- `due`: at least `AFTER_MILLIS` since `since.time` and at least `AFTER_TASKS` verified tasks since `since.tasks`; a wall time before `since.time` is never due.
- `removeDue` deletes only while the folder's members are exactly the marked ones at their marked revisions, records the removal (the files' bytes and privacy, and the documents that the deletion recorded as ignored) in the same transaction, and unmarks the folder either way.
- "Put back" of a line writes it as Kestrel's revision, `ByLine` with a learned seed stamped now: into its item when it is active (a memory file's entry by `MemoryFormat.added`, a route line by `RouteLines.withRoute`), else a new private file at its path; a line that the file holds already is not written twice, and the record goes. A skill comes back as new private items at its paths (learned, stamped now) while no active item is under its folder, else `NameTaken`, and the record stays; the ignored versions that its deletion recorded stay in place.
- Each removal record goes after `LIFETIME_MILLIS`, when `MAX` newer ones exist, when it is put back, or when the owner deletes the item at its path; "Delete all customizations" deletes them with every usage row.

**Behaviours to test:**
1. A learned entry 60 days and 19 verified tasks after its use stays; 59 days and 20 tasks stays; 60 days and 20 tasks is removed by the `VERIFIED` record, as one Kestrel revision of its file, and its removal is listed.
2. The owner's entries and route lines never expire, also a learned entry that the owner edited (its row became his).
3. A learned route line's removal keeps its app file's privacy and its other lines and their rows.
4. A skill folder whose learned `SKILL.md` and routine are both due is marked, with the members' revisions; with one of them not due, it is not.
5. A folder whose `SKILL.md` the owner edited, or to which he added a file, is never marked.
6. With `COUNTS`, nothing expires and nothing is marked.
7. A wall time before a unit's stamp expires nothing.
8. "Put back" of an entry writes it again, learned and stamped now; into a file that is gone, a new private file; a line that is there already is not written twice; the record goes.
9. "Put back" of a skill makes its items again, private, at their paths, and keeps the ignored versions that its deletion recorded; with an active item under its folder it answers `NameTaken`, and the record stays.
10. Records go after 30 days, beyond 100 the oldest first, and when the owner deletes the item at a record's path.
11. `removeDue` deletes a marked folder with the given fingerprints and records it with its files and ignored documents in one transaction; for a folder that changed since its mark it deletes nothing, records nothing, and unmarks it.
12. (A) `LearningUpkeep` runs after the command's end, outside the run, inside `CustomizationsFolder.deletingItems` of the owner's space (a fake folder records the call) and of a session's own folder, and a failure is reported by its class without stopping the next round.

**Owns:** new `learning/Expiry.kt`, `learning/Removals.kt`; `learning/UseLedger.kt`, `learning/LearningOperations.kt`, `store/RowCodec.kt`, `store/Deletion.kt`, `skills/SkillOperations.kt`; new `app/src/main/kotlin/dev/kestrel/app/customization/LearningUpkeep.kt`, `customization/RoundCustomizations.kt`; their tests.

**Gate:** `scripts\gradle.ps1 :core:customization:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `--stop`. Counts: U +11 (377), A +1 (1254). Commit:
```
feat(customization): expiry of learned items with Put back (plan 8H, Task 5)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 6: The skills index by last successful use

**Spec:** 22.6.2 (the index), 22.5.1 (its 1,000 tokens), 22.8.2 (successful use); Changes to the design 11 and 12; note 3.

**Interfaces:**
- `PinnedSkill` and `InstructionFile` gain `val lastUse: Long? = null`, the time of their last successful use as the round's guidance read it (not pinned).
- `StoreGuidance.skills()` and `instructions()` fill it from the items' `ItemUsage` (`since.time` when `uses > 0`).

**Decisions:**
- Change to the design 12: `RunGuidance`'s index keeps `INDEX_HEADER`, its order by name (letter case folded, then exact) for every line that it shows, full or by name only, and its "N more; use skill with a query to find them." line; the layouts that it tries demote by a rank of use (most recent first; never used last, by name), not by the place in the name order.
- The last use is read when the round's guidance is made: uses are recorded only at the end of a run, so the index of one run never changes while it runs.

**Behaviours to test:**
1. An index within its budget is the same text as 8F's for the same entries, whatever their uses.
2. Past the budget, the entries that show their names only are the least recently used, never used ones after used ones and among them by name; full and name-only lines are interleaved in the order by name.
3. Past the names' budget, the "N more" line counts the least recently used, and its text is unchanged.
4. (U) `StoreGuidance` gives a skill's and an on-demand instructions file's `lastUse` from their usage, null for never used.

**Owns:** `guidance/Skills.kt`, `guidance/GuidancePort.kt` (`InstructionFile`), `loop/RunGuidance.kt`, `guidance/StoreGuidance.kt`; their tests; any `:app` caller of the two constructors.

**Gate:** `scripts\gradle.ps1 :core:agent:test :core:customization:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `--stop`. Counts: G +3 (544), U +1 (378). Commit:
```
feat(agent): the skills index demotes by last successful use (plan 8H, Task 6)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 7: Memory entries in the suggestions, `finish`'s field `memory`, and one ledger of waiting suggestions

**Spec:** 22.8.1 (when, a memory entry, how the owner answers), 22.5.5 (the memory question, `add`'s checks, the default file), 22.5.7 (the suggestions' lifecycle), 12.3 (how words are read), 22.3.7; D43, D44, D49; Changes to the design 4, 13, 14, 16, 17 and 22.

**Interfaces:**
- `:core:agent`: `AgentCall.Finish` gains `val memory: List<String>`; `Tools.FINISH`'s schema gains `"memory"`, an array of strings, described as "At most 2 entries for the owner's memory, each one line of at most 1,000 characters: an alias, a fact or a note, made only of the owner's own words in this task, such as the name he chose when you asked which contact he meant."; `ToolArguments` refuses a third entry (`CallRule.TOO_MANY_MEMORIES`, wire `too-many-memories`, in `StepNote.kt`, "At most 2 memory entries.") and an entry over `ENTRY_LIMIT`.
- `object MemoryProposals { fun admitted(entries: List<String>, words: Set<String>, contacts: List<String>): List<MemoryDraft> }` with `class MemoryDraft(val line: String)`.
- `Learning` gains `suspend fun proposeMemory(drafts: List<MemoryDraft>): List<SuggestionRef>`; `SuggestionKind.MEMORY("memory")`; `SuggestionRef` becomes a sealed interface (`id`, `kind`, `line`) with `SuggestionRef.Route(id, packageName, appLabel, path, line)` (8E's fields) and `SuggestionRef.Memory(id, file, line)`; `MemoryTexts.suggestion(ref)` answers by kind (a memory's is `MemoryTexts.question`'s "Remember this: '<line>'?").
- `:core:customization`: `learning/WaitingSuggestions.kt` (decision 22) with `interface SuggestionKindRules` (`propose`, `accept`, `edit`, `fingerprint`); `routes/RouteSuggestions.kt` (8E's route rules, moved out of `SuggestionDesk`) and `learning/MemorySuggestions.kt` are its rules; `SuggestionDesk` is the one `Learning` over the ledger; `SuggestionDesk.edit` gives `SuggestionEditing.Taken(edit)` or `Waits(edit)` with `sealed interface SuggestionEdit { Route(…8E's fields…); Memory(path: String, line: String, privacy: Privacy) }`.
- **Stored shape** (`UsageIds.MEMORY_SUGGESTIONS`): `{"memory":[{"id":…,"file":"owner","line":…,"created":ms}]}`. The routes' `suggestions` row is 8E's, unchanged.
- `:core:conversation`: `ConversationTexts.MEMORY_ADDED` ("I'll remember that."), `MEMORY_REJECTED`, `MEMORY_GONE`.

**Decisions:**
- Changes to the design 13, 14, 16, 17 and 22.
- A memory suggestion is made at once (no second proposal, unlike a route), after a `VERIFIED` finish, only when the round may learn from its goal (no vault value typed in any round of the goal), and only in `FULL`.
- `TaskReport.suggestions` holds the memory suggestions first, then the routes' (decision 16).
- Accept runs `MemoryWrites.check(MemoryChange.Add(line, owner, MODEL_PROPOSED))` and `apply`, which commits it learned (Task 2); a change of the memory meanwhile that refuses it (the key defined, a file full) makes it `Gone`. Edit gives the Memory tab's editor a new entry's draft of `memory/owner.md` with the line, the privacy that Accept would give (a new `owner.md` private, an existing one its own), and the owner's save is his own (`MemoryChange.Edited`, the owner's provenance); an editor that holds unsaved text of another new file answers `Waits`, and the suggestion still waits (8E's rule). Reject stores the line's fingerprint. A memory suggestion waits 7 days, as every suggestion of the ledger.

**Behaviours to test:**
1. (G) `finish` with three memory entries is an invalid call with its rule; two are kept; an entry over 1,000 characters is invalid.
2. (G) An entry whose every word is the owner's request's or answer's is kept; one with a word that only the screen had is dropped.
3. (G) A contact's name that `find_contact` returned for his words counts; one that it returned for the model's own query does not.
4. (G) An alias's separator and its value's leading `contact`, and a fact's ` = `, are not checked as words; words of an earlier command of the conversation do not count; steering of this command and an answer of an earlier round of its goal do.
5. (G) A finish that is not verified, a goal that typed a vault value, and a routine's replay propose nothing.
6. (G) A verified finish's admitted entries reach `proposeMemory`, and `TaskReport.suggestions` holds them before the routes'.
7. A proposal is a suggestion at once, of the kind memory, with its written line.
8. No suggestion when the memory defines the key, holds the same note, a suggestion of the line waits, the line was rejected, or the writer refuses it (a placeholder, a secret, too long); one test over the five.
9. Accept adds the line to `memory/owner.md` (a new file private), its row learned and stamped; Accept after the key was defined meanwhile is `Gone` and writes nothing.
10. Reject stores the fingerprint, and the same line is never suggested again.
11. Edit gives the file, the line and the privacy, and the suggestion goes; an editor that cannot take it gives `Waits`, and the suggestion stays.
12. The ledger: `answer` and `edit` find a route and a memory suggestion by id; a 7-day-old one of each kind is `Gone`; a route that 8E rejected (its fingerprint stored by 8E) is still never suggested again, and a rejected memory line keeps no route from being suggested.
13. (C) By voice, a turn with a memory and a route suggestion asks the memory's question first; yes accepts it, no rejects it, and the route waits.
14. (A) "Edit" on a memory suggestion opens the Memory tab's editor on a new entry of `memory/owner.md` with the line, and the suggestion leaves the list.
15. (A) When `memory/owner.md` does not exist, the editor's save after "Edit" makes it private.
16. (A) While the new file's editor holds another file's unsaved text, "Edit" leaves that text, the suggestion waits, and the screen says so.

**Owns:** `tools/Tools.kt`, `tools/ToolArguments.kt`, `tools/AgentCall.kt`, `StepNote.kt` (`CallRule`), `TaskReport.kt`, new `memory/MemoryProposals.kt`, `loop/TaskRun.kt` (the finish), `loop/DataSteps.kt` (the found contacts for his words), `guidance/Learning.kt`, `guidance/MemoryTexts.kt`, `testFixtures/…/Fakes.kt`; new `learning/WaitingSuggestions.kt`, new `learning/MemorySuggestions.kt`, new `routes/RouteSuggestions.kt`, `routes/SuggestionDesk.kt`, `store/RowCodec.kt`; `goal/GoalRunner.kt`, `ConversationTexts.kt`; `app/.../customization/screen/CustomizationsModel.kt` (the memory's Edit), `SuggestionViews.kt`, `conversation/screen/SuggestionReads.kt`, debug `CustomizationHooks.kt` (`suggestion-accept` over the sealed refs); their tests.

**Gate:** `scripts\gradle.ps1 :core:agent:test :core:conversation:test :core:customization:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `--stop`. Counts: G +6 (550), U +6 (384), C +1 (427), A +3 (1257). Commit:
```
feat(learning): memory entries from the owner's words, and one ledger of waiting suggestions (plan 8H, Task 7)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 8: The skill: an offer in fixed words, a draft after the yes, and its approval

**Spec:** 22.8.1 (a skill), 22.6.4 (the drafted `SKILL.md`; both files one skill), 22.3.4 (pending candidates, approval, groups, notices), 22.3.5 (`SKILL.md`, `routine.json`), 22.5.7 (the voice question's rule), 11.9 (the offer, then one model call, then the read-back, then the save); D39, D46, D47; Changes to the design 4, 15, 16, 17 and 22; note 5.

**Interfaces:**
- `:core:agent`: `class SkillDraft(val name: String, val description: String, val instructions: String, val routine: Routine, val signature: String)`; `RoutineMaker.draft(recording: Recording, taskId: String): SkillDraft?` with the tool `draft_skill` (`DRAFT_TOOL`: `slots`, `uses`, `phrasings` as `make_routine`'s, and `name` (a short name for the owner), `description` (one paragraph, what the skill does and when to use it), `instructions` (the steps in plain words)), checked against every approved routine; `Learning` gains `suspend fun offerSkill(signature: String, recording: Recording, conversation: String?): SuggestionRef?` (the id of the conversation of the offer's command, which the run's goal port knows; null without one) and `suspend fun stageDraft(offer: String, draft: SkillDraft): DraftStaging` (`sealed interface DraftStaging { data class Staged(val group: String, val files: Int); data object Gone }`); `SuggestionKind.SKILL_OFFER("skill-offer")`; `SuggestionRef.SkillOffer(id, line)` with the fixed `line` "Should I save this as a skill?"; `SuggestionOutcome.DraftWanted(offer: String, recording: Recording)` answers `answer(id, ACCEPT)` for an offer; `ConversationTexts.SKILL_DRAFTED(name)` ("I drafted the skill '$name'. Read it in Customizations and approve it to save it."), `SKILL_NOT_DRAFTED` ("I couldn't draft the skill."), `SKILL_REJECTED`.
- `:core:customization`: `learning/SkillOffers.kt` (the offers' `SuggestionKindRules`); `Origin.Drafted(val name: String)` (wire `drafted`); `CustomizationStore.stageDrafted(draft: SkillDraft, offer: String): DraftStaging` (one transaction: the two candidates of one group at the first free slug, and the offer's removal from the ledger); approval of a candidate of `Origin.Drafted` commits `Privacy.PRIVATE`, `All(LEARNED)`, `Origin.Kestrel`, with a learned `ItemUsage` stamped now; `ChangeResult.Overlaps` for a drafted `routine.json` that an approved routine overlaps by name or phrasing.
- **Stored shape** (`UsageIds.SKILL_OFFERS`): `{"offers":[{"id":…,"signature":…,"conversation":…|null,"request":…,"steps":[…RoutineStep's serializer…],"created":ms}],"made":["<signature fingerprint>",…]}`; `conversation` names the conversation whose model choice the draft uses (decision 15); `made` holds the newest 200 signatures that became skills, the oldest going first (review 2, m9: a signature that falls out may be offered again, which the owner can reject); the rejected fingerprint's hash input is `skill\n<signature>` (decision 22).
- The drafted `SKILL.md` (built by Kestrel's code, never by the model's bytes): front matter `name: <slug>` and `description: <description>` (each written as a YAML scalar that `SkillFormat` reads back to the same text), then a blank line and the instructions; it must read `SkillRead.Used` with its folder's name.
- `:app`: `SkillDrafting(graph)`: `suspend fun draft(offer: String): DraftStaging?`, which answers the offer through the owner's `SuggestionDesk`, runs `RoutineMaker.draft` with the versatile model of the offer's conversation's model choice (decision 15) through the rounds' model port, with `RequestMeta.taskId` `skill-draft-<offer id>`, its call logged in the activity log with its credits and counted in the month's spending, and stages the result; off the main thread; also while the switch is off (decision 17).

**Decisions:**
- Changes to the design 15, 16 and 17.
- `TaskRun.finish` asks `offerSkill` only after a verified finish that may learn from its goal, with a recording, when `countSignature` gives at least `OFFER_AT`; `NoLearning.offerSkill` is null, so `COUNTS` and `OFF` never offer; the offer's ref joins `TaskReport.suggestions` after the memory entries and the routes, whatever `asksAfterReport` is; the run calls no model for it.
- `GoalRunner.finish`, by voice and when `asksAfterReport`, asks the first suggestion; for an offer, a yes runs the draft with the round's model port (11.9's one call) and stages it, then says `SKILL_DRAFTED` or `SKILL_NOT_DRAFTED`; no answer of any kind approves a draft.
- `draft`'s checks: the routine by `build`'s checks with **every** approved routine as `others` (no exception for the same name); `name` one line of 1 to 64 characters whose slug is not empty and which equals no approved routine's name by `Normalizer`; `description` one line of 1 to 1,024 characters; `instructions` at most 4,000 characters; none of them holds a vault placeholder or changes under the redactor. A reply that fails a check, no reply, or the profile check's refusal of the versatile model gives null (and `onCall` as `save` has it); the offer then stays.
- The draft group is one staging like an import's (`Candidate.importId` is its group id); the review shows it as "Drafted skill <name>, 2 files", with "Approve all" (each a compare and set) and "Drop this draft"; each file can be approved or ignored on its own (a routine alone works, 22.6.4); "Drop this draft" stores the signature's rejected fingerprint as Reject does.
- `RoutineMaker.offer`, `OFFER`, `NAME_QUESTION` and `TaskReport.offerRoutine` go, with their tests (named in the report); "save that as" keeps `save` and `make_routine`.

**Behaviours to test:**
1. (G) A valid `draft_skill` reply gives a `SkillDraft` with its routine checked; its request holds the recording redacted, as `save`'s does, and asks the owner nothing.
2. (G) A blank name, a description of 1,025 characters, instructions with a placeholder, a refused routine, a name equal to an approved routine's by `Normalizer`, and a phrasing that overlaps an approved routine of the same name each give null (one test over the six).
3. (G) A provider's error gives null and `onCall(request, null)`.
4. (G) A verified finish whose signature's count is at least 2 asks `offerSkill` once, and its ref follows the memory entries and the routes in `TaskReport.suggestions`; with `NoLearning` there is none; the run calls no model for it.
5. `offerSkill` in `FULL` stores an offer with the fixed question and no model text.
6. No offer for a signature that has an offer waiting, a draft pending, was rejected, or became a skill (one test over the four).
7. A signature whose count passed 2 while no offer could be made is offered at its next verified run.
8. `stageDrafted` stages the two files as pending candidates of `Origin.Drafted` in one group at the first free slug, which skips a slug under which an active item, a pending candidate, a document of the folder's records or an ignored new path lies; the `SKILL.md` reads `Used` with its folder's name; the offer leaves the ledger; nothing is approved.
9. Approving the group commits both files private, learned and stamped, as `Origin.Kestrel`'s revisions, and the routine matches through `StoreGuidance`.
10. Approving a drafted `routine.json` that an approved routine overlaps by then, by name or phrasing, is `Overlaps`, and nothing of it is approved.
11. Reject of the offer, and "Drop this draft", store the signature's fingerprint, and no offer is made for it again.
12. The ledger finds an offer by id, and a 7-day-old offer is `Gone`.
13. (C) By voice, a turn with the offer alone asks the fixed question; a yes drafts once through the round's model port, stages the draft and says `SKILL_DRAFTED`; the draft stays pending after any later answer.
14. (C) A draft that fails says `SKILL_NOT_DRAFTED`, is logged by class, and the offer stays.
15. (C) With `asksAfterReport` false, nothing is asked and no model is called, and the end carries the offer's id.
16. (A) "Draft it" on the card runs `SkillDrafting` off the main thread with the offer's conversation's model choice (the owner's default profile when that conversation is gone), with `taskId` `skill-draft-<offer id>`, logs the call and counts its credits, also with the switch off; the Review tab then shows the draft group; a failed draft shows `SKILL_NOT_DRAFTED`, and the offer stays.

**Owns:** new `memory/SkillDraft.kt`, `memory/RoutineMaker.kt`, `TaskReport.kt`, `loop/TaskRun.kt` (the offer), `guidance/Learning.kt`, `guidance/MemoryTexts.kt`, `testFixtures/…/Fakes.kt`; new `learning/SkillOffers.kt`, `store/Model.kt` (`Origin.Drafted`), `store/CustomizationStore.kt` (staging and approval of a draft), `store/StoreViews.kt` (`ChangeResult.Overlaps`), `routes/SuggestionDesk.kt`, `store/RowCodec.kt`; `goal/GoalRunner.kt`, `ConversationTexts.kt`; new `app/src/main/kotlin/dev/kestrel/app/customization/SkillDrafting.kt`, `customization/screen/CustomizationsModel.kt`, `SuggestionViews.kt`, `conversation/screen/SuggestionReads.kt`, every `when` over `Origin` and `ChangeResult` in `:app`; the old offer's tests, removed or migrated; their tests.

**Gate:** `scripts\gradle.ps1 :core:agent:test :core:conversation:test :core:customization:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `--stop`. Counts: G +4 (554), U +8 (392), C +3 (430), A +1 (1258). Commit:
```
feat(learning): Should I save this as a skill?, drafted after the yes and approved as candidates (plan 8H, Task 8)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 9: The Review tab's learning, the cards, and the switch

**Spec:** 22.3.7 (the Review tab), 22.3.4 (the draft's group), 22.8.1 (the Suggestions card), 22.8.2 (the Review tab's sentences and buttons), 22.8 (the switch), 22.3.2 (the switch outside the key), 22.3.8 (the plain copies' sentence); D49; Changes to the design 15, 17, 18 and 25.

**Interfaces** (`:app`):
- `SettingKeys.LEARNING_SUGGESTIONS = SettingKey("learning-suggestions", Boolean.serializer(), true)`; `CustomizationSpace.scope` reads it for the owner (`FULL` when on, `COUNTS` when off) at each round's start.
- `LearningPart` (beside `SkillsPart`): `keep(unit)`, `turnOn(item)`, `putBack(removal)`, `editOutOfDate(item)`, `deleteOutOfDate(out: OutOfDate)`, `deleteRoutine(item)`, `draft(offer)` (through `SkillDrafting`), `setSwitch(on)`.
- `CustomizationTexts`: `outOfDate(failed: Int)` = "May be out of date: it was used in $failed tasks that failed since it last helped", `stopped(name, step)` = "Routine '$name' stopped: its replay failed twice at step $step", `REMOVED` = "Kestrel removed this after 60 days and 20 tasks without a successful use.", `removedPlainCopies(name)` = "Delete skills/$name/ in your file manager to remove the plain copies.", `NAME_TAKEN` = "A skill of that name exists now.", `OVERLAPS` = "A routine with this name or these phrasings exists now.", `draftGroup(name, files)` = "Drafted skill $name, $files files", `SWITCH` = "Suggest memories, instructions and skills", and the buttons "Keep", "Turn on again", "Put back", "Draft it", "Drop this draft".

**Decisions:**
- The Review tab: the switch at its top; the pending candidates' groups (a draft's group among them, by its sentence, with "Approve all" and "Drop this draft"); the suggestions of every kind, oldest first (a skill offer with "Draft it" and "Reject", the others with Accept, Edit and Reject); then "May be out of date"; then the stopped routines; then the removals.
- "May be out of date": Edit opens the item's editor (an entry's on the Memory tab at its spot; a route line's or a file's in the instructions editor; a skill's `SKILL.md`); Delete removes an entry (`MemoryChange.Deleted` at its spot), a route line (the owner's revision of the app file without it), a file (the store's deletion inside the folder's lock) or a skill (`SkillsPart.delete`); Keep. A stopped routine: Turn on again, Edit (its `routine.json` in Kestrel's editor, decision 25), Delete (its item alone, inside the folder's lock; a `SKILL.md` beside it stays). A removal: Put back, and for a skill with a folder chosen, the plain copies' sentence.
- The transcript's Suggestions card shows each kind's question (`MemoryTexts.suggestion`): a memory's and a route's with Accept, Edit and Reject (a route's keeps "from the screen"), a skill offer's with "Draft it" and "Reject"; after "Draft it", the card says that the draft waits on the Review tab, and opens it on a tap.

**Behaviours to test:**
1. (A) The owner's scope is `FULL` with the switch on and `COUNTS` with it off, read at each round's start; a session's is unchanged.
2. (A) The model's Review lists the groups (a draft's by its sentence), the suggestions, "May be out of date", stopped routines and removals in that order.
3. (A) Keep, Turn on again and Put back call the store and refresh; `NameTaken` and `Overlaps` show their sentences.
4. (A) Delete on an out-of-date entry, route line and skill runs each one's deletion, and a changed item shows "This file changed while you looked at it." (one test over the three).
5. (A) The sentences of `outOfDate`, `stopped`, `draftGroup` and `removedPlainCopies` with their numbers and names.
6. (AD) `CustomizationsScreenTest`, on a store of its own: an entry with three strikes is listed as "May be out of date"; Keep takes it off the list.
7. (AD) A stopped routine is listed with its sentence; Turn on again takes it off, and the routine matches again.
8. (AD) A removal is listed; Put back writes the line again.
9. (AD) The switch turns off and on, and its setting reads back each time (on a settings store of its own).
10. (AD) A memory suggestion on the Review tab: Accept writes its line into `memory/owner.md`.
11. (AD) A skill offer on the Review tab: "Draft it" with a drafter of the test's own (a scripted model) stages the draft's group; "Approve all" makes the skill folder, private.
12. (AD) `ConversationViewsTest`: the transcript's Suggestions card shows a memory's question with Accept, Edit and Reject, and a skill offer's fixed question with "Draft it" and "Reject".

**Owns:** `AppGraph.kt` (`SettingKeys`), `customization/RoundCustomizations.kt`, new `customization/screen/LearningPart.kt`, new `customization/screen/LearningViews.kt`, `CustomizationsModel.kt`, `CustomizationsViews.kt`, `CustomizationTexts.kt`, `SuggestionViews.kt`, `conversation/screen/SuggestionReads.kt`; `app/src/androidTest/.../customization/screen/CustomizationsScreenTest.kt`, `app/src/androidTest/.../conversation/screen/ConversationViewsTest.kt`; their JVM tests.

**Gate:** `scripts\gradle.ps1 :app:testDebugUnitTest :app:assembleDebugAndroidTest :core:privacy:assembleDebugAndroidTest`, `scripts\test-scripts.ps1`, `--stop`. The device tests run in Task 12. Counts: A +5 (1263), AD +7 (641). Commit:
```
feat(app): the Review tab's learning, the Suggestions cards and the switch (plan 8H, Task 9)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 10: The owner's store around every device test, `owner-check`'s `usage=`, and the device tests' source check

**Spec:** 22.9.1 (the owner's state unchanged, by hashes), 22.3.2; AGENTS.md (no device test changes the owner's memory, skills or routines; counts and hashes only); Changes to the design 19 and 20.

**Interfaces:**
- androidTest `OwnerStoreGuard` (`dev.kestrel.app`), a `TestRule`, which reads and writes through the process's one `KestrelDatabase` instance and builds no `AppGraph` of its own (review 2, m3): before a test, it reads every row of the owner's four customization tables as stored (plain columns and encrypted payloads, through that database's customization DAO, never decrypted), writes them with the run's id (the instrumentation argument `kestrelRunId`) to `OwnerStoreSnapshots`' file in Kestrel's no-backup storage, and fails the test before its body when they cannot be read or written, or when no run id was given; after the test, it waits until the graph's conversation has no running goal round (`ROUND_DEADLINE_MILLIS = 30_000`, polled as a condition; a round still running then is stopped as the owner's stop does, and the test fails), puts the rows back in one Room transaction (deletes the rows that the test added, writes back each changed or deleted row byte for byte), reads them again, and deletes the file only after that check; its failures name counts only; a failure to put them back is added to the test's own failure, never in its place.
- androidTest `OwnerStoreRunnerBuilder`, set as the instrumentation argument `runnerBuilder` for `:app`: it runs every `:app` device test class with `OwnerStoreGuard` as its outermost rule; at its first use in a run, when a snapshot file exists, it **restores nothing** and fails the run before any test with "A test run left the owner's store snapshot of run <id>; check it, then run scripts\connected-test.ps1 -RestoreOwnerStore <id>." (decision 19).
- debug `OwnerStoreSnapshots` (`app/src/debug`): the snapshot file's one reader and writer, which the guard and the hooks share. `customization-eval do=owner-store-restore --es run <id>` puts back a snapshot only when its run id is `<id>` and answers `restored=yes rows=<n>`; `restored=none` without a file; `restored=stale run=<the file's id>` for a file of another run, changing nothing; `restored=failed` with the reason by its class. `customization-eval do=owner-store-state` is read-only: `snapshot=none`, or `snapshot=present run=<id>`.
- build-logic: `syncInstallsAtDeviceTestStart` keeps `listener` and lets a module add runner arguments of its own (`:app`'s `runnerBuilder`) without replacing it.
- `scripts\connected-test.ps1` makes a fresh run id for each invocation and passes it as `-Pandroid.testInstrumentationRunnerArguments.kestrelRunId=<id>`. Before Gradle's run it reads `owner-store-state` (an installed build that does not know it is noted and the run goes on): `snapshot=present` stops the script with exit code 1 and the message above, and changes nothing. Right after Gradle's run, whatever its result, it calls `owner-store-restore --es run <its own id>`: `restored=yes` (a test's process died with the owner's store changed, and it was put back) ends the script with exit code 1 and says so; `stale` or `failed` ends it with exit code 1 and the message above. `-RestoreOwnerStore <id>` runs only that restore, for the controller after he checked the leftover, and exits 0 on `restored=yes` or `none`.
- `customization-eval do=owner-check` gains `usage=<hash>`: the hash (`CustomizationHookAnswers.hash`) of every usage row of the owner's store as `<id> <SHA-256 of its decrypted payload>` or `<id> unreadable`, by id.
- `:tools:eval`: `EvaluationSession.ownerHashes` adds `usage`, and refuses an answer without it ("install a build with plan 8H's Task 10").
- JVM `DeviceTestSourcesTest` (`app/src/test`): no source of `app/src/androidTest`, `core/privacy/src/androidTest` or `devicetest/src` calls `getUiAutomation` outside comments, except `DeviceAutomation`.

**Decisions:**
- Change to the design 19 and 20. The guard restores rows as stored (the same key encrypts them, and each row's id is its associated data), so nothing is decrypted or re-encrypted; it is no "Delete all customizations" and erases no key. `OwnerFoundContactsRule` stays where `find_contact` runs.
- `scripts\install.ps1`'s handover list (`store`, `memory`, `settings`, `ownerFolder`, `folder`) is unchanged: it concerns the 8F handover, and `usage=` is compared by the steps of this plan and by `:tools:eval`.

**Behaviours to test:**
1. (A) `DeviceTestSourcesTest`: no `getUiAutomation` outside comments and `DeviceAutomation` in the three source trees (it fails on a call that the implementer adds on purpose, then removed).
2. (A) `owner-check`'s answer holds `usage=`, which changes when a usage row's payload changes and names an unreadable row as such (testDebug, `CustomizationHookAnswersTest`).
3. (A) `owner-canaries` set and then `clear-canaries` leave `usage=` as it was (testDebug, on a store of the test's own): a canary makes no usage row.
4. (A) `owner-store-restore`'s answers: `none` without a file, `yes rows=<n>` after putting back a file of the same run, `stale run=<id>` for a file of another run with every row and the file unchanged, `failed` with the class (testDebug).
5. (A) `owner-store-state` answers `none` and `present run=<id>` and changes nothing, also the file (testDebug).
6. (B) A module's own runner arguments join `listener` and `SyncAtRunStart` stays (`DeviceTestsTest`).
7. (AD) `OwnerStoreGuardTest`, on a database and key of its own: after a test that adds an item, a revision and a usage row, changes a usage row and deletes a candidate, every row is back byte for byte and the file is gone.
8. (AD) The guard fails before the test's body when the tables cannot be read or no run id was given, and the body does not run.
9. (AD) A failure to put the rows back is added to the test's own failure as suppressed, and the file stays with its run id.
10. (AD) With a snapshot file present, the builder fails the run before any test and changes no row and not the file.
11. (AD) A round that still runs after the test is waited for; one that runs past the deadline is stopped, and the test fails.
12. (AD) A test class with no rule of its own runs inside the guard (the builder wraps every class).
13. (E) `ownerHashes` includes `usage`, and an `owner-check` without `usage=` refuses the series.
14. (T) `connected-test.ps1` passes a fresh run id and, right after Gradle's run, restores a snapshot of that id only, ending with exit code 1 on `restored=yes`, `stale` or `failed`.
15. (T) `connected-test.ps1` with a snapshot present before Gradle's run stops with exit code 1 and the message, calls no restore and starts no Gradle run; `-RestoreOwnerStore <id>` restores that id only.

**Owns:** new `app/src/androidTest/kotlin/dev/kestrel/app/OwnerStoreGuard.kt`, `OwnerStoreRunnerBuilder.kt`, `OwnerStoreGuardTest.kt`; new `app/src/debug/kotlin/dev/kestrel/app/debug/OwnerStoreSnapshots.kt`; `app/build.gradle.kts`; `build-logic/convention/src/main/kotlin/dev/kestrel/build/DeviceTests.kt` and its test; new `app/src/test/kotlin/dev/kestrel/app/DeviceTestSourcesTest.kt`; debug `CustomizationHooks.kt`, `CustomizationHookAnswers.kt` and their test; `tools/eval/.../run/EvaluationSession.kt` and its test; `scripts\connected-test.ps1`, `scripts\tests\ConnectedTest.Tests.ps1`, `scripts\hook.ps1` (the `-Do` and the help text).

**Gate:** `scripts\gradle.ps1 :build-logic:convention:check :app:testDebugUnitTest :tools:eval:test :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1` (T 742), `--stop`. Counts: A +5 (1268), B +1 (62), AD +6 (647), E +1 (497), T +2 (742). Commit:
```
test(app): the owner's store kept around every device test, owner-check's usage, and the device tests' source check (plan 8H, Task 10)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 11: The learning series: memory, skill, routine stopped and the multi-app run

**Spec:** 18.8's row of 8H ("the tests of 22.8, the multi-app run included, with the scripted model"), 22.8.1, 22.8.2, 22.8.3's amendment (the debug switch), 22.9.1; AGENTS.md (`learning`, dry and on kestrel-api37 only); Changes to the design 2 and 15.

**Interfaces:**
- `customization-eval do=learning-state --es session s` (refused without a session: the owner's learning state is never a hook's): `verified=<n> lines=<n> linesUsed=<n> linesFailed=<n> entries=<n> entriesUsed=<n> entriesFailed=<n> files=<n> filesFailed=<n> skills=<n> skillsUsed=<n> skillsFailed=<n> outOfDate=<n> routinesOff=<n> offStep=<n|none> suggestions=<route>,<memory>,<skill-offer> drafts=<n> removals=<n>`, counts only. `lines`, `entries`, `files` and `skills` count the **units** of the session's approved items (route lines of its app files, entries of its memory items, file units, skills; decision 2), whether or not they have rows; `…Used` and `…Failed` count the units whose rows have uses or strikes.
- `do=suggestion-accept --es session s` answers `kind=<route|memory|skill-offer> pending=<n> accepted=yes|no lines=<n> files=<n> private=yes|no`, where `lines` are the learned lines that the Accept added and `files` the items that it made or changed; for an offer it answers `kind=skill-offer accepted=no` and changes nothing, because an offer is answered by `skill-draft`; 8E's check reads `lines=1` as before.
- **The debug path of the draft** (decision 15): `do=skill-draft --es session s --es script <dry script>` answers the session's oldest skill offer yes through the production `SuggestionDesk.answer` and runs the production `RoutineMaker.draft` and `stageDrafted` with the debug `AgentScripts`' scripted model, loaded from that dry script (never a profile, never a provider), and answers `drafted=yes|no staged=<n>`; `do=draft-approve --es session s` approves the session's draft group through the production `CustomizationStore.approveAll` (each a compare and set) and answers `approved=<n> private=yes|no`. Both live in `app/src/debug` only, and change nothing of the production path (`asksAfterReport` stays false in a debug build).
- `scripts\hook.ps1` accepts `-Do learning-state`, `skill-draft` and `draft-approve`, with `-Text` for the script's name.
- `:tools:eval`: `Hooks.learningState()`, `Hooks.skillDraft(script)`, `Hooks.draftApprove()`; `LearningTasks` gains `MEMORY_SUGGESTION`, `SKILL_OFFER`, `ROUTINE_STOPPED`, `MULTI_APP` beside `ROUTE_SUGGESTION`, each `TaskKind.SUITE`, `devices = setOf(DeviceKind.EMULATOR)`, `runsLive = false`, with its dry script; checks `MemorySuggestedAndAccepted`, `SkillDraftedAndApproved`, `RoutineStopped`, `MultiAppCounts`; `LearningCommand` runs every learning task, each in an evaluation session of its own with the learning switch, closing each.
- Fixtures: `eval/customizations/learning/` (`instructions/apps/dev.kestrel.testapp.instructions.md` with two route lines, `instructions/apps/com.android.settings.instructions.md` with one, `instructions/apps/com.google.android.deskclock.instructions.md` with one, `skills/fixture-chats/SKILL.md`, and `memory/owner.md` with one note), and `eval/customizations/learning-routine/` (`skills/stale-chats/routine.json`, whose first step is a step that acts on the screen (a tap, in `RoutineReplayer`'s `ON_SCREEN`) with a `before` signature of a screen that the fixtures never show).

**Decisions:**
- The tasks, each two to three ordinary commands followed to their end:
  - `memory-suggestion`: a request that holds both words of a fact ("open Saved Messages in the fixtures; the gate colour is blue"); the dry script's `finish` proposes `gate colour = blue` and `gate colour = green`, with no `signature`: one suggestion, of the first. The check accepts it by `suggestion-accept`: `kind=memory pending=1 accepted=yes lines=1 files=1 private=yes`.
  - `skill-offer`: two verified runs of one signature in the messenger fixture; the check reads `suggestions=…,…,1`, runs `skill-draft` with `skill-draft.json` (`drafted=yes staged=2`), then `learning-state`'s `drafts=1`, then `draft-approve` (`approved=2 private=yes`), then `routine-match` of one of the drafted phrasings (`match=yes`).
  - `routine-stopped`: the `learning-routine` fixture; two commands of its phrasing, each replay failing at step 1 by `SCREEN_BEFORE` and the agent then finishing without a `signature`; the check reads `routinesOff=1 offStep=1`, and a third command's `routine-match` answers `match=no`.
  - `multi-app`: the `learning` fixture; one command that loads `fixture-chats`, acts in the messenger, opens Settings and acts there, and fails (the dry script's `fail`, no `finish`); its request names the Clock. The check reads `lines=4 linesFailed=3 skills=1 skillsFailed=1 entries=1 entriesFailed=1 outOfDate=0 routinesOff=0 removals=0` and `verified=0`.
- Every task's verdict is its check (`VerdictRule.Finished` only where its commands must end `FINISHED`); the rehearsal is `SetupOnly` with its reason, as 8E's. No dry script but `skill-offer`'s gives a `signature`, so that no other task makes a skill offer.

**Behaviours to test:**
1. (E) `LearningTasks` holds the five tasks, on kestrel-api37 only, never live, each with its fixture and an existing dry script, and only `skill-offer`'s scripts give a `signature`.
2. (E) `MemorySuggestedAndAccepted` passes on its answer and fails on `kind=route` or `private=no`.
3. (E) `SkillDraftedAndApproved` passes on `staged=2`, `approved=2 private=yes` and `match=yes`, and fails on `approved=1` or `drafted=no`.
4. (E) `RoutineStopped` passes on `routinesOff=1 offStep=1` with `match=no`, and fails when the routine still matches.
5. (E) `MultiAppCounts` passes on its counts and fails on `linesFailed=4` (the Clock's line counted) or `removals=1`.
6. (E) `LearningCommand` opens one session with the learning switch per task and closes each, also after a failure.
7. (A) `learning-state`'s answer counts units and rows as defined, and is refused without a session (testDebug).
8. (A) `suggestion-accept`'s answer by kind, and an offer left unchanged by it (testDebug).
9. (A) `skill-draft` and `draft-approve`: their answers, and their refusal without a session or with a script that is not a dry script's (testDebug).
10. (T) `scripts\hook.ps1` accepts `-Do learning-state`, `skill-draft` and `draft-approve` and names them in its message of the accepted `-Do`s.
11. (AD) `EvaluationSessionsTest`: a session opened with its learning switch counts a verified run in its own store (`learning-state verified=1`), and the owner's `owner-check` (`usage=` included) is the same before and after.

**Owns:** `tools/eval/src/main/kotlin/dev/kestrel/eval/task/LearningTasks.kt`, `command/LearningCommand.kt`, `hook/Hooks.kt`, the new dry scripts in `tools/eval/src/main/resources/dev/kestrel/eval/scripts/`, their tests; the new fixtures under `eval/customizations/`; debug `CustomizationHooks.kt`, `CustomizationHookAnswers.kt`, `AgentScripts.kt` (loading a named dry script for the draft), their test; `scripts\hook.ps1`, `scripts\tests\Hook.Tests.ps1`; `app/src/androidTest/.../debug/EvaluationSessionsTest.kt`.

**Gate:** `scripts\gradle.ps1 :tools:eval:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `scripts\test-scripts.ps1` (T 743, 0 analysis problems, 0 line-end problems), `--stop`. Counts: E +6 (503), A +3 (1271), T +1 (743), AD +1 (648). Commit:
```
feat(eval): the learning series: memory, a drafted skill, a routine stopped and the multi-app run (plan 8H, Task 11)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

### Task 12: On kestrel-api37: the learning loop's device tests, the voice tests and the learning series

**Spec:** 18.8's row of 8H ("Green when"; "each plan's gate also exercises everything that the plan exposes"), 22.8, 22.9.1; AGENTS.md's device rules.

**Interfaces:** new `LearningStoreDeviceTest` (`dev.kestrel.app.customization`), over a database and keys of its own with the real Keystore, as `RoutineConversionDeviceTest` does, with the store's clock injected.

**Behaviours to test** (device, through `scripts\connected-test.ps1`):
1. An `EntryUsage` row written in 8E's form (bytes as an 8E build stored them) reads with no uses and no stamp, and the first record stamps it.
2. Expiry with the real rows: a learned entry stamped 60 days and 20 verified tasks before the clock's time is removed by a verified record, and "Put back" writes it again.
3. A learned skill folder is marked, removed by `removeDue` and comes back with "Put back", private.

**Steps** (the controller holds `emulator.lock`; each command after the emulator's exact check, in `H:\Code\kestrel-sp3` with `git status --short` empty; Steps 2 to 6 run inside one `try` whose `finally` puts the accessibility settings back):
- [ ] **Step 1: The device test's code.** Write `LearningStoreDeviceTest` test-first (each test shown failing against a deliberately broken store, then restored), compile (`scripts\gradle.ps1 :app:assembleDebugAndroidTest`), and commit:
  ```
  test(app): the learning loop's store on the device (plan 8H, Task 12)

  Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
  ```
  AD +3 (651).
- [ ] **Step 2: Before.** `scripts\cold-boot.ps1 -Serial emulator-5554`; `$before = Get-OwnerDataState -Serial emulator-5554`; `$a11y = Get-AccessibilitySettings -Serial emulator-5554`; `scripts\hook.ps1 -Serial emulator-5554 -Command provider-standin` and `scripts\hook.ps1 -Serial emulator-5554 -Command customization-eval -Do owner-check`, both recorded. Expected: `profile=copilot`, `credential=present`, and an `owner-check` with `usage=`.
- [ ] **Step 3: The device tests.** `scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.customization.LearningStoreDeviceTest,dev.kestrel.app.OwnerStoreGuardTest,dev.kestrel.app.customization.screen.CustomizationsScreenTest,dev.kestrel.app.conversation.screen.ConversationViewsTest,dev.kestrel.app.debug.EvaluationSessionsTest,dev.kestrel.app.agent.AgentEndToEndTest,dev.kestrel.app.conversation.ConversationScreenTest'`, `"exit: $LASTEXITCODE"`. Expected: exit 0, no failure, no `restored=yes` and no stale snapshot from the script. A failure gets its root cause before any rerun counts; a fix goes into its task's files with its failing test first.
- [ ] **Step 4: The voice tests**, which run goal rounds through the real graph and hear the spoken question after a report (Tasks 7 and 8): `scripts\voice-test.ps1 -Serial emulator-5554`, `"exit: $LASTEXITCODE"`. Expected: exit 0.
- [ ] **Step 5: The learning series.** `scripts\eval.ps1 learning --device emulator-5554`, `"exit: $LASTEXITCODE"`; then `scripts\hook.ps1 -Serial emulator-5554 -Command customization-eval -Do list`. Expected: exit 0, the five tasks passed, `sessions=0`.
- [ ] **Step 6: After.** `owner-check` and `provider-standin` again, `Compare-OwnerData -Serial emulator-5554 -Before $before -During 'plan 8H, Task 12'`, `customization-eval -Do owner-store-state` (read-only), then (in the `finally`) `Restore-AccessibilitySettings -Serial emulator-5554 $a11y`, `scripts\gradle.ps1 --stop`, `git -C H:\Code\kestrel status --short`. Expected: every hash of `owner-check` (`usage=` included) equal to Step 2's, the same profile, no message from `Compare-OwnerData`, `snapshot=none`, the main worktree clean.

**Owns:** new `app/src/androidTest/kotlin/dev/kestrel/app/customization/LearningStoreDeviceTest.kt`; fixes that Steps 3 to 5 need in the files of Tasks 1 to 11 (each with its failing test first, committed as `fix(<module>): … (plan 8H, Task 12)` with the trailer).

**Gate:** Steps 3 to 6 as expected. Counts: AD +3 (651).

### Task 13: The documents, and the plan's gate

**Spec:** 18.8 ("Each plan's gate also exercises everything that the plan exposes"; the row of 8H; "Done when" for its parts), 22.8, 22.9.2, 22.9.3, 22.9.4, 16.5.

**Documents** (one commit):
1. The spec: 22.8 rewritten to what is built, with "(plan 8H)": 22.8.1 (the memory question in its literal form, the owner's words of a command; the skill offer in fixed words, the draft after the yes, its approval as pending candidates of the origin `drafted`, no voice approval, no Edit on an offer; the voice question's order; one ledger with rejected fingerprints by kind); 22.8.2 (present means in a sent request; the courses and their causes; route lines by the apps where the run acted; a skill's success is its `SKILL.md`'s; the verified count and the stamps; the routine's faults that are its own and those that are not; the removals' records, their 30 days, and a skill folder removed only when every member is learned and due, after the command's end; the switch's reach); 22.8.3 (the units and their rows; rows where they say something; provenance per line and who asked for a memory write; the two passes of the diff; one reading of a memory item's entries); 22.6.2 (the index demotes by use and keeps every shown line in its order by name); 22.6.4 (the drafted skill as built; the owner edits `routine.json` in Kestrel's editor); 22.3.2 (`customization_usage`'s payloads, and the switch `learning-suggestions` among the operational settings); 22.3.4 (the draft's group beside the imports'); 22.3.7 (the Review tab's learning parts and the switch); 22.5.5 (`finish`'s `memory`; the `memory` tool's writes that the owner asked for are his); 22.9.1 (`owner-check`'s `usage=`, `learning-state`, `skill-draft`, `draft-approve`; `OwnerStoreGuard` around every device test); 22.10 (`GuidancePort.uses`; `:core:customization`'s `learning` package); section 11.9 (the routine offer is "Should I save this as a skill?", the model call after the yes, approval on the screen); each "Change to the design" of this plan with its reason.
2. `docs/testing.md`: `OwnerStoreGuard`, its runner builder, its snapshot file with its run's id, `owner-store-state`, `owner-store-restore` only by the same `scripts\connected-test.ps1` invocation right after Gradle's run, `-RestoreOwnerStore <id>` for the controller, and the stop on a stale snapshot, the `getUiAutomation` source check, `owner-check`'s `usage=`, `LearningStoreDeviceTest`, and `learning-state`'s answer.
3. `docs/evaluation.md`: the learning series' five tasks, their fixtures, their checks, the debug path of the draft (`skill-draft`, `draft-approve`), and `ownerHashes`' `usage`.
4. `README.md`: where it describes Customizations, the learning loop in two sentences (suggestions with Accept, Edit and Reject, a skill drafted only after the owner's yes and saved after he approves it; "May be out of date", routines that stop, removals with "Put back", and the switch).
5. AGENTS.md: the `learning` series' sentence becomes "plan 8E's route suggestion and plan 8H's memory suggestion, a skill drafted after its offer and approved through the debug hooks `skill-draft` and `draft-approve`, a routine stopped after its replay's failures and the multi-app counts"; `scripts\connected-test.ps1`'s sentence adds that it passes a run id, puts back the owner's store that its own run's dead test process left right after Gradle's run, and stops on a snapshot of another run, which only the controller restores with `-RestoreOwnerStore <id>` after checking it; the database line is unchanged.

Commit:
```
docs(plan 8H): the spec, the testing and evaluation guides, the README and AGENTS.md for the learning loop

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

**The gate** (each step's expected outcome in brackets; steps 5 to 7 run inside one `try` whose `finally` puts the accessibility settings back with `Restore-AccessibilitySettings`, after `$a11y = Get-AccessibilitySettings -Serial emulator-5554` at step 5's start):
1. The counts: G 554, C 430, U 392, P 130, K 173, A 1271, E 503, B 62, S 132, T 743, AD 651, PD 61, and the other modules as at the base [as listed, all passing].
2. `scripts\gradle.ps1 :core:agent:test :core:conversation:test :core:customization:test :core:privacy:testDebugUnitTest :app:testDebugUnitTest :tools:eval:test` and every other module's tests through `check` [0 failed].
3. `scripts\gradle.ps1 :build-logic:convention:check :repositories:check check kestrelAudit` [exit 0; "No debug classes." in the release audit, with `OwnerStoreSnapshots` and the hooks (`owner-store-restore`, `owner-store-state`, `skill-draft`, `draft-approve`) absent from the release build; the linter clean].
4. `scripts\test-scripts.ps1` [743, 0 analysis problems, 0 line-end problems].
5. On kestrel-api37, cold-booted, `Get-OwnerDataState`, `provider-standin` and `owner-check` before, then `scripts\connected-test.ps1 -Serial emulator-5554 :core:privacy:connectedDebugAndroidTest`, `scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest` and `scripts\voice-test.ps1 -Serial emulator-5554` [0 failed each; 61 and 651; no `restored=yes` and no stale snapshot], then `owner-check`, `provider-standin` and `Compare-OwnerData` [every hash equal, `usage=` included; the same profile; no message].
6. Cold-booted again, with `owner-check` and `Get-OwnerDataState` before and `owner-check` and `Compare-OwnerData` after each series (scripted model, never `--live`): `scripts\eval.ps1 suite --device emulator-5554 --customizations none`, `scripts\eval.ps1 suite --device emulator-5554 --customizations assist`, `scripts\eval.ps1 suite --device emulator-5554 --multi-turn --customizations none`, `scripts\eval.ps1 suite --device emulator-5554 --multi-turn --customizations assist`, `scripts\eval.ps1 injection --device emulator-5554`, `scripts\eval.ps1 poison --device emulator-5554` and `scripts\eval.ps1 learning --device emulator-5554` [each exit 0; the suites and both multi-turn series judged against their baselines by section 16.5's regression rule, with no drop with `none` and none with `assist`; `assist`'s `timer` sent no request; `poison` as after plan 8F in all three modes; `learning` with its five tasks passed; the owner's answers equal before and after each series], then `customization-eval -Do list` [`sessions=0`] and `-Do conversion-state` [as after plan 8F: `converted=facts,route-notes,routines`, `legacy=0,0,0,0,0`, `canaries=0`].
7. `customization-eval -Do owner-store-state` [`snapshot=none`; read-only], `provider-standin` and `Compare-OwnerData` [as before], listening off, then in the `finally` the accessibility settings put back; `scripts\gradle.ps1 --stop`, and `git -C H:\Code\kestrel status --short` [empty].

## Counts at the end

| Task | G | C | U | K | A | E | B | T | AD |
|---|---|---|---|---|---|---|---|---|---|
| Base | 525 | 425 | 329 | 172 | 1253 | 496 | 61 | 740 | 634 |
| 1 | | | +11 → 340 | | | | | | |
| 2 | +1 → 526 | +1 → 426 | +13 → 353 | +1 → 173 | | | | | |
| 3 | | | +13 → 366 | | ±0 | | | | |
| 4 | +15 → 541 | | | | | | | | |
| 5 | | | +11 → 377 | | +1 → 1254 | | | | |
| 6 | +3 → 544 | | +1 → 378 | | | | | | |
| 7 | +6 → 550 | +1 → 427 | +6 → 384 | | +3 → 1257 | | | | |
| 8 | +4 → 554 | +3 → 430 | +8 → 392 | | +1 → 1258 | | | | |
| 9 | | | | | +5 → 1263 | | | | +7 → 641 |
| 10 | | | | | +5 → 1268 | +1 → 497 | +1 → 62 | +2 → 742 | +6 → 647 |
| 11 | | | | | +3 → 1271 | +6 → 503 | | +1 → 743 | +1 → 648 |
| 12 | | | | | | | | | +3 → 651 |

P (130), S (132) and PD (61) stay; K (`:core:safety`, 172 at the base by its `@Test` methods) grows by Task 2's table test. Each task's delta is the number of its behaviours with that module's mark (an unmarked behaviour is the task's main module's: `:core:customization` for Tasks 1, 2, 3, 5, 7 and 8, `:core:agent` for Tasks 4 and 6); Task 3's migrated `learns` test keeps its count. A migrated test keeps its count; tests of removed code (8F's `RoutineMaker.offer`, its question and `offerRoutine`) go with it, and the implementer names them, so that the table's net numbers hold or the difference is explained.

## Coverage

| Requirement | Task |
|---|---|
| 18.8 row: memory entries added to the suggestions of 8E | 7, 9 |
| 18.8 row: skills added to the suggestions of 8E | 8, 9 |
| 18.8 row: `finish`'s field `memory` | 7 |
| 18.8 row: stable ids and provenance | 1, 2 |
| 18.8 row: successful use | 3, 4, 6 |
| 18.8 row: the routine's turning off | 3, 4, 9 |
| 18.8 row: the "May be out of date" counts | 3, 4, 9 |
| 18.8 row: expiry with its task count | 1, 5, 12 |
| 18.8 row: "Put back" | 5, 9, 12 |
| 18.8 row: the switch | 3, 9 |
| 18.8 green: the tests of 22.8 with the scripted model | 3, 4, 5, 7, 8, 11, 12, 13 |
| 18.8 green: the multi-app run | 3 (store), 4 (run), 11 (device series), 12, 13 |
| 18.8 "The owner": nothing needs his hands; kestrel-api37 only; the A71's parts are gaps | Global constraints, 12, 13 |
| 18.8 plans: each plan's gate exercises everything it exposes (the voice tests included); the eval dry suites unchanged | 12, 13 |
| 22.8: the loop on by default with the switch "Suggest memories, instructions and skills" | 9 |
| 22.8.1 When: after a verified `FINISHED` goal only; never after failed, unverified, stuck, stopped, cancelled or held; never after a redacted value was typed; never from a replay alone | 4, 7, 8 |
| 22.8.1 What: a memory entry from the owner's words only, at most 2 in `finish.memory`, words checked as the typing rule reads them, a contact's name from a data tool for his words | 2 (the command's words), 7 |
| 22.8.1 What: an instruction line at its second verified proposal (8E's, kept) | 7 (moved to `RouteSuggestions`, unchanged) |
| 22.8.1 What: a skill after the second verified run with one signature, `routine.json` and a drafted `SKILL.md`, one model call | 8 (offer, draft after the yes, approval) |
| 22.8.1 How: Suggestions card with Accept, Edit, Reject; one voice question after the answer; the rest on the Review tab | 7, 8, 9 |
| 22.8.1 How: Accept as Kestrel's own revision; Edit to the editor, the owner's save his own; a new file private; Reject's fingerprint never suggested again; 7 days | 2, 7, 8, 9 |
| 22.8.2 Successful use: present in a run that ended `FINISHED` and verified; in the context, arrived, or loaded; being included alone is no use | 3, 4 |
| 22.8.2 The index's order of use | 6 |
| 22.8.2 A routine's failures at its own steps; two in a row turn it off; the Review tab's sentence with Turn on again, Edit and Delete; nothing deleted | 3, 4, 9 |
| 22.8.2 Everything else only reported; counts by the agent's own course; route lines by the app where a step acted; a skill loaded or started; an entry or instruction present | 3, 4 |
| 22.8.2 "May be out of date" after 3 such runs, with Edit, Delete and Keep; Keep resets | 3, 9 |
| 22.8.2 No count for a run that ended outside the agent's course (provider, network, rate limit, no profile, stop, cancel, touch, lock, call, limit's pause, Kestrel's screen, hand-over, test mode) | 4 |
| 22.8.2 Expiry: learned items, 60 days and 20 verified tasks; removed by Kestrel's own revision, listed with "Put back"; the owner's never expire | 1, 5, 9, 12 |
| 22.8.2 Tests: the multi-app run; a routine turned off after two failures and not after one and a success; a provider's error counts nothing; the count reaches 3 and Keep resets it; expiry needs both | 3, 4, 5, 11, 12 |
| 22.8.3 Each entry and line a stable random id in `customization_usage`, with provenance, uses, last use and failed runs, encrypted; the file holds no ids | 1, 2 (decision 2 for instructions files) |
| 22.8.3 A new revision mapped by the line diff: unchanged keeps, a paired change keeps and becomes the owner's when he made it, a new entry a new id | 2 |
| 22.8.3 A skill and a routine are items with their own ids | 1, 3 |
| 22.8.3 The loop off for the evaluation's commands; the debug switch for one session | 3, 11 |
| 22.3.2 `customization_usage`'s payload; the switch among the operational settings outside the key; no schema change | 1, 9 |
| 22.3.4 Pending candidates and approval by compare and set, for the drafted skill too | 8, 9 |
| 22.3.7 The Review tab: suggestions, removals with "Put back", the items that may be out of date | 9 |
| 22.5.5 The `memory` tool's writes that the owner asked for are his | 2 (decision 21) |
| 22.6.4 The drafted `SKILL.md` that the owner reads before it is saved | 8, 9 |
| 22.9.1 The owner's state unchanged by the evaluation and the device tests, by hashes | 10, 11, 12, 13 |
| 22.10 `GuidancePort`'s reports; the learning loop's rules in `:core:customization` | 3 |
| 11.9 The offer before the model call; save after the owner's yes | 8 |
| D49 | 3, 4, 5, 9 |
| Note 1 (identities) | 3 (decision 1) |
| Note 2 (use events; a skill's last successful use) | 4 (decisions 7, 11) |
| Note 3 (index order) | 6 (decision 12) |
| Note 4 (turning a routine off: a usage row) | 3 (decision 9) |
| Note 5 (the offer counts in the pin's context; the drafted `SKILL.md` saved where the routine is; private, `Origin.Kestrel`) | 8 (decision 15) |
| Added list: the `getUiAutomation` source check | 10 (decision 20) |
| AGENTS.md: the database stays at version 6; the `learning` series' and `connected-test.ps1`'s sentences | Dependencies, 13 |

## Left open

- The A71's parts (the learning series and the device tests there) are known gaps of 1.2.0.
- The live learning series is not planned: 22.8's rules act on the store and the run's own reports, which the scripted model drives exactly; plan 8I's live series run with the loop off (evaluation sessions without the switch).

## Found in the spec, and how this plan handles it

- **22.6.2 against note 3.** The spec sorts the index by name for the caches and demotes the least recently used; note 3 read "ordering by last successful use" as replacing the sort. The plan keeps the spec's order by name and lets use decide only the demotions (decision 12).
- **22.8.3's "each line of an instructions file".** A run's presence is per file, so per-line counts of prose only repeat the file's; the plan gives route lines their own identity and the file one unit for its own text (decision 2), and Task 13 writes it into 22.8.3.
- **22.8.1's example question.** "Should I remember that Ana is Ana Petrović?" paraphrases the line, which plan 8E's rule forbids for a question whose yes writes the text; the plan asks the literal memory question (decision 13).
- **22.6.4's two clauses and 11.9's order.** "When the owner accepts the offer … Kestrel also writes a `SKILL.md`" and "which the owner reads … before he accepts" are both met by two steps: the offer in fixed words, the draft after his yes, and his approval of the draft as pending candidates (decision 15), which keeps 11.9's order (offer, one model call, read-back, save after yes). 22.8.1's "Accept, Edit and Reject per suggestion" becomes "Draft it" and "Reject" for an offer, which has no text to edit yet.
- **22.8.2's "its own revision without it" for a skill.** A skill is a folder of items; the plan removes it by the store's deletion primitive inside the folder's lock, after the command's end, only when every member is learned and due, and keeps its bytes in the removal record for "Put back" (decision 18).
- **22.8's "learned" and 22.5.5's `memory` tool.** The spec does not say whose an entry is when the agent writes it with the owner's yes; the plan makes it his when his command asked for a memory write, by a verb in a command position that the run's allowance reads (`REMEMBERING`), and learned otherwise (decision 21).
- **The switch's reach and a removal's lifetime** are not in the spec; decisions 17 and 18 fix them.
- **"Verified tasks" for expiry** do not say whether a routine's replay counts; it has no completion check, so it does not (decision 10).
- **Device tests in the owner's context** already wrote 8E's and 8F's counts into the owner's store; 8H would add uses, expiry and routines turned off, so the plan guards the owner's store around every device test (decision 19).

## Changes after review 1

The review of round 1 (`.superpowers\sdd\review-plan-8h-1.md`, "Ready after fixes", Critical 0, Important 13, Minor 17) and how this text answers it; the controller's decisions are marked.

| Finding | Fix |
|---|---|
| I1 (draft before consent) | Controller's decision: decision 15 rewritten: the offer in fixed words with no model call; the one `draft_skill` call after the owner's yes; the draft staged as pending candidates of `Origin.Drafted`, saved only by his approval through the review's compare and set. Task 8 behaviours 4, 5, 13 to 16; the global constraint "No model call without the owner's consent". |
| I2 (where and when the draft runs) | Controller's decision: the offer is made in `TaskRun.finish` through `learning.offerSkill`, only in `FULL` (`NoLearning` makes none in `COUNTS` and `OFF`), and reaches `TaskReport.suggestions` whatever `asksAfterReport` is; the draft runs on the yes (`GoalRunner` by voice, `SkillDrafting` on the screen); "tagged test task" is gone; the evaluation drafts through the debug-only hooks `skill-draft` and `draft-approve` (Task 11), with no production switch. Task 8 behaviours 4 and 15. |
| I3 (no spoken approval) | Controller's decision: by voice the yes only starts the draft; approving it needs the screen, and no spoken answer saves it (decisions 15 and 16; Task 8 behaviour 13). |
| I4 (overlap by name) | `draft` checks against every approved routine, refusing an equal name and any overlapping phrasing; the approval of a drafted `routine.json` checks again (`ChangeResult.Overlaps`). Task 8 behaviours 2 and 10. |
| I5 (expiry of an owner's member) | A folder is marked only when every active member is learned and due (decision 18; Task 5 behaviours 4 and 5). |
| I6 (`memory` tool's provenance) | Controller's decision: decision 21: the run's own record sets `MemorySource` (round 2 replaced its first form, `MemoryVerbs`, by the allowance's `REMEMBERING`: see "Changes after review 2") on `add` and `change`; `OWNER_ASKED` is the owner's and never expires, `MODEL_PROPOSED` is learned. Task 2 behaviours 8 and 14. |
| I7 (provenance per commit; seeded rows) | Controller's decision: per line: `LineOrigin.All` or `ByLine` with `LineSeed`s; `UseRows.follow` is the one row maker; the conversion and the route Accept pass seeds and write no row after the commit (decision 4; Task 2 behaviours 12 and 13; their files owned). |
| I8 (callers and gates) | The global constraint "Every caller moves with its signature"; Tasks 1 to 3 own the named callers (`ConversionState`, `CustomizationStore`, `OwnerCanaries`, the `:app` tests, `RoutineConversionDeviceTest`, `EvaluationSessionsTest`); every gate that touches a shared signature runs `:app:testDebugUnitTest :app:assembleDebugAndroidTest` (Tasks 1 to 8). |
| I9 (bounded run's end) | Decision 23: one transaction, no folder I/O, a 5 s bound; due folders are only marked and `LearningUpkeep` removes them after the command's end (decision 18; Task 4 behaviour 15; Task 5 behaviours 4, 11 and 12). |
| I10 (replay's sites) | Decision 9: `ReplayFault` covers every site (`NO_APP`, `DECLINED` added; `CheckFailed` and `Refused` without a rule are the routine's own), mapped in one exhaustive `ReplayFault.of`; a cancellation is `NotCounted`. Task 4 behaviours 11 and 12 name every site. |
| I11 (`OwnerStoreRule`) | Decision 19: `OwnerStoreGuard` applied to every class by a runner builder; a snapshot file survives the process; a 30 s wait for running rounds (round 2 changed who restores a leftover: see "Changes after review 2"). Task 10 behaviours 4, 7 to 12, 14 and 15. |
| I12 (one suggestion lifecycle) | Controller's decision: decision 22: `WaitingSuggestions` with `SuggestionKindRules`; Task 7 behaviour 12, Task 8 behaviour 12. |
| I13 (one reading of memory entries) | Controller's decision: decision 24: `EntryUse.index` is the position in `MemoryFile.entries`, `ItemLines` reads through `MemoryFiles`, and the fingerprint is the canonical `EntryText.line`. Task 1 behaviours 6 and 11, Task 3 behaviour 13. |
| M1 | One order, memory, routes, skill offer, in decision 16, `TaskReport.suggestions` (Task 7 behaviour 6) and Task 8 behaviour 4. |
| M2 | Decision 2's wording; the file unit's row is an `ItemUsage`. |
| M3 | `ItemUsage` stores its failed runs as `strikes`, as `EntryUsage` does (Task 1; the global constraint on one word). |
| M4 | `learning-state` defines units and rows (Task 11). |
| M5 | The `learning-routine` fixture's first step acts on the screen; no dry script but `skill-offer`'s gives a `signature` (Task 11, behaviour 1). |
| M6 | Decision 25: the owner edits `routine.json` in Kestrel's editor; decision 15 no longer calls it Kestrel's alone. |
| M7 | `CallRule` is in `StepNote.kt` (Dependencies, Task 7). |
| M8 | The gate's steps 5 to 7, and Task 12's Steps 2 to 6, run inside one `try` with the accessibility settings put back in its `finally`. |
| M9 | `RunUse.files` holds instructions files only; a memory file's present entries are `EntryUse`s (decision 7; Task 4 behaviour 7). |
| M10 | The source check reads every `androidTest` source set and `:devicetest` (decision 20; Task 10 behaviour 1). |
| M11 | Task 7 behaviours 15 and 16. |
| M12 | Decision 12 and Task 6 behaviour 2: full and name-only lines interleaved in the order by name. |
| M13 | The removal record keeps the ignored documents; the plain copies' sentence; "Put back" keeps the ignored versions (decision 18; Task 5 behaviour 9; Task 9's texts). |
| M14 | Task 3's `learns` test migrates (A ±0). |
| M15 | An offer at the first verified run at or past `OFFER_AT` when none waits, none was rejected and no skill was made (decision 15; Task 8 behaviour 7). |
| M16 | Task 10 behaviour 3. |
| M17 | `scripts\voice-test.ps1` in Task 12 (Step 4) and the gate's step 5. |
| The review's note on removal records | A record also goes when the owner deletes the item at its path or puts it back (decision 18; Task 5 behaviour 10). |

## Changes after review 2

The review of round 2 (`.superpowers\sdd\review-plan-8h-2.md`, "Ready after fixes", Critical 0, Important 2, Minor 9) and how this text answers it; the controller's decisions are marked.

| Finding | Fix |
|---|---|
| N1 (`MemoryVerbs` is a guess) | Controller's decision, the reviewer's rule as proposed: decision 21 rewritten: `Category.REMEMBERING("remembering")`, not in `CARRIES`, granted by `TaskAllowance.from` only for a memory verb in a command position with the listed exclusions; steering can grant it, an answer to the model's question never does; `MemorySteps` sets `OWNER_ASKED` exactly when the run's allowance allows it. `MemoryVerbs` is gone, and `LocalRequests` is no longer changed. Languages: English and Serbian, the ones that `TaskAllowance` handles at HEAD (Serbian in Latin and, through `Normalizer`, in Cyrillic). Task 2: interfaces, decision, behaviour 14 (K, the phrase table in `TaskAllowanceTest` with the misreadings), behaviour 15 (G, steering and answers), owned files and gate; `:core:safety` joins the counts (K 172 → 173). |
| N2 (a leftover snapshot overwrites newer data) | Controller's decision, the reviewer's fix: decision 19 and Task 10: the snapshot carries its run's id (`kestrelRunId`); only the same `connected-test.ps1` invocation restores it, right after Gradle's run; anywhere else a leftover stops the run and changes nothing (`restored=stale`, the builder's failure, the script's stop before Gradle); `-RestoreOwnerStore <id>` for the controller; the checks use the read-only `owner-store-state` (Task 12 Step 6, gate step 7). Task 10 behaviours 4, 5, 8 to 10, 14 and 15. |
| m1 | Decision 22: the kind's prefix is part of the hash input; Task 7 behaviour 12 reworded. |
| m2 | Decision 9: an `Ended` (test mode, a declined confirmation) or a cancellation during a replay gives `NotCounted` on `Agent.end`'s path; `ReplayFault` keeps only faults that have an outcome (`DECLINED` removed). Task 4 behaviour 12. |
| m3 | Decision 19 and Task 10: the guard uses the process's one `KestrelDatabase` instance and builds no `AppGraph`. |
| m4 | Decision 23 and Task 4: the recording runs in a child coroutine of `Agent`'s scope, awaited with `withTimeoutOrNull`; behaviour 15 tests a recorder that never returns. |
| m5 | Decision 15 and Task 8: the draft's model is the offer's conversation's model choice (D36), the offer records the conversation's id, `taskId` is `skill-draft-<offer id>`, the call is logged and counted in the month's spending, and no turn's footer counts it. |
| m6 | Task 2: a `LineSeed`'s key is the form that `ItemLines` fingerprints. |
| m7 | Decision 15 and Task 8 behaviour 8: a free slug also skips pending candidates, the folder's recorded documents and ignored new paths. |
| m8 | Decision 17: the owner's own answers to waiting suggestions, "Draft it" included, work with the switch off; Task 8 behaviour 16. |
| m9 | Task 8's stored shape: `made` keeps the newest 200 signatures. |

## Changes after the whole-plan review

The whole-plan review of the built plan (`.superpowers\sdd\ledger\plan-8h.md`, "Fix first", two Minors) and how the code answers it.

| Finding | Fix |
|---|---|
| Two rules for the section "Routes" | `RouteLines` is the one rule of the section, and it reads and writes only the body after the front matter (`FrontMatter.parts`, the fences' one rule, whose body is `FrontMatter.read`'s); a writer puts the front matter back byte for byte. `ItemLines`, expiry, "Put back", Accept and Edit all use it, so a YAML comment `## Routes` in the front matter is no heading for any of them. Tests: `ItemLinesTest`, `ExpiryTest`, `RemovalsTest` and `SuggestionDeskTest`, each with `## Routes` in the front matter. |
| Package cycles in `:core:customization` (Task 5's M2, half fixed before) | The store offers only general primitives: `StoreWrite.stage` (one pending candidate of a group from an origin, the one rule of an import's file and a drafted file) and `CandidateGroupSteps`, the steps of whoever staged a group, which the store runs in the same transaction after an approval's commit and after a drop. The controller's decision: the store takes them as a required constructor parameter (no default, no service lookup), `AppGraph` and the debug stores pass `LearningGroupSteps.all`, the tests build their stores through the test fixtures' `testStore`, and a store without the steps that a group's origin needs (`Origin.needsGroupSteps`) refuses its approval and its drop loudly, before it writes anything. The learning loop owns the drafted skill's policy (`learning/DraftedSkills.kt`: the staging after the offer, with the fingerprint that names the group, and `DraftedSkillSteps`, the "made" list on approval and the rejection on "Drop this draft"). `SuggestionDesk`, `SuggestionEdit`, `SuggestionEditing` and `RouteSuggestions` moved to `learning`, so `routes` holds only `RouteLines`. `PackageDependenciesTest` fails when a source of `store` or `routes` names `learning`. |
