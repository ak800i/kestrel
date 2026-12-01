# The Transcript's Screen and the Model Picker (Plan 8B of Sub-project 8) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The conversation screen shows every command of the conversation as one turn, as VS Code Copilot's chat does (main spec 22.2): the owner's words, each task run under its heading, the run's input, one collapsed row per tool call with its number, result, status, time and cost, which expands to what the model sent, its thinking, the safety check's decision, what the model got back (the observation exactly as the request carried it) and the request's timing and cost; reading steps folded; Kestrel's words and questions between the steps; the checklist where the model first set it; the final answer as Markdown; and each turn's footer with its models, steps, working time and cost, with the conversation's total in the header. Live progress shows while a run waits for its model or acts; a question waits inline; every expanded block has Copy, marked sensitive; the window sets `FLAG_SECURE`. The list reads its summaries a page at a time and an event's details only when the owner expands it, within the spec's bounds: a conversation of 2,000 steps and a fully expanded block of 256 KB. The top bar has a model picker: Auto, or one model of any of the owner's profiles that takes tool calls, stored with the conversation; a pinned model never switches, and one that can no longer be used falls back to Auto with one line in the transcript. Nothing new leaves the phone.

**Architecture:** `:core:agent` gets `ModelChoice` (the conversation's choice) and the run's view of it (`RunChoice` on `ModelInfo`, with `CostUnit`), the pinned model's escalation rules, and four additions to the run's events for the screen: `RunStarted.choice` and `cost`, `RequestSent.name`, `RunEnded.models`, and the screenshot's bytes on `ResultSent.image`, which is `@Transient`, so that it lives only in memory. `:core:conversation` keeps the choice in the conversation's state and snapshot, gives it to each round (`RoundPlan.model`, `RoundStart.model`), resets it when a round fell back, keeps the screenshots of the running runs (`LiveScreenshots`), and gives the screen its reads: the summaries before a number (`TranscriptStore.before`), the runs' starts and ends (`runs`), and the events that it has just stored, from memory (`appended`); `TurnSummary` gains the fields that a collapsed row and a footer need. `:core:privacy`'s `TurnEventDao` gains the two queries; the database stays at version 5. `:app` resolves the choice for each round (`PinnedModels`, `AppModels`, `RoundModels`), parses Markdown with JetBrains' `markdown` library into its own blocks (`MarkdownBlocks`), maps the events to a flat list of keyed items in a plain function (`TranscriptItems`), reads them through a bounded window of pages (`TranscriptPager`) and a bounded cache of details (`DetailsCache`), and draws them in one lazy list on the conversation screen and on a past conversation's page.

**Tech Stack:** Kotlin 2.4.21 on Android (minSdk 33, target 37), Jetpack Compose (BOM 2026.09.00, Material 3), JetBrains `markdown` 0.7.18 (new, Apache-2.0), Room 2.8.5, kotlinx.serialization 1.13.0, kotlinx.coroutines 1.11.0 with `kotlinx-coroutines-test`, JUnit 4.13.2, AndroidX Test with Compose's test rule.

## The order of the plans, and the files that they share

Plans 8.0, 8A and 8G are done and pushed (`fe61e56d`). By main spec 18.8 this plan runs beside 8D and 8E, after 8C's database task; plan 8C is written beside this one and may run beside it. This plan needs only 8A and depends on none of 8C to 8F: it adds no table and no key, and draws only the kinds of event that exist at `fe61e56d`; an event of a kind that a later plan adds (8C's `GuidanceArrived`) reads as a kind that this version does not know and is left out (`EventKind.ofWire`), until its plan draws it.

What 8C touches that this plan touches too, by 8C's own scope in main spec 18.8: `ConversationActivity` and the conversation screen's menu (8C adds "Customizations"), `TurnEvent.RunInput` (8C adds the standing block and the references), `KestrelDatabase` (8C's version 6) and `AppGraph.kt`. The two plans never hold uncommitted changes to a shared file at the same time: the plan that changes it first commits it, and the other plan, before it changes the file, reads every text that it replaces there again (the check of "Before you start"). A task whose shared file shows changes that are not its own stops and asks the controller.

## The A71

The A71 is away (main spec 18.8), and no step of this plan uses it. Every device step runs on kestrel-api37.

## Global Constraints

- Package and application ID `dev.kestrel`; licence GPL-3.0-or-later. One new library, JetBrains' `markdown` (`org.jetbrains:markdown`, Apache-2.0, plain Kotlin, no network code), with its audit rule and its line in `THIRD_PARTY_NOTICES.md` (Task 5). Nothing new leaves the phone: the transcript, its screenshots and the model picker read only what is on the phone; the Markdown renderer draws no image and no HTML and fetches nothing, and a link opens only after the owner's own tap on "Open" (main spec 22.2.5, D51).
- The owner's hard rule (AGENTS.md): no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. A step that would patch a symptom at the nearest line is a fault of the plan: stop and ask the controller.
- The direction of dependencies (D50, main spec 22.10): `:core:agent` depends on none of the new code; `:core:conversation` depends on `:core:agent`; `:core:privacy` knows only bytes; `:app` wires them. No module gains a module dependency; `:app` gains the library `markdown`.
- Privacy: `toString` of every new type prints only kinds, ids, lengths and counts (main spec 13.5). No test, hook, script or report prints an event's text, a screen's text, a model's name of a local server or a value of `corpus\owner\a71-config.json`. The screenshot's bytes are never stored (`ResultSent.image` is `@Transient`), never logged and never copied; the conversation screen's window sets `FLAG_SECURE` (D35).
- The database stays at version 5: this plan adds two queries to `TurnEventDao` and no column, table or index, so Room writes no new schema file, and `core/privacy/schemas/dev.kestrel.privacy.db.KestrelDatabase/5.json` stays byte for byte as it is (Task 3 checks it). Install on kestrel-api37 only builds that contain plan 8A's Task 3 (AGENTS.md); every build of this plan does.
- Device steps on kestrel-api37 start with the emulator's exact check, written without the word throw: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }`. If it fails, or no emulator runs, start it with `scripts\start-emulator.ps1` (without `-Window`), check the serial that it prints, and use that serial. Never use the AVD `zoran`, the S23+ or the A71.
- kestrel-api37 holds the owner's own Google account and Kestrel's Copilot profile: no step uninstalls Kestrel there, clears its data, or signs an account in or out. `scripts\connected-test.ps1` and `scripts\eval.ps1` compare the accounts and the profiles themselves. The device tests of this plan make their own conversations, end every text that they type with `TypedTests`' marker, and delete them (`TypedTests.finish`); a test that reads a transcript reads only its own conversation's. The model picker's test reads the owner's profiles' model ids and prints none, pins a model only in its own conversation, and never sends a request to a provider: in a debug build every round runs on the scripted model (`RoundModels.modelOverride`).
- The controller holds `.superpowers\sdd\emulator.lock` for each task that uses the emulator. Only one Gradle build at a time: when agents run in parallel, take `H:\Code\kestrel\.superpowers\sdd\gradle.lock` before each Gradle command and do not run `scripts\gradle.ps1 --stop` beside another Gradle user; otherwise each task that builds ends with `scripts\gradle.ps1 --stop`.
- Run Gradle only through `scripts\gradle.ps1`. Install only through `scripts\install.ps1`. Run device tests only through `scripts\connected-test.ps1`, and the suites only through `scripts\eval.ps1` (dry: the scripted model; no `--live` in this plan). No step places a call or answers "yes, call". This plan changes no script.
- The JVM tests run on CI's Ubuntu too: no JVM test needs Windows, a device or a network, none depends on the machine's time zone, and none measures the wall clock: every wait is a condition, and every time is a value that the test gives. The repository uses LF line endings, and every new file ends with one.
- The gate compiles every device-test source set (`checkBuildsDeviceTests`, since plan 8G's fix round), so every task that changes a type that a device test uses changes that test in the same task, and its `check` runs before its commit.
- This plan is `docs/superpowers/plans/2026-12-01-sp8b-transcript-screen.md`. A plan is frozen once committed; a later difference goes into `.superpowers/sdd/progress.md`, under "## Plan 8B".
- Every commit adds its files by their paths and its message ends with the line `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`. Never push, amend or rebase.

Code comments name this plan "plan 8B" and the sections of the main spec "spec 22.2.4" and so on; the design of sub-project 7 is "design 10.1 of sub-project 7".

## Before you start

- **The base.** `sp3` at `fe61e56d` or a later commit that holds no change of this plan's files; the worktree is `H:\Code\kestrel-sp3`. Before each task, check that every text that the task replaces exists, and exists once, in its file as the earlier tasks left it, and run `git status --short`. The worktree may hold other agents' uncommitted files: if a file that the task changes shows changes that are not the task's own, stop and ask the controller.
- **The counts at `fe61e56d`**, by the `@Test` annotations of each source set at the commit (`git grep -c "@Test\b" fe61e56d -- <source set>`, so that another agent's uncommitted tests do not count), and Pester's discovery in PowerShell 7 (`Invoke-Pester` with `Run.SkipRun`):

| Source set | Count at `fe61e56d` | Named below |
|---|---|---|
| `:app` JVM (`app/src/test` 887 + `app/src/testDebug` 123) | 1,010 | A₀ |
| `:app` device (`app/src/androidTest`) | 539 | AD₀ |
| `:core:agent` | 408 | G₀ |
| `:core:conversation` | 356 | C₀ |
| `:core:privacy` JVM | 119 | P₀ |
| `:core:privacy` device | 47 | PD₀ |
| `:core:providers` | 463 | R₀ |
| Pester (`scripts\tests`, PowerShell 7) | 685 | unchanged |
| Unchanged by this plan | `:tools:eval` 391, `:core:commands` 193, `:core:datatools` 35 (device 8), `:core:perception` 13, `:core:safety` 167, `:core:screen` 117, `:core:screen-model` 28, `:core:voice` 185 (device 1), `:tools:catalog-sync` 9, `build-logic:convention` 55 | |

  The test classes that this plan extends have these counts at `fe61e56d`: `LimitsTest` 12, `StepResultTest` 4, `TurnEventsTest` 14, `TurnEventTest` 7; `ConversationMachineTest` 42, `ConversationEngineTest` 75, `GoalRunnerTest` 30, `ModelTest` 6, `TranscriptCodecTest` 9, `TranscriptStoreTest` 5; `TurnEventArchiveStoreTest` 7, `KestrelDatabaseTest` 19; `ProfileClientTest` 17; `RoundModelsTest` 2, `VoiceChannelTest` 19, `TextChannelTest` 10, `TranscriptTest` 3 (deleted by Task 8), `ConversationScreenRulesTest` 9; `ConversationViewsTest` 8, `PastConversationsTest` 2, `RoomTranscriptArchiveTest` 1. The `:app` device package `dev.kestrel.app.conversation` holds 49 tests at `fe61e56d`.

  The controller measures A₀, G₀, C₀, P₀ and R₀ again with Gradle at the start of Task 1 and gives them in each brief: `scripts\gradle.ps1 :core:providers:test :core:agent:test :core:conversation:test :core:privacy:testDebugUnitTest :app:testDebugUnitTest`, then `foreach ($dir in 'core\providers\build\test-results\test', 'core\agent\build\test-results\test', 'core\conversation\build\test-results\test', 'core\privacy\build\test-results\testDebugUnitTest', 'app\build\test-results\testDebugUnitTest') { $n = 0; Get-ChildItem $dir -Filter *.xml | ForEach-Object { $n += [int]([xml](Get-Content $_.FullName -Raw)).testsuite.tests }; "$dir $n" }`, then `scripts\gradle.ps1 --stop`. Each task gives its counts as "N + k", where N is the count before the task; another plan's commits beside this one may raise N, and only a difference that neither plan explains is a cause to stop and ask the controller.
- Tasks 3, 8 and 9 use kestrel-api37. Each `:app` connected test installs the newest build, which keeps the data.
- In PowerShell, quote a Gradle property, as in `'-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.privacy.KestrelDatabaseTest'`: unquoted, PowerShell splits it at the dots.

## Not in this plan

- **The run's references and the standing block** (plan 8C): the input row shows the parts that `RunInput` holds at `fe61e56d`; "Used 2 instructions, 3 memory entries" and the tap that opens a reference in the Customizations screen come with 8C's `RunInput` fields, and so does `GuidanceArrived`'s row ("Telegram's instructions arrived"), the Customizations window's `FLAG_SECURE` and the menu's "Customizations".
- **Suggestions** of the learning loop below a turn (plan 8H) and the skills that `/` lists (plan 8F).
- **The A71**, which is away (see above).

## Changes to the design that this plan makes

- **The pages are Kestrel's own window over the store, not Room's `PagingSource` (main spec 22.2.4).** The spec says that the list reads its summaries in pages of 100 "(Room's paging)". The summaries are encrypted, so a page is read and decrypted through `TranscriptStore`, and the screen's items fold several events into one row and need the turn's runs, which a page of Room's paging cannot see. So `TranscriptPager` keeps a window of at most 5 pages of 100 summaries from the store, loads the page before or after it as the list nears an edge, drops the page at the other edge, and takes the newest events from memory as the store gives them (`TranscriptStore.appended`); a gap between what it holds and what came is read from the store. The turn's footers and the conversation's total read the runs' starts and ends (`TranscriptStore.runs`: one or two rows per run), never every event. No library is added for paging.
- **A chunk is at most 40 lines and 4,000 characters (main spec 22.2.4).** A single line of 256 KB, such as JSON on one line, would otherwise be one huge `Text`; a line longer than 4,000 characters is cut into pieces of 4,000. A model's text longer than 4,000 characters is drawn as such chunks in the monospace style, not as Markdown, so that no Markdown item is larger than a chunk.
- **A confirmation is answered only on its card over the app (main spec 22.2.4).** The spec lists "Confirm and Cancel" among the inline buttons. Since plan 7F, the conversation screen's copy of a confirmation's card says "Show the app" instead, because a confirmation acts on the app at once and only the card over that app answers it (design 12.2 and 12.3 of sub-project 7); a hand-over and a pick also stay with the app. The inline card keeps that rule: it is the screen's copy of the card, drawn as the transcript's last item instead of above the field, and it answers through `CardDesk` as before.
- **A step row's time is the reply's latency plus the action's time.** The spec's example row shows one time (`… · 2.1 s · 0.3 credits`); the row shows the time that its step took, from the request to the end of its action. The expanded row shows both parts and when the model was asked.
- **"When it was shrunk" is said by each request (main spec 22.2.1).** The spec says that the screen shows a later step's observation as it was first sent and says when it was shrunk. Each request names the steps that it carried shrunk (`RequestSent.shrunk`, plan 8A), so each expanded step row says, in its timing block, which earlier steps its request carried as their one-line summaries and how many it left out; the observation of every step is the one that was first sent (`ResultSent.body`).
- **Kestrel's own messages to the model are rows (main spec 22.2.1).** The spec's list of a turn's parts has no place for `MessageSent` (plan 8A). Each is a small row ("Kestrel told the model what you added", "… the screen after the pause", "… to try again"), which expands to the message as the model got it, so that every message of the run can be explained from the transcript.
- **The footer follows the turn's final answer.** A turn's runs end before its final answer, so its footer (item 8 of main spec 22.2.1) stands right after the answer's line; a turn without an answer yet (a held goal) shows its footer once it has one. The footers and the header add each cost by its unit: AI Credits for Copilot, US dollars for a provider with prices, and tokens for a subscription that counts no credits (main spec 10.6), so that a conversation with a pinned model of another profile shows both.
- **A pinned model has the versatile model's rules from its first step (main spec 22.2.6).** The run keeps the lightweight role for its requests, because the pinned profile's two roles hold the same model, and the escalation treats it as the last model it can reach: 3 steps without progress ask "I'm not getting anywhere. Should I keep trying?", and 3 invalid calls end the task. In a debug build the round's model is the scripted one (`RoundModels.modelOverride`), and the choice still sets the run's rules and its `RunStarted.choice`, so that the device tests exercise the choice without a provider.
- **The choice of a conversation that is not open yet.** The picker works on an empty screen too: the choice then waits in the conversation's state and the next conversation takes it, as it takes the Safety page's test mode; a conversation that closes leaves Auto behind.
- **A choice counts from the conversation's next round (main spec 22.2.6).** The spec says that the choice "counts from the next command". A held goal that goes on runs a new round of the same command, and that round takes the choice as the owner left it, also one that he changed while the goal was held; a running round never changes. Task 9 writes this into 22.2.6.
- **A step row's key is its step's own (main spec 22.2.4).** The spec builds every key from the conversation's `seq`. A step's rows stand at its first event in the window, which changes when its request leaves or enters the window at a page's edge, so a key from that `seq` would lose the row's expanded state. A step row's key is its run and its request with its call's index (`<run>/r3/0`; a routine's step, which has no request, its run and its call); a line's key is still its `seq`. Task 9 writes this into 22.2.4.
- **The cache keeps the rows on the screen (main spec 22.2.4).** The cache of 16 events or 4 MB takes the least recently used first, but never the details of the rows that are on the screen, which the list names to it; so a screen with more than 16 open events never leaves a row on "Loading…". Task 9 writes this into 22.2.4.
- **A question below the list (main spec 22.2.4).** The open question's card is the transcript's last item while the window holds the conversation's end; while the owner reads older pages, or while the first page loads, it stands below the list, because while the screen is in front the card is not on the overlay. Task 9 writes this into 22.2.4.
- **Conversations from before plan 8A.** A command whose record has no events (it was stored before plan 8A's Task 5) is drawn from its record's lines, as before; every command from the conversation's first event on is drawn from its events.

## Amendment of 2026-12-01 (the review fixes of Tasks 1 to 8, `2beeecbb..a1e11f2f`)

Tasks 1 to 8 are built on `sp3`, with Task 5's fixes `24a2c1b5` and `1129a9b5`. The fix round of the reviews of Tasks 1 to 8 is `2beeecbb` (Task 1), `cd1166cf` (Tasks 2, 3 and 6's I1), `d9f0b6ef` (Task 4), `e2fd64c5` (the controller's decision on Task 5's questions), `a1e11f2f` and `497429a4` (Tasks 6 to 8), and this amendment. Tasks 1 to 8's steps stay as they were carried out; this amendment records how the fixes change the plan's behaviour, its Task 9 and its counts. Main spec 22.2.1, 22.2.2, 22.2.4 and 22.2.5 hold the behaviour from this amendment's commit on. Each change:

- **Task 1.** `ResultSent`'s equality and hash are its stored form: `image` takes no part in them, so an event read back from the store equals the one in memory (`TurnEventsTest`). `StepResult` builds the result line's prefix and the pattern that `words` removes from one pair of constants. `RunEvents.kt` and `TaskRun.kt` put the `kotlinx.*` imports before `java.*` again.
- **Every run gets its end (Task 6's I1, the controller's decision).** A run's closing events (`GoalPort.lastEvents`) reach its conversation also when they come after it closed or was left by a switch: the engine queues every run event in its own conversation, and the store leaves out those of a conversation that a deletion took, as before. A run that the end of Kestrel's process cut gets, when its conversation is restored at the next start (`ConversationEngine.restore`, before the conversation is loaded) or continued (the writer, right after the switch's transaction), a `RunEnded` with the end `interrupted` (`EndReason.INTERRUPTED`) and the totals that its stored summaries know (`InterruptedRun`: its requests, the distinct steps of its results, its replies' and actions' times as its working time, the time from its first event to its last, its credits, its tokens and its models), after the conversation's newest event (`TranscriptStore.closeUnfinished`). The runs that this process started and has not ended (`liveRuns`, which the loop keeps) are never closed so. It reads the runs' starts and ends and each cut run's summaries through a new read, `TranscriptArchive.ofRun` (`TurnEventDao.ofRun`, a query on the plain columns; database version 5 unchanged). The screen draws such a run as interrupted (`TranscriptWords.INTERRUPTED`), and its footer counts its known cost. `resume-after-death`'s transcript check reads `ended = 2`: the cut run's interrupted end and the resumed run's own.
- **Task 2.** `LiveScreenshots` keeps each image with its conversation: a run's end lets go of its images whichever conversation is open (`ended`), and the engine's close of a conversation, also by a switch or "Delete history", lets go of all of that conversation's (`closed`); only the open conversation's results keep theirs. `ConversationEvent.ModelFellBack` names its conversation and resets the pin only in it, and only while the pin is the choice. A choice that the owner makes while a local request or a switch runs is kept in `LocalRun.chosen`, and the conversation that the switch opens takes it instead of its stored choice and saves it; a restore runs before any input, so no choice comes during it.
- **Task 3.** `TurnEventArchiveStore` has one decrypting read of summaries for `page`, `before`, `ofKinds` and `ofRun`; its test's fake DAO has one row mapping; `anAppendGivesItsStoredSummariesFromMemory` compares every field of each summary, with a run's event of its own command and run.
- **Task 4.** The debug hook's lightweight model takes the owner's switches only of a role that is that model (`PinnedModels.profileModel`), in the client's roles and in `ModelInfos.of`. `AppModels.select` chooses the round's client (the pin's profile's client with the pin's roles, or the default client with the run's choice), tested on the JVM (`AppModelsTest`). `RoundModels.kt` and its test end with a line feed.
- **The model's questions (Task 5, the controller's decision).** A question's text, spoken form and choices take the channels' one rule for words (`ChannelQuestion.words` beside `ChannelOutput.words`): no card, no transcript line and no speech shows or says the model's Markdown marks.
- **Task 6.** A request without a response in a run that has ended is a failed row, "The model did not answer"; a waiting row's description says "Waiting for the model" once. The expansion of a step row is built only where the row is drawn, so a row inside a collapsed fold reads no details. One bound, `Chunks.CHARS`, for every Markdown item: Kestrel's words and a final answer longer than 4,000 characters are drawn as plain chunks too (`MARKDOWN_CHARS` is gone). Kestrel's question is its own item, `KestrelQuestion`, drawn without the marks. The Markdown is parsed where the items are built, off the main thread (`MarkdownText`, which `KestrelWords`, `Answer` and `ModelText` carry). `TranscriptPage.wanted` and `cardShown` are gone (no code reads them). The test `aReplyWithTwoCalls…` no longer claims the footer's sum, and the edges' test checks the edges alone. Step 4's "+ 19" and its commit message were a slip: the Counts line's + 22 holds.
- **Task 7.** A read that throws never crashes the app: `DetailsCache` and `TranscriptPager` report it by its class (`AppGraph.report`). The cache keeps the event's failure (`HeldDetails.failed`), its row says so instead of "Loading…", and it is read again once its row has left the screen and comes back. The pager keeps its window; a failed first read says so (`TranscriptWindow.failed`, "Kestrel couldn't read this conversation's transcript.") and is tried again with the next events. The pager starts when it is made (`start()` is gone). A gap between the window and what came is read from the newest page back, at most a window, and a gap longer than a window leaves the newest events alone with every run read again. The cache's test proves the read's dispatcher.
- **Task 8.** The list follows the newest item only while the items before held the conversation's end (`TranscriptList`'s `atConversationEnd`), so the last page after the window never moves the item that the owner was reading. The open question's card is drawn inline, as the list's last item, only while that item is wholly between the list's edges (`TranscriptList` returns whether it draws it); otherwise the item keeps its place empty at the card's height and the pane puts the card below the list, so that a scroll, the keyboard over the list's end or the first page's load never leaves a cut card or two cards, and the layout never swings between the two (`497429a4`, after `QuestionFlowTest` on kestrel-api37 found a card cut by the keyboard). The actions are remembered, `contentType` is the item's class, the About page's briefing is built off the main thread, and a link's address is never in the saved state. A past conversation's page keeps its body and its transcript in the screen's view model (`PastPage`), read once when it opens and closed when it goes, never in composition. The picker reads its models when the screen's model starts, whenever the choice becomes a pinned model, and when it opens, one read at a time. `ConversationViewsTest` adds the last page's test and `TranscriptPaneTest` the card's place.
- **Task 9, Step 5.** 22.2.4's cache sentence and its bullet "Questions and confirmations inline" already read their final texts, which this amendment's commit wrote with the rules above: Step 5 does not replace them. Its replacement of "Paged summaries" adds, before "(plan 8B)": "; a gap between the window and what came is read from the newest page back, at most a window, a read that fails keeps the window, and the list follows the newest item only while the window holds the conversation's end". Its section-19 bullet adds, after "a command from before plan 8A is drawn from its record": ", and a run that a restart cut ends as interrupted with its known cost".
- **Task 9, Step 2.** `dev.kestrel.app.conversation` holds 60 tests: 54 after Task 8 and this round (`ConversationViewsTest` + 1, `TranscriptPaneTest` 1), and `TranscriptScreenTest` 6.
- **The counts.** `:core:agent` 415 (Task 1's fix changes a test and adds none), `:core:conversation` 374 (C₀ + 18: the tasks' 13 and this round's 5), `:core:privacy` JVM 120 and device 48 (a read added to two tests), `:app` JVM 1,075 (the tasks' 1,056, Task 5's fixes + 8 and this round's + 11), `:app` device 550 after Task 9 (Task 8's 542, this round's + 2 and Task 9's + 6), `:tools:eval` 391.

## Amendment of 2026-12-01, second (the whole-plan review's fixes, `7cd84a64..7e3fa8e7`)

The review of plan 8B as a whole (`fe61e56d..b5eed06e`) found 1 Important and 8 Minor findings. The fix round is `7cd84a64` (M1), `8d955524` (M2), `e310d2d3` (M6), `ba878656` (M3), `90b1ad84` (M4), `e217c354` (M5) and `7e3fa8e7` (I1 and M7), and this amendment records how the fixes change the plan's behaviour and its counts. Main spec 22.2.1, 22.2.4 and 22.2.6 hold the behaviour from this amendment's commit on. Each change:

- **"Reply…" puts the keyboard up each time (I1).** Before, every "Reply…" only asked for the field's focus, so after the owner had typed a command and closed the keyboard with Back, the field kept its focus and "Reply…" showed no keyboard; and the overlay's question was a state that nothing cleared, so a second "Reply…" for the same question did nothing. Now `ConversationScreen` owns its field and one function that focuses it and shows the keyboard (`FieldFocus.raiseKeyboard`: `FocusRequester.requestFocus()`, then `LocalSoftwareKeyboardController.show()`). Every "Reply…" calls only that function: the card in the transcript and the card below the list call it directly, and the card over an app and the card on the past conversations' pages make a one-shot request (`ConversationScreenViewModel.replyRequest`, a new `ReplyRequest` for each tap). `ConversationApp` closes the past pages for a request whose question is open and drops one whose question is not; the screen raises the keyboard once and clears the request (`replied`). The past pages' `replyField` flag, the two effects and `ConversationApp`'s `replyTo` are gone. A screen that Android makes again, as after a rotation, keeps the field's focus and its keyboard: `FieldFocus` saves whether the owner left the field focused, counting a loss of focus only while the screen is resumed, because Android takes the focus away as it takes the screen down. Device tests: `TranscriptScreenTest.aSixStepGoalsQuestion…` closes the keyboard after the command, taps the inline "Reply…" and waits for the keyboard; its card now always stands inline there, so its matcher no longer accepts the card below the list. `QuestionFlowTest.eachReplyOnTheOverlaysCard…` (new) taps the overlay's "Reply…" twice for one question, with Back and a return to the app between the two taps, and the keyboard is up each time. `QuestionFlowTest.replyOnATypedQuestionsCard…` checks the keyboard after the screen is made again too. `ScreenKeyboard` now holds the keyboard helpers (`shown`, `close`, `awaitShown`) that `TranscriptScreenTest` held.
- **One rule for a pin (M1).** `AppModels.resolve` is the one rule of how a choice resolves: a pin holds only while its profile has a client. `select` (a release build's round) and `runChoice` (the choice that a debug build's installed model takes) both use it, so a pin whose profile has no client is `FELL_BACK` in both builds. `AppModelsTest` + 1.
- **The screenshots' budget (M2).** `LiveScreenshots` keeps at most 16 MB of images together (`MAX_BYTES`), the oldest going first, and keeps no image that is larger than the budget; a row whose image went says "Screenshot sent". `LiveScreenshotsTest` + 1.
- **Markdown once per text (M3).** `MarkdownTexts`, one for each `OpenTranscript`, keeps the parsed Markdown of the texts used most recently, at most a million characters, and every build of the items takes its `MarkdownText` from it (`TranscriptSource.markdown`). So an arriving event, a detail that loads or a toggle parses only the new texts. `MarkdownTextsTest` 3, `TranscriptItemsTest` + 1.
- **The card in one place in every frame (M4).** `CardSlot` always measures the card at its place in the list and places it only while the card is wholly on the screen. Otherwise nothing of it is placed, so nothing of it is drawn, touched or read there (its semantics are cleared), and the pane shows the card below the list. The place keeps the card's own height without a remembered height or a spacer, and the card never stands in both places, also not in the frame in which its item first comes. `TranscriptPaneTest` + 1, which steps the frames one by one.
- **A failed read of the picker's models (M5).** `PickerReads` reads the models in the view model's scope, one read at a time. A read that fails is reported by its class, keeps the models of the last read with `PickerChoices.failed`, and the picker's menu says "Kestrel couldn't read the models. Open the picker again to try again." (`model_picker_failed`); it never ends the app. `PickerReadsTest` 2, `ConversationViewsTest` + 1.
- **The runs' lifecycle in its own class (M6).** `RunLifecycle` (`core/conversation/…/transcript/`) holds the runs that this process runs, their screenshots (`LiveScreenshots`) and the closing of the runs that a restart cut (`closeCut`). The engine gives it the runs' events and the closes, and asks it for `running()` and `image`. `ConversationEngine.kt` shrinks from 1,347 to 1,323 lines. `RunLifecycleTest` 5.
- **The observation exactly as the model got it (M7).** `aSixStepGoalsQuestion…` reads the first step's stored `ResultSent`, checks that the model's requests hold its `line` and `body` as one text, and checks every chunk of the expanded observation against that text.
- **Spec 22.2.4's retry sentence (M8)** now says what `DetailsCache` does: a failed read is read again once its row has left the screen and comes back, by a collapse and an expansion or by a scroll.
- **The counts.** `:core:conversation` 380 (+ 6), `:app` JVM 1,082 (+ 7), `:app` device 553 after Task 9 (+ 3), and the package `dev.kestrel.app.conversation` 63.
## File structure

| File | Responsibility |
|---|---|
| `core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelChoice.kt` (new), `port/ModelPort.kt`, `transcript/TurnEvent.kt`, `loop/Limits.kt`, `loop/RunEvents.kt`, `loop/TaskRun.kt`, `loop/StepResult.kt`, their tests | Task 1: the choice, the pinned model's rules, and the events' additions for the screen |
| `core/conversation/src/main/kotlin/dev/kestrel/conversation/machine/ConversationState.kt`, `machine/ConversationEvent.kt`, `machine/ConversationMachine.kt`, `model/ConversationSnapshot.kt`, `engine/ConversationEngine.kt`, `engine/ConversationView.kt`, `goal/GoalEnvironment.kt`, `goal/GoalRequests.kt`, `goal/GoalRunner.kt`, `goal/RunningGoal.kt`, `transcript/LiveScreenshots.kt` (new), `testFixtures/…/FakeGoalEnvironment.kt`, their tests | Task 2: the choice per conversation, its fallback, and the running runs' screenshots |
| `core/conversation/…/transcript/TurnSummary.kt`, `TranscriptCodec.kt`, `TranscriptArchive.kt`, `TranscriptStore.kt`, `testFixtures/…/MemoryTranscript.kt`, `core/privacy/…/db/TurnEventRow.kt`, `conversations/TurnEventArchiveStore.kt`, `app/…/conversation/RoomTranscriptArchive.kt`, their tests | Task 3: the transcript's reads for the screen |
| `core/providers/…/client/ProfileClient.kt`, `app/…/agent/PinnedModels.kt` (new), `agent/AppModels.kt`, `agent/AppModelPort.kt` (`ModelInfos`), `agent/RoundModels.kt`, `agent/AppGoalEnvironment.kt`, `AppGraph.kt`, their tests | Task 4: the picker's choices and each round's model |
| `gradle/libs.versions.toml`, `app/build.gradle.kts`, `audit/rules.txt`, `THIRD_PARTY_NOTICES.md`, `app/…/conversation/markdown/MarkdownBlocks.kt` (new), `markdown/MarkdownViews.kt` (new), `conversation/VoiceChannel.kt`, `conversation/TextChannel.kt`, their tests | Task 5: Markdown |
| `app/…/conversation/screen/TranscriptItem.kt` (new), `TranscriptItems.kt` (new), `TranscriptWords.kt` (new), `Chunks.kt` (new), `ExpandedKeys.kt` (new), their tests | Task 6: the items |
| `app/…/conversation/screen/TranscriptPager.kt` (new), `DetailsCache.kt` (new), their tests | Task 7: the window of pages and the cache of details |
| `app/…/conversation/screen/` (`ConversationActivity.kt`, `ConversationApp.kt`, `ConversationScreenRules.kt`, `ConversationScreenViewModel.kt`, `ConversationViews.kt`, `PastConversations.kt`, `PastViews.kt`, `ScreenGuard.kt`, `TranscriptViews.kt`, `ModelPicker.kt` (new), `EdgeWatch.kt` (new), `OpenTranscript.kt` (new), `SensitiveClip.kt` (new), `Transcript.kt` deleted), `app/…/settings/AboutPage.kt`, `settings/SettingsApp.kt`, `settings/ModelBriefing.kt` (new), `res/values/strings_conversation.xml`, `res/values/strings.xml`, their tests | Task 8: the screen |
| `app/src/androidTest/kotlin/dev/kestrel/app/conversation/TranscriptScreenTest.kt` (new), main spec 22.2.4 and 19.1 | Task 9: the device tests, the spec and the gate |

---

### Task 1: The model choice, the pinned model's rules, and the run's events for the screen

**Files:**
- Create: `core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelChoice.kt`
- Modify: `core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelPort.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/Limits.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/RunEvents.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt`, `core/agent/src/main/kotlin/dev/kestrel/agent/loop/StepResult.kt`
- Test: `core/agent/src/test/kotlin/dev/kestrel/agent/loop/LimitsTest.kt`, `core/agent/src/test/kotlin/dev/kestrel/agent/TurnEventsTest.kt`, `core/agent/src/test/kotlin/dev/kestrel/agent/transcript/TurnEventTest.kt`, `core/agent/src/test/kotlin/dev/kestrel/agent/loop/StepResultTest.kt`

**Interfaces:**
- Consumes: `TurnEvent`, `RunEvents`, `Escalation` and `ModelInfo` as they are at `fe61e56d`.
- Produces: `ModelChoice` (`Auto`, `Pinned(profileId, modelId)`, serializable by the type names `auto` and `pinned`); `RunChoice` (`AUTO`, `PINNED`, `FELL_BACK`; words `auto`, `pinned`, `fell-back`) and `CostUnit` (`CREDITS`, `DOLLARS`, `TOKENS`; words `credits`, `dollars`, `tokens`) in `dev.kestrel.agent.transcript`; `ModelInfo.choice: RunChoice = AUTO`, `ModelInfo.subscription: Boolean = false` and `ModelInfo.cost: CostUnit`; `TurnEvent.RunStarted.choice` and `cost`, `TurnEvent.RequestSent.name: String?`, `TurnEvent.RunEnded.models: List<String>` and `TurnEvent.ResultSent.image: Part.Image?` (`@Transient`), each with a default, so that the events that plan 8A's builds stored still read; `RunEvents.resultSent(status, line, body, screenshot: Part.Image?, actionMillis)`; `StepResult.words(line)`.

Counts: `:core:agent` G₀ + 7 (415 with G₀ = 408: `LimitsTest` 12 + 2, `TurnEventsTest` 14 + 3, `TurnEventTest` 7 + 1, `StepResultTest` 4 + 1).

Main spec 22.2.6 gives each conversation a model: Auto, or one pinned model, which never switches. The run learns its choice from its `ModelInfo`, as it learns its two models, so that the escalation and the run's start read one value; `:app` sets it when it resolves the conversation's choice (Task 4). The footer of a turn (main spec 22.2.1, item 8) shows the models that it used and its cost in the profile's unit, so the run's start names the unit, each request names its model as the owner reads it, and the run's end names the models in the order of their first use. A screenshot shows only while its run is in memory (main spec 22.2.1): its bytes go with the run's event in memory and never into its stored form.

- [ ] **Step 1: Write the failing tests**

In `core/agent/src/test/kotlin/dev/kestrel/agent/loop/LimitsTest.kt`, add the imports `dev.kestrel.agent.transcript.RunChoice`, `dev.kestrel.providers.http.ProviderError` and `org.junit.Assert.assertFalse`, and replace:

```kotlin
    @Test
    fun escalationResetsItsCountsAndStaysWhenTheVersatileModelIsRefused() {
```

with:

```kotlin
    // Spec 22.2.6: a pinned model never switches; 3 steps without progress ask the owner at once.
    @Test
    fun aPinnedModelNeverSwitchesAndAsksAfterThreeStepsWithoutProgress() = runTest {
        val stay = call("tap", "Hi", null, null, "reason" to "look", "category" to "reading")
        val harness = Harness(Screens.chat("Ana Petrović", "Hi"), List(3) { stay }, model = ScriptedModel.INFO.copy(choice = RunChoice.PINNED))
        harness.owner.answers += Answer.No

        val report = harness.run("Do something")

        assertEquals(EndReason.STUCK, report.end)
        assertEquals(List(3) { ModelRole.LIGHTWEIGHT }, harness.model.roles)
        assertEquals(Limits.STUCK_QUESTION, harness.owner.asked.single().first)
    }

    // Spec 22.2.6: 3 invalid calls end a pinned model's task, and an error that would move Auto's task to the versatile
    // model never moves a pinned one.
    @Test
    fun threeInvalidCallsEndAPinnedModelsTaskWithoutASwitch() {
        val progress = Progress()
        val escalation = Escalation(ScriptedModel.INFO.copy(choice = RunChoice.PINNED))

        assertEquals(Escalate.NOTHING, escalation.invalid(progress))
        assertEquals(Escalate.NOTHING, escalation.invalid(progress))
        assertFalse(escalation.switchesFor(ProviderError.Timeout, progress))
        assertEquals(Escalate.END_INVALID, escalation.invalid(progress))
        assertEquals(ModelRole.LIGHTWEIGHT, escalation.role)
    }

    @Test
    fun escalationResetsItsCountsAndStaysWhenTheVersatileModelIsRefused() {
```

In `core/agent/src/test/kotlin/dev/kestrel/agent/TurnEventsTest.kt`, add the imports `dev.kestrel.agent.port.Answer`, `dev.kestrel.agent.port.OcrLine`, `dev.kestrel.agent.testing.ScreenBuilder`, `dev.kestrel.agent.transcript.CostUnit`, `dev.kestrel.agent.transcript.RunChoice`, `dev.kestrel.providers.chat.Part`, `dev.kestrel.screen.model.IntRect`, `kotlinx.serialization.json.Json` and `kotlinx.serialization.json.jsonObject`, and replace:

```kotlin
    // Plan 8A: a failure of the conversation's store is logged by its class and never ends the task, as a trace's is.
    @Test
    fun aStoreThatFailsNeverEndsTheTask() = runTest {
```

with:

```kotlin
    // Plan 8B: the run's start names its model choice and its cost's unit, each request its model's name, and the run's
    // end the models that it used in the order of their first use, for the turn's footer (spec 22.2.1).
    @Test
    fun aRunNamesItsChoiceItsCostUnitItsRequestsModelsAndTheModelsThatItUsed() = runTest {
        val stay = call("tap", "Hi", null, null, "reason" to "look", "category" to "reading")
        val harness = Harness(home, List(3) { stay } + fail)

        harness.run("Do something")

        val started = harness.events<TurnEvent.RunStarted>().single()
        assertEquals(RunChoice.AUTO to CostUnit.CREDITS, started.choice to started.cost)
        assertEquals(List(3) { "Scripted light" } + "Scripted versatile", harness.events<TurnEvent.RequestSent>().map { it.name })
        assertEquals(listOf("Scripted light", "Scripted versatile"), harness.events<TurnEvent.RunEnded>().single().models)
    }

    // Plan 8B: a run starts with its model's choice and its cost's unit: a pinned model that fell back runs as Auto and
    // says so; a subscription counts tokens, and a provider with prices counts dollars (spec 10.6).
    @Test
    fun aRunStartsWithTheChoiceAndTheCostUnitOfItsModel() = runTest {
        val subscription = ScriptedModel.INFO.copy(choice = RunChoice.FELL_BACK, countsCredits = false, subscription = true)
        val harness = Harness(home, listOf(fail), model = subscription)

        harness.run("Tell Ana I'm late")

        val started = harness.events<TurnEvent.RunStarted>().single()
        assertEquals(RunChoice.FELL_BACK to CostUnit.TOKENS, started.choice to started.cost)
        assertEquals(CostUnit.DOLLARS, ScriptedModel.INFO.copy(countsCredits = false).cost)
    }

    // Spec 22.2.1: a screenshot shows only while its run is in memory, from the bytes that went to the provider: its
    // result's event carries them in memory, and its stored form never does (plan 8B).
    @Test
    fun aScreenshotsResultCarriesTheBytesThatWentToTheModelOnlyInMemory() = runTest {
        val screen = ScreenBuilder.screen("com.example.map") { button(null, 900, viewId = "pay", suggestedName = "pay") }
        val withImages = ScriptedModel.INFO.copy(lightweight = ScriptedModel.INFO.lightweight.copy(takesImages = true))
        val look = call("look_closer", null, null, null, "reason" to "the button has no label")
        val harness = Harness(screen, listOf(look, look, look, fail), model = withImages)
        harness.eyes.lines = listOf(OcrLine("Pay now", IntRect(40, 900, 1040, 1020), 0.95))
        harness.owner.answers += listOf(Answer.Text("Yes, send it."), Answer.Number(1))

        harness.run("Pay the bill")

        val results = harness.events<TurnEvent.ResultSent>()
        val shots = results.filter { it.screenshot }
        val sent = harness.model.requests.flatMap { request -> request.messages.filterIsInstance<ChatMessage.User>().flatMap { it.parts } }.filterIsInstance<Part.Image>()
        assertTrue(shots.isNotEmpty())
        assertTrue(shots.all { shot -> sent.any { it.bytes.contentEquals(shot.image!!.bytes) } })
        assertTrue(results.filterNot { it.screenshot }.all { it.image == null })
        val stored = Json.encodeToString(TurnEvent.serializer(), shots.first())
        assertFalse(Json.parseToJsonElement(stored).jsonObject.containsKey("image"))
        assertNull((Json.decodeFromString(TurnEvent.serializer(), stored) as TurnEvent.ResultSent).image)
    }

    // Plan 8A: a failure of the conversation's store is logged by its class and never ends the task, as a trace's is.
    @Test
    fun aStoreThatFailsNeverEndsTheTask() = runTest {
```

In `core/agent/src/test/kotlin/dev/kestrel/agent/transcript/TurnEventTest.kt`, replace:

```kotlin
    // A call that was open when its task ended takes its status from how the task ended, each end on purpose.
```

with:

```kotlin
    // Plan 8B: the run's choice and its cost's unit have fixed words of their own, and the events that plan 8A's builds
    // stored without them, without a request's model name or without a run's models, read with their defaults.
    @Test
    fun theChoiceAndTheCostUnitHaveFixedWordsAndEarlierEventsReadWithoutThem() {
        pinned(serializer<RunChoice>(), RunChoice.entries, RunChoice.AUTO to "auto", RunChoice.PINNED to "pinned", RunChoice.FELL_BACK to "fell-back")
        pinned(serializer<CostUnit>(), CostUnit.entries, CostUnit.CREDITS to "credits", CostUnit.DOLLARS to "dollars", CostUnit.TOKENS to "tokens")
        val usage = """{"input":1,"output":1,"cacheRead":0,"cacheWrite":0,"reasoning":0,"estimated":false}"""

        val started = Json.decodeFromString(
            TurnEvent.serializer(),
            """{"type":"run-started","run":"$run","kind":"agent","cause":"command","provider":"Copilot","lightweight":"light","versatile":"versatile"}""",
        ) as TurnEvent.RunStarted
        val sent = Json.decodeFromString(
            TurnEvent.serializer(),
            """{"type":"request-sent","run":"$run","request":1,"step":1,"role":"lightweight","model":"light"}""",
        ) as TurnEvent.RequestSent
        val ended = Json.decodeFromString(
            TurnEvent.serializer(),
            """{"type":"run-ended","run":"$run","end":"finished","handedToAgent":false,"requests":1,"steps":1,"workMillis":2000,"elapsedMillis":2500,"credits":0.1,"usage":$usage}""",
        ) as TurnEvent.RunEnded

        assertEquals(RunChoice.AUTO to CostUnit.CREDITS, started.choice to started.cost)
        assertNull(sent.name)
        assertEquals(emptyList<String>(), ended.models)
    }

    // A call that was open when its task ended takes its status from how the task ended, each end on purpose.
```

In `core/agent/src/test/kotlin/dev/kestrel/agent/loop/StepResultTest.kt`, replace:

```kotlin
    @Test
    fun longLabelsAndResultsAreCutWithoutBreakingAnEscapeOrAQuote() {
```

with:

```kotlin
    // Plan 8B: a step row shows a result line's words without the line's "Result (step N): "; any other text as it is.
    @Test
    fun aResultLinesWordsAreTheLineWithoutItsStep() {
        val line = StepResult(4, "tap", Outcome.AnotherScreen(null), entry("\"Send\""), quoting = Quoting.OFF).resultLine()

        assertEquals(line.removePrefix("Result (step 4): "), StepResult.words(line))
        assertTrue(StepResult.words(line).startsWith("tapped \"Send\""))
        assertEquals("Ana's words", StepResult.words("Ana's words"))
    }

    @Test
    fun longLabelsAndResultsAreCutWithoutBreakingAnEscapeOrAQuote() {
```

Run: `scripts\gradle.ps1 :core:agent:test`
Expected: FAIL, the compiler reports `Unresolved reference 'RunChoice'`, `Unresolved reference 'CostUnit'`, `No parameter with name 'subscription'` and `Unresolved reference 'words'`.

- [ ] **Step 2: Add the choice**

Create `core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelChoice.kt`:

```kotlin
package dev.kestrel.agent.port

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The model of a conversation (spec 22.2.6; plan 8B): [Auto], the default profile's lightweight model with the switch to
 * its versatile model when the agent is stuck, or one model of one of the owner's profiles ([Pinned]), which never
 * switches. The conversation stores it with its state, and `:app` resolves it for each round into the run's `RunChoice`.
 * toString prints the profile's id and only the length of the model's id, because a local server's model names may be the
 * owner's own.
 */
@Serializable
sealed interface ModelChoice {
    @Serializable
    @SerialName("auto")
    data object Auto : ModelChoice

    @Serializable
    @SerialName("pinned")
    data class Pinned(val profileId: String, val modelId: String) : ModelChoice {
        override fun toString(): String = "Pinned(profileId=$profileId, modelIdLength=${modelId.length})"
    }
}
```

In `core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelPort.kt`, add the imports `dev.kestrel.agent.transcript.CostUnit` and `dev.kestrel.agent.transcript.RunChoice`, and replace:

```kotlin
/** What the agent knows of the profile: no key, no token. */
data class ModelInfo(
    val providerName: String,
    val providerId: String,
    val countsCredits: Boolean,
    val localOllama: Boolean,
    val lightweight: RoleModel,
    val versatile: RoleModel,
)
```

with:

```kotlin
/**
 * What the agent knows of the profile: no key, no token. [choice] is how the conversation's model choice resolved for this
 * round (plan 8B): Auto, a pinned model, whose two roles hold the same model, or Auto because the pinned model can no
 * longer be used. [subscription] is a sign-in whose subscription pays for the requests, which counts tokens and no credits
 * (spec 10.6).
 */
data class ModelInfo(
    val providerName: String,
    val providerId: String,
    val countsCredits: Boolean,
    val localOllama: Boolean,
    val lightweight: RoleModel,
    val versatile: RoleModel,
    val choice: RunChoice = RunChoice.AUTO,
    val subscription: Boolean = false,
) {
    /** The unit in which the transcript shows the profile's cost (spec 10.6 and 22.2.1). */
    val cost: CostUnit
        get() = when {
            countsCredits -> CostUnit.CREDITS
            subscription -> CostUnit.TOKENS
            else -> CostUnit.DOLLARS
        }
}
```

In `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt`, add the import `kotlinx.serialization.Transient`, and replace:

```kotlin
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
```

with:

```kotlin
    /**
     * A run starts: the agent's or a routine's, and why; the profile's provider and its two models by their ids; how the
     * conversation's model choice resolved ([choice]) and the unit of the profile's cost ([cost]), which plan 8B adds.
     */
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
        val choice: RunChoice = RunChoice.AUTO,
        val cost: CostUnit = CostUnit.CREDITS,
    ) : TurnEvent {
        override fun toString(): String = "RunStarted(run=$run, kind=$kind, cause=$cause, routine=${routine?.length}, choice=$choice, cost=$cost)"
    }
```

replace:

```kotlin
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
        val role: @Serializable(with = ModelRoleWords::class) ModelRole,
        val model: String,
        val shrunk: List<Int> = emptyList(),
        val leftOut: Int = 0,
    ) : TurnEvent {
```

with:

```kotlin
    /**
     * Request number [request] of the run goes to [model] in [role], for the run's step [step]. [shrunk] names the steps
     * whose observation, data lines or screenshot it carried as their one-line summary (0 is the run's first observation),
     * and [leftOut] how many earlier steps it left out (a local model's budget), as the request really was (spec 22.2.1).
     * [name] is the model's name as the owner reads it, for the turn's footer (plan 8B).
     */
    @Serializable
    @SerialName("request-sent")
    data class RequestSent(
        override val run: String,
        val request: Int,
        val step: Int,
        val role: @Serializable(with = ModelRoleWords::class) ModelRole,
        val model: String,
        val shrunk: List<Int> = emptyList(),
        val leftOut: Int = 0,
        val name: String? = null,
    ) : TurnEvent {
```

replace:

```kotlin
    /**
     * The result of call [call] of [tool] at the run's step [step], as the request carried it: the result [line] and the
     * observation or data lines below it ([body]), whether a screenshot went, and how long the action took. A call that
     * the run's end closed has no line, and its [status] says how it ended.
     */
```

with:

```kotlin
    /**
     * The result of call [call] of [tool] at the run's step [step], as the request carried it: the result [line] and the
     * observation or data lines below it ([body]), whether a screenshot went, and how long the action took. A call that
     * the run's end closed has no line, and its [status] says how it ended. [image] is the screenshot's bytes as they went
     * to the provider, with their black boxes and numbers, in memory only (plan 8B): it is never part of the stored form,
     * so the screen shows it only while the run lives (spec 22.2.1).
     */
```

replace:

```kotlin
        val screenshot: Boolean,
        val actionMillis: Long?,
    ) : TurnEvent {
```

with:

```kotlin
        val screenshot: Boolean,
        val actionMillis: Long?,
        @Transient val image: Part.Image? = null,
    ) : TurnEvent {
```

replace:

```kotlin
     * its end with those waits ([elapsedMillis]), and the sums of its responses' credits and usage.
     */
```

with:

```kotlin
     * its end with those waits ([elapsedMillis]), and the sums of its responses' credits and usage. [models] are the names
     * of the models that its requests went to, in the order of their first use, for the turn's footer (plan 8B).
     */
```

replace:

```kotlin
        val credits: Double,
        val usage: TokenUsage,
    ) : TurnEvent {
        override fun toString(): String = "RunEnded(run=$run, end=$end, handedToAgent=$handedToAgent, requests=$requests, steps=$steps)"
    }
```

with:

```kotlin
        val credits: Double,
        val usage: TokenUsage,
        val models: List<String> = emptyList(),
    ) : TurnEvent {
        override fun toString(): String =
            "RunEnded(run=$run, end=$end, handedToAgent=$handedToAgent, requests=$requests, steps=$steps, models=${models.size})"
    }
```

and replace:

```kotlin
/** One part of a run's input (spec 22.2.1), as it entered the run's messages. toString prints its kind and length. */
```

with:

```kotlin
/**
 * How the conversation's model choice resolved for a run (spec 22.2.6; plan 8B): Auto, a pinned model, or Auto because the
 * pinned model could no longer be used, which the transcript says in one line.
 */
@Serializable(with = RunChoice.Words::class)
enum class RunChoice(val wire: String) {
    AUTO("auto"),
    PINNED("pinned"),
    FELL_BACK("fell-back"),
    ;

    object Words : FixedWords<RunChoice>("RunChoice", RunChoice.entries, RunChoice::wire)
}

/**
 * The unit in which the transcript shows a profile's cost (spec 10.6; plan 8B): AI Credits for Copilot, US dollars for the
 * other providers with prices, and tokens for a subscription that counts no credits.
 */
@Serializable(with = CostUnit.Words::class)
enum class CostUnit(val wire: String) {
    CREDITS("credits"),
    DOLLARS("dollars"),
    TOKENS("tokens"),
    ;

    object Words : FixedWords<CostUnit>("CostUnit", CostUnit.entries, CostUnit::wire)
}

/** One part of a run's input (spec 22.2.1), as it entered the run's messages. toString prints its kind and length. */
```

- [ ] **Step 3: The pinned model's escalation**

In `core/agent/src/main/kotlin/dev/kestrel/agent/loop/Limits.kt`, add the import `dev.kestrel.agent.transcript.RunChoice`, and replace:

```kotlin
/**
 * Spec 11.7's escalation (design D7): every task starts with the lightweight model; after 3 steps in a row without
 * progress or 2 invalid tool calls on it, the task switches to the versatile model and both counts start again. On the
 * versatile model, 3 steps without progress ask the owner whether to keep trying, and 3 invalid tool calls end the task.
 * When both roles name the same model, the switch only resets the counts; when the profile check refused the versatile
 * model ([RoleModel.unusable]), the task does not switch and ends as stuck instead (D32 item 36).
 */
class Escalation(private val model: ModelInfo) {
    var role: ModelRole = ModelRole.LIGHTWEIGHT
        private set
    private var invalid = 0

    val current: RoleModel get() = if (role == ModelRole.LIGHTWEIGHT) model.lightweight else model.versatile

    /** After an invalid tool call (D4), which [progress] does not count. */
    fun invalid(progress: Progress): Escalate {
        invalid++
        return when {
            role == ModelRole.LIGHTWEIGHT && invalid >= LIGHT_INVALID -> switch(progress)
            role == ModelRole.VERSATILE && invalid >= VERSATILE_INVALID -> Escalate.END_INVALID
            else -> Escalate.NOTHING
        }
    }

    /** After a step that [progress] has counted. */
    fun afterStep(progress: Progress): Escalate = when {
        progress.withoutProgress < STUCK_STEPS -> Escalate.NOTHING
        role == ModelRole.LIGHTWEIGHT -> switch(progress)
        else -> Escalate.ASK_STUCK
    }

    /**
     * Whether [error] on the lightweight model moves the task to the versatile model, which repeats the step (spec 14.2:
     * "two retries with backoff, then a switch"); `ProfileClient` has already retried.
     */
    fun switchesFor(error: ProviderError, progress: Progress): Boolean {
        val passing = error == ProviderError.Timeout || error is ProviderError.RateLimited || error is ProviderError.ServerError
        return passing && role == ModelRole.LIGHTWEIGHT && model.versatile.unusable == null &&
            model.versatile.id != model.lightweight.id && switch(progress) == Escalate.SWITCHED
    }
```

with:

```kotlin
/**
 * Spec 11.7's escalation (design D7): every task starts with the lightweight model; after 3 steps in a row without
 * progress or 2 invalid tool calls on it, the task switches to the versatile model and both counts start again. On the
 * last model that the task can reach, 3 steps without progress ask the owner whether to keep trying, and 3 invalid tool
 * calls end the task. The last model is the versatile one, or, for a pinned model (spec 22.2.6; plan 8B), the pinned
 * model from the first step: it keeps the lightweight role, whose model its profile's two roles share, and never
 * switches. When both roles name the same model, the switch only resets the counts; when the profile check refused the
 * versatile model ([RoleModel.unusable]), the task does not switch and ends as stuck instead (D32 item 36).
 */
class Escalation(private val model: ModelInfo) {
    var role: ModelRole = ModelRole.LIGHTWEIGHT
        private set
    private var invalid = 0

    val current: RoleModel get() = if (role == ModelRole.LIGHTWEIGHT) model.lightweight else model.versatile

    // Whether the task runs on the last model that it can reach.
    private val onLastModel: Boolean get() = model.choice == RunChoice.PINNED || role == ModelRole.VERSATILE

    /** After an invalid tool call (D4), which [progress] does not count. */
    fun invalid(progress: Progress): Escalate {
        invalid++
        return when {
            onLastModel -> if (invalid >= VERSATILE_INVALID) Escalate.END_INVALID else Escalate.NOTHING
            invalid >= LIGHT_INVALID -> switch(progress)
            else -> Escalate.NOTHING
        }
    }

    /** After a step that [progress] has counted. */
    fun afterStep(progress: Progress): Escalate = when {
        progress.withoutProgress < STUCK_STEPS -> Escalate.NOTHING
        onLastModel -> Escalate.ASK_STUCK
        else -> switch(progress)
    }

    /**
     * Whether [error] on the lightweight model moves the task to the versatile model, which repeats the step (spec 14.2:
     * "two retries with backoff, then a switch"); `ProfileClient` has already retried. A pinned model never moves.
     */
    fun switchesFor(error: ProviderError, progress: Progress): Boolean {
        val passing = error == ProviderError.Timeout || error is ProviderError.RateLimited || error is ProviderError.ServerError
        return passing && !onLastModel && model.versatile.unusable == null &&
            model.versatile.id != model.lightweight.id && switch(progress) == Escalate.SWITCHED
    }
```

- [ ] **Step 4: The run's events for the screen**

In `core/agent/src/main/kotlin/dev/kestrel/agent/loop/RunEvents.kt`, add the import `dev.kestrel.providers.chat.Part`, and replace:

```kotlin
    // The open run and its totals; [startedAt] on Kestrel's clock and [workAt] on [work]'s.
    private class Open(val id: String, val startedAt: Long, val workAt: Long) {
        var requests = 0
        var steps = 0
        var credits = 0.0
        var usage = TokenUsage.NONE
    }
```

with:

```kotlin
    // The open run and its totals; [startedAt] on Kestrel's clock and [workAt] on [work]'s; [models] the names of the
    // models that its requests went to, in the order of their first use (plan 8B).
    private class Open(val id: String, val startedAt: Long, val workAt: Long) {
        var requests = 0
        var steps = 0
        var credits = 0.0
        var usage = TokenUsage.NONE
        val models = mutableListOf<String>()
    }
```

replace:

```kotlin
    /** A run of [kind] starts, for [cause], with [model]'s profile; a routine's run names its [routine]. */
    suspend fun started(kind: RunKind, cause: RunCause, model: ModelInfo, routine: String? = null) {
        val open = Open(newRun(), clock.elapsedMillis(), work())
        run = open
        answered = null
        emit(TurnEvent.RunStarted(open.id, kind, cause, model.providerName, model.lightweight.id, model.versatile.id, routine))
    }
```

with:

```kotlin
    /**
     * A run of [kind] starts, for [cause], with [model]'s profile, its resolved choice and its cost's unit; a routine's run
     * names its [routine].
     */
    suspend fun started(kind: RunKind, cause: RunCause, model: ModelInfo, routine: String? = null) {
        val open = Open(newRun(), clock.elapsedMillis(), work())
        run = open
        answered = null
        emit(TurnEvent.RunStarted(open.id, kind, cause, model.providerName, model.lightweight.id, model.versatile.id, routine, model.choice, model.cost))
    }
```

replace:

```kotlin
    suspend fun requestSent(step: Int, role: ModelRole, model: RoleModel, shrunk: List<Int>, leftOut: Int) = within { open ->
        open.requests++
        request = open.requests
        requestAt = clock.elapsedMillis()
        emit(TurnEvent.RequestSent(open.id, open.requests, step, role, model.id, shrunk, leftOut))
    }
```

with:

```kotlin
    suspend fun requestSent(step: Int, role: ModelRole, model: RoleModel, shrunk: List<Int>, leftOut: Int) = within { open ->
        open.requests++
        request = open.requests
        requestAt = clock.elapsedMillis()
        if (model.name !in open.models) open.models += model.name
        emit(TurnEvent.RequestSent(open.id, open.requests, step, role, model.id, shrunk, leftOut, model.name))
    }
```

replace:

```kotlin
    /**
     * The result of the call that ran, as the request carries it: its [line], and the observation or data lines in [body];
     * the other calls of its reply follow it, not run.
     */
    suspend fun resultSent(status: CallStatus, line: String, body: String?, screenshot: Boolean, actionMillis: Long) = within { open ->
        val current = call ?: return@within
        call = null
        open.steps++
        emit(TurnEvent.ResultSent(open.id, current.id, current.request, current.step, current.tool, status, line, body, screenshot, actionMillis))
        for (other in current.others) emit(other(open, other, current.request, current.step))
    }
```

with:

```kotlin
    /**
     * The result of the call that ran, as the request carries it: its [line], the observation or data lines in [body], and
     * the [screenshot] that went with it, whose bytes the event carries in memory only (plan 8B); the other calls of its
     * reply follow it, not run.
     */
    suspend fun resultSent(status: CallStatus, line: String, body: String?, screenshot: Part.Image?, actionMillis: Long) = within { open ->
        val current = call ?: return@within
        call = null
        open.steps++
        emit(
            TurnEvent.ResultSent(
                open.id, current.id, current.request, current.step, current.tool, status, line, body, screenshot != null, actionMillis, image = screenshot,
            ),
        )
        for (other in current.others) emit(other(open, other, current.request, current.step))
    }
```

and replace:

```kotlin
                TurnEvent.RunEnded(
                    open.id, end, handedToAgent = end == null, open.requests, open.steps,
                    workMillis = work() - open.workAt, elapsedMillis = clock.elapsedMillis() - open.startedAt, open.credits, open.usage,
                ),
```

with:

```kotlin
                TurnEvent.RunEnded(
                    open.id, end, handedToAgent = end == null, open.requests, open.steps,
                    workMillis = work() - open.workAt, elapsedMillis = clock.elapsedMillis() - open.startedAt, open.credits, open.usage,
                    models = open.models.toList(),
                ),
```

In `core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt`, replace:

```kotlin
        events.resultSent(done.status(), line, next?.text ?: data?.text, done.screenshot != null, ports.clock.elapsedMillis() - started)
```

with:

```kotlin
        events.resultSent(done.status(), line, next?.text ?: data?.text, done.screenshot, ports.clock.elapsedMillis() - started)
```

and replace:

```kotlin
        events.resultSent(done.status(), line, next?.text ?: done.data?.text, screenshot = false, actionMillis = ports.clock.elapsedMillis() - started)
```

with:

```kotlin
        events.resultSent(done.status(), line, next?.text ?: done.data?.text, screenshot = null, actionMillis = ports.clock.elapsedMillis() - started)
```

In `core/agent/src/main/kotlin/dev/kestrel/agent/loop/StepResult.kt`, replace:

```kotlin
        fun line(step: Int, words: String): String = "Result (step $step): $words"
```

with:

```kotlin
        fun line(step: Int, words: String): String = "Result (step $step): $words"

        /**
         * The words of a result line that [line] made, without its "Result (step N): ", as a step row shows them (spec
         * 22.2.1; plan 8B); any other [text] as it is.
         */
        fun words(text: String): String = LINE_START.find(text)?.let { text.substring(it.range.last + 1) } ?: text

        private val LINE_START = Regex("^Result \\(step \\d+\\): ")
```

- [ ] **Step 5: Run the tests**

Run: `scripts\gradle.ps1 :core:agent:test :core:conversation:test`
Expected: BUILD SUCCESSFUL; `:core:agent` G₀ + 7 tests, none failed; `:core:conversation` C₀ tests, none failed, unchanged (its tests build `ResultSent`, `RunStarted`, `RequestSent` and `RunEnded` with the parameters that kept their places).

- [ ] **Step 6: Commit**

```powershell
git add core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelChoice.kt core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelPort.kt core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt core/agent/src/main/kotlin/dev/kestrel/agent/loop/Limits.kt core/agent/src/main/kotlin/dev/kestrel/agent/loop/RunEvents.kt core/agent/src/main/kotlin/dev/kestrel/agent/loop/TaskRun.kt core/agent/src/main/kotlin/dev/kestrel/agent/loop/StepResult.kt core/agent/src/test/kotlin/dev/kestrel/agent/loop/LimitsTest.kt core/agent/src/test/kotlin/dev/kestrel/agent/TurnEventsTest.kt core/agent/src/test/kotlin/dev/kestrel/agent/transcript/TurnEventTest.kt core/agent/src/test/kotlin/dev/kestrel/agent/loop/StepResultTest.kt
git commit -m "feat(agent): the model choice, a pinned model that never switches, and the run's choice, cost unit, model names and in-memory screenshot for the transcript's screen; :core:agent +7 (plan 8B)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 2: The model choice per conversation, its fallback, and the running runs' screenshots

**Files:**
- Create: `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/LiveScreenshots.kt`, `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/LiveScreenshotsTest.kt`
- Modify: `core/conversation/src/main/kotlin/dev/kestrel/conversation/machine/ConversationState.kt`, `machine/ConversationEvent.kt`, `machine/ConversationMachine.kt`, `model/ConversationSnapshot.kt`, `engine/ConversationEngine.kt`, `engine/ConversationView.kt`, `goal/GoalEnvironment.kt`, `goal/GoalRequests.kt`, `goal/GoalRunner.kt`, `goal/RunningGoal.kt`, `core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/FakeGoalEnvironment.kt`
- Test: `core/conversation/src/test/kotlin/dev/kestrel/conversation/machine/ConversationMachineTest.kt`, `engine/ConversationEngineTest.kt`, `goal/GoalRunnerTest.kt`, `goal/GoalRequestsTest.kt` (its plan only), `goal/ScreenTakingGoalTest.kt` (its listener only), `model/ModelTest.kt`, `app/src/testDebug/kotlin/dev/kestrel/app/debug/StandInRoundTest.kt` (its round starts only)

**Interfaces:**
- Consumes: Task 1's `ModelChoice`, `RunChoice` and `ResultSent.image`.
- Produces: `ConversationState.model`, `ConversationSnapshot.model` (default `ModelChoice.Auto`, so that every stored conversation reads), `ConversationView.model`; `ConversationEvent.ModelChosen(choice)` and `ModelFellBack(choice)`; `ConversationEngine.chooseModel(choice)` and `ConversationEngine.screenshot(run, call): Part.Image?`; `RoundPlan.model` and `RoundStart.model`; `GoalListener.modelFellBack(choice)`; `LiveScreenshots`; `FakeGoalEnvironment.resolved`.

Counts: `:core:conversation` C₀ + 9 (365 with C₀ = 356: `ConversationMachineTest` 42 + 3, `ConversationEngineTest` 75 + 2, `GoalRunnerTest` 30 + 1, `ModelTest` 6 + 1, `LiveScreenshotsTest` 2).

The choice is part of the conversation (main spec 22.2.6: "stored with the open conversation (encrypted, in its state) … comes back with the conversation when it is continued"), so the machine keeps it with the rest of the state, the snapshot stores it, and every round's plan reads it when the round starts, so that a change counts from the conversation's next round and never changes a running round (see "Changes to the design"). The environment resolves it (Task 4); when a pinned model can no longer be used, the round runs as Auto, its start says so in the transcript (Task 1's `RunChoice.FELL_BACK`), and the conversation goes back to Auto, but only while the choice is still the one that fell back, so that a newer pin that the owner made meanwhile stays.

- [ ] **Step 1: Write the failing tests**

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/model/ModelTest.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
    @Test
    fun theProcessesOwnPartsOfAGoalAreNotStored() {
```

with:

```kotlin
    // Spec 22.2.6: the model choice is stored with the conversation, and one that an earlier build stored reads as Auto.
    @Test
    fun aSnapshotStoresItsModelChoiceAndAnEarlierOneReadsAsAuto() {
        val pinned = ConversationSnapshot(id, 1_000, 2_000, testMode = true, model = ModelChoice.Pinned("profile-1", "gpt-6-luna"))
        val text = json.encodeToString(ConversationSnapshot.serializer(), pinned)

        assertEquals(pinned, json.decodeFromString(ConversationSnapshot.serializer(), text))
        val earlier = """{"id":"${id.value}","openedAtWall":1000,"lastWall":2000,"testMode":true,"version":1}"""
        assertEquals(ModelChoice.Auto, json.decodeFromString(ConversationSnapshot.serializer(), earlier).model)
    }

    @Test
    fun theProcessesOwnPartsOfAGoalAreNotStored() {
```

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/machine/ConversationMachineTest.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
    @Test
    fun aConversationThatIsGoneCannotBeContinued() {
```

with:

```kotlin
    // Spec 22.2.6: a choice on an empty screen is the next conversation's, and a conversation that closes leaves Auto.
    @Test
    fun aModelChosenWithoutAConversationIsTheNextOnesAndAClosedConversationLeavesAuto() {
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")

        val chosen = step(idle, ConversationEvent.ModelChosen(pin))
        val replying = ended(acting(chosen.state)).state
        val open = step(replying, ConversationEvent.ReplyShown(replying.replying!!)).state

        assertTrue(chosen.effects.isEmpty())
        assertEquals(pin, open.model)
        assertEquals(ModelChoice.Auto, step(open, ConversationEvent.EndQuietTime).state.model)
    }

    // Spec 22.2.6: the choice comes back with a conversation that is restored or continued.
    @Test
    fun aRestoredOrContinuedConversationTakesItsStoredModel() {
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        val snapshot = ConversationSnapshot(
            id, now - 120_000, now - 40_000, open = true, testMode = false,
            records = listOf(CommandRecord(1, now - 120_000, InputChannel.VOICE, "Turn on Wi-Fi")), quietSinceWall = now - 40_000, model = pin,
        )

        assertEquals(pin, step(idle, ConversationEvent.Restored(snapshot)).state.model)

        val switching = step(idle, typed(InputIntent.ContinueConversation(other)))
        val switched = step(switching.state, ConversationEvent.Switched(snapshot.copy(id = other), "We're back in the conversation from Friday, 20 November."))
        assertEquals(other, switched.state.id)
        assertEquals(pin, switched.state.model)
    }

    // Spec 22.2.6: an open conversation saves its choice, and a pinned model that fell back goes back to Auto only while it
    // is still the choice, so that a newer pin stays.
    @Test
    fun aChoiceIsSavedAndAPinThatFellBackGoesBackToAutoOnlyWhileItIsTheChoice() {
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        val newer = ModelChoice.Pinned("profile-2", "claude-haiku-5.5")

        val open = step(idleOpen(), ConversationEvent.ModelChosen(pin))
        val changed = step(open.state, ConversationEvent.ModelChosen(newer)).state

        assertTrue(open.has<ConversationEffect.Persist>())
        assertEquals(ModelChoice.Auto, step(open.state, ConversationEvent.ModelFellBack(pin)).state.model)
        assertEquals(newer, step(changed, ConversationEvent.ModelFellBack(pin)).state.model)
    }

    @Test
    fun aConversationThatIsGoneCannotBeContinued() {
```

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/GoalRunnerTest.kt`, add the imports `dev.kestrel.agent.port.ModelChoice` and `dev.kestrel.agent.transcript.RunChoice`, and replace:

```kotlin
        val waits = mutableListOf<Boolean>()

        override fun stepStarted(step: Int) {
            steps += step
        }
```

with:

```kotlin
        val waits = mutableListOf<Boolean>()
        val fellBack = mutableListOf<ModelChoice.Pinned>()

        override fun stepStarted(step: Int) {
            steps += step
        }

        override fun modelFellBack(choice: ModelChoice.Pinned) {
            fellBack += choice
        }
```

replace:

```kotlin
    private fun plan(record: CommandRecord, testMode: Boolean = false, stored: suspend () -> Unit = {}) = RoundPlan(
        record, emptyList(), record.request, null, testMode, null, GoalLimits(), emptyMap(), RecordRef(id, record.number), ManualConversationClock.BELGRADE,
        waiting = 0, stored = stored,
    )
```

with:

```kotlin
    private fun plan(record: CommandRecord, testMode: Boolean = false, stored: suspend () -> Unit = {}, model: ModelChoice = ModelChoice.Auto) = RoundPlan(
        record, emptyList(), record.request, null, testMode, null, GoalLimits(), emptyMap(), RecordRef(id, record.number), ManualConversationClock.BELGRADE,
        waiting = 0, stored = stored, model = model,
    )
```

replace:

```kotlin
            current, listOf(earlier), current.request, null, false, null, GoalLimits(), emptyMap(), RecordRef(id, 2), ManualConversationClock.BELGRADE,
            waiting = 0, stored = {},
        )
```

with:

```kotlin
            current, listOf(earlier), current.request, null, false, null, GoalLimits(), emptyMap(), RecordRef(id, 2), ManualConversationClock.BELGRADE,
            waiting = 0, stored = {}, model = ModelChoice.Auto,
        )
```

and replace:

```kotlin
    // Plan 6C: a round with datamarking marks its records block by the round's own settings, and the command's record keeps
```

with:

```kotlin
    // Plan 8B: each round prepares with the conversation's model choice; a pinned model that the environment could not use
    // ran as Auto, and the round tells the conversation which choice fell back; a pin that it could use tells nothing.
    @Test
    fun aRoundPreparesWithTheConversationsModelAndReportsAPinThatFellBack() = runTest {
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        val fallingBack = environment(listSms, finish(1)).apply { resolved = RunChoice.FELL_BACK }
        val usable = environment(listSms, finish(1))

        runner(fallingBack).run(this, RunningGoal(1, 1, emptyMap(), emptyList(), listener), plan(record(), model = pin), FakeOwner())
        advanceUntilIdle()
        runner(usable).run(this, RunningGoal(1, 2, emptyMap(), emptyList(), listener), plan(record(), model = pin), FakeOwner())
        advanceUntilIdle()

        assertEquals(listOf(pin, pin), (fallingBack.starts + usable.starts).map { it.model })
        assertEquals(listOf(pin), listener.fellBack)
    }

    // Plan 6C: a round with datamarking marks its records block by the round's own settings, and the command's record keeps
```

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/GoalRequestsTest.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
            self = RecordRef(id, record.number), zone = ManualConversationClock.BELGRADE, waiting = waiting, stored = {},
        )
```

with:

```kotlin
            self = RecordRef(id, record.number), zone = ManualConversationClock.BELGRADE, waiting = waiting, stored = {}, model = ModelChoice.Auto,
        )
```

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/ScreenTakingGoalTest.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
        override fun waitsBehindCommand(waits: Boolean) = Unit

        override fun ended(end: RoundEnd) = Unit
    }
```

with:

```kotlin
        override fun waitsBehindCommand(waits: Boolean) = Unit

        override fun modelFellBack(choice: ModelChoice.Pinned) = Unit

        override fun ended(end: RoundEnd) = Unit
    }
```

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/engine/ConversationEngineTest.kt`, add the imports `dev.kestrel.agent.port.ModelChoice` and `dev.kestrel.agent.transcript.RunChoice`, and replace:

```kotlin
    @Test
    fun aSecondCommandUsesTheFirstOnesRecord() = scope.runTest {
```

with:

```kotlin
    // Spec 22.2.6: the model chosen before the first command is the conversation's: its rounds get it, its view shows it,
    // and it is saved with the conversation.
    @Test
    fun theConversationsModelReachesItsRoundsAndIsSavedWithIt() = scope.runTest {
        val environment = environment(listSms, finish(1))
        val engine = engine(environment)
        engine.restore()
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")

        engine.chooseModel(pin)
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        assertEquals(pin, environment.starts.single().model)
        assertEquals(pin, engine.view.value.model)
        assertEquals(pin, store.open()!!.model)
    }

    // Spec 22.2.6: a pinned model that can no longer be used falls back to Auto, the run's start says so in the transcript,
    // and the conversation's choice is Auto again.
    @Test
    fun aPinnedModelThatFellBackRunsAsAutoAndTheConversationGoesBackToAuto() = scope.runTest {
        val environment = environment(listSms, finish(1)).apply { resolved = RunChoice.FELL_BACK }
        val engine = engine(environment)
        engine.restore()

        engine.chooseModel(ModelChoice.Pinned("profile-1", "gpt-6-luna"))
        engine.submit(typed("Read my latest SMS"))
        runCurrent()

        val id = engine.view.value.id!!
        val start = transcript.page(id).first { it.kind == EventKind.RUN_STARTED }
        val started = ((transcript.details(id, start.seq) as EventDetails.Readable).event as TranscriptEvent.Run).event as TurnEvent.RunStarted
        assertEquals(RunChoice.FELL_BACK, started.choice)
        assertEquals(ModelChoice.Auto, engine.view.value.model)
        assertEquals(ModelChoice.Auto, store.open()!!.model)
    }

    @Test
    fun aSecondCommandUsesTheFirstOnesRecord() = scope.runTest {
```

Create `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/LiveScreenshotsTest.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.chat.ImageType
import dev.kestrel.providers.chat.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The running runs' screenshots, in memory only (spec 22.2.1; plan 8B). */
class LiveScreenshotsTest {
    private val image = Part.Image(ImageType.PNG, byteArrayOf(1, 2, 3))

    private fun result(run: String, call: String, image: Part.Image?) =
        TurnEvent.ResultSent(run, call, 1, 1, "look_closer", CallStatus.DONE, "Result (step 1): look_closer sent a screenshot.", null, image != null, 10, image)

    private fun ended(run: String) = TurnEvent.RunEnded(run, EndReason.FINISHED, false, 1, 1, 0, 0, 0.0, TokenUsage.NONE)

    @Test
    fun aRunsScreenshotsStayUntilTheRunEnds() {
        val shots = LiveScreenshots()

        shots.seen(result("r1", "c1", image))
        shots.seen(result("r2", "c1", image))
        shots.seen(result("r1", "c2", null))

        assertSame(image, shots.image("r1", "c1"))
        assertNull(shots.image("r1", "c2"))
        shots.seen(ended("r1"))
        assertNull(shots.image("r1", "c1"))
        assertSame(image, shots.image("r2", "c1"))
    }

    // Spec 13.5: its text form gives only a count.
    @Test
    fun itsTextFormGivesOnlyACount() {
        val shots = LiveScreenshots()
        shots.seen(result("r1", "c1", image))

        assertEquals("LiveScreenshots(images=1)", shots.toString())
    }
}
```

In `app/src/testDebug/kotlin/dev/kestrel/app/debug/StandInRoundTest.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace each of the two texts:

```kotlin
RoundStart(1, emptyMap(), FakeOwner(), NoGoal, NoHistory, RoundPurpose.GOAL)
```

and

```kotlin
RoundStart(1, emptyMap(), owner, NoGoal, NoHistory, RoundPurpose.GOAL)
```

with the same text followed by `, ModelChoice.Auto` before its closing parenthesis: `RoundStart(1, emptyMap(), FakeOwner(), NoGoal, NoHistory, RoundPurpose.GOAL, ModelChoice.Auto)` and `RoundStart(1, emptyMap(), owner, NoGoal, NoHistory, RoundPurpose.GOAL, ModelChoice.Auto)`.

Run: `scripts\gradle.ps1 :core:conversation:test`
Expected: FAIL, the compiler reports `Unresolved reference 'ModelChosen'`, `Unresolved reference 'chooseModel'`, `Unresolved reference 'LiveScreenshots'`, `No parameter with name 'model'` and `Unresolved reference 'resolved'`.

- [ ] **Step 2: The choice in the state, the snapshot, the events and the view**

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/machine/ConversationState.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
 * spoken conversation's questions wait as typed ones do (decision 10 of plan 7B). The engine sets it before it restores.
 * toString prints no words.
 */
```

with:

```kotlin
 * spoken conversation's questions wait as typed ones do (decision 10 of plan 7B). The engine sets it before it restores.
 * [model] is the open conversation's model choice, or, while none is open, the choice that the next one takes (spec
 * 22.2.6; plan 8B). toString prints no words.
 */
```

and replace:

```kotlin
    val safetyTestMode: Boolean = true,
) {
```

with:

```kotlin
    val safetyTestMode: Boolean = true,
    val model: ModelChoice = ModelChoice.Auto,
) {
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/machine/ConversationEvent.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
    /** The settings page deleted the history after its own question (design 9.7): the open conversation closes, unkept. */
    data object HistoryDeleted : ConversationEvent
}
```

with:

```kotlin
    /** The settings page deleted the history after its own question (design 9.7): the open conversation closes, unkept. */
    data object HistoryDeleted : ConversationEvent

    /** The owner chose [choice] in the conversation screen's model picker (spec 22.2.6; plan 8B). */
    data class ModelChosen(val choice: ModelChoice) : ConversationEvent

    /** A round could not use the pinned model [choice] and ran as Auto (spec 22.2.6; plan 8B). */
    data class ModelFellBack(val choice: ModelChoice.Pinned) : ConversationEvent
}
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/model/ConversationSnapshot.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
 * (plan 7C's table keeps at most one). [version] lets a later Kestrel read it. toString prints only counts.
 */
```

with:

```kotlin
 * (plan 7C's table keeps at most one). [model] is its model choice (spec 22.2.6; plan 8B), Auto in a snapshot that an
 * earlier build stored. [version] lets a later Kestrel read it. toString prints only counts.
 */
```

and replace:

```kotlin
    val replyChannel: InputChannel = InputChannel.VOICE,
    val version: Int = VERSION,
) {
    override fun toString(): String =
        "ConversationSnapshot(open=$open, testMode=$testMode, records=${records.size}, goal=$goal, steering=${steering.size}, " +
            "continued=${continuedAtWall != null}, version=$version)"
```

with:

```kotlin
    val replyChannel: InputChannel = InputChannel.VOICE,
    val model: ModelChoice = ModelChoice.Auto,
    val version: Int = VERSION,
) {
    override fun toString(): String =
        "ConversationSnapshot(open=$open, testMode=$testMode, records=${records.size}, goal=$goal, steering=${steering.size}, " +
            "continued=${continuedAtWall != null}, model=$model, version=$version)"
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/engine/ConversationView.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
 * the bar belongs to the command then; plan 7E). toString prints no words.
 */
```

with:

```kotlin
 * the bar belongs to the command then; plan 7E), and the conversation's model choice, which the screen's model picker
 * shows ([model]; plan 8B). toString prints no words.
 */
```

replace:

```kotlin
    val waitsBehindCommand: Boolean = false,
) {
```

with:

```kotlin
    val waitsBehindCommand: Boolean = false,
    val model: ModelChoice = ModelChoice.Auto,
) {
```

and replace:

```kotlin
            "kept=$keptForOwner, own=$ownRequest, hold=$hold, ending=$goalEnding, goalRecord=$goalRecord, goalCommand=$goalCommand, behind=$waitsBehindCommand)"
```

with:

```kotlin
            "kept=$keptForOwner, own=$ownRequest, hold=$hold, ending=$goalEnding, goalRecord=$goalRecord, goalCommand=$goalCommand, behind=$waitsBehindCommand, " +
            "model=$model)"
```

- [ ] **Step 3: The machine's rules**

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/machine/ConversationMachine.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
            ConversationEvent.HistoryDeleted -> close(state, keep = false)
        }
        return persisted(QuietRules.settle(step, now), state)
```

with:

```kotlin
            ConversationEvent.HistoryDeleted -> close(state, keep = false)
            // Spec 22.2.6: the choice counts from the next round; a pin that fell back goes back to Auto only while it is
            // the choice, so that a newer pin stays.
            is ConversationEvent.ModelChosen -> MachineStep(state.copy(model = event.choice))
            is ConversationEvent.ModelFellBack -> MachineStep(if (state.model == event.choice) state.copy(model = ModelChoice.Auto) else state)
        }
        return persisted(QuietRules.settle(step, now), state)
```

replace:

```kotlin
                commands = snapshot.records.size,
                quiet = QuietClock.Off,
                closeAfterWork = false,
            )
            reply(opened, run.command, event.sentence)
```

with:

```kotlin
                commands = snapshot.records.size,
                quiet = QuietClock.Off,
                closeAfterWork = false,
                model = snapshot.model,
            )
            reply(opened, run.command, event.sentence)
```

replace:

```kotlin
            replyChannel = snapshot.replyChannel,
        )
        val goal = snapshot.goal ?: run {
```

with:

```kotlin
            replyChannel = snapshot.replyChannel,
            model = snapshot.model,
        )
        val goal = snapshot.goal ?: run {
```

replace:

```kotlin
            quiet = QuietClock.Off,
            closeAfterWork = false,
        )
        return MachineStep(closed, listOf(ConversationEffect.Close(id, keep)))
```

with:

```kotlin
            quiet = QuietClock.Off,
            closeAfterWork = false,
            model = ModelChoice.Auto,
        )
        return MachineStep(closed, listOf(ConversationEffect.Close(id, keep)))
```

and replace:

```kotlin
        (state.quiet as? QuietClock.Running)?.sinceWall,
        state.replyChannel,
    )
}
```

with:

```kotlin
        (state.quiet as? QuietClock.Running)?.sinceWall,
        state.replyChannel,
        state.model,
    )
}
```

- [ ] **Step 4: Each round's choice, and its fallback**

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/GoalEnvironment.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
/**
 * One round to prepare: the input's [command] number, the debug hook's [options] (`live`, `model`), and the round's own
 * [owner], [goal] and [history], which the environment puts into the agent's ports.
 */
class RoundStart(
    val command: Int,
    val options: Map<String, String>,
    val owner: OwnerPort,
    val goal: GoalPort,
    val history: HistoryPort,
    val purpose: RoundPurpose,
) {
    override fun toString(): String = "RoundStart(command=$command, options=${options.keys.sorted()}, purpose=$purpose)"
}
```

with:

```kotlin
/**
 * One round to prepare: the input's [command] number, the debug hook's [options] (`live`, `model`), the round's own
 * [owner], [goal] and [history], which the environment puts into the agent's ports, and the conversation's [model] choice,
 * which the environment resolves into the round's model (spec 22.2.6; plan 8B).
 */
class RoundStart(
    val command: Int,
    val options: Map<String, String>,
    val owner: OwnerPort,
    val goal: GoalPort,
    val history: HistoryPort,
    val purpose: RoundPurpose,
    val model: ModelChoice,
) {
    override fun toString(): String = "RoundStart(command=$command, options=${options.keys.sorted()}, purpose=$purpose, model=$model)"
}
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/GoalRequests.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
    val waiting: Int,
    val stored: suspend () -> Unit,
) {
```

with:

```kotlin
    val waiting: Int,
    val stored: suspend () -> Unit,
    val model: ModelChoice,
) {
```

and in the KDoc of `RoundPlan`, replace:

```kotlin
 * sees them. toString prints no words.
 */
class RoundPlan(
```

with:

```kotlin
 * sees them. [model] is the conversation's model choice when the round starts (spec 22.2.6; plan 8B). toString prints no
 * words.
 */
class RoundPlan(
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/RunningGoal.kt`, add the import `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
    fun waitsBehindCommand(waits: Boolean)

    fun ended(end: RoundEnd)
}
```

with:

```kotlin
    fun waitsBehindCommand(waits: Boolean)

    /** The round could not use the pinned model [choice] and runs as Auto (spec 22.2.6; plan 8B). Must not block. */
    fun modelFellBack(choice: ModelChoice.Pinned)

    fun ended(end: RoundEnd)
}
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/GoalRunner.kt`, add the imports `dev.kestrel.agent.port.ModelChoice` and `dev.kestrel.agent.transcript.RunChoice`, and replace:

```kotlin
        val setup = environment.prepare(RoundStart(0, emptyMap(), owner, NoGoal, NoHistory, RoundPurpose.ROUTINE))
```

with:

```kotlin
        val setup = environment.prepare(RoundStart(0, emptyMap(), owner, NoGoal, NoHistory, RoundPurpose.ROUTINE, ModelChoice.Auto))
```

and replace:

```kotlin
            when (val setup = environment.prepare(RoundStart(goal.command, plan.options, owner, taking, searched(plan), RoundPurpose.GOAL))) {
                is RoundSetup.Refused -> {
                    result = TaskReport(setup.end)
                    refused = setup.sentence
                }
                is RoundSetup.Ready -> {
                    ready = setup
                    act(goal, plan, setup) { result = it }
                }
            }
```

with:

```kotlin
            when (val setup = environment.prepare(RoundStart(goal.command, plan.options, owner, taking, searched(plan), RoundPurpose.GOAL, plan.model))) {
                is RoundSetup.Refused -> {
                    result = TaskReport(setup.end)
                    refused = setup.sentence
                }
                is RoundSetup.Ready -> {
                    ready = setup
                    // Spec 22.2.6: a pinned model that can no longer be used runs as Auto, and the conversation goes back to Auto.
                    val pin = plan.model as? ModelChoice.Pinned
                    if (pin != null && setup.ports.model.model.choice == RunChoice.FELL_BACK) goal.listener.modelFellBack(pin)
                    act(goal, plan, setup) { result = it }
                }
            }
```

Create `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/LiveScreenshots.kt`:

```kotlin
package dev.kestrel.conversation.transcript

import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.providers.chat.Part
import java.util.concurrent.ConcurrentHashMap

/**
 * The screenshots of the runs that live (spec 22.2.1; plan 8B): each result that carried one keeps its bytes here, as they
 * went to the provider, with their black boxes and numbers, until its run's end, so that the conversation screen shows a
 * screenshot only while its run is in memory. Nothing of it is stored or logged. The engine's loop gives it the events;
 * the screen reads it from its own thread.
 */
class LiveScreenshots {
    private val images = ConcurrentHashMap<Pair<String, String>, Part.Image>()

    /** A run's [event]: a result with a screenshot keeps it, and the run's end lets go of every screenshot of the run. */
    fun seen(event: TurnEvent) {
        when (event) {
            is TurnEvent.ResultSent -> event.image?.let { images[event.run to event.call] = it }
            is TurnEvent.RunEnded -> images.keys.removeAll { it.first == event.run }
            else -> Unit
        }
    }

    /** The screenshot of call [call] of run [run], while the run lives. */
    fun image(run: String, call: String): Part.Image? = images[run to call]

    override fun toString(): String = "LiveScreenshots(images=${images.size})"
}
```

- [ ] **Step 5: The engine**

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/engine/ConversationEngine.kt`, add the imports `dev.kestrel.agent.port.ModelChoice`, `dev.kestrel.conversation.transcript.LiveScreenshots` and `dev.kestrel.providers.chat.Part`, and replace:

```kotlin
 * Kestrel's process is stored. While a switch or the settings page's "Delete history" holds the writes, the events wait
 * with them.
 */
```

with:

```kotlin
 * Kestrel's process is stored. While a switch or the settings page's "Delete history" holds the writes, the events wait
 * with them. The screenshots that the open conversation's runs send stay in memory until each run's end ([screenshot];
 * plan 8B), and the conversation's model choice is the state's, which each round's plan reads when it starts.
 */
```

replace:

```kotlin
    // The transcript's events on their way to the store (plan 8A): the loop adds and takes them, the writer writes them.
    private val transcriptQueue = TranscriptQueue(transcript, report)
```

with:

```kotlin
    // The transcript's events on their way to the store (plan 8A): the loop adds and takes them, the writer writes them.
    private val transcriptQueue = TranscriptQueue(transcript, report)

    // The running runs' screenshots, in memory only (plan 8B): the loop gives them the events, the screen reads them.
    private val screenshots = LiveScreenshots()
```

replace:

```kotlin
    /** The hook `conversation-control do=expire` (design 14.4). */
    fun endQuietTime() = post(ConversationEvent.EndQuietTime)
```

with:

```kotlin
    /** The hook `conversation-control do=expire` (design 14.4). */
    fun endQuietTime() = post(ConversationEvent.EndQuietTime)

    /** The conversation screen's model picker (spec 22.2.6; plan 8B): [choice] counts from the next round. Any thread. */
    fun chooseModel(choice: ModelChoice) = post(ConversationEvent.ModelChosen(choice))

    /** The screenshot that call [call] of run [run] sent, while that run lives (spec 22.2.1; plan 8B). Any thread. */
    fun screenshot(run: String, call: String): Part.Image? = screenshots.image(run, call)
```

replace:

```kotlin
    private fun turn(message: Message.Turn) {
        message.done?.let(unsaved::add)
        if (message.conversation == recordsOf) queue(message.conversation, message.record, listOf(message.event))
    }
```

with:

```kotlin
    private fun turn(message: Message.Turn) {
        message.done?.let(unsaved::add)
        if (message.conversation != recordsOf) return
        (message.event as? TranscriptEvent.Run)?.let { screenshots.seen(it.event) }
        queue(message.conversation, message.record, listOf(message.event))
    }
```

replace:

```kotlin
        zone = clock.zone(),
        waiting = goal.inbox.pending().size,
        stored = ::stored,
    )
```

with:

```kotlin
        zone = clock.zone(),
        waiting = goal.inbox.pending().size,
        stored = ::stored,
        model = state.model,
    )
```

replace:

```kotlin
        override fun waitsBehindCommand(waits: Boolean) {
            inbox.trySend(Message.BehindCommand(conversation, record, waits))
        }
```

with:

```kotlin
        override fun waitsBehindCommand(waits: Boolean) {
            inbox.trySend(Message.BehindCommand(conversation, record, waits))
        }

        override fun modelFellBack(choice: ModelChoice.Pinned) = post(ConversationEvent.ModelFellBack(choice))
```

replace:

```kotlin
        quietSinceWall = (state.quiet as? QuietClock.Running)?.sinceWall,
        replyChannel = state.replyChannel,
    )
```

with:

```kotlin
        quietSinceWall = (state.quiet as? QuietClock.Running)?.sinceWall,
        replyChannel = state.replyChannel,
        model = state.model,
    )
```

and replace:

```kotlin
            waitsBehindCommand = own && roundBehindCommand && current.goal?.phase in WORKING,
        )
```

with:

```kotlin
            waitsBehindCommand = own && roundBehindCommand && current.goal?.phase in WORKING,
            model = current.model,
        )
```

- [ ] **Step 6: The fixtures' environment resolves the choice**

In `core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/FakeGoalEnvironment.kt`, add the imports `dev.kestrel.agent.port.ModelChoice` and `dev.kestrel.agent.transcript.RunChoice`, and replace:

```kotlin
 * of requests so far: a test may steer or touch there. [sentenceOf] is the sentence of every report.
 */
```

with:

```kotlin
 * of requests so far: a test may steer or touch there. [sentenceOf] is the sentence of every report. Each round's model
 * resolves the round's choice as [resolved] says, or else as a usable pin would: pinned for a pinned model, Auto for Auto
 * (plan 8B).
 */
```

replace:

```kotlin
    var beforeCall: suspend (Int) -> Unit = {}
    var afterCall: (Int) -> Unit = {}

    private val watched: ModelPort = Watched(model, { beforeCall(it) }) { afterCall(it) }

    override suspend fun prepare(start: RoundStart): RoundSetup {
        starts += start
        refusal?.let { return it }
        val ports = AgentPorts(screen, eyes, data, start.owner, watched, apps, memory, log, clock, start.goal, start.history)
```

with:

```kotlin
    var beforeCall: suspend (Int) -> Unit = {}
    var afterCall: (Int) -> Unit = {}
    var resolved: RunChoice? = null

    override suspend fun prepare(start: RoundStart): RoundSetup {
        starts += start
        refusal?.let { return it }
        val choice = resolved ?: if (start.model is ModelChoice.Pinned) RunChoice.PINNED else RunChoice.AUTO
        val watched: ModelPort = Watched(model, choice, { beforeCall(it) }) { afterCall(it) }
        val ports = AgentPorts(screen, eyes, data, start.owner, watched, apps, memory, log, clock, start.goal, start.history)
```

and replace:

```kotlin
    private class Watched(
        private val scripted: ScriptedModel,
        private val before: suspend (Int) -> Unit,
        private val after: (Int) -> Unit,
    ) : ModelPort {
        override val model: ModelInfo get() = scripted.model
```

with:

```kotlin
    private class Watched(
        private val scripted: ScriptedModel,
        private val choice: RunChoice,
        private val before: suspend (Int) -> Unit,
        private val after: (Int) -> Unit,
    ) : ModelPort {
        override val model: ModelInfo get() = scripted.model.copy(choice = choice)
```

- [ ] **Step 7: Run the tests**

Run: `scripts\gradle.ps1 :core:conversation:test :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL; `:core:conversation` C₀ + 9 tests, none failed; `:app` A₀ tests, none failed (`StandInRoundTest` with its rounds' choice). `:app`'s main code compiles unchanged: `AppGoalEnvironment` reads `start.options` and passes no `RoundStart`, and Task 4 reads `start.model`.

- [ ] **Step 8: Commit**

```powershell
git add core/conversation/src/main/kotlin/dev/kestrel/conversation/machine/ConversationState.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/machine/ConversationEvent.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/machine/ConversationMachine.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/model/ConversationSnapshot.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/engine/ConversationEngine.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/engine/ConversationView.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/GoalEnvironment.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/GoalRequests.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/GoalRunner.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/goal/RunningGoal.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/LiveScreenshots.kt core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/FakeGoalEnvironment.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/machine/ConversationMachineTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/engine/ConversationEngineTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/GoalRunnerTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/GoalRequestsTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/goal/ScreenTakingGoalTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/model/ModelTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/LiveScreenshotsTest.kt app/src/testDebug/kotlin/dev/kestrel/app/debug/StandInRoundTest.kt
git commit -m "feat(conversation): the model choice per conversation, stored, continued, given to each round and reset when a pin fell back, and the running runs' screenshots in memory; :core:conversation +9 (plan 8B)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 3: The transcript's reads for the screen

**Files:**
- Modify: `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TurnSummary.kt`, `transcript/TranscriptCodec.kt`, `transcript/TranscriptArchive.kt`, `transcript/TranscriptStore.kt`, `core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryTranscript.kt`, `core/privacy/src/main/kotlin/dev/kestrel/privacy/db/TurnEventRow.kt`, `core/privacy/src/main/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStore.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchive.kt`
- Test: `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptCodecTest.kt`, `transcript/TranscriptStoreTest.kt`, `core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStoreTest.kt`, `core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/KestrelDatabaseTest.kt`

**Interfaces:**
- Consumes: Task 1's `RunStarted.choice` and `cost`, `RequestSent.name` and `RunEnded.models`; plan 8A's store.
- Produces: `TurnSummary.tools` (a response's calls' tools, in their order), `TurnSummary.choice`, `TurnSummary.cost` (a run's start), `TurnSummary.modelName` (a request's) and `TurnSummary.models` (a run's end); `TranscriptCodec.Encoded.shown`; `TranscriptArchive.before(conversation, beforeSeq, limit)` and `ofKinds(conversation, kinds)`; `TranscriptStore.before(conversation, beforeSeq, limit = PAGE)`, `TranscriptStore.runs(conversation)` and `TranscriptStore.appended: SharedFlow<StoredEvents>`; `StoredEvents(conversation, events)`; `TurnEventDao.before` and `ofKinds`, `TurnEventArchiveStore.before` and `ofKinds`.

Counts: `:core:conversation` + 4 (369 after Task 2's 365: `TranscriptCodecTest` 9 + 1, `TranscriptStoreTest` 5 + 3); `:core:privacy` JVM P₀ + 1 (120 with P₀ = 119: `TurnEventArchiveStoreTest` 7 + 1); `:core:privacy` device PD₀ + 1 (48 with PD₀ = 47: `KestrelDatabaseTest` 19 + 1).

The screen opens a conversation at its newest events and reads older pages as the owner scrolls up (main spec 22.2.4), so the store reads the page before a number as well as after it. A turn's footer and the conversation's total sum the runs' ends (main spec 22.2.1 and 22.2.6); reading the runs' starts and ends alone keeps that to one or two rows per run, also for a goal of 2,000 steps. The newest events "come from memory as they arrive": the store gives each append's summaries, as it encoded them, to whoever listens, so the open screen draws them without reading the table again. A collapsed row needs the tools of a response's calls (its running rows), and a footer the models' names and the cost's unit; the summary keeps them.

- [ ] **Step 1: Write the failing tests**

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptCodecTest.kt`, add the imports `dev.kestrel.agent.transcript.CostUnit`, `dev.kestrel.agent.transcript.ModelCall`, `dev.kestrel.agent.transcript.RunChoice` and `kotlinx.serialization.json.buildJsonObject`, and replace:

```kotlin
    // Spec 22.2.3: at most 256 KB of details and 64 KB compressed; the longest texts are shortened until both hold.
```

with:

```kotlin
    // Plan 8B: a summary holds what a collapsed row and a turn's footer show: a run's choice and cost unit, a request's
    // model name, a response's tools in their order and a run's models; the encoding gives the same summary from memory.
    @Test
    fun aSummaryHoldsTheChoiceTheModelsAndTheToolsAndTheEncodingGivesItFromMemory() {
        val usage = TokenUsage(1_000, 50, 500, 0, 0, estimated = false)
        val events = listOf(
            TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "Copilot", "light", "versatile", choice = RunChoice.PINNED, cost = CostUnit.DOLLARS),
            TurnEvent.RequestSent(run, 1, 1, ModelRole.LIGHTWEIGHT, "gpt-6-luna", name = "GPT-6 Luna"),
            TurnEvent.ResponseReceived(
                run, 1, 900, null, ThinkingKind.NONE, null,
                listOf(ModelCall("c1", "tap", buildJsonObject {}), ModelCall("c2", "say", buildJsonObject {})),
                null, StopReason.TOOL_CALL, usage, 0.3, 0.003, costEstimated = false, hidden = false,
            ),
            TurnEvent.RunEnded(run, EndReason.FINISHED, false, 1, 1, 2_000, 2_500, 0.3, usage, models = listOf("GPT-6 Luna", "Claude Sonnet 5.5")),
        ).map(TranscriptEvent::Run)

        val summaries = events.map { TranscriptCodec.encode(it) }.map { encoded ->
            assertEquals(encoded.shown, TranscriptCodec.summary(encoded.summary))
            encoded.shown
        }

        assertEquals(RunChoice.PINNED to CostUnit.DOLLARS, summaries[0].choice to summaries[0].cost)
        assertEquals("GPT-6 Luna" to "gpt-6-luna", summaries[1].modelName to summaries[1].model)
        assertEquals(listOf("tap", "say"), summaries[2].tools)
        assertEquals(listOf("GPT-6 Luna", "Claude Sonnet 5.5"), summaries[3].models)
    }

    // Spec 22.2.3: at most 256 KB of details and 64 KB compressed; the longest texts are shortened until both hold.
```

In `core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptStoreTest.kt`, add the imports `dev.kestrel.agent.EndReason`, `dev.kestrel.agent.transcript.TokenUsage`, `kotlinx.coroutines.flow.toList`, `kotlinx.coroutines.launch` and `kotlinx.coroutines.test.UnconfinedTestDispatcher`, and replace:

```kotlin
    // Plan 8A: an append that fails reaches its caller, the engine's queue, which tries its events again; it numbered
```

with:

```kotlin
    // Spec 22.2.4; plan 8B: the screen opens at the newest events and reads the page before them as the owner scrolls up.
    @Test
    fun beforeReadsTheNewestPageBeforeANumberInOrder() = runTest {
        store.append(a, (1..150).map { line(a, "Line $it") })

        val newest = store.before(a, beforeSeq = Long.MAX_VALUE)
        val older = store.before(a, beforeSeq = newest.first().seq)

        assertEquals((51L..150L).toList(), newest.map { it.seq })
        assertEquals((1L..50L).toList(), older.map { it.seq })
        assertEquals("Line 50", older.last().summary!!.text)
        assertTrue(store.before(a, beforeSeq = 1).isEmpty())
    }

    // Plan 8B: a turn's footer and the conversation's total read the runs' starts and ends alone.
    @Test
    fun runsReadOnlyTheStartsAndEndsOfTheRuns() = runTest {
        val run = "fedcba9876543210fedcba9876543210"
        val started = TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "copilot", "light", "versatile"))
        val ended = TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FINISHED, false, 1, 1, 2_000, 2_500, 0.3, TokenUsage.NONE))
        store.append(a, listOf(line(a, "Said"), PendingEvent(a, 1, started, 8), line(a, "Again"), PendingEvent(a, 1, ended, 9)))

        assertEquals(listOf(EventKind.RUN_STARTED to 2L, EventKind.RUN_ENDED to 4L), store.runs(a).map { it.kind to it.seq })
        assertTrue(store.runs(b).isEmpty())
    }

    // Spec 22.2.4: the open command's newest events come from memory as they arrive: each append gives its summaries with
    // their numbers, as a page would read them; an append that stored nothing gives nothing.
    @Test
    fun anAppendGivesItsStoredSummariesFromMemory() = runTest {
        val seen = mutableListOf<StoredEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { store.appended.toList(seen) }
        val gone = ConversationId("00000000000000000000000000000000")

        store.append(a, listOf(line(a, "First"), line(a, "Second")))
        store.append(gone, listOf(line(gone, "Too late")))

        val given = seen.single()
        val read = store.page(a)
        assertEquals(a, given.conversation)
        assertEquals(read.map { it.id to it.seq }, given.events.map { it.id to it.seq })
        assertEquals(read.map { it.summary }, given.events.map { it.summary })
        assertEquals(listOf(EventKind.KESTREL_LINE, EventKind.KESTREL_LINE), given.events.map { it.kind })
    }

    // Plan 8A: an append that fails reaches its caller, the engine's queue, which tries its events again; it numbered
```

In `core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStoreTest.kt`, replace:

```kotlin
    // Spec 22.2.3; plan 8A: each column is bound to its row's id and its own name, so neither can be moved.
```

with:

```kotlin
    // Plan 8B: the page before a number reads the newest events first and gives them in their order, and the runs' starts
    // and ends read apart, each decrypted.
    @Test
    fun beforeAndOfKindsReadTheirEventsInOrderDecrypted() = runTest {
        store.append("a", listOf(event("e1"), event("e2"), PlainTurnEvent("s", "a", 1, "run-1", "run-started", 5, "started".encodeToByteArray(), "d".encodeToByteArray())), LIMIT)

        assertEquals(listOf("e2", "s"), store.before("a", beforeSeq = 4, limit = 2).map { it.id })
        assertEquals("summary of e1", store.before("a", beforeSeq = 2, limit = 10).single().summary!!.decodeToString())
        assertEquals(listOf("started"), store.ofKinds("a", setOf("run-started", "run-ended")).map { it.summary!!.decodeToString() })
    }

    // Spec 22.2.3; plan 8A: each column is bound to its row's id and its own name, so neither can be moved.
```

and in the same file replace:

```kotlin
    override fun details(conversation: String, seq: Long): TurnEventDetailsRead? =
```

with:

```kotlin
    override fun before(conversation: String, beforeSeq: Long, limit: Int): List<TurnEventSummaryRead> =
        rows.filter { it.conversationId == conversation && it.seq < beforeSeq }.sortedByDescending { it.seq }.take(limit)
            .map { TurnEventSummaryRead(it.id, it.seq, it.command, it.runId, it.kind, it.atMillis, it.summary, it.details == null) }

    override fun ofKinds(conversation: String, kinds: List<String>): List<TurnEventSummaryRead> =
        rows.filter { it.conversationId == conversation && it.kind in kinds }.sortedBy { it.seq }
            .map { TurnEventSummaryRead(it.id, it.seq, it.command, it.runId, it.kind, it.atMillis, it.summary, it.details == null) }

    override fun details(conversation: String, seq: Long): TurnEventDetailsRead? =
```

In `core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/KestrelDatabaseTest.kt`, replace:

```kotlin
    // Spec 22.2.3; plan 8A: every statement that deletes a conversation deletes its events (one conversation, the purge,
```

with:

```kotlin
    // Plan 8B: SQLite reads the newest events before a number, newest first, and the events of the asked kinds alone.
    @Test
    fun beforeReadsTheNewestEventsBeforeANumberAndOfKindsReadsOnlyThoseKinds() {
        db.conversationDao().write(listOf(conversation("a", 2, open = false)), emptyList(), IndexRowUpdate.Keep)
        val events = db.turnEventDao()
        val started = TurnEventRow("s", "a", 0, 1, "run-1", "run-started", 5, byteArrayOf(1), ByteArray(1))
        events.append("a", (1..5).map { event("e$it", "a") } + started, LIMIT)

        assertEquals(listOf(6L, 5L), events.before("a", beforeSeq = 7, limit = 2).map { it.seq })
        assertEquals(listOf(2L, 1L), events.before("a", beforeSeq = 3, limit = 10).map { it.seq })
        assertEquals(listOf("s"), events.ofKinds("a", listOf("run-started", "run-ended")).map { it.id })
    }

    // Spec 22.2.3; plan 8A: every statement that deletes a conversation deletes its events (one conversation, the purge,
```

Run: `scripts\gradle.ps1 :core:conversation:test :core:privacy:testDebugUnitTest`
Expected: FAIL, the compiler reports `Unresolved reference 'shown'`, `Unresolved reference 'before'`, `Unresolved reference 'runs'`, `Unresolved reference 'appended'` and `'before' overrides nothing`.

- [ ] **Step 2: The summary's new fields and the encoding's summary**

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TurnSummary.kt`, add the imports `dev.kestrel.agent.transcript.CostUnit` and `dev.kestrel.agent.transcript.RunChoice`, and replace:

```kotlin
 * - [text]: only ever text to show: a line's words, a result line, a routine's name, Kestrel's question or reason, or a
 *   message as the model got it, at most [TranscriptCodec.SUMMARY_TEXT] characters, the "…" of a cut included;
 * - [cut]: how many characters the event's own bound left out of its details.
 *
 * toString prints only kinds and counts.
 */
```

with:

```kotlin
 * - [text]: only ever text to show: a line's words, a result line, a routine's name, Kestrel's question or reason, or a
 *   message as the model got it, at most [TranscriptCodec.SUMMARY_TEXT] characters, the "…" of a cut included;
 * - [cut]: how many characters the event's own bound left out of its details;
 * - plan 8B's, for the screen: a run start's [choice] and its cost's unit ([cost]), a request's model name ([modelName]),
 *   the tools of a response's calls in their order ([tools]), and the names of a run's models ([models]).
 *
 * toString prints only kinds and counts.
 */
```

replace:

```kotlin
    val text: String? = null,
    val cut: Int = 0,
) {
    override fun toString(): String =
        "TurnSummary(ownerLine=$ownerLine, kestrelLine=$kestrelLine, runKind=$runKind, cause=$cause, status=$status, " +
            "decision=$decision, failure=$failure, message=$message, text=${text?.length}, end=$end, cut=$cut)"
```

with:

```kotlin
    val text: String? = null,
    val cut: Int = 0,
    val choice: RunChoice? = null,
    val cost: CostUnit? = null,
    val modelName: String? = null,
    val tools: List<String> = emptyList(),
    val models: List<String> = emptyList(),
) {
    override fun toString(): String =
        "TurnSummary(ownerLine=$ownerLine, kestrelLine=$kestrelLine, runKind=$runKind, cause=$cause, status=$status, " +
            "decision=$decision, failure=$failure, message=$message, text=${text?.length}, end=$end, cut=$cut, choice=$choice, " +
            "tools=${tools.size}, models=${models.size})"
```

replace:

```kotlin
            is TurnEvent.RunStarted -> TurnSummary(
                runKind = run.kind, cause = run.cause, provider = run.provider, lightweight = run.lightweight, versatile = run.versatile,
                text = run.routine?.let(::short), cut = cut,
            )
            is TurnEvent.RunInput -> TurnSummary(cut = cut)
            is TurnEvent.RequestSent -> TurnSummary(request = run.request, step = run.step, role = run.role, model = run.model, cut = cut)
            is TurnEvent.ResponseReceived -> TurnSummary(
                request = run.request, stop = run.stop, calls = run.calls.size, hidden = run.hidden, millis = run.latencyMillis,
                credits = run.credits, usd = run.usd, costEstimated = run.costEstimated, cut = cut,
            ).withTokens(run.usage)
```

with:

```kotlin
            is TurnEvent.RunStarted -> TurnSummary(
                runKind = run.kind, cause = run.cause, provider = run.provider, lightweight = run.lightweight, versatile = run.versatile,
                text = run.routine?.let(::short), cut = cut, choice = run.choice, cost = run.cost,
            )
            is TurnEvent.RunInput -> TurnSummary(cut = cut)
            is TurnEvent.RequestSent -> TurnSummary(request = run.request, step = run.step, role = run.role, model = run.model, cut = cut, modelName = run.name)
            is TurnEvent.ResponseReceived -> TurnSummary(
                request = run.request, stop = run.stop, calls = run.calls.size, hidden = run.hidden, millis = run.latencyMillis,
                credits = run.credits, usd = run.usd, costEstimated = run.costEstimated, cut = cut, tools = run.calls.map { it.name },
            ).withTokens(run.usage)
```

and replace:

```kotlin
            is TurnEvent.RunEnded -> TurnSummary(
                end = run.end, handedToAgent = run.handedToAgent, requests = run.requests, steps = run.steps, millis = run.workMillis,
                credits = run.credits, cut = cut,
            ).withTokens(run.usage)
```

with:

```kotlin
            is TurnEvent.RunEnded -> TurnSummary(
                end = run.end, handedToAgent = run.handedToAgent, requests = run.requests, steps = run.steps, millis = run.workMillis,
                credits = run.credits, cut = cut, models = run.models,
            ).withTokens(run.usage)
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptCodec.kt`, replace:

```kotlin
    /** An event's stored form. toString prints only sizes. */
    class Encoded(val summary: ByteArray, val details: ByteArray) {
        override fun toString(): String = "Encoded(summary=${summary.size} bytes, details=${details.size} bytes)"
    }
```

with:

```kotlin
    /**
     * An event's stored form, and the summary that [summary] holds as it is in memory ([shown]), which the store gives the
     * screen without reading it back (plan 8B). toString prints only sizes.
     */
    class Encoded(val summary: ByteArray, val details: ByteArray, val shown: TurnSummary) {
        override fun toString(): String = "Encoded(summary=${summary.size} bytes, details=${details.size} bytes)"
    }
```

and replace:

```kotlin
        val (details, cut) = fitted(json.encodeToJsonElement(TranscriptEvent.serializer(), event), compress)
        val summary = json.encodeToString(TurnSummary.serializer(), TurnSummary.of(event, cut)).encodeToByteArray()
        return Encoded(summary, details)
```

with:

```kotlin
        val (details, cut) = fitted(json.encodeToJsonElement(TranscriptEvent.serializer(), event), compress)
        val shown = TurnSummary.of(event, cut)
        return Encoded(json.encodeToString(TurnSummary.serializer(), shown).encodeToByteArray(), details, shown)
```

- [ ] **Step 3: The port's two reads, and the store's reads and its newest events**

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptArchive.kt`, replace:

```kotlin
    /** The summaries of [conversation]'s events after [afterSeq], in their order, at most [limit]. */
    suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead>
```

with:

```kotlin
    /** The summaries of [conversation]'s events after [afterSeq], in their order, at most [limit]. */
    suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead>

    /** The summaries of the newest [limit] of [conversation]'s events before [beforeSeq], in their order (plan 8B). */
    suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<TranscriptSummaryRead>

    /** The summaries of [conversation]'s events whose kind is one of [kinds], in their order (plan 8B). */
    suspend fun ofKinds(conversation: String, kinds: Set<String>): List<TranscriptSummaryRead>
```

In `core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptStore.kt`, add the imports `kotlinx.coroutines.channels.BufferOverflow`, `kotlinx.coroutines.flow.MutableSharedFlow`, `kotlinx.coroutines.flow.SharedFlow` and `kotlinx.coroutines.flow.asSharedFlow`, and replace:

```kotlin
/** An event read whole (spec 22.2.4). */
sealed interface EventDetails {
```

with:

```kotlin
/** The summaries of [events], which one append of [conversation] has just stored (plan 8B). toString prints only a count. */
class StoredEvents(val conversation: ConversationId, val events: List<EventSummary>) {
    override fun toString(): String = "StoredEvents(events=${events.size})"
}

/** An event read whole (spec 22.2.4). */
sealed interface EventDetails {
```

replace:

```kotlin
/**
 * The transcript of every conversation (spec 22.2; plan 8A) over [archive]: [append] encodes one conversation's events
 * ([TranscriptCodec]) and stores them in one transaction with its next numbers, within [CONVERSATION_DETAILS_BYTES] of
 * details; [page] reads the summaries in pages by `seq`; [details] reads one event whole. Each event gets a random 128-bit
 * id from [random]. The conversation's engine is its only writer, through its [TranscriptQueue].
 */
class TranscriptStore(private val archive: TranscriptArchive, private val random: SecureRandom = SecureRandom()) {
    /**
     * Stores [events], all of [conversation], in one transaction, and returns their numbers; or null, storing nothing, when
     * the conversation does not exist: a deletion took it, and its events with it. It throws, and stores nothing, when the
     * transaction failed.
     */
    suspend fun append(conversation: ConversationId, events: List<PendingEvent>): List<Long>? {
        require(events.all { it.conversation == conversation }) { "One append stores the events of one conversation" }
        if (events.isEmpty()) return emptyList()
        val rows = events.map { pending ->
            val encoded = TranscriptCodec.encode(pending.event)
            TranscriptRow(newId(), conversation.value, pending.command, pending.event.runId, pending.event.kind.wire, pending.atWall, encoded.summary, encoded.details)
        }
        return archive.append(conversation.value, rows, CONVERSATION_DETAILS_BYTES)
    }

    suspend fun page(conversation: ConversationId, afterSeq: Long = 0, limit: Int = PAGE): List<EventSummary> =
        archive.page(conversation.value, afterSeq, limit).map { read ->
            EventSummary(read.id, read.seq, read.command, read.runId, EventKind.ofWire(read.kind), read.atWall, read.summary?.let(TranscriptCodec::summary), read.removed)
        }
```

with:

```kotlin
/**
 * The transcript of every conversation (spec 22.2; plans 8A and 8B) over [archive]: [append] encodes one conversation's
 * events ([TranscriptCodec]) and stores them in one transaction with its next numbers, within [CONVERSATION_DETAILS_BYTES]
 * of details, and gives their summaries from memory to [appended]; [page] and [before] read the summaries in pages by
 * `seq`, [runs] the runs' starts and ends alone, and [details] one event whole. Each event gets a random 128-bit id from
 * [random]. The conversation's engine is its only writer, through its [TranscriptQueue]; the conversation screen reads it.
 */
class TranscriptStore(private val archive: TranscriptArchive, private val random: SecureRandom = SecureRandom()) {
    private val stored = MutableSharedFlow<StoredEvents>(extraBufferCapacity = APPENDED_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The summaries of each append that stored its events, as it encoded them, for the open screen (spec 22.2.4: "the open
     * command's newest events come from memory as they arrive"). A listener that falls behind loses the oldest; it reads the
     * numbers that it missed from [page], because every number of a conversation is one sequence.
     */
    val appended: SharedFlow<StoredEvents> = stored.asSharedFlow()

    /**
     * Stores [events], all of [conversation], in one transaction, and returns their numbers; or null, storing nothing, when
     * the conversation does not exist: a deletion took it, and its events with it. It throws, and stores nothing, when the
     * transaction failed.
     */
    suspend fun append(conversation: ConversationId, events: List<PendingEvent>): List<Long>? {
        require(events.all { it.conversation == conversation }) { "One append stores the events of one conversation" }
        if (events.isEmpty()) return emptyList()
        val encoded = events.map { TranscriptCodec.encode(it.event) }
        val rows = events.zip(encoded) { pending, form ->
            TranscriptRow(newId(), conversation.value, pending.command, pending.event.runId, pending.event.kind.wire, pending.atWall, form.summary, form.details)
        }
        val numbers = archive.append(conversation.value, rows, CONVERSATION_DETAILS_BYTES) ?: return null
        val summaries = rows.indices.map { i ->
            EventSummary(rows[i].id, numbers[i], rows[i].command, rows[i].runId, events[i].event.kind, rows[i].atWall, encoded[i].shown, removed = false)
        }
        stored.tryEmit(StoredEvents(conversation, summaries))
        return numbers
    }

    suspend fun page(conversation: ConversationId, afterSeq: Long = 0, limit: Int = PAGE): List<EventSummary> =
        archive.page(conversation.value, afterSeq, limit).map(::summaryOf)

    /** The newest [limit] summaries of [conversation]'s events before [beforeSeq], in their order (spec 22.2.4; plan 8B). */
    suspend fun before(conversation: ConversationId, beforeSeq: Long, limit: Int = PAGE): List<EventSummary> =
        archive.before(conversation.value, beforeSeq, limit).map(::summaryOf)

    /** The starts and ends of [conversation]'s runs, in their order, which the turns' footers and the total read (plan 8B). */
    suspend fun runs(conversation: ConversationId): List<EventSummary> =
        archive.ofKinds(conversation.value, RUN_KINDS).map(::summaryOf)

    private fun summaryOf(read: TranscriptSummaryRead) =
        EventSummary(read.id, read.seq, read.command, read.runId, EventKind.ofWire(read.kind), read.atWall, read.summary?.let(TranscriptCodec::summary), read.removed)
```

and replace:

```kotlin
        /** The compressed details that one conversation keeps at most (spec 22.2.3). */
        const val CONVERSATION_DETAILS_BYTES = 32L * 1024 * 1024

        private const val ID_BYTES = 16
```

with:

```kotlin
        /** The compressed details that one conversation keeps at most (spec 22.2.3). */
        const val CONVERSATION_DETAILS_BYTES = 32L * 1024 * 1024

        private const val ID_BYTES = 16

        // The appends that a listener of [appended] may fall behind by before it loses the oldest.
        private const val APPENDED_BUFFER = 64

        private val RUN_KINDS = setOf(EventKind.RUN_STARTED.wire, EventKind.RUN_ENDED.wire)
```

In `core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryTranscript.kt`, replace:

```kotlin
    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        of(conversation).filter { it.seq > afterSeq }.take(limit).map { row ->
            TranscriptSummaryRead(row.id, row.seq, row.command, row.runId, row.kind, row.atWall, if (row.id in unreadable) null else row.summary.copyOf(), row.details == null)
        }
```

with:

```kotlin
    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        of(conversation).filter { it.seq > afterSeq }.take(limit).map(::read)

    override suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        of(conversation).filter { it.seq < beforeSeq }.takeLast(limit).map(::read)

    override suspend fun ofKinds(conversation: String, kinds: Set<String>): List<TranscriptSummaryRead> =
        of(conversation).filter { it.kind in kinds }.map(::read)

    private fun read(row: Row) =
        TranscriptSummaryRead(row.id, row.seq, row.command, row.runId, row.kind, row.atWall, if (row.id in unreadable) null else row.summary.copyOf(), row.details == null)
```

- [ ] **Step 4: The table's two queries, its store and the app's adapter**

In `core/privacy/src/main/kotlin/dev/kestrel/privacy/db/TurnEventRow.kt`, replace:

```kotlin
    /** The details of [conversation]'s event [seq], or null when there is no such event. */
```

with:

```kotlin
    /** The newest [limit] summaries of [conversation]'s events before [beforeSeq], newest first (plan 8B). */
    @Query("SELECT id, seq, command, run_id, kind, at_millis, summary, details IS NULL AS removed FROM turn_events WHERE conversation_id = :conversation AND seq < :beforeSeq ORDER BY seq DESC LIMIT :limit")
    abstract fun before(conversation: String, beforeSeq: Long, limit: Int): List<TurnEventSummaryRead>

    /** The summaries of [conversation]'s events whose kind is one of [kinds], in their order (plan 8B). */
    @Query("SELECT id, seq, command, run_id, kind, at_millis, summary, details IS NULL AS removed FROM turn_events WHERE conversation_id = :conversation AND kind IN (:kinds) ORDER BY seq ASC")
    abstract fun ofKinds(conversation: String, kinds: List<String>): List<TurnEventSummaryRead>

    /** The details of [conversation]'s event [seq], or null when there is no such event. */
```

In `core/privacy/src/main/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStore.kt`, replace:

```kotlin
    /** The details of [conversation]'s event [seq], decrypted. */
```

with:

```kotlin
    /** The newest [limit] summaries of [conversation]'s events before [beforeSeq], in their order, each decrypted (plan 8B). */
    suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<StoredTurnSummary> =
        withContext(dispatcher) {
            dao.before(conversation, beforeSeq, limit).asReversed().map { row ->
                ensureActive()
                summary(row)
            }
        }

    /** The summaries of [conversation]'s events whose kind is one of [kinds], in their order, each decrypted (plan 8B). */
    suspend fun ofKinds(conversation: String, kinds: Set<String>): List<StoredTurnSummary> =
        withContext(dispatcher) {
            dao.ofKinds(conversation, kinds.toList()).map { row ->
                ensureActive()
                summary(row)
            }
        }

    /** The details of [conversation]'s event [seq], decrypted. */
```

In `app/src/main/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchive.kt`, add the import `dev.kestrel.privacy.conversations.StoredTurnSummary`, and replace:

```kotlin
    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        table.page(conversation, afterSeq, limit).map { TranscriptSummaryRead(it.id, it.seq, it.command, it.runId, it.kind, it.atMillis, it.summary, it.removed) }
```

with:

```kotlin
    override suspend fun page(conversation: String, afterSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        table.page(conversation, afterSeq, limit).map(::read)

    override suspend fun before(conversation: String, beforeSeq: Long, limit: Int): List<TranscriptSummaryRead> =
        table.before(conversation, beforeSeq, limit).map(::read)

    override suspend fun ofKinds(conversation: String, kinds: Set<String>): List<TranscriptSummaryRead> =
        table.ofKinds(conversation, kinds).map(::read)

    private fun read(it: StoredTurnSummary) = TranscriptSummaryRead(it.id, it.seq, it.command, it.runId, it.kind, it.atMillis, it.summary, it.removed)
```

- [ ] **Step 5: Run the JVM tests, and check that the schema stays**

Run: `scripts\gradle.ps1 :core:conversation:test :core:privacy:testDebugUnitTest :app:testDebugUnitTest; git status --short core/privacy/schemas`
Expected: BUILD SUCCESSFUL; `:core:conversation` + 4 tests and `:core:privacy` JVM P₀ + 1 tests, none failed; `:app` A₀ tests, none failed; `git status` prints nothing for `core/privacy/schemas`: two queries change no schema, so Room wrote no new file and `5.json` is as it was.

- [ ] **Step 6: Run the database's device test on kestrel-api37**

The controller holds the emulator's lock. `:core:privacy`'s library tests never install Kestrel.

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\connected-test.ps1 -Serial emulator-5554 :core:privacy:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.privacy.KestrelDatabaseTest'; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: BUILD SUCCESSFUL and `exit: 0`; `KestrelDatabaseTest` 20 tests, none failed; the script reports no change of Kestrel's install, of the Google accounts or of Kestrel's profiles.

- [ ] **Step 7: Commit**

```powershell
git add core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TurnSummary.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptCodec.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptArchive.kt core/conversation/src/main/kotlin/dev/kestrel/conversation/transcript/TranscriptStore.kt core/conversation/src/testFixtures/kotlin/dev/kestrel/conversation/testing/MemoryTranscript.kt core/privacy/src/main/kotlin/dev/kestrel/privacy/db/TurnEventRow.kt core/privacy/src/main/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStore.kt app/src/main/kotlin/dev/kestrel/app/conversation/RoomTranscriptArchive.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptCodecTest.kt core/conversation/src/test/kotlin/dev/kestrel/conversation/transcript/TranscriptStoreTest.kt core/privacy/src/test/kotlin/dev/kestrel/privacy/conversations/TurnEventArchiveStoreTest.kt core/privacy/src/androidTest/kotlin/dev/kestrel/privacy/KestrelDatabaseTest.kt
git commit -m "feat(conversation): the transcript's reads for the screen: the page before a number, the runs' starts and ends, the newest events from memory, and the summary's choice, models and tools; :core:conversation +4, :core:privacy +1, device +1 (plan 8B)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 4: The picker's choices and each round's model

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/agent/PinnedModels.kt`, `app/src/test/kotlin/dev/kestrel/app/agent/PinnedModelsTest.kt`
- Modify: `core/providers/src/main/kotlin/dev/kestrel/providers/client/ProfileClient.kt`, `app/src/main/kotlin/dev/kestrel/app/agent/AppModels.kt`, `app/src/main/kotlin/dev/kestrel/app/agent/AppModelPort.kt`, `app/src/main/kotlin/dev/kestrel/app/agent/RoundModels.kt`, `app/src/main/kotlin/dev/kestrel/app/agent/AppGoalEnvironment.kt`, `app/src/main/kotlin/dev/kestrel/app/AppGraph.kt`
- Test: `core/providers/src/test/kotlin/dev/kestrel/providers/client/ProfileClientTest.kt`, `app/src/test/kotlin/dev/kestrel/app/agent/RoundModelsTest.kt`

**Interfaces:**
- Consumes: Task 1's `ModelChoice`, `RunChoice`, `ModelInfo.choice` and `ModelInfo.subscription`; Task 2's `RoundStart.model`.
- Produces: `ProfileClient`'s `roles` and `ProfileClient.withRoles(roles)`; `PinnedModels` (`profileModel`, `roles`, `models`, `choices`, `pinned`), `PickerProfile(profileId, name, models)` and `PickerModel(choice, name)`; `AppModels.port(lightweight, choice)`, `AppModels.runChoice(choice)` and `AppModels.choices()`; `ModelInfos.of` sets `subscription`; `RoundModels(debuggable, liveSession, profile, resolve)` and `RoundModels.choose(options, choice)`; `AppGraph.appModels`.

Counts: `:core:providers` R₀ + 1 (464 with R₀ = 463: `ProfileClientTest` 17 + 1); `:app` JVM A₀ + 6 (1,016 with A₀ = 1,010: `PinnedModelsTest` 5, `RoundModelsTest` 2 + 1).

The picker offers "one model of any of his profiles that takes tool calls" (main spec 22.2.6), and a round resolves the conversation's choice by the same rule, so that a model that the picker offered is one that a round can pin, and one that it no longer offers falls back: `PinnedModels` is that one rule. A model takes tool calls when the profile page offers it (`OfferedModels.rows`) and, with the owner's switches of that model when one of the profile's roles is it, its tools are native (`ModelEntries.withOwnerChoices`), as `TargetResolver` decides for every request. A pin resolves to its profile with both roles holding the pinned model (`PinnedModels.roles`), and one rule carries that to the provider: `ProfileClient` reads the profile from the applied setting on each call, for its hosts, its target and its price, so it gets the roles' rewrite as a function (`roles`) that it applies to that profile before it resolves the target and prices the answer. Every request of a pinned round therefore goes to the pinned model and is priced as that model, `ModelInfos` names the same model for the run's events, and the client still follows the owner's edits of the profile. The debug hook's lightweight model (`AppModels.withLightweight`) uses the same parameter instead of a target function of its own. An Auto round resolves its choice without the provider graph (`AppModels.runChoice`), so that the dry runs and the debug hooks never wait for the providers' store. Every profile's hosts are on the allowlist already (main spec 13.1): the picker adds no host. In a debug build, the round's model stays the scripted one, and the resolved choice still sets the run's rules (see "Changes to the design").

- [ ] **Step 1: Write the failing tests**

Create `app/src/test/kotlin/dev/kestrel/app/agent/PinnedModelsTest.kt`:

```kotlin
package dev.kestrel.app.agent

import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.CatalogLoader
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The models that a conversation may pin (spec 22.2.6; plan 8B), one rule for the picker and each round. */
class PinnedModelsTest {
    private val catalog = CatalogLoader.load(
        """{"schema": 1, "openclawCommit": "e6113549fe8800b4c736c5e8a131b47f2e015143", "providers": [
             {"id": "acme", "plugin": "acme", "label": "Acme", "style": "RESPONSES", "baseUrl": "https://api.acme.test/v1", "hosts": ["api.acme.test"],
              "authChoices": [{"choiceId": "acme-key", "method": "api-key", "label": "Key"}],
              "models": [{"id": "a", "name": "Acme A"}, {"id": "b", "name": "Acme B"}, {"id": "c", "name": "Acme C", "compat": {"supportsTools": false}}]}]}""",
        """{"schema": 1, "excludeProviders": [], "excludeAuthChoices": [],
            "choices": [{"provider": "acme", "choiceId": "acme-key", "method": "API_KEY"}],
            "providers": [], "localServers": [], "models": [], "freeModels": [],
            "unknownPrice": {"input": 5.0, "output": 25.0},
            "copilot": {"pricesCopiedOn": "2026-11-17", "pricesSource": "https://docs.github.com/", "models": [], "lightweight": [], "versatile": [],
                        "runtimeHeaders": {}, "ideHeaders": {}}}""",
    )

    private fun profile(id: String, providerId: String = "acme", light: ProfileModel = ProfileModel("a"), versatile: ProfileModel = ProfileModel("b")) =
        Profile(id, "Profile $id", providerId, "acme-key", AuthMethod.API_KEY, "key-$id", lightweight = light, versatile = versatile)

    // A model whose tools are not native, by the catalog or by the owner's "Use JSON actions" on its role, is not offered.
    @Test
    fun aProfilesModelsAreTheOfferedOnesThatTakeToolCalls() {
        assertEquals(listOf("a", "b"), PinnedModels.models(profile("p1"), catalog, emptyList()).map { it.id })
        val jsonB = profile("p2", versatile = ProfileModel("b", jsonActions = true))
        assertEquals(listOf("a"), PinnedModels.models(jsonB, catalog, emptyList()).map { it.id })
    }

    // The picker lists the profiles that can be used now, the default first, each with its models by their names.
    @Test
    fun thePickerListsTheUsableProfilesWithTheirModelsAndTheDefaultFirst() {
        val setting = ProvidersSetting(profiles = listOf(profile("p1"), profile("gone", providerId = "gone"), profile("p2")), defaultProfileId = "p2")

        val choices = PinnedModels.choices(setting, catalog) { emptyList() }

        assertEquals(listOf("p2", "p1"), choices.map { it.profileId })
        assertEquals(
            listOf(ModelChoice.Pinned("p2", "a") to "Acme A", ModelChoice.Pinned("p2", "b") to "Acme B"),
            choices.first().models.map { it.choice to it.name },
        )
        assertTrue(PinnedModels.choices(null, catalog) { emptyList() }.isEmpty())
    }

    // A pin's profile has both roles holding its model, with the owner's switches when one of the profile's roles is it.
    @Test
    fun aPinResolvesToItsProfileWithBothRolesHoldingItsModelAndTheOwnersSwitches() {
        val owners = ProfileModel("b", images = true)
        val setting = ProvidersSetting(profiles = listOf(profile("p1", versatile = owners)), defaultProfileId = "p1")

        val versatile = PinnedModels.pinned(ModelChoice.Pinned("p1", "b"), setting, catalog, emptyList())!!
        val light = PinnedModels.pinned(ModelChoice.Pinned("p1", "a"), setting, catalog, emptyList())!!

        assertEquals(owners to owners, versatile.lightweight to versatile.versatile)
        assertEquals(ProfileModel("a") to ProfileModel("a"), light.lightweight to light.versatile)
        assertEquals("p1", light.id)
    }

    // Spec 22.2.6: a pin whose profile was deleted or can no longer be used, or whose model no longer takes tool calls or is
    // no longer offered, resolves to nothing, and its round falls back to Auto.
    @Test
    fun aPinThatCanNoLongerBeUsedResolvesToNothing() {
        val setting = ProvidersSetting(profiles = listOf(profile("p1"), profile("gone", providerId = "gone")), defaultProfileId = "p1")

        assertNull(PinnedModels.pinned(ModelChoice.Pinned("deleted", "a"), setting, catalog, emptyList()))
        assertNull(PinnedModels.pinned(ModelChoice.Pinned("gone", "a"), setting, catalog, emptyList()))
        assertNull(PinnedModels.pinned(ModelChoice.Pinned("p1", "c"), setting, catalog, emptyList()))
        assertNull(PinnedModels.pinned(ModelChoice.Pinned("p1", "z"), setting, catalog, emptyList()))
        assertNull(PinnedModels.pinned(ModelChoice.Pinned("p1", "a"), null, catalog, emptyList()))
    }

    // Spec 22.2.6: the roles' rewrite follows the profile as it is stored now, with the owner's switches of the pinned
    // model, and the run's two models are the pinned one.
    @Test
    fun aPinsRolesHoldItsModelAndTheRunNamesItForBothRoles() {
        val stored = profile("p1", versatile = ProfileModel("b", images = true))

        val pinned = PinnedModels.roles("b")(stored)
        val info = ModelInfos.of(pinned, catalog.provider("acme"), emptyList())

        assertEquals(ProfileModel("b", images = true) to ProfileModel("b", images = true), pinned.lightweight to pinned.versatile)
        assertEquals("b" to "b", info.lightweight.id to info.versatile.id)
        assertEquals(ProfileModel("c") to ProfileModel("c"), PinnedModels.roles("c")(stored).let { it.lightweight to it.versatile })
    }
}
```

In `core/providers/src/test/kotlin/dev/kestrel/providers/client/ProfileClientTest.kt`, replace:

```kotlin
    @Test
    fun aSpendingThatCannotBeWrittenIsReportedByItsClassAndTheAnswerIsReturned() = runTest {
```

with:

```kotlin
    // Spec 22.2.6; plan 8B: a client whose roles hold another of the profile's models sends every request to that model
    // and prices it as that model, while the stored profile's roles stay as they are.
    @Test
    fun aClientWithRolesSendsEachRequestToTheirModelAndPricesItAsThatModel() = runTest {
        val pinned = ProfileModel("pinned-model", price = Price(input = 10.0, output = 20.0))
        val sent = mutableListOf<String>()
        val recording = object : ChatAdapter {
            override suspend fun complete(request: ChatRequest, target: ModelTarget): ChatResponse {
                sent += target.model.id
                return answer
            }
        }
        val stored = profile()
        val client = ProfileClient(
            stored, catalog, MutableStateFlow(ProvidersSetting(listOf(stored))),
            { current, role -> target().copy(model = ModelEntry(current.model(role).id, "Model")) }, { recording }, { true },
            spend = { id, _, credits, tokens -> spent += Triple(id, credits, tokens) }, limits = NoLimits, clock = { 1_800_000_000_000L },
        ).withRoles { current -> current.copy(lightweight = pinned, versatile = pinned) }

        val light = client.complete(ModelRole.LIGHTWEIGHT, request)
        client.complete(ModelRole.VERSATILE, request)

        assertEquals(listOf("pinned-model", "pinned-model"), sent)
        // 1,000 input tokens at $10 and 500 output tokens at $20 per million: $0.02, the pinned model's price.
        assertEquals(0.02, light.cost.usd, 1e-9)
        assertEquals("test-model", client.profile.lightweight.id)
    }

    @Test
    fun aSpendingThatCannotBeWrittenIsReportedByItsClassAndTheAnswerIsReturned() = runTest {
```

Replace the whole of `app/src/test/kotlin/dev/kestrel/app/agent/RoundModelsTest.kt` with:

```kotlin
package dev.kestrel.app.agent

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.transcript.RunChoice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** How a round's model is chosen (design D28 of sub-project 5; plans 7D and 8B). */
class RoundModelsTest {
    private val profileModel = ScriptedModel(emptyList())
    private val asked = mutableListOf<String?>()
    private val choices = mutableListOf<ModelChoice>()
    private var live = false
    private var profile: ModelPort? = profileModel
    private var resolved = RunChoice.AUTO

    private fun models(debuggable: Boolean) = RoundModels(debuggable, { live }, { lightweight, choice ->
        asked += lightweight
        choices += choice
        profile
    }) { resolved }

    @Test
    fun aReleaseBuildUsesTheDefaultProfileOrSaysThatNoneIsSetUp() = runTest {
        val release = models(debuggable = false)

        assertSame(profileModel, (release.choose(mapOf(RoundModels.MODEL to "gpt-5-mini"), ModelChoice.Auto) as RoundModels.Choice.Model).port)
        assertEquals(listOf<String?>(null), asked)

        profile = null
        assertEquals(RoundModels.Choice.Refused(AgentTexts.NO_PROFILE, EndReason.NO_PROFILE), release.choose(emptyMap(), ModelChoice.Auto))
    }

    @Test
    fun aDebugBuildRunsOnlyWithAScriptOrInALiveSitting() = runTest {
        val debug = models(debuggable = true)
        val refused = RoundModels.Choice.Refused(AgentTexts.couldNotStart(AgentTexts.TEST_BUILD), EndReason.NO_PROFILE)

        assertEquals(refused, debug.choose(emptyMap(), ModelChoice.Auto))
        // The hook's extra live counts only while a live sitting is open.
        assertEquals(refused, debug.choose(mapOf(RoundModels.LIVE to "true"), ModelChoice.Auto))

        live = true
        val chosen = debug.choose(mapOf(RoundModels.LIVE to "true", RoundModels.MODEL to "gpt-5-mini"), ModelChoice.Auto) as RoundModels.Choice.Model
        assertSame(profileModel, chosen.port)
        assertEquals(listOf<String?>("gpt-5-mini"), asked)

        live = false
        val script = ScriptedModel(emptyList())
        debug.modelOverride = script
        assertEquals(script.model, (debug.choose(emptyMap(), ModelChoice.Auto) as RoundModels.Choice.Model).port.model)
    }

    // Plan 8B: the conversation's choice reaches the profile's model; the debug build's scripted model keeps its transport
    // and takes the choice as it resolved, whose rules its run keeps.
    @Test
    fun theConversationsChoiceReachesTheProfileAndTheScriptedModelTakesItsResolvedChoice() = runTest {
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        models(debuggable = false).choose(emptyMap(), pin)
        assertEquals(listOf<ModelChoice>(pin), choices)

        val debug = models(debuggable = true)
        debug.modelOverride = ScriptedModel(emptyList())
        resolved = RunChoice.FELL_BACK

        assertEquals(RunChoice.FELL_BACK, (debug.choose(emptyMap(), pin) as RoundModels.Choice.Model).port.model.choice)
    }
}
```

Run: `scripts\gradle.ps1 :app:testDebugUnitTest`
Expected: FAIL, the compiler reports `Unresolved reference 'PinnedModels'` and that `choose` takes one argument.

- [ ] **Step 2: The one rule of the pinned models**

In `core/providers/src/main/kotlin/dev/kestrel/providers/client/ProfileClient.kt`, replace:

```kotlin
 * price, so that a client that sub-project 5 keeps follows the owner's edits, a new Copilot base and a new sign-in;
 * resolving the target has the limit of one attempt.
 */
```

with:

```kotlin
 * price, so that a client that sub-project 5 keeps follows the owner's edits, a new Copilot base and a new sign-in;
 * resolving the target has the limit of one attempt. [roles] rewrites the profile so read before its target and its
 * price, as a conversation's pinned model (spec 22.2.6) and the debug hook's lightweight model need; [withRoles] gives
 * this client with such a rewrite.
 */
```

replace:

```kotlin
    private val report: (String, Throwable) -> Unit = { _, _ -> },
) {
    private val prices = PriceTable(catalog)
```

with:

```kotlin
    private val report: (String, Throwable) -> Unit = { _, _ -> },
    private val roles: (Profile) -> Profile = { it },
) {
    private val prices = PriceTable(catalog)

    /** This client, with [rewrite] applied to the profile of each call before its target and its price (plan 8B). */
    fun withRoles(rewrite: (Profile) -> Profile): ProfileClient =
        ProfileClient(profile, catalog, applied, targets, adapters, localNetwork, spend, limits, clock, pause, report, rewrite)
```

and replace:

```kotlin
        val current = setting.profiles.first { it.id == profile.id }
```

with:

```kotlin
        // The roles' rewrite changes only the roles, so the checks of the sign-in below read the stored profile's.
        val current = roles(setting.profiles.first { it.id == profile.id })
```

Create `app/src/main/kotlin/dev/kestrel/app/agent/PinnedModels.kt`:

```kotlin
package dev.kestrel.app.agent

import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.providers.catalog.Catalog
import dev.kestrel.providers.catalog.ModelEntry
import dev.kestrel.providers.catalog.ToolMode
import dev.kestrel.providers.client.ModelEntries
import dev.kestrel.providers.client.OfferedModels
import dev.kestrel.providers.discovery.DiscoveredModel
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting

/** A model that the conversation screen's picker offers, by its name (spec 22.2.6; plan 8B). toString prints no name. */
internal data class PickerModel(val choice: ModelChoice.Pinned, val name: String) {
    override fun toString(): String = "PickerModel($choice, nameLength=${name.length})"
}

/** A profile in the picker, by the owner's name for it, with its models that take tool calls. toString prints no name. */
internal data class PickerProfile(val profileId: String, val name: String, val models: List<PickerModel>) {
    override fun toString(): String = "PickerProfile(profileId=$profileId, models=${models.size})"
}

/**
 * The models that a conversation may pin (spec 22.2.6; plan 8B): one rule for the picker and for each round. A model may
 * be pinned when its profile can be used now and offers it with tool calls, as the profile page offers it
 * (`OfferedModels`), with the owner's own switches of that model when one of the profile's roles is it
 * (`ModelEntries.withOwnerChoices`, as every request decides). A pin resolves to its profile with both roles holding the
 * pinned model, so that the round's requests all name it and its escalation never leaves it.
 */
internal object PinnedModels {
    /** [profile]'s model [modelId]: the owner's switches of a role that is that model, else the model alone. */
    fun profileModel(profile: Profile, modelId: String): ProfileModel =
        listOf(profile.lightweight, profile.versatile).firstOrNull { it.id == modelId } ?: ProfileModel(modelId)

    /**
     * The rewrite of a profile whose two roles then hold model [modelId], with the owner's switches of that model when one
     * of the profile's roles is it; `ProfileClient` applies it to the profile as stored at each call.
     */
    fun roles(modelId: String): (Profile) -> Profile = { profile ->
        val model = profileModel(profile, modelId)
        profile.copy(lightweight = model, versatile = model)
    }

    /** [profile]'s models that take tool calls, in the order in which its page offers them; [discovered] is its last list. */
    fun models(profile: Profile, catalog: Catalog, discovered: List<DiscoveredModel>): List<ModelEntry> =
        OfferedModels.rows(catalog, profile.providerId, profile.choiceId, discovered)
            .filter { ModelEntries.withOwnerChoices(it, profileModel(profile, it.id)).toolMode == ToolMode.NATIVE }

    /** The picker's profiles: each that can be used now and offers a model that takes tool calls, the default first. */
    fun choices(setting: ProvidersSetting?, catalog: Catalog, discovered: (String) -> List<DiscoveredModel>): List<PickerProfile> {
        setting ?: return emptyList()
        return setting.profiles
            .filter { setting.usable(it, catalog) }
            .sortedByDescending { it.id == setting.defaultProfileId }
            .map { profile ->
                PickerProfile(profile.id, profile.name, models(profile, catalog, discovered(profile.id)).map { PickerModel(ModelChoice.Pinned(profile.id, it.id), it.name) })
            }
            .filter { it.models.isNotEmpty() }
    }

    /**
     * [pin]'s profile with both roles holding its model, or null when the pin can no longer be used: its profile was
     * deleted or cannot be used now, or no longer offers the model with tool calls. [discovered] is that profile's last list.
     */
    fun pinned(pin: ModelChoice.Pinned, setting: ProvidersSetting?, catalog: Catalog, discovered: List<DiscoveredModel>): Profile? {
        val profile = setting?.profiles?.firstOrNull { it.id == pin.profileId } ?: return null
        if (!setting.usable(profile, catalog) || models(profile, catalog, discovered).none { it.id == pin.modelId }) return null
        return roles(pin.modelId)(profile)
    }
}
```

- [ ] **Step 3: Each round's model**

In `app/src/main/kotlin/dev/kestrel/app/agent/AppModelPort.kt`, replace:

```kotlin
        return ModelInfo(
            providerName = provider?.label ?: profile.providerId,
            providerId = profile.providerId,
            countsCredits = profile.countsCredits,
            localOllama = profile.localServer == LocalServerKind.OLLAMA,
            lightweight = role(ModelRole.LIGHTWEIGHT),
            versatile = role(ModelRole.VERSATILE),
        )
```

with:

```kotlin
        return ModelInfo(
            providerName = provider?.label ?: profile.providerId,
            providerId = profile.providerId,
            countsCredits = profile.countsCredits,
            localOllama = profile.localServer == LocalServerKind.OLLAMA,
            lightweight = role(ModelRole.LIGHTWEIGHT),
            versatile = role(ModelRole.VERSATILE),
            // Spec 10.6: a sign-in whose subscription pays for the requests counts tokens and no credits (plan 8B).
            subscription = provider?.authChoices?.firstOrNull { it.choiceId == profile.choiceId }?.settings?.planUsage == true,
        )
```

In `app/src/main/kotlin/dev/kestrel/app/agent/AppModels.kt`, add the imports `dev.kestrel.agent.port.ModelChoice` and `dev.kestrel.agent.transcript.RunChoice`, and replace:

```kotlin
/**
 * The default profile's models for a task (design D1, D5, D7 and D28 of sub-project 5): it waits up to 5 s for the store
 * to answer, because just after the process starts the repository answers null although a profile exists, and then
 * gives null only when no default profile is set up. A task's [port] with a lightweight model ID of its own (the debug
 * hook's extra `model`) gets a client that resolves that ID for the lightweight role and the profile's model for the
 * versatile one.
 */
internal class AppModels(
    private val providers: () -> ProviderGraph,
    private val applied: StateFlow<ProvidersSetting?>,
    private val discovered: suspend (profileId: String) -> List<DiscoveredModel>,
    private val cache: CacheState,
    private val report: (String, Throwable) -> Unit,
) {
    suspend fun port(lightweight: String?): ModelPort? {
        val graph = providers()
        withTimeoutOrNull(STORED_WAIT_MILLIS) { graph.stored.first { it != null } }
        val client = graph.repository.defaultClient() ?: return null
        val profile = client.profile
        val info = ModelInfos.of(profile, graph.catalog.provider(profile.providerId), discovered(profile.id), lightweight)
        val chosen = if (lightweight == null) client else withLightweight(graph, profile, lightweight)
        return AppModelPort(info, cache, chosen::complete)
    }
```

with:

```kotlin
/**
 * A task's models (design D1, D5, D7 and D28 of sub-project 5; spec 22.2.6): the conversation's pinned model when it can
 * still be used ([PinnedModels]), else the default profile's two models, and the run's choice says which ([RunChoice]).
 * It waits up to 5 s for the store to answer, because just after the process starts the repository answers null although
 * a profile exists, and then gives null only when no default profile is set up. A task's [port] with a lightweight model
 * ID of its own (the debug hook's extra `model`) gets a client that resolves that ID for the lightweight role and the
 * profile's model for the versatile one. [choices] gives the conversation screen's picker its models.
 */
internal class AppModels(
    private val providers: () -> ProviderGraph,
    private val applied: StateFlow<ProvidersSetting?>,
    private val discovered: suspend (profileId: String) -> List<DiscoveredModel>,
    private val cache: CacheState,
    private val report: (String, Throwable) -> Unit,
) {
    suspend fun port(lightweight: String?, choice: ModelChoice): ModelPort? {
        val graph = stored()
        // A pin's client sends every request to the pinned model and prices it as that model (ProfileClient's roles).
        val pinned = pinnedProfile(graph, choice)?.let { profile ->
            val roles = PinnedModels.roles(profile.lightweight.id)
            graph.repository.client(profile.id)?.withRoles(roles)?.let { PinnedClient(profile, it, roles) }
        }
        val client = pinned?.client ?: graph.repository.defaultClient() ?: return null
        val profile = pinned?.profile ?: client.profile
        val info = ModelInfos.of(profile, graph.catalog.provider(profile.providerId), discovered(profile.id), lightweight)
            .copy(choice = runChoice(choice, pinned != null))
        val chosen = if (lightweight == null) client else withLightweight(graph, profile, lightweight, pinned?.roles ?: { it })
        return AppModelPort(info, cache, chosen::complete)
    }

    /**
     * How [choice] resolves now; a debug build's scripted model takes it, so that its run keeps the choice's rules. Auto
     * needs no provider, so it never waits for the providers' store.
     */
    suspend fun runChoice(choice: ModelChoice): RunChoice {
        if (choice !is ModelChoice.Pinned) return RunChoice.AUTO
        return runChoice(choice, pinnedProfile(stored(), choice) != null)
    }

    /** The models that the conversation screen's picker offers now (spec 22.2.6; plan 8B). */
    suspend fun choices(): List<PickerProfile> {
        val graph = stored()
        val setting = graph.stored.value
        val lists = setting?.profiles.orEmpty().associate { it.id to discovered(it.id) }
        return PinnedModels.choices(setting, graph.catalog) { lists[it].orEmpty() }
    }

    // The provider graph once its store has answered, or after STORED_WAIT_MILLIS.
    private suspend fun stored(): ProviderGraph {
        val graph = providers()
        withTimeoutOrNull(STORED_WAIT_MILLIS) { graph.stored.first { it != null } }
        return graph
    }

    private suspend fun pinnedProfile(graph: ProviderGraph, choice: ModelChoice): Profile? {
        val pin = choice as? ModelChoice.Pinned ?: return null
        return PinnedModels.pinned(pin, graph.stored.value, graph.catalog, discovered(pin.profileId))
    }

    private fun runChoice(choice: ModelChoice, pinned: Boolean): RunChoice = when {
        choice !is ModelChoice.Pinned -> RunChoice.AUTO
        pinned -> RunChoice.PINNED
        else -> RunChoice.FELL_BACK
    }

    // A pin's profile with both roles holding its model, the client that applies those roles, and the roles' rewrite.
    private class PinnedClient(val profile: Profile, val client: ProfileClient, val roles: (Profile) -> Profile)
```

and replace:

```kotlin
    private fun withLightweight(graph: ProviderGraph, profile: Profile, lightweight: String) = ProfileClient(
        profile,
        graph.catalog,
        applied,
        { current, role ->
            val resolved = if (role == ModelRole.LIGHTWEIGHT) current.copy(lightweight = current.lightweight.copy(id = lightweight)) else current
            graph.resolver.resolve(resolved, role)
        },
        graph::adapter,
        graph.localNetwork,
        graph::addSpending,
        NO_LIMITS,
        report = report,
    )
```

with:

```kotlin
    // The debug hook's lightweight model over the round's [roles] (a pin's, or none), by the client's one rewrite of the
    // profile, so that its target and its price follow the same model.
    private fun withLightweight(graph: ProviderGraph, profile: Profile, lightweight: String, roles: (Profile) -> Profile) = ProfileClient(
        profile,
        graph.catalog,
        applied,
        graph.resolver::resolve,
        graph::adapter,
        graph.localNetwork,
        graph::addSpending,
        NO_LIMITS,
        report = report,
        roles = { current -> roles(current).let { it.copy(lightweight = it.lightweight.copy(id = lightweight)) } },
    )
```

In the same file, remove the import `dev.kestrel.providers.profiles.ModelRole`, which nothing in it uses any more.

Replace the whole of `app/src/main/kotlin/dev/kestrel/app/agent/RoundModels.kt` with:

```kotlin
package dev.kestrel.app.agent

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ModelInfo
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.transcript.RunChoice

/**
 * How a round's model is chosen (design D28 of sub-project 5; spec 22.2.6): a release build ([debuggable] false) always uses
 * the conversation's choice as [profile] resolves it: its pinned model, or the default profile's models. In a debuggable
 * build a round runs only with a model that a debug hook or a device test installed ([modelOverride]), or, with the hook's
 * extra `live`, while a live sitting is open ([liveSession]), with the extra `model` as its lightweight model; otherwise
 * it is refused, so that no plan step, device test or script can call a provider. An installed model keeps its transport
 * and takes the choice as [resolve] resolves it now, so that its run keeps the choice's rules (plan 8B).
 */
internal class RoundModels(
    private val debuggable: Boolean,
    private val liveSession: suspend () -> Boolean,
    private val profile: suspend (lightweight: String?, choice: ModelChoice) -> ModelPort?,
    private val resolve: suspend (ModelChoice) -> RunChoice,
) {
    /** What [choose] gives: the round's model, or why it cannot have one. */
    sealed interface Choice {
        data class Model(val port: ModelPort) : Choice

        data class Refused(val sentence: String, val end: EndReason) : Choice {
            override fun toString(): String = "Refused(${sentence.length} characters, end=$end)"
        }
    }

    /** Debug builds only: the model that the hook `agent-script` or a device test installed (design D28). */
    @Volatile
    internal var modelOverride: ModelPort? = null

    /** The model of a round whose input carried the debug hook's [options], for the conversation's [choice]. */
    suspend fun choose(options: Map<String, String>, choice: ModelChoice): Choice {
        val override = modelOverride
        val port = when {
            !debuggable -> profile(null, choice)
            options[LIVE] == "true" && liveSession() -> profile(options[MODEL], choice)
            override != null -> Installed(override, resolve(choice))
            else -> return Choice.Refused(AgentTexts.couldNotStart(AgentTexts.TEST_BUILD), EndReason.NO_PROFILE)
        }
        return port?.let { Choice.Model(it) } ?: Choice.Refused(AgentTexts.NO_PROFILE, EndReason.NO_PROFILE)
    }

    override fun toString(): String = "RoundModels(debuggable=$debuggable, override=${modelOverride != null})"

    // An installed model with the round's resolved choice; its calls go to it unchanged.
    private class Installed(private val port: ModelPort, choice: RunChoice) : ModelPort by port {
        override val model: ModelInfo = port.model.copy(choice = choice)

        override fun toString(): String = "Installed($port, choice=${model.choice})"
    }

    companion object {
        /** The debug hook's extras (plan 4D's options). */
        const val MODEL = "model"
        const val LIVE = "live"
    }
}
```

In `app/src/main/kotlin/dev/kestrel/app/agent/AppGoalEnvironment.kt`, replace:

```kotlin
    // The round's model, whose provider names it in an error's sentence.
    private suspend fun choose(start: RoundStart): RoundModels.Choice =
        models.choose(start.options).also { choice -> if (choice is RoundModels.Choice.Model) provider = choice.port.model.providerName }
```

with:

```kotlin
    // The round's model for the conversation's choice (spec 22.2.6), whose provider names it in an error's sentence.
    private suspend fun choose(start: RoundStart): RoundModels.Choice =
        models.choose(start.options, start.model).also { choice -> if (choice is RoundModels.Choice.Model) provider = choice.port.model.providerName }
```

In `app/src/main/kotlin/dev/kestrel/app/AppGraph.kt`, replace:

```kotlin
    /** How a round's model is chosen (design D28 of sub-project 5); the debug hooks install a test script here. */
    internal val roundModels: RoundModels by lazy {
        val models = AppModels(
            { providers },
            appliedProviders,
            { profileId -> settings.get(SettingKeys.providerModels(profileId)).models },
            CacheState { settings.get(SettingKeys.AGENT_CACHE_FIELDS) },
            reportFailure,
        )
        RoundModels(debuggable, { settings.get(SettingKeys.AGENT_LIVE_SESSION) }, models::port)
    }
```

with:

```kotlin
    /**
     * A task's models and the models that a conversation may pin (spec 22.2.6; plan 8B): the rounds and the conversation
     * screen's picker read them by one rule.
     */
    internal val appModels: AppModels by lazy {
        AppModels(
            { providers },
            appliedProviders,
            { profileId -> settings.get(SettingKeys.providerModels(profileId)).models },
            CacheState { settings.get(SettingKeys.AGENT_CACHE_FIELDS) },
            reportFailure,
        )
    }

    /** How a round's model is chosen (design D28 of sub-project 5); the debug hooks install a test script here. */
    internal val roundModels: RoundModels by lazy {
        RoundModels(debuggable, { settings.get(SettingKeys.AGENT_LIVE_SESSION) }, appModels::port, appModels::runChoice)
    }
```

- [ ] **Step 4: Run the tests**

Run: `scripts\gradle.ps1 :core:providers:test :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`
Expected: BUILD SUCCESSFUL; `:core:providers` R₀ + 1 tests and `:app` A₀ + 6 tests, none failed; the device tests compile (no device test calls `RoundModels.choose`).

- [ ] **Step 5: Commit**

```powershell
git add core/providers/src/main/kotlin/dev/kestrel/providers/client/ProfileClient.kt core/providers/src/test/kotlin/dev/kestrel/providers/client/ProfileClientTest.kt app/src/main/kotlin/dev/kestrel/app/agent/PinnedModels.kt app/src/main/kotlin/dev/kestrel/app/agent/AppModels.kt app/src/main/kotlin/dev/kestrel/app/agent/AppModelPort.kt app/src/main/kotlin/dev/kestrel/app/agent/RoundModels.kt app/src/main/kotlin/dev/kestrel/app/agent/AppGoalEnvironment.kt app/src/main/kotlin/dev/kestrel/app/AppGraph.kt app/src/test/kotlin/dev/kestrel/app/agent/PinnedModelsTest.kt app/src/test/kotlin/dev/kestrel/app/agent/RoundModelsTest.kt
git commit -m "feat(app): the models that a conversation may pin, by one rule for the picker and each round, whose client sends and prices every request as the pin, or falls back to Auto; :core:providers +1, :app +6 (plan 8B)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 5: Markdown

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/conversation/markdown/MarkdownBlocks.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/markdown/MarkdownViews.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/markdown/MarkdownBlocksTest.kt`
- Modify: `gradle/libs.versions.toml`, `app/build.gradle.kts`, `audit/rules.txt`, `THIRD_PARTY_NOTICES.md`, `app/src/main/kotlin/dev/kestrel/app/conversation/VoiceChannel.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/TextChannel.kt`
- Test: `app/src/test/kotlin/dev/kestrel/app/conversation/VoiceChannelTest.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/TextChannelTest.kt`

**Interfaces:**
- Consumes: nothing of the earlier tasks.
- Produces: the library `org.jetbrains:markdown` 0.7.18 in `:app` (`libs.jetbrains.markdown`); `Span(text, bold, italic, code, link)`, `Block` (`Paragraph`, `Heading`, `Quote`, `ListBlock`, `Code`, `Table`, `Rule`), `MarkdownBlocks.parse(text)`, `MarkdownBlocks.plain(text)` and `MarkdownBlocks.isWeb(address)` in `dev.kestrel.app.conversation.markdown`; the composable `MarkdownView(blocks, onLink, modifier)`.

Counts: `:app` JVM + 8 (1,024 after Task 4's 1,016: `MarkdownBlocksTest` 6, `VoiceChannelTest` 19 + 1, `TextChannelTest` 10 + 1).

Main spec 22.2.5: Kestrel parses CommonMark with JetBrains' `markdown` library and draws the parts with its own composables: paragraphs, emphasis, lists, quotes, inline code, code blocks and tables; no image and no HTML, so rendering never fetches anything. The parse becomes Kestrel's own small model (`Block`, `Span`), which JVM tests cover and the composables draw. A link shows its text and its target, and only a web address (`http` or `https`) is a link at all: a model could write `tel:` or `intent:`, which no tap of the owner's should start; any other target shows as text. Speech reads the same text with the marks removed (`plain`), so the voice channel speaks it so, and the text channel's bar, which draws plain text, shows it so too; the goal notification shows only Kestrel's fixed sentences and the checklist's current item, never the model's Markdown, so it needs nothing. The build-time audit checks a library's licence by its rule, and its network scan covers only Kestrel's own classes (`ScopedArtifacts.Scope.PROJECT`), so Step 6 scans the library's classes once for network references itself.

- [ ] **Step 1: Add the library, its audit rule and its notice**

In `gradle/libs.versions.toml`, replace:

```toml
commonsCompress = "1.28.0"
```

with:

```toml
commonsCompress = "1.28.0"
markdown = "0.7.18"
```

and replace:

```toml
commons-compress = { module = "org.apache.commons:commons-compress", version.ref = "commonsCompress" }
```

with:

```toml
commons-compress = { module = "org.apache.commons:commons-compress", version.ref = "commonsCompress" }
jetbrains-markdown = { module = "org.jetbrains:markdown", version.ref = "markdown" }
```

In `app/build.gradle.kts`, replace:

```kotlin
    implementation(libs.kotlinx.coroutines.android)
```

with:

```kotlin
    implementation(libs.kotlinx.coroutines.android)
    // The conversation screen parses the model's Markdown with JetBrains' parser and draws it itself (spec 22.2.5; plan 8B).
    implementation(libs.jetbrains.markdown)
```

In `audit/rules.txt`, replace:

```text
allow org.jetbrains:annotations Apache-2.0
```

with:

```text
allow org.jetbrains:annotations Apache-2.0
# JetBrains' Markdown parser, plain Kotlin without network code, parses the model's text on the conversation screen (design
# spec, section 22.2.5). Gradle resolves its JVM variant, org.jetbrains:markdown-jvm, on Android.
allow org.jetbrains:markdown* Apache-2.0
```

In `THIRD_PARTY_NOTICES.md`, replace:

```text
| JSpecify (`org.jspecify:jspecify`) | Apache-2.0 | https://github.com/jspecify/jspecify |
```

with:

```text
| JSpecify (`org.jspecify:jspecify`) | Apache-2.0 | https://github.com/jspecify/jspecify |
| JetBrains Markdown (`org.jetbrains:markdown`), which parses the model's text on the conversation screen | Apache-2.0 | https://github.com/JetBrains/markdown |
```

- [ ] **Step 2: Write the failing tests**

Create `app/src/test/kotlin/dev/kestrel/app/conversation/markdown/MarkdownBlocksTest.kt`:

```kotlin
package dev.kestrel.app.conversation.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model's Markdown as Kestrel draws it and speaks it (spec 22.2.5; plan 8B). */
class MarkdownBlocksTest {
    @Test
    fun aParagraphKeepsItsEmphasisStrongAndInlineCode() {
        val paragraph = MarkdownBlocks.parse("Mila wrote: **Ambar** at *8*, see `menu.pdf`.").single() as Block.Paragraph

        assertEquals(
            listOf(
                Span("Mila wrote: "), Span("Ambar", bold = true), Span(" at "), Span("8", italic = true), Span(", see "),
                Span("menu.pdf", code = true), Span("."),
            ),
            paragraph.spans,
        )
    }

    @Test
    fun listsAreOrderedFromTheirFirstNumberOrBulleted() {
        val blocks = MarkdownBlocks.parse("3. Open Viber\n4. Send it\n\n- Ana\n- Mila")

        val ordered = blocks[0] as Block.ListBlock
        val bullets = blocks[1] as Block.ListBlock
        assertEquals(true to 3, ordered.ordered to ordered.start)
        assertEquals(listOf("Open Viber", "Send it"), ordered.items.map { (it.single() as Block.Paragraph).spans.joinToString("") { span -> span.text } })
        assertFalse(bullets.ordered)
        assertEquals(2, bullets.items.size)
    }

    @Test
    fun headingsQuotesCodeBlocksAndRulesAreBlocksOfTheirOwn() {
        val blocks = MarkdownBlocks.parse("# Trip\n\n> Packed\n\n```\nval x = 1\nval y = 2\n```\n\n---")

        assertEquals(Block.Heading(1, listOf(Span("Trip"))), blocks[0])
        assertEquals(Block.Quote(listOf(Block.Paragraph(listOf(Span("Packed"))))), blocks[1])
        assertEquals(Block.Code("val x = 1\nval y = 2"), blocks[2])
        assertEquals(Block.Rule, blocks[3])
    }

    @Test
    fun aTableHasItsHeaderAndItsRowsByCell() {
        val table = MarkdownBlocks.parse("| Day | Place |\n|---|---|\n| Friday | Ambar |").single() as Block.Table

        assertEquals(listOf(listOf(Span("Day")), listOf(Span("Place"))), table.header)
        assertEquals(listOf(listOf(listOf(Span("Friday")), listOf(Span("Ambar")))), table.rows)
    }

    // Spec 22.2.5: only a web address is a link, which asks before it opens; an image draws only its words, and HTML stays
    // text, so that nothing is fetched.
    @Test
    fun onlyWebAddressesAreLinksAndNoImageOrHtmlIsDrawn() {
        fun spans(text: String) = (MarkdownBlocks.parse(text).single() as Block.Paragraph).spans

        assertEquals(listOf(Span("the menu", link = "https://example.com/menu")), spans("[the menu](https://example.com/menu)"))
        assertEquals(listOf(Span("https://example.com", link = "https://example.com")), spans("<https://example.com>"))
        assertTrue(spans("See https://example.com/a now").any { it.link == "https://example.com/a" })
        assertEquals(listOf(Span("call Ana")), spans("[call Ana](tel:+381601234567)"))
        assertEquals(listOf(Span("photo")), spans("![photo](https://example.com/p.png)"))
        assertTrue(spans("Hi <img src=\"https://example.com/p.png\"> there").joinToString("") { it.text }.contains("<img"))
        assertTrue(MarkdownBlocks.isWeb("https://example.com") && MarkdownBlocks.isWeb("http://example.com"))
        assertFalse(MarkdownBlocks.isWeb("intent://x#Intent;end") || MarkdownBlocks.isWeb("javascript:alert(1)"))
    }

    // Spec 22.2.5: speech reads the same text with the Markdown's marks removed, a link by its words, a list by its lines.
    @Test
    fun plainTextIsTheWordsWithoutTheMarks() {
        assertEquals("Done. See the menu.\n1. Open Viber\n2. Send it", MarkdownBlocks.plain("**Done.** See [the menu](https://example.com/menu).\n\n1. Open Viber\n2. Send it"))
        assertEquals("*not italic* and 2 * 3", MarkdownBlocks.plain("\\*not italic\\* and 2 * 3"))
        assertEquals("", MarkdownBlocks.plain(""))
    }
}
```

In `app/src/test/kotlin/dev/kestrel/app/conversation/VoiceChannelTest.kt`, replace:

```kotlin
    // The engine says "I got 'X' too late" at once, also while a goal's final words still play (plan 7B): each spoken
```

with:

```kotlin
    // Spec 22.2.5: Kestrel speaks its Markdown words without their marks, a link by its words.
    @Test
    fun kestrelSpeaksItsMarkdownWordsWithoutTheMarks() = runTest {
        val channel = channel()
        channel.show(ChannelOutput.Said("**On it.** See [the menu](https://example.com/menu)."))
        channel.show(ChannelOutput.Report(3, "Mila wrote: `Ambar` at *8*."))

        assertEquals(listOf("On it. See the menu.", "Mila wrote: Ambar at 8."), voice.said)
    }

    // The engine says "I got 'X' too late" at once, also while a goal's final words still play (plan 7B): each spoken
```

Run: `scripts\gradle.ps1 :app:testDebugUnitTest`
Expected: FAIL, the compiler reports `Unresolved reference 'MarkdownBlocks'`, `Unresolved reference 'Block'` and `Unresolved reference 'Span'`.

- [ ] **Step 3: The parser and its model**

Create `app/src/main/kotlin/dev/kestrel/app/conversation/markdown/MarkdownBlocks.kt`:

```kotlin
package dev.kestrel.app.conversation.markdown

import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.parser.MarkdownParser

/**
 * A run of inline text with its marks: [bold], [italic], [code], and the web address that a tap asks to open ([link]).
 * toString prints only lengths.
 */
internal data class Span(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val link: String? = null) {
    override fun toString(): String = "Span(text=${text.length}, bold=$bold, italic=$italic, code=$code, link=${link?.length})"
}

/** One block of the model's Markdown as Kestrel draws it (spec 22.2.5; plan 8B). toString prints only kinds and counts. */
internal sealed interface Block {
    data class Paragraph(val spans: List<Span>) : Block {
        override fun toString(): String = "Paragraph(spans=${spans.size})"
    }

    data class Heading(val level: Int, val spans: List<Span>) : Block {
        override fun toString(): String = "Heading(level=$level, spans=${spans.size})"
    }

    data class Quote(val blocks: List<Block>) : Block {
        override fun toString(): String = "Quote(blocks=${blocks.size})"
    }

    /** A list: numbered from [start] when [ordered], else bulleted; each item is blocks of its own. */
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<List<Block>>) : Block {
        override fun toString(): String = "ListBlock(ordered=$ordered, items=${items.size})"
    }

    data class Code(val text: String) : Block {
        override fun toString(): String = "Code(text=${text.length})"
    }

    /** A table's [header] and [rows], each a list of cells, each cell a list of spans. */
    data class Table(val header: List<List<Span>>, val rows: List<List<List<Span>>>) : Block {
        override fun toString(): String = "Table(columns=${header.size}, rows=${rows.size})"
    }

    data object Rule : Block
}

/**
 * The model's Markdown (spec 22.2.5; plan 8B): CommonMark with GitHub's tables, parsed by JetBrains' parser into Kestrel's
 * own [Block]s, which Kestrel draws itself. It draws no image (an image shows its words) and no HTML (which stays text), so
 * that rendering never fetches anything; only a web address is a link ([isWeb]), and any other target shows as text.
 * [plain] is the same text without its marks, for speech.
 */
internal object MarkdownBlocks {
    private val flavour = GFMFlavourDescriptor()

    private val HEADINGS = mapOf(
        MarkdownElementTypes.ATX_1 to 1, MarkdownElementTypes.ATX_2 to 2, MarkdownElementTypes.ATX_3 to 3,
        MarkdownElementTypes.ATX_4 to 4, MarkdownElementTypes.ATX_5 to 5, MarkdownElementTypes.ATX_6 to 6,
        MarkdownElementTypes.SETEXT_1 to 1, MarkdownElementTypes.SETEXT_2 to 2,
    )

    // The markers of a heading, a quote, a list item and a fence, which are no words.
    private val MARKERS = setOf(
        MarkdownTokenTypes.ATX_HEADER, MarkdownTokenTypes.SETEXT_1, MarkdownTokenTypes.SETEXT_2, MarkdownTokenTypes.BLOCK_QUOTE,
        MarkdownTokenTypes.LIST_BULLET, MarkdownTokenTypes.LIST_NUMBER,
    )

    // The marks of the text whose spans are being made.
    private data class Marks(val bold: Boolean = false, val italic: Boolean = false, val link: String? = null) {
        fun span(text: String, code: Boolean = false) = Span(text, bold, italic, code, link)
    }

    fun parse(text: String): List<Block> = blocks(MarkdownParser(flavour).buildMarkdownTreeFromString(text).children, text)

    /** [text]'s words without the Markdown's marks: each block on a line of its own, a numbered item with its number. */
    fun plain(text: String): String = lines(parse(text)).joinToString("\n")

    /** Whether [address] is a web address, the only kind that a link on Kestrel's screen opens (spec 22.2.5). */
    fun isWeb(address: String): Boolean {
        val scheme = address.substringBefore(':', missingDelimiterValue = "").lowercase()
        return scheme == "https" || scheme == "http"
    }

    private fun blocks(nodes: List<ASTNode>, text: String): List<Block> = nodes.mapNotNull { block(it, text) }

    // Every other node of a block's level is no block: line ends, white space, link definitions and markers.
    private fun block(node: ASTNode, text: String): Block? {
        HEADINGS[node.type]?.let { level -> return Block.Heading(level, trimmed(spans(node.children, text, Marks()))) }
        return when (node.type) {
            MarkdownElementTypes.PARAGRAPH -> Block.Paragraph(trimmed(spans(node.children, text, Marks())))
            MarkdownElementTypes.BLOCK_QUOTE -> Block.Quote(blocks(node.children, text))
            MarkdownElementTypes.UNORDERED_LIST -> Block.ListBlock(ordered = false, start = 1, items = items(node, text))
            MarkdownElementTypes.ORDERED_LIST -> Block.ListBlock(ordered = true, start = start(node, text), items = items(node, text))
            MarkdownElementTypes.CODE_FENCE -> Block.Code(fenced(node, text))
            MarkdownElementTypes.CODE_BLOCK -> Block.Code(indented(node, text))
            // HTML is never drawn: it stays its own text.
            MarkdownElementTypes.HTML_BLOCK -> Block.Paragraph(listOf(Span(node.getTextInNode(text).toString().trimEnd())))
            MarkdownTokenTypes.HORIZONTAL_RULE -> Block.Rule
            GFMElementTypes.TABLE -> table(node, text)
            else -> null
        }
    }

    private fun items(list: ASTNode, text: String): List<List<Block>> =
        list.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }.map { blocks(it.children, text) }

    private fun start(list: ASTNode, text: String): Int =
        list.children.firstOrNull { it.type == MarkdownElementTypes.LIST_ITEM }?.children
            ?.firstOrNull { it.type == MarkdownTokenTypes.LIST_NUMBER }?.getTextInNode(text)?.takeWhile(Char::isDigit)?.toString()?.toIntOrNull() ?: 1

    // The lines between the fence's first line and its end.
    private fun fenced(node: ASTNode, text: String): String =
        node.children.dropWhile { it.type != MarkdownTokenTypes.EOL }.drop(1).takeWhile { it.type != MarkdownTokenTypes.CODE_FENCE_END }
            .joinToString("") { if (it.type == MarkdownTokenTypes.EOL) "\n" else it.getTextInNode(text) }.trimEnd('\n')

    // An indented block's lines, without the four spaces of their indent.
    private fun indented(node: ASTNode, text: String): String =
        node.children.joinToString("") { if (it.type == MarkdownTokenTypes.EOL) "\n" else it.getTextInNode(text).toString().removePrefix(INDENT) }.trimEnd('\n')

    private fun table(node: ASTNode, text: String): Block.Table {
        fun cells(row: ASTNode) = row.children.filter { it.type == GFMTokenTypes.CELL }.map { trimmed(spans(it.children, text, Marks())) }
        val header = node.children.firstOrNull { it.type == GFMElementTypes.HEADER }?.let(::cells).orEmpty()
        return Block.Table(header, node.children.filter { it.type == GFMElementTypes.ROW }.map(::cells))
    }

    private fun spans(nodes: List<ASTNode>, text: String, marks: Marks): List<Span> = merged(nodes.flatMap { span(it, text, marks) })

    private fun span(node: ASTNode, text: String, marks: Marks): List<Span> = when (node.type) {
        MarkdownElementTypes.EMPH -> spans(node.children.drop(1).dropLast(1), text, marks.copy(italic = true))
        MarkdownElementTypes.STRONG -> spans(node.children.drop(2).dropLast(2), text, marks.copy(bold = true))
        MarkdownElementTypes.CODE_SPAN -> listOf(marks.span(codeSpan(node, text), code = true))
        MarkdownElementTypes.INLINE_LINK -> {
            val target = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_DESTINATION }?.getTextInNode(text)?.toString()?.removeSurrounding("<", ">")
            spans(linkText(node), text, marks.copy(link = target?.takeIf(::isWeb)))
        }
        // A reference link's definition is not kept, and an image shows only its words: Kestrel draws no image.
        MarkdownElementTypes.FULL_REFERENCE_LINK, MarkdownElementTypes.SHORT_REFERENCE_LINK -> spans(linkText(node), text, marks)
        MarkdownElementTypes.IMAGE -> node.children.firstOrNull { it.children.isNotEmpty() }?.let { spans(linkText(it), text, marks.copy(link = null)) }.orEmpty()
        MarkdownElementTypes.AUTOLINK -> {
            val target = node.children.firstOrNull { it.type == MarkdownTokenTypes.AUTOLINK }?.getTextInNode(text)?.toString().orEmpty()
            listOf(marks.copy(link = target.takeIf(::isWeb)).span(target))
        }
        GFMTokenTypes.GFM_AUTOLINK -> node.getTextInNode(text).toString().let { listOf(marks.copy(link = it.takeIf(::isWeb)).span(it)) }
        MarkdownTokenTypes.EOL -> listOf(marks.span(" "))
        MarkdownTokenTypes.HARD_LINE_BREAK -> listOf(marks.span("\n"))
        in MARKERS -> emptyList()
        else -> if (node.children.isEmpty()) {
            listOf(marks.span(EntityConverter.replaceEntities(node.getTextInNode(text), processEntities = true, processEscapes = true)))
        } else {
            spans(node.children, text, marks)
        }
    }

    // The words of a link's text, without its brackets.
    private fun linkText(link: ASTNode): List<ASTNode> =
        link.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }?.children?.drop(1)?.dropLast(1).orEmpty()

    // A code span's text without its backticks, and without one space at each end when both ends have one (CommonMark).
    private fun codeSpan(node: ASTNode, text: String): String {
        val inner = node.children.drop(1).dropLast(1).joinToString("") { it.getTextInNode(text) }
        return if (inner.length > 2 && inner.startsWith(' ') && inner.endsWith(' ')) inner.substring(1, inner.length - 1) else inner
    }

    // Neighbouring spans with the same marks become one, so that a text is one span however the parser cut it.
    private fun merged(spans: List<Span>): List<Span> = spans.fold(mutableListOf()) { kept, span ->
        val last = kept.lastOrNull()
        if (last != null && last.copy(text = "") == span.copy(text = "")) kept[kept.lastIndex] = last.copy(text = last.text + span.text) else if (span.text.isNotEmpty()) kept += span
        kept
    }

    // A block's spans without the white space at its ends.
    private fun trimmed(spans: List<Span>): List<Span> {
        if (spans.isEmpty()) return spans
        val edges = spans.toMutableList()
        edges[0] = edges[0].copy(text = edges[0].text.trimStart())
        edges[edges.lastIndex] = edges[edges.lastIndex].copy(text = edges[edges.lastIndex].text.trimEnd())
        return edges.filter { it.text.isNotEmpty() }
    }

    private fun lines(blocks: List<Block>): List<String> = blocks.flatMap { block ->
        when (block) {
            is Block.Paragraph -> listOf(words(block.spans))
            is Block.Heading -> listOf(words(block.spans))
            is Block.Quote -> lines(block.blocks)
            is Block.ListBlock -> block.items.flatMapIndexed { index, item ->
                lines(item).mapIndexed { line, words -> if (block.ordered && line == 0) "${block.start + index}. $words" else words }
            }
            is Block.Code -> listOf(block.text)
            is Block.Table -> (listOf(block.header) + block.rows).map { row -> row.joinToString(", ") { words(it) } }
            Block.Rule -> emptyList()
        }
    }

    private fun words(spans: List<Span>): String = spans.joinToString("") { it.text }

    private const val INDENT = "    "
}
```

If a test fails because JetBrains' tree has another shape than this code reads (a marker as a child of another node, or an element that holds its words one level deeper), change how `MarkdownBlocks` walks the tree, never the test: the tests state what the owner sees and hears.

- [ ] **Step 4: The composables**

Create `app/src/main/kotlin/dev/kestrel/app/conversation/markdown/MarkdownViews.kt`:

```kotlin
package dev.kestrel.app.conversation.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * The model's Markdown as Kestrel draws it (spec 22.2.5; plan 8B), with its own composables: paragraphs, emphasis, lists,
 * quotes, inline code, code blocks and tables. A link shows its words and its target, and a tap gives the target to
 * [onLink], which asks the owner first; nothing here fetches or opens anything.
 */
@Composable
internal fun MarkdownView(blocks: List<Block>, onLink: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (block in blocks) BlockView(block, onLink)
    }
}

@Composable
private fun BlockView(block: Block, onLink: (String) -> Unit) {
    when (block) {
        is Block.Paragraph -> Text(annotated(block.spans, onLink), style = MaterialTheme.typography.bodyLarge)
        is Block.Heading -> Text(
            annotated(block.spans, onLink),
            Modifier.semantics { heading() },
            style = if (block.level <= 2) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
        )
        is Block.Quote -> {
            val line = MaterialTheme.colorScheme.outline
            MarkdownView(
                block.blocks, onLink,
                Modifier.drawBehind { drawLine(line, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = 3.dp.toPx()) }.padding(start = 12.dp),
            )
        }
        is Block.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.items.forEachIndexed { index, item ->
                Row {
                    Text(if (block.ordered) "${block.start + index}." else "•", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyLarge)
                    MarkdownView(item, onLink)
                }
            }
        }
        is Block.Code -> Text(
            block.text,
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).horizontalScroll(rememberScrollState()).padding(8.dp),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodyMedium,
        )
        is Block.Table -> Column(Modifier.horizontalScroll(rememberScrollState())) {
            for ((index, row) in (listOf(block.header) + block.rows).withIndex()) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (cell in row) {
                        Text(annotated(cell, onLink), style = if (index == 0) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Block.Rule -> HorizontalDivider()
    }
}

// A link's words, then its target, which the model could have hidden behind other words (spec 22.2.5).
private fun annotated(spans: List<Span>, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        val style = SpanStyle(
            fontWeight = if (span.bold) FontWeight.Bold else null,
            fontStyle = if (span.italic) FontStyle.Italic else null,
            fontFamily = if (span.code) FontFamily.Monospace else null,
        )
        val link = span.link
        if (link == null) {
            withStyle(style) { append(span.text) }
        } else {
            withLink(LinkAnnotation.Clickable(link, TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))) { onLink(link) }) {
                withStyle(style) { append(span.text) }
                if (span.text != link) append(" ($link)")
            }
        }
    }
}
```

- [ ] **Step 5: Speech without the marks**

In `app/src/test/kotlin/dev/kestrel/app/conversation/TextChannelTest.kt`, replace:

```kotlin
    @Test
    fun aQuestionShowsItsCardOnTheOverlayAndItsButtonAnswersIt() = runTest {
```

with:

```kotlin
    // Spec 22.2.5: the bar draws plain text, so Kestrel's Markdown words reach it without their marks, a link by its words.
    @Test
    fun kestrelsMarkdownWordsReachTheBarWithoutTheirMarks() = runTest {
        val channel = channel()
        channel.show(ChannelOutput.Said("**On it.** See [the menu](https://example.com/menu)."))
        channel.show(ChannelOutput.Report(2, "Mila wrote: `Ambar` at *8*."))

        assertEquals(listOf("On it. See the menu.", "Mila wrote: Ambar at 8."), support.bar)
    }

    @Test
    fun aQuestionShowsItsCardOnTheOverlayAndItsButtonAnswersIt() = runTest {
```

In `app/src/main/kotlin/dev/kestrel/app/conversation/TextChannel.kt`, add the import `dev.kestrel.app.conversation.markdown.MarkdownBlocks`, and replace:

```kotlin
            is ChannelOutput.Report -> output.text
        }
        bar.show(text)
```

with:

```kotlin
            is ChannelOutput.Report -> output.text
        }
        // The bar draws plain text: the model's Markdown without its marks (spec 22.2.5).
        bar.show(MarkdownBlocks.plain(text))
```

In `app/src/main/kotlin/dev/kestrel/app/conversation/VoiceChannel.kt`, add the import `dev.kestrel.app.conversation.markdown.MarkdownBlocks`, and replace:

```kotlin
            is ChannelOutput.Report -> inTurn { voice.say(output.text, marks.arrival, final = true) }
```

with:

```kotlin
            // Speech reads the same text with the Markdown's marks removed (spec 22.2.5).
            is ChannelOutput.Report -> inTurn { voice.say(MarkdownBlocks.plain(output.text), marks.arrival, final = true) }
```

and replace:

```kotlin
                val own = offVoice.mark(marks.ownStops)
                val ownVoiceTook = output.typedCopy && !voice.kestrelOn && offVoice.speak(output.text, own)
                if (!ownVoiceTook) voice.say(output.text, marks.arrival, question = output.question)
```

with:

```kotlin
                val own = offVoice.mark(marks.ownStops)
                val words = MarkdownBlocks.plain(output.text)
                val ownVoiceTook = output.typedCopy && !voice.kestrelOn && offVoice.speak(words, own)
                if (!ownVoiceTook) voice.say(words, marks.arrival, question = output.question)
```

- [ ] **Step 6: Run the tests, the lint and the audit**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest :app:lintDebug kestrelAudit; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: BUILD SUCCESSFUL and `exit: 0`; `:app` + 8 tests, none failed; the audit lists `org.jetbrains:markdown-jvm` (or `org.jetbrains:markdown`) under the new rule, and its report `app/build/reports/kestrel-audit/dependencies-release.txt` holds the library with version 0.7.18. The audit's network scan covers Kestrel's own classes only, so it says nothing about the library.

Then scan the library's classes for network references, once, from the jar that Gradle resolved:

Run: `Add-Type -AssemblyName System.IO.Compression.FileSystem; $jar = Get-ChildItem "$env:USERPROFILE\.gradle\caches\modules-2\files-2.1\org.jetbrains\markdown-jvm\0.7.18" -Recurse -Filter 'markdown-jvm-0.7.18.jar' | Select-Object -First 1; $zip = [IO.Compression.ZipFile]::OpenRead($jar.FullName); $found = foreach ($entry in $zip.Entries | Where-Object { $_.FullName.EndsWith('.class') }) { $reader = New-Object IO.BinaryReader($entry.Open()); $text = [Text.Encoding]::GetEncoding(28591).GetString($reader.ReadBytes([int]$entry.Length)); $reader.Close(); [regex]::Matches($text, '(java/net|javax/net|android/net|okhttp3|java/nio/channels)/[A-Za-z]+') | ForEach-Object Value }; $zip.Dispose(); $found | Sort-Object -Unique`
Expected: only `java/net/URI` and `java/net/URLEncoder`, which parse and encode a link's address and open nothing; any socket, URL connection, channel or HTTP class: stop and report it.

- [ ] **Step 7: Commit**

```powershell
git add gradle/libs.versions.toml app/build.gradle.kts audit/rules.txt THIRD_PARTY_NOTICES.md app/src/main/kotlin/dev/kestrel/app/conversation/markdown/MarkdownBlocks.kt app/src/main/kotlin/dev/kestrel/app/conversation/markdown/MarkdownViews.kt app/src/main/kotlin/dev/kestrel/app/conversation/VoiceChannel.kt app/src/main/kotlin/dev/kestrel/app/conversation/TextChannel.kt app/src/test/kotlin/dev/kestrel/app/conversation/markdown/MarkdownBlocksTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/VoiceChannelTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/TextChannelTest.kt
git commit -m "feat(app): the model's Markdown parsed by JetBrains' parser into Kestrel's own blocks and drawn by its own composables, links to web addresses only, speech and the bar without the marks; audit rule and notice; :app +8 (plan 8B)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 6: The transcript's items

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptItem.kt`, `screen/TranscriptWords.kt`, `screen/TranscriptItems.kt`, `screen/Chunks.kt`, `screen/ExpandedKeys.kt`; `app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptItemsTest.kt`, `screen/ChunksTest.kt`, `screen/ExpandedKeysTest.kt`
- Modify: `app/src/main/kotlin/dev/kestrel/app/conversation/screen/Transcript.kt` (its `OwnerLine` and `ChecklistRow` move to `TranscriptItem.kt`)

**Interfaces:**
- Consumes: Task 1's `StepResult.words`, `RunChoice` and `CostUnit`; Task 3's summary fields; plan 8A's `EventSummary`, `EventDetails`, `TranscriptTexts`; `OwnerCard` (plan 7F).
- Produces: `TranscriptItem` and its kinds (`Edge`, `Continued`, `Ended`, `OwnerWords`, `KestrelWords`, `Answer`, `Note`, `LeftOut`, `Checklist`, `RunHeading`, `Notice`, `Row`, `Decision`, `Block`, `Chunk`, `ModelText`, `Detail`, `Screenshot`, `Footer`, `Card`); `RowStatus`; `OwnerLine` and `ChecklistRow` (moved); `TranscriptSource`, `TranscriptPage(items, wanted, reads, cardShown)` with `TranscriptPage.seqs(keys)`, and `TranscriptItems.of(source)`, `TranscriptItems.total(runs)`, `TranscriptItems.READING`; `TranscriptWords`; `Chunks.of(text)` with `Chunks.LINES` (40) and `Chunks.CHARS` (4,000); `ExpandedKeys` with `ExpandedKeys.MAX` (200) and `ExpandedKeys.Saver`.

Counts: `:app` JVM + 22 (1,046 after Task 5's 1,024: `TranscriptItemsTest` 17, `ChunksTest` 3, `ExpandedKeysTest` 2).

Main spec 22.2.4: "The view model maps the events to a flat list of transcript items in a plain function (`TranscriptItems`), which JVM tests cover without Compose. Each item has a stable key built from the conversation's `seq` and, inside an expanded event, the block and the chunk (`seq/observation/3`)." `TranscriptItems.of` reads only plain values (`TranscriptSource`): the window of summaries that the pager holds (Task 7), the runs' starts and ends, the records, the expanded keys, the details that the cache holds and the open card, and gives the items with the details that its expanded rows still need (`wanted`), which events each expanded row reads (`reads`, by the row's key, so that the screen asks the cache for the rows that it shows), and whether the open card is among the items (`cardShown`). It reads no clock: a row that waits for its model carries when it was sent (`Row.waitingSince`), and the screen counts its seconds, so that the items are not built again each second. Every text that the items show is a constant or a function of `TranscriptWords`, so the tests read the same words as the owner.

The rules, each in one place:

- **A turn** is a command's events in their order. Its owner's request comes first; a run that is not the command's own agent run (a routine's, the agent's after a routine failed, a resumed one) has a heading; a step is one row per call of the model's reply, at the place of its request; Kestrel's lines, the owner's answers and Kestrel's messages to the model stand at their own places; a confirmation's decision stands at its own place, after the question and the answer; the checklist stands after the step that first set it, when the window holds the turn's start; the final answer, and right after it the footer when the turn has runs that ended.
- **A step row** reads `<step> · <words of its result line> · <time> · <cost>` with its status: the time is the reply's latency and the action's time; the cost is the request's, on call 1 only; a reply with two calls has two rows, "Call 1 of 2" and "Call 2 of 2" (not run); a reply without a usable call is one row, "The model's reply had no usable call; asked again", with its request's cost; a request that got no response is a failed row; a request that waits shows "Waiting for the model · N s" while its run lives (the screen counts the seconds from `waitingSince`), and a call that has no result yet shows its tool and "running".
- **Folding:** 3 or more step rows in a row of one run whose single call reads the screen (`scroll`, `wait`, `back`, `look_closer`) and has ended fold into "Read the screen in N steps", which expands to them.
- **Keys:** a step row is its step's own identity, its run and its request (`<run>/r3`; a routine's step, which has no request, its run and its call, `<run>/c<call>`), with its call's index (`<run>/r3/0`), so that it keeps its key, and its expanded state, whichever of its events the window holds; a fold is `fold/` and its first row's key; a block is its row's key, its word and its chunk's number (`<run>/r3/0/observation/3`); a line is its seq; a record of a command before the conversation's first event is `record/<number>/…`; the edges, the continued and ended lines, the footers and the card have words of their own. Every key is unique in a list, across runs whose steps restart their numbers.
- **Expanded rows** read their events' details through the cache: a detail that it does not hold yet is wanted and shows "Loading…", and the page names the events that each expanded row reads (`reads`), so that the screen keeps the details of the rows that it shows; one that the bound removed, that was too large, that cannot be read or is gone says so with plan 8A's sentences; an event that its own bound cut says how many characters it left out.

- [ ] **Step 1: Write the failing tests**

Create `app/src/test/kotlin/dev/kestrel/app/conversation/screen/ChunksTest.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An expanded block's chunks (spec 22.2.4; plan 8B): at most 40 lines and 4,000 characters each. */
class ChunksTest {
    @Test
    fun aBlockIsCutIntoChunksOfAtMost40LinesThatKeepEveryLine() {
        val text = (1..100).joinToString("\n") { "Line $it" }

        val chunks = Chunks.of(text)

        assertEquals(listOf(40, 40, 20), chunks.map { it.lines().size })
        assertEquals(text, chunks.joinToString("\n"))
    }

    @Test
    fun aLongLineIsCutAt4000CharactersButNeverInsideASurrogatePair() {
        val line = "a".repeat(Chunks.CHARS - 1) + "\uD83D\uDE00" + "b".repeat(10)

        val chunks = Chunks.of(line)

        assertTrue(chunks.all { it.length <= Chunks.CHARS })
        assertEquals(line, chunks.joinToString(""))
        assertFalse(Character.isHighSurrogate(chunks.first().last()))
    }

    // Spec 22.2.4: a fully expanded block of 256 KB is laid out a chunk at a time, never as one huge text.
    @Test
    fun aBlockThatFillsItsEventsBoundIsManySmallChunks() {
        val text = (1..4_400).joinToString("\n") { "Line %05d - the quick brown fox jumps over the lazy dog".format(it) }

        val chunks = Chunks.of(text)

        assertEquals(110, chunks.size)
        assertTrue(chunks.all { it.lines().size <= Chunks.LINES && it.length <= Chunks.CHARS })
    }
}
```

Create `app/src/test/kotlin/dev/kestrel/app/conversation/screen/ExpandedKeysTest.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expanded rows and blocks, which the screen saves (spec 22.2.4; plan 8B). */
class ExpandedKeysTest {
    @Test
    fun aKeyIsExpandedAndCollapsedByItsToggle() {
        val open = ExpandedKeys().toggled("412/0")

        assertTrue("412/0" in open)
        assertFalse("412/0" in open.toggled("412/0"))
    }

    // Spec 22.2.4: at most 200 keys are kept, the oldest expanded dropped first.
    @Test
    fun atMost200KeysAreKeptAndTheOldestGoesFirst() {
        val keys = (1..201).fold(ExpandedKeys()) { keys, n -> keys.toggled("$n/0") }

        assertEquals(ExpandedKeys.MAX, keys.keys.size)
        assertFalse("1/0" in keys)
        assertTrue("2/0" in keys && "201/0" in keys)
    }
}
```

Create `app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptItemsTest.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.Checklist
import dev.kestrel.agent.goal.ChecklistItem
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.ModelCall
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptTexts
import dev.kestrel.conversation.transcript.TurnSummary
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** The transcript's items (spec 22.2 and 22.9.4; plan 8B), from the summaries and details as the store gives them. */
class TranscriptItemsTest {
    private val run = "0123456789abcdef0123456789abcdef"
    private var seq = 0L

    private fun event(kind: EventKind, summary: TurnSummary, command: Int = 1, runId: String? = run, at: Long = 1_000) =
        (++seq).let { EventSummary("e$it", it, command, runId, kind, at, summary, removed = false) }

    private fun request(command: Int = 1, at: Long = 1_000) =
        event(EventKind.OWNER_LINE, TurnSummary(ownerLine = OwnerLineKind.REQUEST, channel = InputChannel.TEXT, text = "Look at the fixture"), command, null, at)

    private fun started(kind: RunKind = RunKind.AGENT, cause: RunCause = RunCause.COMMAND, routine: String? = null, runId: String = run, cost: CostUnit = CostUnit.CREDITS, choice: RunChoice = RunChoice.AUTO) =
        event(EventKind.RUN_STARTED, TurnSummary(runKind = kind, cause = cause, text = routine, cost = cost, choice = choice), runId = runId)

    private fun sent(request: Int, step: Int, runId: String = run, at: Long = 1_000) =
        event(EventKind.REQUEST_SENT, TurnSummary(request = request, step = step, role = ModelRole.LIGHTWEIGHT, model = "gpt-6-luna", modelName = "GPT-6 Luna"), runId = runId, at = at)

    private fun response(request: Int, tools: List<String>, credits: Double = 0.3, runId: String = run) = event(
        EventKind.RESPONSE_RECEIVED,
        TurnSummary(request = request, calls = tools.size, tools = tools, credits = credits, millis = 1_800, inputTokens = 1_000, outputTokens = 50, cachedTokens = 500),
        runId = runId,
    )

    private fun result(
        request: Int?, step: Int, tool: String, status: CallStatus = CallStatus.DONE, words: String = "tapped \"Send\" (Button) → another screen.",
        call: String = "call-$request-$step", runId: String = run,
    ) = event(EventKind.RESULT_SENT, TurnSummary(request = request, step = step, call = call, tool = tool, status = status, text = "Result (step $step): $words", millis = 300), runId = runId)

    private fun ended(credits: Double, steps: Int, millis: Long, runId: String = run) = event(
        EventKind.RUN_ENDED,
        TurnSummary(end = EndReason.FINISHED, steps = steps, millis = millis, credits = credits, inputTokens = 1_000, outputTokens = 50, models = listOf("GPT-6 Luna")),
        runId = runId,
    )

    private fun kestrel(kind: KestrelLineKind, text: String, command: Int = 1) = event(EventKind.KESTREL_LINE, TurnSummary(kestrelLine = kind, text = text), command, null)

    private fun record(number: Int, at: Long = 1_000, checklist: Checklist? = null) =
        CommandRecord(number, at, InputChannel.TEXT, "Look at the fixture", checklist = checklist)

    private fun source(
        events: List<EventSummary>,
        expanded: Set<String> = emptySet(),
        details: Map<Long, EventDetails> = emptyMap(),
        live: Boolean = false,
        atStart: Boolean = true,
        atEnd: Boolean = true,
        records: List<CommandRecord> = listOf(record(1)),
        firstEventCommand: Int? = 1,
        continuedAtWall: Long? = null,
        endedAtWall: Long? = null,
        card: OwnerCard? = null,
        screenshots: (String, String) -> Boolean = { _, _ -> false },
    ) = TranscriptSource(
        events, atStart, atEnd, events.filter { it.kind == EventKind.RUN_STARTED || it.kind == EventKind.RUN_ENDED }, records, firstEventCommand,
        continuedAtWall, endedAtWall, expanded, details, card, live, ZoneId.of("Europe/Belgrade"), screenshots,
    )

    private fun items(source: TranscriptSource) = TranscriptItems.of(source).items

    private fun readable(event: TurnEvent, cut: Int = 0) = EventDetails.Readable(TranscriptEvent.Run(event), cut)

    private fun List<TranscriptItem>.rows() = filterIsInstance<TranscriptItem.Row>()

    // Spec 22.2.1: a turn's parts in their order: the owner's words, the run's input, its steps, Kestrel's messages to the
    // model and words, a note, the final answer and the footer; every key is unique.
    @Test
    fun everyLineAndRunEventHasItsItemInTheTurnsOrderWithUniqueKeys() {
        val events = listOf(
            request(), started(), event(EventKind.RUN_INPUT, TurnSummary()), sent(1, 1), response(1, listOf("tap")), result(1, 1, "tap"),
            event(EventKind.MESSAGE_SENT, TurnSummary(message = MessageKind.STEERING, afterStep = 1, text = "also Ana")),
            kestrel(KestrelLineKind.SAID, "On it."), kestrel(KestrelLineKind.NOTE, "A note."), kestrel(KestrelLineKind.ANSWER, "Done."), ended(0.3, 1, 2_100),
        )

        val items = items(source(events))

        assertEquals(listOf("OwnerWords", "Row", "Row", "Row", "KestrelWords", "Note", "Answer", "Footer"), items.map { it::class.simpleName })
        assertEquals(items.size, items.map { it.key }.distinct().size)
        assertEquals(listOf(TranscriptWords.INPUT, TranscriptWords.message(MessageKind.STEERING)), items.rows().filter { it.step == null }.map { it.text })
        assertEquals("GPT-6 Luna · 1 step · 2.1 s · 0.30 credits", (items.last() as TranscriptItem.Footer).text)
    }

    // Spec 22.2.1: `4 · tapped "Send" (Button) → another screen · 2.1 s · 0.3 credits`, with its status, and a description
    // that TalkBack and Voice Access read.
    @Test
    fun aStepRowReadsLikeItsResultLineWithItsTimeCostAndStatus() {
        val request = sent(1, 4)
        val events = listOf(request(), started(), request, response(1, listOf("tap")), result(1, 4, "tap"))

        val row = items(source(events)).rows().single()

        assertEquals("$run/r1/0", row.key)
        assertEquals(4, row.step)
        assertEquals("tapped \"Send\" (Button) → another screen.", row.text)
        assertEquals(RowStatus.DONE, row.status)
        assertEquals(2.1, row.seconds!!, 1e-9)
        assertEquals("0.30 credits", row.cost)
        assertEquals("Step 4, tapped \"Send\" (Button) → another screen., done, expand", row.description)
    }

    // Spec 22.2.1: 3 or more steps in a row that only read the screen fold into one row, which expands to them; fewer stay.
    @Test
    fun threeOrMoreReadingStepsFoldIntoOneRowThatExpandsToThem() {
        val scroll = "scrolled down → more of the list."
        val events = mutableListOf(request(), started())
        val first = sent(1, 1)
        events += listOf(first, response(1, listOf("scroll")), result(1, 1, "scroll", words = scroll))
        for (step in 2..4) events += listOf(sent(step, step), response(step, listOf("scroll")), result(step, step, "scroll", words = scroll))
        events += listOf(sent(5, 5), response(5, listOf("tap")), result(5, 5, "tap"))
        for (step in 6..7) events += listOf(sent(step, step), response(step, listOf("scroll")), result(step, step, "scroll", words = scroll))
        val fold = "fold/$run/r1/0"

        val folded = items(source(events)).rows()
        val open = items(source(events, expanded = setOf(fold))).rows()

        assertEquals(listOf(TranscriptWords.fold(4), "tapped \"Send\" (Button) → another screen.", scroll, scroll), folded.map { it.text })
        assertEquals(fold, folded.first().key)
        assertEquals(listOf(TranscriptWords.fold(4)) + List(4) { scroll }, open.take(5).map { it.text })
        assertTrue(open.drop(1).take(4).all { it.nested })
    }

    // Spec 22.2.1 and 22.9.4: a routine's run, the agent's run after its failure and a resumed run each have their heading,
    // their steps restart their numbers, and every key stays unique.
    @Test
    fun aResumedRunAndARoutinesHandOverShowHeadingsAndTheirStepsKeepUniqueKeys() {
        val (routine, agent, resumed) = listOf("1".repeat(32), "2".repeat(32), "3".repeat(32))
        val events = listOf(
            request(),
            started(RunKind.ROUTINE, routine = "Viber late", runId = routine), result(null, 1, "tap", call = "routine-1", runId = routine), ended(0.0, 1, 500, routine),
            started(cause = RunCause.ROUTINE_FAILED, runId = agent), sent(1, 1, agent), response(1, listOf("tap"), runId = agent), result(1, 1, "tap", runId = agent), ended(0.3, 1, 2_000, agent),
            started(cause = RunCause.RESUME_RESTART, runId = resumed), sent(1, 1, resumed), response(1, listOf("tap"), runId = resumed), result(1, 1, "tap", runId = resumed),
        )

        val items = items(source(events))

        assertEquals(listOf("Routine 'Viber late'", "Agent", "Resumed after the restart"), items.filterIsInstance<TranscriptItem.RunHeading>().map { it.text })
        assertEquals(listOf(1, 1, 1), items.rows().map { it.step })
        assertEquals(items.size, items.map { it.key }.distinct().size)
    }

    // Spec 22.2.2 and 22.9.4: a reply with two calls, and a reply without a usable call that was asked again, each count
    // their cost once, on their own request; the footer's sum is the responses' sum, as the activity log's is.
    @Test
    fun aReplyWithTwoCallsAndAReplyWithoutAUsableCallEachCountTheirCostOnce() {
        val events = listOf(
            request(), started(),
            sent(1, 1), response(1, listOf("say", "say"), credits = 0.5), result(1, 1, "say", words = "said."),
            result(1, 1, "say", CallStatus.NOT_RUN, words = "not run", call = "call-1-1b"),
            sent(2, 2), response(2, emptyList(), credits = 0.3),
            event(EventKind.MESSAGE_SENT, TurnSummary(message = MessageKind.REPROMPT, afterStep = 1, text = "Call one tool.")),
            kestrel(KestrelLineKind.ANSWER, "Done."), ended(0.8, 2, 4_000),
        )

        val items = items(source(events))
        val steps = items.rows().filter { it.step != null }

        assertEquals(listOf("0.50 credits", null, "0.30 credits"), steps.map { it.cost })
        assertEquals(listOf(RowStatus.DONE, RowStatus.NOT_RUN, RowStatus.INVALID), steps.map { it.status })
        assertEquals(TranscriptWords.NO_USABLE_CALL, steps.last().text)
        assertTrue((items.last() as TranscriptItem.Footer).text.endsWith(TranscriptWords.cost(CostUnit.CREDITS, 0.5 + 0.3, 0, estimated = false)))
    }

    // Spec 22.2.4: while a step waits for its model, its row says so with when it was sent, from which the screen counts
    // its seconds; while it acts, it names the action; a past conversation's row whose run never ended counts nothing.
    @Test
    fun aLiveStepWaitsForItsModelFromWhenItWasSentAndThenActs() {
        val waiting = listOf(request(), started(), sent(1, 1, at = 10_000))
        val acting = waiting + response(1, listOf("tap"))

        val row = items(source(waiting, live = true)).rows().single()
        val running = items(source(acting, live = true)).rows().single()
        val past = items(source(waiting, live = false)).rows().single()

        assertEquals(Triple(TranscriptWords.WAITING, RowStatus.WAITING, 10_000L), Triple(row.text, row.status, row.waitingSince))
        assertEquals("tap" to RowStatus.RUNNING, running.text to running.status)
        assertEquals(RowStatus.CANCELLED to null, past.status to past.waitingSince)
    }

    // Plan 8B: a step row's key is its step's own, its run and its request, so that it keeps its key and its expanded
    // state whichever of its events the window holds.
    @Test
    fun aStepRowKeepsItsKeyWhenItsRequestLeavesTheWindow() {
        val request = sent(1, 1)
        val reply = response(1, listOf("tap"))
        val done = result(1, 1, "tap")
        val row = "$run/r1/0"

        val whole = items(source(listOf(request(), started(), request, reply, done), expanded = setOf(row))).rows().single()
        val cut = items(source(listOf(reply, done), expanded = setOf(row), atStart = false)).rows().single()

        assertEquals(row to row, whole.key to cut.key)
        assertTrue(whole.expanded && cut.expanded)
    }

    // Spec 22.2.4: the page names the events that each open row reads, and an item inside a row reads its row's, so the
    // screen asks the cache only for the rows that it shows.
    @Test
    fun thePageNamesTheEventsThatEachOpenRowReadsByTheRowsKey() {
        val first = listOf(sent(1, 1), response(1, listOf("tap")), result(1, 1, "tap"))
        val second = listOf(sent(2, 2), response(2, listOf("tap")), result(2, 2, "tap"))
        val rows = setOf("$run/r1/0", "$run/r2/0")

        val page = TranscriptItems.of(source(listOf(request(), started()) + first + second, expanded = rows))

        assertEquals(first.map { it.seq }.toSet(), page.seqs(listOf("$run/r1/0/observation/0")))
        assertEquals(second.map { it.seq }.toSet(), page.seqs(listOf("$run/r2/0")))
        assertTrue(page.seqs(listOf("${first.first().seq}", TranscriptItems.EDGE_BEFORE)).isEmpty())
    }

    // Spec 22.2.4: the open card is the items' last while the window holds the conversation's end; otherwise the page says
    // that it is not among them, and the screen pins it below the list.
    @Test
    fun theOpenCardIsTheLastItemOnlyWhileTheWindowHoldsTheEnd() {
        val card = OwnerCard(4, "Which time?", listOf(CardChoice.Reply), question = 4, kind = QuestionKind.FREE)
        val events = listOf(request(), started(), sent(1, 1))

        val atEnd = TranscriptItems.of(source(events, card = card))
        val reading = TranscriptItems.of(source(events, card = card, atEnd = false))

        assertTrue(atEnd.cardShown && atEnd.items.last() == TranscriptItem.Card("card/4", card))
        assertTrue(!reading.cardShown && reading.items.none { it is TranscriptItem.Card })
    }

    // Spec 22.2.1: a cancelled step, and a request that got no response, each say so.
    @Test
    fun aCancelledStepAndARequestThatFailedSaySo() {
        val events = listOf(
            request(), started(), sent(1, 1), response(1, listOf("tap")), result(1, 1, "tap", CallStatus.CANCELLED),
            sent(2, 2), event(EventKind.REQUEST_FAILED, TurnSummary(request = 2, failure = RequestFailure.TIMEOUT)),
        )

        val rows = items(source(events)).rows()

        assertEquals(RowStatus.CANCELLED, rows[0].status)
        assertEquals(TranscriptWords.requestFailed(RequestFailure.TIMEOUT) to RowStatus.FAILED, rows[1].text to rows[1].status)
    }

    // Spec 22.2.1: an expanded row shows what the model sent with its text and thinking, the safety check's decision, what
    // the model got back in chunks, and the request's timing and cost with the steps that it carried shrunk.
    @Test
    fun anExpandedRowShowsWhatTheModelSentWasDecidedAndGotBackInChunks() {
        val request = sent(1, 3)
        val reply = response(1, listOf("tap"))
        val decided = event(EventKind.CALL_DECIDED, TurnSummary(request = 1, call = "call-1-3", tool = "tap", decision = DecisionKind.CONFIRM, answer = DecisionAnswer.YES))
        val done = result(1, 3, "tap")
        val row = "$run/r1/0"
        val body = (1..100).joinToString("\n") { "[$it] Text \"Row $it\"" }
        val details = mapOf(
            request.seq to readable(TurnEvent.RequestSent(run, 1, 3, ModelRole.LIGHTWEIGHT, "gpt-6-luna", shrunk = listOf(0, 1, 2), leftOut = 2, name = "GPT-6 Luna")),
            reply.seq to readable(
                TurnEvent.ResponseReceived(
                    run, 1, 1_800, "I'll **send** it.", ThinkingKind.SUMMARY, "Send it now.", listOf(ModelCall("call-1-3", "tap", buildJsonObject { put("label", JsonPrimitive("Send")) })),
                    null, StopReason.TOOL_CALL, TokenUsage(1_000, 50, 500, 0, 0, estimated = false), 0.3, 0.003, costEstimated = false, hidden = true,
                ),
            ),
            decided.seq to readable(TurnEvent.CallDecided(run, "call-1-3", 1, "tap", "sending", DecisionKind.CONFIRM, "Send it to Mila?", DecisionAnswer.YES)),
            done.seq to readable(TurnEvent.ResultSent(run, "call-1-3", 1, 3, "tap", CallStatus.DONE, "Result (step 3): tapped \"Send\" (Button) → another screen.", body, false, 300)),
        )

        val page = TranscriptItems.of(source(listOf(request(), started(), request, reply, decided, done), expanded = setOf(row), details = details))
        val blocks = page.items.filterIsInstance<TranscriptItem.Block>().associateBy { it.key }

        assertTrue(page.wanted.isEmpty())
        assertTrue(blocks.getValue("$row/arguments").copy!!.contains("\"label\": \"Send\""))
        assertTrue(page.items.any { it is TranscriptItem.ModelText && it.text == "I'll **send** it." })
        assertTrue(page.items.any { it is TranscriptItem.Detail && it.text == TranscriptTexts.HIDDEN })
        assertTrue(page.items.rows().any { it.key == "$row/thinking" && it.text == TranscriptWords.THINKING && !it.expanded })
        assertTrue(blocks.getValue("$row/decision").copy!!.contains("Send it to Mila?"))
        assertEquals(listOf("$row/observation/0", "$row/observation/1", "$row/observation/2"), page.items.filterIsInstance<TranscriptItem.Chunk>().map { it.key }.filter { "/observation/" in it })
        val timing = blocks.getValue("$row/timing").copy!!
        assertTrue(timing.contains("Asked GPT-6 Luna (lightweight)"))
        assertTrue(timing.contains(TranscriptWords.shrunk(listOf(0, 1, 2))))
        assertTrue(timing.contains(TranscriptWords.leftOut(2)))
        assertEquals("This request carried the first screen and steps 1–2 as their one-line summaries.", TranscriptWords.shrunk(listOf(0, 1, 2)))
        assertTrue(page.items.any { it is TranscriptItem.Decision && it.text == TranscriptWords.decision(DecisionKind.CONFIRM, DecisionAnswer.YES) })
    }

    // Spec 22.2.3 and 22.2.4: details that the cache does not hold yet are wanted, and details that the bound removed or cut
    // say so with their sentences.
    @Test
    fun detailsNotReadYetAreWantedAndTheBoundsSayTheirSentences() {
        val request = sent(1, 1)
        val reply = response(1, listOf("tap"))
        val done = result(1, 1, "tap")
        val events = listOf(request(), started(), request, reply, done)
        val row = "$run/r1/0"
        val cut = TurnEvent.ResponseReceived(
            run, 1, 1_800, null, ThinkingKind.NONE, null, emptyList(), null, StopReason.TOOL_CALL, TokenUsage.NONE, 0.3, 0.003, costEstimated = false, hidden = false,
        )

        val waiting = TranscriptItems.of(source(events, expanded = setOf(row)))
        val bounded = TranscriptItems.of(source(events, expanded = setOf(row), details = mapOf(request.seq to EventDetails.Gone, reply.seq to readable(cut, cut = 12), done.seq to EventDetails.Removed)))

        assertEquals(setOf(request.seq, reply.seq, done.seq), waiting.wanted)
        assertTrue(waiting.items.any { it is TranscriptItem.Detail && it.text == TranscriptWords.LOADING })
        val sentences = bounded.items.filterIsInstance<TranscriptItem.Detail>().map { it.text }
        assertTrue(sentences.containsAll(listOf(TranscriptWords.GONE, TranscriptTexts.cut(12), TranscriptTexts.REMOVED)))
        assertTrue(bounded.wanted.isEmpty())
    }

    // Spec 22.2.1: the checklist stands where the model first set it, and a pinned model that fell back says so once.
    @Test
    fun theChecklistStandsWhereTheModelFirstSetItAndAFallBackIsSaidOnce() {
        val checklist = Checklist(listOf(ChecklistItem("c1", "Open Viber", ItemState.DONE, step = 1)))
        val events = listOf(
            request(), started(choice = RunChoice.FELL_BACK), sent(1, 1), response(1, listOf("update_checklist")), result(1, 1, "update_checklist", words = "saved."),
            started(cause = RunCause.RESUME_LIMIT, choice = RunChoice.FELL_BACK, runId = "4".repeat(32)),
        )

        val items = items(source(events, records = listOf(record(1, checklist = checklist))))
        val row = items.indexOfFirst { it is TranscriptItem.Row && it.step == 1 }

        assertEquals(TranscriptItem.Checklist("checklist/1", listOf(ChecklistRow("Open Viber", ItemState.DONE)), done = 1), items[row + 1])
        assertEquals(1, items.count { it is TranscriptItem.Notice && it.text == TranscriptWords.FELL_BACK })
    }

    // Spec 22.2.1: a screenshot shows only while its run is in memory; afterwards the row keeps only the sentence.
    @Test
    fun aScreenshotShowsOnlyWhileItsRunLives() {
        val request = sent(1, 1)
        val done = result(1, 1, "look_closer", words = "look_closer sent a screenshot.")
        val events = listOf(request(), started(), request, response(1, listOf("look_closer")), done)
        val details = mapOf(done.seq to readable(TurnEvent.ResultSent(run, "call-1-1", 1, 1, "look_closer", CallStatus.DONE, "Result (step 1): look_closer sent a screenshot.", null, true, 900)))
        val row = "$run/r1/0"

        val live = items(source(events, expanded = setOf(row), details = details, screenshots = { r, c -> r == run && c == "call-1-1" }))
        val gone = items(source(events, expanded = setOf(row), details = details))

        assertTrue(live.any { it is TranscriptItem.Screenshot && it.run == run && it.call == "call-1-1" })
        assertTrue(gone.none { it is TranscriptItem.Screenshot })
        assertTrue(gone.any { it is TranscriptItem.Detail && it.text == TranscriptWords.SCREENSHOT_SENT })
    }

    // A command stored before plan 8A has no events: it is drawn from its record; the line where the conversation was
    // continued stands before the first command after it, and the line where it ended comes last.
    @Test
    fun turnsBeforeTheFirstEventAreDrawnFromTheirRecordsAndTheContinuedAndEndedLinesStand() {
        val events = listOf(request(command = 2, at = 5_000), kestrel(KestrelLineKind.ANSWER, "Done.", command = 2))

        val items = items(source(events, records = listOf(record(1), record(2, at = 5_000)), firstEventCommand = 2, continuedAtWall = 4_000, endedAtWall = 9_000))

        assertEquals("record/1/request", items.first().key)
        val continued = items.indexOfFirst { it is TranscriptItem.Continued }
        assertTrue(items[continued + 1] is TranscriptItem.OwnerWords && items[continued + 1].key == "${events.first().seq}")
        assertEquals(TranscriptItem.Ended("ended", 9_000), items.last())
    }

    // Spec 22.2.4: the edges where more pages are; the open question's card is the list's last item, inline, at its end only.
    @Test
    fun theEdgesAndTheInlineCardEndTheList() {
        val card = OwnerCard(4, "Which one?", listOf(CardChoice.Yes, CardChoice.No), question = 4, kind = QuestionKind.YES_NO)
        val events = listOf(request(), kestrel(KestrelLineKind.ASKED, "Which one?"))

        val middle = items(source(events, atStart = false, atEnd = false, card = card))
        val end = items(source(events, card = card))

        assertEquals("edge/before" to "edge/after", middle.first().key to middle.last().key)
        assertFalse(middle.any { it is TranscriptItem.Card })
        assertEquals(TranscriptItem.Card("card/4", card), end.last())
    }

    // Spec 22.2.6 and 10.6: the conversation's total adds each run's cost in its own unit, with the steps.
    @Test
    fun theTotalAddsEveryRunsCostInItsUnit() {
        val (credits, dollars) = listOf("5".repeat(32), "6".repeat(32))
        val runs = listOf(
            started(runId = credits), ended(1.2, 5, 1_000, credits),
            started(runId = dollars, cost = CostUnit.DOLLARS), ended(3.0, 4, 1_000, dollars),
        )

        assertEquals("Total: 1.20 credits · \$0.0300 · 9 steps", TranscriptItems.total(runs))
        assertEquals(null, TranscriptItems.total(emptyList()))
    }
}
```

Run: `scripts\gradle.ps1 :app:testDebugUnitTest`
Expected: FAIL, the compiler reports `Unresolved reference 'TranscriptItems'`, `Unresolved reference 'TranscriptSource'`, `Unresolved reference 'Chunks'` and `Unresolved reference 'ExpandedKeys'`.

- [ ] **Step 2: The items, their words, the chunks and the expanded keys**

In `app/src/main/kotlin/dev/kestrel/app/conversation/screen/Transcript.kt`, replace:

```kotlin
/** The owner's kinds of line in a transcript. */
internal enum class OwnerLine { COMMAND, ANSWER, STEERING, TOO_LATE, CONTINUE }

```

with nothing (an empty text), and replace:

```kotlin
/** One item of a goal's checklist on the screen. toString prints no words. */
internal data class ChecklistRow(val text: String, val state: ItemState) {
    override fun toString(): String = "ChecklistRow(text=${text.length} chars, state=$state)"
}

```

with nothing, and remove its import `dev.kestrel.agent.goal.ItemState`, which nothing in it uses any more; both types move to `TranscriptItem.kt` below, and Task 8 deletes the rest of `Transcript.kt` with its last caller.

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptItem.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.goal.ItemState
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.conversation.model.InputChannel

/** The owner's kinds of line in a transcript. */
internal enum class OwnerLine { COMMAND, ANSWER, STEERING, TOO_LATE, CONTINUE }

/** One item of a goal's checklist on the screen. toString prints no words. */
internal data class ChecklistRow(val text: String, val state: ItemState) {
    override fun toString(): String = "ChecklistRow(text=${text.length} chars, state=$state)"
}

/** How a step row stands (spec 22.2.1): how its call ended, or that it still waits for its model or acts. */
internal enum class RowStatus { DONE, FAILED, REFUSED, NOT_RUN, INVALID, CANCELLED, RUNNING, WAITING }

/**
 * One item of the transcript's lazy list (spec 22.2.4; plan 8B), with its stable [key], which is unique in its list.
 * toString prints only kinds, keys and counts, never a word of the owner's, the screen's or the model's.
 */
internal sealed interface TranscriptItem {
    val key: String

    /** Where the window of pages ends and the store holds more ([TranscriptPager]): before the first or after the last. */
    data class Edge(override val key: String) : TranscriptItem

    /** The conversation was continued here (design 9.6 of sub-project 7). */
    data class Continued(override val key: String, val atWall: Long) : TranscriptItem

    /** The conversation ended here (design 6.2 of sub-project 7). */
    data class Ended(override val key: String, val atWall: Long) : TranscriptItem

    /** The owner's words: a command with its time, an answer, steering or "continue", typed or spoken ([channel]). */
    data class OwnerWords(override val key: String, val kind: OwnerLine, val text: String, val channel: InputChannel?, val atWall: Long? = null) : TranscriptItem {
        override fun toString(): String = "OwnerWords(key=$key, kind=$kind, text=${text.length} chars)"
    }

    /** Kestrel's words, drawn as Markdown, or its question ([asked]), drawn as plain text. */
    data class KestrelWords(override val key: String, val text: String, val asked: Boolean) : TranscriptItem {
        override fun toString(): String = "KestrelWords(key=$key, text=${text.length} chars, asked=$asked)"
    }

    /** A command's final answer, drawn as Markdown (spec 22.2.5). */
    data class Answer(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Answer(key=$key, text=${text.length} chars)"
    }

    /** A note in the record. */
    data class Note(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Note(key=$key, text=${text.length} chars)"
    }

    /** How many lines and data notes a record of a command from before plan 8A left out (design 8.1 of sub-project 7). */
    data class LeftOut(override val key: String, val lines: Int, val data: Int) : TranscriptItem

    /** A goal's checklist, one card that updates, and how many of its items are done. */
    data class Checklist(override val key: String, val rows: List<ChecklistRow>, val done: Int) : TranscriptItem {
        override fun toString(): String = "Checklist(key=$key, rows=${rows.size}, done=$done)"
    }

    /** The thin heading of a run that is not its command's own agent run (spec 22.2.1). */
    data class RunHeading(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "RunHeading(key=$key)"
    }

    /** A line of its own: a pinned model that fell back, or a part of the transcript that cannot be read. */
    data class Notice(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Notice(key=$key)"
    }

    /**
     * A row that expands (spec 22.2.1): a step, with its number, its words, its status, its time and its cost; the run's
     * input; Kestrel's message to the model; a fold of reading steps; a step's thinking. [nested] inside an expanded fold
     * or row. [description] names it for TalkBack and Voice Access, with "expand" or "collapse". [waitingSince] is when a
     * request that still waits for its model was sent, from which the screen counts its seconds.
     */
    data class Row(
        override val key: String,
        val text: String,
        val expanded: Boolean,
        val description: String,
        val step: Int? = null,
        val status: RowStatus? = null,
        val seconds: Double? = null,
        val cost: String? = null,
        val nested: Boolean = false,
        val waitingSince: Long? = null,
    ) : TranscriptItem {
        override fun toString(): String = "Row(key=$key, step=$step, status=$status, expanded=$expanded, nested=$nested)"
    }

    /** The safety check's decision on a call, at its place after the question and the answer ("Confirmed by you"). */
    data class Decision(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Decision(key=$key)"
    }

    /** The title of an expanded block, with the whole block's text for Copy ([copy]), marked sensitive when copied. */
    data class Block(override val key: String, val title: String, val copy: String?) : TranscriptItem {
        override fun toString(): String = "Block(key=$key, copy=${copy?.length})"
    }

    /** One chunk of a block, at most [Chunks.LINES] lines and [Chunks.CHARS] characters, in the monospace style when [mono]. */
    data class Chunk(override val key: String, val text: String, val mono: Boolean = true) : TranscriptItem {
        override fun toString(): String = "Chunk(key=$key, text=${text.length} chars)"
    }

    /** The model's text beside a call, drawn as Markdown (spec 22.2.5). */
    data class ModelText(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "ModelText(key=$key, text=${text.length} chars)"
    }

    /** A sentence inside an expanded row: "Call 1 of 2", "Screenshot sent", "Loading…", a bound's sentence. */
    data class Detail(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Detail(key=$key)"
    }

    /** The screenshot that call [call] of run [run] sent, which shows while the run lives (spec 22.2.1). */
    data class Screenshot(override val key: String, val run: String, val call: String) : TranscriptItem

    /** A turn's footer: its models, steps, working time and cost (spec 22.2.1, item 8). */
    data class Footer(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Footer(key=$key)"
    }

    /** The open question's card, inline at the transcript's end (spec 22.2.4). */
    data class Card(override val key: String, val card: OwnerCard) : TranscriptItem
}
```

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptWords.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.DecisionAnswer
import dev.kestrel.agent.transcript.DecisionKind
import dev.kestrel.agent.transcript.InputPartKind
import dev.kestrel.agent.transcript.MessageKind
import dev.kestrel.agent.transcript.RequestFailure
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.providers.profiles.ModelRole
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The transcript's words (spec 22.2.1; plan 8B): every text that its items show, so that the tests read the owner's words. */
internal object TranscriptWords {
    const val INPUT = "What the model got first"
    const val WAITING = "Waiting for the model"
    const val NO_USABLE_CALL = "The model's reply had no usable call; asked again"
    const val FELL_BACK = "The model that you chose for this conversation can't be used now, so Kestrel used Auto."
    const val SENT = "What the model sent"
    const val MODEL_TEXT = "The model's text"
    const val THINKING = "Thinking"
    const val THINKING_UNREADABLE = "The model's thinking is not readable"
    const val UNUSABLE = "The call that Kestrel could not use"
    const val SAFETY = "The safety check"
    const val GOT_BACK = "What the model got back"
    const val SCREENSHOT_SENT = "Screenshot sent"
    const val TIMING = "Timing and cost"
    const val MESSAGE = "The message as the model got it"
    const val FIRST_ONLY = "Only the first call of a reply runs; the request's time and cost are on call 1."
    const val LOADING = "Loading…"
    const val UNREADABLE = "The details of this step can't be read."
    const val GONE = "This step is no longer kept."
    const val UNREADABLE_ROW = "This part of the transcript can't be read."
    const val EARLIER = "Loading earlier steps…"
    const val LATER = "Loading later steps…"

    fun waiting(seconds: Long): String = "$WAITING · $seconds s"

    fun requestFailed(failure: RequestFailure?): String = "The request to the model failed (${failure?.wire ?: "unknown"})"

    fun fold(steps: Int): String = "Read the screen in $steps steps"

    fun callOf(index: Int, count: Int): String = "Call ${index + 1} of $count"

    /** A run's heading, or null for its command's own agent run, which needs none. */
    fun heading(kind: RunKind?, cause: RunCause?, routine: String?): String? = when {
        kind == RunKind.ROUTINE -> "Routine '${routine.orEmpty()}'"
        cause == RunCause.ROUTINE_FAILED -> "Agent"
        cause == RunCause.RESUME_LIMIT -> "Resumed after the limit"
        cause == RunCause.RESUME_INTERRUPTION -> "Resumed after the interruption"
        cause == RunCause.RESUME_RESTART -> "Resumed after the restart"
        else -> null
    }

    fun status(status: RowStatus): String = when (status) {
        RowStatus.DONE -> "done"
        RowStatus.FAILED -> "failed"
        RowStatus.REFUSED -> "refused by Kestrel's checks"
        RowStatus.NOT_RUN -> "not run"
        RowStatus.INVALID -> "invalid call"
        RowStatus.CANCELLED -> "cancelled"
        RowStatus.RUNNING -> "running"
        RowStatus.WAITING -> "waiting for the model"
    }

    /** The safety check's decision as the transcript says it, or null when it let the action run at once. */
    fun decision(decision: DecisionKind?, answer: DecisionAnswer?): String? = when (decision) {
        DecisionKind.CONFIRM -> when (answer) {
            DecisionAnswer.YES -> "Confirmed by you"
            DecisionAnswer.COVERED -> "Covered by your earlier yes"
            DecisionAnswer.NO -> "Cancelled by you"
            DecisionAnswer.TIMEOUT -> "No answer, so cancelled"
            DecisionAnswer.INTERRUPTED -> "Interrupted, so cancelled"
            DecisionAnswer.CANCELLED, null -> "Cancelled"
        }
        DecisionKind.HAND_OVER -> "Handed over"
        DecisionKind.BLOCK -> "Blocked by Kestrel's checks"
        DecisionKind.RUN, null -> null
    }

    fun message(kind: MessageKind?): String = when (kind) {
        MessageKind.STEERING -> "Kestrel told the model what you added"
        MessageKind.RESUMED -> "Kestrel showed the model the screen after the pause"
        MessageKind.REPROMPT -> "Kestrel asked the model again"
        null -> "Kestrel told the model something"
    }

    fun part(kind: InputPartKind): String = when (kind) {
        InputPartKind.TEST_MODE -> "The test-mode note"
        InputPartKind.RECORDS -> "This conversation so far"
        InputPartKind.FACTS -> "Memory"
        InputPartKind.ROUTE_NOTES -> "Route notes"
        InputPartKind.TASK -> "The task"
        InputPartKind.FIRST_OBSERVATION -> "The first screen"
    }

    /** A row's description for TalkBack and Voice Access: "Step 4, tapped Send, done, expand". */
    fun described(step: Int?, text: String, status: RowStatus?, expanded: Boolean): String =
        listOfNotNull(step?.let { "Step $it" }, text, status?.let(::status), if (expanded) "collapse" else "expand").joinToString(", ")

    fun footer(models: List<String>, steps: Int, millis: Long, cost: String): String =
        listOfNotNull(models.takeIf { it.isNotEmpty() }?.joinToString(", then "), steps(steps), time(millis), cost).joinToString(" · ")

    fun total(cost: String, steps: Int): String = "Total: $cost · ${steps(steps)}"

    fun steps(count: Int): String = if (count == 1) "1 step" else "$count steps"

    /** "2.1 s", or "2 min 4 s" from a minute on. */
    fun time(millis: Long): String =
        if (millis < MINUTE_MILLIS) String.format(Locale.ROOT, "%.1f s", millis / 1_000.0) else "${millis / MINUTE_MILLIS} min ${millis % MINUTE_MILLIS / 1_000} s"

    /** A cost in its profile's unit (spec 10.6): AI Credits, US dollars, or the tokens of a subscription. */
    fun cost(unit: CostUnit, credits: Double, tokens: Long, estimated: Boolean): String = (if (estimated) "about " else "") + when (unit) {
        CostUnit.CREDITS -> String.format(Locale.ROOT, "%.2f credits", credits)
        CostUnit.DOLLARS -> String.format(Locale.ROOT, "$%.4f", credits / CREDITS_PER_DOLLAR)
        CostUnit.TOKENS -> String.format(Locale.ROOT, "%,d tokens", tokens)
    }

    fun asked(model: String, role: ModelRole?, atWall: Long, zone: ZoneId): String =
        "Asked $model${role?.let { " (${it.name.lowercase()})" }.orEmpty()} at ${CLOCK.format(Instant.ofEpochMilli(atWall).atZone(zone))}"

    fun reply(millis: Long): String = "Reply in ${time(millis)}"

    fun action(millis: Long): String = "Action in ${time(millis)}"

    fun tokens(input: Long, output: Long, cached: Long): String = String.format(Locale.ROOT, "Tokens: %,d in, %,d out, %,d cached", input, output, cached)

    /** Which earlier steps a request carried as their one-line summaries (0 is the run's first screen). */
    fun shrunk(steps: List<Int>): String {
        val sorted = steps.distinct().sorted()
        val numbers = sorted.filter { it > 0 }
        val runs = mutableListOf<String>()
        var from = 0
        while (from < numbers.size) {
            var to = from
            while (to + 1 < numbers.size && numbers[to + 1] == numbers[to] + 1) to++
            runs += if (to == from) "${numbers[from]}" else "${numbers[from]}–${numbers[to]}"
            from = to + 1
        }
        val parts = listOfNotNull(
            "the first screen".takeIf { sorted.firstOrNull() == 0 },
            runs.takeIf { it.isNotEmpty() }?.let { (if (numbers.size == 1) "step " else "steps ") + it.joinToString(", ") },
        )
        return "This request carried ${parts.joinToString(" and ")} as their one-line summaries."
    }

    fun leftOut(steps: Int): String = "It left out $steps earlier steps."

    private const val MINUTE_MILLIS = 60_000L

    // 1 AI Credit is $0.01 (spec 10.6).
    private const val CREDITS_PER_DOLLAR = 100.0

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ENGLISH)
}
```

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/Chunks.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

/**
 * An expanded block's chunks (spec 22.2.4; plan 8B): items of at most [LINES] lines and [CHARS] characters, so that a fully
 * expanded block of 256 KB is laid out a chunk at a time as it scrolls into view, never as one huge text. A line longer
 * than [CHARS] is cut into pieces of [CHARS], never inside a surrogate pair.
 */
internal object Chunks {
    const val LINES = 40
    const val CHARS = 4_000

    fun of(text: String): List<String> {
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var lines = 0
        for (line in text.split('\n')) {
            for (piece in pieces(line)) {
                if (lines == LINES || (lines > 0 && current.length + 1 + piece.length > CHARS)) {
                    chunks += current.toString()
                    current.clear()
                    lines = 0
                }
                if (lines > 0) current.append('\n')
                current.append(piece)
                lines++
            }
        }
        if (lines > 0) chunks += current.toString()
        return chunks
    }

    private fun pieces(line: String): List<String> {
        if (line.length <= CHARS) return listOf(line)
        val pieces = mutableListOf<String>()
        var start = 0
        while (start < line.length) {
            var end = minOf(start + CHARS, line.length)
            if (end < line.length && Character.isHighSurrogate(line[end - 1])) end--
            pieces += line.substring(start, end)
            start = end
        }
        return pieces
    }
}
```

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ExpandedKeys.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

/**
 * The transcript's expanded rows and blocks by their keys (spec 22.2.4; plan 8B), oldest first: at most [MAX], the oldest
 * expanded dropped first, so that the state that the screen saves stays bounded. toString prints only a count.
 */
internal data class ExpandedKeys(val keys: List<String> = emptyList()) {
    /** [key] expanded, or collapsed when it was expanded. */
    fun toggled(key: String): ExpandedKeys = if (key in keys) ExpandedKeys(keys - key) else ExpandedKeys((keys + key).takeLast(MAX))

    operator fun contains(key: String): Boolean = key in keys

    override fun toString(): String = "ExpandedKeys(keys=${keys.size})"

    companion object {
        const val MAX = 200

        /** How `rememberSaveable` keeps the keys across a configuration change and the process's death. */
        val Saver: Saver<ExpandedKeys, Any> = listSaver({ it.keys }, { ExpandedKeys(it.takeLast(MAX)) })
    }
}
```

- [ ] **Step 3: The items' one function**

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptItems.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.goal.Checklist as GoalChecklist
import dev.kestrel.agent.loop.StepResult
import dev.kestrel.agent.tools.Tools
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.CostUnit
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.conversation.transcript.TranscriptTexts
import dev.kestrel.conversation.transcript.TurnSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.ZoneId

/**
 * What [TranscriptItems.of] reads (spec 22.2.4; plan 8B), as plain values: the [events] of the window that the pager holds,
 * in their order, whether it holds the conversation's first ([atStart]) and newest ([atEnd]) events, every start and end of
 * its [runs], its [records], the command of its first event ([firstEventCommand]; null without events), where it was
 * continued and ended, the [expanded] keys, the [details] that the cache holds by `seq`, the open question's [card],
 * whether it is the open conversation, whose runs may still work ([live]), the [zone], and
 * whether a run's screenshot is still in memory ([screenshots]). toString prints only counts.
 */
internal class TranscriptSource(
    val events: List<EventSummary>,
    val atStart: Boolean,
    val atEnd: Boolean,
    val runs: List<EventSummary>,
    val records: List<CommandRecord>,
    val firstEventCommand: Int?,
    val continuedAtWall: Long?,
    val endedAtWall: Long?,
    val expanded: Set<String>,
    val details: Map<Long, EventDetails>,
    val card: OwnerCard?,
    val live: Boolean,
    val zone: ZoneId,
    val screenshots: (run: String, call: String) -> Boolean,
) {
    override fun toString(): String =
        "TranscriptSource(events=${events.size}, runs=${runs.size}, records=${records.size}, expanded=${expanded.size}, details=${details.size})"
}

/**
 * The items; the details that their expanded rows need and the cache does not hold yet ([wanted]); the events that each
 * expanded row reads, by the row's key ([reads]); and whether the open card is the items' last ([cardShown]), which it is
 * only while the window holds the conversation's end.
 */
internal class TranscriptPage(val items: List<TranscriptItem>, val wanted: Set<Long>, val reads: Map<String, Set<Long>>, val cardShown: Boolean) {
    /**
     * The events that the items of [keys] read: an item inside an expanded row reads its row's, which its key begins with
     * (`<row>/observation/3`), so the screen asks the cache for the rows that it shows.
     */
    fun seqs(keys: Collection<String>): Set<Long> = keys.flatMapTo(HashSet()) { key ->
        generateSequence(key) { it.substringBeforeLast('/', "").takeIf(String::isNotEmpty) }.firstNotNullOfOrNull(reads::get).orEmpty()
    }

    override fun toString(): String = "TranscriptPage(items=${items.size}, wanted=${wanted.size}, reads=${reads.size}, cardShown=$cardShown)"
}

/**
 * The transcript's items (spec 22.2.1 and 22.2.4; plan 8B): one plain function from what the screen holds to a flat list of
 * keyed items, which the conversation screen and a past conversation's page draw in one lazy list. The rules are this
 * plan's Task 6's; [total] is the conversation's header, and each turn's footer follows its final answer.
 */
internal object TranscriptItems {
    /** The tools whose steps only read the screen, which fold (spec 22.2.1). */
    val READING: Set<String> = setOf(Tools.SCROLL, Tools.WAIT, Tools.BACK, Tools.LOOK_CLOSER)

    /** How many reading steps in a row fold. */
    const val FOLD_FROM = 3

    /** The longest model's text that is drawn as Markdown; a longer one is drawn as chunks. */
    const val MARKDOWN_CHARS = 4_000

    /** The keys of the edges before and after the window, which load the next page when they come into view. */
    const val EDGE_BEFORE = "edge/before"
    const val EDGE_AFTER = "edge/after"

    fun of(source: TranscriptSource): TranscriptPage = Builder(source).build()

    /** The conversation's total in the header (spec 22.2.6): each unit's cost and the steps; null before a run ended. */
    fun total(runs: List<EventSummary>): String? {
        val ends = ends(runs) { true }
        if (ends.isEmpty()) return null
        return TranscriptWords.total(costs(ends, units(runs)), ends.sumOf { it.summary?.steps ?: 0 })
    }

    /** Command [command]'s footer (spec 22.2.1, item 8): its models, steps, working time and cost; null without an ended run. */
    fun footer(command: Int, runs: List<EventSummary>): String? {
        val ends = ends(runs) { it.command == command }
        if (ends.isEmpty()) return null
        return TranscriptWords.footer(
            ends.flatMap { it.summary?.models.orEmpty() }.distinct(),
            ends.sumOf { it.summary?.steps ?: 0 },
            ends.sumOf { it.summary?.millis ?: 0L },
            costs(ends, units(runs)),
        )
    }

    /** Each run's cost unit, by its start. */
    fun units(runs: List<EventSummary>): Map<String, CostUnit> =
        runs.filter { it.kind == EventKind.RUN_STARTED }.mapNotNull { start -> start.runId?.let { it to (start.summary?.cost ?: CostUnit.CREDITS) } }.toMap()

    private fun ends(runs: List<EventSummary>, which: (EventSummary) -> Boolean) =
        runs.filter { it.kind == EventKind.RUN_ENDED && it.summary != null && which(it) }

    // Each unit's sum, in the order of the runs that first used it.
    private fun costs(ends: List<EventSummary>, units: Map<String, CostUnit>): String =
        ends.groupBy { end -> end.runId?.let(units::get) ?: CostUnit.CREDITS }.map { (unit, runs) ->
            TranscriptWords.cost(
                unit,
                runs.sumOf { it.summary?.credits ?: 0.0 },
                runs.sumOf { (it.summary?.inputTokens ?: 0L) + (it.summary?.outputTokens ?: 0L) },
                estimated = false,
            )
        }.joinToString(" · ")
}

private const val CONTINUED = "continued"
private const val ENDED = "ended"
private val PRETTY = Json { prettyPrint = true }

// One build of the items, in two passes: the steps' events are grouped first, and then every event takes its place.
private class Builder(private val source: TranscriptSource) {
    // A step's row with the items of its expansion, which a fold may take, or items that no fold takes.
    private sealed interface Piece {
        class Step(val row: TranscriptItem.Row, val more: List<TranscriptItem>, val run: String?, val foldable: Boolean) : Piece

        class Items(val items: List<TranscriptItem>) : Piece
    }

    // The events of one step: its request, its response or failure, and its calls' results in their order; [key] is its
    // own identity (`stepKey`), which its rows' keys begin with, and [anchor] the seq of its first event in the window,
    // where its rows stand.
    private class StepEvents(val run: String?, val key: String, val anchor: Long) {
        var sent: EventSummary? = null
        var response: EventSummary? = null
        var failed: EventSummary? = null
        val results = mutableListOf<EventSummary>()
    }

    private val pieces = mutableListOf<Piece>()
    private val wanted = mutableSetOf<Long>()
    private val reads = HashMap<String, MutableSet<Long>>()
    private val endedRuns: Set<String> = source.runs.filter { it.kind == EventKind.RUN_ENDED }.mapNotNull { it.runId }.toSet()
    private val units = TranscriptItems.units(source.runs)
    private val continuedBefore: Int? = source.continuedAtWall?.let { at -> source.records.firstOrNull { it.atWall >= at }?.number }
    private var continuedShown = false
    private val fellBack = mutableSetOf<Int>()
    private val checklisted = mutableSetOf<Int>()
    private val begun: Set<Int> = source.events.filter { it.summary?.ownerLine == OwnerLineKind.REQUEST }.map { it.command }.toSet()
    private val steps = LinkedHashMap<String, StepEvents>()
    private val decisions = HashMap<String, EventSummary>()

    fun build(): TranscriptPage {
        val items = mutableListOf<TranscriptItem>()
        if (!source.atStart) items += TranscriptItem.Edge(TranscriptItems.EDGE_BEFORE)
        if (source.atStart) source.records.filter { it.number < (source.firstEventCommand ?: Int.MAX_VALUE) }.forEach { add(record(it)) }
        group()
        for (event in source.events) event(event)
        items += folded()
        if (source.atEnd) {
            val continued = source.continuedAtWall
            if (continued != null && !continuedShown && continuedBefore == null) items += TranscriptItem.Continued(CONTINUED, continued)
            source.endedAtWall?.let { items += TranscriptItem.Ended(ENDED, it) }
            source.card?.let { items += TranscriptItem.Card("card/${it.key}", it) }
        } else {
            items += TranscriptItem.Edge(TranscriptItems.EDGE_AFTER)
        }
        return TranscriptPage(items, wanted, reads, cardShown = source.atEnd && source.card != null)
    }

    private fun add(item: TranscriptItem) {
        pieces += Piece.Items(listOf(item))
    }

    private fun add(items: List<TranscriptItem>) {
        pieces += Piece.Items(items)
    }

    private fun group() {
        for (event in source.events) {
            val summary = event.summary ?: continue
            if (event.kind == EventKind.CALL_DECIDED) summary.call?.let { decisions["${event.runId}/$it"] = event }
            val key = stepKey(event, summary) ?: continue
            val step = steps.getOrPut(key) { StepEvents(event.runId, key, event.seq) }
            when (event.kind) {
                EventKind.REQUEST_SENT -> step.sent = event
                EventKind.RESPONSE_RECEIVED -> step.response = event
                EventKind.REQUEST_FAILED -> step.failed = event
                EventKind.RESULT_SENT -> step.results += event
                else -> Unit
            }
        }
    }

    // A model's step by its run and request; a routine's step, which has no request, by its run and call.
    private fun stepKey(event: EventSummary, summary: TurnSummary): String? = when (event.kind) {
        EventKind.REQUEST_SENT, EventKind.RESPONSE_RECEIVED, EventKind.REQUEST_FAILED -> "${event.runId}/r${summary.request}"
        EventKind.RESULT_SENT -> summary.request?.let { "${event.runId}/r$it" } ?: "${event.runId}/c${summary.call}"
        else -> null
    }

    // An event of a kind that this version does not know (a later plan's) is left out; one that cannot be read says so.
    private fun event(event: EventSummary) {
        val kind = event.kind ?: return
        val summary = event.summary
        if (summary == null) {
            add(TranscriptItem.Notice("${event.seq}", TranscriptWords.UNREADABLE_ROW))
            return
        }
        when (kind) {
            EventKind.OWNER_LINE -> owner(event, summary)
            EventKind.KESTREL_LINE -> kestrel(event, summary)
            EventKind.RUN_STARTED -> started(event, summary)
            EventKind.RUN_INPUT -> expandable(event, TranscriptWords.INPUT) { key, out -> input(key, event, out) }
            EventKind.MESSAGE_SENT -> expandable(event, TranscriptWords.message(summary.message)) { key, out -> message(key, event, out) }
            EventKind.CALL_DECIDED -> TranscriptWords.decision(summary.decision, summary.answer)?.let { add(TranscriptItem.Decision("${event.seq}", it)) }
            EventKind.REQUEST_SENT, EventKind.RESPONSE_RECEIVED, EventKind.REQUEST_FAILED, EventKind.RESULT_SENT -> {
                val step = stepKey(event, summary)?.let(steps::get) ?: return
                if (step.anchor == event.seq) step(step, event.command)
            }
            EventKind.RUN_ENDED -> Unit
        }
    }

    private fun owner(event: EventSummary, summary: TurnSummary) {
        val line = when (summary.ownerLine) {
            OwnerLineKind.REQUEST -> OwnerLine.COMMAND
            OwnerLineKind.ANSWERED -> OwnerLine.ANSWER
            OwnerLineKind.STEERED -> OwnerLine.STEERING
            OwnerLineKind.CONTINUED -> OwnerLine.CONTINUE
            OwnerLineKind.TOO_LATE -> OwnerLine.TOO_LATE
            null -> return
        }
        if (line == OwnerLine.COMMAND) continued(event.command)?.let { add(it) }
        add(TranscriptItem.OwnerWords("${event.seq}", line, summary.text.orEmpty(), summary.channel, event.atWall.takeIf { line == OwnerLine.COMMAND }))
    }

    private fun kestrel(event: EventSummary, summary: TurnSummary) {
        val key = "${event.seq}"
        val text = summary.text.orEmpty()
        when (summary.kestrelLine) {
            KestrelLineKind.SAID -> add(TranscriptItem.KestrelWords(key, text, asked = false))
            KestrelLineKind.ASKED -> add(TranscriptItem.KestrelWords(key, text, asked = true))
            KestrelLineKind.NOTE -> add(TranscriptItem.Note(key, text))
            KestrelLineKind.ANSWER -> {
                add(TranscriptItem.Answer(key, text))
                TranscriptItems.footer(event.command, source.runs)?.let { add(TranscriptItem.Footer("footer/${event.command}", it)) }
            }
            null -> Unit
        }
    }

    // A run's heading, and once per command that a pinned model fell back (spec 22.2.6).
    private fun started(event: EventSummary, summary: TurnSummary) {
        TranscriptWords.heading(summary.runKind, summary.cause, summary.text)?.let { add(TranscriptItem.RunHeading("${event.seq}", it)) }
        if (summary.choice == RunChoice.FELL_BACK && fellBack.add(event.command)) add(TranscriptItem.Notice("${event.seq}/fell-back", TranscriptWords.FELL_BACK))
    }

    // A row that expands to [expansion]'s items: the run's input, or Kestrel's message to the model.
    private fun expandable(event: EventSummary, text: String, expansion: (String, MutableList<TranscriptItem>) -> Unit) {
        val key = "${event.seq}"
        val open = key in source.expanded
        val items = mutableListOf<TranscriptItem>(TranscriptItem.Row(key, text, open, TranscriptWords.described(null, text, null, open)))
        if (open) expansion(key, items)
        add(items)
    }

    private fun input(key: String, event: EventSummary, out: MutableList<TranscriptItem>) {
        val input = read(event, "$key/input", out) as? TurnEvent.RunInput ?: return
        for (part in input.parts) block(out, key, "input-${part.kind.wire}", TranscriptWords.part(part.kind), part.text)
    }

    private fun message(key: String, event: EventSummary, out: MutableList<TranscriptItem>) {
        val message = read(event, "$key/message", out) as? TurnEvent.MessageSent ?: return
        block(out, key, "message", TranscriptWords.MESSAGE, message.text)
    }

    private fun step(step: StepEvents, command: Int) {
        val run = step.run
        val live = source.live && run != null && run !in endedRuns
        val number = step.sent?.summary?.step ?: step.results.firstOrNull()?.summary?.step
        val sent = step.sent
        val response = step.response
        val failed = step.failed
        when {
            response == null && failed != null ->
                addStep(step, 0, 0, number, TranscriptWords.requestFailed(failed.summary?.failure), RowStatus.FAILED, null, null, null)
            response == null && sent != null ->
                addStep(step, 0, 0, number, TranscriptWords.WAITING, if (live) RowStatus.WAITING else RowStatus.CANCELLED, null, null, null, sent.atWall.takeIf { live })
            response == null -> step.results.forEachIndexed { index, result ->
                addStep(step, index, step.results.size, number, words(result), status(result), seconds(null, result), null, result)
            }
            else -> {
                val calls = response.summary?.calls ?: 0
                val cost = response.summary?.let { cost(it, unitOf(step)) }
                if (calls == 0) {
                    addStep(step, 0, 0, number, TranscriptWords.NO_USABLE_CALL, RowStatus.INVALID, seconds(response, null), cost, null)
                } else {
                    for (index in 0 until calls) {
                        val result = step.results.getOrNull(index)
                        val status = result?.let(::status) ?: if (live) RowStatus.RUNNING else RowStatus.CANCELLED
                        val text = result?.let(::words) ?: response.summary?.tools?.getOrNull(index).orEmpty()
                        addStep(step, index, calls, number, text, status, seconds(response.takeIf { index == 0 }, result), cost.takeIf { index == 0 }, result)
                    }
                }
            }
        }
        // Spec 22.2.1: the checklist stands where the model first set it, which only a window that holds the turn's start knows.
        if (step.results.any { it.summary?.tool == Tools.UPDATE_CHECKLIST } && command in begun && checklisted.add(command)) {
            source.records.firstOrNull { it.number == command }?.checklist?.let { add(checklist("checklist/$command", it)) }
        }
    }

    private fun addStep(
        step: StepEvents, index: Int, count: Int, number: Int?, text: String, status: RowStatus, seconds: Double?, cost: String?, result: EventSummary?,
        waitingSince: Long? = null,
    ) {
        val key = "${step.key}/$index"
        val open = key in source.expanded
        val row = TranscriptItem.Row(key, text, open, TranscriptWords.described(number, text, status, open), number, status, seconds, cost, waitingSince = waitingSince)
        val tool = step.response?.summary?.tools?.getOrNull(index) ?: result?.summary?.tool
        val foldable = count == 1 && tool in TranscriptItems.READING && status != RowStatus.RUNNING && status != RowStatus.WAITING
        pieces += Piece.Step(row, if (open) expansion(key, step, index, count, result) else emptyList(), step.run, foldable)
    }

    // An expanded step row (spec 22.2.1): what the model sent, its thinking, the safety check's decision, what the model got
    // back, and the request's timing and cost on call 1.
    private fun expansion(key: String, step: StepEvents, index: Int, count: Int, result: EventSummary?): List<TranscriptItem> {
        val out = mutableListOf<TranscriptItem>()
        if (count > 1) {
            out += TranscriptItem.Detail("$key/call", TranscriptWords.callOf(index, count))
            if (index > 0) out += TranscriptItem.Detail("$key/first-only", TranscriptWords.FIRST_ONLY)
        }
        val response = step.response?.let { read(it, "$key/response", out) } as? TurnEvent.ResponseReceived
        if (response != null) {
            val call = response.calls.getOrNull(index)
            val unusable = response.unusable
            if (call != null) {
                block(out, key, "arguments", TranscriptWords.SENT, "${call.name} ${PRETTY.encodeToString(JsonObject.serializer(), call.arguments)}")
            } else if (unusable != null) {
                block(out, key, "unusable", TranscriptWords.UNUSABLE, unusable.text)
            }
            if (index == 0) {
                response.text?.let { modelText(out, key, it) }
                if (response.hidden) out += TranscriptItem.Detail("$key/hidden", TranscriptTexts.HIDDEN)
                when (response.thinking) {
                    ThinkingKind.SUMMARY -> thinking(out, key, response.summary.orEmpty())
                    ThinkingKind.UNREADABLE -> out += TranscriptItem.Detail("$key/thinking", TranscriptWords.THINKING_UNREADABLE)
                    ThinkingKind.NONE -> Unit
                }
            }
        }
        val callId = result?.summary?.call ?: response?.calls?.getOrNull(index)?.id
        callId?.let { decisions["${step.run}/$it"] }?.let { decided ->
            (read(decided, "$key/decision", out) as? TurnEvent.CallDecided)?.let { decision ->
                val lines = listOfNotNull(
                    TranscriptWords.decision(decision.decision, decision.answer) ?: decision.decision.wire,
                    decision.category?.let { "Category: $it" },
                    decision.text,
                )
                block(out, key, "decision", TranscriptWords.SAFETY, lines.joinToString("\n"), mono = false)
            }
        }
        val sent = result?.let { read(it, "$key/result", out) } as? TurnEvent.ResultSent
        if (sent != null) {
            block(out, key, "observation", TranscriptWords.GOT_BACK, listOfNotNull(sent.line, sent.body).joinToString("\n"))
            if (sent.screenshot) {
                out += TranscriptItem.Detail("$key/screenshot-sent", TranscriptWords.SCREENSHOT_SENT)
                if (source.screenshots(sent.run, sent.call)) out += TranscriptItem.Screenshot("$key/screenshot", sent.run, sent.call)
            }
        }
        if (index == 0) timing(out, key, step, result)
        return out
    }

    // When the model was asked, how long its reply and the action took, the request's tokens and cost, and the steps that
    // the request carried as their one-line summaries or left out (spec 22.2.1).
    private fun timing(out: MutableList<TranscriptItem>, key: String, step: StepEvents, result: EventSummary?) {
        val sent = step.sent ?: return
        val request = read(sent, "$key/request", out) as? TurnEvent.RequestSent
        val reply = step.response?.summary
        val asked = sent.summary
        val lines = listOfNotNull(
            TranscriptWords.asked(request?.name ?: asked?.modelName ?: asked?.model.orEmpty(), asked?.role, sent.atWall, source.zone),
            reply?.millis?.let(TranscriptWords::reply),
            result?.summary?.millis?.let(TranscriptWords::action),
            reply?.let { TranscriptWords.tokens(it.inputTokens ?: 0, it.outputTokens ?: 0, it.cachedTokens ?: 0) },
            reply?.let { cost(it, unitOf(step)) },
            request?.shrunk?.takeIf { it.isNotEmpty() }?.let(TranscriptWords::shrunk),
            request?.leftOut?.takeIf { it > 0 }?.let(TranscriptWords::leftOut),
        )
        block(out, key, "timing", TranscriptWords.TIMING, lines.joinToString("\n"), mono = false)
    }

    // A step's thinking, collapsed inside its row (spec 22.2.1).
    private fun thinking(out: MutableList<TranscriptItem>, key: String, text: String) {
        val toggle = "$key/thinking"
        val open = toggle in source.expanded
        out += TranscriptItem.Row(toggle, TranscriptWords.THINKING, open, TranscriptWords.described(null, TranscriptWords.THINKING, null, open), nested = true)
        if (open) block(out, toggle, "text", TranscriptWords.THINKING, text)
    }

    // The model's text as Markdown, or as chunks when it is longer than a Markdown item may be.
    private fun modelText(out: MutableList<TranscriptItem>, key: String, text: String) {
        if (text.length > TranscriptItems.MARKDOWN_CHARS) {
            block(out, key, "text", TranscriptWords.MODEL_TEXT, text)
            return
        }
        out += TranscriptItem.Block("$key/text", TranscriptWords.MODEL_TEXT, text)
        out += TranscriptItem.ModelText("$key/text/0", text)
    }

    // A block's title with its whole text for Copy, and its chunks (spec 22.2.4).
    private fun block(out: MutableList<TranscriptItem>, key: String, word: String, title: String, text: String, mono: Boolean = true) {
        out += TranscriptItem.Block("$key/$word", title, text)
        Chunks.of(text).forEachIndexed { index, chunk -> out += TranscriptItem.Chunk("$key/$word/$index", chunk, mono) }
    }

    // The run's event of [event] from the cache: null with "Loading…" while the cache does not hold it, which makes it
    // wanted; a bound's or a read's sentence when the details are not whole.
    private fun read(event: EventSummary, key: String, out: MutableList<TranscriptItem>): TurnEvent? {
        // [key] is `<row>/<what>`: the row reads this event while it is open.
        reads.getOrPut(key.substringBeforeLast('/')) { mutableSetOf() } += event.seq
        val details = source.details[event.seq]
        if (details == null) {
            wanted += event.seq
            out += TranscriptItem.Detail("$key/loading", TranscriptWords.LOADING)
            return null
        }
        val sentence = when (details) {
            is EventDetails.Readable -> details.cut.takeIf { it > 0 }?.let(TranscriptTexts::cut)
            EventDetails.Removed -> TranscriptTexts.REMOVED
            is EventDetails.TooLarge -> TranscriptTexts.TOO_LARGE
            EventDetails.Unreadable -> TranscriptWords.UNREADABLE
            EventDetails.Gone -> TranscriptWords.GONE
        }
        sentence?.let { out += TranscriptItem.Detail("$key/bound", it) }
        return ((details as? EventDetails.Readable)?.event as? TranscriptEvent.Run)?.event
    }

    private fun words(result: EventSummary): String = result.summary?.text?.let(StepResult::words).orEmpty()

    private fun status(result: EventSummary): RowStatus = when (result.summary?.status) {
        CallStatus.DONE -> RowStatus.DONE
        CallStatus.FAILED -> RowStatus.FAILED
        CallStatus.REFUSED -> RowStatus.REFUSED
        CallStatus.NOT_RUN -> RowStatus.NOT_RUN
        CallStatus.INVALID -> RowStatus.INVALID
        CallStatus.CANCELLED -> RowStatus.CANCELLED
        null -> RowStatus.FAILED
    }

    // The step's time: its reply's latency and its action's time.
    private fun seconds(response: EventSummary?, result: EventSummary?): Double? {
        val parts = listOfNotNull(response?.summary?.millis, result?.summary?.millis)
        return if (parts.isEmpty()) null else parts.sum() / 1_000.0
    }

    private fun unitOf(step: StepEvents): CostUnit = step.run?.let(units::get) ?: CostUnit.CREDITS

    private fun cost(summary: TurnSummary, unit: CostUnit): String =
        TranscriptWords.cost(unit, summary.credits ?: 0.0, (summary.inputTokens ?: 0L) + (summary.outputTokens ?: 0L), summary.costEstimated)

    private fun continued(command: Int): TranscriptItem? =
        source.continuedAtWall?.takeIf { command == continuedBefore && !continuedShown }?.let {
            continuedShown = true
            TranscriptItem.Continued(CONTINUED, it)
        }

    private fun checklist(key: String, checklist: GoalChecklist) =
        TranscriptItem.Checklist(key, checklist.items.map { ChecklistRow(it.text, it.state) }, checklist.done)

    // A command from before plan 8A, drawn from its record as before.
    private fun record(record: CommandRecord): List<TranscriptItem> = buildList {
        val key = "record/${record.number}"
        continued(record.number)?.let { add(it) }
        add(TranscriptItem.OwnerWords("$key/request", OwnerLine.COMMAND, record.request, record.channel, record.atWall))
        if (record.droppedLines > 0 || record.droppedData > 0) add(TranscriptItem.LeftOut("$key/left-out", record.droppedLines, record.droppedData))
        record.lines.forEachIndexed { index, line ->
            val at = "$key/$index"
            add(
                when (line.kind) {
                    LineKind.KESTREL_SAID -> TranscriptItem.KestrelWords(at, line.text, asked = false)
                    LineKind.KESTREL_ASKED -> TranscriptItem.KestrelWords(at, line.text, asked = true)
                    LineKind.OWNER_ANSWERED -> TranscriptItem.OwnerWords(at, OwnerLine.ANSWER, line.text, line.channel)
                    LineKind.OWNER_STEERED -> TranscriptItem.OwnerWords(at, OwnerLine.STEERING, line.text, line.channel)
                    LineKind.OWNER_TOO_LATE -> TranscriptItem.OwnerWords(at, OwnerLine.TOO_LATE, line.text, line.channel)
                    LineKind.OWNER_CONTINUED -> TranscriptItem.OwnerWords(at, OwnerLine.CONTINUE, line.text, line.channel)
                    LineKind.NOTE -> TranscriptItem.Note(at, line.text)
                },
            )
        }
        record.checklist?.let { add(checklist("$key/checklist", it)) }
        record.answer?.let { add(TranscriptItem.Answer("$key/answer", it)) }
    }

    // Folding (spec 22.2.1): FOLD_FROM or more foldable steps in a row of one run become one row, which expands to them.
    private fun folded(): List<TranscriptItem> {
        val out = mutableListOf<TranscriptItem>()
        var from = 0
        while (from < pieces.size) {
            val piece = pieces[from]
            if (piece !is Piece.Step || !piece.foldable) {
                out += if (piece is Piece.Step) listOf<TranscriptItem>(piece.row) + piece.more else (piece as Piece.Items).items
                from++
                continue
            }
            var to = from
            while (to < pieces.size && (pieces[to] as? Piece.Step)?.let { it.foldable && it.run == piece.run } == true) to++
            val run = pieces.subList(from, to).map { it as Piece.Step }
            if (run.size < TranscriptItems.FOLD_FROM) {
                run.forEach { out += it.row; out += it.more }
            } else {
                val key = "fold/${run.first().row.key}"
                val open = key in source.expanded
                val text = TranscriptWords.fold(run.size)
                out += TranscriptItem.Row(key, text, open, TranscriptWords.described(null, text, null, open))
                if (open) run.forEach { out += it.row.copy(nested = true); out += it.more }
            }
            from = to
        }
        return out
    }
}
```

- [ ] **Step 4: Run the tests**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL; `:app` + 19 tests, none failed; `TranscriptTest` 3 as before (its `Transcript` reads the moved types).

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptItem.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptWords.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptItems.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/Chunks.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/ExpandedKeys.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/Transcript.kt app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptItemsTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/screen/ChunksTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/screen/ExpandedKeysTest.kt
git commit -m "feat(app): the transcript's items in one plain function: turns, runs' headings, step rows with time, cost and status, folding, live progress, expanded blocks in chunks, footers and the total; :app +19 (plan 8B)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 7: The window of pages and the cache of details

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptPager.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/screen/DetailsCache.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptPagerTest.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/screen/DetailsCacheTest.kt`

**Interfaces:**
- Consumes: Task 3's `TranscriptStore.before`, `runs` and `appended`; plan 8A's `TranscriptStore.page` and `details`.
- Produces: `TranscriptWindow(events, atStart, atEnd, runs, firstEventCommand, loaded)`; `TranscriptReads` and `transcriptReads(store, conversation)`; `TranscriptPager(reads, scope, background)` with `window`, `start()`, `nearStart()`, `nearEnd()`, `MAX_EVENTS` (500); `DetailsCache(read, scope, background)` with `details`, `show(seqs)`, `MAX_EVENTS` (16) and `MAX_TEXT_BYTES` (4 MB).

Counts: `:app` JVM + 9 (1,055 after Task 6's 1,046: `TranscriptPagerTest` 5, `DetailsCacheTest` 4).

Main spec 22.2.4: the list reads the summaries in pages of 100 events by `seq`, so that a goal of 2,000 steps does not load all its rows, and the open command's newest events come from memory as they arrive; a collapsed row draws only its summary, and its details are read, decrypted and inflated only when the owner expands it, off the main thread, through a cache of at most 16 events or 4 MB of text, the least recently used going first. The screen tells the cache which events the rows on the screen read (`show`), and the cache never lets those go: the bound takes the least recently used of the others, so that a row on the screen never waits on "Loading…" for details that the bound took while more than 16 events are open. The pager is the window (see "Changes to the design"): it opens at the newest page, holds at most 5 pages, loads the page before or after it when the list nears an edge, drops the page at the other edge, and joins the newest events that the store gives from memory while the window holds the conversation's end; while the owner reads older pages, the newest wait in the store, and only the runs' starts and ends, which the footers and the total read, follow them. One lock orders every change of the window, so that an arrival and a page never interleave.

- [ ] **Step 1: Write the failing tests**

Create `app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptPagerTest.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TurnSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The window of pages over a conversation's transcript (spec 22.2.4; plan 8B). */
class TranscriptPagerTest {
    private class Reads(count: Int) : TranscriptReads {
        val events = (1..count).map { summary(it.toLong()) }.toMutableList()
        var reads = 0
        val arrivals = MutableSharedFlow<List<EventSummary>>()

        override suspend fun after(afterSeq: Long, limit: Int): List<EventSummary> {
            reads++
            return events.filter { it.seq > afterSeq }.take(limit)
        }

        override suspend fun before(beforeSeq: Long, limit: Int): List<EventSummary> {
            reads++
            return events.filter { it.seq < beforeSeq }.takeLast(limit)
        }

        override suspend fun runs(): List<EventSummary> = events.filter { it.kind == EventKind.RUN_STARTED || it.kind == EventKind.RUN_ENDED }

        override val appended: Flow<List<EventSummary>> = arrivals
    }

    private fun TestScope.pager(reads: Reads): TranscriptPager =
        TranscriptPager(reads, backgroundScope, StandardTestDispatcher(testScheduler)).also {
            it.start()
            testScheduler.advanceUntilIdle()
        }

    private fun TestScope.repeatSettled(times: Int, change: () -> Unit) = repeat(times) {
        change()
        testScheduler.advanceUntilIdle()
    }

    @Test
    fun theWindowOpensAtTheNewestPageAndKnowsWhereItStands() = runTest {
        val long = pager(Reads(250)).window.value
        val short = pager(Reads(50)).window.value

        assertEquals((151L..250L).toList(), long.events.map { it.seq })
        assertEquals(false to true, long.atStart to long.atEnd)
        assertEquals(1, long.firstEventCommand)
        assertTrue(short.loaded && short.atStart && short.atEnd)
        assertEquals(50, short.events.size)
    }

    // Spec 22.2.4: a conversation of 2,000 steps never holds more than 5 pages of summaries.
    @Test
    fun scrollingUpLoadsOlderPagesAndKeepsAtMostFivePages() = runTest {
        val pager = pager(Reads(6_000))

        repeatSettled(10) { pager.nearStart() }

        val window = pager.window.value
        assertEquals((4_901L..5_400L).toList(), window.events.map { it.seq })
        assertEquals(TranscriptPager.MAX_EVENTS, window.events.size)
        assertFalse(window.atStart || window.atEnd)
    }

    @Test
    fun scrollingDownLoadsNewerPagesUntilTheNewest() = runTest {
        val pager = pager(Reads(6_000))
        repeatSettled(10) { pager.nearStart() }

        repeatSettled(7) { pager.nearEnd() }

        val window = pager.window.value
        assertTrue(window.atEnd)
        assertEquals((5_501L..6_000L).toList(), window.events.map { it.seq })
    }

    // Spec 22.2.4: the open command's newest events come from memory as they arrive; a gap between the window and what came
    // is read from the store.
    @Test
    fun theNewestEventsComeFromMemoryAndAGapIsReadFromTheStore() = runTest {
        val reads = Reads(250)
        val pager = pager(reads)
        val before = reads.reads

        reads.events += summary(251)
        reads.arrivals.emit(listOf(summary(251)))
        testScheduler.advanceUntilIdle()
        val fromMemory = pager.window.value.events.last().seq
        val readsAfterMemory = reads.reads
        reads.events += (252L..255L).map { summary(it) }
        reads.arrivals.emit(listOf(summary(255)))
        testScheduler.advanceUntilIdle()

        assertEquals(251L, fromMemory)
        assertEquals(before, readsAfterMemory)
        assertEquals((151L..255L).toList(), pager.window.value.events.map { it.seq })
    }

    // While the owner reads older pages, the newest events wait in the store; the runs' ends, which the footers and the
    // total read, still follow.
    @Test
    fun whileTheOwnerReadsOlderPagesTheNewestWaitAndTheRunsFollow() = runTest {
        val reads = Reads(1_000)
        val pager = pager(reads)
        repeatSettled(5) { pager.nearStart() }
        val ended = summary(1_001, EventKind.RUN_ENDED)

        reads.events += ended
        reads.arrivals.emit(listOf(ended))
        testScheduler.advanceUntilIdle()

        val window = pager.window.value
        assertFalse(window.atEnd)
        assertTrue(window.events.none { it.seq == 1_001L })
        assertEquals(1_001L, window.runs.last().seq)
    }

    private companion object {
        fun summary(seq: Long, kind: EventKind = EventKind.RESULT_SENT): EventSummary =
            EventSummary("e$seq", seq, 1, "run", kind, 0, TurnSummary(), removed = false)
    }
}
```

Create `app/src/test/kotlin/dev/kestrel/app/conversation/screen/DetailsCacheTest.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.KestrelLineKind
import dev.kestrel.conversation.transcript.TranscriptEvent
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cache of the expanded rows' details (spec 22.2.4; plan 8B). */
class DetailsCacheTest {
    private fun line(chars: Int) = EventDetails.Readable(TranscriptEvent.KestrelLine(KestrelLineKind.SAID, "x".repeat(chars)), 0)

    private fun TestScope.cache(read: suspend (Long) -> EventDetails) = DetailsCache(read, backgroundScope, StandardTestDispatcher(testScheduler))

    private fun TestScope.show(cache: DetailsCache, vararg seqs: Long) {
        cache.show(seqs.toSet())
        testScheduler.advanceUntilIdle()
    }

    // Spec 22.2.4: a row's details are read only when it expands, once, and never on the caller's thread.
    @Test
    fun aRowsDetailsAreReadOnceAndNeverOnTheCallersThread() = runTest {
        val asked = mutableListOf<Long>()
        val cache = cache { seq -> line(10).also { asked += seq } }

        cache.show(setOf(1L, 2L))
        val before = asked.toList()
        testScheduler.advanceUntilIdle()
        show(cache, 1L, 2L)

        assertTrue(before.isEmpty())
        assertEquals(listOf(1L, 2L), asked.sorted())
        assertEquals(setOf(1L, 2L), cache.details.value.keys)
    }

    // Spec 22.2.4: at most 16 events, the least recently used going first.
    @Test
    fun atMost16EventsAreKeptTheLeastRecentlyUsedGoingFirst() = runTest {
        val cache = cache { line(10) }

        show(cache, *(1L..16L).toList().toLongArray())
        show(cache, 1L)
        show(cache, 17L)

        val kept = cache.details.value.keys
        assertEquals(DetailsCache.MAX_EVENTS, kept.size)
        assertTrue(1L in kept && 17L in kept)
        assertFalse(2L in kept)
    }

    // Spec 22.2.4: at most 4 MB of text.
    @Test
    fun atMost4MegabytesOfTextAreKept() = runTest {
        val cache = cache { line(DetailsCache.MAX_TEXT_BYTES / 6) }

        show(cache, 1L, 2L, 3L)
        show(cache, 4L)

        assertEquals(setOf(2L, 3L, 4L), cache.details.value.keys)
    }

    // Plan 8B: the rows on the screen keep their details beyond the bound, so none of them waits on "Loading…" for ever;
    // once they leave the screen, the bound takes the least recently used of them.
    @Test
    fun theRowsOnTheScreenKeepTheirDetailsBeyondTheBound() = runTest {
        val asked = mutableListOf<Long>()
        val cache = cache { seq -> line(10).also { asked += seq } }

        show(cache, *(1L..20L).toList().toLongArray())
        show(cache, *(1L..20L).toList().toLongArray())

        assertEquals((1L..20L).toSet(), cache.details.value.keys)
        assertEquals((1L..20L).toList(), asked.sorted())

        show(cache, 21L, 22L)

        val kept = cache.details.value.keys
        assertEquals(DetailsCache.MAX_EVENTS, kept.size)
        assertTrue(21L in kept && 22L in kept)
    }
}
```

Run: `scripts\gradle.ps1 :app:testDebugUnitTest`
Expected: FAIL, the compiler reports `Unresolved reference 'TranscriptReads'`, `Unresolved reference 'TranscriptPager'` and `Unresolved reference 'DetailsCache'`.

- [ ] **Step 2: The window of pages**

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptPager.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.TranscriptStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The summaries that a transcript's list holds (spec 22.2.4; plan 8B): its [events] in their order, whether they begin
 * with the conversation's first ([atStart]) and end with its newest ([atEnd]), every start and end of its [runs], the
 * command of its first event ([firstEventCommand]), and whether the first read has ended ([loaded]). toString prints only
 * counts.
 */
internal data class TranscriptWindow(
    val events: List<EventSummary> = emptyList(),
    val atStart: Boolean = false,
    val atEnd: Boolean = false,
    val runs: List<EventSummary> = emptyList(),
    val firstEventCommand: Int? = null,
    val loaded: Boolean = false,
) {
    override fun toString(): String = "TranscriptWindow(events=${events.size}, atStart=$atStart, atEnd=$atEnd, runs=${runs.size}, loaded=$loaded)"
}

/** What the pager reads of one conversation's transcript; [transcriptReads] reads the store, and the JVM tests a fake. */
internal interface TranscriptReads {
    suspend fun after(afterSeq: Long, limit: Int): List<EventSummary>

    suspend fun before(beforeSeq: Long, limit: Int): List<EventSummary>

    suspend fun runs(): List<EventSummary>

    /** The conversation's newest events, from memory, as the store stores them. */
    val appended: Flow<List<EventSummary>>
}

/** [conversation]'s transcript in [store]. */
internal fun transcriptReads(store: TranscriptStore, conversation: ConversationId): TranscriptReads = object : TranscriptReads {
    override suspend fun after(afterSeq: Long, limit: Int) = store.page(conversation, afterSeq, limit)

    override suspend fun before(beforeSeq: Long, limit: Int) = store.before(conversation, beforeSeq, limit)

    override suspend fun runs() = store.runs(conversation)

    override val appended: Flow<List<EventSummary>> = store.appended.filter { it.conversation == conversation }.map { it.events }

    override fun toString(): String = "TranscriptReads"
}

/**
 * A window of at most [MAX_EVENTS] summaries over one conversation's transcript (spec 22.2.4; plan 8B): it opens at the
 * newest page, loads the page before or after it as the list nears an edge ([nearStart], [nearEnd]) and drops the page
 * at the other edge, and joins the newest events that [reads] gives from memory while it holds the conversation's end; a
 * gap between what it holds and what came is read from the store. While the owner reads older pages, the newest events
 * wait in the store, and only the runs follow them. Every read runs on [background]; one lock orders every change.
 */
internal class TranscriptPager(
    private val reads: TranscriptReads,
    private val scope: CoroutineScope,
    private val background: CoroutineDispatcher = Dispatchers.Default,
) {
    private val state = MutableStateFlow(TranscriptWindow())
    private val lock = Mutex()

    val window: StateFlow<TranscriptWindow> = state.asStateFlow()

    /** Follows the newest events, and then opens the window at the newest page; once. */
    fun start() {
        scope.launch(background) {
            launch(start = CoroutineStart.UNDISPATCHED) { reads.appended.collect { arrived(it) } }
            lock.withLock { open() }
        }
    }

    /** The list nears its first item: the page before the window comes, and the newest beyond [MAX_EVENTS] goes. */
    fun nearStart() {
        scope.launch(background) { lock.withLock { older() } }
    }

    /** The list nears its last item: the page after the window comes, and the oldest beyond [MAX_EVENTS] goes. */
    fun nearEnd() {
        scope.launch(background) { lock.withLock { newer() } }
    }

    private suspend fun open() {
        val newest = reads.before(Long.MAX_VALUE, PAGE)
        val first = newest.firstOrNull()
        val atStart = first == null || first.seq <= 1
        val command = when {
            first == null -> null
            atStart -> first.command
            else -> reads.after(0, 1).firstOrNull()?.command
        }
        state.value = TranscriptWindow(newest, atStart, atEnd = true, runs = reads.runs(), firstEventCommand = command, loaded = true)
    }

    private suspend fun older() {
        val now = state.value
        val first = now.events.firstOrNull() ?: return
        if (!now.loaded || now.atStart) return
        val page = reads.before(first.seq, PAGE)
        val all = page + now.events
        val kept = all.take(MAX_EVENTS)
        state.value = now.copy(events = kept, atStart = page.firstOrNull()?.let { it.seq <= 1 } ?: true, atEnd = now.atEnd && kept.size == all.size)
    }

    private suspend fun newer() {
        val now = state.value
        if (!now.loaded || now.atEnd) return
        val page = reads.after(now.events.lastOrNull()?.seq ?: 0, PAGE)
        val all = now.events + page
        val kept = all.takeLast(MAX_EVENTS)
        state.value = now.copy(events = kept, atEnd = page.size < PAGE, atStart = now.atStart && kept.size == all.size, runs = withRuns(now.runs, page))
    }

    private suspend fun arrived(events: List<EventSummary>) = lock.withLock {
        val now = state.value
        // Before the window opens, the store holds what came, and the first read reads it.
        if (!now.loaded) return@withLock
        if (!now.atEnd) {
            state.value = now.copy(runs = withRuns(now.runs, events))
            return@withLock
        }
        val last = now.events.lastOrNull()?.seq ?: 0
        val fresh = events.filter { it.seq > last }
        val joined = if (fresh.isEmpty() || fresh.first().seq == last + 1) fresh else missing(last)
        val all = now.events + joined
        val kept = all.takeLast(MAX_EVENTS)
        state.value = now.copy(
            events = kept,
            atStart = now.atStart && kept.size == all.size,
            runs = withRuns(now.runs, events + joined),
            firstEventCommand = now.firstEventCommand ?: all.firstOrNull()?.command,
        )
    }

    // Every event after [last], from the store, a page at a time.
    private suspend fun missing(last: Long): List<EventSummary> {
        val read = mutableListOf<EventSummary>()
        do {
            val page = reads.after(read.lastOrNull()?.seq ?: last, PAGE)
            read += page
        } while (page.size == PAGE)
        return read
    }

    private fun withRuns(runs: List<EventSummary>, events: List<EventSummary>): List<EventSummary> =
        (runs + events.filter { it.kind == EventKind.RUN_STARTED || it.kind == EventKind.RUN_ENDED }).distinctBy { it.seq }.sortedBy { it.seq }

    override fun toString(): String = "TranscriptPager(${state.value})"

    companion object {
        /** The summaries of one page (spec 22.2.4). */
        const val PAGE = TranscriptStore.PAGE

        /** The summaries that the window holds at most: 5 pages. */
        const val MAX_EVENTS = 5 * PAGE
    }
}
```

- [ ] **Step 3: The cache of details**

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/DetailsCache.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.TranscriptEvent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The details of a transcript's expanded rows (spec 22.2.4; plan 8B): [read] reads, decrypts and inflates an event's
 * details only when an expanded row on the screen reads them, on [background], never on the caller's thread, and the
 * cache keeps at most [MAX_EVENTS] events or [MAX_TEXT_BYTES] of their text, the least recently used going first, except
 * the details of the rows on the screen, which it keeps while they are there. [details] is what the items read. Any thread
 * may call [show].
 */
internal class DetailsCache(
    private val read: suspend (Long) -> EventDetails,
    private val scope: CoroutineScope,
    private val background: CoroutineDispatcher = Dispatchers.Default,
) {
    private class Entry(val details: EventDetails, val bytes: Long)

    private val lock = Any()

    // In the order of their use, the least recently used first.
    private val entries = LinkedHashMap<Long, Entry>(MAX_EVENTS, LOAD_FACTOR, true)
    private val loading = mutableSetOf<Long>()
    private var shown = emptySet<Long>()
    private var bytes = 0L
    private val state = MutableStateFlow<Map<Long, EventDetails>>(emptyMap())

    val details: StateFlow<Map<Long, EventDetails>> = state.asStateFlow()

    /**
     * The rows on the screen read [seqs]: those that the cache holds are used now and kept while they are on the screen,
     * and the others are read.
     */
    fun show(seqs: Set<Long>) {
        val missing = synchronized(lock) {
            shown = seqs
            seqs.forEach { entries[it] }
            trim()
            seqs.filter { it !in entries && loading.add(it) }
        }
        for (seq in missing) {
            scope.launch(background) {
                val details = read(seq)
                synchronized(lock) {
                    loading -= seq
                    put(seq, details)
                }
            }
        }
    }

    private fun put(seq: Long, details: EventDetails) {
        val entry = Entry(details, weight(details))
        entries.remove(seq)?.let { bytes -= it.bytes }
        entries[seq] = entry
        bytes += entry.bytes
        trim()
    }

    // The bound takes the least recently used of the details that no row on the screen reads.
    private fun trim() {
        while (entries.size > MAX_EVENTS || bytes > MAX_TEXT_BYTES) {
            val eldest = entries.entries.firstOrNull { it.key !in shown } ?: break
            bytes -= eldest.value.bytes
            entries.remove(eldest.key)
        }
        state.value = entries.mapValues { it.value.details }
    }

    override fun toString(): String = "DetailsCache(events=${entries.size}, bytes=$bytes)"

    companion object {
        const val MAX_EVENTS = 16
        const val MAX_TEXT_BYTES = 4 * 1024 * 1024
        private const val LOAD_FACTOR = 0.75f

        // The bytes of an event's texts in memory, two per character, which the bound counts.
        internal fun weight(details: EventDetails): Long {
            val event = (details as? EventDetails.Readable)?.event ?: return 0
            val chars = when (event) {
                is TranscriptEvent.OwnerLine -> event.text.length
                is TranscriptEvent.KestrelLine -> event.text.length
                is TranscriptEvent.Run -> when (val run = event.event) {
                    is TurnEvent.RunInput -> run.parts.sumOf { it.text.length }
                    is TurnEvent.ResponseReceived ->
                        (run.text?.length ?: 0) + (run.summary?.length ?: 0) + run.calls.sumOf { it.arguments.toString().length } + (run.unusable?.text?.length ?: 0)
                    is TurnEvent.ResultSent -> (run.line?.length ?: 0) + (run.body?.length ?: 0)
                    is TurnEvent.MessageSent -> run.text.length
                    is TurnEvent.CallDecided -> run.text?.length ?: 0
                    is TurnEvent.RunStarted -> run.routine?.length ?: 0
                    is TurnEvent.RequestSent, is TurnEvent.RequestFailed, is TurnEvent.RunEnded -> 0
                }
            }
            return 2L * chars
        }
    }
}
```

- [ ] **Step 4: Run the tests**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL; `:app` + 9 tests, none failed.

- [ ] **Step 5: Commit**

```powershell
git add app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptPager.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/DetailsCache.kt app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptPagerTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/screen/DetailsCacheTest.kt
git commit -m "feat(app): the transcript's window of at most 5 pages with the newest events from memory, and the cache of at most 16 events or 4 MB of expanded details that keeps the rows on the screen; :app +9 (plan 8B)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

### Task 8: The screen

**Files:**
- Create: `app/src/main/kotlin/dev/kestrel/app/conversation/screen/OpenTranscript.kt`, `screen/SensitiveClip.kt`, `screen/ModelPicker.kt`, `screen/EdgeWatch.kt`, `app/src/main/kotlin/dev/kestrel/app/settings/ModelBriefing.kt`, `app/src/test/kotlin/dev/kestrel/app/settings/ModelBriefingTest.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/screen/EdgeWatchTest.kt`
- Modify: `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationActivity.kt`, `screen/ConversationApp.kt`, `screen/ConversationScreenRules.kt`, `screen/ConversationScreenViewModel.kt`, `screen/ConversationViews.kt`, `screen/PastConversations.kt`, `screen/PastViews.kt`, `screen/ScreenGuard.kt`, `screen/TranscriptViews.kt`, `app/src/main/kotlin/dev/kestrel/app/settings/AboutPage.kt`, `settings/SettingsApp.kt`, `app/src/main/res/values/strings_conversation.xml`, `app/src/main/res/values/strings.xml`
- Delete: `app/src/main/kotlin/dev/kestrel/app/conversation/screen/Transcript.kt`, `app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptTest.kt`
- Test: `app/src/test/kotlin/dev/kestrel/app/conversation/screen/ConversationScreenRulesTest.kt`, `screen/TranscriptItemsTest.kt`, `app/src/androidTest/kotlin/dev/kestrel/app/conversation/screen/ConversationViewsTest.kt` (rewritten)

**Interfaces:**
- Consumes: Tasks 1 to 7.
- Produces: `ScreenState.shown` and `ScreenUi(shown, records, continuedAtWall, endedAtWall, goal, stopAndNew, card, model)`; `OpenTranscript(id, store, parent)` with `pager`, `cache` and `close()`; `ConversationScreenViewModel.transcript`, `openTranscript(id)`, `pickerChoices`, `loadPicker()`, `chooseModel(choice)`, `screenshot(run, call)` and `nowWall`; `ConversationActions.chooseModel` and `openPicker`; `TranscriptActions`, `TranscriptHost`, `TranscriptList(items, zone, actions, cardRow, modifier)`, `TranscriptPane(…)`, `EdgeWatch`, `ListView` and `WindowEdge`, `TRANSCRIPT_TAG`, `itemTag(key)`, `copyTag(key)`; `ModelPicker(current, choices, onOpen, onChoose)`, `MODEL_PICKER_TAG`, `modelTag(choice)`; `SensitiveClip.copy(context, text)`; `ScreenGuard.secure(window)`; `PastTranscript(id, date, records, continuedAtWall, endedAtWall)`; `ModelBriefing.text(marked)` and `ModelBriefingPage`.

Counts: `:app` JVM + 1 (1,056 after Task 7's 1,055: `TranscriptTest` 3 deleted, `TranscriptItemsTest` 17 + 1, `ModelBriefingTest` 1, `EdgeWatchTest` 2, `ConversationScreenRulesTest` 9 as before); `:app` device + 3 (542 with AD₀ = 539: `ConversationViewsTest` 8 + 3).

The conversation screen draws the open conversation's transcript from its events (main spec 22.2.1 and 22.2.4), and a past conversation's page draws its own the same way, read-only: one `TranscriptPane` over one `OpenTranscript`, the window of pages and the cache of details of one conversation in a scope of their own. The view model keeps the open conversation's, so that a rotation keeps its pages and its cache; a past conversation's page opens its own and closes it when it goes. The screen's state names the conversation whose transcript it shows (`shown`): the open one, or the one that has just ended, until the next one opens. The expanded keys are `rememberSaveable`, at most 200. The items are built off the main thread, and the list tells the cache which rows are on the screen, whose details it keeps. The owner's scroll near an edge of the window asks for one page there, once per approach (`EdgeWatch`), and a page that comes before the window keeps the item that he was reading in sight, so that the edge never loads the pages before it in a cascade. The open question's card is the list's last item, inline (see "Changes to the design" for a confirmation), while the window holds the conversation's end; otherwise, and while the first page loads, it stands below the list, so that a question that waits is always in sight while the screen is in front. The top bar holds the model picker, with the conversation's choice, and the conversation's total. The window sets `FLAG_SECURE` before its content, and every dialog and menu of the screen inherits it (Compose's `SecureFlagPolicy.Inherit`). Copy marks its clip sensitive. A link asks first. The About page shows "What Kestrel tells the model": the system prompt that the datamarking switch chooses and the tools, the same for every request (main spec 22.2.1, item 2). `Transcript.kt`, whose records-only lines `TranscriptItems` replaces, goes with its last caller.

- [ ] **Step 1: Change the JVM tests**

In `app/src/test/kotlin/dev/kestrel/app/conversation/screen/ConversationScreenRulesTest.kt`, add the import `org.junit.Assert.assertNull` where the file lacks it, and replace:

```kotlin
        val lines = ConversationScreenRules.ui(state, ConversationView(command = 1), null).lines
        assertEquals(TranscriptLine.Owner(OwnerLine.COMMAND, "Open Viber", InputChannel.TEXT, 1_000), lines.first())
        assertEquals(TranscriptLine.Ended(61_000), lines.last())

        val next = CommandRecord(1, 70_000, InputChannel.VOICE, "Call Ana")
        state = ConversationScreenRules.viewed(state, ConversationView(id = other, command = 2, records = listOf(next)), none, nowWall = 70_000).state
        assertEquals(
            listOf<TranscriptLine>(TranscriptLine.Owner(OwnerLine.COMMAND, "Call Ana", InputChannel.VOICE, 70_000)),
            ConversationScreenRules.ui(state, ConversationView(), null).lines,
        )
```

with:

```kotlin
        // Plan 8B: the screen still shows the closed conversation's transcript, by its id, with its records and its end.
        val closed = ConversationScreenRules.ui(state, ConversationView(command = 1), null)
        assertEquals(Triple(id, listOf(record), 61_000L), Triple(closed.shown, closed.records, closed.endedAtWall))

        val next = CommandRecord(1, 70_000, InputChannel.VOICE, "Call Ana")
        state = ConversationScreenRules.viewed(state, ConversationView(id = other, command = 2, records = listOf(next)), none, nowWall = 70_000).state
        val opened = ConversationScreenRules.ui(state, ConversationView(), null)
        assertEquals(Triple(other, listOf(next), null), Triple(opened.shown, opened.records, opened.endedAtWall))
```

and replace:

```kotlin
        assertTrue(ConversationScreenRules.ui(closed.state, ConversationView(), null).lines.isEmpty())
```

with:

```kotlin
        assertNull(ConversationScreenRules.ui(closed.state, ConversationView(), null).shown)
```

In `app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptItemsTest.kt`, add the imports `dev.kestrel.conversation.model.LineKind` and `dev.kestrel.conversation.model.RecordLine`, and replace:

```kotlin
    // A command stored before plan 8A has no events: it is drawn from its record; the line where the conversation was
```

with:

```kotlin
    // A command from before plan 8A shows its record as before: the owner's command, what the record's bounds left out,
    // Kestrel's lines, the owner's answers, steering, words too late and "continue", the notes, the checklist and the
    // answer; no item prints a word (plan 8B; it was `TranscriptTest`'s).
    @Test
    fun aCommandFromBeforePlan8AShowsItsRecordInOrderAndPrintsNoWords() {
        val record = CommandRecord(
            number = 1,
            atWall = 1_000,
            channel = InputChannel.VOICE,
            request = "Plan the trip",
            lines = listOf(
                RecordLine(LineKind.KESTREL_ASKED, "Which day?"),
                RecordLine(LineKind.OWNER_ANSWERED, "Friday", InputChannel.TEXT),
                RecordLine(LineKind.KESTREL_SAID, "On it."),
                RecordLine(LineKind.OWNER_STEERED, "Also book a hotel", InputChannel.VOICE),
                RecordLine(LineKind.OWNER_TOO_LATE, "And a car", InputChannel.VOICE),
                RecordLine(LineKind.OWNER_CONTINUED, "continue", InputChannel.TEXT),
                RecordLine(LineKind.NOTE, "A routine ran"),
            ),
            droppedLines = 2,
            answer = "Done.",
            checklist = Checklist(listOf(ChecklistItem("c1", "Find a train", ItemState.DONE, step = 1))),
        )

        val items = items(source(emptyList(), records = listOf(record), firstEventCommand = null))

        assertEquals(
            listOf("OwnerWords", "LeftOut", "KestrelWords", "OwnerWords", "KestrelWords", "OwnerWords", "OwnerWords", "OwnerWords", "Note", "Checklist", "Answer"),
            items.map { it::class.simpleName },
        )
        assertEquals(
            listOf(OwnerLine.COMMAND, OwnerLine.ANSWER, OwnerLine.STEERING, OwnerLine.TOO_LATE, OwnerLine.CONTINUE),
            items.filterIsInstance<TranscriptItem.OwnerWords>().map { it.kind },
        )
        assertFalse(items.joinToString().let { it.contains("trip") || it.contains("Friday") || it.contains("train") })
    }

    // A command stored before plan 8A has no events: it is drawn from its record; the line where the conversation was
```

Delete `app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptTest.kt`.

Create `app/src/test/kotlin/dev/kestrel/app/conversation/screen/EdgeWatchTest.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import org.junit.Assert.assertEquals
import org.junit.Test

/** When the owner's scroll asks for a page of the transcript's window (spec 22.2.4; plan 8B). */
class EdgeWatchTest {
    // Reaching the top asks once; the page that came keeps the item in sight, far from the edge, so nothing more is asked
    // until the owner scrolls up to the edge again.
    @Test
    fun theEdgeBeforeAsksOncePerApproach() {
        val watch = EdgeWatch()

        val seen = listOf(
            ListView(10, 20, 100), ListView(2, 12, 100), ListView(1, 11, 100), ListView(0, 10, 100),
            ListView(101, 111, 200), ListView(3, 13, 200),
        ).map { watch.seen(it, before = true, after = false) }

        assertEquals(listOf(null, WindowEdge.START, null, null, null, WindowEdge.START), seen)
        // A list opens at its top before it follows its newest item, which asks nothing; one that shows all its items asks.
        assertEquals(null, EdgeWatch().seen(ListView(0, 10, 100), before = true, after = false))
        assertEquals(WindowEdge.START, EdgeWatch().seen(ListView(0, 5, 6), before = true, after = false))
    }

    // The end asks once per approach too, and a list without edges asks nothing.
    @Test
    fun theEdgeAfterAsksOncePerApproachAndAWindowWithoutEdgesAsksNothing() {
        val watch = EdgeWatch()

        val seen = listOf(ListView(80, 97, 100), ListView(81, 98, 100), ListView(80, 97, 200), ListView(180, 197, 200))
            .map { watch.seen(it, before = false, after = true) }

        assertEquals(listOf(WindowEdge.END, null, null, WindowEdge.END), seen)
        assertEquals(null, EdgeWatch().seen(ListView(0, 5, 6), before = false, after = false))
    }
}
```

Create `app/src/test/kotlin/dev/kestrel/app/settings/ModelBriefingTest.kt`:

```kotlin
package dev.kestrel.app.settings

import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.tools.Tools
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "What Kestrel tells the model" on the About page (spec 22.2.1, item 2; plan 8B). */
class ModelBriefingTest {
    @Test
    fun theBriefingHoldsThePromptThatTheSwitchChoosesAndEveryTool() {
        val marked = ModelBriefing.text(marked = true)
        val plain = ModelBriefing.text(marked = false)

        assertTrue(marked.startsWith(SystemPrompt.MARKED))
        assertTrue(plain.startsWith(SystemPrompt.TEXT))
        assertFalse(plain.startsWith(SystemPrompt.MARKED))
        assertTrue(Tools.ALL.all { plain.contains("\n\n${it.name}: ${it.description}\n") })
    }
}
```

- [ ] **Step 2: Rewrite the views' device test**

Replace the whole of `app/src/androidTest/kotlin/dev/kestrel/app/conversation/screen/ConversationViewsTest.kt` with:

```kotlin
package dev.kestrel.app.conversation.screen

import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R
import dev.kestrel.app.agent.PickerModel
import dev.kestrel.app.agent.PickerProfile
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.goal.GoalTexts
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.engine.ConversationView
import dev.kestrel.conversation.model.GoalPhase
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.screen.overlay.CARD_ARMING_MILLIS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** The conversation screen's views with Compose tests on kestrel-api37 (design 10.1 and 15.2 of sub-project 7; plan 8B). */
class ConversationViewsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val zone = ZoneId.of("Europe/Belgrade")
    private val done = mutableListOf<String>()
    private val actions = ConversationActions(
        send = { done += "send" },
        speak = { done += "speak" },
        stop = { done += "stop" },
        continueGoal = { done += "continue" },
        cancel = { done += "cancel" },
        newConversation = { done += "new" },
        settings = { done += "settings" },
        past = { done += "past" },
        setup = { done += "setup" },
        showApp = { done += "show app" },
        choose = { card, choice -> done += "choose ${card.key} $choice" },
        chooseModel = { choice -> done += "model $choice" },
        openPicker = { done += "picker" },
    )
    private val transcriptActions = TranscriptActions(
        toggle = { key -> done += "toggle $key" },
        copy = { text -> done += "copy ${text.length}" },
        openLink = { address -> done += "open $address" },
        nearStart = {},
        nearEnd = {},
        screenshot = { _, _ -> null },
        shown = {},
        nowWall = { 0L },
    )

    private fun text(@StringRes id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    private fun ui(goal: GoalControls = GoalControls.None, stopAndNew: Boolean = false, card: OwnerCard? = null) =
        ScreenUi(null, emptyList(), null, null, goal, stopAndNew, card, ModelChoice.Auto)

    // The card is the transcript's last item, inline (spec 22.2.4).
    private fun inline(card: OwnerCard) = listOf(TranscriptItem.Card("card/${card.key}", card))

    private fun show(
        ui: MutableState<ScreenUi>,
        items: List<TranscriptItem> = emptyList(),
        setupNeeded: Boolean = false,
        visit: MutableState<Int> = mutableStateOf(0),
        total: String? = null,
        choices: List<PickerProfile> = emptyList(),
    ) {
        compose.setContent {
            var words by remember { mutableStateOf("") }
            val focus = remember { FocusRequester() }
            CompositionLocalProvider(LocalScreenVisit provides visit.value) {
                MaterialTheme {
                    ConversationScreen(ui.value, words, { words = it }, setupNeeded, total, choices, focus, actions) { modifier ->
                        TranscriptList(items, zone, transcriptActions, { card -> CardRow(card, onReply = { focus.requestFocus() }, actions = actions) }, modifier)
                    }
                }
            }
        }
    }

    @Test
    fun theTranscriptShowsEachCommandWithItsChannelAndTimeKestrelsWordsTheFooterAndTheEnd() {
        val at = ZonedDateTime.of(2026, 11, 20, 18, 4, 0, 0, zone).toInstant().toEpochMilli()
        val items = listOf(
            TranscriptItem.OwnerWords("1", OwnerLine.COMMAND, "Read my latest SMS", InputChannel.TEXT, at),
            TranscriptItem.KestrelWords("2", "Which one?", asked = true),
            TranscriptItem.OwnerWords("3", OwnerLine.ANSWER, "The newest", InputChannel.VOICE),
            TranscriptItem.Checklist("checklist/1", listOf(ChecklistRow("Open Messages", ItemState.DONE)), done = 1),
            TranscriptItem.Answer("4", "Mila wrote: **Ambar** at 8."),
            TranscriptItem.Footer("footer/1", "GPT-6 Luna · 2 steps · 4.0 s · 0.60 credits"),
            TranscriptItem.Ended("ended", at + 60_000),
        )
        show(mutableStateOf(ui()), items, total = "Total: 0.60 credits · 2 steps")

        compose.onNodeWithText("Read my latest SMS").assertIsDisplayed()
        compose.onNodeWithText("${text(R.string.conversation_typed)} · 18:04").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_kestrel_asked)).assertIsDisplayed()
        compose.onNodeWithText("${text(R.string.conversation_you_answered)} · ${text(R.string.conversation_spoken)}").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_checklist, 1, 1)).assertIsDisplayed()
        // The answer is Markdown: its marks are drawn, not shown.
        compose.onNodeWithText("Mila wrote: Ambar at 8.").assertIsDisplayed()
        compose.onNodeWithText("GPT-6 Luna · 2 steps · 4.0 s · 0.60 credits").assertIsDisplayed()
        compose.onNodeWithText("Total: 0.60 credits · 2 steps").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_ended, "18:05")).assertIsDisplayed()
    }

    // Spec 22.2.1 and 22.2.4: a step row names its number, words, time and cost with its status for TalkBack, a tap expands
    // it, and its block's Copy gives the whole block.
    @Test
    fun aStepRowDescribesItselfExpandsOnATapAndItsBlockHasCopy() {
        val row = TranscriptItem.Row("12/0", "tapped \"Send\" (Button) → another screen.", expanded = true, description = "Step 4, tapped Send, done, collapse", step = 4, status = RowStatus.DONE, seconds = 2.1, cost = "0.30 credits")
        val items = listOf(
            row,
            TranscriptItem.Block("12/0/observation", TranscriptWords.GOT_BACK, "Observation 2\n[1] Button \"Send\""),
            TranscriptItem.Chunk("12/0/observation/0", "Observation 2\n[1] Button \"Send\""),
        )
        show(mutableStateOf(ui()), items)

        compose.onNodeWithTag(itemTag("12/0")).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Step 4, tapped Send, done, collapse")))
        compose.onNodeWithTag(itemTag("12/0")).performClick()
        compose.onNodeWithTag(copyTag("12/0/observation")).performClick()

        assertEquals(listOf("toggle 12/0", "copy ${"Observation 2\n[1] Button \"Send\"".length}"), done)
    }

    // Spec 22.2.4: the owner's scroll to the top asks for one page before the window, and the item that he was reading
    // stays in sight, so that the edge, which keeps its key at the top, asks for no more pages by itself.
    @Test
    fun aScrollToTheTopAsksForOnePageAndKeepsTheItemInSight() {
        fun notes(range: IntRange) = range.map { TranscriptItem.Note("note/$it", "Note $it") }
        val edge = TranscriptItem.Edge(TranscriptItems.EDGE_BEFORE)
        val items = mutableStateOf(listOf(edge) + notes(100..139))
        var asked = 0
        val paging = TranscriptActions(
            toggle = {}, copy = {}, openLink = {},
            nearStart = {
                asked++
                items.value = listOf(edge) + notes(0..139)
            },
            nearEnd = {}, screenshot = { _, _ -> null }, shown = {}, nowWall = { 0L },
        )
        compose.setContent { MaterialTheme { TranscriptList(items.value, zone, paging, {}, Modifier.fillMaxSize()) } }

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToIndex(0)
        compose.waitUntil(5_000) { asked == 1 && compose.onAllNodesWithText("Note 0").fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()

        compose.onNodeWithText("Note 100").assertIsDisplayed()
        assertEquals(1, asked)
    }

    // Spec 22.2.6: the top bar's picker shows the conversation's choice and offers Auto and each profile's models.
    @Test
    fun theModelPickerShowsTheChoiceAndOffersAutoAndEachProfilesModels() {
        val luna = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        val choices = listOf(PickerProfile("profile-1", "Copilot", listOf(PickerModel(luna, "GPT-6 Luna"))))
        show(mutableStateOf(ui()), choices = choices)

        compose.onNodeWithTag(MODEL_PICKER_TAG).assertIsDisplayed().performClick()
        compose.onNodeWithText("Copilot").assertIsDisplayed()
        compose.onNodeWithTag(modelTag(luna)).performClick()

        assertEquals(listOf("picker", "model $luna"), done)
    }

    @Test
    fun aWorkingGoalHasStopAndAHeldOneSaysHowToGoOnWithContinueAndCancel() {
        val ui = mutableStateOf(ui(GoalControls.Working(behindCommand = true), stopAndNew = true))
        show(ui)

        compose.onNodeWithText(GoalTexts.BEHIND_COMMAND).assertIsDisplayed()

        compose.onNodeWithText(text(R.string.conversation_stop_and_new)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_stop)).performClick()
        ui.value = ui(GoalControls.Held(ConversationTexts.LEAVE_KESTREL), stopAndNew = true)
        compose.onNodeWithText(ConversationTexts.LEAVE_KESTREL).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.conversation_stop)).assertCountEquals(0)
        compose.onNodeWithText(text(R.string.conversation_continue)).performClick()
        compose.onNodeWithText(text(R.string.conversation_cancel)).performClick()
        ui.value = ui()
        compose.onNodeWithText(text(R.string.conversation_new)).performClick()

        assertEquals(listOf("stop", "continue", "cancel", "new"), done)
    }

    @Test
    fun theOpenQuestionShowsItsButtonsInlineAndReplyPutsTheKeyboardOnTheField() {
        val card = OwnerCard(4, "Send it to Mila?", listOf(CardChoice.Yes, CardChoice.No, CardChoice.Reply), question = 4, kind = QuestionKind.YES_NO)
        // A tap in the card's first 600 ms may have been aimed at the card before it (design D32 item 21 of sub-project 5),
        // so the test's clock stands still until that tap is done.
        compose.mainClock.autoAdvance = false
        show(mutableStateOf(ui(GoalControls.Working(), stopAndNew = true, card = card)), inline(card))
        compose.mainClock.advanceTimeByFrame()

        compose.onNodeWithText("Send it to Mila?").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.card_no)).performClick()
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(text(R.string.card_yes)).performClick()
        compose.onNodeWithText(text(R.string.card_reply)).performClick()

        compose.onNodeWithTag(FIELD_TAG).assertIsFocused()
        assertEquals(listOf("choose 4 Yes", "choose 4 Reply"), done)
    }

    // Review M4 of Task 8 of plan 7F: the card's buttons arm again on each visit of the screen, so that a tap that the owner
    // aimed at the app that was in front, as the screen comes back, answers nothing.
    @Test
    fun theCardsButtonsArmAgainOnEachVisit() {
        val card = OwnerCard(7, "Send it to Mila?", listOf(CardChoice.Yes, CardChoice.No), question = 7, kind = QuestionKind.YES_NO)
        val visit = mutableStateOf(1)
        compose.mainClock.autoAdvance = false
        show(mutableStateOf(ui(GoalControls.Working(), stopAndNew = true, card = card)), inline(card), visit = visit)
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)
        compose.mainClock.advanceTimeByFrame()

        visit.value = 2
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(text(R.string.card_yes)).performClick()
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(text(R.string.card_no)).performClick()

        assertEquals(listOf("choose 7 No"), done)
    }

    @Test
    fun aHeldGoalsCardHasStopThenContinue() {
        val card = OwnerCard(5, "Continue the goal?", listOf(CardChoice.Stop, CardChoice.Continue), question = 5, kind = QuestionKind.CONTINUE_GOAL)
        val view = ConversationView(goal = GoalPhase.ACTING, asking = QuestionKind.CONTINUE_GOAL)
        show(mutableStateOf(ConversationScreenRules.ui(ScreenState(), view, card)), inline(card))
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)

        // The card carries the goal's buttons (review I1 of Task 7 of plan 7F): one Stop, then one Continue.
        compose.onAllNodesWithText(text(R.string.card_stop)).assertCountEquals(1)
        compose.onAllNodesWithText(text(R.string.card_continue)).assertCountEquals(1)
        val stop = compose.onNodeWithText(text(R.string.card_stop)).assertIsDisplayed().getBoundsInRoot()
        val goOn = compose.onNodeWithText(text(R.string.card_continue)).assertIsDisplayed().getBoundsInRoot()
        assertTrue(stop.right <= goOn.left)
        compose.onNodeWithText(text(R.string.card_continue)).performClick()

        assertEquals(listOf("choose 5 Continue"), done)
    }

    // Design 12.2 and 12.3 of sub-project 7: only the card over the app answers a confirmation; the screen offers to show
    // the app.
    @Test
    fun aConfirmationsCopyOnlyShowsTheApp() {
        val card = OwnerCard(6, "Send it to Mila?", listOf(CardChoice.Confirm, CardChoice.Cancel), question = 6, kind = QuestionKind.CONFIRM)
        show(mutableStateOf(ui(GoalControls.Working(), stopAndNew = true, card = card)), inline(card))
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)

        compose.onNodeWithText("Send it to Mila?").assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.card_confirm)).assertCountEquals(0)
        compose.onNodeWithText(text(R.string.conversation_show_app)).performClick()

        assertEquals(listOf("show app"), done)
    }

    @Test
    fun sendWaitsForWordsAndTheBannerOpensTheChecklist() {
        show(mutableStateOf(ui()), setupNeeded = true)

        compose.onNodeWithText(text(R.string.conversation_empty)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.conversation_send)).assertIsNotEnabled()
        compose.onNodeWithTag(FIELD_TAG).performTextInput("Open Viber")
        compose.onNodeWithText(text(R.string.conversation_send)).assertIsEnabled().performClick()
        compose.onNodeWithText(text(R.string.conversation_speak)).performClick()
        compose.onNodeWithText(text(R.string.conversation_setup)).performClick()
        compose.onNodeWithText(text(R.string.conversation_settings)).performClick()

        assertEquals(listOf("send", "speak", "setup", "settings"), done)
    }

    // Design 9.5 of sub-project 7: the top bar's menu opens "Past conversations".
    @Test
    fun theMenuOpensThePastConversations() {
        show(mutableStateOf(ui()))

        compose.onNodeWithText(text(R.string.conversation_more)).performClick()
        compose.onNodeWithText(text(R.string.past_title)).performClick()

        assertEquals(listOf("past"), done)
    }
}
```

Run: `scripts\gradle.ps1 :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`
Expected: FAIL, the compiler reports `Unresolved reference 'shown'`, `Unresolved reference 'ModelBriefing'`, `Unresolved reference 'TranscriptActions'` and that `ScreenUi` and `ConversationActions` take other parameters.

- [ ] **Step 3: The screen's state, its view model and the transcript's own scope**

In `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationScreenRules.kt`, add the imports `dev.kestrel.agent.port.ModelChoice`, and replace:

```kotlin
/**
 * The conversation screen as it is drawn (design 10.1 of sub-project 7): its transcript's [lines], the goal's controls,
 * whether "New conversation" reads "Stop and start new" ([stopAndNew]), and the open question's or hand-over's [card],
 * which the screen shows above the field while it is in front.
 */
internal data class ScreenUi(val lines: List<TranscriptLine>, val goal: GoalControls, val stopAndNew: Boolean, val card: OwnerCard?)
```

with:

```kotlin
/**
 * The conversation screen as it is drawn (design 10.1 of sub-project 7; plan 8B): the conversation whose transcript it
 * shows ([shown]: the open one, or the one that has just ended) with its [records] and where it was continued and ended,
 * the goal's controls, whether "New conversation" reads "Stop and start new" ([stopAndNew]), the open question's or
 * hand-over's [card], which the transcript shows inline as its last item while the screen is in front, and the
 * conversation's model choice ([model]). toString prints no words.
 */
internal data class ScreenUi(
    val shown: ConversationId?,
    val records: List<CommandRecord>,
    val continuedAtWall: Long?,
    val endedAtWall: Long?,
    val goal: GoalControls,
    val stopAndNew: Boolean,
    val card: OwnerCard?,
    val model: ModelChoice,
) {
    override fun toString(): String =
        "ScreenUi(shown=${shown != null}, records=${records.size}, ended=${endedAtWall != null}, goal=$goal, stopAndNew=$stopAndNew, card=${card?.key}, model=$model)"
}
```

replace:

```kotlin
/**
 * The screen's own state: the transcript that it shows ([records] of conversation [id], or of the one that ended at
 * [endedAtWall]), the owner's act on the screen that waits for its goal to act ([armed]), and the two steps of "Stop and
 * start new" ([newAfterStop], then [clearAtClose]). toString prints no words.
 */
internal data class ScreenState(
    val id: ConversationId? = null,
```

with:

```kotlin
/**
 * The screen's own state: the transcript that it shows ([records] of conversation [shown], the open one [id], or the one
 * that ended at [endedAtWall]), the owner's act on the screen that waits for its goal to act ([armed]), and the two steps
 * of "Stop and start new" ([newAfterStop], then [clearAtClose]). toString prints no words.
 */
internal data class ScreenState(
    val id: ConversationId? = null,
    val shown: ConversationId? = null,
```

replace:

```kotlin
    fun ui(state: ScreenState, view: ConversationView, card: OwnerCard?): ScreenUi = ScreenUi(
        lines = Transcript.of(state.records, state.continuedAtWall, state.endedAtWall),
        goal = if (carriesGoalButtons(card)) GoalControls.None else when (view.goal) {
```

with:

```kotlin
    fun ui(state: ScreenState, view: ConversationView, card: OwnerCard?): ScreenUi = ScreenUi(
        shown = state.shown,
        records = state.records,
        continuedAtWall = state.continuedAtWall,
        endedAtWall = state.endedAtWall,
        goal = if (carriesGoalButtons(card)) GoalControls.None else when (view.goal) {
```

replace:

```kotlin
        stopAndNew = view.goal != null,
        card = card,
    )
```

with:

```kotlin
        stopAndNew = view.goal != null,
        card = card,
        model = view.model,
    )
```

and replace:

```kotlin
            view.id != null -> state.copy(
                id = view.id,
                records = view.records,
```

with:

```kotlin
            view.id != null -> state.copy(
                id = view.id,
                shown = view.id,
                records = view.records,
```

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/OpenTranscript.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.transcript.TranscriptStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * One conversation's transcript as a screen reads it (spec 22.2.4; plan 8B): its window of pages and its cache of details,
 * in a scope of their own under [parent]'s, which [close] ends.
 */
internal class OpenTranscript(val id: ConversationId, store: TranscriptStore, parent: CoroutineScope) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))

    val pager = TranscriptPager(transcriptReads(store, id), scope).also { it.start() }

    val cache = DetailsCache({ seq -> store.details(id, seq) }, scope)

    fun close() = scope.cancel()

    override fun toString(): String = "OpenTranscript($pager, $cache)"
}
```

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/SensitiveClip.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/**
 * Copy on the transcript (spec 22.2.4; plan 8B): the owner's own tap puts a block on the clipboard, marked sensitive
 * (`ClipDescription.EXTRA_IS_SENSITIVE`, B78), so that the keyboard's clipboard preview hides it. Nothing else of Kestrel
 * writes the transcript to the clipboard.
 */
internal object SensitiveClip {
    const val LABEL = "Kestrel transcript"

    fun copy(context: Context, text: String) {
        val clip = ClipData.newPlainText(LABEL, text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }
}
```

In `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ScreenGuard.kt`, add the imports `android.view.Window` and `android.view.WindowManager`, and replace:

```kotlin
internal object ScreenGuard {
    fun guard(root: View) {
        root.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) root.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
    }
}
```

with:

```kotlin
internal object ScreenGuard {
    fun guard(root: View) {
        root.filterTouchesWhenObscured = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) root.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
    }

    /**
     * Spec 22.2.4 and D35: the conversation screen's [window] shows screen text and the owner's words, so Android keeps it
     * out of screenshots, screen recordings, casting and the picture in the recent apps (`FLAG_SECURE`, B79). Its dialogs
     * and menus inherit the flag (Compose's `SecureFlagPolicy.Inherit`).
     */
    fun secure(window: Window) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
```

In `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationActivity.kt`, replace:

```kotlin
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        ScreenGuard.guard(window.decorView)
```

with:

```kotlin
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        ScreenGuard.secure(window)
        ScreenGuard.guard(window.decorView)
```

In `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationScreenViewModel.kt`, add the imports `dev.kestrel.agent.port.ModelChoice`, `dev.kestrel.app.agent.PickerProfile`, `dev.kestrel.providers.chat.Part`, `kotlinx.coroutines.flow.distinctUntilChanged` and `kotlinx.coroutines.flow.map`, and replace:

```kotlin
    init {
        feed.start(viewModelScope)
    }
```

with:

```kotlin
    private val shownTranscript = MutableStateFlow<OpenTranscript?>(null)

    /**
     * The transcript of the conversation that the screen shows (plan 8B), kept across configuration changes with its pages
     * and its cache; a new conversation's closes the one before.
     */
    val transcript: StateFlow<OpenTranscript?> = shownTranscript.asStateFlow()

    private val picker = MutableStateFlow<List<PickerProfile>>(emptyList())

    /** The models that the picker offers, read again each time it opens (spec 22.2.6). */
    val pickerChoices: StateFlow<List<PickerProfile>> = picker.asStateFlow()

    /** The wall clock of the conversation's times, which the transcript's seconds count on. */
    val nowWall: () -> Long = AndroidConversationClock::wallMillis

    init {
        feed.start(viewModelScope)
        viewModelScope.launch {
            model.state.map { it.shown }.distinctUntilChanged().collect { id ->
                shownTranscript.value?.close()
                shownTranscript.value = id?.let(::openTranscript)
            }
        }
    }

    /** Conversation [id]'s transcript in a scope of its own, which its caller closes: a past conversation's page opens one. */
    fun openTranscript(id: ConversationId): OpenTranscript = OpenTranscript(id, graph.conversationTranscript, viewModelScope)

    /** Reads the models that the picker offers now. */
    fun loadPicker() {
        viewModelScope.launch { picker.value = graph.appModels.choices() }
    }

    /** The picker's choice (spec 22.2.6): it counts from the conversation's next round. */
    fun chooseModel(choice: ModelChoice) = graph.conversations.chooseModel(choice)

    /** The screenshot that call [call] of run [run] sent, while the run lives (spec 22.2.1). */
    fun screenshot(run: String, call: String): Part.Image? = graph.conversations.screenshot(run, call)
```

and replace:

```kotlin
    override fun onCleared() {
        inFront(false)
    }
```

with:

```kotlin
    override fun onCleared() {
        inFront(false)
        shownTranscript.value?.close()
    }
```

- [ ] **Step 4: The screen's composables**

In `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationViews.kt`, remove the import `java.time.ZoneId`, add the imports `dev.kestrel.agent.port.ModelChoice` and `dev.kestrel.app.agent.PickerProfile`, and replace:

```kotlin
    val showApp: () -> Unit,
    val choose: (OwnerCard, CardChoice) -> Unit,
)
```

with:

```kotlin
    val showApp: () -> Unit,
    val choose: (OwnerCard, CardChoice) -> Unit,
    val chooseModel: (ModelChoice) -> Unit,
    val openPicker: () -> Unit,
)
```

and replace:

```kotlin
/**
 * The conversation screen (design 10.1 of sub-project 7), drawn from [ui]: the top bar with "New conversation" (or "Stop
 * and start new") and Settings, the banner while the setup checklist is not done, the transcript, the goal's Stop or its
 * hold's way to go on with Continue and Cancel, the open question's or hand-over's card, and the field with Send and Speak.
 * It holds no state of its own but the field's words, which [field] and [onField] carry, and [focus], which "Reply…" asks
 * for. Every button is a Material button with its own label, so that Voice Access and TalkBack can name it.
 */
@Composable
internal fun ConversationScreen(
    ui: ScreenUi,
    field: String,
    onField: (String) -> Unit,
    setupNeeded: Boolean,
    zone: ZoneId,
    focus: FocusRequester,
    actions: ConversationActions,
) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.conversation_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = actions.newConversation) {
                Text(stringResource(if (ui.stopAndNew) R.string.conversation_stop_and_new else R.string.conversation_new))
            }
            TextButton(onClick = actions.settings) { Text(stringResource(R.string.conversation_settings)) }
            MoreMenu(actions)
        }
        if (setupNeeded) {
            Card(onClick = actions.setup, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(stringResource(R.string.conversation_setup), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        TranscriptList(ui.lines, zone, Modifier.weight(1f).fillMaxWidth())
        GoalRow(ui.goal, actions)
        ui.card?.let { card -> CardRow(card, onReply = { focus.requestFocus() }, actions = actions) }
        Row(
```

with:

```kotlin
/**
 * The conversation screen (design 10.1 of sub-project 7; spec 22.2), drawn from [ui]: the top bar with "New conversation"
 * (or "Stop and start new"), Settings and the menu; the model picker with the conversation's choice and its [total]; the
 * banner while the setup checklist is not done; the [transcript], whose last item is the open question's or hand-over's
 * card; the goal's Stop or its hold's way to go on with Continue and Cancel; and the field with Send and Speak. It holds no
 * state of its own but the field's words, which [field] and [onField] carry, and [focus], which "Reply…" asks for. Every
 * button is a Material button with its own label, so that Voice Access and TalkBack can name it.
 */
@Composable
internal fun ConversationScreen(
    ui: ScreenUi,
    field: String,
    onField: (String) -> Unit,
    setupNeeded: Boolean,
    total: String?,
    choices: List<PickerProfile>,
    focus: FocusRequester,
    actions: ConversationActions,
    transcript: @Composable (Modifier) -> Unit,
) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.conversation_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = actions.newConversation) {
                Text(stringResource(if (ui.stopAndNew) R.string.conversation_stop_and_new else R.string.conversation_new))
            }
            TextButton(onClick = actions.settings) { Text(stringResource(R.string.conversation_settings)) }
            MoreMenu(actions)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ModelPicker(ui.model, choices, actions.openPicker, actions.chooseModel)
            total?.let { Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium) }
        }
        if (setupNeeded) {
            Card(onClick = actions.setup, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(stringResource(R.string.conversation_setup), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        transcript(Modifier.weight(1f).fillMaxWidth())
        GoalRow(ui.goal, actions)
        Row(
```

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ModelPicker.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R
import dev.kestrel.app.agent.PickerProfile

/** The model picker's button, by which the device tests find it. */
internal const val MODEL_PICKER_TAG = "model-picker"

/** A choice's row in the picker's menu, by which the device tests find it. */
internal fun modelTag(choice: ModelChoice): String = when (choice) {
    ModelChoice.Auto -> "model-auto"
    is ModelChoice.Pinned -> "model-${choice.profileId}-${choice.modelId}"
}

/**
 * The model picker in the conversation screen's top bar (spec 22.2.6; plan 8B): the conversation's choice, and a menu with
 * Auto and each profile's models that take tool calls under the profile's name ([choices]). Opening it reads the models
 * again ([onOpen]); a choice counts from the conversation's next round ([onChoose]). The menu is a window of its own,
 * guarded as the screen's are, and it inherits the screen's `FLAG_SECURE`.
 */
@Composable
internal fun ModelPicker(current: ModelChoice, choices: List<PickerProfile>, onOpen: () -> Unit, onChoose: (ModelChoice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = when (current) {
        ModelChoice.Auto -> stringResource(R.string.model_auto)
        is ModelChoice.Pinned -> choices.flatMap { it.models }.firstOrNull { it.choice == current }?.name ?: current.modelId
    }
    val chosen: (ModelChoice) -> Unit = {
        open = false
        onChoose(it)
    }
    Box {
        TextButton(
            onClick = {
                onOpen()
                open = true
            },
            modifier = Modifier.testTag(MODEL_PICKER_TAG),
        ) { Text(stringResource(R.string.model_picker, name)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            GuardWindow()
            Choice(stringResource(R.string.model_auto), stringResource(R.string.model_auto_detail), ModelChoice.Auto, current, chosen)
            for (profile in choices) {
                Text(profile.name, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                for (model in profile.models) Choice(model.name, null, model.choice, current, chosen)
            }
        }
    }
}

@Composable
private fun Choice(label: String, detail: String?, choice: ModelChoice, current: ModelChoice, onChoose: (ModelChoice) -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(label)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        onClick = { onChoose(choice) },
        modifier = Modifier.testTag(modelTag(choice)).semantics { selected = choice == current },
        trailingIcon = { if (choice == current) Text("✓") },
    )
}
```

Replace the whole of `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptViews.kt` with:

```kotlin
package dev.kestrel.app.conversation.screen

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.goal.ItemState
import dev.kestrel.app.R
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.app.conversation.markdown.MarkdownView
import dev.kestrel.conversation.ConversationTexts
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.InputChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The transcript's list, by which the device tests find and scroll it. */
internal const val TRANSCRIPT_TAG = "transcript"

/** An item's tag, by its key, by which the device tests find it. */
internal fun itemTag(key: String): String = "item-$key"

/** A block's Copy, by the block's key. */
internal fun copyTag(key: String): String = "copy-$key"

/**
 * What the transcript's items do (plan 8B): expand or collapse a row by its key, copy a block's text, open a link that the
 * owner confirmed, load the page before or after the window, read a live screenshot's bytes, say which items are on the
 * screen ([shown], whose rows' details the cache keeps), and read the wall clock from which a waiting row counts.
 */
internal class TranscriptActions(
    val toggle: (String) -> Unit,
    val copy: (String) -> Unit,
    val openLink: (String) -> Unit,
    val nearStart: () -> Unit,
    val nearEnd: () -> Unit,
    val screenshot: (run: String, call: String) -> ByteArray?,
    val shown: (List<String>) -> Unit,
    val nowWall: () -> Long,
)

/**
 * What a transcript does outside its list (plan 8B): copy a block marked sensitive ([SensitiveClip]), open a web address
 * that the owner confirmed, and read a live screenshot's bytes from the conversation.
 */
internal class TranscriptHost(
    val copy: (String) -> Unit,
    val openLink: (String) -> Unit,
    val screenshot: (run: String, call: String) -> ByteArray?,
)

/**
 * One conversation's transcript (spec 22.2.4; plan 8B): the items of [open]'s window of pages and cache of details, with
 * the conversation's [records], where it was continued and ended, and the open question's [card]. A question that waits
 * is always in sight while the screen is in front: it is the list's last item while the window holds the conversation's
 * end, and below the list otherwise, also while the first page loads. [live] for the open conversation, whose runs may
 * still work.
 */
@Composable
internal fun TranscriptPane(
    open: OpenTranscript?,
    records: List<CommandRecord>,
    continuedAtWall: Long?,
    endedAtWall: Long?,
    card: OwnerCard?,
    live: Boolean,
    zone: ZoneId,
    nowWall: () -> Long,
    host: TranscriptHost,
    cardRow: @Composable (OwnerCard) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        val listed = Modifier.weight(1f).fillMaxWidth()
        val inline = if (open == null) {
            val items = listOfNotNull(card?.let { TranscriptItem.Card("card/${it.key}", it) })
            TranscriptList(items, zone, TranscriptActions({}, host.copy, host.openLink, {}, {}, host.screenshot, {}, nowWall), cardRow, listed)
            true
        } else {
            OpenTranscriptList(open, records, continuedAtWall, endedAtWall, card, live, zone, nowWall, host, cardRow, listed)
        }
        if (!inline) card?.let { cardRow(it) }
    }
}

/**
 * The list of [open]'s items, which are built off the main thread, where an expanded block of 256 KB is cut into chunks;
 * the expanded keys are kept with `rememberSaveable`, at most [ExpandedKeys.MAX]. It tells the cache which rows are on the
 * screen, and returns whether the open card is among its items.
 */
@Composable
private fun OpenTranscriptList(
    open: OpenTranscript,
    records: List<CommandRecord>,
    continuedAtWall: Long?,
    endedAtWall: Long?,
    card: OwnerCard?,
    live: Boolean,
    zone: ZoneId,
    nowWall: () -> Long,
    host: TranscriptHost,
    cardRow: @Composable (OwnerCard) -> Unit,
    modifier: Modifier,
): Boolean {
    val window by open.pager.window.collectAsState()
    val details by open.cache.details.collectAsState()
    var expanded by rememberSaveable(open.id.value, stateSaver = ExpandedKeys.Saver) { mutableStateOf(ExpandedKeys()) }
    val built by produceState<TranscriptPage?>(null, window, details, expanded, records, continuedAtWall, endedAtWall, card, live, zone) {
        val source = TranscriptSource(
            window.events, window.atStart, window.atEnd, window.runs, records, window.firstEventCommand, continuedAtWall, endedAtWall,
            expanded.keys.toSet(), details, card, live, zone, { run, call -> host.screenshot(run, call) != null },
        )
        value = withContext(Dispatchers.Default) { TranscriptItems.of(source) }
    }
    val page = built
    if (!window.loaded || page == null) {
        Box(modifier, contentAlignment = Alignment.Center) { Text(TranscriptWords.LOADING, style = MaterialTheme.typography.bodyMedium) }
        return false
    }
    val actions = TranscriptActions(
        toggle = { key -> expanded = expanded.toggled(key) },
        copy = host.copy,
        openLink = host.openLink,
        nearStart = open.pager::nearStart,
        nearEnd = open.pager::nearEnd,
        screenshot = host.screenshot,
        shown = { keys -> open.cache.show(page.seqs(keys)) },
        nowWall = nowWall,
    )
    TranscriptList(page.items, zone, actions, cardRow, modifier)
    return page.cardShown
}

/**
 * The transcript's items in one lazy list (spec 22.2.4; plan 8B), each by its stable key, so that an item keeps its place
 * and its state while new items arrive and pages come and go. The list follows the newest item while the owner is at its
 * end. The owner's scroll near an edge of the window asks for one page there ([EdgeWatch]), and a page that comes before
 * the window keeps the item that he was reading in sight. A link asks "Open <address> in your browser?" first, and only
 * the owner's "Open" opens it (spec 22.2.5). Without items it says what the screen is for.
 */
@Composable
internal fun TranscriptList(items: List<TranscriptItem>, zone: ZoneId, actions: TranscriptActions, cardRow: @Composable (OwnerCard) -> Unit, modifier: Modifier = Modifier) {
    val list = rememberLazyListState()
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    val current by rememberUpdatedState(items)
    val acts by rememberUpdatedState(actions)
    // Read in the layout before these items: whether the owner was at the list's end when they came.
    val atEnd by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.let { it.index >= list.layoutInfo.totalItemsCount - 1 } ?: true } }
    val following = atEnd
    val last = items.lastOrNull()?.key
    LaunchedEffect(last) { if (following && items.isNotEmpty()) list.scrollToItem(items.lastIndex) }
    // The rows on the screen, whose details the cache keeps (spec 22.2.4).
    LaunchedEffect(items) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.map { it.key as String } }.distinctUntilChanged().collect { acts.shown(it) }
    }
    val edges = remember { EdgeWatch() }
    var anchor by remember { mutableStateOf<ListAnchor?>(null) }
    LaunchedEffect(list) {
        snapshotFlow { ListView(list.firstVisibleItemIndex, list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1, list.layoutInfo.totalItemsCount) }
            .distinctUntilChanged()
            .collect { view ->
                val shown = current
                when (edges.seen(view, shown.firstOrNull()?.key == TranscriptItems.EDGE_BEFORE, shown.lastOrNull()?.key == TranscriptItems.EDGE_AFTER)) {
                    WindowEdge.START -> {
                        anchor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key != TranscriptItems.EDGE_BEFORE }
                            ?.let { ListAnchor(it.key as String, it.index, maxOf(0, -it.offset)) }
                        acts.nearStart()
                    }
                    WindowEdge.END -> acts.nearEnd()
                    null -> Unit
                }
            }
    }
    // A page came before the item that the owner was reading: that item stays where he saw it, so that the edge, which
    // keeps its key at the top, does not ask for the page before at once.
    LaunchedEffect(items) {
        val held = anchor ?: return@LaunchedEffect
        val index = items.indexOfFirst { it.key == held.key }
        if (index == held.index) return@LaunchedEffect
        anchor = null
        if (index > held.index) list.requestScrollToItem(index, held.offset)
    }
    if (items.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.conversation_empty), style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        LazyColumn(modifier.testTag(TRANSCRIPT_TAG), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items.size, key = { items[it].key }, contentType = { items[it]::class.simpleName }) { index ->
                Item(items[index], zone, actions, cardRow) { address -> asking = address }
            }
        }
    }
    asking?.let { address ->
        LinkQuestion(
            address,
            onOpen = {
                asking = null
                actions.openLink(address)
            },
            onCancel = { asking = null },
        )
    }
}

/** "18:04": a command's time and a conversation's end. */
internal fun timeOf(wall: Long, zone: ZoneId): String = TIME.format(Instant.ofEpochMilli(wall).atZone(zone))

private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

private const val TICK_MILLIS = 1_000L

// The item that the owner was reading when the list asked for the page before: its key, its index then, and how far it
// was scrolled past the list's top.
private class ListAnchor(val key: String, val index: Int, val offset: Int)

@Composable
private fun Item(item: TranscriptItem, zone: ZoneId, actions: TranscriptActions, cardRow: @Composable (OwnerCard) -> Unit, onLink: (String) -> Unit) {
    val tagged = Modifier.fillMaxWidth().testTag(itemTag(item.key))
    val inside = tagged.padding(start = 16.dp)
    when (item) {
        is TranscriptItem.Edge -> Text(
            if (item.key == TranscriptItems.EDGE_BEFORE) TranscriptWords.EARLIER else TranscriptWords.LATER,
            tagged,
            style = MaterialTheme.typography.labelMedium,
        )
        is TranscriptItem.Continued ->
            Text(stringResource(R.string.conversation_continued, ConversationTexts.date(item.atWall, zone)), tagged, style = MaterialTheme.typography.labelLarge)
        is TranscriptItem.Ended -> Text(stringResource(R.string.conversation_ended, timeOf(item.atWall, zone)), tagged, style = MaterialTheme.typography.labelLarge)
        is TranscriptItem.OwnerWords -> OwnerWords(item, zone, tagged)
        is TranscriptItem.KestrelWords -> Column(tagged) {
            if (item.asked) {
                Text(stringResource(R.string.conversation_kestrel_asked), style = MaterialTheme.typography.labelMedium)
                Text(item.text, style = MaterialTheme.typography.bodyLarge)
            } else {
                Markdown(item.text, onLink)
            }
        }
        is TranscriptItem.Answer -> Markdown(item.text, onLink, tagged)
        is TranscriptItem.Note -> Text(item.text, tagged, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.LeftOut -> Text(stringResource(R.string.conversation_left_out, item.lines, item.data), tagged, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.Checklist -> Card(tagged) {
            Column(Modifier.padding(12.dp)) {
                Text(stringResource(R.string.conversation_checklist, item.done, item.rows.size), style = MaterialTheme.typography.titleSmall)
                for (row in item.rows) Text("${stringResource(stateLabel(row.state))} · ${row.text}", style = MaterialTheme.typography.bodyMedium)
            }
        }
        is TranscriptItem.RunHeading -> Text(item.text, tagged.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
        is TranscriptItem.Notice -> Text(item.text, tagged, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.Row -> RowView(item, actions, tagged)
        is TranscriptItem.Decision -> Text(item.text, tagged, style = MaterialTheme.typography.labelMedium)
        is TranscriptItem.Block -> BlockTitle(item, actions.copy, inside)
        is TranscriptItem.Chunk -> Text(item.text, inside, fontFamily = if (item.mono) FontFamily.Monospace else null, style = MaterialTheme.typography.bodySmall)
        is TranscriptItem.ModelText -> Markdown(item.text, onLink, inside)
        is TranscriptItem.Detail -> Text(item.text, inside, style = MaterialTheme.typography.labelSmall)
        is TranscriptItem.Screenshot -> ScreenshotView(item, actions.screenshot, inside)
        is TranscriptItem.Footer -> Text(item.text, tagged, style = MaterialTheme.typography.labelSmall)
        is TranscriptItem.Card -> Box(tagged) { cardRow(item.card) }
    }
}

// The model's words as Markdown, parsed once per text.
@Composable
private fun Markdown(text: String, onLink: (String) -> Unit, modifier: Modifier = Modifier) {
    val blocks = remember(text) { MarkdownBlocks.parse(text) }
    MarkdownView(blocks, onLink, modifier)
}

// The owner's words on the right, with what they were, whether he typed or spoke them, and a command's time.
@Composable
private fun OwnerWords(line: TranscriptItem.OwnerWords, zone: ZoneId, modifier: Modifier) {
    val kind = when (line.kind) {
        OwnerLine.COMMAND -> null
        OwnerLine.ANSWER -> R.string.conversation_you_answered
        OwnerLine.STEERING -> R.string.conversation_you_added
        OwnerLine.TOO_LATE -> R.string.conversation_you_added_too_late
        OwnerLine.CONTINUE -> R.string.conversation_you_continued
    }
    val channel = line.channel?.let { if (it == InputChannel.TEXT) R.string.conversation_typed else R.string.conversation_spoken }
    val label = listOfNotNull(kind?.let { stringResource(it) }, channel?.let { stringResource(it) }, line.atWall?.let { timeOf(it, zone) }).joinToString(" · ")
    Column(modifier, horizontalAlignment = Alignment.End) {
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelMedium)
        Card { Text(line.text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyLarge) }
    }
}

// A row: its status mark, its words with its number, time and cost, and whether it is open; a tap expands or collapses it,
// and TalkBack and Voice Access read its description (spec 22.2.4). A row that waits for its model counts its seconds
// here, from when its request was sent, so that only this row changes each second.
@Composable
private fun RowView(row: TranscriptItem.Row, actions: TranscriptActions, modifier: Modifier) {
    val text = row.waitingSince?.let { since -> waitingWords(row, since, actions.nowWall) } ?: words(row)
    Row(
        modifier
            .padding(start = if (row.nested) 16.dp else 0.dp)
            .clickable { actions.toggle(row.key) }
            .semantics(mergeDescendants = true) { contentDescription = row.description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(mark(row.status), Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(if (row.expanded) "▾" else "▸", style = MaterialTheme.typography.bodyMedium)
    }
}

// "Waiting for the model · 4 s", counted on from [since] each second.
@Composable
private fun waitingWords(row: TranscriptItem.Row, since: Long, nowWall: () -> Long): String {
    val now by produceState(nowWall(), since) {
        while (true) {
            delay(TICK_MILLIS)
            value = nowWall()
        }
    }
    return words(row.copy(text = TranscriptWords.waiting((now - since).coerceAtLeast(0) / 1_000)))
}

// `4 · tapped "Send" (Button) → another screen · 2.1 s · 0.30 credits` (spec 22.2.1).
private fun words(row: TranscriptItem.Row): String = listOfNotNull(
    row.step?.toString(),
    row.text,
    row.seconds?.let { String.format(Locale.ROOT, "%.1f s", it) },
    row.cost,
).joinToString(" · ")

private fun mark(status: RowStatus?): String = when (status) {
    RowStatus.DONE -> "✓"
    RowStatus.FAILED -> "✗"
    RowStatus.REFUSED -> "⛔"
    RowStatus.NOT_RUN -> "–"
    RowStatus.INVALID -> "!"
    RowStatus.CANCELLED -> "⊘"
    RowStatus.RUNNING, RowStatus.WAITING -> "…"
    null -> "•"
}

// A block's title, with Copy, which the owner taps himself (spec 22.2.4).
@Composable
private fun BlockTitle(block: TranscriptItem.Block, onCopy: (String) -> Unit, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(block.title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        block.copy?.let { text ->
            TextButton(onClick = { onCopy(text) }, modifier = Modifier.testTag(copyTag(block.key))) { Text(stringResource(R.string.transcript_copy)) }
        }
    }
}

// The screenshot that went to the model, from the same bytes, decoded off the main thread; nothing once the run is gone.
@Composable
private fun ScreenshotView(item: TranscriptItem.Screenshot, read: (String, String) -> ByteArray?, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, item.key) {
        value = withContext(Dispatchers.Default) { read(item.run, item.call)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    }
    image?.let { Image(it, stringResource(R.string.transcript_screenshot), modifier) }
}

// Spec 22.2.5: a link that came from a model could hide another address, so its tap asks first; the dialog is a window of
// its own, guarded as the screen's are.
@Composable
private fun LinkQuestion(address: String, onOpen: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        text = {
            GuardWindow()
            Text(stringResource(R.string.transcript_open_link, address))
        },
        confirmButton = { TextButton(onClick = onOpen) { Text(stringResource(R.string.transcript_open)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.conversation_cancel)) } },
    )
}

private fun stateLabel(state: ItemState): Int = when (state) {
    ItemState.TODO -> R.string.conversation_item_todo
    ItemState.DOING -> R.string.conversation_item_doing
    ItemState.DONE -> R.string.conversation_item_done
    ItemState.SKIPPED -> R.string.conversation_item_skipped
    ItemState.FAILED -> R.string.conversation_item_failed
}
```

Create `app/src/main/kotlin/dev/kestrel/app/conversation/screen/EdgeWatch.kt`:

```kotlin
package dev.kestrel.app.conversation.screen

/** An edge of the transcript's window, where the pager loads the next page (spec 22.2.4). */
internal enum class WindowEdge { START, END }

/** What the list shows: its first and last visible items' indexes, of [count] items. */
internal data class ListView(val first: Int, val last: Int, val count: Int)

/**
 * When the owner's scroll asks for a page (spec 22.2.4; plan 8B): once per approach to an edge of the window, within
 * [NEAR] items of it, and again only after the list has left that edge's reach, as a page that came before the window
 * does when the item that the owner was reading stays in sight. So reaching the top loads one page, never every page
 * before it in a cascade. The edge before is armed only once the list has been away from it, because a list opens at its
 * top before it follows its newest item; a list that shows all its items at once asks at once. Not thread-safe: the
 * list's one coroutine calls [seen].
 */
internal class EdgeWatch {
    private var startArmed = false
    private var endArmed = true

    /** The edge whose page to load for [view], or null; [before] and [after] say whether the window has an edge there. */
    fun seen(view: ListView, before: Boolean, after: Boolean): WindowEdge? {
        val nearStart = view.first <= NEAR
        val nearEnd = view.last >= view.count - 1 - NEAR
        val whole = view.count > 0 && view.first == 0 && view.last == view.count - 1
        if (!nearStart || whole) startArmed = true
        if (!nearEnd) endArmed = true
        return when {
            before && nearStart && startArmed -> WindowEdge.START.also { startArmed = false }
            after && nearEnd && endArmed -> WindowEdge.END.also { endArmed = false }
            else -> null
        }
    }

    override fun toString(): String = "EdgeWatch(startArmed=$startArmed, endArmed=$endArmed)"

    companion object {
        /** How near an edge, in items, the list asks for its page. */
        const val NEAR = 3
    }
}
```

Replace the whole of `app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationApp.kt` with:

```kotlin
package dev.kestrel.app.conversation.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import dev.kestrel.conversation.model.InputIntent
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * The conversation screen's host (design 10.1 of sub-project 7; plan 8B): it draws [ConversationScreen] from [screen]'s
 * model, the conversation's view, the open card and the shown conversation's transcript, and holds only the field's words;
 * it gives what it draws the screen's visit ([LocalScreenVisit]). [replyTo] is the question that "Reply…" opened the
 * screen for: the keyboard goes up on the field while that question is open.
 */
@Composable
internal fun ConversationApp(
    screen: ConversationScreenViewModel,
    setupNeeded: Boolean,
    replyTo: Int?,
    onSettings: () -> Unit,
    onSetup: () -> Unit,
    onShowApp: () -> Unit,
) {
    val state by screen.model.state.collectAsState()
    val view by screen.view.collectAsState()
    val card by screen.card.collectAsState()
    val pages by screen.pastPages.collectAsState()
    val visit by screen.visits.collectAsState()
    val open by screen.transcript.collectAsState()
    val choices by screen.pickerChoices.collectAsState()
    val runs by remember(open) { open?.pager?.window?.map { it.runs } ?: flowOf(emptyList()) }.collectAsState(emptyList())
    var field by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val context = LocalContext.current
    val host = remember(context, screen) {
        TranscriptHost(
            copy = { text -> SensitiveClip.copy(context, text) },
            openLink = { address -> openInBrowser(context, address) },
            screenshot = { run, call -> screen.screenshot(run, call)?.bytes },
        )
    }

    LaunchedEffect(field.isNotBlank()) { screen.field(field.isNotBlank()) }
    // "Reply…" brings the conversation back from the past conversations, and then puts the keyboard on its field.
    LaunchedEffect(replyTo, card) {
        if (replyTo != null && card?.question == replyTo) screen.closePast()
    }
    var replyField by remember { mutableStateOf(false) }
    LaunchedEffect(replyTo, card, pages, replyField) {
        if (pages == null && (replyField || (replyTo != null && card?.question == replyTo))) {
            focus.requestFocus()
            replyField = false
        }
    }

    val actions = ConversationActions(
        send = { if (screen.send(field)) field = "" },
        speak = screen::listen,
        stop = { screen.input(InputIntent.Stop) },
        continueGoal = { screen.input(InputIntent.Continue) },
        cancel = { screen.input(InputIntent.Stop) },
        newConversation = screen::newConversation,
        settings = onSettings,
        past = screen::openPast,
        setup = onSetup,
        showApp = onShowApp,
        choose = screen::choose,
        chooseModel = screen::chooseModel,
        openPicker = screen::loadPicker,
    )
    // The card's buttons arm again on each of the screen's visits in front (review of Task 7), on the conversation and on
    // the past conversations' pages alike.
    CompositionLocalProvider(LocalScreenVisit provides visit) {
        val shown = pages
        if (shown != null) {
            val past = PastActions(
                query = { text -> screen.past { it.copy(query = text) } },
                open = { id -> screen.past { PastPagesRules.opened(it, id) } },
                back = { screen.past(PastPagesRules::back) },
                askDelete = { id -> screen.past { PastPagesRules.askedDelete(it, id) } },
                dismissDelete = { screen.past { it.copy(deleting = null) } },
                confirmDelete = screen::confirmDelete,
                continueConversation = screen::continuePast,
            )
            // "Reply…" on the card closes the pages and then puts the keyboard on the conversation's field.
            PastPages(shown, screen.pastConversations, screen::openTranscript, host, screen.zone, screen.nowWall, past) {
                card?.let { asking ->
                    CardRow(asking, onReply = {
                        screen.closePast()
                        replyField = true
                    }, actions = actions)
                }
            }
        } else {
            val ui = ConversationScreenRules.ui(state, view, card)
            val total = remember(runs) { TranscriptItems.total(runs) }
            ConversationScreen(ui, field, { field = it }, setupNeeded, total, choices, focus, actions) { modifier ->
                TranscriptPane(
                    open = open?.takeIf { it.id == ui.shown },
                    records = ui.records,
                    continuedAtWall = ui.continuedAtWall,
                    endedAtWall = ui.endedAtWall,
                    card = ui.card,
                    live = ui.shown != null && ui.shown == view.id,
                    zone = screen.zone,
                    nowWall = screen.nowWall,
                    host = host,
                    cardRow = { asking -> CardRow(asking, onReply = { focus.requestFocus() }, actions = actions) },
                    modifier = modifier,
                )
            }
        }
    }
}

// Spec 22.2.5: the owner confirmed this web address (only http and https reach here, MarkdownBlocks.isWeb), and only a
// browser opens it, as the question said: the selector picks among the browsers, so a verified App Link of another app
// does not take it. Without a browser, the tap does nothing.
private fun openInBrowser(context: Context, address: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address))
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .apply { selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER) }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        return
    }
}
```

- [ ] **Step 5: The past conversations' transcript, the window's flag, and the old lines' end**

In `app/src/main/kotlin/dev/kestrel/app/conversation/screen/PastConversations.kt`, add the import `dev.kestrel.conversation.model.CommandRecord`, and replace:

```kotlin
/** A past conversation's transcript, read-only (design 9.5 of sub-project 7), with the date on which it began. */
internal data class PastTranscript(val id: ConversationId, val date: String, val lines: List<TranscriptLine>) {
    override fun toString(): String = "PastTranscript(lines=${lines.size})"
}
```

with:

```kotlin
/**
 * A past conversation, read-only (design 9.5 of sub-project 7; plan 8B): the date on which it began, its [records], where
 * it was continued and where it ended; its page draws its transcript from its events. toString prints no words.
 */
internal data class PastTranscript(
    val id: ConversationId,
    val date: String,
    val records: List<CommandRecord>,
    val continuedAtWall: Long?,
    val endedAtWall: Long,
) {
    override fun toString(): String = "PastTranscript(records=${records.size})"
}
```

and replace:

```kotlin
                    Transcript.of(snapshot.records, snapshot.continuedAtWall, endedAtWall = snapshot.lastWall),
```

with:

```kotlin
                    snapshot.records,
                    snapshot.continuedAtWall,
                    endedAtWall = snapshot.lastWall,
```

In `app/src/main/kotlin/dev/kestrel/app/conversation/screen/PastViews.kt`, add the import `androidx.compose.runtime.DisposableEffect`, and replace:

```kotlin
 * list, and from the list back to the conversation. [openCard] draws the open question's card under each page's title, as
 * the conversation does, because the card desk gives the card to the screen while it is in front (review N6).
 */
@Composable
internal fun PastPages(state: PastPagesState, past: PastConversations, zone: ZoneId, actions: PastActions, openCard: @Composable () -> Unit) {
```

with:

```kotlin
 * list, and from the list back to the conversation. [openCard] draws the open question's card under each page's title, as
 * the conversation does, because the card desk gives the card to the screen while it is in front (review N6). A
 * transcript's page draws its events as the conversation screen does (plan 8B), in a transcript that [openTranscript]
 * opens and the page closes when it goes.
 */
@Composable
internal fun PastPages(
    state: PastPagesState,
    past: PastConversations,
    openTranscript: (ConversationId) -> OpenTranscript,
    host: TranscriptHost,
    zone: ZoneId,
    nowWall: () -> Long,
    actions: PastActions,
    openCard: @Composable () -> Unit,
) {
```

replace:

```kotlin
        PastTranscriptPage(
            past, shown, zone, notice, openCard,
```

with:

```kotlin
        PastTranscriptPage(
            past, shown, openTranscript, host, zone, nowWall, notice, openCard,
```

replace:

```kotlin
private fun PastTranscriptPage(
    past: PastConversations,
    id: ConversationId,
    zone: ZoneId,
```

with:

```kotlin
private fun PastTranscriptPage(
    past: PastConversations,
    id: ConversationId,
    openTranscript: (ConversationId) -> OpenTranscript,
    host: TranscriptHost,
    zone: ZoneId,
    nowWall: () -> Long,
```

replace:

```kotlin
    LaunchedEffect(id) { transcript = Loaded.Done(past.transcript(id)) }
```

with:

```kotlin
    LaunchedEffect(id) { transcript = Loaded.Done(past.transcript(id)) }
    val open = remember(id) { openTranscript(id) }
    DisposableEffect(open) { onDispose { open.close() } }
```

and replace:

```kotlin
                TranscriptList(shown.lines, zone, Modifier.weight(1f).fillMaxWidth())
```

with:

```kotlin
                // The open card is under the page's title, so the transcript draws none; a past conversation runs nothing.
                TranscriptPane(
                    open, shown.records, shown.continuedAtWall, shown.endedAtWall, card = null, live = false,
                    zone = zone, nowWall = nowWall, host = host, cardRow = {}, modifier = Modifier.weight(1f).fillMaxWidth(),
                )
```

Delete `app/src/main/kotlin/dev/kestrel/app/conversation/screen/Transcript.kt`: nothing reads `TranscriptLine` or `Transcript.of` any more.

- [ ] **Step 6: "What Kestrel tells the model" and the strings**

Create `app/src/main/kotlin/dev/kestrel/app/settings/ModelBriefing.kt`:

```kotlin
package dev.kestrel.app.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.agent.tools.Tools
import dev.kestrel.app.R
import dev.kestrel.app.conversation.screen.Chunks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * What every request of a run carries before its turns (spec 22.2.1, item 2; plan 8B): the system prompt that the
 * datamarking switch chooses ([marked]), and each tool with its description and its parameters. The transcript leaves
 * them out of each request and the About page shows them once.
 */
internal object ModelBriefing {
    fun text(marked: Boolean): String = buildString {
        append(if (marked) SystemPrompt.MARKED else SystemPrompt.TEXT)
        append("\n\nThe tools that every request carries:")
        for (tool in Tools.ALL) append("\n\n${tool.name}: ${tool.description}\n${PRETTY.encodeToString(JsonObject.serializer(), tool.parameters)}")
    }

    private val PRETTY = Json { prettyPrint = true }
}

/** "What Kestrel tells the model", in chunks of [Chunks], as the datamarking switch stands now. */
@Composable
internal fun ModelBriefingPage(data: SettingsData, onBack: () -> Unit) {
    val advanced by data.advanced.collectAsState(initial = null)
    val marking = advanced?.marking
    val chunks = remember(marking) { marking?.let { Chunks.of(ModelBriefing.text(it)) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        item { PageHeader(stringResource(R.string.about_briefing), onBack) }
        if (chunks == null) {
            item { Text(stringResource(R.string.about_reading)) }
        } else {
            items(chunks) { Text(it, Modifier.padding(vertical = 4.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
```

In `app/src/main/kotlin/dev/kestrel/app/settings/AboutPage.kt`, replace:

```kotlin
/** The About page: versions, the status of the model files and the licences (design spec, section 15). */
@Composable
internal fun AboutPage(data: SettingsData, models: ModelCheck, onOpen: (Licence) -> Unit, onBack: () -> Unit) {
```

with:

```kotlin
/**
 * The About page: versions, the status of the model files, what Kestrel tells the model (spec 22.2.1, item 2) and the
 * licences (design spec, section 15).
 */
@Composable
internal fun AboutPage(data: SettingsData, models: ModelCheck, onBriefing: () -> Unit, onOpen: (Licence) -> Unit, onBack: () -> Unit) {
```

and replace:

```kotlin
    Text(stringResource(R.string.about_licences), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
```

with:

```kotlin
    PageEntry(stringResource(R.string.about_briefing), stringResource(R.string.about_briefing_summary), onBriefing)
    Text(stringResource(R.string.about_licences), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
```

In `app/src/main/kotlin/dev/kestrel/app/settings/SettingsApp.kt`, replace:

```kotlin
    // A licence text opens on top of the About page, and Back returns there.
    var licence by rememberSaveable { mutableStateOf<Licence?>(null) }
```

with:

```kotlin
    // A licence text, or what Kestrel tells the model, opens on top of the About page, and Back returns there.
    var licence by rememberSaveable { mutableStateOf<Licence?>(null) }
    var briefing by rememberSaveable { mutableStateOf(false) }
```

replace:

```kotlin
            page = it.page
            licence = null
```

with:

```kotlin
            page = it.page
            licence = null
            briefing = false
```

replace:

```kotlin
    LaunchedEffect(page, licence) {
        // The voice page offers Kokoro only while its files are ready.
        if (licence == null && (page == SettingsPage.CHECKLIST || page == SettingsPage.ABOUT || page == SettingsPage.VOICE)) {
```

with:

```kotlin
    LaunchedEffect(page, licence, briefing) {
        // The voice page offers Kokoro only while its files are ready.
        if (licence == null && !briefing && (page == SettingsPage.CHECKLIST || page == SettingsPage.ABOUT || page == SettingsPage.VOICE)) {
```

replace:

```kotlin
    BackHandler(enabled = page != SettingsPage.HOME) { if (licence != null) licence = null else page = SettingsPage.HOME }
```

with:

```kotlin
    BackHandler(enabled = page != SettingsPage.HOME) {
        when {
            licence != null -> licence = null
            briefing -> briefing = false
            else -> page = SettingsPage.HOME
        }
    }
```

and replace:

```kotlin
            SettingsPage.ABOUT -> when (val shown = licence) {
                null -> ScrollingPage { AboutPage(data, status.models, { licence = it }, home) }
                else -> LicencePage(shown, data) { licence = null }
            }
```

with:

```kotlin
            SettingsPage.ABOUT -> when (val shown = licence) {
                null -> if (briefing) {
                    ModelBriefingPage(data) { briefing = false }
                } else {
                    ScrollingPage { AboutPage(data, status.models, { briefing = true }, { licence = it }, home) }
                }
                else -> LicencePage(shown, data) { licence = null }
            }
```

In `app/src/main/res/values/strings.xml`, replace:

```xml
    <string name="about_reading">Reading the text…</string>
```

with:

```xml
    <string name="about_reading">Reading the text…</string>
    <string name="about_briefing">What Kestrel tells the model</string>
    <string name="about_briefing_summary">The instructions and the tools that every request to the model carries</string>
```

In `app/src/main/res/values/strings_conversation.xml`, replace:

```xml
    <string name="conversation_ended">Conversation ended at %1$s</string>
```

with:

```xml
    <string name="conversation_ended">Conversation ended at %1$s</string>
    <string name="transcript_copy">Copy</string>
    <string name="transcript_open_link">Open %1$s in your browser?</string>
    <string name="transcript_open">Open</string>
    <string name="transcript_screenshot">The screenshot that the model got</string>
    <string name="model_auto">Auto</string>
    <string name="model_auto_detail">Kestrel picks the model for each step</string>
    <string name="model_picker">Model: %1$s</string>
```

- [ ] **Step 7: Run the JVM tests, the device tests' compile and lint**

Run: `scripts\gradle.ps1 :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:lintDebug`
Expected: BUILD SUCCESSFUL; `:app` JVM 1,056 tests (`TranscriptItemsTest` 18, `ModelBriefingTest` 1, `EdgeWatchTest` 2, `TranscriptTest` gone), no failure, no lint error. Then `scripts\gradle.ps1 --stop`.

- [ ] **Step 8: Run the views' device test on kestrel-api37**

The controller holds the emulator's lock. The run installs this build, which keeps the data. The package `dev.kestrel.app.conversation` holds `ConversationViewsTest` and every device test that draws the screen, the past conversations' pages among them, which the change of `ScreenUi`, `PastPages` and `ConversationScreen` touches.

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.package=dev.kestrel.app.conversation'; "conversation exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: BUILD SUCCESSFUL and `conversation exit: 0`; 52 tests (49 at `fe61e56d`, and `ConversationViewsTest` 8 + 3), none failed, with `ConversationSearchSpeedTest`'s skip as before; the script reports no change of Kestrel's install, of the Google accounts or of Kestrel's profiles. A failure: stop and report it with its class and test names only.

- [ ] **Step 9: Commit**

```powershell
git add app/src/main/kotlin/dev/kestrel/app/conversation/screen/OpenTranscript.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/SensitiveClip.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/ModelPicker.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/EdgeWatch.kt app/src/test/kotlin/dev/kestrel/app/conversation/screen/EdgeWatchTest.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationActivity.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationApp.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationScreenRules.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationScreenViewModel.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/ConversationViews.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/PastConversations.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/PastViews.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/ScreenGuard.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptViews.kt app/src/main/kotlin/dev/kestrel/app/conversation/screen/Transcript.kt app/src/main/kotlin/dev/kestrel/app/settings/ModelBriefing.kt app/src/main/kotlin/dev/kestrel/app/settings/AboutPage.kt app/src/main/kotlin/dev/kestrel/app/settings/SettingsApp.kt app/src/main/res/values/strings.xml app/src/main/res/values/strings_conversation.xml app/src/test/kotlin/dev/kestrel/app/conversation/screen/ConversationScreenRulesTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptItemsTest.kt app/src/test/kotlin/dev/kestrel/app/conversation/screen/TranscriptTest.kt app/src/test/kotlin/dev/kestrel/app/settings/ModelBriefingTest.kt app/src/androidTest/kotlin/dev/kestrel/app/conversation/screen/ConversationViewsTest.kt
git commit -m "feat(app): the conversation screen draws the transcript's events, with the model picker, FLAG_SECURE and the model's briefing" -m "Plan 8B, Task 8." -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

### Task 9: The device tests of the transcript screen, the spec and the gate

**Files:**
- Create: `app/src/androidTest/kotlin/dev/kestrel/app/conversation/TranscriptScreenTest.kt`
- Modify: `docs/superpowers/specs/2026-11-12-kestrel-design.md` (22.2.4, and the bullet before `## 20. Risks and open questions`)

**Interfaces:**
- Consumes: Tasks 1 to 8; `TypedTests`, `ScreenKeyboard`, `ScreenServiceRule`, `HeldModel`, `AgentTests` and `VoiceTests` as plan 8A's `TranscriptEventsTest` uses them; `PAST_SEARCH_TAG`, `PAST_READING_TAG` and `pastRowTag` as `PastConversationsTest` uses them.
- Produces: nothing that code uses.

Counts: `:app` device + 6 (548 after Task 8's 542; the package `dev.kestrel.app.conversation` 52 + 6 = 58).

Main spec 22.9.4 asks for device tests of the screen on kestrel-api37: a typed goal of 6 steps whose question is answered inline and whose rows expand to their arguments, result and observation, a typed goal whose rows arrive while the screen shows them, a conversation of 2,000 steps and a fully expanded block of 256 KB, the model picker, Copy and `FLAG_SECURE`. Each test makes its own conversations, ends its words with `TypedTests`' marker, and `TypedTests.finish` deletes them; the two large conversations are written straight into Kestrel's own store, as the engine writes them (a closed conversation through `conversationStore.save`, its events through `conversationTranscript.append` in batches of 500), because a scripted goal of 2,000 steps would take an hour and test nothing more. The picker's test pins the first model that kestrel-api37's profiles offer, only in its own conversation, prints no model's id or name, and sends no request to a provider: the round's model is the scripted one (`RoundModels.modelOverride`), which takes the choice as it resolves.

- [ ] **Step 1: Write the device tests**

Create `app/src/androidTest/kotlin/dev/kestrel/app/conversation/TranscriptScreenTest.kt`:

```kotlin
package dev.kestrel.app.conversation

import android.content.ClipDescription
import android.content.ClipboardManager
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.EndReason
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.transcript.CallStatus
import dev.kestrel.agent.transcript.ModelCall
import dev.kestrel.agent.transcript.RunCause
import dev.kestrel.agent.transcript.RunChoice
import dev.kestrel.agent.transcript.RunKind
import dev.kestrel.agent.transcript.ThinkingKind
import dev.kestrel.agent.transcript.TokenUsage
import dev.kestrel.agent.transcript.TurnEvent
import dev.kestrel.app.R
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.agent.HeldModel
import dev.kestrel.app.conversation.screen.Chunks
import dev.kestrel.app.conversation.screen.ConversationActivity
import dev.kestrel.app.conversation.screen.FIELD_TAG
import dev.kestrel.app.conversation.screen.MODEL_PICKER_TAG
import dev.kestrel.app.conversation.screen.PAST_READING_TAG
import dev.kestrel.app.conversation.screen.PAST_SEARCH_TAG
import dev.kestrel.app.conversation.screen.SensitiveClip
import dev.kestrel.app.conversation.screen.TRANSCRIPT_TAG
import dev.kestrel.app.conversation.screen.TranscriptItems
import dev.kestrel.app.conversation.screen.TranscriptWords
import dev.kestrel.app.conversation.screen.copyTag
import dev.kestrel.app.conversation.screen.modelTag
import dev.kestrel.app.conversation.screen.pastRowTag
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.conversation.model.CommandRecord
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.conversation.model.ConversationSnapshot
import dev.kestrel.conversation.model.InputChannel
import dev.kestrel.conversation.model.LineKind
import dev.kestrel.conversation.transcript.EventDetails
import dev.kestrel.conversation.transcript.EventKind
import dev.kestrel.conversation.transcript.EventSummary
import dev.kestrel.conversation.transcript.OwnerLineKind
import dev.kestrel.conversation.transcript.PendingEvent
import dev.kestrel.conversation.transcript.TranscriptEvent
import dev.kestrel.providers.chat.StopReason
import dev.kestrel.providers.profiles.ModelRole
import dev.kestrel.screen.overlay.CARD_ARMING_MILLIS
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * The transcript screen on kestrel-api37 (spec 22.2 and 22.9.4; plan 8B): a goal of 6 steps whose question is answered
 * inline and whose rows expand to what the model sent and got back; a typed goal's waiting request and steps as
 * they come, a row that stays open while new rows arrive, a model's link that asks first; the model picker's choice in
 * the run; a conversation of 2,000 steps that pages back to its request within its window; a fully expanded block of
 * 256 KB with Copy marked sensitive; and the screen's `FLAG_SECURE`. Each test reads only its own conversations and prints
 * no event's text and no model's id; `TypedTests.finish` deletes them.
 */
@RunWith(AndroidJUnit4::class)
class TranscriptScreenTest {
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

    // Spec 22.9.4: a typed goal of 6 steps whose question the owner answers inline in the transcript, through the card's
    // own path (`CardDesk` and the text channel), and whose rows expand to what the model sent and what it got back.
    @Test
    fun aSixStepGoalsQuestionIsAnsweredInlineAndItsRowsExpandToWhatTheModelSentAndGotBack() {
        val wait = call("wait", null, null, null, "seconds" to 1, "reason" to "the screen settles")
        val ask = call("ask_user", null, null, null, "question" to "Which time?")
        val model = ScriptedModel(listOf(wait, onIt, ask, wait, onIt, fail))
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        TypedTests.prepare(model)
        val command = TypedTests.send(compose, "Set a reminder")
        check(VoiceTests.waitUntil(30_000) { conversations.view.value.asking != null }) { "The question did not open" }

        // The screen in front takes the card from the overlay, and the transcript shows it as its last item.
        TypedTests.bringScreen(screen, compose)
        val reply = hasText(TypedTests.text(R.string.card_reply)) and hasAnyAncestor(hasTestTag(TRANSCRIPT_TAG))
        compose.waitUntil(10_000) { compose.onAllNodes(reply).fetchSemanticsNodes().isNotEmpty() }
        // A card ignores taps for its first 600 ms (design D32 item 21 of sub-project 5).
        compose.mainClock.advanceTimeBy(CARD_ARMING_MILLIS)
        compose.onNode(reply).performClick()
        compose.onNodeWithTag(FIELD_TAG).performTextInput("Half past seven")
        TypedTests.tapSend(compose)

        val ended = AgentTests.ended(command)
        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        assertTrue(AgentTests.texts(model).contains("Half past seven"))
        assertTrue(conversations.view.value.records.single().lines.any { it.kind == LineKind.OWNER_ANSWERED })
        val id = checkNotNull(conversations.view.value.id)
        check(VoiceTests.waitUntil(15_000) { transcript(id).any { it.kind == EventKind.RUN_ENDED } }) { "The run's end was not stored" }

        TypedTests.bringScreen(screen, compose)
        val list = compose.onNodeWithTag(TRANSCRIPT_TAG)
        for (step in 1..6) list.performScrollToNode(hasContentDescription("Step $step,", substring = true))
        val first = hasContentDescription("Step 1,", substring = true)
        list.performScrollToNode(first)
        compose.onNode(first).performClick()
        // The wait's arguments as the model sent them, and the observation as the model got it (marked or not).
        list.performScrollToNode(hasText(TranscriptWords.SENT))
        list.performScrollToNode(hasText("\"seconds\"", substring = true))
        list.performScrollToNode(hasText(TranscriptWords.GOT_BACK))
        list.performScrollToNode(hasText("fixture", substring = true))
    }

    // Spec 22.2.4: the transcript is whole whenever the owner opens it, a waiting request counts its seconds, a row that he
    // opened stays open while the run's newer rows arrive, and the model's link asks before anything opens (22.2.5).
    @Test
    fun aTypedGoalsStepsArriveLiveAndAnOpenRowStaysOpenWhileNewRowsCome() {
        val link = call("say", null, null, null, "text" to "Read [the guide](https://example.org/guide).")
        val model = HeldModel(ScriptedModel(listOf(link, fail)))
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        TypedTests.prepare(model)
        TypedTests.send(compose, "Look at the fixture")
        check(VoiceTests.waitUntil(30_000) { model.calls == 1 && !TypedTests.screenInFront(screen) }) { "The goal did not start on the fixture" }

        TypedTests.bringScreen(screen, compose)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(TranscriptWords.WAITING, substring = true).fetchSemanticsNodes().isNotEmpty() }
        // The goal goes on with the fixture in front, as it does while the owner uses his phone.
        screen.open("ViewsActivity", "Views fixture")
        model.release()
        check(VoiceTests.waitUntil(30_000) { model.calls == 2 }) { "The goal did not ask again" }

        TypedTests.bringScreen(screen, compose)
        val first = hasContentDescription("Step 1,", substring = true)
        compose.waitUntil(10_000) { compose.onAllNodes(first).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(first).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(TranscriptWords.GOT_BACK).fetchSemanticsNodes().isNotEmpty() }
        model.release()
        check(VoiceTests.waitUntil(30_000) { conversations.view.value.goal == null }) { "The goal did not end" }
        val id = checkNotNull(conversations.view.value.id)
        check(VoiceTests.waitUntil(15_000) { transcript(id).any { it.kind == EventKind.RUN_ENDED } }) { "The run's end was not stored" }

        // The run's last words came after the open row, which is still open.
        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToNode(hasText("I stop here.", substring = true))
        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToNode(first)
        compose.onNode(first).assert(endsWith("collapse"))
        compose.onNodeWithText("the guide", substring = true).performFirstLinkClick()
        compose.onNodeWithText(TypedTests.text(R.string.transcript_open_link, "https://example.org/guide")).assertIsDisplayed()
        compose.onNode(hasText(TypedTests.text(R.string.conversation_cancel)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        assertTrue(TypedTests.screenInFront(screen))
    }

    // Spec 22.2.6: a model pinned on the empty screen goes into the next conversation's run with the pinned model's rules,
    // and the conversation that closes leaves Auto behind.
    @Test
    fun aModelPinnedOnTheEmptyScreenGoesIntoTheNextRunAndACloseLeavesAuto() {
        screen.open("ViewsActivity", "Views fixture")
        TypedTests.bringScreen(screen, compose)
        TypedTests.prepare(ScriptedModel(listOf(fail)))
        val pin = checkNotNull(runBlocking { graph.appModels.choices() }.flatMap { it.models }.firstOrNull()) { "kestrel-api37's profiles offer no model" }

        compose.onNodeWithTag(MODEL_PICKER_TAG).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(modelTag(pin.choice)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(modelTag(pin.choice)).performClick()
        check(VoiceTests.waitUntil(5_000) { conversations.view.value.model == pin.choice }) { "The choice did not reach the conversation" }
        assertTrue(compose.onAllNodesWithText(TypedTests.text(R.string.model_picker, pin.name)).fetchSemanticsNodes().isNotEmpty())
        val ended = AgentTests.ended(TypedTests.send(compose, "Look at the fixture"))

        assertEquals(EndReason.FAILED_BY_MODEL, ended.report.end)
        val id = checkNotNull(conversations.view.value.id)
        check(VoiceTests.waitUntil(15_000) { transcript(id).any { it.kind == EventKind.RUN_ENDED } }) { "The run's end was not stored" }
        assertEquals(RunChoice.PINNED, transcript(id).single { it.kind == EventKind.RUN_STARTED }.summary!!.choice)
        assertTrue(conversations.view.value.model == pin.choice)

        TypedTests.bringScreen(screen, compose)
        compose.onNodeWithText(TypedTests.text(R.string.conversation_new)).performClick()
        check(VoiceTests.waitUntil(10_000) { conversations.view.value.id == null }) { "The conversation did not close" }
        assertTrue(conversations.view.value.model == ModelChoice.Auto)
        compose.onNodeWithText(TypedTests.text(R.string.model_picker, TypedTests.text(R.string.model_auto))).assertIsDisplayed()
    }

    // Spec 22.2.4: a conversation of 2,000 steps opens at its newest steps, pages back to its request as the owner scrolls
    // up, and holds at most 5 pages: the newest steps leave the window, and its edge after them loads them again.
    @Test
    fun aConversationOfTwoThousandStepsPagesBackToItsRequestWithinItsWindow() {
        TypedTests.prepare(ScriptedModel(emptyList()))
        val words = "A long conversation"
        val id = seeded(words, STEPS) { step -> "Observation $step" }

        openPast(id)
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Step $STEPS,", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithText(TypedTests.marked(words)).fetchSemanticsNodes().isEmpty())
        // The edge before the window loads the page before it each time it comes into view.
        compose.waitUntil(120_000) {
            compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToIndex(0)
            compose.onAllNodesWithText(TypedTests.marked(words)).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey(TranscriptItems.EDGE_AFTER)
        assertTrue(compose.onAllNodes(hasContentDescription("Step $STEPS,", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    // Spec 22.2.4: a block of 256 KB, stored whole, expands into chunks that scroll to its last line, and its Copy puts the
    // whole block on the clipboard, marked sensitive (B78).
    @Test
    fun aFullyExpandedBlockOf256KilobytesScrollsToItsLastLineAndItsCopyIsSensitive() {
        TypedTests.prepare(ScriptedModel(emptyList()))
        val body = (1..BLOCK_LINES).joinToString("\n") { String.format(Locale.ROOT, "Line %05d - the quick brown fox jumps over the lazy dog", it) }
        val id = seeded("A large observation", steps = 1) { body }
        val result = transcript(id).single { it.kind == EventKind.RESULT_SENT }
        val stored = runBlocking { graph.conversationTranscript.details(id, result.seq) } as EventDetails.Readable
        assertEquals(0, stored.cut)
        val sent = (stored.event as TranscriptEvent.Run).event as TurnEvent.ResultSent
        val block = listOfNotNull(sent.line, sent.body).joinToString("\n")

        openPast(id)
        val step = hasContentDescription("Step 1,", substring = true)
        compose.waitUntil(15_000) { compose.onAllNodes(step).fetchSemanticsNodes().isNotEmpty() }
        val key = compose.onNode(step).fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("item-")
        compose.onNode(step).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(copyTag("$key/observation")).fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey("$key/observation/${Chunks.of(block).lastIndex}")
        compose.onNodeWithText("Line %05d".format(Locale.ROOT, BLOCK_LINES), substring = true).assertIsDisplayed()

        compose.onNodeWithTag(TRANSCRIPT_TAG).performScrollToKey("$key/observation")
        compose.onNodeWithTag(copyTag("$key/observation")).performClick()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        try {
            compose.waitUntil(5_000) { clipboard.primaryClip?.description?.label == SensitiveClip.LABEL }
            val clip = checkNotNull(clipboard.primaryClip)
            assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
            assertEquals(block.length, clip.getItemAt(0).text.length)
        } finally {
            clipboard.clearPrimaryClip()
        }
    }

    // Spec 22.2.4 and D35: Android keeps the conversation screen out of screenshots, recordings, casting and the recent apps.
    @Test
    fun theConversationScreensWindowIsSecure() {
        val flags = compose.activity.window.attributes.flags
        assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun transcript(id: ConversationId): List<EventSummary> = runBlocking {
        val all = mutableListOf<EventSummary>()
        do {
            val page = graph.conversationTranscript.page(id, all.lastOrNull()?.seq ?: 0)
            all += page
        } while (page.isNotEmpty())
        all
    }

    private fun endsWith(word: String) = SemanticsMatcher("its description ends with $word") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()?.endsWith(word) == true
    }

    // A closed conversation of the tests' own, whose one command is [words] with the run's marker and whose one run has
    // [steps] steps, each a tap whose observation is [body]: as the engine stores one, through the same store.
    private fun seeded(words: String, steps: Int, body: (Int) -> String): ConversationId = runBlocking {
        val id = ConversationId.random()
        val at = System.currentTimeMillis()
        val request = TypedTests.marked(words)
        graph.conversationStore.save(ConversationSnapshot(id, at, at + 1, testMode = true, records = listOf(CommandRecord(1, at, InputChannel.TEXT, request))))
        TypedTests.own(id)
        val run = ConversationId.random().value
        val usage = TokenUsage(input = 1_000, output = 20, cacheRead = 0, cacheWrite = 0, reasoning = 0, estimated = false)
        val events = buildList<TranscriptEvent> {
            add(TranscriptEvent.OwnerLine(OwnerLineKind.REQUEST, request, InputChannel.TEXT))
            add(TranscriptEvent.Run(TurnEvent.RunStarted(run, RunKind.AGENT, RunCause.COMMAND, "scripted", "scripted", "scripted")))
            for (step in 1..steps) {
                add(TranscriptEvent.Run(TurnEvent.RequestSent(run, step, step, ModelRole.LIGHTWEIGHT, "scripted")))
                add(
                    TranscriptEvent.Run(
                        TurnEvent.ResponseReceived(
                            run, step, 500, null, ThinkingKind.NONE, null, listOf(ModelCall("call-$step", "tap", JsonObject(emptyMap()))), null,
                            StopReason.TOOL_CALL, usage, credits = 0.0, usd = 0.0, costEstimated = false, hidden = false,
                        ),
                    ),
                )
                add(TranscriptEvent.Run(TurnEvent.ResultSent(run, "call-$step", step, step, "tap", CallStatus.DONE, "Result (step $step): tapped.", body(step), false, 100)))
            }
            add(TranscriptEvent.Run(TurnEvent.RunEnded(run, EndReason.FINISHED, false, steps, steps, steps * 600L, steps * 600L, 0.0, usage)))
        }
        events.chunked(APPEND_BATCH).forEach { batch ->
            checkNotNull(graph.conversationTranscript.append(id, batch.map { PendingEvent(id, 1, it, at) })) { "The seeded conversation is gone" }
        }
        id
    }

    // Conversation [id]'s transcript, from the past conversations' list, found by the run's marker.
    private fun openPast(id: ConversationId) {
        compose.onNodeWithText(TypedTests.text(R.string.conversation_more)).performClick()
        compose.onNodeWithText(TypedTests.text(R.string.past_title)).performClick()
        compose.onNodeWithTag(PAST_SEARCH_TAG).performTextInput(TypedTests.marker)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(pastRowTag(id)).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(PAST_READING_TAG).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag(pastRowTag(id)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(TRANSCRIPT_TAG).fetchSemanticsNodes().isNotEmpty() }
    }

    private companion object {
        const val STEPS = 2_000
        const val BLOCK_LINES = 4_400
        const val APPEND_BATCH = 500
    }
}
```

`seeded`'s observation of 4,400 lines is 255,200 characters with its escapes in the event's JSON, within plan 8A's 256 KB per event, which the test's `cut` of 0 checks before the screen draws it; its block, the result line and the body, is 4,401 lines, which `Chunks` makes 111 chunks.

- [ ] **Step 2: Run the new tests and the screen's package on kestrel-api37**

The controller holds the emulator's lock. The run installs this build, which keeps the data.

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.package=dev.kestrel.app.conversation'; "conversation exit: $LASTEXITCODE"; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.package=dev.kestrel.app.agent'; "agent exit: $LASTEXITCODE"; scripts\connected-test.ps1 -Serial emulator-5554 :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.AppGraphTest'; "graph exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: three BUILD SUCCESSFUL runs, `conversation exit: 0`, `agent exit: 0` and `graph exit: 0`; `dev.kestrel.app.conversation` 58 tests (52 after Task 8, and `TranscriptScreenTest` 6), the package `dev.kestrel.app.agent` and `AppGraphTest` as at `fe61e56d`, none failed, with the skips that each class's own rules make as before; each run's script reports no change of Kestrel's install, of the Google accounts or of Kestrel's profiles. A failure: stop and report it with its class and test names only.

- [ ] **Step 3: Run the dry suites on kestrel-api37**

The controller holds the emulator's lock. Task 1 changed the run's events and the last model's rules, and Task 4 each round's model: the dry suite and the multi-turn tasks run every goal through them with the scripted model, as at `fe61e56d`. `scripts\eval.ps1` compares the owner's data before and after by itself.

Run: `. scripts\lib\Kestrel.ps1; Use-KestrelToolchain; if (-not (Test-KestrelAvdAnswer @(& (Get-Adb) -s emulator-5554 emu avd name))) { Write-Error 'emulator-5554 is not kestrel-api37' -ErrorAction Stop }; scripts\eval.ps1 suite --device emulator-5554; "suite exit: $LASTEXITCODE"; scripts\eval.ps1 suite --device emulator-5554 --multi-turn; "multi-turn exit: $LASTEXITCODE"`
Expected: `suite exit: 0` and `multi-turn exit: 0`; every task passes as at `fe61e56d`; no run is refused for the owner's data. An exit of 4 or 5 is the emulator's health (`scripts\eval.ps1`'s header): run `scripts\cold-boot.ps1 -Serial emulator-5554` and the step again.

- [ ] **Step 4: Run CI's checks**

Run: `scripts\gradle.ps1 :build-logic:convention:check :repositories:check check kestrelAudit; "exit: $LASTEXITCODE"; scripts\gradle.ps1 --stop`
Expected: BUILD SUCCESSFUL and `exit: 0`: every JVM test with "Counts at the end of plan 8B", lint on every module, and the build-time audit, which finds JetBrains' `markdown` under its rule of Task 5 and no new network class among Kestrel's own classes (its network scan covers only those; Task 5 scanned the library's classes).

- [ ] **Step 5: Write the design's changes and the result into the spec, and commit**

In `docs/superpowers/specs/2026-11-12-kestrel-design.md`, replace:

```text
and an About page with licences, versions and the status of the model files.
```

with:

```text
and an About page with licences, versions, the status of the model files and "What Kestrel tells the model", the system prompt and the tools that every request carries (section 22.2.1).
```

replace:

```text
Each item has a stable key built from the conversation's `seq` and, inside an expanded event, the block and the chunk (`seq/observation/3`), so that keys stay unique across runs and a resumed run's step 1 never collides with the first run's.
```

with:

```text
Each item has a stable key: a line's is its `seq`, and a step row's is its run and its request with its call's index (`<run>/r3/0`), so that it keeps its key and its expanded state whichever of its events the window holds; inside an expanded event the key adds the block and the chunk (`<run>/r3/0/observation/3`). Keys stay unique across runs, and a resumed run's step 1 never collides with the first run's (plan 8B).
```

replace:

```text
- **Paged summaries.** The list reads the summaries from the database in pages of 100 events by `seq` (Room's paging), so that a goal of 2,000 steps does not load all its rows; the open command's newest events come from memory as they arrive.
```

with:

```text
- **Paged summaries.** The list reads the summaries through the transcript's store in pages of 100 events by `seq`, decrypted off the main thread, and holds a window of at most 5 pages: the owner's scroll near an edge loads the one page there, the item that he was reading stays in sight, and the page at the other edge goes, so that a goal of 2,000 steps never loads all its rows. The open command's newest events come from memory as the store keeps them; the footers and the header read only the runs' starts and ends (plan 8B).
```

replace:

```text
through a cache of at most 16 events or 4 MB of text, the least recently used going first.
```

with:

```text
through a cache of at most 16 events or 4 MB of text, the least recently used going first; the details of the rows on the screen stay while they are there (plan 8B).
```

replace:

```text
- **Chunks that are lazy on their own.** An expanded block (an observation of 2,500 tokens, a long JSON) becomes items of at most 40 lines each, each its own item of the lazy list, so that a fully expanded block of 256 KB is laid out a chunk at a time as it scrolls into view, never as one huge `Text`. Observations and JSON use a monospace style.
```

with:

```text
- **Chunks that are lazy on their own.** An expanded block (an observation of 2,500 tokens, a long JSON) becomes items of at most 40 lines and 4,000 characters each, a longer line cut into pieces, each its own item of the lazy list, so that a fully expanded block of 256 KB is laid out a chunk at a time as it scrolls into view, never as one huge `Text`. Observations and JSON use a monospace style; a model's text longer than 4,000 characters is drawn as such chunks instead of Markdown (plan 8B).
```

replace:

```text
- **Questions and confirmations inline:** a question that waits while the conversation screen is in front shows its buttons in the transcript (Yes and No, Confirm and Cancel, Continue and Cancel, "Reply…"), answered through the same path as the card over an app (`CardDesk`), with `filterTouchesWhenObscured` (section 12.1). A confirmation never has "Reply…" (section 12.4).
```

with:

```text
- **Questions and confirmations inline:** a question that waits while the conversation screen is in front shows its card as the transcript's last item while the list holds the conversation's end, and below the list otherwise, with its buttons (Yes and No, Continue and Cancel, Stop and Continue, "Reply…"), answered through the same path as the card over an app (`CardDesk`), with `filterTouchesWhenObscured` (section 12.1). A confirmation, a hand-over and a pick are answered only on their card over the app, where they act; their inline card says "Show the app" (design 12.2 and 12.3 of sub-project 7; plan 8B). A confirmation never has "Reply…" (section 12.4).
```

and replace:

```text

## 20. Risks and open questions
```

with:

```text
- **The transcript screen and the model picker (plan 8B of sub-project 8).** The conversation screen and a past conversation's page draw the transcript from its events: the owner's words, the model's text and Kestrel's words as Markdown without images or HTML, whose links ask before a browser opens them, the run's input, a row per step with its number, status, time and cost, which expands to the call as the model sent it, the safety decision and the result and observation as the model got them, with the request's timing, tokens and shrunk steps, Kestrel's own messages to the model, the checklist, a footer per turn and the conversation's total by each cost's unit. A window of at most 5 pages of 100 summaries pages through a conversation, the details come through a cache of 16 events or 4 MB, an expanded block comes in chunks of 40 lines and 4,000 characters, the expanded keys are saved up to 200, and a command from before plan 8A is drawn from its record. The top bar's picker pins one model of a profile per conversation, with the last model's rules from its first step and a fallback to Auto with its line; the screen's window sets `FLAG_SECURE`, and Copy marks its clip sensitive. The About page shows the system prompt and the tools that every request carries. The JVM tests, the Compose tests of the views and, on kestrel-api37, a typed goal of 6 steps whose question was answered inline and whose rows expanded to their arguments and observation, a typed goal whose rows arrive while the screen shows them, a pinned model in the run, a conversation of 2,000 steps paged back to its request, a fully expanded block of 256 KB with its sensitive Copy, the window's `FLAG_SECURE`, and the dry suite and the multi-turn tasks passed.

## 20. Risks and open questions
```

and in 22.2.6, replace:

```text
counts from the next command, never changes a running round,
```

with:

```text
counts from the conversation's next round (the next command's, or a held goal's when it goes on), never changes a running round,
```

The replaced texts are section 15's sentence of the About page, four texts of 22.2.4, the blank line with the heading of section 20 and the text of 22.2.6, each of which the spec holds once.

```powershell
git add app/src/androidTest/kotlin/dev/kestrel/app/conversation/TranscriptScreenTest.kt docs/superpowers/specs/2026-11-12-kestrel-design.md
git commit -m "test(app): the transcript screen on kestrel-api37 with an inline answer, live rows, the model picker, 2,000 steps, a 256 KB block, sensitive Copy and FLAG_SECURE; spec 22.2.4 and 19.1; device +6 (plan 8B)" -m "Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>"
```

---

## Counts at the end of plan 8B

| Source set | At `fe61e56d` | At the end | By task |
|---|---|---|---|
| `:core:agent` | 408 | 415 | Task 1 + 7 |
| `:core:conversation` | 356 | 369 | Task 2 + 9, Task 3 + 4 |
| `:core:privacy` JVM | 119 | 120 | Task 3 + 1 |
| `:core:privacy` device | 47 | 48 | Task 3 + 1 |
| `:core:providers` | 463 | 464 | Task 4 + 1 |
| `:app` JVM | 1,010 | 1,056 | Task 4 + 6, Task 5 + 8, Task 6 + 22, Task 7 + 9, Task 8 + 1 |
| `:app` device | 539 | 548 | Task 8 + 3, Task 9 + 6 |
| `:tools:eval` | 391 | 391 | none |
| Pester (PowerShell 7) | 685 | 685 | none |

The other modules do not change: `:core:commands` 193, `:core:datatools` 35 (device 8), `:core:perception` 13, `:core:safety` 167, `:core:screen` 117, `:core:screen-model` 28, `:core:voice` 185 (device 1), `:tools:catalog-sync` 9, `build-logic:convention` 55. Where another plan's commits beside this one change a count, the controller's measurements at each task's start (see "Before you start") give the real numbers.

## Left open

- **The run's references, the standing block, `GuidanceArrived` and the Customizations window's `FLAG_SECURE` with its device test** are plan 8C's (see "Not in this plan"); this plan's screen leaves an event of a kind that it does not know out of the transcript until its plan draws it.
- **The A71's checks** of the screen wait for its return (main spec 18.8); its database moves to version 5 at the first install of a build with plan 8A there (AGENTS.md), and this plan adds no version.
- **A confirmation answered inline** stays with its card over the app (see "Changes to the design"); the spec's 22.2.4 says so from Task 9.

## Self-review

**Spec 22.2.1, every item of a command.** The owner's words with how they came and when (`OwnerWords`, from the events and, before plan 8A, from the record); the run's input in its parts, with the parts that every request carries shown once on the About page (`ModelBriefing`, Task 8); each step's row with its number, words, status, time and cost and its expansion to the call, the safety decision, the result and observation as the model got them and the timing with its tokens and shrunk steps (`TranscriptItems`, Task 6); thinking collapsed inside its row; screenshots only as the model saw them, while the run lives (`LiveScreenshots`, Task 2); Kestrel's messages to the model as rows (see "Changes to the design"); the checklist after its first update; the final answer as Markdown; and the footer with the models, steps, working time and cost (Tasks 1, 3 and 6).

**Spec 22.2.4, every point.** One lazy list with stable keys, a step row's its own whichever of its events the window holds (Task 6, `TranscriptItemsTest`); paged summaries in a window of 5 pages with the newest from memory, one page per scroll to an edge with the item in view kept in sight (Task 7, `TranscriptPagerTest`; Task 8, `EdgeWatchTest` and `ConversationViewsTest`; and the 2,000 steps on the device, Task 9); details on demand through a cache of 16 events or 4 MB, off the main thread, which keeps the rows on the screen (Task 7, `DetailsCacheTest`; Task 6, `TranscriptPage.seqs`); the items built off the main thread, and a waiting row that counts its own seconds (Task 8); chunks of 40 lines and 4,000 characters (Task 6, `ChunksTest`, and the block of 256 KB on the device, Task 9); bounded saved state, 200 keys (`ExpandedKeys`, Task 6, `ExpandedKeysTest`); live progress with the waiting seconds (Tasks 6 and 8, and the typed goal on the device, Task 9); questions inline as the list's last item, and below the list while the window does not hold the end (Task 6, `TranscriptItemsTest`; Task 8, `ConversationViewsTest`), answered inline through the card's own path on the device (Task 9); Copy marked sensitive (`SensitiveClip`, Task 8, and its device test, Task 9); accessibility by each row's description (Task 6 and `ConversationViewsTest`); `FLAG_SECURE` on the conversation screen's window and its device test (Tasks 8 and 9), the Customizations window's being plan 8C's.

**Spec 22.2.5.** JetBrains' `markdown` with its audit rule and notice (Task 5); paragraphs, emphasis, lists, quotes, inline code, code blocks and tables drawn by Kestrel's own composables, no image and no HTML; a link with its text and target that asks "Open <address> in your browser?" first, only for `http` and `https` (Tasks 5 and 8, and the device test's Cancel, Task 9); speech and the text channel's bar without the marks (`VoiceChannel` and `TextChannel`, Task 5); a confirmed link opens only in a browser (the intent's selector, Task 8); the records keep the plain text; the library's classes scanned once for network references (Task 5).

**Spec 22.2.6.** The footer and the header's total by each cost's unit (Tasks 1, 3 and 6); the picker with Auto and each profile's models that take tool calls (Task 4, `PinnedModelsTest`, and Task 8's `ModelPicker`); a pinned round's every request sent to the pinned model and priced as it (`ProfileClient`'s roles, Task 4, `ProfileClientTest`); an Auto round's choice resolved without the provider graph (Task 4); the choice stored with the conversation, counted from the next round, kept across a continuation, and Auto after a close (Task 2, `ConversationMachineTest`); the pinned model's rules from its first step (Task 1, `LimitsTest`); a deleted or unusable profile's fallback to Auto with its line (Tasks 2 and 4, `GoalRunnerTest`); no new host (Global Constraints).

**Privacy (spec 22.2 and 13).** Nothing new leaves the phone: the screen reads only the store and the running runs' memory, the Markdown renderer fetches nothing, a link opens only after the owner's tap; the window's `FLAG_SECURE`; Copy only by the owner's tap, marked sensitive; every new type's toString prints only kinds, keys and counts (`TranscriptItemsTest`'s and the screen rules' checks); the device tests print no event's text and no model's id.

**Main spec 18.8's green for 8B.** JVM tests, lint and the audit (Task 9, Step 4); the Compose tests and the device tests of the screen on kestrel-api37 (Task 8, Step 8, and Task 9, Step 2); the dry suite and the multi-turn tasks unchanged (Task 9, Step 3); nothing of plans 8C to 8F is needed, and no database version is added.

**Type and name consistency.** `ModelChoice` (Task 1) in the conversation's state, snapshot and view (Task 2), `AppModels` and `RoundModels` (Task 4) and the picker (Task 8); `RunChoice` and `CostUnit` (Task 1) in `TurnSummary` (Task 3) and `TranscriptItems` (Task 6); `PickerProfile` and `PickerModel` (Task 4) in `ModelPicker` and the view model (Task 8); `TranscriptStore.before`, `runs` and `appended` (Task 3) in `transcriptReads` (Task 7); `TranscriptWindow` and `DetailsCache.details` (Task 7) in `TranscriptPane` (Task 8); `TranscriptSource`, `TranscriptPage`, `TranscriptItem`, `TranscriptWords`, `Chunks`, `ExpandedKeys` and `TranscriptItems.EDGE_BEFORE` and `EDGE_AFTER` (Task 6) in `TranscriptViews.kt` (Task 8) and the device tests (Task 9); `MarkdownBlocks` and `MarkdownView` (Task 5) in `TranscriptViews.kt`; `ConversationEngine.chooseModel` and `screenshot` (Task 2) in the view model (Task 8); `ProfileClient.withRoles` and `PinnedModels.roles` (Task 4) in `AppModels`; `TranscriptPage.seqs` (Task 6) and `DetailsCache.show` (Task 7) in `TranscriptViews.kt`; `Row.waitingSince` (Task 6) in `RowView`; `EdgeWatch`, `ListView` and `WindowEdge` (Task 8) in `TranscriptList`; `ScreenUi`, `ScreenState.shown`, `OpenTranscript`, `TranscriptHost`, `TranscriptActions`, `TRANSCRIPT_TAG`, `itemTag`, `copyTag`, `MODEL_PICKER_TAG`, `modelTag` and `SensitiveClip.LABEL` (Task 8) in `ConversationViewsTest` and `TranscriptScreenTest`.

**Replacements.** Every replaced text was checked against `fe61e56d` as the earlier tasks of this plan leave it, and each occurs once in its file.

**Placeholders.** None: every step names its files, its code or its exact replacements, its command and its expected output.
