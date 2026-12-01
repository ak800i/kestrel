# The repository that the scripts belong to: the folder above scripts\, whatever the current folder is. Every script
# builds and reads this repository only. Gradle builds the project of its working folder, so on 1 December 2026 a run of
# scripts\install.ps1 by its full path from another worktree's folder built that folder's older Kestrel and installed it
# on kestrel-api37, whose database that build could not open. Dot-source this file.

# The repository's root folder, as a full path.
function Get-RepositoryRoot {
    [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
}

# Runs the repository's Gradle wrapper with --console=plain and the arguments, in the repository's root folder, so that
# Gradle builds this repository's project. It stands in for the wrapper itself: Gradle's output is its output, and
# $LASTEXITCODE is Gradle's exit code. The caller's current folder is put back afterwards.
function Invoke-RepositoryGradle([string[]]$Arguments) {
    $root = Get-RepositoryRoot
    Push-Location -LiteralPath $root
    try {
        & (Join-Path $root 'gradlew.bat') --console=plain @Arguments
    } finally {
        Pop-Location
    }
}
