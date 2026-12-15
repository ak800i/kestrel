# Tests of scripts\lib\TestAvds.ps1, the registry of the test AVDs, and of the per-AVD locks of scripts\lib\Session.ps1.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"

    # An entry of the registry as ConvertFrom-Json reads it.
    function New-Entry([string]$Name, [string]$Role = 'clean', $Port = $null, $Disposable = $false, [string[]]$Locks = @()) {
        [pscustomobject]@{ name = $Name; role = $Role; port = $Port; disposable = $Disposable; locks = $Locks }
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
        $existing = Get-KestrelAvdSettings
        $existing['hw.cpu.ncore'] | Should -BeExactly '3'
        $existing['hw.ramSize'] | Should -BeExactly '2048'
        $existing['hw.keyboard'] | Should -BeExactly 'no'
        $existing.Contains('disk.dataPartition.size') | Should -BeFalse
        (Get-KestrelAvdSettings -New)['disk.dataPartition.size'] | Should -BeExactly '8G'
    }

    It 'has the owner''s AVD kestrel-api37 without a fixed port, its clean twin kestrel-api37b on a fixed one, and the disposable kestrel-release-test' {
        $avds = @(Get-TestAvds)
        @($avds | ForEach-Object { "$($_.Name) $($_.Role) $($_.Port) $($_.Disposable)" }) |
            Should -Be @('kestrel-api37 owner  False', 'kestrel-api37b clean 5560 False', 'kestrel-release-test clean 5580 True')
        (Get-OwnerAvd).Name | Should -BeExactly 'kestrel-api37'
        @(Get-SharedTestAvds | ForEach-Object Name) | Should -Be @('kestrel-api37', 'kestrel-api37b')
        Get-SharedTestAvd -Name 'kestrel-release-test' | Should -BeNullOrEmpty
        Get-TestAvd -Name 'KESTREL-API37' | Should -BeNullOrEmpty
    }

    It 'lets an owner''s run use only the owner''s AVD, and a clean run every AVD' {
        Test-AvdServesNeed -Role owner -Needs owner | Should -BeTrue
        Test-AvdServesNeed -Role clean -Needs owner | Should -BeFalse
        Test-AvdServesNeed -Role owner -Needs clean | Should -BeTrue
        Test-AvdServesNeed -Role clean -Needs clean | Should -BeTrue
    }

    It 'refuses a registry without exactly one owner''s AVD, or with a disposable one' {
        { ConvertFrom-TestAvdEntries @((New-Entry 'a'), (New-Entry 'b')) } | Should -Throw "*have 0 owner's AVDs, not 1."
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner), (New-Entry 'b' owner)) } | Should -Throw "*have 2 owner's AVDs, not 1."
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner -Disposable $true)) } | Should -Throw "The owner's AVD a holds his data, so it cannot be disposable."
    }

    It 'refuses an unknown role, a port that is no emulator''s console port, a lock that is no plain file name, and a missing disposable' {
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' 'shared')) } | Should -Throw "The test AVD a has the role 'shared', not one of: owner, clean."
        foreach ($port in 5553, 5555, 5684) {
            { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner -Port $port)) } | Should -Throw "The test AVD a has the port $port, which is not an emulator's console port*"
        }
        { ConvertFrom-TestAvdEntries @((New-Entry 'a' owner -Locks '..\x.lock')) } | Should -Throw "*has the lock '..\x.lock', which is not a file name that ends with .lock."
        { ConvertFrom-TestAvdEntries @([pscustomobject]@{ name = 'a'; role = 'owner'; port = $null; locks = @() }) } | Should -Throw '*does not say whether it is disposable*'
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
