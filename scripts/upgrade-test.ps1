# The upgrade test of a release (docs\release-checklist.md, step 13; plan R2). It makes the disposable AVD
# kestrel-release-test from kestrel-api37's system image, installs the previous release's APK (-From), makes data in it
# through Kestrel's own screens, installs the new release's APK (-To) over it, and checks that the data is still there:
# test mode, switched from its default; a vLLM profile with a key and its two models, checked against a stub model server
# on this computer, which the AVD reaches at 127.0.0.1 through adb reverse; and the network log's entry of that check.
# After the update the profile refreshes its models, and the stub must see the key again, which shows that the
# credential and its Keystore key survived the update. Both APKs must carry Kestrel's release key alone: such an APK
# never goes onto kestrel-api37, whose debug build holds the owner's data. At the end, whatever happened, the script
# stops the stub and the emulator and deletes the AVD. It prints versions, kinds and counts only.
# Example: scripts\upgrade-test.ps1 -From release-check\kestrel-1.0.0.apk -To release-check\kestrel-1.1.0-rc.1.apk
#Requires -Version 7.3
param(
    [Parameter(Mandatory = $true)][string]$From,
    [Parameter(Mandatory = $true)][string]$To
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\UpgradeTest.ps1"
Use-KestrelToolchain
# The emulator's port, so that the AVD's serial is emulator-5580, its system image, which is kestrel-api37's, and the
# port of the stub model server on this computer, which the AVD reaches at 127.0.0.1 through adb reverse.
$UpgradeTestPort = 5580
$UpgradeTestImage = 'system-images;android-37.0;google_apis_playstore;x86_64'
$UpgradeTestStubPort = 18080
$adb = Get-Adb
$serial = "emulator-$UpgradeTestPort"
$buildTools = Join-Path $env:ANDROID_HOME 'build-tools\36.0.0'
$avdManager = Join-Path $env:ANDROID_HOME 'cmdline-tools\latest\bin\avdmanager.bat'
$avdFolder = Join-Path (Get-AvdHome) "$UpgradeTestAvd.avd"

$versions = foreach ($apk in $From, $To) {
    if (-not (Test-Path -LiteralPath $apk)) { throw "There is no APK at $apk." }
    $badging = ConvertFrom-Badging "$(& (Join-Path $buildTools 'aapt2.exe') dump badging $apk | Select-Object -First 1)"
    if ($badging.Package -ne 'dev.kestrel') { throw "$apk is not Kestrel's APK." }
    $certificates = @(& (Join-Path $buildTools 'apksigner.bat') verify --print-certs $apk)
    if ($LASTEXITCODE -ne 0 -or -not (Test-ReleaseSigner $certificates)) { throw "$apk is not signed with Kestrel's release key alone." }
    $badging
}
"from: $($versions[0].VersionName) ($($versions[0].VersionCode))"
"to: $($versions[1].VersionName) ($($versions[1].VersionCode))"
if ($versions[1].VersionCode -le $versions[0].VersionCode) { throw 'The new APK must have a higher version code than the old one.' }
if (Test-Path -LiteralPath $avdFolder) { throw "An AVD $UpgradeTestAvd exists already. The test makes its own and deletes it: delete that one with avdmanager delete avd --name $UpgradeTestAvd." }
if (@(& $adb devices) -match "^$serial\s") { throw "A device $serial runs already, and the test needs its port." }

# Runs adb on the test's AVD, and stops when adb fails.
function Invoke-Device([string[]]$Arguments) {
    $output = & $adb -s $serial @Arguments
    if ($LASTEXITCODE -ne 0) { throw "adb $($Arguments[0]) failed on $serial." }
    $output
}

# The screen's description, which the script only searches.
function Read-Screen {
    & $adb -s $serial shell uiautomator dump /sdcard/upgrade-test.xml | Out-Null
    $dump = (& $adb -s $serial shell cat /sdcard/upgrade-test.xml) -join "`n"
    & $adb -s $serial shell rm -f /sdcard/upgrade-test.xml | Out-Null
    $dump
}

function Test-Shown([string]$Text) { [bool](Get-UiNodeCentre -Dump (Read-Screen) -Text $Text) }

function Wait-Shown([string]$Text, [int]$Seconds = 30) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-Shown $Text) { return }
        Start-Sleep -Seconds 2
    }
    throw "'$Text' did not show within $Seconds s."
}

# Waits until a line of a node's text is $Line, such as the models' line of a profile's summary.
function Wait-Line([string]$Line, [int]$Seconds = 30) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-UiTextLine -Dump (Read-Screen) -Line $Line) { return }
        Start-Sleep -Seconds 2
    }
    throw "'$Line' did not show within $Seconds s."
}

# Taps the node whose whole text is $Text, after one scroll when it is not on the screen.
function Invoke-Tap([string]$Text) {
    $centre = Get-UiNodeCentre -Dump (Read-Screen) -Text $Text
    if (-not $centre) {
        & $adb -s $serial shell input swipe 540 1700 540 900 | Out-Null
        Start-Sleep -Seconds 1
        $centre = Get-UiNodeCentre -Dump (Read-Screen) -Text $Text
    }
    if (-not $centre) { throw "There is no '$Text' on the screen." }
    & $adb -s $serial shell input tap $centre.X $centre.Y | Out-Null
    Start-Sleep -Seconds 2
}

# Types $Value into the field labelled $Label, in place of what it held.
function Set-Field([string]$Label, [string]$Value) {
    Invoke-Tap $Label
    & $adb -s $serial shell input keyevent KEYCODE_MOVE_END | Out-Null
    & $adb -s $serial shell input keyevent @(1..80 | ForEach-Object { 'KEYCODE_DEL' }) | Out-Null
    & $adb -s $serial shell input text $Value | Out-Null
    Start-Sleep -Seconds 1
}

function Open-Page([string]$Page) {
    & $adb -s $serial shell input keyevent KEYCODE_HOME | Out-Null
    Invoke-Device @('shell', 'am', 'start', '-n', 'dev.kestrel/dev.kestrel.app.MainActivity', '--es', 'dev.kestrel.app.extra.PAGE', $Page) | Out-Null
    Start-Sleep -Seconds 4
}

function Get-TestMode {
    Open-Page 'HOME'
    $dump = Read-Screen
    if (Get-UiNodeCentre -Dump $dump -Text 'Test mode is on') { 'on' } elseif (Get-UiNodeCentre -Dump $dump -Text 'Test mode is off') { 'off' } else { 'unknown' }
}

# What the installed release shows of the test's data.
function Read-TestData {
    $testMode = Get-TestMode
    Open-Page 'PROVIDERS'
    $providers = Read-Screen
    Open-Page 'NETWORK_LOG'
    $log = Read-Screen
    [pscustomobject]@{
        TestMode = $testMode
        Profile = ([bool](Get-UiNodeCentre -Dump $providers -Text 'vLLM') -or [bool](Get-UiNodeCentre -Dump $providers -Text (Get-UpgradeProfileTitle)))
        Default = [bool](Get-UiNodeCentre -Dump $providers -Text (Get-UpgradeProfileTitle))
        Models = (Test-UiTextLine -Dump $providers -Line (Get-UpgradeModelsText))
        Request = [bool](Get-UiNodeCentre -Dump $log -Text "GET 127.0.0.1/v1/models")
    }
}

function Format-TestData($Data) { "testMode=$($Data.TestMode) profile=$($Data.Profile) default=$($Data.Default) models=$($Data.Models) request=$($Data.Request)" }

# The stub model server, in a thread of this process: one line per request, with its path and whether it carried the key.
function Start-ModelStub {
    $library = Join-Path $PSScriptRoot 'lib\UpgradeTest.ps1'
    $port = $UpgradeTestStubPort
    Start-ThreadJob -ScriptBlock {
        . $using:library
        $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $using:port)
        $listener.Start()
        try {
            while ($true) {
                if (-not $listener.Pending()) { Start-Sleep -Milliseconds 100; continue }
                $client = $listener.AcceptTcpClient()
                try {
                    $stream = $client.GetStream()
                    $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::ASCII, $false, 1024, $true)
                    $head = @()
                    while ($null -ne ($line = $reader.ReadLine()) -and $line -ne '') { $head += $line }
                    $answer = Get-UpgradeStubAnswer $head
                    "request path=$($answer.Path) authorized=$($answer.Authorized)"
                    $body = [System.Text.Encoding]::UTF8.GetBytes($answer.Body)
                    $header = [System.Text.Encoding]::ASCII.GetBytes("HTTP/1.1 $($answer.Status)`r`nContent-Type: application/json`r`nContent-Length: $($body.Length)`r`nConnection: close`r`n`r`n")
                    $stream.Write($header, 0, $header.Length)
                    $stream.Write($body, 0, $body.Length)
                    $stream.Flush()
                } finally {
                    $client.Close()
                }
            }
        } finally {
            $listener.Stop()
        }
    }
}

function Get-AuthorizedRequestCount($Stub) {
    @($Stub.Output | Where-Object { "$_" -match '^request path=/v1/models authorized=True$' }).Count
}

function Get-KestrelCrashCount {
    @(& $adb -s $serial logcat -d | Select-String 'FATAL EXCEPTION' -Context 0,1 | Where-Object { "$($_.Context.PostContext)" -match 'Process: dev\.kestrel,' }).Count
}

$emulator = $null
$stub = $null
try {
    'no' | & $avdManager create avd --name $UpgradeTestAvd --package $UpgradeTestImage --device pixel_8 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "avdmanager could not create $UpgradeTestAvd." }
    $emulator = Start-Process -PassThru -FilePath (Join-Path $env:ANDROID_HOME 'emulator\emulator.exe') -ArgumentList @(
        '-avd', $UpgradeTestAvd, '-port', "$UpgradeTestPort", '-no-window', '-no-snapshot', '-no-boot-anim', '-no-audio',
        '-gpu', 'swiftshader_indirect', '-crash-report-mode', 'never', '-no-metrics')
    $deadline = (Get-Date).AddMinutes(6)
    while ("$(& $adb -s $serial shell getprop sys.boot_completed 2>$null)".Trim() -ne '1') {
        if ((Get-Date) -gt $deadline) { throw "$UpgradeTestAvd did not boot within 6 minutes." }
        Start-Sleep -Seconds 5
    }
    Start-Sleep -Seconds 15
    if (-not (Test-UpgradeTestAvdAnswer @(& $adb -s $serial emu avd name))) { throw "$serial is not $UpgradeTestAvd." }
    'avd: booted'

    # The old release, and its data.
    if ("$(Invoke-Device @('install', $From))" -notmatch 'Success') { throw 'The old release did not install.' }
    Invoke-Device @('shell', 'pm', 'grant', 'dev.kestrel', 'android.permission.POST_NOTIFICATIONS') | Out-Null
    Invoke-Device @('reverse', "tcp:$UpgradeTestStubPort", "tcp:$UpgradeTestStubPort") | Out-Null
    $stub = Start-ModelStub
    $default = Get-TestMode
    "test mode by default: $default"
    Open-Page 'SAFETY'
    Invoke-Tap 'Test mode'
    Open-Page 'PROVIDERS'
    Invoke-Tap 'Add a profile'
    Set-Field 'Search providers' 'vLL'
    Invoke-Tap 'vLLM'
    if (-not (Test-Shown 'Server address')) { Invoke-Tap 'vLLM' }
    Set-Field 'Server address' "http://127.0.0.1:$UpgradeTestStubPort"
    Set-Field 'Key (optional)' $UpgradeTestKey
    Invoke-Tap 'Check'
    Wait-Shown 'Save' 60
    Invoke-Tap 'Make default'
    Invoke-Tap 'Save'
    Wait-Line (Get-UpgradeModelsText) 30
    $before = Read-TestData
    "before: $(Format-TestData $before)"
    if ($before.TestMode -eq $default) { throw 'Test mode did not change from its default.' }
    $problems = @(Get-UpgradeDataChange -Before $before -After $before)
    if ($problems.Count) { throw "The old release's data is not complete: $($problems -join '; ')" }
    $keyBefore = Get-AuthorizedRequestCount $stub
    "requests with the key before the update: $keyBefore"

    # The new release over it.
    Invoke-Device @('logcat', '-c') | Out-Null
    if ("$(Invoke-Device @('install', '-r', $To))" -notmatch 'Success') { throw 'The new release did not install over the old one.' }
    $after = Read-TestData
    "after: $(Format-TestData $after)"
    Open-Page 'PROVIDERS'
    Invoke-Tap (Get-UpgradeProfileTitle)
    Invoke-Tap 'Refresh models'
    Start-Sleep -Seconds 5
    $keyAfter = Get-AuthorizedRequestCount $stub
    "requests with the key after the update: $($keyAfter - $keyBefore)"
    $crashes = Get-KestrelCrashCount
    "kestrel crashes after the update: $crashes"
    $changes = @(Get-UpgradeDataChange -Before $before -After $after)
    if ($keyAfter -le $keyBefore) { $changes += 'key: the refresh after the update did not carry the profile''s key' }
    if ($crashes -gt 0) { $changes += "crashes: $crashes after the update" }
    if ($changes.Count) { throw "The update did not keep the data: $($changes -join '; ')" }
    'upgrade: pass'
} finally {
    if ($stub) { Stop-Job $stub; Remove-Job $stub -Force }
    & $adb -s $serial reverse --remove-all 2>$null | Out-Null
    if ($emulator) {
        & $adb -s $serial emu kill 2>$null | Out-Null
        if (-not $emulator.WaitForExit(60000)) { Stop-Process -Id $emulator.Id -Force }
    }
    & $avdManager delete avd --name $UpgradeTestAvd 2>$null | Out-Null
    "avd deleted: $(-not (Test-Path -LiteralPath $avdFolder))"
}
