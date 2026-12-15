# Kestrel on AndroidWorld (Plan 9B) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

This plan is `docs/superpowers/plans/2026-12-15-sp9b-androidworld.md`. It follows process rule 1 (`.superpowers\sdd\ledger\process.md`): it specifies behaviour, not finished code. Each task gives the interfaces that other tasks depend on, the decisions with their reasons, the behaviours that its tests must cover, the files that it owns, and its gate. The implementer writes the code test-first and shows every new test failing (process rule 2).

**Goal:** "Kestrel needs to be better than Coati." (the owner, 2026-12-15, 14:11). Kestrel runs Google's AndroidWorld benchmark as the agent, in Full-auto with screenshots allowed, on a test AVD of its own, measured in the same way as Coati was measured, and the plan improves Kestrel, at the root and for the owner's real phone use, until it beats Coati's 86.5%.

**The target:** a mean success rate above 86.5% on all 116 AndroidWorld tasks over three trials, measured as Coati's paper measured it (the next section). The plan stops when **three full trials in a row, on one unchanged build, each reach more than 86.5%**, so that their mean does too. The trials of the target run with the owner's default Copilot profile.

**How:** first the machinery (Tasks 1 to 6): a benchmark AVD in the registry, a benchmark kind of evaluation session in Kestrel's debug hooks, a fix for the one real conflict between the two (the device's clock, which AndroidWorld sets back to October 2023), the adapter that AndroidWorld calls, and a smoke run. Then a measured improvement loop (Tasks 7 to 19): a first full trial with the owner's default model, one trial with the strongest model that his Copilot offers, a classification of every failure by its root cause, the parts of Coati that Kestrel lacks, each as a task of its own with its own measurement, then rounds of root-cause fixes and full trials until the target is reached. No fix may be specific to the benchmark (decision 16).

**Architecture:** AndroidWorld stays as Google publishes it, at a pinned commit, unpatched. Kestrel's repository adds a thin Python adapter (`tools\androidworld\`), whose agent class hands each task's goal to Kestrel once and returns when Kestrel's run has ended. The adapter does not talk to Kestrel's hooks itself: it calls a new command of `:tools:eval`, `androidworld task`, which already owns the hooks' client, the evaluation sessions, the waits, the guards and the restores. Kestrel's debug hooks gain a benchmark session (Full-auto, screenshots allowed for every app that the code allows at all, a step limit per command, the run's answer text), which only the AVD `kestrel-aw` accepts. Kestrel's network layer gains one rule for the time against which it checks certificates and credentials, so that a test device whose clock was set back on purpose can still reach the owner's provider. One script, `scripts\androidworld.ps1`, installs the pinned Python toolchain, runs AndroidWorld's setup, the smoke run and the trials as a watched run, and writes the results.

**Tech Stack:** Kotlin 2.4.21, kotlinx.serialization 1.13.0, OkHttp 5.5.1, JUnit 4.13.2, PowerShell 7.3, Pester 6.2.0; new for this plan: Python 3.11.9 (python.org's NuGet package for Windows x64), AndroidWorld at commit `55ddaf5e`, its `requirements.txt` resolved into a lock file with hashes, pytest from that lock, and an ffmpeg build pinned by SHA-256.

## What AndroidWorld does, as read at the pin

The controller asked for research first. This is what the implementer needs, read from `google-research/android_world` at commit `55ddaf5edc6f6c25673aed343907d5b9dca66f84` (2026-10-23, "Use typed AdbRequest.InstallApk in adb_utils.install_apk"), the newest commit on 2026-12-15, and from `google-deepmind/android_env` at tag `v1.2.3`, the version that AndroidWorld's `requirements.txt` names. File names are relative to each repository.

- **The suite.** `android_world/task_metadata.json` lists 116 tasks: 61 easy, 36 medium and 19 hard, 19 of them tagged `information_retrieval`. `run.py` builds the suite with `suite_utils.create_suite(registry, n_task_combinations, seed=--task_random_seed (default 30), tasks=--tasks)` and runs it with `suite_utils.run(suite, agent, checkpointer=IncrementalCheckpointer(dir))`.
- **The agent interface.** `android_world/agents/base_agent.py`: an agent subclasses `EnvironmentInteractingAgent(env, name, transition_pause)` and implements `step(goal) -> AgentInteractionResult(done: bool, data: dict)`. `episode_runner.run_episode` calls `agent.reset(start_on_home_screen)`, then `agent.set_max_steps(max_n_steps)`, then `step(goal)` up to `max_n_steps` times, and stops at the first result with `done=True`. A task counts as successful only when the agent said `done` and the task's own check passes: `agent_successful = task_successful if interaction_results.done else 0.0` (`suite_utils._run_task`).
- **The step budget.** `suite_utils._allocate_step_budget(task.complexity)` gives `int(10 × complexity)` steps; the complexities run from 1 to 12, so a task has 10 to 120 steps. Since 18 November 2024 the budgets are about twice a human's average (the README).
- **Answers.** Information-retrieval tasks (`task_evals/information_retrieval/information_retrieval.py`) are judged only by `env.interaction_cache`, which `AsyncAndroidEnv.execute_action` sets from an action of type `answer` (`env/interface.py`: `JSONAction(action_type='answer', text=…)`). `proto_utils.check_agent_answer` splits the text at commas, casts each part to the expected type and compares (fuzzy for strings, with a tolerance for numbers). Each goal names its format, such as "Answer with the titles only. If there are multiple titles, format your answer as a comma separated list." `env.reset` and `task.initialize_task` empty the cache, so an answer counts only when it is given after the reset of its own episode.
- **The clock.** `env/device_constants.py` fixes `DT = 2023-10-15 15:34:00 UTC`. `env_launcher.load_and_setup_env(freeze_datetime=True)` and every task's `initialize_task` (`task_evals/task_eval.py`) turn off `auto_time` and `auto_time_zone`, set the time zone to UTC and 24-hour time, and set the device's date to `DT` through a root shell. The tasks' data and goals depend on that date ("tomorrow", "next week").
- **The environment.** `env_launcher.load_and_setup_env(console_port, emulator_setup, freeze_datetime, adb_path, grpc_port=8554)` connects to a running emulator (android_env's `connect_to_existing`), whose adb port is `console_port + 1` and which must have been started with `-grpc 8554`. The controller (`env/android_world_controller.py`) wraps android_env with `A11yGrpcWrapper(install_a11y_forwarding=True, start_a11y_service=True)`, which downloads `https://storage.googleapis.com/android_env-tasks/2024.05.13-accessibility_forwarder.apk` at every start, installs it, and **sets the secure setting `enabled_accessibility_services` to the forwarder alone** (`com.google.androidenv.accessibilityforwarder/com.google.androidenv.accessibilityforwarder.AccessibilityForwarder`); `refresh_env`, which runs after a failed read of the accessibility tree, does the same again. The forwarder sends the tree to the host over gRPC at `10.0.2.2:<port>`.
- **The setup.** `--perform_emulator_setup` runs `setup.setup_apps`, which first runs `adb root` (`adb_utils.set_root_if_needed`), so it needs an image that allows root: Google APIs, not Google Play. It downloads about 20 APKs from `https://storage.googleapis.com/gresearch/android_world/<file>` into `tempfile.gettempdir()\android_world\app_data` (cached there), installs them, grants their permissions, walks through their first-run screens and saves app snapshots, which every task restores (`app_snapshot.restore_snapshot`). The README says to do it once per AVD.
- **The AVD.** The README asks for a Pixel 6 with Android 13 (API 33), named `AndroidWorldAvd`, started with `-no-snapshot -grpc 8554`. The name is only the README's example; nothing in the code checks it.
- **Results and resume.** `IncrementalCheckpointer` writes one gzipped pickle per task instance, `<task>_<instance>.pkl.gz`, holding the episode's goal, task, step data (the agent's `data` dicts, one per step), success, length, run time, exception and seed. Running again with `--checkpoint_dir` pointing at the folder skips every instance that ended without an exception and runs again those that raised one (an exception means that the run or the check broke, and such an instance is not counted).
- **Windows.** `run.py` computes its flag `--adb_path`'s default when it is imported: `_find_adb_directory()` raises `EnvironmentError` unless adb is in `~/Library/Android/sdk` or `~/Android/Sdk`, which on this PC it is not (`D:\AndroidVMs\SDK`). `run.py`'s `_get_agent` knows only Google's agents. android_env's `EmulatorLauncherConfig.tmp_dir` defaults to `/tmp/android_env/simulator/`, which it does not use when it connects to an existing emulator. AndroidWorld's own temporary files go to `tempfile.gettempdir()`.
- **Python.** The README asks for Python 3.11 (its conda example: 3.11.8). `requirements.txt` pins some packages (`android_env==1.2.3`, `protobuf==5.29.5`, `grpcio-tools==1.71.0`, `numpy==1.26.3`, `pandas==2.1.4`, …) and leaves others open (`google-generativeai`, `IPython`, `opencv-python`, `pydub`, `pytest`, `requests`, `tenacity`, `termcolor`). `setup.py` generates the protobuf bindings of the information-retrieval tasks with `grpc_tools.protoc`. The README asks for ffmpeg, which `pydub` uses for the audio tasks' media.
- **Tasks that matter for Kestrel's rules.** Seven tasks send an SMS: `SimpleSmsReply`, `SimpleSmsReplyMostRecent`, `SimpleSmsResend`, `SimpleSmsSend`, `SimpleSmsSendClipboardContent`, `SimpleSmsSendReceivedAddress` and `MarkorCreateNoteAndSms`. Two record audio (`AudioRecorderRecordAudio`, `AudioRecorderRecordAudioWithFileName`). Four turn Wi-Fi off (`SystemWifiTurnOff`, `SystemWifiTurnOffVerify`, and `TurnOffWifiAndTurnOnBluetooth` does too). Many delete (Expense, Recipe, Markor, Files and calendar tasks).

## Coati, as its paper reports it

Read from "Coati: Host-Grounded Execution for Installable Mobile GUI Agents" (Ying, Shi, Shi and Zheng; arXiv 2611.02644v1, <https://arxiv.org/html/2611.02644v1>). Section numbers below are the paper's.

**How Coati was measured (4.1 and Appendix B).**
- All 116 AndroidWorld tasks, three trials, the mean success rate: **86.5%** (89.7, 87.1 and 82.8; sample standard deviation 3.5). It solved 95 of the 116 tasks in all three trials (pass3 81.9%). 5.4% of its declared completions were false (the evaluator judged them failed). Mean 172 s and 154 thousand tokens per episode.
- The model: **Gemini 3.8 Flash** through Google's API, as the Reasoning model and as the Fast model that runs its verifications and audits. Every compared agent used the same backbone.
- The screen: **the screenshot together with the accessibility tree** (Table 8: "Screenshot + A11y tree"), read through Android's accessibility service only; no ADB and no root writes. The paper credits no task won through ADB, because an installed consumer agent has no such access.
- The configuration: "C2", the Reasoning route on every step and VerifyLoop on. The routed fast executor (a lightweight selector model, Jev) is **not** used on AndroidWorld; the paper measures it only for speed in everyday use. Whether AppMemory learned during the AndroidWorld trials is not stated; AndroidWorld's tasks are first visits.
- The protocol: Android 13 emulator, Pixel 6 profile; AndroidWorld's registry with **seed 30**; the **official step budgets** (about ten steps for a simple task); the **official evaluators**, with their partial scores; a harness that starts each task, waits for the agent, submits the answer of information tasks and calls the evaluator; **a cold restart of the emulator every ten episodes**; an episode is excluded and rerun only when the environment failed before the agent acted (AndroidWorld's own setup raised an error, the agent's driver did not start, or no model response arrived at all); `MarkorCreateFolder` is rerun on every resume, because its folder's name holds the time to the second. The harness refuses to resume an experiment whose task instances, parameters, sources or model configuration differ.

**What makes Coati strong (3.3 to 3.6, 4.2, 4.3, 5, Appendix A and C).**
1. **Hybrid perception.** The tree first, when it holds enough labelled, visible and actionable nodes. For canvases, games and WebViews without semantics, the Fast model parses the screenshot into a compact positional array of elements (normalized bounds, text, function, operations, state; about one to two thousand output tokens). On-device OCR only on unlabelled, non-image nodes, and a conservative repair that never overwrites the model's text (it adds confident lines, fills empty elements, snaps text-like elements to lines with the same content). A parse that fewer than 30% of OCR's texts confirm describes another image and is requested again. On 14 device screens the repair raised elements found from 51.7% to 63.7% and made none worse (Table 7).
2. **VerifyLoop, per action.** After each action, the Fast model compares the screens before and after with the expected outcome that the Reasoning model stated with the action, and returns SUCCESS, FAILED, DRIFTED, UNEXPECTED or UNKNOWN, which conditions the next step. A failure-aware stop counts only consecutive failed attempts of the same action on the same target and the same screen signature.
3. **VerifyLoop, the completion audit.** When the agent claims completion, the Fast model audits the claim against host evidence: the current screen, the last result screen of every other app that the task used, and the record of a delegated loop, compared with the values that the task names. A rejected claim goes back to execution with the reason; an audit that cannot run ends the task as unverified. For information tasks, the audit also reads the answer from the final screen. It rejected 61 claims over three trials, 40 of which were then solved, and cut false completions from 8.0% to 5.4%.
4. **The pre-commit gate.** Before a tap on a control whose label means a commit (submit, save, send, export, confirm, pay), the Fast model checks once whether the screenshot shows every value that the task requires; a missing value escalates the step, and a failed check never blocks.
5. **Loop delegation.** For a repeated operation over list items, the model plans the operation, count, stop condition and scope once; the host applies it item by item, records an item only when verification shows a change, scrolls, and stops at the count, the condition, the list's end or a bounded lack of progress. The loop's record is evidence for the audit, so "every matching item" is not accepted when the loop did not reach the list's end. The paper credits much of Coati's lead to apps whose tasks enter or edit many values (Markor, Recipe, Expense, Tasks: 42 tasks, 33.7 solved per trial against Artemis's 29.3).
6. **AppMemory.** A per-app "living manual" of page landmarks, relations and recovery instructions, bound to the app's package and signature, retrieved as advisory entries; observations are admitted only with visible interface support, the right app, stability across tasks and privacy, and the manual is updated only after the completion audit accepted the task, through a validated edit. It cut a deep route in an unfamiliar app from 18.5 steps to 6 to 7.
7. **From failures to fixes (4.2).** An earlier full trial reached 72.4%. Most of its 32 failures were not reasoning errors: early stops with budget left (14), step exhaustion after launches seen as blank screens (10), and a slider that stopped short of its maximum (2). A same-target stopping rule, a wait until a launched app has rendered, and setting a slider to its extreme recovered 9 of them.
8. **Lessons from deployment (5).** The agent's own touchable overlay made Android mark the nodes under it invisible (2 of 63 nodes kept), so the tree is read while the overlay passes touches; accessibility gestures are ignored by some list views, so a tap that leaves the screen unchanged falls back to the node's click action; taps last 20 ms, because one app dropped presses of 50 ms right after launch; swipes stay out of the system's gesture areas; a check through uiautomator suspends the agent's accessibility service; mixing pixel bounds with normalized coordinates in one prompt made the model copy pixel values; output limits that include thinking tokens cut answers.
9. **Where Coati still failed (Appendix C):** a camera shutter that did not respond and an audit that could not tell a viewfinder before and after a photo; a date picker that hid an event's time; two activity types on one date; a brightness slider that a tap at its end leaves short of the maximum; opening tasks one by one to read their priority until the budget ran out; multi-selection in VLC's file picker.

## Dependencies, as built

The base is `main` at `3e6eb1ac` (the merge of PR #4: clean device gates on hosted KVM, the pinned emulator 37.3.10 for every host, Etar on the clean twin). The worktree is `H:\Code\kestrel-9b` on branch `9b-androidworld`; it is the only writer there. Plan 9A runs in other worktrees and touches none of this plan's files except where the File structure says so.

- **The registry of test AVDs:** `scripts\lib\test-avds.json` (one `image`, `profile`, `emulator`, `hardware` and `launch` block for every AVD; entries with `name`, `role`, `port`, `disposable`, `locks`), read by `scripts\lib\TestAvds.ps1` (`$TestAvdRoles = @('owner', 'clean')`, `ConvertFrom-TestAvdEntries`, `Get-TestAvds`, `Get-SharedTestAvd`, `Test-AvdServesNeed`, `Get-AvdLockPaths`), by `testavds/src/main/kotlin/dev/kestrel/testavds/AvdRole.kt` (`OWNER`, `CLEAN`, `serves`) and by `TestAvds` in `tools\eval`, and by the hosted CI's scripts under `scripts\ci`.
- **Starting and checking AVDs:** `scripts\lib\Kestrel.ps1` (`$KestrelAvdImage`, `$KestrelAvdDevice`, `New-KestrelImageAvd`, `Get-KestrelAvdSettings`, `Start-KestrelEmulator`, `Start-TestAvdProcess`, `$TestAvdColdStartOptions`, `Start-EmulatorProcess`, `Assert-TestDevice -Needs owner|clean`, `Find-EmulatorSerial`), `scripts\create-avd.ps1`, `scripts\start-emulator.ps1`, `scripts\stop-emulator.ps1`, `scripts\cold-boot.ps1`, `scripts\lib\EmulatorCapacity.ps1` (`Assert-EmulatorCapacity`, `Use-EmulatorStartLock`), `scripts\lib\DeviceGuard.ps1` (`Assert-CleanAvd`, `Start-DeviceDataGuard`, `Get-EmulatorSetupProblem`, `Assert-EmulatorHealthy`, `Get-OwnerDataState`, `Use-KestrelForEval`, `Enable-KestrelAccessibilityService`, `Get-AccessibilitySettings`, `Restore-AccessibilitySettings`), `scripts\lib\Session.ps1` (`Enter-AvdLock`).
- **The watchdog:** `scripts\lib\Watchdog.ps1` (`Test-WatchedRun`, `Invoke-WatchedRun`, `Open-WatchNotice`, `Write-OwnerConsole`, `Read-OwnerAnswer`, `Get-ShortDeviceScripts`, `Get-NonDeviceScripts`).
- **The evaluation's sessions and hooks:** `app/src/debug/kotlin/dev/kestrel/app/debug/EvaluationSessions.kt` (`create(overrides, learning)`, `withNew`, `close`), `CustomizationHooks.kt` (`customization-eval do=open --es fixture none --es mode <m>`), `app/src/main/kotlin/dev/kestrel/app/customization/RoundCustomizations.kt` (`RoundOverrides(mode, agentFreeAdded)`, `MODES` with `full-auto`), `app/src/main/kotlin/dev/kestrel/app/agent/eyes/ScreenshotApprovals.kt` (the session's `ScreenshotConsent`), `AgentTaskHooks.kt` (`agent-task -Result -Tag`, `agent-answer`, `agent-state`), `AgentHookAnswers.kt` (`result(...)`: `state= end= steps= workMs= credits= … models= usage= … context= … mode= fronts= path=`), `ConversationHooks.kt` (`conversation-control do=new|limits|…`), the hook `conversation-type`.
- **The agent's limits and ends:** `core/agent/.../goal/GoalLimits.kt` (`replies = 500, workMinutes = 60, credits = 1000`), `loop/Limits.kt` (`Limits`, `Escalate.SWITCHED`), `EndReason` (`FINISHED`, `UNVERIFIED`, `FAILED_BY_MODEL`, `CANCELLED`, `DECLINED`, `HAND_OVER_EXPIRED`, `STOPPED_AT_LIMIT`, `PAUSED_AT_LIMIT`, `INTERRUPTED`, `STUCK`, `INVALID_CALLS`, `PROVIDER`, `NO_PROFILE`, `NO_SCREEN`, `AGENT_FREE`, `PAUSED_TOO_LONG`, `TEST_MODE`, …).
- **`:tools:eval`:** `hook/Hooks.kt` (`conversationType`, `agentTask`, `agentState`, `agentAnswer`, `customizationOpen`, `customizationClose`, `agentLive`, `testMode`, `providerStandin`), `run/Preflight.kt` (test mode on), `run/LiveGate.kt` (a Copilot default profile, the stand-in off, `agent-live` on), `run/AccountGuard.kt`, `run/CleanAvdGuard.kt`, `run/AccessibilitySettings.kt`, `run/EvalPermissions.kt` (the kept set), `run/Restores.kt`, `run/Runner.kt` and `TurnRunner.kt` (the waits for `agent-task`), `run/RunLine.kt`.
- **The network:** `core/privacy/.../network/NetworkGateway.kt`, "the only HTTP client in Kestrel" (OkHttp with the platform's trust, `Proxy.NO_PROXY`, no redirects); `app/src/main/res/xml/network_security_config.xml` (system trust anchors only); `core/providers/.../credentials/CredentialManager.kt` and `client/ProfileClient.kt`, whose `clock` defaults to `System::currentTimeMillis`; `http/ClockSkew.kt` (AWS's signatures only).
- **The design spec:** section 2 (Coati's 86.5%), 6 (devices), 11.6 (screenshots: Android 13 captures the whole display, so Kestrel hides its overlays first), 11.7 (limits), 12.3 (modes and the security floor), 12.7 (test mode), 13.1 (the one HTTP client), 16.5 and 22.9 (the evaluation), 19.1 (results), Appendix B (sources).
- **Kestrel's minSdk is 33,** so Kestrel installs on AndroidWorld's Android 13 image. The database stays at version 6; nothing in this plan changes a table.

## Global constraints

The rules of AGENTS.md hold for every task; this list names the ones that a task meets most often.

- **The owner's hard rule:** no workarounds and no smallest-change fixes; clean code, good architecture and modularity, even when that means a larger change. AndroidWorld is used as published: no patch of its code, no change of its tasks, its clock or its checks. A step that would patch a symptom, on either side, is a fault of the plan: stop and report to the controller.
- **No fix for the benchmark (decision 16):** every change to Kestrel's behaviour is general, at the root, in the right layer, helps the owner's phone, and passes `Assert-BenchmarkBlind`; every review checks it.
- **One rule, one place.** The registry decides which AVD may run what; `:tools:eval` is the one client of Kestrel's hooks (the Python adapter never calls `adb` for a hook); the network time is one rule for certificates and credentials; the pinned versions of the Python toolchain live in one file, `tools\androidworld\toolchain.json`.
- **No tech debt across environments:** one version of each tool. The benchmark runs on this PC only in this plan; its pins (Python, the lock file, AndroidWorld's commit, ffmpeg) are written once and would hold for any later environment unchanged.
- **Never trigger GitHub Actions:** no push, no `gh` call that writes. Commits stay local.
- **Privacy:** kestrel-aw never holds the owner's Google account. AndroidWorld's data on it is generated fixture data, so the benchmark's results may hold the goals and Kestrel's answers to them. They never hold a prompt, a model's reply, a screen's text or a screenshot. Run logs hold AndroidWorld's goals (public fixture text) and the run lines (kinds and counts). The owner's Copilot credential stays inside Kestrel on the device.
- **Debug only:** every new hook and the benchmark clock live in `app/src/debug`; the release audit (`kestrelCheckDebugClassesRelease`) must still say "No debug classes." The release build's network client is the same as today's.
- **Device work** only on the test AVDs of `scripts\lib\test-avds.json`, only through the scripts that AGENTS.md names and this plan adds, and only after `adb -s <serial> emu avd name` named the AVD. Everything of AndroidWorld runs on kestrel-aw only, under its lock `emulator-kestrel-aw.lock` in `H:\Code\kestrel\.superpowers\sdd`; builds take `gradle.lock` too. Check right before each build, inside the locks, that no other agent has uncommitted changes in this worktree. kestrel-aw starts beside another AVD only when `Assert-EmulatorCapacity` allows it.
- **The data checks around every step on kestrel-aw:** before and after, no Google account (`dumpsys account` counts 0 of type `com.google`) and Kestrel's profiles unchanged (`provider-standin` answers `profile=copilot`, the same `id=`, `credential=present`); the scripts and `:tools:eval` make them themselves (Task 1 and Task 3).
- **The watchdog on every long run:** `scripts\androidworld.ps1` is a long device script with the watchdog's entry point; every run of it sets `$env:KESTREL_ALERT_DIR = 'H:\Code\kestrel\.superpowers\sdd\alerts'`. On `STALLED:` (exit code 20) the step stops and the controller gets the evidence; it is never run again before the cause is found.
- **AI Credits:** the owner set no cap for this plan. Every task's credits are recorded, the smoke run's mean gives a projection that the controller reports before trial 1, and each trial prints its running total.
- **Live failures are findings, never retried** to get a pass. AndroidWorld's own resume runs again only instances that raised an exception (a broken run or check, not Kestrel's failure); each such rerun is counted in the results.
- **Tests:** test-first; every new or strengthened test shown failing, before the change or by breaking the code under test on purpose through `files\break-on-purpose.ps1` (session folder) and restoring it; deterministic; never vacuous. JVM tests are T (`:testavds`), V (`:core:privacy`), P (`:core:providers`), G (`:core:agent`), A (`:app:testDebugUnitTest`), E (`:tools:eval`); S are the scripts' Pester tests; Y are the adapter's pytest tests (`scripts\androidworld.ps1 -Command test`).
- **Gradle** only through `scripts\gradle.ps1`, stopped with `scripts\gradle.ps1 --stop`. Run `scripts\test-scripts.ps1` after every change of a script and before each commit, under `gradle.lock`; it also checks the line endings of the new Python and JSON files (`.gitattributes`).
- **Files and commits:** absolute paths under `H:\Code\kestrel-9b` in every file call; `git -C H:\Code\kestrel status --short` is empty when a task ends. Every commit adds its files by path, builds on its own, and ends with `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`. Never push, amend or rebase.
- **The implementer's self-check** (process rule 6) in every report: one rule in two places; a wait or job without a limit; a file written outside the worktree, the results folder or the toolchain's git-ignored folders; an owner value in a test, log or report; a step that changes AndroidWorld.

## Before you start

Task 1 measures the base's counts (the JVM tests of `:testavds`, `:core:privacy`, `:core:providers`, `:core:agent`, `:app:testDebugUnitTest` and `:tools:eval`, and the Pester tests) and records them in `ledger\plan-9b.md`; every later brief gives the measured base, and each task below gives its deltas.

## Not in this plan

- **MiniWoB++** (`--suite_family=miniwob`), AndroidWorld's Docker image and its FastAPI server. The comparison is with Coati's AndroidWorld number.
- **More than one combination per task** (`n_task_combinations` > 1). The published numbers use 1; three trials measure Kestrel's own spread instead.
- **A hosted or Linux run.** No GitHub Actions; the runs need the owner's Copilot profile, which lives on kestrel-aw only.
- **The A71, the S23+ and the other test AVDs.** AndroidWorld wipes and seeds contacts, messages, files and app data, and sets the clock back, so it runs on kestrel-aw alone.
- **Coati's routed fast executor** (a lightweight selector model and Jev). Coati's own AndroidWorld result does not use it: it serves speed in everyday use, not capability, and the paper evaluates AndroidWorld with the Reasoning route on every step. Kestrel's lightweight and versatile models stay as they are; speed is a later plan.
- **Test mode off.** Decision 6: test mode stays on, as D25 asks for every test run; turning it off on kestrel-aw would be the owner's decision.

## Decisions

The controller's decisions 1 to 5 are built in as given, each with its reasons. Decisions 6 to 13 settle the conflicts that the research found.

### 1. A registered benchmark AVD, `kestrel-aw` (the controller's decision)

The registry gains one entry and one role: `kestrel-aw`, role `benchmark`, console port 5570 (serial `emulator-5570`, adb port 5571), lock `emulator-kestrel-aw.lock`, not disposable, with its own image `system-images;android-33;google_apis;x86_64`, its own device profile `pixel_6`, its own gRPC port 8554, and one hardware change, `hw.audioInput=no` (decision 11). Everything else is the shared block: the pinned emulator 37.3.10, 6 CPUs, 4096 MB, the hardware keyboard, `-gpu swiftshader`, `-crash-report-mode disabled`, cold starts only. `scripts\create-avd.ps1 -Name kestrel-aw` makes it, `scripts\start-emulator.ps1 -Avd kestrel-aw` starts it, and the start adds `-grpc 8554` because the entry says so. A run states `-Needs benchmark`; the benchmark AVD serves only such runs, and such runs accept only it.

Reasons: AndroidWorld's tasks, apps and snapshots are built for a Pixel 6 on API 33, and its setup needs `adb root`, which only a Google APIs image allows; the registry is already the one place that decides which AVD may do what, so the image, the profile and the gRPC port belong there rather than in the script that runs AndroidWorld; port 5570 keeps the serial apart from 5554 (kestrel-api37, zoran), 5560 (the twin) and 5580 (the disposable AVD); AndroidWorld's tasks would destroy the data that the owner's AVD and the clean twin's tests rely on, so by name, as `Assert-CleanAvd` does, no other AVD may run them, and no other suite may run on kestrel-aw, whose apps, snapshots and clock are AndroidWorld's. kestrel-aw never holds the owner's Google account. It holds one Copilot profile, which the owner signs in once with his own hands (about 3 minutes, Task 3); no script, test or agent signs anything in there, and none removes or clears the profile.

### 2. Full-auto with screenshots, inside a benchmark session (the controller's decision)

Every AndroidWorld task runs in an evaluation session of its own (spec 22.9.1), opened with the override `mode=full-auto` that sessions already have (`RoundOverrides.MODES`) and a new override `screenshots=all`. With it, the session's `ScreenshotConsent` approves every app for the session's provider, so `look_closer`'s second step sends a screenshot without asking. Every rule that refuses a screenshot before consent is asked stays as it is: no screenshot of an agent-free app, Google Play services, the home screen, the recent apps or a secure window, and none for a model that takes no images. Both overrides, and the session kind `benchmark` that allows them, are refused on every AVD except kestrel-aw. Nothing of the owner's settings changes: a session's overrides live in its own database, which its close deletes, so "putting them back" is closing the session, on every path.

Reasons: the owner asked for the full-auto version of Kestrel with screenshots; an evaluation session is the existing place for safety overrides that must never reach the owner's own rounds; one session per trial with a new conversation per task (decision 7) keeps the tasks independent of each other's allowances and the trials independent of each other; the code's own refusals are part of the product that is measured.

The rules that hold in every mode stay too (spec 12.3): the security floor (payments and credentials are handed over, installing apps, granting permissions and changing security settings are blocked), the hand-over of every call, the confirmation of an action whose category the task's words did not ask for, and test mode (decision 6). An AndroidWorld task that one of them stops is a finding, recorded with the rule's kind (`blocked=` in the task's line), never a failure to hide and never a reason to change the rule.

### 3. The adapter: one step, the whole goal (the controller's decision)

`tools\androidworld\kestrel_agent.py` holds `KestrelAgent(EnvironmentInteractingAgent)`. Its `step(goal)`, at the first call of an episode, runs `:tools:eval`'s `androidworld task` once with the goal and the step limit `self._max_steps`, the task's AndroidWorld budget, which `episode_runner` set with `set_max_steps` right before; the command types the goal into the trial's benchmark session (decision 7), waits until Kestrel's run has ended and returns one JSON line. When the run gave an answer text, the adapter passes it to AndroidWorld as an `answer` action (`env.execute_action(JSONAction(action_type='answer', text=…))`), which sets `env.interaction_cache` for the task's check. It returns `done=True` when Kestrel's run ended as `FINISHED`, `UNVERIFIED` or `FAILED_BY_MODEL`, the ends in which Kestrel itself declared the task done or impossible, as AndroidWorld's agents do with their status action; every other end (a limit, stuck, invalid calls, a block, a provider error) returns `done=False`, as an agent that ran out of steps. The later calls of the same episode, which `episode_runner` makes until its budget is used, return `done=False` at once and touch nothing. A failure of the machinery (the command cannot reach Kestrel, the device is lost, the session cannot be opened or closed, a guard fails) raises an exception, which AndroidWorld records as the instance's `exception_info`, leaves out of the tally and runs again on resume.

Kestrel's limit is its model replies (`GoalLimits.replies`), so the step limit is the budget counted in Kestrel's steps, one per model reply, data tools, `say`, `update_checklist` and `look_closer` included. That is at least as strict as Coati's count, in which each step is one action of the Reasoning model and its verifications are separate calls that use no step. Reasons: Kestrel's loop is the agent under test and must run as the product runs, not be driven one action at a time from outside; AndroidWorld's contract (`done`, the budget, the answer) is kept exactly; mapping Kestrel's own end to `done` keeps "reached the limit" a failure, as for every other agent; no rule of counting is made for the benchmark (decision 16); the difference in what one step is goes into the results' notes.

**The answer.** Kestrel tells the owner things with `say`; its end sentence comes from `finish`'s summary. The run's answer is the text of its last `say`, and when it has none, the summary of its `finish`; `answerFrom=say|summary|none` records which. Reasons: a `say` text is Kestrel's answer to the owner, as the owner would hear it, and the evaluation already treats both texts as what the owner hears (design D29 of sub-project 6); the goal itself states the format; the adapter adds no words to the goal.

**The run line.** Each task's line in `tasks.jsonl` holds Kestrel's run line as `agent-task` answers it (`end`, `steps`, `workMs`, `credits`, `models`, `usage`, `mode`, `fronts`, `path`, `context`) plus the new `switches=` (Task 2), the questions that the run asked by kind, what blocked it, whether the accessibility services had to be set again, the answer and `answerFrom`, and AndroidWorld's verdict. No screen text, prompt or reply.

### 4. The runs, measured as Coati was (the controller's decision, with the owner's target)

First AndroidWorld's setup (`--perform_emulator_setup`) once; then a smoke run of 5 tasks; then full trials of all 116 tasks with `n_task_combinations=1`: trial 1 with the owner's default Copilot profile (the baseline), one trial with the strongest model that his Copilot offers (decision 17), then the improvement loop's trials (decision 19), until three full trials in a row on one unchanged build each reach more than 86.5%. Live on kestrel-aw; no credit cap; the credits of each task recorded. The results go to the git-ignored `eval-results\androidworld-<time>\` (one folder per trial and one for the smoke run), and the plan's final task writes a summary into `docs/evaluation.md`, section 19.1 of the design spec and its references.

Every trial follows Coati's protocol, point by point (the section "Coati, as its paper reports it"):
- AndroidWorld's registry with **seed 30**, `n_task_combinations=1`, all 116 tasks, the **official budgets** and the **official evaluators**, whose partial scores count as they give them;
- the success rate of a trial is the mean of the evaluators' scores over its 116 instances; the target's number is the mean of three trials; pass3 (tasks solved in all three) and the false-completion rate (`done=True` with a score below 1, over all `done=True`) are reported beside it, as in Coati's Table 3;
- **a cold boot of kestrel-aw every ten episodes**: the runner stops after every tenth instance, `scripts\androidworld.ps1` cold-boots kestrel-aw with `scripts\cold-boot.ps1` and resumes from the checkpoint, and the guard runs around each boot;
- an instance is **excluded and rerun only when the environment failed before Kestrel acted**: AndroidWorld's task setup raised an exception, the adapter's command could not start Kestrel's run, or the run ended without one model response (`steps=0` with `end=PROVIDER`); every other end counts, also a provider error after the first response. `MarkorCreateFolder` is rerun on every resume, as in Coati's protocol. The results list each rerun with its reason;
- the trials of one comparison run **one build and one model configuration**: `summary.py` refuses to join trials whose Kestrel commit, AndroidWorld commit, models or app-data lock differ;
- **no ADB for the agent**: Kestrel acts through its accessibility service and its data tools, which are Android APIs that any installed app may use with its permissions; the results name the tasks in which a data tool made the decisive change, so that the reader can compare with Coati's on-screen-only rule.

Reasons: the owner's target is "measured the same way Coati measured it"; every rule above is Coati's own, except the last, where Kestrel as built is an installed agent with Android's APIs and no ADB, which is the line that Coati's paper draws; three trials with the same parameters show how much of the score is chance (Coati's own trials spread from 82.8 to 89.7).

### 5. Devices and capacity (the controller's decision)

kestrel-aw runs under its own lock, `emulator-kestrel-aw.lock` in the main worktree's `.superpowers\sdd`, taken with `Enter-AvdLock` for the whole of each command of `scripts\androidworld.ps1`, and every start of it passes `Use-EmulatorStartLock` and `Assert-EmulatorCapacity`. It may run beside kestrel-api37 or kestrel-api37b only when the capacity check allows. Builds take `gradle.lock` as always, but only while they build: a trial of 8 hours must not hold the build lock. Reasons: the same rules as for the other AVDs (AGENTS.md); the gRPC port 8554 is a host-wide resource, which the registry's uniqueness check and the single benchmark AVD protect.

### 6. Test mode stays on

`:tools:eval`'s preflight turns test mode on for every live series, and the live gate needs it (`LiveGate`, D25: "Test mode is a development setting, and it is on during all testing"). In test mode the safety check allows sending only to the owner's own chats and addresses, so the seven SMS tasks will be blocked (`end=TEST_MODE`, or a blocked step). They count as failed, as AndroidWorld counts them, and the results also give the count of tasks that test mode blocked, so that the reader sees the score's ceiling: at most 109 of 116 (94.0%) while test mode is on.

Reasons: D25 is the owner's rule for every test run, and this plan may not weaken it; the emulator's SMS reaches nobody, so turning test mode off on kestrel-aw alone could be safe, but that is the owner's decision, which the open risks name. The target stays reachable with test mode on, but narrowly: more than 86.5% of 116 needs at least 101 successes, so at least 101 of the other 109 tasks (92.7%).

### 7. One benchmark session per trial, a new conversation per task

`androidworld open` opens one benchmark session for the trial, with an empty store, and `close` closes it, on every path; `androidworld task` starts a new conversation in it for each task (`conversation-control do=new`). Reasons: a conversation's allowance and records carry within a conversation (D33), which would change what the next task may do, so each task gets its own; within a trial, the session is one phone, on which Kestrel's memory and its route memory (Task 12) may learn from one task for the next exactly as they would on the owner's phone, while nothing carries from one trial to the next, because each trial starts with an empty session; AndroidWorld's own state is reset by its tasks. Until Task 12, the session's learning switch is off, as in every session except `learning`'s; from Task 12 on, the trial's session learns as the product does, and the results say for each trial whether it did.

### 8. The clock: one network time, given by the PC

AndroidWorld sets the device to 15 October 2023 before every task, and the tasks depend on that date. Kestrel runs on the device and reaches Copilot over TLS, and Android checks a server certificate against the device's clock: GitHub's certificates of 2026 are not yet valid in 2023, so every model call would fail with a certificate error. Kestrel's credential manager also judges a Copilot token's expiry by the device's clock. The plan first shows the failure on kestrel-aw (Task 3), then fixes it at its root (Task 4): `:core:privacy` gains one rule, the network time (`NetworkTime`), "the time against which Kestrel's network checks certificates and credentials". `NetworkGateway`, the only HTTP client, checks certificate chains against it, with the system's trust anchors (the same as `network_security_config.xml`) and OkHttp's host-name check, and the providers' credential clocks read it. In release builds and in every debug run that sets nothing, it is the device's clock, and the gateway's client is exactly today's. In debug builds only, a benchmark clock can be set by the hook `benchmark-clock`, which kestrel-aw alone accepts: the PC's UTC time at the moment of the call, carried forward by Android's elapsed real time, so that AndroidWorld's changes of the date do not move it. `:tools:eval` sets it before each task.

Reasons: AndroidWorld's clock must stay as published, or the results are not comparable; the conflict is Kestrel's, because Kestrel, unlike the published agents, runs its model calls on the device; the fix keeps every check (the full chain to a system anchor, validity at a true time, the host name), so it weakens nothing, and it lives where the only HTTP client is; a time from the PC, which the operator controls, needs no new network call; a host-side relay, which would end TLS on the PC, was rejected, because the owner's credential and Kestrel's requests would pass through a second program in clear text.

### 9. The accessibility services: Kestrel and the forwarder, both on

AndroidWorld's controller sets `enabled_accessibility_services` to its forwarder alone, at every start and after every failed read of the tree, which turns Kestrel's service off. Android allows several services at once. `androidworld open`, and `androidworld task` before each task, set the setting to Kestrel's service and the forwarder, joined with `:`, read it back, and wait until Kestrel reports its service bound; when the forwarder's refresh had removed Kestrel's, the task's line records `servicesRestored=1`. If AndroidWorld removes Kestrel's service while a task runs, Kestrel's run ends as `NO_SCREEN` or similar, and the task's line names it as an environment finding. The settings that were there before the series come back at its end (`AccessibilitySettings`, as `Use-KestrelForEval` does).

Reasons: AndroidWorld's tree comes from its forwarder, Kestrel's actions from its own service; neither replaces the other; patching android_env's wrapper is not allowed (the owner's rule and the global constraints), and setting both from `:tools:eval`, which already owns the accessibility settings of a series, is one rule in one place.

### 10. Kestrel's voice, the microphone and the keyboard

Kestrel's listening is off for the whole benchmark, and every goal is typed (`conversation-type`), so Kestrel never uses the microphone and never speaks a reply to a typed command (unless "Speak replies to typed commands" is on, which a new evaluation session leaves at its default, off). Reasons: the audio tasks need the microphone; typed goals are repeatable; Kestrel's spoken words would only add audio focus changes to media tasks. This differs from `Use-KestrelForEval`, which turns listening on because `:tools:eval`'s spoken tasks need it; the benchmark's own preflight (Task 3) requires it off instead.

The keyboard stays as the registry gives every AVD (`hw.keyboard=yes`, so Android shows no on-screen keyboard). Reasons: one hardware rule for every AVD; Kestrel types through the accessibility API, not through an input method; AndroidWorld checks the apps' state, not the screen's layout. A task that needs an input method's action key is a finding.

### 11. No microphone input on kestrel-aw

kestrel-aw's entry sets `hw.audioInput=no`. Reasons: without it, the emulator records the PC's microphone, so an audio task would store the sound of the owner's room inside the AVD; no data of the owner's may enter a test AVD. Android still offers the audio recorder app a microphone that gives silence, or none: the smoke run includes `AudioRecorderRecordAudio` to show which, and if the app cannot record, the two audio tasks are recorded as environment findings, not as Kestrel's failures, and the open risks say so.

### 12. Kestrel's overlays

Kestrel's overlays (its bar, its question card and the numbers of `look_closer`'s third step) stay as the product shows them. On Android 13, Kestrel hides them before its own screenshot (spec 11.6). AndroidWorld's checks read app state (databases, settings, files) and, for a few tasks, the accessibility tree through the forwarder, in which an overlay of Kestrel's could appear. A check that fails because of an overlay is a finding. Reasons: the benchmark measures the product; the overlays show only while Kestrel works, and AndroidWorld checks after Kestrel's run has ended.

### 13. AndroidWorld's downloads: verified, not trusted

AndroidWorld downloads its apps and the accessibility forwarder from Google's storage by name, without a version or a hash. The setup (Task 6) records the SHA-256 and size of every file in AndroidWorld's cache and of the forwarder's APK as installed on kestrel-aw in `tools\androidworld\app-data.lock.json`, which is committed; every later run checks the cache and the installed forwarder against it before its first task and refuses on any difference, with the file's name. AndroidWorld's cache lives in the git-ignored `tools\androidworld\.cache\`, because the script sets `TEMP` and `TMP` for the Python process to its `tmp` folder (decision 14). Reasons: one version for every run, as for every other tool; a changed APK would change the benchmark under the trials; the first download is the only version that the plan can know.

### 14. The Python toolchain, pinned in one file

`tools\androidworld\toolchain.json` pins Python 3.11.9 (python.org's NuGet package `python` 3.11.9 for Windows x64, by its URL and SHA-256), AndroidWorld's commit `55ddaf5edc6f6c25673aed343907d5b9dca66f84` with the SHA-256 of GitHub's archive of it, and an ffmpeg release build for Windows x64 by URL and SHA-256. `tools\androidworld\requirements.lock` resolves AndroidWorld's `requirements.txt`, with its open versions fixed, plus pytest, for Python 3.11.9 on Windows x64, with a hash for every file (`pip install --require-hashes`). `scripts\androidworld.ps1 -Command install` downloads and checks each archive, extracts Python into `tools\androidworld\.runtime\python-3.11.9\`, makes the virtual environment `tools\androidworld\.venv\`, installs the lock file, and installs AndroidWorld from its checked archive with `pip install --no-deps --no-build-isolation` (its `setup.py` generates the protobuf bindings with the locked `grpcio-tools`). Each step does only what is missing, so the command can run again. All three folders are git-ignored. Python and ffmpeg are put on the `PATH` of the Python process only.

Reasons: no tool installed into the system or the user profile (AGENTS.md's checks after every agent); 3.11.9 is the newest 3.11 that python.org builds for Windows, and AndroidWorld asks for 3.11; the NuGet package is a full Python with `venv` and `ensurepip`, which installs nothing into Windows; a lock file with hashes is the only way to pin the versions that `requirements.txt` leaves open.

### 15. Kestrel's own runner, not `run.py`

`tools\androidworld\run_kestrel.py` does what `run.py`'s `_main` does, with the same AndroidWorld functions (`env_launcher.load_and_setup_env`, `registry.TaskRegistry().get_registry('android_world')`, `suite_utils.create_suite`, `suite_utils.run` with `IncrementalCheckpointer`), and only two differences: it builds `KestrelAgent`, and it takes the adb path and the console port from the script. Reasons: `run.py` cannot be imported on this PC, because it raises at import while computing its adb flag's default, and it knows only Google's agents; changing it would patch AndroidWorld; the suite, the budgets, the checks and the checkpoints are AndroidWorld's own functions, unchanged.

### 16. No fix for the benchmark: every fix serves the owner's phone (the owner's rule)

Every change that this plan makes to Kestrel's behaviour must be a general improvement, at the root of a cause, in the layer where the cause lives, and must help the owner's real phone use too. **No fix may be specific to the benchmark:** no AndroidWorld task name, no special case for one of its apps (by package, label or screen), no prompt text, tool description, example or hint aimed at its tasks, its goals' wording or its answer formats, no rule that reads the device's clock, AVD or benchmark session to behave differently, and no tuning of a threshold against AndroidWorld's tasks alone. The only benchmark-aware code is the debug-only machinery of Tasks 1 to 5 (the benchmark session, the clock, the answer and transcript hooks), which changes how Kestrel is driven and observed, never what it decides.

It is enforced in four ways:
1. **Structure:** `scripts\test-scripts.ps1` gains a check (`Assert-BenchmarkBlind` in `scripts\lib\AndroidWorld.ps1`, with its Pester test) that fails when a source file of Kestrel's app and core modules, or a prompt, tool description or golden file, holds any of AndroidWorld's 116 task names, the package names of its apps (`tools\androidworld\benchmark-terms.txt`, written from AndroidWorld's `apps.py` and `task_metadata.json` at the pin), "AndroidWorld" or "android_world", outside the allow-listed debug files of the machinery.
2. **Evidence beyond the benchmark:** every fix comes with a test that fails before it on a fixture that is not AndroidWorld's (`:testapp`'s screens, a JVM fixture, or a task of `:tools:eval`'s suite), and with the owner's suite run dry on the clean twin, and live where the fix touches the live path, showing no regression against `eval\baseline.json`.
3. **The reason in the owner's terms:** each fix's brief and commit say which situation on the owner's phone it improves, with an example that is not an AndroidWorld task.
4. **The reviews:** every fix's review (process rules) checks the rule, and the controller rejects a fix that only AndroidWorld would notice.

Reasons: the owner's rule; a benchmark score that comes from fitting the benchmark says nothing about the phone that Kestrel is for; Coati's own fixes (a same-target stop, a wait for a launched app, a slider's extreme) are of this general kind.

### 17. The models: the owner's default first, the strongest once

The trials of the target run with the owner's default Copilot profile as he has set it on kestrel-aw, with its lightweight and versatile models. Right after trial 1, one full trial runs with the strongest model that his Copilot offers as both of the profile's models (`:tools:eval`'s `--model` for the benchmark session's commands; the strongest is the one that Copilot's model list on that day marks as its most capable, which the controller names from the catalog before the trial). When his Copilot also offers Gemini 3.8 Flash, Coati's backbone, one more trial runs with it as both models, so that the results hold a like-for-like number beside the owner's own. Whether the target's trials later use a stronger model as the default is the owner's decision, recorded in the ledger; the stop rule's three trials always run with one configuration.

Reasons: the owner's words ("capability is the goal, and the cost is no obstacle"); the strongest model's trial separates what a better model gives from what Kestrel's agent gives, which the classification needs; Coati's comparison held the backbone fixed, so a trial on its backbone is the fair point of comparison.

### 18. Coati's parts, within Kestrel's rules

Each part of Coati that Kestrel lacks is a task of its own (Tasks 10 to 14), designed for Kestrel's architecture rather than copied, and measured on its own before and after. Each may use a screenshot only where Kestrel's rules allow one: in Full-auto with screenshots (this benchmark's sessions), and on the owner's phone only where he has allowed screenshots for the app (spec 11.6: "Yes", or "always for this app"); never for an agent-free app, Play services, the home screen, the recent apps or a secure window, and never with a model that takes no images. A part that needs a screenshot falls back to what Kestrel does today when it may not take one. A part that changes the design (the spec) names the sections that it amends, and a change of the owner's controls (such as memory that learns without his acceptance) is his decision before it ships, which the task's review asks for.

| Coati's part | What Kestrel has today | Task |
| --- | --- | --- |
| Hybrid perception: a vision model parses the screenshot when the tree is poor; OCR repairs it conservatively | The tree, then on-device OCR of unlabelled parts (`look_closer` step 1), then a screenshot to the model on its request (step 2) | 10 |
| VerifyLoop's completion audit | `finish` must cite elements or data steps, which the host checks in a fresh snapshot (spec 11.8); no check that the claimed state matches the task's values | 11 |
| VerifyLoop per action, failure-aware stop | Progress detection by changed screens and new data (spec 11.7, as plan 9A sets it); no expected outcome, no verdict per action | 12 |
| AppMemory, updated only after a passed audit | Route notes in `finish`, proposed twice and accepted by the owner as suggestions (plans 8E and 8H) | 13 |
| Pre-commit gate; loop delegation; the deployment lessons (launch rendering, click fallback, overlay touchability, slider extremes) | The safety check's re-read before a send, save or OK (spec 12.4), not a check of the task's values; no loops; the lessons unchecked | 14 |

### 19. The improvement loop

After trial 1 and the strongest model's trial, **every failed instance is classified by its root cause** (Task 9), from its line, its transcript (the debug-only export of a benchmark session, Task 2) and AndroidWorld's evaluator, into one of these classes: **perception** (Kestrel did not see what the screen showed), **action** (the right action did not take effect), **planning** (the wrong action or order), **memory** (a fact or the route was lost or not known), **verification** (a false or missed completion, or a wrong answer read), **limits** (the budget or a stop rule ended a run that was progressing), **the safety rules** (a rule that holds in every mode, or test mode), **the model** (a fault that the strongest model does not make, with nothing in Kestrel to change), **the adapter or the machinery**, and **AndroidWorld itself** (its setup, its evaluator or its environment, judged against the evaluator's code at the pin). Each class has a count per trial, and each cause a short description that names Kestrel's layer.

The causes are then fixed by size and by layer, never per task: the Coati parts first (Tasks 10 to 14, each re-measured), then rounds of root-cause fixes (Task 15) for the causes that remain, each fix test-first under decision 16, each round ended by a full trial. The loop **stops** when three full trials in a row on one unchanged build each reach more than 86.5% (Task 16). It also stops and reports to the controller, who asks the owner, when two rounds in a row raise the mean of their trials by less than one task (0.86 points), or when the remaining failures are only in the classes the safety rules, the model and AndroidWorld itself, which Kestrel may not or cannot change.

Reasons: the owner's goal and structure; Coati's own path from 72.4% to 86.5% came from classifying failures and fixing general causes; one rule for stopping keeps a lucky trial from ending the loop.

## Conflicts between AndroidWorld and Kestrel

| Conflict | What happens | Decision |
| --- | --- | --- |
| The clock, set to 15 October 2023 before every task | Android refuses Copilot's certificates as not yet valid; Copilot tokens look valid for years | Decision 8: one network time, the PC's, debug-only on kestrel-aw; shown failing first (Task 3), fixed in Task 4 |
| Two accessibility services | The forwarder's wrapper sets the setting to itself alone, at every start and every refresh | Decision 9: both on, set by `:tools:eval` before each task, recorded when restored |
| The forwarder app and its gRPC | Needs `-grpc 8554`, networking on, and the host reachable at `10.0.2.2` | Decision 1: the registry's `grpcPort`, added by the scripts' start; the setup check reads it in qemu's command line |
| Root and the image | Setup runs `adb root`, which Google Play images refuse | Decision 1: a Google APIs image for kestrel-aw only |
| The keyboard | AndroidWorld types with `adb input`, Kestrel through the accessibility API | Decision 10: the registry's hardware keyboard, as on every AVD; an IME action that a task needs is a finding |
| Kestrel's overlays | Visible while Kestrel works; Android 13 screenshots hold the whole display | Decision 12: unchanged; Kestrel hides them for its own screenshot; an overlay in a check is a finding |
| The voice and the microphone | Kestrel's listening would hold the microphone; the emulator would record the PC's room | Decisions 10 and 11: listening off, typed goals, `hw.audioInput=no` |
| Test mode | Blocks the seven SMS tasks | Decision 6: stays on (D25); the count of blocked tasks is reported |
| Confirmations, hand-overs and questions with nobody to answer | A confirmation, a hand-over, `ask_user` or "Continue?" would wait for minutes | `androidworld task` answers each one at once with the effect of silence (Task 2's `timeout` answer) and records its kind |
| Safety rules that hold in every mode | Permission dialogs and payment screens are handed over; unasked categories need a confirmation | Decision 2: unchanged; recorded as `blocked=` findings |
| Wi-Fi off tasks | Kestrel's model calls need the network | The emulator keeps its mobile data when Wi-Fi is off; the smoke run includes `SystemWifiTurnOff` to show it; a cut connection is a finding |
| Memory and learning across tasks | Route notes, memory and found contacts could help later tasks | Decision 7: one session per trial, empty at its start, learning as on a phone within it; nothing carries between trials |
| Unpinned downloads | APKs and the forwarder change without notice | Decision 13: recorded once, checked before every run |
| Windows | `run.py` fails at import; temp files go to the user's TEMP | Decision 15 and 14: Kestrel's runner; TEMP in the git-ignored cache |
| `adb root` restarts adbd | A watchdog probe may see the device briefly offline | `androidworld.ps1` opens a watch notice around the setup and each run's first connection |

## File structure

| File | Task | What changes |
|---|---|---|
| `scripts\lib\test-avds.json`, `scripts\lib\TestAvds.ps1`, `scripts\lib\Kestrel.ps1` (image, profile, settings, start), `scripts\lib\DeviceGuard.ps1` (setup check, benchmark data guard), `scripts\create-avd.ps1`, `start-emulator.ps1`, `stop-emulator.ps1`, `cold-boot.ps1`, `install.ps1`, `hook.ps1`; `testavds/.../AvdRole.kt`; `TestAvds` in `tools\eval` and the readers in `scripts\ci` (new fields only); their tests; `docs/testing.md` (the test AVDs), `AGENTS.md` | 1 | The benchmark AVD |
| `app/src/main/.../customization/RoundCustomizations.kt` (`screenshots`), `app/src/main/.../agent/eyes/` (the session's consent), `app/src/debug/.../EvaluationSessions.kt`, `CustomizationHooks.kt`, `AgentTaskHooks.kt`, `AgentHookAnswers.kt`, the `conversation-type` hook, `app/src/debug/.../BenchmarkDevice.kt` (new); `core/agent/.../report` (`switches`), `loop/TaskRun.kt` (its count); their tests | 2 | The benchmark session |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/androidworld/` (new: `AndroidWorldCommand.kt`, `BenchmarkPreflight.kt`, `BenchmarkTask.kt`, `BenchmarkAvdGuard.kt`, `TaskLine.kt`), `hook/Hooks.kt` (new calls), `command/Arguments.kt`, `ListCommand.kt`; `scripts\androidworld.ps1` (new: `profile`, `probe`), `scripts\lib\AndroidWorld.ps1` (new), `scripts\lib\EvalTool.ps1` (new, `Get-EvalToolCommand`, shared with `scripts\eval.ps1`), `scripts\lib\Watchdog.ps1` (none: `androidworld.ps1` is a long script); their tests | 3 | The `:tools:eval` commands and the owner's sign-in |
| `core/privacy/.../network/NetworkTime.kt` (new), `TimedTrustManager.kt` (new), `NetworkGateway.kt`; `core/providers/.../credentials/CredentialManager.kt`, `client/ProfileClient.kt` (their clock); `app/src/main/.../AppGraph` (one `NetworkTime`); `app/src/debug/.../BenchmarkClock.kt` (new), the hook `benchmark-clock`; `BenchmarkTask.kt` (sets it); their tests | 4 | The network time |
| `tools/androidworld/` (new: `kestrel_agent.py`, `run_kestrel.py`, `kestrel_tool.py`, `summary.py`, `toolchain.json`, `requirements.in`, `requirements.lock`, `benchmark-terms.txt`, `tests/`), `scripts\androidworld.ps1` (`install`, `test`, `setup`, `run`, `results`), `scripts\lib\AndroidWorld.ps1` (with `Assert-BenchmarkBlind`), `scripts\test-scripts.ps1` (runs it), `.gitignore`, `.gitattributes` (`*.py`); their tests | 5 | The adapter, the runner and the toolchain |
| `tools/androidworld/app-data.lock.json` (new) | 6 | The setup's record |
| `tools/androidworld/causes.py` (new: the classification's records and counts), `tools/androidworld/tests/` | 9 | The failures' root causes |
| `core/agent/.../observe/` (the poor-tree rule, `VISION` lines), `core/agent/.../port/ScreenParsePort.kt` (new), `app/src/main/.../agent/eyes/VisionParser.kt` (new), `OcrRepair.kt` (new), `prompt/` (the parse's own prompt); `:testapp`'s parse fixtures; their tests | 10 | Vision parse when the tree is poor |
| `core/agent/.../loop/CompletionAudit.kt` (new), `loop/ResultScreens.kt` (new), `loop/TaskRun.kt` (`finish`'s path), `prompt/` (the audit's prompt); their tests | 11 | The completion audit |
| `core/agent/.../loop/ActionVerdict.kt` (new), `loop/Progress.kt`, `loop/Limits.kt`, `tools/Tools.kt` (`expect`), `tools.jsonl`; their tests | 12 | Verification per action |
| `core/customization/...` (route memory), `core/agent/.../guidance/`, `app/src/main/.../customization/` (the Customizations screen's list and the setting); their tests | 13 | Route memory after a passed audit |
| `core/agent/.../loop/CommitCheck.kt` (new), the safety check's commit labels (one list, `:core:safety`); their tests | 14 | The pre-commit check |
| `core/agent/.../loop/RepeatRun.kt` (new), `tools/Tools.kt` (`repeat`), `tools.jsonl`; `:testapp`'s list fixture; their tests | 15 | Loops over list items |
| The layers that each lesson names (`:core:screen`'s actions, `:app`'s overlay, `:core:providers`' request settings); their tests | 16 | Coati's deployment lessons, checked |
| The layers that each round's causes name | 17 | Root-cause fixes |
| `docs/evaluation.md`, `docs/superpowers/specs/2026-11-12-kestrel-design.md` (6, 11.3, 11.6, 11.7, 11.8, 11.9, 12.4, 13.1, 16.5, 19.1, Appendix B, and the sections that Tasks 10 to 17 amend), `docs/testing.md` (the AndroidWorld section), `README.md` (the scripts' paragraph) | 1, 10 to 17, 19 | The results and the documents |

## The order of the tasks and their dependencies

One writer works in this worktree, and every device step builds the worktree as it is, so the tasks run **strictly one after the other**, each starting after the previous task's commit: 1 to 19 in order. Plan 9A changes `:core:agent`'s history, progress and tools; before Task 10, the controller merges `main` with plan 9A into this branch (a merge, never a rebase), and Tasks 10 to 17 build on 9A's `HistoryBudget`, `Progress` and `Tools` as merged.

| Task | Needs | Why |
|---|---|---|
| 1 | – | Every device step needs kestrel-aw and the scripts that accept it |
| 2 | 1 | The benchmark session checks the AVD's name |
| 3 | 2 | Its commands use the session's hooks; its gate signs in the profile and shows the clock's failure |
| 4 | 3 | The fix needs Task 3's reproduction and its `probe` |
| 5 | 4 | The adapter calls `androidworld task`, which sets the network time |
| 6 | 5 | The setup and the smoke run need the adapter and the toolchain |
| 7 | 6 | The baseline needs a smoke run without a fault of the machinery |
| 8 | 7 | The strongest model's trial uses trial 1's build, so the two differ only by the model |
| 9 | 7, 8 | The classification reads both trials |
| 10 | 9, 9A merged | Perception, measured against Task 9's perception class |
| 11 | 10 | The audit reads the observation, with Task 10's lines |
| 12 | 11 | Verdicts per action feed the audit's evidence and share `TaskRun` with Task 11 |
| 13 | 11 | Route memory learns only after a passed audit |
| 14 | 12 | The commit check runs where Task 12's verdicts are made |
| 15 | 12, 14 | A loop records an item only on a verified change, and each commit in it passes the commit check |
| 16 | 15 | The lessons are checked on the agent as Tasks 10 to 15 left it |
| 17 | 16 | Rounds start from a full trial of Tasks 10 to 16's build |
| 18 | 17 | The stop rule's trials run on the round's frozen build |
| 19 | 18 | Its results |

## Task 1: The benchmark AVD `kestrel-aw` in the registry

**Spec:** 6 (devices), 16 (testing); `docs/testing.md`, the test AVDs.

**Interfaces:**
- `scripts\lib\test-avds.json` gains the entry `{ "name": "kestrel-aw", "role": "benchmark", "port": 5570, "disposable": false, "locks": ["emulator-kestrel-aw.lock"], "image": "system-images;android-33;google_apis;x86_64", "profile": "pixel_6", "grpcPort": 8554, "hardware": { "audioInput": "no" } }`. The top-level `image`, `profile` and `hardware` stay the defaults of entries that do not name their own; an entry's `hardware` names only the keys that it changes.
- `TestAvds.ps1`: `$TestAvdRoles = @('owner', 'clean', 'benchmark')`; `ConvertFrom-TestAvdEntries` returns also `Image`, `Profile`, `GrpcPort` (`$null` without one) and `Hardware` (the merged block). It refuses a gRPC port outside 1024 to 65535 or used twice, a `grpcPort` on an entry whose role is not `benchmark`, a benchmark entry without one, more than one benchmark entry, a disposable benchmark entry, and an unknown hardware key. `Test-AvdServesNeed -Role -Needs owner|clean|benchmark`: `benchmark` is served only by the benchmark role, which serves nothing else; the rules for `owner` and `clean` are unchanged otherwise. `Get-BenchmarkAvd` returns the one entry or `$null`.
- `Kestrel.ps1`: `New-KestrelImageAvd -Avd <entry>` takes the entry's image and profile; `Get-KestrelAvdSettings -Avd <entry> [-New]` adds `hw.audioInput` for kestrel-aw; `Get-KestrelAvdImageFolder -Avd <entry>`; `Start-TestAvdProcess` adds `-grpc <GrpcPort>` for an entry that has one; `Assert-TestDevice -Needs benchmark` accepts only kestrel-aw, and `-Needs owner|clean` refuse it with the reason "kestrel-aw runs only AndroidWorld (docs\testing.md, the test AVDs)". `Assert-SameTestDevice` takes the same values.
- `DeviceGuard.ps1`: `Get-EmulatorSetupProblem` also names a missing or different `-grpc <port>` in qemu's command line for an entry with a gRPC port. `Get-BenchmarkAvdState -Serial` reads the number of Google accounts and Kestrel's profiles (as `Get-OwnerDataState`); `Assert-BenchmarkAvd -Serial -Before <state>` refuses when the AVD holds a Google account, and after a step when the default profile's kind, ID or credential changed or a profile was added or removed. `Start-DeviceDataGuard` uses it for the benchmark role, so every script that uses the guard checks kestrel-aw in the same way. `Assert-EmulatorHealthy` measures kestrel-aw as it measures kestrel-api37.
- `create-avd.ps1 -Name kestrel-aw` installs kestrel-aw's image and platform with sdkmanager when they are missing, installs the pinned emulator, makes the AVD from its own image and profile, writes the settings (6 CPUs, 4096 MB, the keyboard, `hw.audioInput=no`), and sets up nothing else: no clean-AVD apps, no account, no profile.
- The scripts that accept kestrel-aw: `start-emulator.ps1`, `stop-emulator.ps1`, `cold-boot.ps1` (its checks around the boot: no Google account, the profile unchanged, `pm path dev.kestrel` when it was installed), `install.ps1` (as for a clean AVD: Kestrel, never `-TestApp`), `hook.ps1` (with `provider-delete`, `provider-clear` and every hook that removes or replaces a profile refused there, as on kestrel-api37), and `androidworld.ps1` (Task 3). Every other script refuses it through its `-Needs`.
- `AvdRole.kt`: `BENCHMARK("benchmark")`; `serves(needs)` as `Test-AvdServesNeed`. `TestAvds` in `tools\eval` reads the new fields; `scripts\ci`'s readers ignore the benchmark entry and never create or start it.

**Decisions:**
- The image, the profile and the gRPC port are fields of the entry, not of the script that runs AndroidWorld. Reason: the registry is the one place that says how a test AVD is made and started, and the setup check must know the rule to refuse a kestrel-aw that runs without it.
- Only one benchmark AVD. Reason: AndroidWorld's gRPC port is fixed at 8554 on the host, so two could not run at once.
- kestrel-aw's data guard is its own, not the clean check. Reason: it holds a Copilot profile, which the clean check refuses, and like kestrel-api37 its profile must never change unnoticed.

**Behaviours to test:**
1. (S) `ConvertFrom-TestAvdEntries` reads the registry with kestrel-aw and gives its image, profile, gRPC port and merged hardware; each refusal of the Interfaces gives its reason.
2. (S) `Test-AvdServesNeed` for every pair of the three roles and the three needs.
3. (S) `Assert-TestDevice` with fake adb answers: `-Needs benchmark` accepts kestrel-aw and refuses kestrel-api37 and kestrel-api37b; `-Needs owner` and `-Needs clean` refuse kestrel-aw with the reason.
4. (S) `Start-TestAvdProcess`'s argument list for kestrel-aw holds `-port 5570`, `-grpc 8554` and the cold-start options; for kestrel-api37b it holds no `-grpc`.
5. (S) `Get-EmulatorSetupProblem` names kestrel-aw's qemu without `-grpc 8554` and with `-grpc 8555`.
6. (S) `New-KestrelImageAvd` and `Get-KestrelAvdSettings` use kestrel-aw's image, profile and `hw.audioInput=no`, and the owner's AVD's settings stay byte for byte as before.
7. (S) `Assert-BenchmarkAvd` refuses one Google account, a changed profile ID and a missing credential, and passes an unchanged state.
8. (S) `hook.ps1` refuses `provider-delete` on kestrel-aw.
9. (T) `AvdRole.serves` for every pair, and `named("benchmark")`.
10. (E) `TestAvds` reads the registry with the new entry, and a command that needs a clean AVD refuses kestrel-aw.

**Owns:** the files of row 1 of the File structure, apart from the documents' later sections.

**Gate:**
1. `scripts\gradle.ps1 :testavds:test :tools:eval:test`, then `--stop`; `scripts\test-scripts.ps1`. Counts: S +8, T +1, E +1 at least.
2. Under `emulator-kestrel-aw.lock`: `scripts\create-avd.ps1 -Name kestrel-aw`; `$serial = scripts\start-emulator.ps1 -Avd kestrel-aw` (the capacity check passes or the step waits until the other AVDs are closed); `adb -s $serial emu avd name` says `kestrel-aw`; `getprop ro.build.version.sdk` is 33; `getprop ro.product.model` names the emulator's Google APIs build; qemu's command line holds `-grpc 8554`, `-gpu swiftshader`, `-crash-report-mode disabled` and both cold-start options; `adb -s $serial root` answers that adbd runs as root, then `adb -s $serial unroot`; `dumpsys account` counts no `com.google` account; `scripts\cold-boot.ps1 -Serial $serial` passes; `scripts\stop-emulator.ps1 -Serial $serial`.
3. `docs/testing.md` (the test AVDs' table and rules: what kestrel-aw holds, what may run there, its lock, its owner step) and `AGENTS.md` (one paragraph with the same rules) are written in this task. Commit:
```
feat(scripts): kestrel-aw, the registry's benchmark AVD for AndroidWorld (plan 9B, Task 1)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 2: The benchmark session in Kestrel's debug hooks

**Spec:** 11.6 (screenshots), 11.7 (limits), 12.3 (modes), 22.9.1 (evaluation sessions).

**Interfaces:**
- `RoundOverrides` gains `screenshots: ScreenshotScope = ScreenshotScope.ASKED` with `ALL_APPS` (`screenshots=all`). A session's `ScreenshotConsent` is `SessionScreenshotConsent(approvals, scope)`: with `ALL_APPS`, `approved(package, provider)` is true for every package; with `ASKED` it is today's `ScreenshotApprovals`. The rules that refuse a screenshot before consent is asked stay where they are, and a test proves that they still refuse with `ALL_APPS`.
- `BenchmarkDevice` (debug): whether this device is the registry's benchmark AVD, read once from `ro.boot.qemu.avd_name` and compared with the name `kestrel-aw` (a constant that a test ties to the registry's entry).
- `customization-eval do=open --es fixture none --es mode full-auto --es screenshots all --ez benchmark true`: a benchmark session. `screenshots` and `benchmark` are refused on any device that `BenchmarkDevice` does not accept, and `screenshots=all` is refused without `benchmark`. The session is marked as a benchmark session in its own settings.
- `conversation-type ... --ei replies <n>`: in a benchmark session only, `n` from 1 to 500, the command's round limits are the Conversations page's with `replies = n`. Refused elsewhere.
- `agent-answer -Tag k --es answer timeout`: in an evaluation session only, ends the tagged task's open question at once as the end of its wait would: a confirmation counts as not given (as silence), a hand-over ends as `HAND_OVER_EXPIRED`, "Continue?" at a limit pauses the round (`PAUSED_AT_LIMIT`), `ask_user` gets no answer, and "I'm not getting anywhere. Should I keep trying?" ends the task as stuck. It answers `answered tag=<k> asking=<kind> channel=timeout`.
- `agent-task -Result -Tag k --ez answer true`: for a command of a benchmark session only, adds `answerFrom=say|summary|none answer=<base64 of the UTF-8 text>` (empty for none) to the line; elsewhere it refuses. The rule that picks the text is one function, `BenchmarkAnswer.of(said, summary)`.
- Every `agent-task` line gains `switches=<n>`, the number of switches to the versatile model in the run (`TaskReport.switches`), counted where `Escalate.SWITCHED` and a provider error's switch happen.
- `benchmark-transcript -Tag k --es into <device path>`: for a command of a benchmark session only, writes the command's whole run as JSON lines into a file under Kestrel's debug export folder, from which `:tools:eval` pulls it: each request's messages as sent (system prompt, observations, tool results, the screenshots replaced by their size), each reply with its tool call, each step's result line, the safety check's decision and the end. Refused elsewhere. Screenshots are never written (spec 11.6, D35).

**Decisions:**
- The answer text leaves the device only for a benchmark session. Reason: the hooks never answer with screen text or a `say` text for the owner's data (spec 14.2, the hooks' rule); on kestrel-aw every value is AndroidWorld's fixture data. The same holds for the transcript, which the classification of failures needs (decision 19), because a run line's kinds and counts cannot show why a run failed.
- `timeout` gives the effect of silence at once instead of an invented answer. Reason: nobody is there to answer, and AndroidWorld's agents cannot ask; silence is what Kestrel's design already defines for "no answer", and waiting 30 s to 3 minutes for it would only cost time.
- The step limit is a command's override, not a change of the owner's page. Reason: each task has its own budget, and the Conversations page is the owner's setting.

**Behaviours to test:**
1. (A) `SessionScreenshotConsent` with `ALL_APPS` approves any package; with `ASKED` it reads the session's approvals as before.
2. (G or A, wherever the refusals live) With `ALL_APPS`, the home screen, the recent apps, an agent-free app, Google Play services and a secure window still get no screenshot, and a model without images gets none.
3. (A) `open` with `benchmark` or `screenshots=all` on a device named otherwise is refused and creates no session; `screenshots=all` without `benchmark` is refused.
4. (A) `conversation-type --ei replies 3` in a benchmark session ends the scripted run after 3 replies at its limit; outside a benchmark session, and with 0 or 501, it is refused.
5. (A) `timeout` for a confirmation, a hand-over, `ask_user`, "Continue?" and the stuck question gives the same end as each wait's end, which the existing tests of those waits state.
6. (A) `BenchmarkAnswer.of`: the last of several `say` texts; the summary when there is no `say`; none when there is neither; non-ASCII text survives base64; the answer is refused for a command outside a benchmark session.
7. (G) A scripted run with one switch to the versatile model reports `switches=1`, and a run without one `switches=0`.
8. (A) `benchmark-transcript` writes every request, reply and step of a scripted run in order, with each screenshot replaced by its size, and is refused for a command outside a benchmark session.
9. The release audit still says "No debug classes."

**Owns:** row 2 of the File structure.

**Gate:**
1. `scripts\gradle.ps1 :core:agent:test :app:testDebugUnitTest kestrelCheckDebugClassesRelease`, then `--stop`. Counts: A +7, G +1 at least.
2. On kestrel-aw (lock held; `scripts\install.ps1 -Serial emulator-5570`): with the stand-in profile (`scripts\hook.ps1 -Serial emulator-5570 provider-standin -On true`, put back afterwards), `customization-eval do=open` with the benchmark extras answers a session; the same on kestrel-api37b (lock held) is refused. No live call in this task. Commit:
```
feat(debug): benchmark sessions on kestrel-aw: full-auto with screenshots, a step limit, the run's answer (plan 9B, Task 2)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 3: The `:tools:eval` commands, the owner's sign-in and the clock's failure shown

**Spec:** 16.5 and 22.9 (the evaluation's live runs); D25 (test mode).

**Interfaces:**
- `scripts\eval.ps1 androidworld <do> --device <serial> ...`, each refusing every AVD but the benchmark AVD, and every other command of `:tools:eval` refusing kestrel-aw (`AvdRole.BENCHMARK`):
  - `open`: the series' preflight (`BenchmarkPreflight`): the device is kestrel-aw; `BenchmarkAvdGuard.before` (no Google account; Kestrel answers its profiles; the default is a Copilot profile with its credential); the installed Kestrel is this worktree's build (`state`'s commit); test mode on (`Preflight`'s rule); the live gate (`LiveGate`); listening off and checked off; the evaluation's kept set (`EvalPermissions`); Kestrel's accessibility service on, together with the forwarder's when the forwarder is installed (decision 9), read back; then the trial's benchmark session, opened with Task 2's extras (`--learning` opens it with the session's learning switch on, from Task 13 on; `--model <id>` makes every command of the series use that model as both of the profile's models, decision 17). It writes the session's ID and the series' configuration (Kestrel's commit, the models, the learning switch) into the results folder, and pushes a restore for each change onto a restore file there, so that `close`, a later `open` or the operator can put the device back after a crash of the PC side.
  - `task --goal-file <path> --replies <n> --out <path> [--clock-utc <ms>]`: one AndroidWorld task, as decision 3 and 7 say: the services checked and set again if needed; a new conversation in the trial's session; the goal typed with `conversation-type --ei replies n` and the live flag; a wait that reads `agent-state` every 5 s and answers each question with `timeout`, recording its kind; the result with `--ez answer true`; the transcript pulled into the results folder (`benchmark-transcript`, Task 2); `BenchmarkAvdGuard.after`. It writes one JSON object (`TaskLine`) to `--out` and prints a progress line every 60 s while it waits. The wait has a limit: Kestrel's own 60 working minutes plus 15 minutes; past it, the command sends `goal-control do=stop-typed`, records `end=WAIT_LIMIT` and fails as a fault of the machinery (exit code 3).
  - `probe [--frozen-date]`: one fixed task, "Open the Clock app.", with 10 replies, in a session of its own, written as a `TaskLine` to the console; with `--frozen-date` it first sets the device's clock as AndroidWorld does (`auto_time` and `auto_time_zone` off, time zone UTC, the date 2023-10-15 15:34 UTC through `adb root`), and puts the clock back afterwards (`auto_time` and `auto_time_zone` on, the time zone that it read).
  - `close`: closes the trial's benchmark session, runs the restores of `open` in reverse order, and checks `BenchmarkAvdGuard.after`.
- `TaskLine` (JSON, one object): `end`, `done` (decision 3's mapping, one function), `steps`, `workMs`, `credits`, `models`, `usage`, `switches`, `mode`, `context`, `fronts`, `path`, `answerFrom`, `answer`, `asked` (kinds in order), `blocked` (the safety rule or test mode by kind), `servicesRestored`, `error` (the provider error's kind, when the run ended as `PROVIDER`), `fault` (a fault of the machinery, else null).
- `scripts\lib\EvalTool.ps1`: `Get-EvalToolCommand` gives the java executable, the class path and the main class of `:tools:eval`'s installed copy, building it first when its sources are newer (the rule that `scripts\eval.ps1` has today, moved here; `eval.ps1` uses it unchanged).
- `scripts\androidworld.ps1 -Command profile|probe [-FrozenDate]`: a long device script with the watchdog's entry point (`-Serial` is the benchmark AVD's serial from the registry); it takes `emulator-kestrel-aw.lock`, starts kestrel-aw when needed, checks its name, setup and health, and runs the guard before and after. `profile` checks first whether the default profile is a Copilot profile with its credential, and asks the owner only when it is not: it puts `auto_time` back on, closes kestrel-aw and starts it with `-Window`, installs Kestrel when it is missing, asks the owner (`Read-OwnerAnswer`) to sign in to Copilot in Kestrel's Providers page and to make it the default, checks `provider-standin`, and closes and starts kestrel-aw again without a window. `probe` runs `eval.ps1 androidworld open`, `probe`, `close`.

**Decisions:**
- The adapter's bridge to Kestrel is `:tools:eval`, not Python. Reason: the hooks' client, its quoting, its waits, its refusals and the restores of a series exist there once; a second client in Python would be a second rule.
- The guard after each task, not only after the series. Reason: a profile that changes in the middle of a trial of 8 hours must stop it at once.
- The reproduction uses the real provider. Reason: the failure is the TLS check of the real certificates; a stand-in would not show it.

**Behaviours to test:**
1. (E) `task` with a fake device and fake hooks: it starts a new conversation in the series' session, types the goal with the replies, answers a confirmation and an `ask_user` with `timeout` and records both kinds, reads the answer, pulls the transcript, and writes the `TaskLine`; a failure while typing and the wait limit end as faults of the machinery and leave the session open for `close`.
2. (E) The `done` mapping for every `EndReason`.
3. (E) `open` refuses kestrel-api37 and kestrel-api37b, a device with a Google account, a stand-in or missing profile, and listening that stays on; it opens one benchmark session with the configuration's extras; its restores, the session's close among them, run in reverse order on `close` and after a failure in the middle of `open`.
4. (E) The services rule: a setting with only the forwarder becomes both, joined with `:`, and the task records `servicesRestored=1`; a setting with both is left as it is.
5. (E) `BenchmarkAvdGuard.after` fails on a changed profile ID and on a Google account.
6. (E) `probe --frozen-date` sets the four settings and the date in AndroidWorld's order and puts the clock back also when the task fails.
7. (E) `suite`, `run` and `poison` refuse kestrel-aw.
8. (S) `androidworld.ps1 -Command profile` asks nothing when the profile is there, and asks once when it is not; it refuses without the lock; `Get-EvalToolCommand` gives the same command line that `eval.ps1` used before.

**Owns:** row 3 of the File structure.

**Gate:**
1. `scripts\gradle.ps1 :tools:eval:test`, then `--stop`; `scripts\test-scripts.ps1`. Counts: E +7, S +2 at least.
2. **The owner's one step (about 3 minutes):** `scripts\androidworld.ps1 -Command profile`. The script asks him to sign in to Copilot in Kestrel on kestrel-aw's window and to make the profile the default; it checks the result and records the profile's `id=` in the ledger (the ID only). This is the only owner step of the plan.
3. `scripts\androidworld.ps1 -Command probe`: with the real date the probe passes (`end=FINISHED`, the Clock app in `fronts=`, its credits recorded).
4. **The failure, shown:** `scripts\androidworld.ps1 -Command probe -FrozenDate`. Expected: `end=PROVIDER` with an `error=` kind of a TLS or certificate failure and 0 credits. The ledger records the line. Any other result is reported to the controller before Task 4 starts, because decision 8 rests on it.
5. `git -C H:\Code\kestrel status --short` is empty. Commit:
```
feat(eval): androidworld open, task, probe and close on kestrel-aw, and the owner's sign-in there (plan 9B, Task 3)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 4: The network time

**Spec:** 13.1 (the one HTTP client), 10 (credentials); decision 8.

**Interfaces:**
- `:core:privacy`: `interface NetworkTime { fun nowMillis(): Long; val isDeviceClock: Boolean }` with `DeviceNetworkTime` (the device's clock). `TimedTrustManager(anchors, time)` is an `X509TrustManager` that validates a server's chain to one of the anchors with PKIX at `time.nowMillis()` (revocation as the platform does it, which is none), and answers `acceptedIssuers` from the anchors. `NetworkGateway(policy, log, time: NetworkTime = DeviceNetworkTime)`: when `time.isDeviceClock` is true at each connection, the platform's trust decides, exactly as today; otherwise `TimedTrustManager` over the system's anchors (`AndroidCAStore`) does, and OkHttp's host-name check runs as always. The client is built once; the choice is made per handshake by one delegating trust manager.
- `:core:providers`: `CredentialManager` and `ProfileClient` take their `clock` from the app's one `NetworkTime` (`time::nowMillis`), so a token's expiry and refresh follow the same time.
- `:app`: the graph holds one `NetworkTime`; release binds `DeviceNetworkTime`.
- Debug: `BenchmarkClock : NetworkTime`, unset by default (`isDeviceClock = true`). The hook `benchmark-clock --el utc <ms>` sets it to the PC's time at the call, carried by `SystemClock.elapsedRealtime()`, and answers `clock=set skewMs=<device time minus the PC's time>`; `--ez clear true` unsets it (`clock=device`); a read without extras answers the state. Every form is refused unless `BenchmarkDevice` accepts the device. It lives in memory only, so a restart of Kestrel unsets it.
- `androidworld task` and `probe` send `benchmark-clock --el utc <the PC's UTC now>` before each task, and `close` clears it.

**Decisions:**
- Validate at a true time, never skip the check. Reason: the check must stay as strong as the platform's: the chain, its anchors, each certificate's validity and the host name.
- The time comes from the PC through the hook. Reason: the operator's PC has the true time; a network time source would be a new request that the allowlist does not have.
- The choice per handshake, in one trust manager. Reason: the gateway's client stays one instance, and a set clock takes effect for the next connection without rebuilding anything.

**Behaviours to test:**
1. (V) Against a local TLS server whose certificate is valid only from tomorrow, signed by a test root that the test's anchors hold: the gateway with the device's clock refuses the handshake (the reproduction, as in Task 3's gate); with a `NetworkTime` of the day after tomorrow it connects.
2. (V) With that time, a certificate for another host name is still refused, a chain to a root outside the anchors is still refused, and a certificate that has expired at that time is refused.
3. (V) With the device's clock, the gateway's handshake uses the platform's trust manager (the trust manager in use is the platform's), so release behaves as today.
4. (P) A Copilot token that expires in 30 minutes by the network time is refreshed when the network time passes its expiry, while the device's clock lies three years earlier.
5. (A) `benchmark-clock` is refused on a device that is not kestrel-aw; it sets and clears; a jump of the device's date after the set does not move its time.
6. The release audit still says "No debug classes."

**Owns:** row 4 of the File structure.

**Gate:**
1. `scripts\gradle.ps1 :core:privacy:test :core:providers:test :app:testDebugUnitTest kestrelCheckDebugClassesRelease`, then `--stop`. Counts: V +3, P +1, A +1 at least.
2. On kestrel-aw: `scripts\install.ps1 -Serial emulator-5570`; `scripts\androidworld.ps1 -Command probe -FrozenDate` now passes (`end=FINISHED`); `scripts\androidworld.ps1 -Command probe` still passes. The ledger records both lines beside Task 3's failure. Commit:
```
fix(network): one network time for certificates and credentials, set from the PC on kestrel-aw (plan 9B, Task 4)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 5: The adapter, the runner and the toolchain

**Spec:** decisions 3, 13, 14 and 15.

**Interfaces:**
- `tools\androidworld\toolchain.json`: `python` (`version`, `url`, `sha256`), `androidWorld` (`repository`, `commit`, `archiveUrl`, `sha256`), `ffmpeg` (`version`, `url`, `sha256`). `requirements.in` names AndroidWorld's `requirements.txt` at the pin plus pytest; `requirements.lock` is its resolution with hashes for Python 3.11.9 on Windows x64, made by the implementer with the pinned Python and `pip-compile --generate-hashes`, whose version the file's header names.
- `kestrel_tool.py`: `run_task(goal, replies, clock_utc) -> TaskLine` runs `Get-EvalToolCommand`'s command line (given by the script in an environment variable as JSON) with `androidworld task`, a goal file and an output file in the run's folder; it raises `KestrelMachineryError` on a non-zero exit or a `fault`.
- `kestrel_agent.py`: `KestrelAgent(env, tool, name='kestrel')`, decision 3's `step`; `data` of the first step holds the `TaskLine` without `answer`, and the later steps `{'kestrel': 'ended'}`. It keeps each `TaskLine` for the runner.
- `run_kestrel.py --console_port 5570 --adb_path <adb> --checkpoint_dir <dir> [--tasks a,b] [--n_task_combinations 1] [--task_random_seed 30] [--perform_emulator_setup] [--stop_after <n>]`: decision 15. It refuses a console port other than the benchmark AVD's. `--stop_after 10` ends the process after ten new instances, so that the script can cold-boot kestrel-aw and resume (decision 4). After each task it appends the task's line to `tasks.jsonl` in the run's folder: `task`, `instance`, `goal`, `budget`, `score` (the evaluator's, partial scores included), `exception` (true or false), `excluded` (decision 4's rule: the environment failed before Kestrel acted) with its reason, and the `TaskLine`. The exclusion rule is one function (`excluded(episode, line)`), which the runner and `summary.py` share; an instance that AndroidWorld recorded without an exception but that the rule excludes is removed from the checkpoint so that resume runs it again.
- `summary.py <run folder>... [--into <file>...]`: reads `tasks.jsonl` and the checkpoint; writes `summary.json` (per trial: instances, the success rate as the mean of the evaluators' scores over the 116 instances, rates by difficulty and by tag, pass3 over three trials, the false-completion rate, exclusions and their reruns with reasons, test-mode blocks, other blocks by kind, the tasks whose decisive change a data tool made, credits in all and per task, steps, time per episode, the models, the learning switch, Kestrel's commit, AndroidWorld's commit, the app-data lock's hash, Python's and the emulator's versions, the system image's revision); with several trials, their mean, range and sample standard deviation, and for each task how many trials passed it. It refuses to join trials whose configuration differs (decision 4). `--stop-rule <folders>` answers whether the last three trials of one configuration each exceed 86.5% (decision 19). With `--into`, it replaces the block between `<!-- androidworld-results <form> -->` and `<!-- /androidworld-results -->` in each file and keeps the rest byte for byte, refusing when a marker is missing or doubled.
- `scripts\androidworld.ps1 -Command install|test|setup|run|results`: `install` (decision 14); `test` runs the Y tests; `setup` and `run` are Task 6's and later tasks' (`run -Tasks <list> -Trial <name> [-Model <id>] [-Learning]` or `-Resume <folder>`); `results -Trials <folders>`. `setup` and `run` take the lock, start or check kestrel-aw, cold-boot it first, check the app-data lock (decision 13), run `eval.ps1 androidworld open`, run the runner as a child process with `--stop_after 10` and, after each stop, cold-boot and resume until the suite is done, with `TEMP` and `TMP` set to `tools\androidworld\.cache\tmp`, `PATH` with Python and ffmpeg, and the eval tool's command, and run `androidworld close` and put the clock back (`auto_time` on) in `finally`. Each cold boot closes and reopens the series (`close`, `open`), because the boot ends Kestrel's process and with it the benchmark clock. A watch notice covers the setup's `adb root` and each cold boot.
- `.gitignore`: `tools/androidworld/.runtime/`, `.venv/`, `.cache/`. `.gitattributes` marks `tools/androidworld/**` as `kestrel-neutral`, as `tools/eval/**` is, because no file there changes a run of Kestrel, so that a change of the adapter keeps the installed build's commit valid for the trials (`BuildCommitTask`).

**Decisions:**
- The runner writes its own `tasks.jsonl` beside AndroidWorld's checkpoint. Reason: the checkpoint is pickles, readable only with AndroidWorld's classes; the line per task is readable by anyone and by `summary.py`.
- An unhandled fault of the machinery becomes AndroidWorld's exception, not a failure. Reason: that is AndroidWorld's own rule for a broken run, which its resume runs again, and it keeps the score about Kestrel.

**Behaviours to test:**
1. (Y) With a fake env and a fake tool: the first `step` runs the tool once with the goal and `_max_steps`, and the later steps run nothing and return `done=False`.
2. (Y) `done` follows the `TaskLine`'s `done`; an answer is passed as an `answer` action exactly once, after the run, and none is passed for `answerFrom=none`.
3. (Y) A `KestrelMachineryError` propagates out of `step`; a run that Kestrel ended as stuck does not raise.
4. (Y) The step `data` holds no `answer` and no text but the line's kinds and counts.
5. (Y) `run_kestrel.py` refuses another console port, gives AndroidWorld the adb path that it was given, and stops after ten new instances with `--stop_after 10`; a resume runs the excluded instances and `MarkorCreateFolder` again and nothing else.
6. (Y) `summary.py` on fixture folders: the rate is the mean of partial scores over 116 instances; exclusions follow the shared rule (a setup exception and `steps=0` with a provider error are excluded, a provider error after one response is not); pass3, the false-completion rate and the three trials' mean, range and standard deviation; trials of different configurations are refused; `--stop-rule` answers yes only for three consecutive trials of one configuration each above 86.5%; `--into` replaces only the marked block and refuses a doubled marker.
7. (S) `Assert-BenchmarkBlind` (decision 16) fails on a fixture source file that holds a task name, an app package of AndroidWorld or "AndroidWorld", and passes the allow-listed debug files; on this commit's tree it passes.
8. (S) `install`: a wrong SHA-256 of any archive refuses before anything is extracted; a second run changes nothing; pip runs with `--require-hashes`.
9. (S) The app-data check refuses a changed file and an unknown file, and passes the recorded set.

**Owns:** row 5 of the File structure.

**Gate:**
1. `scripts\androidworld.ps1 -Command install` twice (the second does nothing); `scripts\androidworld.ps1 -Command test`; `scripts\test-scripts.ps1`, which now runs `Assert-BenchmarkBlind` on the whole tree. Counts: Y +6, S +3 at least.
2. A dry check without a device: the venv imports `android_world.suite_utils`, `android_world.env.env_launcher` and `run_kestrel` without an error, and `run_kestrel.py --help` lists its flags. Commit:
```
feat(androidworld): the Kestrel agent for AndroidWorld, its runner and its pinned Python toolchain (plan 9B, Task 5)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 6: AndroidWorld's setup and the smoke run

**Spec:** decision 4.

**Steps:**
1. Under `emulator-kestrel-aw.lock`: `scripts\cold-boot.ps1 -Serial emulator-5570`; `scripts\install.ps1 -Serial emulator-5570` when this worktree's build is not installed.
2. `scripts\androidworld.ps1 -Command setup -RecordAppData`: AndroidWorld's `--perform_emulator_setup` once, through the runner with no task; then the SHA-256 and size of every file in AndroidWorld's cache and of the installed forwarder go into `tools\androidworld\app-data.lock.json`. Afterwards Kestrel's profile, the kept set and the services are checked again, because the setup ran `adb root` and installed apps.
3. `scripts\androidworld.ps1 -Command run -Trial smoke -Tasks ContactsAddContact,SimpleCalendarNextEvent,SystemWifiTurnOff,SimpleSmsSend,AudioRecorderRecordAudio`. The five are chosen to show the conflicts once each: a data tool against the UI, an answer under the frozen date, the network without Wi-Fi, test mode's block, and the microphone.
4. Triage each task's line into one of: passed; Kestrel's failure (a finding); blocked by a rule (a finding, with the rule); the environment (a finding, such as the audio input); a fault of the adapter or the commands, which is fixed here, test-first, in Task 5's or Task 3's files, and the smoke run is run again only after the fix. The ledger records each line and its class.
5. The controller gets the projection of a trial's credits and time from the smoke run (credits and minutes per step, times the budgets of the 116 tasks, as an upper bound, and times the smoke run's mean steps, as an estimate).

**Gate:** five lines in `tasks.jsonl`, none with an exception; `SimpleSmsSend` shows test mode's block; the guard passed before and after; `auto_time` is on again after the run; `app-data.lock.json` committed. Commit:
```
chore(androidworld): AndroidWorld's app data as set up on kestrel-aw, recorded (plan 9B, Task 6)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 7: Trial 1, the baseline

**Spec:** decision 4.

**Steps:**
1. Check that the installed build is the smoke run's commit, so that the baseline measures the machinery as smoke-tested.
2. `scripts\androidworld.ps1 -Command run -Trial 1` (all 116 tasks, `n_task_combinations=1`, seed 30, the owner's default profile, the learning switch off, a cold boot every ten episodes). When the watchdog or a fault stops the run, find the cause first; then `-Resume <folder>`, which runs only the instances that decision 4's rule excludes or that did not end, and the ledger records the reason and the instances run again.
3. No instance is run again because Kestrel failed it.

**Gate:** a trial folder with 116 lines and `summary.json` (rate, pass rate by difficulty, false completions, test-mode blocks, credits, time per episode); the guard passed around every task; the ledger records the folder and the numbers, and the controller reports them to the owner beside Coati's 86.5%. No commit (the results are git-ignored).

## Task 8: The strongest model's trial

**Spec:** decision 17.

**Steps:**
1. The controller reads the owner's Copilot catalog on kestrel-aw (`provider-standin` and the profile's model list, by IDs) and names the strongest model that it offers; the ledger records the ID and why (the catalog's own capability order, and the model's input of images).
2. On trial 1's build: `scripts\androidworld.ps1 -Command run -Trial strongest -Model <id>`, the same protocol as trial 1.
3. When the catalog offers Gemini 3.8 Flash: `-Trial coati-backbone -Model <its id>` once, the same protocol.

**Gate:** one or two more trial folders; `summary.py` reports them beside trial 1 by task (which tasks only the stronger model solved); the ledger records the credits. No commit.

## Task 9: Every failure, classified by its root cause

**Spec:** decision 19.

**Interfaces:**
- `tools\androidworld\causes.py`: a cause record per failed instance (score below 1) in `causes.jsonl` beside the trial's `tasks.jsonl`: `task`, `instance`, `trial`, `class` (one of decision 19's classes), `layer` (Kestrel's module and part, such as `:core:agent observe` or `:core:screen act`), `cause` (one sentence, in terms that are not AndroidWorld's: what Kestrel did and what it should have done, on any phone), `evidence` (the step numbers of the transcript and the evaluator's reason), `generalCase` (an example of the same cause on the owner's phone), and `reviewed` (true after the second reading). `causes.py count` prints the counts by class and by cause across trials, and `causes.py check` refuses a record without a class, a layer, a cause or a general case.
- The classifier reads, for each failed instance, the `TaskLine`, the transcript (Task 2), and the task's evaluator at the pin (what it checked and what it found), and for a disputed check, AndroidWorld's code. A second reader (a separate agent with the same inputs) classifies the same instances without seeing the first records; a disagreement goes to the controller.
- A cause found in several instances is one cause with several records. A cause that only the strongest model's trial avoids is `class=model` only when nothing in Kestrel's observation, tools or loop could have given the default model what it lacked; otherwise it is the class of that missing thing.

**Decisions:**
- Every failure, not a sample. Reason: the owner's structure; a cause that fails three tasks may hide behind one that fails ten.
- Causes in general words. Reason: decision 16; a cause stated in AndroidWorld's words invites a fix for AndroidWorld.

**Behaviours to test:**
1. (Y) `causes.py check` refuses each missing field and an unknown class; `count` sums causes across trials and classes.

**Gate:** `causes.jsonl` for trial 1 and the strongest trial, every failed instance classified and reviewed; the ledger holds the counts by class and the ranked list of causes with the tasks that they cost. The controller maps the causes onto Tasks 10 to 16 (which part each cause belongs to) and names the causes that no part covers, which go to Task 17. Commit (only the tool and its tests; the records stay in the git-ignored results):
```
feat(androidworld): records of each failure's root cause and their counts (plan 9B, Task 9)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## How Tasks 10 to 16 measure each part

Each of the Coati parts is measured in three ways, before and after the part, on the same build otherwise:
1. **Outside the benchmark:** a fixture measurement on `:testapp`'s screens or a JVM fixture, which decides whether the part works (decision 16, item 2).
2. **On the failures that it targets:** the AndroidWorld instances that Task 9 classified into the part's causes, three runs each with `scripts\androidworld.ps1 -Command run -Tasks <list> -Trial part-<n>-before|after`. This shows its effect, but never decides alone, and no part is tuned against it.
3. **No regression for the owner:** `scripts\eval.ps1 suite` dry on the clean twin, and for a part on the live path, `scripts\eval.ps1 suite --live` and `suite --multi-turn --live` on kestrel-api37, judged by `compare` against `eval\baseline.json` (spec 5.3 and 16.5).

The ledger keeps each part's three numbers, its credits per task, and its time per step.

## Task 10: A vision parse when the tree is poor

**Spec:** 11.3 (observation), 11.6 (looking closer), 12.6 (redaction); Coati 3.3 and Appendix A.

**Interfaces:**
- `:core:agent`: a **poor-tree rule** (`TreeQuality.of(snapshot)`), one rule that says when the tree cannot show the screen: the window has fewer labelled, visible, actionable elements than a fixed share of its actionable elements, or a large element (at least 1/16 of the window, the rule that OCR already uses) whose subtree has no text, or a WebView or canvas element without children. On such a screen, when Kestrel may take a screenshot of the app (`ScreenshotConsent` and the refusals of spec 11.6) and the model of the step takes images, the observation is built with a **vision parse** before the model's step: `ScreenParsePort.parse(image, tree) -> ParsedScreen` (elements with normalized bounds, text, role, operations and state).
- `:app`: `VisionParser` implements the port with the profile's lightweight model, one request with the screenshot prepared as `look_closer`'s step 2 prepares it (blacked-out fields and redacted boxes, overlays hidden on Android 13, at most 1,280 px), and a fixed prompt that asks for a compact array; its reply is parsed strictly, and a reply that fails the parse counts as no parse.
- **Conservative repair** (`OcrRepair`): Kestrel's on-device OCR (PP-OCRv5) runs on the same image; confident lines (score at least 0.8 and two alphanumeric characters, or a confident single digit) are added where the parse has none, fill parsed elements without text, and snap a text-like element to a line with the same text; OCR never overwrites the parse's text, and an element moves only when its match is unique.
- **Agreement:** when fewer than 30% of the parse's texts are confirmed by OCR on the same image, the parse is requested once more, and a second failure drops it (the observation falls back to today's tree and OCR).
- The observation shows each parsed element that the tree lacks as a numbered line, `[n] VISION "Save" button @lower-right`, after the tree's elements and before OCR's; `tap` on it taps its centre, `type_text` on a text field taps it and types; its text is redacted like screen text and its bounds are checked against the window before any action. The parse exists only for the step; it is never stored.

**Decisions:**
- Automatic, not on the model's request. Reason: a model that cannot see an element cannot know to ask for it; `look_closer` stays for the cases that the rule does not catch.
- The lightweight model parses. Reason: Coati's Fast model does the same; the parse is perception, not planning.
- Only where a screenshot is allowed. Reason: decision 18; on the owner's phone the parse runs for the apps whose screenshots he has allowed, which is where it helps him.

**Behaviours to test:**
1. (G) `TreeQuality` marks fixture trees of a canvas, a WebView without semantics and a screen of unlabelled icons as poor, and a labelled list, a form and a settings page as not poor.
2. (G) With consent and a model that takes images, a poor screen's observation holds `VISION` lines; without consent, for the home screen, an agent-free app, a secure window, or a model without images, it holds none and no screenshot is taken.
3. (G) `OcrRepair` on fixture parses and OCR lines: adds, fills and snaps as specified, never overwrites, moves only on a unique match; a parse with 2 of 10 texts confirmed is requested again and then dropped.
4. (A) `VisionParser` parses a recorded reply into elements, refuses a malformed reply, and redacts a card number in a parsed text.
5. (A, device, on the twin with the stand-in) A tap on a `VISION` line of `:testapp`'s canvas fixture lands on the drawn button.

**Measurement:** the parse-level measurement of Coati's Table 7 on `:testapp`'s fixture screens (canvas, WebView, unlabelled icons, a painted form; recorded once as screenshots with their ground truth, fixture data only): elements found, exact text, tap hits, elements made worse, before (tree and OCR) and after (with the parse and the repair), live with the owner's default model through `scripts\provider-check.ps1`'s new case `parse` on kestrel-api37; then the three measurements of the section above.

**Owns:** row 10 of the File structure; spec 11.3 and 11.6's amendment.

**Gate:** G +3, A +2 at least; the measurements in the ledger; `Assert-BenchmarkBlind` passes. Commit:
```
feat(agent): a vision parse with a conservative OCR repair when the tree cannot show the screen (plan 9B, Task 10)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 11: The completion audit

**Spec:** 11.8 (the completion check); Coati 3.5 ("Completion assessment") and 4.3.

**Interfaces:**
- `ResultScreens`: the run keeps, for every app that the task acted in, the newest observation that Kestrel read there (its text, already redacted, and its step), and the results of the data tools.
- `CompletionAudit.audit(task words, checklist, newest observation, result screens, data results, the run's answer) -> Audit`: after `finish`'s host check (spec 11.8) passed, one request to the lightweight model, with the screenshot of the newest screen when Kestrel may take one, asks whether the evidence shows every value that the owner's words ask for, and, when the run gave an answer (`say` before `finish`), whether the evidence holds that answer. `Audit` is `Accepted`, `Rejected(reason, missing)` or `Unavailable`.
- `Rejected`: `finish` fails with a result that names the reason and the missing values, which the next step reads; it is no invalid call, but a run takes at most 3 rejections, and its 4th claim ends the task as unverified. `Unavailable` (an error or a timeout of the audit) ends the task as unverified, never as done.
- The run line gains `audits=<accepted>/<rejected>/<unavailable>`.

**Decisions:**
- The host check first, the model second. Reason: the host check is cheap and certain where it applies; the audit covers what it cannot see: whether the values match the task.
- Result screens of every app. Reason: a task that ends in another app than the one that it changed (Coati 3.5) cannot be checked from the last screen alone.
- Unverified, never done, when the audit cannot run. Reason: Kestrel already says "I think it's done, but I couldn't check it" for an unchecked end (spec 11.8); the audit keeps that honesty.

**Behaviours to test:**
1. (G) With the scripted model, a `finish` whose evidence lacks a value that the task names is rejected with that value, and the run goes on; the next, correct `finish` is accepted.
2. (G) A 4th rejected claim ends as unverified; an audit that times out ends as unverified.
3. (G) The audit's request holds the result screen of the earlier app and the data results, and no screenshot where none is allowed.
4. (G) An answer that the evidence does not hold is rejected; one that it holds is accepted.

**Measurement:** the false-completion rate (`done=True` with a score below 1, over all `done=True`) on the targeted instances and on the next full trial, against trial 1's; `:tools:eval`'s suite with its completion verdicts (`VerdictRule`) dry and live: no task that passed before fails, and the false `finish` fixtures of the dry suite are caught.

**Owns:** row 11; spec 11.8's amendment.

**Gate:** G +4 at least; the measurements in the ledger. Commit:
```
feat(agent): an audit of each claim of completion against the run's evidence (plan 9B, Task 11)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 12: Verification per action and a failure-aware stop

**Spec:** 11.7 (progress and escalation, as plan 9A amends it); Coati 3.5 (VerifyLoop, Table 1, the failure-aware stop).

**Interfaces:**
- Every acting tool (`tap`, `long_press`, `type_text`, `scroll`, `swipe`, `set_slider`, `back`, `open_app`, `open_url`, …) takes an optional argument `expect`, a short expected outcome ("the Save dialog closes", "the switch is on"), at most 120 characters.
- `ActionVerdict.of(before, action, after)`: the host's verdict from the snapshots before and after: `SUCCESS` (the target or its window changed as the action's kind implies: a new screen, a changed state of the target, the typed text in the field), `NO_CHANGE` (nothing changed), `ELSEWHERE` (a change not at the target), `LEFT` (another app came to the front that the action did not open), `UNKNOWN`. Only when the verdict is `UNKNOWN` or `ELSEWHERE` and the call has an `expect`, the lightweight model compares the two observations with the expectation once and returns one of the same words.
- The step's result line says the verdict (`→ no change at the target`), which the next step reads.
- The **failure-aware stop**: the same action on the same target on the same screen signature with `NO_CHANGE` or `LEFT` three times in a row counts as stuck at once (plan 9A's `Progress` gets this one rule); a wait or a `look_closer` neither counts nor resets, and any `SUCCESS` resets.

**Decisions:**
- The host's verdict first. Reason: Coati's fast route shows that the host can decide most steps without a model call; a model call only where the host cannot tell.
- `expect` is optional. Reason: a model that gives none loses only the model's second opinion; no call fails for its lack.

**Behaviours to test:**
1. (G) `ActionVerdict` on fixture snapshot pairs for each verdict.
2. (G) A scripted run that taps a dead button three times on the same screen stops as stuck at the third, and one that taps three different dead buttons does not.
3. (G) The model's comparison runs only for `UNKNOWN` and `ELSEWHERE` with an `expect`, once per step.
4. (G) The tool descriptions name `expect`, and the golden `tools.jsonl` changes only by it.

**Measurement:** steps per passed task and the count of runs that ended at their limit with budget used on repeated failed actions, on the targeted instances and the next trial; the suite dry and live.

**Owns:** row 12; spec 11.7's amendment.

**Gate:** G +4 at least. Commit:
```
feat(agent): a verdict for every action and a stop after the same failed action repeats (plan 9B, Task 12)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 13: Route memory, updated only after a passed audit

**Spec:** 11.9 (route notes), 22.5.7 and 22.8 (the learning loop, plans 8E and 8H); Coati 3.6 and 4.5.

**Kestrel today against Coati:** Kestrel's route notes come from `finish` (at most 3 per app, a path of fixed verbs and quoted labels), are kept only when every label belongs to an element that the run's own steps acted on, count only after a second verified task proposed the same path, and become a line of the app's instructions only when the owner accepts the suggestion. Coati's AppMemory admits page observations with visible interface support, the right app identity, stability and privacy, and updates the app's manual automatically, but only after the completion audit accepted the task, through a validated edit. Kestrel lacks the audit (Task 11 adds it) and the automatic update.

**Interfaces:**
- After a run whose audit accepted it (`Audit.Accepted`), each route note that passes today's rules is added to the app's **learned routes** at once, bound to the app's package and signing certificate's digest, with its version and the phone's language as data; a note proposed again is kept once and counted. A learned route is advisory: the prompt shows it as today's notes are shown, after the owner's instructions, and the current screen always wins. A run that the audit rejected or could not check adds nothing. A learned route whose labels a later run cannot find on the app's screens gets a strike, and two strikes remove it. At most 20 per app, the oldest unused first.
- The owner sees and deletes the learned routes on the Customizations screen, and one setting, "Learn app routes by myself", turns the automatic update on or off; when it is off, the notes go the way of plan 8E (suggestions that he accepts).
- **The owner's decision before it ships:** the setting's default. The task's review asks the controller to put the question to the owner: on (Coati's way, which helps from the first passed task) or off (today's way, which needs his acceptance). The benchmark's trials use the setting as the owner chose it; with it off, the trial's session learns nothing, because nobody accepts a suggestion there, and the results say so.

**Decisions:**
- Notes, not page descriptions. Reason: Kestrel's notes already have rules that keep them grounded in acted-on labels and free of numbers and addresses; they are what Coati's admission checks produce.
- Learned routes are not instructions. Reason: the owner's instructions are his words; a learned route is Kestrel's, advisory, and removable by strikes.

**Behaviours to test:**
1. (customization's module) After an accepted audit, a valid note is stored at once; after a rejected or unavailable audit, nothing is stored.
2. Two strikes remove a learned route; the 21st evicts the oldest unused.
3. With the setting off, notes become suggestions as before, and no learned route is added.
4. (A) The Customizations screen lists and deletes learned routes; a learned route for another signing digest is not shown in the prompt.

**Measurement:** Coati's learning sequence, on `:testapp`: a fixture with a route four menus deep that the model cannot know, run four times from an empty store with the setting on and off, three sessions each: steps and time per run (Coati: 18.5 steps without memory, 6 to 7 with it). Then a full trial with the trial's session learning (decision 7), against the last trial without it.

**Owns:** row 13; spec 11.9, 22.5.7 and 22.8's amendment.

**Gate:** 4 new tests at least; the owner's decision on the default recorded. Commit:
```
feat(customization): learned app routes, added only after an accepted audit (plan 9B, Task 13)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 14: The pre-commit check

**Spec:** 12.4 (before a tap on a send, save, done, apply or OK control); Coati 3.4 ("Pre-commit gate").

**Interfaces:**
- One list of commit labels (`CommitLabels`, `:core:safety`), which the existing check of 12.4 and this one share: send, save, done, apply, OK, submit, create, add, confirm, export, pay, and their Serbian forms.
- `CommitCheck`: before a tap on a control that the list names (not a tab, a switch or a checkbox), the lightweight model reads the newest observation (and its screenshot where allowed) with the owner's words and the checklist, once, and answers whether every value that the task asks for is set. When it names a missing value, the tap is not made and the step's result says which value is missing; when the check fails or times out, the tap is made. A payment stays a hand-over, before this check.

**Behaviours to test:**
1. (G) A scripted run that taps Save on a form with one required value unset gets "the quantity is 2, the task asks for 3" and taps no Save; after setting it, the Save passes.
2. (G) A failed check never blocks the tap; tabs and switches are never checked.
3. (G) 12.4's typed-text check and this check use the one list.

**Measurement:** `:testapp`'s form fixture with stepper and toggle (scripted and live), and the targeted instances; credits per task.

**Gate:** G +3 at least. Commit:
```
feat(agent): a check of the task's values before a commit (plan 9B, Task 14)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 15: Loops over list items

**Spec:** 11.4 (tools); Coati 3.4 ("Loop delegation") and 4.4.

**Interfaces:**
- A tool `repeat`: the operation per item (the action and the label or role of the control within a row), the items (a text that a row must hold, or every row), an optional count, an optional stop text, and the scope (the list's element number). Kestrel runs it: it finds the control in the first matching row, acts, records the item only when Task 12's verdict is `SUCCESS`, scrolls when no unhandled match is visible, and stops at the count, the stop text, the list's end, or after 8 actions without a handled item. Every action passes the safety check as any action does; a delete in Standard mode is confirmed once for the loop, naming the count of items.
- The loop's record (the action, the handled items by their row text, the stop reason, whether the list's end was reached) is the step's result and evidence for the audit (Task 11), so a claim over "every matching item" is not accepted when the loop did not reach the list's end.

**Behaviours to test:**
1. (G) On a fixture list of 40 rows with 6 marked, "remove every marked row" handles 6 and stops at the list's end; with a count of 3, it stops at 3.
2. (G) A control that does nothing on two rows ends the loop after 8 actions without progress.
3. (G) The audit rejects "every marked row" when the loop stopped before the list's end.
4. (G) Each delete passes the safety check; Standard mode asks once with the count.

**Measurement:** a `:testapp` list fixture (the three loop tasks of Coati's Table 5 in general form: the first 10, given IDs, every marked row), steps, time and credits, scripted and live; the targeted instances.

**Gate:** G +4 at least. Commit:
```
feat(agent): repeat, a loop over list items that Kestrel runs and records (plan 9B, Task 15)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 16: Coati's deployment lessons, checked in Kestrel

**Spec:** 9 (the screen layer), 10 (providers); Coati 4.2 and 5.

**Steps:** each lesson is first tested on Kestrel as it is; only a lesson whose test fails gets a fix, test-first, in its layer:
1. **A launched app that has not rendered yet** looks blank: `open_app` and `open_url` wait until the new window holds elements or has drawn (a bounded wait), before the observation.
2. **A tap that a list ignores:** when a gesture tap leaves the screen unchanged (Task 12's `NO_CHANGE`) and the target has a click action, Kestrel performs the click action once.
3. **Tap duration and gesture areas:** taps short enough for apps that drop long presses right after a launch; swipes kept out of the system's gesture areas.
4. **Kestrel's own overlay and the tree:** the tree is read while Kestrel's overlays pass touches, so Android does not mark the nodes under them invisible.
5. **Sliders at their extremes:** `set_slider` to 0 or 100 reaches the setting's own minimum or maximum, which Kestrel checks by the setting where it can read it.
6. **Requests:** the output limit leaves room for a reasoning model's thinking, and no prompt mixes pixel bounds with normalized ones.

**Behaviours to test:** for each lesson, a device test on the twin with `:testapp`'s fixtures (a slow-drawing activity, a list that ignores gestures, an overlay over a list, a slider with a stepped setting) or a JVM test (the request's limits), shown failing first when Kestrel has the problem, and passing when it has not (then recorded as "already right").

**Measurement:** the targeted instances of the lessons' causes, and the suite dry and live.

**Gate:** one test per lesson at least. Commit (one per lesson that needed a fix):
```
fix(screen): <the lesson> (plan 9B, Task 16)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 17: Rounds of root-cause fixes

**Spec:** decisions 16 and 19.

**Each round:**
1. A full trial on the build of the last round (trial 1's protocol), with the default profile.
2. Task 9's classification of its failures, with the second reader.
3. The causes ranked by the tasks that they cost; each cause in Kestrel's classes (perception, action, planning, memory, verification, limits) gets a fix brief: the cause in general words, the layer, the owner's example, the fixture test that will fail first, and the suite's runs. The causes in the classes the safety rules, the model and AndroidWorld itself are recorded, not fixed (the safety rules change only by the owner's decision; a model's fault only by the model).
4. Each fix test-first, under decision 16, reviewed against it; then the suite dry and, for the live path, live, against the baseline.
5. The round's table in the ledger: the trial's rate, the causes fixed, the tasks that each fix was expected to recover and those that it did.

**Stop:** the loop goes on to Task 18 when the last full trial reached more than 86.5%. It stops and reports to the controller, who asks the owner, when two rounds in a row raised the rate by less than 0.86 points, or when the failures left are only in the classes that may not or cannot change.

**Gate per round:** the trial folder, `causes.jsonl`, the fixes' commits, the round's table.

## Task 18: Three trials in a row

**Spec:** decision 4 and 19.

**Steps:**
1. Freeze the build: the round's last commit, installed on kestrel-aw.
2. Three full trials, one after the other, each with a cold boot first and Coati's protocol, the default profile, and the learning switch as the owner's setting makes it.
3. `summary.py --stop-rule` on the three. When each exceeds 86.5%, the target is reached. When one does not, the three trials' failures go to Task 17 as a new round, and Task 18 starts again on the next frozen build: trials of different builds never count together.

**Gate:** three trial folders of one configuration that satisfy the stop rule, or the controller's report that the loop stopped under Task 17's rule.

## Task 19: The results and the documents

**Spec:** 19.1 (results), Appendix B (sources); `docs/evaluation.md`, `docs/testing.md`.

**Steps:**
1. `scripts\androidworld.ps1 -Command results -Trials <the stop rule's three folders> -Into docs\evaluation.md,docs\superpowers\specs\2026-11-12-kestrel-design.md`, which writes the marked blocks: a table in the form of Coati's Table 3 (trials, success rate with each trial's rate, pass3, false completions, time per episode, credits and tokens per episode) with Kestrel's three trials, trial 1's baseline, the strongest model's trial and, where it ran, the trial on Coati's backbone, beside Coati's published row; the rates by difficulty; the count of tasks that test mode blocked and the ceiling that it sets; the other blocks by rule; the exclusions and reruns; the environment findings; each Coati part's three measurements (Tasks 10 to 16); the rounds' table; the versions. The notes say how Kestrel's steps differ from Coati's (decision 3), that Kestrel's data tools are Android APIs without ADB, and that screenshots went only where Kestrel's rules allow them.
2. The design spec: section 2 (the comparison with Coati, updated), 6 (kestrel-aw), 13.1 (the network time and the debug-only benchmark clock), 16.5 (AndroidWorld as an evaluation beside `:tools:eval`'s suite), 19.1 (the block), Appendix B (AndroidWorld's paper and repository at the pinned commit, android_env 1.2.3, Coati's paper), and the amendments of Tasks 10 to 17 checked against the code as built.
3. `docs/testing.md` gains the section "AndroidWorld": the owner's step, the commands of `androidworld.ps1`, the protocol, the conflicts' decisions in short, how to resume, the classification, decision 16's check, and what may never run on kestrel-aw. `README.md`'s scripts paragraph names `androidworld.ps1`.
4. `scripts\test-scripts.ps1`. Commit:
```
docs: Kestrel on AndroidWorld against Coati, three trials in full-auto with screenshots (plan 9B, Task 19)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Counts at the end

Tasks 1 to 9 add at least: S +13, T +1, E +8, A +9, G +1, V +3, P +1, Y +7 over the base that Task 1 measures. Tasks 10 to 16 add at least G +22, A +3 and one device test per lesson of Task 16; Task 17's rounds add one failing-first test per fix. The ledger records the measured counts of each task.

## AI Credits and time

The owner set no cap: "capability is the goal, and the cost is no obstacle". A trial runs 116 tasks with budgets of 10 to 120 Kestrel steps; Task 6's smoke run gives the projection that the controller reports before trial 1. Each trial takes several hours on kestrel-aw (AndroidWorld's own setup and teardown take half a minute to two minutes per task, and a cold boot every ten episodes adds a few minutes). The plan runs at least: the smoke run, trial 1, the strongest model's trial (and the Coati-backbone trial when offered), the targeted runs of Tasks 10 to 16 (three runs of each targeted instance, before and after), one full trial per round of Task 17, and the three trials of Task 18; the parts add calls per step (a parse on poor screens, an audit per claim, a model verdict where the host cannot tell, a commit check per commit). Every trial's credits and time go into the ledger and the results.

## Open risks

1. **The target may need the owner's decisions.** With test mode on, more than 86.5% needs at least 101 of the 109 other tasks (92.7%); Coati's best trial was 89.7% with nothing blocked. The plan can stop under Task 17's rule with the remaining failures in the safety rules or test mode; then turning test mode off on kestrel-aw, or another owner's decision, is the way on.
2. **The timed trust manager on Android 13.** PKIX validation with `AndroidCAStore` anchors and OkHttp's chain cleaner with a custom trust manager are standard Java, but Task 4 is the first time Kestrel runs them on a device. If they cannot validate GitHub's chain, Task 4 stops and reports; skipping the check is not an option.
3. **android_env on Windows.** AndroidWorld and android_env are developed on Linux and macOS. Task 5's dry check proves the imports and Task 6 the connection; if android_env cannot connect to the emulator from Windows, the plan stops and the controller decides on another single environment for the benchmark (for example a Linux host for the Python side), by the rule of one version everywhere.
4. **The models are not Coati's.** Coati used Gemini 3.8 Flash; the owner's Copilot may not offer it, and his default model may be stronger or weaker. The results name the models, and decision 17's trials separate the model's share from Kestrel's.
5. **Overfitting.** A loop of trials on one benchmark invites fixes that only it rewards. Decision 16's check, its fixtures outside the benchmark, the owner's suite and the reviews are the guard; a fix that recovers AndroidWorld's tasks but has no failing fixture of its own does not ship.
6. **The parts' cost and privacy.** The vision parse, the audit, the model verdicts and the commit check send more requests, and the parse and the audit send screenshots where they are allowed; on the owner's phone that is only where he allowed screenshots for the app. Their credits per task are measured and reported; none of them stores a screenshot.
7. **Learned routes change the owner's control.** Task 13's automatic update is his decision; with it off, AndroidWorld's trials gain nothing from memory, as Coati's first visits probably did not either.
8. **Plan 9A.** Tasks 10 to 17 build on plan 9A's working memory and progress; if 9A is not merged when Task 10 is due, the controller decides whether to wait.
9. **The forwarder turns Kestrel's service off.** AndroidWorld resets the accessibility setting at every start and refresh; Task 3 sets both before each task, but a refresh during a task ends Kestrel's run. The lines say how often that happened.
10. **Wi-Fi off.** Four tasks turn Wi-Fi off; the emulator's mobile data should keep Kestrel's connection, which the smoke run checks.
11. **The audio tasks.** With `hw.audioInput=no` the audio recorder may not be able to record; the two tasks would then be environment findings.
12. **Unpinned downloads.** A file that Google changes after Task 6 stops every later run until the controller decides; the trials need one version.
13. **What one step is.** Kestrel's steps are model replies, data tools, `say`, `update_checklist` and `look_closer` included, which is at least as strict as Coati's count; Kestrel can use data tools (`add_contact`, `list_events`) where Coati must tap. The results state both beside the comparison.
14. **Answers.** An information-retrieval task passes only when Kestrel's last `say` (or its summary) has exactly the format that the goal asks for; Task 11's audit checks the answer against the evidence, not its format.
15. **The safety rules that hold in every mode.** Permission dialogs, screens that name a payment, and categories that the goal's words do not name are handed over or confirmed; with nobody there, they end the task. They are findings by design.
16. **The owner's credential on a second AVD.** kestrel-aw holds his Copilot sign-in; the guards check it around every task, and the AVD holds nothing else of his.
17. **Time and credits.** The loop may need many full trials, each of several hours and an unknown number of AI Credits; the controller reports each round's numbers to the owner.
