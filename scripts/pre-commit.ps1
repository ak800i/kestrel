#Requires -Version 7
param([string]$Root = (Split-Path $PSScriptRoot))
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\TextFiles.ps1"
$Root = [IO.Path]::GetFullPath($Root)
$listing = git -C $Root diff --cached --name-only -z --diff-filter=ACMRT --no-renames
if ($LASTEXITCODE) { throw 'Cannot list staged files.' }
$paths = @(($listing -join '') -split "`0" | Where-Object { $_ })
if (!$paths.Count) { return }

# Write exactly the NUL-delimited list. A PowerShell text pipeline adds a newline.
function Invoke-IndexCommand([string[]]$Arguments) {
    $start = [Diagnostics.ProcessStartInfo]::new('git')
    $start.UseShellExecute = $false
    $start.WorkingDirectory = $Root
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.StandardOutputEncoding = [Text.Encoding]::UTF8
    foreach ($argument in $Arguments) { $start.ArgumentList.Add($argument) }
    $process = [Diagnostics.Process]::Start($start)
    try {
        $output = $process.StandardOutput.ReadToEndAsync()
        $bytes = [Text.Encoding]::UTF8.GetBytes(($paths -join "`0") + "`0")
        $process.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
        $process.StandardInput.Close()
        $process.WaitForExit()
        if ($process.ExitCode) { throw "Cannot inspect the staged files: git $($Arguments -join ' ')." }
        $output.GetAwaiter().GetResult()
    } finally { $process.Dispose() }
}

# Use Git's checkout rules (including eol=crlf) without touching unstaged edits.
$snapshot = Join-Path $Root "build/hook-$([guid]::NewGuid())"
$prefix = $snapshot.Replace('\','/') + '/'
$kotlin = @($paths -cmatch '\.kts?$')
try {
    $tree = git -C $Root write-tree
    if ($LASTEXITCODE) { throw 'Cannot resolve the staged attributes.' }
    $checkout = @("--attr-source=$tree", '-c', 'core.autocrlf=false', 'checkout-index', "--prefix=$prefix")
    if ($kotlin.Count) {
        git -C $Root @checkout --all
        if ($LASTEXITCODE) { throw 'Cannot check out the index.' }
    } else {
        $null = Invoke-IndexCommand ($checkout + @('--stdin', '-z'))
    }
    # ls-files has no --stdin; select entries by the staged attribute keys below.
    $entries = git -C $Root ls-files --eol -z --cached
    if ($LASTEXITCODE) { throw 'Cannot inspect staged line endings.' }
    $attributes = Invoke-IndexCommand @('check-attr', '--cached', '--stdin', '-z', 'kestrel-generated', 'eol')
    $values = $attributes -split "`0"
    $rules = [Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal)
    for ($i = 0; $i + 5 -lt $values.Count; $i += 6) {
        $rules[$values[$i]] = @{ Generated = $values[$i+2] -eq 'set'; Crlf = $values[$i+5] -eq 'crlf' }
    }
    $problems = @(foreach ($entry in ($entries -join '') -split "`0") {
        if (!$entry -or $entry -match '^i/(-text|none\s+.*attr/-text)') { continue }
        $info, $path = $entry -split "`t", 2
        if (!$rules.ContainsKey($path) -or $rules[$path].Generated -or $info -match '^i/\s') { continue }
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
