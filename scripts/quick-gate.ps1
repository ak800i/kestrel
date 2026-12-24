# The quick gate of an iteration: runs only the checks that this worktree's diff against its upstream needs
# (scripts\lib\QuickGate.ps1 chooses them): the Pester files of the scripts that reach a changed script, or all of them
# when none does, in PowerShell 7 only; PSScriptAnalyzer on the changed .ps1 files; the unit tests and ktlintCheck of the
# Gradle modules that a changed file belongs to or that name it; the adapter's pytest tests for a change of
# tools\androidworld; and the line-ending check of every text file. It prints the plan first and the time of each part,
# and exits with 1 if anything failed. It is no gate before a merge: the full gate (CODING_STANDARDS.md) runs locally
# before a merge to main or a release, and in CI on every push (docs\testing.md, "The quick gate").
# -Base <commit> diffs against that commit instead of the upstream's merge base (origin/main without an upstream).
# Example: scripts\quick-gate.ps1
param([string]$Base)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\QuickGate.ps1"
$env:KESTREL_SILENT = '1'
$root = Get-RepositoryRoot
$clock = [Diagnostics.Stopwatch]::StartNew()
if (-not $Base) { $Base = Get-QuickGateBase -Root $root }
$files = @(Get-QuickGateChanges -Root $root -Base $Base)
$plan = Get-QuickGatePlan -Root $root -Files $files
"The diff against $($Base.Substring(0, [Math]::Min(12, $Base.Length))) changes $($files.Count) files."
"Pester: $(if ($plan.AllPester) { 'every file' } elseif ($plan.PesterFiles.Count) { $plan.PesterFiles -join ', ' } else { 'none' })"
"Analysis: $(if ($plan.AnalysisFiles.Count) { $plan.AnalysisFiles -join ', ' } else { 'none' })"
"Gradle: $(if ($plan.GradleTasks.Count) { $plan.GradleTasks -join ' ' } else { 'none' })"
"The adapter's tests: $(if ($plan.Python) { 'yes' } else { 'no' })"

$failed = [Collections.Generic.List[string]]::new()
# Runs $Action as the part $Name, prints its time, and records it as failed when its exit code is not 0.
function Invoke-GatePart([string]$Name, [scriptblock]$Action) {
    $started = $clock.Elapsed
    "== $Name"
    & $Action
    $code = $LASTEXITCODE
    "== $Name ended with exit code $code after {0:N0} s." -f ($clock.Elapsed - $started).TotalSeconds
    if ($code -ne 0) { $failed.Add($Name) }
}

$shell = (Get-Process -Id $PID).Path
$testScripts = Join-Path $PSScriptRoot 'test-scripts.ps1'
if ($plan.AllPester -or $plan.PesterFiles.Count) {
    $tests = @(if (-not $plan.AllPester) { '-TestFiles'; ($plan.PesterFiles | ForEach-Object { "'$(Join-Path $root $_)'" }) -join ',' })
    Invoke-GatePart 'Pester' { & $shell -NoProfile -ExecutionPolicy Bypass -Command "& '$testScripts' -Part Tests $($tests -join ' ')" }
}
if ($plan.AnalysisFiles.Count) {
    $analysis = ($plan.AnalysisFiles | ForEach-Object { "'$(Join-Path $root $_)'" }) -join ','
    Invoke-GatePart 'PSScriptAnalyzer' { & $shell -NoProfile -ExecutionPolicy Bypass -Command "& '$testScripts' -Part Analysis -AnalysisFiles $analysis" }
}
Invoke-GatePart 'Line endings' { & $shell -NoProfile -ExecutionPolicy Bypass -File $testScripts -Part Text }
if ($plan.GradleTasks.Count) {
    Invoke-GatePart 'Gradle' {
        $tasks = @($plan.GradleTasks) + '--continue'
        & (Join-Path $PSScriptRoot 'gradle.ps1') @tasks
        $code = $LASTEXITCODE
        & (Join-Path $PSScriptRoot 'gradle.ps1') --stop | Out-Null
        $global:LASTEXITCODE = $code
    }
}
if ($plan.Python) {
    Invoke-GatePart 'The adapter''s tests' { & (Join-Path $PSScriptRoot 'androidworld.ps1') -Command test }
}
if ($failed.Count) {
    "The quick gate failed in $($failed -join ', ') after {0:N0} s." -f $clock.Elapsed.TotalSeconds
    exit 1
}
"The quick gate passed after {0:N0} s." -f $clock.Elapsed.TotalSeconds
