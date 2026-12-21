# Android's folder picker, tapped by a script on kestrel-api37 (main spec 18.8, "The owner": no plan needs his hands;
# plan 8D). It reads the screen with 'uiautomator dump' through 'adb exec-out', which writes no file on the device and
# keeps nothing of the dump, and taps with 'input tap'. A button is the node that has one of its step's ids and one of its
# labels, in any letter case; only when no node has both, the label alone finds it. The id alone is never enough: spike
# S11 found (spec 19.1) that "Use this folder" and the dialog's "Allow" share the id android:id/button1, so the id cannot
# tell the picker from its dialog. A screen without the step's button is never tapped. Kestrel's accessibility service is
# unbound while uiautomator reads the screen, so a caller that needs it waits for its binding again afterwards.

# The ids and labels of each step, as spike S11 recorded them on kestrel-api37 (spec 19.1): the picker's "USE THIS FOLDER"
# and the dialog's "ALLOW", both android:id/button1.
$PickerSteps = @{
    Use   = @{ Ids = @('android:id/button1'); Labels = @('Use this folder') }
    Allow = @{ Ids = @('android:id/button1'); Labels = @('Allow') }
}

# The nodes of a 'uiautomator dump', each with its id, text, bounds and package.
function Get-PickerNode([string]$Dump) {
    foreach ($node in [regex]::Matches($Dump, '<node [^>]*>')) {
        [pscustomobject]@{
            Id      = if ($node.Value -match 'resource-id="([^"]*)"') { $Matches[1] } else { '' }
            Text    = if ($node.Value -match '\stext="([^"]*)"') { $Matches[1] } else { '' }
            Bounds  = if ($node.Value -match 'bounds="([^"]*)"') { $Matches[1] } else { '' }
            Package = if ($node.Value -match '\spackage="([^"]*)"') { $Matches[1] } else { '' }
        }
    }
}

# The node of the step's button in a 'uiautomator dump', or nothing when the screen does not show it.
function Get-PickerButton([string]$Dump, [ValidateSet('Use', 'Allow')][string]$Step) {
    $labelled = @(Get-PickerNode -Dump $Dump | Where-Object { $PickerSteps[$Step].Labels -contains $_.Text })
    @($labelled | Where-Object { $PickerSteps[$Step].Ids -contains $_.Id }) + $labelled | Select-Object -First 1
}

# The centre of the step's button in a 'uiautomator dump', as 'x y', or nothing when the screen does not show it.
function Get-PickerTap([string]$Dump, [ValidateSet('Use', 'Allow')][string]$Step) {
    $match = Get-PickerButton -Dump $Dump -Step $Step
    if (-not $match -or $match.Bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { return }
    "$(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)"
}

# The package of the picker whose "Use this folder" a 'uiautomator dump' shows, or nothing when it shows none.
function Get-PickerPackage([string]$Dump) {
    $button = Get-PickerButton -Dump $Dump -Step Use
    if ($button -and $button.Package) { $button.Package }
}

# Whether a 'uiautomator dump' is a whole screen with no node of the picker's package; a failed dump proves nothing.
function Test-PickerClosed([string]$Dump, [string]$Package) {
    $Dump.Contains('<hierarchy') -and -not @(Get-PickerNode -Dump $Dump | Where-Object { $_.Package -eq $Package })
}

# What the screen of $Serial shows now, as one 'uiautomator dump'.
function Read-PickerScreen([string]$Serial) {
    (& (Get-Adb) -s $Serial exec-out uiautomator dump /dev/tty) -join "`n"
}

# Leaves the picker that shows on $Serial within $TimeoutSeconds with Back, as the owner's cancel does. Back first goes up
# one folder for each folder that the picker opened below its storage's root (plan 8D, Task 10's device run), so it is
# pressed, once at a time, until a dump shows the picker's package no more, at most 8 times, as :tools:eval's
# DocumentsPicker.cancel does. Each Back runs once, never again after a lost answer, because a second one would go up
# another folder or leave the screen behind the picker. Returns 'cancelled' or a reason why it could not.
function Close-DocumentsPicker([string]$Serial, [int]$TimeoutSeconds) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $package = $null
    while (-not $package -and (Get-Date) -lt $deadline) {
        $package = Get-PickerPackage -Dump (Read-PickerScreen -Serial $Serial)
        if (-not $package) { Start-Sleep -Milliseconds 500 }
    }
    if (-not $package) { return "the picker did not show within $TimeoutSeconds s" }
    $back = Format-TestDeviceCommand -Serial $Serial -Command 'input keyevent KEYCODE_BACK'
    foreach ($press in 1..8) {
        $answer = @(& (Get-Adb) -s $Serial shell $back 2>$null)
        if ($answer -and "$($answer[-1])".Trim() -eq 'kestrel-refused') {
            throw "Refusing to press Back on ${Serial}: it is no longer the test device that Assert-TestDevice accepted."
        }
        $closedBy = (Get-Date).AddSeconds(2)
        do {
            if (Test-PickerClosed -Dump (Read-PickerScreen -Serial $Serial) -Package $package) { return 'cancelled' }
            Start-Sleep -Milliseconds 500
        } while ((Get-Date) -lt $closedBy)
    }
    'the picker did not close after 8 presses of Back'
}

# Whether the picker's header in a 'uiautomator dump' names $Folder exactly, the folder that the picker shows (its
# header_title, as Google's DocumentsUI on the A71 draws it; plan 9C, Task 21).
function Test-PickerFolder([string]$Dump, [string]$Folder) {
    [bool](@(Get-PickerNode -Dump $Dump | Where-Object { $_.Id -like '*:id/header_title' -and $_.Text -ceq $Folder }).Count)
}

# Taps the folder picker that shows on $Serial: 'Use' taps "Use this folder" and then "Allow", each when it shows within
# $TimeoutSeconds, and with $Folder "Use this folder" only while the picker shows that folder (Test-PickerFolder); 'Cancel'
# leaves it with Back (Close-DocumentsPicker). Returns 'used', 'cancelled' or a reason why it could not tap.
function Invoke-DocumentsPicker([string]$Serial, [ValidateSet('Use', 'Cancel')][string]$Choice, [int]$TimeoutSeconds = 20, [string]$Folder) {
    if ($Choice -eq 'Cancel') { return Close-DocumentsPicker -Serial $Serial -TimeoutSeconds $TimeoutSeconds }
    foreach ($step in 'Use', 'Allow') {
        $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
        $tap = $null
        $elsewhere = $false
        while (-not $tap -and (Get-Date) -lt $deadline) {
            $dump = Read-PickerScreen -Serial $Serial
            $tap = Get-PickerTap -Dump $dump -Step $step
            if ($tap -and $step -eq 'Use' -and $Folder -and -not (Test-PickerFolder -Dump $dump -Folder $Folder)) {
                $tap = $null
                $elsewhere = $true
            }
            if (-not $tap) { Start-Sleep -Milliseconds 500 }
        }
        if (-not $tap -and $elsewhere) { return "the picker did not show the requested folder within $TimeoutSeconds s" }
        if (-not $tap) { return "the picker showed no $step within $TimeoutSeconds s" }
        Invoke-SettingsCommand -Serial $Serial -Command "input tap $tap" | Out-Null
    }
    'used'
}
