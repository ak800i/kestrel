# No adb, SDK, accounts or real emulators: the qemu fixture is a copy of the interpreter that serves one loopback port.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares BeforeAll variables with the It blocks.')]
param()

Describe 'Linux watched processes' -Skip:([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) {
    BeforeAll {
        . "$PSScriptRoot/../lib/Kestrel.ps1"
        $library = (Resolve-Path "$PSScriptRoot/../lib/Kestrel.ps1").ProviderPath
        $shell = (Get-Process -Id $PID).Path
        $python = (Get-Command python3 -CommandType Application | Select-Object -First 1).Source
        $fake = Join-Path $TestDrive 'qemu-system-fixture'
        [IO.File]::Copy($python, $fake)
        & chmod u+x $fake
        $server = Join-Path $TestDrive 'server.py'
        [IO.File]::WriteAllText($server, @'
import json, os, socket, sys, threading, time
with socket.socket() as sock:
    sock.bind(("127.0.0.1", 0))
    sock.listen()
    threading.Thread(target=time.sleep, args=(60,), daemon=True).start()
    with open(sys.argv[1] + ".new", "w") as out:
        json.dump({"pid": os.getpid(), "port": sock.getsockname()[1],
                   "session": os.getsid(0), "args": sys.argv[2:], "cwd": os.getcwd()}, out)
    os.rename(sys.argv[1] + ".new", sys.argv[1])
    time.sleep(60)
'@)
        function Start-Fixture([string]$File, [string[]]$Words) {
            $info = [Diagnostics.ProcessStartInfo]::new($File)
            $info.UseShellExecute = $false
            foreach ($word in $Words) { $info.ArgumentList.Add($word) }
            [Diagnostics.Process]::Start($info)
        }
        function Wait-FixtureFile([string]$Path, $Process) {
            $until = [DateTime]::UtcNow.AddSeconds(15)
            do {
                if ([IO.File]::Exists($Path)) {
                    $value = [IO.File]::ReadAllText($Path)
                    if ($value) { return $value }
                }
                Start-Sleep -Milliseconds 50
            } while ([DateTime]::UtcNow -lt $until -and -not ($Process -and $Process.HasExited))
            throw "The fixture did not publish $Path."
        }
        function Test-LiveFixture([int]$Id) {
            $path = "/proc/$Id/stat"
            try { [IO.File]::ReadAllText($path) -notmatch '\) [ZX] ' }
            catch [IO.FileNotFoundException] { $false }
            catch [IO.DirectoryNotFoundException] { $false }
        }
        function Stop-Fixture($Process) {
            if ($Process -and -not $Process.HasExited) { $Process.Kill(); $null = $Process.WaitForExit(3000) }
        }
        function New-FixtureScript([string]$Source) {
            $path = Join-Path $TestDrive "$([guid]::NewGuid()).ps1"
            [IO.File]::WriteAllText($path, $Source)
            $path
        }
        $timing = New-WatchTiming ([TimeSpan]::FromMilliseconds(300))
        $timing.Grace = [TimeSpan]::FromSeconds(3)
        $timing.Confirm = $timing.Poll = $timing.Round = [TimeSpan]::FromMilliseconds(50)
        $probes = [pscustomobject]@{ Devices = { 'fixture only' } }
    }

    BeforeEach {
        Mock Test-DeviceHost { $true }
        $record = Join-Path $TestDrive "$([guid]::NewGuid()).json"
        $logs = Join-Path $TestDrive 'logs'
        $avd = "fixture-$([guid]::NewGuid())"
    }

    It 'matches the real executable and exact AVD argument, and samples the actual console listener and all its threads' {
        $process = Start-Fixture $fake @($server, $record, '-avd', $avd, 'not an -avd impostor')
        try {
            $ready = Wait-FixtureFile $record $process | ConvertFrom-Json
            $found = @(Get-EmulatorProcess $avd)
            $found.ProcessId | Should -Be $process.Id
            Get-EmulatorProcess ($avd.ToUpperInvariant()) | Should -BeNullOrEmpty
            Get-EmulatorProcess 'impostor' | Should -BeNullOrEmpty
            $found[0].WorkingSetSize | Should -BeGreaterThan 0
            $found[0].PrivatePageCount | Should -BeGreaterOrEqual $found[0].WorkingSetSize
            $serial = "emulator-$($ready.port)"
            (Read-WatchEmulator $serial).Suspended | Should -BeFalse
            & /bin/kill -STOP $process.Id
            $reading = Read-WatchEmulator $serial
            $reading.Suspended | Should -BeTrue
            $reading.Text | Should -Match "process $($process.Id)\b"
            $reading.Text | Should -Match '2 threads'
        } finally { Stop-Fixture $process }
    }

    It 'does not diagnose suspension or accept a healthy emulator from an unrelated console-port listener' {
        $process = Start-Fixture $python @($server, $record)
        try {
            $ready = Wait-FixtureFile $record $process | ConvertFrom-Json
            $serial = "emulator-$($ready.port)"
            $reading = Read-WatchEmulator $serial
            $reading.Suspended | Should -BeFalse
            $device = [pscustomobject]@{ Answered = $true }
            $health = [pscustomobject]@{ Serial = $serial; Emulator = $reading; Device = $device }
            (Get-WatchHealthFailure @($health)).Detail | Should -Match "No observable qemu console listener on port $($ready.port)"
            (Format-WatchReadings @($health)) | Should -Not -Match 'qemu not suspended'
        } finally { Stop-Fixture $process }
    }

    It 'does not credit the full anonymous resident set of a process whose fork still owns the same pages' {
        $fixture = Join-Path $TestDrive 'shared-pages.py'
        [IO.File]::WriteAllText($fixture, @'
import os, sys, time
pages = bytearray(32 * 1024 * 1024)
for offset in range(0, len(pages), 4096):
    pages[offset] = 1
child = os.fork()
if child:
    with open(sys.argv[1], "w") as out:
        out.write(str(child))
    os.waitpid(child, 0)
else:
    until = time.monotonic() + 15
    while not os.path.exists(sys.argv[1] + ".done") and time.monotonic() < until:
        time.sleep(0.05)
'@)
        $parent = Start-Fixture $python @($fixture, $record)
        try {
            $child = [int](Wait-FixtureFile $record $parent)
            (Get-LinuxProcessRoom $child).WorkingSetSize | Should -BeLessThan 16MB
        } finally {
            [IO.File]::WriteAllText("$record.done", 'release')
            $null = $parent.WaitForExit(3000)
            Stop-Fixture $parent
        }
    }

    It 'preserves status, native stderr, literal arguments and notices without logging console-only text' {
        $script = New-FixtureScript @'
param($Library, $Word)
. $Library
$notice = Open-WatchNotice -Reason 'fixture' -Minutes 1 -Quiet
try {
    [Console]::Error.WriteLine($Word)
    Write-OwnerConsole 'private fixture value'
    Start-Sleep -Milliseconds 800
} finally { Close-WatchNotice $notice }
exit 17
'@
        $word = 'literal '' % & $ not a command'
        $run = Start-WatchedRun $script @{ Library = $library; Word = $word } $logs $timing
        $null = Wait-FixtureFile $run.Log $run.Process
        # Begin the sub-second proof interval after startup, not during pwsh's cold start.
        $timing.Interval = [TimeSpan]::FromSeconds(3)
        try { $result = Watch-Run $run -Timing $timing -Probes $probes -Echo { } }
        finally { $timing.Interval = [TimeSpan]::FromMilliseconds(300) }
        $result.ExitCode | Should -Be 17
        [IO.File]::ReadAllText($run.Log) | Should -Match ([regex]::Escape($word))
        [IO.File]::ReadAllText($run.Log) | Should -Not -Match 'private fixture value'
        Get-ChildItem $run.Folder -Filter 'notice-*' | Should -BeNullOrEmpty
        Test-Path -LiteralPath $run.Evidence | Should -BeFalse
    }

    It 'keeps the detached program outside a caller killed with its tree and relays its failure status' {
        $callerScript = New-FixtureScript @'
param($Lib,$Fake,$Server,$Record,$Avd)
. $Lib
$ErrorActionPreference = 'Stop'
function Test-DeviceHost { $true }
$process = Start-DetachedProcess $Fake @($Server, $Record, '-avd', $Avd)
[IO.File]::WriteAllText("$Record.started", "$($process.Id)")
Start-Sleep -Seconds 60
'@
        $caller = Start-Fixture $shell @('-NoProfile', '-File', $callerScript, $library, $fake, $server, $record, $avd)
        $emulator = $null
        try {
            $null = Wait-FixtureFile "$record.started" $caller
            $ready = Wait-FixtureFile $record $caller | ConvertFrom-Json
            $emulator = Get-Process -Id $ready.pid
            $caller.Kill($true)
            $caller.WaitForExit(3000) | Should -BeTrue
            Test-LiveFixture $emulator.Id | Should -BeTrue
        } finally { Stop-Fixture $emulator; Stop-Fixture $caller }
        $previous = $env:KESTREL_EMULATOR_EVIDENCE
        try {
            $env:KESTREL_EMULATOR_EVIDENCE = $TestDrive
            $process = Start-DetachedProcess $python @('-c', 'import sys; print("native diagnostic", file=sys.stderr); sys.exit(7)')
            $process.WaitForExit(3000) | Should -BeTrue
            $process.ExitCode | Should -Be 7
            $evidence = @(Get-ChildItem -LiteralPath $TestDrive -Filter 'emulator-*.log')
            $evidence.Count | Should -Be 1
            Get-Content $evidence[0].FullName | Should -Contain 'native diagnostic'
            Get-Content $evidence[0].FullName | Should -Contain 'emulatorExit=7'
        } finally { $env:KESTREL_EMULATOR_EVIDENCE = $previous }
        { Start-DetachedProcess (Join-Path $TestDrive 'missing-program') } | Should -Throw '*detached*'
    }

    It 'stalls on silence, ends the blocked native leaf and records the graceful restore and evidence' {
        $script = New-FixtureScript @'
param($Marker)
try {
    $leaf = [Diagnostics.Process]::Start('/bin/sleep', '60')
    [IO.File]::WriteAllText($Marker, "$($leaf.Id)")
    [Console]::WriteLine('fixture is waiting')
    $leaf.WaitForExit()
} finally { [IO.File]::WriteAllText("$Marker.restored", 'yes') }
'@
        $run = Start-WatchedRun $script @{ Marker = $record } $logs $timing
        $id = [int](Wait-FixtureFile $record $run.Process)
        $result = Watch-Run $run -Timing $timing -Probes $probes -Echo { }
        $result.ExitCode | Should -Be 20
        $result.Stall.Signal | Should -Be 'run-silent'
        [IO.File]::ReadAllText("$record.restored") | Should -Be 'yes'
        [IO.File]::ReadAllText($run.Evidence) | Should -Match "it ended sleep \($id\).*the run ended by itself"
        Test-LiveFixture $id | Should -BeFalse
    }

    It 'never signals or records a process that no longer has the stalled leaf identity' {
        $script = New-FixtureScript @'
param($Record)
$leaf = [Diagnostics.Process]::Start('/bin/sleep', '40')
[IO.File]::WriteAllText($Record, "$($leaf.Id)")
try { Start-Sleep -Seconds 40 } finally { $leaf.Kill(); $leaf.WaitForExit() }
'@
        $run = Start-WatchedRun $script @{ Record = $record } $logs $timing
        $id = [int](Wait-FixtureFile $record $run.Process)
        try {
            $leaf = Get-WatchRunTree $run | Where-Object ProcessId -eq $id
            $leaf.StartTicks--
            Stop-WatchProcess $leaf | Should -BeNullOrEmpty
            Test-LiveFixture $id | Should -BeTrue
        } finally {
            Request-WatchedStop $run 'fixture complete'
            $null = $run.Process.WaitForExit(5000)
        }
    }

    It 'does not report completed restores when the worker dies while restoring' {
        $script = New-FixtureScript @'
param($Record)
[IO.File]::WriteAllText($Record, 'ready')
try { Start-Sleep -Seconds 45 }
finally { [Environment]::Exit(0) }
'@
        $run = Start-WatchedRun $script @{ Record = $record } $logs $timing
        $null = Wait-FixtureFile $record $run.Process
        $result = Watch-Run $run -Timing $timing -Probes $probes -Echo { }
        $result.ExitCode | Should -Be 20
        $run.Process.ExitCode | Should -Not -Be 0
        $evidence = [IO.File]::ReadAllText($run.Evidence)
        $evidence | Should -Match 'worker ended without completing its runspace'
        $evidence | Should -Not -Match 'so its finally blocks ran'
    }

    It 'force-cleans adopted descendants but leaves the explicitly detached session and its output independent' {
        $script = New-FixtureScript @'
param($Library, $Fake, $Server, $Marker, $Avd)
. $Library
function Test-DeviceHost { $true }
$null = Start-DetachedProcess $Fake @($Server, "$Marker.emulator", '-avd', $Avd, 'two words')
# A daemon that leaves the worker's session and its parent. It still belongs to the watched run.
& python3 -c 'import subprocess,sys; open(sys.argv[1], "w").write(str(subprocess.Popen(["/bin/sleep","60"],start_new_session=True).pid))' $Marker
[Threading.Thread]::Sleep(60000)
'@
        $run = Start-WatchedRun $script @{ Library = $library; Fake = $fake; Server = $server; Marker = $record; Avd = $avd } $logs $timing
        $emulator = $null
        try {
            $ready = Wait-FixtureFile "$record.emulator" $run.Process | ConvertFrom-Json
            $emulator = Get-Process -Id $ready.pid
            $orphan = [int](Wait-FixtureFile $record $run.Process)
            $ready.args | Should -Be @('-avd', $avd, 'two words')
            # Even losing the watchdog's process-table probe must not disable actual containment.
            Mock Get-WatchRunTree { throw 'fixture: process listing unavailable' }
            $result = Watch-Run $run -Timing $timing -Probes $probes -Echo { }
            $result.ExitCode | Should -Be 20
            [IO.File]::ReadAllText($run.Evidence) | Should -Match 'did not end within the grace period'
            Test-LiveFixture $orphan | Should -BeFalse
            @(Get-EmulatorProcess $avd).ProcessId | Should -Be $emulator.Id
            [IO.File]::ReadAllText($run.Evidence) | Should -Not -Match "it ended .*qemu-system"
        } finally { Stop-Fixture $emulator }
    }

    It 'releases leftover build daemons only after the worker finishes the runspace (orderly: <Orderly>)' -ForEach @(
        @{ Orderly = $true }
        @{ Orderly = $false }
    ) {
        $script = New-FixtureScript @'
param($Record, $Orderly)
$daemon = [Diagnostics.Process]::Start('/bin/sleep', '45')
[IO.File]::WriteAllText($Record, "$($daemon.Id)")
if ($Orderly) { exit 9 }
[Environment]::Exit(9)
'@
        $run = Start-WatchedRun $script @{ Record = $record; Orderly = $Orderly } $logs $timing
        $id = [int](Wait-FixtureFile $record $null)
        $daemon = Get-Process -Id $id -ErrorAction SilentlyContinue
        try {
            $run.Process.WaitForExit(10000) | Should -BeTrue
            $run.Process.ExitCode | Should -Be 9
            (Test-LiveFixture $id) | Should -Be $Orderly
        } finally { Stop-Fixture $daemon }
    }

    It 'reaps a finished orphan during a long run, not only after releasing the worker' {
        $script = New-FixtureScript @'
param($Record)
& python3 -c 'import subprocess,sys; open(sys.argv[1],"w").write(str(subprocess.Popen(["/bin/sleep","0.25"]).pid))' $Record
Start-Sleep -Seconds 20
'@
        $run = Start-WatchedRun $script @{ Record = $record } $logs $timing
        $id = [int](Wait-FixtureFile $record $run.Process)
        try {
            $until = [DateTime]::UtcNow.AddSeconds(3)
            while ([IO.Directory]::Exists("/proc/$id") -and [DateTime]::UtcNow -lt $until) { Start-Sleep -Milliseconds 50 }
            [IO.Directory]::Exists("/proc/$id") | Should -BeFalse
            $run.Process.HasExited | Should -BeFalse
        } finally {
            Request-WatchedStop $run 'fixture complete'
            $null = $run.Process.WaitForExit(5000)
        }
    }

    It 'detects actual watchdog death and bounds cleanup even if <Case>' -ForEach @(
        @{ Case = 'the worker waits in PowerShell'; Stuck = $false; KillWorker = $false }
        @{ Case = 'the finally block hangs'; Stuck = $true; KillWorker = $false }
        @{ Case = 'the worker is killed too'; Stuck = $false; KillWorker = $true }
    ) {
        $script = New-FixtureScript @'
param($Marker, $Stuck)
$leaf = [Diagnostics.Process]::Start('/bin/sleep', '45')
[IO.File]::WriteAllText($Marker, "$PID $($leaf.Id)")
try { Start-Sleep -Seconds 45 }
finally {
    [IO.File]::WriteAllText("$Marker.finally", 'entered')
    if ($Stuck) { [Threading.Thread]::Sleep(45000) }
    $leaf.Kill()
    $leaf.WaitForExit()
}
'@
        $controller = New-FixtureScript @'
param($Lib,$Script,$Marker,$Logs,$Stuck)
. $Lib
$ErrorActionPreference = 'Stop'
function Test-DeviceHost { $true }
$timing = New-WatchTiming ([TimeSpan]::FromMinutes(1))
$timing.Grace = [TimeSpan]::FromSeconds(2)
$run = Start-WatchedRun $Script @{ Marker = $Marker; Stuck = ($Stuck -eq 'True') } $Logs $timing
$null = Watch-Run $run -Timing $timing -Echo { }
'@
        $parent = Start-Fixture $shell @('-NoProfile', '-File', $controller, $library, $script, $record, $logs, "$($Stuck -or $KillWorker)")
        try {
            $worker, $leaf = (Wait-FixtureFile $record $parent) -split ' '
            $parent.Kill()
            if ($KillWorker) { Stop-Fixture (Get-Process -Id $worker) }
            $until = [DateTime]::UtcNow.AddSeconds(10)
            while (((Test-LiveFixture $worker) -or (Test-LiveFixture $leaf)) -and [DateTime]::UtcNow -lt $until) { Start-Sleep -Milliseconds 100 }
            Test-LiveFixture $worker | Should -BeFalse
            Test-LiveFixture $leaf | Should -BeFalse
            if (-not $KillWorker) { [IO.File]::ReadAllText("$record.finally") | Should -Be 'entered' }
        } finally { Stop-Fixture $parent }
    }
}
