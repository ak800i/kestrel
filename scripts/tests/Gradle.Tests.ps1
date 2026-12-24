# Tests of scripts\gradle.ps1. The script runs in a shell of its own from a copy of the scripts folder in the test drive,
# next to a fake gradlew.bat that writes down its arguments, ANDROID_SERIAL and its working folder, so the tests need no
# build and no device. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

Describe 'gradle.ps1' {
    BeforeAll {
        $root = Join-Path $TestDrive 'repository'
        New-Item -ItemType Directory -Path (Join-Path $root 'scripts\lib') | Out-Null
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\gradle.ps1') -Destination (Join-Path $root 'scripts')
        . "$PSScriptRoot\ScriptLibrary.ps1"
        Copy-ScriptLibrary -Root $root -Library 'Repository.ps1', 'DeviceGuard.ps1', 'Session.ps1'
        git -C $root init -q
        . "$PSScriptRoot/../lib/Host.ps1"
        # This computer for the memory guard (Wait-GradleMemory), from the files of Set-FakeHostRoom.
        Set-FakeHostRoom -Root $root
        $emulators = Join-Path $root 'fake-emulators.txt'
        $memory = Join-Path $root 'fake-memory.txt'
        $arguments = Join-Path $root 'gradlew-arguments.txt'
        $serial = Join-Path $root 'gradlew-serial.txt'
        $folder = Join-Path $root 'gradlew-folder.txt'
        $fixture = Join-Path $root 'fake-gradlew.ps1'
        Set-Content -LiteralPath $fixture -Value @(
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-arguments.txt''), ($args -join '' ''))'
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-serial.txt''), "$env:ANDROID_SERIAL")'
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-folder.txt''), (Get-Location).ProviderPath)'
            'exit 0'
        )
        New-TestScriptLauncher -Path (Join-Path $root (Get-HostProgramName 'gradlew' '.bat')) -Script $fixture
        $shell = (Get-Process -Id $PID).Path
        # Runs gradle.ps1 as a script of its own and prints the message of a refusal on one line, which the shells would
        # wrap at the console's width when they show the error.
        $runner = Join-Path $root 'run-gradle.ps1'
        Set-Content -LiteralPath $runner -Value @(
            'try { & "$PSScriptRoot\scripts\gradle.ps1" @args } catch { "refused: $($_.Exception.Message)"; exit 1 }'
            'exit $LASTEXITCODE'
        )
        # Use-KestrelToolchain needs an Android SDK folder, which the fake Gradle does not use.
        $saved = @{}
        foreach ($name in 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'ANDROID_AVD_HOME', 'ANDROID_SERIAL', 'KESTREL_LOCK_TIMEOUT_SECONDS') { $saved[$name] = [Environment]::GetEnvironmentVariable($name) }
        $env:KESTREL_LOCK_TIMEOUT_SECONDS = '1'
        $env:ANDROID_HOME = $TestDrive
        $env:ANDROID_SDK_ROOT = $null

        # Runs the copy of gradle.ps1 with the arguments and with ANDROID_SERIAL set to -Serial, or unset, and returns its
        # exit code and output.
        function Invoke-Gradle([string[]]$Arguments, [string]$Serial) {
            $env:ANDROID_SERIAL = $Serial
            $output = @(& $shell -NoProfile -ExecutionPolicy Bypass -File $runner @Arguments 2>&1 | ForEach-Object { "$_" })
            [pscustomobject]@{ Code = $LASTEXITCODE; Output = $output -join "`n" }
        }
    }

    BeforeEach {
        Remove-Item -LiteralPath $arguments, $serial, $folder, $emulators, $memory -ErrorAction SilentlyContinue
    }

    It 'times out without running a build when another job keeps the lock' {
        $busy = Join-Path $root '.superpowers\sdd\gradle.lock'
        New-Item -ItemType File -Path $busy -Force -Value 'another, since yesterday' | Out-Null
        try {
            (Invoke-Gradle -Arguments @('check')).Output | Should -Match 'timed out.*another'
            $arguments | Should -Not -Exist
        } finally { Remove-Item -LiteralPath $busy }
    }

    # Plan 9C, 2026-12-22: one job's --stop, which took no lock, ended the Gradle daemon of another job's build in the
    # middle. A stop waits for the build jobs' lock as a build does.
    It 'stops Gradle only once no other job keeps the lock, and never stops another job''s build' {
        $busy = Join-Path $root '.superpowers\sdd\gradle.lock'
        New-Item -ItemType File -Path $busy -Force -Value 'another, since yesterday' | Out-Null
        try {
            (Invoke-Gradle -Arguments @('--stop')).Output | Should -Match 'timed out.*another'
            $arguments | Should -Not -Exist
            Get-Content -LiteralPath $busy | Should -Be 'another, since yesterday'
        } finally { Remove-Item -LiteralPath $busy }

        (Invoke-Gradle -Arguments @('--stop')).Code | Should -Be 0
        (Get-Content -LiteralPath $arguments) | Should -BeExactly '--console=plain --stop'
    }

    It 'refuses a build beside two emulators when this computer has no room for it, and does not start Gradle' {
        Set-Content -LiteralPath $emulators -Value 'kestrel-api37', 'kestrel-api37b'
        Set-Content -LiteralPath $memory -Value '8000', '9000'

        $run = Invoke-Gradle -Arguments @('check') -Serial ''

        $run.Code | Should -Be 1
        $run.Output | Should -BeLike ('refused: Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: after 0 minutes, the commit headroom is 9000 MB, ' +
            'and a Gradle run beside two emulators needs 10240 MB. Measured: 8000 MB of memory available, 9000 MB of commit headroom (limit 73000 MB), ' +
            'with 0 MB of memory and 0 MB of commit of 0 resident daemons that the run reuses.*')
        $arguments | Should -Not -Exist
    }

    # The owner's decision of 2026-12-24: Windows pages the memory, so little available memory alone does not hold a build.
    It 'starts a build beside two emulators when this computer has commit headroom for it, with little memory available, and a call without a task at once' {
        Set-Content -LiteralPath $emulators -Value 'kestrel-api37', 'kestrel-api37b'
        Set-Content -LiteralPath $memory -Value '1659', '19347'

        $run = Invoke-Gradle -Arguments @('check') -Serial ''

        $run.Code | Should -Be 0
        (Get-Content -LiteralPath $arguments) | Should -BeExactly '--console=plain check'

        Set-Content -LiteralPath $memory -Value '1659', '19347'
        $run = Invoke-Gradle -Arguments @('--stop') -Serial ''

        $run.Code | Should -Be 0
        (Get-Content -LiteralPath $arguments) | Should -BeExactly '--console=plain --stop'
    }

    AfterAll {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }

    It 'refuses <_>, with or without ANDROID_SERIAL, and does not start Gradle' -ForEach @(
        ':app:connectedDebugAndroidTest', 'connectedCheck', ':app:installDebug', 'uninstallAll', 'deviceCheck', 'cDAT', 'iD'
    ) {
        foreach ($deviceSerial in '', 'emulator-5554') {
            $run = Invoke-Gradle -Arguments @('check', $_) -Serial $deviceSerial

            $run.Code | Should -Be 1
            $run.Output | Should -BeExactly ("refused: Refusing the Gradle task '$_', which can install, uninstall or run tests on a device. Run device " +
                'tests with scripts\connected-test.ps1 and install with scripts\install.ps1.')
            $arguments | Should -Not -Exist
        }
    }

    It 'refuses Gradle''s --serial option' {
        $run = Invoke-Gradle -Arguments @('check', '--serial=emulator-5554') -Serial ''

        $run.Code | Should -Be 1
        $run.Output | Should -BeExactly "refused: Refusing the Gradle argument '--serial=emulator-5554'. gradle.ps1 reaches no device."
        $arguments | Should -Not -Exist
    }

    # CI's build job, 2026-12-12: the workflows called gradle.ps1 with --console=plain, which it passes itself, and Gradle
    # refused the build with "Multiple arguments were provided for command-line option '--console'" before any compiling.
    It 'refuses a console option of the caller, <Name>, because it sets Gradle''s console mode itself, and does not start Gradle' -ForEach @(
        @{ Name = 'the one that it passes itself'; Given = @('check', '--console=plain'); Refused = '--console=plain' }
        @{ Name = 'another mode'; Given = @('--console=rich', 'check'); Refused = '--console=rich' }
        @{ Name = 'with its value after it'; Given = @('check', '--console', 'plain'); Refused = '--console' }
        @{ Name = 'one that a call without a task carries'; Given = @('--console=plain', '--stop'); Refused = '--console=plain' }
    ) {
        $run = Invoke-Gradle -Arguments $Given -Serial ''

        $run.Code | Should -Be 1
        $run.Output | Should -BeExactly ("refused: Refusing the Gradle argument '$Refused'. The scripts set Gradle's console mode themselves, and " +
            'Gradle refuses a second --console option, even an identical one. Leave it out.')
        $arguments | Should -Not -Exist
    }

    It 'refuses a device task after the value of an option: <_>' -ForEach @(
        , @(':app:testDebugUnitTest', '--tests', 'dev.kestrel.app.X', 'installDebug')
        , @('--warning-mode', 'all', 'installDebug')
    ) {
        $run = Invoke-Gradle -Arguments $_ -Serial ''

        $run.Code | Should -Be 1
        $run.Output | Should -BeExactly ("refused: Refusing the Gradle task 'installDebug', which can install, uninstall or run tests on a device. " +
            'Run device tests with scripts\connected-test.ps1 and install with scripts\install.ps1.')
        $arguments | Should -Not -Exist
    }

    It 'passes a build to Gradle, with an ANDROID_SERIAL that names no device' {
        $run = Invoke-Gradle -Arguments @('check', 'kestrelAudit', ':tools:eval:installDist', '--stop') -Serial 'emulator-5554'

        $run.Code | Should -Be 0
        $run.Output | Should -BeNullOrEmpty
        (Get-Content -LiteralPath $arguments) | Should -BeExactly '--console=plain check kestrelAudit :tools:eval:installDist --stop'
        (Get-Content -LiteralPath $serial) | Should -BeExactly 'kestrel-no-device'
    }

    It 'builds the repository that it belongs to when it runs from another folder' {
        $elsewhere = Join-Path $TestDrive 'elsewhere'
        New-Item -ItemType Directory -Path $elsewhere -Force | Out-Null
        Push-Location -LiteralPath $elsewhere
        try {
            $run = Invoke-Gradle -Arguments @('check') -Serial ''
        } finally {
            Pop-Location
        }

        $run.Code | Should -Be 0
        (Get-Content -LiteralPath $folder) | Should -BeExactly $root
        (Get-Content -LiteralPath $arguments) | Should -BeExactly '--console=plain check'
    }

    It 'passes a build whose option values or excluded tasks look like device tasks: <_>' -ForEach @(
        , @(':app:testDebugUnitTest', '--tests', 'dev.kestrel.app.X')
        , @(':app:testDebugUnitTest', '--tests=dev.kestrel.app.X')
        , @('check', '-x', 'connectedCheck')
        # The foundation plan's update of the wrapper (plan 1A), whose checksum starts like 'device'.
        , @('wrapper', '--gradle-version', '9.9.1', '--distribution-type', 'bin', '--gradle-distribution-sha256-sum', 'd8a18a7a841dd5df825d35a685fad6f2d7f12ac0c280e57b67c27b4a520ba228')
        , @('help', '--task', 'connectedCheck')
    ) {
        $run = Invoke-Gradle -Arguments $_ -Serial ''

        $run.Code | Should -Be 0
        $run.Output | Should -BeNullOrEmpty
        (Get-Content -LiteralPath $arguments) | Should -BeExactly "--console=plain $($_ -join ' ')"
    }
}
