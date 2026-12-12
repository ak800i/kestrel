# Builds the stand-in programs of the tests. Dot-source it in a test file's BeforeAll.

# Compiles the stand-in program <Name>.cs of this folder, with fake-json.cs, into <Name>.exe in $Folder, normally the
# test drive, and returns the program's path. The stand-ins for adb and git are compiled programs rather than PowerShell
# scripts because the tests start them about a thousand times in each shell: a compiled program starts in a few
# hundredths of a second, a PowerShell process in about a third of a second, which made the script tests several minutes
# longer. They use the C# compiler of the .NET Framework, which every Windows has, so they are C# 5, and its
# System.Web.Extensions for the JSON of their state files (fake-json.cs), which the full .NET Framework 4 installs beside
# the compiler, also on GitHub's Windows runners. On Linux, FakeProgram.csproj builds the same fixtures with the .NET
# SDK and fake-json.cs uses System.Text.Json, preserving the shared FakeJson contract.
function New-FakeProgram([string]$Name, [string]$Folder) {
    if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
        $project = Join-Path $PSScriptRoot 'FakeProgram.csproj'
        $intermediate = Join-Path $Folder "$Name-obj/"
        $output = @(& dotnet build $project --configuration Release --output $Folder --nologo --verbosity quiet `
                "-p:FakeProgramName=$Name" "-p:BaseIntermediateOutputPath=$intermediate" 2>&1)
        if ($LASTEXITCODE -ne 0) { throw "Could not compile $Name.cs: $($output -join [Environment]::NewLine)" }
        return (Join-Path $Folder $Name)
    }
    $compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
    $program = Join-Path $Folder "$Name.exe"
    $sources = @((Join-Path $PSScriptRoot "$Name.cs"), (Join-Path $PSScriptRoot 'fake-json.cs'))
    $output = @(& $compiler /nologo /target:exe /optimize+ /warnaserror+ /reference:System.Web.Extensions.dll "/out:$program" @sources)
    if ($LASTEXITCODE -ne 0) { throw "Could not compile $Name.cs: $($output -join [Environment]::NewLine)" }
    $program
}
