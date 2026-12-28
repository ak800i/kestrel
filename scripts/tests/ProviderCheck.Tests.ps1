# Tests of the helpers in scripts\provider-check.ps1. The script needs a device, so the tests load only its helper
# functions from the script's syntax tree, and run the script only where it refuses its arguments before any device. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in
# PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $tokens = $null
    $errors = $null
    $tree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../provider-check.ps1'), [ref]$tokens, [ref]$errors)
    $helpers = @('Get-LivePlan', 'ConvertFrom-LiveAnswer', 'Test-LivePassed', 'Test-ModelMissing', 'Format-LiveLine', 'Get-LiveTimeout')
    $functions = $tree.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in $helpers
        }, $true)
    foreach ($function in $functions) { . ([scriptblock]::Create($function.Extent.Text)) }
}

Describe 'The helpers of the live cases of sub-project 4' {
    It 'parses the script, and finds every helper' {
        $errors | Should -BeNullOrEmpty
        @($functions).Count | Should -Be $helpers.Count
    }

    It 'plans each model''s cases, JSON actions with the lightweight model only, and the allowance last' {
        $plan = @(Get-LivePlan -Case '' -Model '')

        $plan.Count | Should -Be 14
        $plan[0].Case | Should -Be 'text'
        $plan[0].Models | Should -Be @('GPT-6 Luna', 'Claude Haiku 5.5')
        @($plan | Where-Object { $_.Case -eq 'json' }).Count | Should -Be 1
        ($plan | Where-Object { $_.Case -eq 'image' } | Select-Object -Last 1).Models | Should -Be @('Gemini 3.8 Flash', 'Gemini 4 Hydrogen')
        $plan[-1].Case | Should -Be 'allowance'
        $single = @(Get-LivePlan -Case 'tool' -Model 'Claude Haiku 5.5')
        $single.Count | Should -Be 1
        $single[0].Models | Should -Be @('Claude Haiku 5.5')
    }

    It 'refuses -Model without -Case, and a case without its model, before it touches a device' {
        { Get-LivePlan -Case '' -Model 'GPT-6 Luna' } | Should -Throw '-Model needs -Case*'
        { Get-LivePlan -Case 'text' -Model '' } | Should -Throw '-Case text needs -Model*'
        @(Get-LivePlan -Case 'allowance' -Model '').Count | Should -Be 1
    }

    It 'reads an answer and passes it only when it matched with a known price' {
        $answer = ConvertFrom-LiveAnswer 'case=tool outcome=ok matched=true style=ANTHROPIC input=210 output=12 estimated=false credits=0.110 priceKnown=true millis=2310'

        $answer['style'] | Should -Be 'ANTHROPIC'
        Test-LivePassed $answer | Should -BeTrue
        Test-LivePassed (ConvertFrom-LiveAnswer 'case=tool outcome=ok matched=false priceKnown=true') | Should -BeFalse
        Test-LivePassed (ConvertFrom-LiveAnswer 'case=text outcome=ok matched=true priceKnown=false') | Should -BeFalse
        Test-LivePassed (ConvertFrom-LiveAnswer 'case=allowance outcome=ok quotas=2 premium=70 chat=100 millis=410') | Should -BeTrue
        { ConvertFrom-LiveAnswer 'running' } | Should -Throw 'Not an answer of provider-live*'
    }

    It 'runs exactly one catalogue-only case with no model or generation cases' {
        . "$PSScriptRoot/../lib/HookCall.ps1"
        { Assert-ProviderLiveCase 'catalogue' } | Should -Not -Throw
        $plan = @(Get-LivePlan -Case 'catalogue' -Model '')
        $plan.Case | Should -Be 'catalogue'
        $plan[0].Models | Should -BeNullOrEmpty
        @(Get-LivePlan -Case '' -Model '').Case | Should -Not -Contain 'catalogue'
    }

    It 'runs the search without a model, and leaves it out of the whole plan' {
        @(Get-LivePlan -Case 'search' -Model '').Case | Should -Be 'search'
        @(Get-LivePlan -Case '' -Model '').Case | Should -Not -Contain 'search'
    }

    It 'tries the next model only when the subscription does not offer one, and writes one line per case' {
        Test-ModelMissing (ConvertFrom-LiveAnswer 'case=text outcome=failed error=the-subscription-does-not-offer-this-model') | Should -BeTrue
        Test-ModelMissing (ConvertFrom-LiveAnswer 'case=text outcome=failed error=Timeout') | Should -BeFalse

        Format-LiveLine -Case 'text' -Model 'GPT-6 Luna' -Answer (ConvertFrom-LiveAnswer 'case=text outcome=ok matched=true millis=900') |
            Should -BeExactly 'text (GPT-6 Luna): ok matched=true millis=900'
        Format-LiveLine -Case 'allowance' -Model '' -Answer (ConvertFrom-LiveAnswer 'case=allowance outcome=failed error=Unreachable') |
            Should -BeExactly 'allowance: failed error=Unreachable'
        $skipped = ConvertFrom-LiveAnswer 'case=allowance outcome=skipped standin=on'
        Test-LivePassed $skipped | Should -BeTrue
        Format-LiveLine -Case 'allowance' -Model '' -Answer $skipped | Should -BeExactly 'allowance: skipped standin=on'
    }

    It 'passes only the stand-in''s answers when the stand-in is required, as in the dry run' {
        $real = ConvertFrom-LiveAnswer 'case=text outcome=ok matched=true priceKnown=true millis=900'
        $standIn = ConvertFrom-LiveAnswer 'case=text outcome=ok matched=true priceKnown=true millis=40 standin=on'

        Test-LivePassed $real -StandIn | Should -BeFalse
        Test-LivePassed $standIn -StandIn | Should -BeTrue
        Test-LivePassed (ConvertFrom-LiveAnswer 'case=allowance outcome=skipped standin=on') -StandIn | Should -BeTrue
        Test-LivePassed (ConvertFrom-LiveAnswer 'case=allowance outcome=ok quotas=2 millis=410') -StandIn | Should -BeFalse
        Format-LiveLine -Case 'text' -Model 'GPT-6 Luna' -Answer $real -StandIn | Should -BeExactly 'text (GPT-6 Luna): failed matched=true priceKnown=true millis=900'
    }

    It 'runs the agent''s case only with its model, prints its pairs, fails when the request as built failed, and waits longer for it' {
        { Get-LivePlan -Case 'agent' -Model '' } | Should -Throw '-Case agent needs -Model*'
        @(Get-LivePlan -Case 'agent' -Model 'Claude Opus 5.5')[0].Models | Should -Be @('Claude Opus 5.5')
        @(Get-LivePlan -Case '' -Model '').Case | Should -Not -Contain 'agent'

        $refused = ConvertFrom-LiveAnswer 'case=agent outcome=ok asBuilt=bad-request asBuilt.type=invalid_request_error asBuilt.param=tool_choice toolChoiceAuto=ok credits=0.250 millis=9000'
        Test-LivePassed $refused | Should -BeFalse
        Format-LiveLine -Case 'agent' -Model 'Claude Opus 5.5' -Answer $refused |
            Should -BeExactly 'agent (Claude Opus 5.5): failed asBuilt=bad-request asBuilt.type=invalid_request_error asBuilt.param=tool_choice toolChoiceAuto=ok credits=0.250 millis=9000'
        Test-LivePassed (ConvertFrom-LiveAnswer 'case=agent outcome=ok asBuilt=ok toolChoiceAuto=bad-request credits=0.500 millis=9000') | Should -BeTrue
        $standIn = ConvertFrom-LiveAnswer 'case=agent outcome=ok asBuilt=ok noAnthropicMarks=ok credits=0.000 millis=40 standin=on'
        Test-LivePassed $standIn -StandIn | Should -BeTrue

        Get-LiveTimeout -Case 'agent' -TimeoutSeconds 0 | Should -Be 900
        Get-LiveTimeout -Case 'text' -TimeoutSeconds 0 | Should -Be 240
        Get-LiveTimeout -Case 'agent' -TimeoutSeconds 60 | Should -Be 60
    }
}

Describe 'provider-check.ps1' {
    It 'refuses a -Case that is not one of provider-live''s cases, by the scripts'' one list, before it reaches a device' {
        $script = Join-Path $PSScriptRoot '../provider-check.ps1'
        $runner = Join-Path $PSScriptRoot 'Run-TestScript.ps1'
        . "$PSScriptRoot/../lib/HookCall.ps1"
        $saved = [Environment]::GetEnvironmentVariable('KESTREL_WATCH_LOG')
        # Windows PowerShell 5.1 stops at a native program's error output under 'Stop', which the tests' runner sets.
        $ErrorActionPreference = 'Continue'
        try {
            # The script runs as the watchdog's child (scripts\lib\Watchdog.ps1), where it checks its arguments before it
            # needs the Android SDK or a device, so the test needs neither.
            $env:KESTREL_WATCH_LOG = Join-Path $TestDrive 'run.log'
            New-Item -ItemType Directory -Path "$env:KESTREL_WATCH_LOG.watch" | Out-Null

            $output = (& pwsh -NoProfile -File $runner $script -Serial no-such-device -Case speech -Model 'GPT-6 Luna' 2>&1) -join "`n"
            $exit = $LASTEXITCODE
        } finally {
            [Environment]::SetEnvironmentVariable('KESTREL_WATCH_LOG', $saved)
        }

        $exit | Should -Not -Be 0
        $output | Should -BeExactly "-Case speech is not a case of provider-live; give one of $($ProviderLiveCases -join ', ')."
    }
}
