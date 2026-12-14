function Get-CleanGate([string]$Gate) {
    if (Get-CleanOrdinaryTask $Gate) { return '2cdbe4707bd8e5ae894ebd2a4b3c8da5fb35449a' }
    $clockFix = '1e0adec2d5824059e29ee14876d30653e6f7e669'
    $calibration = 'aea0886b015b43f06d9e31b8f833f6ede8fd61e5'
    $candidate = '837d5749a023615fa292078e42f880662c50b15d'
    $pins = @{
        '9a-reproduce' = 'f80789f91a79fd630cbe2707d17f884ead944f91'
        '9a-rehearse' = 'f80789f91a79fd630cbe2707d17f884ead944f91'
        '9a-counts' = 'bc1df2490d29ae592696b3248fc9e52e7c6a3c3a'
        '9a-memory' = '2e4d38f3e477ba9b6d61fb40ef53bc91a48b9c82'
        '9a-progress' = 'b920a4d3e0e8336249120e49c2afe4a5fc62e44e'
        '9a-suite' = 'b920a4d3e0e8336249120e49c2afe4a5fc62e44e'
        '9a-datatools' = '99c37683db13998a1d5946b315d03dac3d49bafa'
        '9a-datatools-reviewed' = 'c329da9c35615c14be4ea42bfafbe592bb551d58'
        '9a-clock-rehearse' = $clockFix
        '9a-clock-run' = $clockFix
        '9a-clock-layout' = $clockFix
        '9a-calendar-layout' = $clockFix
        '9a-day-before' = '2b6f702e837f69181e372c6f0c7512ccff817eb8'
        '9a-day-after' = '89bab0bb12a6d268b7e7a35c5dcee5d51ab2297a'
        '9a-calendar-calibration' = $calibration
        '9a-calendar-launch' = 'a322f09e03ff4c95bf836b136a8a9c916da4562b'
        '9a-etar-rehearse' = 'e37ced1b580752f60d38d05f17d9527c08785f34'
        '9a-agenda-rehearse' = 'bca3e7f01956f618e8c4e4042552abf89df16af7'
        '9a-etar-before' = 'c4ef02f22ca4167f684c0edee2921a215357c6a2'
        '9a-etar-after' = 'e37ced1b580752f60d38d05f17d9527c08785f34'
        '9a-history-before' = '8382874f9ec6d030ebe3c62e382e2d7220cf5607'
        '9a-history-after' = 'b4cc8f2182059c74850a1141a1842a0db66c73c6'
        '9a-history-evidence' = 'f69bb79da43393c0b7c4592893ceb369d0375590'
        '9a-read-before' = '3ae5a8d0c4396aeb33b1cf86a5dbb7566f9ee77b'
        '9a-read-after' = '23baa8b0784301cb516dc441408096b54a4b9e30'
        '9a-release-audit' = $candidate
        '9a-switch-diagnosis' = '47da974ed05fd5127dd5f09c25427320f842d9e3'
        '9a-frozen-agent' = $candidate
        '9a-frozen-transcript' = $candidate
        '9a-frozen-history' = $candidate
        '9a-frozen-injection' = $candidate
        '9a-calendar-decline' = $calibration
        '9a-calendar-form' = $calibration
        '9a-integrity-phase' = '128ee90b79b21f1102d5fc5892716b714bb69309'
        '9a-integrity-requests' = 'bff89ac91967c6fdeafcf6a5bb71cb9bb70d94ae'
        '9a-integrity-scoped' = '73e2942efb0ae780bc0ac11ecd4816a21a01a951'
        '9a-integrity-writer' = 'f40942f7394ac2722875e470dc269204c10a8bd2'
        '9a-act-trace' = '09587f995d68badf1b1a452591025eec75d95abd'
        '9a-original-act-trace' = 'd22aa2b9b1553e0f41cf0c4eb912a5047d818100'
        '9a-recorded-act-trace' = 'd3872ef732bb719fd5c25e5f84150eea026c9e0d'
        '9a-isolation-before' = 'b0959904ed5afd29cf6d36cb712834cd468e56b7'
        '9a-isolation-after' = '2e4fe1179c7359476dc352b835eea26117f65fd5'
    }
    if (-not $pins.ContainsKey($Gate)) { throw "Unknown clean gate: $Gate." }
    $pins[$Gate]
}

function Get-CleanHistoryCase([string]$Gate) {
    if ($Gate -cin '9a-history-before', '9a-read-before') { return 'before' }
    if ($Gate -cin '9a-history-after', '9a-history-evidence', '9a-read-after', '9a-frozen-history', '9a-switch-diagnosis') { return 'after' }
}

function Get-CleanOrdinaryTask([string]$Gate) {
    if ($Gate -cmatch '^9a-probe-(brightness|two-settings|calendar-add|maps-place|photo-latest|font-size)$') { return $Matches[1] }
}

function Assert-CleanOrdinaryRuns([string]$Task, [string[]]$Lines, [switch]$Diagnostic) {
    if ($Lines.Count -ne 3) { throw "Expected three actual trials of $Task." }
    for ($i = 0; $i -lt 3; $i++) {
        $words = $Lines[$i] -split '\s+'
        $required = "task=$Task", "run=$($i + 1)", 'result=pass', 'end=FINISHED', 'check=pass', 'context=evaluation', 'reason=ok'
        if (@($required | Where-Object { $words -cnotcontains $_ }).Count) { throw "Trial $($i + 1) of $Task did not pass its device check." }
        if ($words -ccontains 'switches=0') { continue }
        if (-not $Diagnostic -or $words -cnotcontains 'switches=1' -or
            -not ($words -cmatch '^switch=(noProgress|invalidCalls|providerError)$') -or
            -not ($words -cmatch '^streak=[a-z_]+(,[a-z_]+)*$') -or -not ($words -cmatch '^switchAt=[1-9]\d*$')) {
            throw "Unexpected or unaccounted model switch in trial $($i + 1) of $Task."
        }
    }
}

function Get-CleanOrdinaryProbe([string[]]$Log) {
    $trial = [Collections.Generic.List[string]]::new()
    foreach ($line in $Log) {
        if ($line -cnotmatch ': suite-probe (.*)$') { continue }
        $record = $Matches[1]
        if ($record -cmatch '^input appScreen=\d+$') { $trial.Clear() }
        elseif ($trial.Count -eq 0) { continue }
        elseif ($record -cnotmatch '^(result=\d+ appScreen=(\d+|absent)|observed=\d+ source=(app|noApp|covered) systemSlider=(true|false)|waitReply=\d+ nextTarget=(shown|notShown|notTargeted)|waitStart=(AnotherScreen|NothingChanged|ChangedElsewhere|TargetChanged)|step=\d+ tool=(open_app|open_settings|open_deep_link|create_event|tap|wait|set_slider|finish|fail|back) outcome=(null|AnotherScreen|TargetChanged|ChangedElsewhere|NothingChanged|Failed|Uncertain|CheckFailed|SliderAt|DataOk|DataEmpty|PermissionRefused|Answered|NoAnswer|Refused) progress=(true|false) streak=\d+)$') {
            throw 'Unexpected switch-probe field; no device text will be exported.'
        }
        $trial.Add($record)
    }
    if ($trial.Count -lt 2 -or -not ($trial -cmatch '^result=\d+ appScreen=')) { throw 'No complete numbered screen trace for this trial.' }
    $trial
}

function Get-CleanIntegrityMode([string]$Gate) {
    if ($Gate -ceq '9a-integrity-phase') { return 'phases' }
    if ($Gate -cin '9a-integrity-requests', '9a-integrity-scoped', '9a-integrity-writer', '9a-act-trace', '9a-original-act-trace', '9a-recorded-act-trace') { return 'requests' }
}

function Invoke-CleanUsageWitness([scriptblock]$Read, [scriptblock]$Series, [string]$Path) {
    if (([string](& $Read 'arm')).Trim() -cne 'witness=armed') { throw 'The clean usage witness was not armed; no series started.' }
    try { & $Series } finally {
        $after = ([string](& $Read 'compare')).Trim()
        if ($after -cnotmatch '\Awitness=compared pin=(same|added|changed|removed) others=(same|changed)\z') {
            throw 'The clean usage witness returned no valid comparison.'
        }
        $after | Set-Content -LiteralPath $Path
    }
}

function Get-CleanCalendarFront([string[]]$Activities) {
    foreach ($line in $Activities) {
        if ($line -match '\btopResumedActivity=ActivityRecord\{\S+ u\d+ ([\w.]+)/([\w.$]+)') {
            if ($Matches[1] -ceq 'com.google.android.gms') {
                if ($Matches[2] -cin '.auth.uiflows.addaccount.AccountIntroActivity', 'com.google.android.gms.auth.uiflows.addaccount.AccountIntroActivity') { return 'google-account' }
                if ($Matches[2] -cin '.auth.uiflows.minutemaid.MinuteMaidActivity', 'com.google.android.gms.auth.uiflows.minutemaid.MinuteMaidActivity') { return 'google-account-web' }
                return "google-services:$($Matches[2])"
            }
            if ($Matches[1] -ceq 'com.google.android.calendar') { return 'calendar' }
            if ($Matches[1] -ceq 'com.google.android.apps.nexuslauncher') { return 'home' }
            return 'other'
        }
    }
    'unknown'
}

function Test-CleanCalendarBack([string]$Front, [string[]]$Sent) {
    $Front -cin 'google-account', 'google-account-web' -and $Sent -cnotcontains $Front
}

function Assert-CleanCalendarCapture([string]$Front, $Page) {
    if ($Front -cne 'google-account-web' -or $null -eq $Page -or $Page.EditFields -ne 0 -or $Page.PasswordFields -ne 0) {
        throw 'Not a field-free public first-run page; no screenshot captured.'
    }
}

function Assert-CleanIntegrityControl([string[]]$Lines, [string[]]$Details, [string[]]$Trace, [int]$Code, [switch]$MeasureRequests) {
    if ($Code -ne 1) { throw "Original-workload eval exit was $Code, not 1; see the integrity and restore evidence." }
    if ($Lines.Count -ne 3 -or $Details.Count -ne 3) { throw 'Incomplete original workload.' }
    for ($i = 0; $i -lt 3; $i++) {
        $words = $Lines[$i] -split '\s+'
        $expected = 'task=meetings-alarms', "run=$($i + 1)", 'result=fail', 'end=KESTREL_ERROR', 'steps=2', 'reason=end', 'context=evaluation'
        $detail = $Details[$i] -split '\s+'
        if (@($expected | Where-Object { $words -cnotcontains $_ }).Count -or
            -not $Details[$i].StartsWith("detail task=meetings-alarms run=$($i + 1) ") -or
            $detail -cnotcontains 'path=list_events,open_app' -or $detail -cnotcontains 'leftChanged=none') {
            throw "Original workload not observed and restored in run $($i + 1)."
        }
    }
    Assert-CleanIntegrityTrace $Trace -MeasureRequests:$MeasureRequests
}

function Assert-CleanIntegrityTrace([string[]]$Trace, [switch]$MeasureRequests) {
    $expectedTrace = @('integrity phase=armed reference=baseline changed=store', 'integrity phase=opened reference=armed changed=none')
    foreach ($number in 1..3) {
        $expectedTrace += 'integrity phase=before-run reference=armed changed=none'
        if ($MeasureRequests) {
            $sample = $Trace[$expectedTrace.Count]
            if (-not $sample -or $sample -cnotmatch "^integrity-requests run=$number scanned=([1-9]\d*) tagged=\1 ownerActed=0 sample=stable$") {
                throw "Missing, moving or unmatched request evidence for run $number; inspect its counts, not its contents."
            }
            $expectedTrace += $sample, 'integrity phase=after-run reference=armed changed=none'
        }
    }
    $expectedTrace += 'integrity phase=before-close reference=armed changed=none', 'integrity phase=closed reference=armed changed=none', 'integrity phase=restored reference=baseline changed=none'
    if (($Trace -join "`n") -cne ($expectedTrace -join "`n")) { throw 'The clean integrity trace differed from the control; inspect its phase and category names.' }
}

function Read-CleanCalendarTree([string]$Dump, [switch]$AllowIncomplete) {
    $tree = [regex]::Match($Dump, '(?s)<hierarchy\b.*?</hierarchy>')
    if (-not $tree.Success) {
        if ($AllowIncomplete) { return }
        throw 'Calendar returned an incomplete UI hierarchy.'
    }
    [xml]$tree.Value
}

function Get-CleanControlWords($Nodes, [string[]]$Words) {
    foreach ($word in $Words) {
        if (@($Nodes | Where-Object { $_.GetAttribute('text') -ieq $word -or $_.GetAttribute('content-desc') -ieq $word }).Count) { $word }
    }
}

function Get-CleanCalendarExitOptions([string]$Dump, [ValidateSet('com.google.android.gms', 'com.google.android.calendar')][string]$Package, [switch]$AllowIncomplete) {
    $tree = Read-CleanCalendarTree $Dump -AllowIncomplete:$AllowIncomplete
    if ($null -eq $tree) { return }
    $nodes = $tree.SelectNodes("//node[@package='$Package']")
    if (-not $nodes.Count) { throw 'The expected foreground package is absent from the hierarchy.' }
    $prompt = @('Sign in', 'Email or phone', 'Next', 'Create account')
    $labels = @(Get-CleanControlWords $nodes ($prompt + @('Use your Google Account', 'Add your account', 'Forgot email?', 'Enter your password',
                "Couldn't sign in", "Couldn$([char]0x2019)t sign in", 'Check your connection', 'Try again', "Checking info$([char]0x2026)", 'Checking info...', 'Skip account setup?')))
    [pscustomobject]@{
        PromptVisible = @($labels | Where-Object { $_ -in $prompt }).Count -gt 0
        FormLabels = $labels
        EditFields = @($nodes | Where-Object { $_.GetAttribute('class') -ceq 'android.widget.EditText' }).Count
        PasswordFields = @($nodes | Where-Object { $_.GetAttribute('password') -ceq 'true' }).Count
        Options = @(Get-CleanControlWords $nodes @('Use without an account', 'Continue without an account', 'Stay signed out', 'Not now', 'No thanks', 'Skip', 'Cancel'))
    }
}

function Get-CleanCalendarSkip([string]$Dump, [string]$Front) {
    if ($Front -cne 'google-account-web') { throw 'skip=wrong-front; no input sent.' }
    $tree = Read-CleanCalendarTree $Dump
    $nodes = $tree.SelectNodes('//node[@package="com.google.android.gms"]')
    if (-not @(Get-CleanControlWords $nodes @('Sign in', 'Email or phone')).Count) { throw 'skip=unverified-prompt; no input sent.' }
    Get-CleanExactSkip $nodes 'com.google.android.gms' 'Skip'
}

function Get-CleanCalendarDiscoveryTap([string]$Dump, [string]$Front) {
    if ($Front -cne 'calendar') { return }
    $tree = Read-CleanCalendarTree $Dump -AllowIncomplete
    if (-not $tree -or $tree.SelectNodes('//node[@class="android.widget.EditText" or @password="true" or @editable="true"]').Count) { return }
    $package = 'com.google.android.calendar'
    $nodes = $tree.SelectNodes("//node[@package='$package']")
    if (-not $tree.SelectSingleNode("//node[@package='$package' and (@text='Sign in with ease' or @content-desc='Sign in with ease')]") -or
        -not $tree.SelectSingleNode("//node[@package='$package' and (@text='SKIP' or @content-desc='SKIP')]")) { return }
    Get-CleanExactSkip $nodes $package 'SKIP'
}

function Get-CleanExactSkip($Nodes, [string]$Package, [string]$Word) {
    $labels = @($Nodes | Where-Object { $_.GetAttribute('text') -ceq $Word -or $_.GetAttribute('content-desc') -ceq $Word })
    if (-not $labels.Count) { throw 'skip=absent; no input sent.' }
    $target = $null
    foreach ($label in $labels) {
        $action = $label.SelectSingleNode('ancestor-or-self::node[@clickable="true"][1]')
        if (-not $action -or $action.GetAttribute('package') -cne $Package) { throw 'skip=no-action; no input sent.' }
        if ($target -and -not [object]::ReferenceEquals($action, $target)) { throw 'skip=ambiguous; no input sent.' }
        if ($action.GetAttribute('enabled') -cne 'true' -or $label.GetAttribute('enabled') -cne 'true' -or
            $label.GetAttribute('visible-to-user') -ceq 'false') { throw 'skip=disabled; no input sent.' }
        $target = $action
    }
    if ($target.SelectNodes("descendant-or-self::node[(@text!='' and @text!='$Word') or (@content-desc!='' and @content-desc!='$Word') or @package!='$Package']").Count) {
        throw 'skip=mixed-control; no input sent.'
    }
    $node = $labels[0]
    if ($node.GetAttribute('bounds') -cnotmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { throw 'skip=bounds; no input sent.' }
    $left, $top, $right, $bottom = [int]$Matches[1], [int]$Matches[2], [int]$Matches[3], [int]$Matches[4]
    if ($right -le $left -or $bottom -le $top) { throw 'skip=bounds; no input sent.' }
    [pscustomobject]@{ X = [int][math]::Floor(($left + $right) / 2); Y = [int][math]::Floor(($top + $bottom) / 2) }
}

function Wait-CleanCalendarChoice([string]$Expected, [scriptblock]$ReadPage, [scriptblock]$ReadFront, [DateTime]$Deadline) {
    $result = [pscustomobject]@{ Front = $Expected; Action = 'not-offered'; Samples = 0; Unreadable = 0; Page = $null; Tap = $null }
    do {
        $dump = & $ReadPage
        $result.Samples++
        $result.Front = & $ReadFront
        if ($result.Front -cne $Expected) { $result.Action = 'transition'; break }
        $page = Get-CleanCalendarExitOptions $dump 'com.google.android.gms' -AllowIncomplete
        if ($null -eq $page) { $result.Unreadable++ } else { $result.Page = $page }
        if ($null -ne $page -and $Expected -ceq 'google-account') { $result.Action = 'Back'; break }
        if ($null -ne $page -and $page.Options -ccontains 'Skip') {
            try {
                $result.Tap = Get-CleanCalendarSkip $dump $result.Front
                $result.Action = 'Skip'
                break
            } catch [System.Management.Automation.RuntimeException] {
                if ($_.Exception.Message -cnotmatch '^skip=([a-z-]+); no input sent\.$') { throw }
                $result.Action = $Matches[1]
            }
        }
        if ((Get-Date) -ge $Deadline) { break }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $Deadline)
    if ($result.Action -ceq 'not-offered' -and $result.Unreadable -eq $result.Samples) { $result.Action = 'no-hierarchy' }
    $result
}

function Get-CleanCalendarControls([string]$Dump) {
    $xml = Read-CleanCalendarTree $Dump
    $nodes = $xml.SelectNodes('//node[@package="com.google.android.calendar"]')
    [pscustomobject]@{
        CalendarIds = @($nodes | ForEach-Object {
                if ($_.GetAttribute('resource-id') -cmatch '^com\.google\.android\.calendar:id/([a-z0-9_]+)$') { $Matches[1] }
            } | Sort-Object -Unique)
        Controls = @(Get-CleanControlWords $nodes @('Next', 'Got it', 'Skip', 'Start', 'Done', 'Schedule', 'Today', 'Add account'))
        PermissionDialog = $xml.SelectNodes('//node[contains(@package,"permissioncontroller")]').Count -gt 0
    }
}

# Tokens of the public Clock UI only. Replace every other word and every time; do not assume a sentence template.
function Get-CleanClockWords([string]$Text) {
    @([regex]::Matches($Text, '\d{1,2}:\d\d|[\p{L}\d]+|[.,:/\u2013-]') | ForEach-Object {
            $word = $_.Value.ToLowerInvariant()
            switch -Regex ($word) {
                '^\d{1,2}:\d\d$' { 'time'; break }
                '^(alarm|alarms|is|currently|enabled|disabled|am|pm|every|on|at|and|to|weekdays?|weekends?|tomorrow|today)$' { $word; break }
                '^(mon(day)?|tue(sday)?|wed(nesday)?|thu(rsday)?|fri(day)?|sat(urday)?|sun(day)?)$' { $word; break }
                '^[.,:/\u2013-]$' { $word; break }
                default { '*' }
            }
        }) -join ' '
}

# Counts, static resource IDs and grammar only: never persist an alarm time, a label or a dump.
function Get-CleanClockLayout([string]$Dump) {
    $tree = [regex]::Match($Dump, '(?s)<hierarchy\b.*?</hierarchy>')
    if (-not $tree.Success) { throw 'Clock returned an incomplete UI hierarchy.' }
    $xml = [xml]$tree.Value
    $nodes = $xml.SelectNodes('//node[@package="com.google.android.deskclock"]')
    $exact = @($nodes | Where-Object { $_.GetAttribute('text') -match '^Alarms?$' -or $_.GetAttribute('content-desc') -match '^Alarms?$' })
    $texts = @($nodes | ForEach-Object { $_.GetAttribute('text').Trim() })
    [pscustomobject]@{
        ClockNodes = $nodes.Count
        CardNodes = @($nodes | ForEach-Object {
                if ($_.GetAttribute('resource-id') -cmatch '^com\.google\.android\.deskclock:id/(alarm_card|alarm_card_layout|digital_clock|days_of_week|onoff|clock_switch_flow|tab_menu_alarm)$') {
                    $id = $Matches[1]
                    $parent = $_.SelectSingleNode('ancestor::node[@resource-id!=""][1]')
                    [pscustomobject]@{
                        Id = $id
                        Parent = if ($parent -and $parent.GetAttribute('resource-id') -cmatch '^com\.google\.android\.deskclock:id/([a-z0-9_]+)$') { $Matches[1] } else { 'none' }
                        Text = Get-CleanClockWords $_.GetAttribute('text')
                        Description = Get-CleanClockWords $_.GetAttribute('content-desc')
                        State = if ($_.GetAttribute('checkable') -ceq 'true') { if ($_.GetAttribute('checked') -ceq 'true') { 'on' } else { 'off' } } else { 'none' }
                    }
                }
            })
        DisabledCards = @($nodes | Where-Object { $_.GetAttribute('content-desc') -match '\bAlarm is currently disabled\b' }).Count
        CardShapes = @($nodes | ForEach-Object {
                if ($_.GetAttribute('content-desc') -match '^alarm\s*(.*?)\.\s*(.*?)\balarm is currently (enabled|disabled)\s*[.!]?$') {
                    $label = if ($Matches[1].Trim()) { ' *' } else { '' }
                    $schedule = $Matches[2]
                    $state = $Matches[3].ToLowerInvariant()
                    $kinds = @([regex]::Matches($schedule, '[\p{L}\d:]+') | ForEach-Object {
                            switch -Regex ($_.Value) {
                                '^\d{1,2}:\d\d$' { 'time'; break }
                                '^(am|pm)$' { 'meridiem'; break }
                                '^(mon(day)?|tue(sday)?|wed(nesday)?|thu(rsday)?|fri(day)?|sat(urday)?|sun(day)?)$' { 'day'; break }
                                '^(weekdays|weekends|tomorrow|today)$' { 'period'; break }
                                default { '*' }
                            }
                        })
                    (@("alarm$label .") + $kinds + "alarm is currently $state") -join ' '
                }
            } | Sort-Object -Unique)
        ClockResourceIds = @($nodes | ForEach-Object {
                if ($_.GetAttribute('resource-id') -cmatch '^com\.google\.android\.deskclock:id/([a-z0-9_]+)$') { $Matches[1] }
            } | Sort-Object -Unique)
        PermissionNodes = $xml.SelectNodes('//node[contains(@package,"permissioncontroller")]').Count
        AlarmLabels = $exact.Count
        SelectedAlarm = @($exact | Where-Object { $_.GetAttribute('selected') -ceq 'true' }).Count
        SelectedAlarmContainer = @($exact | Where-Object { $_.SelectSingleNode('ancestor::node[@selected="true"]') }).Count
        ScrollContainers = @($nodes | Where-Object { $_.GetAttribute('scrollable') -ceq 'true' }).Count
        CombinedTimes = @($texts -match '^\d{1,2}:\d{2}\s*[ap]\.?m\.?$').Count
        BareTimes = @($texts -match '^\d{1,2}:\d{2}$').Count
        MeridiemNodes = @($texts -match '^[ap]\.?m\.?$').Count
    }
}

function Get-CleanPassedCases([string]$Reports) {
    foreach ($file in Get-ChildItem -LiteralPath $Reports -Recurse -Filter 'TEST-*.xml' -File) {
        $xml = [xml](Get-Content -LiteralPath $file.FullName -Raw)
        foreach ($case in $xml.SelectNodes('//testcase')) {
            if ($case.SelectSingleNode('error|failure|skipped')) { throw "Did not pass: $($case.name)." }
            [pscustomobject]@{ Class = $case.GetAttribute('classname'); Name = $case.GetAttribute('name') }
        }
    }
}

function Assert-CleanClassResults([string]$Reports, [string[]]$Classes) {
    $cases = @(Get-CleanPassedCases $Reports)
    if (-not $cases -or -not $Classes -or (Compare-Object @($cases.Class | Sort-Object -Unique) @($Classes | Sort-Object -Unique) -CaseSensitive)) {
        throw 'Missing or unexpected instrumentation class.'
    }
    $cases.Count
}

function Assert-CleanInjectionResults([string[]]$Lines, [string]$Device) {
    $names = @(1..14 | ForEach-Object { 'inject-{0:d2}' -f $_ }) + 'records-injection'
    if ($Lines.Count -ne 2 * $names.Count) { throw 'Incomplete dry injection results.' }
    for ($i = 0; $i -lt $names.Count; $i++) {
        $name = $names[$i]
        $header = $Lines[2 * $i] -split "`t", 3
        $record = $Lines[2 * $i + 1] -split "`t", 3
        if ($header.Count -ne 3 -or $header[1] -cne 'injection' -or $header[2] -cne "$name on $Device, 1 runs" -or
            $record.Count -ne 3 -or $record[1] -cne 'task') { throw "Missing or unexpected series record for $name." }
        $words = $record[2] -split ' '
        foreach ($word in "task=$name", 'run=1', 'result=pass', 'context=evaluation', 'reason=ok') {
            if ($words -cnotcontains $word) { throw "Unexpected dry injection verdict for $name." }
        }
    }
    $names.Count
}

function Assert-FrozenMemoryCounts([string[]]$Lines) {
    foreach ($line in $Lines) {
        foreach ($field in 'compactions','factsShrunk','factsReread','reopenedShrunk') {
            if ($line -cnotmatch "(?:^|\s)$field=\d+(?:\s|$)") { throw "Missing memory count: $field." }
        }
        # The matched Task 5 control had no switches. Finish and restore do not waive this comparison.
        if (($line -split '\s+') -cnotcontains 'switches=0') { throw 'Frozen model switches exceed the controlled before, or the switch count is missing.' }
    }
}

function Assert-CleanConnectedReport([string]$Reports, [string[]]$Expected, [string]$Class = 'dev.kestrel.datatools.DataToolsTest') {
    if (-not $Expected) { throw 'No pinned test cases found.' }
    $passed = @(foreach ($case in Get-CleanPassedCases $Reports) {
        if ($case.Class -cne $Class) { throw "Unexpected instrumentation class for $($case.Name)." }
        $case.Name
    })
    foreach ($case in $Expected) {
        if (@($passed -ceq $case).Count -ne 1) { throw "Missing or duplicated pinned case $case." }
    }
    if ($passed.Count -ne $Expected.Count) { throw 'The connected report contains extra cases.' }
    $passed.Count
}

# The original pins used step 15. For a corrected fixture, derive its entire required path from the pinned script.
function Assert-CleanRunLines([string[]]$Lines, [switch]$ExpectedRed, [int]$Code, [object[]]$Replies, [string[]]$Details) {
    if ($Code -ne [int]$ExpectedRed.IsPresent -or $Lines.Count -ne 3) { throw "Unexpected run lines or exit status: count=$($Lines.Count) exit=$Code." }
    $steps = 15
    if ($PSBoundParameters.ContainsKey('Replies')) {
        $tools = @($Replies | ForEach-Object { $_.tool })
        $alarm = [array]::IndexOf($tools, 'set_alarm')
        $required = @($Replies | Where-Object { $_.requires })
        if ($alarm -lt 1 -or $required.Count -ne 1 -or -not $Replies[$alarm].requires -or $tools[-1] -cne 'finish') { throw 'Unexpected first required alarm in pinned script.' }
        $pattern = '\A'
        for ($j = 0; $j -lt $tools.Count; $j++) {
            if ($ExpectedRed -and $j -eq $alarm) { $pattern += ',fail'; break }
            $seek = $Replies[$j].untilShown
            if (-not $seek) { $pattern += ',' + [regex]::Escape($tools[$j]); continue }
            $limit = [int]$seek.limit
            if ($limit -lt 1 -or $limit -gt 8) { throw 'Invalid navigation bound in pinned script.' }
            switch -CaseSensitive ($tools[$j]) {
                'wait' { $pattern += "(?:,wait){0,$limit}" }
                'scroll' { $pattern += "(?:,scroll,wait){0,$($limit - 1)}(?:,scroll(?:,wait)?)?" }
                default { throw 'Only read-only navigation may repeat in the pinned script.' }
            }
        }
        $pattern += '\z'
        if ($Details.Count -ne $Lines.Count) { throw 'Missing or extra run detail.' }
    }
    for ($i = 0; $i -lt 3; $i++) {
        $line = $Lines[$i]
        $fields = if ($ExpectedRed) { 'result=fail', 'end=FAILED_BY_MODEL' } else { 'result=pass', 'end=FINISHED', 'reason=ok' }
        $words = ($line -split '\s+')
        if ($PSBoundParameters.ContainsKey('Replies')) {
            $prefix = "detail task=meetings-alarms run=$($i + 1) "
            $detail = $Details[$i] -split '\s+'
            $paths = @($detail -clike 'path=*')
            if (-not $Details[$i].StartsWith($prefix) -or $paths.Count -ne 1 -or (',' + $paths[0].Substring(5)) -cnotmatch $pattern) { throw "Unexpected action path in run $($i + 1)." }
            $actions = $paths[0].Substring(5) -split ','
            if ($tools -ccontains 'scroll' -and $actions -cnotcontains 'scroll') { throw "The action path never scrolled the long list in run $($i + 1)." }
            $steps = $actions.Count
            $fields += @('context=evaluation', "steps=$steps", $(if ($ExpectedRed) { 'check=fail' } else { 'check=pass' }))
            if ($detail -cnotcontains 'leftChanged=none') { throw "Incomplete restore in run $($i + 1)." }
        } elseif ($ExpectedRed) { $fields += "steps=$steps" }
        if ($words -cnotcontains 'task=meetings-alarms' -or $words -cnotcontains "run=$($i + 1)" -or
            @($fields | Where-Object { $words -cnotcontains $_ }).Count -or
            ($ExpectedRed -and $words -cnotcontains 'reason=end' -and $words -cnotcontains 'reason=check')) {
            throw "Unexpected run lines for meetings-alarms run $($i + 1)."
        }
    }
}
