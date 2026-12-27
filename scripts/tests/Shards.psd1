# How long each Pester file takes, in seconds, by which scripts\tests\Shards.ps1 balances the shards of CI's script tests:
# the slowest time of the three shells in CI's run 52097319879 of 2026-12-27. A file that takes less than 5 s needs no
# entry. Measure again when one shard takes much longer than the others: each job's log prints the time of every file.
@{
    Seconds = @{
        'A71Agent.Tests.ps1' = 13
        'A71Providers.Tests.ps1' = 11
        'AgentGuards.Tests.ps1' = 60
        'AndroidWorld.Tests.ps1' = 9
        'CleanAvdApps.Tests.ps1' = 7
        'ConnectedTest.Tests.ps1' = 133
        'DeviceGuard.Tests.ps1' = 37
        'DeviceScreen.Tests.ps1' = 13
        'EmulatorCapacity.Tests.ps1' = 21
        'Eval.Tests.ps1' = 13
        'Gradle.Tests.ps1' = 25
        'Hook.Tests.ps1' = 42
        'Host.Tests.ps1' = 10
        'Install.Tests.ps1' = 22
        'Kestrel.Tests.ps1' = 66
        'Models.Tests.ps1' = 20
        'OwnerPrompts.Tests.ps1' = 13
        'Repository.Tests.ps1' = 5
        'Session.Tests.ps1' = 9
        'Speaker.Tests.ps1' = 5
        'Watchdog.Tests.ps1' = 152
        'WatchdogLinux.Tests.ps1' = 16
        'WindowsNative.Tests.ps1' = 15
    }
}
