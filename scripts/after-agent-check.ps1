param([switch]$Accept)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\Outside.ps1"
$main = Get-MainWorktree
$folder = Get-LockFolder
$baseline = Join-Path $folder 'outside-baseline.json'
$changes = @(git -C $main --no-optional-locks status --short --untracked-files=all)
if ($LASTEXITCODE) { throw "Cannot read the status of $main." }
if ($changes.Count -and $Accept) { throw "Main worktree has changes:`n$($changes -join "`n")" }
if (!$Accept -and !(Test-Path -LiteralPath $baseline)) { throw "Missing $baseline. Review the configuration before running with -Accept." }
$now = Get-WatchedState
if ($Accept) {
    $null = [IO.Directory]::CreateDirectory($folder)
    [IO.File]::WriteAllText($baseline, ($now | ConvertTo-Json -Depth 2))
    "Recorded $($now.Count) files in $baseline."
    return
}
$before = @{}
$stored = [IO.File]::ReadAllText($baseline) | ConvertFrom-Json
foreach ($item in $stored.PSObject.Properties) { $before[$item.Name] = $item.Value }
$problems = @(
    if ($changes.Count) { "Main worktree has changes:"; $changes }
    Compare-WatchedState $before $now
)
if ($problems.Count) { throw ($problems -join "`n") }
"Main worktree clean. All $($now.Count) watched files are unchanged."
