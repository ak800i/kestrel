param([Parameter(Mandatory)][string]$Branch, [Parameter(Mandatory)][string]$Path, [string]$From = 'HEAD')
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Repository.ps1"
$root = Get-RepositoryRoot
if (![IO.Path]::IsPathRooted($Path) -or (Test-Path -LiteralPath $Path)) { throw 'Use an absolute path that does not exist yet.' }
if ($From.StartsWith('-')) { throw 'Expected a starting ref.' }

# Git lists the main tree first. Resolve each file independently, including nested local files.
$sources = @{}
foreach ($tree in Get-KestrelWorktrees) {
    $owner = Join-Path $tree (Get-OwnerConfigFile)
    $local = Join-Path $tree 'eval\local'
    Assert-TreePath $tree $local
    # A run's recovery records hold the owner's alarm inventory and belong to the worktree whose run wrote them; a copy
    # would spread his data and block every later run in the new worktree as an outstanding record.
    $recovery = Join-Path $local 'recovery'
    $files = @(
        if (Test-Path -LiteralPath $owner -PathType Leaf) { Get-Item -LiteralPath $owner }
        if (Test-Path -LiteralPath $local) {
            Get-ChildItem -LiteralPath $local -File -Force -Recurse |
                Where-Object { !$_.FullName.StartsWith($recovery + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) }
        }
    )
    foreach ($file in $files) {
        Assert-TreePath $tree $file.FullName
        $relative = $file.FullName.Substring($tree.Length + 1)
        if (!$sources.ContainsKey($relative)) { $sources[$relative] = $file.FullName }
    }
}
git -C $root worktree add --quiet -b $Branch -- $Path $From
if ($LASTEXITCODE) { throw 'git worktree add failed.' }
foreach ($relative in $sources.Keys) {
    $target = Join-Path $Path $relative
    Assert-TreePath $Path $target
    git -C $Path check-ignore -q -- $relative
    if ($LASTEXITCODE) { throw "Refusing to copy $relative because Git does not ignore it." }
    $null = [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target))
    [IO.File]::Copy($sources[$relative], $target, $false)
}
foreach ($file in (Get-OwnerConfigFile), (Get-CaptureKeysFile)) {
    if (!(Test-Path -LiteralPath (Join-Path $Path $file))) { Write-Warning "No worktree has $file." }
}
