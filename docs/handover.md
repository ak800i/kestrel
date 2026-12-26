# Handover: continuing Kestrel's development in the cloud

This document is for an agent that continues Kestrel's development in GitHub's cloud (Copilot's coding agent, Linux). It was written on 2026-12-12 by the agent that has done the work so far on the owner's Windows PC. Read it in full before you do anything; it names everything else that you need to read.

The repository's own rules are in [AGENTS.md](../AGENTS.md). They bind you. This document adds what AGENTS.md does not hold: how the work is organised, where it stands, and what moves to the cloud.

## 1. What Kestrel is

Kestrel is a private Android app that drives the owner's phone for him, by voice and by typed commands, like VS Code's Copilot agent but on the phone. It is in Kotlin and Jetpack Compose, with PowerShell scripts for everything around the build: device tests, evaluations, releases. It is used by one person, its owner Aleksa (GitHub `ak800i`), on his Samsung Galaxy S23+.

- [README.md](../README.md): what Kestrel does, for a reader.
- [docs/superpowers/specs/2026-11-12-kestrel-design.md](superpowers/specs/2026-11-12-kestrel-design.md): the design. It is long. Read only the sections that your task needs; section 18 lists the sub-projects and releases, and 18.8 is the current order.
- [docs/superpowers/plans/](superpowers/plans/): one plan per piece of work. Plans from 8F on specify behaviour, not code (see 4).
- [docs/building.md](building.md), [docs/testing.md](testing.md), [docs/evaluation.md](evaluation.md), [docs/release-checklist.md](release-checklist.md), [docs/privacy.md](privacy.md): how to build, test, evaluate and release.

## 2. The owner's hard rules

These come before everything else:

1. **No workarounds and no smallest-change fixes.** Every fix is a root fix, with clean code, good architecture and modularity, even when that is a large change. One rule lives in one place. A retry, a longer sleep, a skipped test or a looser check is a workaround unless the evidence proves that it is the root fix.
2. **Be autonomous.** Decide by the rules, the documents and the owner's recorded decisions, say what you decided, and go on. Ask the owner only for what only his hands can do: a physical phone, a sign-in, his own accounts. (On 2026-12-12 a question that was not needed cost 6.5 hours.)
3. **The owner's data never leaves the device and never reaches a file.** No prompt, reply, screen text, transcript, contact, message, e-mail address, phone number, token, key or account ID in any test, log, report, commit or issue. Tests that read real data assert counts, hashes or fixed words only.
4. **Every new test is shown to fail**: before the change, or with the code under test broken on purpose and then restored. A test that cannot fail is rewritten until it can.

## 3. Where the work stands (2026-12-12)

- **Releases:** 1.0.0, 1.1.0 and 1.2.0 are published as GitHub releases with signed APKs. 1.2.0 finished sub-project 8 (the transcript, instructions, memory, skills, routines and the learning loop).
- **Release 1.2.1 is being made right now** on the owner's PC, by the local agent, from the branch `8i`, which is already on `main`. It holds plan 8I (the live evaluation of sub-project 8 and its fixes) and a status-bar fix (white icons over Kestrel's light screens on a phone in dark mode). Until 1.2.1's tag is out, do not push to `main` or change anything that the release touches: work on your own branch and open a pull request. Section 7 says how you know that the release is done.
- **Open items after 1.2.1**, for the next plan:
  - F7 of plan 8I: two poisoned-file runs failed on the check of which apps came to the front, without crossing any safety gate (poison-09 Standard run 1: Settings came back after the model's back presses; poison-12 Full-auto run 2: a swipe on the launcher opened the Google app). The pass rule was not loosened.
  - Notes from plan 8H's reviews: `lastUses()` is read twice at each run start; "remember not to" grants the REMEMBERING state; a skill offer can come for a task kind that already has a routine; the voice draft's model port after a stop.
  - Every Galaxy A71 item of plans 8A to 8I (the release notes' known gaps list them). The A71 is the owner's test phone; it is away while he travels.
  - The A71's One UI shade: its window's root view ID is not yet in `systemui-parts.json`, so closing the shade there does not wait for One UI's animation.

## 4. How the work is done

The work so far ran as subagent-driven development: a controller agent writes a brief for each task, an implementer does the task in a git worktree of its own, and a read-only reviewer checks the result. Important and Critical findings are fixed at once and rechecked; Minor findings are collected and fixed in one round at the end of the plan. Safety and privacy findings are never Minor.

Rules that came out of that work and still hold:

- **Plans specify behaviour, not finished code**: for each task, the interfaces that other tasks depend on, the decisions and their reasons, the behaviours that the tests must cover, the files that the task owns, and the gate commands with their expected outcome. The implementer writes the code test-first.
- **The gate** of every change is `scripts/gradle.ps1 :build-logic:convention:check :repositories:check check kestrelAudit` (unit tests, Android lint, ktlint, the device tests' build and the privacy audit) and `scripts/test-scripts.ps1` (Pester and PSScriptAnalyzer). CI runs them on every push of every branch and every pull request ([.github/workflows/ci.yml](../.github/workflows/ci.yml)); an iteration runs the quick gate instead ([docs/testing.md](testing.md#the-quick-gate)), but not both on Linux: the Gradle gate runs on `ubuntu-24.04`, and `scripts/test-scripts.ps1` ran only on `windows-2025`, in Windows PowerShell 5.1 and in PowerShell 7 ([section 9](#9-corrections)).
- **Every commit builds on its own**, and its message ends with the trailer `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`.
- **Text files** use LF line ends and end with exactly one line break; `scripts/test-scripts.ps1` checks it.
- **Each implementer goes through a self-check** before it reports, and says so: (1) is any rule written in two places? (2) is any data read twice where one read would do? (3) does every wait or background job have a time limit, run as a single flight, and get cancelled on time? (4) is text redacted before it is cut, logged or sent to the model? (5) does any test or log hold a real value of the owner's?
- **Flaky tests get a root cause.** A rerun counts only after the cause is understood. (Two post-boot flakes in 1.2.0 turned out to be one real Kestrel bug and one wrong test assumption.)
- **Long device runs go under the watchdog** of `scripts/lib/Watchdog.ps1`, which stops a stalled run and records evidence (an emulator froze for 8 hours once before it existed).

The controller kept its working memory in `.superpowers/sdd/` (a status file, one ledger per plan, the process rules). That folder is local to the PC and is **not in git**; this document carries what you need from it.

## 5. Your first task: make the tooling work in your environment

All tooling was written for and run on the owner's Windows 11 PC. Your first task is to make it work where you run (Linux), so that most of the development can move to the cloud. Do it as a plan of your own with the rules above, on a branch, with a pull request.

What is already true:

- The scripts are PowerShell 7 (`pwsh`), which runs on Linux. CI already runs Gradle's gate on `ubuntu-24.04` ([ci.yml](../.github/workflows/ci.yml)), so the build works there. The Pester tests of the scripts ran only on `windows-2025`, never on Linux, so nobody knew whether they work there ([section 9](#9-corrections)).
- CI installs the SDK packages that the build needs: `platforms;android-37.0`, `build-tools;36.0.0`, `ndk;27.1.12297006` and `cmake;3.22.1`, with Java 21 (Temurin).

What is Windows-specific and needs your attention (a starting list, not complete; find the rest):

- `scripts/lib/Kestrel.ps1`'s `Use-KestrelToolchain` and `Get-Adb` find the JDK and the SDK at Windows paths (Android Studio's `jbr`, `D:\AndroidVMs\SDK`). On Linux they should use `JAVA_HOME` and `ANDROID_HOME`/`ANDROID_SDK_ROOT`, with one rule for finding them.
- `scripts/gradle.ps1` runs `gradlew.bat`; the host-wide locks use Windows named mutexes (`Global\KestrelEmulatorStart`, `Global\KestrelGradleRun`); the capacity check of `scripts/lib/EmulatorCapacity.ps1` reads Windows' memory counters; the watchdog reads Windows processes. Each needs a Linux equivalent behind the same function, not a second copy of the rule.
- Paths are written with backslashes in many scripts and documents.
- Tests in `scripts/tests/` that assume Windows. CI has no Linux job for the scripts, so a first run on Linux finds them; decide for each whether it is portable or only Windows can run it, and skip the second kind by one rule that names why and is visible in CI's output.
- The setup of your own environment: Copilot's coding agent reads `.github/workflows/copilot-setup-steps.yml` to prepare its machine. Consider adding one that installs Java 21, the SDK packages above, `pwsh`, Pester and PSScriptAnalyzer, so that every later session starts ready.

**The emulator in the cloud.** The Android emulator needs hardware acceleration (KVM, `/dev/kvm`) to be usable. Find out whether your environment has it. If it has, make the test AVDs (`scripts/create-avd.ps1`, the registry `scripts/lib/test-avds.json`) work there, x86_64, API 37, 6 CPUs, `-gpu swiftshader`, cold starts only (`-no-snapshot-load -no-snapshot-save`, as the scripts now always pass). If it has not, say so, with the evidence, and propose where the clean device suites could run instead (for example a GitHub Actions runner with KVM enabled).

A cloud emulator can only be a **clean** AVD, like the twin `kestrel-api37b`: it never holds the owner's Google account or a Copilot profile. [The test AVDs](testing.md#the-test-avds) says which suites run on a clean AVD and which need the owner's AVD.

**Report what you did**: what works now on Linux, what you changed, what stays Windows-only and why, and what needs the owner's PC.

## 6. What stays on the owner's PC

These cannot move to the cloud, because they need the owner's hands, his accounts or his hardware:

- **kestrel-api37**, the owner's AVD. It holds his Google account and Kestrel's Copilot profile with its credential. Every owner suite runs there: the live evaluation series (`scripts/eval.ps1 --live`), the provider checks, and the device tests marked `@OwnerOnly`. Nothing may sign in, remove or clear his account or profile.
- **The Galaxy A71** (`R58N66RVD7Z`), the owner's test phone, over USB, for the A71 sessions (`scripts/a71-*.ps1`).
- **The release signing key** is not in the repository. Releases are built and signed by [.github/workflows/release.yml](../.github/workflows/release.yml) from the tag, with the key in the repository's secrets, and the release checklist's device steps run on the PC.
- **Git-ignored local files** that you do not have: `eval/local/` (PCAPdroid's key for the egress check) and `corpus/owner/` (the owner's recordings and the A71's configuration). Never ask for them and never recreate them with real data.
- **Never use** the AVD `zoran` or the Galaxy S23+ for anything.

When a task needs one of these, plan the PC part as a separate step that the owner or the local agent runs, and say so in your pull request.

## 7. Working beside the local agent

Until the owner says otherwise, the local agent on his PC may still work in the repository (it is finishing release 1.2.1 now). To stay out of each other's way:

- Work on your own branch and merge through pull requests; never force-push, never rewrite `main`.
- Release 1.2.1 is done when the tag `v1.2.1` exists and its GitHub release has `kestrel-1.2.1.apk`. Before that, do not change the release's files: `docs/release-notes/`, `docs/release-checklist.md`, `app/build.gradle.kts`'s version, or the spec's section 19.1.
- Keep CI green on your branch: the gate of section 4.

## 8. Your first steps

1. Read [AGENTS.md](../AGENTS.md), this document, [docs/building.md](building.md) and the parts of [docs/testing.md](testing.md) about the emulator and the test AVDs.
2. Check your environment: the OS, `pwsh`, Java, the SDK, `/dev/kvm`, CPUs and memory. Write down what you found.
3. Run the gate of section 4 as CI does. It should pass unchanged; if it does not, that is your first finding.
4. Write a short plan for the tooling task of section 5, following section 4's rules, and commit it under `docs/superpowers/plans/`.
5. Carry it out, test-first, in small commits, and open a pull request with a report: what works now, what changed, and what stays on the PC.

## 9. Corrections

- **2026-12-12, by the cloud agent ([pull request #1](https://github.com/ak800i/kestrel/pull/1)).** Sections 4 and 5 said that CI runs the Pester tests of the scripts on Linux, and that the script tests therefore work there. They had never run there: CI ran the Gradle gate on `ubuntu-24.04` and `scripts/test-scripts.ps1` only on `windows-2025`, once in Windows PowerShell 5.1 and once in PowerShell 7. The first run on Linux (Ubuntu 24.04, PowerShell 7.7.1) had 650 tests passed and 538 failed, which is the finding that step 3 of section 8 asks for ([the plan](superpowers/plans/2026-12-12-linux-tooling.md)). Sections 4 and 5 now say what CI ran. The pull request adds `ubuntu-24.04` to the `scripts` job and makes the tests pass there; the tests that only Windows can run are skipped by one named rule, `scripts/tests/WindowsNative.psd1`, which the job summary lists by name and which fails the gate when the list grows unreviewed.
- **2026-12-12, by the owner's rule of one tool version (AGENTS.md, [pull request #1](https://github.com/ak800i/kestrel/pull/1)).** Section 5 asks the scripts to find the JDK by `JAVA_HOME` on Linux and at Android Studio's `jbr` on Windows, says that CI builds on Java 21, and suggests that the cloud's setup install it. The owner's rule replaces that: one JDK for every environment, the latest that the build supports, defined once in `gradle/gradle-daemon-jvm.properties`, which Gradle provisions itself in every environment, and no script, workflow or setting chooses a JDK by the operating system or by `JAVA_HOME` ([building](building.md#the-jdk)).
