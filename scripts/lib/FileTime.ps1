# Sets the times of files and folders without the share conflict of Windows PowerShell 5.1. Dot-source this file.
#
# .NET Framework, under Windows PowerShell 5.1, opens an item for GENERIC_WRITE to set its time, and shares a folder's
# handle only for writes and deletes: so the set fails with "being used by another process" while any other handle holds
# the folder open for reading, as a watcher of the folder does, and while another handle reads a file without sharing
# writes. Some program on this computer opens new folders so, at random: that made the Remove-OldRunLogs test of
# Watchdog.Tests.ps1 fail once (2026-12-06), at the time of a new run's .watch folder. .NET 8, under PowerShell 7, asks
# only for FILE_WRITE_ATTRIBUTES, which no sharing mode refuses, so Set-ItemWriteTimeUtc does that in both.
. "$PSScriptRoot/Host.ps1"

# Compiles the helper on its first use, so that dot-sourcing this file costs nothing.
function Initialize-FileTimes {
    if ('Kestrel.FileTimes' -as [type]) { return }
    Add-Type -TypeDefinition @"
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace Kestrel {
    public static class FileTimes {
        const uint FileWriteAttributes = 0x100;
        const uint ShareAll = 0x7;
        const uint OpenExisting = 3;
        // A folder opens only with FILE_FLAG_BACKUP_SEMANTICS.
        const uint BackupSemantics = 0x02000000;

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern SafeFileHandle CreateFileW(string path, uint access, uint share, IntPtr security, uint disposition, uint flags, IntPtr template);

        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool SetFileTime(SafeFileHandle handle, IntPtr creation, IntPtr access, ref long write);

        public static void SetLastWriteTimeUtc(string path, DateTime time) {
            using (SafeFileHandle handle = CreateFileW(path, FileWriteAttributes, ShareAll, IntPtr.Zero, OpenExisting, BackupSemantics, IntPtr.Zero)) {
                if (handle.IsInvalid) throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not open " + path + " to set its write time");
                long write = time.ToFileTimeUtc();
                if (!SetFileTime(handle, IntPtr.Zero, IntPtr.Zero, ref write)) {
                    throw new Win32Exception(Marshal.GetLastWin32Error(), "Could not set the write time of " + path);
                }
            }
        }
    }
}
"@
}

# Sets the last write time of the file or folder $Path to $Time (UTC), through a handle that asks only for the right to
# write its attributes and shares everything, so that no other handle on the item makes it fail. Throws with the path
# and Windows' reason when the item cannot be opened or its time cannot be set.
function Set-ItemWriteTimeUtc([string]$Path, [DateTime]$Time) {
    $resolved = (Resolve-Path -LiteralPath $Path -ErrorAction Stop).ProviderPath
    if (-not (Test-KestrelWindows)) {
        [IO.File]::SetLastWriteTimeUtc($resolved, $Time)
        return
    }
    Initialize-FileTimes
    # ToFileTimeUtc converts a local time and takes any other as UTC.
    [Kestrel.FileTimes]::SetLastWriteTimeUtc($resolved, $Time)
}
