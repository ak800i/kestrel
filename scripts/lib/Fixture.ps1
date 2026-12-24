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

function ConvertTo-FixtureText([string]$Value, $Templates, [string]$Marker, $Counts, [string]$RingDay) {
    if (-not $Value) { return '' }
    $datedEditor = ($Templates -ccontains '{editdate}' -or $Templates -ccontains '{editspoken}' -or $Templates -ccontains '{alert}') -and $Value -cmatch ', \d{4}$'
    if ($Templates -ccontains '{calendar}' -or $Templates -ccontains '{month}' -or $datedEditor) {
        $calendar = $Templates -ccontains '{calendar}'
        $formats = if ($Templates -ccontains '{editdate}' -or $Templates -ccontains '{alert}') { @('ddd, MMM d, yyyy','ddd, d MMM, yyyy') }
        elseif ($calendar -or $datedEditor) { @('dddd, MMMM d, yyyy','dddd, d MMMM, yyyy') } else { @('MMMM yyyy') }
        $inputValue = if ($calendar -or $datedEditor) { $Value } else { ($Value -split ', ')[0] }
        foreach ($format in $formats) {
            $date = [datetime]::MinValue
            if ([datetime]::TryParseExact($inputValue, $format, [Globalization.CultureInfo]::InvariantCulture, 'None', [ref]$date)) {
                $Counts.Replaced++
                return $date.AddYears(28).ToString($format, [Globalization.CultureInfo]::InvariantCulture)
            }
        }
        throw 'Invalid calendar text for fixture rule.'
    }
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
        hour = '(?:[01]\d|2[0-3]), (?:hour|Hour)'
        minute = '[0-5]\d, (?:minute|Minute)'
        number = '[0-5]\d'
        editdate = '(?i:(?:(?:Today|Tomorrow)[\s\p{Cf}\p{P}]+)?(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun),\s+(?:\d{1,2}\s+[A-Z]{3}|[A-Z]{3}\s+\d{1,2})\)?)'
        editspoken = '(?i:(?:(?:Today|Tomorrow)[\s\p{Cf}\p{P}]+)?(?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day,\s+(?:\d{1,2}\s+[A-Z]{3,9}|[A-Z]{3,9}\s+\d{1,2})\)?)'
    }
    $examples = @{ time = '08:00'; days = 'Wed'; date = '2030-01-01'; label = 'Example'; marker = $Marker }
    $examples.spoken = '8 '
    $examples.alert = 'Mon, 3 Feb'
    $examples.ring = if ($RingDay -eq 'today' -or $Value -cmatch '(?:^|, )Today, ') { 'Today, 3 February' } else { 'Tomorrow, 3 February' }
    if ($Marker -and $Value.StartsWith("$Marker, ", [StringComparison]::Ordinal) -and $Value.Contains('Every Monday, Every Friday')) {
        $patterns.ring = 'Every Monday, Every Friday'
        $examples.ring = 'Every Monday, Every Friday'
    }
    if ($Value -cmatch '(?:^|, )((?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day, (?:\d{1,2} [A-Z][a-z]{2,8}|[A-Z][a-z]{2,8} \d{1,2}), \d{4})(?=[,\s]|$)') {
        $fullDate = $Matches[1]
        $patterns.ring = [regex]::Escape($fullDate)
        $examples.ring = ConvertTo-FixtureText $fullDate @('{calendar}') '' ([pscustomobject]@{ Replaced = 0 })
    }
    $examples.hour = '08, hour'
    $examples.minute = '00, minute'
    $examples.number = '00'
    $examples.editdate = 'Mon, 3 Feb'
    $examples.editspoken = 'Monday, 3 February'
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

function Test-RecordedAlarm($Card, [string]$Marker, [switch]$Review) {
    if ($Marker -cnotmatch '\AK[0-9a-f]{7}[A-Za-z0-9_-]{0,17}\z') { return $false }
    $app = $ClockCardId.Split(':')[0]
    if ($Review) {
        return $Card.GetAttribute('package') -ceq $app -and $Card.SelectNodes(".//node[@package='$app' and @text='$Marker']").Count -eq 1
    }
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
    if ($id -ceq $ClockCardId) {
        $approved = @($Rules.alarmLabels | Where-Object { Test-RecordedAlarm $Source $_ })
        if ($approved.Count -ne 1) {
            $node.SetAttribute('resource-id', $rule.id)
            return
        }
        $Marker = $approved[0]
    }
    $opaque = $rule.opaque -or ($rule.onlyTitle -and (-not $Marker -or $Source.SelectNodes('node').Count -ne 1 -or
        $Source.SelectSingleNode('node').GetAttribute('text') -cne $rule.onlyTitle))
    if ($opaque) {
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
        if ($known -and -not (($name -eq 'content-desc' -and $rule.dropDescription) -or ($name -eq 'text' -and $rule.dropText) -or $rule.hollow)) {
            $templates = if ($name -eq 'text') { $rule.text } else { $rule.description }
            try {
                $value = ConvertTo-FixtureText $value $templates $Marker $Counts $Rules.ringDay
            } catch {
                $Counts.Rejected = "rule=$($rule.id) attribute=$name"
                throw
            }
        } else {
            if ($value) { $Counts.Emptied++ }
            $value = ''
        }
        $node.SetAttribute($name, $value)
    }
    # A hollow node keeps its own structure, but none of its children, which may be another app's (a notification's layout).
    if ($rule.hollow) { return }
    foreach ($child in $Source.SelectNodes('*')) { Add-FixtureNode $child $node $Rules $Marker $Counts }
}

function ConvertTo-Fixture([string]$Path, [string]$Marker, [string]$Allowlist, [string]$Out, [xml]$Tree, [string]$RingDay, [ref]$Review, [string[]]$OtherLabels = @()) {
    # .NET takes neither the current location nor, on Linux, Windows' separator, so every path goes through PowerShell first.
    $Allowlist, $Path, $Out = foreach ($name in $Allowlist, $Path, $Out) { if ($name) { $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($name) } else { $name } }
    $rules = [IO.File]::ReadAllText($Allowlist) | ConvertFrom-Json
    $rules | Add-Member -NotePropertyName ringDay -NotePropertyValue $RingDay
    foreach ($label in $OtherLabels) {
        if ($Marker.Length -lt 8 -or -not $label.StartsWith($Marker.Substring(0,8), [StringComparison]::Ordinal)) { throw 'Unrelated recording label.' }
    }
    $rules | Add-Member -NotePropertyName alarmLabels -NotePropertyValue @(@($Marker) + $OtherLabels | Select-Object -Unique)
    $counts = [pscustomobject]@{ Kept = 0; Replaced = 0; Emptied = 0; Rejected = 'unknown node' }
    try {
        $source = if ($Tree) { $Tree } else { [xml][IO.File]::ReadAllText($Path) }
        if ($source.DocumentElement.Name -cne 'hierarchy') { throw 'Missing hierarchy.' }
        $clean = [xml]'<hierarchy/>'
        foreach ($node in $source.DocumentElement.SelectNodes('*')) {
            Add-FixtureNode $node $clean.DocumentElement $rules $Marker $counts
        }
    } catch {
        if ($Review) { $Review.Value = $counts.Rejected }
        # The reason holds only the allowlist's own words: a rule's id and an attribute's name, or 'unknown node'.
        throw "The recording does not match a fixture rule: $($counts.Rejected)."
    }
    [IO.File]::WriteAllText($Out, $clean.OuterXml + "`n")
    $counts
}
