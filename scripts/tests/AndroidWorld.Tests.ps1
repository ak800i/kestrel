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

Describe 'A live probe on kestrel-aw' {
    BeforeEach {
        Mock Write-Host {}
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path (Join-Path $root 'app\build\outputs\apk\debug') -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'), 'apk')
        & git init -q $root
        & git -C $root -c user.email=t@t -c user.name=t commit -q --allow-empty -m first
        $script:evals = [System.Collections.Generic.List[string]]::new()
    }

    It 'writes the probe''s minimal manifest with this worktree''s commit and the APK''s hash' {
        $folder = New-BenchmarkProbeFolder -Root $root -Stamp 'stamp'

        $manifest = Get-Content -LiteralPath (Join-Path $folder 'manifest.json') -Raw | ConvertFrom-Json
        $manifest.kind | Should -BeExactly 'probe'
        $manifest.kestrel.commit | Should -BeExactly ((& git -C $root rev-parse HEAD).Trim())
        $manifest.kestrel.apkSha256 | Should -BeExactly ((Get-FileHash -LiteralPath (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')).Hash.ToLowerInvariant())
        $manifest.kestrel.overrides.testMode | Should -BeExactly 'off'
        $manifest.kestrel.limits.credits | Should -BeExactly 'none'
        $folder | Should -BeLike (Join-Path $root 'eval-results\androidworld-probe-stamp')
    }

    It 'opens, probes, closes the session and judges the capture, and closes also when the probe fails' {
        Mock Invoke-BenchmarkEval { $script:evals.Add($Arguments[1] + $(if ($Arguments -contains '--frozen-date') { '+frozen' } else { '' })) }
        Invoke-BenchmarkProbe -Root $root -Serial emulator-5570 -FrozenDate | Out-Null
        $script:evals | Should -Be @('open', 'probe+frozen', 'close', 'egress-check')

        $script:evals.Clear()
        Mock Invoke-BenchmarkEval { $script:evals.Add($Arguments[1]); if ($Arguments[1] -eq 'probe') { throw 'the probe failed' } }
        { Invoke-BenchmarkProbe -Root $root -Serial emulator-5570 } | Should -Throw '*the probe failed*'
        $script:evals | Should -Be @('open', 'probe', 'close')
    }

    It 'refuses without this worktree''s build' {
        Remove-Item -LiteralPath (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk')
        { New-BenchmarkProbeFolder -Root $root -Stamp 'stamp' } | Should -Throw '*does not exist; install this worktree''s build*'
    }
}

Describe 'The scripts that take kestrel-aw' {
    It 'are the ones that docs\testing.md names, and the accessibility settings'' script, which :tools:eval''s open runs there' {
        $taking = foreach ($script in Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot '..') -Filter '*.ps1') {
            $calls = [System.Management.Automation.Language.Parser]::ParseFile($script.FullName, [ref]$null, [ref]$null).FindAll({
                    param($node) $node -is [System.Management.Automation.Language.CommandAst] -and $node.GetCommandName() -eq 'Assert-TestDevice'
                }, $true)
            if (@($calls | Where-Object { $_.Extent.Text -match "\bbenchmark\b" }).Count -gt 0) { $script.Name }
        }
        @($taking | Sort-Object) | Should -BeExactly @('accessibility-settings.ps1', 'androidworld.ps1', 'eval.ps1', 'hook.ps1', 'install.ps1')
    }
}
