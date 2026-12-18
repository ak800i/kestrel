# The Agent's Working Memory (Plan 9A) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

This plan is `docs/superpowers/plans/2026-12-12-sp9a-working-memory.md`. It follows process rule 1 (`.superpowers\sdd\ledger\process.md`): it specifies behaviour, not finished code. Each task gives the interfaces that other tasks depend on, the decisions with their reasons, the behaviours that its tests must cover, the files that it owns, and its gate. The implementer writes the code test-first and shows every new test failing (process rule 2).

**Goal:** Kestrel's agent can do a task that needs facts from several screens and data tools at once, such as the owner's failed task of 10 December 2026 on his S23+: "for each work meeting, is there a Clock alarm 5 minutes before it? Offer to create the missing ones." The root cause of that failure is fixed, and so are the five defects that made it worse. The work goes into release 1.2.2 (plan R5).

**The root cause** (the controller's findings of 2026-12-12, `.superpowers\sdd\s23-calendar-alarms-findings.md`, counts and kinds only): the agent has no working memory across steps. `Conversation` keeps only the two newest observations in full, and every older step, its data lines included, shrinks to a one-line summary. So the model forgot each event's reminder after "back" and opened the same events 8 times; it forgot the alarm list after it left Clock; and the meetings and the alarms were never in one request. The run took 61 steps and 10.33 AI Credits and gave no answer.

**The contributing defects:** C1, `open_app` cannot choose between two apps called "Calendar"; C2, `list_events` lists only the first 20 events, with no reminders, no account and no way to see the rest; C3, Claude Opus 5.5 through Copilot answered "bad-request" to the first request; C4, two invalid calls (`update_checklist`'s "at most one item doing", and a missing `category`); C5, the stuck detection let 8 reopenings of the same two screens and 18 scrolls count as progress, and fired only after 61 steps.

**Architecture:** The fix lives in `:core:agent`, where the loop and its history are. One new rule, the history budget (`HistoryBudget`), replaces "the two newest observations in full" and the separate budget of a local Ollama model: a run keeps everything that it read while the request fits the budget, and past it Kestrel compacts the history, screens first and facts last. One count of a request's tokens (`RequestTokens`) serves the budget, the scripted model and the dry suites' measurements. Progress becomes "something new to the run", with one fingerprint of an observation's content. One rule names an installed app for every tool that takes an app. `list_events` gains reminders, accounts, a calendar filter and pages in `:core:datatools`. Each rule that the tools' checks enforce is tied to a sentence of its tool's description by one test. A new multi-turn task of `:tools:eval`, `meetings-alarms`, reproduces the failure and comes first.

**Tech Stack:** Kotlin 2.4.21, kotlinx.serialization 1.13.0, JUnit 4.13.2, PowerShell 7.3, Pester 6.2.0. No new library.

## Dependencies, as built

The base is `main` at `1afc21fd`: release 1.2.1 (version code 121), after plans 8A to 8I and R4. The worktree is `H:\Code\kestrel-9a` on branch `9a`; it is the only writer there.

- **The history:** `core/agent/src/main/kotlin/dev/kestrel/agent/loop/Conversation.kt` (`Step`, `ResultText`, `Conversation` with `add`, `addObservation`, `addOwnerMessage`, `addGuidance`, `holdsStep`, `growOnly`, `request`, `shrunkSteps`, `leftOutSteps`, `newestObservation`, `budget`, `Conversation.budget(localOllama, window)`, `OLLAMA_BUDGET`, `MAX_OUTPUT_TOKENS`, `CACHE_KEY`); `TaskRun.kt` sets `budget` before each request (about lines 429 and 711) and sends `events.requestSent(step, role, model, shrunkSteps, leftOutSteps)`.
- **Tokens:** `ScreenText.tokens(text)` is the one rule that counts an observation's tokens (spec 11.3), and `GuidanceText.tokens` the one of the guidance's budgets, which calls it.
- **Progress and escalation:** `loop/Progress.kt` (`record(tool, outcome, targetKey, signature, dataText, added, ownerDidIt)`, the set `elsewhere` of (tool, target, signature)), `loop/Limits.kt` (`Escalation` with `STUCK_STEPS = 3`, `LIGHT_INVALID = 2`, `VERSATILE_INVALID = 3`), `loop/StepResult.kt` (`Outcome`, `Changes.outcome`), `screen-model`'s `ScreenSignature` (a screen's shape without text).
- **Apps by name:** `ScreenSteps.openApp` (`NamePick.pick` over launcher labels), `ScreenSteps.linkApp` and `appNamed` (a package, then the exact label or package words, then the matcher, among the link's handlers), `DataSteps.sharePackage` (`SharePackages`, then `NamePick`), `ScreenSteps.packageWords`.
- **Calendar:** `core/datatools/.../calendar/CalendarTool.kt` (`list`, `MAX = 20`, `result`, `covers`), `DataLines.event`, `DataPort.listEvents(from, to)`, `AgentCall.ListEvents`, `ToolArguments`, `Tools.ALL` and its golden file `tools.jsonl`.
- **Rules of the checks:** `CallRule` (`StepNote.kt`), `ToolArguments` (`missing(name)` → "The argument … is missing."), `ChecklistRules`.
- **The scripted model:** `core/agent/src/testFixtures/.../testing/ScriptedModel.kt`, whose replies may `require` or `refuse` texts in their request and which reports a fixed usage of 1,000 tokens in, 50 out, 500 cached today.
- **The evaluation:** `:tools:eval` with `scripts\eval.ps1` (`run`, `suite --multi-turn`, `compare`, `--live`, `--model`, `--credit-budget`, `--record-baseline`), the multi-turn tasks of `ConversationTasks.kt`, `ClockSteps.kt` (`NoOwnerAlarms`, `ClockFree`, `AlarmIntent`, `NextAlarmAt`), `CalendarSteps.kt` (`Calendars`, `Rows`, `DeviceTime`), `RunLine` (`in= out= cacheRead= cacheWrite= credits= steps=`), `eval\baseline.json` (`multiTurn` part for kestrel-api37, recorded at `aa352038`).
- **Providers:** `core/providers/.../copilot/CopilotModels.kt` (Claude on Copilot goes through `/messages`, `RequestStyle.ANTHROPIC`), `styles/AnthropicAdapter.kt`, `http/ErrorCodes.kt` (keeps no part of an error's message, spec 14.2), the debug hook `provider-live` (`app/src/debug/.../ProviderHooks.kt`) and `scripts\provider-check.ps1`.
- **The database stays at version 6.** Nothing in this plan changes a table or a payload.

## Global constraints

The rules of AGENTS.md hold for every task; this list names the ones that a task meets most often.

- **The owner's hard rule:** no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. A step that would patch a symptom is a fault of the plan: stop and report to the controller.
- **One rule, one place.** The history budget, the token count of a request, the fingerprint of an observation, the naming of an app and the tie between a check's rule and its sentence each have one definition that every caller uses.
- **Privacy:** nothing that Kestrel reads leaves the phone except to the owner's chosen provider, as now; this plan sends no new kind of data anywhere. `toString` of every new type prints only kinds and counts. Tests use fixture data only; a test that reads the owner's real data asserts counts, hashes or fixed words only. Run logs and evidence never hold a prompt, a reply or a value of the owner's. The controller's raw evidence of the S23+ (`files\s23-20261212\` in the session folder) is never read, quoted or committed by an implementer; Task 7 gets counts from the controller.
- **Debug only:** the new `provider-live` case of Task 2 lives in `app/src/debug`; the release audit (`kestrelCheckDebugClassesRelease`) must still say "No debug classes."
- **Device work** only on the test AVDs of `scripts\lib\test-avds.json`, only through the scripts that AGENTS.md names, and only after `adb -s <serial> emu avd name` named the AVD. The clean twin `kestrel-api37b` (`emulator-5560`) takes every dry run; kestrel-api37 takes only what needs the owner's Copilot profile: the live provider check and the live runs. Hold the AVD's lock in `H:\Code\kestrel\.superpowers\sdd` (`emulator-kestrel-api37b.lock`, or `emulator-kestrel-api37.lock` together with `emulator.lock`) and `gradle.lock` for every build. Check right before each build, inside the locks, that no other agent has uncommitted changes in this worktree.
- **The owner-data checks around every step on kestrel-api37:** before and after, `Get-OwnerDataState` (the Google accounts and Kestrel's profiles) and `scripts\hook.ps1 -Serial <serial> -Command provider-standin` (`profile=copilot`, the same `id=`, `credential=present`); the scripts make them too. Only builds that hold `f5a0281c`, `202b7c08` and `1a93d731` are installed there; every build of this worktree does.
- **The watchdog on every long run:** every device run goes through its script, which runs it as a watched run (`Invoke-WatchedRun`, every 10 minutes), with `$env:KESTREL_ALERT_DIR = 'H:\Code\kestrel\.superpowers\sdd\alerts'`. On `STALLED:` (exit code 20) the step stops and the controller gets the evidence; it is never run again before the cause is found.
- **The credit budget of every live call:** `--credit-budget <n>`, with each task's `n` below; the plan's live work spends at most 150 AI Credits, plus a reserve of 30 for the fix rounds' live checks, which the ledger sums (the "AI Credits" section). Going over 180 needs the controller's approval.
- **Live failures are triaged, never retried** to get a pass; the counts of 5.3 and 16.5 decide.
- **Tests:** test-first; every new or strengthened test shown failing, before the change or by breaking the code under test on purpose through `files\break-on-purpose.ps1` (session folder) and restoring it; deterministic; never vacuous. JVM tests are G (`:core:agent`), D (`:core:datatools`), P (`:core:providers`), A (`:app:testDebugUnitTest`), E (`:tools:eval`), S (the scripts' Pester tests).
- **Gradle** only through `scripts\gradle.ps1`, stopped with `scripts\gradle.ps1 --stop`. Run `scripts\test-scripts.ps1` after every change of a script and before each commit, under `gradle.lock`.
- **Files and commits:** absolute paths under `H:\Code\kestrel-9a` in every file call; `git -C H:\Code\kestrel status --short` is empty when a task ends. Every commit adds its files by path, builds on its own, and ends with `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`; after each commit `git status --short` shows nothing of the task. Never push, amend or rebase.
- **The implementer's self-check** (process rule 6) in every report: one rule in two places; data read more than once in a loop; a wait or job without a limit; text not redacted before it is cut, logged or sent; an owner value in a test, log or report.

## Before you start

Task 1 measures the base's counts with Gradle and the scripts (the JVM tests of each source set, the connected tests that `scripts\connected-test.ps1` lists for `dev.kestrel.app.agent`, the Pester tests) and records them in `ledger\plan-9a.md`; every later brief gives the measured base, and each task below gives its deltas.

## Not in this plan

- **A findings tool** (`note`, whose entries every request would carry). Decision 2 below: the budget keeps every fact for any task that fits in it, and a weak model may not use such a tool well. It is the first remedy to consider if `meetings-alarms` or the live suite shows facts lost to a compaction.
- **Reading Clock's alarms by an API.** Android has no public API for another app's alarms (the findings' C6); the alarm list is read from Clock's screen, and the working memory keeps it.
- **The A71 and the S23+.** The A71 is away; the owner installs 1.2.2 on his S23+ himself (plan R5).
- **Release 1.2.2 itself.** Plan R5 follows `docs/release-checklist.md` after this plan; spec 18.8 names it.

## Decisions

The controller's brief asked for these decisions, with its recommendation for each. The reasons of the conversation's design that they replace (design D3 and D5 of sub-project 5, in `.superpowers\sdd\plan-5-design.md`, and spec 11.2) were: a stable prefix for the providers' prompt caches; a small context (about 4,500 tokens of tools and system prompt, 40 to 100 tokens per shrunk step, two observations of at most 2,500 tokens); stale numbers that the model must not act on (r50's recommendation 8); redaction exactly once; Claude's signed thinking; and a local model's window. No reason concerned privacy: every observation reached the provider in full once already, and the same provider gets it again.

### 1. The working memory: the budget (accepted, as recommended)

Requests keep every step's content in full while it fits the history budget; past the budget, Kestrel compacts the history, screens first and oldest first, facts last (spec 11.2 and D54 as amended by this plan).

- **The budget** (Automatic; the owner's amendment of 15 December, capability over cost) has a base of the **ceiling** of the model that gets the request, as much as it accepts; 32,000 when Kestrel knows neither its window nor a prompt limit; for a local Ollama model the ceiling follows `0.9 × min(window, 32,768)`, its `num_ctx` rule of today. The base is clamped: never below the **floor**, the fixed part (tools, system prompt, context, task message) plus two full observations (2 × 2,500 tokens) plus the reply's 4,096 tokens, and never above the **ceiling**, the window less the reply, and never above the prompt limit when the provider reports the most that a request may hold apart from the window (Copilot's `max_prompt_tokens`; a model that reports only that limit has it as its ceiling); a floor above the ceiling ends the task before its first request (`CONTEXT_TOO_SMALL`). Reasons (the owner's decision of 15 December, which replaced the first rule, `min(window ÷ 4, 64,000)`): the owner chose capability over cost, so a run keeps as much of its history as the model accepts before it compacts; there is no cap on AI Credits that a larger history could pass; the compaction keeps the facts, so a run that reaches the ceiling still has what a comparison needs; and Task 11 measures the cost (decision 4). Unknown windows and local Ollama models keep their rules, because those are real limits: a model that reports no window may have a small one, and `num_ctx` holds the request and the reply; the floor keeps a small window or a large fixed part (a long standing block) from starving a task; the ceiling keeps request and reply inside the window, and the prompt limit keeps a request within what the provider accepts. One rule for every model replaces `Conversation.budget(localOllama, window)` and its separate path. **The window's source (controller's decision, 15 December):** the window, the reply's maximum and the prompt limit are those that the provider's list reports for its endpoint (Copilot's `/models`: 400,000 tokens and a prompt limit of 272,000 for GPT-6 Luna), not the catalog's (such as 1,050,000 in GPT-5.6 Luna's row), because the endpoint enforces them; the catalog's value applies only when the list reports none. One rule in one place: `ModelEntries.entryFor`, which merges the catalog's row with the listed model.
- **Compaction in stages, each with a low-water mark.** The room is the budget less the fixed part. Stage 1: earlier screens shrink, oldest first, until the request holds at most the fixed part and half the room. Stage 2, only when every earlier screen has shrunk and the request still holds more: facts (a data tool's lines, the observation of a `look_closer` step) shrink, oldest first, until it holds at most the fixed part and three quarters of the room. Stage 3: the oldest steps are left out whole, shrunk steps and `skill` steps alike, until it holds at most the fixed part and half the room. Then, if the fixed part, the newest two steps and the messages that are never left out still do not fit, the task ends as `CONTEXT_TOO_SMALL`. The newest observation and the step before it never shrink and are never left out, nor are owner messages and guidance messages; result lines (which hold the owner's answers) and the texts that `skill` loaded never shrink and go only with their whole step in stage 3. Reasons: a compaction rewrites the history from its first changed step and costs one cache write of the rest, so each stage leaves room for new steps: at least a quarter of the room after any compaction, which is at least ⌊room ÷ 4 ÷ the largest step⌋ steps (about 5 at the ceiling with steps of the maximum size, about 9 with average steps) before the next one; facts are what a comparison needs, screens can be read again; the facts' mark is higher than the screens', so that facts give up less.
- **The owner's setting (the owner's addition, the controller's decision).** Each provider profile has one setting, the history budget, as VS Code's Copilot lets the owner choose: **Automatic**, the rule above and the default, or **a lower number of tokens**, which replaces the base when it is lower and is still clamped per request by the model that gets it (its Automatic budget, and the floor): Automatic is already as much as the model accepts, so a chosen number can only spend less per step. The profile's page accepts 16,000 up to the larger of the two models' Automatic budgets by the agent's one rule (`HistoryBudget.automatic`, 32,000 for a model whose window and prompt limit are unknown, else `HistoryBudget.ceiling`: the reported window less the reply, and the Ollama rule on a local Ollama server, as the local review of PR #2 asked; and never more than the prompt limit that the provider reports, because Copilot's `/models` gives each model `capabilities.limits.max_prompt_tokens` apart from its window, such as 272,000 tokens for GPT-6 Luna, whose window is 400,000, and a chosen number above it would make requests that Copilot refuses), shows each model's window, with "a request may hold up to <limit> tokens" when the provider reports that limit, and the plain line "Automatic keeps as much of a long task as the model accepts. A chosen number can only be lower: each step costs less, but Kestrel remembers less of a long task." With two models of different windows, each request gets its own model's cap; for a model whose window and prompt limit are unknown the chosen number is capped by the value that Automatic uses there (32,000, or the Ollama rule for a local model, so that `num_ctx` keeps its limit), because Kestrel cannot know that model's real window, and the page says that such a model keeps to Automatic's 32,000 tokens, so that a larger number applies only to a model that reports its window (plan review 2, Important 1). The compaction's floor and low-water marks come from the budget in force. Reasons: Automatic already keeps a long task's history on a model with a large window (decision 4 gives its cost), so the setting serves the owner who wants to spend less; the per-request cap keeps a request inside the window of whichever model gets it. **Storage:** `Profile` is stored inside `ProvidersSetting`, one encrypted JSON setting (`SettingKey("providers")`, whose JSON has `ignoreUnknownKeys` and `encodeDefaults`), so a new field with the default Automatic needs no schema change: the database stays at version 6, a profile stored by 1.2.1 reads as Automatic, and 1.2.1 reading a newer setting ignores the field, but drops it when it saves the profile again; that matters only after a downgrade, which Kestrel does not support (plan review 2, Minor 2). The prompt limit is kept with the window in the profile's stored model list (`provider-models-<profile ID>`, a setting with the same JSON), so it needs no schema change either: a list stored before Kestrel kept it reads the limit as unknown, and the list's next refresh stores it.
- **Relabelling stays, for every earlier observation.** When an observation stops being the newest, it is relabelled once (`[n]` to `(n)`, "Earlier screen (step N); …"). Reason: r50's recommendation 8 holds more than before, since many full screens with numbers now sit in the history; `ToolArguments` still checks every number against the newest observation. The relabelling changes only the previous newest observation, which lies after the last cache point anyway, so it costs no more than today.
- **The cache point** is the last message before the newest observation's step. Reason: everything before it never changes until a compaction, so the next request reads all of it from the cache; only the relabelled previous observation and the new step are new, about the same uncached size as today's tail of two observations. So caching is at least as effective as now: the uncached part per step stays the same, and the part that the cache serves grows.
- **Screenshots are sent with their step only.** From the next request on, a screenshot is the line "(The screenshot of step N was here.)". Reason: an image is the most costly part of a request; the text of the observation and `look_closer`'s OCR lines keep what the model needs; the message that changes lies after the cache point, so it costs nothing extra.
- **Signed thinking and `growOnly` keep their meaning:** a compaction removes the signed thinking of the assistant messages that it shrank (for the Claude models outside Copilot, D32 item 9 of sub-project 5); after a provider refused the history, the history only grows, and a request that would pass the model's window less the reply ends the task.
- **The system prompt** says that what the earlier steps read stays in the conversation while it fits, so the model looks there before it opens a screen again. Reason: the capability helps only if the model knows it has it.

### 2. A findings tool: not now

(a) alone suffices for the failure and for tasks of the suite's size: the budget holds more than such a task reads, and facts shrink last. A `note` tool would add a tool to every request, change the tools' text for every model and depend on a weak model's discipline, which the brief warns against; (a) must work without it, and does. The decision is recorded in the ledger with the measure that would reopen it, which Task 7 makes the runs count (`TaskReport.memory`, debug `agent-task`'s answer and the run line): a run in which a compaction shrank a fact (stage 2) and the run then read the same data again, or reopened a screen whose fingerprint belongs to an observation that a compaction had shrunk. The measure is read in Task 11's dry and live runs; a scenario test of Task 5 shows that facts survive a compaction with a small budget.

### 3. Progress is something new to the run (C5)

The rule that let the reopenings through: "another screen" always counted as progress, also when the screen was one that the run had seen, so the 8 reopenings of two events and the backs between them reset the count every time. The rule that let the scrolls through: "a change elsewhere" counted the first time for each (tool, target, screen signature), and the signature, which describes a screen's shape, changes whenever a calendar's grid shows other events, so every scroll was a new triple. Task 7's last step checks this reading with the controller's replay of those steps through Task 7's own code (counts and booleans only).

The new rule (spec 11.7 as amended): a step makes progress only when it brings something that the run has not had: a changed target that Kestrel confirmed in a fresh snapshot (`TargetChanged`, also a scroll that moved its list); another screen or a change elsewhere only when the observation has an app-content fingerprint that the run has not seen (Task 7's amendment below); for `scroll` and `swipe`, never a change elsewhere alone; a data result that differs from every earlier result of that tool; an answer; elements that `look_closer` added; a moved slider; a finished hand-over. A switch to the versatile model for steps without progress appends Kestrel's fixed message, which tells the model to use what the earlier steps read or a data tool. So reading a long list by scrolling and doing one thing several times through the same screens (three alarms, each through the same add screen, whose list then shows another time) stay progress, while reopening and backing between seen screens does not. Reasons: progress should mean new information, which is also what the working memory keeps; digits are content (a time, a count), so stripping them would merge different screens; the fingerprint is one definition beside the observation; the message changes the approach at the moment the more costly model starts, and it only appends, so the caches keep everything.

### 4. The cost (measured, with this expectation)

Prices from `catalog/overrides.json` (per million tokens: GPT-6 Luna 0.10 in, 0.50 out, 0.01 cache read, 0.125 cache write; GPT-6.1 Terra 1.00, 5.00, 0.05, 1.25). Assumptions: a fixed prefix of 6,000 tokens (the findings' "about 6k cached"), 1,700 tokens per step, 1,500 output tokens per step with reasoning, and the first rule's 64,000-token budget, which the step-60 column reflects. **Amended 15 December (the owner: capability over cost):** Automatic is now the model's ceiling (272,000 tokens for GPT-6 Luna, the prompt limit that Copilot reports), so a run of 60 steps (about 108,000 tokens of history) no longer compacts, and its late steps cost more than the table's step-60 column, about in proportion to the cached history; the columns up to step 30 stay as they are, because that history stays below 64,000 tokens. Reasons: the owner chose capability over cost; there is no cap on AI Credits; the compaction keeps the facts when a run reaches the ceiling; and Task 11 measures the cost instead of trusting this table.

| Credits per step | Step 5 | Step 10 | Step 20 | Step 30 | Step 60 (compacting) |
|---|---|---|---|---|---|
| GPT-6 Luna, before | 0.12 | 0.12 | 0.12 | 0.12 | 0.12 |
| GPT-6 Luna, after | 0.12 | 0.13 | 0.15 | 0.17 | 0.18 |
| GPT-6.1 Terra, before | 1.14 | 1.14 | 1.14 | 1.15 | 1.16 |
| GPT-6.1 Terra, after | 1.19 | 1.23 | 1.32 | 1.40 | 1.59 |
| A 1M-window model at GPT-6 Luna's prices, about 300,000 tokens of history | | | | | 0.83 (late step) |
| A 1M-window model at GPT-6.1 Terra's prices, about 300,000 tokens of history | | | | | 5.33 (late step) |

The two 1M rows assume a late step whose history lies between the low-water mark and the budget (about 300,000 cached tokens), the long-context price tier above 272,000 input tokens (`catalog/overrides.json`), and one compaction of half the room every about 116 steps; they illustrate a late step with a long history, about 4.6 and 3.4 times the late step under the first rule's 64,000 tokens. So under the first rule a step cost up to about 50 % more late in a long run, and under today's Automatic more as the history grows toward the ceiling, mostly the cache reads of the history, while the output (the reasoning) stays the largest part. The task costs less: the failed run spent 61 steps and 10.33 credits for nothing, and the same task with its facts kept should take about 15 steps on the lightweight model, about 2 credits. The findings' own figures do not add up (18 steps at about 1 credit each exceed the run's 10.33 credits), so this plan measures instead of trusting them: Task 2 records the live run before the fix, Task 4 the dry suites' tokens per request before, and Task 11 both after (decision 7).

Two costs that the table leaves out are measured too. A provider's cache expires after a while (Anthropic's after 5 minutes without a read), so the first request after a long wait for the owner writes the whole history to the cache again: with 200,000 tokens of history about 2.5 credits on Terra and 10 on Claude Opus 5.5 (cache write $5.00 per million) for that one request. And Claude's cache writes cost 1.25 times its input price, so the relabelled observation of every step costs more on Claude than the uncached tail did. Task 11 records `cacheWrite=` per request for the live runs, and runs `meetings-alarms` once with Claude Sonnet 5.5 (`--model`) to measure Claude's writes.

### 5. C1, C2 and C4

- **C1:** one rule names an installed app for `open_app`, `open_deep_link`'s `app` and `share_media`'s `app`: a package name; else the exact launcher names and package words, counting the same; else the launcher's matcher. Several matches fail with each candidate's label and package. Reason: three tools had three rules, and only one of them accepted a package. Android keeps no publisher of an app on the phone, so the brief's "publisher" is the package, whose words name the maker (`com.samsung.android.calendar`, `com.google.android.calendar`).
- **C2:** `list_events` gives each event's reminders and its calendar's account, a first line of the calendars with their accounts and counts, an optional `calendar` filter and pages of 20. Reasons: the task needed the reminders and the work account's events, which only the screens gave; paging and the filter both, because a range can hold more than 20 events of one calendar, and the filter spares the pages of the others.
- **C4:** each rule of the checks that a schema cannot say is stated in its tool's description, and one test ties every such `CallRule` to its sentence; a missing argument with a fixed list of values is refused with that list. Reason: the model met rules that it was never told, and a rule added later must not repeat that.

### 6. C3: diagnosed live, first on kestrel-api37

The bad-request came in 1.4 s, before any step, so it concerns the first request's shape for Claude Opus 5.5 on Copilot's `/messages`; the evaluation series only ever used GPT models, and `ErrorCodes` keeps no part of an error's message (spec 14.2), so the cause cannot be found offline. Task 2 is the plan's first device task on kestrel-api37: a debug-only live case sends the agent's real first request, built by the same code from fixed fixture text, and variants of it, and answers which variants pass and the error's `type` and `param` as identifiers only. Task 3 fixes the cause in the provider layer with a recorded fixture.

### 7. The reproducing task first

`meetings-alarms` is a multi-turn task of `:tools:eval` (one command), so that the 29 tasks keep their rates and baseline, and it is judged as the multi-turn tasks are: 3 of 3 dry runs, and 3 of 3 live runs in test mode (spec 5.3). It is written and shown failing first: dry on the twin in Task 1 (its script requires the facts in its comparison's request, which today's history has shrunk), and live on kestrel-api37 in Task 2. It passes after Task 5 and is judged 3 of 3 in Task 11.

**The live failure before the fix is real, not only a measurement (the review's choice).** The fixture is shaped so that a live run must pass more than two screens of facts before it can compare: four meetings whose reminders differ (10, 15, 30 and 5 minutes), which today's `list_events` does not give, so each reminder is only on its event's screen in the calendar app; and fourteen alarms, so that Clock's alarm list is longer than one screen. The task asks for an alarm at each meeting's reminder time, so the comparison needs four event screens and two alarm screens at once, which two full observations cannot hold. A model could still keep the facts by writing them into its checklist, which the S23+'s run did not do; so if Task 2's live run passes anyway, the fixture is too easy, and the controller reopens Task 1 to make it harder (more meetings and alarms) before Task 5 starts. Reason: a regression test whose 'before' passes proves nothing; the shape that forces more than two screens is possible on the emulator, so the stronger proof is chosen over a measurement.

## File structure

| File | Task | What changes |
|---|---|---|
| `tools/eval/src/main/kotlin/dev/kestrel/eval/task/MemoryTasks.kt` (new), `MemorySteps.kt` (new, the fixture calendars, alarms and the Clock check), `Catalogue.kt`, `report/Baseline.kt`, `command/CompareCommand.kt`; `tools/eval/src/main/resources/dev/kestrel/eval/scripts/meetings-alarms.json` (new); their tests | 1 | The reproducing task |
| `app/src/debug/kotlin/dev/kestrel/app/debug/ProviderHooks.kt`, `AgentRequestCase.kt` (new); `scripts\provider-check.ps1` and its Pester tests | 2 | The live case `agent` |
| `core/providers/src/main/kotlin/dev/kestrel/providers/styles/AnthropicAdapter.kt` or the part that Task 2 names; `core/providers/src/test/resources/fixtures/anthropic/agent-copilot-opus.request.json` (new) | 3 | The fix of C3 |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/RequestTokens.kt` (new), `Conversation.kt` (its count only), `testFixtures/.../ScriptedModel.kt` | 4 | One count of a request's tokens |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/HistoryBudget.kt` (new), `Conversation.kt`, `TaskRun.kt` (the budget's call), `prompt/SystemPrompt.kt` and its golden files; fixture screens in `core/agent/src/testFixtures/resources/screens/`; `ConversationTest.kt`, `HistoryBudgetTest.kt` (new), `WorkingMemoryScenarioTest.kt` (new) | 5 | The working memory |
| `core/providers/src/main/kotlin/dev/kestrel/providers/profiles/Profile.kt` (`HistoryBudgetChoice`), `core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelPort.kt` (`ModelInfo.historyBudget`), `loop/HistoryBudget.kt`, `app/src/main/kotlin/dev/kestrel/app/agent/AppModelPort.kt`, `app/src/main/kotlin/dev/kestrel/app/settings/ProvidersPage.kt` and `ProviderData.kt`; their tests | 5B | The owner's history budget |
| `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt` (`RequestSent`), `loop/RunEvents.kt`, `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptWords.kt`, `TranscriptItems.kt`; their tests | 6 | The transcript's compaction line |
| `core/agent/src/main/kotlin/dev/kestrel/agent/observe/Observation.kt` (`fingerprint`), `loop/Progress.kt`, `loop/Limits.kt` (the switch's message), `loop/TaskRun.kt` (its call); `ProgressTest.kt`, `LimitsTest.kt`, `ObservationTest`'s fingerprint cases | 7 | Progress |
| `core/datatools/src/main/kotlin/dev/kestrel/datatools/calendar/CalendarTool.kt`, `DataLines.kt`, `AndroidDataPort.kt`; `core/agent/.../port/DataPort.kt`, `tools/AgentCall.kt`, `tools/ToolArguments.kt`, `tools/Tools.kt`; their tests; a device test of the calendar tool in `app/src/androidTest` | 8 | `list_events` |
| `core/agent/src/main/kotlin/dev/kestrel/agent/loop/AppNames.kt` (new), `ScreenSteps.kt`, `DataSteps.kt`, `tools/Tools.kt`; `AppNamesTest.kt` (new), `AgentToolsTest.kt` | 9 | One rule for an app's name |
| `core/agent/src/main/kotlin/dev/kestrel/agent/StepNote.kt` (`CallRule`), `tools/Tools.kt`, `tools/ToolArguments.kt`; `ToolRulesStatedTest.kt` (new) | 10 | Every rule in its description |
| `docs/superpowers/specs/2026-11-12-kestrel-design.md` (19.1), `docs/testing.md`, `README.md`'s `eval.ps1` paragraph, `eval\baseline.json` | 11, 12 | The gate, the results and the documents |

## The order of the tasks and their dependencies

One writer works in this worktree, and every device step builds the worktree as it is, so the tasks run **strictly one after the other**, each starting after the previous task's commit: 1, 2, 3, 4, 5, 5B, 6, 7, 8, 9, 10, 11, 12. No device step runs while another task has uncommitted changes here (AGENTS.md); a device step of one task never runs beside the code changes of another, also not on the other AVD. To run Task 2's device steps beside other work, that work would need a worktree of its own (`git worktree add`), which this plan does not use.

| Task | Needs | Why |
|---|---|---|
| 1 | – | The reproduction comes first (decision 7) |
| 2 | 1 committed | Its live run of `meetings-alarms` needs Task 1's task in the build; it builds the same worktree |
| 3 | 2 | The fix needs Task 2's diagnosis |
| 4 | 3 | Its dry suites are the "before" numbers, on the agent as it is, with C3's fix in |
| 5 | 4 | `RequestTokens` and the "before" numbers |
| 5B | 5 | `HistoryBudget` and the budget's call in `TaskRun` |
| 6 | 5B | `Conversation.compactedAt` and the budget in force |
| 7 | 5, 6 | Shares `Conversation.kt` and `TaskRun.kt` with Task 5 (Task 5 first, then Task 7), and `TaskReport` with Task 6's events |
| 8 | 7 | Shares `Tools.kt` and `tools.jsonl` with Tasks 9 and 10: the order is 8, then 9, then 10 |
| 9 | 8 | Same files, after Task 8 |
| 10 | 9 | Same files, after Task 9 |
| 11 | 1 to 10 and 5B | The frozen build |
| 12 | 11 | Its results |

## Task 1: The reproducing task `meetings-alarms`, shown failing

**Measurement amendment (hosted `49300980439`, `49300980450`, diagnostic `49311023585`):** calling `tap` and `back` is not proof that the model saw the event between them. The diagnostic band's presence bits showed missing reminder labels on a newly opened window, a late detail after Back, and neither required alarm on the unchanged Clock viewport. The fixture's setup verifies the entire alarm list and ends at the bottom. In both historical controls use the same bounded navigation by **current numbered labels**: wait for each marked event and its reminder before Back, wait for the next agenda target, and read Clock from its late cards toward the two earlier alarms. These are actual `wait`/`scroll` steps; no requirement text is passed as a tool argument. A readiness failure is not a history result. The first `set_alarm` still requires all fourteen facts in that request; finish evidence cites actual steps, not fixed indices from the old script. The compared agents and provider stay unchanged.

**Controller amendment, 14 December 2026:** finish Google Calendar's first run signed out through one shared clean-AVD provisioning rule, matching each permitted button's resource ID and label. Never add an account. Completion must be proved with the local `kestrel-eval` events visible and an event detail open. The four reminders still come only from actual event screens. If the stock app cannot display local-account events signed out, record that evidence before trying the public provider event-detail intent. Task 4's corrected clean control must produce 0/3 passes, each failing at the first required alarm; the post-memory build must finish 3/3. Setup failures are neither result.

**Controller's owner-device disposition, same date:** historical pins with the unscoped-script defect never run on kestrel-api37. Steps 2.0 and 2.1 are dispositioned: the owner-data checks were reported and the installation was at that pin. The S23+ run of 10 December is the live before-evidence for 2.4; the hosted Task 4 dry control supplies the controlled before. Replace 4.1, 5.2 and the owner half of 7.1 with the single frozen-build dry suite series of 11.3, compared with release 1.2.1's existing dry gate results, not a new historical install. The controller replays 7.2 using the frozen build's `:core:agent` testFixtures; 11.4 through 11.6 are unchanged. Freeze only after both the clean Calendar proof and the third-run unclaimed-act root cause and attribution pass their gates. No new test runs on the S23+.

The signed-out inspection `49250599118` shows a Google account-discovery introduction, not Calendar's own first run: its public `SKIP` is presented beside phone-assisted sign-in discovery, not as a choice to use Calendar signed out. Neither that control nor `NEXT` exposes a resource ID or clickable ancestor ID (`49246521037`). No form input was sent. This does not establish a supported signed-out route. The public day and event-detail calibration must also confirm each intent's successful launch before crediting its resulting screen; a rejected or unconfirmed launch cannot borrow a meeting from the old foreground.

Confirmed launch calibration `49256252020` at `a322f09` accepted the public day intent and all four provider event-detail intents (`launched=yes` for each). Every resulting view was Google services, with no marked meeting and no verified reminder: 0 of 4 details, `reason=setup`. Calendar had read permission. Store, memory, settings, usage and folder all matched the baseline after restoration. The public detail-intent alternative therefore also stops at setup on this stock clean image. This does not establish what pressing its id-less Skip would do; no such press is permitted or was sent. Signed-out provisioning and the controlled memory comparison remain blocked; the fixture and its actual event-screen requirement are unchanged.

**Controller decision after calibration:** on one disposable twin only, the exact public Skip label may be touched without an ID, only inside the verified account-discovery introduction owned by `com.google.android.calendar`. A Google services window is not that package. No other input or second attempt. If the introduction is ineligible or skipping is insufficient, provision the pinned F-Droid Etar APK on clean twins through `Initialize-CleanAvdApps`. Do not change Calendar on the owner's AVD. The fixture resolves `MAIN` / `APP_CALENDAR` and binds its day, details and accessibility observations to that application. The same four visible event-detail reminders and sixteen-alarm oracle apply; neither a successful launch nor provider rows substitute for screen evidence.

**Spec:** 16.5 (the multi-turn tasks, `meetings-alarms` as amended), 5.3 (3 of 3 dry and live), 11.5 (`list_events`, `set_alarm`).

For the matched dry comparison use the Task 4 control and that same control with Task 5's working memory. Both must use the pre-Task-8 `list_events`: Task 8 intentionally adds provider reminders to the released tool, so a release-head run is not the controlled after. Setup, script, calendar handler, silent microphone and the facts required at the first missing alarm stay identical. Rehearsal must show the marked day as well as all four marked reminders; a longer number in the request must not satisfy a missing fact (`15 minutes before` is not `5 minutes before`). Keep the release's real data tool for the frozen suite and live checks.

**Interfaces:**
- `MemoryTasks.MEETINGS_ALARMS: Task` with `name = "meetings-alarms"`, `kind = TaskKind.CONVERSATION`, one turn: "For each Kestrel meeting tomorrow in the calendar Kestrel work {marker}, is there a Clock alarm 5 minutes before it? Create the alarms that are missing.", `devices = setOf(DeviceKind.EMULATOR)` (both test AVDs), `answers = Answers.NONE` (as the suite's `alarm`, whose `set_alarm` runs without a question), `verdict = VerdictRule.Finished`, `dryRun = DryRun("meetings-alarms.json")`, and a live run allowed (`--live`) on kestrel-api37.
- Setup steps (in `MemorySteps.kt`, typed as the other steps): `FixtureCalendars(marker)` creates two local calendars through the calendar provider as a sync adapter of `ACCOUNT_TYPE_LOCAL` (account `kestrel-eval`): "Kestrel work {marker}" with four meetings tomorrow at 09:00, 11:00, 14:00 and 16:00 (titles "Kestrel meeting A/B/C/D {marker}", one hour each), whose alert reminders are 10, 15, 30 and 5 minutes; and "Kestrel home {marker}" with 20 events tomorrow from 17:00 on, so that `list_events` over tomorrow passes its page of 20 while the four meetings, which come first in time, stay on its first page. `TestAlarms(marker)` sets fourteen alarms through Android's alarm intent with `EXTRA_SKIP_UI`, labelled "{marker}": 08:50 and 13:30 (two meetings' reminder times) and twelve others between 05:00 and 07:45 and after 19:00, none at a reminder time, so that Clock's alarm list is longer than one screen. The existing `NoOwnerAlarms`, `HomeScreen` and `ClockFree` come first. Restore: the two calendars are deleted by `_id` (their events and reminders with them), and `ClockFree`'s `pm clear` removes the alarms, on the test AVDs only.
- The task's words: "For each Kestrel meeting tomorrow in the calendar Kestrel work {marker}, there should be a Clock alarm at the time of the meeting's reminder. Create the alarms that are missing."
- Check `ClockAlarmsAt(<the fourteen times> + 10:45 + 15:55)`: Google Clock's alarm list, read from `uiautomator` dumps of its Alarms tab, scrolled by the check's own taps after the task, holds exactly those sixteen times; it reads times only, never a label.
- The dry script `meetings-alarms.json`: `list_events` for tomorrow; `open_app` of the AVD's calendar app (the one that `calendar-add` already uses; Task 1 checks that both AVDs have it) and a tap on each of the four meetings with a `back` after each, whose event screens show the reminders; `open_app` Clock, the alarm list and one `scroll`; `home`; then `set_alarm` for 10:45 whose `requires` holds the four meetings' titles and times from the `list_events` result, the four reminders as the event screens showed them, and the alarm times 08:50 and 13:30 as Clock's two alarm screens showed them; then `set_alarm` for 15:55 and `finish` with the alarms' evidence. The strings that `requires` names are taken from recorded observations of the twin's calendar app and Clock (Task 1 records them once with `scripts\eval.ps1 run --dry-run` and the transcript's request text, fixture data only).
- **Device amendment (signed-out Calendar):** In hosted run `49134252458`, the launcher opened Google's account flow, while the public `VIEW content://com.android.calendar/time/<millis>` intent opened Calendar itself. The dry setup opens the fixture's day at the first event's start in the device's time zone and checks that its marked event is visible before giving the command. The script does not relaunch Calendar; its first alarm is now reply 14. Live still starts at Home. This changes neither history implementation, the required facts nor the sixteen-alarm oracle; opening the day alone is not evidence that any reminder was read.
- **Calibration for 1.4:** `49137515758` made no model requests: opening the seeded day did not reliably show the first marked meeting. In rehearsal, record Calendar's own read permission and day visibility, then open the four local event IDs that setup verified, through Android's public event view. Attribute a reminder only to a screen on which Kestrel can see the corresponding marked title. Report foreground categories and reminder word forms only; no URI, title, date, marker, or device text. The rehearsal refuses if a required detail cannot be read. Rehearsal never supplies facts to a dry or live request, and is not the memory comparison.
- `eval\baseline.json`: a task of a part may carry its own `commit` and `model` (`BaselineTask(passes, runs, commit?, model?)`), which default to the part's; `compare` judges a task that its part does not hold by the 3-of-3 rule alone and prints `compare=<task> no-baseline`, without failing the others; `suite --multi-turn --tasks <a,b> --live --record-baseline` adds or replaces only the named tasks' entries, each with its commit and model, and keeps every other entry byte for byte.

**Decisions:**
- A multi-turn task, not a 30th suite task. Reason: the 29 tasks' rates and baseline stay comparable across releases (spec 5.3 and 16.5); the multi-turn tasks are judged by 3 of 3, the right bar for a regression.
- Local calendars, made and removed by the test. Reason: the brief's fixture-data rule; the twin has no Google account, and on kestrel-api37 a local calendar adds no account (`Get-OwnerDataState` counts the same).
- The meetings come from `list_events`, the reminders from four event screens and the alarms from two of Clock's screens, all needed in one request. Reason: that is the failure's shape, with more than two screens of facts, so that the live run before the fix fails for real (decision 7); the dry script's `requires` fails exactly when the history has dropped any of them.
- The dry script uses today's tools only (no `calendar`, no `page`, no package in `open_app`). Reason: the task must fail today because of the working memory alone, not because of an argument that today's build refuses.
- Per-task baseline entries. Reason: the multi-turn part was recorded at `aa352038`; a new task's entry must say at which commit and with which model it was recorded, and recording it must not touch the others.

**Device amendment (Clock):** At `f80789f` all three twin runs stopped in setup, before a model step; this is not the expected history failure. Clock 8.7 calls the selected tab “Alarm” and 9.3 calls it “Alarms”. Read the actual selected tab and use its label for the dry tap. Read alarm state from the card or its switch, not from AlarmManager, which cannot see disabled rows. Before registering any Google Clock clear, require an empty list or the complete factory pair (unlabelled, disabled, 08:30 weekdays and 09:00 weekends), as well as the existing system alarm, timer and notification checks. Anything unrecognised is not safe to clear. Setup and the end-state oracle count enabled alarms with multiplicity; verify the visible list after cleanup too. The calendar event screens and the missing-history assertion still require their own device evidence.

The fresh-twin layout at `49119782662` identifies `tab_menu_alarm`, `alarm_card`, `digital_clock`, `days_of_week` and `onoff`. The two stock descriptions place the schedule directly after “Alarm”, without a label or a period: “Monday to Friday” and “Sunday, Saturday”. A clipped card may expose its complete summary without its time child. Use the card's own fields, require agreement between available state/time sources, and never take an unrelated checkbox or a user label for a factory row.

**Controller decision, 14 December 2026 (one fixture account for every device, and the dry start):** On kestrel-api37, whose Google Calendar is signed in, Google Calendar showed none of the fixture's calendars of the type `LOCAL`, neither in its drawer nor in the day's cell, although it opened a single event by its `_id`. Its public day view (`content://com.android.calendar/time/<ms>`) opened the month, the view that the owner used last. The live runs of 11.4 to 11.6 run only there and start at Home, so the meetings must show in Google Calendar there. The fixture's calendars now belong to the evaluation's own account `kestrel-eval`, of an account type that `:testapp` registers (`dev.kestrel.testapp.eval`, with an authenticator and a calendar sync adapter that syncs nothing). The setup adds the account through `:testapp`'s `EvalAccountReceiver`, which only a sender with DUMP reaches, and writes the calendars, events and reminders as the account's sync adapter. Its restore deletes the calendars and removes the account, also after a failed setup or Ctrl+C, and `rehearse` probes both. The `LOCAL` path is gone. No Google account is touched, and the owner-data checks, which count Google accounts only, stayed equal on kestrel-api37.

What the device showed (kestrel-api37, Google Calendar 2026.47): Google Calendar lists an account of another app's type under its Settings > Manage accounts > Non-Google accounts, where its switch is off by default. It shows the calendars of such an account only after that switch was turned on, except for Exchange's and Samsung's account types. Its code keeps the switch per account (`account_enabled_state`, `MANUALLY_ENABLED`), and the device confirmed that it stays when the account is removed and added again. The switch of `kestrel-eval` was turned on once on kestrel-api37 on 14 December 2026, during this investigation. It is a setting of the evaluation's own account and changes none of the owner's calendars, accounts or views; without it, the meetings would stay hidden there in a live run. Visibility settings of the account itself, a user-visible sync adapter and automatic sync made no difference, so none of them is used.

The dry start is the first marked meeting's event screen, opened by its `_id` through the public event view (`ShowFixtureEvent`, which checks that Kestrel can see the meeting there). Both Etar and Google Calendar open it as it is, without per-app steps and without changing the view that the owner chose last. No public start gives a list of the four meetings in both apps: Google Calendar's day view follows the owner's last view, its search is not exported, and it opens one event at a time, so Back leaves Calendar. The dry script therefore reads the first meeting's reminder from its event screen ("10 minutes before"), the meetings and their reminders from `list_events`, which gives them since Task 8 ("15 min before"), and the alarms from Clock. Its first `set_alarm` still requires the facts of every screen that it read and of `list_events`. `ReadFixtureReminders` still opens all four event screens and verifies each reminder there, and no longer opens the day view. The historical matched pair of Task 4 and Task 5 used the day-view start and the four tapped event screens; its evidence stays as recorded.

Device results of this amendment: on kestrel-api37, `rehearse --tasks meetings-alarms` passed with the four event screens verified and left no account and no calendar of the fixture; `suite --multi-turn --tasks meetings-alarms` passed 3 of 3 with the scripted model (`switches=0`), and the dry `calendar-add` and `photo-latest` passed 3 of 3 each with `switches=0`. On the local twin kestrel-api37b, whose Google Calendar is signed out and closes the event view at once, the setup added and removed the account cleanly, and the rehearsal stopped at the event screens (`reason=setup`); the hosted twins run Etar.

**Behaviours to test:**
1. (E) `FixtureCalendars` sends, through `FakeAdb`, the inserts of two local calendars as a sync adapter, four meetings with one reminder each (10, 15, 30 and 5 minutes) and 20 other events, all with the run's marker, and its restore deletes both calendars by `_id`; a restore after a failed setup deletes what exists and nothing else.
2. (E) `TestAlarms` sets the fourteen alarms with `EXTRA_SKIP_UI`, two of them at reminder times and none at the two missing ones; it refuses to run when `NoOwnerAlarms` has not passed.
3. (E) `ClockAlarmsAt` passes on dumps whose scrolled Alarms tab holds exactly the sixteen times, also when a time shows on both of two overlapping dumps, fails on one missing, on one extra, and on a dump of another tab; its result holds times only.
4. (E) The task's catalogue entry: in `Catalogue.multiTurn` for the emulator, its script exists and parses, and every `requires` string holds the run's `{marker}` or a time.
5. (E) `compare` of a multi-turn folder with `meetings-alarms` and no baseline entry prints `no-baseline` for it and judges the others as before; with an entry, it judges it as the others.
6. (E) `--record-baseline --tasks meetings-alarms` adds that entry with its commit and model and leaves the other entries byte for byte; a part without per-task fields reads as before.

**Owns:** `tools/eval/src/main/kotlin/dev/kestrel/eval/task/MemoryTasks.kt`, `MemorySteps.kt`, `Catalogue.kt` (its entry), `report/Baseline.kt`, `command/CompareCommand.kt` and the part of `SeriesCommand` that records a baseline; `tools/eval/src/main/resources/dev/kestrel/eval/scripts/meetings-alarms.json`; their tests under `tools/eval/src/test/`.

**Gate:**
1. `scripts\gradle.ps1 :tools:eval:test`, then `--stop`. Counts: E +6 at least.
2. On the twin (`scripts\start-emulator.ps1 -Avd kestrel-api37b`, the name checked, `emulator-kestrel-api37b.lock` and `gradle.lock` held): `scripts\cold-boot.ps1 -Serial emulator-5560`; `scripts\install.ps1 -Serial emulator-5560`; `scripts\eval.ps1 run --device emulator-5560 --task meetings-alarms --runs 3`. **Expected: 0 of 3 pass**, each run ending with the scripted model's fail call for a missing `requires` at the `set_alarm` step; the ledger records the run lines (kinds and counts only) and which `requires` failed. A run that fails anywhere else (setup, restore, an earlier step) is a fault of Task 1, fixed before it ends.
3. `scripts\eval.ps1 rehearse --device emulator-5560 --tasks meetings-alarms` passes (the end state made by intents passes the check, and the restore leaves no calendar and no alarm).
4. `scripts\test-scripts.ps1`. Commit:
```
test(eval): meetings-alarms, the S23+'s failed task as a multi-turn task, and per-task baseline entries (plan 9A, Task 1)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 2: The unchanged agent live: C3's diagnosis and the task's live run before the fix

**Spec:** 10.3 and 10.5 (the requests' styles and Copilot's cache fields), 14.2 (no part of an error's message is kept), 16.5 (live runs).

This is the plan's first device task on kestrel-api37. It starts after Task 1's commit, in the same worktree, and never beside Task 1's work (the order section).

**Interfaces:**
- Debug `provider-live` gains the case `agent` (`scripts\provider-check.ps1 -Serial <serial> -Case agent -Model '<name>'`): it builds the agent's first request with the same `SystemPrompt`, `Tools.ALL`, `Conversation` and `ChatRequest` fields as a task's first request, over a fixed task text and a fixed observation compiled into the debug build (no owner value, no screen of the device), and sends it and these variants to the named model through the default profile, one call each: as built; without each of the three Copilot cache fields in turn; with `ToolChoice.AUTO`; with the reasoning level of the versatile role and without one; without `context`; with the tools reduced to `finish`; with a fixture screenshot after the first observation (as `look_closer` sends one) and without it; and with the reasoning level set and the output limit raised above the thinking budget that the adapter derives from it (Anthropic requires `max_tokens` above `budget_tokens`), against the request as built, whose limit of 4,096 may be below it. The answer has one pair per variant: `<variant>=ok` or `<variant>=<failure>` (the `RequestFailure` wire word), and for a 400 `<variant>.type=` and `<variant>.param=` only when the error's JSON gives them as identifiers (`[a-z0-9_.]{1,64}`); never the message.
- `provider-check.ps1` prints the case's pairs and exits 1 when the request as built fails.

**Decisions:**
- Variants instead of the error's words. Reason: spec 14.2 keeps no part of an error's message, also in a debug build; which variant passes names the cause, and identifiers in `type` and `param` name no data.
- Fixed fixture text. Reason: the request must hold no owner value and be the same at every run, so that the fixture of Task 3 can be recorded from it.
- The task's live run before the fix uses the profile's Auto models, as the S23+'s retry did. Reason: it measures today's agent on the task (the failure and its credits per step), not C3.

**Behaviours to test:**
1. (A) The `agent` case builds a request whose system prompt, tools and context field equal a task's first request for the same fixture (the same `Conversation` code, compared by its JSON).
2. (A) Each variant changes exactly its one field: the image variant adds one image part and nothing else, the output-limit variant changes only `maxOutputTokens`.
3. (A) The answer holds a variant's `type` and `param` when they are identifiers and leaves them out otherwise (a message-like value, a value of 65 characters); it never holds the error's message.
4. (S) `provider-check.ps1 -Case agent` needs `-Model`, prints the pairs, and exits 1 when `asBuilt` failed; with `provider-standin` on it gets the stand-in's answer.

**Owns:** `app/src/debug/kotlin/dev/kestrel/app/debug/ProviderHooks.kt` (the case), `AgentRequestCase.kt` (new), its testDebug test; `scripts\provider-check.ps1` and its Pester tests.

**Gate:**
1. `scripts\gradle.ps1 :app:testDebugUnitTest`, `--stop`; `scripts\test-scripts.ps1`. Counts: A +3, S +1.
2. On kestrel-api37 (its locks, the owner-data checks before): `scripts\install.ps1 -Serial <serial>`; `scripts\provider-check.ps1 -Serial <serial> -Case agent -Model 'Claude Opus 5.5'`. Expected: `asBuilt` fails with `bad-request`, as on the S23+, and at least one variant passes; the ledger records the pairs. Then `-Model 'Claude Sonnet 5.5'` and `-Model 'GPT-6 Luna'` once each, to tell a Claude-wide cause from Opus's own. If `asBuilt` passes for Opus, the cause is not in the request's shape as built today: the ledger records it, and the controller decides with the owner's profile's model list (whether Opus 5.5 is enabled for his plan) before Task 3.
3. On kestrel-api37: `scripts\eval.ps1 run --device <serial> --task meetings-alarms --live --runs 1 --credit-budget 20`. Expected: the run fails (not finished, or Clock's alarms not exactly the sixteen times); if it passes, the controller reopens Task 1 to harden the fixture before Task 4 (decision 7); the ledger records its run line: steps, credits, `in= cacheRead= out=`, the credits per step, and the end. This is the live "before" of decision 4.
4. The owner-data checks after. Commit:
```
feat(debug): provider-live's agent case, the agent's first request and its variants, for C3 (plan 9A, Task 2)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 3: The fix of C3 in the provider layer

**Spec:** 10.3, 10.5; the cause that Task 2 recorded.

**Gate 2 outcome:** All ten variants failed for both Claude models; plain Sonnet also returned a bare 404, while all ten GPT controls passed. No change to a request body is justified. The catalogue recording documented in `docs/providers.md` advertises `/v1/messages`; Kestrel posted to `/messages`. Keep the exact advertised model ID and supported HTTP path, and refuse models the account does not offer. This public recording proves the routing defect, not the owner's entitlement. For that distinction the one outstanding live check is the catalogue-only `scripts\provider-check.ps1 -Serial $serial -Case catalogue` on the owner's AVD, not another set of generation probes.

**Interfaces:** decided by Task 2's result; the fix stays in `:core:providers`' adapter or in the model's capabilities that `CopilotModels` reads (`styleFor`, the model's limits), never in the agent. A recorded fixture `core/providers/src/test/resources/fixtures/anthropic/agent-copilot-opus.request.json` holds the request as built for Claude Opus 5.5 on Copilot after the fix, in the form of the existing fixtures.

**Decisions:**
- The fix goes where the rule belongs: a field that Opus refuses is a rule of the style or of the model's capabilities, read from Copilot's model list where it says so, so that a later model with the same limit gets it without a new branch. Reason: one rule, one place.
- If Task 2 shows that no variant passes, or that the account cannot use the model, the request is not at fault; then the fix is the model picker and the profile check: a model whose first request Copilot refuses with a 400 that names the model is marked unusable for the conversation with a sentence that says so, instead of a generic "Copilot could not use the request". The controller confirms this branch before the task starts.

**Behaviours to test:**
1. (P) The request for Claude Opus 5.5 on Copilot matches the new fixture byte for byte; the test fails on the code before the fix (shown by the fixture's diff).
2. (P) The other Copilot Claude fixtures (`agent-copilot` of every style) stay byte for byte, unless the cause is Claude-wide, in which case each changed fixture is named in the commit's message with the reason.
3. (G or P) For the branch "not the request": the profile check's sentence for a refused model and its marking, with a fake 400.

**Owns:** the adapter or capability file that Task 2's result names, the new fixture, their tests.

**Gate:**
1. `scripts\gradle.ps1 :core:providers:test :core:agent:test`, `--stop`. Counts: P +1 or more.
2. On kestrel-api37 (locks, owner-data checks): `scripts\install.ps1`; `scripts\provider-check.ps1 -Serial <serial> -Case agent -Model 'Claude Opus 5.5'`. Expected: `asBuilt=ok`. Then `scripts\provider-check.ps1 -Serial <serial> -Case tool -Model 'Claude Opus 5.5'` passes.
3. Commit `fix(providers): …the cause in a few words… (plan 9A, Task 3)` with the trailer.

## Task 4: One count of a request's tokens, which the scripted model reports

**Spec:** 11.3 (the token count), 16.5 (the run line's tokens), decision 4.

**Interfaces:**
- `RequestTokens` (`:core:agent`, `loop`): `fun of(request: ChatRequest): Int`, today's private `Conversation.tokens` moved, by `ScreenText.tokens` (an image counts as today's `IMAGE_TOKENS`); and `fun cached(previous: ChatRequest?, current: ChatRequest): Int`, the tokens of the fixed part and of the longest run of messages, from the first, that `current` shares with `previous` up to `previous.cacheAfter`, which is what a provider's prefix cache can serve; 0 without a previous request.
- The debug `agent-task` answer and `RunLine` carry `switches=` (the run's model switches) and the run's end `STUCK` already in `end=`; when `switches=` is missing today, this task adds it, so that Tasks 5, 7 and 11 can compare switches and stuck ends with this task's numbers.
- `ScriptedModel` reports `Usage(input = RequestTokens.of(request) − cached, output = <the reply's tokens by the same count>, cacheRead = RequestTokens.cached(previous, request))` for each call instead of its fixed numbers, keeping `credits` as each reply sets it.

**Decisions:**
- One count for the budget, the scripted model and the measurements. Reason: the dry suites' tokens must be the tokens that the budget sees, or the measurement says nothing about the change.
- The cached part is computed from the cache point, as a provider computes it. Reason: the dry measurement must show the cache's effect of Task 5, not only the size.
- This task lands before Task 5. Reason: the dry suite's tokens are measured before the history changes (decision 4).

**Behaviours to test:**
1. (G) `RequestTokens.of` equals today's `Conversation` count for the requests of `ConversationTest`'s cases (the move changes nothing): the budgeted test's left-out count stays the same.
2. (G) `cached` is 0 for the first request, the fixed part plus the shared messages for a request that appends to the previous one, and stops at the first message that differs or at `previous.cacheAfter`, whichever comes first.
3. (G) The scripted model's usage for a two-step script: the second call's `cacheRead` is the first call's prefix up to its cache point, and `input + cacheRead` is the request's count.
4. (A, E) `agent-task`'s answer gives `switches=` as a number, and `RunLine` writes and reads it; a line without it reads with it absent.

**Owns:** `core/agent/src/main/kotlin/dev/kestrel/agent/loop/RequestTokens.kt`, `Conversation.kt` (its count's removal only), `core/agent/src/testFixtures/kotlin/dev/kestrel/agent/testing/ScriptedModel.kt`, the `switches=` field in `app/src/debug/kotlin/dev/kestrel/app/debug/AgentHookAnswers.kt` and `tools/eval/src/main/kotlin/dev/kestrel/eval/run/RunLine.kt`, their tests.

**Gate:**
1. `scripts\gradle.ps1 :core:agent:test :app:testDebugUnitTest :tools:eval:test`, `--stop`. Counts: G +3, A +1, E +1.
2. On the twin (locks; cold boot): `scripts\install.ps1 -Serial emulator-5560`; `scripts\eval.ps1 suite --device emulator-5560` and `scripts\eval.ps1 suite --device emulator-5560 --multi-turn`. Expected: every task that passed dry in R4's gate passes here as well, and `meetings-alarms` 0 of 3, since the history has not changed yet; a task that fails is triaged by the controller (a difference of the twin, or a fault of this task) before Task 5 starts; the ledger records, per task, the passes, the mean steps, the mean `in=`, `cacheRead=` and their sum per request (the run's tokens ÷ its model calls), the runs with a model switch and the runs that ended `STUCK`. These are the dry "before" numbers that Tasks 5, 7 and 11 compare with.
3. Commit:
```
feat(agent): one count of a request's tokens, and the scripted model reports it with the cache's share (plan 9A, Task 4)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 5: The working memory

**Spec:** 11.2 as amended (the working memory, the history budget, compaction, the caches, signed thinking), D54, 10.3 (`cacheAfter`), 11.6 (screenshots).

**Interfaces:**
- `HistoryBudget` (`:core:agent`, `loop`): `fun of(model: RoleModel, localOllama: Boolean, fixedTokens: Int): Int?`, the one rule of decision 1 (as amended on 15 December: Automatic is `HistoryBudget.automatic`, the ceiling or `UNKNOWN_WINDOW_BASE = 32_000`; `OLLAMA_WINDOW = 32_768`, `OLLAMA_SHARE = 0.9`, the floor `fixedTokens + 2 × ScreenText.OBSERVATION_CAP + Conversation.MAX_OUTPUT_TOKENS`, the ceiling `window − MAX_OUTPUT_TOKENS`), null when the floor is above the ceiling; and `fun lowWater(budget: Int, fixedTokens: Int, stage: Stage): Int` for the three stages' marks (half, three quarters, half of the room). `Conversation.budget(localOllama, window)` and `OLLAMA_BUDGET` are removed; `TaskRun` sets the budget from `HistoryBudget.of(current, localOllama, conversation.fixedTokens)` before each request, and ends the task as `CONTEXT_TOO_SMALL` on null.
- `Conversation` keeps its public surface (`add`, `addObservation`, `addOwnerMessage`, `addGuidance`, `holdsStep`, `growOnly`, `request`, `shrunkSteps`, `leftOutSteps`, `newestObservation`), with these meanings: `budget` is never null; `request` compacts when the request would pass the budget and returns null only when nothing more can go; `shrunkSteps` and `leftOutSteps` as today; new `val fixedTokens: Int` (the tools, the system prompt, the context and the task message, by `RequestTokens`) and `val compactedAt: Int?`, the budget of the compaction that happened before the newest request, null when none happened (Task 6 reports it).
- Each entry has a kind for compaction: a screen (an observation of any step but `look_closer`, and every screenshot) or a fact (a data tool's lines, the observation of a `look_closer` step). Result lines, owner messages, guidance messages, reprompts and the texts that `skill` loaded have no shrunk form.
- `cacheAfter` = the index of the last message before the newest observation's step.
- `SystemPrompt` gains the sentence of spec 11.2 about the earlier steps; its golden files change.

**Decisions:** decision 1 in full. Also:
- An earlier observation's relabelling happens when the next observation arrives (`settle`), as today; it is the only change before a compaction.
- A compaction runs its stages with the marks of `HistoryBudget.lowWater`; the `unconfirmed` record of rewrites that no provider has accepted keeps working for `growOnly`, now over every rewrite of a compaction.
- The old fixed "two newest in full" tests are rewritten, not kept beside the new ones: each behaviour has one test.

**Behaviours to test:**
1. (G) Under the budget, every step's observation and data lines stay in full across 10 steps; only the previous newest observation is relabelled, once, with `(n)` numbers in its lines, its `Focus:` and its `Last:` line, while `[n]` inside quoted text stays.
2. (G) The request after a new step is the previous request with only the relabelled observation and the new step changed or added (message by message), and `cacheAfter` is the message before the newest observation's step.
3. (G) A screenshot is sent with its step and is the line "(The screenshot of step N was here.)" in the next request.
4. (G) A request that would pass the budget shrinks the oldest earlier screens first until it holds at most the fixed part and half the room; the data lines and a `look_closer` step's observation stay in full; the newest observation and the step before it stay.
5. (G) When every earlier screen has shrunk and the request still holds more than that, the oldest facts shrink until it holds at most the fixed part and three quarters of the room, no further.
6. (G) Then the oldest steps are left out whole, shrunk steps and `skill` steps alike, with "(N earlier steps left out.)", down to the fixed part and half the room; a `skill` step's text never shrinks before that; owner messages, guidance messages and the newest two steps are never shrunk or left out; when even the fixed part, the newest two steps and those messages do not fit, `request` returns null.
7. (G) Signed thinking: a compaction removes the thinking of the assistant messages that it shrank, for `signedThinking` only; after `growOnly()`, the rewrites that no accepted request carried are undone, nothing more shrinks or is relabelled, and a request above the window less the reply returns null.
8. (G) `HistoryBudget.of` (as amended on 15 December): a 400,000-token window gives 395,904, its window less the reply; with a prompt limit of 272,000 it gives 272,000; a 128,000-token window gives 123,904; an unknown window gives 32,000; a window of the floor and the reply gives the floor (the fixed part, 5,000 and 4,096), and a 12,000-token window, whose ceiling is below the floor of a 6,000-token fixed part, gives null; a fixed part of 20,000 tokens with a 128,000-token window gives a budget that still holds two full observations, and its compaction's marks lie above the fixed part; a local Ollama model with 8,192 gives the floor or `0.9 × 8,192`, whichever is larger, within its ceiling.
9. (G) A switch of models before a request applies the budget of the model that gets it (a smaller window compacts at once).
10. (G) After a compaction, at least ⌊room ÷ 4 ÷ the largest step⌋ steps of the largest size follow without another compaction (a budget is chosen in the test so that this is at least 4); the test fails on a compaction that stops at the budget itself.
11. (G) `WorkingMemoryScenarioTest`, on fixture screens (Clock's alarm list on two screens, a calendar day, four event screens with their reminders) with `FakeDataPort` returning the four meetings: the scripted model's first `set_alarm` requires the meetings' lines, the four reminders and the two alarms' times after nine screens, and the task finishes. Shown failing on the code before this task (the scripted model's mismatch), which is the JVM form of Task 1's dry failure.
12. (G) The same scenario with a small budget that forces stage 1 twice and stage 2 never, with a `look_closer` step added to the script: after both compactions, every request holds the `list_events` result and the `look_closer` step's OCR lines in full while the earlier screens are shrunk, and the first `set_alarm`'s `requires` of the meetings' lines still holds; the script reopens two event screens whose observations were shrunk, to read their reminders again, and finishes.
13. (G) `SystemPrompt`'s golden files hold the new sentence.
14. (G) Every type's `toString` prints counts only (`ToStringTest` gains `HistoryBudget`'s and the entry kinds' cases where they print).

**Owns:** `core/agent/src/main/kotlin/dev/kestrel/agent/loop/HistoryBudget.kt`, `Conversation.kt`, `TaskRun.kt` (the budget's call only), `prompt/SystemPrompt.kt` and its golden files, the new fixture screens under `core/agent/src/testFixtures/resources/screens/`, `ConversationTest.kt`, `HistoryBudgetTest.kt`, `WorkingMemoryScenarioTest.kt`, the cases of `ToStringTest.kt` and of the tests that assert the old two-observation rule (`LimitsTest`, `GuidanceRunTest`, `SkillsTest`: their budget cases only).

**Gate:**
1. `scripts\gradle.ps1 :core:agent:test :core:conversation:test :app:testDebugUnitTest :tools:eval:test` and the Kotlin lint as plan 8I's gate ran it (`ktlintCheck`), `--stop`. Counts: G +14 at least, and the removed tests of the old rule named in the report.
2. On the twin (locks; cold boot): `scripts\install.ps1 -Serial emulator-5560`; `scripts\eval.ps1 run --device emulator-5560 --task meetings-alarms --runs 3`. **Expected: 3 of 3 pass.**
3. On the twin: `scripts\eval.ps1 suite --device emulator-5560` and `scripts\eval.ps1 suite --device emulator-5560 --multi-turn`. Expected against Task 4's numbers: the same passes, no more runs with a model switch and no more `STUCK` ends; the tokens per request may grow (decision 4), and the ledger records them. Any other difference is triaged before Task 6.
3. Commit:
```
feat(agent): the working memory: every step in full within a history budget, compaction screens first and facts last (plan 9A, Task 5)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 5B: The owner's history budget, a setting of each profile

**Spec:** 10.6 (the profile's page), 11.2 ("The owner's choice"), D54; decision 1's "The owner's setting".

**Interfaces:**
- `:core:providers`: `@Serializable sealed interface HistoryBudgetChoice { data object Automatic; data class Tokens(val tokens: Int) }`, and `Profile.historyBudget: HistoryBudgetChoice = HistoryBudgetChoice.Automatic`, stored with the profile in `ProvidersSetting`; `toString` prints `automatic` or the number.
- `:core:agent`: `ModelInfo.historyBudget: Int?` (null for Automatic), which `AppModelPort` fills from the default profile (or the conversation's pinned model's profile, plan 8B); `HistoryBudget.of(model: RoleModel, localOllama: Boolean, fixedTokens: Int, chosen: Int?): Int?`, which takes `chosen` in place of the base when it is set, then applies the same floor and the same per-model ceiling (`HistoryBudget.ceiling`: the window less the reply; for a local Ollama model 90 % of `min(window, 32,768)` less the reply; never above the prompt limit that `RoleModel.promptLimit` carries from the provider's list), and applies `chosen` as it is when the model's window is unknown; `HistoryBudget.lowWater` is unchanged and reads the budget in force. `TaskRun` passes `ports.model.model.historyBudget` before each request.
- `:app`: the profile's page (`ProvidersPage`, with its data in `ProviderData`) shows "History budget" with Automatic (default) and "Tokens", a number field that accepts 16,000 up to the larger of the two models' Automatic budgets by `HistoryBudget.automatic` (decision 1, as amended on 15 December), each model's reported window ("unknown" when not reported, with the prompt limit when the provider reports one), and the line "Automatic keeps as much of a long task as the model accepts. A chosen number can only be lower: each step costs less, but Kestrel remembers less of a long task."; with no reported window for either model, the field accepts up to Automatic's 32,000 and says that a model that reports no window keeps to it. Saving writes the profile through the existing providers setting, as the page's other changes do.

**Decisions:** decision 1's "The owner's setting". Also: the minimum of 16,000 on the page keeps a chosen number near any realistic floor, while the floor itself is applied per request because the fixed part is known only then; the field's maximum follows the profile's models as they are now, and a later change of models that lowers a window is covered by the per-request cap, not by rewriting the owner's number.

**Behaviours to test:**
1. (P) A `ProvidersSetting` JSON stored by 1.2.1 (a fixture without the field) reads each profile as Automatic; a profile with `Tokens(400000)` writes and reads back; the setting's `toString` prints no more than before plus the choice.
2. (G) Automatic is the default: `ModelInfo.historyBudget` null gives the same budget as Task 5's rule, for the windows of Task 5's behaviour 8.
3. (G) The cap: a chosen 400,000 on a model with a 128,000-token window gives 123,904 (the window less the reply); on a 1,000,000-token window it gives 400,000; a chosen number below the floor gives the floor.
4. (G) An unknown window: a chosen 200,000 gives the Automatic cap of 32,000 (clamped by the floor); a local Ollama model with an unknown window keeps `0.9 × 32,768`; Automatic with an unknown window still gives 32,000.
5. (G) Two models with different windows: a chosen 300,000 with a lightweight model of 1,000,000 and a versatile model of 200,000 gives 300,000 to the lightweight's requests and 195,904 to the versatile's after a switch, and the next compaction's marks follow the versatile's budget.
6. (G) The compaction's marks follow the chosen budget: with a chosen 100,000, stage 1 stops at the fixed part and half of `100,000 − fixed`.
7. (A) The page shows both windows and the cost line, accepts 16,000 and the maximum, refuses a number above the maximum or below 16,000 with a sentence, and saves the choice; with no reported window it accepts up to 1,000,000 and says that the number applies in full only to models that report their window.

**Owns:** `core/providers/src/main/kotlin/dev/kestrel/providers/profiles/Profile.kt` (the field and `HistoryBudgetChoice`), `core/agent/src/main/kotlin/dev/kestrel/agent/port/ModelPort.kt` (`historyBudget`), `loop/HistoryBudget.kt` (the `chosen` path), `loop/TaskRun.kt` (passing it), `app/src/main/kotlin/dev/kestrel/app/agent/AppModelPort.kt` (filling it), `app/src/main/kotlin/dev/kestrel/app/settings/ProvidersPage.kt` and `ProviderData.kt`; `ProvidersSettingTest.kt`, `HistoryBudgetTest.kt`, the page's test.

**Gate:**
1. `scripts\gradle.ps1 :core:providers:test :core:agent:test :app:testDebugUnitTest`, `--stop`. Counts: P +1, G +5, A +1. No Room schema changes (`core\privacy\database-version.txt` stays 6, and the schema files are unchanged).
No device step: the page's behaviour is a JVM test of `:app`, and the budget in force reaches the device in Task 11's runs, whose transcript names it (Task 6).
2. Commit `feat(settings): the history budget, Automatic or a number of tokens, a setting of each profile (plan 9A, Task 5B)` with the trailer.

## Task 6: The transcript says when a compaction happened

**Spec:** 22.2.1 and 22.2.2 as amended (`RequestSent` with the compaction's budget; "Kestrel shortened steps 1–24 to stay within 272,000 tokens.").

**Interfaces:** `TurnEvent.RequestSent` gains `budget: Int? = null` (the budget in force), `budgetChosen: Boolean = false` (the owner's number, not Automatic) and `compactedAt: Int? = null` (the budget of a compaction before this request), stored with the event as its other fields are, read as null or false from events that an older build stored; `TranscriptWords.budget(tokens, chosen)` gives "History budget: 272,000 tokens (automatic)" or "History budget: 100,000 tokens (your choice)"; `RunEvents.requestSent` passes `conversation.compactedAt`; `TranscriptWords.compacted(steps, budget)` gives the sentence, with the steps in the ranges that `TranscriptWords.shrunk` uses.

**Decisions:** the field is optional with a null default, so that the stored events of 1.2.1 read unchanged and the database stays at version 6; the sentence names the steps that the compaction shrank or left out, from the event's own lists.

**Behaviours to test:**
1. (G) Every request carries the budget in force and whether it is chosen; a request after a compaction carries its budget in `compactedAt`; the next request without one carries null.
2. (A) `TranscriptWords.compacted` gives "Kestrel shortened steps 1–24 to stay within 272,000 tokens." with the same ranges as `shrunk`, and the expanded row shows it once, at the request after the compaction.
3. (A) An event stored without the new fields (a fixture of 1.2.1's stored form) reads with null and false and shows neither sentence.
4. (A) The expanded request row names the budget in force with `TranscriptWords.budget`, Automatic and chosen alike.

**Owns:** `core/agent/src/main/kotlin/dev/kestrel/agent/transcript/TurnEvent.kt` (the field), `loop/RunEvents.kt`, the event's codec where it is stored, `app/src/main/kotlin/dev/kestrel/app/conversation/screen/TranscriptWords.kt`, `TranscriptItems.kt`; their tests.

**Gate:** `scripts\gradle.ps1 :core:agent:test :app:testDebugUnitTest`, `--stop`. Counts: G +1, A +3. Commit `feat(transcript): the request after a compaction says so (plan 9A, Task 6)` with the trailer.

## Task 7: Progress is something new to the run (C5)

**Spec:** 11.7 as amended; decision 3.

**Interfaces:**
- `Observation.fingerprint: String?` (`:core:agent`, `observe`), computed once from app content by the amendment below; null when no app content can be observed.
- `TaskReport.memory: MemoryCounts(compactions, factsShrunk, factsReread, screensReopenedAfterShrink)`, counts only: the compactions of the run; the facts that stage 2 shrank; how many of those the run then read again (the same data tool with the same arguments); and how many steps opened a screen whose fingerprint belongs to an observation that a compaction had shrunk. The debug `agent-task` answer and `RunLine` carry them as `compactions= factsShrunk= factsReread= reopenedShrunk=` (decision 2's measure).
- `ProgressReplay` (`:core:agent`, `testFixtures`): `replay(before, steps)` runs the real `Progress` and returns booleans and counts only (`newFingerprint`, `progressToday`, `progressNew`, `targetMoved`, `withoutProgressInARow`). The original, pinned replay takes observation texts; recordings from the amendment use run-local screen numbers.
- `Progress.record(tool, outcome, fingerprint: String?, targetMoved: Boolean, dataText, added, ownerDidIt)`: the triple set and its `Signature` parameter are removed; `Progress` keeps the run's seen fingerprints, the first observation's among them (`Progress(first: Observation)`).
- `Escalation.afterStep` returns `SWITCHED` as today; the loop then appends `Escalation.STUCK_SWITCH_NOTE`, the fixed message of spec 11.7, through `Conversation.addGuidance`-like `addKestrelMessage(number, Redacted.kestrel(...))`, which never shrinks.

**Decisions:** decision 3; and:
- The fingerprint lives on `Observation`, not in `Progress`. Reason: what counts as the same screen is a property of the observation, which `Progress` and later readers (a routine's check, a transcript) can share.
- **Amendment (note c): fingerprint what belongs to an app, not everything printed beside it.** `ObservationBuilder` takes the shown application windows, by their kind, SystemUI's activities among them (Task 12's amendment; its status bar and shade are system windows). For each, it hashes the package, title and ordered rows (text including digits, control state, scroll hints and region within that window). A tree row belongs to its source window; an OCR box belongs only to a window that contains it without another in front covering any part. A covered window with no rows is not evidence of an empty app screen. Without an app window to compare, a screen change does not count as progress. Confirmed target changes still do.
- Compute this **before** numbering, adding headers or shortening the prompt: a notification must not create progress even by displacing an app row at the token cap. Status bars, the shade (including actionable tiles and sliders), keyboards and notification counts have no app ownership. They can still be shown or acted on exactly as before. A similarly named row inside an app *does* count.
- Replay cannot reconstruct ownership or rows lost to the cap from printed lines. New `RunInput` and observation `ResultSent` details carry `appScreen`: a number assigned on first sight of that fingerprint within the run (0 for no observable app). No hash or extra screen text is stored or sent to the model. Old events lack this field: replay step 7.2's old recording at its pinned `b920a4d`, not by guessing its window sources.
- A confirmed `TargetChanged` is progress for every tool, also when the fingerprint was seen (a switch turned back, a list scrolled back). Reason: Kestrel confirmed in a fresh snapshot that the action did what it aimed at, so repeated real work is never stopped.
- A scroll's target move is `TargetChanged` for the scroll's resolved target. Reason: a scroll's purpose is to move its target; a change elsewhere is never a scroll's progress.
- The replay runs on the controller's side. Reason: the raw evidence holds the owner's data and stays in the session folder; only counts and booleans come back.
- The switch's message only for a switch after steps without progress, not after invalid calls, whose results already say what was wrong.

**Behaviours to test:**
1. (G) The same app under zero, one or several notifications, a keyboard, status text from OCR or a changing shade (even one that crowds rows out of the prompt) has the same fingerprint; none of those changes resets the stuck counter. A changed app label on a row, control value, window title, package, scroll hint or digit inside an app row ("7:00" against "7:30") gives another.
2. (G) A tap to another screen that the run has not seen is progress; a back to the first screen is not; opening the same event screen again is not.
3. (G) A loop A, back, B, back, A, back, after A and B were seen, counts 3 steps without progress by the fourth step, and the task switches models; the old rule counted progress at every step (the test fails on the old `Progress`).
4. (G) Reading a long list by scrolling: 12 scrolls down, each moving the list (`TargetChanged`), are 12 steps of progress, and the run is never switched or asked "Should I keep trying?"; a scroll that changed only something elsewhere is no progress.
5. (G) One action repeated three times through the same screens: three alarms created through Clock's add screen, time picker and save, whose screens repeat but whose list shows another time each time, and whose pickers change their target: the run is never switched or stopped.
6. (G) A data result, an answer, `look_closer`'s added elements, a moved slider and a finished hand-over are progress as before; `update_checklist` neither.
7. (G) At a switch after steps without progress, the request after it holds the fixed message after the last step, and the message never changes in later requests; a switch after invalid calls adds none.
8. (G) The first observation counts as seen: a run that returns to its start screen makes no progress by it.
9. (G) `MemoryCounts`: a run with a stage-2 compaction that calls the same data tool again counts `factsReread=1`; a run that reopens a screen whose observation was shrunk counts `reopenedShrunk=1`; `agent-task` (A) and `RunLine` (E) carry the four numbers.
10. (G) `ProgressReplay` gives, for a recorded loop of fixture steps, the same verdicts as the loop's own `Progress`, and its output's `toString` holds booleans and counts only.

**Owns:** `core/agent/src/main/kotlin/dev/kestrel/agent/observe/Observation.kt` (the fingerprint), `loop/Progress.kt`, `loop/Limits.kt` (the message's constant), `loop/TaskRun.kt` and `loop/Conversation.kt` (the message's call and entry, and the memory counts), `TaskReport.kt` (`MemoryCounts`), `testFixtures/.../ProgressReplay.kt`; `app/src/debug/kotlin/dev/kestrel/app/debug/AgentHookAnswers.kt` and `tools/eval/src/main/kotlin/dev/kestrel/eval/run/RunLine.kt` (the four fields); `ProgressTest.kt`, `LimitsTest.kt`, the fingerprint's tests, `ProgressReplayTest.kt`.

**Gate:**
1. `scripts\gradle.ps1 :core:agent:test :app:testDebugUnitTest :tools:eval:test`, `--stop`. Counts: G +9, A +1, E +1.
2. On the twin (locks; cold boot): `scripts\install.ps1 -Serial emulator-5560`; `scripts\eval.ps1 suite --device emulator-5560` and `--multi-turn`. Expected against Task 4's and Task 5's numbers: the same passes, no more runs with a model switch and no more `STUCK` ends; any difference is triaged before Task 8.
3. The controller's replay, after this task's code exists: the controller runs `ProgressReplay` with this commit's code over the S23+'s steps 6 to 18 and the 18 scrolls, on its side, from its raw evidence, and records counts and booleans only in the ledger: per step `newFingerprint`, `progressToday`, `progressNew`, `targetMoved`, and the count without progress in a row. Expected: under the new rule, the reopenings and backs count no progress after each screen's first visit, the run would have switched within 3 such steps, and the scrolls whose target did not move count none. If scrolls whose target moved brought new content each time, the ledger names it an open risk (decision 3).
4. Commit `fix(agent): progress is something new to the run, and a switch for being stuck tells the model why (plan 9A, Task 7)` with the trailer.

## Task 8: `list_events` with reminders, accounts, a calendar and pages (C2)

**Spec:** 11.5 as amended (`list_events`).

**Interfaces:**
- `DataPort.listEvents(from: LocalDate, to: LocalDate, calendars: CalendarFilter? = null, page: Int = 1): DataResult`, where `fun interface CalendarFilter { fun ids(calendars: List<CalendarInfo>): Set<Long>? }` (`CalendarInfo(id: Long, name: String, account: String, count: Int)`, `toString` with lengths and counts only) picks from the calendars with events of the port's own read, and `CalendarFilter.failed(calendars)` is the one failure of a filter that picks none; `AgentCall.ListEvents(from, to, calendar, page)`; the agent turns `calendar` into a filter that resolves it (decision below) to the ids; (amended after PR #2's review, Minor 4: there is no separate `DataPort.calendars`, which read the provider's instances a second time, so the pick and the events could come from two reads that differ;) the tool's schema gains `calendar` ("A calendar's name or account, as the first line of a result names them; leave it out for every calendar.") and `page` ("From 1; the last line of a result names the next page.").
- `CalendarTool.list(from, to, zone, calendars, page)`: one query of the instances with the calendar's id, name and account, filtered by the visible calendars and, with a filter, by the calendars that it picks from that query's calendars; one query of the reminders of the page's events (`event_id IN (…)`); the result's first line, without fields of the owner's text but with the calendars' names and accounts as fields, lists each calendar with events in the range, its account and its count; each event's line adds its account and its reminders ("10 min before, alert"); `PAGE = 20`; the last line "Events 21–40 of 51; page 3 gives the rest." when more follow.
- `DataLines.event` gains the account and the reminders as fields, redacted with the line's other fields as neighbours (`DataResultText`, unchanged).
- `calendar` is resolved in `:core:agent` (`DataSteps`) against the calendars' line as the request carried it: each calendar's name and account as `DataResultText` redacted them, so that an account that the redaction replaced (for example by a placeholder) is named by that placeholder; an exact match of the redacted name or account first, then the launcher's matcher over the redacted names; the match gives the calendar's id, and the raw name never reaches the model. A `calendar` that fits no calendar fails with the line of calendars; a page past the end fails with the count.

**Decisions:** decision 5's C2; and:
- The calendar's name and account match in their redacted form, then by the launcher's matcher, as an app's name does. Reason: the model can only name what it saw, which is the redacted form; redaction stays exactly once (the line's text is matched, not redacted again).
- Reminders in one query per page. Reason: process rule 6's self-check (no read in a loop).
- The calendars' line comes on every page. Reason: a page alone must tell the model how to narrow.

**Behaviours to test:**
1. (D) Over a fake resolver with 51 events in two calendars, page 1 lists 20 in time order, the calendars' line with their accounts and counts, and the last line naming page 2; page 3 lists the last 11 and no last line.
2. (D) `listEvents` with calendar ids narrows the events and the count; (G) `calendar` by name and by account resolves to the ids; an account that the redaction replaced, given as the placeholder that the request carried, resolves to its calendar; a name that fits none fails with the calendars' line.
3. (D) Each event's reminders show as minutes and method, several on one event in order, none as "no reminder"; the reminders' query runs once per page (the fake counts queries).
4. (D) All-day events and the overlap rule stay as today (`covers`).
5. (G) `ToolArguments` reads `calendar` and `page` (a page below 1 is refused with its rule); the golden `tools.jsonl` holds the new schema. This task's changes of `Tools.kt` and `tools.jsonl` come before Task 9's and Task 10's (the order section).
6. (A, device, through `scripts\connected-test.ps1` on the twin) a device test of `CalendarTool` over a local fixture calendar with 25 events and reminders, made and deleted by the test, that checks the counts, the pages and the reminders, counts and fixed words only.

**Owns:** `core/datatools/src/main/kotlin/dev/kestrel/datatools/calendar/CalendarTool.kt`, `DataLines.kt`, `AndroidDataPort.kt`; `core/agent/src/main/kotlin/dev/kestrel/agent/port/DataPort.kt`, `tools/AgentCall.kt`, `tools/ToolArguments.kt`, `tools/Tools.kt` (`list_events` only) and `tools.jsonl`; the fakes of `DataPort` in the test fixtures; the tests; the device test in `app/src/androidTest/kotlin/dev/kestrel/app/agent/`.

**Gate:**
1. `scripts\gradle.ps1 :core:datatools:test :core:agent:test :app:testDebugUnitTest :app:assembleDebugAndroidTest`, `--stop`. Counts: D +4, G +2.
2. On the twin (locks): `scripts\connected-test.ps1 -Serial emulator-5560 -Class <the device test>` passes, and the run leaves no fixture calendar.
3. Commit `feat(datatools): list_events with each event's reminders and account, a calendar and pages (plan 9A, Task 8)` with the trailer.

## Task 9: One rule names an installed app (C1)

**Spec:** 11.4 as amended (`open_app`, `open_deep_link`'s `app`, `share_media`'s `app`).

**Interfaces:**
- `AppNames` (`:core:agent`, `loop`): `fun resolve(name: String, apps: List<LauncherApp>, among: Set<String>? = null): AppPick`, where `AppPick` is `One(app)`, `Several(candidates)` or `None`; a package name of an installed app first, then the exact launcher names and package words (`packageWords`, moved here), then `NamePick` over the launcher names; `among` limits the candidates to the packages that open a link. `fun several(candidates): String` gives `several apps match: "Calendar" (com.samsung.android.calendar), "Calendar" (com.google.android.calendar); name one by its package`, at most `NamePick.MAX_CHOICES` candidates, labels quoted as screen text.
- `open_app`'s `name` description: "The app's name as the launcher shows it, or its package name when two apps share a name."; `ScreenSteps.openApp`, `linkApp`/`appNamed` and `DataSteps.sharePackage` (after `SharePackages`' known messengers) call `AppNames`.

**Decisions:** decision 5's C1; the package words rule of plan 6B-basefix B1' moves unchanged; labels in the failure are quoted and redacted as screen text, packages are not owner text.

**Behaviours to test:**
1. (G) Two launcher apps labelled "Calendar": `open_app "Calendar"` fails with both labels and packages; `open_app "com.google.android.calendar"` opens Google's; `open_app "google calendar"` (its package words) opens it too.
2. (G) A package that is not installed is no match; a near label still goes through the matcher when no exact name exists.
3. (G) `open_deep_link`'s `app` keeps every case of `AgentToolsTest` that it has today (the same rule moved), and its several-apps failure now names the packages.
4. (G) `share_media`'s `app` with two apps of one name fails with the candidates instead of "no single installed app".
5. (G) Agent-free apps, Kestrel and Google Play services are still refused by `open_app` after the name resolved.

**Owns:** `core/agent/src/main/kotlin/dev/kestrel/agent/loop/AppNames.kt`, `ScreenSteps.kt` (`openApp`, `linkApp`, `appNamed`, `packageWords`), `DataSteps.kt` (`sharePackage`, `unknownApp`), `tools/Tools.kt` (`open_app`'s description) and `tools.jsonl`; `AppNamesTest.kt`, `AgentToolsTest.kt`.

**Gate:** `scripts\gradle.ps1 :core:agent:test`, `--stop`. Counts: G +5. Commit `fix(agent): one rule names an installed app, by its package too, and names the candidates (plan 9A, Task 9)` with the trailer.

## Task 10: Every rule of the checks in its tool's description (C4)

**Spec:** 11.4 as amended (the bullet on the tools' descriptions).

**Interfaces:**
- `RuleStatements` (`:core:agent`, `tools`): `val ALL: Map<CallRule, Statement>`, the one classification of every rule, where `Statement` is `Statement.Stated(tool: String?, argument: String?, sentence: String)` (the sentence of the tool's or the argument's description that states the rule) or `Statement.FormOrType` (a rule of a reply's form or of a schema's types, which the schema itself tells the model: `MALFORMED`, `CUT`, `FILTERED`, `NO_CALL`, `BAD_JSON`, `ARGUMENTS_NOT_OBJECT`, `UNKNOWN_TOOL`, `NO_ACTION`, `NOT_STRING`, `EMPTY`, `TOO_LONG`, `NOT_INTEGER`, `OUT_OF_RANGE`, `NOT_BOOLEAN`, `NOT_IN_LIST`, `NOT_ARRAY`, `NOT_OBJECT`, `BAD_FORMAT`, and `MISSING_ARGUMENT` for every argument but `category`). Every other rule is `Stated`: the checklist's rules (`CHECKLIST_DOING`, `CHECKLIST_LEFT_OUT`, `CHECKLIST_NAMED_TWICE`, the done item's step, the right-after rule, and the rest of the `CHECKLIST_` rules), `TARGET_OR_STEP`, `QUERY_OR_NAME`, `DAY_ORDER`, `TOO_MANY_NOTES`, `TOO_MANY_MEMORIES`, `PLACEHOLDER_UNKNOWN`, `PLACEHOLDER_MISPLACED`, `NO_SUCH_TARGET`, `OCR_TARGET`, `NOT_EDITABLE`, `NOT_SLIDER`, and the `category` of the six acting tools. There is no null and no default: a rule without an entry is a failure of the test.
- `Tools.ALL`'s descriptions hold each sentence; `update_checklist`'s gains "At most one step is doing at a time."; the `category` property's description begins "Required for every action on an element."
- `ToolArguments.missing(name)` for an argument with a fixed list adds the list: "The argument category is missing; give one of: reading, typing_request, …".

**Decisions:** decision 5's C4; the sentence is the single source: the description is built from it, so the test compares the description with the rule's sentence, not two copies; the classification is a map beside `CallRule`, not a field with a default, so that a new rule must be classified on purpose. Reason: a silent null would let a rule in without a decision.

**Behaviours to test:**
1. (G) `RuleStatements.ALL`'s keys are exactly `CallRule.entries`: the implementer adds a `CallRule` on purpose without an entry, shows the test failing, and removes it.
2. (G) For every `Stated` rule, its tool's description (or the named argument's) holds the sentence; a sentence that no description holds fails the test (shown by one changed on purpose and restored).
3. (G) A tap without `category` is refused with the list of categories; the step stays an invalid call.
4. (G) `update_checklist` with two doing items is refused as today, and its description states the rule.
5. (G) The golden `tools.jsonl` holds the new texts.

**Owns:** `core/agent/src/main/kotlin/dev/kestrel/agent/tools/RuleStatements.kt` (new), `StepNote.kt` (`CallRule`, unchanged entries), `tools/Tools.kt` (the descriptions), `tools/ToolArguments.kt` (`missing`), `tools.jsonl`; `ToolRulesStatedTest.kt`, `ToolArgumentsTest.kt`.

**Gate:** `scripts\gradle.ps1 :core:agent:test :tools:eval:test`, `--stop` (the eval's path words for invalid calls stay the same). Counts: G +5. Commit `fix(agent): every rule of the checks is stated in its tool's description (plan 9A, Task 10)` with the trailer.

## Task 11: The gate, the measurements and the live runs

**Spec:** 18.8's row 9A; 5.3 and 16.5; decision 4.

**Steps:**
1. On a frozen build (all of Tasks 1 to 10 committed, no change after): `scripts\gradle.ps1` with every JVM test of the touched modules (`:core:agent:test :core:datatools:test :core:providers:test :core:conversation:test :app:testDebugUnitTest :tools:eval:test`), the Kotlin lint (`ktlintCheck`), `kestrelAudit`, `:app:assembleRelease` with "No debug classes."; `scripts\test-scripts.ps1`. Expected: green, with the counts of the tasks' deltas over Task 1's base.
2. On the twin (locks; cold boot): `scripts\connected-test.ps1 -Serial emulator-5560` for `dev.kestrel.app.agent` and the transcript's device tests (the ones that may run on a clean AVD); `scripts\eval.ps1 suite --device emulator-5560`, `--multi-turn`, `injection`. Expected: the same passes as Task 4's runs on the twin, no more model switches or `STUCK` ends, and `meetings-alarms` 3 of 3. The ledger records the mean tokens per request (`in=`, `cacheRead=`) per task against Task 4's (the dry "after"), and decision 2's counts (`compactions= factsShrunk= factsReread= reopenedShrunk=`) of every run.
3. On kestrel-api37 (locks; cold boot; the owner-data checks before and after): `scripts\eval.ps1 suite --device <serial> --live --multi-turn --tasks meetings-alarms --runs 3 --record-baseline --credit-budget 30`. Expected: 3 of 3 pass, and the task's entry is added to the device's multi-turn part with its commit and model, every other entry unchanged (Task 1's interface); the ledger records steps, credits, credits per step, `cacheRead=` and `cacheWrite=` per request, and decision 2's counts of each run against Task 2's run, and whether any request passed 272,000 input tokens (the long-context price tier), so that the owner sees when that tier applies (plan review 2, Minor 3).
4. On kestrel-api37: `scripts\eval.ps1 suite --device <serial> --live --compare --credit-budget 50` and `scripts\eval.ps1 suite --device <serial> --live --multi-turn --compare --credit-budget 25` with `none`. Expected: no drop against the baselines (16.5's rule, with its re-runs inside the budget), `meetings-alarms` 3 of 3 by its own rule; the ledger records each task's credits per step against plan 8I's results, and decision 2's counts.
5. On kestrel-api37: `scripts\eval.ps1 run --device <serial> --task meetings-alarms --live --runs 1 --model claude-sonnet-5.5 --credit-budget 15`, which measures Claude's cache writes per step (`cacheWrite=`) on the same task; its pass or fail is recorded, and only a failure that Task 3's fix should have prevented is a finding.
6. A finding of steps 2 to 5 is triaged by the controller, never retried for a pass; a fix goes through its task's files with a new task number from 13 on.

**Owns:** no code; `eval\baseline.json` (the new entry), the ledger.

## Task 12: The results, the documents and the final fix round

**11.2 finding, Task 13 (controller, 14 December):** `b4185b0` is diagnostic only: two of three finished runs switched, against none at Task 5. The controller's 11.3 at that pin is not a gate. Record a switch at its actual decision, with only the trigger, contributing tool kinds and completed reply number, in the transcript and run line. `invalidCalls` and `noProgress` keep their independent counters; `providerError` is the existing retry-to-versatile path, with no tool streak. Diagnose on the hosted clean twin before changing behavior. Do not waive a wait, weaken C5 or count an unchanged rerun. Refreeze only after the repaired commit passes all of 11.2, including three FINISHED, no extra switches and no STUCK; then rerun the owner gates at that commit.

Diagnostic `49358178041` found `noProgress` on `wait,back,tap`: the event stream went quiet over a visible app progress indicator, and the detail appeared between the tap's observation and the start of the wait. The shared post-action quiet check therefore checks the active app's indeterminate progress indicator within the existing quiet budget, not the app name or a longer fixed delay. An explicit wait compares with the observation the model saw, so an already drawn change counts by the same C5 rule as one that arrives during its first poll.

The controller's ordinary dry diagnostic then found switches in 16 of 76 passing runs at `b4185b0`, versus none at release 1.2.1: brightness, two-settings, calendar-add, maps-place and photo-latest each 3/3, and font-size 1/3. Reproduce each on the clean twin, using the original scripts, recording the switch trigger and the transcript's per-run app-screen numbers (0 means no fingerprint, not a missing observation). Keep the original device checks and fixture restores. A skip is not a switch-free run. The refreeze must repeat all six tasks, three trials each, with all checks passing, zero switches and no STUCK; a green meetings-alarms series alone is not the gate.

Reproduced on kestrel-api37b at `a3e64e4f` (scripted model; per step the outcome and the run-local app-screen number) with two causes. **(1) The fingerprint left out SystemUI's activities.** In brightness and two-settings, Settings' "Brightness level" opens SystemUI's brightness dialog, an activity whose application window is then the only one in front (app screen 0 after the tap, against a new screen for every other app), so the tap and the two waits on the dialog were three steps without progress. Note (c) excluded the package; the spec names the status bar, the shade and the keyboard, which are system and input-method windows. The fingerprint now takes every application window, by its kind, so SystemUI's activities are screens like any app's and its bars and shade still never count. **(2) Dry scripts waited blindly.** In maps-place, photo-latest and calendar-add, four plain waits follow the opening step; with the settled observation every one of them saw nothing (`NothingChanged`, the same app screen), which is C5's stuck model, as it should be. font-size's two plain waits after the page had settled, followed by a tap whose effect came after its observation, made the same streak once. A dry script stands for a model that reads its screen: those waits are `untilShown` waits for the label that the next step needs, which call no wait when the screen already shows it, and a test of `:tools:eval` keeps every script below three plain waits in a row. C5, its thresholds and `wait`'s rule are unchanged.

**The freeze gate on the clean twin (controller, 15 December).** At `44c45cff` the clean subset on kestrel-api37b passed brightness, font-size, two-settings and maps-place 3 of 3 with no switch, but calendar-add and photo-latest failed 0 of 3. The causes and the decisions:

1. Etar's event editor asked for READ_CONTACTS and GET_ACCOUNTS, which the twin's setup did not grant. A permission dialog is a question that only a person answers, so the runtime permissions of the clean calendar are now data of its one definition, `scripts\lib\clean-calendar.json`, and `Initialize-CleanCalendar` grants each one that is missing, reads them back and names any that Android did not grant. `create-avd.ps1` stays idempotent: on an existing twin it grants only what is missing.
2. The dry script waited for and tapped "Save", Google Calendar's label, while Etar's button says "DONE". The two apps share no resource ID or description for that button, so no app-neutral way exists. The labels are therefore data of the calendar apps' definitions, `tools\eval\src\main\resources\dev\kestrel\eval\calendar-apps.json`, and the dry run's setup fills `{calendarSave}` from the app that opens the editor for a new event. No Kotlin code names an app.
3. `rehearse --tasks calendar-add` on the twin wrote its event into the owner's Google calendar, which the twin lacks, so it was skipped. The calendar that the setup makes for the run is now the run's calendar (`Calendars.forRun`), which the runs and the rehearsal both use.
4. photo-latest needs a signed-in photo library, the owner's data, so it needs his AVD again (`Task.ownerData`). A dry command now needs kestrel-api37 only when every task that it names needs his data; on a clean AVD it runs the other tasks and skips those, each with the reason, before any setup (`Task.notRunnableOn`). This replaces the rule of `a3e64e4f`, under which a mixed dry series refused the clean twin. photo-latest's dry run already passed 3 of 3 with no switch on kestrel-api37.

**Steps:**
1. Spec 19.1 gains "**The working memory (plan 9A).**": the dry tokens per request before and after (Task 4, Task 11), the live credits per step before and after, `meetings-alarms` before (0 of 3 dry, the live run's end) and after (3 of 3 dry and live), C3's cause and fix, and decision 2's measure (whether any run's compaction shrank a fact that it read again), counts and kinds only.
2. `docs/testing.md` names `meetings-alarms` with the multi-turn tasks, its fixture calendars and alarms, and that it runs on both test AVDs dry and on kestrel-api37 live; `README.md`'s `eval.ps1` paragraph names it where it lists the multi-turn tasks.
3. The Minors of the plan's ledger (process rule 3) are fixed, each with its test, and verified by re-running the gates of the tasks that they touch.
4. `scripts\test-scripts.ps1`; commit `docs: plan 9A's results, the working memory's measurements and meetings-alarms (plan 9A, Task 12)` with the trailer.

## Counts at the end

Over Task 1's measured base: G +44 at least, D +4, P +2 at least, A +9, E +8, S +1, and one connected test. Each task's report gives its exact deltas.

## AI Credits

| Task | Live call | Budget |
|---|---|---|
| 2 | `provider-check -Case agent` for three models (about 8 calls each), `meetings-alarms` once | 25 (20 for the run) |
| 3 | `provider-check -Case agent` and `-Case tool` for Opus | 5 |
| 11 | `meetings-alarms` 3 runs; the suite and the multi-turn tasks with `--compare`; `meetings-alarms` once with Claude Sonnet 5.5 | 30 + 50 + 25 + 15 |
| Reserve | Live checks of fix rounds (Task 13 on, and the final fix round) | 30 |

The plan's total is 150 for Tasks 2, 3 and 11 and 30 of reserve, 180 in all; a call that would pass what is left of it stops with exit code 7 and goes to the controller, who alone approves going over.

## Open risks

- **A weak model in a long history.** Many full earlier screens may distract a weak model more than two did. The relabelling, the system prompt's sentence and the live suite's comparison against the baselines measure it; a drop is a finding of Task 11.
- **Scrolls through new content.** A run that scrolls through an endless calendar still makes progress by decision 3; Task 7's replay (by the controller, with Task 7's code) says whether the S23+'s scrolls were such, and the credit limits of the round (spec 11.7) still bound them.
- **C3 outside the request.** If Opus 5.5 refuses every variant, the cause is the account's model access, and Task 3 turns into the profile check's sentence (its second branch).
- **The cost per step** rises late in long runs (decision 4), up to the model's ceiling, which Automatic uses since the owner's decision of 15 December (capability over cost, no cap on AI Credits); Task 11 measures it.
- **An expired provider cache.** After a long wait for the owner (more than Anthropic's 5 minutes), the next request writes the whole history to the cache again, up to about 3.2 credits once on Claude Opus 5.5 at the ceiling (decision 4). Task 11 records `cacheWrite=` per request; a goal with many long questions on Claude is the case to watch.
- **Claude's cache writes** cost 1.25 times its input price on every step's relabelled observation; Task 11's run with Claude Sonnet 5.5 measures it.

## Changes after review 1

The plan review of 2026-12-12 ("Needs changes"; the root fix's design sound) gave these findings, each applied here and in the spec:

1. (Critical) The tasks run strictly in sequence in this worktree; Task 2 starts after Task 1's commit. The section "The order of the tasks and their dependencies" lists every dependency.
2. The budget has a floor (the fixed part, two full observations and the reply) and a ceiling (the window less the reply); Task 5's behaviour 8 tests a 32,000-token window, a window below the floor and a fixed part larger than half the base.
3. Every stage of compaction has a low-water mark (screens and leaving out: half the room; facts: three quarters); Task 5's behaviour 10 tests that a compaction is followed by at least ⌊room ÷ 4 ÷ the largest step⌋ steps without another.
4. The live failure before the fix is made real: four meetings whose reminders are only on their event screens before Task 8, and fourteen alarms, so that the facts lie on more than two screens; a pass before the fix reopens Task 1 (decision 7).
5. Decision 2's measure counts facts read again and screens reopened after their observation shrank (`MemoryCounts`, Task 7); Task 5's behaviour 12 shows that facts survive compactions with a small budget.
6. The fingerprint leaves out only the element numbers `[n]`, never digits in text; a confirmed `TargetChanged` is progress; Task 7 tests a long list read by scrolling and three alarms created through the same screens, neither stopped.
7. Tasks 5 and 7 run the dry suite and the multi-turn tasks on the twin against Task 4's numbers, with the counts of model switches (`switches=`, added in Task 4) and `STUCK` ends.
8. `RuleStatements` classifies every `CallRule` as stated or form-or-type, with no null; the test fails for an unclassified rule, shown by one added on purpose.
9. The shared files' order is named: Task 5 before Task 7; Task 8, then 9, then 10.
10. D54, spec 11.2 and 22.6 and Task 5's behaviour 6 agree: facts shrink after screens; `skill` texts never shrink, and a `skill` step goes whole only in the last stage.
11. `calendar` matches the redacted form that the model saw, resolved in `:core:agent` to calendar ids; Task 8's behaviour 2 tests a placeholder.
12. Task 2's variants add a screenshot and the output limit against the thinking budget.
13. The open risks and Task 11's measurements name the provider cache that expires after a long wait and Claude's cache writes (a run with Claude Sonnet 5.5).
14. The replay of the S23+'s steps is run by the controller after Task 7's code exists, with that code (`ProgressReplay`), and gives counts and booleans only.
15. The live work gets 150 credits and a reserve of 30 for fix rounds; going over needs the controller's approval.
16. Spec 18.8's row R5 says that the A71 is left out because it is away.

**The owner's addition (with the controller's decision):** the history budget is a setting of each provider profile, Automatic (the default) or a number of tokens up to the model's reported window less the reply, so that a model with a 1M window can be used; since the owner's decision of 15 December, Automatic is itself that ceiling, and a chosen number can only be lower. It is decision 1's "The owner's setting" and Task 5B (after Task 5, before Task 6), stored in the profile's encrypted JSON with no schema change (the database stays at version 6); the cost table has two rows for a 1M-window model with about 300,000 tokens of history; D54, spec 10.6 and 11.2 say so; and Task 6's transcript record names the budget in force.
