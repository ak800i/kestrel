# Tests of scripts\tests\Shards.ps1, the split of the Pester files over CI's parallel jobs: that no file is ever left out
# or run twice, and that the measured times balance the jobs. scripts\test-scripts.ps1 runs these tests in Windows
# PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot/Shards.ps1"
    $present = @(Get-ChildItem -LiteralPath $PSScriptRoot -Recurse -File -Filter '*.Tests.ps1' | ForEach-Object { $_.FullName })
}

Describe 'Get-ShardFile' {
    It 'puts every Pester file of the repository in exactly one of <Count> shards' -ForEach @(@{ Count = 1 }, @{ Count = 3 }, @{ Count = 5 }) {
        $split = @(foreach ($index in 1..$Count) { Get-ShardFile -Shard "$index/$Count" -Files $present })

        ($split | Sort-Object) -join "`n" | Should -BeExactly (($present | Sort-Object) -join "`n")
    }

    It 'splits a file that has no measured time too, and does not depend on the order of the files' {
        $files = 'z/Slow.Tests.ps1', 'z/New.Tests.ps1', 'z/Middle.Tests.ps1', 'z/Other.Tests.ps1'
        $seconds = @{ 'Slow.Tests.ps1' = 100; 'Middle.Tests.ps1' = 40 }

        foreach ($order in $files, $files[3..0]) {
            Get-ShardFile -Shard '1/2' -Files $order -Seconds $seconds | Should -Be @('z/Slow.Tests.ps1')
            Get-ShardFile -Shard '2/2' -Files $order -Seconds $seconds | Should -Be @('z/Middle.Tests.ps1', 'z/New.Tests.ps1', 'z/Other.Tests.ps1')
        }
    }

    It 'refuses the shard <Shard>, which would run nothing' -ForEach @(@{ Shard = '0/3' }, @{ Shard = '4/3' }, @{ Shard = '1/0' }, @{ Shard = '3' }, @{ Shard = 'a/b' }) {
        { Get-ShardFile -Shard $Shard -Files 'A.Tests.ps1' } | Should -Throw "*'$Shard' is no shard*"
    }
}

Describe 'Shards.psd1' {
    It 'measures only files that exist, so that a renamed file does not keep its time under its old name' {
        $names = @($present | ForEach-Object { Split-Path -Leaf $_ })

        @((Get-ShardSeconds).Keys | Where-Object { $names -notcontains $_ }) | Should -BeNullOrEmpty
    }
}
