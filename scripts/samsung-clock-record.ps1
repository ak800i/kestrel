# Records Samsung Clock's screens on the Galaxy A71 for plan 9C, read only (Task 7): the alarm list as SHOW_ALARMS opens
# it, window by window down to its end and back up to its top, then the launcher screen. No tap or long press.
# screen.ps1 reads each tree into memory only. No raw file or screenshot is made.
# -Output skeleton prints the kinds of the screens' nodes for the allowlist (scripts\lib\ClockScreens.ps1), never a value
# of a card; -Output fixtures scrubs each screen with scripts\lib\fixtures\samsung-clock.json into -Out, and stops on a
# node or a text that the allowlist does not name. It prints screen names, kinds and counts only. It unlocks the A71 with
# the test PIN (one try) and puts its screen off again at its end when it was off.
# -Output inventory checks the evaluation's independent reader. Only -Output bootstrap creates an alarm: through the
# evaluation with the run ID and a reserved candidate time, with its recovery command on every interrupted probe.
# Example: scripts\samsung-clock-record.ps1 -Serial R58N66RVD7Z -Output skeleton
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [ValidateSet('skeleton', 'fixtures', 'inventory', 'bootstrap', 'recover', 'probes', 'dry')][string]$Output = 'skeleton',
    [ValidateSet('alarm','alarm-date','list-alarms','alarm-date,list-alarms')][string]$Tasks,
    [ValidateRange(1,3)][int]$Runs = 3,
    [ValidatePattern('\A[A-Za-z0-9_-]{1,80}\z')][string]$Run,
    [ValidatePattern('\A(?:[01]\d|2[0-3]):[0-5]\d\z')][string]$Time,
    [string]$Case,
    [ValidateSet('distinct','same','long25')][string]$Label = 'distinct',
    [switch]$SkipUi,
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

function Read-ClockWindow {
    $window = $null
    & "$PSScriptRoot\screen.ps1" -Serial $Serial -ClockWindow ([ref]$window)
    $window
}

function Save-ClockScreen([string]$Name) {
    Start-Sleep -Milliseconds 1500
    $tree = Read-ClockWindow
    $script:screens.Add($Name)
    $script:windows[$Name] = $tree
    $tree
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
# ends at once), and the list as the launcher opens it,
# which may be another tab: nothing taps a tab, so Samsung Clock keeps the tab that it opens with.
function Invoke-ClockReadRecording {
    Invoke-SettingsCommand -Serial $Serial -Command 'am start -W -a android.intent.action.SHOW_ALARMS' | Out-Null
    Wait-ClockInFront 'SHOW_ALARMS'
    $opened = Save-ClockScreen 'show-alarms-open'
    if ($opened.SelectNodes("//node[@resource-id='$ClockPackage`:id/alarm_list']").Count -ne 1) { throw 'SHOW_ALARMS did not open the alarm list. No swipe sent.' }
    $top = (Invoke-ClockScroll $opened up 'show-alarms-start').Tree
    $first = Get-ClockListSignature $top $ClockPackage
    if (-not $first) { throw 'The screen by SHOW_ALARMS has no alarm list.' }
    $down = Invoke-ClockScroll $top down 'show-alarms-down'
    $up = Invoke-ClockScroll $down.Tree up 'show-alarms-up'
    $same = (Get-ClockListSignature $up.Tree $ClockPackage) -eq $first
    Write-Host "The list by SHOW_ALARMS: $($down.Moved) windows down to its end, $($up.Moved) back up to its top; its top $(if ($same) { 'as it was' } else { 'differs from its first window' })."
    if (-not $same) { $script:problems.Add('the top of the list differed after the scroll') }
    foreach ($view in @($top, $up.Tree)) {
        $count = $view.SelectNodes("//node[@resource-id='$ClockCardId']").Count
        Write-Host "Alarm window: cards=$count hash=$(Get-ClockListSignature $view $ClockPackage)"
    }
    Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_HOME' | Out-Null
    Invoke-SettingsCommand -Serial $Serial -Command "am start -W -n $ClockPackage/.ClockPackage" | Out-Null
    Wait-ClockInFront 'The launcher''s intent'
    Save-ClockScreen 'launcher' | Out-Null
    Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_HOME' | Out-Null
}
# The skeleton of every screen, each kind of node once, or the scrubbed fixtures with their counts.
function Invoke-ClockAwake([scriptblock]$Body) {
    if ($Output -notin 'bootstrap', 'recover', 'probes', 'dry') { return & $Body }
    $previous = ((Invoke-SettingsCommand -Serial $Serial -Command 'settings get global stay_on_while_plugged_in') -join '').Trim()
    if ($previous -notmatch '^(?:null|[0-9]+)$') { throw 'Cannot read the stay-awake setting.' }
    try {
        Invoke-SettingsCommand -Serial $Serial -Command 'svc power stayon true' | Out-Null
        & $Body
    } finally {
        $restore = if ($previous -eq 'null') { 'settings delete global stay_on_while_plugged_in' } else { "settings put global stay_on_while_plugged_in $previous" }
        Invoke-SettingsCommand -Serial $Serial -Command $restore | Out-Null
    }
}

function Complete-ClockProbe {
    if (& $HasRecord) {
        if ((& $Evaluate clock-alarms recover --device $Serial --run $Run) -ne 0 -or (& $HasRecord)) {
            throw 'Recovery stopped. The controller must check the alarm inventory now.'
        }
    } elseif ($Output -eq 'recover') {
        throw 'Recovery needs the existing run record.'
    }
    if ((& $Evaluate clock-alarms count --device $Serial) -ne 0) { throw 'The final alarm inventory is incomplete.' }
}

function Invoke-ClockProbe([string]$Run, [string]$Label, [string]$Case, [bool]$SkipUi) {
    if (-not $Run -or -not $Time -or (& $HasRecord)) { throw 'A bootstrap needs a fresh run ID and a candidate time.' }
    try {
        $probe = @('clock-alarms', 'probe', '--device', $Serial, '--run', $Run, '--time', $Time, '--label', $(if ($Label) { $Label } else { 'distinct' }))
        if ($Case) { $probe += @('--case', $Case) }
        if ($SkipUi) { $probe += '--skip-ui' }
        if ((& $Evaluate @probe) -ne 0) { throw 'The bootstrap probe did not pass.' }
    } finally {
        Complete-ClockProbe
    }
}

function Write-ClockOutput {
    if ($Output -eq 'dry') {
        if (-not $Tasks) { throw 'A dry clock suite requires -Tasks.' }
        if ((& $Evaluate clock-alarms count --device $Serial) -ne 0) { throw 'The initial alarm inventory is incomplete.' }
        try {
            $suite = @('suite','--device',$Serial,'--runs',"$Runs",'--tasks',$Tasks)
            if ($Tasks -ne 'alarm') { $suite += '--multi-turn' }
            if ((& $Evaluate @suite) -ne 0) { throw 'The dry clock suite failed.' }
        } finally {
            if ((& $Evaluate clock-alarms count --device $Serial) -ne 0) { throw 'The final alarm inventory is incomplete.' }
        }
        return
    }
    if ($Output -eq 'recover') {
        if (-not $Run) { throw 'Recovery needs the existing run ID.' }
        return Complete-ClockProbe
    }
    if ($Output -in 'bootstrap','probes') {
        if ((& $Evaluate clock-alarms count --device $Serial) -ne 0) { throw 'The alarm inventory is incomplete.' }
        if ($Output -eq 'bootstrap') { return Invoke-ClockProbe $Run $Label $Case ([bool]$SkipUi) }
        if (-not $Run -or -not $Case -or $Case -notmatch '^[a-z0-9-]+(,[a-z0-9-]+)*$') { throw 'A probe series needs its run ID and cases.' }
        foreach ($item in ($Case -split ',')) {
            $variant = if ($item -in 'distinct','long25') { $item } else { 'same' }
            $scenario = if ($item -ne 'long25') { $item } else { '' }
            foreach ($skip in 0,1) {
                Invoke-ClockProbe "$Run-$item-$skip" $variant $scenario ([bool]$skip)
            }
        }
        return
    }
    if ($Output -eq 'inventory') {
        if ((& $Evaluate clock-alarms count --device $Serial) -ne 0) { throw 'The alarm inventory is incomplete.' }
        return
    }
    if ($Output -eq 'skeleton') {
        $lines = [Collections.Generic.List[string]]::new()
        foreach ($name in $script:screens) {
            $tree = $script:windows[$name]
            foreach ($line in Get-ClockSkeleton $tree) { if (-not $lines.Contains($line)) { $lines.Add($line) } }
        }
        Write-Host "The screens: $($script:screens -join ', ')."
        $lines | ForEach-Object { Write-Host $_ }
        return
    }
    $allowlist = Join-Path $PSScriptRoot 'lib\fixtures\samsung-clock.json'
    New-Item -ItemType Directory -Force -Path $Out | Out-Null
    foreach ($name in $script:screens) {
        $counts = ConvertTo-Fixture -Tree $script:windows[$name] -Marker '' -Allowlist $allowlist -Out (Join-Path $Out "$name.xml")
        Write-Host "$name`: $($counts.Kept) kept, $($counts.Replaced) replaced, $($counts.Emptied) emptied"
    }
}

if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial $Serial -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
$ClockPackage = 'com.sec.android.app.clockpackage'
$HasRecord = { Test-Path -LiteralPath (Join-Path $PSScriptRoot "..\eval\local\recovery\$Run.json") }
$Evaluate = {
    & "$PSScriptRoot\eval.ps1" @args | Out-Host
    $LASTEXITCODE
}
Use-KestrelToolchain
Assert-TestDevice -Serial $Serial
if (-not $KestrelTestDevices[$Serial].A71) { throw 'Samsung Clock''s recordings run only on the A71.' }
if ($Output -eq 'fixtures' -and -not $Out) { throw 'Add -Out, the folder of the scrubbed fixtures.' }
$script:screens = [Collections.Generic.List[string]]::new()
$script:windows = @{}
$script:problems = [Collections.Generic.List[string]]::new()
$awake = (Get-Wakefulness @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys power')) -eq 'Awake'
try {
    if (-not (Unlock-TestPhone -Serial $Serial -ConfigPath (Join-Path $PSScriptRoot '..\corpus\owner\a71-config.json'))) { throw 'The A71 did not show its PIN pad clearly, so nothing was typed and nothing recorded.' }
    if ($Output -in 'inventory', 'bootstrap', 'recover', 'probes', 'dry') {
        Invoke-ClockAwake {
            try { Write-ClockOutput } finally { Invoke-ClockReadRecording }
        }
    } else {
        Invoke-ClockReadRecording
        Write-ClockOutput
    }
} finally {
    $script:windows.Clear()
    if (-not $awake) { Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_SLEEP' | Out-Null }
}
if ($script:problems.Count) { throw "Samsung Clock's recording found: $($script:problems -join '; ')." }
