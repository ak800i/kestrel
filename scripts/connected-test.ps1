# Runs Gradle's connected (on-device) tests on one test device only, and keeps Kestrel and the owner's data on it. The tests
# need none of the owner's data (their stores are their own, and :app's OwnerStoreGuard keeps the owner's store), so they
# run on every test AVD: kestrel-api37, or a clean one such as kestrel-api37b (Assert-TestDevice -Needs clean; docs\testing.md,
# the test AVDs). On the benchmark AVD kestrel-aw, whose role the registry lets run only some device test classes
# (connectedTests in scripts\lib\test-avds.json: the touch probe OwnActionsTest), it runs only those, with the benchmark
# AVD's guard around them (Limit-ConnectedTests in scripts\lib\DeviceGuard.ps1).
# It accepts only connected test tasks, instrumentation arguments, '-x <task>' and a few flags that change only what
# Gradle prints and caches, and it always passes the Gradle properties with which the Android Gradle plugin leaves
# Kestrel installed after the tests and clears none of its data (Get-ConnectedTestArguments and $KestrelDataProperties
# in scripts\lib\DeviceGuard.ps1). It refuses every other argument. It runs the Gradle build of the repository that it
# belongs to, whatever the current folder is (Invoke-RepositoryGradle in scripts\lib\Repository.ps1).
# On a test AVD it first checks the emulator's setup and health (Assert-EmulatorHealthy in
# scripts\lib\DeviceGuard.ps1), and stops before any test with the advice to set it up when it does not run with its 6
# CPUs and -gpu swiftshader, to cold-boot it when it has degraded, or to wait for the job that runs there when it stays
# busy. On every device it then stops before any test when the repository's database version
# (core\privacy\database-version.txt) is older than that of the Kestrel there, or when that one is unknown
# (Assert-NoDatabaseDowngrade in scripts\lib\DeviceGuard.ps1), because :app's tests install the repository's Kestrel.
# On a clean AVD it leaves out the device tests marked OwnerOnly (:devicetest), which may hold a Copilot profile or a
# Google account for a moment, or need the owner's, and so run only on kestrel-api37 and the A71 (Add-OwnerOnlyExclusion).
# On a test AVD it passes the AVD's role from scripts\lib\test-avds.json as the instrumentation argument kestrelAvdRole,
# by which a device test that needs a test AVD decides where it runs (:devicetest's TestAvdRole.assumeServes), so that one
# rule decides, as for the scripts (Test-AvdServesNeed); on a phone it passes none, and those tests skip there.
# The device tests of :app that need some of Kestrel's permissions off ($NoGrantDeviceTests in scripts\lib\DeviceGuard.ps1:
# PermissionFlowTest the photos, GpsLocationTest location) run first, in a Gradle run of their own on :app with those
# permissions taken back, and the rest of the run after them, so that a test that grants a permission, such as
# AgentLocationTest, never makes them skip themselves (Get-ConnectedTestGroups, plan 9A). After each Gradle run, and at the
# end also when the tests fail, the script puts those permissions back as they were before the run, and it keeps the first
# run's results in :app's androidTest-results, under no-grant-first, beside those of the run after it.
# A Gradle run whose test runner failed on the device fails the run, also when Gradle ends with exit code 0: the Android
# Gradle plugin 9.5 says so only on its error stream, as when adb refuses to install an APK, such as an older Kestrel over
# a newer one, and then runs no test (Invoke-ConnectedTestGradle in scripts\lib\DeviceGuard.ps1).
# Before the tests it reads the device's state; afterwards, also when the tests fail or Ctrl+C interrupts them, it checks
# that the serial still names the test device, and then:
#   - on a clean AVD, it checks before the tests that the AVD holds no Google account and no Copilot profile of Kestrel's,
#     and stops before Gradle runs when it holds one, and checks it again afterwards (Start-DeviceDataGuard and
#     Complete-DeviceDataGuard in scripts\lib\DeviceGuard.ps1);
#   - on kestrel-api37, it checks what AGENTS.md asks for there: that the number of Google accounts in 'dumpsys account'
#     and Kestrel's profiles, as scripts\hook.ps1 provider-standin answers (the default profile's kind and ID, whether
#     its credential is stored, and the number of Copilot profiles), did not change, so that a profile that was
#     removed or replaced, or a credential that was deleted, fails the run. When Kestrel does not answer before the
#     tests, for example because it is not installed, the script says so and compares only the accounts; when it
#     answers in another form, as an older build does, the script stops before Gradle runs and says to install the
#     current debug build, because it could not compare the profiles afterwards. The hook starts Kestrel's process, so
#     this comes before Kestrel is stopped;
#   - it stops Kestrel ('am force-stop'), which stays stopped at the end, and puts back the device's accessibility
#     settings;
#   - it takes the permission DUMP back from the fixture app dev.kestrel.testapp, which one test gives it and takes back
#     itself, unless the test's process ended during the test (Revoke-ProbeDump);
#   - it checks that Kestrel was not uninstalled or installed again, either of which deletes Kestrel's data. Kestrel's
#     first-install time in 'dumpsys package' shows both, and nothing else: a 'pm clear', or a test that deletes
#     Kestrel's stores in its process, leaves the time as it was;
#   - it uninstalls each package that Gradle installed for the tests (the fixture app dev.kestrel.testapp and the test
#     APKs, such as dev.kestrel.test) and that was not installed before;
#   - it runs sync in Android, so that Gradle's installs and these uninstalls are on the device's disk (Invoke-DeviceSync
#     in scripts\lib\Kestrel.ps1); a sync that fails fails the run.
# A change of Kestrel's install or of the owner's data is written as an error that names it; the script does not try to
# bring data back. Every failed check ends the script with exit code 1, also when the tests passed. If the device check
# fails, or Ctrl+C interrupts the script while it puts the device back, it warns with the commands that do it by hand;
# if the device check fails, it puts nothing back. After Ctrl+C, it ends with exit code 1. ANDROID_SERIAL, which names
# the device for Gradle, gets the caller's value back at the end.
# The owner's store (plan 8H, Task 10): :app's OwnerStoreGuard keeps every row of Kestrel's store of customizations, as
# stored, in a snapshot around each device test, under the id that the script makes for each run and passes as the
# instrumentation argument kestrelRunId, and deletes it once the rows are back. Before Gradle's run, the script stops
# with exit code 1, changing nothing, when a snapshot that an earlier run left is there; right after Gradle's run, once
# Kestrel and any test that still runs are stopped, it puts back the snapshot of its own run, which only a test whose
# process ended can have left, and a snapshot that it put back, another run's or one that Kestrel could not put back
# fail the run (Complete-OwnerStoreSnapshot in scripts\lib\DeviceGuard.ps1). It never puts back another run's snapshot:
# the controller checks it, then puts it back with -RestoreOwnerStore <id>, which does only that and ends with exit
# code 0 when it put the snapshot back or there was none. A snapshot that Kestrel cannot read has a message of its own,
# because no run's id puts it back (Get-OwnerStoreLeftover in scripts\lib\DeviceGuard.ps1).
# Example: scripts\connected-test.ps1 -Serial emulator-5554 :core:privacy:connectedDebugAndroidTest
# Example: scripts\connected-test.ps1 -Serial emulator-5554 -RestoreOwnerStore 0123456789abcdef0123456789abcdef
[CmdletBinding(DefaultParameterSetName = 'Tests')]
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Serial,
    [Parameter(Mandatory = $true, ParameterSetName = 'Tests', ValueFromRemainingArguments = $true, Position = 1)][string[]]$Tasks,
    [Parameter(Mandatory = $true, ParameterSetName = 'RestoreOwnerStore')][string]$RestoreOwnerStore,
    [Nullable[int]]$WatchIntervalMinutes,
    [switch]$ProofInterval
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Session.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
# The watchdog of long device runs (scripts\lib\Watchdog.ps1) runs this script's work in a child process and watches it,
# also -RestoreOwnerStore.
if (-not (Test-WatchedRun)) { exit (Invoke-WatchedRun -Script $PSCommandPath -Parameters $PSBoundParameters -Serial $Serial -WatchIntervalMinutes $WatchIntervalMinutes -ProofInterval:$ProofInterval) }

if ($PSCmdlet.ParameterSetName -eq 'RestoreOwnerStore') {
    Assert-OwnerStoreRunId $RestoreOwnerStore
    Use-KestrelToolchain
    Assert-TestDevice -Serial $Serial -Needs clean, benchmark
    # Kestrel stops before and after, so that nothing writes the owner's store while it is put back and Kestrel ends stopped.
    & (Get-Adb) -s $Serial shell am force-stop dev.kestrel | Out-Null
    $result = Invoke-OwnerStoreRestore -Serial $Serial -Run $RestoreOwnerStore
    & (Get-Adb) -s $Serial shell am force-stop dev.kestrel | Out-Null
    switch ($result.Restored) {
        'yes' { Write-Host "Put back the owner's store snapshot of run $RestoreOwnerStore on $Serial ($($result.Rows) rows changed)."; exit 0 }
        'none' { Write-Host "There is no snapshot of the owner's store on $Serial."; exit 0 }
        'stale' { Write-Error -Message "The snapshot on $Serial is not of run $RestoreOwnerStore. $(Get-OwnerStoreLeftover $result.Run)" -ErrorAction Continue }
        default { Write-Error -Message "Kestrel on $Serial did not put back the snapshot of run $RestoreOwnerStore ($($result.Restored): $($result.Reason))." -ErrorAction Continue }
    }
    exit 1
}

# Each run's own id, under which :app's OwnerStoreGuard keeps the owner's store.
$runId = New-OwnerStoreRunId
Use-KestrelToolchain
Assert-TestDevice -Serial $Serial -Needs clean, benchmark
$acceptedAvd = Get-AcceptedTestAvd -Serial $Serial
# The device tests decide by the test AVD's role where they run (:devicetest's TestAvdRole); a phone has none.
# The Gradle runs, in their order (Get-ConnectedTestGroups): the device tests that need some of Kestrel's permissions off
# first, then the rest; Get-ConnectedTestArguments refuses a caller's argument before any of them.
$avdRole = if ($acceptedAvd) { $acceptedAvd.Role }
$null = Get-ConnectedTestArguments -Arguments $Tasks -RunId $runId -AvdRole $avdRole
# The registry may let a role run only some device tests (Get-RoleConnectedTests): the benchmark AVD runs only those.
$chosenTasks = if ($acceptedAvd) { @(Limit-ConnectedTests -Arguments $Tasks -Role $acceptedAvd.Role -AvdName $acceptedAvd.Name) } else { $Tasks }
$clean = Test-CleanAvdDevice -Serial $Serial
$groups = @(foreach ($group in Get-ConnectedTestGroups -Arguments $chosenTasks) {
    $gradleArguments = Get-ConnectedTestArguments -Arguments $group.Arguments -RunId $runId -AvdRole $avdRole
    # A clean AVD never holds a Copilot profile or a Google account, not even for one test, so the device tests that may
    # hold one for a moment, or that need the owner's (OwnerOnly), run only on the owner's AVD and the A71.
    if ($clean) { $gradleArguments = @(Add-OwnerOnlyExclusion -Arguments $gradleArguments) }
    [pscustomobject]@{ Arguments = $gradleArguments; Off = $group.Off }
})
if ($clean) {
    Write-Host ("$($acceptedAvd.Name) is a clean AVD, which never holds a Copilot profile or a Google account, so the device tests marked " +
        "$OwnerOnlyAnnotation are left out; they run on $((Get-OwnerAvd).Name) and the A71 (docs\testing.md, the test AVDs).")
}
# Plan 8D: the first device action: the owner's folder must be unchosen on kestrel-api37 (AGENTS.md), before anything that
# the tests change.
Assert-NoOwnerFolder -Serial $Serial
# A degraded kestrel-api37 would fail the tests for reasons that are not Kestrel's, so the tests do not start on it.
Assert-EmulatorHealthy -Serial $Serial
# :app's connected tests install the repository's Kestrel, which must not have an older database than the device's.
Assert-NoDatabaseDowngrade -Serial $Serial -BuildVersion (Get-RepositoryDatabaseVersion) -Build "the build of $(Get-RepositoryRoot)"
# Plan 8H, Task 10: a snapshot of the owner's store that an earlier run left is never put back by this run, which stops
# before any change; a Kestrel that does not answer, as one without plan 8H's Task 10, is noted and the run goes on.
$ownerStore = Get-OwnerStoreSnapshot -Serial $Serial
if ($ownerStore.State -eq 'Present') {
    Write-Error -Message (Get-OwnerStoreLeftover $ownerStore.Run) -ErrorAction Continue
    exit 1
}
if ($ownerStore.State -eq 'Unanswered') {
    Write-Warning "Kestrel on $Serial does not answer owner-store-state ($($ownerStore.Reason)), so the script could not check for a snapshot of the owner's store that an earlier run left."
}
# The device tests replace the list of enabled accessibility services, and Android then clears the shortcuts of the
# services that it turns off. So the accessibility settings are put back afterwards, even when the tests fail or are
# interrupted. If they cannot be read, the tests do not start.
$saved = Get-AccessibilitySettings -Serial $Serial
# Kestrel's first-install time and the test packages before the tests, on kestrel-api37 the owner's data, and on a clean
# AVD the check that it is clean. If they cannot be read, the tests do not start, because the script could then not compare
# them afterwards.
$packagesBefore = Get-KestrelPackageState -Serial $Serial
$dataGuard = Start-DeviceDataGuard -Serial $Serial
if ($dataGuard -and $dataGuard.Kind -ceq 'owner' -and -not $dataGuard.Before.Profiles) {
    Write-Warning "Could not read Kestrel's profiles on $Serial before the tests ($($dataGuard.Before.ProfilesUnread)), so the script compares only the Google accounts there."
}
# The states before the run of the permissions that the first Gradle run needs off, which the script puts back after each
# one. If they cannot be read, the tests do not start.
$groupPermissions = @($groups | ForEach-Object { $_.Off } | Select-Object -Unique)
$permissionsBefore = if ($groupPermissions) { Read-KestrelPermissionStates -Serial $Serial -Permissions $groupPermissions }
# The commands that put the device back by hand (Get-AccessibilityRestoreCommands): the list of services first, and
# they delete the list and the switch if these were not there before.
$byHand = @(Get-AccessibilityRestoreCommands -Saved $saved)
$byHand += $ProbeDumpRevoke
$byHand += Format-TestPackageRemoval -Keep $packagesBefore.TestPackages
# The script runs in the caller's PowerShell, so ANDROID_SERIAL is put back afterwards.
$callerSerial = $env:ANDROID_SERIAL
$code = 1
$testsEnded = $false
$failed = $false
$restored = $false
$refusal = $null
try {
    # The Android Gradle plugin runs connected tests only on the devices listed in ANDROID_SERIAL.
    $env:ANDROID_SERIAL = $Serial
    # In a watched run (scripts\lib\Watchdog.ps1): Gradle prints nothing while the tests run, but the Android Gradle plugin
    # writes each test's files into its module's build\outputs\androidTest-results when the test ends, which shows the
    # tests' progress. A whole run of :app's tests takes about 25 minutes, the instant commands' longer.
    $root = Get-RepositoryRoot
    $progress = Open-WatchNotice -Reason 'the connected tests in Gradle' -Minutes 240 -ProgressPath @(
        (Join-Path $root '*\build\outputs\androidTest-results'), (Join-Path $root '*\*\build\outputs\androidTest-results'))
    # The Android Gradle plugin deletes its own folder of a module's results before each run, so the first group's results
    # wait aside until the last run has ended.
    $appResults = Join-Path $root 'app\build\outputs\androidTest-results'
    $firstResults = Join-Path $root 'app\build\outputs\androidTest-results-first'
    # The first group's results of an earlier run go first, which would read as this run's.
    foreach ($earlier in $firstResults, (Join-Path $appResults 'no-grant-first')) {
        if (Test-Path -LiteralPath $earlier) { Remove-Item -LiteralPath $earlier -Recurse -Force }
    }
    try {
        # The first exit code that is not 0, of a Gradle run or of the permissions' restore after it.
        $groupsCode = 0
        for ($index = 0; $index -lt $groups.Count; $index++) {
            $group = $groups[$index]
            Revoke-KestrelPermissions -Serial $Serial -Permissions $group.Off
            $runnerFailures = @(Invoke-ConnectedTestGradle $group.Arguments)
            if ($LASTEXITCODE -ne 0 -and $groupsCode -eq 0) { $groupsCode = $LASTEXITCODE }
            if ($runnerFailures) {
                Write-Error -Message "Gradle's test runner failed on ${Serial}, so the tests did not run as they should: $($runnerFailures -join ' ')" -ErrorAction Continue
                if ($groupsCode -eq 0) { $groupsCode = 1 }
            }
            if ($permissionsBefore -and -not (Restore-KestrelPermissions -Serial $Serial -Before $permissionsBefore)) {
                Write-Error -Message "Kestrel's permissions $($groupPermissions -join ', ') on $Serial are not as before the run." -ErrorAction Continue
                if ($groupsCode -eq 0) { $groupsCode = 1 }
            }
            if ($index -lt $groups.Count - 1 -and (Test-Path -LiteralPath $appResults)) { Move-Item -LiteralPath $appResults -Destination $firstResults }
        }
        $code = $groupsCode
    } finally {
        if (Test-Path -LiteralPath $firstResults) {
            New-Item -ItemType Directory -Path $appResults -Force | Out-Null
            Move-Item -LiteralPath $firstResults -Destination (Join-Path $appResults 'no-grant-first')
        }
        Close-WatchNotice $progress
    }
    $testsEnded = $true
} catch {
    $failed = $true
    throw
} finally {
    $env:ANDROID_SERIAL = $callerSerial
    # A stop, such as Ctrl+C, that comes while a finally block runs ends that block at once, and PowerShell then runs
    # the finally blocks around it in full. So the restore runs in a try block of its own, whose finally block warns
    # when the restore did not finish.
    try {
        # The tests take minutes, in which the device can end and another one can take its serial.
        try { Assert-SameTestDevice -Serial $Serial -Avd $acceptedAvd -Needs clean, benchmark } catch { $refusal = $_.Exception.Message; throw }
        # The restore must run even when a command before it fails.
        $ErrorActionPreference = 'Continue'
        # Plan 8H, Task 10: right after Gradle's run, Kestrel stops, and with it any test that still runs after an
        # interrupted Gradle, so that nothing writes the owner's store after its snapshot of this run is put back.
        & (Get-Adb) -s $Serial shell am force-stop dev.kestrel | Out-Null
        # The permissions that the first group needed off, as before the run, also after a failure; a revoke ends Kestrel's
        # process, whose tests are over by now.
        if ($permissionsBefore -and -not (Restore-KestrelPermissions -Serial $Serial -Before $permissionsBefore) -and $code -eq 0) { $code = 1 }
        if (-not (Complete-OwnerStoreSnapshot -Serial $Serial -Run $runId -Answered ($ownerStore.State -ne 'Unanswered')) -and $code -eq 0) { $code = 1 }
        # A run fails when the owner's data changed, or when a clean AVD holds an account or a profile now. Reading Kestrel's
        # profiles starts Kestrel's process, so it comes before the stop below, after which Kestrel stays stopped on every
        # device.
        $problems = @(Complete-DeviceDataGuard -Guard $dataGuard -Serial $Serial -During 'the tests')
        foreach ($problem in $problems) { Write-Error -Message $problem -ErrorAction Continue }
        if ($problems.Count -gt 0 -and $code -eq 0) { $code = 1 }
        # Tests that still run on the device after Gradle was interrupted would replace the list again, so they stop
        # first. Android then removes Kestrel's service from the list itself, and the restore waits for that, so that
        # Android's change does not overwrite it.
        & (Get-Adb) -s $Serial shell am force-stop dev.kestrel | Out-Null
        $deadline = (Get-Date).AddSeconds(5)
        while ((Get-Date) -lt $deadline) {
            $services = try { Get-SecureSetting -Serial $Serial -Name enabled_accessibility_services } catch { $null }
            if ($null -ne $services -and $services -notlike '*dev.kestrel/*') { break }
            Start-Sleep -Milliseconds 500
        }
        # A run whose tests passed still fails when the device keeps changed settings, when the fixture app keeps DUMP,
        # when Kestrel was uninstalled or installed again, or when a test package stays.
        if (-not (Restore-AccessibilitySettings -Serial $Serial -Saved $saved) -and $code -eq 0) { $code = 1 }
        if (-not (Revoke-ProbeDump -Serial $Serial) -and $code -eq 0) { $code = 1 }
        if (-not (Complete-TestPackages -Serial $Serial -Before $packagesBefore) -and $code -eq 0) { $code = 1 }
        # Gradle's installs of Kestrel, the fixture app and the test APKs, and the uninstalls above, reach the device's
        # disk only when Android writes them; an emulator that ends first loses them (Install-DeviceApk). The test APKs
        # run sync at their start too (dev.kestrel.devicetest.SyncAtRunStart), right after Gradle's install.
        $unsynced = Invoke-DeviceSync -Serial $Serial
        if ($unsynced) {
            Write-Error -Message "$unsynced after the tests, so the run's installs may not be on $Serial's disk." -ErrorAction Continue
            if ($code -eq 0) { $code = 1 }
        }
        $restored = $true
    } finally {
        if (-not $restored) {
            $command = "& '$((Get-Adb) -replace "'", "''")' -s $Serial shell '$(($byHand -join '; ') -replace "'", "''")'"
            if ($refusal) {
                Write-Warning ("The device was not put back, because $Serial no longer names it ($refusal). Run this command, with " +
                    "$Serial replaced by the serial that the test device has now: $command")
            } else {
                Write-Warning "The device $Serial was not put back, because the restore was interrupted. Run: $command"
            }
        }
        # After a stop, such as Ctrl+C, PowerShell would end the script with exit code 0. A failed run ends with its error.
        if (-not $restored -or -not ($testsEnded -or $failed)) {
            # pwsh -File ends a stopped script that declares parameters with exit code 0, even after 'exit 1', unless the
            # script gives the host its exit code. Run from a prompt, that would close the window, so the script does it
            # only when nothing called it.
            if (@(Get-PSCallStack).Count -eq 1) { $Host.SetShouldExit(1) }
            exit 1
        }
    }
}
exit $code
