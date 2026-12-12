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
        $jdk = Join-Path $TestDrive 'jdk with spaces'
        $sdk = Join-Path $TestDrive 'sdk with spaces'
        New-Item -ItemType Directory -Force -Path $jdk, $sdk | Out-Null
        $env:JAVA_HOME = $jdk
    }

    AfterEach {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }

    It 'uses ANDROID_SDK_ROOT when ANDROID_HOME is absent and resolves native adb and home paths' {
        $env:ANDROID_SDK_ROOT = $sdk

        Use-KestrelToolchain

        $env:JAVA_HOME | Should -BeExactly $jdk
        $env:ANDROID_HOME | Should -BeExactly $sdk
        $adbName = if ([Environment]::OSVersion.Platform -eq 'Win32NT') { 'adb.exe' } else { 'adb' }
        Get-Adb | Should -BeExactly (Join-Path $sdk "platform-tools/$adbName")
        Get-AvdHome | Should -BeExactly (Join-Path ([Environment]::GetFolderPath('UserProfile')) '.android/avd')
    }

    It 'refuses conflicting SDK roots rather than mixing tools from two installations' {
        $env:ANDROID_HOME = $sdk
        $env:ANDROID_SDK_ROOT = $jdk

        { Use-KestrelToolchain } | Should -Throw '*ANDROID_HOME and ANDROID_SDK_ROOT*'
    }

    It 'accepts two spellings of the same SDK directory' {
        $env:ANDROID_HOME = $sdk
        $env:ANDROID_SDK_ROOT = Join-Path $sdk '.'

        Use-KestrelToolchain

        $env:ANDROID_HOME | Should -BeExactly $sdk
    }

    It 'rejects a missing explicit JDK instead of silently selecting another installation' {
        $env:JAVA_HOME = Join-Path $TestDrive 'missing-jdk'
        $env:ANDROID_HOME = $sdk

        { Use-KestrelToolchain } | Should -Throw '*JAVA_HOME*missing-jdk*'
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
