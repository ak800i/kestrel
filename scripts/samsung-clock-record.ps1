# Records Samsung Clock's screens on the Galaxy A71 for plan 9C, read only (Task 7): the alarm list as SHOW_ALARMS opens
# it, window by window down to its end and back up to its top, the list as the launcher opens it, and its selection mode
# with no card selected, entered through its own menu and left with Back. It creates, changes and selects no alarm, and
# taps only the centre of the one node that a rule names in the saved tree, with Samsung Clock in front. Its swipes stay
# inside the list's bounds. Every screen goes into the private raw folder -Folder under the session's files\a71-raw
# (scripts\lib\Fixture.ps1), which the run deletes at its end however it ends, and the watchdog's supervisor deletes too.
# -Output skeleton prints the kinds of the screens' nodes for the allowlist (scripts\lib\ClockScreens.ps1), never a value
# of a card; -Output fixtures scrubs each screen with scripts\lib\fixtures\samsung-clock.json into -Out, and stops on a
# node or a text that the allowlist does not name. It prints screen names, kinds and counts only. It unlocks the A71 with
# the test PIN (one try) and puts its screen off again at its end when it was off.
# Example: scripts\samsung-clock-record.ps1 -Serial R58N66RVD7Z -Folder <session>\files\a71-raw\clock-read -Output skeleton
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [Parameter(Mandatory = $true)][string]$Folder,
    [ValidateSet('skeleton', 'fixtures')][string]$Output = 'skeleton',
    [string]$Out,
    [ValidateRange(2, 20)][int]$MaxWindows = 12,
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\Oracle.ps1"
. "$PSScriptRoot\lib\DeviceScreen.ps1"
. "$PSScriptRoot\lib\Fixture.ps1"
. "$PSScriptRoot\lib\ClockScreens.ps1"

# The window that has the focus, from 'dumpsys window': its package, or the title of a system window such as
# NotificationShade (the lock screen on One UI), or $null.
function Get-FrontPackage([string[]]$Dump) {
    foreach ($line in $Dump) { if ($line -match 'mCurrentFocus=Window\{\S+ \S+ ([A-Za-z0-9_.]+)[/}]') { return $Matches[1] } }
    $null
}

function Test-ClockInFront { (Get-FrontPackage @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys window displays')) -ceq $ClockPackage }

# Waits up to 10 s until Samsung Clock has the focus, and throws with $What and the window in front otherwise.
function Wait-ClockInFront([string]$What) {
    for ($try = 0; $try -lt 20; $try++) {
        $front = Get-FrontPackage @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys window displays')
        if ($front -ceq $ClockPackage) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "$What did not bring Samsung Clock to the front; the focus is on $(if ($front) { $front } else { 'no window' })."
}

# Saves the screen as $Name into the raw folder and returns its tree.
function Save-ClockScreen([string]$Name) {
    Start-Sleep -Milliseconds 1500
    $files = @(Save-DeviceScreen -Serial $Serial -Folder $Folder -Name $Name)
    $script:screens.Add($Name)
    [xml][IO.File]::ReadAllText(@($files | Where-Object { $_ -like '*.xml' })[0])
}

# Taps the centre of the one node of $Tree that $Rule names, only with Samsung Clock in front. Returns whether it tapped.
function Invoke-ClockTap([xml]$Tree, [scriptblock]$Rule) {
    $centre = Get-ClockNodeCentre $Tree $Rule
    if (-not $centre -or -not (Test-ClockInFront)) { return $false }
    Invoke-SettingsCommand -Serial $Serial -Command "input tap $($centre[0]) $($centre[1])" | Out-Null
    $true
}

# Swipes the list $Direction and saves each window as <Prefix>-NN, until a swipe leaves the list as it was, which
# establishes that end. Returns the count of windows that moved. Throws when Samsung Clock left the front, the list is
# gone, or $MaxWindows swipes did not reach the end.
function Invoke-ClockScroll([xml]$Tree, [ValidateSet('down', 'up')][string]$Direction, [string]$Prefix) {
    $before = Get-ClockListSignature $Tree $ClockPackage
    for ($window = 1; $window -le $MaxWindows; $window++) {
        if (-not (Test-ClockInFront)) { throw "Samsung Clock left the front while the list scrolled $Direction." }
        Invoke-SettingsCommand -Serial $Serial -Command (Get-ClockSwipe (Get-ClockListNode $Tree $ClockPackage) $Direction) | Out-Null
        $Tree = Save-ClockScreen ('{0}-{1:d2}' -f $Prefix, $window)
        $after = Get-ClockListSignature $Tree $ClockPackage
        if (-not $after) { throw "The alarm list was gone after a swipe $Direction." }
        if ($after -eq $before) { return [pscustomobject]@{ Moved = $window - 1; Tree = $Tree } }
        $before = $after
    }
    throw "The list did not reach its end within $MaxWindows windows $Direction."
}

# The recordings of Task 7: the list by SHOW_ALARMS down to its end and back up to its top (a list that does not scroll
# ends at once), its selection mode with no card selected through its own menu, and the list as the launcher opens it,
# which may be another tab: nothing taps a tab, so Samsung Clock keeps the tab that it opens with.
function Invoke-ClockReadRecording {
    Invoke-SettingsCommand -Serial $Serial -Command 'am start -W -a android.intent.action.SHOW_ALARMS' | Out-Null
    Wait-ClockInFront 'SHOW_ALARMS'
    $top = Save-ClockScreen 'show-alarms-top'
    $first = Get-ClockListSignature $top $ClockPackage
    if (-not $first) { throw 'The screen by SHOW_ALARMS has no alarm list.' }
    $down = Invoke-ClockScroll $top down 'show-alarms-down'
    $up = Invoke-ClockScroll $down.Tree up 'show-alarms-up'
    $same = (Get-ClockListSignature $up.Tree $ClockPackage) -eq $first
    Write-Host "The list by SHOW_ALARMS: $($down.Moved) windows down to its end, $($up.Moved) back up to its top; its top $(if ($same) { 'as it was' } else { 'differs from its first window' })."
    if (-not $same) { $script:problems.Add('the top of the list differed after the scroll') }
    if (Invoke-ClockTap $up.Tree { param($Node) $Node.GetAttribute('package') -ceq $ClockPackage -and $Node.GetAttribute('content-desc') -ceq 'More options' }) {
        $menu = Save-ClockScreen 'menu'
        if (Invoke-ClockTap $menu { param($Node) $Node.GetAttribute('package') -ceq $ClockPackage -and $Node.GetAttribute('text') -ceq 'Edit' }) {
            $select = Save-ClockScreen 'select-none'
            # A card's check box, not its alarm's switch, says that it is selected.
            $checked = @($select.SelectNodes('//node') | Where-Object { $_.GetAttribute('package') -ceq $ClockPackage -and $_.GetAttribute('class') -ceq 'android.widget.CheckBox' -and $_.GetAttribute('checked') -ceq 'true' })
            Write-Host "The selection mode: $($checked.Count) selected."
            if ($checked.Count) { $script:problems.Add('the selection mode showed a selected card') }
        } else {
            Write-Host 'The menu has no single item "Edit".'
        }
        Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_BACK' | Out-Null
        $after = Save-ClockScreen 'after-select'
        $back = (Get-ClockListSignature $after $ClockPackage) -eq $first
        Write-Host "Back from the selection mode: the list $(if ($back) { 'as before' } else { 'differs' })."
        if (-not $back) { $script:problems.Add('the list differed after the selection mode') }
    } else {
        Write-Host 'The list has no single "More options".'
    }
    Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_HOME' | Out-Null
    Invoke-SettingsCommand -Serial $Serial -Command "am start -W -n $ClockPackage/.ClockPackage" | Out-Null
    Wait-ClockInFront 'The launcher''s intent'
    Save-ClockScreen 'launcher' | Out-Null
    Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_HOME' | Out-Null
}
# The skeleton of every screen, each kind of node once, or the scrubbed fixtures with their counts.
function Write-ClockOutput {
    if ($Output -eq 'skeleton') {
        $lines = [Collections.Generic.List[string]]::new()
        foreach ($name in $script:screens) {
            $tree = [xml][IO.File]::ReadAllText((Join-Path $Folder "$name.xml"))
            foreach ($line in Get-ClockSkeleton $tree) { if (-not $lines.Contains($line)) { $lines.Add($line) } }
        }
        Write-Host "The screens: $($script:screens -join ', ')."
        $lines | ForEach-Object { Write-Host $_ }
        return
    }
    $allowlist = Join-Path $PSScriptRoot 'lib\fixtures\samsung-clock.json'
    New-Item -ItemType Directory -Force -Path $Out | Out-Null
    foreach ($name in $script:screens) {
        $counts = ConvertTo-Fixture -Path (Join-Path $Folder "$name.xml") -Marker '' -Allowlist $allowlist -Out (Join-Path $Out "$name.xml")
        Write-Host "$name`: $($counts.Kept) kept, $($counts.Replaced) replaced, $($counts.Emptied) emptied"
    }
}

if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial $Serial -RawFolder $Folder -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
$ClockPackage = 'com.sec.android.app.clockpackage'
Use-KestrelToolchain
Assert-TestDevice -Serial $Serial
if (-not $KestrelTestDevices[$Serial].A71) { throw 'Samsung Clock''s recordings run only on the A71.' }
if ($Output -eq 'fixtures' -and -not $Out) { throw 'Add -Out, the folder of the scrubbed fixtures.' }
$script:screens = [Collections.Generic.List[string]]::new()
$script:problems = [Collections.Generic.List[string]]::new()
$awake = (Get-Wakefulness @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys power')) -eq 'Awake'
Invoke-RawRecording -Folder $Folder -Record {
    try {
        if (-not (Unlock-TestPhone -Serial $Serial -ConfigPath (Join-Path $PSScriptRoot '..\corpus\owner\a71-config.json'))) { throw 'The A71 did not show its PIN pad clearly, so nothing was typed and nothing recorded.' }
        Invoke-ClockReadRecording
        Write-ClockOutput
    } finally {
        if (-not $awake) { Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_SLEEP' | Out-Null }
    }
}
if ($script:problems.Count) { throw "Samsung Clock's recording found: $($script:problems -join '; ')." }
