# Tests of scripts\lib\DeviceGuard.ps1, which keeps Kestrel's data and the owner's data on the test devices. The helpers
# that read or change a device run with the fake adb (fake-adb.cs) instead of a device. scripts\test-scripts.ps1 runs
# these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    # The scripts run with 'Stop', so the tests run with it too.
    $ErrorActionPreference = 'Stop'
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"
    . "$PSScriptRoot\..\lib\Repository.ps1"
    . "$PSScriptRoot\..\lib\DeviceGuard.ps1"
    . "$PSScriptRoot\FakeProgram.ps1"
    $fakeAdb = New-FakeProgram -Name fake-adb -Folder $TestDrive

    # Gives the fake device these packages, each with its first-install time, their granted install permissions
    # (-Granted), the files in their APKs (-Apks), and this number of Google accounts, and makes its next commands fail as
    # often as -Failures says. It is kestrel-api37, or the Galaxy A71 with -A71.
    function Set-FakeDevice([System.Collections.IDictionary]$Packages = @{}, [System.Collections.IDictionary]$Granted = @{}, [System.Collections.IDictionary]$Apks = @{},
        [int]$Accounts = 1, [int]$Failures = 0, [switch]$A71, [string]$Avd = 'kestrel-api37') {
        $state = [ordered]@{
            avd = $(if ($A71) { '' } else { $Avd }); model = $(if ($A71) { 'SM-A715F' } else { 'sdk_gphone64_x86_64' })
            settings = @{}; packages = $Packages; granted = $Granted; apks = $Apks; accounts = $Accounts; keepsTiles = $false; failures = $Failures; calls = @(); refused = @()
        }
        [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))
    }

    function Get-FakeDevice { [IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json }

    function Get-FakePackage { @((Get-FakeDevice).packages.PSObject.Properties.Name) }
}

Describe 'Get-GradleTaskKind' {
    It 'knows a connected test by its full name: <_>' -ForEach @(
        'connectedCheck', 'connectedAndroidTest', ':app:connectedDebugAndroidTest', ':core:privacy:connectedDebugAndroidTest'
    ) {
        Get-GradleTaskKind $_ | Should -BeExactly 'ConnectedTest'
    }

    It 'counts every other name that can reach a device task as a device task, also an abbreviated one: <_>' -ForEach @(
        'installDebug', ':app:installDebug', ':testapp:installDebug', 'installDebugAndroidTest', 'uninstallAll',
        ':app:uninstallDebug', 'deviceCheck', 'deviceAndroidTest', 'connectedcheck', 'UNINSTALLALL', 'iD', ':app:iD', 'inst',
        'i', 'uA', 'unA', 'cDAT', 'CDAT', 'cC', 'dC', 'de'
    ) {
        Get-GradleTaskKind $_ | Should -BeExactly 'Device'
    }

    It 'also counts as a device task a name that only starts like a device word, which matches no task of the plugin: <_>' -ForEach @(
        'c-d-a-t', 'device-x'
    ) {
        # Gradle's kebab-case matching needs a '-' in the task's name, which no task of the Android Gradle plugin has.
        Get-GradleTaskKind $_ | Should -BeExactly 'Device'
    }

    It 'counts a task that cannot reach a device as a build: <_>' -ForEach @(
        'check', 'assembleDebug', 'kestrelAudit', ':app:assembleDebugAndroidTest', 'testDebugUnitTest', 'lint', 'clean',
        'compileDebugKotlin', 'dependencies', 'init', 'help', 'wrapper', ':build-logic:convention:check', ':tools:eval:installDist',
        ':tools:catalog-sync:syncCatalog', ':repositories:check'
    ) {
        Get-GradleTaskKind $_ | Should -BeExactly 'Build'
    }
}

Describe 'Get-GradleArgumentKinds' {
    It 'reads <Name>' -ForEach @(
        @{ Name = 'a value of --tests'; Arguments = @(':app:testDebugUnitTest', '--tests', 'dev.kestrel.app.X'); Kinds = @('Build', 'Option', 'Value') }
        @{ Name = 'a value attached to --tests'; Arguments = @(':app:testDebugUnitTest', '--tests=dev.kestrel.app.X'); Kinds = @('Build', 'Option') }
        @{ Name = 'the values of the wrapper task''s options, as the foundation plan updates the wrapper'
            Arguments = @('wrapper', '--gradle-version', '9.9.1', '--distribution-type', 'bin', '--gradle-distribution-sha256-sum', 'd8a18a7a841dd5df825d35a685fad6f2d7f12ac0c280e57b67c27b4a520ba228')
            Kinds = @('Build', 'Option', 'Value', 'Option', 'Value', 'Option', 'Value')
        }
        @{ Name = 'the values of the other options of wrapper'
            Arguments = @('wrapper', '--gradle-distribution-url', 'https://services.gradle.org/distributions/gradle-9.9.1-bin.zip', '--network-timeout', '10000', '--retries', '0', '--retry-back-off-ms', '500', '--validate-url')
            Kinds = @('Build', 'Option', 'Value', 'Option', 'Value', 'Option', 'Value', 'Option', 'Value', 'Option')
        }
        @{ Name = 'a value of help''s --task'; Arguments = @('help', '--task', 'connectedCheck'); Kinds = @('Build', 'Option', 'Value') }
        @{ Name = 'a value of tasks'' --group'; Arguments = @('tasks', '--group', 'device'); Kinds = @('Build', 'Option', 'Value') }
        @{ Name = 'a device task after a task option of another task'; Arguments = @('assembleDebug', '--tests', 'installDebug', 'check', '--gradle-version', 'iD'); Kinds = @('Build', 'Option', 'Device', 'Build', 'Option', 'Device') }
        @{ Name = 'a device task after a task option before any task'; Arguments = @('--tests', 'installDebug'); Kinds = @('Option', 'Device') }
        @{ Name = 'a task that -x excludes'; Arguments = @('check', '-x', 'connectedCheck'); Kinds = @('Build', 'Option', 'ExcludedTask') }
        @{ Name = 'a task that --exclude-task excludes'; Arguments = @('check', '--exclude-task', 'installDebug'); Kinds = @('Build', 'Option', 'ExcludedTask') }
        @{ Name = 'a task attached to -x'; Arguments = @('check', '-xconnectedCheck', '-x=installDebug'); Kinds = @('Build', 'Option', 'Option') }
        @{ Name = 'values of -p, -P and -D'; Arguments = @('-p', 'device-folder', '-P', 'name=value', '-D', 'device.name=x', 'check'); Kinds = @('Option', 'Value', 'Option', 'Value', 'Option', 'Value', 'Build') }
        @{ Name = 'a long option after one dash'; Arguments = @('-console', 'plain', 'check'); Kinds = @('Console', 'Value', 'Build') }
        @{ Name = 'a device task after an option''s value'; Arguments = @('--warning-mode', 'all', 'installDebug', '--console=plain', 'cDAT'); Kinds = @('Option', 'Value', 'Device', 'Console', 'Device') }
        @{ Name = 'the console option, with its value attached or after it'; Arguments = @('--console=rich', '--console', 'plain', 'check'); Kinds = @('Console', 'Console', 'Value', 'Build') }
        @{ Name = 'a console option after --, where it is no option of Gradle''s'; Arguments = @('--', 'check', '--console=plain'); Kinds = @('Option', 'Build', 'Option') }
        @{ Name = 'options that only look like the console option'; Arguments = @('--console-unicode=verbose', '-Pconsole=plain', '-console=plain', 'check'); Kinds = @('Option', 'Option', 'Option', 'Build') }
        @{ Name = 'a device task after an option that takes no value'; Arguments = @('--rerun-tasks', 'installDebug', '-qs', 'uA'); Kinds = @('Option', 'Device', 'Option', 'Device') }
        @{ Name = 'a device task after an option that Gradle does not know'; Arguments = @('--unknown', 'installDebug'); Kinds = @('Option', 'Device') }
        @{ Name = 'a device task after -x when -x follows --, where it is no option of Gradle''s'; Arguments = @('--', 'check', '-x', 'installDebug'); Kinds = @('Option', 'Build', 'Option', 'Device') }
        @{ Name = 'a value of --tests after --'; Arguments = @('--', 'testDebugUnitTest', '--tests', 'dev.kestrel.app.X'); Kinds = @('Option', 'Build', 'Option', 'Value') }
        @{ Name = 'an option instead of a value'; Arguments = @('--project-dir', '--offline', 'installDebug'); Kinds = @('Option', 'Option', 'Device') }
        @{ Name = '--serial'; Arguments = @('--serial=emulator-5554', '--serial', 'check'); Kinds = @('Serial', 'Serial', 'Build') }
    ) {
        $parsed = @(Get-GradleArgumentKinds -Arguments $Arguments)
        $parsed.Argument | Should -BeExactly $Arguments
        $parsed.Kind | Should -BeExactly $Kinds
    }
}

Describe 'Assert-NoGradleConsoleArgument' {
    # CI's build job, 2026-12-12: the workflow gave gradle.ps1 --console=plain, which it passes itself, and Gradle refuses a
    # second --console option, even an identical one, with its usage text.
    It 'refuses the console option as Gradle reads it, <Name>, and names it' -ForEach @(
        @{ Name = 'with its value attached'; Arguments = @('check', '--console=plain'); Refused = '--console=plain' }
        @{ Name = 'with another mode'; Arguments = @('--console=rich', 'check'); Refused = '--console=rich' }
        @{ Name = 'with its value after it'; Arguments = @('check', '--console', 'plain'); Refused = '--console' }
        @{ Name = 'after one dash'; Arguments = @('-console', 'plain', 'check'); Refused = '-console' }
    ) {
        $thrown = { Assert-NoGradleConsoleArgument -Arguments $Arguments } | Should -Throw -PassThru
        $thrown.Exception.Message | Should -BeExactly ("Refusing the Gradle argument '$Refused'. The scripts set Gradle's console mode themselves, and " +
            'Gradle refuses a second --console option, even an identical one. Leave it out.')
    }

    It 'accepts every other argument, also those that only look like the console option' {
        { Assert-NoGradleConsoleArgument -Arguments @('check', '--info', '--console-unicode=verbose', '-Dorg.gradle.console=plain', '-Pconsole=plain', '--', '--console=plain') } |
            Should -Not -Throw
        { Assert-NoGradleConsoleArgument -Arguments @() } | Should -Not -Throw
    }
}

Describe 'Get-ConnectedTestArguments' {
    BeforeAll {
        $keep = @(
            '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true'
            '-Pandroid.experimental.testOptions.uninstallIncompatibleApks=false'
            '-Pandroid.testInstrumentationRunnerArguments.clearPackageData=false'
        )
    }

    It 'always passes the properties that keep Kestrel installed with its data, after the caller''s arguments' {
        Get-ConnectedTestArguments -Arguments @(':app:connectedDebugAndroidTest') | Should -BeExactly (@(':app:connectedDebugAndroidTest') + $keep)

        $arguments = @(':core:privacy:connectedDebugAndroidTest', ':app:connectedDebugAndroidTest', 'connectedCheck',
            '-Pandroid.testInstrumentationRunnerArguments.class=dev.kestrel.app.InstallTest,dev.kestrel.app.X#y', '-x', ':core:voice:connectedDebugAndroidTest',
            '--exclude-task', 'lint', '--info', '--quiet', '-q', '--stacktrace', '--offline', '--continue', '--rerun-tasks',
            '--no-configuration-cache')
        Get-ConnectedTestArguments -Arguments $arguments | Should -BeExactly ($arguments + $keep)
    }

    It 'passes a property once when the caller sets it as the script does' {
        Get-ConnectedTestArguments -Arguments @(':app:connectedDebugAndroidTest', '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true') |
            Should -BeExactly (@(':app:connectedDebugAndroidTest') + $keep)
    }

    It 'refuses an argument that sets one of these properties otherwise: <_>' -ForEach @(
        '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=false'
        '--project-prop=android.injected.androidTest.leaveApksInstalledAfterRun=false'
        '-Dorg.gradle.project.android.injected.androidTest.leaveApksInstalledAfterRun=false'
        'android.injected.androidTest.leaveApksInstalledAfterRun=false'
        '-Pandroid.experimental.testOptions.uninstallIncompatibleApks=true'
        '-Pandroid.testInstrumentationRunnerArguments.clearPackageData=true'
    ) {
        $thrown = { Get-ConnectedTestArguments -Arguments @(':app:connectedDebugAndroidTest', $_) } | Should -Throw -PassThru
        $thrown.Exception.Message | Should -BeLike "Refusing the Gradle argument '$_'. connected-test.ps1 itself sets *, so that the run keeps Kestrel and its data."
    }

    It 'refuses every other task and option, such as one that uninstalls Kestrel or runs an init script: <_>' -ForEach @(
        'uninstallAll', ':app:uninstallDebug', 'uA', ':app:installDebug', 'cDAT', 'check', '-I', '--init-script=uninstall.gradle', '-g',
        '--gradle-user-home=x', '-p', '--include-build=x', '-Dandroid.serial=x', '-Pother=x', '-Pandroid.injected.testOnly=false', '--debug',
        '-xlint', '--exclude-task=lint'
    ) {
        $thrown = { Get-ConnectedTestArguments -Arguments @(':app:connectedDebugAndroidTest', $_) } | Should -Throw -PassThru
        $thrown.Exception.Message | Should -BeLike "Refusing the Gradle argument '$_'. connected-test.ps1 accepts only connected test tasks, *"
    }

    It 'refuses -x without the task that it excludes' {
        { Get-ConnectedTestArguments -Arguments @(':app:connectedDebugAndroidTest', '-x') } |
            Should -Throw -ExpectedMessage "Refusing the Gradle argument '-x' without the task that it excludes."
        { Get-ConnectedTestArguments -Arguments @(':app:connectedDebugAndroidTest', '-x', '--info') } |
            Should -Throw -ExpectedMessage "Refusing the Gradle argument '-x' without the task that it excludes."
    }

    It 'refuses Gradle''s --serial option' {
        { Get-ConnectedTestArguments -Arguments @(':app:connectedDebugAndroidTest', '--serial=emulator-5556') } |
            Should -Throw -ExpectedMessage "Refusing the Gradle argument '--serial=emulator-5556'. Choose the device with -Serial."
    }

    # The flags of this list once held --console=plain; the scripts' one way to Gradle has set it itself since then.
    It 'refuses the console option, which the scripts set themselves: <_>' -ForEach @('--console=plain', '--console=rich') {
        $thrown = { Get-ConnectedTestArguments -Arguments @(':app:connectedDebugAndroidTest', $_) } | Should -Throw -PassThru
        $thrown.Exception.Message | Should -BeExactly ("Refusing the Gradle argument '$_'. The scripts set Gradle's console mode themselves, and " +
            'Gradle refuses a second --console option, even an identical one. Leave it out.')
    }
}

Describe 'Get-ConnectedTestGroups' {
    BeforeAll {
        $app = ':app:connectedDebugAndroidTest'
        $arg = '-Pandroid.testInstrumentationRunnerArguments'
        $flow = 'dev.kestrel.app.agent.PermissionFlowTest'
        $gps = 'dev.kestrel.app.agent.GpsLocationTest'
        $media = @('READ_MEDIA_IMAGES', 'READ_MEDIA_VIDEO', 'READ_MEDIA_VISUAL_USER_SELECTED' | ForEach-Object { "android.permission.$_" })
        $location = @('android.permission.ACCESS_FINE_LOCATION', 'android.permission.ACCESS_COARSE_LOCATION')
    }

    It 'runs the classes that need permissions off first, alone, and then the rest of the agent package without them' {
        $groups = @(Get-ConnectedTestGroups -Arguments @($app, "$arg.package=dev.kestrel.app.agent", '--info'))

        $groups.Count | Should -Be 2
        $groups[0].Arguments | Should -BeExactly @($app, '--info', "$arg.class=$flow,$gps")
        $groups[0].Off | Should -BeExactly @($media + $location)
        $groups[1].Arguments | Should -BeExactly @($app, "$arg.package=dev.kestrel.app.agent", '--info', "$arg.notClass=$flow,$gps")
        @($groups[1].Off) | Should -BeNullOrEmpty
    }

    It 'splits a run of all of :app and a list of classes in the same way, and adds them to the caller''s notClass' {
        $whole = @(Get-ConnectedTestGroups -Arguments @($app, "$arg.notClass=dev.kestrel.app.InstallTest"))
        $whole[0].Arguments | Should -BeExactly @($app, "$arg.class=$flow,$gps")
        $whole[1].Arguments | Should -BeExactly @($app, "$arg.notClass=dev.kestrel.app.InstallTest,$flow,$gps")

        $listed = @(Get-ConnectedTestGroups -Arguments @($app, "$arg.class=dev.kestrel.app.agent.AgentLocationTest,$gps#getsAFreshFix"))
        $listed.Count | Should -Be 2
        $listed[0].Arguments | Should -BeExactly @($app, "$arg.class=$gps#getsAFreshFix")
        $listed[0].Off | Should -BeExactly $location
        $listed[1].Arguments | Should -BeExactly @($app, "$arg.class=dev.kestrel.app.agent.AgentLocationTest")
    }

    It 'runs the first group on :app alone, with the caller''s other arguments' {
        $groups = @(Get-ConnectedTestGroups -Arguments @($app, ':core:privacy:connectedDebugAndroidTest', '-x', ':app:lint', "$arg.kestrelRunId=0123"))

        $groups[0].Arguments | Should -BeExactly @($app, '-x', ':app:lint', "$arg.kestrelRunId=0123", "$arg.class=$flow,$gps")
        $groups[1].Arguments | Should -BeExactly @($app, ':core:privacy:connectedDebugAndroidTest', '-x', ':app:lint', "$arg.kestrelRunId=0123", "$arg.notClass=$flow,$gps")
    }

    It 'keeps one group when the run has no such class, or only such classes' {
        foreach ($run in @(
                @($app, "$arg.class=dev.kestrel.app.InstallTest"),
                @($app, "$arg.package=dev.kestrel.app.conversation"),
                @(':core:privacy:connectedDebugAndroidTest'),
                @($app, "$arg.package=dev.kestrel.app.agent", "$arg.notClass=$flow,$gps"))) {
            $groups = @(Get-ConnectedTestGroups -Arguments $run)
            $groups.Count | Should -Be 1
            $groups[0].Arguments | Should -BeExactly $run
            @($groups[0].Off) | Should -BeNullOrEmpty
        }
        $alone = @(Get-ConnectedTestGroups -Arguments @($app, "$arg.class=$flow"))
        $alone.Count | Should -Be 1
        $alone[0].Arguments | Should -BeExactly @($app, "$arg.class=$flow")
        $alone[0].Off | Should -BeExactly $media
    }
}
Describe 'Get-FirstInstallTime' {
    It 'reads the time of each user that has the package, and not of a user without it, as Android 14 and newer show them' {
        $dump = @(
            'Packages:', '  Package [dev.kestrel] (1a2b3c):', '    versionCode=1 minSdk=31 targetSdk=37',
            '    User 0: ceDataInode=4242 installed=true hidden=false suspended=false stopped=false', '      firstInstallTime=2026-11-20 10:11:12',
            '    User 10: ceDataInode=0 installed=false hidden=false suspended=false stopped=true', '      firstInstallTime=1970-01-01 01:00:00'
        )

        Get-FirstInstallTime -Dump $dump | Should -BeExactly @('user 0: 2026-11-20 10:11:12')
    }

    It 'reads the one time of the package that older versions of Android show before its users' {
        Get-FirstInstallTime -Dump @('  Package [dev.kestrel] (1a2b3c):', '    firstInstallTime=2026-11-20 10:11:12', '    User 0: installed=true') |
            Should -BeExactly @('2026-11-20 10:11:12')
    }
}

Describe 'Get-KestrelInstallChange' {
    BeforeAll {
        function New-PackageState($InstallTimes) { [pscustomobject]@{ KestrelInstallTimes = $InstallTimes; TestPackages = @() } }
        $installed = New-PackageState @('user 0: 2026-11-20 10:11:12')
        $lost = 'which deleted its data there: its AI profiles, permissions, settings and the agent''s memory.'
    }

    It 'finds no change when Kestrel keeps its first-install time' {
        Get-KestrelInstallChange -Before $installed -After (New-PackageState @('user 0: 2026-11-20 10:11:12')) -Serial emulator-5554 | Should -BeNullOrEmpty
    }

    It 'names the loss when Kestrel was installed again, with a new first-install time' {
        Get-KestrelInstallChange -Before $installed -After (New-PackageState @('user 0: 2026-11-24 16:20:00')) -Serial emulator-5554 | Should -BeExactly (
            'Kestrel (dev.kestrel) was installed again on emulator-5554 during the tests (first installed user 0: 2026-11-20 10:11:12 ' +
            "before them, user 0: 2026-11-24 16:20:00 now), $lost")
    }

    It 'names the loss when Kestrel was uninstalled' {
        Get-KestrelInstallChange -Before $installed -After (New-PackageState $null) -Serial emulator-5554 |
            Should -BeExactly "Kestrel (dev.kestrel) was uninstalled from emulator-5554 during the tests, $lost"
    }

    It 'finds no change when Kestrel was not installed before the tests' {
        Get-KestrelInstallChange -Before (New-PackageState $null) -After $installed -Serial emulator-5554 | Should -BeNullOrEmpty
    }
}

Describe 'The helpers that read and change the device' {
    BeforeAll {
        Mock Get-Adb { $fakeAdb }
        Mock Start-Sleep {}
    }

    BeforeEach {
        $env:KESTREL_FAKE_ADB = Join-Path $TestDrive 'device.json'
        Set-FakeDevice
        $KestrelTestDevices.Clear()
        Assert-TestDevice -Serial emulator-5554
    }

    AfterAll {
        Remove-Item Env:\KESTREL_FAKE_ADB -ErrorAction SilentlyContinue
    }

    Context 'Kestrel''s packages' {
        It 'reads Kestrel''s first-install time and the test packages, of which Kestrel is none' {
            Set-FakeDevice -Packages ([ordered]@{
                    'dev.kestrel' = '2026-11-20 10:11:12'; 'dev.kestrel.testapp' = '2026-11-21 09:00:00'
                    'dev.kestrel.privacy.test' = '2026-11-21 09:01:00'; 'com.android.vending' = '2026-01-01 00:00:00'
                })

            $state = Get-KestrelPackageState -Serial emulator-5554

            $state.KestrelInstallTimes | Should -BeExactly @('user 0: 2026-11-20 10:11:12')
            $state.TestPackages | Should -BeExactly @('dev.kestrel.privacy.test', 'dev.kestrel.testapp')
        }

        It 'reads no first-install time when Kestrel is not installed' {
            Set-FakeDevice -Packages @{ 'dev.kestrel.testapp' = '2026-11-21 09:00:00' }

            $state = Get-KestrelPackageState -Serial emulator-5554

            $state.KestrelInstallTimes | Should -BeNullOrEmpty
            $state.TestPackages | Should -BeExactly @('dev.kestrel.testapp')
        }

        It 'uninstalls the test packages that the run added, keeps Kestrel and those that were there, and returns $true' {
            Set-FakeDevice -Packages @{ 'dev.kestrel' = '2026-11-20 10:11:12'; 'dev.kestrel.testapp' = '2026-11-21 09:00:00' }
            $before = Get-KestrelPackageState -Serial emulator-5554
            # Gradle installs the test APKs of :app and :core:voice.
            Set-FakeDevice -Packages @{
                'dev.kestrel' = '2026-11-20 10:11:12'; 'dev.kestrel.testapp' = '2026-11-21 09:00:00'
                'dev.kestrel.test' = '2026-11-24 16:00:00'; 'dev.kestrel.voice.test' = '2026-11-24 16:00:01'
            }

            $output = @(Complete-TestPackages -Serial emulator-5554 -Before $before 2>&1)

            $output | Should -BeExactly @($true)
            Get-FakePackage | Sort-Object | Should -BeExactly @('dev.kestrel', 'dev.kestrel.testapp')
        }

        It 'writes an error that names the loss and returns $false when Kestrel was <Name>' -ForEach @(
            @{ Name = 'installed again'; After = @{ 'dev.kestrel' = '2026-11-24 16:20:00' }; Message = 'Kestrel (dev.kestrel) was installed again on emulator-5554 during the tests *' }
            @{ Name = 'uninstalled'; After = @{}; Message = 'Kestrel (dev.kestrel) was uninstalled from emulator-5554 during the tests, which deleted its data there*' }
        ) {
            Set-FakeDevice -Packages @{ 'dev.kestrel' = '2026-11-20 10:11:12' }
            $before = Get-KestrelPackageState -Serial emulator-5554
            Set-FakeDevice -Packages $After

            $output = @(Complete-TestPackages -Serial emulator-5554 -Before $before 2>&1)

            $errors = @($output | Where-Object { $_ -is [System.Management.Automation.ErrorRecord] })
            $errors | Should -HaveCount 1
            "$($errors[0])" | Should -BeLike $Message
            $output[-1] | Should -BeFalse
        }

        It 'takes DUMP back from the fixture app that holds it, and only DUMP, and returns $true' {
            Set-FakeDevice -Packages @{ 'dev.kestrel.testapp' = '2026-11-21 09:00:00' } -Granted @{ 'dev.kestrel.testapp' = @('android.permission.DUMP', 'android.permission.INTERNET') }

            Revoke-ProbeDump -Serial emulator-5554 | Should -BeTrue

            @((Get-FakeDevice).granted.'dev.kestrel.testapp') | Should -BeExactly @('android.permission.INTERNET')
        }

        It 'sends no revoke and returns $true when the fixture app <Name>' -ForEach @(
            @{ Name = 'does not hold DUMP'; Packages = @{ 'dev.kestrel.testapp' = '2026-11-21 09:00:00' } }
            @{ Name = 'is not installed'; Packages = @{ 'dev.kestrel' = '2026-11-20 10:11:12' } }
        ) {
            Set-FakeDevice -Packages $Packages

            Revoke-ProbeDump -Serial emulator-5554 | Should -BeTrue

            @((Get-FakeDevice).calls | Where-Object { $_ -like 'pm revoke*' }) | Should -BeNullOrEmpty
        }

        It 'returns $false and warns with the command that takes DUMP back by hand when it cannot read the device' {
            Set-FakeDevice -Packages @{ 'dev.kestrel.testapp' = '2026-11-21 09:00:00' } -Failures 10
            Mock Write-Warning {}

            Revoke-ProbeDump -Serial emulator-5554 | Should -BeFalse

            Should -Invoke Write-Warning -Times 1 -Exactly -ParameterFilter {
                $Message -like "Could not take DUMP back from dev.kestrel.testapp on emulator-5554 (*). Run: & '$fakeAdb' -s emulator-5554 shell pm revoke dev.kestrel.testapp android.permission.DUMP"
            }
        }

        It 'returns $false and warns with the command that removes the test packages by hand when it cannot read them' {
            Set-FakeDevice -Packages @{ 'dev.kestrel.testapp' = '2026-11-21 09:00:00' }
            $before = Get-KestrelPackageState -Serial emulator-5554
            Set-FakeDevice -Packages @{ 'dev.kestrel.testapp' = '2026-11-21 09:00:00' } -Failures 10
            Mock Write-Warning {}

            Complete-TestPackages -Serial emulator-5554 -Before $before | Should -BeFalse

            Should -Invoke Write-Warning -Times 1 -Exactly -ParameterFilter {
                $Message -like "Could not read the packages of emulator-5554 (*), so the script could not check that Kestrel was not uninstalled or installed again, nor uninstall the test packages. Run: & '$fakeAdb' -s emulator-5554 shell 'for p in `$(pm list packages dev.kestrel); do case `${p#package:} in dev.kestrel.testapp) ;; *"
            }
        }

        It 'refuses to uninstall Kestrel itself' {
            Set-FakeDevice -Packages @{ 'dev.kestrel' = '2026-11-20 10:11:12' }

            { Remove-TestPackages -Serial emulator-5554 -Packages @('dev.kestrel') } | Should -Throw -ExpectedMessage 'dev.kestrel is not a test package of Kestrel.'

            Get-FakePackage | Should -BeExactly @('dev.kestrel')
        }

        It 'returns $false and warns with the command that uninstalls a test APK by hand when the device fails' {
            Set-FakeDevice -Packages @{ 'dev.kestrel.test' = '2026-11-24 16:00:00' } -Failures 10
            Mock Write-Warning {}

            Remove-TestPackages -Serial emulator-5554 -Packages @('dev.kestrel.test') | Should -BeFalse

            Should -Invoke Write-Warning -Times 1 -Exactly -ParameterFilter {
                $Message -eq ("Could not uninstall dev.kestrel.test from emulator-5554 (Could not run 'pm uninstall dev.kestrel.test' on " +
                    "emulator-5554: Bad arguments). Run: & '$fakeAdb' -s emulator-5554 uninstall dev.kestrel.test")
            }
            Get-FakePackage | Should -BeExactly @('dev.kestrel.test')
        }
    }

    Context 'The database''s version' {
        BeforeAll {
            $commit = 'a' * 40
            $kestrel = @{ 'dev.kestrel' = '2026-11-20 10:11:12' }
            # Kestrel's APK on the fake device, with its record of the database version or a debug build's commit.
            function Set-FakeKestrel([string]$Record, [string]$Commit) {
                $files = @{}
                if ($Record) { $files['assets/kestrel/database-version.txt'] = $Record }
                if ($Commit) { $files['assets/build/commit.txt'] = $Commit }
                Set-FakeDevice -Packages $kestrel -Apks @{ 'dev.kestrel' = $files }
            }
            # An APK on this computer that carries the database version -Version.
            function New-FakeApk([int]$Version) {
                Add-Type -AssemblyName System.IO.Compression.FileSystem
                $path = Join-Path $TestDrive "app-$Version.apk"
                Remove-Item -LiteralPath $path -ErrorAction SilentlyContinue
                $archive = [IO.Compression.ZipFile]::Open($path, 'Create')
                try {
                    $writer = New-Object IO.StreamWriter($archive.CreateEntry('assets/kestrel/database-version.txt').Open())
                    try { $writer.Write("$Version`n") } finally { $writer.Dispose() }
                } finally {
                    $archive.Dispose()
                }
                $path
            }
        }

        BeforeEach {
            Mock Write-Host {}
        }

        It 'reads the version that the installed APK records, without starting Kestrel' {
            Set-FakeKestrel -Record "6`n" -Commit "$commit 1`n"

            $installed = Read-InstalledDatabaseVersion -Serial emulator-5554

            $installed.Installed | Should -BeTrue
            $installed.Version | Should -Be 6
            $installed.Source | Should -BeExactly 'as its APK records it'
            (Get-FakeDevice).calls | Should -Not -Contain 'am start*'
        }

        It 'reads the version of a clean debug build without the record from its commit in the repository' {
            Set-FakeKestrel -Commit "$commit 0`n"
            Mock Get-CommitDatabaseVersion { 4 } -ParameterFilter { $Commit -eq ('a' * 40) }

            $installed = Read-InstalledDatabaseVersion -Serial emulator-5554

            $installed.Version | Should -Be 4
            $installed.Source | Should -BeExactly "as its commit $commit sets it"
        }

        It 'does not know the version of a build without the record when <Name>' -ForEach @(
            @{ Name = 'it had uncommitted changes'; Commit = ('a' * 40) + ' 1'; Known = $true; Reason = "it was built from commit $('a' * 40) with changes that nobody had committed" }
            @{ Name = 'it names no commit, as a release build'; Commit = ''; Known = $true; Reason = 'no commit of a debug build' }
            @{ Name = 'the repository lacks its commit'; Commit = ('a' * 40) + ' 0'; Known = $false; Reason = "this repository does not have its commit $('a' * 40)" }
        ) {
            Set-FakeKestrel -Commit $Commit
            Mock Get-CommitDatabaseVersion { if ($Known) { 6 } else { $null } }

            $installed = Read-InstalledDatabaseVersion -Serial emulator-5554

            $installed.Installed | Should -BeTrue
            $installed.Version | Should -BeNullOrEmpty
            $installed.Unknown | Should -BeExactly "its APK records no database version, and $Reason"
        }

        It 'lets a build with the same or a newer version go on, and says both versions' {
            Set-FakeKestrel -Record '6'

            Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 6 -Build 'app-debug.apk'
            Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 7 -Build 'app-debug.apk'

            Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter {
                $Object -eq 'Database version: 6 in app-debug.apk; 6 in the Kestrel on emulator-5554, as its APK records it.'
            }
        }

        It 'refuses a build with an older version' {
            Set-FakeKestrel -Record '6'

            { Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 5 -Build 'app-debug.apk' } |
                Should -Throw -ExpectedMessage ("Refusing to put app-debug.apk on emulator-5554: its database version is 5, and the Kestrel there has version 6, as its APK " +
                    'records it. An older build cannot open a newer database, and the only way back would delete Kestrel''s data there. Build from a ' +
                    'worktree whose core\privacy\database-version.txt is at least 6.')
        }

        It 'refuses an unknown version unless the operator states it, and compares the stated one' {
            Set-FakeKestrel -Commit "$commit 1"

            { Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 6 -Build 'app-debug.apk' } |
                Should -Throw -ExpectedMessage ('Refusing to put app-debug.apk on emulator-5554: the database version of the Kestrel there is unknown, because its APK ' +
                    "records no database version, and it was built from commit $commit with changes that nobody had committed. Only the operator, " +
                    'who knows which build that is, may state its version, with scripts\install.ps1 -InstalledDatabaseVersion <version>.')
            Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 6 -Build 'app-debug.apk' -StatedInstalledVersion 6
            { Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 6 -Build 'app-debug.apk' -StatedInstalledVersion 7 } |
                Should -Throw -ExpectedMessage 'Refusing to put app-debug.apk on emulator-5554: its database version is 6, and the Kestrel there has version 7, as the operator states it *'
        }

        It 'refuses a stated version when the version is known or Kestrel is not installed' {
            Set-FakeKestrel -Record '6'
            { Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 6 -Build 'app-debug.apk' -StatedInstalledVersion 6 } |
                Should -Throw -ExpectedMessage 'Kestrel on emulator-5554 has database version 6, as its APK records it, so leave out -InstalledDatabaseVersion.'

            Set-FakeDevice
            { Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 6 -Build 'app-debug.apk' -StatedInstalledVersion 6 } |
                Should -Throw -ExpectedMessage 'Kestrel is not installed on emulator-5554, so leave out -InstalledDatabaseVersion.'
        }

        It 'lets any build go on when Kestrel is not installed' {
            Set-FakeDevice -Packages @{ 'dev.kestrel.testapp' = '2026-11-21 09:00:00' }

            Assert-NoDatabaseDowngrade -Serial emulator-5554 -BuildVersion 1 -Build 'app-debug.apk'

            Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter { $Object -eq 'Database version: 1 in app-debug.apk; Kestrel is not installed on emulator-5554.' }
        }

        It 'installs an APK with the same version, and refuses one with an older version before adb installs it' {
            Set-FakeKestrel -Record '6'
            $older = New-FakeApk -Version 5
            $same = New-FakeApk -Version 6

            { Install-KestrelApk -Serial emulator-5554 -Path $older } | Should -Throw -ExpectedMessage "Refusing to put $older on emulator-5554: its database version is 5, *"
            @((Get-FakeDevice).calls | Where-Object { $_ -like 'install*' }) | Should -BeNullOrEmpty

            Install-KestrelApk -Serial emulator-5554 -Path $same | Should -Be 0
            @((Get-FakeDevice).calls | Where-Object { $_ -like 'install*' }) | Should -BeExactly @("install -r $same")
        }
    }

    Context 'The owner''s data on kestrel-api37' {
        It 'protects both owner devices but not a clean twin or another phone' {
            Test-OwnerDevice -Serial emulator-5554 | Should -BeTrue

            Set-FakeDevice -A71
            Assert-TestDevice -Serial R58N66RVD7Z
            Test-OwnerDevice -Serial R58N66RVD7Z | Should -BeTrue
            $KestrelTestDevices['other'] = @{ Pattern = 'SM-S916*' }
            Test-OwnerDevice -Serial other | Should -BeFalse
            $KestrelTestDevices['emulator-5560'] = @{ Avd = Get-SharedTestAvd -Name kestrel-api37b }
            Test-OwnerDevice -Serial emulator-5560 | Should -BeFalse
        }

        It 'checks the folder on the A71 before <_>' -ForEach 'Assert-NoOwnerFolder', 'Assert-InstallOwnerFolder' {
            Set-FakeDevice -A71 -Packages @{ 'dev.kestrel' = '2026' }
            Assert-TestDevice -Serial R58N66RVD7Z
            Mock Read-OwnerFolderAnswer { 'ownerFolder=present' }
            $guard = $_
            { & $guard -Serial R58N66RVD7Z } | Should -Throw '*folder chosen*'
            Should -Invoke Read-OwnerFolderAnswer -Exactly -Times 1
        }

        It 'reads accounts without starting the old build for the A71 handover' {
            Set-FakeDevice -A71 -Accounts 2
            Assert-TestDevice -Serial R58N66RVD7Z
            Mock Get-InstalledBuildTraits { 'Legacy' }
            Mock Get-KestrelProcessIds { '' }
            Mock Get-KestrelProfiles { throw 'must not start' }
            (Start-InstallHandover -Serial R58N66RVD7Z).OwnerData.GoogleAccounts | Should -Be 2
            Should -Invoke Get-KestrelProfiles -Times 0
        }

        It 'refuses provider-delete on both owner devices' {
            { Assert-OwnerDataCommand -Serial emulator-5554 -Command provider-delete } |
                Should -Throw -ExpectedMessage "provider-delete was refused on emulator-5554: kestrel-api37 keeps Kestrel's Copilot profile and its credential (AGENTS.md)."
            { Assert-OwnerDataCommand -Serial emulator-5554 -Command provider-standin } | Should -Not -Throw

            Set-FakeDevice -A71
            Assert-TestDevice -Serial R58N66RVD7Z
            { Assert-OwnerDataCommand -Serial R58N66RVD7Z -Command provider-delete } | Should -Throw '*refused*'
        }

        It 'refuses provider-delete on the benchmark AVD kestrel-aw too, which keeps the owner''s Copilot profile' {
            Set-FakeDevice -Avd kestrel-aw
            Assert-TestDevice -Serial emulator-5570 -Needs benchmark
            { Assert-OwnerDataCommand -Serial emulator-5570 -Command provider-delete } |
                Should -Throw -ExpectedMessage "provider-delete was refused on emulator-5570: kestrel-aw keeps Kestrel's Copilot profile and its credential (AGENTS.md)."
            { Assert-OwnerDataCommand -Serial emulator-5570 -Command provider-standin } | Should -Not -Throw
        }

        It 'reads the stand-in''s answer with the default profile''s kind and ID, its credential and the number of Copilot profiles' {
            $state = ConvertFrom-StandInAnswer 'standin=off profile=copilot copilot=1 id=profile-1 credential=present'

            $state['standin'] | Should -Be 'off'
            $state['profile'] | Should -Be 'copilot'
            $state['copilot'] | Should -Be '1'
            $state['id'] | Should -Be 'profile-1'
            $state['credential'] | Should -Be 'present'
            { ConvertFrom-StandInAnswer 'standin=on' } | Should -Throw 'Not an answer of provider-standin*'
            { ConvertFrom-StandInAnswer 'standin=off profile=copilot copilot=1 id=profile-1 credential=maybe' } | Should -Throw 'Not an answer of provider-standin*'
            # Older builds answer without the count, or without the ID and the credential.
            { ConvertFrom-StandInAnswer 'standin=off profile=none' } | Should -Throw 'Not an answer of provider-standin*install.ps1*'
            { ConvertFrom-StandInAnswer 'standin=off profile=copilot copilot=1' } |
                Should -Throw -ExceptionType ([System.IO.InvalidDataException]) -ExpectedMessage 'Not an answer of provider-standin*install.ps1*'
        }

        It 'reads Kestrel''s profiles through hook.ps1 provider-standin' {
            Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "standin=off profile=copilot copilot=1 id=profile-1 credential=present`r`n"; Id = 1 } }

            $profiles = Get-KestrelProfiles -Serial emulator-5554

            $profiles.Profile | Should -BeExactly 'copilot'
            $profiles.Copilot | Should -Be 1
            $profiles.Id | Should -BeExactly 'profile-1'
            $profiles.Credential | Should -BeExactly 'present'
            Should -Invoke Invoke-TimedProcess -Times 1 -Exactly -ParameterFilter {
                ($ArgumentList -join ' ') -like "-NoProfile -ExecutionPolicy Bypass -File *hook.ps1 -Serial emulator-5554 -Command provider-standin"
            }
        }

        It 'throws when hook.ps1 provider-standin fails' {
            Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 1; Output = ''; Id = 1 } }

            { Get-KestrelProfiles -Serial emulator-5554 } | Should -Throw -ExpectedMessage 'scripts\hook.ps1 provider-standin ended with exit code 1'
        }

        It 'reads the Google accounts and Kestrel''s profiles, or why the profiles could not be read' {
            Set-FakeDevice -Accounts 2
            Mock Get-KestrelProfiles { [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' } }

            $state = Get-OwnerDataState -Serial emulator-5554

            $state.GoogleAccounts | Should -Be 2
            $state.Profiles.Profile | Should -BeExactly 'copilot'
            Format-OwnerDataState $state 'kestrel-api37' |
                Should -BeExactly 'kestrel-api37 has 2 Google accounts; Kestrel''s default profile is copilot with its credential present, and it has 1 Copilot profiles'

            Mock Get-KestrelProfiles { throw 'scripts\hook.ps1 provider-standin ended with exit code 1' }
            $unread = Get-OwnerDataState -Serial emulator-5554
            $unread.Profiles | Should -BeNullOrEmpty
            $unread.ProfilesUnread | Should -BeExactly 'scripts\hook.ps1 provider-standin ended with exit code 1'
        }

        It 'stops when Kestrel answers provider-standin in another form, as an older build does, instead of comparing only the accounts' {
            Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "standin=off profile=copilot copilot=1`r`n"; Id = 1 } }

            { Get-OwnerDataState -Serial emulator-5554 } |
                Should -Throw -ExceptionType ([System.IO.InvalidDataException]) -ExpectedMessage 'Not an answer of provider-standin*install.ps1*'
        }

        It 'says that the data could not be checked when the accounts cannot be read' {
            Set-FakeDevice -Failures 10
            $before = [pscustomobject]@{ GoogleAccounts = 1; Profiles = $null; ProfilesUnread = 'x' }

            Compare-OwnerData -Serial emulator-5554 -Before $before -During 'the tests' |
                Should -BeLike 'The owner''s data on emulator-5554 could not be read after the tests (*), so it was not checked there.'
        }

        It 'names an answer of provider-standin in another form after a run, which it could not compare' {
            $before = [pscustomobject]@{ GoogleAccounts = 1; Profiles = [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' }; ProfilesUnread = $null }
            Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "standin=off profile=copilot copilot=1`r`n"; Id = 1 } }

            Compare-OwnerData -Serial emulator-5554 -Before $before -During 'the tests' |
                Should -BeLike 'The owner''s data on emulator-5554 could not be read after the tests (Not an answer of provider-standin*), so it was not checked there.'
        }

        # Plan 8D (review rounds 5 and 6, 1): what an owner-check's answer says of the owner's folder.
        It 'reads the owner''s folder from an owner-check''s answer, and a build without ownerFolder= as one without a folder' {
            ConvertTo-OwnerFolderState 'store=a1 memory=b2 settings=c3 ownerFolder=none' | Should -BeExactly 'None'
            ConvertTo-OwnerFolderState 'store=a1 memory=b2 settings=c3 ownerFolder=present' | Should -BeExactly 'Present'
            ConvertTo-OwnerFolderState 'store=a1 memory=b2 settings=c3 ownerFolder=unreadable' | Should -BeExactly 'Unreadable'
            ConvertTo-OwnerFolderState 'store=a1 memory=b2 settings=c3' | Should -BeExactly 'NoFolderBuild'
            ConvertTo-OwnerFolderState 'no such hook' | Should -BeExactly 'Unanswered'
        }

        It 'lets a run start only when the owner has no folder, and an install also when Kestrel cannot tell' {
            Mock Test-OwnerDevice { $true }
            Mock Get-KestrelPackageNames { @('dev.kestrel') }
            Mock Read-OwnerFolderAnswer { 'store=a1 ownerFolder=present' }
            { Assert-NoOwnerFolder -Serial emulator-5554 } | Should -Throw '*unchosen on kestrel-api37*'
            { Assert-InstallOwnerFolder -Serial emulator-5554 } | Should -Throw '*nothing was installed*'
            Mock Read-OwnerFolderAnswer { 'store=a1 ownerFolder=unreadable' }
            { Assert-NoOwnerFolder -Serial emulator-5554 } | Should -Throw '*cannot be read (Unreadable)*'
            { Assert-InstallOwnerFolder -Serial emulator-5554 } | Should -Throw '*nothing was installed*'
            Mock Read-OwnerFolderAnswer { throw 'no answer' }
            { Assert-NoOwnerFolder -Serial emulator-5554 } | Should -Throw '*Could not tell*'
            Assert-InstallOwnerFolder -Serial emulator-5554 3>&1 | Should -BeLike '*the install goes on*'
            Mock Read-OwnerFolderAnswer { 'store=a1 ownerFolder=none' }
            { Assert-NoOwnerFolder -Serial emulator-5554 } | Should -Not -Throw
        }
    }
}

Describe 'Get-OwnerDataChange' {
    BeforeAll {
        function New-OwnerData([int]$Accounts, [string]$Kind, [int]$Copilot, [string]$Unread, [string]$Id = 'profile-1', [string]$Stored = 'present') {
            $profiles = if ($Kind) { [pscustomobject]@{ Profile = $Kind; Copilot = $Copilot; Id = $Id; Credential = $Stored } } else { $null }
            [pscustomobject]@{ GoogleAccounts = $Accounts; Profiles = $profiles; ProfilesUnread = $Unread }
        }
        $before = New-OwnerData 1 'copilot' 1
    }

    It 'finds no change when the accounts and the profiles are as before' {
        Get-OwnerDataChange -Before $before -After (New-OwnerData 1 'copilot' 1) -Serial emulator-5554 -During 'the tests' | Should -BeNullOrEmpty
    }

    It 'names each change' {
        Get-OwnerDataChange -Before $before -After (New-OwnerData 0 'none' 0 -Id 'none' -Stored 'none') -Serial emulator-5554 -During 'the tests' | Should -BeExactly @(
            'The number of Google accounts on emulator-5554 changed during the tests: 1 before, 0 now.'
            'Kestrel''s default profile on emulator-5554 changed during the tests: copilot before, none now.'
            'The number of Kestrel''s Copilot profiles on emulator-5554 changed during the tests: 1 before, 0 now.'
            'Kestrel''s default profile on emulator-5554 was replaced during the tests: profile-1 before, none now.'
            'The credential of Kestrel''s default profile on emulator-5554 changed during the tests: present before, none now.'
        )
    }

    It 'catches a Copilot profile that another Copilot profile replaced, although the kind and the count stay' {
        Get-OwnerDataChange -Before $before -After (New-OwnerData 1 'copilot' 1 -Id 'profile-2') -Serial emulator-5554 -During 'the tests' |
            Should -BeExactly 'Kestrel''s default profile on emulator-5554 was replaced during the tests: profile-1 before, profile-2 now.'
    }

    It 'catches a credential that was deleted while its profile stayed' {
        Get-OwnerDataChange -Before $before -After (New-OwnerData 1 'copilot' 1 -Stored 'missing') -Serial emulator-5554 -During 'the tests' |
            Should -BeExactly 'The credential of Kestrel''s default profile on emulator-5554 changed during the tests: present before, missing now.'
    }

    It 'counts profiles that cannot be read afterwards as a change' {
        Get-OwnerDataChange -Before $before -After (New-OwnerData 1 '' 0 'exit code 1') -Serial emulator-5554 -During 'the tests' |
            Should -BeExactly 'Kestrel''s profiles on emulator-5554 could not be read after the tests (exit code 1), so its Copilot profile may be gone.'
    }

    It 'compares only the accounts when the profiles could not be read before' {
        $unreadBefore = New-OwnerData 1 '' 0 'Kestrel is not installed'

        Get-OwnerDataChange -Before $unreadBefore -After (New-OwnerData 1 'copilot' 1) -Serial emulator-5554 -During 'the tests' | Should -BeNullOrEmpty
        Get-OwnerDataChange -Before $unreadBefore -After (New-OwnerData 2 'copilot' 1) -Serial emulator-5554 -During 'the tests' |
            Should -BeExactly 'The number of Google accounts on emulator-5554 changed during the tests: 1 before, 2 now.'
    }
}

Describe 'The guard of the benchmark AVD kestrel-aw' {
    BeforeAll {
        function New-BenchmarkState([int]$Accounts = 0, [string]$Id = 'profile-1', [string]$Stored = 'present', [int]$Copilot = 1, [string]$Kind = 'copilot') {
            [pscustomobject]@{ GoogleAccounts = $Accounts; Profiles = [pscustomobject]@{ Profile = $Kind; Copilot = $Copilot; Id = $Id; Credential = $Stored }; ProfilesUnread = $null; KestrelInstalled = $true }
        }
        $before = New-BenchmarkState
    }

    It 'passes an AVD without a Google account before a step, and an unchanged one after it, and returns the state that it read' {
        Mock Get-BenchmarkAvdState { New-BenchmarkState }
        (Assert-BenchmarkAvd -Serial emulator-5570).Profiles.Id | Should -BeExactly 'profile-1'
        (Assert-BenchmarkAvd -Serial emulator-5570 -Before $before -During 'the step').Profiles.Id | Should -BeExactly 'profile-1'
    }

    It 'refuses a Google account, before a step and after it' {
        Mock Get-BenchmarkAvdState { New-BenchmarkState -Accounts 1 }
        { Assert-BenchmarkAvd -Serial emulator-5570 } | Should -Throw -ExpectedMessage ("kestrel-aw on emulator-5570 is a benchmark AVD, which never holds the owner's Google account, " +
            'but before the step: emulator-5570 has 1 Google accounts. No script signs anything in there and none removes it: the operator checks how it got there (docs\testing.md, the test AVDs).')
        { Assert-BenchmarkAvd -Serial emulator-5570 -Before $before -During 'the step' } | Should -Throw -ExpectedMessage '*but after the step: emulator-5570 has 1 Google accounts.*'
    }

    It 'refuses a replaced default profile and a missing credential after a step' {
        Mock Get-BenchmarkAvdState { New-BenchmarkState -Id 'profile-2' }
        { Assert-BenchmarkAvd -Serial emulator-5570 -Before $before -During 'the step' } |
            Should -Throw -ExpectedMessage '*Kestrel''s default profile on emulator-5570 was replaced during the step: profile-1 before, profile-2 now.*'
        Mock Get-BenchmarkAvdState { New-BenchmarkState -Stored 'missing' }
        { Assert-BenchmarkAvd -Serial emulator-5570 -Before $before -During 'the step' } |
            Should -Throw -ExpectedMessage '*The credential of Kestrel''s default profile on emulator-5570 changed during the step: present before, missing now.*'
        Mock Get-BenchmarkAvdState { New-BenchmarkState -Copilot 2 }
        { Assert-BenchmarkAvd -Serial emulator-5570 -Before $before -During 'the step' } |
            Should -Throw -ExpectedMessage '*The number of Kestrel''s Copilot profiles on emulator-5570 changed during the step: 1 before, 2 now.*'
    }

    It 'refuses an installed Kestrel whose profiles cannot be read, because a profile could then not be checked' {
        Mock Get-BenchmarkAvdState { [pscustomobject]@{ GoogleAccounts = 0; Profiles = $null; ProfilesUnread = 'exit code 1'; KestrelInstalled = $true } }
        { Assert-BenchmarkAvd -Serial emulator-5570 } | Should -Throw -ExpectedMessage "*Kestrel's profiles on emulator-5570 could not be read (exit code 1)*"
        Mock Get-BenchmarkAvdState { [pscustomobject]@{ GoogleAccounts = 0; Profiles = $null; ProfilesUnread = 'Kestrel is not installed'; KestrelInstalled = $false } }
        { Assert-BenchmarkAvd -Serial emulator-5570 } | Should -Not -Throw
    }

    It 'reads the Google accounts, whether Kestrel is installed, and its profiles' {
        Mock Get-OwnerDataState { [pscustomobject]@{ GoogleAccounts = 0; Profiles = $null; ProfilesUnread = 'x' } }
        Mock Get-KestrelPackageNames { @('dev.kestrel') }
        $state = Get-BenchmarkAvdState -Serial emulator-5570
        $state.KestrelInstalled | Should -BeTrue
        $state.GoogleAccounts | Should -Be 0
    }

    It 'guards kestrel-aw around a run, as every script that uses the device data guard does' {
        Mock Get-AcceptedTestAvd { Get-TestAvd -Name 'kestrel-aw' }
        Mock Get-BenchmarkAvdState { New-BenchmarkState }
        $guard = Start-DeviceDataGuard -Serial emulator-5570
        $guard.Kind | Should -BeExactly 'benchmark'
        Complete-DeviceDataGuard -Guard $guard -Serial emulator-5570 -During 'the run' | Should -BeNullOrEmpty
        Mock Get-BenchmarkAvdState { New-BenchmarkState -Id 'profile-9' }
        Complete-DeviceDataGuard -Guard $guard -Serial emulator-5570 -During 'the run' | Should -BeLike '*was replaced during the run: profile-1 before, profile-9 now.*'
    }
}

Describe 'The health of kestrel-api37' {
    BeforeAll {
        # An answer of Format-EmulatorHealthCommand's command, as kestrel-api37 gave it on 2026-11-27 (healthy: 57 ticks
        # of the sensors HAL in 10.03 s), with the HAL's CPU ticks of the test. Between the two 'cpu' lines of
        # /proc/stat, the 4 CPUs pass 4000 ticks: the test's ticks of user, iowait, irq, softirq and steal, and the rest
        # in idle (48 ticks of user are 1.2 %).
        function New-HealthAnswer([long]$SecondTicks = 5566, [long]$BusyTicks = 48, [long]$IowaitTicks = 0, [long]$IrqTicks = 0,
            [long]$SoftirqTicks = 0, [long]$StealTicks = 0, [string]$SecondPid = '487', [string]$FirstCpu = 'cpu 1000 100 2000 400000 50 0 20 0 0 0',
            [string]$SecondCpu) {
            $idle = 400000 + 4000 - $BusyTicks - $IowaitTicks - $IrqTicks - $SoftirqTicks - $StealTicks
            if (-not $PSBoundParameters.ContainsKey('SecondCpu')) {
                $SecondCpu = "cpu $(1000 + $BusyTicks) 100 2000 $idle $(50 + $IowaitTicks) $IrqTicks $(20 + $SoftirqTicks) $StealTicks 0 0"
            }
            @('pid=487', 'ticks=100', 'cpus=4'
                'first=1221.23 3836.58 487 (android.hardwar) S 1 487 0 0 -1 4194560 842 0 18 0 70 5439 0 0 20 0 5 0 938 11156234240 1358'
                "firstcpu=$FirstCpu"
                "second=1231.26 3875.04 $SecondPid (android.hardwar) S 1 487 0 0 -1 4194560 842 0 18 0 0 $SecondTicks 0 0 20 0 5 0 938 11156234240 1358"
                if ($SecondCpu) { "secondcpu=$SecondCpu" })
        }
        Mock Get-Adb { $fakeAdb }
        Mock Write-Host {}
    }

    BeforeEach {
        $env:KESTREL_FAKE_ADB = Join-Path $TestDrive 'device.json'
        Set-FakeDevice
        $KestrelTestDevices.Clear()
        Assert-TestDevice -Serial emulator-5554
        # A clock that only the pauses and the readings move; a reading that a test answers takes 10 s, as on the device.
        $clock = [pscustomobject]@{ Now = [datetime]::new(2026, 11, 27, 18, 0, 0) }
        Mock Get-Date { $clock.Now }
        Mock Start-Sleep { $clock.Now = $clock.Now.AddSeconds($Seconds) }
        # An emulator set up for a run; the Describe below checks its setup.
        Mock Read-EmulatorSetup { [pscustomobject]@{ Cpus = 6; CpusAnswer = '6'; Process = $true; Gpu = 'swiftshader'; CrashReports = 'disabled' } }
    }

    AfterAll {
        Remove-Item Env:\KESTREL_FAKE_ADB -ErrorAction SilentlyContinue
    }

    It 'reads the CPU use of the sensors HAL and of all of Android between the two samples, and the CPUs' {
        $reading = ConvertFrom-EmulatorHealthAnswer (New-HealthAnswer)

        [math]::Round($reading.SensorsCpuPercent, 2) | Should -Be 5.68
        $reading.BusyCpus | Should -Be 0.048
        $reading.Cpus | Should -Be 4
        [math]::Round($reading.Seconds, 2) | Should -Be 10.03
    }

    It 'finds the sensors HAL by each name that a test AVD''s image gives it: AIDL on Android 17, HIDL 2.1 on kestrel-aw''s Android 13' {
        Format-EmulatorHealthCommand | Should -BeLike 'p=$(pidof android.hardware.sensors-service.multihal android.hardware.sensors@2.1-service.multihal); echo pid=$p; *'
    }

    It 'counts the time of all of Android from the 8 times of /proc/stat: <Name>' -ForEach @(
        @{ Name = 'iowait counts as idle'; Answer = @{ BusyTicks = 48; IowaitTicks = 1000 }; Busy = 0.048 }
        @{ Name = 'irq, softirq and steal count as busy'; Answer = @{ BusyTicks = 0; IrqTicks = 100; SoftirqTicks = 100; StealTicks = 300 }; Busy = 0.5 }
    ) {
        (ConvertFrom-EmulatorHealthAnswer (New-HealthAnswer @Answer)).BusyCpus | Should -Be $Busy
    }

    It 'lets a healthy kestrel-api37 start, and says how healthy it is' {
        Mock Invoke-SettingsCommand { New-HealthAnswer }

        { Assert-EmulatorHealthy -Serial emulator-5554 } | Should -Not -Throw

        Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter {
            $Object -eq 'kestrel-api37 (emulator-5554) is healthy: over 10.0 s, the sensors HAL used 5.7 % of one CPU, and Android used 0.05 of its 4 CPUs (1.2 %).'
        }
    }

    It 'refuses a degraded kestrel-api37 at once, with the advice to cold-boot, when the sensors HAL is above its limit: <Name>' -ForEach @(
        @{ Name = 'the sensors HAL'; Ticks = 5509 + 476; Busy = 200
            Message = 'Refusing to start on emulator-5554: kestrel-api37 has degraded: the sensors HAL (android.hardware.sensors-service.multihal or android.hardware.sensors@2.1-service.multihal) used 47.5 % of one CPU over 10.0 s, above the limit of 30 %. Cold-boot it with scripts\cold-boot.ps1 -Serial emulator-5554, and then run this again.' }
        @{ Name = 'the sensors HAL and all of Android'; Ticks = 5509 + 900; Busy = 1600
            Message = 'Refusing to start on emulator-5554: kestrel-api37 has degraded: the sensors HAL * above the limit of 30 %; Android used 1.60 of its 4 CPUs * above the limit of 1 CPU. Cold-boot it with *' }
    ) {
        Mock Invoke-SettingsCommand { New-HealthAnswer -SecondTicks $Ticks -BusyTicks $Busy }

        { Assert-EmulatorHealthy -Serial emulator-5554 } | Should -Throw -ExpectedMessage $Message

        Should -Invoke Invoke-SettingsCommand -Times 1 -Exactly
    }

    It 'reads a busy kestrel-api37 again for 2 minutes, and then refuses it as busy, with the advice to wait and without a cold boot' {
        Mock Invoke-SettingsCommand { $clock.Now = $clock.Now.AddSeconds(10); New-HealthAnswer -BusyTicks 2416 }

        { Assert-EmulatorHealthy -Serial emulator-5554 } | Should -Throw -ExpectedMessage ('Refusing to start on emulator-5554: kestrel-api37 is busy: ' +
            'Android used 2.42 of its 4 CPUs (60.4 %) over 10.0 s, above the limit of 1 CPU, and stayed above it for 2 minutes. Something runs on ' +
            'kestrel-api37, such as another test run, an install or an evaluation task: wait for the running job to end, or check what runs ' +
            '(adb -s emulator-5554 shell top -b -n 1), and then run this again.')

        # Readings end at 10, 40, 70 and 100 s; a pause and a reading more (20 s + 15 s) could end after 120 s.
        Should -Invoke Invoke-SettingsCommand -Times 4 -Exactly
        Should -Invoke Start-Sleep -Times 3 -Exactly -ParameterFilter { $Seconds -eq 20 }
    }

    It 'lets kestrel-api37 start when it was busy only for a moment, as at an install''s end' {
        $answers = [System.Collections.Generic.Queue[object]]::new([object[]]@(2416, 48))
        Mock Invoke-SettingsCommand { $clock.Now = $clock.Now.AddSeconds(10); New-HealthAnswer -BusyTicks $answers.Dequeue() }

        { Assert-EmulatorHealthy -Serial emulator-5554 } | Should -Not -Throw

        Should -Invoke Invoke-SettingsCommand -Times 2 -Exactly
    }

    It 'refuses a busy kestrel-api37 as degraded, with the advice to cold-boot, when the sensors HAL climbs above its limit while it waits' {
        $answers = [System.Collections.Generic.Queue[object]]::new([object[]]@(5566, (5509 + 476)))
        Mock Invoke-SettingsCommand { $clock.Now = $clock.Now.AddSeconds(10); New-HealthAnswer -SecondTicks $answers.Dequeue() -BusyTicks 2416 }

        { Assert-EmulatorHealthy -Serial emulator-5554 } | Should -Throw -ExpectedMessage 'Refusing to start on emulator-5554: kestrel-api37 has degraded: the sensors HAL * Cold-boot it with scripts\cold-boot.ps1 -Serial emulator-5554, and then run this again.'
    }

    It 'lets kestrel-api37 start at the limits' {
        # 30 % of one CPU over 10.03 s is 300.9 ticks, and 1000 of the 4000 ticks of 4 CPUs are 1 CPU.
        Mock Invoke-SettingsCommand { New-HealthAnswer -SecondTicks (5509 + 300) -BusyTicks 1000 }

        { Assert-EmulatorHealthy -Serial emulator-5554 } | Should -Not -Throw
    }

    It 'refuses kestrel-api37 with the advice to cold-boot when the health cannot be read: <Name>' -ForEach @(
        @{ Name = 'no sensors HAL'; Answer = @('pid=', 'ticks=100', 'cpus=4', 'first=1221.23 3836.58', 'firstcpu=cpu 1000 100 2000 400000 50 0 20 0 0 0'
                'second=1231.26 3875.04', 'secondcpu=cpu 1048 100 2000 403952 50 0 20 0 0 0')
            Message = '*no process ID of android.hardware.sensors-service.multihal or android.hardware.sensors@2.1-service.multihal*' }
        @{ Name = 'a HAL that started again'; Answer = 'restarted'; Message = '*no second sample of android.hardware.sensors-service.multihal or android.hardware.sensors@2.1-service.multihal under the process ID 487*' }
        @{ Name = 'no CPU times of all of Android'; Answer = 'nocpu'; Message = '*no secondcpu sample of /proc/stat*' }
        @{ Name = 'a cpu line with fewer than 8 times'; Answer = 'shortcpu'; Message = '*no firstcpu sample of /proc/stat*' }
        @{ Name = 'no CPU time between the samples'; Answer = 'samecpu'; Message = '*no CPU time between the two samples of /proc/stat*' }
        @{ Name = 'no answer'; Answer = 'throws'; Message = '*Could not run*' }
    ) {
        Mock Invoke-SettingsCommand {
            switch ($Answer) {
                'restarted' { New-HealthAnswer -SecondPid '912' }
                'nocpu' { New-HealthAnswer -SecondCpu '' }
                'shortcpu' { New-HealthAnswer -FirstCpu 'cpu 1 2 3 4' }
                'samecpu' { New-HealthAnswer -SecondCpu 'cpu 1000 100 2000 400000 50 0 20 0 0 0' }
                'throws' { throw "Could not run 'p=...' on emulator-5554." }
                default { $Answer }
            }
        }

        { Assert-EmulatorHealthy -Serial emulator-5554 } |
            Should -Throw -ExpectedMessage "Refusing to start on emulator-5554: the health of kestrel-api37 could not be read ($Message). Cold-boot it with scripts\cold-boot.ps1 -Serial emulator-5554, and then run this again."
        Should -Invoke Invoke-SettingsCommand -Times 1 -Exactly
    }

    It 'reads nothing on the A71' {
        Set-FakeDevice -A71
        Assert-TestDevice -Serial R58N66RVD7Z
        Mock Invoke-SettingsCommand { throw 'no command may reach the A71' }

        { Assert-EmulatorHealthy -Serial R58N66RVD7Z } | Should -Not -Throw

        Should -Invoke Invoke-SettingsCommand -Times 0 -Exactly
    }
}

Describe 'The setup of kestrel-api37' {
    BeforeAll {
        Mock Get-Adb { $fakeAdb }
        Mock Write-Host {}
        function New-Setup([object]$Cpus = 6, [string]$Gpu = 'swiftshader', [bool]$Process = $true, [string]$CrashReports = 'disabled') {
            [pscustomobject]@{
                Cpus = $(if ("$Cpus" -match '^\d+$') { [int]$Cpus }); CpusAnswer = "$Cpus"; Process = $Process; Gpu = $(if ($Gpu) { $Gpu })
                CrashReports = $(if ($CrashReports) { $CrashReports })
            }
        }
    }

    BeforeEach {
        $env:KESTREL_FAKE_ADB = Join-Path $TestDrive 'device.json'
        Set-FakeDevice
        $KestrelTestDevices.Clear()
        Assert-TestDevice -Serial emulator-5554
        # The health of an emulator that passes; only its setup differs between the tests.
        Mock Read-EmulatorHealthWithin { }
    }

    AfterAll {
        Remove-Item Env:\KESTREL_FAKE_ADB -ErrorAction SilentlyContinue
    }

    It 'reads the CPUs that Android counts and the -gpu and -crash-report-mode options of the emulator''s qemu process' {
        Mock Invoke-SettingsCommand { if ($Command -ne 'nproc') { throw "Only nproc, not '$Command'." }; '6' }
        Mock Get-EmulatorProcess { [pscustomobject]@{ ProcessId = 4711; CommandLine = 'qemu-system-x86_64-headless.exe -avd kestrel-api37 -no-boot-anim -gpu host -no-window -crash-report-mode never' } }

        $setup = Read-EmulatorSetup -Serial emulator-5554

        $setup.Cpus | Should -Be 6
        $setup.Process | Should -BeTrue
        $setup.Gpu | Should -BeExactly 'host'
        $setup.CrashReports | Should -BeExactly 'never'
        Should -Invoke Get-EmulatorProcess -Times 1 -Exactly -ParameterFilter { $AvdName -eq 'kestrel-api37' }
    }

    It 'reads no number when Android does not answer one, and no process when none runs' {
        Mock Invoke-SettingsCommand { throw "Could not run 'nproc' on emulator-5554." }
        Mock Get-EmulatorProcess { }

        $setup = Read-EmulatorSetup -Serial emulator-5554

        $setup.Cpus | Should -BeNullOrEmpty
        $setup.CpusAnswer | Should -BeExactly "Could not run 'nproc' on emulator-5554."
        $setup.Process | Should -BeFalse
    }

    It 'lets kestrel-api37 start with 6 CPUs, -gpu swiftshader and its crash reporter off, and then reads its health' {
        Mock Read-EmulatorSetup { New-Setup }

        Get-EmulatorSetupProblem -Setup (New-Setup) -Serial emulator-5554 -AvdName kestrel-api37 | Should -BeNullOrEmpty
        { Assert-EmulatorHealthy -Serial emulator-5554 } | Should -Not -Throw

        Should -Invoke Read-EmulatorHealthWithin -Times 1 -Exactly
    }

    It 'refuses kestrel-api37 at once, before its health is read, when it runs otherwise: <Name>' -ForEach @(
        @{ Name = 'with 4 CPUs'; Cpus = 4; Gpu = 'swiftshader'; Process = $true; CrashReports = 'disabled'
            Message = 'Refusing to start on emulator-5554: kestrel-api37 is not set up for a run: it runs with 4 CPUs, not 6. Every run needs 6 CPUs, -gpu swiftshader and the emulator''s crash reporter off (-crash-report-mode disabled): with the graphics card the instant commands'' tests failed, and after a crash the crash reporter leaves the emulator frozen (docs\testing.md). Run scripts\create-avd.ps1, which sets hw.cpu.ncore=6 in its config.ini, and then cold-boot it with scripts\cold-boot.ps1 -Serial emulator-5554, which starts it with -gpu swiftshader and -crash-report-mode disabled, and then run this again.' }
        @{ Name = 'with the graphics card'; Cpus = 6; Gpu = 'host'; Process = $true; CrashReports = 'disabled'
            Message = 'Refusing to start on emulator-5554: kestrel-api37 is not set up for a run: it runs with -gpu host, not with -gpu swiftshader. Every run needs 6 CPUs, -gpu swiftshader and the emulator''s crash reporter off (-crash-report-mode disabled): with the graphics card the instant commands'' tests failed, and after a crash the crash reporter leaves the emulator frozen (docs\testing.md). Cold-boot it with scripts\cold-boot.ps1 -Serial emulator-5554, which starts it with -gpu swiftshader and -crash-report-mode disabled, and then run this again.' }
        @{ Name = 'with its crash reporter on'; Cpus = 6; Gpu = 'swiftshader'; Process = $true; CrashReports = 'never'
            Message = '*: it runs with -crash-report-mode never, not with -crash-report-mode disabled. * Cold-boot it with *' }
        @{ Name = 'without a -crash-report-mode option'; Cpus = 6; Gpu = 'swiftshader'; Process = $true; CrashReports = ''
            Message = '*: it runs without a -crash-report-mode option, so its crash reporter is on. * Cold-boot it with *' }
        @{ Name = 'without a -gpu option and with 8 CPUs'; Cpus = 8; Gpu = ''; Process = $true; CrashReports = 'disabled'
            Message = '*: it runs with 8 CPUs, not 6; it runs without a -gpu option, not with -gpu swiftshader. * Run scripts\create-avd.ps1, *' }
        @{ Name = 'with CPUs that cannot be read'; Cpus = 'nproc: not found'; Gpu = 'swiftshader'; Process = $true; CrashReports = 'disabled'
            Message = '*: its number of CPUs could not be read (''nproc'' answered ''nproc: not found''). * Cold-boot it with *' }
        @{ Name = 'without its qemu process'; Cpus = 6; Gpu = ''; Process = $false; CrashReports = ''
            Message = '*: its qemu process was not found, so its GPU mode and its crash reporter are unknown. * Cold-boot it with *' }
    ) {
        $setup = New-Setup -Cpus $Cpus -Gpu $Gpu -Process $Process -CrashReports $CrashReports
        Mock Read-EmulatorSetup { $setup }

        { Assert-EmulatorHealthy -Serial emulator-5554 } | Should -Throw -ExpectedMessage $Message

        Should -Invoke Read-EmulatorHealthWithin -Times 0 -Exactly
        (Get-EmulatorHealthRefusal -Serial emulator-5554).Kind | Should -BeExactly 'Misconfigured'
    }

    It 'reads no setup on the A71' {
        Set-FakeDevice -A71
        Assert-TestDevice -Serial R58N66RVD7Z
        Mock Read-EmulatorSetup { throw 'no setup of the A71 is read' }

        { Assert-EmulatorHealthy -Serial R58N66RVD7Z } | Should -Not -Throw

        Should -Invoke Read-EmulatorSetup -Times 0 -Exactly
    }

    It 'reads the -grpc option of the emulator''s qemu process' {
        Mock Invoke-SettingsCommand { '6' }
        Mock Get-EmulatorProcess { [pscustomobject]@{ ProcessId = 4711; CommandLine = 'qemu-system-x86_64-headless.exe -avd kestrel-aw -gpu swiftshader -port 5570 -grpc 8554 -crash-report-mode disabled' } }

        (Read-EmulatorSetup -Serial emulator-5554).Grpc | Should -BeExactly '8554'
    }

    It 'refuses kestrel-aw without its gRPC port, or with another, and passes it with its own; the other AVDs need none' -ForEach @(
        @{ Grpc = ''; Message = "kestrel-aw is not set up for a run: it runs without a -grpc option, not with -grpc 8554, which AndroidWorld's controller connects to.*Cold-boot it with *" }
        @{ Grpc = '8555'; Message = "kestrel-aw is not set up for a run: it runs with -grpc 8555, not with -grpc 8554, which AndroidWorld's controller connects to.*" }
    ) {
        $setup = New-Setup
        $setup | Add-Member NoteProperty Grpc $(if ($Grpc) { $Grpc } else { $null })
        Get-EmulatorSetupProblem -Setup $setup -Serial emulator-5570 -AvdName kestrel-aw | Should -BeLike $Message
        $setup.Grpc = '8554'
        Get-EmulatorSetupProblem -Setup $setup -Serial emulator-5570 -AvdName kestrel-aw | Should -BeNullOrEmpty
        $setup.Grpc = $null
        Get-EmulatorSetupProblem -Setup $setup -Serial emulator-5560 -AvdName kestrel-api37b | Should -BeNullOrEmpty
    }
}

Describe 'Invoke-KestrelColdBoot' {
    BeforeAll {
        Mock Write-Host {}
        Mock Write-Warning {}
    }

    BeforeEach {
        $steps = [System.Collections.Generic.List[string]]::new()
        $state = [pscustomobject]@{ GoogleAccounts = 1; Profiles = [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = 'profile-1'; Credential = 'present' }; ProfilesUnread = $null }
        Mock Assert-TestDevice { $steps.Add("Assert-TestDevice $Serial needs=$Needs") }
        Mock Get-AcceptedTestAvd { Get-OwnerAvd }
        Mock Get-OwnerDataState { $steps.Add("Get-OwnerDataState $Serial"); $state }
        Mock Restart-KestrelEmulator { $steps.Add("Restart-KestrelEmulator $Serial window=$Window gpu=$Gpu") }
        Mock Compare-OwnerData { $steps.Add("Compare-OwnerData $Serial during=$During") }
        Mock Wait-EmulatorHealthy { $steps.Add("Wait-EmulatorHealthy $Serial") }
    }

    # Plan 9B's fix round 2: right after the boot Android is busy, and Kestrel's hook could not be read then, which ended a
    # trial; the data is compared on the settled emulator.
    It 'checks the device, reads the owner''s data, cold-boots without a window, waits for a healthy emulator and compares the owner''s data, in this order' {
        Invoke-KestrelColdBoot -Serial emulator-5554

        @($steps) | Should -BeExactly @(
            'Assert-TestDevice emulator-5554 needs=clean benchmark'
            'Get-OwnerDataState emulator-5554'
            'Restart-KestrelEmulator emulator-5554 window=False gpu=swiftshader'
            'Wait-EmulatorHealthy emulator-5554'
            'Compare-OwnerData emulator-5554 during=the cold boot'
        )
        Should -Invoke Compare-OwnerData -Times 1 -Exactly -ParameterFilter { $Before -eq $state }
    }

    It 'starts the emulator again with the GPU mode that it was asked for, and refuses an unknown mode before it reads or closes anything' {
        Invoke-KestrelColdBoot -Serial emulator-5554 -Gpu host

        @($steps) | Should -Contain 'Restart-KestrelEmulator emulator-5554 window=False gpu=host'

        $steps.Clear()
        { Invoke-KestrelColdBoot -Serial emulator-5554 -Gpu angle } |
            Should -Throw -ExpectedMessage "'angle' is not a GPU mode of the test AVDs; use one of: swiftshader, host."
        @($steps) | Should -BeNullOrEmpty
    }

    It 'refuses every device other than a test AVD before it reads or closes anything' {
        Mock Get-AcceptedTestAvd { $null }

        { Invoke-KestrelColdBoot -Serial R58N66RVD7Z } | Should -Throw -ExpectedMessage 'Refusing to cold-boot R58N66RVD7Z: only the test AVDs are cold-booted.'

        @($steps) | Should -BeExactly @('Assert-TestDevice R58N66RVD7Z needs=clean benchmark')
    }

    It 'does not close the emulator when the owner''s data cannot be read before the boot' {
        Mock Get-OwnerDataState { throw [System.IO.InvalidDataException]::new('Not an answer of provider-standin: ''x''. Install the current debug build with scripts\install.ps1.') }

        { Invoke-KestrelColdBoot -Serial emulator-5554 } | Should -Throw -ExpectedMessage 'Not an answer of provider-standin*'

        Should -Invoke Restart-KestrelEmulator -Times 0 -Exactly
    }

    It 'throws with the reason when the emulator does not come back, and compares nothing' {
        Mock Restart-KestrelEmulator { 'kestrel-api37 started again as ''emulator-5556'', not as emulator-5554' }

        { Invoke-KestrelColdBoot -Serial emulator-5554 } |
            Should -Throw -ExpectedMessage 'The cold boot of kestrel-api37 failed: kestrel-api37 started again as ''emulator-5556'', not as emulator-5554.'

        Should -Invoke Compare-OwnerData -Times 0 -Exactly
    }

    It 'throws with each change when the owner''s data changed during the boot' {
        Mock Compare-OwnerData { 'The number of Google accounts on emulator-5554 changed during the cold boot: 1 before, 0 now.' }

        { Invoke-KestrelColdBoot -Serial emulator-5554 } |
            Should -Throw -ExpectedMessage 'The number of Google accounts on emulator-5554 changed during the cold boot: 1 before, 0 now.'

        Should -Invoke Wait-EmulatorHealthy -Times 1 -Exactly
    }

    It 'refuses to boot when Kestrel''s profiles cannot be read before it, because the check after it could not tell the owner''s profile from another' {
        Mock Get-OwnerDataState { $steps.Add("Get-OwnerDataState $Serial"); [pscustomobject]@{ GoogleAccounts = 1; Profiles = $null; ProfilesUnread = 'scripts\hook.ps1 provider-standin did not end within 60 s' } }

        { Invoke-KestrelColdBoot -Serial emulator-5554 } | Should -Throw -ExpectedMessage ("Refusing to cold-boot emulator-5554: Kestrel's profiles could not be read before the boot " +
            '(scripts\hook.ps1 provider-standin did not end within 60 s), so the boot could not check that the default profile keeps its ID and its credential (AGENTS.md).*')

        @($steps) | Should -BeExactly @('Assert-TestDevice emulator-5554 needs=clean benchmark', 'Get-OwnerDataState emulator-5554')
    }

    It 'cold-boots a clean AVD with the check that it holds no Google account and no Copilot profile before and after the boot, and compares no owner''s data' {
        Mock Get-AcceptedTestAvd { Get-TestAvd -Name 'kestrel-api37b' }
        Mock Get-KestrelPackageNames { @('dev.kestrel') }
        Mock Get-OwnerDataState { $steps.Add("Get-OwnerDataState $Serial"); [pscustomobject]@{ GoogleAccounts = 0; Profiles = [pscustomobject]@{ Profile = 'none'; Copilot = 0; Id = 'none'; Credential = 'none' }; ProfilesUnread = $null } }

        Invoke-KestrelColdBoot -Serial emulator-5560

        @($steps) | Should -BeExactly @(
            'Assert-TestDevice emulator-5560 needs=clean benchmark'
            'Get-OwnerDataState emulator-5560'
            'Restart-KestrelEmulator emulator-5560 window=False gpu=swiftshader'
            'Wait-EmulatorHealthy emulator-5560'
            'Get-OwnerDataState emulator-5560'
        )
        Should -Invoke Compare-OwnerData -Times 0 -Exactly
    }

    It 'refuses to cold-boot a clean AVD that holds a Google account, and fails the boot when one came during it' {
        Mock Get-AcceptedTestAvd { Get-TestAvd -Name 'kestrel-api37b' }
        Mock Get-KestrelPackageNames { @() }
        Mock Get-OwnerDataState { [pscustomobject]@{ GoogleAccounts = 1; Profiles = $null; ProfilesUnread = 'Kestrel is not installed' } }

        { Invoke-KestrelColdBoot -Serial emulator-5560 } | Should -Throw -ExpectedMessage ('kestrel-api37b on emulator-5560 is a clean AVD, which never holds a Google account or a Copilot profile, ' +
            'but before the run: emulator-5560 has 1 Google accounts.*')
        Should -Invoke Restart-KestrelEmulator -Times 0 -Exactly

        $reads = [System.Collections.Generic.Queue[int]]::new([int[]]@(0, 1))
        Mock Get-OwnerDataState { [pscustomobject]@{ GoogleAccounts = $reads.Dequeue(); Profiles = $null; ProfilesUnread = 'Kestrel is not installed' } }

        { Invoke-KestrelColdBoot -Serial emulator-5560 } | Should -Throw -ExpectedMessage '*but after the cold boot: emulator-5560 has 1 Google accounts.*'
        Should -Invoke Wait-EmulatorHealthy -Times 1 -Exactly
    }

    It 'cold-boots the benchmark AVD kestrel-aw with its guard before and after the boot: no Google account, and the profile unchanged' {
        Mock Get-AcceptedTestAvd { Get-TestAvd -Name 'kestrel-aw' }
        $reads = [System.Collections.Generic.Queue[string]]::new([string[]]@('profile-1', 'profile-1'))
        Mock Get-BenchmarkAvdState {
            $steps.Add("Get-BenchmarkAvdState $Serial")
            [pscustomobject]@{ GoogleAccounts = 0; Profiles = [pscustomobject]@{ Profile = 'copilot'; Copilot = 1; Id = $reads.Dequeue(); Credential = 'present' }; ProfilesUnread = $null; KestrelInstalled = $true }
        }

        Invoke-KestrelColdBoot -Serial emulator-5570

        @($steps) | Should -BeExactly @(
            'Assert-TestDevice emulator-5570 needs=clean benchmark'
            'Get-BenchmarkAvdState emulator-5570'
            'Restart-KestrelEmulator emulator-5570 window=False gpu=swiftshader'
            'Wait-EmulatorHealthy emulator-5570'
            'Get-BenchmarkAvdState emulator-5570'
        )

        $reads = [System.Collections.Generic.Queue[string]]::new([string[]]@('profile-1', 'profile-2'))
        { Invoke-KestrelColdBoot -Serial emulator-5570 } | Should -Throw -ExpectedMessage '*was replaced during the cold boot: profile-1 before, profile-2 now.*'
    }
}

Describe 'Enable-KestrelForEval' {
    BeforeEach {
        # A clock that only the pauses move. Kestrel answers voice-state with the modes in $modes, one per read, and with
        # the last one for every read after it.
        $clock = [pscustomobject]@{ Now = [datetime]::new(2026, 12, 10, 20, 0, 0) }
        $start = $clock.Now
        Mock Get-Date { $clock.Now }
        Mock Start-Sleep { $clock.Now = $clock.Now.AddSeconds($Seconds) }
        Mock Enable-KestrelAccessibilityService { $true }
        $modes = [System.Collections.Generic.Queue[string]]::new()
        Mock Invoke-KestrelHook {
            $mode = if ($modes.Count -gt 1) { $modes.Dequeue() } else { $modes.Peek() }
            "mode=$mode work=idle speaking=false session=ready clips=off"
        } -ParameterFilter { $Command -eq 'voice-state' }
        Mock Invoke-KestrelHook { 'sent' } -ParameterFilter { $Command -eq 'voice' }
    }

    It 'turns the service on, and sends no command to a Kestrel that listens already, which a toggle would pause' {
        $modes.Enqueue('listening')

        Enable-KestrelForEval -Serial emulator-5554 | Should -BeExactly $true

        Should -Invoke Enable-KestrelAccessibilityService -Times 1 -Exactly -ParameterFilter { $Serial -eq 'emulator-5554' }
        Should -Invoke Invoke-KestrelHook -Times 0 -Exactly -ParameterFilter { $Command -eq 'voice' }
    }

    It 'starts a Kestrel that is off with one toggle, and waits until it listens' {
        'off', 'off', 'off', 'listening' | ForEach-Object { $modes.Enqueue($_) }

        Enable-KestrelForEval -Serial emulator-5554 | Should -BeExactly $true

        Should -Invoke Invoke-KestrelHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'voice' }
        Should -Invoke Invoke-KestrelHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'voice' -and "$Arguments" -eq '-Send toggle' -and $Serial -eq 'emulator-5554' }
        Should -Invoke Invoke-KestrelHook -Times 4 -Exactly -ParameterFilter { $Command -eq 'voice-state' }
    }

    It 'resumes a paused Kestrel instead of toggling it' {
        'paused', 'listening' | ForEach-Object { $modes.Enqueue($_) }

        Enable-KestrelForEval -Serial emulator-5554 | Should -BeExactly $true

        Should -Invoke Invoke-KestrelHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'voice' }
        Should -Invoke Invoke-KestrelHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'voice' -and "$Arguments" -eq '-Send resume' }
    }

    It 'returns $false, and neither reads nor starts listening, when the service does not come on' {
        Mock Enable-KestrelAccessibilityService { $false }
        $modes.Enqueue('off')

        Enable-KestrelForEval -Serial emulator-5554 | Should -BeExactly $false

        Should -Invoke Invoke-KestrelHook -Times 0 -Exactly
    }

    It 'returns $false with a warning after its time limit, and sends one toggle only' {
        $modes.Enqueue('off')

        $output = Enable-KestrelForEval -Serial emulator-5554 -TimeoutSeconds 60 3>&1

        $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
        @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })[0].Message |
            Should -BeExactly 'Kestrel did not start listening on emulator-5554 within 60 s (mode=off).'
        Should -Invoke Invoke-KestrelHook -Times 1 -Exactly -ParameterFilter { $Command -eq 'voice' }
        ($clock.Now - $start).TotalSeconds | Should -BeLessOrEqual 63
    }
}

Describe 'Use-KestrelForEval' {
    BeforeEach {
        # What happened, in its order: the settings saved, Kestrel enabled, the block, the settings put back, listening off.
        $steps = [System.Collections.Generic.List[string]]::new()
        $saved = [ordered]@{ enabled_accessibility_services = 'com.example/.Service' }
        Mock Get-AccessibilitySettings { $steps.Add("save $Serial"); $saved }
        Mock Enable-KestrelForEval { $steps.Add("enable $Serial $TimeoutSeconds"); $true }
        Mock Restore-AccessibilitySettings { $steps.Add("restore $Serial $($Saved['enabled_accessibility_services'])"); $true }
        Mock Invoke-KestrelHook { $steps.Add("voice $Arguments"); 'sent' } -ParameterFilter { $Command -eq 'voice' }
    }

    It 'saves the settings, enables Kestrel, runs the block with its output, then puts the settings back and turns listening off' {
        Use-KestrelForEval -Serial emulator-5554 { $steps.Add('block'); 'the series ran' } | Should -BeExactly 'the series ran'

        $steps | Should -Be @('save emulator-5554', 'enable emulator-5554 60', 'block', 'restore emulator-5554 com.example/.Service', 'voice -Send off')
    }

    It 'puts the settings back and turns listening off when the block throws, and lets its error through' {
        { Use-KestrelForEval -Serial emulator-5554 { $steps.Add('block'); throw 'the series failed' } } | Should -Throw 'the series failed'

        $steps | Should -Be @('save emulator-5554', 'enable emulator-5554 60', 'block', 'restore emulator-5554 com.example/.Service', 'voice -Send off')
    }

    It 'runs no block when Kestrel is not ready, and still puts the settings back and turns listening off' {
        Mock Enable-KestrelForEval { $steps.Add('enable'); $false }

        { Use-KestrelForEval -Serial emulator-5554 { $steps.Add('block') } } | Should -Throw '*not ready for the evaluation on emulator-5554*'

        $steps | Should -Be @('save emulator-5554', 'enable', 'restore emulator-5554 com.example/.Service', 'voice -Send off')
    }

    It 'warns when the settings are not all back or listening does not turn off, and keeps the block''s own output' {
        Mock Restore-AccessibilitySettings { $false }
        Mock Invoke-KestrelHook { throw 'Kestrel did not answer' } -ParameterFilter { $Command -eq 'voice' }

        $output = Use-KestrelForEval -Serial emulator-5554 { 'done' } 3>&1

        $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly 'done'
        @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] }).Count | Should -Be 2
    }

    It 'still turns listening off and keeps the block''s own error when putting the settings back throws' {
        Mock Restore-AccessibilitySettings { $steps.Add('restore'); throw 'adb is gone' }

        { Use-KestrelForEval -Serial emulator-5554 { $steps.Add('block'); throw 'the series failed' } 3>$null } | Should -Throw 'the series failed'

        $steps | Should -Be @('save emulator-5554', 'enable emulator-5554 60', 'block', 'restore', 'voice -Send off')
    }
}

Describe 'Wait-EmulatorHealthy' {
    BeforeEach {
        # A clock that only the pauses and the readings move: a reading takes 10 s, as on the device.
        $clock = [pscustomobject]@{ Now = [datetime]::new(2026, 11, 27, 18, 0, 0) }
        $start = $clock.Now
        Mock Get-Date { $clock.Now }
        Mock Start-Sleep { $clock.Now = $clock.Now.AddSeconds($Seconds) }
        $degraded = [pscustomobject]@{ Kind = 'Degraded'; Text = 'kestrel-api37 has degraded: the sensors HAL (android.hardware.sensors-service.multihal or android.hardware.sensors@2.1-service.multihal) used 47.5 % of one CPU over 10.0 s, above the limit of 30 %' }
        $busy = [pscustomobject]@{ Kind = 'Busy'; Text = 'kestrel-api37 is busy: Android used 1.20 of its 4 CPUs (30.0 %) over 10.0 s, above the limit of 1 CPU' }
        Mock Write-Host {}
    }

    It 'reads the health until it passes, with a pause of 30 s before each reading after the first, whatever the problem' {
        $answers = [System.Collections.Generic.Queue[object]]::new([object[]]@($busy, $degraded, $null))
        Mock Get-EmulatorHealthProblem { $clock.Now = $clock.Now.AddSeconds(10); $answers.Dequeue() }

        { Wait-EmulatorHealthy -Serial emulator-5554 } | Should -Not -Throw

        Should -Invoke Get-EmulatorHealthProblem -Times 3 -Exactly -ParameterFilter { $Serial -eq 'emulator-5554' }
        Should -Invoke Start-Sleep -Times 2 -Exactly -ParameterFilter { $Seconds -eq 30 }
    }

    It 'throws with the last problem when the emulator has not passed, and starts no reading that could end after 5 minutes' {
        Mock Get-EmulatorHealthProblem { $clock.Now = $clock.Now.AddSeconds(10); $busy }

        { Wait-EmulatorHealthy -Serial emulator-5554 } | Should -Throw -ExpectedMessage ("kestrel-api37 (emulator-5554) was cold-booted, but it did not pass the gates' health check within 5 minutes: " +
            "$($busy.Text). Look for what loads the emulator *")

        # Readings end at 10, 50, ... 290 s; after the eighth, a pause and a reading (30 s + 15 s) could end after 300 s.
        Should -Invoke Get-EmulatorHealthProblem -Times 8 -Exactly
        Should -Invoke Start-Sleep -Times 7 -Exactly
        ($clock.Now - $start).TotalSeconds | Should -BeLessOrEqual 300
    }
}
