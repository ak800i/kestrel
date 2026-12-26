# What keeps Kestrel's data and the owner's data on the test devices. On 2026-11-24 a run of connected tests let the
# Android Gradle plugin uninstall Kestrel on kestrel-api37, which deleted its Copilot profile, permissions, settings and
# the agent's memory. So scripts\gradle.ps1 reaches no device, scripts\connected-test.ps1 accepts only arguments that keep
# Kestrel installed with its data and compares the device before and after the tests, and no script deletes the profile
# that kestrel-api37 keeps. It also keeps the gates from running on a kestrel-api37 that has degraded, and cold-boots it
# with the owner's data checked around the boot. Dot-source it after scripts\lib\Kestrel.ps1; the functions about the
# owner's data, and the cold boot, also need scripts\lib\Session.ps1, and those about the database's version
# scripts\lib\Repository.ps1. Every device test, series, install and spike on kestrel-api37 first checks that the owner's
# folder is unchosen there (Assert-NoOwnerFolder, Assert-InstallOwnerFolder; plan 8D). An install over a build that reads
# the owner's old routines with repairs starts no process of that build (Start-InstallHandover; plan 8F). Before an
# evaluation's series, Enable-KestrelForEval turns on what :tools:eval's preflight needs (plan 8I), inside
# Use-KestrelForEval, which puts the owner's settings back afterwards on every path (plan 8I's fix round).

# Gradle's command line ---------------------------------------------------------------------------------------------

# The first words of the names of the Android Gradle plugin's tasks that act on a device: installs, uninstalls,
# connected (on-device) tests and device checks.
$DeviceTaskWords = @('install', 'uninstall', 'connected', 'device')

# Tells what the task that a name on Gradle's command line selects can do to a device:
#   ConnectedTest  a task that runs connected tests, by its full name: connected<...>AndroidTest or connectedCheck
#   Device         every other task that can install, uninstall or run tests on a device
#   Build          a task that cannot
# Gradle also runs the task that a name abbreviates: it compares names without regard to letter case, and camel case by
# camel case, each part of the name as the start of a word of the task's name (cDAT for connectedDebugAndroidTest, uA
# for uninstallAll), always from the start of the task's name. So a name can reach a device task only when its first
# part is the start of one of $DeviceTaskWords or the name starts with one of them, and every such name is a Device
# task, also when it could name another task too. installDist of Gradle's application plugin, which scripts\eval.ps1
# runs to build :tools:eval's copy on this computer, is a Build task.
function Get-GradleTaskKind([string]$Name) {
    # The last part of a task's path is the task's name.
    $task = ($Name -split ':')[-1]
    if ($task -cmatch '^connected(\w*AndroidTest|Check)$') { return 'ConnectedTest' }
    if ($task -ceq 'installDist' -or -not $task) { return 'Build' }
    # The first part ends before the next capital letter, digit or punctuation, as Gradle splits a name.
    $first = ([regex]::Match($task, '^.[a-z]*')).Value.ToLowerInvariant()
    $lower = $task.ToLowerInvariant()
    foreach ($word in $DeviceTaskWords) {
        if ($word.StartsWith($first) -or $lower.StartsWith($word)) { return 'Device' }
    }
    'Build'
}

# The options of Gradle 9.9.1 (gradle\wrapper\gradle-wrapper.properties) that take a value, by their long and short
# names. They are every StringBuildOption, EnumBuildOption, ListBuildOption and IntegerBuildOption that the distribution
# gives a command-line name (StartParameterBuildOptions, LoggingConfigurationBuildOptions, DaemonBuildOptions,
# ParallelismBuildOptions and BuildLayoutParametersBuildOptions), and -D and -P (SystemPropertiesCommandLineConverter
# and ProjectPropertiesCommandLineConverter), as read from gradle-9.9.1-bin; Gradle's command-line reference lists them
# too: https://docs.gradle.org/9.9.1/userguide/command_line_interface.html. Gradle 9 has no -b or -c.
$GradleValueOptions = @(
    'gradle-user-home', 'g', 'project-dir', 'p', 'project-cache-dir', 'init-script', 'I', 'include-build', 'exclude-task', 'x',
    'system-prop', 'D', 'project-prop', 'P', 'console', 'console-unicode', 'warning-mode', 'max-workers', 'priority',
    'configuration-cache-problems', 'update-locks', 'dependency-verification', 'F', 'write-verification-metadata', 'M',
    'develocity-plugin-version', 'develocity-url'
)

# The task options of Gradle 9.9.1 that take a value, each with the names of the tasks that have it, as their @Option
# annotations in gradle-9.9.1-bin declare them: --tests of the test tasks (AbstractTestTask: test, and the Android Gradle
# plugin's test<Variant>UnitTest), --task of help (Help), --group and --groups of tasks (TaskReportTask), and the options of
# wrapper (Wrapper) that are not switches, as in `wrapper --gradle-version 9.9.1 --distribution-type bin`. Gradle gives a
# task option to the task before it, so its next argument is a value only after such a task; after another task, it
# counts as a task name, which can only refuse more.
$GradleTaskValueOptions = [ordered]@{
    'tests' = '^test(\w*UnitTest)?$'
    'task' = '^help$'
    'group' = '^tasks$'
    'groups' = '^tasks$'
    'gradle-version' = '^wrapper$'
    'distribution-type' = '^wrapper$'
    'gradle-distribution-url' = '^wrapper$'
    'gradle-distribution-sha256-sum' = '^wrapper$'
    'network-timeout' = '^wrapper$'
    'retries' = '^wrapper$'
    'retry-back-off-ms' = '^wrapper$'
}

# Whether the task option -Name takes a value after the task -Task (a name on the command line, or '').
function Test-GradleTaskValueOption([string]$Name, [string]$Task) {
    $GradleTaskValueOptions.Contains($Name) -and ($Task -split ':')[-1] -cmatch $GradleTaskValueOptions[$Name]
}

# Reads Gradle's command line as Gradle 9.9.1's parser (org.gradle.cli.CommandLineParser) reads it, and returns each
# argument with its kind, for scripts\gradle.ps1:
#   Serial         --serial, the Android Gradle plugin's option that would choose the device and so pass by ANDROID_SERIAL
#   Console        --console, which the scripts set themselves (Assert-NoGradleConsoleArgument): --console=plain, --console and
#                  -console, whose value follows as a Value; not after '--', where a task's options follow
#   Option         every other option, with its value when the value is attached to it (-Pname=value)
#   Value          the value of the option before it (--tests dev.kestrel.app.X, -P name=value)
#   ExcludedTask   the task that the -x or --exclude-task before it keeps from running
#   ConnectedTest, Device or Build   a task, as Get-GradleTaskKind tells
# An option that takes a value takes the next argument unless that one starts with '-'; a short option also takes the
# rest of its argument (-xcheck, -x=check). The parser also accepts a long option after one '-' (-console plain), but
# reads -console=plain as the unknown short option -c.
# After '--', only tasks and their options follow. Where Gradle could read an argument as a task, it counts as one.
function Get-GradleArgumentKinds([string[]]$Arguments) {
    $afterOptions = $false
    $valueOf = $null
    $task = ''
    foreach ($argument in $Arguments) {
        $option = $valueOf
        $valueOf = $null
        $kind = 'Option'
        if ($option -and $argument -notmatch '^-.') {
            $kind = if ($option -cin 'exclude-task', 'x') { 'ExcludedTask' } else { 'Value' }
        } elseif ($argument -like '--serial*') {
            $kind = 'Serial'
        } elseif ($argument -notmatch '^-.') {
            $kind = Get-GradleTaskKind $argument
            $task = $argument
        } elseif ($argument -eq '--') {
            $afterOptions = $true
        } elseif ($afterOptions) {
            # A task's own option, which the task's parser reads as Gradle's parser reads Gradle's options.
            if ($argument -cmatch '^--?([^=]+)$' -and (Test-GradleTaskValueOption $Matches[1] $task)) { $valueOf = $Matches[1] }
        } elseif ($argument -cmatch '^--([^=]+)$') {
            $name = $Matches[1]
            if ($GradleValueOptions -ccontains $name -or (Test-GradleTaskValueOption $name $task)) { $valueOf = $name }
        } elseif ($argument -cmatch '^-([^-=][^=]*)$') {
            # A long option after one '-', or a short option that takes the next argument; a short option whose value
            # follows it in the same argument takes nothing more.
            if ($GradleValueOptions -ccontains $Matches[1]) { $valueOf = $Matches[1] }
        }
        if ($kind -eq 'Option' -and -not $afterOptions -and $argument -cmatch '^(--console(=.*)?|-console)$') { $kind = 'Console' }
        [pscustomobject]@{ Argument = $argument; Kind = $kind }
    }
}

# Whether the Gradle arguments name a task (Get-GradleArgumentKinds), so that the call builds: a call such as --stop,
# --status or --version starts no build.
function Test-GradleArgumentsNameTask([string[]]$Arguments) {
    @(Get-GradleArgumentKinds -Arguments $Arguments | Where-Object { $_.Kind -in 'ConnectedTest', 'Device', 'Build' }).Count -gt 0
}

# Refuses a call of scripts\gradle.ps1 that could install, uninstall or run tests on a device, also through an
# abbreviated task name, or that chooses a device with --serial: such tasks run only through scripts\connected-test.ps1,
# which keeps Kestrel and its data, and scripts\install.ps1. A task that -x excludes is no such call.
function Assert-GradleBuildArguments([string[]]$Arguments) {
    foreach ($parsed in Get-GradleArgumentKinds -Arguments $Arguments) {
        $argument = $parsed.Argument
        switch ($parsed.Kind) {
            'Serial' { throw "Refusing the Gradle argument '$argument'. gradle.ps1 reaches no device." }
            { $_ -in 'ConnectedTest', 'Device' } {
                throw ("Refusing the Gradle task '$argument', which can install, uninstall or run tests on a device. Run device tests " +
                    'with scripts\connected-test.ps1 and install with scripts\install.ps1.')
            }
        }
    }
}

# Refuses a --console option in Gradle arguments that the scripts pass on. The scripts' one way to Gradle sets Gradle's
# console mode itself ($GradleConsoleArgument in scripts\lib\Repository.ps1), and Gradle refuses a second --console option,
# even an identical one, with "Multiple arguments were provided for command-line option '--console'" and its usage text,
# which failed the build job of CI on 2026-12-12, where the workflows gave scripts\gradle.ps1 the option that it passes
# itself. So no caller sets it: Invoke-RepositoryGradle refuses it for every script, and the workflows' tests read their
# calls by this rule too.
function Assert-NoGradleConsoleArgument([string[]]$Arguments) {
    foreach ($parsed in Get-GradleArgumentKinds -Arguments $Arguments) {
        if ($parsed.Kind -eq 'Console') {
            throw ("Refusing the Gradle argument '$($parsed.Argument)'. The scripts set Gradle's console mode themselves, and Gradle " +
                'refuses a second --console option, even an identical one. Leave it out.')
        }
    }
}

# The arguments of scripts\connected-test.ps1 ----------------------------------------------------------------------

# The Gradle properties with which scripts\connected-test.ps1 runs every connected test, so that the Android Gradle
# plugin 9.5 neither uninstalls Kestrel nor clears its data. A value on Gradle's command line overrides the same property
# in any gradle.properties file and in ORG_GRADLE_PROJECT_ variables. The plugin:
$KestrelDataProperties = [ordered]@{
    # uninstalls every APK that it installed for the tests, Kestrel among them, at the end of the run, unless this is true;
    'android.injected.androidTest.leaveApksInstalledAfterRun' = 'true'
    # with this true, uninstalls an installed APK whose signature differs from the one that it built, before the tests;
    'android.experimental.testOptions.uninstallIncompatibleApks' = 'false'
    # passes the instrumentation arguments of the command line after those of the build files, so this value overrides
    # theirs. With clearPackageData true, the test orchestrator, which Kestrel's build does not use, clears the data of
    # the app under test after each test.
    'android.testInstrumentationRunnerArguments.clearPackageData' = 'false'
}

# The flags that a caller may give scripts\connected-test.ps1. They change only what Gradle prints, whether it reuses its
# caches and whether it goes on after a failure. The console mode is not among them: the scripts set it themselves
# (Assert-NoGradleConsoleArgument).
$ConnectedTestFlags = @('--info', '--quiet', '-q', '--stacktrace', '--offline', '--continue', '--rerun-tasks', '--no-configuration-cache')

# The instrumentation arguments that a caller may not give scripts\connected-test.ps1, each with what it holds: the run's
# id, which the script makes itself for each run (plan 8H, Task 10); the runner builder that :app's build sets, which a
# caller's value would replace; and the role of the test AVD, which the script reads from the registry (gate 8H-3).
$ConnectedTestOwnRunnerArguments = [ordered]@{
    kestrelRunId = 'the run''s id, under which :app''s OwnerStoreGuard keeps the owner''s store around every device test'
    runnerBuilder = 'the runner builder of :app''s build, which puts OwnerStoreGuard around every :app device test'
    kestrelAvdRole = 'the role of the test AVD in scripts\lib\test-avds.json, by which the device tests decide where they run'
}

# Returns the Gradle arguments of scripts\connected-test.ps1: the caller's arguments, then the properties of
# $KestrelDataProperties, then, when $AvdRole is given, the role of the test AVD that the tests run on (an entry's Role in
# scripts\lib\test-avds.json; none on a phone) as the instrumentation argument kestrelAvdRole, which :devicetest's TestAvdRole
# reads, so that a device test decides by the same role as the scripts where it runs, and then, when $RunId is given, the
# run's id as the instrumentation argument kestrelRunId. It
# accepts only connected test tasks by their full names, instrumentation arguments
# (-Pandroid.testInstrumentationRunnerArguments.<name>=<value>) other than those of $ConnectedTestOwnRunnerArguments,
# '-x <task>' or '--exclude-task <task>', the flags of $ConnectedTestFlags and the script's own properties as the script
# passes them, which it then passes once. It refuses every other argument: one that sets a property of
# $KestrelDataProperties otherwise, a --console option (Assert-NoGradleConsoleArgument), and also Gradle's other options,
# such as an init script, another project folder or another Gradle user home, which could change what the plugin does.
function Get-ConnectedTestArguments([string[]]$Arguments, [string]$RunId, [string]$AvdRole) {
    Assert-NoGradleConsoleArgument -Arguments $Arguments
    $own = @(foreach ($name in $KestrelDataProperties.Keys) { "-P$name=$($KestrelDataProperties[$name])" })
    $passed = [System.Collections.Generic.List[string]]::new()
    for ($index = 0; $index -lt $Arguments.Count; $index++) {
        $argument = $Arguments[$index]
        if ($own -ccontains $argument) { continue }
        foreach ($name in $KestrelDataProperties.Keys) {
            if ($argument -like "*$name*") {
                throw ("Refusing the Gradle argument '$argument'. connected-test.ps1 itself sets $name=$($KestrelDataProperties[$name]), " +
                    'so that the run keeps Kestrel and its data.')
            }
        }
        foreach ($name in $ConnectedTestOwnRunnerArguments.Keys) {
            if ($argument -like "*testInstrumentationRunnerArguments.$name=*") {
                throw "Refusing the Gradle argument '$argument'. connected-test.ps1 sets $name itself: $($ConnectedTestOwnRunnerArguments[$name])."
            }
        }
        if ($argument -like '--serial*') { throw "Refusing the Gradle argument '$argument'. Choose the device with -Serial." }
        if ($argument -cin '-x', '--exclude-task') {
            $excluded = if ($index + 1 -lt $Arguments.Count) { $Arguments[$index + 1] } else { '' }
            if (-not $excluded -or $excluded -like '-*') { throw "Refusing the Gradle argument '$argument' without the task that it excludes." }
            $passed.Add($argument)
            $passed.Add($excluded)
            $index++
            continue
        }
        $accepted = $ConnectedTestFlags -ccontains $argument -or $argument -cmatch '^-Pandroid\.testInstrumentationRunnerArguments\.\w+=' -or
            ($argument -notlike '-*' -and (Get-GradleTaskKind $argument) -eq 'ConnectedTest')
        if (-not $accepted) {
            throw ("Refusing the Gradle argument '$argument'. connected-test.ps1 accepts only connected test tasks, such as " +
                ':app:connectedDebugAndroidTest, instrumentation arguments (-Pandroid.testInstrumentationRunnerArguments.<name>=<value>), ' +
                "-x <task>, --exclude-task <task> and the flags $($ConnectedTestFlags -join ', ').")
        }
        $passed.Add($argument)
    }
    $roleArgument = if ($AvdRole) { @("-Pandroid.testInstrumentationRunnerArguments.kestrelAvdRole=$AvdRole") } else { @() }
    $runArgument = if ($RunId) { @("-Pandroid.testInstrumentationRunnerArguments.kestrelRunId=$RunId") } else { @() }
    @($passed) + $own + $roleArgument + $runArgument
}

# The annotation of the device tests that run only where the owner's data may be: on kestrel-api37 and the A71, never on
# a clean AVD, which never holds a Copilot profile or a Google account, not even for one test (the owner's decision of
# 2026-12-06; :devicetest's OwnerOnly, docs\testing.md, the test AVDs).
$OwnerOnlyAnnotation = 'dev.kestrel.devicetest.OwnerOnly'
# The instrumentation argument with which AndroidJUnitRunner leaves out the tests that carry any of its annotations,
# split by commas.
$NotAnnotationArgument = '-Pandroid.testInstrumentationRunnerArguments.notAnnotation='

# $Arguments, the Gradle arguments of Get-ConnectedTestArguments, with the device tests marked $OwnerOnlyAnnotation left
# out, for a run on a clean AVD: one argument notAnnotation, in place of the caller's, that holds the caller's
# annotations and $OwnerOnlyAnnotation, each once.
function Add-OwnerOnlyExclusion([string[]]$Arguments) {
    $given = @($Arguments | Where-Object { $_.StartsWith($NotAnnotationArgument, [StringComparison]::Ordinal) })
    $names = @(@($given | ForEach-Object { $_.Substring($NotAnnotationArgument.Length) -split ',' }) + $OwnerOnlyAnnotation | Where-Object { $_ } | Select-Object -Unique)
    $joined = "$NotAnnotationArgument$($names -join ',')"
    $placed = $false
    foreach ($argument in $Arguments) {
        if (-not $argument.StartsWith($NotAnnotationArgument, [StringComparison]::Ordinal)) { $argument; continue }
        if (-not $placed) { $joined; $placed = $true }
    }
    if (-not $placed) { $joined }
}

# The instrumentation arguments with which AndroidJUnitRunner chooses the device tests that it runs.
$ConnectedTestClassArgument = '-Pandroid.testInstrumentationRunnerArguments.class='
$ConnectedTestChoiceArguments = @('class', 'notClass', 'package', 'notPackage', 'tests_regex', 'testFile', 'notTestFile', 'annotation', 'size')

# $Arguments, the Gradle arguments of Get-ConnectedTestArguments, for a run on a test AVD of the role $Role: unchanged when
# the registry lets that role run every device test (Get-RoleConnectedTests), and otherwise limited to the role's
# classes: the caller's class argument when each class that it names (a method after '#' too) is one of them, or the
# role's classes when the caller names none. Any other choice of tests, by package, by another class or by a filter,
# is refused.
function Limit-ConnectedTests([string[]]$Arguments, [string]$Role, [string]$AvdName) {
    $allowed = Get-RoleConnectedTests -Role $Role
    if ($null -eq $allowed) { return $Arguments }
    $refusal = "$AvdName runs only the device tests $($allowed -join ', ') (the registry's connectedTests for its role $Role, scripts\lib\test-avds.json)"
    $chose = $false
    foreach ($argument in $Arguments) {
        foreach ($name in $ConnectedTestChoiceArguments) {
            if (-not $argument.StartsWith("-Pandroid.testInstrumentationRunnerArguments.$name=", [StringComparison]::Ordinal)) { continue }
            if ($name -cne 'class') { throw "Refusing the Gradle argument '$argument': $refusal." }
            $outside = @($argument.Substring($ConnectedTestClassArgument.Length) -split ',' | Where-Object { ($_ -split '#')[0] -cnotin $allowed })
            if ($outside.Count -gt 0 -or $argument.Length -eq $ConnectedTestClassArgument.Length) { throw "Refusing the Gradle argument '$argument': $refusal." }
            $chose = $true
        }
    }
    if ($chose) { return $Arguments }
    @($Arguments) + "$ConnectedTestClassArgument$($allowed -join ',')"
}

# The device test classes of :app that need some of Kestrel's runtime permissions off, each with those permissions. A test
# cannot take back one of Kestrel's permissions without ending Kestrel's process, and other classes of :app grant them and
# leave them granted (AgentEndToEndTest's share case and the "Allow all" of PermissionFlowTest the photos, AgentLocationTest
# and GpsLocationTest location), so these classes run first, with the permissions taken back, and skip themselves
# otherwise (plan 5B's Task 19; plan 9A). This is the one list of them, for scripts\connected-test.ps1 and so for the hosted
# clean gate, which runs them through it.
$NoGrantDeviceTests = [ordered]@{
    'dev.kestrel.app.agent.PermissionFlowTest' = @('READ_MEDIA_IMAGES', 'READ_MEDIA_VIDEO', 'READ_MEDIA_VISUAL_USER_SELECTED' | ForEach-Object { "android.permission.$_" })
    'dev.kestrel.app.agent.GpsLocationTest' = @('android.permission.ACCESS_FINE_LOCATION', 'android.permission.ACCESS_COARSE_LOCATION')
}
# The connected test task of :app, whose classes $NoGrantDeviceTests names.
$AppConnectedTestTask = ':app:connectedDebugAndroidTest'

# Splits $Arguments, the Gradle arguments of a run of scripts\connected-test.ps1, into the Gradle runs that it makes, in
# their order: each an object with its Arguments and the permissions that must be Off while it runs. When the run of :app
# holds classes of $NoGrantDeviceTests among others, they run first, alone, on :app only, with the caller's other
# arguments and their permissions off; then the caller's run without them, which a list of classes (class=) leaves out and
# a package (package=) or all of :app leaves out by notClass, added to the caller's. A run with no such class, or only
# such classes, stays one run, with the permissions of those that it holds off.
function Get-ConnectedTestGroups([string[]]$Arguments) {
    $runner = '-Pandroid.testInstrumentationRunnerArguments.'
    $values = @{}
    foreach ($argument in $Arguments) {
        if ($argument -cmatch "^$([regex]::Escape($runner))(class|package|notClass|notPackage)=(.*)$") { $values[$Matches[1]] = @($Matches[2] -split ',' | Where-Object { $_ }) }
    }
    $within = { param([string]$Class, [string[]]$Packages) @($Packages | Where-Object { $Class.StartsWith("$_.", [StringComparison]::Ordinal) }).Count -gt 0 }
    $chosen = [ordered]@{}
    if ($Arguments -ccontains $AppConnectedTestTask) {
        foreach ($class in $NoGrantDeviceTests.Keys) {
            if (@($values['notClass']) -ccontains $class -or (& $within $class $values['notPackage'])) { continue }
            if ($values.ContainsKey('class')) {
                $items = @($values['class'] | Where-Object { $_ -ceq $class -or $_.StartsWith("$class#", [StringComparison]::Ordinal) })
                if ($items) { $chosen[$class] = $items }
            } elseif (-not $values.ContainsKey('package') -or (& $within $class $values['package'])) {
                $chosen[$class] = @($class)
            }
        }
    }
    $off = @(foreach ($class in $chosen.Keys) { $NoGrantDeviceTests[$class] })
    $items = @($chosen.Values | ForEach-Object { $_ })
    $listed = $values.ContainsKey('class')
    $rest = @($values['class'] | Where-Object { $_ -and $items -cnotcontains $_ })
    if (-not $chosen.Count -or ($listed -and -not $rest.Count)) { return [pscustomobject]@{ Arguments = $Arguments; Off = $off } }
    $selection = "^$([regex]::Escape($runner))(class|package|notClass|notPackage)="
    $first = @($Arguments | Where-Object { $_ -cnotmatch $selection -and ($_ -ceq $AppConnectedTestTask -or $_ -like '-*' -or (Get-GradleTaskKind $_) -ne 'ConnectedTest') }) +
        "${runner}class=$($items -join ',')"
    $second = if ($listed) {
        @($Arguments | ForEach-Object { if ($_ -cmatch "^$([regex]::Escape($runner))class=") { "${runner}class=$($rest -join ',')" } else { $_ } })
    } else {
        $notClass = "${runner}notClass=$(@(@($values['notClass']) + @($chosen.Keys) | Where-Object { $_ }) -join ',')"
        @($Arguments | Where-Object { $_ -cnotmatch "^$([regex]::Escape($runner))notClass=" }) + $notClass
    }
    [pscustomobject]@{ Arguments = $first; Off = $off }
    [pscustomobject]@{ Arguments = $second; Off = @() }
}

# A line of Gradle's output in which the device tests' runner says that it failed on the device, such as an APK that adb
# could not install there.
$ConnectedRunnerFailure = 'AndroidTestRunner failed on |failed to install|\bINSTALL_(PARSE_)?FAILED_'

# Runs one Gradle run of scripts\connected-test.ps1 as a build job, under the build jobs' lock (Invoke-GradleJob in
# scripts\lib\Session.ps1), and prints its output, also its error
# stream, and returns the lines that match $ConnectedRunnerFailure. $LASTEXITCODE is Gradle's. The Android Gradle plugin
# 9.5 prints a failure of its test runner only on its error stream and still ends with BUILD SUCCESSFUL and exit code 0:
# on 24 December 2026, adb refused to install an older Kestrel over a newer one (INSTALL_FAILED_VERSION_DOWNGRADE), and
# no test ran.
function Invoke-ConnectedTestGradle([string[]]$Arguments) {
    $failures = [Collections.Generic.List[string]]::new()
    & { $ErrorActionPreference = 'Continue'; Invoke-GradleJob $Arguments 2>&1 } | ForEach-Object {
        $line = "$_"
        if ($line -match $ConnectedRunnerFailure) { $failures.Add($line.Trim()) }
        Write-Host $line
    }
    $failures.ToArray()
}
# Kestrel's states of $Permissions on the device, as Get-PermissionStates reads them.
function Read-KestrelPermissionStates([string]$Serial, [string[]]$Permissions) {
    Get-PermissionStates -Dump @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys package dev.kestrel') -Permissions $Permissions
}

# Takes back those of $Permissions that Kestrel holds on the device. Each revoke ends Kestrel's process.
function Revoke-KestrelPermissions([string]$Serial, [string[]]$Permissions) {
    if (-not $Permissions) { return }
    $states = Read-KestrelPermissionStates -Serial $Serial -Permissions $Permissions
    foreach ($permission in $Permissions) {
        if ($states[$permission].Granted) { Invoke-SettingsCommand -Serial $Serial -Command "pm revoke dev.kestrel $permission" | Out-Null }
    }
}

# Puts Kestrel's permissions on the device back to $Before, the states of Read-KestrelPermissionStates, and returns whether
# they are as before then; a revoke ends Kestrel's process.
function Restore-KestrelPermissions([string]$Serial, $Before) {
    $permissions = @($Before.Keys)
    foreach ($command in @(Get-PermissionRestoreCommands -Package dev.kestrel -Before $Before -Now (Read-KestrelPermissionStates -Serial $Serial -Permissions $permissions))) {
        Invoke-SettingsCommand -Serial $Serial -Command $command | Out-Null
    }
    @(Get-PermissionRestoreCommands -Package dev.kestrel -Before $Before -Now (Read-KestrelPermissionStates -Serial $Serial -Permissions $permissions)).Count -eq 0
}
# The packages on the device ----------------------------------------------------------------------------------------

# The packages that Gradle installs for connected tests besides Kestrel (dev.kestrel), which matches none of them: the
# fixture app of :testapp, and the test APKs, which Gradle names after the app or the library module that they test,
# such as dev.kestrel.test and dev.kestrel.privacy.test. Each is a pattern of PowerShell's -like, in which '*' stands for
# any text, as it does in a 'case' of the device's shell.
$KestrelTestPackages = @('dev.kestrel.testapp', 'dev.kestrel.test', 'dev.kestrel.*.test')

function Test-KestrelTestPackage([string]$Name) {
    @($KestrelTestPackages | Where-Object { $Name -like $_ }).Count -gt 0
}

# Returns the names of the installed packages whose names contain 'dev.kestrel', as 'pm list packages' lists them.
function Get-KestrelPackageNames([string]$Serial) {
    @(Invoke-SettingsCommand -Serial $Serial -Command 'pm list packages dev.kestrel' | ForEach-Object { "$_".Trim() -replace '^package:', '' } | Where-Object { $_ })
}

# Returns the first-install times in a dump of 'dumpsys package', such as 'user 0: 2026-11-20 10:11:12', of the users
# that have the package installed. Since Android 14 the dump shows a time for every user, also one without the package,
# whose time an update can change; an older dump shows one time for the package, before its users.
function Get-FirstInstallTime([string[]]$Dump) {
    $user = $null
    $installed = $true
    @(foreach ($line in $Dump) {
            if ($line -match '^\s*User (\d+):') {
                $user = $Matches[1]
                $installed = $line -notmatch '\binstalled=false\b'
            } elseif ($line -match '^\s*firstInstallTime=(.+)$' -and $installed) {
                $time = $Matches[1].Trim()
                if ($null -eq $user) { $time } else { "user ${user}: $time" }
            }
        })
}

# Reads what scripts\connected-test.ps1 compares before and after the tests: Kestrel's first-install times
# (Get-FirstInstallTime), or $null when Kestrel is not installed, and the installed packages that match
# $KestrelTestPackages. It throws when it cannot read them.
function Get-KestrelPackageState([string]$Serial) {
    $names = Get-KestrelPackageNames -Serial $Serial
    $installTimes = $null
    if ($names -contains 'dev.kestrel') {
        $installTimes = @(Get-FirstInstallTime -Dump (Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys package dev.kestrel'))
        if ($installTimes.Count -eq 0) { throw "dumpsys package dev.kestrel on $Serial shows no firstInstallTime." }
    }
    [pscustomobject]@{
        KestrelInstallTimes = $installTimes
        TestPackages = @($names | Where-Object { Test-KestrelTestPackage $_ })
    }
}

# Returns a message when Kestrel was installed before the tests (-Before) and is now missing or was installed again
# (-After), both from Get-KestrelPackageState, else $null. Android deletes an app's data when it uninstalls the app, and an
# app that is installed again gets a new first-install time, while 'adb install -r' keeps it. The first-install time
# shows nothing else: it stays the same after 'pm clear', and after a test deletes Kestrel's own stores in its process.
function Get-KestrelInstallChange($Before, $After, [string]$Serial) {
    if ($null -eq $Before.KestrelInstallTimes) { return $null }
    $lost = 'which deleted its data there: its AI profiles, permissions, settings and the agent''s memory.'
    if ($null -eq $After.KestrelInstallTimes) { return "Kestrel (dev.kestrel) was uninstalled from $Serial during the tests, $lost" }
    $then = $Before.KestrelInstallTimes -join ', '
    $now = $After.KestrelInstallTimes -join ', '
    if ($then -cne $now) {
        return "Kestrel (dev.kestrel) was installed again on $Serial during the tests (first installed $then before them, $now now), $lost"
    }
    $null
}

# Uninstalls each package of -Packages, which must match $KestrelTestPackages, and returns whether none of them is still
# installed. For each one that stays, it warns with the reason and the command that uninstalls it by hand.
function Remove-TestPackages([string]$Serial, [string[]]$Packages) {
    $gone = $true
    foreach ($package in $Packages) {
        if (-not (Test-KestrelTestPackage $package)) { throw "$package is not a test package of Kestrel." }
        $reason = ''
        $removed = try {
            Invoke-SettingsCommand -Serial $Serial -Command "pm uninstall $package" | Out-Null
            (Get-KestrelPackageNames -Serial $Serial) -notcontains $package
        } catch {
            $reason = " ($($_.Exception.Message))"
            $false
        }
        if (-not $removed) {
            Write-Warning "Could not uninstall $package from $Serial$reason. Run: & '$((Get-Adb) -replace "'", "''")' -s $Serial uninstall $package"
            $gone = $false
        }
    }
    $gone
}

# Returns a command for the device's shell that uninstalls every package of $KestrelTestPackages but those of -Keep, the
# ones that were installed before the tests. scripts\connected-test.ps1 gives it in its warnings when it could not do
# that itself, because it then does not know which packages the tests installed.
function Format-TestPackageRemoval([string[]]$Keep) {
    $kept = if ($Keep) { "$($Keep -join '|')) ;; " } else { '' }
    'for p in $(pm list packages dev.kestrel); do case ${p#package:} in ' + $kept + "$($KestrelTestPackages -join '|')) pm uninstall `${p#package:};; esac; done"
}

# Ends a run of connected tests on the device's packages, after Get-KestrelPackageState gave -Before: writes an error
# when Kestrel was uninstalled or installed again (Get-KestrelInstallChange), and uninstalls each test package that the
# run added. Returns whether Kestrel is still the installed app of before and every added test package is gone. When it
# cannot read the packages, it warns with the command that removes the added test packages by hand.
function Complete-TestPackages([string]$Serial, $Before) {
    $after = try {
        Get-KestrelPackageState -Serial $Serial
    } catch {
        Write-Warning ("Could not read the packages of $Serial ($($_.Exception.Message)), so the script could not check that Kestrel " +
            "was not uninstalled or installed again, nor uninstall the test packages. Run: & '$((Get-Adb) -replace "'", "''")' -s $Serial shell " +
            "'$((Format-TestPackageRemoval -Keep $Before.TestPackages) -replace "'", "''")'")
        return $false
    }
    $right = $true
    $change = Get-KestrelInstallChange -Before $Before -After $after -Serial $Serial
    if ($change) {
        Write-Error -Message $change -ErrorAction Continue
        $right = $false
    }
    $added = @($after.TestPackages | Where-Object { $Before.TestPackages -notcontains $_ })
    if (-not (Remove-TestPackages -Serial $Serial -Packages $added)) { $right = $false }
    $right
}

# The command that takes the development permission DUMP back from the fixture app. Only the device test
# TestHookTest.anotherAppThatHoldsDumpIsRefusedOnItsCall gives it, with 'pm grant', and takes it back itself, which it
# cannot do when the test's process ends during the test.
$ProbeDumpRevoke = 'pm revoke dev.kestrel.testapp android.permission.DUMP'

# Takes DUMP back from the fixture app dev.kestrel.testapp when it is installed and holds it, so that no run of the device
# tests leaves it to the next one. Returns whether the fixture app does not hold DUMP afterwards; when it still does, or
# the device could not be read, it warns with the command that takes DUMP back by hand.
function Revoke-ProbeDump([string]$Serial) {
    $reason = ''
    try {
        if ((Get-KestrelPackageNames -Serial $Serial) -notcontains 'dev.kestrel.testapp') { return $true }
        $holds = { @(Get-GrantedPermissions -Dump @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys package dev.kestrel.testapp') -Permissions 'android.permission.DUMP').Count -gt 0 }
        if (& $holds) { Invoke-SettingsCommand -Serial $Serial -Command $ProbeDumpRevoke | Out-Null }
        if (-not (& $holds)) { return $true }
    } catch {
        $reason = " ($($_.Exception.Message))"
    }
    Write-Warning "Could not take DUMP back from dev.kestrel.testapp on $Serial$reason. Run: & '$((Get-Adb) -replace "'", "''")' -s $Serial shell $ProbeDumpRevoke"
    $false
}

# The database's version --------------------------------------------------------------------------------------------

# A build whose database version is older than that of the database on a device cannot open it, and the only way back,
# Room's destructive fallback, would delete Kestrel's data: on kestrel-api37 the owner's profile and settings. So every
# path that puts Kestrel on a device compares the versions first. These functions also need scripts\lib\Repository.ps1.

# The debug build's record of its commit (BuildCommitTask of build-logic), with which the version of a build from before
# the version became an asset is read from the repository.
$BuildCommitAsset = 'assets/build/commit.txt'

# Reads the database version of the Kestrel that $Serial has installed, from the assets of its APK, with the device's
# unzip, without starting Kestrel and without reading its data. Returns Installed, and Version and Source when the
# version is known, or Unknown, why not. An APK from before the version became an asset has no such record; for a debug
# build of a commit without changes (its build/commit.txt) the version is read from that commit in the repository.
function Read-InstalledDatabaseVersion([string]$Serial) {
    if ((Get-KestrelPackageNames -Serial $Serial) -notcontains 'dev.kestrel') { return [pscustomobject]@{ Installed = $false } }
    $paths = @(Invoke-SettingsCommand -Serial $Serial -Command 'pm path dev.kestrel' | ForEach-Object { "$_".Trim() } | Where-Object { $_ -match '^package:\S+/base\.apk$' })
    if ($paths.Count -ne 1) { throw "'pm path dev.kestrel' on $Serial names no single base.apk: '$($paths -join ' ')'." }
    $apk = $paths[0] -replace '^package:', ''
    $read = { param($Entry) (@(Invoke-SettingsCommand -Serial $Serial -Command "unzip -p '$apk' $Entry") -join "`n").Trim() }
    $record = & $read $DatabaseVersionAsset
    if ($record) {
        $version = ConvertFrom-DatabaseVersionText -Text $record -Source "$DatabaseVersionAsset of Kestrel on $Serial"
        return [pscustomobject]@{ Installed = $true; Version = $version; Source = 'as its APK records it' }
    }
    $unknown = { param($Reason) [pscustomobject]@{ Installed = $true; Version = $null; Unknown = "its APK records no database version, and $Reason" } }
    $commit = & $read $BuildCommitAsset
    if ($commit -notmatch '^([0-9a-f]{40}) ([01])$') { return (& $unknown 'no commit of a debug build') }
    $hash = $Matches[1]
    if ($Matches[2] -eq '1') { return (& $unknown "it was built from commit $hash with changes that nobody had committed") }
    $version = Get-CommitDatabaseVersion -Commit $hash
    if ($null -eq $version) { return (& $unknown "this repository does not have its commit $hash") }
    [pscustomobject]@{ Installed = $true; Version = $version; Source = "as its commit $hash sets it" }
}

# Refuses to put a build whose database version is $BuildVersion (from $Build, such as an APK or the repository's files)
# on $Serial when the Kestrel there has a newer version, and also when that version is unknown, unless the operator
# states it with $StatedInstalledVersion, which only an installed build without a known version accepts. Writes both
# versions to the console when it lets the build go on; with no Kestrel installed, there is nothing to compare.
function Assert-NoDatabaseDowngrade([string]$Serial, [int]$BuildVersion, [string]$Build, [Nullable[int]]$StatedInstalledVersion) {
    $installed = Read-InstalledDatabaseVersion -Serial $Serial
    if (-not $installed.Installed) {
        if ($null -ne $StatedInstalledVersion) { throw "Kestrel is not installed on $Serial, so leave out -InstalledDatabaseVersion." }
        Write-Host "Database version: $BuildVersion in $Build; Kestrel is not installed on $Serial."
        return
    }
    if ($null -ne $installed.Version) {
        if ($null -ne $StatedInstalledVersion) {
            throw "Kestrel on $Serial has database version $($installed.Version), $($installed.Source), so leave out -InstalledDatabaseVersion."
        }
        $version = $installed.Version
        $source = $installed.Source
    } elseif ($null -ne $StatedInstalledVersion) {
        $version = $StatedInstalledVersion
        $source = "as the operator states it ($($installed.Unknown))"
    } else {
        throw ("Refusing to put $Build on ${Serial}: the database version of the Kestrel there is unknown, because $($installed.Unknown). " +
            'Only the operator, who knows which build that is, may state its version, with scripts\install.ps1 -InstalledDatabaseVersion <version>.')
    }
    if ($BuildVersion -lt $version) {
        throw ("Refusing to put $Build on ${Serial}: its database version is $BuildVersion, and the Kestrel there has version $version, $source. " +
            'An older build cannot open a newer database, and the only way back would delete Kestrel''s data there. Build from a worktree ' +
            "whose core\privacy\database-version.txt is at least $version.")
    }
    Write-Host "Database version: $BuildVersion in $Build; $version in the Kestrel on $Serial, $source."
}

# Installs Kestrel's APK $Path on $Serial with Install-DeviceApk after Assert-NoDatabaseDowngrade has compared the APK's
# database version with that of the Kestrel there. Returns Install-DeviceApk's exit code; a refusal throws.
function Install-KestrelApk([string]$Serial, [string]$Path, [Nullable[int]]$StatedInstalledVersion) {
    Assert-NoDatabaseDowngrade -Serial $Serial -BuildVersion (Get-ApkDatabaseVersion -Path $Path) -Build $Path -StatedInstalledVersion $StatedInstalledVersion
    Install-DeviceApk -Serial $Serial -Path $Path
}

# Whether Kestrel's installed base.apk on $Serial is the APK $Path, by their SHA-256 (scripts\install.ps1 -OnlyWhenChanged);
# false when Kestrel is not installed there.
function Test-KestrelApkInstalled([string]$Serial, [string]$Path) {
    $base = @(Invoke-SettingsCommand -Serial $Serial -Command 'pm path dev.kestrel || true') | Where-Object { $_ -match '^package:(.+base\.apk)\s*$' } | Select-Object -First 1
    if (-not $base) { return $false }
    $answer = (@(Invoke-SettingsCommand -Serial $Serial -Command "sha256sum '$($base.Trim().Substring('package:'.Length))'") -join '').Trim()
    ($answer -split '\s+')[0].ToLowerInvariant() -eq (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

# The owner's data on kestrel-api37 and the A71 -------------------------------------------------------------------

function Test-OwnerDevice([string]$Serial) {
    (Test-OwnerAvdDevice -Serial $Serial) -or $KestrelTestDevices[$Serial].A71
}

function Get-SessionOwnerState([string]$Serial) {
    if (-not (Test-OwnerDevice $Serial)) { throw 'The session needs an owner device.' }
    $data = Get-OwnerDataState -Serial $Serial
    if (-not $data.Profiles) { throw 'Could not read the owner profiles before the session.' }
    $answer = Read-OwnerFolderAnswer -Serial $Serial
    if ((ConvertTo-OwnerFolderState $answer) -ne 'None') { throw 'The owner folder must be unchosen.' }
    $pairs = ConvertFrom-HookPairs $answer
    $hashes = @{}
    foreach ($key in 'store','memory','usage','settings','folder') {
        if ($pairs[$key] -notmatch '^[a-f0-9]{12}$') { throw "Missing owner evidence for $key." }
        $hashes[$key] = $pairs[$key]
    }
    [pscustomobject]@{ Data = $data; Hashes = $hashes }
}

function Assert-SessionOwnerState([string]$Serial, $Before) {
    $after = Get-SessionOwnerState $Serial
    if (@(Get-OwnerDataChange $Before.Data $after.Data $Serial 'the session').Count) { throw 'Owner accounts or profiles changed during the session.' }
    foreach ($key in $Before.Hashes.Keys) {
        if ($Before.Hashes[$key] -cne $after.Hashes[$key]) { throw "Owner $key changed during the session." }
    }
}

# Whether the serial is a clean test AVD, such as kestrel-api37b, which never holds a Google account or a Copilot profile
# (scripts\lib\TestAvds.ps1). Assert-TestDevice must have accepted the serial.
function Test-CleanAvdDevice([string]$Serial) {
    $avd = Get-AcceptedTestAvd -Serial $Serial
    [bool]($avd -and $avd.Role -ceq 'clean')
}

# Refuses a debug hook that deletes data that kestrel-api37, the A71 and the benchmark AVDs keep: provider-delete, which
# deletes every Copilot profile with its credential. Each holds the owner's Copilot profile, which no script removes
# (AGENTS.md). scripts\hook.ps1 asks before it sends a command.
function Assert-OwnerDataCommand([string]$Serial, [string]$Command) {
    if ($Command -eq 'provider-delete' -and ((Test-OwnerDevice -Serial $Serial) -or (Test-BenchmarkAvdDevice -Serial $Serial))) {
        $device = if ($KestrelTestDevices[$Serial].A71) { 'the A71' } else { (Get-AcceptedTestAvd -Serial $Serial).Name }
        throw "provider-delete was refused on ${Serial}: $device keeps Kestrel's Copilot profile and its credential (AGENTS.md)."
    }
}

# The number of accounts of the type in 'dumpsys account', such as com.google or Telegram's org.telegram.messenger, which
# Telegram adds while it is signed in; from the type only, never a name.
function Get-AccountCount([string[]]$Dump, [string]$Type) {
    @($Dump | Where-Object { $_ -match "^\s*Account \{.*type=$([regex]::Escape($Type))\}" }).Count
}

# The number of Google accounts in 'dumpsys account', from the type only, never a name.
function Get-GoogleAccountCount([string[]]$Dump) { Get-AccountCount $Dump 'com.google' }

# The answer of provider-standin, such as 'standin=off profile=copilot copilot=1 id=profile-1 credential=present', as an
# ordered table: whether the stand-in runs, the kind of the default profile, the number of Copilot profiles, the default
# profile's ID, which Kestrel makes at random and which holds nothing secret (none without a default profile), and
# whether its credential is stored (present, missing, or none for a profile without one). An answer in another form,
# such as an older build's, which lacks the ID and the credential, throws System.IO.InvalidDataException, so that the
# guards can tell it from a Kestrel that did not answer (Get-OwnerDataState).
function ConvertFrom-StandInAnswer([string]$Text) {
    $pairs = ConvertFrom-HookPairs $Text
    if (-not $pairs.Contains('standin') -or -not $pairs.Contains('profile') -or "$($pairs['copilot'])" -notmatch '^\d+$' -or
        -not $pairs['id'] -or "$($pairs['credential'])" -notin 'present', 'missing', 'none') {
        throw [System.IO.InvalidDataException]::new("Not an answer of provider-standin: '$Text'. Install the current debug build with scripts\install.ps1.")
    }
    $pairs
}

# Runs scripts\hook.ps1 -Command $Command with $Arguments on $Serial and returns its answer. scripts\hook.ps1 needs
# PowerShell 7.3, so it runs in pwsh. The hook's content call starts Kestrel's process, also after 'am force-stop',
# because Android takes a package out of its stopped state when a caller acquires one of its providers. Throws when
# Kestrel does not answer within 60 s or the hook fails.
function Invoke-KestrelHook([string]$Serial, [string]$Command, [string[]]$Arguments = @()) {
    $pwsh = Get-Command pwsh -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $pwsh) { throw 'PowerShell 7 (pwsh), which scripts\hook.ps1 needs, is not installed' }
    $hook = Join-Path $PSScriptRoot '..\hook.ps1'
    $run = Invoke-TimedProcess -FilePath $pwsh.Source -TimeoutSeconds 60 -ArgumentList (@('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $hook,
        '-Serial', $Serial, '-Command', $Command) + $Arguments)
    $name = (@("scripts\hook.ps1 $Command") + $Arguments) -join ' '
    if (-not $run.Completed) { throw "$name did not end within 60 s" }
    if ($run.ExitCode -ne 0) { throw "$name ended with exit code $($run.ExitCode)" }
    $run.Output
}

# Reads Kestrel's profiles on the device through the debug hook provider-standin, which changes nothing: the kind of the
# default profile (none, copilot or other), the number of Copilot profiles, the default profile's ID and whether its
# credential is stored (ConvertFrom-StandInAnswer). Throws when Kestrel does not answer (Invoke-KestrelHook), and
# System.IO.InvalidDataException when it answers in another form.
function Get-KestrelProfiles([string]$Serial) {
    $answer = ConvertFrom-StandInAnswer (Invoke-KestrelHook -Serial $Serial -Command 'provider-standin')
    [pscustomobject]@{ Profile = "$($answer['profile'])"; Copilot = [int]$answer['copilot']; Id = "$($answer['id'])"; Credential = "$($answer['credential'])" }
}

# Plan 8D: every device test, series, install and spike runs on kestrel-api37 only while the owner's folder is unchosen
# there (AGENTS.md). Kestrel answers it by its one rule (OwnerFolderPrecondition, with the strict read that repairs
# nothing) as 'customization-eval -Do owner-check''s ownerFolder=none, present or unreadable, from plan 8D's Task 8 on.
# Read-OwnerFolderAnswer asks it, which changes nothing; it starts Kestrel's process, which runs the owner's own startup
# work, as any start does. Throws when Kestrel does not answer.
function Read-OwnerFolderAnswer([string]$Serial) {
    Invoke-KestrelHook -Serial $Serial -Command 'customization-eval' -Arguments @('-Do', 'owner-check')
}

# Kestrel ready for the evaluation's series --------------------------------------------------------------------------

# :tools:eval's preflight refuses a series unless Kestrel's accessibility service is bound and Kestrel listens, which the
# operator gives (docs\testing.md, the agent's device tests). Enable-KestrelForEval gives both on $Serial: the service
# through Enable-KestrelAccessibilityService, then listening, with no command to a Kestrel that listens already, which a
# toggle would pause, 'resume' to a paused one and one 'toggle' to one that is off; then it reads voice-state every 3 s
# until Kestrel listens, within $TimeoutSeconds. Returns whether Kestrel listens with its service bound; otherwise it
# warns with what it saw and returns $false. It changes the owner's accessibility settings, so callers use it through
# Use-KestrelForEval, which saves them first and puts them back and turns listening off on every path.
function Enable-KestrelForEval([string]$Serial, [int]$TimeoutSeconds = 60) {
    if (-not (Enable-KestrelAccessibilityService -Serial $Serial)) { return $false }
    $read = { (ConvertFrom-VoiceState (Invoke-KestrelHook -Serial $Serial -Command 'voice-state'))['mode'] }
    $mode = & $read
    if ($mode -eq 'listening') { return $true }
    $send = switch ($mode) { 'off' { 'toggle' } 'paused' { 'resume' } default { $null } }
    if ($send) { Invoke-KestrelHook -Serial $Serial -Command 'voice' -Arguments @('-Send', $send) | Out-Null }
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 3
        $mode = & $read
        if ($mode -eq 'listening') { return $true }
    }
    Write-Warning "Kestrel did not start listening on $Serial within $TimeoutSeconds s (mode=$mode)."
    $false
}

# Runs $Block on $Serial with Kestrel ready for the evaluation's series (Enable-KestrelForEval), and puts the owner's
# settings back on every path: it saves the accessibility settings with Get-AccessibilitySettings first, and in its own
# finally puts them back with Restore-AccessibilitySettings and turns listening off ('voice -Send off'), also when the
# block throws or Kestrel did not get ready, which throws before the block runs. A restore that could not finish, or that
# threw, warns, and listening is turned off all the same, so that neither hides the block's own error. Returns the
# block's output. The one frame of the controller's session scripts and of plan 8I's device steps around a series
# (docs\evaluation.md).
function Use-KestrelForEval([string]$Serial, [scriptblock]$Block, [int]$TimeoutSeconds = 60) {
    $saved = Get-AccessibilitySettings -Serial $Serial
    try {
        if (-not (Enable-KestrelForEval -Serial $Serial -TimeoutSeconds $TimeoutSeconds)) {
            throw "Kestrel is not ready for the evaluation on ${Serial}: its accessibility service is not bound or it does not listen."
        }
        & $Block
    } finally {
        try {
            if (-not (Restore-AccessibilitySettings -Serial $Serial $saved)) {
                Write-Warning "The accessibility settings of $Serial are not all back; see the warnings above."
            }
        } catch {
            Write-Warning "The accessibility settings of $Serial could not be put back ($($_.Exception.Message)); put them back by hand."
        }
        try {
            Invoke-KestrelHook -Serial $Serial -Command 'voice' -Arguments @('-Send', 'off') | Out-Null
        } catch {
            Write-Warning "Kestrel's listening on $Serial could not be turned off ($($_.Exception.Message)); say 'Kestrel, stop listening' or turn it off on the device."
        }
    }
}

# The owner's store around the device tests ------------------------------------------------------------------------

# Plan 8H, Task 10: :app's OwnerStoreGuard keeps every row of the owner's store, as stored, in a snapshot in Kestrel's
# no-backup storage around each device test, under the run id that scripts\connected-test.ps1 passes as the
# instrumentation argument kestrelRunId, and deletes it once the rows are back. A snapshot that is still there after a
# run is a test whose process ended with the owner's store changed, or rows that could not be put back: only the same
# invocation of the script puts it back, right after Gradle's run, or the controller with -RestoreOwnerStore after he
# checked it (Kestrel's OwnerStoreSnapshots).

# Kestrel's words for the snapshot, which OwnerStoreSnapshots holds too and a JVM test of :app ties to these lines
# (OwnerStoreScriptWordsTest): a run's id, matched case-sensitively (-cmatch); the run that owner-store-state answers for
# a snapshot that cannot be read; and what a left snapshot asks of the controller, by its run ({0}) or when it cannot be
# read, which no run id puts back.
$OwnerStoreRunPattern = '^[0-9a-f]{32}$'
$OwnerStoreUnreadableRun = 'unreadable'
$OwnerStoreLeftoverMessage = "A test run left the owner's store snapshot of run {0}; check it, then run scripts\connected-test.ps1 -RestoreOwnerStore {0}."
$OwnerStoreUnreadableMessage = "A test run left an owner's store snapshot that cannot be read, so no run can put it back. Keep a copy of it (adb -s <serial> exec-out run-as dev.kestrel cat no_backup/owner-store-snapshot.json), check that the owner's memory, skills and routines in Kestrel's Customizations are as he left them, then remove it (adb -s <serial> shell run-as dev.kestrel rm no_backup/owner-store-snapshot.json)."

# A new run id: 32 hexadecimal digits, which Kestrel's hooks and the guard accept.
function New-OwnerStoreRunId { [guid]::NewGuid().ToString('N') }

# Throws unless $Run is a run's id.
function Assert-OwnerStoreRunId([string]$Run) {
    if ($Run -cnotmatch $OwnerStoreRunPattern) { throw "'$Run' is not a run's id, which is 32 lower-case hexadecimal digits." }
}

# What a run's left snapshot asks of the controller.
function Get-OwnerStoreLeftover([string]$Run) {
    if ($Run -ceq $OwnerStoreUnreadableRun) { return $OwnerStoreUnreadableMessage }
    $OwnerStoreLeftoverMessage -f $Run
}

# The answer of 'customization-eval -Do owner-store-state', which changes nothing: snapshot=none, or snapshot=present
# run=<id>. Throws when Kestrel does not answer.
function Read-OwnerStoreSnapshot([string]$Serial) {
    Invoke-KestrelHook -Serial $Serial -Command 'customization-eval' -Arguments @('-Do', 'owner-store-state')
}

# The answer of 'customization-eval -Do owner-store-restore -Run $Run', which puts back the snapshot of run $Run only:
# restored=yes rows=<rows that it changed>, restored=none without a snapshot, restored=stale run=<the snapshot's run>
# for another run's, which it leaves as it is, or restored=failed reason=<class>. Throws when Kestrel does not answer.
function Restore-OwnerStoreSnapshot([string]$Serial, [string]$Run) {
    Invoke-KestrelHook -Serial $Serial -Command 'customization-eval' -Arguments @('-Do', 'owner-store-restore', '-Run', $Run)
}

# The owner's store snapshot on $Serial: State None or Present, with its Run, or Unanswered, with the Reason, when Kestrel
# does not answer owner-store-state, as a build before plan 8H's Task 10 or a Kestrel that is not installed.
function Get-OwnerStoreSnapshot([string]$Serial) {
    try {
        $pairs = ConvertFrom-HookPairs (Read-OwnerStoreSnapshot -Serial $Serial)
    } catch {
        return [pscustomobject]@{ State = 'Unanswered'; Run = $null; Reason = $_.Exception.Message }
    }
    switch ("$($pairs['snapshot'])") {
        'none' { return [pscustomobject]@{ State = 'None'; Run = $null; Reason = $null } }
        'present' { return [pscustomobject]@{ State = 'Present'; Run = "$($pairs['run'])"; Reason = $null } }
    }
    [pscustomobject]@{ State = 'Unanswered'; Run = $null; Reason = 'not an answer of owner-store-state' }
}

# Puts back the snapshot of run $Run on $Serial: Restored is yes (with Rows, the rows that it changed), none, stale (with
# Run, the snapshot's own run), failed (with Reason, the failure's class) or unanswered (with Reason, why Kestrel did not
# answer).
function Invoke-OwnerStoreRestore([string]$Serial, [string]$Run) {
    try {
        $pairs = ConvertFrom-HookPairs (Restore-OwnerStoreSnapshot -Serial $Serial -Run $Run)
    } catch {
        return [pscustomobject]@{ Restored = 'unanswered'; Rows = $null; Run = $null; Reason = $_.Exception.Message }
    }
    $restored = "$($pairs['restored'])"
    if ($restored -notin 'yes', 'none', 'stale', 'failed') {
        return [pscustomobject]@{ Restored = 'unanswered'; Rows = $null; Run = $null; Reason = 'not an answer of owner-store-restore' }
    }
    [pscustomobject]@{ Restored = $restored; Rows = $pairs['rows']; Run = $pairs['run']; Reason = $pairs['reason'] }
}

# After a run of connected tests on $Serial: puts back the snapshot of the run's own id $Run, which only a test whose
# process ended can have left, and returns $true when there was none. It writes an error and returns $false when it put
# one back, when the snapshot there is another run's, when Kestrel could not put it back, and when Kestrel does not answer
# although it answered owner-store-state before the run ($Answered); without that answer it only warns.
function Complete-OwnerStoreSnapshot([string]$Serial, [string]$Run, [bool]$Answered) {
    $result = Invoke-OwnerStoreRestore -Serial $Serial -Run $Run
    switch ($result.Restored) {
        'none' { return $true }
        'yes' {
            Write-Error -Message ("A test's process ended with the owner's store changed on $Serial, and Kestrel put back the snapshot of run " +
                "$Run ($($result.Rows) rows changed).") -ErrorAction Continue
        }
        'stale' { Write-Error -Message (Get-OwnerStoreLeftover $result.Run) -ErrorAction Continue }
        'failed' {
            Write-Error -Message ("Kestrel could not put back the owner's store snapshot of run $Run on $Serial ($($result.Reason)). " +
                (Get-OwnerStoreLeftover $Run)) -ErrorAction Continue
        }
        default {
            if (-not $Answered) {
                Write-Warning "Kestrel on $Serial does not answer owner-store-restore ($($result.Reason)), as before the tests, so no snapshot of the owner's store was checked."
                return $true
            }
            Write-Error -Message ("Kestrel on $Serial did not answer owner-store-restore after the tests ($($result.Reason)), so the owner's store snapshot " +
                "of run $Run may be left there. $(Get-OwnerStoreLeftover $Run)") -ErrorAction Continue
        }
    }
    $false
}

# What an owner-check's answer says of the owner's folder: None (ownerFolder=none), Present (present, or any other word),
# Unreadable (his folder setting cannot be read), NoFolderBuild (a valid owner-check without ownerFolder=, from a build
# before plan 8D's Task 8, which has no folder at all), or Unanswered (an answer of another form, also one that is not
# made of name=value pairs).
function ConvertTo-OwnerFolderState([string]$Text) {
    try { $pairs = ConvertFrom-HookPairs $Text } catch { return 'Unanswered' }
    if ($pairs.Contains('ownerFolder')) {
        switch ("$($pairs['ownerFolder'])") { 'none' { return 'None' } 'unreadable' { return 'Unreadable' } default { return 'Present' } }
    }
    if ($pairs.Contains('store')) { return 'NoFolderBuild' }
    'Unanswered'
}

# The owner's folder on $Serial: State as ConvertTo-OwnerFolderState says, or NotInstalled when Kestrel is not installed
# (then there is no owner's data at all) or Unanswered when Kestrel did not answer; Reason says why in words.
function Get-OwnerFolderState([string]$Serial) {
    if ((Get-KestrelPackageNames -Serial $Serial) -notcontains 'dev.kestrel') {
        return [pscustomobject]@{ State = 'NotInstalled'; Reason = 'Kestrel is not installed' }
    }
    try {
        $state = ConvertTo-OwnerFolderState (Read-OwnerFolderAnswer -Serial $Serial)
        [pscustomobject]@{ State = $state; Reason = "the owner-check answers $state" }
    } catch {
        [pscustomobject]@{ State = 'Unanswered'; Reason = $_.Exception.Message }
    }
}

# The precondition of scripts\connected-test.ps1, scripts\eval.ps1 and scripts\spike-s11.ps1 on either owner's device
# (Test-OwnerDevice): it passes when Kestrel is not installed, answers ownerFolder=none, or is a build without a
# folder; it throws, before anything runs, when the owner has a folder or a change of it under way, when his folder
# setting cannot be read, and when Kestrel cannot tell (then install the current debug build with scripts\install.ps1).
function Assert-NoOwnerFolder([string]$Serial) {
    if (-not (Test-OwnerDevice -Serial $Serial)) { return }
    $folder = Get-OwnerFolderState -Serial $Serial
    if ($folder.State -in 'None', 'NoFolderBuild', 'NotInstalled') { return }
    if ($folder.State -eq 'Unanswered') {
        throw "Could not tell whether the owner has a folder on $Serial ($($folder.Reason)): nothing ran. Install the current debug build with scripts\install.ps1."
    }
    throw "The owner has a folder chosen on $Serial, a change of it is under way, or his folder setting cannot be read ($($folder.State)): plan 8D's steps run only while the owner's folder is unchosen on kestrel-api37 (AGENTS.md), so nothing ran. Nothing of plan 8D chooses, clears or repairs it."
}

# scripts\install.ps1's rule on both owner's devices: it refuses, before it builds anything, when the installed Kestrel
# answers that the owner has a folder or a change of it under way, or that his folder setting cannot be read, as every
# entry point does. When the installed Kestrel cannot tell (Unanswered: a release build, which has no hooks, or one whose
# process did not answer), it warns and installs, because an install changes no folder, the precondition then belongs to
# the build that is installed, and the next scripts\connected-test.ps1, scripts\eval.ps1 or scripts\spike-s11.ps1 checks
# that build, which answers. Not installed, None and NoFolderBuild install without a word.
function Assert-InstallOwnerFolder([string]$Serial) {
    if (-not (Test-OwnerDevice -Serial $Serial)) { return }
    $folder = Get-OwnerFolderState -Serial $Serial
    if ($folder.State -in 'Present', 'Unreadable') {
        throw "The owner has a folder chosen on $Serial, a change of it is under way, or his folder setting cannot be read ($($folder.State)): plan 8D installs on kestrel-api37 only while the owner's folder is unchosen (AGENTS.md), so nothing was installed."
    }
    if ($folder.State -eq 'Unanswered') {
        Write-Warning "Could not tell whether the owner has a folder on $Serial ($($folder.Reason)); the install goes on, and the next device test, series or spike checks the new build."
    }
}

# Reads, and changes nothing, what AGENTS.md asks to compare before and after a run on kestrel-api37: the number of
# Google accounts in 'dumpsys account', and Kestrel's profiles (Get-KestrelProfiles), or, in ProfilesUnread, why they
# could not be read: Kestrel is not installed, or it did not answer. :tools:eval's AccountGuard reads them in the same
# way. Throws when it cannot read the accounts, and when Kestrel answered provider-standin in another form, as an older
# build does, because its profiles could then not be compared afterwards; the message says to install the current build.
# With -NoKestrelCalls it reads only 'dumpsys account', so that it starts no process of Kestrel's (plan 8F): the
# profiles are then unread, and Get-OwnerDataChange compares the accounts alone.
function Get-OwnerDataState([string]$Serial, [switch]$NoKestrelCalls) {
    $accounts = Get-GoogleAccountCount @(Invoke-SettingsCommand -Serial $Serial -Command 'dumpsys account')
    if ($NoKestrelCalls) {
        return [pscustomobject]@{ GoogleAccounts = $accounts; Profiles = $null; ProfilesUnread = 'not read, so that no process of the installed Kestrel starts' }
    }
    $profiles = $null
    $unread = $null
    try {
        $profiles = Get-KestrelProfiles -Serial $Serial
    } catch [System.IO.InvalidDataException] {
        throw
    } catch {
        $unread = $_.Exception.Message
    }
    [pscustomobject]@{ GoogleAccounts = $accounts; Profiles = $profiles; ProfilesUnread = $unread }
}

# Returns a message for each change of the owner's data between two answers of Get-OwnerDataState, during -During, such
# as 'the tests'. Profiles that could not be read before are not compared; profiles that were read before and cannot be
# read after count as a change, because they may be gone. :tools:eval's AccountGuard compares the same fields in the same
# way (tools\eval\src\main\kotlin\dev\kestrel\eval\run\AccountGuard.kt).
function Get-OwnerDataChange($Before, $After, [string]$Serial, [string]$During) {
    if ($After.GoogleAccounts -ne $Before.GoogleAccounts) {
        "The number of Google accounts on $Serial changed during ${During}: $($Before.GoogleAccounts) before, $($After.GoogleAccounts) now."
    }
    if (-not $Before.Profiles) { return }
    if (-not $After.Profiles) {
        "Kestrel's profiles on $Serial could not be read after ${During} ($($After.ProfilesUnread)), so its Copilot profile may be gone."
        return
    }
    if ($After.Profiles.Profile -ne $Before.Profiles.Profile) {
        "Kestrel's default profile on $Serial changed during ${During}: $($Before.Profiles.Profile) before, $($After.Profiles.Profile) now."
    }
    if ($After.Profiles.Copilot -ne $Before.Profiles.Copilot) {
        "The number of Kestrel's Copilot profiles on $Serial changed during ${During}: $($Before.Profiles.Copilot) before, $($After.Profiles.Copilot) now."
    }
    if ($After.Profiles.Id -cne $Before.Profiles.Id) {
        "Kestrel's default profile on $Serial was replaced during ${During}: $($Before.Profiles.Id) before, $($After.Profiles.Id) now."
    }
    if ($After.Profiles.Credential -ne $Before.Profiles.Credential) {
        "The credential of Kestrel's default profile on $Serial changed during ${During}: $($Before.Profiles.Credential) before, $($After.Profiles.Credential) now."
    }
}

# The clean AVDs ----------------------------------------------------------------------------------------------------

# Why the clean AVD $Serial, whose accounts and profiles Get-OwnerDataState read as $State, is not clean: a message for a
# Google account, for a Copilot profile of Kestrel's, and for profiles that could not be read while Kestrel is installed
# ($KestrelInstalled), because they could then hold one; nothing when it is clean. Kestrel's provider stand-in is no
# profile that it stores, so it does not count. A Kestrel that is not installed holds no profile.
function Get-CleanAvdProblems($State, [bool]$KestrelInstalled, [string]$Serial) {
    if ($State.GoogleAccounts -gt 0) { "$Serial has $($State.GoogleAccounts) Google accounts" }
    if ($State.Profiles) {
        if ($State.Profiles.Copilot -gt 0 -or $State.Profiles.Profile -ceq 'copilot') {
            "Kestrel on $Serial has $($State.Profiles.Copilot) Copilot profiles, and its default profile is $($State.Profiles.Profile)"
        }
    } elseif ($KestrelInstalled) {
        "Kestrel's profiles on $Serial could not be read ($($State.ProfilesUnread)), so it may hold a Copilot profile"
    }
}

# Reads a clean AVD's accounts and Kestrel's profiles (Get-OwnerDataState, and whether Kestrel is installed) and returns
# why it is not clean (Get-CleanAvdProblems), as one message that names when it was read ($When, such as 'before the
# run'), or nothing when it is clean. Throws when it cannot read them.
function Get-CleanAvdRefusal([string]$Serial, [string]$When) {
    $installed = (Get-KestrelPackageNames -Serial $Serial) -contains 'dev.kestrel'
    $problems = @(Get-CleanAvdProblems -State (Get-OwnerDataState -Serial $Serial) -KestrelInstalled $installed -Serial $Serial)
    if ($problems.Count -eq 0) { return }
    "$((Get-AcceptedTestAvd -Serial $Serial).Name) on $Serial is a clean AVD, which never holds a Google account or a Copilot profile, but ${When}: " +
    "$($problems -join '; '). No script signs anything in there and none removes it: the operator checks how it got there (docs\testing.md, the test AVDs)."
}

# On a clean AVD (Test-CleanAvdDevice), throws before a run when it is not clean (Get-CleanAvdRefusal); on any other
# device it reads nothing.
function Assert-CleanAvd([string]$Serial) {
    if (-not (Test-CleanAvdDevice -Serial $Serial)) { return }
    $refusal = Get-CleanAvdRefusal -Serial $Serial -When 'before the run'
    if ($refusal) { throw $refusal }
}

# The benchmark AVD ---------------------------------------------------------------------------------------------------

# Reads, and changes nothing, what the guard of a benchmark AVD compares around a step: the number of Google
# accounts, Kestrel's profiles or why they could not be read (Get-OwnerDataState), and whether Kestrel is installed, which
# a profile needs. Throws when it cannot read the accounts or Kestrel answers in another form.
function Get-BenchmarkAvdState([string]$Serial) {
    $installed = (Get-KestrelPackageNames -Serial $Serial) -contains 'dev.kestrel'
    $state = Get-OwnerDataState -Serial $Serial
    [pscustomobject]@{ GoogleAccounts = $state.GoogleAccounts; Profiles = $state.Profiles; ProfilesUnread = $state.ProfilesUnread; KestrelInstalled = $installed }
}

# Why the benchmark AVD on $Serial, read as $State (Get-BenchmarkAvdState), is not as it must be after $During, compared
# with $Before ($null before a step): a Google account, which it never holds; Kestrel's profiles that cannot be read while
# it is installed, so that its profile cannot be checked; and each change of Kestrel's profiles since $Before
# (Get-OwnerDataChange: the default profile's kind, ID and credential, and the number of Copilot profiles).
function Get-BenchmarkAvdProblems($State, $Before, [string]$Serial, [string]$During) {
    if ($State.GoogleAccounts -gt 0) { "$Serial has $($State.GoogleAccounts) Google accounts" }
    if (-not $State.Profiles -and $State.KestrelInstalled) {
        "Kestrel's profiles on $Serial could not be read ($($State.ProfilesUnread)), so its Copilot profile could not be checked"
    }
    if ($Before) {
        Get-OwnerDataChange -Before $Before -After $State -Serial $Serial -During $During | Where-Object { $_ -notlike 'The number of Google accounts*' } |
            ForEach-Object { $_.TrimEnd('.') }
    }
}

# The guard of a benchmark AVD (kestrel-aw or a clone of it), which never holds the owner's Google account and holds one Copilot profile
# that no script, test or agent changes: reads its state (Get-BenchmarkAvdState) and throws, naming when ('before $During'
# without $Before, 'after $During' with it), when it holds a Google account, when Kestrel is installed but its profiles
# cannot be read, and, with $Before, the state before the step, when the default profile's kind, ID or credential changed
# or a Copilot profile was added or removed. Returns the state that it read, for the check after the step.
function Assert-BenchmarkAvd([string]$Serial, $Before, [string]$During = 'the step') {
    $state = Get-BenchmarkAvdState -Serial $Serial
    $problems = @(Get-BenchmarkAvdProblems -State $state -Before $Before -Serial $Serial -During $During)
    if ($problems.Count -gt 0) {
        $when = if ($Before) { "after $During" } else { "before $During" }
        throw ("$((Get-BenchmarkAvdOfSerial $Serial).Name) on $Serial is a benchmark AVD, which never holds the owner's Google account, but ${when}: " +
            "$($problems -join '; '). No script signs anything in there and none removes it: the operator checks how it got there (docs\testing.md, the test AVDs).")
    }
    $state
}

# The guard of the data that only the owner's devices hold, around a run on $Serial: on kestrel-api37 and the A71 the
# owner's data before the run (Get-OwnerDataState), which Complete-DeviceDataGuard compares afterwards; on a clean AVD the check that
# it is clean (Assert-CleanAvd), which throws before the run, and again afterwards; on the benchmark AVD its guard
# (Assert-BenchmarkAvd), which throws before the run and compares its profile afterwards; nothing on any other
# phone. Returns the guard, or $null.
function Start-DeviceDataGuard([string]$Serial) {
    if (Test-OwnerDevice -Serial $Serial) { return [pscustomobject]@{ Kind = 'owner'; Before = Get-OwnerDataState -Serial $Serial } }
    if (Test-CleanAvdDevice -Serial $Serial) {
        Assert-CleanAvd -Serial $Serial
        return [pscustomobject]@{ Kind = 'clean'; Before = $null }
    }
    if (Test-BenchmarkAvdDevice -Serial $Serial) { return [pscustomobject]@{ Kind = 'benchmark'; Before = Assert-BenchmarkAvd -Serial $Serial -During 'the run' } }
    $null
}

# After the run $During on $Serial: a message for each change of the owner's data on kestrel-api37 (Compare-OwnerData),
# or one when a clean AVD is not clean any more (Get-CleanAvdRefusal) or the benchmark AVD is not as before
# (Assert-BenchmarkAvd), or either could not be read; nothing when $Guard is $null or all is as it must be. It writes
# nothing, so that each script reports the messages in its own way.
function Complete-DeviceDataGuard($Guard, [string]$Serial, [string]$During) {
    if (-not $Guard) { return }
    if ($Guard.Kind -ceq 'owner') { return (Compare-OwnerData -Serial $Serial -Before $Guard.Before -During $During) }
    if ($Guard.Kind -ceq 'benchmark') {
        try {
            Assert-BenchmarkAvd -Serial $Serial -Before $Guard.Before -During $During | Out-Null
        } catch {
            $_.Exception.Message
        }
        return
    }
    try {
        Get-CleanAvdRefusal -Serial $Serial -When "after $During"
    } catch {
        "The clean AVD $Serial could not be read after ${During} ($($_.Exception.Message)), so it was not checked."
    }
}

# Describes an answer of Get-OwnerDataState in one line, with counts, kinds and states only.
function Format-OwnerDataState($State, [string]$Serial) {
    $profiles = if ($State.Profiles) {
        "Kestrel's default profile is $($State.Profiles.Profile) with its credential $($State.Profiles.Credential), and it has $($State.Profiles.Copilot) Copilot profiles"
    } else {
        "Kestrel's profiles could not be read ($($State.ProfilesUnread))"
    }
    "$Serial has $($State.GoogleAccounts) Google accounts; $profiles"
}

# Reads the owner's data on kestrel-api37 again and compares it with -Before, from Get-OwnerDataState. Returns a message
# for each change (Get-OwnerDataChange), or one that says that the data could not be read, because the accounts could
# not be read or Kestrel answered in another form; nothing when all is as before. It writes nothing, so that each script
# reports the messages in its own way.
function Compare-OwnerData([string]$Serial, $Before, [string]$During) {
    $after = try {
        Get-OwnerDataState -Serial $Serial
    } catch {
        "The owner's data on $Serial could not be read after ${During} ($($_.Exception.Message)), so it was not checked there."
        return
    }
    Get-OwnerDataChange -Before $Before -After $after -Serial $Serial -During $During
}

# The handover from a build that reads the old routines with repairs (plan 8F) --------------------------------------

# A plan 8E build reads the owner's old routines, at every start of its process (the debug canaries' cleanup), with
# SettingsStore.get, which deletes a row that fails its check; any content call, such as a hook, provider-standin or
# owner-check, starts that process. From plan 8F's Task 5 on, every build reads them strictly and says so in its assets
# (app\traits.txt, as build/traits.txt): so an install over an older build on kestrel-api37 starts nothing of it, and
# runs every check that needs Kestrel's answer against the new build, right after the install (review round 2, C1).

# The asset of a build's traits, one per line, and the trait of a build whose every read of the old routines is strict.
$BuildTraitsAsset = 'assets/build/traits.txt'
$StrictLegacyReadsTrait = 'strict-legacy-reads'

# Whether the Kestrel that $Serial has installed reads the old routines strictly, from its APK's traits, with 'pm list
# packages', 'pm path' and the device's unzip only, which start no process of it. Answers Strict (its traits name
# strict-legacy-reads), Legacy (its APK holds no traits, or traits without that one: an older build), Unknown (its APK
# cannot be read, so nothing can tell) or NotInstalled.
function Get-InstalledBuildTraits([string]$Serial) {
    if ((Get-KestrelPackageNames -Serial $Serial) -notcontains 'dev.kestrel') { return 'NotInstalled' }
    try {
        $paths = @(Invoke-SettingsCommand -Serial $Serial -Command 'pm path dev.kestrel' | ForEach-Object { "$_".Trim() } | Where-Object { $_ -match '^package:\S+/base\.apk$' })
        if ($paths.Count -ne 1) { return 'Unknown' }
        $apk = $paths[0] -replace '^package:', ''
        $traits = @(Invoke-SettingsCommand -Serial $Serial -Command "unzip -p '$apk' $BuildTraitsAsset" | ForEach-Object { "$_".Trim() })
    } catch {
        return 'Unknown'
    }
    if ($traits -contains $StrictLegacyReadsTrait) { 'Strict' } else { 'Legacy' }
}

# The ids of Kestrel's main process on $Serial as 'pidof dev.kestrel' prints them, empty when it does not run; it starts
# nothing.
function Get-KestrelProcessIds([string]$Serial) {
    (@(Invoke-SettingsCommand -Serial $Serial -Command 'pidof dev.kestrel || true') -join ' ').Trim()
}

# scripts\install.ps1's start on an owner's device: it reads the installed build's traits and returns $null
# when the install keeps its usual order (not an owner's device, Kestrel not installed, or a Strict build).
# For a Legacy build it makes no content call and no 'am' command: it writes why the owner's folder check waits for the
# new build, and returns the handover's record, the accounts (Get-OwnerDataState -NoKestrelCalls) and Kestrel's
# process ids before the build, for Complete-InstallHandover. It throws, before anything is built, when the traits
# cannot be read, and for the fixture app or a release build over a Legacy build, which give no hooks to check after it.
function Start-InstallHandover([string]$Serial, [switch]$TestApp, [switch]$Release) {
    if (-not (Test-OwnerDevice -Serial $Serial)) { return $null }
    $traits = Get-InstalledBuildTraits -Serial $Serial
    if ($traits -eq 'Unknown') {
        throw ("Refusing to install on ${Serial}: the installed Kestrel's APK cannot be read, so nothing can tell whether it reads the owner's old " +
            'routines strictly, and no call may start it (plan 8F). Nothing was built or installed.')
    }
    if ($traits -ne 'Legacy') { return $null }
    if ($TestApp -or $Release) {
        throw ("Refusing to install on ${Serial}: the installed Kestrel reads the owner's old routines with repairs, so install the current debug " +
            'build with scripts\install.ps1 first, which hands over without starting it (plan 8F). Nothing was built or installed.')
    }
    Write-Host "The owner's folder check before the install is skipped: the installed build reads the old routines with repairs; the folder check runs after the install."
    [pscustomobject]@{ OwnerData = Get-OwnerDataState -Serial $Serial -NoKestrelCalls; Process = Get-KestrelProcessIds -Serial $Serial }
}

# Installs Kestrel's APK $Path over a Legacy build on $Serial, after Start-InstallHandover's $Handover: the database
# versions are compared (Assert-NoDatabaseDowngrade, which reads the APKs only), then Kestrel's process ids are read
# again right before 'adb install', and a process that started or ended meanwhile, which a Legacy build's start may
# have been, refuses the install; the install itself ends the old process, and nothing force-stops it, because the
# system's bindings would then start it again. After the install, against the new build: the owner's folder
# (Assert-NoOwnerFolder), the profiles (provider-standin) with the accounts compared with $Handover's, and owner-check,
# whose hashes it writes for the operator. Returns 0, or 1 with the reason in red when it refused or a check failed.
function Complete-InstallHandover([string]$Serial, [string]$Path, $Handover, [Nullable[int]]$StatedInstalledVersion) {
    Assert-NoDatabaseDowngrade -Serial $Serial -BuildVersion (Get-ApkDatabaseVersion -Path $Path) -Build $Path -StatedInstalledVersion $StatedInstalledVersion
    $process = Get-KestrelProcessIds -Serial $Serial
    if ($process -ne $Handover.Process) {
        Write-Host ("Refusing to install on ${Serial}: Kestrel's process changed since the build began ('$($Handover.Process)' before, '$process' now), " +
            'so the installed build may have started and read the owner''s old routines with repairs. Nothing was installed.') -ForegroundColor Red
        return 1
    }
    $code = Install-DeviceApk -Serial $Serial -Path $Path
    if ($code -ne 0) { return $code }
    try {
        Assert-NoOwnerFolder -Serial $Serial
        $after = Get-OwnerDataState -Serial $Serial
        if (-not $after.Profiles) { throw "provider-standin of the new build did not answer ($($after.ProfilesUnread))" }
        $changes = @(Get-OwnerDataChange -Before $Handover.OwnerData -After $after -Serial $Serial -During 'the install')
        if ($changes.Count -gt 0) { throw ($changes -join ' ') }
        $check = Read-OwnerFolderAnswer -Serial $Serial
        $pairs = ConvertFrom-HookPairs $check
        foreach ($name in 'store', 'memory', 'settings', 'ownerFolder', 'folder') {
            if (-not $pairs.Contains($name)) { throw "the owner-check of the new build has no $name=: '$check'" }
        }
    } catch {
        Write-Host "The checks after the install on $Serial failed: $($_.Exception.Message)" -ForegroundColor Red
        return 1
    }
    Write-Host (Format-OwnerDataState $after $Serial)
    Write-Host "The owner-check of the new build: $check"
    0
}

# The health of kestrel-api37 ---------------------------------------------------------------------------------------

# kestrel-api37 degrades under long test activity, not with its uptime (the debugging of plan 7G's TouchCommandsTest,
# part 2, Finding 5): the sensors HAL climbs to 90 % of one CPU, system_server blocks for up to 87 s, apps get ANRs and
# system_server restarts, and the tests then fail for reasons that are not Kestrel's. Only a cold boot brings it back,
# because the Quick Boot snapshot would bring the degraded state back too. So each gate reads two measures on
# kestrel-api37 before it starts (Assert-EmulatorHealthy), in Android, through adb:
#   - the CPU use of the sensors HAL, by its name in $EmulatorSensorsProcesses, over $EmulatorHealthSampleSeconds seconds, in % of one
#     CPU. Healthy, it used 1 to 6 % (about 6 % in the first minutes after a cold boot, then about 1.2 % while idle,
#     and 5 % during a suite of the :app device tests, as debug-emu-load-report.md measured again);
#     degraded, 8 to 52 % from the 13th minute of test runs on, and up to 90 % when the tests failed. The limit,
#     $EmulatorSensorsCpuLimit = 30 %, is five times the healthy maximum. Under a gate's own test activity the HAL can
#     pass it briefly, so it holds only for the reading before a gate starts, when no test runs.
#   - the CPU use of all of Android over the same window, from the 'cpu' line of /proc/stat: the time that its CPUs
#     were neither idle nor waiting for I/O, in CPUs, so the limit does not depend on the number of CPUs (6 on
#     kestrel-api37 since emu-config-report.md; 4 before). The debugging of the emulator's load
#     (debug-emu-load-report.md, 4 CPUs) measured it: at rest 0.02 to 0.06 CPUs, both 2 minutes after a cold boot and
#     minutes after a suite; 3.4 to 4 CPUs in the boot's first minute, 0.5 CPUs at 72 s and under 0.04 CPUs from about
#     100 s on; 2.4 CPUs during a suite of the :app device tests. With 6 CPUs (emu-config-report.md) it used 0.02 to
#     0.04 CPUs at rest, 5.7 CPUs about 1 minute into a cold boot and 0.15 CPUs 30 s later, and 1.7 to 2.0 CPUs during
#     the instant commands' tests. The limit, $EmulatorBusyCpusLimit = 1 CPU, is about 18 times the use at rest and
#     twice the boot's tail at 72 s, so a gate starts on an emulator that has settled, and well below a running suite's
#     use, so a gate does not start on an emulator that something still keeps busy. The load averages are no measure:
#     the averages over 5 and 15 minutes still hold the cold boot (whose 1-minute average reaches 16) or the last suite
#     for minutes after they end, so they refuse a healthy emulator after a boot or pass a busy one whose load has only
#     just begun.
# The two measures have two jobs: the HAL's limit finds the degradation, which a cold boot cures, and the CPU use of all
# of Android finds an emulator on which something runs now, whose refusal must not advise a cold boot that would end
# that job (Get-EmulatorHealthProblem's kinds, and $EmulatorBusySeconds below).
# The host's process list cannot tell the sensors HAL from the rest of the emulator, because one qemu process runs all
# of Android, so the reading comes from Android's /proc.
# The sensors HAL's process has the name that the AVD's system image gives it: the AIDL HAL on kestrel-api37's Android 17,
# and the HIDL 2.1 HAL on kestrel-aw's Android 13 (plan 9B), which run one of them each. $EmulatorSensorsName names them in
# the messages.
$EmulatorSensorsProcesses = @('android.hardware.sensors-service.multihal', 'android.hardware.sensors@2.1-service.multihal')
$EmulatorSensorsName = $EmulatorSensorsProcesses -join ' or '
$EmulatorHealthSampleSeconds = 10
$EmulatorSensorsCpuLimit = 30
$EmulatorBusyCpusLimit = 1

# The device shell's command that reads the measures: the sensors HAL's process ID, the clock ticks per second, the
# number of CPUs, then twice, $Seconds apart, /proc/uptime with the HAL's /proc/<pid>/stat, and the 'cpu' line of
# /proc/stat. Each line starts with its name and '='. It has no double quotes, which Windows PowerShell 5.1 would not
# pass on to adb.
function Format-EmulatorHealthCommand([int]$Seconds = $EmulatorHealthSampleSeconds) {
    'p=$(pidof ' + ($EmulatorSensorsProcesses -join ' ') + '); echo pid=$p; echo ticks=$(getconf CLK_TCK); echo cpus=$(nproc); ' +
    'echo first=$(cat /proc/uptime) $(cat /proc/$p/stat); echo firstcpu=$(head -n 1 /proc/stat); sleep ' + $Seconds + '; ' +
    'echo second=$(cat /proc/uptime) $(cat /proc/$p/stat); echo secondcpu=$(head -n 1 /proc/stat)'
}

# Reads the answer of Format-EmulatorHealthCommand's command: the sensors HAL's CPU use in % of one CPU between the two
# samples (SensorsCpuPercent), the CPUs' worth of time that all of Android used between them (BusyCpus), the number of
# CPUs (Cpus) and the seconds between the samples (Seconds). Throws System.IO.InvalidDataException that names what is
# missing when the answer cannot be read, for example when the HAL does not run, or ran under another process ID at the
# second sample.
function ConvertFrom-EmulatorHealthAnswer([string[]]$Lines) {
    $values = @{}
    foreach ($line in $Lines) {
        if ("$line" -match '^(\w+)=(.*)$') { $values[$Matches[1]] = $Matches[2].Trim() }
    }
    $fail = { param($what) throw [System.IO.InvalidDataException]::new("$what in the answer '$($Lines -join ' | ')'") }
    if ("$($values['pid'])" -notmatch '^\d+$') { & $fail "no process ID of $EmulatorSensorsName" }
    if ("$($values['ticks'])" -notmatch '^[1-9]\d*$') { & $fail 'no clock ticks per second' }
    if ("$($values['cpus'])" -notmatch '^[1-9]\d*$') { & $fail 'no number of CPUs' }
    $samples = foreach ($name in 'first', 'second') {
        # The uptime, the idle time, then the stat: the process ID, its name in parentheses, and from the state on the
        # fields 3 to 52, of which utime and stime are the 14th and the 15th.
        if ("$($values[$name])" -notmatch '^(\d+(?:\.\d+)?) \S+ (\d+) \(.*\) (.*)$' -or $Matches[2] -ne $values['pid']) {
            & $fail "no $name sample of $EmulatorSensorsName under the process ID $($values['pid'])"
        }
        $uptime = [double]::Parse($Matches[1], [Globalization.CultureInfo]::InvariantCulture)
        $fields = $Matches[3] -split ' '
        if ($fields.Count -lt 13 -or $fields[11] -notmatch '^\d+$' -or $fields[12] -notmatch '^\d+$') { & $fail "no CPU times in the $name sample" }
        [pscustomobject]@{ Uptime = $uptime; Ticks = [long]$fields[11] + [long]$fields[12] }
    }
    $seconds = $samples[1].Uptime - $samples[0].Uptime
    if ($seconds -le 0) { & $fail 'no time between the two samples' }
    $cpuSamples = foreach ($name in 'firstcpu', 'secondcpu') {
        # The CPUs' times since the boot: user, nice, system, idle, iowait, irq, softirq and steal; the guest times
        # after them are already part of user and nice.
        if ("$($values[$name])" -notmatch '^cpu ((?:\d+ ){7}\d+)(?: |$)') { & $fail "no $name sample of /proc/stat" }
        $times = [long[]]($Matches[1] -split ' ')
        [pscustomobject]@{ Total = ($times | Measure-Object -Sum).Sum; Idle = $times[3] + $times[4] }
    }
    $total = $cpuSamples[1].Total - $cpuSamples[0].Total
    if ($total -le 0) { & $fail 'no CPU time between the two samples of /proc/stat' }
    $cpus = [int]$values['cpus']
    [pscustomobject]@{
        SensorsCpuPercent = ($samples[1].Ticks - $samples[0].Ticks) / [double]$values['ticks'] / $seconds * 100
        BusyCpus = ($total - ($cpuSamples[1].Idle - $cpuSamples[0].Idle)) / [double]$total * $cpus
        Cpus = $cpus
        Seconds = $seconds
    }
}

# Returns a problem for each measure of a reading (ConvertFrom-EmulatorHealthAnswer) that is above its limit, with its
# kind: Degraded for the sensors HAL, whose climb is the known degradation that only a cold boot cures, and Busy for the
# CPU use of all of Android, which shows that something runs on the emulator now. Nothing for a healthy emulator.
function Get-EmulatorHealthProblems($Reading) {
    $invariant = [Globalization.CultureInfo]::InvariantCulture
    if ($Reading.SensorsCpuPercent -gt $EmulatorSensorsCpuLimit) {
        [pscustomobject]@{
            Kind = 'Degraded'
            Text = "the sensors HAL ($EmulatorSensorsName) used $($Reading.SensorsCpuPercent.ToString('0.0', $invariant)) % of one CPU over " +
                "$($Reading.Seconds.ToString('0.0', $invariant)) s, above the limit of $EmulatorSensorsCpuLimit %"
        }
    }
    if ($Reading.BusyCpus -gt $EmulatorBusyCpusLimit) {
        [pscustomobject]@{
            Kind = 'Busy'
            Text = "Android used $(Format-EmulatorBusy $Reading) over $($Reading.Seconds.ToString('0.0', $invariant)) s, above the limit of " +
                "$EmulatorBusyCpusLimit CPU"
        }
    }
}

# Describes the CPU use of all of Android in a reading, in CPUs and in % of all of them.
function Format-EmulatorBusy($Reading) {
    $invariant = [Globalization.CultureInfo]::InvariantCulture
    "$($Reading.BusyCpus.ToString('0.00', $invariant)) of its $($Reading.Cpus) CPUs " +
    "($(($Reading.BusyCpus / $Reading.Cpus * 100).ToString('0.0', $invariant)) %)"
}

# Describes a reading in one line.
function Format-EmulatorHealth($Reading) {
    $invariant = [Globalization.CultureInfo]::InvariantCulture
    "over $($Reading.Seconds.ToString('0.0', $invariant)) s, the sensors HAL used " +
    "$($Reading.SensorsCpuPercent.ToString('0.0', $invariant)) % of one CPU, and Android used $(Format-EmulatorBusy $Reading)"
}

# Reads the measures on the device, which takes $EmulatorHealthSampleSeconds seconds (ConvertFrom-EmulatorHealthAnswer).
# Assert-TestDevice must have accepted the serial.
function Read-EmulatorHealth([string]$Serial) {
    ConvertFrom-EmulatorHealthAnswer @(Invoke-SettingsCommand -Serial $Serial -Command (Format-EmulatorHealthCommand))
}

# Reads the measures once on the test AVD $Serial and returns why it is not healthy, as a Kind and a Text: Degraded when the
# sensors HAL is above its limit, whatever else is, or when the measures cannot be read, because a degraded emulator
# also answers badly; Busy when only the CPU use of all of Android is above its limit. Returns nothing when it is
# healthy, and then writes the reading. Assert-TestDevice must have accepted the serial.
function Get-EmulatorHealthProblem([string]$Serial) {
    $name = (Get-AcceptedTestAvd -Serial $Serial).Name
    try {
        $reading = Read-EmulatorHealth -Serial $Serial
    } catch {
        return [pscustomobject]@{ Kind = 'Degraded'; Text = "the health of $name could not be read ($($_.Exception.Message))" }
    }
    $problems = @(Get-EmulatorHealthProblems $reading)
    if ($problems.Count -eq 0) {
        Write-Host "$name ($Serial) is healthy: $(Format-EmulatorHealth $reading)."
        return
    }
    $texts = ($problems | ForEach-Object Text) -join '; '
    if (@($problems | Where-Object Kind -EQ 'Degraded').Count -gt 0) {
        return [pscustomobject]@{ Kind = 'Degraded'; Text = "$name has degraded: $texts" }
    }
    [pscustomobject]@{ Kind = 'Busy'; Text = "$name is busy: $texts" }
}

# A reading takes $EmulatorHealthSampleSeconds on the device; $EmulatorHealthReadSeconds allows for adb around it.
$EmulatorHealthReadSeconds = $EmulatorHealthSampleSeconds + 5

# Reads the health of the test AVD $Serial (Get-EmulatorHealthProblem) until a reading passes or finds a problem whose kind is
# not in $RetryKinds, with a pause of $PauseSeconds before each reading after the first, all within $Seconds from the
# start of the first reading: it starts no pause after which the next reading could end later. Returns the last
# problem, or nothing when a reading passed.
function Read-EmulatorHealthWithin([string]$Serial, [int]$Seconds, [int]$PauseSeconds, [string[]]$RetryKinds) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ($true) {
        $problem = Get-EmulatorHealthProblem -Serial $Serial
        if (-not $problem -or $problem.Kind -notin $RetryKinds) { return $problem }
        if ((Get-Date).AddSeconds($PauseSeconds + $EmulatorHealthReadSeconds) -gt $deadline) { return $problem }
        Write-Host "$((Get-AcceptedTestAvd -Serial $Serial).Name) ($Serial) is not ready yet ($($problem.Text)); reading it again in $PauseSeconds s."
        Start-Sleep -Seconds $PauseSeconds
    }
}

# A gate reads a busy kestrel-api37 again, after each pause of $EmulatorBusyPauseSeconds, for $EmulatorBusySeconds. That
# outlasts the short loads that end by themselves: a cold boot's tail (12 % at 72 s, under 1 % from about 100 s on), an
# install's tail and the end of the previous task of an evaluation sitting. A job that still keeps Android above its
# limit after that, such as another agent's suite (about 2 CPUs for its whole length), is running, and the gate
# refuses with the advice to wait for it or to look at what runs. It never advises a cold boot then, which would end that
# job: a busy emulator counts as degraded only when the sensors HAL is above its limit too, because that climb is the
# one sign of the known degradation, and the HAL stays within its healthy range during a suite (5 % in
# debug-emu-load-report.md).
$EmulatorBusySeconds = 120
$EmulatorBusyPauseSeconds = 20

# The setup of a test AVD for every run (AGENTS.md, docs\testing.md): the CPUs of its hardware in scripts\lib\test-avds.json
# (6, the most that the emulator gives an x86_64 AVD; with 6 instead of 4 the instant commands' tests all passed and took
# 1 to 3 % less time, emu-config-report.md), from hw.cpu.ncore in its config.ini, which scripts\create-avd.ps1 writes, software rendering, $KestrelEmulatorGpu, which
# scripts\start-emulator.ps1 and scripts\cold-boot.ps1 start it with ($KestrelEmulatorGpu in scripts\lib\Kestrel.ps1
# says why), and the emulator's crash reporter off, $EmulatorCrashReportMode, which every script's start gives it
# (Start-EmulatorProcess; $EmulatorCrashReportMode says why). A gate refuses an emulator that runs otherwise, rather than
# warn and run: with the graphics card the instant commands' tests failed and slowed down within 25 minutes
# (emu-config-report.md), and with the crash reporter on a crash of the emulator leaves it frozen instead of ended, so a
# run would end in failures that are not Kestrel's, or wait on a frozen emulator, after a long suite, and a warning goes
# unread in its output; a refusal changes nothing on the device, and its fix, a cold boot after create-avd.ps1, takes
# minutes.

# Reads how the running test AVD $Serial is set up: the CPUs that Android counts ('nproc'), as Cpus, or $null with
# CpusAnswer saying what came instead; whether the emulator's qemu process was found (Process); and the -gpu and
# -crash-report-mode options of its command line (Gpu and CrashReports, each $null without one). Assert-TestDevice must
# have accepted the serial.
function Read-EmulatorSetup([string]$Serial) {
    $answer = try { "$(@(Invoke-SettingsCommand -Serial $Serial -Command 'nproc') -join ' ')".Trim() } catch { $_.Exception.Message }
    $process = Get-EmulatorProcess (Get-AcceptedTestAvd -Serial $Serial).Name | Select-Object -First 1
    [pscustomobject]@{
        Cpus = if ($answer -match '^\d+$') { [int]$answer } else { $null }
        CpusAnswer = $answer
        Process = [bool]$process
        Gpu = if ($process) { ConvertFrom-EmulatorGpuCommandLine $process.CommandLine } else { $null }
        CrashReports = if ($process) { ConvertFrom-EmulatorCrashReportCommandLine $process.CommandLine } else { $null }
        Grpc = if ($process) { ConvertFrom-EmulatorOptionCommandLine $process.CommandLine 'grpc' } else { $null }
    }
}

# Why the test AVD $AvdName on $Serial, set up as $Setup says (Read-EmulatorSetup), is not set up for a run, with the fix, or
# nothing. Each AVD needs the CPUs of its own hardware, and the benchmark AVD its gRPC port (scripts\lib\TestAvds.ps1).
function Get-EmulatorSetupProblem($Setup, [string]$Serial, [string]$AvdName) {
    $avd = Get-TestAvd -Name $AvdName
    if (-not $avd) { throw "$AvdName is not a test AVD of $TestAvdsFile." }
    $cpus = [int]$avd.Hardware['cpus']
    $problems = @()
    if ($null -eq $Setup.Cpus) {
        $problems += "its number of CPUs could not be read ('nproc' answered '$($Setup.CpusAnswer)')"
    } elseif ($Setup.Cpus -ne $cpus) {
        $problems += "it runs with $($Setup.Cpus) CPUs, not $cpus"
    }
    if (-not $Setup.Process) {
        $problems += 'its qemu process was not found, so its GPU mode and its crash reporter are unknown'
    } else {
        if ($Setup.Gpu -cne $KestrelEmulatorGpu) {
            $running = if ($Setup.Gpu) { "with -gpu $($Setup.Gpu)" } else { 'without a -gpu option' }
            $problems += "it runs $running, not with -gpu $KestrelEmulatorGpu"
        }
        if (-not $Setup.CrashReports) {
            $problems += 'it runs without a -crash-report-mode option, so its crash reporter is on'
        } elseif ($Setup.CrashReports -cne $EmulatorCrashReportMode) {
            $problems += "it runs with -crash-report-mode $($Setup.CrashReports), not with -crash-report-mode $EmulatorCrashReportMode"
        }
        if ($avd -and $avd.GrpcPort -and "$($Setup.Grpc)" -cne "$($avd.GrpcPort)") {
            $running = if ($Setup.Grpc) { "with -grpc $($Setup.Grpc)" } else { 'without a -grpc option' }
            $problems += "it runs $running, not with -grpc $($avd.GrpcPort), which AndroidWorld's controller connects to"
        }
    }
    if ($problems.Count -eq 0) { return }
    $coldBoot = "scripts\cold-boot.ps1 -Serial $Serial, which starts it with -gpu $KestrelEmulatorGpu and -crash-report-mode $EmulatorCrashReportMode"
    $fix = if ($null -ne $Setup.Cpus -and $Setup.Cpus -ne $cpus) {
        "Run scripts\create-avd.ps1, which sets hw.cpu.ncore=$cpus in its config.ini, and then cold-boot it with $coldBoot"
    } else {
        "Cold-boot it with $coldBoot"
    }
    "$AvdName is not set up for a run: $($problems -join '; '). Every run needs $cpus CPUs, -gpu " +
    "$KestrelEmulatorGpu and the emulator's crash reporter off (-crash-report-mode $EmulatorCrashReportMode): with the " +
    "graphics card the instant commands' tests failed, and after a crash the crash reporter leaves the emulator frozen " +
    "(docs\testing.md). $fix, and then run this again."
}

# The refusal of a gate on a device that Assert-TestDevice accepted: on a test AVD, when it is not set up for a run
# (Read-EmulatorSetup and Get-EmulatorSetupProblem), a Misconfigured one at once, before any reading of its health; else when
# Get-EmulatorHealthProblem finds a problem that stays (a Busy one after $EmulatorBusySeconds of readings), its Kind and
# its Message; nothing for a healthy test AVD, and nothing on the A71, where it reads nothing. A Misconfigured
# refusal advises scripts\create-avd.ps1 for the CPUs and a cold boot, a Degraded one a cold boot, and a Busy one waiting
# for the job that runs. scripts\eval.ps1 ends with an exit code of its own for each kind.
function Get-EmulatorHealthRefusal([string]$Serial) {
    if (-not (Test-KestrelEmulatorDevice -Serial $Serial)) { return }
    $name = (Get-AcceptedTestAvd -Serial $Serial).Name
    $setup = Get-EmulatorSetupProblem -Setup (Read-EmulatorSetup -Serial $Serial) -Serial $Serial -AvdName $name
    if ($setup) { return [pscustomobject]@{ Kind = 'Misconfigured'; Message = "Refusing to start on ${Serial}: $setup" } }
    $problem = Read-EmulatorHealthWithin -Serial $Serial -Seconds $EmulatorBusySeconds -PauseSeconds $EmulatorBusyPauseSeconds -RetryKinds 'Busy'
    if (-not $problem) { return }
    $message = if ($problem.Kind -eq 'Busy') {
        "Refusing to start on ${Serial}: $($problem.Text), and stayed above it for $($EmulatorBusySeconds / 60) minutes. " +
        "Something runs on $name, such as another test run, an install or an evaluation task: wait for the running " +
        "job to end, or check what runs (adb -s $Serial shell top -b -n 1), and then run this again."
    } else {
        "Refusing to start on ${Serial}: $($problem.Text). Cold-boot it with scripts\cold-boot.ps1 -Serial $Serial, and then run this again."
    }
    [pscustomobject]@{ Kind = $problem.Kind; Message = $message }
}

# Every gate (scripts\connected-test.ps1, voice-test.ps1, command-test.ps1 and listen-check.ps1) calls this before it
# starts on a device that Assert-TestDevice accepted, and throws the message of Get-EmulatorHealthRefusal's refusal.
function Assert-EmulatorHealthy([string]$Serial) {
    $refusal = Get-EmulatorHealthRefusal -Serial $Serial
    if ($refusal) { throw $refusal.Message }
}

# The cold boot of a test AVD ---------------------------------------------------------------------------------------

# Android stays busy for the first minute or two after a cold boot (86 to 99 % of its CPUs in the first minute, 12 % at
# 72 s, under 1 % from about 100 s on), so the cold boot reads the health right after the boot and again after each
# pause of $ColdBootHealthPauseSeconds, until a reading passes, within $ColdBootHealthSeconds (Read-EmulatorHealthWithin).
$ColdBootHealthSeconds = 300
$ColdBootHealthPauseSeconds = 30

# Waits until the test AVD $Serial passes the gates' health check, whatever its problem, and throws with the last problem
# when it has not passed within $ColdBootHealthSeconds.
function Wait-EmulatorHealthy([string]$Serial) {
    $problem = Read-EmulatorHealthWithin -Serial $Serial -Seconds $ColdBootHealthSeconds -PauseSeconds $ColdBootHealthPauseSeconds -RetryKinds 'Degraded', 'Busy'
    if (-not $problem) { return }
    throw ("$((Get-AcceptedTestAvd -Serial $Serial).Name) ($Serial) was cold-booted, but it did not pass the gates' health check within " +
        "$($ColdBootHealthSeconds / 60) minutes: $($problem.Text). Look for what loads the emulator " +
        'or this computer, such as a Gradle build, and run scripts\cold-boot.ps1 again.')
}
# Cold-boots the test AVD on $Serial, kestrel-api37, a clean one such as kestrel-api37b, or the benchmark AVD kestrel-aw,
# without a window, and checks around the boot the data that kestrel-api37 and kestrel-aw hold; docs\testing.md asks for
# it before each long device suite, because only a cold boot brings back an emulator that degraded (see above). In order:
#   1. Assert-TestDevice, and a refusal of every device that is no test AVD;
#   2. the guard before the boot (Start-DeviceDataGuard): on kestrel-api37 the owner's data (Get-OwnerDataState), and it
#      refuses to boot when Kestrel's profiles cannot be read, as well as when Kestrel answers in another form, as an
#      older build does: AGENTS.md asks that the default profile keeps its kind, its ID and its stored credential
#      through a run on kestrel-api37, and a check after the boot alone could not tell the owner's profile from one that
#      replaced it; on a clean AVD the check that it holds no Google account and no Copilot profile (Assert-CleanAvd);
#      on kestrel-aw its guard (Assert-BenchmarkAvd), which refuses a Google account, and an installed Kestrel whose
#      profiles cannot be read, for the same reason. Refusing changes nothing on the device;
#   3. Restart-KestrelEmulator without a window and with the GPU mode $Gpu, which closes nothing unless the
#      emulator's console answers exactly a test AVD's name, nor when this computer has no room for it beside the other
#      emulators (read under the lock of the emulator starts, Use-EmulatorStartLock), closes it through
#      Stop-KestrelEmulator ('sync' in Android, then 'adb emu kill'), starts it from a cold boot with the GPU mode $Gpu,
#      checks that Kestrel's package still has its APK ('pm path dev.kestrel'; it installs nothing when it does not),
#      and checks that it came back headless under the same serial;
#   4. the wait until the emulator passes the gates' health check (Wait-EmulatorHealthy), so that a gate that starts
#      after the cold boot accepts it, and so that the next step reads Kestrel's hook on a settled Android: right after
#      the boot Android is busy, and the hook could not be read then (plan 9B's fix round 2);
#   5. the guard after the boot (Complete-DeviceDataGuard): the owner's data compared with the data before it, the clean
#      AVD checked again, or kestrel-aw's profile compared with the one before it.
# Throws with the reason when a step fails, the owner's data or kestrel-aw's profile changed, or a clean AVD is not clean.
function Invoke-KestrelColdBoot([string]$Serial, [string]$Gpu = $KestrelEmulatorGpu) {
    Assert-EmulatorGpuMode $Gpu
    Assert-TestDevice -Serial $Serial -Needs clean, benchmark
    $avd = Get-AcceptedTestAvd -Serial $Serial
    if (-not $avd) { throw "Refusing to cold-boot ${Serial}: only the test AVDs are cold-booted." }
    $guard = Start-DeviceDataGuard -Serial $Serial
    if ($guard.Kind -ceq 'owner' -and -not $guard.Before.Profiles) {
        throw ("Refusing to cold-boot ${Serial}: Kestrel's profiles could not be read before the boot ($($guard.Before.ProfilesUnread)), " +
            "so the boot could not check that the default profile keeps its ID and its credential (AGENTS.md). Make Kestrel " +
            'answer scripts\hook.ps1 provider-standin first; for an emulator that does not answer, close it as docs\testing.md says.')
    }
    $problem = Restart-KestrelEmulator -Serial $Serial -Window $false -Gpu $Gpu
    if ($problem) { throw "The cold boot of $($avd.Name) failed: $problem." }
    Wait-EmulatorHealthy -Serial $Serial
    $changes = @(Complete-DeviceDataGuard -Guard $guard -Serial $Serial -During 'the cold boot')
    if ($changes.Count -gt 0) { throw ($changes -join ' ') }
    $state = if ($guard.Kind -cin 'owner', 'benchmark') { Format-OwnerDataState $guard.Before $Serial } else { 'it holds no Google account and no Copilot profile' }
    Write-Host "$($avd.Name) ($Serial) was cold-booted; $state, as before."
}
