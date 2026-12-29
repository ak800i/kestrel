# Notes for agents

Each line is a hard limit or a pointer to the one place that holds its details.

## Where things are

- Design: [the spec](docs/superpowers/specs/2026-11-12-kestrel-design.md); read only the sections that your task names. Plans: [docs/superpowers/plans/](docs/superpowers/plans/).
- Update [docs\known-gaps.md](docs/known-gaps.md) in the same change that finds or closes a gap. Release notes link there and name only that version's changes ([step 13](docs/release-checklist.md#13-release-notes)).
- State of the work: `.superpowers/sdd/STATUS.md`; process rules: `.superpowers/sdd/ledger/process.md`; one ledger per plan in `.superpowers/sdd/ledger/` (local, not in git).
- Device tests, emulators, hooks, locks and worktrees: [docs/testing.md](docs/testing.md). Evaluation: [docs/evaluation.md](docs/evaluation.md). A71: [docs/a71-sessions.md](docs/a71-sessions.md). Builds: [docs/building.md](docs/building.md). Review rules: [CODING_STANDARDS.md](CODING_STANDARDS.md).

## The owner's standing rules

- Root fixes only: clean code, good architecture and modularity, even when that means a large change; no workarounds and no smallest-change fixes.
- One tool version for every environment, the latest that the build supports, defined in one place ([the JDK](docs/building.md#the-jdk)).
- Test-first: show every new or strengthened test failing, before the change or with `scripts\Break-OnPurpose.ps1`, and report how it failed; a test that cannot fail is rewritten. A flaky test gets a root cause before a rerun counts; a cold boot alone is no answer.

## Devices and the owner's data

- Use only `kestrel-api37`, `kestrel-api37b` (the clean twin), `kestrel-aw`, `kestrel-aw2` and `kestrel-aw3` (AndroidWorld only) and the Galaxy A71 within its limits; never `zoran` or the Galaxy S23+ ([which devices](docs/testing.md#the-devices-and-the-owners-data)).
- On kestrel-api37 the owner's Google account, Copilot profile, store and unchosen folder stay as he left them, and only builds that [may go there](docs/testing.md#builds-for-kestrel-api37-and-the-a71) are installed; kestrel-api37b never holds an account or a profile ([the owner's data](docs/testing.md#the-owners-data-on-kestrel-api37)).
- The owner's values (prompts, replies, screen text, heard words) stay on the console, out of every file, log and report.

## Worktrees

- Work only in the worktree that your task names, with absolute paths in every file call. Your shell starts in `H:\Code\kestrel`, so every shell command begins with `Set-Location -LiteralPath <your worktree>`, and every .NET file call (`[IO.File]`, `[IO.Directory]`) takes an absolute path, because .NET resolves a relative path against the process folder, not against `Set-Location`. Before you finish, `git -C H:\Code\kestrel status --short` is empty; the controller checks it with `scripts\after-agent-check.ps1` after every agent and restores a change there first. Device steps need a worktree of their own ([checks for agents](docs/testing.md#checks-for-agents)).

## Tools

- Worktrees: `scripts\new-worktree.ps1`. Locks: `scripts\lock.ps1`. Proofs: `scripts\Break-OnPurpose.ps1`.
- Gradle: `scripts\gradle.ps1`, then `scripts\gradle.ps1 --stop`. Install: `scripts\install.ps1`.
- Device runs, hooks (`scripts\hook.ps1`) and screen reads (`scripts\screen.ps1`) only through their scripts ([testing](docs/testing.md)); evaluation through `scripts\eval.ps1` ([evaluation](docs/evaluation.md)). On `STALLED` (exit code 20), find the root cause before any rerun ([the watchdog](docs/testing.md#the-watchdog-of-long-runs)).
- After a change and before each commit: `scripts\quick-gate.ps1`; the full gate runs in CI on every push and locally before a merge to main or a release ([the quick gate](docs/testing.md#the-quick-gate)).
