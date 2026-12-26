# Coding standards for reviewers

These are the judgement rules that a review of a diff applies. Apply every rule to every diff, and report each finding with the rule's name. A safety or privacy finding is never Minor. The rules for running devices and tests are in [AGENTS.md](AGENTS.md) and [docs/testing.md](docs/testing.md); this file covers what the code, the tests and the documents must be.

## Root fixes

A fix removes the cause, with clean code, good architecture and modularity, even when that is a large change. A retry, a longer sleep, a skipped test or a looser check is a workaround unless the evidence in the report proves that it is the root fix. A smallest-change fix that leaves the cause in place fails the review.

## One source of truth

Each rule, value and fact lives in one place, and every other place reads it or points to it.

- In code, a rule that two callers need is one function or one table that both call, never two copies that agree today. Look for the second copy: a constant, a list, a regular expression or a condition that the diff repeats.
- Data that several tools need sits in one registry file, such as `scripts\lib\test-avds.json` for the test AVDs, `.gitattributes` for the neutral and generated paths, and `gradle\gradle-daemon-jvm.properties` for the JDK.
- One tool version serves every environment, the latest that the build supports. A branch on the operating system or on `JAVA_HOME` that picks another tool fails the review ([the JDK](docs/building.md#the-jdk)).
- In documents, a meaning lives under one heading; other documents link to it instead of restating it. A document that restates what a script already enforces says "the scripts enforce this" and names the check.

## Safety rules live in code, in one place

Kestrel's safety rules are the ones of the design spec's [section 12](docs/superpowers/specs/2026-11-12-kestrel-design.md#12-safety): the action categories, the modes and the security floor, confirmations, agent-free apps, redaction and test mode. They are enforced in code, by the safety check in `:core:safety` and the classes that section 12 names, and each one in one place.

- A safety decision that the diff moves into a prompt, a model's instructions, a skill, a script or a test fixture fails: the model may be wrong, and the code still decides.
- A second copy of a safety rule in another module fails, even when it is stricter.
- A change to what a mode allows, asks or blocks changes section 12 in the same diff, and its tests show the old behaviour failing.
- Test mode stays on during all testing (design spec, D25), except where a plan names the exception.

## App knowledge lives in a registry

Kestrel works the same way in every app. What is specific to one app, such as a package name, a view ID, a button's label or a window's root, is data in the registry of the tool that needs it, such as `core\screen-model\src\main\resources\systemui-parts.json` for SystemUI's parts and `tools\eval\src\main\resources\dev\kestrel\eval\calendar-apps.json` for the calendar apps' save buttons. The code reads the registry by one rule.

- A condition on a package name or an app's label in the logic, outside a registry and the code that reads it, fails the review.
- A new app is supported by adding its entry to the registry, not by a new branch.

## The owner's values stay on the device

No prompt, reply, screen text, transcript, word that Kestrel heard, contact, message, e-mail address, phone number, place, token, key or account ID of the owner's goes into a log, a run log, a results file, a test fixture, a test's assertion message, a commit, a pull request or an issue.

- A test that reads the owner's real data asserts counts, hashes or fixed words only. JUnit's message for two lists or texts that differ prints every value, so such a test compares counts or hashes, never the values.
- Fixtures and test texts are made up.
- A script shows any text that can hold an owner's value on the console only, with `Write-OwnerConsole` or `Read-OwnerAnswer`. Only the reviewed A71 instructions and fixed answers may go into the run log ([the watchdog](docs/testing.md#the-watchdog-of-long-runs)).
- A hook answers with counts, kinds and fixed words, never with screen text.
- Text is redacted before it is cut, logged or sent to the model.

## Test-first, proved red

Every new or strengthened test was seen failing, either before the change or with the code under test broken on purpose through `scripts\Break-OnPurpose.ps1` and then restored ([checks for agents](docs/testing.md#checks-for-agents)). The report names how it failed: the test, the assertion and the message.

- A test that could not be made to fail is rewritten until it can.
- A flaky test gets a root cause before a rerun counts. A cold boot alone is no root cause.

## No benchmark fixes

The evaluation measures Kestrel; it is not a target to fit. A change made because a task, a fixture or a benchmark failed is a general root fix of Kestrel that would help the same failure in any app and any wording.

- A change that names a task, a fixture, a benchmark's app or its words in Kestrel's code or prompts fails the review.
- A pass rule, a check, a baseline or a benchmark's own definition, such as its step budgets, is never loosened to turn a failure into a pass.
- A failed live run is a finding with a root cause; it is never run again because it failed ([test hooks](docs/testing.md#test-hooks)).

## Plain-prose documents

Documents are written for a person to read: common words, short sentences, the subject, verb and object close together, and no new noun stacks. Each document states facts once, under a heading that says what it holds, and links to the rest. A diff that changes behaviour updates the document that describes it in the same commit.

## Waits and background work

Every wait and every background job has a time limit, runs as a single flight and is cancelled on time. Data is read once where one read does. This is the implementer's self-check of [the handover](docs/handover.md#4-how-the-work-is-done); the review checks that the report says it was done.

## What the checks already enforce

These rules have a check, so the review only confirms that the check ran and passed:

- Line breaks and the final line break of every text file: `scripts\test-scripts.ps1` (`scripts\lib\TextFiles.ps1`) and the commit hook.
- Kotlin style: `ktlintCheck`, in the gate and the commit hook.
- PowerShell style and the scripts' tests: `scripts\test-scripts.ps1` (PSScriptAnalyzer and Pester).
- The privacy audit and the hooks' absence from release builds: `kestrelAudit` and `kestrelCheckDebugClassesRelease`.
- Which APKs the app builds, the ABIs of each one's native libraries and their one version code: `kestrelCheckApkAbis<variant>`, in `kestrelAudit` ([The APKs](docs/building.md#the-apks)).
- Every long device script starts under the watchdog: `scripts\tests\Watchdog.Tests.ps1`.
- Private prompts stay on the console: `Find-PromptWrite` in `scripts\tests\Watchdog.Tests.ps1`. The A71 instructions are checked by `scripts\tests\OwnerPrompts.Tests.ps1`.
- Owner-only device tests carry `OwnerOnly`: `scripts\tests\OwnerOnly.Tests.ps1`.
- Every script that accepts a clean AVD guards it: `scripts\tests\TestAvds.Tests.ps1`.
- Device tests take `UiAutomation` from `DeviceAutomation`: `DeviceTestSourcesTest`.
- Windows-only script tests are listed by name: `scripts\tests\WindowsNative.psd1`.
- No edit of the main worktree's tracked files: `.github\hooks\kestrel.json` and `scripts\after-agent-check.ps1`.

The whole gate is `scripts\gradle.ps1 :build-logic:convention:check :repositories:check check kestrelAudit` and `scripts\test-scripts.ps1`.
