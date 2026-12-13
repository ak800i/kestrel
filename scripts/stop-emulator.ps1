# Closes the test AVD on -Serial, such as kestrel-api37 or kestrel-api37b, after Android has written what it holds in its
# memory to the emulator's disk (Stop-KestrelEmulator in scripts\lib\Kestrel.ps1: 'adb shell sync', then 'adb emu kill',
# and the wait until its qemu process has ended and adb lists its serial no more, so that the AVD can start again on its
# port at once). Close a test AVD with this script, not with 'adb emu kill' alone, which
# can lose the last install or the owner's data at the next cold boot. It refuses every other emulator, zoran too, and
# leaves the AVD open when the sync fails or does not return. Its error then gives the one exception, an emulator that
# does not answer 'adb shell', which the controller closes itself with 'emu kill' alone, and what to check after it
# (Get-UnansweredEmulatorAdvice, as docs\testing.md and AGENTS.md give it). It
# ends with an error that names the reason when a step fails.
# Example: scripts\stop-emulator.ps1 -Serial emulator-5554
param([Parameter(Mandatory = $true)][string]$Serial)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
Assert-DeviceHost -Operation 'scripts/stop-emulator.ps1'
Use-KestrelToolchain
$problem = Stop-KestrelEmulator -Serial $Serial
if ($problem) { throw "The emulator on $Serial was not closed cleanly: $problem." }
Write-Output "The test AVD on $Serial was closed after Android wrote its disk."
