# The test AVDs of Kestrel and what each may run: the one registry that the scripts and :tools:eval read
# (scripts\lib\test-avds.json). Dot-source this file; scripts\lib\Kestrel.ps1 does.
#
# Each AVD has a role:
#   owner  kestrel-api37, which holds the owner's own Google account and Kestrel's Copilot profile. A run that needs
#          them (a live series, a check of the owner's data, the A71 sittings) runs only there.
#   clean  an AVD that never holds a Google account or a Copilot profile: kestrel-api37b, kestrel-api37's twin for
#          parallel work, and kestrel-release-test. No script signs anything in there, and the guards refuse a run on
#          it while it holds either (Assert-CleanAvd in scripts\lib\DeviceGuard.ps1).
# A disposable AVD, kestrel-release-test, exists only while the script that makes it runs (scripts\upgrade-test.ps1, which
# makes it and deletes it): no other script uses it, so Assert-TestDevice and :tools:eval refuse it, and
# scripts\create-avd.ps1 does not make it.
# A run states what it needs (Assert-TestDevice -Needs): 'owner' accepts only the owner's AVD, 'clean' any test AVD,
# because a run that needs none of the owner's data runs on his AVD too. The phones are no AVDs, and -Needs leaves them
# as they were. docs\testing.md ("The test AVDs") lists which suite needs what.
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
$TestAvdRoles = @('owner', 'clean')
# The emulator's console ports are the even numbers from 5554 to 5682, and its adb port is the next one.
$EmulatorPortRange = @(5554, 5682)

function Assert-KestrelEmulatorRevision([string]$Properties) {
    $match = Select-String -LiteralPath $Properties -Pattern '^Pkg\.Revision\s*=\s*(\S+)\s*$'
    if (@($match).Count -ne 1) { throw "Cannot determine the emulator revision from $Properties." }
    $revision = $match.Matches[0].Groups[1].Value
    if ($revision -cne $TestAvdRegistry.emulator.revision) {
        throw "Installed emulator $revision differs from the required $($TestAvdRegistry.emulator.revision) in $TestAvdsFile. No AVD was changed."
    }
}

# Checks the registry's entries ($Entries, as ConvertFrom-Json reads the file's 'avds') and returns them as objects with
# Name, Role, Port ($null without a fixed port), Disposable and Locks (file names). Throws with the reason when an entry is
# incomplete, a name, a port or a lock comes twice, a role is unknown, a port is not an emulator's console port, a lock
# is not a plain file name, or the registry has not exactly one owner's AVD.
function ConvertFrom-TestAvdEntries($Entries) {
    $avds = @(foreach ($entry in @($Entries)) {
            $name = "$($entry.name)"
            if ($name -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._-]*$') { throw "The test AVD '$name' in $TestAvdsFile has no valid name." }
            if ("$($entry.role)" -cnotin $TestAvdRoles) { throw "The test AVD $name has the role '$($entry.role)', not one of: $($TestAvdRoles -join ', ')." }
            $port = $null
            if ($null -ne $entry.port) {
                $port = [int]$entry.port
                if ($port -lt $EmulatorPortRange[0] -or $port -gt $EmulatorPortRange[1] -or $port % 2 -ne 0) {
                    throw "The test AVD $name has the port $port, which is not an emulator's console port (an even number from $($EmulatorPortRange[0]) to $($EmulatorPortRange[1]))."
                }
            }
            $locks = @($entry.locks | Where-Object { $null -ne $_ } | ForEach-Object { "$_" })
            foreach ($lock in $locks) {
                if ($lock -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._-]*\.lock$') { throw "The test AVD $name has the lock '$lock', which is not a file name that ends with .lock." }
            }
            if ($entry.disposable -isnot [bool]) { throw "The test AVD $name does not say whether it is disposable (true or false)." }
            [pscustomobject]@{ Name = $name; Role = "$($entry.role)"; Port = $port; Disposable = $entry.disposable; Locks = $locks }
        })
    foreach ($field in 'Name', 'Port') {
        $twice = @($avds | Where-Object { $null -ne $_.$field } | Group-Object -Property $field -CaseSensitive | Where-Object { $_.Count -gt 1 })
        if ($twice) { throw "The test AVDs in $TestAvdsFile share the $($field.ToLowerInvariant()) $($twice[0].Name)." }
    }
    $twice = @($avds | ForEach-Object { $_.Locks } | Group-Object | Where-Object { $_.Count -gt 1 })
    if ($twice) { throw "The test AVDs in $TestAvdsFile share the lock $($twice[0].Name)." }
    $owners = @($avds | Where-Object { $_.Role -ceq 'owner' })
    if ($owners.Count -ne 1) { throw "The test AVDs in $TestAvdsFile have $($owners.Count) owner's AVDs, not 1." }
    if ($owners[0].Disposable) { throw "The owner's AVD $($owners[0].Name) holds his data, so it cannot be disposable." }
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

# Whether an AVD of the role $Role may serve a run that needs $Needs: an owner's run only on the owner's AVD, a clean
# run on any test AVD.
function Test-AvdServesNeed([string]$Role, [ValidateSet('owner', 'clean')][string]$Needs) {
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
