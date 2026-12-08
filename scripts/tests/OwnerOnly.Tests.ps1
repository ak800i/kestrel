# Tests that the device tests which may hold the owner's kind of data, or need it, carry :devicetest's OwnerOnly, which
# scripts\connected-test.ps1 leaves out on a clean AVD (docs\testing.md, the test AVDs), and that the script names the
# annotation as :devicetest declares it. They read the Kotlin sources of every module's src\androidTest as text, so they
# need no build: a clean AVD never holds a Copilot profile or a Google account, not even for one test, so a test that
# writes one may not run there and a test that reads the owner's fails there, and the check after a run sees only what a
# test left behind.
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

    # The names that the Kotlin source $Text gives the app's real graph, its settings store and its provider graph: each
    # val or var that the file takes from (... as KestrelApplication).graph, and then, until no new name comes, each one
    # that it takes from <such a name>.settings or <such a name>.providers.
    function Find-RealGraphNames([string]$Text) {
        $names = @([regex]::Matches($Text, '(?m)^\s*(?:private\s+|internal\s+)?va[lr]\s+(\w+)[^=\n]*=\s*\([^\n]*KestrelApplication\)\.graph\b') |
                ForEach-Object { $_.Groups[1].Value })
        $names = @(Add-RealGraphAliases -Text $Text -Names $names)
        $names
    }

    # $Names with the names that $Text takes from <one of $Names>.settings or .providers, repeated until none is new.
    function Add-RealGraphAliases([string]$Text, [string[]]$Names) {
        do {
            $count = $Names.Count
            if ($count -eq 0) { break }
            $alias = '(?m)^\s*(?:private\s+|internal\s+)?va[lr]\s+(\w+)(?:\s*:\s*[\w.<>?]+)?\s*(?:get\(\)\s*)?=\s*(?:' + ($Names -join '|') + ')\.(?:settings|providers)\s*$'
            $Names = @(@($Names) + @([regex]::Matches($Text, $alias) | ForEach-Object { $_.Groups[1].Value }) | Select-Object -Unique)
        } while ($Names.Count -gt $count)
        $Names
    }

    # The calls of the app's provider graph that start a sign-in or store a profile or its credential.
    $ProfileCalls = 'startSignIn|save|signInAgain|replaceCredential'

    # The uses of the owner's kind of data in the Kotlin source $Lines that no OwnerOnly covers, each as '<line>: <what>'.
    # A use is a write or a read that needs the owner's data:
    #   - SettingKeys.PROVIDERS set through the app's real settings store (Find-RealGraphNames), in a file that names a
    #     Copilot profile anywhere (CatalogLoader.COPILOT or "github-copilot");
    #   - a call of $ProfileCalls on the app's real provider graph, except a sign-in with the tenant "not a tenant", which
    #     fails at once, without a request (CustomTabSignInTest);
    #   - AccountManager's addAccount or addAccountExplicitly;
    #   - a read of the real graph's model choices (appModels), which offers only the stored profiles' models: the
    #     owner's Copilot models on kestrel-api37, none on a clean AVD (gate 8H's TranscriptScreenTest). Only AppGraph has
    #     appModels, so the read counts through any name of the graph, also one that a helper such as TypedTests.graph gives.
    # It is covered when the function around it (the nearest fun above it that is indented less) or the file's class
    # carries @OwnerOnly.
    function Find-UncoveredOwnerData([string[]]$Lines) {
        $text = $Lines -join "`n"
        $real = @(Find-RealGraphNames -Text $text)
        $receiver = if ($real.Count) { "(?:\b(?:$($real -join '|'))|KestrelApplication\)\.graph)" } else { 'KestrelApplication\)\.graph' }
        $namesCopilot = $text -cmatch 'CatalogLoader\.COPILOT|"github-copilot"'
        $classLine = -1
        for ($index = 0; $index -lt $Lines.Count; $index++) {
            if ($Lines[$index] -cmatch '^(?:\w+\s+)*class\s+\w+') { $classLine = $index; break }
        }
        $classCovered = $classLine -ge 0 -and (Test-OwnerOnlyAbove -Lines $Lines -At $classLine)
        for ($index = 0; $index -lt $Lines.Count; $index++) {
            $line = $Lines[$index]
            $what = $null
            if ($namesCopilot -and $line -cmatch "$receiver(?:\.settings)?\.set\(\s*SettingKeys\.PROVIDERS\b") { $what = 'a Copilot profile in SettingKeys.PROVIDERS' }
            elseif ($line -cmatch "$receiver(?:\.providers)?\.(?:$ProfileCalls)\(" -and $line -cnotmatch 'tenant\s*=\s*"not a tenant"') { $what = 'a sign-in or a stored profile' }
            elseif ($line -cmatch '\.addAccount(?:Explicitly)?\(') { $what = 'an account' }
            elseif ($line -cmatch '\.appModels\b') { $what = 'a read of the stored profiles'' models' }
            if (-not $what -or $classCovered) { continue }
            $function = -1
            for ($above = $index; $above -ge 0; $above--) {
                if ($Lines[$above] -cmatch '^\s*(?:\w+\s+)*fun\s' -and (Get-Indent $Lines[$above]) -lt [math]::Max(1, (Get-Indent $line))) { $function = $above; break }
            }
            if ($function -ge 0 -and (Test-OwnerOnlyAbove -Lines $Lines -At $function)) { continue }
            "$($index + 1): $what"
        }
    }
}
Describe 'The owner-only device tests' {
    It 'marks OwnerOnly every device test that may write a Copilot profile, a sign-in or an account, or reads the stored profiles'' models: <Name>' -ForEach $sources {
        @(Find-UncoveredOwnerData -Lines ([IO.File]::ReadAllLines($Path))) | Should -BeNullOrEmpty -Because (
            "$Name may hold a Copilot profile or an account for a moment, which a clean AVD never may, or needs the owner's, which a clean AVD lacks, " +
            'so the test carries @OwnerOnly (dev.kestrel.devicetest.OwnerOnly), which connected-test.ps1 leaves out there')
    }

    It 'finds a read of the stored profiles'' models through any name of the real graph, and none that OwnerOnly covers' {
        $lines = @(
            'class PickerTest {'
            '    private val graph get() = TypedTests.graph'
            '    @Test'
            '    fun picksAModel() {'
            '        val pin = runBlocking { graph.appModels.choices() }.flatMap { it.models }.first()'
            '    }'
            '    @OwnerOnly'
            '    @Test'
            '    fun picksTheOwnersModel() {'
            '        val pin = runBlocking { graph.appModels.choices() }.flatMap { it.models }.first()'
            '    }'
            '    @Test'
            '    fun readsTheVoiceModels() {'
            '        val folder = graph.models.root'
            '    }'
            '}'
        )

        @(Find-UncoveredOwnerData -Lines $lines) | Should -Be @("5: a read of the stored profiles' models")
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

        # The file names a Copilot profile, so every write of SettingKeys.PROVIDERS in it counts, the proxy's too.
        @(Find-UncoveredOwnerData -Lines $lines) |
            Should -Be @('7: a Copilot profile in SettingKeys.PROVIDERS', '11: a Copilot profile in SettingKeys.PROVIDERS', '15: a sign-in or a stored profile', '21: an account')
        @(Find-UncoveredOwnerData -Lines @($lines[0], $lines[1], $lines[8], $lines[9], $lines[10], $lines[11], '}')) | Should -BeNullOrEmpty
        @(Find-UncoveredOwnerData -Lines (@('@OwnerOnly') + $lines)) | Should -BeNullOrEmpty
    }

    It 'finds the profile writes through the names that a file gives the real graph''s settings and providers, and the Copilot profile named anywhere in the file' {
        $lines = @(
            'class AliasTest {'
            '    private val graph = (context.applicationContext as KestrelApplication).graph'
            '    private val settings = graph.settings'
            '    private val providers get() = graph.providers'
            '    private val copilot = Profile("p", "Copilot", CatalogLoader.COPILOT, "github-copilot")'
            '    @Test'
            '    fun writesThroughTheSettingsName() = runBlocking {'
            '        settings.set(SettingKeys.PROVIDERS, setting(copilot))'
            '    }'
            '    @Test'
            '    fun savesAProfile() = runBlocking {'
            '        providers.save(draft(), credential, emptyList(), makeDefault = false)'
            '    }'
            '    @Test'
            '    fun signsInAgain() = runBlocking {'
            '        graph.providers.signInAgain("p")'
            '    }'
            '    @Test'
            '    fun replacesACredential() = runBlocking {'
            '        graph.providers.replaceCredential("p", credential)'
            '    }'
            '    @Test'
            '    fun savesAConversation() = runBlocking {'
            '        graph.conversationStore.save(snapshot)'
            '    }'
            '}'
        )

        @(Find-UncoveredOwnerData -Lines $lines) | Should -Be @(
            '8: a Copilot profile in SettingKeys.PROVIDERS'
            '12: a sign-in or a stored profile'
            '16: a sign-in or a stored profile'
            '20: a sign-in or a stored profile'
        )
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
