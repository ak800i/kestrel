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

Describe 'Kestrel''s product code is blind to the benchmark' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
    BeforeEach {
        $root = Join-Path $TestDrive "blind-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path (Join-Path $root 'tools\androidworld'), (Join-Path $root 'core\agent\src\main'), (Join-Path $root 'app\src\debug\kotlin\dev\kestrel\app\debug') -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $root 'tools\androidworld\benchmark-terms.txt'), "# terms`nAndroidWorld`nnet.gsantner.markor`nContactsAddContact`n")
    }

    It 'fails on a source that names a task, an app of AndroidWorld or AndroidWorld, and names each' {
        [IO.File]::WriteAllText((Join-Path $root 'core\agent\src\main\A.kt'), 'val a = "ContactsAddContact"; // net.gsantner.markor')
        [IO.File]::WriteAllText((Join-Path $root 'core\agent\src\main\B.kt'), 'fun forAndroidWorld() = Unit // AndroidWorld')

        { Assert-BenchmarkBlind -Root $root -Files @('core/agent/src/main/A.kt', 'core/agent/src/main/B.kt') } |
            Should -Throw '*core/agent/src/main/A.kt: ContactsAddContact; core/agent/src/main/A.kt: net.gsantner.markor; core/agent/src/main/B.kt: AndroidWorld*'
    }

    It 'passes the allow-listed debug files of the benchmark sessions and a word that only contains a term' {
        [IO.File]::WriteAllText((Join-Path $root 'app\src\debug\kotlin\dev\kestrel\app\debug\BenchmarkHooks.kt'), '// AndroidWorld''s fixture data')
        [IO.File]::WriteAllText((Join-Path $root 'core\agent\src\main\C.kt'), 'val androidWorldwide = "MyContactsAddContactX"')

        Assert-BenchmarkBlind -Root $root -Files @('app/src/debug/kotlin/dev/kestrel/app/debug/BenchmarkHooks.kt', 'core/agent/src/main/C.kt')
    }

    It 'passes on this repository''s tree' {
        Assert-BenchmarkBlind -Root (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
    }
}

Describe 'The pinned toolchain' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
    BeforeEach {
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        $folder = Join-Path $root 'tools\androidworld'
        New-Item -ItemType Directory -Path $folder -Force | Out-Null
        $archive = Join-Path $TestDrive 'archive.bin'
        [IO.File]::WriteAllText($archive, 'archive')
        $hash = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()
        $pins = [ordered]@{
            python = [ordered]@{ version = '3.11.9'; url = 'https://example.org/python.nupkg'; file = 'python.nupkg'; sha256 = $hash }
            ffmpeg = [ordered]@{ version = '7.1.1'; url = 'https://example.org/ffmpeg.zip'; file = 'ffmpeg.zip'; sha256 = $hash }
            androidWorld = [ordered]@{ commit = 'c'; archiveUrl = 'https://example.org/aw.zip'; url = 'https://example.org/aw.zip'; file = 'aw.zip'; sha256 = $hash }
        }
        [IO.File]::WriteAllText((Join-Path $folder 'toolchain.json'), ($pins | ConvertTo-Json -Depth 3))
        [IO.File]::WriteAllText((Join-Path $folder 'requirements.lock'), "absl-py==2.1.0 --hash=sha256:00`n")
        Mock Write-Host {}
        Mock Invoke-AndroidWorldPython { 0 }
    }

    It 'refuses an archive whose SHA-256 is not the pin''s, deletes it and extracts nothing' {
        $downloads = Join-Path $folder '.cache\downloads'
        Mock Invoke-WebRequest { [IO.File]::WriteAllText($OutFile, 'something else') }
        Mock Expand-Archive {}

        { Get-PinnedDownload (Get-AndroidWorldToolchain $root).python $downloads } | Should -Throw '*not the pinned*nothing was extracted*'

        Test-Path -LiteralPath (Join-Path $downloads 'python.nupkg') | Should -BeFalse
        Should -Invoke Expand-Archive -Times 0 -Exactly
    }

    It 'changes nothing on a second run when everything is installed as pinned' {
        $paths = Get-AndroidWorldPaths $root
        New-Item -ItemType Directory -Path (Join-Path $paths.Runtime 'python-3.11.9'), (Join-Path $paths.Runtime 'ffmpeg\bin'), $paths.Venv -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $paths.Runtime 'python-3.11.9\python.exe'), '')
        [IO.File]::WriteAllText((Join-Path $paths.Runtime 'ffmpeg\bin\ffmpeg.exe'), '')
        $pins = Get-AndroidWorldToolchain $root
        $stamp = [ordered]@{ python = $pins.python.sha256; requirements = (Get-FileHash -LiteralPath $paths.Lock -Algorithm SHA256).Hash.ToLowerInvariant(); androidWorld = $pins.androidWorld.sha256 }
        [IO.File]::WriteAllText($paths.Installed, ($stamp | ConvertTo-Json))
        Mock Invoke-WebRequest {}
        Mock Invoke-ToolchainProgram {}

        Install-AndroidWorldToolchain -Root $root

        Should -Invoke Invoke-WebRequest -Times 0 -Exactly
        Should -Invoke Invoke-ToolchainProgram -Times 0 -Exactly
        Should -Invoke Invoke-AndroidWorldPython -Times 1 -Exactly
    }

    It 'installs the lock file with --require-hashes and AndroidWorld without its dependencies when the stamp differs' {
        $paths = Get-AndroidWorldPaths $root
        New-Item -ItemType Directory -Path (Join-Path $paths.Runtime 'python-3.11.9'), (Join-Path $paths.Runtime 'ffmpeg\bin') -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $paths.Runtime 'python-3.11.9\python.exe'), '')
        [IO.File]::WriteAllText((Join-Path $paths.Runtime 'ffmpeg\bin\ffmpeg.exe'), '')
        New-Item -ItemType Directory -Path $paths.Downloads -Force | Out-Null
        Copy-Item -LiteralPath $archive -Destination (Join-Path $paths.Downloads 'aw.zip')
        $script:programs = [Collections.Generic.List[string]]::new()
        Mock Invoke-ToolchainProgram { $script:programs.Add($Arguments -join ' ') }

        Install-AndroidWorldToolchain -Root $root

        $script:programs[0] | Should -BeLike '-m venv *'
        $script:programs[1] | Should -BeLike '-m pip install --require-hashes --no-deps -r *requirements.lock'
        $script:programs[2] | Should -BeLike '-m pip install --no-deps --no-build-isolation *aw.zip'
        Test-Path -LiteralPath $paths.Installed | Should -BeTrue
    }
}

Describe 'AndroidWorld''s app data and the phases' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
    BeforeEach {
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        $paths = Get-AndroidWorldPaths $root
        New-Item -ItemType Directory -Path $paths.AppCache -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $paths.AppCache 'markor.apk'), 'markor')
        [IO.File]::WriteAllText((Join-Path $paths.AppCache 'tasks.apk'), 'tasks')
    }

    It 'records the cache once, passes the recorded set and refuses a changed, an unknown and a missing file' {
        @(Test-AndroidWorldAppData -Root $root) | Should -BeExactly @("$($paths.AppData) records no apps (plan 9B, decision 27, B6)")
        Test-AndroidWorldAppData -Root $root -Record | Out-Null
        { Test-AndroidWorldAppData -Root $root -Record } | Should -Throw '*already records the apps*'
        @(Test-AndroidWorldAppData -Root $root).Count | Should -Be 0

        [IO.File]::WriteAllText((Join-Path $paths.AppCache 'markor.apk'), 'changed')
        [IO.File]::WriteAllText((Join-Path $paths.AppCache 'other.apk'), 'other')
        Remove-Item -LiteralPath (Join-Path $paths.AppCache 'tasks.apk')
        @(Test-AndroidWorldAppData -Root $root | Sort-Object) | Should -BeExactly @('markor.apk is not the recorded file', 'other.apk is not in the lock', 'tasks.apk is missing from the cache')
    }

    It 'names the missing prerequisite of each phase in decision 27''s order' {
        Get-AndroidWorldPhaseProblem -Root $root -Phase gate | Should -BeLike 'B4:*'
        New-Item -ItemType Directory -Path $paths.Venv -Force | Out-Null
        [IO.File]::WriteAllText($paths.Installed, '{}')
        Get-AndroidWorldPhaseProblem -Root $root -Phase gate | Should -BeLike 'B4F:*'
        Get-AndroidWorldPhaseProblem -Root $root -Phase forwarder -Record | Should -BeNullOrEmpty
        [IO.File]::WriteAllText($paths.AppData, '{"forwarder":{"file":"f.apk","sha256":"00","size":1}}')
        Get-AndroidWorldPhaseProblem -Root $root -Phase forwarder -Record | Should -BeLike 'B4F: the lock already records*'
        Get-AndroidWorldPhaseProblem -Root $root -Phase gate | Should -BeNullOrEmpty
        Get-AndroidWorldPhaseProblem -Root $root -Phase setup -Record | Should -BeLike 'B5:*'
        New-Item -ItemType Directory -Path (Split-Path $paths.Platform) -Force | Out-Null
        [IO.File]::WriteAllText($paths.Platform, '{"passed":true}')
        Get-AndroidWorldPhaseProblem -Root $root -Phase setup -Record | Should -BeNullOrEmpty
        Get-AndroidWorldPhaseProblem -Root $root -Phase run | Should -BeLike 'B6:*'
        [IO.File]::WriteAllText($paths.AppData, '{"forwarder":{"file":"f.apk","sha256":"00","size":1},"apps":[{"file":"a","sha256":"0","size":1}]}')
        Get-AndroidWorldPhaseProblem -Root $root -Phase run | Should -BeLike 'B7:*'
        [IO.File]::WriteAllText($paths.Allowlist, '{"destinations":[]}')
        Get-AndroidWorldPhaseProblem -Root $root -Phase run | Should -BeNullOrEmpty
    }
}

Describe 'Both accessibility services of a benchmark task' {
    BeforeAll {
        $forwarder = 'com.google.androidenv.accessibilityforwarder/com.google.androidenv.accessibilityforwarder.AccessibilityForwarder'
        # dumpsys accessibility names the bound services only by their labels, so each component's own state counts.
        function Use-States([hashtable]$Connected) {
            $script:connected = $Connected
            Mock Get-AccessibilityServiceState {
                [pscustomobject]@{ Enabled = $true; Binding = $false; Crashed = $false; Bound = [bool]$script:connected[$Component] }
            }
        }
    }

    It 'passes when Android has bound Kestrel''s service and the forwarder' {
        Use-States @{ $KestrelAccessibilityService = $true; $forwarder = $true }
        { Assert-BenchmarkServicesBound -Serial emulator-5570 } | Should -Not -Throw
    }

    It 'names the service that Android has not bound' {
        Use-States @{ $KestrelAccessibilityService = $true; $forwarder = $false }
        Mock Start-Sleep { }
        $script:now = [datetime]::new(2026, 12, 16)
        Mock Get-Date { $script:now = $script:now.AddSeconds(1); $script:now }
        { Assert-BenchmarkServicesBound -Serial emulator-5570 } |
            Should -Throw "*$forwarder is not bound on emulator-5570 (enabled=True binding=False crashed=False bound=False)*"
    }
}

Describe 'The platform gate' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\EvalTool.ps1"
        $forwarder = 'com.google.androidenv.accessibilityforwarder/com.google.androidenv.accessibilityforwarder.AccessibilityForwarder'
        Mock Get-EvalToolCommand { [pscustomobject]@{ Java = 'java'; Arguments = @() } }
        Mock Get-Adb { 'adb' }
        Mock Invoke-BenchmarkEval { }
        Mock New-BenchmarkTrialFolder { $folder = Join-Path $TestDrive 'gate-trial'; New-Item -ItemType Directory -Path $folder -Force | Out-Null; $folder }
        # The runner's gate passed its two tree round trips and wrote its result.
        Mock Invoke-BenchmarkRunner {
            $out = $Arguments[[array]::IndexOf($Arguments, '--out') + 1]
            [IO.File]::WriteAllText($out, '{"passed": true, "path": "native", "trips": [{"labels": 13, "found": 13}]}')
            0
        }
        function Use-States([hashtable]$Connected) {
            $script:connected = $Connected
            Mock Get-AccessibilityServiceState {
                [pscustomobject]@{ Enabled = $true; Binding = $false; Crashed = $false; Bound = [bool]$script:connected[$Component] }
            }
        }
    }

    It 'passes when the round trips passed and Android has bound both services' {
        Use-States @{ $KestrelAccessibilityService = $true; $forwarder = $true }

        Invoke-BenchmarkGate -Root $TestDrive -Serial emulator-5570 -Platform native 6>$null | Should -BeExactly 0

        $result = Get-Content -LiteralPath (Get-AndroidWorldPaths $TestDrive).Platform -Raw | ConvertFrom-Json
        $result.passed | Should -BeTrue
        $result.kestrelBound | Should -BeTrue
        $result.forwarderBound | Should -BeTrue
    }

    It 'waits for a service that Android binds again after the gate''s uiautomator dump' {
        # The dump's UiAutomation suppresses every accessibility service while it runs.
        $script:reads = 0
        Mock Get-AccessibilityServiceState {
            if ($Component -eq $forwarder) { $script:reads++ }
            [pscustomobject]@{ Enabled = $true; Binding = $false; Crashed = $false; Bound = ($Component -ne $forwarder -or $script:reads -gt 2) }
        }
        Mock Start-Sleep { }

        Invoke-BenchmarkGate -Root $TestDrive -Serial emulator-5570 -Platform native 6>$null | Should -BeExactly 0

        (Get-Content -LiteralPath (Get-AndroidWorldPaths $TestDrive).Platform -Raw | ConvertFrom-Json).forwarderBound | Should -BeTrue
    }

    It 'fails when Android has not bound the forwarder, and records it' {
        Mock Start-Sleep { }
        $script:now = [datetime]::new(2026, 12, 16)
        Mock Get-Date { $script:now = $script:now.AddSeconds(1); $script:now }
        Use-States @{ $KestrelAccessibilityService = $true; $forwarder = $false }

        Invoke-BenchmarkGate -Root $TestDrive -Serial emulator-5570 -Platform native 6>$null | Should -BeExactly 1

        $result = Get-Content -LiteralPath (Get-AndroidWorldPaths $TestDrive).Platform -Raw | ConvertFrom-Json
        $result.passed | Should -BeFalse
        $result.kestrelBound | Should -BeTrue
        $result.forwarderBound | Should -BeFalse
        $result.forwarderState | Should -BeExactly 'enabled=True binding=False crashed=False bound=False'
    }
}
