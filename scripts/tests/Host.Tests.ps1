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
        $root = Join-Path $TestDrive 'repository with spaces'
        $jdk = Join-Path $TestDrive 'jdk with spaces'
        New-Item -ItemType Directory -Force -Path (Join-Path $root 'build'), (Join-Path $jdk 'bin') | Out-Null
        New-Item -ItemType File -Force -Path (Join-Path $jdk "bin/$(Get-HostProgramName 'java')") | Out-Null
        Mock Get-RepositoryRoot { $root }
    }

    AfterEach {
        $env:JAVA_HOME = $savedJavaHome
    }

    It 'is the JDK that Gradle runs the build on, which its task jdkHome names' {
        $env:JAVA_HOME = Join-Path $TestDrive 'the JDK that started PowerShell'
        Mock Invoke-RepositoryGradle {
            [IO.File]::WriteAllText((Join-Path $root 'build/jdk-home.txt'), $jdk)
            $global:LASTEXITCODE = 0
        }

        Use-KestrelJdk

        $env:JAVA_HOME | Should -BeExactly $jdk
        Should -Invoke Invoke-RepositoryGradle -Times 1 -Exactly -ParameterFilter {
            ($Arguments -join ' ') -ceq '--quiet --no-daemon jdkHome'
        }
    }

    It 'refuses when Gradle cannot name it, and leaves JAVA_HOME as it was' {
        $env:JAVA_HOME = Join-Path $TestDrive 'the JDK that started PowerShell'
        Mock Invoke-RepositoryGradle { $global:LASTEXITCODE = 1 }

        { Use-KestrelJdk } | Should -Throw '*jdkHome*exit code 1*'
        $env:JAVA_HOME | Should -BeExactly (Join-Path $TestDrive 'the JDK that started PowerShell')
    }

    It 'refuses a JDK home without java' {
        $empty = Join-Path $TestDrive 'no JDK'
        New-Item -ItemType Directory -Force -Path $empty | Out-Null
        Mock Invoke-RepositoryGradle {
            [IO.File]::WriteAllText((Join-Path $root 'build/jdk-home.txt'), $empty)
            $global:LASTEXITCODE = 0
        }

        { Get-KestrelJdk } | Should -Throw "*named $empty, which has no bin/$(Get-HostProgramName 'java')."
    }

    # Before 2026-12-12 these scripts ran their Java tools on whatever JDK JAVA_HOME named, on the owner's PC Java 22.
    It 'runs every Java tool of every script on it' {
        # A Java tool: a tool of a JDK, JAVA_HOME itself, or one of the Android SDK's tools that run on JAVA_HOME's JDK.
        $javaTool = '\bbin[\\/](java|keytool|jwebserver)\b|\b(sdkmanager|avdmanager|apksigner)\.bat\b|\$env:JAVA_HOME\b'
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
        # The library's functions that run a Java tool, themselves or through another one, but the JDK's own functions.
        $running = @{}
        do {
            $grew = $false
            foreach ($function in $functions) {
                if ($running.ContainsKey($function.Name) -or $function.Name -in 'Get-KestrelJdk', 'Use-KestrelJdk') { continue }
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

Describe 'The Linux build and device boundary' {
    BeforeEach {
        Mock Test-KestrelWindows { $false }
    }

    It 'detects running emulators without CIM, so a build cannot bypass the capacity guard' {
        Mock Get-Process { @(
            [pscustomobject]@{ ProcessName = 'qemu-system-x86_64' }
            [pscustomobject]@{ ProcessName = 'pwsh' }
            [pscustomobject]@{ ProcessName = 'qemu-system-x86_64-headless' }
        ) }

        @(Get-RunningEmulatorAvds) | Should -Be @('qemu-system-x86_64', 'qemu-system-x86_64-headless')
        { Read-HostMemory } | Should -Throw '*Linux device execution is not supported*'
    }

    It 'refuses unported native lifecycle operations before starting processes or creating run logs' {
        $logs = Join-Path $TestDrive 'unsupported-logs'

        { Start-DetachedProcess -FilePath 'emulator' } | Should -Throw '*Linux device execution is not supported*'
        { Start-WatchedRun -Script 'fixture.ps1' -Parameters @{} -LogFolder $logs -Timing $null } |
            Should -Throw '*Linux device execution is not supported*'
        $logs | Should -Not -Exist
    }
}
