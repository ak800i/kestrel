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
        . "$PSScriptRoot\ScriptLibrary.ps1"
        Copy-ScriptLibrary -Root $root -Library 'WatchedRun.ps1', 'Session.ps1', 'Repository.ps1', 'DeviceGuard.ps1', 'Picker.ps1', 'Journal.ps1'
        $spike = Join-Path $root 'scripts\spike-s11.ps1'
        . "$PSScriptRoot\FakeProgram.ps1"
        $fakeAdb = New-FakeProgram -Name fake-adb -Folder $TestDrive
        $saved = @{}
        foreach ($name in 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'ANDROID_AVD_HOME', 'KESTREL_FAKE_ADB', 'KESTREL_WATCH_LOG') {
            $saved[$name] = [Environment]::GetEnvironmentVariable($name)
        }
        # Use-KestrelToolchain needs an Android SDK folder, which the fakes do not use.
        $env:ANDROID_HOME = $TestDrive
        $env:ANDROID_SDK_ROOT = $null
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

    Context 'on the A71 (plan 9C, Task 21)' {
        BeforeAll {
            . "$PSScriptRoot\..\lib\Picker.ps1"
            . "$PSScriptRoot\..\lib\Journal.ps1"
            $a71 = 'R58N66RVD7Z'
            $apk = Join-Path $root 'app\build\outputs\apk\debug\app-universal-debug.apk'
            New-Item -ItemType Directory -Force -Path (Split-Path $apk), (Join-Path $root 'build') | Out-Null
            Set-Content -LiteralPath $apk -Value 'apk'
            # The fakes' state, one object that the fakes reach from the spike's own scope too.
            $fake = @{}
            # The spike's own hook, defined here so that Pester can mock it.
            function Invoke-Spike([hashtable]$Arguments) { }
            # The phone's shared storage below /sdcard, as the paths that exist.
            function Invoke-FakeShell([string]$Command) {
                $fake.shell.Add($Command)
                switch -Regex ($Command) {
                    "^ls -d -- '/sdcard/([^']+)'" { if ($fake.paths.Contains($Matches[1])) { return $Matches[1] }; return '' }
                    "^mkdir -p -- '/sdcard/([^']+)'$" { $fake.paths.Add($Matches[1]) | Out-Null; return '' }
                    "^mkdir -- '/sdcard/([^']+)' && echo made" { if ($fake.paths.Add($Matches[1])) { return 'made' }; return '' }
                    "^rm -rf -- '/sdcard/([^']+)'$" { $gone = $Matches[1]; @($fake.paths) | Where-Object { $_ -eq $gone -or $_.StartsWith("$gone/") } | ForEach-Object { $fake.paths.Remove($_) | Out-Null }; return '' }
                    "^mv -- '/sdcard/([^']+)' '/sdcard/([^']+)'$" {
                        $from = $Matches[1]; $to = $Matches[2]
                        foreach ($path in @($fake.paths | Where-Object { $_ -eq $from -or $_.StartsWith("$from/") })) { $fake.paths.Remove($path) | Out-Null; $fake.paths.Add($to + $path.Substring($from.Length)) | Out-Null }
                        return ''
                    }
                    default { return '' }
                }
            }
            function Invoke-FakeSpike([hashtable]$Arguments) {
                $fake.spikeCalls.Add($Arguments)
                switch ($Arguments.Do) {
                    'grants' { 'grants=0 spike=0' }
                    'reserve' { 'reserved=yes' }
                    'unreserve' { 'reserved=no' }
                    'pick' { "picking=$($Arguments.Label) generation=0123456789abcdef" }
                    'pick-state' { 'state=taken' }
                    { $_ -eq $fake.failAt } { throw 'Synthetic failure of the spike' }
                    default { 'answer=yes' }
                }
            }
        }

        BeforeEach {
            $device = [ordered]@{
                avd = ''; model = 'SM-A715F'; settings = @{}; packages = @{ 'dev.kestrel' = '2026-11-20 10:11:12' }
                apks = @{ 'dev.kestrel' = @{ 'assets/kestrel/database-version.txt' = '6' } }; accounts = 1; keepsTiles = $false; failures = 0; calls = @(); refused = @()
            }
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $device))
            $fake.shell = [System.Collections.Generic.List[string]]::new()
            $fake.paths = [System.Collections.Generic.HashSet[string]]::new()
            $fake.spikeCalls = [System.Collections.Generic.List[hashtable]]::new()
            $fake.failAt = $null
            Mock Invoke-SettingsCommand { Invoke-FakeShell $Command }
            Mock Invoke-Spike { Invoke-FakeSpike $Arguments }
            Mock Invoke-DocumentsPicker { 'used' }
            Mock Install-KestrelApk { 0 }
            Mock Assert-NoOwnerFolder {}
            Mock Get-SessionOwnerState { 'owner before' }
            Mock Assert-SessionOwnerState {}
            Mock Get-AccessibilitySettings { @{} }
            Mock Save-AccessibilityBaseline {}
            Mock Restore-AccessibilityBaseline { $true }
            Mock Unlock-TestPhone { $true }
            Mock Use-StayAwake { & $Body }
            Mock Read-PickerScreen { '<hierarchy><node package="com.sec.android.app.launcher"/></hierarchy>' }
        }

        AfterAll {
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $state))
        }

        It 'works only in an evaluation session''s folder, unlocked and awake, with the owner''s folder checked before and after' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
            & $spike -Serial $a71 | Out-Null

            $LASTEXITCODE | Should -Be 0
            $reserved = @($fake.spikeCalls | Where-Object { $_.Do -eq 'reserve' } | ForEach-Object { $_.Text } | Select-Object -Unique)
            $reserved.Count | Should -Be 2
            $reserved | ForEach-Object { $_ | Should -Match '^Documents/KestrelEval/[0-9a-f]{32}(-moved)?$' }
            # Every path that the spike names is its own folder or below it; `listed` names one inside the picked tree.
            @($fake.spikeCalls | Where-Object { $_.Text -and $_.Do -ne 'listed' -and $_.Text -notlike "$($reserved[0])*" }) | Should -BeNullOrEmpty
            Should -Invoke Unlock-TestPhone -Times 1 -Exactly
            Should -Invoke Use-StayAwake -Times 1 -Exactly
            Should -Invoke Assert-NoOwnerFolder -Times 2 -Exactly
            Should -Invoke Assert-SessionOwnerState -Times 1 -Exactly -ParameterFilter { $Before -eq 'owner before' }
            # Only the sessions' parent stays, which the spike made and never deletes.
            @($fake.paths) | Should -Be @('Documents/KestrelEval')
            Join-Path $root "build\spike-s11-$a71.txt" | Should -Not -Exist
        }

        It 'still releases its grants, deletes its folder and compares the owner''s data and folder when a question fails' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
            $fake.failAt = 'collide'

            & $spike -Serial $a71 3>$null | Out-Null

            $LASTEXITCODE | Should -Be 1
            @($fake.spikeCalls | Where-Object { $_.Do -eq 'forget' }).Count | Should -Be 2
            @($fake.paths) | Should -Be @('Documents/KestrelEval')
            @($fake.spikeCalls | Where-Object { $_.Do -eq 'unreserve' }).Count | Should -Be 2
            Should -Invoke Assert-NoOwnerFolder -Times 2 -Exactly
            Should -Invoke Assert-SessionOwnerState -Times 1 -Exactly
            Join-Path $root "build\spike-s11-$a71.txt" | Should -Not -Exist
        }

        It 'closes a picker that is still open when a pick fails, before its other restores' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
            Mock Invoke-DocumentsPicker { 'the picker showed no Allow within 20 s' }
            Mock Read-PickerScreen { '<hierarchy><node text="Use this folder" resource-id="android:id/button1" package="com.google.android.documentsui"/></hierarchy>' }
            Mock Close-DocumentsPicker { $fake.closedAt = $fake.spikeCalls.Count; 'cancelled' }

            & $spike -Serial $a71 3>$null | Out-Null

            $LASTEXITCODE | Should -Be 1
            Should -Invoke Close-DocumentsPicker -Times 1 -Exactly
            # The picker closes before the grants are released.
            @($fake.spikeCalls | Select-Object -Skip $fake.closedAt | Where-Object { $_.Do -eq 'forget' }).Count | Should -Be 1
            @($fake.paths) | Should -Be @('Documents/KestrelEval')
        }

        It 'refuses the clean twin, which holds no owner''s data, before any spike call' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
            $device.avd = 'kestrel-api37b'
            $device.model = 'sdk_gphone64_x86_64'
            [IO.File]::WriteAllText($env:KESTREL_FAKE_ADB, (ConvertTo-Json -Depth 3 -InputObject $device))

            { & $spike -Serial emulator-5560 } | Should -Throw

            $fake.spikeCalls | Should -BeNullOrEmpty
            $fake.shell | Should -BeNullOrEmpty
        }
    }

    It 'refuses as its first device action when the owner has a folder on kestrel-api37, and touches nothing' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
        Mock Get-KestrelPackageNames { @('dev.kestrel') }
        Mock Read-OwnerFolderAnswer { 'store=a1 memory=b2 settings=c3 ownerFolder=present' }
        Mock Invoke-SettingsCommand { throw 'no device command may run' }

        { & $spike -Serial emulator-5554 } | Should -Throw '*unchosen on kestrel-api37*'

        Join-Path $root 'build\spike-s11-emulator-5554.txt' | Should -Not -Exist
    }
}
