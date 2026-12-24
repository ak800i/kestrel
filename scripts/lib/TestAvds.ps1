# The test AVDs of Kestrel and what each may run: the one registry that the scripts and :tools:eval read
# (scripts\lib\test-avds.json). Dot-source this file; scripts\lib\Kestrel.ps1 does.
#
# Each AVD has a role:
#   owner      kestrel-api37, which holds the owner's own Google account and Kestrel's Copilot profile. A run that needs
#              them (a live series, a check of the owner's data, the A71 sittings) runs only there.
#   clean      an AVD that never holds a Google account or a Copilot profile: kestrel-api37b, kestrel-api37's twin for
#              parallel work, and kestrel-release-test. No script signs anything in there, and the guards refuse a run on
#              it while it holds either (Assert-CleanAvd in scripts\lib\DeviceGuard.ps1).
#   benchmark  kestrel-aw, the one AVD that runs Google's AndroidWorld (plan 9B): a Pixel 6 on Android 13 with a Google
#              APIs image, which AndroidWorld's setup roots, and the gRPC port of AndroidWorld's controller. It never holds
#              the owner's Google account; it holds one Copilot profile, which the owner signs in once with his own
#              hands and which no script removes (Assert-BenchmarkAvd). AndroidWorld wipes and seeds its apps and sets its
#              clock back, so it runs nothing else, and AndroidWorld runs nowhere else.
# A disposable AVD, kestrel-release-test, exists only while the script that makes it runs (scripts\upgrade-test.ps1, which
# makes it and deletes it): no other script uses it, so Assert-TestDevice and :tools:eval refuse it, and
# scripts\create-avd.ps1 does not make it.
# A run states what it needs (Assert-TestDevice -Needs): 'owner' accepts only the owner's AVD, 'clean' every test AVD but
# the benchmark AVD, because a run that needs none of the owner's data runs on his AVD too, and 'benchmark' only the
# benchmark AVD. A script that maintains every AVD, such as scripts\cold-boot.ps1, states more than one need and accepts an
# AVD that serves any of them. The phones are no AVDs, and -Needs leaves them as they were. docs\testing.md ("The test
# AVDs") lists which suite needs what.
# Each AVD is made from the registry's system image and device profile with its hardware block, unless its entry names its
# own image, profile or hardware keys (kestrel-aw), and the benchmark AVD has the gRPC port that the scripts' start gives
# its emulator (-grpc).
# Each AVD may have a fixed console port, so that its serial (emulator-<port>) does not depend on the order in which the
# emulators start; scripts\start-emulator.ps1 starts it there. The scripts still check an AVD by its name ('emu avd name'
# and ro.boot.qemu.avd_name), never by its serial alone. kestrel-api37 has none, as before: the emulator gives it the
# first free port from 5554 on, and zoran can have 5554 too.
# Each AVD has its lock files in the main worktree's .superpowers\sdd (Enter-AvdLock in scripts\lib\Session.ps1): its own,
# emulator-<name>.lock, first, then older names that the same lock had, which the holder takes too until every brief
# names the new one; kestrel-api37's is emulator.lock. kestrel-release-test has none, because only the upgrade test that
# makes it uses it.

$TestAvdsFile = Join-Path $PSScriptRoot 'test-avds.json'
$TestAvdRegistry = Get-Content -LiteralPath $TestAvdsFile -Raw | ConvertFrom-Json
$TestAvdRoles = @('owner', 'clean', 'benchmark')
# The emulator's console ports are the even numbers from 5554 to 5682, and its adb port is the next one.
$EmulatorPortRange = @(5554, 5682)
# The ports that a gRPC port of the emulator may have (an unprivileged TCP port).
$EmulatorGrpcPortRange = @(1024, 65535)
# The keys of the registry's hardware block, which an entry's own hardware may change.
$TestAvdHardwareKeys = @('cpus', 'ramMB', 'keyboard', 'dataPartition', 'sdCard', 'audioInput')

$EmulatorRepositoryUrl = 'https://dl.google.com/android/repository/'

# The revision that an emulator package's source.properties names.
function Get-EmulatorPackageRevision([string]$Properties) {
    $match = Select-String -LiteralPath $Properties -Pattern '^Pkg\.Revision\s*=\s*(\S+)\s*$'
    if (@($match).Count -ne 1) { throw "Cannot determine the emulator revision from $Properties." }
    $match.Matches[0].Groups[1].Value
}

function Assert-KestrelEmulatorRevision([string]$Properties) {
    $revision = Get-EmulatorPackageRevision $Properties
    if ($revision -cne $TestAvdRegistry.emulator.revision) {
        throw "Installed emulator $revision differs from the required $($TestAvdRegistry.emulator.revision) in $TestAvdsFile. No AVD was changed. Install the registered one with scripts\create-avd.ps1 (Install-KestrelEmulator) while no emulator runs."
    }
}

# The registry's emulator archive for the host $HostName (windows or linux; by default this computer's): File, Url, and
# Sha256 in lowercase. Throws for a host without a registered archive.
function Get-KestrelEmulatorArchive([string]$HostName) {
    if (-not $HostName) {
        $platform = [Runtime.InteropServices.RuntimeInformation]
        $os = [Runtime.InteropServices.OSPlatform]
        $HostName = if ($platform::IsOSPlatform($os::Windows)) { 'windows' } elseif ($platform::IsOSPlatform($os::Linux)) { 'linux' } else { 'another host' }
    }
    $entry = $TestAvdRegistry.emulator.archives.$HostName
    if (-not $entry) { throw "$TestAvdsFile registers no emulator archive for $HostName." }
    $file = "$($entry.file)"
    if ($file -cne "emulator-$($HostName)_x64-$($TestAvdRegistry.emulator.build).zip" -or "$($entry.sha256)" -notmatch '^[0-9a-fA-F]{64}$') {
        throw "$TestAvdsFile has no valid emulator archive for $HostName of build $($TestAvdRegistry.emulator.build)."
    }
    [pscustomobject]@{ File = $file; Url = $EmulatorRepositoryUrl + $file; Sha256 = "$($entry.sha256)".ToLowerInvariant() }
}

# Installs the emulator of the archive $Archive into the SDK $SdkRoot. It checks the archive's SHA-256 against $Sha256
# before it extracts anything, extracts it into a folder beside the SDK's emulator folder, checks that the extracted
# package is $Revision, and only then swaps the folders by renaming them, so that a refused or failed installation
# leaves the SDK as it was. The previous emulator folder is moved to $PreviousTo (on the SDK's volume, a folder that
# does not exist yet), or deleted without it.
function Install-KestrelEmulatorArchive([string]$SdkRoot, [string]$Archive, [string]$Sha256, [string]$Revision, [string]$PreviousTo) {
    $paths = $ExecutionContext.SessionState.Path
    $SdkRoot = $paths.GetUnresolvedProviderPathFromPSPath($SdkRoot)
    $Archive = $paths.GetUnresolvedProviderPathFromPSPath($Archive)
    if ($PreviousTo) { $PreviousTo = $paths.GetUnresolvedProviderPathFromPSPath($PreviousTo) }
    $actual = (Get-FileHash -LiteralPath $Archive -Algorithm SHA256).Hash
    if ($actual -ne $Sha256) { throw "The emulator archive $Archive has the SHA-256 $actual, not the registered $Sha256. The SDK was not changed." }
    if ($PreviousTo -and (Test-Path -LiteralPath $PreviousTo)) { throw "$PreviousTo exists already; the previous emulator is not moved over it. The SDK was not changed." }
    $target = Join-Path $SdkRoot 'emulator'
    $staging = Join-Path $SdkRoot ".emulator-staging-$([guid]::NewGuid().ToString('N'))"
    try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        # On Linux, .NET restores the archive's Unix permissions, such as the programs' execute bits.
        [IO.Compression.ZipFile]::ExtractToDirectory($Archive, $staging)
        $extracted = Join-Path $staging 'emulator'
        $properties = Join-Path $extracted 'source.properties'
        if (-not (Test-Path -LiteralPath $properties)) { throw "The emulator archive $Archive has no emulator/source.properties. The SDK was not changed." }
        $found = Get-EmulatorPackageRevision $properties
        if ($found -cne $Revision) { throw "The emulator archive $Archive holds the emulator $found, not the registered $Revision. The SDK was not changed." }
        $previous = $null
        if (Test-Path -LiteralPath $target) {
            $previous = Join-Path $staging 'previous'
            [IO.Directory]::Move($target, $previous)
        }
        try {
            [IO.Directory]::Move($extracted, $target)
        } catch {
            if ($previous) { [IO.Directory]::Move($previous, $target) }
            throw
        }
        if ($previous -and $PreviousTo) { [IO.Directory]::Move($previous, $PreviousTo) }
    } finally {
        if (Test-Path -LiteralPath $staging) { Remove-Item -LiteralPath $staging -Recurse -Force }
    }
}

# Makes the SDK $SdkRoot hold the registered emulator: when its emulator folder holds another revision or none, it
# downloads this host's registered archive from $RepositoryUrl beside the folder and installs it with
# Install-KestrelEmulatorArchive (the previous emulator goes to $PreviousTo, or is deleted). It refuses while a program of
# the SDK's emulator folder runs. It changes nothing when the registered revision is installed.
function Install-KestrelEmulator([string]$SdkRoot, [string]$PreviousTo, [string]$RepositoryUrl = $EmulatorRepositoryUrl) {
    $revision = $TestAvdRegistry.emulator.revision
    $target = Join-Path $SdkRoot 'emulator'
    $properties = Join-Path $target 'source.properties'
    if ((Test-Path -LiteralPath $properties) -and (Get-EmulatorPackageRevision $properties) -ceq $revision) {
        Write-Host "The emulator $revision is installed in $SdkRoot."
        return
    }
    if (Test-Path -LiteralPath $target) {
        $folder = (Get-Item -LiteralPath $target).FullName + [IO.Path]::DirectorySeparatorChar
        $running = @(Get-Process | Where-Object { $_.Path -and $_.Path.StartsWith($folder, [StringComparison]::OrdinalIgnoreCase) })
        if ($running) { throw "Programs of $target run ($(@($running | ForEach-Object { "$($_.Name) $($_.Id)" }) -join ', ')); close every emulator first. The SDK was not changed." }
    }
    $archive = Get-KestrelEmulatorArchive
    $download = Join-Path $SdkRoot ".$($archive.File).download"
    Write-Host "Installing the emulator $revision ($($archive.File)) into $SdkRoot."
    $progress = $ProgressPreference
    try {
        $ProgressPreference = 'SilentlyContinue'
        Invoke-WebRequest -Uri ($RepositoryUrl + $archive.File) -OutFile $download -UseBasicParsing
        Install-KestrelEmulatorArchive -SdkRoot $SdkRoot -Archive $download -Sha256 $archive.Sha256 -Revision $revision -PreviousTo $PreviousTo
    } finally {
        $ProgressPreference = $progress
        if (Test-Path -LiteralPath $download) { Remove-Item -LiteralPath $download -Force }
    }
    Assert-KestrelEmulatorRevision $properties
}

# The registry's hardware block merged with $Changes, an entry's own hardware keys, as an ordered table in the order of
# $TestAvdHardwareKeys. Throws, naming the AVD $Name, for a key that is not one of $TestAvdHardwareKeys.
function Merge-TestAvdHardware([string]$Name, $Changes) {
    $values = @{}
    foreach ($property in $TestAvdRegistry.hardware.PSObject.Properties) {
        if ($property.Name -cnotin $TestAvdHardwareKeys) { throw "$TestAvdsFile has the hardware key '$($property.Name)', which is not one of: $($TestAvdHardwareKeys -join ', ')." }
        $values[$property.Name] = $property.Value
    }
    if ($null -ne $Changes) {
        foreach ($property in $Changes.PSObject.Properties) {
            if ($property.Name -cnotin $TestAvdHardwareKeys) {
                throw "The test AVD $Name changes the hardware key '$($property.Name)', which is not one of: $($TestAvdHardwareKeys -join ', ')."
            }
            $values[$property.Name] = $property.Value
        }
    }
    $merged = [ordered]@{}
    foreach ($key in $TestAvdHardwareKeys) { if ($values.ContainsKey($key)) { $merged[$key] = $values[$key] } }
    $merged
}

# Checks the registry's entries ($Entries, as ConvertFrom-Json reads the file's 'avds') and returns them as objects with
# Name, Role, Port ($null without a fixed port), Disposable, Locks (file names), Image and Profile (the entry's own, or the
# registry's), GrpcPort ($null without one) and Hardware (the registry's block with the entry's own keys over it, as an
# ordered table). Throws with the reason when an entry is incomplete, a name, a port, a gRPC port or a lock comes twice, a
# role is unknown, a port is not an emulator's console port, a gRPC port is not from 1024 to 65535, an entry that is not
# the benchmark AVD has a gRPC port or the benchmark AVD has none, a hardware key is unknown, a lock is not a plain file
# name, or the registry has not exactly one owner's AVD, more than one benchmark AVD, or a disposable one of either.
function ConvertFrom-TestAvdEntries($Entries) {
    $avds = @(foreach ($entry in @($Entries)) {
            $name = "$($entry.name)"
            if ($name -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._-]*$') { throw "The test AVD '$name' in $TestAvdsFile has no valid name." }
            if ("$($entry.role)" -cnotin $TestAvdRoles) { throw "The test AVD $name has the role '$($entry.role)', not one of: $($TestAvdRoles -join ', ')." }
            $role = "$($entry.role)"
            $port = $null
            if ($null -ne $entry.port) {
                $port = [int]$entry.port
                if ($port -lt $EmulatorPortRange[0] -or $port -gt $EmulatorPortRange[1] -or $port % 2 -ne 0) {
                    throw "The test AVD $name has the port $port, which is not an emulator's console port (an even number from $($EmulatorPortRange[0]) to $($EmulatorPortRange[1]))."
                }
            }
            $grpcPort = $null
            $grpcProperty = $entry.PSObject.Properties['grpcPort']
            if ($grpcProperty -and $null -ne $grpcProperty.Value) {
                $grpcPort = [int]$grpcProperty.Value
                if ($grpcPort -lt $EmulatorGrpcPortRange[0] -or $grpcPort -gt $EmulatorGrpcPortRange[1]) {
                    throw "The test AVD $name has the gRPC port $grpcPort, which is not a port from $($EmulatorGrpcPortRange[0]) to $($EmulatorGrpcPortRange[1])."
                }
                if ($role -cne 'benchmark') { throw "The test AVD $name has a gRPC port, which only a benchmark AVD has." }
            } elseif ($role -ceq 'benchmark') {
                throw "The benchmark AVD $name has no gRPC port, which AndroidWorld needs."
            }
            if ($role -ceq 'benchmark' -and $null -eq $port) { throw "The benchmark AVD $name has no fixed port, which AndroidWorld's runner connects to." }
            $locks = @($entry.locks | Where-Object { $null -ne $_ } | ForEach-Object { "$_" })
            foreach ($lock in $locks) {
                if ($lock -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._-]*\.lock$') { throw "The test AVD $name has the lock '$lock', which is not a file name that ends with .lock." }
            }
            if ($entry.disposable -isnot [bool]) { throw "The test AVD $name does not say whether it is disposable (true or false)." }
            $image = $entry.PSObject.Properties['image']
            $deviceProfile = $entry.PSObject.Properties['profile']
            $hardware = $entry.PSObject.Properties['hardware']
            $cloneOf = $entry.PSObject.Properties['cloneOf']
            [pscustomobject]@{
                Name = $name; Role = $role; Port = $port; Disposable = $entry.disposable; Locks = $locks
                Image = $(if ($image -and $image.Value) { "$($image.Value)" } else { "$($TestAvdRegistry.image)" })
                Profile = $(if ($deviceProfile -and $deviceProfile.Value) { "$($deviceProfile.Value)" } else { "$($TestAvdRegistry.profile)" })
                GrpcPort = $grpcPort
                Hardware = Merge-TestAvdHardware -Name $name -Changes $(if ($hardware) { $hardware.Value })
                CloneOf = $(if ($cloneOf -and $cloneOf.Value) { "$($cloneOf.Value)" } else { $null })
                OwnSetup = [bool](($image -and $image.Value) -or ($deviceProfile -and $deviceProfile.Value) -or ($hardware -and $hardware.Value))
            }
        })
    # A clone (cloneOf) is a copy of another AVD's disk (Copy-TestAvd), so it takes that AVD's image, profile and hardware.
    foreach ($clone in @($avds | Where-Object { $_.CloneOf })) {
        $source = $avds | Where-Object { $_.Name -ceq $clone.CloneOf -and -not $_.CloneOf } | Select-Object -First 1
        if (-not $source) { throw "The test AVD $($clone.Name) is a clone of $($clone.CloneOf), which is no test AVD of the registry with its own system image." }
        if ($source.Role -cne $clone.Role) { throw "The test AVD $($clone.Name) is a clone of $($source.Name), whose role $($source.Role) is not its role $($clone.Role)." }
        if ($clone.OwnSetup) { throw "The test AVD $($clone.Name) is a clone of $($source.Name), so it takes $($source.Name)'s image, profile and hardware and names none of its own." }
        $clone.Image = $source.Image
        $clone.Profile = $source.Profile
        $clone.Hardware = $source.Hardware
    }
    foreach ($avd in $avds) { $avd.PSObject.Properties.Remove('OwnSetup') }
    foreach ($field in 'Name', 'Port') {
        $twice = @($avds | Where-Object { $null -ne $_.$field } | Group-Object -Property $field -CaseSensitive | Where-Object { $_.Count -gt 1 })
        if ($twice) { throw "The test AVDs in $TestAvdsFile share the $($field.ToLowerInvariant()) $($twice[0].Name)." }
    }
    $twice = @($avds | Where-Object { $null -ne $_.GrpcPort } | Group-Object -Property GrpcPort | Where-Object { $_.Count -gt 1 })
    if ($twice) { throw "The test AVDs in $TestAvdsFile share the gRPC port $($twice[0].Name)." }
    $twice = @($avds | ForEach-Object { $_.Locks } | Group-Object | Where-Object { $_.Count -gt 1 })
    if ($twice) { throw "The test AVDs in $TestAvdsFile share the lock $($twice[0].Name)." }
    $owners = @($avds | Where-Object { $_.Role -ceq 'owner' })
    if ($owners.Count -ne 1) { throw "The test AVDs in $TestAvdsFile have $($owners.Count) owner's AVDs, not 1." }
    if ($owners[0].Disposable) { throw "The owner's AVD $($owners[0].Name) holds his data, so it cannot be disposable." }
    foreach ($benchmark in @($avds | Where-Object { $_.Role -ceq 'benchmark' })) {
        if ($benchmark.Disposable) { throw "The benchmark AVD $($benchmark.Name) holds the owner's Copilot profile and AndroidWorld's apps, so it cannot be disposable." }
    }
    $avds
}

# The test AVDs of the registry, read once per process.
function Get-TestAvds {
    if (-not $script:TestAvdsRead) {
        $script:TestAvdsRead = @(ConvertFrom-TestAvdEntries $TestAvdRegistry.avds)
    }
    $script:TestAvdsRead
}

# The test AVD called exactly $Name, or $null when the registry has none, as for zoran.
function Get-TestAvd([string]$Name) {
    Get-TestAvds | Where-Object { $_.Name -ceq $Name } | Select-Object -First 1
}

# The test AVDs that the scripts share: all but the disposable ones.
function Get-SharedTestAvds { Get-TestAvds | Where-Object { -not $_.Disposable } }

# The shared test AVD called exactly $Name, or $null for a disposable one or one that the registry does not name.
function Get-SharedTestAvd([string]$Name) {
    Get-SharedTestAvds | Where-Object { $_.Name -ceq $Name } | Select-Object -First 1
}

# The owner's AVD, kestrel-api37: the one AVD that holds his Google account and Kestrel's Copilot profile.
function Get-OwnerAvd { Get-TestAvds | Where-Object { $_.Role -ceq 'owner' } }

# The benchmark AVDs, on which alone AndroidWorld runs, in the registry's order: kestrel-aw and its clones.
function Get-BenchmarkAvds { Get-TestAvds | Where-Object { $_.Role -ceq 'benchmark' } }

# The benchmark AVD called exactly $Name, or without a name the registry's first one, kestrel-aw; $null when there is none.
function Get-BenchmarkAvd([string]$Name) {
    Get-BenchmarkAvds | Where-Object { -not $Name -or $_.Name -ceq $Name } | Select-Object -First 1
}

# The benchmark AVD whose fixed console port the serial $Serial (emulator-<port>) names; throws for any other serial.
function Get-BenchmarkAvdOfSerial([string]$Serial) {
    $avd = Get-BenchmarkAvds | Where-Object { "emulator-$($_.Port)" -ceq $Serial } | Select-Object -First 1
    if (-not $avd) { throw "$Serial is the serial of no benchmark AVD ($(@(Get-BenchmarkAvds | ForEach-Object Name) -join ', '))." }
    $avd
}
# The names in an AVD's folder that a clone leaves out (Copy-TestAvd): the state of the source's last run, which the
# emulator writes again at each start (its launch parameters, its window, its Bluetooth address, its locks), and its
# Quick Boot snapshot, which no test AVD loads (cold starts only).
$AvdCloneLeftOut = @('snapshots', 'tmpAdbCmds', 'hardware-qemu.ini', 'emu-launch-params.txt', 'emulator-user.ini', 'netsim.ini',
    'read-snapshot.txt', 'bootcompleted.ini', 'version_num.cache', 'qemu-version.txt', '*.lock')

# Makes the clone $Avd (a test AVD with CloneOf) in the AVD folder $AvdHome from its source's disk: every file of the
# source's folder but $AvdCloneLeftOut, so its data partition with the apps, the profile and their keys, its SIM and its
# settings, copied into a folder beside it that is renamed to the clone's only when the copy is whole; then the clone's
# .ini with its own path. The qcow2 overlays name their base images by their file names, so they need no change. Refuses
# an AVD that is no clone, a clone that exists, a missing source, and a source that runs, whose disk would not be whole.
function Copy-TestAvd($Avd, [string]$AvdHome) {
    if (-not $Avd.CloneOf) { throw "$($Avd.Name) is no clone of another test AVD (cloneOf in $TestAvdsFile)." }
    $source = Join-Path $AvdHome "$($Avd.CloneOf).avd"
    $target = Join-Path $AvdHome "$($Avd.Name).avd"
    if (Test-Path -LiteralPath $target) { throw "$($Avd.Name) exists already in $AvdHome; it is cloned only when it does not exist." }
    if (Get-EmulatorProcess $Avd.CloneOf) { throw "$($Avd.CloneOf) runs; close it with scripts\stop-emulator.ps1 first, so that its disk is whole." }
    if (-not (Test-Path -LiteralPath $source)) { throw "$($Avd.CloneOf) does not exist in $AvdHome; make it with scripts\create-avd.ps1 -Name $($Avd.CloneOf) first." }
    $partial = "$target.partial"
    if (Test-Path -LiteralPath $partial) { Remove-Item -LiteralPath $partial -Recurse -Force }
    try {
        New-Item -ItemType Directory -Path $partial | Out-Null
        foreach ($item in Get-ChildItem -LiteralPath $source -Force) {
            if (@($AvdCloneLeftOut | Where-Object { $item.Name -like $_ }).Count -gt 0) { continue }
            Write-Host "Copying $($item.Name) of $($Avd.CloneOf)."
            Copy-Item -LiteralPath $item.FullName -Destination (Join-Path $partial $item.Name) -Recurse -Force
        }
        $ini = @(Get-Content -LiteralPath (Join-Path $AvdHome "$($Avd.CloneOf).ini") | ForEach-Object {
                if ($_ -like 'path=*') { "path=$target" } elseif ($_ -like 'path.rel=*') { "path.rel=avd\$($Avd.Name).avd" } else { $_ }
            })
        [IO.Directory]::Move($partial, $target)
    } finally {
        if (Test-Path -LiteralPath $partial) { Remove-Item -LiteralPath $partial -Recurse -Force }
    }
    [IO.File]::WriteAllText((Join-Path $AvdHome "$($Avd.Name).ini"), ($ini -join "`n") + "`n")
}

# Checks the registry's 'connectedTests' ($Value, as ConvertFrom-Json reads it): for each role that it names, the only
# device test classes that scripts\connected-test.ps1 runs on an AVD of that role, by their full names. A role that it does
# not name runs every device test. Returns a table from role to classes; throws for an unknown role, an empty list or a
# name that is no class's full name.
function ConvertFrom-RoleConnectedTests($Value) {
    $byRole = @{}
    if ($null -eq $Value) { return $byRole }
    foreach ($property in $Value.PSObject.Properties) {
        if ($property.Name -cnotin $TestAvdRoles) { throw "The registry's connectedTests name the role '$($property.Name)', not one of: $($TestAvdRoles -join ', ')." }
        $classes = @($property.Value | ForEach-Object { "$_" })
        if ($classes.Count -eq 0) { throw "The registry's connectedTests give the role $($property.Name) no test class." }
        foreach ($class in $classes) {
            if ($class -cnotmatch '^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*\.[A-Z][A-Za-z0-9_]*$') { throw "The registry's connectedTests give the role $($property.Name) '$class', which is no test class's full name." }
        }
        $byRole[$property.Name] = $classes
    }
    $byRole
}

# The only device test classes that scripts\connected-test.ps1 runs on an AVD of the role $Role (the registry's
# connectedTests), or $null when that role runs every device test.
function Get-RoleConnectedTests([string]$Role) {
    $listed = $TestAvdRegistry.PSObject.Properties['connectedTests']
    $byRole = ConvertFrom-RoleConnectedTests $(if ($listed) { $listed.Value })
    if ($byRole.ContainsKey($Role)) { $byRole[$Role] } else { $null }
}

# Whether an AVD of the role $Role may serve a run that needs $Needs: an owner's run only on the owner's AVD, a clean
# run on every test AVD but the benchmark AVD, and a benchmark run only on the benchmark AVD, which serves nothing else.
function Test-AvdServesNeed([string]$Role, [ValidateSet('owner', 'clean', 'benchmark')][string]$Needs) {
    if ($Role -ceq 'benchmark' -or $Needs -ceq 'benchmark') { return $Role -ceq $Needs }
    $Needs -ceq 'clean' -or $Role -ceq 'owner'
}

# Whether an emulator console's answer to 'avd name' names exactly $Name, and not, for example, $Name-old.
function Test-AvdNameAnswer($Answer, [string]$Name) { (ConvertFrom-AvdNameAnswer $Answer) -ceq $Name }

# The shared test AVD that an emulator console's answer to 'avd name' names, or $null for any other AVD.
function Get-AnsweredTestAvd($Answer) {
    $name = ConvertFrom-AvdNameAnswer $Answer
    if ($name) { Get-SharedTestAvd -Name $name }
}

# The paths of the lock files of the test AVD $AvdName in the folder $Folder: its own lock first, then its older names.
# Throws for an AVD that the registry does not name.
function Get-AvdLockPaths([string]$AvdName, [string]$Folder) {
    $avd = Get-TestAvd -Name $AvdName
    if (-not $avd) { throw "$AvdName is not a test AVD of $TestAvdsFile." }
    @($avd.Locks | ForEach-Object { Join-Path $Folder $_ })
}
