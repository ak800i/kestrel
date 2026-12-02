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

# The centre of the step's button in a 'uiautomator dump', as 'x y', or nothing when the screen does not show it.
function Get-PickerTap([string]$Dump, [ValidateSet('Use', 'Allow')][string]$Step) {
    $nodes = foreach ($node in [regex]::Matches($Dump, '<node [^>]*>')) {
        [pscustomobject]@{
            Id     = if ($node.Value -match 'resource-id="([^"]*)"') { $Matches[1] } else { '' }
            Text   = if ($node.Value -match '\stext="([^"]*)"') { $Matches[1] } else { '' }
            Bounds = if ($node.Value -match 'bounds="([^"]*)"') { $Matches[1] } else { '' }
        }
    }
    $labelled = @($nodes | Where-Object { $PickerSteps[$Step].Labels -contains $_.Text })
    $match = @($labelled | Where-Object { $PickerSteps[$Step].Ids -contains $_.Id }) + $labelled | Select-Object -First 1
    if (-not $match -or $match.Bounds -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { return }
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
