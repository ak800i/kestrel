# Cold-boots the test AVD on -Serial, kestrel-api37 or its clean twin kestrel-api37b, without a window, and checks around
# the boot that the owner's Google accounts and Kestrel's profiles on kestrel-api37 are as before, or that kestrel-api37b
# still holds no Google account and no Copilot profile (Invoke-KestrelColdBoot in scripts\lib\DeviceGuard.ps1). Every
# start of a test AVD is a cold start (scripts\start-emulator.ps1, $TestAvdColdStartOptions in scripts\lib\Kestrel.ps1),
# so this script is the way to restart one that runs, closed cleanly and with those checks around the boot. Run it
# before each long device suite: an emulator degrades under long test activity, the gates refuse to start on it then
# (Get-EmulatorHealthRefusal), and only a cold boot brings it back. After the boot it waits until the emulator passes the
# gates' health check, for at most 5 minutes, so that a gate started after it accepts the emulator. It refuses every
# other device, and refuses on kestrel-api37 to boot when Kestrel's profiles cannot be read first, because it could then
# not check that the default profile keeps its ID and its credential; for an emulator that does not answer, close it as
# docs\testing.md says ("The emulator"). It ends with an error that names the reason when a step fails, the
# owner's data changed, a clean AVD holds a Google account or a Copilot profile, or the emulator stayed unhealthy.
# -Gpu sets how the emulator renders after the boot, as scripts\start-emulator.ps1's -Gpu does, by default the mode that
# start-emulator.ps1 uses ($KestrelEmulatorGpu in scripts\lib\Kestrel.ps1).
# Example: scripts\cold-boot.ps1 -Serial emulator-5554
param([Parameter(Mandatory = $true)][string]$Serial, [string]$Gpu)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
Use-KestrelToolchain
if (-not $Gpu) { $Gpu = $KestrelEmulatorGpu }
$boot = @{ Serial = $Serial; Gpu = $Gpu }
Invoke-JobLock gradle { Invoke-KestrelColdBoot @boot }
