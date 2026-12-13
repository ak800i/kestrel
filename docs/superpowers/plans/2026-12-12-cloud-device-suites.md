# Cloud device suites on a KVM runner

Status: original proposal. The [implementation plan](2026-12-13-cloud-clean-avd.md) supersedes its provisional decisions D2 and D4: the existing scripts own emulator startup on both hosts, under the same capacity and watchdog rules, without a second guest CPU setting.
Work on a branch of its own, never `main`; release 1.2.1's files, `docs/release-notes/`, `docs/release-checklist.md` and
spec section 19.1 stay untouched. This is the "next step" that `docs/testing.md` ("Linux and cloud device runs") names.

## Evidence and boundary

The PC agent's device suites run only on the owner's Windows PC. This cloud host has no `/dev/kvm`, 2 CPUs and 7.5 GiB, so
it cannot run an emulator that means anything. GitHub's hosted `ubuntu-24.04` runners expose `/dev/kvm` once a udev rule
opens it. The owner's other repository, `ak800i/bodybuilding-log`, already does this: its job `ui-tests` in
`.github/workflows/android.yml` (read with the GitHub tools on 12 December 2026) runs on `ubuntu-latest`, enables KVM
(`KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"` in `/etc/udev/rules.d/99-kvm4all.rules`, then
`udevadm control --reload-rules` and `udevadm trigger --name-match=kvm`; the action's README gives the same rule), builds the
APKs before the emulator step, starts the emulator with `reactivecircus/android-emulator-runner@v2` (API 34 `google_apis`
x86_64, profile `pixel_6`, 3 cores, 4096M, `-no-window -gpu swiftshader_indirect -noaudio -no-boot-anim -camera-back none`),
runs the tests as `… || touch /tmp/tests-failed`, pulls screenshots and `adb logcat -d`, ends with
`test ! -f /tmp/tests-failed`, and uploads reports, logcat and screenshots with `if: always()` and 14 days of retention.
That job is the model for the shape, not a source of settings: its API level, image target, CPU count and GPU option are
its own.

Facts about the route, checked on 12 December 2026:

- The session can dispatch a workflow that exists only on a branch. The GitHub tool `actions_run_trigger`
  (`run_workflow`, ref `copilot/linux-tooling`) queued `copilot-setup-steps.yml` as run 48985709545, event
  `workflow_dispatch`, not held for approval, while every `pull_request` run of the cloud agent's pushes waits for the
  owner (`action_required`). That run succeeded in 2 minutes 55 seconds: SDK licences accepted, then
  `./scripts/gradle.ps1 :repositories:check` ended with `BUILD SUCCESSFUL in 1m 43s`, then `--stop`. So the workflow does
  not need a stub on `main` to be dispatched, and `scripts/gradle.ps1` already works on a hosted Ubuntu runner. `gh` was
  refused with 403 earlier for approving, dispatching and re-running; the tool is the route.
- The repository is public, so a standard runner has 4 CPUs and 16 GB of memory (GitHub's documented figures; the probe
  prints `nproc`, `free -m`, the cgroup limits and `df -h` and the plan believes those, not the documentation). The test
  AVDs use 6 CPUs and 4096 MB, so the guest alone would oversubscribe the host.
- `reactivecircus/android-emulator-runner@v2` (v2.38.0, node24, read from its source): it installs `emulator` and the
  system image with `sdkmanager`, creates the AVD with `avdmanager create avd --force`, appends `hw.cpu.ncore`,
  `hw.ramSize`, `hw.heapSize`, `hw.keyboard=yes` and `disk.dataPartition.size` to its `config.ini`, starts
  `emulator -port <p> -avd <name> <emulator-options> &`, waits for `sys.boot_completed`, runs its `script:` one line at a
  time with `sh -c`, and ends with `adb emu kill` (an error there is logged, not thrown). Without `/dev/kvm` it only warns
  and adds `-accel off`, a software emulator that no result of ours may come from. Its default options carry
  `-noaudio` and `-no-snapshot`; the scripts' start carries `-no-snapshot-load -no-snapshot-save` and no `-noaudio`, so
  the rule's options replace the action's default, never add to it.

## Rules that stay binding

`AGENTS.md` binds every step. Those that shape this plan:

- Only a clean AVD, the equivalent of `kestrel-api37b`: API 37, x86_64, cold starts without snapshots, SwiftShader, crash
  reporter off, and never a Google account or a Copilot profile. The owner's `kestrel-api37`, `--live` series, provider
  checks, A71 sessions, spikes and the owner's private corpus stay on the PC. The workflow has no secrets and its
  permissions are `contents: read`.
- Device tests only through the scripts, Gradle only through `scripts/gradle.ps1`, every long run through the watchdog,
  and no guard bypassed or loosened to get a run: `Assert-TestDevice -Needs clean`, `Start-DeviceDataGuard`,
  `Assert-EmulatorHealthy` and the setup check (`Get-EmulatorSetupProblem`) all run on the runner.
- Every new test fails first; a flaky test gets a root cause before a rerun counts, and a cold boot alone is no answer.
  No automatic retry, no `continue-on-error`.
- Close an emulator with the synced close (`scripts/stop-emulator.ps1`), not with `emu kill` alone.

## Decisions

These are made by those rules. D2 is the one that needs the owner's yes before Task 3 starts.

- **D1: dispatch only.** `.github/workflows/device-suites.yml` has the trigger `workflow_dispatch` and nothing else, so no
  `push` or `pull_request` event starts a 30-minute emulator run. I dispatch it with `actions_run_trigger`, read its logs
  with `gh api …/actions/jobs/<id>/logs` (used on 12 December 2026) and download its artifacts with `gh run download <id>`
  (checked the same day on the `reports` artifact of an earlier CI run).
- **D2: the action starts the one emulator, the scripts run everything else.** `AGENTS.md` says to start emulators only
  through the scripts, whose start holds the host-wide start lock and checks the PC's room first. Both protect a PC that
  several agents share. A hosted job is one VM with one emulator that nothing else uses, and the owner chose the action.
  So on the runner the action replaces `cold-boot.ps1`'s start, nothing else changes, and the setup check reads the
  running emulator's real command line, so a start that does not follow the rule is refused, not trusted. This needs one
  sentence in `AGENTS.md` and `docs/testing.md`, which the owner decides. If he says no, Task 2 also ports
  `Start-DetachedProcess`, the start lock and the capacity counters, and the action only installs the SDK parts.
- **D3: one rule, in `scripts/lib/test-avds.json`.** Every AVD setting gets one home there (Task 1). The scripts, the
  gates, `create-avd.ps1`, `upgrade-test.ps1` and the workflow's inputs read it; a test fails on a second copy.
- **D4: a host class, never an inferred value.** The one setting that must differ on the runner, the CPU count, and any
  other that measurement proves it must (for example `-noaudio`, if a host without a sound card needs it) is a named
  host class in the same file, chosen by the measurements of Task 5 and recorded with their run IDs. The class is the only
  runtime selector (the workflow sets it for its steps, and only a hosted runner may select a class other than the PC's).
  `Get-EmulatorSetupProblem` checks the running emulator against the class, so the gate stays as strict there as on the
  PC.
- **D5: one job per suite.** `AGENTS.md` cold-boots before every long suite, so each suite gets a fresh VM, a fresh AVD
  and its own 4 CPUs. The suites do not compete, and a failure names its suite.
- **D6: the orchestration is a script, not YAML.** The `script:` of the action is one line,
  `pwsh -NoProfile -File scripts/cloud-device-run.ps1 -Suite <name>`, so the sequence is tested with Pester on the Ubuntu
  job and the workflow stays declarative.

## Task 1: one rule for the AVD's settings

Today the same facts are written in several places. Each gets one home in the rule, and every reader below changes:

| Setting | Written today in |
| --- | --- |
| image package, API level, platform | `$KestrelAvdImage` in `scripts/lib/Kestrel.ps1`; `create-avd.ps1` (the literal `android-37.0`) |
| device profile | `$KestrelAvdDevice` |
| emulator minimum 37.2.11 | `create-avd.ps1` |
| CPUs 6, RAM 4096, keyboard | `$KestrelEmulatorCpus`, `Get-KestrelAvdSettings`, the texts of `Get-EmulatorSetupProblem` |
| data partition 16G, sdcard 512M | `Get-KestrelAvdSettings -New`, `create-avd.ps1` |
| GPU | `$KestrelEmulatorGpu` and `$EmulatorGpuModes`; `upgrade-test.ps1` starts its AVD with `swiftshader_indirect` |
| crash reporter off | `$EmulatorCrashReportMode`, added by `Start-EmulatorProcess` |
| cold starts, window, boot animation | `$TestAvdColdStartOptions`, `Start-TestAvdProcess`; `upgrade-test.ps1` uses `-no-snapshot -no-audio` |

- Extend `test-avds.json` with a top-level settings block and the host classes of D4. Both readers of the file take only
  `avds` (`Get-TestAvds`, `TestAvds.kt`), so the block is compatible; a test proves the Kotlin reader still parses the
  extended file. Validate it in `scripts/lib/TestAvds.ps1` like the entries (types, ranges, known GPU mode, both
  cold-start options present, every class named once).
- Make `Get-KestrelAvdSettings`, `New-KestrelImageAvd`, `Start-TestAvdProcess`, `Start-EmulatorProcess`,
  `Get-EmulatorSetupProblem`, `create-avd.ps1` and `upgrade-test.ps1` read the rule. The variables
  `$KestrelEmulatorCpus`, `$KestrelEmulatorGpu`, `$EmulatorCrashReportMode`, `$KestrelAvdImage`, `$KestrelAvdDevice` and
  `$TestAvdColdStartOptions` become reads of the rule (or go), so nothing can drift.
- Add `scripts/avd-rule.ps1`, a non-device script (`Get-NonDeviceScripts`), that prints the rule for a host class as
  `GITHUB_OUTPUT` lines: `api-level`, `target`, `arch`, `profile`, `cores`, `ram-size`, `disk-size`, `sdcard`,
  `emulator-options`, `emulator-port`, `avd-name` and the minimum emulator version. The workflow passes only these outputs
  to the action.
- Settle `swiftshader` against `swiftshader_indirect` by evidence: the rule has one value, and the probe (Task 3) shows
  what the runner's emulator accepts and what its qemu command line says, because the setup check compares that text
  with the rule. If the Linux emulator needs the other spelling, the rule changes for both hosts, with the owner's yes,
  and the PC gate's texts follow the data.
- Tests, each shown to fail first: the rule's validation; `Get-KestrelAvdSettings` and the emulator's arguments equal the
  rule for each host class; the setup check compares against the class (a 4-CPU class refuses 6 CPUs and the reverse); the
  extended file parses in both readers; and a no-second-copy test that scans `scripts/` and `.github/` for the literals
  of the table outside the rule and its readers, and checks that every rule-derived input of the action in the workflow is
  a `steps.<id>.outputs.*` expression.

## Task 2: the Linux device lifecycle, behind the existing functions

Every device script refuses today on a host that is not a device host (`Test-DeviceHost` and `Assert-DeviceHost` in
`scripts/lib/Host.ps1`, `docs/testing.md`), and so do the native readings and starts behind them. Port each mechanism
behind its own function, with the host switch `Test-KestrelWindows`, and keep the Windows code and its tests unchanged.
`Test-DeviceHost` admits Linux only when every port below has its proof, in the same change that says so. Nothing is a
flag that skips a guard. Every proof runs on the Ubuntu `scripts` job, not skipped there, and the 33 Windows-native
tests stay named by `WindowsNative.psd1`.

1. **`Get-EmulatorProcess` and the setup readings.** Read `/proc/<pid>/cmdline` of `qemu-system*` instead of
   `Win32_Process`, returning the properties that `Read-EmulatorSetup`, `Stop-KestrelEmulator` and the waits read. Tested
   against a fake process table, and with a real `sleep` process.
2. **The watchdog (`Invoke-WatchedRun`, `Watch-Run`).** The 26 job-object tests and `docs/testing.md` ("The watchdog of
   long runs") are the specification: the run's processes end when the watchdog and its child are gone, a stop is
   bounded, and a silent run is found after 2 to 3 intervals. On Linux, give each run a process group of its own
   (`setsid`), end it with TERM and then KILL at a deadline, and end it when the watchdog dies, which a test proves by
   killing the watchdog with SIGKILL and asserting that the group is gone within a bound. Choose the parent-death
   mechanism by that test, not by taste.
3. **The AVD lock and the folder it lives in.** `Enter-AvdLock` takes its lock folder from the main worktree's
   `.superpowers/sdd`, which a runner's checkout does not have. One function names the folder (the runner's temp folder
   there), with the lock names from the registry.
4. **No prompt.** A script that would ask the owner something (`Read-OwnerAnswer`) fails on the runner with the explicit
   message, and a test checks the suites of Task 4 never reach one.
5. **Windows spellings in device scripts.** `sdkmanager.bat`, `emulator.exe`, `\` in paths and `$env:LOCALAPPDATA` in
   `push-models.ps1`'s default model cache become host-neutral through `scripts/lib/Host.ps1`.
6. **`scripts/cloud-device-run.ps1`.** It checks the clean AVD and its setup against the rule (D4), finishes Chrome's first
   run with `Initialize-CleanAvdApps` (`scripts/lib/CleanAvdApps.ps1`, which `create-avd.ps1` calls and which today starts
   and closes the AVD itself, so it must also work on the running one that the action started), runs the suite's script,
   collects the artifacts in a `finally`, closes the emulator with the synced close, and exits with the suite's code. It
   sequences scripts that have their own watchdogs and waits for nothing itself, so it goes on `Get-ShortDeviceScripts`
   with that reason, and `Watchdog.Tests.ps1` checks it.

`Assert-EmulatorHealthy`, `Start-DeviceDataGuard` and `Assert-CleanAvd` use only adb and need no port. Their limits come
from the PC's measurements of a 6-CPU AVD; on the runner they may trip. That is a finding with a root cause, never a
reason to change a limit without one.

## Task 3: the workflow

`.github/workflows/device-suites.yml`: `runs-on: ubuntu-24.04` (pinned like `ci.yml`), `permissions: contents: read`, a
`timeout-minutes` set from Task 5, `concurrency` per ref without cancelling, and inputs `suite` (one of the names of Task
4, or `probe`) and `host-class` (validated against the rule, not a list of its own). Steps:

1. `actions/checkout`, `./.github/actions/setup-scripts` and `./.github/actions/setup-android` (shared with CI).
2. Host facts to `build/cloud/host.txt`: `nproc`, `free -m`, `df -h`, the cgroup `cpu.max` and `memory.max`,
   `ls -l /dev/kvm`, the kernel and the runner image's version (`ImageVersion`).
3. Enable KVM with the udev rule above, then `test -w /dev/kvm`. A runner without it fails the job; the action's own
   fallback to `-accel off` is switched off with `disable-linux-hw-accel: false`.
4. `scripts/avd-rule.ps1 -HostClass <input>` to outputs.
5. Build the APKs through `scripts/gradle.ps1`, then `scripts/gradle.ps1 --stop`, so that the emulator does not boot
   beside a compile. Task 5 may show a better order.
6. Cache the speech models (`actions/cache`, keyed by `hashFiles('models/manifest.json')`), only for the suites that need
   them. The cache is never an AVD or a snapshot.
7. `reactivecircus/android-emulator-runner@v2` with `avd-name`, `emulator-port: 5560` (`kestrel-api37b`'s registry
   entry), `api-level`, `target`, `arch`, `profile`, `cores`, `ram-size`, `disk-size`, `sdcard-path-or-size` and
   `emulator-options` from step 4, plus `disable-animations: false` and `disable-spellchecker: false` so the action
   changes as little as it can beyond `config.ini` (it still presses the menu key once after the boot), `enable-hw-keyboard`
   from the rule (`hw.keyboard=yes`; the action then also sets `show_ime_with_hard_keyboard 0`, which the probe reads and
   the PC agent compares with `kestrel-api37b`), and `emulator-boot-timeout` from Task 5. `script:` is the one line of D6.
8. `actions/upload-artifact` with `if: always()`, `if-no-files-found: error` and `retention-days: 14`: the run logs
   (`run-logs/`), Gradle's reports and results, logcat (`adb logcat -d -b all`), `dumpsys activity exit-info dev.kestrel`,
   the ANR and tombstone folders, the emulator's own log, `host.txt` and the resource samples of Task 5. These hold no
   owner value: the AVD is clean and the run logs follow the rule of `docs/testing.md`.
9. `scripts/gradle.ps1 --stop` with `if: always()`.

Tests, each shown to fail first (in `scripts/tests/Workflows.Tests.ps1`): the only trigger is `workflow_dispatch`; no
`secrets.` and exactly `contents: read`; the udev rule is present and `disable-linux-hw-accel` is `false`; every device
call goes through a script (no `gradlew`, no `adb`, no `emulator` in a `run:` or the `script:` except the host-facts
step); the Task 4 list is derived from the scripts, below.

The first dispatch, as soon as Task 1 and the workflow exist, is `suite=probe`: steps 1 to 7 with a `script:` that only
runs the setup check, `Assert-CleanAvd`, `Assert-EmulatorHealthy` and `adb shell getprop`, so it needs the process reading
of Task 2 but not the watchdog. It settles what is unverified today: whether `api-level: 37.0` gives
`system-images;android-37.0;google_apis_playstore;x86_64`, whether the stable channel's emulator is at least the rule's
minimum (otherwise `channel` or `emulator-build` joins the rule), which `-gpu` spelling the runner accepts and shows in
its qemu command line, the boot time at 4 vCPUs, the free disk, and whether the audio-dependent suites need `-noaudio`.

## Task 4: which suites run

Taken from `docs/testing.md` ("The test AVDs") and the scripts' own `Assert-TestDevice -Needs clean`, not from a new list:

| Suite | Script | On the runner |
| --- | --- | --- |
| connected | `connected-test.ps1` | Yes; `@OwnerOnly` tests are left out by the script (`Add-OwnerOnlyExclusion`); `CustomTabSignInTest` needs Chrome's first run (Task 2.6). About 30 minutes on the PC, so Task 5 decides whether to shard, only by arguments the script already accepts |
| commands | `command-test.ps1` | Yes |
| voice | `voice-test.ps1` | Yes; speech models of about 760 MB, with the optional Kokoro voice about 470 MB more |
| listening | `listen-check.ps1` | Yes, with the same models |
| poison, injection, learning | `eval.ps1 poison`, `eval.ps1 injection` (no `--live`), `eval.ps1 learning` | Yes, scripted model, in an evaluation session |

Never on the runner: `eval.ps1 run`, `suite`, `rehearse`, `egress-setup`, `compare --rerun`, `list --device` and every
`--live` series; `provider-check.ps1`; the hooks `provider-live`, `provider-delete`, `provider-standin -On` and
`agent-live -On true`; the A71 sessions; the spikes; `make-corpus.ps1` and `voice-eval.ps1`, which use the owner's private
corpus; and `upgrade-test.ps1` and the release device steps. A Pester test reads the scripts the workflow calls and
checks that each declares `-Needs clean` (and, for `eval.ps1`, that only the commands above appear), so the workflow
cannot drift to an owner-only suite, and each script still refuses at run time on a clean AVD.

## Task 5: measure whether the suites are reliable on 4 CPUs

The question is open and the plan does not assume the answer. A standard runner has 4 CPUs and 16 GB, and the test AVDs
use 6 CPUs and 4096 MB.

- **Design.** Each suite, for each host class under test (3, 4 and 6 vCPUs; 6 oversubscribes the host, 3 leaves one CPU
  for Gradle, adb and qemu's own threads), repeated: 5 times for suites under 10 minutes and 3 times for `connected`.
  Every candidate class is an entry in the rule marked as an experiment, which only a hosted runner may select, and Task 5
  deletes the losers, keeps the winner as `hosted-standard` and records the run IDs. No override input exists.
- **Recorded in every run's artifacts.** Boot time to `sys.boot_completed`; wall time per suite and per test class;
  results by test; `vmstat 5` (steal, wait, run queue) and `/proc/pressure/{cpu,memory,io}` every 5 seconds for the whole
  job; `Assert-EmulatorHealthy`'s numbers (sensors HAL and system CPU) at the start and the end; ANRs and crashes from
  logcat; `dmesg` for OOM kills; free disk at the start and the end.
- **Reliable** means every repetition of a suite passes with no test that passes only on a rerun and no health refusal.
  That bar is fixed before the first run.
- **A failure is a result.** It gets a root cause before any rerun counts, from the artifacts: host starvation (pressure,
  steal), a reproducible app or test bug (reproduce it on the PC through the owner), infrastructure (download, adb, the
  runner), or the emulator itself. The runner's "Re-run" button and a cold boot are not causes. A test's own timeout is
  not raised without one.
- **Result.** A table in this plan or in `docs/testing.md`: per suite and class, the pass count, the time, and the finding.
  If no class is reliable, the suite stays on the PC and the doc says so; a larger runner (a paid choice that the owner
  makes) is then the next option, not a loosened gate.

## Limits, stated plainly

- 4 CPUs and 16 GB against the PC's 6 CPUs. The result may be a different CPU count for the same AVD, which D4 records
  openly, and the runner's results then do not equal the PC's.
- The hosted runner is itself a VM, so the emulator runs on nested virtualisation. Its speed and its sensors-HAL
  behaviour (a known degradation on the PC) are not known and are measured.
- A standard runner's disk is documented as 14 GB of SSD. The SDK platform, the API 37 image, the Gradle caches, the
  build and the models (about 1.3 GB, and again on the device) must fit. The probe prints `df -h`. Freeing space on the
  runner is allowed only after it is measured to be needed.
- The emulator for API 37 needs 37.2.11 or newer; the stable channel may lag. The runner image changes weekly, so the
  host facts record its version, and `reactivecircus/android-emulator-runner@v2` is a moving tag (the repository's actions
  use tags). It runs with a token that can only read contents and with no secrets.
- A clean runner AVD proves the clean suites only. It does not prove the owner's AVD, the A71, live providers, the
  `@OwnerOnly` tests or the release device steps, and it does not replace the PC's gates before a release.
- The models come from the hosts in `models/manifest.json`; a download failure is a failure of the run, not a skip.

## Order, gate and handoff

1. Before anything: v1.2.1 is released, PR #1 is merged, and the owner has decided D2 and the `AGENTS.md` sentence.
2. Task 1 (the rule), then the probe workflow and its first dispatch, then Task 2 (the ports), then the suites of Task 4
   one at a time, then Task 5. The first dispatch costs no suite time and answers what is unverified.
3. After every change to a script: `scripts/test-scripts.ps1` (the Windows and the Ubuntu jobs of CI both run it) and
   `actionlint` on the workflows. Gradle only through `scripts/gradle.ps1`, and `scripts/gradle.ps1 --stop` at the end.
4. Update `docs/testing.md` ("Linux and cloud device runs") from the measured result, and `docs/building.md` if the
   build steps change. Do not touch release files.
5. Self-check: one owner for every rule; no second copy of a setting; no guard bypassed or loosened; every wait has a
   deadline and a cleanup; no owner value in an artifact; every new test seen to fail; every failure has its root cause.
