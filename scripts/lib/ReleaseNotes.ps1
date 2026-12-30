# The release notes of Kestrel's releases (design spec, sections 17 and 18.6; docs\release-checklist.md). The notes of
# version <x.y.z> are docs\release-notes\<x.y.z>.md, which .github\workflows\release.yml publishes as the GitHub release's
# text, also for the pre-releases of that version, such as v1.1.0-rc.1.

# The notes file of a release tag, such as v1.1.0 or v1.1.0-rc.1, below the repository's folder $Root.
function Get-ReleaseNotesPath([string]$Tag, [string]$Root) {
    if ($Tag -notmatch '^v(\d+\.\d+\.\d+)(-[0-9A-Za-z.-]+)?$') { throw "'$Tag' is not a release tag such as v1.1.0 or v1.1.0-rc.1." }
    Join-Path (Join-Path (Join-Path $Root 'docs') 'release-notes') "$($Matches[1]).md"
}

# Only the checkout at release time can verify the version of a new gap. Later, only its closing version remains.
function Get-ReleaseNotesProblem([string]$Text, [string]$Gaps, [string]$Version) {
    $address = 'https://github.com/ak800i/kestrel/blob/main/docs/known-gaps.md'
    $linked = $false
    $known = @{}
    foreach ($entry in $Gaps -split '\r?\n') {
        if ($entry -cmatch '^- \*\*(G[1-9]\d*)\*\* \((\d+\.\d+\.\d+)\) \S') {
            $id = $Matches[1]
            if ($known.ContainsKey($id)) { return "$id appears twice in known-gaps.md." }
            $known[$id] = "New $($Matches[2])"
        } elseif ($entry -cmatch '^Closed: (.+)$') {
            foreach ($group in $Matches[1] -split '; ') {
                if ($group -cnotmatch '^(G[1-9]\d*(?:, G[1-9]\d*)*) \((\d+\.\d+\.\d+)\)$') {
                    return "Invalid closed entry in known-gaps.md: $group"
                }
                foreach ($id in $Matches[1] -split ', ') {
                    if ($known.ContainsKey($id)) { return "$id appears twice in known-gaps.md." }
                    $known[$id] = "Closed $($Matches[2])"
                }
            }
        } elseif ($entry -match '^- |^Closed:') {
            return "Invalid entry in known-gaps.md: $entry"
        }
    }
    if (!$known.Count) { return 'The file known-gaps.md has no entries.' }
    $seen = @{}
    $fence = $null
    foreach ($line in "$Text" -split '\r?\n') {
        if ($fence) {
            if ($line -match '^ {0,3}(`{3,}|~{3,})\s*$' -and $Matches[1][0] -eq $fence[0] -and $Matches[1].Length -ge $fence.Length) { $fence = $null }
        } elseif ($line -match '^ {0,3}(`{3,}|~{3,})') {
            $fence = $Matches[1]
        } elseif ($line.TrimEnd() -ceq $address) {
            $linked = $true
        } elseif ($line -match '^\s*#{1,6}\s+Known gaps\b|known gaps of .+ remain') {
            return 'Link to the list instead of repeating it.'
        } elseif ($line -match '\bG\d+\b') {
            if ($line -cnotmatch '^- (New|Closed) (G[1-9]\d*): \S' -or [regex]::Matches($line, '\bG\d+\b').Count -ne 1) {
                return "Use one line per change: '- New G1: ...' or '- Closed G1: ...'."
            }
            $id = $Matches[2]
            if (!$known.ContainsKey($id)) { return "$id is missing from known-gaps.md." }
            if ($Version -and $known[$id] -ne "$($Matches[1]) $Version") { return "$id does not match the change for $Version in known-gaps.md." }
            if ($seen.ContainsKey($id)) { return "$id appears twice in the notes." }
            $seen[$id] = $true
        }
    }
    if (!$linked) { return "Add the link on its own line: $address" }
    $null
}

# The release workflow publishes the same file that passed this check.
function Assert-ReleaseNotes([string]$Tag, [string]$Root) {
    $path = Get-ReleaseNotesPath -Tag $Tag -Root $Root
    if (-not (Test-Path -LiteralPath $path)) { throw "The release $Tag has no notes: write $path." }
    $gaps = Get-Content -LiteralPath (Join-Path $Root 'docs/known-gaps.md') -Raw -Encoding UTF8 -ErrorAction Stop
    $problem = Get-ReleaseNotesProblem (Get-Content -LiteralPath $path -Raw -Encoding UTF8) $gaps ([IO.Path]::GetFileNameWithoutExtension($path))
    if ($problem) { throw "$path`: $problem" }
    $path
}
