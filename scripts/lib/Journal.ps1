# The scripts' atomic journals on this computer (plan 8D, review round 4, C2): a record that a run writes before it changes
# something, so that the next run puts back what a run that died left. It needs PowerShell 7.3: File.Move with its overwrite
# argument and ConvertFrom-Json -AsHashtable are not in Windows PowerShell 5.1.
#Requires -Version 7.3

# Writes $Text whole into "$Path.next", flushes it to the disk (FileStream.Flush($true), which calls FlushFileBuffers), and
# then puts it in $Path's place with [System.IO.File]::Move($next, $Path, $true): one MoveFileEx call with
# MOVEFILE_REPLACE_EXISTING between two names of the same folder, so of the same volume, which NTFS performs as one
# logged rename of the directory entry: a reader, or the next run after a crash, finds the old file or the new one whole,
# never a part and never none. Move-Item -Force is not used: it promises no single replacing move (it may remove the target
# first), so a crash between the two could leave no record.
function Write-AtomicFile([string]$Path, [string]$Text) {
    $folder = Split-Path -Parent $Path
    if ($folder) { New-Item -ItemType Directory -Force -Path $folder | Out-Null }
    $next = "$Path.next"
    $stream = [System.IO.File]::Open($next, [System.IO.FileMode]::Create, [System.IO.FileAccess]::Write, [System.IO.FileShare]::None)
    try {
        $bytes = [System.Text.UTF8Encoding]::new($false).GetBytes($Text)
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush($true)
    } finally {
        $stream.Dispose()
    }
    [System.IO.File]::Move($next, $Path, $true)
}

# The accessibility settings' baseline (Get-AccessibilitySettings' names and values), kept in $Path from before a run's
# first change until Restore-AccessibilityBaseline verified them as before.
function Save-AccessibilityBaseline([string]$Path, $Settings) {
    Write-AtomicFile -Path $Path -Text (ConvertTo-Json -InputObject $Settings -Depth 3)
}

# The saved baseline as Restore-AccessibilitySettings takes it (a dictionary with Contains and Keys), or nothing.
function Read-AccessibilityBaseline([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return $null }
    Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json -AsHashtable
}

# Puts back the baseline in $Path, when there is one, and deletes the file only once Restore-AccessibilitySettings says
# that everything is back. Returns whether nothing is left to put back.
function Restore-AccessibilityBaseline([string]$Serial, [string]$Path) {
    $saved = Read-AccessibilityBaseline -Path $Path
    if ($null -eq $saved) { return $true }
    if (-not (Restore-AccessibilitySettings -Serial $Serial -Saved $saved)) { return $false }
    Remove-Item -LiteralPath $Path
    $true
}
