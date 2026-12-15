# The apps of a clean test AVD, set up as on kestrel-api37 apart from the owner's account (gate 8H-3): Chrome's first
# run, finished signed out (Initialize-CleanAvdApps, which scripts\create-avd.ps1 runs for a clean AVD). kestrel-api37's
# Chrome finished its first-run screens long ago, and the device tests that open a Custom Tab (CustomTabSignInTest) need
# that, but a new AVD, such as
# kestrel-api37b, shows them at Chrome's first start. scripts\create-avd.ps1 finishes them on a clean AVD through
# Chrome's own screens, as a person would, and never signs anything in: it taps "Stay signed out", never "Add account to
# device", and denies Chrome's notifications. Chrome's documented first-run switch (--disable-fre in
# /data/local/tmp/chrome-command-line) is not used: on the AVDs' user build Chrome reads that file only while it is the
# debug app ('am set-debug-app --persistent'), which would be a lasting difference from kestrel-api37, and the switch skips
# the screens at every start instead of finishing them, so Chrome would still count its first run as not done.
# Whether the first run is finished cannot be read without root, so the check starts Chrome and looks at what it shows
# (Get-ChromeFirstRunState); every step ends with Chrome stopped and the home screen in front. The screen is read with
# 'uiautomator dump' through 'adb exec-out', which writes no file on the device. Dot-source this file after
# scripts\lib\Kestrel.ps1, scripts\lib\Session.ps1, scripts\lib\DeviceGuard.ps1 and scripts\lib\Picker.ps1, whose node
# reader it shares.

$ChromePackage = 'com.android.chrome'
# Chrome's launcher activity; the first-run screens are org.chromium.chrome.browser.firstrun.FirstRunActivity (and, from
# a Custom Tab, LightweightFirstRunActivity).
$ChromeMain = 'com.android.chrome/com.google.android.apps.chrome.Main'
# Each screen that Chrome's first run can show, by the id and the label of the one button that this script taps there,
# both of which must match, as Chrome 145 shows them on Android 37 (recorded on kestrel-api37b on 8 December 2026):
# the sign-in screen's "Stay signed out", the question on Chrome's first page whether it may send notifications, "No
# thanks", and Android's own question for that, "Don't allow".
$ChromeFirstRunSteps = @(
    [pscustomobject]@{ Name = 'stay signed out'; Id = 'com.android.chrome:id/signin_fre_dismiss_button'; Labels = @('Stay signed out', 'Use without an account') }
    [pscustomobject]@{ Name = 'no notifications'; Id = 'com.android.chrome:id/negative_button'; Labels = @('No thanks') }
    [pscustomobject]@{ Name = 'deny notifications'; Id = 'com.android.permissioncontroller:id/permission_deny_button'; Labels = @("Don't allow", 'Don&apos;t allow') }
)
# The most taps of one first run, and the longest that a screen may take to show a button that this script knows.
$ChromeFirstRunMaxTaps = 8
$ChromeFirstRunScreenSeconds = 20
$ChromeSettleSeconds = 3
. "$PSScriptRoot/Models.ps1"

function Get-CleanCalendarPin {
    $pin = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'clean-calendar.json') -Raw | ConvertFrom-Json
    Assert-SizeAndHash -What 'The clean calendar APK' -Size $pin.size -Sha256 $pin.sha256
    if ($pin.package -cnotmatch '^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$' -or $pin.versionCode -notmatch '^[1-9][0-9]*$') {
        throw 'Invalid package or version code in the clean calendar pin.'
    }
    $permissions = @($pin.permissions)
    if (!$permissions.Count -or @($permissions | Where-Object { $_ -cnotmatch '^android\.permission\.[A-Z_]+$' }).Count) {
        throw 'The clean calendar pin needs a list of the runtime permissions that its screens ask for.'
    }
    Assert-HttpsSource -What 'The clean calendar APK' -Url $pin.url
    $pin
}

# pm disable-user updates memory first. A filesystem sync cannot flush PackageManager's still-queued write.
# Settings emits commit_sys_config_file only after finishing the restrictions file; its duration includes queued IO.
function Wait-CleanCalendarWrite([string]$Serial) {
    $changed = @(Invoke-SettingsCommand $Serial 'date +%s%3N')
    if ($changed.Count -ne 1 -or $changed[0] -cnotmatch '^\d{13}$') { throw 'Could not date the clean calendar handler change on the device.' }
    $deadline = (Get-Date).AddSeconds(90)
    do {
        foreach ($line in @(Invoke-SettingsCommand $Serial 'logcat -b events -d -v epoch -s commit_sys_config_file:I')) {
            if ($line -cmatch '^\s*(\d{10})\.(\d{3})\d*\s+.*\bcommit_sys_config_file\s*:\s*\[package-user-0,\s*(\d+)\]\s*$') {
                $start = [long]($Matches[1] + $Matches[2]) - [long]$Matches[3]
                if ($start -gt [long]$changed[0]) { return }
            }
        }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    throw 'PackageManager did not confirm a new user-0 restrictions write after the clean calendar handler changed.'
}

# Called only inside the named clean twin's guarded setup. Disable the competing stock front end, never CalendarProvider.
function Initialize-CleanCalendar([string]$Serial) {
    $pin = Get-CleanCalendarPin
    $package = $pin.package
    $installed = @(Invoke-SettingsCommand $Serial "pm list packages --user 0 $package")
    if ($installed -cnotcontains "package:$package") {
        $name = "${package}_$($pin.versionCode).apk"
        $file = Join-Path (Get-RepositoryRoot) "build/clean-apps/$name"
        if (-not (Test-FileHash -Path $file -Size $pin.size -Sha256 $pin.sha256)) {
            Save-CheckedDownload -Url $pin.url -Target $file -Size $pin.size -Sha256 $pin.sha256
        }
        if ((Install-DeviceApk -Serial $Serial -Path $file) -ne 0) { throw 'The verified clean calendar APK was not installed and synced.' }
    }
    $paths = @(Invoke-SettingsCommand $Serial "pm path --user 0 $package")
    if ($paths.Count -ne 1 -or $paths[0] -cnotmatch '^package:(/data/app/[A-Za-z0-9_./=+~-]+/base\.apk)$') {
        throw 'Could not verify the installed clean calendar APK path.'
    }
    if ((Get-DeviceFileHash -Serial $Serial -Path $Matches[1]) -cne $pin.sha256) { throw 'The installed clean calendar APK has a different SHA-256.' }

    # Every runtime permission that the calendar asks for on its screens, as its pin lists them: a permission dialog is a
    # question that only a person answers, so no run may meet one.
    $permissions = @($pin.permissions)
    $granted = @(Get-GrantedPermissions @(Invoke-SettingsCommand $Serial "dumpsys package $package") $permissions)
    foreach ($permission in $permissions) {
        if ($granted -cnotcontains $permission) { Invoke-SettingsCommand $Serial "pm grant --user 0 $package $permission" | Out-Null }
    }
    $granted = @(Get-GrantedPermissions @(Invoke-SettingsCommand $Serial "dumpsys package $package") $permissions)
    $missing = @($permissions | Where-Object { $granted -cnotcontains $_ })
    if ($missing.Count) { throw "The clean calendar does not have its runtime permissions $($missing -join ', ')." }
    $stock = 'com.google.android.calendar'
    if (@(Invoke-SettingsCommand $Serial "pm list packages -e --user 0 $stock") -ccontains "package:$stock") {
        Invoke-SettingsCommand $Serial "pm disable-user --user 0 $stock" | Out-Null
        Wait-CleanCalendarWrite $Serial
    }
    $handler = @(Invoke-SettingsCommand $Serial 'cmd package resolve-activity --brief --user 0 -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR')
    if (@($handler -cmatch "^$([regex]::Escape($package))/[.A-Za-z0-9_`$]+$").Count -ne 1) {
        throw 'APP_CALENDAR did not resolve to the verified clean calendar.'
    }
    Initialize-CleanAgenda $Serial $package
}

function Get-CleanAgendaControl([string]$Dump, [string]$Package) {
    $frame = [regex]::Match($Dump, '(?s)<hierarchy\b.*?</hierarchy>')
    if (-not $frame.Success) { return [pscustomobject]@{ Kind = 'loading' } }
    [xml]$tree = $frame.Value
    $app = "@package='$Package'"
    $id = "${Package}:id/"
    $button = $tree.SelectNodes("//node[$app and @resource-id='${id}navigation_view']//node[$app and @resource-id='${id}agenda_menu_item' and @clickable='true' and @enabled='true' and descendant-or-self::node[$app and (@text='Agenda' or @content-desc='Agenda')]]")
    $kind = 'agenda'
    if (!$button.Count) {
        if ($tree.SelectSingleNode("//node[$app and @resource-id='${id}agenda_events_list']")) { return [pscustomobject]@{ Kind = 'ready' } }
        $button = $tree.SelectNodes("//node[$app and @resource-id='${id}toolbar']//node[$app and @class='android.widget.ImageButton' and (@content-desc='Navigate up' or @content-desc='Open navigation drawer') and @clickable='true' and @enabled='true']")
        $kind = 'menu'
    }
    if ($button.Count -eq 1 -and $button[0].GetAttribute('bounds') -cmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
        $x = [math]::Floor(([int]$Matches[1] + [int]$Matches[3]) / 2)
        $y = [math]::Floor(([int]$Matches[2] + [int]$Matches[4]) / 2)
        return [pscustomobject]@{ Kind = $kind; Tap = "$x $y" }
    }
    [pscustomobject]@{ Kind = 'unknown' }
}

# AllInOneActivity.onResume opens Android's exact-alarm settings while canScheduleExactAlarms() is false.
# Its default week is a canvas. Select its Agenda through the app so meetings become real accessibility elements.
function Initialize-CleanAgenda([string]$Serial, [string]$Package) {
    $launch = "am start -W -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR -p $Package"
    $read = "cmd appops get --user 0 $Package SCHEDULE_EXACT_ALARM"
    if (-not (@(Invoke-SettingsCommand $Serial $read) -cmatch '^SCHEDULE_EXACT_ALARM: allow\b')) {
        Invoke-SettingsCommand $Serial "cmd appops set --user 0 $Package SCHEDULE_EXACT_ALARM allow" | Out-Null
        if (-not (@(Invoke-SettingsCommand $Serial $read) -cmatch '^SCHEDULE_EXACT_ALARM: allow\b')) {
            throw 'The verified clean calendar does not have exact-alarm access; its agenda was not opened.'
        }
    }
    $sent = @()
    $kind = 'loading'
    $dump = ''
    try {
        if (-not (@(Invoke-SettingsCommand $Serial $launch) -cmatch '^Status: ok$')) { throw 'Could not open the verified calendar.' }
        $deadline = (Get-Date).AddSeconds(60)
        do {
            $front = @(Invoke-SettingsCommand $Serial 'dumpsys activity activities' |
                    Select-String '\btopResumedActivity=ActivityRecord\{\S+ u0 ([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)' | Select-Object -First 1)
            $component = if ($front.Count) { $front[0].Matches[0].Groups[1].Value } else { 'unknown' }
            if ($component.StartsWith("$Package/")) {
                $dump = Read-PickerScreen $Serial
                $control = Get-CleanAgendaControl $dump $Package
                $kind = $control.Kind
                if ($kind -ceq 'ready') { Write-Host 'Clean calendar: agenda list verified.'; return }
                if ($kind -cin 'menu', 'agenda' -and $sent -cnotcontains $kind) {
                    $sent += $kind
                    # A lost acknowledgement must not replay a navigation input.
                    $guard = "dumpsys activity activities | grep -m1 'topResumedActivity=' | grep -Fq ' u0 $Package/' && input tap $($control.Tap) && echo sent"
                    $once = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList '-s', $Serial, 'shell', (Format-TestDeviceCommand $Serial $guard) -TimeoutSeconds 10
                    if (-not $once.Completed -or $once.ExitCode -or $once.Output.Trim() -cne 'sent') { throw 'Agenda navigation was not acknowledged; no retry.' }
                }
            }
            Start-Sleep -Seconds 1
        } while ((Get-Date) -lt $deadline)
        $ids = @(Get-UiClickableIds "$dump" | Where-Object { $_ -cmatch "^$([regex]::Escape($Package)):id/[a-z_0-9]+$" })
        throw "The clean calendar did not show its agenda (activity=$component control=$kind sent=$($sent -join ',') staticIds=$($ids -join ','))."
    } finally { Invoke-SettingsCommand $Serial 'input keyevent KEYCODE_HOME' | Out-Null }
}

# Only public first-run controls: never an editing field's value or a Calendar event.
function Get-CalendarFirstRunEvidence([string]$Dump) {
    $match = [regex]::Match($Dump, '(?s)<hierarchy\b.*?</hierarchy>')
    if (-not $match.Success) { throw 'Calendar returned no complete first-run hierarchy.' }
    [xml]$tree = $match.Value
    $labels = @('Skip', 'Not now', 'Stay signed out', 'Use without an account', 'Continue without an account', 'Got it', 'Done', 'Next', 'Add account')
    foreach ($node in $tree.SelectNodes('//node[@package="com.google.android.calendar" or @package="com.google.android.gms"]')) {
        $label = @(@($node.GetAttribute('text'), $node.GetAttribute('content-desc')) | Where-Object { $labels -icontains $_ })
        if (-not $label.Count) { continue }
        $action = $node.SelectSingleNode('ancestor-or-self::node[@clickable="true"][1]')
        $id = $node.GetAttribute('resource-id')
        $actionId = if ($action) { $action.GetAttribute('resource-id') } else { '' }
        [pscustomobject]@{
            Label = $label[0]
            Id = if ($id -cmatch '^[A-Za-z][A-Za-z0-9_:./-]{0,160}$') { $id } else { 'none' }
            ActionId = if ($actionId -cmatch '^[A-Za-z][A-Za-z0-9_:./-]{0,160}$') { $actionId } else { 'none' }
            Enabled = $node.GetAttribute('enabled') -ceq 'true' -and $action -and $action.GetAttribute('enabled') -ceq 'true'
        }
    }
}

# The step of $ChromeFirstRunSteps whose button a 'uiautomator dump' shows, with the centre of that button as X and Y,
# or nothing when the dump shows none of them.
function Get-ChromeFirstRunTap([string]$Dump) {
    $nodes = @(Get-PickerNode -Dump $Dump)
    foreach ($step in $ChromeFirstRunSteps) {
        $node = $nodes | Where-Object { $_.Id -ceq $step.Id -and $step.Labels -contains $_.Text } | Select-Object -First 1
        if ($node -and $node.Bounds -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
            return [pscustomobject]@{
                Name = $step.Name
                X = [int][math]::Floor(([int]$Matches[1] + [int]$Matches[3]) / 2)
                Y = [int][math]::Floor(([int]$Matches[2] + [int]$Matches[4]) / 2)
            }
        }
    }
}

# The ids of the nodes of a 'uiautomator dump' that a tap can reach, for the message of a screen that this script does
# not know: ids only, never a text.
function Get-UiClickableIds([string]$Dump) {
    @([regex]::Matches($Dump, '<node [^>]*>') | Where-Object { $_.Value -match 'clickable="true"' } | ForEach-Object {
            if ($_.Value -match 'resource-id="([^"]+)"') { $Matches[1] }
        } | Select-Object -Unique)
}

# What 'dumpsys activity activities' shows in front: 'first run' while Chrome's first-run screens, or Android's question
# for Chrome's notifications, are in front, 'chrome' when Chrome shows a page, and 'other' for anything else. Android's
# question (GrantPermissionsActivity) is Chrome's only when it is in Chrome's task, whose affinity is Chrome's package
# ('Task{... #<task> ... A=<uid>:com.android.chrome'), because the app that asks opens it in its own task; another app's
# question is no step of Chrome's first run.
function Get-ChromeFront([string[]]$Activities) {
    $front = "$(@($Activities | Where-Object { $_ -match '\btopResumedActivity=' }) | Select-Object -First 1)"
    $chrome = [regex]::Escape($ChromePackage)
    if ($front -match "$chrome/\S*FirstRunActivity") { return 'first run' }
    if ($front -match 'permissioncontroller/\S*GrantPermissionsActivity\b.*\bt(\d+)\}') {
        $task = $Matches[1]
        if (@($Activities | Where-Object { $_ -match "\bTask\{\S+ #$task\b.*\bA=\d+:$chrome(\s|\})" }).Count -gt 0) { return 'first run' }
        return 'other'
    }
    if ($front -match "\b$chrome/") { return 'chrome' }
    'other'
}

# What $Serial shows in front now (Get-ChromeFront).
function Read-ChromeFront([string]$Serial) {
    Get-ChromeFront -Activities @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys activity activities')
}

# Waits until $Serial shows a page of Chrome or its first-run screens, at most $ChromeFirstRunScreenSeconds, and returns
# what is in front then (Get-ChromeFront). Android asks for Chrome's notifications a moment after Chrome shows its page,
# so a page counts only when it is still in front $ChromeSettleSeconds later.
function Wait-ChromeFront([string]$Serial) {
    $deadline = (Get-Date).AddSeconds($ChromeFirstRunScreenSeconds)
    do {
        $front = Read-ChromeFront -Serial $Serial
        if ($front -eq 'chrome') {
            Start-Sleep -Seconds $ChromeSettleSeconds
            $front = Read-ChromeFront -Serial $Serial
        }
        if ($front -ne 'other') { return $front }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    $front
}

# Starts Chrome on $Serial and returns what it shows (Wait-ChromeFront). It does not wait for the start with 'am start
# -W', which on 8 December 2026 did not return while Chrome's launcher activity stayed hidden after a stop in its first
# run; Wait-ChromeFront bounds the wait instead.
function Start-ChromeMain([string]$Serial) {
    # This setup activity must finish, not remain in the task's history, when Home takes over.
    Invoke-SettingsCommand -Serial $Serial -Command "am start --activity-no-history -n $ChromeMain" | Out-Null
    Wait-ChromeFront -Serial $Serial
}

# As in CustomTabSignInTest.endChrome, let Android finish tearing down Chrome before stopping its GPU process.
function Stop-Chrome([string]$Serial) {
    $launch = @(Invoke-SettingsCommand -Serial $Serial -Command 'am start -W -a android.intent.action.MAIN -c android.intent.category.HOME')
    if (-not ($launch -match '^Status:\s*ok\s*$')) { throw "Home did not finish starting on $Serial; Chrome was not stopped." }
    $deadline = (Get-Date).AddSeconds($ChromeFirstRunScreenSeconds)
    $package = [regex]::Escape($ChromePackage)
    do {
        $activities = (Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys activity activities') -join "`n"
        if ($activities -notmatch '\btopResumedActivity=ActivityRecord\{') { throw "Could not read the resumed activity on $Serial; Chrome was not stopped." }
        $dump = (Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys window windows') -join "`n"
        $windows = @($dump -split '(?m)^\s*Window #\d+ Window\{' | Select-Object -Skip 1)
        if (-not $windows -or $dump -notmatch '\bmHasSurface=(true|false)\b' -or $dump -notmatch '\bmOwnerUid=\d+\b') {
            throw "Could not read the windows on $Serial; Chrome was not stopped."
        }
        if ($activities -notmatch "\bActivityRecord\{[^\r\n}]*\s$package/" -and
            -not ($windows -match "(?:^\S+\s+u\d+\s+$package/|\bpackage=$package(?=\s|$))")) {
            Invoke-SettingsCommand -Serial $Serial -Command "am force-stop $ChromePackage" | Out-Null
            return
        }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw "Chrome still has an activity or window on $Serial after Home started; it was not stopped."
}

# The step of the first run that $Serial shows in front, $Front as Wait-ChromeFront read it: the step whose button its
# screen shows (Get-ChromeFirstRunTap), or nothing when Chrome shows a page without one, as after its first run. Chrome
# asks about its notifications on its first page, so a page is read too. Waits at most $ChromeFirstRunScreenSeconds for
# a first-run screen to show a button that it knows, and throws, with the ids of the screen's buttons, when it shows none,
# or when neither Chrome nor its first run is in front.
function Get-ChromeFirstRunStep([string]$Serial, [string]$Front) {
    if ($Front -eq 'other') {
        $activities = @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys activity activities')
        $component = 'none'
        foreach ($line in $activities) {
            if ($line -match '\btopResumedActivity=ActivityRecord\{\S+ u\d+ ([\w.]+/[\w.$]+)\s') {
                $component = $Matches[1]
                break
            }
        }
        throw "Chrome on $Serial showed neither a page nor its first-run screens within $ChromeFirstRunScreenSeconds s; front=$component."
    }
    $deadline = (Get-Date).AddSeconds($ChromeFirstRunScreenSeconds)
    do {
        $dump = Read-PickerScreen -Serial $Serial
        $tap = Get-ChromeFirstRunTap -Dump $dump
        if ($tap -or $Front -eq 'chrome') { return $tap }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    throw ("Chrome's first run on $Serial shows a screen that this script does not know (its buttons: " +
        "$((Get-UiClickableIds -Dump $dump) -join ', ')); add its step to scripts\lib\CleanAvdApps.ps1's `$ChromeFirstRunSteps, signed out.")
}

# Whether Chrome's first run is finished on $Serial: 'finished' when Chrome starts with a page that asks nothing of its
# first run, 'not finished' when it shows a step of it (Get-ChromeFirstRunStep), which throws for a screen that it does
# not know. Chrome is stopped afterwards.
function Get-ChromeFirstRunState([string]$Serial) {
    try {
        $step = Get-ChromeFirstRunStep -Serial $Serial -Front (Start-ChromeMain -Serial $Serial)
    } finally {
        Stop-Chrome -Serial $Serial
    }
    if ($step) { 'not finished' } else { 'finished' }
}

# Finishes Chrome's first run on $Serial, signed out: starts Chrome, and while it shows a step of the first run
# (Get-ChromeFirstRunStep), taps that step's button, at most $ChromeFirstRunMaxTaps times, until Chrome shows a page that
# asks nothing. Returns the names of the steps that it tapped, none when the first run was finished already. Throws when
# a screen is one that it does not know, and when the first run is still not finished after the taps. Chrome is stopped
# afterwards.
function Complete-ChromeFirstRun([string]$Serial) {
    $tapped = [System.Collections.Generic.List[string]]::new()
    try {
        $front = Start-ChromeMain -Serial $Serial
        while ($tap = Get-ChromeFirstRunStep -Serial $Serial -Front $front) {
            if ($tapped.Count -ge $ChromeFirstRunMaxTaps) { throw "Chrome's first run on $Serial was not finished after $ChromeFirstRunMaxTaps taps ($($tapped -join ', '))." }
            Invoke-SettingsCommand -Serial $Serial -Command "input tap $($tap.X) $($tap.Y)" | Out-Null
            $tapped.Add($tap.Name)
            $front = Wait-ChromeFront -Serial $Serial
        }
    } finally {
        Stop-Chrome -Serial $Serial
    }
    @($tapped)
}
# Sets up the apps of the clean test AVD $AvdName as on the owner's AVD apart from his account: finishes Chrome's first
# run, signed out, where it is not finished (Complete-ChromeFirstRun), says whether it was, and then checks it
# (Get-ChromeFirstRunState), which fails the setup when the first run is still not finished. It works inside the AVD's
# lock in $LockFolder, the main worktree's .superpowers\sdd (Enter-AvdLock in scripts\lib\Session.ps1), as the other
# device scripts do: it takes the lock and gives it back afterwards, and refuses, touching nothing, while another task
# holds it; with -LockHeld the caller holds it, which it checks. Without that folder, as in a clone without the
# controller's files, no task shares the AVD: it takes no lock, and warns so. It starts the AVD when it does not run
# (Start-KestrelEmulator) and closes it again afterwards (Stop-KestrelEmulator); one that runs stays running. It checks
# before and after that the AVD is clean (Assert-CleanAvd, Get-CleanAvdRefusal), and signs nothing in. Throws for an AVD
# that is not a clean test AVD, and when a step fails.
function Initialize-CleanAvdApps([string]$AvdName, [string]$LockFolder, [switch]$LockHeld) {
    $avd = Get-SharedTestAvd -Name $AvdName
    if (-not $avd -or $avd.Role -cne 'clean') { throw "$AvdName is not a clean test AVD, so its apps are not set up by a script." }
    $locking = $LockFolder -and (Test-Path -LiteralPath $LockFolder)
    if (-not $locking) {
        Write-Warning "There is no lock folder $LockFolder, so no lock of $AvdName was taken; on this computer no task shares the AVD with the controller's locks."
    }
    $taken = $false
    if ($locking) {
        if ($LockHeld) {
            if (-not (Test-AvdLockHeld -AvdName $AvdName -Folder $LockFolder)) {
                throw "-LockHeld says that the caller holds the lock of $AvdName, but neither $(Format-AvdLockNames $AvdName) exists."
            }
        } elseif (Enter-AvdLock -AvdName $AvdName -Folder $LockFolder -Owner 'create-avd.ps1') {
            $taken = $true
        } else {
            throw ("Another task holds the lock of $AvdName ($(Format-AvdLockNames $AvdName)), so its apps were not set up. Wait until it is free, " +
                'or, when you hold it, run scripts\create-avd.ps1 again with -LockHeld.')
        }
    }
    try {
        $serial = Find-EmulatorSerial $AvdName
        $started = -not $serial
        if ($started) { $serial = Start-KestrelEmulator -AvdName $AvdName -Window $false }
        $setupFailure = $null
        try {
            Assert-TestDevice -Serial $serial -Needs clean
            if ((Get-AcceptedTestAvd -Serial $serial).Name -cne $AvdName) { throw "$serial is not $AvdName." }
            Assert-CleanAvd -Serial $serial
            $tapped = @(Complete-ChromeFirstRun -Serial $serial)
            if ($tapped.Count -gt 0) {
                Write-Host "Chrome's first run on $AvdName was not finished; it was finished signed out ($($tapped -join ', '))."
            } else {
                Write-Host "Chrome's first run on $AvdName was finished already."
            }
            if ((Get-ChromeFirstRunState -Serial $serial) -cne 'finished') {
                throw "Chrome's first run on $AvdName is still not finished after the steps: $(if ($tapped) { $tapped -join ', ' } else { 'none' })."
            }
            Initialize-CleanCalendar -Serial $serial
            $refusal = Get-CleanAvdRefusal -Serial $serial -When 'after its apps were set up'
            if ($refusal) { throw $refusal }
        } catch {
            $setupFailure = $_
            throw
        } finally {
            if ($started) {
                $unclosed = Stop-KestrelEmulator -Serial $serial
                if ($unclosed) {
                    if (-not $setupFailure) { throw "$AvdName was not closed: $unclosed" }
                    Write-Warning "$AvdName was not closed: $unclosed"
                }
            }
        }
    } finally {
        if ($taken) { Exit-AvdLock -AvdName $AvdName -Folder $LockFolder }
    }
}
