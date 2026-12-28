# Saves what the screen of the test AVD on -Serial shows into -Folder on this computer: -Name.png, its screenshot, and,
# unless -NoTree, -Name.xml, its accessibility tree (Save-DeviceScreen in scripts\lib\DeviceScreen.ps1). It reads both
# through adb's output, so it writes no file on the device. On the A71, -Folder is a single run under the session's
# files\a71-raw. Only the scrubbed XML at -Out survives the run.
# An investigation reads a test AVD's screen with this script, never with a 'screencap' or 'uiautomator dump' of its own
# into a file of the device (AGENTS.md). The screen of kestrel-api37 can show the owner's data: keep the files out of
# the repository and out of every report.
# -Structure returns the screen's structure without any text; with -Packages, the nodes of those packages also name
# their class and their own or Android's view id (Get-DeviceStructure), from which an allowlist of the scrubber is made.
# For Samsung's dialer, CallName and DeleteName mark the fixed button names even on disabled nodes, without printing text.
# Example: scripts\screen.ps1 -Serial emulator-5554 -Folder <session folder>\screens -Name clock-list
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [Parameter(Mandatory = $true, ParameterSetName = 'Save')][string]$Folder,
    [Parameter(Mandatory = $true, ParameterSetName = 'Structure')][switch]$Structure,
    [Parameter(Mandatory = $true, ParameterSetName = 'Clock')][ref]$ClockWindow,
    [Parameter(Mandatory = $true, ParameterSetName = 'Evaluation')][int]$ClockReader,
    [string]$Name = 'screen',
    [switch]$NoTree,
    [string]$Allowlist,
    [string]$Marker,
    [string]$Related,
    [ValidateSet('today', 'tomorrow')][string]$RingDay,
    [string]$Out,
    [string[]]$Packages = @()
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\DeviceScreen.ps1"
Use-KestrelToolchain
Assert-TestDevice -Serial $Serial -Needs clean
Assert-CleanAvd -Serial $Serial
if ($Structure) { return Get-DeviceStructure -Serial $Serial -Packages $Packages }
if ($PSCmdlet.ParameterSetName -in 'Clock','Evaluation') {
    if ($PSCmdlet.ParameterSetName -eq 'Evaluation') { Assert-ClockReader $ClockReader }
    if (-not $KestrelTestDevices[$Serial].A71 -or -not (Test-WatchedRun)) { throw 'Clock windows require a watched A71 run.' }
    try { $tree = [xml](Read-DeviceTree $Serial) } catch { throw 'Cannot read the clock window.' }
    if ($tree.DocumentElement.SelectSingleNode('node').GetAttribute('package') -cne 'com.sec.android.app.clockpackage') {
        throw 'Samsung Clock is not the current screen.'
    }
    if ($PSCmdlet.ParameterSetName -eq 'Evaluation') {
        if ($Marker) {
            . "$PSScriptRoot\lib\ClockScreens.ps1"
            $others = @($Related -split ',' | Where-Object { $_ -and $_ -cne $Marker })
            Save-ClockFixture $tree $Marker $Name (Join-Path $PSScriptRoot "..\build\clock-recordings\$Marker") $RingDay $others
        }
        $bytes = [Text.Encoding]::UTF8.GetBytes($tree.OuterXml)
        [Console]::OpenStandardOutput().Write($bytes, 0, $bytes.Length)
    } else { $ClockWindow.Value = $tree }
    return
}
if ($KestrelTestDevices[$Serial].A71) {
    if (-not (Test-WatchedRun)) {
        exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial $Serial -RawFolder $Folder)
    }
    Invoke-RawRecording -Folder $Folder -Record {
        $null = Save-DeviceScreen -Serial $Serial -Folder $Folder -Name $Name -NoTree:$NoTree
        if ($Allowlist) {
            ConvertTo-Fixture -Path (Join-Path $Folder "$Name.xml") -Marker $Marker -Allowlist $Allowlist -Out $Out
        }
    }
    return
}
Save-DeviceScreen -Serial $Serial -Folder $Folder -Name $Name -NoTree:$NoTree
