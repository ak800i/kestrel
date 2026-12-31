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
    It 'accepts the update button only in the Android installer, not in the app' {
        $page = '<hierarchy><node package="com.google.android.packageinstaller" text="Update" enabled="true" bounds="[10,20][30,40]"/></hierarchy>'
        (Get-UpgradeInstallerButton $page).X | Should -Be 20
        Get-UpgradeInstallerButton ($page.Replace('com.google.android.packageinstaller', 'dev.kestrel')) | Should -BeNullOrEmpty
        Get-UpgradeInstallerButton ($page.Replace('true', 'false')) | Should -BeNullOrEmpty
    }

    It 'reads a routine confirmation below the question and answer, not the question alone' {
        $first = '<hierarchy><node text="Save that as Upgrade views"/><node text="Your answer"/><node text="yes"/></hierarchy>'
        $last = '<hierarchy><node text="Saved the routine &apos;Upgrade views&apos;."/></hierarchy>'
        $saved = "Saved the routine 'Upgrade views'."
        Test-UiTextHeld $first $saved | Should -BeFalse
        Test-UiTextHeld @($first, $last) $saved | Should -BeTrue
    }

    It 'requires the file access status itself to be off, not just the installer' {
        $page = '<hierarchy><node text="Files on this phone"/><node text="Off: Kestrel has no file tools."/><node text="Off: While this is on, Kestrel can open the installer."/></hierarchy>'
        Test-UpgradeFilesOff $page | Should -BeTrue
        Test-UpgradeFilesOff ($page.Replace('Off: Kestrel has no file tools.', 'On: Kestrel can list files.')) | Should -BeFalse
        Test-UpgradeFilesOff '' | Should -BeFalse
    }

    It 'requires evidence of the app start and detects even a permission page that closed again' {
        $start = 'ActivityTaskManager: START u0 {flg=0x10000000 cmp=dev.kestrel/.app.MainActivity} from uid 2000'
        Test-UpgradeNoPermissionPage $start | Should -BeTrue
        Test-UpgradeNoPermissionPage '' | Should -BeFalse
        foreach ($action in 'MANAGE_APP_ALL_FILES_ACCESS_PERMISSION', 'MANAGE_UNKNOWN_APP_SOURCES') {
            $page = "ActivityTaskManager: START u0 {act=android.settings.$action dat=package:dev.kestrel cmp=com.android.settings/.Settings}"
            Test-UpgradeNoPermissionPage "$start`n$page`n$start" | Should -BeFalse
        }
    }

    It 'reads only the checked choice on the Network access page after the update' {
        $row = '<node class="android.view.View" checked="{0}"><node text="{1}"/><node class="android.widget.RadioButton" checked="false"/></node>'
        $page = '<hierarchy>' + ($row -f '{0}', 'Restricted') + ($row -f '{1}', 'Full') + '</hierarchy>'
        Get-UpgradeNetworkAccess ($page -f 'true', 'false') | Should -BeExactly 'Restricted'
        Get-UpgradeNetworkAccess ($page -f 'false', 'true') | Should -BeExactly 'Full'
        Get-UpgradeNetworkAccess ($page -f 'true', 'true') | Should -BeExactly 'unknown'
        Get-UpgradeNetworkAccess '<hierarchy><node text="Restricted"/></hierarchy>' | Should -BeExactly 'unknown'
    }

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

    It 'accepts only an APK whose one signer is the expected key' {
        $release = @('Signer #1 certificate DN: CN=Kestrel, O=ak800i', "Signer #1 certificate SHA-256 digest: $ReleaseCertificateDigest")
        $debug = @('Signer #1 certificate DN: CN=Android Debug, O=Android, C=US', 'Signer #1 certificate SHA-256 digest: 00ff')

        Test-SoleSigner $release $ReleaseCertificateDigest | Should -BeTrue
        Test-SoleSigner $debug $ReleaseCertificateDigest | Should -BeFalse
        Test-SoleSigner $debug '00ff' | Should -BeTrue
        Test-SoleSigner ($release + @('Signer #2 certificate DN: CN=Other', 'Signer #2 certificate SHA-256 digest: 00ff')) $ReleaseCertificateDigest | Should -BeFalse
    }

    It 'reads the SHA-256 digest of keytool''s listing of a certificate' {
        $digest = (0..31 | ForEach-Object { '{0:X2}' -f ($_ * 7 % 256) }) -join ':'
        ConvertFrom-KeytoolDigest @('Alias name: androiddebugkey', "`t SHA1: 00:11", "`t SHA256: $digest", 'Signature algorithm name: SHA256withRSA') |
            Should -BeExactly $digest.Replace(':', '').ToLowerInvariant()
        ConvertFrom-KeytoolDigest @('Alias name: androiddebugkey', "`t SHA1: 00:11") | Should -BeNullOrEmpty
    }

    It 'checks an APK against the hash file of its release' {
        $apk = Join-Path $TestDrive 'kestrel-1.1.0.apk'
        Set-Content -LiteralPath $apk -Value 'apk' -NoNewline
        $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
        Set-Content -LiteralPath "$apk.sha256" -Value "$hash  kestrel-1.1.0.apk"
        Test-ApkHash -Apk $apk -HashFile "$apk.sha256" | Should -BeTrue

        Set-Content -LiteralPath "$apk.sha256" -Value "$('0' * 64)  kestrel-1.1.0.apk"
        Test-ApkHash -Apk $apk -HashFile "$apk.sha256" | Should -BeFalse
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

    It 'finds the profile''s models by the names of an older release''s Providers page and of 1.3.2''s' {
        $page = "<hierarchy><node text=""vLLM&#10;Lightweight: $UpgradeTestModel. Versatile: $UpgradeTestModel.&#10;This month: 2 requests"" bounds=""[0,40][100,120]"" /></hierarchy>"

        Test-UpgradeModelsShown $page | Should -BeTrue
        Test-UpgradeModelsShown $page.Replace('Lightweight', 'Everyday').Replace('Versatile', 'Stronger') | Should -BeTrue
        Test-UpgradeModelsShown $page.Replace("Versatile: $UpgradeTestModel", 'Versatile: other') | Should -BeFalse
        Test-UpgradeModelsShown 'not a dump' | Should -BeFalse
    }
    It 'finds the profile check''s entry anywhere in the network log, also far below its first screen' {
        $entry = { param($Text) "<hierarchy><node text=""$Text"" bounds=""[0,0][100,40]"" /></hierarchy>" }
        $first = & $entry 'POST 127.0.0.1/v1/chat/completions'

        Test-UpgradeLogEntry @($first, (& $entry 'GET 127.0.0.1/v1/models')) | Should -BeTrue
        Test-UpgradeLogEntry @($first, (& $entry 'GET 127.0.0.1/v1/models?x')) | Should -BeFalse
        Test-UpgradeLogEntry @($first, 'not a dump') | Should -BeFalse
    }

    It 'finds the row of the network log that hides the profile check''s entry' {
        $page = { param($Text) "<hierarchy><node text=""Your AI provider: 3 requests"" bounds=""[0,0][100,40]"" /><node text=""$Text"" bounds=""[0,40][100,80]"" /></hierarchy>" }

        Find-UpgradeModelsRow (& $page 'Your AI provider&apos;s list of models: 2 requests') | Should -BeExactly "Your AI provider's list of models: 2 requests"
        Find-UpgradeModelsRow (& $page 'GET 127.0.0.1/v1/models') | Should -BeNullOrEmpty
        Find-UpgradeModelsRow 'not a dump' | Should -BeNullOrEmpty
    }

    It 'reads test mode from the home page' {
        $page = '<hierarchy><node text="Kestrel" bounds="[0,0][100,40]" /><node text="Test mode is off" bounds="[0,40][100,80]" /></hierarchy>'

        Get-UpgradeTestMode $page | Should -BeExactly 'off'
        Get-UpgradeTestMode $page.Replace('is off', 'is on') | Should -BeExactly 'on'
        Get-UpgradeTestMode $page.Replace('Test mode is off', 'Test mode') | Should -BeExactly 'unknown'
        # Since 1.3.2 the home page's Safety entry names the mode too; the test reads an older release's page as well.
        Get-UpgradeTestMode $page.Replace('Test mode is off', 'Standard, test mode on') | Should -BeExactly 'on'
        Get-UpgradeTestMode $page.Replace('Test mode is off', 'Full-auto, test mode off') | Should -BeExactly 'off'
        Get-UpgradeTestMode 'ERROR: could not get idle state.' | Should -BeExactly 'unknown'
    }

    It 'finds Safety below the first screen and refuses conflicting readings while scrolling' {
        $top = '<hierarchy><node text="Talking"/></hierarchy>'
        $safety = '<hierarchy><node text="Standard, test mode off"/></hierarchy>'
        Get-UpgradeTestMode @($top, $safety) | Should -BeExactly 'off'
        Get-UpgradeTestMode @($top, $safety, $safety.Replace('off', 'on')) | Should -BeExactly 'unknown'
    }

    It 'finds an editable field by its label, and not by a heading or a card with the same text' {
        $form = '<hierarchy><node text="Server address" class="android.widget.TextView" bounds="[0,300][500,340]" />' +
            '<node text="http://127.0.0.1:8000/v1" class="android.widget.EditText" focused="false" bounds="[40,360][1040,480]">' +
            '<node text="Server address" class="android.widget.TextView" bounds="[60,350][300,380]" /></node>' +
            '<node text="" class="android.widget.EditText" focused="true" hint="Key (optional)" bounds="[40,600][1040,720]" /></hierarchy>'

        $address = Find-UpgradeField $form 'Server address'
        $address.X | Should -Be 540
        $address.Y | Should -Be 420
        $address.Focused | Should -BeFalse
        $address.Text | Should -BeExactly 'http://127.0.0.1:8000/v1'
        (Find-UpgradeField $form 'Key (optional)').Focused | Should -BeTrue
        Find-UpgradeField $form.Replace('android.widget.EditText', 'android.view.View') 'Server address' | Should -BeNullOrEmpty
        Find-UpgradeField '<hierarchy><node text="Server address" class="android.view.View" bounds="[0,0][9,9]" /></hierarchy>' 'Server address' |
            Should -BeNullOrEmpty
        Find-UpgradeField 'ERROR: null root node returned by UiTestAutomationBridge.' 'Server address' | Should -BeNullOrEmpty
    }

    It 'tells the add flow''s pages apart, also the method page whose card has the address field''s label' {
        $field = { param($label, $value) "<node text=""$value"" class=""android.widget.EditText"" focused=""false"" bounds=""[40,360][1040,480]"">" +
            "<node text=""$label"" class=""android.widget.TextView"" bounds=""[60,350][300,380]"" /></node>" }
        $provider = '<hierarchy><node text="Add a profile" bounds="[0,0][9,9]" />' + (& $field 'Search providers' 'vLL') +
            '<node text="vLLM" bounds="[0,500][9,540]" /></hierarchy>'
        $method = '<hierarchy><node text="Add a profile" bounds="[0,0][9,9]" /><node text="How do you want to sign in to vLLM?" bounds="[0,40][9,80]" />' +
            '<node class="android.view.View" clickable="true" bounds="[40,100][1040,200]"><node text="Server address" bounds="[60,120][300,160]" /></node></hierarchy>'
        $form = '<hierarchy><node text="Server address" bounds="[0,300][500,340]" />' + (& $field 'Server address' 'http://127.0.0.1:8000/v1') +
            (& $field 'Key (optional)' '') + '<node text="Check" bounds="[0,800][9,840]" /></hierarchy>'

        Get-UpgradeAddPage $provider | Should -BeExactly 'provider'
        Get-UpgradeAddPage $method | Should -BeExactly 'method'
        Get-UpgradeAddPage $method.Replace('<node text="Server address" bounds="[60,120][300,160]" />', '') | Should -BeExactly 'unknown'
        Get-UpgradeAddPage $form | Should -BeExactly 'form'
        Get-UpgradeAddPage ($form -replace '<node text="" class="android.widget.EditText".*?</node>', '') | Should -BeExactly 'unknown'
        Get-UpgradeAddPage 'not a dump' | Should -BeExactly 'unknown'
        Get-UpgradeAddPageName 'method' | Should -BeExactly "'How do you want to sign in to vLLM?'"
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
            (Invoke-UpgradeStubClient $listener.AcceptTcpClient() 2000).Record | Should -BeExactly 'request path=/v1/models authorized=True'
            (New-Object System.IO.StreamReader($client.GetStream())).ReadToEnd() | Should -Match '(?s)^HTTP/1\.1 200 OK\r\n.*"id":"kestrel-upgrade-model"'
            $client.Close()

            $silent = New-Object System.Net.Sockets.TcpClient('127.0.0.1', $port)
            $partial = [System.Text.Encoding]::ASCII.GetBytes("GET /v1/models HTTP/1.1`r`nAuthorization: Bearer kestrel-upgrade-test-key`r`n")
            $silent.GetStream().Write($partial, 0, $partial.Length)
            $watch = [System.Diagnostics.Stopwatch]::StartNew()
            (Invoke-UpgradeStubClient $listener.AcceptTcpClient() 300).Record | Should -BeExactly 'request incomplete'
            $watch.ElapsedMilliseconds | Should -BeLessThan 5000
            $silent.Close()

            $closed = New-Object System.Net.Sockets.TcpClient('127.0.0.1', $port)
            $closed.Close()
            (Invoke-UpgradeStubClient $listener.AcceptTcpClient() 2000).Record | Should -BeExactly 'request incomplete'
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
            'request incomplete', 'request path=/api/tags authorized=True',
            'request path=/v1/chat/completions authorized=True kind=agent reply=finish routes=True alias=False fact=True')
        $record.Total | Should -Be 5
        $record.Authorized | Should -Be 1
        $record.Chats | Should -Be 1
        $chat = $record.Records[4]
        $chat.Kind | Should -BeExactly 'agent'
        $chat.Reply | Should -BeExactly 'finish'
        $chat.Routes | Should -BeTrue
        $chat.Alias | Should -BeFalse
        $chat.Fact | Should -BeTrue

        $before = [pscustomobject]@{ Total = 2; Authorized = 1 }
        $base = [pscustomobject]@{ Total = 6; Authorized = 1 }
        @(Get-UpgradeRequestChange -Before $before -Read $before -RefreshBase $base -Refresh ([pscustomobject]@{ Total = 7; Authorized = 2 })).Count | Should -Be 0
        @(Get-UpgradeRequestChange -Before $before -Read $before -RefreshBase $base -Refresh ([pscustomobject]@{ Total = 7; Authorized = 1 })) |
            Should -Be @('key: the refresh after the update did not carry the profile''s key')
        $read = [pscustomobject]@{ Total = 3; Authorized = 2 }
        @(Get-UpgradeRequestChange -Before $before -Read $read -RefreshBase $read -Refresh ([pscustomobject]@{ Total = 4; Authorized = 3 })) |
            Should -Be @('network log: the new release reached the stub before its log was read (connections: 1), so the entry may be its own')
    }
}

Describe 'The memory of the update from 1.1.x' {
    BeforeAll {
        $dot = [char]0x00B7
        $mark = [char]0x02C6
        # A chat request as Kestrel's Chat Completions adapter sends it, read back as ConvertFrom-Json gives it to the stub.
        function New-ChatRequest([string[]]$Texts, [string[]]$Tools = @('open_app', 'tap', 'finish'), [bool]$Stream = $true) {
            $request = [ordered]@{
                model = 'kestrel-upgrade-model'
                messages = @($Texts | ForEach-Object { [ordered]@{ role = 'user'; content = $_ } })
                tools = @($Tools | ForEach-Object { [ordered]@{ type = 'function'; function = [ordered]@{ name = $_ } } })
                stream = $Stream
            }
            ConvertTo-Json -InputObject $request -Depth 8 | ConvertFrom-Json
        }
        # The fixture's list, which the test's entry never shows, and its Views page, where the entry lands, before and after
        # the tap of its check box, as ObservationBuilder writes them.
        $list = "Step 1: open_app`nObservation 2 $dot App: Kestrel fixtures (dev.kestrel.testapp) $dot Screen: ""Kestrel${mark}fixtures"" $dot Keyboard: hidden`n" +
            "[1] text ""Kestrel${mark}fixtures"" @top`n[2] button ""Views"" @main`n[3] button ""Test${mark}Shop"" @main"
        $views = "Step 1: open_app`nObservation 2 $dot App: Kestrel fixtures (dev.kestrel.testapp) $dot Screen: ""Views${mark}fixture"" $dot Keyboard: hidden`n" +
            "[1] Text ""Views${mark}fixture"" @top`n[2] Text ""Ready"" @top`n[5] CheckBox ""Remember${mark}me"" unchecked ""not${mark}checked"" @top"
        $checked = "Observation 3 $dot App: Kestrel fixtures (dev.kestrel.testapp) $dot Screen: ""Views${mark}fixture"" $dot Keyboard: hidden`n" +
            "[1] Text ""Views${mark}fixture"" @top`n[2]* Text ""Checked${mark}Remember${mark}me"" @top`n[5] CheckBox ""Remember${mark}me"" checked ""checked"" @top"
        $launcher = "Observation 1 $dot App: Pixel Launcher (com.google.android.apps.nexuslauncher) $dot Keyboard: hidden`n[1] ""Views"" @main"
    }

    It 'reads the parts of the saved note before opening the fixture for the long transcript' {
        $course = New-UpgradeModelCourse
        $request = New-ChatRequest @('Read each part of my upgrade note then show the Views page of Kestrel fixtures') @('memory', 'open_app')
        foreach ($part in 1..20) {
            $reply = Get-UpgradeModelReply $request $course
            $reply.Tool | Should -BeExactly 'memory'
            $reply.Arguments.action | Should -BeExactly 'recall'
            $reply.Arguments.query | Should -BeExactly "upgrade note part $part"
            $course = Step-UpgradeModelCourse $course $reply
        }
        (Get-UpgradeModelReply $request $course).Tool | Should -BeExactly 'open_app'
    }

    It 'opens the fixture app on its Views page, taps the check box once, and finishes once the box shows checked, with the route notes' {
        $course = New-UpgradeModelCourse
        $start = Get-UpgradeModelReply (New-ChatRequest @('Show the Views page of Kestrel fixtures')) $course
        $start.Kind | Should -BeExactly 'agent'
        $start.Tool | Should -BeExactly 'open_app'
        $start.Arguments.name | Should -BeExactly 'Kestrel fixtures'
        (Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', $launcher)) $course).Tool | Should -BeExactly 'open_app'

        $tap = Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', $launcher, $views)) $course
        $tap.Tool | Should -BeExactly 'tap'
        $tap.Arguments.target | Should -Be 5
        $tap.Arguments.category | Should -BeExactly 'ordinary_settings'
        $course = Step-UpgradeModelCourse $course $tap
        $course.Tapped | Should -BeExactly 'Remember me'
        $course.RunTapped | Should -BeTrue

        $first = Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', $views, $checked)) $course
        $first.Tool | Should -BeExactly 'finish'
        @($first.Arguments.evidence | ForEach-Object { $_.target }) | Should -Be @(1, 5)
        $first.Arguments.signature | Should -BeExactly 'fixtures.show.views'
        @($first.Arguments.notes | ForEach-Object { $_.note }) -join '|' | Should -BeExactly "open ""Kestrel fixtures"" $([char]0x2192) tap ""Remember me""|tap ""Remember me"""
        @($first.Arguments.notes | ForEach-Object { $_.app } | Select-Object -Unique) | Should -Be @('Kestrel fixtures')
        $course = Step-UpgradeModelCourse $course $first
        $course.Finished | Should -Be 1
        $course.RunTapped | Should -BeFalse

        # The second run taps again from its own fresh page, and its finish makes the active note only.
        (Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', $views)) $course).Tool | Should -BeExactly 'tap'
        $course = Step-UpgradeModelCourse $course $tap
        $second = Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', $checked)) $course
        @($second.Arguments.notes | ForEach-Object { $_.note }) -join '|' | Should -BeExactly "open ""Kestrel fixtures"" $([char]0x2192) tap ""Remember me"""
    }

    It 'fails, and never taps a second time in a run, when the tap''s result does not show or the app shows another page' {
        $course = Step-UpgradeModelCourse (New-UpgradeModelCourse) (Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', $views)) (New-UpgradeModelCourse))
        (Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', $views)) $course).Tool | Should -BeExactly 'fail'
        (Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', $list)) (New-UpgradeModelCourse)).Tool | Should -BeExactly 'fail'
        (Get-UpgradeModelReply (New-ChatRequest @('Show the Views page', "Observation 4 $dot App: Kestrel fixtures (dev.kestrel.testapp)`n[1] ""Other"" @main")) $course).Tool | Should -BeExactly 'fail'
    }

    It 'records the tools of the steps that the old release recorded for its routine, and names any other recording' {
        $steps = "The owner's request: ""Show the Views page""`nThe recorded steps:`n1. open_app arguments {""name"":""Kestrel fixtures""} $([char]0x2192) screen ""Views${mark}fixture""`n" +
            "2. tap ""Remember${mark}me"" (CheckBox) arguments {""target"":5}"
        $head = @('POST /v1/chat/completions HTTP/1.1', 'Authorization: Bearer kestrel-upgrade-test-key')
        $answer = Get-UpgradeStubAnswer -Head $head -Body (ConvertTo-Json -InputObject (New-ChatRequest @($steps) @('make_routine')) -Depth 8)
        $answer.Record | Should -BeExactly 'request path=/v1/chat/completions authorized=True kind=routine reply=make_routine routes=True alias=False fact=False steps=open_app,tap'
        (ConvertFrom-UpgradeStubRecord $answer.Record).Steps | Should -Be @('open_app', 'tap')
        (ConvertFrom-UpgradeStubRecord 'request path=/v1/chat/completions authorized=True kind=agent reply=tap routes=False alias=False fact=False').Steps | Should -BeNullOrEmpty

        $memory = [pscustomobject]@{ Fact = $true; Alias = $true; ActiveRoute = $true; WaitingRoute = $true; Routine = $true; RecordedSteps = @('open_app', 'tap') }
        @(Get-UpgradeOldMemoryChange $memory).Count | Should -Be 0
        $memory.RecordedSteps = @('open_app', 'tap', 'open_app')
        @(Get-UpgradeOldMemoryChange $memory) | Should -Be @('routine: the old release recorded its steps as open_app, tap, open_app, not open_app, tap')
    }

    It 'sees that the fixture app''s launcher entry is the one that lands on its Views page' {
        Test-UpgradeFixtureEntry @('dev.kestrel.testapp/.ViewsEntry') | Should -BeTrue
        Test-UpgradeFixtureEntry @('priority=0 preferredOrder=0', 'dev.kestrel.testapp/.ViewsEntry') | Should -BeTrue
        Test-UpgradeFixtureEntry @('dev.kestrel.testapp/.FixturesEntry') | Should -BeFalse
        Test-UpgradeFixtureEntry @('No activity found') | Should -BeFalse
    }

    It 'accepts the completion audit of 1.3.0 and later, which counts as no step of the task' {
        $course = New-UpgradeModelCourse
        $audit = Get-UpgradeModelReply (New-ChatRequest @('Exact answer to check:') @('audit_verdict')) $course

        $audit.Kind | Should -BeExactly 'audit'
        $audit.Tool | Should -BeExactly 'audit_verdict'
        $audit.Arguments.verdict | Should -BeExactly 'accepted'
        $after = Step-UpgradeModelCourse $course $audit
        $after.RunTapped | Should -BeFalse
        $after.Finished | Should -Be 0
    }

    It 'gives the routine without slots for make_routine, and a text to a request without tools' {
        $routine = Get-UpgradeModelReply (New-ChatRequest @('The recorded steps') @('make_routine')) (New-UpgradeModelCourse)
        $routine.Kind | Should -BeExactly 'routine'
        @($routine.Arguments.slots).Count | Should -Be 0
        @($routine.Arguments.phrasings).Count | Should -BeGreaterOrEqual 3
        foreach ($phrasing in $routine.Arguments.phrasings) { $phrasing | Should -Match 'kestrel fixtures' }
        $sent = ConvertTo-Json -InputObject $routine.Arguments -Depth 2 | ConvertFrom-Json
        foreach ($phrase in $sent.phrasings) { $phrase | Should -BeOfType ([string]) }
        (Get-UpgradeModelReply (New-ChatRequest @('A title') @()) (New-UpgradeModelCourse)).Kind | Should -BeExactly 'other'
    }

    It 'answers a chat request as a stream or as JSON, with its tool call, and counts its finish' {
        $head = @('POST /v1/chat/completions HTTP/1.1', 'Authorization: Bearer kestrel-upgrade-test-key')
        $body = ConvertTo-Json -InputObject (New-ChatRequest @('Show the Views page', $launcher, $views, $checked)) -Depth 8 -Compress
        $course = [pscustomobject]@{ Finished = 0; Tapped = 'Remember me'; RunTapped = $true }
        $answer = Get-UpgradeStubAnswer -Head $head -Body $body -Course $course -Number 7
        $answer.ContentType | Should -BeExactly 'text/event-stream'
        $answer.Course.Finished | Should -Be 1
        $answer.Course.Tapped | Should -BeExactly 'Remember me'
        $answer.Course.RunTapped | Should -BeFalse
        $answer.Record | Should -BeExactly 'request path=/v1/chat/completions authorized=True kind=agent reply=finish routes=False alias=False fact=False'
        $chunks = @($answer.Body -split "`n`n" | Where-Object { $_ -like 'data: {*' } | ForEach-Object { $_.Substring(6) | ConvertFrom-Json })
        $chunks.Count | Should -Be 2
        $call = $chunks[0].choices[0].delta.tool_calls[0]
        $call.id | Should -BeExactly 'call_7'
        $call.function.name | Should -BeExactly 'finish'
        ($call.function.arguments | ConvertFrom-Json).evidence[0].target | Should -Be 1
        $chunks[1].choices[0].finish_reason | Should -BeExactly 'tool_calls'
        $answer.Body | Should -Match 'data: \[DONE\]\n\n$'

        $plain = Get-UpgradeStubAnswer -Head $head -Body (ConvertTo-Json -InputObject (New-ChatRequest @('Show the Views page') -Stream $false) -Depth 8) -Course $answer.Course -Number 8
        $plain.ContentType | Should -BeExactly 'application/json'
        $plain.Course.Finished | Should -Be 1
        $tap = Get-UpgradeStubAnswer -Head $head -Body (ConvertTo-Json -InputObject (New-ChatRequest @('Show the Views page', $views)) -Depth 8) -Course $plain.Course -Number 9
        $tap.Course.Tapped | Should -BeExactly 'Remember me'
        $tap.Course.RunTapped | Should -BeTrue
        $tap.Course.Finished | Should -Be 1
        ($plain.Body | ConvertFrom-Json).choices[0].message.tool_calls[0].function.name | Should -BeExactly 'open_app'
        (Get-UpgradeStubAnswer -Head $head -Body 'not json').Status | Should -BeExactly '400 Bad Request'
    }

    It 'reads a request''s whole body by its length or its chunks, as UTF-8, and nothing from a cut one' {
        $text = "{""a"":""m$([char]0x2192)n""}"
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($text)
        $head = [System.Text.Encoding]::ASCII.GetBytes("POST /v1/chat/completions HTTP/1.1`r`nContent-Length: $($bytes.Length)`r`n`r`n")
        $read = Read-UpgradeHttpRequest (New-Object System.IO.MemoryStream (, [byte[]]($head + $bytes)))
        $read.Complete | Should -BeTrue
        $read.Head[0] | Should -BeExactly 'POST /v1/chat/completions HTTP/1.1'
        $read.Body | Should -BeExactly $text

        $chunked = [System.Text.Encoding]::ASCII.GetBytes("POST /x HTTP/1.1`r`nTransfer-Encoding: chunked`r`n`r`n") +
            [System.Text.Encoding]::ASCII.GetBytes("3`r`n") + $bytes[0..2] + [System.Text.Encoding]::ASCII.GetBytes("`r`n$('{0:x}' -f ($bytes.Length - 3))`r`n") +
            $bytes[3..($bytes.Length - 1)] + [System.Text.Encoding]::ASCII.GetBytes("`r`n0`r`n`r`n")
        (Read-UpgradeHttpRequest (New-Object System.IO.MemoryStream (, [byte[]]$chunked))).Body | Should -BeExactly $text

        $cut = $head + $bytes[0..3]
        (Read-UpgradeHttpRequest (New-Object System.IO.MemoryStream (, [byte[]]$cut))).Complete | Should -BeFalse
    }

    It 'finds the route line, the alias''s value and the whole fact in a request''s text' {
        $lines = Get-UpgradeFactLines
        $whole = "The owner's instructions:`n  ## Routes`n  - open ""Kestrel fixtures"" $([char]0x2192) tap ""Remember me"" (version 1.0, en-US)`n" +
            "Facts: - ""mom"" = ""contact Upgrade Mom""`n - ""upgrade note"" = ""$($lines[0])\n$($lines[1])"""
        $marks = Get-UpgradeGuidanceMarks $whole
        $marks.Routes | Should -BeTrue
        $marks.Alias | Should -BeTrue
        $marks.Fact | Should -BeTrue
        $cut = Get-UpgradeGuidanceMarks ($whole.Substring(0, $whole.IndexOf('upgradefactend')).Replace('Upgrade Mom', 'Mama').Replace('tap "Remember me"', 'tap "Other"'))
        $cut.Routes | Should -BeFalse
        $cut.Alias | Should -BeFalse
        $cut.Fact | Should -BeFalse
    }

    It 'makes a fact of two lines, longer than 1,000 characters, with an =, that adb can type line by line' {
        $lines = @(Get-UpgradeFactLines)
        $lines.Count | Should -Be 2
        ($lines -join "`n").Length | Should -BeGreaterThan 1000
        ($lines -join "`n") | Should -Match ' = '
        foreach ($line in $lines) { ConvertTo-DeviceInputText $line | Should -Match '^''[^ ]+''$' }
    }

    It 'gives adb''s input text a quoted text with each space as %s, and refuses what it cannot type' {
        ConvertTo-DeviceInputText 'Show the "Views" page = 2' | Should -BeExactly '''Show%sthe%s"Views"%spage%s=%s2'''
        foreach ($text in "it's", '50%', "two`nlines", "m$([char]0x2192)n") { { ConvertTo-DeviceInputText $text } | Should -Throw '*cannot type*' }
    }

    It 'types a long line in parts that a field takes one after the other' {
        $line = (Get-UpgradeFactLines)[0]
        $parts = @(Split-UpgradeInputText $line)
        $parts.Count | Should -BeGreaterThan 1
        ($parts -join '') | Should -BeExactly $line
        foreach ($part in $parts) { $part.Length | Should -BeLessOrEqual $UpgradeTestTypingPart }
        @(Split-UpgradeInputText 'short') | Should -Be @('short')
        @(Split-UpgradeInputText '').Count | Should -Be 0
    }

    It 'makes memory or customizations only for a supported upgrade' {
        Get-UpgradeScenario -From '1.1.0' -To '1.2.0' | Should -BeExactly 'memory'
        Get-UpgradeScenario -From '1.1.3' -To '1.3.0' | Should -BeExactly 'memory'
        Get-UpgradeScenario -From '1.2.0' -To '1.2.1' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.2.1' -To '1.3.0' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.0.0' -To '1.1.0' | Should -BeNullOrEmpty
        Get-UpgradeScenario -From '1.1.0' -To '1.1.1' | Should -BeNullOrEmpty
        Get-UpgradeScenario -From '1.2.1' -To '1.2.0' | Should -BeNullOrEmpty
        Get-UpgradeScenario -From '1.2.0' -To '1.2.0' | Should -BeNullOrEmpty
        Get-UpgradeScenario -From '1.3.1' -To '1.3.2' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.3.2' -To '1.3.1' | Should -BeNullOrEmpty
        Get-UpgradeScenario -From '1.4.0' -To '1.4.1' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.4.1' -To '1.5.0' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.5.0' -To '1.5.1' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.5.0' -To '1.6.0' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.5.1' -To '1.6.0' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.6.0' -To '1.6.1' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.6.1' -To '1.7.0' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.7.0' -To '1.7.1' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.7.1' -To '1.8.0' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.8.0' -To '1.8.1' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.8.1' -To '1.9.0' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.9.0' -To '1.10.0' | Should -BeExactly 'customizations'
        Get-UpgradeScenario -From '1.10.0' -To '1.10.1' | Should -BeNullOrEmpty
        Get-UpgradeScenario -From '1.1.0-rc.1' -To '1.2.0' | Should -BeNullOrEmpty
    }

    It 'reads the old Memory page''s fact, alias, active and waiting route notes and routine from its scrolled screens' {
        $fact = [System.Security.SecurityElement]::Escape(((Get-UpgradeFactLines) -join "`n")).Replace("`n", '&#10;')
        $note = {
            param($Path, $About)
            '<node class="android.view.View" text="" bounds="[0,0][9,9]"><node text="' + $About + '" class="android.widget.TextView" bounds="[0,0][9,9]" />' +
                '<node class="android.widget.EditText" text="' + [System.Security.SecurityElement]::Escape($Path) + '" bounds="[0,0][9,9]" /></node>'
        }
        $top = '<hierarchy><node text="upgrade note" bounds="[0,0][9,9]" />' +
            "<node class=""android.widget.EditText"" text=""$fact"" bounds=""[0,0][9,9]"" />" +
            '<node text="mom" bounds="[0,0][9,9]" /><node text="Alias" bounds="[0,0][9,9]" /></hierarchy>'
        $bottom = '<hierarchy>' + (& $note (Get-UpgradeRoute 'Remember me') 'version 1.0') +
            (& $note (Get-UpgradeRoute 'Remember me' -Waiting) "version 1.0 $([char]0x00B7) new: not used until a second task finds the same route") +
            '<node class="android.widget.EditText" text="Upgrade views" bounds="[0,0][9,9]" /></hierarchy>'

        $memory = Get-UpgradeOldMemory @($top, $bottom) -RecordedSteps 'open_app', 'tap'
        foreach ($name in 'Fact', 'Alias', 'ActiveRoute', 'WaitingRoute', 'Routine') { $memory.$name | Should -BeTrue -Because $name }
        @(Get-UpgradeOldMemoryChange $memory).Count | Should -Be 0

        $oneTask = Get-UpgradeOldMemory @($top, $bottom.Replace('<node text="version 1.0" class', "<node text=""version 1.0 $([char]0x00B7) new: not used until a second task finds the same route"" class")) -RecordedSteps 'open_app', 'tap'
        $oneTask.ActiveRoute | Should -BeFalse
        @(Get-UpgradeOldMemoryChange $oneTask) | Should -Be @('memory: the old release''s Memory page does not show the activeroute that the test made')
        (Get-UpgradeOldMemory @($top.Replace('&#10;', ' '), $bottom)).Fact | Should -BeFalse
        (Get-UpgradeOldMemory @($top.Replace('<node text="Alias" bounds="[0,0][9,9]" />', ''), $bottom)).Alias | Should -BeFalse
    }

    It 'counts the conversion''s sentence on the activity log and finds a part that did not move' {
        $sentence = [System.Security.SecurityElement]::Escape((Get-UpgradeConversionSentence))
        $log = "<hierarchy><node text=""$sentence"" bounds=""[0,0][9,9]"" /><node text=""Kestrel started."" bounds=""[0,0][9,9]"" /></hierarchy>"
        $read = Get-UpgradeConversionLog $log
        $read.Sentences | Should -Be 1
        $read.Moved | Should -Be 1
        $read.Failed | Should -BeFalse
        $failed = Get-UpgradeConversionLog $log.Replace('Kestrel started.', 'Kestrel could not read the routines saved before 1.2.0. It keeps them and tries again at its next start.')
        $failed.Failed | Should -BeTrue
        $other = Get-UpgradeConversionLog $log.Replace('1 routine.', '0 routines.')
        $other.Sentences | Should -Be 0
        $other.Moved | Should -Be 1
        (Get-UpgradeConversionLog '<hierarchy><node text="Kestrel started." bounds="[0,0][9,9]" /></hierarchy>').Moved | Should -Be 0
    }

    It 'reads the Customizations screen''s converted items and the folder line with no folder' {
        $folder = '<node text="Kestrel has no folder yet." bounds="[0,0][9,9]" />'
        $memory = "<hierarchy>$folder<node text=""Saved before 1.2.0"" bounds=""[0,0][9,9]"" /><node text=""$([char]::ConvertFromUtf32(0x1F512)) Kept only in Kestrel&apos;s encrypted store."" bounds=""[0,0][9,9]"" /></hierarchy>"
        $instructions = "<hierarchy>$folder<node text=""instructions/apps/dev.kestrel.testapp.instructions.md"" bounds=""[0,0][9,9]"" /></hierarchy>"
        $skills = "<hierarchy>$folder<node text=""upgrade-views"" bounds=""[0,0][9,9]"" /></hierarchy>"

        $read = Get-UpgradeCustomizations -Scenario memory -Memory @($memory) -Instructions @($instructions) -Skills @($skills)
        foreach ($name in 'Facts', 'AppInstructions', 'Routine', 'NoFolder') { $read.$name | Should -BeTrue -Because $name }
        (Get-UpgradeCustomizations -Scenario memory -Memory @($memory.Replace($folder, '<node text="Kestrel&apos;s folder is ready." bounds="[0,0][9,9]" />')) -Instructions @($instructions) -Skills @($skills)).NoFolder | Should -BeFalse
        (Get-UpgradeCustomizations -Scenario memory -Memory @($memory.Replace('Kept only', 'Kept')) -Instructions @($instructions) -Skills @($skills)).Facts | Should -BeFalse
        (Get-UpgradeCustomizations -Scenario memory -Memory @($memory) -Instructions @($instructions) -Skills @($skills.Replace('upgrade-views', 'other'))).Routine | Should -BeFalse
        (Get-UpgradeCustomizations -Scenario customizations -Memory @($memory) -Instructions @($instructions) -Skills @($skills)).Facts | Should -BeFalse
    }

    It 'names everything that the new release shows wrong of the converted memory' {
        $log = [pscustomobject]@{ Sentences = 1; Moved = 1; Failed = $false }
        $screen = [pscustomobject]@{ Facts = $true; AppInstructions = $true; Routine = $true; NoFolder = $true }
        $guidance = [pscustomobject]@{ Routes = $true; Alias = $true; Fact = $true }
        $kept = [pscustomobject]@{ Conversion = $log; Restarted = $log; Customizations = $screen; Guidance = $guidance; Replayed = $true; ReplayRequests = 0 }
        @(Get-UpgradeNewMemoryChange $kept -Scenario memory).Count | Should -Be 0

        $twice = [pscustomobject]@{ Sentences = 2; Moved = 2; Failed = $false }
        $lost = [pscustomobject]@{ Conversion = $log; Restarted = $twice; Customizations = $screen; Guidance = [pscustomobject]@{ Routes = $false; Alias = $true; Fact = $true }; Replayed = $false; ReplayRequests = 3 }
        @(Get-UpgradeNewMemoryChange $lost -Scenario memory) | Should -Be @(
            'conversion: after a second start the activity log holds 2 entries of the conversion, not 1'
            'guidance: the first request of the task that names the fixture app holds no line of its routes'
            'routine: its phrasing did not replay it to the Views page'
            'routine: its replay sent 3 requests to the model')
        $silent = [pscustomobject]@{ Conversion = $log; Restarted = $log; Customizations = $screen; Guidance = $null; Replayed = $true; ReplayRequests = 0 }
        @(Get-UpgradeNewMemoryChange $silent -Scenario memory) | Should -Be @('guidance: the task that names the fixture app, the alias and the fact sent no request')
        $another = [pscustomobject]@{ Sentences = 1; Moved = 2; Failed = $false }
        @(Get-UpgradeNewMemoryChange ([pscustomobject]@{ Conversion = $another; Restarted = $log; Customizations = $screen; Guidance = $guidance; Replayed = $true; ReplayRequests = 0 }) -Scenario memory) |
            Should -Be @('conversion: the activity log holds 2 entries of a conversion, not 1')
    }

    It 'finds the last field of a label, below cards whose fields have the same label' {
        $field = { param($Text, $Top) "<node class=""android.widget.EditText"" text=""$Text"" focused=""false"" bounds=""[0,$Top][100,$($Top + 100)]""><node text=""What it means"" bounds=""[0,$Top][9,$($Top + 9)]"" /></node>" }
        $page = '<hierarchy>' + (& $field 'contact Upgrade Mom' 100) + (& $field '' 400) + '</hierarchy>'
        (Find-UpgradeField $page 'What it means').Y | Should -Be 150
        (Find-UpgradeField $page 'What it means' -Last).Y | Should -Be 450
    }

    It 'finds the focused field also when its label has scrolled out of the screen' {
        $page = '<hierarchy><node class="android.widget.EditText" text="Upgrade Mom" focused="false" bounds="[0,0][100,100]"><node text="Name" bounds="[0,0][9,9]" /></node>' +
            '<node class="android.widget.EditText" text="a long fact" focused="true" bounds="[42,69][1038,1517]" /></hierarchy>'
        $field = Find-UpgradeFocusedField $page
        $field.Text | Should -BeExactly 'a long fact'
        $field.Y | Should -Be 793
        Find-UpgradeFocusedField $page.Replace('focused="true"', 'focused="false"') | Should -BeNullOrEmpty
        Find-UpgradeFocusedField 'not xml' | Should -BeNullOrEmpty
    }

    It 'scrolls a page inside its largest scrollable part, never where a soft keyboard covers the screen' {
        $page = '<hierarchy><node class="android.view.View" scrollable="false" bounds="[0,0][1080,2400]">' +
            '<node class="android.widget.HorizontalScrollView" scrollable="true" bounds="[0,132][1080,300]" />' +
            '<node class="android.widget.ScrollView" scrollable="true" bounds="[0,132][1080,1517]" /></node></hierarchy>'
        Get-UpgradeScrollSwipe $page | Should -Be @('540', '1240', '540', '409')
        Get-UpgradeScrollSwipe $page.Replace('scrollable="true"', 'scrollable="false"') | Should -BeNullOrEmpty
        Get-UpgradeScrollSwipe 'not xml' | Should -BeNullOrEmpty
    }

    It 'reads the activity in front from Android''s window list, which reading the screen would take from Kestrel''s agent' {
        $views = '  mCurrentFocus=Window{51d0e2a u0 dev.kestrel.testapp/dev.kestrel.testapp.ViewsEntry}'
        Get-UpgradeFocusedActivity @('  mFocusedApp=ActivityRecord{1 u0 dev.kestrel/.Other t9}', $views) | Should -BeExactly 'dev.kestrel.testapp/dev.kestrel.testapp.ViewsEntry'
        Get-UpgradeFocusedActivity @('  mCurrentFocus=Window{77 u0 Kestrel question}') | Should -BeExactly 'Kestrel question'
        Get-UpgradeFocusedActivity @('  mCurrentFocus=null') | Should -BeNullOrEmpty
        Test-UpgradeViewsInFront @('  mFocusedApp=ActivityRecord{1 u0 dev.kestrel/.Other t9}', $views) | Should -BeTrue
        Test-UpgradeViewsInFront @('  mCurrentFocus=Window{77 u0 dev.kestrel.testapp/dev.kestrel.testapp.FixturesActivity}') | Should -BeFalse
        Test-UpgradeViewsInFront @('  mCurrentFocus=Window{78 u0 dev.kestrel.testapp/dev.kestrel.testapp.ViewsActivity}') | Should -BeFalse
        Test-UpgradeViewsInFront @('  mCurrentFocus=null') | Should -BeFalse
    }

    It 'sees the old release''s question card by its window in Android''s window list' {
        $card = @('  Window #7 Window{4a8c2f1 u0 Kestrel question}:', '    mOwnerUid=10190 showForAllUsers=false package=dev.kestrel appop=NONE', '    mHasSurface=true')
        $fixture = @('  Window #6 Window{51d0e2a u0 dev.kestrel.testapp/dev.kestrel.testapp.ViewsActivity}:', '    mHasSurface=true')
        Test-UpgradeQuestionCard ($fixture + $card) | Should -BeTrue
        Test-UpgradeQuestionCard $fixture | Should -BeFalse
        Test-UpgradeQuestionCard ($fixture + @('  Window #8 Window{77 u0 Kestrel question bar}:')) | Should -BeFalse
    }

    It 'runs the waits'' scriptblocks with the caller''s variables, also those named as a wait''s own' {
        $value = 'the caller''s value'
        $last = 'the caller''s last'
        $deadline = 'the caller''s deadline'
        $seen = [System.Collections.Generic.List[object]]::new()
        Wait-UpgradeValue { $seen.Add($deadline); 'read' } { param($now) $seen.Add($value); $now -ceq 'read' } 5 | Should -Be 'read'
        $place = Wait-UpgradeStablePlace { $seen.Add($last); [pscustomobject]@{ X = 1; Y = 2 } } 5 -PauseMilliseconds 1
        $place.Y | Should -Be 2
        @($seen) | Should -Be @('the caller''s deadline', 'the caller''s value', 'the caller''s last', 'the caller''s last')
    }

    It 'gives up a wait at its time limit with the last value read, and a place that never held still with none' {
        $reads = [System.Collections.Generic.List[int]]::new()
        Wait-UpgradeValue { $reads.Add(1); $reads.Count } { param($now) $now -gt 5 } 0 | Should -Be 1
        $moving = [System.Collections.Generic.List[int]]::new()
        Wait-UpgradeStablePlace { $moving.Add(1); [pscustomobject]@{ X = $moving.Count; Y = 0 } } 0 -PauseMilliseconds 1 | Should -BeNullOrEmpty
    }
}

Describe 'The customizations of the update from 1.2.x' {
    BeforeAll {
        # A node of a 'uiautomator dump' with the text $Text.
        function New-TextNode([string]$Text) { '<node text="' + [System.Security.SecurityElement]::Escape($Text) + '" bounds="[0,0][9,9]" />' }
        $folder = New-TextNode 'Kestrel has no folder yet.'
        $entries = @(Get-UpgradeMemoryFileEntries)
        $memory = "<hierarchy>$folder$(($entries | ForEach-Object { New-TextNode $_.Shown }) -join '')</hierarchy>"
        $instructions = "<hierarchy>$folder$(New-TextNode 'instructions/apps/dev.kestrel.testapp.instructions.md')</hierarchy>"
        $skills = "<hierarchy>$folder$(New-TextNode 'upgrade-views')</hierarchy>"
    }

    It 'types the memory file''s alias and a long fact with an = on one line each, which the Memory tab shows in their written form' {
        $entries.Count | Should -Be 2
        $alias, $fact = $entries
        $alias.Typed | Should -BeExactly 'mom -> contact Upgrade Mom'
        $alias.Shown | Should -BeExactly "mom $([char]0x2192) contact Upgrade Mom"
        $fact.Typed | Should -BeExactly $fact.Shown
        $fact.Shown | Should -Match '^upgrade note = "upgradefactstart colour = blue, .+ upgradefactend"$'
        $fact.Shown.Length | Should -BeGreaterThan 500
        $fact.Shown.Length | Should -BeLessOrEqual 1000
        foreach ($line in Get-UpgradeMemoryFileLines) { { ConvertTo-DeviceInputText $line } | Should -Not -Throw }
        @(Get-UpgradeMemoryFileLines) | Should -Be @("- $($alias.Typed)", "- $($fact.Typed)")
        $marks = Get-UpgradeGuidanceMarks "$UpgradeTestAliasKey = Upgrade Mom`n$($fact.Shown)"
        $marks.Alias | Should -BeTrue
        $marks.Fact | Should -BeTrue
    }

    It 'reads the Customizations screen''s memory file entries, app instructions, routine and the folder line with no folder' {
        $read = Get-UpgradeCustomizations -Scenario customizations -Memory @($memory) -Instructions @($instructions) -Skills @($skills)
        foreach ($name in 'Facts', 'AppInstructions', 'Routine', 'NoFolder') { $read.$name | Should -BeTrue -Because $name }
        foreach ($entry in $entries) {
            (Get-UpgradeCustomizations -Scenario customizations -Memory @($memory.Replace((New-TextNode $entry.Shown), '')) -Instructions @($instructions) -Skills @($skills)).Facts | Should -BeFalse
        }
        (Get-UpgradeCustomizations -Scenario memory -Memory @($memory) -Instructions @($instructions) -Skills @($skills)).Facts | Should -BeFalse
    }

    It 'finds the Review tab by its count, and the route suggestion of the fixture app with the route line that both runs proposed' {
        $tab = "<hierarchy>$(New-TextNode 'Memory')$(New-TextNode 'Review (2)')</hierarchy>"
        Find-UpgradeReviewTab $tab | Should -BeExactly 'Review (2)'
        Find-UpgradeReviewTab "<hierarchy>$(New-TextNode 'Review')$(New-TextNode 'Review (x)')</hierarchy>" | Should -BeNullOrEmpty
        Find-UpgradeReviewTab 'not xml' | Should -BeNullOrEmpty

        $route = Get-UpgradeRoute 'Remember me'
        $question = "Should I add this line under ""Routes"" in Kestrel fixtures's instructions? - $route"
        Test-UpgradeRouteSuggestion "<hierarchy>$(New-TextNode $question)$(New-TextNode 'Accept')</hierarchy>" | Should -BeTrue
        Test-UpgradeRouteSuggestion "<hierarchy>$(New-TextNode "$question (version 1.0, en-US)")</hierarchy>" | Should -BeTrue
        Test-UpgradeRouteSuggestion "<hierarchy>$(New-TextNode "$question $([char]0x2192) back")</hierarchy>" | Should -BeFalse
        Test-UpgradeRouteSuggestion "<hierarchy>$(New-TextNode $question.Replace($route, (Get-UpgradeRoute 'Remember me' -Waiting)))</hierarchy>" | Should -BeFalse
        Test-UpgradeRouteSuggestion "<hierarchy>$(New-TextNode 'Should I save this as a skill?')</hierarchy>" | Should -BeFalse
        Test-UpgradeRouteSuggestion 'not xml' | Should -BeFalse
    }

    It 'names everything that the old release does not show of the customizations that the test made, and another recording' {
        $screen = [pscustomobject]@{ Facts = $true; AppInstructions = $true; Routine = $true; NoFolder = $true }
        $made = [pscustomobject]@{ Customizations = $screen; RecordedSteps = @('open_app', 'tap') }
        @(Get-UpgradeOldCustomizationsChange $made).Count | Should -Be 0
        $missing = [pscustomobject]@{
            Customizations = [pscustomobject]@{ Facts = $false; AppInstructions = $false; Routine = $true; NoFolder = $false }
            RecordedSteps = @('open_app')
        }
        @(Get-UpgradeOldCustomizationsChange $missing) | Should -Be @(
            'customizations: the old release''s Memory tab does not show the memory file''s entries that the test saved'
            'customizations: the old release''s Instructions tab does not show the fixture app''s instructions file of the accepted route'
            'customizations: the old release''s folder line does not say that Kestrel has no folder'
            'routine: the old release recorded its steps as open_app, not open_app, tap')
    }

    It 'names everything that the new release shows wrong of the customizations, a conversion among them' {
        $none = [pscustomobject]@{ Sentences = 0; Moved = 0; Failed = $false }
        $screen = [pscustomobject]@{ Facts = $true; AppInstructions = $true; Routine = $true; NoFolder = $true }
        $guidance = [pscustomobject]@{ Routes = $true; Alias = $true; Fact = $true }
        $kept = [pscustomobject]@{ Conversion = $none; Restarted = $none; Customizations = $screen; Guidance = $guidance; Replayed = $true; ReplayRequests = 0 }
        @(Get-UpgradeNewMemoryChange $kept -Scenario customizations).Count | Should -Be 0

        $moved = [pscustomobject]@{ Sentences = 0; Moved = 1; Failed = $true }
        $lost = [pscustomobject]@{
            Conversion = $moved; Restarted = $moved; Guidance = $guidance; Replayed = $true; ReplayRequests = 0
            Customizations = [pscustomobject]@{ Facts = $false; AppInstructions = $true; Routine = $true; NoFolder = $true }
        }
        @(Get-UpgradeNewMemoryChange $lost -Scenario customizations) | Should -Be @(
            'conversion: the activity log holds 1 entries of a conversion, not 0'
            'conversion: the activity log says that a part of the memory did not move'
            'conversion: after a second start the activity log holds 1 entries of a conversion, not 0'
            'customizations: the Memory tab does not show the memory file''s entries that the test saved')
    }
}
