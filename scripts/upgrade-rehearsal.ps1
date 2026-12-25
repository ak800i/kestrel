# Makes the APKs of a rehearsal of the upgrade test (docs\release-checklist.md, "Before the steps"; plan R3), before the
# release candidate exists: the previous release's published APK, checked against its published hash and signed again
# with this computer's debug key; the release build of this worktree, signed with the same key; and the fixture app
# (:testapp). It then prints the command of scripts\upgrade-test.ps1 that runs the rehearsal with them (-Signer Debug).
# It uses no device, and builds through scripts\gradle.ps1. The files go to eval-results\upgrade-rehearsal\ (git
# ignores eval-results\), which it makes new; delete the folder after the rehearsal.
# Example: scripts\upgrade-rehearsal.ps1 -Previous 1.1.0
#Requires -Version 7.3
param(
    [Parameter(Mandatory = $true)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$Previous
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\UpgradeTest.ps1"
Use-KestrelToolchain
# apksigner and keytool run on the build's JDK.
Use-KestrelJdk
$root = Get-RepositoryRoot
$folder = Join-Path $root 'eval-results\upgrade-rehearsal'
if (Test-Path -LiteralPath $folder) { Remove-Item -LiteralPath $folder -Recurse -Force }
New-Item -ItemType Directory -Path $folder | Out-Null

$published = Join-Path $folder "kestrel-$Previous.apk"
gh release download "v$Previous" --repo ak800i/kestrel --dir $folder --pattern "kestrel-$Previous.apk" --pattern "kestrel-$Previous.apk.sha256"
if ($LASTEXITCODE -ne 0) { throw "gh could not download the release v$Previous." }
if (-not (Test-ApkHash -Apk $published -HashFile "$published.sha256")) { throw "kestrel-$Previous.apk does not have the hash that its release publishes." }
$from = Join-Path $folder "kestrel-$Previous-debug-signed.apk"
New-DebugSignedCopy -Apk $published -Destination $from

Invoke-WithEnvironment (Get-DebugSigningEnvironment) { & "$PSScriptRoot\gradle.ps1" ':app:assembleRelease' ':testapp:assembleDebug' }
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$to = Join-Path $folder 'kestrel-rehearsal.apk'
Copy-Item -LiteralPath (Join-Path $root 'app\build\outputs\apk\release\app-release.apk') -Destination $to
$fixture = Join-Path $folder 'testapp-debug.apk'
Copy-Item -LiteralPath (Join-Path $root 'testapp\build\outputs\apk\debug\testapp-debug.apk') -Destination $fixture
"from: $from"
"to: $to"
"fixture app: $fixture"
"rehearsal: scripts\upgrade-test.ps1 -From '$from' -To '$to' -FixtureApp '$fixture' -Signer Debug"
