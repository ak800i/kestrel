# The rule for the line endings of the repository's text files: a file that git tracks as text has the line break that
# .gitattributes gives it (LF, or CRLF for *.bat and *.cmd), no other one, and ends with exactly one line break. Files
# with the attribute kestrel-generated (.gitattributes) are left out, because a tool writes them exactly as it writes
# them: Room's schemas, and their frozen copies, which must stay the same byte for byte. scripts\test-scripts.ps1 checks
# the repository with this rule, so a file that breaks it fails CI. Dot-source this file.

# The problems of the repository's text files at $Root, one line each: '<path>: <problem>'. They are the files that git
# tracks, and those that it would track (new files that .gitignore does not exclude), so that a file breaks no rule
# before its first commit. Reads the files as they are in the working tree; a tracked file that it lacks is skipped.
function Get-TextFileProblem([Parameter(Mandatory)][string]$Root) {
    $ErrorActionPreference = 'Stop'
    $listing = (& git -C $Root -c core.quotePath=false ls-files -z --eol --cached --others --exclude-standard -- . ':(exclude,attr:kestrel-generated)') -join ''
    if ($LASTEXITCODE -ne 0) { throw "git ls-files failed in $Root." }
    # git lists the new files after the tracked ones; the problems are in the order of their paths.
    $entries = [string[]]@($listing -split "`0" | Where-Object { $_ })
    [Array]::Sort($entries, [Comparison[string]] { param($a, $b) [string]::CompareOrdinal(($a -split "`t", 2)[1], ($b -split "`t", 2)[1]) })
    foreach ($entry in $entries) {
        # Each entry is '<index's line endings> <working tree's> attr/<attributes>' and a tab before the path.
        $info, $path = $entry -split "`t", 2
        # git's own test for text, of the index's copy, or of the working tree's for a new file, which has none in the
        # index: a file whose content git takes for binary has no line endings to check.
        if ($info -match '^i/-text' -or $info -match '^i/\s+w/-text') { continue }
        $file = Join-Path $Root $path
        if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { continue }
        $problem = Get-LineEndingProblem -Bytes ([IO.File]::ReadAllBytes($file)) -Crlf:($info -match '\beol=crlf\b')
        if ($problem) { "${path}: $problem" }
    }
}

# What is wrong with the line endings of a text file's $Bytes, or nothing: its line break is CRLF when $Crlf is set and
# LF otherwise, every line ends with it, and the file ends with exactly one (so it has no blank line at its end).
function Get-LineEndingProblem([byte[]]$Bytes, [switch]$Crlf) {
    if ($Bytes.Length -eq 0) { return 'it is empty, so it does not end with a line break' }
    # Latin-1 maps each byte to one character, so the string's CRs and LFs are the file's.
    $text = [Text.Encoding]::GetEncoding(28591).GetString($Bytes)
    $break = if ($Crlf) { "`r`n" } else { "`n" }
    $name = if ($Crlf) { 'CRLF' } else { 'LF' }
    if ($text.Replace($break, '').IndexOfAny([char[]]@("`r", "`n")) -ge 0) { return "it holds a line break other than $name" }
    if (-not $text.EndsWith($break)) { return "it does not end with a line break ($name)" }
    if ($text.EndsWith($break + $break)) { return "it ends with more than one line break ($name)" }
}
