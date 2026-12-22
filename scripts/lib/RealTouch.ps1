# The one helper of every step that needs the owner's real finger (plan 9C; the owner's rules of 2026-12-19). The phone
# itself says when to touch: :testapp's real-touch screen (TouchPromptActivity) is the task's own screen, so that his
# finger lands where Kestrel's touch detection works, and nothing of the test app stands between them. It says WAIT until
# the step's own check ($Ready) finds the watcher armed and the task running, then TOUCH NOW in large letters with a
# countdown of at least 20 seconds, and afterwards "Touch registered" or "No touch was detected". The console only mirrors
# the phone's words, which the phone answers itself. The screen counts every touch that starts on it, so that the result
# tells no touch in the window apart from a touch that Kestrel did not act on. Dot-source scripts\lib\Kestrel.ps1 and
# scripts\lib\Session.ps1 first.

# The real-touch screen and its driver, which only adb's shell reaches (it holds DUMP).
function Get-RealTouchScreen { 'dev.kestrel.testapp/.TouchPromptActivity' }
function Get-RealTouchReceiver { 'dev.kestrel.testapp/.TouchPromptReceiver' }

# The shortest window that a real touch gets, and the window that the steps give.
function Get-RealTouchMinimum { 20 }
function Get-RealTouchSeconds { 25 }

# Seconds since an arbitrary start; a function of its own, so that the tests give the window's time.
function Get-RealTouchClock { [Diagnostics.Stopwatch]::GetTimestamp() / [double][Diagnostics.Stopwatch]::Frequency }

# Sends one order ($Order: do and its extras) to the real-touch screen and returns its answer: Pairs (phase, target, left,
# outcome, early, touches, late), and Big and Small, the words that the phone shows now. Throws when the phone did not take
# the order. The words are fixed sentences of the test app, never a value of the owner's.
function Send-TouchPrompt([string]$Device, [Collections.IDictionary]$Order) {
    $extras = foreach ($name in 'do', 'target', 'seconds', 'outcome') {
        if (-not $Order.Contains($name)) { continue }
        if ($Order[$name] -is [int]) { "--ei $name $($Order[$name])" } else { "--es $name $($Order[$name])" }
    }
    $answer = @(Invoke-SettingsCommand -Serial $Device -Command "am broadcast -n $(Get-RealTouchReceiver) $($extras -join ' ')") -join "`n"
    if ($answer -notmatch 'Broadcast completed: result=-1, data="([^"]*)"') { throw "The real-touch screen did not take the order '$($Order['do'])'; is :testapp installed and its screen in front?" }
    $pairs, $big, $small = $Matches[1] -split ';', 3
    [pscustomobject]@{ Pairs = (ConvertFrom-HookPairs $pairs); Big = $big; Small = $small }
}

# Opens the real-touch screen, saying WAIT, as the screen on which the step then starts its task.
function Open-RealTouchScreen([string]$Device) {
    Send-TouchPrompt $Device ([ordered]@{ do = 'reset' }) | Out-Null
    Invoke-SettingsCommand -Serial $Device -Command "am start -W -n $(Get-RealTouchScreen)" | Out-Null
}

# What the console says before the owner goes to the phone: exactly what the phone will show, and what he does.
function Get-RealTouchPreview([ValidateSet('screen', 'button')][string]$Target, [int]$Seconds, [string]$Device) {
    $what = if ($Target -eq 'button') { 'tap the button TAP HERE on it once' } else { 'touch the middle of the screen once' }
    "The test screen on $Device says WAIT in large letters: do not touch it yet. Within about half a minute it says TOUCH NOW in large letters and counts down from $Seconds; only then $what. Afterwards it says ""Touch registered"" or ""No touch was detected""."
}

# One window of a real touch on $Device, whose real-touch screen is in front and holds the step's task. $Ready answers
# $true once the watcher is armed and the task runs; until then, at most $ReadySeconds, the phone keeps saying WAIT, and
# after that the helper throws without showing TOUCH NOW. Then the phone counts down $Seconds (at least 20), and $Watch,
# called every half second, answers $null while the task runs, or what ended it: Acted (Kestrel acted on the owner's
# touch) and Detail (kinds and counts only). $Touch, a dry run's stand-in, runs right after TOUCH NOW shows. Returns
# Outcome ('acted', 'not-acted': a touch reached the screen in the window and Kestrel did not act on it, or 'no-touch'),
# Touches, Early and Late (the screen's counts) and Detail; the phone and $Mirror then show the outcome's words.
function Invoke-RealTouch {
    param(
        [Parameter(Mandatory)][string]$Device,
        [Parameter(Mandatory)][ValidateSet('screen', 'button')][string]$Target,
        [int]$Seconds = (Get-RealTouchSeconds),
        [Parameter(Mandatory)][scriptblock]$Ready,
        [Parameter(Mandatory)][scriptblock]$Watch,
        [scriptblock]$Touch,
        [scriptblock]$Mirror = { param($Line) Write-OwnerItemLine "touch: $Line" },
        [double]$ReadySeconds = 15
    )
    if ($Seconds -lt (Get-RealTouchMinimum)) { throw "A real touch gets at least $(Get-RealTouchMinimum) seconds, not $Seconds." }
    $start = Get-RealTouchClock
    while (-not (& $Ready)) {
        if ((Get-RealTouchClock) - $start -ge $ReadySeconds) { throw "Kestrel's touch watcher is not armed or its task does not run, so the phone does not ask for a touch." }
        Start-Sleep -Milliseconds 500
    }
    $armed = Send-TouchPrompt $Device ([ordered]@{ do = 'arm'; target = $Target; seconds = $Seconds })
    if ($armed.Pairs['phase'] -ne 'armed') { throw 'The real-touch screen did not show TOUCH NOW.' }
    $instructions = @('TOUCH NOW;Touch the middle of the screen once.', 'TOUCH NOW;Tap the button TAP HERE once.')
    if (!$instructions.Contains("$($armed.Big);$($armed.Small)")) {
        throw 'Unexpected real-touch words at the start of the window.'
    }
    Invoke-Beep -OwnerItem -Reason 'touch now'
    & $Mirror "The phone now shows $($armed.Big) and counts down from ${Seconds}: $($armed.Small)"
    if ($Touch) { & $Touch }
    $opened = Get-RealTouchClock
    $ended = $null
    while (-not $ended -and (Get-RealTouchClock) - $opened -lt $Seconds) {
        $ended = & $Watch
        if (-not $ended) { Start-Sleep -Milliseconds 500 }
    }
    $state = (Send-TouchPrompt $Device ([ordered]@{ do = 'state' })).Pairs
    $touches = [int]$state['touches']
    $outcome = if ($touches -le 0) { 'no-touch' } elseif ($ended -and $ended.Acted) { 'acted' } else { 'not-acted' }
    $shown = Send-TouchPrompt $Device ([ordered]@{ do = 'finish'; outcome = $outcome })
    $results = @('TOUCH REGISTERED;Touch registered. Kestrel stopped its task.',
        'TOUCH REGISTERED;Touch registered, but Kestrel did not stop its task.', 'NO TOUCH;No touch was detected.')
    if (!$results.Contains("$($shown.Big);$($shown.Small)")) {
        throw 'Unexpected real-touch words at the end of the window.'
    }
    & $Mirror "The phone now shows $($shown.Big): $($shown.Small)"
    [pscustomobject]@{
        Outcome = $outcome
        Touches = $touches
        Early = [int]$state['early']
        Late = [int]$state['late']
        Detail = $(if ($ended) { $ended.Detail } else { '' })
    }
}
