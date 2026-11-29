# The release notes of Kestrel's releases (design spec, sections 17 and 18.6; docs\release-checklist.md). The notes of
# version <x.y.z> are docs\release-notes\<x.y.z>.md, which .github\workflows\release.yml publishes as the GitHub release's
# text, also for the pre-releases of that version, such as v1.1.0-rc.1. Every release's notes name its known gaps in a
# section '## Known gaps', with one line '- ...' per gap, or '- None known.' when there is none.

# The notes file of a release tag, such as v1.1.0 or v1.1.0-rc.1, below the repository's folder $Root.
function Get-ReleaseNotesPath([string]$Tag, [string]$Root) {
    if ($Tag -notmatch '^v(\d+\.\d+\.\d+)(-[0-9A-Za-z.-]+)?$') { throw "'$Tag' is not a release tag such as v1.1.0 or v1.1.0-rc.1." }
    Join-Path (Join-Path (Join-Path $Root 'docs') 'release-notes') "$($Matches[1]).md"
}

# What is wrong with a release's notes, or $null when nothing is: they need exactly one section '## Known gaps' that
# holds at least one item. The section ends at the next heading of level 1 or 2. Lines in a fenced code block, such as an
# example of a heading or an item, are neither: as in Markdown, the block opens with a line of at least three backticks
# or tildes and closes with a line of the same character, at least as long, and nothing else.
function Get-ReleaseNotesProblem([string]$Text) {
    $sections = 0
    $items = 0
    $inGaps = $false
    $fence = $null
    foreach ($line in "$Text" -split '\r?\n') {
        if ($fence) {
            if ($line -match '^ {0,3}(`{3,}|~{3,})\s*$' -and $Matches[1][0] -eq $fence[0] -and $Matches[1].Length -ge $fence.Length) { $fence = $null }
        } elseif ($line -match '^ {0,3}(`{3,}|~{3,})') {
            $fence = $Matches[1]
        } elseif ($line -match '^#{1,2} ') {
            $inGaps = $line.TrimEnd() -eq '## Known gaps'
            if ($inGaps) { $sections++ }
        } elseif ($inGaps -and $line -match '^- \S') {
            $items++
        }
    }
    if ($sections -eq 0) { return "The notes have no section '## Known gaps'." }
    if ($sections -gt 1) { return "The notes have $sections sections '## Known gaps'; keep one." }
    if ($items -eq 0) { return "The section '## Known gaps' names no gap: write each gap as a line that starts with '- ', or '- None known.'." }
    $null
}

# Returns the notes file of the tag, or throws when it is missing or names no known gap. The release workflow runs it
# first, right after the checkout, and publishes the file whose path it returns, so that no release goes out without its
# known gaps.
function Assert-ReleaseNotes([string]$Tag, [string]$Root) {
    $path = Get-ReleaseNotesPath -Tag $Tag -Root $Root
    if (-not (Test-Path -LiteralPath $path)) { throw "The release $Tag has no notes: write $path with a section '## Known gaps'." }
    $problem = Get-ReleaseNotesProblem (Get-Content -LiteralPath $path -Raw -Encoding UTF8)
    if ($problem) { throw "$path`: $problem" }
    $path
}
