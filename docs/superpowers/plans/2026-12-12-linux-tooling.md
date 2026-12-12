# Linux development tooling

## Evidence and boundary

Read `docs/handover.md` and `AGENTS.md` first. This work is on
`copilot/linux-tooling`, never `main`; release 1.2.1's files stay untouched.

The initial cloud host is Ubuntu 24.04 x86_64: 2 CPUs, 7.5 GiB RAM, no swap,
9.6 GiB free disk, Java 27, no PowerShell, no Android SDK, and no `/dev/kvm`.
The unchanged gate first failed because `pwsh` was missing. With portable
PowerShell installed inside the ignored `build/host-tools` folder, the wrapper
looked for `D:\AndroidVMs\SDK`. The unchanged script suite had 650 passes and
538 failures; script analysis and text checks passed. CI actually runs the
Gradle gate on Linux and the script suite on Windows, not both on Linux.

Google's SDK download host and PowerShell Gallery do not resolve here.
PowerShell and Java 21 can be obtained from their official GitHub releases;
Pester 6.2.0 can be built from its official source and PSScriptAnalyzer 1.25.0
has a release package. Local dependencies stay inside this worktree, with no
profile, installed module, account, or device changes.

This host cannot validate accelerated device execution. Deliver the Linux
non-device development gate, not an untested replacement for the watchdog's
Windows job objects or emulator shutdown protection. Preserve those Windows
implementations and tests. Document the remaining device port explicitly,
including a KVM runner proposal; never bypass a device guard to get a run.

## Task 1: shared host discovery and build entry point

- Own `scripts/lib/Host.ps1`, the toolchain parts of `Kestrel.ps1`,
  `Repository.ps1`, and their tests.
- Resolve host executables, Java and SDK paths in one place. Honor explicit
  environment variables; retain the existing Windows defaults only on Windows.
  Accept `ANDROID_SDK_ROOT` when `ANDROID_HOME` is absent and reject conflicting
  roots. Use the platform's home and path separators.
- Select the repository's native Gradle wrapper without changing device-task
  refusal, the serial guard, working-directory restoration, or exit codes.
- Linux builds must not invoke CIM. Do not pretend an unreadable emulator
  capacity reading is safe.
- First demonstrate failures for discovery, missing/conflicting settings,
  wrapper selection, argument preservation, and working-directory restoration.

## Task 2: portable script verification

- Own `scripts/test-scripts.ps1`, shared test fixtures, directly affected tests,
  and portable file/process helpers used by the non-device gate.
- Run the same portable tests on Windows and Linux. Replace Windows-only fake
  executable and batch fixtures with host-appropriate fixtures, not weaker
  assertions. Keep Windows kernel integration tests explicit and running in
  both existing Windows CI jobs; do not exclude whole mixed test files.
- The default script gate chooses only available host shells: both Windows
  shells on Windows, PowerShell 7 on Linux. Explicitly requesting an unsupported
  shell fails clearly.
- Demonstrate every new or strengthened test failing before its fix (or under
  a focused mutation subsequently restored). Record the evidence in the PR.

## Task 3: reproducible setup, CI, and documentation

- Own `.github/workflows/ci.yml`, `.github/workflows/copilot-setup-steps.yml`,
  shared setup metadata if needed, `docs/building.md`, and `docs/testing.md`.
- Keep the Windows jobs. Add Linux script verification and run the build gate
  through `scripts/gradle.ps1`, with daemon shutdown in an unconditional step.
- Cloud setup installs Java 21, the exact SDK packages CI requires, PowerShell,
  and the pinned script-test dependencies. Share installation rules with CI;
  verify a real project task, not just tool versions or a cache hit.
- State what ran locally, what CI verified, and what remains blocked. The
  owner's AVD, A71, live providers, private corpus, local keys, and release
  device steps stay on the PC. No accounts or credentials move.

## Gate and handoff

Run `scripts/gradle.ps1 :build-logic:convention:check :repositories:check check
kestrelAudit`, `scripts/test-scripts.ps1`, and finally
`scripts/gradle.ps1 --stop`. The wrapper sets Gradle's console mode itself and
refuses a caller's `--console` option (`Assert-NoGradleConsoleArgument`), so
never pass one. Use focused Pester runs while implementing and the
full supported script gate before commits. A network or SDK failure is a
blocker, not a successful build. Retain full Windows coverage in CI.

Self-check: rules have one owner; avoid duplicate reads; waits have deadlines
and cleanup; redact before logging or truncation; no real owner values in
tests or reports. Make small coherent commits and open a pull request reporting
Linux support, red/green evidence, remaining Windows-only mechanisms, and
environment limitations. Do not merge it or change release files.

Next step: [cloud device suites on a KVM runner](2026-12-12-cloud-device-suites.md),
only after release 1.2.1 is made and this pull request is merged.
