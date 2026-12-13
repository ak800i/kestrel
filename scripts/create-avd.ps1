# Installs the Android 17 system image and creates the test AVD -Name: kestrel-api37 by default (design spec, section 6),
# or its twin kestrel-api37b, which runs clean suites beside it (docs\testing.md, the test AVDs). It makes only the shared
# test AVDs of scripts\lib\test-avds.json, each from the same system image, device profile and settings, and refuses any
# other name, the disposable kestrel-release-test too, which scripts\upgrade-test.ps1 makes itself.
# The image needs emulator 37.2.11 or newer. The owner approved one update of the shared emulator package
# (35.3.11 to 37.2.13) on 12 November 2026, so this script installs only what is missing or too old and
# never upgrades a package that already works. Other AVDs, such as zoran, are never changed. It writes the AVD's settings
# (Get-KestrelAvdSettings in scripts\lib\Kestrel.ps1, such as its 6 CPUs) into its config.ini also when the AVD exists
# already; a running AVD takes them at its next start. It signs nothing in: a new AVD has no Google account, and only the
# owner adds his to kestrel-api37.
# For a clean AVD it then sets up its apps as on kestrel-api37 apart from the owner's account, and checks them
# (Initialize-CleanAvdApps in scripts\lib\CleanAvdApps.ps1): it reports whether Chrome's first run is finished and, when
# it is not, finishes it signed out, with the AVD's clean check before and after. Each step does only what is missing, so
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
Assert-DeviceHost -Operation 'scripts/create-avd.ps1'
Use-KestrelToolchain
# sdkmanager and avdmanager run on the build's JDK.
Use-KestrelJdk

if (-not $Name) { $Name = (Get-OwnerAvd).Name }
if (-not (Get-SharedTestAvd -Name $Name)) {
    throw "$Name is not a test AVD that this script makes; use one of: $(@(Get-SharedTestAvds | ForEach-Object { $_.Name }) -join ', ')."
}
$tools = Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin'

$missing = @()
if (-not (Test-Path (Get-KestrelAvdImageFolder))) { $missing += $KestrelAvdImage }
if (-not (Test-Path (Join-Path $env:ANDROID_HOME 'platforms\android-37.0'))) { $missing += 'platforms;android-37.0' }
$emulatorProperties = Join-Path $env:ANDROID_HOME 'emulator\source.properties'
$emulatorRevision = if (Test-Path $emulatorProperties) { Select-String -Path $emulatorProperties -Pattern '^Pkg\.Revision=(.+)$' }
if (-not $emulatorRevision -or [version]$emulatorRevision.Matches[0].Groups[1].Value -lt [version]'37.2.11') { $missing += 'emulator' }
if ($missing) {
    & "$tools\sdkmanager.bat" --install @missing
    if ($LASTEXITCODE -ne 0) { throw 'sdkmanager failed' }
} else {
    Write-Host 'The system image, the platform and the emulator are already installed.'
}

$avdHome = Get-AvdHome
$avdDir = Join-Path $avdHome "$name.avd"
$config = Join-Path $avdDir 'config.ini'
$new = -not (Test-Path $avdDir)
if ($new) {
    New-KestrelImageAvd -Name $name -Extra '--sdcard', '512M'
} else {
    Write-Host "$name already exists in $avdHome"
}
$settings = Get-KestrelAvdSettings -New:$new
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

$avds = & (Join-Path $env:ANDROID_HOME 'emulator\emulator.exe') -list-avds
Write-Host "AVDs: $($avds -join ', ')"
if ($avds -notcontains $name) { throw "$name is missing from the AVD list" }
if ((Get-SharedTestAvd -Name $name).Role -ceq 'clean') {
    Initialize-CleanAvdApps -AvdName $name -LockFolder (Join-Path $PSScriptRoot '..\.superpowers\sdd') -LockHeld:$LockHeld
}
