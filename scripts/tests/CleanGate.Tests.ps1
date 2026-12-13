BeforeAll {
    . "$PSScriptRoot/../ci/CleanGate.ps1"
}

Describe 'The hosted clean gate' {
    It 'refuses a live or arbitrary gate rather than turning it into an eval command' {
        { Get-CleanGate 'run --live' } | Should -Throw '*Unknown clean gate*'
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
