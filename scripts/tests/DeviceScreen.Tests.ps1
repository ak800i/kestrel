# Tests of scripts\lib\DeviceScreen.ps1, which reads a test AVD's screen through adb's output. adb is the fake adb
# (fake-adb.cs), which answers 'exec-out screencap -p' with the bytes of its state's screen and 'exec-out uiautomator dump
# /dev/tty' with its tree, so the tests need no device. scripts\test-scripts.ps1 runs them in Windows PowerShell 5.1 and in
# PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

Describe 'Save-DeviceScreen' {
    BeforeAll {
        $ErrorActionPreference = 'Stop'
        . "$PSScriptRoot\..\lib\Kestrel.ps1"
        . "$PSScriptRoot\..\lib\DeviceScreen.ps1"
        . "$PSScriptRoot\FakeProgram.ps1"
        $fakeAdb = New-FakeProgram -Name fake-adb -Folder $TestDrive
        Mock Get-Adb { $fakeAdb }
        # A PNG's signature and bytes that a text pipe would change: line breaks of both kinds, a zero byte and the byte
        # that ends a file for Windows' console.
        $png = [byte[]](0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x0D, 0x0A, 0x0A, 0xFF, 0x1A, 0x0D)
        $tree = '<?xml version=''1.0'' encoding=''UTF-8'' standalone=''yes'' ?><hierarchy rotation="0"><node text="Alarms" /></hierarchy>'

        function Set-FakeDevice([string]$Avd = 'kestrel-api37', [string]$Model = 'sdk_gphone64_x86_64') {
            $state = [ordered]@{ avd = $Avd; model = $Model; screen = [Convert]::ToBase64String($png); tree = $tree; calls = @(); refused = @() }
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))
        }

        function Get-FakeDevice { [IO.File]::ReadAllText($env:KESTREL_FAKE_ADB) | ConvertFrom-Json }
    }

    BeforeEach {
        $env:KESTREL_FAKE_ADB = Join-Path $TestDrive 'device.json'
        $KestrelTestDevices.Clear()
        $folder = Join-Path $TestDrive ([guid]::NewGuid().ToString('N'))
    }

    AfterAll {
        Remove-Item Env:\KESTREL_FAKE_ADB -ErrorAction SilentlyContinue
    }

    It 'saves the screenshot byte for byte and the tree, with commands that write only to adb''s output' {
        Set-FakeDevice

        $saved = Save-DeviceScreen -Serial emulator-5554 -Folder $folder -Name clock

        $saved | Should -Be @((Join-Path $folder 'clock.png'), (Join-Path $folder 'clock.xml'))
        [Convert]::ToBase64String([IO.File]::ReadAllBytes((Join-Path $folder 'clock.png'))) | Should -BeExactly ([Convert]::ToBase64String($png))
        [IO.File]::ReadAllText((Join-Path $folder 'clock.xml')) | Should -BeExactly $tree
        # The device ran exactly these two commands, both through exec-out, and neither names a file of the device.
        @((Get-FakeDevice).calls) | Should -Be @('exec-out screencap -p', 'exec-out uiautomator dump /dev/tty')
    }

    It 'saves no tree with -NoTree' {
        Set-FakeDevice

        $saved = Save-DeviceScreen -Serial emulator-5554 -Folder $folder -Name clock -NoTree

        $saved | Should -Be @((Join-Path $folder 'clock.png'))
        Test-Path -LiteralPath (Join-Path $folder 'clock.xml') | Should -BeFalse
        @((Get-FakeDevice).calls) | Should -Be @('exec-out screencap -p')
    }

    It 'reports structure only, with no raw files or device text' {
        $tree = '<?xml version="1.0"?><hierarchy><node class="private" resource-id="private"><node text="private" content-desc="private" clickable="true"/></node></hierarchy>'
        Set-FakeDevice -Avd '' -Model 'SM-A715F'
        Assert-TestDevice -Serial R58N66RVD7Z
        $structure = Get-DeviceStructure -Serial R58N66RVD7Z
        $structure.Count | Should -Be 2
        $structure[1].Parent | Should -Be 0
        $structure[1].Clickable | Should -BeTrue
        ($structure | ConvertTo-Json) | Should -Not -Match 'private'
        @((Get-FakeDevice).calls) | Should -Be @('exec-out uiautomator dump /dev/tty')
    }

    It 'names the class and view id of the named packages'' nodes only, and only their own or Android''s ids (plan 9C, Task 19)' {
        $tree = '<?xml version="1.0"?><hierarchy><node package="com.android.systemui" class="android.widget.FrameLayout" resource-id="com.android.systemui:id/notification_panel" text="private">' +
            '<node package="com.android.systemui" class="android.widget.TextView" resource-id="android:id/title" text="private"/>' +
            '<node package="com.android.systemui" class="android.widget.TextView" resource-id="com.private.app:id/private" content-desc="private"/>' +
            '<node package="com.private.app" class="com.private.app.PrivateView" resource-id="com.private.app:id/private"/></node></hierarchy>'
        Set-FakeDevice -Avd '' -Model 'SM-A715F'
        Assert-TestDevice -Serial R58N66RVD7Z
        $structure = @(Get-DeviceStructure -Serial R58N66RVD7Z -Packages 'com.android.systemui')
        $structure.Count | Should -Be 4
        @($structure | ForEach-Object { $_.Id }) | Should -Be @('com.android.systemui:id/notification_panel', 'android:id/title', '', '')
        @($structure | ForEach-Object { $_.Class }) | Should -Be @('android.widget.FrameLayout', 'android.widget.TextView', 'android.widget.TextView', '')
        @($structure | ForEach-Object { $_.ForeignId }) | Should -Be @($false, $false, $true, $false)
        ($structure | ConvertTo-Json) | Should -Not -Match 'private'
    }

    It 'reports dial pad control names as flags even on disabled nodes, never as text' {
        $tree = '<?xml version="1.0"?><hierarchy><node package="com.samsung.android.dialer" text="private">' +
            '<node package="com.samsung.android.dialer" content-desc="Voice call" enabled="false"/>' +
            '<node package="com.samsung.android.dialer" text="Delete"/>' +
            '<node package="com.samsung.android.dialer" text="Call private"/>' +
            '<node package="other" text="Call"/></node></hierarchy>'
        Set-FakeDevice -Avd '' -Model 'SM-A715F'
        Assert-TestDevice -Serial R58N66RVD7Z
        $structure = @(Get-DeviceStructure -Serial R58N66RVD7Z -Packages 'com.samsung.android.dialer')
        @($structure | Where-Object CallName).Count | Should -Be 1
        $structure[1].CallName | Should -BeTrue
        $structure[2].DeleteName | Should -BeTrue
        ($structure | ConvertTo-Json) | Should -Not -Match 'private|Voice call'
    }

    It 'refuses a clock pipe not owned by the evaluation before reading a screen' {
        Set-FakeDevice -Avd '' -Model 'SM-A715F'
        { Assert-ClockReader -Reader $PID } | Should -Throw '*evaluation*'
        @((Get-FakeDevice).calls) | Should -BeNullOrEmpty
    }

    It 'refuses the A71 model on a different serial, before it reads anything' {
        Set-FakeDevice -Avd '' -Model 'SM-A715F'

        { Save-DeviceScreen -Serial emulator-5554 -Folder $folder -Name clock } | Should -Throw '*Refusing to use*'

        @((Get-FakeDevice).calls) | Should -BeNullOrEmpty
        Test-Path -LiteralPath $folder | Should -BeFalse
    }

    It 'refuses a different model on the A71 serial' {
        Set-FakeDevice -Avd '' -Model 'SM-A715FX'
        { Assert-TestDevice -Serial R58N66RVD7Z } | Should -Throw '*Refusing to use*'
    }

    It 'refuses A71 recordings in <_>' -ForEach 'the repository', 'another folder' {
        Set-FakeDevice -Avd '' -Model 'SM-A715F'
        $target = if ($_ -eq 'the repository') { Join-Path $PSScriptRoot 'files\a71-raw\run' } else { $folder }
        { Save-DeviceScreen -Serial R58N66RVD7Z -Folder $target -Name clock } | Should -Throw '*private raw folder*'
        @((Get-FakeDevice).calls) | Should -BeNullOrEmpty
    }

    It 'saves the A71 screen only for the active recording and deletes it when adb fails' {
        $tree = 'private malformed output'
        Set-FakeDevice -Avd '' -Model 'SM-A715F'
        $root = Join-Path $TestDrive 'a71-raw'
        $folder = Join-Path $root 'run'
        Mock Get-RawRoot { $root }
        $saved = [Collections.Generic.List[string]]::new()
        { Invoke-RawRecording -Folder $folder -Record {
            try { Save-DeviceScreen -Serial R58N66RVD7Z -Folder $folder -Name screen }
            finally {
                $path = Join-Path $folder 'screen.png'
                if (Test-Path $path) { $saved.Add([Convert]::ToBase64String([IO.File]::ReadAllBytes($path))) }
            }
        } } | Should -Throw 'R58N66RVD7Z gave no valid accessibility tree.'
        $saved | Should -Be @([Convert]::ToBase64String($png))
        Test-Path -LiteralPath $folder | Should -BeFalse
    }

    It 'keeps no file when the device is no longer the test AVD that it checked' {
        Set-FakeDevice
        Assert-TestDevice -Serial emulator-5554 -Needs clean
        Set-FakeDevice -Avd 'zoran'
        Mock Assert-TestDevice { }

        { Save-DeviceScreen -Serial emulator-5554 -Folder $folder -Name clock } | Should -Throw '*no longer the test device*'

        @((Get-FakeDevice).refused) | Should -Be @('screencap -p')
        Test-Path -LiteralPath (Join-Path $folder 'clock.png') | Should -BeFalse
    }
}
