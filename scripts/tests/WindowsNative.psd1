# The reasons for which a test is skipped on a host that is not Windows, because only Windows can run it, each with the
# number of tests that is reviewed under it in each test file, so that a run of some of the files, such as a shard of CI
# (Shards.ps1), can check its own. This file and scripts\tests\WindowsNative.ps1 are the one rule: a test takes
# its reason through Get-WindowsNative, which skips it off Windows and tags it WindowsNative:<Name>, and no test is
# skipped for this in another way. scripts\test-scripts.ps1 counts the tests of every reason on each run, names the
# skipped ones in the summary of CI's job, and fails when a count here differs from the real one, or when a test is
# skipped off Windows by no reason. So the list of these tests never grows, or shrinks, without a review: look at the
# tests that changed (the summary names them), decide whether only Windows can run each of them, and then set the count.
# A reason names what only Windows has, never that a test fails on Linux. A test that needs PowerShell 7.3 is another
# rule (it skips Windows PowerShell 5.1 too), and stays outside this file.
@{
    Reasons = @(
        @{
            Name = 'Wmi'
            Why = 'Windows'' WMI and CIM classes (Win32_Process, Win32_ProcessStartup, MSFT_NetTCPConnection), which exist only on Windows.'
            Tests = @{ 'Kestrel.Tests.ps1' = 5; 'Watchdog.Tests.ps1' = 1 }
        }
        @{
            Name = 'Console'
            Why = 'The Windows console (CONOUT$), which the watchdog opens through kernel32.dll.'
            Tests = @{ 'Watchdog.Tests.ps1' = 1 }
        }
        @{
            Name = 'JobObject'
            Why = 'Windows job objects (kernel32.dll), which the watchdog uses to end the whole process tree of a run.'
            Tests = @{ 'Watchdog.Tests.ps1' = 26 }
        }
    )
}
