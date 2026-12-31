[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares variables between its blocks.')]
param()

Describe 'The watched module folders' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Host.ps1"
        . "$PSScriptRoot\..\lib\Outside.ps1"
    }
    # CI of 2026-12-24 on Ubuntu: a folder of PSModulePath that this user may not read (/root/.local/share/powershell/Modules)
    # made every guard throw, so the edit hook denied every edit. Such a folder cannot be written by this user either.
    It 'leaves out a module folder that this user may not read and keeps the others' {
        $readable = Join-Path $TestDrive 'readable'
        New-Item -ItemType Directory -Path $readable | Out-Null
        $denied = Join-Path $TestDrive 'denied'
        $previous = $env:PSModulePath
        $env:PSModulePath = $denied + [IO.Path]::PathSeparator + $readable
        try {
            $script:testPath = Get-Command Test-Path -CommandType Cmdlet
            Mock Test-Path { & $script:testPath @PesterBoundParameters }
            Mock Test-Path { throw [UnauthorizedAccessException]::new("Access to the path '$denied' is denied.", [IO.IOException]::new('Permission denied')) } -ParameterFilter { $LiteralPath -eq $denied }
            $ErrorActionPreference = 'Stop'
            $folders = @(Get-ModuleFolders)
            $folders | Should -Contain $readable
            $folders | Should -Not -Contain $denied
        } finally { $env:PSModulePath = $previous }
    }
    # CI of 2026-12-24 on Windows: Defender updated its own module in System32 during a proof, which then failed. Windows
    # services that folder itself, so the watch leaves it out; the edit hook still denies edits there.
    It 'watches no file of the module folder that Windows services itself' {
        Mock Get-WatchEnvironment { @{ ModulePath = $TestDrive; Documents = $TestDrive; Programs = $TestDrive } }
        foreach ($serviced in @(Get-ServicedModuleFolders)) {
            Get-ModuleFolders | Should -Contain $serviced
            @((Get-WatchedState -ModulesOnly).Keys | Where-Object { $_.StartsWith("$serviced$([IO.Path]::DirectorySeparatorChar)", [StringComparison]::OrdinalIgnoreCase) }) | Should -BeNullOrEmpty
        }
        @(Get-ServicedModuleFolders).Count | Should -Be ([int](Test-KestrelWindows))
    }
}

Describe 'Agent guardrails' {
    BeforeAll {
        $scripts = (Resolve-Path "$PSScriptRoot\..").Path
        $scratch = Join-Path (Split-Path $scripts) "build\guard-$([guid]::NewGuid())"
        $root = Join-Path $scratch 'main'
        New-Item -ItemType Directory -Path $root | Out-Null
        git -C $root init -q
        git -C $root config core.autocrlf false
        $sample = Join-Path $root 'sample file'
        [IO.File]::WriteAllText($sample, "original`n")
        [IO.File]::WriteAllText((Join-Path $root '.gitignore'), "corpus/owner/`neval/local/`n.superpowers/`nscripts/`n")
        git -C $root add .
        git -C $root -c user.name=fixture -c user.email=test@example.org commit -qm fixture
        $bin = Join-Path $root 'scripts'
        New-Item -ItemType Directory -Path $bin | Out-Null
        Copy-Item -LiteralPath "$scripts\lib" -Destination (Join-Path $bin 'lib') -Recurse -Force
        . "$PSScriptRoot\ScriptLibrary.ps1"
        Use-TestLockNames -Folder (Join-Path $bin 'lib')
        Get-ChildItem -LiteralPath $scripts -Filter '*.ps1' | Copy-Item -Destination $bin
        Copy-Item -LiteralPath "$scripts\PSScriptAnalyzerSettings.psd1" -Destination $bin
        $locks = Join-Path $root '.superpowers\sdd'
        $lock = Join-Path $bin 'lock.ps1'
        $proof = Join-Path $bin 'Break-OnPurpose.ps1'
        $module = Join-Path $scratch 'modules'
        New-Item -ItemType Directory -Path $module | Out-Null
        $sentinel = Join-Path $module 'fake.psm1'
        [IO.File]::WriteAllText($sentinel, 'fixture')
        $config = Join-Path $scratch '.gitconfig'
        [IO.File]::WriteAllText($config, 'fixture')
        # Each proof hashes the modules twice. Changing PSModulePath alone still includes the user's Documents
        # folders and the full check also walks the user's home. Give the copied scripts their own locations.
        Add-Content -LiteralPath "$bin\lib\Outside.ps1" -Value @'
function Get-WatchEnvironment {
    $fixture = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
    [pscustomobject]@{
        ModulePath = Join-Path $fixture 'modules'
        Documents = Join-Path $fixture 'documents'
        Programs = Join-Path $fixture 'programs'
        User = $fixture
        AppData = Join-Path $fixture 'appdata'
        Profiles = @()
    }
}
'@
        # The edit hook runs from the real checkout and must protect the fixture module too.
        $previous = $env:PSModulePath
        $env:PSModulePath = $module + [IO.Path]::PathSeparator + $previous
    }
    AfterAll {
        $env:PSModulePath = $previous
        Remove-Item -LiteralPath $scratch -Recurse -Force
    }
    It 'hashes only the fixture module for proofs and also its own configuration for the full check' {
        . "$bin\lib\Host.ps1"
        . "$bin\lib\Outside.ps1"
        $modules = Get-WatchedState -ModulesOnly
        $modules.ContainsKey($sentinel) | Should -BeTrue
        $modules.Count | Should -Be 1
        $all = Get-WatchedState
        $all.ContainsKey($sentinel) | Should -BeTrue
        $all.ContainsKey($config) | Should -BeTrue
        $all.Count | Should -Be 2
    }
    It 'takes both aliases and refuses to release another job' {
        & $lock take avd:kestrel-api37 -Job first
        { & $lock release avd:kestrel-api37 -Job second } | Should -Throw '*first*'
        (& $lock status) -join "`n" | Should -Match 'emulator.lock.*first'
        Join-Path $locks 'emulator-kestrel-api37.lock' | Should -Exist
        & $lock release avd:kestrel-api37 -Job first
        @(Get-ChildItem $locks -Filter '*.lock').Count | Should -Be 0
    }
    It 'reclaims a process lock left by a killed owner and names that owner' {
        $owner = Start-Process pwsh -ArgumentList '-NoProfile -Command "Start-Sleep -Seconds 60"' -PassThru
        $job = "process-$($owner.Id)-fixture"
        try { & $lock take gradle -Job $job } finally {
            Stop-Process -Id $owner.Id
            $owner.WaitForExit()
            $owner.Dispose()
        }
        try {
            (& $lock take gradle -Job next 3>&1) -join ' ' | Should -Match $job
            (& $lock status) -join ' ' | Should -Match 'gradle.lock: next'
        } finally {
            if ((& $lock status) -match 'gradle.lock: next') { & $lock release gradle -Job next }
            else { & $lock release gradle -Job $job }
        }
    }
    It 'waits for a live job to release its lock before taking it' {
        $job = "process-$PID-live"
        & $lock take gradle -Job $job
        $release = Join-Path $scratch 'release.ps1'
        Set-Content -LiteralPath $release -Value "Start-Sleep -Milliseconds 400; & '$lock' release gradle -Job '$job'"
        $child = Start-Process pwsh -ArgumentList "-NoProfile -File `"$release`"" -PassThru
        try {
            & $lock take gradle -Job waiter
            $child.WaitForExit()
            $child.ExitCode | Should -Be 0
            & $lock release gradle -Job waiter
        } finally { $child.WaitForExit(); $child.Dispose() }
    }
    It 'propagates the job to a child command and releases after a nonzero exit' {
        $command = Join-Path $scratch 'command.ps1'
        Set-Content -LiteralPath $command -Value 'param($Value); "$Value $env:KESTREL_JOB"; exit 17'
        & $lock with gradle -Job nested -- $command 'two words' | Should -Be 'two words nested'
        $LASTEXITCODE | Should -Be 17
        Join-Path $locks 'gradle.lock' | Should -Not -Exist
    }
    It 'forwards a literal separator and command arguments from a native shell' {
        $ErrorActionPreference = 'Continue'
        $output = & pwsh -NoProfile -File $lock with gradle -Job native -- git --version 2>&1
        $output -join ' ' | Should -Match 'git version'
        $LASTEXITCODE | Should -Be 0
    }
    It 'keeps an explicit same-job lock across a nested command' {
        & $lock take a71 -Job caller
        & $lock with a71 -Job caller -- git --version | Out-Null
        Join-Path $locks 'a71.lock' | Should -Exist
        & $lock release a71 -Job caller
    }
    It 'copies ignored inputs without printing their contents' {
        $target = Join-Path $scratch 'new tree'
        $files = 'corpus\owner\a71-config.json', 'eval\local\pcapdroid-keys.json', 'eval\local\sub\extra'
        foreach ($file in $files) {
            New-Item -Path (Join-Path $root $file) -ItemType File -Force -Value 'fixture-only' | Out-Null
        }
        (& "$bin\new-worktree.ps1" -Branch fixture -Path $target -From HEAD *>&1) -join '' | Should -Not -Match 'fixture-only'
        foreach ($file in $files) { Get-Content -LiteralPath (Join-Path $target $file) | Should -Be 'fixture-only' }
        git -C $target status --short | Should -BeNullOrEmpty
    }
    It 'never copies a run''s recovery records, which hold the owner''s alarms and belong to the worktree that ran it' {
        $target = Join-Path $scratch 'tree without records'
        foreach ($file in 'eval\local\recovery\run-1.json', 'eval\local\recovery\run-1-2.pending', 'eval\local\recovery\create.lock') {
            New-Item -Path (Join-Path $root $file) -ItemType File -Force -Value 'fixture-only' | Out-Null
        }
        & "$bin\new-worktree.ps1" -Branch fixture-records -Path $target -From HEAD *>&1 | Out-Null
        Test-Path -LiteralPath (Join-Path $target 'eval\local\recovery') | Should -BeFalse
    }
    It 'refuses missing inputs before the watchdog starts' {
        $ErrorActionPreference = 'Continue'
        Add-Content -LiteralPath "$bin\lib\Watchdog.ps1" -Value 'function Invoke-WatchedRun { throw "reached watchdog" }'
        Remove-Item -LiteralPath "$root\corpus\owner\a71-config.json", "$root\eval\local\pcapdroid-keys.json" -ErrorAction SilentlyContinue
        foreach ($case in @(
            @{ Command = @('suite', '--live'); File = 'a71-config.json' }
            @{ Command = @('run', '--task', 'email-self'); File = 'a71-config.json' }
            @{ Command = @('suite', '--egress'); File = 'pcapdroid-keys.json' }
            @{ Command = @('egress-setup'); File = 'pcapdroid-keys.json' }
        )) {
            $arguments = $case.Command
            $output = (& pwsh -NoProfile -File "$bin\eval.ps1" @arguments --device guard-fixture 2>&1) -join ' '
            $output | Should -Match ([regex]::Escape($case.File))
            $LASTEXITCODE | Should -Not -Be 0
        }
    }
    It 'lets a dry multi-turn suite reach the watchdog without owner configuration' {
        $ErrorActionPreference = 'Continue'
        Add-Content -LiteralPath "$bin\lib\Watchdog.ps1" -Value 'function Invoke-WatchedRun { throw "reached watchdog" }'
        $output = (& pwsh -NoProfile -File "$bin\eval.ps1" suite --multi-turn --device guard-fixture 2>&1) -join ' '
        $output | Should -Match 'reached watchdog'
    }
    It 'restores the exact working bytes even when Git would normalize them' {
        git -C $root config core.autocrlf true
        try {
            [IO.File]::WriteAllText($sample, "not normalized`n")
            & $proof -Path $sample -Script { param($File) [IO.File]::WriteAllText($File, 'broken') } -Test { throw 'red' }
            [IO.File]::ReadAllText($sample) | Should -BeExactly "not normalized`n"
        } finally {
            git -C $root config core.autocrlf false
            git -C $root restore -- 'sample file'
        }
    }
    It 'restores unstaged bytes separately from the index after a failing command' {
        [IO.File]::WriteAllText($sample, "staged`n")
        git -C $root add -- 'sample file'
        [IO.File]::WriteAllText($sample, "working`n")
        & $proof -Path $sample -Script { param($File) [IO.File]::WriteAllText($File, 'broken') } -Test {
            if ([IO.File]::ReadAllText($sample) -eq 'broken') { throw 'red' }
        }
        [IO.File]::ReadAllText($sample) | Should -BeExactly "working`n"
        git -C $root show ':sample file' | Should -Be 'staged'
        git -C $root restore --staged --worktree -- 'sample file'
    }
    It 'rejects an unexpected pass and an outside path' {
        { & $proof -Path $sample -Script { param($File) [IO.File]::WriteAllText($File, 'broken') } -Test { $true } } | Should -Throw '*passed*'
        [IO.File]::ReadAllText($sample) | Should -BeExactly "original`n"
        { & $proof -Path $sentinel -Script { throw 'ran' } -Test { throw 'red' } } | Should -Throw '*outside*'
    }
    It 'detects changes under a module directory even when the test failed' {
        { & $proof -Path $sample -Script { param($File) [IO.File]::WriteAllText($File, 'broken') } -Test {
            [IO.File]::WriteAllText($sentinel, 'change')
            throw 'red'
        } } | Should -Throw '*fake.psm1*'
    }
    It 'reports ignored inputs changed by the proof' {
        { & $proof -Path $sample -Script { param($File) [IO.File]::WriteAllText($File, 'broken') } -Test {
            foreach ($name in 'corpus/owner/proof.txt','eval/local/proof.txt') {
                New-Item -ItemType File -Path (Join-Path $root $name) -Force -Value 'changed' | Out-Null
            }
            throw 'red'
        } } | Should -Throw '*proof.txt*'
    }
    It 'keeps the recovery path when both restoration and comparison fail' {
        try {
            { & $proof -Path $sample -Script { param($File) [IO.File]::WriteAllText($File, 'broken') } -Test {
                Remove-Item -LiteralPath $sample
                New-Item -ItemType Directory -Path $sample | Out-Null
                New-Item -ItemType File -Path (Join-Path $sample 'keep') | Out-Null
                throw 'red'
            } } | Should -Throw '*Recovery repository:*proof-*'
        } finally {
            if (Test-Path -LiteralPath $sample -PathType Container) { Remove-Item -LiteralPath $sample -Recurse -Force }
            git -C $root restore -- 'sample file'
            Get-ChildItem -Path "$root\build\proof-*" -ErrorAction SilentlyContinue | Remove-Item -Recurse -Force
        }
    }
    It 'reports changed configuration and a dirty main tree without refreshing the baseline' {
        $check = Join-Path $bin 'after-agent-check.ps1'
        & $check -Accept
        Join-Path $locks 'outside-baseline.json' | Should -Exist
        [IO.File]::WriteAllText($sentinel, 'different')
        { & $check } | Should -Throw '*fake.psm1*'
        { & $check } | Should -Throw '*fake.psm1*'
        git -C $root status --short | Should -BeNullOrEmpty
        [IO.File]::WriteAllText($sample, "dirty`n")
        { & $check -Accept } | Should -Throw '*sample file*'
        git -C $root restore -- 'sample file'
    }
    It 'installs the common hook and checks a linked checkout using only staged attributes' {
        $linked = Join-Path $scratch 'hook-linked'
        Copy-Item -LiteralPath (Join-Path (Split-Path $scripts) '.githooks') -Destination (Join-Path $root '.githooks') -Recurse
        git -C $root worktree add -q --detach $linked
        try {
            Copy-Item -LiteralPath $bin -Destination (Join-Path $linked 'scripts') -Recurse
            & "$linked\scripts\install-hooks.ps1" | Out-Null
            [IO.Path]::GetFullPath((git -C $linked config core.hooksPath)) | Should -Be (Join-Path $root '.githooks')
            [IO.File]::WriteAllText((Join-Path $linked '.gitattributes'), "* text eol=lf`n")
            git -C $linked add -- .gitattributes
            [IO.File]::WriteAllText((Join-Path $linked '.gitattributes'), "* text eol=crlf`n")
            $ErrorActionPreference = 'Continue'
            $output = git -C $linked hook run pre-commit 2>&1
            $LASTEXITCODE | Should -Be 0 -Because ($output -join ' ')
        } finally {
            git -C $root config --unset core.hooksPath
            Remove-Item -LiteralPath (Join-Path $root '.githooks') -Recurse -Force
        }
    }
    It 'checks the last file even with over 500 long staged names' {
        $many = Join-Path $root 'many'
        New-Item -ItemType Directory -Path $many | Out-Null
        try {
            foreach ($n in 1000..1550) {
                $file = Join-Path $many ("$n-" + ('long' * 18) + '.txt')
                [IO.File]::WriteAllText($file, "ok`n")
            }
            [IO.File]::WriteAllText($file, 'missing newline')
            git -C $root add -- many
            $ErrorActionPreference = 'Continue'
            $output = & pwsh -NoProfile -File "$bin\pre-commit.ps1" 2>&1
            $output -join ' ' | Should -Match '1550-long'
        } finally {
            git -C $root restore --staged -- many
            Remove-Item -LiteralPath $many -Recurse -Force
        }
    }
    It 'checks the index, not later edits, and runs ktlint once per affected module' {
        $hook = Join-Path $bin 'pre-commit.ps1'
        function Invoke-HookFixture {
            $ErrorActionPreference = 'Continue'
            $lines = @(& pwsh -NoProfile -File $hook 2>&1)
            if ($LASTEXITCODE) { throw ($lines -join ' ') }
            $lines
        }
        [IO.File]::WriteAllText($sample, 'missing newline')
        git -C $root add -- 'sample file'
        [IO.File]::WriteAllText($sample, "working`n")
        { Invoke-HookFixture } | Should -Throw '*line break*'
        git -C $root add -- 'sample file'
        [IO.File]::WriteAllText($sample, 'unstaged')
        $ps = Join-Path $root 'bad.ps1'
        # Check that the analyzer sees the staged syntax error. A PowerShell 7 script needs no Windows
        # compatibility profile, which otherwise loads in both fresh hook processes.
        [IO.File]::WriteAllText($ps, "#Requires -Version 7`nreturn (1 ?? )`n")
        git -C $root add -- bad.ps1
        [IO.File]::WriteAllText($ps, "#Requires -Version 7`nreturn (1 ?? 2)`n")
        { Invoke-HookFixture } | Should -Throw '*bad.ps1*'
        git -C $root add -- bad.ps1
        foreach ($file in 'core/base/build.gradle.kts','core/base/src/a.kt','core/base/src/b.kt','build-logic/src/test.kt') {
            New-Item -Path (Join-Path $root $file) -ItemType File -Force -Value "test`n" | Out-Null
        }
        git -C $root add -- core build-logic
        Set-Content -LiteralPath "$bin\gradle.ps1" -Value '$args -join " "; exit 0'
        $result = (Invoke-HookFixture) -join ' '
        ([regex]::Matches($result, ':core:base:ktlintCheck')).Count | Should -Be 1
        $result | Should -Match '(^| ):ktlintCheck'
    }
    It 'allows controller records and linked worktrees but protects tracked main files' {
        $linked = Join-Path $scratch 'controlled'
        git -C $root worktree add -q --detach $linked
        foreach ($case in @(
            @{ Path = (Join-Path $linked 'sample file'); Deny = $false }
            @{ Path = (Join-Path $HOME '.copilot/session-state/fixture/notes'); Deny = $false }
            @{ Path = $sample; Deny = $true }
            @{ Path = (Join-Path $locks 'record'); Deny = $false }
            @{ Path = (Join-Path $scratch 'not-registered/record'); Deny = $true }
        )) {
            $json = @{ cwd = $root; toolName = 'edit'; toolArgs = @{ path = $case.Path } } | ConvertTo-Json -Compress
            $decision = $json | & pwsh -NoProfile -File "$bin\copilot-edit.ps1" | ConvertFrom-Json
            ($decision.permissionDecision -eq 'deny') | Should -Be $case.Deny -Because "$($case.Path): $($decision.permissionDecisionReason)"
        }
    }
    # CI of 2026-12-24: Windows PowerShell 5.1 on the runner sent the request with a byte order mark, which is no JSON.
    It 'reads a request that starts with a byte order mark' {
        $tree = Split-Path $scripts
        $json = @{ cwd = $tree; toolName = 'edit'; toolArgs = @{ path = (Join-Path $tree 'valid.txt') } } | ConvertTo-Json -Compress
        $request = Join-Path $TestDrive 'request.json'
        [IO.File]::WriteAllBytes($request, [byte[]](0xEF, 0xBB, 0xBF) + [Text.Encoding]::UTF8.GetBytes($json))
        # The bytes go to the hook as they are, through the system shell's redirection, never through a shell's encoding.
        $hook = Join-Path $scripts 'copilot-edit.ps1'
        $answer = if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) { cmd /c "pwsh -NoProfile -File `"$hook`" < `"$request`"" } else { sh -c "pwsh -NoProfile -File '$hook' < '$request'" }
        $decision = $answer | ConvertFrom-Json
        $decision.permissionDecision | Should -Not -Be 'deny' -Because $decision.permissionDecisionReason
    }
    It 'denies edits outside the repository and checks every patch path' {
        $guard = Join-Path $scripts 'copilot-edit.ps1'
        $tree = Split-Path $scripts
        foreach ($case in @(
            @{ Tool = 'edit'; Data = @{ path = (Join-Path $tree 'valid.txt') }; Deny = $false }
            @{ Tool = 'create'; Data = @{ path = (Join-Path $tree '..\other\bad.txt') }; Deny = $true }
            @{ Tool = 'create'; Data = @{ path = $sentinel }; Deny = $true }
            @{ Tool = 'apply_patch'; Data = @{ patch = "*** Update File: valid`n*** Move to: ../other" }; Deny = $true }
        )) {
            $json = @{ cwd = $tree; toolName = $case.Tool; toolArgs = ($case.Data | ConvertTo-Json -Compress) } | ConvertTo-Json -Compress
            $decision = $json | & pwsh -NoProfile -File $guard | ConvertFrom-Json
            ($decision.permissionDecision -eq 'deny') | Should -Be $case.Deny -Because "$($case.Tool): $($decision.permissionDecisionReason)"
        }
    }
}
