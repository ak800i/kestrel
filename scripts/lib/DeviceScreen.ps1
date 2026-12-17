# What a test AVD's screen shows, saved on this computer: its screenshot and its accessibility tree, both read through
# adb's output ('adb exec-out'), so that nothing is written on the device. A 'screencap' or 'uiautomator dump' into a file
# of the device leaves that file there when a later command does not delete it: on 16 December 2026 an investigation's
# 'screencap -p /sdcard/s.png' on kestrel-api37 left a screenshot there, which Android's media store took for one of the
# owner's photos, so that the dry suite's messenger-photos refused its setup. scripts\screen.ps1 is the one way to read a
# test AVD's screen in an investigation (AGENTS.md). Dot-source scripts\lib\Kestrel.ps1 before this file.

# The longest that one read of the screen may take.
$DeviceScreenSeconds = 30

# Runs a program, such as adb, and writes its standard output, byte for byte, into the file $Path, which it replaces;
# waits at most $TimeoutSeconds for it to end, and stops it after that. PowerShell's pipes and its '>' take a native
# program's output as text, which changes a PNG's bytes, so this reads the output's stream itself. Returns an object:
# Completed, whether the program ended in time, and ExitCode, null when it did not. Its error output is dropped.
function Save-ProcessOutput([string]$FilePath, [string[]]$ArgumentList = @(), [string]$Path, [int]$TimeoutSeconds) {
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $FilePath
    $info.Arguments = ConvertTo-CommandLine $ArgumentList
    $info.WorkingDirectory = (Get-Location -PSProvider FileSystem).ProviderPath
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $file = [IO.File]::Create($Path)
    try {
        $process = [System.Diagnostics.Process]::Start($info)
        try {
            # Both streams are read while the program runs, so that a full pipe never stops it.
            $copy = $process.StandardOutput.BaseStream.CopyToAsync($file)
            $null = $process.StandardError.ReadToEndAsync()
            $completed = $process.WaitForExit($TimeoutSeconds * 1000)
            if (-not $completed) {
                try {
                    $process.Kill()
                    $null = $process.WaitForExit(5000)
                } catch {
                    Write-Verbose "Could not stop $FilePath ($($_.Exception.Message))."
                }
            }
            $copied = $copy.Wait(5000)
            [pscustomobject]@{ Completed = ($completed -and $copied); ExitCode = $(if ($completed) { $process.ExitCode } else { $null }) }
        } finally {
            $process.Dispose()
        }
    } finally {
        $file.Dispose()
    }
}

# Saves what the screen of the test AVD on $Serial shows into the folder $Folder, which it makes when it is missing:
# $Name.png, its screenshot ('screencap -p'), and, unless -NoTree, $Name.xml, its accessibility tree ('uiautomator dump
# /dev/tty'), each through 'adb exec-out' and the check of Format-TestDeviceCommand, so that it reads only the test AVD
# that Assert-TestDevice accepted and writes no file on the device. It reads only the test AVDs of
# scripts\lib\test-avds.json, never a phone. Returns the paths of the files that it saved; throws, and keeps no file of
# the read that failed, when a read fails or the device is no longer the test AVD.
function Save-DeviceScreen([string]$Serial, [string]$Folder, [string]$Name, [switch]$NoTree) {
    # Either test AVD: a screen is no owner's data that a run needs (docs\testing.md, the test AVDs).
    Assert-TestDevice -Serial $Serial -Needs clean
    if (-not $KestrelTestDevices[$Serial].Avd) { throw "Save-DeviceScreen reads only the screens of the test AVDs of scripts\lib\test-avds.json, and $Serial is none." }
    New-Item -ItemType Directory -Path $Folder -Force | Out-Null
    $adb = Get-Adb
    $png = Join-Path $Folder "$Name.png"
    $read = Save-ProcessOutput -FilePath $adb -ArgumentList @('-s', $Serial, 'exec-out', (Format-TestDeviceCommand -Serial $Serial -Command 'screencap -p')) `
        -Path $png -TimeoutSeconds $DeviceScreenSeconds
    $problem = Get-ScreenReadProblem -Serial $Serial -Read $read -Bytes ([IO.File]::ReadAllBytes($png)) -What 'screenshot' -Signature ([byte[]](0x89, 0x50, 0x4E, 0x47))
    if ($problem) {
        Remove-Item -LiteralPath $png -Force
        throw $problem
    }
    if ($NoTree) { return $png }
    $read = Invoke-TimedProcess -FilePath $adb -ArgumentList @('-s', $Serial, 'exec-out', (Format-TestDeviceCommand -Serial $Serial -Command 'uiautomator dump /dev/tty')) `
        -TimeoutSeconds $DeviceScreenSeconds
    # uiautomator writes its own line after the tree.
    $tree = ("$($read.Output)" -replace 'UI hier\w+ dumped to: /dev/tty\s*$', '')
    $problem = Get-ScreenReadProblem -Serial $Serial -Read $read -Bytes ([Text.Encoding]::UTF8.GetBytes($tree)) -What 'accessibility tree' -Signature ([Text.Encoding]::ASCII.GetBytes('<?xml'))
    if ($problem) { throw $problem }
    $xml = Join-Path $Folder "$Name.xml"
    [IO.File]::WriteAllText($xml, $tree)
    $png
    $xml
}

# Why a read of the screen of $Serial failed, or nothing when $Read ended in time with exit code 0 and its $Bytes start
# with the $Signature of the $What that it read.
function Get-ScreenReadProblem([string]$Serial, $Read, [byte[]]$Bytes, [string]$What, [byte[]]$Signature) {
    if (-not $Read.Completed) { return "The $What of $Serial did not come within $DeviceScreenSeconds s." }
    $text = [Text.Encoding]::ASCII.GetString($Bytes, 0, [Math]::Min($Bytes.Length, 64))
    if ($text.Trim() -eq 'kestrel-refused') { return "Refusing to read the screen of ${Serial}: it is no longer the test device that Assert-TestDevice accepted." }
    if ($Read.ExitCode -ne 0) { return "adb ended with exit code $($Read.ExitCode) while it read the $What of $Serial." }
    if ($Bytes.Length -lt $Signature.Length -or (Compare-Object $Signature ($Bytes[0..($Signature.Length - 1)]) -SyncWindow 0)) {
        return "$Serial gave no $What, but: $($text.Trim())"
    }
}
