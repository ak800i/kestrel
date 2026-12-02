# Tests of scripts\lib\Journal.ps1, which needs PowerShell 7.3, so they are skipped in Windows PowerShell 5.1.
BeforeAll {
    $script:skip = $PSVersionTable.PSVersion -lt [version]'7.3'
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    if (-not $skip) { . "$PSScriptRoot\..\lib\Journal.ps1" }
}

Describe 'Write-AtomicFile' {
    It 'writes a new file whole and leaves no .next' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
        $path = Join-Path $TestDrive 'a\record.txt'
        Write-AtomicFile -Path $path -Text "one`n"
        Get-Content -LiteralPath $path -Raw | Should -Be "one`n"
        Test-Path "$path.next" | Should -BeFalse
    }

    It 'replaces an existing file in one move' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
        $path = Join-Path $TestDrive 'record.txt'
        Set-Content -LiteralPath $path -Value 'old' -NoNewline
        Write-AtomicFile -Path $path -Text 'new'
        Get-Content -LiteralPath $path -Raw | Should -Be 'new'
        Test-Path "$path.next" | Should -BeFalse
    }
}

Describe 'Save-AccessibilityBaseline' {
    It 'reads back the names and values that it saved, as Restore-AccessibilitySettings takes them' -Skip:($PSVersionTable.PSVersion -lt [version]'7.3') {
        $path = Join-Path $TestDrive 'accessibility.json'
        $settings = [ordered]@{ enabled_accessibility_services = 'dev.kestrel/x'; long_press_timeout = '400' }
        Save-AccessibilityBaseline -Path $path -Settings $settings
        $read = Read-AccessibilityBaseline -Path $path
        $read.Contains('enabled_accessibility_services') | Should -BeTrue
        $read['long_press_timeout'] | Should -Be '400'
        Read-AccessibilityBaseline -Path (Join-Path $TestDrive 'none.json') | Should -BeNullOrEmpty
    }
}
