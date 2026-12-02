# Tests of scripts\lib\TextFiles.ps1: the rule for the line endings of the repository's text files, on a repository in the
# test drive with real git and its own .gitattributes, so the tests need no build and no device. scripts\test-scripts.ps1
# runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    $ErrorActionPreference = 'Stop'
    . (Join-Path $PSScriptRoot '..\lib\TextFiles.ps1')
    $root = Join-Path $TestDrive 'repository'
    New-Item -ItemType Directory -Path (Join-Path $root 'schemas') | Out-Null
    $write = {
        param([string]$Path, [string]$Text)
        [IO.File]::WriteAllBytes((Join-Path $root $Path), [Text.Encoding]::UTF8.GetBytes($Text))
    }
    & $write '.gitattributes' "* text=auto eol=lf`n*.bat text eol=crlf`n*.bin binary`nschemas/** kestrel-generated`n"
    & $write 'good.kt' "package a`n`nclass A`n"
    & $write 'no-break.kt' "class B"
    & $write 'two-breaks.kt' "class C`n`n"
    & $write 'crlf.kt' "class D`r`n"
    & $write 'mixed.kt' "class E`r`nclass F`n"
    & $write 'good.bat' "@echo off`r`nexit /b 0`r`n"
    & $write 'lf.bat' "@echo off`nexit /b 0`n"
    & $write 'empty.kt' ''
    [IO.File]::WriteAllBytes((Join-Path $root 'data.bin'), [byte[]](0, 13, 10, 13, 0))
    & $write 'schemas\1.json' '{"version": 1}'
    # git converts line endings when it adds a file; with core.autocrlf off it keeps each file's own, which the check reads.
    $ErrorActionPreference = 'Continue'
    git -C $root init -q 2>&1 | Out-Null
    git -C $root -c core.autocrlf=false -c core.safecrlf=false add -A 2>&1 | Out-Null
    $ErrorActionPreference = 'Stop'
    # A new file is checked before its first commit, unless .gitignore excludes it.
    & $write 'new.kt' 'class G'
    & $write '.gitignore' "ignored.kt`n"
    & $write 'ignored.kt' 'class H'
    [IO.File]::WriteAllBytes((Join-Path $root 'new.bin'), [byte[]](0, 1, 2))
}

AfterAll {
    # git writes its objects read-only, which the removal of the test drive cannot delete.
    Get-ChildItem -LiteralPath $root -Recurse -Force -File | ForEach-Object { $_.IsReadOnly = $false }
}

Describe 'Get-TextFileProblem' {
    It 'names each text file, tracked or new and not ignored, whose line endings break the rule, and only those' {
        $problems = @(Get-TextFileProblem -Root $root)

        $problems | Should -BeExactly @(
            'crlf.kt: it holds a line break other than LF'
            'empty.kt: it is empty, so it does not end with a line break'
            'lf.bat: it holds a line break other than CRLF'
            'mixed.kt: it holds a line break other than LF'
            'new.kt: it does not end with a line break (LF)'
            'no-break.kt: it does not end with a line break (LF)'
            'two-breaks.kt: it ends with more than one line break (LF)'
        )
    }

    It 'checks the files as the working tree has them, so a fixed file passes before it is committed' {
        [IO.File]::WriteAllBytes((Join-Path $root 'no-break.kt'), [Text.Encoding]::UTF8.GetBytes("class B`n"))

        @(Get-TextFileProblem -Root $root) | Should -Not -Contain 'no-break.kt: it does not end with a line break (LF)'
        @(Get-TextFileProblem -Root $root).Count | Should -Be 6
    }
}
