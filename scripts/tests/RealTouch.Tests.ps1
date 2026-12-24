# Tests of scripts\lib\RealTouch.ps1, the one helper of every step that needs the owner's real finger (plan 9C), with the
# device's shell mocked. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"
    . "$PSScriptRoot\..\lib\RealTouch.ps1"
    function Invoke-SettingsCommand([string]$Serial, [string]$Command) { }
    # The phone's answer to an order of the real-touch screen, as 'am broadcast' prints it.
    function New-PromptAnswer([string]$Pairs, [string]$Big = 'WAIT', [string]$Small = 'Do not touch the screen yet.') {
        @('Broadcasting: Intent { flg=0x400000 cmp=dev.kestrel.testapp/.TouchPromptReceiver (has extras) }', "Broadcast completed: result=-1, data=`"$Pairs;$Big;$Small`"")
    }
}

Describe 'The real-touch helper' {
    BeforeEach {
        Mock Start-Sleep { }
        Mock Invoke-Beep { }
        $script:shown = [Collections.Generic.List[string]]::new()
        $script:orders = [Collections.Generic.List[string]]::new()
        $mirror = { param($Line) $script:shown.Add($Line) }
        # The phone: armed after 'arm', with the touches that $script:touches gives, and the outcome that 'finish' names.
        $script:touches = 0
        $script:early = 0
        Mock Invoke-SettingsCommand {
            $script:orders.Add($Command)
            if ($Command -match '--es do arm') { return New-PromptAnswer 'phase=armed target=screen left=25 outcome=none early=0 touches=0 late=0' 'TOUCH NOW' 'Touch the middle of the screen once.' }
            if ($Command -match '--es do state') { return New-PromptAnswer "phase=armed target=screen left=3 outcome=none early=$($script:early) touches=$($script:touches) late=0" 'TOUCH NOW' 'Touch the middle of the screen once.' }
            if ($Command -match '--es do finish --es outcome (\S+)') {
                $words = @{ 'acted' = @('TOUCH REGISTERED', 'Touch registered. Kestrel stopped its task.'); 'not-acted' = @('TOUCH REGISTERED', 'Touch registered, but Kestrel did not stop its task.'); 'no-touch' = @('NO TOUCH', 'No touch was detected.') }[$Matches[1]]
                return New-PromptAnswer "phase=finished target=none left=none outcome=$($Matches[1]) early=$($script:early) touches=$($script:touches) late=0" $words[0] $words[1]
            }
            New-PromptAnswer 'phase=waiting target=none left=none outcome=none early=0 touches=0 late=0'
        }
    }

    It 'reads the phone''s answer and its words, and refuses an order that the phone did not take' {
        $answer = Send-TouchPrompt 'R58N66RVD7Z' @{ do = 'reset' }

        $answer.Pairs['phase'] | Should -Be 'waiting'
        $answer.Big | Should -Be 'WAIT'
        $answer.Small | Should -Be 'Do not touch the screen yet.'
        $script:orders[0] | Should -Be 'am broadcast -n dev.kestrel.testapp/.TouchPromptReceiver --es do reset'

        Mock Invoke-SettingsCommand { @('Broadcasting: Intent { }', 'Broadcast completed: result=0, data="failed"') }
        { Send-TouchPrompt 'R58N66RVD7Z' @{ do = 'arm'; target = 'screen'; seconds = 25 } } | Should -Throw '*did not take*'
    }

    It 'timestamps both fixture cues in the run output and refuses unfamiliar phone text' {
        $lines = @(Invoke-RealTouch -Device fixture -Target screen -Ready { $true } -Watch { @{ Acted = $false } } 6>&1)
        "$($lines[0])" | Should -Match '^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d owner touch: The phone now shows TOUCH NOW and counts down from 25: Touch the middle'
        "$($lines[1])" | Should -Match '^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d owner touch: The phone now shows NO TOUCH: No touch was detected\.'

        Mock Invoke-SettingsCommand { New-PromptAnswer 'phase=armed' 'TOUCH NOW' 'private fixture' }
        { Invoke-RealTouch -Device fixture -Target screen -Ready { $true } -Watch { @{ Acted = $false } } -Mirror $mirror } | Should -Throw '*unexpected real-touch words*'
        $script:shown.Count | Should -Be 0
    }

    It 'sounds the owner''s cue, with its reason, when the phone shows TOUCH NOW' {
        Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Seconds 25 -Ready { $true } -Watch { [pscustomobject]@{ Acted = $true; Detail = 'end=INTERRUPTED' } } -Mirror $mirror | Out-Null

        Should -Invoke Invoke-Beep -Times 1 -Exactly -ParameterFilter { $OwnerItem -and $Reason -eq 'touch now' }
    }

    It 'refuses a window shorter than 20 seconds before anything reaches the phone' {
        { Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Seconds 19 -Ready { $true } -Watch { $null } -Mirror $mirror } | Should -Throw '*at least 20 seconds*'
        $script:orders.Count | Should -Be 0
    }

    It 'shows TOUCH NOW only after the watcher is armed and the task runs, and never when they are not' {
        $script:ready = 0
        { Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Ready { $script:ready++; $false } -Watch { $null } -Mirror $mirror -ReadySeconds 2 } | Should -Throw '*not armed*'
        $script:ready | Should -BeGreaterThan 1
        @($script:orders | Where-Object { $_ -match '--es do arm' }).Count | Should -Be 0
    }

    It 'ends the window as soon as Kestrel acted, and the phone and the console say "Touch registered"' {
        $script:touches = 1
        $script:watched = 0
        $result = Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Seconds 25 -Ready { $true } -Watch {
            $script:watched++
            if ($script:watched -lt 3) { $null } else { [pscustomobject]@{ Acted = $true; Detail = 'end=INTERRUPTED ownerTouches=1 signals=0' } }
        } -Mirror $mirror

        $result.Outcome | Should -Be 'acted'
        $result.Touches | Should -Be 1
        $result.Detail | Should -Be 'end=INTERRUPTED ownerTouches=1 signals=0'
        @($script:orders | Where-Object { $_ -match '--es do arm --es target screen --ei seconds 25' }).Count | Should -Be 1
        @($script:orders | Where-Object { $_ -match '--es do finish --es outcome acted' }).Count | Should -Be 1
        ($script:shown -join "`n") | Should -Match 'TOUCH NOW'
        ($script:shown -join "`n") | Should -Match 'Touch registered\. Kestrel stopped its task\.'
    }

    It 'tells a touch that reached the screen without Kestrel acting apart from no touch at all' {
        $script:touches = 1
        $script:clock = 0
        Mock Get-RealTouchClock { $script:clock += 1; $script:clock }
        $result = Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Seconds 20 -Ready { $true } -Watch { $null } -Mirror $mirror
        $result.Outcome | Should -Be 'not-acted'
        ($script:shown -join "`n") | Should -Match 'Touch registered, but Kestrel did not stop its task\.'

        $script:touches = 0
        $script:early = 2
        $script:clock = 0
        $script:shown.Clear()
        $result = Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Seconds 20 -Ready { $true } -Watch { $null } -Mirror $mirror
        $result.Outcome | Should -Be 'no-touch'
        $result.Early | Should -Be 2
        ($script:shown -join "`n") | Should -Match 'No touch was detected\.'
    }

    It 'waits the whole window for a touch, and a task that ended by itself is no touch of the owner''s' {
        $script:clock = 0
        Mock Get-RealTouchClock { $script:clock += 0.5; $script:clock }
        $script:watched = 0
        $result = Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Seconds 20 -Ready { $true } -Watch { $script:watched++; $null } -Mirror $mirror
        $script:watched | Should -BeGreaterOrEqual 39

        $script:clock = 0
        $result = Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Seconds 20 -Ready { $true } -Watch { [pscustomobject]@{ Acted = $false; Detail = 'end=FAILED_BY_MODEL ownerTouches=0 signals=0' } } -Mirror $mirror
        $result.Outcome | Should -Be 'no-touch'
        $result.Detail | Should -Be 'end=FAILED_BY_MODEL ownerTouches=0 signals=0'
    }

    It 'does not credit an interruption without an in-window touch, even after an early touch' {
        $script:early = 1
        $result = Invoke-RealTouch -Device 'R58N66RVD7Z' -Target screen -Ready { $true } -Watch {
            [pscustomobject]@{ Acted = $true; Detail = 'end=INTERRUPTED signals=1' }
        } -Mirror $mirror
        $result.Outcome | Should -Be 'no-touch'
        $result.Detail | Should -Match 'INTERRUPTED'
        $script:orders[-1] | Should -Match 'outcome no-touch'
    }

    It 'runs a dry run''s stand-in touch only after TOUCH NOW shows' {
        $script:touches = 1
        $result = Invoke-RealTouch -Device 'emulator-5554' -Target button -Ready { $true } -Watch { [pscustomobject]@{ Acted = $true; Detail = 'x' } } -Mirror $mirror -Touch { $script:orders.Add('stand-in touch') }
        $result.Outcome | Should -Be 'acted'
        $arm = $script:orders.IndexOf(@($script:orders | Where-Object { $_ -match '--es do arm --es target button' })[0])
        $script:orders.IndexOf('stand-in touch') | Should -BeGreaterThan $arm
    }

    It 'says on the console what the phone will show, before the owner goes to it' {
        $text = Get-RealTouchPreview -Target button -Seconds 25 -Device 'the A71'
        $text | Should -Match 'WAIT'
        $text | Should -Match 'TOUCH NOW'
        $text | Should -Match '25'
        $text | Should -Match 'TAP HERE'
        $text | Should -Match 'Touch registered'
        $text | Should -Match 'No touch was detected'
        (Get-RealTouchPreview -Target screen -Seconds 20 -Device 'the A71') | Should -Match 'middle of the screen'
    }

    It 'opens the real-touch screen saying WAIT' {
        Open-RealTouchScreen 'R58N66RVD7Z'
        $script:orders[0] | Should -Match '--es do reset'
        $script:orders[1] | Should -Be 'am start -W -n dev.kestrel.testapp/.TouchPromptActivity'
    }
}
