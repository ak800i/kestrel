# Tests of the helpers in scripts\lib\Kestrel.ps1. The settings helpers run with the fake adb (fake-adb.cs) instead of a
# device. The fake adb runs in a process of its own, as adb does, so its error lines reach the helpers as a native
# program's error output, which Windows PowerShell 5.1 and PowerShell 7 handle differently. scripts\test-scripts.ps1 runs
# these tests in both shells.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSAvoidUsingInvokeExpression', '',
    Justification = 'A test runs the command that a warning asks the owner to paste.')]
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeDiscovery {
    . "$PSScriptRoot/WindowsNative.ps1"
    $WindowsWmi = Get-WindowsNativeSkip -Reason Wmi
}

Describe 'The settings helpers' {
    BeforeAll {
        # The scripts run with 'Stop', under which Windows PowerShell 5.1 stops at adb's first error line unless the
        # helpers protect themselves, so the tests run with it too.
        $ErrorActionPreference = 'Stop'
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        . "$PSScriptRoot\FakeProgram.ps1"
        $fakeAdb = New-FakeProgram -Name fake-adb -Folder $TestDrive
        Mock Get-Adb { $fakeAdb }
        # A clock that only the pauses move, so that a wait's time-out passes without real time.
        $clock = [pscustomobject]@{ Now = [datetime]::new(2026, 11, 28, 18, 0, 0) }
        Mock Get-Date { $clock.Now }
        Mock Start-Sleep { $clock.Now = $clock.Now.AddSeconds($Seconds).AddMilliseconds($Milliseconds) }

        # Gives the fake device these secure settings and makes its next commands fail as often as -Failures says. It is
        # kestrel-api37 unless -Avd and -Model say otherwise. With -KeepsTiles, its SystemUI keeps the list of Quick
        # Settings tiles itself, as on Android 17 (observed). -Accessibility gives its accessibility manager the
        # components that it has bound, is binding, holds as crashed, never binds and that request the accessibility
        # button, and -Sdk its API level (fake-adb.cs).
        function Set-FakeDevice([System.Collections.IDictionary]$Settings = @{}, [int]$Failures = 0, [string]$Avd = 'kestrel-api37',
            [string]$Model = 'sdk_gphone64_x86_64', [switch]$KeepsTiles, [System.Collections.IDictionary]$Accessibility = @{}, [int]$Sdk = 37) {
            $state = [ordered]@{
                avd = $Avd; model = $Model; sdk = $Sdk; settings = $Settings; keepsTiles = [bool]$KeepsTiles; failures = $Failures; calls = @(); refused = @()
                accessibility = $Accessibility
            }
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))
        }

        # Returns the fake device's settings, its remaining failures, and the settings commands that it ran and refused.
        function Get-FakeDevice {
            [IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json
        }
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

    Context 'Get-SecureSetting' {
        It 'returns null for an unset setting' {
            Get-SecureSetting -Serial emulator-5554 -Name x | Should -BeExactly 'null'
        }

        It 'returns an empty string, not null, for an empty value' {
            Set-FakeDevice -Settings @{ x = '' }
            $value = Get-SecureSetting -Serial emulator-5554 -Name x
            $value | Should -BeOfType [string]
            $value | Should -BeExactly ''
        }

        It 'throws the device''s complaint after 3 failed tries' {
            Set-FakeDevice -Settings @{ x = 'value' } -Failures 10
            $thrown = { Get-SecureSetting -Serial emulator-5554 -Name x } | Should -Throw -PassThru
            $thrown.Exception.Message | Should -BeExactly "Could not run 'settings get secure x' on emulator-5554: Bad arguments"
            (Get-FakeDevice).calls | Should -BeExactly (@('settings get secure x && echo && echo kestrel-end') * 3)
        }

        It 'returns the value when only the first 2 tries fail' {
            Set-FakeDevice -Settings @{ x = 'value' } -Failures 2
            Get-SecureSetting -Serial emulator-5554 -Name x | Should -BeExactly 'value'
            (Get-FakeDevice).calls | Should -HaveCount 3
        }

        It 'keeps the last line of an answer that ends without a line break, as One UI''s dumpsys accessibility does' {
            Invoke-SettingsCommand -Serial emulator-5554 -Command 'printf %s last-line' | Should -BeExactly @('last-line')
            (Get-FakeDevice).calls | Should -BeExactly @('printf %s last-line && echo && echo kestrel-end')
        }

        It 'names adb''s complaint when the device is missing' {
            # Assert-TestDevice accepted the device, which then went away.
            $KestrelTestDevices['missing'] = @{ Property = 'ro.boot.qemu.avd_name'; Pattern = 'kestrel-api37' }
            $thrown = { Get-SecureSetting -Serial missing -Name x } | Should -Throw -PassThru
            $thrown.Exception.Message | Should -BeExactly "Could not run 'settings get secure x' on missing: adb.exe: device 'missing' not found"
        }
    }

    Context 'The device check' {
        It 'stops with a clear reason, instead of waiting without a limit, when the device''s shell does not answer, as a frozen emulator''s' {
            $state = [ordered]@{ avd = 'kestrel-api37'; model = 'sdk_gphone64_x86_64'; frozen = $true; calls = @(); refused = @() }
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -InputObject $state))
            $TestDeviceAnswerSeconds = 1
            $KestrelTestDevices.Clear()
            $watch = [Diagnostics.Stopwatch]::StartNew()

            $thrown = { Assert-TestDevice -Serial emulator-5554 } | Should -Throw -PassThru

            $watch.Elapsed.TotalSeconds | Should -BeLessThan 30
            $thrown.Exception.Message | Should -BeLike ("Device emulator-5554 did not answer 'adb shell' within 1 s, 3 times, so it may have frozen. If the emulator does not answer 'adb shell', the controller closes it itself: *")
            $KestrelTestDevices.ContainsKey('emulator-5554') | Should -BeFalse
        }
        It 'runs commands only on the device that Assert-TestDevice accepted: <Name>' -ForEach @(
            @{ Name = 'kestrel-api37'; Avd = 'kestrel-api37'; Model = 'sdk_gphone64_x86_64'; Daily = $false; OtherAvd = 'zoran'; OtherModel = 'sdk_gphone64_x86_64' }
            @{ Name = 'the Galaxy A71'; Avd = ''; Model = 'SM-A715F'; Daily = $false; OtherAvd = ''; OtherModel = 'SM-S916B' }
            @{ Name = 'the Galaxy S23+ with -AllowDailyPhone'; Avd = ''; Model = 'SM-S916B'; Daily = $true; OtherAvd = ''; OtherModel = 'SM-A715F' }
        ) {
            Set-FakeDevice -Settings @{ x = 'old' } -Avd $Avd -Model $Model
            $serial = if ($Model -eq 'SM-A715F') { 'R58N66RVD7Z' } else { 'emulator-5554' }
            Assert-TestDevice -Serial $serial -AllowDailyPhone:$Daily
            Get-SecureSetting -Serial $serial -Name x | Should -BeExactly 'old'

            # Another device took the serial after the check.
            Set-FakeDevice -Settings @{ x = 'old' } -Avd $OtherAvd -Model $OtherModel
            $thrown = { Invoke-SettingsCommand -Serial $serial -Command 'settings delete secure x || true' } | Should -Throw -PassThru

            $thrown.Exception.Message | Should -BeExactly ("Refusing to run 'settings delete secure x || true' on ${serial}: it is no " +
                'longer the test device that Assert-TestDevice accepted.')
            $device = Get-FakeDevice
            $device.settings.x | Should -BeExactly 'old'
            $device.calls | Should -BeNullOrEmpty
            # Once: a refusal is not tried again.
            $device.refused | Should -BeExactly @('settings delete secure x || true && echo && echo kestrel-end')
        }

        It 'throws and sends nothing when Assert-TestDevice has not accepted the serial' {
            $KestrelTestDevices.Clear()

            { Get-SecureSetting -Serial emulator-5554 -Name x } | Should -Throw -ExpectedMessage 'Run Assert-TestDevice -Serial emulator-5554 before a command on that device.'

            $device = Get-FakeDevice
            $device.calls | Should -BeNullOrEmpty
            $device.refused | Should -BeNullOrEmpty
        }

        It 'accepts the clean AVD kestrel-api37b only for a run that needs no owner''s data, and refuses it at once for one that does' {
            Set-FakeDevice -Avd 'kestrel-api37b'
            $KestrelTestDevices.Clear()

            Assert-TestDevice -Serial emulator-5560 -Needs clean
            (Get-AcceptedTestAvd -Serial emulator-5560).Name | Should -BeExactly 'kestrel-api37b'
            Test-KestrelEmulatorDevice -Serial emulator-5560 | Should -BeTrue
            Test-OwnerAvdDevice -Serial emulator-5560 | Should -BeFalse

            $thrown = { Assert-TestDevice -Serial emulator-5560 } | Should -Throw -PassThru
            $thrown.Exception.Message | Should -BeExactly ("Refusing to use emulator-5560 (kestrel-api37b): this run needs the owner's AVD kestrel-api37, which holds his " +
                "Google account and Kestrel's Copilot profile, and kestrel-api37b is a clean AVD, which never holds them (docs\testing.md, the test AVDs).")
            $KestrelTestDevices.ContainsKey('emulator-5560') | Should -BeFalse
            # Once: a refusal by the AVD's role is not tried again.
            Should -Invoke Start-Sleep -Times 0 -Exactly
        }

        It 'accepts the owner''s AVD for both needs, and refuses zoran and the disposable kestrel-release-test for both' {
            Assert-TestDevice -Serial emulator-5554 -Needs clean
            Test-OwnerAvdDevice -Serial emulator-5554 | Should -BeTrue

            foreach ($avd in 'zoran', 'kestrel-release-test') {
                Set-FakeDevice -Avd $avd
                foreach ($needs in 'owner', 'clean') {
                    { Assert-TestDevice -Serial emulator-5554 -Needs $needs } | Should -Throw -ExpectedMessage "Refusing to use emulator-5554 (model 'sdk_gphone64_x86_64', AVD '$avd'). This run uses only the test AVDs *"
                }
            }
        }

        It 'accepts the benchmark AVD kestrel-aw only for a benchmark run, refuses it at once for an owner''s or a clean run, and refuses the other AVDs for a benchmark run' {
            Set-FakeDevice -Avd 'kestrel-aw' -Sdk 33
            $KestrelTestDevices.Clear()

            Assert-TestDevice -Serial emulator-5570 -Needs benchmark
            (Get-AcceptedTestAvd -Serial emulator-5570).Name | Should -BeExactly 'kestrel-aw'
            Test-BenchmarkAvdDevice -Serial emulator-5570 | Should -BeTrue
            Test-OwnerAvdDevice -Serial emulator-5570 | Should -BeFalse

            foreach ($needs in 'owner', 'clean') {
                $thrown = { Assert-TestDevice -Serial emulator-5570 -Needs $needs } | Should -Throw -PassThru
                $thrown.Exception.Message | Should -BeExactly 'Refusing to use emulator-5570 (kestrel-aw): kestrel-aw runs only AndroidWorld (docs\testing.md, the test AVDs).'
                $KestrelTestDevices.ContainsKey('emulator-5570') | Should -BeFalse
            }
            Should -Invoke Start-Sleep -Times 0 -Exactly

            foreach ($avd in 'kestrel-api37', 'kestrel-api37b') {
                Set-FakeDevice -Avd $avd
                $thrown = { Assert-TestDevice -Serial emulator-5554 -Needs benchmark } | Should -Throw -PassThru
                $thrown.Exception.Message | Should -BeExactly "Refusing to use emulator-5554 ($avd): this run needs a benchmark AVD (kestrel-aw, kestrel-aw2, kestrel-aw3), which only AndroidWorld uses (docs\testing.md, the test AVDs)."
            }
        }

        It 'accepts an AVD that serves any of the needs that a script states' {
            Set-FakeDevice -Avd 'kestrel-aw' -Sdk 33
            $KestrelTestDevices.Clear()
            Assert-TestDevice -Serial emulator-5570 -Needs clean, benchmark
            (Get-AcceptedTestAvd -Serial emulator-5570).Name | Should -BeExactly 'kestrel-aw'
            Assert-SameTestDevice -Serial emulator-5570 -Avd (Get-AcceptedTestAvd -Serial emulator-5570) -Needs clean, benchmark

            Set-FakeDevice -Avd 'kestrel-api37b'
            Assert-TestDevice -Serial emulator-5560 -Needs clean, benchmark
            (Get-AcceptedTestAvd -Serial emulator-5560).Name | Should -BeExactly 'kestrel-api37b'
        }

        It 'checks after a long step that the serial still names the same test AVD' {
            $before = Get-AcceptedTestAvd -Serial emulator-5554
            Assert-SameTestDevice -Serial emulator-5554 -Avd $before -Needs clean

            Set-FakeDevice -Avd 'kestrel-api37b'
            { Assert-SameTestDevice -Serial emulator-5554 -Avd $before -Needs clean } | Should -Throw -ExpectedMessage 'emulator-5554 is kestrel-api37b now, not kestrel-api37 as before.'
            $KestrelTestDevices.ContainsKey('emulator-5554') | Should -BeFalse
        }
    }

    Context 'Set-SecureSetting' {
        It 'stores a value with a single quote and returns $true' {
            Set-FakeDevice -Settings @{ x = 'old' }
            Set-SecureSetting -Serial emulator-5554 -Name x -Value "it's" | Should -BeExactly $true
            (Get-FakeDevice).settings.x | Should -BeExactly "it's"
        }

        It 'deletes the setting for null and returns $true' {
            Set-FakeDevice -Settings @{ x = 'old' }
            Set-SecureSetting -Serial emulator-5554 -Name x -Value 'null' | Should -BeExactly $true
            (Get-FakeDevice).settings.PSObject.Properties.Name | Should -Not -Contain 'x'
        }

        It 'returns $false and warns with the reason and a command that stores the value when the device fails' {
            # The device fails all 3 tries of the put, and then answers again.
            Set-FakeDevice -Settings @{ x = 'old' } -Failures 3
            $output = Set-SecureSetting -Serial emulator-5554 -Name x -Value "it's" 3>&1
            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            $warnings = @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })
            $warnings | Should -HaveCount 1
            $message = $warnings[0].Message
            $message | Should -BeLike "Could not put back the setting x of emulator-5554 (Could not run 'settings put secure x 'it'\''s'' on emulator-5554: Bad arguments). Run: *"

            Invoke-Expression $message.Substring($message.IndexOf('Run: ') + 'Run: '.Length)
            (Get-FakeDevice).settings.x | Should -BeExactly "it's"
            (Get-FakeDevice).calls[-1] | Should -BeExactly "settings put secure x 'it'\''s'"
        }
    }

    Context 'Set-QuickSettingsTiles' {
        It 'puts the list back through SystemUI, which writes its own list back over a settings put, and returns $true' {
            Set-FakeDevice -Settings @{ sysui_qs_tiles = 'internet,flashlight' } -KeepsTiles

            Set-QuickSettingsTiles -Serial emulator-5554 -Value 'internet,bt,flashlight' | Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.sysui_qs_tiles | Should -BeExactly 'internet,bt,flashlight'
            $device.calls[0] | Should -BeExactly "cmd statusbar set-tiles 'internet,bt,flashlight' && echo && echo kestrel-end"
            $device.calls | Where-Object { $_ -like 'settings put *' } | Should -BeNullOrEmpty
        }

        It 'writes the list to the setting when SystemUI does not write it within 5 s' {
            Set-FakeDevice -Settings @{ sysui_qs_tiles = 'internet,flashlight' }

            Set-QuickSettingsTiles -Serial emulator-5554 -Value 'internet,bt,flashlight' | Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.sysui_qs_tiles | Should -BeExactly 'internet,bt,flashlight'
            $device.calls[0] | Should -BeExactly "cmd statusbar set-tiles 'internet,bt,flashlight' && echo && echo kestrel-end"
            @($device.calls | Where-Object { $_ -like 'settings put *' }) | Should -BeExactly @("settings put secure sysui_qs_tiles 'internet,bt,flashlight' && echo && echo kestrel-end")
        }

        It 'returns $false and warns with the reason and a command that puts the list back when set-tiles fails' {
            # The device fails all 3 tries of set-tiles, and SystemUI then writes its own list back over the setting.
            Set-FakeDevice -Settings @{ sysui_qs_tiles = 'internet,flashlight' } -Failures 3 -KeepsTiles

            $output = Set-QuickSettingsTiles -Serial emulator-5554 -Value 'internet,bt,flashlight' 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            $warnings = @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })
            $warnings | Should -HaveCount 1
            $message = $warnings[0].Message
            $message | Should -BeLike ("Could not put back the Quick Settings tiles of emulator-5554 (Could not run 'cmd statusbar set-tiles " +
                "'internet,bt,flashlight'' on emulator-5554: Bad arguments). Run: *")
            (Get-FakeDevice).settings.sysui_qs_tiles | Should -BeExactly 'internet,flashlight'

            Invoke-Expression $message.Substring($message.IndexOf('Run: ') + 'Run: '.Length)
            (Get-FakeDevice).settings.sysui_qs_tiles | Should -BeExactly 'internet,bt,flashlight'
        }
    }

    Context 'Restore-AccessibilitySettings' {
        # Plan 8C: :tools:eval saves and puts back the settings through scripts\accessibility-settings.ps1, by this rule.
        It 'puts back the changed settings that Save-AccessibilitySettingsFile saved to a file, the list of services first' {
            $reader = 'com.example.reader/com.example.reader.ReaderService'
            Set-FakeDevice -Settings ([ordered]@{
                accessibility_button_targets   = $reader
                accessibility_enabled          = '1'
                enabled_accessibility_services = $reader
                long_press_timeout             = '400'
            })
            $file = Join-Path $TestDrive 'accessibility.json'
            Save-AccessibilitySettingsFile -Serial emulator-5554 -Path $file
            Set-FakeDevice -Settings ([ordered]@{
                accessibility_button_targets   = ''
                accessibility_enabled          = '0'
                accessibility_qs_targets       = $reader
                enabled_accessibility_services = 'null'
                long_press_timeout             = '1500'
            })

            $saved = Read-AccessibilitySettingsFile -Path $file
            Restore-AccessibilitySettings -Serial emulator-5554 -Saved $saved | Should -BeExactly $true

            @($saved.Keys) | Should -BeExactly @('accessibility_button_targets', 'accessibility_enabled', 'enabled_accessibility_services', 'long_press_timeout')
            $device = Get-FakeDevice
            $device.settings.enabled_accessibility_services | Should -BeExactly $reader
            $device.settings.accessibility_button_targets | Should -BeExactly $reader
            $device.settings.accessibility_enabled | Should -BeExactly '1'
            $device.settings.long_press_timeout | Should -BeExactly '400'
            $device.settings.PSObject.Properties.Name | Should -Not -Contain 'accessibility_qs_targets'
            $written = @($device.calls | Where-Object { $_ -match '^settings (put|delete) ' } | ForEach-Object { ($_ -split ' ')[3] })
            $written[0] | Should -BeExactly 'enabled_accessibility_services'
        }

        It 'writes back only the changed settings, the list of services first, and returns $true' {
            $reader = 'com.example.reader/com.example.reader.ReaderService'
            $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
            # The settings are saved from the device, as connected-test.ps1 saves them. So the test also fails when
            # Get-AccessibilitySettings misses a setting, such as the touch-and-hold delay.
            Set-FakeDevice -Settings ([ordered]@{
                accessibility_button_targets   = $reader
                accessibility_enabled          = '1'
                enabled_accessibility_services = $reader
                long_press_timeout             = '400'
                touch_exploration_enabled      = '0'
            })
            $saved = Get-AccessibilitySettings -Serial emulator-5554
            Set-FakeDevice -Settings ([ordered]@{
                # Android cleared the shortcut when the tests turned the reader off, the tests added a setting, and
                # GestureTest lengthened the touch-and-hold delay.
                accessibility_button_targets   = ''
                accessibility_enabled          = '0'
                accessibility_qs_targets       = $kestrel
                default_input_method           = 'com.example.keyboard/.Keyboard'
                enabled_accessibility_services = $kestrel
                long_press_timeout             = '1500'
                touch_exploration_enabled      = '0'
            })

            Restore-AccessibilitySettings -Serial emulator-5554 -Saved $saved | Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.enabled_accessibility_services | Should -BeExactly $reader
            $device.settings.accessibility_enabled | Should -BeExactly '1'
            $device.settings.accessibility_button_targets | Should -BeExactly $reader
            $device.settings.PSObject.Properties.Name | Should -Not -Contain 'accessibility_qs_targets'
            $device.settings.default_input_method | Should -BeExactly 'com.example.keyboard/.Keyboard'
            $device.settings.long_press_timeout | Should -BeExactly '400'
            $written = @($device.calls | Where-Object { $_ -match '^settings (put|delete) ' } | ForEach-Object { ($_ -split ' ')[3] })
            $written[0..1] | Should -BeExactly @('enabled_accessibility_services', 'accessibility_enabled')
            $written | Sort-Object | Should -BeExactly @(
                'accessibility_button_targets', 'accessibility_enabled', 'accessibility_qs_targets', 'enabled_accessibility_services',
                'long_press_timeout')
        }

        It 'returns $false and warns with the saved values when the device cannot be read' {
            Set-FakeDevice -Failures 3
            $saved = [ordered]@{
                enabled_accessibility_services = 'com.example.reader/com.example.reader.ReaderService'
                accessibility_enabled          = '1'
            }

            $output = Restore-AccessibilitySettings -Serial emulator-5554 -Saved $saved 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            $warnings = @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })
            $warnings | Should -HaveCount 1
            $lines = $warnings[0].Message -split "`n"
            $lines[0] | Should -BeLike 'Could not read the accessibility settings of emulator-5554 (*: Bad arguments), so they were not put back.*'
            $lines | Should -Contain 'enabled_accessibility_services=com.example.reader/com.example.reader.ReaderService'
            $lines | Should -Contain 'accessibility_enabled=1'
            (Get-FakeDevice).calls | Should -BeExactly (@('settings list secure && echo && echo kestrel-end') * 3)
        }

        It "binds Kestrel's service again when the saved list holds it and Android holds it as crashed under that list" {
            $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
            Set-FakeDevice -Settings ([ordered]@{ accessibility_enabled = '0'; enabled_accessibility_services = $kestrel }) -Accessibility @{ crashed = @($kestrel) }

            Restore-AccessibilitySettings -Serial emulator-5554 -Saved ([ordered]@{ accessibility_enabled = '0'; enabled_accessibility_services = $kestrel }) |
                Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.enabled_accessibility_services | Should -BeExactly $kestrel
            @($device.accessibility.bound) | Should -BeExactly @($kestrel)
            @($device.accessibility.crashed) | Should -HaveCount 0
        }

        It "keeps Kestrel's service bound when the saved list names it in Android's short form" {
            # Plan 9B: kestrel-aw's list held 'dev.kestrel/.app.KestrelAccessibilityService', which Android reads as the
            # same component, and a trial added AndroidWorld's forwarder beside it.
            $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
            $short = 'dev.kestrel/.app.KestrelAccessibilityService'
            $forwarder = 'com.google.androidenv.accessibilityforwarder/com.google.androidenv.accessibilityforwarder.AccessibilityForwarder'
            Set-FakeDevice -Settings ([ordered]@{ accessibility_enabled = '1'; enabled_accessibility_services = "$kestrel`:$forwarder" }) `
                -Accessibility @{ bound = @($kestrel, $forwarder) }

            Restore-AccessibilitySettings -Serial emulator-5554 -Saved ([ordered]@{ accessibility_enabled = '1'; enabled_accessibility_services = $short }) |
                Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.enabled_accessibility_services | Should -BeExactly $short
            @($device.accessibility.bound) | Should -BeExactly @($kestrel)
        }

        Context "after a71-session.ps1's shortcut step" {
            BeforeAll {
                $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
                $reader = 'com.example.reader/com.example.reader.ReaderService'
                # What Invoke-ActivationStep leaves: the owner's other services and Kestrel's, Kestrel bound, and Kestrel as
                # the target of the accessibility shortcut and of the button.
                # With -UnbindsLate, Android unbinds Kestrel and clears its targets only a moment after the list's write.
                function Set-ShortcutStepDevice([switch]$UnbindsLate) {
                    Set-FakeDevice -Settings ([ordered]@{
                            accessibility_button_targets          = $kestrel
                            accessibility_enabled                 = '1'
                            accessibility_shortcut_target_service = $kestrel
                            enabled_accessibility_services        = "$reader`:$kestrel"
                        }) -Accessibility @{ bound = @($reader, $kestrel); requestsButton = @($kestrel); unbindsLate = [bool]$UnbindsLate }
                }
            }

            It "keeps Kestrel bound and its targets when the saved list names the same services in another order" {
                Set-ShortcutStepDevice
                $saved = [ordered]@{
                    accessibility_button_targets = $kestrel; accessibility_enabled = '1'; enabled_accessibility_services = "$kestrel`:$reader"
                }

                Restore-AccessibilitySettings -Serial emulator-5554 -Saved $saved | Should -BeExactly $true

                $device = Get-FakeDevice
                $device.settings.enabled_accessibility_services | Should -BeExactly "$kestrel`:$reader"
                $device.settings.accessibility_button_targets | Should -BeExactly $kestrel
                $device.settings.PSObject.Properties.Name | Should -Not -Contain 'accessibility_shortcut_target_service'
                @($device.accessibility.bound) | Should -Contain $kestrel
            }

            It 'puts back a target that Android cleared when the restore turned Kestrel off' {
                Set-ShortcutStepDevice
                # The owner had chosen Kestrel for the shortcut, which may name a service that is off.
                $saved = [ordered]@{ accessibility_enabled = '1'; accessibility_shortcut_target_service = $kestrel; enabled_accessibility_services = $reader }

                Restore-AccessibilitySettings -Serial emulator-5554 -Saved $saved | Should -BeExactly $true

                $device = Get-FakeDevice
                $device.settings.enabled_accessibility_services | Should -BeExactly $reader
                @($device.accessibility.bound) | Should -Not -Contain $kestrel
                $device.settings.accessibility_shortcut_target_service | Should -BeExactly $kestrel
                $device.settings.PSObject.Properties.Name | Should -Not -Contain 'accessibility_button_targets'
            }

            It 'waits until Android has turned Kestrel off, so that a target that Android clears late goes back too' {
                Set-ShortcutStepDevice -UnbindsLate
                $saved = [ordered]@{ accessibility_enabled = '1'; accessibility_shortcut_target_service = $kestrel; enabled_accessibility_services = $reader }

                Restore-AccessibilitySettings -Serial emulator-5554 -Saved $saved | Should -BeExactly $true

                # Anything that Android still had to do happens at the next look at its state.
                Test-ServiceOff (Get-AccessibilityServiceState -Serial emulator-5554) | Should -BeExactly $true
                $device = Get-FakeDevice
                $device.settings.accessibility_shortcut_target_service | Should -BeExactly $kestrel
                $device.settings.PSObject.Properties.Name | Should -Not -Contain 'accessibility_button_targets'
            }
        }

        It 'goes on with the other settings, and returns $false, when the list cannot be put back' {
            $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
            Set-FakeDevice -Settings ([ordered]@{ accessibility_enabled = '0'; enabled_accessibility_services = $kestrel }) -Accessibility @{ crashed = @($kestrel) }
            Mock Get-SecureSetting -ParameterFilter { $Name -eq 'enabled_accessibility_services' } { throw 'Bad arguments' }

            $output = Restore-AccessibilitySettings -Serial emulator-5554 -Saved ([ordered]@{ accessibility_enabled = '1'; enabled_accessibility_services = $kestrel }) 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            (Get-FakeDevice).settings.accessibility_enabled | Should -BeExactly '1'
        }
    }

    Context 'Connect-AccessibilityService' {
        BeforeAll {
            $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
            $reader = 'com.example.reader/com.example.reader.ReaderService'
            function Get-ServiceWrites { @((Get-FakeDevice).calls | Where-Object { $_ -match '^settings (put|delete) secure enabled_accessibility_services' } | ForEach-Object { $_ -replace ' && echo && echo kestrel-end$' }) }
        }

        It 'binds a service that Android holds as crashed under an unchanged list, through an off that Android applied' {
            # As after the Stop of Android's "Active apps": the list still names the service, which Android holds as crashed.
            Set-FakeDevice -Settings @{ enabled_accessibility_services = $kestrel } -Accessibility @{ crashed = @($kestrel) }

            Connect-AccessibilityService -Serial emulator-5554 -Services $kestrel | Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.enabled_accessibility_services | Should -BeExactly $kestrel
            @($device.accessibility.bound) | Should -BeExactly @($kestrel)
            @($device.accessibility.crashed) | Should -HaveCount 0
            Get-ServiceWrites | Should -BeExactly @('settings delete secure enabled_accessibility_services', "settings put secure enabled_accessibility_services '$kestrel'")
        }

        It "keeps the other services on while it turns the component off, and puts the list back in its order" {
            Set-FakeDevice -Settings @{ enabled_accessibility_services = "$kestrel`:$reader" } -Accessibility @{ bound = @($reader); binding = @($kestrel) }

            Connect-AccessibilityService -Serial emulator-5554 -Services "$kestrel`:$reader" | Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.enabled_accessibility_services | Should -BeExactly "$kestrel`:$reader"
            @($device.accessibility.bound) | Should -BeExactly @($reader, $kestrel)
            @($device.accessibility.binding) | Should -HaveCount 0
            Get-ServiceWrites | Should -BeExactly @("settings put secure enabled_accessibility_services '$reader'", "settings put secure enabled_accessibility_services '$kestrel`:$reader'")
        }

        It 'writes nothing when the service is already bound under the list' {
            Set-FakeDevice -Settings @{ enabled_accessibility_services = "$reader`:$kestrel" } -Accessibility @{ bound = @($reader, $kestrel) }

            Connect-AccessibilityService -Serial emulator-5554 -Services "$reader`:$kestrel" | Should -BeExactly $true

            Get-ServiceWrites | Should -HaveCount 0
        }

        It 'puts the list back and returns $false with a warning when Android does not bind the service' {
            Set-FakeDevice -Settings @{ enabled_accessibility_services = $reader } -Accessibility @{ bound = @($reader); neverBinds = @($kestrel) }

            $output = Connect-AccessibilityService -Serial emulator-5554 -Services "$reader`:$kestrel" -TimeoutSeconds 1 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            $warnings = @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })
            $warnings | Should -HaveCount 1
            $warnings[0].Message | Should -BeLike "Android did not bind $kestrel on emulator-5554 within 1 s after the list went back (enabled=True binding=True crashed=False bound=False). Turn it off*"
            (Get-FakeDevice).settings.enabled_accessibility_services | Should -BeExactly "$reader`:$kestrel"
        }

        It 'throws when the list does not hold the component' {
            { Connect-AccessibilityService -Serial emulator-5554 -Services $reader } | Should -Throw "*does not hold $kestrel*"
            Get-ServiceWrites | Should -HaveCount 0
        }

        It 'leaves a bound service bound under a different list, so that Android keeps its shortcut and button targets' {
            Set-FakeDevice -Settings ([ordered]@{ accessibility_button_targets = $kestrel; enabled_accessibility_services = $kestrel }) -Accessibility @{
                bound = @($kestrel); requestsButton = @($kestrel)
            }

            Connect-AccessibilityService -Serial emulator-5554 -Services "$reader`:$kestrel" | Should -BeExactly $true

            $device = Get-FakeDevice
            @($device.accessibility.bound) | Should -BeExactly @($kestrel, $reader)
            $device.settings.accessibility_button_targets | Should -BeExactly $kestrel
            Get-ServiceWrites | Should -BeExactly @("settings put secure enabled_accessibility_services '$reader`:$kestrel'")
        }

        It 'writes the list back and returns $false with the warning of the off when Android does not apply the off' {
            # On Android 13 an off drops the service from the crashed set, but a binding that never finishes stays.
            Set-FakeDevice -Sdk 33 -Settings @{ enabled_accessibility_services = $kestrel } -Accessibility @{ crashed = @($kestrel); binding = @($kestrel); neverBinds = @($kestrel) }

            $output = Connect-AccessibilityService -Serial emulator-5554 -Services $kestrel -TimeoutSeconds 1 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            $warnings = @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })
            $warnings | Should -HaveCount 1
            $warnings[0].Message | Should -BeLike "Android did not turn $kestrel off on emulator-5554 within 1 s (enabled=False binding=True crashed=False bound=False). Android 33 ends a binding only when the bind finishes*"
            (Get-FakeDevice).settings.enabled_accessibility_services | Should -BeExactly $kestrel
        }

        It 'waits for the bind without an off on Android 13, where an off does not end a binding' {
            Set-FakeDevice -Sdk 33 -Settings @{ enabled_accessibility_services = $kestrel } -Accessibility @{ binding = @($kestrel); neverBinds = @($kestrel) }

            $output = Connect-AccessibilityService -Serial emulator-5554 -Services $kestrel -TimeoutSeconds 1 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })[0].Message |
                Should -BeLike '*(enabled=True binding=True crashed=False bound=False). Android 33 ends a binding only when the bind finishes*'
            Get-ServiceWrites | Should -HaveCount 0
        }

        It 'returns $false with the command that puts the list back, instead of throwing, when the device does not answer' {
            Set-FakeDevice -Settings @{ enabled_accessibility_services = $kestrel } -Failures 3

            $output = Connect-AccessibilityService -Serial emulator-5554 -Services $kestrel 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            $message = @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })[0].Message
            $message | Should -BeLike "Could not read the accessibility services of emulator-5554 (*Bad arguments), so the list was not put back. Run: *"
            Set-FakeDevice -Settings @{} -Accessibility @{ crashed = @() }
            Invoke-Expression $message.Substring($message.IndexOf('Run: ') + 'Run: '.Length)
            (Get-FakeDevice).settings.enabled_accessibility_services | Should -BeExactly $kestrel
        }
    }

    Context 'Disconnect-AccessibilityService' {
        It 'returns $false with a warning, instead of throwing, when the device does not answer' {
            Set-FakeDevice -Failures 3

            $output = Disconnect-AccessibilityService -Serial emulator-5554 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })[0].Message |
                Should -BeLike 'Could not read the accessibility services of emulator-5554 (*), so dev.kestrel/dev.kestrel.app.KestrelAccessibilityService was not turned off.'
        }
    }

    Context 'Enable-KestrelAccessibilityService' {
        BeforeAll {
            $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
            $reader = 'com.example.reader/com.example.reader.ReaderService'
        }

        It 'turns the service on when no service is on, and accessibility with it' {
            Set-FakeDevice -Settings ([ordered]@{ accessibility_enabled = '0' })

            Enable-KestrelAccessibilityService -Serial emulator-5554 | Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.enabled_accessibility_services | Should -BeExactly $kestrel
            $device.settings.accessibility_enabled | Should -BeExactly '1'
            @($device.accessibility.bound) | Should -BeExactly @($kestrel)
        }

        It 'keeps the services that are on, and lists Kestrel after them' {
            Set-FakeDevice -Settings @{ enabled_accessibility_services = $reader } -Accessibility @{ bound = @($reader) }

            Enable-KestrelAccessibilityService -Serial emulator-5554 | Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.enabled_accessibility_services | Should -BeExactly "$reader`:$kestrel"
            @($device.accessibility.bound) | Should -BeExactly @($reader, $kestrel)
        }

        It 'returns $false with a warning, and writes nothing, when the device does not answer' {
            Set-FakeDevice -Failures 3

            $output = Enable-KestrelAccessibilityService -Serial emulator-5554 3>&1

            $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
            @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] })[0].Message |
                Should -BeLike "Could not read the accessibility services of emulator-5554 (*), so $kestrel was not turned on."
            @((Get-FakeDevice).calls | Where-Object { $_ -match '^settings (put|delete) ' }) | Should -HaveCount 0
        }

        It 'is undone by Restore-AccessibilitySettings with settings saved to a file while no service was on' {
            # The release checklist saves the settings in one PowerShell window and puts them back in another.
            Set-FakeDevice -Settings ([ordered]@{ accessibility_enabled = '0' })
            $file = Join-Path $TestDrive 'accessibility.xml'
            Get-AccessibilitySettings -Serial emulator-5554 | Export-Clixml -LiteralPath $file
            Enable-KestrelAccessibilityService -Serial emulator-5554 | Should -BeExactly $true

            Restore-AccessibilitySettings -Serial emulator-5554 -Saved (Import-Clixml -LiteralPath $file) | Should -BeExactly $true

            $device = Get-FakeDevice
            $device.settings.PSObject.Properties.Name | Should -Not -Contain 'enabled_accessibility_services'
            $device.settings.accessibility_enabled | Should -BeExactly '0'
            Test-ServiceOff (Get-AccessibilityServiceState -Serial emulator-5554) | Should -BeExactly $true
        }
    }

    Context 'Get-AccessibilityRestoreCommands' {
        It "takes Kestrel's service out of the list and waits until Android names it no more before the list goes back" {
            $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
            $saved = [ordered]@{ accessibility_button_targets = $kestrel; enabled_accessibility_services = "com.example.reader/.Reader`:$kestrel" }

            Get-AccessibilityRestoreCommands -Saved $saved | Should -BeExactly @(
                "settings put secure enabled_accessibility_services 'com.example.reader/.Reader'"
                "i=0; while [ `$i -lt 30 ] && dumpsys accessibility | grep -E '^ *(Enabled|Binding|Crashed) services:' | grep -qF '{$kestrel}'; do sleep 1; i=`$((i+1)); done"
                "settings put secure enabled_accessibility_services 'com.example.reader/.Reader`:$kestrel'"
                'settings delete secure accessibility_enabled'
                "settings put secure accessibility_button_targets '$kestrel'"
            )
        }

        It "waits only while Android lists Kestrel's service as enabled, binding or crashed, not while it is a shortcut target" {
            $kestrel = 'dev.kestrel/dev.kestrel.app.KestrelAccessibilityService'
            # The device's shell runs the filter; Git for Windows brings a POSIX shell with grep.
            $sh = if (Test-KestrelWindows) { Join-Path (Split-Path (Split-Path (Get-Command git).Source)) 'usr/bin/sh.exe' } else { '/bin/sh' }
            $listed = {
                param([string[]]$Lines)
                $dump = Join-Path $TestDrive 'accessibility.txt'
                [IO.File]::WriteAllText($dump, ($Lines -join "`n") + "`n")
                & $sh -c "PATH=/usr/bin:`$PATH; cat '$($dump -replace '\\', '/')' | $(Format-ServiceListedFilter $kestrel)"
                $LASTEXITCODE -eq 0
            }
            $block = { param($Crashed) 'User state[', '     attributes:{id=0, touchExplorationEnabled=false}', '     Bound services:{}',
                '     Enabled services:{}', '     Binding services:{}', "     Crashed services:{$Crashed}", "     shortcut key:{$kestrel}" }

            & $listed (& $block '') | Should -BeExactly $false
            & $listed (& $block "{$kestrel}") | Should -BeExactly $true
        }

        It 'deletes the names of -Delete that were not there, and leaves a list without Kestrel as it is' {
            Get-AccessibilityRestoreCommands -Saved ([ordered]@{ enabled_accessibility_services = 'com.example.reader/.Reader' }) -Delete 'accessibility_shortcut_target_service' |
                Should -BeExactly @("settings put secure enabled_accessibility_services 'com.example.reader/.Reader'", 'settings delete secure accessibility_shortcut_target_service')
        }
    }

    Context 'Install-DeviceApk' {
        It 'runs sync in Android right after a successful install' {
            Install-DeviceApk -Serial emulator-5554 -Path 'C:\apk\app-debug.apk' 6>$null | Should -Be 0

            (Get-FakeDevice).calls | Should -BeExactly @('install -r C:\apk\app-debug.apk', 'sync')
        }

        It 'returns adb''s exit code, and does not sync, when the install fails' {
            $state = Get-FakeDevice
            $state | Add-Member -NotePropertyName installFails -NotePropertyValue $true
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))

            $result = Install-DeviceApk -Serial emulator-5554 -Path 'C:\apk\app-debug.apk' 6>&1

            $result[-1] | Should -Be 1
            # adb writes its progress to its output and the failure to its errors, two pipes whose lines reach the script in
            # either order, so the shown lines are compared without their order.
            @($result[0..($result.Count - 2)] | ForEach-Object { "$_" } | Sort-Object) |
                Should -BeExactly @('adb: failed to install C:\apk\app-debug.apk: Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]', 'Performing Streamed Install')

            (Get-FakeDevice).calls | Should -BeExactly @('install -r C:\apk\app-debug.apk')
        }

        It 'fails, and says why, when the sync after the install fails' {
            Set-FakeDevice -Failures 1

            $result = Install-DeviceApk -Serial emulator-5554 -Path 'C:\apk\app-debug.apk' 6>&1

            $result[-1] | Should -Be 1
            @($result | ForEach-Object { "$_" }) | Should -Contain 'Success'
            "$($result[-2])" | Should -BeExactly ("C:\apk\app-debug.apk was installed on emulator-5554, but 'adb shell sync' ended with exit code 255, so the " +
                'install may be lost if the device ends before Android writes it.')
        }
    }
}

Describe 'ConvertFrom-AccessibilityDump' {
    BeforeDiscovery {
        # The sample dumps that the device tests' reader (ManagedService, app\src\debug) is tested with too, with the state
        # that both give Kestrel's service: one rule in two languages.
        $samples = Join-Path $PSScriptRoot '..\..\app\src\testDebug\resources\accessibility-dumps'
        $cases = @(Get-Content -LiteralPath (Join-Path $samples 'cases.tsv') | Where-Object { $_ -and -not $_.StartsWith('#') } | ForEach-Object {
            $file, $expected = $_ -split "`t"
            @{ File = $file; Expected = $expected; Path = Join-Path $samples $file }
        })
    }

    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'gives the sample dump <File> the state <Expected>' -ForEach $cases {
        $state = ConvertFrom-AccessibilityDump -Dump @(Get-Content -LiteralPath $Path) -Component $KestrelAccessibilityService

        $read = if ($state) { "enabled=$("$($state.Enabled)".ToLowerInvariant()) binding=$("$($state.Binding)".ToLowerInvariant()) crashed=$("$($state.Crashed)".ToLowerInvariant())" } else { 'unreadable' }
        $read | Should -BeExactly $Expected
    }
}

Describe 'Get-TestResultCounts' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'adds up the suites of every result file below the folder' {
        $folder = Join-Path $TestDrive 'results'
        New-Item -ItemType Directory -Path (Join-Path $folder 'device') | Out-Null
        Set-Content -LiteralPath (Join-Path $folder 'TEST-a.xml') -Value '<?xml version="1.0"?><testsuite name="a" tests="3" failures="1" errors="0" skipped="1"><testcase name="x"/></testsuite>'
        Set-Content -LiteralPath (Join-Path $folder 'device\TEST-b.xml') -Value '<?xml version="1.0"?><testsuite name="b" tests="2" failures="0" errors="1" skipped="0"/>'

        $counts = Get-TestResultCounts -Folder $folder

        $counts.Tests | Should -Be 5
        $counts.Failures | Should -Be 1
        $counts.Errors | Should -Be 1
        $counts.Skipped | Should -Be 1
    }

    It 'counts no tests in a folder that does not exist' {
        (Get-TestResultCounts -Folder (Join-Path $TestDrive 'none')).Tests | Should -Be 0
    }

    It 'counts each suite once in a file whose root holds the totals, as the Android Gradle plugin writes it' {
        $folder = Join-Path $TestDrive 'agp'
        New-Item -ItemType Directory -Path $folder | Out-Null
        Set-Content -LiteralPath (Join-Path $folder 'TEST-device.xml') -Value ('<?xml version="1.0"?><testsuites tests="7" failures="1" errors="1" skipped="2">' +
            '<testsuite name="a" tests="4" failures="1" errors="0" skipped="2"/><testsuite name="b" tests="3" failures="0" errors="1" skipped="0"/></testsuites>')

        $counts = Get-TestResultCounts -Folder $folder

        $counts.Tests | Should -Be 7
        $counts.Failures | Should -Be 1
        $counts.Errors | Should -Be 1
        $counts.Skipped | Should -Be 2
    }
}

Describe 'ConvertFrom-VoiceState' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'reads every name and value of the hook''s answer' {
        $state = ConvertFrom-VoiceState 'mode=listening work=idle speaking=false microphone=true recognition=all screenOn=true micBusy=false session=ready clips=off'

        $state.mode | Should -BeExactly 'listening'
        $state.session | Should -BeExactly 'ready'
        $state.clips | Should -BeExactly 'off'
        @($state.Keys) | Should -HaveCount 9
    }

    It 'throws for a text that is not the hook''s answer: ''<_>''' -ForEach @('', 'error: the command failed', 'mode=off work=idle') {
        $text = $_
        { ConvertFrom-VoiceState $text } | Should -Throw -ExpectedMessage "Not an answer of the voice-state hook: '$text'"
    }
}

Describe 'Test-VoiceStateSettled' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'is true for <Mode> with the session <Session>' -ForEach @(
        @{ Mode = 'listening'; Session = 'ready' }
        @{ Mode = 'paused'; Session = 'ready' }
        @{ Mode = 'off'; Session = 'closed' }
    ) {
        Test-VoiceStateSettled ([ordered]@{ mode = $Mode; session = $Session }) $Mode | Should -BeTrue
    }

    It 'is false for <Mode> with the session <Session>, which has not settled' -ForEach @(
        @{ Mode = 'listening'; Session = 'loading' }
        @{ Mode = 'listening'; Session = 'closed' }
        @{ Mode = 'off'; Session = 'closing' }
        @{ Mode = 'off'; Session = 'ready' }
    ) {
        Test-VoiceStateSettled ([ordered]@{ mode = $Mode; session = $Session }) $Mode | Should -BeFalse
    }

    It 'is false for another mode, and without an answer' {
        Test-VoiceStateSettled ([ordered]@{ mode = 'paused'; session = 'ready' }) listening | Should -BeFalse
        Test-VoiceStateSettled $null off | Should -BeFalse
    }
}

Describe 'Test-ShortcutTarget' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'returns $true when the shortcut''s line names a service of the package' {
        $dump = @(
            '     button mode: 1'
            '     shortcut key:{com.example.reader/com.example.reader.ReaderService, dev.kestrel/dev.kestrel.app.KestrelAccessibilityService}'
            '     button:{}'
        )

        Test-ShortcutTarget -Dump $dump -Package dev.kestrel | Should -BeExactly $true
    }

    It 'reads One UI''s line, which puts the list in brackets' {
        Test-ShortcutTarget -Dump @('     shortcut key:{[com.example.reader/com.example.reader.ReaderService, dev.kestrel/dev.kestrel.app.KestrelAccessibilityService]}') -Package dev.kestrel | Should -BeExactly $true
        Test-ShortcutTarget -Dump @('     shortcut key:{[dev.kestrel/dev.kestrel.app.KestrelAccessibilityService]}') -Package dev.kestrel | Should -BeExactly $true
        Test-ShortcutTarget -Dump @('     shortcut key:{[]}') -Package dev.kestrel | Should -BeExactly $false
    }

    It 'returns $false when <Name>' -ForEach @(
        @{ Name = 'the line names another package'; Dump = @('     shortcut key:{com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService}') }
        @{ Name = 'the line names a package that only starts like it'; Dump = @('     shortcut key:{dev.kestrel.testapp/dev.kestrel.testapp.Service}') }
        @{ Name = 'the line names no service'; Dump = @('     shortcut key:{}') }
        @{ Name = 'there is no such line'; Dump = @('     button:{}') }
    ) {
        Test-ShortcutTarget -Dump $Dump -Package dev.kestrel | Should -BeExactly $false
    }
}

Describe 'Get-IdleAllowlistKind' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'returns the kinds of the package''s entries on the power-save allowlist, and none for a package that is not on it' {
        $dump = @(
            'system-excidle,com.android.providers.downloads,10045'
            'system,com.google.android.gms,10120'
            'user,dev.kestrel,10334'
            'user,dev.kestrel.testapp,10335'
        )

        @(Get-IdleAllowlistKind -Dump $dump -Package dev.kestrel) | Should -Be @('user')
        @(Get-IdleAllowlistKind -Dump $dump -Package com.google.android.gms) | Should -Be @('system')
        @(Get-IdleAllowlistKind -Dump @('system,com.google.android.gms,10120') -Package dev.kestrel).Count | Should -Be 0
    }
}

Describe 'Get-RecordingId' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'returns the riid of each recording of the package once, from its rec start and rec update lines' {
        $dump = @(
            '11-16 16:02:10:101 rec start riid:111 uid:10331 session:105 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
            '11-16 16:02:10:350 rec update riid:111 uid:10331 session:105 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
            '11-16 16:02:31:002 rec stop riid:111 uid:10331 session:105 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
            '11-16 16:02:33:540 rec update riid:119 uid:10331 session:113 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
            '11-16 16:02:34:000 rec start riid:120 uid:10200 session:114 src:MIC not silenced pack:dev.kestrel.testapp'
            '11-16 16:02:35:000 rec stop riid:121 uid:10331 session:115 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
        )

        Get-RecordingId -Dump $dump -Package dev.kestrel | Should -BeExactly @('111', '119')
    }

    It 'returns nothing when no recording names the package' {
        $dump = @(
            '11-16 16:02:34:000 rec start riid:120 uid:10200 session:114 src:MIC not silenced pack:dev.kestrel.testapp'
            'some other line'
        )

        @(Get-RecordingId -Dump $dump -Package dev.kestrel).Count | Should -Be 0
    }
}

Describe 'Get-NewRecordingState' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'returns ''not silenced'' for a new recording that has only a rec update line' {
        # As kestrel-api37 showed it: the new recording 119 has no rec start line.
        $dump = @(
            '11-16 16:02:31:002 rec stop riid:111 uid:10331 session:105 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
            '11-16 16:02:33:540 rec update riid:119 uid:10331 session:113 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
        )

        Get-NewRecordingState -Dump $dump -Package dev.kestrel -Before @('111') | Should -BeExactly 'not silenced'
    }

    It 'returns ''silenced'' when Android silenced the new recording' {
        $dump = @(
            '11-16 16:02:33:100 rec start riid:119 uid:10331 session:113 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
            '11-16 16:02:33:540 rec update riid:119 uid:10331 session:113 src:VOICE_RECOGNITION silenced pack:dev.kestrel'
        )

        Get-NewRecordingState -Dump $dump -Package dev.kestrel -Before @('111') | Should -BeExactly 'silenced'
    }

    It 'returns ''not silenced'' for a recording when there was none before' {
        $dump = @('11-16 16:02:33:540 rec start riid:119 uid:10331 session:113 src:VOICE_RECOGNITION not silenced pack:dev.kestrel')

        Get-NewRecordingState -Dump $dump -Package dev.kestrel -Before @() | Should -BeExactly 'not silenced'
    }

    It 'returns ''none'' when <Name>' -ForEach @(
        @{
            Name = 'the newest line belongs to a recording that was there before'
            Dump = @(
                '11-16 16:02:10:101 rec start riid:111 uid:10331 session:105 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
                '11-16 16:02:10:350 rec update riid:111 uid:10331 session:105 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
            )
        }
        @{
            Name = 'only a recording of a package that starts like it is new'
            Dump = @(
                '11-16 16:02:10:101 rec start riid:111 uid:10331 session:105 src:VOICE_RECOGNITION not silenced pack:dev.kestrel'
                '11-16 16:02:34:000 rec start riid:120 uid:10200 session:114 src:MIC not silenced pack:dev.kestrel.testapp'
            )
        }
        @{
            Name = 'no line names the package'
            Dump = @('some other line')
        }
    ) {
        Get-NewRecordingState -Dump $Dump -Package dev.kestrel -Before @('111') | Should -BeExactly 'none'
    }
}

Describe 'Get-UiNodeCentre' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        # The notification shade as 'uiautomator dump' shows a notification with an action, shortened.
        $shade = @'
<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation="0"><node index="0" text="" resource-id="" class="android.widget.FrameLayout" package="com.android.systemui" content-desc="" bounds="[0,0][1080,2400]"><node index="0" text="Kestrel could not start listening" resource-id="android:id/title" class="android.widget.TextView" package="com.android.systemui" content-desc="" bounds="[96,780][900,830]" /><node index="1" text="Start listening now" resource-id="" class="android.widget.TextView" package="com.android.systemui" content-desc="" bounds="[96,840][900,880]" /><node index="2" text="START LISTENING" resource-id="android:id/action0" class="android.widget.Button" package="com.android.systemui" content-desc="" bounds="[264,900][352,948]" /></node></hierarchy>
'@
    }

    It 'returns the centre of the node whose whole text is the text, in any letter case' {
        $centre = Get-UiNodeCentre -Dump $shade -Text 'Start listening'

        $centre.X | Should -Be 308
        $centre.Y | Should -Be 924
    }

    It 'returns $null when no node has exactly that text' {
        Get-UiNodeCentre -Dump $shade -Text 'Start' | Should -BeNullOrEmpty
    }

    It 'returns $null for an answer that is not XML: ''<_>''' -ForEach @('', 'ERROR: null root node returned by UiTestAutomationBridge.') {
        Get-UiNodeCentre -Dump $_ -Text 'Start listening' | Should -BeNullOrEmpty
    }

    It 'finds a switch by its content description, which is its only name' {
        $form = '<hierarchy><node text="Make default" content-desc="" checkable="false" checked="false" bounds="[40,1000][600,1060]" />' +
            '<node text="" content-desc="" checkable="true" checked="false" bounds="[900,990][1040,1070]">' +
            '<node text="" content-desc="Make default" checkable="false" checked="false" bounds="[900,1000][1040,1060]" /></node></hierarchy>'

        $centre = Get-UiNodeCentre -Dump $form -Description 'Make default'
        $centre.X | Should -Be 970
        $centre.Y | Should -Be 1030
        (Get-UiNodeCentre -Dump $form -Text 'Make default').X | Should -Be 320
    }

    It 'reads a switch''s state from the checkable node that is or holds its name, the innermost when they are nested' {
        $row = '<hierarchy><node text="Safety" bounds="[0,0][9,9]" /><node text="" checkable="true" checked="true" bounds="[0,40][1080,120]">' +
            '<node text="Test mode" checkable="false" checked="false" bounds="[40,60][400,100]" /></node>' +
            '<node text="Standard" checkable="true" checked="false" bounds="[0,200][9,240]" /></hierarchy>'
        # The shape of SwitchRow's "Make default" in the upgrade test's dump of v1.0.0: the description is on a node inside
        # the checkable one.
        $switch = '<hierarchy><node text="Make default" checkable="false" checked="false" bounds="[42,984][901,1047]" />' +
            '<node text="" content-desc="" checkable="true" checked="true" bounds="[901,952][1038,1078]">' +
            '<node text="" content-desc="Make default" checkable="false" checked="false" bounds="[901,973][1038,1057]" /></node></hierarchy>'
        $nested = '<hierarchy><node text="" checkable="true" checked="false" bounds="[0,0][1080,200]">' +
            '<node text="" checkable="true" checked="true" bounds="[900,40][1040,160]">' +
            '<node text="" content-desc="Make default" bounds="[900,60][1040,140]" /></node></node></hierarchy>'

        Get-UiSwitchState $row 'Test mode' | Should -BeExactly 'on'
        Get-UiSwitchState $row.Replace('checkable="true" checked="true"', 'checkable="true" checked="false"') 'Test mode' | Should -BeExactly 'off'
        Get-UiSwitchState '<hierarchy><node text="Test mode" checkable="true" checked="true" bounds="[0,40][1080,120]" /></hierarchy>' 'Test mode' |
            Should -BeExactly 'on'
        Get-UiSwitchState $switch 'Make default' | Should -BeExactly 'on'
        Get-UiSwitchState $switch.Replace('checked="true"', 'checked="false"') 'Make default' | Should -BeExactly 'off'
        Get-UiSwitchState $nested 'Make default' | Should -BeExactly 'on'
        Get-UiSwitchState $nested.Replace('checked="false"', 'checked="x"').Replace('checked="true"', 'checked="false"').Replace('checked="x"', 'checked="true"') 'Make default' |
            Should -BeExactly 'off'
        Get-UiSwitchState $row.Replace('checkable="true" checked="true"', 'checkable="false" checked="false"') 'Test mode' | Should -BeExactly 'unknown'
        Get-UiSwitchState $switch 'Save' | Should -BeExactly 'unknown'
        Get-UiSwitchState 'ERROR: could not get idle state.' 'Test mode' | Should -BeExactly 'unknown'
    }
}

Describe 'Get-ProcessTree' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'returns a process and those that it started, but not a process that only took the ID of an ended parent' {
        $start = Get-Date '2026-11-30T10:00:00'
        $table = @(
            [pscustomobject]@{ ProcessId = 900; ParentProcessId = 4; CreationDate = $start.AddHours(-1) }
            [pscustomobject]@{ ProcessId = 100; ParentProcessId = 900; CreationDate = $start }
            [pscustomobject]@{ ProcessId = 200; ParentProcessId = 100; CreationDate = $start.AddSeconds(1) }
            [pscustomobject]@{ ProcessId = 300; ParentProcessId = 200; CreationDate = $start.AddSeconds(2) }
            [pscustomobject]@{ ProcessId = 400; ParentProcessId = 100; CreationDate = $start.AddMinutes(-5) }
            [pscustomobject]@{ ProcessId = 500; ParentProcessId = 999; CreationDate = $start.AddSeconds(3) }
        )

        @(Get-ProcessTree $table 100 | ForEach-Object { $_.ProcessId }) | Should -Be @(100, 200, 300)
        @(Get-ProcessTree $table 300 | ForEach-Object { $_.ProcessId }) | Should -Be @(300)
        @(Get-ProcessTree $table 12345).Count | Should -Be 0
    }
}

Describe 'Invoke-TimedProcess' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        # The shell that runs the tests, Windows PowerShell 5.1 or PowerShell 7, stands in for adb.
        $shell = (Get-Process -Id $PID).Path
    }

    It 'returns the output and the exit code of a program that ends in time, with each argument as one word' {
        $result = Invoke-TimedProcess -FilePath $shell -ArgumentList '-NoProfile', '-Command', "[Console]::Out.Write('one two'); [Console]::Error.Write('a complaint'); exit 3" -TimeoutSeconds 60

        $result.Completed | Should -BeTrue
        $result.ExitCode | Should -Be 3
        # The error output is dropped, as adb's complaints while a device starts.
        $result.Output | Should -BeExactly 'one two'
    }

    It 'stops a program that has not ended in time, and says so' {
        $watch = [Diagnostics.Stopwatch]::StartNew()
        $result = Invoke-TimedProcess -FilePath $shell -ArgumentList '-NoProfile', '-Command', 'Start-Sleep -Seconds 60' -TimeoutSeconds 1

        $result.Completed | Should -BeFalse
        $result.ExitCode | Should -BeNullOrEmpty
        $watch.Elapsed.TotalSeconds | Should -BeLessThan 30
        Get-Process -Id $result.Id -ErrorAction SilentlyContinue | Should -BeNullOrEmpty
    }

    It 'runs the program in PowerShell''s location, also when the process''s own folder is another' {
        $folder = Join-Path $TestDrive 'location'
        New-Item -ItemType Directory $folder | Out-Null
        Set-Content -LiteralPath (Join-Path $folder 'release.apk') -Value 'apk'
        $processFolder = [Environment]::CurrentDirectory
        [Environment]::CurrentDirectory = $TestDrive
        Push-Location $folder
        try {
            $result = Invoke-TimedProcess -FilePath $shell -ArgumentList '-NoProfile', '-Command', '[Console]::Out.Write([IO.File]::ReadAllText([IO.Path]::GetFullPath(''release.apk'')).Trim())' -TimeoutSeconds 60
        } finally {
            Pop-Location
            [Environment]::CurrentDirectory = $processFolder
        }

        $result.ExitCode | Should -Be 0
        $result.Output | Should -BeExactly 'apk'
    }
}

Describe 'Start-DetachedProcess (Windows WMI)' @WindowsWmi {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        # The shell that runs the tests, Windows PowerShell 5.1 or PowerShell 7, stands in for the emulator.
        $shell = (Get-Process -Id $PID).Path
    }

    It 'starts the program outside the caller''s process tree, in PowerShell''s location, with the caller''s environment and each argument as one word, and keeps its exit code' {
        $folder = Join-Path $TestDrive 'detached location'
        New-Item -ItemType Directory $folder | Out-Null
        $program = Join-Path $TestDrive 'record.ps1'
        Set-Content -LiteralPath $program -Value @(
            'param([string]$Word)'
            'Set-Content -LiteralPath (Join-Path (Get-Location).Path ''record.txt'') -Value @($Word, $env:KESTREL_DETACHED_TEST)'
            'Start-Sleep -Seconds 3'
            'exit 3'
        )
        $env:KESTREL_DETACHED_TEST = 'set by the caller only'
        Push-Location $folder
        try {
            $process = Start-DetachedProcess -FilePath $shell -ArgumentList '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $program, 'two words' -WindowStyle Hidden
            $tree = @(Get-ProcessTree (Get-CimInstance Win32_Process) $PID | ForEach-Object { $_.ProcessId })
        } finally {
            Pop-Location
            Remove-Item Env:\KESTREL_DETACHED_TEST
        }

        $tree | Should -Not -Contain $process.Id
        $process.WaitForExit(60000) | Should -BeTrue
        $process.ExitCode | Should -Be 3
        @(Get-Content -LiteralPath (Join-Path $folder 'record.txt')) | Should -Be @('two words', 'set by the caller only')
    }

    It 'leaves the program running when the caller''s whole process tree is stopped' {
        $record = Join-Path $TestDrive 'detached.txt'
        $caller = Join-Path $TestDrive 'caller.ps1'
        Set-Content -LiteralPath $caller -Value @(
            ". '$PSScriptRoot\..\lib\Kestrel.ps1'"
            "`$process = Start-DetachedProcess -FilePath '$shell' -ArgumentList '-NoProfile', '-Command', 'Start-Sleep -Seconds 120' -WindowStyle Hidden"
            "Set-Content -LiteralPath '$record' -Value `$process.Id"
            'Start-Sleep -Seconds 120'
        )
        $started = Start-Process -FilePath $shell -ArgumentList '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$caller`"" -WindowStyle Hidden -PassThru
        $detached = $null
        try {
            $deadline = (Get-Date).AddSeconds(60)
            while (-not (Test-Path -LiteralPath $record) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 200 }
            $detached = [int](Get-Content -LiteralPath $record)
            foreach ($member in @(Get-ProcessTree (Get-CimInstance Win32_Process) $started.Id)) { Stop-Process -Id $member.ProcessId -Force -ErrorAction SilentlyContinue }
            $started.WaitForExit(30000) | Should -BeTrue
            Start-Sleep -Seconds 1

            Get-Process -Id $detached -ErrorAction SilentlyContinue | Should -Not -BeNullOrEmpty
        } finally {
            if ($detached) { Stop-Process -Id $detached -Force -ErrorAction SilentlyContinue }
            Stop-Process -Id $started.Id -Force -ErrorAction SilentlyContinue
        }
    }

    It 'throws with Windows'' reason when it cannot start the program' {
        { Start-DetachedProcess -FilePath (Join-Path $TestDrive 'missing.exe') } |
            Should -Throw -ExpectedMessage 'Windows did not start *missing.exe: Win32_Process.Create returned 9 (path not found).'
    }
}

Describe 'Start-EmulatorProcess' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        $androidHome = $env:ANDROID_HOME
        $env:ANDROID_HOME = $TestDrive
        $folder = New-Item -ItemType Directory -Force -Path (Join-Path $TestDrive 'emulator')
        Set-Content -LiteralPath (Join-Path $folder.FullName 'source.properties') -Value "Pkg.Revision=$($TestAvdRegistry.emulator.revision)"
    }

    AfterAll {
        $env:ANDROID_HOME = $androidHome
    }

    It 'starts the emulator detached and minimized, with the caller''s options, its crash reporter off and no usage metrics' {
        Mock Start-DetachedProcess { [pscustomobject]@{ FilePath = $FilePath; ArgumentList = $ArgumentList; WindowStyle = $WindowStyle } }

        $started = Start-EmulatorProcess -ArgumentList '-avd', 'kestrel-api37', '-gpu', 'swiftshader' -StartLock ([pscustomobject]@{ AvdName = 'kestrel-api37'; Held = $true })

        $started.FilePath | Should -BeExactly (Join-Path $TestDrive "emulator/$(Get-HostProgramName 'emulator')")
        $started.ArgumentList | Should -Be @('-avd', 'kestrel-api37', '-gpu', 'swiftshader', '-crash-report-mode', 'disabled', '-no-metrics')
        $started.WindowStyle | Should -BeExactly 'Minimized'
    }
}

Describe 'Get-EmulatorProcess (Windows CIM)' @WindowsWmi {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        $processes = @(
            [pscustomobject]@{ ProcessId = 11; CommandLine = 'qemu-system-x86_64.exe -avd zoran -no-boot-anim' }
            [pscustomobject]@{ ProcessId = 12; CommandLine = 'qemu-system-x86_64.exe -avd kestrel-api37-old -gpu swiftshader' }
            [pscustomobject]@{ ProcessId = 13; CommandLine = 'qemu-system-x86_64.exe -avd kestrel-api37 -no-boot-anim' }
            [pscustomobject]@{ ProcessId = 14; CommandLine = $null }
        )
        Mock Get-CimInstance { $processes }
    }

    It 'returns the qemu process of the AVD with exactly that name' {
        @(Get-EmulatorProcess -AvdName kestrel-api37).ProcessId | Should -Be @(13)
        @(Get-EmulatorProcess -AvdName zoran).ProcessId | Should -Be @(11)
    }

    It 'returns nothing when no qemu process runs the AVD' {
        Get-EmulatorProcess -AvdName kestrel | Should -BeNullOrEmpty
    }
}

Describe 'The emulator''s window and clipboard sharing' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'takes a missing setting and every value but false as on, as the emulator does' {
        ConvertFrom-ClipboardSharingValue $null | Should -BeTrue
        ConvertFrom-ClipboardSharingValue 'true' | Should -BeTrue
        ConvertFrom-ClipboardSharingValue 'false' | Should -BeFalse
    }

    It 'reads the window type from the console''s answer to avd windowtype, and refuses any other answer' {
        ConvertFrom-WindowTypeAnswer @('windowtype=headless', 'OK') | Should -Be 'headless'
        ConvertFrom-WindowTypeAnswer @('windowtype=qtwindow ', 'OK') | Should -Be 'qtwindow'
        { ConvertFrom-WindowTypeAnswer @('KO: unknown command') } | Should -Throw 'Not an answer of the emulator''s console*'
    }

    It 'warns when the emulator runs with its window while the clipboard sharing is on and no window was asked for' {
        $warning = Get-EmulatorWindowWarning -AvdName kestrel-api37 -WindowType qtwindow -Window $false `
            -ClipboardSharing $true -CloseCommand 'scripts\stop-emulator.ps1 -Serial emulator-5554'
        $warning | Should -Match "^kestrel-api37 runs with its window while the emulator's setting 'Enable clipboard sharing' is on"
        $warning | Should -Match 'Close it with scripts\\stop-emulator\.ps1 -Serial emulator-5554 and run scripts\\start-emulator\.ps1 without -Window\.$'
    }

    It 'warns when a window was asked for and the emulator runs without one' {
        Get-EmulatorWindowWarning -AvdName kestrel-api37 -WindowType headless -Window $true -ClipboardSharing $true |
            Should -Match 'kestrel-api37 runs without a window'
    }

    It 'does not warn when the emulator runs as asked, or with its window while the clipboard sharing is off' {
        Get-EmulatorWindowWarning -AvdName kestrel-api37 -WindowType headless -Window $false -ClipboardSharing $true |
            Should -BeNullOrEmpty
        Get-EmulatorWindowWarning -AvdName kestrel-api37 -WindowType qtwindow -Window $true -ClipboardSharing $true |
            Should -BeNullOrEmpty
        Get-EmulatorWindowWarning -AvdName kestrel-api37 -WindowType qtwindow -Window $false -ClipboardSharing $false |
            Should -BeNullOrEmpty
    }

    It 'names an AVD only when the first line of the console''s answer to avd name is exactly that name' {
        Test-AvdNameAnswer @('kestrel-api37', 'OK') 'kestrel-api37' | Should -BeTrue
        Test-AvdNameAnswer "kestrel-api37`r`nOK" 'kestrel-api37' | Should -BeTrue
        Test-AvdNameAnswer @(' kestrel-api37 ', 'OK') 'kestrel-api37' | Should -BeTrue
        Test-AvdNameAnswer @('kestrel-api37-old', 'OK') 'kestrel-api37' | Should -BeFalse
        Test-AvdNameAnswer "kestrel-api37 x`r`nOK" 'kestrel-api37' | Should -BeFalse
        Test-AvdNameAnswer @('kestrel-api37b', 'OK') 'kestrel-api37' | Should -BeFalse
        Test-AvdNameAnswer @('KESTREL-API37', 'OK') 'kestrel-api37' | Should -BeFalse
        Test-AvdNameAnswer @('zoran', 'OK') 'kestrel-api37' | Should -BeFalse
        Test-AvdNameAnswer @('OK', 'kestrel-api37') 'kestrel-api37' | Should -BeFalse
        Test-AvdNameAnswer $null 'kestrel-api37' | Should -BeFalse
        ConvertFrom-AvdNameAnswer @('zoran', 'OK') | Should -Be 'zoran'
    }

    It 'knows the shared test AVDs from the console''s answer, and no other AVD' {
        (Get-AnsweredTestAvd @('kestrel-api37', 'OK')).Role | Should -BeExactly 'owner'
        (Get-AnsweredTestAvd @('kestrel-api37b', 'OK')).Role | Should -BeExactly 'clean'
        Get-AnsweredTestAvd @('kestrel-release-test', 'OK') | Should -BeNullOrEmpty
        Get-AnsweredTestAvd @('zoran', 'OK') | Should -BeNullOrEmpty
        Get-AnsweredTestAvd $null | Should -BeNullOrEmpty
    }

    It 'names what holds a fixed port, and does not wait without a limit on a console that does not answer' {
        Mock Get-Adb { 'adb' }
        $devices = [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "List of devices attached`r`nemulator-5554`tdevice`r`nemulator-5560`tdevice`r`n" }
        Mock Invoke-TimedProcess { $devices } -ParameterFilter { $ArgumentList -contains 'devices' }
        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "kestrel-api37b`r`nOK" } } -ParameterFilter { $ArgumentList -contains 'emulator-5560' }
        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $false; ExitCode = $null; Output = '' } } -ParameterFilter { $ArgumentList -contains 'emulator-5554' }

        Find-EmulatorOnPort -Port 5560 | Should -BeExactly 'kestrel-api37b'
        Find-EmulatorOnPort -Port 5554 | Should -BeExactly 'an emulator that does not answer'
        Find-EmulatorOnPort -Port 5580 | Should -BeNullOrEmpty
        Should -Invoke Invoke-TimedProcess -Times 5 -Exactly -ParameterFilter { $TimeoutSeconds -eq 30 }
    }
    It 'closes nothing when the console does not name a shared test AVD exactly' {
        Mock Get-Adb { 'adb' }
        foreach ($name in 'zoran', 'kestrel-api37-old', 'kestrel-release-test') {
            Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "$name`r`nOK" } }

            Restart-KestrelEmulator -Serial 'emulator-5554' -Window $true | Should -Be 'emulator-5554 is not a test emulator (kestrel-api37, kestrel-api37b, kestrel-aw, kestrel-aw2, kestrel-aw3), so it was not closed'
        }

        Should -Invoke Invoke-TimedProcess -Times 3 -Exactly
        Should -Invoke Invoke-TimedProcess -Times 0 -Exactly -ParameterFilter { $ArgumentList -contains 'kill' }
    }

    It 'returns why, and throws nothing, when the restarted emulator''s window type cannot be read' {
        Mock Get-Adb { 'adb' }
        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "kestrel-api37`r`nOK" } }
        Mock Invoke-TimedProcess { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "package:/data/app/~~a/dev.kestrel-b/base.apk`nkestrel-end" } } -ParameterFilter { $ArgumentList -contains 'pm path dev.kestrel; echo kestrel-end' }
        Mock Get-EmulatorProcess { }
        Mock Use-EmulatorStartLock { & $Action ([pscustomobject]@{ AvdName = $AvdName; Held = $true }) }
        Mock Start-TestAvdProcess { 'emulator-5554' }
        Mock Assert-TestDevice { }
        Mock Get-EmulatorWindowType { throw "Not an answer of the emulator's console to 'avd windowtype': 'KO'" }

        $reason = Restart-KestrelEmulator -Serial 'emulator-5554' -Window $false

        $reason | Should -BeExactly "kestrel-api37's window type could not be read: Not an answer of the emulator's console to 'avd windowtype': 'KO'"
    }
}

Describe 'The settings of kestrel-api37''s config.ini' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'sets each value in its own line, drops a second line of the key, adds the missing ones, and leaves a file that has them all as it is' {
        $settings = Get-KestrelAvdSettings -Avd (Get-TestAvd -Name kestrel-api37)
        $lines = @('avd.ini.encoding=UTF-8', 'hw.cpu.ncore=4', 'hw.ramSize=2048', 'hw.cpu.ncore = 2', 'disk.dataPartition.size=6G')

        @(Set-AvdConfigLines -Lines $lines -Settings $settings) |
            Should -Be @('avd.ini.encoding=UTF-8', 'hw.cpu.ncore=6', 'hw.ramSize=4096', 'disk.dataPartition.size=6G', 'hw.keyboard=yes')
        $set = @('hw.keyboard=yes', 'x=1', 'hw.ramSize=4096', 'hw.cpu.ncore=6')
        @(Set-AvdConfigLines -Lines $set -Settings $settings) | Should -Be $set
        (Get-KestrelAvdSettings -Avd (Get-TestAvd -Name kestrel-api37) -New)['disk.dataPartition.size'] | Should -BeExactly '16G'
    }
}

Describe 'The emulator''s GPU mode' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'reads the -gpu option from an emulator''s command line, and nothing from one without it' {
        ConvertFrom-EmulatorGpuCommandLine 'qemu-system-x86_64-headless.exe -avd kestrel-api37 -no-boot-anim -gpu host -no-window' | Should -BeExactly 'host'
        ConvertFrom-EmulatorGpuCommandLine 'qemu-system-x86_64.exe -avd kestrel-api37 -gpu swiftshader' | Should -BeExactly 'swiftshader'
        ConvertFrom-EmulatorGpuCommandLine 'qemu-system-x86_64.exe -avd kestrel-api37-gpu -no-window' | Should -BeNullOrEmpty
    }

    It 'reads the -crash-report-mode option from an emulator''s command line, and nothing from one without it' {
        ConvertFrom-EmulatorCrashReportCommandLine 'qemu-system-x86_64-headless.exe -avd kestrel-api37 -gpu swiftshader -crash-report-mode never -no-metrics' | Should -BeExactly 'never'
        ConvertFrom-EmulatorCrashReportCommandLine 'qemu-system-x86_64-headless.exe -avd kestrel-api37 -crash-report-mode disabled' | Should -BeExactly 'disabled'
        ConvertFrom-EmulatorCrashReportCommandLine 'qemu-system-x86_64.exe -avd kestrel-api37 -gpu swiftshader -no-window' | Should -BeNullOrEmpty
    }

    It 'warns, with the commands that fix it, only when the emulator renders otherwise than asked' {
        Get-EmulatorGpuWarning -AvdName kestrel-api37 -RunningGpu swiftshader -Gpu host -CloseCommand 'scripts\stop-emulator.ps1 -Serial emulator-5554' |
            Should -BeExactly 'kestrel-api37 runs with -gpu swiftshader, not with -gpu host. Close it with scripts\stop-emulator.ps1 -Serial emulator-5554 and run scripts\start-emulator.ps1 -Gpu host.'
        Get-EmulatorGpuWarning -AvdName kestrel-api37 -RunningGpu $null -Gpu host -CloseCommand 'x' | Should -Match '^kestrel-api37 runs without a -gpu option, not with -gpu host\.'
        Get-EmulatorGpuWarning -AvdName kestrel-api37 -RunningGpu host -Gpu host -CloseCommand 'x' | Should -BeNullOrEmpty
    }

    It 'refuses a mode that is not one of the known modes, before it closes the emulator' {
        Mock Invoke-TimedProcess { }

        Restart-KestrelEmulator -Serial 'emulator-5554' -Window $false -Gpu 'Host' |
            Should -BeExactly "'Host' is not a GPU mode of the test AVDs; use one of: swiftshader, host. The emulator on emulator-5554 was not closed"
        Should -Invoke Invoke-TimedProcess -Times 0 -Exactly
    }
}

Describe 'Starting a test AVD' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        # A lock of the tests' own, so that no emulator start of this computer waits for them, nor they for one.
        $EmulatorStartLockName = "Local\KestrelEmulatorStartTest-$([guid]::NewGuid().ToString('N'))"
    }

    BeforeEach {
        $calls = [System.Collections.Generic.List[string]]::new()
        Mock Assert-EmulatorCapacity { $calls.Add("room $AvdName") }
        Mock Find-EmulatorSerial { $null }
        Mock Get-EmulatorProcess { }
        Mock Write-Warning { }
    }

    It 'starts a test AVD that does not run under the lock of the emulator starts, which reads the room first' {
        Mock Start-TestAvdProcess { $calls.Add("start $($Avd.Name) held=$($StartLock.Held)"); 'emulator-5560' }

        Start-KestrelEmulator -AvdName kestrel-api37b -Window $false | Should -BeExactly 'emulator-5560'

        @($calls) | Should -Be @('room kestrel-api37b', 'start kestrel-api37b held=True')
    }

    It 'starts no second emulator of a test AVD that runs or still boots, and reads no room for it' {
        Mock Start-TestAvdProcess { $calls.Add('start'); 'emulator-5560' }
        Mock Get-EmulatorProcess { [pscustomobject]@{ CommandLine = 'qemu-system-x86_64-headless.exe -avd kestrel-api37b -gpu swiftshader' } }
        Mock Wait-TestAvdBooted { 'emulator-5560' }
        Mock Get-EmulatorWindowType { 'headless' }
        Mock Test-EmulatorClipboardSharing { $false }

        Start-KestrelEmulator -AvdName kestrel-api37b -Window $false | Should -BeExactly 'emulator-5560'

        @($calls) | Should -BeNullOrEmpty
        Should -Invoke Write-Warning -Times 0 -Exactly
    }

    It 'starts nothing when another start of the AVD ran while it waited for the lock' {
        Mock Get-EmulatorProcess { [pscustomobject]@{ ProcessId = 7 } }
        Mock Find-EmulatorOnPort { $null }
        Mock Start-EmulatorProcess { }
        Mock Wait-TestAvdBooted { 'emulator-5560' }

        Start-TestAvdProcess -StartLock ([pscustomobject]@{ AvdName = 'kestrel-api37b'; Held = $true }) -Avd (Get-SharedTestAvd kestrel-api37b) -Window $false -Gpu swiftshader |
            Should -BeNullOrEmpty

        Should -Invoke Start-EmulatorProcess -Times 0 -Exactly
    }

    It 'starts the AVD on its fixed port, without a window and always from a cold boot that saves no snapshot, and waits for its boot under the lock' {
        Mock Find-EmulatorOnPort { $null }
        Mock Start-EmulatorProcess { $calls.Add("process $($ArgumentList -join ' ') held=$($StartLock.Held)"); [System.Diagnostics.Process]::GetCurrentProcess() }
        Mock Wait-TestAvdBooted { $calls.Add("boot $Name $($Process.Id -eq $PID)"); 'emulator-5560' }

        Start-TestAvdProcess -StartLock ([pscustomobject]@{ AvdName = 'kestrel-api37b'; Held = $true }) -Avd (Get-SharedTestAvd kestrel-api37b) -Window $false -Gpu swiftshader |
            Should -BeExactly 'emulator-5560'

        @($calls) | Should -Be @('process -avd kestrel-api37b -no-boot-anim -gpu swiftshader -port 5560 -no-snapshot-load -no-snapshot-save -no-window held=True', 'boot kestrel-api37b True')
    }

    It 'starts the benchmark AVD kestrel-aw on its fixed port with its gRPC port, which no other AVD gets' {
        Mock Find-EmulatorOnPort { $null }
        Mock Start-EmulatorProcess { $calls.Add("process $($ArgumentList -join ' ')"); [System.Diagnostics.Process]::GetCurrentProcess() }
        Mock Wait-TestAvdBooted { 'emulator-5570' }

        Start-TestAvdProcess -StartLock ([pscustomobject]@{ AvdName = 'kestrel-aw'; Held = $true }) -Avd (Get-SharedTestAvd kestrel-aw) -Window $true -Gpu swiftshader |
            Should -BeExactly 'emulator-5570'

        @($calls) | Should -Be @('process -avd kestrel-aw -no-boot-anim -gpu swiftshader -port 5570 -grpc 8554 -no-snapshot-load -no-snapshot-save')
    }

    It 'refuses an AVD that is no shared test AVD, before it reads anything' {
        { Start-KestrelEmulator -AvdName zoran -Window $false } | Should -Throw 'zoran is not a test AVD that the scripts start; use one of: kestrel-api37, kestrel-api37b, kestrel-aw, kestrel-aw2, kestrel-aw3.'

        Should -Invoke Find-EmulatorSerial -Times 0 -Exactly
    }
}

Describe 'Stopping kestrel-api37 after Android wrote its disk' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        # A lock of the tests' own, so that no emulator start of this computer waits for them, nor they for one.
        $EmulatorStartLockName = "Local\KestrelEmulatorStartTest-$([guid]::NewGuid().ToString('N'))"
    }

    BeforeEach {
        $calls = [System.Collections.Generic.List[string]]::new()
        # Listed: how many more reads of 'adb devices' still list the closed emulator, as adb does for a moment after its
        # qemu process has ended.
        $device = @{ Apk = "package:/data/app/~~a/dev.kestrel-b/base.apk`nkestrel-end"; Sync = [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = '' }; Listed = 0 }
        Mock Get-Adb { 'adb' }
        Mock Invoke-TimedProcess {
            if ("$ArgumentList" -eq 'devices') {
                $calls.Add('devices')
                $listed = $device.Listed -gt 0
                if ($listed) { $device.Listed-- }
                return [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "List of devices attached`r`n$(if ($listed) { "emulator-5554`toffline`r`n" })" }
            }
            $words = $ArgumentList | Select-Object -Skip 2
            $calls.Add("$words")
            switch ("$words") {
                'emu avd name' { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "kestrel-api37`r`nOK" } }
                'shell sync' { $device.Sync }
                'shell pm path dev.kestrel; echo kestrel-end' { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = $device.Apk } }
                default { [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = '' } }
            }
        }
        Mock Get-EmulatorProcess { }
        Mock Assert-EmulatorCapacity { $calls.Add("room $AvdName replacing=$([bool]$Replacing)") }
        Mock Start-TestAvdProcess { $calls.Add("start held=$($StartLock.Held)"); 'emulator-5554' }
        Mock Assert-TestDevice { }
        Mock Get-EmulatorWindowType { 'headless' }
    }

    It 'runs sync in Android before it closes the emulator with emu kill' {
        Stop-KestrelEmulator -Serial 'emulator-5554' | Should -BeNullOrEmpty

        @($calls) | Should -BeExactly @('emu avd name', 'shell sync', 'emu kill', 'devices')
    }

    It 'syncs the disposable emulator only when its console name and reserved port agree' {
        Mock Invoke-TimedProcess -ParameterFilter { "$ArgumentList" -like '* emu avd name' } {
            [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "kestrel-release-test`r`nOK" }
        }
        Stop-KestrelEmulator -Serial 'emulator-5554' | Should -Not -BeNullOrEmpty
        Stop-KestrelEmulator -Serial 'emulator-5580' | Should -BeNullOrEmpty
        @($calls) | Should -BeExactly @('shell sync', 'emu kill', 'devices')
    }

    It 'guards model provisioning by the disposable name, reserved port and Android identity' {
        { Assert-DisposableEmulator -Serial 'emulator-5580' } | Should -Throw '*disposable*'
        Mock Invoke-TimedProcess -ParameterFilter { "$ArgumentList" -like '* emu avd name' } {
            [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "kestrel-release-test`r`nOK" }
        }
        { Assert-DisposableEmulator -Serial 'emulator-5554' } | Should -Throw '*disposable*'
        { Assert-DisposableEmulator -Serial 'emulator-5580' } | Should -Throw '*Android*'
        Mock Invoke-TimedProcess -ParameterFilter { "$ArgumentList" -like '* shell getprop ro.boot.qemu.avd_name' } {
            [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = 'kestrel-release-test' }
        }
        Assert-DisposableEmulator -Serial 'emulator-5580'
        Format-TestDeviceCommand -Serial 'emulator-5580' -Command 'echo yes' | Should -Match 'ro.boot.qemu.avd_name.*kestrel-release-test'
    }

    It 'reports <kind> instead of treating completion of the adb client as a delivered close' -ForEach @(
        @{ kind = 'a transport error'; code = 1; reply = ''; reason = 'adb exited 1' }
        @{ kind = 'a console refusal'; code = 0; reply = 'KO: arbitrary console text'; reason = 'the console refused the close' }
    ) {
        Mock Invoke-TimedProcess -ParameterFilter { "$ArgumentList" -eq '-s emulator-5554 emu kill' } {
            [pscustomobject]@{ Completed = $true; ExitCode = $code; Output = $reply }
        }
        Stop-KestrelEmulator -Serial 'emulator-5554' | Should -BeExactly "'adb emu kill' failed for kestrel-api37: $reason"
    }

    It 'returns only once adb lists the closed emulator no more, so that a start on its port finds the port free' {
        $device.Listed = 2

        Stop-KestrelEmulator -Serial 'emulator-5554' | Should -BeNullOrEmpty

        $device.Listed | Should -Be 0
        @($calls) | Should -BeExactly @('emu avd name', 'shell sync', 'emu kill', 'devices', 'devices', 'devices')
    }

    It 'says why when adb still lists the closed emulator at the end of the close''s time' {
        $EmulatorCloseSeconds = 1
        $device.Listed = [int]::MaxValue

        Stop-KestrelEmulator -Serial 'emulator-5554' | Should -BeExactly "kestrel-api37's qemu process ended, but adb still listed emulator-5554 1 s after 'adb emu kill', so a start on its port would find it taken"
    }

    It 'leaves the emulator open when sync fails or does not return, and names the controller''s own close of an emulator that does not answer' {
        $device.Sync = [pscustomobject]@{ Completed = $true; ExitCode = 1; Output = '' }
        $advice = "If kestrel-api37 does not answer 'adb shell', the controller closes it itself: it checks the AVD's name on the emulator's console " +
            "(& 'adb' -s emulator-5554 emu avd name), closes it with & 'adb' -s emulator-5554 emu kill alone, waits until its qemu process has ended, " +
            "and starts it again with scripts\start-emulator.ps1, which boots it cold. Then it checks that & 'adb' -s emulator-5554 shell pm path dev.kestrel " +
            "names a base.apk, and that the owner's data, Kestrel's profile and the number of Google accounts are as before, because that close can lose " +
            "what Android had not written yet, such as the last install; it finds the cause and goes on. It stops and reports only when the APK or the " +
            "owner's data was lost, and never installs Kestrel again itself"
        Stop-KestrelEmulator -Serial 'emulator-5554' | Should -BeExactly "'adb shell sync' ended with exit code 1, so kestrel-api37 was not closed, because what Android has not written to its disk yet would be lost. $advice"

        $device.Sync = [pscustomobject]@{ Completed = $false; ExitCode = $null; Output = '' }
        Stop-KestrelEmulator -Serial 'emulator-5554' | Should -BeExactly "'adb shell sync' did not return within 120 s, so kestrel-api37 was not closed, because what Android has not written to its disk yet would be lost. $advice"

        @($calls) | Should -Not -Contain 'emu kill'
    }

    It 'closes nothing, and does not sync, on an emulator whose console does not name kestrel-api37' {
        Mock Invoke-TimedProcess { $calls.Add("$($ArgumentList | Select-Object -Skip 2)"); [pscustomobject]@{ Completed = $true; ExitCode = 0; Output = "zoran`r`nOK" } }

        Stop-KestrelEmulator -Serial 'emulator-5554' | Should -BeExactly 'emulator-5554 is not a test emulator (kestrel-api37, kestrel-api37b, kestrel-aw, kestrel-aw2, kestrel-aw3), so it was not closed'

        @($calls) | Should -BeExactly @('emu avd name')
    }

    It 'restarts through the same stop: Kestrel''s APK read, sync, kill, the start, and the APK read again' {
        Restart-KestrelEmulator -Serial 'emulator-5554' -Window $false | Should -BeNullOrEmpty

        @($calls) | Should -BeExactly @('emu avd name', 'shell pm path dev.kestrel; echo kestrel-end', 'room kestrel-api37 replacing=True', 'emu avd name', 'shell sync',
            'emu kill', 'devices', 'start held=True', 'shell pm path dev.kestrel; echo kestrel-end')
    }

    It 'reads this computer''s room before the close, and leaves the emulator running when there is none' {
        Mock Assert-EmulatorCapacity { $calls.Add('room'); throw 'Refusing to start kestrel-api37 beside kestrel-api37b: no room.' }

        Restart-KestrelEmulator -Serial 'emulator-5554' -Window $false | Should -BeExactly 'Refusing to start kestrel-api37 beside kestrel-api37b: no room. kestrel-api37 on emulator-5554 was not closed'

        @($calls) | Should -BeExactly @('emu avd name', 'shell pm path dev.kestrel; echo kestrel-end', 'room')
        Should -Invoke Start-TestAvdProcess -Times 0 -Exactly
    }

    It 'starts the emulator again with the default GPU mode, or with the one that it was asked for' {
        Restart-KestrelEmulator -Serial 'emulator-5554' -Window $false | Should -BeNullOrEmpty
        Restart-KestrelEmulator -Serial 'emulator-5554' -Window $false -Gpu host | Should -BeNullOrEmpty

        Should -Invoke Start-TestAvdProcess -Times 1 -Exactly -ParameterFilter { $Gpu -ceq $KestrelEmulatorGpu }
        Should -Invoke Start-TestAvdProcess -Times 1 -Exactly -ParameterFilter { $Gpu -ceq 'host' }
    }

    It 'stops with the reason, and installs nothing, when Kestrel''s package lost its APK in the boot' {
        Mock Start-TestAvdProcess { $device.Apk = 'kestrel-end'; 'emulator-5554' }

        $reason = Restart-KestrelEmulator -Serial 'emulator-5554' -Window $false

        $reason | Should -Match "^Kestrel's package dev\.kestrel on emulator-5554 has no APK after the restart \('pm path dev\.kestrel' names none\)"
        $reason | Should -Match "whether to run scripts\\install\.ps1 -Serial emulator-5554 is the operator's decision$"
        Should -Invoke Get-EmulatorWindowType -Times 0 -Exactly
    }

    It 'does not ask for the APK after the boot when Kestrel was not installed before' {
        $device.Apk = 'kestrel-end'

        Restart-KestrelEmulator -Serial 'emulator-5554' -Window $false | Should -BeNullOrEmpty

        @($calls | Where-Object { $_ -like 'shell pm path*' }).Count | Should -Be 1
    }

    It 'reads the APK from the answer of pm path, and refuses an answer without its end marker' {
        ConvertFrom-PackagePathAnswer "package:/data/app/~~a/dev.kestrel-b/base.apk`r`nkestrel-end`r`n" | Should -BeTrue
        ConvertFrom-PackagePathAnswer "`nkestrel-end" | Should -BeFalse
        { ConvertFrom-PackagePathAnswer 'error: device offline' } | Should -Throw "Not an answer of 'pm path dev.kestrel': 'error: device offline'"
    }
}

Describe 'Get-LargestRowId' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'returns the largest _id of the rows' {
        Get-LargestRowId -Rows @('Row: 0 _id=3', 'Row: 1 _id=12', 'Row: 2 _id=7') | Should -Be 12
    }

    It 'returns 0 when the query found no row' {
        Get-LargestRowId -Rows @('No result found.') | Should -Be 0
    }
}

Describe 'Get-PermissionStates' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'reads the grant and the owner''s flags of each permission, and none for a permission that the dump does not show' {
        $dump = @(
            '    requested permissions:',
            '      android.permission.READ_SMS',
            '    User 0: ceDataInode=1 installed=true',
            '      runtime permissions:',
            '        android.permission.READ_SMS: granted=true, flags=[ USER_SET|USER_SENSITIVE_WHEN_GRANTED|USER_FIXED ]',
            '        android.permission.READ_CALL_LOG: granted=false, flags=[ USER_SENSITIVE_WHEN_GRANTED|RESTRICTION_INSTALLER_EXEMPT]'
        )

        $states = Get-PermissionStates -Dump $dump -Permissions @('android.permission.READ_SMS', 'android.permission.READ_CALL_LOG', 'android.permission.READ_CALENDAR')

        @($states.Keys) | Should -Be @('android.permission.READ_SMS', 'android.permission.READ_CALL_LOG', 'android.permission.READ_CALENDAR')
        $states['android.permission.READ_SMS'].Granted | Should -BeTrue
        $states['android.permission.READ_SMS'].UserSet | Should -BeTrue
        $states['android.permission.READ_SMS'].UserFixed | Should -BeTrue
        foreach ($permission in 'android.permission.READ_CALL_LOG', 'android.permission.READ_CALENDAR') {
            $states[$permission].Granted | Should -BeFalse
            $states[$permission].UserSet | Should -BeFalse
            $states[$permission].UserFixed | Should -BeFalse
        }
    }
}

Describe 'Get-PermissionRestoreCommands' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        function Get-ReadSmsState([bool]$Granted, [bool]$UserSet = $false, [bool]$UserFixed = $false) {
            [ordered]@{ 'android.permission.READ_SMS' = @{ Granted = $Granted; UserSet = $UserSet; UserFixed = $UserFixed } }
        }
    }

    It 'revokes a permission that was not granted before, and clears the owner''s flags that the change can set' {
        Get-PermissionRestoreCommands -Package dev.kestrel -Before (Get-ReadSmsState $false) -Now (Get-ReadSmsState $true) | Should -Be @(
            'pm revoke dev.kestrel android.permission.READ_SMS'
            'pm clear-permission-flags dev.kestrel android.permission.READ_SMS user-set user-fixed'
        )
    }

    It 'grants a permission that was granted before, and keeps the flags that were set before' {
        Get-PermissionRestoreCommands -Package dev.kestrel -Before (Get-ReadSmsState $true -UserSet $true) -Now (Get-ReadSmsState $false) | Should -Be @(
            'pm grant dev.kestrel android.permission.READ_SMS'
            'pm clear-permission-flags dev.kestrel android.permission.READ_SMS user-fixed'
        )
    }

    It 'only clears a flag that is new when the grant is the same' {
        Get-PermissionRestoreCommands -Package dev.kestrel -Before (Get-ReadSmsState $true) -Now (Get-ReadSmsState $true -UserSet $true) |
            Should -Be @('pm clear-permission-flags dev.kestrel android.permission.READ_SMS user-set')
    }

    It 'returns nothing when nothing changed' {
        @(Get-PermissionRestoreCommands -Package dev.kestrel -Before (Get-ReadSmsState $false -UserFixed $true) -Now (Get-ReadSmsState $false -UserFixed $true)).Count |
            Should -Be 0
    }
}

Describe 'Test-CallActive' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
    }

    It 'finds a call in any SIM slot, and none when every slot is idle' {
        Test-CallActive -Registry @('last known state:', '  mCallState=0', '  mCallState=2') | Should -BeTrue
        Test-CallActive -Registry @('  mCallState=1') | Should -BeTrue
        Test-CallActive -Registry @('  mCallState=0', 'mCallState=0') | Should -BeFalse
        # A device without telephony prints no such line.
        Test-CallActive -Registry @('Phone Id=0') | Should -BeFalse
        Test-CallActive -Registry @() | Should -BeFalse
    }
}

Describe 'Stop-DeviceCall' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        Mock Start-Sleep {}
    }

    It 'sends no key when no call shows, because the key would turn the screen off' {
        Mock Invoke-SettingsCommand { @('  mCallState=0') }

        Stop-DeviceCall -Serial emulator-5554 | Should -BeExactly $true
        Should -Invoke Invoke-SettingsCommand -Times 0 -Exactly -ParameterFilter { $Command -like 'input keyevent*' }
    }

    It 'ends a call with the end-call key, and waits until the device shows none' {
        $device = @{ Call = '2' }
        Mock Invoke-SettingsCommand { @("  mCallState=$($device.Call)") } -ParameterFilter { $Command -eq 'dumpsys telephony.registry' }
        Mock Invoke-SettingsCommand { $device.Call = '0' } -ParameterFilter { $Command -eq 'input keyevent KEYCODE_ENDCALL' }

        Stop-DeviceCall -Serial emulator-5554 | Should -BeExactly $true
        Should -Invoke Invoke-SettingsCommand -Times 1 -Exactly -ParameterFilter { $Command -eq 'input keyevent KEYCODE_ENDCALL' }
    }

    It 'warns and returns false when the call stays' {
        Mock Invoke-SettingsCommand { @('  mCallState=2') } -ParameterFilter { $Command -eq 'dumpsys telephony.registry' }
        Mock Invoke-SettingsCommand {} -ParameterFilter { $Command -eq 'input keyevent KEYCODE_ENDCALL' }

        $output = Stop-DeviceCall -Serial emulator-5554 3>&1
        $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
        @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] }).Count | Should -Be 1
        Should -Invoke Invoke-SettingsCommand -Times 1 -Exactly -ParameterFilter { $Command -eq 'input keyevent KEYCODE_ENDCALL' }
    }

    It 'warns and returns false when it cannot read the call state' {
        Mock Invoke-SettingsCommand { throw 'Could not run the command.' }

        $output = Stop-DeviceCall -Serial emulator-5554 3>&1
        $output | Where-Object { $_ -isnot [System.Management.Automation.WarningRecord] } | Should -BeExactly $false
        @($output | Where-Object { $_ -is [System.Management.Automation.WarningRecord] }).Count | Should -Be 1
    }
}

Describe 'Get-DebugSigningEnvironment' {
    BeforeAll {
        . "$PSScriptRoot\..\lib\Kestrel.ps1"

        # Sets the three variables and USERPROFILE to folders below TestDrive, or removes those that are empty, for the
        # script block, and puts them back afterwards.
        function Invoke-WithAndroidVariables([string]$UserHome, [string]$SdkHome, [string]$PrefsRoot, [scriptblock]$Script) {
            $names = 'ANDROID_USER_HOME', 'ANDROID_SDK_HOME', 'ANDROID_PREFS_ROOT', 'USERPROFILE'
            $before = @{}
            foreach ($name in $names) { $before[$name] = [Environment]::GetEnvironmentVariable($name) }
            try {
                $values = @{ ANDROID_USER_HOME = $UserHome; ANDROID_SDK_HOME = $SdkHome; ANDROID_PREFS_ROOT = $PrefsRoot; USERPROFILE = 'profile' }
                foreach ($name in $names) {
                    $value = if ($values[$name]) { Join-Path $TestDrive $values[$name] } else { $null }
                    [Environment]::SetEnvironmentVariable($name, $value)
                }
                & $Script
            } finally {
                foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $before[$name]) }
            }
        }
    }

    It 'names the debug keystore of the Android user folder with its fixed alias and passwords' {
        $folder = Join-Path $TestDrive 'android'
        New-Item -ItemType Directory -Path $folder | Out-Null
        Set-Content -LiteralPath (Join-Path $folder 'debug.keystore') -Value 'key'

        $signing = Get-DebugSigningEnvironment -AndroidUserHome $folder

        @($signing.Keys) | Should -BeExactly @('KESTREL_KEYSTORE', 'KESTREL_KEYSTORE_PASSWORD', 'KESTREL_KEY_ALIAS', 'KESTREL_KEY_PASSWORD')
        $signing.KESTREL_KEYSTORE | Should -BeExactly (Join-Path $folder 'debug.keystore')
        $signing.KESTREL_KEY_ALIAS | Should -BeExactly 'androiddebugkey'
        $signing.KESTREL_KEYSTORE_PASSWORD | Should -BeExactly 'android'
    }

    It 'throws when the folder has no debug keystore' {
        { Get-DebugSigningEnvironment -AndroidUserHome (Join-Path $TestDrive 'none') } | Should -Throw '*No debug keystore*'
    }

    # Each case has folders of its own, because TestDrive keeps the folders of the cases before it.
    It 'finds the Android user folder as the Android Gradle plugin does when <Case>' -TestCases @(
        @{ Case = 'ANDROID_USER_HOME is set'; UserHome = 'a\user'; SdkHome = ''; PrefsRoot = ''; Existing = @(); Expected = 'a\user' }
        @{ Case = 'ANDROID_USER_HOME and ANDROID_SDK_HOME name the same folder'; UserHome = 'b\.android'; SdkHome = 'b'; PrefsRoot = ''; Existing = @('b'); Expected = 'b\.android' }
        @{ Case = 'only ANDROID_SDK_HOME is set'; UserHome = ''; SdkHome = 'c'; PrefsRoot = ''; Existing = @('c'); Expected = 'c\.android' }
        @{ Case = 'only ANDROID_PREFS_ROOT is set'; UserHome = ''; SdkHome = ''; PrefsRoot = 'd'; Existing = @('d'); Expected = 'd\.android' }
        @{ Case = 'the folder of ANDROID_SDK_HOME does not exist'; UserHome = ''; SdkHome = 'e'; PrefsRoot = 'f'; Existing = @('f'); Expected = 'f\.android' }
        @{ Case = 'the folder of ANDROID_SDK_HOME does not exist and nothing else is set'; UserHome = ''; SdkHome = 'g'; PrefsRoot = ''; Existing = @(); Expected = 'profile\.android' }
        @{ Case = 'none is set'; UserHome = ''; SdkHome = ''; PrefsRoot = ''; Existing = @(); Expected = 'profile\.android' }
    ) {
        param($UserHome, $SdkHome, $PrefsRoot, $Existing, $Expected)
        foreach ($name in $Existing) { New-Item -ItemType Directory -Path (Join-Path $TestDrive $name) -Force | Out-Null }
        $folder = Join-Path $TestDrive $Expected
        New-Item -ItemType Directory -Path $folder -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $folder 'debug.keystore') -Value 'key'

        Invoke-WithAndroidVariables $UserHome $SdkHome $PrefsRoot {
            (Get-DebugSigningEnvironment).KESTREL_KEYSTORE | Should -BeExactly (Join-Path $folder 'debug.keystore')
        }
    }

    It 'throws, as the Android Gradle plugin does, when the variables name different folders' {
        New-Item -ItemType Directory -Path (Join-Path $TestDrive 'h\user'), (Join-Path $TestDrive 'i') -Force | Out-Null

        Invoke-WithAndroidVariables 'h\user' 'i' '' {
            { Get-AndroidUserHome } | Should -Throw '*name different Android user folders*'
        }
    }
}

Describe 'Invoke-WithEnvironment' {
    BeforeAll { . "$PSScriptRoot\..\lib\Kestrel.ps1" }

    It 'sets the variables for its script only, and puts back a value and an unset variable, also after a failure' {
        $names = 'KESTREL_TEST_SET', 'KESTREL_TEST_UNSET'
        [Environment]::SetEnvironmentVariable('KESTREL_TEST_SET', 'before')
        [Environment]::SetEnvironmentVariable('KESTREL_TEST_UNSET', $null)
        try {
            $seen = Invoke-WithEnvironment ([ordered]@{ KESTREL_TEST_SET = 'during'; KESTREL_TEST_UNSET = 'set' }) {
                "$env:KESTREL_TEST_SET $env:KESTREL_TEST_UNSET"
            }
            $seen | Should -BeExactly 'during set'
            $env:KESTREL_TEST_SET | Should -BeExactly 'before'
            [Environment]::GetEnvironmentVariable('KESTREL_TEST_UNSET') | Should -BeNullOrEmpty

            { Invoke-WithEnvironment ([ordered]@{ KESTREL_TEST_SET = 'failing' }) { throw 'the build failed' } } | Should -Throw 'the build failed'
            $env:KESTREL_TEST_SET | Should -BeExactly 'before'
        } finally {
            foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $null) }
        }
    }
}

Describe 'The shared storage paths that the scripts give the device''s shell' {
    # Plan 8D's whole-plan review, M7: a path below /sdcard that a script builds from a variable is one single-quoted word
    # of the device's shell, so that no name with a space or a shell character splits it or changes the command.
    It 'quotes every /sdcard path that holds a variable' {
        $scripts = @(Get-ChildItem -Path "$PSScriptRoot\..", "$PSScriptRoot\..\lib" -Filter '*.ps1' -File)
        $quoted = @($scripts | Select-String -Pattern "'/sdcard/[^\s']*\$")
        $unquoted = @($scripts | Select-String -Pattern "(?<!')/sdcard/[^\s'`"]*\$" | ForEach-Object { "$($_.Filename):$($_.LineNumber)" })

        $quoted.Count | Should -BeGreaterThan 0
        $unquoted | Should -BeNullOrEmpty
    }
}
