# The Transcript's Events and Their Store (Plan 8A of Sub-project 8) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every task run tells the conversation what happened, as ordered events with run, request and call ids, so that the transcript of section 22.2 of the main spec can be shown and explained from the store alone: each run's start and exact input (`RunInput`), each request and response with its usage counted once, each safety decision, each result as it was sent, Kestrel's own messages to the model, and each run's end. The model's own fields are redacted before an event leaves the run. The conversation stores each event encrypted in the new table `turn_events` of database version 5, numbered by one sequence per conversation, within bounds per event and per conversation, and deletes the events with their conversation. Plan 8A ends with the data stored and tested on the JVM and on kestrel-api37; the screen that shows it is plan 8B's.

**Architecture:** `:core:providers` gives each response its plain reasoning summary (`ChatResponse.reasoningSummary`). `:core:agent` owns the run's events (`TurnEvent` and its parts in the new package `dev.kestrel.agent.transcript`), the redaction of the model's fields (`ModelOutput`), and the class that emits them from the loop (`RunEvents`, beside `RunTrace`); `GoalPort` gains `event` and `lastEvents`. `:core:conversation` wraps each run event or record line as a `TranscriptEvent`, encodes it into a small summary and Deflate-compressed details within the bounds (`TranscriptCodec`), and stores it through the port `TranscriptArchive` (`TranscriptStore`); the engine queues the events of the open conversation in their order, and its writer appends them one batch at a time, only after a save of their conversation succeeded. `:core:privacy` adds `turn_events` with a foreign key to `conversations` that deletes a conversation's events in the same statement (`ON DELETE CASCADE`), its DAO, which numbers the events and keeps each conversation's details under 32 MB in one transaction, and `TurnEventArchiveStore`, which encrypts `summary` and `details` under the key `kestrel.conversations`. `:app` adapts the port (`RoomTranscriptArchive`), wires the store into the engine, and adds the debug hook `conversation-control do=transcript-check`, which `:tools:eval`'s `resume-after-death` reads after a real restart.

**Tech Stack:** Kotlin 2.4.21 on Android (minSdk 33, target 37), Room 2.8.5 with KSP 2.3.13, kotlinx.serialization 1.13.0, kotlinx.coroutines 1.11.0 with `kotlinx-coroutines-test`, `java.util.zip` (Deflate), JUnit 4.13.2 and AndroidX Test (`MigrationTestHelper`), Jetpack Compose's test rule, PowerShell 7.3, Pester 6.2.0.

## Amendment of 2026-11-30, after the reviews of Tasks 2 and 3

Task 2 was fixed after its review (`c507f606`; `:core:agent` 390 after it). Its code at that commit, not its text in this plan, is the base of Tasks 4 to 7, whose texts below are amended to match it:

- **Every stored kind is a fixed word** (`FixedWords` in `dev.kestrel.agent.transcript`): each enum of the package has `wire` and `@Serializable(with = X.Words::class)`, and the kinds of other modules are stored through `EndReasonWords`, `StopReasonWords`, `InvalidKindWords` and `ModelRoleWords`. So Task 4's `TurnSummary.end` is `@Serializable(with = EndReasonWords::class) EndReason?`, `TurnSummary.of` stores `run.failure.wire` and `run.kind.wire`, and Task 4's own stored kinds follow the same rule: `OwnerLineKind` and `KestrelLineKind` have `wire` and `Words`, and `OwnerLine.channel` is stored through `InputChannelWords`; `TranscriptCodecTest` gains `theLinesAndTheSummaryStoreTheirKindsByFixedWords` (Task 4 + 13 instead of + 12).
- **`RequestFailures` is the enum `RequestFailure`** (`of(ProviderError)`, `CANCELLED`, `wire`), and `RequestFailed.failure` is a `RequestFailure`. Task 6's `RunEvents.requestFailed` takes a `RequestFailure`, and its imports and tests name the enum.
- **`RunInput.CONTEXT_SEPARATOR` is gone**: `InputPart.context(parts)` is the one rule that joins a context's parts, and `RunContext.of(parts)` builds the run's context; Task 6 builds it only through `TaskText.context`, as before.
- `CallStatus.atEnd` is exhaustive (`HAND_OVER_EXPIRED` gives `CANCELLED`, `AGENT_FREE` gives `REFUSED`), and `ResponseReceived.hidden` is set only when a value was replaced; Tasks 4 to 7 use both as they are.
- **Counts:** `:core:agent` 390 before Task 4 (405 at the end); `:core:conversation` 332 after Task 4, 340 after Task 5 and 342 after Task 6. Task 3 is being fixed after its review with more `:core:privacy` device tests, so `:core:privacy`'s counts after Task 3 are those that the controller measures at the start of Task 4 (`.superpowers\sdd\task-8a-3-report.md` gives them once the fix is in).

The texts of Tasks 2 and 3 below are as they were written; their commits are the truth.

## Amendment of 2026-11-30, during Task 5

Two faults of Task 5's text were found when its Step 5 ran; the controller decided the fixes, and Task 5's commit is the truth:

- **The end of a batch never saves the conversation.** As written, Step 4's `Message.BatchEnded` called `persist()`, which saved at once whenever `SaveFailed` had set `dirty`; while the store's saves kept failing, the save, its held batch and the end of that batch followed each other without end, so `aFailedSaveKeepsItsEventsForTheNextSaveInTheirOrder` never ended. The engine's `persist(step: Boolean = true)` now saves only at a step of the loop; the end of a batch calls `persist(step = false)`, which only sends the next waiting batch. A conversation whose save failed keeps its events waiting, with no try counted, until its next save, which the next step or the run's end triggers as usual. That test now scripts `finish(2)`, checks that the run ended `FINISHED` while its events waited, and that nothing more is tried before the next step.
- **`finish(2)` after `say`.** In `aBatchThatCouldNotBeStoredGoesAgainBeforeTheNewerEventsAndTheGoalGoesOn`, `say` is step 1 and the SMS step 2, so the script's `finish` names step 2 (it named step 1, which ended the run `FAILED_BY_MODEL`).
- Smaller corrections: `AppGraph.kt` imports `RoomTranscriptArchive`, and `AppGraphTest`'s new test stands before the comment of plan 7C's test, not between it and its test.

## Amendment of 2026-11-30, after the review of Task 4

Task 4 was fixed after its review; its fix commit is the truth for Tasks 6 and 7:

- **`TurnSummary`** is in its own file (`transcript/TurnSummary.kt`), and each field has one meaning. A record's line has `ownerLine` or `kestrelLine` and `channel`; a request's failure is `failure` (`RequestFailure`), a message's kind is `message` (`MessageKind`) and its step `afterStep`; `text` is only ever text to show (a `MessageSent`'s text, never its kind). A run's start has `provider`, `lightweight` and `versatile` (`model` is a request's model only); a run's end has `steps`, `requests` and `handedToAgent` (`step` is a step's number only); a response has `stop`, `usd`, `costEstimated`, `cachedTokens` and `tokensEstimated`; a decision has `category` and `answer`. So Task 7's `TranscriptEventsTest` reads the re-prompt as `map { it.summary!!.message }` == `listOf(MessageKind.REPROMPT)`, not through `text`.
- **`PendingEvent(conversation, command, event, atWall)`**: `record` is `command`, and `order` and `tries` are gone from it; the engine's queue wraps it in its private `QueuedEvent(event, order, tries)`. `TranscriptRow` and `TranscriptSummaryRead` name the time `atWall`, as `PendingEvent` and `EventSummary` do (`:core:privacy`'s released `at_millis` column and `PlainTurnEvent.atMillis` stay).
- **The cut** shortens every text of an event past its bounds to one length, the longest that fits, found by a binary search over the lengths, never inside a surrogate pair; an event that does not fit with its texts cut to 64 characters is too large to keep. Spec 22.2.3 says so.
- **Counts:** `:core:conversation` 343 after Task 4's fix (`TranscriptCodecTest` 9), so 345 after Task 6 (Task 6's + 2).

## Amendment of 2026-12-01, after the whole-plan review

The fix round of the whole-plan review (`.superpowers\sdd\review-8a-whole.md`: I1, I2, M1 to M7) changed the code of Tasks 1 to 6; its commits are the truth, and the texts of the tasks below are as they were written:

- **A question that a run's end interrupts (I1).** `DecisionAnswer` has `CANCELLED` (`cancelled`): the run ended while its question showed. `RunEvents.asking(category, question)`, which `TaskRun.confirm` calls before it waits, keeps the question on the open call, `decided` clears it, and `close` emits, in one `lastEvents` batch and in this order, the open question's `CallDecided(CONFIRM, cancelled)`, the open call's `ResultSent` and its reply's other calls, the open request's `RequestFailed(cancelled)`, and `RunEnded`. Task 6's `aCancelledStepIsClosedAsCancelledAndItsRunEnds` asserts that decision, with its call, category and question, directly before `ResultSent(cancelled)` and `RunEnded(cancelled)`, instead of no `CallDecided`; `TurnEventTest` pins `cancelled`. Spec 22.2.2 says so.
- **The transcript's queue (I2, M1, M6).** `TranscriptQueue` (`dev.kestrel.conversation.transcript`, with `TranscriptQueueTest`) owns the events on their way to the store: the loop `add`s them and `take`s them for the write after each step's save; the writer reports each save (`saved`, `saveFailed`) and `write`s them. The writer keeps each conversation's unstored events in their order: while the open conversation's last save failed they wait without a try and go right after its next successful save, in the same writer pass, and a save of another conversation as open, or a failed closing save, ends that wait; a failed append goes again with the next write before that conversation's newer events, at most `TranscriptQueue.MAX_TRIES` (3) tries. The engine lost Task 5's `QueuedEvent`, `BatchEnded`, `awaitingSave`, `inFlight`, the writer's `failedSaves`, `persist(step)` (the amendment of Task 5 above), `dropTaken` and `MAX_EVENT_TRIES`; any number of writes may carry events, because the writer keeps each conversation's order. Each append holds one conversation in a transaction of its own: `TranscriptStore.append(conversation, events)`, `TranscriptArchive.append(conversation, rows, limit)`, `TurnEventArchiveStore.append(conversation, events, limit)` and `TurnEventDao.append(conversation, rows, limit)` return null and store nothing when the conversation does not exist, checked in the append's transaction, so that the waiting events of a conversation that any deletion took (one conversation, "Delete all past conversations", the purge, "delete history" by voice or on the page) go with it, without a report; the foreign key stays. Tests: `TranscriptQueueTest` 8; `TranscriptStoreTest` + 1; `ConversationEngineTest` + 2 (`anAppendThatKeepsFailingIsGivenUpAndTheGoalGoesOn`, `theWaitingEventsOfADeletedConversationGoWithItAndNeverCostTheNextOnes`); `TurnEventArchiveStoreTest` + 1; `KestrelDatabaseTest`, `PrivacyStoreTest` and `RoomTranscriptArchiveTest` append per conversation, and a failed append is shown by a repeated id instead of a missing conversation.
- **The cut's test (M2).** `TranscriptCodecTest.manyMediumTextsAreCutToTheLongestLengthThatFitsInAFewEncodings` has no wall-clock limit: it counts the encodings (at most log2 of the longest text plus 2) through the codec's internal `encode(event, compress)` and checks that the chosen length fits and that length plus one does not.
- **Keys of the arguments (M3).** `ModelOutput.arguments` redacts each object's key as it redacts values, for the transcript and the activity log alike (`ModelOutputTest` + 1).
- **A reply's other calls (M4).** `RunEvents.calling` takes the reply's other calls; `resultSent` and `close` emit them as not run, by the rule that `otherResult` uses (`TurnEventsTest` + 1).
- **The run's time (M5).** `RunEnded.millis` is now `workMillis`, the run's working time from `Limits` (the waits for the owner left out, as the limits and the footer count it), beside `elapsedMillis`, the time from its start to its end; `TurnSummary.millis` of a run's end is its working time (`TurnEventsTest` + 1). Events that earlier builds of this plan stored on kestrel-api37 keep their summaries, and their `run-ended` details no longer decode.
- **Task 1's minors (M7).** The Responses adapter gives `ReplyBuilder.summary` each part of the reasoning, by item and part from the deltas or from the items, and its estimate counts the texts without separators; Gemini gives each thought part, by the rule that keeps its raw parts; `ReplyBuilder`'s `plainReasoning` stands beside `parts` with its KDoc; `ChatResponse.toString` prints `reasoningSummaryLength=` (`ResponsesAdapterTest` + 1, `GeminiAdapterTest` + 1).
- **Counts after the fix round:** `:core:providers` 463, `:core:agent` 408, `:core:conversation` 356, `:core:privacy` JVM 119; the device classes keep their counts.

## The order of the plans, and the files that they share

Plan 8.0 (`376c845e`) wrote sub-project 8 into the main spec. Plan 8A comes first; plan 8G (agent-first routing) may run beside it, and plan 8C may start beside it but merges its database task (version 6) only after this plan's Task 3 (main spec 18.8). What each touches that this plan touches too:

- **Plan 8G** (`c854c9cb`) works in `:core:commands`, the Orchestrator, `CardDesk`, the listening page and the voice evaluation. It shares two files with this plan, and no other:
  - `app/src/main/kotlin/dev/kestrel/app/AppGraph.kt`: this plan's Task 5 adds the lazy property `conversationTranscript` before `conversationRetention`, the engine's argument `transcript =` and one import; 8G's Task 5 changes the construction of `Listening` (`offers`, `noteOffer`) and its imports, and its Task 6 adds `.also(::followOffers)`, `otherAudio`, `followOffers` and imports.
  - `docs/superpowers/specs/2026-11-12-kestrel-design.md`: this plan changes 22.2.2 (Task 2), 22.2.3 (Task 4) and the bullet before `## 20. Risks and open questions` (Task 7); 8G changes 9.7, 16.4, 22.7.3 and Appendix A's map of tests, and adds no bullet to 19.1.

  The hunks lie apart, so either order applies, but `git add <path>` stages a whole file. So the two plans never hold uncommitted changes to a shared file at the same time: the plan that changes it first commits it, and the other plan, before it changes the file, reads every text that it replaces there again (the check of "Before you start"). A task whose shared file shows changes that are not its own stops and asks the controller.
- **Plan 8C** adds the store of customizations in version 6, `GuidancePort`, `GuidanceArrived` and `RunInput`'s references and standing block (see "Not in this plan"). Its migration is 5 → 6, so it rebases its database task onto this plan's Task 3, and its `6.json` is frozen beside this plan's `5.json`.
- **Documents.** This plan changes the main spec's sections 22.2.2 (Task 2), 22.2.3 (Task 4) and 19.1 (Task 7), sub-project 7's design 9.2 (Task 5) and AGENTS.md's database bullet (Task 5).
- **kestrel-api37 between Task 3, Step 3 and Task 5, Step 10.** From the moment that Task 3, Step 3 sets `VERSION = 5` until Task 5, Step 10 has installed Kestrel with the owner-data checks, no agent installs any build on kestrel-api37: not this plan's (its device steps in that window run only `:core:privacy`'s library tests, which never install Kestrel), and not 8G's (`scripts\install.ps1`, `scripts\command-test.ps1`, `scripts\voice-test.ps1`, an `:app` connected test or `scripts\eval.ps1`), which run before Task 3, Step 3 or after Task 5, Step 10. A build installed in that window would move the owner's database to version 5 without the checks, or, before Task 3, Step 6 froze `5.json`, to a schema that could still change, which no later build could open. The controller tells 8G's controller the same before Task 3 starts. After Task 5, Step 10, 8G's builds must contain this plan's Task 3: on the same branch they do; in another worktree, 8G merges it first (Task 5, Step 9).

## The A71

The A71 (`R58N66RVD7Z`) is away while this plan is written and built, and no step of this plan uses it (main spec 18.8: "the A71 is away, so every device step runs on kestrel-api37 only"). Its database moves to version 5 at the first install of a build with this plan's Task 3 there (AGENTS.md, Task 5).

## Global Constraints

- Package and application ID `dev.kestrel`; licence GPL-3.0-or-later. No new library: Deflate is `java.util.zip`. Nothing new leaves the phone: the transcript lives in Kestrel's encrypted database and is never exported, indexed, put into a prompt or written to Android's log (main spec 22.2.3).
- The owner's hard rule (AGENTS.md): no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. A step that would patch a symptom at the nearest line is a fault of the plan: stop and ask the controller.
- The direction of dependencies (D50, main spec 22.10): `:core:agent` depends on none of the new code; `:core:conversation` depends on `:core:agent`; `:core:privacy` knows only bytes; `:app` wires them. No module gains a dependency.
- Privacy of every new type: `toString` prints only kinds, ids, lengths and counts (main spec 13.5 and 22.2.2). No test, hook, script or report prints an event's text; the hook `transcript-check` answers kinds and counts only. Never print, log or write into a result the owner's words, screen text, a prompt, a reply or a value of `corpus\owner\a71-config.json`.
- Every text in an event was redacted exactly once: a text that Kestrel prepared for a request when it entered the run's messages (section 11.2), so it is stored as it is; the safety check's sentences, which no request carries, once in `RunEvents`; the model's own fields once in `ModelOutput`. The provider's history keeps the model's messages untouched.
- Kestrel's database: version 5 is this plan's. A released version never changes, and the builder never gets a destructive fallback (design 9.2 of sub-project 7, AGENTS.md). Room writes `core/privacy/schemas/dev.kestrel.privacy.db.KestrelDatabase/5.json` when it compiles `:core:privacy`; commit it as Room wrote it, and its frozen copy byte for byte. Task 5's install releases it on kestrel-api37.
- Device steps on kestrel-api37 start with the emulator's exact check, written without the word throw: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }`. If it fails, or no emulator runs, start it with `scripts\start-emulator.ps1` (without `-Window`), check the serial that it prints, and use that serial. Never use the AVD `zoran`, the S23+ or the A71.
- kestrel-api37 holds the owner's own Google account and Kestrel's Copilot profile: no step uninstalls Kestrel there, clears its data, or signs an account in or out. `scripts\connected-test.ps1` and `scripts\eval.ps1` compare the accounts and the profiles themselves; every other device step compares them with `Get-OwnerDataState` and `Compare-OwnerData` (`scripts\lib\DeviceGuard.ps1`). Close kestrel-api37 only with `scripts\stop-emulator.ps1` or `scripts\cold-boot.ps1`. The device tests of this plan make their own conversations, end every text that they type with `TypedTests`' marker, and delete them (`TypedTests.finish`); a test that reads the transcript reads only its own conversation's.
- The controller holds `.superpowers\sdd\emulator.lock` for each task that uses the emulator. Only one Gradle build at a time: when agents run in parallel, take `H:\Code\kestrel\.superpowers\sdd\gradle.lock` before each Gradle command and do not run `scripts\gradle.ps1 --stop` beside another Gradle user; otherwise each task that builds ends with `scripts\gradle.ps1 --stop`.
- Run Gradle only through `scripts\gradle.ps1`. Install only through `scripts\install.ps1`. Run device tests only through `scripts\connected-test.ps1`, and the suites only through `scripts\eval.ps1` (dry: the scripted model; no `--live` in this plan). No step places a call or answers "yes, call". After a change of a script, run `scripts\test-scripts.ps1`.
- The JVM tests run on CI's Ubuntu too: no JVM test needs Windows, a device or a network, and none depends on the machine's time zone. The repository uses LF line endings.
- This plan is `docs/superpowers/plans/2026-11-30-sp8a-transcript-events.md`. A plan is frozen once committed; a later difference goes into `.superpowers/sdd/progress.md`, under "## Plan 8A".
- Every commit adds its files by their paths and its message ends with the line `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`. Never push, amend or rebase.

Code comments name this plan "plan 8A" and the sections of the main spec "spec 22.2.2" and so on; the design of sub-project 7 is "design 9.2 of sub-project 7".

## Before you start

- **The base.** `sp3` at `586ef583` (the last commit of code before plan 8G's and this plan's documents) or a later commit that holds no change of this plan's files; the worktree is `H:\Code\kestrel-sp3`. Before each task, check that every text that the task replaces exists, and exists once, in its file as the earlier tasks left it, and run `git status --short`. The worktree may hold other agents' uncommitted files: if a file that the task changes shows changes that are not the task's own, stop and ask the controller (for the files shared with plan 8G, see "The order of the plans").
- **kestrel-api37's window.** From Task 3, Step 3 until Task 5, Step 10, no build is installed on kestrel-api37 by any agent; Task 5, Step 10 needs a worktree without uncommitted files (see "The order of the plans").
- **The counts at `586ef583`**, by the `@Test` annotations of each source set at the commit (`git show 586ef583:<file>`, so that another agent's uncommitted tests do not count), and Pester's discovery in PowerShell 7 (`Invoke-Pester` with `Run.SkipRun`). `978008d3..586ef583` added `:core:commands` 1, `:core:screen` 1, `:app` JVM 7 and `:app` device 1 to the counts at `376c845e`; plan 8G's commits beside this plan may add more:

| Source set | Count at `586ef583` | Named below |
|---|---|---|
| `:app` JVM (`app/src/test` 839 + `app/src/testDebug` 121) | 960 | A₀ |
| `:app` device (`app/src/androidTest`) | 524 | AD₀ |
| `:core:agent` | 377 | G₀ |
| `:core:conversation` | 319 | C₀ |
| `:core:privacy` JVM | 112 | P₀ |
| `:core:privacy` device | 39 | PD₀ |
| `:core:providers` | 456 | R₀ |
| `:tools:eval` | 389 | E₀ |
| Pester (`scripts\tests`, PowerShell 7) | 680 | T₀ |
| Unchanged by this plan | `:core:commands` 187, `:core:datatools` 35 (device 8), `:core:perception` 13, `:core:safety` 165, `:core:screen` 116, `:core:screen-model` 28, `:core:voice` 185 (device 1), `:tools:catalog-sync` 9, `build-logic:convention` 55 | |

  The test classes that this plan extends have these counts at `586ef583` (as at `376c845e`): `ConversationTest` 19; `ChatResponseTest` 2, `ChatCompletionsAdapterTest` 23, `ResponsesAdapterTest` 25, `GeminiAdapterTest` 14, `OllamaAdapterTest` 10, `AnthropicAdapterTest` 20; `RoutineReplayTest` 10; `ConversationEngineTest` 63, `GoalRunnerTest` 30; `ConversationArchiveStoreTest` 25, `ReleasedSchemaTest` 2; `KestrelDatabaseTest` 14, `KestrelDatabaseMigrationTest` 4, `PrivacyStoreTest` 6; `AppGraphTest` 7, `ConversationHooksTest` 4; `ConversationHookAnswersTest` 3; `ConversationStepsTest` 10 and `ConversationTasksTest` 7. The `:app` device packages that Task 7 runs hold `dev.kestrel.app.conversation` 46 and `dev.kestrel.app.agent` 24 tests at `586ef583`.

  The controller measures A₀, G₀, C₀, P₀, R₀ and E₀ again with Gradle at the start of Task 1 and gives them in each brief: `scripts\gradle.ps1 :core:providers:test :core:agent:test :core:conversation:test :core:privacy:testDebugUnitTest :app:testDebugUnitTest :tools:eval:test`, then `foreach ($dir in 'core\providers\build\test-results\test', 'core\agent\build\test-results\test', 'core\conversation\build\test-results\test', 'core\privacy\build\test-results\testDebugUnitTest', 'app\build\test-results\testDebugUnitTest', 'tools\eval\build\test-results\test') { $n = 0; Get-ChildItem $dir -Filter *.xml | ForEach-Object { $n += [int]([xml](Get-Content $_.FullName -Raw)).testsuite.tests }; "$dir $n" }`, then `scripts\gradle.ps1 --stop` and `scripts\test-scripts.ps1` (T₀ in PowerShell 7; Windows PowerShell 5.1 reports its own skips). Each task gives its counts as "N + k", where N is the count before the task. Plan 8G commits beside this plan, so the controller's measurement at each task's start is that task's N, whatever 8G added; only a difference that neither plan explains is a cause to stop and ask the controller.
- Tasks 3, 5 and 7 use kestrel-api37; Task 5 installs Kestrel there, which moves the owner's database to version 5. The steps marked "the controller's step" are the controller's own.
- In PowerShell, quote a Gradle property, as in `'-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.privacy.KestrelDatabaseTest'`: unquoted, PowerShell splits it at the dots.

## Not in this plan

- **The screen** (plan 8B): `TranscriptItems`, the paged list with Room's paging over `TranscriptStore.page`, the details on demand through a bounded cache, folding, the Markdown renderer, Copy, the footer and totals, `FLAG_SECURE`, and the model picker with the model choice per conversation. This plan gives 8B the store's reads (`page`, `details`), the summaries that a collapsed row shows, and the sentences of the bounds and of the redaction (`TranscriptTexts`).
- **The customizations** (plan 8C): `GuidanceArrived`, `RunInput`'s standing block and its references with their revision ids. Nothing exists yet that they could name, so this plan adds neither a type nor a field for them; the stored JSON ignores unknown keys and names each event's type, so 8C's additions read beside this plan's events. `RunStarted` names the run's two models; the pinned model choice is 8B's.
- **The pinned model's own rules**, the screen's live progress and inline questions (8B).
- **The A71**, which is away (see above).

## Changes to the design that this plan makes

- **The record's lines are the conversation's events, not the agent's (main spec 22.2.2, 22.10).** The spec lists `OwnerLine` and `KestrelLine` among `TurnEvent`'s kinds in `:core:agent`. The agent never makes them: the conversation does, from its records, whose line kinds (`LineKind`) are `:core:conversation`'s. So `TurnEvent` (`:core:agent`) holds what a run emits, and `:core:conversation`'s `TranscriptEvent` is the stored union: a run's `TurnEvent`, an `OwnerLine` or a `KestrelLine`. The engine makes the lines from each change of a record (`RecordEvents`), so that every line that a record gains, from a run, a local request or the conversation itself, has its event, and the agent learns nothing of the conversation's kinds.
- **Two events that the spec's list lacks (main spec 22.2.2).** `MessageSent` is each message that Kestrel itself adds to the run's history without a call: the owner's steering as the model gets it, the screen after a pause (`TaskRun.RESUMED`), and the re-prompt after a reply without a usable call; without it, what the model got could not be explained from the transcript. `RequestFailed` closes a request that got no response: a provider's error, a reply that could not be read (`malformed`), or a run that ended while it waited (`cancelled`); without it, a step row would wait for ever.
- **A routine's run has no `RunInput` (main spec 22.2.2).** The spec says that every run has one. A routine sends no request, so its `RunStarted` names the routine instead, and every agent's run has its `RunInput`, the resumed run and the run after a routine's failure included.
- **A run starts when Kestrel commits to it.** A routine's run starts when its routine matched; the agent's run starts when its first request is built, and its `RunInput` follows at once. A task that ends before either (no screen, an unusable model) shows no run; its end is in the record's answer, as today.
- **The sequence is assigned in the store's transaction.** The spec says that the conversation gives each event the next number when it stores it. The conversation's store does so inside the database's transaction (`TurnEventDao.append`), from the conversation's highest number, so that the numbers stay one sequence across a restart without any number in memory, and the pair (conversation, `seq`) is unique by the table's index.
- **The deletions follow the conversation by the table's own key (main spec 22.2.3).** `turn_events.conversation_id` is a foreign key to `conversations.id` with `ON DELETE CASCADE`. Every statement that deletes a conversation (one conversation, "Delete all past conversations", the retention's purge and "Delete history") deletes its events in the same statement, so in the same transaction and before "Delete history" erases the key; no deletion path can forget them, and an event can never outlive its conversation or be stored for one that does not exist.
- **Each encrypted column has its own associated data (main spec 22.2.3).** The spec binds both to the row's id. `summary` is bound to `turn_events/<id>/summary` and `details` to `turn_events/<id>/details`, so that neither can be moved to the other column or to another row.
- **Details that the bound removed are `NULL`.** A cleared event keeps its summary, and its `details` column is `NULL`, which the store reads as "removed to keep this conversation under 32 MB" without decrypting anything.
- **An event larger than its own bound is cut, not dropped (main spec 22.2.3).** When an event's details would pass 256 KB or their Deflate form 64 KB, Kestrel halves its longest text until both fit and counts the characters that it left out; the expanded row says "Kestrel left out N characters of this step to keep it under 256 KB." In practice no event comes near the bound (an observation is about 10 KB). An event that still does not fit when no text of at least 64 characters is left to halve keeps its summary, and its details say only that they were too large ("The details of this step were too large to keep."), so that one odd event never costs the events of its batch.
- **The argument values that are numbers are redacted too (main spec 22.2.2).** The spec redacts each string value of the arguments; `ModelOutput` also redacts each number, as its digits, because a model may write a card number as a JSON number.
- **A conversation's events are stored only after a save of it succeeded.** The conversation's row must exist before its events (the foreign key). The engine's writer keeps the conversations whose latest save failed; a batch's events of such a conversation are not tried, go back to the engine untried, and travel with that conversation's next save, which the failed save has already asked for; only a failure of the append itself counts as one of a batch's 3 tries. One batch is in the writer at a time, and the engine keeps the waiting events in the order in which they came, so that a batch that goes again always comes before the newer events.
- **A request names the steps that it carried shrunk (main spec 22.2.1).** "For a later step, the screen shows the observation as it was first sent, and says when it was shrunk." The order of the events gives that only while no step is left out and the history is not frozen (`Conversation.growOnly`, D32 items 9 and 10). So `RequestSent` names the steps whose observation the request carried as its one-line summary (`shrunk`, where 0 is the run's first observation) and how many earlier steps it left out (`leftOut`), as the request really was.
- **The run's closing events do not wait for the store.** Each event waits until it is stored, so that a run cut by the end of Kestrel's process keeps every event before the cut. Nothing acts after a run's end, so its closing events (the closed call, the request that waited, `RunEnded`) are queued without waiting (`GoalPort.lastEvents`): "stop" or a touch ends the goal as fast as before, and the inbox's order still puts them before the round's end and the answer's line.
- **Failures are named by fixed words.** `RequestFailed` names a provider's error by a fixed word per kind of `ProviderError` (`timeout`, `bad-request`, `malformed`, …, and `cancelled`), as `RunKind` and `RunCause` have their wire names, never by a class name, which a rename would change.

## File structure

| File | Responsibility |
|---|---|
| `core/providers/src/main/kotlin/dev/kestrel/providers/chat/ChatResponse.kt`, `styles/Adapters.kt` (`ReplyBuilder`), `styles/ChatCompletionsAdapter.kt`, `styles/ResponsesAdapter.kt`, `styles/GeminiAdapter.kt`, `styles/OllamaAdapter.kt`, their tests and `chat/ChatResponseTest.kt` | Task 1: the plain reasoning summary of a response |
| `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt` (new), `transcript/ModelOutput.kt` (new), `loop/TaskText.kt`, `loop/TaskRun.kt`, `core/agent/src/test/kotlin/dev/kestrel/agent/transcript/TurnEventTest.kt` (new), `transcript/ModelOutputTest.kt` (new), main spec 22.2.2 | Task 2: the run's event types, its input in parts, and the redaction of the model's fields |
| `core/privacy/src/main/kotlin/dev/kestrel/privacy/db/TurnEventRow.kt` (new), `db/KestrelDatabase.kt`, `conversations/TurnEventArchiveStore.kt` (new), `PrivacyStore.kt`, `schemas/…/5.json` (Room writes it) and `src/test/resources/released-schemas/5.json`, `src/test/kotlin/dev/kestrel/privacy/conversations/MemoryKey.kt` (new, moved out of `ConversationArchiveStoreTest.kt`), `TurnEventArchiveStoreTest.kt` (new), `src/androidTest/…/KestrelDatabaseTest.kt`, `KestrelDatabaseMigrationTest.kt`, `PrivacyStoreTest.kt` | Task 3: version 5, the table, its DAO and its encrypted store |
| `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/` (new: `TranscriptEvent.kt`, `RecordEvents.kt`, `TranscriptCodec.kt`, `TranscriptArchive.kt`, `TranscriptStore.kt`, `TranscriptTexts.kt`), `src/testFixtures/…/testing/MemoryTranscript.kt` (new), `testing/MemoryArchive.kt`, `src/test/…/transcript/` (new: `TranscriptCodecTest.kt`, `TranscriptStoreTest.kt`, `RecordEventsTest.kt`), main spec 22.2.3 | Task 4: the stored union, its codec and bounds, the port and the store |
| `core/agent/…/goal/GoalPort.kt`, `testFixtures/…/Fakes.kt` (`FakeGoal`), `core/conversation/…/goal/RunningGoal.kt`, `engine/ConversationEngine.kt`, `src/test/…/engine/ConversationEngineTest.kt`, `goal/GoalRunnerTest.kt`, `goal/ScreenTakingGoalTest.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchive.kt` (new), `AppGraph.kt`, `app/src/androidTest/…/conversation/RoomTranscriptArchiveTest.kt` (new), `AppGraphTest.kt`, `AGENTS.md`, design 9.2 of sub-project 7 | Task 5: the goal's events reach the conversation, which stores them with the record's lines; the install that migrates the owner's database |
| `core/agent/…/loop/RunEvents.kt` (new), `loop/TaskRun.kt`, `Agent.kt`, `memory/RoutineReplayer.kt`, `testFixtures/…/ScriptedModel.kt`, `src/test/…/TurnEventsTest.kt` (new), `memory/RoutineReplayTest.kt`, `core/conversation/…/engine/ConversationEngineTest.kt` | Task 6: the run emits its events |
| `app/src/debug/kotlin/dev/kestrel/app/debug/ConversationHooks.kt`, `ConversationHookAnswers.kt`, `app/src/testDebug/…/ConversationHookAnswersTest.kt`, `app/src/androidTest/…/debug/ConversationHooksTest.kt`, `app/src/androidTest/…/conversation/TranscriptEventsTest.kt` (new), `scripts/hook.ps1`, `scripts/tests/Hook.Tests.ps1`, `tools/eval/…/hook/Hooks.kt`, `task/ConversationSteps.kt`, `task/ConversationTasks.kt`, their tests and `FakeConversation.kt`, main spec 19.1 | Task 7: the device checks, the hook and the restart's check in the dry suite, and the gate |

---

### Task 1: A response's plain reasoning summary

**Files:**
- Modify: `core/providers/src/main/kotlin/dev/kestrel/providers/chat/ChatResponse.kt`, `core/providers/src/main/kotlin/dev/kestrel/providers/styles/Adapters.kt`, `styles/ChatCompletionsAdapter.kt`, `styles/ResponsesAdapter.kt`, `styles/GeminiAdapter.kt`, `styles/OllamaAdapter.kt`
- Test: `core/providers/src/test/kotlin/dev/kestrel/providers/chat/ChatResponseTest.kt`, `styles/ChatCompletionsAdapterTest.kt`, `styles/ResponsesAdapterTest.kt`, `styles/GeminiAdapterTest.kt`, `styles/OllamaAdapterTest.kt`, `styles/AnthropicAdapterTest.kt`

**Interfaces:**
- Consumes: `ReplyBuilder` and the five adapters as they are at `586ef583`.
- Produces: `ChatResponse.reasoningSummary: String?` (last parameter, default null; `toString` prints its length), filled by Chat Completions (its reasoning field's text), the Responses API (the reasoning deltas, or else the reasoning items' `summary` and `content` texts), Gemini (the text of the parts marked `thought`) and Ollama (`message.thinking`); never by Anthropic and Bedrock, whose thinking is signed. `ReplyBuilder.summary(text)`.

Counts: `:core:providers` R₀ + 5 (461 with R₀ = 456).

The spec's step row shows "the reasoning summary when the provider returned one in plain text (section 10.3)" and says of signed or encrypted thinking only that it existed (22.2.1). Only the adapters know which text is plain, so the response carries it; the reasoning state that goes back to the provider stays as it is.

- [ ] **Step 1: Write the failing tests**

In `core/providers/src/test/kotlin/dev/kestrel/providers/chat/ChatResponseTest.kt`, replace:

```kotlin
            invalidToolCall = InvalidToolCall(InvalidKind.BAD_JSON, "secret reply"),
        )
```

with:

```kotlin
            invalidToolCall = InvalidToolCall(InvalidKind.BAD_JSON, "secret reply"),
            reasoningSummary = "secret reply",
        )
```

and replace:

```kotlin
                "modelIdLength=58, invalidToolCall=InvalidToolCall(kind=BAD_JSON, textLength=12))",
```

with:

```kotlin
                "modelIdLength=58, invalidToolCall=InvalidToolCall(kind=BAD_JSON, textLength=12), reasoningSummary=12)",
```

In `core/providers/src/test/kotlin/dev/kestrel/providers/styles/ChatCompletionsAdapterTest.kt`, replace:

```kotlin
    @Test
    fun openRoutersReasoningTextGoesBackAsReasoning() = runBlocking {
```

with:

```kotlin
    // Spec 22.2.1: a plain reasoning text is the response's reasoning summary, beside the state that goes back (plan 8A).
    @Test
    fun aPlainReasoningTextIsTheResponsesReasoningSummary() = runBlocking {
        bench.reply("chat-completions/deepseek-tool-call.sse")

        val response = adapter.complete(request(user("Open the camera.")) { copy(reasoning = ReasoningLevel.LOW) }, deepSeek("deepseek-v4-flash"))

        assertEquals("The owner wants the camera.", response.reasoningSummary)
    }

    @Test
    fun openRoutersReasoningTextGoesBackAsReasoning() = runBlocking {
```

In `core/providers/src/test/kotlin/dev/kestrel/providers/styles/ResponsesAdapterTest.kt`, replace:

```kotlin
    @Test
    fun theEstimateCountsTheReasoningOnceAndAlsoWithoutEncryptedContent() = runBlocking {
```

with:

```kotlin
    // Spec 22.2.1: the reasoning summary is plain text beside the encrypted item; the stream sends it twice, and it is read
    // once, from its deltas, or else from its item (plan 8A).
    @Test
    fun theReasoningSummaryIsReadOnceFromItsDeltasOrElseFromItsItem() = runBlocking {
        val message = """{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Hello, owner."}]}"""
        val item = """{"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","summary":[{"type":"summary_text","text":"Greet the owner."}],"encrypted_content":"x"}}"""
        val completed = """{"type":"response.completed","response":{"status":"completed","output":[]}}"""
        bench.status(
            200,
            sse(
                """{"type":"response.reasoning_summary_text.delta","delta":"Greet "}""",
                """{"type":"response.reasoning_summary_text.delta","delta":"the owner."}""",
                item,
                """{"type":"response.output_item.done","output_index":1,"item":$message}""",
                completed,
            ),
            "Content-Type" to "text/event-stream",
        )
        bench.status(200, sse(item, """{"type":"response.output_item.done","output_index":1,"item":$message}""", completed), "Content-Type" to "text/event-stream")

        assertEquals("Greet the owner.", adapter.complete(request(user("Hi")), openAi).reasoningSummary)
        assertEquals("Greet the owner.", adapter.complete(request(user("Hi")), openAi).reasoningSummary)
    }

    @Test
    fun theEstimateCountsTheReasoningOnceAndAlsoWithoutEncryptedContent() = runBlocking {
```

In `core/providers/src/test/kotlin/dev/kestrel/providers/styles/GeminiAdapterTest.kt`, replace:

```kotlin
    @Test
    fun theThinkingSettingsFollowOpenClawsRulesPerGeneration() {
```

with:

```kotlin
    // Spec 22.2.1: Gemini's thought summaries are plain text, and never part of the answer's text (plan 8A).
    @Test
    fun theThoughtPartsAreTheReasoningSummaryAndNotTheAnswer() = runBlocking {
        val chunk = """{"candidates":[{"content":{"role":"model","parts":[{"text":"Plan the greeting.","thought":true},{"text":"Hello, owner."}]},""" +
            """"finishReason":"STOP","index":0}],"usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":3,"thoughtsTokenCount":4}}"""
        bench.status(200, "data: $chunk\n\n", "Content-Type" to "text/event-stream")

        val response = adapter.complete(request(user("Hi")), google)

        assertEquals(listOf(AssistantPart.Text("Hello, owner.")), response.message.parts)
        assertEquals("Plan the greeting.", response.reasoningSummary)
    }

    @Test
    fun theThinkingSettingsFollowOpenClawsRulesPerGeneration() {
```

In `core/providers/src/test/kotlin/dev/kestrel/providers/styles/OllamaAdapterTest.kt`, replace:

```kotlin
    @Test
    fun aTextAnswerWithAnImageGoesToTheServersOriginWithoutStreaming() = runBlocking {
```

with:

```kotlin
    // Spec 22.2.1: Ollama's thinking is plain text (plan 8A).
    @Test
    fun theThinkingIsTheReasoningSummary() = runBlocking {
        bench.reply("ollama/text.json")

        assertEquals("Greet the owner.", adapter.complete(request(user("Hi")), ollama).reasoningSummary)
    }

    @Test
    fun aTextAnswerWithAnImageGoesToTheServersOriginWithoutStreaming() = runBlocking {
```

In `core/providers/src/test/kotlin/dev/kestrel/providers/styles/AnthropicAdapterTest.kt`, replace:

```kotlin
    @Test
    fun thinkingBlocksGoBackUnchangedAndInOrderBeforeTheToolUse() = runBlocking {
```

with:

```kotlin
    // Spec 22.2.1: signed thinking is never shown or stored, only that it existed, so it is no summary (plan 8A).
    @Test
    fun signedThinkingIsNoReasoningSummary() = runBlocking {
        bench.reply("anthropic/thinking-tool-call.sse")

        val response = adapter.complete(request(user("Open the camera.")) { copy(reasoning = ReasoningLevel.LOW) }, anthropic)

        assertTrue(response.message.parts.any { it is AssistantPart.Reasoning })
        assertNull(response.reasoningSummary)
    }

    @Test
    fun thinkingBlocksGoBackUnchangedAndInOrderBeforeTheToolUse() = runBlocking {
```

- [ ] **Step 2: Run the tests to see them fail**

Run: `scripts\gradle.ps1 :core:providers:test`
Expected: FAIL, the compiler reports `No parameter with name 'reasoningSummary' found` in `ChatResponseTest.kt` and `Unresolved reference 'reasoningSummary'` in the five adapter tests.

- [ ] **Step 3: Carry the summary in the response and fill it in the adapters**

In `core/providers/src/main/kotlin/dev/kestrel/providers/chat/ChatResponse.kt`, replace:

```kotlin
    /** Set when the model asked for a tool in a form that Kestrel cannot use (design D3 and D7). */
    val invalidToolCall: InvalidToolCall? = null,
) {
    override fun toString(): String =
        "ChatResponse(stop=$stop, message=$message, usage=$usage, modelIdLength=${modelId.length}, invalidToolCall=$invalidToolCall)"
}
```

with:

```kotlin
    /** Set when the model asked for a tool in a form that Kestrel cannot use (design D3 and D7). */
    val invalidToolCall: InvalidToolCall? = null,
    /**
     * The model's reasoning in plain text, when the provider returned it readable (spec 10.3 and 22.2.1; plan 8A): Chat
     * Completions' reasoning field, the Responses API's reasoning summary or text, Gemini's thought summaries and
     * Ollama's thinking. Signed or encrypted thinking (Anthropic, Bedrock, an encrypted reasoning item) is never put here;
     * its parts stay opaque in [message]. It is the model's text, so only its length is printed.
     */
    val reasoningSummary: String? = null,
) {
    override fun toString(): String =
        "ChatResponse(stop=$stop, message=$message, usage=$usage, modelIdLength=${modelId.length}, invalidToolCall=$invalidToolCall, " +
            "reasoningSummary=${reasoningSummary?.length})"
}
```

In `core/providers/src/main/kotlin/dev/kestrel/providers/styles/Adapters.kt`, replace:

```kotlin
    fun reasoning(state: ReasoningState) {
        parts += AssistantPart.Reasoning(state)
    }
```

with:

```kotlin
    fun reasoning(state: ReasoningState) {
        parts += AssistantPart.Reasoning(state)
    }

    // The reasoning that the provider returned as plain text, in its order.
    private val summary = StringBuilder()

    /**
     * The model's reasoning in plain text (spec 22.2.1; plan 8A), which only an adapter that knows the text to be plain
     * gives: never signed or encrypted thinking. A blank text adds nothing; two texts stand on lines of their own.
     */
    fun summary(text: String) {
        if (text.isBlank()) return
        if (summary.isNotEmpty()) summary.append('\n')
        summary.append(text)
    }
```

and replace:

```kotlin
            modelId = modelId,
            invalidToolCall = invalid,
        )
```

with:

```kotlin
            modelId = modelId,
            invalidToolCall = invalid,
            reasoningSummary = summary.toString().takeIf { it.isNotEmpty() },
        )
```

In `core/providers/src/main/kotlin/dev/kestrel/providers/styles/ChatCompletionsAdapter.kt`, replace:

```kotlin
                    put("text", reasoning.toString())
                }))
            }
```

with:

```kotlin
                    put("text", reasoning.toString())
                }))
            }
            reply.summary(reasoning.toString())
```

In `core/providers/src/main/kotlin/dev/kestrel/providers/styles/ResponsesAdapter.kt`, replace:

```kotlin
        private var deltaReasoningChars = 0
```

with:

```kotlin
        private val deltaReasoning = StringBuilder()
```

replace:

```kotlin
                    limit.add(it.length)
                    deltaReasoningChars += it.length
```

with:

```kotlin
                    limit.add(it.length)
                    deltaReasoning.append(it)
```

replace:

```kotlin
            var summaryChars = 0
```

with:

```kotlin
            val itemReasoning = StringBuilder()
```

replace:

```kotlin
                        summaryChars += (item.arr("summary").objects() + item.arr("content").objects()).sumOf { it.str("text")?.length ?: 0 }
```

with:

```kotlin
                        for (text in (item.arr("summary").objects() + item.arr("content").objects()).mapNotNull { it.str("text") }) {
                            if (itemReasoning.isNotEmpty()) itemReasoning.append('\n')
                            itemReasoning.append(text)
                        }
```

and replace:

```kotlin
            // The stream sends the reasoning both as deltas and in its items, so the estimate counts it once.
            val reasoningChars = if (deltaReasoningChars > 0) deltaReasoningChars else summaryChars
            val usage = reply.obj("usage")?.let(::usageOf) ?: Wire.estimate(request, builder.replyChars, reasoningChars, target.model.reasoning)
```

with:

```kotlin
            // The stream sends the reasoning both as deltas and in its items, so the summary and the estimate take it once.
            // A reasoning item's summary and text are plain beside its encrypted content (spec 22.2.1; plan 8A).
            val reasoningText = if (deltaReasoning.isNotEmpty()) deltaReasoning.toString() else itemReasoning.toString()
            builder.summary(reasoningText)
            val usage = reply.obj("usage")?.let(::usageOf) ?: Wire.estimate(request, builder.replyChars, reasoningText.length, target.model.reasoning)
```

In `core/providers/src/main/kotlin/dev/kestrel/providers/styles/GeminiAdapter.kt`, replace:

```kotlin
        private var thoughtChars = 0
```

with:

```kotlin
        private val thoughts = StringBuilder()
```

replace:

```kotlin
                        if (thought) thoughtChars += piece.length else text.append(piece)
```

with:

```kotlin
                        if (thought) thoughts.append(piece) else text.append(piece)
```

replace:

```kotlin
            reply.text(text.toString())
            val first = Wire.nextSyntheticNumber(request, SYNTHETIC_ID)
```

with:

```kotlin
            reply.text(text.toString())
            // Gemini's thought summaries are plain text; their signatures stay in the raw parts (spec 22.2.1; plan 8A).
            reply.summary(thoughts.toString())
            val first = Wire.nextSyntheticNumber(request, SYNTHETIC_ID)
```

and replace:

```kotlin
            val counted = usage?.let(::usageOf) ?: Wire.estimate(request, reply.replyChars, thoughtChars, target.model.reasoning)
```

with:

```kotlin
            val counted = usage?.let(::usageOf) ?: Wire.estimate(request, reply.replyChars, thoughts.length, target.model.reasoning)
```

In `core/providers/src/main/kotlin/dev/kestrel/providers/styles/OllamaAdapter.kt`, replace:

```kotlin
        reply.text(message.str("content").orEmpty())
```

with:

```kotlin
        reply.text(message.str("content").orEmpty())
        // Ollama's thinking is plain text (spec 22.2.1; plan 8A).
        message.str("thinking")?.let(reply::summary)
```

The Anthropic and Bedrock adapters do not change: their thinking is signed, and the spec keeps it out of every copy.

- [ ] **Step 4: Run the tests**

Run: `scripts\gradle.ps1 :core:providers:test`
Expected: PASS, R₀ + 5 tests (461), with `ChatResponseTest` 2, `ChatCompletionsAdapterTest` 24, `ResponsesAdapterTest` 26, `GeminiAdapterTest` 15, `OllamaAdapterTest` 11 and `AnthropicAdapterTest` 21; every recorded request body and every estimate as before.

- [ ] **Step 5: Commit**

```powershell
git add core/providers/src/main/kotlin/dev/kestrel/providers/chat/ChatResponse.kt core/providers/src/main/kotlin/dev/kestrel/providers/styles/Adapters.kt core/providers/src/main/kotlin/dev/kestrel/providers/styles/ChatCompletionsAdapter.kt core/providers/src/main/kotlin/dev/kestrel/providers/styles/ResponsesAdapter.kt core/providers/src/main/kotlin/dev/kestrel/providers/styles/GeminiAdapter.kt core/providers/src/main/kotlin/dev/kestrel/providers/styles/OllamaAdapter.kt core/providers/src/test/kotlin/dev/kestrel/providers/chat/ChatResponseTest.kt core/providers/src/test/kotlin/dev/kestrel/providers/styles/ChatCompletionsAdapterTest.kt core/providers/src/test/kotlin/dev/kestrel/providers/styles/ResponsesAdapterTest.kt core/providers/src/test/kotlin/dev/kestrel/providers/styles/GeminiAdapterTest.kt core/providers/src/test/kotlin/dev/kestrel/providers/styles/OllamaAdapterTest.kt core/providers/src/test/kotlin/dev/kestrel/providers/styles/AnthropicAdapterTest.kt
git commit -m "feat(providers): a response carries its plain reasoning summary, never signed thinking; :core:providers +5 (plan 8A)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
scripts\gradle.ps1 --stop
```

---

### Task 2: The run's events, its input in parts, and the redaction of the model's fields

**Files:**
- Create: `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/ModelOutput.kt`
- Modify: `core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskText.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt` (only for `TaskText.context`'s new type), `docs/superpowers/specs/2026-11-12-kestrel-design.md` (22.2.2)
- Test: `core/agent/src/test/kotlin/dev/kestrel/agent/transcript/TurnEventTest.kt`, `core/agent/src/test/kotlin/dev/kestrel/agent/transcript/ModelOutputTest.kt` (both new)

**Interfaces:**
- Consumes: Task 1's `ChatResponse.reasoningSummary`; `Redactor`, `ResumeNote`, `ConfirmEnd`, `EndReason`, `ChatMessage`, `ModelRole`, `StopReason`, `InvalidKind`, `ProviderError` as they are.
- Produces, in package `dev.kestrel.agent.transcript`:
  - `sealed interface TurnEvent` (`@Serializable`, its JSON names each type in the field `type`) with `RunStarted`, `RunInput` (with `context: String?`, `messages: List<ChatMessage>` and `RunInput.CONTEXT_SEPARATOR`), `RequestSent`, `ResponseReceived`, `RequestFailed`, `CallDecided`, `ResultSent`, `MessageSent` and `RunEnded`; each has `run: String`.
  - `RunKind` (`wire`), `RunCause` (`wire`, `RunCause.of(resume, routineFailed)`), `InputPart`, `InputPartKind` (`inContext`), `ThinkingKind`, `ModelCall`, `UnusableCall`, `TokenUsage` (`plus`), `DecisionKind`, `DecisionAnswer` (`of(ConfirmEnd)`), `CallStatus` (`atEnd(EndReason?)`), `MessageKind`, `RequestFailures` (`CANCELLED`, `of(ProviderError)`).
  - `class ModelOutput` with `ModelOutput.of(response, redactor)`, `ModelOutput.text(text, redactor)`, `ModelOutput.arguments(arguments, redactor)` and `ModelOutput.raw(text, redactor)`.
  - `internal class RunContext(val parts: List<InputPart>)` in `dev.kestrel.agent.loop` with `text: Redacted`; `TaskText.context` returns `RunContext?`.

Counts: `:core:agent` G₀ + 8 (385 with G₀ = 377): `TurnEventTest` 3, `ModelOutputTest` 5.

- [ ] **Step 1: Write the failing tests**

Create `core/agent/src/test/kotlin/dev/kestrel/agent/transcript/TurnEventTest.kt`:

```kotlin
package dev.kestrel.agent.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TurnEventTest {
    private val run = "0123456789abcdef0123456789abcdef"
    private val words = "Ana Petrović 4111"
    private val usage = TokenUsage(input = 1_000, output = 50, cacheRead = 500, cacheWrite = 0, reasoning = 0, estimated = false)

    // One of each kind, every text holding the owner's words.
    private val events: List<TurnEvent> = listOf(
        TurnEvent.RunStarted(run, RunKind.ROUTINE, RunCause.COMMAND, "Copilot", "light", "versatile", routine = words),
        TurnEvent.RunInput(run, listOf(InputPart(InputPartKind.RECORDS, words), InputPart(InputPartKind.TASK, words), InputPart(InputPartKind.FIRST_OBSERVATION, words))),
        TurnEvent.RequestSent(run, 1, 1, ModelRole.LIGHTWEIGHT, "light", shrunk = listOf(0), leftOut = 1),
        TurnEvent.ResponseReceived(
            run, 1, 900, words, ThinkingKind.SUMMARY, words, listOf(ModelCall("call-1", "say", Json.parseToJsonElement("""{"text":"$words"}""").jsonObject)),
            UnusableCall(InvalidKind.BAD_JSON, words), StopReason.TOOL_CALL, usage, 0.1, 0.001, costEstimated = false, hidden = true,
        ),
        TurnEvent.RequestFailed(run, 2, RequestFailures.of(ProviderError.Timeout)),
        TurnEvent.CallDecided(run, "call-1", 1, "tap", "sending", DecisionKind.CONFIRM, words, DecisionAnswer.YES),
        TurnEvent.ResultSent(run, "call-1", 1, 1, "tap", CallStatus.DONE, words, words, screenshot = false, actionMillis = 120),
        TurnEvent.MessageSent(run, 1, MessageKind.STEERING, words),
        TurnEvent.RunEnded(run, EndReason.FINISHED, handedToAgent = false, requests = 1, steps = 1, millis = 2_000, credits = 0.1, usage = usage),
    )

    // Spec 22.2.2 and 13.5: an event's text form names kinds, ids and counts, never a word of the owner's or the screen's.
    @Test
    fun everyEventPrintsOnlyKindsIdsAndCounts() {
        for (event in events) {
            val printed = event.toString()
            assertFalse(printed, printed.contains("Ana") || printed.contains("4111"))
        }
    }

    // The conversation stores each event as JSON that names its type, and reads it back as it was.
    @Test
    fun everyEventReadsBackFromItsJsonWhichNamesItsType() {
        val types = events.map { Json.encodeToJsonElement(TurnEvent.serializer(), it).jsonObject.getValue("type").jsonPrimitive.content }

        assertEquals(
            listOf("run-started", "run-input", "request-sent", "response-received", "request-failed", "call-decided", "result-sent", "message-sent", "run-ended"),
            types,
        )
        for (event in events) assertEquals(event, Json.decodeFromString(TurnEvent.serializer(), Json.encodeToString(TurnEvent.serializer(), event)))
    }

    // Spec 22.2.2: the first request after the system prompt follows from the run's input alone.
    @Test
    fun aRunInputGivesItsFirstRequestsContextAndMessages() {
        val input = TurnEvent.RunInput(
            run,
            listOf(
                InputPart(InputPartKind.TEST_MODE, "Test mode is on."),
                InputPart(InputPartKind.RECORDS, "This conversation so far:"),
                InputPart(InputPartKind.TASK, "The owner's task: \"Read my SMS\""),
                InputPart(InputPartKind.FIRST_OBSERVATION, "Observation 1 · App: Messages"),
            ),
        )

        assertEquals("Test mode is on.\n\nThis conversation so far:", input.context)
        assertEquals(
            listOf(
                ChatMessage.User(listOf(Part.Text("The owner's task: \"Read my SMS\""))),
                ChatMessage.User(listOf(Part.Text("Observation 1 · App: Messages"))),
            ),
            input.messages,
        )
        assertNull(TurnEvent.RunInput(run, input.parts.filterNot { it.kind.inContext }).context)
    }
}
```

Create `core/agent/src/test/kotlin/dev/kestrel/agent/transcript/ModelOutputTest.kt`:

```kotlin
package dev.kestrel.agent.transcript

import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.InvalidToolCall
import dev.kestrel.providers.chat.ReasoningState
import dev.kestrel.providers.chat.RequestStyle
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.chat.Usage
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelOutputTest {
    private val redactor = Redactor(Vault())

    private fun response(vararg parts: AssistantPart, summary: String? = null, invalid: InvalidToolCall? = null, reasoningTokens: Long = 0) =
        ChatResponse(ChatMessage.Assistant(parts.toList()), StopReason.TOOL_CALL, Usage(input = 10, output = 5, reasoning = reasoningTokens), "light", invalid, summary)

    // Spec 22.2.2: the model's text and its plain reasoning summary are redacted before Kestrel keeps them.
    @Test
    fun theModelsTextAndReasoningSummaryAreRedactedAndHiddenSaysSo() {
        val output = ModelOutput.of(response(AssistantPart.Text("Paying with 4111 1111 1111 1111."), summary = "The card is 4111 1111 1111 1111."), redactor)

        assertFalse(output.text!!.contains("4111"))
        assertTrue(output.text!!.contains("[CARD_1]"))
        assertEquals("The card is [CARD_1].", output.summary)
        assertEquals(ThinkingKind.SUMMARY, output.thinking)
        assertTrue(output.hidden)
    }

    // Spec 22.2.2: each string value and each number of the arguments, at any depth, after the adapter decoded the JSON;
    // the response, which the provider's history keeps, is not changed.
    @Test
    fun eachStringAndNumberOfTheArgumentsIsRedactedAtAnyDepthAndTheResponseIsUnchanged() {
        val arguments = Json.parseToJsonElement(
            """{"text":"Pay with 4111 1111 1111 1111","items":[{"note":"card 5500 0000 0000 0004"}],"amount":4111111111111111,"ok":true,"count":3}""",
        ).jsonObject
        val call = AssistantPart.ToolCall("call-1", "type_text", arguments)
        val response = response(call)

        val kept = ModelOutput.of(response, redactor).calls.single()

        assertEquals("call-1", kept.id)
        assertEquals("type_text", kept.name)
        assertFalse(kept.arguments.toString(), kept.arguments.toString().contains("4111") || kept.arguments.toString().contains("5500"))
        assertTrue(kept.arguments.getValue("amount").jsonPrimitive.isString)
        assertEquals(JsonPrimitive(true), kept.arguments["ok"])
        assertEquals(JsonPrimitive(3), kept.arguments["count"])
        assertEquals(1, kept.arguments.getValue("items").jsonArray.size)
        assertEquals(arguments, (response.message.parts.single() as AssistantPart.ToolCall).arguments)
    }

    // Spec 22.2.2: an escaped value such as \u0034\u0031… is read as the model meant it, in JSON and in plain text.
    @Test
    fun anUnusableCallsRawTextIsDecodedBeforeItIsRedactedAlsoWhenItIsNoJson() {
        val escaped = "\\u0034\\u0031\\u0031\\u0031 1111 1111 1111"
        val json = ModelOutput.of(response(invalid = InvalidToolCall(InvalidKind.BAD_JSON, """{"text":"$escaped"}""")), redactor).unusable!!
        val text = ModelOutput.of(response(invalid = InvalidToolCall(InvalidKind.UNKNOWN_TOOL, "pay $escaped now")), redactor).unusable!!

        assertEquals(InvalidKind.BAD_JSON, json.kind)
        assertEquals("""{"text":"[CARD_1]"}""", json.text)
        assertEquals("pay [CARD_1] now", text.text)
    }

    // Spec 22.2.1: signed or encrypted thinking is never kept, only that it existed.
    @Test
    fun opaqueThinkingIsOnlyNamedAsUnreadable() {
        val signed = AssistantPart.Reasoning(ReasoningState(RequestStyle.ANTHROPIC, "anthropic", "claude", JsonPrimitive("signed")))

        val withState = ModelOutput.of(response(signed, AssistantPart.Text("Done.")), redactor)
        val counted = ModelOutput.of(response(AssistantPart.Text("Done."), reasoningTokens = 20), redactor)

        assertEquals(ThinkingKind.UNREADABLE, withState.thinking)
        assertNull(withState.summary)
        assertEquals(ThinkingKind.UNREADABLE, counted.thinking)
    }

    @Test
    fun aResponseWithoutValuesIsKeptAsItCameAndHidesNothing() {
        val arguments = Json.parseToJsonElement("""{"text":"On it.","reason":"tell the owner"}""").jsonObject

        val output = ModelOutput.of(response(AssistantPart.Text("Let me look."), AssistantPart.ToolCall("call-1", "say", arguments)), redactor)

        assertEquals("Let me look.", output.text)
        assertEquals(arguments, output.calls.single().arguments)
        assertEquals(ThinkingKind.NONE, output.thinking)
        assertNull(output.unusable)
        assertFalse(output.hidden)
    }
}
```

- [ ] **Step 2: Run the tests to see them fail**

Run: `scripts\gradle.ps1 :core:agent:test --tests 'dev.kestrel.agent.transcript.*'`
Expected: FAIL, the compiler reports `Unresolved reference` for `TurnEvent`, `ModelOutput` and the other new types.

- [ ] **Step 3: Write the event types**

Create `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt`:

```kotlin
package dev.kestrel.agent.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.InvalidKind
import dev.kestrel.providers.chat.Part
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.http.ProviderError
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * One event of a task run, for the transcript (spec 22.2.2; plan 8A). The run emits each through `GoalPort.event` as it
 * happens, and the conversation stores it with the next number of its sequence. [run] is the run's random 128-bit id;
 * a request is numbered within its run from 1; a call is named by the provider's call id, which `ReplyBuilder` makes
 * unique within its reply, or for a routine's step by `routine-<step>`. Every text was redacted once: what Kestrel
 * prepared for a request as it entered the run's messages (section 11.2), the safety check's sentences by `RunEvents`,
 * and the model's own fields by [ModelOutput]. Its JSON names its type in the field `type`. toString prints only kinds,
 * ids and counts.
 */
@Serializable
sealed interface TurnEvent {
    val run: String

    /** A run starts: the agent's or a routine's, and why; the profile's provider and its two models by their ids. */
    @Serializable
    @SerialName("run-started")
    data class RunStarted(
        override val run: String,
        val kind: RunKind,
        val cause: RunCause,
        val provider: String,
        val lightweight: String,
        val versatile: String,
        val routine: String? = null,
    ) : TurnEvent {
        override fun toString(): String = "RunStarted(run=$run, kind=$kind, cause=$cause, routine=${routine?.length})"
    }

    /**
     * Everything that the agent's run's first request held after the system prompt, in its parts as they entered the
     * run's messages (spec 22.2.1). The request's context and its first two messages follow from them alone.
     */
    @Serializable
    @SerialName("run-input")
    data class RunInput(override val run: String, val parts: List<InputPart>) : TurnEvent {
        /** The first request's `ChatRequest.context`: the context's parts in their order, or null when there is none. */
        val context: String?
            get() = parts.filter { it.kind.inContext }.takeIf { it.isNotEmpty() }?.joinToString(CONTEXT_SEPARATOR) { it.text }

        /** The first request's first messages: the task message and the first observation, each a user message of its own. */
        val messages: List<ChatMessage>
            get() = listOf(InputPartKind.TASK, InputPartKind.FIRST_OBSERVATION).map { kind ->
                ChatMessage.User(listOf(Part.Text(parts.single { it.kind == kind }.text)))
            }

        override fun toString(): String = "RunInput(run=$run, parts=${parts.map { it.kind }})"

        companion object {
            /** What stands between two parts of a run's context (`TaskText.context`). */
            const val CONTEXT_SEPARATOR = "\n\n"
        }
    }

    /**
     * Request number [request] of the run goes to [model] in [role], for the run's step [step]. [shrunk] names the steps
     * whose observation, data lines or screenshot it carried as their one-line summary (0 is the run's first observation),
     * and [leftOut] how many earlier steps it left out (a local model's budget), as the request really was (spec 22.2.1).
     */
    @Serializable
    @SerialName("request-sent")
    data class RequestSent(
        override val run: String,
        val request: Int,
        val step: Int,
        val role: ModelRole,
        val model: String,
        val shrunk: List<Int> = emptyList(),
        val leftOut: Int = 0,
    ) : TurnEvent {
        override fun toString(): String = "RequestSent(run=$run, request=$request, step=$step, role=$role, shrunk=${shrunk.size}, leftOut=$leftOut)"
    }

    /**
     * The response to request [request] after [latencyMillis]: the model's fields as [ModelOutput] redacted them, how the
     * reply stopped, and the usage and cost of this response alone, which no other event repeats (spec 22.2.2).
     */
    @Serializable
    @SerialName("response-received")
    data class ResponseReceived(
        override val run: String,
        val request: Int,
        val latencyMillis: Long,
        val text: String?,
        val thinking: ThinkingKind,
        val summary: String?,
        val calls: List<ModelCall>,
        val unusable: UnusableCall?,
        val stop: StopReason,
        val usage: TokenUsage,
        val credits: Double,
        val usd: Double,
        val costEstimated: Boolean,
        val hidden: Boolean,
    ) : TurnEvent {
        override fun toString(): String =
            "ResponseReceived(run=$run, request=$request, text=${text?.length}, thinking=$thinking, calls=${calls.size}, " +
                "unusable=${unusable != null}, stop=$stop, hidden=$hidden)"
    }

    /** Request [request] got no response: [failure] names a provider error's kind ([RequestFailures]), never its message. */
    @Serializable
    @SerialName("request-failed")
    data class RequestFailed(override val run: String, val request: Int, val failure: String) : TurnEvent {
        override fun toString(): String = "RequestFailed(run=$run, request=$request, failure=$failure)"
    }

    /**
     * The safety check's [decision] on call [call] of [tool], of the response to [request] (null for a routine's step):
     * its [category] (`Category.wire`), Kestrel's sentence ([text]: the question, the hand-over's words or the block's
     * reason) and the owner's [answer] to a confirmation.
     */
    @Serializable
    @SerialName("call-decided")
    data class CallDecided(
        override val run: String,
        val call: String,
        val request: Int?,
        val tool: String,
        val category: String?,
        val decision: DecisionKind,
        val text: String?,
        val answer: DecisionAnswer?,
    ) : TurnEvent {
        override fun toString(): String = "CallDecided(run=$run, call=$call, request=$request, decision=$decision, answer=$answer)"
    }

    /**
     * The result of call [call] of [tool] at the run's step [step], as the request carried it: the result [line] and the
     * observation or data lines below it ([body]), whether a screenshot went, and how long the action took. A call that
     * the run's end closed has no line, and its [status] says how it ended.
     */
    @Serializable
    @SerialName("result-sent")
    data class ResultSent(
        override val run: String,
        val call: String,
        val request: Int?,
        val step: Int,
        val tool: String,
        val status: CallStatus,
        val line: String?,
        val body: String?,
        val screenshot: Boolean,
        val actionMillis: Long?,
    ) : TurnEvent {
        override fun toString(): String =
            "ResultSent(run=$run, call=$call, request=$request, step=$step, status=$status, line=${line?.length}, body=${body?.length}, screenshot=$screenshot)"
    }

    /** A message that Kestrel added to the run's history without a call, after step [afterStep] (0: before the first). */
    @Serializable
    @SerialName("message-sent")
    data class MessageSent(override val run: String, val afterStep: Int, val kind: MessageKind, val text: String) : TurnEvent {
        override fun toString(): String = "MessageSent(run=$run, afterStep=$afterStep, kind=$kind, text=${text.length})"
    }

    /**
     * The run ends, with the task's [end], or by handing over to the agent ([handedToAgent]: a routine's run). Its totals
     * are its own: its requests, its steps, its time on Kestrel's clock, and the sums of its responses' credits and usage.
     */
    @Serializable
    @SerialName("run-ended")
    data class RunEnded(
        override val run: String,
        val end: EndReason?,
        val handedToAgent: Boolean,
        val requests: Int,
        val steps: Int,
        val millis: Long,
        val credits: Double,
        val usage: TokenUsage,
    ) : TurnEvent {
        override fun toString(): String = "RunEnded(run=$run, end=$end, handedToAgent=$handedToAgent, requests=$requests, steps=$steps)"
    }
}

/** Whose run it is (spec 22.2.2). */
@Serializable
enum class RunKind(val wire: String) { AGENT("agent"), ROUTINE("routine") }

/** Why a run started (spec 22.2.2): a command, a resume after a limit, an interruption or a restart, or a routine's failure. */
@Serializable
enum class RunCause(val wire: String) {
    COMMAND("command"),
    RESUME_LIMIT("resume-limit"),
    RESUME_INTERRUPTION("resume-interruption"),
    RESUME_RESTART("resume-restart"),
    ROUTINE_FAILED("routine-failed"),
    ;

    companion object {
        /** The cause of an agent's run of a task that resumes after [resume], or that a routine's failure handed over. */
        fun of(resume: ResumeNote?, routineFailed: Boolean): RunCause = when {
            routineFailed -> ROUTINE_FAILED
            resume == null -> COMMAND
            else -> when (resume.after) {
                ResumeCause.LIMIT -> RESUME_LIMIT
                ResumeCause.INTERRUPTION -> RESUME_INTERRUPTION
                ResumeCause.RESTART -> RESUME_RESTART
            }
        }
    }
}

/** One part of a run's input (spec 22.2.1), as it entered the run's messages. toString prints its kind and length. */
@Serializable
data class InputPart(val kind: InputPartKind, val text: String) {
    override fun toString(): String = "InputPart(kind=$kind, text=${text.length})"
}

/**
 * The parts of a run's input, in their order: the context's ([inContext]: the test-mode note, the records block, the
 * memory's facts and its route notes), then the task message and the first observation.
 */
@Serializable
enum class InputPartKind(val inContext: Boolean) {
    TEST_MODE(true),
    RECORDS(true),
    FACTS(true),
    ROUTE_NOTES(true),
    TASK(false),
    FIRST_OBSERVATION(false),
}

/** What a response held of the model's thinking (spec 22.2.1): nothing, a plain summary, or thinking that is not readable. */
@Serializable
enum class ThinkingKind { NONE, SUMMARY, UNREADABLE }

/** A call of the model's reply, with its arguments as [ModelOutput] redacted them. toString prints only lengths and counts. */
@Serializable
data class ModelCall(val id: String, val name: String, val arguments: JsonObject) {
    override fun toString(): String = "ModelCall(idLength=${id.length}, nameLength=${name.length}, arguments=${arguments.size})"
}

/** A call that the adapter could not use: its kind and its raw text, redacted. toString prints only the length. */
@Serializable
data class UnusableCall(val kind: InvalidKind, val text: String) {
    override fun toString(): String = "UnusableCall(kind=$kind, text=${text.length})"
}

/** A response's tokens, or a run's sum of them (design D6 of sub-project 4). */
@Serializable
data class TokenUsage(val input: Long, val output: Long, val cacheRead: Long, val cacheWrite: Long, val reasoning: Long, val estimated: Boolean) {
    operator fun plus(other: TokenUsage) = TokenUsage(
        input + other.input, output + other.output, cacheRead + other.cacheRead, cacheWrite + other.cacheWrite,
        reasoning + other.reasoning, estimated || other.estimated,
    )

    companion object {
        val NONE = TokenUsage(0, 0, 0, 0, 0, estimated = false)
    }
}

/** The safety check's decision on a call (spec 12.2 and 22.2.1). */
@Serializable
enum class DecisionKind { RUN, CONFIRM, HAND_OVER, BLOCK }

/** The owner's answer to a confirmation, or the earlier yes that covered it (a share's tap, design D14 of sub-project 5). */
@Serializable
enum class DecisionAnswer {
    YES,
    NO,
    TIMEOUT,
    INTERRUPTED,
    COVERED,
    ;

    companion object {
        fun of(end: ConfirmEnd): DecisionAnswer = when (end) {
            ConfirmEnd.YES -> YES
            ConfirmEnd.NO -> NO
            ConfirmEnd.TIMEOUT -> TIMEOUT
            ConfirmEnd.INTERRUPTED -> INTERRUPTED
        }
    }
}

/**
 * How a call ended (spec 22.2.1): done, failed, refused by Kestrel's checks, not run (a second call of a reply, or a step
 * that a pause withdrew), invalid, or cancelled. A step that is still running has no result yet.
 */
@Serializable
enum class CallStatus {
    DONE,
    FAILED,
    REFUSED,
    NOT_RUN,
    INVALID,
    CANCELLED,
    ;

    companion object {
        /**
         * The status of a call that was open when its task ended with [end]: the call itself ended the task (`finish`,
         * `fail`) and is done, test mode refused it, the owner or a touch cancelled it, or it failed.
         */
        fun atEnd(end: EndReason?): CallStatus = when (end) {
            EndReason.FINISHED, EndReason.FAILED_BY_MODEL, EndReason.UNVERIFIED -> DONE
            EndReason.TEST_MODE -> REFUSED
            EndReason.CANCELLED, EndReason.INTERRUPTED, EndReason.DECLINED, EndReason.PAUSED_TOO_LONG,
            EndReason.STOPPED_AT_LIMIT, EndReason.PAUSED_AT_LIMIT -> CANCELLED
            else -> FAILED
        }
    }
}

/**
 * A message that Kestrel adds to a run's history without a call (spec 11.2): the owner's steering as the model gets it,
 * the screen after a pause, or the re-prompt after a reply without a usable call.
 */
@Serializable
enum class MessageKind { STEERING, RESUMED, REPROMPT }

/**
 * How a request that got no response is named: a provider error by a fixed word for its kind, never by its message, its
 * fields or a class name, which a rename would change; these words are stored, so they never change either.
 */
object RequestFailures {
    /** The run ended while the request waited for its response. */
    const val CANCELLED = "cancelled"

    fun of(error: ProviderError): String = when (error) {
        ProviderError.Unauthorized -> "unauthorized"
        is ProviderError.SignInExpired -> "sign-in-expired"
        is ProviderError.SignInSwitchedOff -> "sign-in-switched-off"
        ProviderError.CredentialUnavailable -> "credential-unavailable"
        is ProviderError.RateLimited -> "rate-limited"
        is ProviderError.ServerError -> "server-error"
        ProviderError.Timeout -> "timeout"
        ProviderError.Unreachable -> "unreachable"
        ProviderError.NotAllowed -> "not-allowed"
        ProviderError.LocalNetworkNotAllowed -> "local-network-not-allowed"
        is ProviderError.QuotaOrPolicy -> "quota-or-policy"
        is ProviderError.BadRequest -> "bad-request"
        ProviderError.BadCredential -> "bad-credential"
        ProviderError.Malformed -> "malformed"
    }
}
```

- [ ] **Step 4: Write the redaction of the model's fields**

Create `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/ModelOutput.kt`:

```kotlin
package dev.kestrel.agent.transcript

import dev.kestrel.providers.chat.AssistantPart
import dev.kestrel.providers.chat.ChatResponse
import dev.kestrel.safety.Redactor
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The model's own fields of one response as Kestrel keeps them (spec 22.2.2; plan 8A): its text, its plain reasoning
 * summary, its calls with their arguments, and the raw text of a call that the adapter could not use, each redacted with
 * the run's [Redactor], whose vault gives a value its one placeholder. The adapter decoded the arguments' JSON already, so
 * an escaped value such as `\u0034\u0031…` is redacted as the model meant it; each string value and each number is
 * redacted, and a number that held a value becomes its placeholder's text. A raw call's text is decoded as JSON first, or
 * else its `\uXXXX` escapes are read before it is redacted. [hidden] says that the redaction changed a field, so that the
 * transcript says "Kestrel hid values like codes in what the model wrote". The response, which the provider's history
 * keeps, is never changed. The activity log's reply entries use the same rule ([text], [arguments]). toString prints only
 * counts.
 */
class ModelOutput private constructor(
    val text: String?,
    val thinking: ThinkingKind,
    val summary: String?,
    val calls: List<ModelCall>,
    val unusable: UnusableCall?,
    val hidden: Boolean,
) {
    override fun toString(): String =
        "ModelOutput(text=${text?.length}, thinking=$thinking, calls=${calls.size}, unusable=${unusable != null}, hidden=$hidden)"

    companion object {
        fun of(response: ChatResponse, redactor: Redactor): ModelOutput {
            var hidden = false
            fun <T> kept(original: T, redacted: T): T {
                if (original != redacted) hidden = true
                return redacted
            }
            val parts = response.message.parts
            val text = parts.filterIsInstance<AssistantPart.Text>().takeIf { it.isNotEmpty() }
                ?.joinToString("\n") { it.text }
                ?.let { kept(it, text(it, redactor)) }
            val summary = response.reasoningSummary?.let { kept(it, text(it, redactor)) }
            val thinking = when {
                summary != null -> ThinkingKind.SUMMARY
                parts.any { it is AssistantPart.Reasoning } || response.usage.reasoning > 0 -> ThinkingKind.UNREADABLE
                else -> ThinkingKind.NONE
            }
            val calls = parts.filterIsInstance<AssistantPart.ToolCall>().map { ModelCall(it.id, it.name, kept(it.arguments, arguments(it.arguments, redactor))) }
            val unusable = response.invalidToolCall?.let { UnusableCall(it.kind, kept(it.text, raw(it.text, redactor))) }
            return ModelOutput(text, thinking, summary, calls, unusable, hidden)
        }

        /** The model's [text], redacted. */
        fun text(text: String, redactor: Redactor): String = redactor.redact(text)

        /** A call's [arguments] with each string value and each number redacted, at any depth. */
        fun arguments(arguments: JsonObject, redactor: Redactor): JsonObject = redacted(arguments, redactor) as JsonObject

        /** A raw call's [text], decoded as JSON and redacted as arguments are, or else read with its escapes and redacted. */
        fun raw(text: String, redactor: Redactor): String = try {
            redacted(Json.parseToJsonElement(text), redactor).toString()
        } catch (e: SerializationException) {
            redactor.redact(ESCAPE.replace(text) { it.groupValues[1].toInt(16).toChar().toString() })
        }

        private fun redacted(element: JsonElement, redactor: Redactor): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.mapValues { (_, value) -> redacted(value, redactor) })
            is JsonArray -> JsonArray(element.map { redacted(it, redactor) })
            is JsonNull -> element
            is JsonPrimitive -> when {
                element.isString -> JsonPrimitive(redactor.redact(element.content))
                element.booleanOrNull != null -> element
                else -> redactor.redact(element.content).let { if (it == element.content) element else JsonPrimitive(it) }
            }
        }

        private val ESCAPE = Regex("""\\u([0-9a-fA-F]{4})""")
    }
}
```

- [ ] **Step 5: Give the run's context in its parts**

In `core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskText.kt`, replace:

```kotlin
import dev.kestrel.agent.observe.WrittenBy
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.TaskAllowance
```

with:

```kotlin
import dev.kestrel.agent.observe.WrittenBy
import dev.kestrel.agent.transcript.InputPart
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.TaskAllowance

/**
 * A run's context in its parts, each as it entered the run (spec 22.2.1; plan 8A): the test-mode note, the records
 * block, the memory's facts and its route notes. [text] is the request's context, the parts in their order apart by
 * [TurnEvent.RunInput.CONTEXT_SEPARATOR], so that the run's input gives it back.
 */
internal class RunContext(val parts: List<InputPart>) {
    val text: Redacted = Redacted.kestrel(parts.joinToString(TurnEvent.RunInput.CONTEXT_SEPARATOR) { it.text })

    override fun toString(): String = "RunContext(parts=${parts.map { it.kind }})"
}
```

and replace:

```kotlin
    fun context(task: TaskRequest, testMode: Boolean, memory: MemoryContext?, redactor: Redactor): Redacted? {
        val parts = listOfNotNull(TEST_MODE_NOTE.takeIf { testMode }, task.conversation?.text, memory?.facts?.let(redactor::redact), memory?.notes?.text)
        return parts.takeIf { it.isNotEmpty() }?.let { Redacted.kestrel(it.joinToString("\n\n")) }
    }
```

with:

```kotlin
    fun context(task: TaskRequest, testMode: Boolean, memory: MemoryContext?, redactor: Redactor): RunContext? {
        val parts = listOfNotNull(
            TEST_MODE_NOTE.takeIf { testMode }?.let { InputPart(InputPartKind.TEST_MODE, it) },
            task.conversation?.let { InputPart(InputPartKind.RECORDS, it.text) },
            memory?.facts?.let { InputPart(InputPartKind.FACTS, redactor.redact(it)) },
            memory?.notes?.let { InputPart(InputPartKind.ROUTE_NOTES, it.text) },
        )
        return parts.takeIf { it.isNotEmpty() }?.let(::RunContext)
    }
```

In `core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt`, replace:

```kotlin
        shared?.let { sent(it.text) }
        sent(message.text)
        conversation = Conversation(
            system = if (quoting.marked) SystemPrompt.MARKED else SystemPrompt.TEXT,
            tools = Tools.ALL,
            context = shared,
```

with:

```kotlin
        shared?.let { sent(it.text.text) }
        sent(message.text)
        conversation = Conversation(
            system = if (quoting.marked) SystemPrompt.MARKED else SystemPrompt.TEXT,
            tools = Tools.ALL,
            context = shared?.text,
```

The request's context is the same text as before: the parts in the same order, apart by the same `"\n\n"`. The golden prompts and every request test show it.

- [ ] **Step 6: Run the agent's tests**

Run: `scripts\gradle.ps1 :core:agent:test`
Expected: PASS, G₀ + 8 tests (385), with `TurnEventTest` 3 and `ModelOutputTest` 5; every other test, the golden system prompt and the golden observations among them, as before.

- [ ] **Step 7: Write the events into the spec**

In `docs/superpowers/specs/2026-11-12-kestrel-design.md`, replace:

```text
- **Events.** A `TurnEvent` (`:core:agent`, emitted through `GoalPort`, which `RunTrace` already uses) is one of:
  - `RunStarted` (run, kind, cause, model choice);
  - `RunInput` (run; the exact parts of its first request after the system prompt, as they entered the run's messages: the standing block, the context, the task message, including a resumed goal's own lines or a failed routine's note, and the first observation; and the references with their revision ids). Every run has one, a resumed run and the agent's run after a routine's failure included, so that the first action of every run can be explained from the transcript alone;
  - `RequestSent` (request, run, step, model role and id);
  - `ResponseReceived` (request, latency, the model's text, the reasoning summary, the calls with their ids and arguments, and the usage and cost of this response);
  - `CallDecided` (call, the safety check's verdict, the question and the owner's answer);
  - `ResultSent` (call, status, the result line, the observation or data result as sent, whether a screenshot went, and the action's duration);
  - `GuidanceArrived` (run, step, the guidance as sent, its references);
  - `OwnerLine` and `KestrelLine` (the lines that the record also keeps);
  - `RunEnded` (run, end, totals).
- **One order.** The conversation gives every event the next number of one sequence (`seq`) per conversation when it stores it, so that the screen orders events from several runs, the owner's lines and the cards by one rule, also across a restart.
```

with:

```text
- **Events.** A `TurnEvent` (`:core:agent`, package `dev.kestrel.agent.transcript`, emitted through `GoalPort.event` beside `RunTrace`'s traces) is one of:
  - `RunStarted` (run, kind, cause, the profile's provider and its two models; a routine's run names its routine; plan 8B adds the model choice);
  - `RunInput` (run; the exact parts of its first request after the system prompt, as they entered the run's messages: the context's parts (the test-mode note, the records block, the memory's facts and its route notes), the task message, including a resumed goal's own lines or a failed routine's note, and the first observation; from plan 8C also the standing block and the references with their revision ids). Every agent's run has one, a resumed run and the agent's run after a routine's failure included, so that the first action of every run can be explained from the transcript alone. A routine's run sends no request, so it has none;
  - `RequestSent` (request, run, step, model role and id, the steps whose observation it carried as their one-line summary, and how many earlier steps it left out, so that the screen can say when a step was shrunk also when the history only grows or a local model's budget left steps out);
  - `ResponseReceived` (request, latency, the model's text, the reasoning summary or that the thinking was not readable, the calls with their ids and arguments, a call that the adapter could not use, and the usage and cost of this response);
  - `RequestFailed` (request, the provider error's kind by a fixed word, such as `timeout` or `bad-request`, or `cancelled` when the run ended while the request waited);
  - `CallDecided` (call, the safety check's verdict and category, the question, the hand-over's words or the block's reason, and the owner's answer);
  - `ResultSent` (call, status, the result line, the observation or data result as sent, whether a screenshot went, and the action's duration);
  - `MessageSent` (run, step, a message that Kestrel added to the history without a call: the owner's steering as the model got it, the screen after a pause, or the re-prompt after a reply without a usable call);
  - `GuidanceArrived` (run, step, the guidance as sent, its references), from plan 8C;
  - `RunEnded` (run, end, totals).

  A run starts when Kestrel commits to it: a routine's run when its routine matched, the agent's run when its first request is built; a task that ends before either shows no run. The conversation keeps the record's lines in the same store: its own union, `TranscriptEvent` (`:core:conversation`), holds a run's `TurnEvent`, an `OwnerLine` or a `KestrelLine`, and the conversation makes a line's event from each change of a record, because the lines' kinds are the record's.
- **One order.** The conversation's store gives every event the next number of one sequence (`seq`) per conversation in the transaction that stores it, so that the screen orders events from several runs, the owner's lines and the cards by one rule, also across a restart.
```

and replace:

```text
the model's text, the reasoning summary, and each string value of the arguments after their JSON is decoded (so an escaped value such as `\u0034\u0031…` is read as the model meant it).
```

with:

```text
the model's text, the reasoning summary, each string value and each number of the arguments after their JSON is decoded (so an escaped value such as `\u0034\u0031…` is read as the model meant it), and the raw text of a call that the adapter could not use, decoded the same way.
```

- [ ] **Step 8: Commit**

```powershell
git add core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt core/agent/src/main/kotlin/dev/kestrel/agent/transcript/ModelOutput.kt core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskText.kt core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt core/agent/src/test/kotlin/dev/kestrel/agent/transcript/TurnEventTest.kt core/agent/src/test/kotlin/dev/kestrel/agent/transcript/ModelOutputTest.kt docs/superpowers/specs/2026-11-12-kestrel-design.md
git commit -m "feat(agent): the run's events for the transcript, its input in parts, and the redaction of the model's fields; spec 22.2.2; :core:agent +8 (plan 8A)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
scripts\gradle.ps1 --stop
```

---

### Task 3: Database version 5: the table `turn_events`, its DAO and its encrypted store

**Files:**
- Create: `core/privacy/src/main/kotlin/dev/kestrel/privacy/db/TurnEventRow.kt`, `core/privacy/src/main/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStore.kt`, `core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/MemoryKey.kt` (moved out of `ConversationArchiveStoreTest.kt`); Room writes `core/privacy/schemas/dev.kestrel.privacy.db.KestrelDatabase/5.json`, and Step 6 copies it to `core/privacy/src/test/resources/released-schemas/5.json`
- Modify: `core/privacy/src/main/kotlin/dev/kestrel/privacy/db/KestrelDatabase.kt`, `core/privacy/src/main/kotlin/dev/kestrel/privacy/PrivacyStore.kt`, `core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/ConversationArchiveStoreTest.kt`
- Test: `core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStoreTest.kt` (new), `core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/KestrelDatabaseTest.kt`, `KestrelDatabaseMigrationTest.kt`, `PrivacyStoreTest.kt`, `ReleasedSchemaTest` (unchanged; it fails until the frozen copy exists)

**Interfaces:**
- Consumes: `KestrelDatabase` at version 4 (`VERSION = 4`, `autoMigrations` 1→2, 2→3, 3→4, `KestrelDatabase.build` with `SecureDeletion`), `ConversationRow`, `ConversationDao.isEmpty`, `ErasableKey` with `storing` and `withExisting`, `KeystoreErasableKey.of(KeystoreKeys.CONVERSATIONS_KEY)`, `AesGcmFieldCipher`.
- Produces:
  - `class TurnEventRow(id, conversationId, seq, command, runId, kind, atMillis, summary, details: ByteArray?)`, table `turn_events`, foreign key `conversation_id` → `conversations.id` `ON DELETE CASCADE`, unique index (`conversation_id`, `seq`).
  - `abstract class TurnEventDao` with `append(rows, detailsLimit): List<Long>` (one transaction: each row gets its conversation's next `seq`, then each conversation's details are kept within `detailsLimit` by clearing the oldest), `page(conversation, afterSeq, limit): List<TurnEventSummaryRead>` and `details(conversation, seq): TurnEventDetailsRead?`.
  - `KestrelDatabase` at version 5 with `AutoMigration(from = 4, to = 5)` and `turnEventDao()`; `5.json` and its frozen copy.
  - `class TurnEventArchiveStore(dao, key, nothingStored, dispatcher)` with `append(events: List<PlainTurnEvent>, detailsLimit): List<Long>`, `page(conversation, afterSeq, limit): List<StoredTurnSummary>` and `details(conversation, seq): StoredTurnDetails` (`Readable`, `Removed`, `FailedCheck`, `Gone`); `PrivacyStore.transcript`.
  - `internal class MemoryKey` and `MemoryKeystore` in `:core:privacy`'s JVM tests, for both archive stores' tests.

Counts: `:core:privacy` JVM P₀ + 6 (118 with P₀ = 112; `TurnEventArchiveStoreTest` 6); `:core:privacy` device PD₀ + 6 (45 with PD₀ = 39: `KestrelDatabaseTest` 14 + 3, `KestrelDatabaseMigrationTest` 4 + 2, `PrivacyStoreTest` 6 + 1).

- [ ] **Step 1: Move the memory key into a file of its own**

`TurnEventArchiveStoreTest` needs the same key in memory as `ConversationArchiveStoreTest`, so it moves unchanged and becomes `internal`.

Create `core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/MemoryKey.kt`:

```kotlin
package dev.kestrel.privacy.conversations

import dev.kestrel.privacy.crypto.ErasableKey
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * What Keystore holds for one alias, which every process's key object of it shares: the key, made when there is none,
 * and deleted by an erasure; [erased] counts the erasures of a key that existed, so that a first change that finds no
 * key to erase does not count. The next [failingErasures] erasures throw, as Keystore may, and keep the key.
 */
internal class MemoryKeystore {
    var key: SecretKey? = null
    var failingErasures = 0
    var erased = 0
    var made = 0
}

/** An [ErasableKey] in memory: this process's key object of [keystore]'s entry. */
internal class MemoryKey(private val keystore: MemoryKeystore = MemoryKeystore()) : ErasableKey() {
    var failingErasures: Int
        get() = synchronized(keystore) { keystore.failingErasures }
        set(value) = synchronized(keystore) { keystore.failingErasures = value }

    val erased: Int get() = synchronized(keystore) { keystore.erased }

    val made: Int get() = synchronized(keystore) { keystore.made }

    val exists: Boolean get() = synchronized(keystore) { keystore.key != null }

    /** The key object of the same Keystore entry in the next process, which knows nothing of this one's checks. */
    fun inTheNextProcess() = MemoryKey(keystore)

    override fun get(): SecretKey = synchronized(keystore) {
        keystore.key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
            keystore.key = it
            keystore.made++
        }
    }

    override fun <T> withExisting(block: (SecretKey?) -> T): T = synchronized(keystore) { block(keystore.key) }

    override fun erase() = synchronized(keystore) {
        if (keystore.failingErasures > 0) {
            keystore.failingErasures--
            throw KeyStoreException("the key could not be deleted")
        }
        if (keystore.key != null) keystore.erased++
        keystore.key = null
    }
}
```

In `core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/ConversationArchiveStoreTest.kt`, replace:

```kotlin
    private fun laterFormat() = byteArrayOf(2) + ByteArray(40)
}

/**
 * What Keystore holds for one alias, which every process's key object of it shares: the key, made when there is none,
 * and deleted by an erasure; [erased] counts the erasures of a key that existed, so that a first change that finds no
 * key to erase does not count. The next [failingErasures] erasures throw, as Keystore may, and keep the key.
 */
private class MemoryKeystore {
    var key: SecretKey? = null
    var failingErasures = 0
    var erased = 0
    var made = 0
}

/** An [ErasableKey] in memory: this process's key object of [keystore]'s entry. */
private class MemoryKey(private val keystore: MemoryKeystore = MemoryKeystore()) : ErasableKey() {
    var failingErasures: Int
        get() = synchronized(keystore) { keystore.failingErasures }
        set(value) = synchronized(keystore) { keystore.failingErasures = value }

    val erased: Int get() = synchronized(keystore) { keystore.erased }

    val made: Int get() = synchronized(keystore) { keystore.made }

    val exists: Boolean get() = synchronized(keystore) { keystore.key != null }

    /** The key object of the same Keystore entry in the next process, which knows nothing of this one's checks. */
    fun inTheNextProcess() = MemoryKey(keystore)

    override fun get(): SecretKey = synchronized(keystore) {
        keystore.key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
            keystore.key = it
            keystore.made++
        }
    }

    override fun <T> withExisting(block: (SecretKey?) -> T): T = synchronized(keystore) { block(keystore.key) }

    override fun erase() = synchronized(keystore) {
        if (keystore.failingErasures > 0) {
            keystore.failingErasures--
            throw KeyStoreException("the key could not be deleted")
        }
        if (keystore.key != null) keystore.erased++
        keystore.key = null
    }
}
```

with:

```kotlin
    private fun laterFormat() = byteArrayOf(2) + ByteArray(40)
}
```

and in the same file replace:

```kotlin
import java.security.KeyStoreException
import java.util.concurrent.atomic.AtomicInteger
```

with:

```kotlin
import java.util.concurrent.atomic.AtomicInteger
```

and replace:

```kotlin
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
```

with:

```kotlin
import javax.crypto.SecretKey
```

Run: `scripts\gradle.ps1 :core:privacy:testDebugUnitTest`
Expected: PASS, P₀ tests (112), `ConversationArchiveStoreTest` 25: the move changes no test.

- [ ] **Step 2: Write the failing JVM tests of the store**

Create `core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStoreTest.kt`:

```kotlin
package dev.kestrel.privacy.conversations

import dev.kestrel.privacy.db.DetailsSize
import dev.kestrel.privacy.db.TurnEventDao
import dev.kestrel.privacy.db.TurnEventDetailsRead
import dev.kestrel.privacy.db.TurnEventRow
import dev.kestrel.privacy.db.TurnEventSummaryRead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transcript's encrypted store (spec 22.2.3; plan 8A) on the DAO's own transaction, with a fake of its queries. */
class TurnEventArchiveStoreTest {
    private val conversations = mutableSetOf("a", "b")
    private val dao = FakeTurnEventDao { conversations }
    private val key = MemoryKey()
    private val store = TurnEventArchiveStore(dao, key, nothingStored = { false }, dispatcher = Dispatchers.Unconfined)

    private fun event(id: String, conversation: String = "a", summary: String = "summary of $id", details: String = "details of $id") =
        PlainTurnEvent(id, conversation, command = 1, runId = "run-1", kind = "result-sent", atMillis = 5, summary = summary.encodeToByteArray(), details = details.encodeToByteArray())

    // Spec 22.2.2: one sequence per conversation, from the table, so that it goes on in the next process.
    @Test
    fun appendNumbersEachConversationsEventsFrom1InTheirOrderAndAPageReadsThemAfterASeq() = runTest {
        assertEquals(listOf(1L, 2L, 1L, 3L), store.append(listOf(event("e1"), event("e2"), event("e3", "b"), event("e4")), LIMIT))
        val restarted = TurnEventArchiveStore(dao, key.inTheNextProcess(), nothingStored = { false }, dispatcher = Dispatchers.Unconfined)
        assertEquals(listOf(4L), restarted.append(listOf(event("e5")), LIMIT))

        val page = store.page("a", afterSeq = 1, limit = 2)

        assertEquals(listOf("e2" to 2L, "e4" to 3L), page.map { it.id to it.seq })
        assertEquals("summary of e2", page.first().summary!!.decodeToString())
        assertEquals(listOf("run-1", "run-1"), page.map { it.runId })
        assertEquals("details of e4", (store.details("a", 3) as StoredTurnDetails.Readable).details.decodeToString())
        assertEquals(StoredTurnDetails.Gone, store.details("a", 99))
    }

    // Spec 22.2.3; plan 8A: each column is bound to its row's id and its own name, so neither can be moved.
    @Test
    fun eachColumnIsEncryptedUnderItsRowAndItsNameSoThatNeitherCanBeMoved() = runTest {
        store.append(listOf(event("e1", summary = "Ambar at 8", details = "Ambar at 8, the whole step"), event("e2")), LIMIT)
        val stored = dao.rows.associateBy { it.id }
        assertFalse(stored.getValue("e1").summary.decodeToString(throwOnInvalidSequence = false).contains("Ambar"))
        assertFalse(stored.getValue("e1").details!!.decodeToString(throwOnInvalidSequence = false).contains("Ambar"))

        // e2's summary in e1's summary column, and e1's summary in its own details column.
        dao.rows.replaceAll { row ->
            if (row.id != "e1") row else TurnEventRow(row.id, row.conversationId, row.seq, row.command, row.runId, row.kind, row.atMillis, stored.getValue("e2").summary, row.summary)
        }

        assertNull(store.page("a", 0, 10).first { it.id == "e1" }.summary)
        assertEquals(StoredTurnDetails.FailedCheck, store.details("a", 1))
    }

    // Spec 22.2.3: the bound per conversation clears the oldest events' details and keeps their summaries.
    @Test
    fun theBoundClearsTheDetailsOfTheOldestEventsAndKeepsTheirSummaries() = runTest {
        store.append(listOf(event("e1"), event("e2"), event("e3", "b")), LIMIT)
        val size = dao.rows.first().details!!.size.toLong()

        store.append(listOf(event("e4")), detailsLimit = 2 * size)

        val page = store.page("a", 0, 10)
        assertEquals(listOf(true, false, false), page.map { it.removed })
        assertEquals("summary of e1", page.first().summary!!.decodeToString())
        assertEquals(StoredTurnDetails.Removed, store.details("a", 1))
        assertFalse(store.page("b", 0, 10).single().removed)
    }

    // Plan 8A: an event of a conversation that does not exist is refused by the table's key, and the whole append with it.
    @Test
    fun anEventNeedsItsConversationAndAnAppendThatFailsStoresNothing() = runTest {
        val failure = runCatching { store.append(listOf(event("e1"), event("e2", "gone")), LIMIT) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(dao.rows.isEmpty())
    }

    // Design 9.7 of sub-project 7: a read decrypts with the key as it is and never makes one.
    @Test
    fun aReadWithoutTheKeyMakesNoKeyAndFindsTheEventsUnreadable() = runTest {
        store.append(listOf(event("e1")), LIMIT)
        key.erase()

        assertNull(store.page("a", 0, 10).single().summary)
        assertEquals(StoredTurnDetails.FailedCheck, store.details("a", 1))
        assertFalse(key.exists)
    }

    // Design 9.7 of sub-project 7: the first store of a process erases a key that "delete history" left behind.
    @Test
    fun theFirstAppendOfAProcessErasesAKeyThatAnEmptyArchiveKept() = runTest {
        key.get()
        val made = key.made
        val next = TurnEventArchiveStore(dao, key.inTheNextProcess(), nothingStored = { true }, dispatcher = Dispatchers.Unconfined)

        next.append(listOf(event("e1")), LIMIT)

        assertEquals(1, key.erased)
        assertEquals(made + 1, key.made)
    }

    private companion object {
        const val LIMIT = 1_000_000L
    }
}

/**
 * Mimics the SQL of [TurnEventDao], its foreign key and its unique index included; KestrelDatabaseTest checks the real
 * queries on a device. Its append is the DAO's own, run in a transaction of the fake's, which puts the rows back when it
 * throws, as SQLite's does.
 */
private class FakeTurnEventDao(private val conversations: () -> Set<String>) : TurnEventDao() {
    val rows = mutableListOf<TurnEventRow>()

    override fun append(rows: List<TurnEventRow>, detailsLimit: Long): List<Long> {
        val before = this.rows.toList()
        return try {
            super.append(rows, detailsLimit)
        } catch (e: Exception) {
            this.rows.clear()
            this.rows += before
            throw e
        }
    }

    override fun page(conversation: String, afterSeq: Long, limit: Int): List<TurnEventSummaryRead> =
        rows.filter { it.conversationId == conversation && it.seq > afterSeq }.sortedBy { it.seq }.take(limit)
            .map { TurnEventSummaryRead(it.id, it.seq, it.command, it.runId, it.kind, it.atMillis, it.summary, it.details == null) }

    override fun details(conversation: String, seq: Long): TurnEventDetailsRead? =
        rows.firstOrNull { it.conversationId == conversation && it.seq == seq }?.let { TurnEventDetailsRead(it.id, it.details) }

    override fun lastSeq(conversation: String): Long = rows.filter { it.conversationId == conversation }.maxOfOrNull { it.seq } ?: 0

    override fun insert(row: TurnEventRow) {
        check(row.conversationId in conversations()) { "FOREIGN KEY constraint failed" }
        check(rows.none { it.conversationId == row.conversationId && it.seq == row.seq }) { "UNIQUE constraint failed" }
        rows += row
    }

    override fun detailsBytes(conversation: String): Long = rows.filter { it.conversationId == conversation }.sumOf { it.details?.size?.toLong() ?: 0 }

    override fun oldestDetails(conversation: String, limit: Int): List<DetailsSize> =
        rows.filter { it.conversationId == conversation && it.details != null }.sortedBy { it.seq }.take(limit).map { DetailsSize(it.id, it.details!!.size.toLong()) }

    override fun clearDetails(ids: List<String>): Int {
        var cleared = 0
        rows.replaceAll { row ->
            if (row.id !in ids) row else TurnEventRow(row.id, row.conversationId, row.seq, row.command, row.runId, row.kind, row.atMillis, row.summary, null).also { cleared++ }
        }
        return cleared
    }
}
```

Run: `scripts\gradle.ps1 :core:privacy:testDebugUnitTest`
Expected: FAIL, the compiler reports `Unresolved reference` for `TurnEventDao`, `TurnEventRow`, `TurnEventArchiveStore`, `PlainTurnEvent` and the reads.

- [ ] **Step 3: Write the table, its DAO and version 5**

From this step until Task 5, Step 10, no agent installs any build on kestrel-api37 ("The order of the plans"): before it, the controller has told plan 8G's controller so, and has checked that no install of 8G's runs.

Create `core/privacy/src/main/kotlin/dev/kestrel/privacy/db/TurnEventRow.kt`:

```kotlin
package dev.kestrel.privacy.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * One event of a conversation's transcript (spec 22.2.3; plan 8A, version 5 of the database). The plain columns keep and
 * order it: its random 128-bit id, its conversation, its number in the conversation's one sequence ([seq]), the number of
 * the command's record, its run, its kind and its time. [summary] (what a collapsed row shows) and [details] (the whole
 * event, compressed with Deflate) are encrypted under the key kestrel.conversations, each bound to the row's id and its
 * column; [details] is null once the bound of a conversation cleared it. The foreign key deletes a conversation's events
 * in the statement that deletes the conversation, so in its transaction, whichever deletion it is, and refuses an event of
 * a conversation that does not exist.
 */
@Entity(
    tableName = "turn_events",
    foreignKeys = [ForeignKey(entity = ConversationRow::class, parentColumns = ["id"], childColumns = ["conversation_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["conversation_id", "seq"], unique = true)],
)
class TurnEventRow(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    val seq: Long,
    val command: Int,
    @ColumnInfo(name = "run_id") val runId: String?,
    val kind: String,
    @ColumnInfo(name = "at_millis") val atMillis: Long,
    val summary: ByteArray,
    val details: ByteArray?,
)

/** An event as a page gives it: its plain columns, its summary, and whether its details were [removed]. */
class TurnEventSummaryRead(
    val id: String,
    val seq: Long,
    val command: Int,
    @ColumnInfo(name = "run_id") val runId: String?,
    val kind: String,
    @ColumnInfo(name = "at_millis") val atMillis: Long,
    val summary: ByteArray,
    val removed: Boolean,
)

/** An event's details as one read gives them: null once the bound cleared them. */
class TurnEventDetailsRead(val id: String, val details: ByteArray?)

/** An event's id and the size of its details as stored. */
class DetailsSize(val id: String, val size: Long)

/**
 * The transcript's table (spec 22.2.3; plan 8A). Its functions block: `TurnEventArchiveStore` calls them on its own
 * dispatcher. [append] is one transaction, so that the numbers of a conversation stay one sequence and its details stay
 * within their bound whatever runs beside it. A summary is small and details hold at most 64 KB compressed, so every row
 * fits Android's cursor window of 2 MB, and a page of [100] summaries too.
 */
@Dao
abstract class TurnEventDao {
    /**
     * Stores [rows] in one transaction, in their order, each with its conversation's next number, whatever [rows] holds as
     * `seq`, and returns the numbers. Then each conversation that it touched keeps at most [detailsLimit] bytes of details:
     * its oldest events' details are cleared until it fits, and their summaries stay. An event of a conversation that does
     * not exist fails the foreign key, and the transaction stores nothing.
     */
    @Transaction
    open fun append(rows: List<TurnEventRow>, detailsLimit: Long): List<Long> {
        val next = HashMap<String, Long>()
        val numbers = rows.map { row ->
            val seq = next.getOrPut(row.conversationId) { lastSeq(row.conversationId) } + 1
            next[row.conversationId] = seq
            insert(TurnEventRow(row.id, row.conversationId, seq, row.command, row.runId, row.kind, row.atMillis, row.summary, row.details))
            seq
        }
        for (conversation in next.keys) keepWithin(conversation, detailsLimit)
        return numbers
    }

    /** The summaries of [conversation]'s events after [afterSeq], in their order, at most [limit]. */
    @Query("SELECT id, seq, command, run_id, kind, at_millis, summary, details IS NULL AS removed FROM turn_events WHERE conversation_id = :conversation AND seq > :afterSeq ORDER BY seq ASC LIMIT :limit")
    abstract fun page(conversation: String, afterSeq: Long, limit: Int): List<TurnEventSummaryRead>

    /** The details of [conversation]'s event [seq], or null when there is no such event. */
    @Query("SELECT id, details FROM turn_events WHERE conversation_id = :conversation AND seq = :seq")
    abstract fun details(conversation: String, seq: Long): TurnEventDetailsRead?

    // The details of the oldest events go first, a batch at a time, until the conversation's details fit [limit].
    private fun keepWithin(conversation: String, limit: Long) {
        var over = detailsBytes(conversation) - limit
        while (over > 0) {
            val oldest = oldestDetails(conversation, CLEAR_BATCH)
            if (oldest.isEmpty()) return
            val cleared = mutableListOf<String>()
            for (event in oldest) {
                if (over <= 0) break
                cleared += event.id
                over -= event.size
            }
            clearDetails(cleared)
        }
    }

    @Query("SELECT COALESCE(MAX(seq), 0) FROM turn_events WHERE conversation_id = :conversation")
    protected abstract fun lastSeq(conversation: String): Long

    @Insert
    protected abstract fun insert(row: TurnEventRow)

    @Query("SELECT COALESCE(SUM(length(details)), 0) FROM turn_events WHERE conversation_id = :conversation")
    protected abstract fun detailsBytes(conversation: String): Long

    @Query("SELECT id, length(details) AS size FROM turn_events WHERE conversation_id = :conversation AND details IS NOT NULL ORDER BY seq ASC LIMIT :limit")
    protected abstract fun oldestDetails(conversation: String, limit: Int): List<DetailsSize>

    @Query("UPDATE turn_events SET details = NULL WHERE id IN (:ids)")
    protected abstract fun clearDetails(ids: List<String>): Int

    private companion object {
        const val CLEAR_BATCH = 64
    }
}
```

In `core/privacy/src/main/kotlin/dev/kestrel/privacy/db/KestrelDatabase.kt`, replace:

```kotlin
/**
 * Version 2 adds the table `credentials` (sub-project 4), version 3 the tables `conversations` and `conversation_index`
 * (plan 7C of sub-project 7), and version 4 the column `open` of `log_entries`, which marks a network entry whose request
 * has not ended (plan 6D of sub-project 6). Room migrates each earlier version by itself. A released version never
 * changes, because a phone that holds it could not open it any more: a change of an entity needs a new version and its
 * migration (`ReleasedSchemaTest` checks this against the released schemas).
 */
@Database(
    entities = [LogEntryRow::class, SettingRow::class, CredentialRow::class, ConversationRow::class, ConversationIndexRow::class],
    version = KestrelDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4)],
)
abstract class KestrelDatabase : RoomDatabase() {
    abstract fun logDao(): LogDao

    abstract fun settingsDao(): SettingsDao

    abstract fun credentialsDao(): CredentialsDao

    abstract fun conversationDao(): ConversationDao
```

with:

```kotlin
/**
 * Version 2 adds the table `credentials` (sub-project 4), version 3 the tables `conversations` and `conversation_index`
 * (plan 7C of sub-project 7), version 4 the column `open` of `log_entries`, which marks a network entry whose request
 * has not ended (plan 6D of sub-project 6), and version 5 the table `turn_events` of the transcript, whose foreign key
 * deletes a conversation's events with it (plan 8A of sub-project 8). Room migrates each earlier version by itself, and
 * turns on SQLite's foreign keys when it opens a database that has one. A released version never changes, because a
 * phone that holds it could not open it any more: a change of an entity needs a new version and its migration
 * (`ReleasedSchemaTest` checks this against the released schemas).
 */
@Database(
    entities = [LogEntryRow::class, SettingRow::class, CredentialRow::class, ConversationRow::class, ConversationIndexRow::class, TurnEventRow::class],
    version = KestrelDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5)],
)
abstract class KestrelDatabase : RoomDatabase() {
    abstract fun logDao(): LogDao

    abstract fun settingsDao(): SettingsDao

    abstract fun credentialsDao(): CredentialsDao

    abstract fun conversationDao(): ConversationDao

    abstract fun turnEventDao(): TurnEventDao
```

and replace:

```kotlin
        const val VERSION = 4
```

with:

```kotlin
        const val VERSION = 5
```

- [ ] **Step 4: Write the encrypted store**

Create `core/privacy/src/main/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStore.kt`:

```kotlin
package dev.kestrel.privacy.conversations

import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.ErasableKey
import dev.kestrel.privacy.db.TurnEventDao
import dev.kestrel.privacy.db.TurnEventRow
import dev.kestrel.privacy.db.TurnEventSummaryRead
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.crypto.AEADBadTagException

/** An event to store: its plain fields and its two payloads, which the store encrypts. toString prints only sizes. */
class PlainTurnEvent(
    val id: String,
    val conversation: String,
    val command: Int,
    val runId: String?,
    val kind: String,
    val atMillis: Long,
    val summary: ByteArray,
    val details: ByteArray,
) {
    override fun toString(): String = "PlainTurnEvent(kind=$kind, command=$command, summary=${summary.size} bytes, details=${details.size} bytes)"
}

/** An event's summary as a page reads it: [summary] is null when it failed its check; [removed] says that its details went. */
class StoredTurnSummary(
    val id: String,
    val seq: Long,
    val command: Int,
    val runId: String?,
    val kind: String,
    val atMillis: Long,
    val summary: ByteArray?,
    val removed: Boolean,
) {
    override fun toString(): String = "StoredTurnSummary(seq=$seq, kind=$kind, summary=${summary?.size}, removed=$removed)"
}

/** An event's details as one read gives them. */
sealed interface StoredTurnDetails {
    class Readable(val details: ByteArray) : StoredTurnDetails {
        override fun toString(): String = "Readable(${details.size} bytes)"
    }

    /** The bound of the conversation cleared them (spec 22.2.3). */
    data object Removed : StoredTurnDetails

    /** They failed their check: moved, damaged, in a format that this version cannot read, or their key was erased. */
    data object FailedCheck : StoredTurnDetails

    /** There is no such event, or its conversation was deleted. */
    data object Gone : StoredTurnDetails
}

/**
 * The transcript's events in their encrypted table (spec 22.2.3; plan 8A), beside the archive of conversations and under
 * its key, kestrel.conversations: one [ErasableKey] object per process ([dev.kestrel.privacy.crypto.KeystoreErasableKey.of])
 * gives both stores one guard, so that "delete history" never erases the key between an event's encryption and its row.
 * The summary is bound to `turn_events/<id>/summary` and the details to `turn_events/<id>/details`, so that neither can
 * be moved to another row or to the other column. It knows only bytes: `:core:conversation` gives the summary's JSON and
 * the details compressed. An append encrypts on [dispatcher] under the key's guard; the first store of a process erases
 * a key that an empty archive kept, which [nothingStored] (the conversations' tables are empty) tells. A read decrypts
 * with the key as it is and never makes one; it stops between two rows when its caller is cancelled. Deleting events is
 * the conversations' tables' business: the foreign key takes them with their conversation.
 */
class TurnEventArchiveStore(
    private val dao: TurnEventDao,
    private val key: ErasableKey,
    private val nothingStored: () -> Boolean,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val sealing = AesGcmFieldCipher { key.get() }

    /** Stores [events] in one transaction and returns their numbers; see `TurnEventDao.append` for [detailsLimit]. */
    suspend fun append(events: List<PlainTurnEvent>, detailsLimit: Long): List<Long> =
        key.storing(dispatcher, nothingStored) {
            dao.append(events.map { event ->
                TurnEventRow(
                    event.id, event.conversation, 0, event.command, event.runId, event.kind, event.atMillis,
                    sealing.encrypt(event.summary, associatedData(event.id, SUMMARY)),
                    sealing.encrypt(event.details, associatedData(event.id, DETAILS)),
                )
            }, detailsLimit)
        }

    /** The summaries of [conversation]'s events after [afterSeq], in their order, at most [limit], each decrypted. */
    suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<StoredTurnSummary> =
        withContext(dispatcher) {
            dao.page(conversation, afterSeq, limit).map { row ->
                ensureActive()
                summary(row)
            }
        }

    /** The details of [conversation]'s event [seq], decrypted. */
    suspend fun details(conversation: String, seq: Long): StoredTurnDetails =
        withContext(dispatcher) {
            val read = dao.details(conversation, seq) ?: return@withContext StoredTurnDetails.Gone
            val details = read.details ?: return@withContext StoredTurnDetails.Removed
            opened(details, associatedData(read.id, DETAILS))?.let(StoredTurnDetails::Readable) ?: StoredTurnDetails.FailedCheck
        }

    private fun summary(row: TurnEventSummaryRead) =
        StoredTurnSummary(row.id, row.seq, row.command, row.runId, row.kind, row.atMillis, opened(row.summary, associatedData(row.id, SUMMARY)), row.removed)

    // Decrypts with the key as it is; null when the check fails, also when there is no key, so that a read never makes one.
    private fun opened(ciphertext: ByteArray, associatedData: ByteArray): ByteArray? = try {
        key.withExisting { existing -> AesGcmFieldCipher { existing }.decrypt(ciphertext, associatedData) }
    } catch (e: AEADBadTagException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun associatedData(id: String, column: String) = "turn_events/$id/$column".encodeToByteArray()

    private companion object {
        const val SUMMARY = "summary"
        const val DETAILS = "details"
    }
}
```

In `core/privacy/src/main/kotlin/dev/kestrel/privacy/PrivacyStore.kt`, replace:

```kotlin
        onUnknownFormat = {
            logs.append(ActivityEvent(ActivityKind.ERROR, "A past conversation is in a format that this version of Kestrel cannot read, so Kestrel keeps it"))
        },
    )
```

with:

```kotlin
        onUnknownFormat = {
            logs.append(ActivityEvent(ActivityKind.ERROR, "A past conversation is in a format that this version of Kestrel cannot read, so Kestrel keeps it"))
        },
    )

    /**
     * The transcript's events (spec 22.2.3; plan 8A), under the conversations' key and its one object, so that both stores
     * share its guard. Each conversation's events go with it, also in "delete history", by the table's foreign key.
     */
    val transcript = TurnEventArchiveStore(
        database.turnEventDao(),
        KeystoreErasableKey.of(KeystoreKeys.CONVERSATIONS_KEY),
        nothingStored = database.conversationDao()::isEmpty,
    )
```

and replace:

```kotlin
     * "Delete history" (design spec, section 13.5; design 9.7 of sub-project 7): deletes both logs, every conversation,
     * the open one too, and the index of past conversations in one transaction of the one database, and then erases the
```

with:

```kotlin
     * "Delete history" (design spec, section 13.5; design 9.7 of sub-project 7): deletes both logs, every conversation,
     * the open one too, with the transcript's events, which the table's foreign key takes with their conversations (plan
     * 8A), and the index of past conversations in one transaction of the one database, and then erases the
```

Add the import `dev.kestrel.privacy.conversations.TurnEventArchiveStore` to `PrivacyStore.kt`.

- [ ] **Step 5: Build, and see the frozen schemas refuse the new version**

Run: `scripts\gradle.ps1 :core:privacy:testDebugUnitTest :core:privacy:compileDebugAndroidTestKotlin`
Expected: FAIL, only `ReleasedSchemaTest.everyVersionOfTheSchemaIsReleasedAndUnchanged`, with `Every version in schemas/dev.kestrel.privacy.db.KestrelDatabase has its frozen copy in src/test/resources/released-schemas` and the key sets `[1.json, 2.json, 3.json, 4.json]` against `[1.json, 2.json, 3.json, 4.json, 5.json]`. `TurnEventArchiveStoreTest`'s 6 tests pass, and the device tests compile. A warning of Room's about the foreign key's index means that the entity differs from Step 3's: stop and ask the controller.

Run: `git status --short core/privacy/schemas; git diff --exit-code core/privacy/schemas/dev.kestrel.privacy.db.KestrelDatabase/4.json; "4.json unchanged: $($LASTEXITCODE -eq 0)"; Select-String -Path core\privacy\schemas\dev.kestrel.privacy.db.KestrelDatabase\5.json -Pattern '"version": 5|"identityHash"|CREATE TABLE IF NOT EXISTS `turn_events`|index_turn_events_conversation_id_seq'`
Expected: `?? core/privacy/schemas/dev.kestrel.privacy.db.KestrelDatabase/5.json`; `4.json unchanged: True`; then the lines of `5.json` with `"version": 5,`, its `"identityHash"` (a new hash; note it in the report), the `createSql` of `turn_events`, which ends with ``FOREIGN KEY(`conversation_id`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )``, and the unique index `index_turn_events_conversation_id_seq`. A changed `4.json` means that an older entity changed: stop and ask the controller.

- [ ] **Step 6: Freeze version 5**

Version 5 is released by Task 5's install on kestrel-api37, and from then on no build may change it (design 9.2 of sub-project 7). Between this step and that install, only this plan changes the schema, and only with its frozen copy.

Run: `Copy-Item core\privacy\schemas\dev.kestrel.privacy.db.KestrelDatabase\5.json core\privacy\src\test\resources\released-schemas\5.json; (Get-FileHash core\privacy\schemas\dev.kestrel.privacy.db.KestrelDatabase\5.json).Hash -eq (Get-FileHash core\privacy\src\test\resources\released-schemas\5.json).Hash; scripts\gradle.ps1 :core:privacy:testDebugUnitTest`
Expected: `True`, then PASS, P₀ + 6 tests (118), with `ReleasedSchemaTest` 2 and `TurnEventArchiveStoreTest` 6.

- [ ] **Step 7: Write the device tests of the table, the migrations and the store**

In `core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/KestrelDatabaseMigrationTest.kt`, replace:

```kotlin
    private fun SupportSQLiteDatabase.number(sql: String): Long =
```

with:

```kotlin
    // Plan 8A: kestrel-api37's database goes from version 4 to 5 with every row, and the new table's key takes a
    // conversation's events with it.
    @Test
    fun version4MigratesToVersion5WithItsRowsAndATableOfTurnEventsThatFollowsItsConversations() {
        migrations.createDatabase(MIGRATED, 4).apply {
            execSQL("INSERT INTO settings (name, payload) VALUES ('test-volume', X'07')")
            execSQL("INSERT INTO credentials (id, payload) VALUES ('test-credential', X'08')")
            execSQL("INSERT INTO log_entries (id, log, timestamp_millis, payload, open) VALUES (7, 'network', 1000, X'0102', 1)")
            execSQL(
                "INSERT INTO conversations (id, opened_millis, last_millis, open, commands, payload) " +
                    "VALUES ('test-conversation', 1, 2, 1, 3, X'0A')",
            )
            execSQL("INSERT INTO conversation_index (name, payload) VALUES ('test-shard', X'0B')")
            close()
        }

        // Validation compares the migrated tables, their columns, their indices and their foreign keys with the schema 5.json.
        val migrated = migrations.runMigrationsAndValidate(MIGRATED, 5, true)

        assertArrayEquals(byteArrayOf(7), migrated.blob("SELECT payload FROM settings WHERE name = 'test-volume'"))
        assertArrayEquals(byteArrayOf(8), migrated.blob("SELECT payload FROM credentials WHERE id = 'test-credential'"))
        assertArrayEquals(byteArrayOf(1, 2), migrated.blob("SELECT payload FROM log_entries WHERE id = 7"))
        assertEquals(1L, migrated.number("SELECT open FROM log_entries WHERE id = 7"))
        assertArrayEquals(byteArrayOf(10), migrated.blob("SELECT payload FROM conversations WHERE id = 'test-conversation'"))
        assertArrayEquals(byteArrayOf(11), migrated.blob("SELECT payload FROM conversation_index WHERE name = 'test-shard'"))
        assertEquals(0, migrated.count("turn_events"))
        migrated.execSQL("PRAGMA foreign_keys = ON")
        migrated.execSQL(
            "INSERT INTO turn_events (id, conversation_id, seq, command, run_id, kind, at_millis, summary, details) " +
                "VALUES ('test-event', 'test-conversation', 1, 1, NULL, 'owner-line', 3, X'0C', X'0D')",
        )
        migrated.execSQL("DELETE FROM conversations WHERE id = 'test-conversation'")
        assertEquals(0, migrated.count("turn_events"))
    }

    // The A71's Kestrel is a build before plan 7C, so its database goes from version 2 through 3 and 4 to 5 at one install.
    @Test
    fun version2MigratesThroughVersions3And4ToVersion5WithItsRows() {
        migrations.createDatabase(MIGRATED, 2).apply {
            execSQL("INSERT INTO settings (name, payload) VALUES ('test-volume', X'07')")
            execSQL("INSERT INTO credentials (id, payload) VALUES ('test-credential', X'08')")
            execSQL("INSERT INTO log_entries (log, timestamp_millis, payload) VALUES ('network', 5, X'09')")
            close()
        }

        val migrated = migrations.runMigrationsAndValidate(MIGRATED, 5, true)

        assertArrayEquals(byteArrayOf(7), migrated.blob("SELECT payload FROM settings WHERE name = 'test-volume'"))
        assertArrayEquals(byteArrayOf(8), migrated.blob("SELECT payload FROM credentials WHERE id = 'test-credential'"))
        assertArrayEquals(byteArrayOf(9), migrated.blob("SELECT payload FROM log_entries WHERE log = 'network'"))
        assertEquals(0, migrated.count("conversations"))
        assertEquals(0, migrated.count("turn_events"))
    }

    private fun SupportSQLiteDatabase.number(sql: String): Long =
```

In `core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/KestrelDatabaseTest.kt`, add the imports `android.database.sqlite.SQLiteConstraintException`, `dev.kestrel.privacy.db.TurnEventRow` and `org.junit.Assert.assertThrows`, and replace:

```kotlin
    @Test
    fun newestReturnsOneLogNewestFirst() = runBlocking {
```

with:

```kotlin
    private fun event(id: String, conversation: String, details: Int = 10) =
        TurnEventRow(id, conversation, 0, 1, "run-1", "result-sent", 5, byteArrayOf(1), ByteArray(details))

    // Plan 8A: each conversation's events are numbered in the append's transaction, from the table's highest number.
    @Test
    fun appendNumbersEachConversationsEventsAndAPageReadsThemBySeq() {
        db.conversationDao().write(listOf(conversation("a", 2, open = false), conversation("b", 2, open = false)), emptyList(), IndexRowUpdate.Keep)
        val events = db.turnEventDao()

        assertEquals(listOf(1L, 2L, 1L), events.append(listOf(event("e1", "a"), event("e2", "a"), event("e3", "b")), LIMIT))
        assertEquals(listOf(3L), events.append(listOf(event("e4", "a")), LIMIT))

        assertEquals(listOf("e2", "e4"), events.page("a", afterSeq = 1, limit = 10).map { it.id })
        assertEquals(listOf(1L), events.page("b", afterSeq = 0, limit = 10).map { it.seq })
        assertEquals("e4", events.details("a", 3)!!.id)
        assertNull(events.details("a", 9))
    }

    // Spec 22.2.3; plan 8A: every statement that deletes a conversation deletes its events (one conversation, the purge,
    // "Delete all past conversations" and "delete history"), and an event needs its conversation. The foreign keys are on
    // for the connection that writes, which a transaction uses.
    @Test
    fun everyDeletionOfAConversationTakesItsEventsAndAnEventNeedsItsConversation() {
        val conversations = db.conversationDao()
        val events = db.turnEventDao()
        conversations.write(
            listOf(conversation("a", 2, open = false), conversation("b", 2, open = false), conversation("c", 50, open = false), conversation("d", 50, open = true)),
            emptyList(),
            IndexRowUpdate.Keep,
        )
        events.append(listOf(event("e1", "a"), event("e2", "b"), event("e3", "c"), event("e4", "d")), LIMIT)
        assertEquals(1L, db.runInTransaction<Long> { db.openHelper.writableDatabase.query("PRAGMA foreign_keys").use { it.moveToFirst(); it.getLong(0) } })

        conversations.write(emptyList(), listOf("a"), IndexRowUpdate.Keep)
        assertTrue(events.page("a", 0, 10).isEmpty())
        assertEquals(1, conversations.purge(oldest = 10, newest = 100, index = IndexRowUpdate.Keep))
        assertTrue(events.page("b", 0, 10).isEmpty())
        assertEquals(1, conversations.deleteClosed(emptyList(), IndexRowUpdate.Keep))
        assertTrue(events.page("c", 0, 10).isEmpty())
        assertEquals(1, events.page("d", 0, 10).size)
        conversations.deleteAll {}
        assertTrue(events.page("d", 0, 10).isEmpty())

        assertThrows(SQLiteConstraintException::class.java) { events.append(listOf(event("e5", "gone")), LIMIT) }
    }

    // Spec 22.2.3: a conversation keeps at most its bound of details; its oldest events lose theirs and keep their summaries.
    @Test
    fun theBoundClearsTheOldestDetailsAndKeepsTheirSummaries() {
        db.conversationDao().write(listOf(conversation("a", 2, open = false)), emptyList(), IndexRowUpdate.Keep)
        val events = db.turnEventDao()
        events.append(listOf(event("e1", "a", details = 100), event("e2", "a", details = 100)), LIMIT)

        events.append(listOf(event("e3", "a", details = 100)), detailsLimit = 250)

        val page = events.page("a", 0, 10)
        assertEquals(listOf(true, false, false), page.map { it.removed })
        assertArrayEquals(byteArrayOf(1), page.first().summary)
        assertNull(events.details("a", 1)!!.details)
    }

    @Test
    fun newestReturnsOneLogNewestFirst() = runBlocking {
```

The tests use the class's own helper `conversation(id, last, open)`. In the same file, replace:

```kotlin
    private companion object {
        const val MB = 1024 * 1024
    }
```

with:

```kotlin
    private companion object {
        const val MB = 1024 * 1024

        // A bound that the tests' events never reach.
        const val LIMIT = 1_000_000L
    }
```

In `core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/PrivacyStoreTest.kt`, add the imports `dev.kestrel.privacy.conversations.PlainTurnEvent` and `dev.kestrel.privacy.conversations.StoredTurnDetails`, and replace:

```kotlin
    // A conversation or a shard larger than Android's cursor window (2 MB) is read in pieces and decrypts whole.
    @Test
    fun aConversationAndAShardLargerThanTheCursorWindowReadBack() = runBlocking {
```

with:

```kotlin
    // Plan 8A, in this library's own test app, whose Keystore and database are not Kestrel's: the transcript's events travel
    // encrypted under the conversations' key, and "delete history" takes them in its transaction, before it erases the key.
    @Test
    fun theTranscriptTravelsEncryptedUnderTheConversationsKeyAndDeleteHistoryTakesIt() = runBlocking {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val header = ConversationHeader("test-conversation-${System.nanoTime()}", 1, 2, open = false, commands = 1)
        val event = PlainTurnEvent(
            "test-event-${System.nanoTime()}", header.id, command = 1, runId = null, kind = "owner-line", atMillis = 3,
            summary = "Ambar at 8".encodeToByteArray(), details = "Ambar at 8, the whole step".encodeToByteArray(),
        )
        try {
            store.conversations.write(ConversationChange(listOf(PlainConversation(header, "{}".encodeToByteArray())), emptyList(), IndexUpdate.Keep))
            assertEquals(listOf(1L), store.transcript.append(listOf(event), detailsLimit = 1_000_000))

            assertEquals("Ambar at 8", store.transcript.page(header.id, afterSeq = 0, limit = 10).single().summary!!.decodeToString())
            assertEquals("Ambar at 8, the whole step", (store.transcript.details(header.id, 1) as StoredTurnDetails.Readable).details.decodeToString())
            val raw = KestrelDatabase.get(context).turnEventDao().page(header.id, 0, 10).single()
            assertFalse(raw.summary.decodeToString(throwOnInvalidSequence = false).contains("Ambar"))

            assertEquals(KeyErasure.ERASED, store.deleteHistory())

            assertTrue(store.transcript.page(header.id, afterSeq = 0, limit = 10).isEmpty())
            assertFalse(keyStore.containsAlias(KeystoreKeys.CONVERSATIONS_KEY))
        } finally {
            store.deleteHistory()
        }
    }

    // A conversation or a shard larger than Android's cursor window (2 MB) is read in pieces and decrypts whole.
    @Test
    fun aConversationAndAShardLargerThanTheCursorWindowReadBack() = runBlocking {
```

- [ ] **Step 8: Run `:core:privacy`'s device tests on kestrel-api37**

The controller holds the emulator's lock. `:core:privacy`'s device tests install only the library's own test APK, never Kestrel, and use test-named or in-memory databases and test-named keys of the library's own test app. `scripts\connected-test.ps1` checks the gates' health first; when it refuses a degraded kestrel-api37, run `scripts\cold-boot.ps1 -Serial emulator-5554` and run the step again.

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\connected-test.ps1 -Serial emulator-5554 :core:privacy:connectedDebugAndroidTest; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: BUILD SUCCESSFUL and `exit: 0`; PD₀ + 6 tests (45), none failed, 1 skipped (`ConversationArchiveSpeedTest`, which runs only with its argument), with `KestrelDatabaseTest` 17, `KestrelDatabaseMigrationTest` 6 and `PrivacyStoreTest` 7; the script reports no change of Kestrel's install, of the Google accounts or of Kestrel's profiles. A failure of `everyDeletionOfAConversationTakesItsEventsAndAnEventNeedsItsConversation` at the line of `PRAGMA foreign_keys` means that Room did not turn the foreign keys on: stop and ask the controller, because then no deletion would take its events.

- [ ] **Step 9: Commit**

```powershell
git add core/privacy/src/main/kotlin/dev/kestrel/privacy/db/TurnEventRow.kt core/privacy/src/main/kotlin/dev/kestrel/privacy/db/KestrelDatabase.kt core/privacy/src/main/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStore.kt core/privacy/src/main/kotlin/dev/kestrel/privacy/PrivacyStore.kt core/privacy/schemas/dev.kestrel.privacy.db.KestrelDatabase/5.json core/privacy/src/test/resources/released-schemas/5.json core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/MemoryKey.kt core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/ConversationArchiveStoreTest.kt core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStoreTest.kt core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/KestrelDatabaseTest.kt core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/KestrelDatabaseMigrationTest.kt core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/PrivacyStoreTest.kt
git commit -m "feat(privacy): database version 5 with the transcript's table turn_events, numbered per conversation, bounded, encrypted under the conversations' key and deleted with its conversation, frozen; :core:privacy +6, device +6 (plan 8A)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 4: The stored union, its codec and bounds, the port and the store

**Files:**
- Create: in `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/`: `TranscriptEvent.kt`, `RecordEvents.kt`, `TranscriptCodec.kt`, `TranscriptArchive.kt`, `TranscriptStore.kt`, `TranscriptTexts.kt`; `core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryTranscript.kt`
- Modify: `core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryArchive.kt`, `docs/superpowers/specs/2026-11-12-kestrel-design.md` (22.2.3)
- Test: in `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/` (new): `TranscriptCodecTest.kt`, `TranscriptStoreTest.kt`, `RecordEventsTest.kt`

**Interfaces:**
- Consumes: Task 2's `TurnEvent` and its parts; `CommandRecord`, `RecordLine`, `LineKind`, `InputChannel`, `ConversationId`; `ScreenText.cut`.
- Produces, in package `dev.kestrel.conversation.transcript`:
  - `sealed interface TranscriptEvent` (`Run(event: TurnEvent)`, `OwnerLine(line: OwnerLineKind, text, channel)`, `KestrelLine(line: KestrelLineKind, text)`) with `kind: EventKind` and `runId: String?`; `EventKind` (`wire`, `of(TurnEvent)`, `ofWire(String)`), `OwnerLineKind`, `KestrelLineKind`.
  - `internal object RecordEvents` with `started(record)` and `changed(before, after)`.
  - `data class TurnSummary` (`of(event, cut)`) and `object TranscriptCodec` with `encode(event): Encoded`, `summary(bytes): TurnSummary?`, `details(bytes): Decoded?` (`Decoded.event` null for an event too large to keep), `DETAILS_BYTES`, `COMPRESSED_BYTES`, `SUMMARY_TEXT`.
  - `interface TranscriptArchive` (`append`, `page`, `details`) with `TranscriptRow`, `TranscriptSummaryRead` and `TranscriptDetailsRead`.
  - `class TranscriptStore(archive, random)` with `append(events: List<PendingEvent>): List<Long>`, `page(conversation, afterSeq = 0, limit = PAGE): List<EventSummary>`, `details(conversation, seq): EventDetails`, `PAGE = 100`, `CONVERSATION_DETAILS_BYTES = 32 MB`; `data class PendingEvent(conversation, record, event, atWall, order = 0, tries = 0)`, `EventSummary`, `EventDetails` (`Readable(event, cut)`, `Removed`, `TooLarge(cut)`, `Unreadable`, `Gone`).
  - `object TranscriptTexts` with the sentences that plan 8B shows: `REMOVED`, `cut(characters)`, `TOO_LARGE` and `HIDDEN`.
  - In the test fixtures: `MemoryTranscript`, and `MemoryArchive.transcript`, which the archive's deletions empty as the table's foreign key does.

Counts: `:core:conversation` C₀ + 13 (332 with C₀ = 319): `TranscriptCodecTest` 6, `TranscriptStoreTest` 4, `RecordEventsTest` 3.

- [ ] **Step 1: Write the failing tests**

Create `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/RecordEventsTest.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.conversation.context.RecordBuilder
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** The record's lines as the transcript's events (spec 22.2.2; plan 8A). */
class RecordEventsTest {
    private val started = RecordBuilder.started(1, 0, InputChannel.TEXT, "Read my latest SMS")

    @Test
    fun aNewRecordsRequestIsTheOwnersFirstLine() {
        assertEquals(listOf(TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Read my latest SMS", InputChannel.TEXT)), RecordEvents.started(started))
    }

    @Test
    fun eachLineThatAChangeAddsAndTheFinalAnswerAreEventsInTheirOrder() {
        var record = RecordBuilder.line(started, LineKind.KESTREL_SAID, "On it.", null)
        val said = RecordEvents.changed(started, record)
        val before = record
        record = RecordBuilder.line(record, LineKind.KESTREL_ASKED, "Which one?", null)
        record = RecordBuilder.line(record, LineKind.OWNER_ANSWERED, "The newest", InputChannel.VOICE)
        record = RecordBuilder.line(record, LineKind.OWNER_STEERED, "Only from Mila", InputChannel.TEXT)
        record = RecordBuilder.ended(record, EndReason.FINISHED, "Mila wrote: Ambar at 8.")

        assertEquals(listOf(TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "On it.")), said)
        assertEquals(
            listOf(
                TranscriptEvent.KestrelLine(KestrelLineKind.ASKED, "Which one?"),
                TranscriptEvent.OwnerLine(OwnerLineKind.ANSWERED, "The newest", InputChannel.VOICE),
                TranscriptEvent.OwnerLine(OwnerLineKind.STEERED, "Only from Mila", InputChannel.TEXT),
                TranscriptEvent.KestrelLine(KestrelLineKind.ANSWER, "Mila wrote: Ambar at 8."),
            ),
            RecordEvents.changed(before, record),
        )
        assertEquals(emptyList<TranscriptEvent>(), RecordEvents.changed(record, RecordBuilder.allowed(record, emptySet())))
    }

    // A record keeps at most 200 lines; a line that pushed out the oldest one is still the change's event.
    @Test
    fun aLineThatPushedOutTheRecordsOldestStillCounts() {
        val full = (1..RecordBuilder.MAX_LINES).fold(started) { record, n -> RecordBuilder.line(record, LineKind.KESTREL_SAID, "Line $n", null) }

        val next = RecordBuilder.line(full, LineKind.NOTE, "A note", null)

        assertEquals(listOf(TranscriptEvent.KestrelLine(KestrelLineKind.NOTE, "A note")), RecordEvents.changed(full, next))
    }
}
```

Create `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptCodecTest.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.InputPart
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.InputChannel
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.Deflater

/** The transcript's stored form and its bounds (spec 22.2.3; plan 8A). */
class TranscriptCodecTest {
    private val run = "0123456789abcdef0123456789abcdef"

    private fun result(body: String) = TranscriptEvent.Run(
        TurnEvent.ResultSent(run, "call-1", 1, 1, "tap", CallStatus.DONE, "Result (step 1): tapped \"Send\" (Button) → another screen.", body, screenshot = false, actionMillis = 120),
    )

    @Test
    fun everyKindReadsBackFromItsDetailsAndItsSummaryHoldsWhatARowShows() {
        val events = listOf(
            TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Пошаљи Мили поруку", InputChannel.VOICE),
            TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "On it."),
            TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.RESUME_RESTART, "Copilot", "light", "versatile")),
            TranscriptEvent.Run(TurnEvent.RunInput(run, listOf(InputPart(InputPartKind.TASK, "The owner's task: \"x\""), InputPart(InputPartKind.FIRST_OBSERVATION, "Observation 1")))),
            result("Observation 2 · App: Viber"),
            TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FINISHED, handedToAgent = false, requests = 2, steps = 1, millis = 3_000, credits = 0.2, usage = TokenUsage.NONE)),
        )

        for (event in events) {
            val encoded = TranscriptCodec.encode(event)
            val decoded = TranscriptCodec.details(encoded.details)!!
            assertEquals(event, decoded.event)
            assertEquals(0, decoded.cut)
        }
        val started = TranscriptCodec.summary(TranscriptCodec.encode(events[2]).summary)!!
        assertEquals(RunKind.AGENT to RunCause.RESUME_RESTART, started.runKind to started.cause)
        val sent = TranscriptCodec.summary(TranscriptCodec.encode(events[4]).summary)!!
        assertEquals(listOf("tap", "call-1"), listOf(sent.tool, sent.call))
        assertEquals(CallStatus.DONE, sent.status)
        assertEquals("Result (step 1): tapped \"Send\" (Button) → another screen.", sent.text)
        assertEquals(120L, sent.millis)
    }

    // Spec 22.2.3: at most 256 KB of details and 64 KB compressed; the longest text is halved until both hold.
    @Test
    fun anEventPastEitherBoundHasItsLongestTextCutAndCountsWhatWasLeftOut() {
        val long = "Observation 2\n" + "[1] Text \"Hello\" @top\n".repeat(20_000)
        val random = Random(1)
        val incompressible = String(CharArray(200_000) { 'a' + random.nextInt(26) })

        for (body in listOf(long, incompressible)) {
            val encoded = TranscriptCodec.encode(result(body))
            val decoded = TranscriptCodec.details(encoded.details)!!
            val kept = ((decoded.event as TranscriptEvent.Run).event as TurnEvent.ResultSent).body!!

            assertTrue(encoded.details.size <= TranscriptCodec.COMPRESSED_BYTES)
            assertTrue(body.startsWith(kept))
            assertEquals(body.length - kept.length, decoded.cut)
            assertEquals(decoded.cut, TranscriptCodec.summary(encoded.summary)!!.cut)
        }
    }

    // Spec 22.2.3: the reader stops inflating at 256 KB, so no stored row can expand without limit.
    @Test
    fun theReaderStopsInflatingAtTheBoundAndDamagedDetailsAreUnreadable() {
        val huge = ByteArray(TranscriptCodec.DETAILS_BYTES + 1) { ' '.code.toByte() }
        val deflater = Deflater()
        deflater.setInput(huge)
        deflater.finish()
        val bomb = ByteArrayOutputStream().apply {
            val buffer = ByteArray(8192)
            while (!deflater.finished()) write(buffer, 0, deflater.deflate(buffer))
        }.toByteArray()
        deflater.end()

        assertNull(TranscriptCodec.details(bomb))
        assertNull(TranscriptCodec.details(byteArrayOf(1, 2, 3)))
    }

    // A summary's text has at most SUMMARY_TEXT characters, the "…" of its cut included, and a text that fits is whole.
    @Test
    fun aSummaryCutsItsTextAndOneThatDoesNotDecodeIsNone() {
        val summary = TranscriptCodec.summary(TranscriptCodec.encode(TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "x".repeat(5_000))).summary)!!
        val fits = "y".repeat(TranscriptCodec.SUMMARY_TEXT)

        assertEquals(TranscriptCodec.SUMMARY_TEXT, summary.text!!.length)
        assertTrue(summary.text!!.endsWith("…"))
        assertEquals(fits, TranscriptCodec.summary(TranscriptCodec.encode(TranscriptEvent.KestrelLine(KestrelLineKind.SAID, fits)).summary)!!.text)
        assertNull(TranscriptCodec.summary("not json".encodeToByteArray()))
    }

    // Plan 8A: the lines and the summary store every kind by a fixed word of its own, never by its name in the code.
    @Test
    fun theLinesAndTheSummaryStoreTheirKindsByFixedWords() {
        val json = Json { encodeDefaults = true }
        assertEquals(
            """{"type":"owner-line","line":"too-late","text":"x","channel":"voice"}""",
            json.encodeToString(TranscriptEvent.serializer(), TranscriptEvent.OwnerLine(OwnerLineKind.TOO_LATE, "x", InputChannel.VOICE)),
        )
        assertEquals(listOf("request", "answered", "steered", "continued", "too-late"), OwnerLineKind.entries.map { it.wire })
        assertEquals(listOf("said", "asked", "note", "answer"), KestrelLineKind.entries.map { it.wire })
        val ended = TurnSummary.of(TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FAILED_BY_MODEL, false, 1, 1, 10, 0.0, TokenUsage.NONE)), cut = 0)
        assertTrue(json.encodeToString(TurnSummary.serializer(), ended).contains(""""end":"failed-by-model""""))
        val reprompt = TurnSummary.of(TranscriptEvent.Run(TurnEvent.MessageSent(run, 1, MessageKind.REPROMPT, "x")), cut = 0)
        assertEquals("reprompt", reprompt.text)
    }

    // Plan 8A: an event that no halving can bring within its bounds keeps its summary, and its details say only that they
    // were too large, so that it never costs the events of its batch.
    @Test
    fun anEventThatCannotBeCutKeepsItsSummaryAndItsDetailsSayTheyWereTooLarge() {
        val random = Random(2)
        val parts = List(20_000) { InputPart(InputPartKind.FACTS, String(CharArray(50) { 'a' + random.nextInt(26) })) }
        val input = TranscriptEvent.Run(TurnEvent.RunInput("run-1", parts))

        val encoded = TranscriptCodec.encode(input)

        assertTrue(encoded.details.size <= TranscriptCodec.COMPRESSED_BYTES)
        val decoded = TranscriptCodec.details(encoded.details)!!
        assertNull(decoded.event)
        assertEquals(TurnSummary.of(input, decoded.cut), TranscriptCodec.summary(encoded.summary))
    }
}
```

Create `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptStoreTest.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.testing.MemoryTranscript
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transcript's store over its port (spec 22.2.3; plan 8A). */
class TranscriptStoreTest {
    private val a = ConversationId("0123456789abcdef0123456789abcdef")
    private val b = ConversationId("fedcba9876543210fedcba9876543210")
    private val conversations = mutableSetOf(a.value, b.value)
    private val archive = MemoryTranscript { conversations }
    private val store = TranscriptStore(archive)

    private fun line(conversation: ConversationId, text: String) = PendingEvent(conversation, 1, TranscriptEvent.KestrelLine(KestrelLineKind.SAID, text), atWall = 7)

    // Spec 22.2.2 and 22.2.4: one sequence per conversation, read in pages of 100 by seq.
    @Test
    fun appendNumbersTheEventsOfEachConversationAndPagesReadThemInOrder() = runTest {
        val numbers = store.append((1..150).map { line(a, "Line $it") } + line(b, "Other"))

        assertEquals((1L..150L).toList() + 1L, numbers)
        val first = store.page(a)
        val second = store.page(a, afterSeq = first.last().seq)
        assertEquals(100, first.size)
        assertEquals((101L..150L).toList(), second.map { it.seq })
        assertEquals("Line 101", second.first().summary!!.text)
        assertEquals(EventKind.KESTREL_LINE, second.first().kind)
        assertEquals(7L, second.first().atWall)
        assertEquals(listOf(TranscriptStore.CONVERSATION_DETAILS_BYTES), archive.limits.distinct())
    }

    // Spec 22.2.2: the sequence goes on across a restart, from the table.
    @Test
    fun aStoreOfTheNextProcessGoesOnWithTheSequence() = runTest {
        store.append(listOf(line(a, "First"), line(a, "Second")))

        assertEquals(listOf(3L), TranscriptStore(archive).append(listOf(line(a, "Third"))))
        assertEquals(listOf("First", "Second", "Third"), store.page(a).map { it.summary!!.text })
    }

    // Spec 22.2.3: an event read whole, one whose details the bound removed, one that cannot be read, and one that is gone.
    @Test
    fun detailsReadTheWholeEventOrSayWhyNot() = runTest {
        val owner = PendingEvent(a, 1, TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Read my latest SMS", InputChannel.TEXT), atWall = 7)
        store.append(listOf(owner, line(a, "Removed"), line(a, "Damaged")))
        archive.of(a.value)[1].details = null
        archive.unreadable += archive.of(a.value)[2].id

        val read = store.details(a, 1) as EventDetails.Readable
        assertEquals(owner.event, read.event)
        assertEquals(EventDetails.Removed, store.details(a, 2))
        assertTrue(store.page(a)[1].removed)
        assertEquals(EventDetails.Unreadable, store.details(a, 3))
        assertEquals(null, store.page(a)[2].summary)
        assertEquals(EventDetails.Gone, store.details(a, 4))
    }

    // Plan 8A: the table's key refuses an event of a conversation that does not exist, and the whole batch with it.
    @Test
    fun anEventOfAConversationThatDoesNotExistIsRefusedWithItsBatch() = runTest {
        conversations -= b.value

        val failure = runCatching { store.append(listOf(line(a, "Kept back"), line(b, "Gone"))) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(store.page(a).isEmpty())
    }
}
```

- [ ] **Step 2: Run the tests to see them fail**

Run: `scripts\gradle.ps1 :core:conversation:test --tests 'dev.kestrel.conversation.transcript.*'`
Expected: FAIL, the compiler reports `Unresolved reference` for `TranscriptEvent`, `RecordEvents`, `TranscriptCodec`, `TranscriptStore`, `PendingEvent` and `MemoryTranscript`.

- [ ] **Step 3: Write the stored union and the record's events**

Create `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptEvent.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.FixedWords
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.model.InputChannel
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What a conversation's transcript stores (spec 22.2.2; plan 8A): a run's event, or one of the record's lines, which the
 * conversation makes from each change of a record ([RecordEvents]), because their kinds are the record's. Every text is
 * in its form as the run or the record holds it, redacted once. Its JSON names its type in the field `type`, and every
 * kind that it holds by a fixed word of its own (`FixedWords`, as the run's events do), never by its name in the code.
 * toString prints only kinds, ids and lengths.
 */
@Serializable
sealed interface TranscriptEvent {
    /** The event's kind, which the table keeps as a plain column. */
    val kind: EventKind

    /** The run that emitted it; null for a record's line. */
    val runId: String?

    @Serializable
    @SerialName("run")
    data class Run(val event: TurnEvent) : TranscriptEvent {
        override val kind: EventKind get() = EventKind.of(event)
        override val runId: String get() = event.run

        override fun toString(): String = "Run($event)"
    }

    /** One of the owner's lines of a record: his request, an answer, steering, a "continue", or words that came too late. */
    @Serializable
    @SerialName("owner-line")
    data class OwnerLine(
        val line: OwnerLineKind,
        val text: String,
        val channel: @Serializable(with = InputChannelWords::class) InputChannel?,
    ) : TranscriptEvent {
        override val kind: EventKind get() = EventKind.OWNER_LINE
        override val runId: String? get() = null

        override fun toString(): String = "OwnerLine(line=$line, text=${text.length} chars, channel=$channel)"
    }

    /** One of Kestrel's lines of a record: what it said or asked, a note, or the final answer. */
    @Serializable
    @SerialName("kestrel-line")
    data class KestrelLine(val line: KestrelLineKind, val text: String) : TranscriptEvent {
        override val kind: EventKind get() = EventKind.KESTREL_LINE
        override val runId: String? get() = null

        override fun toString(): String = "KestrelLine(line=$line, text=${text.length} chars)"
    }
}

/** An event's kind, as the table's plain column `kind` names it ([wire]). */
enum class EventKind(val wire: String) {
    RUN_STARTED("run-started"),
    RUN_INPUT("run-input"),
    REQUEST_SENT("request-sent"),
    RESPONSE_RECEIVED("response-received"),
    REQUEST_FAILED("request-failed"),
    CALL_DECIDED("call-decided"),
    RESULT_SENT("result-sent"),
    MESSAGE_SENT("message-sent"),
    RUN_ENDED("run-ended"),
    OWNER_LINE("owner-line"),
    KESTREL_LINE("kestrel-line"),
    ;

    companion object {
        fun of(event: TurnEvent): EventKind = when (event) {
            is TurnEvent.RunStarted -> RUN_STARTED
            is TurnEvent.RunInput -> RUN_INPUT
            is TurnEvent.RequestSent -> REQUEST_SENT
            is TurnEvent.ResponseReceived -> RESPONSE_RECEIVED
            is TurnEvent.RequestFailed -> REQUEST_FAILED
            is TurnEvent.CallDecided -> CALL_DECIDED
            is TurnEvent.ResultSent -> RESULT_SENT
            is TurnEvent.MessageSent -> MESSAGE_SENT
            is TurnEvent.RunEnded -> RUN_ENDED
        }

        /** The kind that [wire] names, or null for a kind of a later version, which a reader leaves out. */
        fun ofWire(wire: String): EventKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** The owner's lines of a record (`LineKind`'s owner's kinds, and the request), stored by [wire]. */
@Serializable(with = OwnerLineKind.Words::class)
enum class OwnerLineKind(val wire: String) {
    REQUEST("request"),
    ANSWERED("answered"),
    STEERED("steered"),
    CONTINUED("continued"),
    TOO_LATE("too-late"),
    ;

    object Words : FixedWords<OwnerLineKind>("OwnerLineKind", OwnerLineKind.entries, OwnerLineKind::wire)
}

/** Kestrel's lines of a record (`LineKind`'s other kinds, and the final answer), stored by [wire]. */
@Serializable(with = KestrelLineKind.Words::class)
enum class KestrelLineKind(val wire: String) {
    SAID("said"),
    ASKED("asked"),
    NOTE("note"),
    ANSWER("answer"),
    ;

    object Words : FixedWords<KestrelLineKind>("KestrelLineKind", KestrelLineKind.entries, KestrelLineKind::wire)
}

/** The channel of an owner's line, as an event stores it ([TranscriptEvent.OwnerLine]). */
object InputChannelWords : FixedWords<InputChannel>("InputChannel", InputChannel.entries, { channel ->
    when (channel) {
        InputChannel.VOICE -> "voice"
        InputChannel.TEXT -> "text"
    }
})
```

Create `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/RecordEvents.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.model.RecordLine

/**
 * The transcript's events of a record's changes (spec 22.2.2; plan 8A): a new record's request, each line that a change
 * added, and the final answer when a change set it, so that every line that a record gains, from a run, a local request
 * or the conversation itself, is an event in its order. A record keeps at most `RecordBuilder.MAX_LINES` lines and counts
 * those that it dropped, so a change's lines are those that its line count and its dropped count grew by. Each text is in
 * its record's form, redacted once, as the record keeps it.
 */
internal object RecordEvents {
    fun started(record: CommandRecord): List<TranscriptEvent> =
        listOf(TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, record.request, record.channel))

    fun changed(before: CommandRecord, after: CommandRecord): List<TranscriptEvent> {
        val added = (after.lines.size + after.droppedLines) - (before.lines.size + before.droppedLines)
        val lines = after.lines.takeLast(added.coerceIn(0, after.lines.size)).map(::event)
        val answer = after.answer?.takeIf { before.answer == null }?.let { TranscriptEvent.KestrelLine(KestrelLineKind.ANSWER, it) }
        return lines + listOfNotNull(answer)
    }

    private fun event(line: RecordLine): TranscriptEvent = when (line.kind) {
        LineKind.KESTREL_SAID -> TranscriptEvent.KestrelLine(KestrelLineKind.SAID, line.text)
        LineKind.KESTREL_ASKED -> TranscriptEvent.KestrelLine(KestrelLineKind.ASKED, line.text)
        LineKind.NOTE -> TranscriptEvent.KestrelLine(KestrelLineKind.NOTE, line.text)
        LineKind.OWNER_ANSWERED -> TranscriptEvent.OwnerLine(OwnerLineKind.ANSWERED, line.text, line.channel)
        LineKind.OWNER_STEERED -> TranscriptEvent.OwnerLine(OwnerLineKind.STEERED, line.text, line.channel)
        LineKind.OWNER_CONTINUED -> TranscriptEvent.OwnerLine(OwnerLineKind.CONTINUED, line.text, line.channel)
        LineKind.OWNER_TOO_LATE -> TranscriptEvent.OwnerLine(OwnerLineKind.TOO_LATE, line.text, line.channel)
    }
}
```

- [ ] **Step 4: Write the codec and its bounds**

Create `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptCodec.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.observe.ScreenText
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.EndReasonWords
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TurnEvent
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * What a collapsed row shows of an event (spec 22.2.3; plan 8A): its run's kind and cause, its request, step and model,
 * its call, tool, status and decision, a short text (a result line, a line of the record, a routine's name, a failure's
 * kind or a message's kind), its times, its cost and tokens, how many calls a response held, whether Kestrel hid values
 * in it, a run's end, and how many characters its bound left out of its details. Every text has at most
 * [TranscriptCodec.SUMMARY_TEXT] characters, the "…" of a cut included. toString prints only kinds and counts.
 */
@Serializable
data class TurnSummary(
    val runKind: RunKind? = null,
    val cause: RunCause? = null,
    val request: Int? = null,
    val step: Int? = null,
    val model: String? = null,
    val call: String? = null,
    val tool: String? = null,
    val status: CallStatus? = null,
    val decision: DecisionKind? = null,
    val text: String? = null,
    val millis: Long? = null,
    val credits: Double? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val calls: Int? = null,
    val hidden: Boolean = false,
    val end: @Serializable(with = EndReasonWords::class) EndReason? = null,
    val cut: Int = 0,
) {
    override fun toString(): String =
        "TurnSummary(runKind=$runKind, cause=$cause, status=$status, decision=$decision, text=${text?.length}, end=$end, cut=$cut)"

    companion object {
        fun of(event: TranscriptEvent, cut: Int): TurnSummary = when (event) {
            is TranscriptEvent.OwnerLine -> TurnSummary(text = short(event.text), cut = cut)
            is TranscriptEvent.KestrelLine -> TurnSummary(text = short(event.text), cut = cut)
            is TranscriptEvent.Run -> when (val run = event.event) {
                is TurnEvent.RunStarted -> TurnSummary(runKind = run.kind, cause = run.cause, model = run.lightweight, text = run.routine?.let(::short), cut = cut)
                is TurnEvent.RunInput -> TurnSummary(cut = cut)
                is TurnEvent.RequestSent -> TurnSummary(request = run.request, step = run.step, model = run.model, cut = cut)
                is TurnEvent.ResponseReceived -> TurnSummary(
                    request = run.request, millis = run.latencyMillis, credits = run.credits, inputTokens = run.usage.input,
                    outputTokens = run.usage.output, calls = run.calls.size, hidden = run.hidden, cut = cut,
                )
                is TurnEvent.RequestFailed -> TurnSummary(request = run.request, text = run.failure.wire, cut = cut)
                is TurnEvent.CallDecided -> TurnSummary(request = run.request, call = run.call, tool = run.tool, decision = run.decision, cut = cut)
                is TurnEvent.ResultSent -> TurnSummary(
                    request = run.request, step = run.step, call = run.call, tool = run.tool, status = run.status,
                    text = run.line?.let(::short), millis = run.actionMillis, cut = cut,
                )
                is TurnEvent.MessageSent -> TurnSummary(step = run.afterStep, text = run.kind.wire, cut = cut)
                is TurnEvent.RunEnded -> TurnSummary(
                    end = run.end, step = run.steps, millis = run.millis, credits = run.credits, inputTokens = run.usage.input,
                    outputTokens = run.usage.output, cut = cut,
                )
            }
        }

        // At most SUMMARY_TEXT characters, the mark of the cut included.
        private fun short(text: String): String = if (text.length <= TranscriptCodec.SUMMARY_TEXT) text else ScreenText.cut(text, TranscriptCodec.SUMMARY_TEXT - 1)
    }
}

/**
 * The transcript's stored form (spec 22.2.3; plan 8A): an event's summary as JSON, and its details, the whole event as
 * JSON, compressed with Deflate. The details hold at most [DETAILS_BYTES] of JSON and [COMPRESSED_BYTES] compressed: an
 * event that would pass either has its longest text halved until both hold, and the characters left out are counted in
 * its summary and its details; one that still passes them when no text of at least 64 characters is left keeps its
 * summary, and its details hold no event. A reader inflates at most [DETAILS_BYTES], so that no stored row can expand without limit;
 * details that do not decode within that, or that are damaged, are unreadable.
 */
object TranscriptCodec {
    const val DETAILS_BYTES = 256 * 1024
    const val COMPRESSED_BYTES = 64 * 1024
    const val SUMMARY_TEXT = 2_000
    private const val VERSION = 1

    // A text shorter than this is no event's bulk (an id, a kind, a model's name), and is never cut.
    private const val SMALLEST_CUT = 64

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    /** An event's stored form. toString prints only sizes. */
    class Encoded(val summary: ByteArray, val details: ByteArray) {
        override fun toString(): String = "Encoded(summary=${summary.size} bytes, details=${details.size} bytes)"
    }

    /**
     * An event read back from its details, with the characters that its bound left out ([cut]); [event] is null when the
     * event was too large to keep even after its texts were cut.
     */
    class Decoded(val event: TranscriptEvent?, val cut: Int) {
        override fun toString(): String = "Decoded($event, cut=$cut)"
    }

    @Serializable
    private class StoredDetails(val v: Int, val cut: Int, val event: JsonElement?)

    // An event that still passes a bound when no text of at least SMALLEST_CUT characters is left keeps its summary, and
    // its details hold no event, so that it never costs the events of its batch.
    fun encode(event: TranscriptEvent): Encoded {
        var element: JsonElement? = json.encodeToJsonElement(TranscriptEvent.serializer(), event)
        var cut = 0
        while (true) {
            compressed(element, cut)?.let { details ->
                val summary = json.encodeToString(TurnSummary.serializer(), TurnSummary.of(event, cut)).encodeToByteArray()
                return Encoded(summary, details)
            }
            val whole = checkNotNull(element) { "An event's empty details pass their bounds" }
            val longest = longest(whole)
            if (longest.length < SMALLEST_CUT) {
                element = null
            } else {
                val kept = longest.take(longest.length / 2)
                element = replaced(whole, longest, kept)
                cut += longest.length - kept.length
            }
        }
    }

    /** A summary as stored, or null when it does not decode. */
    fun summary(bytes: ByteArray): TurnSummary? = try {
        json.decodeFromString(TurnSummary.serializer(), bytes.decodeToString())
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    /** The event that [bytes] hold, or null when they pass the bound, are damaged or do not decode. */
    fun details(bytes: ByteArray): Decoded? {
        val inflated = inflated(bytes) ?: return null
        return try {
            val stored = json.decodeFromString(StoredDetails.serializer(), inflated.decodeToString())
            Decoded(stored.event?.let { json.decodeFromJsonElement(TranscriptEvent.serializer(), it) }, stored.cut)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    // The details of [element] compressed, or null when they pass either bound; a null [element] is an event too large to keep.
    private fun compressed(element: JsonElement?, cut: Int): ByteArray? {
        val plain = json.encodeToString(StoredDetails.serializer(), StoredDetails(VERSION, cut, element)).encodeToByteArray()
        if (plain.size > DETAILS_BYTES) return null
        return deflated(plain).takeIf { it.size <= COMPRESSED_BYTES }
    }

    private fun deflated(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    // At most DETAILS_BYTES; null when the data is damaged, ends early or would pass the bound.
    private fun inflated(bytes: ByteArray): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                out.write(buffer, 0, count)
                if (out.size() > DETAILS_BYTES) return null
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    // The longest string anywhere in [element], the type's names left out, which are no text of the event.
    private fun longest(element: JsonElement): String = when (element) {
        is JsonObject -> element.filterKeys { it != TYPE }.values.map(::longest).maxByOrNull { it.length }.orEmpty()
        is JsonArray -> element.map(::longest).maxByOrNull { it.length }.orEmpty()
        is JsonPrimitive -> if (element.isString) element.content else ""
    }

    // [element] with the first string that equals [text] replaced by [kept].
    private fun replaced(element: JsonElement, text: String, kept: String): JsonElement {
        var done = false
        fun walk(node: JsonElement): JsonElement = when {
            done -> node
            node is JsonObject -> JsonObject(node.mapValues { (key, value) -> if (key == TYPE) value else walk(value) })
            node is JsonArray -> JsonArray(node.map(::walk))
            node is JsonPrimitive && node.isString && node.content == text -> {
                done = true
                JsonPrimitive(kept)
            }
            else -> node
        }
        return walk(element)
    }

    private const val TYPE = "type"
    private const val BUFFER = 8 * 1024
}
```

- [ ] **Step 5: Write the port, the store and the sentences**

Create `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptArchive.kt`:

```kotlin
package dev.kestrel.conversation.transcript

/**
 * The transcript's table, as the store keeps it (spec 22.2.3; plan 8A): plain columns for order and retention, and a
 * summary and compressed details per event, which only [TranscriptStore] reads. `:app`'s `RoomTranscriptArchive`
 * implements it with `:core:privacy`'s `TurnEventArchiveStore`, which encrypts both under the key `kestrel.conversations`;
 * the JVM tests use the fixtures' `MemoryTranscript`. An event lives as long as its conversation's row: the table deletes
 * it with that row, so the port has no deletion of its own.
 */
interface TranscriptArchive {
    /**
     * Stores [rows] in one transaction, in their order, each with its conversation's next number, and keeps each
     * conversation's details within [detailsLimit] bytes by clearing its oldest events' details; returns the numbers. It
     * throws, and stores nothing, when a row's conversation does not exist.
     */
    suspend fun append(rows: List<TranscriptRow>, detailsLimit: Long): List<Long>

    /** The summaries of [conversation]'s events after [afterSeq], in their order, at most [limit]. */
    suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead>

    /** The details of [conversation]'s event [seq]. */
    suspend fun details(conversation: String, seq: Long): TranscriptDetailsRead
}

/** An event to store: its plain columns, its summary and its compressed details. toString prints only sizes. */
class TranscriptRow(
    val id: String,
    val conversation: String,
    val command: Int,
    val runId: String?,
    val kind: String,
    val atMillis: Long,
    val summary: ByteArray,
    val details: ByteArray,
) {
    override fun toString(): String = "TranscriptRow(kind=$kind, command=$command, summary=${summary.size} bytes, details=${details.size} bytes)"
}

/** An event as a page reads it: [summary] is null when it cannot be read; [removed] says that the bound cleared its details. */
class TranscriptSummaryRead(
    val id: String,
    val seq: Long,
    val command: Int,
    val runId: String?,
    val kind: String,
    val atMillis: Long,
    val summary: ByteArray?,
    val removed: Boolean,
) {
    override fun toString(): String = "TranscriptSummaryRead(seq=$seq, kind=$kind, summary=${summary?.size}, removed=$removed)"
}

/** An event's details as one read gives them. */
sealed interface TranscriptDetailsRead {
    class Readable(val details: ByteArray) : TranscriptDetailsRead {
        override fun toString(): String = "Readable(${details.size} bytes)"
    }

    data object Removed : TranscriptDetailsRead

    data object Unreadable : TranscriptDetailsRead

    data object Gone : TranscriptDetailsRead
}
```

Create `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptStore.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.conversation.model.ConversationId
import java.security.SecureRandom

/**
 * An event that waits for the conversation's writer (plan 8A): its conversation, the number of its record, the event, when
 * it came on the wall clock, its place in the engine's order ([order], which a batch that goes again keeps), and how often
 * an append of it failed.
 */
data class PendingEvent(
    val conversation: ConversationId,
    val record: Int,
    val event: TranscriptEvent,
    val atWall: Long,
    val order: Long = 0,
    val tries: Int = 0,
)

/**
 * An event as a page gives it (spec 22.2.4): its id, its number, its record, its run, its [kind] (null for a kind of a
 * later version), its time, its [summary] (null when it cannot be read) and whether the bound [removed] its details.
 * toString prints only kinds and numbers.
 */
class EventSummary(
    val id: String,
    val seq: Long,
    val command: Int,
    val runId: String?,
    val kind: EventKind?,
    val atWall: Long,
    val summary: TurnSummary?,
    val removed: Boolean,
) {
    override fun toString(): String = "EventSummary(seq=$seq, kind=$kind, command=$command, summary=$summary, removed=$removed)"
}

/** An event read whole (spec 22.2.4). */
sealed interface EventDetails {
    /** The event, and how many characters its own bound left out of it ([cut]). */
    class Readable(val event: TranscriptEvent, val cut: Int) : EventDetails {
        override fun toString(): String = "Readable($event, cut=$cut)"
    }

    /** The bound of its conversation removed its details ([TranscriptTexts.REMOVED]). */
    data object Removed : EventDetails

    /**
     * The event was too large to keep even after its texts were cut ([TranscriptTexts.TOO_LARGE]); its summary is whole,
     * and [cut] counts the characters that were cut before.
     */
    data class TooLarge(val cut: Int) : EventDetails

    /** Its details fail their check, are damaged, or pass their bound. */
    data object Unreadable : EventDetails

    /** There is no such event, or its conversation was deleted. */
    data object Gone : EventDetails
}

/**
 * The transcript of every conversation (spec 22.2; plan 8A) over [archive]: [append] encodes events ([TranscriptCodec])
 * and stores them in one transaction with their conversations' next numbers, within [CONVERSATION_DETAILS_BYTES] of
 * details per conversation; [page] reads the summaries in pages by `seq`; [details] reads one event whole. Each event
 * gets a random 128-bit id from [random]. The conversation's engine is its only writer.
 */
class TranscriptStore(private val archive: TranscriptArchive, private val random: SecureRandom = SecureRandom()) {
    suspend fun append(events: List<PendingEvent>): List<Long> {
        if (events.isEmpty()) return emptyList()
        val rows = events.map { pending ->
            val encoded = TranscriptCodec.encode(pending.event)
            TranscriptRow(newId(), pending.conversation.value, pending.record, pending.event.runId, pending.event.kind.wire, pending.atWall, encoded.summary, encoded.details)
        }
        return archive.append(rows, CONVERSATION_DETAILS_BYTES)
    }

    suspend fun page(conversation: ConversationId, afterSeq: Long = 0, limit: Int = PAGE): List<EventSummary> =
        archive.page(conversation.value, afterSeq, limit).map { read ->
            EventSummary(read.id, read.seq, read.command, read.runId, EventKind.ofWire(read.kind), read.atMillis, read.summary?.let(TranscriptCodec::summary), read.removed)
        }

    suspend fun details(conversation: ConversationId, seq: Long): EventDetails = when (val read = archive.details(conversation.value, seq)) {
        is TranscriptDetailsRead.Readable -> TranscriptCodec.details(read.details)?.let { decoded ->
            decoded.event?.let { EventDetails.Readable(it, decoded.cut) } ?: EventDetails.TooLarge(decoded.cut)
        } ?: EventDetails.Unreadable
        TranscriptDetailsRead.Removed -> EventDetails.Removed
        TranscriptDetailsRead.Unreadable -> EventDetails.Unreadable
        TranscriptDetailsRead.Gone -> EventDetails.Gone
    }

    private fun newId(): String = ByteArray(ID_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    override fun toString(): String = "TranscriptStore"

    companion object {
        /** The summaries that one page reads (spec 22.2.4). */
        const val PAGE = 100

        /** The compressed details that one conversation keeps at most (spec 22.2.3). */
        const val CONVERSATION_DETAILS_BYTES = 32L * 1024 * 1024

        private const val ID_BYTES = 16
    }
}
```

Create `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptTexts.kt`:

```kotlin
package dev.kestrel.conversation.transcript

/** The transcript's sentences of its bounds and of the redaction (spec 22.2.2 and 22.2.3), which plan 8B's rows show. */
object TranscriptTexts {
    /** An event whose details the bound of its conversation removed; never "expired". */
    const val REMOVED = "The details of this step were removed to keep this conversation under 32 MB."

    /** A response in which Kestrel hid values ([dev.kestrel.agent.transcript.TurnEvent.ResponseReceived.hidden]). */
    const val HIDDEN = "Kestrel hid values like codes in what the model wrote."

    /** An event whose own bound left out [characters] of its details. */
    fun cut(characters: Int): String = "Kestrel left out $characters characters of this step to keep it under 256 KB."

    /** An event that was too large to keep even after its texts were cut ([EventDetails.TooLarge]); its summary stays. */
    const val TOO_LARGE = "The details of this step were too large to keep."
}
```

- [ ] **Step 6: Write the fixture of the table, and let the archive's deletions take its events**

Create `core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryTranscript.kt`:

```kotlin
package dev.kestrel.conversation.testing

import dev.kestrel.conversation.transcript.TranscriptArchive
import dev.kestrel.conversation.transcript.TranscriptDetailsRead
import dev.kestrel.conversation.transcript.TranscriptRow
import dev.kestrel.conversation.transcript.TranscriptSummaryRead
import java.io.IOException

/**
 * The transcript's table in memory, for the JVM tests (plan 8A), as plan 8A's `TurnEventDao` keeps it: its rows with their
 * numbers, one sequence per conversation, the bound of each conversation's details, and the foreign key, which refuses a
 * batch with an event of a conversation that [conversations] does not hold and which [MemoryArchive] applies when it
 * deletes a conversation. [unreadable] names the events whose columns fail their check; [limits] keeps each append's bound.
 */
class MemoryTranscript(private val conversations: () -> Set<String>) : TranscriptArchive {
    class Row(
        val id: String,
        val conversation: String,
        val seq: Long,
        val command: Int,
        val runId: String?,
        val kind: String,
        val atMillis: Long,
        val summary: ByteArray,
        var details: ByteArray?,
    ) {
        override fun toString(): String = "Row(seq=$seq, kind=$kind, details=${details?.size})"
    }

    val rows = mutableListOf<Row>()
    val unreadable = mutableSetOf<String>()
    val limits = mutableListOf<Long>()

    /** The next [failingAppends] appends throw before they change anything, as a full disk does. */
    var failingAppends = 0

    override suspend fun append(rows: List<TranscriptRow>, detailsLimit: Long): List<Long> {
        if (failingAppends > 0) {
            failingAppends--
            throw IOException("the disk is full")
        }
        val known = conversations()
        check(rows.all { it.conversation in known }) { "FOREIGN KEY constraint failed" }
        limits += detailsLimit
        val numbers = rows.map { row ->
            val seq = (of(row.conversation).lastOrNull()?.seq ?: 0) + 1
            this.rows += Row(row.id, row.conversation, seq, row.command, row.runId, row.kind, row.atMillis, row.summary.copyOf(), row.details.copyOf())
            seq
        }
        for (conversation in rows.map { it.conversation }.toSet()) keepWithin(conversation, detailsLimit)
        return numbers
    }

    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        of(conversation).filter { it.seq > afterSeq }.take(limit).map { row ->
            TranscriptSummaryRead(row.id, row.seq, row.command, row.runId, row.kind, row.atMillis, if (row.id in unreadable) null else row.summary.copyOf(), row.details == null)
        }

    override suspend fun details(conversation: String, seq: Long): TranscriptDetailsRead {
        val row = of(conversation).firstOrNull { it.seq == seq } ?: return TranscriptDetailsRead.Gone
        val details = row.details ?: return TranscriptDetailsRead.Removed
        return if (row.id in unreadable) TranscriptDetailsRead.Unreadable else TranscriptDetailsRead.Readable(details.copyOf())
    }

    /** The events of [conversation] in their order. */
    fun of(conversation: String): List<Row> = rows.filter { it.conversation == conversation }.sortedBy { it.seq }

    /** What the table's foreign key does when [conversation]'s row is deleted. */
    fun removeConversation(conversation: String) {
        rows.removeAll { it.conversation == conversation }
    }

    /** What "delete history" leaves. */
    fun clear() {
        rows.clear()
        unreadable.clear()
    }

    private fun keepWithin(conversation: String, limit: Long) {
        var over = of(conversation).sumOf { it.details?.size?.toLong() ?: 0 } - limit
        for (row in of(conversation).filter { it.details != null }) {
            if (over <= 0) return
            over -= row.details!!.size
            row.details = null
        }
    }

    override fun toString(): String = "MemoryTranscript(rows=${rows.size})"
}
```

In `core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryArchive.kt`, replace:

```kotlin
 * After every write that stores shards, it checks what the store's design rests on (design 9.2): the shards decode, their
 * stamp is the table's, and no open row is in them; a write that breaks it fails the test.
 */
```

with:

```kotlin
 * After every write that stores shards, it checks what the store's design rests on (design 9.2): the shards decode, their
 * stamp is the table's, and no open row is in them; a write that breaks it fails the test.
 *
 * [transcript] is the transcript's table beside it (plan 8A): every deletion of a row, by a write, the purge, "Delete all
 * past conversations" or "delete history", deletes the row's events, as the table's foreign key does, and a write that
 * stores a row again keeps them, as Room's upsert does.
 */
```

replace:

```kotlin
    var keyErased = false
    var keyKept = false
```

with:

```kotlin
    var keyErased = false
    var keyKept = false
    val transcript = MemoryTranscript { rows.keys.toSet() }
```

replace:

```kotlin
        for (row in change.rows) {
            if (row.header.open) closeOthers(row.header.id)
            remove(row.header.id)
            rows[row.header.id] = row
        }
```

with:

```kotlin
        for (row in change.rows) {
            if (row.header.open) closeOthers(row.header.id)
            // A stored row replaces its earlier version, as Room's upsert does, so its events stay (plan 8A).
            rows.remove(row.header.id)
            unreadable.remove(row.header.id)
            unknown.remove(row.header.id)
            rows[row.header.id] = row
        }
```

replace:

```kotlin
        rows.clear()
        unreadable.clear()
        unknown.clear()
        if (keyKept) {
```

with:

```kotlin
        rows.clear()
        unreadable.clear()
        unknown.clear()
        transcript.clear()
        if (keyKept) {
```

and replace:

```kotlin
    private fun remove(id: String) {
        rows.remove(id)
        unreadable.remove(id)
        unknown.remove(id)
    }
```

with:

```kotlin
    // A deleted row takes its events, as the table's foreign key does (plan 8A).
    private fun remove(id: String) {
        rows.remove(id)
        unreadable.remove(id)
        unknown.remove(id)
        transcript.removeConversation(id)
    }
```

- [ ] **Step 7: Run the conversation's tests**

Run: `scripts\gradle.ps1 :core:conversation:test`
Expected: PASS, C₀ + 13 tests (332), with `TranscriptCodecTest` 6, `TranscriptStoreTest` 4 and `RecordEventsTest` 3; `ArchivedConversationStoreTest` 43 and every other test as before (the archive's rows behave as before; only their events are new).

- [ ] **Step 8: Write the store's rules into the spec**

In `docs/superpowers/specs/2026-11-12-kestrel-design.md`, replace:

```text
Both are encrypted under the key `kestrel.conversations`, with the row's id as associated data, as the conversation rows are (section 13.4). The pair (conversation, `seq`) is unique.
```

with:

```text
Both are encrypted under the key `kestrel.conversations`, each bound to the row's id and its column's name as associated data (`turn_events/<id>/summary` and `turn_events/<id>/details`), so that neither can be moved to another row or to the other column, as the conversation rows are bound to theirs (section 13.4). The pair (conversation, `seq`) is unique, and the store numbers a conversation's events in the transaction that stores them. The conversation's id is a foreign key to `conversations` with `ON DELETE CASCADE`, so an event never outlives its conversation and is never stored for one that does not exist.
```

replace:

```text
"Delete history" deletes every event in the same transaction as the conversations and before their key is erased (section 13.5). The purge runs with the conversations' purge.
```

with:

```text
"Delete history" deletes every event in the same transaction as the conversations and before their key is erased (section 13.5). The foreign key deletes a conversation's events in the very statement that deletes the conversation, so the purge, every deletion and "Delete history" take them without a step of their own.
```

and replace:

```text
When a new event would pass that, Kestrel clears the details of that conversation's oldest events, keeps their summaries, and the expanded row says what happened: "The details of this step were removed to keep this conversation under 32 MB." It never says that they expired.
```

with:

```text
When a new event would pass that, Kestrel clears the details of that conversation's oldest events, keeps their summaries, and the expanded row says what happened: "The details of this step were removed to keep this conversation under 32 MB." It never says that they expired. A cleared event's `details` column is empty (`NULL`), so the store knows it without decrypting anything. An event that would pass its own bound has its longest text halved until it fits, and its expanded row says "Kestrel left out N characters of this step to keep it under 256 KB."; in practice no event comes near it. An event that still does not fit when no text of at least 64 characters is left keeps its summary, and its expanded row says "The details of this step were too large to keep.", so that it never costs the other events of its batch.
```

- [ ] **Step 9: Commit**

```powershell
git add core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptEvent.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/RecordEvents.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptCodec.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptArchive.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptStore.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptTexts.kt core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryTranscript.kt core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryArchive.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptCodecTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptStoreTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/RecordEventsTest.kt docs/superpowers/specs/2026-11-12-kestrel-design.md
git commit -m "feat(conversation): the transcript's stored union, its codec within its bounds, its port and its store; spec 22.2.3; :core:conversation +13 (plan 8A)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
scripts\gradle.ps1 --stop
```

---

### Task 5: The conversation stores its events; the install that migrates the owner's database

**Files:**
- Modify: `core/agent/src/main/kotlin/dev/kestrel/agent/goal/GoalPort.kt`, `core/agent/src/testFixtures/kotlin/dev/kestrel/agent/testing/Fakes.kt` (`FakeGoal`), `core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/RunningGoal.kt`, `core/conversation/src/main/kotlin/dev/kestrel/conversation/engine/ConversationEngine.kt`, `app/src/main/kotlin/dev/kestrel/app/AppGraph.kt`, `AGENTS.md`, `docs/superpowers/specs/2026-11-24-conversations-design.md` (9.2)
- Create: `app/src/main/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchive.kt`
- Test: `core/conversation/src/test/kotlin/dev/kestrel/conversation/engine/ConversationEngineTest.kt`, `core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/GoalRunnerTest.kt` and `ScreenTakingGoalTest.kt` (their listeners only), `app/src/androidTest/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchiveTest.kt` (new), `app/src/androidTest/kotlin/dev/kestrel/app/AppGraphTest.kt`

**Interfaces:**
- Consumes: Task 2's `TurnEvent`; Task 3's `PrivacyStore.transcript` (`TurnEventArchiveStore`, `PlainTurnEvent`, `StoredTurnDetails`); Task 4's `TranscriptEvent`, `RecordEvents`, `TranscriptStore`, `PendingEvent`, `TranscriptArchive` and `MemoryArchive.transcript`.
- Produces:
  - `suspend fun GoalPort.event(event: TurnEvent)`, which returns once the conversation has tried to store the event, and `fun GoalPort.lastEvents(events: List<TurnEvent>)`, which queues a run's closing events without waiting; `NoGoal` drops both; `FakeGoal.events` and `FakeGoal.eventFailure`.
  - `suspend fun GoalListener.event(event: TurnEvent)` and `fun GoalListener.lastEvents(events: List<TurnEvent>)`; `RunningGoal` passes both on.
  - `ConversationEngine(scope, store, transcript: TranscriptStore, goals, …)`: every line that the open conversation's records gain and every run event of its goal go to the writer in the engine's order, one batch at a time; a conversation's events are appended only after a save of it succeeded, so a batch goes with the save that holds its records, and the events of a conversation whose save failed go back untried and travel with its next save. A trace or an event returns once its save and its batch were tried. An append that fails is reported by its class ("Storing the transcript") and its batch goes again before the newer events, at most 3 tries; "delete history" drops only the waiting events of the conversations that it deleted.
  - `internal class RoomTranscriptArchive(table: TurnEventArchiveStore) : TranscriptArchive` and `AppGraph.conversationTranscript: TranscriptStore`, which the engine gets.
  - Kestrel's database on kestrel-api37 at version 5, and AGENTS.md's rule that only builds with this plan's Task 3 go there.

Counts: `:core:conversation` + 8 (340 after Task 4's 332; `ConversationEngineTest` 63 + 8); `:core:agent` + 0 (390, after Task 2's review fixes); `:app` JVM + 0 (960); `:app` device AD₀ + 2 (526 with AD₀ = 524: `RoomTranscriptArchiveTest` 1, `AppGraphTest` 7 + 1).

- [ ] **Step 1: Write the failing engine tests**

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/engine/ConversationEngineTest.kt`, add the imports `dev.kestrel.conversation.transcript.EventDetails`, `dev.kestrel.conversation.transcript.EventKind`, `dev.kestrel.conversation.transcript.KestrelLineKind`, `dev.kestrel.conversation.transcript.TranscriptEvent` and `dev.kestrel.conversation.transcript.TranscriptStore`, and replace:

```kotlin
    private val store = ArchivedConversationStore(archive, scope.backgroundScope) {}
```

with:

```kotlin
    private val store = ArchivedConversationStore(archive, scope.backgroundScope) {}
    private val transcript = TranscriptStore(archive.transcript)
```

replace:

```kotlin
        val engine = ConversationEngine(
            engineScope, store, goals, local, mapOf(InputChannel.VOICE to voice, InputChannel.TEXT to text), { PermissionEnd.GRANTED },
```

with:

```kotlin
        val engine = ConversationEngine(
            engineScope, store, transcript, goals, local, mapOf(InputChannel.VOICE to voice, InputChannel.TEXT to text), { PermissionEnd.GRANTED },
```

and replace:

```kotlin
    @Test
    fun aRestartWithinTheQuietTimeKeepsTheConversationOpenForTheRest() = scope.runTest {
```

with:

```kotlin
    // The record's lines of a conversation's transcript, in their order; Task 6's run events stand between them.
    private suspend fun lines(id: ConversationId) = transcript.page(id).filter { it.kind == EventKind.OWNER_LINE || it.kind == EventKind.KESTREL_LINE }

    // Plan 8A: every line that the open conversation's record gains is stored with the next number as it arrives, before
    // the trace returns to the run: the request first, Kestrel's words while the goal works, and the final answer last.
    @Test
    fun everyLineOfARecordIsStoredInItsOrderBeforeItsTraceReturns() = scope.runTest {
        val environment = environment(say("On it."), listSms, finish(1))
        var whileWorking: List<String>? = null
        environment.afterCall = { calls ->
            if (calls == 2) whileWorking = archive.transcript.rows.map { it.kind }.filter { it == "owner-line" || it == "kestrel-line" }
        }
        val engine = engine(environment)
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val id = engine.view.value.id!!
        assertEquals(listOf("owner-line", "kestrel-line"), whileWorking)
        val lines = lines(id)
        assertEquals(listOf(EventKind.OWNER_LINE, EventKind.KESTREL_LINE, EventKind.KESTREL_LINE), lines.map { it.kind })
        assertEquals(listOf("Read my latest SMS", "On it."), lines.take(2).map { it.summary!!.text })
        assertEquals(KestrelLineKind.ANSWER, ((transcript.details(id, lines.last().seq) as EventDetails.Readable).event as TranscriptEvent.KestrelLine).line)
        assertEquals(lines.map { it.seq }.sorted(), lines.map { it.seq })
        assertTrue(lines.all { it.command == 1 && it.runId == null })
        assertEquals((1L..transcript.page(id).size).toList(), transcript.page(id).map { it.seq })
    }

    // Spec 22.2.2: the transcript outlives the process, and the next process goes on with the conversation's sequence.
    @Test
    fun theTranscriptOutlivesTheProcessAndTheNextGoesOnWithItsSequence() = scope.runTest {
        val first = engine(environment(listSms, finish(1)))
        first.restore()
        first.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = first.view.value.id!!
        val before = transcript.page(id).map { it.id }

        val second = engine(environment(fail), ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.OPEN, second.restore())
        second.submit(typed("And the one before"))
        runCurrent()

        val after = transcript.page(id)
        assertEquals(before, after.take(before.size).map { it.id })
        assertEquals((1L..after.size).toList(), after.map { it.seq })
        assertEquals("And the one before", after.first { it.kind == EventKind.OWNER_LINE && it.command == 2 }.summary!!.text)
    }

    // Spec 22.2.3: a past conversation's events go with it, alone and with "Delete all past conversations"; the open
    // conversation keeps its own.
    @Test
    fun aDeletedPastConversationTakesItsEventsAndTheOpenOneKeepsItsOwn() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1), listSms, finish(1)))
        engine.restore()
        val ids = (1..3).map { n ->
            engine.submit(typed("Read my latest SMS, $n"))
            runCurrent()
            val id = engine.view.value.id!!
            if (n < 3) {
                advanceTimeBy(61_000)
                runCurrent()
            }
            id
        }
        assertTrue(ids.all { archive.transcript.of(it.value).isNotEmpty() })

        assertEquals(PastDeletion.DELETED, engine.deletePast(ids[0]))
        assertTrue(archive.transcript.of(ids[0].value).isEmpty())
        assertEquals(PastDeletion.DELETED, engine.deleteAllPast())
        assertTrue(archive.transcript.of(ids[1].value).isEmpty())
        assertTrue(archive.transcript.of(ids[2].value).isNotEmpty())
    }

    // Section 13.5: "delete history" deletes every event with the conversations, and the next command's events start anew.
    @Test
    fun deleteHistoryDeletesEveryEventAndTheNextConversationStartsItsOwnSequence() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        assertEquals(HistoryDeletion.DELETED, engine.deleteHistory())
        runCurrent()
        assertTrue(archive.transcript.rows.isEmpty())

        engine.submit(typed("Read my latest SMS again"))
        runCurrent()
        assertEquals(1L, transcript.page(engine.view.value.id!!).first().seq)
    }

    // Spec 22.2.3: the retention's purge takes a purged conversation's events, and a continued conversation, whose
    // continuation counts as its last change, keeps its own.
    @Test
    fun thePurgeTakesAPurgedConversationsEventsAndAContinuedOneKeepsThem() = scope.runTest {
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)))
        engine.restore()
        val ids = (1..2).map { n ->
            engine.submit(typed("Read my latest SMS, $n"))
            runCurrent()
            val id = engine.view.value.id!!
            advanceTimeBy(61_000)
            runCurrent()
            id
        }
        val day = ArchivedConversationStore.DAY_MILLIS
        val continued = checkNotNull(store.reopen(ids[1], closing = null, nowWall = clock.wallMillis() + 20 * day, testMode = false))
        store.save(continued.copy(open = false))

        assertEquals(1, store.purge(retentionDays = 30, nowWall = clock.wallMillis() + 31 * day))

        assertTrue(archive.transcript.of(ids[0].value).isEmpty())
        assertTrue(archive.transcript.of(ids[1].value).isNotEmpty())
    }

    // Plan 8A: a batch that the store could not write is reported by its class and goes again before the newer events,
    // and the goal goes on.
    @Test
    fun aBatchThatCouldNotBeStoredGoesAgainBeforeTheNewerEventsAndTheGoalGoesOn() = scope.runTest {
        val failures = mutableListOf<Pair<String, Throwable>>()
        archive.transcript.failingAppends = 1
        val engine = engine(environment(say("On it."), listSms, finish(1)), report = { what, error -> failures += what to error })
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        assertEquals(listOf("Storing the transcript"), failures.map { it.first })
        assertTrue(failures.single().second is IOException)
        assertEquals(EndReason.FINISHED, engine.view.value.records.single().end)
        assertEquals(listOf("Read my latest SMS", "On it."), lines(engine.view.value.id!!).take(2).map { it.summary!!.text })
    }

    // Plan 8A: a conversation's events are stored only after a save of it succeeded. While its saves fail, they wait without
    // counting a try, and the next save that succeeds takes them, in their order and with their numbers in one sequence.
    @Test
    fun aFailedSaveKeepsItsEventsForTheNextSaveInTheirOrder() = scope.runTest {
        val reports = mutableListOf<String>()
        val engine = engine(environment(say("On it."), listSms, finish(1)), report = { what, _ -> reports += what })
        engine.restore()
        archive.failures["write"] = IOException("The disk is full")

        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = engine.view.value.id!!
        assertTrue(archive.transcript.rows.isEmpty())

        archive.failures.clear()
        engine.signal(PhoneSignal.UNLOCKED)
        runCurrent()

        assertTrue(reports.isNotEmpty() && reports.all { it == "Saving the conversation" })
        val stored = transcript.page(id)
        assertEquals((1L..stored.size).toList(), stored.map { it.seq })
        val lines = lines(id)
        assertEquals(listOf("Read my latest SMS", "On it."), lines.take(2).map { it.summary!!.text })
        assertEquals(EventKind.KESTREL_LINE, lines.last().kind)
    }

    // Section 13.5: "delete history" takes only the events that waited for the conversations that it deleted; a command
    // after the request opens a conversation whose events are stored from its first line on.
    @Test
    fun deleteHistoryKeepsTheEventsOfTheConversationThatACommandAfterItOpened() = scope.runTest {
        val gated = GatedStore(store)
        val engine = engine(environment(listSms, finish(1), listSms, finish(1)), gated)
        engine.restore()
        engine.submit(typed("Read my latest SMS"))
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        gated.gate = gate

        engine.submit(input(InputChannel.TEXT, InputIntent.NewConversation))
        runCurrent()
        var deletion: HistoryDeletion? = null
        launch { deletion = engine.deleteHistory() }
        runCurrent()
        engine.submit(typed("Read my newest SMS"))
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(HistoryDeletion.DELETED, deletion)
        val kept = store.open()!!
        assertEquals(setOf(kept.id.value), archive.transcript.rows.map { it.conversation }.toSet())
        val first = lines(kept.id).first()
        assertEquals(1L to "Read my newest SMS", first.seq to first.summary!!.text)
    }

    @Test
    fun aRestartWithinTheQuietTimeKeepsTheConversationOpenForTheRest() = scope.runTest {
```

- [ ] **Step 2: Run the tests to see them fail**

Run: `scripts\gradle.ps1 :core:conversation:test --tests 'dev.kestrel.conversation.engine.ConversationEngineTest'`
Expected: FAIL, the compiler reports `Too many arguments` (or a type mismatch) for `ConversationEngine(` with the transcript.

- [ ] **Step 3: Let the goal's events reach the conversation**

In `core/agent/src/main/kotlin/dev/kestrel/agent/goal/GoalPort.kt`, add the import `dev.kestrel.agent.transcript.TurnEvent`, and replace:

```kotlin
    /** Something that the command's record needs, as it happens. */
    suspend fun traced(entry: TraceEntry)
```

with:

```kotlin
    /** Something that the command's record needs, as it happens. */
    suspend fun traced(entry: TraceEntry)

    /**
     * One event of the run for the transcript (spec 22.2.2; plan 8A), as it happens; returns once the conversation has
     * tried to store it, so that a run that the end of Kestrel's process cuts keeps every event before the cut.
     */
    suspend fun event(event: TurnEvent)

    /**
     * The run's closing events (plan 8A): queued in their order without waiting for the store, so that "stop" or a touch
     * ends the goal as fast as it did; nothing of the run acts after them.
     */
    fun lastEvents(events: List<TurnEvent>)
```

and replace:

```kotlin
    override suspend fun traced(entry: TraceEntry) = Unit
}
```

with:

```kotlin
    override suspend fun traced(entry: TraceEntry) = Unit

    override suspend fun event(event: TurnEvent) = Unit

    override fun lastEvents(events: List<TurnEvent>) = Unit
}
```

In `core/agent/src/testFixtures/kotlin/dev/kestrel/agent/testing/Fakes.kt`, add the import `dev.kestrel.agent.transcript.TurnEvent`, and replace:

```kotlin
    val traces = mutableListOf<TraceEntry>()
    var onTake: () -> Unit = {}
```

with:

```kotlin
    val traces = mutableListOf<TraceEntry>()

    /** The run's events for the transcript, in their order (plan 8A); [eventFailure], when set, fails each one instead. */
    val events = mutableListOf<TurnEvent>()
    var eventFailure: Exception? = null
    var onTake: () -> Unit = {}
```

and replace:

```kotlin
    override suspend fun traced(entry: TraceEntry) {
        traces += entry
    }

    override fun toString(): String = "FakeGoal(steering=${steering.size}, steps=${steps.size}, checklists=${checklists.size}, traces=${traces.size})"
```

with:

```kotlin
    override suspend fun traced(entry: TraceEntry) {
        traces += entry
    }

    override suspend fun event(event: TurnEvent) {
        eventFailure?.let { throw it }
        events += event
    }

    override fun lastEvents(events: List<TurnEvent>) {
        eventFailure?.let { throw it }
        this.events += events
    }

    override fun toString(): String =
        "FakeGoal(steering=${steering.size}, steps=${steps.size}, checklists=${checklists.size}, traces=${traces.size}, events=${events.size})"
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/RunningGoal.kt`, add the import `dev.kestrel.agent.transcript.TurnEvent`, and replace:

```kotlin
    /** Something that the goal's record needs; returns once the record holds it and is saved. */
    suspend fun traced(entry: TraceEntry)
```

with:

```kotlin
    /** Something that the goal's record needs; returns once the record holds it and is saved. */
    suspend fun traced(entry: TraceEntry)

    /** One event of the round's run for the transcript; returns once the conversation has tried to store it (plan 8A). */
    suspend fun event(event: TurnEvent)

    /** The round's run's closing events, queued without waiting (plan 8A). */
    fun lastEvents(events: List<TurnEvent>)
```

and replace:

```kotlin
    override suspend fun traced(entry: TraceEntry) = listener.traced(entry)
```

with:

```kotlin
    override suspend fun traced(entry: TraceEntry) = listener.traced(entry)

    override suspend fun event(event: TurnEvent) = listener.event(event)

    override fun lastEvents(events: List<TurnEvent>) = listener.lastEvents(events)
```

The tests' own listeners implement the new function. In `core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/GoalRunnerTest.kt`, add the import `dev.kestrel.agent.transcript.TurnEvent`, and replace:

```kotlin
        override suspend fun traced(entry: TraceEntry) {
            traces += entry
        }
```

with:

```kotlin
        override suspend fun traced(entry: TraceEntry) {
            traces += entry
        }

        override suspend fun event(event: TurnEvent) = Unit

        override fun lastEvents(events: List<TurnEvent>) = Unit
```

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/ScreenTakingGoalTest.kt`, add the same import, and replace:

```kotlin
        override suspend fun traced(entry: TraceEntry) = Unit
```

with:

```kotlin
        override suspend fun traced(entry: TraceEntry) = Unit

        override suspend fun event(event: TurnEvent) = Unit

        override fun lastEvents(events: List<TurnEvent>) = Unit
```

- [ ] **Step 4: Store the events in the engine's order**

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/engine/ConversationEngine.kt`, add the imports `dev.kestrel.agent.transcript.TurnEvent`, `dev.kestrel.conversation.transcript.PendingEvent`, `dev.kestrel.conversation.transcript.RecordEvents`, `dev.kestrel.conversation.transcript.TranscriptEvent` and `dev.kestrel.conversation.transcript.TranscriptStore`.

Replace:

```kotlin
 * input that asked for it.
 */
class ConversationEngine(
    private val scope: CoroutineScope,
    private val store: ConversationStore,
    private val goals: GoalRunner,
```

with:

```kotlin
 * input that asked for it.
 *
 * The transcript (spec 22.2; plan 8A): every line that the open conversation's records gain ([RecordEvents]) and every
 * event of its goal's runs wait for the writer in the order in which they came, and the writer appends them to
 * [transcript], one batch at a time. A conversation's events are appended only after a save of it succeeded, so that its
 * row exists: a batch goes with the save that holds its records, and the events of a conversation whose last save failed
 * go back untried and wait for its next save, which the failed save has already asked for. A trace or a run's event
 * returns once its save and its batch were tried, so that what a run did before the end of Kestrel's process is stored.
 * An append that fails is reported by its class, and its batch goes again before the newer events, at most
 * [MAX_EVENT_TRIES] tries. While a switch or the settings page's "Delete history" holds the writes, the events wait with
 * them, and "delete history" drops the waiting events of the conversations that it deleted.
 */
class ConversationEngine(
    private val scope: CoroutineScope,
    private val store: ConversationStore,
    private val transcript: TranscriptStore,
    private val goals: GoalRunner,
```

replace:

```kotlin
        /** The settings page's "Delete history" after its own question; [done] gets how it ended. */
        class DeleteHistory(val done: CompletableDeferred<HistoryDeletion>) : Message
```

with:

```kotlin
        /**
         * An event of the running round's run, for record [record] of [conversation]; [done], when the run waits, completes
         * once its batch was tried. A run's closing events come without [done] (`GoalPort.lastEvents`).
         */
        class Turn(val conversation: ConversationId, val record: Int, val event: TranscriptEvent, val done: CompletableDeferred<Unit>?) : Message

        /**
         * The writer is done with a batch (plan 8A): the append of [failed] failed and counts as one try; [held] was not
         * tried, because the last save of its conversation failed, and waits for that conversation's next save.
         */
        class BatchEnded(val failed: List<PendingEvent>, val held: List<PendingEvent>) : Message

        /** The settings page's "Delete history" after its own question; [done] gets how it ended. */
        class DeleteHistory(val done: CompletableDeferred<HistoryDeletion>) : Message
```

replace:

```kotlin
        class HistoryDeletionEnded(val deleted: Boolean, val closing: ConversationSnapshot?, val done: CompletableDeferred<HistoryDeletion>) : Message {
```

with:

```kotlin
        // [takesBefore]: the waiting events that the deletion takes when it deleted, those that came before it (plan 8A).
        class HistoryDeletionEnded(
            val deleted: Boolean,
            val closing: ConversationSnapshot?,
            val takesBefore: Long,
            val done: CompletableDeferred<HistoryDeletion>,
        ) : Message {
```

replace:

```kotlin
        /** Stores [snapshot]; the traces in [saved] wait until it is written. */
        class Save(val snapshot: ConversationSnapshot, val saved: List<CompletableDeferred<Unit>>) : Write
```

with:

```kotlin
        /**
         * Stores [snapshot], and then appends [events] (plan 8A); the traces and events in [saved] wait until both were
         * tried.
         */
        class Save(val snapshot: ConversationSnapshot, val saved: List<CompletableDeferred<Unit>>, val events: List<PendingEvent> = emptyList()) : Write
```

replace:

```kotlin
        /** Completes [done] once every write before it is stored. */
        class Barrier(val done: CompletableDeferred<Unit>) : Write
```

with:

```kotlin
        /** Completes [done] once every write before it is stored. */
        class Barrier(val done: CompletableDeferred<Unit>) : Write

        /** Appends [events] to the transcript; the traces and events in [stored] wait until it was tried (plan 8A). */
        class Events(val events: List<PendingEvent>, val stored: List<CompletableDeferred<Unit>>) : Write
```

replace:

```kotlin
    private var dirty = false
    private val unsaved = mutableListOf<CompletableDeferred<Unit>>()
```

with:

```kotlin
    private var dirty = false
    private val unsaved = mutableListOf<CompletableDeferred<Unit>>()

    // The transcript (plan 8A). [pendingEvents]: the events that wait for the writer, by their [PendingEvent.order];
    // [eventsWaiting]: the traces and events that wait for a batch that has not gone yet; [inFlight]: a batch is with the
    // writer, so the next one waits for its end; [awaitingSave]: the conversations whose events the writer gave back
    // untried, which go only with a save of their conversation.
    private val pendingEvents = mutableListOf<PendingEvent>()
    private val eventsWaiting = mutableListOf<CompletableDeferred<Unit>>()
    private var inFlight = false
    private val awaitingSave = mutableSetOf<ConversationId>()
    private var nextOrder = 0L

    // The writer's own: the conversations whose last save failed, whose row may not exist (plan 8A).
    private val failedSaves = mutableSetOf<ConversationId>()
```

replace:

```kotlin
                is Message.DeleteHistory -> deleteHistory(message.done)
                is Message.HistoryDeletionEnded -> deletionEnded(message)
            }
```

with:

```kotlin
                is Message.Turn -> {
                    turn(message)
                    persist()
                }
                is Message.BatchEnded -> {
                    batchEnded(message)
                    persist()
                }
                is Message.DeleteHistory -> deleteHistory(message.done)
                is Message.HistoryDeletionEnded -> deletionEnded(message)
            }
```

The loop's `finally` stays as it is: a trace that a failure kept from `persist` is released there, and a trace or an event in `eventsWaiting` waits for the next batch, which the end of the batch with the writer sends.

replace:

```kotlin
            process(ConversationEvent.HistoryDeleted)
            deletions++
            scope.launch(start = CoroutineStart.ATOMIC) {
                var deleted = false
                try {
                    deleted = local.deleteAll(::stored)
                } finally {
                    inbox.trySend(Message.HistoryDeletionEnded(deleted, closing, done))
                }
            }
```

with:

```kotlin
            process(ConversationEvent.HistoryDeleted)
            // Every event that waits now, the closed conversation's last lines among them, belongs to a conversation that
            // the deletion takes; a later one belongs to a conversation that a command after the request opened (plan 8A).
            val takesBefore = nextOrder
            deletions++
            scope.launch(start = CoroutineStart.ATOMIC) {
                var deleted = false
                try {
                    deleted = local.deleteAll(::stored)
                } finally {
                    inbox.trySend(Message.HistoryDeletionEnded(deleted, closing, takesBefore, done))
                }
            }
```

replace:

```kotlin
            if (!message.deleted) message.closing?.let { send(Write.Save(it, emptyList())) }
```

with:

```kotlin
            if (message.deleted) dropTaken(message.takesBefore) else message.closing?.let { send(Write.Save(it, emptyList())) }
```

replace:

```kotlin
                is Message.StopIf -> message.done.complete(false)
                else -> Unit
```

with:

```kotlin
                is Message.StopIf -> message.done.complete(false)
                is Message.Turn -> message.done?.complete(Unit)
                is Message.BatchEnded -> inFlight = false
                else -> Unit
```

replace:

```kotlin
            if (message.conversation == recordsOf && index in records.indices) {
                records[index] = message.change(records[index])
                dirty = true
            }
```

with:

```kotlin
            if (message.conversation == recordsOf && index in records.indices) {
                val before = records[index]
                records[index] = message.change(before)
                queue(message.conversation, message.record, RecordEvents.changed(before, records[index]))
                dirty = true
            }
```

replace:

```kotlin
        records += RecordBuilder.started(number, clock.wallMillis(), channel, RecordText.of(request))
        dirty = true
```

with:

```kotlin
        val opened = RecordBuilder.started(number, clock.wallMillis(), channel, RecordText.of(request))
        records += opened
        queue(id, number, RecordEvents.started(opened))
        dirty = true
```

replace:

```kotlin
        if (recordsOf != conversation || index !in records.indices) return
        records[index] = change(records[index])
        dirty = true
```

with:

```kotlin
        if (recordsOf != conversation || index !in records.indices) return
        val before = records[index]
        records[index] = change(before)
        queue(conversation, record, RecordEvents.changed(before, records[index]))
        dirty = true
```

replace:

```kotlin
    private suspend fun changeAndWait(conversation: ConversationId, record: Int, change: (CommandRecord) -> CommandRecord) {
        val done = CompletableDeferred<Unit>()
        inbox.send(Message.Change(conversation, record, change, done))
        done.await()
    }
```

with:

```kotlin
    private suspend fun changeAndWait(conversation: ConversationId, record: Int, change: (CommandRecord) -> CommandRecord) {
        val done = CompletableDeferred<Unit>()
        inbox.send(Message.Change(conversation, record, change, done))
        done.await()
    }

    private suspend fun turnAndWait(conversation: ConversationId, record: Int, event: TranscriptEvent) {
        val done = CompletableDeferred<Unit>()
        inbox.send(Message.Turn(conversation, record, event, done))
        done.await()
    }

    // [events] of record [record] of [conversation], for the writer, in the order in which they came (plan 8A).
    private fun queue(conversation: ConversationId, record: Int, events: List<TranscriptEvent>) {
        val at = clock.wallMillis()
        events.forEach { pendingEvents += PendingEvent(conversation, record, it, at, order = nextOrder++) }
    }

    // A run's event belongs to the open conversation; one that comes after its conversation closed has no place. The run
    // waits, as a trace does, until the writes of this step were tried.
    private fun turn(message: Message.Turn) {
        message.done?.let(unsaved::add)
        if (message.conversation == recordsOf) queue(message.conversation, message.record, listOf(message.event))
    }

    // The batch with the writer ended. A failed append goes again before the newer events, at most MAX_EVENT_TRIES tries.
    // What the writer gave back untried waits for its conversation's next save, which the failed save asked for; a
    // conversation that is no longer open is never saved again, so its untried events are given up, as its record's last
    // changes are.
    private fun batchEnded(message: Message.BatchEnded) {
        inFlight = false
        val again = message.failed.map { it.copy(tries = it.tries + 1) }.filter { it.tries < MAX_EVENT_TRIES }
        val held = message.held.filter { it.conversation == recordsOf }
        awaitingSave += held.map { it.conversation }
        pendingEvents += again + held
        pendingEvents.sortBy { it.order }
    }

    // "Delete history" deleted every conversation that existed when it began; their waiting events go with them (plan 8A).
    private fun dropTaken(before: Long) {
        pendingEvents.removeAll { it.order < before }
        awaitingSave.retainAll(pendingEvents.map { it.conversation }.toSet())
    }
```

replace:

```kotlin
    // The open conversation's snapshot goes to the writer when it changed; the traces that wait for it are released once it
    // is written, or at once when nothing is written. While a switch runs, the conversation that it closes is not saved,
    // and while the settings page's "Delete history" runs, nothing is saved until it ended.
    private fun persist() {
        val waiting = unsaved.toList()
        unsaved.clear()
        val current = state
        val id = current.id
        val holding = switching || deletions > 0
        if (!dirty || holding || id == null || recordsOf != id) {
            if (!holding) dirty = false
            waiting.forEach { it.complete(Unit) }
            return
        }
        dirty = false
        writes.trySend(Write.Save(snapshot(current, open = true), waiting))
    }
```

with:

```kotlin
    // The open conversation's snapshot goes to the writer when it changed, and with it the batch of the transcript's events
    // that wait (plan 8A): one batch at a time, so that a batch that goes again comes before the newer events, and the
    // events of a conversation that waits for its save only with a save of it. The traces and events that wait are released
    // once their save and batch were tried, or at once when nothing is written; while a batch is with the writer, those
    // whose events wait go with the next batch, which its end sends. While a switch runs, the conversation that it closes is
    // not saved, and while the settings page's "Delete history" runs, nothing is saved until it ended; the events wait too.
    private fun persist() {
        val waiting = unsaved.toList()
        unsaved.clear()
        if (switching || deletions > 0) {
            (waiting + eventsWaiting).forEach { it.complete(Unit) }
            eventsWaiting.clear()
            return
        }
        val current = state
        val id = current.id
        val saves = dirty && id != null && recordsOf == id
        dirty = false
        if (saves) awaitingSave.remove(id)
        val (batch, rest) = if (inFlight) emptyList<PendingEvent>() to pendingEvents.toList() else pendingEvents.partition { it.conversation !in awaitingSave }
        pendingEvents.clear()
        pendingEvents += rest
        val waits = waiting + eventsWaiting
        eventsWaiting.clear()
        when {
            batch.isNotEmpty() -> {
                inFlight = true
                writes.trySend(if (saves) Write.Save(snapshot(current, open = true), waits, batch) else Write.Events(batch, waits))
            }
            rest.any { it.conversation !in awaitingSave } -> {
                if (saves) writes.trySend(Write.Save(snapshot(current, open = true), emptyList()))
                eventsWaiting += waits
            }
            saves -> writes.trySend(Write.Save(snapshot(current, open = true), waits))
            else -> waits.forEach { it.complete(Unit) }
        }
    }
```

replace:

```kotlin
            is Write.Save -> try {
                store.save(write.snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report("Saving the conversation", e)
                if (write.snapshot.open) inbox.trySend(Message.SaveFailed)
            } finally {
                write.saved.forEach { it.complete(Unit) }
            }
```

with:

```kotlin
            // The save's events are appended after it, so that their conversation's row exists (plan 8A).
            is Write.Save -> try {
                try {
                    store.save(write.snapshot)
                    failedSaves -= write.snapshot.id
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    report("Saving the conversation", e)
                    failedSaves += write.snapshot.id
                    if (write.snapshot.open) inbox.trySend(Message.SaveFailed)
                }
                if (write.events.isNotEmpty()) inbox.trySend(append(write.events))
            } finally {
                write.saved.forEach { it.complete(Unit) }
            }
```

replace:

```kotlin
        if (effect.keep && recordsOf == effect.id) {
            send(if (before.id == effect.id) Write.Save(snapshot(before, open = false), emptyList()) else Write.CloseStored(effect.id))
        }
```

with:

```kotlin
        if (effect.keep && recordsOf == effect.id) {
            send(if (before.id == effect.id) Write.Save(snapshot(before, open = false), emptyList()) else Write.CloseStored(effect.id))
            // Events that waited for this conversation's save go after the close's own save (plan 8A).
            awaitingSave.remove(effect.id)
        }
```

replace:

```kotlin
                store.get(write.id)?.let { store.save(it.copy(open = false, goal = null, steering = emptyList())) }
```

with:

```kotlin
                store.get(write.id)?.let {
                    store.save(it.copy(open = false, goal = null, steering = emptyList()))
                    failedSaves -= write.id
                }
```

replace:

```kotlin
            is Write.Barrier -> write.done.complete(Unit)
```

with:

```kotlin
            is Write.Barrier -> write.done.complete(Unit)
            is Write.Events -> try {
                inbox.trySend(append(write.events))
            } finally {
                write.stored.forEach { it.complete(Unit) }
            }
```

replace:

```kotlin
                inbox.trySend(Message.Reopened(opened, chosen, write.closing, failed = false))
```

with:

```kotlin
                failedSaves -= write.id
                write.closing?.let { failedSaves -= it.id }
                inbox.trySend(Message.Reopened(opened, chosen, write.closing, failed = false))
```

replace:

```kotlin
    // Returns once the writer has stored every write that the loop queued before this call, so that a search of the store
```

with:

```kotlin
    // The writer appends the events of the conversations whose last save did not fail; the others go back untried, and a
    // failed append is reported by its class, as the batch's one try (plan 8A).
    private suspend fun append(events: List<PendingEvent>): Message.BatchEnded {
        val (held, ready) = events.partition { it.conversation in failedSaves }
        if (ready.isEmpty()) return Message.BatchEnded(failed = emptyList(), held = held)
        return try {
            transcript.append(ready)
            Message.BatchEnded(failed = emptyList(), held = held)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report("Storing the transcript", e)
            Message.BatchEnded(failed = ready, held = held)
        }
    }

    // Returns once the writer has stored every write that the loop queued before this call, so that a search of the store
```

replace:

```kotlin
        override suspend fun checklist(checklist: Checklist) = changeAndWait(conversation, record) { RecordBuilder.checklist(it, checklist) }
```

with:

```kotlin
        override suspend fun checklist(checklist: Checklist) = changeAndWait(conversation, record) { RecordBuilder.checklist(it, checklist) }

        override suspend fun event(event: TurnEvent) = turnAndWait(conversation, record, TranscriptEvent.Run(event))

        override fun lastEvents(events: List<TurnEvent>) {
            events.forEach { inbox.trySend(Message.Turn(conversation, record, TranscriptEvent.Run(it), done = null)) }
        }
```

and replace:

```kotlin
        const val MAX_OUTCOMES = 16
```

with:

```kotlin
        const val MAX_OUTCOMES = 16

        /** How often an append of a batch of the transcript is tried before its events are given up (plan 8A). */
        const val MAX_EVENT_TRIES = 3
```

A closing conversation's last lines, such as its final answer, queue in the step that closes it: the close's own save goes to the writer first (`close`), and the step's `persist` sends the batch after it, also when no conversation is open any more; the writer's `failedSaves` then knows whether that close was stored. The events of a run's end come through `lastEvents` as messages of their own, which the inbox keeps before the round's end, so they never make "stop" or a touch wait.

- [ ] **Step 5: Run the conversation's and the agent's tests**

Run: `scripts\gradle.ps1 :core:agent:test :core:conversation:test`
Expected: PASS, `:core:agent` 390 (+ 0) and `:core:conversation` 332 + 8 (340), with `ConversationEngineTest` 71; every earlier engine test passes unchanged, among them those of the switch, "delete history", the restart and `aFailedSaveStillShowsTheStepAndTheNextStepSavesAgain`, whose reports are still only the failed saves (the events wait for the next save and count no try).

- [ ] **Step 6: Wire the transcript into Kestrel's graph**

Create `app/src/main/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchive.kt`:

```kotlin
package dev.kestrel.app.conversation

import dev.kestrel.conversation.transcript.TranscriptArchive
import dev.kestrel.conversation.transcript.TranscriptDetailsRead
import dev.kestrel.conversation.transcript.TranscriptRow
import dev.kestrel.conversation.transcript.TranscriptSummaryRead
import dev.kestrel.privacy.conversations.PlainTurnEvent
import dev.kestrel.privacy.conversations.StoredTurnDetails
import dev.kestrel.privacy.conversations.TurnEventArchiveStore

/**
 * :core:conversation's transcript on :core:privacy's encrypted table (spec 22.2.3; plan 8A). The summary's JSON and the
 * compressed details travel as the bytes that the transcript's store gives, and the table encrypts them under the key
 * kestrel.conversations; the plain columns stay plain. A summary that fails its check reads as none, and details that fail
 * theirs as unreadable. The table's foreign key deletes an event with its conversation, so the port deletes nothing.
 */
internal class RoomTranscriptArchive(private val table: TurnEventArchiveStore) : TranscriptArchive {
    override suspend fun append(rows: List<TranscriptRow>, detailsLimit: Long): List<Long> =
        table.append(rows.map { PlainTurnEvent(it.id, it.conversation, it.command, it.runId, it.kind, it.atMillis, it.summary, it.details) }, detailsLimit)

    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        table.page(conversation, afterSeq, limit).map { TranscriptSummaryRead(it.id, it.seq, it.command, it.runId, it.kind, it.atMillis, it.summary, it.removed) }

    override suspend fun details(conversation: String, seq: Long): TranscriptDetailsRead =
        when (val read = table.details(conversation, seq)) {
            is StoredTurnDetails.Readable -> TranscriptDetailsRead.Readable(read.details)
            StoredTurnDetails.Removed -> TranscriptDetailsRead.Removed
            StoredTurnDetails.FailedCheck -> TranscriptDetailsRead.Unreadable
            StoredTurnDetails.Gone -> TranscriptDetailsRead.Gone
        }
}
```

In `app/src/main/kotlin/dev/kestrel/app/AppGraph.kt`, add the import `dev.kestrel.conversation.transcript.TranscriptStore`, and replace:

```kotlin
    private val conversationRetention: Retention by lazy { Retention(conversationStore, AndroidConversationClock, reportFailure) }
```

with:

```kotlin
    /**
     * The transcript's events of every conversation (spec 22.2; plan 8A), on :core:privacy's encrypted table under the
     * conversations' key; the engine is its only writer, and plan 8B's screen reads it. Its events go with their
     * conversations, so the retention below and every deletion take them.
     */
    internal val conversationTranscript: TranscriptStore by lazy { TranscriptStore(RoomTranscriptArchive(store.transcript)) }

    private val conversationRetention: Retention by lazy { Retention(conversationStore, AndroidConversationClock, reportFailure) }
```

and replace:

```kotlin
            scope = scope,
            store = conversationStore,
            goals = goalRunner,
```

with:

```kotlin
            scope = scope,
            store = conversationStore,
            transcript = conversationTranscript,
            goals = goalRunner,
```

- [ ] **Step 7: Write the device tests of the adapter and the graph**

Create `app/src/androidTest/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchiveTest.kt`:

```kotlin
package dev.kestrel.app.conversation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.store.ArchiveChange
import dev.kestrel.conversation.store.ArchiveHeader
import dev.kestrel.conversation.store.ArchiveRow
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.PendingEvent
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptStore
import dev.kestrel.privacy.conversations.ConversationArchiveStore
import dev.kestrel.privacy.conversations.TurnEventArchiveStore
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.db.KestrelDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The transcript's port on the real encrypted table and the device's Keystore (spec 22.2.3; plan 8A), beside the
 * conversations' archive on the same database. It uses a database in memory and a test key, never Kestrel's own, and
 * made-up texts only.
 */
@RunWith(AndroidJUnit4::class)
class RoomTranscriptArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kestrel.test.conversations.${System.nanoTime()}"
    private val database = Room.inMemoryDatabaseBuilder(context, KestrelDatabase::class.java).build()
    private val conversations = ConversationArchiveStore(database.conversationDao(), KeystoreErasableKey.of(alias))
    private val archive = RoomRecordArchive(conversations) { conversations.deleteAll() }
    private val transcript = TranscriptStore(
        RoomTranscriptArchive(TurnEventArchiveStore(database.turnEventDao(), KeystoreErasableKey.of(alias), database.conversationDao()::isEmpty)),
    )
    private val id = ConversationId("0123456789abcdef0123456789abcdef")

    @After
    fun cleanUp() {
        database.close()
        KeystoreErasableKey.of(alias).erase()
    }

    @Test
    fun anEventTravelsEncryptedThroughTheTableAndGoesWithItsConversation() = runBlocking {
        archive.write(ArchiveChange(rows = listOf(ArchiveRow(ArchiveHeader(id.value, 10, 20, open = false, commands = 1), "{}".encodeToByteArray()))))
        val line = TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, "Пошаљи Мили поруку 🙂", InputChannel.VOICE)

        assertEquals(listOf(1L), transcript.append(listOf(PendingEvent(id, 1, line, atWall = 30))))

        val summary = transcript.page(id).single()
        assertEquals(EventKind.OWNER_LINE, summary.kind)
        assertEquals("Пошаљи Мили поруку 🙂", summary.summary!!.text)
        assertEquals(line, (transcript.details(id, 1) as EventDetails.Readable).event)
        assertFalse(database.turnEventDao().page(id.value, 0, 10).single().summary.decodeToString(throwOnInvalidSequence = false).contains("Мили"))

        archive.write(ArchiveChange(deleted = setOf(id.value)))

        assertTrue(transcript.page(id).isEmpty())
        assertEquals(EventDetails.Gone, transcript.details(id, 1))
    }
}
```

In `app/src/androidTest/kotlin/dev/kestrel/app/AppGraphTest.kt`, add the imports `dev.kestrel.conversation.model.ConversationId` and `org.junit.Assert.assertTrue`, and replace:

```kotlin
    @Test
    fun theGraphsConversationStoreReadsKestrelsDatabaseAtItsCurrentVersion() = runBlocking {
```

with:

```kotlin
    // Plan 8A: the install of this build migrated Kestrel's own database to version 5, whose transcript's table the graph's
    // store reads through the encrypted store; nothing of an event is printed, and no conversation of the owner's is read.
    @Test
    fun theGraphsTranscriptReadsKestrelsTableOfTurnEvents() = runBlocking {
        assertTrue(graph.conversationTranscript.page(ConversationId.random(), limit = 1).isEmpty())
    }

    @Test
    fun theGraphsConversationStoreReadsKestrelsDatabaseAtItsCurrentVersion() = runBlocking {
```

Run: `scripts\gradle.ps1 :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:lintDebug`
Expected: PASS, `:app` JVM A₀ (960) unchanged; the device tests compile; lint reports nothing in the changed files.

- [ ] **Step 8: Commit the code**

```powershell
git add core/agent/src/main/kotlin/dev/kestrel/agent/goal/GoalPort.kt core/agent/src/testFixtures/kotlin/dev/kestrel/agent/testing/Fakes.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/RunningGoal.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/engine/ConversationEngine.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/engine/ConversationEngineTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/GoalRunnerTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/ScreenTakingGoalTest.kt app/src/main/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchive.kt app/src/main/kotlin/dev/kestrel/app/AppGraph.kt app/src/androidTest/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchiveTest.kt app/src/androidTest/kotlin/dev/kestrel/app/AppGraphTest.kt
git commit -m "feat(conversation): the conversation stores its records' lines and its goal's run events in the transcript, in the engine's order and only after a save of their conversation succeeded, and the graph gives it the encrypted table; :core:conversation +8 (plan 8A)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
scripts\gradle.ps1 --stop
```

- [ ] **Step 9: Before the install, keep older builds off kestrel-api37, and write version 5 into the documents**

From Step 10 on, Kestrel's database on kestrel-api37 is at version 5, which no build without this plan's Task 3 can open. Check the plan of work in `.superpowers\sdd\progress.md` and the agents that run in the `main` worktree (`H:\Code\kestrel`) and in other worktrees (plan 8G's), which share kestrel-api37: from now on, nothing may install a build without Task 3 there, through `scripts\install.ps1`, an `:app` connected test or `scripts\eval.ps1`. If such work is planned, run it first, or put Step 10 off until it is done; plan 8G's builds must contain this plan's Task 3 from then on (rebase or merge it first).

In `AGENTS.md`, replace:

```markdown
- From plan 6D's Task 1 of sub-project 6 on, Kestrel's database on kestrel-api37 (`kestrel.db`) is at version 4 (plan 7C's Task 8 moved it to version 3). Install there only builds that contain plan 6D's Task 1, from any worktree: an older build cannot open the database, and the only way back, a destructive fallback, would delete the owner's profile and settings. The same holds for the A71 from the first plan that installs a build with plan 6D's Task 1 there; such a build migrates the A71's database from the version that its last build left, version 2 before plan 7C, to version 4.
```

with:

```markdown
- From plan 8A's Task 5 of sub-project 8 on, Kestrel's database on kestrel-api37 (`kestrel.db`) is at version 5 (plan 7C's Task 8 moved it to version 3, and plan 6D's Task 1 to version 4). Install there only builds that contain plan 8A's Task 3, from any worktree: an older build cannot open the database, and the only way back, a destructive fallback, would delete the owner's profile and settings. The same holds for the A71 from the first plan that installs a build with plan 8A's Task 3 there; such a build migrates the A71's database from the version that its last build left, version 2 before plan 7C, to version 5. Plan 8C extends this rule to version 6.
```

In `docs/superpowers/specs/2026-11-24-conversations-design.md`, replace:

```text
// (version 4, plan 6D of sub-project 6: AutoMigration(from = 3, to = 4) adds the column open of log_entries)
```

with:

```text
// (version 4, plan 6D of sub-project 6: AutoMigration(from = 3, to = 4) adds the column open of log_entries)
// (version 5, plan 8A of sub-project 8: AutoMigration(from = 4, to = 5) adds the table turn_events, whose foreign key
//  deletes a conversation's events with it)
```

and replace:

```text
**Versions 3 and 4 are final.** Version 3 has been on kestrel-api37 with the owner's data since plan 7C's Task 8, and version 4, which adds the plain column `open` of `log_entries` for the network log's entries from the start of each request (plan 6D of sub-project 6), since plan 6D's Task 1. A phone that holds a version could not open it with any other schema of that version. So any change of the tables needs version 5 and its migration:
```

with:

```text
**Versions 3, 4 and 5 are final.** Version 3 has been on kestrel-api37 with the owner's data since plan 7C's Task 8, version 4, which adds the plain column `open` of `log_entries` for the network log's entries from the start of each request (plan 6D of sub-project 6), since plan 6D's Task 1, and version 5, which adds the transcript's table `turn_events` (plan 8A of sub-project 8), since plan 8A's Task 5. A phone that holds a version could not open it with any other schema of that version. So any change of the tables needs a new version and its migration (version 6 is plan 8C's):
```

and replace:

```text
A later version 5 may replace the index on `last_millis`
```

with:

```text
A later version may replace the index on `last_millis`
```

Write the rule into `.superpowers\sdd\progress.md`, under "## Plan 8A", with a note to the controller: put the same bullet into `main`'s AGENTS.md when this plan is merged, or at once if work on `main` still uses kestrel-api37. Then commit:

```powershell
git add AGENTS.md docs/superpowers/specs/2026-11-24-conversations-design.md
git commit -m "docs: kestrel-api37's database is at version 5 from plan 8A's Task 5 on, so that only builds with its Task 3 may be installed there; design 9.2 (plan 8A)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

- [ ] **Step 10: Install this build on kestrel-api37, which migrates Kestrel's own database (the controller's step)**

The controller holds the emulator's lock. The install keeps Kestrel's data (`adb install -r`), so the owner's database goes from version 4 to 5 in Kestrel's first start; the answer of `provider-standin` after the install reads the provider setting and its credential from the migrated database, so it shows that the migration kept them and that the data key still opens them. The state's `dirty=0` needs a worktree without uncommitted files: before this step, the controller asks plan 8G's agents to commit their finished work and to hold every other edit in this worktree until the step has ended, and checks `git status --short`; if it lists any file, the step waits. No build of 8G's has been installed since Task 3, Step 3, and from the end of this step 8G may install again, with builds that contain this plan's Task 3.

Run: `. scripts\lib\Kestrel.ps1; . scripts\lib\Session.ps1; . scripts\lib\DeviceGuard.ps1; Use-KestrelToolchain; Assert-TestDevice -Serial emulator-5554; $adb = Get-Adb; if (-not (Test-KestrelAvdAnswer @(& $adb -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; $before = Get-OwnerDataState -Serial emulator-5554; Format-OwnerDataState $before 'emulator-5554'; if (-not $before.Profiles -or $before.Profiles.Profile -ne 'copilot' -or $before.Profiles.Credential -ne 'present') { Write-Error "kestrel-api37 does not show the owner's Copilot profile with its credential: stop and ask the controller" -ErrorAction Stop }; & $adb -s emulator-5554 logcat -c; scripts\install.ps1 -Serial emulator-5554; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop; pwsh -NoProfile -File scripts\hook.ps1 -Serial emulator-5554 -Command state; Start-Sleep -Seconds 5; $changes = @(Compare-OwnerData -Serial emulator-5554 -Before $before -During 'plan 8A, Task 5'); if ($changes.Count) { $changes } else { "owner data: as before ($(Format-OwnerDataState $before 'emulator-5554'))" }; $log = & $adb -s emulator-5554 logcat -d; "database errors: $(@($log | Select-String 'A migration from \d+ to \d+|Migration didn.t properly handle|IllegalStateException: Room|SQLiteException|FOREIGN KEY constraint').Count)"; $crashes = @($log | Select-String 'FATAL EXCEPTION' -Context 0,1 | Where-Object { "$($_.Context.PostContext)" -match 'Process: dev\.kestrel,' }); "kestrel crashes: $($crashes.Count)"; $crashes | ForEach-Object { $_.Line; $_.Context.PostContext }`
Expected: one line of `Format-OwnerDataState` with the default profile `copilot` and its credential `present`; a `Success` line of `adb install` and `exit: 0`; `commit=<HEAD>` and `dirty=0` in the state; `owner data: as before (…)`; `database errors: 0` (no missing migration, no failed validation of the migrated schema, no foreign key that failed, and no other error of Room or SQLite); `kestrel crashes: 0`, which counts only a `FATAL EXCEPTION` whose next line is `Process: dev.kestrel,`, and prints those two lines of each, which hold no words of the owner's. Otherwise stop: the owner's profile on kestrel-api37 may need his hands, and no build without Task 3 may be installed to undo the change (Step 9). Note in `.superpowers\sdd\progress.md`, under "## Plan 8A": `kestrel.db on kestrel-api37 migrated 4->5 at <commit>`, with the answers of this step.

- [ ] **Step 11: Run the adapter's and the graph's device tests on kestrel-api37**

The controller holds the emulator's lock. `AppGraphTest` reads Kestrel's own database at its new version through the graph, with the real Keystore, which is the migration's check with the owner's data (main spec 18.8); it reads no conversation of the owner's.

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.AppGraphTest,dev.kestrel.app.conversation.RoomTranscriptArchiveTest,dev.kestrel.app.conversation.RoomRecordArchiveTest'; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: BUILD SUCCESSFUL and `exit: 0`; 16 tests (`AppGraphTest` 8, `RoomTranscriptArchiveTest` 1, `RoomRecordArchiveTest` 7), none failed, with the skips that `AppGraphTest`'s own `assumeTrue` makes as before; the script reports no change of Kestrel's install, of the Google accounts or of Kestrel's profiles.

---

### Task 6: The run emits its events

**Files:**
- Create: `core/agent/src/main/kotlin/dev/kestrel/agent/loop/RunEvents.kt`
- Modify: `core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/Conversation.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/Agent.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/memory/RoutineReplayer.kt`, `core/agent/src/testFixtures/kotlin/dev/kestrel/agent/testing/ScriptedModel.kt`
- Test: `core/agent/src/test/kotlin/dev/kestrel/agent/TurnEventsTest.kt` (new), `core/agent/src/test/kotlin/dev/kestrel/agent/memory/RoutineReplayTest.kt`, `core/agent/src/test/kotlin/dev/kestrel/agent/loop/ConversationTest.kt`, `core/conversation/src/test/kotlin/dev/kestrel/conversation/engine/ConversationEngineTest.kt`

**Interfaces:**
- Consumes: Task 2's events and `ModelOutput`; Task 5's `GoalPort.event` and `GoalPort.lastEvents`, `FakeGoal.events` and `eventFailure`, and the engine that stores them.
- Produces: `internal class RunEvents` (`started`, `input`, `requestSent`, `requestFailed`, `responseReceived`, `calling`, `decided`, `resultSent`, `otherResult`, `messageSent`, `handedToAgent`, `ended`, `RunEvents.routineCall(step)`), `internal fun Done.status(): CallStatus`; `Conversation.shrunkSteps` and `Conversation.leftOutSteps`, which each `RequestSent` names; `TaskRun.events` and `TaskRun.recordEnd(report)`, which `Agent` calls on every path before it logs the end; `TaskRun.handOver(handOver, tool, category = null)`; the scripted model's key `raw` beside `invalid`, the raw text of a call that the adapter could not use.

Counts: `:core:agent` + 15 (405 after Task 5's 390: `TurnEventsTest` 12, `RoutineReplayTest` 10 + 2, `ConversationTest` 19 + 1); `:core:conversation` + 2 (342 after Task 5's 340: `ConversationEngineTest` 71 + 2).

Where the run emits what (spec 22.2.2), in `TaskRun`: a routine's `RunStarted` when the matcher found it, its steps' decisions and results as they run, and its `RunEnded` with `handedToAgent` when its replay failed; the agent's `RunStarted` and `RunInput` when the run's `Conversation` is built; `MessageSent` for each steering message (`steer`), the screen after a pause (`resumed`) and a re-prompt; `RequestSent` before each model call, also each try of `callModel`'s loop, with the steps that its request carried shrunk and the number that it left out, and `RequestFailed` for a provider's error or a reply that could not be read; `ResponseReceived` in `account`, with `ModelOutput`'s fields, which the activity log's reply entry uses too; `CallDecided` in `decide`, `confirm` and `handOver`; `ResultSent` for the step's call, and for each other call of the reply; and `RunEnded` in `Agent.end`, through `recordEnd`, on every path: a finish, a failure, a cancellation and an error. The closing events (the open call's result, the open request's failure and `RunEnded`) go through `GoalPort.lastEvents`, without waiting for the store.

- [ ] **Step 1: Write the failing tests**

In `core/agent/src/testFixtures/kotlin/dev/kestrel/agent/testing/ScriptedModel.kt`, replace:

```kotlin
 * - `{"invalid": "UNKNOWN_TOOL"}`: a call that the adapter could not use (an `InvalidKind`);
```

with:

```kotlin
 * - `{"invalid": "UNKNOWN_TOOL"}`: a call that the adapter could not use (an `InvalidKind`), with `"raw": "…"` as its raw text
 *   when a test needs one (plan 8A), else `scripted`;
```

replace:

```kotlin
        val invalid = reply["invalid"]?.jsonPrimitive?.contentOrNull?.let { InvalidToolCall(InvalidKind.valueOf(it), "scripted") }
```

with:

```kotlin
        val invalid = reply["invalid"]?.jsonPrimitive?.contentOrNull?.let { InvalidToolCall(InvalidKind.valueOf(it), reply["raw"]?.jsonPrimitive?.contentOrNull ?: "scripted") }
```

and replace:

```kotlin
        private val KEYS = setOf("tool", "target", "arguments", "calls", "text", "invalid", "stop", "error", "status", "toolChoice", "credits", "requires", "refuses")
```

with:

```kotlin
        private val KEYS = setOf("tool", "target", "arguments", "calls", "text", "invalid", "raw", "stop", "error", "status", "toolChoice", "credits", "requires", "refuses")
```

Create `core/agent/src/test/kotlin/dev/kestrel/agent/TurnEventsTest.kt`:

```kotlin
package dev.kestrel.agent

import dev.kestrel.agent.goal.ResumeCause
import dev.kestrel.agent.goal.ResumeNote
import dev.kestrel.agent.goal.Steer
import dev.kestrel.agent.goal.SteerChannel
import dev.kestrel.agent.loop.Redacted
import dev.kestrel.agent.loop.ToolCalls
import dev.kestrel.agent.port.ConfirmEnd
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The run's events for the transcript, as the goal around it gets them (spec 22.2.2 and 22.9.4; plan 8A). */
class TurnEventsTest {
    private val home = Screens.chat("Ana Petrović", "Hi")
    private val say = call("say", null, null, null, "text" to "On it.")
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")
    private val send = call("tap", "Send", null, null, "reason" to "send it", "category" to "sending")

    private inline fun <reified T : TurnEvent> Harness.events(): List<T> = goal.events.filterIsInstance<T>()

    @Test
    fun aRunEmitsItsStartInputRequestsResponsesAndResultsInOrderUnderOneRunId() = runTest {
        val harness = Harness(home, listOf(say, fail))

        val report = harness.run("Tell Ana I'm late")

        val events = harness.goal.events
        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertEquals(
            listOf("RunStarted", "RunInput", "RequestSent", "ResponseReceived", "ResultSent", "RequestSent", "ResponseReceived", "ResultSent", "RunEnded"),
            events.map { it::class.simpleName },
        )
        assertEquals(1, events.map { it.run }.distinct().size)
        assertTrue(Regex("[0-9a-f]{32}").matches(events.first().run))
        val started = events.first() as TurnEvent.RunStarted
        assertEquals(RunKind.AGENT to RunCause.COMMAND, started.kind to started.cause)
        assertEquals(listOf(1 to 1, 2 to 2), harness.events<TurnEvent.RequestSent>().map { it.request to it.step })
        val results = harness.events<TurnEvent.ResultSent>()
        assertEquals(listOf("call-1-1" to 1, "call-2-1" to 2), results.map { it.call to it.request })
        assertEquals(listOf(CallStatus.DONE, CallStatus.DONE), results.map { it.status })
        assertTrue(results.first().line!!.startsWith("Result (step 1):"))
        // `fail` ended the task inside its step, so the run's end closed its call.
        assertNull(results.last().line)
        val ended = events.last() as TurnEvent.RunEnded
        assertEquals(EndReason.FAILED_BY_MODEL, ended.end)
        assertEquals(listOf(2, 2), listOf(ended.requests, ended.steps))
    }

    // Spec 22.9.4: everything after the system prompt of the run's first request is rebuilt from its RunInput alone.
    @Test
    fun theFirstRequestIsRebuiltFromTheRunInputAlone() = runTest {
        val harness = Harness(home, listOf(fail))
        harness.settings = harness.settings.copy(safety = SafetySettings(testMode = true))
        val records = Redacted.kestrel("${TaskRequest.CONVERSATION_HEADER}\nThe owner said: \"Read my SMS\"")

        harness.run(TaskRequest(Harness.ID, "Tell Ana I'm late", conversation = records))

        val input = harness.events<TurnEvent.RunInput>().single()
        val first = harness.model.requests.first()
        assertEquals(listOf(InputPartKind.TEST_MODE, InputPartKind.RECORDS, InputPartKind.TASK, InputPartKind.FIRST_OBSERVATION), input.parts.map { it.kind })
        assertEquals(first.context, input.context)
        assertEquals(first.messages, input.messages)
    }

    // Spec 22.9.4: a resumed run starts as a resume, and its first request is rebuilt from its own input.
    @Test
    fun aResumedRunStartsAsAResumeAndItsFirstRequestIsRebuiltFromItsInput() = runTest {
        val harness = Harness(home, listOf(fail))

        harness.run(TaskRequest(Harness.ID, "Tell Ana I'm late", resume = ResumeNote(ResumeCause.RESTART, done = listOf("opened Viber"))))

        val started = harness.events<TurnEvent.RunStarted>().single()
        val input = harness.events<TurnEvent.RunInput>().single()
        assertEquals(RunCause.RESUME_RESTART, started.cause)
        assertTrue(input.parts.single { it.kind == InputPartKind.TASK }.text.startsWith(OwnerLines.goal("Tell Ana I'm late")))
        assertEquals(harness.model.requests.first().context, input.context)
        assertEquals(harness.model.requests.first().messages, input.messages)
    }

    // Spec 22.2.2: a reply with two calls is one response, whose usage counts once; its second call is not run. The
    // responses' credits are the task's, the run's and the activity log's replies' alike.
    @Test
    fun aReplyWithTwoCallsCountsItsUsageOnceAndItsSecondCallIsNotRun() = runTest {
        val twice = buildJsonObject {
            put("calls", JsonArray(listOf(say, call("say", null, null, null, "text" to "Again."))))
            put("credits", 0.5)
        }
        val harness = Harness(home, listOf(twice, fail))

        val report = harness.run("Tell Ana I'm late")

        val responses = harness.events<TurnEvent.ResponseReceived>()
        assertEquals(listOf(2, 1), responses.map { it.calls.size })
        assertEquals(listOf(0.5, ScriptedModel.DEFAULT_CREDITS), responses.map { it.credits })
        val results = harness.events<TurnEvent.ResultSent>()
        assertEquals(listOf(CallStatus.DONE, CallStatus.NOT_RUN, CallStatus.DONE), results.map { it.status })
        assertEquals(listOf(1, 1, 2), results.map { it.request })
        assertEquals(ToolCalls.NOT_RUN, results[1].line)
        val logged = harness.log.entries.filter { it.first == TaskLog.Kind.REPLY }.sumOf { Regex("credits=([0-9.]+)").find(it.second)!!.groupValues[1].toDouble() }
        assertEquals(report.credits, responses.sumOf { it.credits }, 1e-9)
        assertEquals(logged, responses.sumOf { it.credits }, 1e-9)
        assertEquals(report.credits, (harness.goal.events.last() as TurnEvent.RunEnded).credits, 1e-9)
    }

    // Spec 22.2.1 and 22.2.2: a reply without a usable call is a response of its own, which counts once, and Kestrel's
    // re-prompt is a message of the run.
    @Test
    fun aReplyWithoutAUsableCallCountsOnceAndKestrelsRepromptIsAMessage() = runTest {
        val harness = Harness(home, listOf(buildJsonObject { put("text", "Let me look.") }, fail))

        harness.run("Tell Ana I'm late")

        val responses = harness.events<TurnEvent.ResponseReceived>()
        assertEquals("Let me look.", responses.first().text)
        assertTrue(responses.first().calls.isEmpty())
        assertEquals(2, responses.size)
        val reprompt = harness.events<TurnEvent.MessageSent>().single()
        assertEquals(MessageKind.REPROMPT to 1, reprompt.kind to reprompt.afterStep)
        assertTrue(reprompt.text.endsWith(ToolCalls.REPROMPT))
        val events = harness.goal.events
        assertTrue(events.indexOf(reprompt) < events.indexOfLast { it is TurnEvent.RequestSent })
    }

    @Test
    fun anInvalidCallIsAnInvalidResultOfItsResponse() = runTest {
        val harness = Harness(home, listOf(call("tap", null, null, null, "target" to 99, "reason" to "open it", "category" to "reading"), fail))

        harness.run("Tell Ana I'm late")

        val invalid = harness.events<TurnEvent.ResultSent>().first()
        assertEquals(CallStatus.INVALID, invalid.status)
        assertEquals("tap" to 1, invalid.tool to invalid.request)
        assertNull(invalid.body)
    }

    // Spec 22.2.2: a request without a response failed, by its error's kind; the next request has its own number.
    @Test
    fun aRequestThatGetsNoResponseFailsAndTheNextRequestHasItsOwnNumber() = runTest {
        val refused = buildJsonObject { put("error", "BadRequest"); put("toolChoice", true) }
        val malformed = buildJsonObject { put("error", "Malformed") }
        val harness = Harness(home, listOf(refused, say, malformed, fail))

        harness.run("Tell Ana I'm late")

        assertEquals(listOf(1 to RequestFailure.BAD_REQUEST, 3 to RequestFailure.MALFORMED), harness.events<TurnEvent.RequestFailed>().map { it.request to it.failure })
        assertEquals(listOf(1, 2, 3, 4), harness.events<TurnEvent.RequestSent>().map { it.request })
        assertEquals(listOf(2, 4), harness.events<TurnEvent.ResponseReceived>().map { it.request })
    }

    // Spec 22.2.1: a step that a touch or "stop" cancelled shows as cancelled, and its run ends.
    @Test
    fun aCancelledStepIsClosedAsCancelledAndItsRunEnds() = runTest {
        val harness = Harness(home, listOf(send))
        harness.owner.onConfirm = { throw TaskCancellation(EndReason.CANCELLED) }

        assertTrue(runCatching { harness.run("Send Ana a message") }.exceptionOrNull() is TaskCancellation)

        val closed = harness.events<TurnEvent.ResultSent>().single()
        assertEquals(CallStatus.CANCELLED, closed.status)
        assertNull(closed.line)
        assertTrue(harness.events<TurnEvent.CallDecided>().isEmpty())
        assertEquals(EndReason.CANCELLED, (harness.goal.events.last() as TurnEvent.RunEnded).end)
    }

    // Spec 22.2.1: the safety check's decision on a call that it did not let run at once, with the owner's answer.
    @Test
    fun aConfirmationIsADecisionOnItsCallWithTheOwnersAnswer() = runTest {
        val harness = Harness(home, listOf(send, fail))
        harness.owner.confirms += ConfirmEnd.YES
        harness.screen.onTap("Send", Screens.chat("Ana Petrović", "Hi", "On my way"))

        harness.run("Send Ana a message")

        val decided = harness.events<TurnEvent.CallDecided>().single()
        assertEquals(listOf("call-1-1", "1", "sending"), listOf(decided.call, "${decided.request}", decided.category))
        assertEquals(DecisionKind.CONFIRM to DecisionAnswer.YES, decided.decision to decided.answer)
        assertEquals(harness.owner.confirmations.single().question, decided.text)
        val result = harness.events<TurnEvent.ResultSent>().first()
        assertEquals(CallStatus.DONE, result.status)
        assertTrue(harness.goal.events.indexOf(decided) < harness.goal.events.indexOf(result))
    }

    // Spec 11.2: the owner's steering reaches the model as a message after the step before it.
    @Test
    fun steeringIsAMessageOfTheRunAfterItsStep() = runTest {
        val harness = Harness(home, listOf(say, fail))
        harness.goal.onTake = { if (harness.model.requests.size == 1) harness.goal.steering += Steer("Also tell Mila.", SteerChannel.TYPED) }

        harness.run("Tell Ana I'm late")

        val steering = harness.events<TurnEvent.MessageSent>().single()
        assertEquals(MessageKind.STEERING to 1, steering.kind to steering.afterStep)
        assertTrue(steering.text.contains("Also tell Mila."))
        assertTrue(harness.requestText(1).contains(steering.text))
    }

    // Spec 22.2.2: the model's fields are redacted before an event leaves the run, an escaped value as the model meant it;
    // the provider's history keeps the model's message as it came.
    @Test
    fun theModelsFieldsAreRedactedBeforeTheyLeaveTheRunAndTheHistoryKeepsThem() = runTest {
        val card = "4111 1111 1111 1111"
        val reply = buildJsonObject {
            put("text", "Paying with $card.")
            put("tool", "say")
            put("arguments", buildJsonObject { put("text", "The card is $card.") })
        }
        val unusable = buildJsonObject {
            put("invalid", "BAD_JSON")
            put("raw", "{\"text\":\"\\u0034\\u0031\\u0031\\u0031 1111 1111 1111\"}")
        }
        val harness = Harness(home, listOf(reply, unusable, fail))

        harness.run("Tell Ana I'm late")

        val responses = harness.events<TurnEvent.ResponseReceived>()
        val kept = responses.take(2).joinToString(" ") { "${it.text} ${it.calls.map { call -> call.arguments }} ${it.unusable?.text}" }
        assertFalse(kept, kept.contains("4111"))
        assertTrue(responses[0].hidden && responses[1].hidden)
        val history = harness.model.requests[1].messages.filterIsInstance<ChatMessage.Assistant>().single()
        assertTrue(history.toolCalls.single().arguments.toString().contains(card))
    }

    // Plan 8A: a failure of the conversation's store is logged by its class and never ends the task, as a trace's is.
    @Test
    fun aStoreThatFailsNeverEndsTheTask() = runTest {
        val harness = Harness(home, listOf(say, fail))
        harness.goal.eventFailure = IllegalStateException("the disk is full")

        val report = harness.run("Tell Ana I'm late")

        assertEquals(EndReason.FAILED_BY_MODEL, report.end)
        assertTrue(harness.goal.events.isEmpty())
        assertTrue(harness.log.entries.any { it.first == TaskLog.Kind.ERROR && it.second == "goal: java.lang.IllegalStateException" })
    }
}
```

In `core/agent/src/test/kotlin/dev/kestrel/agent/memory/RoutineReplayTest.kt`, add the imports `dev.kestrel.agent.transcript.DecisionKind`, `dev.kestrel.agent.transcript.InputPartKind`, `dev.kestrel.agent.transcript.RunCause`, `dev.kestrel.agent.transcript.RunKind` and `dev.kestrel.agent.transcript.TurnEvent`, and replace:

```kotlin
    @Test
    fun aRoutineRecordedWithAnaReplaysForJohnWithoutTheModel() = runTest {
```

with:

```kotlin
    // Spec 22.2.2: a routine whose replay fails hands over to the agent's own run, which starts as the routine's failure,
    // with its own input, from which its first request is rebuilt; each run numbers its own steps.
    @Test
    fun aRoutineThatFailsHandsOverToTheAgentsOwnRunWithItsOwnInput() = runTest {
        val harness = Harness(chats, listOf(call("fail", null, null, null, "reason" to "The agent took over."))).apply {
            memory.routines += routine
            // John's chat does not open, so the routine's first step does not bring its recorded screen.
            screen.onTap("John Smith", chats)
        }

        harness.run("Send John a fixtures message that I'm on my way", knownNames = setOf("Ana Petrović", "John Smith"))

        val events = harness.goal.events
        val starts = events.filterIsInstance<TurnEvent.RunStarted>()
        assertEquals(listOf(RunKind.ROUTINE to RunCause.COMMAND, RunKind.AGENT to RunCause.ROUTINE_FAILED), starts.map { it.kind to it.cause })
        assertEquals("Fixtures late", starts[0].routine)
        val routineRun = events.filter { it.run == starts[0].run }
        assertEquals(listOf("routine-1"), routineRun.filterIsInstance<TurnEvent.ResultSent>().map { it.call })
        assertTrue(routineRun.none { it is TurnEvent.RunInput || it is TurnEvent.RequestSent })
        assertTrue((routineRun.last() as TurnEvent.RunEnded).handedToAgent)
        val input = events.filterIsInstance<TurnEvent.RunInput>().single()
        assertEquals(starts[1].run, input.run)
        assertTrue(input.parts.single { it.kind == InputPartKind.TASK }.text.contains("Routine \"Fixtures late\" failed at step 1 of 3"))
        assertEquals(harness.model.requests.first().context, input.context)
        assertEquals(harness.model.requests.first().messages, input.messages)
        assertEquals(1, events.filterIsInstance<TurnEvent.RequestSent>().single().step)
    }

    // Spec 22.2.2: a routine that replays whole is one run, with no input and no request; its send's question is a
    // decision on its own step.
    @Test
    fun aRoutineThatReplaysWholeIsOneRunWithoutInputOrRequest() = runTest {
        val harness = harness()

        harness.run("Send John a fixtures message that I'm on my way", knownNames = setOf("Ana Petrović", "John Smith"))

        val events = harness.goal.events
        assertEquals(RunKind.ROUTINE, (events.first() as TurnEvent.RunStarted).kind)
        assertEquals(listOf("routine-1", "routine-2", "routine-3"), events.filterIsInstance<TurnEvent.ResultSent>().map { it.call })
        assertTrue(events.none { it is TurnEvent.RunInput || it is TurnEvent.RequestSent })
        val confirmed = events.filterIsInstance<TurnEvent.CallDecided>().single { it.decision == DecisionKind.CONFIRM }
        assertEquals("routine-3" to null, confirmed.call to confirmed.request)
        assertEquals(EndReason.FINISHED, (events.last() as TurnEvent.RunEnded).end)
        assertEquals(1, events.map { it.run }.distinct().size)
    }

    @Test
    fun aRoutineRecordedWithAnaReplaysForJohnWithoutTheModel() = runTest {
```

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/engine/ConversationEngineTest.kt`, add the imports `dev.kestrel.agent.transcript.RunCause` and `dev.kestrel.agent.transcript.TurnEvent`, and replace:

```kotlin
    // Spec 22.2.2: the transcript outlives the process, and the next process goes on with the conversation's sequence.
```

with:

```kotlin
    // Spec 22.2.2: a goal's run events are stored between its record's lines, in the order in which they happened: the
    // request, the run's start and input, Kestrel's words between the response and the result of the step that said them,
    // and the final answer after the run's end.
    @Test
    fun aGoalsRunEventsAreStoredBetweenItsRecordsLinesInTheirOrder() = scope.runTest {
        val engine = engine(environment(say("On it."), listSms, finish(1)))
        engine.restore()

        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val events = transcript.page(engine.view.value.id!!)
        val kinds = events.map { it.kind }
        assertEquals(listOf(EventKind.OWNER_LINE, EventKind.RUN_STARTED, EventKind.RUN_INPUT, EventKind.REQUEST_SENT, EventKind.RESPONSE_RECEIVED), kinds.take(5))
        assertEquals(listOf(EventKind.KESTREL_LINE, EventKind.RESULT_SENT), kinds.subList(5, 7))
        assertEquals(listOf(EventKind.RUN_ENDED, EventKind.KESTREL_LINE), kinds.takeLast(2))
        assertEquals((1L..events.size).toList(), events.map { it.seq })
        assertEquals(1, events.mapNotNull { it.runId }.distinct().size)
    }

    // Spec 22.9.4: a run that the end of Kestrel's process cut keeps its events and has no end; the resumed run starts as a
    // resume after the restart, with its own input, from which its first request is rebuilt.
    @Test
    fun aRunThatTheProcessCutKeepsItsEventsAndTheResumedRunHasItsOwnInput() = scope.runTest {
        val held = CompletableDeferred<Unit>()
        val first = environment(say("On it."), listSms)
        first.beforeCall = { call -> if (call == 2) held.await() }
        val cut = engine(first)
        cut.restore()
        cut.submit(typed("Read my latest SMS"))
        runCurrent()
        val id = cut.view.value.id!!
        val before = transcript.page(id).map { it.kind }

        val next = environment(fail)
        val restarted = engine(next, ArchivedConversationStore(archive, backgroundScope) {})
        assertEquals(RestoreResult.GOAL_HELD, restarted.restore())
        runCurrent()
        restarted.submit(input(InputChannel.VOICE, InputIntent.Answer(ChannelAnswer.Yes)))
        runCurrent()

        val events = transcript.page(id)
        assertEquals(before, events.take(before.size).map { it.kind })
        assertFalse(EventKind.RUN_ENDED in before)
        assertEquals(listOf(RunCause.COMMAND, RunCause.RESUME_RESTART), events.filter { it.kind == EventKind.RUN_STARTED }.map { it.summary!!.cause })
        val input = events.last { it.kind == EventKind.RUN_INPUT }
        val runInput = ((transcript.details(id, input.seq) as EventDetails.Readable).event as TranscriptEvent.Run).event as TurnEvent.RunInput
        assertEquals(next.model.requests.first().context, runInput.context)
        assertEquals(next.model.requests.first().messages, runInput.messages)
        assertEquals((1L..events.size).toList(), events.map { it.seq })
    }

    // Spec 22.2.2: the transcript outlives the process, and the next process goes on with the conversation's sequence.
```

In `core/agent/src/test/kotlin/dev/kestrel/agent/loop/ConversationTest.kt`, replace:

```kotlin
    @Test
    fun laterStepsAreAgentStepsAndKeepTheirReasoningLevel() {
```

with:

```kotlin
    // Spec 22.2.1: a request names the steps whose observation it carried as their one-line summary (0 is the run's first
    // observation), so that the screen can say when a step was shrunk.
    @Test
    fun theConversationNamesTheStepsThatItsRequestCarriesShrunk() {
        val first = observe(1, chat("Chats", "Ana Petrović"))
        val conversation = conversation(first)
        val second = observe(2, chat("Ana Petrović", "Hi"), first)
        conversation.add(tapStep(1, second))
        assertEquals(emptyList<Int>(), conversation.shrunkSteps)

        val third = observe(3, chat("Ana Petrović", "Hi", "Hello"), second)
        conversation.add(tapStep(2, third))
        assertEquals(listOf(0), conversation.shrunkSteps)

        conversation.add(tapStep(3, observe(4, chat("Ana Petrović", "Hi", "Hello", "Bye"), third)))
        assertEquals(listOf(0, 1), conversation.shrunkSteps)
        assertEquals(0, conversation.leftOutSteps)
    }

    @Test
    fun laterStepsAreAgentStepsAndKeepTheirReasoningLevel() {
```

- [ ] **Step 2: Run the tests to see them fail**

Run: `scripts\gradle.ps1 :core:agent:test :core:conversation:test`
Expected: FAIL, the compiler reports `Unresolved reference` for `shrunkSteps` and `leftOutSteps` in `ConversationTest`. After Step 3's change to `Conversation` alone, `TurnEventsTest`'s 12 tests and `RoutineReplayTest`'s 2 new tests fail on their first assertion of the events (`goal.events` is empty), and `ConversationEngineTest`'s 2 new tests fail on the transcript's kinds; every other test passes.

- [ ] **Step 3: Write the run's events**

In `core/agent/src/main/kotlin/dev/kestrel/agent/loop/Conversation.kt`, replace:

```kotlin
    /** Whether the conversation only grows from now on (D32 item 9's fallback). */
    val growsOnly: Boolean get() = growing
```

with:

```kotlin
    /** Whether the conversation only grows from now on (D32 item 9's fallback). */
    val growsOnly: Boolean get() = growing

    /**
     * The steps whose observation, data lines or screenshot the next request carries as their one-line summary, in their
     * order (0 is the run's first observation); the transcript's `RequestSent` names them (spec 22.2.1; plan 8A).
     */
    val shrunkSteps: List<Int> get() = entries.filter { it.state == State.SHRUNK }.map { it.number }.distinct()

    /** How many earlier steps the requests leave out to fit a local model's budget (D32 item 10). */
    val leftOutSteps: Int get() = leftOut
```

Create `core/agent/src/main/kotlin/dev/kestrel/agent/loop/RunEvents.kt`:

```kotlin
package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.TaskReport
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.port.AgentClock
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.RoleModel
import dev.kestrel.agent.port.TaskLog
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.InputPart
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.ModelOutput
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.client.PricedResponse
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.safety.Category
import dev.kestrel.safety.Redactor
import kotlinx.coroutines.CancellationException
import java.security.SecureRandom

/**
 * The run's events for the transcript (spec 22.2.2; plan 8A), which it gives [goal] as they happen. A run starts when
 * Kestrel commits to it ([started]): a routine's run when its routine matched, the agent's run when its first request is
 * built, whose [input] follows at once; a task that ends before either shows no run. The class keeps the open run with its
 * totals, its open request and its open call, so that the run's end closes them: a request that got no response failed as
 * cancelled, and a call that got no result ended as its task did ([CallStatus.atEnd]). Every text that it is given was
 * redacted once already, as it entered the run's messages or by [ModelOutput], except the safety check's sentences, which
 * it redacts here with [redactor], once, as the activity log does. A failure of the goal's store is logged by its class
 * through [log] and never ends the task, as `RunTrace`'s are; a cancellation goes on.
 */
internal class RunEvents(
    private val goal: GoalPort,
    private val clock: AgentClock,
    private val redactor: Redactor,
    private val newRun: () -> String = ::randomRunId,
    private val log: suspend (TaskLog.Kind, String) -> Unit,
) {
    // The open run and its totals.
    private class Open(val id: String, val startedAt: Long) {
        var requests = 0
        var steps = 0
        var credits = 0.0
        var usage = TokenUsage.NONE
    }

    // The call whose result has not been sent: its id, its tool, its response's request (null for a routine's step) and its step.
    private class Call(val id: String, val tool: String, val request: Int?, val step: Int)

    private var run: Open? = null

    // The request that waits for its response, when it was sent, and the request of the newest response.
    private var request: Int? = null
    private var requestAt = 0L
    private var answered: Int? = null
    private var call: Call? = null

    /** A run of [kind] starts, for [cause], with [model]'s profile; a routine's run names its [routine]. */
    suspend fun started(kind: RunKind, cause: RunCause, model: ModelInfo, routine: String? = null) {
        val open = Open(newRun(), clock.elapsedMillis())
        run = open
        answered = null
        emit(TurnEvent.RunStarted(open.id, kind, cause, model.providerName, model.lightweight.id, model.versatile.id, routine))
    }

    /** The agent's run's first request after the system prompt, in its [parts]. */
    suspend fun input(parts: List<InputPart>) = within { emit(TurnEvent.RunInput(it.id, parts)) }

    /**
     * The run's next request goes to [model] in [role], for step [step]; [shrunk] and [leftOut] say what of the history it
     * carried shrunk or left out ([Conversation.shrunkSteps], [Conversation.leftOutSteps]).
     */
    suspend fun requestSent(step: Int, role: ModelRole, model: RoleModel, shrunk: List<Int>, leftOut: Int) = within { open ->
        open.requests++
        request = open.requests
        requestAt = clock.elapsedMillis()
        emit(TurnEvent.RequestSent(open.id, open.requests, step, role, model.id, shrunk, leftOut))
    }

    /** The request that waits got no response: [failure] names why, by its fixed word ([RequestFailure]). */
    suspend fun requestFailed(failure: RequestFailure) = within { open ->
        val number = request ?: return@within
        request = null
        emit(TurnEvent.RequestFailed(open.id, number, failure))
    }

    /** The response to the request that waits, with the model's fields as [output] redacted them, and its usage, once. */
    suspend fun responseReceived(priced: PricedResponse, output: ModelOutput) = within { open ->
        val number = request ?: return@within
        request = null
        answered = number
        val counted = priced.response.usage
        val usage = TokenUsage(counted.input, counted.output, counted.cacheRead, counted.cacheWrite, counted.reasoning, counted.estimated)
        open.credits += priced.cost.credits
        open.usage += usage
        emit(
            TurnEvent.ResponseReceived(
                open.id, number, clock.elapsedMillis() - requestAt, output.text, output.thinking, output.summary, output.calls,
                output.unusable, priced.response.stop, usage, priced.cost.credits, priced.cost.usd, priced.cost.estimated, output.hidden,
            ),
        )
    }

    /** Call [id] of [tool] starts at step [step]: the newest response's call when [ofResponse], else a routine's step. */
    fun calling(id: String, tool: String, step: Int, ofResponse: Boolean) {
        call = Call(id, tool, if (ofResponse) answered else null, step)
    }

    /** The safety check's [decision] on the call that runs, with Kestrel's sentence [text] and the owner's [answer]. */
    suspend fun decided(category: Category?, decision: DecisionKind, text: String?, answer: DecisionAnswer?) = within { open ->
        val current = call ?: return@within
        emit(TurnEvent.CallDecided(open.id, current.id, current.request, current.tool, category?.wire, decision, text?.let(redactor::redact), answer))
    }

    /** The result of the call that ran, as the request carries it: its [line], and the observation or data lines in [body]. */
    suspend fun resultSent(status: CallStatus, line: String, body: String?, screenshot: Boolean, actionMillis: Long) = within { open ->
        val current = call ?: return@within
        call = null
        open.steps++
        emit(TurnEvent.ResultSent(open.id, current.id, current.request, current.step, current.tool, status, line, body, screenshot, actionMillis))
    }

    /** A result of the newest response that no step ran: a second call, or a call of a reply that Kestrel could not use. */
    suspend fun otherResult(result: ResultText, step: Int) = within { open ->
        val status = if (result.text.text == ToolCalls.NOT_RUN) CallStatus.NOT_RUN else CallStatus.INVALID
        emit(TurnEvent.ResultSent(open.id, result.callId, answered, step, result.name, status, result.text.text, null, screenshot = false, actionMillis = null))
    }

    /** A message of Kestrel's own after step [afterStep], as the model gets it. */
    suspend fun messageSent(kind: MessageKind, afterStep: Int, text: String) = within { emit(TurnEvent.MessageSent(it.id, afterStep, kind, text)) }

    /** The routine's run hands over to the agent's run, which starts next. */
    suspend fun handedToAgent() = close(end = null)

    /** The task ended with [report]: the open run ends, and its open call and its open request with it. */
    suspend fun ended(report: TaskReport) = close(report.end)

    // The run's closing events are queued without waiting for the store (GoalPort.lastEvents), so that "stop" or a touch
    // ends the goal as fast as before; nothing of the run acts after them.
    private suspend fun close(end: EndReason?) {
        val open = run ?: return
        val closing = buildList {
            call?.let { current ->
                call = null
                open.steps++
                add(TurnEvent.ResultSent(open.id, current.id, current.request, current.step, current.tool, CallStatus.atEnd(end), null, null, screenshot = false, actionMillis = null))
            }
            request?.let { number ->
                request = null
                add(TurnEvent.RequestFailed(open.id, number, RequestFailure.CANCELLED))
            }
            add(TurnEvent.RunEnded(open.id, end, handedToAgent = end == null, open.requests, open.steps, clock.elapsedMillis() - open.startedAt, open.credits, open.usage))
        }
        run = null
        try {
            goal.lastEvents(closing)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TaskLog.Kind.ERROR, "goal: ${e.javaClass.name}")
        }
    }

    // Only an open run has events; before a run starts, and between a routine's run and the agent's, nothing is emitted.
    private suspend fun within(block: suspend (Open) -> Unit) {
        run?.let { block(it) }
    }

    private suspend fun emit(event: TurnEvent) {
        try {
            goal.event(event)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log(TaskLog.Kind.ERROR, "goal: ${e.javaClass.name}")
        }
    }

    override fun toString(): String = "RunEvents(open=${run != null}, request=$request, call=${call != null})"

    companion object {
        /** The call id of a routine's step [step], which no provider gives (spec 22.2.2). */
        fun routineCall(step: Int): String = "routine-$step"
    }
}

// A run's random 128-bit id, as 32 lowercase hexadecimal characters.
private fun randomRunId(): String = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

/** How a step's call ended, for its result (spec 22.2.1). */
internal fun Done.status(): CallStatus = when {
    invalid -> CallStatus.INVALID
    !executed -> CallStatus.NOT_RUN
    outcome is Outcome.Refused || outcome is Outcome.CheckFailed -> CallStatus.REFUSED
    outcome is Outcome.Failed || outcome == Outcome.PermissionRefused -> CallStatus.FAILED
    else -> CallStatus.DONE
}
```

- [ ] **Step 4: Emit them from the run**

In `core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt`, add the imports `dev.kestrel.agent.transcript.CallStatus`, `dev.kestrel.agent.transcript.DecisionAnswer`, `dev.kestrel.agent.transcript.DecisionKind`, `dev.kestrel.agent.transcript.InputPart`, `dev.kestrel.agent.transcript.InputPartKind`, `dev.kestrel.agent.transcript.MessageKind`, `dev.kestrel.agent.transcript.ModelOutput`, `dev.kestrel.agent.transcript.RequestFailure`, `dev.kestrel.agent.transcript.RunCause` and `dev.kestrel.agent.transcript.RunKind`. Then make these replacements.

The run's events, beside its trace. Replace:

```kotlin
    /** What the run tells the goal around it for the command's record (plan 7A). */
    val trace = RunTrace(given.goal, given.apps, vault, redactor, quoting) { kind, text -> log(kind, text) }
```

with:

```kotlin
    /** What the run tells the goal around it for the command's record (plan 7A). */
    val trace = RunTrace(given.goal, given.apps, vault, redactor, quoting) { kind, text -> log(kind, text) }

    /** The run's events for the transcript (plan 8A). */
    val events = RunEvents(given.goal, given.clock, redactor) { kind, text -> log(kind, text) }
```

A routine's run starts when its routine matched and hands over when its replay failed. Replace:

```kotlin
            log(TaskLog.Kind.START, "routine matched")
            routineNote = RoutineReplayer(this).replay(match)
                ?: throw Ended(EndReason.FINISHED, summary = "I ran the routine '${match.routine.name}'.")
            observation = observe(fresh(), last = null, targetKey = null)
```

with:

```kotlin
            log(TaskLog.Kind.START, "routine matched")
            events.started(RunKind.ROUTINE, RunCause.COMMAND, ports.model.model, routine = redactor.redact(match.routine.name))
            routineNote = RoutineReplayer(this).replay(match)
                ?: throw Ended(EndReason.FINISHED, summary = "I ran the routine '${match.routine.name}'.")
            events.handedToAgent()
            observation = observe(fresh(), last = null, targetKey = null)
```

The agent's run starts with its input, once its conversation holds its first request's parts. Replace:

```kotlin
            budget = Conversation.budget(model.localOllama, model.lightweight.contextWindow),
        )
        pendingPrompt = observation.text
    }
```

with:

```kotlin
            budget = Conversation.budget(model.localOllama, model.lightweight.contextWindow),
        )
        pendingPrompt = observation.text
        events.started(RunKind.AGENT, RunCause.of(task.resume, routineFailed = routineNote != null), model)
        events.input(shared?.parts.orEmpty() + InputPart(InputPartKind.TASK, message.text) + InputPart(InputPartKind.FIRST_OBSERVATION, observation.text))
    }
```

A reply that Kestrel could not use: each of its calls' results, and the re-prompt. Replace:

```kotlin
            is Reply.Invalid -> {
                path.invalid(reply.tool, reply.fault)
                conversation.add(Step(replies, message, reply.results, reprompt = reply.reprompt))
```

with:

```kotlin
            is Reply.Invalid -> {
                path.invalid(reply.tool, reply.fault)
                conversation.add(Step(replies, message, reply.results, reprompt = reply.reprompt))
                for (result in reply.results) events.otherResult(result, replies)
                reply.reprompt?.let { events.messageSent(MessageKind.REPROMPT, replies, it.text) }
```

The owner's steering. Replace:

```kotlin
    private fun steer() {
        for (steer in ports.goal.takeSteering()) {
            val before = safety.allowance
            safety = OwnerWords.steered(safety, steer.text, names)
            val message = TaskText.steered(steer, replies, safety.allowance.describe().takeIf { safety.allowance != before }, redactor)
            conversation.addOwnerMessage(replies, message)
            pendingPrompt += "\n" + message.text
        }
    }
```

with:

```kotlin
    private suspend fun steer() {
        for (steer in ports.goal.takeSteering()) {
            val before = safety.allowance
            safety = OwnerWords.steered(safety, steer.text, names)
            val message = TaskText.steered(steer, replies, safety.allowance.describe().takeIf { safety.allowance != before }, redactor)
            conversation.addOwnerMessage(replies, message)
            pendingPrompt += "\n" + message.text
            events.messageSent(MessageKind.STEERING, replies, message.text)
        }
    }
```

The step's call and its result, with the reply's other calls. Replace:

```kotlin
        val signature = observation.signature
        val started = ports.clock.elapsedMillis()
```

with:

```kotlin
        val signature = observation.signature
        val started = ports.clock.elapsedMillis()
        events.calling(reply.callId, reply.name, replies, ofResponse = true)
```

and replace:

```kotlin
        pendingPrompt = listOfNotNull(line, next?.text, data?.text).joinToString("\n")
        // The owner reads the activity log, so its line has no marks; the PROMPT entry keeps what the model got.
```

with:

```kotlin
        pendingPrompt = listOfNotNull(line, next?.text, data?.text).joinToString("\n")
        events.resultSent(done.status(), line, next?.text ?: data?.text, done.screenshot != null, ports.clock.elapsedMillis() - started)
        for (other in reply.notRun) events.otherResult(other, replies)
        // The owner reads the activity log, so its line has no marks; the PROMPT entry keeps what the model got.
```

A routine's step and its result. Replace:

```kotlin
        log(TaskLog.Kind.ACTION, "routine ${done.tool}: ${quoting.unmarked(line)} (${ports.clock.elapsedMillis() - started} ms)")
```

with:

```kotlin
        // A routine's step goes to no model, so its body is the observation that Kestrel read after it.
        events.resultSent(done.status(), line, next?.text ?: done.data?.text, screenshot = false, actionMillis = ports.clock.elapsedMillis() - started)
        log(TaskLog.Kind.ACTION, "routine ${done.tool}: ${quoting.unmarked(line)} (${ports.clock.elapsedMillis() - started} ms)")
```

Each request, also each try of the loop, and a request that got no response. Replace:

```kotlin
            log(TaskLog.Kind.PROMPT, "model=${current.id} role=$role new: $pendingPrompt")
            try {
                return ports.model.call(role, request, replies + 1)
            } catch (e: ProviderException) {
                val error = e.error
```

with:

```kotlin
            log(TaskLog.Kind.PROMPT, "model=${current.id} role=$role new: $pendingPrompt")
            events.requestSent(replies + 1, role, current, conversation.shrunkSteps, conversation.leftOutSteps)
            try {
                return ports.model.call(role, request, replies + 1)
            } catch (e: ProviderException) {
                val error = e.error
                events.requestFailed(RequestFailure.of(error))
```

The response, whose model's fields the activity log's reply entry and the transcript redact by one rule. Replace:

```kotlin
        val parts = priced.response.message.parts.joinToString("; ") { part ->
            when (part) {
                is AssistantPart.ToolCall -> "${part.name} ${redactor.redact(part.arguments.toString())}"
                is AssistantPart.Text -> "text ${redactor.redact(part.text)}"
                is AssistantPart.Reasoning -> "reasoning"
            }
        }
        log(
            TaskLog.Kind.REPLY,
            "$parts; in=${usage.input} out=${usage.output} cacheRead=${usage.cacheRead} cacheWrite=${usage.cacheWrite} credits=${priced.cost.credits}",
        )
```

with:

```kotlin
        // The model's fields by ModelOutput's one rule, whose vault gives a value its one placeholder (spec 22.2.2).
        val parts = priced.response.message.parts.joinToString("; ") { part ->
            when (part) {
                is AssistantPart.ToolCall -> "${part.name} ${ModelOutput.arguments(part.arguments, redactor)}"
                is AssistantPart.Text -> "text ${ModelOutput.text(part.text, redactor)}"
                is AssistantPart.Reasoning -> "reasoning"
            }
        }
        log(
            TaskLog.Kind.REPLY,
            "$parts; in=${usage.input} out=${usage.output} cacheRead=${usage.cacheRead} cacheWrite=${usage.cacheWrite} credits=${priced.cost.credits}",
        )
        events.responseReceived(priced, ModelOutput.of(priced.response, redactor))
```

The screen after a pause. Replace:

```kotlin
        val next = observe(fresh(), last = null, targetKey = null)
        conversation.addObservation(replies, Redacted.kestrel(RESUMED), next)
        pendingPrompt = RESUMED + "\n" + next.text
```

with:

```kotlin
        val next = observe(fresh(), last = null, targetKey = null)
        conversation.addObservation(replies, Redacted.kestrel(RESUMED), next)
        pendingPrompt = RESUMED + "\n" + next.text
        events.messageSent(MessageKind.RESUMED, replies, pendingPrompt)
```

The safety check's decisions: a confirmation with the owner's answer, a hand-over and the others. Replace:

```kotlin
    suspend fun confirm(confirmation: Confirmation): ConfirmEnd {
        val end = limits.waiting { ports.owner.confirm(confirmation) }
```

with:

```kotlin
    suspend fun confirm(confirmation: Confirmation): ConfirmEnd {
        val end = limits.waiting { ports.owner.confirm(confirmation) }
        events.decided(confirmation.category, DecisionKind.CONFIRM, confirmation.question, DecisionAnswer.of(end))
```

replace:

```kotlin
    /** A hand-over (D15): the owner does the step and says "Kestrel, continue", or it ends the task. */
    suspend fun handOver(handOver: HandOver, tool: String): Done {
        handOverOnly(handOver)
```

with:

```kotlin
    /**
     * A hand-over (D15): the owner does the step and says "Kestrel, continue", or it ends the task. Its [category] is the
     * safety check's, when the check decided it.
     */
    suspend fun handOver(handOver: HandOver, tool: String, category: Category? = null): Done {
        events.decided(category, DecisionKind.HAND_OVER, handOver.text, null)
        handOverOnly(handOver)
```

replace:

```kotlin
            Decision.Run -> Clearance.Go(assessment.category, null)
            is Decision.Block -> Clearance.Stop(blocked(assessment, decision.reason, tool, target, screen))
            is Decision.HandOver -> Clearance.Stop(handOver(decision.handOver, tool))
```

with:

```kotlin
            Decision.Run -> {
                events.decided(assessment.category, DecisionKind.RUN, null, null)
                Clearance.Go(assessment.category, null)
            }
            is Decision.Block -> {
                events.decided(assessment.category, DecisionKind.BLOCK, decision.reason, null)
                Clearance.Stop(blocked(assessment, decision.reason, tool, target, screen))
            }
            is Decision.HandOver -> Clearance.Stop(handOver(decision.handOver, tool, assessment.category))
```

and replace:

```kotlin
                if (shareTap != null && sends.covers(shareTap, decision.confirmation)) {
                    return Clearance.Go(assessment.category, decision.confirmation, covered = true)
                }
```

with:

```kotlin
                if (shareTap != null && sends.covers(shareTap, decision.confirmation)) {
                    events.decided(assessment.category, DecisionKind.CONFIRM, decision.confirmation.question, DecisionAnswer.COVERED)
                    return Clearance.Go(assessment.category, decision.confirmation, covered = true)
                }
```

The run's end, on every path. Replace:

```kotlin
    suspend fun logEnd(report: TaskReport) {
```

with:

```kotlin
    /** The run's end in its transcript (plan 8A), which [Agent] records on every path, before it logs the end. */
    suspend fun recordEnd(report: TaskReport) = events.ended(report)

    suspend fun logEnd(report: TaskReport) {
```

In `core/agent/src/main/kotlin/dev/kestrel/agent/Agent.kt`, replace:

```kotlin
        run.logEnd(result)
        report(result)
```

with:

```kotlin
        run.recordEnd(result)
        run.logEnd(result)
        report(result)
```

In `core/agent/src/main/kotlin/dev/kestrel/agent/memory/RoutineReplayer.kt`, add the import `dev.kestrel.agent.loop.RunEvents`, and replace:

```kotlin
            val started = run.ports.clock.elapsedMillis()
            val done = run.execute(call)
```

with:

```kotlin
            val started = run.ports.clock.elapsedMillis()
            // The step's decisions and its result belong to the routine's own step, which no model chose (plan 8A).
            run.events.calling(RunEvents.routineCall(index + 1), step.tool, index + 1, ofResponse = false)
            val done = run.execute(call)
```

- [ ] **Step 5: Run the agent's and the conversation's tests**

Run: `scripts\gradle.ps1 :core:agent:test :core:conversation:test`
Expected: PASS, `:core:agent` 390 + 15 (405), with `TurnEventsTest` 12, `RoutineReplayTest` 12 and `ConversationTest` 20; `:core:conversation` 340 + 2 (342), with `ConversationEngineTest` 73. Every earlier test passes unchanged: the golden prompts, the activity log's entries (the reply entry's format is the same, and its arguments are redacted by the same redactor) and the conversation's tests, whose lines Task 5 reads apart from the run's events.

- [ ] **Step 6: Commit**

```powershell
git add core/agent/src/main/kotlin/dev/kestrel/agent/loop/RunEvents.kt core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt core/agent/src/main/kotlin/dev/kestrel/agent/loop/Conversation.kt core/agent/src/main/kotlin/dev/kestrel/agent/Agent.kt core/agent/src/main/kotlin/dev/kestrel/agent/memory/RoutineReplayer.kt core/agent/src/testFixtures/kotlin/dev/kestrel/agent/testing/ScriptedModel.kt core/agent/src/test/kotlin/dev/kestrel/agent/TurnEventsTest.kt core/agent/src/test/kotlin/dev/kestrel/agent/memory/RoutineReplayTest.kt core/agent/src/test/kotlin/dev/kestrel/agent/loop/ConversationTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/engine/ConversationEngineTest.kt
git commit -m "feat(agent): the run emits its events for the transcript: its start and input, each request with what it carried shrunk, each response and failure, each decision and result, its own messages and its end; :core:agent +15, :core:conversation +2 (plan 8A)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
scripts\gradle.ps1 --stop
```

---

### Task 7: The device checks, the hook of the restart's check, and the gate

**Files:**
- Modify: `app/src/debug/kotlin/dev/kestrel/app/debug/ConversationHooks.kt`, `app/src/debug/kotlin/dev/kestrel/app/debug/ConversationHookAnswers.kt`, `scripts/hook.ps1`, `tools/eval/src/main/kotlin/dev/kestrel/eval/hook/Hooks.kt`, `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ConversationSteps.kt`, `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ConversationTasks.kt`, `docs/superpowers/specs/2026-11-12-kestrel-design.md` (19.1)
- Create: `app/src/androidTest/kotlin/dev/kestrel/app/conversation/TranscriptEventsTest.kt`
- Test: `app/src/testDebug/kotlin/dev/kestrel/app/debug/ConversationHookAnswersTest.kt`, `app/src/androidTest/kotlin/dev/kestrel/app/debug/ConversationHooksTest.kt` (its expected error only), `scripts/tests/Hook.Tests.ps1` (its expected message only), `tools/eval/src/test/kotlin/dev/kestrel/eval/task/ConversationStepsTest.kt`, `tools/eval/src/test/kotlin/dev/kestrel/eval/task/FakeConversation.kt`, `tools/eval/src/test/kotlin/dev/kestrel/eval/task/ConversationTasksTest.kt`

**Interfaces:**
- Consumes: Tasks 1 to 6, installed on kestrel-api37 by Task 5 (each `:app` connected test installs the newest build, which keeps the data).
- Produces: the debug hook `conversation-control do=transcript-check`, which answers `runs=<kind>:<cause>,… inputs=<n> requests=<n> responses=<n> results=<n> ended=<n> lines=<n> seq=contiguous|gaps|none` for the open conversation, never a word (`ConversationHookAnswers.transcript`); `scripts\hook.ps1 conversation-control -Do transcript-check`; `:tools:eval`'s `Hooks.transcriptCheck()` and the check `TranscriptIs(runs, inputs, ended)`, which `resume-after-death` makes after its end, so that the dry suite exercises the transcript across a real end of Kestrel's process.

Counts: `:app` JVM A₀ + 1 (961 with A₀ = 960: `ConversationHookAnswersTest` 3 + 1); `:app` device + 2 (528 after Task 5's 526: `TranscriptEventsTest` 2); `:tools:eval` E₀ + 1 (390 with E₀ = 389: `ConversationStepsTest` 10 + 1, `ConversationTasksTest` 7); Pester T₀ + 0 (680).

- [ ] **Step 1: Write the failing JVM tests of the hook's answer and the eval's check**

In `app/src/testDebug/kotlin/dev/kestrel/app/debug/ConversationHookAnswersTest.kt`, add the imports `dev.kestrel.agent.transcript.RunCause`, `dev.kestrel.agent.transcript.RunKind`, `dev.kestrel.conversation.transcript.EventKind`, `dev.kestrel.conversation.transcript.EventSummary`, `dev.kestrel.conversation.transcript.TurnSummary`, `org.junit.Assert.assertFalse` and `org.junit.Assert.assertTrue` where the file lacks them, and add this test to the class:

```kotlin
    // Plan 8A: transcript-check answers the transcript's kinds and counts and its runs, never a word of an event.
    @Test
    fun theTranscriptCheckCountsKindsAndRunsAndSaysWhetherTheNumbersHaveAGap() {
        fun event(seq: Long, kind: EventKind, summary: TurnSummary = TurnSummary(text = "Ana's words")) =
            EventSummary("e$seq", seq, 1, "run", kind, 0, summary, removed = false)
        val events = listOf(
            event(1, EventKind.OWNER_LINE),
            event(2, EventKind.RUN_STARTED, TurnSummary(runKind = RunKind.AGENT, cause = RunCause.COMMAND)),
            event(3, EventKind.RUN_INPUT),
            event(4, EventKind.REQUEST_SENT),
            event(5, EventKind.RUN_STARTED, TurnSummary(runKind = RunKind.AGENT, cause = RunCause.RESUME_RESTART)),
            event(6, EventKind.RUN_INPUT),
            event(7, EventKind.RUN_ENDED),
        )

        val answer = ConversationHookAnswers.transcript(events)

        assertEquals("runs=agent:command,agent:resume-restart inputs=2 requests=1 responses=0 results=0 ended=1 lines=1 seq=contiguous", answer)
        assertFalse(answer.contains("Ana"))
        assertTrue(ConversationHookAnswers.transcript(events.drop(1)).endsWith("seq=gaps"))
        assertEquals("runs=none inputs=0 requests=0 responses=0 results=0 ended=0 lines=0 seq=none", ConversationHookAnswers.transcript(emptyList()))
    }
```

In `tools/eval/src/test/kotlin/dev/kestrel/eval/task/ConversationStepsTest.kt`, replace:

```kotlin
    @Test
    fun askedInOrderFindsItsEntriesInTheirOrderAmongTheRunsAnswers() {
```

with:

```kotlin
    // Plan 8A: the transcript's check reads conversation-control do=transcript-check, by its runs, its inputs, its ended
    // runs and the numbers without a gap.
    @Test
    fun theTranscriptCheckReadsItsHook() {
        val restarted = "runs=agent:command,agent:resume-restart inputs=2 requests=3 responses=2 results=2 ended=1 lines=4"
        fun passes(check: Check) = check.passes(scope, HookAnswer.EMPTY)
        val check = TranscriptIs(listOf("agent:command", "agent:resume-restart"), inputs = 2, ended = 1)

        run.adb.hook("CONVERSATION_CONTROL") { "$restarted seq=contiguous" }
        assertTrue(passes(check))
        assertFalse(passes(TranscriptIs(listOf("agent:command"), inputs = 2, ended = 1)))
        assertFalse(passes(TranscriptIs(listOf("agent:command", "agent:resume-restart"), inputs = 1, ended = 1)))
        assertEquals(mapOf("do" to "transcript-check"), run.adb.hookCalls("CONVERSATION_CONTROL").last())
        run.adb.hook("CONVERSATION_CONTROL") { "$restarted seq=gaps" }
        assertFalse(passes(check))
    }

    @Test
    fun askedInOrderFindsItsEntriesInTheirOrderAmongTheRunsAnswers() {
```

Run: `scripts\gradle.ps1 :app:testDebugUnitTest :tools:eval:test`
Expected: FAIL, the compiler reports `Unresolved reference 'transcript'` in `ConversationHookAnswersTest.kt` and `Unresolved reference 'TranscriptIs'` in `ConversationStepsTest.kt`.

- [ ] **Step 2: Answer the transcript's check in the hook**

In `app/src/debug/kotlin/dev/kestrel/app/debug/ConversationHookAnswers.kt`, add the imports `dev.kestrel.conversation.transcript.EventKind` and `dev.kestrel.conversation.transcript.EventSummary`, and replace:

```kotlin
    private fun yesNo(value: Boolean) = if (value) "yes" else "no"
```

with:

```kotlin
    /**
     * conversation-control do=transcript-check (plan 8A): the open conversation's transcript by kinds and counts only: its
     * runs in their order as `<kind>:<cause>`, how many run inputs, requests, responses, results, ended runs and record
     * lines it holds, and whether its events are numbered from 1 without a gap (`contiguous`, `gaps`, or `none` without
     * events). It names no word of an event.
     */
    fun transcript(events: List<EventSummary>): String {
        fun count(vararg kinds: EventKind) = events.count { it.kind in kinds }
        val runs = events.filter { it.kind == EventKind.RUN_STARTED }
            .joinToString(",") { "${it.summary?.runKind?.wire ?: "unknown"}:${it.summary?.cause?.wire ?: "unknown"}" }
            .ifEmpty { "none" }
        val seq = when {
            events.isEmpty() -> "none"
            events.map { it.seq } == (1L..events.size).toList() -> "contiguous"
            else -> "gaps"
        }
        return "runs=$runs inputs=${count(EventKind.RUN_INPUT)} requests=${count(EventKind.REQUEST_SENT)} " +
            "responses=${count(EventKind.RESPONSE_RECEIVED)} results=${count(EventKind.RESULT_SENT)} ended=${count(EventKind.RUN_ENDED)} " +
            "lines=${count(EventKind.OWNER_LINE, EventKind.KESTREL_LINE)} seq=$seq"
    }

    private fun yesNo(value: Boolean) = if (value) "yes" else "no"
```

In `app/src/debug/kotlin/dev/kestrel/app/debug/ConversationHooks.kt`, add the imports `dev.kestrel.conversation.model.ConversationId`, `dev.kestrel.conversation.transcript.EventSummary` and `dev.kestrel.conversation.transcript.TranscriptStore`, and replace:

```kotlin
        "restore-check" -> "restored=${ConversationHookAnswers.restored(graph.conversations.restored)}"
```

with:

```kotlin
        "restore-check" -> "restored=${ConversationHookAnswers.restored(graph.conversations.restored)}"
        // The open conversation's transcript by kinds and counts only (plan 8A), which :tools:eval's restart task reads.
        "transcript-check" -> ConversationHookAnswers.transcript(transcriptOf(graph.conversations.view.value.id))
```

replace:

```kotlin
        else -> throw HookError("add --es do with one of new, expire, expire-typed, limits, limits-check, restore-check or delete-typed")
    }
```

with:

```kotlin
        else -> throw HookError("add --es do with one of new, expire, expire-typed, limits, limits-check, restore-check, transcript-check or delete-typed")
    }

    // Every summary of [id]'s transcript, a page at a time; none while no conversation is open.
    private suspend fun transcriptOf(id: ConversationId?): List<EventSummary> {
        id ?: return emptyList()
        val events = mutableListOf<EventSummary>()
        do {
            val page = graph.conversationTranscript.page(id, afterSeq = events.lastOrNull()?.seq ?: 0)
            events += page
        } while (page.size == TranscriptStore.PAGE)
        return events
    }
```

and in the class's KDoc replace:

```kotlin
 * sets a round's limits or says what the restore found, and
```

with:

```kotlin
 * sets a round's limits, says what the restore found or counts the open conversation's transcript (plan 8A), and
```

In `app/src/androidTest/kotlin/dev/kestrel/app/debug/ConversationHooksTest.kt`, replace:

```kotlin
            assertEquals("error: add --es do with one of new, expire, expire-typed, limits, limits-check, restore-check or delete-typed", hook("CONVERSATION_CONTROL", "do" to "other"))
```

with:

```kotlin
            assertEquals("error: add --es do with one of new, expire, expire-typed, limits, limits-check, restore-check, transcript-check or delete-typed", hook("CONVERSATION_CONTROL", "do" to "other"))
```

- [ ] **Step 3: Let the script and `:tools:eval` ask for it**

In `scripts/hook.ps1`, replace:

```powershell
#   conversation-control -Do new|expire|expire-typed|limits|limits-check|restore-check|delete-typed [-Limits replies/minutes/credits]
```

with:

```powershell
#   conversation-control -Do new|expire|expire-typed|limits|limits-check|restore-check|transcript-check|delete-typed [-Limits replies/minutes/credits]
```

replace:

```powershell
#                                           or pending); delete-typed deletes the closed conversations that the work of a
```

with:

```powershell
#                                           or pending); transcript-check answers the open conversation's transcript by
#                                           kinds and counts only (runs=<kind>:<cause>,... inputs= requests= responses=
#                                           results= ended= lines= seq=contiguous|gaps|none; plan 8A); delete-typed
#                                           deletes the closed conversations that the work of a
```

replace:

```powershell
    [ValidateSet('new', 'expire', 'expire-typed', 'limits', 'limits-check', 'restore-check', 'delete-typed', 'tap', 'touch', 'speak', 'focus', 'refuse', 'refuse-off', 'send-later', 'stop-typed')]
```

with:

```powershell
    [ValidateSet('new', 'expire', 'expire-typed', 'limits', 'limits-check', 'restore-check', 'transcript-check', 'delete-typed', 'tap', 'touch', 'speak', 'focus', 'refuse', 'refuse-off', 'send-later', 'stop-typed')]
```

and replace:

```powershell
if ($Command -eq 'conversation-control' -and $Do -notin @('new', 'expire', 'expire-typed', 'limits', 'limits-check', 'restore-check', 'delete-typed')) {
    throw 'conversation-control needs -Do new, expire, expire-typed, limits, limits-check, restore-check or delete-typed.'
}
```

with:

```powershell
if ($Command -eq 'conversation-control' -and $Do -notin @('new', 'expire', 'expire-typed', 'limits', 'limits-check', 'restore-check', 'transcript-check', 'delete-typed')) {
    throw 'conversation-control needs -Do new, expire, expire-typed, limits, limits-check, restore-check, transcript-check or delete-typed.'
}
```

In `scripts/tests/Hook.Tests.ps1`, replace:

```powershell
        $control | Should -BeLike '*conversation-control needs -Do new, expire, expire-typed, limits, limits-check, restore-check or delete-typed.*'
```

with:

```powershell
        $control | Should -BeLike '*conversation-control needs -Do new, expire, expire-typed, limits, limits-check, restore-check, transcript-check or delete-typed.*'
```

In `tools/eval/src/main/kotlin/dev/kestrel/eval/hook/Hooks.kt`, replace:

```kotlin
    fun restoreCheck(): HookAnswer = read("conversation-control", Extra.Text("do", "restore-check"))
```

with:

```kotlin
    fun restoreCheck(): HookAnswer = read("conversation-control", Extra.Text("do", "restore-check"))

    /**
     * conversation-control do=transcript-check (plan 8A): the open conversation's transcript by kinds and counts only,
     * `runs=<kind>:<cause>,… inputs=<n> requests=<n> responses=<n> results=<n> ended=<n> lines=<n> seq=contiguous|gaps|none`.
     */
    fun transcriptCheck(): HookAnswer = read("conversation-control", Extra.Text("do", "transcript-check"))
```

In `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ConversationSteps.kt`, replace:

```kotlin
/** The restore at the start of Kestrel's process found [restored], such as `goal-held` (design 6.7 of sub-project 7). */
data class RestoredAs(val restored: String) : Check {
    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = scope.hooks.restoreCheck()["restored"] == restored
}
```

with:

```kotlin
/** The restore at the start of Kestrel's process found [restored], such as `goal-held` (design 6.7 of sub-project 7). */
data class RestoredAs(val restored: String) : Check {
    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = scope.hooks.restoreCheck()["restored"] == restored
}

/**
 * The open conversation's transcript (spec 22.2; plan 8A) holds the runs [runs] in their order, each as `<kind>:<cause>`
 * (such as `agent:resume-restart`), [inputs] run inputs and [ended] ended runs, and its events are numbered from 1
 * without a gap: what conversation-control do=transcript-check answers, by kinds and counts only.
 */
data class TranscriptIs(val runs: List<String>, val inputs: Int, val ended: Int) : Check {
    override fun passes(scope: RunScope, answer: HookAnswer): Boolean {
        val transcript = scope.hooks.transcriptCheck()
        return transcript["runs"] == runs.joinToString(",") && transcript["inputs"] == "$inputs" && transcript["ended"] == "$ended" &&
            transcript["seq"] == "contiguous"
    }
}
```

In `tools/eval/src/main/kotlin/dev/kestrel/eval/task/ConversationTasks.kt`, replace:

```kotlin
            Turn.Expect(ConversationIs(open = true, goal = "interrupted")),
            Turn.Say(Request("continue"), until = Until.ACTING),
            Turn.Expect(ChecklistIs(1, 2)),
            Turn.AwaitEnd(),
        ),
```

with:

```kotlin
            Turn.Expect(ConversationIs(open = true, goal = "interrupted")),
            Turn.Say(Request("continue"), until = Until.ACTING),
            Turn.Expect(ChecklistIs(1, 2)),
            Turn.AwaitEnd(),
            // Plan 8A: the run that the end of the process cut keeps its events and has no end; the resumed run has its own
            // start and input, and the numbers have no gap.
            Turn.Expect(TranscriptIs(listOf("agent:command", "agent:resume-restart"), inputs = 2, ended = 1)),
        ),
```

In `tools/eval/src/test/kotlin/dev/kestrel/eval/task/FakeConversation.kt`, replace:

```kotlin
        "restore-check" -> "restored=$restored"
```

with:

```kotlin
        "restore-check" -> "restored=$restored"
        "transcript-check" -> transcript
```

and add, beside its property `restoredAt`:

```kotlin
    /** What conversation-control do=transcript-check answers (plan 8A); a test that runs `resume-after-death` sets Kestrel's answer. */
    var transcript = "runs=none inputs=0 requests=0 responses=0 results=0 ended=0 lines=0 seq=none"
```

In `tools/eval/src/test/kotlin/dev/kestrel/eval/task/ConversationTasksTest.kt`, in both `resumeAfterDeathEndsKestrelsProcessWhileTheGoalActsAndContinuesTheHeldGoalWithTheNextScript` and `resumeAfterDeathWaitsOutKestrelsGuardAgainstACrashLoopBeforeItsFirstCommand`, add after the line that makes `kestrel` (`val kestrel = FakeConversation(…)`):

```kotlin
        kestrel.transcript = "runs=agent:command,agent:resume-restart inputs=2 requests=3 responses=2 results=2 ended=1 lines=4 seq=contiguous"
```

Run: `scripts\gradle.ps1 :app:testDebugUnitTest :tools:eval:test :app:compileDebugAndroidTestKotlin; scripts\test-scripts.ps1`
Expected: PASS, `:app` JVM A₀ + 1 (961), `:tools:eval` E₀ + 1 (390), the device tests compile; `scripts\test-scripts.ps1` passes, with T₀ Pester tests (680) in PowerShell 7 and its usual skips in Windows PowerShell 5.1, and `PSScriptAnalyzer found 0 problems.`

- [ ] **Step 4: Write the transcript's device tests**

Create `app/src/androidTest/kotlin/dev/kestrel/app/conversation/TranscriptEventsTest.kt`:

```kotlin
package dev.kestrel.app.conversation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.R
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.agent.HeldModel
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TranscriptEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The transcript's events on kestrel-api37 (spec 22.2 and 22.9.4; plan 8A), stored in Kestrel's own encrypted database
 * with the device's Keystore, through the same path as the owner's typed goals, with plan 5A's scripted model: a goal
 * whose first reply holds two calls and whose second has no usable call; and a goal that a touch interrupts while it
 * waits for its model, which the screen's Continue resumes in a run of its own. Each test reads only its own
 * conversation's transcript and prints no event's text; `TypedTests.finish` deletes the tests' conversations, and their
 * events with them.
 */
@RunWith(AndroidJUnit4::class)
class TranscriptEventsTest {
    @get:Rule(order = 0)
    val screen = ScreenServiceRule()

    @get:Rule(order = 1)
    val keyboard = ScreenKeyboard.rule

    @get:Rule(order = 2)
    val compose = createAndroidComposeRule<ConversationActivity>()

    private val graph get() = TypedTests.graph
    private val conversations get() = graph.conversations
    private val onIt = call("say", null, null, null, "text" to "On it.")
    private val fail = call("fail", null, null, null, "reason" to "I stop here.")

    @After
    fun stop() {
        try {
            TypedTests.finish()
        } finally {
            screen.shell("am force-stop $FIXTURES")
        }
    }

    private fun transcript(id: ConversationId): List<EventSummary> = runBlocking { graph.conversationTranscript.page(id) }

    private fun event(id: ConversationId, seq: Long): TranscriptEvent =
        (runBlocking { graph.conversationTranscript.details(id, seq) } as EventDetails.Readable).event

    @Test
    fun aTypedGoalStoresEveryEventInOrderEncryptedWithEachResponsesUsageOnce() {
        val twice = buildJsonObject { put("calls", JsonArray(listOf(onIt, call("say", null, null, null, "text" to "Again.")))) }
        val model = ScriptedModel(listOf(twice, buildJsonObject { put("text", "Let me look.") }, fail))
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        TypedTests.prepare(model)

        val ended = AgentTests.ended(TypedTests.send(compose, "Look at the fixture"))

        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        val id = checkNotNull(conversations.view.value.id)
        val events = transcript(id)
        assertEquals((1L..events.size).toList(), events.map { it.seq })
        assertEquals(EventKind.OWNER_LINE, events.first().kind)
        val run = events.filter { it.runId != null }
        assertEquals(listOf(EventKind.RUN_STARTED, EventKind.RUN_INPUT), run.take(2).map { it.kind })
        assertEquals(EventKind.RUN_ENDED, run.last().kind)
        assertEquals(1, run.map { it.runId }.distinct().size)
        val responses = run.filter { it.kind == EventKind.RESPONSE_RECEIVED }
        assertEquals(model.requests.size, responses.size)
        assertEquals(ended.report.credits, responses.sumOf { it.summary!!.credits!! }, 1e-9)
        val statuses = run.filter { it.kind == EventKind.RESULT_SENT }.map { it.summary!!.status }
        assertEquals(1, statuses.count { it == CallStatus.NOT_RUN })
        assertTrue(statuses.count { it == CallStatus.DONE } >= 2)
        assertEquals(listOf("REPROMPT"), run.filter { it.kind == EventKind.MESSAGE_SENT }.map { it.summary!!.text })
        // Every event reads back whole through the device's Keystore.
        events.forEach { event(id, it.seq) }
    }

    @Test
    fun aTouchEndsTheRunWhileItWaitsAndContinueStartsARunOfItsOwnWithItsOwnInput() {
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        val model = HeldModel(ScriptedModel(listOf(onIt, fail)))
        TypedTests.prepare(model)
        TypedTests.send(compose, "Look at the fixture")
        check(VoiceTests.waitUntil(30_000) { model.calls == 1 && !TypedTests.screenInFront(screen) }) { "The goal did not start on the fixture" }
        conversations.touched()
        check(VoiceTests.waitUntil(15_000) { conversations.view.value.goal == GoalPhase.INTERRUPTED }) { "The touch did not interrupt the goal" }
        model.release()

        TypedTests.bringScreen(screen, compose)
        compose.onNodeWithText(TypedTests.text(R.string.conversation_continue)).performClick()
        check(VoiceTests.waitUntil(30_000) { model.calls == 2 }) { "The goal did not go on" }
        model.release()
        check(VoiceTests.waitUntil(30_000) { conversations.view.value.goal == null }) { "The goal did not end" }

        val id = checkNotNull(conversations.view.value.id)
        val events = transcript(id)
        val starts = events.filter { it.kind == EventKind.RUN_STARTED }
        assertEquals(listOf(RunCause.COMMAND, RunCause.RESUME_INTERRUPTION), starts.map { it.summary!!.cause })
        val first = events.filter { it.runId == starts[0].runId }
        assertEquals(EndReason.INTERRUPTED, first.last().summary!!.end)
        // Every request of the interrupted run got its response or failed: no step waits for ever.
        assertEquals(
            first.count { it.kind == EventKind.REQUEST_SENT },
            first.count { it.kind == EventKind.RESPONSE_RECEIVED } + first.count { it.kind == EventKind.REQUEST_FAILED },
        )
        val second = events.filter { it.runId == starts[1].runId }
        val input = (event(id, second.single { it.kind == EventKind.RUN_INPUT }.seq) as TranscriptEvent.Run).event as TurnEvent.RunInput
        assertTrue(input.parts.single { it.kind == InputPartKind.TASK }.text.startsWith("The owner's goal:"))
        assertTrue(events.indexOfFirst { it.runId == starts[1].runId } > events.indexOfLast { it.runId == starts[0].runId })
        assertEquals(EndReason.FAILED_BY_MODEL, second.last().summary!!.end)
    }
}
```

- [ ] **Step 5: Run the device tests that the plan touches on kestrel-api37**

The controller holds the emulator's lock. Each run installs this build, which keeps the data; Kestrel's database is at version 5 since Task 5. The packages `dev.kestrel.app.conversation` and `dev.kestrel.app.agent` run every goal through the run's new events and the engine's new writes; `ConversationHooksTest` the hook's error.

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.package=dev.kestrel.app.conversation'; "conversation exit: $LASTEXITCODE"; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.package=dev.kestrel.app.agent'; "agent exit: $LASTEXITCODE"; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.debug.ConversationHooksTest,dev.kestrel.app.AppGraphTest'; "hooks exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: three BUILD SUCCESSFUL runs, `conversation exit: 0`, `agent exit: 0` and `hooks exit: 0`; `dev.kestrel.app.conversation` 49 tests (46 at `586ef583`, `RoomTranscriptArchiveTest` 1 and `TranscriptEventsTest` 2), `dev.kestrel.app.agent` 24 tests and the two classes 12 tests, none failed, with the skips that each class's own rules make as before (`ConversationSearchSpeedTest`, which runs only with its argument, and the agent's tests that run only by hand); each run's script reports no change of Kestrel's install, of the Google accounts or of Kestrel's profiles. A failure: stop and report it with its class and test names only.

- [ ] **Step 6: Run the dry suites on kestrel-api37, the restart's transcript among them**

The controller holds the emulator's lock. The dry suite and the multi-turn tasks run with the scripted model, as at `586ef583`; `resume-after-death` ends Kestrel's process during its goal and now also checks the transcript after its end. `scripts\eval.ps1` compares the owner's data before and after by itself.

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\eval.ps1 run --device emulator-5554 --task resume-after-death --dry-run; "resume exit: $LASTEXITCODE"; scripts\eval.ps1 suite --device emulator-5554; "suite exit: $LASTEXITCODE"; scripts\eval.ps1 suite --device emulator-5554 --multi-turn; "multi-turn exit: $LASTEXITCODE"`
Expected: `resume exit: 0`, `suite exit: 0` and `multi-turn exit: 0`; every task passes, as at `586ef583` (the dry suite unchanged), `resume-after-death` with its new transcript check; no run is refused for the owner's data. An exit of 4 or 5 is the emulator's health (`scripts\eval.ps1`'s header): run `scripts\cold-boot.ps1 -Serial emulator-5554` and the step again.

- [ ] **Step 7: Run CI's checks**

Run: `scripts\gradle.ps1 :build-logic:convention:check :repositories:check check kestrelAudit; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: BUILD SUCCESSFUL and `exit: 0`: every JVM test with "Counts at the end of plan 8A", lint on every module, and the build-time audit, which finds no new network class and no new library.

- [ ] **Step 8: Write the result into the spec, and commit**

In `docs/superpowers/specs/2026-11-12-kestrel-design.md`, replace:

```text

## 20. Risks and open questions
```

with:

```text
- **The transcript's events (plan 8A of sub-project 8).** Every task run gives the conversation its events as they happen: its start and its input, from which the first request after the system prompt is rebuilt, each request and its response with the response's usage counted once, each request that got no response, each safety decision with the owner's answer, each result as the request carried it, Kestrel's own messages to the model (steering, the screen after a pause and the re-prompt), and its end. A routine's run has no input, and its failure hands over to the agent's own run. The model's fields are redacted before an event leaves the run, an escaped value as the model meant it. The conversation stores the events with its records' lines in the table `turn_events` of database version 5, numbered without a gap per conversation, encrypted under the conversations' key, within 256 KB per event and 32 MB per conversation, and its foreign key takes them with their conversation in every deletion. Version 5 has been on kestrel-api37 with the owner's data since plan 8A's Task 5. The JVM tests, the migrations from 4 and from 2 to 5, the device tests of the store, the encrypted adapter, a typed goal and a touch that interrupts one, and the dry suite with `resume-after-death`'s transcript after a real end of Kestrel's process passed on kestrel-api37.

## 20. Risks and open questions
```

The replaced text is the blank line and the heading, which the spec holds once.

```powershell
git add app/src/debug/kotlin/dev/kestrel/app/debug/ConversationHooks.kt app/src/debug/kotlin/dev/kestrel/app/debug/ConversationHookAnswers.kt app/src/testDebug/kotlin/dev/kestrel/app/debug/ConversationHookAnswersTest.kt app/src/androidTest/kotlin/dev/kestrel/app/debug/ConversationHooksTest.kt app/src/androidTest/kotlin/dev/kestrel/app/conversation/TranscriptEventsTest.kt scripts/hook.ps1 scripts/tests/Hook.Tests.ps1 tools/eval/src/main/kotlin/dev/kestrel/eval/hook/Hooks.kt tools/eval/src/main/kotlin/dev/kestrel/eval/task/ConversationSteps.kt tools/eval/src/main/kotlin/dev/kestrel/eval/task/ConversationTasks.kt tools/eval/src/test/kotlin/dev/kestrel/eval/task/ConversationStepsTest.kt tools/eval/src/test/kotlin/dev/kestrel/eval/task/FakeConversation.kt tools/eval/src/test/kotlin/dev/kestrel/eval/task/ConversationTasksTest.kt docs/superpowers/specs/2026-11-12-kestrel-design.md
git commit -m "test: the transcript on kestrel-api37 through a typed goal and an interrupted one, and resume-after-death checks it after a real restart through the hook transcript-check; spec 19.1; :app +1, device +2, :tools:eval +1 (plan 8A)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Counts at the end of plan 8A

| Source set | At `586ef583` | At the end | By task |
|---|---|---|---|
| `:core:providers` | 456 | 461 | Task 1 + 5 |
| `:core:agent` | 377 | 405 | Task 2 + 13 (8, and 5 of its review's fixes), Task 6 + 15 |
| `:core:conversation` | 319 | 342 | Task 4 + 13, Task 5 + 8, Task 6 + 2 |
| `:core:privacy` JVM | 112 | measured after Task 3's review fixes | Task 3 + 6 at `b112d8af`, and its fixes |
| `:core:privacy` device | 39 | measured after Task 3's review fixes | Task 3 + 6 at `b112d8af`, and its fixes (more device tests) |
| `:app` JVM | 960 | 961 | Task 7 + 1 |
| `:app` device | 524 | 528 | Task 5 + 2, Task 7 + 2 |
| `:tools:eval` | 389 | 390 | Task 7 + 1 |
| Pester (PowerShell 7) | 680 | 680 | Task 7 changes one expectation |

The other modules do not change: `:core:commands` 187, `:core:datatools` 35 (device 8), `:core:perception` 13, `:core:safety` 165, `:core:screen` 116, `:core:screen-model` 28, `:core:voice` 185 (device 1), `:tools:catalog-sync` 9, `build-logic:convention` 55. Plans 8B and 8C start from these counts, with whatever plan 8G adds beside them; where 8G changes a count of this table (`:app` above all), the controller's measurements at each task's start (see "Before you start") give the real numbers.

## Left open

- **The screen** of the transcript, the model picker and the model choice per conversation are plan 8B's; `GuidanceArrived`, the standing block and the references of `RunInput` are plan 8C's (see "Not in this plan").
- **The A71's database** moves to version 5 at the first install of a build with this plan's Task 3 there (AGENTS.md); the A71's checks of sub-project 8 wait for its return (main spec 18.8).
- **Version 6** is plan 8C's; design 9.2's index on (`open`, `last_millis`, `id`) of `conversations` still waits for its measurement on the A71.

## Self-review

**Spec 22.2.2, every point.** Identities: the random `runId` with its kind and cause (`RunStarted`, Task 2 and Task 6), the request's number per run, the provider's call id or Kestrel's own `routine-<step>`, and rows identified by their run and event, never by a step alone (`TurnEventsTest`, `RoutineReplayTest`). Every event of the list, with `MessageSent` and `RequestFailed` added and `GuidanceArrived` left to 8C (see "Changes to the design"); `OwnerLine` and `KestrelLine` as the conversation's own (`RecordEvents`). `RunInput` for every agent's run, the resumed run and the run after a routine's failure included, and the reconstruction of the first request from it alone for all three (`TurnEventsTest`, `RoutineReplayTest`, `ConversationEngineTest`). One order: `seq` per conversation in the store's transaction, across a restart (`TranscriptStoreTest`, `TurnEventArchiveStoreTest`, `KestrelDatabaseTest`, `ConversationEngineTest`). Usage once: a reply with two calls, a reply without a usable call and a request asked again each count by their own response; the sums equal the report's, the run's and the activity log's (`TurnEventsTest`, `TranscriptEventsTest`). Redaction before storing: the model's text, the reasoning summary, each string value and number of the arguments and the raw text of an unusable call, escaped values included, with the provider's history unchanged and the flag that says so (`ModelOutputTest`, `TurnEventsTest`). `toString` (`TurnEventTest`, and every new type prints only kinds, ids, lengths and counts).

**Spec 22.2.3, every point.** Version 5 with `turn_events`: the plain columns, `summary` and `details` encrypted under `kestrel.conversations` with associated data per row and column, details compressed with Deflate, (conversation, `seq`) unique (Task 3). Retention: the foreign key takes the events with every deletion: one conversation, "Delete all past conversations", the purge and "Delete history" before the key goes; continuation keeps them (`KestrelDatabaseTest`, `PrivacyStoreTest`, `ConversationEngineTest`, `RoomTranscriptArchiveTest`). Bounds: 256 KB and 64 KB per event with the reader's limit, and an event that cannot be cut kept by its summary alone, so that it never costs its batch; a summary's text at most 2,000 characters with its "…"; 32 MB per conversation with the oldest details cleared and the summaries kept; and their sentences in `TranscriptTexts` (`TranscriptCodecTest`, `TurnEventArchiveStoreTest`, `KestrelDatabaseTest`). Storing: a conversation's events only after a save of it succeeded, untried and without a counted try while its saves fail, with the next save in their order (`aFailedSaveKeepsItsEventsForTheNextSaveInTheirOrder`, and `aFailedSaveStillShowsTheStepAndTheNextStepSavesAgain` as before); one batch with the writer at a time, so that a retried batch comes before the newer events; "Delete history" drops only the events of the conversations that it deleted (`deleteHistoryKeepsTheEventsOfTheConversationThatACommandAfterItOpened`); a run's closing events never make "stop" wait (`GoalPort.lastEvents`). Never indexed, never in a records block, never exported, never in Android's log: nothing of this plan writes events anywhere but the table, and the hook answers counts only.

**Spec 22.9.4's parts for 8A.** The JVM tests of the events, the redaction and the reconstruction (Tasks 2 and 6); `:core:conversation`'s storing with `seq` as each event arrives, its survival of a process that ended mid-run, its deletion with its conversation, with "Delete all past conversations" and with "Delete history", and the retention with its continuation (Tasks 4 to 6); the migration from 4 to 5 with the real Keystore through `connected-test.ps1` (Task 3's migration tests and Task 5's install with `AppGraphTest`). The tests of `TranscriptItems`, the footer's display and the screen are plan 8B's.

**Main spec 18.8's green for 8A.** JVM tests, lint and the audit (Task 7, Step 7); the device suites that the plan touches on kestrel-api37 (Tasks 3, 5 and 7); the dry suite unchanged, with `resume-after-death`'s transcript (Task 7, Step 6); AGENTS.md's note on version 5 (Task 5, Step 9). The parts that this plan exposes are each exercised: the store by the engine and the device tests, the hook by `:tools:eval`.

**The owner's data.** Task 5's install follows plan 6D's checks (`Get-OwnerDataState`, `Compare-OwnerData`, the profile and its credential before and after, no database error, no crash); every device step checks the emulator's name and runs through the repository's scripts; no test reads a conversation of the owner's.

**Type and name consistency.** `TurnEvent` and its parts (Task 2) in `RunEvents` (Task 6), `TranscriptEvent.Run` (Task 4), the engine (Task 5) and the tests; `InputPart.context`, the one rule that joins a context's parts, in `RunInput.context` and `RunContext.of` (Task 2); the fixed words of every stored kind (`FixedWords`, `EndReasonWords` and the others of Task 2, and Task 4's `OwnerLineKind.Words`, `KestrelLineKind.Words` and `InputChannelWords`); `TurnEventDao`, `TurnEventRow`, `TurnEventArchiveStore`, `PlainTurnEvent` and `StoredTurnDetails` (Task 3) in `RoomTranscriptArchive` (Task 5); `TranscriptArchive`, `TranscriptStore`, `PendingEvent`, `EventSummary`, `EventDetails`, `EventKind` and `TurnSummary` (Task 4) in the engine (Task 5), the hook (Task 7) and the device tests; `GoalPort.event`, `GoalPort.lastEvents`, `GoalListener.event` and `GoalListener.lastEvents` (Task 5) in `RunEvents` (Task 6); the enum `RequestFailure` with its fixed words (Task 2) in `TaskRun` and `RunEvents` (Task 6); `RequestSent.shrunk` and `leftOut` (Task 2) from `Conversation.shrunkSteps` and `leftOutSteps` (Task 6); `EventDetails.TooLarge` and `TranscriptTexts.TOO_LARGE` (Task 4); `PendingEvent.order` (Task 4) in the engine (Task 5); `MemoryArchive.transcript` and `MemoryTranscript.failingAppends` (Task 4) in Task 5's tests; `RunEvents.routineCall` in `RoutineReplayer`; `TaskRun.recordEnd` in `Agent`.

**Placeholders.** None: every step names its files, its code or its exact replacements, its command and its expected output; the identity hash of `5.json` is noted when Room writes it (Task 3, Step 5).

