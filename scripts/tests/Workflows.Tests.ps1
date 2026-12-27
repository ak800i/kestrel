# Tests of the workflows' calls of the scripts, read as text: what a workflow passes to a script must be what the script
# takes, which a run in CI would show otherwise, after the setup of its job. A call is checked by the script's own rules
# (scripts\lib\DeviceGuard.ps1), not by a copy of them. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1
# and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $repository = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
    . (Join-Path $repository 'scripts/lib/DeviceGuard.ps1')

    # The commands in the workflow and action files of the repository, one for each line that no backtick or backslash
    # continues, with the lines that one continues joined to it, as the file's name and the command's text.
    function Get-WorkflowCommands {
        foreach ($file in Get-ChildItem -LiteralPath (Join-Path $repository '.github') -Recurse -File -Filter '*.yml') {
            $command = ''
            foreach ($line in [IO.File]::ReadAllLines($file.FullName)) {
                $text = $line.Trim()
                if ($text.EndsWith('`') -or $text.EndsWith('\')) {
                    $command += $text.Substring(0, $text.Length - 1) + ' '
                    continue
                }
                [pscustomobject]@{ File = $file.FullName.Substring($repository.Length + 1); Command = $command + $text }
                $command = ''
            }
        }
    }

    # The arguments that the command gives scripts\gradle.ps1: the words after its name, up to the end of the command or the
    # next shell operator.
    function Get-GradleScriptArguments([string]$Command) {
        $call = [regex]::Match($Command, 'scripts[/\\]gradle\.ps1(?<arguments>[^;|&]*)')
        @($call.Groups['arguments'].Value -split '\s+' | Where-Object { $_ } | ForEach-Object { $_.Trim('''"') })
    }
}

Describe 'The workflows' {
    # CI's build job, 2026-12-12: the workflows gave gradle.ps1 --console=plain, which it passes itself, and Gradle refused
    # the build with "Multiple arguments were provided for command-line option '--console'" before any compiling.
    It 'call gradle.ps1 only with arguments that it takes, and none of its own console option' {
        $calls = @(Get-WorkflowCommands | Where-Object { $_.Command -match 'scripts[/\\]gradle\.ps1' })

        $calls | Should -Not -BeNullOrEmpty
        $refused = foreach ($call in $calls) {
            $arguments = Get-GradleScriptArguments $call.Command
            try {
                Assert-NoGradleConsoleArgument -Arguments $arguments
                Assert-GradleBuildArguments -Arguments $arguments
            } catch {
                "$($call.File): $($call.Command) -> $($_.Exception.Message)"
            }
        }
        @($refused) | Should -BeNullOrEmpty
    }

    It 'split the whole Gradle gate over the build job''s parts, each task that one part leaves out being another''s' {
        $workflow = Get-Content -Raw -LiteralPath (Join-Path $repository '.github/workflows/ci.yml')
        $parts = @([regex]::Matches($workflow, "(?m)^\s+tasks: '(?<tasks>[^']+)'\s*$") | ForEach-Object { $_.Groups['tasks'].Value })
        $standards = Get-Content -Raw -LiteralPath (Join-Path $repository 'CODING_STANDARDS.md')
        $gate = [regex]::Match($standards, 'The whole gate is `scripts\\gradle\.ps1 (?<tasks>[^`]+)`').Groups['tasks'].Value

        $gate | Should -Not -BeNullOrEmpty
        $workflow | Should -Match 'scripts/gradle\.ps1 \$\{\{ matrix\.tasks \}\}'
        $parts[0] | Should -BeLike "$gate -x *"
        $run = @($parts | ForEach-Object { ($_ -replace '-x \S+', '').Trim() -split '\s+' })
        $left = @($parts | ForEach-Object { [regex]::Matches($_, '-x (\S+)') } | ForEach-Object { $_.Groups[1].Value })
        @($left | Where-Object { $run -cnotcontains $_ }) | Should -BeNullOrEmpty
    }

    # A matrix that names two of three shards would drop a third of the tests, and every job would still pass.
    It 'run every shard of the script tests in each of their three shells' {
        $workflow = Get-Content -Raw -LiteralPath (Join-Path $repository '.github/workflows/ci.yml')
        $job = [regex]::Match($workflow, '(?ms)^  scripts:\s*$.*?(?=^  [\w-]+:\s*$|\z)').Value

        $job | Should -Match 'test-scripts\.ps1 -Shell \$\{\{ matrix\.shell \}\} -Shard \$\{\{ matrix\.shard \}\}'
        $rows = @([regex]::Matches($job, '- \{ os: (?<os>[\w.-]+), shell: (?<shell>\w+), shard: (?<shard>[\d/]+) \}') |
                ForEach-Object { [pscustomobject]@{ Shell = "$($_.Groups['os'].Value) $($_.Groups['shell'].Value)"; Shard = $_.Groups['shard'].Value } })
        $shells = @($rows | Group-Object Shell)
        @($shells | ForEach-Object { $_.Name } | Sort-Object) | Should -Be @('ubuntu-24.04 pwsh', 'windows-2025 powershell', 'windows-2025 pwsh')
        foreach ($shell in $shells) {
            @($shell.Group | ForEach-Object { $_.Shard }) | Should -Be @(1..$shell.Count | ForEach-Object { "$_/$($shell.Count)" }) -Because $shell.Name
        }
        $job | Should -Not -Match '\bexclude:'
    }

    # The build has one JDK, which gradle/gradle-daemon-jvm.properties defines and Gradle provisions in every environment
    # (docs/building.md, "The JDK"); until 2026-12-12 CI set up a Temurin 21 of its own beside it.
    It 'set up no JDK of their own' {
        $setups = @(Get-WorkflowCommands | Where-Object { $_.Command -match '\bactions/setup-java\b' } |
            ForEach-Object { "$($_.File): $($_.Command)" })

        $setups | Should -BeNullOrEmpty
    }

    # Until 2026-12-12 CI's sdkmanager, the license step of android-actions/setup-android, release.yml's apksigner and
    # Gradle's client ran on the runner's own Java 17, beside the build's JDK.
    It 'run every Java tool and Gradle on the build''s JDK, which they set up before the first one' {
        $actions = Join-Path $repository '.github/actions'
        # The local actions that give their job the build's JDK: setup-jdk, and the actions that use it.
        $providers = @('setup-jdk') + @(Get-ChildItem -LiteralPath $actions -Directory | Where-Object {
                (Get-Content -Raw -LiteralPath (Join-Path $_.FullName 'action.yml')) -match 'uses:\s*\./\.github/actions/setup-jdk\b'
            } | ForEach-Object { $_.Name })
        $javaTool = '\b(sdkmanager|avdmanager|apksigner|keytool|gradlew)\b|scripts[/\\]gradle\.ps1|android-actions/setup-android\b'

        $early = foreach ($file in Get-ChildItem -LiteralPath (Join-Path $repository '.github') -Recurse -File -Filter '*.yml') {
            $name = $file.FullName.Substring($repository.Length + 1)
            $job = ''
            $ready = $false
            $inJobs = $false
            foreach ($line in [IO.File]::ReadAllLines($file.FullName)) {
                $text = $line.Trim()
                if ($line -match '^jobs:\s*$') { $inJobs = $true; continue }
                # A workflow's job starts with its name, indented by two spaces under jobs:; an action is one job.
                if ($inJobs -and $line -match '^  (?<job>[\w-]+):\s*$') { $job = $Matches.job; $ready = $false; continue }
                if ($text.StartsWith('#') -or $text -match '^(-\s*)?(name|description):') { continue }
                $uses = [regex]::Match($text, 'uses:\s*\./\.github/actions/(?<action>[\w-]+)')
                if ($uses.Success -and $uses.Groups['action'].Value -in $providers) { $ready = $true; continue }
                if (-not $ready -and $text -match $javaTool) { "${name} ${job}: $text" }
            }
        }
        @($early) | Should -BeNullOrEmpty
    }
}
