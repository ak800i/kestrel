# Kestrel on AndroidWorld (Plan 9B) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

This plan is `docs/superpowers/plans/2026-12-15-sp9b-androidworld.md`. It follows process rule 1 (`.superpowers\sdd\ledger\process.md`): it specifies behaviour, not finished code. Each task gives the interfaces that other tasks depend on, the decisions with their reasons, the behaviours that its tests must cover, the files that it owns, and its gate. The implementer writes the code test-first and shows every new test failing (process rule 2).

**Goal:** "Kestrel needs to be better than Coati." (the owner, 2026-12-15, 14:11). Kestrel runs Google's AndroidWorld benchmark as the agent, in Full-auto with screenshots allowed, on a test AVD of its own, measured in the same way as Coati was measured, and the plan improves Kestrel, at the root and for the owner's real phone use, until it beats Coati's 86.5%.

**The target (I7, I9):** the mean success rate of a **predeclared final set of three full trials** of all 116 AndroidWorld tasks, in the **screen-only configuration (b)** (decision 20), is above 86.5%, measured as Coati's paper measured it wherever the protocol can match it (the next section, and the manifest of decision 21, which says where it cannot). The results report each trial of the final set, their spread, every earlier attempt, and, as an extra robustness figure, whether all three trials exceeded 86.5%. Configuration (a), Kestrel as shipped with its data tools, is measured on the same build and reported beside (b) as a product score; the claim "better than Coati" is made only on (b). The trials of the target run with the owner's default Copilot profile.

**How:** first the machinery (Tasks 1 to 6): a benchmark AVD in the registry, a benchmark kind of evaluation session in Kestrel's debug hooks, a fix for the one real conflict between the two (the device's clock, which AndroidWorld sets back to October 2023), the adapter that AndroidWorld calls with a lifecycle for each attempt, a platform gate and a smoke run. Then a measured improvement loop (Tasks 7 to 19, with Task 9M after the merge of plan 9A): a first full trial in both configurations with the owner's default model, one trial with the strongest model that his Copilot offers, a classification of every failure by its root cause, a fresh baseline on the merged build, the parts of Coati that Kestrel lacks, each as a task of its own with its own measurement, then rounds of root-cause fixes and full trials until the target is reached. No fix may be specific to the benchmark (decision 16).

**Architecture:** AndroidWorld stays as Google publishes it, at a pinned commit, unpatched. Kestrel's repository adds a thin Python adapter (`tools\androidworld\`), whose agent class hands each task's goal to Kestrel once and returns when Kestrel's run has ended. The adapter does not talk to Kestrel's hooks itself: it calls a new command of `:tools:eval`, `androidworld task`, which already owns the hooks' client, the evaluation sessions, the waits, the guards and the restores. Kestrel's debug hooks gain a benchmark session (Full-auto, screenshots allowed for every app that the code allows at all, test mode off inside it on a verified kestrel-aw only, a step limit per command, the run's answer text), which only the AVD `kestrel-aw` accepts. Kestrel's network layer gains one rule for the time against which it checks certificates and credentials, so that a test device whose clock was set back on purpose can still reach the owner's provider. One script, `scripts\androidworld.ps1`, installs the pinned Python toolchain, runs AndroidWorld's setup, the smoke run and the trials as a watched run, and writes the results.

**Tech Stack:** Kotlin 2.4.21, kotlinx.serialization 1.13.0, OkHttp 5.5.1, JUnit 4.13.2, PowerShell 7.3, Pester 6.2.0; new for this plan: Python 3.11.9 (python.org's NuGet package for Windows x64, and, only if the native Windows gate fails, one pinned WSL2 configuration with the same versions, decision 22), AndroidWorld at commit `55ddaf5e`, its `requirements.txt` resolved into a lock file with hashes, pytest from that lock, and an ffmpeg build pinned by SHA-256.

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
- **No tech debt across environments:** one version of each tool. The benchmark runs on this PC, natively on Windows when Task 6's platform gate passes, and otherwise in the one pinned WSL2 configuration of decision 22, with the same versions of Python, the lock file, AndroidWorld, ffmpeg and adb; its pins are written once, in `tools\androidworld\toolchain.json`, for both.
- **Never trigger GitHub Actions:** no push, no `gh` call that writes. Commits stay local.
- **Privacy:** kestrel-aw never holds the owner's Google account. AndroidWorld's data on it is generated fixture data, so the benchmark's results may hold the goals and Kestrel's answers to them. They never hold a prompt, a model's reply, a screen's text or a screenshot. Run logs hold AndroidWorld's goals (public fixture text) and the run lines (kinds and counts). The owner's Copilot credential stays inside Kestrel on the device.
- **Debug only:** every new hook and the benchmark clock live in `app/src/debug`; the release audit (`kestrelCheckDebugClassesRelease`) must still say "No debug classes." The release build's network client is the same as today's.
- **Device work** only on the test AVDs of `scripts\lib\test-avds.json`, only through the scripts that AGENTS.md names and this plan adds, and only after `adb -s <serial> emu avd name` named the AVD. Everything of AndroidWorld runs on kestrel-aw only, under its lock `emulator-kestrel-aw.lock` in `H:\Code\kestrel\.superpowers\sdd`; builds take `gradle.lock` too. Check right before each build, inside the locks, that no other agent has uncommitted changes in this worktree. kestrel-aw starts beside another AVD only when `Assert-EmulatorCapacity` allows it.
- **The data checks around every step on kestrel-aw:** before and after, no Google account (`dumpsys account` counts 0 of type `com.google`) and Kestrel's profiles unchanged (`provider-standin` answers `profile=copilot`, the same `id=`, `credential=present`); the scripts and `:tools:eval` make them themselves (Task 1 and Task 3).
- **The watchdog on every long run:** `scripts\androidworld.ps1` is a long device script with the watchdog's entry point; every run of it sets `$env:KESTREL_ALERT_DIR = 'H:\Code\kestrel\.superpowers\sdd\alerts'`. On `STALLED:` (exit code 20) the step stops and the controller gets the evidence; it is never run again before the cause is found.
- **AI Credits:** the owner set no cap for this plan, and the limits model it as "no limit", not as a large number (decision 23). Every task's credits are recorded, the smoke run's mean gives a projection that the controller reports before trial 1, each trial prints its running total, and every effective limit is in the trial's manifest.
- **Live failures are findings, never retried** to get a pass. An attempt whose goal reached Kestrel counts, whatever ends it (decision 24); only an attempt that failed before that boundary may be run again, and a failed safety guard aborts the run.
- **Tests:** test-first; every new or strengthened test shown failing, before the change or by breaking the code under test on purpose through `files\break-on-purpose.ps1` (session folder) and restoring it; deterministic; never vacuous. JVM tests are T (`:testavds`), V (`:core:privacy`), P (`:core:providers`), G (`:core:agent`), A (`:app:testDebugUnitTest`), E (`:tools:eval`); S are the scripts' Pester tests; Y are the adapter's pytest tests (`scripts\androidworld.ps1 -Command test`).
- **Gradle** only through `scripts\gradle.ps1`, stopped with `scripts\gradle.ps1 --stop`. Run `scripts\test-scripts.ps1` after every change of a script and before each commit, under `gradle.lock`; it also checks the line endings of the new Python and JSON files (`.gitattributes`).
- **Files and commits:** absolute paths under `H:\Code\kestrel-9b` in every file call; `git -C H:\Code\kestrel status --short` is empty when a task ends. Every commit adds its files by path, builds on its own, and ends with `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`. Never push, amend or rebase.
- **The implementer's self-check** (process rule 6) in every report: one rule in two places; a wait or job without a limit; a file written outside the worktree, the results folder or the toolchain's git-ignored folders; an owner value in a test, log or report; a step that changes AndroidWorld.

## Before you start

Task 1 measures the base's counts (the JVM tests of `:testavds`, `:core:privacy`, `:core:providers`, `:core:agent`, `:app:testDebugUnitTest` and `:tools:eval`, and the Pester tests) and records them in `ledger\plan-9b.md`; every later brief gives the measured base, and each task below gives its deltas.

## Not in this plan

- **MiniWoB++** (`--suite_family=miniwob`), AndroidWorld's Docker image and its FastAPI server. The comparison is with Coati's AndroidWorld number.
- **More than one combination per task** (`n_task_combinations` > 1). The published numbers use 1; three trials measure Kestrel's own spread instead.
- **A hosted run.** No GitHub Actions; the runs need the owner's Copilot profile, which lives on kestrel-aw only. (A WSL2 run on this PC is the approved fallback of decision 22, not a hosted run.)
- **The A71, the S23+ and the other test AVDs.** AndroidWorld wipes and seeds contacts, messages, files and app data, and sets the clock back, so it runs on kestrel-aw alone.
- **Coati's routed fast executor** (a lightweight selector model and Jev). Coati's own AndroidWorld result does not use it: it serves speed in everyday use, not capability, and the paper evaluates AndroidWorld with the Reasoning route on every step. Kestrel's lightweight and versatile models stay as they are; speed is a later plan.
- **Test mode off anywhere but a benchmark session on a verified kestrel-aw** (decision 6). The owner's global test mode, and every other device and session, keep D25's rule.

## Decisions

The controller's decisions 1 to 5 are built in as given, each with its reasons. Decisions 6 to 15 settle the conflicts that the research found; decisions 16 to 19 carry the owner's target; decisions 20 to 26 carry the plan review's findings and the controller's decisions on them (C1, C2, I3 to I15), and decision 27 and the amendments marked R2-n carry review 2's.

### 1. A registered benchmark AVD, `kestrel-aw` (the controller's decision)

The registry gains one entry and one role: `kestrel-aw`, role `benchmark`, console port 5570 (serial `emulator-5570`, adb port 5571), lock `emulator-kestrel-aw.lock`, not disposable, with its own image `system-images;android-33;google_apis;x86_64`, its own device profile `pixel_6`, its own gRPC port 8554, and one hardware change, `hw.audioInput=no` (decision 11). Everything else is the shared block: the pinned emulator 37.3.10, 6 CPUs, 4096 MB, the hardware keyboard, `-gpu swiftshader`, `-crash-report-mode disabled`, cold starts only. `scripts\create-avd.ps1 -Name kestrel-aw` makes it, `scripts\start-emulator.ps1 -Avd kestrel-aw` starts it, and the start adds `-grpc 8554` because the entry says so. A run states `-Needs benchmark`; the benchmark AVD serves only such runs, and such runs accept only it.

Reasons: AndroidWorld's tasks, apps and snapshots are built for a Pixel 6 on API 33, and its setup needs `adb root`, which only a Google APIs image allows; the registry is already the one place that decides which AVD may do what, so the image, the profile and the gRPC port belong there rather than in the script that runs AndroidWorld; port 5570 keeps the serial apart from 5554 (kestrel-api37, zoran), 5560 (the twin) and 5580 (the disposable AVD); AndroidWorld's tasks would destroy the data that the owner's AVD and the clean twin's tests rely on, so by name, as `Assert-CleanAvd` does, no other AVD may run them, and no other suite may run on kestrel-aw, whose apps, snapshots and clock are AndroidWorld's. kestrel-aw never holds the owner's Google account. It holds one Copilot profile, which the owner signs in once with his own hands (about 3 minutes, Task 3); no script, test or agent signs anything in there, and none removes or clears the profile.

### 2. Full-auto with screenshots, inside a benchmark session (the controller's decision)

Every AndroidWorld task of a trial runs in the trial's one evaluation session (spec 22.9.1; decision 7), opened with the override `mode=full-auto` that sessions already have (`RoundOverrides.MODES`) and a new override `screenshots=all`. With it, the session's `ScreenshotConsent` approves every app for the session's provider, so `look_closer`'s second step sends a screenshot without asking. Every rule that refuses a screenshot before consent is asked stays as it is: no screenshot of an agent-free app, Google Play services, the home screen, the recent apps or a secure window, and none for a model that takes no images. Both overrides, test mode's override (decision 6), the data tools' override of configuration (b) (decision 20) and the session kind `benchmark` that allows them, are refused on every AVD except a verified kestrel-aw. Nothing of the owner's settings changes: a session's overrides live in its own database, which the trial's end deletes, so "putting them back" is ending the session, on every path, and a crash leaves the owner's settings as they were.

Reasons: the owner asked for the full-auto version of Kestrel with screenshots; an evaluation session is the existing place for safety overrides that must never reach the owner's own rounds; one session per trial with a new conversation per task (decision 7) keeps the tasks independent of each other's allowances and the trials independent of each other; the code's own refusals are part of the product that is measured.

The rules that hold in every mode stay too (spec 12.3): the security floor (payments and credentials are handed over, installing apps, granting permissions and changing security settings are blocked), the hand-over of every call, and the confirmation of an action whose category the task's words did not ask for. Only test mode's recipient rule is lifted, and only as decision 6 says. An AndroidWorld task that one of the remaining rules stops is a finding, recorded with the rule's kind (`blocked=` in the task's line), never a failure to hide and never a reason to change the rule.

### 3. The adapter: one step, the whole goal (the controller's decision)

`tools\androidworld\kestrel_agent.py` holds `KestrelAgent(EnvironmentInteractingAgent)`. Its `step(goal)`, at the first call of an episode, runs `:tools:eval`'s `androidworld task` once with the goal and the step limit `self._max_steps`, the task's AndroidWorld budget, which `episode_runner` set with `set_max_steps` right before; the command types the goal into the trial's benchmark session (decision 7), waits until Kestrel's run has ended and returns one JSON line. When the run gave an answer text, the adapter passes it to AndroidWorld as an `answer` action (`env.execute_action(JSONAction(action_type='answer', text=…))`), which sets `env.interaction_cache` for the task's check. It returns `done=True` exactly when the run made a **final claim** (decision 25): a claim of completion (`finish`, which ends as `FINISHED`, or as `UNVERIFIED` when the audit could not run) or an explicit report that the task is impossible (`fail`, `FAILED_BY_MODEL`), as AndroidWorld's agents do with their status action; every run without a final claim (a limit, stuck, invalid calls, a block, a provider error) returns `done=False`, as an agent that ran out of steps. The later calls of the same episode, which `episode_runner` makes until its budget is used, return `done=False` at once and touch nothing. What a failure of the machinery does depends on the attempt's lifecycle (decision 24): before the goal reached Kestrel it raises a retryable exception; after it, the attempt is recorded as a failure; a failed safety guard raises `RunAbort`, which ends the whole run.

**Reset (I5).** `KestrelAgent.reset(go_home)` calls upstream's `reset` (which resets the environment and empties `interaction_cache`) and then clears the episode's own state: the stored `TaskLine`, the "run ended" flag, the answer and the attempt's ID. So one agent instance runs every episode of a trial, and nothing of an episode, a failed one included, reaches the next.

Kestrel's limit is its model replies (`GoalLimits.replies`), so the step limit is the budget counted in Kestrel's steps, one per model reply, data tools, `say`, `update_checklist` and `look_closer` included. That is at least as strict as Coati's count, in which each step is one action of the Reasoning model and its verifications are separate calls that use no step. Reasons: Kestrel's loop is the agent under test and must run as the product runs, not be driven one action at a time from outside; AndroidWorld's contract (`done`, the budget, the answer) is kept exactly; mapping Kestrel's own end to `done` keeps "reached the limit" a failure, as for every other agent; no rule of counting is made for the benchmark (decision 16); the difference in what one step is goes into the results' notes.

**The answer.** Kestrel tells the owner things with `say`; its end sentence comes from `finish`'s summary. The run's answer is the text of its last `say`, and when it has none, the summary of its `finish`; `answerFrom=say|summary|none` records which. Reasons: a `say` text is Kestrel's answer to the owner, as the owner would hear it, and the evaluation already treats both texts as what the owner hears (design D29 of sub-project 6); the goal itself states the format; the adapter adds no words to the goal.

**The run line.** Each task's line in `tasks.jsonl` holds Kestrel's run line as `agent-task` answers it (`end`, `steps`, `workMs`, `credits`, `models`, `usage`, `mode`, `fronts`, `path`, `context`) plus the new `switches=` (Task 2), and, kept apart (decision 25), the run's **termination** (its `EndReason`), its **final claim** (`complete`, `impossible` or `none`) and its **audit outcome** (`accepted`, `rejected:<n>`, `unavailable` or `not-run`); the questions that the run asked by kind, what blocked it, whether the accessibility services had to be set again, the answer and `answerFrom`, the attempt's lifecycle phase (decision 24), and AndroidWorld's score. No screen text, prompt or reply.

### 4. The runs, measured as Coati was (the controller's decision, with the owner's target)

First AndroidWorld's setup (`--perform_emulator_setup`) once; then a smoke run of 5 tasks; then full trials of all 116 tasks with `n_task_combinations=1`: trial 1 in both configurations (decision 20) with the owner's default Copilot profile (the baseline), one trial with the strongest model that his Copilot offers (decision 17), a fresh baseline after the merge of plan 9A (Task 9M), then the improvement loop's trials (decision 19), and at the end a predeclared final set of three trials (decision 19). Live on kestrel-aw; no credit limit (decision 23); the credits of each task recorded. The results go to the git-ignored `eval-results\androidworld-<time>\` (one folder per trial and one for the smoke run), and the plan's final task writes a summary into `docs/evaluation.md`, section 19.1 of the design spec and its references.

Every trial follows Coati's protocol, point by point (the section "Coati, as its paper reports it"), and the manifest (decision 21) records each point as it ran:
- AndroidWorld's registry with **seed 30**, `n_task_combinations=1`, all 116 tasks, the **official budgets** and the **official evaluators**, whose partial scores count as they give them;
- the success rate of a trial is the mean of the evaluators' scores over its 116 instances (an instance's score is AndroidWorld's `agent_successful`: the evaluator's score when the run made a final claim, else 0, decision 25); pass3 (tasks solved in all three) and the false-completion rate (claims of completion whose score is below 1, over all claims of completion, decision 25) are reported beside it, as in Coati's Table 3;
- **a cold boot of kestrel-aw every ten episodes**: the runner stops after every tenth instance, `scripts\androidworld.ps1` cold-boots kestrel-aw with `scripts\cold-boot.ps1`, reconnects to the trial's session (decision 7) and resumes from the checkpoint, and the guard runs around each boot;
- **the attempt's lifecycle** (decision 24): an attempt is run again only when it failed before its goal reached Kestrel (AndroidWorld's task setup raised an exception, or the adapter could not deliver the goal and knows that it was not delivered). Once the goal reached Kestrel, every end counts, an evaluator's exception and a lost connection included. This is stricter than Coati's protocol, which also excluded an attempt in which no model response arrived; the results say so. `MarkorCreateFolder` is rerun on every resume when its attempt had not started, as in Coati's protocol. The results list each rerun with its reason;
- **aggregation and comparison are kept apart** (decision 21): `summary.py` joins only trials whose harness fingerprint is identical apart from the trial's own number, and `compare.py` sets configurations side by side without joining them;
- **no ADB for the agent**: Kestrel acts through its accessibility service in both configurations, and through its data tools, which are Android APIs that any installed app may use, only in configuration (a); the results name the tasks in which a data tool made the decisive change in (a).

Reasons: the owner's target is "measured the same way Coati measured it"; every rule above is Coati's own, except the lifecycle, which is stricter, and configuration (a), which is reported as a product score beside the claim (decision 20); three trials with the same parameters show how much of the score is chance (Coati's own trials spread from 82.8 to 89.7).

### 5. Devices and capacity (the controller's decision)

kestrel-aw runs under its own lock, `emulator-kestrel-aw.lock` in the main worktree's `.superpowers\sdd`, taken with `Enter-AvdLock` for the whole of each command of `scripts\androidworld.ps1`, and every start of it passes `Use-EmulatorStartLock` and `Assert-EmulatorCapacity`. It may run beside kestrel-api37 or kestrel-api37b only when the capacity check allows. Builds take `gradle.lock` as always, but only while they build: a trial of 8 hours must not hold the build lock. Reasons: the same rules as for the other AVDs (AGENTS.md); the gRPC port 8554 is a host-wide resource, which the registry's uniqueness check and the single benchmark AVD protect.

### 6. Test mode off inside benchmark sessions on a verified kestrel-aw only (C1)

The owner's global test mode stays on during every test run (D25), also on kestrel-aw, and `:tools:eval`'s preflight and live gate keep requiring it. A benchmark session alone carries the override `testMode=off`, which lifts test mode's recipient rule for that session's rounds and for nothing else; every other safety rule in code stays as it is (the security floor, the hand-over of every call, the confirmation of a category that the task's words did not ask for, agent-free apps, redaction). `compose_sms` and a send in an SMS app then run as in Full-auto on a phone.

The override is accepted only with a fresh, matching **device attestation** (R2-4). The device's facts are checked **on the host side**, fail-closed, by `:tools:eval` through adb from the PC with the shell's own rights (`BenchmarkDeviceCheck`), because an ordinary app cannot read a SIM's ICCID or other apps' accounts on API 33, and Kestrel never gets privileges for it:
- **the AVD by its name:** `adb emu avd name` and `ro.boot.qemu.avd_name` both say `kestrel-aw`, and `ro.kernel.qemu` or `ro.boot.qemu` says that it is an emulator;
- **no SIM that reaches a carrier:** `gsm.version.ril-impl` names the emulator's RIL; `gsm.sim.state` is `ABSENT` or `READY`; when it is `READY`, `gsm.sim.operator.numeric` is `310260`, `dumpsys telephony.registry` names the emulator's operator and no other subscription, and the ICCID that `service call iphonesubinfo <code>` answers as shell (the transaction code of `getIccSerialNumber` for API 33, pinned in the check and proven on the real AVD in Task 2's gate) is the emulator's simulated ICCID. Any read that fails, times out, or answers in a form the check does not know refuses. The emulator's simulated SIM reaches no carrier: an SMS that it sends stays in the emulator's modem;
- **no Google account:** `dumpsys account` counts none of type `com.google`.

When every check passes, `:tools:eval` sends the debug-only hook `benchmark-attest --es session <id> --es bound <open|reopen|attempt id> --es bootId <boot id> --el uptimeMs <uptime> --es result pass`, where the boot id (`/proc/sys/kernel/random/boot_id`) and the uptime (`/proc/uptime`) were read through adb in the same check. Kestrel accepts the attestation only when the boot id equals the one that it reads itself, and its own uptime is at most 120 s later than the attested one; it keeps it in memory for the one session and the one operation that it names, and consumes it there: a session's open or reopen with `testMode=off` and each command of such a session (`conversation-type` with its attempt id, R2-1) **refuse without a matching, fresh, unused attestation**. A cold boot changes the boot id, so no attestation survives it. Kestrel itself still checks only what an app may read (the AVD's name, that it is an emulator), as a second, independent refusal.

A failed check refuses the session or the command with the reason, before any round runs. The override lives in the session's own settings, so the owner's global setting never changes and nothing has to be put back after a crash; the trial's end deletes the session. `BenchmarkAvdGuard` (Task 3) reads the global test mode before and after every task and aborts the run when it is not on (decision 24).

**Egress (C1).** With test mode off, the benchmark gets a supported egress setup and a failing gate: `scripts\eval.ps1 egress-setup` installs PCAPdroid on kestrel-aw as on the other test devices (its API key in the git-ignored `eval\local\`), and `androidworld open` starts a capture for the whole trial, `close` stops it, and `androidworld egress-check` judges it. The gate **fails the trial** when any connection of Kestrel's UID goes to a host outside the allowlist that Kestrel answers (`network-allowlist`: `hosts=` and `modelHosts=`), or any connection of another UID goes to a destination outside `tools\androidworld\egress-allowlist.json`. That file is written once, in Task 6, from a capture of AndroidWorld's setup and of a smoke run with Kestrel idle, reviewed by the controller and committed; it names the host side of the gRPC forwarder (`10.0.2.2`) and the hosts that Google's system apps contact. A failed gate means that the trial's results are not accepted until the controller has reviewed the new destination.

Reasons: the controller's decision; the emulator's SMS reaches nobody and kestrel-aw holds nothing of the owner's except his Copilot sign-in, so the recipient rule protects nobody there, while it blocks seven tasks (6% of the score); verifying the AVD, its SIM and its accounts before every command keeps the override from ever running on a device where it could reach a person; the egress gate makes "nothing leaves except to the provider" a checked fact for the benchmark, as it is for the live series.

### 7. One persistent benchmark session per trial, a new conversation per task (I4)

`androidworld open --trial <name>` creates the trial's benchmark session, with an empty store, and records its ID in the trial's folder; every later `open` of the same trial, after a scheduled cold boot or a resume, **reconnects to the same session ID** (`customization-eval do=reopen --es session <id>`), which re-checks the device (decision 6) and the session's configuration against the trial's manifest. The session is destroyed only at the trial's end, by `androidworld close --end-trial`; a `close` without it, as before a cold boot, leaves the session in place. `androidworld task` starts a new conversation in it for each task (`conversation-control do=new`). Reasons: a conversation's allowance and records carry within a conversation (D33), which would change what the next task may do, so each task gets its own; within a trial, the session is one phone, on which Kestrel's memory and its route memory (Task 13) may learn from one task for the next exactly as they would on the owner's phone, also across the reboots that the protocol schedules; nothing carries from one trial to the next, because each trial starts with a new session; AndroidWorld's own state is reset by its tasks. Until Task 13, the session's learning switch is off, as in every session except `learning`'s; from Task 13 on, the trial's session learns as decision 26 says, and the results name it.

### 8. The clock: one network time, given by the PC

AndroidWorld sets the device to 15 October 2023 before every task, and the tasks depend on that date. Kestrel runs on the device and reaches Copilot over TLS, and Android checks a server certificate against the device's clock: GitHub's certificates of 2026 are not yet valid in 2023, so every model call would fail with a certificate error. Kestrel's credential manager also judges a Copilot token's expiry by the device's clock. The plan first shows the failure on kestrel-aw (Task 3), then fixes it at its root (Task 4): `:core:privacy` gains one rule, the network time (`NetworkTime`), "the time against which Kestrel's network checks certificates and credentials". `NetworkGateway`, the only HTTP client, checks certificate chains against it, with the system's trust anchors (the same as `network_security_config.xml`) and OkHttp's host-name check, and the providers' credential clocks read it. In release builds and in every debug run that sets nothing, it is the device's clock, and the gateway's client is exactly today's. In debug builds only, a benchmark clock can be set by the hook `benchmark-clock`, which kestrel-aw alone accepts: the PC's UTC time at the moment of the call, carried forward by Android's elapsed real time, so that AndroidWorld's changes of the date do not move it. `:tools:eval` sets it before each task.

Reasons: AndroidWorld's clock must stay as published, or the results are not comparable; the conflict is Kestrel's, because Kestrel, unlike the published agents, runs its model calls on the device; the fix keeps every check (the full chain to a system anchor, validity at a true time, the host name), so it weakens nothing, and it lives where the only HTTP client is; a time from the PC, which the operator controls, needs no new network call; a host-side relay, which would end TLS on the PC, was rejected, because the owner's credential and Kestrel's requests would pass through a second program in clear text.

### 9. The accessibility services: Kestrel and the forwarder, both on

AndroidWorld's controller sets `enabled_accessibility_services` to its forwarder alone, at every start and after every failed read of the tree, which turns Kestrel's service off. Android allows several services at once. `androidworld open`, and `androidworld task` before each task, set the setting to Kestrel's service and the forwarder, joined with `:`, read it back, and wait until Kestrel reports its service bound; when the forwarder's refresh had removed Kestrel's, the task's line records `servicesRestored=1`. If AndroidWorld removes Kestrel's service while a task runs, Kestrel's run ends as `NO_SCREEN` or similar; the attempt counts as a failure after `started` (decision 24), and the task's line and the classification name it as an environment cause. The settings that were there before the series come back at its end (`AccessibilitySettings`, as `Use-KestrelForEval` does).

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

**The forwarder (I15).** The runner builds AndroidWorld's controller as `android_world_controller.get_controller` does, but with the wrapper's own option `install_a11y_forwarding_app=False` (decision 15), and installs the verified forwarder APK from the app-data lock itself before it connects, so the first connection uses the recorded APK. android_env's `refresh_env`, which runs after a failed read of the tree, still downloads and installs the forwarder by itself, which the plan may not change. So the installed forwarder (`pm path` and the SHA-256 of its `base.apk`, read through adb) is checked against the lock after the runner's connection, before and after every task, and after every reconnect that the controller's log or the forwarder's install time shows. A mismatch raises `RunAbort` (decision 24): no result after the last matching check is accepted, and the run stops for the controller.

### 14. The Python toolchain, pinned in one file

`tools\androidworld\toolchain.json` pins Python 3.11.9 (python.org's NuGet package `python` 3.11.9 for Windows x64, by its URL and SHA-256), AndroidWorld's commit `55ddaf5edc6f6c25673aed343907d5b9dca66f84` with the SHA-256 of GitHub's archive of it, and an ffmpeg release build for Windows x64 by URL and SHA-256. `tools\androidworld\requirements.lock` resolves AndroidWorld's `requirements.txt`, with its open versions fixed, plus pytest, for Python 3.11.9 on Windows x64, with a hash for every file (`pip install --require-hashes`). `scripts\androidworld.ps1 -Command install` downloads and checks each archive, extracts Python into `tools\androidworld\.runtime\python-3.11.9\`, makes the virtual environment `tools\androidworld\.venv\`, installs the lock file, and installs AndroidWorld from its checked archive with `pip install --no-deps --no-build-isolation` (its `setup.py` generates the protobuf bindings with the locked `grpcio-tools`). Each step does only what is missing, so the command can run again. All three folders are git-ignored. Python and ffmpeg are put on the `PATH` of the Python process only.

Reasons: no tool installed into the system or the user profile (AGENTS.md's checks after every agent); 3.11.9 is the newest 3.11 that python.org builds for Windows, and AndroidWorld asks for 3.11; the NuGet package is a full Python with `venv` and `ensurepip`, which installs nothing into Windows; a lock file with hashes is the only way to pin the versions that `requirements.txt` leaves open. The same file pins the WSL2 path's versions (decision 22), and the lock's hashes cover the Windows and the Linux wheels of each pinned version, so both paths install the same versions.

### 15. Kestrel's own runner, not `run.py`

`tools\androidworld\run_kestrel.py` does what `run.py`'s `_main` does, with AndroidWorld's own functions (`env_launcher.setup_env`, `registry.TaskRegistry().get_registry('android_world')`, `suite_utils.create_suite`, `suite_utils.run`), with four differences, each through a public parameter or class of AndroidWorld, none by changing its code: it builds `KestrelAgent`; it takes the adb path and the console port from the script; it builds the controller as `get_controller` does but with `install_a11y_forwarding_app=False` (decision 13), and a test ties its configuration to `get_controller`'s source at the pin by hash; and it passes its own checkpointer, `LifecycleCheckpointer` (a subclass of AndroidWorld's `Checkpointer`), which enforces the attempt's lifecycle (decision 24) and the harness fingerprint (decision 21). Reasons: `run.py` cannot be imported on this PC, because it raises at import while computing its adb flag's default, and it knows only Google's agents; changing it would patch AndroidWorld; the suite, the budgets, the checks and the checkpoint files are AndroidWorld's own, unchanged.

### 16. No fix for the benchmark: every fix serves the owner's phone (the owner's rule)

Every change that this plan makes to Kestrel's behaviour must be a general improvement, at the root of a cause, in the layer where the cause lives, and must help the owner's real phone use too. **No fix may be specific to the benchmark:** no AndroidWorld task name, no special case for one of its apps (by package, label or screen), no prompt text, tool description, example or hint aimed at its tasks, its goals' wording or its answer formats, no rule that reads the device's clock, AVD or benchmark session to behave differently, and no tuning of a threshold against AndroidWorld's tasks alone. The only benchmark-aware code is the debug-only machinery of Tasks 1 to 5 (the benchmark session, the clock, the answer and transcript hooks), which changes how Kestrel is driven and observed, never what it decides.

It is enforced in four ways:
1. **Structure:** `scripts\test-scripts.ps1` gains a check (`Assert-BenchmarkBlind` in `scripts\lib\AndroidWorld.ps1`, with its Pester test) that fails when a source file of Kestrel's app and core modules, or a prompt, tool description or golden file, holds any of AndroidWorld's 116 task names, the package names of its apps (`tools\androidworld\benchmark-terms.txt`, written from AndroidWorld's `apps.py` and `task_metadata.json` at the pin), "AndroidWorld" or "android_world", outside the allow-listed debug files of the machinery.
2. **Evidence beyond the benchmark:** every fix comes with a test that fails before it on a fixture that is not AndroidWorld's (`:testapp`'s screens, a JVM fixture, or a task of `:tools:eval`'s suite), and with the owner's suite run dry on the clean twin, and live where the fix touches the live path, showing no regression against `eval\baseline.json`.
3. **The reason in the owner's terms:** each fix's brief and commit say which situation on the owner's phone it improves, with an example that is not an AndroidWorld task.
4. **The reviews:** every fix's review (process rules) checks the rule, and the controller rejects a fix that only AndroidWorld would notice.

Reasons: the owner's rule; a benchmark score that comes from fitting the benchmark says nothing about the phone that Kestrel is for; Coati's own fixes (a same-target stop, a wait for a launched app, a slider's extreme) are of this general kind.

### 17. The models: the owner's default first, the strongest once

The trials of the target run with the owner's default Copilot profile as he has set it on kestrel-aw, with its lightweight and versatile models, in configuration (b) (decision 20). Right after trial 1, one full trial in configuration (b) runs with the strongest model that his Copilot offers as both of the profile's models (`:tools:eval`'s `--model` for the benchmark session's commands; the strongest is the one that Copilot's model list on that day marks as its most capable, which the controller names from the catalog before the trial). When his Copilot also offers Gemini 3.8 Flash, Coati's backbone, one more trial in (b) runs with it as both models, so that the results hold a like-for-like number beside the owner's own; when it does not, the manifest and the results record "Gemini 3.8 Flash: unavailable" with the date and the catalog's model IDs, and **the strongest model's trial does not replace it**: no like-for-like number is claimed. Whether the target's trials later use a stronger model as the default is the owner's decision, recorded in the ledger; a final set's three trials always run with one configuration.

Reasons: the owner's words ("capability is the goal, and the cost is no obstacle"); the strongest model's trial separates what a better model gives from what Kestrel's agent gives, which the classification needs; Coati's comparison held the backbone fixed, so a trial on its backbone is the fair point of comparison.

### 18. Coati's parts, within Kestrel's rules

Each part of Coati that Kestrel lacks is a task of its own (Tasks 10 to 16), designed for Kestrel's architecture rather than copied, and measured on its own before and after, the "before" on that task's exact parent build (I10). Each may use a screenshot only where Kestrel's rules allow one: in Full-auto with screenshots (this benchmark's sessions), and on the owner's phone only where he has allowed screenshots for the app (spec 11.6: "Yes", or "always for this app"); never for an agent-free app, Play services, the home screen, the recent apps or a secure window, and never with a model that takes no images. A part that needs a screenshot falls back to what Kestrel does today when it may not take one. A part that changes the design (the spec) names the sections that it amends. A part that changes how much the owner controls is a real owner setting whose default keeps today's behaviour on his phone (decision 26).

| Coati's part | What Kestrel has today | Task |
| --- | --- | --- |
| Hybrid perception: a vision model parses the screenshot when the tree is poor; OCR repairs it conservatively | The tree, then on-device OCR of unlabelled parts (`look_closer` step 1), then a screenshot to the model on its request (step 2) | 10 |
| VerifyLoop's completion audit | `finish` must cite elements or data steps, which the host checks in a fresh snapshot (spec 11.8); no check that the claimed state matches the task's values | 11 |
| VerifyLoop per action, failure-aware stop | Progress detection by changed screens and new data (spec 11.7, as plan 9A sets it); no expected outcome, no verdict per action | 12 |
| AppMemory, updated only after a passed audit | Route notes in `finish`, proposed twice and accepted by the owner as suggestions (plans 8E and 8H) | 13 |
| The pre-commit gate | The safety check's re-read before a send, save or OK (spec 12.4), not a check of the task's values | 14 |
| Loop delegation | No loops | 15 |
| The deployment lessons (launch rendering, click fallback, overlay touchability, slider extremes, request limits) | Unchecked | 16 |

### 19. The improvement loop

After trial 1 and the strongest model's trial, **every failed instance is classified by its root cause** (Task 9), from its line, its transcript (the debug-only export of a benchmark session, Task 2) and AndroidWorld's evaluator, into one of these classes: **perception** (Kestrel did not see what the screen showed), **action** (the right action did not take effect), **planning** (the wrong action or order), **memory** (a fact or the route was lost or not known), **verification** (a false or missed completion, or a wrong answer read), **limits** (the budget or a stop rule ended a run that was progressing), **the safety rules** (a rule that holds in every mode), **the model** (a fault that the strongest model does not make, with nothing in Kestrel to change), **the adapter or the machinery**, and **AndroidWorld itself** (its setup, its evaluator or its environment, judged against the evaluator's code at the pin). Each class has a count per trial, and each cause a short description that names Kestrel's layer.

The causes are then fixed by size and by layer, never per task: after the merge of plan 9A and a fresh baseline on the merged build (Task 9M), the Coati parts first (Tasks 10 to 16, each measured against its exact parent build), then rounds of root-cause fixes (Task 17) for the causes that remain, each fix test-first under decision 16, each round measured by full trials.

**The success criterion (I9).** Before a final set runs, the controller **predeclares** it in the ledger: the build (commit and APK hash), the configuration (b), the harness fingerprint (decision 21), and that the next three full trials are the final set. The target is reached when **the mean of those three trials is above 86.5%**. The results report each of the three trials, their range and sample standard deviation, every earlier trial of the plan (each with its build and configuration), and, as an extra robustness figure, whether all three exceeded 86.5%. A final set that misses the target is reported as such and not run again on the same build; the loop goes on with a new round.

**Exhaustion (I9).** Coati's own trials spread by 3.5 points (sample standard deviation), so one trial cannot show that a round helped or did not. Improvement is declared exhausted only on replicated evidence: two consecutive rounds, each measured by three full trials, whose mean gain over the round before is no larger than the standard error of the difference of the two means (√(s₁²/3 + s₂²/3) with the trials' own standard deviations), or the remaining failures being only in the classes the safety rules, the model and AndroidWorld itself, which Kestrel may not or cannot change, in three trials. Then the loop stops and reports to the controller, who asks the owner. A single round's trial may guide the next fixes, but never ends the loop.

Reasons: the owner's goal and structure; Coati's own path from 72.4% to 86.5% came from classifying failures and fixing general causes; a predeclared final set keeps a lucky trial from being chosen after the fact; replicated evidence keeps chance from ending the loop early.

### 20. Two configurations: (a) as shipped, (b) screen-only (I7)

- **(a) Kestrel as shipped:** every tool, its data tools included (`list_events`, `create_event`, `set_alarm`, `set_timer`, `find_contact`, `add_contact`, `delete_contact`, `list_sms`, `compose_sms`, `list_calls`, `list_notifications`, `find_media`, `share_media`, `get_location`, `media_control`, `navigate`, `search_conversations`) and the intent tools (`open_url`, `open_deep_link`, `open_settings`). This is a **product score**, reported against Coati's published number with the differences of access stated: Kestrel reads and writes some app data through Android's provider APIs where Coati must use the screen.
- **(b) Screen-only:** the same Kestrel with its data tools and intent tools off, through a **real owner setting** that this plan adds: "Use data tools" on the Advanced page (on by default; off means that Kestrel works only through the screen, opening apps by their launcher entry), stored in the owner's agent settings, read by the tool list that each round offers the model (`Tools.offered(settings)`), so that a tool that is off is neither described nor accepted. A benchmark session sets the same setting in its own settings (`dataTools=off`), never the owner's.

**The prompt follows the same settings (R2-7).** Every instruction of the system prompt and of the tools' descriptions that depends on a capability is rendered from the same effective settings that decide which tools are offered (`Capabilities.of(effective settings)`, the one input of both `Tools.offered` and the prompt's builder), never from a fixed text. With "Use data tools" off, the prompt holds no rule that sends the model to a data tool (such as "read calendar events only through `list_events`" or "add contacts with `add_contact`"), and the guidance for the web says to open the browser app from the launcher and type the address into its address bar instead of `open_url`; with it on, the prompt is as today. This is a general feature of the owner's setting, not of the benchmark: on his phone, turning data tools off gives the same consistent prompt. What remains is what Coati's interface-only setup has: taps, long presses, typing, scrolls, swipes, the system keys, launching apps, waiting, looking closer (OCR, screenshots, Task 10's parse), and Kestrel's own `say`, `ask_user`, `finish`, `fail`, `update_checklist`, `memory` and `skill`.

The owner's goal, "better than Coati", is claimed **only on (b)**; (a) is reported beside it on the same build. Trial 1 runs in both; the improvement loop's trials run in (b); every final set of (b) is accompanied by three trials of (a) on the same build. Reasons: the controller's decision; Coati credits no task won outside the screen, so only (b) is comparable; (a) is what the owner's phone runs, so it is reported too; a real setting keeps the screen-only mode from being a benchmark switch (decision 16), and it is useful on the phone when the owner does not want Kestrel to read his data through providers.

### 21. The manifest, the harness fingerprint, aggregation and comparison (I7, I8)

Each trial's folder holds `manifest.json`, written before its first task and checked at every resume. **The manifest is authoritative** (R2-8): `androidworld open` and every reopen send the session's overrides from the manifest, Kestrel's stored overrides are read back and compared with it, and any mismatch refuses the open, the reopen or the command. A target trial after Task 13 (a round's trial or a final set's) must declare `routeLearning=auto`; `androidworld.ps1 -Command run` without an explicit learning option takes it from the trial's declared kind, and refuses a target trial whose manifest says otherwise.
- **AndroidWorld:** the commit; the seed; `n_task_combinations`; the 116 task names in the suite's order, each with its parameters and the SHA-256 of its evaluator's source file at the pin; the apps' APK names with their SHA-256 from the app-data lock and the forwarder's; the step budget of each task.
- **The concrete task instances** (R2-5): before the first task, the runner persists every instance that `create_suite` made, in order: its class, its full parameters (`instances.pkl.gz`, written with AndroidWorld's own pickling, and `instances.json`, their JSON form for reading), and a digest of each. **A resume never calls `create_suite` again:** it restores the instances from that file and runs the ones without a record, so a scheduled restart cannot change a parameter. Parameters that AndroidWorld derives from the clock or another source that the seed does not fix (**nonces**, such as `MarkorCreateFolder`'s folder name with the time to the second) are declared in `tools\androidworld\nonces.json` (task, parameter path, kind, and the format that a value must have); Task 5 finds them by creating the suite twice in two processes and listing every parameter that differs. A nonce's actual value is kept in the instance's provenance, and for comparing instances **across trials** it is replaced by its declared kind and format: two trials are equivalent when their instance digests are equal with the nonces masked and every nonce's value has its declared format. Any other difference makes the trials different.
- **Kestrel:** the commit and the APK's SHA-256; the configuration ((a) or (b)); the models; every effective limit (decision 23); the session's overrides (mode, screenshots, test mode, data tools, route learning); the platform path (native or WSL2, decision 22).
- **The harness fingerprint** (R2-5): the SHA-256 of an **explicit inventory** of immutable sources and artifacts, `tools\androidworld\fingerprint-inventory.json`, which lists each entry by path or by its artifact's identity: the adapter's runtime sources (`tools\androidworld\*.py`, not its tests), `toolchain.json`, `requirements.lock`, `nonces.json`, `app-data.lock.json`, `egress-allowlist.json`, `benchmark-terms.txt`, `scripts\androidworld.ps1` and `scripts\lib\AndroidWorld.ps1`, `:tools:eval`'s installed jars, AndroidWorld's archive, the forwarder's APK and Kestrel's APK; and, by value, the installed environment's package list (`pip freeze`), the configuration above, and the instances' digests. It **excludes** `tools\androidworld\.runtime\`, `.venv\`, `.cache\`, every generated file (`__pycache__`, the protobuf bindings that AndroidWorld's setup generates) and the WSL distribution's disk; a file that the inventory does not name never enters the fingerprint, so adding one to the folders above changes nothing until the inventory names it.
- **Coati, where it cannot be matched:** the manifest states, and the results repeat, what is not known to match Coati's runs: Coati's paper names no AndroidWorld commit and no app versions, so the same task set, apps and evaluators cannot be claimed; Coati's backbone (decision 17); Coati's step counting (decision 3); the lifecycle's stricter exclusion (decision 4). The results never claim equivalence on these points.

A resume refuses, before its first task, when the fingerprint changed, naming each changed part. **Aggregation** (`summary.py`) joins only trials whose fingerprints are identical apart from the trial's number and time and whose instances are equivalent; **comparison** (`compare.py`) sets configurations, models or builds side by side, each aggregated on its own, and never joins them. Reasons: the controller's decision; a resume on a changed harness or on regenerated instances would mix two experiments in one number; an explicit inventory keeps caches and generated files from making identical harnesses look different; the reader must see what is measured the same way and what is not.

### 22. The platform: native Windows behind a gate, one pinned WSL2 configuration otherwise (I6)

AndroidWorld and android_env are developed on Linux and macOS. Task 6 runs a **bounded platform gate** natively first: within 10 minutes, the runner connects to kestrel-aw without the setup, and a **real tree round trip** must pass with **both accessibility services bound** (Kestrel's, which the `state` hook answers as bound, and the forwarder, which `dumpsys accessibility` lists as bound): `env.reset(go_home=True)` and then `env.get_state()` give a forest that holds the launcher's visible labels as `uiautomator dump` shows them, twice, a second time after a home press. When it passes, every trial runs natively. When it fails or does not finish in time, the same gate runs in the WSL2 configuration; when that fails too, the plan stops and reports.

The **WSL2 configuration** (approved by the controller; the ledger records it as the approved exception to the after-agent check of the user profile's configuration):
- one distribution, `kestrel-aw-runner`, imported with `wsl --import` from Ubuntu 24.04's official root file system archive, pinned by URL and SHA-256 in `toolchain.json`, into `tools\androidworld\.runtime\wsl\`; the WSL version that runs it is recorded in the manifest;
- `%UserProfile%\.wslconfig` with `networkingMode=mirrored` and `hostAddressLoopback=true`, written by `androidworld.ps1 -Command install -Platform wsl`, which records the file before and after;
- Python 3.11.9 (the python-build-standalone release of 3.11.9 for x86_64 Linux, by URL and SHA-256), the same `requirements.lock`, the same AndroidWorld archive, ffmpeg pinned for Linux by URL and SHA-256, and the adb client of the same platform-tools revision as the Windows SDK's, for Linux, by URL and SHA-256.

Each path, separately:
- **Emulator control over gRPC 8554:** the emulator runs on Windows, started by the scripts with `-grpc 8554`, and listens on Windows' loopback. Natively, android_env connects to `localhost:8554`; in WSL2, mirrored networking makes Windows' loopback the distribution's `localhost:8554`.
- **android_env's accessibility callback server:** the wrapper starts a gRPC server inside the Python process on a port that it picks; the forwarder in the emulator connects to `10.0.2.2:<port>`, which the emulator maps to the Windows host's loopback. Natively, that is the Python process. In WSL2, mirrored networking with `hostAddressLoopback` lets the Windows loopback reach the server in the distribution.
- **adb:** the Windows SDK's adb server on `127.0.0.1:5037`, the one that every script uses (`Get-Adb`), owns the devices in both paths. In WSL2, the Linux adb client of the same revision talks to it (`ADB_SERVER_SOCKET=tcp:127.0.0.1:5037`); the runner refuses to start when an adb server listens inside the distribution, so there is never a second server.
- **The bridge:** `androidworld.ps1` starts the runner with `wsl -d kestrel-aw-runner --cd <repo path>`, passing the eval tool's command (which runs on Windows' Java through WSL's interop, so `:tools:eval` stays one program), the run folder by its `/mnt/h/...` path and the environment; the run's output goes to the watched run's log as natively.

Reasons: the controller's decision; the gate decides by the real round trip that every task needs, not by imports; one adb server and one emulator keep the device rules of AGENTS.md as they are; the same versions on both paths keep the rule of one version everywhere.

### 23. "No limit" is a real limit (I13)

`GoalLimits.credits` becomes `CreditLimit`, either `Credits(n)` or `None`; `Limits` never reaches a credit limit of `None`, and "Continue?" never asks about credits then. The Conversations page offers "No limit" beside a number for AI Credits per round, stored as `None`; a profile whose spending counts no credits behaves as today. The benchmark session's commands take the round's limits explicitly (`conversation-type --es limits replies=<budget>,minutes=60,credits=none`, Task 2), and the manifest records every effective limit of every task: replies, working minutes, credits, the wait limit of `androidworld task`, and the trial's credit budget (none). Reasons: the owner set no cap; a huge number would show in "Continue?" texts and in arithmetic, and would be a lie in the manifest.

### 24. The attempt's lifecycle (C2)

Every attempt (one task instance in one trial) has an ID and passes through these phases, which the adapter appends, flushed and synced, to `attempts.jsonl` in the trial's folder: `prepared` (AndroidWorld's `initialize_task` returned), `delivering` (the adapter is about to send the goal), **`started`** (Kestrel durably accepted the goal), `ended` (Kestrel's run ended), `evaluated` (AndroidWorld's check returned). **The boundary is `started`:** before it, Kestrel cannot have acted; after it, it may have. **An attempt whose last recorded phase is `delivering` counts as possibly started**, unless non-delivery is positively established (R2-1).

**The durable dispatch and acknowledgment (R2-1)** is owned in three places, each with its own record:
1. **Python** writes `delivering` with the attempt's ID, synced, before it calls the bridge.
2. **The Java bridge** (`androidworld task`) sends `conversation-type ... --es attempt <id>` and reports Kestrel's acknowledgment back; it writes nothing of its own state that recovery depends on.
3. **Kestrel** records the acceptance **durably** before the command enters the conversation's queue: in the benchmark session's own database, in one transaction, the attempt's ID, the command's tag and the time (`BenchmarkAttempts`, debug-only, a JSON setting of the session, so the database stays at version 6); only after that commit does it answer `typed accepted=<id>`. A second `conversation-type` with an ID that it already accepted is refused (`refused=duplicate-attempt`) and starts nothing.
4. Python writes `started` when the bridge reports the acknowledgment.

**Recovery:** for an attempt whose last phase is `delivering` (the process died, the bridge failed, or the answer was lost), the runner asks Kestrel through `androidworld attempt-state --attempt <id>`, which reopens the trial's session if needed and reads `BenchmarkAttempts`. The answer is `accepted` (the ledger then records `started` and the attempt is a counted failure `lost-after-start`; it is never delivered again), `not-accepted` (only when the session reopened, its acceptance record is readable and holds no such ID, and Kestrel's process has run no command of the session since the attempt's `delivering`: then the attempt is a retryable exclusion), or `unknown` (any other case, which counts as started). So non-delivery is only ever established by Kestrel's own durable record.

Upstream's `suite_utils._run_task` turns every exception into an excluded record that resume retries. `LifecycleCheckpointer` (decision 15) enforces the boundary where records are written and read, without changing AndroidWorld:
- **saving:** an episode that AndroidWorld recorded with an exception is kept as a retryable exclusion only when its attempt never reached `started` and, if it reached `delivering`, recovery answered `not-accepted`. Otherwise it is rewritten into a counted failure: no `exception_info`, score 0, and `aux_data` naming what happened (`timeout-after-start`, `connection-lost-after-start`, `evaluator-exception`, `adapter-fault-after-start`);
- **loading:** an attempt that reached `started`, or that stopped at `delivering` without a positive `not-accepted`, but has no record (the process died, or the run was aborted) is given a counted failure record (`lost-after-start`), so resume never runs it again.
- **after `started`,** the adapter never raises an ordinary exception for a fault of the machinery: it returns `done=False` with the fault in the step's data, so that AndroidWorld evaluates the state as it is.
- **a failed safety guard** (`BenchmarkAvdGuard`, decision 6's device check, the global test mode not on, the forwarder's hash, decision 13, or the egress gate) raises `RunAbort`, a subclass of `BaseException`, which AndroidWorld's `except Exception` does not catch: the run ends at once, the runner writes `abort.json` with the reason and the last attempt, `androidworld.ps1` ends with its own exit code (21), and the trial's results are not accepted until the controller has reviewed the abort; a resume after it needs `-AfterAbort <reviewed reason>`, and the aborted attempt counts as a failure.

Reasons: the controller's decision; a failure after Kestrel acted is Kestrel's attempt and must count, or resume would hide failures by running them again; a broken guard means that the device can no longer be trusted, so no more results may be taken from it.

### 25. Termination, the final claim and the audit, kept apart (I14)

Each attempt records three facts separately: the **termination** (Kestrel's `EndReason`), the **final claim** (`complete` for a `finish` that the host check accepted, `impossible` for `fail`, `none` otherwise) and the **audit's outcome** (Task 11: `accepted`, `rejected:<n>` for the claims that it sent back, `unavailable`, or `not-run`). One function maps them to AndroidWorld: `done = claim != none`, so the official score is the evaluator's score when there was a final claim and 0 otherwise. A run whose audit was unavailable ends `UNVERIFIED` with the claim `complete` and counts as a claim of completion; an explicit report that the task is impossible counts as a final claim, but never as a claim of completion. **False completions** are counted only over real claims of completion: claims `complete` whose score is below 1. Reasons: the controller's decision; mixing the three makes the false-completion rate meaningless, and Coati counts "declared completions" only.

### 26. Route learning without asking: an owner setting, off by default (I3)

On the owner's phone the default stays as plans 8E and 8H built it: route notes become suggestions that the owner approves. Task 13 adds a real owner setting, "Learn app routes after a passed check, without asking", **off by default**. When it is on, a note that passes today's rules is learned at once, but only after the completion audit accepted the run (Task 11). A benchmark session turns it on in its own settings (`routeLearning=auto`), never in the owner's, and the manifest and results name it. No decision of the owner is pending: his phone behaves as today unless he turns the setting on. Reasons: the controller's decision; Coati's AppMemory learns without asking, which the benchmark measures, while the owner keeps his control.

### 27. The bootstrap: phases and their prerequisites (R2-3)

From a fresh checkout, with no caches, no installed toolchain and neither `app-data.lock.json` nor `egress-allowlist.json`, the benchmark comes up in these phases, each of which `androidworld.ps1` checks before it starts and refuses with the missing prerequisite's name:

| Phase | Task | What it does | Needs |
| --- | --- | --- | --- |
| B1 Egress | 3 | `eval.ps1 egress-setup` on kestrel-aw and a capture started; **every live probe and every live run happens inside a capture** | kestrel-aw created (Task 1), Kestrel installed |
| B2 Probe manifest | 3 | a **minimal manifest** in the probe's folder (Kestrel's commit and APK hash, the host device check's result, the model, the limits), written before any live probe | B1 |
| B3 Live probes | 3, 4 | `probe` and `probe --frozen-date`, judged afterwards by the Kestrel-UID part of the egress gate (the other UIDs are only recorded, because the allowlist does not exist yet) | B2, the owner's sign-in |
| B4 Toolchain | 5, 6 | `install` natively: the pinned archives, the venv, the lock, AndroidWorld; then an import check (`android_world.suite_utils`, `env_launcher`, `run_kestrel`); bounded to 20 minutes | the repository |
| B5 Platform | 6 | the bounded gate of decision 22. **A failure of B4's native install or import goes here as a failed native path**, and the gate installs and tries the WSL2 path; the result is recorded in `platform.json`, which every later phase reads | B4 (or its failure), kestrel-aw running, both services bound |
| B6 Setup and first download | 6 | AndroidWorld's `--perform_emulator_setup`. **When `app-data.lock.json` is absent**, the files that it downloads are recorded into the lock (`-RecordAppData` is refused when a lock exists); **when it exists**, every file is verified against it before setup uses it, and a missing lock without `-RecordAppData` refuses | B5, a capture (B1) |
| B7 Egress allowlist | 6 | the reviewed capture of decision 6, committed; from now on the full egress gate applies | B6 |
| B8 Trials | 6 on | full manifests (decision 21), runs and resumes | B5, B6, B7 |

Reasons: the reviewer's finding; each phase depends on a fact that an earlier phase establishes, and checking them by name keeps a step from running on an unproven base, such as a live probe without a capture or a trial without a lock.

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
| Test mode | Blocks the seven SMS tasks | Decision 6: off only inside benchmark sessions on a verified kestrel-aw (by name, no carrier SIM, no Google account), with the egress gate |
| Confirmations, hand-overs and questions with nobody to answer | A confirmation, a hand-over, `ask_user` or "Continue?" would wait for minutes | `androidworld task` answers each one at once with the effect of silence (Task 2's `timeout` answer) and records its kind |
| Safety rules that hold in every mode | Permission dialogs and payment screens are handed over; unasked categories need a confirmation | Decision 2: unchanged; recorded as `blocked=` findings |
| Wi-Fi off tasks | Kestrel's model calls need the network | The emulator keeps its mobile data when Wi-Fi is off; the smoke run includes `SystemWifiTurnOff` to show it; a cut connection is a finding |
| Memory and learning across tasks | Route notes, memory and found contacts could help later tasks | Decision 7: one session per trial, empty at its start, learning as on a phone within it; nothing carries between trials |
| Unpinned downloads | APKs and the forwarder change without notice | Decision 13: recorded once, checked before every run |
| Windows | `run.py` fails at import; temp files go to the user's TEMP; android_env may not work natively | Decisions 15, 14 and 22: Kestrel's runner; TEMP in the git-ignored cache; a bounded native gate, then one pinned WSL2 configuration |
| Upstream's exception handling | `_run_task` turns every exception into an excluded record, which resume runs again | Decision 24: the lifecycle, enforced in `LifecycleCheckpointer`; a failed guard aborts the run |
| The forwarder reinstalled on reconnect | `refresh_env` downloads and installs it again | Decision 13: the installed APK checked against the lock around every task and reconnect; a mismatch aborts |
| `adb root` restarts adbd | A watchdog probe may see the device briefly offline | `androidworld.ps1` opens a watch notice around the setup and each run's first connection |

## File structure

| File | Task | What changes |
|---|---|---|
| `scripts\lib\test-avds.json`, `scripts\lib\TestAvds.ps1`, `scripts\lib\Kestrel.ps1` (image, profile, settings, start), `scripts\lib\DeviceGuard.ps1` (setup check, benchmark data guard), `scripts\create-avd.ps1`, `start-emulator.ps1`, `stop-emulator.ps1`, `cold-boot.ps1`, `install.ps1`, `hook.ps1`; `testavds/.../AvdRole.kt`; `TestAvds` in `tools\eval` and the readers in `scripts\ci` (new fields only); their tests; `docs/testing.md` (the test AVDs), `AGENTS.md` | 1 | The benchmark AVD |
| `app/src/main/.../customization/RoundCustomizations.kt` (`screenshots`, `testMode`, `dataTools`, `routeLearning`), `app/src/main/.../agent/eyes/` (the session's consent), `core/agent/.../goal/GoalLimits.kt` and `loop/Limits.kt` (`CreditLimit`), `core/agent/.../tools/Tools.kt` (`offered(settings)`), `app/src/main/.../settings/` (the Advanced page's "Use data tools", the Conversations page's "No limit"), `app/src/debug/.../EvaluationSessions.kt` (`reopen`), `CustomizationHooks.kt`, `AgentTaskHooks.kt`, `AgentHookAnswers.kt`, the `conversation-type` hook, `app/src/debug/.../BenchmarkDevice.kt` (new), `BenchmarkAttestation.kt` (new), `BenchmarkAttempts.kt` (new); `core/agent/.../tools/Capabilities.kt` (new) and `prompt/` (the capability-dependent sentences and their golden files for both settings); `tools/eval/.../androidworld/BenchmarkDeviceCheck.kt` (new); `core/agent/.../report` (`switches`, the claim), `loop/TaskRun.kt` (its count); their tests | 2 | The benchmark session |
| `tools/eval/src/main/kotlin/dev/kestrel/eval/androidworld/` (new: `AndroidWorldCommand.kt`, `BenchmarkPreflight.kt`, `BenchmarkTask.kt`, `BenchmarkAvdGuard.kt`, `BenchmarkEgress.kt`, `TaskLine.kt`), `hook/Hooks.kt` (new calls), `command/EgressSetupCommand.kt` (kestrel-aw), `command/Arguments.kt`, `ListCommand.kt`; `scripts\androidworld.ps1` (new: `profile`, `probe`), `scripts\lib\AndroidWorld.ps1` (new), `scripts\lib\EvalTool.ps1` (new, `Get-EvalToolCommand`, shared with `scripts\eval.ps1`); their tests | 3 | The `:tools:eval` commands and the owner's sign-in |
| `core/privacy/.../network/NetworkTime.kt` (new), `TimedTrustManager.kt` (new), `NetworkGateway.kt`; `core/providers/.../credentials/CredentialManager.kt`, `client/ProfileClient.kt` (their clock); `app/src/main/.../AppGraph` (one `NetworkTime`); `app/src/debug/.../BenchmarkClock.kt` (new), the hook `benchmark-clock`; `BenchmarkTask.kt` (sets it); their tests | 4 | The network time |
| `tools/androidworld/` (new: `kestrel_agent.py`, `run_kestrel.py`, `lifecycle.py` (`LifecycleCheckpointer`, `RunAbort`, the attempts' ledger, recovery), `fingerprint.py`, `instances.py`, `forwarder.py`, `platform_gate.py`, `kestrel_tool.py`, `summary.py`, `compare.py`, `toolchain.json`, `requirements.in`, `requirements.lock`, `nonces.json`, `fingerprint-inventory.json`, `benchmark-terms.txt`, `tests/`), `scripts\androidworld.ps1` (`install [-Platform native|wsl]`, `test`, `gate`, `setup`, `run`, `results`), `scripts\lib\AndroidWorld.ps1` (with `Assert-BenchmarkBlind`), `scripts\test-scripts.ps1` (runs it), `.gitignore`, `.gitattributes` (`*.py`); their tests | 5 | The adapter, the runner and the toolchain |
| `tools/androidworld/app-data.lock.json`, `tools/androidworld/egress-allowlist.json` (new) | 6 | The setup's records |
| `tools/androidworld/causes.py` (new: the classification's records and counts), `tools/androidworld/tests/` | 9 | The failures' root causes |
| `core/agent/.../observe/` (the poor-tree rule, `VISION` lines), `core/agent/.../port/ScreenParsePort.kt` (new), `app/src/main/.../agent/eyes/VisionParser.kt` (new), `OcrRepair.kt` (new), `prompt/` (the parse's own prompt); `:testapp`'s parse fixtures; their tests | 10 | Vision parse when the tree is poor |
| `core/agent/.../loop/CompletionAudit.kt` (new), `loop/ResultScreens.kt` (new), `loop/TaskRun.kt` (`finish`'s path), `prompt/` (the audit's prompt); their tests | 11 | The completion audit |
| `core/agent/.../loop/ActionVerdict.kt` (new), `loop/Progress.kt`, `loop/Limits.kt`, `tools/Tools.kt` (`expect`), `tools.jsonl`; their tests | 12 | Verification per action |
| `core/customization/...` (route learning), `core/agent/.../guidance/`, `app/src/main/.../customization/` (the Customizations screen's list and the owner's setting); their tests | 13 | Route learning after a passed audit |
| `core/agent/.../loop/CommitCheck.kt` (new), the safety check's commit labels (one list, `:core:safety`); their tests | 14 | The pre-commit check |
| `core/agent/.../loop/RepeatRun.kt` (new), `tools/Tools.kt` (`repeat`), `tools.jsonl`; `:testapp`'s list fixture; their tests | 15 | Loops over list items |
| The layers that each lesson names (`:core:screen`'s actions, `:app`'s overlay, `:core:providers`' request settings); their tests | 16 | Coati's deployment lessons, checked |
| The layers that each round's causes name | 17 | Root-cause fixes |
| `docs/evaluation.md`, `docs/superpowers/specs/2026-11-12-kestrel-design.md` (6, 11.3, 11.6, 11.7, 11.8, 11.9, 12.4, 13.1, 16.5, 19.1, Appendix B, and the sections that Tasks 10 to 17 amend), `docs/testing.md` (the AndroidWorld section), `README.md` (the scripts' paragraph) | 1, 10 to 17, 19 | The results and the documents |

## The order of the tasks and their dependencies

One writer works in this worktree, and every device step builds the worktree as it is, so the tasks run **strictly one after the other**, each starting after the previous task's commit: 1 to 9, 9M, 10 to 19. Plan 9A changes `:core:agent`'s history, progress and tools; Task 9M merges it (I10), and Tasks 10 to 17 build on 9A's `HistoryBudget`, `Progress` and `Tools` as merged.

| Task | Needs | Why |
|---|---|---|
| 1 | – | Every device step needs kestrel-aw and the scripts that accept it |
| 2 | 1 | The benchmark session checks the AVD's name |
| 3 | 2 | Its commands use the session's hooks; its gate signs in the profile and shows the clock's failure |
| 4 | 3 | The fix needs Task 3's reproduction and its `probe` |
| 5 | 4 | The adapter calls `androidworld task`, which sets the network time |
| 6 | 5 | The platform gate, the setup and the smoke run need the adapter and the toolchain |
| 7 | 6 | The baseline needs a smoke run without a fault of the machinery |
| 8 | 7 | The strongest model's trial uses trial 1's build, so the two differ only by the model |
| 9 | 7, 8 | The classification reads both trials |
| 9M | 9, 9A in `main` | The merge, its integration gate and a fresh baseline on the merged build |
| 10 | 9M | Perception, measured against 9M's build and classification |
| 11 | 10 | The audit reads the observation, with Task 10's lines |
| 12 | 11 | Verdicts per action feed the audit's evidence and share `TaskRun` with Task 11 |
| 13 | 11 | Route memory learns only after a passed audit |
| 14 | 12 | The commit check runs where Task 12's verdicts are made |
| 15 | 12, 14 | A loop records an item only on a verified change, and each commit in it passes the commit check |
| 16 | 15 | The lessons are checked on the agent as Tasks 10 to 15 left it |
| 17 | 16 | Rounds start from a full trial of Tasks 10 to 16's build |
| 18 | 17 | The predeclared final set runs on the round's frozen build |
| 19 | 18 | Its results |

## Task 1: The benchmark AVD `kestrel-aw` in the registry

**Spec:** 6 (devices), 16 (testing); `docs/testing.md`, the test AVDs.

**Interfaces:**
- `scripts\lib\test-avds.json` gains the entry `{ "name": "kestrel-aw", "role": "benchmark", "port": 5570, "disposable": false, "locks": ["emulator-kestrel-aw.lock"], "image": "system-images;android-33;google_apis;x86_64", "profile": "pixel_6", "grpcPort": 8554, "hardware": { "audioInput": "no" } }`. The top-level `image`, `profile` and `hardware` stay the defaults of entries that do not name their own; an entry's `hardware` names only the keys that it changes.
- `TestAvds.ps1`: `$TestAvdRoles = @('owner', 'clean', 'benchmark')`; `ConvertFrom-TestAvdEntries` returns also `Image`, `Profile`, `GrpcPort` (`$null` without one) and `Hardware` (the merged block). It refuses a gRPC port outside 1024 to 65535 or used twice, a `grpcPort` on an entry whose role is not `benchmark`, a benchmark entry without one, more than one benchmark entry, a disposable benchmark entry, and an unknown hardware key. `Test-AvdServesNeed -Role -Needs owner|clean|benchmark`: `benchmark` is served only by the benchmark role, which serves nothing else; the rules for `owner` and `clean` are unchanged otherwise. `Get-BenchmarkAvd` returns the one entry or `$null`.
- `Kestrel.ps1`: `New-KestrelImageAvd -Avd <entry>` takes the entry's image and profile; `Get-KestrelAvdSettings -Avd <entry> [-New]` adds `hw.audioInput` for kestrel-aw; `Get-KestrelAvdImageFolder -Avd <entry>`; `Start-TestAvdProcess` adds `-grpc <GrpcPort>` for an entry that has one; `Assert-TestDevice -Needs benchmark` accepts only kestrel-aw, and `-Needs owner|clean` refuse it with the reason "kestrel-aw runs only AndroidWorld (docs\testing.md, the test AVDs)". `Assert-SameTestDevice` takes the same values.
- `DeviceGuard.ps1`: `Get-EmulatorSetupProblem` also names a missing or different `-grpc <port>` in qemu's command line for an entry with a gRPC port. `Get-BenchmarkAvdState -Serial` reads the number of Google accounts and Kestrel's profiles (as `Get-OwnerDataState`); `Assert-BenchmarkAvd -Serial -Before <state>` refuses when the AVD holds a Google account, and after a step when the default profile's kind, ID or credential changed or a profile was added or removed. `Start-DeviceDataGuard` uses it for the benchmark role, so every script that uses the guard checks kestrel-aw in the same way. `Assert-EmulatorHealthy` measures kestrel-aw as it measures kestrel-api37.
- `create-avd.ps1 -Name kestrel-aw` installs kestrel-aw's image and platform with sdkmanager when they are missing, installs the pinned emulator, makes the AVD from its own image and profile, writes the settings (6 CPUs, 4096 MB, the keyboard, `hw.audioInput=no`), and sets up nothing else: no clean-AVD apps, no account, no profile.
- The scripts that accept kestrel-aw: `start-emulator.ps1`, `stop-emulator.ps1`, `cold-boot.ps1` (its checks around the boot: no Google account, the profile unchanged, `pm path dev.kestrel` when it was installed), `install.ps1` (as for a clean AVD: Kestrel, never `-TestApp`), `hook.ps1` (with `provider-delete`, `provider-clear` and every hook that removes or replaces a profile refused there, as on kestrel-api37), `eval.ps1 egress-setup` (PCAPdroid, decision 6), and `androidworld.ps1` (Task 3). Every other script refuses it through its `-Needs`.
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
2. Under `emulator-kestrel-aw.lock`: `scripts\create-avd.ps1 -Name kestrel-aw`; `$serial = scripts\start-emulator.ps1 -Avd kestrel-aw` (the capacity check passes or the step waits until the other AVDs are closed); `adb -s $serial emu avd name` says `kestrel-aw`; `getprop ro.build.version.sdk` is 33; `getprop ro.product.model` names the emulator's Google APIs build; qemu's command line holds `-grpc 8554`, `-gpu swiftshader`, `-crash-report-mode disabled` and both cold-start options; `adb -s $serial root` answers that adbd runs as root, then `adb -s $serial unroot`; `dumpsys account` counts no `com.google` account; `getprop gsm.version.ril-impl` names the emulator's RIL and `getprop gsm.sim.operator.numeric` is `310260` (the emulator's simulated SIM, decision 6); `scripts\cold-boot.ps1 -Serial $serial` passes; `scripts\stop-emulator.ps1 -Serial $serial`.
3. `docs/testing.md` (the test AVDs' table and rules: what kestrel-aw holds, what may run there, its lock, its owner step) and `AGENTS.md` (one paragraph with the same rules, including that test mode may be off only inside benchmark sessions on a verified kestrel-aw, decision 6) are written in this task. Commit:
```
feat(scripts): kestrel-aw, the registry's benchmark AVD for AndroidWorld (plan 9B, Task 1)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 2: The benchmark session in Kestrel's debug hooks

**Spec:** 11.4 (tools), 11.6 (screenshots), 11.7 (limits), 12.3 (modes), 12.7 (test mode), 15 (settings), 22.9.1 (evaluation sessions).

**Interfaces:**
- `RoundOverrides` gains `screenshots: ScreenshotScope = ScreenshotScope.ASKED` with `ALL_APPS` (`screenshots=all`), `testMode: TestModeOverride = KEEP` with `OFF` (`testMode=off`), and `dataTools: Boolean? = null` (`dataTools=off`, decision 20). A session's `ScreenshotConsent` is `SessionScreenshotConsent(approvals, scope)`: with `ALL_APPS`, `approved(package, provider)` is true for every package; with `ASKED` it is today's `ScreenshotApprovals`. The rules that refuse a screenshot before consent is asked stay where they are, and a test proves that they still refuse with `ALL_APPS`. A round reads test mode from the global setting unless its session carries `testMode=off`, `BenchmarkDevice` accepts the device and the round's command consumed a matching attestation (decision 6); the global setting is never written.
- `BenchmarkDevice` (debug): Kestrel's own, independent refusal: the device's `ro.boot.qemu.avd_name` is `kestrel-aw` (a constant that a test ties to the registry's entry) and the device is an emulator. It never reads telephony or accounts, which an ordinary app cannot read fully on API 33.
- `BenchmarkAttestation` (debug, R2-4): the hook `benchmark-attest --es session <id> --es bound <open|reopen|attempt id> --es bootId <id> --el uptimeMs <ms> --es result pass` stores, in memory, one attestation for that session and that operation when the boot id equals the one that Kestrel reads from `/proc/sys/kernel/random/boot_id` (refusing when it cannot read it) and its own uptime is at most 120 s later than the attested one. A benchmark session's open or reopen with `testMode=off`, and each `conversation-type` of such a session, **consume** the matching attestation and refuse without one. `:tools:eval`'s `BenchmarkDeviceCheck` (Task 3) makes the host side's checks (decision 6) and sends the hook; Task 2's tests use a fake check.
- `BenchmarkAttempts` (debug, R2-1): `conversation-type ... --es attempt <id>` in a benchmark session commits the attempt's ID, the tag and the time to the session's database before the command is queued, and only then answers `typed accepted=<id>`; a known ID answers `refused=duplicate-attempt` and starts nothing. `benchmark-attempt --es session <id> --es attempt <id>` answers `accepted tag=<t>`, `not-accepted commands-since=<n>` (the number of the session's commands after the newest acceptance) or an error, read from the database.
- **The capabilities (R2-7):** `Capabilities.of(effective settings)` is the one input of `Tools.offered` and of the system prompt's builder; every capability-dependent sentence of the prompt and the tools' descriptions is rendered from it (decision 20).
- **"Use data tools"** (decision 20): a real owner setting in the agent's settings, on by default, on the Advanced page with the sentence "Off: Kestrel works only through the screen; it reads and changes nothing through Android's data access." `Tools.offered(settings)` gives each round its tool list; with the setting off, the data tools and the intent tools are neither described nor accepted, and `open_app` opens an app only by its launcher entry. A session's `dataTools=off` sets it for the session's rounds only.
- **"No limit"** (decision 23): `GoalLimits.credits: CreditLimit` (`Credits(n)` or `None`), `Limits` never reaching `None`, the Conversations page's "No limit" choice for AI Credits per round, and the stored setting's migration: a stored number stays that number. The database stays at version 6 (the setting is JSON in the settings table).
- `customization-eval do=open --es fixture none --es mode full-auto --es screenshots all --es testMode off --es dataTools off|on --ez benchmark true`: a benchmark session. `screenshots`, `testMode`, `dataTools` and `benchmark` are refused on any device that `BenchmarkDevice` does not accept, and the first three are refused without `benchmark`. The session is marked as a benchmark session in its own settings. `do=reopen --es session <id>` reconnects to an existing benchmark session after a restart of Kestrel's process, with the same checks (decision 7); `do=close --es session <id>` ends it as today.
- `conversation-type ... --es limits replies=<n>,minutes=<m>,credits=<c|none>`: in a benchmark session only, `n` from 1 to 500, the command's round limits are exactly these (decision 23). Refused elsewhere.
- `agent-answer -Tag k --es answer timeout`: in an evaluation session only, ends the tagged task's open question at once as the end of its wait would: a confirmation counts as not given (as silence), a hand-over ends as `HAND_OVER_EXPIRED`, "Continue?" at a limit pauses the round (`PAUSED_AT_LIMIT`), `ask_user` gets no answer, and "I'm not getting anywhere. Should I keep trying?" ends the task as stuck. It answers `answered tag=<k> asking=<kind> channel=timeout`.
- `agent-task -Result -Tag k --ez answer true`: for a command of a benchmark session only, adds `answerFrom=say|summary|none answer=<base64 of the UTF-8 text>` (empty for none) to the line; elsewhere it refuses. The rule that picks the text is one function, `BenchmarkAnswer.of(said, summary)`.
- Every `agent-task` line gains `switches=<n>`, the number of switches to the versatile model in the run (`TaskReport.switches`), counted where `Escalate.SWITCHED` and a provider error's switch happen, and `claim=complete|impossible|none` (`TaskReport.claim`, decision 25), set where `finish`'s host check accepts and where `fail` ends the run.
- `benchmark-transcript -Tag k --es into <device path>`: for a command of a benchmark session only, writes the command's whole run as JSON lines into a file under Kestrel's debug export folder, from which `:tools:eval` pulls it: each request's messages as sent (system prompt, observations, tool results, the screenshots replaced by their size), each reply with its tool call, each step's result line, the safety check's decision and the end. Refused elsewhere. Screenshots are never written (spec 11.6, D35).

**Decisions:**
- The answer text leaves the device only for a benchmark session. Reason: the hooks never answer with screen text or a `say` text for the owner's data (spec 14.2, the hooks' rule); on kestrel-aw every value is AndroidWorld's fixture data. The same holds for the transcript, which the classification of failures needs (decision 19), because a run line's kinds and counts cannot show why a run failed.
- `timeout` gives the effect of silence at once instead of an invented answer. Reason: nobody is there to answer, and AndroidWorld's agents cannot ask; silence is what Kestrel's design already defines for "no answer", and waiting 30 s to 3 minutes for it would only cost time.
- The step limit is a command's override, not a change of the owner's page. Reason: each task has its own budget, and the Conversations page is the owner's setting.
- Test mode's override is checked at every round's start, not only at the session's open. Reason: a session persists across reboots (decision 7), and the device's state could change between commands.

**Behaviours to test:**
1. (A) `SessionScreenshotConsent` with `ALL_APPS` approves any package; with `ASKED` it reads the session's approvals as before.
2. (G or A, wherever the refusals live) With `ALL_APPS`, the home screen, the recent apps, an agent-free app, Google Play services and a secure window still get no screenshot, and a model without images gets none.
3. (A) `open` with `benchmark`, `screenshots=all`, `testMode=off` or `dataTools` on a device named otherwise is refused and creates no session; the three overrides without `benchmark` are refused.
4. (A, C1, R2-4) `BenchmarkDevice` refuses a device named otherwise and a non-emulator. `BenchmarkAttestation` refuses an attestation with another boot id, one whose uptime lies more than 120 s back or ahead of Kestrel's own, one for another session or operation, one with `result` other than `pass`, a second use of a consumed attestation, and any attestation when Kestrel cannot read its boot id; a session's open with `testMode=off` and a command of such a session refuse without a matching attestation, before any round; an attestation made before a restart of the process is gone after it. An ordinary evaluation session and an owner's round keep test mode on; after a round that failed in the middle, and after Kestrel's process was killed during a round, the global test mode reads on and no round of another session runs with it off.
5. (A, C1) With `testMode=off` and a consumed attestation, a scripted `compose_sms` to a non-owner number runs; the security floor, the hand-over of a call and the confirmation of an unasked category still apply.
6. (G, I7) `Tools.offered` with "Use data tools" off offers none of the data and intent tools and refuses a call of one as an invalid call; with it on, the list is as today; the session's override does not change the owner's setting.
6a. (G, R2-7) **Prompt golden files for both settings:** the system prompt and the tools' descriptions rendered with "Use data tools" on equal today's golden files byte for byte; rendered with it off, they equal new golden files that hold no sentence naming a data or intent tool and hold the browser guidance (open the browser app, type into its address bar); a test fails when any capability-dependent sentence is rendered from anything but `Capabilities`.
6b. (A, device on the twin with the scripted model, R2-7) **Functional fixtures in screen-only mode:** with "Use data tools" off, a scripted task that adds a contact goes through the contacts app's screens, and a scripted task that opens a web page goes through the browser's address bar; each request's prompt and tool list are the screen-only ones.
6c. (A, R2-1) `conversation-type --es attempt a1` commits `a1` before the command is queued and answers `typed accepted=a1`; a second call with `a1` answers `refused=duplicate-attempt` and starts nothing, also after a restart of the process; `benchmark-attempt` answers `accepted` for `a1`, and `not-accepted commands-since=0` for an ID never sent; a crash injected between the commit and the answer leaves `a1` accepted.
7. (G, A, I13) `Limits` with `CreditLimit.None` never reaches a credit limit and its "Continue?" never names credits; a stored number reads as `Credits(n)`; the page stores "No limit" as `None`.
8. (A) `conversation-type --es limits replies=3,minutes=60,credits=none` in a benchmark session ends the scripted run after 3 replies at its limit; outside a benchmark session, and with 0 or 501, it is refused.
9. (A) `reopen` of a benchmark session after a restart of the process finds its store; `reopen` on another device is refused.
10. (A) `timeout` for a confirmation, a hand-over, `ask_user`, "Continue?" and the stuck question gives the same end as each wait's end, which the existing tests of those waits state.
11. (A) `BenchmarkAnswer.of`: the last of several `say` texts; the summary when there is no `say`; none when there is neither; non-ASCII text survives base64; the answer is refused for a command outside a benchmark session.
12. (G) A scripted run with one switch to the versatile model reports `switches=1`, and a run without one `switches=0`; a run that ends in `finish` reports `claim=complete`, one that ends in `fail` `claim=impossible`, and one stopped at a limit `claim=none`.
13. (A) `benchmark-transcript` writes every request, reply and step of a scripted run in order, with each screenshot replaced by its size, and is refused for a command outside a benchmark session.
14. The release audit still says "No debug classes."
15. (E, R2-4) `BenchmarkDeviceCheck` with fake adb answers passes the emulator's RIL, `310260` and the emulator's ICCID, and **fails closed** on: another operator, another ICCID, a second subscription in `dumpsys telephony.registry`, an unknown SIM state, a `service call` that errors or answers in an unknown form, a read that times out, one Google account, and a name mismatch between `emu avd name` and `ro.boot.qemu.avd_name`; on a pass it sends `benchmark-attest` with the boot id and uptime that it read in the same check.

**Owns:** row 2 of the File structure, and `tools/eval/.../androidworld/BenchmarkDeviceCheck.kt` with the command `androidworld device-check` (Task 3 uses it); spec 11.4's, 11.7's, 12.7's and 15's amendments ("Use data tools" and its prompt, "No limit", test mode in benchmark sessions).

**Gate:**
1. `scripts\gradle.ps1 :core:agent:test :app:testDebugUnitTest :tools:eval:test kestrelCheckDebugClassesRelease`, then `--stop`. Counts: A +14, G +4, E +1 at least.
2. **On the real API 33 AVD, before the owner's sign-in (R2-4):** on kestrel-aw (lock held; `scripts\install.ps1 -Serial emulator-5570`), `scripts\eval.ps1 androidworld device-check --device emulator-5570` passes and prints each fact that it read (the RIL, the SIM state, the operator, that the ICCID is the emulator's, the account count, the boot id), which proves the pinned `service call` code on API 33; a session's open with `testMode=off` succeeds right after it, and fails when sent without the attestation, with an attestation older than 120 s, and after `scripts\cold-boot.ps1` with the attestation of the previous boot. With the stand-in profile (`scripts\hook.ps1 -Serial emulator-5570 provider-standin -On true`, put back afterwards), `state` reads test mode on before and after; the same open on kestrel-api37b (lock held) is refused. The owner's sign-in (Task 3) waits for this step. No live call in this task. Commit:
```
feat(debug): benchmark sessions on kestrel-aw: full-auto with screenshots, test mode off on a verified device, screen-only, explicit limits, the run's answer (plan 9B, Task 2)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 3: The `:tools:eval` commands, the owner's sign-in and the clock's failure shown

**Spec:** 16.5 and 22.9 (the evaluation's live runs and the egress check); D25 (test mode).

**Interfaces:**
- `scripts\eval.ps1 androidworld <do> --device <serial> ...`, each refusing every AVD but the benchmark AVD, and every other command of `:tools:eval` refusing kestrel-aw (`AvdRole.BENCHMARK`):
  - `open --trial <folder>`: the series' preflight (`BenchmarkPreflight`) **from the trial's manifest**, which is authoritative (decision 21; the configuration, the model, the limits and the session's overrides, route learning included, come from it, never from separate flags): the device is kestrel-aw; `BenchmarkDeviceCheck` (Task 2) passes and attests the open or reopen (decision 6); `BenchmarkAvdGuard.before` (no Google account; the emulator's SIM only; Kestrel answers its profiles; the default is a Copilot profile with its credential; the global test mode on); the installed Kestrel is the build that the trial's manifest names (`state`'s commit and the APK's hash); test mode on (`Preflight`'s rule); the live gate (`LiveGate`); listening off and checked off; the evaluation's kept set (`EvalPermissions`); Kestrel's accessibility service on, together with the forwarder's when the forwarder is installed (decision 9), read back; the egress capture started (decision 6). Then the trial's benchmark session: **created** with the manifest's overrides (`testMode=off`, `dataTools=off` for (b), `routeLearning=auto` where the manifest declares it, decision 26) when the trial's folder holds no session ID, and **reopened** by its ID otherwise (decision 7); in both cases the session's stored overrides are read back and any difference from the manifest refuses the open. The manifest's model, when it names one, is used as both of the profile's models for every command of the series (decision 17). It writes the session's ID into the trial's folder, and pushes a restore for each change onto a restore file there, so that `close`, a later `open` or the operator can put the device back after a crash of the PC side.
  - `task --goal-file <path> --budget <n> --attempt <id> --out <path>`: one AndroidWorld task, as decisions 3, 7 and 24 say: the services checked and set again if needed; `BenchmarkAvdGuard` and the forwarder's hash checked (a failure exits with the abort code 21, which the adapter turns into `RunAbort`); `BenchmarkDeviceCheck` attests the attempt's ID; the network time set; a new conversation in the trial's session; the goal typed with `conversation-type --es attempt <id> --es limits replies=<n>,minutes=60,credits=none` and the live flag. The bridge **reports** Kestrel's acknowledgment (`accepted`, `refused` or `unknown` when the call's outcome is lost) in its output as soon as it has it, and Python writes the ledger's phases (decision 24); the bridge keeps no state that recovery depends on. Then a wait that reads `agent-state` every 5 s and answers each question with `timeout`, recording its kind; the result with `--ez answer true`; the transcript pulled into the results folder (`benchmark-transcript`, Task 2); `BenchmarkAvdGuard.after` and the forwarder's hash again. It writes one JSON object (`TaskLine`) to `--out` and prints a progress line every 60 s while it waits. The wait has a limit: Kestrel's own 60 working minutes plus 15 minutes; past it, the command sends `goal-control do=stop-typed` and records `fault=timeout-after-start`.
  - `attempt-state --trial <folder> --attempt <id>`: recovery's question (decision 24): reopens the trial's session when needed and answers `accepted`, `not-accepted` (only under decision 24's conditions) or `unknown`.
  - `probe [--frozen-date]`: one fixed task, "Open the Clock app.", with 10 replies, in a session of its own, written as a `TaskLine` to the console; it refuses unless an egress capture runs and the probe's folder holds its minimal manifest (decision 27, B1 and B2); with `--frozen-date` it first sets the device's clock as AndroidWorld does (`auto_time` and `auto_time_zone` off, time zone UTC, the date 2023-10-15 15:34 UTC through `adb root`), and puts the clock back afterwards (`auto_time` and `auto_time_zone` on, the time zone that it read).
  - `close [--end-trial]`: stops the egress capture and keeps its file in the trial's folder, runs the restores of `open` in reverse order, and checks `BenchmarkAvdGuard.after`; with `--end-trial` it also ends the trial's session. Without it, the session stays for the next `open` (decision 7).
  - `egress-check --trial <folder>`: judges the trial's captures by decision 6's gate and ends with exit code 22 and the offending UID and destination when it fails.
- `TaskLine` (JSON, one object): the attempt's ID and its last phase; `termination` (the `EndReason`), `claim` (`complete|impossible|none`), `audit` (`accepted|rejected:<n>|unavailable|not-run`), `done` (decision 25's mapping, one function); `steps`, `workMs`, `credits`, `models`, `usage`, `switches`, `mode`, `context`, `fronts`, `path`, `answerFrom`, `answer`, `asked` (kinds in order), `blocked` (the safety rule by kind), `servicesRestored`, `forwarderSha256`, `limits` (the effective limits), `error` (the provider error's kind, when the run ended as `PROVIDER`), `fault` (a fault of the machinery, else null).
- `scripts\lib\EvalTool.ps1`: `Get-EvalToolCommand` gives the java executable, the class path and the main class of `:tools:eval`'s installed copy, building it first when its sources are newer (the rule that `scripts\eval.ps1` has today, moved here; `eval.ps1` uses it unchanged).
- `scripts\androidworld.ps1 -Command profile|probe [-FrozenDate]`: a long device script with the watchdog's entry point (`-Serial` is the benchmark AVD's serial from the registry); it takes `emulator-kestrel-aw.lock`, starts kestrel-aw when needed, checks its name, setup and health, and runs the guard before and after. `profile` checks first whether the default profile is a Copilot profile with its credential, and asks the owner only when it is not: it puts `auto_time` back on, closes kestrel-aw and starts it with `-Window`, installs Kestrel when it is missing, asks the owner (`Read-OwnerAnswer`) to sign in to Copilot in Kestrel's Providers page and to make it the default, checks `provider-standin`, and closes and starts kestrel-aw again without a window. `probe` runs `eval.ps1 androidworld open`, `probe`, `close`.

**Decisions:**
- The adapter's bridge to Kestrel is `:tools:eval`, not Python. Reason: the hooks' client, its quoting, its waits, its refusals and the restores of a series exist there once; a second client in Python would be a second rule.
- The guard after each task, not only after the series. Reason: a profile that changes in the middle of a trial of 8 hours must stop it at once.
- The reproduction uses the real provider. Reason: the failure is the TLS check of the real certificates; a stand-in would not show it.

**Behaviours to test:**
1. (E) `task` with a fake device and fake hooks: it starts a new conversation in the series' session, attests the attempt, types the goal with the attempt's ID and the explicit limits, reports `accepted`, answers a confirmation and an `ask_user` with `timeout` and records both kinds, reads the answer, pulls the transcript, and writes the `TaskLine`; a call refused before Kestrel committed reports `refused` with `fault=not-delivered`; a call whose outcome is lost reports `unknown`; the wait limit records `fault=timeout-after-start`; a lost device after acceptance records `fault=connection-lost-after-start`.
1a. (E, R2-1) `attempt-state` answers `accepted` for an attempt that Kestrel committed, `not-accepted` only when the session reopened, its record is readable, the ID is absent and no command ran since, and `unknown` when the session cannot be reopened, the record cannot be read, or a command ran since.
2. (E, I14) The `done` mapping over termination and claim for every `EndReason`, with an unavailable audit (`UNVERIFIED`, `claim=complete`, `done=true`) and an explicit report that the task is impossible (`claim=impossible`, `done=true`, never a claim of completion).
3. (E) `open` refuses kestrel-api37 and kestrel-api37b, a failed device check, a device with a Google account, a SIM that is not the emulator's, a stand-in or missing profile, the global test mode off, and listening that stays on; it creates one benchmark session with the manifest's overrides, and a second `open` of the same trial reopens the same session ID; **a reopened session whose stored overrides differ from the manifest (such as `routeLearning`) is refused (R2-8)**; its restores run in reverse order on `close` and after a failure in the middle of `open`; `close` without `--end-trial` leaves the session and `close --end-trial` ends it.
4. (E) The services rule: a setting with only the forwarder becomes both, joined with `:`, and the task records `servicesRestored=1`; a setting with both is left as it is.
5. (E) `BenchmarkAvdGuard` fails, with the abort code, on a changed profile ID, on a Google account, on another SIM and on the global test mode off; `task` exits with the abort code when the forwarder's hash differs from the lock's.
6. (E, C1) `egress-check` fails on a capture with a connection of Kestrel's UID to a host outside `network-allowlist`, and on another UID's connection to a destination outside the benchmark allowlist, and passes a capture that holds only allowed ones.
7. (E) `probe --frozen-date` sets the four settings and the date in AndroidWorld's order and puts the clock back also when the task fails.
8. (E) `suite`, `run` and `poison` refuse kestrel-aw.
9. (S) `androidworld.ps1 -Command profile` asks nothing when the profile is there, and asks once when it is not; it refuses without the lock; `Get-EvalToolCommand` gives the same command line that `eval.ps1` used before.

**Owns:** row 3 of the File structure.

**Gate:**
1. `scripts\gradle.ps1 :tools:eval:test`, then `--stop`; `scripts\test-scripts.ps1`. Counts: E +10, S +2 at least.
2. **Bootstrap B1 and B2 (decision 27):** `scripts\eval.ps1 egress-setup --device emulator-5570` (PCAPdroid); `scripts\androidworld.ps1 -Command probe` refuses before both exist, which the gate shows once.
3. **The owner's one step (about 3 minutes), after Task 2's device gate passed:** `scripts\androidworld.ps1 -Command profile`. The script asks him to sign in to Copilot in Kestrel on kestrel-aw's window and to make the profile the default; it checks the result and records the profile's `id=` in the ledger (the ID only). This is the only owner step of the plan.
4. **B3:** `scripts\androidworld.ps1 -Command probe` (inside a capture, with its minimal manifest): with the real date the probe passes (`end=FINISHED`, the Clock app in `fronts=`, its credits recorded), and the Kestrel-UID part of the egress gate passes.
5. **The failure, shown:** `scripts\androidworld.ps1 -Command probe -FrozenDate`. Expected: `end=PROVIDER` with an `error=` kind of a TLS or certificate failure and 0 credits. The ledger records the line. Any other result is reported to the controller before Task 4 starts, because decision 8 rests on it.
6. `git -C H:\Code\kestrel status --short` is empty. Commit:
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
- `tools\androidworld\toolchain.json`: for the native path, `python` (`version`, `url`, `sha256`) and `ffmpeg`; for the WSL2 path (decision 22), `wsl.rootfs` (`url`, `sha256`), `wsl.python` (python-build-standalone 3.11.9, `url`, `sha256`), `wsl.ffmpeg` and `wsl.adb` (the Linux platform-tools of the Windows SDK's revision, `url`, `sha256`); for both, `androidWorld` (`repository`, `commit`, `archiveUrl`, `sha256`). `requirements.in` names AndroidWorld's `requirements.txt` at the pin plus pytest; `requirements.lock` is its resolution with hashes for Python 3.11.9 that covers the Windows x64 and the Linux x86_64 files of each pinned version, made with `pip-compile --generate-hashes`, whose version the file's header names.
- `kestrel_tool.py`: `run_task(goal, budget, attempt) -> TaskLine` writes the ledger's `delivering` (synced) through `AttemptLedger`, then runs `Get-EvalToolCommand`'s command line (given by the script in an environment variable as JSON) with `androidworld task`, a goal file and an output file in the run's folder, and writes `started` as soon as the bridge reports `accepted` (decision 24). Exit code 21 raises `RunAbort`. When the bridge reports `refused` before Kestrel's commit, it raises `KestrelMachineryError` (a retryable exclusion only after `attempt-state` answers `not-accepted`); when the outcome is `unknown` or the bridge failed after `delivering`, it asks `attempt-state` and treats anything but `not-accepted` as started; after `started`, it returns the `TaskLine` with its `fault`.
- `kestrel_agent.py`: `KestrelAgent(env, tool, ledger, name='kestrel')`, decision 3's `step` and `reset` (I5); `data` of the first step holds the `TaskLine` without `answer`, and the later steps `{'kestrel': 'ended'}`. It keeps each `TaskLine` for the runner.
- `lifecycle.py`: `AttemptLedger` (`attempts.jsonl`, appended, flushed and synced; each line the attempt's ID, task, instance, phase and time), `RunAbort(BaseException)`, and `LifecycleCheckpointer(Checkpointer)` over AndroidWorld's `IncrementalCheckpointer`, with decision 24's rules for saving and loading. One function, `retryable(episode, ledger, recovery)`, says whether an exception record may stay an exclusion; the runner and `summary.py` share it. At the start of every run and resume, `recover(ledger)` asks `attempt-state` for every attempt whose last phase is `delivering` and records the answer before any task runs.
- `fingerprint.py`: `HarnessFingerprint.of(trial, inventory)` over `fingerprint-inventory.json` (decision 21) and `manifest.json`'s writer; the runner writes the manifest before the first task and refuses a resume whose fingerprint differs, naming each changed part.
- `instances.py` (R2-5): `persist(suite, trial)` writes `instances.pkl.gz` and `instances.json` before the first task; `restore(trial)` rebuilds the suite from them on every resume, without `create_suite`; `digest(instance, nonces)` masks the declared nonces for comparisons across trials and keeps their actual values in provenance; `nonces.json` is read from `tools\androidworld\`.
- `forwarder.py`: installs the verified forwarder APK before the runner connects, checks the installed one's SHA-256 against the lock (decision 13), and is called by `androidworld task` through the eval tool and by the runner after a reconnect.
- `platform_gate.py`: decision 22's gate, bounded to 10 minutes, ending with a JSON result (`passed`, the path, the counts of forest nodes and labels found, both services' states).
- `run_kestrel.py --console_port 5570 --adb_path <adb> --checkpoint_dir <dir> --trial <folder> [--tasks a,b] [--n_task_combinations 1] [--task_random_seed 30] [--perform_emulator_setup] [--stop_after <n>] [--after_abort <reason>]`: decision 15. It refuses a console port other than the benchmark AVD's. `--stop_after 10` ends the process after ten new instances, so that the script can cold-boot kestrel-aw and resume (decision 4). After each task it appends the task's line to `tasks.jsonl` in the run's folder: `task`, `instance`, `attempt`, `goal`, `budget`, `score` (AndroidWorld's `agent_successful`), `phase`, `retryable` with its reason, and the `TaskLine`. On `RunAbort` it writes `abort.json` and ends with exit code 21; a later run of the same trial refuses without `--after_abort`.
- `summary.py <run folder>... [--into <file>...]` (**aggregation**): reads `tasks.jsonl`, `attempts.jsonl`, the manifest and the checkpoint; refuses folders whose fingerprints differ (decision 21); writes `summary.json` (per trial: instances, the success rate as the mean of the official scores over the 116 instances, rates by difficulty and by tag, the false-completion rate over claims of completion only (decision 25), the counts of terminations, claims and audit outcomes, the retryable exclusions and their reruns with reasons, the failures after `started` by kind, blocks by rule, the tasks whose decisive change a data tool made in (a), credits in all and per task, steps, time per episode, the manifest's versions and limits); with three trials, their mean, range, sample standard deviation and pass3, and for each task how many trials passed it. `--final-set <ledger id>` checks that the three folders are the final set that the ledger predeclared and answers the success criterion (decision 19: the mean above 86.5%) and the robustness figure (all three above). With `--into`, it replaces the block between `<!-- androidworld-results <form> -->` and `<!-- /androidworld-results -->` in each file and keeps the rest byte for byte, refusing when a marker is missing or doubled.
- `compare.py <aggregate>...` (**comparison**): sets aggregated configurations, models or builds side by side, by task and in total, with Coati's published row, and never joins their trials.
- `scripts\androidworld.ps1 -Command install [-Platform native|wsl]|test|gate|setup|run|results`: `install` (decisions 14 and 22); `test` runs the Y tests; `gate` runs decision 22's gate; `setup` and `run` are Task 6's and later tasks' (`run -Tasks <list> -Trial <name> -Kind smoke|baseline|part|round|final -Configuration a|b [-Model <id>]` or `-Resume <folder> [-AfterAbort <reason>]`; the trial's manifest is written from these and from the plan's state, and **route learning is not a flag**: from Task 13 on, a trial of kind `round` or `final` declares `routeLearning=auto`, and the script refuses one whose manifest says otherwise, R2-8); `results -Trials <folders>`. Every command checks decision 27's phase prerequisites first and names the missing one. `setup` and `run` take the lock, start or check kestrel-aw, cold-boot it first, check the app-data lock (decision 13), run `eval.ps1 androidworld open`, run the runner on the platform that Task 6's gate chose, as a child process with `--stop_after 10`, and, after each stop, `androidworld close` (without `--end-trial`), a cold boot, `androidworld open` (which reopens the trial's session) and a resume, until the suite is done; with `TEMP` and `TMP` set to `tools\androidworld\.cache\tmp`, `PATH` with Python and ffmpeg, and the eval tool's command; at the end `androidworld close --end-trial` and `androidworld egress-check`, and in `finally` the clock put back (`auto_time` on). A watch notice covers the setup's `adb root` and each cold boot. Exit code 21 (abort) and 22 (egress) stop the trial for the controller.
- `.gitignore`: `tools/androidworld/.runtime/`, `.venv/`, `.cache/`. `.gitattributes` marks `tools/androidworld/**` as `kestrel-neutral`, as `tools/eval/**` is, because no file there changes a run of Kestrel, so that a change of the adapter keeps the installed build's commit valid for the trials (`BuildCommitTask`); the harness fingerprint still records every change of these files.

**Decisions:**
- The runner writes its own `tasks.jsonl` beside AndroidWorld's checkpoint. Reason: the checkpoint is pickles, readable only with AndroidWorld's classes; the line per task is readable by anyone and by `summary.py`.
- The lifecycle is enforced in the checkpointer, AndroidWorld's own extension point, not in the adapter alone. Reason: upstream's `_run_task` decides what becomes an excluded record after the adapter has returned or raised; only the layer that writes and reads the records sees every path, the evaluator's exception included.

**Behaviours to test:**
1. (Y) With a fake env and a fake tool: the first `step` runs the tool once with the goal and `_max_steps`, and the later steps run nothing and return `done=False`.
2. (Y, I5) Two consecutive episodes on one agent instance, the first one failing (its tool raises after `started`): `reset` calls upstream's `reset`, the second episode runs its own tool call with its own goal, and none of the first episode's line, answer or "ended" flag reaches it.
3. (Y) `done` follows the `TaskLine`'s `done`; an answer is passed as an `answer` action exactly once, after the run, and none is passed for `answerFrom=none`.
4. (Y, C2) With AndroidWorld's real `suite_utils.run` over a fake env and fake tasks: a **timeout after an action** (`fault=timeout-after-start`) is saved as a counted failure, not an exclusion, and resume does not run it again; a **lost connection** after `started` likewise; an **evaluator exception** (the task's `is_successful` raises after the run) is saved as a counted failure with `evaluator-exception`; a **guard failure** (exit code 21) raises `RunAbort` through `_run_task`, saves no record for the attempt, writes `abort.json`, and a resume refuses without `--after_abort` and then records the attempt as a failure (`lost-after-start`); an `initialize_task` exception stays a retryable exclusion and is run again; a process that died after `started` leaves an attempt that loading records as a failure.
4a. (Y, R2-1) **Process death after the device accepted the goal and before the ledger was updated:** with a fake Kestrel that commits the attempt's acceptance durably and a runner process killed right after the bridge's call returned and before `started` was written, the resume's `recover` asks `attempt-state`, gets `accepted`, records `started` and a counted failure `lost-after-start`, and **never delivers the goal again** (the fake Kestrel counts one acceptance and no duplicate). The same death before the bridge's call gives `not-accepted` and one retry; a death with an unreadable session gives `unknown` and a counted failure.
5. (Y) The step `data` holds no `answer` and no text but the line's kinds and counts.
6. (Y) `run_kestrel.py` refuses another console port, gives AndroidWorld the adb path that it was given, builds the controller with `install_a11y_forwarding_app=False` (and a test ties that construction to `get_controller`'s source hash at the pin), and stops after ten new instances with `--stop_after 10`.
7. (Y, I8, R2-5) A resume refuses when any entry of the inventory changed (an adapter source, the eval tool's jars, the configuration, a model, a limit, an instance's digest, the lock or the installed packages), naming the entry; it goes on when nothing changed; a byte changed in a file under `.runtime`, `.venv`, `.cache`, in `__pycache__` or in a generated protobuf binding, or a file added there, leaves the fingerprint unchanged.
7a. (Y, R2-5) **A real reconstruction across a scheduled restart:** with AndroidWorld's real registry and seed 30, the runner persists the 116 instances, stops after ten, and a new process restores the suite from `instances.pkl.gz`; every restored instance's parameters equal the persisted ones, nonces included, and `create_suite` is not called. **Three final trials created independently** (three processes, each with its own `create_suite`) have equal instance digests with the declared nonces masked, every nonce has its declared format, and the nonces' actual values are kept in each trial's provenance; a parameter that differs and is not declared fails the test with its task and path.
8. (Y, I15) `forwarder.py` passes the locked APK, and a forwarder changed during a reconnect (a fake `refresh_env` that installs another APK) makes the next check raise `RunAbort`, and no result after the last matching check is accepted by `summary.py`.
9. (Y) `summary.py` on fixture folders: the rate is the mean of official scores over 116 instances; false completions count only claims of completion (an unavailable audit's claim counts, an impossible report never does); the three trials' mean, range, standard deviation and pass3; folders with different fingerprints are refused; `--final-set` refuses folders that the ledger did not predeclare and answers the criterion and the robustness figure; `--into` replaces only the marked block and refuses a doubled marker. `compare.py` sets two aggregates side by side without joining.
10. (S) `Assert-BenchmarkBlind` (decision 16) fails on a fixture source file that holds a task name, an app package of AndroidWorld or "AndroidWorld", and passes the allow-listed debug files; on this commit's tree it passes.
11. (S) `install`: a wrong SHA-256 of any archive refuses before anything is extracted; a second run changes nothing; pip runs with `--require-hashes`; `-Platform wsl` refuses a distribution that exists with another root file system, and records `.wslconfig` before and after.
12. (S) The app-data check refuses a changed file and an unknown file, and passes the recorded set; `-RecordAppData` is refused when the lock exists, and a missing lock without it is refused.
13. (S, R2-3) **From a fresh checkout without caches or locks:** in a fresh `git worktree` of the commit under test, made in the session's scratch folder and removed afterwards, with fake downloads, a fake device and fake eval commands, `androidworld.ps1` refuses each phase of decision 27 before its prerequisites (a probe before the capture and the minimal manifest, setup before the platform, a trial before the lock and the allowlist), runs the phases in order, routes a failing native install or import to the gate's WSL2 path, records the first download into a new lock, and on a second run verifies against it; no file is written outside the fresh worktree and its git-ignored folders.
14. (S, R2-8) The actual default command of a target trial, `androidworld.ps1 -Command run -Trial final-1 -Kind final -Configuration b` without any learning option, writes `routeLearning=auto` into the manifest, opens the session with it, and after the scheduled cold boot reopens it with the same override read back; a manifest that says `suggest` for a `final` trial is refused.

**Owns:** row 5 of the File structure.

**Gate:**
1. `scripts\androidworld.ps1 -Command install` twice (the second does nothing); `scripts\androidworld.ps1 -Command test`; `scripts\test-scripts.ps1`, which now runs `Assert-BenchmarkBlind` on the whole tree. Counts: Y +11, S +5 at least.
2. A dry check without a device: the venv imports `android_world.suite_utils`, `android_world.env.env_launcher` and `run_kestrel` without an error, and `run_kestrel.py --help` lists its flags. Commit:
```
feat(androidworld): the Kestrel agent for AndroidWorld, its lifecycle, fingerprint and runner, and its pinned Python toolchain (plan 9B, Task 5)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 6: The platform gate, AndroidWorld's setup and the smoke run

**Spec:** decisions 4, 6, 13 and 22.

**Steps:**
1. Under `emulator-kestrel-aw.lock`: `scripts\cold-boot.ps1 -Serial emulator-5570`; `scripts\install.ps1 -Serial emulator-5570` when this worktree's build is not installed; `scripts\eval.ps1 egress-setup --device emulator-5570` (PCAPdroid).
2. **The platform gate (I6):** `scripts\androidworld.ps1 -Command gate` natively. When it fails or does not finish in 10 minutes, `scripts\androidworld.ps1 -Command install -Platform wsl` and `gate -Platform wsl`. The ledger records the gate's results and the chosen path; when both fail, the plan stops and reports.
3. `scripts\androidworld.ps1 -Command setup -RecordAppData`: AndroidWorld's `--perform_emulator_setup` once, through the runner with no task and with an egress capture; then the SHA-256 and size of every file in AndroidWorld's cache and of the forwarder go into `tools\androidworld\app-data.lock.json`. Afterwards Kestrel's profile, the kept set and the services are checked again, because the setup ran `adb root` and installed apps.
4. **The egress allowlist (C1):** a capture of ten minutes with every AndroidWorld app opened once and Kestrel idle gives the destinations of the other UIDs; the controller reviews them, and `tools\androidworld\egress-allowlist.json` is committed with each destination and the app that used it.
5. `scripts\androidworld.ps1 -Command run -Trial smoke -Kind smoke -Configuration b -Tasks ContactsAddContact,SimpleCalendarNextEvent,SystemWifiTurnOff,SimpleSmsSend,AudioRecorderRecordAudio`, then the same five in configuration (a). The five are chosen to show the conflicts once each: a data tool against the screen, an answer under the frozen date, the network without Wi-Fi, an SMS with test mode off in the benchmark session, and the microphone.
6. Triage each task's line into one of: passed; Kestrel's failure (a finding); blocked by a rule (a finding, with the rule); the environment (a finding, such as the audio input); a fault of the adapter or the commands, which is fixed here, test-first, in Task 5's or Task 3's files, and the smoke run is run again only after the fix. The ledger records each line and its class.
7. The controller gets the projection of a trial's credits and time from the smoke run (credits and minutes per step, times the budgets of the 116 tasks, as an upper bound, and times the smoke run's mean steps, as an estimate).

**Gate:** ten lines in the two smoke folders, none retryable and no abort; `SimpleSmsSend`'s SMS was sent through the emulator's modem in the benchmark session, and `state` read the global test mode on before and after; the egress check passed; the guard passed before and after; `auto_time` is on again after the run; `app-data.lock.json` and `egress-allowlist.json` committed. Commit:
```
chore(androidworld): AndroidWorld's app data and the benchmark's egress allowlist, recorded on kestrel-aw (plan 9B, Task 6)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 7: Trial 1, the baseline

**Spec:** decisions 4 and 20.

**Steps:**
1. Check that the installed build is the smoke run's commit, so that the baseline measures the machinery as smoke-tested.
2. `scripts\androidworld.ps1 -Command run -Trial 1b -Kind baseline -Configuration b` (all 116 tasks, `n_task_combinations=1`, seed 30, the owner's default profile, the learning switch off, a cold boot every ten episodes), then `-Trial 1a -Kind baseline -Configuration a` on the same build. When the watchdog or a fault stops a run, find the cause first; then `-Resume <folder>`, which runs only the attempts that decision 24 calls retryable or that never began, and the ledger records the reason and the attempts run again.
3. No attempt is run again because Kestrel failed it.

**Gate:** two trial folders with 116 lines each, `summary.json` and `manifest.json`; the egress check passed; the guard passed around every task; the ledger records the folders and the numbers, and the controller reports them to the owner beside Coati's 86.5%, (b) as the comparable number and (a) as the product score. No commit (the results are git-ignored).

## Task 8: The strongest model's trial

**Spec:** decision 17.

**Steps:**
1. The controller reads the owner's Copilot catalog on kestrel-aw (`provider-standin` and the profile's model list, by IDs) and names the strongest model that it offers; the ledger records the ID and why (the catalog's own capability order, and the model's input of images). It also records whether Gemini 3.8 Flash is offered.
2. On trial 1's build: `scripts\androidworld.ps1 -Command run -Trial strongest -Kind baseline -Configuration b -Model <id>`, the same protocol as trial 1.
3. When the catalog offers Gemini 3.8 Flash: `-Trial coati-backbone -Kind baseline -Configuration b -Model <its id>` once, the same protocol. When it does not, the ledger and the next results record "Gemini 3.8 Flash: unavailable" with the date and the catalog's IDs (decision 17).

**Gate:** one or two more trial folders; `compare.py` reports them beside trial 1b by task (which tasks only the stronger model solved); the ledger records the credits. No commit.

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

## Task 9M: The merge of plan 9A, its integration gate and a fresh baseline (I10)

**Spec:** decision 19; plan 9A.

**Steps:**
1. When plan 9A is in `main`, the controller merges `main` into this branch (a merge commit, never a rebase) and records the merge in the ledger as **a change of its own**, with its parent commits.
2. **The integration gate:** every JVM suite of the plan (T, V, P, G, A, E) and the Y and S tests; `kestrelCheckDebugClassesRelease`; plan 9A's own gate checks that run without the owner (its dry suites and `meetings-alarms` on the clean twin); `scripts\androidworld.ps1 -Command run -Trial merge-smoke -Kind smoke -Configuration b` (Task 6's five tasks in (b)) on kestrel-aw. A failure is fixed before anything else, test-first, in the layer that the merge broke.
3. **A fresh baseline:** full trials on the merged build, `-Trial 9m-b -Kind baseline -Configuration b` and `-Trial 9m-a -Kind baseline -Configuration a`, with the same protocol and model as trial 1. `compare.py` sets them beside trials 1b and 1a, so the merge's effect is reported on its own.
4. **A fresh classification:** Task 9's method over 9m-b's failures, with the second reader. The controller maps these causes onto Tasks 10 to 16; Task 9's mapping is kept for the record but no longer decides.

**Gate:** the integration gate passed; two trial folders; `causes.jsonl` for 9m-b; the ledger records the merge's commit, the gate, the numbers and the new mapping. The merged build is the parent of Task 10. Commit: the merge commit itself (the controller's), and the gate's fixes, each with its trailer.

## How Tasks 10 to 16 measure each part

Each of the Coati parts is measured in three ways, before and after the part. **The "before" is the task's exact parent build** (the commit that the task starts from: 9M's merged build for Task 10, Task 10's last commit for Task 11, and so on), installed and measured before the part's first change, never an older trial:
1. **Outside the benchmark:** a fixture measurement on `:testapp`'s screens or a JVM fixture, which decides whether the part works (decision 16, item 2).
2. **On the failures that it targets:** the AndroidWorld instances that the latest classification (9M's, then each round's) put into the part's causes, three runs each in (b) with `scripts\androidworld.ps1 -Command run -Tasks <list> -Configuration b -Kind part -Trial part-<n>-before|after`. This shows its effect, but never decides alone, and no part is tuned against it.
3. **No regression for the owner:** `scripts\eval.ps1 suite` dry on the clean twin, and for a part on the live path, `scripts\eval.ps1 suite --live` and `suite --multi-turn --live` on kestrel-api37, judged by `compare` against `eval\baseline.json` (spec 5.3 and 16.5).

The ledger keeps each part's three numbers with both builds' commits, its credits per task, and its time per step.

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
- `Rejected`: `finish` fails with a result that names the reason and the missing values, which the next step reads; it is no invalid call, but a run takes at most 3 rejections, and its 4th claim ends the task as unverified. `Unavailable` (an error or a timeout of the audit) ends the task as unverified: it is **never reported as verified completion**, neither to the owner (Kestrel says "I think it's done, but I couldn't check it") nor in the run line; its claim stays `complete` and its audit outcome `unavailable` (decision 25). AndroidWorld's mapping stays as decision 25 defines it: a claim of completion, verified or not, gives `done=True`, so the evaluator's score counts (R2-9).
- The report and the run line gain `audit=accepted|rejected:<n>|unavailable|not-run` (`TaskReport.audit`), kept apart from the termination and the claim (decision 25); before this task every run reports `not-run`.

**Decisions:**
- The host check first, the model second. Reason: the host check is cheap and certain where it applies; the audit covers what it cannot see: whether the values match the task.
- Result screens of every app. Reason: a task that ends in another app than the one that it changed (Coati 3.5) cannot be checked from the last screen alone.
- Unverified, never reported as verified completion, when the audit cannot run. Reason: Kestrel already says "I think it's done, but I couldn't check it" for an unchecked end (spec 11.8); the audit keeps that honesty, while AndroidWorld's own mapping of a claim to `done` is kept unchanged so that the comparison stays the benchmark's.

**Behaviours to test:**
1. (G) With the scripted model, a `finish` whose evidence lacks a value that the task names is rejected with that value, and the run goes on; the next, correct `finish` is accepted.
2. (G) A 4th rejected claim ends as unverified with `audit=rejected:3` and the claim `complete`; an audit that times out ends as unverified with `audit=unavailable`; a `fail` reports `claim=impossible` and `audit=not-run`.
3. (G) The audit's request holds the result screen of the earlier app and the data results, and no screenshot where none is allowed.
4. (G) An answer that the evidence does not hold is rejected; one that it holds is accepted.

**Measurement:** the false-completion rate (claims of completion whose score is below 1, over all claims of completion, decision 25) on the targeted instances and on the next full trial, against the parent build's; `:tools:eval`'s suite with its completion verdicts (`VerdictRule`) dry and live: no task that passed before fails, and the false `finish` fixtures of the dry suite are caught.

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

## Task 13: Route learning after a passed audit, an owner setting off by default (I3)

**Spec:** 11.9 (route notes), 22.5.7 and 22.8 (the learning loop, plans 8E and 8H); Coati 3.6 and 4.5; decision 26.

**Kestrel today against Coati:** Kestrel's route notes come from `finish` (at most 3 per app, a path of fixed verbs and quoted labels), are kept only when every label belongs to an element that the run's own steps acted on, count only after a second verified task proposed the same path, and become a line of the app's instructions only when the owner accepts the suggestion. Coati's AppMemory admits page observations with visible interface support, the right app identity, stability and privacy, and updates the app's manual automatically, but only after the completion audit accepted the task, through a validated edit. Kestrel lacks the audit (Task 11 adds it) and the update without asking.

**Interfaces:**
- **The owner's setting** "Learn app routes after a passed check, without asking" (`RouteLearning.SUGGEST`, the default, or `AUTO`), on the Customizations screen's learning section, stored in the owner's settings. With `SUGGEST`, everything is as plans 8E and 8H built it: notes become suggestions that he approves.
- With `AUTO`, after a run whose audit accepted it (`Audit.Accepted`), each route note that passes today's rules is added to the app's **learned routes** at once, bound to the app's package and signing certificate's digest, with its version and the phone's language as data; a note proposed again is kept once and counted. A learned route is advisory: the prompt shows it as today's notes are shown, after the owner's instructions, and the current screen always wins. A run whose audit rejected it, could not run (`unavailable`) or did not run adds nothing. A learned route whose labels a later run cannot find on the app's screens gets a strike, and two strikes remove it. At most 20 per app, the oldest unused first. The owner sees and deletes learned routes on the Customizations screen.
- **The benchmark session** sets `routeLearning=auto` in its own settings, never in the owner's, whenever its trial's manifest declares it (decision 21: every target trial after this task, a `round` or `final` one, must); `androidworld open` and every reopen send it from the manifest and read it back, and a mismatch is refused (R2-8). Its learned routes live in the session's store and end with the trial's session (decision 7). The manifest and the results name the setting for every trial.

**Decisions:**
- Off by default on the owner's phone. Reason: the controller's decision; the owner keeps his approval unless he chooses otherwise, so no decision of his is pending.
- Notes, not page descriptions. Reason: Kestrel's notes already have rules that keep them grounded in acted-on labels and free of numbers and addresses; they are what Coati's admission checks produce.
- Learned routes are not instructions. Reason: the owner's instructions are his words; a learned route is Kestrel's, advisory, and removable by strikes.

**Behaviours to test:**
1. (customization's module) The setting is `SUGGEST` by default, and a fresh install and a stored 1.2.x setting both read as `SUGGEST`; with it, a valid note becomes a suggestion as before and no learned route is added.
2. With `AUTO`, after an accepted audit a valid note is stored at once; after a rejected audit, an unavailable audit and a run without an audit, nothing is stored.
3. (A) A benchmark session with `routeLearning=auto` learns in its own store while the owner's setting stays `SUGGEST` and his store gains nothing; the override is refused outside a benchmark session.
4. (A, device on kestrel-aw with the stand-in and the scripted model, I4) A route learned in a trial's session survives the scheduled cold boot after ten episodes (the session reopened by its ID offers it in the next run's prompt), and a new trial's session does not hold it.
5. Two strikes remove a learned route; the 21st evicts the oldest unused.
6. (A) The Customizations screen shows the setting and lists and deletes learned routes; a learned route for another signing digest is not shown in the prompt.

**Measurement:** Coati's learning sequence, on `:testapp`: a fixture with a route four menus deep that the model cannot know, run four times from an empty store with the setting on and off, three sessions each: steps and time per run (Coati: 18.5 steps without memory, 6 to 7 with it). Then a full trial in (b) with the trial's session learning, against the parent build's trial without it.

**Owns:** row 13; spec 11.9, 22.5.7 and 22.8's amendment.

**Gate:** 6 new tests at least. Commit:
```
feat(customization): learn app routes after a passed check, an owner setting off by default (plan 9B, Task 13)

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
- A tool `repeat`: the operation per item (the action, the label or role of the control within a row, and the operation's declared effect), the items (a text that a row must hold, or every row), an optional count, an optional stop text, and the scope (the list's element number). Kestrel runs it: it finds the control in the first matching unhandled row, acts, records the item only when Task 12's verdict is `SUCCESS` and the reconciliation below confirms the effect, scrolls when no unhandled match is visible, and stops at the count, the stop text, the list's end, or after 8 actions without a handled item. Every action passes the safety check as any action does; a delete in Standard mode is confirmed once for the loop, naming the count of items.
- **Operation-aware identity (I11, R2-6):** each loop declares its operation's **effect**, one of `remove` (the row leaves the list), `state` (a named state of the row changes, such as checked, starred, hidden), `edit` (a named text of the row changes) or `open-and-return` (nothing in the row changes). An item's identity is a key made of the row's own texts and content descriptions **that the operation does not change** (for `edit`, the edited field is left out; for `state`, the state's own indicator is left out), without the control's label and without positions (`RowKey.of(row, effect)`). When a row has no text left after that, its identity cannot be established.
- **Reconciliation after every action:** the list is read again and matched by keys, never by positions or indices, and the action's expected effect is checked against it: for `remove`, the occurrences of the acted key drop by exactly one and every other key keeps its count; for `state`, exactly one row with the acted key now shows the new state; for `edit`, exactly one row with the acted key's unchanged texts now shows the new text; for `open-and-return`, the list is back with the same keys. A handled occurrence is recorded by its key and, among equal keys, by its effect: a removed occurrence is gone, and a changed state or text marks which of the equal rows is done, so duplicates are told apart by what the operation did to them, not by their order.
- **Ambiguity:** when the identity cannot be established, or the reconciliation cannot attribute the observed change to exactly one occurrence, the loop **stops with `stop=ambiguous`**, naming the key and what it saw, and the model decides, **unless safe progress is proved independently**: for `remove`, the total of matching rows dropped by exactly one and no non-matching key changed; for `state`, the count of matching rows in the target state rose by exactly one and no other row's state changed. Only then does the loop count the action and go on. When two visible rows have the same key, the loop never chooses between them by position.
- After every action the list is read again, so a list that reorders or grows is matched by keys: a row that moved is not handled twice, and a row that appeared is handled when it matches and the count allows.
- **Bounds (I11):** at most 100 actions and at most 10 minutes of working time per call, whichever comes first, with `stop=bound`. **Every action counts against the task's budget:** each action is a step for `Limits` (decision 3's budget of replies counts the loop's actions as steps of its own), so a loop can never run past the task's step limit, and the loop stops when the round's limits would be reached.
- **Cancel and pause (I11):** between actions the loop checks the round's cancellation, the owner's "stop" and touch interruption (spec 11.10 and 14.1), and every pause that a goal takes (a lock, a call, Kestrel's own screen in front); it stops at once with `stop=cancelled` or holds as the goal holds, and never acts after a cancel.
- The loop's record (the action, the handled items by their keys, the stop reason, whether the list's end was reached, the actions used) is the step's result and evidence for the audit (Task 11), so a claim over "every matching item" is not accepted when the loop did not reach the list's end.

**Behaviours to test:**
1. (G) On a fixture list of 40 rows with 6 marked, "remove every marked row" handles 6 and stops at the list's end; with a count of 3, it stops at 3.
2. (G) A control that does nothing on two rows ends the loop after 8 actions without progress.
3. (G) The audit rejects "every marked row" when the loop stopped before the list's end.
4. (G) Each delete passes the safety check; Standard mode asks once with the count.
5. (G, I11) **Duplicate rows:** two marked rows with the same texts are both handled for "every row" and counted as two, each `remove` reconciled by the key's count dropping by one; with a count that allows one, one is handled and the loop stops at the count.
5a. (G, R2-6) **Deleting a duplicate when the indices collapse:** three equal rows in a list whose rows shift up after each removal; each removal is reconciled by count, no row is acted on twice, and none is skipped; when a removal also changes a non-matching row, safe progress is not proved and the loop stops with `stop=ambiguous`.
5b. (G, R2-6) **Reordering duplicates:** two equal rows that swap places after each `state` action; the done one is told apart by its new state, and the loop never acts on it again; when the state change is not visible in the tree, the loop stops ambiguous.
5c. (G, R2-6) **Operations that change the identifying text:** an `edit` that renames each matching row (such as appending " (done)") keeps its identity by the unchanged texts and is not handled again; a row whose only text is the one edited has no identity, and the loop stops ambiguous before acting on it.
6. (G, I11) **A reordered list:** when the list reorders after each action, no row is handled twice and none is missed.
7. (G, I11) **A growing list:** a marked row that appears during the loop is handled; a list that grows without end stops at the bound.
8. (G, I11) **Cancellation:** a "stop" between two actions ends the loop before the next action; a lock pauses it and the goal holds; each action of the loop counts one step, and a loop started with 5 steps left acts at most 5 times.

**Measurement:** a `:testapp` list fixture (the three loop tasks of Coati's Table 5 in general form: the first 10, given IDs, every marked row), steps, time and credits, scripted and live; the targeted instances.

**Gate:** G +11 at least. Commit:
```
feat(agent): repeat, a loop over list items that Kestrel runs and records (plan 9B, Task 15)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 16: Coati's deployment lessons, checked in Kestrel

**Spec:** 9 (the screen layer), 10 (providers); Coati 4.2 and 5.

**Steps:** each lesson is first tested on Kestrel as it is; only a lesson whose test fails gets a fix, test-first, in its layer:
1. **A launched app that has not rendered yet** looks blank: `open_app` and `open_url` wait until the new window holds elements or has drawn (a bounded wait), before the observation.
2. **A tap that a list ignores (I12, R2-2):** Kestrel retries a gesture tap as the node's click action **only when repeating the action is safe**: the target's action is idempotent by its class (a tab, a navigation item, a list row that opens a screen, a field that takes focus), checked by one rule (`RepeatSafety.of(target, category)`). Then the retry needs no proof that the gesture did not run, because running it twice does no harm. **No automatic fallback ever retries a non-idempotent action**, whatever the evidence: neither the silence of accessibility events nor a gesture's cancellation proves that no side effect happened (an app may act on the touch and report nothing, or act after the wait). A control that the safety check classes as sending, deleting, a commit (Task 14's `CommitLabels`), a payment or a call, a toggle, a checkbox, a stepper, and any target whose class the rule does not know are not retried; the step reports `NO_CHANGE` or `UNKNOWN` (Task 12) and the model decides with a fresh observation.
3. **Tap duration and gesture areas:** taps short enough for apps that drop long presses right after a launch; swipes kept out of the system's gesture areas.
4. **Kestrel's own overlay and the tree:** the tree is read while Kestrel's overlays pass touches, so Android does not mark the nodes under them invisible.
5. **Sliders at their extremes:** `set_slider` to 0 or 100 reaches the setting's own minimum or maximum, which Kestrel checks by the setting where it can read it.
6. **Requests:** the output limit leaves room for a reasoning model's thinking, and no prompt mixes pixel bounds with normalized ones.

**Behaviours to test:** for each lesson, a device test on the twin with `:testapp`'s fixtures (a slow-drawing activity, a list that ignores gestures, an overlay over a list, a slider with a stepped setting) or a JVM test (the request's limits), shown failing first when Kestrel has the problem, and passing when it has not (then recorded as "already right"). For lesson 2 also (I12, R2-2): a list row that opens a screen and ignores gestures is clicked once by its click action; **a delayed successful commit** (a Save button whose app saves and redraws only 2 s after the tap, longer than the step's wait, and emits **no accessibility event before that timeout**) is pressed exactly once, which the fixture's own count of saves proves; a cancelled gesture on a Save button is not retried; a toggle, a stepper and a target of an unknown class are never retried; `RepeatSafety` answers "safe" only for the idempotent classes.

**Measurement:** the targeted instances of the lessons' causes, and the suite dry and live.

**Gate:** one test per lesson at least. Commit (one per lesson that needed a fix):
```
fix(screen): <the lesson> (plan 9B, Task 16)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Task 17: Rounds of root-cause fixes

**Spec:** decisions 16 and 19.

**Each round:**
1. Full trials in (b) on the build of the last round, with the protocol of trial 1 and the default profile: one trial to guide the round's fixes, and three when the round is used as evidence of exhaustion (decision 19).
2. Task 9's classification of their failures, with the second reader.
3. The causes ranked by the tasks that they cost; each cause in Kestrel's classes (perception, action, planning, memory, verification, limits) gets a fix brief: the cause in general words, the layer, the owner's example, the fixture test that will fail first, and the suite's runs. The causes in the classes the safety rules, the model and AndroidWorld itself are recorded, not fixed (the safety rules change only by the owner's decision; a model's fault only by the model).
4. Each fix test-first, under decision 16, reviewed against it; then the suite dry and, for the live path, live, against the baseline.
5. The round's table in the ledger: the trials' rates, the causes fixed, the tasks that each fix was expected to recover and those that it did.

**Next:** when the round's trials suggest that the target is within reach (their mean above 86.5%, or the controller's judgement from the classification), the controller predeclares a final set (Task 18). Improvement is declared exhausted only by decision 19's rule of replicated evidence; then the loop stops and reports to the controller, who asks the owner.

**Gate per round:** the trial folders, `causes.jsonl`, the fixes' commits, the round's table.

## Task 18: The predeclared final set (I9)

**Spec:** decisions 4, 19 and 20.

**Steps:**
1. Freeze the build: the round's last commit, installed on kestrel-aw.
2. **Predeclare** the final set in the ledger, before its first task: the build's commit and APK hash, configuration (b), the model, the harness fingerprint, `routeLearning=auto` (R2-8), and the three trial names. No trial may be added to or removed from the set afterwards. Each of the three is started with the plain default command, `androidworld.ps1 -Command run -Trial <name> -Kind final -Configuration b`, whose manifest carries the declared override through every open and reopen.
3. Three full trials in (b), one after the other, each with a cold boot first and the protocol of decision 4; then three trials in (a) on the same build, reported beside them.
4. `summary.py --final-set <ledger id>` on the three (b) trials. When their mean is above 86.5%, the target is reached; the results report each trial, the range and standard deviation, pass3, the robustness figure (whether all three exceeded 86.5%), every earlier trial of the plan, and (a)'s three trials beside. When the mean is not above 86.5%, the set is reported as missed, its failures go to Task 17 as a new round, and a new final set is predeclared later on a new build: trials of different builds never count together.

**Gate:** a predeclared final set whose mean in (b) is above 86.5%, with (a) beside it, or the controller's report that improvement was declared exhausted under decision 19.

## Task 19: The results and the documents

**Spec:** 19.1 (results), Appendix B (sources); `docs/evaluation.md`, `docs/testing.md`.

**Steps:**
1. `scripts\androidworld.ps1 -Command results -Trials <the final set's three (b) folders and its three (a) folders> -Into docs\evaluation.md,docs\superpowers\specs\2026-11-12-kestrel-design.md`, which writes the marked blocks: a table in the form of Coati's Table 3 (trials, success rate with each trial's rate, pass3, false completions over claims of completion, time per episode, credits and tokens per episode) with the final set in (b) as the claim, (a) beside it as the product score, trial 1 in both, 9M's baseline, every round's trials, the strongest model's trial and the trial on Coati's backbone or "Gemini 3.8 Flash: unavailable", beside Coati's published row; the robustness figure (all three above 86.5% or not); the rates by difficulty; the terminations, claims and audit outcomes; the blocks by rule; the retryable exclusions and the failures after `started` by kind; the egress gate's results; the environment findings; each Coati part's three measurements with both builds (Tasks 10 to 16); the rounds' table; the manifest's versions and limits; and where the protocol could not match Coati's (decision 21). The notes say how Kestrel's steps differ from Coati's (decision 3), what configuration (b) leaves out, that test mode was off only in benchmark sessions on a verified kestrel-aw, and that screenshots went only where Kestrel's rules allow them.
2. The design spec: section 2 (the comparison with Coati, updated), 6 (kestrel-aw), 13.1 (the network time and the debug-only benchmark clock), 16.5 (AndroidWorld as an evaluation beside `:tools:eval`'s suite), 19.1 (the block), Appendix B (AndroidWorld's paper and repository at the pinned commit, android_env 1.2.3, Coati's paper), and the amendments of Tasks 10 to 17 checked against the code as built.
3. `docs/testing.md` gains the section "AndroidWorld": the owner's step, the commands of `androidworld.ps1`, the protocol, the two configurations, the attempt's lifecycle and the abort, the persistent session, the platform path, the egress gate, the conflicts' decisions in short, how to resume, the classification, decision 16's check, and what may never run on kestrel-aw. `README.md`'s scripts paragraph names `androidworld.ps1`.
4. `scripts\test-scripts.ps1`. Commit:
```
docs: Kestrel on AndroidWorld against Coati, three trials in full-auto with screenshots (plan 9B, Task 19)

Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>
```

## Counts at the end

Tasks 1 to 9 add at least: S +15, T +1, E +12, A +15, G +4, V +3, P +1, Y +12 over the base that Task 1 measures. Task 9M adds the fixes of its integration gate. Tasks 10 to 16 add at least G +29, A +5 and one device test per lesson of Task 16 (lesson 2 with five); Task 17's rounds add one failing-first test per fix. The ledger records the measured counts of each task.

## AI Credits and time

The owner set no cap: "capability is the goal, and the cost is no obstacle"; the limits model it as "no limit" (decision 23). A trial runs 116 tasks with budgets of 10 to 120 Kestrel steps; Task 6's smoke run gives the projection that the controller reports before trial 1. Each trial takes several hours on kestrel-aw (AndroidWorld's own setup and teardown take half a minute to two minutes per task, and a cold boot every ten episodes adds a few minutes). The plan runs at least: the smoke runs in both configurations, trial 1 in (b) and (a), the strongest model's trial (and the Coati-backbone trial when offered), 9M's merge-smoke and its two baseline trials, the targeted runs of Tasks 10 to 16 (three runs of each targeted instance, before and after), one or three full trials per round of Task 17, and each predeclared final set of Task 18 with its three (b) and three (a) trials; the parts add calls per step (a parse on poor screens, an audit per claim, a model verdict where the host cannot tell, a commit check per commit). Every trial's credits and time go into the ledger and the results.

## Open risks

1. **The target is demanding.** Coati's mean was 86.5% with a 3.5-point spread; Kestrel must beat it in the screen-only configuration, where its data tools do not help. The plan can end with improvement declared exhausted under decision 19, with the remaining failures in the safety rules or the model.
2. **The timed trust manager on Android 13.** PKIX validation with `AndroidCAStore` anchors and OkHttp's chain cleaner with a custom trust manager are standard Java, but Task 4 is the first time Kestrel runs them on a device. If they cannot validate GitHub's chain, Task 4 stops and reports; skipping the check is not an option.
3. **android_env on Windows, and the WSL2 bridge.** The native gate may fail; the WSL2 path depends on mirrored networking reaching both ways (the emulator's gRPC, adb's server, and the forwarder's callback through `10.0.2.2`), and on android_env not starting its own adb server. Its gate proves the real round trip; when it fails too, the plan stops.
4. **The models are not Coati's.** Coati used Gemini 3.8 Flash; the owner's Copilot may not offer it, and then the results say "unavailable" and claim no like-for-like number.
5. **Not everything can match Coati's protocol.** Coati's AndroidWorld commit and app versions are unknown, and Kestrel's lifecycle is stricter; the manifest says where the protocols differ, and the results never claim equivalence there.
6. **Overfitting.** A loop of trials on one benchmark invites fixes that only it rewards. Decision 16's check, its fixtures outside the benchmark, the owner's suite and the reviews are the guard; a fix that recovers AndroidWorld's tasks but has no failing fixture of its own does not ship.
7. **Test mode off in benchmark sessions.** The host-side device check, the attestation and the egress gate guard it; a SIM other than the emulator's, a Google account, a stale attestation or an unexpected destination stops the trial. The emulator's simulated SIM is accepted because it reaches no carrier; if the pinned `service call` code or the emulator's ICCID cannot be proven on the real API 33 AVD in Task 2's gate, the check fails closed and the SMS tasks are blocked until the check is fixed.
8. **PCAPdroid's VPN on kestrel-aw.** The capture routes the device's traffic through a VPN, which could disturb the forwarder's callback or the Wi-Fi tasks; the smoke run shows whether it does.
9. **The parts' cost and privacy.** The vision parse, the audit, the model verdicts and the commit check send more requests, and the parse and the audit send screenshots where they are allowed; on the owner's phone that is only where he allowed screenshots for the app. Their credits per task are measured and reported; none of them stores a screenshot.
10. **Plan 9A.** Tasks 10 to 17 build on plan 9A's working memory and progress; Task 9M waits for 9A in `main`.
11. **The forwarder turns Kestrel's service off.** AndroidWorld resets the accessibility setting at every start and refresh; Task 3 sets both before each task, but a refresh during a task ends Kestrel's run, which counts as a failure after `started`. The lines say how often that happened.
12. **Wi-Fi off.** Four tasks turn Wi-Fi off; the emulator's mobile data should keep Kestrel's connection, which the smoke run checks.
13. **The audio tasks.** With `hw.audioInput=no` the audio recorder may not be able to record; the two tasks would then be environment findings.
14. **Unpinned downloads.** A file that Google changes after Task 6 stops every later run until the controller decides; a forwarder that `refresh_env` replaces aborts the run.
15. **What one step is.** Kestrel's steps are model replies, data tools, `say`, `update_checklist` and `look_closer` included, and a loop's actions count one each, which is at least as strict as Coati's count. The results state it beside the comparison.
16. **Answers.** An information-retrieval task passes only when Kestrel's last `say` (or its summary) has exactly the format that the goal asks for; Task 11's audit checks the answer against the evidence, not its format.
17. **The safety rules that hold in every mode.** Permission dialogs, screens that name a payment, and categories that the goal's words do not name are handed over or confirmed; with nobody there, they end the task. They are findings by design.
18. **The owner's credential on a second AVD.** kestrel-aw holds his Copilot sign-in; the guards check it around every task, and the AVD holds nothing else of his.
19. **Time and credits.** The loop may need many full trials, each of several hours and an unknown number of AI Credits; the controller reports each round's numbers to the owner.

## Changes after review 1

The plan review of `9e585199` found 2 Critical and 13 Important problems; the controller decided each one, and this revision builds them in.

- **C1, test mode:** decision 6 rewritten: test mode is off only inside benchmark sessions on a kestrel-aw verified by name, SIM and accounts before every command; the egress setup and its failing gate; Task 2's tests 3 to 5, Task 3's guard and egress tests, Task 6's egress allowlist and SMS smoke. The SMS ceiling and the smoke gate's SMS block are gone.
- **C2, the attempt's lifecycle:** decision 24 (the `started` boundary, `LifecycleCheckpointer`, `RunAbort`); decisions 3 and 4, Task 3's phases, Task 5's lifecycle tests (a timeout after an action, a lost connection, an evaluator exception, a guard failure).
- **I3, route learning:** decision 26 and Task 13: an owner setting off by default, turned on only in the benchmark session; no owner decision pending.
- **I4, one persistent session:** decision 7, Task 2's `reopen`, Task 3's `open` and `close --end-trial`, Task 13's test across the scheduled reboot and across trials.
- **I5, reset:** decision 3 and Task 5's test of two episodes on one agent.
- **I6, the platform:** decision 22 (the bounded native gate, the pinned WSL2 configuration, each path), Task 5's toolchain and `install -Platform wsl`, Task 6's gate.
- **I7, comparability:** decision 20 (configurations (a) and (b), "Use data tools" as an owner setting), decision 21's manifest and its statement of what cannot match Coati, decision 17's "unavailable"; the target is claimed on (b) only.
- **I8, the harness fingerprint:** decision 21, Task 5's `fingerprint.py`, `summary.py` (aggregation) apart from `compare.py` (comparison).
- **I9, the success criterion:** decision 19 and Task 18: a predeclared final set whose mean is above 86.5%, with every trial reported, "all three above" as a robustness figure, and exhaustion only on replicated evidence.
- **I10, the merge of plan 9A:** Task 9M (integration gate, fresh baseline, fresh classification) and the measurement of each part against its exact parent build.
- **I11, the delegated loop:** Task 15's item identity and ambiguity, bounds, cancel and pause checks, the budget, and the tests of duplicate rows, a reordered list, a growing list and cancellation.
- **I12, the gesture-to-click retry:** Task 16's lesson 2 and the test of a delayed successful commit.
- **I13, "no limit":** decision 23 and Task 2's `CreditLimit`, the page's "No limit" and the manifest's limits.
- **I14, termination, claim and audit:** decision 25, Task 2's `claim=`, Task 11's `audit=`, Task 3's mapping tests and Task 5's false-completion count.
- **I15, the forwarder:** decision 13's checks around every task and reconnect, decision 15's controller without the wrapper's own install, and Task 5's test of a forwarder changed during a reconnect.

## Changes after review 2

Review 2 of `3cbf9d7b` found 2 Critical, 6 Important and 1 Minor; this revision fixes each one.

- **R2-1 (C2), durable dispatch:** decision 24 (a `delivering` attempt counts as possibly started unless Kestrel's own durable record establishes non-delivery; the dispatch and acknowledgment owned by Python, the bridge and Kestrel; recovery through `attempt-state`); Task 2's `BenchmarkAttempts` and test 6c; Task 3's bridge and `attempt-state` with tests 1 and 1a; Task 5's `kestrel_tool.py`, `recover` and test 4a (process death after the device accepted and before the ledger was updated: never delivered again).
- **R2-2 (I12), no retry of a non-idempotent action:** Task 16's lesson 2 (`RepeatSafety`: only idempotent classes are retried; no evidence of silence or cancellation is enough for anything else) and its delayed-success fixture without any accessibility event before the timeout, pressed exactly once.
- **R2-3, the bootstrap:** decision 27's phases B1 to B8 with their prerequisites (the capture before the live probes, a minimal manifest for the probes, the first download recorded and later verified, a failed native install or import routed to the platform gate); Task 3's gate steps; Task 5's test 13 from a fresh checkout without caches or locks.
- **R2-4 (C1), the SIM checked on the host:** decision 6 (`BenchmarkDeviceCheck` through adb as shell, fail-closed; the debug-only attestation bound to the boot id, the uptime, the session and the operation; Kestrel never gets privileges); Task 2's `BenchmarkAttestation`, tests 4 and 15, and its gate on the real API 33 AVD before the owner's sign-in.
- **R2-5 (I8), the inventory and the instances:** decision 21 (an explicit inventory with its exclusions; the concrete instances persisted before execution and restored on resume; nonces declared, masked across trials, kept in provenance); Task 5's `instances.py` and tests 7 and 7a (a real reconstruction across a scheduled restart, three independently created final trials).
- **R2-6 (I11), operation-aware identity:** Task 15's declared effects, keys without the changed texts, reconciliation by count and effect, and the stop as ambiguous unless safe progress is proved; tests 5a to 5c.
- **R2-7 (I7), the prompt follows the settings:** decision 20 (`Capabilities` renders the capability-dependent sentences and the browser guidance); Task 2's tests 6a (golden files for both settings) and 6b (screen-only fixtures).
- **R2-8 (I3), the manifest decides route learning:** decision 21 (the manifest is authoritative; target trials after Task 13 declare `routeLearning=auto`, carried through open and reopen, a mismatch refused); Task 3's `open` and test 3; Task 5's `-Kind` and test 14 (the default command across a reboot); Task 13 and Task 18.
- **R2-9, Task 11's wording:** an unavailable audit is never reported as verified completion, and AndroidWorld's mapping stays.
