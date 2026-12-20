# The read-only helpers of Samsung Clock's recordings on the A71 (plan 9C, Task 7; decision 7): which node is the alarm
# list, a signature that says whether two windows of the list show the same cards, a swipe inside the list's bounds, the
# centre of the one node that a rule names, and a skeleton of a tree for its allowlist. None of them returns a value or a state
# of an alarm: the signature is a hash, and the skeleton names kinds of texts. Trees are uiautomator dumps.

. "$PSScriptRoot\Fixture.ps1"

# Samsung Clock's fixed words, which the skeleton names as they are: none of them says anything about an alarm. Every
# other text is a kind, because a time, a label, a ring day, a repetition, a switch's state and the next alarm are the
# owner's.
$ClockScreenWords = @(
    'Alarm', 'World clock', 'Stopwatch', 'Timer', 'Add alarm', 'More options', 'Double tap to edit.', 'Edit', 'Delete',
    'Select', 'Select all', 'All', 'Settings', 'Cancel', 'Save', 'S', 'M', 'T', 'W', 'F', ':', 'Hours', 'Minutes', 'Seconds',
    'Start', 'Add preset timer', 'Edit preset timers', 'Not selected', 'Preset timer', 'Double tap for next timer.'
)

# The alarm list: the largest node of $Package that scrolls or is a list (a RecyclerView or a ListView, which does not
# scroll while all its cards fit), or $null on a screen without one.
function Get-ClockListNode([xml]$Tree, [string]$Package) {
    $best = $null
    $bestArea = -1
    foreach ($node in $Tree.SelectNodes('//node')) {
        if ($node.GetAttribute('package') -cne $Package) { continue }
        if ($node.GetAttribute('scrollable') -cne 'true' -and $node.GetAttribute('class') -cnotin 'androidx.recyclerview.widget.RecyclerView', 'android.widget.ListView') { continue }
        $box = Get-ClockBounds $node
        $area = ($box[2] - $box[0]) * ($box[3] - $box[1])
        if ($area -gt $bestArea) { $best = $node; $bestArea = $area }
    }
    $best
}

# A node's bounds as left, top, right, bottom.
function Get-ClockBounds($Node) {
    if ($Node.GetAttribute('bounds') -notmatch '^\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]$') { throw 'A node without bounds.' }
    @([int]$Matches[1], [int]$Matches[2], [int]$Matches[3], [int]$Matches[4])
}

# The SHA-256 of every node under the list with its id, texts and bounds, so that two windows that show the same cards in
# the same places have the same signature; $null without a list.
function Get-ClockListSignature([xml]$Tree, [string]$Package) {
    $list = Get-ClockListNode $Tree $Package
    if (-not $list) { return $null }
    $parts = foreach ($node in $list.SelectNodes('.//node')) {
        '{0}|{1}|{2}|{3}|{4}' -f $node.GetAttribute('resource-id'), $node.GetAttribute('text'), $node.GetAttribute('content-desc'), $node.GetAttribute('checked'), $node.GetAttribute('bounds')
    }
    $bytes = [Text.Encoding]::UTF8.GetBytes(($parts -join "`n"))
    $sha = [Security.Cryptography.SHA256]::Create()
    try { -join ($sha.ComputeHash($bytes) | ForEach-Object { $_.ToString('x2') }) } finally { $sha.Dispose() }
}

# A slow swipe inside $List's bounds over half its height: 'down' brings the cards below into view, 'up' those above.
function Get-ClockSwipe($List, [ValidateSet('down', 'up')][string]$Direction) {
    $box = Get-ClockBounds $List
    $x = [int](($box[0] + $box[2]) / 2)
    $low = [int]($box[1] + ($box[3] - $box[1]) * 0.75)
    $high = [int]($box[1] + ($box[3] - $box[1]) * 0.25)
    if ($Direction -eq 'down') { "input swipe $x $low $x $high 600" } else { "input swipe $x $high $x $low 600" }
}

# The centre of the one node for which $Rule answers true, or $null when none or more than one does.
function Get-ClockNodeCentre([xml]$Tree, [scriptblock]$Rule) {
    $found = @($Tree.SelectNodes('//node') | Where-Object { & $Rule $_ })
    if ($found.Count -ne 1) { return $null }
    $box = Get-ClockBounds $found[0]
    @([int](($box[0] + $box[2]) / 2), [int](($box[1] + $box[3]) / 2))
}

# The kind of a text for the skeleton, part by part between ', ': one of Samsung Clock's fixed words as it is, else
# {time}, {next-alarm}, {repeat}+ (one or more repetitions), {ring} (the day on which it rings), {switch}, {days}, {date} or other(<length>).
function Get-ClockTextKind([string]$Value) {
    if (-not $Value) { return '' }
    $kinds = foreach ($part in $Value -split ', ') {
        $day = '(?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day'
        $short = '(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)'
        if ($part -cin $ClockScreenWords) { $part }
        elseif ($part -cmatch '^(?:[01]?[0-9]|2[0-3]):[0-5][0-9]$') { '{time}' }
        elseif ($part -cmatch '^(?:All alarms are off|Alarm in .+)$') { '{next-alarm}' }
        elseif ($part -cmatch "^(?:Every $day|Every day|Weekdays|Weekends|Once)$") { '{repeat}+' }
        elseif ($part -cmatch "^(?:Today|Tomorrow|$day)$") { '{ring}' }
        elseif ($part -cmatch '^(?:On|Off)$') { '{switch}' }
        elseif ($part -cmatch "^$short(?: $short)*$") { '{days}' }
        elseif ($part -cmatch "^(?:$short, )?\d{1,2} (?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)$") { '{date}' }
        else { "other($($part.Length))" }
    }
    # Repeated kinds count as one ({repeat}+), so that the skeleton does not say on how many days an alarm rings.
    $kept = [Collections.Generic.List[string]]::new()
    foreach ($kind in $kinds) { if ($kind -cne '{repeat}+' -or $kept.Count -eq 0 -or $kept[$kept.Count - 1] -cne '{repeat}+') { $kept.Add($kind) } }
    $kept -join ', '
}

# One line per kind of node: package, class, id, the parent's id and the kinds of its text and description, each kind
# once, in the order of the tree. The fixture's allowlist (scripts\lib\Fixture.ps1) is written from these lines.
function Get-ClockSkeleton([xml]$Tree, [string]$Marker) {
    $seen = [Collections.Generic.HashSet[string]]::new()
    foreach ($node in $Tree.SelectNodes('//node')) {
        $card = $node.SelectSingleNode("ancestor::node[@resource-id='$ClockCardId'][1]")
        if ($card -and -not (Test-RecordedAlarm $card $Marker -Review)) { continue }
        $parent = if ($node.ParentNode -is [Xml.XmlElement]) { $node.ParentNode.GetAttribute('resource-id') } else { '' }
        # A weekly card shows a dot only for the days on which it rings, so every day's dot has one name here.
        $id = $node.GetAttribute('resource-id') -replace ':id/dot_(?:sun|mon|tues|wednes|thurs|fri|satur)day$', ':id/dot_{day}'
        $line = '{0}|{1}|{2}|{3}|text={4}|desc={5}' -f $node.GetAttribute('package'), $node.GetAttribute('class'), $id, $parent,
            $(if ($id -cne $ClockCardId) { Get-ClockTextKind $node.GetAttribute('text') }),
            $(if ($id -cne $ClockCardId) { Get-ClockTextKind $node.GetAttribute('content-desc') })
        if ($seen.Add($line)) { $line }
    }

}

function Save-ClockFixture([xml]$Tree, [string]$Marker, [string]$Name, [string]$Folder, [string]$RingDay, [string[]]$OtherLabels = @()) {
    if ($Name -cnotin 'on', 'off', 'selected', 'launched', 'editor', 'picker', 'picker-next', 'picker-chosen', 'dated-editor', 'dated', 'discard') { throw 'Unknown alarm recording step.' }
    if ($Marker -cnotmatch '\AK[0-9a-f]{7}[A-Za-z0-9_-]{0,17}\z') { return }
    $marked = @($Tree.SelectNodes("//node[@resource-id='$ClockCardId']") | Where-Object { Test-RecordedAlarm $_ $Marker -Review })
    if ($Name -like 'picker*' -or $Name -eq 'discard') {
        if ($Tree.SelectNodes("//node[@resource-id='$ClockCardId']").Count) { return }
    } elseif ($Name -in 'editor','dated-editor') {
        $app = $ClockCardId.Split(':')[0]
        if ($Tree.SelectNodes("//node[@package='$app' and @text='$Marker']").Count -ne 1 -or $Tree.SelectNodes("//node[@resource-id='$ClockCardId']").Count) { return }
    } elseif ($marked.Count -ne 1) {
        $other = @($Tree.SelectNodes("//node[@resource-id='$ClockCardId']") | Where-Object {
            $candidate = $_
            @($OtherLabels | Where-Object { Test-RecordedAlarm $candidate $_ }).Count -eq 1
        })
        if (-not $other.Count) { return }
    }
    if ($Name -in 'on','off','launched') {
        $list = Get-ClockListNode $Tree ($ClockCardId.Split(':')[0])
        if ($list -and $list.GetAttribute('scrollable') -ceq 'true') {
            $box = Get-ClockBounds $list
            foreach ($candidate in $Tree.SelectNodes("//node[@resource-id='$ClockCardId']")) {
                if (-not (@($Marker) + $OtherLabels | Where-Object { Test-RecordedAlarm $candidate $_ })) { continue }
                $row = Get-ClockBounds $candidate
                if ($row[1] -eq $box[1]) { $Name += '-top'; break }
                if ($row[3] -eq $box[3]) { $Name += '-bottom'; break }
            }
        }
    }
    $null = [IO.Directory]::CreateDirectory($Folder)
    [IO.File]::WriteAllLines((Join-Path $Folder "$Name.kinds"), [string[]]@(Get-ClockSkeleton $Tree $Marker))
    $review = ''
    try {
        $null = ConvertTo-Fixture -Tree $Tree -Marker $Marker -OtherLabels $OtherLabels -RingDay $RingDay -Allowlist "$PSScriptRoot\fixtures\samsung-clock.json" -Out (Join-Path $Folder "$Name.xml") -Review ([ref]$review)
    } catch {
        if (-not $_.Exception.Message.StartsWith('The recording does not match a fixture rule', [StringComparison]::Ordinal)) { throw }
        [IO.File]::AppendAllText((Join-Path $Folder "$Name.kinds"), "Rejected: $review`n")
    }
}
