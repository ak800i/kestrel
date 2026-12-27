# Tests of the helpers in scripts\a71-agent.ps1, the two sittings of sub-project 5. The script needs devices, so the
# tests load only its helper functions from the script's syntax tree. scripts\test-scripts.ps1 runs these tests in
# Windows PowerShell 5.1 and in PowerShell 7. They use a fake configuration with a fake PIN and never open the owner's.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"
    . "$PSScriptRoot\..\lib\DeviceGuard.ps1"
    . "$PSScriptRoot\..\lib\AutoCheck.ps1"
    . "$PSScriptRoot\..\lib\AgentChecks.ps1"
    . "$PSScriptRoot\..\lib\RealTouch.ps1"
    . "$PSScriptRoot\..\lib\Corpus.ps1"
    . "$PSScriptRoot\..\lib\Oracle.ps1"
    $tokens = $null
    $errors = $null
    $tree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../a71-agent.ps1'), [ref]$tokens, [ref]$errors)
    $helpers = @('Get-SessionSteps', 'Get-AgentConfig', 'Read-AgentRecord', 'Set-AgentRecord', 'Get-VersionName',
        'Test-PackageListed', 'Test-NetworkValidated', 'Test-HotspotOn', 'Get-TouchRuleFromProbe', 'Get-OcrMeasures', 'Get-BoundsCentre',
        'ConvertFrom-TaskLine', 'Get-CreditTotal', 'Select-TestName', 'Get-CacheShares', 'Get-CacheFields', 'Format-Number', 'Get-RunSummary',
        'Get-SittingRuns')
    # The step helpers of the fix round before the sittings, and the helpers that they call, which the tests mock.
    $helpers += @('Get-DeviceName', 'Register-Restore', 'Complete-Restore', 'Invoke-Device', 'Invoke-DeviceHook', 'Invoke-ScreenTap', 'Get-ScreenCount',
        'Open-App', 'Unlock-Device', 'Set-HotspotSwitch', 'Wait-Validated', 'Add-Result', 'Test-Installed', 'Save-AgentTree', 'Read-AgentStructure',
        'Format-Failure', 'Invoke-TelegramRecording', 'Get-GmailDraftCount', 'Invoke-GmailCompose', 'Restore-Hotspot', 'Register-HotspotRestore',
        'Enable-WifiSharing', 'Register-WifiSharingRestore', 'Invoke-TaskRuns', 'Invoke-EvalTool', 'Invoke-Eval', 'Wait-LiveTask', 'Get-SittingResultFiles', 'Add-SittingResults',
        'Get-VoiceState', 'Register-ListeningRestore', 'Test-GmailAccount', 'Test-StepCalls', 'Get-StandInText',
        'Get-SpentCredits', 'Assert-CreditsLeft', 'Invoke-LookCloserStep', 'Get-A71', 'Invoke-SittingSteps', 'Invoke-EndStep2', 'Invoke-Restore',
        'Get-UnknownCreditCount', 'Test-SittingCreditsUnknown', 'Get-UnknownRunCount', 'Get-AssumedUnknownCount', 'Add-AssumedCreditsResult', 'Get-SittingDevices')
    # The injection step, which runs the fixtures that :tools:eval's catalogue names (fix-7g-coldboot-sync).
    $helpers += @('Invoke-EvalList', 'Get-EvalTaskNames', 'Invoke-InjectionStep')
    # The owner's decisions for the sittings (fix-5c-owner), and the helpers that their steps call, which the tests mock.
    $helpers += @('Test-WazeDevice', 'Invoke-SetupStep', 'Invoke-A71RunsStep', 'Grant-AgentPermissions', 'Enable-NotificationAccess', 'Test-EmulatorOwnAccount', 'Test-TelegramDevice', 'Test-TelegramSignedIn', 'Get-MissingApps', 'Test-WazeNavigating',
        'Invoke-OwnerItem', 'Invoke-OwnerStep',
        'Register-TouchSourceRestore', 'Close-FirefoxCrashQuestion', 'Test-PlayPage', 'Get-PlayPackages',
        'Request-OwnerItem', 'Install-FromPlay', 'Start-Listening', 'Invoke-FingerCheck', 'Invoke-OwnerStep2', 'Get-DefaultProfileKind', 'Test-CompareModel',
        'Open-AgentEvaluation', 'Assert-IdleClockPolicy', 'Invoke-AgentInput', 'Install-AgentScriptOn', 'Revoke-ScreenshotApprovals', 'Invoke-LookCloserChecks',
        'Invoke-RecordingsStep', 'Invoke-EmulatorTasks', 'Invoke-EmulatorRunsStep', 'Invoke-CompareStep')
    # The Telegram build that a device has, and the reset of the live sessions at the start of a sitting (fix-5c-telegram).
    $helpers += @('Get-TelegramPackage', 'Get-AuthenticatorPackage', 'Close-LiveSession', 'Close-LiveSessionsAtStart')
    # Telegram's Saved Messages, reached from a new task without typing (fix-5c-final).
    $helpers += @('Start-AppNewTask', 'Open-TelegramSavedMessages')
    # kestrel-api37's window for the owner's items there, which it has only for them (review of the headless emulator, I1).
    $helpers += @('Switch-EmulatorWindow', 'Invoke-EmulatorWindowItem', 'New-SittingStop', 'Test-SittingStop', 'Invoke-SpeechStep', 'Invoke-SpeechOn', 'Invoke-Hook')
    $functions = $tree.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in $helpers
        }, $true)
    foreach ($function in $functions) { . ([scriptblock]::Create($function.Extent.Text)) }
    # The sitting's evaluation sessions, empty as at the start of the script; a test that opens one empties them first.
    $script:agentEvaluations = @{}
}

Describe 'The helpers of the sittings of sub-project 5' {
    It 'parses the script, and finds every helper' {
        $errors | Should -BeNullOrEmpty
        @($functions).Count | Should -Be $helpers.Count
    }

    It 'accepts a comparison model ID but refuses free text before the sitting starts' {
        $bind = [scriptblock]::Create($tree.ParamBlock.Extent.Text + "`n" + '$CompareModel')
        & $bind -CompareModel 'gpt-6-astra' | Should -BeExactly 'gpt-6-astra'
        & $bind -CompareModel 'gemini-3.8-flash' | Should -BeExactly 'gemini-3.8-flash'
        foreach ($invalid in 'model with spaces', 'test@fixture', "test`n", 'UPPERCASE', ('a' * 65)) {
            { & $bind -CompareModel $invalid } | Should -Throw '*CompareModel*'
        }
    }

    It 'takes the steps also as one text separated by commas, and refuses an unknown one' {
        $names = @('prepare', 'owner', 'speech', 'end')

        Get-SessionSteps -Step @('owner,speech') -Names $names | Should -Be @('owner', 'speech')
        @(Get-SessionSteps -Step @() -Names $names).Count | Should -Be 0
        { Get-SessionSteps -Step @('owner,radio') -Names $names } | Should -Throw 'Unknown steps: radio.*'
    }

    It 'reads the owner''s answers without the key pin, and never puts the PIN or a value into a message (review C3-I1)' {
        $path = Join-Path $TestDrive 'a71-config.json'
        $fake = [ordered]@{ pin = '97531'; whatsappOwnName = 'Pera Test'; gmailAddress = 'pera.test@example.com'; homePlace = 'Belgrade Fortress'; testLocation = '44.8100,20.4600'; testStreet = 'Knez Mihailova' }
        [IO.File]::WriteAllText($path, ($fake | ConvertTo-Json), [Text.UTF8Encoding]::new($false))

        $config = Get-AgentConfig $path

        $config.whatsappOwnName | Should -Be 'Pera Test'
        $config.testLocation | Should -Be '44.8100,20.4600'
        $config.PSObject.Properties['pin'] | Should -BeNullOrEmpty
        ($config | ConvertTo-Json) | Should -Not -Match '97531'
        ($config | Out-String) | Should -Not -Match '97531'

        $fake.Remove('gmailAddress')
        $fake.testStreet = ''
        [IO.File]::WriteAllText($path, ($fake | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
        $message = try { Get-AgentConfig $path; '' } catch { $_.Exception.Message }
        $message | Should -BeExactly 'corpus\owner\a71-config.json lacks gmailAddress.'
        $message | Should -Not -Match '97531|Belgrade'
    }

    It 'keeps the record of a sitting in its file, value by value' {
        $path = Join-Path $TestDrive 'record.json'

        @((Read-AgentRecord $path).PSObject.Properties).Count | Should -Be 0
        Set-AgentRecord $path 'touchBranch' 'B'
        Set-AgentRecord $path 'hotspot' 'limit'
        Set-AgentRecord $path 'touchBranch' 'A'

        $record = Read-AgentRecord $path
        $record.touchBranch | Should -Be 'A'
        $record.hotspot | Should -Be 'limit'
    }

    It 'counts the Google accounts by their type only, and reads versions and packages' {
        $accounts = @('Accounts: 3', '    Account {name=someone@example.com, type=com.google}', '    Account {name=second@example.com, type=com.google}', '    Account {name=x, type=com.samsung.android.mobileservice}')

        Get-GoogleAccountCount $accounts | Should -Be 2
        Get-VersionName @('Packages:', '    versionCode=763200000 minSdk=29', '    versionName=145.0.7632.0', '    versionName=1.0') | Should -Be '145.0.7632.0'
        Get-VersionName @('Unable to find package') | Should -Be 'none'
        Test-PackageListed @('package:com.waze') 'com.waze' | Should -BeTrue
        Test-PackageListed @('package:com.waze.extra') 'com.waze' | Should -BeFalse
    }

    It 'finds a validated Wi-Fi network and a running hotspot in Android''s dumps' {
        $validated = '  NetworkAgentInfo{network{100}  handle{429}  ni{WIFI CONNECTED extra: } nc{[ Transports: WIFI Capabilities: NOT_METERED&INTERNET&NOT_RESTRICTED&TRUSTED&NOT_VPN&VALIDATED&NOT_ROAMING ]}}'
        $partial = '  NetworkAgentInfo{network{101}  handle{430}  ni{WIFI CONNECTED extra: } nc{[ Transports: WIFI Capabilities: NOT_METERED&INTERNET&NOT_RESTRICTED ]}}'

        Test-NetworkValidated @('Active default network: 100', $validated) | Should -BeTrue
        Test-NetworkValidated @($partial) | Should -BeFalse
        Test-HotspotOn @('Tether state:', '    swlan0 - TetheredState - lastError = 0') | Should -BeTrue
        Test-HotspotOn @('Tether state:', '    wlan1 - LocalHotspotState - lastError = 0') | Should -BeTrue
        Test-HotspotOn @('Tether state:', '    wlan1 - AvailableState - lastError = 0') | Should -BeFalse
    }

    It 'chooses the touch rule from the probe''s lines, and reads the OCR measures' {
        $quiet = @('I KestrelProbe: case=click sdk=33 touches=0 device=none source=none tool=none flags=none delayMs=none', 'I KestrelProbe: case=gesture sdk=33 touches=1 device=-1 source=4098 tool=1 flags=0x0 delayMs=12')
        $echo = @('I KestrelProbe: case=click sdk=37 touches=1 device=0 source=4098 tool=1 flags=0x800 delayMs=40')
        $ocr = @('I KestrelOcr: ocr image=full limit=960 threads=2 loadMs=410 detectMs=520 recogniseMs=830 lines=12 pssKb=198000', 'I KestrelOcr: something else')

        Get-TouchRuleFromProbe $quiet $true | Should -Be 'NONE'
        Get-TouchRuleFromProbe $echo $true | Should -Be 'CREDITS'
        Get-TouchRuleFromProbe @('nothing') $true | Should -BeNullOrEmpty
        # A probe that failed checked no echo's kind or delay, so its lines choose no rule.
        Get-TouchRuleFromProbe $echo $false | Should -BeNullOrEmpty
        Get-TouchRuleFromProbe $quiet $false | Should -BeNullOrEmpty
        @(Get-OcrMeasures $ocr) | Should -Be @('image=full limit=960 threads=2 loadMs=410 detectMs=520 recogniseMs=830 lines=12 pssKb=198000')
        Get-BoundsCentre '100,200,300,400' | Should -BeExactly '200 300'
        Get-BoundsCentre 'none' | Should -BeNullOrEmpty
    }

    It 'reads the run lines of :tools:eval from the results, and adds up their AI Credits' {
        $lines = @(
            "2026-12-01 10:00:00`ta71-runs`ttelegram-late on the A71, 3 runs"
            "2026-12-01 10:03:00`ttask-check`ttask=telegram-late run=1 result=pass end=FINISHED check=pass steps=9 workMs=61000 credits=1.25 model=gpt-6-luna in=42000 out=900 cacheRead=30000 cacheWrite=0 reason=ok"
            "2026-12-01 10:06:00`ttask-check`ttask=telegram-late run=2 result=fail end=STUCK check=fail steps=14 workMs=95000 credits=2.10 model=gpt-6-luna in=60000 out=1200 cacheRead=0 cacheWrite=0 reason=end"
        )
        $runs = @($lines | ForEach-Object { ConvertFrom-TaskLine $_ } | Where-Object { $_ })

        $runs.Count | Should -Be 2
        $runs[1]['end'] | Should -Be 'STUCK'
        Get-CreditTotal $runs | Should -Be 3.35
        Get-CreditTotal @() | Should -Be 0

        # Each run keeps the device of the line before it, so that the comparison reads only the emulator's runs.
        $resultsFile = Join-Path $TestDrive 'results.txt'
        $owner = $TestDrive
        $recordFile = Join-Path $TestDrive 'no-record.json'
        [IO.File]::WriteAllLines($resultsFile, [string[]]($lines + @(
                    "2026-12-01 10:10:00`temulator-runs`thotspot on kestrel-api37, 3 runs"
                    "2026-12-01 10:12:00`ttask-check`ttask=hotspot run=1 result=pass end=FINISHED check=pass steps=5 workMs=30000 credits=0.50 model=gpt-6-luna in=20000 out=500 cacheRead=0 cacheWrite=0 reason=ok")))
        $read = @(Get-SittingRuns)
        $read.Count | Should -Be 3
        @($read | ForEach-Object { $_['device'] }) | Should -Be @('the A71', 'the A71', 'kestrel-api37')
    }

    It 'chooses a test name that has no row in the owner''s Telegram, and none when every name has one' {
        Select-TestName 'Ana' @{ Ana = 0; Mira = 1 } | Should -Be 'Ana'
        Select-TestName 'Ana' @{ Ana = 1; Mira = 1; Zora = 0 } | Should -Be 'Zora'
        Select-TestName 'John' @{ John = 2 } @('Mira') | Should -Be 'Zora'
        Select-TestName 'Ana' @{ Ana = 1; Mira = 1; Zora = 1; Ivo = 1; Teo = 1 } | Should -BeNullOrEmpty
    }

    It 'gives each model''s share of cached input, the fields to switch off, and a summary per task and model' {
        $runs = @(
            [ordered]@{ task = 'firefox-wiki'; result = 'pass'; steps = '6'; workMs = '40000'; credits = '0.80'; model = 'gpt-6-luna'; in = '30000'; cacheRead = '12000'; cacheWrite = '0' }
            [ordered]@{ task = 'firefox-wiki'; result = 'fail'; steps = '10'; workMs = '80000'; credits = '1.20'; model = 'gpt-6-luna'; in = '50000'; cacheRead = '20000'; cacheWrite = '8000' }
            [ordered]@{ task = 'firefox-wiki'; result = 'pass'; steps = '7'; workMs = '50000'; credits = '1.00'; model = 'claude-haiku-5.5'; in = '40000'; cacheRead = '0' }
            [ordered]@{ task = 'hotspot'; result = 'skipped'; steps = '0'; workMs = '0'; credits = '0.00'; model = 'none'; in = '0'; cacheRead = '0' }
        )

        # The share divides by the whole input, in + cacheRead + cacheWrite, because in= counts only the uncached input
        # (inv-5c-rerun item 5): 32,000 of 120,000.
        $shares = @(Get-CacheShares $runs)
        $shares.Count | Should -Be 2
        $shares[0].Input | Should -Be 120000
        $shares[0].CacheWrite | Should -Be 8000
        $shares[0].Share | Should -Be 26.7
        $shares[1].Share | Should -Be 0
        Get-CacheFields 'gpt-6-luna' | Should -Be @('responsesExplicit')
        Get-CacheFields 'claude-haiku-5.5' | Should -Be @('chatCopilotMarks', 'anthropicMarks')
        @(Get-CacheFields 'gemini-3.8-flash').Count | Should -Be 0
        @(Get-RunSummary $runs) | Should -Be @(
            'task=firefox-wiki model=gpt-6-luna passed=1 of 2 steps=8 seconds=60 credits=2'
            'task=firefox-wiki model=claude-haiku-5.5 passed=1 of 1 steps=7 seconds=50 credits=1'
            'task=hotspot model=none passed=0 of 0 steps=0 seconds=0 credits=0')
        Format-Number 1.26 1 | Should -Be '1.3'
    }

    It 'gives the stand-in microphone a one-word clip without its full stop, which Kestrel''s own voice says as another word' {
        Get-StandInText 'No.' | Should -BeExactly 'No'
        Get-StandInText 'Kestrel, delete history.' | Should -BeExactly 'Kestrel, delete history.'
        Get-StandInText 'Yes' | Should -BeExactly 'Yes'
    }

    It 'runs a task through scripts\eval.ps1: live in a sitting, once without a model in a dry run, and throws on a refusal, a call without run lines or the owner-busy stop (design D16 of sub-project 6, plan 7G)' {
        $EmulatorSerial = 'emulator-5554'
        $resultsFile = Join-Path $TestDrive "eval-$([guid]::NewGuid().ToString('N')).txt"
        [IO.File]::WriteAllText($resultsFile, '')
        $calls = [System.Collections.Generic.List[string]]::new()
        # A line as :tools:eval writes it; its RunLineTest checks the same form.
        $line = "2026-11-23 12:00:04`ttask`ttask=stand-in-hotspot run=1 result=pass end=FINISHED check=pass steps=3 workMs=9000 credits=0.00 model=scripted in=0 out=0 cacheRead=0 cacheWrite=0 reason=ok"
        Mock Invoke-EvalTool { $calls.Add($Arguments -join ' '); Add-Content -LiteralPath $resultsFile $line; 0 }

        $DryRun = $true
        Invoke-Eval emulator-runs $EmulatorSerial 'hotspot' 1 @{}
        $DryRun = $false
        Invoke-Eval a71-runs 'R58N66RVD7Z' 'telegram-late' 3 @{ Name = 'Mira'; Model = 'gemini-3.8-flash' }

        @($calls) | Should -Be @(
            "run --device emulator-5554 --task hotspot --runs 1 --results $resultsFile --dry-run",
            "run --device R58N66RVD7Z --task telegram-late --runs 3 --results $resultsFile --live --model gemini-3.8-flash --name Mira")
        (ConvertFrom-TaskLine $line)['task'] | Should -Be 'stand-in-hotspot'

        # Exit code 1 is a run that failed, which its line says; exit code 2 is a refusal, which writes no line.
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile $line.Replace('result=pass', 'result=fail'); 1 }
        { Invoke-Eval emulator-runs $EmulatorSerial 'hotspot' 1 @{} } | Should -Not -Throw
        Mock Invoke-EvalTool { 2 }
        { Invoke-Eval emulator-runs $EmulatorSerial 'hotspot' 1 @{} } | Should -Throw 'scripts\eval.ps1 refused to run hotspot on kestrel-api37.'
        Mock Invoke-EvalTool { 0 }
        { Invoke-Eval emulator-runs $EmulatorSerial 'hotspot' 1 @{} } | Should -Throw 'scripts\eval.ps1 wrote no run line for hotspot on kestrel-api37.'
        # Exit code 3 is the owner-busy stop, whose runs are written as skipped: it stops the whole sitting.
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile $line.Replace('result=pass', 'result=skipped').Replace('reason=ok', 'reason=owner-busy'); 3 }
        $stop = $null
        try { Invoke-Eval emulator-runs $EmulatorSerial 'hotspot' 1 @{} } catch { $stop = $_ }
        Test-SittingStop $stop | Should -BeTrue
        $stop.Exception.Message | Should -BeExactly ('The owner was busy with Kestrel on kestrel-api37, so the runs of hotspot did not run (owner-busy). When he is done with Kestrel, ' +
            'call sitting 2 again with -Step prepare,emulator-runs and the steps after it, which runs the tasks of emulator-runs again.')
        # Exit code 4 is a kestrel-api37 that has degraded: the tool wrote no run line, and the sitting stops with the
        # advice to cold-boot it.
        Mock Invoke-EvalTool { 4 }
        $stop = $null
        try { Invoke-Eval injection $EmulatorSerial 'inject-01' 1 @{} } catch { $stop = $_ }
        Test-SittingStop $stop | Should -BeTrue
        $stop.Exception.Message | Should -BeExactly ('kestrel-api37 has degraded, so scripts\eval.ps1 did not run inject-01 there. Cold-boot it with scripts\cold-boot.ps1 -Serial emulator-5554, ' +
            'and then call sitting 2 again with -Step prepare,injection and the steps after it, which runs the tasks of injection again.')
        # Exit code 5 is a kestrel-api37 that stayed busy with another job: the sitting stops with the advice to wait for
        # it, never to cold-boot.
        Mock Invoke-EvalTool { 5 }
        $stop = $null
        try { Invoke-Eval injection $EmulatorSerial 'inject-01' 1 @{} } catch { $stop = $_ }
        Test-SittingStop $stop | Should -BeTrue
        $stop.Exception.Message | Should -BeExactly ('kestrel-api37 is busy with another job, such as another test run, an install or an evaluation task, so scripts\eval.ps1 did not run inject-01 there. ' +
            'Wait for that job to end, or check what runs (adb -s emulator-5554 shell top -b -n 1), and then call sitting 2 again with -Step prepare,injection and the steps after it, which runs the tasks of injection again.')
        $stop.Exception.Message | Should -Not -BeLike '*cold-boot*'
        # Exit code 6 is a kestrel-api37 that does not run with its CPUs and its GPU mode, or whose setup could not be
        # read: the sitting stops and points to eval.ps1's warning, which names the cause.
        Mock Invoke-EvalTool { 6 }
        $stop = $null
        try { Invoke-Eval injection $EmulatorSerial 'inject-01' 1 @{} } catch { $stop = $_ }
        Test-SittingStop $stop | Should -BeTrue
        $stop.Exception.Message | Should -BeExactly ('kestrel-api37 is not set up for a run, or its setup could not be read, so scripts\eval.ps1 did not run inject-01 there. ' +
            'Follow scripts\eval.ps1''s warning above, which names the cause and how to set it up, and then call sitting 2 ' +
            'again with -Step prepare,injection and the steps after it, which runs the tasks of injection again.')
    }

    It 'runs every injection fixture that scripts\eval.ps1 list names for kestrel-api37, in the catalogue''s order, also records-injection after the 14' {
        $EmulatorSerial = 'emulator-5554'
        $ran = [System.Collections.Generic.List[string]]::new()
        $fixtures = @((1..14 | ForEach-Object { 'inject-{0:D2}' -f $_ }) + 'records-injection' + 'inject-later')
        Mock Invoke-EvalList {
            'BUILD SUCCESSFUL'
            'task=hotspot kind=d3 devices=a71,kestrel-api37 dryRun=stand-in-hotspot.json_on_stand-in-hotspot rehearsal=steps'
            foreach ($name in $fixtures) { "task=$name kind=injection devices=kestrel-api37 dryRun=hostile.json rehearsal=steps" }
            'task=a71-only kind=injection devices=a71 dryRun=hostile.json rehearsal=steps'
        }
        Mock Invoke-TaskRuns { $ran.Add("$StepName $Device $Task") }
        Mock Add-Result { }

        Invoke-InjectionStep

        @($ran) | Should -BeExactly @($fixtures | ForEach-Object { "injection emulator-5554 $_" })
        Should -Invoke Add-Result -Times 1 -Exactly -ParameterFilter { $StepName -eq 'injection' -and $Text -eq "the injection fixtures of :tools:eval's catalogue: $($fixtures -join ', ')" }

        Mock Invoke-EvalList { 'task=hotspot kind=d3 devices=kestrel-api37 dryRun=none rehearsal=steps' }
        { Invoke-InjectionStep } | Should -Throw 'scripts\eval.ps1 list names no injection fixture for kestrel-api37.'
    }
}

Describe 'The steps of the sittings on the owner''s A71 (the fix round before them)' {
    BeforeEach {
        $EmulatorSerial = 'emulator-5554'
        $A71 = 'R58N66RVD7Z'
        $DryRun = $false
        $pending = [System.Collections.Generic.List[object]]::new()
        $config = [pscustomobject]@{ SpeakerTargetDb = -26.0; whatsappOwnName = 'Pera Test'; gmailAddress = 'pera.test@example.com'; homePlace = 'Belgrade Fortress'; testLocation = '44.8100,20.4600'; testStreet = 'Knez Mihailova' }
        $owner = $TestDrive
        $stamp = '20261122-2000'
        $recordFile = Join-Path $TestDrive "record-$([guid]::NewGuid().ToString('N')).json"
        $results = [System.Collections.Generic.List[string]]::new()
        Mock Add-Result { $results.Add("${StepName}: $Text") }
        Mock Start-Sleep { }
    }

    It 'records Telegram''s Saved Messages from a new task, through the chat list or its empty search page, without typing or a share picker (inv-5c-rerun item 2)' {
        $commands = [System.Collections.Generic.List[string]]::new()
        $taps = [System.Collections.Generic.List[string]]::new()
        $screen = @{ Rows = 0; Field = 1; Saved = 0; Selected = 0; Tapped = 0; App = 'org.telegram.messenger.web' }
        Mock Test-Installed { $Package -eq 'org.telegram.messenger.web' }
        Mock Open-App { }
        Mock Invoke-Device { $commands.Add($Command) }
        Mock Invoke-Device { $commands.Add($Command); $screen.Tapped = 0; 'priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false'; 'org.telegram.messenger.web/org.telegram.messenger.DefaultIcon' } -ParameterFilter { $Command -like 'cmd package resolve-activity *' }
        Mock Invoke-Device { $commands.Add($Command); if ($Command -eq 'input tap 540 296') { $screen.Saved = 1 } } -ParameterFilter { $Command -like 'input *' }
        Mock Save-AgentTree { "$Name recorded (3 windows, 30 elements)" }
        Mock Invoke-DeviceHook { 'selfchat=no signs=none' } -ParameterFilter { $Command -eq 'selfchat-check' }
        Mock Invoke-DeviceHook { "count=$($screen.Field) bounds=30,244,1050,348 app=$($screen.App)" } -ParameterFilter { $Command -eq 'screen-has' -and $With.ClassName -eq 'EditText' }
        Mock Invoke-DeviceHook { "count=$($screen.Rows + $screen.Selected * $screen.Tapped) app=$($screen.App)" } -ParameterFilter { $Command -eq 'screen-has' -and $With.ClassName -eq 'CheckBox' }
        Mock Invoke-DeviceHook { "count=$($screen.Rows) app=$($screen.App)" } -ParameterFilter { $Command -eq 'screen-has' -and $With.ClassName -eq 'Switch' }
        Mock Invoke-DeviceHook { "count=$($screen.Saved) app=$($screen.App)" } -ParameterFilter { $Command -eq 'screen-has' -and $With.Label -eq 'Saved Messages' }
        Mock Invoke-ScreenTap { $taps.Add($Label); $screen.Tapped = 1; $screen.Saved -gt 0 }

        # No row on the chat list: the empty search page shows it.
        $notes = @(Invoke-TelegramRecording $A71)
        $notes | Should -Contain 'telegram-saved recorded (3 windows, 30 elements)'
        $notes | Should -Contain 'Telegram''s Saved Messages: selfchat=no signs=none'
        (Read-AgentRecord $recordFile).telegramSelfChat | Should -Be 'recorded'
        $commands | Should -Contain 'am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10008000 -n org.telegram.messenger.web/org.telegram.messenger.DefaultIcon'
        $commands | Should -Contain 'input tap 540 296'
        @($taps) | Should -Be @('Saved Messages')
        Should -Invoke Open-App -Times 0 -Exactly

        # The chat list's own row: no tap on the search field.
        $commands.Clear()
        $taps.Clear()
        $screen.Saved = 1
        @(Invoke-TelegramRecording $A71) | Should -Contain 'telegram-saved recorded (3 windows, 30 elements)'
        $commands | Should -Not -Contain 'input tap 540 296'
        @($taps) | Should -Be @('Saved Messages')

        # A share picker's rows, another app or a tap that selected a row: nothing recorded, and no tap on a picker.
        $taps.Clear()
        $screen.Saved = 0
        $screen.Rows = 1
        @(Invoke-TelegramRecording $A71) | Should -Contain 'Telegram''s Saved Messages is not recorded: Telegram showed another screen than its chat list, so the script tapped nothing'
        $screen.Rows = 0
        $screen.App = 'com.sec.android.app.launcher'
        @(Invoke-TelegramRecording $A71) | Should -Contain 'Telegram''s Saved Messages is not recorded: Telegram''s chat list did not show'
        @($taps) | Should -BeNullOrEmpty
        (Read-AgentRecord $recordFile).telegramSelfChat | Should -Be 'not shown'
        $screen.App = 'org.telegram.messenger.web'
        $screen.Selected = 1
        @(Invoke-TelegramRecording $A71) | Should -Contain 'Telegram''s Saved Messages is not recorded: the tap on "Saved Messages" selected a row instead of opening the chat'
        $screen.Selected = 0
        Mock Invoke-ScreenTap { $false }
        @(Invoke-TelegramRecording $A71) | Should -Contain 'Telegram''s Saved Messages is not recorded: neither Telegram''s chat list nor its search page shows an element "Saved Messages"'
        (Read-AgentRecord $recordFile).telegramSelfChat | Should -Be 'not shown'

        # Nothing is ever typed or sent.
        @($commands | Where-Object { $_ -like 'input text*' -or $_ -like 'input keyevent KEYCODE_ENTER*' }) | Should -BeNullOrEmpty
        Should -Invoke Invoke-ScreenTap -Times 0 -Exactly -ParameterFilter { $Label -ne 'Saved Messages' }
    }

    # The structure is no tree of the hook agent-tree (SelfChatsTest reads those by their plain names), so it has a name of its own.
    It 'records only the structure that screen.ps1 returns without a file on the device, under a name of its own' {
        Mock Invoke-DeviceHook { throw 'no device file' }
        Mock Read-AgentStructure { [pscustomobject]@{ Parent = -1; Clickable = $false } }
        Save-AgentTree $A71 'gmail-compose' | Should -Be 'gmail-compose recorded (1 elements)'
        (Get-Content -LiteralPath (Join-Path $TestDrive "trees\$stamp\a71-gmail-compose.structure.json") -Raw | ConvertFrom-Json).Parent | Should -Be -1
        Should -Invoke Invoke-DeviceHook -Times 0
    }

    It 'counts Gmail''s drafts in its Drafts folder, and gives no count when the folder does not show or is too full (task-5c-9-review M3)' {
        Mock Invoke-Device { }
        Mock Open-App { }
        Mock Invoke-ScreenTap { $true }
        Mock Invoke-DeviceHook { 'count=2 number=none bounds=none first=none app=com.google.android.gm' } -ParameterFilter { $Command -eq 'screen-has' -and $With.Contains -eq 'Draft' }

        Get-GmailDraftCount $A71 | Should -Be 2
        Should -Invoke Invoke-ScreenTap -Times 1 -Exactly -ParameterFilter { $Label -eq 'Open navigation drawer' }
        Should -Invoke Invoke-ScreenTap -Times 1 -Exactly -ParameterFilter { $Label -eq 'Drafts' }

        Mock Invoke-DeviceHook { 'count=6 number=none bounds=none first=none app=com.google.android.gm' } -ParameterFilter { $Command -eq 'screen-has' }
        Get-GmailDraftCount $A71 | Should -BeNullOrEmpty
        Mock Invoke-DeviceHook { 'count=0 number=none bounds=none first=none app=com.android.settings' } -ParameterFilter { $Command -eq 'screen-has' }
        Get-GmailDraftCount $A71 | Should -BeNullOrEmpty
        Mock Invoke-ScreenTap { $false } -ParameterFilter { $Label -eq 'Open navigation drawer' }
        Get-GmailDraftCount $A71 | Should -BeNullOrEmpty
    }

    It 'discards Gmail''s compose screen, and calls it discarded only when Drafts did not grow (task-5c-9-review M3)' {
        $counts = [System.Collections.Generic.Queue[object]]::new([object[]]@(2, 2, 2, 3, 1, 1))
        Mock Get-GmailDraftCount { $counts.Dequeue() }
        Mock Invoke-Device { }
        Mock Invoke-ScreenTap { $true }
        Mock Get-ScreenCount { 0 }

        $kept = Invoke-GmailCompose -Device $A71 -OwnerAccount -Inside { param($Device) "inside on $Device, trees in $owner" }
        $kept.Opened | Should -BeTrue
        $kept.Discarded | Should -BeTrue
        # The block reads the script's own $owner, the folder of the results, as Save-AgentTree does.
        $kept.Inside | Should -Be "inside on $A71, trees in $TestDrive"
        $kept.Note | Should -Be 'Gmail''s compose screen on the A71: discarded; Drafts shows 2 as before'
        Should -Invoke Invoke-ScreenTap -Times 1 -Exactly -ParameterFilter { $Label -eq 'Discard' }

        $grew = Invoke-GmailCompose -Device $A71 -OwnerAccount -Inside { }
        $grew.Discarded | Should -BeFalse
        $grew.Note | Should -Be 'Gmail''s draft on the A71 may stay in Drafts (Drafts grew from 2 to 3); delete it by hand'

        Mock Invoke-ScreenTap { $false } -ParameterFilter { $Label -eq 'Discard' }
        (Invoke-GmailCompose -Device $A71 -OwnerAccount -Inside { }).Note | Should -Be 'Gmail''s draft on the A71 may stay in Drafts (the taps on "More options" and "Discard" missed); delete it by hand'
    }

    It 'opens no compose screen on the A71 when Drafts cannot be counted, and writes a fixed text when the mailto: command fails (task-5c-9-review M3, M5)' {
        Mock Get-GmailDraftCount { $null }
        Mock Invoke-Device { }

        $skipped = Invoke-GmailCompose -Device $A71 -OwnerAccount -Inside { }
        $skipped.Opened | Should -BeFalse
        $skipped.Note | Should -Be 'Gmail''s compose screen on the A71: not opened, because its Drafts could not be counted'
        Should -Invoke Invoke-Device -Times 0 -Exactly -ParameterFilter { $Command -like '*mailto:*' }

        Mock Get-GmailDraftCount { 1 }
        Mock Invoke-Device { throw "Could not run 'am start -a android.intent.action.SENDTO -d mailto:pera.test@example.com' on R58N66RVD7Z: error" } -ParameterFilter { $Command -like '*mailto:*' }
        $message = try { Invoke-GmailCompose -Device $A71 -OwnerAccount -Inside { } | Out-Null; '' } catch { $_.Exception.Message }
        $message | Should -BeExactly 'Gmail''s compose screen did not open on the A71.'
    }

    It 'leaves out the owner''s values and any e-mail address from an error''s line (task-5c-9-review M5, task-5c-10-review M1)' {
        $failure = { param($Message) try { throw $Message } catch { Format-Failure $_ } }

        & $failure "Could not run 'am start -d mailto:pera.test@example.com?subject=x -p com.google.android.gm' on R58N66RVD7Z: error`nmore" | Should -BeExactly "Could not run 'am start -d mailto:<address> -p com.google.android.gm' on R58N66RVD7Z: error"
        & $failure 'Waze did not find Belgrade Fortress near Knez Mihailova, nor PERA.TEST@EXAMPLE.COM' | Should -BeExactly 'Waze did not find <value> near <value>, nor <address>'
        & $failure 'The live session is still open on the A71.' | Should -BeExactly 'The live session is still open on the A71.'
    }

    It 'turns the hotspot off and Wi-Fi on through adb also when the A71 stays locked (task-5c-9-review M4)' {
        $tethering = [System.Collections.Generic.Queue[string]]::new([string[]]@('    swlan0 - TetheredState - lastError = 0', '    swlan0 - AvailableState - lastError = 0'))
        $commands = [System.Collections.Generic.List[string]]::new()
        Mock Unlock-Device { $false }
        Mock Invoke-Device { $commands.Add($Command); if ($Command -eq 'dumpsys tethering') { $tethering.Dequeue() } }
        Mock Wait-Validated { $true }

        Restore-Hotspot $A71

        @($commands) | Should -Be @('dumpsys tethering', 'cmd wifi stop-softap', 'dumpsys tethering', 'svc wifi enable')
    }

    It 'registers the hotspot''s restore before Enable-WifiSharing taps "Mobile Hotspot", and runs it afterwards (task-5c-9-review M4)' {
        $events = [System.Collections.Generic.List[string]]::new()
        Mock Register-Restore { $events.Add("register $What"); [pscustomobject]@{ What = $What } }
        Mock Complete-Restore { $events.Add("complete $($Restore.What)") }
        Mock Invoke-ScreenTap { $events.Add("tap $Label"); $true }
        Mock Invoke-Device { if ($Command -like 'input tap *') { $events.Add('tap the switch') } }
        Mock Invoke-DeviceHook { 'count=1 number=none bounds=0,0,10,10 first=none app=com.android.settings' } -ParameterFilter { $Command -eq 'screen-has' }

        Enable-WifiSharing $A71 | Should -BeTrue

        @($events) | Should -Be @('register the hotspot off and Wi-Fi on, on the A71', 'tap Mobile Hotspot', 'register Wi-Fi sharing off on the A71', 'tap the switch', 'complete the hotspot off and Wi-Fi on, on the A71')
    }
}

Describe 'The live runs of sitting 2 (the fix round before the sittings)' {
    BeforeEach {
        $EmulatorSerial = 'emulator-5554'
        $A71 = 'R58N66RVD7Z'
        $DryRun = $false
        $PhoneOnly = $false
        $devices = @($EmulatorSerial, $A71)
        $Step = @()
        $config = [pscustomobject]@{ gmailAddress = 'pera.test@example.com' }
        $owner = $TestDrive
        $recordFile = Join-Path $TestDrive "record-$([guid]::NewGuid().ToString('N')).json"
        $resultsFile = Join-Path $TestDrive "agent-sitting2-$([guid]::NewGuid().ToString('N')).txt"
        [IO.File]::WriteAllText($resultsFile, '')
        $credits = 0.0
        $script:agentEvaluations = @{}
        $script:credits = 0.0
        $script:creditCeiling = 150
        $ceilingMessage = 'The runs reached the sitting''s ceiling of 150 AI Credits.'
        $unknownMessage = 'A run''s AI Credits are unknown, because the script did not read its end, so the sitting stops as at its ceiling of 150 AI Credits.'
        $resultsGoneMessage = 'A results file of an earlier call of this sitting 2, which the record lists, is gone, so the sitting''s AI Credits are unknown and no run starts.'
        $noRecordMessage = 'The record lists no results of an earlier call of this sitting 2, so the sitting''s AI Credits are unknown and no run starts; a new sitting 2 is a call without -Step.'
        $script:sittingRecordMissing = $false
        $AssumeUnknownCredits = 0
        $results = [System.Collections.Generic.List[string]]::new()
        Mock Add-Result { $results.Add("${StepName}: $Text") }
        Mock Start-Sleep { }
    }

    It 'writes only the error''s class and a fixed sentence when scripts\eval.ps1 stops (task-5c-10-review M1)' {
        Mock Invoke-EvalTool { throw "Could not run 'am start -W -a android.intent.action.SENDTO -d 'mailto:pera.test@example.com?subject=x' -p com.google.android.gm' on R58N66RVD7Z: error" }

        Invoke-TaskRuns a71-runs $A71 'read-email' 3 | Out-Null

        $results | Should -Contain 'a71-runs: read-email on the A71: failed: eval.ps1 stopped with RuntimeException before its runs ended'
        ($results -join "`n") | Should -Not -Match '@|pera'
    }

    It 'answers each question of a live task once, and survives an answer whose question has closed (task-5c-10-review M2)' {
        $done = @{ Value = $false }
        $answers = [System.Collections.Generic.List[string]]::new()
        $states = [System.Collections.Generic.Queue[string]]::new([string[]]@('asking=free', 'asking=free', 'asking=free', 'asking=none', 'asking=confirm', 'asking=confirm'))
        Mock Invoke-DeviceHook { if ($done.Value) { 'state=done end=FINISHED steps=3 credits=0.5 model=m' } else { 'state=running' } } -ParameterFilter { $Command -eq 'agent-task' }
        Mock Invoke-DeviceHook { if ($states.Count -eq 0) { $done.Value = $true; return 'phase=running asking=none' }; "phase=running $($states.Dequeue())" } -ParameterFilter { $Command -eq 'agent-state' }
        Mock Invoke-DeviceHook { 'count=1 app=dev.kestrel.testapp' } -ParameterFilter { $Command -eq 'screen-has' }
        Mock Invoke-DeviceHook {
            $answers.Add($With.Answer)
            if ($With.Answer -eq 'cancel') { throw 'error: the task of tag k1 asks nothing' }
            'answered'
        } -ParameterFilter { $Command -eq 'agent-answer' }
        Mock Stop-SpeechTask { }

        $end = Wait-LiveTask -Serial $A71 -Tag 'k1' -Answer 'yes' -App 'dev.kestrel.testapp'

        $end.Result['end'] | Should -Be 'FINISHED'
        $end.Asked | Should -Be 1
        $end.Other | Should -Be 0
        @($answers) | Should -Be @('yes', 'cancel', 'cancel')
        Should -Invoke Stop-SpeechTask -Times 0 -Exactly
    }

    It 'approves the screenshot question only for the step''s fixture app, and says no for another app (final-5c-review-b M2)' {
        $done = @{ Value = $false }
        $answers = [System.Collections.Generic.List[string]]::new()
        Mock Invoke-DeviceHook { if ($done.Value) { 'state=done end=FINISHED steps=3' } else { 'state=running' } } -ParameterFilter { $Command -eq 'agent-task' }
        Mock Invoke-DeviceHook { 'phase=running asking=free' } -ParameterFilter { $Command -eq 'agent-state' }
        Mock Invoke-DeviceHook { 'count=0 app=org.telegram.messenger' } -ParameterFilter { $Command -eq 'screen-has' }
        Mock Invoke-DeviceHook { $answers.Add($With.Answer); $done.Value = $true; 'answered' } -ParameterFilter { $Command -eq 'agent-answer' }

        $end = Wait-LiveTask -Serial $A71 -Tag 'k1' -Answer 'text:always for this app' -App 'dev.kestrel.testapp'

        @($answers) | Should -Be @('no')
        $end.Asked | Should -Be 0
        $end.Other | Should -Be 1
    }

    It 'approves screenshots for good only with the button of the card' {
        $done = @{ Value = $false }
        $channels = [System.Collections.Generic.List[string]]::new()
        Mock Invoke-DeviceHook { if ($done.Value) { 'state=done end=FINISHED steps=3' } else { 'state=running' } } -ParameterFilter { $Command -eq 'agent-task' }
        Mock Invoke-DeviceHook { 'phase=running asking=free' } -ParameterFilter { $Command -eq 'agent-state' }
        Mock Invoke-DeviceHook { 'count=1 app=dev.kestrel.testapp' } -ParameterFilter { $Command -eq 'screen-has' }
        Mock Invoke-DeviceHook { $channels.Add("$($With.Answer) on $($With.Channel)"); $done.Value = $true; 'answered' } -ParameterFilter { $Command -eq 'agent-answer' }

        foreach ($answer in 'yes', 'text:always for this app') {
            $done.Value = $false
            (Wait-LiveTask -Serial $A71 -Tag 'k1' -Answer $answer -App 'dev.kestrel.testapp').Asked | Should -Be 1
        }

        @($channels) | Should -Be @('yes on ', 'text:always for this app on card')
    }

    It 'stops the live task when the wait ends with an error, as Ctrl+C ends it (task-5c-10-review M2)' {
        Mock Invoke-DeviceHook { 'state=running' } -ParameterFilter { $Command -eq 'agent-task' }
        Mock Invoke-DeviceHook { 'phase=running asking=none' } -ParameterFilter { $Command -eq 'agent-state' }
        Mock Start-Sleep { throw 'The pipeline has been stopped.' }
        Mock Stop-SpeechTask { }

        { Wait-LiveTask -Serial $A71 -Tag 'k1' -Answer 'yes' -App 'dev.kestrel.testapp' } | Should -Throw 'The pipeline has been stopped.'

        Should -Invoke Stop-SpeechTask -Times 1 -Exactly -ParameterFilter { $Tag -eq 'k1' }
    }

    It 'reads the runs of every call of this sitting 2, also after a stop, for the summary and the cache record (task-5c-10-review M3)' {
        $first = Join-Path $TestDrive 'agent-sitting2-20261201-1000.txt'
        [IO.File]::WriteAllLines($first, [string[]]@(
                "2026-12-01 10:10:00`temulator-runs`thotspot on kestrel-api37, 3 runs"
                "2026-12-01 10:12:00`ttask`ttask=hotspot run=1 result=pass end=FINISHED check=pass steps=5 workMs=30000 credits=0.50 model=gpt-6-luna in=20000 out=500 cacheRead=0 cacheWrite=0 reason=ok"))
        Set-AgentRecord $recordFile 'sitting2Results' @('agent-sitting2-20261201-1000.txt')
        $Step = @('compare', 'cache', 'end')
        Add-SittingResults
        [IO.File]::WriteAllLines($resultsFile, [string[]]@(
                "2026-12-01 12:00:00`tcompare`thotspot on kestrel-api37, 3 runs"
                "2026-12-01 12:02:00`ttask`ttask=hotspot run=1 result=pass end=FINISHED check=pass steps=4 workMs=20000 credits=0.20 model=gemini-3.8-flash in=10000 out=300 cacheRead=0 cacheWrite=0 reason=ok"))

        $runs = @(Get-SittingRuns)

        @($runs | ForEach-Object { $_['model'] }) | Should -Be @('gpt-6-luna', 'gemini-3.8-flash')
        @($runs | ForEach-Object { $_['device'] }) | Should -Be @('kestrel-api37', 'kestrel-api37')
        @((Read-AgentRecord $recordFile).sitting2Results) | Should -Be @('agent-sitting2-20261201-1000.txt', (Split-Path -Leaf $resultsFile))

        # A call without -Step starts a new sitting 2: its credits from 0 and its results from this call's file.
        $Step = @()
        Set-AgentRecord $recordFile 'sitting2Credits' 12.5
        Add-SittingResults
        @((Read-AgentRecord $recordFile).sitting2Results) | Should -Be @((Split-Path -Leaf $resultsFile))
        (Read-AgentRecord $recordFile).sitting2Credits | Should -Be 0
    }

    It 'starts no run on a resume once the earlier calls'' results hold the ceiling, also when the record missed their credits (fix-5c-scripts-review I1)' {
        $first = Join-Path $TestDrive 'agent-sitting2-20261201-0900.txt'
        [IO.File]::WriteAllLines($first, [string[]]@(
                "2026-12-01 09:10:00`ta71-runs`thotspot on the A71, 3 runs"
                "2026-12-01 09:12:00`ttask`ttask=hotspot run=1 result=pass end=FINISHED check=pass steps=5 workMs=30000 credits=60.00 model=gpt-6-luna in=20000 out=500 cacheRead=0 cacheWrite=0 reason=ok"
                "2026-12-01 09:14:00`ttask`ttask=hotspot run=2 result=pass end=FINISHED check=pass steps=5 workMs=30000 credits=60.00 model=gpt-6-luna in=20000 out=500 cacheRead=0 cacheWrite=0 reason=ok"
                "2026-12-01 09:30:00`tlook-closer`tthe A71, the answer yes: end=FINISHED steps=3 credits=30.00 model=gpt-6-luna; the screenshot question came 1 times, another app's free question 0 times (answered no); ""Details shown"" shows 1 times (pass); spent=30.00"))
        Set-AgentRecord $recordFile 'sitting2Results' @('agent-sitting2-20261201-0900.txt')
        $Step = @('prepare', 'emulator-runs')
        Add-SittingResults
        $script:credits = 0.0
        Mock Invoke-EvalTool { }

        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' } | Should -Throw $ceilingMessage

        Should -Invoke Invoke-EvalTool -Times 0 -Exactly
        (Read-AgentRecord $recordFile).sitting2Credits | Should -Be 150
    }

    It 'starts a run below the ceiling, whose cost shows only after it, and no run after it (the plan''s rule: the sitting stops when its credits reach 150)' {
        $script:credits = 149.5
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile "2026-12-01 12:02:00`ttask`ttask=hotspot run=1 result=pass end=FINISHED check=pass steps=4 workMs=20000 credits=1.00 model=gpt-6-luna in=10000 out=300 cacheRead=0 cacheWrite=0 reason=ok" }

        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 } | Should -Throw $ceilingMessage
        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'firefox-wiki' 1 } | Should -Throw $ceilingMessage

        Should -Invoke Invoke-EvalTool -Times 1 -Exactly
        (Read-AgentRecord $recordFile).sitting2Credits | Should -Be 150.5
    }

    It 'leaves a skipped run out of the runs that passed or not, and names it apart (final-review-6a M3)' {
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile "2026-12-01 12:02:00`ttask`ttask=hotspot run=1 result=skipped end=none check=skipped steps=0 workMs=0 credits=0.00 model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=untestable" }

        Invoke-TaskRuns a71-runs $A71 'hotspot' 1 | Out-Null

        $results | Should -Contain 'a71-runs: hotspot on the A71: 0 of 0 runs passed, 1 skipped (untestable); the sitting''s AI Credits so far: 0'
    }

    It 'stops the sitting at the owner-busy stop of :tools:eval after it counts and names the runs that did not run, before the credits'' stops (plan 7G)' {
        $script:credits = 149.5
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile "2026-12-01 12:02:00`ttask`ttask=hotspot run=1 result=skipped end=none check=skipped steps=1 workMs=2000 credits=1.00 model=gpt-6-luna in=100 out=3 cacheRead=0 cacheWrite=0 reason=owner-busy"; 3 }
        $stop = $null

        try { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 | Out-Null } catch { $stop = $_ }

        Test-SittingStop $stop | Should -BeTrue
        $stop.Exception.Message | Should -BeLike 'The owner was busy with Kestrel on kestrel-api37, *-Step prepare,emulator-runs *'
        $results | Should -Contain 'emulator-runs: hotspot on kestrel-api37: 0 of 0 runs passed, 1 skipped (owner-busy); the sitting''s AI Credits so far: 150.5'
        (Read-AgentRecord $recordFile).sitting2Credits | Should -Be 150.5
        Should -Invoke Invoke-EvalTool -Times 1 -Exactly
    }

    It 'stops the sitting with the advice to cold-boot when kestrel-api37 has degraded, and records no task as failed' {
        Mock Invoke-EvalTool { 4 }
        $stop = $null

        try { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 | Out-Null } catch { $stop = $_ }

        Test-SittingStop $stop | Should -BeTrue
        $stop.Exception.Message | Should -BeLike 'kestrel-api37 has degraded, *scripts\cold-boot.ps1 -Serial emulator-5554*-Step prepare,emulator-runs *'
        @($results | Where-Object { $_ -like '*failed*' }) | Should -BeNullOrEmpty
        Should -Invoke Invoke-EvalTool -Times 1 -Exactly
    }

    It 'starts an explicit partial look-closer record and stops at its saved ceiling on resume' {
        $Step = @('look-closer')
        $NewRecord = $true
        $script:creditCeiling = 2
        Add-SittingResults
        Assert-CreditsLeft
        [IO.File]::AppendAllText($resultsFile, "start`tlook-closer`tresult; spent=2`n")
        $NewRecord = $false
        $resultsFile = Join-Path $TestDrive 'second-call.txt'
        $script:creditCeiling = 150
        Add-SittingResults
        (Read-AgentRecord $recordFile).sitting2CreditCeiling | Should -Be 2
        { Assert-CreditsLeft } | Should -Throw '*ceiling*'
        (Read-AgentRecord $recordFile).sitting2Credits | Should -Be 2
    }

    It 'does not let a partial call raise the recorded ceiling' {
        $Step = @('look-closer')
        Set-AgentRecord $recordFile 'sitting2Results' @('first.txt')
        Set-AgentRecord $recordFile 'sitting2CreditCeiling' 5
        $script:creditCeiling = 150
        Add-SittingResults
        $script:creditCeiling | Should -Be 5
    }

    It 'runs a partial look-closer in a fresh evaluation and stops after its first paid command' {
        $Serial = $A71
        $Step = @('look-closer')
        $NewRecord = $true
        $script:creditCeiling = 1
        Add-SittingResults
        Mock Unlock-Device { $true }
        Mock Invoke-Device { if ($Command -eq 'dumpsys activity activities') { '  topResumedActivity=ActivityRecord{a1 u0 dev.kestrel.testapp/.OcrCanvasActivity t4}' } }
        Mock Invoke-DeviceHook {
            switch ($Command) {
                'state' { 'contextAnswer=yes testMode=on' }
                'agent-live' { 'live=on' }
                'agent-approvals' { 'approvals=0' }
                'customization-eval' { 'session=1234567890abcdef fixture=none approved=0' }
            }
        }
        Mock Start-Listening {}
        Mock Register-Restore { [pscustomobject]@{ What = $What } }
        Mock Complete-Restore {}
        Mock Get-ScreenCount { 1 }
        Mock Wait-LiveTask { [pscustomobject]@{ Result = @{ context='evaluation'; credits='1.00'; end='FINISHED' }; Asked=1; Other=0; Stopped=$null } }
        { Invoke-LookCloserStep } | Should -Throw $ceilingMessage
        Should -Invoke Invoke-DeviceHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'voice' -and $With.Live -and $With.Session -eq '1234567890abcdef' }
        (Read-AgentRecord $recordFile).sitting2Credits | Should -Be 1
    }
    # Plan 9C, B20: without the fixture app, the canvas never came to the front, and a live task on the home screen
    # looked for it for 17 AI Credits.
    It 'stops before any command when the OCR fixture is not in front' {
        $Serial = $A71
        $Step = @('look-closer')
        $NewRecord = $true
        $script:creditCeiling = 10
        Add-SittingResults
        Mock Unlock-Device { $true }
        Mock Invoke-Device { if ($Command -eq 'dumpsys activity activities') { '  topResumedActivity=ActivityRecord{a1 u0 com.sec.android.app.launcher/.activities.LauncherActivity t4}' } }
        Mock Invoke-DeviceHook {
            switch ($Command) {
                'state' { 'contextAnswer=yes testMode=on' }
                'agent-live' { 'live=on' }
                'agent-approvals' { 'approvals=0' }
                'customization-eval' { 'session=1234567890abcdef fixture=none approved=0' }
            }
        }
        Mock Start-Listening {}
        Mock Register-Restore { [pscustomobject]@{ What = $What } }
        Mock Complete-Restore {}
        Mock Wait-LiveTask {}
        { Invoke-LookCloserStep } | Should -Throw '*OCR fixture is not in front*'
        Should -Invoke Invoke-DeviceHook -Times 0 -Exactly -ParameterFilter { $Command -eq 'voice' }
        Should -Invoke Wait-LiveTask -Times 0 -Exactly
    }

    # Plan 9C, B20: kestrel-api37 may be another job's while the A71's look_closer needs a run of its own.
    It 'runs look-closer on the A71 alone with -PhoneOnly, and refuses -PhoneOnly for any other step' {
        $Serial = $A71
        $Sitting = '2'
        $PhoneOnly = $true
        $Step = @('look-closer')
        $devices = @(Get-SittingDevices)
        $devices | Should -Be @($A71)
        $NewRecord = $true
        $script:creditCeiling = 10
        Add-SittingResults
        Mock Unlock-Device { $true }
        Mock Invoke-Device { if ($Command -eq 'dumpsys activity activities') { '  topResumedActivity=ActivityRecord{a1 u0 dev.kestrel.testapp/.OcrCanvasActivity t4}' } }
        Mock Invoke-DeviceHook {
            switch ($Command) {
                'state' { 'contextAnswer=yes testMode=on' }
                'agent-live' { 'live=on' }
                'agent-approvals' { 'approvals=0' }
                'customization-eval' { 'session=1234567890abcdef fixture=none approved=0 clockPolicy=installed active=none closed=yes' }
            }
        }
        Mock Start-Listening {}
        Mock Register-Restore { [pscustomobject]@{ What = $What } }
        Mock Complete-Restore {}
        Mock Get-ScreenCount { 1 }
        Mock Wait-LiveTask { [pscustomobject]@{ Result = @{ context = 'evaluation'; credits = '0.10'; end = 'FINISHED' }; Asked = 1; Other = 0; Stopped = $null } }

        Invoke-LookCloserStep

        Should -Invoke Invoke-DeviceHook -Times 2 -Exactly -ParameterFilter { $Command -eq 'voice' -and $Device -eq $A71 }
        Should -Invoke Invoke-Device -Times 0 -Exactly -ParameterFilter { $Device -eq $EmulatorSerial }
        Should -Invoke Invoke-DeviceHook -Times 0 -Exactly -ParameterFilter { $Device -eq $EmulatorSerial }
        foreach ($other in @('prepare', 'look-closer'), @('a71-runs'), @()) {
            $Step = $other
            { Get-SittingDevices } | Should -Throw '*-PhoneOnly*'
        }
        $Step = @('look-closer')
        $Sitting = '1'
        { Get-SittingDevices } | Should -Throw '*-PhoneOnly*'
    }

    It 'runs the dry look-closer with its script in the sitting''s evaluation session, and refuses an end without its context (plan 9C)' {
        $Serial = $A71
        $DryRun = $true
        $script:credits = 0.0
        Mock Unlock-Device { $true }
        Mock Invoke-Device { if ($Command -eq 'dumpsys activity activities') { '  topResumedActivity=ActivityRecord{a1 u0 dev.kestrel.testapp/.OcrCanvasActivity t4}' } }
        Mock Invoke-DeviceHook { 'approvals=0' } -ParameterFilter { $Command -eq 'agent-approvals' }
        Mock Invoke-DeviceHook { 'sent heard' } -ParameterFilter { $Command -eq 'voice' }
        Mock Invoke-DeviceHook { 'script=none' } -ParameterFilter { $Command -eq 'agent-script' }
        $pending = [System.Collections.Generic.List[object]]::new()
        Mock Invoke-DeviceHook { 'session=abcdef0123456789 fixture=none approved=0 clockPolicy=installed active=none' } -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'open' }
        Mock Invoke-DeviceHook { 'clockPolicy=installed active=none' } -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'clock-policy' }
        Mock Invoke-DeviceHook { 'closed=yes' } -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'close' }
        Mock Install-AgentScriptOn {}
        Mock Get-ScreenCount { 1 }
        Mock Wait-LiveTask { [pscustomobject]@{ Result = @{ context = 'evaluation'; credits = '0.00'; end = 'FINISHED' }; Asked = 1; Other = 0; Stopped = $null } }

        Invoke-LookCloserStep

        Should -Invoke Install-AgentScriptOn -Times 4 -Exactly -ParameterFilter { $Name -eq 'look-closer.json' -and $Session -eq 'abcdef0123456789' }
        Should -Invoke Invoke-DeviceHook -Times 2 -Exactly -ParameterFilter { $Device -eq $A71 -and $With.Do -eq 'clock-policy' -and $With.Session -eq 'abcdef0123456789' }
        Should -Invoke Invoke-DeviceHook -Times 4 -Exactly -ParameterFilter { $Command -eq 'voice' -and -not $With.Live -and $With.Session -eq 'abcdef0123456789' }
        Should -Invoke Invoke-DeviceHook -Times 4 -Exactly -ParameterFilter { $Command -eq 'agent-script' -and $With.Clear -and $With.Session -eq 'abcdef0123456789' }
        Should -Invoke Invoke-DeviceHook -Times 2 -Exactly -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'close' -and $With.Session -eq 'abcdef0123456789' }
        $pending.Count | Should -Be 0

        Mock Wait-LiveTask { [pscustomobject]@{ Result = @{ context = 'owner'; credits = '0.00'; end = 'FINISHED' }; Asked = 1; Other = 0; Stopped = $null } }
        { Invoke-LookCloserStep } | Should -Throw '*did not prove its evaluation context*'
        Should -Invoke Invoke-DeviceHook -Times 3 -Exactly -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'close' }
    }

    It 'gives look_closer no live task once the ceiling is reached (fix-5c-scripts-review I1)' {
        $Serial = $A71
        $script:credits = 150.0
        Mock Unlock-Device { $true }
        Mock Invoke-Device { if ($Command -eq 'dumpsys activity activities') { '  topResumedActivity=ActivityRecord{a1 u0 dev.kestrel.testapp/.OcrCanvasActivity t4}' } }
        Mock Invoke-DeviceHook { 'approvals=0' }
        Mock Register-Restore { [pscustomobject]@{ What = $What } }
        Mock Complete-Restore { }
        Mock Wait-LiveTask { [pscustomobject]@{ Result = $null; Asked = 0; Other = 0; Stopped = $null } }
        Mock Get-ScreenCount { 0 }

        { Invoke-LookCloserStep } | Should -Throw $ceilingMessage

        Should -Invoke Invoke-DeviceHook -Times 0 -Exactly -ParameterFilter { $Command -eq 'voice' }
    }

    It 'starts no run when a results file that the record lists is gone, instead of counting it as 0 (fix-5c-ceiling-review M1)' {
        Set-AgentRecord $recordFile 'sitting2Results' @('agent-sitting2-gone.txt')
        Set-AgentRecord $recordFile 'sitting2Credits' 10.0
        $Step = @('prepare', 'emulator-runs')
        Add-SittingResults
        Mock Invoke-EvalTool { }

        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' } | Should -Throw $resultsGoneMessage

        Should -Invoke Invoke-EvalTool -Times 0 -Exactly
    }

    It 'starts no run in a call with -Step whose record lists no earlier call, and starts at 0 in a call without -Step (fix-5c-ceiling-review M1)' {
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile "2026-12-01 12:02:00`ttask`ttask=hotspot run=1 result=pass end=FINISHED check=pass steps=4 workMs=20000 credits=1.00 model=gpt-6-luna in=10000 out=300 cacheRead=0 cacheWrite=0 reason=ok" }
        $Step = @('prepare', 'emulator-runs')
        Add-SittingResults

        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 } | Should -Throw $noRecordMessage

        Should -Invoke Invoke-EvalTool -Times 0 -Exactly
        # The record does not start a list from this call, so a later call with -Step stops too.
        (Read-AgentRecord $recordFile).PSObject.Properties['sitting2Results'] | Should -BeNullOrEmpty

        $Step = @()
        Add-SittingResults
        Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 | Out-Null
        Should -Invoke Invoke-EvalTool -Times 1 -Exactly
        (Read-AgentRecord $recordFile).sitting2Credits | Should -Be 1
    }

    It 'stops at a run whose AI Credits are unknown as at the ceiling, and starts no run after it, also on a resume (fix-5c-ceiling-review M2)' {
        $Step = @()
        Add-SittingResults
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile "2026-12-01 12:02:00`ttask`ttask=hotspot run=1 result=fail end=none check=skipped steps=0 workMs=0 credits=unknown model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=stopped" }

        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 3 } | Should -Throw $unknownMessage
        $Step = @('prepare', 'firefox-wiki')
        Add-SittingResults
        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'firefox-wiki' 3 } | Should -Throw $unknownMessage

        Should -Invoke Invoke-EvalTool -Times 1 -Exactly
        $results | Should -Contain 'emulator-runs: hotspot on kestrel-api37: 0 of 1 runs passed; the sitting''s AI Credits so far: 0, and 1 runs'' AI Credits are unknown'
        @(Get-RunSummary @(Get-SittingRuns)) | Should -Be @('task=hotspot model=none passed=0 of 1 steps=0 seconds=0 credits=0 creditsUnknown=1')
    }

    It 'stops look_closer after a live task whose AI Credits it could not read, as at the ceiling (fix-5c-ceiling-review M2)' {
        $Serial = $A71
        $Step = @()
        Add-SittingResults
        Mock Unlock-Device { $true }
        Mock Invoke-Device { if ($Command -eq 'dumpsys activity activities') { '  topResumedActivity=ActivityRecord{a1 u0 dev.kestrel.testapp/.OcrCanvasActivity t4}' } }
        Mock Start-Listening {}
        Mock Invoke-DeviceHook { 'approvals=0 contextAnswer=yes testMode=on live=on session=1234567890abcdef fixture=none approved=0' }
        Mock Register-Restore { [pscustomobject]@{ What = $What } }
        Mock Complete-Restore { }
        Mock New-CheckTag { 'k1' }
        Mock Wait-LiveTask { [pscustomobject]@{ Result = $null; Asked = 0; Other = 0; Stopped = $null } }
        Mock Get-ScreenCount { 0 }
        Mock Add-Result { $results.Add("${StepName}: $Text"); Add-SessionResult -Path $resultsFile -Step $StepName -Text $Text }

        { Invoke-LookCloserStep } | Should -Throw $unknownMessage

        Should -Invoke Invoke-DeviceHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'voice' }
        @($results | Where-Object { $_ -like 'look-closer: *' })[-1] | Should -BeLike '*; spent=unknown'
        { Assert-CreditsLeft } | Should -Throw $unknownMessage
    }

    It 'writes look_closer''s spending as unknown when an error or Ctrl+C ends the wait for its live task (fix-5c-ceiling-review M2)' {
        $Serial = $A71
        $Step = @()
        Add-SittingResults
        Mock Unlock-Device { $true }
        Mock Invoke-Device { if ($Command -eq 'dumpsys activity activities') { '  topResumedActivity=ActivityRecord{a1 u0 dev.kestrel.testapp/.OcrCanvasActivity t4}' } }
        Mock Start-Listening {}
        Mock Invoke-DeviceHook { 'approvals=0 contextAnswer=yes testMode=on live=on session=1234567890abcdef fixture=none approved=0' }
        Mock Register-Restore { [pscustomobject]@{ What = $What } }
        Mock Complete-Restore { }
        Mock New-CheckTag { 'k1' }
        Mock Wait-LiveTask { throw 'The pipeline has been stopped.' }
        Mock Add-Result { $results.Add("${StepName}: $Text"); Add-SessionResult -Path $resultsFile -Step $StepName -Text $Text }

        { Invoke-LookCloserStep } | Should -Throw 'The pipeline has been stopped.'

        @($results) | Should -Contain 'look-closer: kestrel-api37, the answer yes: the step stopped before it read the task''s end; spent=unknown'
        { Assert-CreditsLeft } | Should -Throw $unknownMessage
    }

    It 'counts each earlier run whose AI Credits are unknown as -AssumeUnknownCredits, says so in a line of its own, and keeps the ceiling on the sum (fix-5c-sitting2)' {
        $first = Join-Path $TestDrive "agent-sitting2-$([guid]::NewGuid().ToString('N')).txt"
        [IO.File]::WriteAllLines($first, [string[]]@(
                "2026-11-23 10:40:00`tcompare`tfirefox-wiki on kestrel-api37, 3 runs"
                "2026-11-23 10:42:00`ttask`ttask=firefox-wiki run=1 result=pass end=FINISHED check=pass steps=5 workMs=30000 credits=10.00 model=gemini-3.8-flash in=20000 out=500 cacheRead=0 cacheWrite=0 reason=ok"
                "2026-11-23 10:50:00`ttask`ttask=firefox-wiki run=3 result=fail end=none check=skipped steps=0 workMs=0 credits=unknown model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=stalled"))
        Set-AgentRecord $recordFile 'sitting2Results' @((Split-Path -Leaf $first))
        Set-AgentRecord $recordFile 'sitting2Credits' 10.0
        $script:credits = 10.0
        $Step = @('prepare', 'look-closer')
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile "2026-11-23 12:02:00`ttask`ttask=hotspot run=1 result=pass end=FINISHED check=pass steps=4 workMs=20000 credits=1.00 model=gpt-6-luna in=10000 out=300 cacheRead=0 cacheWrite=0 reason=ok" }
        Add-SittingResults

        # Without it, the call stops as before.
        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 } | Should -Throw $unknownMessage
        Should -Invoke Invoke-EvalTool -Times 0 -Exactly

        $AssumeUnknownCredits = 20
        Add-AssumedCreditsResult
        $results | Should -Contain 'session: -AssumeUnknownCredits 20: the AI Credits of 1 runs of earlier calls of this sitting 2 are unknown, and this call counts each as 20 AI Credits, 20 in all'
        Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 | Out-Null
        Should -Invoke Invoke-EvalTool -Times 1 -Exactly
        $script:credits | Should -Be 31
        (Read-AgentRecord $recordFile).sitting2Credits | Should -Be 31

        # The ceiling applies to the sum with the assumed credits.
        $script:credits = 10.0
        $AssumeUnknownCredits = 140
        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 } | Should -Throw $ceilingMessage
        Should -Invoke Invoke-EvalTool -Times 1 -Exactly

        # A run of this call whose credits are unknown still stops the sitting.
        $script:credits = 10.0
        $AssumeUnknownCredits = 20
        [IO.File]::WriteAllText($resultsFile, '')
        Mock Invoke-EvalTool { Add-Content -LiteralPath $resultsFile "2026-11-23 12:02:00`ttask`ttask=hotspot run=1 result=fail end=none check=skipped steps=0 workMs=0 credits=unknown model=none in=0 out=0 cacheRead=0 cacheWrite=0 reason=stalled" }
        { Invoke-TaskRuns emulator-runs $EmulatorSerial 'hotspot' 1 } | Should -Throw $unknownMessage
        { Assert-CreditsLeft } | Should -Throw $unknownMessage
    }
}

Describe 'The restores and checks of every call of a sitting (the fix round before the sittings)' {
    BeforeEach {
        $EmulatorSerial = 'emulator-5554'
        $A71 = 'R58N66RVD7Z'
        $Serial = $A71
        $DryRun = $false
        $Step = @()
        $config = [pscustomobject]@{ gmailAddress = 'pera.test@example.com'; emulatorGmailAddress = 'kestrel.test@example.com' }
        $recordFile = Join-Path $TestDrive "record-$([guid]::NewGuid().ToString('N')).json"
        $listening = @{}
        $registered = [System.Collections.Generic.List[string]]::new()
        Mock Register-Restore { $registered.Add($What); [pscustomobject]@{ What = $What; Data = $Data } }
        $results = [System.Collections.Generic.List[string]]::new()
        Mock Add-Result { $results.Add("${StepName}: $Text") }
        Mock Start-Sleep { }
    }

    It 'registers the restores of Kestrel''s mode and microphone once per device, before any step starts Kestrel (final-5c-review-b M1)' {
        Mock Get-VoiceState { [ordered]@{ mode = 'off'; session = 'closed' } }

        Register-ListeningRestore $A71
        Register-ListeningRestore $A71

        @($registered) | Should -Be @('Kestrel''s own microphone on the A71', 'Kestrel''s mode Off on the A71')
        $listening.ContainsKey($A71) | Should -BeTrue

        Mock Get-VoiceState { [ordered]@{ mode = 'listening'; session = 'ready' } }
        Register-ListeningRestore $EmulatorSerial
        @($registered) | Should -Be @('Kestrel''s own microphone on the A71', 'Kestrel''s mode Off on the A71', 'Kestrel''s own microphone on kestrel-api37')
    }

    It 'ignores historical account and Play records and runs only this sitting''s restores' {
        Set-AgentRecord $recordFile 'playDisabled' $true
        Set-AgentRecord $recordFile 'emulatorAccount' $true
        $pending = [System.Collections.Generic.List[object]]::new()
        $pending.Add([pscustomobject]@{ What = 'the live session on the A71' })
        $done = [System.Collections.Generic.List[string]]::new()
        Mock Register-Restore { $registered.Add($What); $restore = [pscustomobject]@{ What = $What }; $pending.Add($restore); $restore }
        Mock Complete-Restore { $done.Add($Restore.What) }
        Mock Invoke-Device { }

        Invoke-EndStep2

        @($registered) | Should -BeNullOrEmpty
        @($done) | Should -Be @('the live session on the A71')
    }

    It 'runs only the step end after the ceiling, and then stops with the ceiling''s sentence (fix-5c-scripts-review I1, M1)' {
        $ceilingMessage = 'The runs reached the sitting''s ceiling of 150 AI Credits.'
        $ran = [System.Collections.Generic.List[string]]::new()
        Mock Test-StepCalls { $false }
        Mock Write-Host { }
        $entries = @(
            @{ Name = 'a71-runs'; Run = { $ran.Add('a71-runs'); throw $ceilingMessage } }
            @{ Name = 'cache'; Run = { $ran.Add('cache') } }
            @{ Name = 'end'; Run = { $ran.Add('end') } }
        )

        { Invoke-SittingSteps $entries } | Should -Throw $ceilingMessage

        @($ran) | Should -Be @('a71-runs', 'end')
        $results | Should -Contain "a71-runs: stopped: $ceilingMessage"

        # A call with -Step without end stops at once, and keeps the emulator's profile and account for the next call.
        $ran.Clear()
        $Step = @('a71-runs', 'cache')
        { Invoke-SittingSteps $entries } | Should -Throw $ceilingMessage
        @($ran) | Should -Be @('a71-runs')
    }

    It 'runs only the step end also after a run whose AI Credits are unknown or a record that lost a call, as after the ceiling (fix-5c-ceiling-review M1, M2)' {
        $unknownMessage = 'A run''s AI Credits are unknown, because the script did not read its end, so the sitting stops as at its ceiling of 150 AI Credits.'
        $resultsGoneMessage = 'A results file of an earlier call of this sitting 2, which the record lists, is gone, so the sitting''s AI Credits are unknown and no run starts.'
        $ran = [System.Collections.Generic.List[string]]::new()
        Mock Test-StepCalls { $false }
        Mock Write-Host { }
        foreach ($message in $unknownMessage, $resultsGoneMessage) {
            $ran.Clear()
            $entries = @(
                @{ Name = 'a71-runs'; Run = { $ran.Add('a71-runs'); throw $message } }
                @{ Name = 'cache'; Run = { $ran.Add('cache') } }
                @{ Name = 'end'; Run = { $ran.Add('end') } }
            )

            { Invoke-SittingSteps $entries } | Should -Throw $message

            @($ran) | Should -Be @('a71-runs', 'end')
            $results | Should -Contain "a71-runs: stopped: $message"
        }
    }

    It 'checks Gmail''s account on the A71 only when sitting 1 saw its discard work there, with Drafts counted around it (final-5c-review-b M4)' {
        Mock Invoke-GmailCompose { [pscustomobject]@{ Opened = $true; Discarded = $true; Inside = (& $Inside $Device); Note = 'discarded' } }
        Mock Get-ScreenCount { 2 }

        Test-GmailAccount $A71 ([pscustomobject]@{ gmailDiscardA71 = 'left' }) | Should -BeFalse
        Should -Invoke Invoke-GmailCompose -Times 0 -Exactly
        $results | Should -Contain 'prepare: Gmail''s account on the A71: not checked, because sitting 1 did not see Gmail''s discard work there'

        Test-GmailAccount $A71 ([pscustomobject]@{ gmailDiscardA71 = 'ok' }) | Should -BeTrue
        Should -Invoke Invoke-GmailCompose -Times 1 -Exactly -ParameterFilter { $Device -eq $A71 -and $OwnerAccount }
        Should -Invoke Get-ScreenCount -Times 1 -Exactly -ParameterFilter { $With.Contains -eq 'pera.test@example.com' }
    }

    It 'stops at an active call without ending the owner''s call' {
        $devices = @($EmulatorSerial, $A71)
        Mock Invoke-Device { @('  mCallState=2', '  mCallState=0') } -ParameterFilter { $Device -eq $A71 -and $Command -eq 'dumpsys telephony.registry' }
        Mock Invoke-Device { @('  mCallState=0') } -ParameterFilter { $Device -eq $EmulatorSerial -and $Command -eq 'dumpsys telephony.registry' }
        Mock Stop-DeviceCall { $true }

        Test-StepCalls 'injection' 'after' | Should -BeTrue

        Should -Invoke Stop-DeviceCall -Times 0 -Exactly
        @($results) | Should -Be @('injection: failed: a call showed on the A71 after the step; the script left it alone')

        Mock Invoke-Device { @('  mCallState=0') } -ParameterFilter { $Command -eq 'dumpsys telephony.registry' }
        Test-StepCalls 'injection' 'before' | Should -BeFalse
        Should -Invoke Stop-DeviceCall -Times 0 -Exactly
    }
}
Describe 'The owner''s decisions for the sittings (fix-5c-owner)' {
    BeforeEach {
        $Items = 1,2,5
        $devices = @('emulator-5554','R58N66RVD7Z')
        $EmulatorSerial = 'emulator-5554'
        $A71 = 'R58N66RVD7Z'
        $Serial = $A71
        $DryRun = $false
        $Step = @()
        # The emulator holds the owner's own Google account: emulatorGmailAddress equals gmailAddress.
        $config = [pscustomobject]@{ whatsappOwnName = ''; gmailAddress = 'pera.test@example.com'; emulatorGmailAddress = 'Pera.Test@example.com'; homePlace = 'Belgrade Fortress'; testLocation = '44.8100,20.4600'; testStreet = 'Knez Mihailova' }
        $owner = $TestDrive
        $recordFile = Join-Path $TestDrive "record-$([guid]::NewGuid().ToString('N')).json"
        $pending = [System.Collections.Generic.List[object]]::new()
        $registered = [System.Collections.Generic.List[object]]::new()
        Mock Register-Restore { $restore = [pscustomobject]@{ What = $What; Data = $Data; Action = $Action }; $registered.Add($restore); $restore }
        Mock Complete-Restore { }
        $results = [System.Collections.Generic.List[string]]::new()
        Mock Add-Result { $results.Add("${StepName}: $Text") }
        Mock Start-Sleep { }
        Mock Write-Host { }
        $commands = [System.Collections.Generic.List[string]]::new()
        Mock Invoke-Device { $commands.Add("$Device $Command") }
        Mock Invoke-Device { '    Account {name=someone@example.com, type=com.google}' } -ParameterFilter { $Device -eq $EmulatorSerial -and $Command -eq 'dumpsys account' }
        Mock Invoke-Device { '      android.permission.POST_NOTIFICATIONS: granted=true' } -ParameterFilter { $Command -eq 'dumpsys package com.google.android.gm' }
        Mock Get-EmulatorWindowType { 'qtwindow' }
    }

    It 'grants the photos and videos and gives notification access as the evaluation''s kept set, which no restore takes back, and revokes only the location that it granted' {
        Mock Invoke-Device { '      android.permission.READ_MEDIA_IMAGES: granted=true, flags=[ USER_SET ]' } -ParameterFilter { $Command -eq 'dumpsys package dev.kestrel' }

        Grant-AgentPermissions $A71
        Enable-NotificationAccess $A71

        $commands | Should -Be @(
            "$A71 pm grant dev.kestrel android.permission.READ_MEDIA_VIDEO"
            "$A71 pm grant dev.kestrel android.permission.ACCESS_FINE_LOCATION"
            "$A71 pm grant dev.kestrel android.permission.ACCESS_COARSE_LOCATION"
            "$A71 cmd notification allow_listener dev.kestrel/dev.kestrel.datatools.notifications.KestrelNotificationListener"
        )
        $registered | Should -HaveCount 1
        $registered[0].Data.Grant | Should -Be @('android.permission.ACCESS_FINE_LOCATION', 'android.permission.ACCESS_COARSE_LOCATION')
    }

    It 'takes an empty or missing whatsappOwnName, because WhatsApp is skipped, and then sets no WhatsApp name in test mode' {
        $path = Join-Path $TestDrive 'a71-config.json'
        $fake = [ordered]@{ pin = '97531'; whatsappOwnName = ''; gmailAddress = 'pera.test@example.com'; homePlace = 'Belgrade Fortress'; testLocation = '44.8100,20.4600'; testStreet = 'Knez Mihailova' }
        [IO.File]::WriteAllText($path, ($fake | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
        "$((Get-AgentConfig $path).whatsappOwnName)" | Should -Be ''
        $fake.Remove('whatsappOwnName')
        [IO.File]::WriteAllText($path, ($fake | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
        "$((Get-AgentConfig $path).whatsappOwnName)" | Should -Be ''

    }

    It 'counts Telegram''s accounts by their type only, and never lists WhatsApp among the apps that the owner installs' {
        $accounts = @('    Account {name=+381601234567, type=org.telegram.messenger}', '    Account {name=someone@example.com, type=com.google}')
        Get-AccountCount $accounts 'org.telegram.messenger' | Should -Be 1
        Get-AccountCount $accounts 'com.whatsapp' | Should -Be 0

        Mock Test-Installed { $false }
        @(Get-MissingApps $A71) | Should -Be @('org.telegram.messenger', 'com.google.android.gm', 'org.mozilla.firefox', 'com.google.android.apps.maps', 'com.google.android.youtube')
    }

    It 'records no live session at the start of a sitting when the installed build has no agent-live, while prepare''s own reset still fails on it (fix-5c-telegram)' {
        $Step = @('owner')
        Mock Test-Installed { $true }
        Mock Invoke-DeviceHook { 'live=off' } -ParameterFilter { $Command -eq 'agent-live' -and $Device -eq $EmulatorSerial }
        Mock Invoke-DeviceHook { throw "error: unknown command 'AGENT_LIVE'" } -ParameterFilter { $Command -eq 'agent-live' -and $Device -eq $A71 }

        Close-LiveSessionsAtStart

        $results | Should -Be @('session: the A71: no live session to close (the installed build has no agent-live)')
        { Close-LiveSession $A71 } | Should -Throw "*unknown command 'AGENT_LIVE'*"

        Mock Invoke-DeviceHook { 'live=on' } -ParameterFilter { $Command -eq 'agent-live' -and $Device -eq $A71 }
        { Close-LiveSessionsAtStart } | Should -Throw 'The live session is still open on the A71.'
    }

    It 'uses Telegram''s website build when the A71 has only that: nothing to install, and the sign-in and the recordings open it (fix-5c-telegram)' {
        Mock Test-Installed { $Package -ne 'org.telegram.messenger' }
        Get-TelegramPackage $A71 | Should -Be 'org.telegram.messenger.web'
        @(Get-MissingApps $A71) | Should -BeNullOrEmpty

        Set-AgentRecord $recordFile 'emulatorPlay' $true
        Mock Unlock-Device { $true }
        Mock Test-TelegramSignedIn { $false }
        Mock Request-OwnerItem { 'go' }
        Mock Install-FromPlay { $true }
        Mock Start-Listening { }
        Mock Invoke-FingerCheck { 'A' }
        Mock Open-App { }
        Mock Invoke-DeviceHook { 'count=0 app=org.telegram.messenger.web' } -ParameterFilter { $Command -eq 'screen-has' }

        Invoke-OwnerStep

        Should -Invoke Install-FromPlay -Times 0 -Exactly
        Should -Invoke Open-App -Times 1 -Exactly -ParameterFilter { $Device -eq $A71 -and $Package -eq 'org.telegram.messenger.web' }
        Should -Invoke Invoke-DeviceHook -Times 0 -Exactly -ParameterFilter { $Command -eq 'screen-has' -and $With.Package -ne 'org.telegram.messenger.web' }
        Should -Invoke Invoke-DeviceHook -Times 2 -Exactly -ParameterFilter { $Command -eq 'screen-has' -and $With.Package -eq 'org.telegram.messenger.web' }
        $results | Should -Contain 'owner: Telegram on the A71: signed in'

        Mock Save-AgentTree { "$Name recorded" }
        Mock Invoke-ScreenTap { $false }
        $commands.Clear()
        Invoke-TelegramRecording $A71 | Out-Null
        Should -Invoke Open-App -Times 1 -Exactly -ParameterFilter { $Package -eq 'org.telegram.messenger.web' -and $Device -eq $A71 }
        $commands | Should -Contain "$A71 cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER org.telegram.messenger.web"
        $commands | Should -Contain "$A71 am force-stop org.telegram.messenger.web"
        @($commands | Where-Object { $_ -match '-p org\.telegram\.messenger\.web$' }).Count | Should -Be 1
        @($commands | Where-Object { $_ -match 'org\.telegram\.messenger(\s|$)' }) | Should -BeNullOrEmpty
    }

    It 'offers Telegram''s Play package when the device has no Telegram, and takes the signed-in build when it has both (fix-5c-telegram)' {
        Mock Test-Installed { $Package -notlike 'org.telegram.*' }
        Get-TelegramPackage $A71 | Should -Be 'org.telegram.messenger'
        @(Get-MissingApps $A71) | Should -Be @('org.telegram.messenger')

        Mock Test-Installed { $true }
        $authenticator = '    ServiceInfo: AuthenticatorDescription {type=org.telegram.messenger}, ComponentInfo{org.telegram.messenger/org.telegram.messenger.AuthenticatorService}, uid 10321'
        Mock Invoke-Device { @('    Account {name=+381601234567, type=org.telegram.messenger}', $authenticator) } -ParameterFilter { $Command -eq 'dumpsys account' }
        Get-TelegramPackage $A71 | Should -Be 'org.telegram.messenger'
        Mock Invoke-Device { @('    Account {name=+381601234567, type=org.telegram.messenger}', ($authenticator -replace 'ComponentInfo\{org\.telegram\.messenger/', 'ComponentInfo{org.telegram.messenger.web/')) } -ParameterFilter { $Command -eq 'dumpsys account' }
        Get-TelegramPackage $A71 | Should -Be 'org.telegram.messenger.web'
        @(Get-MissingApps $A71) | Should -BeNullOrEmpty
    }

    It 'sitting 1 never injects a location or asks for Waze Home' {
        $tree.Extent.Text | Should -Not -Match 'mock_location|add-test-provider|geo fix|set Home to'
    }

    It 'does not require stored location data and never writes the owner self-chat settings' {
        $path = Join-Path $TestDrive 'no-location.json'
        [IO.File]::WriteAllText($path, '{"gmailAddress":"fake@example.com"}')
        (Get-AgentConfig $path).gmailAddress | Should -Be 'fake@example.com'
        [bool]($tree.Extent.Text -match 'Invoke-DeviceHook .* agent-settings') | Should -BeFalse
    }

    It 'restores the real phone touch branch and rule after the probe' {
        $script:touchSourceSaved = $false
        Mock Invoke-DeviceHook { 'rule=CREDITS branch=B' }
        Register-TouchSourceRestore $A71
        $registered | Should -HaveCount 1
        & $registered[0].Action $registered[0].Data
        Should -Invoke Invoke-DeviceHook -Exactly -Times 1 -ParameterFilter { $Device -eq $A71 -and $With.Rule -eq 'CREDITS' -and $With.Branch -eq 'B' }
    }

    It 'rejects changed <_> hashes after a sitting' -ForEach 'store','memory','usage' {
        $before = [pscustomobject]@{ Data = @{ GoogleAccounts = 1 }; Hashes = @{ store = 'a'*12; memory = 'b'*12; usage = 'c'*12; settings = 'd'*12; folder = 'e'*12 } }
        $changed = $before.Hashes.Clone()
        $changed[$_] = 'f'*12
        Mock Test-OwnerDevice { $true }
        Mock Get-OwnerDataState { @{ GoogleAccounts = 1; Profiles = @{ Profile = 'copilot' } } }
        Mock Read-OwnerFolderAnswer { "ownerFolder=none store=$($changed.store) memory=$($changed.memory) usage=$($changed.usage) settings=$($changed.settings) folder=$($changed.folder)" }
        { Assert-SessionOwnerState -Serial $A71 -Before $before } | Should -Throw '*changed*'
    }

    It 'a selection with no item 3 sends no command for the emulator account' {
        $Items = 1,2,4,5
        Mock Unlock-Device { $true }
        Mock Get-MissingApps {}
        Mock Test-Installed { $true }
        Mock Test-TelegramSignedIn { $true }
        Mock Start-Listening {}
        Mock Invoke-FingerCheck { 'A' }
        Invoke-OwnerStep
        Should -Invoke Invoke-Device -Times 0 -ParameterFilter { $Device -eq $EmulatorSerial }
        Should -Invoke Invoke-FingerCheck -Exactly -Times 1
    }

    It 'item 1 alone installs missing apps without a prompt, sign-in or finger check' {
        $Items = @(1)
        Mock Unlock-Device { $true }
        Mock Get-MissingApps { 'org.mozilla.firefox' }
        Mock Request-OwnerItem { 'skip' }
        Mock Install-FromPlay { $true }
        Mock Test-TelegramDevice { $false }
        Mock Test-WazeDevice { $false }
        Mock Start-Listening {}
        Mock Invoke-FingerCheck {}
        Invoke-OwnerStep
        Should -Invoke Request-OwnerItem -Times 0
        Should -Invoke Install-FromPlay -Times 1 -Exactly
        Should -Invoke Test-TelegramDevice -Times 0
        Should -Invoke Invoke-FingerCheck -Times 0
    }

    It 'refuses an unlisted Play package before opening the page' {
        Mock Invoke-ScreenTap { $true }
        Mock Test-Installed { $true }
        { Install-FromPlay $A71 'wrong.package' } | Should -Throw '*not a suite app*'
        $commands | Should -BeNullOrEmpty
    }

    It 'taps Install only on the requested Play details page: <Page>' -ForEach @(
        @{ Page = 'org.mozilla.firefox'; Taps = 1 }
        @{ Page = 'org.mozilla.firefox.other'; Taps = 0 }
    ) {
        Mock Invoke-Device { "  intent={act=android.intent.action.VIEW dat=market://details?id=$Page pkg=com.android.vending}" } -ParameterFilter { $Command -like 'dumpsys activity*' }
        Mock Invoke-DeviceHook {
            if ($Command -eq 'screen-has') { 'app=com.android.vending count=1' } else { 'tapped=true' }
        }
        Mock Test-Installed { $true }
        if ($Taps) { Install-FromPlay $A71 org.mozilla.firefox | Should -BeTrue }
        else { { Install-FromPlay $A71 org.mozilla.firefox } | Should -Throw '*Play page*' }
        Should -Invoke Invoke-DeviceHook -Times $Taps -Exactly -ParameterFilter { $Command -eq 'screen-tap' -and $With.Package -eq 'com.android.vending' -and $With.Label -eq 'Install' }
    }

    It 'dismisses only a verified Firefox crash dialog: <App> <Count>' -ForEach @(
        @{ App = 'org.mozilla.firefox'; Count = 1; Taps = 1 }
        @{ App = 'org.mozilla.firefox'; Count = 0; Taps = 0 }
        @{ App = 'other'; Count = 1; Taps = 0 }
        @{ App = 'org.mozilla.firefox'; Count = 2; Taps = 0 }
    ) {
        Mock Invoke-DeviceHook {
            if ($Command -eq 'screen-tap') { 'tapped=true' } else { "app=$App count=$Count" }
        }
        Close-FirefoxCrashQuestion $A71
        Should -Invoke Invoke-DeviceHook -Times $Taps -Exactly -ParameterFilter { $Command -eq 'screen-tap' -and $With.Package -eq 'org.mozilla.firefox' -and $With.Label -ceq "Don't send" }
        Should -Invoke Invoke-DeviceHook -Times $Taps -Exactly -ParameterFilter { $Command -eq 'screen-tap' }
    }

    It 'asks only for the touch when Telegram and the apps are ready, without changing the emulator' {
        Set-AgentRecord $recordFile 'emulatorPlay' $true
        Mock Unlock-Device { $true }
        Mock Get-MissingApps { @() }
        Mock Test-Installed { $true }
        Mock Test-TelegramSignedIn { $true }
        Mock Request-OwnerItem { 'go' }
        Mock Install-FromPlay { $true }
        Mock Start-Listening { }
        Mock Invoke-FingerCheck { 'A' }

        Invoke-OwnerStep

        Should -Invoke Request-OwnerItem -Times 0 -Exactly
        Should -Invoke Install-FromPlay -Times 0 -Exactly
        Should -Invoke Invoke-FingerCheck -Times 1 -Exactly
        @($commands | Where-Object { $_ -like "$EmulatorSerial *" }) | Should -BeNullOrEmpty
        $record = Read-AgentRecord $recordFile
        $record.playDisabled | Should -Not -BeTrue
        $record.gmailNotificationsOff | Should -Not -BeTrue
        $record.emulatorAccount | Should -Not -BeTrue
        ($results -join "`n") | Should -Not -Match 'failed|WhatsApp on'
    }

    It 'never asks to sign the owner''s own account in on kestrel-api37, and changes nothing there in a dry run' {
        $Items = @(3)
        Mock Unlock-Device { $true }
        Set-AgentRecord $recordFile 'emulatorPlay' $true
        Mock Request-OwnerItem { 'go' }
        Mock Invoke-Device { $commands.Add("$Device $Command") } -ParameterFilter { $Device -eq $EmulatorSerial -and $Command -eq 'dumpsys account' }

        Invoke-OwnerStep

        Should -Invoke Request-OwnerItem -Times 0 -Exactly
        $commands | Should -Not -Contain "$EmulatorSerial pm disable-user --user 0 com.android.vending"

        Mock Invoke-Device { '    Account {name=someone@example.com, type=com.google}' } -ParameterFilter { $Device -eq $EmulatorSerial -and $Command -eq 'dumpsys account' }
        $DryRun = $true
        Invoke-OwnerStep
        Should -Invoke Request-OwnerItem -Times 0 -Exactly
        @($commands | Where-Object { $_ -match 'pm (revoke|disable-user|uninstall)' }) | Should -BeNullOrEmpty
        (Read-AgentRecord $recordFile).playDisabled | Should -Not -BeTrue
    }

    It 'never deletes the emulator''s Copilot profile or changes an app or account from an earlier record' {
        Set-AgentRecord $recordFile 'playDisabled' $true
        Set-AgentRecord $recordFile 'gmailNotificationsOff' $true
        Set-AgentRecord $recordFile 'emulatorAccount' $true
        Set-AgentRecord $recordFile 'installedEmulator' @('com.waze', 'com.google.android.gm')
        Mock Invoke-DeviceHook { 'deleted=1 failed=0 copilot=0' }
        Mock Test-Installed { $true }

        Invoke-EndStep2
        $registered | Should -BeNullOrEmpty
        @($commands | Where-Object { $_ -match 'pm |SYNC_SETTINGS' }) | Should -BeNullOrEmpty
        Should -Invoke Invoke-DeviceHook -Times 0 -Exactly -ParameterFilter { $Command -eq 'provider-delete' }
    }

    It 'asks nothing in sitting 2''s owner step when both devices already have a Copilot profile, and asks only for a device without one' {
        Mock Unlock-Device { $true }
        Mock Request-OwnerItem { 'go' }
        Mock Test-CompareModel { $true }
        Mock Invoke-DeviceHook { 'standin=off profile=copilot copilot=1' } -ParameterFilter { $Command -eq 'provider-standin' }

        Invoke-OwnerStep2

        Should -Invoke Request-OwnerItem -Times 0 -Exactly
        $results | Should -Contain 'owner: kestrel-api37: the default profile is already a Copilot profile, so the owner is not asked'
        $results | Should -Contain 'owner: the A71: the default profile is already a Copilot profile, so the owner is not asked'

        Mock Get-DefaultProfileKind { if ($Device -eq $A71) { 'none' } else { 'copilot' } }
        Mock Request-OwnerItem { 'skip' }
        Invoke-OwnerStep2
        Should -Invoke Request-OwnerItem -Times 1 -Exactly -ParameterFilter { $Prompt -match 'on the A71' }
        Should -Invoke Request-OwnerItem -Times 1 -Exactly
    }

    It 'gives the owner kestrel-api37''s window only for his item there: restarts it with its window before, and without one after, with the owner''s data checked around each restart' {
        Mock Get-EmulatorWindowType { 'headless' }
        $events = [System.Collections.Generic.List[string]]::new()
        Mock Restart-KestrelEmulator { $events.Add("restart window=$Window") }
        Mock Get-OwnerDataState { $events.Add('read owner data'); 'state' }
        Mock Compare-OwnerData { $events.Add('compare owner data') }
        Mock Unlock-Device { $events.Add('unlock'); $true }
        Mock Request-OwnerItem { $events.Add('ask'); 'go' }
        Mock Test-CompareModel { $true }
        Mock Get-DefaultProfileKind { if ($Device -eq $EmulatorSerial) { 'none' } else { 'copilot' } }
        Mock Invoke-DeviceHook { 'standin=off profile=copilot copilot=1' } -ParameterFilter { $Command -eq 'provider-standin' }

        Invoke-OwnerStep2

        @($events) | Should -Be @('read owner data', 'restart window=True', 'compare owner data', 'unlock', 'ask', 'read owner data', 'restart window=False', 'compare owner data')
        $results | Should -Contain 'owner: kestrel-api37 restarted with its window; the owner''s data there as before'
        $results | Should -Contain 'owner: kestrel-api37 restarted without a window; the owner''s data there as before'
        $results | Should -Contain 'owner: kestrel-api37: the default profile is a Copilot profile'

        # The window goes away again also when the owner stops the sitting; an emulator that has its window keeps it.
        $events.Clear()
        Mock Request-OwnerItem { throw (New-SittingStop 'The owner stopped the sitting.') }
        { Invoke-OwnerStep2 } | Should -Throw 'The owner stopped the sitting.'
        @($events | Where-Object { $_ -like 'restart*' }) | Should -Be @('restart window=True', 'restart window=False')
        $events.Clear()
        Mock Get-EmulatorWindowType { 'qtwindow' }
        Mock Request-OwnerItem { 'go' }
        Invoke-OwnerStep2
        Should -Invoke Restart-KestrelEmulator -Times 4 -Exactly
    }

    It 'stops before the owner''s item when kestrel-api37 could not be restarted with its window, or its owner''s data changed in the restart' {
        Mock Get-EmulatorWindowType { 'headless' }
        Mock Get-OwnerDataState { 'state' }
        Mock Compare-OwnerData { }
        Mock Request-OwnerItem { 'go' }
        Mock Restart-KestrelEmulator { 'kestrel-api37 started again as ''emulator-5556'', not as emulator-5554' }

        { Invoke-EmulatorWindowItem owner { Request-OwnerItem 'item' } } | Should -Throw 'kestrel-api37 could not be restarted with its window: kestrel-api37 started again as*'

        Mock Restart-KestrelEmulator { }
        Mock Compare-OwnerData { 'emulator-5554: 0 Google accounts, not 1' }
        { Invoke-EmulatorWindowItem owner { Request-OwnerItem 'item' } } | Should -Throw 'The owner''s data on kestrel-api37 changed in its restart with its window*'
        Should -Invoke Request-OwnerItem -Times 0 -Exactly
    }

    It 'names the item''s error first and then the failed restart back, as a stop of the sitting that no item catches' {
        Mock Get-EmulatorWindowType { 'headless' }
        Mock Get-OwnerDataState { 'state' }
        Mock Compare-OwnerData { }
        Mock Restart-KestrelEmulator { if (-not $Window) { 'it did not start again' } }

        $caught = $null
        try { Invoke-OwnerItem 'Item 3' { Invoke-EmulatorWindowItem owner { throw 'Play did not open' } } } catch { $caught = $_ }

        $caught.Exception.Message | Should -Be 'Play did not open Then: kestrel-api37 could not be restarted without a window: it did not start again'
        Test-SittingStop $caught | Should -BeTrue
        @($results | Where-Object { $_ -like '*failed*' }) | Should -BeNullOrEmpty

        # Without the item's error, the restart's own stop comes alone; an item's error alone stays an item's failure.
        { Invoke-EmulatorWindowItem owner { 'go' } } | Should -Throw 'kestrel-api37 could not be restarted without a window: it did not start again'
        Mock Restart-KestrelEmulator { }
        Invoke-OwnerItem 'Item 3' { Invoke-EmulatorWindowItem owner { throw 'Play did not open' } }
        $results | Should -Contain 'owner: Item 3: failed: Play did not open'
    }

    It 'stops the sitting with the commands for the owner, and does not restart kestrel-api37 again, when his data differs after the restart with the window' {
        Mock Get-EmulatorWindowType { 'headless' }
        Mock Get-OwnerDataState { 'state' }
        Mock Compare-OwnerData { 'emulator-5554: 0 Google accounts, not 1' }
        Mock Restart-KestrelEmulator { }
        Mock Request-OwnerItem { 'go' }
        $adb = 'adb.exe'

        $caught = $null
        try { Invoke-OwnerItem 'Item 3' { Invoke-EmulatorWindowItem owner { Request-OwnerItem 'item' } } } catch { $caught = $_ }

        Test-SittingStop $caught | Should -BeTrue
        $caught.Exception.Message | Should -Match "^The owner's data on kestrel-api37 changed in its restart with its window, so the sitting stops and does not restart it again; the restores at its end still run there, and none of them touches the Google accounts or Kestrel's profiles: emulator-5554: 0 Google accounts, not 1 "
        $caught.Exception.Message | Should -Match "close it with scripts\\stop-emulator\.ps1 -Serial emulator-5554 and start it without a window with scripts\\start-emulator\.ps1\.$"
        Should -Invoke Restart-KestrelEmulator -Times 1 -Exactly
        Should -Invoke Request-OwnerItem -Times 0 -Exactly
    }

    It 'stops the sitting when the owner''s data or the window type cannot be read in the restart back after an item that succeeded, because the window state is then unknown' {
        Mock Get-EmulatorWindowType { 'headless' }
        Mock Compare-OwnerData { }
        $reads = @{ Count = 0 }
        Mock Get-OwnerDataState { $reads.Count++; if ($reads.Count -gt 1) { throw 'Kestrel did not answer' }; 'state' }
        Mock Restart-KestrelEmulator { }

        $caught = $null
        try { Invoke-OwnerItem 'Item 3' { Invoke-EmulatorWindowItem owner { 'go' } } } catch { $caught = $_ }

        Test-SittingStop $caught | Should -BeTrue
        $caught.Exception.Message | Should -Be 'kestrel-api37 could not be restarted without a window, so its window state is unknown: Kestrel did not answer'
        @($results | Where-Object { $_ -like '*Item 3: failed*' }) | Should -BeNullOrEmpty

        # The same for an error inside the restart, such as the console's answer to avd windowtype.
        Mock Get-OwnerDataState { 'state' }
        Mock Restart-KestrelEmulator { if (-not $Window) { throw "Not an answer of the emulator's console to 'avd windowtype': ''" } }
        $caught = $null
        try { Invoke-OwnerItem 'Item 3' { Invoke-EmulatorWindowItem owner { 'go' } } } catch { $caught = $_ }
        Test-SittingStop $caught | Should -BeTrue
        $caught.Exception.Message | Should -Match '^kestrel-api37 could not be restarted without a window, so its window state is unknown: Not an answer'
    }

    It 'turns kestrel-api37''s host microphone on only for its speech checks, and puts back the state that it started with, also when they fail' {
        $mic = [System.Collections.Generic.List[string]]::new()
        Mock Get-A71 { $A71 }
        Mock Unlock-Device { $true }
        Mock Start-Listening { }
        Mock Get-Adb { 'adb' }
        Mock Get-EmulatorHostMicrophone { $true }
        Mock Set-EmulatorHostMicrophone { $mic.Add("$On") }
        Mock Complete-Restore { & $Restore.Action $Restore.Data }
        Mock Invoke-SpeechOn { $mic.Add("speech on $Serial") }

        Invoke-SpeechStep

        @($mic) | Should -Be @('False', "speech on $A71", 'True', "speech on $EmulatorSerial", 'True')

        $mic.Clear()
        Mock Get-EmulatorHostMicrophone { $false }
        Mock Invoke-SpeechOn { throw 'no answer' } -ParameterFilter { $Serial -eq $A71 }
        { Invoke-SpeechStep } | Should -Throw 'no answer'
        @($mic) | Should -Be @('False', 'False')
    }

    It 'runs the speech checks in the sitting''s evaluation session, never in the owner''s context, and clears its script there (plan 9C)' {
        $EmulatorSerial = 'emulator-5554'
        $DryRun = $true
        $generated = $TestDrive
        $results = [System.Collections.Generic.List[string]]::new()
        Mock Read-Corpus { [pscustomobject]@{ Id = 'k032'; Text = 'Kestrel, remember that the gate code is blue.' } }
        Mock Start-Listening { }
        Mock Get-AgentSpeechChecks { [pscustomobject]@{ Name = 'Kestrel''s phrase: remember'; Clip = 'k032' } }
        Mock Invoke-Device { }
        Mock Open-AgentEvaluation { 'abcdef0123456789' } -ParameterFilter { $Device -eq 'emulator-5554' }
        Mock Invoke-AgentSpeechCheck { [pscustomobject]@{ Passed = $true; Line = 'Kestrel''s phrase: remember: pass' } }
        Mock Invoke-Hook { 'script=none' }
        Mock Add-Result { $results.Add($Text) }
        # From a file, so that the function has a $PSScriptRoot for its corpus paths, which Read-Corpus's mock ignores.
        $file = Join-Path $TestDrive 'Invoke-SpeechOn.ps1'
        Set-Content -LiteralPath $file -Value ($functions | Where-Object { $_.Name -eq 'Invoke-SpeechOn' }).Extent.Text
        . $file

        Invoke-SpeechOn $EmulatorSerial

        Should -Invoke Invoke-AgentSpeechCheck -Times 2 -Exactly -ParameterFilter { $Session -eq 'abcdef0123456789' }
        Should -Invoke Invoke-Hook -Times 0 -Exactly -ParameterFilter { $Command -eq 'agent-memory' }
        Should -Invoke Invoke-Hook -Times 1 -Exactly -ParameterFilter { $Command -eq 'agent-script' -and $With.Clear -and $With.Session -eq 'abcdef0123456789' }
        Should -Invoke Invoke-Hook -Times 1 -Exactly -ParameterFilter { $Command -eq 'agent-script' }
        $results[-1] | Should -BeExactly 'kestrel-api37: 2 of 2 speech checks passed'
    }

    It 'rejects an A71 session without an idle clock policy and still registers its close' {
        $EmulatorSerial = 'emulator-5554'
        $script:agentEvaluations = @{}
        Mock Invoke-DeviceHook { 'session=abcdef0123456789 fixture=none approved=0' }
        Mock Register-Restore { [pscustomobject]@{ Data = $Data } }
        { Open-AgentEvaluation 'R58N66RVD7Z' } | Should -Throw '*clock policy*'
        Should -Invoke Register-Restore -Times 1 -Exactly
        Should -Invoke Invoke-DeviceHook -Times 1 -Exactly -ParameterFilter { $With.Do -eq 'open' -and -not $With.ContainsKey('OwnerPhone') }
        $script:agentEvaluations.Count | Should -Be 0
    }

    It 'opens one evaluation session per device for the sitting, checks that it holds nothing, and closes it with the restores (plan 9C)' {
        $EmulatorSerial = 'emulator-5554'
        $script:agentEvaluations = @{}
        $restores = [System.Collections.Generic.List[object]]::new()
        Mock Invoke-DeviceHook { 'session=abcdef0123456789 fixture=none approved=0' } -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'open' -and $With.Fixture -eq 'none' }
        Mock Invoke-DeviceHook { 'closed=yes' } -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'close' }
        Mock Register-Restore { $restores.Add([pscustomobject]@{ What = $What; Data = $Data; Action = $Action }); $restores[-1] }

        Open-AgentEvaluation 'emulator-5554' | Should -BeExactly 'abcdef0123456789'
        Open-AgentEvaluation 'emulator-5554' | Should -BeExactly 'abcdef0123456789'

        Should -Invoke Invoke-DeviceHook -Times 1 -Exactly -ParameterFilter { $With.Do -eq 'open' }
        $restores.Count | Should -Be 1
        & $restores[0].Action $restores[0].Data
        Should -Invoke Invoke-DeviceHook -Times 1 -Exactly -ParameterFilter { $Device -eq 'emulator-5554' -and $With.Do -eq 'close' -and $With.Session -eq 'abcdef0123456789' }

        $script:agentEvaluations = @{}
        Mock Invoke-DeviceHook { 'session=abcdef0123456789 fixture=assist approved=2' } -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'open' }
        { Open-AgentEvaluation 'emulator-5554' } | Should -Throw 'Unexpected evaluation fixture.'
        $restores.Count | Should -Be 2
    }

    It 'runs the finger check''s task with its script in the sitting''s evaluation session, on the real-touch screen (plan 9C)' {
        $DryRun = $true
        $recordFile = Join-Path $TestDrive 'finger-record.json'
        Mock Register-TouchSourceRestore { }
        Mock Open-AgentEvaluation { 'abcdef0123456789' }
        Mock Invoke-DeviceHook { 'rule=CREDITS branch=A' } -ParameterFilter { $Command -eq 'agent-touch-source' }
        Mock Invoke-DeviceHook { 'sent heard' } -ParameterFilter { $Command -eq 'voice' }
        Mock Invoke-DeviceHook { 'script=none' } -ParameterFilter { $Command -eq 'agent-script' }
        Mock Invoke-Device { 'Physical size: 1080x2400' }
        Mock Request-OwnerItem { '' }
        Mock Install-AgentScriptOn { }
        Mock Open-RealTouchScreen { }
        Mock Wait-AgentState { @{ phase = 'running' } }
        Mock Stop-SpeechTask { }
        Mock Add-Result { }
        Mock Invoke-RealTouch { [pscustomobject]@{ Outcome = 'acted'; Touches = 1; Early = 0; Late = 0; Detail = 'end=INTERRUPTED ownerTouches=1 signals=0' } }

        Invoke-FingerCheck 'emulator-5554' | Should -Be 'A'

        Should -Invoke Open-RealTouchScreen -Times 1 -Exactly -ParameterFilter { $Device -eq 'emulator-5554' }
        Should -Invoke Invoke-RealTouch -Times 1 -Exactly -ParameterFilter { $Device -eq 'emulator-5554' -and $Target -eq 'screen' -and $Touch }
        Should -Invoke Install-AgentScriptOn -Times 1 -Exactly -ParameterFilter { $Serial -eq 'emulator-5554' -and $Name -eq 'finger.json' -and $Session -eq 'abcdef0123456789' }
        Should -Invoke Invoke-DeviceHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'voice' -and $With.Tag -and $With.Session -eq 'abcdef0123456789' }
        Should -Invoke Invoke-DeviceHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'agent-script' -and $With.Clear -and $With.Session -eq 'abcdef0123456789' }
        # The held goal that the touch interrupted is ended, so that no task of the check stays open.
        Should -Invoke Stop-SpeechTask -Times 1 -Exactly
        Should -Invoke Add-Result -Times 1 -Exactly -ParameterFilter { $Text -match 'try A: Touch registered, and Kestrel acted .*end=INTERRUPTED ownerTouches=1 signals=0' }
    }

    It 'goes to branch B only after a touch that reached the screen without Kestrel acting, and asks for the same try again after no touch' {
        $DryRun = $false
        $recordFile = Join-Path $TestDrive 'finger-record-b.json'
        Mock Invoke-DeviceHook { 'clockPolicy=installed active=none' } -ParameterFilter { $Command -eq 'customization-eval' -and $With.Do -eq 'clock-policy' }
        Mock Register-TouchSourceRestore { }
        Mock Open-AgentEvaluation { 'abcdef0123456789' }
        Mock Invoke-DeviceHook { 'rule=CREDITS branch=A' } -ParameterFilter { $Command -eq 'agent-touch-source' }
        Mock Invoke-DeviceHook { 'sent heard' } -ParameterFilter { $Command -eq 'voice' }
        Mock Invoke-DeviceHook { 'script=none' } -ParameterFilter { $Command -eq 'agent-script' }
        Mock Request-OwnerItem { 'go' }
        Mock Install-AgentScriptOn { }
        Mock Open-RealTouchScreen { }
        Mock Wait-AgentState { @{ phase = 'running' } }
        Mock Stop-SpeechTask { }
        Mock Add-Result { }
        $script:windows = [Collections.Generic.List[object]]@(
            [pscustomobject]@{ Outcome = 'no-touch'; Touches = 0; Early = 1; Late = 0; Detail = '' },
            [pscustomobject]@{ Outcome = 'not-acted'; Touches = 1; Early = 0; Late = 0; Detail = '' },
            [pscustomobject]@{ Outcome = 'acted'; Touches = 1; Early = 0; Late = 0; Detail = 'end=INTERRUPTED ownerTouches=1 signals=1' })
        Mock Invoke-RealTouch { $next = $script:windows[0]; $script:windows.RemoveAt(0); $next }

        Invoke-FingerCheck $A71 | Should -Be 'B'

        Should -Invoke Invoke-RealTouch -Times 2 -Exactly -ParameterFilter { $Target -eq 'screen' -and -not $Touch }
        Should -Invoke Invoke-RealTouch -Times 1 -Exactly -ParameterFilter { $Target -eq 'button' }
        Should -Invoke Request-OwnerItem -Times 3 -Exactly
        Should -Invoke Add-Result -Times 1 -Exactly -ParameterFilter { $Text -match 'try A: No touch was detected in the window \(1 touch before TOUCH NOW, 0 after it\)' }
        Should -Invoke Add-Result -Times 1 -Exactly -ParameterFilter { $Text -match 'try A: Touch registered, but Kestrel did not act' }
        (Read-AgentRecord $recordFile).touchBranch | Should -Be 'B'
    }

    It 'reads the end of the finger check''s task: Kestrel acted only when a touch of the owner''s interrupted it' {
        Get-TouchEnd @{ state = 'running' } | Should -BeNullOrEmpty
        Get-TouchEnd $null | Should -BeNullOrEmpty
        $acted = Get-TouchEnd @{ state = 'done'; end = 'INTERRUPTED'; ownerTouches = '1'; signals = '0' }
        $acted.Acted | Should -BeTrue
        $acted.Detail | Should -Be 'end=INTERRUPTED ownerTouches=1 signals=0'
        (Get-TouchEnd @{ state = 'done'; end = 'INTERRUPTED'; ownerTouches = '0'; signals = '0' }).Acted | Should -BeFalse
        (Get-TouchEnd @{ state = 'done'; end = 'CANCELLED'; ownerTouches = '0'; signals = '0' }).Acted | Should -BeFalse
    }

    It 'does not open a window to create a test account even if a different address was configured' {
        $Items = @(3)
        Mock Unlock-Device { $true }
        Set-AgentRecord $recordFile 'emulatorPlay' $true
        $config.emulatorGmailAddress = 'kestrel.test@example.com'
        Mock Get-EmulatorWindowType { 'headless' }
        Mock Get-OwnerDataState { 'state' }
        Mock Compare-OwnerData { }
        Mock Install-FromPlay { $true }
        Mock Test-Installed { $true }
        $signedIn = @{ Done = $false }
        Mock Invoke-Device { if ($signedIn.Done) { '    Account {name=kestrel.test@example.com, type=com.google}' } } -ParameterFilter { $Device -eq $EmulatorSerial -and $Command -eq 'dumpsys account' }
        Mock Request-OwnerItem { $signedIn.Done = $true; 'go' }
        Mock Restart-KestrelEmulator { if (-not $Window) { (Read-AgentRecord $recordFile).emulatorAccount | Should -BeTrue; 'it did not start again' } }

        Invoke-OwnerStep
        Should -Invoke Restart-KestrelEmulator -Times 0
        Should -Invoke Request-OwnerItem -Times 0
        (Read-AgentRecord $recordFile).emulatorAccount | Should -Not -BeTrue
    }
    It 'skips Telegram on kestrel-api37 and WhatsApp on both devices in the recordings, and opens Gmail on the emulator''s own account only with Drafts counted' {
        Mock Unlock-Device { $true }
        Mock Test-Installed { $true }
        Mock Invoke-TelegramRecording { 'telegram recorded' }
        Mock Open-App { }
        Mock Save-AgentTree { "$Name recorded" }
        Mock Invoke-GmailCompose { [pscustomobject]@{ Opened = $true; Discarded = $true; Inside = $null; Note = 'discarded' } }
        Mock Get-GmailDraftCount { 0 }

        # A dry run, whose A71 steps run on kestrel-api37.
        $DryRun = $true
        $Serial = $EmulatorSerial
        Invoke-RecordingsStep

        Should -Invoke Invoke-TelegramRecording -Times 0 -Exactly
        Should -Invoke Open-App -Times 0 -Exactly -ParameterFilter { $Package -eq 'com.whatsapp' }
        Should -Invoke Invoke-GmailCompose -Times 0 -Exactly
        # Counting Drafts opens only Gmail's folders, and shows that Gmail opens its list without a dialog in front.
        Should -Invoke Get-GmailDraftCount -Times 1 -Exactly -ParameterFilter { $Device -eq $EmulatorSerial }
        $results | Should -Contain 'recordings: Gmail''s compose screen on kestrel-api37: not opened in a dry run, because the emulator has a Google account; its Drafts shows 0'
        $results | Should -Contain 'recordings: Telegram''s recordings: not run on kestrel-api37 (the owner''s choice)'
        $results | Should -Contain 'recordings: WhatsApp''s recordings: skipped on both devices (the owner''s choice)'
        (Read-AgentRecord $recordFile).whatsappSelfChat | Should -Be 'skipped'

        $DryRun = $false
        $Serial = $A71
        Invoke-RecordingsStep
        Should -Invoke Invoke-TelegramRecording -Times 1 -Exactly -ParameterFilter { $Device -eq $A71 }
        Should -Invoke Open-App -Times 0 -Exactly -ParameterFilter { $Package -eq 'com.whatsapp' }
        Should -Invoke Invoke-GmailCompose -Times 1 -Exactly -ParameterFilter { $Device -eq $EmulatorSerial -and $OwnerAccount }
    }

    It 'runs the emulator''s e-mail task on its own account, says that Telegram''s tasks do not run there, and compares only tasks without Telegram or WhatsApp' {
        Mock Test-Installed { $true }
        Mock Invoke-TaskRuns { @() }

        Invoke-EmulatorRunsStep

        Should -Invoke Invoke-TaskRuns -Times 1 -Exactly -ParameterFilter { $Task -eq 'read-email' -and $Device -eq $EmulatorSerial }
        Should -Invoke Invoke-TaskRuns -Times 0 -Exactly -ParameterFilter { $Task -eq 'waze-home' }
        $results | Should -Contain 'emulator-runs: waze-home: not run on kestrel-api37 (the owner''s choice: Waze does not work there)'
        $results | Should -Contain 'emulator-runs: telegram-late and telegram-photos: not run on kestrel-api37 (the owner''s choice)'

        Mock Get-SittingRuns { @() }
        Mock Test-CompareModel { $true }
        Invoke-CompareStep
        $results | Should -Contain 'compare: the comparison runs hotspot and firefox-wiki, which need neither Telegram nor WhatsApp; Waze does not work on kestrel-api37'
        Should -Invoke Invoke-TaskRuns -Times 2 -Exactly -ParameterFilter { $StepName -eq 'compare' }
        Should -Invoke Invoke-TaskRuns -Times 0 -Exactly -ParameterFilter { $StepName -eq 'compare' -and $Task -in 'telegram-late', 'telegram-photos', 'read-email' }
    }

    It 'skips every Waze step and run on kestrel-api37, also in a dry run whose A71 steps run there, and never installs Waze there (the owner''s choice: Waze does not work there)' {
        Mock Test-Installed { $true }
        Mock Grant-AgentPermissions { }
        Mock Enable-NotificationAccess { }
        Mock Get-ScreenCount { 1 }
        Mock Open-App { }
        Mock Invoke-TaskRuns { @() }
        Mock Unlock-Device { $true }
        $DryRun = $true
        $Serial = $EmulatorSerial

        Invoke-SetupStep
        Invoke-A71RunsStep

        Should -Invoke Open-App -Times 0 -Exactly -ParameterFilter { $Package -eq 'com.waze' }
        Should -Invoke Invoke-TaskRuns -Times 0 -Exactly -ParameterFilter { $Task -eq 'waze-home' }
        $results | Should -Contain 'a71-runs: waze-home: not run on kestrel-api37 (the owner''s choice: Waze does not work there)'

        Set-AgentRecord $recordFile 'emulatorPlay' $true
        $DryRun = $false
        Mock Test-Installed { $false } -ParameterFilter { $Device -eq $EmulatorSerial }
        Mock Install-FromPlay { $true }
        $Items = @(3)
        Invoke-OwnerStep
        Should -Invoke Install-FromPlay -Times 0 -Exactly -ParameterFilter { $Package -eq 'com.waze' }
        Should -Invoke Install-FromPlay -Times 0 -Exactly -ParameterFilter { $Package -eq 'com.google.android.gm' }
    }
}
