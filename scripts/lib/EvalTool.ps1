# :tools:eval's installed copy, which scripts\eval.ps1 and scripts\androidworld.ps1 run (plan 9B): one rule for when it is
# out of date and is built again (Test-EvalStale, Update-EvalTool), and one command line that runs it
# (Get-EvalToolCommand, Invoke-Java). Dot-source this file after scripts\lib\Repository.ps1 and scripts\lib\FileTime.ps1.
# The files in $Folder and below it, without the output folders of the Gradle builds and projects there: a folder named
# build, .gradle or .kotlin is left out only beside a build.gradle.kts or settings.gradle.kts, so that this holds for
# every build under build-logic (convention, repositories and any later one), while a package folder named "build" in
# the sources (dev\kestrel\build) stays.
function Get-SourceFile([string]$Folder) {
    $project = (Test-Path -LiteralPath (Join-Path $Folder 'build.gradle.kts')) -or (Test-Path -LiteralPath (Join-Path $Folder 'settings.gradle.kts'))
    Get-ChildItem -LiteralPath $Folder -File
    foreach ($child in Get-ChildItem -LiteralPath $Folder -Directory) {
        if ($project -and $child.Name -in 'build', '.gradle', '.kotlin') { continue }
        Get-SourceFile $child.FullName
    }
}

# The newest write time of the files whose change needs a new build of the tool: its own files and the build logic's,
# outside their builds' output folders (Get-SourceFile), the version catalog and the settings.
function Get-NewestSource([string]$Root) {
    $files = @(Get-SourceFile (Join-Path $Root 'tools\eval'))
    $files += @(Get-SourceFile (Join-Path $Root 'build-logic'))
    $files += @(Get-Item -LiteralPath (Join-Path $Root 'gradle\libs.versions.toml'), (Join-Path $Root 'settings.gradle.kts'))
    ($files | Measure-Object -Property LastWriteTimeUtc -Maximum).Maximum
}

# Whether the installed copy is missing or older than a source of the tool. The sources are compared with the stamp that
# Update-EvalTool writes after a build, not with eval.jar, because installDist leaves eval.jar as it was when a change (a
# test, or a file saved without a change) does not change the jar, and the copy would then be out of date for ever. The
# stamp is in the build folder, which Get-NewestSource leaves out, and outside install\eval, which installDist empties.
function Test-EvalStale([string]$Root) {
    $jar = Join-Path $Root 'tools\eval\build\install\eval\lib\eval.jar'
    $stamp = Join-Path $Root 'tools\eval\build\eval-built.stamp'
    if (-not (Test-Path -LiteralPath $jar) -or -not (Test-Path -LiteralPath $stamp)) { return $true }
    (Get-NewestSource $Root) -gt (Get-Item -LiteralPath $stamp).LastWriteTimeUtc
}

# Runs scripts\gradle.ps1 with the arguments, its output on the console, and returns its exit code.
function Invoke-Gradle([string[]]$Arguments) {
    & (Join-Path $PSScriptRoot '..\gradle.ps1') @Arguments | Out-Host
    $LASTEXITCODE
}

# Builds the installed copy when it is out of date, and stops the Gradle daemon afterwards, also after a failed build.
# After a build that succeeded, it writes the stamp that Test-EvalStale reads, with the time at which the build started,
# so that a source saved during the build counts as newer than the copy. Returns whether the installed copy is current.
function Update-EvalTool([string]$Root) {
    if (-not (Test-EvalStale $Root)) { return $true }
    $started = [datetime]::UtcNow
    $built = Invoke-Gradle @(':tools:eval:installDist')
    Invoke-Gradle @('--stop') | Out-Null
    if ($built -ne 0) { return $false }
    $stamp = Join-Path $Root 'tools\eval\build\eval-built.stamp'
    [IO.File]::WriteAllText($stamp, '')
    Set-ItemWriteTimeUtc -Path $stamp -Time $started
    $true
}

# Runs a program with the arguments in the folder, on this console, and returns its exit code. It starts the program
# itself: a batch file such as Gradle's eval.bat would pass the arguments through cmd.exe, which changes % and &, and
# PowerShell quotes a native command's arguments differently in Windows PowerShell 5.1 and PowerShell 7. Each argument
# is quoted by the rules that java.exe and most programs use to split their command line, so that it arrives as it was
# given; a quoted argument is also never a wildcard, which java.exe would expand.
function Invoke-Java([string]$Java, [string[]]$Arguments, [string]$Directory) {
    $quoted = foreach ($argument in $Arguments) {
        # Backslashes before a quote and at the end are doubled, and each quote gets a backslash.
        '"' + [regex]::Replace($argument, '(\\*)("|\z)', { param($match) $match.Groups[1].Value * 2 + $(if ($match.Groups[2].Value) { '\"' } else { '' }) }) + '"'
    }
    $start = [Diagnostics.ProcessStartInfo]::new($Java, ($quoted -join ' '))
    $start.UseShellExecute = $false
    $start.WorkingDirectory = $Directory
    $process = [Diagnostics.Process]::Start($start)
    try {
        $process.WaitForExit()
        $process.ExitCode
    } finally {
        $process.Dispose()
    }
}

# The command line of :tools:eval's installed copy in the repository $Root, built first when it is out of date
# (Update-EvalTool): the java.exe of the build's JDK (Use-KestrelJdk in scripts\lib\Repository.ps1, which this sets), and
# the arguments before the tool's own, the scripts' folder that the tool runs scripts from, the installed copy's lib\* and
# its main class. Throws when the build failed, so that no out-of-date copy runs.
function Get-EvalToolCommand([string]$Root) {
    if (-not (Update-EvalTool $Root)) { throw 'scripts\gradle.ps1 :tools:eval:installDist failed, so :tools:eval did not run.' }
    Use-KestrelJdk
    $library = Join-Path $Root 'tools\eval\build\install\eval\lib\*'
    $scripts = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
    [pscustomobject]@{
        Java = Join-Path $env:JAVA_HOME "bin/$(Get-HostProgramName java)"
        Arguments = @("-Dkestrel.eval.scripts=$scripts", '-classpath', $library, 'dev.kestrel.eval.MainKt')
    }
}
