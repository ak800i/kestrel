# Builds the debug APK and installs it with adb install -r (design spec, sections 13.6 and 15), and then runs sync in
# Android, so that the install is on the device's disk before the script ends (Install-DeviceApk in
# scripts\lib\Kestrel.ps1).
# It builds the repository that it belongs to, whatever the current folder is (Invoke-RepositoryGradle in
# scripts\lib\Repository.ps1).
# The same Gradle call runs the privacy audit (section 13.2), so nothing is installed when the audit fails.
# Before it installs Kestrel, it compares the database version that the APK carries with that of the Kestrel on the
# device, and refuses an older one, which could not open the device's database (Install-KestrelApk in
# scripts\lib\DeviceGuard.ps1). When the installed Kestrel's version is unknown, because its APK is from before the
# version became an asset and was built with changes that nobody had committed, or is a release build from then, the
# script refuses too; only the operator, who knows which build that is, may state its version with
# -InstalledDatabaseVersion.
# On kestrel-api37 it refuses, before it builds anything, while the installed Kestrel answers that the owner has a folder or
# that his folder setting cannot be read; when that Kestrel cannot tell, it warns and installs (Assert-InstallOwnerFolder).
# On kestrel-api37 it first reads, from the installed APK's assets and without starting it, whether that build reads the
# owner's old routines strictly (Get-InstalledBuildTraits; plan 8F). Over a build that reads them with repairs, whose
# every start can delete a damaged row of his, it starts nothing of it: it makes no content call and no 'am' command
# before the install, skips the folder check with its reason, refuses to install when Kestrel's process changed between
# the build's start and the install, and runs the folder check, provider-standin and owner-check against the new build
# right after the install, with exit code 1 when one fails (Start-InstallHandover, Complete-InstallHandover). It refuses
# before anything when the installed APK cannot be read.
# On a clean test AVD, such as kestrel-api37b, it refuses, before it builds anything, when the AVD holds a Google account or
# a Copilot profile of Kestrel's (Assert-CleanAvd), which it never does (docs\testing.md, the test AVDs).
# Installing with adb avoids Android's restricted-settings block for accessibility services.
# -TestApp builds and installs the fixture app dev.kestrel.testapp instead, which the A71 sessions' automatic checks use
# (plan 4D); the session that installs it also uninstalls it.
# -Release builds the release APK instead, signed with this computer's debug key (Get-DebugSigningEnvironment), and
# installs it over the debug build, which keeps Kestrel's data. It has no test hooks, so put the debug build back with
# this script afterwards. Only the release workflow signs with the release key (section 17).
# Example: scripts\install.ps1 -Serial emulator-5554
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    # Only for the owner's decision to start daily use on the Galaxy S23+.
    [switch]$AllowDailyPhone,
    [switch]$TestApp,
    [switch]$Release,
    [Nullable[int]]$InstalledDatabaseVersion
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
Use-KestrelToolchain
# An install needs none of the owner's data, so it goes onto every test AVD; a clean AVD must be clean first.
Assert-TestDevice -Serial $Serial -AllowDailyPhone:$AllowDailyPhone -Needs clean
Assert-CleanAvd -Serial $Serial
# Plan 8F: over a build that reads the owner's old routines with repairs, nothing may start it (Start-InstallHandover).
$handover = Start-InstallHandover -Serial $Serial -TestApp:$TestApp -Release:$Release
# Plan 8D: on kestrel-api37, no install while the owner has a folder there (Assert-InstallOwnerFolder says the exact rule);
# in a handover the check runs against the new build after the install.
if (-not $handover) { Assert-InstallOwnerFolder -Serial $Serial }
$root = Get-RepositoryRoot
if ($TestApp) {
    if ($null -ne $InstalledDatabaseVersion) { throw '-InstalledDatabaseVersion is for an install of Kestrel, not of the fixture app.' }
    Invoke-RepositoryGradle @(':testapp:assembleDebug')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    exit (Install-DeviceApk -Serial $Serial -Path (Join-Path $root 'testapp\build\outputs\apk\debug\testapp-debug.apk'))
}
if ($Release) {
    $signing = Get-DebugSigningEnvironment
    $before = @{}
    foreach ($name in $signing.Keys) { $before[$name] = [Environment]::GetEnvironmentVariable($name) }
    try {
        foreach ($name in $signing.Keys) { Set-Item -Path "env:$name" -Value $signing[$name] }
        Invoke-RepositoryGradle @(':app:assembleRelease', 'kestrelAudit')
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    } finally {
        # A script runs in its caller's process, so the caller's window gets its own values back.
        foreach ($name in $signing.Keys) { [Environment]::SetEnvironmentVariable($name, $before[$name]) }
    }
    $apk = Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
} else {
    Invoke-RepositoryGradle @(':app:assembleDebug', 'kestrelAudit')
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
}
if ($handover) { exit (Complete-InstallHandover -Serial $Serial -Path $apk -Handover $handover -StatedInstalledVersion $InstalledDatabaseVersion) }
exit (Install-KestrelApk -Serial $Serial -Path $apk -StatedInstalledVersion $InstalledDatabaseVersion)
