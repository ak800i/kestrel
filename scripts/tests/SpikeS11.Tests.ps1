# Tests of scripts\spike-s11.ps1 as a whole (plan 8D). The script runs in the test's PowerShell from a copy of the scripts
# folder in a repository in the test drive. adb is the fake adb (fake-adb.cs), with Kestrel installed on a fake
# kestrel-api37, and the owner-check's answer comes from a mock, so the test needs no build and no device. The script needs
# PowerShell 7.3, so the test is skipped in Windows PowerShell 5.1.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

Describe 'spike-s11.ps1' {
    BeforeAll {
        $ErrorActionPreference = 'Stop'
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        . "$PSScriptRoot\..\lib\Session.ps1"
        . "$PSScriptRoot\..\lib\Repository.ps1"
        . "$PSScriptRoot\..\lib\DeviceGuard.ps1"
        $root = Join-Path $TestDrive 'repository'
        New-Item -ItemType Directory -Path (Join-Path $root 'scripts\lib') | Out-Null
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\spike-s11.ps1') -Destination (Join-Path $root 'scripts')
        foreach ($library in 'Kestrel.ps1', 'Watchdog.ps1', 'WatchedRun.ps1', 'Session.ps1', 'Repository.ps1', 'DeviceGuard.ps1', 'Picker.ps1', 'Journal.ps1') {
            Copy-Item -LiteralPath (Join-Path $PSScriptRoot "..\lib\$library") -Destination (Join-Path $root 'scripts\lib')
        }
        $spike = Join-Path $root 'scripts\spike-s11.ps1'
        . "$PSScriptRoot\FakeProgram.ps1"
        $fakeAdb = New-FakeProgram -Name fake-adb -Folder $TestDrive
        $saved = @{}
        foreach ($name in 'JAVA_HOME', 'ANDROID_HOME', 'ANDROID_AVD_HOME', 'KESTREL_FAKE_ADB', 'KESTREL_WATCH_LOG') {
            $saved[$name] = [Environment]::GetEnvironmentVariable($name)
        }
        # Use-KestrelToolchain needs a JDK and an Android SDK folder, which the fakes do not use.
        $env:JAVA_HOME = $TestDrive
        $env:ANDROID_HOME = $TestDrive
        $env:KESTREL_FAKE_ADB = Join-Path $TestDrive 'device.json'
        # The spike runs as inside a watched run (scripts\lib\Watchdog.ps1), so it runs its work in the test's PowerShell.
        $env:KESTREL_WATCH_LOG = Join-Path $TestDrive 'run.log'
        New-Item -ItemType Directory -Path "$env:KESTREL_WATCH_LOG.watch" | Out-Null
        Mock Get-Adb { $fakeAdb }
        Mock Start-Sleep {}
        $state = [ordered]@{
            avd = 'kestrel-api37'; model = 'sdk_gphone64_x86_64'; settings = @{}; packages = @{ 'dev.kestrel' = '2026-11-20 10:11:12' }
            apks = @{ 'dev.kestrel' = @{ 'assets/kestrel/database-version.txt' = '6' } }; accounts = 1; keepsTiles = $false; failures = 0; calls = @(); refused = @()
        }
        [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))
    }

    BeforeEach {
        $KestrelTestDevices.Clear()
    }

    AfterAll {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }

    It 'refuses as its first device action when the owner has a folder on kestrel-api37, and touches nothing' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
        Mock Get-KestrelPackageNames { @('dev.kestrel') }
        Mock Read-OwnerFolderAnswer { 'store=a1 memory=b2 settings=c3 ownerFolder=present' }
        Mock Invoke-SettingsCommand { throw 'no device command may run' }

        { & $spike -Serial emulator-5554 } | Should -Throw '*unchosen on kestrel-api37*'

        Join-Path $root 'build\spike-s11-emulator-5554.txt' | Should -Not -Exist
    }
}
