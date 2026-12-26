# Builds the copy of the scripts' library that the tests of a whole script run against, in a repository of the test
# drive. Dot-source it in a test file's BeforeAll.

# The files that scripts\lib\Kestrel.ps1 needs beside itself: what it dot-sources, and the registry of the test AVDs.
$KestrelLibraryFiles = @('Kestrel.ps1', 'Host.ps1', 'Watchdog.ps1', 'WatchedRunProc.py', 'WatchedRunLinux.py', 'TestAvds.ps1', 'test-avds.json', 'EmulatorCapacity.ps1')

# Copies scripts\lib\Kestrel.ps1 with the files that it needs ($KestrelLibraryFiles), and the further files of
# scripts\lib named in $Library, into <Root>\scripts\lib, which it makes, each with the library files that it dot-sources
# itself (such as Session.ps1's Oracle.ps1), so that a test never has to know a library's own dependencies.
function Copy-ScriptLibrary([string]$Root, [string[]]$Library = @()) {
    $folder = Join-Path $Root 'scripts\lib'
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    $queue = [System.Collections.Generic.Queue[string]]::new([string[]](@($KestrelLibraryFiles) + @($Library)))
    $copied = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    while ($queue.Count) {
        $file = $queue.Dequeue()
        if (-not $copied.Add($file)) { continue }
        $source = Join-Path $PSScriptRoot "..\lib\$file"
        Copy-Item -LiteralPath $source -Destination $folder
        if ($file -notlike '*.ps1') { continue }
        foreach ($line in [IO.File]::ReadAllLines((Resolve-Path -LiteralPath $source).Path)) {
            if ($line -match '^\s*\.\s+"\$PSScriptRoot[\\/]([\w.-]+\.ps1)"') { $queue.Enqueue($Matches[1]) }
        }
    }
    Use-TestLockNames -Folder $folder
}

# Gives the copy of the library in $Folder locks of its own for the emulator starts and the Gradle runs, which the library
# names machine-wide ($EmulatorStartLockName and $GradleRunLockName in EmulatorCapacity.ps1), so that a test of a whole
# script never waits for, or takes, a lock of this computer. The job locks are the copy's own already: their mutex
# belongs to the copy's lock folder (Get-JobLockMutexName).
function Use-TestLockNames([string]$Folder) {
    Add-Content -LiteralPath (Join-Path $Folder 'EmulatorCapacity.ps1') -Value @(
        "`$EmulatorStartLockName = 'Local\KestrelEmulatorStartTest-$([guid]::NewGuid().ToString('N'))'"
        "`$GradleRunLockName = 'Local\KestrelGradleRunTest-$([guid]::NewGuid().ToString('N'))'"
    )
}

# A native entry point for a PowerShell fixture, with the same argument and exit-code contract on both hosts.
function New-TestScriptLauncher([string]$Path, [string]$Script) {
    $shell = (Get-Process -Id $PID).Path
    if ([Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT) {
        [IO.File]::WriteAllText($Path, "@echo off`r`n`"$shell`" -NoProfile -ExecutionPolicy Bypass -File `"$Script`" %*`r`nexit /b %ERRORLEVEL%`r`n")
    } else {
        $quote = { param($Value) "'" + $Value.Replace("'", "'`"'`"'") + "'" }
        [IO.File]::WriteAllText($Path, "#!/bin/sh`nexec $(& $quote $shell) -NoProfile -File $(& $quote $Script) `"`$@`"`n")
        & chmod +x $Path
        if ($LASTEXITCODE -ne 0) { throw "Could not make the fixture $Path executable." }
    }
}

# Makes the copy of the library in <Root>\scripts\lib count as a device host (Test-DeviceHost), on every host, for a test
# that runs a device script against fakes of its devices, such as the fake adb. The host's own readings stay real, so
# such a test fakes those that its script reads (Set-FakeHostRoom).
function Set-FakeDeviceHost([string]$Root) {
    Add-Content -LiteralPath (Join-Path $Root 'scripts\lib\Host.ps1') -Value 'function Test-DeviceHost { $true }'
}

# Makes the copy of the library in <Root>\scripts\lib a device host (Set-FakeDeviceHost) that reads this computer's room
# for a Gradle run from files of <Root> instead (Wait-GradleMemory, before every Gradle run of Invoke-RepositoryGradle),
# so that a test of a whole script never waits for, or depends on, the emulators and the memory of the computer that runs
# it: the emulators that fake-emulators.txt names (none without it), the available memory and the commit headroom in MB
# of fake-memory.txt's two lines, and the memory and the commit in MB of the resident daemons that the run reuses from
# fake-gradle-room.txt's two lines (none without it). The guard waits no time.
function Set-FakeHostRoom([string]$Root) {
    Set-FakeDeviceHost -Root $Root
    Add-Content -LiteralPath (Join-Path $Root 'scripts\lib\EmulatorCapacity.ps1') -Value @(
        'function Get-RunningEmulatorAvds { $file = Join-Path $PSScriptRoot ''..\..\fake-emulators.txt''; if (Test-Path -LiteralPath $file) { Get-Content -LiteralPath $file } }'
        'function Read-HostMemory { $lines = @(Get-Content -LiteralPath (Join-Path $PSScriptRoot ''..\..\fake-memory.txt'')); [pscustomobject]@{ AvailableMB = [int]$lines[0]; CommitLimitMB = 73000; CommitHeadroomMB = [int]$lines[1] } }'
        'function Read-ReusableGradleRoom { $file = Join-Path $PSScriptRoot ''..\..\fake-gradle-room.txt''; $lines = if (Test-Path -LiteralPath $file) { @(Get-Content -LiteralPath $file) } else { @(0, 0) }; [pscustomobject]@{ MemoryMB = [int]$lines[0]; CommitMB = [int]$lines[1]; Daemons = $(if ([int]$lines[0]) { 2 } else { 0 }) } }'
        '$GradleMemoryWaitMinutes = 0'
    )
}
