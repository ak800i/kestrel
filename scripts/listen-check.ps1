# Checks the ways in which Kestrel's listening starts without a word from the owner (design spec, sections 8.5, 8.6 and
# 14.4), on a test device with Kestrel's debug build (scripts\install.ps1) and its speech models (scripts\push-models.ps1):
#   notification  while Kestrel's accessibility service is off, Android refuses a start through the hook with Kestrel
#             in the background; Kestrel's problems notification then offers "Start listening", and a tap on it in the
#             notification shade starts listening (design spec, section 14.6; spike S1). Android lets an app on the
#             power-save allowlist start in the background, so when the owner's "Unrestricted" battery use put Kestrel
#             on it, the check takes Kestrel off for its own run and puts it back at its end; an entry of the system's
#             own, which the shell cannot take away, skips the check. SystemUI's binding of Kestrel's tile lets Kestrel
#             start in the background too, and One UI keeps the tile bound for minutes after an unlock, so while it is
#             bound, the check takes the tile out of Quick Settings; the tile check puts it in again. The script finds
#             the button with 'uiautomator dump', whose file it deletes and never prints, because on a phone it holds the
#             text of the owner's notifications. When the shade shows Kestrel's notification collapsed, without its
#             button, the script first expands it with a swipe down on it. If this check fails, the problems
#             notification stays until Kestrel next listens, which the later checks bring about, or until you swipe it
#             away
#   tile      a tap on Kestrel's Quick Settings tile starts listening while Kestrel's accessibility service is off, and a
#             second tap pauses it
#   shortcut  the accessibility shortcut ('cmd accessibility call-system-action 13') starts listening, and a second press
#             pauses it
#   settings  with the accessibility service on, 'Kestrel, open settings' (a transcript that the hook sends) brings
#             Kestrel's settings app to the front, which the check reads from Kestrel's own times on the device (the
#             hook voice-times), because Android 13 may not print the activity in front as later versions do
#   call      on an emulator only, because only its console can place a call ('gsm call', 'gsm cancel'): with the
#             accessibility service on and Kestrel in the background, a call rings, Kestrel shows Ringing and Android
#             does not silence its recording; "decline" (a transcript that the hook sends) declines it, and "answer"
#             answers the next one, both through the call's heads-up notification; Kestrel shows In call. During that
#             call, with "Commands during a call" on (through the hook voice-call-commands, which the check puts back),
#             the debug build's screen with a "Mute" switch comes to the front, as another app's control with the label
#             of an in-call control: "Kestrel, mute" must bring the in-call screen to the front and turn its mute
#             control on, a second "Kestrel, mute" must leave the call muted, and the other screen's switch must stay
#             off. The check reads whether the call is muted in 'dumpsys audio', and the controls with 'uiautomator
#             dump' once Kestrel is done, because a dump while Kestrel searched for the control made the search fail.
#             Listening comes back when the call ends. Then, with the permission to answer calls, a plain "answer"
#             answers a third call through Android's call API and leaves the in-call screen behind, and "answer on
#             speaker" answers a fourth one, brings the in-call screen to the front and leaves its speaker control on
#             (the emulator has no earpiece, so its calls are on the speaker from the start). Last, with the swipe lock
#             screen on, a call that wakes the locked screen starts Kestrel's recording, which Android must not silence,
#             and "decline" declines it (design spec, section 8.7; spike S1). On a phone the check is skipped and changes
#             nothing
#   restart   after Android ended Kestrel's process ('am crash'), listening comes back once the accessibility service has
#             connected again. Android does not restart an app that crashed twice within 2 minutes, so wait 2 minutes
#             before you run the script again.
#   start     three starts through the hook with the accessibility service on, each timed on the device's own clock
#             (scripts\hook.ps1 voice-times): from the hook's start to listening and to the end of the engines' loads,
#             with Kestrel's PSS once they have loaded (design spec, section 8.5). Kestrel hears only the silent clip
#             microphone meanwhile. Kestrel listens once its speech detector and keyword spotter have loaded, seconds
#             before its recogniser and its voice, so the check fails when any start listened less than 500 ms before
#             its engines had all loaded, as a Kestrel that listens only after every engine has loaded does
#   memory    Kestrel's process ends with 'am crash' while Kestrel is off and starts again for the accessibility
#             service, which gives the PSS of a new process. Then, with Kestrel's purge of the allocator after Off
#             turned off for that process (scripts\hook.ps1 voice-memory -Auto false), five starts through the hook,
#             each turned off again, with Kestrel's PSS and native heap 5 s after each Off; then one purge
#             (voice-memory -Purge), the same values after it, and the automatic purge on again. The check fails when
#             Kestrel's process changed or its automatic purge was not off after an Off or the purge, when the allocator
#             refused the purge, and when the last Off kept more than 150 MB above the new process and the purge left
#             more than 150 MB too (design spec, sections 5.3 and 8.5). Kestrel hears only the silent clip microphone
#             meanwhile. Android does not restart an app that crashed twice within 2 minutes, so the check first waits
#             until 2 minutes have passed since the last crash of the run (the restart check's)
#   role      last, with Kestrel as the holder of the assistant role and its accessibility service off: the role alone
#             lets the hook start listening with Kestrel in the background, without silencing, and after 'am crash'
#             listening comes back once the assistant service is ready (design spec, sections 8.5 and 8.6). Without
#             -Reboot, the check first waits until 2 minutes have passed since the last crash of the run (the restart
#             or the memory check's). The holders of the role and the settings assistant, voice_interaction_service and
#             voice_recognition_service are put back afterwards.
#   reboot    with -Reboot: listening comes back after a reboot. On a phone, the script runs 'adb reboot'. On an
#             emulator, 'adb reboot' has crashed or frozen this computer's emulator in about half of the runs, also soon
#             after a cold boot, so the script instead closes it through Stop-KestrelEmulator ('sync' in Android, then
#             'adb emu kill', and the wait until its qemu process has ended and adb lists it no more), and starts it again with
#             scripts\start-emulator.ps1 -ColdBoot, which must give it the same serial and Kestrel's APK. For Kestrel,
#             both end its process with the device and connect its accessibility service after the start. Start a run
#             with -Reboot on an emulator from a cold boot too: run scripts\cold-boot.ps1 -Serial $serial first. When
#             the device does not come back ('adb reboot' or 'adb emu kill' has not returned within its limit, or the
#             device does not answer within 5 minutes), the script puts nothing back on it: it lists what is left with
#             the commands that put it back by hand, and ends with exit code 1.
# Kestrel is in the background for each check, and it listens with its own microphone. Every check except the settings
# check also checks in 'dumpsys audio' that Android did not silence Kestrel's recording. The script reads Kestrel's state
# with 'scripts\hook.ps1 voice-state', which never contains what Kestrel heard, and prints one line for each check that
# ran: an error of a check becomes that check's line, 'failed: <message>', and the later checks still run.
# While it runs, it grants Kestrel the microphone and notification permissions, replaces the list of enabled
# accessibility services, sets the target of the accessibility shortcut, opens the notification shade for the
# notification check, takes Kestrel off the power-save allowlist during the notification check, puts Kestrel's tile first
# in Quick Settings and opens the panel for the tile check, gives Kestrel the silent clip microphone for the start and
# memory checks, turns Kestrel's purge after Off off for the memory check, and makes Kestrel the assistant for the role
# check. On an emulator, it also grants Kestrel the permission to read the phone state, takes away its permission to
# answer calls until the call check needs it, turns on "Commands during a call" during the call, and turns the swipe lock
# screen on during the call check.
# Afterwards, also when it fails or is interrupted, it turns Kestrel off, gives Kestrel its own microphone back, turns its
# purge after Off on again, closes the panel and puts back the tiles, the assistant role, "Commands during a call", the
# accessibility settings, the power-save allowlist, the lock screen and the permissions, deletes the calls that it made
# from the call log, and deletes the dump of the screen. The clip microphone and the purge switch hold only for Kestrel's
# process, so after a reboot, which ended that process, nothing of them is left to put back. When Kestrel's
# accessibility service was off before the run, Kestrel's notification that the service is off stays afterwards, because
# the shell cannot remove
# another app's notification; swipe it away. If it cannot put something back, also because Ctrl+C interrupted it while
# it put things back, it says at the end what is left and how to put it back by hand. Then, after Ctrl+C, and when a
# check failed, it ends with exit code 1. With -Verbose, it names each thing that it puts back. With
# -Reboot it reboots a phone, or closes an emulator and starts it from a cold boot; on a phone it unlocks it after the
# restart with the owner's test PIN, which he allows the A71 sessions to use (plan 4D), and it wakes the screen and
# unlocks it again if needed before it checks the recording, because Kestrel records only while the screen is on and the
# phone unlocked. It reads the PIN from the key "pin" of corpus\owner\a71-config.json, which git ignores, only for a
# phone's reboot, stops before any check with a clear message when the file or the key is missing, types it only when
# Android says clearly that the PIN pad shows, never again after a typing that did not unlock the phone, and never
# prints it. A phone that starts again but stays locked fails the reboot check with the reason, skips the role check, which
# needs Kestrel running, and still gets its settings back through adb. It never waits for an Enter.
# It runs on every test AVD, kestrel-api37 or a clean one such as kestrel-api37b, which it first checks to hold no Google
# account and no Copilot profile (Assert-CleanAvd). On a test AVD it first checks the emulator's setup and health
# (Assert-EmulatorHealthy in
# scripts\lib\DeviceGuard.ps1), and stops before any check, with the advice to set it up when it does not run with its 6
# CPUs and -gpu swiftshader, to cold-boot it when it has degraded, or to wait for the job that runs there when it stays
# busy.
# -Only runs only the checks that it names, such as -Only start,memory, in the script's order; -Reboot adds the reboot
# check. Each check that needs Kestrel's accessibility service on or off sets it itself.
# It needs PowerShell 7.3 or newer, as scripts\hook.ps1 does.
# Example: scripts\listen-check.ps1 -Serial emulator-5554 -Reboot
#Requires -Version 7.3
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Serial,
    [switch]$Reboot,
    [Parameter(Position = 1)][ValidateSet('notification', 'tile', 'shortcut', 'settings', 'call', 'restart', 'start', 'memory', 'role')][string[]]$Only,
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Oracle.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
# The watchdog of long device runs (scripts\lib\Watchdog.ps1) runs this script's work in a child process and watches it.
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial $Serial -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
Use-KestrelToolchain
# No command reaches the device before this check. The checks need none of the owner's data, so they run on every test
# AVD; a clean AVD must be clean.
Assert-TestDevice -Serial $Serial -Needs clean
# The test device that the script accepted: every later check of the serial asks for the same one (Assert-ListenDevice).
$acceptedAvd = Get-AcceptedTestAvd -Serial $Serial
Assert-CleanAvd -Serial $Serial
# A degraded test AVD would fail the checks for reasons that are not Kestrel's, so none starts on it.
Assert-EmulatorHealthy -Serial $Serial
$adb = Get-Adb
$service = $KestrelAccessibilityService
$tile = 'dev.kestrel/dev.kestrel.app.listen.KestrelTileService'
# How sysui_qs_tiles names Kestrel's tile, as add-tile writes it.
$tileSpec = 'custom(dev.kestrel/.app.listen.KestrelTileService)'
$isEmulator = $Serial -like 'emulator-*'
# The owner's configuration with the test PIN, which unlocks a phone after the reboot check's restart (plan 4D): only a
# phone's reboot needs it, and a missing file or key stops the script here, before any check. Only Unlock-TestPhone and
# Send-TestPin read the PIN, when they type it, and only on the lock screen.
$pinConfig = if ($Reboot -and -not $isEmulator) { Join-Path $PSScriptRoot '..\corpus\owner\a71-config.json' } else { $null }
if ($pinConfig) { Send-TestPin -ConfigPath $pinConfig -CheckOnly }
# Set after an unlock whose typing did not work: the PIN is then never typed again in this run.
$unlockStopped = $false
# Kestrel turns itself off when a speech model is missing, so a start that never comes may have this cause.
$modelsHint = '; are the speech models on the device? Run scripts\push-models.ps1'
$microphonePermission = 'android.permission.RECORD_AUDIO'
$notificationPermission = 'android.permission.POST_NOTIFICATIONS'
# Where 'uiautomator dump' writes the screen's tree on the device; Get-UiDump deletes it after each read.
$uiDumpFile = '/data/local/tmp/kestrel-ui.xml'
# The call check's permissions, and the number from which the emulator's console calls. The script deletes these calls
# from the call log afterwards, and it never prints the call log.
$phoneStatePermission = 'android.permission.READ_PHONE_STATE'
$answerCallsPermission = 'android.permission.ANSWER_PHONE_CALLS'
$testNumber = '5550175'
# The labels of the in-call screen's speaker and mute controls (Step 1 of plan 2D's Task 3 looked at them), and Google's
# in-call screen in front (prototype P3).
$speakerLabel = 'Speaker'
$muteLabel = 'Mute'
$inCallScreenPattern = 'topResumedActivity=ActivityRecord\{[^}]* com\.google\.android\.dialer/\S*InCallActivity'
# The debug build's screen with a "Mute" switch, which stands for another app's control with an in-call control's label.
$fixture = 'dev.kestrel/dev.kestrel.app.debug.CallFixtureActivity'
$fixturePattern = 'topResumedActivity=ActivityRecord\{[^}]* dev\.kestrel/\.app\.debug\.CallFixtureActivity'
$assistantRole = 'android.app.role.ASSISTANT'

# Runs a command on the device and fails when it fails. A busy device sometimes fails a command, so it is repeated.
function Invoke-Checked([string]$Command) { Invoke-SettingsCommand -Serial $Serial -Command $Command }

# Runs a command on the device once, for the commands that toggle something, which a repeat would toggle back. Fails when
# adb or the command fails, and runs nothing when the serial no longer names the device that Assert-TestDevice accepted.
function Invoke-Once([string]$Command) {
    # adb's error lines become part of the error message. 'Continue' keeps them from stopping the script also where
    # PowerShell applies the preference to a native command's error output (PSNativeCommandUseErrorActionPreference).
    $ErrorActionPreference = 'Continue'
    # The first echo gives the marker a line of its own, also after output without a final line break (Invoke-SettingsCommand).
    $output = @(& $adb -s $Serial shell (Format-TestDeviceCommand -Serial $Serial -Command "$Command && echo && echo kestrel-end") 2>&1)
    $last = "$($output | Select-Object -Last 1)".Trim()
    if ($last -eq 'kestrel-refused') {
        throw "Refusing to run '$Command' on ${Serial}: it is no longer the test device that Assert-TestDevice accepted."
    }
    if ($LASTEXITCODE -ne 0 -or $last -ne 'kestrel-end') { throw "Could not run '$Command' on ${Serial}: $($output -join ' ')" }
}

function Invoke-Hook { (& "$PSScriptRoot\hook.ps1" -Serial $Serial @args) -join "`n" }

# Runs one check and returns its line. An error of the check becomes its line, 'failed: <message>', so that one failure
# does not hide the checks after it (A71 session of sub-project 2, item 3); the messages name only commands, files and
# serials. A stop such as Ctrl+C still ends the run.
function Invoke-Check([scriptblock]$Check) {
    try {
        & $Check
    } catch {
        "failed: $($_.Exception.Message)"
    }
}

# Checks that the serial still names the test device that the script accepted at its start, after a step in which the
# device can end and another one can take its serial, such as a reboot (Assert-SameTestDevice in scripts\lib\Kestrel.ps1).
function Assert-ListenDevice { Assert-SameTestDevice -Serial $Serial -Avd $acceptedAvd -Needs clean }

# Sends a command to the emulator's console, such as 'gsm call', after checking that the serial still names the test AVD
# that Assert-TestDevice accepted: only an emulator has a console. The console answers 'OK'.
function Invoke-Emulator([string]$Command) {
    # adb's error lines become part of the error message, as in Invoke-Once.
    $ErrorActionPreference = 'Continue'
    # Read before the if, because PSScriptAnalyzer takes a 2> in an if's condition for a comparison.
    $answer = @(& $adb -s $Serial emu avd name 2>$null)
    $avd = Get-AcceptedTestAvd -Serial $Serial
    if (-not $avd -or -not (Test-AvdNameAnswer $answer $avd.Name)) {
        throw "Refusing to send '$Command' to ${Serial}: it is no longer the test AVD that Assert-TestDevice accepted."
    }
    $output = @(& $adb -s $Serial emu @($Command -split ' ') 2>&1)
    if ($LASTEXITCODE -ne 0 -or -not ($output -match '^OK')) { throw "The emulator did not take '$Command': $($output -join ' ')" }
}

# Whether Google's in-call screen is in front. Only the answer leaves this function, because the dump names other apps.
function Test-InCallScreen {
    ((Invoke-Checked 'dumpsys activity activities') -join "`n") -match $inCallScreenPattern
}

# Whether the call is muted: Telecom mutes the microphone through Android's audio service, whose dump then shows
# 'mic mute ... FromApi=true'. Unlike 'uiautomator dump', it leaves Kestrel's accessibility service undisturbed while it
# clicks: on kestrel-api37, a dump during Kestrel's search for the control made the search fail.
function Test-CallMuted {
    [bool](@(Invoke-Checked 'dumpsys audio') -match '^\s*mic mute .*\bFromApi=true\b')
}

# Whether the fixture with the "Mute" switch is in front.
function Test-FixtureInFront {
    ((Invoke-Checked 'dumpsys activity activities') -join "`n") -match $fixturePattern
}

# The state of the control on the screen with the label, such as the in-call screen's speaker control: 'on' when the
# element labelled $Label, or a parent of it, is checked, 'off' when such an element is on the screen and is not, and
# 'missing' when uiautomator could not read the screen or found no such element. Only the answer leaves this function,
# because the dump names the call.
function Get-ControlState([string]$Label) {
    $xml = New-Object System.Xml.XmlDocument
    try { $xml.LoadXml((Get-UiDump)) } catch { return 'missing' }
    $state = 'missing'
    foreach ($node in @($xml.SelectNodes('//node'))) {
        if ($node.GetAttribute('content-desc').Trim() -ne $Label -and $node.GetAttribute('text').Trim() -ne $Label) {
            continue
        }
        $state = 'off'
        for ($at = $node; $at -and $at.LocalName -eq 'node'; $at = $at.ParentNode) {
            if ($at.GetAttribute('checked') -eq 'true') { return 'on' }
        }
    }
    $state
}

# Whether the control on the screen with the label is on (see Get-ControlState).
function Test-ControlOn([string]$Label) { (Get-ControlState $Label) -eq 'on' }

# Quotes a text for the device's shell, in which a single quote becomes '\''.
function Format-ShellText([string]$Text) { "'" + ($Text -replace "'", "'\''") + "'" }

# Waits until the condition is true, checking it every half second, and returns whether it became true in time.
function Wait-Condition([scriptblock]$Condition, [int]$TimeoutSeconds = 5) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    do {
        if (& $Condition) { return $true }
        Start-Sleep -Milliseconds 500
    } while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds)
    [bool](& $Condition)
}

function Get-Tiles { Get-SecureSetting -Serial $Serial -Name sysui_qs_tiles }

# Writes the list of Quick Settings tiles to the setting, or deletes it for 'null'. A SystemUI that does not keep the list
# itself follows it.
function Set-Tiles([string]$Value) {
    $command = if ($Value -eq 'null') { 'settings delete secure sysui_qs_tiles' } else { "settings put secure sysui_qs_tiles $(Format-ShellText $Value)" }
    Invoke-Checked $command | Out-Null
}

# Kestrel's state from the voice-state hook, or $null while Kestrel does not answer, such as while its process starts.
function Get-VoiceState {
    try { ConvertFrom-VoiceState (Invoke-Hook voice-state) } catch { $null }
}

# Waits until Kestrel is in the mode, with its voice session ready, every engine loaded, or closed for 'off'
# (Test-VoiceStateSettled). Returns the seconds that it waited, or -1 after the timeout.
function Wait-Mode([string]$Mode, [int]$TimeoutSeconds) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    do {
        if (Test-VoiceStateSettled (Get-VoiceState) $Mode) { return [math]::Round($watch.Elapsed.TotalSeconds, 1) }
        Start-Sleep -Seconds 1
    } while ($watch.Elapsed.TotalSeconds -lt $TimeoutSeconds)
    -1
}

# What Wait-Mode's seconds for a mode other than Off measure, for a check's line: the time until every engine had loaded
# (session=ready). Kestrel listens earlier, once its speech detector and its keyword spotter have loaded, which the start
# check times (design spec, section 8.5), so no line calls this time the time to listening.
function Format-EnginesLoaded([double]$Seconds, [string]$After) {
    "every engine loaded $Seconds s after $After"
}

# Turns Kestrel off, and waits until its voice session has closed. A change to Off is also what Kestrel stores.
function Stop-Kestrel {
    Invoke-Hook voice -Send off | Out-Null
    if ((Wait-Mode off 30) -lt 0) { throw 'Kestrel did not turn off within 30 s.' }
}

# Turns Kestrel's accessibility service on, as the only enabled service, or off, and waits until Kestrel sees it. The off
# takes only Kestrel's service out of the list, so other services stay, and waits until Android's accessibility manager
# has applied it (Disconnect-AccessibilityService).
function Set-KestrelService([bool]$On) {
    if ($On) {
        # Waits until Android has bound the service, also after a stop or a crash of Kestrel, which leave it crashed.
        if (-not (Connect-AccessibilityService -Serial $Serial -Services $service)) { throw "Android did not bind Kestrel's accessibility service (see the warning above)." }
        Invoke-Checked 'settings put secure accessibility_enabled 1' | Out-Null
    } elseif (-not (Disconnect-AccessibilityService -Serial $Serial)) {
        throw "Android did not turn Kestrel's accessibility service off (see the warning above)."
    }
    $expected = if ($On) { 'screen=on*' } else { 'screen=off*' }
    for ($i = 0; $i -lt 30; $i++) {
        if ((Invoke-Hook state) -like $expected) { return }
        Start-Sleep -Seconds 1
    }
    throw "Kestrel's accessibility service did not turn $(if ($On) { 'on' } else { 'off' }) within 30 s."
}

# The ID of Kestrel's process, or an empty string when it does not run.
function Get-KestrelProcess { ((Invoke-Checked 'pidof dev.kestrel || true') -join '').Trim() }

# Android does not restart an app that crashed twice within 2 minutes, and a reboot makes it forget the crash. So this
# waits until 2 minutes, and 5 s more, have passed since the last crash of the run ($lastCrash, which
# Restart-KestrelProcess records), unless a reboot came after it, and says which check's crash it waits for.
function Wait-CrashAllowed {
    if (-not $lastCrash -or $rebooted) { return }
    $left = [int][math]::Ceiling(125 - $lastCrash.Watch.Elapsed.TotalSeconds)
    if ($left -gt 0) {
        Write-Host "Waiting $left s, so that 2 minutes have passed since the $($lastCrash.Check) check's crash."
        Start-Sleep -Seconds $left
    }
}

# Ends Kestrel's process with 'am crash' for the check that it names, once Android allows the restart
# (Wait-CrashAllowed), and waits up to 60 s for Android to start a new process. Returns the time since the crash, or
# $null when no new process came.
function Restart-KestrelProcess([string]$Check) {
    Wait-CrashAllowed
    $before = Get-KestrelProcess
    Invoke-Once 'am crash dev.kestrel'
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $script:lastCrash = [pscustomobject]@{ Check = $Check; Watch = $watch }
    if (-not (Wait-Condition { $next = Get-KestrelProcess; $next -and $next -ne $before } 60)) { return $null }
    $watch
}

# Whether Kestrel holds a runtime permission, such as android.permission.RECORD_AUDIO.
function Test-KestrelPermission([string]$Permission) {
    ((Invoke-Checked 'dumpsys package dev.kestrel') -join "`n") -match "$([regex]::Escape($Permission)): granted=true"
}

# Runs a command in the device's shell with a limit of 10 s, because a frozen device can keep adb waiting without one,
# and returns its output, or an empty text when it failed or did not end in time.
function Get-ShellAnswer([string]$Command) {
    $answer = Invoke-TimedProcess -FilePath $adb -ArgumentList (@('-s', $Serial, 'shell') + @($Command -split ' ')) -TimeoutSeconds 10
    if ($answer.Completed -and $answer.ExitCode -eq 0) { $answer.Output.Trim() } else { '' }
}

# Waits until the phone has started again after a reboot, which a new boot ID shows, and until Android has unlocked the
# user's storage, without which Kestrel cannot run. On a phone with a PIN, the owner has to unlock it first; the script
# does not wait for an Enter, but checks every second. At the first check that sees the storage unlocked, it keeps the
# phone's uptime in milliseconds in $script:unlockedAt, or $null when the phone gives none, so that the reboot check can
# time Kestrel's restore on the phone's clock (A71 session of sub-project 2: no time counts from the owner's Enter). It
# waits for at most 5 minutes, and returns 'unlocked' when the phone came back unlocked, 'locked' when it started again
# and answers adb but stayed locked (the unlock's error, if any, is then in $script:unlockFailure), and 'lost' when it
# gave no answer from a new boot.
function Wait-Reboot([string]$BootId) {
    $deadline = (Get-Date).AddMinutes(5)
    $lockedChecks = 0
    $script:unlockedAt = $null
    $script:unlockFailure = $null
    do {
        Start-Sleep -Seconds 1
        $id = Get-ShellAnswer 'cat /proc/sys/kernel/random/boot_id'
        $booted = $id -and $id -ne $BootId -and (Get-ShellAnswer 'getprop sys.boot_completed') -eq '1'
        $unlocked = $booted -and (Get-ShellAnswer 'am get-started-user-state 0') -match 'RUNNING_UNLOCKED'
        if ($unlocked) {
            # Such as '123.45 678.90': the seconds since the boot, on the clock of SystemClock.elapsedRealtime.
            $uptime = "$(Get-ShellAnswer 'cat /proc/uptime')".Trim() -split '\s+' | Select-Object -First 1
            if ($uptime -match '^\d+(\.\d+)?$') {
                $script:unlockedAt = [long]([double]::Parse($uptime, [Globalization.CultureInfo]::InvariantCulture) * 1000)
            }
        } elseif ($booted -and ++$lockedChecks % 15 -eq 5) {
            # Without a PIN, Android unlocks the storage a few seconds after the start, so the script unlocks only later,
            # with the test PIN. Unlock-TestPhone types it only when Android says clearly that the PIN pad shows, so a try
            # that typed nothing comes again 15 checks later; a typing that did not unlock the phone throws, and then the
            # script tries no more unlocks (One UI locks the phone for a while after wrong PINs).
            if ($pinConfig) {
                if (-not $unlockStopped) {
                    try {
                        Unlock-TestPhone -Serial $Serial -ConfigPath $pinConfig | Out-Null
                    } catch {
                        $script:unlockStopped = $true
                        $script:unlockFailure = "$($_.Exception.Message)"
                        Write-Host "$($script:unlockFailure); the script tries no more unlocks."
                    }
                }
            } else {
                Write-Host 'Unlock the phone now. The script goes on by itself; do not press Enter. Kestrel shows only its notification when it listens again.'
            }
        }
    } until ($unlocked -or (Get-Date) -gt $deadline)
    if ($unlocked) { 'unlocked' } elseif ($booted) { 'locked' } else { 'lost' }
}

# The reboot check's time on a phone: from the unlock that Wait-Reboot saw to Kestrel's open voice session, both on the
# phone's clock, as the end of the check's line; without a time when the phone gave none or Kestrel listened before the
# script saw the unlock.
function Get-RestoreTime {
    $opened = [long](ConvertFrom-HookPairs (Invoke-Hook voice-times))['opened']
    if ($null -eq $script:unlockedAt) { return 'after the reboot, without a time, because the phone gave no time of the unlock' }
    if ($opened -le 0) { return 'after the reboot, without a time, because Kestrel gave no time of its open session' }
    if ($opened -lt $script:unlockedAt) { return 'after the reboot, without a time, because Kestrel listened before the script saw the unlock' }
    "$([math]::Round(($opened - $script:unlockedAt) / 1000, 1)) s after the phone was unlocked, timed on the phone"
}

# Closes the emulator kestrel-api37 and starts it again from a cold boot, in place of a reboot inside the emulator,
# which has crashed or frozen this computer's emulator. Kestrel stores each mode when it changes, so its process ends as
# in a reboot; Stop-KestrelEmulator writes Android's disk before it closes the emulator, so the stored mode survives the
# cold boot. It comes back without a window, as scripts\start-emulator.ps1 starts it. Returns nothing when the emulator
# answers again with the same serial, and otherwise why the check fails.
function Restart-Emulator {
    Restart-KestrelEmulator -Serial $Serial -Window $false -ColdBoot
}

# The riids of Kestrel's recordings that 'dumpsys audio' lists now.
function Get-KestrelRecording { Get-RecordingId -Dump (Invoke-Checked 'dumpsys audio') -Package dev.kestrel }

# Waits up to 5 s until Kestrel's newest recording is one whose riid is not in $Before, so one that started after the
# check's action, and that Android lets record: its newest line says 'not silenced' (design spec, B5; spike S1). Returns
# nothing then, and otherwise why the check fails.
function Get-RecordingProblem([string[]]$Before) {
    $state = 'none'
    for ($i = 0; $i -lt 10; $i++) {
        if ($i -gt 0) { Start-Sleep -Milliseconds 500 }
        $state = Get-NewRecordingState -Dump (Invoke-Checked 'dumpsys audio') -Package dev.kestrel -Before $Before
        if ($state -eq 'not silenced') { return }
    }
    if ($state -eq 'silenced') { 'Android silenced the microphone' } else { "no new recording of Kestrel's showed in dumpsys audio within 5 s" }
}

# The screen's accessibility tree, as 'uiautomator dump' writes it, or an empty text when uiautomator could not read the
# screen. On a phone it holds the text of the owner's notifications, so the script only searches it, never prints it,
# and deletes the file on the device.
function Get-UiDump {
    $file = $uiDumpFile
    try {
        Invoke-Checked "uiautomator dump $file" | Out-Null
        # The dump ends without a line break, and the device's marker must start a line of its own.
        (Invoke-Checked "cat $file && echo") -join "`n"
    } catch {
        ''
    } finally {
        try { Invoke-Checked "rm -f $file" | Out-Null } catch { Write-Warning "Could not delete $file on $Serial." }
    }
}

function Invoke-NotificationCheck {
    # Android lets an app on the power-save allowlist start a foreground service from the background, so the start below
    # would not be refused. The owner's "Unrestricted" battery use puts Kestrel on the list as a 'user' entry, which the
    # check takes away until its end; the shell cannot take away the system's own entries.
    $kinds = @(Get-IdleAllowlistKind -Dump (Invoke-Checked 'dumpsys deviceidle whitelist') -Package dev.kestrel)
    $system = @($kinds | Where-Object { $_ -ne 'user' })
    if ($system) {
        return "skipped: Kestrel is on Android's own power-save allowlist ($($system -join ', ')), which lets it start in the background, and the shell cannot take it off"
    }
    $removed = $false
    try {
        if ($kinds -contains 'user') {
            $removed = $true
            Invoke-Checked 'dumpsys deviceidle whitelist -dev.kestrel' | Out-Null
        }
        # SystemUI binds a tile's service with the right to start activities from the background, which lets the app
        # start a foreground service from the background too; One UI binds Kestrel's tile at an unlock and keeps it bound
        # for minutes. Out of Quick Settings, the tile is no longer bound. The tile check sets the tiles itself, and the
        # restore at the end puts the owner's tiles back.
        if (Test-TileBound) {
            Invoke-Checked "cmd statusbar remove-tile $tile" | Out-Null
            if (-not (Wait-Condition -TimeoutSeconds 15 { -not (Test-TileBound) })) {
                return 'failed: SystemUI kept Kestrel''s tile service bound, which lets Kestrel start in the background, for 15 s after the tile left Quick Settings'
            }
        }
        Invoke-RefusedStartCheck
    } finally {
        # The later checks run with Kestrel on the list as before; the restore at the end also covers a Ctrl+C here.
        if ($removed) { Invoke-Checked 'dumpsys deviceidle whitelist +dev.kestrel' | Out-Null }
    }
}

# Whether Kestrel's tile service runs, which on a phone means that SystemUI binds it.
function Test-TileBound { ((Invoke-Checked "dumpsys activity services $tile") -join "`n") -match 'ServiceRecord\{[^}]*KestrelTileService' }

function Invoke-RefusedStartCheck {
    Stop-Kestrel
    # Without the accessibility service, and with Kestrel in the background, Android refuses a start through the hook.
    Set-KestrelService $false
    # The shade and the tap need the screen on, and Kestrel records only while it is on.
    Invoke-Checked 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    # Android lets an app start a foreground service for a few seconds after it was in front; prototype P2 waited 10 s.
    Start-Sleep -Seconds 10
    Invoke-Hook voice -Send toggle | Out-Null
    # Android refuses the start at once, and Kestrel turns off again. This is checked before the shade opens, so that a
    # "Start listening" that an earlier failure left cannot stand in for this one.
    Start-Sleep -Seconds 2
    $state = Get-VoiceState
    if ($state -and $state.mode -ne 'off') {
        # Android's reason for the start, such as SYSTEM_ALLOW_LISTED or ACTIVITY_STARTER.
        $reason = if (((Invoke-Checked 'dumpsys activity services dev.kestrel/.app.listen.ListeningService') -join "`n") -match 'allowStartForeground=(\S+)') { $Matches[1] } else { 'not printed' }
        return ('failed: Android let the hook start listening in the background without the accessibility service, ' +
            "so the check could not reach the notification (Android's reason: $reason)")
    }
    $tapped = $null
    try {
        Invoke-Checked 'cmd statusbar expand-notifications' | Out-Null
        # The problems notification's title after a refused start (problem_title_not_started in strings.xml).
        $title = 'Kestrel could not start listening'
        $button = $null
        $notice = $null
        $read = $false
        # A dump takes a second or more, so the wait counts seconds, not dumps.
        $watch = [Diagnostics.Stopwatch]::StartNew()
        while (-not ($button -or $notice) -and $watch.Elapsed.TotalSeconds -lt 15) {
            Start-Sleep -Milliseconds 500
            $dump = Get-UiDump
            $read = $read -or [bool]$dump
            $button = Get-UiNodeCentre -Dump $dump -Text 'Start listening'
            $notice = Get-UiNodeCentre -Dump $dump -Text $title
        }
        if (-not $read) { return 'failed: uiautomator could not read the notification shade within 15 s' }
        if (-not ($button -or $notice)) {
            return 'failed: the notification shade did not show Kestrel''s problems notification within 15 s of a start that Android refused'
        }
        if (-not $button) {
            # The shade shows a notification collapsed, without its buttons, for example below other notifications. A
            # swipe down on a collapsed notification expands it; a second swipe would collapse it again.
            Invoke-Once "input swipe $($notice.X) $($notice.Y) $($notice.X) $($notice.Y + 300) 500"
            $watch.Restart()
            while (-not $button -and $watch.Elapsed.TotalSeconds -lt 5) {
                Start-Sleep -Milliseconds 500
                $button = Get-UiNodeCentre -Dump (Get-UiDump) -Text 'Start listening'
            }
            if (-not $button) {
                return 'failed: Kestrel''s problems notification showed no "Start listening", also after a swipe down on it to expand it'
            }
        }
        $before = Get-KestrelRecording
        Invoke-Once "input tap $($button.X) $($button.Y)"
        $tapped = [Diagnostics.Stopwatch]::StartNew()
        $on = Wait-Mode listening 60
        if ($on -lt 0) { return "failed: no listening within 60 s of a tap on ""Start listening""$modelsHint" }
        $problem = Get-RecordingProblem $before
        if ($problem) { return "failed: a tap on ""Start listening"" started listening ($(Format-EnginesLoaded $on 'the tap')), but $problem" }
        "ok: Android refused a start in the background, and ""Start listening"" in the notification started listening ($(Format-EnginesLoaded $on 'the tap'))"
    } finally {
        # The later checks run with the shade closed.
        Invoke-Checked 'cmd statusbar collapse' | Out-Null
        # The tap lets Kestrel start a foreground service from the background for a while (prototype P2, Q2). The tile
        # check after this one must not use that exemption, so the check waits until 30 s have passed since the tap.
        if ($tapped) {
            $left = 30000 - $tapped.Elapsed.TotalMilliseconds
            if ($left -gt 0) { Start-Sleep -Milliseconds ([int][math]::Ceiling($left)) }
        }
    }
}

function Invoke-TileCheck {
    Stop-Kestrel
    # Without the accessibility service, only the tap's own exemption lets Kestrel start its service from the background,
    # for 15 s after the tap.
    Set-KestrelService $false
    Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    try {
        # First in the list, so that the tile is on the first page of Quick Settings, whose tiles SystemUI follows while the
        # panel is open; its dump lists only them. On Android 17 (observed), SystemUI keeps the list itself and overwrites
        # other writes to the setting at once, so the tile goes in through SystemUI. A device without a list of its own
        # gets the tile at the end, after SystemUI's default tiles; if that is past the first page, the check fails.
        $others = if ($tilesBefore -in 'null', '') { @() } else { @($tilesBefore -split ',' | Where-Object { $_ -notmatch 'KestrelTileService' }) }
        $tiles = (@($tileSpec) + $others) -join ','
        if ($others.Count -eq 0) {
            Invoke-Checked "cmd statusbar add-tile $tile" | Out-Null
        } else {
            Invoke-Checked "cmd statusbar set-tiles $(Format-ShellText $tiles)" | Out-Null
        }
        # A SystemUI that does not keep the list itself follows the setting.
        if (-not (Wait-Condition { (Get-Tiles) -match 'KestrelTileService' })) { Set-Tiles $tiles }
        if (-not (Wait-Condition { (Get-Tiles) -match 'KestrelTileService' })) {
            return 'failed: Quick Settings did not list Kestrel''s tile within 5 s'
        }
        Invoke-Checked 'cmd statusbar expand-settings' | Out-Null
        # SystemUI makes and binds the tile a moment after it lists it, and a tap before that is lost. It shows the tile
        # as a switch that is off (state 1, inactive) once Kestrel's tile service has told it so.
        $off = 'BooleanState\[spec=custom\([^)]*KestrelTileService\).*,secondaryLabel=Off,.*,state=1,'
        $shown = Wait-Condition -TimeoutSeconds 15 {
            ((Invoke-Checked 'dumpsys activity service com.android.systemui/.SystemUIService QSTileHost') -join "`n") -match $off
        }
        if (-not $shown) { return 'failed: SystemUI did not show Kestrel''s tile as Off within 15 s of opening Quick Settings' }
        $before = Get-KestrelRecording
        Invoke-Once "cmd statusbar click-tile $tile"
        $on = Wait-Mode listening 60
        if ($on -lt 0) { return "failed: no listening within 60 s of a tap$modelsHint" }
        $problem = Get-RecordingProblem $before
        if ($problem) { return "failed: a tap started listening ($(Format-EnginesLoaded $on 'the tap')), but $problem" }
        Invoke-Once "cmd statusbar click-tile $tile"
        if ((Wait-Mode paused 10) -lt 0) { return "failed: a tap started listening ($(Format-EnginesLoaded $on 'the tap')), but a second tap did not pause it" }
        "ok: a tap started listening ($(Format-EnginesLoaded $on 'the tap')), and a second tap paused it"
    } finally {
        # The later checks run with the panel closed; the settings check looks for Kestrel's activity in front.
        Invoke-Checked 'cmd statusbar collapse' | Out-Null
    }
}

function Invoke-ShortcutCheck {
    Stop-Kestrel
    Set-KestrelService $true
    Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    Invoke-Checked "settings put secure accessibility_shortcut_target_service $service" | Out-Null
    # Android reads the setting a moment after it changes.
    $named = $false
    for ($i = 0; $i -lt 10 -and -not $named; $i++) {
        if ($i -gt 0) { Start-Sleep -Milliseconds 500 }
        $named = Test-ShortcutTarget -Dump (Invoke-Checked 'dumpsys accessibility') -Package dev.kestrel
    }
    if (-not $named) { return 'failed: Android did not take Kestrel as the target of the accessibility shortcut' }
    # The command's exit code is 0 even when the action did nothing, so only Kestrel's state tells.
    $before = Get-KestrelRecording
    Invoke-Once 'cmd accessibility call-system-action 13'
    $on = Wait-Mode listening 60
    if ($on -lt 0) { return "failed: no listening within 60 s of the shortcut$modelsHint" }
    $problem = Get-RecordingProblem $before
    if ($problem) { return "failed: the shortcut started listening ($(Format-EnginesLoaded $on 'the shortcut')), but $problem" }
    Invoke-Once 'cmd accessibility call-system-action 13'
    if ((Wait-Mode paused 10) -lt 0) { return "failed: the shortcut started listening ($(Format-EnginesLoaded $on 'the shortcut')), but a second press did not pause it" }
    "ok: the shortcut started listening ($(Format-EnginesLoaded $on 'the shortcut')), and a second press paused it"
}

function Invoke-SettingsCheck {
    Stop-Kestrel
    # Without the accessibility service, Android does not let Kestrel open an activity from the background, and Kestrel
    # says why instead. It is on since the shortcut check; with -Only, the check turns it on itself.
    Set-KestrelService $true
    Invoke-Hook voice -Send toggle | Out-Null
    if ((Wait-Mode listening 60) -lt 0) { return "failed: Kestrel did not start listening before the request$modelsHint" }
    # Kestrel acts on a request only while the screen is on.
    Invoke-Checked 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    $before = [long](ConvertFrom-HookPairs (Invoke-Hook voice-times))['settingsAsked']
    Invoke-Hook voice -Send heard -Text 'Kestrel, open settings.' -Named | Out-Null
    # Kestrel's own times on the device: when it asked Android for its settings, and when MainActivity resumed.
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalSeconds -lt 10) {
        $times = ConvertFrom-HookPairs (Invoke-Hook voice-times)
        $asked = [long]$times['settingsAsked']
        $resumed = [long]$times['settingsResumed']
        # Kestrel gives up after 5 s, says that Android blocked its settings, and records that as its reaction; settings
        # that came later must not count as a pass (plan 2E, Task 4).
        $reaction = ConvertFrom-TimeMark -Text $times['reacted']
        $blocked = $asked -gt $before -and $reaction -and $reaction.Kind -eq 'settings-blocked' -and $reaction.At -ge $asked
        if ($asked -gt $before -and $resumed -ge $asked) {
            Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
            if ($blocked) { return "failed: Kestrel's settings came to the front $($resumed - $asked) ms after Kestrel asked for them, although Kestrel said that Android blocked them" }
            # Kestrel waits 5 s for its settings, as AssistTest checks; a later reaction may have replaced settings-blocked.
            if ($resumed - $asked -ge 5000) { return "failed: Kestrel's settings came to the front $($resumed - $asked) ms after Kestrel asked for them, after its 5 s wait, timed on the device" }
            return "ok: Kestrel's settings came to the front $($resumed - $asked) ms after Kestrel asked for them, timed on the device"
        }
        Start-Sleep -Milliseconds 500
    }
    if ($blocked) { return "failed: Kestrel's settings did not come to the front within 10 s of 'Kestrel, open settings', and Kestrel said that Android blocked them" }
    "failed: Kestrel's settings did not come to the front within 10 s of 'Kestrel, open settings'"
}

# During the answered call, with "Commands during a call" on: "Kestrel, mute" with another app's "Mute" in front, here
# the debug build's fixture, must mute the call with the in-call screen's control and leave the other app's control
# alone, and a second "Kestrel, mute" must leave the call muted (design spec, section 8.7). Returns nothing when it
# worked, and otherwise why not. It puts the setting back itself; the restore at the end also covers a Ctrl+C.
function Invoke-MuteCheck {
    Invoke-Hook voice-call-commands -On true | Out-Null
    try {
        # Kestrel takes the setting a moment after the store has it.
        Start-Sleep -Seconds 2
        Invoke-Checked "am start -n $fixture" | Out-Null
        if (-not (Wait-Condition -TimeoutSeconds 10 { Test-FixtureInFront })) {
            return 'the screen with another app''s "Mute" did not come to the front within 10 s'
        }
        if (Test-CallMuted) { return 'the call was muted before "Kestrel, mute"' }
        Invoke-Hook voice -Send heard -Text 'Kestrel, mute.' -Named | Out-Null
        # Kestrel waits up to 3 s for the in-call screen to come to the front, and then up to 3 s for the control.
        if (-not (Wait-Condition -TimeoutSeconds 15 { (Test-InCallScreen) -and (Test-CallMuted) })) {
            if (-not (Test-InCallScreen)) { return '"Kestrel, mute" during the call did not bring the in-call screen to the front within 15 s' }
            return '"Kestrel, mute" during the call brought the in-call screen to the front, but the call was not muted within 15 s'
        }
        # The in-call screen's control shows the state too, which a second "mute" must leave on. Kestrel is done, so the
        # dump disturbs nothing.
        if (-not (Test-ControlOn $muteLabel)) { return 'the call was muted, but the in-call screen''s mute control was not on' }
        Invoke-Hook voice -Send heard -Text 'Kestrel, mute.' -Named | Out-Null
        Start-Sleep -Seconds 5
        if (-not (Test-CallMuted)) { return 'a second "Kestrel, mute" unmuted the call' }
        Invoke-Checked "am start -n $fixture" | Out-Null
        if (-not (Wait-Condition -TimeoutSeconds 10 { Test-FixtureInFront })) {
            return 'the screen with another app''s "Mute" did not come back to the front'
        }
        $other = Get-ControlState $muteLabel
        if ($other -eq 'missing') { return 'uiautomator could not read the "Mute" of the other app, so the check cannot tell whether Kestrel left it alone' }
        if ($other -eq 'on') { return '"Kestrel, mute" switched on the "Mute" of another app' }
    } finally {
        Invoke-Hook voice-call-commands -On $(if ($callCommandsBefore) { 'true' } else { 'false' }) | Out-Null
        # The fixture closes, so that it is not in front during the next call.
        if (Test-FixtureInFront) { Invoke-Checked 'input keyevent KEYCODE_BACK' | Out-Null }
    }
}

function Invoke-CallCheck {
    if (-not $isEmulator) { return 'skipped: only an emulator can place a call to itself' }
    Stop-Kestrel
    # Kestrel clicks the call's controls through the accessibility service. It is on since the shortcut check; with -Only,
    # the check turns it on itself.
    Set-KestrelService $true
    Invoke-Hook voice -Send toggle | Out-Null
    if ((Wait-Mode listening 60) -lt 0) { return "failed: Kestrel did not start listening before the call$modelsHint" }
    Invoke-Checked 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    try {
        # Without the permission to answer calls, Kestrel clicks the controls of the call's heads-up notification.
        Invoke-Emulator "gsm call $testNumber"
        if ((Wait-Mode ringing 15) -lt 0) { return 'failed: Kestrel did not show Ringing within 15 s of an incoming call' }
        # Kestrel's recording goes on from before the call, so its newest line counts. Android may silence a recording a
        # moment after the call starts to ring, so the check looks again for 3 s.
        foreach ($look in 1..6) {
            $state = Get-NewRecordingState -Dump (Invoke-Checked 'dumpsys audio') -Package dev.kestrel -Before @()
            if ($state -ne 'not silenced') { return "failed: while the call rang, Kestrel's newest recording was '$state'" }
            Start-Sleep -Milliseconds 500
        }
        Invoke-Hook voice -Send heard -Text 'Decline.' | Out-Null
        if ((Wait-Mode listening 15) -lt 0) { return 'failed: "decline" did not end the ringing call within 15 s' }
        Invoke-Emulator "gsm call $testNumber"
        if ((Wait-Mode ringing 15) -lt 0) { return 'failed: Kestrel did not show Ringing for the second call within 15 s' }
        Invoke-Hook voice -Send heard -Text 'Answer.' | Out-Null
        if ((Wait-Mode in_call 15) -lt 0) { return 'failed: "answer" did not answer the call within 15 s' }
        $mute = Invoke-MuteCheck
        if ($mute) { return "failed: $mute" }
        Invoke-Emulator "gsm cancel $testNumber"
        if ((Wait-Mode listening 15) -lt 0) { return 'failed: listening did not come back within 15 s of the end of the call' }
        # With the permission, Kestrel answers through Android's call API, which leaves the in-call screen behind
        # (prototype P3): a plain "answer" must leave it there, and "answer on speaker" must bring it to the front with its
        # speaker control on. The emulator has no earpiece, so its calls are on the speaker from the start, and Kestrel
        # must leave the control as it is.
        Invoke-Checked "pm grant dev.kestrel $answerCallsPermission" | Out-Null
        Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
        Invoke-Emulator "gsm call $testNumber"
        if ((Wait-Mode ringing 15) -lt 0) { return 'failed: Kestrel did not show Ringing for the third call within 15 s' }
        Invoke-Hook voice -Send heard -Text 'Answer.' | Out-Null
        if ((Wait-Mode in_call 15) -lt 0) { return 'failed: "answer" did not answer the third call within 15 s' }
        $plainShown = Wait-Condition -TimeoutSeconds 5 { Test-InCallScreen }
        Invoke-Emulator "gsm cancel $testNumber"
        if ($plainShown) {
            return 'failed: the in-call screen came to the front after a plain "answer", so the check cannot tell whether "answer on speaker" brought it there'
        }
        if ((Wait-Mode listening 15) -lt 0) { return 'failed: listening did not come back within 15 s of the end of the third call' }
        Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
        Invoke-Emulator "gsm call $testNumber"
        if ((Wait-Mode ringing 15) -lt 0) { return 'failed: Kestrel did not show Ringing for the fourth call within 15 s' }
        Invoke-Hook voice -Send heard -Text 'Answer on speaker.' | Out-Null
        if ((Wait-Mode in_call 15) -lt 0) { return 'failed: "answer on speaker" did not answer the call within 15 s' }
        # Kestrel waits up to 5 s for the active call, brings the in-call screen to the front, and then looks for the
        # speaker control for up to 3 s.
        $shown = Wait-Condition -TimeoutSeconds 15 { Test-InCallScreen }
        if ($shown) { Start-Sleep -Seconds 4 }
        $speakerOn = $shown -and (Test-ControlOn $speakerLabel)
        Invoke-Emulator "gsm cancel $testNumber"
        if (-not $shown) { return 'failed: "answer on speaker" answered the call, but the in-call screen did not come to the front within 15 s' }
        if (-not $speakerOn) { return 'failed: "answer on speaker" brought the in-call screen to the front, but its speaker control was not on' }
        if ((Wait-Mode listening 15) -lt 0) { return 'failed: listening did not come back within 15 s of the end of the fourth call' }
        # Also on the lock screen, Kestrel uses Android's call API (spike S1's open scenario).
        Invoke-Checked 'cmd lock_settings set-disabled false' | Out-Null
        Invoke-Checked 'input keyevent KEYCODE_SLEEP' | Out-Null
        if (-not (Wait-Condition -TimeoutSeconds 10 { (Get-VoiceState).screenOn -eq 'false' })) {
            return 'failed: Kestrel did not see the screen turn off within 10 s'
        }
        $before = Get-KestrelRecording
        Invoke-Emulator "gsm call $testNumber"
        if ((Wait-Mode ringing 15) -lt 0) { return 'failed: Kestrel did not show Ringing on the lock screen within 15 s' }
        $problem = Get-RecordingProblem $before
        if ($problem) { return "failed: Ringing on the lock screen, but $problem" }
        Invoke-Hook voice -Send heard -Text 'Decline.' | Out-Null
        if ((Wait-Mode listening 15) -lt 0) { return 'failed: "decline" did not end the call on the lock screen within 15 s' }
        ('ok: "decline" and "answer" worked through the call''s notification, "Kestrel, mute" during the call with another ' +
            'app''s "Mute" in front muted the call with the in-call screen''s control and left the other app''s alone, a ' +
            'second "Kestrel, mute" left the call muted, a plain "answer" through the call API left ' +
            'the in-call screen behind, "answer on speaker" brought it to the front with the speaker on, and "decline" ' +
            'worked with the permission to answer calls on the lock screen, where Kestrel recorded while the call rang')
    } finally {
        # A call that a failed step left goes. The later checks need the screen on and unlocked; the reboot check also
        # needs the lock screen off.
        try { Invoke-Emulator "gsm cancel $testNumber" } catch { Write-Verbose 'No call was left to end.' }
        if ($lockScreenOff) { Invoke-Checked 'cmd lock_settings set-disabled true' | Out-Null }
        Invoke-Checked 'input keyevent KEYCODE_WAKEUP' | Out-Null
        Invoke-Checked 'wm dismiss-keyguard' | Out-Null
        Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    }
}

function Invoke-RestartCheck {
    Stop-Kestrel
    # The accessibility service lets the hook's start run in the background. It is on since the shortcut check; with
    # -Only, the check turns it on itself.
    Set-KestrelService $true
    Invoke-Hook voice -Send toggle | Out-Null
    if ((Wait-Mode listening 60) -lt 0) { return "failed: Kestrel did not start listening before its process ended$modelsHint" }
    # Kestrel stores Listening once its voice session's engines have all loaded (session=ready), from a coroutine a
    # moment later; a crash before that write would leave Off stored.
    Start-Sleep -Seconds 2
    $recording = Get-KestrelRecording
    $watch = Restart-KestrelProcess 'restart'
    if (-not $watch) {
        return ("failed: Kestrel's process did not start again within 60 s of its end; Android does not restart an app that " +
            'crashed twice within 2 minutes, so wait 2 minutes before you run the script again')
    }
    if ((Wait-Mode listening 120) -lt 0) { return 'failed: Kestrel did not listen again within 120 s of its new start' }
    $again = [math]::Round($watch.Elapsed.TotalSeconds, 1)
    $problem = Get-RecordingProblem $recording
    $loaded = Format-EnginesLoaded $again "the end of Kestrel's process"
    if ($problem) { return "failed: Kestrel listened again after Android ended its process ($loaded), but $problem" }
    "ok: Kestrel listened again after Android ended its process ($loaded)"
}

function Get-AssistantHolders {
    @("$((Invoke-Checked "cmd role get-role-holders $assistantRole") -join ' ')" -split '[;\s]+' | Where-Object { $_ })
}

# With only the assistant role, without Kestrel's accessibility service: the role lets Kestrel start listening in the
# background (prototype P3), and after Android ended Kestrel's process, the assistant service's onReady restores
# listening (design spec, section 8.5). A reboot in between, or 2 minutes since the last crash of the run (the restart or
# the memory check's), lets Android restart Kestrel after this crash.
function Invoke-RoleRestartCheck {
    Stop-Kestrel
    Set-KestrelService $false
    Invoke-Checked "cmd role add-role-holder $assistantRole dev.kestrel" | Out-Null
    if (-not (Wait-Condition { (Get-AssistantHolders) -contains 'dev.kestrel' })) { return 'failed: Android did not make Kestrel the assistant' }
    # The wait comes before the screen wakes below, so that the screen stays on until the crash.
    Wait-CrashAllowed
    Invoke-Checked 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    # Not the exemption of an app that was in front a moment ago (prototype P2).
    Start-Sleep -Seconds 10
    $recording = Get-KestrelRecording
    Invoke-Hook voice -Send toggle | Out-Null
    $on = Wait-Mode listening 60
    if ($on -lt 0) { return "failed: with only the assistant role, Kestrel did not start listening in the background within 60 s$modelsHint" }
    $problem = Get-RecordingProblem $recording
    if ($problem) { return "failed: with only the assistant role, Kestrel listened in the background ($(Format-EnginesLoaded $on 'the start')), but $problem" }
    # As in the restart check: Kestrel stores Listening a moment after its engines have all loaded.
    Start-Sleep -Seconds 2
    $recording = Get-KestrelRecording
    $watch = Restart-KestrelProcess 'role'
    if (-not $watch) {
        return 'failed: with only the assistant role, Kestrel''s process did not start again within 60 s of its end'
    }
    if ((Wait-Mode listening 120) -lt 0) { return 'failed: with only the assistant role, Kestrel did not listen again within 120 s of its new start' }
    $again = [math]::Round($watch.Elapsed.TotalSeconds, 1)
    $problem = Get-RecordingProblem $recording
    $loaded = Format-EnginesLoaded $again "the end of Kestrel's process"
    if ($problem) { return "failed: with only the assistant role, Kestrel listened again after Android ended its process ($loaded), but $problem" }
    "ok: with only the assistant role, Kestrel started listening in the background ($(Format-EnginesLoaded $on 'the start')), and listened again after Android ended its process ($loaded)"
}

function Invoke-RebootCheck {
    Stop-Kestrel
    Invoke-Hook voice -Send toggle | Out-Null
    if ((Wait-Mode listening 60) -lt 0) { return "failed: Kestrel did not start listening before the reboot$modelsHint" }
    # As in the restart check: Kestrel stores Listening a moment after its engines have all loaded.
    Start-Sleep -Seconds 2
    $watch = [Diagnostics.Stopwatch]::StartNew()
    if ($isEmulator) {
        $problem = Restart-Emulator
        if ($problem) {
            $script:deviceLost = $true
            return "failed: $problem"
        }
    } else {
        $bootId = ((Invoke-Checked 'cat /proc/sys/kernel/random/boot_id') -join '').Trim()
        # In a watched run, the phone may not answer until it has started again and the device check below passed: 60 s
        # for 'adb reboot', 5 minutes for the start and about 3 for the check.
        $notice = Open-WatchNotice -Reason "the reboot of $Serial" -Minutes 12 -Offline $Serial
        try {
            # A phone that does not come back must not keep the script waiting, so 'adb reboot' gets 60 s.
            $call = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $Serial, 'reboot' -TimeoutSeconds 60
            if (-not $call.Completed) {
                $script:deviceLost = $true
                return "failed: 'adb reboot' did not return within 60 s"
            }
            $started = Wait-Reboot $bootId
            if ($started -eq 'lost') {
                $script:deviceLost = $true
                return "failed: $Serial did not start again within 5 minutes of the reboot"
            }
            try {
                Assert-ListenDevice
            } catch {
                $script:deviceLost = $true
                return "failed: $($_.Exception.Message)"
            }
        } finally {
            Close-WatchNotice $notice
        }
        if ($started -eq 'locked') {
            # The phone answers adb, so the restores still run; only the checks that need Kestrel running are skipped.
            $script:rebooted = $true
            $script:stayedLocked = $true
            $why = if ($script:unlockFailure) { $script:unlockFailure } else { 'the phone did not show its PIN pad clearly, so the script typed nothing' }
            return "failed: $Serial started again but stayed locked; $why"
        }
    }
    # Android forgets the run's crashes with the reboot, and the reboot ended the process whose clip microphone and purge
    # switch the start and memory checks set.
    $script:rebooted = $true
    if ((Wait-Mode listening 240) -lt 0) { return 'failed: Kestrel did not listen again within 240 s of the device''s start' }
    # On an emulator the script's own clock, until every engine had loaded; on a phone the phone's, until Kestrel listened.
    $again = if ($isEmulator) { "($(Format-EnginesLoaded ([math]::Round($watch.Elapsed.TotalSeconds, 1)) 'the reboot'))" } else { Get-RestoreTime }
    # On a phone, the screen is off or locked after the reboot, and Kestrel records only while it is on and unlocked.
    if (-not $isEmulator) {
        Invoke-Checked 'input keyevent KEYCODE_WAKEUP' | Out-Null
        # The test PIN, not an Enter: the screen may have locked again since the unlock that Wait-Reboot saw. The PIN is
        # typed only when the keyguard shows, so that an unlocked phone never fails here. After a typing that did not
        # work, Unlock-TestPhone throws at once and types nothing.
        if ($pinConfig -and (Test-KeyguardShowing @(Invoke-Checked 'dumpsys activity activities')) -ne $false) {
            # $false: Android did not show its PIN pad clearly, so nothing was typed; an error: the PIN did not unlock it.
            $failure = 'the phone did not show its PIN pad clearly after the restart, so the script typed nothing'
            $unlocked = try { Unlock-TestPhone -Serial $Serial -ConfigPath $pinConfig } catch { $failure = "$($_.Exception.Message) after the restart"; $false }
            if (-not $unlocked) { return "failed: $failure" }
        }
    }
    # 'dumpsys audio' starts its history afresh at each boot, so every recording of Kestrel's that it lists is new.
    $problem = Get-RecordingProblem @()
    if ($problem) { return "failed: listening again $again, but $problem" }
    "ok: listening again $again"
}

# The checks of a run in the script's order, without the reboot check, which -Reboot adds: every one without -Only, else
# those that -Only names.
function Get-ListenChecks([string[]]$Only) {
    $all = @('notification', 'tile', 'shortcut', 'settings', 'call', 'restart', 'start', 'memory', 'role')
    if (-not $Only) { return $all }
    @($all | Where-Object { $_ -in $Only })
}

# Whether the run includes the check ($wanted, from Get-ListenChecks).
function Test-Wanted([string]$Name) { $wanted -contains $Name }

# The device's times of the newest start through the hook (voice -Send toggle), from the pairs of voice-times
# (ConvertFrom-HookPairs): how many milliseconds after the start Kestrel listened (opened) and its engines had all loaded
# (ready), or $null when the start had another source, or a time is missing, still 0 or older than the start. It does
# not judge the order of the two, which Format-StartLine does.
function Get-StartTimes([System.Collections.IDictionary]$Times) {
    $started = ConvertFrom-TimeMark "$($Times['started'])"
    if (-not $started -or $started.Kind -ne 'hook') { return $null }
    foreach ($name in 'opened', 'ready') {
        if ("$($Times[$name])" -notmatch '^\d+$' -or [long]$Times[$name] -lt $started.At) { return $null }
    }
    [pscustomobject]@{ Listening = [long]$Times['opened'] - $started.At; Ready = [long]$Times['ready'] - $started.At }
}

# The middle one of a few numbers, or the mean of the two middle ones, rounded.
function Get-Median([long[]]$Values) {
    $sorted = @($Values | Sort-Object)
    $middle = [int][math]::Floor($sorted.Count / 2)
    if ($sorted.Count % 2 -eq 1) { return [long]$sorted[$middle] }
    [long][math]::Round(($sorted[$middle - 1] + $sorted[$middle]) / 2)
}

# Kestrel's memory in MB from an answer of the hook voice-memory: Pss, NativePss (the Native Heap row's PSS in
# 'dumpsys meminfo'), NativeAllocated (that row's Heap Alloc), Auto (whether the process's automatic purge after Off is
# 'on' or 'off', or $null when the answer names neither) and Purged (the purge that the allocator took, 'refused', or
# ''), or $null when a value is missing.
function ConvertFrom-MemoryAnswer([string]$Answer) {
    $pairs = ConvertFrom-HookPairs $Answer
    foreach ($name in 'pss', 'nativePss', 'nativeAllocated') {
        if ("$($pairs[$name])" -notmatch '^\d+$') { return $null }
    }
    $auto = "$($pairs['auto'])"
    [pscustomobject]@{
        Pss = [long]$pairs['pss']; NativePss = [long]$pairs['nativePss']; NativeAllocated = [long]$pairs['nativeAllocated']
        Auto = if ($auto -cin 'on', 'off') { $auto } else { $null }
        Purged = "$($pairs['purged'])"
    }
}

function Get-KestrelMemory {
    $memory = ConvertFrom-MemoryAnswer (Invoke-Hook voice-memory)
    if (-not $memory) { throw "the hook voice-memory gave no memory of Kestrel's process" }
    $memory
}

# The start check's line, from the milliseconds of each start to listening and to the engines' end, and Kestrel's PSS in
# MB after each start; the check's one rule. Kestrel listens once its speech detector and keyword spotter have loaded,
# while its recogniser and its voice go on loading for seconds (design spec, section 8.5; on the A71 about 1 s and 4.3 s
# after the start), and a Kestrel that listened only once every engine had loaded would mark both within milliseconds.
# So each start must listen at least 500 ms before its engines had all loaded; the line names every start that did not.
function Format-StartLine([long[]]$Listening, [long[]]$Ready, [long[]]$Pss) {
    $leadMs = 500
    $most = ($Pss | Measure-Object -Maximum).Maximum
    $line = "listening $(Get-Median $Listening) ms ($($Listening -join ', ')) and the engines loaded $(Get-Median $Ready) ms " +
        "($($Ready -join ', ')) after the hook's start, timed on the phone; PSS $most MB at most once the engines had loaded"
    $late = @(foreach ($index in 0..($Listening.Count - 1)) {
            $lead = $Ready[$index] - $Listening[$index]
            if ($lead -ge $leadMs) { continue }
            $when = if ($lead -ge 0) { "only $lead ms before" } else { "$(-$lead) ms after" }
            "start $($index + 1) listened $when its engines had loaded"
        })
    if ($late) { return "failed: $line; $($late -join ', '), where listening must come at least $leadMs ms before them" }
    "ok: $line; each start listened at least $leadMs ms before its engines had all loaded"
}

# The start check (design spec, section 8.5): three starts through the hook, with Kestrel in the background and its
# accessibility service on, each timed on the device's clock from the hook's start to listening and to the end of the
# engines' loads, with Kestrel's PSS once they have loaded. Kestrel hears only the silent clip microphone meanwhile.
function Invoke-StartCheck {
    Stop-Kestrel
    Set-KestrelService $true
    Invoke-Checked 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    Invoke-Hook voice-clip -Quiet | Out-Null
    $listening = @()
    $ready = @()
    $pss = @()
    try {
        foreach ($round in 1..3) {
            # Kestrel's process settles after the close before the next start.
            Start-Sleep -Seconds 5
            Invoke-Hook voice -Send toggle | Out-Null
            if ((Wait-Mode listening 60) -lt 0) { return "failed: start $round did not reach listening with every engine loaded within 60 s$modelsHint" }
            $times = Get-StartTimes (ConvertFrom-HookPairs (Invoke-Hook voice-times))
            if (-not $times) { return "failed: start $round gave no times of the hook's start, of listening and of the engines' end on the device" }
            $listening += $times.Listening
            $ready += $times.Ready
            $pss += (Get-KestrelMemory).Pss
            Stop-Kestrel
        }
    } finally {
        Invoke-Hook voice-clip -Clear | Out-Null
    }
    Format-StartLine $listening $ready $pss
}

# The memory check's line, from Kestrel's PSS in MB in a new process ($Fresh) and while it listened, and its memory
# (ConvertFrom-MemoryAnswer) 5 s after each Off with the automatic purge off and after one purge then. It fails when the
# allocator did not take the purge, because then nothing measured what the purge returns. With 150 MB above the new
# process as the threshold ("Left open" in the plan of 2026-11-28 for release 1.1): it fails when the last Off kept more
# and the purge left more too; it passes when the purge took the memory back, and also when the last Off kept no more,
# which it then says, because the purge's own effect did not show (design spec, sections 5.3 and 8.5).
function Format-MemoryLine([long]$Fresh, [long[]]$Listening, [object[]]$Off, [object]$Purged) {
    $last = $Off[-1]
    $most = ($Listening | Measure-Object -Maximum).Maximum
    $offPss = ($Off | ForEach-Object { $_.Pss }) -join ', '
    $offNative = ($Off | ForEach-Object { '{0}/{1}' -f $_.NativePss, $_.NativeAllocated }) -join ', '
    $line = "PSS $Fresh MB in a new process; with the automatic purge off, at most $most MB while listening, and $offPss MB " +
        "5 s after each Off (native heap $offNative MB PSS/allocated); one purge ($($Purged.Purged)) then gave " +
        "$($Purged.Pss) MB (native heap $($Purged.NativePss)/$($Purged.NativeAllocated) MB), " +
        "$($last.Pss - $Purged.Pss) MB less than the last Off"
    if ($Purged.Purged -ceq 'refused') { return "failed: $line; the allocator refused the purge, so the check measured no purge" }
    if ($Purged.Purged -cnotin 'all', 'purge') {
        return "failed: $line; voice-memory -Purge named no purge that the allocator took, so the check measured no purge"
    }
    if ($last.Pss -le $Fresh + 150) {
        return "ok: $line; the last Off kept at most 150 MB above the new process without the purge, so the purge's own effect did not show"
    }
    if ($Purged.Pss -gt $Fresh + 150) { return "failed: $line; the purge left more than 150 MB above the new process" }
    "ok: $line; the purge returned what the Offs kept"
}

# Why the memory check cannot count an answer of voice-memory ($Memory, from ConvertFrom-MemoryAnswer) as one of the
# process that it measures, with that process's automatic purge off: Kestrel's process ID, read after the answer
# ($Process), is not the one of the measured process ($Measured), or the answer does not say auto=off. $When says where
# in the check the answer came, such as 'after the Off of start 3'. Returns $null when the answer counts.
function Get-MeasuredProcessProblem([string]$Measured, [string]$Process, [object]$Memory, [string]$When) {
    $why = 'so the Offs were not measured in one process with the automatic purge off'
    if ($Process -ne $Measured) {
        $now = if ($Process) { "process $Process" } else { 'no process' }
        return "Kestrel's process changed during the memory check ($When`: $now instead of process $Measured), $why"
    }
    if ($Memory.Auto -cne 'off') {
        $auto = if ($Memory.Auto) { "auto=$($Memory.Auto)" } else { 'no auto=' }
        return "Kestrel's automatic purge was not off $When ($auto), $why"
    }
    $null
}

# The memory check (design spec, sections 5.3 and 8.5): Kestrel's process ends with 'am crash' while Kestrel is off and
# starts again for the accessibility service, which gives the memory of a new process. In that one process, with
# Kestrel's automatic purge turned off through the hook, five starts through the hook, each turned off again, and the
# memory 5 s after each Off; then one purge through the hook, and the memory after it. Each of these answers must come
# from the process that turned the purge off, with the purge still off (Get-MeasuredProcessProblem): a new process, such
# as one that Android started after a low-memory kill, purges after Off again. A new process returned to its first
# memory after Off even before the purge (the investigation of 2026-11-23), so only this comparison shows what the purge
# itself returns. The automatic purge is on again at the end. Kestrel hears only the silent clip microphone meanwhile.
function Invoke-MemoryCheck {
    Stop-Kestrel
    Set-KestrelService $true
    if (-not (Restart-KestrelProcess 'memory')) {
        return "failed: Kestrel's process did not start again within 60 s of its end; Android does not restart an app that crashed twice within 2 minutes"
    }
    if (-not (Wait-Condition { "$(try { Invoke-Hook state } catch { '' })" -like 'screen=on*' } 60)) {
        return "failed: Kestrel's accessibility service did not connect again within 60 s of the new process's start"
    }
    # The new process settles before its memory counts.
    Start-Sleep -Seconds 10
    $fresh = Get-KestrelMemory
    Invoke-Checked 'input keyevent KEYCODE_WAKEUP' | Out-Null
    Invoke-Checked 'input keyevent KEYCODE_HOME' | Out-Null
    Invoke-Hook voice-clip -Quiet | Out-Null
    $listening = @()
    $off = @()
    try {
        # Without the automatic purge, what each Off keeps stays in the process until the one purge at the end.
        $switched = ConvertFrom-MemoryAnswer (Invoke-Hook voice-memory -Auto false)
        # The process that turned the purge off, which every later answer must come from.
        $measured = Get-KestrelProcess
        if (-not $measured -or -not $switched -or $switched.Auto -cne 'off') {
            return "failed: the hook voice-memory -Auto false did not turn Kestrel's automatic purge off in a running process"
        }
        foreach ($round in 1..5) {
            Invoke-Hook voice -Send toggle | Out-Null
            if ((Wait-Mode listening 60) -lt 0) { return "failed: start $round did not reach listening with every engine loaded within 60 s$modelsHint" }
            $listening += (Get-KestrelMemory).Pss
            Stop-Kestrel
            # Android counts the pages that the close returned a moment later.
            Start-Sleep -Seconds 5
            $memory = Get-KestrelMemory
            $problem = Get-MeasuredProcessProblem $measured (Get-KestrelProcess) $memory "after the Off of start $round"
            if ($problem) { return "failed: $problem" }
            $off += $memory
        }
        $purged = ConvertFrom-MemoryAnswer (Invoke-Hook voice-memory -Purge)
        if (-not $purged) { return "failed: the hook voice-memory -Purge gave no memory of Kestrel's process" }
        $problem = Get-MeasuredProcessProblem $measured (Get-KestrelProcess) $purged 'at the purge'
        if ($problem) { return "failed: $problem" }
    } finally {
        Invoke-Hook voice-memory -Auto true | Out-Null
        Invoke-Hook voice-clip -Clear | Out-Null
    }
    Format-MemoryLine $fresh.Pss $listening $off $purged
}

# What the script has still to put back. Each restore enters this list before the change that it undoes is made, and it
# leaves the list when it has worked. At the end, the script names the restores that are left and how to do them by hand.
$pending = [System.Collections.Generic.List[object]]::new()
$stopReason = 'the script was stopped'

function Register-Restore([string]$What, [string]$ByHand, [scriptblock]$Action) {
    $restore = [pscustomobject]@{ What = $What; ByHand = $ByHand; Action = $Action; Reason = $stopReason }
    $pending.Add($restore)
    $restore
}

# The restores of the states that the start and memory checks give Kestrel's process, for the checks of the run
# (Test-Wanted): the silent clip microphone, which both give, and the purge after Off off, which the memory check gives.
# The checks put both back themselves; these restores also cover a Ctrl+C in a check. Both states hold only for the
# process, and the reboot check, which runs after these checks, ends it, so after a reboot nothing of them is left.
function Register-ProcessRestores {
    if ((Test-Wanted 'start') -or (Test-Wanted 'memory')) {
        Register-Restore "Kestrel's own microphone" "Run: scripts\hook.ps1 -Serial $Serial voice-clip -Clear" {
            if ($rebooted) { return }
            Invoke-Hook voice-clip -Clear | Out-Null
        }
    }
    if (Test-Wanted 'memory') {
        Register-Restore "Kestrel's purge after Off" "Run: scripts\hook.ps1 -Serial $Serial voice-memory -Auto true" {
            if ($rebooted) { return }
            Invoke-Hook voice-memory -Auto true | Out-Null
        }
    }
}

# Runs the restores in order. A stop, such as Ctrl+C, that comes while a finally block runs ends that block at once, and
# PowerShell then runs the finally blocks around it in full and ignores further stops. So each restore runs in the
# finally block of the one before it, and a stop ends only the restore that is running.
function Invoke-Restore([object[]]$Steps, [int]$Index = 0) {
    if ($Index -ge $Steps.Count) { return }
    $restore = $Steps[$Index]
    try {
        Write-Verbose "Putting back $($restore.What)"
        & $restore.Action | Out-Null
        $pending.Remove($restore) | Out-Null
    } catch {
        $restore.Reason = $_.Exception.Message
    } finally {
        Invoke-Restore $Steps ($Index + 1)
    }
}

# Returns a PowerShell command that runs the given command on the device, for the warnings.
function Format-DeviceCommand([string]$Command) {
    "Run: & '$($adb -replace "'", "''")' -s $Serial shell '$($Command -replace "'", "''")'"
}

# Fails before anything changes when Kestrel's debug build is not installed.
Invoke-Hook voice-state | Out-Null

# The checks of this run: every check without -Only, else the checks that -Only names.
$wanted = Get-ListenChecks $Only
$results = [ordered]@{}
$savedAccessibility = Get-AccessibilitySettings -Serial $Serial
$tilesBefore = Get-SecureSetting -Serial $Serial -Name sysui_qs_tiles
$tilesByHand = if ($tilesBefore -in 'null', '') {
    Format-DeviceCommand "cmd statusbar remove-tile $tile"
} else {
    Format-DeviceCommand "cmd statusbar set-tiles $(Format-ShellText $tilesBefore)"
}
$microphoneBefore = Test-KestrelPermission $microphonePermission
$notificationsBefore = Test-KestrelPermission $notificationPermission
# The notification check takes Kestrel off the power-save allowlist for a while when the owner's choice put it there.
$idleAllowlisted = @(Get-IdleAllowlistKind -Dump (Invoke-Checked 'dumpsys deviceidle whitelist') -Package dev.kestrel) -contains 'user'
# The call check runs only on an emulator; on a phone none of these is read or changed.
$phoneStateBefore = $isEmulator -and (Test-KestrelPermission $phoneStatePermission)
$answerCallsBefore = $isEmulator -and (Test-KestrelPermission $answerCallsPermission)
$lockScreenOff = $isEmulator -and ((Invoke-Checked 'cmd lock_settings get-disabled') -join '').Trim() -eq 'true'
# The check's calls are newer than the newest row of the call log now. The query reads only the rows' IDs.
$callLogLargest = if ($isEmulator) { Get-LargestRowId -Rows (Invoke-Checked 'content query --uri content://call_log/calls --projection _id') } else { 0 }
$callLogDelete = "content delete --uri content://call_log/calls --where '_id>$callLogLargest AND number=$testNumber'"
# The commands that put back the accessibility settings by hand (Get-AccessibilityRestoreCommands): the list of services
# first, and they delete the settings that the script changes if these were not there before.
$accessibilityByHand = @(Get-AccessibilityRestoreCommands -Saved $savedAccessibility -Delete 'enabled_accessibility_services', 'accessibility_enabled', 'accessibility_shortcut_target_service') -join '; '
# The call check's choice "Commands during a call", which it turns on for the mute check and puts back.
$callCommandsBefore = $isEmulator -and (Invoke-Hook voice-call-commands) -eq 'callCommands=on'
# The holders of the assistant role and the settings that name the assistant's services, which the role check changes.
$assistantHolders = @(Get-AssistantHolders)
$assistantSettings = [ordered]@{}
foreach ($name in 'assistant', 'voice_interaction_service', 'voice_recognition_service') { $assistantSettings[$name] = Get-SecureSetting -Serial $Serial -Name $name }
$assistantByHand = if ($assistantHolders) {
    Format-DeviceCommand "cmd role add-role-holder $assistantRole $($assistantHolders -join ' ')"
} else {
    Format-DeviceCommand "cmd role remove-role-holder $assistantRole dev.kestrel"
}
$completed = $false
$failed = $false
# Set by the reboot check when the device did not answer after the reboot. The script then runs no command on it.
$deviceLost = $false
# Set by the reboot check when the phone answered after the reboot but stayed locked. Kestrel cannot run before the
# first unlock, so the role check is skipped, but adb puts back every setting.
$stayedLocked = $false
# The last crash of the run (Restart-KestrelProcess: the check and the time since its crash), and whether a reboot came
# after it.
$lastCrash = $null
$rebooted = $false
$restoresAtEnd = @(
    # First, so that Kestrel stores Off and does not come back at the next start of its process.
    Register-Restore "Kestrel's mode Off" "Run: scripts\hook.ps1 -Serial $Serial voice -Send off" {
        # The hook needs Kestrel running, which a phone that stayed locked after the reboot does not allow.
        if ($stayedLocked) { throw "$Serial stayed locked after the reboot, so Kestrel could not store Off; unlock it first" }
        Stop-Kestrel
    }
    Register-ProcessRestores
    Register-Restore 'the Quick Settings tiles' $tilesByHand {
        # The restores below write to the device directly, so they first check that the serial still names a test device.
        Assert-ListenDevice
        Invoke-Checked 'cmd statusbar collapse' | Out-Null
        # SystemUI removes only a tile that it has made. A tile that was in the list before stays, and set-tiles below
        # puts it back in its place.
        if ($tilesBefore -notmatch 'KestrelTileService') { Invoke-Checked "cmd statusbar remove-tile $tile" | Out-Null }
        # SystemUI writes the list a moment later. A list that does not come back as it was is written back: through
        # SystemUI, which on Android 17 (observed) keeps the list itself and overwrites other writes to the setting, or
        # else to the setting, which a SystemUI that does not keep the list follows. set-tiles does nothing when the list
        # equals the tiles that SystemUI has made, which leave out tiles that are not installed.
        if (-not (Wait-Condition { (Get-Tiles) -ceq $tilesBefore })) {
            if ($tilesBefore -notin 'null', '') { Invoke-Checked "cmd statusbar set-tiles $(Format-ShellText $tilesBefore)" | Out-Null }
            if (-not (Wait-Condition { (Get-Tiles) -ceq $tilesBefore })) { Set-Tiles $tilesBefore }
            # SystemUI overwrites a write that it does not follow within a moment.
            Start-Sleep -Seconds 1
            if ((Get-Tiles) -cne $tilesBefore) { throw 'the list of tiles differs from before' }
        }
    }
    # Kestrel loses the role first, so that the settings below are those of the holders before the run.
    Register-Restore 'the holders of the assistant role and its settings' $assistantByHand {
        Assert-ListenDevice
        if ((@(Get-AssistantHolders | Sort-Object) -join ',') -ne (@($assistantHolders | Sort-Object) -join ',')) {
            if ($assistantHolders -notcontains 'dev.kestrel') { Invoke-Checked "cmd role remove-role-holder $assistantRole dev.kestrel" | Out-Null }
            foreach ($holder in $assistantHolders) { Invoke-Checked "cmd role add-role-holder $assistantRole $holder" | Out-Null }
            # Android points the settings at the holder's services a moment after the change, as voice-test.ps1 knows.
            Start-Sleep -Seconds 2
        }
        foreach ($name in $assistantSettings.Keys) {
            if ((Get-SecureSetting -Serial $Serial -Name $name) -cne $assistantSettings[$name] -and
                -not (Set-SecureSetting -Serial $Serial -Name $name -Value $assistantSettings[$name])) {
                throw "the setting $name differs from before"
            }
        }
        if ((@(Get-AssistantHolders | Sort-Object) -join ',') -ne (@($assistantHolders | Sort-Object) -join ',')) {
            throw 'the holders of the assistant role differ from before'
        }
    }
    if ($isEmulator) {
        Register-Restore 'the choice "Commands during a call"' "Run: scripts\hook.ps1 -Serial $Serial voice-call-commands -On $(if ($callCommandsBefore) { 'true' } else { 'false' })" {
            Invoke-Hook voice-call-commands -On $(if ($callCommandsBefore) { 'true' } else { 'false' }) | Out-Null
        }
    }
    Register-Restore 'the accessibility settings' (Format-DeviceCommand $accessibilityByHand) {
        Assert-ListenDevice
        if (-not (Restore-AccessibilitySettings -Serial $Serial -Saved $savedAccessibility)) { throw 'see the warning above' }
    }
    if ($idleAllowlisted) {
        Register-Restore 'Kestrel on the power-save allowlist ("Unrestricted" battery use)' (Format-DeviceCommand 'dumpsys deviceidle whitelist +dev.kestrel') {
            Assert-ListenDevice
            if (@(Get-IdleAllowlistKind -Dump (Invoke-Checked 'dumpsys deviceidle whitelist') -Package dev.kestrel) -notcontains 'user') {
                Invoke-Checked 'dumpsys deviceidle whitelist +dev.kestrel' | Out-Null
            }
            if (@(Get-IdleAllowlistKind -Dump (Invoke-Checked 'dumpsys deviceidle whitelist') -Package dev.kestrel) -notcontains 'user') { throw 'Kestrel is not on it' }
        }
    }
    # Get-UiDump deletes its file after each read; this also covers a Ctrl+C that came in between. On a phone the file
    # holds the text of the owner's notifications.
    Register-Restore 'the dump of the screen' (Format-DeviceCommand "rm -f $uiDumpFile") {
        Assert-ListenDevice
        Invoke-Checked "rm -f $uiDumpFile" | Out-Null
    }
    # The call check's lock screen, calls and permission to answer calls, on an emulator only. The check turns the lock
    # screen off again itself; this restore also covers a Ctrl+C.
    if ($lockScreenOff) {
        Register-Restore 'the disabled lock screen' (Format-DeviceCommand 'cmd lock_settings set-disabled true') {
            Assert-ListenDevice
            Invoke-Checked 'cmd lock_settings set-disabled true' | Out-Null
        }
    }
    if ($isEmulator) {
        Register-Restore 'the call log without the test calls' (Format-DeviceCommand $callLogDelete) {
            Assert-ListenDevice
            Invoke-Checked $callLogDelete | Out-Null
        }
    }
    if ($answerCallsBefore) {
        Register-Restore "Kestrel's permission to answer calls" (Format-DeviceCommand "pm grant dev.kestrel $answerCallsPermission") {
            Assert-ListenDevice
            Invoke-Checked "pm grant dev.kestrel $answerCallsPermission" | Out-Null
        }
    }
    # Revoking a permission ends Kestrel's process, so these come last.
    if (-not $notificationsBefore) {
        Register-Restore "Kestrel's notification permission" (Format-DeviceCommand "pm revoke dev.kestrel $notificationPermission") {
            Assert-ListenDevice
            if (Test-KestrelPermission $notificationPermission) { Invoke-Checked "pm revoke dev.kestrel $notificationPermission" | Out-Null }
            if (Test-KestrelPermission $notificationPermission) { throw 'it is still granted' }
        }
    }
    if (-not $microphoneBefore) {
        Register-Restore "Kestrel's microphone permission" (Format-DeviceCommand "pm revoke dev.kestrel $microphonePermission") {
            Assert-ListenDevice
            if (Test-KestrelPermission $microphonePermission) { Invoke-Checked "pm revoke dev.kestrel $microphonePermission" | Out-Null }
            if (Test-KestrelPermission $microphonePermission) { throw 'it is still granted' }
        }
    }
    if ($isEmulator -and -not $answerCallsBefore) {
        Register-Restore "Kestrel's permission to answer calls" (Format-DeviceCommand "pm revoke dev.kestrel $answerCallsPermission") {
            Assert-ListenDevice
            if (Test-KestrelPermission $answerCallsPermission) { Invoke-Checked "pm revoke dev.kestrel $answerCallsPermission" | Out-Null }
            if (Test-KestrelPermission $answerCallsPermission) { throw 'it is still granted' }
        }
    }
    if ($isEmulator -and -not $phoneStateBefore) {
        Register-Restore "Kestrel's permission to read the phone state" (Format-DeviceCommand "pm revoke dev.kestrel $phoneStatePermission") {
            Assert-ListenDevice
            if (Test-KestrelPermission $phoneStatePermission) { Invoke-Checked "pm revoke dev.kestrel $phoneStatePermission" | Out-Null }
            if (Test-KestrelPermission $phoneStatePermission) { throw 'it is still granted' }
        }
    }
)
try {
    Invoke-Checked "pm grant dev.kestrel $microphonePermission" | Out-Null
    # The notification check taps Kestrel's problems notification.
    Invoke-Checked "pm grant dev.kestrel $notificationPermission" | Out-Null
    if ($isEmulator) {
        # The call check: Kestrel watches the call state only with this permission.
        Invoke-Checked "pm grant dev.kestrel $phoneStatePermission" | Out-Null
        # The call check first clicks the phone app's controls, which Kestrel does only without this permission.
        # Revoking it ends Kestrel's process, which the hook below starts again.
        if ($answerCallsBefore) { Invoke-Checked "pm revoke dev.kestrel $answerCallsPermission" | Out-Null }
    }
    # The hook's off first stops any restore in Kestrel's process and then stores Off, also while Kestrel is off, so a
    # mode that an earlier run stored cannot turn Kestrel on during a check, even if the accessibility service is on.
    Stop-Kestrel
    # Kestrel records with its own microphone, also if a hook gave it the clip microphone earlier in its process.
    Invoke-Hook voice-clip -Clear | Out-Null
    # First: a failed notification check leaves the problems notification, which the later checks' starts remove.
    if (Test-Wanted 'notification') { $results['notification'] = Invoke-Check { Invoke-NotificationCheck } }
    if (Test-Wanted 'tile') { $results['tile'] = Invoke-Check { Invoke-TileCheck } }
    if (Test-Wanted 'shortcut') { $results['shortcut'] = Invoke-Check { Invoke-ShortcutCheck } }
    if (Test-Wanted 'settings') { $results['settings'] = Invoke-Check { Invoke-SettingsCheck } }
    if (Test-Wanted 'call') { $results['call'] = Invoke-Check { Invoke-CallCheck } }
    if (Test-Wanted 'restart') { $results['restart'] = Invoke-Check { Invoke-RestartCheck } }
    if (Test-Wanted 'start') { $results['start'] = Invoke-Check { Invoke-StartCheck } }
    # After the start check: the memory check ends Kestrel's process, and with it the process's hooks.
    if (Test-Wanted 'memory') { $results['memory'] = Invoke-Check { Invoke-MemoryCheck } }
    if ($Reboot) { $results['reboot'] = Invoke-Check { Invoke-RebootCheck } }
    if ($stayedLocked -and (Test-Wanted 'role')) {
        $results['role'] = 'skipped: the phone stayed locked after the reboot, and Kestrel runs only after its first unlock'
    } elseif (-not $deviceLost -and (Test-Wanted 'role')) {
        $results['role'] = Invoke-Check { Invoke-RoleRestartCheck }
    }
    $completed = $true
} catch {
    $failed = $true
    throw
} finally {
    try {
        if ($deviceLost) {
            # A command to a device that does not answer can wait without a limit, so every restore is left for later.
            foreach ($restore in $pending) { $restore.Reason = "$Serial did not answer after the reboot" }
        } else {
            Invoke-Restore $restoresAtEnd
        }
    } finally {
        # Also when a check failed with an error, so that the lines of the checks that ran are not lost.
        $results.GetEnumerator() | ForEach-Object { Write-Host ('{0,-12} {1}' -f $_.Key, $_.Value) }
        if ($deviceLost) {
            Write-Warning "$Serial did not answer after the reboot, so the script put nothing back on it. Once it answers, put back what follows."
        }
        foreach ($restore in $pending) {
            Write-Warning "Could not put back $($restore.What) on $Serial ($($restore.Reason)). $($restore.ByHand)"
        }
        # The commands name the serial, which another emulator can have after this one ended.
        if ($pending.Count -gt 0 -and $isEmulator) {
            Write-Warning ("Before you run these commands, check with 'adb -s $Serial emu avd name' that $Serial is still " +
                "$($acceptedAvd.Name). If it is not, run scripts\start-emulator.ps1 -Avd $($acceptedAvd.Name), which starts it only if it is not " +
                "running and prints its serial, and use that serial instead of $Serial.")
        }
        # After a stop, such as Ctrl+C, PowerShell would end the script with exit code 0. A failed run ends with its error.
        if (-not ($completed -or $failed) -or $pending.Reason -contains $stopReason) {
            # pwsh -File ends a stopped script that declares parameters with exit code 0, even after 'exit 1', unless the
            # script gives the host its exit code. Run from a prompt, that would close the window, so the script does it
            # only when nothing called it.
            if (@(Get-PSCallStack).Count -eq 1) { $Host.SetShouldExit(1) }
            exit 1
        }
    }
}
if ($pending.Count -gt 0) {
    Write-Warning 'The device is not as it was before. The warnings above say how to put it back.'
    exit 1
}
if (@($results.Values | Where-Object { $_ -like 'failed*' }).Count -gt 0) { exit 1 }
