# Tests that the device tests which may hold the owner's kind of data carry :devicetest's OwnerOnly, which
# scripts\connected-test.ps1 leaves out on a clean AVD (docs\testing.md, the test AVDs), and that the script names the
# annotation as :devicetest declares it. They read the Kotlin sources of every module's src\androidTest as text, so they
# need no build: a clean AVD never holds a Copilot profile or a Google account, not even for one test, and the check after
# a run sees only what a test left behind.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeDiscovery {
    $repository = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
    $sources = @(Get-ChildItem -LiteralPath $repository -Directory | ForEach-Object {
            # The modules' folders, one level deep (app) or two (core\privacy).
            @($_) + @(Get-ChildItem -LiteralPath $_.FullName -Directory -ErrorAction SilentlyContinue)
        } | Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'src\androidTest') } | ForEach-Object {
            Get-ChildItem -LiteralPath (Join-Path $_.FullName 'src\androidTest') -Recurse -Filter '*.kt' -File
        } | ForEach-Object { @{ Name = $_.FullName.Substring($repository.Length + 1); Path = $_.FullName } })
}

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Session.ps1"
    . "$PSScriptRoot\..\lib\DeviceGuard.ps1"

    # The indentation of a line, in characters.
    function Get-Indent([string]$Line) { $Line.Length - $Line.TrimStart().Length }

    # Whether the declaration on line $At of $Lines carries the annotation @OwnerOnly among the annotations and comments
    # right above it.
    function Test-OwnerOnlyAbove([string[]]$Lines, [int]$At) {
        for ($index = $At - 1; $index -ge 0; $index--) {
            $line = $Lines[$index].Trim()
            if ($line -cmatch '^@OwnerOnly\b') { return $true }
            if (-not ($line.StartsWith('@') -or $line.StartsWith('//') -or $line.StartsWith('*') -or $line.StartsWith('/*'))) { return $false }
        }
        $false
    }

    # The writes of the owner's kind of data in the Kotlin source $Lines that no OwnerOnly covers, each as
    # '<line>: <what>'. A write is:
    #   - SettingKeys.PROVIDERS set through the app's real graph (a name that the file takes from
    #     (... as KestrelApplication).graph) in a function that names a Copilot profile (CatalogLoader.COPILOT or
    #     "github-copilot");
    #   - startSignIn on the app's real graph, except a sign-in with the tenant "not a tenant", which fails at once,
    #     without a request (CustomTabSignInTest);
    #   - AccountManager's addAccount or addAccountExplicitly.
    # It is covered when the function around it (the nearest fun above it that is indented less) or the file's class
    # carries @OwnerOnly.
    function Find-UncoveredOwnerWrites([string[]]$Lines) {
        $text = $Lines -join "`n"
        $real = @([regex]::Matches($text, '(?m)^\s*(?:private\s+|internal\s+)?va[lr]\s+(\w+)[^=\n]*=\s*\([^\n]*KestrelApplication\)\.graph\b') |
                ForEach-Object { $_.Groups[1].Value })
        $receiver = if ($real.Count) { "(?:\b(?:$($real -join '|'))|KestrelApplication\)\.graph)" } else { 'KestrelApplication\)\.graph' }
        $classLine = -1
        for ($index = 0; $index -lt $Lines.Count; $index++) {
            if ($Lines[$index] -cmatch '^(?:\w+\s+)*class\s+\w+') { $classLine = $index; break }
        }
        $classCovered = $classLine -ge 0 -and (Test-OwnerOnlyAbove -Lines $Lines -At $classLine)
        for ($index = 0; $index -lt $Lines.Count; $index++) {
            $line = $Lines[$index]
            $what = $null
            if ($line -cmatch "$receiver(?:\.\w+)*\.settings\.set\(\s*SettingKeys\.PROVIDERS\b") { $what = 'a Copilot profile in SettingKeys.PROVIDERS' }
            elseif ($line -cmatch "$receiver(?:\.\w+)*\.startSignIn\(" -and $line -cnotmatch 'tenant\s*=\s*"not a tenant"') { $what = 'a sign-in' }
            elseif ($line -cmatch '\.addAccount(?:Explicitly)?\(') { $what = 'an account' }
            if (-not $what -or $classCovered) { continue }
            $function = -1
            for ($above = $index; $above -ge 0; $above--) {
                if ($Lines[$above] -cmatch '^\s*(?:\w+\s+)*fun\s' -and (Get-Indent $Lines[$above]) -lt [math]::Max(1, (Get-Indent $line))) { $function = $above; break }
            }
            if ($what -like 'a Copilot profile*') {
                # The function's body: its lines up to the next one that is not indented more than its declaration.
                $start = [math]::Max(0, $function)
                $end = $start + 1
                while ($end -lt $Lines.Count -and ($Lines[$end].Trim() -eq '' -or (Get-Indent $Lines[$end]) -gt (Get-Indent $Lines[$start]))) { $end++ }
                $body = $Lines[$start..([math]::Min($end, $Lines.Count - 1))] -join "`n"
                if ($body -cnotmatch 'CatalogLoader\.COPILOT|"github-copilot"') { continue }
            }
            if ($function -ge 0 -and (Test-OwnerOnlyAbove -Lines $Lines -At $function)) { continue }
            "$($index + 1): $what"
        }
    }
}

Describe 'The owner-only device tests' {
    It 'marks OwnerOnly every device test that may write a Copilot profile, a sign-in or an account: <Name>' -ForEach $sources {
        @(Find-UncoveredOwnerWrites -Lines ([IO.File]::ReadAllLines($Path))) | Should -BeNullOrEmpty -Because (
            "$Name may hold a Copilot profile or an account for a moment, which a clean AVD never may, so the test carries " +
            '@OwnerOnly (dev.kestrel.devicetest.OwnerOnly), which connected-test.ps1 leaves out there')
    }

    It 'finds each kind of write that no OwnerOnly covers, and none that one covers' {
        $lines = @(
            'class ExampleTest {'
            '    private val graph = (context.applicationContext as KestrelApplication).graph'
            '    private val own = ProviderGraph(dao)'
            '    @Test'
            '    fun writesACopilotProfile() = runBlocking {'
            '        val copilot = Profile("p", "Copilot", CatalogLoader.COPILOT, "github-copilot")'
            '        graph.settings.set(SettingKeys.PROVIDERS, setting(copilot))'
            '    }'
            '    @Test'
            '    fun writesAProxyProfile() = runBlocking {'
            '        graph.settings.set(SettingKeys.PROVIDERS, setting(proxy))'
            '    }'
            '    @Test'
            '    fun signsIn() {'
            '        graph.providers.startSignIn("github-copilot", "github-copilot-enterprise", tenant = "acme")'
            '        graph.providers.startSignIn("github-copilot", "github-copilot-enterprise", tenant = "not a tenant")'
            '        own.startSignIn("github-copilot", "github-copilot")'
            '    }'
            '    @Test'
            '    fun addsAnAccount() {'
            '        AccountManager.get(context).addAccountExplicitly(account, null, null)'
            '    }'
            '    // It stores a Copilot profile for a moment.'
            '    @OwnerOnly'
            '    @Test'
            '    fun isOwnerOnly() = runBlocking {'
            '        graph.settings.set(SettingKeys.PROVIDERS, setting(Profile("p", "Copilot", CatalogLoader.COPILOT)))'
            '    }'
            '}'
        )

        @(Find-UncoveredOwnerWrites -Lines $lines) | Should -Be @('7: a Copilot profile in SettingKeys.PROVIDERS', '15: a sign-in', '21: an account')
        @(Find-UncoveredOwnerWrites -Lines (@('@OwnerOnly') + $lines)) | Should -BeNullOrEmpty
    }

    It 'names the annotation in connected-test.ps1''s filter as :devicetest declares it' {
        $source = [IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\devicetest\src\main\kotlin\dev\kestrel\devicetest\OwnerOnly.kt'))
        $package = [regex]::Match($source, '(?m)^package\s+([\w.]+)\s*$').Groups[1].Value
        $class = [regex]::Match($source, '(?m)^annotation\s+class\s+(\w+)\b').Groups[1].Value

        $package | Should -Not -BeNullOrEmpty
        $class | Should -Not -BeNullOrEmpty
        $OwnerOnlyAnnotation | Should -BeExactly "$package.$class"
    }
}
