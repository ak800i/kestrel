# Installs the Android 17 system image and creates the kestrel-api37 emulator (design spec, section 6).
# The image needs emulator 37.2.11 or newer. The owner approved one update of the shared emulator package
# (35.3.11 to 37.2.13) on 12 November 2026, so this script installs only what is missing or too old and
# never upgrades a package that already works. Other AVDs, such as zoran, are never changed. It writes kestrel-api37's
# settings (Get-KestrelAvdSettings in scripts\lib\Kestrel.ps1, such as its 6 CPUs) into its config.ini also when the
# AVD exists already; a running kestrel-api37 takes them at its next start.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
Use-KestrelToolchain

$name = 'kestrel-api37'
$image = 'system-images;android-37.0;google_apis_playstore;x86_64'
$tools = Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin'

$missing = @()
if (-not (Test-Path (Join-Path $env:ANDROID_HOME 'system-images\android-37.0\google_apis_playstore\x86_64'))) { $missing += $image }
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
    'no' | & "$tools\avdmanager.bat" create avd --name $name --package $image --device pixel_8 --sdcard 512M
    if ($LASTEXITCODE -ne 0) { throw 'avdmanager failed' }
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
