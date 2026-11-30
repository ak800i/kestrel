# The parts of scripts\upgrade-test.ps1, the upgrade test of a release (docs\release-checklist.md, step 14; plan R2), that
# need no device: the disposable AVD's name and files, the stub model server and its record, an APK's version and
# signer, what the screens show, among them the add flow's pages and fields, and the comparison of the data before and after the update. Dot-source
# scripts\lib\Kestrel.ps1 first.

# The AVD that the test makes from kestrel-api37's system image and deletes afterwards. Release-signed APKs go only
# there, never onto kestrel-api37, whose debug build holds the owner's data.
$UpgradeTestAvd = 'kestrel-release-test'

# The key of the test's profile, which is no secret, and the one model that the stub model server lists.
$UpgradeTestKey = 'kestrel-upgrade-test-key'
$UpgradeTestModel = 'kestrel-upgrade-model'

# The SHA-256 digest of the certificate of Kestrel's release key, which .github\workflows\release.yml checks too.
$ReleaseCertificateDigest = 'ad26dda70846e874d1624783c7983b09f209301c00aa92c157d46571c16003f5'

# Whether an emulator console's answer to 'avd name' names exactly the test's AVD.
function Test-UpgradeTestAvdAnswer($Answer) { (ConvertFrom-AvdNameAnswer $Answer) -ceq $UpgradeTestAvd }

# The files of the test's AVD that exist in the AVDs' folder $AvdHome: its folder and the .ini file that names it, which
# 'avdmanager delete avd' both removes. The test starts only when neither exists, and fails when one is left at its end.
function Get-UpgradeTestAvdLeft([string]$AvdHome) {
    foreach ($name in "$UpgradeTestAvd.avd", "$UpgradeTestAvd.ini") {
        $path = Join-Path $AvdHome $name
        if (Test-Path -LiteralPath $path) { $path }
    }
}

# The stub's answer to one request, from its request line and headers: the model list for GET /v1/models, and 404 for
# anything else. Authorized says whether the request carried the test key as a bearer token.
function Get-UpgradeStubAnswer([string[]]$Head) {
    $path = if ($Head.Count -gt 0 -and $Head[0] -match '^GET (\S+) HTTP/1\.[01]$') { $Matches[1] } else { $null }
    $authorized = $false
    foreach ($line in $Head) {
        if ($line -match '^Authorization:\s*Bearer\s+(\S+)\s*$' -and $Matches[1] -ceq $UpgradeTestKey) { $authorized = $true }
    }
    if ($path -eq '/v1/models') {
        $body = '{"object":"list","data":[{"id":"' + $UpgradeTestModel + '","object":"model"}]}'
        return [pscustomobject]@{ Status = '200 OK'; Body = $body; Path = $path; Authorized = $authorized }
    }
    [pscustomobject]@{ Status = '404 Not Found'; Body = '{"error":"not found"}'; Path = $path; Authorized = $authorized }
}

# Serves one connection of the stub model server: reads the request's line and headers, answers them as
# Get-UpgradeStubAnswer says, closes the connection, and returns the line that the stub records, 'request path=<path>
# authorized=<True|False>', with no header's value. A connection that sends no whole request head within
# $TimeoutMilliseconds, or ends before it, is recorded as 'request incomplete' and gets no answer, so that no client can
# hold the stub, and with it the end of the test, without a limit.
function Invoke-UpgradeStubClient([System.Net.Sockets.TcpClient]$Client, [int]$TimeoutMilliseconds = 5000) {
    try {
        $Client.ReceiveTimeout = $TimeoutMilliseconds
        $Client.SendTimeout = $TimeoutMilliseconds
        $stream = $Client.GetStream()
        $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::ASCII, $false, 1024, $true)
        $head = @()
        $complete = $false
        try {
            while ($null -ne ($line = $reader.ReadLine())) {
                if ($line -eq '') { $complete = $true; break }
                $head += $line
            }
        } catch [System.IO.IOException] {
            $complete = $false
        }
        if (-not $complete) { return 'request incomplete' }
        $answer = Get-UpgradeStubAnswer $head
        $body = [System.Text.Encoding]::UTF8.GetBytes($answer.Body)
        $header = [System.Text.Encoding]::ASCII.GetBytes("HTTP/1.1 $($answer.Status)`r`nContent-Type: application/json`r`nContent-Length: $($body.Length)`r`nConnection: close`r`n`r`n")
        try {
            $stream.Write($header, 0, $header.Length)
            $stream.Write($body, 0, $body.Length)
            $stream.Flush()
        } catch [System.IO.IOException] {
            # The client left before the answer; its request still reached the stub.
            Write-Verbose 'The client closed the connection before the answer.'
        }
        "request path=$($answer.Path) authorized=$($answer.Authorized)"
    } finally {
        $Client.Close()
    }
}

# The stub's record so far, from its lines: Total, the number of connections, whole requests or not, and Authorized, the
# number of requests for the model list that carried the test key.
function Measure-UpgradeStubRequest([string[]]$Lines) {
    $requests = @($Lines | Where-Object { "$_" -match '^request ' })
    [pscustomobject]@{
        Total = $requests.Count
        Authorized = @($requests | Where-Object { "$_" -ceq 'request path=/v1/models authorized=True' }).Count
    }
}

# A message for each thing that the stub's records (Measure-UpgradeStubRequest) show wrong about the update: $Before was
# taken before the update, $Read after the new release's data was read, and $Refresh after the profile's refresh of its
# models. The network log's entry must be the old release's, so the new release must not reach the stub before its log
# is read; and the refresh must carry the profile's key, which shows that the credential and its Keystore key survived.
function Get-UpgradeRequestChange($Before, $Read, $Refresh) {
    if ($Read.Total -ne $Before.Total) {
        "network log: the new release reached the stub before its log was read (connections: $($Read.Total - $Before.Total)), so the entry may be its own"
    }
    if ($Refresh.Authorized -le $Read.Authorized) { 'key: the refresh after the update did not carry the profile''s key' }
}

# Test mode as the home page in a 'uiautomator dump' shows it: 'on', 'off', or 'unknown' when it shows neither.
function Get-UpgradeTestMode([string]$Dump) {
    if (Get-UiNodeCentre -Dump $Dump -Text 'Test mode is on') { 'on' }
    elseif (Get-UiNodeCentre -Dump $Dump -Text 'Test mode is off') { 'off' }
    else { 'unknown' }
}

# The state of the switch that $Name names in a 'uiautomator dump': 'on' or 'off' from the checked state of the innermost
# checkable node that is, or holds, a node whose text or content description is $Name, or 'unknown' when there is none
# or the dump is not XML. Compose shows the Safety page's test mode as a checkable row that holds the text 'Test mode'
# (a toggleable Row in SafetyPage.kt), and the add flow's 'Make default' as a checkable node that holds a node with that
# content description (SwitchRow in ProvidersPage.kt), in v1.0.0 and in 1.1.0.
function Get-UpgradeSwitchState([string]$Dump, [string]$Name) {
    $xml = New-Object System.Xml.XmlDocument
    try { $xml.LoadXml($Dump) } catch { return 'unknown' }
    $named = "(@text='$Name' or @content-desc='$Name')"
    $switches = @($xml.SelectNodes("//node[@checkable='true' and ($named or .//node[$named])]"))
    if (-not $switches.Count) { return 'unknown' }
    if ($switches[-1].GetAttribute('checked') -eq 'true') { 'on' } else { 'off' }
}

# Runs one step of the test's cleanup, such as the AVD's deletion: what the step returns is passed on, and its error is
# added to $Failures in place of stopping, so that every later step still runs and the failures before it are kept.
function Invoke-CleanupStep([System.Collections.Generic.List[string]]$Failures, [string]$Name, [scriptblock]$Step) {
    try { & $Step } catch { $Failures.Add("The cleanup step '$Name' failed: $($_.Exception.Message)") }
}

# The package, the version code and the version name from the first line of 'aapt2 dump badging'.
function ConvertFrom-Badging([string]$Line) {
    if ($Line -notmatch "^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'") {
        return [pscustomobject]@{ Package = $null; VersionCode = 0; VersionName = $null }
    }
    [pscustomobject]@{ Package = $Matches[1]; VersionCode = [int]$Matches[2]; VersionName = $Matches[3] }
}

# Whether 'apksigner verify --print-certs' names exactly one signer, Kestrel's release key.
function Test-ReleaseSigner([string[]]$Certificates) {
    $signers = @($Certificates | Where-Object { $_ -match '^Signer #\d+ certificate DN:' }).Count
    $signers -eq 1 -and @($Certificates) -contains "Signer #1 certificate SHA-256 digest: $ReleaseCertificateDigest"
}

# The line of the Providers page that names the test profile's two models. The page shows it as one line of the
# profile's summary, a text of several lines, so the script finds it with Test-UiTextLine.
function Get-UpgradeModelsText { "Lightweight: $UpgradeTestModel. Versatile: $UpgradeTestModel." }

# The test profile's title on the Providers page: its name, which is the provider's label, and the default mark, as
# ProvidersPage writes the title of the default profile in v1.0.0 and in 1.1.0.
function Get-UpgradeProfileTitle { 'vLLM (default)' }

# The texts of the add flow's pages for the test profile, as AddProfile in ProvidersPage.kt shows them in v1.0.0 and in
# 1.1.0: the search field of the provider list (ChooseProvider), the question of the sign-in method page (ChooseMethod),
# whose one card for vLLM is 'Server address', and the labels of the two fields of the address form (EnterAndCheck).
# The text 'Server address' alone tells no page: it is the method card's text, and on the form both the heading above
# the address field and that field's label.
$UpgradeTestSearchLabel = 'Search providers'
$UpgradeTestMethodQuestion = 'How do you want to sign in to vLLM?'
$UpgradeTestMethodCard = 'Server address'
$UpgradeTestAddressLabel = 'Server address'
$UpgradeTestKeyLabel = 'Key (optional)'

# The editable field of a 'uiautomator dump' that $Label names: a node of the class android.widget.EditText, as which
# uiautomator shows Compose's OutlinedTextField, whose own hint is $Label or that holds a node whose whole text is $Label,
# its label. A text outside such a node, as a heading or a card, names no field. Returns the field's centre (X and Y),
# whether it has the focus (Focused) and the text that it holds (Text); $null when no field has that label, or when the
# dump is not XML. A dump can hold the owner's notifications, so this only searches it and never prints it.
function Find-UpgradeField([string]$Dump, [string]$Label) {
    $xml = New-Object System.Xml.XmlDocument
    try { $xml.LoadXml($Dump) } catch { return $null }
    foreach ($field in @($xml.SelectNodes("//node[@class='android.widget.EditText']"))) {
        $labelled = $field.GetAttribute('hint') -ceq $Label -or
            @($field.SelectNodes('.//node') | Where-Object { $_.GetAttribute('text') -ceq $Label }).Count -gt 0
        if ($labelled -and $field.GetAttribute('bounds') -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
            return [pscustomobject]@{
                X = [int][math]::Floor(([int]$Matches[1] + [int]$Matches[3]) / 2)
                Y = [int][math]::Floor(([int]$Matches[2] + [int]$Matches[4]) / 2)
                Focused = $field.GetAttribute('focused') -eq 'true'
                Text = $field.GetAttribute('text')
            }
        }
    }
    $null
}

# The page of the add flow that a 'uiautomator dump' shows: 'form', the address form, by its two fields; 'method', the
# sign-in method page, by its question and its card 'Server address'; 'provider', the provider list, by its search
# field; or 'unknown'.
function Get-UpgradeAddPage([string]$Dump) {
    if ((Find-UpgradeField $Dump $UpgradeTestAddressLabel) -and (Find-UpgradeField $Dump $UpgradeTestKeyLabel)) { 'form' }
    elseif ((Find-UiNode -Dump $Dump -Text $UpgradeTestMethodQuestion) -and (Find-UiNode -Dump $Dump -Text $UpgradeTestMethodCard)) { 'method' }
    elseif (Find-UpgradeField $Dump $UpgradeTestSearchLabel) { 'provider' }
    else { 'unknown' }
}

# What a stop says that the add flow's page $Page (Get-UpgradeAddPage) did not show.
function Get-UpgradeAddPageName([string]$Page) {
    switch ($Page) {
        'form' { "the address form with the fields '$UpgradeTestAddressLabel' and '$UpgradeTestKeyLabel'" }
        'method' { "'$UpgradeTestMethodQuestion'" }
        'provider' { "the provider list with the field '$UpgradeTestSearchLabel'" }
        default { "the page '$Page'" }
    }
}

# Whether a node of a 'uiautomator dump' has a text with a line that is exactly $Line, because Get-UiNodeCentre matches
# only a node's whole text. $false when the dump is not XML. A dump can hold the owner's notifications, so this only
# searches it and never prints it.
function Test-UiTextLine([string]$Dump, [string]$Line) {
    $xml = New-Object System.Xml.XmlDocument
    try { $xml.LoadXml($Dump) } catch { return $false }
    foreach ($node in @($xml.SelectNodes('//node'))) {
        if (($node.GetAttribute('text') -split '\r?\n') -ccontains $Line) { return $true }
    }
    $false
}

# A message for each piece of the test's data that the old release did not show, or that the new one shows otherwise:
# TestMode ('on', 'off' or 'unknown'), and whether the Providers page shows the profile, its default mark and its models,
# and the network log the profile's check.
function Get-UpgradeDataChange($Before, $After) {
    if ($Before.TestMode -eq 'unknown') { 'test mode: unknown before the update' }
    elseif ($After.TestMode -ne $Before.TestMode) { "test mode: $($Before.TestMode) before the update, $($After.TestMode) after it" }
    foreach ($name in 'Profile', 'Default', 'Models', 'Request') {
        $label = $name.ToLowerInvariant()
        if (-not $Before.$name) { "${label}: not made before the update" }
        elseif (-not $After.$name) { "${label}: shown before the update, not after it" }
    }
}
