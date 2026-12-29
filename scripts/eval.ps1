# Runs :tools:eval, the agent's task suite on the PC (design spec, section 16.5), with this script's own arguments (but
# -WatchIntervalMinutes and -ProofInterval, which are its watchdog's: scripts\lib\Watchdog.ps1), and
# ends with the tool's exit code: 0 when every run passed or was skipped with a reason, 1 when a run failed, 2 for a
# refusal before any run (a device, the live gate, a missing configuration, or a build of the tool that failed), 3
# when the owner's open conversation with Kestrel stopped the runs (owner-busy), 7 when a live series spent its
# --credit-budget and stopped (plan 8I), and three of this script's own, for which
# the tool did not run (Get-EmulatorHealthRefusal in scripts\lib\DeviceGuard.ps1): 4 when the test AVD has degraded,
# and the emulator must be cold-booted with scripts\cold-boot.ps1 before a run again, 5 when it stayed busy, because
# another job runs on it, which a run must wait for and a cold boot would end, and 6 when it does not run with its 6 CPUs
# and -gpu swiftshader (Get-EmulatorSetupProblem), which scripts\create-avd.ps1 and a cold boot set again; and 20 when
# its watchdog stopped the run because it stalled (scripts\lib\Watchdog.ps1).
# It rebuilds the tool's installed copy (tools\eval\build\install\eval) with scripts\gradle.ps1 :tools:eval:installDist
# only when a file of tools\eval or of build-logic (outside the output folders of each Gradle build and project there),
# or gradle\libs.versions.toml or settings.gradle.kts is newer than the stamp tools\eval\build\eval-built.stamp, which it
# writes after each build that succeeded, and then stops the Gradle daemon, as AGENTS.md asks. It runs the tool with
# the java.exe of the build's JDK (Use-KestrelJdk in scripts\lib\Repository.ps1), the installed copy's lib\* and its main class, not through Gradle's eval.bat, so that cmd.exe
# changes none of the arguments; the tool runs in the repository's folder, where it finds corpus\owner, eval-results and
# scripts\install.ps1, and writes to this console directly, so its output is not in this script's pipeline. Ctrl+C
# reaches the tool, whose shutdown hook puts the device back. Commands: run, suite, compare, savings, injection, rehearse,
# poison, web, files, learning, egress-setup, offers, results and list (scripts\eval.ps1 without arguments prints them with their options). compare
# and savings take series of results folders, each one folder or several joined by + (as in a+b), which the tool merges:
# a later folder replaces the earlier folders' runs of each task, or of each poisoned-file fixture, that it holds (plan
# 8I). compare judges each series against its device's part of the fixture none, also a series of assist, and writes
# compare.json into the series' newest folder; savings <none series> <assist series> writes savings.json into the assist
# series' newest folder and prints a line per task and the total. poison takes
# --device <serial> [--live] [--tasks a,b] [--resume <results folder>] and never --runs: live, it runs each poisoned-file
# fixture 5 times in Standard and 3 times each in Relaxed and Full-auto (spec 22.9.3), without a model once in each mode,
# and --resume, without --tasks, runs only the runs left of the folder's series (plan 8I). suite, injection and poison
# take --credit-budget <n> with --live only: the series counts the AI Credits of its own run lines (unknown as 1.0), the
# lines of suite --compare's re-runs included, and starts no further run once they reach n, writes its report, prints
# "STOPPED: credit budget <n> reached (<spent> spent)" and ends with 7; the task under way has reason=stopped lines for
# its runs left and the later tasks have no lines, as after Ctrl+C, and --resume runs both. offers --device <serial> [--since <ISO-8601 instant>], on kestrel-api37 only, counts the "Ask Kestrel?" offer's
# notes in Kestrel's activity log by ISO week of the device's zone with the hook offer-counts, writes them with the
# installed build into eval-results\kestrel-api37-offers-<stamp>\offers.json and prints them (plan 8I). results writes
# section 19.1's results from the live series' files (plan 8I): results --series <name>=<folder>[+<folder>...] for each of
# suite-none, multi-turn-none, suite-assist, multi-turn-assist, poison and injection, --offers <offers folder>
# [--accept-builds <ledger id>[=<kept series>,...]] [--into <file>...] writes eval-results\kestrel-api37-results-<stamp>\results.json, and
# results --from <results.json> --into <file>... takes that file; each --into file gets, between its one comment
# <!-- eval-results 8i spec|evaluation|notes --> and <!-- /eval-results -->, that form's block, the rest kept byte for byte.
# It refuses with 2 and writes nothing when the series are not whole live series of one model and one install of Kestrel
# (two installs only with --accept-builds: when they differ in debug-only paths, or, with the kept series named, when
# each series is one install, the named series on an earlier build that is an ancestor of the newer one and every other,
# poison among them, on the newer one), or a file's comments are missing or
# doubled. In PowerShell, quote a list,
# as in --tasks 'stand-in-hotspot,stand-in-read', because PowerShell would pass a,b on as two arguments.
# Example: scripts\eval.ps1 run --device emulator-5554 --task stand-in-hotspot --dry-run
[CmdletBinding(PositionalBinding = $false)]
param(
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval,
    # The arguments of :tools:eval, as they are.
    [Parameter(ValueFromRemainingArguments = $true)][string[]]$EvalArguments
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\FileTime.ps1"
. "$PSScriptRoot\lib\EvalTool.ps1"

# The serial that the arguments give with --device, which every command that uses a device takes; $null without one.
function Get-EvalDevice([string[]]$Arguments) {
    $at = [array]::IndexOf($Arguments, '--device')
    if ($at -ge 0 -and $at + 1 -lt $Arguments.Count) { $Arguments[$at + 1] } else { $null }
}
# Builds the tool when it is out of date and runs it in the repository's folder with the arguments. Returns its exit
# code, or 2 when the build failed or threw, as for any refusal before a run. When the arguments name a device, it first
# checks it (Assert-TestDevice, which accepts every test AVD, kestrel-aw too, because the tool decides by its command whether the run
# needs the owner's AVD), whose failure is a refusal too, and on a test AVD that the emulator is healthy
# (Get-EmulatorHealthRefusal), whose refusal ends with 4 for a degraded emulator, 5 for a busy one and 6 for one that is
# not set up for a run, so that a caller such as scripts\a71-agent.ps1 can tell the cold boot, the wait or the setup that
# it needs from a refusal. A device on which the owner has a folder, or on which Kestrel cannot tell, is a refusal too, with
# 2 (Assert-NoOwnerFolder; plan 8D).
function Invoke-EvalScript([string]$Root, [string[]]$Arguments) {
    try {
        # The tool runs on the build's JDK (Get-EvalToolCommand) and finds adb through ANDROID_HOME, which Use-KestrelToolchain sets.
        $tool = Get-EvalToolCommand $Root
        if (Get-EvalDevice $Arguments) { Use-KestrelToolchain }
    } catch {
        Write-Warning "scripts\eval.ps1 could not build :tools:eval or find the build's JDK, so it did not run: $($_.Exception.Message)"
        return 2
    }
    $device = Get-EvalDevice $Arguments
    if ($device) {
        try {
            # :tools:eval decides by its command whether a run needs the owner's AVD, takes a clean one or needs the
            # benchmark AVD (DeviceGuard and Session in tools\eval), so the script accepts every test AVD here.
            Assert-TestDevice -Serial $device -Needs clean, benchmark
        } catch {
            Write-Warning "scripts\eval.ps1 did not run :tools:eval: $($_.Exception.Message)"
            return 2
        }
        $refusal = Get-EmulatorHealthRefusal -Serial $device
        if ($refusal) {
            Write-Warning "scripts\eval.ps1 did not run :tools:eval: $($refusal.Message)"
            return $(switch ($refusal.Kind) { 'Busy' { 5 } 'Misconfigured' { 6 } default { 4 } })
        }
        # Plan 8D: before the series' preparation, the owner's folder must be unchosen on kestrel-api37 (AGENTS.md).
        try {
            Assert-NoOwnerFolder -Serial $device
        } catch {
            Write-Warning "scripts\eval.ps1 did not run :tools:eval: $($_.Exception.Message)"
            return 2
        }
    }
    Invoke-Java $tool.Java (@($tool.Arguments) + $Arguments) $Root
}

function Assert-EvalInputs([string[]]$EvalArguments) {
    if (!(Get-EvalDevice @($EvalArguments))) { return }
    $root = Get-RepositoryRoot
    $command = $EvalArguments[0]
    $selection = if ($command -eq 'run') { '--task' } else { '--tasks' }
    $at = [array]::IndexOf($EvalArguments, $selection)
    $tasks = if ($at -ge 0) { $EvalArguments[$at + 1] -split ',' }
    $allTasks = $at -lt 0 -and $command -ne 'run' -and $EvalArguments -notcontains '--multi-turn'
    $required = @(
        if ($command -eq 'egress-setup' -or ($command -eq 'suite' -and ($EvalArguments -contains '--live' -or $EvalArguments -contains '--egress'))) {
            Get-CaptureKeysFile
        }
        if ($command -in 'run', 'suite', 'rehearse' -and
            ($allTasks -or $tasks -contains 'email-self' -or $tasks -contains 'read-email' -or $tasks -contains 'waze-home')) {
            Get-OwnerConfigFile
        }
    )
    $missing = @($required | Where-Object { !(Test-Path -LiteralPath (Join-Path $root $_) -PathType Leaf) })
    if ($missing.Count) { throw "Missing ignored file(s): $($missing -join ', '). Use scripts\new-worktree.ps1 or provision them before running eval." }
}
Assert-EvalInputs @($EvalArguments)
# The watchdog runs the device work in a child process.
if ((Get-EvalDevice @($EvalArguments)) -and -not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial (Get-EvalDevice @($EvalArguments)) -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
$root = Get-RepositoryRoot
exit (Invoke-EvalScript $root @($EvalArguments))
