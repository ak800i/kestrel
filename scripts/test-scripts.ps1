# Tests and checks Kestrel's PowerShell scripts. It runs the Pester tests in scripts\tests in Windows PowerShell 5.1 and
# in PowerShell 7, names the tests that only Windows can run and fails when their list changes without a review
# (scripts\tests\WindowsNative.psd1), then checks every script with PSScriptAnalyzer and scripts\PSScriptAnalyzerSettings.psd1,
# and every text file of the repository with the rule for line endings of scripts\lib\TextFiles.ps1, and exits with 1 if
# anything failed. CI runs it on every push. It needs these modules, installed once for the current user:
#   in powershell and in pwsh:  Install-Module Pester -RequiredVersion 6.2.0 -Scope CurrentUser -SkipPublisherCheck -Force
# in pwsh:                    Install-Module PSScriptAnalyzer -RequiredVersion 1.25.0 -Scope CurrentUser -Force
# -Shell powershell or -Shell pwsh runs only that shell's parts, so that CI runs the two shells on runners of their own,
# side by side; without it, Windows runs them all and Linux runs only PowerShell 7. Linux's native test fixtures also
# need the .NET 8 SDK or newer. ScriptDependencies.psd1 pins the module versions for this script and CI's setup.
# -Shard <i>/<n> runs only the tests, and of them only the files of shard i of n (scripts\tests\Shards.ps1), so that CI
# splits each shell's tests over parallel jobs; it runs the analysis and the text check once, in a job of their own.
# -ShardTimeoutSeconds limits each shard, including discovery. On timeout the gate reports the last file and the worker's
# process tree and available PowerShell stacks before stopping the tree.
# -Part Tests -TestFiles <files> runs only those Pester files, for the quick gate (scripts\quick-gate.ps1).
# Example: scripts\test-scripts.ps1
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseCompatibleCommands', 'Invoke-Pester/Configuration',
    Justification = 'The script loads Pester 6.2.0; the 5.1 profile knows only the Pester 3.4 that comes with Windows PowerShell.')]
param(
    # The script runs each part in a shell of its own, by starting itself with -Part.
    [ValidateSet('All', 'Tests', 'Analysis', 'Text')][string]$Part = 'All',
    [ValidateSet('All', 'powershell', 'pwsh')][string]$Shell = 'All',
    [string[]]$AnalysisFiles,
    [string[]]$TestFiles,
    [string]$Shard,
    [ValidateRange(1, 2147483)][int]$ShardTimeoutSeconds = 720,
    # Only the worker gets the path where it reports file changes to its parent.
    [string]$ShardProgress,
    [string]$AnalysisRoot = $PSScriptRoot
)
$ErrorActionPreference = 'Stop'
$dependencies = Import-PowerShellDataFile (Join-Path $PSScriptRoot 'lib/ScriptDependencies.psd1')
. (Join-Path $PSScriptRoot 'lib/Host.ps1')

if ($Shard -and ($TestFiles -or $Part -notin 'All', 'Tests')) { throw '-Shard chooses the Pester files itself: use it without -TestFiles, and only with the part Tests.' }

if ($Shard -and !$ShardProgress) {
    # PowerShell 7 can stop the entire process tree on both hosts. Keep the requested edition for Pester itself.
    if ($Part -eq 'Tests') {
        $Shell = [IO.Path]::GetFileNameWithoutExtension((Get-Process -Id $PID).Path)
        $Part = 'All'
    }
    if ($PSVersionTable.PSVersion.Major -lt 7) {
        & pwsh -NoProfile -NonInteractive -ExecutionPolicy Bypass -File $PSCommandPath -Shell $Shell -Shard $Shard -ShardTimeoutSeconds $ShardTimeoutSeconds
        exit $LASTEXITCODE
    }
    . (Join-Path $PSScriptRoot 'lib/ScriptShard.ps1')
}

# The parts of the checks, each with the shell that runs it, in their order; with $Shell, only that shell's parts, and with
# -TestsOnly, only the tests.
function Get-ScriptCheckRun([string]$Shell, [bool]$Windows = (Test-KestrelWindows), [switch]$TestsOnly) {
    if (-not $Windows -and $Shell -eq 'powershell') { throw 'Windows PowerShell is available only on Windows; use -Shell pwsh.' }
    @(
        if ($Windows) { @{ Shell = 'powershell'; Part = 'Tests' } }
        @{ Shell = 'pwsh'; Part = 'Tests' }
        @{ Shell = 'pwsh'; Part = 'Analysis' }
        @{ Shell = 'pwsh'; Part = 'Text' }
    ) | Where-Object { ($Shell -eq 'All' -or $_.Shell -eq $Shell) -and (-not $TestsOnly -or $_.Part -eq 'Tests') }
}

if ($Part -eq 'Tests') {
    $env:KESTREL_SILENT = '1'
    [AppDomain]::CurrentDomain.SetData('Kestrel.SoundAttempt', $false)
    if (-not $TestFiles) {
        $TestFiles = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'tests') -Recurse -File -Filter '*.Tests.ps1' | ForEach-Object { $_.FullName })
        if ($Shard) {
            . (Join-Path $PSScriptRoot 'tests/Shards.ps1')
            $TestFiles = @(Get-ShardFile -Shard $Shard -Files $TestFiles)
        }
    }
    # Without a path, Pester would run the tests of the current folder.
    if (-not $TestFiles) {
        'There are no test files to run.'
        exit 1
    }
    $pester = Import-Module Pester -RequiredVersion $dependencies.Pester -PassThru
    # Pester's container callbacks include discovery, before any test setup can report a stalled file. The pinned
    # module loads reporting plugins from its own additionalPlugins variable.
    function Write-TestProgress([string]$Action, [string]$File) {
        $line = "$([datetime]::UtcNow.ToString('o')) $Action $File"
        if ($ShardProgress) { [IO.File]::AppendAllText($ShardProgress, "$line`n") }
        [Console]::WriteLine($line)
    }
    $steps = @{
        ContainerDiscoveryStart = { param($Context) Write-TestProgress 'START discovery' $Context.BlockContainer.Item.Name }
        ContainerDiscoveryEnd = { param($Context) Write-TestProgress 'END discovery' $Context.BlockContainer.Item.Name }
        ContainerRunStart = { param($Context) Write-TestProgress 'START run' $Context.Block.BlockContainer.Item.Name }
        ContainerRunEnd = { param($Context) Write-TestProgress 'END run' $Context.Block.BlockContainer.Item.Name }
    }
    $reporter = & $pester { param($Steps) New-PluginObject -Name FileTimes @Steps } $steps
    $configuration = New-PesterConfiguration
    $configuration.Run.Path = $TestFiles
    $configuration.Run.PassThru = $true
    $variables = $pester.SessionState.PSVariable
    $plugins = $variables.GetValue('additionalPlugins', @())
    $variables.Set('additionalPlugins', @($plugins) + $reporter)
    try { $result = Invoke-Pester -Configuration $configuration }
    finally { $variables.Set('additionalPlugins', $plugins) }
    if ([AppDomain]::CurrentDomain.GetData('Kestrel.SoundAttempt')) {
        'A test reached physical sound output.'
        exit 1
    }
    # A run that finds no tests fails too, for example when a test file is no longer discovered.
    if ($result.TotalCount -eq 0) {
        'Pester found no tests.'
        exit 1
    }
    # The tests that only Windows can run (tests\WindowsNative.psd1): the summary names the skipped ones, here and in CI's job
    # summary, and a count that differs from the reviewed one, or a test skipped by no reason, fails the run.
    . (Join-Path $PSScriptRoot 'tests/WindowsNative.ps1')
    $reasons = @(Get-WindowsNativeReason -Files $TestFiles)
    $summary = @(Format-WindowsNativeSummary -Test $result.Tests -Reasons $reasons)
    $summary
    if ($env:GITHUB_STEP_SUMMARY) {
        [IO.File]::AppendAllText($env:GITHUB_STEP_SUMMARY, ($summary -join "`n") + "`n", [Text.UTF8Encoding]::new($false))
    }
    $problems = @(Get-WindowsNativeProblem -Test $result.Tests -Reasons $reasons)
    $problems
    exit $(if ($result.Result -eq 'Passed' -and $problems.Count -eq 0) { 0 } else { 1 })
}

if ($Part -eq 'Analysis') {
    Import-Module PSScriptAnalyzer -RequiredVersion $dependencies.PSScriptAnalyzer
    $settings = Import-PowerShellDataFile (Join-Path $PSScriptRoot 'PSScriptAnalyzerSettings.psd1')
    $tests = Join-Path $AnalysisRoot 'tests'
    $files = if ($AnalysisFiles) { Get-Item -LiteralPath $AnalysisFiles -Force } else { Get-ChildItem $PSScriptRoot -Recurse -Filter *.ps1 }
    $findings = @(foreach ($file in $files) {
        $fileSettings = @{}
        foreach ($key in $settings.Keys) { $fileSettings[$key] = $settings[$key] }
        $rules = @{}
        foreach ($key in $settings.Rules.Keys) { $rules[$key] = $settings.Rules[$key] }
        $fileSettings.Rules = $rules
        # A script that declares '#Requires -Version 7' runs only in PowerShell 7, so the checks for 5.1 skip it.
        if (Select-String -LiteralPath $file.FullName -Pattern '^#Requires -Version 7' -Quiet) {
            $rules.Remove('PSUseCompatibleSyntax')
            $rules.Remove('PSUseCompatibleCommands')
        } elseif ($file.FullName.StartsWith($tests + [IO.Path]::DirectorySeparatorChar)) {
            # The 5.1 profile knows only the Pester 3.4 that comes with Windows PowerShell, while the tests load Pester 6.2.0.
            $rules.Remove('PSUseCompatibleCommands')
        }
        Invoke-ScriptAnalyzer -Path $file.FullName -Settings $fileSettings
    })
    foreach ($finding in $findings) { "$($finding.ScriptPath):$($finding.Line) $($finding.RuleName): $($finding.Message)" }
    "PSScriptAnalyzer found $($findings.Count) problems."
    exit $(if ($findings.Count -gt 0) { 1 } else { 0 })
}

if ($Part -eq 'Text') {
    . (Join-Path $PSScriptRoot 'lib\TextFiles.ps1')
    $problems = @(Get-TextFileProblem -Root ([IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))))
    $problems
    "The line-ending check found $($problems.Count) problems."
    exit $(if ($problems.Count -gt 0) { 1 } else { 0 })
}

$failed = $false
foreach ($run in Get-ScriptCheckRun -Shell $Shell -TestsOnly:([bool]$Shard)) {
    "== $($run.Part) in $($run.Shell)$(if ($Shard) { ", shard $Shard" })"
    if ($Shard) {
        $code = Invoke-ScriptShard -Shell $run.Shell -Runner $PSCommandPath -Shard $Shard -TimeoutSeconds $ShardTimeoutSeconds
    } else {
        & $run.Shell -NoProfile -ExecutionPolicy Bypass -File $PSCommandPath -Part $run.Part
        $code = $LASTEXITCODE
    }
    if ($code -ne 0) { $failed = $true }
}
if ($failed) {
    'The script tests or checks failed.'
    exit 1
}
'The script tests and checks passed.'
exit 0
