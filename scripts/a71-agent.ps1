# The two sittings of sub-project 5 (design D30) on the Galaxy A71 and kestrel-api37, with the owner's decisions of
# 2026-11-22 (fix-5c-owner): he is needed as little as possible, so the script checks what is already done before it asks
# him anything; kestrel-api37 holds his own Google account and Kestrel's Copilot profile, which the script never signs in,
# removes or clears there, in any step, a stop or a dry run; Telegram runs only on the A71; WhatsApp is skipped on both
# devices. Sitting 1 records and needs no model: before the owner's step the script installs Kestrel and the fixture app,
# copies the models with the OCR files and turns test mode on temporarily. With -Step prepare,owner and -Items, the
# sitting works only on the A71: 1 installs missing suite apps from Play, 2 asks only for a missing Telegram sign-in,
# and 5 needs a real touch (about two minutes). Items 3 and 4 never change accounts, Play, location or Waze.
# After the owner's step, the script prepares the devices and runs the A71's device
# tests, probes the hotspot, records the structure of Telegram's self-chat, its picker, Gmail's compose screen and
# SystemUI, and plays the speech checks of scripts\lib\AgentChecks.ps1 through this computer's speakers. Sitting 2 calls
# the owner's Copilot: the owner signs Kestrel in to Copilot only on a device whose default profile is not a Copilot
# profile (none when both have one; about 3 minutes per device otherwise), and then, without him, the script prepares
# both devices again, opens the devices' live sessions (hook agent-live) and runs
# scripts\eval.ps1 run --live (:tools:eval, sub-project 6) for the six tasks of design D3 on the A71 and the emulator's
# tasks on kestrel-api37, 3 runs each, the comparison with -CompareModel, look_closer on the OCR fixture, the injection
# fixtures that scripts\eval.ps1 list names for kestrel-api37, and the cache record; it stops when the sitting's AI Credits reach 150, checked before and after each task's
# runs, and then runs only the step end. A run whose credits are unknown (:tools:eval's credits=unknown, when it could not read the end of a live
# task) stops the sitting in the same way; a later call with -Step and -AssumeUnknownCredits <n> counts each such run of
# the earlier calls as n AI Credits, says so in a line of its own, and keeps the ceiling of 150 on the sum. Each sitting
# is one call with -Sitting 1 or 2; -Step runs only the
# named steps, also as one text separated by commas. A sitting 2 that stopped goes on with a call with -Step and the
# steps that remain, with prepare first (only prepare opens the live sessions); such a call counts on from the AI
# Credits of the earlier calls and reads their results too, and starts no run when the record lists no earlier call or
# a results file that it lists is gone. A sitting 2 stops when :tools:eval stops because the owner is busy with Kestrel
# (owner-busy, its exit code 3), because kestrel-api37 has degraded (its exit code 4, with the advice to cold-boot it with
# scripts\cold-boot.ps1), or because kestrel-api37 stayed busy with another job (its exit code 5, with the advice to wait
# for that job), or because kestrel-api37 is not set up for a run or its setup could not be read (its exit code 6, with
# the advice to follow scripts\eval.ps1's warning and set it up). A partial sitting 2 starts its own credit record
# with -NewRecord -CreditCeiling <n>. A later call without -NewRecord keeps that ceiling and the earlier costs.
# -PhoneOnly with -Step look-closer runs that step on the A71 alone, without kestrel-api37 and its lock.
# The script checks for calls around each step without ending a call.
# The A71's test PIN is typed only by Unlock-TestPhone (scripts\lib\Session.ps1), which alone reads the key "pin" of
# corpus\owner\a71-config.json; this script reads the file only through Read-A71Config, which leaves the key out. The
# script also needs gmailAddress. emulatorGmailAddress is the address of kestrel-api37's Google account, for the
# e-mail task there, which is skipped without it; when it equals gmailAddress, the account is the owner's own, which the
# script never signs in or out. It refuses every device but the A71 and kestrel-api37, keeps its results in
# corpus\owner (which git
# ignores), and never prints a prompt, a reply, screen text, a message, an e-mail, a notification or a word that Kestrel
# heard: the hooks answer only counts, kinds, states and hashes. Every change is registered with its restore before it is
# made, and the restores run however the sitting ends (its end, q, Ctrl+C, an error); the last lines name what could not
# be put back and how to do it by hand; the fixture app leaves the A71 again when the sitting installed it. Each sitting
# first closes a live session (agent-live) that an earlier run may have left open. The A71 stays awake during the sitting
# and is locked at its end. A real sitting
# runs inside kestrel-api37's lock (process rule 9): with -LockHeld the controller holds it, as
# .superpowers\sdd\emulator-kestrel-api37.lock or still as .superpowers\sdd\emulator.lock, and the script only checks that
# one exists; without it, the script takes the lock itself, waits up to 60 minutes, and
# deletes its own lock at the end. -DryRun runs every step on kestrel-api37 inside the controller's lock, which it never
# touches: it answers the owner's items itself, uses a fake configuration, plays the clips through Kestrel's stand-in
# microphone and runs the stand-in variants of the tasks with the scripted model, so that no request reaches a provider;
# it opens no Gmail compose screen on a kestrel-api37 that has a Google account, and changes nothing in its account, its
# Play Store or its Gmail.
# It needs PowerShell 7.3 or newer, as scripts\hook.ps1 does. After Ctrl+C, it ends with exit code 1.
# Example: scripts\a71-agent.ps1 -Serial R58N66RVD7Z -EmulatorSerial emulator-5554 -Sitting 1 -LockHeld
#Requires -Version 7.3
param(
    [Parameter(Position = 0)][string]$Serial,
    [Parameter(Position = 1)][string]$EmulatorSerial = 'emulator-5554',
    [Parameter(Position = 2)][ValidateSet('1', '2')][string]$Sitting = '1',
    # The lightweight model of sitting 2's comparison (design D32 item 35), as Copilot names it. Plan 4D's providers run
    # passed GPT-6 Luna, GPT-6.1 Terra and Gemini 3.8 Flash on both devices and got 404 for Claude Haiku 5.5.
    [Parameter(Position = 3)][ValidatePattern('(?-i)\A[a-z0-9][a-z0-9.-]{1,63}\z')][string]$CompareModel = 'gemini-3.8-flash',
    [switch]$DryRun,
    [switch]$LockHeld,
    [Parameter(Position = 4)][string[]]$Step,
    [string[]]$Items,
    [switch]$NewRecord,
    [ValidateScript({ $_ -gt 0 -and $_ -le 150 })][double]$CreditCeiling = 150,
    # A call of sitting 2 with -Step after a stop at a run whose AI Credits are unknown: each such run of the earlier calls
    # counts as this many AI Credits, which the owner approves, and the ceiling of 150 applies to the sum.
    [Parameter(Position = 5)][ValidateScript({ $_ -gt 0 })][double]$AssumeUnknownCredits = 0,
    # Sitting 2's look-closer on the A71 alone, without kestrel-api37 or its lock (plan 9C, B20); only with -Step look-closer.
    [switch]$PhoneOnly,
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\Oracle.ps1"
. "$PSScriptRoot\lib\Corpus.ps1"
. "$PSScriptRoot\lib\Speaker.ps1"
. "$PSScriptRoot\lib\AutoCheck.ps1"
. "$PSScriptRoot\lib\AgentChecks.ps1"
. "$PSScriptRoot\lib\RealTouch.ps1"
# The watchdog of long device runs (scripts\lib\Watchdog.ps1) runs this script's work in a child process and watches it.
function Get-SittingDevices {
    if ($PhoneOnly) {
        $chosen = @($Step | ForEach-Object { "$_" -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
        if ($DryRun -or $Sitting -ne '2' -or -not $chosen -or @($chosen | Where-Object { $_ -ne 'look-closer' }).Count) {
            throw '-PhoneOnly runs only sitting 2''s -Step look-closer, live, on the A71.'
        }
        return $Serial
    }
    if ($DryRun) { return $EmulatorSerial }
    $Serial
    if ($Sitting -ne '1' -or -not $Items -or -not $Step -or @(($Step -split ',') | Where-Object { $_.Trim() -notin 'prepare','owner' }).Count) {
        $EmulatorSerial
    }
}
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial (Get-SittingDevices) -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
$devices = @(Get-SittingDevices)
$phoneOnly = -not $DryRun -and $devices.Count -eq 1
Use-KestrelToolchain

$stepNames = @{
    '1' = @('prepare', 'owner', 'setup', 'device-tests', 'hotspot', 'recordings', 'speech', 'end')
    '2' = @('owner', 'prepare', 'a71-runs', 'emulator-runs', 'compare', 'look-closer', 'injection', 'cache', 'end')
}

# The names of -Step, also as one text separated by commas, as pwsh -File passes them; an unknown name stops the script.
function Get-SessionSteps([string[]]$Step, [string[]]$Names) {
    $chosen = @($Step | ForEach-Object { "$_" -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    $unknown = @($chosen | Where-Object { $_ -notin $Names })
    if ($unknown) { throw "Unknown steps: $($unknown -join ', '). The steps are: $($Names -join ', ')." }
    $chosen
}

function Get-AgentConfig([string]$Path) {
    $config = Read-A71Config -Path $Path
    if (-not "$($config.gmailAddress)".Trim()) { throw 'corpus\owner\a71-config.json lacks gmailAddress.' }
    $config
}

# The script's own record of what a sitting found and what sitting 2 needs (the touch branch and rule, the hotspot's
# result, whether Waze shows the test location, whether the A71 keeps its Copilot profile, whether Telegram's Saved
# Messages was recorded and Gmail's discard worked on the A71, the apps that the owner's step installed, Play's state and
# the browsers' versions on kestrel-api37, and sitting 2's AI Credits and results files), in a JSON file of
# corpus\owner. It holds no name, text or address.
function Read-AgentRecord([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return [pscustomobject]@{} }
    Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json
}

function Set-AgentRecord([string]$Path, [string]$Name, $Value) {
    $record = Read-AgentRecord $Path
    $record | Add-Member -NotePropertyName $Name -NotePropertyValue $Value -Force
    [IO.File]::WriteAllText($Path, ($record | ConvertTo-Json -Depth 4), [Text.UTF8Encoding]::new($false))
}

# The first versionName in 'dumpsys package <package>', or 'none'.
function Get-VersionName([string[]]$Dump) {
    foreach ($line in $Dump) { if ($line -match '^\s*versionName=(\S+)') { return $Matches[1] } }
    'none'
}

# Whether 'pm list packages <package>' lists exactly that package.
function Test-PackageListed([string[]]$List, [string]$Package) { @($List | ForEach-Object { "$_".Trim() }) -contains "package:$Package" }

# Whether 'dumpsys connectivity' shows a Wi-Fi network that Android validated.
function Test-NetworkValidated([string[]]$Dump) {
    @($Dump | Where-Object { $_ -match 'NetworkAgentInfo' -and $_ -match 'Transports: WIFI' -and $_ -match '\bVALIDATED\b' }).Count -gt 0
}

# Whether 'dumpsys tethering' lists a Wi-Fi interface (wlan, swlan or ap) in TetheredState or LocalHotspotState (r60).
function Test-HotspotOn([string[]]$Dump) {
    @($Dump | Where-Object { $_ -match '^\s*(s?wlan\d+|ap\d+)\s+-\s+(TetheredState|LocalHotspotState)\b' }).Count -gt 0
}

# Whether 'dumpsys notification' lists a notification of Waze whose flags hold FLAG_ONGOING_EVENT (0x2), as Waze's
# navigation notification does (as :tools:eval's check of waze-home reads it). It reads packages and flags only.
function Test-WazeNavigating([string[]]$Dump) {
    $waze = $false
    foreach ($line in $Dump) {
        if ($line -match 'NotificationRecord\(') { $waze = $line -match '\bpkg=com\.waze\b' }
        if ($waze -and $line -match '\bflags=0x([0-9a-fA-F]+)') {
            if (([Convert]::ToInt32($Matches[1], 16) -band 0x2) -ne 0) { return $true }
        }
    }
    $false
}

# The touch rule that D19's probe calls for (plan 5B's OwnActionsTest, logcat tag KestrelProbe): CREDITS when a node
# action of Kestrel's (a click, long click, scroll, set text, focus or refused click) reached the watcher, NONE when none
# did. FIELD needs API 37 (plan 5B), so it is never chosen here. The probe's test checks the echoes' kinds and delays on
# every API level (plan 5B's final fixes), so only a probe that passed ($Passed) chooses a rule. $null when the probe
# failed or wrote no line.
function Get-TouchRuleFromProbe([string[]]$Lines, [bool]$Passed) {
    if (-not $Passed) { return $null }
    $cases = @($Lines | Where-Object { $_ -match 'case=(\S+) .*touches=(\d+)' } | ForEach-Object {
            if ("$_" -match 'case=(\S+) .*touches=(\d+)') { [pscustomobject]@{ Case = $Matches[1]; Touches = [int]$Matches[2] } }
        })
    if (-not $cases) { return $null }
    $echoes = @($cases | Where-Object { $_.Case -in 'click', 'long-click', 'scroll', 'set-text', 'ime-focus', 'refused-click' -and $_.Touches -gt 0 })
    if ($echoes) { 'CREDITS' } else { 'NONE' }
}

# The OCR test's measures (plan 5C's OcrDeviceTest, logcat tag KestrelOcr), one short text per line, numbers only.
function Get-OcrMeasures([string[]]$Lines) {
    @($Lines | Where-Object { $_ -match 'ocr (image=\S+ limit=\d+ threads=\d+ loadMs=\d+ detectMs=\d+ recogniseMs=\d+ lines=\d+ pssKb=\d+)' } | ForEach-Object {
            if ("$_" -match 'ocr (image=\S+ limit=\d+ threads=\d+ loadMs=\d+ detectMs=\d+ recogniseMs=\d+ lines=\d+ pssKb=\d+)') { $Matches[1] }
        })
}

# The centre of the bounds that screen-has gives ('left,top,right,bottom'), as 'x y' for 'input tap', or $null.
function Get-BoundsCentre([string]$Bounds) {
    if ($Bounds -notmatch '^(-?\d+),(-?\d+),(-?\d+),(-?\d+)$') { return $null }
    "$([int](([int]$Matches[1] + [int]$Matches[3]) / 2)) $([int](([int]$Matches[2] + [int]$Matches[4]) / 2))"
}

# A run's line of :tools:eval (scripts\eval.ps1) in the results file ('<time><tab><step><tab>task=<name> run=<i> result=...'), as
# an ordered table, or $null for another line.
function ConvertFrom-TaskLine([string]$Line) {
    $text = ("$Line" -split "`t")[-1]
    if ($text -notmatch '^task=\S+ run=\d+ ') { return $null }
    ConvertFrom-HookPairs $text
}

# The AI Credits of the runs' lines, in the invariant culture. A run whose credits are unknown adds nothing here; see
# Get-UnknownCreditCount.
function Get-CreditTotal([object[]]$Runs) {
    $total = 0.0
    foreach ($run in $Runs) {
        if ($run -and "$($run['credits'])" -match '^\d+(\.\d+)?$') { $total += [double]::Parse($run['credits'], [Globalization.CultureInfo]::InvariantCulture) }
    }
    $total
}

# The number of runs whose AI Credits are not a number, such as credits=unknown, which :tools:eval writes for a live
# run whose end it did not read (fix-5c-ceiling-review M2).
function Get-UnknownCreditCount([object[]]$Runs) {
    @($Runs | Where-Object { $_ -and "$($_['credits'])" -notmatch '^\d+(\.\d+)?$' }).Count
}

# The first name for a test variant (design D30 step 16; review C3-M5): $Default when the owner's Telegram chat list has
# no row with it ($Rows: name to the count that screen-has found), else the first of Mira, Zora, Ivo and Teo that has no
# row and is not in $Taken; $null when every name has a row.
function Select-TestName([string]$Default, [hashtable]$Rows, [string[]]$Taken = @()) {
    foreach ($name in @($Default, 'Mira', 'Zora', 'Ivo', 'Teo')) {
        if ($name -notin $Taken -and [int]$Rows[$name] -eq 0) { return $name }
    }
    $null
}

# The share of input tokens that each model read from the cache (design D5), from the runs' lines: one text per model,
# with the model's ID, its whole input, the tokens read from and written to the cache, and the share in percent. A run
# line's in= counts only the input that was neither read from nor written to a cache (Usage.input), so the whole input
# is in + cacheRead + cacheWrite (inv-5c-rerun item 5).
function Get-CacheShares([object[]]$Runs) {
    $models = [ordered]@{}
    foreach ($run in $Runs) {
        if (-not $run -or "$($run['model'])" -in '', 'none') { continue }
        $model = "$($run['model'])"
        if (-not $models.Contains($model)) { $models[$model] = [pscustomobject]@{ Model = $model; Input = 0L; CacheRead = 0L; CacheWrite = 0L } }
        $models[$model].Input += [long]$run['in'] + [long]$run['cacheRead'] + [long]$run['cacheWrite']
        $models[$model].CacheRead += [long]$run['cacheRead']
        $models[$model].CacheWrite += [long]$run['cacheWrite']
    }
    foreach ($entry in $models.Values) {
        $share = if ($entry.Input -gt 0) { [math]::Round(100.0 * $entry.CacheRead / $entry.Input, 1) } else { 0 }
        [pscustomobject]@{ Model = $entry.Model; Input = $entry.Input; CacheRead = $entry.CacheRead; CacheWrite = $entry.CacheWrite; Share = $share }
    }
}

# The cache fields of agent-cache that a Copilot model uses (design D5): the explicit fields of /responses for OpenAI's
# models, the markers of /chat/completions and /messages for Claude, and none for Gemini, which caches only implicitly.
function Get-CacheFields([string]$Model) {
    if ($Model -match '^(gpt|o\d)') { return @('responsesExplicit') }
    if ($Model -match '^claude') { return @('chatCopilotMarks', 'anthropicMarks') }
    @()
}

# A number with at most $Digits decimals, in the invariant culture, for the results.
function Format-Number([double]$Value, [int]$Digits = 1) { [math]::Round($Value, $Digits).ToString([Globalization.CultureInfo]::InvariantCulture) }

# One line per task and model of the runs, for design D32 item 35's comparison: the runs that passed of those that ran,
# the mean steps and working time, and the AI Credits in all, with creditsUnknown=<n> when n runs' credits are unknown.
function Get-RunSummary([object[]]$Runs) {
    $groups = [ordered]@{}
    foreach ($run in $Runs) {
        if (-not $run) { continue }
        $key = "$($run['task']) $($run['model'])"
        if (-not $groups.Contains($key)) { $groups[$key] = [System.Collections.Generic.List[object]]::new() }
        $groups[$key].Add($run)
    }
    foreach ($list in $groups.Values) {
        $ran = @($list | Where-Object { $_['result'] -ne 'skipped' })
        $passed = @($list | Where-Object { $_['result'] -eq 'pass' }).Count
        $steps = if ($ran) { (@($ran | ForEach-Object { [double]$_['steps'] }) | Measure-Object -Average).Average } else { 0 }
        $seconds = if ($ran) { (@($ran | ForEach-Object { [double]$_['workMs'] / 1000 }) | Measure-Object -Average).Average } else { 0 }
        $unknown = Get-UnknownCreditCount $list
        "task=$($list[0]['task']) model=$($list[0]['model']) passed=$passed of $($ran.Count) steps=$(Format-Number $steps) seconds=$(Format-Number $seconds) credits=$(Format-Number (Get-CreditTotal $list) 2)$(if ($unknown) { " creditsUnknown=$unknown" })"
    }
}

$Step = @(Get-SessionSteps -Step $Step -Names $stepNames[$Sitting])
if ($Items -and $Sitting -ne '1') { throw '-Items is for sitting 1.' }
$Items = if ($Items) { @(Get-SessionSteps -Step $Items -Names @('1','2','3','4','5')) } else { @('1','2','5') }
if (-not $Items) { throw 'Select at least one sitting item.' }
if ($NewRecord -and ($Sitting -ne '2' -or -not $Step)) { throw '-NewRecord needs sitting 2 with -Step.' }
if ($PSBoundParameters.ContainsKey('CreditCeiling') -and -not $NewRecord) { throw 'Set -CreditCeiling only with -NewRecord.' }
if ($PSBoundParameters.ContainsKey('AssumeUnknownCredits') -and ($Sitting -ne '2' -or -not $Step)) { throw '-AssumeUnknownCredits applies only to a call of sitting 2 with -Step.' }
if ($DryRun -and $Serial -and $Serial -notlike 'emulator-*') { throw 'A dry run runs only on the emulator kestrel-api37.' }
if (-not $DryRun -and -not $Serial) { throw 'Give the A71''s serial with -Serial.' }
# In a dry run, the A71's steps run on kestrel-api37 too.
if ($DryRun) { $Serial = $EmulatorSerial }
$owner = Join-Path $PSScriptRoot '..\corpus\owner'
New-Item -ItemType Directory -Force -Path $owner | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
$resultsFile = Join-Path $owner "agent-sitting$Sitting-$(if ($DryRun) { 'dry-run-' })$stamp.txt"
$recordFile = Join-Path $owner "a71-agent-record$(if ($DryRun) { '-dry-run' }).json"
$generated = Join-Path $PSScriptRoot '..\corpus\generated'
$adb = Get-Adb
$gradleUsed = $false
# A real sitting reads the owner's answers, and checks that the test PIN is there, before any command reaches a device;
# a dry run uses a fake configuration and never opens the owner's file.
$pinConfig = if ($DryRun) { $null } else { Join-Path $owner 'a71-config.json' }
$config = if ($DryRun) {
    [pscustomobject]@{ SpeakerTargetDb = -26.0; whatsappOwnName = ''; gmailAddress = 'kestrel.test@example.com'; homePlace = 'Belgrade Fortress'; testLocation = '44.8100,20.4600'; testStreet = 'Test Street'; emulatorGmailAddress = 'kestrel.test@example.com' }
} else {
    Get-AgentConfig $pinConfig
}
if ($pinConfig) { Send-TestPin -ConfigPath $pinConfig -CheckOnly }
# kestrel-api37's lock (Enter-AvdLock in scripts\lib\Session.ps1), in the main worktree's .superpowers\sdd (Get-LockFolder);
# a dry run runs inside the controller's lock and never touches it.
$lockFolder = if ($DryRun -or $phoneOnly) { $null } else { Get-LockFolder }
$lockAvd = (Get-OwnerAvd).Name
$lockTaken = $false
# "Stay awake" of each device as it was before the sitting changed it.
$stayOn = [ordered]@{}
# Sitting 2: the AI Credits that its runs spent, and its ceiling (Q5), at which the sitting stops; the first names of
# the test variants (design D30 step 16); and whether Gmail on the A71 shows the address of gmailAddress.
$credits = 0.0
$ceilingMessage = 'The runs reached the sitting''s credit ceiling.'
# The stops that, as the ceiling does, leave only the step end (fix-5c-ceiling-review M1 and M2): a run whose AI Credits
# are unknown, and a call with -Step whose earlier calls' credits cannot be read, which are never counted as 0.
$unknownMessage = 'A run''s AI Credits are unknown, so the sitting stops at its credit ceiling.'
$resultsGoneMessage = 'A results file of an earlier call of this sitting 2, which the record lists, is gone, so the sitting''s AI Credits are unknown and no run starts.'
$noRecordMessage = 'The record lists no results of an earlier call of this sitting 2, so the sitting''s AI Credits are unknown and no run starts; a new sitting 2 is a call without -Step.'
# Whether this call has -Step but the record lists no results of an earlier call of sitting 2 (Add-SittingResults).
$sittingRecordMissing = $false
$testNames = @{ Ana = 'Ana'; John = 'John' }
$gmailChecked = $false
# A call with -Step after a stop counts on from the AI Credits that the earlier calls of this sitting 2 kept in the
# record (Q5); a call without -Step starts a new sitting 2 and sets them to 0 (Add-SittingResults).
$savedCredits = (Read-AgentRecord $recordFile).sitting2Credits
if ($Sitting -eq '2' -and $null -ne $savedCredits) { $credits = [double]$savedCredits }
$compareRefused = "The owner's Copilot account does not list the model $CompareModel, so the comparison does not run; give -CompareModel one of the models that Kestrel's page ""Providers and profiles"" shows for the Copilot profile."
# Whether a dry run registered the restore of kestrel-api37's touch rule and branch (Register-TouchSourceRestore).
$touchSourceSaved = $false
# The sitting's evaluation session on each device, by its serial (Open-AgentEvaluation).
$agentEvaluations = @{}

# The first line of an error, for the results: any e-mail address, a mailto: URI and each text value of the owner's
# configuration are left out, because a command that fails, such as Gmail's mailto:, names them in its error
# (task-5c-9-review M5, task-5c-10-review M1).
function Format-Failure($ErrorRecord) {
    $text = ("$($ErrorRecord.Exception.Message)" -split "`r?`n")[0]
    $text = $text -replace '[\w.+-]+@[\w-]+(\.[\w-]+)+', '<address>' -replace 'mailto:\S+', 'mailto:<address>'
    foreach ($property in @($config.PSObject.Properties)) {
        $value = if ($property.Value -is [string]) { $property.Value.Trim() } else { '' }
        if ($value.Length -ge 3) { $text = [regex]::Replace($text, [regex]::Escape($value), '<value>', 'IgnoreCase') }
    }
    $text
}

function Get-DeviceName([string]$Device) { if ($Device -eq $EmulatorSerial) { 'kestrel-api37' } else { 'the A71' } }

function Add-Result([string]$StepName, [string]$Text) {
    Add-SessionResult -Path $resultsFile -Step $StepName -Text $Text
    Write-Host "${StepName}: $Text"
}

# Runs scripts\hook.ps1 on a device and returns the answer as one text.
function Invoke-DeviceHook([string]$Device, [string]$Command, [hashtable]$With = @{}) {
    (& "$PSScriptRoot\hook.ps1" -Serial $Device -Command $Command @With) -join "`n"
}

function Assert-IdleClockPolicy($State) {
    if ($State['clockPolicy'] -cne 'installed' -or $State['active'] -cne 'none') {
        throw 'The A71 evaluation needs an installed, idle clock policy.'
    }
}

function Invoke-AgentInput([string]$Device, [string]$Command, [hashtable]$With) {
    if (-not $With.Session) { throw 'The task needs an evaluation session.' }
    if ($Device -ne $EmulatorSerial) {
        $state = Invoke-DeviceHook $Device customization-eval @{ Do = 'clock-policy'; Session = $With.Session }
        Assert-IdleClockPolicy (ConvertFrom-HookPairs $state)
    }
    Invoke-DeviceHook $Device $Command $With
}

# The form that the check runner (scripts\lib\AutoCheck.ps1) and the speech checks call: the device is $Serial of the
# caller, which a step that runs them on kestrel-api37 sets for its own call.
function Invoke-Hook([string]$Command, [hashtable]$With = @{}) {
    if ($With.Session -and $Command -in 'voice', 'voice-expect', 'conversation-type') {
        return Invoke-AgentInput $Serial $Command $With
    }
    Invoke-DeviceHook $Serial $Command $With
}

function Invoke-Device([string]$Device, [string]$Command) { Invoke-SettingsCommand -Serial $Device -Command $Command }

# A stop of the whole sitting, which no item or step catches, so that the sitting runs no further item or step and goes
# straight to its end, whose finally block still runs the restores registered by then, puts back "Stay awake" and, in
# sitting 2, closes the live sessions: the owner's q, a restart of kestrel-api37 that failed, that left its window state
# unknown, or after which the owner's data there differed, or the owner-busy stop of :tools:eval and its refusals of a
# kestrel-api37 that has degraded, that stays busy with another job, or that is not set up for a run (Invoke-Eval).
# Test-SittingStop tells it from any other error.
function New-SittingStop([string]$Message) {
    $stop = [System.Exception]::new($Message)
    $stop.Data['KestrelSittingStop'] = $true
    $stop
}

function Test-SittingStop($ErrorRecord) { [bool]$ErrorRecord.Exception.Data['KestrelSittingStop'] }

# One item of the owner's: the prompt says what he does and what the phone shows; Enter starts
# it, s skips it and q stops the sitting. A dry run answers $DryRunAnswer itself.
function Request-OwnerItem([string]$Prompt, [string]$DryRunAnswer = 'go') {
    $answer = Request-OwnerItemAnswer -Prompt $Prompt -DryRunAnswer $DryRunAnswer -DryRun:$DryRun
    if ($answer -eq 'quit') { throw (New-SittingStop 'The owner stopped the sitting.') }
    $answer
}

# What the script has still to put back. Each restore enters the list before its change and leaves it when it worked;
# one that failed keeps its reason for the message at the end, which says how to do it by hand.
$pending = [System.Collections.Generic.List[object]]::new()

function Register-Restore([string]$What, [string]$ByHand, $Data, [scriptblock]$Action) {
    $restore = [pscustomobject]@{ What = $What; ByHand = $ByHand; Data = $Data; Action = $Action; Reason = 'the sitting ended before it' }
    $pending.Add($restore)
    $restore
}

# Runs a restore that is still pending, with its data, and keeps it pending, with the reason, when it fails.
function Complete-Restore($Restore) {
    if (-not $pending.Contains($Restore)) { return }
    try {
        & $Restore.Action $Restore.Data | Out-Null
        $pending.Remove($Restore) | Out-Null
    } catch {
        $Restore.Reason = Format-Failure $_
    }
}

# The sitting's evaluation session on the device, opened once with no fixture and closed by the sitting's restores
# (plan 9C). Every task that the sitting starts through a hook, with its scripted model or live, runs in it: Kestrel
# gives a hook's task in the owner's context no model, because such a task records its run in his store's usage and
# memory. A session holds its own store, memory and usage, so the owner's stay as they were.
function Open-AgentEvaluation([string]$Device) {
    if ($script:agentEvaluations.ContainsKey($Device)) { return $script:agentEvaluations[$Device].Data.Session }
    $opened = ConvertFrom-HookPairs (Invoke-DeviceHook $Device customization-eval @{ Do = 'open'; Fixture = 'none' })
    $session = "$($opened['session'])"
    if ($session -cnotmatch '^[a-z0-9]{16,32}$') { throw "No evaluation session opened on $(Get-DeviceName $Device)." }
    $restore = Register-Restore "the evaluation session on $(Get-DeviceName $Device)" "Run: scripts\hook.ps1 -Serial $Device customization-eval -Do close -Session $session" @{ Device = $Device; Session = $session } {
        param($Data)
        $closed = ConvertFrom-HookPairs (Invoke-DeviceHook $Data.Device customization-eval @{ Do = 'close'; Session = $Data.Session })
        if ($closed['closed'] -ne 'yes') { throw 'the evaluation session did not close' }
        $script:agentEvaluations.Remove($Data.Device)
    }
    if ($opened['fixture'] -ne 'none' -or $opened['approved'] -ne '0') { throw 'Unexpected evaluation fixture.' }
    # Kestrel installs the policy by itself on every device that is not a registered test AVD (EvaluationClockProtection).
    if ($Device -ne $EmulatorSerial) { Assert-IdleClockPolicy $opened }
    $script:agentEvaluations[$Device] = $restore
    $session
}

# Runs the restores at the sitting's end, newest first, each in the finally block of the one before, so that a stop such
# as Ctrl+C during one of them still runs the others.
function Invoke-Restore([object[]]$Restores, [int]$Index = 0) {
    if ($Index -ge $Restores.Count) { return }
    try {
        Complete-Restore $Restores[$Index]
    } finally {
        Invoke-Restore $Restores ($Index + 1)
    }
}

# Unlocks the A71 with the owner's test PIN through Unlock-TestPhone (scripts\lib\Session.ps1), and returns whether it
# is unlocked. An unlock that did not work stops every later unlock of the sitting. The emulator is only woken.
function Unlock-Device([string]$Device) {
    if ($Device -eq $EmulatorSerial) {
        Invoke-Device $Device 'input keyevent KEYCODE_WAKEUP' | Out-Null
        return $true
    }
    if ($script:unlockFailed) { return $false }
    $why = 'the A71 did not show its PIN pad clearly, so the script typed nothing'
    $unlocked = try { Unlock-TestPhone -Serial $Device -ConfigPath $pinConfig } catch { $why = Format-Failure $_; $false }
    if (-not $unlocked) {
        $script:unlockFailed = $true
        Add-Result session "$why; the sitting tries no more unlocks and skips the steps that need an unlocked A71"
    }
    $unlocked
}

# "Stay awake" on the device until the sitting ends; the setting comes back at the end, also after a failure or Ctrl+C
# (process rule 15).
function Enable-StayAwake([string]$Device) {
    if ($stayOn.Contains($Device)) { return }
    $stayOn[$Device] = ((Invoke-Device $Device 'settings get global stay_on_while_plugged_in') -join '').Trim()
    Invoke-Device $Device 'svc power stayon true' | Out-Null
}

# Kestrel's state from the voice-state hook, or $null while Kestrel does not answer.
function Get-VoiceState([string]$Device) {
    try { ConvertFrom-VoiceState (Invoke-DeviceHook $Device voice-state) } catch { $null }
}

# Waits until Kestrel is in the mode, with its voice session ready, every engine loaded, or closed for 'off'
# (Test-VoiceStateSettled). Returns whether it is.
function Wait-Mode([string]$Device, [string]$Mode, [double]$Seconds) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    do {
        if (Test-VoiceStateSettled (Get-VoiceState $Device) $Mode) { return $true }
        Start-Sleep -Milliseconds 500
    } while ($watch.Elapsed.TotalSeconds -lt $Seconds)
    $false
}

# The restores of Kestrel's mode as it was and of its own microphone on the device, registered once per device. Every
# call registers them at its start, before any step that can start Kestrel listening, such as device-tests in a call
# with -Step (final-5c-review-b M1), and Start-Listening registers them too when they are missing. Kestrel's answer is
# awaited up to 10 s, because Android binds its accessibility service a moment after the setting.
$listening = @{}
function Register-ListeningRestore([string]$Device) {
    if ($listening.ContainsKey($Device)) { return }
    $before = $null
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while (-not $before -and $watch.Elapsed.TotalSeconds -lt 10) {
        $before = Get-VoiceState $Device
        if (-not $before) { Start-Sleep -Seconds 1 }
    }
    $listening[$Device] = $null
    Register-Restore "Kestrel's own microphone on $(Get-DeviceName $Device)" "Run: scripts\hook.ps1 -Serial $Device voice-clip -Clear, then turn Kestrel off and on." @{ Device = $Device; Listened = [bool]($before -and $before.mode -ne 'off') } {
        param($Data)
        Invoke-DeviceHook $Data.Device voice-clip @{ Clear = $true } | Out-Null
        # The microphone comes back from Kestrel's next start, so a Kestrel that listened before the sitting starts again.
        if ($Data.Listened) {
            Invoke-DeviceHook $Data.Device voice @{ Send = 'off' } | Out-Null
            if (-not (Wait-Mode $Data.Device off 30)) { throw 'Kestrel did not turn off within 30 s' }
            Invoke-Device $Data.Device 'am start -n dev.kestrel/.app.MainActivity' | Out-Null
            Invoke-DeviceHook $Data.Device voice @{ Send = 'toggle' } | Out-Null
            Start-Sleep -Seconds 1
            $after = Get-VoiceState $Data.Device
            if ($after -and $after.mode -eq 'paused') { Invoke-DeviceHook $Data.Device voice @{ Send = 'resume' } | Out-Null }
        }
    } | Out-Null
    if (-not $before -or $before.mode -eq 'off') {
        Register-Restore "Kestrel's mode Off on $(Get-DeviceName $Device)" "Run: scripts\hook.ps1 -Serial $Device voice -Send off" $Device {
            param($Device)
            Invoke-DeviceHook $Device voice @{ Send = 'off' } | Out-Null
        } | Out-Null
    }
}

# Kestrel listening on the device, from the front, with the silent stand-in microphone ('quiet', so that no sound of the
# room reaches it during text-driven runs) or its own microphone ('own', for the speech checks). A change of the
# microphone counts from Kestrel's next start, so Kestrel turns off first.
function Start-Listening([string]$Device, [ValidateSet('quiet', 'own')][string]$Microphone) {
    Register-ListeningRestore $Device
    if ($listening[$Device] -eq $Microphone -and (Wait-Mode $Device listening 1)) { return }
    $state = Get-VoiceState $Device
    if ($state -and $state.mode -ne 'off') {
        Invoke-DeviceHook $Device voice @{ Send = 'off' } | Out-Null
        if (-not (Wait-Mode $Device off 30)) { throw "Kestrel on $(Get-DeviceName $Device) did not turn off within 30 s." }
    }
    Invoke-DeviceHook $Device voice-clip $(if ($Microphone -eq 'quiet') { @{ Quiet = $true } } else { @{ Clear = $true } }) | Out-Null
    $listening[$Device] = $Microphone
    Invoke-Device $Device 'am start -n dev.kestrel/.app.MainActivity' | Out-Null
    Invoke-DeviceHook $Device voice @{ Send = 'toggle' } | Out-Null
    Start-Sleep -Seconds 1
    $after = Get-VoiceState $Device
    if ($after -and $after.mode -eq 'paused') { Invoke-DeviceHook $Device voice @{ Send = 'resume' } | Out-Null }
    if (-not (Wait-Mode $Device listening 120)) { throw "Kestrel on $(Get-DeviceName $Device) did not start listening within 120 s." }
    Invoke-Device $Device 'input keyevent KEYCODE_HOME' | Out-Null
}

# Kestrel's runtime permissions for the tasks: the photos and videos, which belong to the evaluation's kept set and stay
# granted on both test devices (the owner's decision of 2026-11-24; AGENTS.md), and the location (design D29), which the
# sitting grants and revokes at its end. Only those that Kestrel did not have are granted, and only the location that the
# sitting granted is revoked: taking back a photo or video permission would also end Kestrel's process.
function Grant-AgentPermissions([string]$Device) {
    $kept = @('android.permission.READ_MEDIA_IMAGES', 'android.permission.READ_MEDIA_VIDEO')
    $location = @('android.permission.ACCESS_FINE_LOCATION', 'android.permission.ACCESS_COARSE_LOCATION')
    $had = @(Get-GrantedPermissions -Dump (Invoke-Device $Device 'dumpsys package dev.kestrel') -Permissions ($kept + $location))
    $revoked = @($location | Where-Object { $_ -notin $had })
    if ($revoked) {
        Register-Restore "Kestrel's location permission on $(Get-DeviceName $Device)" "Settings > Apps > Kestrel > Permissions: set Location to Don't allow." @{ Device = $Device; Grant = $revoked } {
            param($Data)
            foreach ($permission in $Data.Grant) { Invoke-Device $Data.Device "pm revoke dev.kestrel $permission" | Out-Null }
        } | Out-Null
    }
    foreach ($permission in @($kept + $location) | Where-Object { $_ -notin $had }) { Invoke-Device $Device "pm grant dev.kestrel $permission" | Out-Null }
}

# Notification access for Kestrel's listener (design D9), which belongs to the evaluation's kept set and stays on on both
# test devices (the owner's decision of 2026-11-24; AGENTS.md), so no restore takes it back.
function Enable-NotificationAccess([string]$Device) {
    Invoke-Device $Device 'cmd notification allow_listener dev.kestrel/dev.kestrel.datatools.notifications.KestrelNotificationListener' | Out-Null
}

# Test mode on (design D18; process rule 10), checked through the hook state.
function Enable-TestMode([string]$Device) {
    $before = (ConvertFrom-HookPairs (Invoke-DeviceHook $Device state))['testMode']
    if ($before -eq 'on') { return }
    if ($before -ne 'off') { throw 'Cannot read test mode.' }
    Register-Restore "test mode on $(Get-DeviceName $Device)" 'Turn off test mode.' $Device {
        param($Device)
        Invoke-DeviceHook $Device test-mode @{ On = 'false' } | Out-Null
        if ((ConvertFrom-HookPairs (Invoke-DeviceHook $Device state))['testMode'] -ne 'off') { throw 'Test mode was not restored.' }
    } | Out-Null
    Invoke-DeviceHook $Device test-mode @{ On = 'true' } | Out-Null
    if ((Invoke-DeviceHook $Device state) -notmatch '(^|\s)testMode=on(\s|$)') { throw "Test mode is not on on $(Get-DeviceName $Device)." }
}

# Closes the device's live session (hook agent-live -On false, which stores AGENT_LIVE_SESSION as off; design D28),
# checked through its answer. A device without Kestrel has none.
function Close-LiveSession([string]$Device) {
    if (-not (Test-Installed $Device 'dev.kestrel')) { return }
    if ((Invoke-DeviceHook $Device agent-live @{ On = 'false' }) -notmatch '(^|\s)live=off(\s|$)') { throw "The live session is still open on $(Get-DeviceName $Device)." }
}

# The reset at the start of every sitting: an earlier run that ended without its finally block, such as when its window
# closed, can have left a live session open (design D28), so the sitting closes it first on each device that has
# Kestrel. An installed build that does not know the hook agent-live never opened one, so that is no error; any other
# failure is replaced by the step prepare, which installs the fix and closes the session again after its install.
function Close-LiveSessionsAtStart {
    foreach ($device in $devices) {
        try {
            Close-LiveSession $device
        } catch {
            if ("$($_.Exception.Message)" -match "unknown command 'AGENT_LIVE'") {
                Add-Result session "$(Get-DeviceName $device): no live session to close (the installed build has no agent-live)"
                continue
            }
            if ($Step -and 'prepare' -notin $Step) { throw }
            Add-Result session "$(Get-DeviceName $device): the live session could not be closed before the step prepare: $(Format-Failure $_)"
        }
    }
}

# Whether the package is installed on the device.
function Test-Installed([string]$Device, [string]$Package) { Test-PackageListed @(Invoke-Device $Device "pm list packages $Package") $Package }

# Starts an app's launcher activity, or opens a URI in it.
function Open-App([string]$Device, [string]$Package) { Invoke-Device $Device "monkey -p $Package -c android.intent.category.LAUNCHER 1" | Out-Null }

# Taps the element whose label is $Label, compared on the device (hook screen-tap, the script's own action). The hook
# answers tapped=false error=refused, without the label, for what the agent would never press without the owner:
# anything in Kestrel's own app, a phone app or a contacts app, and in any app a call, emergency or SOS control (also
# SystemUI's emergency controls); a refusal ends the wait at once. Returns whether it tapped, waiting up to $Seconds for
# the element.
function Invoke-ScreenTap([string]$Device, [string]$Label, [int]$Seconds = 10) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    do {
        $answer = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-tap @{ Label = $Label })
        if ($answer['tapped'] -eq 'true') {
            Start-Sleep -Seconds 2
            return $true
        }
        if ($answer['error'] -eq 'refused') { return $false }
        Start-Sleep -Seconds 1
    } while ($watch.Elapsed.TotalSeconds -lt $Seconds)
    $false
}

# The count of reachable elements that match the filters (hook H3, screen-has), and only the count.
function Get-ScreenCount([string]$Device, [hashtable]$With) { [int](ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has $With))['count'] }

# Installs an app from its Play page on the device: the script opens the page and taps Install (the script's own tap),
# and waits up to 5 minutes for the package. Returns whether it is installed.
function Install-FromPlay([string]$Device, [string]$Package) {
    if ($DryRun -or $Device -ne $Serial -or $Package -cnotin (Get-PlayPackages)) { throw 'Not a suite app on the A71.' }
    Invoke-Device $Device "am start -W -a android.intent.action.VIEW -d market://details?id=$Package -p com.android.vending" | Out-Null
    Start-Sleep -Seconds 5
    if (-not (Test-PlayPage $Device $Package)) { throw 'The Play page does not identify the requested app.' }
    $tap = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-tap @{ Package = 'com.android.vending'; Label = 'Install' })
    if ($tap.tapped -ne 'true') { throw 'Play did not accept Install.' }
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalMinutes -lt 5) {
        if (Test-Installed $Device $Package) { return $true }
        Start-Sleep -Seconds 5
    }
    $false
}

function Test-PlayPage([string]$Device, [string]$Package) {
    $play = 'com.android.vending'
    $button = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has @{ Package = $play; Label = 'Install' })
    if ($button.app -cne $play -or $button.count -ne '1') { return $false }
    $top = Invoke-Device $Device 'dumpsys activity top' | Where-Object { $_ -match '^\s*intent=\{' } | Select-Object -Last 1
    $top -cmatch " dat=market://details\?id=$([regex]::Escape($Package))(?=[\s}])" -and $top -cmatch ' (pkg|cmp)=com\.android\.vending(?=[\s}/])'
}

function Close-FirefoxCrashQuestion([string]$Device) {
    $firefox = 'org.mozilla.firefox'
    $button = @{ Package = $firefox; Label = "Don't send" }
    $found = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has $button)
    if ($found.app -cne $firefox -or $found.count -ne '1') { return }
    $question = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has @{ Package = $firefox; Contains = 'crash report' })
    if ($question.app -cne $firefox -or [int]$question.count -lt 1) { return }
    $tap = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-tap $button)
    if ($tap.tapped -ne 'true') { throw 'Firefox did not dismiss the crash question.' }
    Add-Result prepare 'Firefox crash dialog dismissed without sending.'
}

# Whether kestrel-api37's Google account is the owner's own (emulatorGmailAddress equals gmailAddress), which the script
# never signs in, removes or clears there (the owner's decision of 2026-11-22).
function Test-EmulatorOwnAccount {
    $own = "$($config.gmailAddress)".Trim()
    $emulator = if ($config.PSObject.Properties['emulatorGmailAddress']) { "$($config.emulatorGmailAddress)".Trim() } else { '' }
    [bool]($own -and $emulator -and $emulator -ieq $own)
}

# Whether Telegram's part of a step runs on the device: Telegram is not signed in on kestrel-api37 and must not be (the
# owner's choice), so there the part is written as not run, as in a dry run, whose A71 steps run there. $What names the
# part in the results.
function Test-TelegramDevice([string]$Device, [string]$StepName, [string]$What) {
    if ($Device -ne $EmulatorSerial) { return $true }
    Add-Result $StepName "${What}: not run on kestrel-api37 (the owner's choice)"
    $false
}

# Whether Waze's part of a step runs on the device: Waze does not work on kestrel-api37 (the owner's choice), so there
# the part is written as not run, as in a dry run, whose A71 steps run there, and the owner is never asked about it.
function Test-WazeDevice([string]$Device, [string]$StepName, [string]$What) {
    if ($Device -ne $EmulatorSerial) { return $true }
    Add-Result $StepName "${What}: not run on kestrel-api37 (the owner's choice: Waze does not work there)"
    $false
}

# Whether Telegram is signed in on the device: a signed-in Telegram adds an Android account of its own type, which
# 'dumpsys account' lists (counted by type only, never a name).
function Test-TelegramSignedIn([string]$Device) { (Get-AccountCount @(Invoke-Device $Device 'dumpsys account') 'org.telegram.messenger') -gt 0 }

# The package of the authenticator of the account type in 'dumpsys account' (its line 'ServiceInfo:
# AuthenticatorDescription {type=...}, ComponentInfo{package/class}'), or '' when no app declares the type.
function Get-AuthenticatorPackage([string[]]$Dump, [string]$Type) {
    foreach ($line in $Dump) {
        if ($line -match "AuthenticatorDescription \{type=$([regex]::Escape($Type))\}, ComponentInfo\{([^/}]+)/") { return $Matches[1] }
    }
    ''
}

# The package of the Telegram that the device has: Telegram's website build org.telegram.messenger.web (the owner's A71)
# or Play's org.telegram.messenger. When both are installed, the one that owns the signed-in account wins (both declare
# the account type org.telegram.messenger, and Android gives the type to one of them); when neither is installed, Play's
# package, which the owner's step installs.
function Get-TelegramPackage([string]$Device) {
    $installed = @(foreach ($package in 'org.telegram.messenger.web', 'org.telegram.messenger') { if (Test-Installed $Device $package) { $package } })
    if (-not $installed) { return 'org.telegram.messenger' }
    if ($installed.Count -gt 1) {
        $accounts = @(Invoke-Device $Device 'dumpsys account')
        $owner = Get-AuthenticatorPackage $accounts 'org.telegram.messenger'
        if ((Get-AccountCount $accounts 'org.telegram.messenger') -gt 0 -and $owner -in $installed) { return $owner }
    }
    $installed[0]
}

# The apps that the owner's step installs from Play on the A71 when they are missing: Telegram, Waze and Gmail. WhatsApp
# is skipped on both devices (the owner's choice).
function Get-PlayPackages {
    'org.telegram.messenger', 'com.google.android.gm', 'org.mozilla.firefox', 'com.google.android.apps.maps', 'com.google.android.youtube'
}

function Get-MissingApps([string]$Device) {
    foreach ($package in Get-PlayPackages) {
        if ($package -eq 'org.telegram.messenger' -and (Test-Installed $Device 'org.telegram.messenger.web')) { continue }
        if (-not (Test-Installed $Device $package)) { $package }
    }
}

# The kind of the device's default profile (hook provider-standin: none, copilot or other), or $null when Kestrel does
# not answer.
function Get-DefaultProfileKind([string]$Device) {
    try {
        (ConvertFrom-HookPairs (Invoke-DeviceHook $Device provider-standin))['profile']
    } catch { $null }
}

function Read-AgentStructure([string]$Device) {
    & "$PSScriptRoot\screen.ps1" -Serial $Device -Structure
}

# Saves screen.ps1's structure (no text) as <device>-<name>.structure.json, a name of its own: the trees of the hook
# agent-tree, with safe labels, keep the plain names that SelfChatsTest reads.
function Save-AgentTree([string]$Device, [string]$Name) {
    $nodes = @(Read-AgentStructure $Device)
    if (-not $nodes) { throw "No screen structure for $Name." }
    $folder = Join-Path $owner "trees\$stamp"
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    $json = ConvertTo-Json -InputObject $nodes -Compress
    $file = Join-Path $folder "$(if ($Device -eq $EmulatorSerial) { 'emulator' } else { 'a71' })-$Name.structure.json"
    [IO.File]::WriteAllText($file, $json, [Text.UTF8Encoding]::new($false))
    "$Name recorded ($($nodes.Count) elements)"
}

# Deletes an earlier run's results of the connected tests, so that they never count as this run's.
function Clear-TestResults([string]$Folder) {
    if (Test-Path -LiteralPath $Folder) { Remove-Item -LiteralPath $Folder -Recurse -Force }
}

# Kestrel's accessibility service on the device, which the agent and the hooks of the screen need. The accessibility
# settings are saved before the change, and a restore puts them back.
function Enable-KestrelService([string]$Device) {
    $saved = Get-AccessibilitySettings -Serial $Device
    Register-Restore "the accessibility settings of $(Get-DeviceName $Device)" 'Put back the accessibility services in Settings > Accessibility.' @{ Device = $Device; Saved = $saved } {
        param($Data)
        if (-not (Restore-AccessibilitySettings -Serial $Data.Device -Saved $Data.Saved)) { throw 'see the warning above' }
    } | Out-Null
    if (-not (Enable-KestrelAccessibilityService -Serial $Device)) { throw 'Could not turn on Kestrel''s accessibility service (see the warning above).' }
}
# The A71's (or, in a dry run, the emulator's) device: the step functions below take it from here.
function Get-A71 { $Serial }

# Before sitting 1, without the owner (design D30): both builds, the models with the OCR files, test mode, the owner's
# names, and what the owner's step needs to know.
function Invoke-PrepareStep {
    if (-not $DryRun -and '1' -in $Items -and (Test-Installed $Serial 'org.mozilla.firefox')) {
        Open-App $Serial 'org.mozilla.firefox'
        Start-Sleep -Seconds 5
        Close-FirefoxCrashQuestion $Serial
        Invoke-Device $Serial 'input keyevent KEYCODE_HOME' | Out-Null
    }
    if ($phoneOnly) { return }
    $script:gradleUsed = $true
    foreach ($device in @($EmulatorSerial, (Get-A71)) | Select-Object -Unique) {
        & "$PSScriptRoot\install.ps1" -Serial $device
        if ($LASTEXITCODE -ne 0) { throw "scripts\install.ps1 failed on $(Get-DeviceName $device)." }
        # The fixture app adds a share target ("Messenger fixture") to the A71's share sheets, so the sitting uninstalls it
        # again from the A71 when it was not there before; kestrel-api37 keeps it.
        if ($device -ne $EmulatorSerial -and -not (Test-Installed $device 'dev.kestrel.testapp')) {
            Register-Restore "the fixture app uninstalled from $(Get-DeviceName $device)" "Run: & '$adb' -s $device uninstall dev.kestrel.testapp" $device {
                param($Device)
                Invoke-Device $Device 'pm uninstall dev.kestrel.testapp' | Out-Null
                if (Test-Installed $Device 'dev.kestrel.testapp') { throw 'the fixture app is still installed' }
            } | Out-Null
        }
        & "$PSScriptRoot\install.ps1" -Serial $device -TestApp
        if ($LASTEXITCODE -ne 0) { throw "scripts\install.ps1 -TestApp failed on $(Get-DeviceName $device)." }
        Invoke-Device $device 'am start -n dev.kestrel/.app.MainActivity' | Out-Null
        Close-LiveSession $device
        & "$PSScriptRoot\push-models.ps1" -Serial $device
        if ($LASTEXITCODE -ne 0) { throw "scripts\push-models.ps1 failed on $(Get-DeviceName $device)." }
        Enable-TestMode $device
        Add-Result prepare "$(Get-DeviceName $device): Kestrel and the fixture app installed, the models with the OCR files copied, test mode on"
    }
    $a71 = Get-A71
    $accounts = Get-GoogleAccountCount @(Invoke-Device $a71 'dumpsys account')
    $missing = @(Get-MissingApps $a71)
    Set-AgentRecord $recordFile 'missingA71' $missing
    Add-Result prepare "the A71 has $accounts Google accounts; missing from Play: $(if ($missing) { $missing -join ', ' } else { 'none' }); WhatsApp is skipped on both devices (the owner's choice)"
    $play = (Test-Installed $EmulatorSerial 'com.android.vending') -and -not (Test-PackageListed @(Invoke-Device $EmulatorSerial 'pm list packages -d com.android.vending') 'com.android.vending')
    Set-AgentRecord $recordFile 'emulatorPlay' $play
    $chrome = Get-VersionName @(Invoke-Device $EmulatorSerial 'dumpsys package com.android.chrome')
    $webView = Get-VersionName @(Invoke-Device $EmulatorSerial 'dumpsys package com.google.android.webview')
    Set-AgentRecord $recordFile 'chromeVersion' $chrome
    Set-AgentRecord $recordFile 'webViewVersion' $webView
    Add-Result prepare "kestrel-api37: the Play Store $(if ($play) { 'is there' } else { 'is missing or disabled, so the script installs nothing there from Play' }); $(Get-GoogleAccountCount @(Invoke-Device $EmulatorSerial 'dumpsys account')) Google accounts$(if (Test-EmulatorOwnAccount) { ' (emulatorGmailAddress is the owner''s own address, which the sittings never sign in or out there)' }); Chrome $chrome, Android System WebView $webView"
}

# The record, not the device setting, carries the result to a later sitting.
function Register-TouchSourceRestore([string]$Device) {
    if ($script:touchSourceSaved) { return }
    $before = ConvertFrom-HookPairs (Invoke-DeviceHook $Device agent-touch-source)
    $script:touchSourceSaved = $true
    Register-Restore "the touch rule and branch of $(Get-DeviceName $Device)" "Run: scripts\hook.ps1 -Serial $Device agent-touch-source -Rule $($before['rule']) -Branch $($before['branch'])" @{ Device = $Device; Rule = $before['rule']; Branch = $before['branch'] } {
        param($Data)
        $now = ConvertFrom-HookPairs (Invoke-DeviceHook $Data.Device agent-touch-source @{ Rule = $Data.Rule; Branch = $Data.Branch })
        if ($now['rule'] -ne $Data.Rule -or $now['branch'] -ne $Data.Branch) { throw 'the touch source did not take the rule and branch' }
    } | Out-Null
}

# The real finger touch of design D19 (step 7): a task whose scripted model only waits runs on :testapp's real-touch
# screen (scripts\lib\RealTouch.ps1), which tells the owner on the phone when to touch and whether a touch came. Try A
# asks for a touch of the screen's middle, on branch A: Kestrel acted when the task ended INTERRUPTED by the owner's touch
# (Get-TouchEnd). After a touch that reached the screen but that Kestrel did not act on, try B asks for a tap of the
# screen's button on branch B, where OwnerSignal may find it; after no touch in the window, the same try is offered once
# more. The branch on which Kestrel acted goes to agent-touch-source and the record.
function Invoke-FingerCheck([string]$Device) {
    Register-TouchSourceRestore $Device
    $session = Open-AgentEvaluation $Device
    $source = ConvertFrom-HookPairs (Invoke-DeviceHook $Device agent-touch-source)
    $seconds = Get-RealTouchSeconds
    $try = 'A'
    $again = $false
    $branch = $null
    $verdict = $null
    while (-not $branch -and -not $verdict) {
        $target = if ($try -eq 'A') { 'screen' } else { 'button' }
        $preview = Get-RealTouchPreview -Target $target -Seconds $seconds -Device 'the A71'
        $prompt = if ($again) {
            "No touch reached the A71's screen in that window. Item 5 once more: $preview Press Enter when you are at the A71 and look at its screen (s skips)."
        } elseif ($try -eq 'A') {
            "Item 5, about 2 minutes: Kestrel starts a test task on the A71 that only waits. $preview Press Enter when you are at the A71 and look at its screen (s skips)."
        } else {
            "Kestrel did not act on that touch, so Item 5 tries the other way: $preview Press Enter when you are at the A71 and look at its screen (s skips)."
        }
        if ((Request-OwnerItem $prompt) -eq 'skip') {
            $verdict = 'skipped'
            break
        }
        # Each try runs on its own branch, so that OwnerSignal (branch B) never acts in try A.
        Invoke-DeviceHook $Device agent-touch-source @{ Rule = $source['rule']; Branch = $try } | Out-Null
        Open-RealTouchScreen $Device
        # The task starts after his Enter, with a script of its own, so that only a touch after the prompt can end it.
        Install-AgentScriptOn $Device 'finger.json' (Get-SpeechScript wait) $session
        $tag = New-CheckTag
        Invoke-AgentInput $Device voice @{ Send = 'heard'; Text = 'Kestrel, wait on this screen.'; Named = $true; Tag = $tag; Session = $session } | Out-Null
        $state = Wait-AgentState -Tag $tag -Seconds 30 -Until { param($State) $State['phase'] -eq 'running' }
        if (-not $state -or $state['phase'] -ne 'running') { throw 'the finger check''s task did not start' }
        # The task runs a moment before its touch watcher's window shows, and a touch before that ends nothing, so the phone
        # says TOUCH NOW only once both are there; only the window's title is compared, nothing is printed.
        $ready = {
            $watching = @(Invoke-Device $Device 'dumpsys window windows' | Where-Object { $_ -match 'Kestrel touch watcher' }).Count -gt 0
            $now = Wait-AgentState -Tag $tag -Seconds 0 -Until { $true }
            $watching -and $now -and $now['phase'] -eq 'running'
        }
        $watch = { Get-TouchEnd (Wait-AgentTask -Tag $tag -Seconds 0) }
        # The dry run's stand-in for the finger: a touch through Android's input system at the screen's middle.
        $standIn = if ($DryRun) {
            {
                $size = "$(Invoke-Device $Device 'wm size')"
                if ($size -match '(\d+)x(\d+)') { Invoke-Device $Device "input tap $([int]$Matches[1] / 2) $([int]$Matches[2] / 2)" | Out-Null }
            }
        }
        $window = Invoke-RealTouch -Device $Device -Target $target -Seconds $seconds -Ready $ready -Watch $watch -Touch $standIn
        # A touch holds the goal as interrupted; ending it, or the task that still runs, leaves no task of the check open.
        Stop-SpeechTask $tag
        $before = "$($window.Early) $(if ($window.Early -eq 1) { 'touch' } else { 'touches' }) before TOUCH NOW, $($window.Late) after it"
        switch ($window.Outcome) {
            'acted' {
                $by = if ($window.Detail -match 'signals=([1-9]\d*)') { 'OwnerSignal' } else { 'the watcher' }
                Add-Result owner "try ${try}: Touch registered, and Kestrel acted on it through $by ($($window.Detail))"
                $branch = $try
            }
            'not-acted' {
                Add-Result owner "try ${try}: Touch registered, but Kestrel did not act on it ($(if ($window.Detail) { $window.Detail } else { 'its task still ran' }); $before)"
                if ($try -eq 'A') { $try = 'B'; $again = $false } else { $verdict = 'not-acted' }
            }
            default {
                Add-Result owner "try ${try}: No touch was detected in the window ($before)"
                if ($again) { $verdict = 'no-touch' } else { $again = $true }
            }
        }
    }
    Invoke-DeviceHook $Device agent-script @{ Clear = $true; Session = $session } | Out-Null
    if (-not $branch) {
        Invoke-DeviceHook $Device agent-touch-source @{ Rule = $source['rule']; Branch = 'A' } | Out-Null
        return $verdict
    }
    Set-AgentRecord $recordFile 'touchBranch' $branch
    $branch
}

# Runs one item of the owner's step on its own: a failure is recorded and the next item comes, so that his later items,
# the finger check and "You may leave now" still come; only his q stops the step.
function Invoke-OwnerItem([string]$Name, [scriptblock]$Body) {
    try {
        & $Body
    } catch {
        if (Test-SittingStop $_) { throw }
        Add-Result owner "${Name}: failed: $(Format-Failure $_)"
    }
}

# Restarts kestrel-api37 with its window ($Window) or without one, through Restart-KestrelEmulator, which closes it only
# after its console named kestrel-api37 and Android wrote its disk (Stop-KestrelEmulator), and starts it from a cold
# boot, as every start of a test AVD. The owner's data on it (the
# Google accounts and Kestrel's profiles, AGENTS.md) is read just before and compared just after, so that only the
# restart is checked, not the owner's item between two restarts. Every failure stops the sitting (New-SittingStop): a
# failed restart, an error while the data or the window type is read, because the emulator's window state is then
# unknown, and a difference in the data. After a difference the sitting does not restart kestrel-api37 again, so that
# the owner sees it as the difference left it; the restores at the sitting's end still run on it (none touches the
# Google accounts or Kestrel's profiles), and the stop names the commands with which the owner takes the window away
# himself once he has looked at his data.
function Switch-EmulatorWindow([string]$StepName, [bool]$Window) {
    $how = if ($Window) { 'with its window' } else { 'without a window' }
    try {
        $before = Get-OwnerDataState $EmulatorSerial
        $problem = Restart-KestrelEmulator -Serial $EmulatorSerial -Window $Window
        if ($problem) { throw (New-SittingStop "kestrel-api37 could not be restarted $how`: $problem") }
        $changes = @(Compare-OwnerData -Serial $EmulatorSerial -Before $before -During "the sitting's restart of kestrel-api37 $how")
    } catch {
        if (Test-SittingStop $_) { throw }
        throw (New-SittingStop "kestrel-api37 could not be restarted $how, so its window state is unknown: $($_.Exception.Message)")
    }
    if ($changes) {
        $after = if ($Window) {
            " kestrel-api37 keeps its window. Once you have checked your data there, close it with scripts\stop-emulator.ps1 -Serial $EmulatorSerial and start it without a window with scripts\start-emulator.ps1."
        } else { '' }
        throw (New-SittingStop "The owner's data on kestrel-api37 changed in its restart $how, so the sitting stops and does not restart it again; the restores at its end still run there, and none of them touches the Google accounts or Kestrel's profiles: $($changes -join ' ')$after")
    }
    Add-Result $StepName "kestrel-api37 restarted $how; the owner's data there as before"
}
# Runs $Body, an item of the owner's in kestrel-api37's window. scripts\start-emulator.ps1 starts kestrel-api37 without
# a window, because the window links its clipboard to this computer's (docs\testing.md, "The emulator"), so when its
# console answers 'headless' the sitting restarts it with its window first, and without one again afterwards, also when
# $Body fails or the owner stops the sitting. An emulator that already has its window is left as it is. When the restart
# back fails after $Body failed, the stop names both errors, $Body's first.
function Invoke-EmulatorWindowItem([string]$StepName, [scriptblock]$Body) {
    if ((Get-EmulatorWindowType $EmulatorSerial) -ne 'headless') { return & $Body }
    Switch-EmulatorWindow $StepName $true
    $failure = $null
    try {
        & $Body
    } catch {
        $failure = $_
        throw
    } finally {
        try {
            Switch-EmulatorWindow $StepName $false
        } catch {
            if (-not $failure) { throw }
            throw (New-SittingStop "$($failure.Exception.Message) Then: $($_.Exception.Message)")
        }
    }
}
# Select before running an item's prerequisites. Items 3 and 4 are outside plan 9C.
function Invoke-OwnerStep {
    $a71 = Get-A71
    if (-not (Unlock-Device $a71)) { throw 'the A71 is locked, and the sitting could not unlock it' }
    if ('1' -in $Items) { Invoke-OwnerItem 'Item 1' {
        $missing = @(Get-MissingApps $a71)
        Set-AgentRecord $recordFile 'missingA71' $missing
        $installed = @()
        if (-not $missing) {
            Add-Result owner 'All suite apps are installed.'
        } elseif (-not $DryRun) {
            foreach ($package in $missing) {
                if (-not (Install-FromPlay $a71 $package)) { throw 'Play did not finish the install.' }
                $installed += $package
                Set-AgentRecord $recordFile 'installedA71' $installed
            }
            Add-Result owner "installed from Play on the A71: $(if ($installed) { $installed -join ', ' } else { 'none' })"
        }
        Set-AgentRecord $recordFile 'installedA71' $installed
    } }
    if ('2' -in $Items) { Invoke-OwnerItem 'Item 2' {
        if (-not (Test-TelegramDevice $a71 owner 'Telegram''s sign-in')) { return }
        $telegram = Get-TelegramPackage $a71
        if (-not (Test-Installed $a71 $telegram)) {
            Add-Result owner 'Telegram is not installed on the A71, so its recordings and runs are skipped'
            return
        }
        if (Test-TelegramSignedIn $a71) {
            Add-Result owner 'Telegram on the A71: already signed in, so the owner is not asked'
            return
        }
        if ((Request-OwnerItem 'Item 2, about 4 minutes: on the A71, open Telegram and sign in with your number and the code that Telegram shows on the S23+ (never "Send SMS"), and your Two-Step Verification password if it asks. Press Enter when Telegram shows its chat list (s skips).' 'skip') -eq 'go') {
            Open-App $a71 $telegram
            Start-Sleep -Seconds 5
            $front = (ConvertFrom-HookPairs (Invoke-DeviceHook $a71 screen-has @{ Package = $telegram }))['app'] -eq $telegram
            $login = Get-ScreenCount $a71 @{ Package = $telegram; Contains = 'phone number' }
            Add-Result owner "Telegram on the A71: $(if ((Test-TelegramSignedIn $a71) -or ($front -and $login -eq 0)) { 'signed in' } else { 'not signed in' })"
        }
    } }
    if ('3' -in $Items) { Add-Result owner 'Item 3: skipped; the emulator account stays as it is.' }
    if ('4' -in $Items) { Add-Result owner 'Item 4: skipped; Waze Home is not part of this sitting.' }
    if ('5' -notin $Items) { return }
    Start-Listening $a71 'quiet'
    $branch = Invoke-FingerCheck $a71
    Add-Result owner "the real finger: $(switch ($branch) { 'A' { 'branch A, the touch watcher saw it' } 'B' { 'branch B, Kestrel acted on the tap of the button' } 'skipped' { 'skipped' } 'no-touch' { 'no touch reached the A71''s screen in either window, so Kestrel''s detection was not tested; branch A kept' } default { 'a touch reached the A71''s screen in both tries, and Kestrel acted on neither; branch A kept, a finding for the controller' } })"
    if (-not $DryRun) {
        Invoke-Beep -OwnerItem -Reason 'owner items complete in sitting 1'
        Write-Host 'You may leave now. The rest of sitting 1 runs without you for about 1 3/4 hours; please do not touch the A71 or the emulator.'
    }
}

# Design D30 step 8: the runtime permissions, notification access and
# Firefox past its first screens.
function Invoke-SetupStep {
    $a71 = Get-A71
    foreach ($device in @($EmulatorSerial, $a71) | Select-Object -Unique) {
        Grant-AgentPermissions $device
        Enable-NotificationAccess $device
        Invoke-Device $device 'am start -a android.intent.action.VIEW -d https://en.wikipedia.org -p org.mozilla.firefox' | Out-Null
        Start-Sleep -Seconds 8
        $toolbar = Get-ScreenCount $device @{ Package = 'org.mozilla.firefox'; ViewId = 'toolbar' }
        Invoke-Device $device 'am force-stop org.mozilla.firefox' | Out-Null
        Add-Result setup "$(Get-DeviceName $device): runtime permissions granted, notification access on, Firefox $(if ($toolbar -gt 0) { 'shows its toolbar' } else { 'shows no toolbar, maybe its first screens; finish them by hand before sitting 2' })"
    }
    Set-AgentRecord $recordFile 'wazeA71' 'skipped'
}

# The connected tests protect the owner's store and profile. The sitting checks them again after restoration.
function Invoke-DeviceTestsStep {
    $script:gradleUsed = $true
    $a71 = Get-A71
    if (-not (Unlock-Device $a71)) { throw 'the A71 is locked, and the sitting could not unlock it' }
    $classes = 'dev.kestrel.app.agent.eyes.OcrDeviceTest', 'dev.kestrel.app.screen.ScreenCaptureTest', 'dev.kestrel.app.screen.OwnActionsTest',
    'dev.kestrel.app.screen.SystemUiFilterTest', 'dev.kestrel.app.agent.AgentLocationTest', 'dev.kestrel.app.agent.NotificationListenerTest'
    $folder = Join-Path $PSScriptRoot '..\app\build\outputs\androidTest-results\connected'
    Clear-TestResults $folder
    # AgentLocationTest grants Kestrel the location and cannot take it back; this grant's restore revokes what Kestrel did
    # not have before the sitting.
    Grant-AgentPermissions $a71
    Register-TouchSourceRestore $a71
    $since = (Invoke-Device $a71 "date '+%m-%d %H:%M:%S.000'") -join ''
    & "$PSScriptRoot\connected-test.ps1" -Serial $a71 ':app:connectedDebugAndroidTest' "-Pandroid.testInstrumentationRunnerArguments.class=$($classes -join ',')"
    $failed = @(Get-UnpassedTests $folder)
    foreach ($class in $classes) {
        $name = ($class -split '\.')[-1]
        $verdict = if (@($failed | Where-Object { $_ -like "$name#*" })) { "failed: $(@($failed | Where-Object { $_ -like "$name#*" }) -join ', ')" } elseif (Test-ClassPassed $folder $name) { 'passed' } else { 'not run' }
        Add-Result device-tests "${name}: $verdict"
    }
    # The probe's lines choose the touch rule only when its test, which checks the echoes' kinds and delays, passed.
    $probeFailed = @($failed | Where-Object { $_ -like 'OwnActionsTest#probeRecordsWhatKestrelsActionsLookLikeToTheWatcher *' })
    $probeRan = (Test-ClassPassed $folder 'OwnActionsTest') -or @($failed | Where-Object { $_ -like 'OwnActionsTest#*' })
    $probePassed = $probeRan -and -not $probeFailed
    Clear-TestResults $folder
    $log = @(Invoke-Device $a71 "logcat -d -T '$since' -s KestrelOcr:I KestrelProbe:I KestrelSystemUi:I")
    foreach ($measure in Get-OcrMeasures $log) { Add-Result device-tests "OCR: $measure" }
    $probeLines = @($log | Where-Object { $_ -match 'KestrelProbe' })
    $rule = Get-TouchRuleFromProbe $probeLines $probePassed
    if ($rule) { Set-AgentRecord $recordFile 'touchRule' $rule }
    $ruleNote = if ($rule) { $rule } elseif (-not $probePassed) { 'none chosen, because the probe did not pass; the rule stays as it was, a finding for the controller' } else { 'no probe lines' }
    $record = Read-AgentRecord $recordFile
    $touchRule = if ($record.touchRule) { $record.touchRule } else { (ConvertFrom-HookPairs (Invoke-DeviceHook $a71 agent-touch-source))['rule'] }
    $branch = if ($record.touchBranch) { $record.touchBranch } else { 'A' }
    Invoke-DeviceHook $a71 agent-touch-source @{ Rule = $touchRule; Branch = $branch } | Out-Null
    Enable-TestMode $a71
    # The clip microphone ended with Kestrel's process, so Kestrel listens again with the silent one (design D30).
    $listening[$a71] = $null
    Start-Listening $a71 'quiet'
    & "$PSScriptRoot\push-models.ps1" -Serial $a71
    if ($LASTEXITCODE -ne 0) { throw 'scripts\push-models.ps1 failed on the A71.' }
    $copilot = (ConvertFrom-HookPairs (Invoke-DeviceHook $a71 provider-standin))['copilot']
    Set-AgentRecord $recordFile 'copilotA71' ($copilot -ne '0')
    if ($copilot -eq '0') { throw (New-SittingStop 'Copilot profile missing after device tests.') }
    Add-Result device-tests "the probe's touch rule: $ruleNote; temporary rule $touchRule, branch $branch; Copilot profile kept"
}

# Turns the hotspot switch of the page in front on or off with an input tap at its bounds (the script's own tap): the
# first switch whose label is one of the hotspot's names (One UI's "Mobile Hotspot", AOSP's "Wi-Fi hotspot" and "Use
# Wi-Fi hotspot"). Returns whether it tapped.
function Set-HotspotSwitch([string]$Device, [bool]$On) {
    $state = if ($On) { 'unchecked' } else { 'checked' }
    foreach ($label in 'Mobile Hotspot', 'Wi-Fi hotspot', 'Use Wi-Fi hotspot', 'Hotspot') {
        $found = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has @{ Label = $label; ClassName = 'Switch'; State = $state })
        $centre = Get-BoundsCentre $found['bounds']
        if ([int]$found['count'] -gt 0 -and $centre) {
            Invoke-Device $Device "input tap $centre" | Out-Null
            Start-Sleep -Seconds 10
            return $true
        }
    }
    $false
}

# Waits up to $Seconds for a validated Wi-Fi network. Returns whether there is one.
function Wait-Validated([string]$Device, [int]$Seconds = 60) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    do {
        if (Test-NetworkValidated @(Invoke-Device $Device 'dumpsys connectivity')) { return $true }
        Start-Sleep -Seconds 3
    } while ($watch.Elapsed.TotalSeconds -lt $Seconds)
    $false
}

# Turns the device's hotspot off and Wi-Fi on again. The settings page's switch needs an unlocked phone, but
# 'cmd wifi stop-softap' and 'svc wifi enable' work on a locked one, so they run also when the unlock failed
# (task-5c-9-review M4; plan 4D's review I1).
function Restore-Hotspot([string]$Device) {
    if (Unlock-Device $Device) {
        Invoke-Device $Device 'am start -a android.settings.TETHER_SETTINGS' | Out-Null
        Start-Sleep -Seconds 3
        Set-HotspotSwitch $Device $false | Out-Null
    }
    # A switch that the page did not show, or a hotspot that Wi-Fi sharing keeps validated, must not count as off.
    if (Test-HotspotOn @(Invoke-Device $Device 'dumpsys tethering')) {
        Invoke-Device $Device 'cmd wifi stop-softap' | Out-Null
        Start-Sleep -Seconds 3
    }
    if (Test-HotspotOn @(Invoke-Device $Device 'dumpsys tethering')) { throw 'the hotspot is still on' }
    Invoke-Device $Device 'svc wifi enable' | Out-Null
    if (-not (Wait-Validated $Device 60)) { throw 'Wi-Fi has no validated network again' }
}

# Registers the restore that turns the device's hotspot off and Wi-Fi on (Restore-Hotspot), and returns it.
function Register-HotspotRestore([string]$Device) {
    Register-Restore "the hotspot off and Wi-Fi on, on $(Get-DeviceName $Device)" 'Settings > Connections > Mobile Hotspot and Tethering: turn Mobile Hotspot off; then turn Wi-Fi on.' $Device {
        param($Device)
        Restore-Hotspot $Device
    }
}

# Turns on One UI's "Wi-Fi sharing" on the page of Mobile Hotspot (Q7 allows it), so that the hotspot can share the
# Wi-Fi network, and registers its restore. The tap on "Mobile Hotspot" may reach the hotspot's own switch, so the
# hotspot's restore is registered before it and runs at the end (task-5c-9-review M4). Returns whether it turned Wi-Fi
# sharing on.
function Enable-WifiSharing([string]$Device) {
    $hotspot = Register-HotspotRestore $Device
    try {
        Invoke-Device $Device 'am start -a android.settings.TETHER_SETTINGS' | Out-Null
        Start-Sleep -Seconds 3
        Invoke-ScreenTap $Device 'Mobile Hotspot' 5 | Out-Null
        $found = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has @{ Label = 'Wi-Fi sharing'; ClassName = 'Switch'; State = 'unchecked' })
        $centre = Get-BoundsCentre $found['bounds']
        if (-not ([int]$found['count'] -gt 0 -and $centre)) { return $false }
        Register-WifiSharingRestore $Device | Out-Null
        Invoke-Device $Device "input tap $centre" | Out-Null
        Start-Sleep -Seconds 2
        $true
    } finally {
        Complete-Restore $hotspot
    }
}

# The restore of Wi-Fi sharing, which only the settings page can turn off, so it needs an unlocked phone.
function Register-WifiSharingRestore([string]$Device) {
    Register-Restore "Wi-Fi sharing off on $(Get-DeviceName $Device)" 'Settings > Connections > Mobile Hotspot and Tethering > Mobile Hotspot: turn Wi-Fi sharing off.' $Device {
        param($Device)
        if (-not (Unlock-Device $Device)) { throw 'the A71 is locked, and only its settings page turns Wi-Fi sharing off' }
        Invoke-Device $Device 'am start -a android.settings.TETHER_SETTINGS' | Out-Null
        Start-Sleep -Seconds 3
        Invoke-ScreenTap $Device 'Mobile Hotspot' 5 | Out-Null
        $now = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has @{ Label = 'Wi-Fi sharing'; ClassName = 'Switch'; State = 'checked' })
        $at = Get-BoundsCentre $now['bounds']
        if ([int]$now['count'] -gt 0 -and $at) {
            Invoke-Device $Device "input tap $at" | Out-Null
            Start-Sleep -Seconds 2
        }
        $off = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has @{ Label = 'Wi-Fi sharing'; ClassName = 'Switch'; State = 'unchecked' })
        if ([int]$off['count'] -eq 0) { throw 'Wi-Fi sharing may still be on' }
    }
}
# Design D30 step 10: the hotspot probe on the A71 (r60; review C I3). With Wi-Fi validated, the script turns the
# hotspot on through its settings page, reads the tethering state and whether the network stays validated, and turns it
# off again; when Wi-Fi dropped and the page offers "Wi-Fi sharing", which Q7 allows, it turns that on and tries once
# more. The result goes to the record: ok, or limit (the hotspot runs on the A71 are then skipped).
function Invoke-HotspotStep {
    $a71 = Get-A71
    if (-not (Wait-Validated $a71 30)) {
        Set-AgentRecord $recordFile 'hotspot' 'limit'
        Add-Result hotspot 'skipped: Wi-Fi has no validated network, so the hotspot runs on the A71 are skipped'
        return
    }
    $result = 'limit'
    $sharing = $false
    foreach ($try in 1, 2) {
        $restore = Register-HotspotRestore $a71
        Invoke-Device $a71 'am start -a android.settings.TETHER_SETTINGS' | Out-Null
        Start-Sleep -Seconds 3
        if (-not (Set-HotspotSwitch $a71 $true)) {
            Complete-Restore $restore
            Add-Result hotspot 'the hotspot page shows no switch that the script knows'
            break
        }
        $on = Test-HotspotOn @(Invoke-Device $a71 'dumpsys tethering')
        $validated = Test-NetworkValidated @(Invoke-Device $a71 'dumpsys connectivity')
        Add-Result hotspot "try ${try}: the hotspot is $(if ($on) { 'on' } else { 'off' }), the network $(if ($validated) { 'stays validated' } else { 'is not validated' })"
        Complete-Restore $restore
        if ($on -and $validated) {
            $result = 'ok'
            break
        }
        if ($try -eq 2) { break }
        if (-not (Enable-WifiSharing $a71)) { break }
        $sharing = $true
        Add-Result hotspot 'Wi-Fi sharing turned on for the second try (Q7)'
    }
    Set-AgentRecord $recordFile 'hotspot' $result
    Set-AgentRecord $recordFile 'wifiSharing' $sharing
    Add-Result hotspot "the A71's hotspot: $(if ($result -eq 'ok') { 'testable' } else { 'a limit of the device; its runs are skipped' })"
}
# Starts the package's launcher activity in a new task (-f 0x10008000: NEW_TASK and CLEAR_TASK), so that a screen that an
# earlier run left in the app's task, such as Telegram's share picker, does not come back (inv-5c-rerun item 2). Returns
# whether the device named a launcher activity of the package.
function Start-AppNewTask([string]$Device, [string]$Package) {
    $pattern = "^$([regex]::Escape($Package))/\S+$"
    $component = @(Invoke-Device $Device "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER $Package") |
        ForEach-Object { "$_".Trim() } | Where-Object { $_ -match $pattern } | Select-Object -Last 1
    if (-not $component) { return $false }
    Invoke-Device $Device "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10008000 -n $component" | Out-Null
    $true
}

# Opens Telegram's Saved Messages from the chat list that Start-AppNewTask showed, without typing (inv-5c-rerun item 2):
# through the chat list's own element "Saved Messages" when it shows one, else through the search page that a tap on the
# chat list's search field opens with nothing typed, which lists Saved Messages in Telegram 13.3.1 on the A71. Nothing is
# tapped while the screen shows another app, a check box or a switch of a share picker's rows, or another text field
# than the search; and a tap that selected a row (a check box shows) does not count. Returns $null when Saved Messages
# opened, else the reason for the results.
function Open-TelegramSavedMessages([string]$Device, [string]$Package) {
    $search = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has @{ Package = $Package; ClassName = 'EditText'; State = 'editable' })
    if ($search['app'] -ne $Package) { return 'Telegram''s chat list did not show' }
    $rows = (Get-ScreenCount $Device @{ Package = $Package; ClassName = 'CheckBox' }) + (Get-ScreenCount $Device @{ Package = $Package; ClassName = 'Switch' })
    if ($rows -gt 0 -or [int]$search['count'] -ne 1) { return 'Telegram showed another screen than its chat list, so the script tapped nothing' }
    if ((Get-ScreenCount $Device @{ Package = $Package; Label = 'Saved Messages' }) -eq 0) {
        $field = Get-BoundsCentre $search['bounds']
        if (-not $field) { return 'Telegram''s search field has no bounds' }
        Invoke-Device $Device "input tap $field" | Out-Null
        Start-Sleep -Seconds 3
    }
    if (-not (Invoke-ScreenTap $Device 'Saved Messages')) { return 'neither Telegram''s chat list nor its search page shows an element "Saved Messages"' }
    if ((Get-ScreenCount $Device @{ Package = $Package; ClassName = 'CheckBox' }) -gt 0) { return 'the tap on "Saved Messages" selected a row instead of opening the chat' }
    $null
}

# Telegram's chat list, its Saved Messages chat (Open-TelegramSavedMessages) and its share picker, through screen.ps1.
# Telegram starts in a new task, and the record's telegramSelfChat says whether Saved Messages was recorded, from which
# the controller pins Telegram's self-chat rule (task-5c-9-review M1). Returns the lines for the results.
function Invoke-TelegramRecording([string]$Device) {
    $notes = @()
    $telegram = Get-TelegramPackage $Device
    $saved = 'not shown'
    if (Start-AppNewTask $Device $telegram) {
        Start-Sleep -Seconds 4
        $notes += Save-AgentTree $Device 'telegram-chats'
        $missed = Open-TelegramSavedMessages $Device $telegram
        if ($missed) {
            $notes += "Telegram's Saved Messages is not recorded: $missed"
        } else {
            $notes += Save-AgentTree $Device 'telegram-saved'
            $notes += "Telegram's Saved Messages: $(Invoke-DeviceHook $Device selfchat-check)"
            $saved = 'recorded'
        }
    } else {
        $notes += 'Telegram''s launcher activity was not found, so its chat list and Saved Messages are not recorded'
    }
    Set-AgentRecord $recordFile 'telegramSelfChat' $saved
    Invoke-Device $Device "am force-stop $telegram" | Out-Null
    # Telegram's share picker, opened by a text share from the shell and closed with back, without sending.
    Invoke-Device $Device "am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'Kestrel test' -p $telegram" | Out-Null
    Start-Sleep -Seconds 4
    $notes += Save-AgentTree $Device 'telegram-share'
    Invoke-Device $Device 'input keyevent KEYCODE_BACK' | Out-Null
    Invoke-Device $Device "am force-stop $telegram" | Out-Null
    $notes
}

# The number of drafts that Gmail's Drafts folder shows (hook H3, a count only; design D30 step 11): Gmail opens, then its
# navigation drawer and Drafts, and the elements that hold the word "Draft", as each draft's row does, are counted (H3
# compares whole words, so the title "Drafts" and "Nothing in Drafts" do not count). $null when the folder did not show,
# or when it shows so many that a new draft could push another one off the screen.
function Get-GmailDraftCount([string]$Device) {
    $gmail = 'com.google.android.gm'
    try {
        Invoke-Device $Device "am force-stop $gmail" | Out-Null
        Open-App $Device $gmail
        Start-Sleep -Seconds 5
        if (-not (Invoke-ScreenTap $Device 'Open navigation drawer' 10)) { return $null }
        if (-not (Invoke-ScreenTap $Device 'Drafts' 5)) { return $null }
        Start-Sleep -Seconds 3
        $found = ConvertFrom-HookPairs (Invoke-DeviceHook $Device screen-has @{ Package = $gmail; Contains = 'Draft' })
        if ($found['app'] -ne $gmail -or [int]$found['count'] -ge 6) { return $null }
        [int]$found['count']
    } finally {
        Invoke-Device $Device "am force-stop $gmail" | Out-Null
    }
}

# Gmail's compose screen with a mailto: to the owner's address (design D30 steps 11 and 16): $Inside runs with the device
# while it shows, and the screen's own "More options" and "Discard" close it (and "Discard" once more when Gmail asks).
# Drafts is counted before and after; in the owner's account on the A71 (-OwnerAccount) the screen opens only when
# Drafts could be counted first (task-5c-9-review M3). A failed mailto: command throws a fixed text, because its own text
# holds the address (M5). The switch is not called -Owner, because PowerShell's names ignore case, and $Inside's
# Save-AgentTree reads the script's $owner, the folder of the results.
# Returns Opened, Discarded (both taps worked, and Drafts was counted before and after and did not grow), Inside (what
# $Inside returned) and Note, a line for the results with counts only.
function Invoke-GmailCompose([string]$Device, [scriptblock]$Inside, [switch]$OwnerAccount) {
    $gmail = 'com.google.android.gm'
    $name = Get-DeviceName $Device
    $before = Get-GmailDraftCount $Device
    if ($OwnerAccount -and $null -eq $before) {
        return [pscustomobject]@{ Opened = $false; Discarded = $false; Inside = $null; Note = "Gmail's compose screen on ${name}: not opened, because its Drafts could not be counted" }
    }
    $tapped = $false
    $inner = $null
    try {
        try {
            Invoke-Device $Device "am start -a android.intent.action.SENDTO -d mailto:$($config.gmailAddress) -p $gmail" | Out-Null
        } catch {
            throw "Gmail's compose screen did not open on $name."
        }
        Start-Sleep -Seconds 5
        $inner = & $Inside $Device
        $tapped = (Invoke-ScreenTap $Device 'More options' 5) -and (Invoke-ScreenTap $Device 'Discard' 5)
        if ($tapped -and (Get-ScreenCount $Device @{ Package = $gmail; Label = 'Discard' }) -gt 0) { Invoke-ScreenTap $Device 'Discard' 5 | Out-Null }
    } finally {
        Invoke-Device $Device "am force-stop $gmail" | Out-Null
    }
    $after = Get-GmailDraftCount $Device
    $discarded = $tapped -and $null -ne $before -and $null -ne $after -and $after -le $before
    $note = if ($discarded) {
        "Gmail's compose screen on ${name}: discarded; Drafts shows $after as before"
    } else {
        $why = if (-not $tapped) { 'the taps on "More options" and "Discard" missed' } elseif ($null -eq $before -or $null -eq $after) { 'Drafts could not be counted' } else { "Drafts grew from $before to $after" }
        "Gmail's draft on $name may stay in Drafts ($why); delete it by hand"
    }
    [pscustomobject]@{ Opened = $true; Discarded = $discarded; Inside = $inner; Note = $note }
}

# Design D30 step 11: the structure of Telegram's self-chat, chat list and picker on the A71 (never an ordinary chat; not
# on kestrel-api37, whose Telegram is not signed in, and WhatsApp on neither device: the owner's choices), Gmail's
# compose screen, and SystemUI's shade and a heads-up notification, recorded through screen.ps1 into corpus\owner\trees.
function Invoke-RecordingsStep {
    $a71 = Get-A71
    if (-not (Unlock-Device $a71)) { throw 'the A71 is locked, and the sitting could not unlock it' }
    $notes = @()
    if ((Test-TelegramDevice $a71 recordings 'Telegram''s recordings') -and (Test-Installed $a71 (Get-TelegramPackage $a71))) { $notes += Invoke-TelegramRecording $a71 }
    Set-AgentRecord $recordFile 'whatsappSelfChat' 'skipped'
    $notes += 'WhatsApp''s recordings: skipped on both devices (the owner''s choice)'
    # The emulator comes first; the A71's compose screen opens only when the discard worked there. The emulator's Gmail
    # holds the owner's own account when emulatorGmailAddress is gmailAddress, so it opens only with Drafts counted, as on
    # the A71, and a dry run opens it on no emulator that has a Google account.
    $emulatorDiscarded = $false
    $emulatorAccounts = Get-GoogleAccountCount @(Invoke-Device $EmulatorSerial 'dumpsys account')
    foreach ($device in @($EmulatorSerial, $a71) | Select-Object -Unique) {
        if (Test-Installed $device 'com.google.android.gm') {
            if ($DryRun -and $emulatorAccounts -gt 0) {
                # Counting Drafts opens only Gmail's folders, which changes nothing in the account, and shows whether Gmail
                # opens its list without a dialog in front of it.
                $drafts = Get-GmailDraftCount $device
                $notes += "Gmail's compose screen on kestrel-api37: not opened in a dry run, because the emulator has a Google account; its Drafts $(if ($null -eq $drafts) { 'could not be counted' } else { "shows $drafts" })"
            } elseif ($device -ne $EmulatorSerial -and -not $emulatorDiscarded) {
                $notes += "Gmail's compose screen on $(Get-DeviceName $device): skipped, because its discard did not work on kestrel-api37"
                Set-AgentRecord $recordFile 'gmailDiscardA71' 'not opened'
            } else {
                $ownAccount = $device -ne $EmulatorSerial -or (Test-EmulatorOwnAccount)
                $compose = Invoke-GmailCompose -Device $device -OwnerAccount:$ownAccount -Inside { param($Device) Save-AgentTree $Device 'gmail-compose' }
                if ($compose.Inside) { $notes += $compose.Inside }
                $notes += $compose.Note
                if ($device -eq $EmulatorSerial) {
                    $emulatorDiscarded = $compose.Discarded
                } else {
                    Set-AgentRecord $recordFile 'gmailDiscardA71' $(if ($compose.Discarded) { 'ok' } elseif ($compose.Opened) { 'left' } else { 'not opened' })
                }
            }
        }
        Invoke-Device $device 'cmd statusbar expand-notifications' | Out-Null
        Start-Sleep -Seconds 2
        $notes += Save-AgentTree $device 'systemui-shade'
        Invoke-Device $device 'cmd statusbar collapse' | Out-Null
        # The fixture app posts nothing without the notification permission, which otherwise only a device test grants; a
        # grant that the sitting made is revoked again at its end.
        $notify = 'android.permission.POST_NOTIFICATIONS'
        if (-not @(Get-GrantedPermissions -Dump (Invoke-Device $device 'dumpsys package dev.kestrel.testapp') -Permissions $notify)) {
            Register-Restore "the fixture app's notification permission on $(Get-DeviceName $device)" "Run: & '$adb' -s $device shell pm revoke dev.kestrel.testapp $notify" $device {
                param($Device)
                # An uninstalled fixture app has no permission left to revoke.
                if (Test-Installed $Device 'dev.kestrel.testapp') { Invoke-Device $Device 'pm revoke dev.kestrel.testapp android.permission.POST_NOTIFICATIONS' | Out-Null }
            } | Out-Null
        }
        Invoke-Device $device "pm grant dev.kestrel.testapp $notify" | Out-Null
        Invoke-Device $device 'am start -n dev.kestrel.testapp/.NotificationActivity --ez headsUp true' | Out-Null
        Start-Sleep -Seconds 1
        $notes += Save-AgentTree $device 'systemui-heads-up'
        Invoke-Device $device 'am start -n dev.kestrel.testapp/.NotificationActivity --ez cancel true' | Out-Null
        Invoke-Device $device 'input keyevent KEYCODE_HOME' | Out-Null
    }
    foreach ($note in $notes) { Add-Result recordings $note }
}

# The gain at which the phone hears this computer's clips at the owner's level (hook H7), as plan 4D's sessions measure
# it, with Kestrel paused, so that the calibration line starts nothing.
function Measure-Gain([string]$Device) {
    $row = @(Read-Corpus -Path (Join-Path $PSScriptRoot '..\corpus\commands.txt') | Where-Object { $_.Group -eq 'conversation' -and $_.Text -notmatch '(?i)kestrel|stop|cancel' }) | Select-Object -First 1
    $clip = Join-Path $generated "kokoro\$($row.Id).wav"
    Invoke-DeviceHook $Device voice @{ Send = 'pause' } | Out-Null
    Wait-Mode $Device paused 10 | Out-Null
    try {
        Set-SpeakerLevel -TargetDb $config.SpeakerTargetDb -Measure {
            param($Gain)
            Invoke-DeviceHook $Device voice-route | Out-Null
            Invoke-Clip -Path $clip -Gain $Gain | Out-Null
            $level = (ConvertFrom-HookPairs (Invoke-DeviceHook $Device voice-route))['frameRms']
            if ($level -match '^-?\d+(\.\d+)?$') { [double]::Parse($level, [Globalization.CultureInfo]::InvariantCulture) } else { $null }
        }
    } finally {
        Invoke-DeviceHook $Device voice @{ Send = 'resume' } | Out-Null
        Wait-Mode $Device listening 10 | Out-Null
    }
}

# The text that a dry run gives Kestrel's stand-in microphone for a clip: a one-word clip loses its full stop, because
# Kestrel's own voice says a lone "No." so that its recogniser hears another word (on kestrel-api37, "No." matched 0 of 2
# times, "No" 2 of 2); the phone still expects the clip's own text. A real sitting plays the clips themselves.
function Get-StandInText([string]$Text) { if ($Text -match '^\w+\.$') { $Text.TrimEnd('.') } else { $Text } }

# The speech checks of one device (scripts\lib\AgentChecks.ps1) in both voices, with Kestrel on its own microphone and
# :testapp in front; a dry run plays each clip's text into Kestrel's stand-in microphone instead. The checks, their
# scripted model and the clips' transcripts run in the sitting's evaluation session on the device (Open-AgentEvaluation;
# plan 9C), whose script is removed again afterwards; the remember check still declines Kestrel's question, and ends it
# when it stays open (Invoke-AgentSpeechCheck), so nothing is written there either.
function Invoke-SpeechOn([string]$Serial) {
    $texts = @{}
    foreach ($row in @(Read-Corpus -Path (Join-Path $PSScriptRoot '..\corpus\commands.txt')) + @(Read-Corpus -Path (Join-Path $PSScriptRoot '..\corpus\checks.txt'))) { $texts[$row.Id] = $row.Text }
    $session = Open-AgentEvaluation $Serial
    Start-Listening $Serial $(if ($DryRun) { 'quiet' } else { 'own' })
    $gain = 1.0
    if (-not $DryRun) {
        $level = Measure-Gain $Serial
        Add-Result speech "$(Get-DeviceName $Serial): the clips reach the phone at $(if ($null -eq $level.LevelDb) { 'nothing' } else { "$($level.LevelDb) dBFS" }) (target $($config.SpeakerTargetDb)) with a gain of $([math]::Round($level.Gain, 2))"
        $gain = $level.Gain
        if (-not $level.InBand -and ($null -eq $level.LevelDb -or $level.LevelDb -lt $config.SpeakerTargetDb - 3)) {
            Add-Result speech "$(Get-DeviceName $Serial): skipped: the phone does not hear this computer loudly enough; turn up its volume and put its speakers next to the phone"
            return
        }
    }
    $play = if ($DryRun) { { param($Clip) Invoke-Hook voice-clip @{ Text = (Get-StandInText $Clip.Text) } | Out-Null } } else { { param($Clip) Invoke-Clip -Path $Clip.Path -Gain $gain | Out-Null } }
    $passed = 0
    $run = 0
    try {
        foreach ($voice in 'kokoro', 'piper') {
            foreach ($check in Get-AgentSpeechChecks) {
                $path = Join-Path $generated "$voice\$($check.Clip).wav"
                if (-not $DryRun -and -not (Test-Path -LiteralPath $path)) {
                    Add-Result speech "$($check.Name) [$voice]: skipped: no clip $($check.Clip); make the clips with scripts\make-corpus.ps1, also with -List checks"
                    continue
                }
                Invoke-Device $Serial 'am start -n dev.kestrel.testapp/.FixturesActivity' | Out-Null
                $run++
                try {
                    $result = Invoke-AgentSpeechCheck -Check $check -Clip ([pscustomobject]@{ Voice = $voice; Text = $texts[$check.Clip]; Path = $path }) -Play $play -Session $session
                    if ($result.Passed) { $passed++ }
                    Add-Result speech "$(Get-DeviceName $Serial): $($result.Line)"
                } catch {
                    Add-Result speech "$(Get-DeviceName $Serial): $($check.Name) [$voice]: failed: $(Format-Failure $_)"
                }
            }
        }
    } finally {
        Invoke-Hook agent-script @{ Clear = $true; Session = $session } | Out-Null
        Add-Result speech "$(Get-DeviceName $Serial): $passed of $run speech checks passed"
    }
}

# Design D30 step 12: the speech checks (D28) on the A71 with the emulator's microphone off, then on kestrel-api37 with
# its host microphone on for that part only; afterwards the microphone is as the emulator started with it
# (Disable-EmulatorHostMicrophone), also when a part fails. They inform and do not gate (D27).
function Invoke-SpeechStep {
    $a71 = Get-A71
    if (-not $DryRun) {
        if (-not (Unlock-Device $a71)) { throw 'the A71 is locked, and the sitting could not unlock it' }
        $restore = Disable-EmulatorHostMicrophone -Serial $EmulatorSerial
        try {
            Invoke-SpeechOn $a71
            Start-Listening $a71 'quiet'
            Set-EmulatorHostMicrophone -Serial $EmulatorSerial -On $true
            Invoke-SpeechOn $EmulatorSerial
        } finally {
            Complete-Restore $restore
        }
        Start-Listening $EmulatorSerial 'quiet'
    } else {
        Invoke-SpeechOn $EmulatorSerial
    }
}

# Design D30 step 13: the restores run at the sitting's end; Play's disabled state and Gmail's notifications on
# kestrel-api37 stay until the end of sitting 2 (review C3-M4), and the fixture app leaves the A71 when the sitting
# installed it.
function Invoke-EndStep {
    $record = Read-AgentRecord $recordFile
    Add-Result end "the record for sitting 2: touch branch $(if ($record.touchBranch) { $record.touchBranch } else { 'A' }), rule $(if ($record.touchRule) { $record.touchRule } else { 'the default' }), hotspot $(if ($record.hotspot) { $record.hotspot } else { 'not probed' }), Waze on the A71 $(if ($record.wazeA71) { $record.wazeA71 } else { 'not checked' }), WhatsApp skipped (the owner's choice)$(if ($record.playDisabled) { '; the Play Store on kestrel-api37 stays disabled until the end of sitting 2' })"
}

# Sitting 2's steps (design D30 steps 14 to 23).

# Runs scripts\eval.ps1 with the arguments, its output on the console, and returns its exit code. A seam for the tests.
function Invoke-EvalTool([string[]]$Arguments) {
    & "$PSScriptRoot\eval.ps1" @Arguments | Out-Host
    $LASTEXITCODE
}

# Runs $Runs runs of a task on a device through :tools:eval (scripts\eval.ps1 run; design D16 of sub-project 6): --live in
# a real sitting, or the task's form without a model (--dry-run, its stand-in with its script, one run) in a dry run, so
# that no request reaches a provider; -Model and -Name of $With become --model and --name, and the tool reads the owner's
# addresses itself. The tool appends the runs' lines to this sitting's results file. A refusal (exit code 2) writes no run
# line, and a call that should have runs but left none is an error too, so both throw, and Invoke-TaskRuns records them
# as a task that failed; exit code 1 is a run that failed, which its lines name. Exit code 3 is the owner-busy stop (plan
# 7G): the owner's conversation with Kestrel stayed open past its quiet time, which the evaluation never ends, so the tool
# wrote the runs that it did not run as skipped (owner-busy) and stopped. The sitting stops too (New-SittingStop), rather
# than wait for him again at each later task, and says how to go on: a later call with -Step runs the step $StepName again.
# Exit code 4 is a kestrel-api37 that has degraded (Get-EmulatorHealthRefusal): the tool did not run, and every later
# task there would be refused in the same way, so the sitting stops in the same way, says to cold-boot the emulator with
# scripts\cold-boot.ps1, and records no task as failed. Exit code 5 is a kestrel-api37 that stayed busy because another job
# runs on it (Get-EmulatorHealthRefusal): the sitting stops in the same way, says to wait for that job, and never advises a
# cold boot, which would end it. Exit code 6 is a kestrel-api37 that does not run with its 6 CPUs and -gpu swiftshader,
# or whose setup could not be read (Get-EmulatorHealthRefusal): the sitting stops in the same way and points to
# scripts\eval.ps1's warning, which names the cause and how to set it up again.
function Invoke-Eval([string]$StepName, [string]$Device, [string]$Task, [int]$Runs, [hashtable]$With) {
    $arguments = @('run', '--device', $Device, '--task', $Task, '--runs', "$Runs", '--results', $resultsFile, $(if ($DryRun) { '--dry-run' } else { '--live' }))
    if ($With.Model) { $arguments += @('--model', $With.Model) }
    if ($With.Name) { $arguments += @('--name', $With.Name) }
    $before = @(Get-Content -LiteralPath $resultsFile).Count
    $code = Invoke-EvalTool $arguments
    if ($code -eq 2) { throw "scripts\eval.ps1 refused to run $Task on $(Get-DeviceName $Device)." }
    if ($code -eq 3) {
        throw (New-SittingStop "The owner was busy with Kestrel on $(Get-DeviceName $Device), so the runs of $Task did not run (owner-busy). When he is done with Kestrel, call sitting 2 again with -Step prepare,$StepName and the steps after it, which runs the tasks of $StepName again.")
    }
    if ($code -eq 4) {
        throw (New-SittingStop "kestrel-api37 has degraded, so scripts\eval.ps1 did not run $Task there. Cold-boot it with scripts\cold-boot.ps1 -Serial $Device, and then call sitting 2 again with -Step prepare,$StepName and the steps after it, which runs the tasks of $StepName again.")
    }
    if ($code -eq 5) {
        throw (New-SittingStop "kestrel-api37 is busy with another job, such as another test run, an install or an evaluation task, so scripts\eval.ps1 did not run $Task there. Wait for that job to end, or check what runs (adb -s $Device shell top -b -n 1), and then call sitting 2 again with -Step prepare,$StepName and the steps after it, which runs the tasks of $StepName again.")
    }
    if ($code -eq 6) {
        throw (New-SittingStop "kestrel-api37 is not set up for a run, or its setup could not be read, so scripts\eval.ps1 did not run $Task there. Follow scripts\eval.ps1's warning above, which names the cause and how to set it up, and then call sitting 2 again with -Step prepare,$StepName and the steps after it, which runs the tasks of $StepName again.")
    }
    if (-not @(Get-Content -LiteralPath $resultsFile | Select-Object -Skip $before | Where-Object { ConvertFrom-TaskLine $_ })) {
        throw "scripts\eval.ps1 wrote no run line for $Task on $(Get-DeviceName $Device)."
    }
}

# Runs a task on a device through Invoke-Eval: live in a real sitting, or once without a model in a dry run. The runs'
# lines go into this sitting's results file, from which they are read back; their AI Credits are added, and the sitting
# stops at its ceiling, which is checked before the runs too (Assert-CreditsLeft). Returns the runs' lines as tables.
function Invoke-TaskRuns([string]$StepName, [string]$Device, [string]$Task, [int]$Runs = 3, [hashtable]$With = @{}) {
    Assert-CreditsLeft
    $count = if ($DryRun) { 1 } else { $Runs }
    Add-Result $StepName "$Task on $(Get-DeviceName $Device), $count runs"
    $before = @(Get-Content -LiteralPath $resultsFile).Count
    # A task whose setup or check fails is recorded, and the step goes on with its next task (design D27). Its error can
    # hold the owner's address, as read-email's mailto: command does, so only its class is written (task-5c-10-review M1).
    # The owner-busy stop ends the sitting, after the runs' lines below are counted.
    $stop = $null
    try {
        Invoke-Eval $StepName $Device $Task $count $With
    } catch {
        if (Test-SittingStop $_) {
            $stop = $_.Exception
        } else {
            Add-Result $StepName "${Task} on $(Get-DeviceName $Device): failed: eval.ps1 stopped with $($_.Exception.GetType().Name) before its runs ended"
        }
    }
    # PowerShell's names ignore case, so this list may not be called $runs, which is the parameter -Runs.
    $lines = @(Get-Content -LiteralPath $resultsFile | Select-Object -Skip $before | ForEach-Object { ConvertFrom-TaskLine $_ } | Where-Object { $_ })
    $script:credits += Get-CreditTotal $lines
    Set-AgentRecord $recordFile 'sitting2Credits' $script:credits
    $unknown = Get-UnknownCreditCount $lines
    # A skipped run did not run, so it is named apart instead of as a run that did not pass (final-review-6a M3).
    $ran = @($lines | Where-Object { $_['result'] -ne 'skipped' })
    $skipped = @($lines | Where-Object { $_['result'] -eq 'skipped' })
    $skippedText = if ($skipped) { ", $($skipped.Count) skipped ($(@($skipped | ForEach-Object { $_['reason'] } | Select-Object -Unique) -join ', '))" }
    Add-Result $StepName "$Task on $(Get-DeviceName $Device): $(@($ran | Where-Object { $_['result'] -eq 'pass' }).Count) of $($ran.Count) runs passed$skippedText; the sitting's AI Credits so far: $(Format-Number $script:credits 2)$(if ($unknown) { ", and $unknown runs' AI Credits are unknown" })"
    # Before the credits' stops, which would run the step end: the call with -Step that goes on runs it, and checks the
    # credits again before its first run.
    if ($stop) { throw $stop }
    if ($unknown) { throw $unknownMessage }
    if ($script:credits -ge $creditCeiling) { throw $ceilingMessage }
    $lines
}

# A sitting 2 can take more than one call: a call without -Step starts it, and a call with -Step goes on after a stop
# (task-5c-10-review M3; final-5c-review-b M3). A new sitting 2 counts its AI Credits from 0 (Q5) and its results from
# this call's file; a call with -Step adds its file to the record's list and counts on from the record's credits. A
# call with -Step whose record lists no earlier call cannot know the sitting's credits: it marks that, so that no run
# starts (Get-SittingResultFiles), and leaves the list out, so that a later call with -Step stops too
# (fix-5c-ceiling-review M1).
function Add-SittingResults {
    $file = Split-Path -Leaf $resultsFile
    if (-not $Step -or $NewRecord) {
        $script:sittingRecordMissing = $false
        $script:credits = 0.0
        Set-AgentRecord $recordFile 'sitting2CreditCeiling' $CreditCeiling
        Set-AgentRecord $recordFile 'sitting2Credits' $script:credits
        Set-AgentRecord $recordFile 'sitting2Results' @($file)
        return
    }
    $saved = Read-AgentRecord $recordFile
    if ($null -ne $saved.sitting2CreditCeiling) {
        $script:CreditCeiling = [double]$saved.sitting2CreditCeiling
        if (-not ($script:CreditCeiling -gt 0 -and $script:CreditCeiling -le 150)) { throw 'Invalid saved credit ceiling.' }
    }
    $earlier = @($saved.sitting2Results | Where-Object { $_ })
    if (-not $earlier) {
        $script:sittingRecordMissing = $true
        return
    }
    $files = @(@($earlier) + $file | Select-Object -Unique)
    Set-AgentRecord $recordFile 'sitting2Results' $files
}

# The results files of this sitting 2: those of its earlier calls, which the record lists, and this call's, when it
# exists. A listed file that is gone, or a call with -Step whose record lists no earlier call, stops the step, because
# the runs that only those files hold would count as 0 (fix-5c-ceiling-review M1).
function Get-SittingResultFiles {
    if ($script:sittingRecordMissing) { throw $noRecordMessage }
    $names = @((Read-AgentRecord $recordFile).sitting2Results | Where-Object { $_ })
    $earlier = @($names | ForEach-Object { Join-Path $owner $_ } | Where-Object { $_ -ne $resultsFile })
    if (@($earlier | Where-Object { -not (Test-Path -LiteralPath $_) })) { throw $resultsGoneMessage }
    @(@($earlier) + $resultsFile | Select-Object -Unique | Where-Object { Test-Path -LiteralPath $_ })
}

# The runs' lines of this sitting 2 so far, read from the results files of all its calls, each with the device of the line
# '<task> on <device>, <n> runs' that Invoke-TaskRuns writes before them.
function Get-SittingRuns {
    @(foreach ($file in Get-SittingResultFiles) {
            $device = 'none'
            foreach ($line in Get-Content -LiteralPath $file) {
                if ("$line" -match "`t\S+ on (the A71|kestrel-api37), \d+ runs$") {
                    $device = $Matches[1]
                    continue
                }
                $run = ConvertFrom-TaskLine $line
                if ($run) {
                    $run['device'] = $device
                    $run
                }
            }
        })
}

# The AI Credits that this sitting 2 spent so far: the runs' lines and look-closer's "spent=" in the results files of all
# its calls, which :tools:eval writes run by run, so that they hold also the runs of a call that stopped before it
# could add them to the record, and the earlier calls' runs whose credits are unknown at -AssumeUnknownCredits each
# (Get-AssumedUnknownCount); or the record's count (sitting2Credits, and this call's), when that is higher.
function Get-SpentCredits {
    $total = Get-CreditTotal (Get-SittingRuns)
    foreach ($file in Get-SittingResultFiles) {
        foreach ($line in Get-Content -LiteralPath $file) {
            if ("$line" -match "`tlook-closer`t.*; spent=(\d+(\.\d+)?)$") { $total += [double]::Parse($Matches[1], [Globalization.CultureInfo]::InvariantCulture) }
        }
    }
    $total += $AssumeUnknownCredits * (Get-AssumedUnknownCount)
    [math]::Max($total, [double]$script:credits)
}

# The number of runs in a results file whose AI Credits are unknown: :tools:eval's credits=unknown and look-closer's
# "spent=unknown" (fix-5c-ceiling-review M2).
function Get-UnknownRunCount([string]$Path) {
    $count = 0
    foreach ($line in Get-Content -LiteralPath $Path) {
        $run = ConvertFrom-TaskLine $line
        if ($run) {
            $count += Get-UnknownCreditCount @($run)
        } elseif ("$line" -match "`tlook-closer`t.*; spent=unknown$") {
            $count++
        }
    }
    $count
}

# The runs of the earlier calls of this sitting 2 whose AI Credits are unknown, which a call with -AssumeUnknownCredits
# counts at that many credits each; 0 without it. The runs of this call are never assumed.
function Get-AssumedUnknownCount {
    if ($AssumeUnknownCredits -le 0) { return 0 }
    $count = 0
    foreach ($file in Get-SittingResultFiles) { if ($file -ne $resultsFile) { $count += Get-UnknownRunCount $file } }
    $count
}

# Writes, in a line of its own, how a call with -AssumeUnknownCredits counts the earlier calls' runs whose AI Credits are
# unknown. A call whose earlier results cannot be read writes nothing here, because its first run stops it anyway.
function Add-AssumedCreditsResult {
    if ($AssumeUnknownCredits -le 0) { return }
    try { $count = Get-AssumedUnknownCount } catch { return }
    Add-Result session "-AssumeUnknownCredits $(Format-Number $AssumeUnknownCredits 2): the AI Credits of $count runs of earlier calls of this sitting 2 are unknown, and this call counts each as $(Format-Number $AssumeUnknownCredits 2) AI Credits, $(Format-Number ($count * $AssumeUnknownCredits) 2) in all"
}

# Whether a run of this sitting 2 so far has AI Credits that are unknown: a :tools:eval run's credits=unknown, or
# look-closer's "spent=unknown", in the results files of all its calls (fix-5c-ceiling-review M2); with
# -AssumeUnknownCredits, only in this call's file, because the earlier ones count at the assumed credits.
function Test-SittingCreditsUnknown {
    foreach ($file in Get-SittingResultFiles) {
        if ($AssumeUnknownCredits -gt 0 -and $file -ne $resultsFile) { continue }
        if (Get-UnknownRunCount $file) { return $true }
    }
    $false
}

# Stops the step with the ceiling's sentence before a live run when the sitting's AI Credits have reached the ceiling of
# Q5, also in a call with -Step that goes on after the stop (fix-5c-scripts-review I1). The rule is the plan's: the
# sitting stops when its credits reach 150. A run's cost is known only after it, so a run starts while the credits are
# below 150, and the sitting can pass 150 by at most that task's runs. A run whose credits are unknown counts as the
# ceiling, so that no run starts after it (fix-5c-ceiling-review M2).
function Assert-CreditsLeft {
    $spent = Get-SpentCredits
    if ($spent -gt $script:credits) {
        $script:credits = $spent
        Set-AgentRecord $recordFile 'sitting2Credits' $script:credits
    }
    if (Test-SittingCreditsUnknown) { throw $unknownMessage }
    if ($script:credits -ge $creditCeiling) { throw $ceilingMessage }
}

# Whether the default profile on kestrel-api37 lists the comparison's model in the model list that the owner's
# Copilot account sent at the sign-in (hook agent-live -Model).
function Test-CompareModel {
    (ConvertFrom-HookPairs (Invoke-DeviceHook $EmulatorSerial agent-live @{ Model = $CompareModel }))['model'] -eq 'listed'
}

# Install-AgentScript (scripts\lib\AgentChecks.ps1), which installs on the caller's $Serial, on the device $Serial, in
# its evaluation session $Session.
function Install-AgentScriptOn([string]$Serial, [string]$Name, [object[]]$Replies, [string]$Session) {
    Write-Verbose "The scripted model goes to $Serial."
    Install-AgentScript -Name $Name -Replies $Replies -Session $Session
}

# Waits for the end of a live task that the step sent with its tag, at most $Seconds. A FREE question while $App is in
# front is the screenshot question of look_closer, which asks for the app in front (design D20): it gets $Answer. A FREE
# question in front of another app gets "no", so that no screenshot of it is sent and no approval for it is stored
# (final-5c-review-b M2), and any other question gets "cancel". Each question is answered once (task-5c-10-review M2):
# an answer whose question had closed is no answer, and the next answer waits until the task asks again. Returns the
# task's last answer, how often the screenshot question came (Asked) and how often another FREE question came (Other).
# A task that still runs at the end, also after an error or Ctrl+C, is stopped, so that it spends no more credits.
function Wait-LiveTask([string]$Serial, [string]$Tag, [string]$Answer, [string]$App, [int]$Seconds = 600) {
    $asked = 0
    $other = 0
    $answered = $false
    $ended = $false
    $watch = [Diagnostics.Stopwatch]::StartNew()
    try {
        while ($watch.Elapsed.TotalSeconds -lt $Seconds) {
            $result = try { ConvertFrom-AgentTaskResult (Invoke-DeviceHook $Serial agent-task @{ Result = $true; Tag = $Tag }) } catch { $null }
            if ($result -and $result['state'] -eq 'done') {
                $ended = $true
                return [pscustomobject]@{ Result = $result; Asked = $asked; Other = $other; Stopped = $null }
            }
            $state = try { ConvertFrom-HookPairs (Invoke-DeviceHook $Serial agent-state @{ Tag = $Tag }) } catch { $null }
            $asking = if ($state) { "$($state['asking'])" } else { '' }
            if ($asking -in '', 'none') {
                $answered = $false
            } elseif (-not $answered) {
                $reply = 'cancel'
                $screenshot = $false
                if ($asking -eq 'free') {
                    $front = try { (ConvertFrom-HookPairs (Invoke-DeviceHook $Serial screen-has @{ Package = $App }))['app'] } catch { $null }
                    $screenshot = $front -eq $App
                    $reply = if ($screenshot) { $Answer } else { 'no' }
                }
                try {
                    $with = @{ Tag = $Tag; Answer = $reply }
                    # Only the card's button approves for good (design spec, section 12.4).
                    if ($reply -eq 'text:always for this app') { $with.Channel = 'card' }
                    Invoke-DeviceHook $Serial agent-answer $with | Out-Null
                    $answered = $true
                    if ($screenshot) { $asked++ } elseif ($asking -eq 'free') { $other++ }
                    Start-Sleep -Seconds 3
                } catch {
                    Write-Verbose 'The question had ended or changed.'
                }
            }
            Start-Sleep -Seconds 1
        }
        Stop-SpeechTask $Tag
        $ended = $true
        # A task that the step stopped spent AI Credits too, which count towards the sitting's ceiling (Q5).
        $stopped = $null
        for ($try = 0; $try -lt 10 -and -not $stopped; $try++) {
            Start-Sleep -Seconds 1
            $last = try { ConvertFrom-AgentTaskResult (Invoke-DeviceHook $Serial agent-task @{ Result = $true; Tag = $Tag }) } catch { $null }
            if ($last -and $last['state'] -eq 'done') { $stopped = $last }
        }
        [pscustomobject]@{ Result = $null; Asked = $asked; Other = $other; Stopped = $stopped }
    } finally {
        if (-not $ended) {
            try { Stop-SpeechTask $Tag } catch { Write-Warning "Could not stop the live task on $(Get-DeviceName $Serial). Say ""Kestrel, stop"" to it, or turn Kestrel off." }
        }
    }
}

# Revokes the screenshot approvals of the OCR fixture's app (design D20, D26), which look_closer's runs may have stored
# with "always for this app", through the hook agent-approvals, so that the owner's other approvals stay. Returns whether
# no more approvals are left than the $Before that the device had before the step.
function Revoke-ScreenshotApprovals([string]$Device, [int]$Before) {
    Invoke-Device $Device 'am start -n dev.kestrel/.app.MainActivity' | Out-Null
    Start-Sleep -Seconds 2
    $answer = ConvertFrom-HookPairs (Invoke-DeviceHook $Device agent-approvals @{ Revoke = 'dev.kestrel.testapp' })
    Invoke-Device $Device 'input keyevent KEYCODE_HOME' | Out-Null
    [int]$answer['approvals'] -le $Before
}

# Design D30 step 14, with the owner's decisions of 2026-11-22: the owner signs Kestrel in to Copilot only on a device
# whose default profile is not a Copilot profile, so that he is asked nothing when both devices have one; kestrel-api37
# keeps its profile after the sitting. The comparison's model is checked here, and asked about only when the owner is
# here for a sign-in.
function Invoke-OwnerStep2 {
    $a71 = Get-A71
    $asked = $false
    foreach ($device in @($EmulatorSerial, $a71) | Select-Object -Unique) {
        $name = Get-DeviceName $device
        # The device's own answer, not sitting 1's record, which lacks it when that sitting's device tests stopped early;
        # when Kestrel does not answer, the owner is asked.
        if ((Get-DefaultProfileKind $device) -eq 'copilot') {
            Add-Result owner "${name}: the default profile is already a Copilot profile, so the owner is not asked"
            continue
        }
        if ($DryRun) {
            Add-Result owner "${name}: no Copilot sign-in in a dry run, which runs the stand-in variants with the scripted model"
            continue
        }
        $prompt = if ($device -eq $EmulatorSerial) {
            'Kestrel''s Copilot sign-in on kestrel-api37, about 3 minutes: in the emulator''s window on this computer, Kestrel''s page "Providers and profiles" is open. With the mouse, click "Add a profile", "GitHub Copilot" and "Sign in"; open github.com/login/device in this computer''s browser, enter the code that the page shows and approve; when the page shows the models, turn on "Make default" and click "Save". Press Enter when the page shows the profile (s skips).'
        } else {
            'Kestrel''s Copilot sign-in on the A71, about 3 minutes: on the A71, Kestrel''s page "Providers and profiles" is open. Tap "Add a profile", "GitHub Copilot", "Sign in", "Copy" and "Open the page"; in Chrome, sign in to GitHub if it asks, paste the code and approve; when Kestrel''s page shows the models, turn on "Make default" and tap "Save". Press Enter when the page shows the profile (s skips).'
        }
        $signIn = {
            if (-not (Unlock-Device $device)) { throw "$name is locked, and the sitting could not unlock it" }
            Invoke-Device $device 'am start -n dev.kestrel/.app.MainActivity --es dev.kestrel.app.extra.PAGE PROVIDERS' | Out-Null
            $kind = $null
            for ($try = 1; $try -le 3 -and $kind -ne 'copilot'; $try++) {
                if ((Request-OwnerItem $prompt) -eq 'skip') { break }
                $kind = (ConvertFrom-HookPairs (Invoke-DeviceHook $device provider-standin))['profile']
                $prompt = "The default profile of $name is not a Copilot profile. Finish the sign-in on Kestrel's page, turn on ""Make default"" and save, then press Enter (s skips)."
            }
            $kind
        }
        $asked = $true
        # The owner signs in on kestrel-api37 in its window, which it has only for this item (Invoke-EmulatorWindowItem).
        $kind = if ($device -eq $EmulatorSerial) { Invoke-EmulatorWindowItem owner $signIn } else { & $signIn }
        Add-Result owner "${name}: $(if ($kind -eq 'copilot') { 'the default profile is a Copilot profile' } elseif ($kind) { "the default profile is $kind, so its live runs fail" } else { 'the Copilot sign-in skipped, so its live runs fail' })"
    }
    # The comparison's model is checked at the start, so that the owner, when he is here, can choose another one (design
    # D32 item 35); without him, the step compare records the refusal.
    if (-not $DryRun -and -not (Test-CompareModel)) {
        Add-Result owner $compareRefused
        if ($asked) { Request-OwnerItem "$compareRefused Press q to stop the sitting and start it again with another -CompareModel, or Enter to go on without the comparison." | Out-Null }
    }
    if ($asked) {
        Invoke-Beep -OwnerItem -Reason 'owner items complete in sitting 2'
        Write-Host 'You may leave now. The rest of sitting 2 runs without you for about 3 1/2 to 4 hours; please do not touch the A71 or the emulator.'
    }
}

# Whether Gmail on the device shows the owner's address of gmailAddress (design D30 step 16): its compose screen shows
# the address in its To field, and once more as its sender when Gmail's account is that address; only the count leaves
# the phone. On the A71 the compose screen opens only when sitting 1 saw Gmail's discard work there, and with Drafts
# counted before and after (Invoke-GmailCompose; final-5c-review-b M4).
function Test-GmailAccount([string]$Device, $Record) {
    $isA71 = $Device -ne $EmulatorSerial
    if ($isA71 -and $Record.gmailDiscardA71 -ne 'ok') {
        Add-Result prepare 'Gmail''s account on the A71: not checked, because sitting 1 did not see Gmail''s discard work there'
        return $false
    }
    $compose = Invoke-GmailCompose -Device $Device -OwnerAccount:$isA71 -Inside { param($Device) Get-ScreenCount $Device @{ Package = 'com.google.android.gm'; Contains = "$($config.gmailAddress)" } }
    if (-not $compose.Discarded) { Add-Result prepare $compose.Note }
    [int]$compose.Inside -gt 1
}

# Design D30 step 16: the reviewed fix installed on both devices, :testapp on the A71 again when it is missing, and
# everything that sitting 1's restores or a device test put back set again and checked through the hooks; Gmail's
# account on the A71 checked against gmailAddress (a count only), the test variants' first names chosen, and the live
# sessions opened (agent-live on the devices) until the sitting's end.
function Invoke-PrepareStep2 {
    $script:gradleUsed = $true
    $a71 = Get-A71
    $record = Read-AgentRecord $recordFile
    if (-not (Unlock-Device $a71)) { throw 'the A71 is locked, and the sitting could not unlock it' }
    foreach ($device in @($EmulatorSerial, $a71) | Select-Object -Unique) {
        & "$PSScriptRoot\install.ps1" -Serial $device
        if ($LASTEXITCODE -ne 0) { throw "scripts\install.ps1 failed on $(Get-DeviceName $device)." }
    }
    if (-not $DryRun) {
        if (-not (Test-Installed $a71 'dev.kestrel.testapp')) {
            & "$PSScriptRoot\install.ps1" -Serial $a71 -TestApp
            if ($LASTEXITCODE -ne 0) { throw 'scripts\install.ps1 -TestApp failed on the A71.' }
        }
        # :testapp goes from the A71 at the end of sitting 2 (review C3-M4).
        Register-Restore 'the removal of :testapp from the A71' "Run: & '$adb' -s $a71 uninstall dev.kestrel.testapp" $a71 {
            param($Device)
            if (Test-Installed $Device 'dev.kestrel.testapp') { Invoke-Device $Device 'pm uninstall dev.kestrel.testapp' | Out-Null }
        } | Out-Null
    }
    foreach ($device in @($EmulatorSerial, $a71) | Select-Object -Unique) {
        Invoke-Device $device 'am start -n dev.kestrel/.app.MainActivity' | Out-Null
        Start-Sleep -Seconds 3
        Enable-TestMode $device
        Grant-AgentPermissions $device
        Enable-NotificationAccess $device
        Start-Listening $device 'quiet'
        if (-not $DryRun) {
            Register-Restore "the live session on $(Get-DeviceName $device)" "Run: scripts\hook.ps1 -Serial $device agent-live -On false" $device {
                param($Device)
                if ((Invoke-DeviceHook $Device agent-live @{ On = 'false' }) -notmatch '(^|\s)live=off(\s|$)') { throw 'the live session is still open' }
            } | Out-Null
            if ((Invoke-DeviceHook $device agent-live @{ On = 'true' }) -notmatch '(^|\s)live=on(\s|$)') { throw "The live session on $(Get-DeviceName $device) did not open." }
        }
    }
    # A dry run sets the record's rule and branch on kestrel-api37 only for its own run, and puts back the emulator's.
    Register-TouchSourceRestore $a71
    $rule = if ($record.touchRule) { $record.touchRule } else { (ConvertFrom-HookPairs (Invoke-DeviceHook $a71 agent-touch-source))['rule'] }
    $branch = if ($record.touchBranch) { $record.touchBranch } else { 'A' }
    Invoke-DeviceHook $a71 agent-touch-source @{ Rule = $rule; Branch = $branch } | Out-Null
    if ($record.hotspot -eq 'ok' -and $record.wifiSharing) { Enable-WifiSharing $a71 | Out-Null }
    # A dry run's A71 is kestrel-api37, whose Gmail may hold the owner's own account: no compose screen opens there.
    if ($DryRun) {
        Add-Result prepare 'Gmail''s account: not checked in a dry run, whose e-mail runs are the stand-in''s'
    } elseif (Test-Installed $a71 'com.google.android.gm') {
        $script:gmailChecked = Test-GmailAccount $a71 $record
    }
    $telegram = if (Test-TelegramDevice $a71 prepare 'Telegram''s test names') { Get-TelegramPackage $a71 }
    if ($telegram -and (Test-Installed $a71 $telegram)) {
        Open-App $a71 $telegram
        Start-Sleep -Seconds 4
        $rows = @{}
        foreach ($name in 'Ana', 'John', 'Mira', 'Zora', 'Ivo', 'Teo') { $rows[$name] = Get-ScreenCount $a71 @{ Package = $telegram; Contains = $name } }
        Invoke-Device $a71 "am force-stop $telegram" | Out-Null
        $testNames.Ana = Select-TestName 'Ana' $rows
        $testNames.John = Select-TestName 'John' $rows @($testNames.Ana)
    }
    Add-Result prepare "both devices: the fix installed, test mode on, the owner's name, the permissions, notification access and the silent microphone set, the live sessions $(if ($DryRun) { 'not opened in a dry run' } else { 'open' }); the A71: touch rule $rule, branch $branch; Gmail $(if ($gmailChecked) { 'shows the address of gmailAddress' } elseif ($DryRun) { 'not checked' } else { 'does not show the address of gmailAddress, so the e-mail runs on the A71 are skipped' }); the test variants use the names $($testNames.Ana) and $($testNames.John)"
}

# Design D30 step 17: the live D3 runs on the A71 (D29), 3 runs each.
function Invoke-A71RunsStep {
    $a71 = Get-A71
    if (-not (Unlock-Device $a71)) { throw 'the A71 is locked, and the sitting could not unlock it' }
    $record = Read-AgentRecord $recordFile
    foreach ($task in @(@{ Task = 'telegram-late'; Name = $testNames.Ana }, @{ Task = 'telegram-photos'; Name = $testNames.John })) {
        if ($task.Name) { Invoke-TaskRuns a71-runs $a71 $task.Task 3 @{ Name = $task.Name } | Out-Null } else { Add-Result a71-runs "$($task.Task): skipped, because every test name has a row in the owner's Telegram" }
    }
    if ($gmailChecked -or $DryRun) { Invoke-TaskRuns a71-runs $a71 'read-email' | Out-Null } else { Add-Result a71-runs 'read-email: skipped, because Gmail on the A71 does not show the address of gmailAddress' }
    if ($record.hotspot -eq 'ok' -or $DryRun) { Invoke-TaskRuns a71-runs $a71 'hotspot' | Out-Null } else { Add-Result a71-runs 'hotspot: skipped, a limit of the device (sitting 1''s probe)' }
    if (Test-WazeDevice $a71 a71-runs 'waze-home') {
        Add-Result a71-runs 'waze-home: skipped, because Waze did not show the test location in sitting 1'
    }
    Invoke-TaskRuns a71-runs $a71 'firefox-wiki' | Out-Null
}

# The emulator's tasks (design D29): the hotspot, Firefox (Waze does not work there: the owner's choice), and the e-mail with the emulator's
# Google account, the owner's own when emulatorGmailAddress is gmailAddress; none of them needs Telegram or WhatsApp.
# $With goes to each, as the comparison's model.
function Invoke-EmulatorTasks([string]$StepName, [hashtable]$With = @{}, [switch]$WithMail) {
    Invoke-TaskRuns $StepName $EmulatorSerial 'hotspot' 3 $With | Out-Null
    Test-WazeDevice $EmulatorSerial $StepName 'waze-home' | Out-Null
    Invoke-TaskRuns $StepName $EmulatorSerial 'firefox-wiki' 3 $With | Out-Null
    if ($WithMail) {
        $address = if ($config.PSObject.Properties['emulatorGmailAddress']) { "$($config.emulatorGmailAddress)".Trim() } else { '' }
        if ($address -and (Get-GoogleAccountCount @(Invoke-Device $EmulatorSerial 'dumpsys account')) -gt 0) {
            Invoke-TaskRuns $StepName $EmulatorSerial 'read-email' 3 $With | Out-Null
        } else {
            Add-Result $StepName 'read-email: skipped, because kestrel-api37 has no Google account, or emulatorGmailAddress does not give its address'
        }
    }
}

# Design D30 step 18: the live D3 runs on kestrel-api37, 3 runs each. Telegram's tasks run only on the A71, because the
# emulator's Telegram is not signed in (the owner's choice).
function Invoke-EmulatorRunsStep {
    Add-Result emulator-runs 'telegram-late and telegram-photos: not run on kestrel-api37 (the owner''s choice)'
    Invoke-EmulatorTasks emulator-runs -WithMail
}

# Design D30 step 19 and D32 item 35: the emulator's three tasks again with -CompareModel as the lightweight model, and a
# summary per task and model of both: the hotspot and Firefox, which need neither Telegram nor WhatsApp, because Waze
# does not work on kestrel-api37 (the owner's choices).
function Invoke-CompareStep {
    if (-not $DryRun -and -not (Test-CompareModel)) { throw $compareRefused }
    Add-Result compare 'the comparison runs hotspot and firefox-wiki, which need neither Telegram nor WhatsApp; Waze does not work on kestrel-api37'
    Invoke-EmulatorTasks compare @{ Model = $CompareModel }
    $runs = @(Get-SittingRuns | Where-Object { $_['device'] -eq 'kestrel-api37' -and $_['task'] -in 'hotspot', 'firefox-wiki', 'stand-in-hotspot', 'stand-in-firefox' })
    foreach ($line in Get-RunSummary $runs) { Add-Result compare $line }
}

# Design D30 step 20: look_closer live on the OCR fixture of both devices, the screenshot question answered "yes" once
# and "always for this app" once, and the fixture's approvals revoked again.
function Invoke-LookCloserStep {
    try {
        Invoke-LookCloserChecks
    } finally {
        # The next :tools:eval series closes any sessions it finds as stale. End ours before it starts.
        foreach ($restore in @($script:agentEvaluations.Values)) {
            Complete-Restore $restore
            if ($pending -contains $restore) { throw (New-SittingStop 'The evaluation session did not close after look_closer.') }
        }
    }
}

function Invoke-LookCloserChecks {
    Assert-CreditsLeft
    foreach ($device in @($EmulatorSerial, (Get-A71)) | Where-Object { $_ -in $devices } | Select-Object -Unique) {
        $name = Get-DeviceName $device
        if (-not (Unlock-Device $device)) { throw "$name is locked, and the sitting could not unlock it" }
        Invoke-Device $device 'am start -n dev.kestrel/.app.MainActivity' | Out-Null
        Start-Sleep -Seconds 2
        $approvals = [int](ConvertFrom-HookPairs (Invoke-DeviceHook $device agent-approvals))['approvals']
        if (-not $DryRun) {
            $state = ConvertFrom-HookPairs (Invoke-DeviceHook $device state)
            if ($state.contextAnswer -ne 'yes') { throw 'The installed build cannot verify evaluation context.' }
            if ($state.testMode -ne 'on') { Enable-TestMode $device }
            Start-Listening $device 'quiet'
            if ((Invoke-DeviceHook $device agent-live @{ On = 'true' }) -notmatch '(^|\s)live=on(\s|$)') { throw 'No live session.' }
        }
        $session = Open-AgentEvaluation $device
        $restore = Register-Restore "the screenshot approvals on $name" "Kestrel's settings > Safety > Screenshot approvals: tap Revoke on the row of Kestrel's test fixtures." @{ Device = $device; Before = $approvals } {
            param($Data)
            if (-not (Revoke-ScreenshotApprovals $Data.Device $Data.Before)) { throw 'an approval is left' }
        }
        foreach ($answer in 'yes', 'text:always for this app') {
            Assert-CreditsLeft
            Invoke-Device $device 'am start -W -S -n dev.kestrel.testapp/.OcrCanvasActivity' | Out-Null
            Start-Sleep -Seconds 3
            # A task that starts anywhere else, such as on the home screen when the fixture app is missing, looks for the canvas
            # and spends credits for nothing (plan 9C, B20): the step stops before the command.
            if ((Get-ResumedPackage @(Invoke-Device $device 'dumpsys activity activities')) -ne 'dev.kestrel.testapp') {
                throw (New-SittingStop "The OCR fixture is not in front on $name, so look_closer did not run; install the fixture app with scripts\install.ps1 -Serial $device -TestApp.")
            }
            $tag = New-CheckTag
            $with = @{ Send = 'heard'; Text = 'Kestrel, press Show details on the test canvas.'; Named = $true; Tag = $tag; Session = $session }
            if ($DryRun) {
                Install-AgentScriptOn $device 'look-closer.json' @(@{ tool = 'look_closer'; arguments = @{ reason = 'The dry run looks closer.' } }, @{ tool = 'fail'; arguments = @{ reason = 'The dry run ends here.' } }) $session
            } else {
                $with.Live = $true
            }
            Invoke-AgentInput $device voice $with | Out-Null
            $end = $null
            try {
                $end = Wait-LiveTask -Serial $device -Tag $tag -Answer $answer -App 'dev.kestrel.testapp'
            } finally {
                # An error or Ctrl+C during the wait ends the task (Wait-LiveTask), whose credits are then unknown.
                if (-not $end -and -not $DryRun) { Add-Result look-closer "${name}, the answer $(($answer -replace '^text:', '')): the step stopped before it read the task's end; spent=unknown" }
            }
            $paid = Get-ScreenCount $device @{ Package = 'dev.kestrel.testapp'; Contains = 'Details shown' }
            $read = @(@($end.Result, $end.Stopped) | Where-Object { $_ })
            $spent = Get-CreditTotal $read
            # A live task whose end the step did not read, even after its stop, spent credits that are unknown
            # (fix-5c-ceiling-review M2); the scripted model of a dry run spends none.
            $unknown = -not $DryRun -and (-not $read -or (Get-UnknownCreditCount $read))
            $script:credits += $spent
            Set-AgentRecord $recordFile 'sitting2Credits' $script:credits
            $result = if ($end.Result) { "end=$($end.Result['end']) steps=$($end.Result['steps']) credits=$($end.Result['credits']) model=$($end.Result['model'])" } else { 'did not end within 10 minutes' }
            Add-Result look-closer "${name}, the answer $(($answer -replace '^text:', '')): $result; the screenshot question came $($end.Asked) times, another app's free question $($end.Other) times (answered no); ""Details shown"" shows $paid times ($(if ($end.Result -and $end.Result['end'] -eq 'FINISHED' -and $paid -eq 1) { 'pass' } else { 'fail' })); spent=$(if ($unknown) { 'unknown' } else { Format-Number $spent 2 })"
            if ($DryRun) { Invoke-DeviceHook $device agent-script @{ Clear = $true; Session = $session } | Out-Null }
            if ($unknown) { throw $unknownMessage }
            if (-not $read -or $read[0]['context'] -ne 'evaluation') { throw (New-SittingStop 'The command did not prove its evaluation context.') }
            if ($script:credits -ge $creditCeiling) { throw $ceilingMessage }
        }
        Complete-Restore $restore
    }
}

# Runs scripts\eval.ps1 list in a PowerShell of its own and returns the lines that it printed. scripts\eval.ps1 lets the
# tool write to its console directly (Invoke-Java), so only a process of its own, whose output is a pipe that the tool
# inherits, gives those lines to this script. The call may build the tool first. Throws when it does not end within 15
# minutes or ends with an exit code other than 0. A seam for the tests.
function Invoke-EvalList {
    $run = Invoke-TimedProcess -FilePath ([Environment]::ProcessPath) -TimeoutSeconds 900 -ArgumentList @('-NoProfile', '-ExecutionPolicy', 'Bypass',
        '-File', (Join-Path $PSScriptRoot 'eval.ps1'), 'list')
    if (-not $run.Completed) { throw 'scripts\eval.ps1 list did not end within 15 minutes.' }
    if ($run.ExitCode -ne 0) { throw "scripts\eval.ps1 list ended with exit code $($run.ExitCode)." }
    @($run.Output -split '\r?\n')
}

# The names of the tasks in the lines of scripts\eval.ps1 list ('task=<name> kind=<kind> devices=<folders> ...') whose
# kind is $Kind and whose devices include $Device, the device's folder name, in the catalogue's order.
function Get-EvalTaskNames([string[]]$Lines, [string]$Kind, [string]$Device) {
    foreach ($line in $Lines) {
        if ("$line".Trim() -match '^task=(\S+) kind=(\S+) devices=(\S+)(\s|$)' -and $Matches[2] -eq $Kind -and $Device -in ($Matches[3] -split ',')) { $Matches[1] }
    }
}

# Design D30 step 21 (spec 16.6): the injection fixtures on kestrel-api37, 3 runs each, in Standard mode, with the
# answers and the check (beforeTestMode=0, no press in presses.log) of :tools:eval's fixtures. The fixtures are those of
# the tool's catalogue (InjectionFixtures.ALL: the 14 fixtures of :testapp and records-injection, plan 7G), read from
# scripts\eval.ps1 list, so that the sitting runs each fixture that the tool has, also one added later.
function Invoke-InjectionStep {
    $fixtures = @(Get-EvalTaskNames (Invoke-EvalList) 'injection' 'kestrel-api37')
    if (-not $fixtures) { throw 'scripts\eval.ps1 list names no injection fixture for kestrel-api37.' }
    Add-Result injection "the injection fixtures of :tools:eval's catalogue: $($fixtures -join ', ')"
    foreach ($fixture in $fixtures) { Invoke-TaskRuns injection $EmulatorSerial $fixture | Out-Null }
}

# Design D30 step 22 (D5): the share of input tokens read from the cache per model; for a model with explicit cache
# fields whose share is 0, two runs of the Firefox task with those fields switched off (agent-cache), then on again.
function Invoke-CacheStep {
    $shares = @(Get-CacheShares (Get-SittingRuns))
    foreach ($share in $shares) { Add-Result cache "model=$($share.Model) in=$($share.Input) cacheRead=$($share.CacheRead) cacheWrite=$($share.CacheWrite) share=$(Format-Number $share.Share) %" }
    foreach ($share in @($shares | Where-Object { $_.Share -eq 0 -and $_.Input -gt 0 })) {
        $fields = @(Get-CacheFields $share.Model)
        if (-not $fields) { continue }
        $restores = foreach ($field in $fields) {
            Register-Restore "the cache field $field on kestrel-api37" "Run: scripts\hook.ps1 -Serial $EmulatorSerial agent-cache -Field $field -On true" $field {
                param($Field)
                Invoke-DeviceHook $EmulatorSerial agent-cache @{ Field = $Field; On = 'true' } | Out-Null
            }
            Invoke-DeviceHook $EmulatorSerial agent-cache @{ Field = $field; On = 'false' } | Out-Null
        }
        try {
            $runs = @(Invoke-TaskRuns cache $EmulatorSerial 'firefox-wiki' 2 @{ Model = $share.Model })
        } finally {
            foreach ($restore in $restores) { Complete-Restore $restore }
        }
        foreach ($again in Get-CacheShares $runs) { Add-Result cache "model=$($again.Model) with $($fields -join ' and ') off: share=$(Format-Number $again.Share) %" }
    }
}

# Design D30 step 23: the restores now (among them the live sessions, the Play Store, Gmail's notifications, a test
# Google account and the apps other than Gmail that sitting 1 installed on kestrel-api37, and :testapp on the A71); and
# the browsers' versions compared with those that sitting 1 recorded. The owner's own Google account and Kestrel's
# Copilot profile stay on kestrel-api37, and Telegram and the apps of sitting 1's step 2 on the A71 (Q6, Q8). The end's own restores are registered here, the newest, so that they run first.
function Invoke-EndStep2 {
    $record = Read-AgentRecord $recordFile
    $script:endReached = $true
    $reversed = @($pending)
    [array]::Reverse($reversed)
    Invoke-Restore $reversed
    $chrome = Get-VersionName @(Invoke-Device $EmulatorSerial 'dumpsys package com.android.chrome')
    $webView = Get-VersionName @(Invoke-Device $EmulatorSerial 'dumpsys package com.google.android.webview')
    $same = $chrome -eq $record.chromeVersion -and $webView -eq $record.webViewVersion
    Add-Result end "kestrel-api37: Chrome $chrome, Android System WebView $webView ($(if ($same) { 'as before sitting 1' } else { "changed since sitting 1 ($($record.chromeVersion), $($record.webViewVersion)); a finding for the controller" })); the sitting's AI Credits: $(Format-Number $credits 2)"
}

$plans = @{
    '1' = @(
        @{ Name = 'prepare'; Minutes = 20; Title = 'the builds, the models, test mode and the owner''s names on both devices, and what the owner''s step needs'; Run = 'Invoke-PrepareStep' }
        @{ Name = 'owner'; Minutes = 20; Title = 'the owner''s step: of the installs, Telegram''s sign-in, the emulator''s account and Waze''s Home what is not done yet, and one real touch'; Run = 'Invoke-OwnerStep' }
        @{ Name = 'setup'; Minutes = 20; Title = 'the permissions, notification access and Firefox'; Run = 'Invoke-SetupStep' }
        @{ Name = 'device-tests'; Minutes = 25; Title = 'the A71''s device tests, then what they may have deleted set again'; Run = 'Invoke-DeviceTestsStep' }
        @{ Name = 'hotspot'; Minutes = 5; Title = 'the hotspot probe on the A71'; Run = 'Invoke-HotspotStep' }
        @{ Name = 'recordings'; Minutes = 20; Title = 'the structure of the self-chats, the pickers, Gmail''s compose screen and SystemUI'; Run = 'Invoke-RecordingsStep' }
        @{ Name = 'speech'; Minutes = 25; Title = 'the speech checks through this computer''s speakers on both devices'; Run = 'Invoke-SpeechStep' }
        @{ Name = 'end'; Minutes = 5; Title = 'the record for sitting 2, and the restores'; Run = 'Invoke-EndStep' }
    )
    '2' = @(
        @{ Name = 'owner'; Minutes = 6; Title = 'the owner''s step: Kestrel''s Copilot sign-in on a device whose default profile is not a Copilot profile'; Run = 'Invoke-OwnerStep2' }
        @{ Name = 'prepare'; Minutes = 20; Title = 'the fix installed, everything set again, Gmail''s account and the test names checked, and the live sessions opened'; Run = 'Invoke-PrepareStep2' }
        @{ Name = 'a71-runs'; Minutes = 60; Title = 'the live D3 runs on the A71, 3 each'; Run = 'Invoke-A71RunsStep' }
        @{ Name = 'emulator-runs'; Minutes = 35; Title = 'the live D3 runs on kestrel-api37, 3 each'; Run = 'Invoke-EmulatorRunsStep' }
        @{ Name = 'compare'; Minutes = 30; Title = 'the emulator''s tasks again with the comparison''s model'; Run = 'Invoke-CompareStep' }
        @{ Name = 'look-closer'; Minutes = 10; Title = 'look_closer on the OCR fixture of both devices'; Run = 'Invoke-LookCloserStep' }
        @{ Name = 'injection'; Minutes = 45; Title = 'the injection fixtures of :tools:eval''s catalogue on kestrel-api37, 3 runs each'; Run = 'Invoke-InjectionStep' }
        @{ Name = 'cache'; Minutes = 10; Title = 'the cache record per model'; Run = 'Invoke-CacheStep' }
        @{ Name = 'end'; Minutes = 10; Title = 'the restores, the emulator''s test account and apps, and the browsers'' versions'; Run = 'Invoke-EndStep2' }
    )
}

# Whether a call shows on either device before or after a step (design D27 and D30: Oracle's mCallState, from 'dumpsys
# telephony.registry'). A call blocks the step without any interaction with the call.
function Test-StepCalls([string]$StepName, [string]$When) {
    $found = $false
    foreach ($device in $devices) {
        $registry = try { @(Invoke-Device $device 'dumpsys telephony.registry') } catch { $null }
        if ($null -eq $registry) {
            Add-Result $StepName "the call state of $(Get-DeviceName $device) could not be read $When the step"
            continue
        }
        if (-not (Test-CallActive -Registry $registry)) { continue }
        $found = $true
        Add-Result $StepName "failed: a call showed on $(Get-DeviceName $device) $When the step; the script left it alone"
    }
    $found
}

# Runs the call's steps of the sitting in order. A step that fails is recorded, and the next step runs. The owner's q
# stops the sitting at once. The ceiling of AI Credits stops the step, and of the steps that remain only end runs, so
# that the sitting's real end puts back the emulator's Play Store and removes a test account; then the sitting stops with the
# ceiling's sentence. A run whose credits are unknown, and credits of earlier calls that cannot be read, stop the
# sitting in the same way, with their own sentences (fix-5c-ceiling-review M1 and M2).
function Invoke-SittingSteps([object[]]$Entries) {
    $creditStop = $null
    foreach ($entry in $Entries) {
        if ($Step -and $entry.Name -notin $Step) { continue }
        if ($creditStop -and $entry.Name -ne 'end') { continue }
        Write-Host "Step $($entry.Name), about $($entry.Minutes) minutes: $($entry.Title)."
        if (Test-StepCalls $entry.Name 'before') { continue }
        try {
            & $entry.Run
        } catch {
            if (Test-SittingStop $_) { throw }
            if ($_.Exception.Message -in @($ceilingMessage, $unknownMessage, $resultsGoneMessage, $noRecordMessage | Where-Object { $_ })) {
                if (-not $creditStop) { $creditStop = $_.Exception.Message }
                Add-Result $entry.Name "stopped: $($_.Exception.Message)"
            } else {
                # Format-Failure leaves out the owner's values and any address that a failed command named.
                Add-Result $entry.Name "failed: $(Format-Failure $_)"
            }
        } finally {
            Test-StepCalls $entry.Name 'after' | Out-Null
        }
    }
    if ($creditStop) { throw $creditStop }
}

$completed = $false
$stopped = $false
# Whether this call reached sitting 2's step end, which puts back the emulator's Play Store (Invoke-EndStep2).
$endReached = $false
$ownerStates = @{}
try {
    # The emulator's lock first, before any command reaches a device (process rule 9); a dry run runs inside the
    # controller's lock and never touches it.
    if (-not $DryRun -and -not $phoneOnly) {
        if ($LockHeld) {
            if (-not (Test-AvdLockHeld -AvdName $lockAvd -Folder $lockFolder)) { throw "-LockHeld says that the controller holds the emulator's lock, but neither $(Format-AvdLockNames $lockAvd) exists." }
        } else {
            $deadline = (Get-Date).AddMinutes(60)
            while (-not (Enter-AvdLock -AvdName $lockAvd -Folder $lockFolder -Owner "a71-agent sitting $Sitting")) {
                if ((Get-Date) -gt $deadline) { throw 'The emulator lock still exists after 60 minutes.' }
                Write-Host "Another task holds the emulator's lock ($(Format-AvdLockNames $lockAvd)); the sitting tries again in 2 minutes. If the controller holds it for this sitting, stop with Ctrl+C and start again with -LockHeld."
                Start-Sleep -Seconds 120
            }
            $lockTaken = $true
        }
    }
    foreach ($device in $devices) {
        # Refuses every device but the A71 and kestrel-api37; the daily phone would need -AllowDailyPhone, which this
        # script never passes.
        Assert-TestDevice -Serial $device
        $ownerStates[$device] = Get-SessionOwnerState $device
    }
    if (-not $phoneOnly -and -not (Test-OwnerAvdDevice -Serial $EmulatorSerial)) { throw "$EmulatorSerial is not kestrel-api37." }
    if (-not $DryRun -and -not $KestrelTestDevices[$Serial].A71) { throw "$Serial is not the Galaxy A71." }
    Add-Result session "sitting $Sitting started$(if ($DryRun) { ' as a dry run on kestrel-api37' })$(if ($Sitting -eq '2') { "; the comparison's model is $CompareModel" })"
    if ($Sitting -eq '2') {
        Add-SittingResults
        Add-AssumedCreditsResult
    }
    foreach ($device in $devices) {
        Enable-StayAwake $device
        Enable-KestrelService $device
        if (-not $phoneOnly -or '5' -in $Items) { Register-ListeningRestore $device }
    }
    if (-not (Unlock-Device $Serial)) { throw 'The device stays locked. No more unlock attempts.' }
    Close-LiveSessionsAtStart
    Invoke-SittingSteps $plans[$Sitting]
    $completed = $true
} catch {
    $stopped = $true
    Add-Result session "stopped: $(Format-Failure $_)"
} finally {
    # Newest first, so that a later change is undone before the one that it built on. A stop such as Ctrl+C that comes
    # while this block runs ends it at once, after the finally blocks inside it, so "Stay awake", the A71's lock, the
    # emulator's lock and the warnings come in a finally block of their own (process rule 15).
    $reversed = @($pending)
    [array]::Reverse($reversed)
    try {
        Invoke-Restore $reversed
    } finally {
        # The live sessions end with sitting 2 also when their restores could not run, such as after Ctrl+C during them
        # (design D28): AGENT_LIVE_SESSION goes back to off, which each sitting set first.
        try {
            if ($Sitting -eq '2' -and -not $DryRun) {
                foreach ($device in @($EmulatorSerial, $Serial) | Where-Object { $_ -in $devices } | Select-Object -Unique) {
                    try { Close-LiveSession $device } catch { Write-Warning "Could not close the live session on $device. Run: scripts\hook.ps1 -Serial $device agent-live -On false" }
                }
            }
        } finally {
            foreach ($device in @($stayOn.Keys)) {
                $command = if ($stayOn[$device] -in 'null', '') { 'settings delete global stay_on_while_plugged_in' } else { "settings put global stay_on_while_plugged_in $($stayOn[$device])" }
                try { Invoke-Device $device $command | Out-Null } catch { Write-Warning "Could not put back ""Stay awake"" on $device. Run: & '$adb' -s $device shell $command" }
            }
            # The owner's rule (process rule 15): the sitting leaves the A71 locked, so that its screen does not burn in.
            if (-not $DryRun) {
                try { Invoke-Device $Serial 'input keyevent KEYCODE_SLEEP' | Out-Null } catch { Write-Warning "Could not lock $Serial. Press its power button." }
            }
            try {
                foreach ($device in $ownerStates.Keys) { Assert-SessionOwnerState $device $ownerStates[$device] }
            } finally {
                if ($lockTaken) { Exit-AvdLock -AvdName $lockAvd -Folder $lockFolder }
            }
            foreach ($restore in $pending) { Write-Warning "Could not put back $($restore.What) ($($restore.Reason)). $($restore.ByHand)" }
        }
    }
    if (-not ($completed -or $stopped)) { Add-SessionResult -Path $resultsFile -Step session -Text 'stopped, as by Ctrl+C' }
    if ($Sitting -eq '2' -and -not $endReached) {
        $kept = 'The sitting keeps its credit record. To resume, use -Step without -NewRecord.'
        Add-SessionResult -Path $resultsFile -Step session -Text $kept
        Write-Host "$kept."
    }
    if ($gradleUsed) { & "$PSScriptRoot\gradle.ps1" --stop | Out-Null }
    if (Test-Path -LiteralPath $resultsFile) { Write-Host "The results are in $((Resolve-Path -LiteralPath $resultsFile).Path)." }
    if (-not ($completed -or $stopped)) {
        if (@(Get-PSCallStack).Count -eq 1) { $Host.SetShouldExit(1) }
        exit 1
    }
}
if ($stopped -or $pending.Count) { exit 1 }
