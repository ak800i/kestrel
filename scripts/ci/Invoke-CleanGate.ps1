# One ephemeral hosted VM, one clean twin, one pinned gate. No free-form device, Gradle task or eval argument.
#Requires -Version 7.3
param([Parameter(Mandatory)][string]$Gate, [Parameter(Mandatory)][string]$Evidence)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/CleanGate.ps1"
. "$PSScriptRoot/../lib/Kestrel.ps1"
. "$PSScriptRoot/../lib/Session.ps1"
. "$PSScriptRoot/../lib/DeviceGuard.ps1"
. "$PSScriptRoot/../lib/Repository.ps1"
. "$PSScriptRoot/../lib/CleanAvdApps.ps1"

function Invoke-GateScript([string]$Name, [string[]]$Arguments) {
    & pwsh -NoProfile -File (Join-Path $scripts $Name) @Arguments | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "$Name failed with exit $LASTEXITCODE." }
}

function Assert-GateDevice {
    if ((Find-EmulatorOnPort $avd.Port) -cne $avd.Name) { throw 'The console no longer identifies the clean twin.' }
    Assert-TestDevice -Serial $serial -Needs clean
    if ((Get-AcceptedTestAvd -Serial $serial).Name -cne $avd.Name) { throw 'The Android device is not the clean twin.' }
    Assert-CleanAvd -Serial $serial
}

function Write-ClockSetupEvidence([string]$FileName = 'clock-after-restore.json') {
    # Never inspect during an evaluation. The standalone layout gate has a fresh AVD and never installs a fixture.
    Assert-GateDevice
    try {
        Invoke-SettingsCommand -Serial $serial -Command 'am start -W -a android.intent.action.SHOW_ALARMS -p com.google.android.deskclock' | Out-Null
        $call = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $serial, 'exec-out', 'uiautomator', 'dump', '/dev/tty' -TimeoutSeconds 30
        if (-not $call.Completed -or $call.ExitCode -ne 0) { throw 'Clock did not return a hierarchy within the probe deadline.' }
        Get-CleanClockLayout $call.Output | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $Evidence $FileName)
    } finally { Invoke-SettingsCommand -Serial $serial -Command 'input keyevent KEYCODE_HOME' | Out-Null }
}

function Invoke-CalendarDeclineProbe([switch]$ReadOnly) {
    Assert-GateDevice
    $record = Join-Path $Evidence 'calendar-decline.txt'
    try {
        $launch = Invoke-SettingsCommand -Serial $serial -Command 'am start -W -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR -p com.google.android.calendar'
        if (-not ($launch -match '^Status:\s*ok\s*$')) { throw 'Could not open the registered calendar handler for the signed-out check.' }
        $deadline = (Get-Date).AddSeconds(20)
        do {
            $front = Get-CleanCalendarFront @(Invoke-SettingsCommand -Serial $serial -Command 'dumpsys activity activities')
            if (Test-CleanCalendarBack $front @()) { break }
            Start-Sleep -Seconds 1
        } while ((Get-Date) -lt $deadline)
        "before=$front" | Set-Content $record
        if ($front -cne 'calendar' -and -not (Test-CleanCalendarBack $front @())) { throw 'Neither Calendar nor a recorded account screen was in front; no Back was sent.' }
        # A navigation input is not idempotent. Never replay it after a lost answer or twice on the same activity.
        $seen = @()
        while (Test-CleanCalendarBack $front $seen) {
            $seen += $front
            $choice = Wait-CleanCalendarChoice $front {
                $call = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $serial, 'exec-out', 'uiautomator', 'dump', '/dev/tty' -TimeoutSeconds 15
                if (-not $call.Completed -or $call.ExitCode) { throw 'Could not read the public account choices.' }
                if ($Gate -ceq '9a-calendar-form' -and $call.Output -cmatch '(?s)<hierarchy\b.*?</hierarchy>') {
                    $controls = @(Get-CalendarFirstRunEvidence $call.Output)
                    ConvertTo-Json -InputObject $controls | Set-Content (Join-Path $Evidence 'calendar-control-ids.json')
                }
                $call.Output
            } { Get-CleanCalendarFront @(Invoke-SettingsCommand -Serial $serial -Command 'dumpsys activity activities') } (Get-Date).AddSeconds(30)
            if ($choice.Page) { $choice.Page | ConvertTo-Json | Set-Content (Join-Path $Evidence "calendar-options-$front.json") }
            "choice=$($choice.Action) samples=$($choice.Samples) unreadable=$($choice.Unreadable)" | Add-Content $record
            if ($choice.Action -ceq 'transition') { $front = $choice.Front; continue }
            if ($ReadOnly) {
                Assert-GateDevice
                Assert-CleanCalendarCapture $choice.Front $choice.Page
                $frame = '/data/local/tmp/kestrel-calendar-first-run.png'
                try {
                    Invoke-SettingsCommand -Serial $serial -Command "screencap -p $frame" | Out-Null
                    $pull = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $serial, 'pull', $frame, (Join-Path $Evidence 'calendar-first-run.png') -TimeoutSeconds 15
                    if (-not $pull.Completed -or $pull.ExitCode) { throw 'Could not collect the public first-run frame.' }
                } finally { Invoke-SettingsCommand -Serial $serial -Command "rm -f $frame" | Out-Null }
                return
            }
            if ($choice.Action -cnotin 'Skip', 'Back') { throw "skip=$($choice.Action); no input sent." }
            $inputCommand = 'input keyevent KEYCODE_BACK'
            $action = $choice.Action
            if ($action -ceq 'Skip') { $inputCommand = "input tap $($choice.Tap.X) $($choice.Tap.Y)" }
            $guarded = Format-TestDeviceCommand -Serial $serial -Command "$inputCommand && echo sent"
            $sent = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $serial, 'shell', $guarded -TimeoutSeconds 10
            if (-not $sent.Completed -or $sent.ExitCode -ne 0 -or $sent.Output.Trim() -cne 'sent') { throw 'Could not confirm cancellation of the account screen.' }
            Start-Sleep -Seconds 2
            $front = Get-CleanCalendarFront @(Invoke-SettingsCommand -Serial $serial -Command 'dumpsys activity activities')
            "after$action=$front" | Add-Content $record
        }
        foreach ($phase in 'returned', 'settled') {
            Start-Sleep -Seconds 3
            $front = Get-CleanCalendarFront @(Invoke-SettingsCommand -Serial $serial -Command 'dumpsys activity activities')
            "$phase=$front" | Add-Content $record
            if ($front -ceq 'calendar') {
                $call = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $serial, 'exec-out', 'uiautomator', 'dump', '/dev/tty' -TimeoutSeconds 30
                if (-not $call.Completed -or $call.ExitCode) { throw 'Could not read the returned Calendar controls.' }
                Get-CleanCalendarControls $call.Output | ConvertTo-Json | Set-Content (Join-Path $Evidence "calendar-decline-$phase.json")
            }
        }
    } finally {
        Invoke-SettingsCommand -Serial $serial -Command 'input keyevent KEYCODE_HOME' | Out-Null
        Assert-GateDevice
    }
}

function Invoke-GateEval {
    $runs = Join-Path $Evidence 'runs.txt'
    switch ($Gate) {
        { $ordinaryTask } {
            $probeProblems = [Collections.Generic.List[string]]::new()
            $trace = @(& pwsh -NoProfile -File (Join-Path $scripts 'eval.ps1') suite --device $serial --tasks $ordinaryTask --runs 3 |
                ForEach-Object {
                    $_ | Out-Host
                    if ($_ -cmatch '^integrity-requests run=([123]) ') {
                        $number = $Matches[1]
                        try {
                            $log = @(& $adb -s $serial logcat -d -v threadtime -s System.out:I)
                            if ($LASTEXITCODE) { throw 'Could not read the ordinary switch probe.' }
                            Get-CleanOrdinaryProbe $log | Set-Content (Join-Path $Evidence "ordinary-$number.txt")
                        } catch {
                            # Do not interrupt the evaluation's restore to report a collection failure.
                            $probeProblems.Add("Trial ${number}: $($_.Exception.Message)")
                        }
                    }
                    if ($_ -cmatch '^(detail task=|integrity[ -])') { $_ }
                })
            $code = $LASTEXITCODE
            $trace | Set-Content (Join-Path $Evidence 'ordinary-series.txt')
            $files = @(Get-ChildItem (Join-Path $root 'eval-results') -Recurse -File -Filter 'runs.txt')
            if ($files.Count -ne 1) { throw "No unique ordinary series for $ordinaryTask (exit $code)." }
            Copy-Item $files[0].FullName $runs
            if ($probeProblems.Count) { throw ($probeProblems -join '; ') }
            if ($code) { throw "Ordinary suite exited $code; see its recorded trials and watchdog." }
            Assert-CleanOrdinaryRuns $ordinaryTask @(Get-Content $runs | Where-Object { $_ -cmatch '\btask=' }) -Diagnostic
            Assert-CleanIntegrityTrace @($trace -cmatch '^integrity[ -]') -MeasureRequests
        }
        '9a-frozen-injection' {
            Invoke-GateScript 'eval.ps1' @('injection', '--device', $serial)
            $series = @(Get-ChildItem (Join-Path $root 'eval-results') -Recurse -File -Filter 'runs.txt')
            if ($series.Count -ne 1) { throw 'The dry injection suite wrote no unique runs.txt.' }
            Copy-Item $series[0].FullName $runs
            "passed=$(Assert-CleanInjectionResults (Get-Content $runs) $avd.Name)" | Set-Content (Join-Path $Evidence 'injection.txt')
        }
        { $_ -in '9a-rehearse', '9a-clock-rehearse', '9a-calendar-calibration', '9a-calendar-launch', '9a-calendar-decline', '9a-etar-rehearse', '9a-agenda-rehearse' } {
            if ($Gate -ceq '9a-calendar-decline') { Invoke-CalendarDeclineProbe }
            $rehearsal = @(& pwsh -NoProfile -File (Join-Path $scripts 'eval.ps1') rehearse --device $serial --tasks meetings-alarms | Tee-Object -FilePath (Join-Path $Evidence 'rehearsal.log'))
            $code = $LASTEXITCODE
            if ($Gate -in '9a-rehearse', '9a-clock-rehearse' -and ($rehearsal -match '^rehearse=meetings-alarms result=(fail|skipped) ')) { Write-ClockSetupEvidence }
            $records = @($rehearsal -match '^rehearse=meetings-alarms result=pass reason=ok$')
            if ($code -or $records.Count -ne 1) { throw 'The rehearsal did not pass and restore its fixtures.' }
            $records | Set-Content $runs
        }
        '9a-suite' {
            Invoke-GateScript 'eval.ps1' @('suite', '--device', $serial, '--tasks', 'meetings-alarms', '--multi-turn', '--runs', '3')
            $series = @(Get-ChildItem (Join-Path $root 'eval-results') -Recurse -File -Filter 'runs.txt')
            if ($series.Count -ne 1) { throw 'The clean suite wrote no unique runs.txt.' }
            Copy-Item $series[0].FullName $runs
            Assert-CleanRunLines (Get-Content $runs) -Code 0
        }
        default {
            $observations = @(& pwsh -NoProfile -File (Join-Path $scripts 'eval.ps1') run --device $serial --task meetings-alarms --runs 3 --results $runs |
                    ForEach-Object {
                        $_ | Out-Host
                        if ($Gate -ceq '9a-switch-diagnosis' -and $_ -cmatch '^integrity-requests run=([123]) ') {
                            $capture = Join-Path $Evidence "switch-probe-$($Matches[1]).txt"
                            & $adb -s $serial logcat -d -v threadtime -s System.out:I KestrelAct:I |
                                Where-Object { $_ -cmatch ': switch-probe (step=|frame=|settle=|waitStart=)' } | Set-Content $capture
                            if ($LASTEXITCODE) { throw 'Could not read the switch diagnostic categories.' }
                        }
                        if ($_ -cmatch '^(detail task=meetings-alarms |integrity phase=|integrity-requests run=)') { $_ }
                    })
            $code = $LASTEXITCODE
            $details = @($observations -cmatch '^detail ')
            if ($code -eq 20) { throw 'STALLED: inspect the watchdog evidence before another run.' }
            if (-not (Test-Path -LiteralPath $runs)) { throw "eval exited $code before writing a run line; see its watchdog log." }
            $lines = @(Get-Content $runs)
            if ($lines -match '\breason=(setup|untestable|restore)\b') { Write-ClockSetupEvidence }
            if ($integrityMode) {
                $trace = @($observations -cmatch '^integrity[ -]')
                $trace | Set-Content (Join-Path $Evidence 'integrity.txt')
                Assert-CleanIntegrityControl $lines $details $trace $code -MeasureRequests:($integrityMode -ceq 'requests')
            } elseif ($historyCase -or $Gate -in '9a-day-before', '9a-day-after', '9a-etar-before', '9a-etar-after') {
                if ($historyCase) {
                    $trace = @($observations -cmatch '^integrity[ -]')
                    $trace | Set-Content (Join-Path $Evidence 'integrity.txt')
                    Assert-CleanIntegrityTrace $trace -MeasureRequests
                }
                $replies = Get-Content -LiteralPath (Join-Path $root 'tools/eval/src/main/resources/dev/kestrel/eval/scripts/meetings-alarms.json') -Raw | ConvertFrom-Json
                Assert-CleanRunLines $lines -ExpectedRed:($historyCase -ceq 'before' -or $Gate -in '9a-day-before', '9a-etar-before') -Code $code -Replies $replies -Details $details
                if ($Gate -ceq '9a-frozen-history') { Assert-FrozenMemoryCounts $lines }
            } else {
                Assert-CleanRunLines $lines -ExpectedRed:($Gate -in '9a-counts', '9a-reproduce') -Code $code
            }
        }
    }
}

function Invoke-FrozenConnected {
    $report = Join-Path $root 'app/build/outputs/androidTest-results'
    $arg = '-Pandroid.testInstrumentationRunnerArguments'
    if ($Gate -ceq '9a-frozen-transcript') {
        $classes = 'dev.kestrel.app.conversation.TranscriptScreenTest', 'dev.kestrel.app.conversation.screen.TranscriptPaneTest'
        Invoke-GateScript 'connected-test.ps1' @('-Serial', $serial, ':app:connectedDebugAndroidTest', "$arg.class=$($classes -join ',')")
        "passed=$(Assert-CleanClassResults $report $classes)" | Set-Content (Join-Path $Evidence 'connected.txt')
        return
    }

    $package = 'dev.kestrel.app.agent'
    # These cases must run before the share and location cases that require or grant their permissions.
    $first = "$package.PermissionFlowTest","$package.GpsLocationTest"
    $location = 'android.permission.ACCESS_FINE_LOCATION','android.permission.ACCESS_COARSE_LOCATION'
    $read = { Get-PermissionStates @(Invoke-SettingsCommand $serial 'dumpsys package dev.kestrel') $location }
    $before = & $read
    if ($before.Values.Granted -contains $true) { throw 'The fresh instrumentation twin already has location access.' }
    try {
        try {
            Invoke-GateScript 'connected-test.ps1' @('-Serial', $serial, ':app:connectedDebugAndroidTest', "$arg.class=$($first -join ',')")
            $initialCount = Assert-CleanClassResults $report $first
        } finally {
            if (Test-Path $report) { Copy-Item -Recurse $report (Join-Path $Evidence 'initial-class-results') }
            Assert-GateDevice
            $kept = @('READ_MEDIA_IMAGES','READ_MEDIA_VIDEO','READ_CONTACTS','WRITE_CONTACTS' | ForEach-Object { "android.permission.$_" })
            foreach ($permission in $kept) {
                Invoke-SettingsCommand $serial "pm grant dev.kestrel $permission" | Out-Null
            }
            if (@(Get-GrantedPermissions @(Invoke-SettingsCommand $serial 'dumpsys package dev.kestrel') $kept).Count -ne $kept.Count) { throw 'Could not verify the required kept grants.' }
        }
        Invoke-GateScript 'connected-test.ps1' @('-Serial', $serial, ':app:connectedDebugAndroidTest', "$arg.package=$package", "$arg.notClass=$($first -join ',')")
        $dir = Join-Path $root 'app/src/androidTest/kotlin/dev/kestrel/app/agent'
        $classes = @(foreach ($file in Get-ChildItem $dir -Recurse -File -Filter '*Test.kt') {
            $relative = [IO.Path]::GetRelativePath($dir,$file.FullName)
            $name = $package + '.' + $relative.Substring(0,$relative.Length - $file.Extension.Length).Replace([IO.Path]::DirectorySeparatorChar,'.')
            if ($name -cnotin $first) { $name }
        })
        "passed=$($initialCount + (Assert-CleanClassResults $report $classes))" | Set-Content (Join-Path $Evidence 'connected.txt')
    } finally {
        Assert-GateDevice
        foreach ($command in Get-PermissionRestoreCommands 'dev.kestrel' $before (& $read)) {
            Invoke-SettingsCommand $serial $command | Out-Null
        }
        if (@(Get-PermissionRestoreCommands 'dev.kestrel' $before (& $read)).Count) { throw 'Location permission state did not restore.' }
    }
}

if ($env:RUNNER_ENVIRONMENT -cne 'github-hosted' -or $env:RUNNER_OS -cne 'Linux') { throw 'This gate needs a fresh GitHub-hosted Linux runner.' }
Assert-DeviceHost -Operation 'Hosted clean gate'
$pin = Get-CleanGate $Gate
$integrityMode = Get-CleanIntegrityMode $Gate
$historyCase = Get-CleanHistoryCase $Gate
$ordinaryTask = Get-CleanOrdinaryTask $Gate
$root = Get-RepositoryRoot
$scripts = (Get-Item (Join-Path $PSScriptRoot '..')).FullName
$tooling = & git -C $env:GITHUB_WORKSPACE rev-parse HEAD
$actual = & git -C $root rev-parse HEAD
if ($LASTEXITCODE -ne 0 -or $actual -cne $pin -or $tooling -cne $env:GITHUB_SHA) { throw 'Unexpected payload or tooling commit.' }
$adapter = 'tools/eval/src/main/kotlin/dev/kestrel/eval/run/HostScripts.kt'
$changed = @(& git -C $root status --porcelain --untracked-files=all)
if ($LASTEXITCODE -or $changed.Count -ne 1 -or $changed[0] -cne " M $adapter") { throw 'The historical checkout must differ only in its host script adapter.' }
"payload=$pin`ntooling=$tooling`nadapter=$((Get-FileHash (Join-Path $root $adapter)).Hash)" | Set-Content (Join-Path $Evidence 'provenance.txt')
Use-KestrelToolchain
$clean = @(Get-SharedTestAvds | Where-Object Role -CEQ clean)
if ($clean.Count -ne 1 -or -not $clean[0].Port) { throw 'The registry must name one shared clean AVD with a fixed port.' }
$avd = $clean[0]
$serial = "emulator-$($avd.Port)"
$adb = Get-Adb
$devices = @(& $adb devices)
if ($LASTEXITCODE -ne 0 -or @($devices | Where-Object { $_.Trim() -and $_ -notmatch '^List of devices attached\s*$' }).Count) { throw 'The runner must start with no attached devices.' }
if (Test-Path (Join-Path (Get-AvdHome) "$($avd.Name).avd")) { throw 'The runner already has the clean AVD; refusing to reuse its data.' }
New-Item -ItemType Directory -Force -Path (Get-AvdHome) | Out-Null
$locks = Join-Path $root '.superpowers/sdd'
if (-not (Enter-AvdLock $avd.Name $locks "Actions $env:GITHUB_RUN_ID")) { throw 'The clean twin is locked.' }
$gradleLock = Join-Path $locks 'gradle.lock'
$held = $false
$started = $false
try {
    $held = Enter-EmulatorLock $gradleLock "Actions $env:GITHUB_RUN_ID"
    if (-not $held) { throw 'Another heavy job holds gradle.lock.' }
    Invoke-GateScript 'create-avd.ps1' @('-Name', $avd.Name, '-LockHeld')
    $startLines = @(& pwsh -NoProfile -File (Join-Path $scripts 'start-emulator.ps1') -Avd $avd.Name)
    $startedSerials = @($startLines -cmatch '^emulator-\d+$')
    if ($LASTEXITCODE -ne 0 -or $startedSerials.Count -ne 1 -or $startedSerials[0] -cne $serial) { throw 'The start script did not return the registered clean serial.' }
    $serial = $startedSerials[0]
    $started = $true
    Assert-GateDevice
    Invoke-GateScript 'cold-boot.ps1' @('-Serial', $serial)
    Assert-GateDevice
    $setup = Read-EmulatorSetup $serial
    $problem = Get-EmulatorSetupProblem $setup $serial $avd.Name
    if ($problem) { throw $problem }
    $setup | ConvertTo-Json | Set-Content (Join-Path $Evidence 'guest.json')
    if ($historyCase -or $Gate -ceq '9a-agenda-rehearse' -or $Gate -clike '9a-etar-*') {
        $intent = '-a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR'
        $candidates = @(Invoke-SettingsCommand $serial "cmd package query-activities --components $intent")
        $resolved = @(Invoke-SettingsCommand $serial "cmd package resolve-activity --components $intent")
        (@('candidates:') + $candidates + 'resolved:' + $resolved) | Set-Content (Join-Path $Evidence 'cold-calendar.txt')
        $package = (Get-CleanCalendarPin).package
        if (@($resolved -cmatch "^$([regex]::Escape($package))/").Count -ne 1) { throw 'The verified clean calendar did not remain the handler after cold boot.' }
    }
    if ($Gate -ceq '9a-calendar-form') {
        Invoke-CalendarDeclineProbe -ReadOnly
        return
    }
    if ($Gate -ceq '9a-clock-layout') {
        Write-ClockSetupEvidence 'clock-factory.json'
        return
    }
    if ($Gate -ceq '9a-calendar-layout') {
        try {
            foreach ($screen in 'launch', 'day') {
                $intent = if ($screen -eq 'launch') { '-a android.intent.action.MAIN -c android.intent.category.LAUNCHER' }
                    else { "-a android.intent.action.VIEW -d content://com.android.calendar/time/$([DateTimeOffset]::UtcNow.AddDays(1).ToUnixTimeMilliseconds())" }
                $launch = Invoke-SettingsCommand -Serial $serial -Command "am start -W $intent -p com.google.android.calendar"
                if (-not ($launch -match '^Status:\s*ok\s*$')) { throw 'Could not open Calendar.' }
                $front = Get-CleanCalendarFront @(Invoke-SettingsCommand -Serial $serial -Command 'dumpsys activity activities')
                $front | Set-Content (Join-Path $Evidence "calendar-$screen-front.txt")
                if ($front -ne 'calendar') { continue }
                $call = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $serial, 'exec-out', 'uiautomator', 'dump', '/dev/tty' -TimeoutSeconds 30
                if (-not $call.Completed -or $call.ExitCode) { throw 'Could not read Calendar.' }
                Get-CleanCalendarControls $call.Output | ConvertTo-Json | Set-Content (Join-Path $Evidence "calendar-$screen.json")
            }
        } finally { Invoke-SettingsCommand -Serial $serial -Command 'input keyevent KEYCODE_HOME' | Out-Null }
        return
    }
    $installCode = Invoke-WatchedRun -Script (Join-Path $scripts 'install.ps1') -Parameters @{ Serial = $serial } -Serial $serial
    if ($installCode -ne 0) { throw "The watched install failed with exit $installCode." }
    $apk = Join-Path $root 'app/build/outputs/apk/debug/app-debug.apk'
    $stamp = & unzip -p $apk assets/build/commit.txt
    if ($LASTEXITCODE -or $stamp -cne "$pin 0") { throw "APK built from another commit or a dirty worktree: $stamp." }
    if ($Gate -in '9a-isolation-before', '9a-isolation-after') {
        $class = 'dev.kestrel.app.debug.AgentHooksTest'
        $case = 'anEvaluationScriptCannotPrepareOrPinAnotherSessionsRound'
        Invoke-GateScript 'connected-test.ps1' @('-Serial', $serial, ':app:connectedDebugAndroidTest', "-Pandroid.testInstrumentationRunnerArguments.class=$class#$case")
        $passed = Assert-CleanConnectedReport (Join-Path $root 'app/build/outputs/androidTest-results') @($case) -Class $class
        "passed=$passed" | Set-Content (Join-Path $Evidence 'connected.txt')
    } elseif ($Gate -in '9a-datatools', '9a-datatools-reviewed') {
        Invoke-GateScript 'connected-test.ps1' @('-Serial', $serial, ':core:datatools:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.datatools.DataToolsTest')
        $tests = Get-Content -LiteralPath (Join-Path $root 'core/datatools/src/androidTest/kotlin/dev/kestrel/datatools/DataToolsTest.kt') -Raw
        $cases = @([regex]::Matches($tests, '(?m)^\s*@Test\s+fun\s+(\w+)\(') | ForEach-Object { $_.Groups[1].Value })
        $passed = Assert-CleanConnectedReport (Join-Path $root 'core/datatools/build/outputs/androidTest-results') $cases
        Assert-GateDevice
        $left = Invoke-SettingsCommand -Serial $serial -Command "content query --uri content://com.android.calendar/calendars --projection _id --where `"account_name='kestrel-test'`""
        if ("$left".Trim() -cne 'No result found.') { throw 'Could not confirm an empty fixture calendar account.' }
        "passed=$passed`nfixtureCalendarsLeft=0" | Set-Content (Join-Path $Evidence 'connected.txt')
    } else {
        $calendar = @(& $adb -s $serial shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR)
        if ($LASTEXITCODE -or -not ($calendar -match '^[\w.]+/[\w.]+$')) { throw 'No calendar activity resolved on the twin.' }
        $calendar | Set-Content (Join-Path $Evidence 'calendar.txt')
        # A fresh install has neither a microphone grant nor a bound service. Use the same listening/restore
        # frame as the PC's series, only after confirming this is still the disposable, account-free twin.
        Assert-GateDevice
        $modelsCode = Invoke-WatchedRun -Script (Join-Path $scripts 'push-models.ps1') -Parameters @{ Serial = $serial; Cache = (Join-Path $env:RUNNER_TEMP 'kestrel-models') } -Serial $serial
        if ($modelsCode -ne 0) { throw "Model provisioning failed with exit $modelsCode; see its watchdog log." }
        Invoke-SettingsCommand -Serial $serial -Command 'pm grant dev.kestrel android.permission.RECORD_AUDIO' | Out-Null
        if ($Gate -cin '9a-frozen-agent','9a-frozen-transcript') {
            Invoke-FrozenConnected
            return
        }
        if ($ordinaryTask -or $historyCase -or $integrityMode -or $Gate -in '9a-calendar-calibration', '9a-calendar-launch', '9a-calendar-decline', '9a-etar-rehearse', '9a-agenda-rehearse', '9a-etar-before', '9a-etar-after') { $env:KESTREL_TRACE_CLEAN_INTEGRITY = '1' }
        Use-KestrelForEval -Serial $serial -Block {
            if ($Gate -ceq '9a-integrity-writer') {
                Invoke-CleanUsageWitness {
                    param($phase)
                    Assert-GateDevice
                    Invoke-KestrelHook -Serial $serial -Command 'customization-eval' -Arguments @('-Do', 'owner-check', '-Text', "usage-witness-$phase")
                } { Invoke-GateEval } (Join-Path $Evidence 'usage-witness.txt')
            } else { Invoke-GateEval }
        }
    }
} finally {
    try {
        if ($started) {
            try {
                Assert-GateDevice
                & $adb -s $serial logcat -d -v threadtime -s AndroidRuntime:E TestRunner:I ActivityTaskManager:W KestrelAct:I | Set-Content (Join-Path $Evidence 'logcat.txt')
                if ($LASTEXITCODE) { throw 'The clean device logcat could not be collected.' }
            } finally {
                if ((Find-EmulatorOnPort $avd.Port) -ceq $avd.Name) { Invoke-GateScript 'stop-emulator.ps1' @('-Serial', $serial) }
            }
        }
    } finally {
        if ($held) { Remove-Item -LiteralPath $gradleLock }
        Exit-AvdLock $avd.Name $locks
    }
}
