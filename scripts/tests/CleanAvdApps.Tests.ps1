# Tests of scripts\lib\CleanAvdApps.ps1: Chrome's first run on a clean test AVD, finished signed out, with the device's
# answers faked, so the tests need no device. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in
# PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"
    . "$PSScriptRoot\..\lib\Repository.ps1"
    . "$PSScriptRoot\..\lib\DeviceGuard.ps1"
    . "$PSScriptRoot\..\lib\Picker.ps1"
    . "$PSScriptRoot\..\lib\CleanAvdApps.ps1"
    # Chrome 145's sign-in screen of its first run on kestrel-api37b, shortened, as recorded on 8 December 2026.
    $script:signInDump = '<hierarchy><node index="0" text="Make Chrome your own" resource-id="com.android.chrome:id/title" clickable="false" bounds="[0,941][1080,1026]" />' +
        '<node index="1" text="Add account to device" resource-id="com.android.chrome:id/signin_fre_continue_button" clickable="true" bounds="[63,1899][1017,2025]" />' +
        '<node index="2" text="Stay signed out" resource-id="com.android.chrome:id/signin_fre_dismiss_button" clickable="true" bounds="[63,2025][1017,2151]" /></hierarchy>'
    $script:notificationsDump = '<hierarchy><node index="0" text="Allow" resource-id="com.android.permissioncontroller:id/permission_allow_button" clickable="true" bounds="[100,1500][980,1600]" />' +
        '<node index="1" text="Don&apos;t allow" resource-id="com.android.permissioncontroller:id/permission_deny_button" clickable="true" bounds="[100,1620][980,1720]" /></hierarchy>'
    $script:rationaleDump = '<hierarchy><node index="0" text="Chrome notifications make things easier" resource-id="" clickable="false" bounds="[100,1000][980,1100]" />' +
        '<node index="1" text="No thanks" resource-id="com.android.chrome:id/negative_button" clickable="true" bounds="[100,1300][500,1400]" />' +
        '<node index="2" text="Continue" resource-id="com.android.chrome:id/positive_button" clickable="true" bounds="[580,1300][980,1400]" /></hierarchy>'
    $script:pageDump = '<hierarchy><node index="0" text="" resource-id="com.android.chrome:id/toolbar" clickable="false" bounds="[0,0][1080,200]" /></hierarchy>'
    $script:firstRun = '  topResumedActivity=ActivityRecord{1 u0 com.android.chrome/org.chromium.chrome.browser.firstrun.FirstRunActivity t9}'
    $script:asking = '  topResumedActivity=ActivityRecord{2 u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity t9}'
    $script:page = '  topResumedActivity=ActivityRecord{3 u0 com.android.chrome/org.chromium.chrome.browser.ChromeTabbedActivity t9}'
    $script:launcher = '  topResumedActivity=ActivityRecord{4 u0 com.google.android.apps.nexuslauncher/.NexusLauncherActivity t1}'
}

Describe 'Get-ChromeFirstRunTap' {
    It 'pairs Calendar first-run labels with their own and actionable ancestor ids without exporting other text' {
        $dump = '<hierarchy><node package="com.google.android.gms" resource-id="com.google.android.gms:id/skip" clickable="true" enabled="true">' +
            '<node package="com.google.android.gms" text="Skip" resource-id="com.google.android.gms:id/label" enabled="true"/></node>' +
            '<node package="com.google.android.gms" text="fixture secret" resource-id="fixture-secret"/>' +
            '<node package="other" text="Skip" resource-id="other:id/skip"/></hierarchy>'
        $evidence = @(Get-CalendarFirstRunEvidence $dump)
        $evidence.Count | Should -Be 1
        $evidence[0].Label | Should -BeExactly 'Skip'
        $evidence[0].Id | Should -BeExactly 'com.google.android.gms:id/label'
        $evidence[0].ActionId | Should -BeExactly 'com.google.android.gms:id/skip'
        ($evidence | ConvertTo-Json) | Should -Not -Match 'fixture|secret|other'
        $upper = @(Get-CalendarFirstRunEvidence $dump.Replace('text="Skip"', 'text="SKIP"'))
        $upper.Count | Should -Be 1
        $upper[0].Label | Should -BeExactly 'SKIP'
        $upper[0].ActionId | Should -BeExactly 'com.google.android.gms:id/skip'
    }

    It 'taps "Stay signed out" on the sign-in screen, and never the button that adds an account' {
        $tap = Get-ChromeFirstRunTap -Dump $signInDump

        $tap.Name | Should -Be 'stay signed out'
        "$($tap.X) $($tap.Y)" | Should -Be '540 2088'
        $onlyAdd = $signInDump -replace '<node index="2"[^>]*>', ''
        Get-ChromeFirstRunTap -Dump $onlyAdd | Should -BeNullOrEmpty
    }

    It 'denies Chrome''s notifications, and never allows them' {
        $tap = Get-ChromeFirstRunTap -Dump $notificationsDump

        $tap.Name | Should -Be 'deny notifications'
        "$($tap.X) $($tap.Y)" | Should -Be '540 1670'
    }

    It 'answers "No thanks" to the question on Chrome''s first page, and never "Continue"' {
        $tap = Get-ChromeFirstRunTap -Dump $rationaleDump

        $tap.Name | Should -Be 'no notifications'
        "$($tap.X) $($tap.Y)" | Should -Be '300 1350'
        Get-ChromeFirstRunTap -Dump $pageDump | Should -BeNullOrEmpty
    }

    It 'needs the id and the label of a step: a button with the label but another id is not tapped' {
        Get-ChromeFirstRunTap -Dump ($signInDump -replace 'signin_fre_dismiss_button', 'other_button') | Should -BeNullOrEmpty
    }
}

Describe 'Get-ChromeFront' {
    It 'tells the first-run screens and Android''s question for Chrome from a page of Chrome and from another app' {
        Get-ChromeFront -Activities @('x', $firstRun) | Should -Be 'first run'
        # Android's question is Chrome's when it is in Chrome's task, which Chrome's request opened it in.
        Get-ChromeFront -Activities @('  * Task{383b66f #9 type=standard A=10168:com.android.chrome U=0 visible=true}', $asking) | Should -Be 'first run'
        Get-ChromeFront -Activities @('  * Task{4a1 #9 type=standard A=10115:dev.kestrel U=0 visible=true}', $asking) | Should -Be 'other'
        Get-ChromeFront -Activities @($asking) | Should -Be 'other'
        Get-ChromeFront -Activities @($page) | Should -Be 'chrome'
        Get-ChromeFront -Activities @($launcher) | Should -Be 'other'
    }
}

Describe 'Complete-ChromeFirstRun and Get-ChromeFirstRunState' {
    BeforeEach {
        $script:commands = [System.Collections.Generic.List[string]]::new()
        $script:fronts = [System.Collections.Generic.Queue[string]]::new()
        $script:dumps = [System.Collections.Generic.Queue[string]]::new()
        Mock Start-Sleep {}
        Mock Invoke-SettingsCommand {
            $script:commands.Add($Command)
            if ($Command -like '*am start -W*') { 'Status: ok' }
            if ($Command -eq 'dumpsys activity activities') { $launcher }
            if ($Command -eq 'dumpsys window windows') {
                '  Window #0 Window{f1 u0 home/.Launcher}:'
                '    mOwnerUid=10000 showForAllUsers=false package=home appop=NONE'
                '    mHasSurface=true'
            }
        }
        Mock Read-ChromeFront { if ($script:fronts.Count -gt 1) { $script:fronts.Dequeue() } else { $script:fronts.Peek() } }
        Mock Read-PickerScreen { if ($script:dumps.Count -gt 1) { $script:dumps.Dequeue() } else { $script:dumps.Peek() } }
    }

    It 'taps through the sign-in screen and the questions for notifications, signed out, until Chrome shows a page that asks nothing, and stops Chrome' {
        # The page asks first; after "No thanks" Android may ask too, a moment after the page shows again.
        foreach ($front in 'first run', 'chrome', 'chrome', 'chrome', 'first run', 'chrome', 'chrome') { $script:fronts.Enqueue($front) }
        foreach ($dump in $signInDump, $rationaleDump, $notificationsDump, $pageDump) { $script:dumps.Enqueue($dump) }

        $tapped = @(Complete-ChromeFirstRun -Serial 'emulator-5560')

        $tapped | Should -Be @('stay signed out', 'no notifications', 'deny notifications')
        @($commands | Where-Object { $_ -like 'input tap *' }) | Should -Be @('input tap 540 2088', 'input tap 300 1350', 'input tap 540 1670')
        $commands[0] | Should -Be 'am start --activity-no-history -n com.android.chrome/com.google.android.apps.chrome.Main'
        $commands[-4..-1] | Should -Be @('am start -W -a android.intent.action.MAIN -c android.intent.category.HOME', 'dumpsys activity activities', 'dumpsys window windows', 'am force-stop com.android.chrome')
    }

    It 'taps nothing when the first run is finished' {
        $script:fronts.Enqueue('chrome')
        $script:dumps.Enqueue($pageDump)

        @(Complete-ChromeFirstRun -Serial 'emulator-5560') | Should -BeNullOrEmpty
        @($commands | Where-Object { $_ -like 'input tap *' }) | Should -BeNullOrEmpty
    }

    It 'stops at a screen that it does not know, names its buttons'' ids, taps nothing and stops Chrome' {
        $script:fronts.Enqueue('first run')
        $script:dumps.Enqueue('<hierarchy><node text="Something new" resource-id="com.android.chrome:id/new_button" clickable="true" bounds="[0,0][10,10]" /></hierarchy>')
        $ChromeFirstRunScreenSeconds = 0

        { Complete-ChromeFirstRun -Serial 'emulator-5560' } | Should -Throw -ExpectedMessage '*does not know (its buttons: com.android.chrome:id/new_button)*'
        @($commands | Where-Object { $_ -like 'input tap *' }) | Should -BeNullOrEmpty
        $commands[-1] | Should -Be 'am force-stop com.android.chrome'
    }

    It 'stops after its most taps when the first run never ends' {
        $script:fronts.Enqueue('first run')
        $script:dumps.Enqueue($signInDump)

        { Complete-ChromeFirstRun -Serial 'emulator-5560' } | Should -Throw -ExpectedMessage "*not finished after $ChromeFirstRunMaxTaps taps*"
        @($commands | Where-Object { $_ -like 'input tap *' }).Count | Should -Be $ChromeFirstRunMaxTaps
    }

    It 'reports the state from what Chrome shows at its start, also a question on its page, and stops Chrome' {
        $script:fronts.Enqueue('first run')
        $script:dumps.Enqueue($signInDump)
        Get-ChromeFirstRunState -Serial 'emulator-5560' | Should -Be 'not finished'
        $commands[-1] | Should -Be 'am force-stop com.android.chrome'

        $script:fronts.Clear()
        $script:fronts.Enqueue('chrome')
        $script:dumps.Clear()
        $script:dumps.Enqueue($rationaleDump)
        Get-ChromeFirstRunState -Serial 'emulator-5560' | Should -Be 'not finished'

        $script:dumps.Clear()
        $script:dumps.Enqueue($pageDump)
        Get-ChromeFirstRunState -Serial 'emulator-5560' | Should -Be 'finished'
    }

    It 'fails the check when neither Chrome nor its first run comes to the front' {
        $script:fronts.Enqueue('other')
        $ChromeFirstRunScreenSeconds = 0
        Mock Invoke-SettingsCommand -ParameterFilter { $Command -eq 'dumpsys activity activities' } { $launcher; 'private fixture text' }

        { Get-ChromeFirstRunState -Serial 'emulator-5560' } | Should -Throw -ExpectedMessage '*showed neither a page nor its first-run screens*front=com.google.android.apps.nexuslauncher/.NexusLauncherActivity.'
    }

    It 'does not launch Chrome again after Android failed to bring Home to the front' {
        Mock Invoke-SettingsCommand -ParameterFilter { $Command -like '*HOME*' } { 'Status: timeout' }
        { Stop-Chrome -Serial emulator-5560 } | Should -Throw '*Home did not finish starting*'
    }

    It 'never force-stops Chrome while a Chrome window still owns a drawing surface' {
        $ChromeFirstRunScreenSeconds = 0
        Mock Invoke-SettingsCommand -ParameterFilter { $Command -eq 'dumpsys window windows' } {
            '  Window #7 Window{abc u0 com.android.chrome/.Main}:'
            '    mOwnerUid=10001 showForAllUsers=false package=com.android.chrome appop=NONE'
            '    mHasSurface=true'
        }
        { Stop-Chrome -Serial emulator-5560 } | Should -Throw '*still has an activity or window*'
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -like '*am force-stop*' } -Times 0
    }

    It 'leaves Chrome running when Home covers a retained Chrome activity even without any Chrome window' {
        $ChromeFirstRunScreenSeconds = 0
        Mock Invoke-SettingsCommand -ParameterFilter { $Command -eq 'dumpsys activity activities' } {
            $launcher
            '  * Hist #0: ActivityRecord{abc u0 com.android.chrome/.ChromeTabbedActivity t9}'
        }
        { Stop-Chrome -Serial emulator-5560 } | Should -Throw '*still has an activity or window*'
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -like '*am force-stop*' } -Times 0
    }

    It 'waits for Chrome to remove a closing window even after it reports no surface' {
        $ChromeFirstRunScreenSeconds = 0
        Mock Invoke-SettingsCommand -ParameterFilter { $Command -eq 'dumpsys window windows' } {
            '  Window #7 Window{abc u0 com.android.chrome/.Main}:'
            '    mOwnerUid=10001 showForAllUsers=false package=com.android.chrome appop=NONE'
            '    mHasSurface=false'
        }
        { Stop-Chrome -Serial emulator-5560 } | Should -Throw '*still has an activity or window*'
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -like '*am force-stop*' } -Times 0
    }

    It 'takes a page for Chrome''s front only when it is still in front a moment later' {
        foreach ($front in 'chrome', 'first run') { $script:fronts.Enqueue($front) }

        Wait-ChromeFront -Serial 'emulator-5560' | Should -Be 'first run'
        Should -Invoke Start-Sleep -ParameterFilter { $Seconds -eq $ChromeSettleSeconds } -Times 1 -Exactly
    }
}

Describe 'The pinned calendar on a clean twin' {
    BeforeEach {
        $script:installed = $false
        $script:enabled = $true
        $script:grants = @()
        $script:writes = 0
        $script:digest = 'a' * 64
        $pin = [pscustomobject]@{ package = 'ws.xsoh.etar'; versionCode = 59; sha256 = $digest; size = 123; permissions = @('android.permission.READ_CALENDAR', 'android.permission.WRITE_CALENDAR', 'android.permission.READ_CONTACTS', 'android.permission.GET_ACCOUNTS') }
        $script:refused = @()
        Mock Get-CleanCalendarPin { $pin }
        Mock Initialize-CleanAgenda {}
        Mock Save-CheckedDownload {}
        Mock Test-FileHash { $true }
        Mock Install-DeviceApk { $script:installed = $true; 0 }
        Mock Get-DeviceFileHash { $script:digest }
        Mock Invoke-SettingsCommand {
            switch -regex ($Command) {
                '^pm list packages --user 0 ws.xsoh.etar$' { if ($script:installed) { 'package:ws.xsoh.etar' }; break }
                '^pm path --user 0 ws.xsoh.etar$' { if ($script:installed) { 'package:/data/app/test/base.apk' }; break }
                '^pm list packages -e --user 0 com.google.android.calendar$' { if ($script:enabled) { 'package:com.google.android.calendar' }; break }
                '^pm disable-user --user 0 com.google.android.calendar$' { $script:enabled = $false; break }
                '^date \+%s%3N$' { '1700000000100'; break }
                '^logcat -b events -d -v epoch -s commit_sys_config_file:I$' {
                    $script:writes++
                    '1700000000.105  333  334 I commit_sys_config_file: [package-user-0,15]'
                    '1700000000.200  333  334 I commit_sys_config_file: [package-user-10,2]'
                    if ($script:writes -gt 1) { '1700000001.150  333  334 I commit_sys_config_file: [package-user-0,4]' }
                    break
                }
                '^dumpsys package ws.xsoh.etar$' { foreach ($p in $script:grants) { "${p}: granted=true" }; break }
                '^pm grant --user 0 ws.xsoh.etar (android\.permission\.[A-Z_]+)$' { if ($script:refused -cnotcontains $Matches[1]) { $script:grants += $Matches[1] }; break }
                '^cmd package resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR$' {
                    if ($script:installed -and -not $script:enabled) { 'ws.xsoh.etar/com.android.calendar.AllInOneActivity' } else { 'android/.ResolverActivity' }
                    break
                }
                default { throw "Unexpected test command: $Command" }
            }
        }
    }

    It 'installs and verifies the exact APK, grants every runtime permission of its definition and resolves the local calendar without reinstalling on a second setup' {
        Initialize-CleanCalendar -Serial emulator-5560
        Initialize-CleanCalendar -Serial emulator-5560
        Should -Invoke Install-DeviceApk -Times 1 -Exactly
        $script:grants | Should -Be $pin.permissions
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -like 'pm grant*' } -Times 4 -Exactly
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -like 'pm disable-user*' } -Times 1 -Exactly
        $script:writes | Should -Be 2
        Should -Invoke Initialize-CleanAgenda -Times 2 -Exactly
    }

    It 'grants only the permissions that an existing twin still lacks' {
        $script:installed = $true
        $script:grants = @('android.permission.READ_CALENDAR', 'android.permission.WRITE_CALENDAR')
        Initialize-CleanCalendar -Serial emulator-5560
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -like 'pm grant*' } -Times 2 -Exactly
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -eq 'pm grant --user 0 ws.xsoh.etar android.permission.READ_CONTACTS' } -Times 1 -Exactly
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -eq 'pm grant --user 0 ws.xsoh.etar android.permission.GET_ACCOUNTS' } -Times 1 -Exactly
    }

    It 'names a permission that Android did not grant and goes no further' {
        $script:refused = @('android.permission.GET_ACCOUNTS')
        { Initialize-CleanCalendar -Serial emulator-5560 } | Should -Throw '*android.permission.GET_ACCOUNTS*'
        Should -Invoke Initialize-CleanAgenda -Times 0
    }

    It 'refuses a different installed APK without changing any grant or the stock handler' {
        $script:installed = $true
        $script:digest = 'b' * 64
        { Initialize-CleanCalendar -Serial emulator-5560 } | Should -Throw '*installed*SHA-256*'
        Should -Invoke Install-DeviceApk -Times 0
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -match '^pm (grant|disable-user)' } -Times 0
    }

    It 'does not declare readiness when Android would still show a resolver' {
        Mock Invoke-SettingsCommand -ParameterFilter { $Command -like 'cmd package resolve-activity*' } { 'android/.ResolverActivity' }
        { Initialize-CleanCalendar -Serial emulator-5560 } | Should -Throw '*APP_CALENDAR*'
    }
}

Describe 'The pinned calendar agenda' {
    BeforeAll {
        $app = 'ws.xsoh.etar'
        $serial = 'emulator-5560'
        function AgendaFrame($Body) { "<hierarchy><node package='$app' resource-id='${app}:id/drawer_layout'>$Body</node></hierarchy>" }
        $menu = AgendaFrame "<node package='$app' resource-id='${app}:id/toolbar'><node package='$app' class='android.widget.ImageButton' content-desc='Navigate up' enabled='true' clickable='true' bounds='[0,0][80,80]'/></node>"
        $choice = AgendaFrame "<node package='$app' resource-id='${app}:id/navigation_view'><node package='$app' resource-id='${app}:id/agenda_menu_item' enabled='true' clickable='true' bounds='[20,40][100,80]'><node package='$app' text='Agenda'/></node></node>"
        $agenda = AgendaFrame "<node package='$app' resource-id='${app}:id/agenda_events_list'/>"
    }

    It 'recognizes only the pinned app toolbar and the labelled Agenda choice, and verifies the list itself' {
        (Get-CleanAgendaControl $menu $app).Tap | Should -BeExactly '40 40'
        (Get-CleanAgendaControl $choice $app).Tap | Should -BeExactly '60 60'
        (Get-CleanAgendaControl $agenda $app).Kind | Should -BeExactly 'ready'
        foreach ($wrong in $choice.Replace("text='Agenda'", "text='Settings'"), $menu.Replace($app, 'other.app'), $menu.Replace('toolbar', 'other')) {
            (Get-CleanAgendaControl $wrong $app).Kind | Should -BeExactly 'unknown'
        }
    }

    It 'provisions exact alarm access on the verified package before first launch, without entering the system settings router' {
        $script:allowed = $false
        Mock Invoke-SettingsCommand {
            switch -regex ($Command) {
                '^am start ' { if (!$script:allowed) { throw 'Etar entered system settings before provisioning.' }; 'Status: ok'; break }
                '^dumpsys activity activities' {
                    "topResumedActivity=ActivityRecord{abc u0 $app/com.android.calendar.AllInOneActivity t14}"
                    break
                }
                '^cmd appops set --user 0 ws.xsoh.etar SCHEDULE_EXACT_ALARM allow$' { $script:allowed = $true; break }
                '^cmd appops get --user 0 ws.xsoh.etar SCHEDULE_EXACT_ALARM$' { if ($script:allowed) { 'SCHEDULE_EXACT_ALARM: allow' } else { 'No operations.' }; break }
                '^input keyevent KEYCODE_HOME$' { break }
                default { throw "Unexpected command: $Command" }
            }
        }
        Mock Read-PickerScreen { $agenda }
        Initialize-CleanAgenda $serial $app
        Initialize-CleanAgenda $serial $app
        $script:allowed | Should -BeTrue
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -like 'cmd appops set*' } -Times 1 -Exactly
    }

    It 'does not launch or navigate when the granted calendar app operation cannot be verified' {
        Mock Invoke-SettingsCommand { 'No operations.' }
        { Initialize-CleanAgenda $serial $app } | Should -Throw '*exact-alarm access*'
        Should -Invoke Invoke-SettingsCommand -ParameterFilter { $Command -like 'am start*' } -Times 0
    }
}

Describe 'Initialize-CleanAvdApps' {
    BeforeEach {
        $script:steps = [System.Collections.Generic.List[string]]::new()
        $script:states = [System.Collections.Generic.Queue[string]]::new()
        Mock Find-EmulatorSerial { $null }
        Mock Start-KestrelEmulator { $script:steps.Add('start'); 'emulator-5560' }
        Mock Stop-KestrelEmulator { $script:steps.Add('stop') }
        Mock Assert-TestDevice { $script:steps.Add('device') }
        Mock Get-AcceptedTestAvd { Get-TestAvd -Name 'kestrel-api37b' }
        Mock Assert-CleanAvd { $script:steps.Add('clean before') }
        Mock Get-CleanAvdRefusal { $script:steps.Add('clean after') }
        Mock Get-ChromeFirstRunState { $script:steps.Add('check'); $script:states.Dequeue() }
        Mock Complete-ChromeFirstRun { $script:steps.Add('finish'); $script:taps }
        Mock Initialize-CleanCalendar { $script:steps.Add('calendar') }
        $script:taps = @('stay signed out')
        Mock Write-Host {}
        # The AVD's lock in a folder of the test's own.
        $script:lockFolder = Join-Path $TestDrive 'sdd'
        New-Item -ItemType Directory -Path $script:lockFolder -Force | Out-Null
        Mock Enter-AvdLock { $script:steps.Add("lock $AvdName by $Owner"); $true }
        Mock Exit-AvdLock { $script:steps.Add("unlock $AvdName") }
        Mock Test-AvdLockHeld { $true }
    }

    It 'starts the clean AVD, finishes Chrome''s first run between its clean checks, checks it again, and closes the AVD' {
        $script:states.Enqueue('finished')

        Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder $lockFolder

        $steps | Should -Be @('lock kestrel-api37b by create-avd.ps1', 'start', 'device', 'clean before', 'finish', 'check', 'calendar', 'clean after', 'stop', 'unlock kestrel-api37b')
        Should -Invoke Write-Host -ParameterFilter { $Object -like '*was not finished; it was finished signed out (stay signed out).' }
    }

    It 'only checks a running AVD whose first run is finished, and leaves it running' {
        Mock Find-EmulatorSerial { 'emulator-5560' }
        $script:taps = @()
        $script:states.Enqueue('finished')

        Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder $lockFolder

        $steps | Should -Be @('lock kestrel-api37b by create-avd.ps1', 'device', 'clean before', 'finish', 'check', 'calendar', 'clean after', 'unlock kestrel-api37b')
        Should -Invoke Write-Host -ParameterFilter { $Object -like '*was finished already.' }
    }

    It 'fails when the first run is still not finished, and closes the AVD that it started' {
        $script:states.Enqueue('not finished')

        { Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder $lockFolder } | Should -Throw -ExpectedMessage '*still not finished after the steps: stay signed out.'
        $steps[-2..-1] | Should -Be @('stop', 'unlock kestrel-api37b')
    }

    It 'does not report a ready AVD if the one it started failed its synced close' {
        Mock Stop-KestrelEmulator { 'fixture close failure' }
        $script:states.Enqueue('finished')
        { Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder $lockFolder } | Should -Throw '*fixture close failure*'
        $steps[-1] | Should -Be 'unlock kestrel-api37b'
    }

    It 'fails when the AVD is not clean afterwards' {
        Mock Get-CleanAvdRefusal { 'kestrel-api37b holds 1 Google account' }
        $script:states.Enqueue('finished')

        { Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder $lockFolder } | Should -Throw -ExpectedMessage 'kestrel-api37b holds 1 Google account'
    }

    It 'refuses the owner''s AVD and touches nothing' {
        { Initialize-CleanAvdApps -AvdName 'kestrel-api37' -LockFolder $lockFolder } | Should -Throw -ExpectedMessage 'kestrel-api37 is not a clean test AVD*'
        $steps | Should -BeNullOrEmpty
    }

    # Gate 8H-3's review: create-avd.ps1 starts and uses the AVD, so it works inside the AVD's lock, as the other device
    # scripts do.
    It 'refuses, touching nothing, while another task holds the AVD''s lock' {
        Mock Enter-AvdLock { $false }

        { Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder $lockFolder } | Should -Throw -ExpectedMessage 'Another task holds the lock of kestrel-api37b*-LockHeld*'
        $steps | Should -BeNullOrEmpty
        Should -Invoke Exit-AvdLock -Times 0 -Exactly
    }

    It 'warns, and takes no lock, when there is no lock folder, as in a clone without the controller''s files' {
        Mock Write-Warning {}
        $script:states.Enqueue('finished')

        Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder (Join-Path $TestDrive 'no-such-folder')

        Should -Invoke Enter-AvdLock -Times 0 -Exactly
        Should -Invoke Write-Warning -Times 1 -Exactly -ParameterFilter { $Message -like "*no-such-folder*, so no lock of kestrel-api37b was taken*" }
    }

    It 'with -LockHeld, checks that the caller holds the AVD''s lock, takes none and gives none back, and refuses when no one holds it' {
        $script:states.Enqueue('finished')

        Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder $lockFolder -LockHeld

        $steps[0] | Should -Be 'start'
        Should -Invoke Enter-AvdLock -Times 0 -Exactly
        Should -Invoke Exit-AvdLock -Times 0 -Exactly

        Mock Test-AvdLockHeld { $false }
        $steps.Clear()
        { Initialize-CleanAvdApps -AvdName 'kestrel-api37b' -LockFolder $lockFolder -LockHeld } | Should -Throw -ExpectedMessage '-LockHeld says that the caller holds the lock of kestrel-api37b, but*'
        $steps | Should -BeNullOrEmpty
    }
}
