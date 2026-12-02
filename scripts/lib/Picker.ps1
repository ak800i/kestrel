# Android's folder picker, tapped by a script on kestrel-api37 (main spec 18.8, "The owner": no plan needs his hands;
# plan 8D). It reads the screen with 'uiautomator dump' through 'adb exec-out', which writes no file on the device and
# keeps nothing of the dump, and taps with 'input tap'. The picker's buttons are found by their ids first and by their
# labels only when the id is not there, as spike S11 recorded them in spec 19.1; a screen without the step's button is
# never tapped. Kestrel's accessibility service is unbound while uiautomator reads the screen, so a caller that needs it
# waits for its binding again afterwards.

# The ids and labels of each step, from spike S11 (spec 19.1): the picker's "Use this folder" and the dialog's "Allow".
$PickerSteps = @{
    Use   = @{ Ids = @('com.google.android.documentsui:id/action_menu_select', 'com.android.documentsui:id/action_menu_select'); Labels = @('Use this folder') }
    Allow = @{ Ids = @('android:id/button1'); Labels = @('Allow') }
}

# The centre of the step's button in a 'uiautomator dump', as 'x y', or nothing when the screen does not show it.
function Get-PickerTap([string]$Dump, [ValidateSet('Use', 'Allow')][string]$Step) {
    $nodes = [regex]::Matches($Dump, '<node [^>]*>') | ForEach-Object { $_.Value }
    $match = $null
    foreach ($id in $PickerSteps[$Step].Ids) {
        $match = $nodes | Where-Object { $_ -match "resource-id=`"$([regex]::Escape($id))`"" } | Select-Object -First 1
        if ($match) { break }
    }
    if (-not $match) {
        foreach ($label in $PickerSteps[$Step].Labels) {
            $match = $nodes | Where-Object { $_ -match "text=`"$([regex]::Escape($label))`"" -or $_ -cmatch "text=`"$([regex]::Escape($label.ToUpperInvariant()))`"" } | Select-Object -First 1
            if ($match) { break }
        }
    }
    if (-not $match -or $match -notmatch 'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"') { return }
    "$(([int]$Matches[1] + [int]$Matches[3]) / 2) $(([int]$Matches[2] + [int]$Matches[4]) / 2)"
}

# Taps the folder picker that shows on $Serial: 'Use' taps "Use this folder" and then "Allow", each when it shows within
# $TimeoutSeconds; 'Cancel' presses Back once. Returns 'used', 'cancelled' or a reason why it could not tap.
function Invoke-DocumentsPicker([string]$Serial, [ValidateSet('Use', 'Cancel')][string]$Choice, [int]$TimeoutSeconds = 20) {
    $adb = Get-Adb
    if ($Choice -eq 'Cancel') {
        Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_BACK' | Out-Null
        return 'cancelled'
    }
    foreach ($step in 'Use', 'Allow') {
        $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
        $tap = $null
        while (-not $tap -and (Get-Date) -lt $deadline) {
            $dump = (& $adb -s $Serial exec-out uiautomator dump /dev/tty) -join "`n"
            $tap = Get-PickerTap -Dump $dump -Step $step
            if (-not $tap) { Start-Sleep -Milliseconds 500 }
        }
        if (-not $tap) { return "the picker showed no $step within $TimeoutSeconds s" }
        Invoke-SettingsCommand -Serial $Serial -Command "input tap $tap" | Out-Null
    }
    'used'
}
