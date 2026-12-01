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

# The version of Kestrel's database: the one file that sets it in the repository (KestrelDatabase.VERSION reads it), the
# asset that every build carries, and the path that held it in a commit before that file existed.
$DatabaseVersionFile = 'core/privacy/database-version.txt'
$DatabaseVersionAsset = 'assets/kestrel/database-version.txt'
$LegacyDatabaseSource = 'core/privacy/src/main/kotlin/dev/kestrel/privacy/db/KestrelDatabase.kt'

# The version in the text of database-version.txt, as a number. Throws for any other text.
function ConvertFrom-DatabaseVersionText([string]$Text, [string]$Source) {
    if ("$Text" -notmatch '^\s*(\d+)\s*$') { throw "$Source holds no database version: '$Text'." }
    [int]$Matches[1]
}

# The database version of the repository's files as they are, which a build of them gets.
function Get-RepositoryDatabaseVersion {
    $path = Join-Path (Get-RepositoryRoot) $DatabaseVersionFile
    ConvertFrom-DatabaseVersionText -Text ([IO.File]::ReadAllText($path)) -Source $path
}

# The database version that the APK $Path carries in its assets. Throws when it has none, as an APK built before the
# version became an asset.
function Get-ApkDatabaseVersion([string]$Path) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Path).ProviderPath)
    try {
        $entry = $archive.GetEntry($DatabaseVersionAsset)
        if (-not $entry) { throw "$Path carries no database version ($DatabaseVersionAsset); build it again with scripts\install.ps1." }
        $reader = New-Object IO.StreamReader($entry.Open())
        try { ConvertFrom-DatabaseVersionText -Text $reader.ReadToEnd() -Source "$DatabaseVersionAsset in $Path" } finally { $reader.Dispose() }
    } finally {
        $archive.Dispose()
    }
}

# The database version of the repository's commit $Commit: its database-version.txt, or, in a commit from before that
# file, the version in KestrelDatabase.kt ('const val VERSION = 6', or 'version = 3' in @Database before plan 6D), and 0
# in a commit from before Kestrel had a database. Returns $null when the repository does not have the commit.
function Get-CommitDatabaseVersion([string]$Commit) {
    $root = Get-RepositoryRoot
    $ErrorActionPreference = 'Continue'
    & git -C $root cat-file -e "$Commit^{commit}" 2>$null
    if ($LASTEXITCODE -ne 0) { return $null }
    $text = (& git -C $root show "${Commit}:$DatabaseVersionFile" 2>$null) -join "`n"
    if ($LASTEXITCODE -eq 0) { return (ConvertFrom-DatabaseVersionText -Text $text -Source "$DatabaseVersionFile at $Commit") }
    $source = (& git -C $root show "${Commit}:$LegacyDatabaseSource" 2>$null) -join "`n"
    if ($LASTEXITCODE -ne 0) { return 0 }
    if ($source -match 'const val VERSION = (\d+)' -or $source -match '\bversion = (\d+)') { return [int]$Matches[1] }
    throw "$LegacyDatabaseSource at $Commit sets no database version that the script can read."
}
