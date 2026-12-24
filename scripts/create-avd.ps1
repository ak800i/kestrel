# Installs the system image of the test AVD -Name and creates it: kestrel-api37 by default (design spec, section 6), its
# twin kestrel-api37b, which runs clean suites beside it, or the benchmark AVD kestrel-aw, on which alone AndroidWorld
# runs (docs\testing.md, the test AVDs). It makes only the shared test AVDs of scripts\lib\test-avds.json, each from its
# system image, device profile and hardware there (kestrel-aw from its own Android 13 Google APIs image, the Pixel 6
# profile and no microphone input), and refuses any other name, the disposable kestrel-release-test too, which
# scripts\upgrade-test.ps1 makes itself. It installs a missing system image and its platform with sdkmanager.
# It installs the registry's one emulator revision from its pinned archive when the SDK holds another or none
# (Install-KestrelEmulator in scripts\lib\TestAvds.ps1, which refuses while an emulator runs); every emulator start checks it.
# Other AVDs, such as zoran, are never changed. It writes the AVD's settings
# (Get-KestrelAvdSettings in scripts\lib\Kestrel.ps1, such as its 6 CPUs) into its config.ini also when the AVD exists
# already; a running AVD takes them at its next start. It signs nothing in: a new AVD has no Google account, and only the
# owner adds his to kestrel-api37. For kestrel-aw it sets up nothing else: no apps, no account and no profile, which only
# the owner signs in there (plan 9B, Task 3). A clone of the registry (cloneOf: kestrel-aw2 and kestrel-aw3, more benchmark
# AVDs for runs side by side) is not made from its image: while neither AVD runs, it copies its source's disk with
# AndroidWorld's setup, Kestrel and its profile (Copy-TestAvd in scripts\lib\TestAvds.ps1), holding both AVDs' locks.
# For a clean AVD it then sets up its apps as on kestrel-api37 apart from the owner's account, and checks them
# (Initialize-CleanAvdApps in scripts\lib\CleanAvdApps.ps1): it reports whether Chrome's first run is finished and, when
# it is not, finishes it signed out. The same setup verifies and selects the pinned F-Droid calendar, leaving the
# provider in place, with the AVD's clean check before and after. Each step does only what is missing, so
# the script can run again on an AVD that exists. It starts the AVD for that when it does not run, and closes it again
# with scripts\stop-emulator.ps1's close afterwards. It does this inside the AVD's lock (AGENTS.md), which it takes itself
# and gives back, and refuses while another task holds it; -LockHeld says that the caller holds it, which it checks.
# Example: scripts\create-avd.ps1 -Name kestrel-api37b
param([string]$Name, [switch]$LockHeld)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\Picker.ps1"
. "$PSScriptRoot\lib\CleanAvdApps.ps1"
Use-KestrelToolchain
# sdkmanager and avdmanager run on the build's JDK.
Use-KestrelJdk

if (-not $Name) { $Name = (Get-OwnerAvd).Name }
$avd = Get-SharedTestAvd -Name $Name
if (-not $avd) {
    throw "$Name is not a test AVD that this script makes; use one of: $(@(Get-SharedTestAvds | ForEach-Object { $_.Name }) -join ', ')."
}
$tools = Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin'

$missing = @()
if (-not (Test-Path (Get-KestrelAvdImageFolder -Avd $avd))) { $missing += $avd.Image }
$platform = 'platforms;' + ($avd.Image -split ';')[1]
if (-not (Test-Path (Join-Path $env:ANDROID_HOME ($platform -replace ';', '/')))) { $missing += $platform }
if ($missing) {
    & (Join-Path $tools (Get-HostProgramName sdkmanager '.bat')) --install @missing
    if ($LASTEXITCODE -ne 0) { throw 'sdkmanager failed' }
} else {
    Write-Host 'The system image and the platform are already installed.'
}
Install-KestrelEmulator -SdkRoot $env:ANDROID_HOME

$avdHome = Get-AvdHome
$avdDir = Join-Path $avdHome "$name.avd"
$config = Join-Path $avdDir 'config.ini'
$new = -not (Test-Path $avdDir)
if ($new -and $avd.CloneOf) {
    # A clone copies its source's disk while nobody uses either AVD: it holds both locks for the copy.
    $lockFolder = Get-LockFolder
    $held = @()
    try {
        foreach ($locked in $avd.CloneOf, $name) {
            if (-not (Enter-AvdLock -AvdName $locked -Folder $lockFolder -Owner 'create-avd.ps1')) { throw "Another task holds the lock of $locked ($(Format-AvdLockNames $locked)); wait for it to end." }
            $held += $locked
        }
        Copy-TestAvd -Avd $avd -AvdHome $avdHome
    } finally {
        foreach ($locked in $held) { Exit-AvdLock -AvdName $locked -Folder $lockFolder }
    }
    $new = $false
} elseif ($new) {
    New-KestrelImageAvd -Avd $avd -Extra '--sdcard', $avd.Hardware['sdCard']
} else {
    Write-Host "$name already exists in $avdHome"
}
$settings = Get-KestrelAvdSettings -Avd $avd -New:$new
$before = @(Get-Content $config)
$after = @(Set-AvdConfigLines -Lines $before -Settings $settings)
$described = ($settings.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ', '
if (($before -join "`n") -cne ($after -join "`n")) {
    Set-Content -Path $config -Value $after -Encoding ascii
    Write-Host "Set $described in $config."
    $serial = Find-EmulatorSerial $name
    if ($serial) { Write-Warning "$name runs; it takes the settings at its next start. Cold-boot it with scripts\cold-boot.ps1 -Serial $serial." }
} else {
    Write-Host "$config already has $described."
}

$avds = & (Join-Path $env:ANDROID_HOME "emulator/$(Get-HostProgramName emulator)") -list-avds
Write-Host "AVDs: $($avds -join ', ')"
if ($avds -notcontains $name) { throw "$name is missing from the AVD list" }
if ((Get-SharedTestAvd -Name $name).Role -ceq 'clean') {
    Initialize-CleanAvdApps -AvdName $name -LockFolder (Get-LockFolder) -LockHeld:$LockHeld
}
