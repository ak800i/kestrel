# Saves the accessibility settings of -Serial into -Save <file>, or puts back those of -Restore <file>, by the one rule of
# scripts\lib\Kestrel.ps1 (Get-AccessibilitySettings and Restore-AccessibilitySettings: the list of services first, then
# the settings that Android changed meanwhile read again and put back, Kestrel's service bound again when it was on).
# :tools:eval runs it around a run that may change them (poison-11's AccessibilityUnchanged; plan 8C), so that a program
# that is not PowerShell follows the same rule. The file is a JSON object of the settings' names and values. -Restore
# ends with exit code 1 when a setting did not come back, after a warning that says what to do.
# Example: scripts\accessibility-settings.ps1 -Serial emulator-5554 -Save build\eval\accessibility.json
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [string]$Save,
    [string]$Restore
)
$ErrorActionPreference = 'Stop'
if ([bool]$Save -eq [bool]$Restore) { throw 'accessibility-settings.ps1 needs exactly one of -Save and -Restore.' }
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
Use-KestrelToolchain
# The accessibility settings are no owner's data, so this runs on every test AVD, and on the benchmark AVD kestrel-aw,
# where :tools:eval's androidworld open saves them before it sets both services (plan 9B, decision 9) and close puts them
# back (docs\testing.md, the test AVDs).
Assert-TestDevice -Serial $Serial -Needs clean, benchmark
if ($Save) {
    # Before a run, on a clean AVD, the check that it holds no Google account and no Copilot profile (Assert-CleanAvd). The
    # restore after the run checks nothing, so that it always puts the settings back.
    Assert-CleanAvd -Serial $Serial
    Save-AccessibilitySettingsFile -Serial $Serial -Path $Save
    exit 0
}
exit $(if (Restore-AccessibilitySettings -Serial $Serial -Saved (Read-AccessibilitySettingsFile -Path $Restore)) { 0 } else { 1 })
