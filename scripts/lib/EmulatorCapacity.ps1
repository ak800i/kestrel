# The check of this computer's room for a second emulator (the owner's decision of 2026-12-06), and the lock of every
# emulator start on this computer, under which the check runs (Use-EmulatorStartLock; Start-EmulatorProcess in
# scripts\lib\Kestrel.ps1 starts an emulator only under it). With the same reading of the memory, every Gradle run of the
# scripts waits while two emulators run, until there is room for it (Wait-GradleMemory, which Invoke-RepositoryGradle in
# scripts\lib\Repository.ps1 calls). Dot-source this file; scripts\lib\Kestrel.ps1 does.
#
# The lock makes the starts on this computer one after the other, from the reading of its room until the started
# emulator has booted: two starts at once would both read the room that only one of them may take, and a start while
# another emulator boots would read memory and CPUs that are about to change. A restart (Restart-KestrelEmulator) reads
# the room under the same lock before it closes the emulator, so that a refusal leaves it running.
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

$LinuxCapacityProcRoot = '/proc'

# Both admission decisions use available physical memory and the headroom below the commit limit. Linux can already
# have committed more than its limit; keep that negative headroom. A missing counter is not zero committed memory.
function Read-HostMemory {
    if (Test-KestrelWindows) {
        $memory = Get-CimInstance Win32_PerfRawData_PerfOS_Memory
        return [pscustomobject]@{
            AvailableMB = [int]([double]$memory.AvailableBytes / 1MB)
            CommitLimitMB = [int]([double]$memory.CommitLimit / 1MB)
            CommitHeadroomMB = [int](([double]$memory.CommitLimit - [double]$memory.CommittedBytes) / 1MB)
        }
    }

    $kib = @{}
    foreach ($line in [IO.File]::ReadLines((Join-Path $LinuxCapacityProcRoot 'meminfo'))) {
        if ($line -cmatch '^(MemAvailable|CommitLimit|Committed_AS):\s+(\d+)\s+kB\s*$') { $kib[$Matches[1]] = [long]$Matches[2] }
    }
    foreach ($field in 'MemAvailable', 'CommitLimit', 'Committed_AS') {
        if (-not $kib.ContainsKey($field)) { throw "No $field in kB in /proc/meminfo." }
    }
    [pscustomobject]@{
        AvailableMB = [long][math]::Floor($kib.MemAvailable / 1024)
        CommitLimitMB = [long][math]::Floor($kib.CommitLimit / 1024)
        CommitHeadroomMB = [long][math]::Floor(($kib.CommitLimit - $kib.Committed_AS) / 1024)
    }
}

# Cumulative total and idle time in the same units. The Linux aggregate already includes guest time in user/nice;
# iowait, like idle, was not busy time.
function Read-HostCpuSample {
    if (Test-KestrelWindows) {
        $sample = Get-CimInstance Win32_PerfRawData_PerfOS_Processor -Filter "Name='_Total'"
        return [pscustomobject]@{ Total = [double]$sample.Timestamp_Sys100NS; Idle = [double]$sample.PercentProcessorTime }
    }
    $reader = [IO.File]::OpenText((Join-Path $LinuxCapacityProcRoot 'stat'))
    try { $line = $reader.ReadLine() } finally { $reader.Dispose() }
    if ($line -cnotmatch '^cpu\s+((?:\d+\s+){7}\d+)(?:\s|$)') { throw 'No aggregate CPU counters in /proc/stat.' }
    $ticks = [long[]]($Matches[1] -split '\s+')
    [pscustomobject]@{ Total = ($ticks | Measure-Object -Sum).Sum; Idle = $ticks[3] + $ticks[4] }
}

function Read-HostCapacity([int]$Seconds = $EmulatorCapacitySampleSeconds) {
    $first = Read-HostCpuSample
    Start-Sleep -Seconds $Seconds
    $last = Read-HostCpuSample
    $memory = Read-HostMemory
    $elapsed = $last.Total - $first.Total
    if ($elapsed -le 0) { throw 'There was no CPU time between the two host samples.' }
    $idle = ($last.Idle - $first.Idle) / $elapsed
    [pscustomobject]@{
        AvailableMB = $memory.AvailableMB
        CommitLimitMB = $memory.CommitLimitMB
        CommitHeadroomMB = $memory.CommitHeadroomMB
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

# The memory numbers of a reading of Read-HostMemory or Read-HostCapacity in one line.
function Format-HostMemory($Reading) {
    "$($Reading.AvailableMB) MB of memory available, $($Reading.CommitHeadroomMB) MB of commit headroom (limit $($Reading.CommitLimitMB) MB)"
}

# The numbers of a reading of Read-HostCapacity in one line, with what Add-ReplacedEmulatorRoom added to it.
function Format-HostCapacity($Reading) {
    $text = "$(Format-HostMemory $Reading), $($Reading.CpuBusyPercent) % of the CPUs busy over $EmulatorCapacitySampleSeconds s"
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

# Each running qemu counts, even when its AVD is unknown. This is a process inventory, not a device operation:
# it needs neither an SDK nor adb, and it counts emulators still booting or started outside the scripts.
function Get-RunningEmulatorAvds {
    if (Test-KestrelWindows) {
        foreach ($process in @(Get-CimInstance Win32_Process -Filter "Name LIKE 'qemu-system%'")) {
            $name = ConvertFrom-EmulatorOptionCommandLine "$($process.CommandLine)" 'avd'
            if ($name) { $name } else { 'an emulator' }
        }
        return
    }
    foreach ($process in @(Get-LinuxEmulatorProcess)) {
        if ($process.AvdName -cmatch '\A[a-zA-Z0-9._-]+\z') { $process.AvdName } else { 'an emulator' }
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

# The room that a Gradle run needs before it starts while two emulators run (Wait-GradleMemory; the controller's decision
# after the gate of plan 8H). With both test AVDs and one connected run's Gradle, that gate measured about 4000 MB of
# available memory for 40 minutes, 1659 MB at the lowest, and a commit headroom of 19347 MB at the lowest; avd-98 had
# measured 4789 MB at the lowest. A second Gradle run then would take Windows below its floor. A Gradle run takes about
# 3 GB (the daemon's 2 GB heap and the Kotlin daemon) and 2 GB stay for Windows and its file cache, as in
# $EmulatorMemoryMarginMB, so it waits while less than 5120 MB is available: beside two emulators and another Gradle run,
# until that run ends. The idle daemons of a run that ended stay resident (for 15 minutes, gradle.properties) and hold
# much of those 3 GB, which the next run reuses, so their memory counts as available to it (Read-ReusableGradleRoom).
$GradleMemoryNeedMB = 5120
# The commit headroom that a Gradle run needs then: its own 3 GB and the swings of this computer's other programs, as in
# $EmulatorCommitMarginMB, which holds both.
$GradleCommitNeedMB = $EmulatorCommitMarginMB
# The longest that a Gradle run waits for that room, and how often it reads the room and says what it waits for.
$GradleMemoryWaitMinutes = 30
$GradleMemorySliceSeconds = 30

# Why this computer, as $Reading (Read-HostMemory) shows it, has no room for a Gradle run beside two emulators, one
# message for each limit that it misses, or nothing.
function Get-GradleMemoryProblems($Reading) {
    if ($Reading.AvailableMB -lt $GradleMemoryNeedMB) {
        "$($Reading.AvailableMB) MB of memory is available, and a Gradle run beside two emulators needs $GradleMemoryNeedMB MB"
    }
    if ($Reading.CommitHeadroomMB -lt $GradleCommitNeedMB) {
        "the commit headroom is $($Reading.CommitHeadroomMB) MB, and a Gradle run beside two emulators needs $GradleCommitNeedMB MB"
    }
}

# The Gradle daemons in the answer of 'gradlew --status' (Get-GradleDaemonStatus in scripts\lib\Repository.ps1), each with
# its process ID (Id) and Status, IDLE or BUSY; Gradle lists only the daemons of the repository's Gradle version there,
# and those that stopped, which are no longer resident, with the status STOPPED, which is left out.
function ConvertFrom-GradleStatus([string[]]$Lines) {
    foreach ($line in $Lines) {
        if ($line -match '^\s*(\d+)\s+(IDLE|BUSY)\b') { [pscustomobject]@{ Id = [int]$Matches[1]; Status = $Matches[2] } }
    }
}

function ConvertFrom-WindowsJavaProcess($Process) {
    [pscustomobject]@{
        ProcessId = $Process.ProcessId
        ParentProcessId = $Process.ParentProcessId
        Words = @("$($Process.CommandLine)" -split '\s+')
        KotlinDaemon = "$($Process.CommandLine)" -cmatch '\borg\.jetbrains\.kotlin\.daemon\.KotlinCompileDaemon\b'
        WorkingSetSize = $Process.WorkingSetSize
        PrivatePageCount = $Process.PrivatePageCount
    }
}

# On Linux only the idle Gradle PIDs and their Java children can be reused. Do not fetch unrelated processes' argv.
# A process that exits during the reading leaves no room to count.
function Get-JavaProcesses([int[]]$IdleProcessId) {
    if (Test-KestrelWindows) {
        foreach ($item in @(Get-CimInstance Win32_Process -Filter "Name='java.exe'")) { ConvertFrom-WindowsJavaProcess $item }
        return
    }
    foreach ($item in [Diagnostics.Process]::GetProcessesByName('java')) {
        try {
            $id = $item.Id
            $dir = Join-Path $LinuxCapacityProcRoot $id
            $status = [IO.File]::ReadAllText((Join-Path $dir 'status'))
            if ($status -cnotmatch '(?m)^PPid:\s+(\d+)$') { throw "Cannot read the parent of Java process $id." }
            $parent = [int]$Matches[1]
            if ($id -notin $IdleProcessId -and $parent -notin $IdleProcessId) { continue }
            $words = [IO.File]::ReadAllText((Join-Path $dir 'cmdline')).TrimEnd([char]0).Split([char]0)
            $kotlin = $words -ccontains 'org.jetbrains.kotlin.daemon.KotlinCompileDaemon'
            if (-not $kotlin -and $words -cnotcontains 'org.gradle.launcher.daemon.bootstrap.GradleDaemon') { continue }
            $room = Get-LinuxProcessRoom -Id $id
            [pscustomobject]@{
                ProcessId = $id; ParentProcessId = $parent; Words = $words; KotlinDaemon = $kotlin
                WorkingSetSize = $room.WorkingSetSize; PrivatePageCount = $room.PrivatePageCount
            }
        } catch [IO.FileNotFoundException], [IO.DirectoryNotFoundException] {
            continue
        } finally {
            $item.Dispose()
        }
    }
}

function Test-JvmOptions([string[]]$Words, [string[]]$Options) {
    @($Options | Where-Object { $Words -cnotcontains $_ }).Count -eq 0
}

# The JVM options of this repository's Gradle daemon (org.gradle.jvmargs) and Kotlin daemon (kotlin.daemon.jvmargs, or
# else the Gradle daemon's -Xmx, which the Kotlin Gradle plugin gives it then), from its gradle.properties
# (Get-RepositoryGradleProperty in scripts\lib\Repository.ps1), as the lists Gradle and Kotlin.
function Get-RepositoryDaemonOptions {
    $gradle = @("$(Get-RepositoryGradleProperty 'org.gradle.jvmargs')" -split '\s+' | Where-Object { $_ })
    $kotlinText = Get-RepositoryGradleProperty 'kotlin.daemon.jvmargs'
    $kotlin = if ($kotlinText) { @("$kotlinText" -split '\s+' | Where-Object { $_ }) } else { @($gradle | Where-Object { $_ -clike '-Xmx*' }) }
    [pscustomobject]@{ Gradle = $gradle; Kotlin = $kotlin }
}

# The room that the next Gradle run of this repository takes over from the resident daemons, which it reuses instead of
# starting its own (gate 8H-3 and its review): a build reuses at most one Gradle daemon and that daemon's Kotlin daemon.
# So it counts at most one idle daemon of the repository's Gradle version (Get-GradleDaemonStatus, which lists those of
# every worktree): one whose command line has this repository's Gradle options (Get-RepositoryDaemonOptions), the
# smallest such by its memory. With it, while no daemon of that version is busy, it counts at most one Kotlin daemon: one
# that this Gradle daemon started (its parent process) with the repository's Kotlin options, the smallest such. Kotlin
# daemons of other programs, such as Android Studio's or another project's, have other parents, and count for nothing; a
# busy daemon may be compiling through the Kotlin daemon, whose own state cannot be read from outside. It returns
# MemoryMB (working sets), CommitMB (private bytes) and Daemons, the count of the daemons that it counted. Its reading of
# 'gradlew --status' waits at most $TimeoutSeconds.
function Read-ReusableGradleRoom([int]$TimeoutSeconds = $GradleStatusSeconds) {
    $none = [pscustomobject]@{ MemoryMB = 0; CommitMB = 0; Daemons = 0 }
    $daemons = @(ConvertFrom-GradleStatus @(Get-GradleDaemonStatus -TimeoutSeconds $TimeoutSeconds))
    $idle = @($daemons | Where-Object { $_.Status -ceq 'IDLE' } | ForEach-Object { $_.Id })
    if ($idle.Count -eq 0) { return $none }
    $options = Get-RepositoryDaemonOptions
    $java = @(Get-JavaProcesses -IdleProcessId $idle)
    $gradle = $java | Where-Object { [int]$_.ProcessId -in $idle -and (Test-JvmOptions $_.Words $options.Gradle) } |
        Sort-Object { [double]$_.WorkingSetSize } | Select-Object -First 1
    if (-not $gradle) { return $none }
    $counted = @($gradle)
    if (-not @($daemons | Where-Object { $_.Status -ceq 'BUSY' })) {
        $counted += @($java | Where-Object {
                $_.KotlinDaemon -and [int]$_.ParentProcessId -eq [int]$gradle.ProcessId -and (Test-JvmOptions $_.Words $options.Kotlin)
            } | Sort-Object { [double]$_.WorkingSetSize } | Select-Object -First 1)
    }
    [pscustomobject]@{
        MemoryMB = [int](($counted | Measure-Object -Property WorkingSetSize -Sum).Sum / 1MB)
        CommitMB = [int](($counted | Measure-Object -Property PrivatePageCount -Sum).Sum / 1MB)
        Daemons = $counted.Count
    }
}

# $Reading (Read-HostMemory) with the room of the resident daemons that the next Gradle run reuses ($Room,
# Read-ReusableGradleRoom): their memory as available and their commit as headroom, because that run needs no more for the
# part of its own 3 GB that they hold already. Reused says how much it added, or, when the daemons could not be read
# ($Room.Unread, the reason), that it counted none and why, for the message.
function Add-ReusableGradleRoom($Reading, $Room) {
    $reused = if ($Room.PSObject.Properties['Unread']) {
        "with no resident daemons counted, because they could not be read ($($Room.Unread))"
    } else {
        "with $($Room.MemoryMB) MB of memory and $($Room.CommitMB) MB of commit of $($Room.Daemons) resident daemons that the run reuses"
    }
    [pscustomobject]@{
        AvailableMB = $Reading.AvailableMB + $Room.MemoryMB
        CommitLimitMB = $Reading.CommitLimitMB
        CommitHeadroomMB = $Reading.CommitHeadroomMB + $Room.CommitMB
        Reused = $reused
    }
}

# The memory numbers of a reading of Wait-GradleMemory, with what Add-ReusableGradleRoom added to it.
function Format-GradleMemory($Reading) {
    $text = Format-HostMemory $Reading
    if ($Reading.PSObject.Properties['Reused']) { $text += ", $($Reading.Reused)" }
    $text
}

# The time now, in UTC: the one clock of a Gradle run's wait for its lock and its room, which the tests replace.
function Get-GradleWaitClock { [DateTime]::UtcNow }

# Waits beside the emulators $Beside, until $Deadline (UTC, Get-GradleWaitClock), until this computer has the room of a
# Gradle run (Get-GradleMemoryProblems), under the lock of the Gradle runs (Invoke-GradleRunGuard): it reads the memory
# (Read-HostMemory, the capacity check's reading) with the room of the resident daemons that the run reuses
# (Read-ReusableGradleRoom, whose 'gradlew --status' waits at most what is left before the deadline, and at most
# $GradleStatusSeconds), then every $GradleMemorySliceSeconds, or what is left, says what it waits for
# (Write-RunProgress), and returns once there is room, or once fewer than two emulators run. The deadline is the clock's,
# so a slow reading of the daemons counts as the time that it took. It throws, with the numbers, when the deadline has
# passed or when it cannot read the memory, so that the run never starts; daemons that it cannot read count as none, and
# its message says so.
function Wait-GradleMemory([DateTime]$Deadline, [string]$Beside) {
    for ($read = 0; ; $read++) {
        if (@(Get-RunningEmulatorAvds).Count -lt 2) { return }
        try {
            $reading = Read-HostMemory
        } catch {
            throw "Refusing to start Gradle ${Beside}: this computer's memory could not be read ($($_.Exception.Message))."
        }
        $left = ($Deadline - (Get-GradleWaitClock)).TotalSeconds
        $statusSeconds = [int][math]::Max(1, [math]::Min($GradleStatusSeconds, [math]::Floor($left)))
        $room = try {
            Read-ReusableGradleRoom -TimeoutSeconds $statusSeconds
        } catch {
            [pscustomobject]@{ MemoryMB = 0; CommitMB = 0; Daemons = 0; Unread = $_.Exception.Message }
        }
        $reading = Add-ReusableGradleRoom -Reading $reading -Room $room
        $problems = @(Get-GradleMemoryProblems -Reading $reading)
        if ($problems.Count -eq 0) {
            if ($read -gt 0) { Write-Host "Gradle starts ${Beside}: $(Format-GradleMemory $reading)." }
            return
        }
        $left = ($Deadline - (Get-GradleWaitClock)).TotalSeconds
        if ($left -le 0) {
            throw ("Refusing to start Gradle ${Beside}: after $GradleMemoryWaitMinutes minutes, $($problems -join '; '). Measured: $(Format-GradleMemory $reading). " +
                'Close one emulator with scripts\stop-emulator.ps1, or wait until the other Gradle run has ended (docs\testing.md, the test AVDs).')
        }
        Write-RunProgress "Gradle waits ${Beside} until this computer has room: $($problems -join '; ')."
        Start-Sleep -Seconds ([int][math]::Max(1, [math]::Min($GradleMemorySliceSeconds, [math]::Ceiling($left))))
    }
}

# The lock of the Gradle runs of the scripts beside two emulators: a named mutex, which Windows frees when the process
# that holds it ends, as the lock of the emulator starts is (Use-EmulatorStartLock).
$GradleRunLockName = 'Global\KestrelGradleRun'
# How often a run that waits for the lock says so, and checks the deadline.
$GradleRunLockSliceSeconds = 30

# Runs $Run, the start of a Gradle run (Invoke-RepositoryGradle in scripts\lib\Repository.ps1, the one way of the scripts
# to Gradle), and returns what it returns. While fewer than two emulators run, it runs at once. Otherwise it takes the lock
# of the Gradle runs ($GradleRunLockName), waits for the room of a Gradle run (Wait-GradleMemory), runs $Run and gives the
# lock back when $Run has ended, however it ends: two runs that waited at once would both count the same free memory and
# the same idle daemon, which only one of them takes (gate 8H-3's review). It holds the lock for the whole run, not only
# until the run's daemon is busy, because that daemon holds its memory until the run ends: a second run beside two
# emulators needs room of its own anyway, which its wait reads once the first has ended, and the moment at which a
# daemon takes a build cannot be read without starting Gradle apart from its output. It waits for the lock at most
# $GradleMemoryWaitMinutes, and the wait for the room shares that deadline (Wait-GradleMemory); it throws when the lock
# stays taken until then. A full connected run, such as :app's of about 30 minutes, holds the lock about as long as that,
# so a run queued behind one is refused, and its message says so. Device admission is separate: an ordinary build also
# counts the actual emulator processes before deciding whether it needs this lock.
function Invoke-GradleRunGuard([scriptblock]$Run) {
    $deadline = (Get-GradleWaitClock).AddMinutes($GradleMemoryWaitMinutes)
    $running = @(Get-RunningEmulatorAvds)
    if ($running.Count -lt 2) { return (& $Run) }
    $beside = "beside $($running -join ' and ')"
    $runLock = [System.Threading.Mutex]::new($false, $GradleRunLockName)
    try {
        if (-not (Wait-GradleRunLock -Mutex $runLock -Deadline $deadline -Beside $beside)) {
            throw ("Refusing to start Gradle ${beside}: another Gradle run of the scripts beside two emulators held the lock $GradleRunLockName for " +
                "$GradleMemoryWaitMinutes minutes. A run waits at most that long for the lock, and a full connected run, such as :app's, takes about as " +
                'long, so a run queued behind one is refused: wait until it has ended before starting another, or close one emulator with ' +
                'scripts\stop-emulator.ps1 (docs\testing.md, the test AVDs).')
        }
        try {
            Wait-GradleMemory -Deadline $deadline -Beside $beside
            & $Run
        } finally {
            $runLock.ReleaseMutex()
        }
    } finally {
        $runLock.Dispose()
    }
}

# Waits until $Deadline (UTC) for $Mutex, the lock of the Gradle runs, and returns whether it got it, saying beside which
# emulators ($Beside) it waits (Write-RunProgress). A lock whose holder ended without giving it back is free (an
# AbandonedMutexException hands it over).
function Wait-GradleRunLock([System.Threading.Mutex]$Mutex, [DateTime]$Deadline, [string]$Beside) {
    while ($true) {
        $left = [int][math]::Max(0, ($Deadline - (Get-GradleWaitClock)).TotalMilliseconds)
        try {
            if ($Mutex.WaitOne([math]::Min($left, $GradleRunLockSliceSeconds * 1000))) { return $true }
        } catch [System.Threading.AbandonedMutexException] {
            return $true
        }
        if ((Get-GradleWaitClock) -ge $Deadline) { return $false }
        Write-RunProgress "Gradle waits $Beside until another Gradle run of the scripts has ended"
    }
}
