# The pure parts of scripts\upgrade-test.ps1, the upgrade test of a release (docs\release-checklist.md; plan R2): the
# disposable AVD's name and ports, the stub model server's answers, an APK's version and signer, and the comparison of
# the data before and after the update. Dot-source scripts\lib\Kestrel.ps1 first.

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
