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
    }

    It 'finds a whole line of a node''s text, also in a text of several lines' {
        $dump = '<?xml version="1.0" encoding="UTF-8"?><hierarchy><node text="vLLM (default)" bounds="[0,0][100,40]" />' +
            '<node text="vLLM&#10;Lightweight: m. Versatile: m.&#10;This month: 2 requests" bounds="[0,40][100,120]" /></hierarchy>'

        Test-UiTextLine -Dump $dump -Line 'Lightweight: m. Versatile: m.' | Should -BeTrue
        Test-UiTextLine -Dump $dump -Line 'vLLM (default)' | Should -BeTrue
        Test-UiTextLine -Dump $dump -Line 'Lightweight: m.' | Should -BeFalse
        Test-UiTextLine -Dump 'not a dump' -Line 'vLLM' | Should -BeFalse
    }

    It 'reads test mode from the home page' {
        $page = '<hierarchy><node text="Kestrel" bounds="[0,0][100,40]" /><node text="Test mode is off" bounds="[0,40][100,80]" /></hierarchy>'

        Get-UpgradeTestMode $page | Should -BeExactly 'off'
        Get-UpgradeTestMode $page.Replace('is off', 'is on') | Should -BeExactly 'on'
        Get-UpgradeTestMode $page.Replace('Test mode is off', 'Test mode') | Should -BeExactly 'unknown'
        Get-UpgradeTestMode 'ERROR: could not get idle state.' | Should -BeExactly 'unknown'
    }

    It 'names the files of its AVD that are left, so that it neither starts over one nor ends with one' {
        @(Get-UpgradeTestAvdLeft $TestDrive).Count | Should -Be 0

        Set-Content -LiteralPath (Join-Path $TestDrive 'kestrel-release-test.ini') -Value 'path=x'
        New-Item -ItemType Directory (Join-Path $TestDrive 'kestrel-api37.avd') | Out-Null
        Get-UpgradeTestAvdLeft $TestDrive | Should -Be @((Join-Path $TestDrive 'kestrel-release-test.ini'))

        New-Item -ItemType Directory (Join-Path $TestDrive 'kestrel-release-test.avd') | Out-Null
        Get-UpgradeTestAvdLeft $TestDrive | Should -Be @((Join-Path $TestDrive 'kestrel-release-test.avd'), (Join-Path $TestDrive 'kestrel-release-test.ini'))
    }

    It 'answers a whole request and records it, and records a connection that sends no whole request without waiting for it' {
        $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
        $listener.Start()
        try {
            $port = $listener.LocalEndpoint.Port
            $client = New-Object System.Net.Sockets.TcpClient('127.0.0.1', $port)
            $request = [System.Text.Encoding]::ASCII.GetBytes("GET /v1/models HTTP/1.1`r`nHost: 127.0.0.1`r`nAuthorization: Bearer kestrel-upgrade-test-key`r`n`r`n")
            $client.GetStream().Write($request, 0, $request.Length)
            Invoke-UpgradeStubClient $listener.AcceptTcpClient() 2000 | Should -BeExactly 'request path=/v1/models authorized=True'
            (New-Object System.IO.StreamReader($client.GetStream())).ReadToEnd() | Should -Match '(?s)^HTTP/1\.1 200 OK\r\n.*"id":"kestrel-upgrade-model"'
            $client.Close()

            $silent = New-Object System.Net.Sockets.TcpClient('127.0.0.1', $port)
            $partial = [System.Text.Encoding]::ASCII.GetBytes("GET /v1/models HTTP/1.1`r`nAuthorization: Bearer kestrel-upgrade-test-key`r`n")
            $silent.GetStream().Write($partial, 0, $partial.Length)
            $watch = [System.Diagnostics.Stopwatch]::StartNew()
            Invoke-UpgradeStubClient $listener.AcceptTcpClient() 300 | Should -BeExactly 'request incomplete'
            $watch.ElapsedMilliseconds | Should -BeLessThan 5000
            $silent.Close()

            $closed = New-Object System.Net.Sockets.TcpClient('127.0.0.1', $port)
            $closed.Close()
            Invoke-UpgradeStubClient $listener.AcceptTcpClient() 2000 | Should -BeExactly 'request incomplete'
        } finally {
            $listener.Stop()
        }
    }

    It 'runs every step of its cleanup when one fails, and keeps the test''s own error before the cleanup''s' {
        $failures = [System.Collections.Generic.List[string]]::new()
        $failures.Add('The new release did not install over the old one.')

        Invoke-CleanupStep $failures 'stop the emulator' { 'emulator stopped: False'; throw 'Get-CimInstance failed.' } | Should -BeExactly 'emulator stopped: False'
        Invoke-CleanupStep $failures 'delete the AVD' { 'avd deleted: True' } | Should -BeExactly 'avd deleted: True'

        @($failures) | Should -Be @('The new release did not install over the old one.', "The cleanup step 'stop the emulator' failed: Get-CimInstance failed.")
    }

    It 'counts every connection and the requests with the key, and names what the counts show wrong about the update' {
        $record = Measure-UpgradeStubRequest @('stub: listening', 'request path=/v1/models authorized=True', 'request path=/v1/models authorized=False',
            'request incomplete', 'request path=/api/tags authorized=True')
        $record.Total | Should -Be 4
        $record.Authorized | Should -Be 1

        $before = [pscustomobject]@{ Total = 2; Authorized = 1 }
        @(Get-UpgradeRequestChange -Before $before -Read $before -Refresh ([pscustomobject]@{ Total = 3; Authorized = 2 })).Count | Should -Be 0
        @(Get-UpgradeRequestChange -Before $before -Read $before -Refresh ([pscustomobject]@{ Total = 3; Authorized = 1 })) |
            Should -Be @('key: the refresh after the update did not carry the profile''s key')
        $read = [pscustomobject]@{ Total = 3; Authorized = 2 }
        @(Get-UpgradeRequestChange -Before $before -Read $read -Refresh ([pscustomobject]@{ Total = 4; Authorized = 3 })) |
            Should -Be @('network log: the new release reached the stub before its log was read (connections: 1), so the entry may be its own')
    }
}
