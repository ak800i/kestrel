# Tests of scripts\connected-test.ps1 as a whole. The script runs in the test's PowerShell from a copy of the scripts
# folder in the test drive, next to a fake gradlew.bat, which writes down its arguments, ANDROID_SERIAL and its working
# folder and changes the fake device as a run of the tests could. adb is the fake adb (fake-adb.cs), and Kestrel's
# profiles, which the script reads through scripts\hook.ps1, come from a mock, so the tests need no build and no device.
# scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

Describe 'connected-test.ps1' {
    BeforeAll {
        $ErrorActionPreference = 'Stop'
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        . "$PSScriptRoot\..\lib\Session.ps1"
        . "$PSScriptRoot\..\lib\Repository.ps1"
        . "$PSScriptRoot\..\lib\DeviceGuard.ps1"
        $root = Join-Path $TestDrive 'repository'
        New-Item -ItemType Directory -Path (Join-Path $root 'scripts\lib') | Out-Null
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\connected-test.ps1') -Destination (Join-Path $root 'scripts')
        . "$PSScriptRoot\ScriptLibrary.ps1"
        Copy-ScriptLibrary -Root $root -Library 'WatchedRun.ps1', 'Session.ps1', 'Repository.ps1', 'DeviceGuard.ps1'
        # A repository of its own, whose .superpowers\sdd holds the build jobs' lock (Get-LockFolder).
        git -C $root init -q
        # This computer for the memory guard of every Gradle run (Wait-GradleMemory), from the files of Set-FakeHostRoom.
        Set-FakeHostRoom -Root $root
        $connectedTest = Join-Path $root 'scripts\connected-test.ps1'
        $arguments = Join-Path $root 'gradlew-arguments.txt'
        $gradleSerial = Join-Path $root 'gradlew-serial.txt'
        $gradleFolder = Join-Path $root 'gradlew-folder.txt'
        # The repository's database version, which the fake device's Kestrel has too unless a test says otherwise.
        New-Item -ItemType Directory -Path (Join-Path $root 'core\privacy') | Out-Null
        [IO.File]::WriteAllText((Join-Path $root 'core\privacy\database-version.txt'), "6`n")
        New-TestScriptLauncher -Path (Join-Path $root (Get-HostProgramName 'gradlew' '.bat')) -Script (Join-Path $root 'fake-gradlew.ps1')
        # The fake Gradle: KESTREL_FAKE_GRADLE says what the run does to the fake device.
        Set-Content -LiteralPath (Join-Path $root 'fake-gradlew.ps1') -Value @(
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-arguments.txt''), ($args -join [char]10))'
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-serial.txt''), "$env:ANDROID_SERIAL")'
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-folder.txt''), (Get-Location).ProviderPath)'
            # Who held the build jobs' lock while this Gradle run ran.
            '$jobLock = Join-Path $PSScriptRoot ''.superpowers\sdd\gradle.lock'''
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-lock.txt''), $(if (Test-Path -LiteralPath $jobLock) { [IO.File]::ReadAllText($jobLock) } else { ''none'' }))'
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-notices.txt''), ((Get-ChildItem -LiteralPath "$env:KESTREL_WATCH_LOG.watch" -Filter ''notice-*.json'' | ForEach-Object { [IO.File]::ReadAllText($_.FullName) }) -join [char]10))'
            '$state = [IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json'
            # Each run, with Kestrel's permissions at its start, as the device tests find them.
            '$held = if ($state.granted -and $state.granted.''dev.kestrel'') { @($state.granted.''dev.kestrel'') | Sort-Object } else { @() }'
            '[IO.File]::AppendAllText((Join-Path $PSScriptRoot ''gradlew-runs.txt''), (($args -join '' '') + '' | '' + ($held -join '','') + [char]10))'
            'switch ($env:KESTREL_FAKE_GRADLE) {'
            # As the agent''s location tests do, and as the Android Gradle plugin writes each run''s results, after it deletes its own folder of those before.
            '    ''grant-location'' {'
            '        $results = Join-Path $PSScriptRoot ''app\build\outputs\androidTest-results'''
            '        if (Test-Path -LiteralPath (Join-Path $results ''connected'')) { Remove-Item -LiteralPath (Join-Path $results ''connected'') -Recurse -Force }'
            '        New-Item -ItemType Directory -Path (Join-Path $results ''connected'') -Force | Out-Null'
            '        $count = @(Get-Content -LiteralPath (Join-Path $PSScriptRoot ''gradlew-runs.txt'')).Count'
            '        [IO.File]::WriteAllText((Join-Path $results "connected\TEST-run$count.xml"), ''<testsuite/>'')'
            '        if (-not $state.granted) { $state | Add-Member -NotePropertyName granted -NotePropertyValue ([pscustomobject]@{}) -Force }'
            '        $state.granted | Add-Member -NotePropertyName ''dev.kestrel'' -NotePropertyValue @(@($held) + ''android.permission.ACCESS_FINE_LOCATION'', ''android.permission.ACCESS_COARSE_LOCATION'' | Select-Object -Unique) -Force'
            '    }'
            '    ''uninstall'' { $state.packages.PSObject.Properties.Remove(''dev.kestrel'') }'
            '    ''reinstall'' { $state.packages.''dev.kestrel'' = ''2026-11-24 17:00:00'' }'
            '    ''test-apk'' { $state.packages | Add-Member -NotePropertyName ''dev.kestrel.test'' -NotePropertyValue ''2026-11-24 17:00:00'' -Force }'
            '    ''account'' { $state.accounts = 0 }'
            '    ''add-account'' { $state.accounts = 1 }'
            '    ''probe-dump'' { $state | Add-Member -NotePropertyName granted -NotePropertyValue @{ ''dev.kestrel.testapp'' = @(''android.permission.DUMP'') } -Force }'
            # As the Android Gradle plugin 9.5 reported a refused install on 24 December 2026: on its error stream, and then BUILD SUCCESSFUL.
            '    ''install-refused'' {'
            '        [Console]::Error.WriteLine(''AndroidTestRunner failed on emulator-5554'')'
            '        [Console]::Error.WriteLine(''java.lang.RuntimeException: Failed to install APK C:\repository\app\build\outputs\apk\debug\app-debug.apk: Performing Streamed Install'')'
            '        [Console]::Error.WriteLine('' adb: failed to install C:\repository\app\build\outputs\apk\debug\app-debug.apk: Failure [INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected: Update version code 121 is older than current 122]'')'
            '        ''BUILD SUCCESSFUL in 1m 2s'''
            '    }'
            '}'
            '[IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))'
            'exit 0'
        )
        . "$PSScriptRoot\FakeProgram.ps1"
        $fakeAdb = New-FakeProgram -Name fake-adb -Folder $TestDrive
        $keep = @(
            '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true'
            '-Pandroid.experimental.testOptions.uninstallIncompatibleApks=false'
            '-Pandroid.testInstrumentationRunnerArguments.clearPackageData=false'
        )
        $saved = @{}
        foreach ($name in 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'ANDROID_AVD_HOME', 'ANDROID_SERIAL', 'KESTREL_FAKE_ADB', 'KESTREL_FAKE_GRADLE', 'KESTREL_WATCH_LOG') {
            $saved[$name] = [Environment]::GetEnvironmentVariable($name)
        }
        # Use-KestrelToolchain needs an Android SDK folder, which the fakes do not use.
        $env:ANDROID_HOME = $TestDrive
        $env:ANDROID_SDK_ROOT = $null
        $env:KESTREL_FAKE_ADB = Join-Path $TestDrive 'device.json'
        # The script runs as inside a watched run (scripts\lib\Watchdog.ps1), so it runs its work in the test's PowerShell.
        $env:KESTREL_WATCH_LOG = Join-Path $TestDrive 'run.log'
        New-Item -ItemType Directory -Path "$env:KESTREL_WATCH_LOG.watch" | Out-Null
        Mock Get-Adb { $fakeAdb }
        Mock Start-Sleep {}

        # Gives the fake device Kestrel, whose APK records the database version -Record, the fixture app and one Google
        # account, or -Accounts; it is kestrel-api37, the A71 with -A71, or the AVD -Avd.
        function Set-FakeDevice([switch]$A71, [string]$Record = '6', [string]$Avd = 'kestrel-api37', [int]$Accounts = 1, [string[]]$Granted = @()) {
            $state = [ordered]@{
                avd = $(if ($A71) { '' } else { $Avd }); model = $(if ($A71) { 'SM-A715F' } else { 'sdk_gphone64_x86_64' })
                settings = @{}; packages = [ordered]@{ 'dev.kestrel' = '2026-11-20 10:11:12'; 'dev.kestrel.testapp' = '2026-11-21 09:00:00' }
                granted = @{ 'dev.kestrel' = $Granted }
                apks = @{ 'dev.kestrel' = @{ 'assets/kestrel/database-version.txt' = $Record } }
                accounts = $Accounts; keepsTiles = $false; failures = 0; calls = @(); refused = @()
            }
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))
        }

        # Runs the copy of the script with the arguments, after the fake Gradle's -Change, and returns its exit code, its
        # errors and its warnings.
        function Invoke-ConnectedTest([string[]]$Arguments, [string]$Change = '', [string]$Serial = 'emulator-5554') {
            $env:KESTREL_FAKE_GRADLE = $Change
            $output = @(& $connectedTest -Serial $Serial @Arguments 2>&1 3>&1)
            [pscustomobject]@{
                Code = $LASTEXITCODE
                Errors = @($output | Where-Object { $_ -is [System.Management.Automation.ErrorRecord] } | ForEach-Object { "$_" })
                Warnings = @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] } | ForEach-Object { "$_" })
            }
        }
    }

    BeforeEach {
        Set-FakeDevice
        $KestrelTestDevices.Clear()
        Remove-Item -LiteralPath $arguments, $gradleSerial, $gradleFolder, (Join-Path $root 'gradlew-runs.txt') -ErrorAction SilentlyContinue
        $env:ANDROID_SERIAL = 'caller-serial'
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' } }
        Mock Read-EmulatorSetup { [pscustomobject]@{ Cpus = 6; CpusAnswer = '6'; Process = $true; Gpu = 'swiftshader'; CrashReports = 'disabled' } }
        Mock Read-EmulatorHealth { [pscustomobject]@{ SensorsCpuPercent = 1.2; BusyCpus = 0.05; Cpus = 6; Seconds = 10.0 } }
        Mock Write-Host {}
        Mock Read-OwnerFolderAnswer { 'store=a1 memory=b2 settings=c3 ownerFolder=none' }
        Mock Read-OwnerStoreSnapshot { 'snapshot=none' }
        Mock Restore-OwnerStoreSnapshot { 'restored=none' }
    }

    AfterAll {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }

    It 'passes the caller''s arguments and then the properties that keep Kestrel to Gradle, for the device only, and puts ANDROID_SERIAL back' {
        $caller = @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.InstallTest', '--no-configuration-cache')

        $run = Invoke-ConnectedTest -Arguments $caller

        $run.Code | Should -Be 0
        $run.Errors | Should -BeNullOrEmpty
        $passed = @(Get-Content -LiteralPath $arguments)
        $passed[0..($passed.Count - 3)] | Should -BeExactly (@('--console=plain') + $caller + $keep)
        $passed[-2] | Should -BeExactly '-Pandroid.testInstrumentationRunnerArguments.kestrelAvdRole=owner'
        $passed[-1] | Should -Match '^-Pandroid\.testInstrumentationRunnerArguments\.kestrelRunId=[0-9a-f]{32}$'
        (Get-Content -LiteralPath $gradleSerial) | Should -BeExactly 'emulator-5554'
        $env:ANDROID_SERIAL | Should -BeExactly 'caller-serial'
        Should -Invoke Get-KestrelProfiles -Times 2 -Exactly
    }

    # Plan 9A: GpsLocationTest skipped itself after AgentLocationTest had granted location in the same run. The device
    # tests that need permissions off run first, with them off (Get-ConnectedTestGroups), as the hosted clean gate runs them.
    It 'runs the device tests that need permissions off first, with them off, keeps each group''s results and puts the permissions back' {
        $media = @('READ_MEDIA_IMAGES', 'READ_MEDIA_VIDEO' | ForEach-Object { "android.permission.$_" })
        Set-FakeDevice -Avd 'kestrel-api37b' -Accounts 0 -Granted ($media + 'android.permission.ACCESS_COARSE_LOCATION')
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'none'; Copilot = 0; Id = 'none'; Credential = 'none' } }

        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.package=dev.kestrel.app.agent') -Change 'grant-location' -Serial emulator-5560

        $run.Code | Should -Be 0
        $run.Errors | Should -BeNullOrEmpty
        $runs = @(Get-Content -LiteralPath (Join-Path $root 'gradlew-runs.txt'))
        $runs.Count | Should -Be 2
        $runs[0] | Should -Match '\.class=dev\.kestrel\.app\.agent\.PermissionFlowTest,dev\.kestrel\.app\.agent\.GpsLocationTest( \S+)* \| $'
        $runs[1] | Should -Match '\.package=dev\.kestrel\.app\.agent .*\.notClass=dev\.kestrel\.app\.agent\.PermissionFlowTest,dev\.kestrel\.app\.agent\.GpsLocationTest '
        $runs[1] | Should -Match ([regex]::Escape(' | android.permission.ACCESS_COARSE_LOCATION,android.permission.READ_MEDIA_IMAGES,android.permission.READ_MEDIA_VIDEO') + '$')
        @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).granted.'dev.kestrel' | Sort-Object) |
            Should -BeExactly @('android.permission.ACCESS_COARSE_LOCATION', 'android.permission.READ_MEDIA_IMAGES', 'android.permission.READ_MEDIA_VIDEO')
        @(Get-ChildItem -LiteralPath (Join-Path $root 'app\build\outputs\androidTest-results') -Recurse -Filter 'TEST-*.xml' | ForEach-Object Name | Sort-Object) |
            Should -BeExactly @('TEST-run1.xml', 'TEST-run2.xml')

        # The Android Gradle plugin deletes only its own folder of results, so the next run, of one group, drops the first
        # group's results of this one, which would read as its own.
        Remove-Item -LiteralPath (Join-Path $root 'gradlew-runs.txt')
        (Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.InstallTest') -Change 'grant-location' -Serial emulator-5560).Code | Should -Be 0
        @(Get-ChildItem -LiteralPath (Join-Path $root 'app\build\outputs\androidTest-results') -Recurse -Filter 'TEST-*.xml' | ForEach-Object Name) |
            Should -BeExactly @('TEST-run1.xml')
        Join-Path $root 'app\build\outputs\androidTest-results\no-grant-first' | Should -Not -Exist
    }

    It 'passes the role of the test AVD from the registry, by which the device tests decide where they run, none on a phone, and refuses a caller''s role' {
        $role = '-Pandroid.testInstrumentationRunnerArguments.kestrelAvdRole='
        Set-FakeDevice -Avd 'kestrel-api37b' -Accounts 0
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'none'; Copilot = 0; Id = 'none'; Credential = 'none' } }

        (Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Serial emulator-5560).Code | Should -Be 0
        @(Get-Content -LiteralPath $arguments | Where-Object { $_ -like "$role*" }) | Should -BeExactly @("${role}clean")

        Set-FakeDevice -A71
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' } }
        (Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Serial R58N66RVD7Z).Code | Should -Be 0
        @(Get-Content -LiteralPath $arguments | Where-Object { $_ -like "$role*" }) | Should -BeNullOrEmpty

        Set-FakeDevice
        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' "${role}owner" } |
            Should -Throw -ExpectedMessage "Refusing the Gradle argument '${role}owner'. connected-test.ps1 sets kestrelAvdRole itself:*"
    }

    It 'runs on the benchmark AVD only the test classes that the registry gives its role, inside its guard, and refuses any other' {
        $class = '-Pandroid.testInstrumentationRunnerArguments.class='
        $probe = 'dev.kestrel.app.screen.OwnActionsTest'
        Set-FakeDevice -Avd 'kestrel-aw' -Accounts 0
        Mock Read-EmulatorSetup { [pscustomobject]@{ Cpus = 6; CpusAnswer = '6'; Process = $true; Gpu = 'swiftshader'; CrashReports = 'disabled'; Grpc = '8554' } }
        (Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Serial emulator-5570).Code | Should -Be 0
        @(Get-Content -LiteralPath $arguments | Where-Object { $_ -like "$class*" }) | Should -BeExactly @("$class$probe")
        @(Get-Content -LiteralPath $arguments | Where-Object { $_ -like '*kestrelAvdRole=*' }) | Should -BeExactly @('-Pandroid.testInstrumentationRunnerArguments.kestrelAvdRole=benchmark')
        (Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest', "$class$probe#probeRecordsWhatKestrelsActionsLookLikeToTheWatcher" -Serial emulator-5570).Code | Should -Be 0
        @(Get-Content -LiteralPath $arguments | Where-Object { $_ -like "$class*" }) | Should -BeExactly @("$class$probe#probeRecordsWhatKestrelsActionsLookLikeToTheWatcher")

        foreach ($other in "${class}dev.kestrel.app.InstallTest", "$class$probe,dev.kestrel.app.InstallTest", '-Pandroid.testInstrumentationRunnerArguments.package=dev.kestrel.app') {
            Remove-Item -LiteralPath $arguments -ErrorAction SilentlyContinue
            { & $connectedTest -Serial emulator-5570 ':app:connectedDebugAndroidTest' $other } | Should -Throw -ExpectedMessage "*kestrel-aw runs only the device tests $probe*"
            $arguments | Should -Not -Exist
        }

        # The benchmark AVD's guard: a Google account that a run added fails it.
        (Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Change 'add-account' -Serial emulator-5570).Code | Should -Be 1
    }

    It 'waits for the room of a Gradle run beside two emulators, as every Gradle run of the scripts does, and fails without starting Gradle' {
        Set-Content -LiteralPath (Join-Path $root 'fake-emulators.txt') -Value 'kestrel-api37', 'kestrel-api37b'
        Set-Content -LiteralPath (Join-Path $root 'fake-memory.txt') -Value '1659', '9000'
        try {
            { Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') } | Should -Throw -ExpectedMessage 'Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: *'
        } finally {
            Remove-Item -LiteralPath (Join-Path $root 'fake-emulators.txt'), (Join-Path $root 'fake-memory.txt') -ErrorAction SilentlyContinue
        }
        $arguments | Should -Not -Exist
    }

    # The release of 1.2.3, 2026-12-24/25: another job's gradle.ps1 --stop ended two :app runs in the middle, because the
    # Gradle runs of connected-test.ps1 took no lock. Each of them is a build job and holds the build jobs' lock
    # (gradle.lock) while it runs, as gradle.ps1's builds do, so that a stop waits for it.
    It 'holds the build jobs'' lock while each Gradle run runs, and starts no Gradle run while another job holds it' {
        $jobLock = Join-Path $root '.superpowers\sdd\gradle.lock'
        $timeout = $env:KESTREL_LOCK_TIMEOUT_SECONDS
        $env:KESTREL_LOCK_TIMEOUT_SECONDS = '1'
        New-Item -ItemType File -Path $jobLock -Force -Value 'another, since yesterday' | Out-Null
        try {
            { Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') } | Should -Throw -ExpectedMessage 'Timed out after 1 seconds waiting for gradle, held by another.'
            $arguments | Should -Not -Exist
        } finally {
            Remove-Item -LiteralPath $jobLock
            $env:KESTREL_LOCK_TIMEOUT_SECONDS = $timeout
        }

        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.package=dev.kestrel.app.agent')

        $run.Code | Should -Be 0
        @(Get-Content -LiteralPath (Join-Path $root 'gradlew-runs.txt')).Count | Should -Be 2
        [IO.File]::ReadAllText((Join-Path $root 'gradlew-lock.txt')) | Should -Not -BeExactly 'none'
        $jobLock | Should -Not -Exist
    }

    It 'tells its watchdog, while Gradle runs, that the files of the tests'' results show their progress' {
        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest')

        $run.Code | Should -Be 0
        $notice = [IO.File]::ReadAllText((Join-Path $root 'gradlew-notices.txt')) | ConvertFrom-Json
        @($notice.progress) | Should -Be @((Join-Path $root '*\build\outputs\androidTest-results'), (Join-Path $root '*\*\build\outputs\androidTest-results'))
        @(Get-ChildItem -LiteralPath "$env:KESTREL_WATCH_LOG.watch").Count | Should -Be 0
    }

    It 'runs the Gradle build of its own repository when it runs from another folder' {
        $elsewhere = Join-Path $TestDrive 'elsewhere'
        New-Item -ItemType Directory -Path $elsewhere -Force | Out-Null
        Push-Location -LiteralPath $elsewhere
        try {
            $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest')
        } finally {
            Pop-Location
        }

        $run.Code | Should -Be 0
        (Get-Content -LiteralPath $gradleFolder) | Should -BeExactly $root
    }

    It 'refuses, before Gradle and before any change of the device, when the Kestrel there has a newer database' {
        Set-FakeDevice -Record '7'

        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' } |
            Should -Throw -ExpectedMessage "Refusing to put the build of $root on emulator-5554: its database version is 6, and the Kestrel there has version 7, *"

        $arguments | Should -Not -Exist
        @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls | Where-Object { $_ -notmatch '^(pm list packages|pm path|unzip -p) ' }) |
            Should -BeNullOrEmpty
    }

    It 'refuses when the database version of the Kestrel there is unknown' {
        Set-FakeDevice -Record ''

        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' } |
            Should -Throw -ExpectedMessage 'Refusing to put the build of * on emulator-5554: the database version of the Kestrel there is unknown, *'
        $arguments | Should -Not -Exist
    }

    It 'refuses an argument before any command reaches the device or Gradle' {
        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=false' } |
            Should -Throw -ExpectedMessage "Refusing the Gradle argument '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=false'. *"

        $arguments | Should -Not -Exist
        ([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls | Should -BeNullOrEmpty
    }

    It 'uninstalls a test APK that the run installed, and keeps the fixture app that was there before' {
        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') -Change 'test-apk'

        $run.Code | Should -Be 0
        @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).packages.PSObject.Properties.Name) | Sort-Object |
            Should -BeExactly @('dev.kestrel', 'dev.kestrel.testapp')
    }

    # The re-check of the hooks' transport, M2: a test process that ended during anotherAppThatHoldsDumpIsRefusedOnItsCall
    # leaves the fixture app with DUMP, which the script takes back.
    It 'takes DUMP back from the fixture app that a run left with it' {
        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') -Change 'probe-dump'

        $run.Code | Should -Be 0
        $run.Warnings | Should -BeNullOrEmpty
        @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).granted.'dev.kestrel.testapp') | Should -BeNullOrEmpty
    }

    It 'ends with exit code 1 and names the loss when Kestrel was <Name>, although Gradle passed' -ForEach @(
        @{ Name = 'uninstalled'; Change = 'uninstall'; Message = 'Kestrel (dev.kestrel) was uninstalled from emulator-5554 during the tests, which deleted its data there*' }
        @{ Name = 'installed again'; Change = 'reinstall'; Message = 'Kestrel (dev.kestrel) was installed again on emulator-5554 during the tests (first installed user 0: 2026-11-20 10:11:12 before them, user 0: 2026-11-24 17:00:00 now)*' }
    ) {
        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') -Change $Change

        $run.Code | Should -Be 1
        $run.Errors | Should -HaveCount 1
        $run.Errors[0] | Should -BeLike $Message
    }

    It 'ends with exit code 1 and names the failure when the tests'' runner could not install an APK, although Gradle passed' {
        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.AccessibilityNoticeTest') -Change 'install-refused'

        $run.Code | Should -Be 1
        $run.Errors | Should -HaveCount 1
        $run.Errors[0] | Should -BeLike "Gradle's test runner failed on emulator-5554, so the tests did not run as they should:*INSTALL_FAILED_VERSION_DOWNGRADE*"
    }

    It 'ends with exit code 1 and names the change when a Google account of kestrel-api37 went' {
        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') -Change 'account'

        $run.Code | Should -Be 1
        $run.Errors | Should -BeExactly @('The number of Google accounts on emulator-5554 changed during the tests: 1 before, 0 now.')
    }

    It 'ends with exit code 1 and names the change when Kestrel''s Copilot profile on kestrel-api37 went' {
        $script:reads = 0
        Mock Get-KestrelProfiles {
            $script:reads++
            if ($script:reads -eq 1) {
                [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' }
            } else {
                [pscustomobject]@{ Profile = 'none'; Copilot = 0; Id = 'none'; Credential = 'none' }
            }
        }

        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest')

        $run.Code | Should -Be 1
        $run.Errors | Should -BeExactly @(
            'Kestrel''s default profile on emulator-5554 changed during the tests: copilot before, none now.'
            'The number of Kestrel''s Copilot profiles on emulator-5554 changed during the tests: 1 before, 0 now.'
            'Kestrel''s default profile on emulator-5554 was replaced during the tests: profile-1 before, none now.'
            'The credential of Kestrel''s default profile on emulator-5554 changed during the tests: present before, none now.'
        )
    }

    It 'reads Kestrel''s profiles after the tests before it stops Kestrel, so that Kestrel ends stopped' {
        # Each read writes down how many times Kestrel had been stopped already: once after the tests, before the restore of
        # the owner's store (plan 8H, Task 10), whose hook starts Kestrel again, as the reads do, so a stop follows them.
        $reads = Join-Path $TestDrive 'reads.txt'
        Remove-Item -LiteralPath $reads -ErrorAction SilentlyContinue
        Mock Get-KestrelProfiles {
            $calls = @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls)
            Add-Content -LiteralPath (Join-Path (Split-Path $env:KESTREL_FAKE_ADB) 'reads.txt') -Value @($calls | Where-Object { $_ -eq 'am force-stop dev.kestrel' }).Count
            [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' }
        }

        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest')

        $run.Code | Should -Be 0
        Get-Content -LiteralPath $reads | Should -Be @('0', '1')
        @(@(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls) | Where-Object { $_ -eq 'am force-stop dev.kestrel' }) | Should -HaveCount 2
    }

    It 'says so when Kestrel''s profiles cannot be read before the tests, and then compares only the accounts' {
        Mock Get-KestrelProfiles { throw 'scripts\hook.ps1 provider-standin ended with exit code 1' }

        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest')

        $run.Code | Should -Be 0
        $run.Warnings | Should -Contain ("Could not read Kestrel's profiles on emulator-5554 before the tests (scripts\hook.ps1 provider-standin ended " +
            'with exit code 1), so the script compares only the Google accounts there.')
    }

    It 'stops before Gradle runs when Kestrel on kestrel-api37 answers provider-standin in another form, as an older build does' {
        Mock Get-KestrelProfiles { ConvertFrom-StandInAnswer 'standin=off profile=copilot copilot=1' }

        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' } |
            Should -Throw -ExpectedMessage 'Not an answer of provider-standin*install.ps1*'

        $arguments | Should -Not -Exist
        $env:ANDROID_SERIAL | Should -BeExactly 'caller-serial'
    }

    It 'runs on the clean AVD kestrel-api37b after it checked that it holds no Google account and no Copilot profile, and fails when one came during the tests' {
        Set-FakeDevice -Avd 'kestrel-api37b' -Accounts 0
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'none'; Copilot = 0; Id = 'none'; Credential = 'none' } }

        $run = Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Serial emulator-5560
        $run.Code | Should -Be 0
        $run.Errors | Should -BeNullOrEmpty
        Get-Content -LiteralPath $gradleSerial | Should -BeExactly 'emulator-5560'

        $run = Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Serial emulator-5560 -Change 'add-account'
        $run.Code | Should -Be 1
        $run.Errors | Should -Contain ("kestrel-api37b on emulator-5560 is a clean AVD, which never holds a Google account or a Copilot profile, but after the tests: " +
            'emulator-5560 has 1 Google accounts. No script signs anything in there and none removes it: the operator checks how it got there (docs\testing.md, the test AVDs).')
    }

    It 'leaves out the device tests marked OwnerOnly on a clean AVD, with the caller''s own notAnnotation, and none on kestrel-api37' {
        $notAnnotation = '-Pandroid.testInstrumentationRunnerArguments.notAnnotation='
        $caller = @(':app:connectedDebugAndroidTest', "${notAnnotation}androidx.test.filters.LargeTest", '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.debug.OwnerHooksTest')
        Set-FakeDevice -Avd 'kestrel-api37b' -Accounts 0
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'none'; Copilot = 0; Id = 'none'; Credential = 'none' } }

        (Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Serial emulator-5560).Code | Should -Be 0
        @(Get-Content -LiteralPath $arguments | Where-Object { $_ -like "$notAnnotation*" }) | Should -BeExactly @("${notAnnotation}dev.kestrel.devicetest.OwnerOnly")
        Should -Invoke Write-Host -ParameterFilter { "$Object" -like 'kestrel-api37b is a clean AVD, which never holds a Copilot profile or a Google account, so the device tests marked dev.kestrel.devicetest.OwnerOnly are left out;*' }

        (Invoke-ConnectedTest -Arguments $caller -Serial emulator-5560).Code | Should -Be 0
        $passed = @(Get-Content -LiteralPath $arguments)
        @($passed | Where-Object { $_ -like "$notAnnotation*" }) | Should -BeExactly @("${notAnnotation}androidx.test.filters.LargeTest,dev.kestrel.devicetest.OwnerOnly")
        $passed[1..3] | Should -BeExactly @(':app:connectedDebugAndroidTest', "${notAnnotation}androidx.test.filters.LargeTest,dev.kestrel.devicetest.OwnerOnly", $caller[2])

        Set-FakeDevice
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' } }
        (Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest').Code | Should -Be 0
        @(Get-Content -LiteralPath $arguments | Where-Object { $_ -like "$notAnnotation*" }) | Should -BeNullOrEmpty
    }

    It 'refuses, before Gradle and before any change, a clean AVD that holds a Google account or a Copilot profile' {
        Set-FakeDevice -Avd 'kestrel-api37b' -Accounts 1
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'none'; Copilot = 0; Id = 'none'; Credential = 'none' } }

        { Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Serial emulator-5560 } | Should -Throw '*is a clean AVD*but before the run: emulator-5560 has 1 Google accounts.*'

        Set-FakeDevice -Avd 'kestrel-api37b' -Accounts 0
        Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' } }

        { Invoke-ConnectedTest -Arguments ':app:connectedDebugAndroidTest' -Serial emulator-5560 } | Should -Throw '*but before the run: Kestrel on emulator-5560 has 1 Copilot profiles, and its default profile is copilot.*'
        Test-Path -LiteralPath $arguments | Should -BeFalse
    }
    It 'fails when the account count changes on the A71' {
        Set-FakeDevice -A71

        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') -Serial R58N66RVD7Z -Change 'account'

        $run.Code | Should -Be 1
        Should -Invoke Get-KestrelProfiles -Times 2 -Exactly
    }

    It 'stops before Gradle runs, with the advice to cold-boot, when kestrel-api37 has degraded' {
        Mock Read-EmulatorHealth { [pscustomobject]@{ SensorsCpuPercent = 47.5; BusyCpus = 2.4; Cpus = 4; Seconds = 10.0 } }

        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' } |
            Should -Throw -ExpectedMessage 'Refusing to start on emulator-5554: kestrel-api37 has degraded: the sensors HAL*scripts\cold-boot.ps1 -Serial emulator-5554*'

        $arguments | Should -Not -Exist
        # Plan 8D: only the precondition's read of the owner's folder (Assert-NoOwnerFolder) comes before the health check.
        @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls | Where-Object { $_ -notmatch '^pm list packages ' }) | Should -BeNullOrEmpty
    }

    It 'stops before Gradle runs, with the advice to set it up, when kestrel-api37 runs with the graphics card' {
        Mock Read-EmulatorSetup { [pscustomobject]@{ Cpus = 6; CpusAnswer = '6'; Process = $true; Gpu = 'host'; CrashReports = 'disabled' } }

        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' } |
            Should -Throw -ExpectedMessage 'Refusing to start on emulator-5554: kestrel-api37 is not set up for a run: it runs with -gpu host, not with -gpu swiftshader.*scripts\cold-boot.ps1 -Serial emulator-5554*'

        $arguments | Should -Not -Exist
        Should -Invoke Read-EmulatorHealth -Times 0 -Exactly
    }

    It 'reads the emulator''s setup and health on kestrel-api37 only, not on the A71' {
        Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') | Out-Null
        Should -Invoke Read-EmulatorSetup -Times 1 -Exactly -ParameterFilter { $Serial -eq 'emulator-5554' }
        Should -Invoke Read-EmulatorHealth -Times 1 -Exactly -ParameterFilter { $Serial -eq 'emulator-5554' }

        Set-FakeDevice -A71
        (Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest') -Serial R58N66RVD7Z).Code | Should -Be 0
        Should -Invoke Read-EmulatorSetup -Times 1 -Exactly
        Should -Invoke Read-EmulatorHealth -Times 1 -Exactly
    }

    It 'refuses, before Gradle and before any change of the device, when the owner has a folder on kestrel-api37' {
        Mock Read-OwnerFolderAnswer { 'store=a1 memory=b2 settings=c3 ownerFolder=present' }

        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' } | Should -Throw '*unchosen on kestrel-api37*'

        $arguments | Should -Not -Exist
        @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls | Where-Object { $_ -notmatch '^pm list packages ' }) |
            Should -BeNullOrEmpty
    }

    # Plan 8H, Task 10: each run passes a run id of its own, under which :app's OwnerStoreGuard keeps the owner's store, and
    # right after Gradle's run, once Kestrel and any test that still runs are stopped, it puts back a snapshot of that id
    # only: one that a test's ended process left (yes), another run's (stale) or one that Kestrel could not put back
    # (failed) fail the run. A caller's own run id or runner builder, which would take the guard away, is refused.
    It 'passes a fresh run id and right after Gradle''s run restores a snapshot of that id only, failing on yes, stale and failed' {
        $order = [System.Collections.Generic.List[string]]::new()
        $restoredRuns = [System.Collections.Generic.List[string]]::new()
        # The mock's own scope has a variable $arguments, so it reads the fake Gradle's file by another name.
        $gradleFile = $arguments
        Mock Get-KestrelProfiles {
            $order.Add('profiles')
            [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' }
        }
        Mock Restore-OwnerStoreSnapshot {
            $calls = @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls)
            $order.Add("restore stopped=$($calls -contains 'am force-stop dev.kestrel') gradle=$(Test-Path -LiteralPath $gradleFile)")
            $restoredRuns.Add($Run)
            $restoreAnswer
        }
        $other = 'fedcba9876543210fedcba9876543210'
        $cases = @(
            @{ Answer = 'restored=none'; Code = 0; Errors = @() }
            @{ Answer = 'restored=yes rows=2'; Code = 1; Errors = @('A test''s process ended with the owner''s store changed on emulator-5554, and Kestrel put back the snapshot of run * (2 rows changed).') }
            @{ Answer = "restored=stale run=$other"; Code = 1; Errors = @("A test run left the owner's store snapshot of run $other; check it, then run scripts\connected-test.ps1 -RestoreOwnerStore $other.") }
            @{ Answer = 'restored=failed reason=IllegalStateException'; Code = 1; Errors = @('Kestrel could not put back the owner''s store snapshot of run * on emulator-5554 (IllegalStateException). A test run left the owner''s store snapshot of run *; check it, then run scripts\connected-test.ps1 -RestoreOwnerStore *.') }
        )

        $ids = foreach ($case in $cases) {
            $order.Clear()
            $restoreAnswer = $case.Answer
            Remove-Item -LiteralPath $arguments -ErrorAction SilentlyContinue
            Set-FakeDevice

            $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest')

            $id = (@(Get-Content -LiteralPath $arguments)[-1]) -replace '^-Pandroid\.testInstrumentationRunnerArguments\.kestrelRunId=', ''
            $id | Should -Match '^[0-9a-f]{32}$'
            $restoredRuns[-1] | Should -BeExactly $id
            $run.Code | Should -Be $case.Code
            $run.Errors | Should -HaveCount $case.Errors.Count
            for ($index = 0; $index -lt $case.Errors.Count; $index++) { $run.Errors[$index] | Should -BeLike $case.Errors[$index] }
            if ($case.Answer -notlike '*stale*' -and $case.Code -eq 1) { $run.Errors[0] | Should -BeLike "*$id*" }
            @($order) | Should -BeExactly @('profiles', 'restore stopped=True gradle=True', 'profiles')
            $id
        }

        @($ids | Select-Object -Unique) | Should -HaveCount 4
        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' "-Pandroid.testInstrumentationRunnerArguments.kestrelRunId=$other" } |
            Should -Throw -ExpectedMessage "Refusing the Gradle argument '-Pandroid.testInstrumentationRunnerArguments.kestrelRunId=$other'. *"
        { & $connectedTest -Serial emulator-5554 ':app:connectedDebugAndroidTest' '-Pandroid.testInstrumentationRunnerArguments.runnerBuilder=a.B' } |
            Should -Throw -ExpectedMessage "Refusing the Gradle argument '-Pandroid.testInstrumentationRunnerArguments.runnerBuilder=a.B'. *"
    }

    # Plan 8H, Task 10: a snapshot that an earlier run left is never put back by a later run: the script stops before Gradle
    # with exit code 1 and the message, and changes nothing; the controller, after checking the leftover, puts back that
    # run's snapshot with -RestoreOwnerStore, which ends with exit code 0 on yes or none and 1 otherwise.
    It 'stops before Gradle when a snapshot is left, and -RestoreOwnerStore restores that run only' {
        $left = 'fedcba9876543210fedcba9876543210'
        $leftover = "A test run left the owner's store snapshot of run $left; check it, then run scripts\connected-test.ps1 -RestoreOwnerStore $left."
        Mock Read-OwnerStoreSnapshot { "snapshot=present run=$left" }

        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest')

        $run.Code | Should -Be 1
        $run.Errors | Should -BeExactly @($leftover)
        $arguments | Should -Not -Exist
        Should -Invoke Restore-OwnerStoreSnapshot -Times 0 -Exactly
        @(([IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json).calls | Where-Object { $_ -match '^(settings put|settings delete|am force-stop)' }) |
            Should -BeNullOrEmpty

        Mock Restore-OwnerStoreSnapshot { $restoreAnswer }
        $codes = foreach ($answer in 'restored=yes rows=3', 'restored=none', 'restored=stale run=0123456789abcdef0123456789abcdef') {
            $restoreAnswer = $answer
            & $connectedTest -Serial emulator-5554 -RestoreOwnerStore $left 2>&1 3>&1 | Out-Null
            $LASTEXITCODE
        }

        $codes | Should -BeExactly @(0, 0, 1)
        Should -Invoke Restore-OwnerStoreSnapshot -Times 3 -Exactly -ParameterFilter { $Run -eq $left }
        $arguments | Should -Not -Exist
    }

    # Plan 8H, Task 10's review, M1 and M3: -RestoreOwnerStore takes a run's id by Kestrel's one pattern, case-sensitively,
    # and a left snapshot that cannot be read gets a message of its own, which names no run id to put back.
    It 'refuses a run id in capitals, and a left snapshot that cannot be read asks to keep, check and remove it' {
        $capitals = 'FEDCBA9876543210FEDCBA9876543210'

        { & $connectedTest -Serial emulator-5554 -RestoreOwnerStore $capitals } | Should -Throw -ExpectedMessage "'$capitals' is not a run's id*"
        Should -Invoke Restore-OwnerStoreSnapshot -Times 0 -Exactly

        Mock Read-OwnerStoreSnapshot { 'snapshot=present run=unreadable' }
        $run = Invoke-ConnectedTest -Arguments @(':app:connectedDebugAndroidTest')

        $run.Code | Should -Be 1
        $run.Errors | Should -BeExactly @($OwnerStoreUnreadableMessage)
        $run.Errors[0] | Should -Not -BeLike '*-RestoreOwnerStore*'
        $arguments | Should -Not -Exist
    }
}
