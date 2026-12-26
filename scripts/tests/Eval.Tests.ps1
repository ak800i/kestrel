# Tests of scripts\eval.ps1's out-of-date rule and of its rebuild (design D2 of sub-project 6). The script needs Gradle
# and a device, so the tests load only its helper functions from the script's syntax tree, and build a small tree of files
# with their own write times in the test drive. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in
# PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot/../lib/Host.ps1"
    . "$PSScriptRoot\..\lib\FileTime.ps1"
    . "$PSScriptRoot\..\lib\EvalTool.ps1"
    $tokens = $null
    $errors = $null
    $tree = [System.Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot '../eval.ps1'), [ref]$tokens, [ref]$errors)
    $helpers = @('Get-EvalDevice', 'Invoke-EvalScript')
    $functions = $tree.FindAll({
            param($node)
            $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in $helpers
        }, $true)
    foreach ($function in $functions) { . ([scriptblock]::Create($function.Extent.Text)) }
    # The toolchain and the device checks of scripts\lib, which the tests mock.
    function Use-KestrelToolchain { }
    function Use-KestrelJdk { }
    function Assert-TestDevice([string]$Serial) { }
    function Get-EmulatorHealthRefusal([string]$Serial) { }
    function Assert-NoOwnerFolder([string]$Serial) { }

    # A repository with the tool's sources, its build output, the installed copy and the stamp of its build, every file
    # written at $Time.
    function New-Repository([datetime]$Time) {
        $root = Join-Path $TestDrive ([guid]::NewGuid().ToString('N'))
        foreach ($file in 'tools\eval\build.gradle.kts', 'tools\eval\src\main\kotlin\dev\kestrel\eval\Main.kt',
            'tools\eval\src\test\kotlin\dev\kestrel\eval\CliTest.kt', 'tools\eval\build\install\eval\lib\eval.jar',
            'tools\eval\build\eval-built.stamp', 'tools\eval\build\classes\kotlin\main\Main.class',
            'build-logic\settings.gradle.kts', 'build-logic\.gradle\9.9.1\executionHistory\executionHistory.lock',
            'build-logic\convention\build.gradle.kts', 'build-logic\convention\src\main\kotlin\dev\kestrel\build\JvmLibraryConventionPlugin.kt',
            'build-logic\convention\build\libs\convention.jar', 'build-logic\convention\.kotlin\sessions\session.salive',
            'build-logic\repositories\settings.gradle.kts', 'build-logic\repositories\build.gradle.kts',
            'build-logic\repositories\src\main\java\dev\kestrel\build\repositories\RepositoriesPlugin.java',
            'build-logic\repositories\build\libs\repositories.jar', 'build-logic\repositories\.gradle\buildOutputCleanup\buildOutputCleanup.lock',
            'gradle\libs.versions.toml', 'settings.gradle.kts') {
            $path = Join-Path $root $file
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $path) | Out-Null
            [IO.File]::WriteAllText($path, 'x')
            Set-ItemWriteTimeUtc -Path $path -Time $Time
        }
        $root
    }

    function Set-WriteTime([string]$Root, [string]$File, [datetime]$Time) { Set-ItemWriteTimeUtc -Path (Join-Path $Root $File) -Time $Time }
}

Describe 'scripts\eval.ps1' {
    BeforeEach {
        $built = [datetime]::new(2026, 11, 23, 12, 0, 0, [DateTimeKind]::Utc)
        $later = $built.AddMinutes(5)
    }

    It 'parses, and finds its helpers' {
        $errors | Should -BeNullOrEmpty
        @($functions).Count | Should -Be $helpers.Count
    }

    It 'reaches file-only commands without a device host but refuses the device-backed offers command before building' {
        . "$PSScriptRoot/ScriptLibrary.ps1"
        $root = Join-Path $TestDrive 'eval entry'
        Copy-ScriptLibrary -Root $root -Library @('DeviceGuard.ps1', 'Repository.ps1', 'Session.ps1', 'FileTime.ps1', 'EvalTool.ps1')
        $scripts = Join-Path $root 'scripts'
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot '../eval.ps1') -Destination $scripts
        Add-Content -LiteralPath (Join-Path $scripts 'lib/Host.ps1') -Value 'function Test-DeviceHost { $false }'
        Set-Content -LiteralPath (Join-Path $scripts 'gradle.ps1') -Value 'throw "reached the eval build"'
        $runner = Join-Path $PSScriptRoot 'Run-TestScript.ps1'
        $ErrorActionPreference = 'Continue'
        foreach ($command in 'results', 'savings', 'list') {
            $output = (& pwsh -NoProfile -File $runner (Join-Path $scripts 'eval.ps1') $command 2>&1) -join "`n"
            $output | Should -Match 'reached the eval build'
            $LASTEXITCODE | Should -Be 2
        }
        $output = (& pwsh -NoProfile -File $runner (Join-Path $scripts 'eval.ps1') offers --device emulator-5560 2>&1) -join "`n"
        $output | Should -Match 'runs only on a device host'
    }

    It 'rebuilds when the installed copy or the stamp of its build is missing' {
        foreach ($file in 'tools\eval\build\install\eval\lib\eval.jar', 'tools\eval\build\eval-built.stamp') {
            $root = New-Repository $built
            Remove-Item -LiteralPath (Join-Path $root $file)

            Test-EvalStale $root | Should -BeTrue -Because $file
        }
    }

    It 'does not rebuild when nothing changed since the installed copy' {
        Test-EvalStale (New-Repository $built) | Should -BeFalse
    }

    It 'rebuilds when a source of the tool, the build logic, the version catalog or the settings is newer than the installed copy' {
        foreach ($file in 'tools\eval\src\main\kotlin\dev\kestrel\eval\Main.kt', 'tools\eval\build.gradle.kts',
            'build-logic\convention\src\main\kotlin\dev\kestrel\build\JvmLibraryConventionPlugin.kt', 'gradle\libs.versions.toml', 'settings.gradle.kts') {
            $root = New-Repository $built
            Set-WriteTime $root $file $later

            Test-EvalStale $root | Should -BeTrue -Because $file
        }
    }

    It 'does not rebuild for a newer file in the tool''s build folder or in build-logic''s build output' {
        $root = New-Repository $built
        Set-WriteTime $root 'tools\eval\build\classes\kotlin\main\Main.class' $later
        Set-WriteTime $root 'build-logic\convention\build\libs\convention.jar' $later

        Test-EvalStale $root | Should -BeFalse
    }

    It 'does not rebuild for a newer file in the output folders of any build under build-logic, but does for a newer source there' {
        foreach ($file in 'build-logic\repositories\build\libs\repositories.jar', 'build-logic\repositories\.gradle\buildOutputCleanup\buildOutputCleanup.lock',
            'build-logic\.gradle\9.9.1\executionHistory\executionHistory.lock', 'build-logic\convention\.kotlin\sessions\session.salive') {
            $root = New-Repository $built
            Set-WriteTime $root $file $later

            Test-EvalStale $root | Should -BeFalse -Because $file
        }
        foreach ($file in 'build-logic\repositories\src\main\java\dev\kestrel\build\repositories\RepositoriesPlugin.java',
            'build-logic\repositories\build.gradle.kts', 'build-logic\settings.gradle.kts') {
            $root = New-Repository $built
            Set-WriteTime $root $file $later

            Test-EvalStale $root | Should -BeTrue -Because $file
        }
    }

    It 'builds the installed copy only when it is out of date, and stops the Gradle daemon after the build, also after a failed one' {
        $calls = [System.Collections.Generic.List[string]]::new()
        Mock Invoke-Gradle { $calls.Add($Arguments -join ' '); 0 }

        Update-EvalTool (New-Repository $built) | Should -BeTrue
        $calls.Count | Should -Be 0

        $root = New-Repository $built
        Set-WriteTime $root 'tools\eval\build.gradle.kts' $later
        Update-EvalTool $root | Should -BeTrue
        @($calls) | Should -Be @(':tools:eval:installDist', '--stop')

        $calls.Clear()
        Mock Invoke-Gradle { $calls.Add($Arguments -join ' '); if ($Arguments -contains '--stop') { 0 } else { 1 } }
        $root = New-Repository $built
        Set-WriteTime $root 'tools\eval\build.gradle.kts' $later
        Update-EvalTool $root | Should -BeFalse
        @($calls) | Should -Be @(':tools:eval:installDist', '--stop')
        Test-EvalStale $root | Should -BeTrue
    }

    It 'is current after a build that left eval.jar as it was, because only a test of the tool changed' {
        # Times before now, because Update-EvalTool writes the stamp at the time of the build.
        $root = New-Repository ([datetime]::UtcNow.AddHours(-2))
        Set-WriteTime $root 'tools\eval\src\test\kotlin\dev\kestrel\eval\CliTest.kt' ([datetime]::UtcNow.AddHours(-1))
        $jar = (Get-Item -LiteralPath (Join-Path $root 'tools\eval\build\install\eval\lib\eval.jar')).LastWriteTimeUtc
        Mock Invoke-Gradle { 0 }
        Test-EvalStale $root | Should -BeTrue

        Update-EvalTool $root | Should -BeTrue

        (Get-Item -LiteralPath (Join-Path $root 'tools\eval\build\install\eval\lib\eval.jar')).LastWriteTimeUtc | Should -Be $jar
        Test-EvalStale $root | Should -BeFalse
    }

    It 'is out of date after a build during which a source was saved' {
        $root = New-Repository ([datetime]::UtcNow.AddHours(-2))
        Set-WriteTime $root 'tools\eval\build.gradle.kts' ([datetime]::UtcNow.AddHours(-1))
        Mock Invoke-Gradle {
            if ($Arguments -contains ':tools:eval:installDist') {
                Start-Sleep -Milliseconds 50
                Set-WriteTime $root 'tools\eval\src\main\kotlin\dev\kestrel\eval\Main.kt' ([datetime]::UtcNow)
                Start-Sleep -Milliseconds 50
            }
            0
        }

        Update-EvalTool $root | Should -BeTrue

        Test-EvalStale $root | Should -BeTrue
    }

    It 'ends with exit code 2 when scripts\gradle.ps1 throws' {
        $root = New-Repository $built
        Set-WriteTime $root 'tools\eval\build.gradle.kts' $later
        Mock Invoke-Gradle { throw 'Gradle could not start.' }

        Invoke-EvalScript $root @('list') 3>$null | Should -Be 2
    }

    It 'refuses with exit code 2 when the device that --device names fails its check, with 4 when kestrel-api37 has degraded, with 5 when it is busy and with 6 when it is not set up for a run, without running the tool' {
        Mock Invoke-Java { 0 }
        Mock Assert-TestDevice { throw 'Refusing to use emulator-5556.' }
        Mock Get-EmulatorHealthRefusal {}

        Invoke-EvalScript (New-Repository $built) @('suite', '--device', 'emulator-5556') 3>$null | Should -Be 2
        Should -Invoke Get-EmulatorHealthRefusal -Times 0 -Exactly

        Mock Assert-TestDevice {}
        Mock Get-EmulatorHealthRefusal { [pscustomobject]@{ Kind = 'Degraded'; Message = 'Refusing to start on emulator-5554: kestrel-api37 has degraded: x. Cold-boot it with scripts\cold-boot.ps1 -Serial emulator-5554, and then run this again.' } }
        Invoke-EvalScript (New-Repository $built) @('suite', '--device', 'emulator-5554') 3>$null | Should -Be 4
        Mock Get-EmulatorHealthRefusal { [pscustomobject]@{ Kind = 'Busy'; Message = 'Refusing to start on emulator-5554: kestrel-api37 is busy: x.' } }
        Invoke-EvalScript (New-Repository $built) @('suite', '--device', 'emulator-5554') 3>$null | Should -Be 5
        Mock Get-EmulatorHealthRefusal { [pscustomobject]@{ Kind = 'Misconfigured'; Message = 'Refusing to start on emulator-5554: kestrel-api37 is not set up for a run: x.' } }
        Invoke-EvalScript (New-Repository $built) @('suite', '--device', 'emulator-5554') 3>$null | Should -Be 6

        Should -Invoke Get-EmulatorHealthRefusal -Times 3 -Exactly -ParameterFilter { $Serial -eq 'emulator-5554' }
        Should -Invoke Invoke-Java -Times 0 -Exactly
    }

    It 'refuses with exit code 2, without running the tool, when the owner has a folder on the device' {
        Mock Invoke-Java { 0 }
        Mock Assert-TestDevice {}
        Mock Get-EmulatorHealthRefusal {}
        Mock Assert-NoOwnerFolder { throw 'The owner has a folder chosen on emulator-5554 (Present): nothing ran.' }

        Invoke-EvalScript (New-Repository $built) @('suite', '--device', 'emulator-5554') 3>$null | Should -Be 2

        Should -Invoke Assert-NoOwnerFolder -Times 1 -Exactly -ParameterFilter { $Serial -eq 'emulator-5554' }
        Should -Invoke Invoke-Java -Times 0 -Exactly
    }

    It 'runs the tool after the device checks passed, and checks no device when the arguments name none' {
        Mock Invoke-Java { 0 }
        Mock Get-EmulatorHealthRefusal {}

        Invoke-EvalScript (New-Repository $built) @('run', '--task', 'stand-in-hotspot', '--device', 'R58N66RVD7Z') | Should -Be 0
        Should -Invoke Get-EmulatorHealthRefusal -Times 1 -Exactly -ParameterFilter { $Serial -eq 'R58N66RVD7Z' }

        Invoke-EvalScript (New-Repository $built) @('list') | Should -Be 0
        Should -Invoke Get-EmulatorHealthRefusal -Times 1 -Exactly
        Should -Invoke Invoke-Java -Times 2 -Exactly
    }
    It 'gives scripts\androidworld.ps1 the same command line of the tool that scripts\eval.ps1 runs' {
        Mock Update-EvalTool { $true }
        Mock Use-KestrelJdk { }
        $root = New-Repository $built
        $javaHome = $env:JAVA_HOME
        $env:JAVA_HOME = Join-Path $TestDrive 'jdk'
        try {
            $tool = Get-EvalToolCommand $root
        } finally {
            $env:JAVA_HOME = $javaHome
        }

        $tool.Java | Should -BeExactly (Join-Path (Join-Path $TestDrive 'jdk') "bin/$(Get-HostProgramName java)")
        $scripts = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
        @($tool.Arguments) | Should -Be @("-Dkestrel.eval.scripts=$scripts", '-classpath', (Join-Path $root 'tools\eval\build\install\eval\lib\*'), 'dev.kestrel.eval.MainKt')
        Mock Update-EvalTool { $false }
        { Get-EvalToolCommand $root } | Should -Throw '*installDist failed*'
    }

    It 'gives the program every argument as it was, without cmd.exe, and returns its exit code' {
        # A PowerShell like this one stands in for java.exe: it writes the arguments of its own command line, which it
        # splits by the same rules, to a file.
        $probe = Join-Path $TestDrive 'arguments.ps1'
        $written = Join-Path $TestDrive 'arguments.txt'
        $given = @('50%', '%PATH%', 'a&b|c', 'x^y<z>', 'say "hi" \"', 'C:\with space\', '', 'R*?')
        [IO.File]::WriteAllText($probe, "[Environment]::GetCommandLineArgs() | Select-Object -Last $($given.Count) | ForEach-Object { [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes(`$_)) } | Set-Content -LiteralPath '$written'; exit 3")

        Invoke-Java (Get-Process -Id $PID).Path (@('-NoProfile', '-NonInteractive', '-File', $probe) + $given) $TestDrive | Should -Be 3

        $arrived = @(Get-Content -LiteralPath $written | ForEach-Object { [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($_)) })
        $arrived | Should -Be $given
    }
}
