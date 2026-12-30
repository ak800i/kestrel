# The watchdog of every long device run (the owner's process review of 2026-12-06). In plan 8F's gate, kestrel-api37
# froze at about 20:29, because its crash reporter had suspended every thread of qemu, and a dry evaluation series waited
# on it until 04:20 without anybody noticing. So no long device run waits without this watchdog, whatever stalls it: a
# frozen emulator, a hung Gradle or test process, or a script that waits for ever. scripts\lib\Kestrel.ps1 loads this
# file, so every script and test that loads Kestrel.ps1 has its functions. docs\testing.md ("The watchdog of long runs")
# describes it for the operator.
#
# The run's side. Every script of scripts\ that is not on the lists of Get-ShortDeviceScripts and Get-NonDeviceScripts
# has one entry point, at its top level, before any statement other than the libraries, $ErrorActionPreference and its
# functions:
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
# when it names one (Write-WatchAlert), then stops the run (Stop-WatchedRun) and ends with $WatchdogStallExitCode. A
# fault of the watchdog itself, such as a probe that throws, is handled in the same way, with the signal watchdog-fault.
#
# The child (Invoke-WatchedCommand, through scripts\lib\WatchedRun.ps1) runs the script in a runspace of its own on the
# console's host, so that a stop request unwinds it as Ctrl+C does: the script's finally blocks run, also when it waits
# in PowerShell, as in Start-Sleep, a loop or Read-OwnerAnswer. It stops the script when the watchdog asks it to (the
# file 'stop' in the run's watch folder), when its watchdog's process has ended, and at Ctrl+C; it asks its own stop when
# the owner's console gives no answer. Both join a job object that ends the run's processes when its last handle closes
# while it is still set to. Each of them clears that when it lets go of the job after the run has ended, normally or
# through a stop that ended, so that the processes that the run left, such as a Gradle daemon, stay; the job ends them
# only when the watchdog died and the child's own stop did not end within the grace period (or the child was ended by force).
# Linux uses a private session and a child subreaper (WatchedRunLinux.py) instead of a Windows job. It observes its
# parent with a pidfd, gives the same stop request and grace period, and cleans the worker group and its adopted
# children unless the PowerShell runspace positively released them. Its cleanup report is kept in the watch folder.
# The watchdog never stops an emulator, never ends a process by its name, and records no private screen text, logcat, prompt,
# transcript or other value of the owner's: its evidence holds the run log's last $WatchdogTailLines lines and the answers
# of its own probes. A71 item instructions in the log are script text, never the owner's values.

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
# stops and its device does not answer, and how often the watchdog looks at the tree and the device then
# (Stop-WatchedRun). The child gives its own stop the same grace period when its watchdog has died.
$WatchdogGraceSeconds = 180
$WatchdogLeafSeconds = 30
$WatchdogRoundSeconds = 5
$WatchdogTailLines = 40
# The longest that a query of Windows' management service (the process table, the TCP listeners) may take.
$WatchdogQuerySeconds = 30
# The longest that the watchdog waits for a process that it ended to be gone (Stop-WatchProcess).
$WatchdogEndMilliseconds = 10000
# The file in a run's watch folder through which the watchdog, or the run itself, asks the run to stop, and how long the
# run waits for its own stop request to be carried out (Read-OwnerAnswer).
$WatchdogStopFile = 'stop'
$WatchdogOwnStopSeconds = 30
# The file in a run's watch folder with which the run says that it has taken a stop (Stop-WatchedCommand), and how long the
# watchdog waits for it before it ends the calls that the run waited for at the stall (Stop-WatchedRun); the run reads
# the stop request every 250 ms.
$WatchdogStopTakenFile = 'stopping'
$WatchdogAcknowledgeSeconds = 10
# The file in a run's watch folder in which the watchdog keeps the number of the run log's bytes that it has shown on the
# console, and how long Write-OwnerConsole waits for the run's earlier output to be shown before it writes its text.
$WatchdogShownFile = 'shown'
$WatchdogShownSeconds = 10
# The run logs that New-RunLogPath leaves: the newest $WatchdogKeepRuns runs, and those younger than $WatchdogKeepDays
# days; a stalled run's files stay until a file <run log>.reviewed says that its evidence was read.
$WatchdogKeepRuns = 50
$WatchdogKeepDays = 14
# How long the owner may take to answer a prompt (Read-OwnerAnswer).
$WatchdogOwnerMinutes = 60
# How often a long loop prints a progress line (Write-RunProgress).
$WatchdogProgressSeconds = 120

# The scripts that use a device but need no watchdog, each with the reason: each is a short step whose own limits bound
# it, which the long scripts run inside their watched runs. Every script of scripts\ that is on neither this list nor
# Get-NonDeviceScripts starts with the entry point above (scripts\tests\Watchdog.Tests.ps1 checks it).
function Get-ShortDeviceScripts {
    @{
        'accessibility-settings.ps1' = 'one read or write of the accessibility settings'
        'cold-boot.ps1' = 'one cold boot, which its own limits bound'
        'create-avd.ps1' = 'creates the AVD with the SDK''s tools, and on a clean AVD finishes Chrome''s first run in one start of the emulator, whose steps have their own limits'
        'hook.ps1' = 'one hook call'
        'install.ps1' = 'one build and install'
        'push-models.ps1' = 'one copy of the models'
        'screen.ps1' = 'one read of the screen, each of its two adb calls bound by $DeviceScreenSeconds'
        'start-emulator.ps1' = 'one start of the emulator, which waits at most 15 minutes for the lock of the emulator starts and 5 for its boot'
        'stop-emulator.ps1' = 'one close of the emulator'
    }
}

# The scripts that use no device, each with what it does instead; scripts\tests\Watchdog.Tests.ps1 checks that none of
# them reaches a device.
function Get-NonDeviceScripts {
    @{
        'lock.ps1' = 'manages job locks'
        'new-worktree.ps1' = 'creates a local worktree'
        'Break-OnPurpose.ps1' = 'checks a failure and restores a tracked file'
        'after-agent-check.ps1' = 'checks the main worktree and local configuration'
        'install-hooks.ps1' = 'sets the shared git hook path'
        'pre-commit.ps1' = 'checks staged files'
        'quick-gate.ps1' = 'runs the checks that a diff needs'
        'copilot-edit.ps1' = 'checks edit destinations'
        'draw-ocr-fixtures.ps1' = 'draws image files'
        'gradle.ps1' = 'runs Gradle, which reaches no device'
        'make-room-sound.ps1' = 'makes a sound file'
        'speexdsp-sources.ps1' = 'checks or updates the source files of the echo canceller'
        'sync-catalog.ps1' = 'updates the version catalog'
        'test-scripts.ps1' = 'tests the scripts'
        'upgrade-rehearsal.ps1' = 'builds and signs the APKs of the upgrade test''s rehearsal'
    }
}

# The Windows functions of the watchdog, compiled once in a process when it first needs them: the job object that ends
# a run's processes when its watchdog and its child are gone (Job), and a read of a line from the console that a
# PowerShell wait can poll, so that a stop can end the wait (LineReader).
function Initialize-WatchNative {
    if ('KestrelWatch.Job' -as [type]) { return }
    Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Threading.Tasks;

namespace KestrelWatch {
    public static class Job {
        [StructLayout(LayoutKind.Sequential)]
        struct BasicLimits {
            public long PerProcessUserTimeLimit; public long PerJobUserTimeLimit; public uint LimitFlags;
            public UIntPtr MinimumWorkingSetSize; public UIntPtr MaximumWorkingSetSize; public uint ActiveProcessLimit;
            public UIntPtr Affinity; public uint PriorityClass; public uint SchedulingClass;
        }
        [StructLayout(LayoutKind.Sequential)]
        struct IoCounters { public ulong Reads, Writes, Others, ReadBytes, WriteBytes, OtherBytes; }
        [StructLayout(LayoutKind.Sequential)]
        struct ExtendedLimits {
            public BasicLimits Basic; public IoCounters Io; public UIntPtr ProcessMemoryLimit; public UIntPtr JobMemoryLimit;
            public UIntPtr PeakProcessMemoryUsed; public UIntPtr PeakJobMemoryUsed;
        }
        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern IntPtr CreateJobObjectW(IntPtr attributes, string name);
        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern IntPtr OpenJobObjectW(uint access, bool inherit, string name);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool SetInformationJobObject(IntPtr job, int infoClass, ref ExtendedLimits info, uint length);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool CloseHandle(IntPtr handle);

        const uint KillOnClose = 0x2000;
        const int ExtendedLimitInformation = 9;
        const uint AllAccess = 0x1F001F;

        static void SetKillOnClose(IntPtr job, bool kill) {
            ExtendedLimits info = new ExtendedLimits();
            info.Basic.LimitFlags = kill ? KillOnClose : 0;
            if (!SetInformationJobObject(job, ExtendedLimitInformation, ref info, (uint)Marshal.SizeOf(typeof(ExtendedLimits)))) throw new Win32Exception();
        }

        // A new job with the name, which ends its processes when its last handle closes.
        public static IntPtr Create(string name) {
            IntPtr job = CreateJobObjectW(IntPtr.Zero, name);
            if (job == IntPtr.Zero) throw new Win32Exception();
            SetKillOnClose(job, true);
            return job;
        }

        // Puts this process, and so every process that it starts from now on, into the job with the name.
        public static IntPtr Join(string name) {
            IntPtr job = OpenJobObjectW(AllAccess, false, name);
            if (job == IntPtr.Zero) throw new Win32Exception();
            using (Process self = Process.GetCurrentProcess()) {
                if (!AssignProcessToJobObject(job, self.Handle)) { int error = Marshal.GetLastWin32Error(); CloseHandle(job); throw new Win32Exception(error); }
            }
            return job;
        }

        // Closes the handle after the job no longer ends its processes on its close. A handle that ReleaseAtExit holds is
        // no longer released at the process's end.
        public static void Release(IntPtr job) {
            lock (atExit) { atExit.Remove(job); }
            SetKillOnClose(job, false);
            CloseHandle(job);
        }

        // Closes the handle after the job ends its processes on its close again: when it was the job's last handle, the job
        // ends every process in it, this process too when it is in the job.
        public static void Kill(IntPtr job) {
            lock (atExit) { atExit.Remove(job); }
            SetKillOnClose(job, true);
            CloseHandle(job);
        }

        static readonly System.Collections.Generic.List<IntPtr> atExit = new System.Collections.Generic.List<IntPtr>();
        static bool exitHooked;

        // Releases the job when this process ends normally, also when the PowerShell code that would release it was cut
        // short, as a second Ctrl+C cuts a finally block short; a process that is ended by force releases nothing, so the
        // job still ends the run's processes then.
        public static void ReleaseAtExit(IntPtr job) {
            lock (atExit) {
                atExit.Add(job);
                if (exitHooked) return;
                exitHooked = true;
            }
            AppDomain.CurrentDomain.ProcessExit += delegate {
                IntPtr[] jobs;
                lock (atExit) { jobs = atExit.ToArray(); atExit.Clear(); }
                foreach (IntPtr held in jobs) { try { SetKillOnClose(held, false); } catch (Win32Exception) { } CloseHandle(held); }
            };
        }
    }

    public static class ConsoleOut {
        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern IntPtr CreateFileW(string name, uint access, uint share, IntPtr security, uint disposition, uint flags, IntPtr template);
        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        static extern bool WriteConsoleW(IntPtr console, string text, uint length, out uint written, IntPtr reserved);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool CloseHandle(IntPtr handle);

        // Writes the text to this process's console itself (CONOUT$), past standard output and its redirection. Returns
        // whether there was a console to write to.
        public static bool Write(string text) {
            IntPtr console = CreateFileW("CONOUT$", 0xC0000000, 3, IntPtr.Zero, 3, 0, IntPtr.Zero);
            if (console == new IntPtr(-1)) return false;
            try {
                uint written;
                return WriteConsoleW(console, text, (uint)text.Length, out written, IntPtr.Zero);
            } finally {
                CloseHandle(console);
            }
        }
    }

    public static class LineReader {
        static Task<string> pending;

        // The next line from the console's input; a read that a stop interrupted goes on and gives the next call its line.
        public static Task<string> Next() {
            if (pending == null || pending.IsCompleted) pending = Task.Run(() => Console.In.ReadLine());
            return pending;
        }
    }
}
'@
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

# Asks the owner $Prompt and returns his answer. In a watched run, the wait is a quiet notice of $WatchdogOwnerMinutes,
# which leaves the prompt's text out of the watchdog's evidence; the prompt goes to the console only (Write-OwnerConsole),
# never into the run log; and it waits in PowerShell for the line that Get-ConsoleLine reads, so that a stop request ends
# the wait as Ctrl+C does (Read-Host would hold the stop until the owner pressed Enter). A console that gives no line,
# because its input ended or at Ctrl+C, gives no answer: the run asks its own stop (Request-RunStop) and waits for it,
# so that no empty answer can start an item.
function Read-OwnerAnswer([string]$Prompt) {
    $notice = Open-WatchNotice -Reason "the owner's answer to a prompt" -Minutes $WatchdogOwnerMinutes -Quiet
    if (-not $notice) { return Read-Host $Prompt }
    try {
        Write-OwnerConsole -NoNewline "${Prompt}: "
        $line = Get-ConsoleLine
        while (-not $line.IsCompleted) { Start-Sleep -Milliseconds 200 }
        if ($null -ne $line.Result) { return "$($line.Result)" }
        Request-RunStop -Why "the owner's console gave no answer (its input ended, or Ctrl+C)"
        $deadline = [DateTime]::UtcNow.AddSeconds($WatchdogOwnStopSeconds)
        while ([DateTime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 200 }
        throw "The owner's console gave no answer, and the run's stop did not come within $WatchdogOwnStopSeconds s."
    } finally {
        Close-WatchNotice $notice
    }
}

# Shows $Text to the operator on the console only. In a watched run it writes to the console itself (CONOUT$), so that
# the run log, which keeps the run's output for days, never holds it; outside one it uses Write-Host. Every text that
# can hold a value of the owner's goes this way (docs\testing.md, the watchdog of long runs).
function Write-OwnerConsole([string]$Text, [switch]$NoNewline) {
    if (-not (Test-WatchedRun)) {
        Write-Host -NoNewline:$NoNewline $Text
        return
    }
    Wait-WatchShown
    if (-not (Test-KestrelWindows)) {
        # A hosted clean run has no controlling terminal. Never substitute its redirected output.
        try {
            $console = [IO.File]::Open('/dev/tty', 'Open', 'Write', 'ReadWrite')
            try {
                $bytes = [Text.Encoding]::UTF8.GetBytes($(if ($NoNewline) { $Text } else { "$Text`n" }))
                $console.Write($bytes, 0, $bytes.Length)
            } finally { $console.Dispose() }
        } catch [IO.IOException] { Write-Verbose 'No controlling terminal for console-only output.' }
        return
    }
    Initialize-WatchNative
    $null = [KestrelWatch.ConsoleOut]::Write($(if ($NoNewline) { $Text } else { "$Text`r`n" }))
}

# Waits, for at most $WatchdogShownSeconds, until the watchdog has shown on the console all that the run wrote to its log
# so far, so that a text that the run writes to the console itself (Write-OwnerConsole) comes after the run's earlier
# output, as a prompt comes after the item that it asks about. Outside a watched run it does nothing.
function Wait-WatchShown {
    $folder = Get-WatchFolder
    if (-not $folder) { return }
    $log = [Environment]::GetEnvironmentVariable($WatchdogLogVariable)
    try { [Console]::Out.Flush() } catch { Write-Verbose "The console's output could not be flushed: $($_.Exception.Message)" }
    $written = if (Test-Path -LiteralPath $log) { (Get-Item -LiteralPath $log).Length } else { 0 }
    if (-not $written) { return }
    $shownFile = Join-Path $folder $WatchdogShownFile
    $deadline = [DateTime]::UtcNow.AddSeconds($WatchdogShownSeconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        $shown = try { [long]([IO.File]::ReadAllText($shownFile).Trim()) } catch { -1 }
        if ($shown -ge $written) { return }
        Start-Sleep -Milliseconds 50
    }
}

# Asks this run's stop in the same way as its watchdog does (Request-WatchedStop), with the reason $Why: the child then
# unwinds the script as Ctrl+C does. Outside a watched run it does nothing.
function Request-RunStop([string]$Why) {
    $folder = Get-WatchFolder
    if ($folder) { Write-WatchStopRequest -Folder $folder -Why $Why }
}

# Writes the stop request of a run, the file 'stop' in its watch folder $Folder, which its child reads (Wait-WatchedCommand),
# with $Why, the reason that the child shows when it stops the run.
function Write-WatchStopRequest([string]$Folder, [string]$Why) {
    [IO.File]::WriteAllText((Join-Path $Folder $WatchdogStopFile), "$Why`n", [Text.UTF8Encoding]::new($false))
}

# Says in the run's watch folder, when it has one, that the run has taken its stop ($WatchdogStopTakenFile), so that its
# watchdog ends the calls that it waited for only now (Stop-WatchedRun).
function Write-WatchStopTaken {
    $folder = Get-WatchFolder
    if ($folder) { [IO.File]::WriteAllText((Join-Path $folder $WatchdogStopTakenFile), "taken
", [Text.UTF8Encoding]::new($false)) }
}

# The reason of the stop request in the file $Path (Write-WatchStopRequest).
function Read-WatchStopRequest([string]$Path) {
    $why = try { [IO.File]::ReadAllText($Path).Trim() } catch { '' }
    if ($why) { $why } else { 'a stop was asked' }
}

# The task that reads the next line from the console's input (KestrelWatch.LineReader).
function Get-ConsoleLine {
    Initialize-WatchNative
    [KestrelWatch.LineReader]::Next()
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

# The child's side --------------------------------------------------------------------------------------------------------

# Runs the watched run's command $Command (Format-WatchedCommand) in the child process (scripts\lib\WatchedRun.ps1) and
# returns its exit code. The command runs in a runspace of its own on this console's host, so that its output, prompts
# and Write-Host lines are as in a script run from a prompt, and so that a stop can unwind it as Ctrl+C does. This process
# first joins the job $JobName (Start-WatchedRun), and then waits for the command and for the reasons to stop it
# (Wait-WatchedCommand): the watchdog's stop request, the end of the watchdog's process $WatchdogId, or a stop of this
# process itself, such as Ctrl+C, which reaches this runspace and not the command's. Every stop goes through
# Stop-WatchedCommand. A command that a stop ended gives 1.
function Invoke-WatchedCommand([string]$Command, [int]$WatchdogId, [string]$JobName, [int]$GraceSeconds) {
    $job = [IntPtr]::Zero
    if ($JobName) {
        try {
            Initialize-WatchNative
            $job = [KestrelWatch.Job]::Join($JobName)
            [KestrelWatch.Job]::ReleaseAtExit($job)
        } catch {
            Write-Warning "The watched run could not join its job ($($_.Exception.Message)), so if its watchdog dies, nothing ends what its own stop leaves."
        }
    }
    $watchdog = Get-WatchdogProcess -Id $WatchdogId
    $runspace = [runspacefactory]::CreateRunspace($Host)
    $runspace.Open()
    $shell = [PowerShell]::Create()
    $shell.Runspace = $runspace
    try {
        $null = $shell.AddScript($Command)
        $null = $shell.AddCommand('Out-Default')
        $shell.Commands.Commands[0].MergeMyResults('Error', 'Output')
        $invocation = $shell.BeginInvoke()
        $reason = 'this process was stopped, as by Ctrl+C'
        try {
            $reason = Wait-WatchedCommand -Invocation $invocation -Watchdog $watchdog
        } finally {
            if (-not $invocation.IsCompleted) {
                Stop-WatchedCommand -Shell $shell -Reason $reason -Watchdog $watchdog -Job $job -GraceSeconds $GraceSeconds
                # After a stop of this process, PowerShell runs no statement after this block, and would end it with 0.
                $Host.SetShouldExit(1)
            }
        }
        # The command's errors were shown already, through its host.
        try { $null = $shell.EndInvoke($invocation) } catch { Write-Verbose "The command ended with: $($_.Exception.Message)" }
        $code = $runspace.SessionStateProxy.GetVariable('WatchedCode')
        if ($null -eq $code) { 1 } else { [int]$code }
    } finally {
        $shell.Dispose()
        $runspace.Dispose()
        # The command has ended, normally or through a stop that ended: the processes that it left, such as a Gradle
        # daemon, stay.
        if ($job -ne [IntPtr]::Zero) { [KestrelWatch.Job]::Release($job) }
    }
}

# The process of the watchdog with the ID $Id, or $null without one. A process with that ID that started after this one is
# another process that took the ID of a watchdog that had ended already, so that counts as an ended watchdog.
function Get-WatchdogProcess([int]$Id) {
    if (-not $Id) { return $null }
    $process = Get-Process -Id $Id -ErrorAction SilentlyContinue
    if ($process -and $process.StartTime -le (Get-Process -Id $PID).StartTime) {
        # The handle keeps HasExited true for this process, also once Windows gives its ID to another one.
        $null = $process.Handle
        return $process
    }
    [pscustomobject]@{ HasExited = $true }
}

# Waits until the command's invocation $Invocation has ended, and returns $null then; or returns why the command must stop:
# the watchdog's stop request (its file in the run's watch folder) or the end of the watchdog's process $Watchdog.
function Wait-WatchedCommand($Invocation, $Watchdog) {
    $folder = Get-WatchFolder
    $stopFile = if ($folder) { Join-Path $folder $WatchdogStopFile } else { $null }
    while (-not $Invocation.IsCompleted) {
        if ($stopFile -and (Test-Path -LiteralPath $stopFile)) { return (Read-WatchStopRequest $stopFile) }
        if ($Watchdog -and $Watchdog.HasExited) { return 'its watchdog has ended' }
        $null = $Invocation.AsyncWaitHandle.WaitOne(250)
    }
    $null
}

# Stops the command that runs in $Shell, as Ctrl+C would, and waits until its finally blocks have run. When the watchdog
# $Watchdog has ended, by then or meanwhile, the stop has $GraceSeconds; after that it closes this process's handle of
# the job $Job, which ends every process of the run, this one too, because the watchdog's handle is gone. Without the job
# it ends this process's own tree. It waits with .NET's waits, which a stop of this process does not end.
function Stop-WatchedCommand($Shell, [string]$Reason, $Watchdog, [IntPtr]$Job, [int]$GraceSeconds) {
    Write-Host "Kestrel's watchdog: the run stops, because $Reason; its finally blocks run now."
    $stopping = $Shell.BeginStop($null, $null)
    # Only now may the watchdog end the call that the command waits for: a stop that came after the call's end would cut
    # the finally blocks that the call's end let start.
    Write-WatchStopTaken
    $deadline = $null
    while (-not $stopping.IsCompleted) {
        if (-not $deadline -and $Watchdog -and $Watchdog.HasExited) { $deadline = [DateTime]::UtcNow.AddSeconds($GraceSeconds) }
        if ($deadline -and [DateTime]::UtcNow -gt $deadline) {
            Write-Host "Kestrel's watchdog: the run did not stop within $GraceSeconds s of its watchdog's end, so it ends its processes."
            if (-not (Test-KestrelWindows)) {
                # The native supervisor normally enforces this deadline. Its own abrupt death leaves
                # the worker as the leader of the isolated process group.
                Invoke-LinuxProcessQuery 'end-worker-group' @("$PID")
                [Environment]::Exit(1)
            }
            if ($Job -ne [IntPtr]::Zero) { [KestrelWatch.Job]::Kill($Job) }
            foreach ($process in @(Get-ProcessTree -Processes (Get-CimInstance Win32_Process -OperationTimeoutSec $WatchdogQuerySeconds) -Id $PID) | Select-Object -Skip 1) {
                Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue
            }
            [Environment]::Exit(1)
        }
        $null = $stopping.AsyncWaitHandle.WaitOne(250)
    }
}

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
        Acknowledge = [TimeSpan]::FromSeconds($WatchdogAcknowledgeSeconds)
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

# The PowerShell command that runs the script $Script with $Parameters (a script's $PSBoundParameters) and leaves in
# $WatchedCode the exit code that the script leaves, as a call of the script from a prompt leaves it in $LASTEXITCODE,
# or 1 when the script ends with an error (Invoke-WatchedCommand reads it).
function Format-WatchedCommand([string]$Script, [System.Collections.IDictionary]$Parameters) {
    $words = @(foreach ($name in @($Parameters.Keys)) { "-${name}:$(ConvertTo-WatchLiteral $Parameters[$name])" })
    $call = (@("& $(ConvertTo-WatchLiteral $Script)") + $words) -join ' '
    "`$global:WatchedCode = 1; try { `$global:LASTEXITCODE = 0; $call; `$global:WatchedCode = `$LASTEXITCODE } catch { [Console]::Error.WriteLine((`$_ | Out-String)); `$global:WatchedCode = 1 }"
}

# A new run log in $Folder for the script $Script: <script>-<time>-<this process's ID>.log, with -2, -3 and so on after
# the ID when this process started another run of the script in the same second. It first deletes the old runs'
# files (Remove-OldRunLogs).
function New-RunLogPath([string]$Script, [string]$Folder) {
    New-Item -ItemType Directory -Force -Path $Folder | Out-Null
    Remove-OldRunLogs -Folder $Folder -Now ([DateTime]::UtcNow)
    $base = Join-Path (Resolve-Path -LiteralPath $Folder).ProviderPath ('{0}-{1}-{2}' -f [IO.Path]::GetFileNameWithoutExtension($Script),
        (Get-Date).ToString('yyyyMMdd-HHmmss', [Globalization.CultureInfo]::InvariantCulture), $PID)
    $path = "$base.log"
    for ($number = 2; (Test-Path -LiteralPath $path) -or (Test-Path -LiteralPath "$path.watch"); $number++) { $path = "$base-$number.log" }
    $path
}

# The runs in the run-log folder $Folder: each run's log and its files beside it (<run log>.watch, .checks.txt,
# .stall.txt and .reviewed), by the log's name, which New-RunLogPath gives.
function Get-RunLogs([string]$Folder) {
    $files = @(Get-ChildItem -LiteralPath $Folder -Force -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^(.+-\d{8}-\d{6}-\d+(-\d+)?\.log)(\.(watch|checks\.txt|stall\.txt|reviewed))?$' })
    foreach ($group in @($files | Group-Object { $_.Name -replace '^(.+-\d{8}-\d{6}-\d+(-\d+)?\.log).*$', '$1' })) {
        $log = @($group.Group | Where-Object { $_.Name -eq $group.Name }) | Select-Object -First 1
        $time = if ($log) { $log.LastWriteTimeUtc } else { ($group.Group | Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1).LastWriteTimeUtc }
        [pscustomobject]@{
            Name = $group.Name; Items = @($group.Group); Time = $time
            Stalled = @($group.Group | Where-Object { $_.Name -eq "$($group.Name).stall.txt" }).Count -gt 0
            Reviewed = @($group.Group | Where-Object { $_.Name -eq "$($group.Name).reviewed" }).Count -gt 0
        }
    }
}

# Deletes the files of the old runs in $Folder: those older than $WatchdogKeepDays days at $Now (UTC) that are not
# among the newest $WatchdogKeepRuns runs. A stalled run's files stay until a file <run log>.reviewed says that its
# evidence was read, and so does a run that still runs, whose log is no older than that.
function Remove-OldRunLogs([string]$Folder, [DateTime]$Now) {
    $runs = @(Get-RunLogs -Folder $Folder | Sort-Object Time -Descending)
    foreach ($run in @($runs | Select-Object -Skip $WatchdogKeepRuns)) {
        if (($Now - $run.Time).TotalDays -lt $WatchdogKeepDays -or ($run.Stalled -and -not $run.Reviewed)) { continue }
        foreach ($item in $run.Items) { Remove-Item -LiteralPath $item.FullName -Recurse -Force -ErrorAction SilentlyContinue }
    }
}

# Starts the PowerShell command $Command in this PowerShell's program, as a child process on this console, with
# KESTREL_WATCH_LOG set to $LogPath and its output, the error output too and that of every program that it starts,
# written to $LogPath. cmd.exe writes the file, so a program that writes to the console directly, as java.exe and
# Gradle do, writes into the log too; the child keeps the console's input, so the owner can answer its prompts. The
# command reaches the child encoded, through scripts\lib\WatchedRun.ps1, with this process's ID as the watchdog's, the
# job $JobName and the grace period $GraceSeconds (Invoke-WatchedCommand). Returns the process of cmd.exe, whose exit
# code is the command's.
function Start-WatchedChild([string]$Command, [string]$LogPath, [string]$JobName, [int]$GraceSeconds) {
    $shell = (Get-Process -Id $PID).Path
    $launcher = Join-Path $PSScriptRoot 'WatchedRun.ps1'
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($Command))
    if (-not (Test-KestrelWindows)) {
        $info = New-LinuxLaunchInfo @('supervise', "$PID", "$GraceSeconds", $shell, '-NoProfile', '-File', $launcher,
            '-EncodedCommand', $encoded, '-GraceSeconds', "$GraceSeconds")
        $info.EnvironmentVariables[$WatchdogLogVariable] = $LogPath
        return [Diagnostics.Process]::Start($info)
    }
    # cmd.exe would read these characters in the command line that it runs.
    foreach ($path in $LogPath, $shell, $launcher) { if ($path -match '[%^&|<>"!]') { throw "The watchdog cannot run with the path $path, which cmd.exe would change." } }
    $arguments = '/d /s /c ""{0}" -NoProfile -ExecutionPolicy Bypass -File "{1}" -EncodedCommand {2} -WatchdogId {3} -JobName {4} -GraceSeconds {5} > "{6}" 2>&1"' -f
        $shell, $launcher, $encoded, $PID, $JobName, $GraceSeconds, $LogPath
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

# Starts the watched run of $Script with $Parameters, its log in $LogFolder, and the grace period of $Timing, and returns
# the run: the script, the log, the folder of its notices, the paths of its evidence and its journal of checks, its job
# (a kill-on-close job object, which the child joins; Close-WatchedRun releases it, and so does this process's normal
# end) and its process.
function Start-WatchedRun([string]$Script, [System.Collections.IDictionary]$Parameters, [string]$LogFolder, $Timing) {
    Assert-DeviceHost -Operation 'Starting a watched device run'
    $log = New-RunLogPath -Script $Script -Folder $LogFolder
    $folder = "$log.watch"
    New-Item -ItemType Directory -Path $folder | Out-Null
    $jobName = ''
    $job = [IntPtr]::Zero
    if (Test-KestrelWindows) {
        Initialize-WatchNative
        $jobName = "KestrelWatch-$([guid]::NewGuid().ToString('N'))"
        $job = [KestrelWatch.Job]::Create($jobName)
        [KestrelWatch.Job]::ReleaseAtExit($job)
    }
    try {
        $process = Start-WatchedChild -Command (Format-WatchedCommand -Script $Script -Parameters $Parameters) -LogPath $log -JobName $jobName `
            -GraceSeconds ([int][math]::Ceiling($Timing.Grace.TotalSeconds))
    } catch {
        if ($job -ne [IntPtr]::Zero) { [KestrelWatch.Job]::Release($job) }
        throw
    }
    [pscustomobject]@{ Script = $Script; Log = $log; Folder = $folder; Evidence = "$log.stall.txt"; Journal = "$log.checks.txt"; Job = $job; Process = $process; LinuxSupervisor = ($job -eq [IntPtr]::Zero) }
}

# Releases the run's job once its child has ended: the job no longer ends the processes that are left in it, such as a
# Gradle daemon that the run started, which other builds may use.
function Close-WatchedRun($Run) {
    if ($Run.Job -ne [IntPtr]::Zero) {
        [KestrelWatch.Job]::Release($Run.Job)
        $Run.Job = [IntPtr]::Zero
    }
}

# The entry point of every long device script (see the top of this file): runs $Script with $Parameters as a watched run
# that watches the devices $Serial, and returns the run's exit code, or $WatchdogStallExitCode when it stalled.
# $WatchIntervalMinutes and $ProofInterval are the script's own parameters (Get-WatchInterval); the log goes to
# run-logs\ in the repository of $Script.
function Invoke-WatchedRun {
    param(
        [Parameter(Mandatory = $true)][string]$Script,
        [System.Collections.IDictionary]$Parameters = @{},
        [string]$RawFolder,
        [string[]]$Serial = @(),
        [Nullable[int]]$WatchIntervalMinutes,
        [switch]$ProofInterval
    )
    # The long device scripts refuse here, at their one entry, on a host that runs no device.
    Assert-DeviceHost -Operation "scripts/$(Split-Path -Leaf $Script)"
    $timing = New-WatchTiming -Interval (Get-WatchInterval -Minutes $WatchIntervalMinutes -ProofInterval:$ProofInterval)
    # The probes use the SDK's adb.
    Use-KestrelToolchain
    $folder = Join-Path (Split-Path -Parent (Split-Path -Parent $Script)) 'run-logs'
    if ($RawFolder) { Assert-RawFolder $RawFolder }
    try {
        $run = Start-WatchedRun -Script $Script -Parameters $Parameters -LogFolder $folder -Timing $timing
        (Watch-Run -Run $run -Serial @($Serial | Where-Object { $_ } | Select-Object -Unique) -Timing $timing).ExitCode
    } finally {
        if ($RawFolder) { Remove-RawFolder $RawFolder }
    }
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
    if (-not (Test-KestrelWindows)) { return (Invoke-LinuxProcessQuery 'console' @("$port")) }
    # State 2 is Listen; the query has a time limit, as Get-NetTCPConnection would not.
    $listener = @(Get-CimInstance -Namespace root/StandardCimv2 -ClassName MSFT_NetTCPConnection -Filter "LocalPort = $port AND State = 2" `
            -OperationTimeoutSec $WatchdogQuerySeconds -ErrorAction SilentlyContinue) | Select-Object -First 1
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

# The helper emits one JSON object per process; an unreadable host is a fault, never an empty process table.
function Invoke-LinuxProcessQuery([string]$Operation, [string[]]$Words = @()) {
    $records = & python3 -I (Join-Path $PSScriptRoot 'WatchedRunProc.py') $Operation @Words
    if ($LASTEXITCODE -ne 0) { throw "The Linux process query '$Operation' failed with exit code $LASTEXITCODE." }
    foreach ($record in $records) { $record | ConvertFrom-Json }
}

function New-LinuxLaunchInfo([string[]]$Words) {
    $info = [Diagnostics.ProcessStartInfo]::new('python3')
    $info.UseShellExecute = $false
    $info.WorkingDirectory = (Get-Location -PSProvider FileSystem).ProviderPath
    foreach ($word in (@('-EsB', (Join-Path $PSScriptRoot 'WatchedRunLinux.py')) + $Words)) { $info.ArgumentList.Add($word) }
    $info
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
        if ($reading.Emulator -and $reading.Emulator.Unobservable) {
            return [pscustomobject]@{ Signal = 'watchdog-fault'; Serial = $reading.Serial; Detail = $reading.Emulator.Text }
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
                $qemu = if (-not $reading.Emulator) { '' } elseif ($reading.Emulator.Suspended) { ', qemu suspended' } elseif ($reading.Emulator.Unobservable) { ', qemu not observable' } else { ', qemu not suspended' }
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

# Reads the run log $Path as it grows, for Send-WatchOutput: Read, the bytes read so far; Grew, when it last grew. With
# $Shown, Send-WatchOutput writes the number of bytes that it has shown into that file (Wait-WatchShown).
function New-WatchTail([string]$Path, [string]$Shown) {
    [pscustomobject]@{
        Path = $Path; Shown = $Shown; Stream = $null; Decoder = [Console]::OutputEncoding.GetDecoder(); Buffer = New-Object byte[] 65536
        Read = [long]0; Grew = $null; LineEnded = $true; ShownWritten = [long]-1
    }
}

# Shows on the console, through $Echo, what the run wrote to its log since the last call, and writes the number of bytes
# shown so far into the file $Tail.Shown when it has one.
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
    if ($Tail.Shown -and $Tail.ShownWritten -ne $Tail.Read) {
        # While the run reads the file, the write fails, and the next call writes it.
        try {
            [IO.File]::WriteAllText($Tail.Shown, "$($Tail.Read)")
            $Tail.ShownWritten = $Tail.Read
        } catch [System.IO.IOException] {
            Write-Verbose "The count of the bytes shown waits for the next call: $($_.Exception.Message)"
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
    # A fault of the watchdog has no check.
    $check = if ($Stall.Check) { $Stall.Check } else { [pscustomobject]@{ Notices = @(); Time = $null; Readings = @(); ConfirmTime = $null; Confirmation = @() } }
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
    $devices = try { "$(& $Probes.Devices)" } catch { "not read: $($_.Exception.Message)" }
    foreach ($line in @($devices -split '\r?\n')) { $lines.Add("  $line") }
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

# The processes of the run's tree, from Windows' table of processes (Get-ProcessTree), read within $WatchdogQuerySeconds.
function Get-WatchRunTree($Run) {
    if (-not (Test-KestrelWindows)) {
        foreach ($row in Invoke-LinuxProcessQuery 'tree' @("$($Run.Process.Id)", $Run.Folder)) {
            $row | Add-Member -NotePropertyMembers @{ Supervisor = $Run.Process.Id; WatchFolder = $Run.Folder } -PassThru
        }
        return
    }
    @(Get-ProcessTree -Processes (Get-CimInstance Win32_Process -OperationTimeoutSec $WatchdogQuerySeconds) -Id $Run.Process.Id)
}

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

# Asks the run to stop: the file 'stop' in its watch folder, which its child reads (Wait-WatchedCommand), and which
# unwinds its script as Ctrl+C does.
function Request-WatchedStop($Run, [string]$Why) { Write-WatchStopRequest -Folder $Run.Folder -Why "its watchdog asked it to stop ($Why)" }

# The processes at the end of the run's tree now (Get-WatchLeaves), or none when the table of processes could not be read.
function Get-WatchStopLeaves($Run) {
    try { @(Get-WatchLeaves -Tree (Get-WatchRunTree $Run) -RootId $Run.Process.Id) } catch { @() }
}

# Whether one of the devices $Serial fails the device check now (Get-WatchHealthFailure); a probe that throws counts as
# no failure, so that only a device that is known not to answer gets the run's new calls ended.
function Test-WatchDeviceFailing([string[]]$Serial, $Probes) {
    if (-not $Serial) { return $false }
    try { $null -ne (Get-WatchHealthFailure @(Read-WatchHealth -Serial $Serial -Probes $Probes)) } catch { $false }
}

# Ends the process $Process of the run's tree by its ID, and returns its name and ID for the record. Stop-Process only asks
# Windows to end it, so it waits, at most $WatchdogEndMilliseconds, until the process is gone: a caller that reads the
# tree or returns right after it must not find the process still there.
function Stop-WatchProcess($Process) {
    if ($Process.Supervisor) {
        $ended = Invoke-LinuxProcessQuery 'end-leaf' @("$($Process.Supervisor)", $Process.WatchFolder, "$($Process.ProcessId)", "$($Process.StartTicks)")
        if ($ended) { "$($Process.Name) ($($Process.ProcessId))" }
        return
    }
    $handle = Get-Process -Id ([int]$Process.ProcessId) -ErrorAction SilentlyContinue
    if ($handle) {
        Stop-Process -Id ([int]$Process.ProcessId) -Force -ErrorAction SilentlyContinue
        $null = $handle.WaitForExit($WatchdogEndMilliseconds)
    }
    "$($Process.Name) ($($Process.ProcessId))"
}

function Read-LinuxWatchCleanup($Run) {
    $report = [IO.File]::ReadAllText((Join-Path $Run.Folder 'cleanup.json')) | ConvertFrom-Json
    if ($report.Error) { throw "$($report.Error)" }
    if ($report.Orderly -isnot [bool] -or $null -eq $report.Killed) { throw 'Incomplete cleanup report from the Linux supervisor.' }
    $report
}

# Ends the run's whole tree, by ID, children before their parents, but no emulator. Returns Killed and Spared.
function Stop-WatchedTree($Run) {
    if (-not (Test-KestrelWindows)) {
        [IO.File]::WriteAllText((Join-Path $Run.Folder 'force'), 'end the owned processes')
        if (-not $Run.Process.WaitForExit($WatchdogEndMilliseconds)) { throw 'The Linux supervisor did not finish forced cleanup.' }
        $report = Read-LinuxWatchCleanup $Run
        return [pscustomobject]@{ Killed = @($report.Killed); Spared = @() }
    }
    $killed = [System.Collections.Generic.List[string]]::new()
    $spared = [System.Collections.Generic.List[string]]::new()
    $tree = @(try { Get-WatchRunTree $Run } catch { @([pscustomobject]@{ ProcessId = $Run.Process.Id; Name = 'cmd.exe' }) })
    # Children before their parents, so that no parent starts a new child meanwhile.
    [array]::Reverse($tree)
    foreach ($process in $tree) {
        if (Test-EmulatorImage $process) { $spared.Add("$($process.Name) ($($process.ProcessId))"); continue }
        $killed.Add((Stop-WatchProcess $process))
    }
    $null = $Run.Process.WaitForExit($WatchdogEndMilliseconds)
    [pscustomobject]@{ Killed = @($killed); Spared = @($spared) }
}

# Whether the run has taken its stop: its child wrote $WatchdogStopTakenFile into the run's watch folder after it began
# the stop of the command (Stop-WatchedCommand).
function Test-WatchStopTaken($Run) { Test-Path -LiteralPath (Join-Path $Run.Folder $WatchdogStopTakenFile) }

# The processes of $Calls, read at the stall, that still run as the same processes: their ID with the same start time in
# the run's tree now, so that a process that took the ID of one that ended is spared, as is every process that started
# after the stall, such as a call of a finally block. None when the table of processes could not be read.
function Select-WatchStalledCalls($Run, $Calls) {
    $now = @(try { Get-WatchRunTree $Run } catch { @() })
    foreach ($call in @($Calls)) {
        if (@($now | Where-Object { $_.ProcessId -eq $call.ProcessId -and $_.CreationDate -eq $call.CreationDate -and $_.StartTicks -eq $call.StartTicks }).Count -gt 0) { $call }
    }
}

# Stops the stalled run. It reads the processes at the end of the run's tree (Get-WatchLeaves), the calls that the run
# waits for at the stall, such as adb on a frozen device or Gradle, which no stop of PowerShell ends; asks the run to stop
# (Request-WatchedStop), which unwinds its script; waits, for at most $Timing.Acknowledge, until the run has taken the stop
# (Test-WatchStopTaken), and only then ends, by ID, those calls that still run (Select-WatchStalledCalls). In that order a
# call's end lets the script go on only into its stop, whose finally blocks run whole: a call that ended before the run
# took its stop would let a finally block start, which the stop would then cut. Then the run's finally blocks put the device back, under
# their own limits: every $Timing.Round the watchdog checks the devices $Serial with $Probes, and only while one of them
# fails that check (Test-WatchDeviceFailing) it also ends each new process at the end of the tree that has been there
# for $Timing.Leaf, because a call to a device that does not answer would wait for its whole limit. With $Interrupted,
# after a stop such as Ctrl+C, which reached the run too, it ends no process at the end of the tree. When the run has
# not ended after $Timing.Grace, it ends the run's whole tree (Stop-WatchedTree). Returns what happened: EndedItself (so
# its finally blocks ran), Seconds, ExitCode, Ended (ended at the stall), EndedLater (ended while the device failed),
# Killed (ended after the grace) and Spared (emulators in the tree, left running).
function Stop-WatchedRun($Run, $Tail, [scriptblock]$Echo, $Timing, [string[]]$Serial = @(), $Probes, [switch]$Interrupted) {
    $started = [DateTime]::UtcNow
    $deadline = $started + $Timing.Grace
    $ended = [System.Collections.Generic.List[string]]::new()
    $endedLater = [System.Collections.Generic.List[string]]::new()
    $stalledCalls = @(if (-not $Interrupted) { Get-WatchStopLeaves $Run })
    Request-WatchedStop -Run $Run -Why $(if ($Interrupted) { 'the watchdog was stopped' } else { 'the run stalled' })
    if ($stalledCalls.Count -gt 0) {
        $taken = $started + $Timing.Acknowledge
        while (-not (Test-WatchStopTaken $Run) -and -not (Wait-WatchedProcess -Run $Run -Tail $Tail -Echo $Echo -Until ([DateTime]::UtcNow + $Timing.Poll) -Poll $Timing.Poll) -and
            [DateTime]::UtcNow -lt $taken) { }
        foreach ($call in Select-WatchStalledCalls -Run $Run -Calls $stalledCalls) {
            $name = Stop-WatchProcess $call
            if ($name) { $ended.Add($name) }
        }
    }
    $seen = @{}
    while (-not $Run.Process.HasExited -and [DateTime]::UtcNow -lt $deadline) {
        $until = [DateTime]::UtcNow + $Timing.Round
        if ($deadline -lt $until) { $until = $deadline }
        if ((Wait-WatchedProcess -Run $Run -Tail $Tail -Echo $Echo -Until $until -Poll $Timing.Poll) -or $Interrupted) { continue }
        if (-not (Test-WatchDeviceFailing -Serial $Serial -Probes $Probes)) {
            $seen.Clear()
            continue
        }
        $now = [DateTime]::UtcNow
        foreach ($leaf in Get-WatchStopLeaves $Run) {
            $key = "$($leaf.ProcessId)/$($leaf.CreationDate.Ticks)/$($leaf.StartTicks)"
            if (-not $seen.ContainsKey($key)) { $seen[$key] = $now; continue }
            if ($now - $seen[$key] -ge $Timing.Leaf) {
                $name = Stop-WatchProcess $leaf
                if ($name) { $endedLater.Add($name) }
                $seen.Remove($key)
            }
        }
    }
    $endedItself = $Run.Process.HasExited
    $tree = if ($endedItself) { [pscustomobject]@{ Killed = @(); Spared = @() } } else { Stop-WatchedTree $Run }
    $unverified = if ($endedItself -and $Run.LinuxSupervisor) {
        try {
            $report = Read-LinuxWatchCleanup $Run
            if (-not $report.Orderly) {
                $tree.Killed = $report.Killed
                'the worker ended without completing its runspace; its restores are not verified'
            }
        } catch { 'the Linux supervisor ended without verifiable cleanup; its restores are not verified' }
    }
    Send-WatchOutput -Tail $Tail -Echo $Echo
    [pscustomobject]@{
        EndedItself = ($endedItself -and -not $unverified); Unverified = $unverified; Seconds = [math]::Round(([DateTime]::UtcNow - $started).TotalSeconds)
        ExitCode = $(if ($endedItself) { $Run.Process.ExitCode }); Ended = @($ended); EndedLater = @($endedLater)
        Killed = @($tree.Killed); Spared = @($tree.Spared)
    }
}

# What the stop did, in words, for the console, the evidence and the alert.
function Format-WatchStop($Stop) {
    $parts = @('it asked the run to stop')
    if ($Stop.Ended) { $parts += "it ended $($Stop.Ended -join ', ') at the end of the run's tree" }
    if ($Stop.EndedLater) { $parts += "while the device did not answer, it ended the run's later calls $($Stop.EndedLater -join ', ')" }
    if ($Stop.Unverified) {
        $parts += $Stop.Unverified
        if ($Stop.Killed) { $parts += "the supervisor ended $($Stop.Killed -join ', ')" }
    } elseif ($Stop.EndedItself) {
        $parts += "the run ended by itself $($Stop.Seconds) s after the stop began, with exit code $($Stop.ExitCode), so its finally blocks ran; its last lines say what it put back"
    } else {
        $parts += "the run did not end within the grace period, so the watchdog ended its process tree ($($Stop.Killed -join ', ')), and the finally blocks that were still to run, with what they put back, did not run"
    }
    if ($Stop.Spared) { $parts += "it left the emulator processes $($Stop.Spared -join ', ') running" }
    "The watchdog's stop: $($parts -join '; ')."
}

# Handles the stall $Stall of the run: the evidence, the line STALLED and the alert, the stop, and the stop's record in
# the evidence and the alert. A part that fails does not keep the later parts from running: the evidence then names the
# failure, and a stop that fails ends the run's tree.
function Complete-WatchStall($Run, $Stall, [string[]]$Serial, $Timing, $Tail, [scriptblock]$Echo, $Probes) {
    try {
        Write-WatchEvidence -Run $Run -Stall $Stall -Serial $Serial -Timing $Timing -Tail $Tail -Probes $Probes
    } catch {
        [IO.File]::WriteAllText($Run.Evidence, "Kestrel's watchdog found a stalled run at $(Format-WatchTime ([DateTime]::UtcNow)).`nsignal: $(Format-WatchStall $Stall): $($Stall.Detail)`nThe rest of the evidence could not be written: $($_.Exception.Message)`n", [Text.UTF8Encoding]::new($false))
    }
    Write-WatchLine $Tail $Echo "STALLED: $(Format-WatchStall $Stall); evidence: $($Run.Evidence)"
    $alert = $null
    try { $alert = Write-WatchAlert -Run $Run -Stall $Stall } catch { Write-WatchLine $Tail $Echo "Kestrel's watchdog could not write the alert: $($_.Exception.Message)" }
    Write-WatchLine $Tail $Echo "Kestrel's watchdog: $($Stall.Detail). It stops the run, which may take $(Format-WatchSpan $Timing.Grace); don't run it again before the cause is known."
    try {
        $record = Format-WatchStop (Stop-WatchedRun -Run $Run -Tail $Tail -Echo $Echo -Timing $Timing -Serial $Serial -Probes $Probes)
    } catch {
        $fault = $_.Exception.Message
        try {
            $tree = Stop-WatchedTree $Run
            $record = "The watchdog's stop failed ($fault), so it ended the run's process tree ($($tree.Killed -join ', ')), and the finally blocks that were still to run did not run."
        } catch {
            if (-not $Run.LinuxSupervisor) { throw }
            $record = "The watchdog's stop failed ($fault); the Linux supervisor's cleanup could not be verified ($($_.Exception.Message))."
        }
    }
    $after = @(Get-FileTail -Path $Run.Log -Count $WatchdogTailLines)
    [IO.File]::AppendAllText($Run.Evidence, "$record`nthe run log's last $WatchdogTailLines lines after the stop:`n$((@($after | ForEach-Object { "| $_" }) -join "`n"))`n", [Text.UTF8Encoding]::new($false))
    if ($alert) { [IO.File]::AppendAllText($alert, "$record`n", [Text.UTF8Encoding]::new($false)) }
    Write-WatchLine $Tail $Echo $record
}

# Watches the run $Run (Start-WatchedRun) until it ends: shows its output, checks it every $Timing.Interval
# (Invoke-WatchCheck) with the devices $Serial and the probes $Probes, and handles a stall (Complete-WatchStall). A check
# that throws is a fault of the watchdog, which it handles as a stall with the signal watchdog-fault. Returns ExitCode,
# the run's or $WatchdogStallExitCode, and Stall. When this function is stopped itself, as by Ctrl+C, which reaches the
# run too, it gives the run the grace period to end, and then ends its tree. It releases the run's job as soon as the run
# has ended (Close-WatchedRun), and in its finally block too; a finally block that a second Ctrl+C cuts short leaves that to
# the release at the process's end (KestrelWatch.Job.ReleaseAtExit).
function Watch-Run {
    param(
        [Parameter(Mandatory = $true)]$Run,
        [string[]]$Serial = @(),
        [Parameter(Mandatory = $true)]$Timing,
        $Probes = (New-WatchProbes),
        [scriptblock]$Echo = { param($Text) Write-Host -NoNewline $Text }
    )
    $tail = New-WatchTail $Run.Log (Join-Path $Run.Folder $WatchdogShownFile)
    $state = [pscustomobject]@{ Progress = $null; Silent = 0 }
    try {
        $devices = if ($Serial) { $Serial -join ', ' } else { 'no device' }
        Write-WatchLine $tail $Echo "Kestrel's watchdog: the run's log is $($Run.Log); it checks the run and $devices every $(Format-WatchSpan $Timing.Interval)."
        $state.Progress = Get-WatchProgress -LogBytes 0 -Notices @()
        while (-not (Wait-WatchedProcess -Run $Run -Tail $tail -Echo $Echo -Until ([DateTime]::UtcNow + $Timing.Interval) -Poll $Timing.Poll)) {
            try {
                $stall = Invoke-WatchCheck -Run $Run -Serial $Serial -State $state -Timing $Timing -Tail $tail -Echo $Echo -Probes $Probes
            } catch [System.Management.Automation.PipelineStoppedException] {
                throw
            } catch {
                $stall = New-WatchStall 'watchdog-fault' '' "the watchdog's check failed: $($_.Exception.Message)" $null
            }
            if ($stall) {
                Complete-WatchStall -Run $Run -Stall $stall -Serial $Serial -Timing $Timing -Tail $tail -Echo $Echo -Probes $Probes
                if ($Run.Process.HasExited) { Close-WatchedRun $Run }
                return [pscustomobject]@{ ExitCode = $WatchdogStallExitCode; Stall = $stall }
            }
        }
        Close-WatchedRun $Run
        Send-WatchOutput -Tail $tail -Echo $Echo
        Write-WatchLine $tail $Echo "Kestrel's watchdog: the run ended with exit code $($Run.Process.ExitCode); its log is $($Run.Log)."
        [pscustomobject]@{ ExitCode = $Run.Process.ExitCode; Stall = $null }
    } finally {
        if (-not $Run.Process.HasExited) { $null = Stop-WatchedRun -Run $Run -Tail $tail -Echo $Echo -Timing $Timing -Interrupted }
        if ($tail.Stream) { $tail.Stream.Dispose() }
        Close-WatchedRun $Run
    }
}
