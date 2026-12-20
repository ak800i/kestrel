# Tests of scripts\samsung-clock-record.ps1, Samsung Clock's read-only recordings on the A71 (plan 9C, Task 7), with the
# device faked: a list of three windows whose swipes move it. The tests load the script's
# functions from its syntax tree. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\ClockScreens.ps1"
    function Invoke-SettingsCommand([string]$Serial, [string]$Command) { }
    function Save-DeviceScreen([string]$Serial, [string]$Folder, [string]$Name) { }
    $tokens = $null
    $errors = $null
    $tree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../samsung-clock-record.ps1'), [ref]$tokens, [ref]$errors)
    $helpers = @('Get-FrontPackage', 'Test-ClockInFront', 'Wait-ClockInFront', 'Save-ClockScreen', 'Read-ClockWindow', 'Invoke-ClockScroll', 'Invoke-ClockReadRecording', 'Write-ClockOutput', 'Invoke-ClockAwake', 'Complete-ClockProbe', 'Invoke-ClockProbe')
    foreach ($function in $tree.FindAll({ param($Node) $Node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $Node.Name -in $helpers }, $true)) {
        . ([scriptblock]::Create($function.Extent.Text))
    }
    $ClockPackage = 'com.sec.android.app.clockpackage'
    $Serial = 'R58N66RVD7Z'
    $MaxWindows = 12

    # The fake A71: the list shows window $script:position of 0..$script:last; 'menu' and 'select' show those screens.
    function Get-FakeTree {
        $p = $ClockPackage
        $body = switch ($script:shown) {
            'menu' { "<node text=`"Edit`" resource-id=`"`" class=`"android.widget.TextView`" package=`"$p`" content-desc=`"`" checked=`"false`" scrollable=`"false`" bounds=`"[700,200][1000,300]`"/>" }
            'select' { "<node text=`"`" resource-id=`"$p`:id/check`" class=`"android.widget.CheckBox`" package=`"$p`" content-desc=`"`" checked=`"$(([string]$script:selected).ToLower())`" scrollable=`"false`" bounds=`"[0,300][100,400]`"/><node text=`"`" resource-id=`"$p`:id/switch`" class=`"android.widget.Switch`" package=`"$p`" content-desc=`"`" checked=`"true`" scrollable=`"false`" bounds=`"[900,300][1080,400]`"/>" }
            default {
                "<node text=`"`" resource-id=`"`" class=`"android.widget.ImageButton`" package=`"$p`" content-desc=`"More options`" checked=`"false`" scrollable=`"false`" bounds=`"[960,100][1080,200]`"/>" +
                "<node text=`"`" resource-id=`"$p`:id/alarm_list`" class=`"androidx.recyclerview.widget.RecyclerView`" package=`"$p`" content-desc=`"`" checked=`"false`" scrollable=`"true`" bounds=`"[0,300][1080,2100]`">" +
                "<node text=`"window $($script:position)`" resource-id=`"$p`:id/alarm_name`" class=`"android.widget.TextView`" package=`"$p`" content-desc=`"`" checked=`"false`" scrollable=`"false`" bounds=`"[0,300][1080,600]`"/></node>"
            }
        }
        "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=`"0`"><node text=`"`" resource-id=`"`" class=`"android.widget.FrameLayout`" package=`"$p`" content-desc=`"`" checked=`"false`" scrollable=`"false`" bounds=`"[0,0][1080,2400]`">$body</node></hierarchy>"
    }
}

Describe 'Samsung Clock''s read-only recordings' {
    It 'runs the dry task between two alarm inventories and does not retry a failed run' {
        $Output = 'dry'
        $Tasks = 'alarm-date,list-alarms'
        $Runs = 3
        $Evaluate = {
            $script:commands.Add($args -join ' ')
            if ($args[0] -eq 'suite') { return 1 }
            0
        }
        { Write-ClockOutput } | Should -Throw '*dry*'
        $script:commands | Should -Be @(
            "clock-alarms count --device $Serial"
            "suite --device $Serial --runs 3 --tasks alarm-date,list-alarms --multi-turn"
            "clock-alarms count --device $Serial"
        )
    }
    BeforeEach {
        Mock Start-Sleep { }
        Mock Write-Host { }
        $script:windows = @{}
        $script:screens = [Collections.Generic.List[string]]::new()
        $script:problems = [Collections.Generic.List[string]]::new()
        $script:commands = [Collections.Generic.List[string]]::new()
        $script:position = 0
        $script:last = 2
        $script:shown = 'list'
        $script:front = $ClockPackage
        Mock Invoke-SettingsCommand {
            $script:commands.Add($Command)
            switch -Regex ($Command) {
                # One UI and Android 17 name the focus only in this section; 'dumpsys window windows' lacks it.
                '^dumpsys window displays$' { "  mCurrentFocus=Window{1a2b u0 $($script:front)/$($script:front).Main}" }
                '^input swipe \d+ (\d+) \d+ (\d+)' { if ([int]$Matches[1] -gt [int]$Matches[2]) { $script:position = [Math]::Min($script:last, $script:position + 1) } else { $script:position = [Math]::Max(0, $script:position - 1) } }
                '^input tap 1020 150$' { $script:shown = 'menu' }
                '^input tap 850 250$' { $script:shown = 'select' }
                'KEYCODE_BACK' { $script:shown = 'list' }
            }
        }
        Mock Save-DeviceScreen { throw 'No raw files.' }
        Mock Read-ClockWindow { [xml](Get-FakeTree) }
    }

    It 'saves the list down to its end and back up to its top, and finds its top as it was' {
        Invoke-ClockReadRecording

        $script:screens | Should -Be @('show-alarms-open', 'show-alarms-start-01', 'show-alarms-down-01', 'show-alarms-down-02', 'show-alarms-down-03', 'show-alarms-up-01', 'show-alarms-up-02', 'show-alarms-up-03', 'launcher')
        $script:problems | Should -BeNullOrEmpty
        $script:commands | Should -Contain 'am start -W -a android.intent.action.SHOW_ALARMS'
        $script:commands | Should -Contain 'am start -W -n com.sec.android.app.clockpackage/.ClockPackage'
    }

    It 'never sends an alarm intent, a clear, a stop, a long press or a tap that no rule named' {
        Invoke-ClockReadRecording

        @($script:commands | Where-Object { $_ -match 'SET_ALARM|DISMISS_ALARM|pm clear|force-stop|keyevent .*DEL|draganddrop|input swipe (\d+) (\d+) \1 \2 ' }) | Should -BeNullOrEmpty
        @($script:commands | Where-Object { $_ -like 'input tap *' }) | Should -BeNullOrEmpty
        @($script:commands | Where-Object { $_ -like 'input swipe *' } | Where-Object { $_ -notmatch '^input swipe 540 (1650|750) 540 (750|1650) 600$' }) | Should -BeNullOrEmpty
    }

    It 'stops when a swipe does not reach the list''s end within its windows, and taps nothing without Samsung Clock in front' {
        $script:last = 50
        { Invoke-ClockReadRecording } | Should -Throw '*within 12 windows down*'

        $script:last = 2
        $script:position = 0
        $script:screens.Clear()
        $script:commands.Clear()
        $script:front = 'com.example.other'
        { Invoke-ClockReadRecording } | Should -Throw '*SHOW_ALARMS did not bring Samsung Clock to the front; the focus is on com.example.other.'
        @($script:commands | Where-Object { $_ -like 'input *' }) | Should -BeNullOrEmpty
    }

    It 'names the window in front, also One UI''s lock screen, which has no package' {
        Get-FrontPackage @('  mCurrentFocus=Window{f0b163b u0 NotificationShade}') | Should -Be 'NotificationShade'
        Get-FrontPackage @('  mCurrentFocus=Window{1a2b u0 com.sec.android.app.clockpackage/com.sec.android.app.clockpackage.alarm.activity.AlarmWidgetListActivity}') | Should -Be 'com.sec.android.app.clockpackage'
        Get-FrontPackage @('  mFocusedApp=ActivityRecord{cd6 u0 x/.Y} t1}') | Should -BeNullOrEmpty
    }

    It 'never swipes a picker that remains in front after SHOW_ALARMS' {
        Mock Read-ClockWindow { [xml]((Get-FakeTree).Replace(':id/alarm_list', ':id/sesl_date_picker_calendar')) }
        { Invoke-ClockReadRecording } | Should -Throw '*No swipe*'
        @($script:commands | Where-Object { $_ -like 'input *' }) | Should -BeNullOrEmpty
    }

    It 'establishes the top before the initial hash even when Clock opens lower down' {
        $script:position = 1
        Invoke-ClockReadRecording
        $script:problems | Should -BeNullOrEmpty
        $script:screens | Should -Contain 'show-alarms-start-02'
    }

    It 'does not write a raw screen to disk' {
        Invoke-ClockReadRecording
        Should -Invoke Save-DeviceScreen -Times 0 -Exactly
    }

    It 'refuses to continue after the evaluation could not verify the inventory' {
        $Output = 'inventory'
        $Out = $TestDrive
        $Evaluate = { $script:commands.Add($args -join ' '); 2 }
        { Write-ClockOutput } | Should -Throw '*incomplete*'
        $script:commands | Should -Contain "clock-alarms count --device $Serial"
    }

    It 'uses the same run ID for recovery after a failed probe and never creates an alarm itself' {
        $Output = 'bootstrap'
        $Run = 'unit-test'
        $Time = '15:00'
        $Evaluate = {
            $script:commands.Add($args -join ' ')
            if ($args[1] -eq 'probe') { throw 'Probe interrupted' }
            0
        }
        $HasRecord = { $script:commands.Count -eq 2 }
        { Write-ClockOutput } | Should -Throw '*Probe interrupted*'
        $script:commands | Should -Be @(
            "clock-alarms count --device $Serial"
            "clock-alarms probe --device $Serial --run $Run --time $Time --label distinct"
            "clock-alarms recover --device $Serial --run $Run"
            "clock-alarms count --device $Serial"
        )
    }

    It 'restores the previous stay-awake setting even when a probe fails' {
        $Output = 'bootstrap'
        Mock Invoke-SettingsCommand {
            $script:commands.Add($Command)
            if ($Command -eq 'settings get global stay_on_while_plugged_in') { '4' }
        }
        { Invoke-ClockAwake { throw 'Synthetic stop' } } | Should -Throw '*Synthetic stop*'
        $script:commands | Should -Contain 'svc power stayon true'
        $script:commands[-1] | Should -BeExactly 'settings put global stay_on_while_plugged_in 4'
    }

    It 'lets the private store verify an interrupted first rename when no JSON file exists yet' {
        $Output = 'recover'
        $Run = 'unit-test'
        $HasRecord = { $false }
        $Evaluate = { $script:commands.Add($args -join ' '); 0 }
        Write-ClockOutput
        $script:commands | Should -Be @("clock-alarms recover --device $Serial --run $Run", "clock-alarms count --device $Serial")
    }

    It 'recovery uses the existing record only, checks its removal and never probes' {
        $Output = 'recover'
        $Run = 'unit-test'
        $HasRecord = { $script:commands.Count -eq 0 }
        $Evaluate = { $script:commands.Add($args -join ' '); 0 }
        Write-ClockOutput
        $script:commands | Should -Be @("clock-alarms recover --device $Serial --run $Run", "clock-alarms count --device $Serial")
    }
    It 'requests an editor on only the reserved alarm, and verifies a clean restore' {
        $Output = 'bootstrap'
        $Run = 'unit-test'
        $Time = '15:00'
        $Case = 'editor'
        $SkipUi = $false
        $HasRecord = { $false }
        $Evaluate = { $script:commands.Add($args -join ' '); 0 }
        Write-ClockOutput
        $script:commands[1] | Should -BeExactly "clock-alarms probe --device $Serial --run $Run --time $Time --label distinct --case editor"
        $script:commands[-1] | Should -BeExactly "clock-alarms count --device $Serial"
    }
    It 'runs each probe both ways with its own reservation and stops at the first failure' {
        $Output = 'probes'
        $Run = 'unit'
        $Time = '14:00'
        $Case = 'same,long25,weekly'
        $HasRecord = { $false }
        $Evaluate = {
            $script:commands.Add($args -join ' ')
            if ($args -contains 'long25') { return 2 }
            0
        }
        { Write-ClockOutput } | Should -Throw '*did not pass*'
        $script:commands | Where-Object {$_ -like '* probe *'} | Should -Be @(
            "clock-alarms probe --device $Serial --run unit-same-0 --time 14:00 --label same --case same"
            "clock-alarms probe --device $Serial --run unit-same-1 --time 14:00 --label same --case same --skip-ui"
            "clock-alarms probe --device $Serial --run unit-long25-0 --time 14:00 --label long25"
        )
    }
}
