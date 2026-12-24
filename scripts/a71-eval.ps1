# Runs a command of :tools:eval (scripts\eval.ps1) on the Galaxy A71, the owner's phone, as plan 9C's series there need it:
# a rehearsal, a suite or a run, dry or live. It unlocks the A71 with the test PIN (one try, Unlock-TestPhone), keeps it
# awake while the command runs (Use-StayAwake), and reads Samsung Clock's whole alarm inventory with `clock-alarms count`
# before and after the command, each of which must be complete; at its end it puts the screen off again when it was off.
# It passes -EvalArguments to scripts\eval.ps1 as they are, and refuses before any command on the phone when they are
# not a rehearse, suite or run command whose --device is -Serial. It exits with scripts\eval.ps1's exit code, and with 1
# when an inventory is incomplete. A live command runs with Kestrel listening for the evaluation (Use-KestrelForEval). The owner's alarms stay as the evaluation's own guards keep them (docs\evaluation.md).
# Example: scripts\a71-eval.ps1 -Serial R58N66RVD7Z -EvalArguments rehearse,--device,R58N66RVD7Z,--tasks,meetings-alarms
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [Parameter(Mandatory = $true)][string[]]$EvalArguments,
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"

# Throws unless $Arguments are a rehearse, suite or run command of scripts\eval.ps1 whose --device is $Serial, once.
function Assert-A71EvalArguments([string]$Serial, [string[]]$Arguments) {
    $commands = @('rehearse', 'suite', 'run')
    if (-not $Arguments -or $Arguments[0] -notin $commands) { throw "scripts\a71-eval.ps1 runs only scripts\eval.ps1's $($commands -join ', ') on the A71." }
    $devices = @(for ($at = 0; $at -lt $Arguments.Count; $at++) { if ($Arguments[$at] -eq '--device') { $Arguments[$at + 1] } })
    if ($devices.Count -ne 1 -or $devices[0] -cne $Serial) { throw "The evaluation's --device must be the A71's serial $Serial, once." }
}

# Runs $Arguments through $Evaluate between two complete reads of Samsung Clock's inventory, and returns the command's
# exit code; an incomplete read before the command stops before it, and one after it fails the call.
function Invoke-A71Evaluation([string]$Serial, [string[]]$Arguments, [scriptblock]$Evaluate) {
    if ((& $Evaluate clock-alarms count --device $Serial) -ne 0) { throw 'The initial alarm inventory is incomplete, so the evaluation did not start.' }
    $code = 1
    try {
        $code = & $Evaluate @Arguments
    } finally {
        if ((& $Evaluate clock-alarms count --device $Serial) -ne 0) { throw 'The final alarm inventory is incomplete. The controller must check the alarm inventory now.' }
    }
    $code
}

# A live command runs with Kestrel's accessibility service on and Kestrel listening (Use-KestrelForEval), as every live
# series does; a dry clock command selects its own silent input.
function Invoke-A71Live([string]$Serial, [string[]]$Arguments, [scriptblock]$Body) {
    if ($Arguments -contains '--live') { return Use-KestrelForEval -Serial $Serial -Block $Body }
    & $Body
}
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial $Serial -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
Assert-A71EvalArguments -Serial $Serial -Arguments $EvalArguments
Use-KestrelToolchain
Assert-TestDevice -Serial $Serial
if (-not $KestrelTestDevices[$Serial].A71) { throw 'scripts\a71-eval.ps1 runs only on the A71.' }
$evaluate = {
    & "$PSScriptRoot\eval.ps1" @args | Out-Host
    $LASTEXITCODE
}
$awake = (Get-Wakefulness @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys power')) -eq 'Awake'
$code = 1
try {
    if (-not (Unlock-TestPhone -Serial $Serial -ConfigPath (Join-Path $PSScriptRoot '..\corpus\owner\a71-config.json'))) {
        throw 'The A71 did not show its PIN pad clearly, so nothing was typed and the evaluation did not start.'
    }
    $code = Use-StayAwake -Serial $Serial -Body {
        Invoke-A71Live -Serial $Serial -Arguments $EvalArguments -Body { Invoke-A71Evaluation -Serial $Serial -Arguments $EvalArguments -Evaluate $evaluate }
    }
} finally {
    if (-not $awake) { Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_SLEEP' | Out-Null }
}
exit $code
