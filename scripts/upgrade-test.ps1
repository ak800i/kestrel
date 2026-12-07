# The upgrade test of a release (docs\release-checklist.md, step 14; plan R2). It makes the disposable AVD
# kestrel-release-test from kestrel-api37's system image, installs the previous release's APK (-From), makes data in it
# through Kestrel's own screens, installs the new release's APK (-To) over it, and checks that the data is still there:
# test mode, switched from its default; a vLLM profile with a key, saved with its switch "Make default" on, and its two
# models, checked against a stub model server on this computer, which the AVD reaches at 127.0.0.1 through adb reverse;
# and the network log's entry of that check. The stub records every connection, so the entry after the update is the
# old release's only when the new release has not reached the stub before its log is read. After the update the profile
# refreshes its models, and the stub must see the key again, which shows that the credential and its Keystore key
# survived the update. Both APKs must carry Kestrel's release key alone: such an APK never goes onto kestrel-api37, whose
# debug build holds the owner's data. Every wait has a limit and ends as soon as its condition holds. At the end, whatever
# happened, the script stops the stub, the emulator and every process that the emulator started, and deletes the AVD.
# The emulator starts outside the process tree of the shell that runs the script (Start-EmulatorProcess in
# scripts\lib\Kestrel.ps1), as every emulator does, so when that shell is stopped before this cleanup, the emulator of
# kestrel-release-test keeps running: close it with 'adb -s emulator-5580 emu kill' and delete the AVD by hand. It
# ends with 'upgrade: pass' and exit code 0, or with an error for each thing that failed, also in that cleanup, and exit
# code 1. It prints versions, kinds and counts only; when it stops, it writes the last screen description that it read,
# the disposable AVD's, to eval-results\upgrade-test-screen.xml and prints that path.
# Example: scripts\upgrade-test.ps1 -From release-check\kestrel-1.0.0.apk -To release-check\kestrel-1.1.0-rc.1.apk
#Requires -Version 7.3
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$From,
    [Parameter(Mandatory = $true, Position = 1)][string]$To,
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\UpgradeTest.ps1"
# The watchdog of long device runs (scripts\lib\Watchdog.ps1) runs this script's work in a child process and watches it.
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial (Get-UpgradeTestSerial) -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
Use-KestrelToolchain
# The port of the stub model server on this computer, which the AVD reaches at 127.0.0.1 through adb reverse.
$UpgradeTestStubPort = 18080
# The network log's entry of the profile's check, as the network page of v1.0.0 and of 1.1.0 shows it.
$UpgradeTestLogEntry = 'GET 127.0.0.1/v1/models'
# Where a stopped test leaves the last screen description that it read (Save-LastScreen); a run deletes the last run's.
$LastScreenFile = Join-Path (Split-Path $PSScriptRoot) 'eval-results\upgrade-test-screen.xml'
$lastScreen = $null
Remove-Item -LiteralPath $LastScreenFile -Force -ErrorAction SilentlyContinue
$adb = Get-Adb
$serial = Get-UpgradeTestSerial
$buildTools = Join-Path $env:ANDROID_HOME 'build-tools\36.0.0'
$avdManager = Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin\avdmanager.bat'
$avdHome = Get-AvdHome

# The two APKs as full paths, resolved once in PowerShell's location, so that every program and message names the same
# files.
$fromApk, $toApk = foreach ($apk in $From, $To) {
    if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) { throw "There is no APK at $apk (in $((Get-Location -PSProvider FileSystem).ProviderPath))." }
    (Resolve-Path -LiteralPath $apk).ProviderPath
}
$versions = foreach ($apk in $fromApk, $toApk) {
    $badging = ConvertFrom-Badging "$(& (Join-Path $buildTools 'aapt2.exe') dump badging $apk | Select-Object -First 1)"
    if ($badging.Package -ne 'dev.kestrel') { throw "$apk is not Kestrel's APK." }
    $certificates = @(& (Join-Path $buildTools 'apksigner.bat') verify --print-certs $apk)
    if ($LASTEXITCODE -ne 0 -or -not (Test-ReleaseSigner $certificates)) { throw "$apk is not signed with Kestrel's release key alone." }
    $badging
}
"from: $($versions[0].VersionName) ($($versions[0].VersionCode))"
"to: $($versions[1].VersionName) ($($versions[1].VersionCode))"
if ($versions[1].VersionCode -le $versions[0].VersionCode) { throw 'The new APK must have a higher version code than the old one.' }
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

# Reads a value with $Read until $Ready holds for it or $Seconds have passed, trying again every $PauseMilliseconds, and
# returns the last value.
function Wait-Value([scriptblock]$Read, [scriptblock]$Ready, [int]$Seconds, [int]$PauseMilliseconds = 1000) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ($true) {
        $value = & $Read
        if ((& $Ready $value) -or (Get-Date) -ge $deadline) { return $value }
        Start-Sleep -Milliseconds $PauseMilliseconds
    }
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
function Read-ScreenUntil([scriptblock]$Ready, [int]$Seconds = 20) { Wait-Value { Read-Screen } $Ready $Seconds }

# The place (X and Y) that $Locate finds in the screen's description, once it is the same in two descriptions in a row,
# so that a tap does not land on a screen that still moves; $null when it has not within $Seconds.
function Wait-StablePlace([scriptblock]$Locate, [int]$Seconds) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    $last = $null
    while ($true) {
        $place = & $Locate (Read-Screen)
        if ($place -and $last -and $place.X -eq $last.X -and $place.Y -eq $last.Y) { return $place }
        if ((Get-Date) -ge $deadline) { return $null }
        $last = $place
        Start-Sleep -Milliseconds 500
    }
}

# The centre of the node whose whole text is $Text, or whose content description is $Description, once it holds still
# (Wait-StablePlace); $null when it has not within $Seconds.
function Wait-Node([string]$Text, [string]$Description, [int]$Seconds = 20) {
    Wait-StablePlace { param($screen) Get-UiNodeCentre -Dump $screen -Text $Text -Description $Description } $Seconds
}

function Wait-Shown([string]$Text, [int]$Seconds = 20) {
    if (-not (Wait-Node -Text $Text -Seconds $Seconds)) { throw "'$Text' did not show within $Seconds s." }
}

# Taps the node whose whole text is $Text, or whose content description is $Description, after one scroll when it does
# not show.
function Invoke-Tap([string]$Text, [string]$Description) {
    $centre = Wait-Node -Text $Text -Description $Description -Seconds 15
    if (-not $centre) {
        Invoke-Device @('shell', 'input', 'swipe', '540', '1700', '540', '900') | Out-Null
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

# Types $Value into the editable field that $Label names (Find-UpgradeField), in place of what it held: it taps the field
# once it holds still, waits until it has the focus, deletes the text that it held and types $Value. Then it waits until
# the field holds exactly $Value, unless $Secret: a key's field shows dots in place of its text, so the stub's record of
# the profile's check shows whether the key reached it.
function Set-Field([string]$Label, [string]$Value, [switch]$Secret) {
    $place = Wait-StablePlace { param($screen) Find-UpgradeField $screen $Label } 15
    if (-not $place) { throw "There is no field '$Label' on the screen." }
    Invoke-Device @('shell', 'input', 'tap', "$($place.X)", "$($place.Y)") | Out-Null
    $field = Wait-Value { Find-UpgradeField (Read-Screen) $Label } { param($now) $now -and $now.Focused } 10
    if (-not ($field -and $field.Focused)) { throw "The field '$Label' did not take the focus." }
    Invoke-Device @('shell', 'input', 'keyevent', 'KEYCODE_MOVE_END') | Out-Null
    if ($field.Text.Length -gt 0) {
        Invoke-Device (@('shell', 'input', 'keyevent') + @(1..$field.Text.Length | ForEach-Object { 'KEYCODE_DEL' })) | Out-Null
    }
    Invoke-Device @('shell', 'input', 'text', $Value) | Out-Null
    if ($Secret) { return }
    $held = Wait-Value { Find-UpgradeField (Read-Screen) $Label } { param($now) $now -and $now.Text -ceq $Value } 10
    if (-not ($held -and $held.Text -ceq $Value)) { throw "The field '$Label' does not hold '$Value'." }
}

# Opens Kestrel's page $Page with an intent to MainActivity, which is singleTop in v1.0.0 and 1.1.0: it starts Kestrel,
# brings its task to the front, or switches the activity in front to the page (onNewIntent and SettingsApp's request),
# as "What can I say?" does. The script never presses Home before it: Android starts the launcher for that key after
# 'input keyevent' has returned, and the launcher can then come over the activity that 'am start' started.
# 'am start -W' returns once the activity shows, and each caller waits for its page's content.
function Open-Page([string]$Page) {
    Invoke-Device @('shell', 'am', 'start', '-W', '-n', 'dev.kestrel/dev.kestrel.app.MainActivity', '--es', 'dev.kestrel.app.extra.PAGE', $Page) | Out-Null
}

# Test mode as the home page shows it once it shows 'on' or 'off', or 'unknown' after 20 s.
function Get-TestMode {
    Open-Page 'HOME'
    $dump = Read-ScreenUntil { param($screen) (Get-UpgradeTestMode $screen) -ne 'unknown' }
    Get-UpgradeTestMode $dump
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

# What the installed release shows of the test's data. Each page is read until it shows the data or 20 s have passed.
function Read-TestData {
    $testMode = Get-TestMode
    Open-Page 'PROVIDERS'
    $providers = Read-ScreenUntil { param($screen) [bool](Get-UiNodeCentre -Dump $screen -Text (Get-UpgradeProfileTitle)) -and (Test-UiTextLine -Dump $screen -Line (Get-UpgradeModelsText)) }
    Open-Page 'NETWORK_LOG'
    $log = Read-ScreenUntil { param($screen) [bool](Get-UiNodeCentre -Dump $screen -Text $UpgradeTestLogEntry) }
    [pscustomobject]@{
        TestMode = $testMode
        Profile = ([bool](Get-UiNodeCentre -Dump $providers -Text 'vLLM') -or [bool](Get-UiNodeCentre -Dump $providers -Text (Get-UpgradeProfileTitle)))
        Default = [bool](Get-UiNodeCentre -Dump $providers -Text (Get-UpgradeProfileTitle))
        Models = (Test-UiTextLine -Dump $providers -Line (Get-UpgradeModelsText))
        Request = [bool](Get-UiNodeCentre -Dump $log -Text $UpgradeTestLogEntry)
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
            while ($true) {
                if ($listener.Pending()) { Invoke-UpgradeStubClient $listener.AcceptTcpClient() } else { Start-Sleep -Milliseconds 100 }
            }
        } finally {
            $listener.Stop()
        }
    }
    $state = Wait-Value { if (@($job.Output) -contains 'stub: listening') { 'listening' } else { "$($job.State)" } } { param($now) $now -in 'listening', 'Failed', 'Stopped', 'Completed' } 15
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
    if ($Kill) { Invoke-Device @('emu', 'kill') -Seconds 30 -AllowFailure | Out-Null }
    $left = Wait-Value { Get-RunningProcess $tree } { param($running) -not $running } $(if ($Kill) { 60 } else { 0 })
    foreach ($process in @($left | Where-Object { $_ })) { Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue }
    Wait-Value { Get-RunningProcess $tree } { param($running) -not $running } 30 | Where-Object { $_ }
}

$emulator = $null
$stub = $null
# The test's failures, its own error first and then those of the cleanup, which the script writes before it ends.
$failures = [System.Collections.Generic.List[string]]::new()
# The disposable emulator does not answer before it has booted, nor once its close has begun: the wait for the lock of
# the emulator starts, at most $EmulatorStartLockWaitMinutes (15), and the boot, at most 6, with a margin.
$offline = Open-WatchNotice -Reason "the start of the disposable emulator $serial" -Minutes 25 -Offline $serial
try {
    New-KestrelImageAvd -Name $UpgradeTestAvd | Out-Null
    # Under the lock of the emulator starts until the boot (Use-EmulatorStartLock), which first checks this computer's
    # room beside the other emulators. The process goes into the script's $emulator, so that the cleanup closes it also
    # when the boot fails.
    Use-EmulatorStartLock -AvdName $UpgradeTestAvd -Action {
        param($StartLock)
        $script:emulator = Start-EmulatorProcess -StartLock $StartLock -ArgumentList @(
            '-avd', $UpgradeTestAvd, '-port', "$UpgradeTestPort", '-no-window', '-no-snapshot', '-no-boot-anim', '-no-audio',
            '-gpu', 'swiftshader_indirect')
        $boot = Wait-Value { Get-BootState $script:emulator } { param($state) $state -ne 'booting' } 360 5000
        if ($boot -eq 'ended') { throw "The emulator ended with exit code $($script:emulator.ExitCode) before $UpgradeTestAvd booted." }
        if ($boot -ne 'booted') { throw "$UpgradeTestAvd did not boot within 6 minutes." }
    }
    if (-not (Test-UpgradeTestAvdAnswer (Invoke-Device @('emu', 'avd', 'name') -Seconds 30))) { throw "$serial is not $UpgradeTestAvd." }
    'avd: booted'
    Close-WatchNotice $offline
    $offline = $null

    # The old release, and its data.
    if ((Invoke-Device @('install', $fromApk) -Seconds 300) -notmatch 'Success') { throw 'The old release did not install.' }
    # As after every install of the scripts (Install-DeviceApk in scripts\lib\Kestrel.ps1).
    $unsynced = Invoke-DeviceSync -Serial $serial
    if ($unsynced) { throw "$unsynced after the install." }
    Invoke-Device @('shell', 'pm', 'grant', 'dev.kestrel', 'android.permission.POST_NOTIFICATIONS') | Out-Null
    Invoke-Device @('reverse', "tcp:$UpgradeTestStubPort", "tcp:$UpgradeTestStubPort") | Out-Null
    $stub = Start-ModelStub
    $default = Get-TestMode
    "test mode by default: $default"
    if ($default -eq 'unknown') { throw "The home page shows neither 'Test mode is on' nor 'Test mode is off'." }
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
    $saved = Read-ScreenUntil { param($screen) Test-UiTextLine -Dump $screen -Line (Get-UpgradeModelsText) } 30
    if (-not (Test-UiTextLine -Dump $saved -Line (Get-UpgradeModelsText))) { throw "The profile's models did not show within 30 s of the save." }
    $before = Read-TestData
    "before: $(Format-TestData $before)"
    if ($before.TestMode -eq $default) { throw 'Test mode did not change from its default.' }
    $problems = @(Get-UpgradeDataChange -Before $before -After $before)
    if ($problems.Count) { throw "The old release's data is not complete: $($problems -join '; ')" }
    $recordBefore = Get-StubRecord $stub
    "requests before the update: $($recordBefore.Total), with the key: $($recordBefore.Authorized)"

    # The new release over it.
    Invoke-Device @('logcat', '-c') | Out-Null
    if ((Invoke-Device @('install', '-r', $toApk) -Seconds 300) -notmatch 'Success') { throw 'The new release did not install over the old one.' }
    # As after every install of the scripts (Install-DeviceApk in scripts\lib\Kestrel.ps1).
    $unsynced = Invoke-DeviceSync -Serial $serial
    if ($unsynced) { throw "$unsynced after the install." }
    $after = Read-TestData
    "after: $(Format-TestData $after)"
    $recordRead = Get-StubRecord $stub
    "requests before the new release's data was read: $($recordRead.Total - $recordBefore.Total)"
    Open-Page 'PROVIDERS'
    Invoke-Tap (Get-UpgradeProfileTitle)
    Invoke-Tap 'Refresh models'
    $recordRefresh = Wait-Value { Get-StubRecord $stub } { param($record) $record.Authorized -gt $recordRead.Authorized } 30
    "requests with the key after the refresh: $($recordRefresh.Authorized - $recordRead.Authorized)"
    $crashes = Get-KestrelCrashCount
    "kestrel crashes after the update: $crashes"
    $changes = @(Get-UpgradeDataChange -Before $before -After $after) + @(Get-UpgradeRequestChange -Before $recordBefore -Read $recordRead -Refresh $recordRefresh)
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
