# Tests of scripts\lib\AndroidWorld.ps1, the PowerShell side of plan 9B: the owner's sign-in on kestrel-aw and its lock.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"
    . "$PSScriptRoot\..\lib\DeviceGuard.ps1"
    . "$PSScriptRoot\..\lib\AndroidWorld.ps1"
    function New-Profiles([string]$Kind = 'copilot', [string]$Held = 'present') {
        [pscustomobject]@{ Profile = $Kind; Copilot = $(if ($Kind -eq 'copilot') { 1 } else { 0 }); Id = 'profile-1'; Credential = $Held }
    }
}

Describe 'The owner''s sign-in on kestrel-aw' {
    BeforeEach {
        Mock Write-Host {}
        Mock Read-OwnerAnswer { '' }
        Mock Restart-KestrelEmulator { }
        Mock Invoke-SettingsCommand { }
        Mock Install-BenchmarkKestrel { }
    }

    It 'asks nothing when Kestrel''s default profile is a Copilot profile with its credential' {
        Mock Get-KestrelProfiles { New-Profiles }

        (Invoke-BenchmarkProfile -Serial emulator-5570).Id | Should -BeExactly 'profile-1'

        Should -Invoke Read-OwnerAnswer -Times 0 -Exactly
        Should -Invoke Restart-KestrelEmulator -Times 0 -Exactly
    }

    It 'asks the owner once on the AVD''s window when there is none, and closes the window again' {
        $reads = [System.Collections.Generic.Queue[object]]::new([object[]]@((New-Profiles none none), (New-Profiles)))
        Mock Get-KestrelProfiles { $reads.Dequeue() }

        (Invoke-BenchmarkProfile -Serial emulator-5570).Profile | Should -BeExactly 'copilot'

        Should -Invoke Read-OwnerAnswer -Times 1 -Exactly
        Should -Invoke Install-BenchmarkKestrel -Times 1 -Exactly
        Should -Invoke Invoke-SettingsCommand -Times 1 -Exactly -ParameterFilter { $Command -eq 'settings put global auto_time 1' }
        Should -Invoke Restart-KestrelEmulator -Times 1 -Exactly -ParameterFilter { $Window -eq $true }
        Should -Invoke Restart-KestrelEmulator -Times 1 -Exactly -ParameterFilter { $Window -eq $false }
    }

    It 'fails, after it closed the window, when the owner did not finish the sign-in' {
        Mock Get-KestrelProfiles { New-Profiles copilot missing }

        { Invoke-BenchmarkProfile -Serial emulator-5570 } | Should -Throw '*still has no Copilot profile with its credential*'

        Should -Invoke Read-OwnerAnswer -Times 1 -Exactly
        Should -Invoke Restart-KestrelEmulator -Times 1 -Exactly -ParameterFilter { $Window -eq $false }
    }
}

Describe 'The lock of kestrel-aw' {
    BeforeEach {
        $folder = Join-Path $TestDrive "sdd-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path $folder | Out-Null
    }

    It 'takes the lock and refuses while another task holds it' {
        Enter-BenchmarkLock -Folder $folder | Should -BeTrue
        Test-Path -LiteralPath (Join-Path $folder 'emulator-kestrel-aw.lock') | Should -BeTrue
        { Enter-BenchmarkLock -Folder $folder } | Should -Throw '*Another task holds the lock of kestrel-aw*'
    }

    It 'checks with -LockHeld that the caller holds it, and takes nothing' {
        { Enter-BenchmarkLock -Folder $folder -LockHeld } | Should -Throw '*-LockHeld says that the caller holds the lock of kestrel-aw*'
        [IO.File]::WriteAllText((Join-Path $folder 'emulator-kestrel-aw.lock'), 'a task')
        Enter-BenchmarkLock -Folder $folder -LockHeld | Should -BeFalse
    }

    It 'gives kestrel-aw''s serial from its fixed port' {
        Get-BenchmarkSerial | Should -BeExactly 'emulator-5570'
    }
}
