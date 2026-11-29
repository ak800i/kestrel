# Tests of scripts\lib\ReleaseNotes.ps1, which checks that a release's notes name its known gaps, and of the notes in
# docs\release-notes. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\ReleaseNotes.ps1"
    $repository = (Resolve-Path "$PSScriptRoot\..\..").Path
}

Describe 'The release notes' {
    It 'finds the notes of a release and of its pre-releases, and refuses other tags' {
        $notes = Join-Path (Join-Path (Join-Path 'C:\kestrel' 'docs') 'release-notes') '1.1.0.md'

        Get-ReleaseNotesPath -Tag 'v1.1.0' -Root 'C:\kestrel' | Should -BeExactly $notes
        Get-ReleaseNotesPath -Tag 'v1.1.0-rc.1' -Root 'C:\kestrel' | Should -BeExactly $notes
        { Get-ReleaseNotesPath -Tag '1.1.0' -Root 'C:\kestrel' } | Should -Throw "*is not a release tag*"
        { Get-ReleaseNotesPath -Tag 'v1.1' -Root 'C:\kestrel' } | Should -Throw "*is not a release tag*"
    }

    It 'accepts notes that name their known gaps and says what is missing otherwise' {
        $good = "Kestrel 1.1.0 adds conversations.`n`n## Known gaps`n`n- Telegram's photos: test mode blocks the share picker.`n`n## Installing`n`nAs before.`n"

        Get-ReleaseNotesProblem $good | Should -BeNullOrEmpty
        Get-ReleaseNotesProblem "## Known gaps`r`n`r`n- None known.`r`n" | Should -BeNullOrEmpty
        Get-ReleaseNotesProblem "Kestrel 1.1.0.`n" | Should -BeLike "*no section '## Known gaps'*"
        Get-ReleaseNotesProblem "## Known gaps`n`nNone.`n`n## Installing`n`n- not a gap`n" | Should -BeLike '*names no gap*'
        Get-ReleaseNotesProblem "## Known gaps`n`n- one`n`n## Known gaps`n`n- two`n" | Should -BeLike '*2 sections*'
        $ticks = '```'
        Get-ReleaseNotesProblem "## Known gaps`n`n- one`n`n${ticks}markdown`n## Known gaps`n`n- an example`n$ticks`n" | Should -BeNullOrEmpty
        Get-ReleaseNotesProblem "## Known gaps`n`n~~~`n- only an example`n$ticks`n- still the example`n~~~~`n`nNone.`n" | Should -BeLike '*names no gap*'
        Get-ReleaseNotesProblem "$ticks`n## Known gaps`n`n- an example`n$ticks`n" | Should -BeLike "*no section '## Known gaps'*"
    }

    It 'refuses a release without notes, and every committed release''s notes name their known gaps' {
        { Assert-ReleaseNotes -Tag 'v9.9.9' -Root $TestDrive } | Should -Throw '*has no notes*'
        New-Item -ItemType Directory (Join-Path $TestDrive 'docs\release-notes') -Force | Out-Null
        Set-Content -LiteralPath (Join-Path $TestDrive 'docs\release-notes\9.9.9.md') -Value 'Kestrel 9.9.9.' -Encoding UTF8
        { Assert-ReleaseNotes -Tag 'v9.9.9' -Root $TestDrive } | Should -Throw "*no section '## Known gaps'*"

        $committed = @(Get-ChildItem -LiteralPath (Join-Path $repository 'docs\release-notes') -Filter '*.md')
        $committed.Count | Should -BeGreaterThan 0
        foreach ($file in $committed) {
            Assert-ReleaseNotes -Tag "v$($file.BaseName)" -Root $repository | Should -BeExactly $file.FullName
        }
    }
}
