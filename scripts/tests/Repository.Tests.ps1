# Tests of scripts\lib\Repository.ps1: the repository that the scripts build, whatever the current folder is. The library
# runs from a copy in a repository in the test drive, with a fake gradlew.bat, so the tests need no build and no device.
# scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $ErrorActionPreference = 'Stop'
    $root = Join-Path $TestDrive 'repository'
    New-Item -ItemType Directory -Path (Join-Path $root 'scripts\lib') | Out-Null
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot '..\lib\Repository.ps1') -Destination (Join-Path $root 'scripts\lib')
    . (Join-Path $root 'scripts\lib\Repository.ps1')
    # Another folder, with a gradlew.bat of its own, from which the tests call the library.
    $elsewhere = Join-Path $TestDrive 'elsewhere'
    New-Item -ItemType Directory -Path $elsewhere | Out-Null
    foreach ($folder in $root, $elsewhere) {
        Set-Content -LiteralPath (Join-Path $folder 'gradlew.bat') -Encoding Ascii -Value @(
            '@echo off'
            'echo %~dp0 %CD% %*> "%~dp0gradlew-call.txt"'
            'exit /b 3'
        )
    }
}

Describe 'Get-RepositoryRoot and Invoke-RepositoryGradle' {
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
        (Get-Content -LiteralPath (Join-Path $root 'gradlew-call.txt')) | Should -BeExactly "$root\ $root --console=plain :app:assembleDebug kestrelAudit"
        Join-Path $elsewhere 'gradlew-call.txt' | Should -Not -Exist
    }
}
