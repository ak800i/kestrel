# Builds the copy of the scripts' library that the tests of a whole script run against, in a repository of the test
# drive. Dot-source it in a test file's BeforeAll.

# The files that scripts\lib\Kestrel.ps1 needs beside itself: what it dot-sources, and the registry of the test AVDs.
$KestrelLibraryFiles = @('Kestrel.ps1', 'Watchdog.ps1', 'TestAvds.ps1', 'test-avds.json', 'EmulatorCapacity.ps1')

# Copies scripts\lib\Kestrel.ps1 with the files that it needs ($KestrelLibraryFiles), and the further files of
# scripts\lib named in $Library, into <Root>\scripts\lib, which it makes.
function Copy-ScriptLibrary([string]$Root, [string[]]$Library = @()) {
    $folder = Join-Path $Root 'scripts\lib'
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    foreach ($file in @($KestrelLibraryFiles) + @($Library)) {
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot "..\lib\$file") -Destination $folder
    }
}
