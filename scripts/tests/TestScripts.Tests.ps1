# Tests of the choice of runs in scripts\test-scripts.ps1, which CI's script jobs use to run each shell's part on a runner
# of its own. The tests load only Get-ScriptCheckRun from the script's syntax tree, because the script itself runs the
# whole suite. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot/../lib/Host.ps1"
    $tokens = $null
    $errors = $null
    $tree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../test-scripts.ps1'), [ref]$tokens, [ref]$errors)
    $function = $tree.Find({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Get-ScriptCheckRun'
        }, $true)
    . ([scriptblock]::Create($function.Extent.Text))
    function Format-Run($runs) { @($runs | ForEach-Object { "$($_.Part) in $($_.Shell)" }) }
}

Describe 'Get-ScriptCheckRun' {
    It 'runs every part in its shell without a choice' {
        Format-Run (Get-ScriptCheckRun -Shell 'All' -Windows $true) | Should -Be @('Tests in powershell', 'Tests in pwsh', 'Analysis in pwsh', 'Text in pwsh')
    }

    It "runs only Windows PowerShell 5.1's tests for powershell" {
        Format-Run (Get-ScriptCheckRun -Shell 'powershell' -Windows $true) | Should -Be @('Tests in powershell')
    }

    It "runs PowerShell 7's tests, the analysis and the text check for pwsh" {
        Format-Run (Get-ScriptCheckRun -Shell 'pwsh') | Should -Be @('Tests in pwsh', 'Analysis in pwsh', 'Text in pwsh')
    }

    It 'runs the complete PowerShell 7 gate by default on Linux' {
        Format-Run (Get-ScriptCheckRun -Shell 'All' -Windows $false) | Should -Be @('Tests in pwsh', 'Analysis in pwsh', 'Text in pwsh')
    }

    It 'runs only the tests for a shard, because the other parts are not split' {
        Format-Run (Get-ScriptCheckRun -Shell 'pwsh' -TestsOnly) | Should -Be @('Tests in pwsh')
    }

    It 'refuses an explicitly requested Windows PowerShell on Linux' {
        { Get-ScriptCheckRun -Shell 'powershell' -Windows $false } | Should -Throw '*Windows PowerShell is available only on Windows*'
    }
}
