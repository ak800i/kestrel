# Tests of the reboot check in scripts\listen-check.ps1 with a fake phone. The script needs a device, so the tests load
# only its functions from the script's syntax tree. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1
# and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    # The reboot check tells a watched run's watchdog that the phone restarts; outside a watched run that does nothing.
    . "$PSScriptRoot\..\lib\Watchdog.ps1"
    $tokens = $null
    $errors = $null
    $tree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../listen-check.ps1'), [ref]$tokens, [ref]$errors)
    $helpers = @('Wait-Reboot', 'Invoke-RebootCheck', 'Format-EnginesLoaded')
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
    function Assert-ListenDevice { }
    function Unlock-TestPhone([string]$Serial, [string]$ConfigPath) { }
    function Test-KeyguardShowing([string[]]$Dump) { }
    function Get-RestoreTime { }
    function Get-RecordingProblem($Before) { }
    function Restart-Emulator { }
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
        Mock Assert-ListenDevice { }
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

    It 'parses the script, and finds its functions' {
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

Describe 'The reboot check of listen-check.ps1 on an emulator' {
    BeforeEach {
        $Serial = 'emulator-5554'
        $isEmulator = $true
        $modelsHint = ''
        $script:deviceLost = $false
        Mock Stop-Kestrel { }
        Mock Invoke-Hook { }
        Mock Start-Sleep { }
        Mock Wait-Mode { 1 }
        Mock Restart-Emulator { }
        Mock Get-RecordingProblem { }
    }

    It 'says that its time ran until every engine had loaded, not until Kestrel listened, which comes earlier' {
        Invoke-RebootCheck | Should -Match '^ok: listening again \(every engine loaded [\d.]+ s after the reboot\)$'
        $deviceLost | Should -BeFalse
    }
}

Describe 'The helpers of listen-check.ps1''s -Only and of its start and memory checks' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Session.ps1"
        $checkTokens = $null
        $checkErrors = $null
        $checkTree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../listen-check.ps1'), [ref]$checkTokens, [ref]$checkErrors)
        $checkHelpers = @('Get-ListenChecks', 'Get-StartTimes', 'Get-Median', 'ConvertFrom-MemoryAnswer', 'Format-StartLine', 'Format-MemoryLine',
            'Get-MeasuredProcessProblem')
        $found = $checkTree.FindAll({
                param($node)
                $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in $checkHelpers
            }, $true)
        foreach ($function in $found) { . ([scriptblock]::Create($function.Extent.Text)) }
        # The values that -Only accepts, from the script's own ValidateSet.
        $only = $checkTree.ParamBlock.Parameters | Where-Object { $_.Name.VariablePath.UserPath -eq 'Only' }
        $onlyValues = @(($only.Attributes | Where-Object { $_.TypeName.Name -eq 'ValidateSet' }).PositionalArguments | ForEach-Object { $_.Value })
    }

    It 'finds the seven helpers' {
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

    It 'gives the times of a start whose engines loaded before it listened, and leaves their order to the start''s line' {
        $times = Get-StartTimes ([ordered]@{ started = 'hook@80000'; opened = '84300'; ready = '84200' })

        $times.Listening | Should -Be 4300
        $times.Ready | Should -Be 4200
    }

    It 'takes the middle value, or the mean of the two middle ones' {
        Get-Median @(900, 1100, 1000) | Should -Be 1000
        Get-Median @(900, 1100, 1000, 1300) | Should -Be 1050
    }

    It 'passes the start only when each start listened at least 500 ms before its engines had loaded' {
        Format-StartLine @(1000, 1100, 1050) @(4200, 4400, 4300) @(980, 1010, 990) | Should -BeExactly (
            "ok: listening 1050 ms (1000, 1100, 1050) and the engines loaded 4300 ms (4200, 4400, 4300) after the hook's " +
            'start, timed on the phone; PSS 1010 MB at most once the engines had loaded; each start listened at least 500 ms ' +
            'before its engines had all loaded')
        Format-StartLine @(1000, 4290, 1050) @(4200, 4300, 4300) @(980, 1010, 990) | Should -BeLike (
            'failed: *; start 2 listened only 10 ms before its engines had loaded, where listening must come at least 500 ms before them')
        Format-StartLine @(4300, 4400) @(4200, 4400) @(900, 910) | Should -BeLike (
            'failed: *; start 1 listened 100 ms after its engines had loaded, start 2 listened only 0 ms before its engines had loaded, *')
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

    It 'reads whether the automatic purge is on or off, and takes any other auto= for neither' {
        (ConvertFrom-MemoryAnswer 'pss=1013 nativePss=880 nativeHeap=905 nativeAllocated=23 auto=off').Auto | Should -BeExactly 'off'
        (ConvertFrom-MemoryAnswer 'pss=1013 nativePss=880 nativeHeap=905 nativeAllocated=23 auto=on').Auto | Should -BeExactly 'on'
        (ConvertFrom-MemoryAnswer 'pss=1013 nativePss=880 nativeHeap=905 nativeAllocated=23 auto=OFF').Auto | Should -BeNullOrEmpty
        (ConvertFrom-MemoryAnswer 'pss=1013 nativePss=880 nativeHeap=905 nativeAllocated=23').Auto | Should -BeNullOrEmpty
    }

    It 'counts a memory answer only from the measured process with its automatic purge off' {
        $off = [pscustomobject]@{ Pss = 900; Auto = 'off' }
        Get-MeasuredProcessProblem '4321' '4321' $off 'after the Off of start 2' | Should -BeNullOrEmpty
        Get-MeasuredProcessProblem '4321' '5555' $off 'after the Off of start 3' | Should -BeExactly (
            "Kestrel's process changed during the memory check (after the Off of start 3: process 5555 instead of process 4321), " +
            'so the Offs were not measured in one process with the automatic purge off')
        Get-MeasuredProcessProblem '4321' '' $off 'at the purge' | Should -BeLike "*(at the purge: no process instead of process 4321)*"
        Get-MeasuredProcessProblem '4321' '4321' ([pscustomobject]@{ Pss = 900; Auto = 'on' }) 'after the Off of start 4' | Should -BeExactly (
            "Kestrel's automatic purge was not off after the Off of start 4 (auto=on), so the Offs were not measured in one " +
            'process with the automatic purge off')
        Get-MeasuredProcessProblem '4321' '4321' ([pscustomobject]@{ Pss = 900; Auto = $null }) 'at the purge' | Should -BeLike '*(no auto=)*'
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

    It 'fails the memory when the allocator did not take the purge, also when the PSS fell meanwhile' {
        $off = @([pscustomobject]@{ Pss = 950; NativePss = 830; NativeAllocated = 24 })
        $refused = [pscustomobject]@{ Pss = 120; NativePss = 15; NativeAllocated = 24; Purged = 'refused' }
        Format-MemoryLine 100 @(1060) $off $refused | Should -BeLike 'failed: *one purge (refused) then gave 120 MB*; the allocator refused the purge, so the check measured no purge'
        Format-MemoryLine 100 @(1060) @([pscustomobject]@{ Pss = 130; NativePss = 20; NativeAllocated = 10 }) $refused |
            Should -BeLike 'failed: *; the allocator refused the purge, so the check measured no purge'
        $unnamed = [pscustomobject]@{ Pss = 120; NativePss = 15; NativeAllocated = 24; Purged = '' }
        Format-MemoryLine 100 @(1060) $off $unnamed |
            Should -BeLike 'failed: *; voice-memory -Purge named no purge that the allocator took, so the check measured no purge'
    }
}

Describe 'The crashes of listen-check.ps1''s checks, and the restores of the states of Kestrel''s process' {
    BeforeAll {
        $crashTokens = $null
        $crashErrors = $null
        $crashTree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../listen-check.ps1'), [ref]$crashTokens, [ref]$crashErrors)
        $crashHelpers = @('Wait-CrashAllowed', 'Restart-KestrelProcess', 'Register-ProcessRestores', 'Test-Wanted')
        $crashFound = $crashTree.FindAll({
                param($node)
                $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in $crashHelpers
            }, $true)
        foreach ($function in $crashFound) { . ([scriptblock]::Create($function.Extent.Text)) }
        # The device and the script's list of restores, which the tests mock.
        function Invoke-Once([string]$Command) { }
        function Get-KestrelProcess { }
        function Wait-Condition([scriptblock]$Condition, [int]$TimeoutSeconds = 5) { }
        function Register-Restore([string]$What, [string]$ByHand, [scriptblock]$Action) {
            [pscustomobject]@{ What = $What; ByHand = $ByHand; Action = $Action }
        }
    }

    BeforeEach {
        $Serial = 'emulator-5554'
        $script:lastCrash = $null
        $script:rebooted = $false
        $script:processes = [System.Collections.Generic.Queue[string]]::new()
        Mock Start-Sleep { }
        Mock Write-Host { }
        Mock Invoke-Once { }
        Mock Invoke-Hook { }
        Mock Get-KestrelProcess { $script:processes.Dequeue() }
        Mock Wait-Condition { & $Condition }
    }

    It 'finds the four helpers' {
        @($crashFound).Count | Should -Be $crashHelpers.Count
    }

    It 'waits until 2 minutes have passed since the last crash of the run, names its check, and not after a reboot' {
        $script:lastCrash = [pscustomobject]@{ Check = 'memory'; Watch = [pscustomobject]@{ Elapsed = [timespan]::FromSeconds(30) } }

        Wait-CrashAllowed

        Should -Invoke Start-Sleep -Times 1 -Exactly -ParameterFilter { $Seconds -eq 95 }
        Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter { "$Object" -eq "Waiting 95 s, so that 2 minutes have passed since the memory check's crash." }

        $script:rebooted = $true
        Wait-CrashAllowed
        Should -Invoke Start-Sleep -Times 1 -Exactly
    }

    It 'crashes Kestrel''s process after the wait, records the crash for the next check, and returns once a new process runs' {
        $script:lastCrash = [pscustomobject]@{ Check = 'restart'; Watch = [pscustomobject]@{ Elapsed = [timespan]::FromSeconds(120) } }
        'old', 'new' | ForEach-Object { $script:processes.Enqueue($_) }

        $watch = Restart-KestrelProcess 'memory'

        $watch | Should -BeOfType [Diagnostics.Stopwatch]
        Should -Invoke Start-Sleep -Times 1 -Exactly -ParameterFilter { $Seconds -eq 5 }
        Should -Invoke Invoke-Once -Times 1 -Exactly -ParameterFilter { $Command -eq 'am crash dev.kestrel' }
        $script:lastCrash.Check | Should -BeExactly 'memory'
        $script:lastCrash.Watch | Should -Be $watch

        $script:processes.Clear()
        'same', 'same' | ForEach-Object { $script:processes.Enqueue($_) }
        Restart-KestrelProcess 'role' | Should -BeNullOrEmpty
        $script:lastCrash.Check | Should -BeExactly 'role'
    }

    It 'registers the restores of the clip microphone and the purge switch only for the checks that set them' {
        $wanted = @('restart', 'role')
        @(Register-ProcessRestores) | Should -HaveCount 0

        $wanted = @('start')
        @(Register-ProcessRestores).What | Should -Be @("Kestrel's own microphone")

        $wanted = @('start', 'memory')
        @(Register-ProcessRestores).What | Should -Be @("Kestrel's own microphone", "Kestrel's purge after Off")
    }

    It 'puts the clip microphone and the purge switch back in a running process, and leaves them after a reboot ended it' {
        $wanted = @('memory')
        $restores = @(Register-ProcessRestores)

        foreach ($restore in $restores) { & $restore.Action }
        Should -Invoke Invoke-Hook -Times 2 -Exactly

        $script:rebooted = $true
        foreach ($restore in $restores) { & $restore.Action }
        Should -Invoke Invoke-Hook -Times 2 -Exactly
    }
}
