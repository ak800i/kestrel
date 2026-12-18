# Saves what the screen of the test AVD on -Serial shows into -Folder on this computer: -Name.png, its screenshot, and,
# unless -NoTree, -Name.xml, its accessibility tree (Save-DeviceScreen in scripts\lib\DeviceScreen.ps1). It reads both
# through adb's output, so it writes no file on the device, and reads only the test AVDs of scripts\lib\test-avds.json.
# An investigation reads a test AVD's screen with this script, never with a 'screencap' or 'uiautomator dump' of its own
# into a file of the device (AGENTS.md). The screen of kestrel-api37 can show the owner's data: keep the files out of
# the repository and out of every report.
# Example: scripts\screen.ps1 -Serial emulator-5554 -Folder <session folder>\screens -Name clock-list
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [Parameter(Mandatory = $true)][string]$Folder,
    [string]$Name = 'screen',
    [switch]$NoTree
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\DeviceScreen.ps1"
Use-KestrelToolchain
Save-DeviceScreen -Serial $Serial -Folder $Folder -Name $Name -NoTree:$NoTree
