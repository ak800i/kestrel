# Tests of scripts\lib\Repository.ps1: the repository that the scripts build and read, whatever the current folder is,
# and the database version of the repository, of a commit and of an APK. The library runs from a copy in a repository in
# the test drive, with a fake gradlew.bat and real git, so the tests need no build and no device. scripts\test-scripts.ps1
# runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $ErrorActionPreference = 'Stop'
    $root = Join-Path $TestDrive 'repository'
    . "$PSScriptRoot\ScriptLibrary.ps1"
    Copy-ScriptLibrary -Root $root -Library 'Repository.ps1', 'DeviceGuard.ps1'
    # This computer for the memory guard of every Gradle run (Wait-GradleMemory), from the files of Set-FakeHostRoom.
    Set-FakeHostRoom -Root $root
    . (Join-Path $root 'scripts\lib\Kestrel.ps1')
    . (Join-Path $root 'scripts\lib\Repository.ps1')
    . (Join-Path $root 'scripts\lib\DeviceGuard.ps1')
    # Another folder, with a gradlew.bat of its own, from which the tests call the library.
    $elsewhere = Join-Path $TestDrive 'elsewhere'
    New-Item -ItemType Directory -Path $elsewhere | Out-Null
    foreach ($folder in $root, $elsewhere) {
        $fixture = Join-Path $folder 'fake-gradlew.ps1'
        Set-Content -LiteralPath $fixture -Value @(
            '[IO.File]::WriteAllText((Join-Path $PSScriptRoot ''gradlew-call.txt''), "$PSScriptRoot $((Get-Location).ProviderPath) $($args -join '' '')")'
            'exit 3'
        )
        New-TestScriptLauncher -Path (Join-Path $folder (Get-HostProgramName 'gradlew' '.bat')) -Script $fixture
    }
}

Describe 'Get-RepositoryRoot and Invoke-RepositoryGradle' {
    It 'builds the enclosing worktree, not a tooling bundle under its build directory or the caller folder' {
        $target = Join-Path $TestDrive 'historical checkout'
        $bundle = Join-Path $target 'build/clean-host'
        Copy-ScriptLibrary -Root $bundle -Library 'Repository.ps1', 'Models.ps1'
        & git -C $target init --quiet
        $LASTEXITCODE | Should -Be 0
        . (Join-Path $bundle 'scripts/lib/Repository.ps1')
        Get-RepositoryRoot | Should -BeExactly $target
        $models = New-Item -ItemType Directory -Path (Join-Path $target 'models')
        Set-Content -LiteralPath (Join-Path $models.FullName 'manifest.json') -Value '{"format":1,"models":[{"id":"historical","files":[]}]}'
        . (Join-Path $bundle 'scripts/lib/Models.ps1')
        (Read-ModelManifest).models[0].id | Should -BeExactly 'historical'
    }

    It 'name the repository of the library, and run its Gradle wrapper in its folder, from another folder' {
        Push-Location -LiteralPath $elsewhere
        try {
            Get-RepositoryRoot | Should -BeExactly $root

            Invoke-RepositoryGradle @(':app:assembleDebug', 'kestrelAudit')

            $LASTEXITCODE | Should -Be 3
            (Get-Location).ProviderPath | Should -BeExactly $elsewhere
        } finally {
            Pop-Location
        }
        (Get-Content -LiteralPath (Join-Path $root 'gradlew-call.txt')) | Should -BeExactly "$root $root --console=plain :app:assembleDebug kestrelAudit"
        Join-Path $elsewhere 'gradlew-call.txt' | Should -Not -Exist
    }

    # Gate 8H-3: the memory guard of d26b33cc guarded only scripts\gradle.ps1; it is now in the scripts' one way to Gradle,
    # so connected-test.ps1 and install.ps1 wait too.
    It 'waits, before every Gradle run that names a task, for the room of a Gradle run beside two emulators, and refuses without it; --stop goes at once' {
        $call = Join-Path $root 'gradlew-call.txt'
        Remove-Item -LiteralPath $call -ErrorAction SilentlyContinue
        Set-Content -LiteralPath (Join-Path $root 'fake-emulators.txt') -Value 'kestrel-api37', 'kestrel-api37b'
        Set-Content -LiteralPath (Join-Path $root 'fake-memory.txt') -Value '1659', '9000'
        try {
            { Invoke-RepositoryGradle @(':app:connectedDebugAndroidTest') } | Should -Throw -ExpectedMessage 'Refusing to start Gradle beside kestrel-api37 and kestrel-api37b: after 0 minutes, the commit headroom is 9000 MB*'
            $call | Should -Not -Exist

            Invoke-RepositoryGradle @('--stop')
            (Get-Content -LiteralPath $call) | Should -BeExactly "$root $root --console=plain --stop"

            # The resident daemons of the last run hold most of what the next one needs, and it reuses them (gate 8H-3).
            Set-Content -LiteralPath (Join-Path $root 'fake-gradle-room.txt') -Value '3600', '3200'
            Invoke-RepositoryGradle @(':app:assembleDebug')
            (Get-Content -LiteralPath $call) | Should -BeExactly "$root $root --console=plain :app:assembleDebug"
        } finally {
            Remove-Item -LiteralPath (Join-Path $root 'fake-emulators.txt'), (Join-Path $root 'fake-memory.txt'), (Join-Path $root 'fake-gradle-room.txt') -ErrorAction SilentlyContinue
        }
    }

    # CI's build job, 2026-12-12: the workflow gave gradle.ps1 --console=plain, which this function passes itself, and Gradle
    # refuses a second --console option, even an identical one, with its usage text. A caller's console option is refused
    # first, before the wait for room and before Gradle starts, in the scripts' one way to Gradle.
    It 'refuses a console option of the caller, which it sets itself, before it waits for room or starts Gradle' {
        $call = Join-Path $root 'gradlew-call.txt'
        Remove-Item -LiteralPath $call -ErrorAction SilentlyContinue
        # No room for a Gradle run beside two emulators, which would refuse it afterwards.
        Set-Content -LiteralPath (Join-Path $root 'fake-emulators.txt') -Value 'kestrel-api37', 'kestrel-api37b'
        Set-Content -LiteralPath (Join-Path $root 'fake-memory.txt') -Value '1659', '9000'
        try {
            foreach ($given in @(@(':app:assembleDebug', '--console=plain'), @('--console', 'rich', '--stop'))) {
                { Invoke-RepositoryGradle $given } | Should -Throw -ExpectedMessage "Refusing the Gradle argument '--console*'. The scripts set Gradle's console mode themselves*"
                $call | Should -Not -Exist
            }
        } finally {
            Remove-Item -LiteralPath (Join-Path $root 'fake-emulators.txt'), (Join-Path $root 'fake-memory.txt') -ErrorAction SilentlyContinue
        }
    }

    It 'asks the wrapper for its daemon status with the console mode of its runs' {
        $call = Join-Path $root 'gradlew-call.txt'
        Remove-Item -LiteralPath $call -ErrorAction SilentlyContinue

        { Get-GradleDaemonStatus } | Should -Throw -ExpectedMessage 'gradlew --status failed with exit code 3.'

        (Get-Content -LiteralPath $call) | Should -BeExactly "$root $root --status --console=plain"
    }
}

# Release 1.2.3, 25 December 2026: the assist line's first run did not start, because another job's Gradle --stop ended a
# Gradle run of eval.ps1 that held no build lock: its task jdkHome (Get-KestrelJdk), which ran Gradle beside the locked
# path. So every Gradle run of the scripts goes through the build jobs' lock (Invoke-GradleJob in scripts\lib\Session.ps1):
# only Invoke-GradleJob calls Invoke-RepositoryGradle, only that calls the wrapper, and nothing else names it but
# --status, which runs no build and stops no daemon.
Describe 'Every Gradle run of the scripts' {
    It 'goes through the build jobs'' lock' {
        $allowed = @{
            'Invoke-RepositoryGradle' = @('Invoke-GradleJob')
            'Invoke-RepositoryWrapper' = @('Invoke-RepositoryGradle')
            'Get-RepositoryWrapper' = @('Invoke-RepositoryWrapper', 'Get-GradleDaemonStatus')
        }
        $scripts = Join-Path $PSScriptRoot '..'
        $files = @(Get-ChildItem -LiteralPath $scripts -Filter '*.ps1' -File) + @(Get-ChildItem -LiteralPath (Join-Path $scripts 'lib') -Filter '*.ps1' -File)
        $outside = foreach ($file in $files) {
            $tokens = $null
            $errors = $null
            $tree = [System.Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$tokens, [ref]$errors)
            # The function around a piece of code, or the script's name for code outside every function.
            $around = {
                param($Ast)
                for ($node = $Ast.Parent; $node; $node = $node.Parent) {
                    if ($node -is [System.Management.Automation.Language.FunctionDefinitionAst]) { return $node.Name }
                }
                $file.Name
            }
            foreach ($command in $tree.FindAll({ param($n) $n -is [System.Management.Automation.Language.CommandAst] }, $true)) {
                $name = $command.GetCommandName()
                if ($name -and $allowed.ContainsKey($name) -and (& $around $command) -cnotin $allowed[$name]) { "$($file.Name): $(& $around $command) calls $name" }
            }
            # The quick gate's list of the files that change the root build names the wrapper's files as paths of a diff;
            # it runs nothing (scripts\lib\QuickGate.ps1).
            $pathLists = @('QuickGateRootBuild')
            $inPathList = {
                param($Ast)
                for ($node = $Ast.Parent; $node; $node = $node.Parent) {
                    if ($node -is [System.Management.Automation.Language.AssignmentStatementAst] -and
                        $node.Left -is [System.Management.Automation.Language.VariableExpressionAst] -and $node.Left.VariablePath.UserPath -cin $pathLists) { return $true }
                }
                $false
            }
            foreach ($text in $tree.FindAll({ param($n) $n -is [System.Management.Automation.Language.StringConstantExpressionAst] -and $n.Value -match '\bgradlew\b' }, $true)) {
                if ((& $around $text) -cne 'Get-RepositoryWrapper' -and -not (& $inPathList $text)) { "$($file.Name): $(& $around $text) names the wrapper" }
            }
        }
        @($outside) | Should -BeNullOrEmpty
    }
}

Describe 'Get-RepositoryGradleProperty' {
    It 'reads a property of the repository''s gradle.properties as Gradle does, and nothing for one that it lacks' {
        $path = Join-Path $root 'gradle.properties'
        [IO.File]::WriteAllText($path, "# org.gradle.jvmargs=-Xmx9g`norg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8`norg.gradle.parallel = true`n")
        try {
            Get-RepositoryGradleProperty 'org.gradle.jvmargs' | Should -BeExactly '-Xmx2g -Dfile.encoding=UTF-8'
            Get-RepositoryGradleProperty 'org.gradle.parallel' | Should -BeExactly 'true'
            Get-RepositoryGradleProperty 'kotlin.daemon.jvmargs' | Should -BeNullOrEmpty
        } finally {
            Remove-Item -LiteralPath $path
        }
    }
}

Describe 'The database version' {
    It 'reads the repository''s version, and refuses a text that is no version' {
        New-Item -ItemType Directory -Path (Join-Path $root 'core\privacy') -Force | Out-Null
        [IO.File]::WriteAllText((Join-Path $root 'core\privacy\database-version.txt'), "6`n")

        Get-RepositoryDatabaseVersion | Should -Be 6
        { ConvertFrom-DatabaseVersionText -Text 'six' -Source 'the file' } | Should -Throw -ExpectedMessage "the file holds no database version: 'six'."
    }

    It 'reads the version that an APK carries, and refuses an APK without it' {
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $apk = Join-Path $TestDrive 'app.apk'
        $bare = Join-Path $TestDrive 'bare.apk'
        foreach ($path in $apk, $bare) {
            $archive = [IO.Compression.ZipFile]::Open($path, 'Create')
            try {
                $name = if ($path -eq $apk) { 'assets/kestrel/database-version.txt' } else { 'assets/build/commit.txt' }
                $writer = New-Object IO.StreamWriter($archive.CreateEntry($name).Open())
                try { $writer.Write("7`n") } finally { $writer.Dispose() }
            } finally {
                $archive.Dispose()
            }
        }

        Get-ApkDatabaseVersion -Path $apk | Should -Be 7
        { Get-ApkDatabaseVersion -Path $bare } |
            Should -Throw -ExpectedMessage "$bare carries no database version (assets/kestrel/database-version.txt); build it again with scripts\install.ps1."
    }

    It 'reads the version of a commit in each form that the repository has had, and nothing for a commit that it lacks' {
        # git writes notes to its error output, which 'Stop' would turn into errors.
        $git = {
            $ErrorActionPreference = 'Continue'
            git -C $root -c user.name=Test -c user.email=test@example.org -c core.autocrlf=false -c commit.gpgsign=false @args 2>&1 | Out-Null
            if ($LASTEXITCODE -ne 0) { throw "git $args failed." }
        }
        $commit = {
            & $git add -A
            & $git commit -q -m step
            (git -C $root rev-parse HEAD).Trim()
        }
        $kotlin = Join-Path $root 'core\privacy\src\main\kotlin\dev\kestrel\privacy\db\KestrelDatabase.kt'
        $file = Join-Path $root 'core\privacy\database-version.txt'
        Remove-Item -LiteralPath $file -ErrorAction SilentlyContinue
        & $git init -q
        Set-Content -LiteralPath (Join-Path $root 'README.md') -Value 'Kestrel'
        $none = & $commit
        New-Item -ItemType Directory -Path (Split-Path $kotlin) -Force | Out-Null
        Set-Content -LiteralPath $kotlin -Value '@Database(entities = [LogEntryRow::class], version = 3, exportSchema = true)'
        $literal = & $commit
        Set-Content -LiteralPath $kotlin -Value @('    version = KestrelDatabase.VERSION,', '        const val VERSION = 5')
        $constant = & $commit
        Set-Content -LiteralPath $kotlin -Value '        const val VERSION = BuildConfig.DATABASE_VERSION'
        [IO.File]::WriteAllText($file, "6`n")
        $text = & $commit

        Get-CommitDatabaseVersion -Commit $none | Should -Be 0
        Get-CommitDatabaseVersion -Commit $literal | Should -Be 3
        Get-CommitDatabaseVersion -Commit $constant | Should -Be 5
        Get-CommitDatabaseVersion -Commit $text | Should -Be 6
        Get-CommitDatabaseVersion -Commit ('b' * 40) | Should -BeNullOrEmpty
    }
}

Describe 'Get-LockFolder' {
    It 'names .superpowers\sdd of the main worktree, from the main worktree, a linked worktree and its clean host bundle' {
        $main = Join-Path $TestDrive 'main checkout'
        $linked = Join-Path $TestDrive 'linked checkout'
        New-Item -ItemType Directory -Path $main | Out-Null
        $ErrorActionPreference = 'Continue'
        & git -C $main init --quiet
        & git -C $main -c user.name=Test -c user.email=test@example.org -c commit.gpgsign=false commit --quiet --allow-empty -m start
        & git -C $main worktree add --quiet --detach $linked 2>&1 | Out-Null
        $LASTEXITCODE | Should -Be 0
        $ErrorActionPreference = 'Stop'
        $expected = Join-Path $main '.superpowers\sdd'
        foreach ($copy in $main, $linked, (Join-Path $linked 'build/clean-host')) {
            Copy-ScriptLibrary -Root $copy -Library 'Repository.ps1'
            . (Join-Path $copy 'scripts/lib/Repository.ps1')
            Get-LockFolder | Should -BeExactly $expected -Because "the library in $copy"
        }
    }

    It 'is the only way the scripts build the path of the lock folder' {
        $scripts = Join-Path $PSScriptRoot '..'
        $joins = @(Get-ChildItem -LiteralPath $scripts -Recurse -Filter '*.ps1' -File |
                Where-Object { -not $_.FullName.StartsWith($PSScriptRoot + [IO.Path]::DirectorySeparatorChar) } |
                Select-String -Pattern "^(?!\s*#).*Join-Path\b.*\.superpowers" |
                Where-Object { -not ($_.Filename -ceq 'Repository.ps1' -and $_.Line -match '^\s*Join-Path \(Get-MainWorktree\) ''\.superpowers\\sdd''$') })
        $joins | ForEach-Object { "$($_.Filename):$($_.LineNumber): $($_.Line.Trim())" } | Should -BeNullOrEmpty
    }
}
