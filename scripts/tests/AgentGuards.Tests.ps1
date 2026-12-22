[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares variables between its blocks.')]
param()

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
        Get-ChildItem -LiteralPath $scripts -Filter '*.ps1' | Copy-Item -Destination $bin
        Copy-Item -LiteralPath "$scripts\PSScriptAnalyzerSettings.psd1" -Destination $bin
        $locks = Join-Path $root '.superpowers\sdd'
        $lock = Join-Path $bin 'lock.ps1'
        $proof = Join-Path $bin 'Break-OnPurpose.ps1'
        $module = Join-Path $scratch 'modules'
        New-Item -ItemType Directory -Path $module | Out-Null
        $sentinel = Join-Path $module 'fake.psm1'
        $previous = $env:PSModulePath
        $env:PSModulePath = $module + [IO.Path]::PathSeparator + $previous
    }
    AfterAll {
        $env:PSModulePath = $previous
        Remove-Item -LiteralPath $scratch -Recurse -Force
    }
    It 'takes both aliases and refuses to release another job' {
        & $lock take avd:kestrel-api37 -Job first
        { & $lock release avd:kestrel-api37 -Job second } | Should -Throw '*first*'
        (& $lock status) -join "`n" | Should -Match 'emulator.lock.*first'
        Join-Path $locks 'emulator-kestrel-api37.lock' | Should -Exist
        & $lock release avd:kestrel-api37 -Job first
        @(Get-ChildItem $locks -Filter '*.lock').Count | Should -Be 0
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
            & "$bin\install-hooks.ps1" | Out-Null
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
        [IO.File]::WriteAllText($ps, "if (`n")
        git -C $root add -- bad.ps1
        [IO.File]::WriteAllText($ps, "return`n")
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
    It 'denies edits outside the launch worktree and checks every patch path' {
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
            ($decision.permissionDecision -eq 'deny') | Should -Be $case.Deny
        }
    }
}
