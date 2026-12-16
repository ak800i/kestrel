# Kestrel on Google's AndroidWorld (plan 9B), on the benchmark AVD kestrel-aw only (scripts\lib\test-avds.json), whose
# serial the registry gives. A long device script: every command runs as a watched run (scripts\lib\Watchdog.ps1), which
# watches kestrel-aw for the commands that use it; install, test and results use no device. A device command holds
# kestrel-aw's lock (emulator-kestrel-aw.lock in -LockFolder, the main worktree's .superpowers\sdd) for the whole command,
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
#   capture    B7's capture: ten minutes with every AndroidWorld app opened once and Kestrel idle, inside a capture whose
#              other UIDs are recorded for the controller's review of tools\androidworld\egress-allowlist.json.
#   run        B8, a trial: -Tasks <a,b> -Trial <name> -Kind smoke|baseline|part|round|final -Configuration a|b
#              [-Model <id>], or -Resume <folder> [-AfterAbort <reviewed reason>]; the runner stops after every ten
#              instances, and the script closes the session, cold-boots kestrel-aw, opens it again and resumes, until the
#              suite is done; then it ends the session and runs the egress check. Exit codes 21 (abort) and 22 (egress)
#              stop the trial for the controller.
#   results    tools\androidworld\summary.py over -Trials <folders>.
# Example: scripts\androidworld.ps1 -Command run -Trial smoke -Kind smoke -Configuration b -Tasks ContactsAddContact
#Requires -Version 7.3
param(
    [Parameter(Mandatory = $true)][ValidateSet('profile', 'probe', 'install', 'test', 'forwarder', 'gate', 'setup', 'capture', 'run', 'results')][string]$Command,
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
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial (Get-BenchmarkWatchSerial -Command $Command) -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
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
}
$phase = switch ($Command) { 'forwarder' { 'forwarder' } 'gate' { 'gate' } 'setup' { 'setup' } 'capture' { 'setup' } 'run' { 'run' } default { $null } }
if ($phase) {
    $problem = Get-AndroidWorldPhaseProblem -Root $root -Phase $phase -Record:($Record -or $RecordAppData)
    if ($Command -eq 'capture') { $problem = Get-AndroidWorldPhaseProblem -Root $root -Phase setup }
    if ($problem) { throw "scripts\androidworld.ps1 -Command $Command needs $problem first." }
}
if (-not $LockFolder) { $LockFolder = Join-Path $root '.superpowers\sdd' }
Use-KestrelToolchain
$took = Enter-BenchmarkLock -Folder $LockFolder -LockHeld:$LockHeld
try {
    $serial = Start-KestrelEmulator -AvdName (Get-BenchmarkAvd).Name -Window $false
    Assert-TestDevice -Serial $serial -Needs benchmark
    Assert-EmulatorHealthy -Serial $serial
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
            'capture' { $code = Invoke-BenchmarkAllowlistCapture -Root $root -Serial $serial }
            'run' {
                $code = Invoke-BenchmarkTrial -Root $root -Serial $serial -Tasks $Tasks -Trial $Trial -Kind $Kind -Configuration $Configuration -Model $Model `
                    -Resume $Resume -AfterAbort $AfterAbort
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
    if ($took) { Exit-AvdLock -AvdName (Get-BenchmarkAvd).Name -Folder $LockFolder }
}
