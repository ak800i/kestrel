$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Repository.ps1"
$root = Get-RepositoryRoot
$hooks = Join-Path $root '.githooks'
if (!(Test-Path -LiteralPath (Join-Path $hooks 'pre-commit') -PathType Leaf)) { throw "Missing pre-commit hook in $hooks." }
git -C $root config --local core.hooksPath $hooks.Replace('\','/')
if ($LASTEXITCODE) { throw 'Could not set the shared core.hooksPath.' }
foreach ($tree in Get-KestrelWorktrees) {
    $effective = git -C $tree rev-parse --path-format=absolute --git-path hooks
    if ($LASTEXITCODE -or [IO.Path]::GetFullPath($effective) -ne $hooks) { throw "Unexpected hooks directory in $tree`: $effective" }
    "$tree uses $hooks"
}
