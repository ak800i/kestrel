# The quick gate of the fast loop (scripts\quick-gate.ps1): which checks a diff needs, so that an iteration runs only the
# Pester files, Gradle modules and the adapter's tests that the diff can break. The full gate, which runs everything, stays
# the gate before a merge to main or a release and in CI on every push (docs\testing.md, "The quick gate").
#
# The rules, each from the changed file's path:
#   - a file of scripts\ reaches every script that loads it (dot-sources it by its file name), and every script that
#     loads one of those, and so on; the Pester files that are among them or that name one of them outside a comment
#     run. A script that only names a file, in a comment or in its data, does not depend on it. When no Pester file is
#     found, every Pester file runs. Every changed .ps1 is analysed (PSScriptAnalyzer).
#   - a file of a Gradle module (settings.gradle.kts' includes) runs that module's unit tests and ktlintCheck; build-logic
#     runs :build-logic:convention:check; a root build file (settings.gradle.kts, build.gradle.kts, gradle.properties,
#     gradle\) runs every module's.
#   - a file outside the modules that a module's sources name by its file name, such as scripts\lib\test-avds.json, runs
#     that module's.
#   - a file of tools\androidworld runs the adapter's pytest tests.
#   - documents (.md) run nothing but the line-ending check, which every diff runs.
# Dot-source it after scripts\lib\Repository.ps1.

# The root build files of Gradle, whose change can change every module.
$QuickGateRootBuild = @('settings.gradle.kts', 'build.gradle.kts', 'gradle.properties', 'gradle/*', 'gradlew', 'gradlew.bat')

# The commit that the diff starts from: where HEAD left its upstream branch, or origin/main without an upstream.
function Get-QuickGateBase([string]$Root) {
    $upstream = & git -C $Root rev-parse --abbrev-ref --symbolic-full-name '@{upstream}' 2>$null
    if ($LASTEXITCODE -ne 0 -or -not $upstream) { $upstream = 'origin/main' }
    $base = & git -C $Root merge-base HEAD $upstream
    if ($LASTEXITCODE -ne 0 -or -not $base) { throw "git merge-base HEAD $upstream failed in $Root." }
    "$base".Trim()
}

# The files that differ from $Base in $Root: those of the commits since, the uncommitted changes and the untracked files
# that git does not ignore, each once, relative to $Root with / between names.
function Get-QuickGateChanges([string]$Root, [string]$Base) {
    $changed = @(& git -C $Root diff --name-only $Base --) + @(& git -C $Root ls-files --others --exclude-standard)
    if ($LASTEXITCODE -ne 0) { throw "git could not list the changes of $Root since $Base." }
    @($changed | Where-Object { $_ } | Sort-Object -Unique)
}

# The Gradle modules of $Root (settings.gradle.kts' includes), each with its folder, its project path and whether it is
# an Android module, whose unit tests are testDebugUnitTest; a JVM module's are test.
function Get-QuickGateModules([string]$Root) {
    $settings = Get-Content -LiteralPath (Join-Path $Root 'settings.gradle.kts') -Raw
    foreach ($match in [regex]::Matches($settings, 'include\("(:[^"]+)"\)')) {
        $project = $match.Groups[1].Value
        $folder = $project.TrimStart(':').Replace(':', '/')
        $build = Join-Path $Root "$folder/build.gradle.kts"
        $android = (Test-Path -LiteralPath $build) -and (Select-String -LiteralPath $build -Pattern 'kestrel\.android\.' -Quiet)
        [pscustomobject]@{ Folder = $folder; Project = $project; Tests = "${project}:$(if ($android) { 'testDebugUnitTest' } else { 'test' })" }
    }
}

# The tracked files of $Root under $Paths (git pathspecs) that name one of the file names $Names, in any case and not as
# the end of a longer name.
function Find-QuickGateMentions([string]$Root, [string[]]$Names, [string[]]$Paths) {
    if (@($Names).Count -eq 0) { return @() }
    $patterns = @($Names | ForEach-Object { '-e'; "(^|[^A-Za-z0-9_.-])$([regex]::Escape($_))" })
    @(& git -C $Root grep -l -i -E @patterns -- @Paths 2>$null)
}

# The .ps1 files of $Root's scripts folder, each with its path relative to $Root (with /) and its code without the lines
# that are comments.
function Read-QuickGateScripts([string]$Root) {
    $folder = (Get-Item -LiteralPath (Join-Path $Root 'scripts')).FullName
    foreach ($file in Get-ChildItem -LiteralPath $folder -Recurse -Filter *.ps1 -File) {
        [pscustomobject]@{
            Path = 'scripts/' + $file.FullName.Substring($folder.Length + 1).Replace('\', '/')
            Code = (Get-Content -LiteralPath $file.FullName | Where-Object { $_ -notmatch '^\s*#' }) -join "`n"
        }
    }
}

# The pattern of the file names $Names, in any case and not as the end of a longer name; with -Loads, only where a line
# dot-sources them.
function Get-QuickGateNamePattern([string[]]$Names, [switch]$Loads) {
    $named = '(?<![A-Za-z0-9_.-])(' + (($Names | ForEach-Object { [regex]::Escape($_) }) -join '|') + ')(?![A-Za-z0-9_-])'
    if ($Loads) { "(?im)^\s*\.\s+.*$named" } else { "(?i)$named" }
}

# The Pester files that the changed scripts $Changed reach: the scripts that load one of them, and those that load one
# of those, and so on (Read-QuickGateScripts), and of these and the changed ones, the Pester files among them and those
# that name one of them.
function Get-QuickGatePesterFiles([string]$Root, [string[]]$Changed) {
    if (@($Changed).Count -eq 0) { return @() }
    $scripts = @(Read-QuickGateScripts -Root $Root)
    $reached = [Collections.Generic.HashSet[string]]::new([string[]]@($Changed))
    $names = @($Changed | ForEach-Object { Split-Path -Leaf $_ } | Sort-Object -Unique)
    while ($names.Count -gt 0) {
        $loads = Get-QuickGateNamePattern -Names $names -Loads
        $found = @($scripts | Where-Object { -not $reached.Contains($_.Path) -and $_.Code -match $loads } | ForEach-Object { $_.Path })
        foreach ($path in $found) { $reached.Add($path) | Out-Null }
        $names = @($found | ForEach-Object { Split-Path -Leaf $_ } | Sort-Object -Unique)
    }
    $named = Get-QuickGateNamePattern -Names @($reached | ForEach-Object { Split-Path -Leaf $_ } | Sort-Object -Unique)
    @($scripts | Where-Object { $_.Path -like 'scripts/tests/*.Tests.ps1' -and ($reached.Contains($_.Path) -or $_.Code -match $named) } | ForEach-Object { $_.Path } | Sort-Object)
}

# The checks that the changed files $Files of $Root need: the Pester files (AllPester when unsure), the .ps1 files to
# analyse, the Gradle tasks and whether the adapter's tests run.
function Get-QuickGatePlan([string]$Root, [string[]]$Files) {
    $modules = @(Get-QuickGateModules -Root $Root)
    $tasks = [Collections.Generic.List[string]]::new()
    $addModule = { param($Module) foreach ($task in $Module.Tests, "$($Module.Project):ktlintCheck") { if (-not $tasks.Contains($task)) { $tasks.Add($task) } } }
    $scripts = @($Files | Where-Object { $_ -like 'scripts/*' })
    $outside = [Collections.Generic.List[string]]::new()
    foreach ($file in $Files) {
        $module = $modules | Where-Object { $file.StartsWith("$($_.Folder)/") } | Sort-Object { $_.Folder.Length } -Descending | Select-Object -First 1
        if ($module) { & $addModule $module; continue }
        if ($file -like 'build-logic/*') { if (-not $tasks.Contains(':build-logic:convention:check')) { $tasks.Add(':build-logic:convention:check') }; continue }
        if (@($QuickGateRootBuild | Where-Object { $file -like $_ }).Count -gt 0) { foreach ($each in $modules) { & $addModule $each }; continue }
        if ($file -notlike '*.md') { $outside.Add($file) }
    }
    # A module whose sources name a changed file outside the modules, as :tools:eval and :app read the registry of the test AVDs.
    $named = @(Find-QuickGateMentions -Root $Root -Names @($outside | ForEach-Object { Split-Path -Leaf $_ } | Sort-Object -Unique) -Paths @($modules | ForEach-Object { "$($_.Folder)/src" }))
    foreach ($file in $named) {
        $module = $modules | Where-Object { $file.StartsWith("$($_.Folder)/") } | Select-Object -First 1
        if ($module) { & $addModule $module }
    }
    $pester = @(Get-QuickGatePesterFiles -Root $Root -Changed $scripts | Where-Object { Test-Path -LiteralPath (Join-Path $Root $_) })
    [pscustomobject]@{
        PesterFiles = $pester
        AllPester = ($scripts.Count -gt 0 -and $pester.Count -eq 0)
        AnalysisFiles = @($scripts | Where-Object { $_ -like '*.ps1' -and (Test-Path -LiteralPath (Join-Path $Root $_)) })
        GradleTasks = @($tasks)
        Python = (@($Files | Where-Object { $_ -like 'tools/androidworld/*' }).Count -gt 0)
    }
}
