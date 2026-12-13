BeforeAll {
    . "$PSScriptRoot/../ci/CleanGate.ps1"
}

Describe 'The hosted clean gate' {
    It 'refuses a live or arbitrary gate rather than turning it into an eval command' {
        { Get-CleanGate 'run --live' } | Should -Throw '*Unknown clean gate*'
    }

    It 'rehearses and runs the corrected payload without moving either historical pin' {
        $fixed = Get-CleanGate '9a-clock-rehearse'
        $fixed | Should -Match '^[a-f0-9]{40}$'
        Get-CleanGate '9a-clock-run' | Should -BeExactly $fixed
        $fixed | Should -Not -BeExactly (Get-CleanGate '9a-rehearse')
        Get-CleanGate '9a-reproduce' | Should -BeExactly (Get-CleanGate '9a-rehearse')
    }

    It 'distinguishes a selected alarm label from a selected container and keeps only layout counts' {
        $tree = '<hierarchy><node package="com.google.android.deskclock" selected="true"><node package="com.google.android.deskclock" text="Alarm"/></node>' +
            '<node package="com.google.android.deskclock" text="8:50"/><node package="com.google.android.deskclock" text="AM"/>' +
            '<node package="com.google.android.deskclock" resource-id="com.google.android.deskclock:id/alarm_card" content-desc="Alarm private fixture label. Alarm is currently disabled"/></hierarchy>UI hierarchy dumped to: /dev/tty'
        $layout = Get-CleanClockLayout $tree
        $layout.SelectedAlarm | Should -Be 0
        $layout.SelectedAlarmContainer | Should -Be 1
        $layout.BareTimes | Should -Be 1
        $layout.MeridiemNodes | Should -Be 1
        $layout.DisabledCards | Should -Be 1
        $layout.ClockResourceIds | Should -Contain 'alarm_card'
        $layout.CardShapes | Should -Contain 'alarm * . alarm is currently disabled'
        ($layout | ConvertTo-Json) | Should -Not -Match 'private fixture|8:50'
        { Get-CleanClockLayout '<hierarchy>' } | Should -Throw '*incomplete*'
    }

    It 'does not count skipped, duplicated, setup-failed or missing run lines as a historical reproduction' {
        $red = @(1..3 | ForEach-Object { "task=meetings-alarms run=$_ result=fail end=FAILED_BY_MODEL steps=15 reason=end" })
        { Assert-CleanRunLines $red -ExpectedRed -Code 1 } | Should -Not -Throw
        foreach ($bad in 'result=skipped', 'reason=setup', 'steps=0', 'run=1') {
            $lines = @($red[0], $red[1], ($red[2] -replace (($bad -split '=')[0] + '=\S+'), $bad))
            { Assert-CleanRunLines $lines -ExpectedRed -Code 1 } | Should -Throw '*run lines*'
        }

        { Assert-CleanRunLines @($red[0], $red[1]) -ExpectedRed -Code 1 } | Should -Throw '*run lines*'
    }

    It 'requires all pinned instrumented cases, not a successful Gradle exit or an empty or skipped report' {
        $reports = Join-Path $TestDrive 'reports'
        New-Item -ItemType Directory $reports | Out-Null
        $cases = @('firstCalendar', 'secondCalendar')
        $report = Join-Path $reports 'TEST-fixture.xml'
        Set-Content $report '<testsuite><testcase classname="dev.kestrel.datatools.DataToolsTest" name="firstCalendar"/></testsuite>'
        { Assert-CleanConnectedReport $reports $cases } | Should -Throw '*secondCalendar*'
        Set-Content $report '<testsuite><testcase classname="dev.kestrel.datatools.DataToolsTest" name="firstCalendar"/><testcase classname="dev.kestrel.datatools.DataToolsTest" name="secondCalendar"><skipped/></testcase></testsuite>'
        { Assert-CleanConnectedReport $reports $cases } | Should -Throw '*secondCalendar*'
        (Get-Content $report) -replace '<skipped/>', '' | Set-Content $report
        Assert-CleanConnectedReport $reports $cases | Should -Be 2
    }
}
