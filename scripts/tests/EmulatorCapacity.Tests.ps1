# Tests of scripts\lib\EmulatorCapacity.ps1, the check of this computer's room for a second emulator. The readings of
# Windows' counters and the running emulators are fakes, so no test needs an emulator.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    $roomy = [pscustomobject]@{ AvailableMB = 16000; CommitLimitMB = 73000; CommitHeadroomMB = 40000; CpuBusyPercent = 20.0 }
}

Describe 'Get-EmulatorCapacityProblems' {
    It 'finds no problem when this computer has room for the emulator''s RAM and the margins, and its CPUs are not too busy' {
        Get-EmulatorCapacityProblems -Reading $roomy -RamMB 4096 | Should -BeNullOrEmpty
    }

    It 'names each limit that a reading misses, with the numbers' {
        $tight = [pscustomobject]@{ AvailableMB = 4000; CommitLimitMB = 73000; CommitHeadroomMB = 9000; CpuBusyPercent = 75.5 }

        @(Get-EmulatorCapacityProblems -Reading $tight -RamMB 4096) | Should -Be @(
            "4000 MB of memory is available, and it needs $(4096 + $EmulatorMemoryMarginMB) MB (4096 MB for the emulator and $EmulatorMemoryMarginMB MB beside it)"
            "the commit headroom is 9000 MB, and it needs $(4096 + $EmulatorCommitMarginMB) MB (4096 MB for the emulator and $EmulatorCommitMarginMB MB beside it)"
            "75.5 % of the CPUs were busy, and at most $EmulatorCpuBusyLimit % may be"
        )
    }

    It 'counts a reading at a limit as within it' {
        $edge = [pscustomobject]@{ AvailableMB = 4096 + $EmulatorMemoryMarginMB; CommitLimitMB = 73000; CommitHeadroomMB = 4096 + $EmulatorCommitMarginMB; CpuBusyPercent = $EmulatorCpuBusyLimit }
        Get-EmulatorCapacityProblems -Reading $edge -RamMB 4096 | Should -BeNullOrEmpty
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
        Mock Read-HostCapacity { [pscustomobject]@{ AvailableMB = 6000; CommitLimitMB = 73000; CommitHeadroomMB = 40000; CpuBusyPercent = 10.0 } }

        { Assert-EmulatorCapacity -AvdName kestrel-api37b } | Should -Throw ('Refusing to start kestrel-api37b beside kestrel-api37, zoran: 6000 MB of memory is available*' +
            'Measured: 6000 MB of memory available, 40000 MB of commit headroom (limit 73000 MB), 10 % of the CPUs busy over 10 s. Run the emulators one after the other*')
    }

    It 'refuses when it cannot read this computer''s room, which is the safe default' {
        Mock Get-RunningEmulatorAvds { @('kestrel-api37') }
        Mock Read-HostCapacity { throw 'Invalid class' }

        { Assert-EmulatorCapacity -AvdName kestrel-api37b } | Should -Throw "Refusing to start kestrel-api37b beside kestrel-api37: this computer's room for a second emulator could not be read (Invalid class)."
    }
}

Describe 'Start-EmulatorProcess' {
    BeforeEach {
        Mock Start-DetachedProcess { 'started' }
        Mock Assert-EmulatorCapacity {}
    }

    It 'checks the room for the AVD of its -avd before it starts an emulator, and skips the check for a restart' {
        Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37b', '-no-window' | Should -Be 'started'
        Should -Invoke Assert-EmulatorCapacity -Times 1 -Exactly -ParameterFilter { $AvdName -ceq 'kestrel-api37b' }

        Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37', '-no-window' -Restart | Should -Be 'started'
        Should -Invoke Assert-EmulatorCapacity -Times 1 -Exactly
    }

    It 'refuses to start without an AVD, whose room it could not check' {
        { Start-EmulatorProcess -ArgumentList '-no-window' } | Should -Throw 'Start-EmulatorProcess needs -avd <name> among its arguments.'
        Should -Invoke Start-DetachedProcess -Times 0 -Exactly
    }

    It 'starts nothing when the check refuses' {
        Mock Assert-EmulatorCapacity { throw 'Refusing to start kestrel-api37b beside kestrel-api37: no room.' }

        { Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37b' } | Should -Throw 'Refusing to start kestrel-api37b beside kestrel-api37: no room.'
        Should -Invoke Start-DetachedProcess -Times 0 -Exactly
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
