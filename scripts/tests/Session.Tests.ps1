# Tests of scripts\lib\Session.ps1, which scripts\a71-session.ps1 uses. scripts\test-scripts.ps1 runs these tests in
# Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeEach with the It blocks.')]
param()

Describe 'The helpers of the A71 session' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Session.ps1"
    }

    It 'loads the dump readers that its unlock needs itself, so that a caller of Unlock-TestPhone needs only Kestrel.ps1 and Session.ps1 (plan 9C)' {
        $lib = (Resolve-Path "$PSScriptRoot\..\lib").Path
        $shell = (Get-Process -Id $PID).Path
        $found = & $shell -NoProfile -Command ". '$lib\Kestrel.ps1'; . '$lib\Session.ps1'; [bool](Get-Command Test-KeyguardShowing, Get-Wakefulness -ErrorAction SilentlyContinue | Measure-Object | Where-Object Count -eq 2)"

        "$found" | Should -BeExactly 'True'
    }

    It 'appends the time, the step and the text to the results, and creates their folder' {
        $path = Join-Path $TestDrive 'owner\session.txt'

        Add-SessionResult -Path $path -Step 'memory' -Text 'start 1: session open after 6.2 s'
        Add-SessionResult -Path $path -Step 'room' -Text '0 waits for a task'

        $lines = @(Get-Content -LiteralPath $path)
        $lines.Count | Should -Be 2
        $lines[0] | Should -Match '^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\tmemory\tstart 1: session open after 6\.2 s$'
        ($lines[1] -split "`t")[1] | Should -BeExactly 'room'
    }

    It 'takes y and yes, n and no, in any letter case, and asks again for anything else' {
        $script:answers = [System.Collections.Generic.Queue[string]]::new([string[]]@('', 'maybe', 'q', 'YES'))
        $script:asked = [System.Collections.Generic.List[string]]::new()
        $read = { param($Text) $script:asked.Add($Text); $script:answers.Dequeue() }

        Read-YesNoAnswer -Prompt 'Did it work?' -Read $read | Should -BeExactly 'y'
        $script:asked.Count | Should -Be 4
        $script:asked[0] | Should -BeExactly 'Did it work?'
        $script:asked[1] | Should -BeLike 'Type y or yes, or n or no*'
        foreach ($no in 'n', ' No ', 'NO') {
            $script:answers = [System.Collections.Generic.Queue[string]]::new([string[]]@($no))
            Read-YesNoAnswer -Prompt 'Did it work?' -Read $read | Should -BeExactly 'n'
        }
        $script:answers = [System.Collections.Generic.Queue[string]]::new([string[]]@('y'))
        Read-YesNoAnswer -Prompt 'Did it work?' -Read $read | Should -BeExactly 'y'
    }

    It 'takes the emulator''s lock only when its file does not exist, and says who took it' {
        $path = Join-Path $TestDrive 'sdd\emulator.lock'

        Enter-EmulatorLock -Path $path -Owner 'a71-providers session' | Should -BeTrue
        Enter-EmulatorLock -Path $path -Owner 'another task' | Should -BeFalse

        Get-Content -LiteralPath $path -Raw | Should -Match '^a71-providers session, since \d{4}-\d\d-\d\d \d\d:\d\d:\d\d\n$'
    }

    It 'reads the memory of a process from the line TOTAL PSS, in MB' {
        $dump = @('** MEMINFO in pid 4321 [dev.kestrel] **', '           TOTAL    99999    88888', '            TOTAL PSS:   245,678            TOTAL RSS:   300,000')

        Get-TotalPss -Dump $dump | Should -Be 240
    }

    It 'reads it from the row TOTAL of the table when there is no such line' {
        Get-TotalPss -Dump @('                 Pss  Private', '           TOTAL   152345   140000      123') | Should -Be 149
        Get-TotalPss -Dump @('No process found for: dev.kestrel') | Should -BeNullOrEmpty
    }

    It 'names the UID of a package as batterystats does' {
        $userId = Get-AppUserId -Dump @('Packages:', '  Package [dev.kestrel] (1a2b3c):', '    userId=10234')

        $userId | Should -Be 10234
        ConvertTo-UidLabel -UserId $userId | Should -BeExactly 'u0a234'
    }

    It 'reads the UID also as Android 17 prints it, and from the list of packages' {
        Get-AppUserId -Dump @('  Package [dev.kestrel] (1a2b3c):', '    appId=10331') | Should -Be 10331
        $list = @('package:dev.kestrel.test uid:10332', 'package:dev.kestrel uid:10331', 'package:dev.kestrel.testapp uid:10303')
        Get-ListedUserId -List $list -Package 'dev.kestrel' | Should -Be 10331
        Get-ListedUserId -List @('package:dev.kestrel.test uid:10332') -Package 'dev.kestrel' | Should -BeNullOrEmpty
    }

    It 'says why batterystats gave no estimate for the UID' {
        $estimates = @('  Estimated power use (mAh):', '    Capacity: 3000, Computed drain: 0, actual drain: 0')

        Get-BatteryUseGap -Dump @('Statistics since last charge:') -Uid 'u0a331' | Should -Match 'no estimates of power use'
        Get-BatteryUseGap -Dump @('  Estimated power use (mAh):') -Uid 'u0a331' | Should -Match 'no battery capacity'
        Get-BatteryUseGap -Dump ($estimates + '    UID u0a196: 0.132') -Uid 'u0a331' | Should -Match "no estimate for Kestrel's UID u0a331"
        Get-BatteryUseGap -Dump ($estimates + '    UID u0a331: 0.00339 bg: 0.00000700') -Uid 'u0a331' | Should -BeNullOrEmpty
        Get-BatteryUseGap -Dump @('  Estimated power use (mAh):', '    Capacity: 0, Computed drain: 0', '    UID u0a331: 0.1') -Uid 'u0a331' |
            Should -Match 'capacity of 0 mAh'
    }

    It 'remembers the last crash of Kestrel for the device, and how long to wait after it' {
        $path = Join-Path $TestDrive 'owner\session-state.txt'
        $crash = [datetime]::new(2026, 11, 17, 10, 0, 0, [DateTimeKind]::Utc)

        Read-SessionCrash -Path $path -Serial 'R58N12345AB' | Should -BeNullOrEmpty
        Write-SessionCrash -Path $path -Serial 'R58N12345AB' -Time $crash

        Read-SessionCrash -Path $path -Serial 'R58N12345AB' | Should -Be $crash
        Read-SessionCrash -Path $path -Serial 'emulator-5554' | Should -BeNullOrEmpty
        Get-CrashWait -LastCrash $crash -Now $crash.AddSeconds(5) | Should -Be 120
        Get-CrashWait -LastCrash $crash -Now $crash.AddSeconds(130) | Should -Be 0
        Get-CrashWait -LastCrash $null -Now $crash | Should -Be 0
    }

    It 'reads the mode of an app op from the package''s line only' {
        Get-AppOpMode -Answer @('No operations.', 'Default mode: allow') -Op RUN_ANY_IN_BACKGROUND | Should -BeNullOrEmpty
        Get-AppOpMode -Answer @('RUN_ANY_IN_BACKGROUND: allow; time=+1m2s ago') -Op RUN_ANY_IN_BACKGROUND | Should -BeExactly 'allow'
        Get-AppOpMode -Answer @('Uid mode: RUN_ANY_IN_BACKGROUND: ignore', 'RUN_ANY_IN_BACKGROUND: allow') -Op RUN_ANY_IN_BACKGROUND |
            Should -BeExactly 'allow'
    }

    It 'puts the battery restriction back as allow or ignore, never as default' {
        Get-BackgroundOpRestore -Answer @('No operations.') | Should -BeExactly 'allow'
        Get-BackgroundOpRestore -Answer @('RUN_ANY_IN_BACKGROUND: default') | Should -BeExactly 'allow'
        Get-BackgroundOpRestore -Answer @('RUN_ANY_IN_BACKGROUND: allow; time=+5s ago') | Should -BeExactly 'allow'
        Get-BackgroundOpRestore -Answer @('RUN_ANY_IN_BACKGROUND: ignore; rejectTime=+2s ago') | Should -BeExactly 'ignore'
    }

    It 'names the tests that did not pass, and tells whether a class passed' {
        $folder = Join-Path $TestDrive 'connected'
        New-Item -ItemType Directory -Force -Path $folder | Out-Null
        $xml = @(
            '<?xml version="1.0" encoding="UTF-8"?>'
            '<testsuite name="all" tests="4" failures="1" errors="0" skipped="1">'
            '  <testcase name="loadsBoth" classname="dev.kestrel.app.voice.OnnxRuntimeTogetherTest" time="1.0" />'
            '  <testcase name="hearsIt" classname="dev.kestrel.app.voice.EvalHookTest" time="1.0"><failure message="m">trace</failure></testcase>'
            '  <testcase name="speaks" classname="dev.kestrel.app.voice.SynthesizerTest" time="1.0"><skipped /></testcase>'
            '  <testcase name="counts" classname="dev.kestrel.app.voice.AppNamesTest" time="1.0" />'
            '</testsuite>'
        ) -join "`n"
        Set-Content -LiteralPath (Join-Path $folder 'TEST-device.xml') -Value $xml

        Get-UnpassedTests -Folder $folder | Should -Be @('EvalHookTest#hearsIt failed', 'SynthesizerTest#speaks skipped')
        Test-ClassPassed -Folder $folder -Class 'OnnxRuntimeTogetherTest' | Should -BeTrue
        Test-ClassPassed -Folder $folder -Class 'EvalHookTest' | Should -BeFalse
        Test-ClassPassed -Folder $folder -Class 'MissingTest' | Should -BeFalse
        @(Get-UnpassedTests -Folder (Join-Path $TestDrive 'none')).Count | Should -Be 0
    }

    It 'computes the share of the battery per hour from the estimate of batterystats' {
        $dump = @(
            'Estimated power use (mAh):'
            '    Capacity: 4500, Computed drain: 120, actual drain: 0-45'
            '    UID u0a111: 40.0 ( cpu=40.0 )'
            '    UID u0a234: 12.5 ( cpu=10.1 wakelock=0.0 audio=2.4 )'
        )

        $use = Get-BatteryUse -Dump $dump -Uid 'u0a234' -Hours 0.5

        $use.MilliampHours | Should -Be 12.5
        $use.Capacity | Should -Be 4500
        $use.PercentPerHour | Should -Be 0.56
        Get-BatteryUse -Dump $dump -Uid 'u0a999' -Hours 0.5 | Should -BeNullOrEmpty
    }

    It 'keeps only the actions of the started activities, each once' {
        $log = @(
            '11-16 22:31:36.449  1000  1234 I ActivityTaskManager: START u0 {act=android.intent.action.VOICE_COMMAND flg=0x10000000 cmp=dev.kestrel/.app.assist.AssistActivity} from uid 1002'
            '11-16 22:31:37.000  1000  1234 I ActivityTaskManager: START u0 {act=android.intent.action.VOICE_COMMAND flg=0x10000000 cmp=com.example/.Other} from uid 1002'
            '11-16 22:31:38.000  1000  1234 I ActivityTaskManager: START u0 {flg=0x10200000 cmp=com.example/.Main} from uid 10123'
            '11-16 22:31:39.000  1000  1234 I ActivityTaskManager: Displayed com.example/.Main'
        )

        Get-StartedActions -Log $log | Should -Be @('android.intent.action.VOICE_COMMAND')
    }

    It 'tells from dumpsys batterystats whether Android counted the phone as on battery' {
        Test-OnBattery -Dump @('Statistics since last charge:', '  System starts: 0, currently on battery: true') | Should -BeTrue
        Test-OnBattery -Dump @('  System starts: 0, currently on battery: false') | Should -BeFalse
        Test-OnBattery -Dump @('Can''t find service: batterystats') | Should -BeNullOrEmpty
    }

    It 'splits the holders of a role' {
        Get-RoleHolders -Text 'com.google.android.googlequicksearchbox' | Should -Be @('com.google.android.googlequicksearchbox')
        Get-RoleHolders -Text 'a.b;c.d' | Should -Be @('a.b', 'c.d')
        @(Get-RoleHolders -Text '').Count | Should -Be 0
    }

    It 'counts Kestrel''s logged failures by their fixed descriptions' {
        $log = @(
            '--------- beginning of main'
            '11-16 22:31:36.449  4321  4400 W Kestrel : The microphone failed: IllegalStateException at dev.kestrel.voice.listen.MicCapture.read'
            '11-16 22:31:36.450  4321  4400 W Kestrel : at dev.kestrel.app.listen.Listening.restartMicrophone'
            '11-16 22:32:00.000  4321  4400 W Kestrel : The microphone failed: IllegalStateException at dev.kestrel.voice.listen.MicCapture.read'
            '11-16 22:33:00.000  4321  4401 E Kestrel : A background task failed: IOException at dev.kestrel.privacy.Store.write'
        )

        $failures = @(Get-FailureDescriptions -Log $log)

        $failures.Count | Should -Be 2
        $failures[0].What | Should -BeExactly 'A background task'
        $failures[0].Count | Should -Be 1
        $failures[1].What | Should -BeExactly 'The microphone'
        $failures[1].Count | Should -Be 2
    }

    It 'keeps the class of each logged failure, as listen-check''s refused start shows it' {
        $log = @(
            '11-17 13:40:31.112  4321  4321 W Kestrel : Starting the listening service failed: android.app.ForegroundServiceStartNotAllowedException'
            '11-17 13:40:31.113  4321  4321 W Kestrel :     at android.app.Service.startForeground(Service.java:775)'
            '11-17 13:41:02.000  4321  4400 W Kestrel : Starting the listening service failed: java.lang.SecurityException'
        )

        $failures = @(Get-FailureDescriptions -Log $log)

        $failures.Count | Should -Be 2
        $failures[0].What | Should -BeExactly 'Starting the listening service'
        $failures[0].Class | Should -BeExactly 'ForegroundServiceStartNotAllowedException'
        $failures[1].Class | Should -BeExactly 'SecurityException'
        $failures[1].Count | Should -Be 1
    }
}

Describe 'The app ops that the scripts set' {
    # Android counts the mode 'default' of RUN_ANY_IN_BACKGROUND and TAKE_AUDIO_FOCUS as restricted (prototype P2), so a
    # script that puts one back must name the op's normal mode, allow or foreground, or ignore.
    It 'sets RUN_ANY_IN_BACKGROUND and TAKE_AUDIO_FOCUS only to allow, ignore or foreground' {
        $scripts = @(Get-ChildItem -Path "$PSScriptRoot\..", "$PSScriptRoot\..\lib" -Filter '*.ps1' -File)
        $lines = @($scripts | Select-String -Pattern 'appops set \S+ (RUN_ANY_IN_BACKGROUND|TAKE_AUDIO_FOCUS)\b(.*)$')

        $lines.Count | Should -BeGreaterThan 0
        foreach ($line in $lines) {
            $modes = @([regex]::Matches($line.Matches[0].Groups[2].Value, '\b(allow|ignore|foreground|default|deny|errored)\b') | ForEach-Object { $_.Value })
            $where = "$($line.Filename):$($line.LineNumber)"
            $modes.Count | Should -BeGreaterThan 0 -Because "$where must name the mode itself"
            @($modes | Where-Object { $_ -notin 'allow', 'ignore', 'foreground' }) | Should -BeNullOrEmpty -Because "$where must not set another mode"
        }
    }
}

Describe 'Android''s record of the listening service' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Session.ps1"
    }

    It 'reads the foreground from Android 13''s record, which prints no types' {
        $dump = @(
            'ACTIVITY MANAGER SERVICES (dumpsys activity services)'
            '  User 0 active services:'
            '  * ServiceRecord{b2c1d3e u0 dev.kestrel/.app.listen.ListeningService}'
            '    intent={cmp=dev.kestrel/.app.listen.ListeningService}'
            '    isForeground=true foregroundId=7101 foregroundNoti=Notification(channel=listening flags=0x6a actions=2 vis=PRIVATE)'
            '    createTime=-3m2s1ms startingBgTimeout=--'
        )

        $record = Get-ForegroundRecord -Dump $dump

        $record.Listed | Should -BeTrue
        $record.Foreground | Should -BeExactly 'true'
        $record.Types | Should -BeExactly 'not printed'
    }

    It 'reads the record as Android 14 and Android 15 to 17 print it' {
        $fourteen = Get-ForegroundRecord -Dump @(
            '  * ServiceRecord{1 u0 dev.kestrel/.app.listen.ListeningService}'
            '    isForeground=false foregroundId=7101 types=00000082 foregroundNoti=null'
        )
        # From Android 15 on, the first line names the package that last started the service before its '}'.
        $later = Get-ForegroundRecord -Dump @(
            '  * ServiceRecord{2 u0 dev.kestrel/.app.listen.ListeningService c:dev.kestrel}'
            '    intent={cmp=dev.kestrel/.app.listen.ListeningService}'
            '    isForeground=true foregroundId=7101 types=0x00000082 foregroundNoti=Notification(channel=listening flags=0x6a actions=2 vis=PRIVATE)'
        )

        $fourteen.Foreground | Should -BeExactly 'false'
        $fourteen.Types | Should -BeExactly '0x82'
        $later.Listed | Should -BeTrue
        $later.Foreground | Should -BeExactly 'true'
        $later.Types | Should -BeExactly '0x82'
    }

    It 'says when the record is missing, and reads no other service''s record' {
        $record = Get-ForegroundRecord -Dump @(
            '  * ServiceRecord{3 u0 dev.kestrel/.app.KestrelAccessibilityService}'
            '    isForeground=true foregroundId=1 foregroundNoti=null types=0x00000001'
            '  Connection bindings to services:'
        )

        $record.Listed | Should -BeFalse
        $record.Foreground | Should -BeExactly 'not printed'
        $record.Types | Should -BeExactly 'not printed'
    }
}

Describe 'The answers of the hooks voice-times and voice-counts' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Session.ps1"
    }

    It 'reads names and values, and the marks of the times' {
        $times = ConvertFrom-HookPairs -Text 'now=81234 started=tile@80012 opened=86010 reacted=wait@86500+640 stopped=none'

        $times['now'] | Should -BeExactly '81234'
        (ConvertFrom-TimeMark -Text $times['started']).Kind | Should -BeExactly 'tile'
        (ConvertFrom-TimeMark -Text $times['started']).At | Should -Be 80012
        (ConvertFrom-TimeMark -Text $times['started']).SinceSpeech | Should -BeNullOrEmpty
        (ConvertFrom-TimeMark -Text $times['reacted']).SinceSpeech | Should -Be 640
        ConvertFrom-TimeMark -Text $times['stopped'] | Should -BeNullOrEmpty
        { ConvertFrom-HookPairs -Text 'waits=1 broken' } | Should -Throw
    }
}

Describe 'The helpers of the re-checks of plan 2E' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Session.ps1"
    }

    It 'keeps the breakdown of Kestrel''s line of batterystats, without its times' {
        $dump = @(
            '  Estimated power use (mAh):'
            '    Capacity: 4500, Computed drain: 120, actual drain: 100-110'
            '    UID u0a334: 81.4 ( cpu=54.2 (13m 1s 405ms) cpu:fg=50.1 (12m 3s) wakelock=0.04 (2s 3ms) audio=12.3 (30m 0s 0ms) CUSTOM_0=0.5 ) Including smearing: 85.1'
        )

        $use = Get-BatteryUse -Dump $dump -Uid 'u0a334' -Hours 0.5

        $use.MilliampHours | Should -Be 81.4
        $use.Breakdown | Should -BeExactly 'cpu=54.2 cpu:fg=50.1 wakelock=0.04 audio=12.3 CUSTOM_0=0.5'
    }

    It 'reads the time on battery that batterystats counted, in hours' {
        Get-BatteryHours -Dump @('  Time on battery: 30m 0s 0ms (100.0%) realtime, 29m 59s 1ms (99.9%) uptime') | Should -Be 0.5
        Get-BatteryHours -Dump @('  Time on battery: 1h 0m 36s 0ms (100.0%) realtime') | Should -Be 1.01
        Get-BatteryHours -Dump @('no such line') | Should -BeNullOrEmpty
    }

    It 'gives the cost of each transcribed minute in an hour above the quiet baseline' {
        Get-BatteryCost -Baseline 0.8 -PercentPerHour 3.7 -MinutesPerHour 29 | Should -Be 0.1
        Get-BatteryCost -Baseline 0.8 -PercentPerHour 0.9 -MinutesPerHour 0 | Should -BeNullOrEmpty
    }

    It 'reads the memory categories of a process in MB' {
        $dump = @(
            '                   Pss  Private  Private  SwapPss      Rss     Heap     Heap     Heap'
            '                 Total    Dirty    Clean    Dirty    Total     Size    Alloc     Free'
            '  Native Heap   421888   421800        0        0   425000   500000   450000    50000'
            '  Dalvik Heap    10240    10000        0        0    12000    20000    10000    10000'
            '        .so mmap    37888     1000    30000        0    80000'
            '       Other mmap   215040      100   210000        0   220000'
            '          Unknown    97280    97000        0        0    98000'
            '            TOTAL  1003520   600000   300000        0  1100000   520000   460000    60000'
            ' App Summary'
            '           TOTAL PSS:  1003520            TOTAL RSS:  1100000'
        )

        $memory = Get-MemoryCategories -Dump $dump

        Format-MemoryCategories $memory | Should -BeExactly 'Native Heap 412, .so mmap 37, Other mmap 210, Unknown 95, TOTAL 980 (MB)'
        Format-MemoryCategories (Get-MemoryCategories -Dump @('No process found for: dev.kestrel')) | Should -BeExactly 'not listed'
    }

    It 'tells whether a command''s output ended with a line break from its last byte' {
        Test-EndsWithLineBreak -Answer @(' 0a') | Should -BeTrue
        Test-EndsWithLineBreak -Answer @(' 7d') | Should -BeFalse
        Test-EndsWithLineBreak -Answer @('') | Should -BeNullOrEmpty
    }

    It 'reads the time since boot in milliseconds' {
        ConvertFrom-Uptime -Text '12345.67 23456.78' | Should -Be 12345670
        { ConvertFrom-Uptime -Text 'none' } | Should -Throw
    }

    It 'lists what rose between two answers of voice-counts, without the waits and tasks' {
        $before = ConvertFrom-HookPairs -Text 'waits=1 tasks=0 lastTaskWords=0 hits=3 hit-kestrel=3 utterances=4'
        $after = ConvertFrom-HookPairs -Text 'waits=2 tasks=0 lastTaskWords=0 hits=4 hit-kestrel=4 named=1 read-name=1 utterances=5'

        Get-CountRise $before $after | Should -BeExactly 'hit-kestrel+1 named+1 read-name+1 utterances+1'
        Get-CountRise $after $after | Should -BeExactly 'none'
    }

    It 'reads the process state and the oom adj of a process' {
        $dump = @(
            '  *APP* UID 10334 ProcessRecord{1a2b3c 4321:dev.kestrel/u0a334}'
            '    oom adj: max=1001 curRaw=0 setRaw=0 cur=0 set=0'
            '    curSchedGroup=2 setSchedGroup=2 systemNoUi=false'
            '    curProcState=2 mRepProcState=2 pssProcState=2 setProcState=2'
        )

        Get-ProcessState -Dump $dump | Should -BeExactly 'procState=2 adj=0'
        Get-ProcessState -Dump @('  (nothing)') | Should -BeExactly 'not listed'
    }

    It 'keeps the default without 20 tries of each phrase and 10 minutes of speech, and says why' {
        $default = [pscustomobject]@{ Setting = 'boost=2.0 threshold=0.15'; Default = $true; Tries = @{ 'Hey Kestrel' = 5 }; Hits = @{ 'Hey Kestrel' = 5 }; Minutes = 1.6; FalseHits = @{ stop = 2 } }
        $other = [pscustomobject]@{ Setting = 'boost=3.0 threshold=0.1'; Default = $false; Tries = @{ 'Hey Kestrel' = 5 }; Hits = @{ 'Hey Kestrel' = 5 }; Minutes = 1.6; FalseHits = @{} }

        $kept = Select-SpotterWinner @($default, $other)

        $kept.Setting | Should -BeExactly 'boost=2.0 threshold=0.15'
        $kept.Reason | Should -BeLike '*at least 20 tries of each of "Kestrel", "Hey Kestrel" and "Kestrel, wake up" and 10 minutes*this run had at least 0 tries of each and 1.6 minutes'
        (Select-SpotterWinner @($other)).Setting | Should -BeNullOrEmpty
    }

    It 'keeps the setting with the most reactions among those with few false hits of each keyword, once it has the data' {
        function New-Round([string]$Setting, [bool]$Default, [int[]]$Hits, [hashtable]$FalseHits) {
            [pscustomobject]@{
                Setting = $Setting; Default = $Default; Minutes = 10.5; FalseHits = $FalseHits
                Tries = @{ 'Kestrel' = 20; 'Hey Kestrel' = 20; 'Kestrel, wake up' = 20 }
                Hits = @{ 'Kestrel' = $Hits[0]; 'Hey Kestrel' = $Hits[1]; 'Kestrel, wake up' = $Hits[2] }
            }
        }
        $default = New-Round 'boost=2.0 threshold=0.15' $true @(15, 20, 14) @{ kestrel = 0; stop = 1 }
        $more = New-Round 'boost=3.0 threshold=0.1' $false @(18, 20, 17) @{ kestrel = 2; stop = 4 }
        $most = New-Round 'boost=4.0 threshold=0.05' $false @(20, 20, 20) @{ kestrel = 3; stop = 1 }
        $tie = New-Round 'boost=3.0 threshold=0.1' $false @(15, 20, 14) @{ kestrel = 0; stop = 1 }

        (Select-SpotterWinner @($default, $more, $most)).Setting | Should -BeExactly 'boost=3.0 threshold=0.1'
        (Select-SpotterWinner @($default, $tie)).Setting | Should -BeExactly 'boost=2.0 threshold=0.15'
    }

    It 'decides the fix of barge-in from the levels and the interruptions, as plan 4E wrote down' {
        function New-Row([int]$Volume, [double]$ClipDb, [double]$EchoDb, [int]$Interrupted) {
            [pscustomobject]@{ Volume = $Volume; Max = 15; ClipDb = $ClipDb; EchoDb = $EchoDb; Tries = 4; Interrupted = $Interrupted }
        }
        $loud = @((New-Row 15 -24.2 -14.2 0), (New-Row 15 -18.1 -14.3 0), (New-Row 15 -12.3 -14.0 1), (New-Row 5 -24.2 -27.9 3), (New-Row 5 -18.1 -28.0 4), (New-Row 5 -12.3 -27.8 4))

        $volume = Get-BargeInDecision $loud
        $volume.Branch | Should -BeExactly 'volume'
        $volume.ReductionDb | Should -Be 14
        $volume.NameDb | Should -Be -24.2
        $volume.EchoDb | Should -Be -14.2
        $volume.WorkingEchoDb | Should -Be -27.9
        $volume.MarginDb | Should -Be 3.7

        (Get-BargeInDecision @((New-Row 15 -24.2 -30.0 3), (New-Row 5 -24.2 -40.0 4))).Branch | Should -BeExactly 'none'
        (Get-BargeInDecision @((New-Row 15 -24.2 -2.0 0), (New-Row 5 -12.0 -30.0 4))).Branch | Should -BeExactly 'limit'
        (Get-BargeInDecision @((New-Row 15 -24.2 -12.0 0), (New-Row 5 -12.0 -30.0 2))).Branch | Should -BeExactly 'blocked'
        (Get-BargeInDecision @([pscustomobject]@{ Volume = 15; Max = 15; ClipDb = $null; EchoDb = -12.0; Tries = 1; Interrupted = 0 })).Branch | Should -BeExactly 'unmeasured'
    }

    It 'measures barge-in at the owner''s assistant volume and at 2, 3 and 4 below it, never below 1 and never twice' {
        Get-BargeInVolumes 7 | Should -Be @(7, 5, 4, 3)
        Get-BargeInVolumes 3 | Should -Be @(3, 1)
        Get-BargeInVolumes 1 | Should -Be @(1)
    }
}

Describe 'The host audio input of kestrel-api37 in the dry runs' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        . "$PSScriptRoot\..\lib\Session.ps1"
        # Set-EmulatorHostMicrophone runs adb through Get-Adb of scripts\lib\Kestrel.ps1; the tests give it this stand-in,
        # which answers the console's commands as the emulator does.
        function Get-Adb { 'Invoke-FakeConsole' }
        function Invoke-FakeConsole {
            $console.Calls.Add(($args -join ' '))
            if ($args[4] -eq 'name') { return @($console.Name, 'OK') }
            if ($args[4] -in 'hostmicon', 'hostmicoff') { return $console.Answer }
            @('KO:  bad sub-command')
        }
    }

    BeforeEach {
        $console = @{ Name = 'kestrel-api37'; Answer = @('OK'); Calls = [System.Collections.Generic.List[string]]::new() }
        # As Assert-TestDevice accepts kestrel-api37.
        $KestrelTestDevices['emulator-5554'] = @{ Property = 'ro.boot.qemu.avd_name'; Pattern = 'kestrel-api37'; Avd = Get-OwnerAvd }
    }

    It 'turns it off and on through the emulator''s console' {
        Set-EmulatorHostMicrophone -Serial 'emulator-5554' -On $false
        Set-EmulatorHostMicrophone -Serial 'emulator-5554' -On $true

        @($console.Calls) | Should -Be @('-s emulator-5554 emu avd name', '-s emulator-5554 emu avd hostmicoff', '-s emulator-5554 emu avd name', '-s emulator-5554 emu avd hostmicon')
    }

    It 'refuses every device but a shared test AVD, before any change' {
        foreach ($name in 'zoran', 'kestrel-api37-old', 'kestrel-release-test') {
            $console.Name = $name
            { Set-EmulatorHostMicrophone -Serial 'emulator-5554' -On $false } | Should -Throw 'emulator-5554 is not a test AVD.'
        }
        { Set-EmulatorHostMicrophone -Serial 'R58N66RVD7Z' -On $false } | Should -Throw 'R58N66RVD7Z is not a test AVD.'
        @($console.Calls | Where-Object { $_ -like '*hostmic*' }).Count | Should -Be 0
    }

    It 'fails when the console does not take the command' {
        $console.Answer = @('KO:  bad sub-command')

        { Set-EmulatorHostMicrophone -Serial 'emulator-5554' -On $false } | Should -Throw 'The emulator''s console did not take ''avd hostmicoff''.'
    }

    It 'reads the start state: off without a window unless the option -allow-host-audio is given, and the window''s checkbox in AVD.conf with one' {
        $line = 'qemu-system-x86_64-headless.exe -avd kestrel-api37 -no-window'
        Get-EmulatorStartMicrophone -WindowType headless -CommandLine $line -AvdSettings @('[perAvd]', 'mic\allow_real_audio=true') | Should -BeFalse
        Get-EmulatorStartMicrophone -WindowType headless -CommandLine "$line -allow-host-audio" -AvdSettings @() | Should -BeTrue
        Get-EmulatorStartMicrophone -WindowType headless -CommandLine "$line -allow-host-audio-x" -AvdSettings @() | Should -BeFalse

        Get-EmulatorStartMicrophone -WindowType qtwindow -CommandLine '' -AvdSettings @('[perAvd]', 'mic\available=false', 'mic\allow_real_audio=true') | Should -BeTrue
        Get-EmulatorStartMicrophone -WindowType qtwindow -CommandLine '' -AvdSettings @('[perAvd]', 'mic\allow_real_audio=false') | Should -BeFalse
        Get-EmulatorStartMicrophone -WindowType qtwindow -CommandLine '' -AvdSettings @('[other]', 'mic\allow_real_audio=true') | Should -BeFalse
        Get-EmulatorStartMicrophone -WindowType qtwindow -CommandLine '' -AvdSettings @() | Should -BeFalse
        { Get-EmulatorStartMicrophone -WindowType '' -CommandLine '' -AvdSettings @() } | Should -Throw 'Unknown window type*'
    }

    It 'turns it off for a dry run, with a restore that puts back the state that the emulator started with' {
        $registered = [System.Collections.Generic.List[object]]::new()
        function Register-Restore([string]$What, [string]$ByHand, $Data, [scriptblock]$Action) {
            $restore = [pscustomobject]@{ What = $What; ByHand = $ByHand; Data = $Data; Action = $Action }
            $registered.Add($restore)
            $restore
        }
        foreach ($on in $false, $true) {
            $registered.Clear()
            $console.Calls.Clear()
            function Get-EmulatorHostMicrophone { $on }

            $restore = Disable-EmulatorHostMicrophone -Serial 'emulator-5554'

            $restore | Should -Be $registered[0]
            $command = if ($on) { 'hostmicon' } else { 'hostmicoff' }
            $registered[0].ByHand | Should -Be "Run: & 'Invoke-FakeConsole' -s emulator-5554 emu avd $command"
            @($console.Calls) | Should -Be @('-s emulator-5554 emu avd name', '-s emulator-5554 emu avd hostmicoff')
            & $registered[0].Action $registered[0].Data
            $console.Calls[-1] | Should -Be "-s emulator-5554 emu avd $command"
        }
    }
}

Describe 'The owner''s settings and the test PIN' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Session.ps1"
    }

    It 'reads the owner''s settings for the A71 sessions, with defaults for a missing file or field, and refuses a bad number' {
        $path = Join-Path $TestDrive 'a71-config.json'
        Set-Content -LiteralPath $path -Value '{"callNumber": "064 123-4567", "testContacts": true, "speakerTargetDb": -30, "pin": "2468", "later": {"plan": 5}}'

        $config = Read-A71Config $path

        $config.CallNumber | Should -BeExactly '0641234567'
        $config.TestContacts | Should -BeTrue
        $config.SpeakerTargetDb | Should -Be -30
        ($config | Out-String) | Should -Not -Match '2468'
        $config.PSObject.Properties.Name | Should -Not -Contain 'pin'
        $config.later.plan | Should -Be 5
        $missing = Read-A71Config (Join-Path $TestDrive 'none.json')
        $missing.CallNumber | Should -BeNullOrEmpty
        $missing.TestContacts | Should -BeFalse
        $missing.SpeakerTargetDb | Should -Be -26
        Set-Content -LiteralPath $path -Value '{"callNumber": "112"}'
        { Read-A71Config $path } | Should -Throw '*callNumber must have 5 to 15 digits.'
    }

    It 'checks the A71''s test PIN, and says what is missing without the PIN' {
        $path = Join-Path $TestDrive 'a71-config.json'
        Set-Content -LiteralPath $path -Value '{"pin": "024680", "callNumber": "0641234567"}'

        Send-TestPin -ConfigPath $path -CheckOnly | Should -BeNullOrEmpty
        { Send-TestPin -ConfigPath (Join-Path $TestDrive 'none.json') -CheckOnly } | Should -Throw '*test PIN is missing, because*does not exist*key "pin"*'
        Set-Content -LiteralPath $path -Value '{"callNumber": "0641234567"}'
        { Send-TestPin -ConfigPath $path -CheckOnly } | Should -Throw '*has no key "pin"*'
        Set-Content -LiteralPath $path -Value '{"pin": "12ab"}'
        $message = try { Send-TestPin -Serial 'R58N' -ConfigPath $path } catch { $_.Exception.Message }
        $message | Should -Match 'must be 4 to 16 digits'
        $message | Should -Not -Match '12ab'
        # A number: PowerShell 7 refuses the leading zero, and Windows PowerShell 5.1 would read another PIN. A file that is
        # not JSON: the parser's error repeats the text, in either shell.
        $Error.Clear()
        foreach ($text in '{"pin": 024680}', '{"pin": 2468}', '{"pin": "2468" "callNumber"}') {
            Set-Content -LiteralPath $path -Value $text
            $message = try { Send-TestPin -ConfigPath $path -CheckOnly } catch { $_.Exception.Message }
            $message | Should -Match 'quotes'
            $message | Should -Not -Match '2468'
            $message = try { Read-A71Config $path } catch { $_.Exception.Message }
            $message | Should -Not -Match '2468'
        }
        # PowerShell keeps the records of caught errors in $Error.
        @($Error | ForEach-Object { $_ | Out-String; "$($_.Exception.Message)"; "$($_.TargetObject)" }) -join "`n" | Should -Not -Match '2468'
    }

    Context 'The unlock with the test PIN' {
        BeforeAll {
            . "$PSScriptRoot\..\lib\Kestrel.ps1"
            . "$PSScriptRoot\..\lib\Oracle.ps1"
            . "$PSScriptRoot/ScriptLibrary.ps1"
            # A phone that Assert-TestDevice accepted, without asking a device.
            $KestrelTestDevices['R58N'] = [pscustomobject]@{ Property = 'ro.product.model'; Pattern = 'SM-A715F*' }
            # A fake adb that fails and repeats its whole command, its arguments and its standard input, in its error and its
            # output, as adb can.
            $fake = Join-Path $TestDrive 'failing-adb.ps1'
            Set-Content -LiteralPath $fake -Value '$text = [Console]::In.ReadToEnd(); [Console]::Error.WriteLine("error: closed while running: $($args -join '' '') $text"); [Console]::Out.WriteLine($text); exit 1'
            $fakeAdb = Join-Path $TestDrive 'failing-adb.cmd'
            New-TestScriptLauncher -Path $fakeAdb -Script $fake
            # The owner's configuration with the test PIN.
            $config = Join-Path $TestDrive 'pin-config.json'
            Set-Content -LiteralPath $config -Value '{"pin": "2468"}'
        }

        BeforeEach {
            Mock Start-Sleep { }
            $script:TestPinRefused = $false
            # Keyguard: 'true', 'false' or 'unknown' (no line in the dump); Occluded: whether an activity shows over it;
            # Pad: whether the PIN pad's entry shows; PadAfterSwipe: whether a swipe up brings it up.
            $phone = @{ Keyguard = 'true'; Occluded = 'false'; Pad = $true; PadAfterSwipe = $false; Typed = 0; Commands = [System.Collections.Generic.List[string]]::new() }
            Mock Invoke-SettingsCommand {
                $phone.Commands.Add($Command)
                if ($Command -like 'input swipe *' -and $phone.PadAfterSwipe) { $phone.Pad = $true }
                if ($Command -eq 'dumpsys activity activities') {
                    if ($phone.Keyguard -ne 'unknown') { "  mKeyguardShowing=$($phone.Keyguard)" } else { '  (no keyguard line)' }
                    "    Occluded=$($phone.Occluded) DismissingKeyguardActivity=null at display=0"
                }
                if ($Command -like 'uiautomator dump*') { if ($phone.Pad) { '1' } else { '0' } }
                if ($Command -eq 'wm size') { 'Physical size: 1080x2400' }
            }
        }

        It 'keeps the phone awake around its body and puts the stay-awake setting back, also when the body fails' {
            foreach ($previous in '4', 'null') {
                $commands = [System.Collections.Generic.List[string]]::new()
                Mock Invoke-SettingsCommand {
                    $commands.Add($Command)
                    if ($Command -eq 'settings get global stay_on_while_plugged_in') { $previous }
                }
                { Use-StayAwake -Serial 'R58N' -Body { $commands.Add('body'); throw 'Synthetic stop' } } | Should -Throw '*Synthetic stop*'
                $restore = if ($previous -eq 'null') { 'settings delete global stay_on_while_plugged_in' } else { 'settings put global stay_on_while_plugged_in 4' }
                $commands | Should -Be @('settings get global stay_on_while_plugged_in', 'svc power stayon true', 'body', $restore)
            }
            Mock Invoke-SettingsCommand { 'Exception' }
            { Use-StayAwake -Serial 'R58N' -Body { throw 'must not run' } } | Should -Throw 'Cannot read the stay-awake setting.'
        }

        It 'types the PIN once, after a fresh wake and a swipe that brings up the PIN pad' {
            Mock Send-TestPin { if (-not $CheckOnly) { if (-not $phone.Pad) { return $false }; $phone.Typed++; $phone.Keyguard = 'false' } }
            $phone.Pad = $false
            $phone.PadAfterSwipe = $true

            Unlock-TestPhone -Serial 'R58N' -ConfigPath $config | Should -BeTrue

            $phone.Typed | Should -Be 1
            @($phone.Commands | Where-Object { $_ -match '2468' }).Count | Should -Be 0
            # One UI turns its lock screen off about 10 s after the screen came on, so the swipe follows a fresh wake.
            $sleep = $phone.Commands.IndexOf('input keyevent KEYCODE_SLEEP')
            $swipe = [array]::IndexOf(@($phone.Commands | ForEach-Object { $_ -like 'input swipe *' }), $true)
            $sleep | Should -BeGreaterThan -1
            $phone.Commands.LastIndexOf('input keyevent KEYCODE_WAKEUP') | Should -BeGreaterThan $sleep
            $swipe | Should -BeGreaterThan $phone.Commands.LastIndexOf('input keyevent KEYCODE_WAKEUP')
            $phone.Commands.IndexOf('wm dismiss-keyguard') | Should -BeGreaterThan $swipe
            Unlock-TestPhone -Serial 'R58N' -ConfigPath $config | Should -BeTrue
            $phone.Typed | Should -Be 1
        }

        It 'tries three times when the PIN pad does not come up, and types nothing' {
            Mock Send-TestPin { if (-not $CheckOnly) { if (-not $phone.Pad) { return $false }; $phone.Typed++; $phone.Keyguard = 'false' } }
            $phone.Pad = $false

            Unlock-TestPhone -Serial 'R58N' -ConfigPath $config | Should -BeFalse

            $phone.Typed | Should -Be 0
            @($phone.Commands | Where-Object { $_ -like 'input swipe *' }).Count | Should -Be 3
            # Nothing was typed, so a later unlock may type.
            $script:TestPinRefused | Should -BeFalse
            $phone.PadAfterSwipe = $true
            Unlock-TestPhone -Serial 'R58N' -ConfigPath $config | Should -BeTrue
            $phone.Typed | Should -Be 1
        }

        It 'types nothing and does not swipe when Android does not say clearly that the keyguard shows, or an activity shows over it' {
            Mock Send-TestPin { if (-not $CheckOnly) { $phone.Typed++ } }
            $phone.Keyguard = 'unknown'

            Unlock-TestPhone -Serial 'R58N' -ConfigPath $config | Should -BeFalse
            $phone.Keyguard = 'true'
            $phone.Occluded = 'true'
            Unlock-TestPhone -Serial 'R58N' -ConfigPath $config | Should -BeFalse

            $phone.Typed | Should -Be 0
            @($phone.Commands | Where-Object { $_ -like 'input swipe *' -or $_ -eq 'input keyevent KEYCODE_SLEEP' }).Count | Should -Be 0
        }

        It 'types a PIN that did not unlock the phone only once in the run' {
            Mock Send-TestPin { if (-not $CheckOnly) { $phone.Typed++ } }

            { Unlock-TestPhone -Serial 'R58N' -ConfigPath $config } | Should -Throw 'the unlock failed'
            { Unlock-TestPhone -Serial 'R58N' -ConfigPath $config } | Should -Throw '*earlier in this run*'

            $phone.Typed | Should -Be 1
        }

        It 'says only that the unlock failed when adb fails, and no output, warning, error or record of $Error holds the PIN' {
            Mock Get-Adb { $fakeAdb }
            $Error.Clear()

            $output = & {
                try { Unlock-TestPhone -Serial 'R58N' -ConfigPath $config } catch { $_; $_.Exception.Message; $_.ScriptStackTrace }
                try { Unlock-TestPhone -Serial 'R58N' -ConfigPath $config } catch { $_; $_.Exception.Message }
            } *>&1 | Out-String

            $output | Should -Match 'the unlock failed'
            $output | Should -Not -Match '2468'
            $Error.Count | Should -BeGreaterThan 0
            @($Error | ForEach-Object { $_ | Out-String; "$($_.Exception.Message)"; "$($_.TargetObject)" }) -join "`n" | Should -Not -Match '2468'
        }

        It 'gives adb the typing on its standard input, never as an argument, and without a byte-order mark' {
            # The fake adb logs its arguments, the first three bytes of its standard input in hexadecimal, and the input.
            Set-Content -LiteralPath (Join-Path $TestDrive 'echo-adb.ps1') -Value ('$in = [Console]::OpenStandardInput(); $bytes = New-Object IO.MemoryStream; $in.CopyTo($bytes); $bytes = $bytes.ToArray(); ' +
                '$head = -join @($bytes | Select-Object -First 3 | ForEach-Object { $_.ToString(''x2'') }); $text = (New-Object Text.UTF8Encoding $false).GetString($bytes); ' +
                'Set-Content -LiteralPath $env:KESTREL_FAKE_ADB_LOG -Value (($args -join '' '') + "`n" + $head + "`n" + $text); "kestrel-pin-sent"; exit 0')
            $echoAdb = Join-Path $TestDrive 'echo-adb.cmd'
            New-TestScriptLauncher -Path $echoAdb -Script (Join-Path $TestDrive 'echo-adb.ps1')
            $log = Join-Path $TestDrive 'echo-adb.log'
            $env:KESTREL_FAKE_ADB_LOG = $log
            Mock Get-Adb { $echoAdb }
            # As on CI's Windows PowerShell 5.1: UTF-8 with a byte-order mark, whose .NET Framework writes the mark at the
            # start of a process's standard input. Without a console the input encoding cannot change, and stays.
            $inputEncoding = [Console]::InputEncoding
            $outputEncoding = $OutputEncoding
            try {
                $OutputEncoding = [System.Text.Encoding]::UTF8
                try { [Console]::InputEncoding = [System.Text.Encoding]::UTF8 } catch { Write-Verbose 'This shell has no console.' }
                Send-TestPin -Serial 'R58N' -ConfigPath $config | Should -BeTrue
            } finally {
                try { [Console]::InputEncoding = $inputEncoding } catch { Write-Verbose 'This shell has no console.' }
                $OutputEncoding = $outputEncoding
                Remove-Item Env:\KESTREL_FAKE_ADB_LOG
            }

            $lines = @(Get-Content -LiteralPath $log)
            $lines[0].Trim() | Should -BeExactly '-s R58N shell'
            $lines[1] | Should -Not -BeExactly 'efbbbf'
            $lines = @($lines[0]) + @($lines | Select-Object -Skip 2)
            # The device check, the last look at the PIN pad and the typing go in one shell call.
            ($lines -join "`n") | Should -Match '^-s R58N shell\s+case .*uiautomator dump .*grep -c .*input text 2468 && .*esac'
            # The field is emptied first: with One UI's PIN that confirms itself at its last digit, a digit left in the
            # field would make the typed PIN a wrong one.
            ($lines -join "`n") | Should -Match 'input keyevent (KEYCODE_DEL ){8}&& input text 2468 &&'
        }
    }
}

Describe 'An "isn''t responding" dialog that has the focus' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        . "$PSScriptRoot\..\lib\Session.ps1"
        . "$PSScriptRoot\..\lib\Oracle.ps1"
    }

    BeforeEach {
        Mock Start-Sleep { }
        # Anr: the app that the dialog names, or $null without one; Button: whether the dump finds "Close app"; Closes:
        # whether a tap on it closes the dialog.
        $phone = @{ Anr = 'com.android.chrome'; Button = $true; Closes = $true; Commands = [System.Collections.Generic.List[string]]::new() }
        Mock Invoke-SettingsCommand {
            $phone.Commands.Add($Command)
            if ($Command -eq 'dumpsys window') {
                if ($phone.Anr) { "  mCurrentFocus=Window{5c1 u0 Application Not Responding: $($phone.Anr)}" } else { '  mCurrentFocus=Window{4a8 u0 com.android.settings/com.android.settings.Settings}' }
            }
            if ($Command -like 'uiautomator dump *' -and $phone.Button) { 'id/aerr_close" class="android.widget.Button" package="android" content-desc="" bounds="[48,1300][1032,1420]"' }
            if ($Command -like 'input tap *' -and $phone.Closes) { $phone.Anr = $null }
        }
    }

    It 'closes the dialog with "Close app" and says so, and does nothing when no such dialog has the focus' {
        Close-AnrDialog -Serial 'R58N' | Should -BeExactly 'an "isn''t responding" dialog of com.android.chrome had the focus, and the script closed it with "Close app"'
        $phone.Commands | Should -Contain 'input tap 540 1360'
        # The hierarchy is read in the shell's folder, and deleted on the phone.
        @($phone.Commands | Where-Object { $_ -like 'uiautomator dump /data/local/tmp/*; rm -f /data/local/tmp/*' }).Count | Should -Be 1

        $phone.Commands.Clear()
        Close-AnrDialog -Serial 'R58N' | Should -BeNullOrEmpty
        @($phone.Commands) | Should -Be @('dumpsys window')
    }

    It 'says when the dialog has no "Close app", or stays after the tap' {
        $phone.Button = $false
        Close-AnrDialog -Serial 'R58N' | Should -BeExactly 'an "isn''t responding" dialog of com.android.chrome had the focus, and the script found no "Close app" on it, so the checks after it may fail'
        @($phone.Commands | Where-Object { $_ -like 'input tap *' }).Count | Should -Be 0

        $phone.Button = $true
        $phone.Closes = $false
        Close-AnrDialog -Serial 'R58N' | Should -BeExactly 'an "isn''t responding" dialog of com.android.chrome had the focus, and a dialog still had it after the script tapped "Close app", so the checks after it may fail'
    }
}
Describe 'An item of the owner''s' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Watchdog.ps1"
        . "$PSScriptRoot\..\lib\Session.ps1"
    }
    BeforeEach {
        Mock Write-OwnerConsole { }
        Mock Write-Host { }
        Mock Invoke-Beep { }
    }

    It 'rejects an arbitrary dry answer before it can reach the log' {
        { Request-OwnerItemAnswer -Prompt 'Test item' -DryRunAnswer 'private fixture' -DryRun } | Should -Throw
        Should -Invoke Write-Host -Times 0 -Exactly
    }

    It 'asks the owner, after a beep, and reads Enter as go, s or skip as skip, and q as quit' {
        $typed = [System.Collections.Generic.Queue[string]]::new([string[]]@('', ' S ', 'skip', 'Q', 'done'))
        Mock Read-OwnerAnswer { $typed.Dequeue() }

        foreach ($expected in 'go', 'skip', 'skip', 'quit', 'go') {
            Request-OwnerItemAnswer -Prompt 'Unlock the A71' -DryRunAnswer 'skip' | Should -BeExactly $expected
        }
        Should -Invoke Invoke-Beep -Times 5 -Exactly
        Should -Invoke Read-OwnerAnswer -Times 5 -Exactly -ParameterFilter { $Prompt -eq 'Your answer' }
    }
}

Describe 'A lock whose file another job holds open' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Repository.ps1"
        . "$PSScriptRoot\..\lib\TestAvds.ps1"
        . "$PSScriptRoot\..\lib\Session.ps1"
    }
    BeforeEach {
        $folder = Join-Path $TestDrive "locks-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path $folder | Out-Null
        Mock Get-LockFolder { $folder }
        $path = Join-Path $folder 'gradle.lock'
    }

    It 'names the owner that a writer which shares the file wrote, and waits for it' {
        [IO.File]::WriteAllText($path, "other-job, since 2026-12-26 10:00:00`n")
        $held = [IO.FileStream]::new($path, [IO.FileMode]::Open, [IO.FileAccess]::Write, [IO.FileShare]::ReadWrite)
        try {
            { Set-JobLock gradle 'test-job' -TimeoutSeconds 1 } | Should -Throw 'Timed out after 1 seconds waiting for gradle, held by other-job.'
        } finally { $held.Dispose() }
    }

    It 'waits for a writer that shares the file with no reader' {
        $held = [IO.FileStream]::new($path, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
        try {
            { Set-JobLock gradle 'test-job' -TimeoutSeconds 1 } | Should -Throw 'Timed out after 1 seconds waiting for gradle, held by a job that is writing the lock.'
        } finally { $held.Dispose() }
    }
}

# Plan 9B, 26 December 2026: Gradle.Tests' lock test failed with "Timed out waiting to inspect gradle.", because every
# lock folder shared this computer's one job-lock mutex, which a live benchmark run looked at while it waited for its
# Gradle lock. No test may wait for, or take, a lock of this computer.
Describe 'The locks of the tests' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Repository.ps1"
        . "$PSScriptRoot\..\lib\TestAvds.ps1"
        . "$PSScriptRoot\..\lib\Session.ps1"
        . "$PSScriptRoot\..\lib\EmulatorCapacity.ps1"
        . "$PSScriptRoot\ScriptLibrary.ps1"
        $machineWide = 'Global' + [char]92
        $separator = [IO.Path]::DirectorySeparatorChar
        # The test files, without the run logs that some tests leave.
        $testFiles = @(Get-ChildItem -LiteralPath $PSScriptRoot -File -Include '*.ps1', '*.psd1', '*.cs' -Recurse |
                Where-Object { $_.FullName -notlike "*${separator}run-logs${separator}*" })
    }

    It 'gives a lock folder a job-lock mutex of its own, so that a test''s folder never waits for another folder''s locks' {
        $theirs = Join-Path $TestDrive 'their locks'
        $ours = Join-Path $TestDrive 'our locks'
        New-Item -ItemType Directory -Path $theirs, $ours -Force | Out-Null
        $held = Join-Path $TestDrive 'held.txt'
        $name = Get-JobLockMutexName -Folder $theirs
        $command = "`$m = [Threading.Mutex]::new(`$false, '$name'); `$null = `$m.WaitOne(); [IO.File]::WriteAllText('$held', 'held'); Start-Sleep -Seconds 30"
        $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
        $holder = Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList '-NoProfile', '-EncodedCommand', $encoded -PassThru
        try {
            $deadline = [DateTime]::UtcNow.AddSeconds(30)
            while (-not (Test-Path -LiteralPath $held) -and [DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 50 }
            $held | Should -Exist
            Mock Get-LockFolder { $ours }

            Set-JobLock gradle 'test-job' -TimeoutSeconds 1 | Should -BeTrue
            Set-JobLock gradle 'test-job' -Release
        } finally {
            Stop-Process -Id $holder.Id -ErrorAction SilentlyContinue
            $holder.WaitForExit()
            $holder.Dispose()
        }
        Get-JobLockMutexName -Folder $ours | Should -Not -Be $name
        Get-JobLockMutexName -Folder "$ours$separator" | Should -BeExactly (Get-JobLockMutexName -Folder $ours)
    }

    It 'gives every copy of the library its own locks of the emulator starts and of the Gradle runs' {
        $names = foreach ($copy in 'copy', 'again') {
            Copy-ScriptLibrary -Root (Join-Path $TestDrive $copy)
            & {
                . (Join-Path $TestDrive "$copy\scripts\lib\EmulatorCapacity.ps1")
                , @($EmulatorStartLockName, $GradleRunLockName)
            }
        }

        $names[0][0] | Should -Not -BeIn @($EmulatorStartLockName, $names[1][0])
        $names[0][1] | Should -Not -BeIn @($GradleRunLockName, $names[1][1])
        @($names | ForEach-Object { $_ } | Where-Object { $_.StartsWith($machineWide) }) | Should -BeNullOrEmpty
    }

    It 'names no lock of this computer in any test' {
        $production = @($EmulatorStartLockName, $GradleRunLockName, (Get-JobLockMutexName -Folder (Get-LockFolder)), $machineWide)
        $found = foreach ($file in $testFiles) {
            $text = [IO.File]::ReadAllText($file.FullName)
            foreach ($name in $production) {
                if ($text.IndexOf($name, [StringComparison]::OrdinalIgnoreCase) -ge 0) { "$($file.Name) names $name" }
            }
        }
        @($found) | Should -BeNullOrEmpty
    }

    It 'takes every lock of the library in a place of the test''s own' {
        $found = foreach ($file in @($testFiles | Where-Object Extension -eq '.ps1')) {
            $tokens = $null
            $errors = $null
            $tree = [System.Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$tokens, [ref]$errors)
            $text = [IO.File]::ReadAllText($file.FullName)
            $commands = @($tree.FindAll({ param($n) $n -is [System.Management.Automation.Language.CommandAst] }, $true))
            $mocked = @($commands | Where-Object { $_.GetCommandName() -ceq 'Mock' -and $_.CommandElements.Count -gt 1 } | ForEach-Object { "$($_.CommandElements[1])" })
            $called = @($commands | ForEach-Object { $_.GetCommandName() } | Where-Object { $_ })
            $assigned = @($tree.FindAll({ param($n) $n -is [System.Management.Automation.Language.AssignmentStatementAst] }, $true) | ForEach-Object { "$($_.Left)" })
            # The locks of this computer that the library names in a variable, which a test sets to a name of its own.
            foreach ($lock in @(@{ Command = 'Use-EmulatorStartLock'; Name = '$EmulatorStartLockName' }, @{ Command = 'Invoke-GradleRunGuard'; Name = '$GradleRunLockName' })) {
                if ($called -ccontains $lock.Command -and $mocked -cnotcontains $lock.Command -and $assigned -cnotcontains $lock.Name) {
                    "$($file.Name) calls $($lock.Command) without a $($lock.Name) of its own"
                }
            }
            # The job locks, in the lock folder (Get-LockFolder), which a test mocks or makes in a repository of its own.
            $takesJobLock = @($called | Where-Object { $_ -cin 'Set-JobLock', 'Invoke-JobLock' }).Count -or $text -match 'lock\.ps1'
            if ($takesJobLock -and $mocked -cnotcontains 'Get-LockFolder' -and $text -notmatch '\binit -q\b') {
                "$($file.Name) takes a job lock outside a lock folder of its own"
            }
            # A copy of the library that Copy-ScriptLibrary did not make gets its own locks from Use-TestLockNames.
            if ($file.Name -cne 'ScriptLibrary.ps1' -and $text -match 'Copy-Item\b[^\r\n]*[\\/]lib[''"]\)?\s+-Destination' -and $called -cnotcontains 'Use-TestLockNames') {
                "$($file.Name) copies the library without locks of its own"
            }
        }
        @($found) | Should -BeNullOrEmpty
    }
}
