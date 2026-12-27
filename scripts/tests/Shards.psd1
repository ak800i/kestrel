# How long each Pester file takes, in seconds, by which scripts\tests\Shards.ps1 balances the shards of CI's script tests.
# The times are those of the slowest script job, PowerShell 7 on Windows, in CI's run 52089260617 of 2026-12-27. A file
# that takes less than 5 s needs no entry. Measure again when one shard takes much longer than the others: each job's log
# prints the time of every file.
@{
    Seconds = @{
        'A71Agent.Tests.ps1' = 11
        'AgentGuards.Tests.ps1' = 546
        'ConnectedTest.Tests.ps1' = 150
        'DeviceGuard.Tests.ps1' = 32
        'DeviceScreen.Tests.ps1' = 13
        'EmulatorCapacity.Tests.ps1' = 21
        'Eval.Tests.ps1' = 13
        'Gradle.Tests.ps1' = 33
        'Hook.Tests.ps1' = 51
        'Host.Tests.ps1' = 10
        'Install.Tests.ps1' = 21
        'Kestrel.Tests.ps1' = 61
        'Models.Tests.ps1' = 18
        'Repository.Tests.ps1' = 6
        'Session.Tests.ps1' = 7
        'Watchdog.Tests.ps1' = 145
        'WindowsNative.Tests.ps1' = 8
    }
}
