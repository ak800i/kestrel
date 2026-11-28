# Tests of the reboot check in scripts\listen-check.ps1 with a fake phone. The script needs a device, so the tests load
# only its functions from the script's syntax tree. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1
# and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $tokens = $null
    $errors = $null
    $tree = [System.Management.Automation.Language.Parser]::ParseFile("$PSScriptRoot\..\listen-check.ps1", [ref]$tokens, [ref]$errors)
    $helpers = @('Wait-Reboot', 'Invoke-RebootCheck')
    $functions = $tree.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in $helpers
        }, $true)
    foreach ($function in $functions) { . ([scriptblock]::Create($function.Extent.Text)) }
    # The phone, the hooks and the PIN, which the tests mock.
    function Stop-Kestrel { }
    function Invoke-Hook { }
    function Wait-Mode([string]$Mode, [int]$TimeoutSeconds) { }
    function Invoke-Checked([string]$Command) { }
    function Invoke-TimedProcess([string]$FilePath, [string[]]$ArgumentList, [int]$TimeoutSeconds) { }
    function Get-ShellAnswer([string]$Command) { }
    function Assert-TestDevice([string]$Serial) { }
    function Unlock-TestPhone([string]$Serial, [string]$ConfigPath) { }
    function Test-KeyguardShowing([string[]]$Dump) { }
    function Get-RestoreTime { }
    function Get-RecordingProblem($Before) { }
}

Describe 'The reboot check of listen-check.ps1 on a phone' {
    BeforeEach {
        $Serial = 'R58N12345AB'
        $isEmulator = $false
        $pinConfig = 'C:\corpus\owner\a71-config.json'
        $adb = 'adb'
        $modelsHint = ''
        $script:unlockStopped = $false
        $script:deviceLost = $false
        $script:stayedLocked = $false
        # The fake phone's clock moves 10 s at each look, so that the 5 minutes of Wait-Reboot pass at once.
        $fake = @{ Now = [datetime]'2026-11-20T12:00:00'; UserState = 'RUNNING_LOCKED' }
        Mock Get-Date { $fake.Now = $fake.Now.AddSeconds(10); $fake.Now }
        Mock Start-Sleep { }
        Mock Write-Host { }
        Mock Stop-Kestrel { }
        Mock Invoke-Hook { }
        Mock Wait-Mode { 1 }
        Mock Invoke-Checked { 'old-boot' }
        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true } }
        Mock Assert-TestDevice { }
        Mock Get-ShellAnswer {
            switch ($Command) {
                'cat /proc/sys/kernel/random/boot_id' { 'new-boot' }
                'getprop sys.boot_completed' { '1' }
                'am get-started-user-state 0' { $fake.UserState }
                'cat /proc/uptime' { '12.50 30.00' }
                default { '' }
            }
        }
        Mock Get-RestoreTime { '3.2 s after the phone was unlocked, timed on the phone' }
        Mock Get-RecordingProblem { }
    }

    It 'parses the script, and finds both functions' {
        $errors | Should -BeNullOrEmpty
        @($functions).Count | Should -Be $helpers.Count
    }

    It 'says that a phone that answers but stays locked was not unlocked, and does not count it as lost' {
        Mock Unlock-TestPhone { throw 'the unlock failed' }

        $line = Invoke-RebootCheck

        $line | Should -BeExactly 'failed: R58N12345AB started again but stayed locked; the unlock failed'
        $deviceLost | Should -BeFalse
        $stayedLocked | Should -BeTrue
        # One typing only: after it failed, the script tries no more unlocks.
        Should -Invoke Unlock-TestPhone -Times 1 -Exactly
    }

    It 'types no PIN after the restart when the phone is already unlocked' {
        $fake.UserState = 'RUNNING_UNLOCKED'
        Mock Test-KeyguardShowing { $false }
        Mock Unlock-TestPhone { throw 'the unlock failed earlier in this run' }

        Invoke-RebootCheck | Should -Be 'ok: listening again 3.2 s after the phone was unlocked, timed on the phone'
        Should -Invoke Unlock-TestPhone -Times 0 -Exactly
    }
}

Describe 'The helpers of listen-check.ps1''s -Only and of its start and memory checks' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Session.ps1"
        $checkTokens = $null
        $checkErrors = $null
        $checkTree = [System.Management.Automation.Language.Parser]::ParseFile("$PSScriptRoot\..\listen-check.ps1", [ref]$checkTokens, [ref]$checkErrors)
        $checkHelpers = @('Get-ListenChecks', 'Get-StartTimes', 'Get-Median', 'ConvertFrom-MemoryAnswer', 'Format-StartLine', 'Format-MemoryLine')
        $found = $checkTree.FindAll({
                param($node)
                $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in $checkHelpers
            }, $true)
        foreach ($function in $found) { . ([scriptblock]::Create($function.Extent.Text)) }
        # The values that -Only accepts, from the script's own ValidateSet.
        $only = $checkTree.ParamBlock.Parameters | Where-Object { $_.Name.VariablePath.UserPath -eq 'Only' }
        $onlyValues = @(($only.Attributes | Where-Object { $_.TypeName.Name -eq 'ValidateSet' }).PositionalArguments | ForEach-Object { $_.Value })
    }

    It 'finds the six helpers' {
        @($found).Count | Should -Be $checkHelpers.Count
    }

    It 'runs every check that -Only accepts without -Only, and only those that -Only names, in the script''s order' {
        @(Get-ListenChecks @()) | Should -Be $onlyValues
        @(Get-ListenChecks @('memory', 'start')) | Should -Be @('start', 'memory')
    }

    It 'times a start through the hook from its start to listening and to the engines'' end' {
        $times = Get-StartTimes ([ordered]@{ started = 'hook@80000'; opened = '81100'; ready = '84300' })

        $times.Listening | Should -Be 1100
        $times.Ready | Should -Be 4300
    }

    It 'gives no times for a start of another source, or for times from before the start or not yet there' {
        Get-StartTimes ([ordered]@{ started = 'tile@80000'; opened = '81100'; ready = '84300' }) | Should -BeNullOrEmpty
        Get-StartTimes ([ordered]@{ started = 'hook@80000'; opened = '79000'; ready = '84300' }) | Should -BeNullOrEmpty
        Get-StartTimes ([ordered]@{ started = 'hook@80000'; opened = '81100'; ready = '0' }) | Should -BeNullOrEmpty
    }

    It 'takes the middle value, or the mean of the two middle ones' {
        Get-Median @(900, 1100, 1000) | Should -Be 1000
        Get-Median @(900, 1100, 1000, 1300) | Should -Be 1050
    }

    It 'passes the start only when listening came before the engines had loaded' {
        Format-StartLine @(1000, 1100, 1050) @(4200, 4400, 4300) @(980, 1010, 990) | Should -BeExactly (
            "ok: listening 1050 ms (1000, 1100, 1050) and the engines loaded 4300 ms (4200, 4400, 4300) after the hook's " +
            'start, timed on the phone; PSS 1010 MB at most once the engines had loaded')
        Format-StartLine @(4000) @(4000) @(900) | Should -BeLike 'failed: *; listening did not come before the engines had loaded'
    }

    It 'reads the memory from voice-memory''s answer, and nothing from an answer without its values' {
        $memory = ConvertFrom-MemoryAnswer 'pss=1013 nativePss=880 nativeHeap=905 nativeAllocated=23 auto=off purged=purge'

        $memory.Pss | Should -Be 1013
        $memory.NativePss | Should -Be 880
        $memory.NativeAllocated | Should -Be 23
        $memory.Purged | Should -BeExactly 'purge'
        (ConvertFrom-MemoryAnswer 'pss=100 nativePss=20 nativeHeap=30 nativeAllocated=10 auto=on').Purged | Should -BeExactly ''
        ConvertFrom-MemoryAnswer 'pss=1013 nativeHeap=905' | Should -BeNullOrEmpty
    }

    It 'passes the memory when one purge took back what the last Off kept, or when that Off kept nothing, and fails it otherwise' {
        $off = @(
            [pscustomobject]@{ Pss = 900; NativePss = 780; NativeAllocated = 25 },
            [pscustomobject]@{ Pss = 950; NativePss = 830; NativeAllocated = 24 })
        $returned = [pscustomobject]@{ Pss = 120; NativePss = 15; NativeAllocated = 24; Purged = 'all' }
        Format-MemoryLine 100 @(1040, 1060) $off $returned | Should -BeExactly (
            'ok: PSS 100 MB in a new process; with the automatic purge off, at most 1060 MB while listening, and 900, 950 MB ' +
            '5 s after each Off (native heap 780/25, 830/24 MB PSS/allocated); one purge (all) then gave 120 MB (native heap ' +
            '15/24 MB), 830 MB less than the last Off; the purge returned what the Offs kept')

        $kept = [pscustomobject]@{ Pss = 940; NativePss = 820; NativeAllocated = 24; Purged = 'purge' }
        Format-MemoryLine 100 @(1040, 1060) $off $kept | Should -BeLike 'failed: *; the purge left more than 150 MB above the new process'

        $nothing = @([pscustomobject]@{ Pss = 130; NativePss = 20; NativeAllocated = 10 })
        Format-MemoryLine 100 @(1040) $nothing $returned |
            Should -BeLike "ok: *; the last Off kept at most 150 MB above the new process without the purge, so the purge's own effect did not show"
    }
}
