# Tests of scripts\tests\WindowsNative.ps1: the one rule by which a test is skipped because only Windows can run it, the
# check that keeps the list of these tests reviewed, and the summary that names them. The tests work on test results as
# Pester returns them and on a table of reasons of their own, so they need no Windows and no change when a reviewed count
# changes. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot/WindowsNative.ps1"

    # A test as Pester's result holds it: the test's own tags, and the tags of the block around it and of the block around
    # that one, which Pester does not copy to the test.
    function New-TestResult([string]$Name, [string]$Result = 'Passed', [string[]]$Tag = @(), [string[]]$BlockTag = @(), [string[]]$OuterTag = @()) {
        $outer = [pscustomobject]@{ Tag = $OuterTag; Parent = $null }
        [pscustomobject]@{ ExpandedPath = $Name; Result = $Result; Tag = $Tag; Block = [pscustomobject]@{ Tag = $BlockTag; Parent = $outer } }
    }

    $reasons = @(
        @{ Name = 'Wmi'; Why = 'WMI'; Tests = 3 }
        @{ Name = 'Console'; Why = 'the console'; Tests = 1 }
    )
    # The tests of the reasons above, each reason's tag in another place, and one that needs nothing.
    $listed = @(
        New-TestResult 'Wmi.on its block' -Result Skipped -BlockTag 'WindowsNative:Wmi'
        New-TestResult 'Wmi.on a block around its block' -Result Skipped -OuterTag 'WindowsNative:Wmi'
        New-TestResult 'Wmi.on itself, with a tag of no gate' -Result Skipped -Tag 'WindowsNative:Wmi', 'Slow'
        New-TestResult 'Console.on itself' -Result Skipped -Tag 'WindowsNative:Console'
        New-TestResult 'Portable.runs everywhere'
    )
}

Describe 'Get-WindowsNativeSkip' {
    It 'skips on a host that is not Windows, and tags with the reason' {
        $rule = Get-WindowsNativeSkip -Reason Wmi -Windows $false

        $rule.Skip | Should -BeTrue
        $rule.Tag | Should -BeExactly 'WindowsNative:Wmi'
    }

    It 'does not skip on Windows' {
        (Get-WindowsNativeSkip -Reason JobObject -Windows $true).Skip | Should -BeFalse
    }

    It 'refuses a reason that WindowsNative.psd1 does not name, and names the reasons that it does' {
        $thrown = { Get-WindowsNativeSkip -Reason Wmii } | Should -Throw -PassThru

        $thrown.Exception.Message | Should -BeLike "Unknown Windows-native reason 'Wmii'. scripts/tests/WindowsNative.psd1 names: *Wmi*"
    }
}

Describe 'Get-WindowsNativeReason' {
    It 'adds up the reviewed tests of the given files only, and of every file without a choice' {
        Mock Import-PowerShellDataFile { @{ Reasons = @(@{ Name = 'Wmi'; Why = 'WMI'; Tests = @{ 'A.Tests.ps1' = 5; 'B.Tests.ps1' = 1 } }) } }

        (Get-WindowsNativeReason).Tests | Should -Be 6
        (Get-WindowsNativeReason -Files '/x/B.Tests.ps1', '/x/C.Tests.ps1').Tests | Should -Be 1
        (Get-WindowsNativeReason -Files '/x/C.Tests.ps1').Tests | Should -Be 0
    }

    It 'reviews only files that exist' {
        $data = Import-PowerShellDataFile (Join-Path $PSScriptRoot 'WindowsNative.psd1')

        @($data.Reasons | ForEach-Object { $_.Tests.Keys } | Where-Object { -not (Test-Path -LiteralPath (Join-Path $PSScriptRoot $_)) }) |
            Should -BeNullOrEmpty
    }
}

Describe 'Get-WindowsNativeProblem' {
    It 'finds nothing when each reason is on as many tests as reviewed, wherever its tag is' {
        Get-WindowsNativeProblem -Test $listed -Reasons $reasons -Windows $false | Should -BeNullOrEmpty
    }

    It 'finds a reason that is on more tests than reviewed, and says so' {
        $grown = $listed + (New-TestResult 'Wmi.the new one' -Result Skipped -Tag 'WindowsNative:Wmi')

        Get-WindowsNativeProblem -Test $grown -Reasons $reasons -Windows $false | Should -BeExactly (
            "The Windows-native reason 'Wmi' is on 4 tests, and scripts/tests/WindowsNative.psd1 reviews 3. Review the change " +
            '(the summary names the tests that carry it), then set the count.')
    }

    It 'finds a reason that is on fewer tests than reviewed, so that the reviewed count never lags behind' {
        Get-WindowsNativeProblem -Test ($listed | Select-Object -First 2) -Reasons $reasons -Windows $false | Should -BeExactly @(
            "The Windows-native reason 'Wmi' is on 2 tests, and scripts/tests/WindowsNative.psd1 reviews 3. Review the change " +
            '(the summary names the tests that carry it), then set the count.'
            "The Windows-native reason 'Console' is on 0 tests, and scripts/tests/WindowsNative.psd1 reviews 1. Review the change " +
            '(the summary names the tests that carry it), then set the count.')
    }

    It 'finds a tag of a reason that WindowsNative.psd1 does not name' {
        $typo = $listed + (New-TestResult 'Wmi.mistyped' -Result Skipped -Tag 'WindowsNative:Wmii')

        Get-WindowsNativeProblem -Test $typo -Reasons $reasons -Windows $false | Should -BeExactly (
            "Wmi.mistyped carries the Windows-native reason 'Wmii', which scripts/tests/WindowsNative.psd1 does not name.")
    }

    It 'finds a test that is skipped on a host that is not Windows by no reason' {
        $unnamed = $listed + (New-TestResult 'Portable.skips itself' -Result Skipped)

        Get-WindowsNativeProblem -Test $unnamed -Reasons $reasons -Windows $false | Should -BeExactly (
            'Portable.skips itself is skipped on this host by no Windows-native reason. A test that only Windows can run takes ' +
            'its reason through Get-WindowsNativeSkip (scripts/tests/WindowsNative.ps1).')
    }

    It 'leaves a skip by no reason to Windows, where a PowerShell version can skip a test' {
        $version = $listed | ForEach-Object { New-TestResult $_.ExpandedPath -Tag $_.Tag -BlockTag $_.Block.Tag -OuterTag $_.Block.Parent.Tag }

        Get-WindowsNativeProblem -Test ($version + (New-TestResult 'Journal.needs 7.3' -Result Skipped)) -Reasons $reasons -Windows $true |
            Should -BeNullOrEmpty
    }

    It 'finds a test that needs Windows and is skipped on Windows' {
        Get-WindowsNativeProblem -Test $listed -Reasons $reasons -Windows $true | Should -BeExactly @(
            'Wmi.on its block needs Windows and is skipped on this Windows host.'
            'Wmi.on a block around its block needs Windows and is skipped on this Windows host.'
            'Wmi.on itself, with a tag of no gate needs Windows and is skipped on this Windows host.'
            'Console.on itself needs Windows and is skipped on this Windows host.')
    }
}

Describe 'Format-WindowsNativeSummary' {
    It 'counts the tests of each reason and names the skipped ones under it, on a host that is not Windows' {
        $summary = @(Format-WindowsNativeSummary -Test $listed -Reasons $reasons)

        $summary | Should -Contain '### Windows-native tests'
        $summary | Should -Contain 'Tests that only Windows can run: 4; skipped on this host: 4.'
        $summary | Should -Contain '| `Wmi` | WMI | 3 | 3 | 3 |'
        $summary | Should -Contain '| `Console` | the console | 1 | 1 | 1 |'
        $summary | Should -Contain '#### `Wmi` (3)'
        $summary | Should -Contain '- `Wmi.on a block around its block`'
        $summary | Should -Contain '#### `Console` (1)'
        $summary | Should -Contain '- `Console.on itself`'
        $summary | Should -Not -Contain '- `Portable.runs everywhere`'
    }

    It 'counts them without names on Windows, where none is skipped' {
        $ran = $listed | ForEach-Object { New-TestResult $_.ExpandedPath -Tag $_.Tag -BlockTag $_.Block.Tag -OuterTag $_.Block.Parent.Tag }
        $summary = @(Format-WindowsNativeSummary -Test $ran -Reasons $reasons)

        $summary | Should -Contain 'Tests that only Windows can run: 4; skipped on this host: 0.'
        $summary | Should -Contain '| `Wmi` | WMI | 3 | 0 | 3 |'
        @($summary | Where-Object { $_ -like '- `*' }) | Should -BeNullOrEmpty
    }

    It 'writes a name that holds backticks as a code span that they do not end' {
        $tricky = @(New-TestResult 'Wmi.reads `Win32_Process` and ``more``' -Result Skipped -Tag 'WindowsNative:Wmi')

        @(Format-WindowsNativeSummary -Test $tricky -Reasons $reasons) |
            Should -Contain '- ``` Wmi.reads `Win32_Process` and ``more`` ```'
    }
}

Describe 'test-scripts.ps1 -Part Tests' {
    BeforeAll {
        $gate = Join-Path $TestDrive 'scripts'
        $shell = (Get-Process -Id $PID).Path
        $summaryFile = Join-Path $TestDrive 'step-summary.md'
        $savedSummary = $env:GITHUB_STEP_SUMMARY

        # Runs the Tests part of a copy of the gate over a tests folder of its own, in a shell of its own, because Pester
        # does not run inside Pester. The folder holds the helper with a table of the one reason Toy, which the table
        # reviews on $Reviewed tests, and Toy.Tests.ps1: two tests that take the reason from their Describe, one that takes
        # it itself and one that needs nothing. -Failing adds a test that fails. -Shard adds Other.Tests.ps1, whose one test
        # needs nothing, and runs that shard of the two files, through the script's start of itself. Returns the exit code,
        # the output's lines and the lines that the run appended to the step summary.
        function Invoke-ToyGate([int]$Reviewed, [switch]$Failing, [string]$Shard, [switch]$Blocked) {
            Remove-Item -LiteralPath $gate, $summaryFile -Recurse -Force -ErrorAction SilentlyContinue
            New-Item -ItemType Directory -Path (Join-Path $gate 'lib'), (Join-Path $gate 'tests') | Out-Null
            Copy-Item -LiteralPath (Join-Path $PSScriptRoot '../test-scripts.ps1') -Destination $gate
            . "$PSScriptRoot/ScriptLibrary.ps1"
            Copy-ScriptLibrary -Root $TestDrive -Library 'ScriptDependencies.psd1', 'ScriptShard.ps1', 'ScriptShardDiagnostics.ps1'
            Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'WindowsNative.ps1'), (Join-Path $PSScriptRoot 'Shards.ps1') -Destination (Join-Path $gate 'tests')
            Set-Content -LiteralPath (Join-Path $gate 'tests/WindowsNative.psd1') -Value @"
@{ Reasons = @(@{ Name = 'Toy'; Why = 'a toy'; Tests = @{ 'Toy.Tests.ps1' = $Reviewed } }) }
"@
            Set-Content -LiteralPath (Join-Path $gate 'tests/Shards.psd1') -Value "@{ Seconds = @{ 'Toy.Tests.ps1' = 10 } }"
            Set-Content -LiteralPath (Join-Path $gate 'tests/Toy.Tests.ps1') -Value @'
BeforeDiscovery {
    . "$PSScriptRoot/WindowsNative.ps1"
    $WindowsToy = Get-WindowsNativeSkip -Reason Toy
}

Describe 'Toy block' @WindowsToy {
    It 'inherits the reason' { 1 | Should -Be 1 }
    It 'inherits it too' { 1 | Should -Be 1 }
}

Describe 'Toy plain' {
    It 'takes the reason itself' @WindowsToy { 1 | Should -Be 1 }
    It 'needs nothing' { [Console]::WriteLine('running the toy test') }
}
'@
            if ($Failing) { Add-Content -LiteralPath (Join-Path $gate 'tests/Toy.Tests.ps1') -Value "Describe 'Toy failing' { It 'fails' { 1 | Should -Be 2 } }" }
            $choice = @('-Part', 'Tests')
            if ($Shard) {
                Set-Content -LiteralPath (Join-Path $gate 'tests/Other.Tests.ps1') -Value "Describe 'Other' { It 'runs' { 1 | Should -Be 1 } }"
                $choice = @('-Shell', [IO.Path]::GetFileNameWithoutExtension($shell), '-Shard', $Shard)
            }
            if ($Blocked) {
                Add-Content -LiteralPath (Join-Path $gate 'tests/Toy.Tests.ps1') -Value @'
Describe 'A blocked test' {
    It 'waits for a child' {
        $child = Start-Process -FilePath (Get-Process -Id $PID).Path -NoNewWindow -PassThru -ArgumentList '-NoProfile -Command "$unused = ''private-argument''; Start-Sleep -Seconds 45"'
        [Console]::WriteLine("waiting: worker=$PID child=$($child.Id)")
        $null = $child.WaitForExit(50000)
    }
}
'@
                $choice += '-ShardTimeoutSeconds', '15'
            }
            try {
                $env:GITHUB_STEP_SUMMARY = $summaryFile
                $output = @(& $shell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $gate 'test-scripts.ps1') @choice 2>&1 | ForEach-Object { "$_" })
                $code = $LASTEXITCODE
            } finally {
                $env:GITHUB_STEP_SUMMARY = $savedSummary
            }
            $appended = @()
            if (Test-Path -LiteralPath $summaryFile) { $appended = @(Get-Content -LiteralPath $summaryFile) }
            [pscustomobject]@{ Code = $code; Output = $output; Summary = $appended }
        }
    }

    It 'prints the summary and appends it to the step summary, and passes when the reviewed count matches' {
        $run = Invoke-ToyGate -Reviewed 3
        $skipped = if (Test-KestrelWindows) { 0 } else { 3 }

        $run.Code | Should -Be 0
        foreach ($lines in $run.Output, $run.Summary) {
            $lines | Should -Contain '### Windows-native tests'
            $lines | Should -Contain "Tests that only Windows can run: 3; skipped on this host: $skipped."
            $lines | Should -Contain ('| `Toy` | a toy | 3 | ' + $skipped + ' | 3 |')
            $lines | Should -Not -Contain '- `Toy plain.needs nothing`'
            foreach ($name in '- `Toy block.inherits the reason`', '- `Toy block.inherits it too`', '- `Toy plain.takes the reason itself`') {
                if (Test-KestrelWindows) { $lines | Should -Not -Contain $name } else { $lines | Should -Contain $name }
            }
        }
        # A byte order mark in the middle of the step summary, after the text of the steps before, would show as a stray character.
        ([IO.File]::ReadAllBytes($summaryFile)[0..2] -join ',') | Should -Not -Be '239,187,191'
    }

    It 'fails when a reason is on more tests than reviewed, and says which' {
        $run = Invoke-ToyGate -Reviewed 2

        $run.Code | Should -Be 1
        $run.Output | Should -Contain (
            "The Windows-native reason 'Toy' is on 3 tests, and scripts/tests/WindowsNative.psd1 reviews 2. Review the change " +
            '(the summary names the tests that carry it), then set the count.')
    }

    It 'runs only the files of a shard, and checks the reviewed count of these files' {
        $toy = Invoke-ToyGate -Reviewed 3 -Shard '1/2'
        $other = Invoke-ToyGate -Reviewed 3 -Shard '2/2'
        $skipped = if (Test-KestrelWindows) { 0 } else { 3 }

        $toy.Code | Should -Be 0 -Because ($toy.Output -join "`n")
        $other.Code | Should -Be 0 -Because ($other.Output -join "`n")
        $toy.Output | Should -Contain ('| `Toy` | a toy | 3 | ' + $skipped + ' | 3 |')
        $other.Output | Should -Contain '| `Toy` | a toy | 0 | 0 | 0 |'
        $toy.Output -join ' ' | Should -Not -Match 'Other\.Tests\.ps1'
        $other.Output -join ' ' | Should -Match 'Other\.Tests\.ps1'
        ($toy.Output + $other.Output) -join ' ' | Should -Not -Match 'PSScriptAnalyzer found'
    }

    It 'still fails when a test fails, and then the reviewed count is not the reason' {
        $run = Invoke-ToyGate -Reviewed 3 -Failing

        $run.Code | Should -Be 1
        @($run.Output | Where-Object { $_ -like 'The Windows-native reason*' }) | Should -BeNullOrEmpty
    }

    It 'timestamps each file around its tests even if one fails' {
        $run = Invoke-ToyGate -Reviewed 3 -Shard '1/1' -Failing
        $run.Code | Should -Be 1
        $log = $run.Output -join "`n"
        $stamp = '\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d+Z'
        $log | Should -Match "(?s)$stamp START run Other\.Tests\.ps1.*$stamp END run Other\.Tests\.ps1.*$stamp START run Toy\.Tests\.ps1.*running the toy test.*$stamp END run Toy\.Tests\.ps1"
        $log | Should -Match "(?s)$stamp START discovery Toy\.Tests\.ps1.*$stamp END discovery Toy\.Tests\.ps1"
    }

    It 'reports the blocked file, process tree and stack before killing the shard without a retry' {
        $run = Invoke-ToyGate -Reviewed 3 -Shard '1/2' -Blocked
        $log = $run.Output -join "`n"
        $run.Code | Should -Be 1
        $log | Should -Match 'Shard 1/2 timed out after 15 s.*run Toy\.Tests\.ps1'
        $waiting = [regex]::Matches($log, 'waiting: worker=(\d+) child=(\d+)')
        $waiting.Count | Should -Be 1
        $worker = $waiting[0].Groups[1].Value
        $child = $waiting[0].Groups[2].Value
        $log | Should -Match "PID $child parent $worker "
        $log | Should -Match "Stack for PID $worker .*"
        $log | Should -Match 'Toy\.Tests\.ps1:\d+'
        $log | Should -Not -Match 'private-argument|END run Toy\.Tests\.ps1'
        Get-Process -Id $worker, $child -ErrorAction SilentlyContinue | Should -BeNullOrEmpty
    }

    AfterAll {
        $env:GITHUB_STEP_SUMMARY = $savedSummary
    }
}
