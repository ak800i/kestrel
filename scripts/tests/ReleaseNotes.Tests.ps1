# Tests of the tag check and the release notes written since the gap list moved out of them.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\ReleaseNotes.ps1"
    $repository = (Resolve-Path "$PSScriptRoot\..\..").Path
    $link = 'https://github.com/ak800i/kestrel/blob/main/docs/known-gaps.md'
    $gaps = "- **G12** (1.7.1) A new gap.`nClosed: G2, G3 (1.7.1); G4 (1.7.2)"
}

Describe 'The release notes' {
    It 'finds the notes of a release and of its pre-releases, and refuses other tags' {
        $notes = Join-Path $TestDrive 'docs/release-notes/1.1.0.md'

        Get-ReleaseNotesPath -Tag 'v1.1.0' -Root $TestDrive | Should -BeExactly $notes
        Get-ReleaseNotesPath -Tag 'v1.1.0-rc.1' -Root $TestDrive | Should -BeExactly $notes
        { Get-ReleaseNotesPath -Tag '1.1.0' -Root $TestDrive } | Should -Throw "*is not a release tag*"
        { Get-ReleaseNotesPath -Tag 'v1.1' -Root $TestDrive } | Should -Throw "*is not a release tag*"
    }

    It 'allows a link alone or one line per new or closed gap' {
        Get-ReleaseNotesProblem "A smaller download.`r`n`r`n$link`r`n" $gaps | Should -BeNullOrEmpty
        Get-ReleaseNotesProblem "- New G12: Scroll up.`n- Closed G3: Fixed.`n`n$link" $gaps | Should -BeNullOrEmpty
    }

    It 'requires a full address outside examples' {
        Get-ReleaseNotesProblem "[Known gaps](../known-gaps.md)`n~~~`n$link`n~~~~" $gaps | Should -BeLike '*link*'
    }

    It 'refuses copied gap lists and catch-all references' {
        Get-ReleaseNotesProblem "## Known gaps`n- old`n$link" $gaps | Should -BeLike '*list*'
        Get-ReleaseNotesProblem "The known gaps of 1.7.0 remain.`n$link" $gaps | Should -BeLike '*list*'
    }

    It 'rejects repeated changes and references that are not entries' {
        Get-ReleaseNotesProblem "- New G1: Missing.`n$link" "$gaps`nSee G1." | Should -BeLike '*G1 *'
        Get-ReleaseNotesProblem "- New G12: One.`n- New G12: Two.`n$link" $gaps | Should -BeLike '*twice*'
        Get-ReleaseNotesProblem "G12 is unchanged.`n$link" $gaps | Should -BeLike '*New G*'
    }

    It 'refuses to reuse a closed number or present an old gap as new' {
        $notes = "- New G12: Repeated.`n$link"
        Get-ReleaseNotesProblem $notes $gaps '1.7.2' | Should -BeLike '*G12*1.7.2*'
        Get-ReleaseNotesProblem "- New G3: Reused.`n$link" $gaps '1.7.1' | Should -BeLike '*G3*1.7.1*'
        Get-ReleaseNotesProblem "- Closed G12: Wrong.`n$link" $gaps '1.7.1' | Should -BeLike '*G12*1.7.1*'
        Get-ReleaseNotesProblem $notes "$gaps; G12 (1.7.3)" | Should -BeLike '*G12*twice*'
    }

    It 'keeps the closing version of each number in the last line' {
        Get-ReleaseNotesProblem "- Closed G2: First.`n- Closed G3: Second.`n$link" $gaps '1.7.1' | Should -BeNullOrEmpty
        Get-ReleaseNotesProblem "- Closed G4: Later.`n$link" $gaps '1.7.2' | Should -BeNullOrEmpty
        Get-ReleaseNotesProblem "- Closed G3: Earlier.`n$link" $gaps '1.7.2' | Should -BeLike '*G3*1.7.2*'
        Get-ReleaseNotesProblem $link "$gaps; G5" | Should -BeLike '*entry*'
        Get-ReleaseNotesProblem $link "$gaps; G2 (1.7.3)" | Should -BeLike '*G2*twice*'
    }

    It 'requires the register to contain numbered, dated entries' {
        Get-ReleaseNotesProblem $link '# Known gaps' | Should -BeLike '*no entries*'
        Get-ReleaseNotesProblem $link "$gaps`n- **G55** Missing version." | Should -BeLike '*entry*'
    }

    It 'checks the tag against the list in its checkout' {
        { Assert-ReleaseNotes -Tag 'v9.9.9' -Root $TestDrive } | Should -Throw '*has no notes*'
        New-Item -ItemType Directory (Join-Path $TestDrive 'docs\release-notes') -Force | Out-Null
        $notes = Join-Path $TestDrive 'docs\release-notes\9.9.9.md'
        Set-Content -LiteralPath $notes -Value "- New G12: Scroll up.`n$link" -Encoding UTF8
        Set-Content -LiteralPath (Join-Path $TestDrive 'docs\known-gaps.md') -Value $gaps.Replace('1.7.1', '9.9.9') -Encoding UTF8
        Assert-ReleaseNotes -Tag 'v9.9.9-rc.1' -Root $TestDrive | Should -BeExactly $notes
        Add-Content -LiteralPath $notes -Value '- Closed G9: Unknown.'
        { Assert-ReleaseNotes -Tag 'v9.9.9' -Root $TestDrive } | Should -Throw '*G9 *'
    }

    It 'checks the real register even before the first new notes, and keeps older references valid' {
        $register = Get-Content -LiteralPath (Join-Path $repository 'docs\known-gaps.md') -Raw -Encoding UTF8
        Get-ReleaseNotesProblem $link $register | Should -BeNullOrEmpty
        foreach ($file in Get-ChildItem -LiteralPath (Join-Path $repository 'docs\release-notes') -Filter '*.md') {
            if ([version]$file.BaseName -le [version]'1.7.1') { continue }
            Get-ReleaseNotesProblem (Get-Content -LiteralPath $file.FullName -Raw -Encoding UTF8) $register | Should -BeNullOrEmpty -Because $file.Name
        }
    }
}
