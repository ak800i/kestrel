#Requires -Version 7
param([string]$Root = (Split-Path $PSScriptRoot))
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\TextFiles.ps1"
$Root = [IO.Path]::GetFullPath($Root)
$listing = git -C $Root diff --cached --name-only -z --diff-filter=ACMRT --no-renames
if ($LASTEXITCODE) { throw 'Cannot list staged files.' }
$paths = @(($listing -join '') -split "`0" | Where-Object { $_ })
if (!$paths.Count) { return }

# Use Git's checkout rules (including eol=crlf) without touching unstaged edits.
$snapshot = Join-Path $Root "build/hook-$([guid]::NewGuid())"
$prefix = $snapshot.Replace('\','/') + '/'
$kotlin = @($paths -cmatch '\.kts?$')
try {
    $tree = git -C $Root write-tree
    if ($LASTEXITCODE) { throw 'Cannot resolve the staged attributes.' }
    $checkout = @('-C', $Root, "--attr-source=$tree", '-c', 'core.autocrlf=false', 'checkout-index', "--prefix=$prefix")
    if ($kotlin.Count) {
        git @checkout --all
    } else {
        git @checkout -- @paths
    }
    if ($LASTEXITCODE) { throw 'Cannot check out the index.' }
    $entries = git -C $Root --literal-pathspecs ls-files --eol -z -- @paths
    if ($LASTEXITCODE) { throw 'Cannot inspect staged line endings.' }
    $attributes = git -C $Root check-attr --cached -z kestrel-generated eol -- @paths
    if ($LASTEXITCODE) { throw 'Cannot read staged attributes.' }
    $values = ($attributes -join '') -split "`0"
    $rules = @{}
    for ($i = 0; $i + 5 -lt $values.Count; $i += 6) {
        $rules[$values[$i]] = @{ Generated = $values[$i+2] -eq 'set'; Crlf = $values[$i+5] -eq 'crlf' }
    }
    $problems = @(foreach ($entry in ($entries -join '') -split "`0") {
        if (!$entry -or $entry -match '^i/(-text|none\s+.*attr/-text)') { continue }
        $info, $path = $entry -split "`t", 2
        if ($rules[$path].Generated -or $info -match '^i/\s') { continue }
        $file = Join-Path $snapshot $path
        $problem = Get-LineEndingProblem -Bytes ([IO.File]::ReadAllBytes($file)) -Crlf:$rules[$path].Crlf
        if ($problem) { "${path}: $problem" }
    })
    if ($problems.Count) { throw ($problems -join "`n") }
    $scripts = @($paths -match '\.ps1$' | ForEach-Object { Join-Path $snapshot $_ })
    if ($scripts.Count) {
        $analysis = & "$PSScriptRoot\test-scripts.ps1" -Part Analysis -AnalysisFiles $scripts -AnalysisRoot (Join-Path $snapshot 'scripts')
        if ($LASTEXITCODE) { throw ($analysis -join "`n") }
    }
    if ($kotlin.Count) {
        $tasks = @(foreach ($path in $kotlin) {
            if ($path -match '^build-logic/' -or !$path.Contains('/')) { ':ktlintCheck'; continue }
            $module = $path -replace '/src/.*$','' -replace '/[^/]+\.gradle\.kts$',''
            if (!(Test-Path -LiteralPath (Join-Path $snapshot "$module/build.gradle.kts"))) { throw "Unknown module for $path." }
            ':' + $module.Replace('/',':') + ':ktlintCheck'
        })
        $tasks = @($tasks | Sort-Object -Unique)
        & "$PSScriptRoot\gradle.ps1" --no-daemon --project-dir $snapshot @tasks
        if ($LASTEXITCODE) { throw 'ktlint failed.' }
    }
} finally {
    if (Test-Path -LiteralPath $snapshot) { Remove-Item -LiteralPath $snapshot -Recurse -Force }
}
