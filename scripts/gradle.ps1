# Runs the Gradle wrapper with the Android SDK that Get-KestrelToolchain finds (scripts\lib\Host.ps1: ANDROID_HOME first,
# and on the owner's PC the shared SDK), for builds and checks. Gradle runs the build on the build's one JDK, which
# gradle\gradle-daemon-jvm.properties defines and Gradle provisions itself (docs\building.md, "The JDK").
# It sets Gradle's console mode itself ($GradleConsoleArgument in scripts\lib\Repository.ps1) and refuses a caller's
# --console option, before it starts Gradle (Assert-NoGradleConsoleArgument in scripts\lib\DeviceGuard.ps1, through
# Invoke-RepositoryGradle): Gradle refuses a second --console option, even an identical one.
# It builds the repository that it belongs to, whatever the current folder is (Invoke-RepositoryGradle in
# scripts\lib\Repository.ps1).
# It refuses every task that can install, uninstall or run tests on a device, also by an abbreviated name, with or
# without ANDROID_SERIAL, and Gradle's --serial option (Assert-GradleBuildArguments in scripts\lib\DeviceGuard.ps1). It
# reads the command line as Gradle does, so the value of an option, such as --tests dev.kestrel.app.X, and a task that
# -x excludes are no tasks for this check. Run device tests with scripts\connected-test.ps1, which keeps Kestrel and its
# data, and install with scripts\install.ps1.
# While Gradle runs, ANDROID_SERIAL names a device that cannot exist, so that a device task that the check missed finds
# no device.
# A call that builds waits first, while two emulators run, until this computer has the memory and the commit headroom of
# a Gradle run beside them, for at most 30 minutes with a progress line, and refuses with the numbers after that, as
# every Gradle run of the scripts does (Invoke-RepositoryGradle, Wait-GradleMemory in scripts\lib\EmulatorCapacity.ps1).
# A call without a task, such as --stop, does not wait for memory. A build and a --stop take the build jobs' lock
# (gradle.lock), so that no job's --stop ends another job's build.
# Example: scripts\gradle.ps1 check kestrelAudit
. "$PSScriptRoot\lib\Kestrel.ps1"
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\DeviceGuard.ps1"
. "$PSScriptRoot\lib\Session.ps1"
Assert-GradleBuildArguments -Arguments $args
Use-KestrelToolchain
# The script runs in the caller's PowerShell, so ANDROID_SERIAL is put back afterwards.
$callerSerial = $env:ANDROID_SERIAL
$code = 1
try {
    $env:ANDROID_SERIAL = 'kestrel-no-device'
    $gradleArguments = $args
    $result = @{ Code = 1 }
    $run = {
        Invoke-RepositoryGradle $gradleArguments
        $result.Code = $LASTEXITCODE
    }
    # A stop waits for the lock too: without it, one job's --stop ends the daemon of another job's build.
    if ((Test-GradleArgumentsNameTask -Arguments $gradleArguments) -or $gradleArguments -ccontains '--stop') {
        Invoke-JobLock gradle $run
    } else { & $run }
    $code = $result.Code
} finally {
    $env:ANDROID_SERIAL = $callerSerial
}
exit $code
