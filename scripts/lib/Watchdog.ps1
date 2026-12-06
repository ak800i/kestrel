# The watchdog of every long device run (the owner's process review of 2026-12-06). In plan 8F's gate, kestrel-api37
# froze at about 20:29, because its crash reporter had suspended every thread of qemu, and a dry evaluation series waited
# on it until 04:20 without anybody noticing. So no long device run waits without this watchdog, whatever stalls it: a
# frozen emulator, a hung Gradle or test process, or a script that waits for ever. scripts\lib\Kestrel.ps1 loads this
# file, so every script and test that loads Kestrel.ps1 has its functions. docs\testing.md ("The watchdog of long runs")
# describes it for the operator.
#
# The run's side. Every long device script ($WatchdogShortScripts names the device scripts that are short) has one entry
# point, at its top level, before any statement other than the libraries, $ErrorActionPreference and its functions:
#   if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial <its devices> -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
# Invoke-WatchedRun starts the same script again in a child process with the same parameters, and watches it. In that
# child the environment variable KESTREL_WATCH_LOG names the run's log, so Test-WatchedRun is true there, and the script,
# with every long script that it calls, runs its work under the one watchdog. A step that is expected to print nothing
# for long, to leave a device without an answer, or to make its progress in files other than the log, tells the
# watchdog so with a notice (Open-WatchNotice), which has a time limit of its own.
#
# The watchdog's side. The child's output, also that of every program that it starts, goes to the run log
# run-logs\<script>-<time>-<process ID>.log of the repository (git ignores the folder), and the watchdog shows it on the
# console. Every interval (10 minutes by default; 10 to 15 for a real run, 1 or 2 only with -ProofInterval) it checks
# the run (Invoke-WatchCheck), writes a line for the check to <run log>.checks.txt, and decides by this rule whether it
# stalled:
#   1. a notice of the run that has outlived its time limit stalls it (notice-overran);
#   2. each watched device, except those that an open notice expects offline, must answer 'adb get-state' with 'device'
#      and 'adb shell echo' with the echo, each within $WatchdogProbeSeconds, and an emulator's qemu process (the
#      process that listens on the emulator's console port) must not have all of its threads suspended. When one of
#      these fails, the watchdog asks again after $WatchdogConfirmSeconds, so that one slow answer stalls nothing, and
#      the run stalls when the second reading fails too (emulator-suspended, or device-unanswered);
#   3. the run's progress is the size of its log and the files that an open notice names as progress (their number and
#      newest write time). The run stalls when it has made no progress at $WatchdogSilentChecks checks in a row (so for
#      2 to 3 intervals) although its devices answer (run-silent). A check while a notice expects the run to be quiet
#      counts as progress.
# On a stall it writes the evidence to <run log>.stall.txt (Write-WatchEvidence), prints the line
# 'STALLED: <signal>; evidence: <path>' at once and writes an alert file into the folder that KESTREL_ALERT_DIR names,
# when it names one (Write-WatchAlert), then stops the run (Stop-WatchedRun) and ends with $WatchdogStallExitCode.
# The watchdog never stops an emulator, never ends a process by its name, and records no screen text, logcat, prompt,
# transcript or other value of the owner's: its evidence holds the run log's last $WatchdogTailLines lines, which the
# scripts write without such values, and the answers of its own probes.

# The environment variable that names the run log in a watched run, and the one that names the controller's alert folder.
$WatchdogLogVariable = 'KESTREL_WATCH_LOG'
$WatchdogAlertVariable = 'KESTREL_ALERT_DIR'
# The exit code of a run that the watchdog stopped; no script ends with it otherwise.
$WatchdogStallExitCode = 20
$WatchdogDefaultMinutes = 10
$WatchdogProbeSeconds = 30
$WatchdogConfirmSeconds = 30
$WatchdogSilentChecks = 2
# How long a stopping run has to end by itself, how long a process may stay at the end of the run's tree while the run
# stops, and how often the watchdog looks at the tree then (Stop-WatchedRun).
$WatchdogGraceSeconds = 180
$WatchdogLeafSeconds = 30
$WatchdogRoundSeconds = 5
$WatchdogTailLines = 40
# How long the owner may take to answer a prompt (Read-OwnerAnswer).
$WatchdogOwnerMinutes = 60
# How often a long loop prints a progress line (Write-RunProgress).
$WatchdogProgressSeconds = 120

# The scripts that use a device but need no watchdog, each with the reason: each is a short step whose own limits bound
# it, which the long scripts run inside their watched runs. Every other script that uses a device starts with the entry
# point above (scripts\tests\Watchdog.Tests.ps1 checks it).
function Get-ShortDeviceScripts {
    @{
        'accessibility-settings.ps1' = 'one read or write of the accessibility settings'
        'cold-boot.ps1' = 'one cold boot, which its own limits bound'
        'hook.ps1' = 'one hook call'
        'install.ps1' = 'one build and install'
        'push-models.ps1' = 'one copy of the models'
        'start-emulator.ps1' = 'one start of the emulator, which waits at most 5 minutes for its boot'
        'stop-emulator.ps1' = 'one close of the emulator'
    }
}

# The run's side -------------------------------------------------------------------------------------------------------

# The folder through which a watched run talks to its watchdog (<run log>.watch), or $null outside a watched run.
function Get-WatchFolder {
    $log = [Environment]::GetEnvironmentVariable($WatchdogLogVariable)
    if (-not $log) { return $null }
    $folder = "$log.watch"
    if (Test-Path -LiteralPath $folder -PathType Container) { $folder } else { $null }
}

# Whether this process runs inside a watched run, so that a long script runs its work directly.
function Test-WatchedRun { $null -ne (Get-WatchFolder) }

# Tells the watchdog of this run, until Close-WatchNotice or for at most $Minutes, that the run is expected to print
# nothing ($Quiet), that the devices $Offline may not answer (which makes the run quiet too), or that the files
# $ProgressPath (paths with wildcards; a folder stands for every file below it) count as the run's progress. A notice
# that is still open after $Minutes stalls the run. Returns the notice, or $null outside a watched run, where it does
# nothing.
function Open-WatchNotice {
    param(
        [Parameter(Mandatory = $true)][string]$Reason,
        [Parameter(Mandatory = $true)][ValidateRange(1, 1440)][int]$Minutes,
        [switch]$Quiet,
        [string[]]$Offline = @(),
        [string[]]$ProgressPath = @()
    )
    $folder = Get-WatchFolder
    if (-not $folder) { return $null }
    $opened = ConvertTo-UnixSeconds ([DateTime]::UtcNow)
    $notice = [ordered]@{
        reason = $Reason
        opened = $opened
        deadline = $opened + $Minutes * 60
        quiet = ([bool]$Quiet -or @($Offline).Count -gt 0)
        offline = @($Offline)
        progress = @($ProgressPath)
    }
    $path = Join-Path $folder "notice-$([guid]::NewGuid().ToString('N')).json"
    # The watchdog reads only whole notices: the file gets its name once it is written.
    [IO.File]::WriteAllText("$path.part", (ConvertTo-Json -InputObject $notice -Depth 3), [Text.UTF8Encoding]::new($false))
    [IO.File]::Move("$path.part", $path)
    $path
}

function Close-WatchNotice([string]$Notice) {
    if ($Notice) { Remove-Item -LiteralPath $Notice -Force -ErrorAction SilentlyContinue }
}

# Asks the owner $Prompt and returns his answer; in a watched run, the wait is a quiet notice of $WatchdogOwnerMinutes,
# which leaves the prompt's text out of the watchdog's evidence.
function Read-OwnerAnswer([string]$Prompt) {
    $notice = Open-WatchNotice -Reason "the owner's answer to a prompt" -Minutes $WatchdogOwnerMinutes -Quiet
    try { Read-Host $Prompt } finally { Close-WatchNotice $notice }
}

# Prints $Text when the last line that this function printed in this script is $WatchdogProgressSeconds old or older,
# so that a long loop that otherwise prints nothing shows its progress, to the operator and to the watchdog's silence
# rule, without a line for each of its items. $Text must hold no value of the owner's, only counts and names.
function Write-RunProgress([string]$Text) {
    $now = [DateTime]::UtcNow
    $shown = $script:RunProgressShown
    if ($null -ne $shown -and ($now - $shown).TotalSeconds -lt $WatchdogProgressSeconds) { return }
    $script:RunProgressShown = $now
    Write-Host $Text
}

function ConvertTo-UnixSeconds([DateTime]$Time) { [math]::Round(($Time.ToUniversalTime() - [DateTime]::new(1970, 1, 1, 0, 0, 0, [DateTimeKind]::Utc)).TotalSeconds, 3) }
function ConvertFrom-UnixSeconds([double]$Seconds) { [DateTime]::new(1970, 1, 1, 0, 0, 0, [DateTimeKind]::Utc).AddSeconds($Seconds) }

# The watchdog's side: the start --------------------------------------------------------------------------------------

# The interval between the watchdog's checks: 10 to 15 minutes for a real run, and 1 or 2 only with $ProofInterval, for
# a proof of the watchdog. $null gives $WatchdogDefaultMinutes.
function Get-WatchInterval([Nullable[int]]$Minutes, [switch]$ProofInterval) {
    if ($null -eq $Minutes) { $Minutes = $WatchdogDefaultMinutes }
    if ($ProofInterval) {
        if ($Minutes -lt 1 -or $Minutes -gt 2) { throw "-ProofInterval allows a watch interval of 1 or 2 minutes, for a proof of the watchdog, not $Minutes." }
    } elseif ($Minutes -lt 10 -or $Minutes -gt 15) {
        throw "-WatchIntervalMinutes must be 10 to 15 for a real run, not $Minutes; a proof of the watchdog may use 1 or 2 with -ProofInterval."
    }
    [TimeSpan]::FromMinutes($Minutes)
}

# The watchdog's times: the interval between checks and the fixed times of the stall rule and the stop. The tests give
# shorter ones.
function New-WatchTiming([TimeSpan]$Interval) {
    [pscustomobject]@{
        Interval = $Interval
        Confirm = [TimeSpan]::FromSeconds($WatchdogConfirmSeconds)
        Grace = [TimeSpan]::FromSeconds($WatchdogGraceSeconds)
        Leaf = [TimeSpan]::FromSeconds($WatchdogLeafSeconds)
        Round = [TimeSpan]::FromSeconds($WatchdogRoundSeconds)
        Poll = [TimeSpan]::FromMilliseconds(250)
    }
}

# $Value as a PowerShell literal that gives the same value to a script's parameter: a string, a number, a switch or
# boolean, an enumeration's value, $null, or a list of these. Throws for any other type.
function ConvertTo-WatchLiteral($Value) {
    if ($null -eq $Value) { return '$null' }
    if ($Value -is [System.Management.Automation.SwitchParameter] -or $Value -is [bool]) { if ($Value) { return '$true' } else { return '$false' } }
    # An enumeration's value, such as that of -ErrorAction, binds from its name.
    if ($Value -is [Enum]) { return ConvertTo-WatchLiteral $Value.ToString() }
    if ($Value -is [string] -or $Value -is [char]) {
        # PowerShell also ends a single-quoted string at the typographic single quotes, so they are doubled too.
        return "'" + ("$Value" -replace "(['\u2018\u2019\u201A\u201B])", '$1$1') + "'"
    }
    if ($Value -is [int] -or $Value -is [long] -or $Value -is [double] -or $Value -is [decimal] -or $Value -is [single]) {
        return [Convert]::ToString($Value, [Globalization.CultureInfo]::InvariantCulture)
    }
    if ($Value -is [System.Collections.IList]) { return '@(' + ((@($Value) | ForEach-Object { ConvertTo-WatchLiteral $_ }) -join ', ') + ')' }
    throw "The watchdog cannot pass a value of the type $($Value.GetType().FullName) to a watched run."
}

# The PowerShell command that runs the script $Script with $Parameters (a script's $PSBoundParameters) and ends the
# process with the exit code that the script leaves, as a call of the script from a prompt leaves it in $LASTEXITCODE;
# a script that ends with an error, or that a stop such as Ctrl+C ends, ends the process with 1.
function Format-WatchedCommand([string]$Script, [System.Collections.IDictionary]$Parameters) {
    $words = @(foreach ($name in @($Parameters.Keys)) { "-${name}:$(ConvertTo-WatchLiteral $Parameters[$name])" })
    $call = (@("& $(ConvertTo-WatchLiteral $Script)") + $words) -join ' '
    # A stopped pipeline ends the process with the code that SetShouldExit gives, and skips the 'exit' after it.
    "`$code = 1; try { `$global:LASTEXITCODE = 0; $call; `$code = `$LASTEXITCODE } catch { [Console]::Error.WriteLine((`$_ | Out-String)); `$code = 1 } finally { `$Host.SetShouldExit(`$code) }; exit `$code"
}

# A new run log in $Folder for the script $Script: <script>-<time>-<this process's ID>.log, with -2, -3 and so on after
# the ID when this process started another run of the script in the same second.
function New-RunLogPath([string]$Script, [string]$Folder) {
    New-Item -ItemType Directory -Force -Path $Folder | Out-Null
    $base = Join-Path (Resolve-Path -LiteralPath $Folder).ProviderPath ('{0}-{1}-{2}' -f [IO.Path]::GetFileNameWithoutExtension($Script),
        (Get-Date).ToString('yyyyMMdd-HHmmss', [Globalization.CultureInfo]::InvariantCulture), $PID)
    $path = "$base.log"
    for ($number = 2; (Test-Path -LiteralPath $path) -or (Test-Path -LiteralPath "$path.watch"); $number++) { $path = "$base-$number.log" }
    $path
}

# Starts the PowerShell command $Command in this PowerShell's program, as a child process on this console, with
# KESTREL_WATCH_LOG set to $LogPath and its output, the error output too and that of every program that it starts,
# written to $LogPath. cmd.exe writes the file, so a program that writes to the console directly, as java.exe and
# Gradle do, writes into the log too; the child keeps the console's input, so the owner can answer its prompts. The
# command reaches the child encoded, through scripts\lib\WatchedRun.ps1. Returns the process of cmd.exe, whose exit code
# is the command's.
function Start-WatchedChild([string]$Command, [string]$LogPath) {
    $shell = (Get-Process -Id $PID).Path
    $launcher = Join-Path $PSScriptRoot 'WatchedRun.ps1'
    # cmd.exe would read these characters in the command line that it runs.
    foreach ($path in $LogPath, $shell, $launcher) { if ($path -match '[%^&|<>"!]') { throw "The watchdog cannot run with the path $path, which cmd.exe would change." } }
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($Command))
    $arguments = '/d /s /c ""{0}" -NoProfile -ExecutionPolicy Bypass -File "{1}" {2} > "{3}" 2>&1"' -f $shell, $launcher, $encoded, $LogPath
    # cmd.exe accepts a command line of at most 8191 characters.
    if ($arguments.Length -gt 8000) { throw "The watched run's command is too long for cmd.exe ($($arguments.Length) characters)." }
    $info = [Diagnostics.ProcessStartInfo]::new((Join-Path $env:SystemRoot 'System32\cmd.exe'), $arguments)
    $info.UseShellExecute = $false
    $info.WorkingDirectory = (Get-Location -PSProvider FileSystem).ProviderPath
    $info.EnvironmentVariables[$WatchdogLogVariable] = $LogPath
    $process = [Diagnostics.Process]::Start($info)
    # The handle keeps the exit code readable after the process ends.
    $null = $process.Handle
    $process
}

# Starts the watched run of $Script with $Parameters, its log in $LogFolder, and returns the run: the script, the log,
# the folder of its notices, the paths of its evidence and its journal of checks, and its process.
function Start-WatchedRun([string]$Script, [System.Collections.IDictionary]$Parameters, [string]$LogFolder) {
    $log = New-RunLogPath -Script $Script -Folder $LogFolder
    $folder = "$log.watch"
    New-Item -ItemType Directory -Path $folder | Out-Null
    $process = Start-WatchedChild -Command (Format-WatchedCommand -Script $Script -Parameters $Parameters) -LogPath $log
    [pscustomobject]@{ Script = $Script; Log = $log; Folder = $folder; Evidence = "$log.stall.txt"; Journal = "$log.checks.txt"; Process = $process }
}

# The entry point of every long device script (see the top of this file): runs $Script with $Parameters as a watched run
# that watches the devices $Serial, and returns the run's exit code, or $WatchdogStallExitCode when it stalled.
# $WatchIntervalMinutes and $ProofInterval are the script's own parameters (Get-WatchInterval); the log goes to
# run-logs\ in the repository of $Script.
function Invoke-WatchedRun {
    param(
        [Parameter(Mandatory = $true)][string]$Script,
        [System.Collections.IDictionary]$Parameters = @{},
        [string[]]$Serial = @(),
        [Nullable[int]]$WatchIntervalMinutes,
        [switch]$ProofInterval
    )
    $timing = New-WatchTiming -Interval (Get-WatchInterval -Minutes $WatchIntervalMinutes -ProofInterval:$ProofInterval)
    # The probes use the SDK's adb.
    Use-KestrelToolchain
    $folder = Join-Path (Split-Path -Parent (Split-Path -Parent $Script)) 'run-logs'
    $run = Start-WatchedRun -Script $Script -Parameters $Parameters -LogFolder $folder
    (Watch-Run -Run $run -Serial @($Serial | Where-Object { $_ } | Select-Object -Unique) -Timing $timing).ExitCode
}

# The watchdog's side: the probes -------------------------------------------------------------------------------------

# How a timed call of adb went, for the evidence: its answer's first line and its time, or that it did not answer.
function Format-ProbeAnswer($Call, [double]$Seconds) {
    if (-not $Call.Completed) { return "no answer within $WatchdogProbeSeconds s" }
    $first = @("$($Call.Output)" -split '\r?\n' | Where-Object { $_.Trim() })
    $text = if ($first) { "'$($first[0].Trim())'" } else { 'nothing' }
    "exit code $($Call.ExitCode), $text, in $([math]::Round($Seconds, 1)) s"
}

# Asks adb whether the device $Serial answers: 'get-state' must give 'device', and then 'shell echo' its word, each within
# $WatchdogProbeSeconds. Returns the reading: Serial, Answered and Text.
function Read-WatchDevice([string]$Serial) {
    $adb = Get-Adb
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $state = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $Serial, 'get-state' -TimeoutSeconds $WatchdogProbeSeconds
    $text = "get-state: $(Format-ProbeAnswer $state $watch.Elapsed.TotalSeconds)"
    $answered = $false
    if ($state.Completed -and $state.ExitCode -eq 0 -and "$($state.Output)".Trim() -eq 'device') {
        $watch.Restart()
        $echo = Invoke-TimedProcess -FilePath $adb -ArgumentList '-s', $Serial, 'shell', 'echo kestrel-watchdog' -TimeoutSeconds $WatchdogProbeSeconds
        $text += "; shell echo: $(Format-ProbeAnswer $echo $watch.Elapsed.TotalSeconds)"
        $answered = $echo.Completed -and $echo.ExitCode -eq 0 -and "$($echo.Output)".Trim() -eq 'kestrel-watchdog'
    } else {
        $text += '; shell echo: not asked'
    }
    [pscustomobject]@{ Serial = $Serial; Answered = $answered; Text = $text }
}

# The counts of $Threads (objects with ThreadState and WaitReason, as System.Diagnostics.ProcessThread has them) by state,
# and for waiting threads by the reason of the wait, as 'Wait/Suspended' = 297.
function Get-ThreadStateCounts($Threads) {
    $counts = [ordered]@{}
    foreach ($thread in @($Threads)) {
        $key = if ("$($thread.ThreadState)" -eq 'Wait') { "Wait/$($thread.WaitReason)" } else { "$($thread.ThreadState)" }
        if ($counts.Contains($key)) { $counts[$key]++ } else { $counts[$key] = 1 }
    }
    $counts
}

# Whether a process is suspended: it has threads, and every one of them waits with the reason Suspended, as qemu's did
# when the crash reporter had suspended it.
function Test-ThreadsSuspended($Counts) {
    $total = 0
    foreach ($value in $Counts.Values) { $total += $value }
    $total -gt 0 -and $Counts.Contains('Wait/Suspended') -and $Counts['Wait/Suspended'] -eq $total
}

# Reads the qemu process of the emulator $Serial (emulator-<port>): the process that listens on its console port.
# Returns the reading: Serial, Suspended and Text (the process's name, ID, start, CPU time and its threads' states), or
# $null for a serial that is no emulator.
function Read-WatchEmulator([string]$Serial) {
    if ($Serial -notmatch '^emulator-(\d+)$') { return $null }
    $port = [int]$Matches[1]
    $listener = @(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) | Select-Object -First 1
    $process = if ($listener) { Get-Process -Id $listener.OwningProcess -ErrorAction SilentlyContinue }
    if (-not $process) { return [pscustomobject]@{ Serial = $Serial; Suspended = $false; Text = "no process listens on port $port" } }
    $threads = @(foreach ($thread in $process.Threads) {
            $state = "$($thread.ThreadState)"
            [pscustomobject]@{ ThreadState = $state; WaitReason = $(if ($state -eq 'Wait') { "$($thread.WaitReason)" }) }
        })
    $counts = Get-ThreadStateCounts $threads
    $text = "$($process.ProcessName) (process $($process.Id), started $(Format-WatchTime $process.StartTime), CPU time $($process.TotalProcessorTime)): " +
        "$($threads.Count) threads, $((@($counts.Keys | ForEach-Object { "$_ $($counts[$_])" })) -join ', ')"
    [pscustomobject]@{ Serial = $Serial; Suspended = (Test-ThreadsSuspended $counts); Text = $text }
}

# 'adb devices -l' within $WatchdogProbeSeconds, for the evidence.
function Read-WatchAdbDevices {
    $call = Invoke-TimedProcess -FilePath (Get-Adb) -ArgumentList 'devices', '-l' -TimeoutSeconds $WatchdogProbeSeconds
    if ($call.Completed) { "$($call.Output)".TrimEnd() } else { "no answer within $WatchdogProbeSeconds s" }
}

# The probes that Watch-Run uses; the tests give their own.
function New-WatchProbes {
    [pscustomobject]@{
        Device = { param($Serial) Read-WatchDevice -Serial $Serial }
        Emulator = { param($Serial) Read-WatchEmulator -Serial $Serial }
        Devices = { Read-WatchAdbDevices }
    }
}

# $Span in words: whole minutes as minutes, anything else as seconds.
function Format-WatchSpan([TimeSpan]$Span) {
    if ($Span.TotalMinutes -ge 1 -and $Span.TotalMinutes -eq [math]::Floor($Span.TotalMinutes)) { "$($Span.TotalMinutes) minutes" } else { "$([math]::Round($Span.TotalSeconds, 1)) s" }
}

function Format-WatchTime([DateTime]$Time) { $Time.ToLocalTime().ToString('yyyy-MM-dd HH:mm:ss', [Globalization.CultureInfo]::InvariantCulture) }

# The watchdog's side: the stall rule ---------------------------------------------------------------------------------

# The notices in the run's folder $Folder: Reason, Deadline (UTC), Quiet, Offline and Progress. A notice that its run
# closes while the watchdog reads it is left out.
function Read-WatchNotices([string]$Folder) {
    foreach ($file in @(Get-ChildItem -LiteralPath $Folder -Filter 'notice-*.json' -File -ErrorAction SilentlyContinue | Where-Object { $_.Extension -eq '.json' })) {
        try { $data = [IO.File]::ReadAllText($file.FullName) | ConvertFrom-Json } catch { continue }
        [pscustomobject]@{
            Reason = "$($data.reason)"
            Deadline = ConvertFrom-UnixSeconds ([double]$data.deadline)
            Quiet = [bool]$data.quiet
            Offline = @($data.offline | Where-Object { $_ })
            Progress = @($data.progress | Where-Object { $_ })
        }
    }
}

# The first notice that is still open after its time limit, or $null.
function Get-OverranNotice($Notices, [DateTime]$Now) {
    @($Notices | Where-Object { $_.Deadline -lt $Now }) | Select-Object -First 1
}

# The watched devices that no open notice expects offline.
function Get-WatchProbeSerials([string[]]$Serial, $Notices) {
    $offline = @($Notices | ForEach-Object { $_.Offline })
    @($Serial | Where-Object { $_ -and $_ -notin $offline })
}

# Reads each device of $Serial with the probes: Serial, Device (Read-WatchDevice) and Emulator (Read-WatchEmulator).
function Read-WatchHealth([string[]]$Serial, $Probes) {
    foreach ($device in $Serial) {
        [pscustomobject]@{ Serial = $device; Device = (& $Probes.Device $device); Emulator = (& $Probes.Emulator $device) }
    }
}

# The first failure in $Readings: Signal (emulator-suspended or device-unanswered), Serial and Detail; or $null.
function Get-WatchHealthFailure($Readings) {
    foreach ($reading in @($Readings)) {
        if ($reading.Emulator -and $reading.Emulator.Suspended) {
            return [pscustomobject]@{ Signal = 'emulator-suspended'; Serial = $reading.Serial; Detail = $reading.Emulator.Text }
        }
        if (-not $reading.Device.Answered) {
            return [pscustomobject]@{ Signal = 'device-unanswered'; Serial = $reading.Serial; Detail = $reading.Device.Text }
        }
    }
    $null
}

# The run's progress at a check: the bytes of its log that the watchdog has read, and the number and newest write time of
# the files that the open notices name as progress.
function Get-WatchProgress([long]$LogBytes, $Notices) {
    $files = @(foreach ($pattern in @($Notices | ForEach-Object { $_.Progress })) {
            foreach ($item in @(Get-Item -Path $pattern -Force -ErrorAction SilentlyContinue)) {
                if ($item.PSIsContainer) { Get-ChildItem -LiteralPath $item.FullName -Recurse -File -Force -ErrorAction SilentlyContinue } else { $item }
            }
        })
    # The ticks as whole numbers: Measure-Object would give a double, which drops the last digits.
    $newest = [long]0
    foreach ($file in $files) { if ($file.LastWriteTimeUtc.Ticks -gt $newest) { $newest = $file.LastWriteTimeUtc.Ticks } }
    "log=$LogBytes files=$($files.Count) newest=$newest"
}

# The silence rule over $State (Progress, the last check's progress, and Silent, the checks without progress in a row):
# a check without progress counts one more, and one with progress, or while a notice expects the run to be quiet ($Quiet),
# starts the count again. Returns whether the run has made no progress at $WatchdogSilentChecks checks in a row.
function Step-WatchSilence($State, [string]$Progress, [bool]$Quiet) {
    if ($Quiet -or $Progress -ne $State.Progress) { $State.Silent = 0 } else { $State.Silent++ }
    $State.Progress = $Progress
    $State.Silent -ge $WatchdogSilentChecks
}

function New-WatchStall([string]$Signal, [string]$Serial, [string]$Detail, $Check) {
    [pscustomobject]@{ Signal = $Signal; Serial = $Serial; Detail = $Detail; Check = $Check }
}

# One check of the run, by the rule at the top of this file, with its line in the run's journal (Add-WatchJournal).
# Returns the stall, or $null when the run goes on, also when it ended during the check. $State keeps the silence rule's
# count between checks.
function Invoke-WatchCheck($Run, [string[]]$Serial, $State, $Timing, $Tail, [scriptblock]$Echo, $Probes) {
    $check = [pscustomobject]@{
        Time = [DateTime]::UtcNow; Notices = @(Read-WatchNotices $Run.Folder); Readings = @(); ConfirmTime = $null; Confirmation = @(); Progress = $null
    }
    $stall = Find-WatchStall -Run $Run -Serial $Serial -State $State -Timing $Timing -Tail $Tail -Echo $Echo -Probes $Probes -Check $check
    Add-WatchJournal -Run $Run -Check $check -State $State -Stall $stall
    $stall
}

# The rule of Invoke-WatchCheck over the check $Check, which it fills with what it read.
function Find-WatchStall($Run, [string[]]$Serial, $State, $Timing, $Tail, [scriptblock]$Echo, $Probes, $Check) {
    $check = $Check
    $overran = Get-OverranNotice -Notices $check.Notices -Now $check.Time
    if ($overran) { return New-WatchStall 'notice-overran' '' "$($overran.Reason) was to end by $(Format-WatchTime $overran.Deadline)" $check }
    $probed = @(Get-WatchProbeSerials -Serial $Serial -Notices $check.Notices)
    $check.Readings = @(Read-WatchHealth -Serial $probed -Probes $Probes)
    if (Get-WatchHealthFailure $check.Readings) {
        # One slow answer stalls nothing: the watchdog asks again after a pause, unless the run ends meanwhile.
        if (Wait-WatchedProcess -Run $Run -Tail $Tail -Echo $Echo -Until ([DateTime]::UtcNow + $Timing.Confirm) -Poll $Timing.Poll) { return $null }
        $check.ConfirmTime = [DateTime]::UtcNow
        $check.Confirmation = @(Read-WatchHealth -Serial $probed -Probes $Probes)
        $failure = Get-WatchHealthFailure $check.Confirmation
        if ($failure) { return New-WatchStall $failure.Signal $failure.Serial $failure.Detail $check }
    }
    Send-WatchOutput -Tail $Tail -Echo $Echo
    $quiet = @($check.Notices | Where-Object { $_.Quiet }).Count -gt 0
    $check.Progress = Get-WatchProgress -LogBytes $Tail.Read -Notices $check.Notices
    if (Step-WatchSilence -State $State -Progress $check.Progress -Quiet $quiet) {
        $silence = Format-WatchSpan ([TimeSpan]::FromTicks($Timing.Interval.Ticks * $WatchdogSilentChecks))
        return New-WatchStall 'run-silent' '' "the run made no progress at $WatchdogSilentChecks checks in a row (for at least $silence), and its devices answered" $check
    }
    $null
}

# The readings $Readings in short, for the journal: each device, whether it answered, and whether its qemu was suspended.
function Format-WatchReadings($Readings) {
    if (-not $Readings) { return 'no device was to answer' }
    (@(foreach ($reading in $Readings) {
                $device = if ($reading.Device.Answered) { 'answered' } else { 'did not answer' }
                $qemu = if (-not $reading.Emulator) { '' } elseif ($reading.Emulator.Suspended) { ', qemu suspended' } else { ', qemu not suspended' }
                "$($reading.Serial) $device$qemu"
            })) -join ', '
}

# Appends the check $Check to the run's journal <run log>.checks.txt: its time, the devices at the check and at the
# confirmation, the open notices, the run's progress, the silence rule's count and the stall, if any. It holds no
# value of the owner's.
function Add-WatchJournal($Run, $Check, $State, $Stall) {
    $parts = @("devices: $(Format-WatchReadings $Check.Readings)")
    if ($Check.ConfirmTime) { $parts += "confirmation: $(Format-WatchReadings $Check.Confirmation)" }
    $parts += "notices: $(@($Check.Notices).Count)"
    if ($null -ne $Check.Progress) { $parts += "progress: $($Check.Progress)"; $parts += "checks without progress: $($State.Silent)" }
    $parts += "stall: $(if ($Stall) { Format-WatchStall $Stall } else { 'none' })"
    [IO.File]::AppendAllText($Run.Journal, "$(Format-WatchTime $Check.Time) $($parts -join '; ')`n", [Text.UTF8Encoding]::new($false))
}

# The watchdog's side: the run's output --------------------------------------------------------------------------------

# Reads the run log $Path as it grows, for Send-WatchOutput: Read, the bytes read so far; Grew, when it last grew.
function New-WatchTail([string]$Path) {
    [pscustomobject]@{
        Path = $Path; Stream = $null; Decoder = [Console]::OutputEncoding.GetDecoder(); Buffer = New-Object byte[] 65536
        Read = [long]0; Grew = $null; LineEnded = $true
    }
}

# Shows on the console, through $Echo, what the run wrote to its log since the last call.
function Send-WatchOutput($Tail, [scriptblock]$Echo) {
    if (-not $Tail.Stream) {
        if (-not (Test-Path -LiteralPath $Tail.Path)) { return }
        $Tail.Stream = [IO.FileStream]::new($Tail.Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]'ReadWrite, Delete')
    }
    while (($count = $Tail.Stream.Read($Tail.Buffer, 0, $Tail.Buffer.Length)) -gt 0) {
        $Tail.Read += $count
        $Tail.Grew = [DateTime]::UtcNow
        $chars = New-Object char[] ($Tail.Decoder.GetCharCount($Tail.Buffer, 0, $count))
        $length = $Tail.Decoder.GetChars($Tail.Buffer, 0, $count, $chars, 0)
        if ($length -gt 0) {
            $text = [string]::new($chars, 0, $length)
            & $Echo $text
            $Tail.LineEnded = $text.EndsWith("`n")
        }
    }
}

# Shows the watchdog's own line $Text on the console, on a line of its own.
function Write-WatchLine($Tail, [scriptblock]$Echo, [string]$Text) {
    if (-not $Tail.LineEnded) { & $Echo "`n" }
    & $Echo "$Text`n"
    $Tail.LineEnded = $true
}

# The last $Count lines of the file $Path, read from its end only.
function Get-FileTail([string]$Path, [int]$Count) {
    if (-not (Test-Path -LiteralPath $Path)) { return @() }
    $stream = [IO.FileStream]::new($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]'ReadWrite, Delete')
    try {
        $size = [math]::Min($stream.Length, 1MB)
        $null = $stream.Seek(-$size, [IO.SeekOrigin]::End)
        $bytes = New-Object byte[] $size
        $read = 0
        while ($read -lt $size) {
            $got = $stream.Read($bytes, $read, $size - $read)
            if ($got -le 0) { break }
            $read += $got
        }
    } finally {
        $stream.Dispose()
    }
    $lines = @([Console]::OutputEncoding.GetString($bytes, 0, $read) -split '\r?\n')
    # A log that ends with a line break has an empty last part, which is no line.
    if ($lines.Count -gt 0 -and $lines[-1] -eq '') { $lines = @($lines | Select-Object -First ($lines.Count - 1)) }
    @($lines | Select-Object -Last $Count)
}

# Waits until the run's process ends or until $Until (UTC), and shows its output meanwhile. Returns whether it ended.
function Wait-WatchedProcess($Run, $Tail, [scriptblock]$Echo, [DateTime]$Until, [TimeSpan]$Poll) {
    while ($true) {
        Send-WatchOutput -Tail $Tail -Echo $Echo
        if ($Run.Process.HasExited) { return $true }
        $left = ($Until - [DateTime]::UtcNow).TotalMilliseconds
        if ($left -le 0) { return $false }
        $null = $Run.Process.WaitForExit([int][math]::Max(1, [math]::Min($Poll.TotalMilliseconds, $left)))
    }
}

# The watchdog's side: the stall -----------------------------------------------------------------------------------------

function Format-WatchStall($Stall) {
    if ($Stall.Serial) { "$($Stall.Signal) on $($Stall.Serial)" } else { $Stall.Signal }
}

# Writes the evidence of the stall to the run's evidence file: the time, the signal, the run, its log's size and last
# growth, the open notices, 'adb devices', the probes at the check and at the confirmation, and the log's last
# $WatchdogTailLines lines.
function Write-WatchEvidence($Run, $Stall, [string[]]$Serial, $Timing, $Tail, $Probes) {
    $check = $Stall.Check
    $lines = [System.Collections.Generic.List[string]]::new()
    $lines.Add("Kestrel's watchdog found a stalled run at $(Format-WatchTime ([DateTime]::UtcNow)).")
    $lines.Add("signal: $(Format-WatchStall $Stall): $($Stall.Detail)")
    $lines.Add("script: $($Run.Script)")
    $lines.Add("devices watched: $(if ($Serial) { $Serial -join ', ' } else { 'none' }); checks every $(Format-WatchSpan $Timing.Interval)")
    $grew = if ($Tail.Grew) { Format-WatchTime $Tail.Grew } else { 'never' }
    $lines.Add("run log: $($Run.Log), $($Tail.Read) bytes, last grew at $grew; the checks before: $($Run.Journal)")
    $lines.Add('notices open at the check:')
    if (-not $check.Notices) { $lines.Add('  none') }
    foreach ($notice in $check.Notices) {
        $kinds = @(if ($notice.Quiet) { 'quiet' }; if ($notice.Offline) { "offline: $($notice.Offline -join ', ')" }; if ($notice.Progress) { "progress: $($notice.Progress -join ', ')" })
        $lines.Add("  $($notice.Reason), until $(Format-WatchTime $notice.Deadline)$(if ($kinds) { " ($($kinds -join '; '))" })")
    }
    $lines.Add('adb devices -l:')
    foreach ($line in @("$(& $Probes.Devices)" -split '\r?\n')) { $lines.Add("  $line") }
    foreach ($round in @(@{ Name = 'the check'; Time = $check.Time; Readings = $check.Readings }, @{ Name = 'the confirmation'; Time = $check.ConfirmTime; Readings = $check.Confirmation })) {
        if (-not $round.Time) { continue }
        $lines.Add("probes at $($round.Name) ($(Format-WatchTime $round.Time)):")
        if (-not $round.Readings) { $lines.Add('  none: no device was to answer') }
        foreach ($reading in $round.Readings) {
            $lines.Add("  $($reading.Serial): $($reading.Device.Text)")
            if ($reading.Emulator) { $lines.Add("  $($reading.Serial) qemu: $($reading.Emulator.Text)") }
        }
    }
    $lines.Add("the run log's last $WatchdogTailLines lines:")
    foreach ($line in Get-FileTail -Path $Run.Log -Count $WatchdogTailLines) { $lines.Add("| $line") }
    [IO.File]::WriteAllText($Run.Evidence, (($lines -join "`n") + "`n"), [Text.UTF8Encoding]::new($false))
}

# Writes the alert file of the stall into the folder that KESTREL_ALERT_DIR names, when it names one, and returns its
# path, or $null.
function Write-WatchAlert($Run, $Stall) {
    $folder = [Environment]::GetEnvironmentVariable($WatchdogAlertVariable)
    if (-not $folder) { return $null }
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    $name = '{0}-{1}-{2}.txt' -f (Get-Date).ToString('yyyyMMdd-HHmmss', [Globalization.CultureInfo]::InvariantCulture), [IO.Path]::GetFileNameWithoutExtension($Run.Script), $Run.Process.Id
    $path = Join-Path $folder $name
    $text = "STALLED: $(Format-WatchStall $Stall); evidence: $($Run.Evidence)`nscript: $($Run.Script)`nrun log: $($Run.Log)`ntime: $(Format-WatchTime ([DateTime]::UtcNow))`n"
    [IO.File]::WriteAllText($path, $text, [Text.UTF8Encoding]::new($false))
    $path
}

# The processes of the run's tree, from Windows' table of processes (Get-ProcessTree).
function Get-WatchRunTree($Run) { @(Get-ProcessTree -Processes (Get-CimInstance Win32_Process) -Id $Run.Process.Id) }

# Whether the process $Process is an emulator's, which the watchdog never ends.
function Test-EmulatorImage($Process) { "$($Process.Name)" -like 'emulator*.exe' -or "$($Process.Name)" -like 'qemu-system*' }

# The processes at the end of the run's tree $Tree, below cmd.exe and the shell that runs the script: those without a
# child other than a console host (conhost.exe), without the console hosts themselves and without emulators.
function Get-WatchLeaves($Tree, [int]$RootId) {
    $depth = @{}
    $parents = @{}
    foreach ($process in $Tree) {
        $depth[$process.ProcessId] = if ($process.ProcessId -eq $RootId) { 0 } else { $depth[$process.ParentProcessId] + 1 }
        if ("$($process.Name)" -ne 'conhost.exe') { $parents[$process.ParentProcessId] = $true }
    }
    @($Tree | Where-Object { $depth[$_.ProcessId] -ge 2 -and -not $parents[$_.ProcessId] -and "$($_.Name)" -ne 'conhost.exe' -and -not (Test-EmulatorImage $_) })
}

# Stops the stalled run. First it asks the run to stop: every $Timing.Round it ends, by ID, each process at the end of
# the run's tree (Get-WatchLeaves) that has been there for $Timing.Leaf, those that are there at the stall at once, so
# that a call that waits without an end, such as adb on a frozen device or Gradle, returns and the script goes on to its
# finally blocks, which put the device back. With $Interrupted, after a stop such as Ctrl+C, which reached the run too and
# so asked it already, it ends no process at the end of the tree, so that the run's own restores keep their calls. When
# the run has not ended after $Timing.Grace, it ends the run's whole tree, by ID, but no emulator. Returns what happened:
# EndedItself (so its finally blocks ran), Seconds, ExitCode, Ended (the processes that it ended at the end of the tree),
# Killed (those of the tree that it ended after the grace) and Spared (emulators in the tree, left running).
function Stop-WatchedRun($Run, $Tail, [scriptblock]$Echo, $Timing, [switch]$Interrupted) {
    $started = [DateTime]::UtcNow
    $seen = @{}
    $ended = [System.Collections.Generic.List[string]]::new()
    $killed = [System.Collections.Generic.List[string]]::new()
    $spared = [System.Collections.Generic.List[string]]::new()
    $first = $true
    while (-not $Run.Process.HasExited -and ([DateTime]::UtcNow - $started) -lt $Timing.Grace) {
        $now = [DateTime]::UtcNow
        $leaves = if ($Interrupted) { @() } else { Get-WatchLeaves -Tree (Get-WatchRunTree $Run) -RootId $Run.Process.Id }
        foreach ($leaf in $leaves) {
            $key = "$($leaf.ProcessId)/$($leaf.CreationDate.Ticks)"
            if (-not $seen.ContainsKey($key)) { $seen[$key] = if ($first) { [DateTime]::MinValue } else { $now } }
            if ($now - $seen[$key] -ge $Timing.Leaf) {
                Stop-Process -Id $leaf.ProcessId -Force -ErrorAction SilentlyContinue
                $ended.Add("$($leaf.Name) ($($leaf.ProcessId))")
            }
        }
        $first = $false
        $until = [DateTime]::UtcNow + $Timing.Round
        $deadline = $started + $Timing.Grace
        if ($deadline -lt $until) { $until = $deadline }
        $null = Wait-WatchedProcess -Run $Run -Tail $Tail -Echo $Echo -Until $until -Poll $Timing.Poll
    }
    $endedItself = $Run.Process.HasExited
    if (-not $endedItself) {
        $tree = @(Get-WatchRunTree $Run)
        # Children before their parents, so that no parent starts a new child meanwhile.
        [array]::Reverse($tree)
        foreach ($process in $tree) {
            if (Test-EmulatorImage $process) { $spared.Add("$($process.Name) ($($process.ProcessId))"); continue }
            Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue
            $killed.Add("$($process.Name) ($($process.ProcessId))")
        }
        $null = $Run.Process.WaitForExit(10000)
    }
    Send-WatchOutput -Tail $Tail -Echo $Echo
    [pscustomobject]@{
        EndedItself = $endedItself; Seconds = [math]::Round(([DateTime]::UtcNow - $started).TotalSeconds)
        ExitCode = $(if ($endedItself) { $Run.Process.ExitCode }); Ended = @($ended); Killed = @($killed); Spared = @($spared)
    }
}

# What the stop did, in words, for the console, the evidence and the alert.
function Format-WatchStop($Stop) {
    $parts = @(if ($Stop.Ended) { "it ended $($Stop.Ended -join ', ') at the end of the run's tree" })
    if ($Stop.EndedItself) {
        $parts += "the run ended by itself $($Stop.Seconds) s after the stop began, with exit code $($Stop.ExitCode), so its finally blocks ran; its last lines say what it put back"
    } else {
        $parts += "the run did not end within the grace period, so the watchdog ended its process tree ($($Stop.Killed -join ', ')), and the finally blocks that were still to run, with what they put back, did not run"
    }
    if ($Stop.Spared) { $parts += "it left the emulator processes $($Stop.Spared -join ', ') running" }
    "The watchdog's stop: $($parts -join '; ')."
}

# Handles the stall $Stall of the run: the evidence, the line STALLED and the alert, the stop, and the stop's record in
# the evidence and the alert.
function Complete-WatchStall($Run, $Stall, [string[]]$Serial, $Timing, $Tail, [scriptblock]$Echo, $Probes) {
    Write-WatchEvidence -Run $Run -Stall $Stall -Serial $Serial -Timing $Timing -Tail $Tail -Probes $Probes
    Write-WatchLine $Tail $Echo "STALLED: $(Format-WatchStall $Stall); evidence: $($Run.Evidence)"
    $alert = Write-WatchAlert -Run $Run -Stall $Stall
    Write-WatchLine $Tail $Echo "Kestrel's watchdog: $($Stall.Detail). It stops the run, which may take $(Format-WatchSpan $Timing.Grace); don't run it again before the cause is known."
    $stop = Stop-WatchedRun -Run $Run -Tail $Tail -Echo $Echo -Timing $Timing
    $record = Format-WatchStop $stop
    $after = @(Get-FileTail -Path $Run.Log -Count $WatchdogTailLines)
    [IO.File]::AppendAllText($Run.Evidence, "$record`nthe run log's last $WatchdogTailLines lines after the stop:`n$((@($after | ForEach-Object { "| $_" }) -join "`n"))`n", [Text.UTF8Encoding]::new($false))
    if ($alert) { [IO.File]::AppendAllText($alert, "$record`n", [Text.UTF8Encoding]::new($false)) }
    Write-WatchLine $Tail $Echo $record
}

# Watches the run $Run (Start-WatchedRun) until it ends: shows its output, checks it every $Timing.Interval
# (Invoke-WatchCheck) with the devices $Serial and the probes $Probes, and handles a stall (Complete-WatchStall).
# Returns ExitCode, the run's or $WatchdogStallExitCode, and Stall. When this function is stopped itself, as by Ctrl+C,
# which reaches the run too, it gives the run the grace period to end, and then ends its tree.
function Watch-Run {
    param(
        [Parameter(Mandatory = $true)]$Run,
        [string[]]$Serial = @(),
        [Parameter(Mandatory = $true)]$Timing,
        $Probes = (New-WatchProbes),
        [scriptblock]$Echo = { param($Text) Write-Host -NoNewline $Text }
    )
    $tail = New-WatchTail $Run.Log
    $state = [pscustomobject]@{ Progress = $null; Silent = 0 }
    try {
        $devices = if ($Serial) { $Serial -join ', ' } else { 'no device' }
        Write-WatchLine $tail $Echo "Kestrel's watchdog: the run's log is $($Run.Log); it checks the run and $devices every $(Format-WatchSpan $Timing.Interval)."
        $state.Progress = Get-WatchProgress -LogBytes 0 -Notices @()
        while (-not (Wait-WatchedProcess -Run $Run -Tail $tail -Echo $Echo -Until ([DateTime]::UtcNow + $Timing.Interval) -Poll $Timing.Poll)) {
            $stall = Invoke-WatchCheck -Run $Run -Serial $Serial -State $state -Timing $Timing -Tail $tail -Echo $Echo -Probes $Probes
            if ($stall) {
                Complete-WatchStall -Run $Run -Stall $stall -Serial $Serial -Timing $Timing -Tail $tail -Echo $Echo -Probes $Probes
                return [pscustomobject]@{ ExitCode = $WatchdogStallExitCode; Stall = $stall }
            }
        }
        Send-WatchOutput -Tail $tail -Echo $Echo
        Write-WatchLine $tail $Echo "Kestrel's watchdog: the run ended with exit code $($Run.Process.ExitCode); its log is $($Run.Log)."
        [pscustomobject]@{ ExitCode = $Run.Process.ExitCode; Stall = $null }
    } finally {
        if (-not $Run.Process.HasExited) { $null = Stop-WatchedRun -Run $Run -Tail $tail -Echo $Echo -Timing $Timing -Interrupted }
        if ($tail.Stream) { $tail.Stream.Dispose() }
    }
}
