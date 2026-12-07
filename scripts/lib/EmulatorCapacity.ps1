# The check of this computer's room for a second emulator (the owner's decision of 2026-12-06), and the lock of every
# emulator start on this computer, under which the check runs (Use-EmulatorStartLock; Start-EmulatorProcess in
# scripts\lib\Kestrel.ps1 starts an emulator only under it). Dot-source this file; scripts\lib\Kestrel.ps1 does.
#
# The lock makes the starts on this computer one after the other, from the reading of its room until the started
# emulator has booted: two starts at once would both read the room that only one of them may take, and a start while
# another emulator boots would read memory and CPUs that are about to change. A restart (Restart-KestrelEmulator) reads
# the room under the same lock before it closes the emulator, so that a refusal leaves it running.#
# When another emulator already runs, a start goes on only when this computer has room for one more, and refuses
# otherwise, because two emulators on a computer that cannot carry them slow each other down until the tests fail for
# reasons that are not Kestrel's, or freeze. It reads, over $EmulatorCapacitySampleSeconds:
#   - the available physical memory, which must hold the new emulator's RAM (hw.ramSize in its config.ini, 4096 MB for
#     kestrel-api37 and kestrel-api37b) plus $EmulatorMemoryMarginMB;
#   - the commit headroom (Windows' commit limit less the committed memory), which must hold the new emulator's RAM plus
#     $EmulatorCommitMarginMB, because Windows refuses memory to every program once the commit limit is reached;
#   - the share of all of this computer's CPUs that was busy, which must be at most $EmulatorCpuBusyLimit %.
# The numbers come from the measurement of 7 December 2026 (docs\testing.md, "The test AVDs"): a cold-booted emulator of
# 4096 MB with 6 CPUs and SwiftShader held about 5100 MB of memory (its qemu's working set) but committed only about
# 1600 MB, because the emulator maps its RAM from a file; a connected test run's Gradle took about 2 to 3 GB more; and
# with both emulators and one such run the available memory went down to 4789 MB from the 12011 MB that the second
# start had read, with the CPUs at most 54 % busy.
# A start refuses also when it cannot read the numbers. It prints the numbers that it read and why it refuses. A restart
# reads them while the emulator that it replaces still runs, so it counts that emulator's memory (its qemu's working set)
# as available and its commit (its private bytes) as headroom, which the close gives back.
$EmulatorCapacitySampleSeconds = 10
# The memory beyond the new emulator's RAM that a start needs available: the emulator's own work beyond its RAM (about
# 1 GB: SwiftShader's frame buffers and qemu), a Gradle run beside it (about 3 GB: the daemon's 2 GB heap and the Kotlin
# daemon), and 2 GB left for Windows and its file cache.
$EmulatorMemoryMarginMB = 6144
# The commit headroom beyond the new emulator's RAM that a start needs: the emulator commits less than its RAM, but a
# Gradle run commits about 3 GB, and this computer's other programs change their commit by many GB (the Copilot runtime
# held from 13 to 40 GB), and Windows refuses memory to every program once the commit limit is reached.
$EmulatorCommitMarginMB = 10240
# The most of all CPUs that may be busy before a start: 24 logical CPUs, of which a second emulator takes 6 and a suite's
# Gradle about 2 more, so at most half may be busy before it starts.
$EmulatorCpuBusyLimit = 50

# The lock of every emulator start on this computer: a named mutex, which Windows frees when the process that holds it
# ends, so that a start that dies leaves no lock behind. Global\ makes it one for every session of this computer.
$EmulatorStartLockName = 'Global\KestrelEmulatorStart'
# The longest that a start waits for another start's lock: the longest that a start holds it is a restart's, whose close
# takes at most about 4 minutes (Android's sync and the emulator's end), its reading 10 s and its boot at most 6 minutes
# (the disposable AVD's of scripts\upgrade-test.ps1), so 15 minutes leave a margin.
$EmulatorStartLockWaitMinutes = 15
# How often a start that waits for the lock says so (Write-RunProgress), and checks the deadline.
$EmulatorStartLockSliceSeconds = 30

# Takes the lock of every emulator start on this computer, waiting at most $EmulatorStartLockWaitMinutes, then checks
# the room for the AVD $AvdName (Assert-EmulatorCapacity, with -Replacing for a restart), runs $Action with the held
# lock, an object whose AvdName is $AvdName and whose Held is true until the lock is given back, and gives the lock back
# however $Action ends. Returns what $Action returns. Throws when the lock stays taken, or when there is no room, before
# $Action runs. $Action gets the lock as its one argument, to hand it to Start-EmulatorProcess, and it ends only once
# the emulator that it started has booted, so that the next start reads this computer's room with that emulator in it.
function Use-EmulatorStartLock([string]$AvdName, [switch]$Replacing, [scriptblock]$Action) {
    $startMutex = [System.Threading.Mutex]::new($false, $EmulatorStartLockName)
    try {
        if (-not (Wait-EmulatorStartLock -Mutex $startMutex -AvdName $AvdName)) {
            throw ("Refusing to start ${AvdName}: another emulator start on this computer held the lock $EmulatorStartLockName for " +
                "$EmulatorStartLockWaitMinutes minutes, longer than any start takes. Check which script starts an emulator, and start it again afterwards.")
        }
        $startLock = [pscustomobject]@{ AvdName = $AvdName; Held = $true }
        try {
            Assert-EmulatorCapacity -AvdName $AvdName -Replacing:$Replacing
            & $Action $startLock
        } finally {
            $startLock.Held = $false
            $startMutex.ReleaseMutex()
        }
    } finally {
        $startMutex.Dispose()
    }
}

# Waits at most $EmulatorStartLockWaitMinutes for $Mutex, the lock of the emulator starts, and returns whether it got it.
# A lock whose holder ended without giving it back is free (an AbandonedMutexException hands it over).
function Wait-EmulatorStartLock([System.Threading.Mutex]$Mutex, [string]$AvdName) {
    $deadline = [DateTime]::UtcNow.AddMinutes($EmulatorStartLockWaitMinutes)
    while ($true) {
        $left = [int][math]::Max(0, ($deadline - [DateTime]::UtcNow).TotalMilliseconds)
        try {
            if ($Mutex.WaitOne([math]::Min($left, $EmulatorStartLockSliceSeconds * 1000))) { return $true }
        } catch [System.Threading.AbandonedMutexException] {
            return $true
        }
        if ([DateTime]::UtcNow -ge $deadline) { return $false }
        Write-RunProgress "$AvdName waits until another emulator start on this computer has ended"
    }
}

# Reads this computer's room: the available physical memory (AvailableMB), the commit limit (CommitLimitMB) and the
# commit headroom below it (CommitHeadroomMB), from Windows' raw memory counters, and the busy share of all CPUs over
# $Seconds (CpuBusyPercent), from the raw processor counters of _Total, all of which read the same in every language of
# Windows.
function Read-HostCapacity([int]$Seconds = $EmulatorCapacitySampleSeconds) {
    $first = Get-CimInstance Win32_PerfRawData_PerfOS_Processor -Filter "Name='_Total'"
    Start-Sleep -Seconds $Seconds
    $last = Get-CimInstance Win32_PerfRawData_PerfOS_Processor -Filter "Name='_Total'"
    $memory = Get-CimInstance Win32_PerfRawData_PerfOS_Memory
    # PercentProcessorTime counts the idle time in units of 100 ns, against the timestamp in the same units.
    $idle = ([double]$last.PercentProcessorTime - [double]$first.PercentProcessorTime) / ([double]$last.Timestamp_Sys100NS - [double]$first.Timestamp_Sys100NS)
    [pscustomobject]@{
        AvailableMB = [int]([double]$memory.AvailableBytes / 1MB)
        CommitLimitMB = [int]([double]$memory.CommitLimit / 1MB)
        CommitHeadroomMB = [int](([double]$memory.CommitLimit - [double]$memory.CommittedBytes) / 1MB)
        CpuBusyPercent = [math]::Round([math]::Min(100, [math]::Max(0, 100 * (1 - $idle))), 1)
    }
}

# The RAM in MB of the AVD $AvdName, from hw.ramSize in its config.ini. Throws when the file or the value is missing.
function Get-AvdRamMB([string]$AvdName) {
    $config = Join-Path (Get-AvdHome) "$AvdName.avd\config.ini"
    if (-not (Test-Path -LiteralPath $config)) { throw "The AVD $AvdName has no config.ini at $config." }
    foreach ($line in Get-Content -LiteralPath $config) {
        if ($line -match '^\s*hw\.ramSize\s*=\s*(\d+)\s*(M|MB)?\s*$') { return [int]$Matches[1] }
    }
    throw "The config.ini of the AVD $AvdName ($config) has no hw.ramSize."
}

# The numbers of a reading of Read-HostCapacity in one line, with what Add-ReplacedEmulatorRoom added to it.
function Format-HostCapacity($Reading) {
    $text = "$($Reading.AvailableMB) MB of memory available, $($Reading.CommitHeadroomMB) MB of commit headroom (limit $($Reading.CommitLimitMB) MB), " +
        "$($Reading.CpuBusyPercent) % of the CPUs busy over $EmulatorCapacitySampleSeconds s"
    if ($Reading.PSObject.Properties['Replaced']) { $text += ", $($Reading.Replaced)" }
    $text
}

# Why this computer, as $Reading (Read-HostCapacity) shows it, has no room for one more emulator of $RamMB MB, one
# message for each limit that it misses, or nothing.
function Get-EmulatorCapacityProblems($Reading, [int]$RamMB) {
    $memory = $RamMB + $EmulatorMemoryMarginMB
    if ($Reading.AvailableMB -lt $memory) {
        "$($Reading.AvailableMB) MB of memory is available, and it needs $memory MB ($RamMB MB for the emulator and $EmulatorMemoryMarginMB MB beside it)"
    }
    $commit = $RamMB + $EmulatorCommitMarginMB
    if ($Reading.CommitHeadroomMB -lt $commit) {
        "the commit headroom is $($Reading.CommitHeadroomMB) MB, and it needs $commit MB ($RamMB MB for the emulator and $EmulatorCommitMarginMB MB beside it)"
    }
    if ($Reading.CpuBusyPercent -gt $EmulatorCpuBusyLimit) {
        "$($Reading.CpuBusyPercent) % of the CPUs were busy, and at most $EmulatorCpuBusyLimit % may be"
    }
}

# The AVDs of the emulators that run now, by their qemu processes' -avd option; one that started without it counts as
# 'an emulator'.
function Get-RunningEmulatorAvds {
    foreach ($process in @(Get-CimInstance Win32_Process -Filter "Name LIKE 'qemu-system%'")) {
        $name = ConvertFrom-EmulatorOptionCommandLine "$($process.CommandLine)" 'avd'
        if ($name) { $name } else { 'an emulator' }
    }
}

# $Reading (Read-HostCapacity) with the room that the close of the running emulator of the AVD $AvdName gives back, for
# a restart that reads the room before that close: its qemu's working set as available memory and its private bytes as
# commit headroom (Get-EmulatorProcess in scripts\lib\Kestrel.ps1). Replaced says how much it added, for the message.
function Add-ReplacedEmulatorRoom($Reading, [string]$AvdName) {
    $processes = @(Get-EmulatorProcess $AvdName)
    $memory = [int](($processes | Measure-Object -Property WorkingSetSize -Sum).Sum / 1MB)
    $commit = [int](($processes | Measure-Object -Property PrivatePageCount -Sum).Sum / 1MB)
    [pscustomobject]@{
        AvailableMB = $Reading.AvailableMB + $memory
        CommitLimitMB = $Reading.CommitLimitMB
        CommitHeadroomMB = $Reading.CommitHeadroomMB + $commit
        CpuBusyPercent = $Reading.CpuBusyPercent
        Replaced = "with $memory MB of memory and $commit MB of commit that the close of the running $AvdName gives back"
    }
}

# Before an emulator of the AVD $AvdName starts: returns at once when no other emulator runs; otherwise reads this
# computer's room (Read-HostCapacity) and throws, with the numbers and the reasons, when it has none for one more
# emulator (Get-EmulatorCapacityProblems), or when it cannot read them, and prints the numbers when it has. -Replacing,
# for a restart of the running $AvdName, counts the room that its close gives back (Add-ReplacedEmulatorRoom). Runs
# under the lock of the emulator starts (Use-EmulatorStartLock).
function Assert-EmulatorCapacity([string]$AvdName, [switch]$Replacing) {
    $running = @(Get-RunningEmulatorAvds | Where-Object { $_ -cne $AvdName })
    if ($running.Count -eq 0) { return }
    $beside = "beside $($running -join ', ')"
    try {
        $ram = Get-AvdRamMB -AvdName $AvdName
        $reading = Read-HostCapacity
        if ($Replacing) { $reading = Add-ReplacedEmulatorRoom -Reading $reading -AvdName $AvdName }
    } catch {
        throw "Refusing to start $AvdName ${beside}: this computer's room for a second emulator could not be read ($($_.Exception.Message))."
    }
    $problems = @(Get-EmulatorCapacityProblems -Reading $reading -RamMB $ram)
    if ($problems.Count -gt 0) {
        throw ("Refusing to start $AvdName ${beside}: $($problems -join '; '). Measured: $(Format-HostCapacity $reading). " +
            'Run the emulators one after the other: close the other one with scripts\stop-emulator.ps1 first, or wait until this computer has room (docs\testing.md, the test AVDs).')
    }
    Write-Host "There is room for $AvdName ${beside}: $(Format-HostCapacity $reading)."
}
