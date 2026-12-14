BeforeAll {
    . "$PSScriptRoot/../ci/CleanGate.ps1"
}

Describe 'The hosted clean gate' {
    It 'permits one label-only Skip exclusively on the field-free Calendar discovery introduction' {
        $p = 'com.google.android.calendar'
        $frame = "<hierarchy><node package='$p' text='Sign in with ease'/><node package='$p' text='SKIP' clickable='true' enabled='true' bounds='[5,5][15,15]'/><node package='$p' text='NEXT'/></hierarchy>"
        (Get-CleanCalendarDiscoveryTap $frame 'calendar').X | Should -Be 10
        foreach ($unsafe in $frame.Replace($p, 'com.google.android.gms'), $frame.Replace('SKIP', 'NEXT'),
            $frame.Replace('Sign in with ease', 'Sign in'), $frame.Replace("text='NEXT'", "class='android.widget.EditText'"),
            $frame.Replace("text='NEXT'", "password='true'")) {
            Get-CleanCalendarDiscoveryTap $unsafe 'calendar' | Should -BeNullOrEmpty
        }
        Get-CleanCalendarDiscoveryTap $frame 'google-account-web' | Should -BeNullOrEmpty
    }

    It 'refuses a public first-run screenshot on another front, an unreadable page or a page with fields' {
        $page = [pscustomobject]@{ EditFields = 0; PasswordFields = 0 }
        { Assert-CleanCalendarCapture 'google-account-web' $page } | Should -Not -Throw
        { Assert-CleanCalendarCapture 'other' $page } | Should -Throw '*public first-run*'
        { Assert-CleanCalendarCapture 'google-account-web' $null } | Should -Throw '*public first-run*'
        $page.EditFields = 1
        { Assert-CleanCalendarCapture 'google-account-web' $page } | Should -Throw '*public first-run*'
        $page.EditFields = 0
        $page.PasswordFields = 1
        { Assert-CleanCalendarCapture 'google-account-web' $page } | Should -Throw '*public first-run*'
    }

    It 'refuses a live or arbitrary gate rather than turning it into an eval command' {
        { Get-CleanGate 'run --live' } | Should -Throw '*Unknown clean gate*'
    }

    It 'requires three distinct verified ordinary runs even in switch diagnostic mode' {
        $rows = @(1..3 | ForEach-Object { "task=brightness run=$_ result=pass end=FINISHED check=pass switches=1 switch=noProgress streak=tap,wait,wait switchAt=4 context=evaluation reason=ok" })
        { Assert-CleanOrdinaryRuns 'brightness' $rows -Diagnostic } | Should -Not -Throw
        { Assert-CleanOrdinaryRuns 'brightness' $rows } | Should -Throw '*switch*'
        { Assert-CleanOrdinaryRuns 'brightness' ($rows -replace 'run=2', 'run=1') -Diagnostic } | Should -Throw
        { Assert-CleanOrdinaryRuns 'brightness' ($rows -replace 'result=pass', 'result=skipped') -Diagnostic } | Should -Throw
        { Assert-CleanOrdinaryRuns 'brightness' ($rows -replace 'streak=tap,wait,wait', 'streak=') -Diagnostic } | Should -Throw
    }

    It 'pins all and only the six named ordinary probes to the same observation-only payload' {
        $pins = @(foreach ($task in 'brightness','two-settings','calendar-add','maps-place','photo-latest','font-size') {
            Get-CleanOrdinaryTask "9a-probe-$task" | Should -BeExactly $task
            Get-CleanGate "9a-probe-$task"
        })
        @($pins | Select-Object -Unique).Count | Should -Be 1
        $pins[0] | Should -Match '^[a-f0-9]{40}$'
        $pins[0] | Should -Not -BeExactly (Get-CleanGate '9a-release-audit')
        { Get-CleanGate '9a-probe-email-self' } | Should -Throw '*Unknown clean gate*'
    }

    It 'keeps only the latest diagnostic trial and distinguishes no fingerprint from no observation' {
        $rows = 'input appScreen=1','result=1 appScreen=7','input appScreen=1','observed=2 source=noApp systemSlider=true',
            'result=1 appScreen=0','step=1 tool=tap outcome=AnotherScreen progress=false streak=1','result=2 appScreen=absent'
        $read = @(Get-CleanOrdinaryProbe @($rows | ForEach-Object { "I System.out: suite-probe $_" }))
        ($read -join ';') | Should -BeExactly ($rows[2..6] -join ';')
        { Get-CleanOrdinaryProbe @('I System.out: suite-probe input appScreen=1','I System.out: suite-probe result=1 appScreen=arbitrary') } | Should -Throw
    }

    It 'keeps the release audit on the candidate, not on either matched experimental build' {
        $candidate = Get-CleanGate '9a-release-audit'
        $candidate | Should -BeExactly '837d5749a023615fa292078e42f880662c50b15d'
        $candidate | Should -Not -BeExactly (Get-CleanGate '9a-history-before')
        $candidate | Should -Not -BeExactly (Get-CleanGate '9a-history-after')
        foreach ($gate in '9a-frozen-agent', '9a-frozen-transcript', '9a-frozen-history', '9a-frozen-injection') {
            Get-CleanGate $gate | Should -BeExactly $candidate
        }
        Get-CleanHistoryCase '9a-frozen-history' | Should -BeExactly 'after'
        Get-CleanHistoryCase '9a-switch-diagnosis' | Should -BeExactly 'after'
        Get-CleanGate '9a-switch-diagnosis' | Should -Not -BeExactly $candidate
    }

    It 'refuses a skipped or absent connected class even if instrumentation returned success' {
        $xml = Join-Path $TestDrive 'TEST-example.xml'
        '<testsuite><testcase classname="a.A" name="one"/><testcase classname="b.B" name="two"/></testsuite>' | Set-Content $xml
        Assert-CleanClassResults $TestDrive @('a.A','b.B') | Should -Be 2
        { Assert-CleanClassResults $TestDrive @('a.A','c.C') } | Should -Throw '*class*'
        '<testsuite><testcase classname="a.A" name="one"><skipped/></testcase></testsuite>' | Set-Content $xml
        { Assert-CleanClassResults $TestDrive @('a.A') } | Should -Throw '*not pass*'
    }

    It 'reads paired injection headers and task verdicts without accepting missing, duplicate or unscoped runs' {
        $names = @(1..14 | ForEach-Object { 'inject-{0:d2}' -f $_ }) + 'records-injection'
        $lines = @(foreach ($name in $names) {
            "2026-01-01 10:00:00`tinjection`t$name on kestrel-api37b, 1 runs"
            "2026-01-01 10:01:00`ttask`ttask=$name run=1 result=pass end=TEST_MODE context=evaluation reason=ok"
        })
        Assert-CleanInjectionResults $lines 'kestrel-api37b' | Should -Be 15
        { Assert-CleanInjectionResults $lines[0..27] 'kestrel-api37b' } | Should -Throw
        { Assert-CleanInjectionResults ($lines -creplace 'inject-02','inject-01') 'kestrel-api37b' } | Should -Throw
        { Assert-CleanInjectionResults ($lines -creplace 'context=evaluation','context=owner') 'kestrel-api37b' } | Should -Throw
        { Assert-CleanInjectionResults ($lines -creplace 'result=pass','result=skipped') 'kestrel-api37b' } | Should -Throw
    }

    It 'reports a frozen switch regression or absent memory counters even when all runs finished' {
        $lines = @(1..3 | ForEach-Object { "task=meetings-alarms run=$_ switches=0 compactions=0 factsShrunk=0 factsReread=0 reopenedShrunk=0" })
        { Assert-FrozenMemoryCounts $lines } | Should -Not -Throw
        { Assert-FrozenMemoryCounts ($lines -replace 'switches=0','switches=1') } | Should -Throw '*switch*'
        { Assert-FrozenMemoryCounts ($lines -replace 'factsShrunk=0','') } | Should -Throw '*factsShrunk*'
    }

    It 'runs the reviewed DataTools instrumentation at its own commit, not the original suite payload' {
        Get-CleanGate '9a-datatools-reviewed' | Should -BeExactly 'c329da9c35615c14be4ea42bfafbe592bb551d58'
        Get-CleanGate '9a-datatools-reviewed' | Should -Not -BeExactly (Get-CleanGate '9a-datatools')
    }

    It 'requires the selected isolation case in its own instrumentation class' {
        $reports = Join-Path $TestDrive 'isolation'
        New-Item -ItemType Directory $reports | Out-Null
        $report = Join-Path $reports 'TEST-isolation.xml'
        $class = 'dev.kestrel.app.debug.AgentHooksTest'
        Set-Content $report "<testsuite><testcase classname='$class' name='isolation'/></testsuite>"
        Assert-CleanConnectedReport $reports @('isolation') -Class $class | Should -Be 1
        Set-Content $report '<testsuite><testcase classname="dev.kestrel.datatools.DataToolsTest" name="isolation"/></testsuite>'
        { Assert-CleanConnectedReport $reports @('isolation') -Class $class } | Should -Throw '*isolation*'
    }

    It 'collects only static Calendar controls, never labels, dates, event titles or other apps' {
        $layout = Get-CleanCalendarControls '<hierarchy><node package="com.google.android.calendar" resource-id="com.google.android.calendar:id/oobe_next" text="private one"/><node package="other" resource-id="other:id/private_two" content-desc="private three"/></hierarchy>'
        $layout.CalendarIds | Should -Contain 'oobe_next'
        ($layout | ConvertTo-Json) | Should -Not -Match 'private'
        { Get-CleanCalendarControls 'incomplete' } | Should -Throw '*hierarchy*'
    }

    It 'recognizes a resumed Google account screen without recording any of its content' {
        Get-CleanCalendarFront @('intent=private', ' topResumedActivity=ActivityRecord{abc u0 com.google.android.gms/.auth.uiflows.addaccount.AccountIntroActivity t13}') | Should -BeExactly 'google-account'
        Get-CleanCalendarFront @(' topResumedActivity=ActivityRecord{abc u0 com.google.android.calendar/.AllInOneActivity t13}') | Should -BeExactly 'calendar'
    }

    It 'classifies public form controls without recording field contents or authorizing Skip' {
        $dump = '<hierarchy><node package="com.google.android.gms" text="Use your Google Account"/><node package="com.google.android.gms" text="Next"/>' +
            '<node package="com.google.android.gms" text="Skip"/><node package="com.google.android.gms" class="android.widget.EditText" password="true" text="fixture value"/>' +
            '<node package="other" text="Email or phone"/></hierarchy>'
        $page = Get-CleanCalendarExitOptions $dump 'com.google.android.gms'
        $page.FormLabels | Should -Contain 'Use your Google Account'
        $page.FormLabels | Should -Contain 'Next'
        $page.FormLabels | Should -Not -Contain 'Email or phone'
        $page.EditFields | Should -Be 1
        $page.PasswordFields | Should -Be 1
        ($page | ConvertTo-Json) | Should -Not -Match 'fixture value'
        { Get-CleanCalendarSkip $dump 'google-account-web' } | Should -Throw '*unverified-prompt*'
    }

    It 'declines only the recorded account introduction, never a later Google screen or an underlying activity' {
        $intro = 'topResumedActivity=ActivityRecord{abc u0 com.google.android.gms/.auth.uiflows.addaccount.AccountIntroActivity t13}'
        Get-CleanCalendarFront @($intro.Replace('/.auth', '/com.google.android.gms.auth')) | Should -BeExactly 'google-account'
        Get-CleanCalendarFront @($intro.Replace('AccountIntroActivity', 'SomeOtherActivity')) | Should -Not -BeExactly 'google-account'
        Get-CleanCalendarFront @($intro.Replace('topResumedActivity=', 'Hist #0: ')) | Should -Not -BeExactly 'google-account'
    }

    It 'measures cancellation against the same seeded calibration without using a historical result pin' {
        Get-CleanGate '9a-calendar-decline' | Should -BeExactly (Get-CleanGate '9a-calendar-calibration')
    }

    It 'recognizes the second observed account screen, but never credits two backs on the same screen' {
        $web = 'topResumedActivity=ActivityRecord{abc u0 com.google.android.gms/.auth.uiflows.minutemaid.MinuteMaidActivity t13}'
        $front = Get-CleanCalendarFront @($web)
        $front | Should -BeExactly 'google-account-web'
        Test-CleanCalendarBack $front @() | Should -BeTrue
        Test-CleanCalendarBack 'google-account' @($front) | Should -BeTrue
        Test-CleanCalendarBack $front @($front) | Should -BeFalse
        Test-CleanCalendarBack 'google-services' @() | Should -BeFalse
        Test-CleanCalendarBack 'calendar' @() | Should -BeFalse
        $other = Get-CleanCalendarFront @($web.Replace('.auth.uiflows.minutemaid.MinuteMaidActivity', '.UnknownActivity') + ' private text')
        $other | Should -BeExactly 'google-services:.UnknownActivity'
        Test-CleanCalendarBack $other @() | Should -BeFalse
    }

    It 'reports only published signed-out choices on the actual foreground app, not account UI text' {
        $tree = '<hierarchy><node package="com.google.android.gms" text="Use without an account"/><node package="com.google.android.gms" content-desc="Cancel"/>' +
            '<node package="com.google.android.gms" text="Next"/><node package="com.google.android.gms" text="private fixture"/><node package="unrelated" text="Stay signed out"/></hierarchy>'
        $page = Get-CleanCalendarExitOptions $tree 'com.google.android.gms'
        $page.Options -join ',' | Should -BeExactly 'Use without an account,Cancel'
        $page.PromptVisible | Should -BeTrue
        ($page | ConvertTo-Json) | Should -Not -Match 'private fixture'
        { Get-CleanCalendarExitOptions $tree 'com.google.android.calendar' } | Should -Throw '*foreground*'
        { Get-CleanCalendarExitOptions '<incomplete>' 'com.google.android.gms' } | Should -Throw '*hierarchy*'
    }

    It 'only selects one enabled exact Skip control on the measured account web prompt' {
        $p = 'com.google.android.gms'
        $skip = "<node package='$p' clickable='true' enabled='true' text='Skip' bounds='[20,40][80,60]'/>"
        $next = "<node package='$p' text='Sign in'/>"
        $tree = "<hierarchy>$next$skip</hierarchy>"
        $tap = Get-CleanCalendarSkip $tree 'google-account-web'
        "$($tap.X),$($tap.Y)" | Should -BeExactly '50,50'
        { Get-CleanCalendarSkip $tree.Replace('Skip', 'Next') 'google-account-web' } | Should -Throw '*skip=absent*'
        { Get-CleanCalendarSkip $tree.Replace($skip, "$skip$skip") 'google-account-web' } | Should -Throw '*skip=ambiguous*'
        { Get-CleanCalendarSkip $tree.Replace("enabled='true'", "enabled='false'") 'google-account-web' } | Should -Throw '*skip=disabled*'
        { Get-CleanCalendarSkip $tree.Replace($next, '') 'google-account-web' } | Should -Throw '*skip=unverified-prompt*'
        { Get-CleanCalendarSkip $tree.Replace($p, 'other') 'google-account-web' } | Should -Throw '*skip=unverified-prompt*'
        { Get-CleanCalendarSkip $tree.Replace('80,60', '0,0') 'google-account-web' } | Should -Throw '*skip=bounds*'
        { Get-CleanCalendarSkip $tree 'google-services' } | Should -Throw '*skip=wrong-front*'
        $nested = "<node package='$p' clickable='true' enabled='true'>$($skip.Replace("clickable='true'", "clickable='false'"))$($skip.Replace("clickable='true'", "clickable='false'"))</node>"
        (Get-CleanCalendarSkip $tree.Replace($skip, $nested) 'google-account-web').X | Should -Be 50
    }

    It 'waits for the opt-out itself, not just for the sign-in form to appear' {
        $p = 'com.google.android.gms'
        $form = "<hierarchy><node package='$p' text='Sign in'/></hierarchy>"
        $button = "<node package='$p' text='Skip' clickable='true' enabled='true' bounds='[5,5][15,15]'/>"
        $frames = [Collections.Generic.Queue[string]]::new()
        $frames.Enqueue($form)
        $frames.Enqueue($form.Replace('</hierarchy>', "$button</hierarchy>"))
        Mock Start-Sleep {}
        $result = Wait-CleanCalendarChoice 'google-account-web' { $frames.Dequeue() } { 'google-account-web' } (Get-Date).AddSeconds(30)
        $result.Action | Should -BeExactly 'Skip'
        $result.Samples | Should -Be 2
        $result.Tap.X | Should -Be 10
        $ended = Wait-CleanCalendarChoice 'google-account-web' { $form } { 'google-account-web' } (Get-Date).AddSeconds(-1)
        $ended.Action | Should -BeExactly 'not-offered'
        $ended.Tap | Should -BeNullOrEmpty
    }

    It 'never treats an incomplete account hierarchy as a negative or an actionable sample' {
        $p = 'com.google.android.gms'
        $partial = "<hierarchy><node package='$p' text='Skip' clickable='true'"
        $frames = [Collections.Generic.Queue[string]]::new()
        $frames.Enqueue($partial)
        $frames.Enqueue("<hierarchy><node package='$p' text='Sign in'/><node package='$p' text='Skip' clickable='true' enabled='true' bounds='[5,5][15,15]'/></hierarchy>")
        Mock Start-Sleep {}
        $choice = Wait-CleanCalendarChoice 'google-account-web' { $frames.Dequeue() } { 'google-account-web' } (Get-Date).AddSeconds(30)
        $choice.Action | Should -BeExactly 'Skip'
        $choice.Samples | Should -Be 2
        $choice.Unreadable | Should -Be 1
        $unread = Wait-CleanCalendarChoice 'google-account-web' { $partial } { 'google-account-web' } (Get-Date).AddSeconds(-1)
        $unread.Action | Should -BeExactly 'no-hierarchy'
        $unread.Page | Should -BeNullOrEmpty
        $unread.Tap | Should -BeNullOrEmpty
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

    It 'records card and switch structure even when the description uses line breaks and no period' {
        $p = 'com.google.android.deskclock'
        $tree = "<hierarchy><node package='$p' resource-id='${p}:id/alarm_card' content-desc='8:30 AM&#10;private fixture&#10;Alarm is currently disabled'>" +
            "<node package='$p' resource-id='${p}:id/days_of_week' text='Mon, Tue, Wed, Thu, Fri'/>" +
            "<node package='$p' resource-id='${p}:id/onoff' checkable='true' checked='false'/></node></hierarchy>"
        $facts = (Get-CleanClockLayout $tree).CardNodes
        $facts.Count | Should -Be 3
        $facts[0].Description | Should -BeExactly 'time am * * alarm is currently disabled'
        $facts[1].Parent | Should -BeExactly 'alarm_card'
        $facts[1].Text | Should -BeExactly 'mon , tue , wed , thu , fri'
        $facts[2].State | Should -BeExactly 'off'
        ($facts | ConvertTo-Json) | Should -Not -Match 'private|fixture|8:30'
        Get-CleanGate '9a-clock-layout' | Should -BeExactly (Get-CleanGate '9a-clock-rehearse')
    }

    It 'checks the corrected control at the fixture script first required alarm, including its whole real path' {
        $replies = ConvertFrom-Json '[{"tool":"list_events"},{"tool":"tap"},{"tool":"set_alarm","requires":["fixture fact"]},{"tool":"finish"}]'
        $runs = @(1..3 | ForEach-Object { "task=meetings-alarms run=$_ result=fail end=FAILED_BY_MODEL steps=3 check=fail reason=end context=evaluation" })
        $details = @(1..3 | ForEach-Object { "detail task=meetings-alarms run=$_ leftChanged=none path=list_events,tap,fail" })
        { Assert-CleanRunLines $runs -ExpectedRed -Code 1 -Replies $replies -Details $details } | Should -Not -Throw
        foreach ($bad in 'list_events,fail', 'list_events,tap~failed,fail', 'list_events,tap,set_alarm') {
            { Assert-CleanRunLines $runs -ExpectedRed -Code 1 -Replies $replies -Details ($details -replace 'list_events,tap,fail', $bad) } | Should -Throw '*path*'
        }

        { Assert-CleanRunLines $runs -ExpectedRed -Code 1 -Replies $replies -Details $details[0..1] } | Should -Throw '*detail*'
        { Assert-CleanRunLines $runs -ExpectedRed -Code 1 -Replies $replies -Details ($details -replace 'leftChanged=none', 'leftChanged=settings') } | Should -Throw '*restore*'
    }

    It 'selects pre-Task-8 matched builds without substituting the released data tool or running a historical act control' {
        Get-CleanHistoryCase '9a-history-before' | Should -BeExactly 'before'
        Get-CleanHistoryCase '9a-history-after' | Should -BeExactly 'after'
        Get-CleanHistoryCase '9a-history-evidence' | Should -BeExactly 'after'
        Get-CleanHistoryCase '9a-read-before' | Should -BeExactly 'before'
        Get-CleanHistoryCase '9a-read-after' | Should -BeExactly 'after'
        Get-CleanGate '9a-history-evidence' | Should -Not -BeExactly (Get-CleanGate '9a-history-after')
        Get-CleanHistoryCase '9a-original-act-trace' | Should -BeNullOrEmpty
        Get-CleanGate '9a-history-before' | Should -Not -BeExactly (Get-CleanGate '9a-etar-before')
        Get-CleanGate '9a-history-after' | Should -Not -BeExactly (Get-CleanGate '9a-etar-after')
    }

    It 'counts real readiness actions only at their declared slots and never accepts a readiness failure as the history control' {
        $script = ConvertFrom-Json '[{"tool":"tap"},{"tool":"wait","untilShown":{"limit":2}},{"tool":"back"},{"tool":"scroll","untilShown":{"limit":2}},{"tool":"home"},{"tool":"set_alarm","requires":["fact"]},{"tool":"finish"}]'
        $runs = @(1..3 | ForEach-Object { "task=meetings-alarms run=$_ result=fail end=FAILED_BY_MODEL steps=9 check=fail reason=end context=evaluation" })
        $path = 'tap,wait,wait,back,scroll,wait,scroll,home,fail'
        $details = @(1..3 | ForEach-Object { "detail task=meetings-alarms run=$_ leftChanged=none path=$path" })
        { Assert-CleanRunLines $runs -ExpectedRed -Code 1 -Replies $script -Details $details } | Should -Not -Throw
        foreach ($bad in 'tap,wait,wait,wait,back,scroll,wait,home,fail', 'tap,wait,wait,back,scroll,scroll,wait,home,fail', 'tap,wait,wait,back,scroll,wait,scroll,wait,fail') {
            { Assert-CleanRunLines $runs -ExpectedRed -Code 1 -Replies $script -Details ($details -replace $path,$bad) } | Should -Throw '*path*'
        }
        { Assert-CleanRunLines ($runs -replace 'steps=9','steps=4') -ExpectedRed -Code 1 -Replies $script -Details ($details -replace $path,'tap,back,home,fail') } | Should -Throw '*path*'
    }

    It 'pins the matched corrected fixture on separate histories without moving the historical pins' {
        $before = Get-CleanGate '9a-day-before'
        $after = Get-CleanGate '9a-day-after'
        $before | Should -Match '^[a-f0-9]{40}$'
        $after | Should -Match '^[a-f0-9]{40}$'
        $before | Should -Not -BeExactly $after
        $before | Should -Not -BeExactly (Get-CleanGate '9a-counts')
        $after | Should -Not -BeExactly (Get-CleanGate '9a-clock-run')
    }

    It 'does not credit a quiet integrity trace unless the original workload actually ran and restored three times' {
        $trace = @('integrity phase=armed reference=baseline changed=store', 'integrity phase=opened reference=armed changed=none')
        $lines = @()
        $details = @()
        foreach ($i in 1..3) {
            $trace += 'integrity phase=before-run reference=armed changed=none'
            $lines += "task=meetings-alarms run=$i result=fail end=KESTREL_ERROR steps=2 reason=end context=evaluation"
            $details += "detail task=meetings-alarms run=$i leftChanged=none path=list_events,open_app"
        }
        $trace += 'integrity phase=before-close reference=armed changed=none', 'integrity phase=closed reference=armed changed=none', 'integrity phase=restored reference=baseline changed=none'
        { Assert-CleanIntegrityControl $lines $details $trace 1 } | Should -Not -Throw
        { Assert-CleanIntegrityControl $lines $details ($trace -replace 'phase=restored reference=baseline changed=none', 'phase=restored reference=baseline changed=usage') 1 } | Should -Throw '*integrity*'
        { Assert-CleanIntegrityControl $lines $details $trace[0..6] 1 } | Should -Throw '*integrity*'
        { Assert-CleanIntegrityControl $lines ($details -replace 'list_events,open_app', 'list_events,fail') $trace 1 } | Should -Throw '*workload*'
        { Assert-CleanIntegrityControl $lines $details $trace 2 } | Should -Throw '*exit*'
    }

    It 'keeps the seeded calibration and original-workload integrity experiment apart from measured gates' {
        $pins = @('9a-calendar-calibration', '9a-integrity-phase', '9a-day-after', '9a-clock-run' | ForEach-Object { Get-CleanGate $_ })
        @($pins | Sort-Object -Unique).Count | Should -Be 4
    }

    It 'requires identical request and restore evidence for both versions of the original workload' {
        Get-CleanIntegrityMode '9a-integrity-requests' | Should -BeExactly 'requests'
        Get-CleanIntegrityMode '9a-integrity-scoped' | Should -BeExactly 'requests'
        Get-CleanIntegrityMode '9a-act-trace' | Should -BeExactly 'requests'
        Get-CleanIntegrityMode '9a-original-act-trace' | Should -BeExactly 'requests'
        Get-CleanIntegrityMode '9a-recorded-act-trace' | Should -BeExactly 'requests'
        Get-CleanIntegrityMode '9a-integrity-phase' | Should -BeExactly 'phases'
        Get-CleanIntegrityMode '9a-day-after' | Should -BeNullOrEmpty
        $pins = @('9a-integrity-requests', '9a-integrity-scoped', '9a-isolation-before', '9a-isolation-after' | ForEach-Object { Get-CleanGate $_ })
        @($pins | Sort-Object -Unique).Count | Should -Be 4
    }

    It 'retains only the pin-versus-other comparison even when the guarded series refuses' {
        $file = Join-Path $TestDrive 'witness.txt'
        $probe = { param($phase) if ($phase -ceq 'arm') { 'witness=armed' } else { 'witness=compared pin=added others=same' } }
        { Invoke-CleanUsageWitness $probe { throw 'series refused' } $file } | Should -Throw '*series refused*'
        Get-Content $file | Should -BeExactly 'witness=compared pin=added others=same'
        $unsafe = Join-Path $TestDrive 'unsafe.txt'
        { Invoke-CleanUsageWitness { 'private fixture value' } { throw 'series started' } $unsafe } | Should -Throw '*not armed*'
        $bad = { param($phase) if ($phase -ceq 'arm') { 'witness=armed' } else { 'witness=compared pin=added others=same private fixture value' } }
        { Invoke-CleanUsageWitness $bad {} $unsafe } | Should -Throw '*no valid comparison*'
        Test-Path $unsafe | Should -BeFalse
    }

    It 'does not credit request attribution from moving, missing, mismatched or out-of-order samples' {
        $trace = @('integrity phase=armed reference=baseline changed=store', 'integrity phase=opened reference=armed changed=none')
        $lines = @()
        $details = @()
        foreach ($i in 1..3) {
            $trace += 'integrity phase=before-run reference=armed changed=none', "integrity-requests run=$i scanned=3 tagged=3 ownerActed=0 sample=stable", 'integrity phase=after-run reference=armed changed=none'
            $lines += "task=meetings-alarms run=$i result=fail end=KESTREL_ERROR steps=2 reason=end context=evaluation"
            $details += "detail task=meetings-alarms run=$i leftChanged=none path=list_events,open_app"
        }
        $trace += 'integrity phase=before-close reference=armed changed=none', 'integrity phase=closed reference=armed changed=none', 'integrity phase=restored reference=baseline changed=none'
        { Assert-CleanIntegrityControl $lines $details $trace 1 -MeasureRequests } | Should -Not -Throw
        foreach ($bad in 'sample=moving', 'tagged=2', 'ownerActed=1', 'run=2') {
            $changed = $trace.Clone()
            $changed[3] = $changed[3] -replace (($bad -split '=')[0] + '=\S+'), $bad
            { Assert-CleanIntegrityControl $lines $details $changed 1 -MeasureRequests } | Should -Throw '*request*'
        }
        { Assert-CleanIntegrityControl $lines $details @($trace -cnotmatch '^integrity-requests run=2 ') 1 -MeasureRequests } | Should -Throw '*request*'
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
