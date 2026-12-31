# The upgrade test of a release (docs\release-checklist.md, step 14; plans R2 and R3). It makes the disposable AVD
# kestrel-release-test from kestrel-api37's system image, installs the previous release's APK (-From), makes data in it
# through Kestrel's own screens, installs the new release's APK (-To) over it, and checks that the data is still there:
# test mode, switched from its default; a vLLM profile with a key, saved with its switch "Make default" on, and its two
# models, checked against a stub model server on this computer, which the AVD reaches at 127.0.0.1 through adb reverse;
# and the network log's entry of that check. The stub records every connection, so the entry after the update is the
# old release's only when the new release has not reached the stub before its log is read. After the update the profile
# refreshes its models, and the stub must see the key again, which shows that the credential and its Keystore key
# survived the update.
# From 1.1.x to 1.2.0 and later, the test also makes 1.1.0's memory (design spec 18.8, plan R3), which the new release's
# first start converts into its store of customizations, across its database's migrations to version 6: on the Memory
# page, a fact of more than 1,000 characters with a line break and an '=' and an alias; and with the agent, which the
# stub drives as a scripted model in the fixture app (-FixtureApp, the worktree's :testapp), whose launcher entry the test
# sets to its Views page, two verified runs of one task that ticks the page's check box, which propose an active route
# note and a waiting one, and the routine of the offer after the second run, which must hold exactly those two steps: so
# no recorded step opens a new activity, which 1.1.0 read at random before, between or after the two screens. After the
# update it checks, with no folder chosen: the activity log's one sentence of the conversion, also after a second start;
# the Customizations screen's private facts, the fixture app's instructions, the routine's skill and no folder; that a
# task that names the app, the alias and the fact sends them in its first request; and that the routine's phrasing
# replays it without a request.
# From 1.2.x through 1.9.0 to a later release, the test makes customizations instead (design spec 18.8, plan R4), which the
# new release keeps as they are, with no conversion: on the Customizations screen's Memory tab, a memory file with the
# alias and a fact of one line with an '=', typed in Kestrel's editor; with the agent, which the stub drives as above, two
# verified runs of the fixture task, whose second makes the route line's suggestion, which the test accepts on the
# Review tab; and the routine that "Save that as" saves from the second run, which must hold the same two steps. After
# the update it checks, with no folder chosen: no conversion on the activity log, also after a second start; the
# Customizations screen's memory file entries, the fixture app's instructions file, the routine's skill and no folder;
# the first request of the task that names the app, the alias and the fact; and the routine's replay without a request.
# An old release of another version is refused: its data is another test's, which a release that follows that version
# first teaches the test.
# Both APKs must carry Kestrel's release key alone (-Signer Release, the default), so such an APK never goes onto
# kestrel-api37, whose debug build holds the owner's data; a rehearsal before the release candidate exists gives two
# APKs that carry this computer's debug key alone (-Signer Debug; scripts\upgrade-rehearsal.ps1 makes them). Every wait
# has a limit and ends as soon as its condition holds. At the end, whatever happened, the script stops the stub, the
# emulator and every process that the emulator started, and deletes the AVD.
# The emulator starts outside the process tree of the shell that runs the script (Start-EmulatorProcess in
# scripts\lib\Kestrel.ps1), as every emulator does, so when that shell is stopped before this cleanup, the emulator of
# kestrel-release-test keeps running: close it with 'adb -s emulator-5580 emu kill' and delete the AVD by hand. It
# ends with 'upgrade: pass' and exit code 0, or with an error for each thing that failed, also in that cleanup, and exit
# code 1. It prints versions, kinds and counts only; when it stops, it writes the last screen description that it read,
# the disposable AVD's, to eval-results\upgrade-test-screen.xml and prints that path.
# Example: scripts\upgrade-test.ps1 -From release-check\kestrel-1.1.0.apk -To release-check\kestrel-1.2.0-rc.1.apk -FixtureApp testapp\build\outputs\apk\debug\testapp-debug.apk
#Requires -Version 7.3
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$From,
    [Parameter(Mandatory = $true, Position = 1)][string]$To,
    [Parameter(Mandatory = $true)][string]$FixtureApp,
    [string]$Serial,
    [switch]$SelfUpdate,
    [ValidateSet('Release', 'Debug')][string]$Signer = 'Release',
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\Models.ps1"
. "$PSScriptRoot\lib\UpgradeTest.ps1"
# The watchdog of long device runs (scripts\lib\Watchdog.ps1) runs this script's work in a child process and watches it.
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial (Get-UpgradeTestSerial) -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
if ($Serial -and $Serial -cne (Get-UpgradeTestSerial)) { throw 'The upgrade test accepts only its disposable emulator.' }
if ($SelfUpdate -and $Signer -ne 'Release') { throw 'An in-app update needs published releases.' }
Use-KestrelToolchain
# avdmanager, apksigner and keytool run on the build's JDK.
Use-KestrelJdk
# The port of the stub model server on this computer, which the AVD reaches at 127.0.0.1 through adb reverse.
$UpgradeTestStubPort = 18080
# Where a stopped test leaves the last screen description that it read (Save-LastScreen); a run deletes the last run's.
$LastScreenFile = Join-Path (Split-Path $PSScriptRoot) 'eval-results\upgrade-test-screen.xml'
$lastScreen = $null
Remove-Item -LiteralPath $LastScreenFile -Force -ErrorAction SilentlyContinue
$adb = Get-Adb
$serial = Get-UpgradeTestSerial
$avdManager = Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin\avdmanager.bat'
$avdHome = Get-AvdHome

# The three APKs as full paths, resolved once in PowerShell's location, so that every program and message names the
# same files.
$fromApk, $toApk, $fixtureApk = foreach ($apk in $From, $To, $FixtureApp) {
    if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) { throw "There is no APK at $apk (in $((Get-Location -PSProvider FileSystem).ProviderPath))." }
    (Resolve-Path -LiteralPath $apk).ProviderPath
}
$signerDigest = Get-UpgradeSignerDigest $Signer
$signerName = if ($Signer -eq 'Release') { "Kestrel's release key" } else { "this computer's debug key" }
$versions = foreach ($apk in $fromApk, $toApk) {
    $badging = ConvertFrom-Badging "$(& (Get-UpgradeBuildTool 'aapt2.exe') dump badging $apk | Select-Object -First 1)"
    if ($badging.Package -ne 'dev.kestrel') { throw "$apk is not Kestrel's APK." }
    $certificates = @(& (Get-UpgradeBuildTool 'apksigner.bat') verify --print-certs $apk)
    if ($LASTEXITCODE -ne 0 -or -not (Test-SoleSigner $certificates $signerDigest)) { throw "$apk is not signed with $signerName alone." }
    $badging
}
if ((ConvertFrom-Badging "$(& (Get-UpgradeBuildTool 'aapt2.exe') dump badging $fixtureApk | Select-Object -First 1)").Package -ne $UpgradeTestFixturePackage) {
    throw "$fixtureApk is not the fixture app $UpgradeTestFixturePackage."
}
"from: $($versions[0].VersionName) ($($versions[0].VersionCode))"
"to: $($versions[1].VersionName) ($($versions[1].VersionCode))"
"signer: $Signer"
if ($versions[1].VersionCode -le $versions[0].VersionCode) { throw 'The new APK must have a higher version code than the old one.' }
$scenario = Get-UpgradeScenario -From $versions[0].VersionName -To $versions[1].VersionName
if (-not $scenario) {
    throw "The test makes the memory of 1.1.x and the customizations of 1.2.x through 1.9.0; it has none to make in $($versions[0].VersionName) for $($versions[1].VersionName)."
}
"old data: $scenario"
$existing = @(Get-UpgradeTestAvdLeft $avdHome)
if ($existing) { throw "The AVD $UpgradeTestAvd exists already ($($existing -join ', ')). The test makes its own and deletes it: delete that one with avdmanager delete avd --name $UpgradeTestAvd." }
$devices = Invoke-TimedProcess -FilePath $adb -ArgumentList 'devices' -TimeoutSeconds 30
if (-not $devices.Completed) { throw 'adb devices did not return within 30 s.' }
if (@($devices.Output -split '\r?\n') -match "^$serial\s") { throw "A device $serial runs already, and the test needs its port." }

# Runs adb on the test's AVD, waits at most $Seconds for it, and returns its output as one text. It stops when adb fails
# or does not return in time, unless $AllowFailure, as when it reads a screen or cleans up.
function Invoke-Device([string[]]$Arguments, [int]$Seconds = 60, [switch]$AllowFailure) {
    $call = Invoke-TimedProcess -FilePath $adb -ArgumentList (@('-s', $serial) + $Arguments) -TimeoutSeconds $Seconds
    if (-not $AllowFailure) {
        if (-not $call.Completed) { throw "adb $($Arguments[0]) did not return within $Seconds s on $serial." }
        if ($call.ExitCode -ne 0) { throw "adb $($Arguments[0]) failed on $serial." }
    }
    $call.Output
}

# The screen's description, which the script only searches; not XML when uiautomator could not read the screen. The last
# description that is XML stays in $script:lastScreen for Save-LastScreen.
function Read-Screen {
    $dump = "$(Invoke-Device @('shell', 'uiautomator dump /sdcard/upgrade-test.xml >/dev/null 2>&1; cat /sdcard/upgrade-test.xml 2>/dev/null; rm -f /sdcard/upgrade-test.xml') -Seconds 30 -AllowFailure)"
    if ($dump.TrimStart().StartsWith('<')) { $script:lastScreen = $dump }
    $dump
}

# Writes the last screen description that the test read to $LastScreenFile, so that a stop at a screen can be compared
# with what the screen showed without a second reader of the screen during the run, and returns the line that names the
# file. The screen is the disposable AVD's, which holds no data of the owner, and git ignores eval-results\.
function Save-LastScreen {
    if (-not $script:lastScreen) { return }
    New-Item -ItemType Directory -Path (Split-Path $LastScreenFile) -Force | Out-Null
    Set-Content -LiteralPath $LastScreenFile -Value $script:lastScreen -Encoding utf8
    "last screen: $LastScreenFile"
}

# Reads the screen until $Ready holds for its description, at most $Seconds, and returns the last description.
function Read-ScreenUntil([scriptblock]$Ready, [int]$Seconds = 20) { Wait-UpgradeValue { Read-Screen } $Ready $Seconds }

# The centre of the node whose whole text is $Text, or whose content description is $Description, once it holds still
# (Wait-UpgradeStablePlace); $null when it has not within $Seconds.
function Wait-Node([string]$Text, [string]$Description, [int]$Seconds = 20) {
    Wait-UpgradeStablePlace { Get-UiNodeCentre -Dump (Read-Screen) -Text $Text -Description $Description } $Seconds
}

function Wait-Shown([string]$Text, [int]$Seconds = 20) {
    if (-not (Wait-Node -Text $Text -Seconds $Seconds)) { throw "'$Text' did not show within $Seconds s." }
}

# Scrolls the page of the screen description $Dump towards its end inside its largest scrollable part
# (Get-UpgradeScrollSwipe), in $Milliseconds, and returns whether the page has such a part.
function Invoke-PageScroll([string]$Dump, [int]$Milliseconds = 300) {
    $swipe = Get-UpgradeScrollSwipe $Dump
    if (-not $swipe) { return $false }
    Invoke-Device (@('shell', 'input', 'swipe') + $swipe + @("$Milliseconds")) | Out-Null
    $true
}

# Taps the node whose whole text is $Text, or whose content description is $Description, after one scroll of the page
# when it does not show.
function Invoke-Tap([string]$Text, [string]$Description) {
    $centre = Wait-Node -Text $Text -Description $Description -Seconds 15
    if (-not $centre -and (Invoke-PageScroll (Read-Screen))) {
        $centre = Wait-Node -Text $Text -Description $Description -Seconds 10
    }
    if (-not $centre) { throw "There is no '$(if ($Description) { $Description } else { $Text })' on the screen." }
    Invoke-Device @('shell', 'input', 'tap', "$($centre.X)", "$($centre.Y)") | Out-Null
}

# Waits until the add flow shows its page $Page (Get-UpgradeAddPage), at most $Seconds, and stops when it does not.
function Wait-AddPage([string]$Page, [int]$Seconds = 20) {
    $dump = Read-ScreenUntil { param($screen) (Get-UpgradeAddPage $screen) -eq $Page } $Seconds
    if ((Get-UpgradeAddPage $dump) -ne $Page) { throw "$(Get-UpgradeAddPageName $Page) did not show within $Seconds s." }
}

# Types $Value into the editable field that $Label names (Find-UpgradeField; the last one of that label with $Last), in
# place of what it held: it taps the field once it holds still, waits until it has the focus, deletes the text that it
# held and types $Value, each line break as the Enter key and each line in parts (Split-UpgradeInputText). After each
# part and line break it waits until the field holds what the test has typed so far, so that the field takes every key,
# unless $Secret: a key's field shows dots in place of its text, so the stub's record of the profile's check shows
# whether the key reached it.
function Set-Field([string]$Label, [string]$Value, [switch]$Secret, [switch]$Last) {
    $place = Wait-UpgradeStablePlace { Find-UpgradeField (Read-Screen) $Label -Last:$Last } 15
    if (-not $place) { throw "There is no field '$Label' on the screen." }
    Invoke-Device @('shell', 'input', 'tap', "$($place.X)", "$($place.Y)") | Out-Null
    $field = Wait-UpgradeValue { Find-UpgradeField (Read-Screen) $Label -Last:$Last } { param($now) $now -and $now.Focused } 10
    if (-not ($field -and $field.Focused)) { throw "The field '$Label' did not take the focus." }
    Invoke-Device @('shell', 'input', 'keyevent', 'KEYCODE_MOVE_END') | Out-Null
    if ($field.Text.Length -gt 0) {
        Invoke-Device (@('shell', 'input', 'keyevent') + @(1..$field.Text.Length | ForEach-Object { 'KEYCODE_DEL' })) | Out-Null
    }
    $typed = ''
    $lines = @($Value -split "`n")
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($i -gt 0) {
            Invoke-Device @('shell', 'input', 'keyevent', 'KEYCODE_ENTER') | Out-Null
            $typed += "`n"
            if (-not $Secret) { Wait-FieldHolds $Label $typed }
        }
        foreach ($part in Split-UpgradeInputText $lines[$i]) {
            Invoke-Device @('shell', 'input', 'text', (ConvertTo-DeviceInputText $part)) | Out-Null
            $typed += $part
            if (-not $Secret) { Wait-FieldHolds $Label $typed }
        }
    }
}

# Waits until the field that has the focus, the field '$Label' that Set-Field types into, holds exactly $Text, at most
# 10 s, and stops when it does not; the message gives counts only. It finds the field by its focus, because a field
# that has grown with its text can push its label out of the screen.
function Wait-FieldHolds([string]$Label, [string]$Text) {
    $held = Wait-UpgradeValue { Find-UpgradeFocusedField (Read-Screen) } { param($now) $now -and $now.Text -ceq $Text } 10
    if (-not ($held -and $held.Text -ceq $Text)) {
        throw "The field '$Label' holds $(if ($held) { $held.Text.Length } else { 'no' }) characters, not the $($Text.Length) that the test typed."
    }
}

# Opens Kestrel's page $Page with an intent to MainActivity, in a new task that replaces Kestrel's task
# (--activity-clear-task), so that the page shows its data as it is now, from its top. Without the flag, an intent equal
# to the task's first one but for its extras only brings the task to the front, with the conversation screen, which
# shares it, on top; and a page that MainActivity already shows keeps the data and the place that it had (1.1.0's
# Memory page showed no route note and no routine of the runs since it opened). The script never presses Home before
# it: Android starts the launcher for that key after 'input keyevent' has returned, and the launcher can then come over
# the activity that 'am start' started. 'am start -W' returns once the activity shows, and each caller waits for its
# page's content.
function Open-Page([string]$Page) {
    Invoke-Device @('shell', 'am', 'start', '-W', '--activity-clear-task', '-n', 'dev.kestrel/dev.kestrel.app.MainActivity', '--es', 'dev.kestrel.app.extra.PAGE', $Page) | Out-Null
}

function Assert-ListeningChoices([switch]$Choose) {
    Open-Page 'NAME'
    if ($Choose) {
        $ready = Read-ScreenUntil {
            param($screen)
            @(Get-UiDumpNodes $screen | Where-Object { $_.GetAttribute('text') -eq 'Montana' -and $_.ParentNode.GetAttribute('enabled') -eq 'true' }).Count -gt 0
        } 30
        if (-not (Test-UiTextHeld $ready 'Montana')) { throw 'The name choices are missing.' }
        Invoke-Tap 'Montana'
    }
    if (-not (Test-UiTextHeld (Read-ScrolledPage) 'Kestrel now answers to "Montana"')) { throw 'The chosen name was not saved.' }
    Open-Page 'LISTENING'
    $option = 'Use the earbud microphone'
    if ($Choose) { Invoke-Tap $option }
    $screens = Read-ScrolledPage
    if (-not ($screens | Where-Object { (Get-UiSwitchState $_ $option) -eq 'on' })) {
        throw 'The earbud microphone was not on.'
    }
    'listening: Montana, earbud microphone on'
}

function Assert-MusicSettings([switch]$Choose, [switch]$CallMicrophone) {
    Open-Page 'OVER_MUSIC'
    Wait-Shown 'Hearing you over music'
    $call = "Use the phone's call microphone mode"
    if ($Choose) { Invoke-Tap $call }
    $screens = Read-ScrolledPage
    foreach ($option in $call, 'Filter out the sound that the phone plays') {
        $expected = if ($option -eq $call -and $CallMicrophone) { 'on' } else { 'off' }
        if (-not ($screens | Where-Object { (Get-UiSwitchState $_ $option) -eq $expected })) { throw "Not ${expected}: $option" }
        "${option}: $expected"
    }
}

function Assert-CompareAndLogs {
    Invoke-Tap 'Compare'
    $response = Read-ScreenUntil {
        param($screen)
        Test-UiTextHeld $screen "The phone's speaker plays nothing"
    } 30
    if (-not (Test-UiTextHeld $response "The phone's speaker plays nothing")) { throw 'Compare did not detect the silent speaker.' }
    'Compare opened and detected no music.'
    Open-Page 'ACTIVITY_LOG'
    Wait-Shown 'Activity log'
    Open-Page 'NETWORK_LOG'
    Wait-Shown 'Network log'
    'both logs opened'
}

function Invoke-SelfUpdate([string]$Version) {
    Invoke-Device @('shell', 'appops', 'set', 'dev.kestrel', 'REQUEST_INSTALL_PACKAGES', 'allow') | Out-Null
    Open-Page 'ABOUT'
    $check = Wait-Node 'Check for updates'
    if (-not $check) { throw 'The update check is missing.' }
    $start = Get-Date
    $watch = [Diagnostics.Stopwatch]::StartNew()
    Invoke-Device @('shell', 'input', 'tap', "$($check.X)", "$($check.Y)") | Out-Null
    $notes = "What's new in $Version"
    $offer = Read-ScreenUntil { param($screen) Get-UiNodeCentre -Dump $screen -Text $notes } 60
    $where = Get-UiNodeCentre -Dump $offer -Text $notes
    if (-not $where) { throw 'Kestrel did not offer the expected update.' }
    $offered = $watch.Elapsed.TotalSeconds
    Invoke-Device @('shell', 'input', 'tap', "$($where.X)", "$($where.Y)") | Out-Null
    $shown = Read-ScreenUntil { param($screen) Test-UiTextHeld $screen "Hide what's new" } 30
    if (-not (Test-UiTextHeld $shown "Hide what's new")) { throw 'Update notes did not open.' }
    $read = $watch.Elapsed.TotalSeconds
    Invoke-Tap "Hide what's new"
    $update = Wait-Node 'Update'
    if (-not $update) { throw 'Missing Update button.' }
    $download = $watch.Elapsed.TotalSeconds
    Invoke-Device @('shell', 'input', 'tap', "$($update.X)", "$($update.Y)") | Out-Null
    $button = Wait-UpgradeValue { Get-UpgradeInstallerButton (Read-Screen) } { param($place) $null -ne $place } 300
    if (-not $button) { throw 'The Android installer did not offer Update.' }
    $confirm = $watch.Elapsed.TotalSeconds
    Invoke-Device @('shell', 'input', 'tap', "$($button.X)", "$($button.Y)") | Out-Null
    $installed = Wait-UpgradeValue {
        (Invoke-Device @('shell', 'dumpsys', 'package', 'dev.kestrel')) -match "(?m)^\s*versionName=$([regex]::Escape($Version))\s*$"
    } { param($ok) $ok } 120
    if (-not $installed) { throw 'Android did not install the new version.' }
    $end = $watch.Elapsed.TotalSeconds
    'self-update: check {0:HH:mm:ss}, offer {1:N1}s, notes {2:N1}s, download to installer {3:N1}s, confirmation to install {4:N1}s, total {5:N1}s' -f $start, $offered, $read, ($confirm - $download), ($end - $confirm), $end
    if (-not (Test-KestrelApkInstalled -Serial $serial -Path $toApk)) {
        throw 'Installed APK does not match the published universal APK.'
    }
    'installed APK matches the published universal APK'
    Invoke-Device @('shell', 'appops', 'set', 'dev.kestrel', 'REQUEST_INSTALL_PACKAGES', 'default') | Out-Null
}

# The grouped settings page can put the Safety entry below the first screen.
function Get-TestMode {
    Wait-UpgradeValue {
        Open-Page 'HOME'
        Get-UpgradeTestMode (Read-ScrolledPage)
    } { param($mode) $mode -ne 'unknown' } 20
}

# Switches test mode on the Safety page from $From, and waits until the page's switch shows the other state, which it
# reads from the stored setting, so that the write has ended before the script leaves the page.
function Switch-TestMode([string]$From) {
    Open-Page 'SAFETY'
    $shown = Read-ScreenUntil { param($screen) (Get-UiSwitchState $screen 'Test mode') -ne 'unknown' }
    if ((Get-UiSwitchState $shown 'Test mode') -ne $From) { throw "The Safety page does not show test mode $From, as the home page does." }
    Invoke-Tap 'Test mode'
    $switched = Read-ScreenUntil { param($screen) (Get-UiSwitchState $screen 'Test mode') -notin 'unknown', $From } 30
    if ((Get-UiSwitchState $switched 'Test mode') -in 'unknown', $From) { throw 'Test mode did not change from its default.' }
}

# What the installed release shows of the test's data. Each page is read until it shows the data or 20 s have passed;
# the network log is read from its top to its end each time.
function Read-TestData {
    $testMode = Get-TestMode
    Open-Page 'PROVIDERS'
    $providers = Read-ScreenUntil { param($screen) [bool](Get-UiNodeCentre -Dump $screen -Text (Get-UpgradeProfileTitle)) -and (Test-UpgradeModelsShown $screen) }
    # The whole log (Test-UpgradeLogEntry), whose newest entries come first.
    $log = Wait-UpgradeValue { Open-Page 'NETWORK_LOG'; , @(Read-NetworkLog) } { param($dumps) Test-UpgradeLogEntry $dumps } 20
    [pscustomobject]@{
        TestMode = $testMode
        Profile = ([bool](Get-UiNodeCentre -Dump $providers -Text 'vLLM') -or [bool](Get-UiNodeCentre -Dump $providers -Text (Get-UpgradeProfileTitle)))
        Default = [bool](Get-UiNodeCentre -Dump $providers -Text (Get-UpgradeProfileTitle))
        Models = Test-UpgradeModelsShown $providers
        Request = Test-UpgradeLogEntry $log
    }
}

function Format-TestData($Data) { "testMode=$($Data.TestMode) profile=$($Data.Profile) default=$($Data.Default) models=$($Data.Models) request=$($Data.Request)" }

# The stub model server, in a thread of this process, once it listens: one line per connection (Invoke-UpgradeStubClient).
function Start-ModelStub {
    $library = Join-Path $PSScriptRoot 'lib\UpgradeTest.ps1'
    $port = $UpgradeTestStubPort
    $job = Start-ThreadJob -ScriptBlock {
        . $using:library
        $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $using:port)
        $listener.Start()
        'stub: listening'
        try {
            # The scripted model's course, which decides its route notes, and the requests' numbers.
            $course = New-UpgradeModelCourse
            $number = 0
            while ($true) {
                if ($listener.Pending()) {
                    $number++
                    $answer = Invoke-UpgradeStubClient $listener.AcceptTcpClient() -Course $course -Number $number
                    $course = $answer.Course
                    $answer.Record
                } else {
                    Start-Sleep -Milliseconds 100
                }
            }
        } finally {
            $listener.Stop()
        }
    }
    $state = Wait-UpgradeValue { if (@($job.Output) -contains 'stub: listening') { 'listening' } else { "$($job.State)" } } { param($now) $now -in 'listening', 'Failed', 'Stopped', 'Completed' } 15
    if ($state -ne 'listening') {
        $reason = $job.ChildJobs[0].JobStateInfo.Reason
        Remove-Job $job -Force
        throw "The stub model server did not start on port $UpgradeTestStubPort ($(if ($reason) { $reason.Message } else { $state }))."
    }
    $job
}

function Get-StubRecord($Stub) { Measure-UpgradeStubRequest @($Stub.Output | ForEach-Object { "$_" }) }

# Whether the AVD has booted ('booted'), still boots ('booting'), or its emulator has ended ('ended').
function Get-BootState($Emulator) {
    if ($Emulator.HasExited) { return 'ended' }
    if ("$(Invoke-Device @('shell', 'getprop', 'sys.boot_completed') -Seconds 15 -AllowFailure)".Trim() -ne '1') { return 'booting' }
    if ("$(Invoke-Device @('shell', 'pm', 'path', 'android') -Seconds 15 -AllowFailure)" -notmatch 'package:') { return 'booting' }
    'booted'
}

function Get-KestrelCrashCount {
    $log = @((Invoke-Device @('logcat', '-d') -Seconds 60) -split '\r?\n')
    @($log | Select-String 'FATAL EXCEPTION' -Context 0,1 | Where-Object { "$($_.Context.PostContext)" -match 'Process: dev\.kestrel,' }).Count
}

# The screen's description once two readings in a row are the same, so that a page that still scrolls or loads is not
# read half-way; the last reading after $Seconds.
function Read-StableScreen([int]$Seconds = 10) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    $last = Read-Screen
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Milliseconds 500
        $now = Read-Screen
        if ($now -ceq $last) { return $now }
        $last = $now
    }
    $last
}

# The descriptions of the page in front from its top to its end: the screen, then the screen after each scroll
# (Invoke-PageScroll), until the page has nothing to scroll, a scroll changes nothing, or after $Swipes scrolls.
function Read-ScrolledPage([int]$Swipes = 15) {
    $dumps = [System.Collections.Generic.List[string]]::new()
    $dumps.Add((Read-StableScreen))
    for ($i = 0; $i -lt $Swipes; $i++) {
        if (-not (Invoke-PageScroll $dumps[$dumps.Count - 1])) { break }
        $dump = Read-StableScreen
        if ($dump -ceq $dumps[$dumps.Count - 1]) { break }
        $dumps.Add($dump)
    }
    , $dumps.ToArray()
}

# The network log's page from its top to its end (Read-ScrolledPage), with the first row of each screen that stands for the
# requests for a profile's models opened (Find-UpgradeModelsRow), until the profile's check shows.
function Read-NetworkLog([int]$Swipes = 15) {
    $dumps = [System.Collections.Generic.List[string]]::new()
    for ($i = 0; $i -le $Swipes; $i++) {
        $dump = Read-StableScreen
        if ($dumps.Count -and $dump -ceq $dumps[$dumps.Count - 1]) { break }
        $dumps.Add($dump)
        $row = Find-UpgradeModelsRow $dump
        if ($row -and -not (Test-UpgradeLogEntry $dump)) {
            Invoke-Tap $row
            $dumps.Add((Read-StableScreen))
        }
        if ((Test-UpgradeLogEntry $dumps.ToArray()) -or -not (Invoke-PageScroll $dumps[$dumps.Count - 1])) { break }
    }
    , $dumps.ToArray()
}

# Turns Kestrel's accessibility service on, the only one of the disposable AVD, which the agent needs to read and act on
# the fixture app, and waits until Android has bound it.
function Enable-AgentService {
    Invoke-Device @('shell', 'settings', 'put', 'secure', 'enabled_accessibility_services', $KestrelAccessibilityService) | Out-Null
    Invoke-Device @('shell', 'settings', 'put', 'secure', 'accessibility_enabled', '1') | Out-Null
    $bound = Wait-UpgradeValue { Test-ServiceRecordBound @("$(Invoke-Device @('shell', 'dumpsys', 'activity', 'services', $KestrelAccessibilityService) -Seconds 30 -AllowFailure)" -split '\r?\n') } { param($now) $now } 60
    if (-not $bound) { throw "Android did not bind Kestrel's accessibility service within 60 s." }
}

# Saves the alias and the fact on the old release's Memory page (1.1.0's MemoryPage: the fields 'Name' and 'What it
# means', the box of an alias and Add, below one card per saved fact, whose own field has the label 'What it means').
function Add-OldMemory {
    Open-Page 'MEMORY'
    $add = {
        param([string]$Key, [string]$Value, [bool]$Alias)
        Set-Field 'Name' $Key -Last
        Set-Field 'What it means' $Value -Last
        if ($Alias) {
            Invoke-Tap 'It names a contact, a chat, a place or an app'
            $box = Read-ScreenUntil { param($screen) (Get-UiSwitchState $screen 'It names a contact, a chat, a place or an app') -eq 'on' } 10
            if ((Get-UiSwitchState $box 'It names a contact, a chat, a place or an app') -ne 'on') { throw "The box of an alias did not turn on." }
        }
        Invoke-Tap 'Add'
        $saved = Read-ScreenUntil { param($screen) [bool](Get-UiNodeCentre -Dump $screen -Text $Key) } 15
        if (-not (Get-UiNodeCentre -Dump $saved -Text $Key)) { throw "The Memory page does not show the entry '$Key' after Add." }
    }
    & $add $UpgradeTestAliasKey $UpgradeTestAliasValue $true
    & $add $UpgradeTestFactKey ((Get-UpgradeFactLines) -join "`n") $false
}

# The number of the stub's records that answered with $Tool so far.
function Get-StubReplies($Stub, [string]$Tool) { @((Get-StubRecord $Stub).Records | Where-Object { $_.Reply -eq $Tool }).Count }

# Whether the goal service of Kestrel's conversations runs, which keeps a goal working while Kestrel's screen is not in
# front (GoalService, plan 7E of sub-project 7).
function Test-GoalServiceRuns {
    Test-ServiceRecordBound @("$(Invoke-Device @('shell', 'dumpsys', 'activity', 'services', 'dev.kestrel/dev.kestrel.app.goal.GoalService') -Seconds 30 -AllowFailure)" -split '\r?\n')
}

# Brings Kestrel's conversation screen to the front, as its launcher icon does.
function Open-ConversationScreen {
    Invoke-Device @('shell', 'am', 'start', '-W', '-n', 'dev.kestrel/dev.kestrel.app.conversation.screen.ConversationActivity') | Out-Null
}

# Types $Text into the conversation screen's field, by its placeholder 'Tell Kestrel what to do', which shows while the
# field is empty and goes once it holds text, so the caller checks what the text did, not the field.
function Write-ConversationField([string]$Text) {
    $place = Wait-UpgradeStablePlace { Find-UpgradeField (Read-Screen) 'Tell Kestrel what to do' } 15
    if (-not $place) { throw 'The conversation screen shows no empty field for a task or an answer.' }
    Invoke-Device @('shell', 'input', 'tap', "$($place.X)", "$($place.Y)") | Out-Null
    Invoke-Device @('shell', 'input', 'text', (ConvertTo-DeviceInputText $Text)) -Seconds 120 | Out-Null
}

# Types $Task on the conversation screen of a new conversation, with the fixture app stopped, so that open_app opens a
# fresh Views page through the test's entry, with its check box unchecked, and sends it.
function Send-Task([string]$Task) {
    Invoke-Device @('shell', 'am', 'force-stop', $UpgradeTestFixturePackage) | Out-Null
    Open-ConversationScreen
    Invoke-Tap 'New conversation'
    Write-ConversationField $Task
    Invoke-Tap 'Send'
}

# Runs $Task as a typed goal, which the stub drives to its finish in the fixture app, and waits until its round has
# ended: the stub's next finish, and then the end of the goal service, which keeps the goal working while Kestrel's screen
# is not in front. Kestrel's own screen comes to the front only after that, because a completion check waits for it to
# leave and holds the goal when it stays.
function Invoke-FixtureTask([string]$Task) {
    $finishes = Get-StubReplies $stub 'finish'
    Send-Task $Task
    $finished = Wait-UpgradeValue { Get-StubReplies $stub 'finish' } { param($count) $count -gt $finishes } 120
    if ($finished -le $finishes) { throw "The task '$Task' reached no finish within 120 s ($(Format-StubReplies $stub))." }
    $ended = Wait-UpgradeValue { -not (Test-GoalServiceRuns) } { param($now) $now } 60
    if (-not $ended) { throw "The goal of the task '$Task' did not end within 60 s of its finish." }
}

# The stub's replies so far by tool, for a stop's message: counts only.
function Format-StubReplies($Stub) {
    (@((Get-StubRecord $Stub).Records | Where-Object { $_.Reply } | Group-Object Reply | ForEach-Object { "$($_.Name) $($_.Count)" }) -join ', ')
}

# Answers the routine offer after the second run: once the offer's card shows over the fixture app, after the run's
# completion check, it brings the conversation screen to the front and answers there: Yes, the routine's name through
# the field, and Yes to the read-back of its phrasings, after which the old release saves the routine, which its Memory
# page then lists (New-OldMemory waits for it there; the screen does not say it again). The card is an
# accessibility overlay, which 'uiautomator dump' leaves out, so its window in Android's window list shows it
# (Test-UpgradeQuestionCard); the conversation screen then shows its words.
function Save-OfferedRoutine {
    $finishes = Get-StubReplies $stub 'finish'
    Send-Task (Get-UpgradeTask Fixture)
    $finished = Wait-UpgradeValue { Get-StubReplies $stub 'finish' } { param($count) $count -gt $finishes } 120
    if ($finished -le $finishes) { throw "The second run reached no finish within 120 s ($(Format-StubReplies $stub))." }
    $card = Wait-UpgradeValue { Test-UpgradeQuestionCard @((Invoke-Device @('shell', 'dumpsys', 'window', 'windows') -Seconds 30 -AllowFailure) -split '\r?\n') } { param($now) $now } 60
    if (-not $card) { throw "The routine offer's card did not show over the fixture app within 60 s of the second run's finish." }
    Wait-ConversationShows 'Should I save this as a routine? Say yes or no.'
    Invoke-Tap 'Yes'
    Wait-ConversationShows 'What should I call it?'
    Write-ConversationField $UpgradeTestRoutineName

    $routines = Get-StubReplies $stub 'make_routine'
    Invoke-Tap 'Send'
    $made = Wait-UpgradeValue { Get-StubReplies $stub 'make_routine' } { param($count) $count -gt $routines } 60
    if ($made -le $routines) { throw 'Kestrel did not ask the model for the routine within 60 s of its name.' }
    Wait-ConversationShows "I'll run this when you say: $(($UpgradeTestPhrasings | ForEach-Object { "'$_'" }) -join ' or '). Save it?"
    Invoke-Tap 'Yes'
}

# Brings the conversation screen to the front and waits until it shows $Text, a card's question or Kestrel's words, at
# most $Seconds. The old release's screen goes away once its card was answered, so each wait brings it back.
function Wait-ConversationShows([string]$Text, [int]$Seconds = 60) {
    Open-ConversationScreen
    $screen = Read-ScreenUntil { param($dump) Test-UiTextHeld $dump $Text } $Seconds
    if (-not (Test-UiTextHeld $screen $Text)) { throw "The conversation screen did not show '$Text' within $Seconds s." }
}

# Makes 1.1.0's memory in the old release (Get-UpgradeScenario's 'memory'): the alias and the fact, then two verified runs of
# the fixture task, the first of which proposes the waiting route note, and the routine of the offer after the second.
# Returns what its Memory page shows once it lists the routine, or after 60 s, with the tools of the steps that the old
# release recorded for the routine (Get-UpgradeOldMemory).
function New-OldMemory {
    Add-OldMemory
    Enable-AgentService
    Invoke-FixtureTask (Get-UpgradeTask Fixture)
    Save-OfferedRoutine
    $recorded = @((Get-StubRecord $stub).Records | Where-Object { $_.Kind -eq 'routine' } | Select-Object -Last 1 | ForEach-Object { $_.Steps })
    Wait-UpgradeValue { Open-Page 'MEMORY'; Get-UpgradeOldMemory (Read-ScrolledPage) -RecordedSteps $recorded } { param($memory) $memory.Routine } 60
}

# Opens the Customizations screen from the conversation screen's menu. The conversation screen starts as its task's root
# (singleTask), which ends a Customizations screen that an earlier visit left above it, so each visit shows the tabs with
# the store as it is now, never a file that the earlier visit left open.
function Open-Customizations {
    Open-ConversationScreen
    Invoke-Tap 'More'
    Invoke-Tap 'Customizations'
}

# Saves the memory file (Get-UpgradeMemoryFileName) with the alias and the fact (Get-UpgradeMemoryFileLines) on the old
# release's Customizations screen: its Memory tab's field for a new memory file's name and Add open Kestrel's editor of
# memory/<name>.md, whose Save opens the saved file's page, which shows the file's text rendered above the editor, so
# that the fact's line is one text of its own there.
function Add-MemoryFile {
    Open-Customizations
    Invoke-Tap 'Memory'
    Set-Field 'New memory file (its name)' (Get-UpgradeMemoryFileName)
    Invoke-Tap 'Add'
    Set-Field 'Text' ((Get-UpgradeMemoryFileLines) -join "`n")
    Invoke-Tap 'Save'
    $fact = @(Get-UpgradeMemoryFileEntries)[-1].Typed
    if (-not (Wait-Node -Text $fact -Seconds 30)) { throw "The memory file's page did not show its saved text within 30 s of Save." }
}

# "Save that as" the routine's name, in a new conversation after the second run: the old release asks the model for the
# routine of the run's recording, reads its phrasings back, and saves it after the test's Yes, which it then says.
function Save-NamedRoutine {
    $routines = Get-StubReplies $stub 'make_routine'
    Send-Task "Save that as $UpgradeTestRoutineName"
    $made = Wait-UpgradeValue { Get-StubReplies $stub 'make_routine' } { param($count) $count -gt $routines } 60
    if ($made -le $routines) { throw "Kestrel did not ask the model for the routine within 60 s of 'Save that as'." }
    Wait-ConversationShows "I'll run this when you say: $(($UpgradeTestPhrasings | ForEach-Object { "'$_'" }) -join ' or '). Save it?"
    Invoke-Tap 'Yes'
    # With the keyboard open, 1.6.1's transcript can end its first screen at the owner's Yes.
    Open-ConversationScreen
    $saved = "Saved the routine '$UpgradeTestRoutineName'."
    $confirmed = Wait-UpgradeValue { Test-UiTextHeld (Read-ScrolledPage) $saved } { param($found) $found } 60
    if (-not $confirmed) { throw 'The transcript did not confirm the saved routine.' }
}

# Accepts the suggestion of the route line that both runs proposed (Test-UpgradeRouteSuggestion) on the old release's
# Review tab, whose text names the number of what waits there (Find-UpgradeReviewTab).
function Approve-RouteSuggestion {
    Open-Customizations
    $tab = Wait-UpgradeValue { Find-UpgradeReviewTab (Read-Screen) } { param($now) $now } 15
    if (-not $tab) { throw 'The Customizations screen shows no Review tab.' }
    Invoke-Tap $tab
    $shown = Read-ScreenUntil { param($screen) Test-UpgradeRouteSuggestion $screen } 20
    if (-not (Test-UpgradeRouteSuggestion $shown)) { throw 'The Review tab does not show the suggestion of the route line that both runs proposed.' }
    Invoke-Tap 'Accept'
}

# Makes the customizations of 1.2.x through 1.9.0 in the old release (Get-UpgradeScenario): the memory file, two verified runs of the fixture
# task, the routine that "Save that as" saves from the second, and the route line's suggestion accepted. Returns what its
# Customizations screen shows once it shows all of them, or after 60 s (Customizations), with the tools of the steps that
# the old release recorded for the routine (RecordedSteps).
function New-OldCustomizations {
    Add-MemoryFile
    Enable-AgentService
    Invoke-FixtureTask (Get-UpgradeTask Fixture)
    Invoke-FixtureTask (Get-UpgradeTask Fixture)
    Save-NamedRoutine
    Approve-RouteSuggestion
    $recorded = @((Get-StubRecord $stub).Records | Where-Object { $_.Kind -eq 'routine' } | Select-Object -Last 1 | ForEach-Object { $_.Steps })
    $screen = Wait-UpgradeValue { Read-Customizations } { param($now) $now.Facts -and $now.AppInstructions -and $now.Routine } 60
    [pscustomobject]@{ Customizations = $screen; RecordedSteps = $recorded }
}

function Assert-LongTranscript {
    Invoke-FixtureTask "$UpgradeTestReadParts then open Kestrel fixtures and tick $UpgradeTestTapLabel"
    Open-ConversationScreen
    $row = Wait-UpgradeValue {
        foreach ($node in Get-UiDumpNodes (Read-Screen)) {
            $description = $node.GetAttribute('content-desc')
            if ($description -match '\b(\d+) steps, .+, expand$' -and [int]$Matches[1] -ge $UpgradeTestParts) { return $description }
        }
    } { param($value) [bool]$value } 30
    if (-not $row) { throw 'The conversation did not show the long task.' }
    Invoke-Tap -Description $row
    $first = Wait-UpgradeValue {
        @(Get-UiDumpNodes (Read-Screen) | Where-Object { $_.GetAttribute('content-desc') -match '^Step 1,' }).Count
    } { param($count) $count -gt 0 } 20
    if (-not $first) { throw 'The long task did not open at step 1.' }
    'conversation: long task opened at step 1'
}

function Format-OldCustomizations($Before) {
    $screen = $Before.Customizations
    "facts=$($screen.Facts) appInstructions=$($screen.AppInstructions) routine=$($screen.Routine) noFolder=$($screen.NoFolder) recorded=$(@($Before.RecordedSteps) -join ',')"
}

# The activity log's entries of a conversion (Get-UpgradeConversionLog), on the first screen of its page, where the
# newest entries are, once one shows or after 20 s, the time that a conversion's entry has to show when none must.
function Read-ConversionLog {
    Open-Page 'ACTIVITY_LOG'
    $dump = Read-ScreenUntil { param($screen) (Get-UpgradeConversionLog $screen).Moved -gt 0 } 20
    Get-UpgradeConversionLog $dump
}

# Ends Kestrel's process and opens its home page, which starts it again, as a second start after the update. Android
# takes a stopped app's accessibility service off its list, so it turns the service on again for the agent.
function Restart-Kestrel {
    Invoke-Device @('shell', 'am', 'force-stop', 'dev.kestrel') | Out-Null
    $null = Get-TestMode
    Enable-AgentService
}

# Opens the Customizations screen and reads its Memory, Instructions and Skills tabs (Get-UpgradeCustomizations of the
# test's scenario).
function Read-Customizations {
    Open-Customizations
    $tab = {
        param([string]$Name)
        Invoke-Tap $Name
        Read-ScrolledPage
    }
    $memory = & $tab 'Memory'
    $instructions = & $tab 'Instructions'
    $skills = & $tab 'Skills'
    Get-UpgradeCustomizations -Scenario $scenario -Memory $memory -Instructions $instructions -Skills $skills
}

# Runs the task that names the fixture app, the alias and the fact, and returns the stub's record of its first request.
function Read-Guidance {
    $before = (Get-StubRecord $stub).Chats
    Invoke-FixtureTask (Get-UpgradeTask Guidance)
    @((Get-StubRecord $stub).Records | Where-Object { $_.Path -eq '/v1/chat/completions' }) | Select-Object -Skip $before -First 1
}

# Types the routine's first phrasing, which the new release replays from the old release's routine without the model, and
# returns whether the fixture's Views page came to the front and the transcript says that the routine ran, with the
# number of chat requests during it. While the replay runs, it reads the activity in front from Android's window list
# (Test-UpgradeViewsInFront), never the screen.
function Invoke-OldRoutine {
    $before = (Get-StubRecord $stub).Chats
    Send-Task $UpgradeTestPhrasings[0]
    $inFront = { Test-UpgradeViewsInFront @((Invoke-Device @('shell', 'dumpsys', 'window') -Seconds 30 -AllowFailure) -split '\r?\n') }
    $front = Wait-UpgradeValue $inFront { param($now) $now } 60
    $null = Wait-UpgradeValue { -not (Test-GoalServiceRuns) } { param($now) $now } 60
    Open-ConversationScreen
    $sentence = "I ran the routine '$UpgradeTestRoutineName'."
    $transcript = Read-ScreenUntil { param($screen) Test-UiTextHeld $screen $sentence } 30
    [pscustomobject]@{
        Replayed = $front -and (Test-UiTextHeld $transcript $sentence)
        Requests = (Get-StubRecord $stub).Chats - $before
    }
}

# What the new release does with the old release's memory or customizations (Get-UpgradeNewMemoryChange's $After), before
# any folder is chosen.
function Read-NewMemory {
    $conversion = Read-ConversionLog
    Restart-Kestrel
    $restarted = Read-ConversionLog
    $customizations = Read-Customizations
    $guidance = Read-Guidance
    $replay = Invoke-OldRoutine
    [pscustomobject]@{
        Conversion = $conversion; Restarted = $restarted; Customizations = $customizations
        Guidance = $guidance; Replayed = $replay.Replayed; ReplayRequests = $replay.Requests
    }
}

function Format-OldMemory($Memory) { "fact=$($Memory.Fact) alias=$($Memory.Alias) activeRoute=$($Memory.ActiveRoute) waitingRoute=$($Memory.WaitingRoute) routine=$($Memory.Routine) recorded=$(@($Memory.RecordedSteps) -join ',')" }

function Format-NewMemory($Memory) {
    $guidance = $Memory.Guidance
    "conversions=$($Memory.Conversion.Moved) afterRestart=$($Memory.Restarted.Moved) failed=$($Memory.Conversion.Failed -or $Memory.Restarted.Failed) " +
        "facts=$($Memory.Customizations.Facts) appInstructions=$($Memory.Customizations.AppInstructions) routine=$($Memory.Customizations.Routine) noFolder=$($Memory.Customizations.NoFolder) " +
        "routes=$($guidance.Routes) alias=$($guidance.Alias) fact=$($guidance.Fact) replayed=$($Memory.Replayed) replayRequests=$($Memory.ReplayRequests)"
}

# The processes of $Processes that still run: the same ID and the same start, because Windows can give an ended
# process's ID to a new one.
function Get-RunningProcess($Processes) {
    $now = @(Get-CimInstance Win32_Process)
    foreach ($process in @($Processes)) {
        $now | Where-Object { $_.ProcessId -eq $process.ProcessId -and $_.CreationDate -eq $process.CreationDate }
    }
}

# Whether the emulator on the test's serial answers 'avd name' with the disposable AVD, so that a command that changes or
# closes an emulator never goes to another one that has the serial.
function Test-OwnEmulator { Test-UpgradeTestAvdAnswer (Invoke-Device @('emu', 'avd', 'name') -Seconds 30 -AllowFailure) }

# Closes the emulator and waits until it, its qemu process and every other process that it started have ended; it stops
# those that are left after that. 'emu kill' goes to the serial only when $Kill, which the caller gives only after
# Test-OwnEmulator; otherwise the processes are stopped at once. Returns the processes that still run after that.
function Stop-UpgradeTestEmulator($Emulator, [bool]$Kill) {
    $processes = @(Get-CimInstance Win32_Process)
    $tree = @(Get-ProcessTree $processes $Emulator.Id) + @(Get-EmulatorProcess $UpgradeTestAvd)
    $tree = @($tree | Sort-Object ProcessId -Unique)
    if ($Kill) { & "$PSScriptRoot\stop-emulator.ps1" -Serial $serial | Out-Host }
    $left = Wait-UpgradeValue { Get-RunningProcess $tree } { param($running) -not $running } $(if ($Kill) { 60 } else { 0 })
    foreach ($process in @($left | Where-Object { $_ })) { Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue }
    Wait-UpgradeValue { Get-RunningProcess $tree } { param($running) -not $running } 30 | Where-Object { $_ }
}

$emulator = $null
$stub = $null
# The test's failures, its own error first and then those of the cleanup, which the script writes before it ends.
$failures = [System.Collections.Generic.List[string]]::new()
# The disposable emulator does not answer before it has booted, nor once its close has begun: the wait for the lock of
# the emulator starts, at most $EmulatorStartLockWaitMinutes (15), and the boot, at most 6, with a margin.
$offline = Open-WatchNotice -Reason "the start of the disposable emulator $serial" -Minutes 25 -Offline $serial
try {
    $upgradeAvd = Get-TestAvd -Name $UpgradeTestAvd
    New-KestrelImageAvd -Avd $upgradeAvd | Out-Null
    # kestrel-api37's memory, CPUs and hardware keyboard, so that Kestrel's agent has room and the disposable AVD runs as
    # kestrel-api37 does (Get-KestrelAvdSettings, as scripts\create-avd.ps1 writes them).
    $config = Join-Path $avdHome "$UpgradeTestAvd.avd\config.ini"
    Set-Content -LiteralPath $config -Value @(Set-AvdConfigLines -Lines @(Get-Content -LiteralPath $config) -Settings (Get-KestrelAvdSettings -Avd $upgradeAvd)) -Encoding ascii
    # Under the lock of the emulator starts until the boot (Use-EmulatorStartLock), which first checks this computer's
    # room beside the other emulators. The process goes into the script's $emulator, so that the cleanup closes it also
    # when the boot fails.
    Use-EmulatorStartLock -AvdName $UpgradeTestAvd -Action {
        param($StartLock)
        $script:emulator = Start-EmulatorProcess -StartLock $StartLock -ArgumentList @(
            '-avd', $UpgradeTestAvd, '-port', "$UpgradeTestPort", '-no-window', '-no-snapshot', '-no-boot-anim', '-no-audio',
            '-gpu', 'swiftshader_indirect')
        $boot = Wait-UpgradeValue { Get-BootState $script:emulator } { param($state) $state -ne 'booting' } 360 5000
        if ($boot -eq 'ended') { throw "The emulator ended with exit code $($script:emulator.ExitCode) before $UpgradeTestAvd booted." }
        if ($boot -ne 'booted') { throw "$UpgradeTestAvd did not boot within 6 minutes." }
    }
    Assert-DisposableEmulator -Serial $serial
    'avd: booted'
    Close-WatchNotice $offline
    $offline = $null

    # The old release, and its data.
    if ((Invoke-Device @('install', $fromApk) -Seconds 300) -notmatch 'Success') { throw 'The old release did not install.' }
    if ((Invoke-Device @('install', $fixtureApk) -Seconds 300) -notmatch 'Success') { throw 'The fixture app did not install.' }
    # The fixture app's entry that lands on its Views page, for the disposable AVD's whole run (Test-UpgradeFixtureEntry).
    Invoke-Device (Get-UpgradeEntryArguments) | Out-Null
    $entry = @((Invoke-Device (Get-UpgradeEntryQuery)) -split '\r?\n')
    if (-not (Test-UpgradeFixtureEntry $entry)) { throw "The fixture app's launcher entry is not $UpgradeTestFixtureEntry." }
    # As after every install of the scripts (Install-DeviceApk in scripts\lib\Kestrel.ps1).
    $unsynced = Invoke-DeviceSync -Serial $serial
    if ($unsynced) { throw "$unsynced after the install." }
    Invoke-Device @('shell', 'pm', 'grant', 'dev.kestrel', 'android.permission.POST_NOTIFICATIONS') | Out-Null
    Invoke-Device @('reverse', "tcp:$UpgradeTestStubPort", "tcp:$UpgradeTestStubPort") | Out-Null
    $stub = Start-ModelStub
    $default = Get-TestMode
    "test mode by default: $default"
    if ($default -eq 'unknown') { throw "The home page does not say whether test mode is on." }
    Switch-TestMode $default
    Open-Page 'PROVIDERS'
    Invoke-Tap 'Add a profile'
    Wait-AddPage 'provider'
    Set-Field $UpgradeTestSearchLabel 'vLL'
    Invoke-Tap 'vLLM'
    Wait-AddPage 'method'
    Invoke-Tap $UpgradeTestMethodCard
    Wait-AddPage 'form'
    Set-Field $UpgradeTestAddressLabel "http://127.0.0.1:$UpgradeTestStubPort"
    Set-Field $UpgradeTestKeyLabel $UpgradeTestKey -Secret
    Invoke-Tap 'Check'
    Wait-Shown 'Save' 60
    if ((Get-StubRecord $stub).Authorized -lt 1) { throw "The profile's check did not carry the key that the script typed into '$UpgradeTestKeyLabel'." }
    # The switch "Make default" has no text, only its content description, on a node inside the checkable one (SwitchRow
    # in ProvidersPage.kt at v1.0.0; Get-UiSwitchState). The first profile of an install becomes the default also
    # without it (ProviderGraph.save at v1.0.0), so the script checks that the switch is on before the save, and the
    # default mark on the Providers page after it.
    Invoke-Tap -Description 'Make default'
    $switch = Read-ScreenUntil { param($screen) (Get-UiSwitchState $screen 'Make default') -eq 'on' } 10
    if ((Get-UiSwitchState $switch 'Make default') -ne 'on') { throw "The switch 'Make default' did not turn on." }
    Invoke-Tap 'Save'
    $saved = Read-ScreenUntil { param($screen) Test-UpgradeModelsShown $screen } 30
    if (-not (Test-UpgradeModelsShown $saved)) { throw "The profile's models did not show within 30 s of the save." }
    $before = Read-TestData
    "before: $(Format-TestData $before)"
    if ($before.TestMode -eq $default) { throw 'Test mode did not change from its default.' }
    $problems = @(Get-UpgradeDataChange -Before $before -After $before)
    if ($problems.Count) { throw "The old release's data is not complete: $($problems -join '; ')" }
    if ($scenario -eq 'memory') {
        $oldMemory = New-OldMemory
        "memory before: $(Format-OldMemory $oldMemory)"
        $problems = @(Get-UpgradeOldMemoryChange $oldMemory)
        if ($problems.Count) { throw "The old release's memory is not complete: $($problems -join '; ')" }
    } else {
        $oldCustomizations = New-OldCustomizations
        "customizations before: $(Format-OldCustomizations $oldCustomizations)"
        $problems = @(Get-UpgradeOldCustomizationsChange $oldCustomizations)
        if ($problems.Count) { throw "The old release's customizations are not complete: $($problems -join '; ')" }
    }
    $hasName = [version]$versions[0].VersionName -ge [version]'1.8.0'
    if ($hasName) {
        $manifest = Select-ModelManifest -Manifest (Read-ModelManifest)
        $cache = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Kestrel\models'
        Save-ModelFiles -Manifest $manifest -Cache $cache
        Push-ModelFiles -Serial $serial -Manifest $manifest -Cache $cache
        Invoke-Device @('shell', 'pm', 'grant', 'dev.kestrel', 'android.permission.RECORD_AUDIO') | Out-Null
        Assert-ListeningChoices -Choose
    }
    $hasMusic = [version]$versions[0].VersionName -ge [version]'1.9.0'
    if ($hasMusic) { Assert-MusicSettings -Choose -CallMicrophone }
    $recordBefore = Get-StubRecord $stub
    "requests before the update: $($recordBefore.Total), with the key: $($recordBefore.Authorized), of the chat model: $($recordBefore.Chats)"

    # The new release over it.
    Invoke-Device @('logcat', '-c') | Out-Null
    if ($SelfUpdate) {
        Invoke-SelfUpdate $versions[1].VersionName
    } elseif ((Invoke-Device @('install', '-r', $toApk) -Seconds 300) -notmatch 'Success') { throw 'The new release did not install over the old one.' }
    # As after every install of the scripts (Install-DeviceApk in scripts\lib\Kestrel.ps1).
    $unsynced = Invoke-DeviceSync -Serial $serial
    if ($unsynced) { throw "$unsynced after the install." }
    $after = Read-TestData
    "after: $(Format-TestData $after)"
    if ([version]$versions[1].VersionName -ge [version]'1.5.0') {
        Open-Page 'FILES'
        $files = Read-ScreenUntil { param($screen) Test-UpgradeFilesOff $screen }
        if (-not (Test-UpgradeFilesOff $files)) { throw 'All files access did not show Off after the update.' }
        'all files access after: Off'
        $starts = Invoke-Device @('logcat', '-d', '-b', 'system', '-s', 'ActivityTaskManager:I')
        if (-not (Test-UpgradeNoPermissionPage $starts)) { throw 'Android opened a permission page or its log did not show Kestrel starting.' }
        'permission pages opened: 0'
    }
    if ([version]$versions[0].VersionName -lt [version]'1.4.0' -and [version]$versions[1].VersionName -ge [version]'1.4.0') {
        Open-Page 'NETWORK_ACCESS'
        $page = Read-ScreenUntil { param($screen) (Get-UpgradeNetworkAccess $screen) -ne 'unknown' }
        $access = Get-UpgradeNetworkAccess $page
        "network access after: $access"
        if ($access -ne 'Restricted') { throw 'Network access must be Restricted after the update.' }
    }
    $recordRead = Get-StubRecord $stub
    if ($hasName) { Assert-ListeningChoices }
    if ([version]$versions[1].VersionName -ge [version]'1.9.0') {
        Assert-MusicSettings -CallMicrophone:$hasMusic
        Assert-CompareAndLogs
    }
    "requests before the new release's data was read: $($recordRead.Total - $recordBefore.Total)"
    $newMemory = Read-NewMemory
    "memory after: $(Format-NewMemory $newMemory)"
    if ($hasMusic) { Assert-LongTranscript }
    $withoutKey = @((Get-StubRecord $stub).Records | Where-Object { $_.Path -eq '/v1/chat/completions' -and -not $_.Authorized }).Count
    "requests of the chat model without the key: $withoutKey"
    $recordRefreshBase = Get-StubRecord $stub
    Open-Page 'PROVIDERS'
    Invoke-Tap (Get-UpgradeProfileTitle)
    Invoke-Tap 'Refresh models'
    $recordRefresh = Wait-UpgradeValue { Get-StubRecord $stub } { param($record) $record.Authorized -gt $recordRefreshBase.Authorized } 30
    "requests with the key after the refresh: $($recordRefresh.Authorized - $recordRefreshBase.Authorized)"
    $crashes = Get-KestrelCrashCount
    "kestrel crashes after the update: $crashes"
    $changes = @(Get-UpgradeDataChange -Before $before -After $after) +
        @(Get-UpgradeRequestChange -Before $recordBefore -Read $recordRead -RefreshBase $recordRefreshBase -Refresh $recordRefresh) +
        @(Get-UpgradeNewMemoryChange $newMemory -Scenario $scenario)
    if ($withoutKey -gt 0) { $changes += "key: $withoutKey requests of the chat model did not carry the profile's key" }
    if ($crashes -gt 0) { $changes += "crashes: $crashes after the update" }
    if ($changes.Count) { throw "The update did not keep the data: $($changes -join '; ')" }
    'upgrade: pass'
} catch {
    $failures.Add($_.Exception.Message)
    Invoke-CleanupStep $failures 'save the last screen' { Save-LastScreen }
} finally {
    Close-WatchNotice $offline
    $offline = Open-WatchNotice -Reason "the close of the disposable emulator $serial" -Minutes 10 -Offline $serial
    # Each step of the cleanup runs also when another one failed (Invoke-CleanupStep).
    if ($stub) { Invoke-CleanupStep $failures 'stop the stub' { Stop-Job $stub; Remove-Job $stub -Force } }
    if ($emulator) {
        $own = $false
        Invoke-CleanupStep $failures 'check the AVD''s name' { $script:own = Test-OwnEmulator }
        if ($own) { Invoke-CleanupStep $failures 'remove adb reverse' { Invoke-Device @('reverse', '--remove-all') -Seconds 30 -AllowFailure | Out-Null } }
        Invoke-CleanupStep $failures 'stop the emulator' {
            $running = @(Stop-UpgradeTestEmulator $emulator -Kill $own)
            "emulator stopped: $($running.Count -eq 0)"
            if ($running) { $failures.Add("The emulator's processes $(($running | ForEach-Object { $_.ProcessId }) -join ', ') still run.") }
        }
    }
    Invoke-CleanupStep $failures 'delete the AVD' {
        $deletion = Invoke-TimedProcess -FilePath $avdManager -ArgumentList 'delete', 'avd', '--name', $UpgradeTestAvd -TimeoutSeconds 120
        $left = @(Get-UpgradeTestAvdLeft $avdHome)
        "avd deleted: $($left.Count -eq 0)"
        if ($left) {
            $how = if (-not $deletion.Completed) { 'avdmanager did not return within 120 s' } else { "avdmanager ended with exit code $($deletion.ExitCode)" }
            $failures.Add("The AVD $UpgradeTestAvd was not deleted ($how): delete $($left -join ' and ') by hand.")
        }
    }
    Close-WatchNotice $offline
}
if ($failures.Count) {
    foreach ($failure in $failures) { Write-Error $failure -ErrorAction Continue }
    exit 1
}
