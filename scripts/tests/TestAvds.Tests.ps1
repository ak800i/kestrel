# Tests of scripts\lib\TestAvds.ps1, the registry of the test AVDs, and of the per-AVD locks of scripts\lib\Session.ps1.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"

    # An entry of the registry as ConvertFrom-Json reads it.
    function New-Entry([string]$Name, [string]$Role = 'clean', $Port = $null, $Disposable = $false, [string[]]$Locks = @(), $GrpcPort = $null, $Hardware = $null) {
        $entry = [pscustomobject]@{ name = $Name; role = $Role; port = $Port; disposable = $Disposable; locks = $Locks }
        if ($null -ne $GrpcPort) { $entry | Add-Member NoteProperty grpcPort $GrpcPort }
        if ($null -ne $Hardware) { $entry | Add-Member NoteProperty hardware $Hardware }
        $entry
    }
}

Describe 'The registry of the test AVDs' {
    It 'rejects a different installed emulator revision, even when it is newer' {
        $metadata = Join-Path $TestDrive 'source.properties'
        Set-Content -LiteralPath $metadata -Value 'Pkg.Revision=100.1.1'
        { Assert-KestrelEmulatorRevision $metadata } | Should -Throw '*100.1.1*required*'
        Set-Content -LiteralPath $metadata -Value "Pkg.Revision=$($TestAvdRegistry.emulator.revision)"
        { Assert-KestrelEmulatorRevision $metadata } | Should -Not -Throw
    }

    It 'registers one emulator archive with a SHA-256 for each host' {
        foreach ($hostName in 'windows', 'linux') {
            $archive = Get-KestrelEmulatorArchive -HostName $hostName
            $archive.File | Should -BeExactly "emulator-$($hostName)_x64-$($TestAvdRegistry.emulator.build).zip"
            $archive.Url | Should -BeExactly "https://dl.google.com/android/repository/$($archive.File)"
            $archive.Sha256 | Should -Match '^[0-9a-f]{64}$'
        }
        { Get-KestrelEmulatorArchive -HostName 'darwin' } | Should -Throw '*darwin*'
    }

    It 'uses the registered hardware for both an existing and a newly created AVD without resizing existing data' {
        . "$PSScriptRoot/ScriptLibrary.ps1"
        $root = Join-Path $TestDrive 'hardware'
        Copy-ScriptLibrary -Root $root
        $file = Join-Path $root 'scripts/lib/test-avds.json'
        $registry = Get-Content -Raw -LiteralPath $file | ConvertFrom-Json
        $registry | Add-Member -Force NoteProperty hardware ([pscustomobject]@{
                cpus = 3; ramMB = 2048; keyboard = 'no'; dataPartition = '8G'
            })
        $registry | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $file
        . (Join-Path $root 'scripts/lib/Kestrel.ps1')
        $owner = ConvertFrom-TestAvdEntries $TestAvdRegistry.avds | Where-Object Name -CEQ 'kestrel-api37'
        $existing = Get-KestrelAvdSettings -Avd $owner
        $existing['hw.cpu.ncore'] | Should -BeExactly '3'
        $existing['hw.ramSize'] | Should -BeExactly '2048'
        $existing['hw.keyboard'] | Should -BeExactly 'no'
        $existing.Contains('disk.dataPartition.size') | Should -BeFalse
        (Get-KestrelAvdSettings -Avd $owner -New)['disk.dataPartition.size'] | Should -BeExactly '8G'
    }

    It 'makes kestrel-aw from its own image and profile with hw.audioInput=no, and the owner''s AVD exactly as before' {
        $owner = Get-TestAvd -Name kestrel-api37
        $aw = Get-TestAvd -Name kestrel-aw
        $ownerSettings = Get-KestrelAvdSettings -Avd $owner -New
        @($ownerSettings.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) |
            Should -Be @('hw.ramSize=4096', 'hw.keyboard=yes', 'hw.cpu.ncore=6', 'disk.dataPartition.size=16G')
        @((Get-KestrelAvdSettings -Avd $aw).GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) |
            Should -Be @('hw.ramSize=4096', 'hw.keyboard=yes', 'hw.cpu.ncore=6', 'hw.audioInput=no')
        $androidHome = $env:ANDROID_HOME
        $env:ANDROID_HOME = Join-Path $TestDrive 'sdk'
        try {
            Get-KestrelAvdImageFolder -Avd $aw | Should -BeExactly (Join-Path $env:ANDROID_HOME 'system-images\android-33\google_apis\x86_64')
            Get-KestrelAvdImageFolder -Avd $owner | Should -BeExactly (Join-Path $env:ANDROID_HOME ($TestAvdRegistry.image -replace ';', '\'))
            $avdManager = Join-Path $env:ANDROID_HOME "cmdline-tools/latest/bin/$(Get-HostProgramName avdmanager '.bat')"
            New-Item -ItemType Directory -Path (Split-Path $avdManager) -Force | Out-Null
            if ($avdManager.EndsWith('.bat')) {
                Set-Content -LiteralPath $avdManager -Value '@echo created %*' -Encoding ascii
            } else {
                Set-Content -LiteralPath $avdManager -Value "#!/bin/sh`necho created `"`$*`"" -Encoding ascii
                chmod +x $avdManager
            }
            New-KestrelImageAvd -Avd $aw | Should -BeExactly 'created create avd --name kestrel-aw --package system-images;android-33;google_apis;x86_64 --device pixel_6'
            New-KestrelImageAvd -Avd $owner -Extra '--sdcard', '512M' |
                Should -BeExactly "created create avd --name kestrel-api37 --package $($TestAvdRegistry.image) --device $($TestAvdRegistry.profile) --sdcard 512M"
        } finally {
            $env:ANDROID_HOME = $androidHome
        }
    }

    It 'has the owner''s AVD kestrel-api37 without a fixed port, its clean twin kestrel-api37b on a fixed one, the benchmark AVDs kestrel-aw, kestrel-aw2 and kestrel-aw3, and the disposable kestrel-release-test' {
        $avds = @(Get-TestAvds)
        @($avds | ForEach-Object { "$($_.Name) $($_.Role) $($_.Port) $($_.Disposable)" }) |
            Should -Be @('kestrel-api37 owner  False', 'kestrel-api37b clean 5560 False', 'kestrel-aw benchmark 5570 False', 'kestrel-aw2 benchmark 5572 False',
                'kestrel-aw3 benchmark 5574 False', 'kestrel-release-test clean 5580 True')
        (Get-OwnerAvd).Name | Should -BeExactly 'kestrel-api37'
        (Get-BenchmarkAvd).Name | Should -BeExactly 'kestrel-aw'
        (Get-BenchmarkAvd -Name kestrel-aw3).Port | Should -Be 5574
        Get-BenchmarkAvd -Name kestrel-api37b | Should -BeNullOrEmpty
        @(Get-BenchmarkAvds | ForEach-Object Name) | Should -Be @('kestrel-aw', 'kestrel-aw2', 'kestrel-aw3')
        @(Get-SharedTestAvds | ForEach-Object Name) | Should -Be @('kestrel-api37', 'kestrel-api37b', 'kestrel-aw', 'kestrel-aw2', 'kestrel-aw3')
        Get-SharedTestAvd -Name 'kestrel-release-test' | Should -BeNullOrEmpty
        Get-TestAvd -Name 'KESTREL-API37' | Should -BeNullOrEmpty
    }

    It 'gives kestrel-aw its own image, profile, gRPC port, lock and merged hardware, and the other AVDs the shared ones' {
        $aw = Get-TestAvd -Name kestrel-aw
        $aw.Image | Should -BeExactly 'system-images;android-33;google_apis;x86_64'
        $aw.Profile | Should -BeExactly 'pixel_6'
        $aw.GrpcPort | Should -Be 8554
        $aw.Locks | Should -Be @('emulator-kestrel-aw.lock')
        $aw.Hardware.audioInput | Should -BeExactly 'no'
        $aw.Hardware.cpus | Should -Be $TestAvdRegistry.hardware.cpus
        $aw.Hardware.ramMB | Should -Be $TestAvdRegistry.hardware.ramMB
        $aw.Hardware.keyboard | Should -BeExactly $TestAvdRegistry.hardware.keyboard
        foreach ($name in 'kestrel-api37', 'kestrel-api37b', 'kestrel-release-test') {
            $avd = Get-TestAvd -Name $name
            $avd.Image | Should -BeExactly $TestAvdRegistry.image
            $avd.Profile | Should -BeExactly $TestAvdRegistry.profile
            $avd.GrpcPort | Should -BeNullOrEmpty
            @($avd.Hardware.Keys) | Should -Be @($TestAvdRegistry.hardware.PSObject.Properties.Name)
        }
    }

    It 'makes kestrel-aw2 and kestrel-aw3 clones of kestrel-aw, with its image, profile and hardware, and their own ports and locks' {
        $aw = Get-TestAvd -Name kestrel-aw
        $aw.CloneOf | Should -BeNullOrEmpty
        foreach ($clone in @(@{ Name = 'kestrel-aw2'; Grpc = 8556 }, @{ Name = 'kestrel-aw3'; Grpc = 8558 })) {
            $avd = Get-TestAvd -Name $clone.Name
            $avd.CloneOf | Should -BeExactly 'kestrel-aw'
            $avd.Image | Should -BeExactly $aw.Image
            $avd.Profile | Should -BeExactly $aw.Profile
            $avd.GrpcPort | Should -Be $clone.Grpc
            $avd.Locks | Should -Be @("emulator-$($clone.Name).lock")
            ($avd.Hardware | ConvertTo-Json -Compress) | Should -BeExactly ($aw.Hardware | ConvertTo-Json -Compress)
        }
    }

    It 'refuses a clone of an AVD that the registry does not name, of another role, of a clone, or with its own image, profile or hardware' {
        $owner = New-Entry 'o' owner
        $aw = New-Entry 'b' benchmark -Port 5570 -GrpcPort 8554
        function New-Clone([string]$Of, [string]$Role = 'benchmark', [hashtable]$Own = @{}) {
            $clone = New-Entry 'b2' $Role -Port 5572 -GrpcPort $(if ($Role -ceq 'benchmark') { 8556 })
            $clone | Add-Member NoteProperty cloneOf $Of
            foreach ($key in $Own.Keys) { $clone | Add-Member NoteProperty $key $Own[$key] }
            $clone
        }
        { ConvertFrom-TestAvdEntries @($owner, $aw, (New-Clone 'zoran')) } | Should -Throw 'The test AVD b2 is a clone of zoran, which is no test AVD of the registry with its own system image.'
        { ConvertFrom-TestAvdEntries @($owner, $aw, (New-Clone 'o' clean)) } | Should -Throw 'The test AVD b2 is a clone of o, whose role owner is not its role clean.'
        $third = New-Entry 'b3' benchmark -Port 5574 -GrpcPort 8558
        $third | Add-Member NoteProperty cloneOf 'b2'
        { ConvertFrom-TestAvdEntries @($owner, $aw, (New-Clone 'b'), $third) } | Should -Throw 'The test AVD b3 is a clone of b2, which is no test AVD of the registry with its own system image.'
        foreach ($own in @(@{ image = 'x' }, @{ profile = 'pixel_9' }, @{ hardware = [pscustomobject]@{ cpus = 2 } })) {
            { ConvertFrom-TestAvdEntries @($owner, $aw, (New-Clone 'b' -Own $own)) } | Should -Throw "The test AVD b2 is a clone of b, so it takes b's image, profile and hardware and names none of its own."
        }
        @(ConvertFrom-TestAvdEntries @($owner, $aw, (New-Clone 'b'))).Count | Should -Be 3
    }

    It 'lets an owner''s run use only the owner''s AVD, a clean run every AVD but the benchmark AVD, and a benchmark run only the benchmark AVD' -ForEach @(
        @{ Role = 'owner'; Needs = 'owner'; Serves = $true }
        @{ Role = 'owner'; Needs = 'clean'; Serves = $true }
        @{ Role = 'owner'; Needs = 'benchmark'; Serves = $false }
        @{ Role = 'clean'; Needs = 'owner'; Serves = $false }
        @{ Role = 'clean'; Needs = 'clean'; Serves = $true }
        @{ Role = 'clean'; Needs = 'benchmark'; Serves = $false }
        @{ Role = 'benchmark'; Needs = 'owner'; Serves = $false }
        @{ Role = 'benchmark'; Needs = 'clean'; Serves = $false }
        @{ Role = 'benchmark'; Needs = 'benchmark'; Serves = $true }
    ) {
        Test-AvdServesNeed -Role $Role -Needs $Needs | Should -Be $Serves
    }

    It 'refuses a gRPC port out of range, twice, on a role but benchmark, missing on a benchmark AVD, a benchmark AVD without a fixed port, and a disposable one' {
        $owner = New-Entry 'o' owner
        foreach ($port in 1023, 65536) {
            { ConvertFrom-TestAvdEntries @($owner, (New-Entry 'b' benchmark -Port 5570 -GrpcPort $port)) } | Should -Throw "The test AVD b has the gRPC port $port, which is not a port from 1024 to 65535."
        }
        { ConvertFrom-TestAvdEntries @($owner, (New-Entry 'c' clean -GrpcPort 8554)) } | Should -Throw 'The test AVD c has a gRPC port, which only a benchmark AVD has.'
        { ConvertFrom-TestAvdEntries @($owner, (New-Entry 'b' benchmark -Port 5570)) } | Should -Throw 'The benchmark AVD b has no gRPC port, which AndroidWorld needs.'
        { ConvertFrom-TestAvdEntries @($owner, (New-Entry 'b' benchmark -GrpcPort 8554)) } | Should -Throw 'The benchmark AVD b has no fixed port, which AndroidWorld''s runner connects to.'
        { ConvertFrom-TestAvdEntries @($owner, (New-Entry 'b' benchmark -Port 5570 -GrpcPort 8554), (New-Entry 'b2' benchmark -Port 5572 -GrpcPort 8554)) } | Should -Throw '*share the gRPC port 8554.'
        { ConvertFrom-TestAvdEntries @($owner, (New-Entry 'b' benchmark -Port 5570 -GrpcPort 8554 -Disposable $true)) } | Should -Throw 'The benchmark AVD b holds the owner''s Copilot profile and AndroidWorld''s apps, so it cannot be disposable.'
        @(ConvertFrom-TestAvdEntries @($owner, (New-Entry 'b' benchmark -Port 5570 -GrpcPort 8554), (New-Entry 'b2' benchmark -Port 5572 -GrpcPort 8556))).Count | Should -Be 3
    }

    It 'refuses an unknown hardware key in an entry, and merges the known ones over the shared block' {
        { ConvertFrom-TestAvdEntries @((New-Entry 'o' owner -Hardware ([pscustomobject]@{ microphone = 'no' }))) } | Should -Throw "The test AVD o changes the hardware key 'microphone', which is not one of: *audioInput*."
        $merged = (ConvertFrom-TestAvdEntries @((New-Entry 'o' owner -Hardware ([pscustomobject]@{ ramMB = 2048 })))).Hardware
        $merged.ramMB | Should -Be 2048
        $merged.cpus | Should -Be $TestAvdRegistry.hardware.cpus
    }

    It 'refuses a registry without exactly one owner''s AVD, or with a disposable one' {
        { ConvertFrom-TestAvdEntries @((New-Entry 'a'), (New-Entry 'b')) } | Should -Throw "*have 0 owner's AVDs, not 1."
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner), (New-Entry 'b' owner)) } | Should -Throw "*have 2 owner's AVDs, not 1."
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner -Disposable $true)) } | Should -Throw "The owner's AVD a holds his data, so it cannot be disposable."
    }

    It 'refuses an unknown role, a port that is no emulator''s console port, a lock that is no plain file name, and a missing disposable' {
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' 'shared')) } | Should -Throw "The test AVD a has the role 'shared', not one of: owner, clean, benchmark."
        foreach ($port in 5553, 5555, 5684) {
            { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner -Port $port)) } | Should -Throw "The test AVD a has the port $port, which is not an emulator's console port*"
        }
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner -Locks '..\x.lock')) } | Should -Throw "*has the lock '..\x.lock', which is not a file name that ends with .lock."
        { ConvertFrom-TestAvdEntries @([pscustomobject]@{ name = 'a'; role = 'owner'; port = $null; locks = @() }) } | Should -Throw '*does not say whether it is disposable*'
    }

    It 'gives a role the device test classes of the registry''s connectedTests, every test to a role that they do not name, and refuses a bad entry' {
        Get-RoleConnectedTests -Role benchmark | Should -BeExactly @('dev.kestrel.app.screen.OwnActionsTest')
        Get-RoleConnectedTests -Role owner | Should -BeNullOrEmpty
        { ConvertFrom-RoleConnectedTests ([pscustomobject]@{ shared = @('a.B') }) } | Should -Throw "The registry's connectedTests name the role 'shared', not one of: owner, clean, benchmark."
        { ConvertFrom-RoleConnectedTests ([pscustomobject]@{ benchmark = @() }) } | Should -Throw "The registry's connectedTests give the role benchmark no test class."
        { ConvertFrom-RoleConnectedTests ([pscustomobject]@{ benchmark = @('OwnActionsTest') }) } | Should -Throw "*'OwnActionsTest', which is no test class's full name."
    }

    It 'refuses a name, a port or a lock that two AVDs share' {
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner), (New-Entry 'a')) } | Should -Throw '*share the name a.'
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner -Port 5560), (New-Entry 'b' -Port 5560)) } | Should -Throw '*share the port 5560.'
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner -Locks 'x.lock'), (New-Entry 'b' -Locks 'x.lock')) } | Should -Throw '*share the lock x.lock.'
    }
}

Describe 'The scripts'' needs' {
    It 'asks, in a script that accepts a clean AVD, for no owner''s AVD at a later check of its device: <Name>' -ForEach @(
        foreach ($file in Get-ChildItem "$PSScriptRoot\..\*.ps1") { @{ Name = $file.Name; Path = $file.FullName } }
    ) {
        $tree = [System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$null, [ref]$null)
        $calls = @($tree.FindAll({
                    param($node)
                    $node -is [System.Management.Automation.Language.CommandAst] -and $node.GetCommandName() -eq 'Assert-TestDevice'
                }, $true))
        $clean = @($calls | Where-Object { $_.Extent.Text -match '-Needs\s+clean\b' })
        if ($clean.Count -eq 0) { return }
        # A check without -Needs asks for the owner's AVD, which would refuse the clean AVD that the script accepted.
        @($calls | Where-Object { $_.Extent.Text -notmatch '-Needs\s+clean\b' } | ForEach-Object { "line $($_.Extent.StartLineNumber): $($_.Extent.Text)" }) |
            Should -BeNullOrEmpty
    }

    It 'checks, in a script that accepts a clean AVD, that the AVD is clean, or names why not: <Name>' -ForEach @(
        foreach ($file in Get-ChildItem "$PSScriptRoot\..\*.ps1") { @{ Name = $file.Name; Path = $file.FullName } }
    ) {
        # The scripts that accept a clean AVD without checking it themselves, each with the reason.
        # hook.ps1 is none of them: it checks before every hook but the clean guard's own reads (Test-CleanGuardRead).
        $exempt = @{
            # :tools:eval checks a clean AVD before and after each command itself (CleanAvdGuard in tools\eval).
            'eval.ps1' = 'checked by :tools:eval'
        }
        $tree = [System.Management.Automation.Language.Parser]::ParseFile($Path, [ref]$null, [ref]$null)
        $commands = @($tree.FindAll({ param($node) $node -is [System.Management.Automation.Language.CommandAst] }, $true) | ForEach-Object { $_.GetCommandName() })
        $acceptsClean = @($tree.FindAll({
                    param($node)
                    $node -is [System.Management.Automation.Language.CommandAst] -and $node.GetCommandName() -eq 'Assert-TestDevice' -and
                    $node.Extent.Text -match '-Needs\s' -and $node.Extent.Text -notmatch '-Needs\s+owner\b'
                }, $true)).Count -gt 0
        if (-not $acceptsClean -or $exempt.ContainsKey($Name)) { return }
        $guarded = ($commands -contains 'Assert-CleanAvd') -or ($commands -contains 'Invoke-KestrelColdBoot') -or
            (($commands -contains 'Start-DeviceDataGuard') -and ($commands -contains 'Complete-DeviceDataGuard'))
        $guarded | Should -BeTrue -Because "$Name accepts a clean AVD, so it calls Assert-CleanAvd, or Start-DeviceDataGuard and Complete-DeviceDataGuard around its run, or is exempt with a reason"
    }
}

Describe 'The clone of a benchmark AVD' {
    BeforeEach {
        $avdHome = Join-Path $TestDrive "avd-$([guid]::NewGuid().ToString('N'))"
        $source = Join-Path $avdHome 'kestrel-aw.avd'
        # The disk, the SIM and the settings that a clone takes, and the state of the source's last run that it leaves.
        $kept = @('AVD.conf', 'cache.img', 'cache.img.qcow2', 'config.ini', 'encryptionkey.img', 'encryptionkey.img.qcow2', 'quickbootChoice.ini',
            'sdcard.img', 'sdcard.img.qcow2', 'userdata-qemu.img', 'userdata-qemu.img.qcow2', 'userdata.img', 'initrd',
            'modem_simulator/iccprofile_for_sim0.xml', 'data/misc/pstore/pstore.bin')
        $left = @('snapshots/default_boot/ram.img', 'multiinstance.lock', 'hardware-qemu.ini.lock/x', 'hardware-qemu.ini', 'emu-launch-params.txt',
            'emulator-user.ini', 'netsim.ini', 'tmpAdbCmds/x', 'read-snapshot.txt', 'bootcompleted.ini', 'version_num.cache', 'qemu-version.txt')
        foreach ($file in $kept + $left) {
            $path = Join-Path $source $file
            New-Item -ItemType Directory -Path (Split-Path $path) -Force | Out-Null
            [IO.File]::WriteAllText($path, "content of $file")
        }
        [IO.File]::WriteAllText((Join-Path $avdHome 'kestrel-aw.ini'), "avd.ini.encoding=UTF-8`npath=$source`npath.rel=avd\kestrel-aw.avd`ntarget=android-33`n")
        Mock Get-EmulatorProcess { }
    }

    It 'copies the source''s disk, SIM and settings, none of its last run''s state, and registers the clone with the emulator' {
        Copy-TestAvd -Avd (Get-TestAvd kestrel-aw2) -AvdHome $avdHome

        $clone = Join-Path $avdHome 'kestrel-aw2.avd'
        $files = @(Get-ChildItem -LiteralPath $clone -Recurse -File | ForEach-Object { $_.FullName.Substring($clone.Length + 1).Replace('\', '/') } | Sort-Object)
        $files | Should -Be @($kept | Sort-Object)
        foreach ($file in $kept) { Get-Content -Raw -LiteralPath (Join-Path $clone $file) | Should -BeExactly "content of $file" }
        Get-Content -LiteralPath (Join-Path $avdHome 'kestrel-aw2.ini') |
            Should -Be @('avd.ini.encoding=UTF-8', "path=$clone", 'path.rel=avd\kestrel-aw2.avd', 'target=android-33')
        @(Get-ChildItem -LiteralPath $avdHome -Name | Sort-Object) | Should -Be @('kestrel-aw.avd', 'kestrel-aw.ini', 'kestrel-aw2.avd', 'kestrel-aw2.ini')
    }

    It 'refuses an AVD that is no clone, a clone that exists, a missing source and a source that runs, and changes nothing' {
        { Copy-TestAvd -Avd (Get-TestAvd kestrel-aw) -AvdHome $avdHome } | Should -Throw 'kestrel-aw is no clone of another test AVD (cloneOf in *test-avds.json).'
        New-Item -ItemType Directory -Path (Join-Path $avdHome 'kestrel-aw3.avd') | Out-Null
        { Copy-TestAvd -Avd (Get-TestAvd kestrel-aw3) -AvdHome $avdHome } | Should -Throw "kestrel-aw3 exists already in $avdHome; it is cloned only when it does not exist."
        Remove-Item -LiteralPath $source -Recurse
        { Copy-TestAvd -Avd (Get-TestAvd kestrel-aw2) -AvdHome $avdHome } | Should -Throw "kestrel-aw does not exist in $avdHome*"
        Mock Get-EmulatorProcess { [pscustomobject]@{ ProcessId = 1 } } -ParameterFilter { $AvdName -ceq 'kestrel-aw' }
        { Copy-TestAvd -Avd (Get-TestAvd kestrel-aw2) -AvdHome $avdHome } | Should -Throw 'kestrel-aw runs; close it with scripts\stop-emulator.ps1 first, so that its disk is whole.'
        @(Get-ChildItem -LiteralPath $avdHome -Name | Sort-Object) | Should -Be @('kestrel-aw.ini', 'kestrel-aw3.avd')
    }
}

Describe 'The locks of the test AVDs' {
    BeforeEach {
        $folder = Join-Path $TestDrive "sdd-$([guid]::NewGuid().ToString('N'))"
    }

    It 'takes kestrel-api37''s lock with its older name emulator.lock, and gives both back' {
        Enter-AvdLock -AvdName kestrel-api37 -Folder $folder -Owner 'a task' | Should -BeTrue

        @(Get-ChildItem -LiteralPath $folder).Count | Should -Be 2
        Test-Path -LiteralPath (Join-Path $folder 'emulator-kestrel-api37.lock') | Should -BeTrue
        Test-Path -LiteralPath (Join-Path $folder 'emulator.lock') | Should -BeTrue
        Test-AvdLockHeld -AvdName kestrel-api37 -Folder $folder | Should -BeTrue
        Enter-AvdLock -AvdName kestrel-api37 -Folder $folder -Owner 'another task' | Should -BeFalse
        Test-AvdLockHeld -AvdName kestrel-api37b -Folder $folder | Should -BeFalse

        Exit-AvdLock -AvdName kestrel-api37 -Folder $folder
        @(Get-ChildItem -LiteralPath $folder) | Should -BeNullOrEmpty
    }

    It 'sees kestrel-api37 held by a task that took only emulator.lock, and leaves nothing of its own then' {
        New-Item -ItemType Directory -Path $folder | Out-Null
        [IO.File]::WriteAllText((Join-Path $folder 'emulator.lock'), 'avd-98')

        Test-AvdLockHeld -AvdName kestrel-api37 -Folder $folder | Should -BeTrue
        Enter-AvdLock -AvdName kestrel-api37 -Folder $folder -Owner 'a task' | Should -BeFalse

        @(Get-ChildItem -LiteralPath $folder | ForEach-Object Name) | Should -Be @('emulator.lock')
    }

    It 'holds the lock of each AVD apart, so that work on kestrel-api37b runs beside work on kestrel-api37' {
        Enter-AvdLock -AvdName kestrel-api37 -Folder $folder -Owner 'a task' | Should -BeTrue
        Enter-AvdLock -AvdName kestrel-api37b -Folder $folder -Owner 'another task' | Should -BeTrue

        $expected = '.superpowers/sdd/emulator-kestrel-api37.lock or .superpowers/sdd/emulator.lock'
        Format-AvdLockNames kestrel-api37 | Should -BeExactly $expected.Replace('/', [IO.Path]::DirectorySeparatorChar)
        { Get-AvdLockPaths -AvdName zoran -Folder $folder } | Should -Throw "zoran is not a test AVD of *test-avds.json."
    }
}

Describe 'The installation of the registered emulator' {
    BeforeAll {
        Add-Type -AssemblyName System.IO.Compression.FileSystem

        # An SDK whose emulator folder holds $Revision and a marker file.
        function New-Sdk([string]$Name, [string]$Revision = '1.0.0') {
            $sdk = Join-Path $TestDrive $Name
            New-Item -ItemType Directory -Path (Join-Path $sdk 'emulator') | Out-Null
            Set-Content -LiteralPath (Join-Path $sdk 'emulator/source.properties') -Value "Pkg.Revision=$Revision"
            Set-Content -LiteralPath (Join-Path $sdk 'emulator/old.txt') -Value 'old'
            $sdk
        }

        # An archive as Google publishes it, with a top-level emulator folder that holds $Revision.
        function New-EmulatorArchive([string]$Name, [string]$Revision) {
            $content = Join-Path $TestDrive "$Name-content"
            New-Item -ItemType Directory -Path (Join-Path $content 'emulator') | Out-Null
            Set-Content -LiteralPath (Join-Path $content 'emulator/source.properties') -Value "Pkg.Desc=Android Emulator`nPkg.Revision=$Revision"
            Set-Content -LiteralPath (Join-Path $content 'emulator/new.txt') -Value 'new'
            $zip = Join-Path $TestDrive "$Name.zip"
            [IO.Compression.ZipFile]::CreateFromDirectory($content, $zip)
            $zip
        }

        # The SDK's files and folders, relative to it, with / between names.
        function Get-SdkState([string]$Sdk) {
            $root = (Get-Item -LiteralPath $Sdk).FullName
            @(Get-ChildItem -LiteralPath $root -Recurse -Force | ForEach-Object { $_.FullName.Substring($root.Length + 1).Replace('\', '/') }) | Sort-Object
        }

        function Get-ArchiveSha256([string]$Zip) { (Get-FileHash -LiteralPath $Zip -Algorithm SHA256).Hash }
    }

    It 'refuses an archive whose SHA-256 differs before it extracts anything, and leaves the SDK unchanged' {
        $sdk = New-Sdk 'mismatch'
        $zip = New-EmulatorArchive 'mismatch' '37.3.10'
        $before = Get-SdkState $sdk
        { Install-KestrelEmulatorArchive -SdkRoot $sdk -Archive $zip -Sha256 ('0' * 64) -Revision '37.3.10' } |
            Should -Throw '*SHA-256*'
        Get-SdkState $sdk | Should -Be $before
    }

    It 'refuses an archive of another revision and leaves the SDK unchanged' {
        $sdk = New-Sdk 'revision'
        $zip = New-EmulatorArchive 'revision' '37.4.3'
        $before = Get-SdkState $sdk
        { Install-KestrelEmulatorArchive -SdkRoot $sdk -Archive $zip -Sha256 (Get-ArchiveSha256 $zip) -Revision '37.3.10' } |
            Should -Throw '*37.4.3*37.3.10*'
        Get-SdkState $sdk | Should -Be $before
    }

    It 'replaces the emulator folder and moves the previous one where asked' {
        $sdk = New-Sdk 'replace'
        $zip = New-EmulatorArchive 'replace' '37.3.10'
        $previous = Join-Path $TestDrive 'replace-previous'
        Install-KestrelEmulatorArchive -SdkRoot $sdk -Archive $zip -Sha256 (Get-ArchiveSha256 $zip) -Revision '37.3.10' -PreviousTo $previous
        Get-SdkState $sdk | Should -Be @('emulator', 'emulator/new.txt', 'emulator/source.properties')
        Get-EmulatorPackageRevision (Join-Path $sdk 'emulator/source.properties') | Should -BeExactly '37.3.10'
        Get-Content -LiteralPath (Join-Path $previous 'old.txt') | Should -BeExactly 'old'
    }

    It 'installs into an SDK that has no emulator yet' {
        $sdk = Join-Path $TestDrive 'empty'
        New-Item -ItemType Directory -Path $sdk | Out-Null
        $zip = New-EmulatorArchive 'empty' '37.3.10'
        Install-KestrelEmulatorArchive -SdkRoot $sdk -Archive $zip -Sha256 (Get-ArchiveSha256 $zip) -Revision '37.3.10'
        Get-SdkState $sdk | Should -Be @('emulator', 'emulator/new.txt', 'emulator/source.properties')
    }

    It 'downloads nothing when the SDK already has the registered revision' {
        $sdk = New-Sdk 'current' $TestAvdRegistry.emulator.revision
        $before = Get-SdkState $sdk
        Install-KestrelEmulator -SdkRoot $sdk -RepositoryUrl 'https://unreachable.invalid/'
        Get-SdkState $sdk | Should -Be $before
    }
}
