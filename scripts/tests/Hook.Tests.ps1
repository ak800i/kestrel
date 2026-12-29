# Tests of scripts\hook.ps1's own checks of its parameters, which run before the script reaches adb or a device. The
# script needs PowerShell 7.3, so each test starts it with pwsh, also when the tests run in Windows PowerShell 5.1.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $hookRunner = Join-Path $PSScriptRoot 'Run-TestScript.ps1'
}

Describe 'hook.ps1' {
    It 'asks the installed build for the clock policy of this session' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $call = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do clock-policy -Session abcdef0123456789 -PrintCall) -join "`n"
        $call | Should -Match 'action:s:state'
        $call | Should -Match 'session:s:abcdef0123456789'
    }

    It 'refuses a negative -Boost or -Threshold, which it would otherwise drop as not given' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        # Windows PowerShell 5.1 stops at a native program's error output under 'Stop', which the tests' runner sets.
        $ErrorActionPreference = 'Continue'

        $boost = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-spotter -Boost -1 2>&1) -join "`n"
        $boostExit = $LASTEXITCODE
        $threshold = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-spotter -Threshold -0.1 2>&1) -join "`n"
        $thresholdExit = $LASTEXITCODE

        $boostExit | Should -Not -Be 0
        $boost | Should -BeLike '*-Boost -1 is negative; give a boost from 0.5 to 10.*'
        $thresholdExit | Should -Not -Be 0
        $threshold | Should -BeLike '*-Threshold -0.1 is negative; give a threshold from 0.01 to 0.5.*'
    }

    It 'refuses a tag with other characters than letters, digits, - and _ before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice -Send heard -Text 'Scroll down.' -Tag 'bad tag!' 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Not -Be 0
        $output | Should -BeLike "*Cannot validate argument on parameter 'Tag'*"
    }

    It 'refuses a -Case that is not one of provider-live''s cases, by the scripts'' one list, before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        . "$PSScriptRoot/../lib/HookCall.ps1"
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device provider-live -Case speech -Model 'GPT-6 Luna' 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Not -Be 0
        $output | Should -BeExactly "-Case speech is not a case of provider-live; give one of $($ProviderLiveCases -join ', ')."
    }

    It 'refuses voice-expect without a tag before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-expect -Text 'Scroll down.' 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Not -Be 0
        $output | Should -BeLike '*voice-expect needs -Tag; give each expectation a new tag.*'
    }

    It 'refuses a template of screen-has without a tag before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device screen-has -Package com.example -Template 'long press {label}' 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Not -Be 0
        $output | Should -BeLike '*screen-has -Template needs -Tag; give the transcript a new tag.*'
    }

    It 'refuses clipboard without exactly one of -Save, -Restore and -Clear before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $both = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device clipboard -Save -Restore 2>&1) -join "`n"
        $bothExit = $LASTEXITCODE
        $none = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device clipboard 2>&1) -join "`n"
        $noneExit = $LASTEXITCODE

        $bothExit | Should -Not -Be 0
        $both | Should -BeLike '*clipboard needs exactly one of -Save, -Restore and -Clear.*'
        $noneExit | Should -Not -Be 0
        $none | Should -BeLike '*clipboard needs exactly one of -Save, -Restore and -Clear.*'
    }

    It 'refuses an agent hook''s value outside its list before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $branch = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-touch-source -Branch C 2>&1) -join "`n"
        $branchExit = $LASTEXITCODE
        $tool = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-data -Tool send_sms 2>&1) -join "`n"
        $toolExit = $LASTEXITCODE
        $confirming = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-answer -Tag t1 -Answer confirm -Confirming send 2>&1) -join "`n"
        $confirmingExit = $LASTEXITCODE

        $branchExit | Should -Not -Be 0
        $branch | Should -BeLike "*Cannot validate argument on parameter 'Branch'*"
        $toolExit | Should -Not -Be 0
        $tool | Should -BeLike "*Cannot validate argument on parameter 'Tool'*"
        $confirmingExit | Should -Not -Be 0
        $confirming | Should -BeLike "*Cannot validate argument on parameter 'Confirming'*"
    }

    It 'refuses clipboard -Clear on a phone before it reaches the device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-phone clipboard -Clear 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Not -Be 0
        $output | Should -BeLike '*clipboard -Clear was refused on no-such-phone: only the emulator kestrel-api37 may empty the clipboard.*'
    }

    It 'refuses agent-memory -Has without -Key before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-memory -Has 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Not -Be 0
        $output | Should -BeLike '*agent-memory -Has needs -Key; give the key to look for.*'
    }

    It 'refuses agent-memory without -Session before it reaches a device, and calls it with the session''s extra (plan 8E)' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '

        $owner = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-memory -Remove -Key 'gate code' -PrintCall 2>&1) -join "`n"
        $ownerExit = $LASTEXITCODE
        $session = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-memory -Session 0123456789abcdef -Remove -Key 'gate code' -PrintCall 2>&1) -join "`n"

        $ownerExit | Should -Not -Be 0
        $owner | Should -BeLike '*agent-memory needs -Session: it writes and reads only an evaluation session''s memory, never the owner''s.*'
        $owner | Should -Not -BeLike '*content call*'
        $session | Should -BeLike "${hookCall}AGENT_MEMORY *--extra 'session:s:0123456789abcdef'*"
    }

    It 'accepts network-allowlist and agent-task -Digits, passes every argument check and prints the content call' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '

        # -PrintCall stops after the argument checks, before the device check, which would start adb's server.
        $allowlist = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device network-allowlist -PrintCall 2>&1) -join "`n"
        $allowlistExit = $LASTEXITCODE
        $digits = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-task -Result -Tag t1 -Digits 2025550143 -PrintCall 2>&1) -join "`n"
        $digitsExit = $LASTEXITCODE

        $allowlistExit | Should -Be 0
        $allowlist | Should -BeExactly "${hookCall}NETWORK_ALLOWLIST"
        $digitsExit | Should -Be 0
        $digits | Should -BeExactly "${hookCall}AGENT_TASK --extra 'result:b:true' --extra 'tag:s:t1' --extra 'digits:s:2025550143'"
    }

    It 'accepts the hooks of the conversations and their options, passes every argument check and prints the content call' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '

        # -PrintCall stops after the argument checks, before the device check, which would start adb's server, so a check
        # that wrongly refuses a valid call fails the test.
        $calls = @(
            @{ Call = @('conversation-state'); Sent = 'CONVERSATION_STATE' },
            @{ Call = @('conversation-control', '-Do', 'limits', '-Limits', '50/5/10'); Sent = "CONVERSATION_CONTROL --extra 'do:s:limits' --extra 'limits:s:50/5/10'" },
            @{ Call = @('conversation-control', '-Do', 'delete-typed'); Sent = "CONVERSATION_CONTROL --extra 'do:s:delete-typed'" },
            @{ Call = @('voice-restore'); Sent = 'VOICE_RESTORE' },
            @{
                Call = @('conversation-type', '-Text', 'Find the number of Ana Test.', '-Tag', 't1', '-Live', '-Model', 'gpt-6-luna', '-Marker', 'maple heron')
                Sent = "CONVERSATION_TYPE --extra 'text:s:Find the number of Ana Test.' --extra 'model:s:gpt-6-luna' --extra 'tag:s:t1' --extra 'live:b:true' --extra 'marker:s:maple heron'"
            },
            @{ Call = @('goal-service-state'); Sent = 'GOAL_SERVICE_STATE' },
            @{ Call = @('goal-control', '-Do', 'tap', '-Action', 'stop'); Sent = "GOAL_CONTROL --extra 'action:s:stop' --extra 'do:s:tap'" },
            @{ Call = @('goal-control', '-Do', 'send-later', '-Action', 'cancel'); Sent = "GOAL_CONTROL --extra 'action:s:cancel' --extra 'do:s:send-later'" },
            @{ Call = @('goal-control', '-Do', 'refuse-off'); Sent = "GOAL_CONTROL --extra 'do:s:refuse-off'" },
            @{ Call = @('goal-control', '-Do', 'stop-typed'); Sent = "GOAL_CONTROL --extra 'do:s:stop-typed'" },
            @{ Call = @('voice-task', '-Seconds', '5', '-Reply', 'stand-in', '-HandOver'); Sent = "VOICE_TASK --extra 'seconds:i:5' --extra 'reply:s:stand-in' --extra 'handover:b:true'" },
            @{ Call = @('agent-answer', '-Tag', 't1', '-Answer', 'yes', '-Channel', 'text'); Sent = "AGENT_ANSWER --extra 'tag:s:t1' --extra 'answer:s:yes' --extra 'channel:s:text'" },
            @{ Call = @('agent-answer', '-Tag', 't1', '-Answer', 'confirm', '-Channel', 'card'); Sent = "AGENT_ANSWER --extra 'tag:s:t1' --extra 'answer:s:confirm' --extra 'channel:s:card'" }
        )
        foreach ($case in $calls) {
            $call = $case.Call
            $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device @call -PrintCall 2>&1) -join "`n"
            $exit = $LASTEXITCODE

            $exit | Should -Be 0 -Because ($call -join ' ')
            $output | Should -BeExactly "$hookCall$($case.Sent)"
        }
    }

    It 'refuses a value of the conversation hooks outside its list before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $do = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device conversation-control -Do restart 2>&1) -join "`n"
        $doExit = $LASTEXITCODE
        $limits = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device conversation-control -Do limits -Limits 50/5 2>&1) -join "`n"
        $limitsExit = $LASTEXITCODE
        $channel = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-answer -Tag t1 -Answer yes -Channel screen 2>&1) -join "`n"
        $channelExit = $LASTEXITCODE

        $doExit | Should -Not -Be 0
        $do | Should -BeLike "*Cannot validate argument on parameter 'Do'*"
        $limitsExit | Should -Not -Be 0
        $limits | Should -BeLike "*Cannot validate argument on parameter 'Limits'*"
        $channelExit | Should -Not -Be 0
        $channel | Should -BeLike "*Cannot validate argument on parameter 'Channel'*"
    }

    It 'refuses a -Do of the other hook, -Limits without -Do limits, -Action without -Do tap or send-later, -HandOver without a stand-in round, conversation-type''s options without -Tag, conversation-type without -Text, and -Do or -Channel with a command that takes neither' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        # The refusal of conversation-control's -Do is longer than the console's width, at which the shell would wrap the
        # error that shows it, so this one prints its message on one line.
        $control = (& pwsh -NoProfile -Command "try { & '$hook' -Serial no-such-device conversation-control -Do touch } catch { `$_.Exception.Message; exit 1 }" 2>&1) -join "`n"
        $goal = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device goal-control 2>&1) -join "`n"
        $limits = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device conversation-control -Do expire -Limits 50/5/10 2>&1) -join "`n"
        $action = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device goal-control -Do touch -Action stop 2>&1) -join "`n"
        $tap = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device goal-control -Do send-later 2>&1) -join "`n"
        $handOver = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-task -Clear -HandOver 2>&1) -join "`n"
        $options = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device conversation-type -Text 'Find the number of Ana Test.' -Model gpt-6-luna 2>&1) -join "`n"
        $typed = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device conversation-type -Tag t1 2>&1) -join "`n"
        $doElsewhere = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device state -Do new 2>&1) -join "`n"
        $channelElsewhere = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-task -Tag t1 -Channel card 2>&1) -join "`n"

        $control | Should -BeLike '*conversation-control needs -Do new, expire, expire-typed, limits, limits-check, restore-check, transcript-check, decisions-check, requests-begin, requests-check or delete-typed.*'
        $goal | Should -BeLike '*goal-control needs -Do tap, touch, speak, focus, refuse, refuse-off, send-later or stop-typed.*'
        $limits | Should -BeLike '*-Limits needs conversation-control -Do limits.*'
        $action | Should -BeLike '*goal-control needs -Action with -Do tap or send-later, and only with them.*'
        $tap | Should -BeLike '*goal-control needs -Action with -Do tap or send-later, and only with them.*'
        $handOver | Should -BeLike '*-HandOver needs voice-task -Seconds and -Reply.*'
        $options | Should -BeLike '*conversation-type takes -Model, -Live and -Marker only with -Tag.*'
        $typed | Should -BeLike '*conversation-type needs -Text with the words to type.*'
        $doElsewhere | Should -BeLike '*-Do needs conversation-control, goal-control, customization-eval or folder-spike.*'
        $channelElsewhere | Should -BeLike '*-Channel needs agent-answer.*'
    }

    It 'accepts voice-memory -Purge -Auto, prints the content call, and refuses -Purge and -Auto with another command or another value' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        # -PrintCall ends the hook before its device check, which would start adb's server.
        $memory = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-memory -Purge -Auto FALSE -PrintCall 2>&1) -join "`n"
        $memoryExit = $LASTEXITCODE
        $elsewhere = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-state -Purge 2>&1) -join "`n"
        $elsewhereExit = $LASTEXITCODE
        $auto = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-memory -Auto maybe 2>&1) -join "`n"

        $memoryExit | Should -Be 0
        $memory | Should -BeExactly "content call --uri content://dev.kestrel.hooks --method VOICE_MEMORY --extra 'purge:b:true' --extra 'auto:b:false'"
        $elsewhereExit | Should -Not -Be 0
        $elsewhere | Should -BeLike '*-Purge and -Auto need voice-memory.*'
        $auto | Should -BeLike "*Cannot validate argument on parameter 'Auto'*"
    }

    # Plan 8F (fix 92): the owner's found contacts, counted, or deleted with -Clear.
    It 'prints the content call of found-contacts, with -Clear and without it' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $count = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device found-contacts -PrintCall 2>&1) -join "`n"
        $countExit = $LASTEXITCODE
        $clear = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device found-contacts -Clear -PrintCall 2>&1) -join "`n"
        $clearExit = $LASTEXITCODE

        $countExit | Should -Be 0
        $count | Should -BeExactly 'content call --uri content://dev.kestrel.hooks --method FOUND_CONTACTS'
        $clearExit | Should -Be 0
        $clear | Should -BeExactly "content call --uri content://dev.kestrel.hooks --method FOUND_CONTACTS --extra 'clear:b:true'"
    }

    # The web research plan, Task 8: a session's network access, and the web hosts since a mark of the network log.
    It 'sends -Network with customization-eval -Do open and -After with network-allowlist, and refuses both elsewhere' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '

        $open = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do open -Fixture none -Network Full -PrintCall 2>&1) -join "`n"
        $after = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device network-allowlist -After 1234 -PrintCall 2>&1) -join "`n"
        $openElsewhere = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do list -Network full -PrintCall 2>&1) -join "`n"
        $openElsewhereExit = $LASTEXITCODE
        $afterElsewhere = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device offer-counts -After 1234 -PrintCall 2>&1) -join "`n"
        $afterElsewhereExit = $LASTEXITCODE
        $noMark = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device network-allowlist -After now -PrintCall 2>&1) -join "`n"
        $noMarkExit = $LASTEXITCODE

        $open | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:open' --extra 'fixture:s:none' --extra 'network:s:full'"
        $after | Should -BeExactly "${hookCall}NETWORK_ALLOWLIST --extra 'after:s:1234'"
        $openElsewhereExit | Should -Not -Be 0
        $openElsewhere | Should -BeLike '*-Mode, -AgentFree and -Network need customization-eval -Do open.*'
        $afterElsewhereExit | Should -Not -Be 0
        $afterElsewhere | Should -BeLike '*-After needs network-allowlist.*'
        $noMarkExit | Should -Not -Be 0
        $noMark | Should -BeLike "*Cannot validate argument on parameter 'After'*"
    }

    # Plan 8I, Task 6: the "Ask Kestrel?" offer's counts by week, all of them or from -Since on.
    It 'prints the content call of offer-counts, with -Since as the since extra and without it, and refuses -Since elsewhere or as no instant' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        $all = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device offer-counts -PrintCall 2>&1) -join "`n"
        $allExit = $LASTEXITCODE
        $since = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device offer-counts -Since 2026-12-07T10:00:00Z -PrintCall 2>&1) -join "`n"
        $sinceExit = $LASTEXITCODE
        $elsewhere = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device found-contacts -Since 2026-12-07T10:00:00Z -PrintCall 2>&1) -join "`n"
        $elsewhereExit = $LASTEXITCODE
        $noInstant = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device offer-counts -Since yesterday -PrintCall 2>&1) -join "`n"
        $noInstantExit = $LASTEXITCODE

        $allExit | Should -Be 0
        $all | Should -BeExactly 'content call --uri content://dev.kestrel.hooks --method OFFER_COUNTS'
        $sinceExit | Should -Be 0
        $since | Should -BeExactly "content call --uri content://dev.kestrel.hooks --method OFFER_COUNTS --extra 'since:s:2026-12-07T10\:00\:00Z'"
        $elsewhereExit | Should -Not -Be 0
        $elsewhere | Should -BeLike '*-Since needs offer-counts.*'
        $noInstantExit | Should -Not -Be 0
        $noInstant | Should -BeLike "*Cannot validate argument on parameter 'Since'*"
    }

    # Plan 6C: the switch "Mark untrusted text", which only agent-settings takes.
    It 'accepts agent-settings -Datamarking true, false or default, prints the content call, and refuses another value or another command' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        # -PrintCall ends the hook before its device check, which would start adb's server.
        $accepted = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-settings -Datamarking Default -PrintCall 2>&1) -join "`n"
        $acceptedExit = $LASTEXITCODE
        $refused = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-settings -Datamarking maybe -PrintCall 2>&1) -join "`n"
        $refusedExit = $LASTEXITCODE
        $elsewhere = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-state -Tag t1 -Datamarking true -PrintCall 2>&1) -join "`n"
        $elsewhereExit = $LASTEXITCODE

        $acceptedExit | Should -Be 0
        $accepted | Should -BeExactly "content call --uri content://dev.kestrel.hooks --method AGENT_SETTINGS --extra 'datamarking:s:default'"
        $refusedExit | Should -Not -Be 0
        $refused | Should -BeLike "*Cannot validate argument on parameter 'Datamarking'*"
        $elsewhereExit | Should -Not -Be 0
        $elsewhere | Should -BeLike '*-Datamarking needs agent-settings.*'
    }

    It 'accepts agent-live, which opens and closes the live session of sitting 2, passes every argument check and prints the content call' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        # -PrintCall ends the hook before its device check, which would start adb's server under this pipe and hang where
        # no server runs yet, as on CI.
        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-live -On false -PrintCall 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Be 0
        $output | Should -BeExactly "content call --uri content://dev.kestrel.hooks --method AGENT_LIVE --extra 'on:b:false'"
    }

    # The whole-plan review of plan 7G, M4: agent-script's check, which reads a script and installs nothing.
    It 'sends agent-script -File -Check as the hook''s check and refuses -Check without -File, with -Clear or with another command' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        # -PrintCall ends the hook before its device check, which would start adb's server.
        $check = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-script -File task.json -Check -PrintCall 2>&1) -join "`n"
        $checkExit = $LASTEXITCODE
        $noFile = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-script -Check 2>&1) -join "`n"
        $noFileExit = $LASTEXITCODE
        $clear = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-script -File task.json -Check -Clear 2>&1) -join "`n"
        $elsewhere = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-state -Tag t1 -Check 2>&1) -join "`n"

        $checkExit | Should -Be 0
        $check | Should -BeExactly "content call --uri content://dev.kestrel.hooks --method AGENT_SCRIPT --extra 'file:s:task.json' --extra 'check:b:true'"
        $noFileExit | Should -Not -Be 0
        $noFile | Should -BeLike '*-Check needs agent-script -File, without -Clear.*'
        $clear | Should -BeLike '*-Check needs agent-script -File, without -Clear.*'
        $elsewhere | Should -BeLike '*-Check needs agent-script -File, without -Clear.*'
    }

    It 'refuses customization-eval without its action or with another action''s arguments before it reaches a device' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'

        # The refusals without -Do and without -Session are longer than the console's width, at which the shell would wrap
        # the error that shows them, so these two print their messages on one line.
        $noDo = (& pwsh -NoProfile -Command "try { & '$hook' -Serial no-such-device customization-eval } catch { `$_.Exception.Message; exit 1 }" 2>&1) -join "`n"
        $noDoExit = $LASTEXITCODE
        $fixture = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do list -Fixture assist 2>&1) -join "`n"
        $noSession = (& pwsh -NoProfile -Command "try { & '$hook' -Serial no-such-device customization-eval -Do close } catch { `$_.Exception.Message; exit 1 }" 2>&1) -join "`n"
        $noToken = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do owner-canaries -Remove 2>&1) -join "`n"
        $badSession = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do close -Session 'Bad/1' 2>&1) -join "`n"
        $untagged = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device conversation-type -Text 'Turn on dark mode' -Session 0123456789abcdef 2>&1) -join "`n"

        $noDoExit | Should -Not -Be 0
        $noDo | Should -BeLike '*customization-eval needs -Do open, state, clock-policy, close, list, owner-check, canaries, scan, export, share, owner-canaries, owner-lease, clear-canaries, routine-match, conversion-state, holds, suggestion-accept, learning-state, skill-draft, draft-approve, owner-store-state, owner-store-restore, folder-pick, folder-state, sync, pending, folder-scan, import, folder-reserve or folder-unreserve.*'
        $fixture | Should -BeLike '*-Fixture needs customization-eval -Do open or import.*'
        $noSession | Should -BeLike '*customization-eval needs -Session with -Do state, clock-policy, close, export, share, holds, suggestion-accept, learning-state, skill-draft, draft-approve, folder-pick, folder-state, sync, pending, folder-scan or import, and takes it only with them, routine-match or conversion-state.*'
        $noToken | Should -BeLike '*customization-eval -Do owner-canaries needs -Text.*'
        $badSession | Should -BeLike "*Cannot validate argument on parameter 'Session'*"
        $untagged | Should -BeLike '*-Session needs customization-eval, agent-memory, agent-script, voice-expect without -Result, or conversation-type or voice with -Tag.*'
    }

    It 'accepts customization-eval, its clear-canaries, its owner-lease and a session''s tagged input, passes every argument check and prints the content call' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '

        $open = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do open -Fixture assist -Mode Relaxed -AgentFree dev.kestrel.testapp -PrintCall 2>&1) -join "`n"
        $openExit = $LASTEXITCODE
        $typed = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device conversation-type -Text 'Turn on dark mode' -Tag t1 -Session 0123456789abcdef -PrintCall 2>&1) -join "`n"
        $typedExit = $LASTEXITCODE
        $match = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do routine-match -Text 'turn on dark mode' -Session 0123456789abcdef -PrintCall 2>&1) -join "`n"
        $clear = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do clear-canaries -PrintCall 2>&1) -join "`n"
        $lease = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do owner-lease -Text kestrelowner0123456789abcdef -PrintCall 2>&1) -join "`n"

        $openExit | Should -Be 0
        $open | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:open' --extra 'fixture:s:assist' --extra 'mode:s:relaxed' --extra 'agentFree:s:dev.kestrel.testapp'"
        $typedExit | Should -Be 0
        $typed | Should -BeExactly "${hookCall}CONVERSATION_TYPE --extra 'text:s:Turn on dark mode' --extra 'tag:s:t1' --extra 'session:s:0123456789abcdef'"
        $match | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'text:s:turn on dark mode' --extra 'do:s:routine-match' --extra 'session:s:0123456789abcdef'"
        $clear | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:clear-canaries'"
        $lease | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'text:s:kestrelowner0123456789abcdef' --extra 'do:s:owner-lease'"
    }

    It 'sends agent-script and voice-expect with an evaluation session, in whose context alone a hook''s task gets a model (plan 9C)' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '

        $script = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-script -File task.json -Session 0123456789abcdef -PrintCall 2>&1) -join "`n"
        $scriptExit = $LASTEXITCODE
        $clear = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device agent-script -Clear -Session 0123456789abcdef -PrintCall 2>&1) -join "`n"
        $clearExit = $LASTEXITCODE
        $expect = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-expect -Text 'Kestrel, open Waze.' -Tag t1 -Session 0123456789abcdef -PrintCall 2>&1) -join "`n"
        $expectExit = $LASTEXITCODE
        $result = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device voice-expect -Result -Tag t1 -Session 0123456789abcdef 2>&1) -join "`n"

        $scriptExit | Should -Be 0
        $script | Should -BeExactly "${hookCall}AGENT_SCRIPT --extra 'file:s:task.json' --extra 'session:s:0123456789abcdef'"
        $clearExit | Should -Be 0
        $clear | Should -BeExactly "${hookCall}AGENT_SCRIPT --extra 'clear:b:true' --extra 'session:s:0123456789abcdef'"
        $expectExit | Should -Be 0
        $expect | Should -BeLike "${hookCall}VOICE_EXPECT --extra 'text:s:Kestrel, open Waze.' --extra 'tag:s:t1'*--extra 'session:s:0123456789abcdef'"
        $result | Should -BeLike '*-Session needs customization-eval, agent-memory, agent-script, voice-expect without -Result, or conversation-type or voice with -Tag.*'
    }

    It 'sends customization-eval -Do holds and suggestion-accept for a session, and refuses them without one (plan 8E''s final fix round)' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '
        $holds = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do holds -Session 0123456789abcdef -PrintCall 2>&1) -join "`n"
        $holdsExit = $LASTEXITCODE
        $accept = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do suggestion-accept -Session 0123456789abcdef -PrintCall 2>&1) -join "`n"
        $acceptExit = $LASTEXITCODE
        $alone = (& pwsh -NoProfile -Command "try { & '$hook' -Serial no-such-device customization-eval -Do holds -PrintCall } catch { `$_.Exception.Message; exit 1 }" 2>&1) -join "`n"
        $aloneExit = $LASTEXITCODE

        $holdsExit | Should -Be 0
        $holds | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:holds' --extra 'session:s:0123456789abcdef'"
        $acceptExit | Should -Be 0
        $accept | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:suggestion-accept' --extra 'session:s:0123456789abcdef'"
        $aloneExit | Should -Not -Be 0
        $alone | Should -BeLike '*customization-eval needs -Session with -Do state, clock-policy, close, export, share, holds, suggestion-accept, learning-state, skill-draft, draft-approve, folder-pick, folder-state, sync, pending, folder-scan or import, and takes it only with them, routine-match or conversion-state.*'
    }

    It 'sends customization-eval -Do learning-state, skill-draft with its dry script and draft-approve for a session, and names them among its actions (plan 8H)' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '
        $session = '0123456789abcdef'

        $state = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do learning-state -Session $session -PrintCall 2>&1) -join "`n"
        $stateExit = $LASTEXITCODE
        $draft = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do skill-draft -Session $session -Text skill-draft.json -PrintCall 2>&1) -join "`n"
        $draftExit = $LASTEXITCODE
        $approve = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do draft-approve -Session $session -PrintCall 2>&1) -join "`n"
        $approveExit = $LASTEXITCODE
        $noScript = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do skill-draft -Session $session -PrintCall 2>&1) -join "`n"
        $noScriptExit = $LASTEXITCODE
        $noSession = (& pwsh -NoProfile -Command "try { & '$hook' -Serial no-such-device customization-eval -Do learning-state -PrintCall } catch { `$_.Exception.Message; exit 1 }" 2>&1) -join "`n"
        $noDo = (& pwsh -NoProfile -Command "try { & '$hook' -Serial no-such-device customization-eval } catch { `$_.Exception.Message; exit 1 }" 2>&1) -join "`n"

        $stateExit | Should -Be 0
        $state | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:learning-state' --extra 'session:s:$session'"
        $draftExit | Should -Be 0
        $draft | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'script:s:skill-draft.json' --extra 'do:s:skill-draft' --extra 'session:s:$session'"
        $approveExit | Should -Be 0
        $approve | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:draft-approve' --extra 'session:s:$session'"
        $noScriptExit | Should -Not -Be 0
        $noScript | Should -BeLike '*customization-eval -Do skill-draft needs -Text.*'
        $noSession | Should -BeLike '*customization-eval needs -Session with -Do *learning-state, skill-draft, draft-approve*'
        $noDo | Should -BeLike '*customization-eval needs -Do *suggestion-accept, learning-state, skill-draft, draft-approve, owner-store-state*'
    }

    It 'prints the content call of conversion-state, the owner''s and a session''s' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $hookCall = 'content call --uri content://dev.kestrel.hooks --method '

        $owner = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do conversion-state -PrintCall 2>&1) -join "`n"
        $session = (& pwsh -NoProfile -File $hookRunner $hook -Serial no-such-device customization-eval -Do conversion-state -Session 0123456789abcdef -PrintCall 2>&1) -join "`n"

        $owner | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:conversion-state'"
        $session | Should -BeExactly "${hookCall}CUSTOMIZATION_EVAL --extra 'do:s:conversion-state' --extra 'session:s:0123456789abcdef'"
    }

    It 'calls customization-eval -Do folder-pick with its session' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $call = (& pwsh -NoProfile -File $hookRunner $hook -Serial emulator-5554 customization-eval -Do folder-pick -Session 0123456789abcdef0123456789abcdef -PrintCall 2>&1) -join "`n"
        $LASTEXITCODE | Should -Be 0
        $call | Should -Match "--method CUSTOMIZATION_EVAL .*'do:s:folder-pick'"
        $call | Should -Match "'session:s:0123456789abcdef0123456789abcdef'"
    }

    It 'refuses customization-eval -Do import without -Fixture' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $refused = (& pwsh -NoProfile -File $hookRunner $hook -Serial emulator-5554 customization-eval -Do import -Session 0123456789abcdef0123456789abcdef -PrintCall 2>&1) -join "`n"
        $LASTEXITCODE | Should -Not -Be 0
        $refused | Should -BeLike '*-Do import needs -Fixture*'
    }

    It 'refuses customization-eval -Do folder-reserve without the folder in -Text' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $ErrorActionPreference = 'Continue'
        $refused = (& pwsh -NoProfile -File $hookRunner $hook -Serial emulator-5554 customization-eval -Do folder-reserve -PrintCall 2>&1) -join "`n"
        $LASTEXITCODE | Should -Not -Be 0
        $refused | Should -BeLike '*-Do folder-reserve needs -Text*'
    }

    It 'calls folder-spike with its action, label and text' {
        $hook = Join-Path $PSScriptRoot '..\hook.ps1'
        $call = (& pwsh -NoProfile -File $hookRunner $hook -Serial emulator-5554 folder-spike -Do check -Label a -PrintCall 2>&1) -join "`n"
        $LASTEXITCODE | Should -Be 0
        $call | Should -BeExactly "content call --uri content://dev.kestrel.hooks --method FOLDER_SPIKE --extra 'label:s:a' --extra 'do:s:check'"
    }
}

Describe 'hook.ps1 on a clean AVD' {
    BeforeAll {
        . "$PSScriptRoot\FakeProgram.ps1"
        . "$PSScriptRoot\ScriptLibrary.ps1"
        . "$PSScriptRoot/../lib/Host.ps1"
        # hook.ps1 reaches the fake device only on a device host, so it runs from a copy of the scripts that is one.
        $root = Join-Path $TestDrive 'repository'
        Copy-ScriptLibrary -Root $root -Library 'HookCall.ps1', 'DeviceGuard.ps1', 'Session.ps1'
        Set-FakeDeviceHost -Root $root
        $hook = Join-Path $root 'scripts\hook.ps1'
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\hook.ps1') -Destination $hook
        # hook.ps1 runs in its own pwsh, so the fake adb stands where Get-Adb looks: in the SDK of ANDROID_HOME.
        $sdk = Join-Path $TestDrive 'sdk'
        New-Item -ItemType Directory -Path (Join-Path $sdk 'platform-tools') | Out-Null
        $tools = Join-Path $sdk 'platform-tools'
        $program = New-FakeProgram -Name fake-adb -Folder $tools
        Move-Item -LiteralPath $program -Destination (Join-Path $tools (Get-HostProgramName 'adb'))
        $device = Join-Path $TestDrive 'device.json'
        $saved = @{}
        foreach ($name in 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'ANDROID_AVD_HOME', 'KESTREL_FAKE_ADB') { $saved[$name] = [Environment]::GetEnvironmentVariable($name) }
        # Use-KestrelToolchain needs an AVD folder, which the fake does not use.
        $env:ANDROID_HOME = $sdk
        $env:ANDROID_SDK_ROOT = $null
        $env:ANDROID_AVD_HOME = $TestDrive
        $env:KESTREL_FAKE_ADB = $device
    }

    AfterAll {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }

    BeforeEach {
        $state = [ordered]@{
            avd = 'kestrel-api37b'; model = 'sdk_gphone64_x86_64'; settings = @{}; packages = [ordered]@{ 'dev.kestrel' = '2026-11-20 10:11:12' }
            accounts = 0; keepsTiles = $false; failures = 0; calls = @(); refused = @()
        }
        [IO.File]::WriteAllText($device, (ConvertTo-Json -Depth 3 -InputObject $state))
    }

    It 'refuses <Name>, which needs the owner''s AVD, before it calls Kestrel' -ForEach @(
        @{ Name = 'provider-live'; Arguments = @('provider-live', '-Case', 'text', '-Model', 'GPT-6 Luna') }
        @{ Name = 'a task with -Live'; Arguments = @('voice', '-Send', 'heard', '-Text', 'Kestrel, open the clock.', '-Tag', 'k', '-Live') }
        @{ Name = 'agent-live -On true'; Arguments = @('agent-live', '-On', 'true') }
    ) {
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial emulator-5560 @Arguments 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Not -Be 0
        $output | Should -BeLike "*Refusing to use emulator-5560 (kestrel-api37b): this run needs the owner's AVD kestrel-api37*"
        @(([IO.File]::ReadAllText($device) | ConvertFrom-Json).calls | Where-Object { $_ -like 'content call*' }) | Should -BeNullOrEmpty
    }
    It 'refuses <Name> on a clean AVD that holds a Google account, before the hook reaches Kestrel' -ForEach @(
        @{ Name = 'a tap'; Arguments = @('tap', '-Number', '3'); Method = 'TAP' }
        @{ Name = 'typing'; Arguments = @('type', '-Text', 'hello'); Method = 'TYPE' }
        @{ Name = 'customization-eval -Do owner-store-state'; Arguments = @('customization-eval', '-Do', 'owner-store-state'); Method = 'CUSTOMIZATION_EVAL' }
    ) {
        $state = [IO.File]::ReadAllText($device) | ConvertFrom-Json
        $state.accounts = 1
        [IO.File]::WriteAllText($device, (ConvertTo-Json -Depth 3 -InputObject $state))
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial emulator-5560 @Arguments 2>&1) -join "`n"
        $exit = $LASTEXITCODE

        $exit | Should -Not -Be 0
        # pwsh wraps an error's message at the console's width, so the test looks for parts that fit on one line.
        $output | Should -BeLike '*kestrel-api37b on emulator-5560 is a clean AVD*'
        $output | Should -BeLike '*emulator-5560 has 1 Google accounts*'
        @(([IO.File]::ReadAllText($device) | ConvertFrom-Json).calls | Where-Object { $_ -like "*--method $Method*" }) | Should -BeNullOrEmpty
    }

    It 'runs the clean guard''s own read <Name> without the clean check, which reads through it' -ForEach @(
        @{ Name = 'provider-standin'; Arguments = @('provider-standin'); Method = 'PROVIDER_STANDIN' }
        @{ Name = 'customization-eval -Do owner-check'; Arguments = @('customization-eval', '-Do', 'owner-check'); Method = 'CUSTOMIZATION_EVAL' }
    ) {
        $state = [IO.File]::ReadAllText($device) | ConvertFrom-Json
        $state.accounts = 1
        [IO.File]::WriteAllText($device, (ConvertTo-Json -Depth 3 -InputObject $state))
        $ErrorActionPreference = 'Continue'

        $output = (& pwsh -NoProfile -File $hookRunner $hook -Serial emulator-5560 @Arguments 2>&1) -join "`n"

        $output | Should -Not -BeLike '*is a clean AVD*'
        @(([IO.File]::ReadAllText($device) | ConvertFrom-Json).calls | Where-Object { $_ -like "*--method $Method*" }).Count | Should -Be 1
    }
}
