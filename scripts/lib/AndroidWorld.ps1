# The PowerShell side of plan 9B, Kestrel on Google's AndroidWorld: the benchmark AVD kestrel-aw's serial, the owner's
# one step there, his Copilot sign-in (scripts\androidworld.ps1 -Command profile), and the live probes (-Command probe). Dot-source it after
# scripts\lib\Kestrel.ps1, scripts\lib\Session.ps1 and scripts\lib\DeviceGuard.ps1.

# kestrel-aw's serial, emulator-<its fixed console port> (scripts\lib\test-avds.json).
function Get-BenchmarkSerial {
    $avd = Get-BenchmarkAvd
    if (-not $avd -or -not $avd.Port) { throw "$TestAvdsFile registers no benchmark AVD with a fixed port." }
    "emulator-$($avd.Port)"
}

# Whether Kestrel's profiles on the benchmark AVD (Get-KestrelProfiles) have a Copilot profile with its credential as
# their default, which every live probe and trial needs.
function Test-BenchmarkProfile($Profiles) {
    [bool]($Profiles -and $Profiles.Profile -ceq 'copilot' -and $Profiles.Credential -ceq 'present')
}

# The owner's one step of plan 9B (Task 3): his Copilot sign-in in Kestrel on kestrel-aw, which only his hands may do.
# It reads Kestrel's profiles first and asks nothing when the default is a Copilot profile with its credential. Else it
# puts the device's automatic time back on (AndroidWorld turns it off, and a sign-in needs the true time), restarts the
# AVD with its window (Restart-KestrelEmulator), installs Kestrel when it is missing (Install-BenchmarkKestrel), asks the owner once (Read-OwnerAnswer) to sign in to Copilot in Kestrel's
# Providers page and to make that profile the default, reads the profiles again, and restarts the AVD without its window,
# also when he did not finish. Returns the profiles; throws when there is still no Copilot profile with its credential.
# It never signs anything in or out itself, and records the profile's ID only.
function Invoke-BenchmarkProfile([string]$Serial) {
    $profiles = Get-KestrelProfiles -Serial $Serial
    if (Test-BenchmarkProfile $profiles) {
        Write-Host "Kestrel on $Serial has its Copilot profile as the default, with its credential (id=$($profiles.Id)); nothing to ask."
        return $profiles
    }
    Invoke-SettingsCommand -Serial $Serial -Command 'settings put global auto_time 1' | Out-Null
    Install-BenchmarkKestrel -Serial $Serial
    $problem = Restart-KestrelEmulator -Serial $Serial -Window $true
    if ($problem) { throw "kestrel-aw could not start with its window for the owner's sign-in: $problem." }
    try {
        Read-OwnerAnswer "On kestrel-aw's window, open Kestrel, Settings > Providers, sign in to GitHub Copilot and make that profile the default. Press Enter when it is done" | Out-Null
        $profiles = Get-KestrelProfiles -Serial $Serial
    } finally {
        $closed = Restart-KestrelEmulator -Serial $Serial -Window $false
        if ($closed) { Write-Warning "kestrel-aw did not start again without its window: $closed. Close it with scripts\stop-emulator.ps1 -Serial $Serial and start it with scripts\start-emulator.ps1 -Avd kestrel-aw." }
    }
    if (-not (Test-BenchmarkProfile $profiles)) {
        throw "Kestrel on $Serial still has no Copilot profile with its credential as the default (profile=$($profiles.Profile) credential=$($profiles.Credential))."
    }
    Write-Host "Kestrel on $Serial has its Copilot profile as the default (id=$($profiles.Id))."
    $profiles
}

# Installs Kestrel on the benchmark AVD through scripts\install.ps1 when it is not installed there, so that the owner's
# sign-in finds it; an installed Kestrel stays as it is.
function Install-BenchmarkKestrel([string]$Serial) {
    if (@(Invoke-SettingsCommand -Serial $Serial -Command 'pm path dev.kestrel || true') -match '^package:') { return }
    Write-Host "Kestrel is not installed on $Serial; installing it with scripts\install.ps1."
    & (Join-Path $PSScriptRoot '..\install.ps1') -Serial $Serial
    if ($LASTEXITCODE -ne 0) { throw "scripts\install.ps1 -Serial $Serial ended with exit code $LASTEXITCODE." }
}

# The lock of kestrel-aw for a command of scripts\androidworld.ps1: taken in $Folder for the command and given back after
# it (Enter-AvdLock), or, with -LockHeld, checked to be held by the caller. Returns whether this call took it, so that
# the caller gives back only what it took; throws when another task holds it, or -LockHeld names no lock.
function Enter-BenchmarkLock([string]$Folder, [switch]$LockHeld) {
    $name = (Get-BenchmarkAvd).Name
    if ($LockHeld) {
        if (-not (Test-AvdLockHeld -AvdName $name -Folder $Folder)) { throw "-LockHeld says that the caller holds the lock of $name, but $(Format-AvdLockNames $name) does not exist in $Folder." }
        return $false
    }
    if (-not (Enter-AvdLock -AvdName $name -Folder $Folder -Owner 'androidworld.ps1')) {
        throw "Another task holds the lock of $name ($(Format-AvdLockNames $name)); wait for it to end."
    }
    $true
}

# Plan 9B, decision 27, B2: the folder of a live probe, eval-results\androidworld-probe-<stamp> (git-ignored), with its
# minimal manifest, which :tools:eval's open reads and holds the installed Kestrel to: the commit of this worktree and the
# SHA-256 of the debug APK that scripts\install.ps1 built from it, configuration (a) in a benchmark session (full-auto,
# screenshots of all apps, test mode off, the data tools on), the profile's own model, and the limits of decision 23.
# Returns the folder.
function New-BenchmarkProbeFolder([string]$Root, [string]$Stamp) {
    $apk = Join-Path $Root 'app\build\outputs\apk\debug\app-debug.apk'
    if (-not (Test-Path -LiteralPath $apk)) { throw "$apk does not exist; install this worktree's build with scripts\install.ps1 -Serial $(Get-BenchmarkSerial) first." }
    $commit = (& git -C $Root rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $commit -notmatch '^[0-9a-f]{40}$') { throw "git rev-parse HEAD failed in $Root." }
    $folder = Join-Path $Root "eval-results\androidworld-probe-$Stamp"
    New-Item -ItemType Directory -Path $folder -Force | Out-Null
    $manifest = [ordered]@{
        kind = 'probe'
        kestrel = [ordered]@{
            commit = $commit
            apkSha256 = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
            configuration = 'a'
            model = $null
            overrides = [ordered]@{ mode = 'full-auto'; screenshots = 'all'; testMode = 'off'; dataTools = 'on' }
            limits = [ordered]@{ minutes = 60; credits = 'none' }
        }
    }
    [IO.File]::WriteAllText((Join-Path $folder 'manifest.json'), ($manifest | ConvertTo-Json -Depth 5) + "`n")
    $folder
}

# Runs scripts\eval.ps1 with the arguments and throws when it does not end with 0.
function Invoke-BenchmarkEval([string[]]$Arguments) {
    & (Join-Path $PSScriptRoot '..\eval.ps1') @Arguments
    if ($LASTEXITCODE -ne 0) { throw "scripts\eval.ps1 $($Arguments[0..1] -join ' ') ended with exit code $LASTEXITCODE." }
}

# Plan 9B, decision 27, B3: one live probe in a folder of its own (New-BenchmarkProbeFolder), inside its own capture:
# androidworld open (which starts the capture and the probe's benchmark session), probe, with -FrozenDate under
# AndroidWorld's clock, then close with the end of the session, however the probe ended, and the egress check of the
# capture, whose other UIDs are recorded, not judged, before the benchmark's allowlist exists. Returns the folder.
function Invoke-BenchmarkProbe([string]$Root, [string]$Serial, [switch]$FrozenDate) {
    $folder = New-BenchmarkProbeFolder -Root $Root -Stamp (Get-Date -Format 'yyyyMMdd-HHmmss')
    Write-Host "The probe's folder is $folder."
    Invoke-BenchmarkEval @('androidworld', 'open', '--device', $Serial, '--trial', $folder)
    try {
        $probe = @('androidworld', 'probe', '--device', $Serial, '--trial', $folder)
        if ($FrozenDate) { $probe += '--frozen-date' }
        Invoke-BenchmarkEval $probe
    } finally {
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder, '--end-trial')
    }
    Invoke-BenchmarkEval @('androidworld', 'egress-check', '--device', $Serial, '--trial', $folder)
    $folder
}
