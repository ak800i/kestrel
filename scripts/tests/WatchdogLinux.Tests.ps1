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
            while (-not [IO.File]::Exists($Path) -and [DateTime]::UtcNow -lt $until -and -not ($Process -and $Process.HasExited)) {
                Start-Sleep -Milliseconds 50
            }
            if (-not [IO.File]::Exists($Path)) { throw "The fixture did not publish $Path." }
            [IO.File]::ReadAllText($Path)
        }
        function Test-LiveFixture([int]$Id) {
            $path = "/proc/$Id/stat"
            [IO.File]::Exists($path) -and ([IO.File]::ReadAllText($path) -notmatch '\) [ZX] ')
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
}
