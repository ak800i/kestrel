# Tests of scripts\lib\QuickGate.ps1, the quick gate's choice of the checks that a diff needs.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Repository.ps1"
    . "$PSScriptRoot\..\lib\QuickGate.ps1"

    # A repository with two Gradle modules, scripts that name each other, their tests and the adapter's folder.
    function New-GateRepository {
        $root = Join-Path $TestDrive "repo-$([guid]::NewGuid().ToString('N'))"
        $files = [ordered]@{
            'settings.gradle.kts' = "include(`":app`")`ninclude(`":core:agent`")`n"
            'app/build.gradle.kts' = "plugins { id(`"kestrel.android.application`") }`n"
            'app/src/test/kotlin/RegistryTest.kt' = "val registry = File(`"../scripts/lib/registry.json`")`n"
            'core/agent/build.gradle.kts' = "plugins { id(`"kestrel.jvm.library`") }`n"
            'core/agent/src/main/kotlin/Agent.kt' = "class Agent`n"
            'build-logic/convention/build.gradle.kts' = "plugins { }`n"
            'scripts/lib/Base.ps1' = "function Get-Base { 1 }`n"
            'scripts/lib/Middle.ps1' = ". `"`$PSScriptRoot\Base.ps1`"`n"
            'scripts/lib/Orphan.ps1' = "function Get-Orphan { 1 }`n"
            'scripts/lib/registry.json' = "{}`n"
            'scripts/run-tool.ps1' = ". `"`$PSScriptRoot\lib\Middle.ps1`"`n"
            'scripts/tests/Middle.Tests.ps1' = ". `"`$PSScriptRoot\..\lib\Middle.ps1`"`n"
            'scripts/tests/RunTool.Tests.ps1' = "& `"`$PSScriptRoot\..\run-tool.ps1`"`n"
            'scripts/tests/Registry.Tests.ps1' = "Get-Content `"`$PSScriptRoot\..\lib\registry.json`"`n"
            'scripts/tests/Other.Tests.ps1' = "# names AnotherBase.ps1 only`n"
            'scripts/lib/Lists.ps1' = "# Base.ps1 and run-tool.ps1 are named here in a comment`n`$scripts = @{ 'run-tool.ps1' = 'a tool' }`n"
            'scripts/tests/Lists.Tests.ps1' = ". `"`$PSScriptRoot\..\lib\Lists.ps1`"`n"
            'tools/androidworld/run_kestrel.py' = "print(1)`n"
            'docs/testing.md' = "# Testing`n"
        }
        foreach ($name in $files.Keys) {
            $path = Join-Path $root $name
            New-Item -ItemType Directory -Path (Split-Path $path) -Force | Out-Null
            [IO.File]::WriteAllText($path, $files[$name])
        }
        & git init -q $root
        & git -C $root config core.autocrlf false
        & git -C $root add -A
        & git -C $root -c user.email=t@t -c user.name=t commit -q -m first
        $root
    }
}

Describe 'The quick gate''s checks of a diff' {
    BeforeAll {
        $root = New-GateRepository
    }

    It 'runs the Pester files of every script that reaches a changed library file by name, and analyses the file' {
        $plan = Get-QuickGatePlan -Root $root -Files @('scripts/lib/Base.ps1')

        $plan.PesterFiles | Should -Be @('scripts/tests/Middle.Tests.ps1', 'scripts/tests/RunTool.Tests.ps1')
        $plan.AllPester | Should -BeFalse
        $plan.AnalysisFiles | Should -Be @('scripts/lib/Base.ps1')
        @($plan.GradleTasks).Count | Should -Be 0
        $plan.Python | Should -BeFalse
    }

    It 'follows only the scripts that load a changed script, not those that name it in a comment or in their data' {
        (Get-QuickGatePlan -Root $root -Files @('scripts/run-tool.ps1')).PesterFiles | Should -Be @('scripts/tests/RunTool.Tests.ps1')
        (Get-QuickGatePlan -Root $root -Files @('scripts/lib/Lists.ps1')).PesterFiles | Should -Be @('scripts/tests/Lists.Tests.ps1')
    }

    It 'runs a changed Pester file itself, and every Pester file when no script names a changed one' {
        (Get-QuickGatePlan -Root $root -Files @('scripts/tests/Other.Tests.ps1')).PesterFiles | Should -Be @('scripts/tests/Other.Tests.ps1')
        $orphan = Get-QuickGatePlan -Root $root -Files @('scripts/lib/Orphan.ps1')
        @($orphan.PesterFiles).Count | Should -Be 0
        $orphan.AllPester | Should -BeTrue
    }

    It 'runs a changed module''s unit tests and ktlintCheck, by the kind of module' {
        (Get-QuickGatePlan -Root $root -Files @('core/agent/src/main/kotlin/Agent.kt')).GradleTasks | Should -Be @(':core:agent:test', ':core:agent:ktlintCheck')
        (Get-QuickGatePlan -Root $root -Files @('app/src/test/kotlin/RegistryTest.kt')).GradleTasks | Should -Be @(':app:testDebugUnitTest', ':app:ktlintCheck')
        (Get-QuickGatePlan -Root $root -Files @('build-logic/convention/build.gradle.kts')).GradleTasks | Should -Be @(':build-logic:convention:check')
    }

    It 'runs every module for a root build file, and a module whose sources name a changed file outside the modules' {
        (Get-QuickGatePlan -Root $root -Files @('settings.gradle.kts')).GradleTasks |
            Should -Be @(':app:testDebugUnitTest', ':app:ktlintCheck', ':core:agent:test', ':core:agent:ktlintCheck')
        $registry = Get-QuickGatePlan -Root $root -Files @('scripts/lib/registry.json')
        $registry.GradleTasks | Should -Be @(':app:testDebugUnitTest', ':app:ktlintCheck')
        $registry.PesterFiles | Should -Be @('scripts/tests/Registry.Tests.ps1')
        @($registry.AnalysisFiles).Count | Should -Be 0
    }

    It 'runs the adapter''s tests for a file of tools\androidworld, and nothing but the line-ending check for a document' {
        (Get-QuickGatePlan -Root $root -Files @('tools/androidworld/run_kestrel.py')).Python | Should -BeTrue
        $document = Get-QuickGatePlan -Root $root -Files @('docs/testing.md')
        @($document.PesterFiles).Count + @($document.GradleTasks).Count | Should -Be 0
        $document.AllPester | Should -BeFalse
        $document.Python | Should -BeFalse
    }
}

Describe 'The quick gate''s diff' {
    It 'is every file that the commits since the upstream''s merge base, the uncommitted changes and the untracked files change' {
        $upstream = New-GateRepository
        $root = Join-Path $TestDrive "clone-$([guid]::NewGuid().ToString('N'))"
        & git clone -q -c core.autocrlf=false $upstream $root
        [IO.File]::WriteAllText((Join-Path $root 'core/agent/src/main/kotlin/Agent.kt'), "class Agent2`n")
        & git -C $root -c user.email=t@t -c user.name=t commit -q -am second
        [IO.File]::WriteAllText((Join-Path $root 'scripts/lib/Base.ps1'), "function Get-Base { 2 }`n")
        [IO.File]::WriteAllText((Join-Path $root 'scripts/lib/New.ps1'), "function Get-New { 1 }`n")

        $base = Get-QuickGateBase -Root $root

        $base | Should -BeExactly ((& git -C $upstream rev-parse HEAD).Trim())
        Get-QuickGateChanges -Root $root -Base $base | Should -Be @('core/agent/src/main/kotlin/Agent.kt', 'scripts/lib/Base.ps1', 'scripts/lib/New.ps1')
    }
}
