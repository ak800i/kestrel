# Spike S11 (main spec 19; plan 8D; on the A71 plan 9C, Task 21) on kestrel-api37 or the A71, the owner's devices:
# Kestrel's folder through Android's folder picker, which this script
# taps itself (scripts\lib\Picker.ps1), so that the owner's hands are never needed. It answers the spike's five questions:
# (1) whether Kestrel adds README.md in a folder that does not exist yet (seed/ inside the spike's own folder, which the
# script made exclusively) through MediaStore.Files without a permission, making that folder, and whether the
# picker then opens there through EXTRA_INITIAL_URI; (2) whether the grant passes the four checks of spec 22.4.2, survives
# a restart of Kestrel and an update (adb install -r of the APK that scripts\install.ps1 built last), and shows as revoked,
# missing (the folder moved) and read-only (a grant of reading alone); (3) which name createDocument gives a taken name, and
# whether the provider reports a size and a time for every child; (4) whether :testapp adds a file inside the granted
# folder through MediaStore; (5) whether isChildDocument and findDocumentPath answer for two picked trees, one inside the
# other. Its hook records each request of the picker, and the script starts the picker's activity through adb with that
# request's generation (plan 8D's amendment of 2026-12-02). It works only in an evaluation session's folder
# Documents/KestrelEval/<session>/ (32 hex), which it makes and deletes, and only with the grants that
# its hook takes and releases; its hook takes a pick only when it is that folder, by the provider's tree document id. It
# records its folder in build\spike-s11-<serial>.txt before it makes it, and a run that died is cleaned up at the next start
# from that record before anything else. It runs only while Kestrel holds no persisted grant that the spike did not take,
# so that no grant or folder of the owner's can be touched. It needs Kestrel's debug build and :testapp, installed with
# scripts\install.ps1.
# Before it starts, it checks that the owner's folder is unchosen (Assert-NoOwnerFolder) and reads the owner's data with
# his store's hashes (Get-SessionOwnerState) and Android's accessibility settings; afterwards, also when it fails or
# Ctrl+C stops it, it releases the spike's grants, deletes its folders, puts back the accessibility settings, checks the
# owner's folder again and compares the owner's data and hashes. On the A71 it unlocks the phone with the owner's test PIN
# (Unlock-TestPhone) and keeps it awake while it runs (Use-StayAwake), because the picker is tapped on its screen. A
# restore that fails is named with what to do by hand, and the script then ends with exit code 1. It prints only the
# spike's answers, which hold no path and no address.
# Example: scripts\spike-s11.ps1 -Serial emulator-5554
# -CleanOnly cleans up a run that died, from its record, and does nothing else.
#Requires -Version 7.3
param([Parameter(Mandatory = $true, Position = 0)][string]$Serial, [switch]$CleanOnly, [Nullable[int]]$WatchIntervalMinutes, [switch]$ProofInterval)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\Picker.ps1"
. "$PSScriptRoot\lib\Journal.ps1"
# The watchdog of long device runs (scripts\lib\Watchdog.ps1) runs this script's work in a child process and watches it.
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial $Serial -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }
Use-KestrelToolchain
Assert-TestDevice -Serial $Serial
if (-not (Test-OwnerDevice $Serial)) { throw "Spike S11 runs on kestrel-api37 or the A71 only; $Serial is neither (main spec 18.8)." }
# Plan 8D (review rounds 5 and 6, 1): the spike's first device action is the precondition that the owner's folder is
# unchosen, also with -CleanOnly (Assert-NoOwnerFolder, the one rule); Kestrel's hook refuses its changes otherwise too.
Assert-NoOwnerFolder -Serial $Serial
$apk = Join-Path (Get-RepositoryRoot) 'app\build\outputs\apk\debug\app-debug.apk'
if (-not (Test-Path $apk)) { throw "Build and install Kestrel with scripts\install.ps1 first; $apk is not there." }
$sessions = 'Documents/KestrelEval'
$root = "$sessions/" + [guid]::NewGuid().ToString('N')
$record = Join-Path (Get-RepositoryRoot) "build\spike-s11-$Serial.txt"
$ownFolder = '^Documents/KestrelEval/[0-9a-f]{32}$'
$spikeActivity = 'dev.kestrel/dev.kestrel.app.debug.spike.FolderSpikeActivity'

# The hook folder-spike with the named arguments of scripts\hook.ps1, such as @{ Do = 'check'; Label = 'a' }.
function Invoke-Spike([hashtable]$Arguments) { (& "$PSScriptRoot\hook.ps1" -Serial $Serial -Command folder-spike @Arguments) -join ' ' }
function Invoke-Checked([string]$Command) { Invoke-SettingsCommand -Serial $Serial -Command $Command }
function Write-Answer([string]$Question, [string]$Answer) { '{0,-58} {1}' -f $Question, $Answer }

# The spike's record (review round 6, 2): a line 'prepared <folder>' says that the run reserved the folder and was about
# to make it, and 'made <folder>' that its own exclusive mkdir made it. Only a made folder is ever deleted. Written whole
# by the scripts' one atomic replace (Write-AtomicFile, scripts\lib\Journal.ps1), so that a run that dies never leaves half
# a record (review rounds 3 and 4, C2 and C3).
function Write-SpikeRecord([string[]]$Lines) {
    if ($Lines.Count -eq 0) { Remove-Item -LiteralPath $record -ErrorAction SilentlyContinue; return }
    Write-AtomicFile -Path $record -Text (($Lines -join "`n") + "`n")
}

function Test-SpikeName([string]$Path) { [bool]((Invoke-Checked "ls -d -- '/sdcard/$Path' 2>/dev/null; true") -join '') }

# The cleanup of a run, each mutation checked at its moment (review round 3, C1): first that Kestrel holds no grant but
# the spike's, so that no owner's folder exists; then the hook's own release, which checks again inside the ownership's
# lock; then each folder of the record, by its state (review round 6, 2):
# - a made folder and its -moved name are deleted, each only under a deletion reservation that the hook takes inside the
#   same lock after the same check: reserve (again; the run reserved both names before it made anything and keeps them
#   until here), delete, check that it is gone, give the reservation back;
# - a prepared folder, whose mkdir's result the run that died never recorded, is never deleted: when neither name is
#   there, its reservations go and its line goes; else both stay, and the script reports it, for the operator to check
#   whether it is the spike's and then delete it, unreserve both names and delete its line by hand.
# The record keeps every line that is not finished.
function Clear-SpikeRun {
    $grants = Invoke-Spike @{ Do = 'grants' }
    if ($grants -notmatch 'grants=(\d+) spike=(\d+)' -or $Matches[1] -ne $Matches[2]) {
        throw "Kestrel holds a grant that the spike did not take ($grants), maybe the owner's folder: nothing was released or deleted; see $record."
    }
    Invoke-Spike @{ Do = 'forget' } | Out-Null
    if (-not (Test-Path $record)) { return }
    $kept = @()
    $left = @()
    foreach ($line in @(Get-Content $record | Where-Object { $_ })) {
        $state, $folder = $line -split ' ', 2
        if ($state -notin 'prepared', 'made' -or $folder -notmatch $ownFolder) { $kept += $line; $left += $line; continue }
        $names = @($folder, "$folder-moved")
        if ($state -eq 'prepared') {
            if (@($names | Where-Object { Test-SpikeName $_ }).Count -gt 0) { $kept += $line; $left += "$folder (prepared, its result unknown)"; continue }
            foreach ($path in $names) { Invoke-Spike @{ Do = 'unreserve'; Text = $path } | Out-Null }
            continue
        }
        $gone = $true
        foreach ($path in $names) {
            if ((Invoke-Spike @{ Do = 'reserve'; Text = $path }) -notmatch 'reserved=yes') { $gone = $false; $left += $path; continue }
            Invoke-Checked "rm -rf -- '/sdcard/$path'" | Out-Null
            if (Test-SpikeName $path) { $gone = $false; $left += $path; continue }
            Invoke-Spike @{ Do = 'unreserve'; Text = $path } | Out-Null
        }
        if (-not $gone) { $kept += $line }
    }
    Write-SpikeRecord $kept
    if ($left.Count -gt 0) { throw "The spike's folders $($left -join ', ') are still there, reserved; see $record." }
}

# Picks $Folder as $Label with the script's taps, and waits until the hook recorded the result; a pick that is not the
# spike's own folder stops the script, and nothing was taken. The hook records the request and answers its generation;
# the script then starts the picker's activity itself through adb, because Android blocks an activity that Kestrel's
# process would start from the background, as a hook's call is (plan 8D's amendment of 2026-12-02). The activity opens the
# picker only while the spike's record still asks for that generation.
function Select-SpikeFolder([string]$Folder, [string]$Label, [switch]$ReadOnly) {
    $pick = @{ Do = 'pick'; Text = $Folder; Label = $Label }
    if ($ReadOnly) { $pick.ReadOnly = $true }
    $request = Invoke-Spike $pick
    if ($request -notmatch "picking=$Label generation=([0-9a-f]{16})") { throw "The hook did not record the picker's request for $Label ($request)." }
    Invoke-Checked "am start -W -n $spikeActivity --es label $Label --es generation $($Matches[1])" | Out-Null
    $tapped = Invoke-DocumentsPicker -Serial $Serial -Choice Use -Folder ($Folder -split '/')[-1]
    if ($tapped -ne 'used') { throw "The picker for $Label could not be tapped: $tapped." }
    $deadline = (Get-Date).AddSeconds(20)
    do {
        $state = Invoke-Spike @{ Do = 'pick-state'; Label = $Label }
        if ($state -like '*state=elsewhere*') { throw "The picker returned another folder than the spike's for $Label; Kestrel took nothing." }
        if ($state -notlike '*state=waiting*' -and $state -notlike '*state=taking*') { return $state }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw "The picker's result for $Label did not arrive within 20 s."
}

$pending = [System.Collections.Generic.List[object]]::new()
function Register-Restore([string]$What, [string]$ByHand, [scriptblock]$Action) {
    $restore = [pscustomobject]@{ What = $What; ByHand = $ByHand; Action = $Action; Reason = 'the script was stopped' }
    $pending.Add($restore)
}
function Invoke-Restore([object[]]$Steps, [int]$Index = 0) {
    if ($Index -ge $Steps.Count) { return }
    $restore = $Steps[$Index]
    try {
        & $restore.Action | Out-Null
        $pending.Remove($restore) | Out-Null
    } catch {
        $restore.Reason = $_.Exception.Message
    } finally {
        Invoke-Restore $Steps ($Index + 1)
    }
}

$owner = Get-SessionOwnerState $Serial
# The accessibility settings' baseline is on disk from before any change until its restore is verified (review round 4,
# C2): a run that died left its baseline, which goes back first, before a new one is taken.
$baseline = Join-Path (Get-RepositoryRoot) "build\spike-s11-$Serial-accessibility.json"
if (-not (Restore-AccessibilityBaseline -Serial $Serial -Path $baseline)) { throw "The accessibility settings that a run which died saved in $baseline could not be put back; put them back by hand from that file." }
# A run that died left its record: its grants and folders go before anything else, and then Kestrel must hold no grant at
# all, so that the spike touches nothing of the owner's.
Clear-SpikeRun
if ($CleanOnly) { return }
if ((Invoke-Spike @{ Do = 'grants' }) -notmatch 'grants=0 ') { throw 'Kestrel holds a persisted grant that the spike did not take, maybe the owner''s folder; spike S11 runs only while it holds none.' }
# Saved before the first picker opens; its restore below deletes it only once the settings are verified as before.
Save-AccessibilityBaseline -Path $baseline -Settings (Get-AccessibilitySettings -Serial $Serial)
# A pick that failed can leave Android's picker open over the owner's screen (the A71, 21 December 2026): it is closed
# first, as a cancel closes it, before the spike's grants are released.
Register-Restore 'close the folder picker' 'Press Back on the phone until the folder picker is gone.' {
    if (Get-PickerPackage -Dump (Read-PickerScreen -Serial $Serial)) {
        $closed = Close-DocumentsPicker -Serial $Serial -TimeoutSeconds 20
        if ($closed -ne 'cancelled') { throw $closed }
    }
}
Register-Restore 'release the spike''s grants and delete its folders' "Run: scripts\hook.ps1 -Serial $Serial folder-spike -Do forget, then adb -s $Serial shell rm -rf each folder in $record and delete $record" { Clear-SpikeRun }
Register-Restore 'put back the accessibility settings' "Settings > Accessibility: put back the services and shortcuts as $baseline names them, then delete it." {
    if (-not (Restore-AccessibilityBaseline -Serial $Serial -Path $baseline)) { throw 'they are not as before' }
}
Register-Restore 'compare the owner''s data and folder' 'Check the Google accounts, Kestrel''s profile and that Customizations > Kestrel''s folder is unchosen by hand.' {
    Assert-NoOwnerFolder -Serial $Serial
    Assert-SessionOwnerState $Serial $owner
}
$restores = @($pending)
$completed = $false
try {
    # Review rounds 5 and 6, 2: the record says 'prepared' before anything is made; Kestrel reserves the folder and its
    # -moved name, the one rename destination below, inside its lock after its check there that they are apart from the
    # owner's folder; the -moved name must not be there; the folder is made by one exclusive mkdir (without -p, which fails
    # on a folder that is there), and only its success records it as 'made'. A failed mkdir means that the folder was there
    # and is not the spike's: its line and its reservations go, and nothing is deleted. A run that dies between the steps
    # leaves 'prepared', which no cleanup deletes (Clear-SpikeRun). The reservations stay for the whole run.
    $names = @($root, "$root-moved")
    Write-SpikeRecord @("prepared $root")
    foreach ($path in $names) {
        if ((Invoke-Spike @{ Do = 'reserve'; Text = $path }) -notmatch 'reserved=yes') { throw "Kestrel did not reserve $path, maybe because it overlaps the owner's folder; nothing was made." }
    }
    # The parent of every evaluation session's folder, which the spike makes when it is missing and never deletes.
    Invoke-Checked "mkdir -p -- '/sdcard/$sessions'" | Out-Null
    $made = -not (Test-SpikeName "$root-moved") -and ((Invoke-Checked "mkdir -- '/sdcard/$root' && echo made; true") -join '') -match 'made'
    if (-not $made) {
        Write-SpikeRecord @()
        foreach ($path in $names) { Invoke-Spike @{ Do = 'unreserve'; Text = $path } | Out-Null }
        throw "$root or its -moved name is there already, so it is not the spike's: the spike leaves it and made nothing."
    }
    Write-SpikeRecord @("made $root")
    Use-StayAwake -Serial $Serial -Body {
        # The picker is tapped on the screen, which the A71's lock would hide (the test AVDs have none).
        if ($KestrelTestDevices[$Serial].A71 -and -not (Unlock-TestPhone -Serial $Serial -ConfigPath (Join-Path $PSScriptRoot '..\corpus\owner\a71-config.json'))) {
            throw 'The A71 did not show its PIN pad clearly, so nothing was typed and the spike asked nothing.'
        }
        # (1) The README through MediaStore into a new folder seed/ inside the spike's own folder, which MediaStore makes
        # itself, then the picker at the spike's folder.
        Write-Answer '(1) MediaStore adds the README' (Invoke-Spike @{ Do = 'seed'; Text = "$root/seed/README.md" })
        Invoke-Checked "mkdir -p -- '/sdcard/$root/inner'" | Out-Null
        Write-Answer '(1) the picker opens at the initial folder' (Select-SpikeFolder $root 'a')
        # (2) The four checks, a restart, an update, then revoked, missing and read-only.
        Write-Answer '(2) the four checks' (Invoke-Spike @{ Do = 'check'; Label = 'a' })
        Invoke-Checked 'am force-stop dev.kestrel' | Out-Null
        Write-Answer '(2) after a restart' (Invoke-Spike @{ Do = 'state'; Label = 'a' })
        if ((Install-KestrelApk -Serial $Serial -Path $apk) -ne 0) { throw 'adb install -r failed.' }
        Write-Answer '(2) after an update' (Invoke-Spike @{ Do = 'state'; Label = 'a' })
        Invoke-Checked "mv -- '/sdcard/$root' '/sdcard/$root-moved'" | Out-Null
        Write-Answer '(2) the folder moved: missing?' (Invoke-Spike @{ Do = 'state'; Label = 'a' })
        Invoke-Checked "mv -- '/sdcard/$root-moved' '/sdcard/$root'" | Out-Null
        Write-Answer '(2) the folder back' (Invoke-Spike @{ Do = 'state'; Label = 'a' })
        Write-Answer '(2) a grant of reading alone: read-only?' (Select-SpikeFolder "$root/inner" 'c' -ReadOnly)
        Write-Answer '(2)   its state' (Invoke-Spike @{ Do = 'state'; Label = 'c' })
        Write-Answer '(2) released: revoked?' (Invoke-Spike @{ Do = 'release'; Label = 'c' })
        # (3) A taken name, and the children's metadata.
        Write-Answer '(3) createDocument with a taken name' (Invoke-Spike @{ Do = 'collide'; Label = 'a' })
        Write-Answer '(3) sizes and times of the children' (Invoke-Spike @{ Do = 'metadata'; Label = 'a' })
        # (4) :testapp adds a file inside the granted folder through MediaStore.
        $text64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("written by :testapp`n"))
        Invoke-Checked "am start -W -n dev.kestrel.testapp/.FolderWriterActivity --es relativePath $root/q4/ --es name w.md --es text64 $text64 --es via mediastore" | Out-Null
        Write-Answer '(4) another app adds a file inside the folder' (Invoke-Spike @{ Do = 'listed'; Label = 'a'; Text = 'q4/w.md' })
        # (5) Two picked trees, one inside the other.
        Write-Answer '(5) the inner folder picked' (Select-SpikeFolder "$root/inner" 'b')
        Write-Answer '(5) outer contains inner' (Invoke-Spike @{ Do = 'relation'; Parent = 'a'; Child = 'b' })
        Write-Answer '(5) inner contains outer' (Invoke-Spike @{ Do = 'relation'; Parent = 'b'; Child = 'a' })
        # (5) The id rule that Kestrel falls back to (ExternalStorageIds): beside the provider's answer, with the inner folder's
        # grant, without it, and with the inner folder gone.
        Write-Answer '(5) ids, the inner folder with its grant' (Invoke-Spike @{ Do = 'ids'; Parent = 'a'; Child = 'b' })
        Invoke-Spike @{ Do = 'release'; Label = 'b' } | Out-Null
        Write-Answer '(5) ids, the inner folder without a grant' (Invoke-Spike @{ Do = 'ids'; Parent = 'a'; Child = 'b' })
        Invoke-Checked "mv -- '/sdcard/$root/inner' '/sdcard/$root/inner-gone'" | Out-Null
        Write-Answer '(5) ids, the inner folder gone' (Invoke-Spike @{ Do = 'ids'; Parent = 'a'; Child = 'b' })
        Invoke-Checked "mv -- '/sdcard/$root/inner-gone' '/sdcard/$root/inner'" | Out-Null
    }
    $completed = $true
} catch {
    # The finally block below ends the script with exit 1, which would drop the reason, so it is named here first.
    Write-Warning "Spike S11 stopped: $($_.Exception.Message)"
    throw
} finally {
    try {
        Invoke-Restore $restores
    } finally {
        foreach ($restore in $pending) { Write-Warning "Could not $($restore.What) ($($restore.Reason)). $($restore.ByHand)" }
        if (-not $completed -or $pending.Count -gt 0) {
            if (@(Get-PSCallStack).Count -eq 1) { $Host.SetShouldExit(1) }
            exit 1
        }
    }
}
