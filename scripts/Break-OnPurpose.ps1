param(
    [Parameter(Mandatory)][string]$Path,
    [Parameter(Mandatory)][scriptblock]$Script,
    [Parameter(Mandatory)][scriptblock]$Test
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\Outside.ps1"
$root = Get-RepositoryRoot
if (![IO.Path]::IsPathRooted($Path)) { throw 'Give an absolute file path.' }
$Path = [IO.Path]::GetFullPath($Path)
Assert-TreePath $root $Path
$relative = $Path.Substring($root.Length + 1).Replace('\','/')
git -C $root --literal-pathspecs ls-files --error-unmatch -- $relative | Out-Null
if ($LASTEXITCODE -or !(Test-Path -LiteralPath $Path -PathType Leaf)) { throw 'Choose a tracked file.' }

function Get-ProofState {
    $state = @{}
    $state.Head = git -C $root rev-parse HEAD
    if ($LASTEXITCODE) { throw 'Cannot read HEAD.' }
    $state.Index = (git -C $root ls-files --stage -z) -join ''
    if ($LASTEXITCODE) { throw 'Cannot read the index.' }
    $listing = git -C $root -c core.quotePath=false ls-files -z --modified --others --exclude-standard
    if ($LASTEXITCODE) { throw 'Cannot list worktree changes.' }
    foreach ($name in ($listing -join '') -split "`0") {
        if (!$name) { continue }
        $file = Join-Path $root $name
        $state["file:$name"] = if (Test-Path -LiteralPath $file -PathType Leaf) { (Get-FileHash -LiteralPath $file).Hash } else { 'deleted' }
    }
    foreach ($inputFile in (Get-OwnerConfigFile), (Get-CaptureKeysFile)) {
        $directory = Split-Path (Join-Path $root $inputFile)
        if (!(Test-Path -LiteralPath $directory)) { continue }
        Assert-TreePath $root $directory
        foreach ($item in Get-ChildItem -LiteralPath $directory -Force -File -Recurse) {
            Assert-TreePath $root $item.FullName
            $state["local:$($item.FullName)"] = (Get-FileHash -LiteralPath $item.FullName).Hash
        }
    }
    $state
}

# Keep even the temporary Git objects inside this checkout. Override conversion
# filters so Git restores the exact working bytes rather than the staged form.
$backup = Join-Path $root "build/proof-$([guid]::NewGuid())"
$store = @('-C', $root, "--git-dir=$backup", "--work-tree=$root", '--literal-pathspecs')
if ($env:GIT_INDEX_FILE -or $env:GIT_DIR -or $env:GIT_WORK_TREE) { throw 'Run the proof outside an existing Git operation.' }
Assert-TreePath $root $backup
$original = (Get-FileHash -LiteralPath $Path).Hash
$before = Get-ProofState
$modules = Get-WatchedState -ModulesOnly
$restoreError = $null
try {
    git init --quiet --bare $backup
    if ($LASTEXITCODE) { throw 'Unable to create the proof repository.' }
    [IO.File]::WriteAllText((Join-Path $backup 'info/attributes'), "* -text -filter -ident -working-tree-encoding`n")
    git @store add -f -- $relative
    if ($LASTEXITCODE) { throw 'Unable to save the target.' }
    try {
        & $Script $Path
        if ((Get-FileHash -LiteralPath $Path).Hash -eq $original) { throw 'The break did not change the file.' }
        $global:LASTEXITCODE = 0
        try {
            & $Test
            $failed = $LASTEXITCODE -ne 0
        } catch {
            Write-Host "Expected failure: $($_.Exception.Message)"
            $failed = $true
        }
        if (!$failed) { throw 'The test passed with the break in place.' }
    } finally {
        try {
            Assert-TreePath $root $Path
            if (Test-Path -LiteralPath $Path -PathType Container) { throw 'A directory replaced the file.' }
            git @store checkout-index --force -- $relative
            if ($LASTEXITCODE -or (Get-FileHash -LiteralPath $Path).Hash -ne $original) { throw 'The saved bytes were not restored.' }
        } catch {
            $restoreError = "Restore failed: $($_.Exception.Message) Recovery repository: $backup"
        }
    }
} finally {
    if (!$restoreError -and (Test-Path -LiteralPath $backup) -and (Test-Path -LiteralPath $Path -PathType Leaf) -and (Get-FileHash -LiteralPath $Path).Hash -eq $original) {
        Remove-Item -LiteralPath $backup -Recurse -Force
    }
    $problems = @(
        if ($restoreError) { $restoreError }
        try { Compare-WatchedState $before (Get-ProofState) } catch { $_.Exception.Message }
        try { Compare-WatchedState $modules (Get-WatchedState -ModulesOnly) } catch { $_.Exception.Message }
    )
    if ($problems.Count) { throw ($problems -join "`n") }
}
