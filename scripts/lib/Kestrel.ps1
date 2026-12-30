# Shared helpers for Kestrel's scripts. Dot-source this file; it changes only the current process. It loads the
# watchdog of long device runs (Watchdog.ps1), whose notices its emulator restart gives, the registry of the test AVDs
# (TestAvds.ps1), and the check of this computer's room for a second emulator with the lock of the emulator starts
# (EmulatorCapacity.ps1), under which every emulator start runs (Start-EmulatorProcess).
. "$PSScriptRoot\Watchdog.ps1"
. "$PSScriptRoot\TestAvds.ps1"
. "$PSScriptRoot\EmulatorCapacity.ps1"
. "$PSScriptRoot/Host.ps1"
if ($MyInvocation.ScriptName) {
    $entry = [IO.Path]::GetFileName($MyInvocation.ScriptName)
    if ((Get-ShortDeviceScripts).ContainsKey($entry)) { Assert-DeviceHost -Operation "scripts/$entry" }
}

# Points this process at the Android SDK (Get-KestrelToolchain in scripts\lib\Host.ps1). It leaves JAVA_HOME alone: a
# script that runs a tool of a JDK, or one of the SDK's tools that run on Java, calls Use-KestrelJdk
# (scripts\lib\Repository.ps1) for the build's one JDK.
function Use-KestrelToolchain {
    $toolchain = Get-KestrelToolchain
    $env:ANDROID_HOME = $toolchain.AndroidHome
    # Newer emulator versions may ignore the legacy ANDROID_SDK_HOME variable, so point them at the AVDs directly.
    if (-not $env:ANDROID_AVD_HOME) { $env:ANDROID_AVD_HOME = Get-AvdHome }
}

function Get-AvdHome {
    if ($env:ANDROID_AVD_HOME) { return $env:ANDROID_AVD_HOME }
    if ($env:ANDROID_EMULATOR_HOME) { return (Join-Path $env:ANDROID_EMULATOR_HOME 'avd') }
    if ($env:ANDROID_USER_HOME) { return (Join-Path $env:ANDROID_USER_HOME 'avd') }
    if ($env:ANDROID_SDK_HOME) { return (Join-Path $env:ANDROID_SDK_HOME '.android/avd') }
    return (Join-Path (Get-HostHome) '.android/avd')
}

function Get-Adb {
    return (Join-Path $env:ANDROID_HOME "platform-tools/$(Get-HostProgramName 'adb')")
}

# The serials that Assert-TestDevice accepted, each with the device property and the pattern that the device matched.
# A script dot-sources this file in its own scope, so each script has its own table.
$KestrelTestDevices = @{}

# Returns a command for the device's shell that runs the command only if the device still matches what Assert-TestDevice
# accepted for the serial, checked in the same shell, and that prints 'kestrel-refused' otherwise. Another device can
# take the serial of an emulator that ended, so the check and the command must not be two calls of adb. The 'case' keeps
# a command that contains '||' from running after a failed check. It has no double quotes, which Windows PowerShell 5.1
# would not pass on to adb; the word after 'case' is not split, also when the property is empty.
function Format-TestDeviceCommand([string]$Serial, [string]$Command) {
    $device = if ($KestrelTestDevices) { $KestrelTestDevices[$Serial] }
    if (-not $device) { throw "Run Assert-TestDevice -Serial $Serial before a command on that device." }
    "case `$(getprop $($device.Property)) in $($device.Pattern)) $Command;; *) echo kestrel-refused;; esac"
}

# Runs a settings command on a device and returns the lines that it printed. The device prints a marker only after a
# command that worked, which tells an empty answer from a failed command. It prints a line break before the marker, so
# that the marker has a line of its own also after an answer that ends without one, as One UI's 'dumpsys accessibility'
# does (A71 session of sub-project 2, item 3); after an answer that ends with a line break, that line break leaves an
# empty line, which is dropped. A busy device, or one whose system is still starting, sometimes fails the command, so it
# is repeated before it fails for good with the device's last complaint. The command runs only on the device that
# Assert-TestDevice accepted for the serial, and throws at once on another one.
function Invoke-SettingsCommand([string]$Serial, [string]$Command, [switch]$Once) {
    $adb = Get-Adb
    $guarded = Format-TestDeviceCommand -Serial $Serial -Command "$Command && echo && echo kestrel-end"
    # Keeps adb's error lines as part of the answer, so that they neither stop the script nor fill the console.
    $ErrorActionPreference = 'Continue'
    $complaint = ''
    foreach ($try in 1..3) {
        if ($Once -and $try -gt 1) { break }
        if ($try -gt 1) { Start-Sleep -Seconds 2 }
        $answer = @(& $adb -s $Serial shell $guarded 2>&1)
        $errors = @($answer | Where-Object { $_ -is [System.Management.Automation.ErrorRecord] })
        $lines = @($answer | Where-Object { $_ -isnot [System.Management.Automation.ErrorRecord] } | ForEach-Object { "$_".TrimEnd("`r") })
        if ($lines.Count -gt 0 -and $lines[-1].Trim() -eq 'kestrel-end') {
            $count = $lines.Count - 1
            if ($count -gt 0 -and $lines[$count - 1] -eq '') { $count-- }
            return $lines | Select-Object -First $count
        }
        if ($lines.Count -gt 0 -and $lines[-1].Trim() -eq 'kestrel-refused') {
            throw "Refusing to run '$Command' on ${Serial}: it is no longer the test device that Assert-TestDevice accepted."
        }
        $complaint = (@($errors | ForEach-Object { "$_".Trim() } | Where-Object { $_ }) -join ' ')
    }
    if ($complaint) { throw "Could not run '$Command' on ${Serial}: $complaint" }
    throw "Could not run '$Command' on $Serial."
}

# Reads a secure setting of a device. Android answers 'null' for a setting that is not set, and a setting can also hold
# an empty value.
function Get-SecureSetting([string]$Serial, [string]$Name) {
    (Invoke-SettingsCommand -Serial $Serial -Command "settings get secure $Name") -join "`n"
}

# The device shell's command that gives the secure setting the value that Get-SecureSetting read, deleting it for 'null'.
function Format-SecureSettingCommand([string]$Name, [string]$Value) {
    # A single quote would end the device shell's quoting, so it becomes '\''.
    if ($Value -eq 'null') { "settings delete secure $Name" } else { "settings put secure $Name '$($Value -replace "'", "'\''")'" }
}

# A command that runs the device shell's command on the device when it is pasted into PowerShell.
function Format-PasteCommand([string]$Serial, [string]$Command) {
    $literal = { param($text) "'" + ($text -replace "'", "''") + "'" }
    "& $(& $literal (Get-Adb)) -s $Serial shell $(& $literal $Command)"
}

# Puts back a secure setting that Get-SecureSetting read, deleting it for 'null', and returns whether the device took it.
# When it did not, it warns with a command that puts the setting back when it is pasted into PowerShell.
function Set-SecureSetting([string]$Serial, [string]$Name, [string]$Value) {
    $command = Format-SecureSettingCommand -Name $Name -Value $Value
    $reason = ''
    $now = try {
        Invoke-SettingsCommand -Serial $Serial -Command $command | Out-Null
        Get-SecureSetting -Serial $Serial -Name $Name
    } catch {
        $reason = " ($($_.Exception.Message))"
        $null
    }
    if ($now -ceq $Value) { return $true }
    Write-Warning "Could not put back the setting $Name of $Serial$reason. Run: $(Format-PasteCommand -Serial $Serial -Command $command)"
    $false
}

# Puts back the list of Quick Settings tiles that Get-SecureSetting read from sysui_qs_tiles, and returns whether the
# device took it. On Android 17 (observed), SystemUI keeps the list itself and writes it back a moment after another write
# to the setting, so the list goes through SystemUI's 'cmd statusbar set-tiles', after which SystemUI writes the setting.
# When that command fails, or the setting does not show the list within 5 s, the list goes to the setting, which a
# SystemUI that does not keep the list follows. 'null' and an empty value, which set-tiles cannot take, go to the setting
# only. When the list does not come back, it warns with a command that puts it back when it is pasted into PowerShell.
function Set-QuickSettingsTiles([string]$Serial, [string]$Value) {
    $name = 'sysui_qs_tiles'
    if ($Value -in 'null', '') { return (Set-SecureSetting -Serial $Serial -Name $name -Value $Value) }
    # A single quote would end the device shell's quoting, so it becomes '\''.
    $list = "'$($Value -replace "'", "'\''")'"
    $command = "cmd statusbar set-tiles $list"
    $reason = 'SystemUI did not write the list within 5 s'
    try {
        Invoke-SettingsCommand -Serial $Serial -Command $command | Out-Null
        foreach ($try in 1..10) {
            Start-Sleep -Milliseconds 500
            if ((Get-SecureSetting -Serial $Serial -Name $name) -ceq $Value) { return $true }
        }
    } catch {
        $reason = $_.Exception.Message
    }
    try {
        Invoke-SettingsCommand -Serial $Serial -Command "settings put secure $name $list" | Out-Null
        # A SystemUI that keeps the list writes it back over the setting a moment later.
        Start-Sleep -Seconds 1
        if ((Get-SecureSetting -Serial $Serial -Name $name) -ceq $Value) { return $true }
    } catch {
        $reason = "$reason; $($_.Exception.Message)"
    }
    $literal = { param($text) "'" + ($text -replace "'", "''") + "'" }
    Write-Warning "Could not put back the Quick Settings tiles of $Serial ($reason). Run: & $(& $literal (Get-Adb)) -s $Serial shell $(& $literal $command)"
    $false
}

# Reads the secure settings that belong to accessibility, and returns their names and values. They include the list of
# enabled services and the accessibility switch. They include the shortcuts that start a service, which Android clears
# for a service that it turns off. They also include the touch-and-hold delay (long_press_timeout), which GestureTest
# changes, and which Android's Settings shows under Accessibility.
function Get-AccessibilitySettings([string]$Serial) {
    $settings = [ordered]@{}
    foreach ($line in (Invoke-SettingsCommand -Serial $Serial -Command 'settings list secure')) {
        $name, $value = $line -split '=', 2
        if ($null -ne $value -and $name -match 'accessibility|touch_exploration|^long_press_timeout$') { $settings[$name] = $value }
    }
    $settings
}

# Puts back the settings that Get-AccessibilitySettings read, and deletes those that were not there. The list of enabled
# services goes first, so that the shortcuts point to services that are on again. When that list holds Kestrel's
# service, it goes back through Connect-AccessibilityService, which also binds Kestrel's service again after a stop or a
# crash of Kestrel, when the list itself may be unchanged. Android changes other settings itself while it applies the
# list: it clears the shortcut and button targets of a service that it unbinds, and it writes accessibility_enabled. So
# the other settings are read again after the list, and compared with that read. Returns whether everything is back.
function Restore-AccessibilitySettings([string]$Serial, $Saved) {
    $warnUnread = {
        param($Reason)
        $before = @($Saved.Keys | ForEach-Object { "$_=$($Saved[$_])" }) -join "`n"
        Write-Warning "Could not read the accessibility settings of $Serial ($Reason), so they were not put back. Before, they were:`n$before"
    }
    $list = 'enabled_accessibility_services'
    try { $now = Get-AccessibilitySettings -Serial $Serial } catch { & $warnUnread $_.Exception.Message; return $false }
    $back = $true
    $value = if ($Saved.Contains($list)) { $Saved[$list] } else { 'null' }
    $current = if ($now.Contains($list)) { $now[$list] } else { 'null' }
    if (Test-ServiceListed -Services $value -Component $KestrelAccessibilityService) {
        if (-not (Connect-AccessibilityService -Serial $Serial -Services $value)) { $back = $false }
    } elseif ($value -cne $current) {
        # When Kestrel runs now, Android unbinds it a moment after the list, and only then clears its targets, which the
        # read below must see.
        $running = Get-AccessibilityServiceState -Serial $Serial
        if (-not (Set-SecureSetting -Serial $Serial -Name $list -Value $value)) { $back = $false }
        elseif ($running -and -not (Test-ServiceOff $running)) {
            $wait = Wait-AccessibilityServiceState -Serial $Serial -Component $KestrelAccessibilityService -Until { param($State) Test-ServiceOff $State } -TimeoutSeconds 30
            if (-not $wait.Reached) {
                Write-Warning "Android did not turn $KestrelAccessibilityService off on $Serial within 30 s ($(Format-ServiceState $wait.State)), so the settings that it changes then may not be back."
                $back = $false
            }
        }
    }
    try { $now = Get-AccessibilitySettings -Serial $Serial } catch { & $warnUnread $_.Exception.Message; return $false }
    $names = @('accessibility_enabled') + @(@($Saved.Keys) + @($now.Keys) | Sort-Object -Unique) | Where-Object { $_ -ne $list }
    foreach ($name in ($names | Select-Object -Unique)) {
        $value = if ($Saved.Contains($name)) { $Saved[$name] } else { 'null' }
        $current = if ($now.Contains($name)) { $now[$name] } else { 'null' }
        if ($value -cne $current -and -not (Set-SecureSetting -Serial $Serial -Name $name -Value $value)) { $back = $false }
    }
    $back
}

# Saves the accessibility settings that Get-AccessibilitySettings reads into the file $Path, as a JSON object of their
# names and values, for a program that is not PowerShell: :tools:eval saves and puts them back through
# scripts\accessibility-settings.ps1, so that this file's two functions stay their one rule (plan 8C). Returns nothing.
function Save-AccessibilitySettingsFile([string]$Serial, [string]$Path) {
    $settings = Get-AccessibilitySettings -Serial $Serial
    $json = if ($settings.Count -eq 0) { '{}' } else { ConvertTo-Json -InputObject $settings -Compress }
    [IO.File]::WriteAllText($Path, $json, (New-Object Text.UTF8Encoding $false))
}

# The settings that Save-AccessibilitySettingsFile wrote to $Path, in their order, as Restore-AccessibilitySettings takes them.
function Read-AccessibilitySettingsFile([string]$Path) {
    $settings = [ordered]@{}
    $read = [IO.File]::ReadAllText($Path) | ConvertFrom-Json
    foreach ($property in $read.PSObject.Properties) { $settings[$property.Name] = [string]$property.Value }
    $settings
}

# The device shell's filter for the answer of 'dumpsys accessibility' that succeeds when the accessibility manager lists
# the component as enabled, binding or crashed. It reads only those lines, because the lines of the shortcut targets
# name the component in the same form.
function Format-ServiceListedFilter([string]$Component) {
    "grep -E '^ *(Enabled|Binding|Crashed) services:' | grep -qF '{$Component}'"
}

# The commands for the device's shell that put back the accessibility settings that Get-AccessibilitySettings read, for a
# warning that the owner pastes when a script could not put them back itself. As Restore-AccessibilitySettings does, they
# put back the list of services first. When that list holds Kestrel's service, they first take the service out of the
# list and wait up to 30 s until 'dumpsys accessibility' names it no more, so that the list's return binds it also when
# a stop or a crash of Kestrel left it crashed (Connect-AccessibilityService); the settings after the list, which include
# the shortcut and button targets that Android clears for a service that it unbinds, then go back too. A setting in
# $Delete that was not there before is deleted. Returns the commands in their order.
function Get-AccessibilityRestoreCommands($Saved, [string[]]$Delete = @('enabled_accessibility_services', 'accessibility_enabled')) {
    $list = 'enabled_accessibility_services'
    foreach ($name in (@($list, 'accessibility_enabled') + @($Delete) + @($Saved.Keys) | Select-Object -Unique)) {
        $value = if ($Saved.Contains($name)) { "$($Saved[$name])" } else { 'null' }
        if ($name -eq $list -and (Test-ServiceListed -Services $value -Component $KestrelAccessibilityService)) {
            $others = (Get-OtherAccessibilityServices -Services $value) -join ':'
            Format-SecureSettingCommand -Name $list -Value $(if ($others) { $others } else { 'null' })
            "i=0; while [ `$i -lt 30 ] && dumpsys accessibility | $(Format-ServiceListedFilter $KestrelAccessibilityService); do sleep 1; i=`$((i+1)); done"
        }
        if ($value -ne 'null' -or $name -in $Delete) { Format-SecureSettingCommand -Name $name -Value $value }
    }
}
$KestrelAccessibilityService = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'

# A component's full name 'pkg/pkg.Cls'. Android reads each service of enabled_accessibility_services with
# ComponentName.unflattenFromString, which also takes the short form 'pkg/.Cls', so every comparison of components goes
# through this.
function ConvertTo-FullComponentName([string]$Component) {
    if ($Component -match '^([^/]+)/(\..+)$') { "$($Matches[1])/$($Matches[1])$($Matches[2])" } else { $Component }
}

# Whether the value of the setting enabled_accessibility_services ('null', empty, or components separated by ':') lists
# the component, in either of its forms.
function Test-ServiceListed([string]$Services, [string]$Component) {
    @("$Services" -split ':' | ForEach-Object { ConvertTo-FullComponentName $_ }) -ccontains (ConvertTo-FullComponentName $Component)
}

# The state of an accessibility service in the answer of 'dumpsys accessibility': whether Android's accessibility
# manager has it enabled, is binding it, or holds it as crashed. AOSP's AccessibilityUserState.dump prints a block
# 'User state[' for each user, which starts with 'attributes:{id=<user>, ...' and has the lines 'Enabled services:{...}',
# 'Binding services:{...}' and 'Crashed services:{...}', each with every component's full name in braces. Only the block of
# the user that the line 'currentUserId=<user>' names counts, or the first block when that line is missing. Returns $null
# when the answer has no such block, so that an answer that could not be read never counts as a service that is off.
# 'Bound services:{...}' names only the services' labels, so Test-ServiceRecordBound tells whether the service is bound.
# The device tests' reader, ManagedService in app\src\debug, and AndroidWorld's platform gate, service_state in
# tools\androidworld, follow the same rule, and all three are tested with the same sample dumps
# (app\src\testDebug\resources\accessibility-dumps).
function ConvertFrom-AccessibilityDump([string[]]$Dump, [string]$Component) {
    $current = $null
    foreach ($line in $Dump) { if ($line -match '^\s*currentUserId=(\d+)\s*$') { $current = $Matches[1]; break } }
    $blocks = [Collections.Generic.List[object]]::new()
    foreach ($line in $Dump) {
        if ($line -match '^\s*User state\[') { $blocks.Add([Collections.Generic.List[string]]::new()) }
        elseif ($blocks.Count -gt 0) { $blocks[$blocks.Count - 1].Add($line.Trim()) }
    }
    $block = $null
    foreach ($candidate in $blocks) {
        if ($null -eq $current -or ($candidate.Count -gt 0 -and $candidate[0] -match "^attributes:\{id=$current,")) { $block = $candidate; break }
    }
    if ($null -eq $block) { return $null }
    $listed = { param($Name) @($block | Where-Object { $_.StartsWith("$Name services:{") -and $_.Contains("{$Component}") }).Count -gt 0 }
    [pscustomobject]@{ Enabled = & $listed 'Enabled'; Binding = & $listed 'Binding'; Crashed = & $listed 'Crashed' }
}

# Whether the answer of 'dumpsys activity services <component>' shows the service running in a process, which for an
# accessibility service means that Android's accessibility manager has bound it.
function Test-ServiceRecordBound([string[]]$Dump) {
    @($Dump | Where-Object { $_ -match '\bapp=ProcessRecord\{' }).Count -gt 0
}

# The state of an accessibility service on the device (ConvertFrom-AccessibilityDump, and whether it is bound), or $null
# when the device's answers could not be read.
function Get-AccessibilityServiceState([string]$Serial, [string]$Component = $KestrelAccessibilityService) {
    try {
        $state = ConvertFrom-AccessibilityDump -Dump @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys accessibility') -Component $Component
        if (-not $state) { return $null }
        $bound = Test-ServiceRecordBound @(Invoke-SettingsCommand -Serial $Serial -Command "dumpsys activity services $Component")
        $state | Add-Member -NotePropertyName Bound -NotePropertyValue $bound -PassThru
    } catch {
        $null
    }
}

# Whether the state shows an accessibility service that is off in every list of the accessibility manager and unbound.
function Test-ServiceOff($State) { $State -and -not ($State.Enabled -or $State.Binding -or $State.Crashed -or $State.Bound) }

# Whether the state shows an accessibility service that is enabled and bound, and that the manager neither still binds
# nor holds as crashed.
function Test-ServiceConnected($State) { $State -and $State.Enabled -and $State.Bound -and -not ($State.Binding -or $State.Crashed) }

function Format-ServiceState($State) {
    if (-not $State) { return 'its state could not be read' }
    "enabled=$($State.Enabled) binding=$($State.Binding) crashed=$($State.Crashed) bound=$($State.Bound)"
}

# The API level of the device's Android (ro.build.version.sdk), or $null when it could not be read.
function Get-DeviceSdk([string]$Serial) {
    try { [int]"$(Invoke-SettingsCommand -Serial $Serial -Command 'getprop ro.build.version.sdk')".Trim() } catch { $null }
}

# Android 14 (API 34) and later drop a service that is no longer enabled from the accessibility manager's binding set
# (AOSP's AccessibilityUserState.removeDisabledServicesFromTemporaryStatesLocked). Android 13's settings observer runs
# updateCrashedServicesIfNeededLocked instead, which drops it only from the crashed set, so there a binding ends only
# when the bind finishes (AccessibilityServiceConnection.initializeService), the package is updated, removed or force
# stopped, or the user changes; no write of the list ends it.
$OffEndsBindingSdk = 34

# Reads the accessibility service's state once a second until $Until accepts it or $TimeoutSeconds have passed, and
# returns the last state with whether $Until accepted it.
function Wait-AccessibilityServiceState([string]$Serial, [string]$Component, [scriptblock]$Until, [int]$TimeoutSeconds) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $state = Get-AccessibilityServiceState -Serial $Serial -Component $Component
        if (& $Until $state) { return [pscustomobject]@{ Reached = $true; State = $state } }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    [pscustomobject]@{ Reached = $false; State = $state }
}

# Reads the list of enabled accessibility services. Returns $null after a warning when the device does not answer, so
# that the callers report a failure instead of throwing in the middle of a restore.
function Read-ServiceList([string]$Serial, [string]$Then) {
    try {
        Get-SecureSetting -Serial $Serial -Name enabled_accessibility_services
    } catch {
        Write-Warning "Could not read the accessibility services of $Serial ($($_.Exception.Message)), so $Then"
        $null
    }
}

# Whether two values of enabled_accessibility_services name the same services. Android's accessibility manager reads
# the list as a set, so a change of order alone is no change for it.
function Test-SameServiceSet([string]$A, [string]$B) {
    $set = { param($Value) @("$Value" -split ':' | Where-Object { $_ -and $_ -ne 'null' } | ForEach-Object { ConvertTo-FullComponentName $_ } | Sort-Object -Unique -CaseSensitive) -join ':' }
    (& $set $A) -ceq (& $set $B)
}

# The explanation for a service that Android still binds after an off on Android 13 ($OffEndsBindingSdk).
function Format-BindingNote([int]$Sdk) {
    "Android $Sdk ends a binding only when the bind finishes, or when the app is updated or force stopped; turning the service off does not end it."
}

# Takes the component out of the list of enabled accessibility services, keeping every other service, and waits up to
# $TimeoutSeconds until Android's accessibility manager has applied that: it lists the component neither as enabled,
# binding nor crashed, and the service is unbound. The manager's settings observer drops a service that is no longer
# enabled from its crashed set, and from Android 14 on also from its binding set ($OffEndsBindingSdk); on Android 13 a
# binding ends only when the bind finishes, and the warning says so. Android also clears the shortcut and button targets
# of a service that it unbinds (AOSP's removeShortcutTargetForUnboundServiceLocked), which Restore-AccessibilitySettings
# puts back. Returns whether the service is off; otherwise it warns with the state.
function Disconnect-AccessibilityService([string]$Serial, [string]$Component = $KestrelAccessibilityService, [int]$TimeoutSeconds = 30) {
    $services = Read-ServiceList -Serial $Serial -Then "$Component was not turned off."
    if ($null -eq $services) { return $false }
    $others = (Get-OtherAccessibilityServices -Services $services -Component $Component) -join ':'
    $without = if ($others) { $others } else { 'null' }
    if ($services -cne $without -and -not (Set-SecureSetting -Serial $Serial -Name enabled_accessibility_services -Value $without)) { return $false }
    $wait = Wait-AccessibilityServiceState -Serial $Serial -Component $Component -Until { param($State) Test-ServiceOff $State } -TimeoutSeconds $TimeoutSeconds
    if (-not $wait.Reached) {
        $sdk = Get-DeviceSdk -Serial $Serial
        $note = if ($wait.State -and $wait.State.Binding -and $sdk -and $sdk -lt $OffEndsBindingSdk) { " $(Format-BindingNote $sdk)" } else { '' }
        Write-Warning "Android did not turn $Component off on $Serial within $TimeoutSeconds s ($(Format-ServiceState $wait.State)).$note"
    }
    $wait.Reached
}

# Puts the list of enabled accessibility services to $Services, which lists the component, and makes sure that Android
# has bound the component then. Android's accessibility manager binds an enabled service only when the set of enabled
# services changes, and never a service that it holds as crashed or binding (AOSP's
# AccessibilityManagerService.updateServicesLocked). A stop of the app, such as the Stop of Android's "Active apps"
# ('cmd activity stop-app'), or a crash, leaves its service crashed while the list still names it, and writing the same
# list again changes nothing. So the service goes off first (Disconnect-AccessibilityService) only when Android holds it
# as crashed or binding, or when the list already names it and Android does not run it; an off of a bound service would
# make Android clear its shortcut and button targets, and a bound service stays bound when the list changes around it.
# On Android 13 a binding does not end with an off ($OffEndsBindingSdk), so there the function waits for the bind
# instead. Then the list goes back, also when the off did not apply, and the function waits up to $TimeoutSeconds until
# the service is bound. Returns whether it is bound with the list as $Services; otherwise, also when the device does
# not answer, it warns with what it saw and what to do, and returns $false.
function Connect-AccessibilityService([string]$Serial, [string]$Services, [string]$Component = $KestrelAccessibilityService, [int]$TimeoutSeconds = 30) {
    if (-not (Test-ServiceListed -Services $Services -Component $Component)) { throw "The list '$Services' does not hold $Component." }
    $putBack = Format-PasteCommand -Serial $Serial -Command (Format-SecureSettingCommand -Name enabled_accessibility_services -Value $Services)
    $now = Read-ServiceList -Serial $Serial -Then "the list was not put back. Run: $putBack"
    if ($null -eq $now) { return $false }
    $state = Get-AccessibilityServiceState -Serial $Serial -Component $Component
    $sdk = $null
    if ($state -and $state.Binding) { $sdk = Get-DeviceSdk -Serial $Serial }
    $bindingEndsWithOff = -not ($sdk -and $sdk -lt $OffEndsBindingSdk)
    $stuck = $state -and ($state.Crashed -or ($state.Binding -and $bindingEndsWithOff) -or
        (-not $state.Binding -and -not $state.Bound -and (Test-SameServiceSet $now $Services)))
    $off = $true
    if ($stuck) { $off = Disconnect-AccessibilityService -Serial $Serial -Component $Component -TimeoutSeconds $TimeoutSeconds }
    if (($stuck -or $now -cne $Services) -and -not (Set-SecureSetting -Serial $Serial -Name enabled_accessibility_services -Value $Services)) { return $false }
    if (-not $off) { return $false }
    $wait = Wait-AccessibilityServiceState -Serial $Serial -Component $Component -Until { param($State) Test-ServiceConnected $State } -TimeoutSeconds $TimeoutSeconds
    if (-not $wait.Reached) {
        $note = if ($sdk -and -not $bindingEndsWithOff) { " $(Format-BindingNote $sdk)" } else { '' }
        Write-Warning ("Android did not bind $Component on $Serial within $TimeoutSeconds s after the list went back " +
            "($(Format-ServiceState $wait.State)).$note Turn it off and on in Settings > Accessibility.")
    }
    $wait.Reached
}

# The services of a value of enabled_accessibility_services ('null', empty, or components separated by ':') other than
# the component, in their order.
function Get-OtherAccessibilityServices([string]$Services, [string]$Component = $KestrelAccessibilityService) {
    $full = ConvertTo-FullComponentName $Component
    @("$Services" -split ':' | Where-Object { $_ -and $_ -ne 'null' -and (ConvertTo-FullComponentName $_) -cne $full })
}

# Turns Kestrel's accessibility service on next to the services that are on now, also when none is ('null'), waits until
# Android has bound it (Connect-AccessibilityService), and turns accessibility on. A caller that puts the device back
# afterwards saves the settings first with Get-AccessibilitySettings, and puts them back with
# Restore-AccessibilitySettings, which also turns the service off again when it was off before. Returns whether the
# service is bound and accessibility on; otherwise it warns with what it saw.
function Enable-KestrelAccessibilityService([string]$Serial) {
    $services = Read-ServiceList -Serial $Serial -Then "$KestrelAccessibilityService was not turned on."
    if ($null -eq $services) { return $false }
    $list = @(Get-OtherAccessibilityServices -Services $services) + $KestrelAccessibilityService
    if (-not (Connect-AccessibilityService -Serial $Serial -Services ($list -join ':'))) { return $false }
    Set-SecureSetting -Serial $Serial -Name accessibility_enabled -Value '1'
}

# The AVD name in the answer of an emulator's console to 'avd name': the answer's first line, trimmed (the console ends
# it with 'OK' on a line of its own). $Answer is adb's output as lines, or as one text; without an answer it is ''.
function ConvertFrom-AvdNameAnswer($Answer) {
    "$(@($Answer | ForEach-Object { "$_" -split '\r?\n' }) | Select-Object -First 1)".Trim()
}

function Find-EmulatorSerial([string]$AvdName) {
    $adb = Get-Adb
    # Windows PowerShell 5.1 would stop at adb's first error line.
    $ErrorActionPreference = 'Continue'
    foreach ($line in (& $adb devices | Select-Object -Skip 1)) {
        if ($line -match '^(emulator-\d+)\s+device') {
            $serial = $Matches[1]
            $name = ConvertFrom-AvdNameAnswer @(& $adb -s $serial emu avd name 2>$null)
            if ($name -and $name -eq $AvdName) { return $serial }
        }
    }
    return $null
}

# What holds the serial emulator-$Port now: the AVD that its console names, 'an emulator that does not answer' when its
# console does not answer within 30 s, as a frozen emulator's does not, or $null when adb does not list that serial.
# Throws when 'adb devices' does not answer within 30 s.
function Find-EmulatorOnPort([int]$Port) {
    $serial = "emulator-$Port"
    if (-not (Test-AdbListsSerial -Serial $serial)) { return $null }
    $console = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList '-s', $serial, 'emu', 'avd', 'name' -TimeoutSeconds 30
    $name = if ($console.Completed) { ConvertFrom-AvdNameAnswer $console.Output }
    if ($name) { $name } else { 'an emulator that does not answer' }
}

# Whether 'adb devices' lists $Serial, in any state ('device', 'offline' and the others). Throws when it does not answer
# within 30 s.
function Test-AdbListsSerial([string]$Serial) {
    $devices = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList 'devices' -TimeoutSeconds 30
    if (-not $devices.Completed) { throw "'adb devices' did not answer within 30 s." }
    [bool](@("$($devices.Output)" -split '\r?\n' | Select-Object -Skip 1) -match "^$([regex]::Escape($Serial))\s")
}

# Kestrel is tested only on the shared test AVDs of scripts\lib\test-avds.json (Get-SharedTestAvds) and the Galaxy A71
# (SM-A715F).
# $Needs says what the run needs of an AVD (scripts\lib\TestAvds.ps1): 'owner', the default, accepts only the owner's AVD
# kestrel-api37, which holds his Google account and Kestrel's Copilot profile; 'clean' accepts every test AVD but the
# benchmark AVD, because a run that needs none of the owner's data runs on his AVD too; 'benchmark' accepts only the
# benchmark AVD kestrel-aw, which runs AndroidWorld and nothing else. A script that maintains every AVD states more than
# one need, such as 'clean', 'benchmark', and accepts an AVD that serves any of them. It refuses a test AVD that serves
# none of them at once. The Galaxy A71 serves an owner's or a clean run, never a benchmark run alone. The Galaxy S23+
# (SM-S916*) is the owner's daily phone and is accepted only with -AllowDailyPhone (design spec, D20). Every other device,
# zoran too, is refused. It remembers what it accepted, so that Invoke-SettingsCommand runs its commands only on that
# device, and which test AVD it is (Get-AcceptedTestAvd). Each of its adb calls may take $TestDeviceAnswerSeconds, because
# a frozen emulator, which adb still lists, never answers 'adb shell': every script checks its device here first, and
# would otherwise wait without a limit (docs\testing.md, the emulator).
function Assert-TestDevice([string]$Serial, [switch]$AllowDailyPhone, [ValidateSet('owner', 'clean', 'benchmark')][string[]]$Needs = 'owner') {
    $adb = Get-Adb
    $KestrelTestDevices.Remove($Serial)
    $ask = { param([string[]]$Words) Invoke-TimedProcess -FilePath $adb -ArgumentList (@('-s', $Serial) + $Words) -TimeoutSeconds $TestDeviceAnswerSeconds }
    $phones = @($Needs | Where-Object { $_ -cne 'benchmark' }).Count -gt 0
    $silent = $false
    $testAvd = $null
    # A busy emulator sometimes answers a query with nothing, so a refusal is checked twice more before it counts.
    foreach ($try in 1..3) {
        if ($try -gt 1) { Start-Sleep -Seconds 2 }
        $answer = & $ask @('get-state')
        $state = "$($answer.Output)".Trim()
        if ($state -ne 'device') { continue }
        $modelAnswer = & $ask @('shell', 'getprop ro.product.model')
        # Emulators report their AVD name here, however adb reaches them.
        $avdAnswer = & $ask @('shell', 'getprop ro.boot.qemu.avd_name')
        $silent = -not ($modelAnswer.Completed -and $avdAnswer.Completed)
        $model = "$($modelAnswer.Output)".Trim()
        $avd = "$($avdAnswer.Output)".Trim()
        $testAvd = if ($avd) { Get-SharedTestAvd -Name $avd }
        if ($testAvd -and -not (Test-AvdServesNeeds -Role $testAvd.Role -Needs $Needs)) { break }
        $device = if ($testAvd) {
            @{ Property = 'ro.boot.qemu.avd_name'; Pattern = $testAvd.Name; Avd = $testAvd }
        } elseif ($phones -and -not $avd -and $Serial -ceq 'R58N66RVD7Z' -and $model -ceq 'SM-A715F') {
            @{ Property = 'ro.product.model'; Pattern = $model; A71 = $true }
        } elseif ($phones -and $model -like 'SM-S916*' -and $AllowDailyPhone) {
            @{ Property = 'ro.product.model'; Pattern = 'SM-S916*' }
        }
        if ($device) {
            $KestrelTestDevices[$Serial] = $device
            return
        }
    }
    if ($testAvd) { throw (Format-TestAvdNeedRefusal -Serial $Serial -Avd $testAvd -Needs $Needs) }
    if ($state -ne 'device') { throw "Device $Serial is not connected." }
    if ($silent) {
        throw ("Device $Serial did not answer 'adb shell' within $TestDeviceAnswerSeconds s, 3 times, so it may have frozen. " +
            "$(Get-UnansweredEmulatorAdvice -Serial $Serial).")
    }
    $avds = @(Get-SharedTestAvds | Where-Object { Test-AvdServesNeeds -Role $_.Role -Needs $Needs } | ForEach-Object { $_.Name }) -join ', '
    $uses = if ($phones) { "the test AVDs $avds and the Galaxy A71" } else { "the test AVD $avds" }
    throw "Refusing to use $Serial (model '$model', AVD '$avd'). This run uses only $uses."
}

# Whether an AVD of the role $Role serves any of the needs $Needs (Test-AvdServesNeed).
function Test-AvdServesNeeds([string]$Role, [string[]]$Needs) {
    @($Needs | Where-Object { Test-AvdServesNeed -Role $Role -Needs $_ }).Count -gt 0
}

# Why the test AVD $Avd on $Serial serves none of the needs $Needs: the benchmark AVD runs only AndroidWorld; a run that
# needs the owner's data needs his AVD; and a benchmark run needs a benchmark AVD.
function Format-TestAvdNeedRefusal([string]$Serial, $Avd, [string[]]$Needs) {
    if ($Avd.Role -ceq 'benchmark') {
        return "Refusing to use $Serial ($($Avd.Name)): $($Avd.Name) runs only AndroidWorld (docs\testing.md, the test AVDs)."
    }
    if ($Needs -ccontains 'owner') {
        return ("Refusing to use $Serial ($($Avd.Name)): this run needs the owner's AVD $((Get-OwnerAvd).Name), which holds his Google " +
            "account and Kestrel's Copilot profile, and $($Avd.Name) is a clean AVD, which never holds them (docs\testing.md, the test AVDs).")
    }
    "Refusing to use $Serial ($($Avd.Name)): this run needs a benchmark AVD ($(@(Get-BenchmarkAvds | ForEach-Object Name) -join ', ')), which only AndroidWorld uses (docs\testing.md, the test AVDs)."
}

# The longest that each adb call of Assert-TestDevice may take; the test AVDs and the A71 answer within a second.
$TestDeviceAnswerSeconds = 30

# The test AVD as which Assert-TestDevice accepted the serial (an entry of Get-TestAvds), or $null for a phone. Throws when
# Assert-TestDevice has not accepted the serial.
function Get-AcceptedTestAvd([string]$Serial) {
    $device = if ($KestrelTestDevices) { $KestrelTestDevices[$Serial] }
    if (-not $device) { throw "Run Assert-TestDevice -Serial $Serial before asking which test device it is." }
    $device.Avd
}

# Whether Assert-TestDevice accepted the serial as one of the test AVDs, and not as a phone. Throws when
# Assert-TestDevice has not accepted the serial.
function Test-KestrelEmulatorDevice([string]$Serial) { [bool](Get-AcceptedTestAvd -Serial $Serial) }

# Checks the serial again after a long step, in which the device can end and another one can take its serial: as
# Assert-TestDevice with $Needs, and also that it is the same test AVD as $Avd, the one that Get-AcceptedTestAvd gave
# before the step ($null for a phone), because a run that needs only a clean AVD accepts both kestrel-api37 and
# kestrel-api37b. Throws when it is not.
function Assert-SameTestDevice([string]$Serial, $Avd, [ValidateSet('owner', 'clean', 'benchmark')][string[]]$Needs) {
    Assert-TestDevice -Serial $Serial -Needs $Needs
    $now = Get-AcceptedTestAvd -Serial $Serial
    if ("$($now.Name)" -cne "$($Avd.Name)") {
        $KestrelTestDevices.Remove($Serial)
        $before = if ($Avd) { $Avd.Name } else { 'a phone' }
        $after = if ($now) { $now.Name } else { 'a phone' }
        throw "$Serial is $after now, not $before as before."
    }
}

# Whether Assert-TestDevice accepted the serial as the owner's AVD kestrel-api37. Throws when Assert-TestDevice has not
# accepted the serial.
function Test-OwnerAvdDevice([string]$Serial) {
    $avd = Get-AcceptedTestAvd -Serial $Serial
    [bool]($avd -and $avd.Role -ceq 'owner')
}

# Whether Assert-TestDevice accepted the serial as the benchmark AVD kestrel-aw. Throws when Assert-TestDevice has not
# accepted the serial.
function Test-BenchmarkAvdDevice([string]$Serial) {
    $avd = Get-AcceptedTestAvd -Serial $Serial
    [bool]($avd -and $avd.Role -ceq 'benchmark')
}

# Adds up the results that Gradle's connected tests wrote as JUnit XML files below a folder: the numbers of tests,
# failures, errors and skipped tests. A folder that does not exist counts no tests.
function Get-TestResultCounts([string]$Folder) {
    $counts = [ordered]@{ Tests = 0; Failures = 0; Errors = 0; Skipped = 0 }
    if (Test-Path -LiteralPath $Folder) {
        foreach ($file in Get-ChildItem -LiteralPath $Folder -Recurse -Filter 'TEST-*.xml') {
            [xml]$xml = Get-Content -LiteralPath $file.FullName -Raw
            foreach ($suite in @($xml.SelectNodes('//testsuite'))) {
                $counts.Tests += [int]$suite.tests
                $counts.Failures += [int]$suite.failures
                $counts.Errors += [int]$suite.errors
                $counts.Skipped += [int]$suite.skipped
            }
        }
    }
    return [pscustomobject]$counts
}

# Reads the answer of the voice-state hook, such as 'mode=listening work=idle ... session=ready clips=off', into an ordered
# table of names and values. The answer never contains what Kestrel heard. Throws when the text is not such an answer.
function ConvertFrom-VoiceState([string]$Text) {
    $state = [ordered]@{}
    foreach ($pair in @("$Text".Trim() -split '\s+' | Where-Object { $_ })) {
        $name, $value = $pair -split '=', 2
        if (-not $name -or $null -eq $value) { throw "Not an answer of the voice-state hook: '$Text'" }
        $state[$name] = $value
    }
    if (-not ($state.Contains('mode') -and $state.Contains('session'))) { throw "Not an answer of the voice-state hook: '$Text'" }
    $state
}

# Whether an answer of the voice-state hook ($State, from ConvertFrom-VoiceState) shows Kestrel settled in the mode: off
# with its voice session closed, or any other mode with its session ready, every engine loaded (design spec, section
# 8.5). A session that still loads its recogniser or its voice, or that closes, has not settled.
function Test-VoiceStateSettled([System.Collections.IDictionary]$State, [string]$Mode) {
    $phase = if ($Mode -eq 'off') { 'closed' } else { 'ready' }
    [bool]($State -and $State['mode'] -eq $Mode -and $State['session'] -eq $phase)
}

# Returns whether the output of 'dumpsys accessibility' names a service of the package as a target of the accessibility
# shortcut, in its line 'shortcut key:{...}'. Android reads the setting a moment after it changes, and this line shows
# what it has read. One UI puts the list in brackets: 'shortcut key:{[a/b, c/d]}'.
function Test-ShortcutTarget([string[]]$Dump, [string]$Package) {
    foreach ($line in $Dump) {
        if ($line -match 'shortcut key:\{([^}]*)\}') {
            return [bool](@($Matches[1].Trim('[', ']', ' ') -split ',\s*') | Where-Object { $_ -like "$Package/*" })
        }
    }
    $false
}

# Returns the kinds of the package's entries in the output of 'dumpsys deviceidle whitelist', whose lines are
# '<kind>,<package>,<uid>': 'user' for the owner's choice of unrestricted battery use, which the shell can take away, and
# 'system' or 'system-excidle' for the system's own, which it cannot. Each kind lets the app start a foreground service
# from the background.
function Get-IdleAllowlistKind([string[]]$Dump, [string]$Package) {
    @(foreach ($line in $Dump) {
            if ($line.Trim() -match '^([a-z-]+),([^,]+),\d+$' -and $Matches[2] -eq $Package) { $Matches[1] }
        })
}

# Reads the package's lines 'rec start riid:<riid> ... silenced pack:<package>' and 'rec update ...' from the output of
# 'dumpsys audio', oldest first, and returns the riid of each and whether it says 'silenced' or 'not silenced'. Each
# recording has its own riid. On kestrel-api37, a recording sometimes has a 'rec update' line and no 'rec start' line.
function Get-RecordingLine([string[]]$Dump, [string]$Package) {
    $pattern = '\brec (?:start|update) riid:(?<riid>\d+) .*? (?<state>not silenced|silenced) pack:' + [regex]::Escape($Package) + '(?:\s|$)'
    foreach ($line in $Dump) {
        if ($line -match $pattern) { [pscustomobject]@{ Id = $Matches['riid']; Silenced = $Matches['state'] -eq 'silenced' } }
    }
}

# Returns the riids of the package's recordings in the output of 'dumpsys audio', each once.
function Get-RecordingId([string[]]$Dump, [string]$Package) {
    @(Get-RecordingLine -Dump $Dump -Package $Package | ForEach-Object { $_.Id } | Select-Object -Unique)
}

# Returns whether the package's newest recording in the output of 'dumpsys audio' is a new one, whose riid is not in
# $Before, and whether Android silences it: 'not silenced', 'silenced', or 'none' when the newest line of the package
# belongs to a recording in $Before or no line names the package.
function Get-NewRecordingState([string[]]$Dump, [string]$Package, [string[]]$Before) {
    $newest = Get-RecordingLine -Dump $Dump -Package $Package | Select-Object -Last 1
    if (-not $newest -or $newest.Id -in @($Before)) { return 'none' }
    if ($newest.Silenced) { 'silenced' } else { 'not silenced' }
}

# The nodes of a 'uiautomator dump' whose whole text is $Text, or, with $Description, whose whole content description is
# $Description, in any letter case, because some versions of Android show a notification's buttons in capitals. A
# Compose switch has no text of its own, only the content description that names it. Nothing when no node matches, or
# when the dump is not XML, as when uiautomator could not read the screen.
function Find-UiNode([string]$Dump, [string]$Text, [string]$Description) {
    $xml = New-Object System.Xml.XmlDocument
    try { $xml.LoadXml($Dump) } catch { return }
    $attribute, $value = if ($Description) { 'content-desc', $Description } else { 'text', $Text }
    foreach ($node in @($xml.SelectNodes('//node'))) {
        if ($node.GetAttribute($attribute) -eq $value) { $node }
    }
}

# Returns the centre of the first node of a 'uiautomator dump' that Find-UiNode finds for $Text or $Description: an
# object with X and Y. Returns $null when no node matches, or when the dump is not XML. A dump can hold the text of the
# owner's notifications, so the scripts only search it and never print it.
function Get-UiNodeCentre([string]$Dump, [string]$Text, [string]$Description) {
    foreach ($node in @(Find-UiNode -Dump $Dump -Text $Text -Description $Description)) {
        if ($node.GetAttribute('bounds') -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
            return [pscustomobject]@{
                X = [int][math]::Floor(([int]$Matches[1] + [int]$Matches[3]) / 2)
                Y = [int][math]::Floor(([int]$Matches[2] + [int]$Matches[4]) / 2)
            }
        }
    }
    $null
}

# The state of the switch that $Name names in a 'uiautomator dump': 'on' or 'off' from the checked state of the innermost
# checkable node that is, or holds, a node whose whole text or content description is exactly $Name, or 'unknown' when
# there is none or the dump is not XML. Compose shows a toggleable row as a checkable node that holds its label's text,
# and a Switch with a content description as a checkable node that holds a node with that description, so the node that
# carries the name is not always the one that carries the state.
function Get-UiSwitchState([string]$Dump, [string]$Name) {
    $xml = New-Object System.Xml.XmlDocument
    try { $xml.LoadXml($Dump) } catch { return 'unknown' }
    $switch = $null
    foreach ($node in @($xml.SelectNodes("//node[@checkable='true']"))) {
        $named = @($node.SelectNodes('descendant-or-self::node') | Where-Object {
                $_.GetAttribute('text') -ceq $Name -or $_.GetAttribute('content-desc') -ceq $Name
            }).Count -gt 0
        # The nodes come in document order, so the last named one is the innermost when named nodes are nested.
        if ($named) { $switch = $node }
    }
    if (-not $switch) { return 'unknown' }
    if ($switch.GetAttribute('checked') -eq 'true') { 'on' } else { 'off' }
}

# The process $Id and every process that it started, directly or through its children, from a table of processes such
# as Get-CimInstance Win32_Process gives: objects with ProcessId, ParentProcessId and CreationDate. Windows keeps a
# process's parent ID after the parent ends and can give that ID to a new process, so a child counts only when it
# started after its parent; the parents come before their children. Nothing when $Id is not in the table.
function Get-ProcessTree($Processes, [int]$Id) {
    $all = @($Processes)
    $root = $all | Where-Object { $_.ProcessId -eq $Id } | Select-Object -First 1
    if (-not $root) { return }
    $tree = [System.Collections.Generic.List[object]]::new()
    $tree.Add($root)
    for ($i = 0; $i -lt $tree.Count; $i++) {
        $parent = $tree[$i]
        foreach ($child in $all) {
            if ($child.ParentProcessId -eq $parent.ProcessId -and $child.CreationDate -ge $parent.CreationDate -and
                -not ($tree | Where-Object { $_.ProcessId -eq $child.ProcessId })) {
                $tree.Add($child)
            }
        }
    }
    $tree
}

# The Windows command line of $Words, in which each word reaches the program as one argument: Windows splits a command
# line into words at spaces outside double quotes, and a backslash before a quote escapes it.
function ConvertTo-CommandLine([string[]]$Words) {
    $quoted = foreach ($word in $Words) {
        if ($word -and $word -notmatch '[\s"]') { $word } else { '"' + (($word -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' }
    }
    @($quoted) -join ' '
}

# The return codes of Win32_Process's method Create, as its documentation names them.
$ProcessCreateFailures = @{ 2 = 'access denied'; 3 = 'insufficient privilege'; 8 = 'unknown failure'; 9 = 'path not found'; 21 = 'invalid parameter' }

# Starts the program $FilePath with $ArgumentList, each argument as one word, as a process outside the caller's process
# tree and job, and returns its System.Diagnostics.Process, whose HasExited and ExitCode stay readable after it ends.
# Windows' WMI service starts it (Win32_Process's method Create), so its parent is the service's process: stopping the
# command, the shell or the agent that called this, with its whole process tree or job, does not end it. An emulator
# that a hung command's shell had started ended so with that shell, without the sync that Stop-KestrelEmulator runs
# first (plan R2's fifth amendment). The program starts as a program that & starts would: in PowerShell's location, with
# this process's environment (Use-KestrelToolchain's variables among it), which WMI would otherwise replace with the
# user's; it gets a console of its own, as Start-Process gives it, shown as $WindowStyle. Throws when Windows does not
# start it, or when it ended before its process could be opened, as a program that fails at once can.
function Start-DetachedProcess([string]$FilePath, [string[]]$ArgumentList = @(),
    [ValidateSet('Normal', 'Minimized', 'Hidden')][string]$WindowStyle = 'Normal') {
    Assert-DeviceHost -Operation 'Starting a detached emulator'
    if (-not (Test-KestrelWindows)) {
        $info = New-LinuxLaunchInfo (@('detach', $FilePath) + $ArgumentList)
        $info.RedirectStandardOutput = $true
        $relay = [Diagnostics.Process]::Start($info)
        $reply = $relay.StandardOutput.ReadLineAsync()
        if (-not $reply.Wait(10000) -or $reply.Result -notmatch '^started (\d+)$') {
            throw "Could not start the detached program $FilePath (no successful exec acknowledgement)."
        }
        # The detached monitor, not a process beneath the calling shell, owns the actual program.
        # This direct child's exit status is the program's, including a failure during boot.
        return $relay
    }
    $showWindow = @{ Hidden = 0; Normal = 1; Minimized = 2 }[$WindowStyle]
    $environment = [string[]]@([Environment]::GetEnvironmentVariables().GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" })
    # 0x10 is CREATE_NEW_CONSOLE.
    $startup = New-CimInstance -ClassName Win32_ProcessStartup -ClientOnly -Property @{
        ShowWindow = [uint16]$showWindow; CreateFlags = [uint32]0x10; EnvironmentVariables = $environment
    }
    $created = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{
        CommandLine = ConvertTo-CommandLine (@($FilePath) + @($ArgumentList))
        CurrentDirectory = (Get-Location -PSProvider FileSystem).ProviderPath
        ProcessStartupInformation = $startup
    }
    $code = [int]$created.ReturnValue
    if ($code -ne 0) {
        $reason = if ($ProcessCreateFailures.ContainsKey($code)) { $ProcessCreateFailures[$code] } else { 'an undocumented code' }
        throw "Windows did not start $FilePath`: Win32_Process.Create returned $code ($reason)."
    }
    $process = Get-Process -Id ([int]$created.ProcessId) -ErrorAction SilentlyContinue
    if (-not $process) { throw "$FilePath (process $($created.ProcessId)) ended at once, before its exit code could be read." }
    # The handle keeps the exit code readable after the process ends.
    $null = $process.Handle
    $process
}

# Starts Android's emulator with $ArgumentList, outside the caller's process tree and job (Start-DetachedProcess), in a
# minimized console that shows its output, and returns its process. Every script starts an emulator only through this
# function, so that ending a hung command never closes an emulator without the sync (Stop-KestrelEmulator), so that
# every emulator runs with its crash reporter off ($EmulatorCrashReportMode) and sends no usage metrics, and so that no
# emulator starts beside another one unless this computer has room for it: it starts the AVD of the arguments' -avd only
# under $StartLock, the held lock of the emulator starts for that AVD, which checked the room (Use-EmulatorStartLock in
# scripts\lib\EmulatorCapacity.ps1), and throws otherwise.
function Start-EmulatorProcess([string[]]$ArgumentList, $StartLock) {
    $at = [array]::IndexOf(@($ArgumentList), '-avd')
    if ($at -lt 0 -or $at + 1 -ge @($ArgumentList).Count) { throw 'Start-EmulatorProcess needs -avd <name> among its arguments.' }
    $avd = $ArgumentList[$at + 1]
    if (-not ($StartLock -and $StartLock.Held -and $StartLock.AvdName -ceq $avd)) {
        throw "Start-EmulatorProcess starts $avd only under the lock of the emulator starts for $avd (Use-EmulatorStartLock), which checks this computer's room first."
    }
    Assert-KestrelEmulatorRevision (Join-Path $env:ANDROID_HOME 'emulator/source.properties')
    $options = @($ArgumentList) + @('-crash-report-mode', $EmulatorCrashReportMode, '-no-metrics')
    Start-DetachedProcess -FilePath (Join-Path $env:ANDROID_HOME "emulator/$(Get-HostProgramName 'emulator')") -ArgumentList $options -WindowStyle Minimized
}

# Runs a program, such as adb, and waits at most $TimeoutSeconds for it to end, because an adb call to a frozen emulator
# can wait without a limit. Each argument reaches the program as one word. Returns an object: Completed, whether the
# program ended in time; ExitCode, null when it did not; Output, its standard output as one text; and Id, the ID of its
# process. A program that has not ended in time is stopped. Its error output is dropped, as adb's complaints while a
# device starts. The program runs in PowerShell's current folder of the file system.
function Invoke-TimedProcess([string]$FilePath, [string[]]$ArgumentList = @(), [int]$TimeoutSeconds) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $FilePath
    $info.Arguments = ConvertTo-CommandLine $ArgumentList
    # The program starts in PowerShell's location, as it would with &, so that a relative path among its arguments names
    # the same file as for PowerShell; the process's own folder, which Set-Location does not change, can be another.
    $info.WorkingDirectory = (Get-Location -PSProvider FileSystem).ProviderPath
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::Start($info)
    try {
        # Both streams are read while the program runs, so that a full pipe never stops it.
        $output = $process.StandardOutput.ReadToEndAsync()
        $null = $process.StandardError.ReadToEndAsync()
        $completed = $process.WaitForExit($TimeoutSeconds * 1000)
        if (-not $completed) {
            # Kill() only starts the end of the process, so the function waits for it: a program that has not ended in
            # time is stopped when the function returns.
            try {
                $process.Kill()
                $null = $process.WaitForExit(5000)
            } catch {
                Write-Verbose "Could not stop $FilePath ($($_.Exception.Message))."
            }
        }
        # A process that adb starts, such as its server, can keep the output open after adb has ended.
        $text = if ($completed -and $output.Wait(5000)) { $output.Result } else { '' }
        [pscustomobject]@{ Completed = $completed; ExitCode = $(if ($completed) { $process.ExitCode } else { $null }); Output = $text; Id = $process.Id }
    } finally {
        $process.Dispose()
    }
}

# Returns the qemu process that runs the emulator with the AVD $AvdName, or nothing. While an emulator starts or closes,
# adb does not list it, but its process runs.
function Get-EmulatorProcess([string]$AvdName) {
    if (-not (Test-KestrelWindows)) {
        Get-LinuxEmulatorProcess | Where-Object { $_.AvdName -ceq $AvdName }
        return
    }
    Get-CimInstance Win32_Process -Filter "Name LIKE 'qemu-system%'" |
        Where-Object { $_.CommandLine -match "-avd\s+$([regex]::Escape($AvdName))(\s|$)" }
}

function Get-LinuxEmulatorProcess { Invoke-LinuxProcessQuery 'emulators' }

function Get-LinuxProcessRoom([int]$Id) { Invoke-LinuxProcessQuery 'room' @("$Id") }

# Whether the emulator's setting "Enable clipboard sharing" (Extended controls > Settings) is on, from its stored $Value:
# the emulator treats a missing value as on (winsys-qt.cpp reads it with the default true), and only 'false' as off.
function ConvertFrom-ClipboardSharingValue($Value) {
    return ($null -eq $Value) -or ("$Value" -ne 'false')
}

# Whether the emulator's setting "Enable clipboard sharing" is on now. It is one setting for every AVD of this Windows
# user, and only an emulator with a window uses it.
function Test-EmulatorClipboardSharing {
    $value = (Get-ItemProperty 'HKCU:\Software\Android Open Source Project\Emulator\set' -Name clipboardSharing `
            -ErrorAction SilentlyContinue).clipboardSharing
    ConvertFrom-ClipboardSharingValue $value
}

# The window type in the answer of the emulator's console to 'avd windowtype' ('windowtype=headless' for an emulator
# started with -no-window, 'windowtype=qtwindow' for one with its window). Throws for any other answer.
function ConvertFrom-WindowTypeAnswer([string[]]$Lines) {
    foreach ($line in $Lines) {
        if ("$line".Trim() -match '^windowtype=(headless|qtwindow)$') { return $Matches[1] }
    }
    throw "Not an answer of the emulator's console to 'avd windowtype': '$($Lines -join ' ')'"
}

# Whether the emulator $Serial runs without a window ('headless') or with one ('qtwindow'), as its console answers.
function Get-EmulatorWindowType([string]$Serial) {
    $adb = Get-Adb
    # Windows PowerShell 5.1 would stop at adb's first error line.
    $ErrorActionPreference = 'Continue'
    ConvertFrom-WindowTypeAnswer @(& $adb -s $Serial emu avd windowtype 2>$null)
}

# The warning for a running emulator whose window type is $WindowType (Get-EmulatorWindowType), when
# scripts\start-emulator.ps1 was asked for a window ($Window) or not, and the clipboard sharing is $ClipboardSharing;
# $null when it runs as asked. $CloseCommand closes the emulator.
function Get-EmulatorWindowWarning([string]$AvdName, [string]$WindowType, [bool]$Window, [bool]$ClipboardSharing,
    [string]$CloseCommand) {
    $headless = $WindowType -eq 'headless'
    if ($Window -and $headless) {
        return "$AvdName runs without a window. To get one, close it with $CloseCommand and run " +
            'scripts\start-emulator.ps1 -Window.'
    }
    if (-not $Window -and -not $headless -and $ClipboardSharing) {
        return "$AvdName runs with its window while the emulator's setting 'Enable clipboard sharing' is on, so the " +
            "emulator links Android's clipboard to Windows' clipboard, and the clipboard tests are unreliable. Close it with " +
            "$CloseCommand and run scripts\start-emulator.ps1 without -Window."
    }
    return $null
}

# How the emulator renders the screen of a test AVD, kestrel-api37 or its twin kestrel-api37b: the value of its -gpu
# option, one of $EmulatorGpuModes.
# scripts\start-emulator.ps1 starts it with $KestrelEmulatorGpu unless its -Gpu asks for another mode, and
# scripts\cold-boot.ps1 passes its own -Gpu on to it.
#   - swiftshader: software rendering on the host's CPUs. Plan 1B chose it, because with the computer's graphics card the
#     emulator slowed down after 1.5 to 2.5 hours of device tests and once crashed the graphics driver, and with
#     SwiftShader it ran 6 hours without slowing down. Measured again with 6 CPUs (emu-config-report.md): the instant
#     commands' 108 tests and 3 runs of TouchCommandsTest all passed, each run of TouchCommandsTest took 106 s.
#   - host: the computer's graphics card. It renders without a window too, but in the same measurement 4 of those tests
#     failed, because their waits ran out, and the runs of TouchCommandsTest slowed down from 132 s to 222 s within 25
#     minutes.
$EmulatorGpuModes = @('swiftshader', 'host')
$KestrelEmulatorGpu = $TestAvdRegistry.launch.gpu

# The emulator's crash reporter stays off (-crash-report-mode disabled) in every emulator that a script starts
# (Start-EmulatorProcess). With it on, also as 'never', which keeps the reports on this computer and which the scripts
# used until December 2026, a crash of the emulator goes to its crashpad_handler.exe, which first suspends every thread of
# the emulator's qemu process for its dump. On this computer the handler then fails itself, at its check of kernel32.dll's
# version information (system_snapshot_win.cc:48, a breakpoint at crashpad_handler.exe+0x7965), every time since November
# 2026, so qemu stays suspended without an end: the emulator freezes, with no adb and no console, until someone ends it.
# With the reporter off, a crash ends the emulator within seconds, and Windows records it in its Application log
# (Application Error, event 1000) with a dump in %LOCALAPPDATA%\CrashDumps (docs\testing.md, the emulator).
$EmulatorCrashReportMode = $TestAvdRegistry.launch.crashReportMode


# The folder of the SDK that holds the system image of the test AVD $Avd (an entry of Get-TestAvds) once sdkmanager has
# installed it: the package's path, whose parts the package's name separates with semicolons.
function Get-KestrelAvdImageFolder($Avd) { Join-Path $env:ANDROID_HOME ($Avd.Image -replace ';', '\') }

# Makes the test AVD $Avd (an entry of Get-TestAvds) from its system image and device profile, with $Extra further
# options of 'avdmanager create avd', and returns what avdmanager printed. Throws when avdmanager fails. The answer 'no'
# declines avdmanager's question whether to make a custom hardware profile.
function New-KestrelImageAvd($Avd, [string[]]$Extra = @()) {
    $avdManager = Join-Path $env:ANDROID_HOME "cmdline-tools/latest/bin/$(Get-HostProgramName avdmanager '.bat')"
    $output = 'no' | & $avdManager create avd --name $Avd.Name --package $Avd.Image --device $Avd.Profile @Extra
    if ($LASTEXITCODE -ne 0) { throw "avdmanager could not create the AVD $($Avd.Name)." }
    $output
}

# The settings of the config.ini of the test AVD $Avd (an entry of Get-TestAvds) that scripts\create-avd.ps1 writes from
# its hardware, for an AVD that exists ($New off) or a new one: more memory than the default, for the test apps and the
# speech models, a hardware keyboard and its CPUs for every AVD, so that each keeps them however it was made; the
# microphone's input only for an AVD whose hardware names it (kestrel-aw, whose emulator must not record this computer's
# microphone: plan 9B, decision 11); and more storage only for a new one: kestrel-api37's data partition holds the owner's
# Google account and Kestrel's profile, and a new size would make the emulator resize it at its next start.
function Get-KestrelAvdSettings($Avd, [switch]$New) {
    $hardware = $Avd.Hardware
    $settings = [ordered]@{ 'hw.ramSize' = "$($hardware['ramMB'])"; 'hw.keyboard' = "$($hardware['keyboard'])"; 'hw.cpu.ncore' = "$($hardware['cpus'])" }
    if ($hardware.Contains('audioInput')) { $settings['hw.audioInput'] = "$($hardware['audioInput'])" }
    if ($New) { $settings['disk.dataPartition.size'] = "$($hardware['dataPartition'])" }
    $settings
}

# The lines of an AVD's config.ini ($Lines) with each key of $Settings set to its value: in the line of the key where it
# has one, which keeps the file as it is when every value is already set, and at the end otherwise, in $Settings' order.
# A second line of such a key goes, so that the emulator cannot read an old value from it; other lines stay as they are.
function Set-AvdConfigLines([string[]]$Lines, [System.Collections.Specialized.OrderedDictionary]$Settings) {
    $set = @{}
    $updated = foreach ($line in $Lines) {
        $key = ($line -split '=', 2)[0].Trim()
        if (-not $Settings.Contains($key)) {
            $line
        } elseif (-not $set.ContainsKey($key)) {
            $set[$key] = $true
            "$key=$($Settings[$key])"
        }
    }
    @($updated) + @($Settings.Keys | Where-Object { -not $set.ContainsKey($_) } | ForEach-Object { "$_=$($Settings[$_])" })
}

# Throws when $Gpu is not one of $EmulatorGpuModes.
function Assert-EmulatorGpuMode([string]$Gpu) {
    if ($Gpu -cnotin $EmulatorGpuModes) {
        throw "'$Gpu' is not a GPU mode of the test AVDs; use one of: $($EmulatorGpuModes -join ', ')."
    }
}

# The value of the option -$Name in an emulator's command line, or $null when it has none.
function ConvertFrom-EmulatorOptionCommandLine([string]$CommandLine, [string]$Name) {
    if ($CommandLine -match "(?:^|\s)-$([regex]::Escape($Name))\s+(\S+)") { return $Matches[1] }
    return $null
}

# The value of the -gpu option in an emulator's command line, or $null when it has none.
function ConvertFrom-EmulatorGpuCommandLine([string]$CommandLine) { ConvertFrom-EmulatorOptionCommandLine $CommandLine 'gpu' }

# The value of the -crash-report-mode option in an emulator's command line, or $null when it has none.
function ConvertFrom-EmulatorCrashReportCommandLine([string]$CommandLine) { ConvertFrom-EmulatorOptionCommandLine $CommandLine 'crash-report-mode' }

# The warning for a running emulator that renders with $RunningGpu (ConvertFrom-EmulatorGpuCommandLine) when
# scripts\start-emulator.ps1 was asked for $Gpu; $null when it runs as asked. $CloseCommand closes the emulator.
function Get-EmulatorGpuWarning([string]$AvdName, [string]$RunningGpu, [string]$Gpu, [string]$CloseCommand) {
    if ($RunningGpu -ceq $Gpu) { return $null }
    $running = if ($RunningGpu) { "with -gpu $RunningGpu" } else { 'without a -gpu option' }
    "$AvdName runs $running, not with -gpu $Gpu. Close it with $CloseCommand and run scripts\start-emulator.ps1 -Gpu $Gpu."
}

# The longest that a test AVD may take from its start until adb lists it and Android has booted.
$EmulatorBootMinutes = 5

# Every start of a test AVD is a cold start, which neither loads nor saves the emulator's Quick Boot snapshot, whatever
# the AVD's config.ini says (fastboot.forceFastBoot, quickbootChoice). On 12 December 2026 at 01:01, kestrel-api37
# started from the Quick Boot snapshot that its close after a 3.5-hour live series had saved, and adb listed it offline
# for good: its console answered, but Android's adbd never connected again, also after a restart of the adb server.
# Android starts from its disk in a cold boot, which the sync of every close (Stop-KestrelEmulator) has written, so the
# apps, their data and the settings are as they were; only what ran in Android's memory starts anew.
$TestAvdColdStartOptions = $TestAvdRegistry.launch.coldStartOptions

# Starts the shared test AVD $AvdName (Get-SharedTestAvd) if it is not running, with its window when $Window, from a
# cold boot ($TestAvdColdStartOptions), and with the GPU mode $Gpu, waits until Android has booted and returns its adb
# serial; scripts\start-emulator.ps1 is the operator's way to it. A start runs under the lock of the emulator starts,
# which checks this computer's room first (Use-EmulatorStartLock), and holds it until Android has booted. An AVD that
# already runs, or still boots, is not started again: it warns when that one runs otherwise than asked, by its console's
# window type and its qemu's -gpu. Throws when the AVD is no shared test AVD, when the start is refused, or when it does
# not boot within $EmulatorBootMinutes.
function Start-KestrelEmulator([string]$AvdName, [bool]$Window, [string]$Gpu = $KestrelEmulatorGpu) {
    Assert-EmulatorGpuMode $Gpu
    $avd = Get-SharedTestAvd -Name $AvdName
    if (-not $avd) { throw "$AvdName is not a test AVD that the scripts start; use one of: $(@(Get-SharedTestAvds | ForEach-Object { $_.Name }) -join ', ')." }
    $name = $avd.Name
    $serial = Find-EmulatorSerial $name
    # While the emulator boots, adb lists it as offline, so its process tells whether it runs.
    if (-not $serial -and -not (Get-EmulatorProcess $name)) {
        $started = Use-EmulatorStartLock -AvdName $name -Action {
            param($StartLock)
            Start-TestAvdProcess -StartLock $StartLock -Avd $avd -Window $Window -Gpu $Gpu
        }
        if ($started) { return $started }
    }
    $serial = Wait-TestAvdBooted -Name $name
    # An emulator that this function did not start may run otherwise than asked, also one that was still booting.
    $warning = Get-EmulatorWindowWarning -AvdName $name -WindowType (Get-EmulatorWindowType $serial) -Window $Window `
        -ClipboardSharing (Test-EmulatorClipboardSharing) -CloseCommand "scripts\stop-emulator.ps1 -Serial $serial"
    if ($warning) { Write-Warning $warning }
    $process = Get-EmulatorProcess $name | Select-Object -First 1
    if ($process) {
        $warning = Get-EmulatorGpuWarning -AvdName $name -RunningGpu (ConvertFrom-EmulatorGpuCommandLine $process.CommandLine) `
            -Gpu $Gpu -CloseCommand "scripts\stop-emulator.ps1 -Serial $serial"
        if ($warning) { Write-Warning $warning }
    }
    $serial
}

# Under $StartLock, the held lock of the emulator starts for the test AVD $Avd (an entry of Get-TestAvds), starts its
# emulator (Start-EmulatorProcess) on its fixed console port when the registry gives one, with its window when $Window,
# from a cold boot ($TestAvdColdStartOptions) and with the GPU mode $Gpu, and waits until Android has booted
# (Wait-TestAvdBooted), so that the lock is held until then. Returns the serial, or $null without starting anything when
# the AVD's emulator runs already, because another start of it ran while this one waited for the lock. Throws when its
# port is taken by another emulator, or when it does not start or boot.
function Start-TestAvdProcess($StartLock, $Avd, [bool]$Window, [string]$Gpu) {
    $name = $Avd.Name
    if (Get-EmulatorProcess $name) { return $null }
    $arguments = @('-avd', $name, '-no-boot-anim', '-gpu', $Gpu)
    if ($Avd.Port) {
        $taken = Find-EmulatorOnPort -Port $Avd.Port
        if ($taken) { throw "$name starts on the port $($Avd.Port), but emulator-$($Avd.Port) is taken by $taken. Close that one first." }
        $arguments += '-port', "$($Avd.Port)"
    }
    # AndroidWorld's controller connects to the benchmark AVD's emulator over gRPC (scripts\lib\TestAvds.ps1).
    if ($Avd.GrpcPort) { $arguments += '-grpc', "$($Avd.GrpcPort)" }
    $arguments += $TestAvdColdStartOptions
    if (-not $Window) { $arguments += '-no-window' }
    $process = Start-EmulatorProcess -ArgumentList $arguments -StartLock $StartLock
    Wait-TestAvdBooted -Name $name -Process $process
}

# Waits at most $EmulatorBootMinutes until adb lists the emulator of the AVD $Name and Android there has booted
# (sys.boot_completed), and returns its serial. $Process, the emulator that the caller started, ends the wait at once
# when it exits with an error. Throws when the time runs out. Each adb call may take 30 s, because a frozen emulator
# never answers.
function Wait-TestAvdBooted([string]$Name, [System.Diagnostics.Process]$Process) {
    $deadline = (Get-Date).AddMinutes($EmulatorBootMinutes)
    do {
        Start-Sleep -Seconds 5
        if ($Process -and $Process.HasExited -and $Process.ExitCode -ne 0) {
            throw "The emulator exited with code $($Process.ExitCode) before $Name appeared in adb"
        }
        $serial = Find-EmulatorSerial $Name
    } until ($serial -or (Get-Date) -gt $deadline)
    if (-not $serial) { throw "$Name did not appear in adb within $EmulatorBootMinutes minutes" }
    do {
        Start-Sleep -Seconds 3
        $booted = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList '-s', $serial, 'shell', 'getprop sys.boot_completed' -TimeoutSeconds 30
    } until ("$($booted.Output)".Trim() -eq '1' -or (Get-Date) -gt $deadline)
    if ("$($booted.Output)".Trim() -ne '1') { throw "$Name ($serial) did not finish booting within $EmulatorBootMinutes minutes" }
    $serial
}

# The test AVD (an entry of Get-TestAvds) whose name the console of the emulator on $Serial answers to 'avd name' within
# 30 s, or $null when it answers another name, such as zoran's, or none.
function Get-EmulatorConsoleAvd([string]$Serial, [switch]$IncludeDisposable) {
    $name = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList '-s', $Serial, 'emu', 'avd', 'name' -TimeoutSeconds 30
    if (-not $name.Completed) { return }
    if (-not $IncludeDisposable) { return Get-AnsweredTestAvd $name.Output }
    $answer = ConvertFrom-AvdNameAnswer $name.Output
    if ($answer) {
        $avd = Get-TestAvd -Name $answer
        if ($avd -and (-not $avd.Disposable -or $Serial -ceq "emulator-$($avd.Port)")) { return $avd }
    }
}

# Only the upgrade test provisions this emulator. Its release build has no debug hooks.
function Assert-DisposableEmulator([string]$Serial) {
    $KestrelTestDevices.Remove($Serial)
    if (-not (Get-TestAvds | Where-Object { $_.Disposable -and $Serial -ceq "emulator-$($_.Port)" })) { throw 'Not a disposable test port.' }
    $avd = Get-EmulatorConsoleAvd -Serial $Serial -IncludeDisposable
    if (-not $avd -or -not $avd.Disposable) { throw 'Not the disposable test emulator.' }
    $property = 'ro.boot.qemu.avd_name'
    $identity = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList '-s', $Serial, 'shell', "getprop $property" -TimeoutSeconds 30
    if (-not $identity.Completed -or $identity.ExitCode -ne 0 -or $identity.Output.Trim() -cne $avd.Name) { throw 'Android did not confirm the disposable emulator.' }
    $KestrelTestDevices[$Serial] = @{ Property = $property; Pattern = $avd.Name; Avd = $avd }
}

# Why the emulator on $Serial was not closed when its console names no test AVD.
function Format-NotTestEmulator([string]$Serial) {
    "$Serial is not a test emulator ($(@(Get-SharedTestAvds | ForEach-Object { $_.Name }) -join ', ')), so it was not closed"
}

# Whether the answer of 'pm path dev.kestrel; echo kestrel-end' names an APK of Kestrel's package, as in
# 'package:/data/app/~~x/dev.kestrel-y/base.apk'. A package that Android does not know, also one that it dropped at boot
# because its APK was missing, gives no such line. Throws when the answer lacks the marker, so the command did not run.
function ConvertFrom-PackagePathAnswer([string]$Output) {
    $lines = @("$Output" -split '\r?\n' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($lines.Count -eq 0 -or $lines[-1] -ne 'kestrel-end') { throw "Not an answer of 'pm path dev.kestrel': '$($lines -join ' ')'" }
    @($lines | Where-Object { $_ -match '^package:\S+\.apk$' }).Count -gt 0
}

# Whether Kestrel's package on $Serial has its APK ('pm path dev.kestrel'). Throws when the device did not answer
# within 30 s or answered something else.
function Test-KestrelApk([string]$Serial) {
    $answer = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList '-s', $Serial, 'shell', 'pm path dev.kestrel; echo kestrel-end' -TimeoutSeconds 30
    if (-not $answer.Completed) { throw "'pm path dev.kestrel' did not return within 30 s" }
    ConvertFrom-PackagePathAnswer $answer.Output
}

# The longest that Android's 'sync' may take before Invoke-DeviceSync gives up; it took 0.07 s on an idle
# kestrel-api37, and a large install leaves more to write.
$DeviceSyncSeconds = 120

# Runs 'sync' in Android on $Serial: Android writes every file that it still holds in its memory to the device's disk,
# and the command returns once the disk has it. Returns nothing when it did, and otherwise why not, as
# "'adb shell sync' ...", for the caller to go on with its own consequence.
function Invoke-DeviceSync([string]$Serial) {
    $sync = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList '-s', $Serial, 'shell', 'sync' -TimeoutSeconds $DeviceSyncSeconds
    if (-not $sync.Completed) { return "'adb shell sync' did not return within $DeviceSyncSeconds s" }
    if ($sync.ExitCode -ne 0) { return "'adb shell sync' ended with exit code $($sync.ExitCode)" }
}

# Installs the APK $Path on $Serial over the installed one ('adb install -r', which keeps the app's data), and then makes
# the install durable with Invoke-DeviceSync. Android writes an install's files without waiting for the disk, and an
# emulator that ends before it has written them loses them: on 1 December 2026 kestrel-api37 crashed 7 s after an
# install, and after the next boot Kestrel's package had no APK (docs\testing.md, the emulator). So every script installs
# through this function, also on a phone, where the sync costs nothing. adb's own lines, its errors too, go to the
# console (Write-Host). Returns adb's exit code, or 1 with an error line when the install succeeded but the sync did not.
function Install-DeviceApk([string]$Serial, [string]$Path) {
    # Windows PowerShell 5.1 would stop at adb's error line under 'Stop', so adb's lines, its errors too, are only shown.
    $ErrorActionPreference = 'Continue'
    & (Get-Adb) -s $Serial install -r $Path 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
    if ($code -ne 0) { return $code }
    $reason = Invoke-DeviceSync -Serial $Serial
    if ($reason) {
        Write-Host "$Path was installed on $Serial, but $reason, so the install may be lost if the device ends before Android writes it." -ForegroundColor Red
        return 1
    }
    0
}

# The one exception to closing a test AVD through Stop-KestrelEmulator, as docs\testing.md and AGENTS.md give it: an
# emulator that does not answer 'adb shell', so that the sync cannot run. By the owner's decision of 12 December 2026, the
# controller closes it itself, with 'emu kill' alone once the console named the AVD, cold-boots it and checks what the
# close can lose: Kestrel's APK, the owner's data, Kestrel's profile and the Google accounts. It stops and reports only
# when the APK or the owner's data was lost, and never installs Kestrel again itself. $AvdName names the emulator when it
# is known. Ends without a full stop, as the reasons that hold it do.
function Get-UnansweredEmulatorAdvice([string]$Serial, [string]$AvdName = 'the emulator') {
    $adb = (Get-Adb) -replace "'", "''"
    "If $AvdName does not answer 'adb shell', the controller closes it itself: it checks the AVD's name on the emulator's console " +
        "(& '$adb' -s $Serial emu avd name), closes it with & '$adb' -s $Serial emu kill alone, waits until its qemu process has ended, " +
        "and starts it again with scripts\start-emulator.ps1, which boots it cold. Then it checks that & '$adb' -s $Serial shell pm path dev.kestrel " +
        "names a base.apk, and that the owner's data, Kestrel's profile and the number of Google accounts are as before, because that close can lose " +
        'what Android had not written yet, such as the last install; it finds the cause and goes on. It stops and reports only when the APK or the ' +
        "owner's data was lost, and never installs Kestrel again itself"
}

# Closes the test AVD on $Serial, such as kestrel-api37: every script closes a test AVD only through this function, and
# scripts\stop-emulator.ps1 is the operator's way to it. It closes nothing unless the console names a test AVD.
# It first runs 'sync' in Android, which writes every file that Android still holds in its memory to the emulator's disk
# and waits until the disk has it, and only then closes the emulator with 'adb emu kill'. A cold boot starts from the disk
# alone, so without the sync it loses what was not written yet: a cold boot about 1 minute after an install left
# Kestrel's package without its APK (debug-7g-multiturn-report.md). A shutdown of Android would be cleaner, but the
# emulator offers none that the rules allow: its console's 'kill' (emulator 37.2) ends the emulator without telling
# Android; the console has no shutdown or power-off command; and Android's own
# reboot ('adb reboot') has crashed or frozen this computer's emulator in about half of the runs
# (scripts\listen-check.ps1), so its power-off ('reboot -p'), which takes the same way through Android, is not used
# either. When the sync fails or does not return, the emulator stays open, because closing it could lose the owner's
# data, and the reason gives the one exception to the rule (Get-UnansweredEmulatorAdvice). Returns nothing when the
# emulator's process has ended and adb lists its serial no more, and otherwise why not.
function Stop-KestrelEmulator([string]$Serial) {
    $avd = Get-EmulatorConsoleAvd -Serial $Serial -IncludeDisposable
    if (-not $avd) { return (Format-NotTestEmulator -Serial $Serial) }
    $name = $avd.Name
    $adb = Get-Adb
    $unsynced = Invoke-DeviceSync -Serial $Serial
    if ($unsynced) {
        return "$unsynced, so $name was not closed, because what Android has not written to its disk yet would be lost. $(Get-UnansweredEmulatorAdvice -Serial $Serial -AvdName $name)"
    }
    $kill = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $Serial, 'emu', 'kill' -TimeoutSeconds 30
    if (-not $kill.Completed) { return "'adb emu kill' did not return within 30 s, so the emulator may have frozen" }
    if ($kill.ExitCode -ne 0) { return "'adb emu kill' failed for ${name}: adb exited $($kill.ExitCode)" }
    # adb can exit zero after printing a negative reply from the console.
    if ($kill.Output -match '(?m)^KO(?:[:\s]|$)') { return "'adb emu kill' failed for ${name}: the console refused the close" }
    $deadline = (Get-Date).AddSeconds($EmulatorCloseSeconds)
    while ((Get-EmulatorProcess $name) -and (Get-Date) -lt $deadline) { Start-Sleep -Seconds 2 }
    $left = @(Get-EmulatorProcess $name)
    if ($left) {
        $ack = if ($kill.Output -match '(?im)^OK:\s*killing emulator\b') { 'acknowledged' } else { 'not acknowledged' }
        return "$name did not close within $EmulatorCloseSeconds s of 'adb emu kill' (console close $ack; its qemu process has the ID $($left[0].ProcessId))"
    }
    # adb drops the serial only a moment after the qemu process has ended (about 0.5 s on 8 December 2026). A start on
    # the AVD's fixed port in that moment found the serial listed and its console silent, and refused the port as taken
    # by an emulator that does not answer (Start-TestAvdProcess), so the close ends only when adb lists it no more.
    do {
        $listed = Test-AdbListsSerial -Serial $Serial
        if ($listed) { Start-Sleep -Milliseconds 250 }
    } while ($listed -and (Get-Date) -lt $deadline)
    if ($listed) {
        return "$name's qemu process ended, but adb still listed $Serial $EmulatorCloseSeconds s after 'adb emu kill', so a start on its port would find it taken"
    }
}

# The longest that Stop-KestrelEmulator waits after 'adb emu kill' until the emulator's qemu process has ended and adb
# lists its serial no more. A test AVD saves no Quick Boot snapshot ($TestAvdColdStartOptions), but one that was started
# otherwise saves it before it ends, which takes most of this time.
$EmulatorCloseSeconds = 120

# The longest that Restart-KestrelEmulator may take in a watched run: the wait for the lock of the emulator starts, at
# most $EmulatorStartLockWaitMinutes (15), the reading of this computer's room, 10 s, the close, at most about 5 minutes,
# the boot, at most 5, and the checks after it, at most about 4.
$EmulatorRestartMinutes = 30

# Closes the test AVD on $Serial, such as kestrel-api37 (Stop-KestrelEmulator), and starts it again
# (Start-TestAvdProcess), with its window when $Window, from a cold boot as every start ($TestAvdColdStartOptions), and
# with the GPU mode $Gpu ($KestrelEmulatorGpu unless asked otherwise). It reads and closes nothing unless the console
# names a test AVD. The close and the start run under the lock of the emulator starts, which first checks that this
# computer has room for the AVD beside the other emulators (Use-EmulatorStartLock -Replacing): a refusal leaves the AVD
# running. When Kestrel's package had its APK before, it must have it after the start too: no
# script installs Kestrel again by itself, because that is the operator's decision. Returns nothing when the AVD answers
# again with the same serial, Kestrel's APK and the asked window type, and otherwise why not. In a watched run, the close
# and the start are a notice that the AVD is offline for at most $EmulatorRestartMinutes (Open-WatchNotice).
function Restart-KestrelEmulator([string]$Serial, [bool]$Window, [string]$Gpu = $KestrelEmulatorGpu) {
    try { Assert-EmulatorGpuMode $Gpu } catch { return "$($_.Exception.Message) The emulator on $Serial was not closed" }
    $avd = Get-EmulatorConsoleAvd -Serial $Serial
    if (-not $avd) { return (Format-NotTestEmulator -Serial $Serial) }
    try {
        $hadApk = Test-KestrelApk -Serial $Serial
    } catch {
        return "Kestrel's APK on $Serial could not be read before the restart ($($_.Exception.Message)), so $($avd.Name) was not closed"
    }
    $notice = Open-WatchNotice -Reason "the restart of $($avd.Name) ($Serial)" -Minutes $EmulatorRestartMinutes -Offline $Serial
    try {
        Restart-AnsweringEmulator -Serial $Serial -Avd $avd -Window $Window -Gpu $Gpu -HadApk $hadApk
    } finally {
        Close-WatchNotice $notice
    }
}

# The part of Restart-KestrelEmulator after its checks, from the lock on: returns nothing when the test AVD $Avd answers
# again with the same serial, Kestrel's APK when it had one before ($HadApk) and the asked window type, and otherwise why
# not. The device check after the start accepts the AVD for what it is, whatever the caller's run needs: the caller
# checked that before.
function Restart-AnsweringEmulator([string]$Serial, $Avd, [bool]$Window, [string]$Gpu, [bool]$HadApk) {
    $name = $Avd.Name
    $problem = try {
        Use-EmulatorStartLock -AvdName $name -Replacing -Action {
            param($StartLock)
            $stopped = try { Stop-KestrelEmulator -Serial $Serial } catch { "the emulator could not be closed: $($_.Exception.Message)" }
            if ($stopped) { return $stopped }
            $started = try {
                Start-TestAvdProcess -StartLock $StartLock -Avd $Avd -Window $Window -Gpu $Gpu
            } catch {
                return "the emulator did not start again: $($_.Exception.Message)"
            }
            if (-not $started) { return "$name was closed, but its qemu process still ran, so it was not started again" }
            if ($started -ne $Serial) { return "$name started again as '$started', not as $Serial" }
        }
    } catch {
        # The lock stayed taken or this computer has no room: nothing was closed.
        return "$($_.Exception.Message) $name on $Serial was not closed"
    }
    if ($problem) { return $problem }
    # The serial now names a new emulator, so the device check runs again before any other command.
    try { Assert-TestDevice -Serial $Serial -Needs $Avd.Role } catch { return $_.Exception.Message }
    if ($HadApk) {
        $hasApk = try { Test-KestrelApk -Serial $Serial } catch { return "Kestrel's APK on $Serial could not be read after the restart ($($_.Exception.Message))" }
        if (-not $hasApk) {
            return ("Kestrel's package dev.kestrel on $Serial has no APK after the restart ('pm path dev.kestrel' names none), " +
                'although it had one before: Android dropped the package when it started, because its APK had not reached the ' +
                "emulator's disk. Kestrel's data may still be there. No script installs Kestrel again by itself: whether to run " +
                "scripts\install.ps1 -Serial $Serial is the operator's decision")
        }
    }
    try { $type = Get-EmulatorWindowType $Serial } catch { return "$name's window type could not be read: $($_.Exception.Message)" }
    $wanted = if ($Window) { 'qtwindow' } else { 'headless' }
    if ($type -ne $wanted) { return "$name started again as $type, not as $wanted" }
}

# Reads the index of a stream's volume from the answer of 'cmd media_session volume --stream <stream> --get', whose line
# reads '[V] volume is 7 in range [0..25]'. Throws when the answer has no such line.
function Get-StreamVolume([string[]]$Lines) {
    foreach ($line in $Lines) {
        if ($line -match 'volume is (\d+) in range') { return [int]$Matches[1] }
    }
    throw "Not an answer of cmd media_session volume: '$($Lines -join ' ')'"
}

# Returns the IDs of the users called [Name] in the output of 'pm list users', whose lines read
# 'UserInfo{10:KestrelTest:1030}', such as the work profile that the command tests make.
function Get-UserIdsNamed([string[]]$Lines, [string]$Name) {
    foreach ($line in $Lines) {
        if ($line -match 'UserInfo\{(\d+):([^:}]*):' -and $Matches[2] -ceq $Name) { [int]$Matches[1] }
    }
}

# Returns the permissions of the list that the output of 'dumpsys package <package>' shows as granted, each once, in the
# order of the list. A package that is not installed has none.
function Get-GrantedPermissions([string[]]$Dump, [string[]]$Permissions) {
    $text = $Dump -join "`n"
    foreach ($permission in $Permissions) {
        if ($text -match "$([regex]::Escape($permission)): granted=true") { $permission }
    }
}

# Reads, from the output of 'dumpsys package <package>', whether each runtime permission of the list is granted, and
# whether it has the flags USER_SET and USER_FIXED. A permission that the output does not show, as for a package that is
# not installed, is not granted and has neither flag. Returns an ordered dictionary from the permission to its state.
function Get-PermissionStates([string[]]$Dump, [string[]]$Permissions) {
    $text = $Dump -join "`n"
    $states = [ordered]@{}
    foreach ($permission in $Permissions) {
        $state = @{ Granted = $false; UserSet = $false; UserFixed = $false }
        if ($text -match "$([regex]::Escape($permission)): granted=(true|false)(?:, flags=\[([^\]]*)\])?") {
            $flags = @("$($Matches[2])" -split '\|' | ForEach-Object { $_.Trim() })
            $state = @{ Granted = $Matches[1] -eq 'true'; UserSet = 'USER_SET' -in $flags; UserFixed = 'USER_FIXED' -in $flags }
        }
        $states[$permission] = $state
    }
    $states
}

# Returns the device commands that put the runtime permissions of a package back from the states $Now to the states
# $Before, both read by Get-PermissionStates: a grant or a revoke where the grant differs, then a clear of the flags
# USER_SET and USER_FIXED that were not set before, when one is set now or the grant changes, which can set them. A
# revoke ends the package's process.
function Get-PermissionRestoreCommands([string]$Package, $Before, $Now) {
    foreach ($permission in $Before.Keys) {
        $was = $Before[$permission]
        $is = $Now[$permission]
        $changed = $is.Granted -ne $was.Granted
        if ($changed) { "pm $(if ($was.Granted) { 'grant' } else { 'revoke' }) $Package $permission" }
        $flags = @(
            if (-not $was.UserSet -and ($changed -or $is.UserSet)) { 'user-set' }
            if (-not $was.UserFixed -and ($changed -or $is.UserFixed)) { 'user-fixed' }
        )
        if ($flags.Count -gt 0) { "pm clear-permission-flags $Package $permission $($flags -join ' ')" }
    }
}

# The instrumentation argument that selects command device tests: the whole package dev.kestrel.app.commands, or the
# classes of [Class], each a simple class name with an optional '#method'. Throws for any other name, so that no name can
# reach other packages or the shell.
function Get-CommandTestSelection([string[]]$Class) {
    if ($Class.Count -eq 0) { return 'package=dev.kestrel.app.commands' }
    $names = foreach ($name in $Class) {
        if ($name -cnotmatch '^[A-Z][A-Za-z0-9]*(#[a-z][A-Za-z0-9]*)?$') { throw "Not a test class of dev.kestrel.app.commands: '$name'" }
        "dev.kestrel.app.commands.$name"
    }
    "class=$($names -join ',')"
}

# Returns the largest _id in the output of 'content query --uri <uri> --projection _id', whose lines read
# 'Row: 0 _id=12', or 0 when it has no row, as when the device answers 'No result found.'.
function Get-LargestRowId([string[]]$Rows) {
    $largest = [long]0
    foreach ($line in $Rows) {
        if ($line -match '\b_id=(\d+)') { $largest = [math]::Max($largest, [long]$Matches[1]) }
    }
    $largest
}

# Whether the output of 'dumpsys telephony.registry' shows a call in one of its SIM slots: a line 'mCallState=N' whose N
# is not 0, Android's CALL_STATE_IDLE (1 rings, 2 is a call that is dialled or active).
function Test-CallActive([string[]]$Registry) {
    @($Registry | Where-Object { "$_".Trim() -match '^mCallState=(\d+)$' -and $Matches[1] -ne '0' }).Count -gt 0
}

# Ends a call that the device shows, with the end-call key, which hangs up an ordinary call through Android, and returns
# whether the device shows no call afterwards, within 10 s. The emulator's console ('gsm cancel') cannot end a call that
# the phone placed: on kestrel-api37 (observed) Android kept such a call active for minutes after the console dropped it.
# Android does not end an emergency call with this key, and no test or script places one. It sends the key only while a
# call shows, because without one the key turns the screen off. It warns when a call stays, or when it cannot check.
function Stop-DeviceCall([string]$Serial) {
    try {
        if (-not (Test-CallActive -Registry (Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys telephony.registry'))) { return $true }
        Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_ENDCALL' | Out-Null
        foreach ($try in 1..20) {
            Start-Sleep -Milliseconds 500
            if (-not (Test-CallActive -Registry (Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys telephony.registry'))) { return $true }
        }
        Write-Warning "A call is still active on $Serial. End it on the phone app's screen."
    } catch {
        Write-Warning "Could not end the call on ${Serial}: $($_.Exception.Message) End it on the phone app's screen."
    }
    $false
}

# Returns the Android user folder, which holds the debug keystore, as the Android Gradle plugin finds it, so that a release
# build signed by Get-DebugSigningEnvironment has the debug build's key. The plugin takes ANDROID_USER_HOME itself, and
# the folder .android in the deprecated ANDROID_PREFS_ROOT and ANDROID_SDK_HOME, but only when their own folder exists. It
# refuses to build when these name different folders, and so does this function. Without any of them, the folder is the
# user profile's .android.
function Get-AndroidUserHome {
    $folders = @(
        if ($env:ANDROID_USER_HOME) { $env:ANDROID_USER_HOME }
        foreach ($name in 'ANDROID_PREFS_ROOT', 'ANDROID_SDK_HOME') {
            $parent = [Environment]::GetEnvironmentVariable($name)
            if ($parent -and (Test-Path -LiteralPath $parent -PathType Container)) { Join-Path $parent '.android' }
        }
    )
    # Windows compares paths without case, and Sort-Object -Unique does too.
    $distinct = @($folders | ForEach-Object { [IO.Path]::GetFullPath($_).TrimEnd('\') } | Sort-Object -Unique)
    if ($distinct.Count -gt 1) {
        throw ("ANDROID_USER_HOME, ANDROID_PREFS_ROOT and ANDROID_SDK_HOME name different Android user folders ($($distinct -join ', ')), " +
            'so the Android Gradle plugin refuses to build. Keep only ANDROID_USER_HOME.')
    }
    if ($folders.Count -gt 0) { return $folders[0] }
    Join-Path $env:USERPROFILE '.android'
}

# Returns the variables with which Gradle signs Kestrel's release build (design spec, section 17), set to this computer's
# debug key: the keystore that the Android Gradle plugin creates in the Android user folder, with its fixed alias and
# passwords. A release build signed with it installs over the debug build with adb install -r and keeps Kestrel's data.
# The release key never comes here.
function Get-DebugSigningEnvironment([string]$AndroidUserHome = $(Get-AndroidUserHome)) {
    $keystore = Join-Path $AndroidUserHome 'debug.keystore'
    if (-not (Test-Path -LiteralPath $keystore -PathType Leaf)) {
        throw "No debug keystore at $keystore. Build the debug app once, for example with scripts\install.ps1."
    }
    [ordered]@{
        KESTREL_KEYSTORE          = $keystore
        KESTREL_KEYSTORE_PASSWORD = 'android'
        KESTREL_KEY_ALIAS         = 'androiddebugkey'
        KESTREL_KEY_PASSWORD      = 'android'
    }
}

# Runs $Script with the environment variables $Variables set in this process, and puts back each one's value from before,
# also when the script fails: a script runs in its caller's process, so the caller's window gets its own values back.
function Invoke-WithEnvironment([System.Collections.IDictionary]$Variables, [scriptblock]$Script) {
    $before = @{}
    foreach ($name in $Variables.Keys) { $before[$name] = [Environment]::GetEnvironmentVariable($name) }
    try {
        foreach ($name in $Variables.Keys) { [Environment]::SetEnvironmentVariable($name, $Variables[$name]) }
        & $Script
    } finally {
        foreach ($name in $Variables.Keys) { [Environment]::SetEnvironmentVariable($name, $before[$name]) }
    }
}
