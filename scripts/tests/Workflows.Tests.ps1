# Tests of the workflows' calls of the scripts, read as text: what a workflow passes to a script must be what the script
# takes, which a run in CI would show otherwise, after the setup of its job. scripts\test-scripts.ps1 runs these tests in
# Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $repository = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path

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
}

Describe 'The workflows' {
    It 'call gradle.ps1 without --console, which it passes to Gradle itself, and Gradle refuses a second one' {
        $calls = @(Get-WorkflowCommands | Where-Object { $_.Command -match 'scripts[/\\]gradle\.ps1' })

        $calls | Should -Not -BeNullOrEmpty
        @($calls | Where-Object { $_.Command -match '(^|\s)--?console\b' } | ForEach-Object { "$($_.File): $($_.Command)" }) | Should -BeNullOrEmpty
    }
}
