[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot/../lib/Kestrel.ps1"
    . "$PSScriptRoot/../lib/Repository.ps1"
}

Describe 'The host toolchain' {
    BeforeEach {
        $saved = @{}
        foreach ($name in 'JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'ANDROID_AVD_HOME',
            'ANDROID_EMULATOR_HOME', 'ANDROID_USER_HOME', 'ANDROID_SDK_HOME') {
            $saved[$name] = [Environment]::GetEnvironmentVariable($name)
            [Environment]::SetEnvironmentVariable($name, $null)
        }
        $sdk = Join-Path $TestDrive 'sdk with spaces'
        $other = Join-Path $TestDrive 'other sdk'
        New-Item -ItemType Directory -Force -Path $sdk, $other | Out-Null
    }

    AfterEach {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }

    It 'uses ANDROID_SDK_ROOT when ANDROID_HOME is absent and resolves native adb and home paths' {
        $env:ANDROID_SDK_ROOT = $sdk

        Use-KestrelToolchain

        $env:ANDROID_HOME | Should -BeExactly $sdk
        $adbName = if ([Environment]::OSVersion.Platform -eq 'Win32NT') { 'adb.exe' } else { 'adb' }
        Get-Adb | Should -BeExactly (Join-Path $sdk "platform-tools/$adbName")
        Get-AvdHome | Should -BeExactly (Join-Path ([Environment]::GetFolderPath('UserProfile')) '.android/avd')
    }

    It 'refuses conflicting SDK roots rather than mixing tools from two installations' {
        $env:ANDROID_HOME = $sdk
        $env:ANDROID_SDK_ROOT = $other

        { Use-KestrelToolchain } | Should -Throw '*ANDROID_HOME and ANDROID_SDK_ROOT*'
    }

    It 'accepts two spellings of the same SDK directory' {
        $env:ANDROID_HOME = $sdk
        $env:ANDROID_SDK_ROOT = Join-Path $sdk '.'

        Use-KestrelToolchain

        $env:ANDROID_HOME | Should -BeExactly $sdk
    }

    # The build's one JDK is the one that gradle/gradle-daemon-jvm.properties defines (Use-KestrelJdk), so the SDK's
    # toolchain neither needs JAVA_HOME nor picks a JDK by it: on 2026-12-12 it took Android Studio's JDK on Windows when
    # JAVA_HOME was absent, and refused to run without one elsewhere.
    It 'neither needs JAVA_HOME nor changes it' {
        $env:ANDROID_HOME = $sdk

        Use-KestrelToolchain
        $env:JAVA_HOME | Should -BeNullOrEmpty

        $env:JAVA_HOME = Join-Path $TestDrive 'any other JDK'
        Use-KestrelToolchain
        $env:JAVA_HOME | Should -BeExactly (Join-Path $TestDrive 'any other JDK')
    }
}

Describe 'The JDK of the scripts' {
    BeforeEach {
        $savedJavaHome = $env:JAVA_HOME
        $savedBuildJdk = $env:KESTREL_BUILD_JDK
        $env:KESTREL_BUILD_JDK = $null
        $root = Join-Path $TestDrive 'repository with spaces'
        $jdk = Join-Path $TestDrive 'jdk with spaces'
        New-Item -ItemType Directory -Force -Path (Join-Path $root 'build'), (Join-Path $jdk 'bin') | Out-Null
        New-Item -ItemType File -Force -Path (Join-Path $jdk "bin/$(Get-HostProgramName 'java')") | Out-Null
        Mock Get-RepositoryRoot { $root }
    }

    AfterEach {
        $env:JAVA_HOME = $savedJavaHome
        $env:KESTREL_BUILD_JDK = $savedBuildJdk
    }

    It 'is the JDK that Gradle runs the build on, which its task jdkHome names' {
        $env:JAVA_HOME = Join-Path $TestDrive 'the JDK that started PowerShell'
        Mock Invoke-GradleJob {
            [IO.File]::WriteAllText((Join-Path $root 'build/jdk-home.txt'), $jdk)
            $global:LASTEXITCODE = 0
        }

        Use-KestrelJdk

        $env:JAVA_HOME | Should -BeExactly $jdk
        Should -Invoke Invoke-GradleJob -Times 1 -Exactly -ParameterFilter {
            ($Arguments -join ' ') -ceq '--quiet --no-daemon jdkHome'
        }
    }

    # Plan 9B: every scripts\eval.ps1 call of a trial asked Gradle again, and a trial's close then waited 30 minutes for
    # the room of a Gradle run beside two emulators and failed.
    It 'asks Gradle once in a process while the build''s JDK stays defined as it was' {
        $properties = Join-Path $root 'gradle\gradle-daemon-jvm.properties'
        New-Item -ItemType Directory -Force -Path (Split-Path $properties) | Out-Null
        [IO.File]::WriteAllText($properties, "toolchainVersion=27`n")
        Mock Invoke-GradleJob {
            [IO.File]::WriteAllText((Join-Path $root 'build/jdk-home.txt'), $jdk)
            $global:LASTEXITCODE = 0
        }

        Get-KestrelJdk | Should -BeExactly $jdk
        Get-KestrelJdk | Should -BeExactly $jdk
        Should -Invoke Invoke-GradleJob -Times 1 -Exactly

        [IO.File]::WriteAllText($properties, "toolchainVersion=28`n")
        Get-KestrelJdk | Should -BeExactly $jdk
        Should -Invoke Invoke-GradleJob -Times 2 -Exactly
    }

    It 'refuses when Gradle cannot name it, and leaves JAVA_HOME as it was' {
        $env:JAVA_HOME = Join-Path $TestDrive 'the JDK that started PowerShell'
        Mock Invoke-GradleJob { $global:LASTEXITCODE = 1 }

        { Use-KestrelJdk } | Should -Throw '*jdkHome*exit code 1*'
        $env:JAVA_HOME | Should -BeExactly (Join-Path $TestDrive 'the JDK that started PowerShell')
    }

    It 'refuses a JDK home without java' {
        $empty = Join-Path $TestDrive 'no JDK'
        New-Item -ItemType Directory -Force -Path $empty | Out-Null
        Mock Invoke-GradleJob {
            [IO.File]::WriteAllText((Join-Path $root 'build/jdk-home.txt'), $empty)
            $global:LASTEXITCODE = 0
        }

        { Get-KestrelJdk } | Should -Throw "*named $empty, which has no bin/$(Get-HostProgramName 'java')."
    }

    # Before 2026-12-12 these scripts ran their Java tools on whatever JDK JAVA_HOME named, on the owner's PC Java 22.
    It 'runs every Java tool of every script on it' {
        # A Java tool: a tool of a JDK, JAVA_HOME itself, or one of the Android SDK's tools that run on JAVA_HOME's JDK.
        $javaTool = '\bbin[\\/](java|keytool|jwebserver)\b|\b(sdkmanager|avdmanager|apksigner)(?:\.bat)?\b|\$env:JAVA_HOME\b'
        # Each script and each function of the library, with its code without comments and the commands that it calls.
        $parse = {
            param([string]$Path, [switch]$Library)
            $tokens = $null
            $errors = $null
            $tree = [System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$tokens, [ref]$errors)
            $comments = @($tokens | Where-Object { $_.Kind -eq 'Comment' })
            $describe = {
                param($Node, [string]$Name)
                $code = [Text.StringBuilder]::new($Node.Extent.Text)
                $inside = $comments | Where-Object { $_.Extent.StartOffset -ge $Node.Extent.StartOffset -and $_.Extent.EndOffset -le $Node.Extent.EndOffset }
                foreach ($comment in @($inside | Sort-Object { $_.Extent.StartOffset } -Descending)) {
                    [void]$code.Remove($comment.Extent.StartOffset - $Node.Extent.StartOffset, $comment.Extent.EndOffset - $comment.Extent.StartOffset)
                }
                $calls = @($Node.FindAll({ param($n) $n -is [System.Management.Automation.Language.CommandAst] }, $true) | ForEach-Object { $_.GetCommandName() } | Where-Object { $_ })
                [pscustomobject]@{ Name = $Name; Code = $code.ToString(); Calls = $calls }
            }
            if ($Library) {
                foreach ($function in $tree.FindAll({ param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] }, $true)) { & $describe $function.Body $function.Name }
            } else {
                & $describe $tree (Split-Path -Leaf $Path)
            }
        }
        $functions = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot '../lib') -Filter '*.ps1' -File | ForEach-Object { & $parse $_.FullName -Library })
        $scripts = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot '..') -Filter '*.ps1' -File | ForEach-Object { & $parse $_.FullName })
        # The library's functions that run a Java tool, themselves or through another one, but the JDK's own functions and
        # those that set the JDK themselves before they run one (Get-EvalToolCommand).
        $running = @{}
        do {
            $grew = $false
            foreach ($function in $functions) {
                if ($running.ContainsKey($function.Name) -or $function.Name -in 'Get-KestrelJdk', 'Use-KestrelJdk' -or $function.Calls -contains 'Use-KestrelJdk') { continue }
                if ($function.Code -match $javaTool -or @($function.Calls | Where-Object { $running.ContainsKey($_) }).Count) {
                    $running[$function.Name] = $true
                    $grew = $true
                }
            }
        } while ($grew)
        $running.Keys | Should -Contain 'New-KestrelImageAvd'

        $missing = foreach ($script in $scripts) {
            $runs = $script.Code -match $javaTool -or @($script.Calls | Where-Object { $running.ContainsKey($_) }).Count
            if ($runs -and $script.Calls -notcontains 'Use-KestrelJdk') { $script.Name }
        }
        @($missing) | Should -BeNullOrEmpty
    }
}

Describe 'The JDK of the build' {
    # Until 2026-12-12 gradle.properties listed Android Studio's JDK, which the owner's PC built on, beside CI's Temurin.
    It 'is defined by gradle-daemon-jvm.properties alone: gradle.properties names no JDK folder and looks for none' {
        Get-RepositoryGradleProperty 'org.gradle.java.installations.paths' | Should -BeNullOrEmpty
        Get-RepositoryGradleProperty 'org.gradle.java.installations.auto-detect' | Should -BeExactly 'false'
    }
}

Describe 'The native repository wrapper' {
    It 'selects the wrapper for this host and preserves arguments, exit code and the caller directory' {
        $root = Join-Path $TestDrive 'repository with spaces'
        New-Item -ItemType Directory -Path $root | Out-Null
        Mock Get-RepositoryRoot { $root }
        $windows = [Environment]::OSVersion.Platform -eq 'Win32NT'
        if ($windows) {
            [IO.File]::WriteAllText((Join-Path $root 'gradlew.bat'), "@echo off`r`necho %CD%>wrapper-folder.txt`r`necho %*>wrapper-args.txt`r`nexit /b 7`r`n")
        } else {
            [IO.File]::WriteAllText((Join-Path $root 'gradlew'), "#!/bin/sh`npwd > wrapper-folder.txt`nprintf '%s\n' `"`$@`" > wrapper-args.txt`nexit 7`n")
            & chmod +x (Join-Path $root 'gradlew')
            if ($LASTEXITCODE -ne 0) { throw 'Could not make the fixture wrapper executable.' }
        }

        $before = (Get-Location).ProviderPath

        Invoke-RepositoryWrapper @('check', '-Pfixture=value with spaces')

        $LASTEXITCODE | Should -Be 7
        (Get-Location).ProviderPath | Should -BeExactly $before
        (Get-Content -LiteralPath (Join-Path $root 'wrapper-folder.txt')) | Should -BeExactly $root
        $expected = if ($windows) { @('--console=plain check "-Pfixture=value with spaces"') } else { @('--console=plain', 'check', '-Pfixture=value with spaces') }
        @(Get-Content -LiteralPath (Join-Path $root 'wrapper-args.txt')) | Should -Be $expected
    }
}

Describe 'The device host' {
    It 'accepts Windows and the opted-in hosted clean job with usable KVM, but not a generic Linux runner' {
        Mock Test-KestrelWindows { $true }
        Test-DeviceHost | Should -BeTrue
        { Assert-DeviceHost -Operation 'scripts/fixture.ps1' } | Should -Not -Throw

        Mock Test-KestrelWindows { $false }
        $names = 'GITHUB_ACTIONS', 'RUNNER_OS', 'RUNNER_ENVIRONMENT', 'KESTREL_CLEAN_KVM'
        $old = @{}
        foreach ($name in $names) { $old[$name] = [Environment]::GetEnvironmentVariable($name) }
        try {
            $env:GITHUB_ACTIONS = 'true'
            $env:RUNNER_OS = 'Linux'
            $env:RUNNER_ENVIRONMENT = 'github-hosted'
            $env:KESTREL_CLEAN_KVM = 'verified'
            Mock Test-Path { $true } -ParameterFilter { $LiteralPath -eq '/dev/kvm' }
            Test-DeviceHost | Should -BeTrue
            $env:RUNNER_ENVIRONMENT = 'self-hosted'
            Test-DeviceHost | Should -BeFalse
            $env:RUNNER_ENVIRONMENT = 'github-hosted'
            Remove-Item Env:KESTREL_CLEAN_KVM
            Test-DeviceHost | Should -BeFalse
        } finally {
            foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $old[$name]) }
        }
    }
}

Describe 'A host that runs no device' {
    BeforeAll {
        . "$PSScriptRoot/ScriptLibrary.ps1"
        $refusal = '{0} runs only on a device host: use Windows or the hosted clean KVM gate (docs/testing.md, "Linux and cloud device runs").'
        # A lock of the Gradle runs of these tests' own, never this computer's.
        $GradleRunLockName = "Local\KestrelGradleRunTest-$([guid]::NewGuid().ToString('N'))"
    }

    BeforeEach {
        Mock Test-DeviceHost { $false }
    }

    It 'refuses a device operation by its name, with the reason and where the device scripts run' {
        { Assert-DeviceHost -Operation 'scripts/fixture.ps1' } | Should -Throw -ExpectedMessage ($refusal -f 'scripts/fixture.ps1')
    }

    It 'does not assume that there are no emulators when their count is unreadable' {
        Mock Get-RunningEmulatorAvds { throw 'Cannot enumerate emulator processes.' }

        { Invoke-GradleRunGuard -Run { throw 'started Gradle' } } | Should -Throw 'Cannot enumerate emulator processes.'
    }

    It 'runs a build without the Android toolchain or capacity readings when the process count is zero' {
        Mock Get-RunningEmulatorAvds {}
        Mock Use-KestrelToolchain { throw 'read the toolchain' }
        Mock Wait-GradleMemory { throw 'read the room' }

        Invoke-GradleRunGuard -Run { 'ran' } | Should -BeExactly 'ran'
        Should -Invoke Get-RunningEmulatorAvds -Times 1 -Exactly
    }

    It 'refuses a long device script at the watchdog''s entry, before it reads the toolchain or starts the run' {
        Mock Use-KestrelToolchain { throw 'read the toolchain' }
        Mock Start-WatchedRun { throw 'started the run' }

        { Invoke-WatchedRun -Script (Join-Path $TestDrive 'scripts/fixture.ps1') } | Should -Throw -ExpectedMessage ($refusal -f 'scripts/fixture.ps1')
    }

    It 'refuses the native lifecycle operations before starting processes or creating run logs' {
        $logs = Join-Path $TestDrive 'unsupported-logs'

        { Start-DetachedProcess -FilePath 'emulator' } | Should -Throw -ExpectedMessage ($refusal -f 'Starting a detached emulator')
        { Start-WatchedRun -Script 'fixture.ps1' -Parameters @{} -LogFolder $logs -Timing $null } |
            Should -Throw -ExpectedMessage ($refusal -f 'Starting a watched device run')
        $logs | Should -Not -Exist
    }

    It 'refuses each short device script at its entry, before it reads the toolchain or reaches a device' {
        # The scripts need PowerShell 7.3, so each starts in pwsh, also when the tests run in Windows PowerShell 5.1, whose
        # 'Stop' would stop at pwsh's error output.
        $ErrorActionPreference = 'Continue'
        $arguments = @{
            'accessibility-settings.ps1' = @('-Serial', 'emulator-5560', '-Save', 'settings.json')
            'cold-boot.ps1' = @('-Serial', 'emulator-5560')
            'create-avd.ps1' = @('-Name', 'kestrel-api37b')
            'hook.ps1' = @('-Serial', 'emulator-5560', 'state')
            'install.ps1' = @('-Serial', 'emulator-5560')
            'push-models.ps1' = @('-Serial', 'emulator-5560')
            'screen.ps1' = @('-Serial', 'emulator-5560', '-Folder', 'screens')
            'start-emulator.ps1' = @('-Avd', 'kestrel-api37b')
            'stop-emulator.ps1' = @('-Serial', 'emulator-5560')
        }
        @($arguments.Keys | Sort-Object) | Should -Be @((Get-ShortDeviceScripts).Keys | Sort-Object)
        $root = Join-Path $TestDrive 'no device host'
        Copy-ScriptLibrary -Root $root -Library @(Get-ChildItem -LiteralPath "$PSScriptRoot/../lib" -File | Where-Object { $_.Name -notin $KestrelLibraryFiles } | ForEach-Object Name)
        Add-Content -LiteralPath (Join-Path $root 'scripts/lib/Host.ps1') -Value 'function Test-DeviceHost { $false }'
        # A newly registered short entry gets the same refusal just by loading the scripts' library.
        Add-Content -LiteralPath (Join-Path $root 'scripts/lib/Watchdog.ps1') -Value 'function Get-ShortDeviceScripts { @{ ''fixture.ps1'' = ''one hook call'' } }'
        $fixture = Join-Path $root 'scripts/fixture.ps1'
        Set-Content -LiteralPath $fixture -Value '. "$PSScriptRoot/lib/Kestrel.ps1"', 'throw "entered device logic"'
        $output = (& pwsh -NoProfile -File (Join-Path $PSScriptRoot 'Run-TestScript.ps1') $fixture 2>&1) -join "`n"
        $output | Should -BeExactly ($refusal -f 'scripts/fixture.ps1')
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot '../lib/Watchdog.ps1') -Destination (Join-Path $root 'scripts/lib/Watchdog.ps1') -Force
        # The first steps that every device script takes towards a device.
        Add-Content -LiteralPath (Join-Path $root 'scripts/lib/Kestrel.ps1') -Value 'function Use-KestrelToolchain { throw ''read the toolchain'' }', 'function Get-Adb { throw ''reached adb'' }'

        foreach ($name in $arguments.Keys) {
            Copy-Item -LiteralPath (Join-Path $PSScriptRoot "../$name") -Destination (Join-Path $root 'scripts')
            $output = (& pwsh -NoProfile -File (Join-Path $PSScriptRoot 'Run-TestScript.ps1') (Join-Path $root "scripts/$name") @($arguments[$name]) 2>&1) -join "`n"

            $LASTEXITCODE | Should -Be 1 -Because $name
            $output | Should -BeExactly ($refusal -f "scripts/$name") -Because $name
        }
    }
}
