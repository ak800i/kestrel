# The repository that the scripts belong to: the folder above scripts\, whatever the current folder is. Every script
# builds and reads this repository only. Gradle builds the project of its working folder, so on 1 December 2026 a run of
# scripts\install.ps1 by its full path from another worktree's folder built that folder's older Kestrel and installed it
# on kestrel-api37, whose database that build could not open. Dot-source this file; Invoke-RepositoryGradle also needs
# scripts\lib\Kestrel.ps1 (Wait-GradleMemory, and Invoke-TimedProcess for Get-GradleDaemonStatus) and
# scripts\lib\DeviceGuard.ps1 (Test-GradleArgumentsNameTask, Assert-NoGradleConsoleArgument). It loads
# scripts\lib\Session.ps1 itself, for Get-KestrelJdk's build job (Invoke-GradleJob).
. "$PSScriptRoot/Host.ps1"
. "$PSScriptRoot/Session.ps1"

# Gradle's console mode in every run of the scripts, and the only place that sets it: the plain console, which writes its
# output line by line, as CI's logs and the scripts' output files need. Gradle refuses a second --console option, even an
# identical one ("Multiple arguments were provided for command-line option '--console'"), so no caller passes one
# (Invoke-RepositoryGradle refuses it; Assert-NoGradleConsoleArgument in scripts\lib\DeviceGuard.ps1).
$GradleConsoleArgument = '--console=plain'

function Get-RepositoryWrapper {
    Join-Path (Get-RepositoryRoot) (Get-HostProgramName -Name 'gradlew' -WindowsSuffix '.bat')
}

# The repository's root folder, as a full path.
function Get-RepositoryRoot {
    $tree = [IO.DirectoryInfo]::new([IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..')))
    if ($tree.Name -ceq 'clean-host' -and $tree.Parent.Name -ceq 'build') {
        $root = $tree.Parent.Parent.FullName
        $actual = & git -C $tree.FullName rev-parse --show-toplevel
        if ($LASTEXITCODE -ne 0 -or [IO.Path]::GetFullPath($actual) -ne $root) { throw "The clean host bundle does not belong to the worktree $root." }
        return $root
    }
    $tree.FullName
}

# The app's universal APK of a build type, which the scripts install and the emulator and the device tests run. Gradle
# names it (applyKestrelApks in build-logic\convention\src\main\kotlin\dev\kestrel\build\KestrelApks.kt); a release also
# has an APK of each ABI of KestrelAbis.RELEASE_SPLITS, which no script installs.
function Get-KestrelApk([Parameter(Mandatory = $true)][ValidateSet('debug', 'release')][string]$BuildType, [string]$Root = (Get-RepositoryRoot)) {
    Join-Path $Root "app/build/outputs/apk/$BuildType/app-universal-$BuildType.apk"
}

# The folder of the controller's locks (process rule 9): .superpowers\sdd of the repository's main worktree, which every
# worktree shares, so that a script in any worktree sees the locks that the controller and the other tasks take there
# (Enter-AvdLock in scripts\lib\Session.ps1). It is the one place that names that folder. git's common folder, the .git of
# the main worktree, names the main worktree from any linked one. Throws when git cannot name it.
function Get-LockFolder {
    Join-Path (Get-MainWorktree) '.superpowers\sdd'
}

function Get-MainWorktree {
    $root = Get-RepositoryRoot
    $common = & git -C $root rev-parse --path-format=absolute --git-common-dir
    if ($LASTEXITCODE -ne 0 -or -not $common) { throw "git cannot name the common folder of the repository $root, so the main worktree's lock folder is unknown." }
    $commonFolder = [IO.DirectoryInfo]::new([IO.Path]::GetFullPath("$common".Trim()))
    if ($commonFolder.Name -cne '.git') { throw "git's common folder $($commonFolder.FullName) of $root is not the .git of a main worktree." }
    $commonFolder.Parent.FullName
}

function Get-KestrelWorktrees {
    $listing = git -C (Get-RepositoryRoot) -c core.quotePath=false worktree list --porcelain -z
    if ($LASTEXITCODE) { throw 'Could not list Git worktrees.' }
    foreach ($entry in ($listing -join '') -split "`0") {
        if ($entry.StartsWith('worktree ')) { [IO.Path]::GetFullPath($entry.Substring(9)) }
    }
}

function Assert-TreePath([string]$Root, [string]$Path) {
    $comparison = if (Test-KestrelWindows) { [StringComparison]::OrdinalIgnoreCase } else { [StringComparison]::Ordinal }
    $prefix = [IO.Path]::GetFullPath($Root) + [IO.Path]::DirectorySeparatorChar
    $full = [IO.Path]::GetFullPath($Path)
    if (!$full.StartsWith($prefix, $comparison)) { throw "Path outside $Root." }
    $part = $Root
    foreach ($name in $full.Substring($prefix.Length).Split([IO.Path]::DirectorySeparatorChar)) {
        if ($name -eq '.git' -or $name.Contains(':')) { throw 'Not an ordinary worktree path.' }
        $part = Join-Path $part $name
        if ((Test-Path -LiteralPath $part) -and ([IO.File]::GetAttributes($part) -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Refusing a linked path: $part."
        }
    }
}

function Get-OwnerConfigFile { 'corpus\owner\a71-config.json' }
function Get-CaptureKeysFile { 'eval\local\pcapdroid-keys.json' }

# Runs the repository's Gradle wrapper with $GradleConsoleArgument and the arguments, in the repository's root folder, so
# that Gradle builds this repository's project. It is the scripts' one way to Gradle (scripts\gradle.ps1, connected-test.ps1,
# install.ps1 and Get-KestrelJdk run Gradle only through it, as build jobs under the build jobs' lock: Invoke-GradleJob in
# scripts\lib\Session.ps1), so it is also where a caller's own --console option is refused, before
# anything else and whatever the caller is: it throws without waiting for the room of a run and without starting Gradle
# (Assert-NoGradleConsoleArgument). It stands in for the wrapper itself: Gradle's output is its output, and
# $LASTEXITCODE is Gradle's exit code. The caller's current folder is put back afterwards. A call that names a task runs,
# while two emulators run, under the lock of the Gradle runs, after waiting until this computer has the room of a Gradle
# run beside them, and throws when it does not get the lock or the room in time (Invoke-GradleRunGuard and
# Wait-GradleMemory in scripts\lib\EmulatorCapacity.ps1); a call without a task, such as --stop, does not wait.
function Invoke-RepositoryGradle([string[]]$Arguments) {
    Assert-NoGradleConsoleArgument -Arguments $Arguments
    if (Test-GradleArgumentsNameTask -Arguments $Arguments) {
        Invoke-GradleRunGuard -Run { Invoke-RepositoryWrapper $Arguments }
    } else {
        Invoke-RepositoryWrapper $Arguments
    }
}

# Runs the repository's Gradle wrapper with $GradleConsoleArgument and the arguments, in the repository's root folder, and
# puts the caller's current folder back afterwards (Invoke-RepositoryGradle).
function Invoke-RepositoryWrapper([string[]]$Arguments) {
    $root = Get-RepositoryRoot
    Push-Location -LiteralPath $root
    try {
        & (Get-RepositoryWrapper) $GradleConsoleArgument @Arguments
    } finally {
        Pop-Location
    }
}

# The home folder of the JDK that Gradle runs the build on: the build's one JDK, which gradle\gradle-daemon-jvm.properties
# defines and Gradle provisions in every environment (docs\building.md, "The JDK"). Gradle's task jdkHome writes it into
# build\jdk-home.txt; the run uses no daemon, so that none stays behind, holding memory, beside a device run. It is a build
# job like every Gradle run of the scripts (Invoke-GradleJob in scripts\lib\Session.ps1), so that another job's --stop
# cannot end it: on 25 December 2026 one did, and eval.ps1 did not start. Throws when Gradle fails or names a folder
# without java. The answer is kept in this process's environment (KESTREL_BUILD_JDK) with the SHA-256 of that
# definition, and is used again while the definition is unchanged and the folder still has java, so that a script that
# calls a Java tool many times, such as a benchmark trial's scripts\eval.ps1 calls, asks Gradle once and never waits
# again for the room of a Gradle run beside the emulators.
function Get-KestrelJdk {
    $java = "bin/$(Get-HostProgramName 'java')"
    $definition = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path (Get-RepositoryRoot) 'gradle/gradle-daemon-jvm.properties') -ErrorAction SilentlyContinue).Hash
    if ($definition -and $env:KESTREL_BUILD_JDK) {
        $known, $folder = $env:KESTREL_BUILD_JDK -split '\|', 2
        if ($known -ceq $definition -and (Test-Path -LiteralPath (Join-Path $folder $java) -PathType Leaf)) { return $folder }
    }
    Invoke-GradleJob @('--quiet', '--no-daemon', 'jdkHome') | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Gradle's task jdkHome, which names the build's JDK, failed with exit code $LASTEXITCODE." }
    $jdk = [IO.File]::ReadAllText((Join-Path (Get-RepositoryRoot) 'build/jdk-home.txt')).Trim()
    if (-not (Test-Path -LiteralPath (Join-Path $jdk $java) -PathType Leaf)) {
        throw "Gradle's task jdkHome named $jdk, which has no $java."
    }
    if ($definition) { $env:KESTREL_BUILD_JDK = "$definition|$jdk" }
    $jdk
}

# Sets JAVA_HOME of this process to the build's one JDK (Get-KestrelJdk), for the scripts that run a tool of a JDK, such
# as java, keytool or jwebserver, or one of the Android SDK's tools that run on Java, such as sdkmanager, avdmanager or
# apksigner, which take the JDK that JAVA_HOME names.
function Use-KestrelJdk {
    $env:JAVA_HOME = Get-KestrelJdk
}

# The value of the property $Name in the repository's gradle.properties, as Gradle reads a 'name=value' line there, or
# $null when the file has no such line.
function Get-RepositoryGradleProperty([string]$Name) {
    $path = Join-Path (Get-RepositoryRoot) 'gradle.properties'
    if (-not (Test-Path -LiteralPath $path)) { return $null }
    foreach ($line in [IO.File]::ReadAllLines($path)) {
        if ($line -match '^\s*([^#!=:\s][^=:]*?)\s*[=:]\s*(.*)$' -and $Matches[1] -ceq $Name) { return $Matches[2].Trim() }
    }
    $null
}

# The answer of the repository's Gradle wrapper to --status: its daemons of the repository's Gradle version, each with its
# process ID and whether it is IDLE or BUSY (ConvertFrom-GradleStatus in scripts\lib\EmulatorCapacity.ps1), as lines. It
# starts no daemon and no build, and waits at most $TimeoutSeconds, by default $GradleStatusSeconds (Invoke-TimedProcess in
# scripts\lib\Kestrel.ps1); throws when the wrapper does not answer in time or fails.
function Get-GradleDaemonStatus([int]$TimeoutSeconds = $GradleStatusSeconds) {
    $root = Get-RepositoryRoot
    Push-Location -LiteralPath $root
    try {
        $answer = Invoke-TimedProcess -FilePath (Get-RepositoryWrapper) -ArgumentList '--status', $GradleConsoleArgument -TimeoutSeconds $TimeoutSeconds
    } finally {
        Pop-Location
    }
    if (-not $answer.Completed) { throw "gradlew --status did not answer within $TimeoutSeconds s." }
    if ($answer.ExitCode -ne 0) { throw "gradlew --status failed with exit code $($answer.ExitCode)." }
    @("$($answer.Output)" -split '\r?\n')
}

# The longest that Get-GradleDaemonStatus waits for the wrapper's answer; it takes a few seconds.
$GradleStatusSeconds = 60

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
