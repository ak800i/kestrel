# Tests of scripts\install.ps1 as a whole. The script runs in the test's PowerShell from a copy of the scripts folder in a
# repository in the test drive, next to a fake gradlew.bat, which writes down its arguments and its working folder and
# makes an APK that carries the database version that a test gives it. adb is the fake adb (fake-adb.cs), so the tests
# need no build and no device. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

Describe 'install.ps1' {
    BeforeAll {
        $ErrorActionPreference = 'Stop'
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        . "$PSScriptRoot\..\lib\Session.ps1"
        . "$PSScriptRoot\..\lib\Repository.ps1"
        . "$PSScriptRoot\..\lib\DeviceGuard.ps1"
        $root = Join-Path $TestDrive 'repository'
        New-Item -ItemType Directory -Path (Join-Path $root 'scripts\lib') | Out-Null
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\install.ps1') -Destination (Join-Path $root 'scripts')
        foreach ($library in 'Kestrel.ps1', 'Session.ps1', 'Repository.ps1', 'DeviceGuard.ps1') {
            Copy-Item -LiteralPath (Join-Path $PSScriptRoot "..\lib\$library") -Destination (Join-Path $root 'scripts\lib')
        }
        $install = Join-Path $root 'scripts\install.ps1'
        $apk = Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk'
        $gradleCall = Join-Path $root 'gradlew-call.txt'
        Set-Content -LiteralPath (Join-Path $root 'gradlew.bat') -Encoding Ascii -Value @(
            '@echo off'
            'powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0fake-gradlew.ps1" %*'
            'exit /b %ERRORLEVEL%'
        )
        # The fake Gradle: it writes down its working folder and arguments, and makes the debug APK with the database version
        # in KESTREL_FAKE_APK_VERSION.
        Set-Content -LiteralPath (Join-Path $root 'fake-gradlew.ps1') -Value @(
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-call.txt''), "$((Get-Location).ProviderPath) $($args -join '' '')")'
            '$apk = Join-Path $PSScriptRoot ''app\build\outputs\apk\debug\app-debug.apk'''
            'New-Item -ItemType Directory -Path (Split-Path $apk) -Force | Out-Null'
            'Remove-Item -LiteralPath $apk -ErrorAction SilentlyContinue'
            'Add-Type -AssemblyName System.IO.Compression.FileSystem'
            '$archive = [IO.Compression.ZipFile]::Open($apk, ''Create'')'
            '$writer = New-Object IO.StreamWriter($archive.CreateEntry(''assets/kestrel/database-version.txt'').Open())'
            '$writer.Write("$env:KESTREL_FAKE_APK_VERSION`n")'
            '$writer.Dispose()'
            '$archive.Dispose()'
            'exit 0'
        )
        . "$PSScriptRoot\FakeProgram.ps1"
        $fakeAdb = New-FakeProgram -Name fake-adb -Folder $TestDrive
        $saved = @{}
        foreach ($name in 'JAVA_HOME', 'ANDROID_HOME', 'ANDROID_AVD_HOME', 'KESTREL_FAKE_ADB', 'KESTREL_FAKE_APK_VERSION') {
            $saved[$name] = [Environment]::GetEnvironmentVariable($name)
        }
        # Use-KestrelToolchain needs a JDK and an Android SDK folder, which the fakes do not use.
        $env:JAVA_HOME = $TestDrive
        $env:ANDROID_HOME = $TestDrive
        $env:KESTREL_FAKE_ADB = Join-Path $TestDrive 'device.json'
        Mock Get-Adb { $fakeAdb }

        # Gives the fake kestrel-api37 Kestrel, whose APK records the database version -Record, or else names the commit
        # -Commit of a debug build.
        function Set-FakeDevice([string]$Record, [string]$Commit) {
            $files = @{}
            if ($Record) { $files['assets/kestrel/database-version.txt'] = $Record }
            if ($Commit) { $files['assets/build/commit.txt'] = $Commit }
            $state = [ordered]@{
                avd = 'kestrel-api37'; model = 'sdk_gphone64_x86_64'; settings = @{}; packages = @{ 'dev.kestrel' = '2026-11-20 10:11:12' }
                apks = @{ 'dev.kestrel' = $files }; accounts = 1; keepsTiles = $false; failures = 0; calls = @(); refused = @()
            }
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))
        }

        function Get-FakeInstall { @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls | Where-Object { $_ -like 'install *' }) }
    }

    BeforeEach {
        Set-FakeDevice -Record '6'
        $env:KESTREL_FAKE_APK_VERSION = '6'
        Remove-Item -LiteralPath $gradleCall -ErrorAction SilentlyContinue
        Mock Write-Host {}
        Mock Read-OwnerFolderAnswer { 'store=a1 memory=b2 settings=c3 ownerFolder=none' }
    }

    AfterAll {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }

    It 'builds and installs the repository that it belongs to when it runs from another folder' {
        $elsewhere = Join-Path $TestDrive 'elsewhere'
        New-Item -ItemType Directory -Path $elsewhere -Force | Out-Null
        Push-Location -LiteralPath $elsewhere
        try {
            & $install -Serial emulator-5554
        } finally {
            Pop-Location
        }

        $LASTEXITCODE | Should -Be 0
        (Get-Content -LiteralPath $gradleCall) | Should -BeExactly "$root --console=plain :app:assembleDebug kestrelAudit"
        Get-FakeInstall | Should -BeExactly @("install -r $apk")
    }

    It 'refuses to install a build whose database is older than that of the Kestrel on the device' {
        $env:KESTREL_FAKE_APK_VERSION = '5'

        { & $install -Serial emulator-5554 } |
            Should -Throw -ExpectedMessage "Refusing to put $apk on emulator-5554: its database version is 5, and the Kestrel there has version 6, as its APK records it. *"
        Get-FakeInstall | Should -BeNullOrEmpty
    }

    It 'refuses when the database version of the Kestrel there is unknown, and installs when the operator states it' {
        Set-FakeDevice -Commit (('c' * 40) + ' 1')

        { & $install -Serial emulator-5554 } |
            Should -Throw -ExpectedMessage "Refusing to put $apk on emulator-5554: the database version of the Kestrel there is unknown, *"
        Get-FakeInstall | Should -BeNullOrEmpty

        & $install -Serial emulator-5554 -InstalledDatabaseVersion 6

        $LASTEXITCODE | Should -Be 0
        Get-FakeInstall | Should -BeExactly @("install -r $apk")
    }

    It 'refuses, before it builds anything, when the owner has a folder on kestrel-api37' {
        Mock Read-OwnerFolderAnswer { 'store=a1 memory=b2 settings=c3 ownerFolder=present' }

        { & $install -Serial emulator-5554 } | Should -Throw '*nothing was installed*'

        $gradleCall | Should -Not -Exist
        Get-FakeInstall | Should -BeNullOrEmpty
    }
}
