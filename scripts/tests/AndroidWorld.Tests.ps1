# Tests of scripts\lib\AndroidWorld.ps1, the PowerShell side of plan 9B: the owner's sign-in on kestrel-aw and its lock.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Repository.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"
    . "$PSScriptRoot\..\lib\DeviceGuard.ps1"
    . "$PSScriptRoot\..\lib\EvalTool.ps1"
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

Describe 'The build of a run on kestrel-aw' {
    BeforeEach {
        $folder = Join-Path $TestDrive "sdd-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path $folder | Out-Null
        Mock Get-LockFolder { $folder }
        $env:KESTREL_LOCK_TIMEOUT_SECONDS = '2'
        $script:stopped = $false
    }

    AfterEach {
        Remove-Item Env:KESTREL_LOCK_TIMEOUT_SECONDS -ErrorAction SilentlyContinue
    }

    # Plan 9B, A77: the build took gradle.lock under another name, so its own gradle.ps1 --stop waited for itself.
    It 'holds gradle.lock while it builds, and its own stop of Gradle borrows it' {
        Mock Invoke-BenchmarkInstall { Test-Path -LiteralPath (Join-Path $folder 'gradle.lock') | Should -BeTrue }
        Mock Stop-BenchmarkGradle { Invoke-JobLock gradle { $script:stopped = $true } }

        Install-BenchmarkBuild -Serial 'emulator-5570'

        $script:stopped | Should -BeTrue
        Test-Path -LiteralPath (Join-Path $folder 'gradle.lock') | Should -BeFalse
    }
}

Describe 'A live probe on kestrel-aw' {
    BeforeEach {
        Mock Write-Host {}
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path (Join-Path $root 'app\build\outputs\apk\debug') -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $root 'app\build\outputs\apk\debug\app-universal-debug.apk'), 'apk')
        & git init -q $root
        & git -C $root -c user.email=t@t -c user.name=t commit -q --allow-empty -m first
        $script:evals = [System.Collections.Generic.List[string]]::new()
    }

    It 'writes the probe''s minimal manifest with this worktree''s commit and the APK''s hash' {
        $folder = New-BenchmarkProbeFolder -Root $root -Stamp 'stamp'

        $manifest = Get-Content -LiteralPath (Join-Path $folder 'manifest.json') -Raw | ConvertFrom-Json
        $manifest.kind | Should -BeExactly 'probe'
        $manifest.kestrel.commit | Should -BeExactly ((& git -C $root rev-parse HEAD).Trim())
        $manifest.kestrel.apkSha256 | Should -BeExactly ((Get-FileHash -LiteralPath (Join-Path $root 'app\build\outputs\apk\debug\app-universal-debug.apk')).Hash.ToLowerInvariant())
        $manifest.kestrel.overrides.testMode | Should -BeExactly 'off'
        $manifest.kestrel.limits.credits | Should -BeExactly 'none'
        $folder | Should -BeLike (Join-Path $root 'eval-results\androidworld-probe-stamp')
    }

    It 'declares automatic route learning for target trials only' {
        foreach ($kind in 'round', 'final', 'setup') {
            $folder = New-BenchmarkTrialFolder -Root $root -Name $kind -Kind $kind -Configuration 'b'
            $manifest = Get-Content -LiteralPath (Join-Path $folder 'manifest.json') -Raw | ConvertFrom-Json
            if ($kind -eq 'setup') {
                $manifest.kestrel.overrides.PSObject.Properties.Name | Should -Not -Contain 'routeLearning'
            } else {
                $manifest.kestrel.overrides.routeLearning | Should -BeExactly 'auto'
            }
        }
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
        Remove-Item -LiteralPath (Join-Path $root 'app\build\outputs\apk\debug\app-universal-debug.apk')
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
        @($taking | Sort-Object) | Should -BeExactly @('accessibility-settings.ps1', 'androidworld.ps1', 'connected-test.ps1', 'eval.ps1', 'hook.ps1', 'install.ps1')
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
            androidWorld = [ordered]@{ commit = 'c'; url = 'https://example.org/aw.zip'; file = 'aw.zip'; sha256 = $hash }
        }
        [IO.File]::WriteAllText((Join-Path $folder 'toolchain.json'), ($pins | ConvertTo-Json -Depth 3))
        [IO.File]::WriteAllText((Join-Path $folder 'requirements.lock'), "absl-py==2.1.0 --hash=sha256:00`n")
        Mock Write-Host {}
        Mock Invoke-AndroidWorldPython { 0 }
    }

    # A fresh checkout downloads every pin through Get-PinnedDownload; AndroidWorld's archive once named its URL
    # archiveUrl, which only a cache that already held the file hid.
    It 'gives every pinned download of the committed toolchain the URL, file and SHA-256 that Get-PinnedDownload reads' {
        $committed = Get-AndroidWorldToolchain (Resolve-Path "$PSScriptRoot\..\..").Path
        foreach ($name in 'python', 'ffmpeg', 'androidWorld') {
            $entry = $committed.$name
            $entry.url | Should -Match '^https://' -Because "$name needs its url"
            $entry.file | Should -Not -BeNullOrEmpty -Because "$name needs its file"
            $entry.sha256 | Should -Match '^[0-9a-f]{64}$' -Because "$name needs its sha256"
        }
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
        # The lock is a text file that git keeps with LF (.gitattributes), on every host.
        [IO.File]::ReadAllText($paths.AppData) | Should -Not -Match "`r"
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

Describe 'The fast loop of plan 9B' {
    BeforeEach {
        Mock Write-Host {}
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path (Join-Path $root 'tools\androidworld'), (Join-Path $root 'eval-results') -Force | Out-Null
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\..\tools\androidworld\regression-sample.json') -Destination (Join-Path $root 'tools\androidworld')
        $sample = @((Get-Content -LiteralPath (Join-Path $root 'tools\androidworld\regression-sample.json') -Raw | ConvertFrom-Json).tasks | ForEach-Object { $_.task })
        # A full trial in eval-results with its manifest's kind and configuration and the causes of its tasks.
        function New-FullTrial([string]$Name, [string]$Kind, [string]$Configuration, [hashtable]$Causes) {
            $folder = Join-Path $root "eval-results\androidworld-$Name"
            New-Item -ItemType Directory -Path $folder | Out-Null
            [IO.File]::WriteAllText((Join-Path $folder 'manifest.json'), (@{ kind = $Kind; kestrel = @{ configuration = $Configuration } } | ConvertTo-Json -Depth 3))
            $lines = foreach ($task in $Causes.Keys) { @{ task = $task; id = $Causes[$task] } | ConvertTo-Json -Compress }
            [IO.File]::WriteAllText((Join-Path $folder 'causes.jsonl'), (@($lines) -join "`n") + "`n")
        }
    }

    It 'starts a run''s first batch on the running kestrel-aw and cold-boots it before every later batch, as a trial does before each' {
        Mock Test-AndroidWorldAppData { @() }
        Mock Get-EvalToolCommand { 'tool' }
        Mock Get-Adb { 'adb' }
        Mock Invoke-KestrelColdBoot {}
        Mock Invoke-BenchmarkEval {}
        Mock Invoke-BenchmarkEgressCheck { 0 }
        Mock Invoke-AndroidWorldPython { 0 }
        Mock Invoke-SettingsCommand {}
        $script:codes = [System.Collections.Generic.Queue[int]]::new([int[]]@(10, 0, 10, 0))
        Mock Invoke-BenchmarkRunner { $script:codes.Dequeue() }

        Invoke-BenchmarkTrial -Root $root -Serial emulator-5570 -Folder (Join-Path $root 'eval-results\t1') -Tasks 'TasksDueNextWeek' -Warm | Should -Be 0
        Should -Invoke Invoke-KestrelColdBoot -Times 1 -Exactly

        Invoke-BenchmarkTrial -Root $root -Serial emulator-5570 -Folder (Join-Path $root 'eval-results\t2') -Tasks 'TasksDueNextWeek' | Should -Be 0
        Should -Invoke Invoke-KestrelColdBoot -Times 3 -Exactly
    }

    # Plan 9B, A91: a trial must never be left with a capture open; a batch whose runner failed is closed all the same.
    It 'closes a batch whose runner failed, and ends no trial that has tasks left' {
        Mock Test-AndroidWorldAppData { @() }
        Mock Get-EvalToolCommand { 'tool' }
        Mock Get-Adb { 'adb' }
        Mock Invoke-KestrelColdBoot {}
        Mock Invoke-BenchmarkEval {}
        Mock Invoke-BenchmarkEgressCheck { 0 }
        Mock Invoke-AndroidWorldPython { 0 }
        Mock Invoke-SettingsCommand {}
        Mock Invoke-BenchmarkRunner { throw 'the runner failed' }

        { Invoke-BenchmarkTrial -Root $root -Serial emulator-5570 -Folder (Join-Path $root 'eval-results\t1') -Tasks 'TasksDueNextWeek' -Warm } | Should -Throw 'the runner failed'
        Should -Invoke Invoke-BenchmarkEval -Times 1 -Exactly -ParameterFilter { $Arguments[1] -eq 'actions' }
        Should -Invoke Invoke-BenchmarkEval -Times 1 -Exactly -ParameterFilter { $Arguments[1] -eq 'close' -and $Arguments -notcontains '--end-trial' }
        Should -Invoke Invoke-BenchmarkEval -Times 0 -Exactly -ParameterFilter { $Arguments -contains '--end-trial' }
        Should -Invoke Invoke-BenchmarkEgressCheck -Times 0 -Exactly
    }

    It 'cold-boots a degraded kestrel-aw before a run and refuses a busy one' {
        Mock Invoke-KestrelColdBoot {}
        Mock Get-EmulatorHealthRefusal { [pscustomobject]@{ Kind = 'Degraded'; Message = 'the sensors HAL is above its limit' } }
        Confirm-BenchmarkHealthy -Serial emulator-5570
        Should -Invoke Invoke-KestrelColdBoot -Times 1 -Exactly

        Mock Get-EmulatorHealthRefusal { [pscustomobject]@{ Kind = 'Busy'; Message = 'another job runs' } }
        { Confirm-BenchmarkHealthy -Serial emulator-5570 } | Should -Throw 'another job runs'
        Should -Invoke Invoke-KestrelColdBoot -Times 1 -Exactly
    }

    It 'targets the cause''s tasks of the newest three full trials of the configuration and then the regression sample''s first tasks' {
        New-FullTrial 'r3-b1-20261220-200356' round b @{ 'OldTask' = 'Unavailable check' }
        New-FullTrial 'r4-b1-20261222-031435' round b @{ 'TasksDueNextWeek' = 'Unavailable check'; 'BrowserDraw' = 'Consent' }
        New-FullTrial 'r4-b2-20261222-065613' round b @{ 'TasksDueNextWeek' = 'Unavailable check' }
        New-FullTrial 'r4-b3-20261222-104700' round b @{ 'ExpenseDeleteSingle' = 'Unavailable check' }
        New-FullTrial 'r4-a-20261222-142948' round a @{ 'OtherTask' = 'Unavailable check' }
        New-FullTrial 'smoke-20261223-000000' smoke b @{ 'SmokeTask' = 'Unavailable check' }

        $tasks = Get-BenchmarkTargetedTasks -Root $root -Cause 'unavailable CHECK' -Sample 3 -Configuration b

        $tasks | Should -Be (@('ExpenseDeleteSingle', 'TasksDueNextWeek') + @($sample[0..2] | Where-Object { $_ -notin 'ExpenseDeleteSingle', 'TasksDueNextWeek' }))
    }

    It 'names the causes that the trials hold when none of their tasks has the cause' {
        New-FullTrial 'r4-b1-20261222-031435' round b @{ 'BrowserDraw' = 'Consent'; 'BrowserMaze' = 'Web content' }

        { Get-BenchmarkTargetedTasks -Root $root -Cause 'Unavailable check' -Sample 10 -Configuration b } | Should -Throw '*their causes are: Consent; Web content.'
    }

    It 'takes the first tasks of the stored regression sample, one for each app, and refuses more than it holds' {
        Get-BenchmarkRegressionSample -Root $root -Count 2 | Should -Be $sample[0..1]
        @(Get-BenchmarkRegressionSample -Root $root -Count 0).Count | Should -Be 0
        $apps = @((Get-Content -LiteralPath (Join-Path $root 'tools\androidworld\regression-sample.json') -Raw | ConvertFrom-Json).tasks | ForEach-Object { $_.app })
        @($apps | Sort-Object -Unique).Count | Should -Be $apps.Count
        { Get-BenchmarkRegressionSample -Root $root -Count ($sample.Count + 1) } | Should -Throw '*-Sample takes 0 to*'
    }

    It 'gives each task of a run its pass, steps, credits, end, audit and the files of its transcript and requests' {
        $trial = Join-Path $root 'eval-results\androidworld-run-1\trial-1'
        New-Item -ItemType Directory -Path $trial -Force | Out-Null
        $lines = @(
            '{"task": "TasksDueNextWeek", "attempt": "a1", "score": 0.0, "line": {"steps": 9, "credits": 0.39, "termination": "UNVERIFIED", "audit": "unavailable"}}'
            '{"task": "TasksDueOnDate", "attempt": "a2", "score": 1.0, "line": {"steps": 8, "credits": 0.3, "termination": "FINISHED", "audit": "accepted"}}'
        )
        [IO.File]::WriteAllText((Join-Path $trial 'tasks.jsonl'), ($lines -join "`n") + "`n")

        $read = @(Get-BenchmarkRunLines -Trials $trial)

        $read.Count | Should -Be 2
        $read[0].Pass | Should -BeFalse
        $read[0].Audit | Should -BeExactly 'unavailable'
        $read[0].Transcript | Should -BeExactly (Join-Path $trial 'transcripts\a1.jsonl')
        $read[1].Pass | Should -BeTrue
        $read[1].Requests | Should -BeExactly (Join-Path $trial 'requests\a2.jsonl')
        Format-BenchmarkRunLine $read[1] | Should -BeLike 'TasksDueOnDate*pass steps=8 credits=0.3 end=FINISHED audit=accepted transcript=*a2.jsonl'
    }

    It 'knows the installed Kestrel by its base.apk''s SHA-256' {
        $apk = Join-Path $root 'app-debug.apk'
        [IO.File]::WriteAllText($apk, 'apk')
        $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
        Mock Invoke-SettingsCommand { 'package:/data/app/~~x/dev.kestrel-y/base.apk' } -ParameterFilter { $Command -like 'pm path*' }
        Mock Invoke-SettingsCommand { "$hash  /data/app/~~x/dev.kestrel-y/base.apk" } -ParameterFilter { $Command -like 'sha256sum*' }
        Test-KestrelApkInstalled -Serial emulator-5570 -Path $apk | Should -BeTrue

        Mock Invoke-SettingsCommand { "$('0' * 64)  /data/app/~~x/dev.kestrel-y/base.apk" } -ParameterFilter { $Command -like 'sha256sum*' }
        Test-KestrelApkInstalled -Serial emulator-5570 -Path $apk | Should -BeFalse

        Mock Invoke-SettingsCommand { } -ParameterFilter { $Command -like 'pm path*' }
        Test-KestrelApkInstalled -Serial emulator-5570 -Path $apk | Should -BeFalse
    }

    It 'refuses a run of a worktree with uncommitted changes that change Kestrel, before it builds anything' {
        & git init -q $root
        & git -C $root -c user.email=t@t -c user.name=t commit -q --allow-empty -m first
        [IO.File]::WriteAllText((Join-Path $root '.gitattributes'), "docs/** kestrel-neutral`ntools/** kestrel-neutral`n")
        [IO.File]::WriteAllText((Join-Path $root '.gitignore'), "eval-results/`n")
        New-Item -ItemType Directory -Path (Join-Path $root 'docs'), (Join-Path $root 'core') -Force | Out-Null
        & git -C $root add .gitattributes .gitignore
        & git -C $root -c user.email=t@t -c user.name=t commit -q -m attributes
        [IO.File]::WriteAllText((Join-Path $root 'docs\notes.md'), 'notes')
        Assert-BenchmarkBuildCommitted -Root $root

        [IO.File]::WriteAllText((Join-Path $root 'core\Fix.kt'), 'fix')
        { Assert-BenchmarkBuildCommitted -Root $root } | Should -Throw '*core/Fix.kt*commit*'
    }
}

Describe 'The scoreboard of plan 9B' {
    BeforeEach {
        Mock Write-Host {}
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path (Join-Path $root 'eval-results') -Force | Out-Null
    }

    It 'uses no device' {
        Get-BenchmarkWatchSerial -Command scoreboard | Should -BeExactly ''
    }

    It 'runs scoreboard.py over the results folder into a new file of this worktree''s eval-results, and returns that file' {
        Mock Invoke-AndroidWorldPython { $script:arguments = $Arguments; 0 }

        $out = Invoke-BenchmarkScoreboard -Root $root -Results 'H:\other\eval-results' -Configuration a -Model 'm1' -Head 'abc'

        $out | Should -BeLike (Join-Path $root 'eval-results\androidworld-scoreboard-*.json')
        $script:arguments[0].Replace('\', '/') | Should -BeLike '*tools/androidworld/scoreboard.py'
        ($script:arguments -join ' ') | Should -BeLike "* --results H:\other\eval-results --out $out --configuration a --model m1 --head abc"

        Mock Invoke-AndroidWorldPython { 2 }
        { Invoke-BenchmarkScoreboard -Root $root -Results $root -Configuration b } | Should -Throw '*scoreboard.py ended with exit code 2*'
    }

    It 'targets the scoreboard''s tasks to measure again in its order, or the first n of them' {
        $board = Join-Path $root 'eval-results\androidworld-scoreboard-1.json'
        [IO.File]::WriteAllText($board, (@{ remeasure = @(@{ task = 'Quick' }, @{ task = 'Middle' }, @{ task = 'Slow' }) } | ConvertTo-Json -Depth 3))
        Mock Invoke-BenchmarkScoreboard { $board }

        Get-BenchmarkStaleTasks -Root $root -Configuration b | Should -Be @('Quick', 'Middle', 'Slow')
        Get-BenchmarkStaleTasks -Root $root -Configuration b -First 2 | Should -Be @('Quick', 'Middle')
        { Get-BenchmarkStaleTasks -Root $root -Configuration b -First 4 } | Should -Throw '*-First takes 1 to 3*'

        [IO.File]::WriteAllText($board, (@{ remeasure = @() } | ConvertTo-Json -Depth 3))
        { Get-BenchmarkStaleTasks -Root $root -Configuration b } | Should -Throw '*every task is measured at HEAD*'
    }
}

Describe 'Runs side by side on the benchmark AVDs' {
    BeforeEach {
        Mock Write-Host {}
        $folder = Join-Path $TestDrive "sdd-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path $folder | Out-Null
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path (Join-Path $root 'eval-results') -Force | Out-Null
        # A trial folder of a run with its manifest and the lines of its tasks, as the runner writes them.
        function New-RunTrial([string]$Run, [string]$Name, [string[]]$Passed, [string[]]$Failed = @()) {
            $trial = Join-Path $Run $Name
            New-Item -ItemType Directory -Path $trial -Force | Out-Null
            [IO.File]::WriteAllText((Join-Path $trial 'manifest.json'), '{"kind": "part", "kestrel": {"configuration": "b"}}')
            $lines = @(foreach ($task in $Passed) { @{ task = $task; attempt = "$task-1"; score = 1.0; line = @{ steps = 3 } } | ConvertTo-Json -Compress }) +
                @(foreach ($task in $Failed) { @{ task = $task; attempt = "$task-1"; score = 0.0; line = @{ steps = 9 } } | ConvertTo-Json -Compress })
            [IO.File]::WriteAllText((Join-Path $trial 'tasks.jsonl'), ($lines -join "`n") + "`n")
        }
    }

    It 'gives each benchmark AVD its serial and its lock, and knows it by its serial' {
        Get-BenchmarkSerial -Name kestrel-aw2 | Should -BeExactly 'emulator-5572'
        (Get-BenchmarkAvdOfSerial -Serial emulator-5574).Name | Should -BeExactly 'kestrel-aw3'
        { Get-BenchmarkAvdOfSerial -Serial emulator-5560 } | Should -Throw 'emulator-5560 is the serial of no benchmark AVD (kestrel-aw, kestrel-aw2, kestrel-aw3).'
        { Get-BenchmarkSerial -Name kestrel-api37b } | Should -Throw '*kestrel-api37b is no benchmark AVD*'
        Get-BenchmarkWatchSerial -Command run -Avd kestrel-aw3 | Should -BeExactly 'emulator-5574'
        Get-BenchmarkWatchSerial -Command run -Parallel | Should -BeExactly ''

        Enter-BenchmarkLock -Name kestrel-aw2 -Folder $folder | Should -BeTrue
        Test-Path -LiteralPath (Join-Path $folder 'emulator-kestrel-aw2.lock') | Should -BeTrue
        Enter-BenchmarkLock -Name kestrel-aw3 -Folder $folder | Should -BeTrue
    }

    It 'takes the lock of every benchmark AVD that nobody holds, and leaves the held ones' {
        [IO.File]::WriteAllText((Join-Path $folder 'emulator-kestrel-aw.lock'), 'another task')

        Enter-FreeBenchmarkLocks -Folder $folder | Should -Be @('kestrel-aw2', 'kestrel-aw3')

        [IO.File]::ReadAllText((Join-Path $folder 'emulator-kestrel-aw.lock')) | Should -BeExactly 'another task'
        @(Enter-FreeBenchmarkLocks -Folder $folder).Count | Should -Be 0
    }

    It 'splits the tasks round robin in their order, into no more shards than tasks' {
        $shards = @(Split-BenchmarkTasks -Names @('a', 'b', 'c', 'd', 'e', 'f', 'g') -Count 3)
        $shards.Count | Should -Be 3
        $shards[0] | Should -Be @('a', 'd', 'g')
        $shards[1] | Should -Be @('b', 'e')
        $shards[2] | Should -Be @('c', 'f')
        $two = @(Split-BenchmarkTasks -Names @('a', 'b') -Count 3)
        $two.Count | Should -Be 2
        @($two[1]) | Should -Be @('b')
        { Split-BenchmarkTasks -Names @() -Count 3 } | Should -Throw 'A run needs the tasks that it runs (-Tasks <a,b>).'
        { Split-BenchmarkTasks -Names @('a') -Count 0 } | Should -Throw 'No benchmark AVD is free: another task holds the lock of each of kestrel-aw, kestrel-aw2, kestrel-aw3.'
    }

    It 'starts each shard as a watched run of its own on its AVD under the lock that the parent holds, into the run''s folder' {
        $arguments = Get-BenchmarkShardArguments -Tasks @('a', 'd') -Avd kestrel-aw2 -LockFolder $folder -Run 'R' -Repeat 2 -Configuration b -Model 'm1'

        ($arguments -join ' ') | Should -BeExactly "-Command run -Tasks a,d -Avd kestrel-aw2 -LockHeld -LockFolder $folder -Into R -Repeat 2 -Configuration b -Model m1"
        (Get-BenchmarkShardArguments -Tasks @('a') -Avd kestrel-aw -LockFolder $folder -Run 'R' -Repeat 1 -Configuration a) -join ' ' |
            Should -BeExactly "-Command run -Tasks a -Avd kestrel-aw -LockHeld -LockFolder $folder -Into R -Repeat 1 -Configuration a"
    }

    It 'merges the trials of every AVD into the run''s one results.json, in the layout that the scoreboard reads' {
        $run = Join-Path $root 'eval-results\androidworld-run-20261224-160000'
        New-RunTrial $run 'trial-1-kestrel-aw2' @('a') @('d')
        New-RunTrial $run 'trial-1-kestrel-aw3' @('b', 'e')

        Complete-BenchmarkRun -Run $run -Seconds 61

        # Windows PowerShell 5.1's ConvertFrom-Json passes an array on as one object, which the assignment unrolls.
        $merged = Get-Content -LiteralPath (Join-Path $run 'results.json') -Raw | ConvertFrom-Json
        @($merged | ForEach-Object { "$($_.Trial) $($_.Task) $($_.Pass)" }) |
            Should -Be @('trial-1-kestrel-aw2 a True', 'trial-1-kestrel-aw2 d False', 'trial-1-kestrel-aw3 b True', 'trial-1-kestrel-aw3 e True')
        Should -Invoke Write-Host -ParameterFilter { "$Object" -like '3 of 4 passed; the run took 61 s; its results are in*' }
    }

    It 'runs the shards on the free AVDs side by side, gives their locks back, merges their trials and ends with the first shard''s failure' {
        [IO.File]::WriteAllText((Join-Path $folder 'emulator-kestrel-aw.lock'), 'another task')
        Mock Assert-BenchmarkBuildCommitted {}
        Mock Get-KestrelJdk { 'H:\jdk' }
        Mock Start-KestrelEmulator { "emulator-$((Get-BenchmarkAvd -Name $AvdName).Port)" }
        $script:started = [System.Collections.Generic.List[string]]::new()
        Mock Start-BenchmarkShard {
            Test-Path -LiteralPath (Join-Path $LockFolder "emulator-$Avd.lock") | Should -BeTrue
            $script:started.Add("$Avd $($Tasks -join ',')")
            New-RunTrial $Run "trial-1-$Avd" $Tasks
            [pscustomobject]@{ Avd = $Avd; Code = $(if ($Avd -eq 'kestrel-aw3') { 21 } else { 0 }) }
        }
        Mock Wait-BenchmarkShards { @($Shards | ForEach-Object { $_.Code }) }

        $code = Invoke-BenchmarkParallelRun -Root $root -LockFolder $folder -Names @('a', 'b', 'c', 'd', 'e', 'f') -Repeat 1 -Configuration b -Name 'run'

        $code | Should -Be 21
        @($script:started) | Should -Be @('kestrel-aw2 a,c,e', 'kestrel-aw3 b,d,f')
        @(Get-ChildItem -LiteralPath $folder -Name) | Should -Be @('emulator-kestrel-aw.lock')
        $run = @(Get-ChildItem -LiteralPath (Join-Path $root 'eval-results') -Directory)[0].FullName
        $run.Replace('\', '/') | Should -BeLike '*/androidworld-run-*'
        $merged = Get-Content -LiteralPath (Join-Path $run 'results.json') -Raw | ConvertFrom-Json
        @($merged).Count | Should -Be 6
    }

    It 'starts every free AVD and names the build''s JDK before any shard runs, and leaves out an AVD that this computer has no room for' {
        Mock Assert-BenchmarkBuildCommitted {}
        $script:steps = [System.Collections.Generic.List[string]]::new()
        Mock Get-KestrelJdk { $script:steps.Add('jdk'); 'H:\jdk' }
        Mock Start-KestrelEmulator {
            $script:steps.Add("start $AvdName")
            if ($AvdName -eq 'kestrel-aw2') { throw 'Refusing to start kestrel-aw2 beside kestrel-aw: 61 % of the CPUs were busy' }
            "emulator-$((Get-BenchmarkAvd -Name $AvdName).Port)"
        }
        Mock Start-BenchmarkShard { $script:steps.Add("shard $Avd $($Tasks -join ',')"); [pscustomobject]@{ Avd = $Avd; Code = 0 } }
        Mock Wait-BenchmarkShards { @($Shards | ForEach-Object { $_.Code }) }

        Invoke-BenchmarkParallelRun -Root $root -LockFolder $folder -Names @('a', 'b', 'c') -Repeat 1 -Configuration b -Name 'run' | Should -Be 0

        @($script:steps) | Should -Be @('jdk', 'start kestrel-aw', 'start kestrel-aw2', 'start kestrel-aw3', 'shard kestrel-aw a,c', 'shard kestrel-aw3 b')
        Should -Invoke Write-Host -ParameterFilter { "$Object" -like 'kestrel-aw2 is left out of the run: Refusing to start kestrel-aw2*' }
        @(Get-ChildItem -LiteralPath $folder -Name).Count | Should -Be 0
    }
}
Describe 'The temporary files of AndroidWorld''s runners side by side' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
    BeforeEach {
        Mock Write-Host {}
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path (Join-Path $root 'tools\androidworld'), (Join-Path $root 'eval-results') -Force | Out-Null
    }

    It 'gives each benchmark AVD''s runner a temporary folder of its own, beside the one app cache' {
        $paths = Get-AndroidWorldPaths $root
        $environment = Get-AndroidWorldEnvironment -Root $root -Temp (Get-BenchmarkRunTemp -Root $root -Serial emulator-5572)

        $environment.TEMP | Should -BeExactly (Join-Path $paths.Temp 'kestrel-aw2')
        $environment.TMP | Should -BeExactly $environment.TEMP
        Test-Path -LiteralPath $environment.TEMP | Should -BeTrue
        $environment.KESTREL_APP_CACHE | Should -BeExactly $paths.AppCache
        (Get-AndroidWorldEnvironment -Root $root).TEMP | Should -BeExactly $paths.Temp
    }

    It 'runs a trial''s runner in its AVD''s temporary folder' {
        Mock Test-AndroidWorldAppData { @() }
        Mock Get-EvalToolCommand { 'tool' }
        Mock Get-Adb { 'adb' }
        Mock Invoke-BenchmarkEval {}
        Mock Invoke-BenchmarkEgressCheck { 0 }
        Mock Invoke-AndroidWorldPython { 0 }
        Mock Invoke-SettingsCommand {}
        Mock Invoke-BenchmarkRunner { $script:temp = $Temp; $script:port = $Arguments[2]; 0 }

        Invoke-BenchmarkTrial -Root $root -Serial emulator-5574 -Folder (Join-Path $root 'eval-results\t1') -Tasks 'TasksDueNextWeek' -Warm | Should -Be 0

        $script:temp | Should -BeExactly (Join-Path (Get-AndroidWorldPaths $root).Temp 'kestrel-aw3')
        $script:port | Should -BeExactly '5574'
    }
}
