# Starts the test AVD -Avd (kestrel-api37 by default, or its twin kestrel-api37b) if it is not running, waits until Android
# has booted and prints its adb serial. It starts only the shared test AVDs of scripts\lib\test-avds.json, each on its
# fixed console port when the registry gives one (kestrel-api37b's emulator-5560), and refuses any other AVD, zoran too.
# When another emulator runs, it starts the AVD only when this computer has room for both (Assert-EmulatorCapacity in
# scripts\lib\EmulatorCapacity.ps1), and refuses with the numbers otherwise. Every start on this computer takes the lock
# of the emulator starts first and holds it until Android has booted (Use-EmulatorStartLock), so the starts and their
# readings of the room run one after the other. Start-KestrelEmulator in scripts\lib\Kestrel.ps1 does the work.
# The emulator keeps running after this script ends: it starts outside the process tree and job of the shell that runs
# the script (Start-EmulatorProcess in scripts\lib\Kestrel.ps1), so that stopping a hung command, or that shell, never
# closes it without the sync of scripts\stop-emulator.ps1.
# Every start is a cold start: Android starts afresh, never from the emulator's Quick Boot snapshot, and the emulator
# saves no snapshot when it closes ($TestAvdColdStartOptions in scripts\lib\Kestrel.ps1 says why).
# scripts\cold-boot.ps1 restarts a running test AVD, with the owner's data, or a clean AVD's lack of it, checked around
# the boot. Close a test AVD with scripts\stop-emulator.ps1, which lets Android write its disk first, so that a cold boot
# does not lose what was installed last.
# The emulator runs without a window (-no-window), because only its window links Android's clipboard to Windows'
# clipboard. The window does so while the emulator's setting "Enable clipboard sharing" is on, and that setting is one
# for every AVD of this Windows user (zoran too); the emulator has no command-line option, feature or AVD setting for it.
# Android's side of the link sends each clip to Windows on a thread of its own, and the window sends Windows' clip back,
# so an older clip can replace a newer one a moment later (ClipboardHookTest failed so in plan 7E's Task 8), and every
# clip of the tests would also replace the owner's Windows clipboard. -Window starts the emulator with its window, for a
# plan step in which the owner works in it; close it afterwards and start it again without -Window. When the AVD already
# runs, the script warns if it runs otherwise than asked: its console tells the window type ('avd windowtype').
# -Gpu sets how the emulator renders, one of the modes of $EmulatorGpuModes in scripts\lib\Kestrel.ps1, by default
# $KestrelEmulatorGpu there, which says why that mode is the default. When the AVD already runs, the script warns
# if it renders otherwise than asked: its qemu process's command line tells the mode.
param([string]$Avd, [switch]$Window, [string]$Gpu)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
Assert-DeviceHost -Operation 'scripts/start-emulator.ps1'
Use-KestrelToolchain
if (-not $Gpu) { $Gpu = $KestrelEmulatorGpu }
if (-not $Avd) { $Avd = (Get-OwnerAvd).Name }
Write-Output (Start-KestrelEmulator -AvdName $Avd -Window $Window.IsPresent -Gpu $Gpu)
