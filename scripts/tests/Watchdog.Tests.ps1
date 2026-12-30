# Tests of scripts\lib\Watchdog.ps1, the watchdog of long device runs. The watched runs are small PowerShell scripts in
# the test drive, which the watchdog starts as real child processes; the device and emulator probes, 'adb devices' and
# the clock of the notices are fakes, and the timing is in seconds instead of minutes, so no test needs adb or a device.
# The last tests check that every long device script of the repository starts with the watchdog's entry point.
# scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeDiscovery {
    . "$PSScriptRoot/WindowsNative.ps1"
    $WindowsConsole = Get-WindowsNativeSkip -Reason Console
    $WindowsJobObject = Get-WindowsNativeSkip -Reason JobObject
    $WindowsWmi = Get-WindowsNativeSkip -Reason Wmi
}

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\FileTime.ps1"
    $library = (Resolve-Path "$PSScriptRoot\..\lib").ProviderPath

    # The watchdog's times, in seconds instead of minutes.
    function New-TestTiming([double]$Interval = 2, [double]$Grace = 5) {
        [pscustomobject]@{
            Interval = [TimeSpan]::FromSeconds($Interval); Confirm = [TimeSpan]::FromMilliseconds(500); Grace = [TimeSpan]::FromSeconds($Grace)
            Leaf = [TimeSpan]::FromSeconds(1); Round = [TimeSpan]::FromMilliseconds(300); Poll = [TimeSpan]::FromMilliseconds(100)
            Acknowledge = [TimeSpan]::FromSeconds(2)
        }
    }

    # Fake probes. $Answered and $Suspended get the number of the device probe (1 for the first) and say whether the
    # device answered and whether the emulator is suspended; the emulator probe answers only for an emulator's serial, as
    # Read-WatchEmulator does. $OnProbe runs at each device probe, with the probe's number.
    function New-FakeProbes([scriptblock]$Answered = { $true }, [scriptblock]$Suspended = { $false }, [scriptblock]$OnProbe = {}) {
        $calls = [pscustomobject]@{ Device = 0 }
        [pscustomobject]@{
            Calls = $calls
            Device = {
                param($Serial)
                $calls.Device++
                $null = & $OnProbe $calls.Device
                $answer = [bool](& $Answered $calls.Device)
                [pscustomobject]@{ Serial = $Serial; Answered = $answer; Text = "fake get-state $($calls.Device): $(if ($answer) { 'device' } else { 'no answer' })" }
            }.GetNewClosure()
            Emulator = {
                param($Serial)
                if ($Serial -notlike 'emulator-*') { return $null }
                $suspended = [bool](& $Suspended $calls.Device)
                [pscustomobject]@{ Serial = $Serial; Suspended = $suspended; Text = "fake qemu: $(if ($suspended) { 'Wait/Suspended 297' } else { 'Running 2, Wait/UserRequest 295' })" }
            }.GetNewClosure()
            Devices = { "List of devices attached`nfake-serial device" }
        }
    }

    # A script in the test drive with the text $Text, for a watched run.
    function New-RunScript([string]$Text) {
        $path = Join-Path $TestDrive "run-$([guid]::NewGuid().ToString('N')).ps1"
        [IO.File]::WriteAllText($path, $Text)
        $path
    }

    # Runs $Script with $Parameters as a watched run under the fake probes and the test timing, and returns the result with
    # the run and what the watchdog showed on the console. The watch begins once the run has printed its first line, which
    # the test runs print once they wait, so that no check of a slow start stops a run before it waits.
    function Invoke-TestRun([string]$Script, [hashtable]$Parameters = @{}, [string[]]$Serial = @('fake-serial'), $Probes = (New-FakeProbes), $Timing = (New-TestTiming)) {
        $shown = [Text.StringBuilder]::new()
        $run = Start-WatchedRun -Script $Script -Parameters $Parameters -LogFolder (Join-Path $TestDrive 'run-logs') -Timing $Timing
        $deadline = (Get-Date).AddSeconds(60)
        while (-not ((Test-Path -LiteralPath $run.Log) -and (Get-Item -LiteralPath $run.Log).Length) -and -not $run.Process.HasExited -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 100 }
        $result = Watch-Run -Run $run -Serial $Serial -Timing $Timing -Probes $Probes -Echo { param($Text) $null = $shown.Append($Text) }.GetNewClosure()
        [pscustomobject]@{ ExitCode = $result.ExitCode; Stall = $result.Stall; Run = $run; Shown = $shown.ToString() }
    }

    # A run that prints $Lines numbered lines and then waits $Seconds for a child PowerShell in .NET's WaitForExit, which
    # no stop of PowerShell ends but the end of the child does; the child's command line names the test drive
    # (Get-LeftProcess). Then it writes $Marker in its finally block, and a line to the host, as the scripts' restores do,
    # because a stop, as Ctrl+C, lets no finally block write to the pipeline; it ends with exit code 5 unless it was
    # stopped. With $Restore, the finally block first runs a child of $Restore seconds itself, as a restore's call, and
    # writes that child's exit code.
    $waiting = New-RunScript @'
param([int]$Lines = 0, [int]$Seconds = 60, [string]$Marker, [int]$Restore = 0)
function Start-Child([int]$Seconds) {
    $child = Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList '-NoProfile', '-Command', "Start-Sleep -Seconds $Seconds # $PSScriptRoot" -NoNewWindow -PassThru
    # Windows PowerShell 5.1 keeps the exit code only of a process whose handle was read.
    $null = $child.Handle
    $child
}
try {
    # The run says that it started only once it waits, so that a stop never comes while it starts its child.
    $child = Start-Child $Seconds
    'started'
    foreach ($number in 1..$Lines) { if ($Lines) { 'line {0:000}' -f $number } }
    $child.WaitForExit()
} finally {
    if ($Restore) {
        $call = Start-Child $Restore
        $call.WaitForExit()
        [IO.File]::WriteAllText("$Marker.restore", "$($call.ExitCode)")
    }
    if ($Marker) { [IO.File]::WriteAllText($Marker, 'finally ran') }
    Write-Host 'the finally block ran'
}
exit 5
'@
    # The processes that a test started and that still run: those created since $Since whose command line names the test
    # drive, as the watched runs' cmd.exe (their log) and the waiting run's child do, or whose encoded command does, as
    # the PowerShell of a watched run (scripts\lib\WatchedRun.ps1) does.
    function Get-LeftProcess([datetime]$Since) {
        $processes = if (Test-KestrelWindows) {
            @(Get-CimInstance Win32_Process)
        } else {
            foreach ($candidate in Get-Process) {
                if ($candidate.Id -eq $PID -or $candidate.StartTime -lt $Since) { continue }
                try {
                    $line = [IO.File]::ReadAllText("/proc/$($candidate.Id)/cmdline").Replace([char]0, ' ')
                } catch [IO.FileNotFoundException] {
                    continue
                } catch [IO.DirectoryNotFoundException] {
                    continue
                }
                [pscustomobject]@{ ProcessId = $candidate.Id; Name = $candidate.ProcessName; CreationDate = $candidate.StartTime; CommandLine = $line }
            }
        }
        foreach ($process in $processes) {
            if ($process.CreationDate -lt $Since -or $process.ProcessId -eq $PID) { continue }
            $line = "$($process.CommandLine)"
            if ($line -match '-EncodedCommand\s+(\S+)') {
                try { $line += [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($Matches[1])) } catch { $line += '' }
            }
            if ($line.Contains($TestDrive)) { $process }
        }
    }

    # Every test ends everything that it started, also when it failed, and fails when it left a process or a job behind,
    # so that no run of a test writes into a test drive after its test: each Describe runs these before and after each
    # of its tests.
    function Start-TestRecord { [pscustomobject]@{ Since = (Get-Date).AddSeconds(-2); Jobs = @(Get-Job).Count } }
    function Assert-NothingLeft($Record) {
        $left = @(foreach ($row in Get-LeftProcess -Since $Record.Since) {
                try { $process = [Diagnostics.Process]::GetProcessById($row.ProcessId) } catch [ArgumentException] { continue }
                try {
                    if ($process.HasExited) { continue }
                    # Win32_Process timestamps have microsecond precision. A reused PID is not the test's child.
                    if ([math]::Abs(($process.StartTime.ToUniversalTime() - $row.CreationDate.ToUniversalTime()).Ticks) -ge 10) { continue }
                    $null = $process.Handle
                    if ($process.HasExited) { continue }
                    $row
                    $process.Kill()
                    if (-not $process.WaitForExit(10000)) { throw "A confirmed test process ($($row.ProcessId)) did not exit." }
                } catch [InvalidOperationException] {
                    if (-not $process.HasExited) { throw }
                } finally { $process.Dispose() }
            })
        @(Get-Job).Count | Should -Be $Record.Jobs -Because 'a test must not leave a job behind'
        @($left | ForEach-Object { "$($_.Name) ($($_.ProcessId))" }) | Should -BeNullOrEmpty -Because 'a test must not leave a process behind'
    }

    # A run that waits in PowerShell, which a stop request unwinds as Ctrl+C does, and writes $Marker in its finally block.
    $sleeping = New-RunScript @'
param([string]$Marker)
'started'
try { Start-Sleep -Seconds 600 } finally { [IO.File]::WriteAllText($Marker, 'finally ran') }
'@
    # A run that waits for the owner's answer to a prompt in a watched run, with a console that never gives a line, and
    # writes $Marker in its finally block.
    $asking = New-RunScript (@'
param([string]$Marker, [string]$Prompt = 'Unlock the A71, then press Enter')
. '{0}\Kestrel.ps1'
function Get-ConsoleLine {{ [System.Threading.Tasks.TaskCompletionSource[string]]::new().Task }}
'started'
try {{ Read-OwnerAnswer $Prompt }} finally {{ [IO.File]::WriteAllText($Marker, 'finally ran') }}
'@ -f $library)
    # A run whose console gives no line, as at Ctrl+C or when its input has ended, when it asks the owner; with an answer
    # it would start an item, which writes "$Marker.item". It writes $Marker in its finally block.
    $unanswered = New-RunScript (@'
param([string]$Marker)
. '{0}\Kestrel.ps1'
. '{0}\Session.ps1'
$lines = [Collections.Generic.Queue[string]]::new([string[]]@('private typed fixture', ' Q '))
function Get-ConsoleLine {{
    $line = [System.Threading.Tasks.TaskCompletionSource[string]]::new()
    if ($lines.Count) {{ $line.SetResult($lines.Dequeue()) }} else {{ $line.SetResult([NullString]::Value) }}
    $line.Task
}}
'started'
try {{
    Request-OwnerItemAnswer 'Dry item' 'go' -DryRun | Out-Null
    Request-OwnerItemAnswer 'Automatic item' 'go' -Unattended | Out-Null
    Request-OwnerItemAnswer 'First item' 'skip' | Out-Null
    Request-OwnerItemAnswer 'Second item' 'skip' | Out-Null
    $answer = Request-OwnerItemAnswer 'Press Enter to call the test contact' 'skip'
    [IO.File]::WriteAllText("$Marker.item", "the item started with the answer '$answer'")
}} finally {{
    [IO.File]::WriteAllText($Marker, 'finally ran')
}}
'@ -f $library)
    # A process that a run leaves running, as a Gradle daemon: it writes its ID into the file $IdFile and waits 2 minutes.
    # Its command line names the test drive (Get-LeftProcess).
    $daemonScript = Join-Path $TestDrive 'daemon.ps1'
    [IO.File]::WriteAllText($daemonScript, "param([string]`$IdFile)`n[IO.File]::WriteAllText(`$IdFile, `"`$PID`")`nStart-Sleep -Seconds 120`n")
    # A run that starts $daemonScript outside its own process tree, as Gradle starts its daemon, so that only the run's job
    # can end it, and waits until the daemon wrote its ID into "$Marker.daemon". With $End it then ends with exit code 0;
    # else it waits in PowerShell and writes $Marker in its finally block, where it waits in .NET with $InFinally.
    $leaving = New-RunScript (@'
param([string]$Marker, [switch]$InFinally, [switch]$End)
$shell = (Get-Process -Id $PID).Path
# Start-Process -Wait would wait for the daemon too.
(Start-Process -FilePath cmd.exe -ArgumentList "/c start `"`" /b `"$shell`" -NoProfile -ExecutionPolicy Bypass -File `"{0}`" -IdFile `"$Marker.daemon`"" -NoNewWindow -PassThru).WaitForExit()
$deadline = (Get-Date).AddSeconds(30)
while (-not (Test-Path -LiteralPath "$Marker.daemon") -and (Get-Date) -lt $deadline) {{ Start-Sleep -Milliseconds 100 }}
'started'
if ($End) {{ exit 0 }}
try {{
    Start-Sleep -Seconds 600
}} finally {{
    [IO.File]::WriteAllText($Marker, 'finally ran')
    if ($InFinally) {{ [System.Threading.Thread]::Sleep(600000) }}
}}
'@ -f $daemonScript)
    # A watchdog in a process of its own that starts the run $leaving with $Marker, ends the run's tree once its daemon
    # has started, as after a stop's grace period, and ends without releasing the run's job itself, as when a second
    # Ctrl+C cuts its finally block short.
    $abandoning = New-RunScript (@'
param([string]$Script, [string]$Marker, [string]$Logs)
. '{0}\Kestrel.ps1'
$run = Start-WatchedRun -Script $Script -Parameters @{{ Marker = $Marker }} -LogFolder $Logs -Timing ([pscustomobject]@{{ Grace = [TimeSpan]::FromSeconds(3) }})
$deadline = (Get-Date).AddSeconds(30)
while (-not (Test-Path -LiteralPath "$Marker.daemon") -and (Get-Date) -lt $deadline) {{ Start-Sleep -Milliseconds 100 }}
$null = Stop-WatchedTree $run
$null = $run.Process.WaitForExit(30000)
exit 0
'@ -f $library)
    # The daemon of the run $leaving with $Marker, once it has written its ID, or $null.
    function Get-LeftDaemon([string]$Marker) {
        $deadline = (Get-Date).AddSeconds(30)
        while (-not (Test-Path -LiteralPath "$Marker.daemon") -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 100 }
        $id = [int]([IO.File]::ReadAllText("$Marker.daemon").Trim())
        $daemon = Get-Process -Id $id -ErrorAction SilentlyContinue
        if ($daemon) { $null = $daemon.Handle }
        $daemon
    }
    # A run that waits in a .NET call that neither a stop request nor the end of a child ends, so that only the end of its
    # tree ends it; its finally block would write $Marker. With $InFinally, it waits so only in its finally block, after
    # it wrote $Marker there.
    $ignoring = New-RunScript @'
param([string]$Marker, [switch]$InFinally)
'started'
try {
    if (-not $InFinally) { [System.Threading.Thread]::Sleep(600000) }
    Start-Sleep -Seconds 600
} finally {
    [IO.File]::WriteAllText($Marker, 'finally began')
    if ($InFinally) { [System.Threading.Thread]::Sleep(600000) }
}
'@
    # A watchdog in a process of its own, which a test can end by its ID: it watches $Script with $Parameters and no
    # device, checks every minute, and gives the stop a grace period of $Grace seconds.
    $watchdogScript = New-RunScript (@'
param([string]$Script, [string]$Marker, [switch]$InFinally, [int]$Grace, [string]$Logs)
. '{0}\Kestrel.ps1'
$timing = [pscustomobject]@{{
    Interval = [TimeSpan]::FromMinutes(1); Confirm = [TimeSpan]::FromSeconds(1); Grace = [TimeSpan]::FromSeconds($Grace)
    Leaf = [TimeSpan]::FromSeconds(1); Round = [TimeSpan]::FromMilliseconds(300); Poll = [TimeSpan]::FromMilliseconds(100)
    Acknowledge = [TimeSpan]::FromSeconds(2)
}}
$parameters = @{{ Marker = $Marker }}
if ($InFinally) {{ $parameters.InFinally = $true }}
$run = Start-WatchedRun -Script $Script -Parameters $parameters -LogFolder $Logs -Timing $timing
$null = Watch-Run -Run $run -Timing $timing -Echo {{ }}
'@ -f $library)

    # Starts the watchdog of $watchdogScript in a process of its own for the run $Script, waits until the run has started,
    # and returns the watchdog's process and the run's log folder.
    function Start-ProcessWatchdog([string]$Script, [string]$Marker, [switch]$InFinally, [int]$Grace = 3) {
        $logs = Join-Path $TestDrive "watchdog-logs-$([guid]::NewGuid().ToString('N'))"
        $arguments = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $watchdogScript, '-Script', $Script, '-Marker', $Marker, '-Grace', $Grace, '-Logs', $logs)
        if ($InFinally) { $arguments += '-InFinally' }
        $watchdog = Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList $arguments -WindowStyle Hidden -PassThru
        $deadline = (Get-Date).AddSeconds(60)
        while ((Get-Date) -lt $deadline) {
            $log = Get-ChildItem -LiteralPath $logs -Filter '*.log' -File -ErrorAction SilentlyContinue | Select-Object -Last 1
            if ($log -and (Select-String -LiteralPath $log.FullName -SimpleMatch 'started' -Quiet)) { break }
            Start-Sleep -Milliseconds 200
        }
        [pscustomobject]@{ Process = $watchdog; Logs = $logs }
    }
    # A run that prints a line every 200 ms for $Seconds and ends with exit code $Code.
    $printing = New-RunScript @'
param([double]$Seconds = 3, [int]$Code = 0)
$watch = [Diagnostics.Stopwatch]::StartNew()
while ($watch.Elapsed.TotalSeconds -lt $Seconds) { "busy $($watch.Elapsed.TotalSeconds)"; Start-Sleep -Milliseconds 200 }
exit $Code
'@
    # A run that prints one line, opens a notice with $Kind and stays silent for $Seconds, writing a file into $Folder every
    # 200 ms when $Kind is Progress, and ends with exit code 0.
    $noticing = New-RunScript (@'
param([string]$Kind, [double]$Seconds = 4, [string]$Folder)
. '{0}\Watchdog.ps1'
'started'
$notice = switch ($Kind) {{
    'Quiet' {{ Open-WatchNotice -Reason 'a quiet step' -Minutes 5 -Quiet }}
    'Offline' {{ Open-WatchNotice -Reason 'a restart' -Minutes 5 -Offline 'fake-serial' }}
    'Progress' {{ Open-WatchNotice -Reason 'the tests' -Minutes 5 -ProgressPath (Join-Path $Folder '*') }}
}}
$watch = [Diagnostics.Stopwatch]::StartNew()
while ($watch.Elapsed.TotalSeconds -lt $Seconds) {{
    if ($Kind -eq 'Progress') {{ [IO.File]::WriteAllText((Join-Path $Folder "result-$($watch.ElapsedMilliseconds).txt"), 'x') }}
    Start-Sleep -Milliseconds 200
}}
Close-WatchNotice $notice
exit 0
'@ -f $library)
}


Describe 'The watchdog test process boundary' {
    It 'does not report a process which disappeared after the process-table snapshot' {
        $record = Start-TestRecord
        Mock Get-LeftProcess { [pscustomobject]@{ ProcessId = [int]::MaxValue; Name = 'departed'; CreationDate = $record.Since } }
        Assert-NothingLeft $record
    }

    It 'still reports and stops a confirmed live test process' {
        $record = Start-TestRecord
        $child = Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList '-NoProfile', '-Command', 'Start-Sleep -Seconds 90' -PassThru
        try {
            $started = $child.StartTime.AddMinutes(-1)
            Mock Get-LeftProcess { [pscustomobject]@{ ProcessId = $child.Id; Name = 'live-test-child'; CreationDate = $started } }
            Assert-NothingLeft $record
            $child.HasExited | Should -BeFalse
            $started = $child.StartTime
            { Assert-NothingLeft $record } | Should -Throw '*live-test-child*'
            $child.HasExited | Should -BeTrue
        } finally {
            if (-not $child.HasExited) { $child.Kill(); $child.WaitForExit() }
            $child.Dispose()
        }
    }
}

Describe 'Get-WatchInterval' {
    BeforeEach { $testRecord = Start-TestRecord }
    AfterEach { Assert-NothingLeft $testRecord }

    It 'gives 10 minutes by default and accepts 10 to 15 minutes for a real run' {
        (Get-WatchInterval -Minutes $null).TotalMinutes | Should -Be 10
        foreach ($minutes in 10, 12, 15) { (Get-WatchInterval -Minutes $minutes).TotalMinutes | Should -Be $minutes }
    }

    It 'refuses a real run''s interval outside 10 to 15 minutes, also 1 or 2 without -ProofInterval' {
        foreach ($minutes in 0, 1, 2, 9, 16, 60) { { Get-WatchInterval -Minutes $minutes } | Should -Throw '*must be 10 to 15*' }
    }

    It 'accepts only 1 or 2 minutes with -ProofInterval' {
        foreach ($minutes in 1, 2) { (Get-WatchInterval -Minutes $minutes -ProofInterval).TotalMinutes | Should -Be $minutes }
        foreach ($minutes in 0, 3, 10) { { Get-WatchInterval -Minutes $minutes -ProofInterval } | Should -Throw '*1 or 2 minutes*' }
        { Get-WatchInterval -Minutes $null -ProofInterval } | Should -Throw '*1 or 2 minutes*'
    }
}

Describe 'The stall rule' {
    BeforeEach { $testRecord = Start-TestRecord }
    AfterEach { Assert-NothingLeft $testRecord }

    It 'stalls a run only when it made no progress at two checks in a row' {
        $state = [pscustomobject]@{ Progress = 'log=0'; Silent = 0 }
        Step-WatchSilence -State $state -Progress 'log=10' -Quiet $false | Should -BeFalse
        Step-WatchSilence -State $state -Progress 'log=10' -Quiet $false | Should -BeFalse
        Step-WatchSilence -State $state -Progress 'log=12' -Quiet $false | Should -BeFalse
        Step-WatchSilence -State $state -Progress 'log=12' -Quiet $false | Should -BeFalse
        Step-WatchSilence -State $state -Progress 'log=12' -Quiet $false | Should -BeTrue
    }

    It 'starts the count of silent checks again at a check while a notice expects the run to be quiet' {
        $state = [pscustomobject]@{ Progress = 'log=10'; Silent = 0 }
        Step-WatchSilence -State $state -Progress 'log=10' -Quiet $false | Should -BeFalse
        Step-WatchSilence -State $state -Progress 'log=10' -Quiet $true | Should -BeFalse
        Step-WatchSilence -State $state -Progress 'log=10' -Quiet $false | Should -BeFalse
        Step-WatchSilence -State $state -Progress 'log=10' -Quiet $false | Should -BeTrue
    }

    It 'names a suspended emulator first, then a device that did not answer, and nothing when all answered' {
        $fine = [pscustomobject]@{ Serial = 'R58'; Device = [pscustomobject]@{ Answered = $true; Text = 'ok' }; Emulator = $null }
        $silent = [pscustomobject]@{ Serial = 'emulator-5554'; Device = [pscustomobject]@{ Answered = $false; Text = 'no answer' }; Emulator = [pscustomobject]@{ Suspended = $false; Text = 'running' } }
        $frozen = [pscustomobject]@{ Serial = 'emulator-5554'; Device = [pscustomobject]@{ Answered = $false; Text = 'no answer' }; Emulator = [pscustomobject]@{ Suspended = $true; Text = 'suspended' } }

        Get-WatchHealthFailure @($fine) | Should -BeNullOrEmpty
        $failure = Get-WatchHealthFailure @($fine, $silent)
        $failure.Signal | Should -Be 'device-unanswered'
        $failure.Serial | Should -Be 'emulator-5554'
        (Get-WatchHealthFailure @($fine, $frozen)).Signal | Should -Be 'emulator-suspended'
    }

    It 'probes no device that an open notice expects offline' {
        $notices = @([pscustomobject]@{ Offline = @('emulator-5554') })
        Get-WatchProbeSerials -Serial 'emulator-5554', 'R58' -Notices $notices | Should -Be @('R58')
        Get-WatchProbeSerials -Serial 'emulator-5554', 'R58' -Notices @() | Should -Be @('emulator-5554', 'R58')
    }

    It 'counts the files that a notice names as progress' {
        $folder = Join-Path $TestDrive 'progress'
        New-Item -ItemType Directory -Path $folder | Out-Null
        $notices = @([pscustomobject]@{ Progress = @($folder) })
        $before = Get-WatchProgress -LogBytes 100 -Notices $notices
        [IO.File]::WriteAllText((Join-Path $folder 'logcat-test.txt'), 'x')
        Get-WatchProgress -LogBytes 100 -Notices $notices | Should -Not -Be $before
        Get-WatchProgress -LogBytes 100 -Notices @() | Should -Be (Get-WatchProgress -LogBytes 100 -Notices @())
    }

    It 'sees a progress file written again a moment later' {
        $folder = Join-Path $TestDrive 'progress-time'
        New-Item -ItemType Directory -Path $folder | Out-Null
        $file = Join-Path $folder 'test-result.pb'
        [IO.File]::WriteAllText($file, 'x')
        $notices = @([pscustomobject]@{ Progress = @($folder) })
        $time = [DateTime]::new(2026, 12, 6, 21, 0, 0, [DateTimeKind]::Utc)
        Set-ItemWriteTimeUtc -Path $file -Time $time
        $before = Get-WatchProgress -LogBytes 100 -Notices $notices

        Set-ItemWriteTimeUtc -Path $file -Time $time.AddTicks(10)

        Get-WatchProgress -LogBytes 100 -Notices $notices | Should -Not -Be $before
    }
}

Describe 'The notices' {
    BeforeEach {
        $testRecord = Start-TestRecord
        $savedLog = $env:KESTREL_WATCH_LOG
    }
    AfterEach {
        $env:KESTREL_WATCH_LOG = $savedLog
        Assert-NothingLeft $testRecord
    }

    It 'do nothing outside a watched run' {
        $env:KESTREL_WATCH_LOG = $null
        Test-WatchedRun | Should -BeFalse
        Open-WatchNotice -Reason 'a step' -Minutes 5 -Quiet | Should -BeNullOrEmpty
    }

    It 'reach the watchdog with their kind and their time limit, which stalls the run once it has passed' {
        $log = Join-Path $TestDrive 'notices.log'
        New-Item -ItemType Directory -Path "$log.watch" -Force | Out-Null
        $env:KESTREL_WATCH_LOG = $log
        Test-WatchedRun | Should -BeTrue
        $opened = [DateTime]::UtcNow

        $notice = Open-WatchNotice -Reason 'the restart of kestrel-api37' -Minutes 20 -Offline 'emulator-5554'
        $read = @(Read-WatchNotices "$log.watch")

        $read.Count | Should -Be 1
        $read[0].Reason | Should -Be 'the restart of kestrel-api37'
        $read[0].Quiet | Should -BeTrue
        $read[0].Offline | Should -Be @('emulator-5554')
        ($read[0].Deadline - $opened).TotalMinutes | Should -BeGreaterOrEqual 19.9
        ($read[0].Deadline - $opened).TotalMinutes | Should -BeLessOrEqual 20.1
        Get-OverranNotice -Notices $read -Now $opened.AddMinutes(19) | Should -BeNullOrEmpty
        (Get-OverranNotice -Notices $read -Now $opened.AddMinutes(21)).Reason | Should -Be 'the restart of kestrel-api37'
        Close-WatchNotice $notice
        @(Read-WatchNotices "$log.watch").Count | Should -Be 0
    }

    It 'keep the text of a prompt out of the notice that waits for the owner''s answer' {
        $log = Join-Path $TestDrive 'prompt.log'
        New-Item -ItemType Directory -Path "$log.watch" -Force | Out-Null
        $env:KESTREL_WATCH_LOG = $log
        $during = [System.Collections.Generic.List[object]]::new()
        Mock Get-ConsoleLine { foreach ($notice in Read-WatchNotices "$log.watch") { $during.Add($notice) }; [System.Threading.Tasks.Task]::FromResult('y') }
        Mock Write-OwnerConsole { }

        Read-OwnerAnswer 'Type 4711 when the phone shows it' | Should -Be 'y'

        $during.Count | Should -Be 1
        $during[0].Quiet | Should -BeTrue
        $during[0].Reason | Should -Not -Match '4711'
        @(Read-WatchNotices "$log.watch").Count | Should -Be 0
    }

    It 'show the owner''s text on the Windows console only once the watchdog has shown the run''s earlier output, or after the time limit' @WindowsConsole {
        $log = Join-Path $TestDrive 'shown.log'
        New-Item -ItemType Directory -Path "$log.watch" -Force | Out-Null
        [IO.File]::WriteAllText($log, 'x' * 100)
        $env:KESTREL_WATCH_LOG = $log
        $WatchdogShownSeconds = 2
        # The first console text of a process compiles the Windows functions, over a second on a busy runner, which is no wait.
        Initialize-WatchNative

        [IO.File]::WriteAllText((Join-Path "$log.watch" $WatchdogShownFile), '100')
        $watch = [Diagnostics.Stopwatch]::StartNew()
        Write-OwnerConsole -NoNewline ''
        $watch.Elapsed.TotalSeconds | Should -BeLessThan 1 -Because 'the watchdog has shown all of the log'

        [IO.File]::WriteAllText((Join-Path "$log.watch" $WatchdogShownFile), '40')
        $watch.Restart()
        Write-OwnerConsole -NoNewline ''
        $watch.Elapsed.TotalSeconds | Should -BeGreaterOrEqual 1.9 -Because 'the watchdog has not shown the last 60 bytes'
        $watch.Elapsed.TotalSeconds | Should -BeLessThan 5
    }
}

Describe 'The probes' {
    BeforeEach { $testRecord = Start-TestRecord }
    AfterEach { Assert-NothingLeft $testRecord }

    It 'count a device as answering only when get-state says device and the shell echoes its word' {
        Mock Get-Adb { 'adb.exe' }
        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "device`r`n" } } -ParameterFilter { $ArgumentList -contains 'get-state' }
        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "kestrel-watchdog`r`n" } } -ParameterFilter { $ArgumentList -contains 'shell' }
        (Read-WatchDevice -Serial 'emulator-5554').Answered | Should -BeTrue

        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $false; ExitCode = $null; Output = '' } } -ParameterFilter { $ArgumentList -contains 'shell' }
        $reading = Read-WatchDevice -Serial 'emulator-5554'
        $reading.Answered | Should -BeFalse
        $reading.Text | Should -Match "^get-state: exit code 0, 'device', in [\d.]+ s; shell echo: no answer within 30 s$"

        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "offline`r`n" } } -ParameterFilter { $ArgumentList -contains 'get-state' }
        $reading = Read-WatchDevice -Serial 'emulator-5554'
        $reading.Answered | Should -BeFalse
        $reading.Text | Should -BeLike "*'offline'*shell echo: not asked"
    }

    It 'count a process as suspended only when every one of its threads waits with the reason Suspended' {
        $suspended = @(1..3 | ForEach-Object { [pscustomobject]@{ ThreadState = 'Wait'; WaitReason = 'Suspended' } })
        $counts = Get-ThreadStateCounts $suspended
        $counts['Wait/Suspended'] | Should -Be 3
        Test-ThreadsSuspended $counts | Should -BeTrue
        Test-ThreadsSuspended (Get-ThreadStateCounts ($suspended + [pscustomobject]@{ ThreadState = 'Running'; WaitReason = $null })) | Should -BeFalse
        Test-ThreadsSuspended (Get-ThreadStateCounts ($suspended + [pscustomobject]@{ ThreadState = 'Wait'; WaitReason = 'UserRequest' })) | Should -BeFalse
        Test-ThreadsSuspended (Get-ThreadStateCounts @()) | Should -BeFalse
    }

    It 'read Windows TCP listeners and processes with a time limit' @WindowsWmi {
        Mock Get-CimInstance { }
        $null = Read-WatchEmulator -Serial 'emulator-5554'
        $null = Get-WatchRunTree ([pscustomobject]@{ Process = [pscustomobject]@{ Id = 1 } })

        Should -Invoke Get-CimInstance -Times 1 -Exactly -ParameterFilter { $ClassName -eq 'MSFT_NetTCPConnection' -and $OperationTimeoutSec -eq 30 }
        Should -Invoke Get-CimInstance -Times 1 -Exactly -ParameterFilter { $ClassName -eq 'Win32_Process' -and $OperationTimeoutSec -eq 30 }
    }
}

Describe 'The watched run''s command' {
    BeforeEach { $testRecord = Start-TestRecord }
    AfterEach { Assert-NothingLeft $testRecord }

    It 'gives the Windows job its parameters as they were bound, and the process the script''s exit code' @WindowsJobObject {
        $echo = New-RunScript @'
param([string]$Text, [string[]]$List, [switch]$On, [switch]$Off, [int]$Number, [double]$Fraction, [string]$Empty, [string]$Out)
[IO.File]::WriteAllText($Out, (ConvertTo-Json -Compress -InputObject @{ Text = $Text; List = $List; On = [bool]$On; Off = [bool]$Off; Number = $Number; Fraction = $Fraction; Empty = $Empty; Count = $PSBoundParameters.Count; Silent = $env:KESTREL_SILENT }))
exit 7
'@
        $out = Join-Path $TestDrive 'parameters.json'
        $parameters = [ordered]@{
            Text = "it's `"`$HOME`" $([char]0x2018)quoted$([char]0x2019) & 100%"; List = @('a', 'b c', ''); On = [switch]$true; Off = [switch]$false
            Number = -3; Fraction = 0.25; Empty = ''; Out = $out
        }
        $command = Format-WatchedCommand -Script $echo -Parameters $parameters
        $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
        $savedSilent = $env:KESTREL_SILENT
        try {
            $env:KESTREL_SILENT = $null
            & (Get-Process -Id $PID).Path -NoProfile -ExecutionPolicy Bypass -File (Join-Path $library 'WatchedRun.ps1') $encoded
        } finally { $env:KESTREL_SILENT = $savedSilent }
        $LASTEXITCODE | Should -Be 7
        $read = [IO.File]::ReadAllText($out) | ConvertFrom-Json
        $read.Text | Should -BeExactly $parameters.Text
        $read.List | Should -Be @('a', 'b c', '')
        $read.On | Should -BeTrue
        $read.Off | Should -BeFalse
        $read.Number | Should -Be -3
        $read.Fraction | Should -Be 0.25
        $read.Count | Should -Be 8
        $read.Silent | Should -Be '1'
    }

    It 'refuses a value that it cannot pass on' {
        { ConvertTo-WatchLiteral @{ a = 1 } } | Should -Throw '*cannot pass a value of the type*'
    }
}

Describe 'Stop-WatchProcess' {
    It 'returns only once the process that it ended is gone, because Stop-Process only asks Windows to end it' {
        $handle = [pscustomobject]@{ Gone = $false; Limit = $null } | Add-Member -MemberType ScriptMethod -Name WaitForExit -Value { param($Milliseconds) $this.Limit = $Milliseconds; $this.Gone = $true; $true } -PassThru
        Mock Get-Process { $handle } -ParameterFilter { $Id -eq 4242 }
        Mock Stop-Process { } -ParameterFilter { $Id -eq 4242 }

        Stop-WatchProcess ([pscustomobject]@{ ProcessId = 4242; Name = 'adb.exe' }) | Should -Be 'adb.exe (4242)'

        Should -Invoke Stop-Process -Times 1 -Exactly
        $handle.Gone | Should -BeTrue
        $handle.Limit | Should -BeGreaterThan 0
    }

    It 'names a process that had already ended' {
        Mock Get-Process { } -ParameterFilter { $Id -eq 4242 }
        Mock Stop-Process { }

        Stop-WatchProcess ([pscustomobject]@{ ProcessId = 4242; Name = 'adb.exe' }) | Should -Be 'adb.exe (4242)'

        Should -Invoke Stop-Process -Times 0 -Exactly
    }
}

Describe 'Stop-WatchedRun' {
    BeforeEach {
        $events = [System.Collections.Generic.List[string]]::new()
        $folder = Join-Path $TestDrive "stop-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path $folder | Out-Null
        # A run whose process never ends by itself, so that the stop ends after its grace period.
        $process = [pscustomobject]@{ HasExited = $false; ExitCode = $null } | Add-Member -MemberType ScriptMethod -Name WaitForExit -Value { param($Milliseconds) Start-Sleep -Milliseconds ([math]::Min(20, $Milliseconds)); $false } -PassThru
        $run = [pscustomobject]@{ Folder = $folder; Process = $process }
        $timing = [pscustomobject]@{
            Grace = [TimeSpan]::FromMilliseconds(600); Leaf = [TimeSpan]::FromSeconds(1); Round = [TimeSpan]::FromMilliseconds(100)
            Poll = [TimeSpan]::FromMilliseconds(20); Acknowledge = [TimeSpan]::FromSeconds(2)
        }
        $call = [pscustomobject]@{ ProcessId = 4242; Name = 'adb.exe'; CreationDate = [datetime]::new(2026, 12, 7, 17, 0, 0) }
        $script:reads = 0
        Mock Send-WatchOutput { }
        Mock Test-WatchDeviceFailing { $false }
        Mock Stop-WatchedTree { [pscustomobject]@{ Killed = @(); Spared = @() } }
        Mock Get-WatchStopLeaves { $events.Add('leaves read'); @($call) }
        Mock Request-WatchedStop { $events.Add('stop asked') }
        Mock Stop-WatchProcess { $events.Add("ended $($Process.ProcessId)"); "$($Process.Name) ($($Process.ProcessId))" }
    }

    It 'ends the calls that the run waited for at the stall only once the run has taken its stop, so that the stop never cuts its finally blocks' {
        # The run takes the stop at the third look.
        Mock Test-WatchStopTaken { $script:reads++; $taken = $script:reads -ge 3; if ($taken) { $events.Add('stop taken') }; $taken }
        Mock Get-WatchRunTree { @($call) }

        $stop = Stop-WatchedRun -Run $run -Tail $null -Echo { } -Timing $timing

        @($events) | Should -Be @('leaves read', 'stop asked', 'stop taken', 'ended 4242')
        $stop.Ended | Should -Be @('adb.exe (4242)')
    }

    It 'ends no process that took the ID of a call that has ended meanwhile, and none that started after the stall' {
        Mock Test-WatchStopTaken { $true }
        $later = [pscustomobject]@{ ProcessId = 4243; Name = 'adb.exe'; CreationDate = [datetime]::new(2026, 12, 7, 17, 5, 0) }
        Mock Get-WatchRunTree { @([pscustomobject]@{ ProcessId = 4242; Name = 'adb.exe'; CreationDate = [datetime]::new(2026, 12, 7, 17, 4, 0) }, $later) }

        $stop = Stop-WatchedRun -Run $run -Tail $null -Echo { } -Timing $timing

        $stop.Ended | Should -BeNullOrEmpty
        Should -Invoke Stop-WatchProcess -Times 0 -Exactly
    }

    It 'ends the stalled calls after its limit also when the run does not say that it took the stop' {
        Mock Test-WatchStopTaken { $false }
        Mock Get-WatchRunTree { @($call) }
        $timing.Acknowledge = [TimeSpan]::FromMilliseconds(300)
        $timing.Grace = [TimeSpan]::FromMilliseconds(900)

        $stop = Stop-WatchedRun -Run $run -Tail $null -Echo { } -Timing $timing

        $stop.Ended | Should -Be @('adb.exe (4242)')
    }
}
Describe 'Watch-Run (Windows job objects)' @WindowsJobObject {
    BeforeEach {
        $testRecord = Start-TestRecord
        $savedAlert = $env:KESTREL_ALERT_DIR
        $env:KESTREL_ALERT_DIR = $null
    }
    AfterEach {
        $env:KESTREL_ALERT_DIR = $savedAlert
        Assert-NothingLeft $testRecord
    }

    It 'lets a run that keeps printing end with its own exit code and its output in the log and on the console, without an alarm' {
        $result = Invoke-TestRun -Script $printing -Parameters @{ Seconds = 4; Code = 3 }

        $result.ExitCode | Should -Be 3
        $result.Stall | Should -BeNullOrEmpty
        $result.Shown | Should -Match 'busy'
        $result.Shown | Should -Not -Match 'STALLED'
        [IO.File]::ReadAllText($result.Run.Log) | Should -Match 'busy'
        [IO.File]::ReadAllText((Join-Path $result.Run.Folder $WatchdogShownFile)) | Should -Be "$((Get-Item -LiteralPath $result.Run.Log).Length)" -Because 'the run waits for this count before it writes to the console itself'
        Test-Path -LiteralPath $result.Run.Evidence | Should -BeFalse
        $checks = @([IO.File]::ReadAllLines($result.Run.Journal))
        $checks.Count | Should -BeGreaterOrEqual 1
        $checks | ForEach-Object { $_ | Should -Match '^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d devices: fake-serial answered; notices: 0; progress: log=\d+ files=0 newest=0; checks without progress: 0; stall: none$' }
    }

    It 'does not stall a run whose device was slow once but answered when it was asked again' {
        $probes = New-FakeProbes -Answered { param($Number) $Number -ne 1 }
        $result = Invoke-TestRun -Script $printing -Parameters @{ Seconds = 6 } -Probes $probes

        $result.ExitCode | Should -Be 0
        $result.Stall | Should -BeNullOrEmpty
        # The first check and its confirmation, and a later check.
        $probes.Calls.Device | Should -BeGreaterThan 2
    }

    It 'stalls a run whose device does not answer at the check nor at the confirmation, with the line STALLED first and exit code 20' {
        $marker = Join-Path $TestDrive 'unanswered.txt'
        $result = Invoke-TestRun -Script $waiting -Parameters @{ Lines = 2; Marker = $marker } -Probes (New-FakeProbes -Answered { $false })

        $result.ExitCode | Should -Be 20
        $result.Stall.Signal | Should -Be 'device-unanswered'
        $lines = @($result.Shown -split '\r?\n')
        $stalled = [array]::IndexOf($lines, "STALLED: device-unanswered on fake-serial; evidence: $($result.Run.Evidence)")
        $stalled | Should -BeGreaterThan 0
        # The STALLED line is the watchdog's first line after the run's own lines.
        @($lines[0..($stalled - 1)] | Where-Object { $_ -like "Kestrel's watchdog*" }).Count | Should -Be 1
        $lines[$stalled + 1] | Should -BeLike "Kestrel's watchdog: fake get-state * It stops the run*"
        @([IO.File]::ReadAllLines($result.Run.Journal))[-1] | Should -BeLike '* devices: fake-serial did not answer; confirmation: fake-serial did not answer; notices: 0; stall: device-unanswered on fake-serial'
    }

    It 'stalls a run whose emulator is suspended' {
        $probes = New-FakeProbes -Suspended { $true }
        $result = Invoke-TestRun -Script $waiting -Parameters @{ Lines = 1 } -Serial 'emulator-5554' -Probes $probes

        $result.ExitCode | Should -Be 20
        $result.Stall.Signal | Should -Be 'emulator-suspended'
        $result.Stall.Serial | Should -Be 'emulator-5554'
        $result.Shown | Should -Match 'STALLED: emulator-suspended on emulator-5554; evidence: '
    }

    It 'stalls a run that made no progress at two checks in a row although its device answered' {
        $result = Invoke-TestRun -Script $waiting -Parameters @{ Lines = 1 }

        $result.ExitCode | Should -Be 20
        $result.Stall.Signal | Should -Be 'run-silent'
    }

    It 'does not stall a silent run while a notice expects it to be quiet, or its device offline, or while its progress files change' {
        foreach ($kind in 'Quiet', 'Offline', 'Progress') {
            $folder = Join-Path $TestDrive "results-$kind"
            New-Item -ItemType Directory -Path $folder | Out-Null
            $probes = New-FakeProbes -Answered { $false }
            $serial = @(if ($kind -eq 'Offline') { 'fake-serial' })

            # The first check comes after the notice, which the run opens right after it started.
            $result = Invoke-TestRun -Script $noticing -Parameters @{ Kind = $kind; Seconds = 8; Folder = $folder } -Serial $serial -Probes $probes -Timing (New-TestTiming -Interval 3)

            $result.Stall | Should -BeNullOrEmpty -Because $kind
            $result.ExitCode | Should -Be 0 -Because $kind
            if ($kind -eq 'Offline') { $probes.Calls.Device | Should -BeLessOrEqual 1 -Because 'the notice comes right after the first line' }
        }
    }

    It 'writes the evidence with the signal, the probes, adb devices and only the run log''s last 40 lines' {
        $result = Invoke-TestRun -Script $waiting -Parameters @{ Lines = 100 } -Probes (New-FakeProbes -Answered { $false })

        $evidence = [IO.File]::ReadAllText($result.Run.Evidence)
        $evidence | Should -Match "signal: device-unanswered on fake-serial: fake get-state \d+: no answer"
        $evidence | Should -Match ([regex]::Escape("run log: $($result.Run.Log), "))
        $evidence | Should -Match 'fake-serial device'
        $evidence | Should -Match 'probes at the check \(.*\):\n  fake-serial: fake get-state 1: no answer'
        $evidence | Should -Match 'probes at the confirmation \(.*\):\n  fake-serial: fake get-state 2: no answer'
        $evidence | Should -Match '\| line 061\n'
        $evidence | Should -Match '\| line 100\n'
        $evidence | Should -Not -Match 'line 060'
        @([regex]::Matches($evidence, '(?m)^\| ')).Count | Should -BeLessOrEqual 80
    }

    It 'asks a run to stop by ending the process that it waits for, so that its finally block runs' {
        $marker = Join-Path $TestDrive 'honoured.txt'
        $result = Invoke-TestRun -Script $waiting -Parameters @{ Lines = 1; Marker = $marker } -Probes (New-FakeProbes -Answered { $false })

        $result.ExitCode | Should -Be 20
        Test-Path -LiteralPath $marker | Should -BeTrue
        $result.Shown | Should -Match 'the finally block ran'
        $result.Shown | Should -Match "The watchdog's stop: it asked the run to stop; it ended (pwsh|powershell)\.exe \(\d+\) at the end of the run's tree; the run ended by itself \d+ s after the stop began, with exit code \d+, so its finally blocks ran"
        [IO.File]::ReadAllText($result.Run.Evidence) | Should -Match "the run ended by itself"
    }

    It 'unwinds a run that waits in PowerShell through its finally blocks, as Ctrl+C does' {
        $marker = Join-Path $TestDrive 'sleeping.txt'

        $result = Invoke-TestRun -Script $sleeping -Parameters @{ Marker = $marker } -Probes (New-FakeProbes -Answered { $false }) -Timing (New-TestTiming -Grace 20)

        $result.ExitCode | Should -Be 20
        Test-Path -LiteralPath $marker | Should -BeTrue
        $result.Shown | Should -Match 'the run stops, because its watchdog asked it to stop \(the run stalled\); its finally blocks run now'
        $result.Shown | Should -Match "The watchdog's stop: it asked the run to stop; the run ended by itself \d+ s after the stop began"
    }

    It 'unwinds a run that waits for the owner''s answer through its finally blocks' {
        $marker = Join-Path $TestDrive 'asking.txt'

        $result = Invoke-TestRun -Script $asking -Parameters @{ Marker = $marker } -Probes (New-FakeProbes -Answered { $false }) -Timing (New-TestTiming -Grace 20)

        $result.ExitCode | Should -Be 20
        Test-Path -LiteralPath $marker | Should -BeTrue
        $result.Shown | Should -Match 'the run ended by itself'
    }

    It 'shows the prompt on the console only, so that neither the run log nor the evidence holds it' {
        $marker = Join-Path $TestDrive 'prompt.txt'
        $secret = "Privet Drive $([guid]::NewGuid().ToString('N'))"

        $result = Invoke-TestRun -Script $asking -Parameters @{ Marker = $marker; Prompt = "Set Home to $secret" } -Probes (New-FakeProbes -Answered { $false }) -Timing (New-TestTiming -Grace 20)

        $result.ExitCode | Should -Be 20
        Test-Path -LiteralPath $marker | Should -BeTrue
        [IO.File]::ReadAllText($result.Run.Log) | Should -Match 'started'
        [IO.File]::ReadAllText($result.Run.Log) | Should -Not -Match $secret
        [IO.File]::ReadAllText($result.Run.Evidence) | Should -Not -Match $secret
        $result.Shown | Should -Not -Match $secret
    }

    It 'stops a run whose console gives no line to the owner''s prompt, through its finally blocks, without an answer' {
        $marker = Join-Path $TestDrive 'unanswered.txt'

        $result = Invoke-TestRun -Script $unanswered -Parameters @{ Marker = $marker } -Timing (New-TestTiming -Interval 20 -Grace 20)

        $result.Stall | Should -BeNullOrEmpty
        $result.ExitCode | Should -Be 1
        Test-Path -LiteralPath "$marker.item" | Should -BeFalse -Because 'no item may start without the owner''s answer'
        Test-Path -LiteralPath $marker | Should -BeTrue
        $result.Shown | Should -Match "the run stops, because the owner's console gave no answer \(its input ended, or Ctrl\+C\); its finally blocks run now"
        $log = [IO.File]::ReadAllLines($result.Run.Log)
        ($log -join "`n") | Should -Not -Match 'private typed fixture| Q '
        $items = @($log -match '^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d owner (prompt|answer): ' -replace '^.{19} owner ', '')
        $items | Should -BeExactly @(
            'prompt: [dry run] Dry item', 'answer: go'
            'prompt: [unattended] Automatic item', 'answer: skip'
            'prompt: First item', 'answer: go'
            'prompt: Second item', 'answer: quit'
            'prompt: Press Enter to call the test contact', 'answer: no answer'
        )
    }

    It 'lets the restores'' own calls run while the device answers again' {
        $marker = Join-Path $TestDrive 'restore-answered.txt'
        # The device does not answer at the check and at its confirmation, and answers during the stop.
        $probes = New-FakeProbes -Answered { param($Number) $Number -gt 2 }

        $result = Invoke-TestRun -Script $waiting -Parameters @{ Lines = 1; Marker = $marker; Restore = 4 } -Probes $probes -Timing (New-TestTiming -Grace 20)

        $result.ExitCode | Should -Be 20
        [IO.File]::ReadAllText("$marker.restore") | Should -Be '0' -Because 'the restore''s call of 4 s ended by itself'
        $result.Shown | Should -Not -Match "ended the run's later calls"
    }

    It 'ends the restores'' calls that wait on a device that does not answer' {
        $marker = Join-Path $TestDrive 'restore-unanswered.txt'

        $result = Invoke-TestRun -Script $waiting -Parameters @{ Lines = 1; Marker = $marker; Restore = 30 } -Probes (New-FakeProbes -Answered { $false }) -Timing (New-TestTiming -Grace 20)

        $result.ExitCode | Should -Be 20
        [IO.File]::ReadAllText("$marker.restore") | Should -Not -Be '0'
        $result.Shown | Should -Match "while the device did not answer, it ended the run's later calls (pwsh|powershell)\.exe \(\d+\)"
        $result.Shown | Should -Match 'the run ended by itself'
    }

    It 'ends the whole tree of a run that does not stop, by its IDs, after the grace period' {
        $marker = Join-Path $TestDrive 'ignored.txt'
        $tree = [System.Collections.Generic.List[int]]::new()
        $holder = [pscustomobject]@{ Run = $null }
        # A closure finds no function of the test's scope, so it gets this one as a variable.
        $readTree = ${function:Get-WatchRunTree}
        $probes = New-FakeProbes -Answered { $false } -OnProbe { param($Number) if ($Number -eq 1) { foreach ($process in & $readTree $holder.Run) { $tree.Add([int]$process.ProcessId) } } }.GetNewClosure()
        $shown = [Text.StringBuilder]::new()
        $timing = New-TestTiming -Grace 3
        $holder.Run = Start-WatchedRun -Script $ignoring -Parameters @{ Marker = $marker } -LogFolder (Join-Path $TestDrive 'run-logs') -Timing $timing
        $started = [DateTime]::UtcNow

        $result = Watch-Run -Run $holder.Run -Serial 'fake-serial' -Timing $timing -Probes $probes -Echo { param($Text) $null = $shown.Append($Text) }.GetNewClosure()

        $result.ExitCode | Should -Be 20
        ([DateTime]::UtcNow - $started).TotalSeconds | Should -BeGreaterThan 3
        $tree.Count | Should -BeGreaterOrEqual 2
        foreach ($id in $tree) { Get-Process -Id $id -ErrorAction SilentlyContinue | Should -BeNullOrEmpty -Because "process $id was in the run's tree" }
        Test-Path -LiteralPath $marker | Should -BeFalse
        $shown.ToString() | Should -Match 'the run did not end within the grace period, so the watchdog ended its process tree \(.*cmd\.exe \(\d+\)\)'
    }

    It 'handles a fault of its own check as a stall, with the evidence, the line STALLED, the stop and exit code 20' {
        $marker = Join-Path $TestDrive 'fault.txt'
        $probes = New-FakeProbes
        $probes.Device = { param($Serial) throw "the probe of $Serial broke" }

        $result = Invoke-TestRun -Script $sleeping -Parameters @{ Marker = $marker } -Probes $probes -Timing (New-TestTiming -Grace 20)

        $result.ExitCode | Should -Be 20
        $result.Stall.Signal | Should -Be 'watchdog-fault'
        $result.Shown | Should -Match "STALLED: watchdog-fault; evidence: "
        [IO.File]::ReadAllText($result.Run.Evidence) | Should -Match "signal: watchdog-fault: the watchdog's check failed: the probe of fake-serial broke"
        Test-Path -LiteralPath $marker | Should -BeTrue
    }

    It 'stops the run through its finally blocks when its watchdog''s process ends' {
        $marker = Join-Path $TestDrive 'orphan.txt'
        $watchdog = Start-ProcessWatchdog -Script $sleeping -Marker $marker

        Stop-Process -Id $watchdog.Process.Id -Force
        $deadline = (Get-Date).AddSeconds(30)
        while (-not (Test-Path -LiteralPath $marker) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 200 }

        Test-Path -LiteralPath $marker | Should -BeTrue
        $deadline = (Get-Date).AddSeconds(30)
        while (@(Get-LeftProcess -Since $testRecord.Since) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 200 }
        @(Get-LeftProcess -Since $testRecord.Since) | Should -BeNullOrEmpty
        $log = Get-ChildItem -LiteralPath $watchdog.Logs -Filter '*.log' -File | Select-Object -Last 1
        [IO.File]::ReadAllText($log.FullName) | Should -Match 'the run stops, because its watchdog has ended'
    }

    It 'ends the run''s processes when its watchdog has ended and the stop does not end within the grace period' {
        $marker = Join-Path $TestDrive 'orphan-stuck.txt'
        $watchdog = Start-ProcessWatchdog -Script $ignoring -Marker $marker -InFinally -Grace 3

        Stop-Process -Id $watchdog.Process.Id -Force
        $deadline = (Get-Date).AddSeconds(40)
        while (@(Get-LeftProcess -Since $testRecord.Since) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 200 }

        @(Get-LeftProcess -Since $testRecord.Since) | Should -BeNullOrEmpty
        [IO.File]::ReadAllText($marker) | Should -Be 'finally began'
    }

    It 'ends the run''s processes through its job when both its watchdog and its child have ended' {
        $marker = Join-Path $TestDrive 'orphan-job.txt'
        $watchdog = Start-ProcessWatchdog -Script $waiting -Marker $marker
        $child = @(Get-LeftProcess -Since $testRecord.Since | Where-Object { $_.Name -ne 'cmd.exe' -and "$($_.CommandLine)" -match '-EncodedCommand' })
        $child.Count | Should -Be 1

        Stop-Process -Id $watchdog.Process.Id -Force
        Stop-Process -Id $child[0].ProcessId -Force
        $deadline = (Get-Date).AddSeconds(20)
        while (@(Get-LeftProcess -Since $testRecord.Since) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 200 }

        @(Get-LeftProcess -Since $testRecord.Since) | Should -BeNullOrEmpty -Because 'the job ends the run''s waiting child'
        Test-Path -LiteralPath $marker | Should -BeFalse
    }

    It 'leaves the processes that a run started, as a Gradle daemon, running after the run ended' {
        $marker = Join-Path $TestDrive 'daemon-end.txt'
        $daemon = $null
        try {
            $result = Invoke-TestRun -Script $leaving -Parameters @{ Marker = $marker; End = $true } -Timing (New-TestTiming -Interval 20)
            $daemon = Get-LeftDaemon $marker
            $daemon | Should -Not -BeNullOrEmpty -Because 'the run''s daemon started'

            $result.ExitCode | Should -Be 0
            Start-Sleep -Seconds 1
            $daemon.HasExited | Should -BeFalse -Because 'the watchdog and the child let go of the job without ending its processes'
        } finally {
            if ($daemon -and -not $daemon.HasExited) { $daemon.Kill(); $daemon.WaitForExit() }
        }
    }

    It 'leaves them running after a stop that followed its watchdog''s end and that ended' {
        $marker = Join-Path $TestDrive 'daemon-stop.txt'
        $daemon = $null
        try {
            $watchdog = Start-ProcessWatchdog -Script $leaving -Marker $marker
            $daemon = Get-LeftDaemon $marker
            $daemon | Should -Not -BeNullOrEmpty -Because 'the run''s daemon started'

            Stop-Process -Id $watchdog.Process.Id -Force
            $deadline = (Get-Date).AddSeconds(30)
            while (@(Get-LeftProcess -Since $testRecord.Since | Where-Object { $_.ProcessId -ne $daemon.Id }) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 200 }

            [IO.File]::ReadAllText($marker) | Should -Be 'finally ran'
            @(Get-LeftProcess -Since $testRecord.Since | Where-Object { $_.ProcessId -ne $daemon.Id }) | Should -BeNullOrEmpty
            $daemon.HasExited | Should -BeFalse -Because 'the child let go of the job without ending its processes once its stop had ended'
        } finally {
            if ($daemon -and -not $daemon.HasExited) { $daemon.Kill(); $daemon.WaitForExit() }
        }
    }

    It 'leaves them running when the watchdog ended the run''s tree and its own release of the job did not run' {
        $marker = Join-Path $TestDrive 'daemon-abandoned.txt'
        $daemon = $null
        try {
            $watchdog = Start-Process -FilePath (Get-Process -Id $PID).Path -PassThru -WindowStyle Hidden -ArgumentList '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $abandoning, `
                '-Script', $leaving, '-Marker', $marker, '-Logs', (Join-Path $TestDrive 'abandoning-logs')
            $watchdog.WaitForExit(60000) | Should -BeTrue
            $daemon = Get-LeftDaemon $marker
            $daemon | Should -Not -BeNullOrEmpty -Because 'the run''s daemon started'

            Start-Sleep -Seconds 1
            $daemon.HasExited | Should -BeFalse -Because 'the watchdog lets go of the job without ending its processes when its process ends'
            @(Get-LeftProcess -Since $testRecord.Since | Where-Object { $_.ProcessId -ne $daemon.Id }) | Should -BeNullOrEmpty
        } finally {
            if ($daemon -and -not $daemon.HasExited) { $daemon.Kill(); $daemon.WaitForExit() }
        }
    }

    It 'ends them through the job when the stop that followed its watchdog''s end did not end within the grace period' {
        $marker = Join-Path $TestDrive 'daemon-stuck.txt'
        $daemon = $null
        try {
            $watchdog = Start-ProcessWatchdog -Script $leaving -Marker $marker -InFinally -Grace 3
            $daemon = Get-LeftDaemon $marker
            $daemon | Should -Not -BeNullOrEmpty -Because 'the run''s daemon started'

            Stop-Process -Id $watchdog.Process.Id -Force
            $deadline = (Get-Date).AddSeconds(40)
            while (@(Get-LeftProcess -Since $testRecord.Since) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 200 }

            [IO.File]::ReadAllText($marker) | Should -Be 'finally ran'
            $daemon.HasExited | Should -BeTrue -Because 'the job ends every process of the run after the grace period'
            @(Get-LeftProcess -Since $testRecord.Since) | Should -BeNullOrEmpty
        } finally {
            if ($daemon -and -not $daemon.HasExited) { $daemon.Kill(); $daemon.WaitForExit() }
        }
    }

    It 'writes an alert with the evidence''s path and the stop into the folder that KESTREL_ALERT_DIR names' {
        $alerts = Join-Path $TestDrive 'alerts'
        $env:KESTREL_ALERT_DIR = $alerts

        $result = Invoke-TestRun -Script $waiting -Parameters @{ Lines = 1 } -Probes (New-FakeProbes -Answered { $false })

        $files = @(Get-ChildItem -LiteralPath $alerts -File)
        $files.Count | Should -Be 1
        $text = @([IO.File]::ReadAllLines($files[0].FullName))
        $text[0] | Should -Be "STALLED: device-unanswered on fake-serial; evidence: $($result.Run.Evidence)"
        $text | Should -Contain "run log: $($result.Run.Log)"
        $text[-1] | Should -BeLike "The watchdog's stop: *the run ended by itself*"
    }

    It 'writes no alert without KESTREL_ALERT_DIR' {
        Write-WatchAlert -Run ([pscustomobject]@{ Script = 'x.ps1'; Log = 'x.log'; Evidence = 'x.log.stall.txt'; Process = [pscustomobject]@{ Id = 1 } }) `
            -Stall ([pscustomobject]@{ Signal = 'run-silent'; Serial = '' }) | Should -BeNullOrEmpty
    }
}

Describe 'Get-WatchLeaves' {
    BeforeEach { $testRecord = Start-TestRecord }
    AfterEach { Assert-NothingLeft $testRecord }

    It 'names the processes at the end of the tree below the run''s shell, without console hosts and emulators' {
        $time = [DateTime]::new(2026, 12, 6, 12, 0, 0)
        $tree = @(
            [pscustomobject]@{ ProcessId = 1; ParentProcessId = 0; Name = 'cmd.exe'; CreationDate = $time }
            [pscustomobject]@{ ProcessId = 2; ParentProcessId = 1; Name = 'pwsh.exe'; CreationDate = $time }
            [pscustomobject]@{ ProcessId = 3; ParentProcessId = 2; Name = 'java.exe'; CreationDate = $time }
            [pscustomobject]@{ ProcessId = 4; ParentProcessId = 3; Name = 'adb.exe'; CreationDate = $time }
            [pscustomobject]@{ ProcessId = 5; ParentProcessId = 4; Name = 'conhost.exe'; CreationDate = $time }
            [pscustomobject]@{ ProcessId = 6; ParentProcessId = 2; Name = 'emulator.exe'; CreationDate = $time }
            [pscustomobject]@{ ProcessId = 7; ParentProcessId = 6; Name = 'qemu-system-x86_64.exe'; CreationDate = $time }
        )
        @(Get-WatchLeaves -Tree $tree -RootId 1 | ForEach-Object { $_.ProcessId }) | Should -Be @(4)
        @(Get-WatchLeaves -Tree $tree[0..1] -RootId 1).Count | Should -Be 0
    }
}

Describe 'The scripts of scripts\' {
    BeforeEach { $testRecord = Start-TestRecord }
    AfterEach { Assert-NothingLeft $testRecord }

    BeforeAll {
        # The commands and scripts through which a script reaches a device.
        $deviceCommands = 'Get-Adb', 'Assert-TestDevice', 'Invoke-TimedProcess', 'Start-EmulatorProcess', 'Restart-KestrelEmulator', 'Invoke-KestrelColdBoot'
        $deviceScripts = 'hook', 'install', 'connected-test', 'eval', 'push-models', 'cold-boot', 'start-emulator', 'stop-emulator', 'listen-check', 'voice-test'
        $entry = '^if \(-not \(Test-WatchedRun\)\) \{ exit \(Invoke-WatchedRun -Script \$PSCommandPath -Parameters \$PSBoundParameters -Serial (.+) -WatchIntervalMinutes \$WatchIntervalMinutes -ProofInterval:\$ProofInterval\) \}$'
        $scripts = @(foreach ($file in Get-ChildItem "$PSScriptRoot\..\*.ps1") {
                $tokens = $null
                $errors = $null
                $tree = [System.Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$tokens, [ref]$errors)
                $commands = @($tree.FindAll({ param($node) $node -is [System.Management.Automation.Language.CommandAst] }, $true) | ForEach-Object { $_.CommandElements[0].Extent.Text })
                $usesDevice = @($commands | Where-Object { $_ -in $deviceCommands -or $_ -match "\\($($deviceScripts -join '|'))\.ps1""?$" }).Count -gt 0
                [pscustomobject]@{ Name = $file.Name; Tree = $tree; UsesDevice = $usesDevice }
            })
        # Every script that is on neither list is a long device script, also one that a later plan adds.
        $unwatched = @((Get-ShortDeviceScripts).Keys) + @((Get-NonDeviceScripts).Keys)
        $long = @($scripts | Where-Object { $_.Name -notin $unwatched })

        # A script's source as Find-PromptWrite takes it, with its name and its parsed tree.
        function ConvertTo-ParsedScript([string]$Source) {
            $tokens = $null
            $errors = $null
            [pscustomobject]@{ Name = 'source'; Tree = [System.Management.Automation.Language.Parser]::ParseInput($Source, [ref]$tokens, [ref]$errors) }
        }

        # The places in $Scripts, each with its Name and its parsed Tree, that write a prompt of the owner's anywhere but on
        # the console: a command that writes to a stream, to the host or to a file, with the prompt anywhere in its
        # pipeline; a method of [Console], $Host or $PSCmdlet that writes; and output, a pipeline that an expression with
        # the prompt leads, whose value is the output of its function or script, also from a script block that `&` or `.`
        # runs or that ForEach-Object runs for each item. Such a pipeline passes its value on unless it ends in Out-Null,
        # in ForEach-Object, whose output is its block's, or in a command that takes the prompt to the console
        # (Write-OwnerConsole and the asking commands). Only Write-OwnerConsole writes to the console alone. A prompt is
        # $Prompt, and any variable that a function gives to an asking command as its prompt, in the same function.
        function Find-PromptWrite([object[]]$Scripts) {
            $asking = 'Request-OwnerItem', 'Request-OwnerItemAnswer', 'Read-OwnerAnswer', 'Read-Choice', 'Read-YesNoAnswer'
            $writing = 'Write-Host', 'Write-Output', 'Write-Warning', 'Write-Verbose', 'Write-Information', 'Write-Error', 'Write-Debug', 'echo', 'Out-Host', 'Out-Default',
                'Tee-Object', 'Add-Content', 'Set-Content', 'Out-File'
            $eachItem = 'ForEach-Object', '%', 'foreach'
            $ending = @('Out-Null', 'Write-OwnerConsole') + $asking + $eachItem
            foreach ($script in $Scripts) {
                $tree = $script.Tree
                # The function around a node, or the script itself.
                $scopeOf = {
                    param($Node)
                    for ($parent = $Node.Parent; $parent; $parent = $parent.Parent) {
                        if ($parent -is [System.Management.Automation.Language.FunctionDefinitionAst]) { return $parent.Extent.StartOffset }
                    }
                    -1
                }
                $variablesOf = { param($Node) @($Node.FindAll({ param($node) $node -is [System.Management.Automation.Language.VariableExpressionAst] }, $true)) }
                $prompts = @{}
                foreach ($command in @($tree.FindAll({ param($node) $node -is [System.Management.Automation.Language.CommandAst] -and $node.GetCommandName() -in $asking }, $true))) {
                    $elements = @($command.CommandElements | Select-Object -Skip 1)
                    $given = for ($index = 0; $index -lt $elements.Count; $index++) {
                        $element = $elements[$index]
                        if ($element -is [System.Management.Automation.Language.CommandParameterAst]) {
                            if ($element.ParameterName -eq 'Prompt') { if ($element.Argument) { $element.Argument } else { $elements[$index + 1] } }
                            if (-not $element.Argument) { $index++ }
                            continue
                        }
                        $element
                        break
                    }
                    foreach ($variable in @($given | ForEach-Object { & $variablesOf $_ })) {
                        $prompts["$(& $scopeOf $command)/$($variable.VariablePath.UserPath)"] = $true
                    }
                }
                # A pipeline's value is output when its statement is the body's own, in its function or script, or in an
                # if, a loop or a try there, and not the value of an assignment, nor a part of an expression or a command,
                # such as a subexpression in a string or an argument. In a script block that `&` or `.` runs, or that
                # ForEach-Object runs, it is output when the command that runs the block ends a pipeline whose value is.
                $isOutput = {
                    param($Pipeline)
                    for ($parent = $Pipeline.Parent; $parent; $parent = $parent.Parent) {
                        if ($parent -is [System.Management.Automation.Language.AssignmentStatementAst]) { return $false }
                        if ($parent -is [System.Management.Automation.Language.ExpressionAst] -or $parent -is [System.Management.Automation.Language.CommandBaseAst]) { return $false }
                        if ($parent -is [System.Management.Automation.Language.ScriptBlockAst]) {
                            if ($null -eq $parent.Parent -or $parent.Parent -is [System.Management.Automation.Language.FunctionDefinitionAst]) { return $true }
                            $block = $parent.Parent
                            $command = $block.Parent
                            if ($block -isnot [System.Management.Automation.Language.ScriptBlockExpressionAst] -or $command -isnot [System.Management.Automation.Language.CommandAst]) { return $false }
                            $invoked = $command.InvocationOperator -in 'Ampersand', 'Dot' -and $command.CommandElements[0] -eq $block
                            $perItem = $command.GetCommandName() -in $eachItem -and $command.CommandElements[0] -ne $block
                            $outer = $command.Parent
                            if (-not ($invoked -or $perItem) -or $outer -isnot [System.Management.Automation.Language.PipelineAst] -or $outer.PipelineElements[-1] -ne $command) { return $false }
                            return & $isOutput $outer
                        }
                    }
                    $false
                }
                $isMethodWrite = {
                    param($Node)
                    $Node -is [System.Management.Automation.Language.InvokeMemberExpressionAst] -and $Node.Member.Extent.Text -match '^Write' -and
                        $Node.Expression.Extent.Text -match '^(\[(System\.)?Console\]|\$Host\b|\$PSCmdlet\b)'
                }
                # Each write: the node that it is found at, and the node whose variables are what it writes.
                $writes = @(
                    foreach ($command in @($tree.FindAll({ param($node) $node -is [System.Management.Automation.Language.CommandAst] -and $node.GetCommandName() -in $writing }, $true))) {
                        $at = if ($command.Parent -is [System.Management.Automation.Language.PipelineAst]) { $command.Parent } else { $command }
                        [pscustomobject]@{ At = $at; Holds = $at }
                    }
                    foreach ($call in @($tree.FindAll({ param($node) & $isMethodWrite $node }, $true))) { [pscustomobject]@{ At = $call; Holds = $call } }
                    # A method's write is found above, also when it is a statement of its own, and a pipeline with a writing
                    # command is found as that command's.
                    foreach ($pipeline in @($tree.FindAll({
                                    param($node)
                                    $node -is [System.Management.Automation.Language.PipelineAst] -and
                                        $node.PipelineElements[0] -is [System.Management.Automation.Language.CommandExpressionAst] -and
                                        -not ($node.PipelineElements.Count -eq 1 -and (& $isMethodWrite $node.PipelineElements[0].Expression)) -and
                                        -not @($node.PipelineElements | Select-Object -Skip 1 | Where-Object { $_.GetCommandName() -in $writing }) -and
                                        ($node.PipelineElements.Count -eq 1 -or $node.PipelineElements[-1].GetCommandName() -notin $ending) -and
                                        ($node.Parent -is [System.Management.Automation.Language.NamedBlockAst] -or $node.Parent -is [System.Management.Automation.Language.StatementBlockAst] -or
                                            $node.Parent -is [System.Management.Automation.Language.ReturnStatementAst]) -and (& $isOutput $node)
                                }, $true))) {
                        [pscustomobject]@{ At = $pipeline; Holds = $pipeline.PipelineElements[0] }
                    }
                )
                foreach ($write in $writes) {
                    $scope = & $scopeOf $write.At
                    $named = @(& $variablesOf $write.Holds | Where-Object { $_.VariablePath.UserPath -eq 'Prompt' -or $prompts.ContainsKey("$scope/$($_.VariablePath.UserPath)") })
                    if ($named) { "$($script.Name):$($write.At.Extent.StartLineNumber): $($write.At.Extent.Text)" }
                }
            }
        }
    }

    It 'are found, and the listed ones exist and are on one list only' {
        $long.Count | Should -BeGreaterOrEqual 17
        foreach ($name in 'connected-test.ps1', 'eval.ps1', 'voice-test.ps1', 'command-test.ps1', 'listen-check.ps1', 'a71-agent.ps1', 'upgrade-test.ps1') { $long.Name | Should -Contain $name }
        foreach ($name in $unwatched) { Test-Path -LiteralPath "$PSScriptRoot\..\$name" | Should -BeTrue -Because $name }
        @($unwatched | Group-Object | Where-Object { $_.Count -gt 1 }) | Should -BeNullOrEmpty
    }

    It 'use no device when they are listed as scripts without one' {
        foreach ($script in @($scripts | Where-Object { (Get-NonDeviceScripts).ContainsKey($_.Name) })) {
            $script.UsesDevice | Should -BeFalse -Because "$($script.Name) is listed as a script without a device"
        }
    }

    It 'each start with the watchdog''s entry point, with a device, before any statement other than the libraries, $ErrorActionPreference and functions' {
        foreach ($script in $long) {
            $statements = @($script.Tree.EndBlock.Statements)
            $at = -1
            for ($index = 0; $index -lt $statements.Count; $index++) {
                $pattern = if ($script.Name -eq 'eval.ps1') { $entry.Replace('-not', '\(Get-EvalDevice @\(\$EvalArguments\)\) -and -not') } else { $entry }
                if ($statements[$index].Extent.Text -match $pattern) { $at = $index; break }
            }
            $at | Should -BeGreaterOrEqual 0 -Because "$($script.Name) must start with the watchdog's entry point"
            $Matches[1] | Should -Not -Be '@()' -Because "$($script.Name) must give the watchdog its device"
            foreach ($before in $statements[0..$at] | Select-Object -SkipLast 1) {
                $allowed = $before -is [System.Management.Automation.Language.FunctionDefinitionAst] -or
                    ($script.Name -eq 'eval.ps1' -and $before.Extent.Text -ceq 'Assert-EvalInputs @($EvalArguments)') -or
                    $before.Extent.Text -match '^\$ErrorActionPreference = ''Stop''$' -or
                    $before.Extent.Text -match '^\. "\$PSScriptRoot\\lib\\\w+\.ps1"$'
                $allowed | Should -BeTrue -Because "$($script.Name) runs '$($before.Extent.Text)' before the watchdog's entry point"
            }
            @($script.Tree.FindAll({ param($node) $node -is [System.Management.Automation.Language.CommandAst] -and $node.GetCommandName() -eq 'Invoke-WatchedRun' }, $true)).Count |
                Should -Be 1 -Because $script.Name
        }
    }

    It 'never write a prompt of the owner''s anywhere but through Write-OwnerConsole, because every other way can reach the run log or a file' {
        $libraries = @(foreach ($file in Get-ChildItem "$PSScriptRoot\..\lib\*.ps1") {
                $tokens = $null
                $errors = $null
                [pscustomobject]@{ Name = "lib\$($file.Name)"; Tree = [System.Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$tokens, [ref]$errors) }
            })

        @(Find-PromptWrite -Scripts (@($long) + $libraries)) | Should -BeNullOrEmpty -Because 'a prompt goes to the console only, through Write-OwnerConsole'
    }

    It 'find a prompt that a script writes in any way that reaches the run log or a file' {
        $writes = @(
            'function F([string]$Prompt) { Write-Host "Asking: $Prompt" }'
            'function F([string]$Prompt) { Write-Output $Prompt }'
            'function F([string]$Prompt) { Write-Error $Prompt }'
            'function F([string]$Prompt) { Write-Debug $Prompt }'
            'function F([string]$Prompt) { $Prompt | Out-Host }'
            'function F([string]$Prompt) { "Asking: $Prompt" | Out-Default }'
            'function F([string]$Prompt) { "Asking: $Prompt" }'
            'function F([string]$Prompt) { if ($Prompt) { $Prompt } }'
            'function F([string]$Prompt) { return "Asking: $Prompt" }'
            'function F([string]$Prompt) { [Console]::WriteLine($Prompt) }'
            'function F([string]$Prompt) { $null = [System.Console]::Out.Write("$Prompt ") }'
            'function F([string]$Prompt) { $null = $Host.UI.WriteLine($Prompt) }'
            'function F([string]$Item) { $text = "Set $Item"; Read-OwnerAnswer $text; [Console]::Error.WriteLine($text) }'
            'function F([string]$Prompt) { 1..2 | ForEach-Object { "$Prompt $_" } }'
            'function F([string]$Prompt) { & { "Asking: $Prompt" } }'
            'function F([string]$Prompt) { . { $Prompt } }'
            'function F([string]$Prompt) { "$Prompt" | Sort-Object }'
            'function F([string]$Prompt) { $null = $PSCmdlet.WriteVerbose($Prompt) }'
            'function F([string]$Prompt) { $null = $Prompt | Tee-Object -FilePath answers.txt }'
            'function F([string]$Prompt) { Add-Content -Path answers.txt -Value $Prompt }'
            'function F([string]$Prompt) { $Prompt | Out-File answers.txt }'
        )
        # Every case is checked, so that a failure names all the cases that the check got wrong.
        @($writes | Where-Object { @(Find-PromptWrite -Scripts (ConvertTo-ParsedScript $_)).Count -ne 1 }) | Should -BeNullOrEmpty -Because 'each of them writes its prompt once'

        $kept = @(
            'function F([string]$Prompt) { Write-OwnerConsole "[dry run] $Prompt" }'
            'function F([string]$Prompt) { $answer = "$(Read-OwnerAnswer $Prompt)".Trim(); if ($answer) { ''go'' } }'
            'function F([string]$Prompt) { $text = if ($Prompt) { $Prompt } else { ''none'' }; Write-OwnerConsole $text }'
            'function F([string]$Prompt) { @(''a'') | Where-Object { $_ -ne $Prompt } | Out-Null }'
            'function F([string]$Prompt) { Read-Host $Prompt }'
            'function F([string]$Item) { Read-OwnerAnswer $Item }; function G([string]$Item) { Write-Host $Item }'
            'function F([string]$Prompt) { Write-OwnerConsole "Asking: $($Prompt.Trim())" }'
            'function F($Item) { Read-OwnerAnswer "Set $($Item.Name)" }'
            'function F([string]$Prompt) { $text = & { $Prompt }; Write-OwnerConsole $text }'
            'function F([string]$Prompt) { & { $Prompt } | Out-Null }'
            'function F([string]$Prompt) { $Prompt | Out-Null }'
            'function F([string]$Prompt) { 1..2 | Where-Object { $_ -eq $Prompt.Length } }'
            'function F([string]$Prompt) { $Prompt | ForEach-Object { ''asked'' } }'
        )
        @($kept | Where-Object { @(Find-PromptWrite -Scripts (ConvertTo-ParsedScript $_)).Count -ne 0 }) | Should -BeNullOrEmpty -Because 'none of them writes a prompt anywhere but on the console'
    }

    It 'leave the watchdog''s rule to scripts\lib\Watchdog.ps1' {
        foreach ($file in Get-ChildItem "$PSScriptRoot\..\*.ps1", "$PSScriptRoot\..\lib\*.ps1" | Where-Object { $_.Name -notin 'Watchdog.ps1', 'WatchedRun.ps1' }) {
            [IO.File]::ReadAllText($file.FullName) | Should -Not -Match 'KESTREL_WATCH_LOG|KESTREL_ALERT_DIR|MSFT_NetTCPConnection|WaitReason|Read-WatchDevice|Watch-Run\b|KestrelWatch\.' -Because $file.Name
        }
    }
}

Describe 'Remove-OldRunLogs' {
    BeforeEach { $testRecord = Start-TestRecord }
    AfterEach { Assert-NothingLeft $testRecord }

    It 'keeps the newest runs, those younger than the limit, and stalled runs until they were reviewed' {
        $folder = Join-Path $TestDrive "retention-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path $folder | Out-Null
        $now = [DateTime]::new(2026, 12, 20, 12, 0, 0, [DateTimeKind]::Utc)
        # Runs 1 to 60, each a day older than the one before; run 55 stalled and was not reviewed, run 56 stalled and was.
        foreach ($number in 1..60) {
            $log = Join-Path $folder ('connected-test-20261101-{0:000000}-100.log' -f $number)
            $time = $now.AddDays(-$number)
            foreach ($path in @($log, "$log.checks.txt") + $(if ($number -in 55, 56) { "$log.stall.txt" }) + $(if ($number -eq 56) { "$log.reviewed" })) {
                [IO.File]::WriteAllText($path, 'x')
                Set-ItemWriteTimeUtc -Path $path -Time $time
            }
            New-Item -ItemType Directory -Path "$log.watch" | Out-Null
            Set-ItemWriteTimeUtc -Path "$log.watch" -Time $time
        }
        [IO.File]::WriteAllText((Join-Path $folder 'notes.txt'), 'not a run')

        Remove-OldRunLogs -Folder $folder -Now $now

        $left = @(Get-ChildItem -LiteralPath $folder -Filter '*.log' | ForEach-Object { [int]($_.BaseName -replace '^.*-(\d{6})-100$', '$1') } | Sort-Object)
        $left | Should -Be (@(1..50) + 55)
        @(Get-ChildItem -LiteralPath $folder -Filter '*.log.watch').Count | Should -Be 51
        Test-Path -LiteralPath (Join-Path $folder 'connected-test-20261101-000056-100.log.stall.txt') | Should -BeFalse
        Test-Path -LiteralPath (Join-Path $folder 'notes.txt') | Should -BeTrue
    }
}
