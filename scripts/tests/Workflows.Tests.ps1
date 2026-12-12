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
}
