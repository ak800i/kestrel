# Kestrel on Google's AndroidWorld (plan 9B), on the benchmark AVD kestrel-aw only (scripts\lib\test-avds.json), whose
# serial the registry gives. A long device script: its work runs as a watched run (scripts\lib\Watchdog.ps1). It holds
# kestrel-aw's lock (emulator-kestrel-aw.lock in -LockFolder, the main worktree's .superpowers\sdd) for the whole command,
# or with -LockHeld checks that its caller holds it; starts kestrel-aw when it does not run; checks its name, its setup
# and its health (Assert-TestDevice -Needs benchmark, Assert-EmulatorHealthy); and checks before and after the command
# that it holds no Google account and that Kestrel's profile there stays as it was (Start-DeviceDataGuard). Commands:
#   profile  the owner's one step (Invoke-BenchmarkProfile in scripts\lib\AndroidWorld.ps1): it asks nothing when
#            Kestrel's default profile there is a Copilot profile with its credential, and otherwise asks him once to sign
#            in on the AVD's window.
#   probe    one live probe, "Open the Clock app." (scripts\eval.ps1 androidworld probe), which refuses unless an egress
#            capture runs and the probe's folder holds its minimal manifest (plan 9B, decision 27, B1 and B2); with
#            -FrozenDate it first sets the device's clock as AndroidWorld does, and puts it back afterwards.
# Example: scripts\androidworld.ps1 -Command profile
#Requires -Version 7.3
param(
    [Parameter(Mandatory = $true)][ValidateSet('profile', 'probe')][string]$Command,
    [switch]$FrozenDate,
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
. "$PSScriptRoot\lib\AndroidWorld.ps1"
# The watchdog of long device runs (scripts\lib\Watchdog.ps1) runs this script's work in a child process and watches it.
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial (Get-BenchmarkSerial) -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
if ($FrozenDate -and $Command -ne 'probe') { throw '-FrozenDate is a probe''s.' }
if (-not $LockFolder) { $LockFolder = Join-Path (Get-RepositoryRoot) '.superpowers\sdd' }
Use-KestrelToolchain
$took = Enter-BenchmarkLock -Folder $LockFolder -LockHeld:$LockHeld
try {
    $serial = Start-KestrelEmulator -AvdName (Get-BenchmarkAvd).Name -Window $false
    Assert-TestDevice -Serial $serial -Needs benchmark
    Assert-EmulatorHealthy -Serial $serial
    $guard = Start-DeviceDataGuard -Serial $serial
    $failure = $null
    try {
        switch ($Command) {
            'profile' { Invoke-BenchmarkProfile -Serial $serial | Out-Null }
            'probe' {
                $arguments = @('androidworld', 'probe', '--device', $serial)
                if ($FrozenDate) { $arguments += '--frozen-date' }
                & (Join-Path $PSScriptRoot 'eval.ps1') @arguments
                if ($LASTEXITCODE -ne 0) { throw "scripts\eval.ps1 androidworld probe ended with exit code $LASTEXITCODE." }
            }
        }
    } catch {
        $failure = $_
    }
    $changes = @(Complete-DeviceDataGuard -Guard $guard -Serial $serial -During "androidworld.ps1 -Command $Command")
    foreach ($change in $changes) { Write-Host $change -ForegroundColor Red }
    if ($failure) { throw $failure }
    if ($changes.Count -gt 0) { exit 1 }
} finally {
    if ($took) { Exit-AvdLock -AvdName (Get-BenchmarkAvd).Name -Folder $LockFolder }
}
