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
        . "$PSScriptRoot\ScriptLibrary.ps1"
        Copy-ScriptLibrary -Root $root -Library 'Session.ps1', 'Repository.ps1', 'DeviceGuard.ps1'
        # A repository of its own, whose .superpowers\sdd holds the build jobs' lock (Get-LockFolder).
        git -C $root init -q
        # This computer for the memory guard of every Gradle run (Wait-GradleMemory), from the files of Set-FakeHostRoom.
        Set-FakeHostRoom -Root $root
        $install = Join-Path $root 'scripts\install.ps1'
        $apk = Join-Path $root 'app\build\outputs\apk\debug\app-universal-debug.apk'
        $gradleCall = Join-Path $root 'gradlew-call.txt'
        New-TestScriptLauncher -Path (Join-Path $root (Get-HostProgramName 'gradlew' '.bat')) -Script (Join-Path $root 'fake-gradlew.ps1')
        # The fake Gradle: it writes down its working folder and arguments, and makes the debug APK with the database version
        # in KESTREL_FAKE_APK_VERSION.
        Set-Content -LiteralPath (Join-Path $root 'fake-gradlew.ps1') -Value @(
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-call.txt''), "$((Get-Location).ProviderPath) $($args -join '' '')")'
            # Who held the build jobs' lock while this Gradle run ran.
            '$jobLock = Join-Path $PSScriptRoot ''.superpowers\sdd\gradle.lock'''
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-lock.txt''), $(if (Test-Path -LiteralPath $jobLock) { [IO.File]::ReadAllText($jobLock) } else { ''none'' }))'
            '$apk = Join-Path $PSScriptRoot ''app\build\outputs\apk\debug\app-universal-debug.apk'''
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
        foreach ($name in 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'ANDROID_AVD_HOME', 'KESTREL_FAKE_ADB', 'KESTREL_FAKE_APK_VERSION') {
            $saved[$name] = [Environment]::GetEnvironmentVariable($name)
        }
        # Use-KestrelToolchain needs an Android SDK folder, which the fakes do not use.
        $env:ANDROID_HOME = $TestDrive
        $env:ANDROID_SDK_ROOT = $null
        $env:KESTREL_FAKE_ADB = Join-Path $TestDrive 'device.json'
        Mock Get-Adb { $fakeAdb }

        # Gives the fake kestrel-api37 Kestrel, whose APK records the database version -Record, or else names the commit
        # -Commit of a debug build, and holds the traits -Traits (none for a build from before plan 8F's Task 5). -Rows are
        # Kestrel's settings rows, of which -Damaged fail their check, -Pids the answers of pidof in turn, and an install
        # puts a strict build in place of Kestrel's APK. With -Unreadable, the device cannot open Kestrel's APK.
        function Set-FakeDevice([string]$Record, [string]$Commit, [string]$Traits = 'strict-legacy-reads', [hashtable]$Rows = @{},
            [string[]]$Damaged = @(), [string[]]$Pids = @('4242'), [switch]$Unreadable) {
            $files = @{}
            if ($Record) { $files['assets/kestrel/database-version.txt'] = $Record }
            if ($Commit) { $files['assets/build/commit.txt'] = $Commit }
            if ($Traits) { $files['assets/build/traits.txt'] = "$Traits`n" }
            $new = @{ 'assets/kestrel/database-version.txt' = '6'; 'assets/build/traits.txt' = "strict-legacy-reads`n" }
            $state = [ordered]@{
                avd = 'kestrel-api37'; model = 'sdk_gphone64_x86_64'; settings = @{}; packages = @{ 'dev.kestrel' = '2026-11-20 10:11:12' }
                apks = @{ 'dev.kestrel' = $files }; installs = @{ 'dev.kestrel' = $new }; unreadableApks = @(if ($Unreadable) { 'dev.kestrel' })
                pids = $Pids; settingsRows = $Rows; damagedRows = $Damaged; accounts = 1; keepsTiles = $false; failures = 0; calls = @(); refused = @()
            }
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))
        }

        function Get-FakeState { [IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json }

        function Get-FakeInstall { @((Get-FakeState).calls | Where-Object { $_ -like 'install *' }) }

        # The commands that the fake adb received before its install, or all of them when nothing was installed.
        function Get-CallsBeforeInstall {
            $calls = @((Get-FakeState).calls)
            $install = [array]::FindIndex([string[]]$calls, [Predicate[string]] { param($c) $c -like 'install *' })
            if ($install -lt 0) { $calls } else { $calls | Select-Object -First $install }
        }

        # The checks that need Kestrel's answer start its process with a content call, as scripts\hook.ps1 does.
        function Send-FakeHook([string]$Serial, [string]$Method) {
            & $fakeAdb -s $Serial shell "content call --uri content://dev.kestrel.hooks --method $Method" | Out-Null
        }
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

    # Its build is a build job, as gradle.ps1's and connected-test.ps1's are: it holds the build jobs' lock (gradle.lock) while
    # Gradle runs, so that another job's --stop cannot end it (Invoke-GradleJob).
    It 'builds under the build jobs'' lock, and builds and installs nothing while another job holds it' {
        $jobLock = Join-Path $root '.superpowers\sdd\gradle.lock'
        $timeout = $env:KESTREL_LOCK_TIMEOUT_SECONDS
        $env:KESTREL_LOCK_TIMEOUT_SECONDS = '1'
        New-Item -ItemType File -Path $jobLock -Force -Value 'another, since yesterday' | Out-Null
        try {
            { & $install -Serial emulator-5554 } | Should -Throw -ExpectedMessage 'Timed out after 1 seconds waiting for gradle, held by another.'
            $gradleCall | Should -Not -Exist
            Get-FakeInstall | Should -BeNullOrEmpty
        } finally {
            Remove-Item -LiteralPath $jobLock
            $env:KESTREL_LOCK_TIMEOUT_SECONDS = $timeout
        }

        & $install -Serial emulator-5554

        $LASTEXITCODE | Should -Be 0
        [IO.File]::ReadAllText((Join-Path $root 'gradlew-lock.txt')) | Should -Not -BeExactly 'none'
        $jobLock | Should -Not -Exist
        Get-FakeInstall | Should -BeExactly @("install -r $apk")
    }

    It 'waits for the room of a Gradle run beside two emulators, as every Gradle run of the scripts does, and builds and installs nothing without it' {
        Set-Content -LiteralPath (Join-Path $root 'fake-emulators.txt') -Value 'kestrel-api37', 'kestrel-api37b'
        Set-Content -LiteralPath (Join-Path $root 'fake-memory.txt') -Value '1659', '9000'
        try {
            { & $install -Serial emulator-5554 } | Should -Throw -ExpectedMessage 'Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: *'
        } finally {
            Remove-Item -LiteralPath (Join-Path $root 'fake-emulators.txt'), (Join-Path $root 'fake-memory.txt') -ErrorAction SilentlyContinue
        }
        $gradleCall | Should -Not -Exist
        Get-FakeInstall | Should -BeNullOrEmpty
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

    # Plan 8F (review round 2, C1): a plan 8E build deletes a damaged routines row at every start of its process, so the
    # handover starts nothing of it and checks the new build after the install.
    It 'hands a build without strict reads over without starting it, and checks the new build after the install' {
        Set-FakeDevice -Record '6' -Traits '' -Rows @{ routines = 'damaged bytes 0a1b'; 'routine-signatures' = 'bytes 2c3d' } -Damaged @('routines') -Pids @('4242')
        $hosted = [Collections.Generic.List[string]]::new()
        Mock Write-Host { $hosted.Add("$Object") }
        Mock Read-OwnerFolderAnswer { Send-FakeHook $Serial 'CUSTOMIZATION_EVAL'; 'store=a1 memory=b2 settings=c3 ownerFolder=none folder=d4' }
        Mock Get-KestrelProfiles { Send-FakeHook $Serial 'PROVIDER_STANDIN'; [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' } }

        & $install -Serial emulator-5554

        $LASTEXITCODE | Should -Be 0
        Get-FakeInstall | Should -BeExactly @("install -r $apk")
        $before = @(Get-CallsBeforeInstall)
        @($before | Where-Object { $_ -match '^(content call|am) ' }) | Should -BeNullOrEmpty
        @($before | Where-Object { $_ -like 'pidof dev.kestrel || true*' }).Count | Should -Be 2
        $hosted | Should -Contain "The owner's folder check before the install is skipped: the installed build reads the old routines with repairs; the folder check runs after the install."
        $after = @((Get-FakeState).calls | Select-Object -Skip ($before.Count + 1))
        @($after | Where-Object { $_ -like 'content call *' }) | Should -BeExactly @(
            'content call --uri content://dev.kestrel.hooks --method CUSTOMIZATION_EVAL'
            'content call --uri content://dev.kestrel.hooks --method PROVIDER_STANDIN'
            'content call --uri content://dev.kestrel.hooks --method CUSTOMIZATION_EVAL'
        )
        $hosted | Should -Contain 'The owner-check of the new build: store=a1 memory=b2 settings=c3 ownerFolder=none folder=d4'
        (Get-FakeState).settingsRows.routines | Should -BeExactly 'damaged bytes 0a1b'
        @((Get-FakeState).damagedRows) | Should -BeExactly @('routines')
    }

    It 'refuses a handover in which Kestrel''s process changed, and an installed build whose APK cannot be read' {
        Set-FakeDevice -Record '6' -Traits '' -Pids @('', '4242')
        $hosted = [Collections.Generic.List[string]]::new()
        Mock Write-Host { $hosted.Add("$Object") }
        Mock Read-OwnerFolderAnswer { Send-FakeHook $Serial 'CUSTOMIZATION_EVAL'; 'store=a1 memory=b2 settings=c3 ownerFolder=none folder=d4' }

        & $install -Serial emulator-5554

        $LASTEXITCODE | Should -Be 1
        Get-FakeInstall | Should -BeNullOrEmpty
        @((Get-FakeState).calls | Where-Object { $_ -match '^(content call|am) ' }) | Should -BeNullOrEmpty
        @($hosted | Where-Object { $_ -like "Refusing to install on emulator-5554: Kestrel's process changed since the build began ('' before, '4242' now)*Nothing was installed." }).Count | Should -Be 1

        Set-FakeDevice -Record '6' -Unreadable
        Remove-Item -LiteralPath $gradleCall -ErrorAction SilentlyContinue

        { & $install -Serial emulator-5554 } | Should -Throw "Refusing to install on emulator-5554: the installed Kestrel's APK cannot be read*Nothing was built or installed."

        $gradleCall | Should -Not -Exist
        Get-FakeInstall | Should -BeNullOrEmpty
        @((Get-FakeState).calls | Where-Object { $_ -match '^(content call|am) ' }) | Should -BeNullOrEmpty
    }

    It 'refuses, before it builds anything, when the owner has a folder on kestrel-api37' {
        Mock Read-OwnerFolderAnswer { 'store=a1 memory=b2 settings=c3 ownerFolder=present' }

        { & $install -Serial emulator-5554 } | Should -Throw '*nothing was installed*'

        $gradleCall | Should -Not -Exist
        Get-FakeInstall | Should -BeNullOrEmpty
    }
}
