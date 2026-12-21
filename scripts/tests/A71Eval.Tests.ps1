# Tests of scripts\a71-eval.ps1, the A71's evaluation commands between two complete alarm inventories (plan 9C, Task 16).
# The tests load the script's functions from its syntax tree. scripts\test-scripts.ps1 runs these tests in Windows
# PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $tokens = $null
    $errors = $null
    $tree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../a71-eval.ps1'), [ref]$tokens, [ref]$errors)
    foreach ($function in $tree.FindAll({ param($Node) $Node -is [System.Management.Automation.Language.FunctionDefinitionAst] }, $true)) {
        . ([scriptblock]::Create($function.Extent.Text))
    }
    $Serial = 'R58N66RVD7Z'
}

Describe 'The A71''s evaluation commands' {
    It 'refuses a command that it does not run, or another device, before it reads the phone' {
        foreach ($arguments in @(
                @('compare', 'eval-results\x'),
                @('clock-alarms', 'count', '--device', $Serial),
                @('suite', '--device', 'emulator-5554'),
                @('suite', '--live'),
                @('suite', '--device', $Serial, '--device', $Serial))) {
            { Assert-A71EvalArguments -Serial $Serial -Arguments $arguments } | Should -Throw
        }
        Assert-A71EvalArguments -Serial $Serial -Arguments @('rehearse', '--device', $Serial, '--tasks', 'meetings-alarms')
    }

    It 'runs the command between two inventories and gives its exit code, also a failure' {
        foreach ($exit in 0, 7) {
            $script:commands = [System.Collections.Generic.List[string]]::new()
            $evaluate = {
                $script:commands.Add($args -join ' ')
                if ($args[0] -eq 'suite') { return $exit }
                0
            }
            Invoke-A71Evaluation -Serial $Serial -Arguments @('suite', '--device', $Serial, '--live') -Evaluate $evaluate | Should -Be $exit
            $script:commands | Should -Be @("clock-alarms count --device $Serial", "suite --device $Serial --live", "clock-alarms count --device $Serial")
        }
    }

    It 'does not start the command after an incomplete inventory, and fails after one at the end, also when the command threw' {
        $script:commands = [System.Collections.Generic.List[string]]::new()
        $evaluate = { $script:commands.Add($args -join ' '); 2 }
        { Invoke-A71Evaluation -Serial $Serial -Arguments @('rehearse', '--device', $Serial) -Evaluate $evaluate } | Should -Throw '*did not start*'
        $script:commands | Should -Be @("clock-alarms count --device $Serial")

        $script:commands.Clear()
        $evaluate = {
            $script:commands.Add($args -join ' ')
            if ($args[0] -eq 'rehearse') { throw 'Synthetic stop' }
            if ($script:commands.Count -gt 1) { return 2 }
            0
        }
        { Invoke-A71Evaluation -Serial $Serial -Arguments @('rehearse', '--device', $Serial) -Evaluate $evaluate } | Should -Throw '*final alarm inventory*'
        $script:commands[-1] | Should -Be "clock-alarms count --device $Serial"
    }

    It 'runs a live command with Kestrel listening for the evaluation, and a dry one without that frame' {
        function Use-KestrelForEval([string]$Serial, [scriptblock]$Block) { }
        Mock Use-KestrelForEval { "framed:$(& $Block)" }
        Invoke-A71Live -Serial $Serial -Arguments @('suite', '--device', $Serial, '--live') -Body { 'ran' } | Should -Be 'framed:ran'
        Should -Invoke Use-KestrelForEval -Times 1 -Exactly -ParameterFilter { $Serial -eq 'R58N66RVD7Z' }
        Invoke-A71Live -Serial $Serial -Arguments @('suite', '--device', $Serial) -Body { 'ran' } | Should -Be 'ran'
        Should -Invoke Use-KestrelForEval -Times 1 -Exactly
    }
}
