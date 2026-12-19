function Get-RawRoot([string]$Folder) {
    $sessions = Join-Path $HOME '.copilot/session-state'
    $relative = $Folder.Substring([Math]::Min($Folder.Length, $sessions.Length))
    if (-not $Folder.StartsWith($sessions, [StringComparison]::OrdinalIgnoreCase) -or
        $relative -notmatch '^[\\/][a-f0-9-]{36}[\\/]files[\\/]a71-raw[\\/][a-z0-9_-]+$') {
        throw 'Use a private raw folder under the session''s files\a71-raw.'
    }
    [IO.Path]::GetDirectoryName($Folder)
}

function Assert-RawFolder([string]$Folder) {
    $root = Get-RawRoot $Folder
    if ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($Folder)) -ne $root) { throw 'Invalid private raw folder.' }
    for ($dir = [IO.DirectoryInfo]::new($Folder); $dir; $dir = $dir.Parent) {
        if ($dir.Exists -and ($dir.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'No links in a private raw folder.' }
    }
}

function Remove-RawFolder([string]$Folder) {
    Assert-RawFolder $Folder
    if ([IO.Directory]::Exists($Folder)) { [IO.Directory]::Delete($Folder, $true) }
}

# The A71 lock excludes other recording runs. A previous supervisor may itself have been killed.
function Initialize-RawFolder([string]$Folder) {
    Assert-RawFolder $Folder
    $root = Get-RawRoot $Folder
    $null = [IO.Directory]::CreateDirectory($root)
    $abandoned = @([IO.Directory]::GetDirectories($root))
    foreach ($path in $abandoned) { Remove-RawFolder $path }
    Write-Host "Removed $($abandoned.Count) abandoned recording folders."
    $null = [IO.Directory]::CreateDirectory($Folder)
    if ($env:OS -eq 'Windows_NT') {
        $user = [Security.Principal.WindowsIdentity]::GetCurrent().User
        $acl = [Security.AccessControl.DirectorySecurity]::new()
        $acl.SetAccessRuleProtection($true, $false)
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($user, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow'))
        Set-Acl -LiteralPath $Folder -AclObject $acl -ErrorAction Stop
    } else {
        & chmod 700 -- $Folder
        if ($LASTEXITCODE -ne 0) { throw 'Cannot restrict the recording folder.' }
    }
}

function Invoke-RawRecording([string]$Folder, [scriptblock]$Record) {
    Assert-RawFolder $Folder
    try {
        Initialize-RawFolder $Folder
        $activeRawFolder = $Folder
        & $Record $activeRawFolder
    } finally { Remove-RawFolder $Folder }
}

function ConvertTo-FixtureText([string]$Value, $Templates, [string]$Marker, $Counts) {
    if (-not $Value) { return '' }
    if ($Value -ceq $Marker -and $Templates -ccontains '{marker}') {
        $Counts.Kept++
        return $Marker
    }
    $patterns = @{
        time = '(?:[01]?[0-9]|2[0-3]):[0-5][0-9]'
        days = '(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)(?: (?:Mon|Tue|Wed|Thu|Fri|Sat|Sun))*'
        date = '[0-9]{4}-[0-9]{2}-[0-9]{2}'
        label = '.+'
        marker = [regex]::Escape($Marker)
        spoken = '(?:[01]?[0-9]|2[0-3])\s*(?:[0-5][0-9])?\s*'
        alert = '(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), (?:\d{1,2} [A-Z][a-z]{2}|[A-Z][a-z]{2} \d{1,2})'
        ring = '(?:Today|Tomorrow|(?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day), (?:\d{1,2} [A-Z][a-z]{2,8}|[A-Z][a-z]{2,8} \d{1,2})'
        separator = '[,\s.]*'
        enabled = '(?i:on)'
        disabled = '(?i:off)'
    }
    $examples = @{ time = '08:00'; days = 'Wed'; date = '2030-01-01'; label = 'Example'; marker = $Marker }
    $examples.spoken = '8 '
    $examples.alert = 'Mon, 3 Feb'
    $examples.ring = 'Tomorrow, 3 February'
    $examples.separator = ''
    $examples.enabled = 'On'
    $examples.disabled = 'Off'
    foreach ($template in $Templates) {
        $pattern = ''
        $example = ''
        foreach ($part in [regex]::Split($template, '(\{[a-z]+\})')) {
            if ($part -cmatch '^\{([a-z]+)\}$') {
                $key = $Matches[1]
                if (-not $patterns.ContainsKey($key)) { throw 'Unknown fixture rule.' }
                $pattern += $patterns[$key]
                $example += $examples[$key]
            } else {
                $pattern += [regex]::Escape($part)
                $example += $part
            }
        }
        if ([regex]::IsMatch($Value, "\A$pattern\z", 'None', [TimeSpan]::FromMilliseconds(100))) {
            if ($example -ceq $Value) { $Counts.Kept++ } else { $Counts.Replaced++ }
            return $example
        }
    }
    throw 'No fixture rule for this text.'
}

$ClockCardId = 'com.sec.android.app.clockpackage:id/alarm_list_cardView'

function Test-RecordedAlarm($Card, [string]$Marker) {
    if ($Marker -cnotmatch '\AK[0-9a-f]{7}[A-Za-z0-9_-]{0,12}\z') { return $false }
    $app = $ClockCardId.Split(':')[0]
    $labels = $Card.SelectNodes(".//node[@package='$app' and (@resource-id='$app`:id/alarm_list_alarm_name' or @resource-id='$app`:id/alarm_item_name' or @resource-id='$app`:id/alarm_name' or @resource-id='$app`:id/alarm_list_name')]")
    $Card.GetAttribute('package') -ceq $app -and $labels.Count -eq 1 -and $labels[0].GetAttribute('text') -ceq $Marker
}

function Add-FixtureNode($Source, $Parent, $Rules, [string]$Marker, $Counts) {
    if ($Source.Name -cne 'node') { throw 'No fixture rule for this element.' }
    $node = $Parent.OwnerDocument.CreateElement('node')
    $null = $Parent.AppendChild($node)
    $package = $Source.GetAttribute('package')
    $id = $Source.GetAttribute('resource-id')
    $class = $Source.GetAttribute('class')
    $ancestor = $Parent.GetAttribute('resource-id')
    $matchesForNode = @($Rules.nodes | Where-Object { $_.id -ceq $id -and $_.class -ceq $class -and $_.parent -ceq $ancestor })
    if ($matchesForNode.Count -ne 1) { throw 'No unique fixture rule for this node.' }
    $rule = $matchesForNode[0]
    $opaque = $rule.opaque -or ($rule.onlyTitle -and (-not $Marker -or $Source.SelectNodes('node').Count -ne 1 -or
        $Source.SelectSingleNode('node').GetAttribute('text') -cne $rule.onlyTitle))
    if (($id -ceq $ClockCardId -and -not (Test-RecordedAlarm $Source $Marker)) -or $opaque) {
        $node.SetAttribute('resource-id', $rule.id)
        return
    }
    $known = $Rules.packages -ccontains $package
    if ($known) { $node.SetAttribute('package', $package) }
    $node.SetAttribute('class', $rule.class)
    $node.SetAttribute('resource-id', $rule.id)
    foreach ($attribute in $Source.Attributes) {
        $name = $attribute.Name
        $value = $attribute.Value
        $pattern = if ($name -ceq 'index') { '[0-9]+' }
        elseif ($name -ceq 'bounds') { '(?:\[-?[0-9]+,-?[0-9]+\]){2}' }
        elseif ($name -cin 'checkable','checked','clickable','enabled','focusable','focused','scrollable','long-clickable','selected','password') { 'true|false' }
        else { continue }
        if ($value -cnotmatch "\A(?:$pattern)\z") { throw 'Invalid attribute for fixture rule.' }
        $node.SetAttribute($name, $value)
    }
    foreach ($name in 'text','content-desc') {
        if (-not $Source.HasAttribute($name)) { continue }
        $value = $Source.GetAttribute($name)
        if ($known) {
            $templates = if ($name -eq 'text') { $rule.text } else { $rule.description }
            $value = ConvertTo-FixtureText $value $templates $Marker $Counts
        } else {
            if ($value) { $Counts.Emptied++ }
            $value = ''
        }
        $node.SetAttribute($name, $value)
    }
    foreach ($child in $Source.SelectNodes('*')) { Add-FixtureNode $child $node $Rules $Marker $Counts }
}

function ConvertTo-Fixture([string]$Path, [string]$Marker, [string]$Allowlist, [string]$Out, [xml]$Tree) {
    $rules = [IO.File]::ReadAllText($Allowlist) | ConvertFrom-Json
    $counts = [pscustomobject]@{ Kept = 0; Replaced = 0; Emptied = 0 }
    try {
        $source = if ($Tree) { $Tree } else { [xml][IO.File]::ReadAllText($Path) }
        if ($source.DocumentElement.Name -cne 'hierarchy') { throw 'Missing hierarchy.' }
        $clean = [xml]'<hierarchy/>'
        foreach ($node in $source.DocumentElement.SelectNodes('*')) {
            Add-FixtureNode $node $clean.DocumentElement $rules $Marker $counts
        }
    } catch { throw 'The recording does not match a fixture rule.' }
    [IO.File]::WriteAllText($Out, $clean.OuterXml + "`n")
    $counts
}
