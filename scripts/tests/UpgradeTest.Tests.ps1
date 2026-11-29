# Tests of scripts\lib\UpgradeTest.ps1, the pure parts of scripts\upgrade-test.ps1. scripts\test-scripts.ps1 runs these
# tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\UpgradeTest.ps1"
}

Describe 'The upgrade test' {
    It 'accepts only its own disposable AVD' {
        Test-UpgradeTestAvdAnswer @('kestrel-release-test', 'OK') | Should -BeTrue
        Test-UpgradeTestAvdAnswer @('kestrel-api37', 'OK') | Should -BeFalse
        Test-UpgradeTestAvdAnswer @('kestrel-release-test-old', 'OK') | Should -BeFalse
        Test-UpgradeTestAvdAnswer @('zoran', 'OK') | Should -BeFalse
    }

    It 'answers the model list, and tells whether a request carried the test key' {
        $list = Get-UpgradeStubAnswer @('GET /v1/models HTTP/1.1', 'Host: 127.0.0.1:18080', 'Authorization: Bearer kestrel-upgrade-test-key')
        $list.Status | Should -BeExactly '200 OK'
        ($list.Body | ConvertFrom-Json).data[0].id | Should -BeExactly 'kestrel-upgrade-model'
        $list.Authorized | Should -BeTrue

        (Get-UpgradeStubAnswer @('GET /v1/models HTTP/1.1', 'Authorization: Bearer another-key')).Authorized | Should -BeFalse
        (Get-UpgradeStubAnswer @('GET /v1/models HTTP/1.1')).Authorized | Should -BeFalse
        (Get-UpgradeStubAnswer @('GET /api/tags HTTP/1.1')).Status | Should -BeExactly '404 Not Found'
    }

    It 'reads an APK''s package and version from aapt2''s badging' {
        $badging = ConvertFrom-Badging "package: name='dev.kestrel' versionCode='110' versionName='1.1.0' platformBuildVersionName='17'"

        $badging.Package | Should -BeExactly 'dev.kestrel'
        $badging.VersionCode | Should -Be 110
        $badging.VersionName | Should -BeExactly '1.1.0'
        (ConvertFrom-Badging 'not badging').Package | Should -BeNullOrEmpty
    }

    It 'accepts only an APK whose one signer is the release key' {
        $release = @('Signer #1 certificate DN: CN=Kestrel, O=ak800i', "Signer #1 certificate SHA-256 digest: $ReleaseCertificateDigest")
        $debug = @('Signer #1 certificate DN: CN=Android Debug, O=Android, C=US', 'Signer #1 certificate SHA-256 digest: 00ff')

        Test-ReleaseSigner $release | Should -BeTrue
        Test-ReleaseSigner $debug | Should -BeFalse
        Test-ReleaseSigner ($release + @('Signer #2 certificate DN: CN=Other', 'Signer #2 certificate SHA-256 digest: 00ff')) | Should -BeFalse
    }

    It 'names every piece of the data that was missing before the update or changed with it' {
        $kept = [pscustomobject]@{ TestMode = 'on'; Profile = $true; Default = $true; Models = $true; Request = $true }

        @(Get-UpgradeDataChange -Before $kept -After $kept).Count | Should -Be 0
        @(Get-UpgradeDataChange -Before $kept -After ([pscustomobject]@{ TestMode = 'off'; Profile = $true; Default = $true; Models = $false; Request = $true })) |
            Should -Be @('test mode: on before the update, off after it', 'models: shown before the update, not after it')
        @(Get-UpgradeDataChange -Before ([pscustomobject]@{ TestMode = 'unknown'; Profile = $false; Default = $true; Models = $true; Request = $true }) -After $kept) |
            Should -Be @('test mode: unknown before the update', 'profile: not made before the update')
        Get-UpgradeModelsText | Should -BeExactly 'Lightweight: kestrel-upgrade-model. Versatile: kestrel-upgrade-model.'
    }

    It 'finds a whole line of a node''s text, also in a text of several lines' {
        $dump = '<?xml version="1.0" encoding="UTF-8"?><hierarchy><node text="vLLM (default)" bounds="[0,0][100,40]" />' +
            '<node text="vLLM&#10;Lightweight: m. Versatile: m.&#10;This month: 2 requests" bounds="[0,40][100,120]" /></hierarchy>'

        Test-UiTextLine -Dump $dump -Line 'Lightweight: m. Versatile: m.' | Should -BeTrue
        Test-UiTextLine -Dump $dump -Line (Get-UpgradeProfileTitle) | Should -BeTrue
        Test-UiTextLine -Dump $dump -Line 'Lightweight: m.' | Should -BeFalse
        Test-UiTextLine -Dump 'not a dump' -Line 'vLLM' | Should -BeFalse
    }
}
