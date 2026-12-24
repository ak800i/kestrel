# Tests of scripts\lib\EmulatorCapacity.ps1, the check of this computer's room for a second emulator. The readings of
# Windows' counters and the running emulators are fakes, so no test needs an emulator.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Repository.ps1"
    $roomy = [pscustomobject]@{ AvailableMB = 16000; CommitLimitMB = 73000; CommitHeadroomMB = 40000; CpuBusyPercent = 20.0 }
}

Describe 'Get-EmulatorCapacityProblems' {
    It 'finds no problem when this computer has room for the emulator''s RAM and the margins, and its CPUs are not too busy' {
        Get-EmulatorCapacityProblems -Reading $roomy -RamMB 4096 | Should -BeNullOrEmpty
    }

    It 'names each limit that a reading misses, with the numbers' {
        $tight = [pscustomobject]@{ AvailableMB = 4000; CommitLimitMB = 73000; CommitHeadroomMB = 9000; CpuBusyPercent = 75.5 }

        @(Get-EmulatorCapacityProblems -Reading $tight -RamMB 4096) | Should -Be @(
            "the commit headroom is 9000 MB, and it needs $(4096 + $EmulatorCommitMarginMB) MB (4096 MB for the emulator and $EmulatorCommitMarginMB MB beside it)"
            "75.5 % of the CPUs were busy, and at most $EmulatorCpuBusyLimit % may be"
        )
    }

    # The owner's decision of 2026-12-24: Windows pages the memory, so little available memory alone does not refuse a start.
    It 'finds no problem with little available memory when the commit headroom and the CPUs have room' {
        $paging = [pscustomobject]@{ AvailableMB = 1000; CommitLimitMB = 73000; CommitHeadroomMB = 40000; CpuBusyPercent = 20.0 }
        Get-EmulatorCapacityProblems -Reading $paging -RamMB 4096 | Should -BeNullOrEmpty
    }

    It 'counts a reading at a limit as within it' {
        $edge = [pscustomobject]@{ AvailableMB = 0; CommitLimitMB = 73000; CommitHeadroomMB = 4096 + $EmulatorCommitMarginMB; CpuBusyPercent = $EmulatorCpuBusyLimit }
        Get-EmulatorCapacityProblems -Reading $edge -RamMB 4096 | Should -BeNullOrEmpty
    }
}

Describe 'Linux host capacity' -Tag NativeCapacity {
    BeforeEach {
        Mock Test-KestrelWindows { $false }
        $LinuxCapacityProcRoot = $TestDrive
        $stat = Join-Path $TestDrive 'stat'
        $meminfo = Join-Path $TestDrive 'meminfo'
        Set-Content -LiteralPath $meminfo -Value 'MemFree: 1024 kB', 'MemAvailable: 8192 kB', 'CommitLimit: 30720 kB', 'Committed_AS: 11264 kB'
    }

    It 'reads available memory and commit, and measures aggregate busy CPU between two samples' {
        Set-Content -LiteralPath $stat -Value 'cpu  100 12 30 200 55 6 7 3 81 4', 'cpu0  50 6 15 100 25 3 3 1 40 2'
        Mock Start-Sleep {
            Set-Content -LiteralPath $stat -Value 'cpu  110 17 70 220 65 11 12 8 90 8'
        }

        $room = Read-HostCapacity -Seconds 7

        "$($room.AvailableMB) $($room.CommitLimitMB) $($room.CommitHeadroomMB) $($room.CpuBusyPercent)" | Should -Be '8 30 19 70'
        Should -Invoke Start-Sleep -Times 1 -Exactly -ParameterFilter { $Seconds -eq 7 }
    }

    It 'does not invent commit headroom when Linux is overcommitted or the counter is unavailable' {
        Set-Content -LiteralPath $meminfo -Value 'MemAvailable: 8192 kB', 'CommitLimit: 10240 kB', 'Committed_AS: 15360 kB'
        (Read-HostMemory).CommitHeadroomMB | Should -Be -5

        Set-Content -LiteralPath $meminfo -Value 'MemAvailable: 8192 kB', 'CommitLimit: 10240 kB'
        { Read-HostMemory } | Should -Throw '*Committed_AS*'
    }

    It 'refuses a CPU reading with no elapsed ticks instead of reporting idle CPUs' {
        Set-Content -LiteralPath $stat -Value 'cpu  100 12 30 200 55 6 7 3 81 4'
        { Read-HostCapacity -Seconds 0 } | Should -Throw '*no CPU time*'
    }

    It 'counts each qemu process, including two unidentifiable instances, without exposing other arguments' {
        function Get-LinuxEmulatorProcess {
            foreach ($name in 'kestrel-api37b', $null, "not an AVD`nnot a log line") {
                [pscustomobject]@{ AvdName = $name; CommandLine = 'private fixture arguments' }
            }
        }

        @(Get-RunningEmulatorAvds) | Should -Be @('kestrel-api37b', 'an emulator', 'an emulator')
    }
}

if ($IsLinux) {
    Describe 'Live Linux capacity readings (no emulator)' -Tag NativeCapacity {
        It 'reads the kernel counters on this host without the Android SDK' {
            Mock Get-KestrelToolchain { throw 'read the Android SDK' }
            $room = Read-HostCapacity -Seconds 1
            $room.AvailableMB | Should -BeGreaterThan 0
            $room.CommitLimitMB | Should -BeGreaterThan 0
            $room.CpuBusyPercent | Should -BeGreaterOrEqual 0
            $room.CpuBusyPercent | Should -BeLessOrEqual 100
        }

        It 'accounts for an idle Java process using its real argv, not option-looking words inside one argument' {
            $java = Join-Path $TestDrive 'java'
            Copy-Item -LiteralPath (Get-Command python3 -CommandType Application | Select-Object -First 1).Source -Destination $java
            $start = [Diagnostics.ProcessStartInfo]::new($java)
            $start.UseShellExecute = $false
            $start.RedirectStandardInput = $true
            $start.RedirectStandardOutput = $true
            foreach ($word in '-c', 'import sys; print("ready", flush=True); sys.stdin.read()', '-Xmx2g', '-Dnote=contains -Xmx4g here', 'org.gradle.launcher.daemon.bootstrap.GradleDaemon') {
                $start.ArgumentList.Add($word)
            }
            $fixture = [Diagnostics.Process]::Start($start)
            try {
                $ready = $fixture.StandardOutput.ReadLineAsync()
                $ready.Wait(5000) | Should -BeTrue
                $ready.Result | Should -BeExactly 'ready'
                Mock Get-GradleDaemonStatus { " $($fixture.Id) IDLE 9.9.1" }
                Mock Get-RepositoryGradleProperty { '-Xmx2g' }
                $room = Read-ReusableGradleRoom
                $room.Daemons | Should -Be 1
                $room.MemoryMB | Should -BeGreaterThan 0
                $room.CommitMB | Should -BeGreaterThan 0
                Mock Get-RepositoryGradleProperty { '-Xmx4g' }
                (Read-ReusableGradleRoom).Daemons | Should -Be 0
            } finally {
                $fixture.StandardInput.Close()
                if (-not $fixture.WaitForExit(5000)) { $fixture.Kill(); $fixture.WaitForExit() }
                $fixture.Dispose()
            }
        }
    }
}

Describe 'Assert-EmulatorCapacity' {
    BeforeEach {
        Mock Get-AvdRamMB { 4096 }
        Mock Read-HostCapacity { $roomy }
        Mock Write-Host {}
    }

    It 'reads nothing when no other emulator runs, also when the same AVD''s process is still closing' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37b') }

        Assert-EmulatorCapacity -AvdName kestrel-api37b

        Should -Invoke Read-HostCapacity -Times 0 -Exactly
    }

    It 'starts the emulator beside another one when this computer has room, and prints the numbers' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37') }

        Assert-EmulatorCapacity -AvdName kestrel-api37b

        Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter { "$Object" -like 'There is room for kestrel-api37b beside kestrel-api37: 16000 MB of memory available, 40000 MB of commit headroom*' }
    }

    It 'refuses with the numbers and the reasons when this computer has no room' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37', 'zoran') }
        Mock Read-HostCapacity { [pscustomobject]@{ AvailableMB = 6000; CommitLimitMB = 73000; CommitHeadroomMB = 9000; CpuBusyPercent = 10.0 } }

        { Assert-EmulatorCapacity -AvdName kestrel-api37b } | Should -Throw ('Refusing to start kestrel-api37b beside kestrel-api37, zoran: the commit headroom is 9000 MB*' +
            'Measured: 6000 MB of memory available, 9000 MB of commit headroom (limit 73000 MB), 10 % of the CPUs busy over 10 s. Run the emulators one after the other*')
    }

    It 'starts the emulator beside another one with little available memory when the commit headroom and the CPUs have room, and prints the numbers' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37') }
        Mock Read-HostCapacity { [pscustomobject]@{ AvailableMB = 1000; CommitLimitMB = 73000; CommitHeadroomMB = 40000; CpuBusyPercent = 20.0 } }

        Assert-EmulatorCapacity -AvdName kestrel-api37b

        Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter { "$Object" -like 'There is room for kestrel-api37b beside kestrel-api37: 1000 MB of memory available, 40000 MB of commit headroom*' }
    }

    It 'refuses when it cannot read this computer''s room, which is the safe default' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37') }
        Mock Read-HostCapacity { throw 'Invalid class' }

        { Assert-EmulatorCapacity -AvdName kestrel-api37b } | Should -Throw "Refusing to start kestrel-api37b beside kestrel-api37: this computer's room for a second emulator could not be read (Invalid class)."
    }
}

Describe 'Start-EmulatorProcess' {
    BeforeEach {
        $savedAndroidHome = $env:ANDROID_HOME
        $env:ANDROID_HOME = $TestDrive
        $folder = New-Item -ItemType Directory -Force -Path (Join-Path $TestDrive 'emulator')
        Set-Content -LiteralPath (Join-Path $folder.FullName 'source.properties') -Value "Pkg.Revision=$($TestAvdRegistry.emulator.revision)"
        Mock Start-DetachedProcess { 'started' }
    }

    AfterEach { $env:ANDROID_HOME = $savedAndroidHome }

    It 'refuses a different emulator in the SDK even when starting an already created AVD under its lock' {
        Set-Content -LiteralPath (Join-Path $TestDrive 'emulator/source.properties') -Value 'Pkg.Revision=100.1.1'
        $held = [pscustomobject]@{ AvdName = 'kestrel-api37b'; Held = $true }
        { Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37b' -StartLock $held } | Should -Throw '*100.1.1*required*'
        Should -Invoke Start-DetachedProcess -Times 0 -Exactly
    }

    It 'starts an emulator only under the held lock of the emulator starts for the AVD of its -avd' {
        $held = [pscustomobject]@{ AvdName = 'kestrel-api37b'; Held = $true }

        Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37b', '-no-window' -StartLock $held | Should -Be 'started'

        $message = "Start-EmulatorProcess starts kestrel-api37b only under the lock of the emulator starts for kestrel-api37b (Use-EmulatorStartLock), which checks this computer's room first."
        { Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37b' } | Should -Throw $message
        { Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37b' -StartLock ([pscustomobject]@{ AvdName = 'kestrel-api37'; Held = $true }) } | Should -Throw $message
        { Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37b' -StartLock ([pscustomobject]@{ AvdName = 'kestrel-api37b'; Held = $false }) } | Should -Throw $message
        Should -Invoke Start-DetachedProcess -Times 1 -Exactly
    }

    It 'refuses to start without an AVD, whose room it could not check' {
        { Start-EmulatorProcess -ArgumentList '-no-window' -StartLock ([pscustomobject]@{ AvdName = 'kestrel-api37b'; Held = $true }) } |
            Should -Throw 'Start-EmulatorProcess needs -avd <name> among its arguments.'
        Should -Invoke Start-DetachedProcess -Times 0 -Exactly
    }
}

Describe 'Use-EmulatorStartLock' {
    BeforeAll {
        # A lock of the tests' own, so that no emulator start of this computer waits for them, nor they for one.
        $EmulatorStartLockName = "Local\KestrelEmulatorStartTest-$([guid]::NewGuid().ToString('N'))"
        $EmulatorStartLockSliceSeconds = 1
        # Runs a PowerShell that takes the tests' lock, writes a file, holds the lock $Seconds and then writes the file
        # $Released and gives the lock back, or ends without giving it back with -Abandon; returns its process once it
        # holds the lock.
        function Start-LockHolder([int]$Seconds, [switch]$Abandon) {
            $ready = Join-Path $TestDrive "held-$([guid]::NewGuid().ToString('N'))"
            $release = if ($Abandon) { '' } else { "[IO.File]::WriteAllText('$Released', 'released'); `$m.ReleaseMutex();" }
            $script = "`$m = [System.Threading.Mutex]::new(`$false, '$EmulatorStartLockName'); `$null = `$m.WaitOne(); " +
                "[IO.File]::WriteAllText('$ready', 'held'); Start-Sleep -Seconds $Seconds; $release"
            $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($script))
            $holder = Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList '-NoProfile', '-EncodedCommand', $encoded -NoNewWindow -PassThru
            $deadline = (Get-Date).AddSeconds(30)
            while (-not (Test-Path -LiteralPath $ready) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 100 }
            if (-not (Test-Path -LiteralPath $ready)) { throw 'The lock holder did not take the lock within 30 s.' }
            $holder
        }
        # Whether another process can take the tests' lock at once, so that no one holds it.
        function Test-LockFree {
            $script = "`$m = [System.Threading.Mutex]::new(`$false, '$EmulatorStartLockName'); if (`$m.WaitOne(0)) { `$m.ReleaseMutex(); 'free' } else { 'held' }"
            (& (Get-Process -Id $PID).Path -NoProfile -Command $script) -eq 'free'
        }
    }

    BeforeEach {
        $EmulatorStartLockWaitMinutes = 15
        $steps = [System.Collections.Generic.List[string]]::new()
        Mock Assert-EmulatorCapacity { $steps.Add("room $AvdName replacing=$([bool]$Replacing)") }
        Mock Write-RunProgress {}
    }

    It 'reads the room under the lock, runs the action with the held lock, returns its result, and gives the lock back' {
        $result = Use-EmulatorStartLock -AvdName kestrel-api37b -Replacing -Action {
            param($StartLock)
            $steps.Add("action $($StartLock.AvdName) held=$($StartLock.Held) free=$(Test-LockFree)")
            $script:given = $StartLock
            'emulator-5560'
        }

        $result | Should -BeExactly 'emulator-5560'
        @($steps) | Should -Be @('room kestrel-api37b replacing=True', 'action kestrel-api37b held=True free=False')
        $script:given.Held | Should -BeFalse
        Test-LockFree | Should -BeTrue
    }

    It 'runs no action when this computer has no room, and gives the lock back' {
        Mock Assert-EmulatorCapacity { throw 'Refusing to start kestrel-api37b beside kestrel-api37: no room.' }

        { Use-EmulatorStartLock -AvdName kestrel-api37b -Action { $steps.Add('action') } } | Should -Throw 'Refusing to start kestrel-api37b beside kestrel-api37: no room.'

        @($steps) | Should -BeNullOrEmpty
        Test-LockFree | Should -BeTrue
    }

    It 'waits for another start''s lock, then reads the room and starts' {
        $Released = Join-Path $TestDrive "released-$([guid]::NewGuid().ToString('N'))"
        $holder = Start-LockHolder -Seconds 3
        try {
            Use-EmulatorStartLock -AvdName kestrel-api37b -Action { $steps.Add("action after the release=$(Test-Path -LiteralPath $Released)") }
        } finally {
            $holder.WaitForExit(30000) | Out-Null
        }

        @($steps) | Should -Be @('room kestrel-api37b replacing=False', 'action after the release=True')
        Should -Invoke Write-RunProgress -ParameterFilter { $Text -ceq 'kestrel-api37b waits until another emulator start on this computer has ended' }
    }

    It 'refuses, without reading the room, when another start holds the lock beyond the limit' {
        $EmulatorStartLockWaitMinutes = 0.05
        $holder = Start-LockHolder -Seconds 20
        try {
            { Use-EmulatorStartLock -AvdName kestrel-api37b -Action { $steps.Add('action') } } |
                Should -Throw "Refusing to start kestrel-api37b: another emulator start on this computer held the lock $EmulatorStartLockName for 0.05 minutes*"
        } finally {
            Stop-Process -Id $holder.Id -Force -ErrorAction SilentlyContinue
            $holder.WaitForExit(30000) | Out-Null
        }

        @($steps) | Should -BeNullOrEmpty
    }

    It 'takes the lock when its holder ends without giving it back while the start waits for it' {
        # Windows abandons a lock whose holder ends only while another process has it open, as a waiting start has.
        $holder = Start-LockHolder -Seconds 2 -Abandon
        try {
            Use-EmulatorStartLock -AvdName kestrel-api37b -Action { $steps.Add('action') }
        } finally {
            $holder.WaitForExit(30000) | Out-Null
        }

        @($steps) | Should -Be @('room kestrel-api37b replacing=False', 'action')
        Test-LockFree | Should -BeTrue
    }
}

Describe 'Add-ReplacedEmulatorRoom' {
    It 'counts the memory and the commit of the restarted AVD''s emulator, which its close gives back' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37', 'kestrel-api37b') }
        Mock Get-AvdRamMB { 4096 }
        Mock Read-HostCapacity { [pscustomobject]@{ AvailableMB = 6000; CommitLimitMB = 73000; CommitHeadroomMB = 13000; CpuBusyPercent = 20.0 } }
        Mock Get-EmulatorProcess { [pscustomobject]@{ WorkingSetSize = 5100MB; PrivatePageCount = 1600MB } } -ParameterFilter { $AvdName -ceq 'kestrel-api37b' }
        Mock Write-Host {}

        { Assert-EmulatorCapacity -AvdName kestrel-api37b } | Should -Throw 'Refusing to start kestrel-api37b beside kestrel-api37: the commit headroom is 13000 MB*'
        Assert-EmulatorCapacity -AvdName kestrel-api37b -Replacing

        Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter {
            "$Object" -ceq ('There is room for kestrel-api37b beside kestrel-api37: 11100 MB of memory available, 14600 MB of commit headroom (limit 73000 MB), ' +
                '20 % of the CPUs busy over 10 s, with 5100 MB of memory and 1600 MB of commit that the close of the running kestrel-api37b gives back.')
        }
    }
}
Describe 'Get-AvdRamMB' {
    It 'reads hw.ramSize from the AVD''s config.ini, and throws without one' {
        $avdHome = Join-Path $TestDrive 'avd'
        New-Item -ItemType Directory -Path (Join-Path $avdHome 'a.avd'), (Join-Path $avdHome 'b.avd') | Out-Null
        Set-Content -LiteralPath (Join-Path $avdHome 'a.avd\config.ini') -Value 'hw.cpu.ncore=6', 'hw.ramSize=4096'
        Set-Content -LiteralPath (Join-Path $avdHome 'b.avd\config.ini') -Value 'hw.cpu.ncore=6'
        Mock Get-AvdHome { $avdHome }

        Get-AvdRamMB -AvdName a | Should -Be 4096
        { Get-AvdRamMB -AvdName b } | Should -Throw '*has no hw.ramSize.'
        { Get-AvdRamMB -AvdName c } | Should -Throw 'The AVD c has no config.ini at *'
    }
}

Describe 'Get-GradleMemoryProblems' {
    It 'names the commit headroom that a reading misses beside two emulators, and counts a reading at the limit as within it' {
        $tight = [pscustomobject]@{ AvailableMB = 8000; CommitLimitMB = 73000; CommitHeadroomMB = 9000 }
        $edge = [pscustomobject]@{ AvailableMB = 8000; CommitLimitMB = 73000; CommitHeadroomMB = $GradleCommitNeedMB }

        @(Get-GradleMemoryProblems -Reading $tight) | Should -Be @(
            "the commit headroom is 9000 MB, and a Gradle run beside two emulators needs $GradleCommitNeedMB MB"
        )
        Get-GradleMemoryProblems -Reading $edge | Should -BeNullOrEmpty
    }

    # The owner's decision of 2026-12-24, with the lowest reading of the gate of plan 8H: Windows pages the memory.
    It 'finds no problem with little available memory when the commit headroom has room' {
        $paging = [pscustomobject]@{ AvailableMB = 1659; CommitLimitMB = 73000; CommitHeadroomMB = 19347 }
        Get-GradleMemoryProblems -Reading $paging | Should -BeNullOrEmpty
    }
}

Describe 'Wait-GradleMemory' {
    BeforeAll {
        $tight = [pscustomobject]@{ AvailableMB = 1659; CommitLimitMB = 73000; CommitHeadroomMB = 9000 }
        $beside = 'beside kestrel-api37 and kestrel-api37b'
    }

    BeforeEach {
        # The wait's clock, which only its own sleeps and the daemons' readings move on.
        $script:start = [DateTime]::new(2026, 12, 8, 12, 0, 0, [DateTimeKind]::Utc)
        $script:now = $script:start
        $script:deadline = $script:start.AddMinutes($GradleMemoryWaitMinutes)
        Mock Get-GradleWaitClock { $script:now }
        Mock Get-RunningEmulatorAvds { @('kestrel-api37', 'kestrel-api37b') }
        Mock Read-ReusableGradleRoom { [pscustomobject]@{ MemoryMB = 0; CommitMB = 0; Daemons = 0 } }
        Mock Start-Sleep { $script:now = $script:now.AddSeconds($Seconds) }
        Mock Write-RunProgress {}
        Mock Write-Host {}
    }

    It 'reads nothing and does not wait while fewer than two emulators run' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37') }
        Mock Read-HostMemory { $tight }

        Wait-GradleMemory -Deadline $deadline -Beside $beside

        Should -Invoke Read-HostMemory -Times 0 -Exactly
        Should -Invoke Start-Sleep -Times 0 -Exactly
    }

    It 'starts at once beside two emulators when this computer has room' {
        Mock Read-HostMemory { $roomy }

        Wait-GradleMemory -Deadline $deadline -Beside $beside

        Should -Invoke Start-Sleep -Times 0 -Exactly
        Should -Invoke Write-RunProgress -Times 0 -Exactly
    }

    It 'waits with a progress line while the room is missing, and starts once it is there' {
        $script:reads = 0
        Mock Read-HostMemory { $script:reads++; if ($script:reads -le 2) { $tight } else { $roomy } }

        Wait-GradleMemory -Deadline $deadline -Beside $beside

        Should -Invoke Start-Sleep -Times 2 -Exactly -ParameterFilter { $Seconds -eq $GradleMemorySliceSeconds }
        Should -Invoke Write-RunProgress -Times 2 -Exactly -ParameterFilter {
            $Text -ceq "Gradle waits beside kestrel-api37 and kestrel-api37b until this computer has room: the commit headroom is 9000 MB, and a Gradle run beside two emulators needs $GradleCommitNeedMB MB."
        }
        Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter { "$Object" -like 'Gradle starts beside kestrel-api37 and kestrel-api37b: 16000 MB of memory available*' }
    }

    It 'stops waiting when one of the emulators has closed' {
        $script:lists = 0
        Mock Get-RunningEmulatorAvds { $script:lists++; if ($script:lists -le 1) { @('kestrel-api37', 'kestrel-api37b') } else { @('kestrel-api37') } }
        Mock Read-HostMemory { $tight }

        Wait-GradleMemory -Deadline $deadline -Beside $beside

        Should -Invoke Start-Sleep -Times 1 -Exactly
    }

    It 'refuses with the numbers when the room is still missing at the deadline' {
        Mock Read-HostMemory { $tight }

        { Wait-GradleMemory -Deadline $deadline -Beside $beside } | Should -Throw ("Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: after $GradleMemoryWaitMinutes minutes, " +
            "the commit headroom is 9000 MB, and a Gradle run beside two emulators needs $GradleCommitNeedMB MB. " +
            'Measured: 1659 MB of memory available, 9000 MB of commit headroom (limit 73000 MB), with 0 MB of memory and 0 MB of commit of 0 resident daemons that the run reuses. ' +
            'Close one emulator with scripts\stop-emulator.ps1*')
        Should -Invoke Start-Sleep -Times ($GradleMemoryWaitMinutes * 60 / $GradleMemorySliceSeconds) -Exactly
        $script:now | Should -Be $deadline
    }

    # Gate 8H-3's review, Important 4: each reading of the daemons may take its whole timeout, which a count of the loops
    # would not see; the deadline is the clock's, and each reading gets at most what is left.
    It 'keeps to the deadline by the clock when each reading of the daemons takes its whole timeout, and fits that timeout into what is left' {
        Mock Read-HostMemory { $tight }
        $script:timeouts = [System.Collections.Generic.List[int]]::new()
        Mock Read-ReusableGradleRoom {
            $script:timeouts.Add($TimeoutSeconds)
            $script:now = $script:now.AddSeconds($TimeoutSeconds)
            [pscustomobject]@{ MemoryMB = 0; CommitMB = 0; Daemons = 0 }
        }

        { Wait-GradleMemory -Deadline $deadline -Beside $beside } | Should -Throw 'Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: after *'

        $script:now | Should -BeLessOrEqual $deadline.AddSeconds(1)
        $timeouts[0] | Should -Be $GradleStatusSeconds
        $timeouts.Count | Should -BeLessThan ($GradleMemoryWaitMinutes * 60 / $GradleMemorySliceSeconds)
        $timeouts[-1] | Should -BeLessOrEqual ([math]::Max(1, $GradleStatusSeconds))
        @($timeouts | Where-Object { $_ -lt $GradleStatusSeconds }).Count | Should -BeGreaterThan 0
    }

    It 'sleeps no longer than what is left before the deadline, and refuses at it' {
        Mock Read-HostMemory { $tight }
        $near = $script:start.AddSeconds(10)

        { Wait-GradleMemory -Deadline $near -Beside $beside } | Should -Throw 'Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: after *'

        Should -Invoke Start-Sleep -Times 1 -Exactly -ParameterFilter { $Seconds -eq 10 }
        Should -Invoke Read-ReusableGradleRoom -ParameterFilter { $TimeoutSeconds -eq 10 }
        $script:now | Should -Be $near
    }

    It 'refuses when it cannot read this computer''s memory, which is the safe default' {
        Mock Read-HostMemory { throw 'Invalid class' }

        { Wait-GradleMemory -Deadline $deadline -Beside $beside } | Should -Throw "Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: this computer's memory could not be read (Invalid class)."
    }

    # Gate 8H-3's review: right after a run beside two emulators, its idle daemons stay resident for 15 minutes and hold the
    # memory that the next run would wait for, though the next run reuses them.
    It 'starts at once when the resident daemons that the run reuses hold the memory and the commit that it misses' {
        Mock Read-HostMemory { $tight }
        Mock Read-ReusableGradleRoom { [pscustomobject]@{ MemoryMB = 3600; CommitMB = 3200; Daemons = 2 } }

        Wait-GradleMemory -Deadline $deadline -Beside $beside

        Should -Invoke Start-Sleep -Times 0 -Exactly
    }

    It 'counts no daemons when it cannot read them, and waits as without them' {
        Mock Read-HostMemory { $tight }
        Mock Read-ReusableGradleRoom { throw 'gradlew --status did not answer within 60 s.' }

        { Wait-GradleMemory -Deadline $deadline -Beside $beside } | Should -Throw ('Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: after *' +
            'with no resident daemons counted, because they could not be read (gradlew --status did not answer within 60 s.).*')
    }
}
Describe 'Read-ReusableGradleRoom' {
    BeforeAll {
        # The answer of gradlew --status in Gradle 9, with a daemon that stopped, which is no longer resident.
        $script:status = @(
            '   PID STATUS   INFO'
            '  4100 IDLE     9.9.1'
            '  4200 BUSY     9.9.1'
            ''
            'Only Daemons for the current Gradle version are displayed. See https://docs.gradle.org/9.9.1/userguide/gradle_daemon.html#sec:status'
            ''
            '   PID STATUS   INFO'
            '  3900 STOPPED  (stop command received)'
        )
        $gradleMain = 'org.gradle.launcher.daemon.bootstrap.GradleDaemon 9.9.1'
        $kotlinMain = 'org.jetbrains.kotlin.daemon.KotlinCompileDaemon --daemon-runFilesPath x'
        # A Java process of this computer, with its memory and commit in MB.
        function New-Java([int]$Id, [int]$Parent, [string]$CommandLine, [int]$MemoryMB, [int]$CommitMB) {
            ConvertFrom-WindowsJavaProcess ([pscustomobject]@{
                ProcessId = $Id; ParentProcessId = $Parent; CommandLine = $CommandLine
                WorkingSetSize = [double]$MemoryMB * 1MB; PrivatePageCount = [double]$CommitMB * 1MB
            })
        }
    }

    BeforeEach {
        Mock Get-RepositoryGradleProperty { if ($Name -ceq 'org.gradle.jvmargs') { '-Xmx2g -Dfile.encoding=UTF-8' } }
        $script:java = @(
            New-Java 4100 1 "java -Xmx2g -Dfile.encoding=UTF-8 -cp g.jar $gradleMain" 1500 1400
            New-Java 4200 1 "java -Xmx2g -Dfile.encoding=UTF-8 -cp g.jar $gradleMain" 1600 1500
            New-Java 5100 4100 "java -Xmx2g -XX:+UseParallelGC -cp k.jar $kotlinMain" 900 800
        )
        Mock Get-JavaProcesses { $script:java }
    }

    It 'reads the idle and the busy daemons of the repository''s Gradle, and none that stopped' {
        $daemons = @(ConvertFrom-GradleStatus -Lines $status)

        $daemons.Id | Should -Be @(4100, 4200)
        $daemons.Status | Should -Be @('IDLE', 'BUSY')
    }

    It 'counts the idle daemon, and its Kotlin daemon only while no daemon of the repository''s Gradle is busy' {
        Mock Get-GradleDaemonStatus { $status }
        $room = Read-ReusableGradleRoom
        "$($room.MemoryMB) $($room.CommitMB) $($room.Daemons)" | Should -Be '1500 1400 1'

        Mock Get-GradleDaemonStatus { $status | Where-Object { $_ -notmatch 'BUSY' } }
        $room = Read-ReusableGradleRoom
        "$($room.MemoryMB) $($room.CommitMB) $($room.Daemons)" | Should -Be '2400 2200 2'
    }

    # Gate 8H-3's review, Important 1: gradlew --status lists the idle daemons of every worktree of this Gradle version, but a
    # build reuses one of them.
    It 'counts one of two idle Gradle daemons, the smallest with the repository''s JVM options, and none with other options' {
        Mock Get-GradleDaemonStatus { @('  4100 IDLE     9.9.1', '  4300 IDLE     9.9.1', '  4400 IDLE     9.9.1') }
        $script:java = @(
            New-Java 4100 1 "java -Xmx2g -Dfile.encoding=UTF-8 -cp g.jar $gradleMain" 1500 1400
            New-Java 4300 1 "java -Xmx2g -Dfile.encoding=UTF-8 -cp g.jar $gradleMain" 1100 1000
            New-Java 4400 1 "java -Xmx4g -Dfile.encoding=UTF-8 -cp g.jar $gradleMain" 700 600
        )

        $room = Read-ReusableGradleRoom

        "$($room.MemoryMB) $($room.CommitMB) $($room.Daemons)" | Should -Be '1100 1000 1'

        $script:java = @(New-Java 4400 1 "java -Xmx4g -Dfile.encoding=UTF-8 -cp g.jar $gradleMain" 700 600)
        $room = Read-ReusableGradleRoom
        "$($room.MemoryMB) $($room.CommitMB) $($room.Daemons)" | Should -Be '0 0 0'
    }

    # Gate 8H-3's review, Important 2: Kotlin daemons of other programs, such as Android Studio's or another project's, and
    # a Kotlin daemon with other options, are none that the run reuses.
    It 'counts only the Kotlin daemon that the counted Gradle daemon started with the repository''s options, and none of other programs' {
        Mock Get-GradleDaemonStatus { @('  4100 IDLE     9.9.1') }
        $script:java = @(
            New-Java 4100 1 "java -Xmx2g -Dfile.encoding=UTF-8 -cp g.jar $gradleMain" 1500 1400
            New-Java 5100 4100 "java -Xmx2g -XX:+UseParallelGC -cp k.jar $kotlinMain" 900 800
            New-Java 5200 7000 "java -Xmx2g -cp k.jar $kotlinMain" 300 250
            New-Java 5300 4100 "java -Xmx3g -cp k.jar $kotlinMain" 3000 2900
        )

        $room = Read-ReusableGradleRoom

        "$($room.MemoryMB) $($room.CommitMB) $($room.Daemons)" | Should -Be '2400 2200 2'

        # A repository's own kotlin.daemon.jvmargs, which its Kotlin daemon has instead of the Gradle daemon's -Xmx.
        Mock Get-RepositoryGradleProperty { switch ($Name) { 'org.gradle.jvmargs' { '-Xmx2g -Dfile.encoding=UTF-8' } 'kotlin.daemon.jvmargs' { '-Xmx3g' } } }
        $room = Read-ReusableGradleRoom
        "$($room.MemoryMB) $($room.CommitMB) $($room.Daemons)" | Should -Be '4500 4300 2'

        $script:java = @($script:java | Where-Object { $_.ProcessId -ne 5300 })
        $room = Read-ReusableGradleRoom
        "$($room.MemoryMB) $($room.CommitMB) $($room.Daemons)" | Should -Be '1500 1400 1'
    }

    It 'counts nothing when no daemon of the repository''s Gradle is idle, not even a Kotlin daemon' {
        Mock Get-GradleDaemonStatus { @('No Gradle daemons are running.') }

        $room = Read-ReusableGradleRoom

        "$($room.MemoryMB) $($room.CommitMB) $($room.Daemons)" | Should -Be '0 0 0'
        Should -Invoke Get-JavaProcesses -Times 0 -Exactly
    }
}

# Gate 8H-3's review, Important 3: two runs that waited at once would both count the same free memory and the same idle
# daemon, which only one of them takes.
Describe 'Invoke-GradleRunGuard' {
    BeforeAll {
        # A lock of the tests' own, so that no Gradle run of this computer waits for them, nor they for one.
        $GradleRunLockName = "Local\KestrelGradleRunTest-$([guid]::NewGuid().ToString('N'))"
        $GradleRunLockSliceSeconds = 1
        # Runs a PowerShell that takes the tests' lock, writes a file, holds the lock $Seconds, then writes $Released and
        # gives the lock back; returns its process once it holds the lock.
        function Start-RunLockHolder([int]$Seconds, [string]$Released) {
            $ready = Join-Path $TestDrive "held-$([guid]::NewGuid().ToString('N'))"
            $script = "`$m = [System.Threading.Mutex]::new(`$false, '$GradleRunLockName'); `$null = `$m.WaitOne(); " +
                "[IO.File]::WriteAllText('$ready', 'held'); Start-Sleep -Seconds $Seconds; [IO.File]::WriteAllText('$Released', 'released'); `$m.ReleaseMutex()"
            $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($script))
            $holder = Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList '-NoProfile', '-EncodedCommand', $encoded -NoNewWindow -PassThru
            $deadline = (Get-Date).AddSeconds(30)
            while (-not (Test-Path -LiteralPath $ready) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 100 }
            if (-not (Test-Path -LiteralPath $ready)) { throw 'The lock holder did not take the lock within 30 s.' }
            $holder
        }
        # Whether another process can take the tests' lock at once, so that no one holds it.
        function Test-RunLockFree {
            $script = "`$m = [System.Threading.Mutex]::new(`$false, '$GradleRunLockName'); if (`$m.WaitOne(0)) { `$m.ReleaseMutex(); 'free' } else { 'held' }"
            (& (Get-Process -Id $PID).Path -NoProfile -Command $script) -eq 'free'
        }
    }

    BeforeEach {
        $GradleMemoryWaitMinutes = 30
        $steps = [System.Collections.Generic.List[string]]::new()
        Mock Get-RunningEmulatorAvds { @('kestrel-api37', 'kestrel-api37b') }
        Mock Wait-GradleMemory { $steps.Add("room free=$(Test-RunLockFree)"); $script:waited = $Deadline }
        Mock Write-RunProgress {}
    }

    It 'runs at once, without the lock and without waiting, while fewer than two emulators run' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37') }

        Invoke-GradleRunGuard -Run { $steps.Add("run free=$(Test-RunLockFree)"); 'ran' } | Should -BeExactly 'ran'

        @($steps) | Should -Be @('run free=True')
    }

    It 'waits for the room and runs Gradle under the lock beside two emulators, and gives the lock back when the run ends, also when it fails' {
        # A handle of the test's own keeps the lock's object, which Windows would destroy with the guard's last handle, so
        # that only the guard's release frees it.
        $kept = [System.Threading.Mutex]::new($false, $GradleRunLockName)
        try {
            Invoke-GradleRunGuard -Run { $steps.Add("run free=$(Test-RunLockFree)") }
            Test-RunLockFree | Should -BeTrue
            { Invoke-GradleRunGuard -Run { throw 'Gradle failed' } } | Should -Throw 'Gradle failed'
            Test-RunLockFree | Should -BeTrue
        } finally {
            $kept.Dispose()
        }

        @($steps) | Should -Be @('room free=False', 'run free=False', 'room free=False')
    }

    It 'lets a second run wait until the first run has given the lock back, then reads the room and runs' {
        $released = Join-Path $TestDrive "released-$([guid]::NewGuid().ToString('N'))"
        $holder = Start-RunLockHolder -Seconds 3 -Released $released
        $called = [DateTime]::UtcNow
        try {
            Invoke-GradleRunGuard -Run { $steps.Add("run after the release=$(Test-Path -LiteralPath $released)") }
        } finally {
            $holder.WaitForExit(30000) | Out-Null
        }

        @($steps) | Should -Be @('room free=False', 'run after the release=True')
        # The lock's wait and the room's share one deadline, taken at the call, which the lock's 3 s did not move on.
        ($script:waited - $called).TotalSeconds | Should -BeGreaterOrEqual ($GradleMemoryWaitMinutes * 60 - 1)
        ($script:waited - $called).TotalSeconds | Should -BeLessOrEqual ($GradleMemoryWaitMinutes * 60 + 1)
        Should -Invoke Write-RunProgress -ParameterFilter { $Text -ceq 'Gradle waits beside kestrel-api37 and kestrel-api37b until another Gradle run of the scripts has ended' }
    }

    It 'refuses, without reading the room or running, when another run holds the lock beyond the limit' {
        $GradleMemoryWaitMinutes = 0.05
        $released = Join-Path $TestDrive "released-$([guid]::NewGuid().ToString('N'))"
        $holder = Start-RunLockHolder -Seconds 20 -Released $released
        try {
            { Invoke-GradleRunGuard -Run { $steps.Add('run') } } |
                Should -Throw ("Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: another Gradle run of the scripts beside two emulators held the lock $GradleRunLockName for 0.05 minutes. " +
                    "A run waits at most that long for the lock, and a full connected run, such as :app's, takes about as long, so a run queued behind one is refused: *")
        } finally {
            Stop-Process -Id $holder.Id -ErrorAction SilentlyContinue
        }
        @($steps) | Should -BeNullOrEmpty
    }
}
