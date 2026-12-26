# Kestrel on Google's AndroidWorld (plan 9B), on the benchmark AVDs only (scripts\lib\test-avds.json): kestrel-aw, or with
# -Avd <name> one of its clones, kestrel-aw2 and kestrel-aw3, whose serial the registry gives. Wherever this text names
# kestrel-aw, it means the AVD of -Avd. A long device script: every command runs as a watched run (scripts\lib\Watchdog.ps1),
# which watches that AVD for the commands that use it; install, test and results use no device. A device command holds
# its lock (emulator-<AVD>.lock in -LockFolder, the main worktree's .superpowers\sdd) for the whole command,
# or with -LockHeld checks that its caller holds it; starts kestrel-aw when it does not run; checks its name, its setup
# and its health (Assert-TestDevice -Needs benchmark, Assert-EmulatorHealthy); and checks before and after the command
# that it holds no Google account and that Kestrel's profile there stays as it was (Start-DeviceDataGuard). Every command
# first checks the prerequisites of its phase (plan 9B, decision 27, Get-AndroidWorldPhaseProblem) and names the missing
# one. Commands:
#   profile    the owner's one step (Invoke-BenchmarkProfile in scripts\lib\AndroidWorld.ps1): it asks nothing when
#              Kestrel's default profile there is a Copilot profile with its credential, and otherwise asks him once to
#              sign in on the AVD's window.
#   probe      one live probe, "Open the Clock app." (Invoke-BenchmarkProbe): in a folder of its own,
#              eval-results\androidworld-probe-<stamp>, with its minimal manifest (B2), it opens a benchmark session and
#              PCAPdroid's capture (scripts\eval.ps1 androidworld open, which refuses before scripts\eval.ps1 egress-setup
#              set PCAPdroid up, B1), runs the probe, closes the session and judges the capture's Kestrel part (B3); with
#              -FrozenDate the probe runs under AndroidWorld's clock, put back afterwards.
#   install    B4, the pinned toolchain of tools\androidworld\toolchain.json, natively (Install-AndroidWorldToolchain):
#              each step only when it is missing, then the import check. -Platform wsl is decision 22's fallback, used
#              only when the native gate fails; it refuses until its archives are pinned.
#   test       the adapter's pytest tests (tools\androidworld\tests) in the installed environment.
#   forwarder  B4F: with -Record, the forwarder's first download, its record in app-data.lock.json and its install;
#              without, the install of the locked file only; then both accessibility services, read back as bound.
#   gate       B5, decision 22's platform gate (tools\androidworld\platform_gate.py), bounded to 10 minutes, after
#              androidworld open has set both accessibility services; its result goes to .cache\platform.json.
#   setup      B6, AndroidWorld's --perform_emulator_setup once inside a capture; -RecordAppData records the app data's
#              first download into app-data.lock.json, and without it the cache is checked against the lock.
#   run        B8, a trial: [-Tasks <a,b>] -Trial <name> -Kind smoke|baseline|part|round|final -Configuration a|b
#              [-Model <id>], or -Resume <folder> [-AfterAbort <reviewed reason>]; it cold-boots kestrel-aw first, the
#              runner stops after every ten instances that leave one to run, and the script closes the session,
#              cold-boots kestrel-aw, opens it again and resumes, until the suite is done; then it ends the session and
#              runs the egress check. Exit codes
#              21 (abort) and 22 (egress) stop the trial for the controller.
#              Without -Trial, a run of the named tasks only (plan 9B's fast loop, Invoke-BenchmarkRun): -Tasks <a,b>
#              [-Repeat <n>] [-Configuration a|b, b by default] [-Model <id>] refuses a worktree with uncommitted changes
#              to Kestrel, builds it and installs it only when its APK changed, then runs n trials, each in a folder of its own under
#              eval-results\androidworld-run-<stamp>, on the running kestrel-aw without a cold boot unless it degraded,
#              and prints for each task its pass, steps, credits, end, audit and transcript, and writes them into the
#              run's results.json.
#              With -Parallel (also for targeted), the tasks run side by side on every benchmark AVD whose lock is free:
#              the script takes those locks, starts those AVDs first (one that cannot start is left out), splits the
#              tasks round robin across the AVDs and starts on each AVD a run of its share (-Avd <AVD> -LockHeld -Into
#              <the run's folder>) as a watched run of its own, with its own build check, session, capture and egress
#              check, and its trials named trial-<n>-<AVD>; when all have ended it merges their trials into the run's one
#              results.json and gives the locks back (Invoke-BenchmarkParallelRun).
#   targeted   the fast loop's targeted set: -Cause <id> [-Sample <n>, 10 by default] [-Trials <folders>] [-Repeat <n>]
#              runs, as run does without -Trial, the tasks whose cause in causes.jsonl is <id> in the newest three full
#              trials of the configuration (or in -Trials), and the first n tasks of the stored regression sample
#              (tools\androidworld\regression-sample.json). With -Stale [-First <n>] instead of -Cause, it runs the
#              scoreboard's tasks to measure again over this worktree's eval-results, or the first n of them in its order.
#   replay     the fast loop's replay of one recorded request (Invoke-BenchmarkReplay): -Trials <trial folder> -Tasks <task>
#              -Step <n> [-Request step|audit, step by default] [-Samples <n>, 1 by default] installs this worktree's build
#              when its APK changed and sends the task's request at that step again with it, n times at once, through
#              Kestrel's Copilot profile (scripts\eval.ps1 androidworld replay); it needs no AndroidWorld and no reset.
#   results    tools\androidworld\summary.py over -Trials <folders>.
#   scoreboard the per-task scoreboard (tools\androidworld\scoreboard.py) of the trials under -Results <folder> (this
#              worktree's eval-results by default) of the configuration (b by default) and -Model, at -Head <commit> (HEAD
#              by default): the projected score, whether a full run may start, the failing tasks by cause and the tasks
#              to measure again; into a new eval-results\androidworld-scoreboard-<stamp>.json of this worktree.
# Example: scripts\androidworld.ps1 -Command run -Tasks TasksDueNextWeek
# Example: scripts\androidworld.ps1 -Command targeted -Cause 'Unavailable check'
# Example: scripts\androidworld.ps1 -Command targeted -Stale -First 10
# Example: scripts\androidworld.ps1 -Command run -Tasks TasksDueNextWeek,ExpenseDeleteSingle,SimpleCalendarAddOneEvent -Parallel
# Example: scripts\androidworld.ps1 -Command replay -Trials eval-results\androidworld-run-<stamp>\trial-1 -Tasks TasksDueNextWeek -Step 9 -Request audit -Samples 5
#Requires -Version 7.3
param(
    [Parameter(Mandatory = $true)][ValidateSet('profile', 'probe', 'install', 'test', 'forwarder', 'gate', 'setup', 'run', 'targeted', 'replay', 'results', 'scoreboard')][string]$Command,
    [switch]$FrozenDate,
    [ValidateSet('native', 'wsl')][string]$Platform = 'native',
    [switch]$Record,
    [switch]$RecordAppData,
    [string]$Tasks,
    [string]$Trial,
    [ValidateSet('smoke', 'baseline', 'part', 'round', 'final')][string]$Kind,
    [ValidateSet('a', 'b')][string]$Configuration,
    [string]$Model,
    [string]$Resume,
    [string]$AfterAbort,
    [string[]]$Trials,
    [int]$Repeat = 1,
    [string]$Cause,
    [int]$Sample = 10,
    [switch]$Stale,
    [Nullable[int]]$First,
    [string]$Results,
    [string]$Head,
    [Nullable[int]]$Step,
    [ValidateSet('step', 'audit')][string]$Request = 'step',
    [int]$Samples = 1,
    [string]$Avd,
    [switch]$Parallel,
    [string]$Into,
    [string]$LockFolder,
    [switch]$LockHeld,
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\FileTime.ps1"
. "$PSScriptRoot\lib\EvalTool.ps1"
. "$PSScriptRoot\lib\AndroidWorld.ps1"
# The watchdog of long device runs (scripts\lib\Watchdog.ps1) runs this script's work in a child process and watches it,
# with kestrel-aw for the commands that use it and no device for install, test and results.
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial (Get-BenchmarkWatchSerial -Command $Command -Avd $Avd -Parallel:$Parallel) -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
if ($FrozenDate -and $Command -ne 'probe') { throw '-FrozenDate is a probe''s.' }
$root = Get-RepositoryRoot
switch ($Command) {
    'install' {
        if ($Platform -eq 'wsl') { throw 'The WSL2 fallback of decision 22 is used only when the native platform gate fails; its archives are not pinned in tools\androidworld\toolchain.json yet.' }
        Install-AndroidWorldToolchain -Root $root
        exit 0
    }
    'test' {
        if (-not (Test-Path -LiteralPath (Get-AndroidWorldPaths $root).Installed)) { throw (Get-AndroidWorldPhaseProblem -Root $root -Phase gate) }
        exit (Invoke-AndroidWorldPython -Root $root -Arguments @('-m', 'pytest', '-q', '-p', 'no:cacheprovider', (Join-Path (Get-AndroidWorldPaths $root).Folder 'tests')))
    }
    'results' {
        if (-not $Trials) { throw 'results needs -Trials <folders>.' }
        exit (Invoke-AndroidWorldPython -Root $root -Arguments (@((Join-Path (Get-AndroidWorldPaths $root).Folder 'summary.py')) + $Trials))
    }
    'scoreboard' {
        if (-not (Test-Path -LiteralPath (Get-AndroidWorldPaths $root).Installed)) { throw (Get-AndroidWorldPhaseProblem -Root $root -Phase gate) }
        $folder = if ($Results) { (Resolve-Path -LiteralPath $Results).Path } else { Join-Path $root 'eval-results' }
        Invoke-BenchmarkScoreboard -Root $root -Results $folder -Configuration (Get-BenchmarkRunConfiguration $Configuration) -Model $Model -Head $Head | Out-Null
        exit 0
    }
}
$phase = switch ($Command) { 'forwarder' { 'forwarder' } 'gate' { 'gate' } 'setup' { 'setup' } 'run' { 'run' } 'targeted' { 'run' } default { $null } }
# A run of named tasks and the targeted set start on the running kestrel-aw, which Invoke-BenchmarkRun checks before each
# trial and cold-boots only when it degraded (Confirm-BenchmarkHealthy).
$fast = ($Command -in @('targeted', 'replay')) -or ($Command -eq 'run' -and -not $Trial -and -not $Resume)
if ($fast -and ($Kind -or $AfterAbort)) { throw 'A run of named tasks takes no -Kind and no -AfterAbort; a trial takes -Trial <name> -Kind <kind>.' }
if (-not $fast -and $Repeat -ne 1) { throw '-Repeat is the number of trials of a run of named tasks or of the targeted set.' }
if ($Command -eq 'replay' -and (@($Trials).Count -ne 1 -or -not $Tasks -or $null -eq $Step)) { throw 'replay needs -Trials <trial folder> -Tasks <task> -Step <n>.' }
if ($Command -eq 'targeted' -and [bool]$Cause -eq [bool]$Stale) { throw 'targeted needs either -Cause <id>, a cause of causes.jsonl, such as ''Unavailable check'', or -Stale [-First <n>].' }
if (($Stale -or $null -ne $First) -and $Command -ne 'targeted') { throw '-Stale and -First choose the targeted set (-Command targeted).' }
if ($null -ne $First -and -not $Stale) { throw '-First takes the first tasks of the scoreboard''s tasks to measure again (-Stale).' }
if ($Avd -and -not (Get-BenchmarkAvd -Name $Avd)) { throw "-Avd takes a benchmark AVD: $(@(Get-BenchmarkAvds | ForEach-Object Name) -join ', '), not $Avd." }
if ($Parallel -and (-not $fast -or $Command -eq 'replay' -or $Avd -or $LockHeld -or $Into)) {
    throw '-Parallel runs a run of named tasks or the targeted set side by side on every free benchmark AVD; it takes no -Avd, -LockHeld or -Into.'
}
if ($Into -and -not ($Command -eq 'run' -and $fast -and $Avd -and $LockHeld)) { throw '-Into is a shard''s of a run with -Parallel: -Command run -Tasks <a,b> -Avd <AVD> -LockHeld -Into <the run''s folder>.' }
$configuration = Get-BenchmarkRunConfiguration $Configuration
if ($phase) {
    $problem = Get-AndroidWorldPhaseProblem -Root $root -Phase $phase -Record:($Record -or $RecordAppData)
    if ($problem) { throw "scripts\androidworld.ps1 -Command $Command needs $problem first." }
}
if (-not $LockFolder) { $LockFolder = Get-LockFolder }
Use-KestrelToolchain
# The tasks of a run of named tasks and of the targeted set, which need no device.
$names = @()
$slug = $null
if ($Command -eq 'run' -and $fast) {
    $names = @($Tasks -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
} elseif ($Command -eq 'targeted') {
    if ($Stale) {
        $names = Get-BenchmarkStaleTasks -Root $root -Configuration $configuration -Model $Model -First $First
        $slug = 'stale'
    } else {
        $names = Get-BenchmarkTargetedTasks -Root $root -Cause $Cause -Sample $Sample -Trials $Trials -Configuration $configuration
        $slug = ($Cause.ToLowerInvariant() -replace '[^a-z0-9]+', '-').Trim('-')
    }
}
$runName = if ($slug) { "targeted-$slug" } else { 'run' }
if ($Parallel) {
    exit (Invoke-BenchmarkParallelRun -Root $root -LockFolder $LockFolder -Names $names -Repeat $Repeat -Configuration $configuration -Model $Model -Name $runName)
}
$avdName = (Get-BenchmarkAvd -Name $Avd).Name
$took = Enter-BenchmarkLock -Name $avdName -Folder $LockFolder -LockHeld:$LockHeld
try {
    $serial = Start-KestrelEmulator -AvdName $avdName -Window $false
    Assert-TestDevice -Serial $serial -Needs benchmark
    if (-not $fast) { Assert-EmulatorHealthy -Serial $serial }
    $guard = Start-DeviceDataGuard -Serial $serial
    $failure = $null
    $code = 0
    try {
        switch ($Command) {
            'profile' { Invoke-BenchmarkProfile -Serial $serial | Out-Null }
            'probe' { Invoke-BenchmarkProbe -Root $root -Serial $serial -FrozenDate:$FrozenDate | Out-Null }
            'forwarder' { $code = Invoke-BenchmarkForwarder -Root $root -Serial $serial -Record:$Record }
            'gate' { $code = Invoke-BenchmarkGate -Root $root -Serial $serial -Platform $Platform }
            'setup' { $code = Invoke-BenchmarkSetup -Root $root -Serial $serial -RecordAppData:$RecordAppData }
            'run' {
                if ($fast) {
                    $code = Invoke-BenchmarkRun -Root $root -Serial $serial -Names $names -Repeat $Repeat -Configuration $configuration -Model $Model `
                        -Name $runName -Into $Into
                } else {
                    $folder = if ($Resume) {
                        (Resolve-Path -LiteralPath $Resume).Path
                    } else {
                        if (-not $Trial -or -not $Kind -or -not $Configuration) { throw 'run needs -Trial <name> -Kind <kind> -Configuration a|b, or -Resume <folder>.' }
                        New-BenchmarkTrialFolder -Root $root -Name $Trial -Kind $Kind -Configuration $Configuration -Model $Model
                    }
                    $code = Invoke-BenchmarkTrial -Root $root -Serial $serial -Folder $folder -Tasks $Tasks -AfterAbort $AfterAbort
                }
            }
            'replay' {
                # scripts\eval.ps1 checks kestrel-aw's health before the replay, as before every command of :tools:eval.
                Install-BenchmarkBuild -Serial $serial
                $code = Invoke-BenchmarkReplay -Serial $serial -Trial $Trials[0] -Task $Tasks -Step $Step -Request $Request -Samples $Samples
            }
            'targeted' {
                $code = Invoke-BenchmarkRun -Root $root -Serial $serial -Names $names -Repeat $Repeat -Configuration $configuration -Model $Model -Name $runName
            }
        }
    } catch {
        $failure = $_
    }
    $changes = @(Complete-DeviceDataGuard -Guard $guard -Serial $serial -During "androidworld.ps1 -Command $Command")
    foreach ($change in $changes) { Write-Host $change -ForegroundColor Red }
    if ($failure) { throw $failure }
    if ($changes.Count -gt 0) { exit 1 }
    exit $code
} finally {
    if ($took) { Exit-AvdLock -AvdName $avdName -Folder $LockFolder }
}
