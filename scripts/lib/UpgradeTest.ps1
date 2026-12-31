# The parts of scripts\upgrade-test.ps1, the upgrade test of a release (docs\release-checklist.md, step 14; plan R2), that
# need no device: the disposable AVD's name and files, the stub model server and its record, an APK's version and
# signer, what the screens show, among them the add flow's pages and fields, and the comparison of the data before and after the update. Dot-source
# scripts\lib\Kestrel.ps1 first.

# The AVD that the test makes from kestrel-api37's system image and deletes afterwards, a disposable AVD of the registry of
# the test AVDs (scripts\lib\test-avds.json), which gives its port. Release-signed APKs go only there, never onto
# kestrel-api37, whose debug build holds the owner's data.
$UpgradeTestAvd = 'kestrel-release-test'
# The disposable emulator's port, and its serial, which the test's watchdog watches.
$UpgradeTestPort = (Get-TestAvd -Name $UpgradeTestAvd).Port
function Get-UpgradeTestSerial { "emulator-$UpgradeTestPort" }

# The test's waits. PowerShell runs a scriptblock in a child scope of the function that runs it, so a wait's own variable,
# such as $value or $last, would take the place of the caller's variable of that name in the caller's $Read, $Ready or
# $Locate. The waits live in a module of their own, whose variables no caller's scriptblock sees.
New-Module -Name KestrelUpgradeWaits -ScriptBlock {
    # Reads a value with $Read until $Ready holds for it or $Seconds have passed, trying again every
    # $PauseMilliseconds, and returns the last value.
    function Wait-UpgradeValue([scriptblock]$Read, [scriptblock]$Ready, [int]$Seconds, [int]$PauseMilliseconds = 1000) {
        $deadline = (Get-Date).AddSeconds($Seconds)
        while ($true) {
            $value = & $Read
            if ((& $Ready $value) -or (Get-Date) -ge $deadline) { return $value }
            Start-Sleep -Milliseconds $PauseMilliseconds
        }
    }

    # The place (X and Y) that $Locate finds, once it is the same in two readings in a row, so that a tap does not land
    # on a screen that still moves; $null when it has not within $Seconds.
    function Wait-UpgradeStablePlace([scriptblock]$Locate, [int]$Seconds, [int]$PauseMilliseconds = 500) {
        $deadline = (Get-Date).AddSeconds($Seconds)
        $last = $null
        while ($true) {
            $place = & $Locate
            if ($place -and $last -and $place.X -eq $last.X -and $place.Y -eq $last.Y) { return $place }
            if ((Get-Date) -ge $deadline) { return $null }
            $last = $place
            Start-Sleep -Milliseconds $PauseMilliseconds
        }
    }
    Export-ModuleMember -Function Wait-UpgradeValue, Wait-UpgradeStablePlace
} | Import-Module -Force

# The key of the test's profile, which is no secret, and the one model that the stub model server lists.
$UpgradeTestKey = 'kestrel-upgrade-test-key'
$UpgradeTestModel = 'kestrel-upgrade-model'
# The network log's entry of the profile's check, as the network page of v1.0.0 and of 1.1.0 shows it.
$UpgradeTestLogEntry = 'GET 127.0.0.1/v1/models'

# The SHA-256 digest of the certificate of Kestrel's release key, which .github\workflows\release.yml checks too.
$ReleaseCertificateDigest = [IO.File]::ReadAllText([IO.Path]::GetFullPath([IO.Path]::Combine($PSScriptRoot, '..', '..', 'app', 'release-signer.txt'))).Trim()

# The fixture app (:testapp, 'Kestrel fixtures') in which the old release's agent earns the test's route notes and its
# routine: the worktree's debug build of it, which is no release of Kestrel's and keeps its labels across Kestrel's
# releases, so the same screens serve the old release and the new one.
$UpgradeTestFixturePackage = 'dev.kestrel.testapp'
$UpgradeTestFixtureLabel = 'Kestrel fixtures'
# The fixture app's launcher entry that the test turns on, which lands on its Views page (testapp's ViewsEntry, an alias of
# ViewsActivity), so that no step that 1.1.0 records opens a new activity: 1.1.0 read the screen after such a tap at
# random, before the tap, between the two screens or after them, and recorded its routine so (the update rehearsal of
# 1.2.0, 2026-12-09). EntryActivity turns it on; Android's resolution of the launcher intent names the entry in front.
$UpgradeTestFixtureEntry = "$UpgradeTestFixturePackage/.ViewsEntry"
$UpgradeTestEntrySwitch = "$UpgradeTestFixturePackage/.EntryActivity"
# adb's arguments that turn the entry on, and those that read which launcher entry Android resolves for the fixture app.
function Get-UpgradeEntryArguments { @('shell', 'am', 'start', '-W', '-n', $UpgradeTestEntrySwitch, '--es', 'entry', 'views') }
function Get-UpgradeEntryQuery { @('shell', 'cmd', 'package', 'resolve-activity', '--brief', '-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.LAUNCHER', $UpgradeTestFixturePackage) }
# The title of the Views page, and its check box that the agent taps: the tap changes only the box, in the same window,
# and Android reads the tapped node again before it hands over the tap's event, so 1.1.0 sees the box checked at once.
$UpgradeTestViewsTitle = 'Views fixture'
$UpgradeTestTapLabel = 'Remember me'
# The fixture's Views page as Android's window list names it when the entry opened it: by the entry's own name.
$UpgradeTestViewsActivity = "$UpgradeTestFixturePackage/$UpgradeTestFixturePackage.ViewsEntry"
# The tools of the routine's steps as 1.1.0 must record them: the entry, then the tap of the check box.
$UpgradeTestRoutineSteps = @('open_app', 'tap')

# The memory that the test saves in the old release, which the new release's first start converts (design spec, 18.8's
# plan R3, and 22.5.6): a fact of more than 1,000 characters with a line break and an '=', an alias, a route that two
# verified tasks proposed (active), one that only the first proposed (waiting) and a routine. The fact's two lines start
# and end with words that no other text holds, so that a request that holds both holds the whole fact.
$UpgradeTestFactKey = 'upgrade note'
$UpgradeTestReadParts = "Read each part of my $UpgradeTestFactKey"
$UpgradeTestParts = 20
$UpgradeTestAliasKey = 'mom'
$UpgradeTestAliasValue = 'contact Upgrade Mom'
$UpgradeTestRoutineName = 'Upgrade views'
$UpgradeTestSignature = 'fixtures.show.views'
# RoutineSwitchTest checks these same requests. Only the first can replay a check box saved without its state.
$UpgradeTestPhrasings = [IO.File]::ReadAllLines((Resolve-Path -LiteralPath "$PSScriptRoot\..\..\core\agent\src\test\resources\upgrade-routine.txt").ProviderPath)
# Datamarking's mark, which stands for a space inside a quoted text of a request (Normalizer.DATAMARK).
$UpgradeTestDatamark = [char]0x02C6

# The typed task of the old release's two runs (Fixture), and the new release's task that names the fixture app, the
# alias and the fact (Guidance).
function Get-UpgradeTask([ValidateSet('Fixture', 'Guidance')][string]$Kind) {
    if ($Kind -eq 'Fixture') { return "Show the Views page of Kestrel fixtures with $UpgradeTestTapLabel ticked" }
    "Show the Views page of Kestrel fixtures with $UpgradeTestTapLabel ticked for $UpgradeTestAliasKey with the $UpgradeTestFactKey"
}

# The two lines of the fact's value.
function Get-UpgradeFactLines {
    $filler = (1..24 | ForEach-Object { "part $_ of the long fact" }) -join ', '
    @("upgradefactstart colour = blue, $filler", "the second line, $filler upgradefactend")
}

# The customizations that the test makes in 1.2.x through 1.9.0, which a later release keeps as they are (design spec, 18.8's
# plan R4): a memory file of the Customizations screen (Get-UpgradeMemoryFileName) with the alias and a fact of one line
# with an '=', which the memory's one entry rule (EntryText, spec 22.3.5) writes as a JSON string; the route line of the
# two verified runs, which the old release suggests and the test accepts; and the routine that "Save that as" saves.
function Get-UpgradeMemoryFileName { 'upgrade' }

# The memory file's two entries: as the test types them in Kestrel's editor (Typed: the alias with the ASCII arrow '->',
# which adb can type, and the fact with its value quoted), and as the Memory tab shows them in their one written form
# (Shown: the alias with the arrow U+2192). The fact's value starts and ends with the words that Get-UpgradeGuidanceMarks
# finds, and the written entry stays within an entry's 1,000 characters.
function Get-UpgradeMemoryFileEntries {
    $filler = (1..$UpgradeTestParts | ForEach-Object { "part $_ of the long fact" }) -join ', '
    $fact = "$UpgradeTestFactKey = ""upgradefactstart colour = blue, $filler upgradefactend"""
    [pscustomobject]@{ Typed = "$UpgradeTestAliasKey -> $UpgradeTestAliasValue"; Shown = "$UpgradeTestAliasKey $([char]0x2192) $UpgradeTestAliasValue" }
    [pscustomobject]@{ Typed = $fact; Shown = $fact }
}

# The memory file's text as the test types it into the editor, one line per entry.
function Get-UpgradeMemoryFileLines { Get-UpgradeMemoryFileEntries | ForEach-Object { "- $($_.Typed)" } }

# The route notes that the stub proposes in finish, by the label of the fixture's control that the observation showed: the
# active one, which both runs propose, and the waiting one, which only the first run proposes.
function Get-UpgradeRoute([string]$Label, [switch]$Waiting) {
    $tap = "tap ""$Label"""
    if ($Waiting) { return $tap }
    "open ""$UpgradeTestFixtureLabel"" $([char]0x2192) $tap"
}

# The activity log's sentence of the new release's first start when it converted exactly the test's memory
# (ConversionStart.sentence).
function Get-UpgradeConversionSentence {
    'Kestrel moved its memory into its store of customizations: 1 fact, 1 alias, 1 route of 1 app, 1 waiting route, 1 routine.'
}

# The text $Text as one argument of 'adb shell input text': in single quotes for the device's shell, with each space as
# %s, which input text types as a space. input text types no line break and no character outside ASCII, so the caller
# types a line break with a key event; a quote of its own or a % would change the text, so they are refused.
function ConvertTo-DeviceInputText([string]$Text) {
    if ($Text -match "['%\r\n]|[^\x20-\x7E]") { throw 'adb shell input text cannot type this text.' }
    "'" + $Text.Replace(' ', '%s') + "'"
}

# The most characters that one 'adb shell input text' types: a longer text's key events came faster than 1.1.0's
# Memory field took them, and the field dropped the end of each line of the long fact. The test types such a text in
# parts and waits until the field holds each part before it types the next.
$UpgradeTestTypingPart = 100

# $Text in parts of at most $UpgradeTestTypingPart characters, in order; none for an empty text.
function Split-UpgradeInputText([string]$Text) {
    for ($start = 0; $start -lt $Text.Length; $start += $UpgradeTestTypingPart) {
        $Text.Substring($start, [Math]::Min($UpgradeTestTypingPart, $Text.Length - $start))
    }
}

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

# The stub's answer to one request, from its request line and headers ($Head) and its body ($Body, UTF-8): the model list
# for GET /v1/models; the scripted model's reply (Get-UpgradeModelReply) for POST /v1/chat/completions, streamed as
# server-sent events when the request asks for a stream; and 404 for anything else. $Course is the scripted model's
# course so far (New-UpgradeModelCourse), and $Number the request's own number, which names its tool call. The answer
# holds the line that the stub records (Record, with no header's value and no text of the request), whether the request
# carried the test key as a bearer token (Authorized), and the model's course after it (Course).
function Get-UpgradeStubAnswer([string[]]$Head, [string]$Body = '', $Course = (New-UpgradeModelCourse), [int]$Number = 1) {
    $method, $path = if ($Head.Count -gt 0 -and $Head[0] -match '^(GET|POST) (\S+) HTTP/1\.[01]$') { $Matches[1], $Matches[2] } else { $null, $null }
    $authorized = $false
    foreach ($line in $Head) {
        if ($line -match '^Authorization:\s*Bearer\s+(\S+)\s*$' -and $Matches[1] -ceq $UpgradeTestKey) { $authorized = $true }
    }
    $answer = [pscustomobject]@{
        Status = '404 Not Found'; ContentType = 'application/json'; Body = '{"error":"not found"}'; Path = $path; Authorized = $authorized
        Course = $Course; Record = "request path=$path authorized=$authorized"
    }
    if ($method -eq 'GET' -and $path -eq '/v1/models') {
        $answer.Status = '200 OK'
        $answer.Body = '{"object":"list","data":[{"id":"' + $UpgradeTestModel + '","object":"model"}]}'
    } elseif ($method -eq 'POST' -and $path -eq '/v1/chat/completions') {
        try { $request = $Body | ConvertFrom-Json } catch { $request = $null }
        if ($null -eq $request) {
            $answer.Status = '400 Bad Request'
            $answer.Body = '{"error":"the body is no JSON"}'
            $answer.Record += ' kind=unreadable'
            return $answer
        }
        $reply = Get-UpgradeModelReply -Request $request -Course $Course
        $marks = Get-UpgradeGuidanceMarks ((@(Get-UpgradeRequestTexts $request)) -join "`n")
        $stream = $request.stream -eq $true
        $answer.Status = '200 OK'
        $answer.ContentType = if ($stream) { 'text/event-stream' } else { 'application/json' }
        $answer.Body = ConvertTo-UpgradeChatBody -Reply $reply -Stream $stream -Number $Number
        $answer.Course = Step-UpgradeModelCourse $Course $reply
        $answer.Record += " kind=$($reply.Kind) reply=$(if ($reply.Tool) { $reply.Tool } else { 'text' }) routes=$($marks.Routes) alias=$($marks.Alias) fact=$($marks.Fact)"
        if ($reply.Kind -eq 'routine') { $answer.Record += " steps=$((Get-UpgradeRecordedSteps $request) -join ',')" }
    }
    $answer
}

# Reads one HTTP request from $Stream: the head up to its empty line, as lines, and the body that Content-Length or a
# chunked Transfer-Encoding gives, as UTF-8. Complete is false when the stream ended, failed or timed out before the
# whole request, or when the head is longer than 64 KB. The caller sets the stream's time-outs.
function Read-UpgradeHttpRequest([System.IO.Stream]$Stream) {
    $incomplete = [pscustomobject]@{ Complete = $false; Head = @(); Body = '' }
    $body = New-Object System.IO.MemoryStream
    # Reads $Count bytes of the body, or returns $false when the stream ends before them.
    $readBody = {
        param([int]$Count)
        $buffer = New-Object byte[] 8192
        while ($Count -gt 0) {
            $read = $Stream.Read($buffer, 0, [math]::Min($buffer.Length, $Count))
            if ($read -le 0) { return $false }
            $body.Write($buffer, 0, $read)
            $Count -= $read
        }
        $true
    }
    # Reads one line of the chunked encoding without its line break, or returns $null when the stream ends first.
    $readLine = {
        $line = New-Object System.Text.StringBuilder
        while ($true) {
            $byte = $Stream.ReadByte()
            if ($byte -lt 0) { return $null }
            if ($byte -eq 10) { return $line.ToString().TrimEnd("`r") }
            [void]$line.Append([char]$byte)
        }
    }
    try {
        $head = New-Object System.IO.MemoryStream
        $last = [long]0
        while ($last -ne 0x0D0A0D0A) {
            $byte = $Stream.ReadByte()
            if ($byte -lt 0 -or $head.Length -ge 65536) { return $incomplete }
            $head.WriteByte([byte]$byte)
            $last = (($last -shl 8) -bor $byte) -band 0xFFFFFFFFL
        }
        $lines = @([System.Text.Encoding]::ASCII.GetString($head.ToArray()) -split "`r`n" | Where-Object { $_ -ne '' })
        $length = 0
        $chunked = $false
        foreach ($line in $lines) {
            if ($line -match '^Content-Length:\s*(\d+)\s*$') { $length = [int]$Matches[1] }
            if ($line -match '^Transfer-Encoding:\s*chunked\s*$') { $chunked = $true }
        }
        if ($chunked) {
            while ($true) {
                $size = & $readLine
                if ($null -eq $size -or $size -notmatch '^([0-9A-Fa-f]+)') { return $incomplete }
                $count = [Convert]::ToInt32($Matches[1], 16)
                if ($count -eq 0) { break }
                if (-not (& $readBody $count) -or $null -eq (& $readLine)) { return $incomplete }
            }
            # The trailer's end: the empty line after the last chunk.
            if ($null -eq (& $readLine)) { return $incomplete }
        } elseif (-not (& $readBody $length)) {
            return $incomplete
        }
        [pscustomobject]@{ Complete = $true; Head = $lines; Body = [System.Text.Encoding]::UTF8.GetString($body.ToArray()) }
    } catch [System.IO.IOException] {
        $incomplete
    }
}

# Serves one connection of the stub model server: reads the request (Read-UpgradeHttpRequest), answers it as
# Get-UpgradeStubAnswer says, closes the connection, and returns the answer, whose Record the stub writes. A connection
# that sends no whole request within $TimeoutMilliseconds, or ends before it, gets no answer and is recorded as 'request
# incomplete', so that no client can hold the stub, and with it the end of the test, without a limit.
function Invoke-UpgradeStubClient([System.Net.Sockets.TcpClient]$Client, [int]$TimeoutMilliseconds = 5000, $Course = (New-UpgradeModelCourse), [int]$Number = 1) {
    try {
        $Client.ReceiveTimeout = $TimeoutMilliseconds
        $Client.SendTimeout = $TimeoutMilliseconds
        $stream = $Client.GetStream()
        $request = Read-UpgradeHttpRequest $stream
        if (-not $request.Complete) { return [pscustomobject]@{ Record = 'request incomplete'; Course = $Course } }
        $answer = Get-UpgradeStubAnswer -Head $request.Head -Body $request.Body -Course $Course -Number $Number
        $body = [System.Text.Encoding]::UTF8.GetBytes($answer.Body)
        $header = [System.Text.Encoding]::ASCII.GetBytes("HTTP/1.1 $($answer.Status)`r`nContent-Type: $($answer.ContentType)`r`nContent-Length: $($body.Length)`r`nConnection: close`r`n`r`n")
        try {
            $stream.Write($header, 0, $header.Length)
            $stream.Write($body, 0, $body.Length)
            $stream.Flush()
        } catch [System.IO.IOException] {
            # The client left before the answer; its request still reached the stub.
            Write-Verbose 'The client closed the connection before the answer.'
        }
        $answer
    } finally {
        $Client.Close()
    }
}

# The tools of the steps that a make_routine request lists after 'The recorded steps:' (RoutineMaker's description of the
# recording, one numbered line per step that starts with its tool), in their order: tool names only, never a step's text.
function Get-UpgradeRecordedSteps($Request) {
    $listed = $false
    foreach ($line in @((Get-UpgradeRequestTexts $Request) -join "`n" -split '\r?\n')) {
        if ($line -ceq 'The recorded steps:') { $listed = $true; continue }
        if ($listed -and $line -match '^\d+\. ([a-z_]+)\b') { $Matches[1] }
    }
}

# The texts of a chat request's messages, in their order: a message's content as one text (a string, or the text parts of
# a list), with datamarking's marks as spaces, so that a quoted label reads as the screen shows it.
function Get-UpgradeRequestTexts($Request) {
    foreach ($message in @($Request.messages)) {
        $content = $message.content
        $text = if ($content -is [string]) { $content } else { (@($content) | Where-Object { $_.type -eq 'text' } | ForEach-Object { $_.text }) -join "`n" }
        if ($text) { $text.Replace([string]$UpgradeTestDatamark, ' ') }
    }
}

# The newest observation of a chat request (ObservationBuilder's text: a line 'Observation <n> | App: <label> (<package>)
# | ...', whose separators are middle dots, then one line '[<number>] ... "<label>" ...' per element): its app's package
# and its elements' numbers with their first quoted label, in the letter case that the screen gave it, and whether the
# element's states say checked. $null when the request holds no observation.
function Get-UpgradeObservation($Request) {
    $texts = @(Get-UpgradeRequestTexts $Request)
    for ($i = $texts.Count - 1; $i -ge 0; $i--) {
        $lines = @($texts[$i] -split '\r?\n')
        $start = -1
        for ($j = $lines.Count - 1; $j -ge 0; $j--) {
            if ($lines[$j] -match '^Observation \d+ \u00B7 App: ') { $start = $j; break }
        }
        if ($start -lt 0) { continue }
        $package = if ($lines[$start] -match '\u00B7 App: [^\u00B7]*\(([A-Za-z0-9_.]+)\)') { $Matches[1] } else { $null }
        $elements = foreach ($line in @($lines | Select-Object -Skip ($start + 1))) {
            if ($line -notmatch '^\[(\d+)\]\*? (.*)$') { continue }
            $number = [int]$Matches[1]
            $rest = $Matches[2]
            $label = if ($rest -match '"((?:[^"\\]|\\.)*)"') { $Matches[1] -replace '\\(.)', '$1' } else { $null }
            # The states stand outside the quotes: "checked", never inside "unchecked" or a quoted state description.
            $checked = ($rest -replace '"(?:[^"\\]|\\.)*"', '') -match '(?<![\w-])checked(?![\w-])'
            [pscustomobject]@{ Number = $number; Label = $label; Checked = $checked }
        }
        return [pscustomobject]@{ Package = $package; Elements = @($elements) }
    }
    $null
}

# The scripted model's reply to a chat request, as Kind ('agent', 'routine', 'audit' or 'other'), Tool and Arguments, or Text:
# - with the tool audit_verdict, the completion audit that Kestrel sends after a finish since 1.3.0, whose text holds an
#   observation too but is no step of the task, an accepted verdict;
# - with the tool make_routine (RoutineMaker), the routine without slots and with $UpgradeTestPhrasings;
# - without tools, a short text;
# - for the agent, by the newest observation: open the fixture app, whose entry lands on its Views page; there, tap the
#   check box once in a run, whose label the reply gives as Tapped; once the box shows checked, finish with the page's
#   title and the box as the evidence, the test's signature, and the route notes by the label that the course tapped
#   last ($Course, New-UpgradeModelCourse), the waiting one only in the first finish, so that the second makes the active
#   one. It fails, and never taps a second time in a run, when the box does not show checked after the tap, and on any
#   other screen of the fixture app, so that the routine's recording is always the same or the test stops.
function Get-UpgradeModelReply($Request, $Course) {
    $tools = @($Request.tools | ForEach-Object { $_.function.name })
    if ($tools -contains 'make_routine') {
        return [pscustomobject]@{ Kind = 'routine'; Tool = 'make_routine'; Arguments = [ordered]@{ slots = @(); uses = @(); phrasings = $UpgradeTestPhrasings }; Text = $null }
    }
    if ($tools -contains 'audit_verdict') {
        return [pscustomobject]@{ Kind = 'audit'; Tool = 'audit_verdict'; Arguments = [ordered]@{ verdict = 'accepted'; reason = 'The box shows checked.' }; Text = $null }
    }
    if ($tools.Count -eq 0) { return [pscustomobject]@{ Kind = 'other'; Tool = $null; Arguments = $null; Text = 'OK' } }
    $act = { param($Tool, $Arguments) [pscustomobject]@{ Kind = 'agent'; Tool = $Tool; Arguments = $Arguments; Text = $null } }
    if ($Course.Parts -lt $UpgradeTestParts -and $tools -contains 'memory' -and
        ((Get-UpgradeRequestTexts $Request) -join "`n").Contains($UpgradeTestReadParts)) {
        return & $act 'memory' ([ordered]@{ action = 'recall'; query = "$UpgradeTestFactKey part $($Course.Parts + 1)" })
    }
    $observation = Get-UpgradeObservation $Request
    if (-not $observation -or $observation.Package -ne $UpgradeTestFixturePackage) {
        return & $act 'open_app' ([ordered]@{ name = $UpgradeTestFixtureLabel; reason = 'The task is in the Kestrel fixtures app.' })
    }
    $title = @($observation.Elements | Where-Object { $_.Label -ieq $UpgradeTestViewsTitle }) | Select-Object -First 1
    $box = @($observation.Elements | Where-Object { $_.Label -ieq $UpgradeTestTapLabel }) | Select-Object -First 1
    if (-not $title -or -not $box) { return & $act 'fail' ([ordered]@{ reason = 'The fixture app does not show its Views page with its check box.' }) }
    if (-not $Course.RunTapped) {
        $tap = & $act 'tap' ([ordered]@{ target = $box.Number; reason = 'Tick the check box.'; category = 'ordinary_settings' })
        return $tap | Add-Member -NotePropertyName Tapped -NotePropertyValue $box.Label -PassThru
    }
    if (-not $box.Checked) { return & $act 'fail' ([ordered]@{ reason = 'The check box does not show checked after the tap.' }) }
    $notes = @([ordered]@{ app = $UpgradeTestFixtureLabel; note = (Get-UpgradeRoute $Course.Tapped) })
    if ($Course.Finished -eq 0) { $notes += [ordered]@{ app = $UpgradeTestFixtureLabel; note = (Get-UpgradeRoute $Course.Tapped -Waiting) } }
    & $act 'finish' ([ordered]@{
            summary = "The Views page of Kestrel fixtures is open with $UpgradeTestTapLabel ticked."
            evidence = @([ordered]@{ target = $title.Number }, [ordered]@{ target = $box.Number })
            signature = $UpgradeTestSignature
            notes = $notes
        })
}

# The scripted model's course at the stub's start: no finish given (Finished), no label tapped (Tapped) and no tap in the
# current run (RunTapped). The old release's requests show an earlier screen only as its step's result, so the stub keeps
# the label that it tapped, in the screen's own letter case, which a route note must name exactly.
function New-UpgradeModelCourse { [pscustomobject]@{ Finished = 0; Tapped = $null; RunTapped = $false; Parts = 0 } }

# The course after the scripted model's $Reply (Get-UpgradeModelReply): one finish more and a new run after a finish, and
# the label and the run's tap after a tap.
function Step-UpgradeModelCourse($Course, $Reply) {
    [pscustomobject]@{
        Finished = $Course.Finished + $(if ($Reply.Tool -eq 'finish') { 1 } else { 0 })
        Parts = if ($Reply.Tool -eq 'memory') { $Course.Parts + 1 } elseif ($Reply.Tool -eq 'finish') { 0 } else { $Course.Parts }
        Tapped = if ($Reply.Tool -eq 'tap') { $Reply.Tapped } else { $Course.Tapped }
        RunTapped = if ($Reply.Tool -eq 'tap') { $true } elseif ($Reply.Tool -eq 'finish') { $false } else { $Course.RunTapped }
    }
}

# The body of the stub's reply to a chat request: Chat Completions' JSON, or with $Stream its server-sent events, one
# chunk with the reply and one with its finish reason, then [DONE]. A tool call's id names the request's $Number.
function ConvertTo-UpgradeChatBody($Reply, [bool]$Stream, [int]$Number) {
    $message = [ordered]@{ role = 'assistant' }
    if ($Reply.Tool) {
        $arguments = ConvertTo-Json -InputObject $Reply.Arguments -Depth 8 -Compress
        $message.tool_calls = @([ordered]@{ index = 0; id = "call_$Number"; type = 'function'; function = [ordered]@{ name = $Reply.Tool; arguments = $arguments } })
        $reason = 'tool_calls'
    } else {
        $message.content = $Reply.Text
        $reason = 'stop'
    }
    $id = "kestrel-upgrade-$Number"
    if (-not $Stream) {
        $body = [ordered]@{ id = $id; object = 'chat.completion'; model = $UpgradeTestModel; choices = @([ordered]@{ index = 0; message = $message; finish_reason = $reason }) }
        return ConvertTo-Json -InputObject $body -Depth 10 -Compress
    }
    $chunk = {
        param($Delta, $Finish)
        ConvertTo-Json -InputObject ([ordered]@{ id = $id; object = 'chat.completion.chunk'; model = $UpgradeTestModel; choices = @([ordered]@{ index = 0; delta = $Delta; finish_reason = $Finish }) }) -Depth 10 -Compress
    }
    "data: $(& $chunk $message $null)`n`ndata: $(& $chunk ([ordered]@{}) $reason)`n`ndata: [DONE]`n`n"
}

# What of the test's memory a request's text (Get-UpgradeRequestTexts, joined) holds: the active route's line, by its
# 'tap "Views"' (Routes), the alias's value (Alias), and the whole fact, by the first and the last word of its value
# (Fact). Only these booleans are recorded, never the text.
function Get-UpgradeGuidanceMarks([string]$Text) {
    [pscustomobject]@{
        Routes = $Text -match ('tap\s+"' + [regex]::Escape($UpgradeTestTapLabel) + '"')
        Alias = $Text.Contains(($UpgradeTestAliasValue -replace '^contact ', ''))
        Fact = $Text.Contains('upgradefactstart') -and $Text.Contains('upgradefactend')
    }
}

# One of the stub's record lines as an object: Path, Authorized, Kind ('models', 'agent', 'routine', 'audit', 'other',
# 'unreadable', or $null for a path that the stub does not serve and for an incomplete request), Reply (the tool or
# 'text'), the guidance marks Routes, Alias and Fact, and for a routine's request the tools of its recorded Steps.
# $null for a line that is no record.
function ConvertFrom-UpgradeStubRecord([string]$Line) {
    if ($Line -notmatch '^request ') { return $null }
    $field = { param($Name) if ($Line -match "\b$Name=(\S+)") { $Matches[1] } else { $null } }
    $path = & $field 'path'
    $steps = & $field 'steps'
    [pscustomobject]@{
        Path = $path
        Authorized = (& $field 'authorized') -eq 'True'
        Kind = if ($path -eq '/v1/models') { 'models' } else { & $field 'kind' }
        Reply = & $field 'reply'
        Routes = (& $field 'routes') -eq 'True'
        Alias = (& $field 'alias') -eq 'True'
        Fact = (& $field 'fact') -eq 'True'
        Steps = if ($steps) { @($steps -split ',') } else { @() }
    }
}

# The stub's record so far, from its lines: Total, the number of connections, whole requests or not; Authorized, the
# number of requests for the model list that carried the test key; Chats, the requests of the chat model; and Records,
# each connection as ConvertFrom-UpgradeStubRecord reads it, in their order.
function Measure-UpgradeStubRequest([string[]]$Lines) {
    $records = @($Lines | ForEach-Object { ConvertFrom-UpgradeStubRecord "$_" } | Where-Object { $_ })
    [pscustomobject]@{
        Total = $records.Count
        Authorized = @($records | Where-Object { $_.Kind -eq 'models' -and $_.Authorized }).Count
        Chats = @($records | Where-Object { $_.Path -eq '/v1/chat/completions' }).Count
        Records = $records
    }
}

# A message for each thing that the stub's records (Measure-UpgradeStubRequest) show wrong about the update: $Before was
# taken before the update, $Read after the new release's data was read, $RefreshBase right before the profile's refresh
# of its models and $Refresh after it. The network log's entry must be the old release's, so the new release must not
# reach the stub before its log is read; and the refresh must carry the profile's key, which shows that the credential
# and its Keystore key survived.
function Get-UpgradeRequestChange($Before, $Read, $RefreshBase, $Refresh) {
    if ($Read.Total -ne $Before.Total) {
        "network log: the new release reached the stub before its log was read (connections: $($Read.Total - $Before.Total)), so the entry may be its own"
    }
    if ($Refresh.Authorized -le $RefreshBase.Authorized) { 'key: the refresh after the update did not carry the profile''s key' }
}

# Test mode as the home page in a 'uiautomator dump' shows it: 'on', 'off', or 'unknown' when it shows neither. Since 1.3.2
# the page's Safety entry reads 'Standard, test mode on'; an older release's reads 'Test mode is on'.
function Get-UpgradeTestMode([string[]]$Dump) {
    $modes = @($Dump | ForEach-Object {
        if ($_ -cmatch 'text="(?:Test mode is|(?:Standard|Relaxed|Full-auto), test mode) (on|off)"') { $Matches[1] }
    } | Sort-Object -Unique)
    if ($modes.Count -eq 1) { $modes[0] } else { 'unknown' }
}

function Test-UpgradeFilesOff([string]$Dump) {
    $texts = @(Get-UiDumpNodes $Dump | ForEach-Object { $_.GetAttribute('text') })
    $texts -ccontains 'Files on this phone' -and $texts -ccontains 'Off: Kestrel has no file tools.'
}

function Get-UpgradeInstallerButton([string]$Dump) {
    foreach ($node in Get-UiDumpNodes $Dump) {
        if ($node.GetAttribute('package') -match '^com\.(google\.)?android\.packageinstaller$' -and
            $node.GetAttribute('enabled') -eq 'true' -and $node.GetAttribute('text') -eq 'Update') {
            return Get-UiNodeCentre -Dump $node.OuterXml -Text 'Update'
        }
    }
}

function Test-UpgradeNoPermissionPage([string]$Log) {
    $starts = @($Log -split '\r?\n' | Where-Object { $_ -match '\bSTART u\d+ \{' })
    [bool]($starts -match 'cmp=dev\.kestrel/(?:dev\.kestrel)?\.app\.MainActivity\b') -and
        -not ($starts -match 'act=android\.settings\.|cmp=com\.android\.(?:settings|permissioncontroller)/|cmp=com\.google\.android\.permissioncontroller/')
}

function Get-UpgradeNetworkAccess([string]$Dump) {
    $checked = @(Get-UiDumpNodes $Dump | Where-Object {
        $_.GetAttribute('checked') -eq 'true' -and $_.SelectSingleNode('node[@class="android.widget.RadioButton"]')
    })
    if ($checked.Count -ne 1) { return 'unknown' }
    $labels = $checked[0].SelectNodes('node[@text="Restricted" or @text="Full"]')
    if ($labels.Count -eq 1) { $labels[0].GetAttribute('text') } else { 'unknown' }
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

# The SHA-256 digest of the certificate that both APKs of the test must carry alone (-Signer): Kestrel's release key for
# a release, or this computer's debug key in a rehearsal (Get-DebugCertificateDigest).
function Get-UpgradeSignerDigest([ValidateSet('Release', 'Debug')][string]$Signer) {
    if ($Signer -eq 'Release') { return $ReleaseCertificateDigest }
    Get-DebugCertificateDigest
}

# Whether 'apksigner verify --print-certs' names exactly one signer, the certificate whose SHA-256 digest is $Digest:
# Kestrel's release key ($ReleaseCertificateDigest) for a release, or this computer's debug key in a rehearsal.
function Test-SoleSigner([string[]]$Certificates, [string]$Digest) {
    $signers = @($Certificates | Where-Object { $_ -match '^Signer #\d+ certificate DN:' }).Count
    $signers -eq 1 -and @($Certificates) -contains "Signer #1 certificate SHA-256 digest: $Digest"
}

# The SHA-256 digest of a certificate, in lower case without colons, from the lines of 'keytool -list -v'; $null when
# they name none.
function ConvertFrom-KeytoolDigest([string[]]$Lines) {
    foreach ($line in $Lines) {
        if ($line -match '^\s*SHA256:\s*([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){31})\s*$') { return $Matches[1].Replace(':', '').ToLowerInvariant() }
    }
    $null
}

# The SHA-256 digest of the certificate of this computer's debug key (Get-DebugSigningEnvironment), which a rehearsal's
# APKs carry.
function Get-DebugCertificateDigest {
    $signing = Get-DebugSigningEnvironment
    $keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
    $list = Invoke-TimedProcess -FilePath $keytool -ArgumentList '-list', '-v', '-keystore', $signing.KESTREL_KEYSTORE, '-alias', $signing.KESTREL_KEY_ALIAS, '-storepass', $signing.KESTREL_KEYSTORE_PASSWORD -TimeoutSeconds 60
    $digest = if ($list.Completed -and $list.ExitCode -eq 0) { ConvertFrom-KeytoolDigest @("$($list.Output)" -split '\r?\n') } else { $null }
    if (-not $digest) { throw "keytool named no SHA-256 digest of the debug key in $($signing.KESTREL_KEYSTORE)." }
    $digest
}

# Whether the file $Apk has the SHA-256 hash that its release's hash file ($HashFile, 'sha256sum' output: the hash, then
# the file's name) names.
function Test-ApkHash([string]$Apk, [string]$HashFile) {
    $named = "$((Get-Content -LiteralPath $HashFile -TotalCount 1))".Trim() -split '\s+' | Select-Object -First 1
    $named -and (Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash.ToLowerInvariant() -ceq $named.ToLowerInvariant()
}

# A tool of the Android SDK's build tools that the test and its rehearsal use, such as aapt2.exe or apksigner.bat.
function Get-UpgradeBuildTool([string]$Name) { Join-Path $env:ANDROID_HOME "build-tools\36.0.0\$Name" }

# Writes a copy of $Apk to $Destination, signed with this computer's debug key alone in place of its own signer, as a
# rehearsal's old release: the published APK's code and resources, with the signer of the rehearsal's new release.
function New-DebugSignedCopy([string]$Apk, [string]$Destination) {
    $signing = Get-DebugSigningEnvironment
    $arguments = @('sign', '--ks', $signing.KESTREL_KEYSTORE, '--ks-pass', "pass:$($signing.KESTREL_KEYSTORE_PASSWORD)",
        '--ks-key-alias', $signing.KESTREL_KEY_ALIAS, '--key-pass', "pass:$($signing.KESTREL_KEY_PASSWORD)", '--out', $Destination, $Apk)
    $call = Invoke-TimedProcess -FilePath (Get-UpgradeBuildTool 'apksigner.bat') -ArgumentList $arguments -TimeoutSeconds 300
    if (-not $call.Completed -or $call.ExitCode -ne 0) { throw "apksigner could not sign a copy of $Apk with the debug key." }
}

# Whether a 'uiautomator dump' of the Providers page names the test profile's two models. The page shows them as one line
# of the profile's summary, a text of several lines (Test-UiTextLine). Since 1.3.2 the line calls them everyday and stronger;
# an older release's says lightweight and versatile.
function Test-UpgradeModelsShown([string]$Dump) {
    (Test-UiTextLine -Dump $Dump -Line "Everyday: $UpgradeTestModel. Stronger: $UpgradeTestModel.") -or
        (Test-UiTextLine -Dump $Dump -Line "Lightweight: $UpgradeTestModel. Versatile: $UpgradeTestModel.")
}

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
# its label. A text outside such a node, as a heading or a card, names no field. With $Last, the last such field of the
# dump, as the field of a new entry below cards whose fields have the same label. Returns the field's centre (X and Y),
# whether it has the focus (Focused) and the text that it holds (Text); $null when no field has that label, or when the
# dump is not XML. A dump can hold the owner's notifications, so this only searches it and never prints it.
function Find-UpgradeField([string]$Dump, [string]$Label, [switch]$Last) {
    $found = $null
    foreach ($field in @(Get-UpgradeEditableNodes $Dump)) {
        $labelled = $field.GetAttribute('hint') -ceq $Label -or
            @($field.SelectNodes('.//node') | Where-Object { $_.GetAttribute('text') -ceq $Label }).Count -gt 0
        if ($labelled) {
            $place = ConvertTo-UpgradeField $field
            if ($place) { $found = $place }
            if ($found -and -not $Last) { return $found }
        }
    }
    $found
}

# The editable field of a 'uiautomator dump' that has the focus, which takes the keys that the test types, as
# Find-UpgradeField gives it: also when a field that has grown with its text no longer shows its label. $null when no
# field has the focus, or when the dump is not XML. Like Find-UpgradeField, it only searches the dump.
function Find-UpgradeFocusedField([string]$Dump) {
    foreach ($field in @(Get-UpgradeEditableNodes $Dump)) {
        if ($field.GetAttribute('focused') -eq 'true') { return ConvertTo-UpgradeField $field }
    }
    $null
}

# The nodes of the class android.widget.EditText of a 'uiautomator dump', as which uiautomator shows Compose's
# OutlinedTextField; none when the dump is not XML.
function Get-UpgradeEditableNodes([string]$Dump) {
    $xml = New-Object System.Xml.XmlDocument
    try { $xml.LoadXml($Dump) } catch { return }
    $xml.SelectNodes("//node[@class='android.widget.EditText']")
}

# An editable node's centre (X and Y), whether it has the focus (Focused) and its text (Text); $null without bounds.
function ConvertTo-UpgradeField($Node) {
    if ($Node.GetAttribute('bounds') -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { return $null }
    [pscustomobject]@{
        X = [int][math]::Floor(([int]$Matches[1] + [int]$Matches[3]) / 2)
        Y = [int][math]::Floor(([int]$Matches[2] + [int]$Matches[4]) / 2)
        Focused = $Node.GetAttribute('focused') -eq 'true'
        Text = $Node.GetAttribute('text')
    }
}

# The arguments of 'adb shell input swipe' that scroll the page of a 'uiautomator dump' towards its end: up the middle
# of its largest scrollable node, from 80 % of its height to 20 %. A swipe at fixed places of the screen can start on a
# soft keyboard, which shows below a page that a focused field has made shorter, and type there. $null when the dump
# has no scrollable node, or is not XML. Like Find-UpgradeField, it only searches the dump.
function Get-UpgradeScrollSwipe([string]$Dump) {
    $xml = New-Object System.Xml.XmlDocument
    try { $xml.LoadXml($Dump) } catch { return $null }
    $largest = $null
    foreach ($node in @($xml.SelectNodes("//node[@scrollable='true']"))) {
        if ($node.GetAttribute('bounds') -notmatch '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') { continue }
        $box = [pscustomobject]@{ Left = [int]$Matches[1]; Top = [int]$Matches[2]; Right = [int]$Matches[3]; Bottom = [int]$Matches[4] }
        $area = ($box.Right - $box.Left) * ($box.Bottom - $box.Top)
        if (-not $largest -or $area -gt $largest.Area) { $largest = [pscustomobject]@{ Box = $box; Area = $area } }
    }
    if (-not $largest) { return $null }
    $box = $largest.Box
    $x = [int][math]::Floor(($box.Left + $box.Right) / 2)
    $height = $box.Bottom - $box.Top
    @("$x", "$($box.Top + [int][math]::Floor($height * 0.8))", "$x", "$($box.Top + [int][math]::Floor($height * 0.2))")
}

# The text of the Customizations screen's Review tab in a 'uiautomator dump', which names the number of what waits there
# ('Review (2)'); $null when the dump shows no such tab, or is not XML. Like Find-UpgradeField, it only searches the dump.
function Find-UpgradeReviewTab([string]$Dump) {
    @(Get-UiDumpNodes @($Dump) | ForEach-Object { $_.GetAttribute('text') } | Where-Object { $_ -cmatch '^Review \(\d+\)$' }) | Select-Object -First 1
}

# Whether a 'uiautomator dump' shows the suggestion of the route line that both runs of the fixture task proposed, the
# active route (Get-UpgradeRoute), in the question that its card shows (MemoryTexts.suggestion of a route): the question,
# then the line that Accept writes, '- <route>', with the app's version and the phone's language after it in brackets
# when the route has them. A dump can hold the owner's notifications, so this only searches it and never prints it.
function Test-UpgradeRouteSuggestion([string]$Dump) {
    $pattern = '^Should I add this line under "Routes" in .+\? - ' + [regex]::Escape((Get-UpgradeRoute $UpgradeTestTapLabel)) + '( \([^()]*\))?$'
    @(Get-UiDumpNodes @($Dump) | Where-Object { $_.GetAttribute('text') -cmatch $pattern }).Count -gt 0
}

# Whether 'dumpsys window windows' ($WindowDump, its lines) lists the window of the old release's question card, which
# 1.1.0's QuestionCard names "Kestrel question" (CARD_TITLE). The card is an accessibility overlay, which 'uiautomator
# dump' leaves out of the screen's description, so its window shows that the routine offer waits for its answer.
function Test-UpgradeQuestionCard([string[]]$WindowDump) {
    @($WindowDump | Where-Object { $_ -match '\bWindow\{[0-9a-f]+ u\d+ Kestrel question\}' }).Count -gt 0
}

# The window that has the focus in 'dumpsys window' ($WindowDump, its lines): an activity as '<package>/<class>', or a
# window's title; $null when none has it. A 'uiautomator dump' while Kestrel's agent runs would turn Kestrel's
# accessibility service off for its time (docs\testing.md, the device tests' UiAutomation), so the test reads Android's
# window list then.
function Get-UpgradeFocusedActivity([string[]]$WindowDump) {
    foreach ($line in $WindowDump) {
        if ($line -match '\bmCurrentFocus=Window\{\S+ u\d+ ([^}]+)\}') { return $Matches[1] }
    }
    $null
}

# Whether the fixture's Views page is the window in front in 'dumpsys window' ($WindowDump, its lines).
function Test-UpgradeViewsInFront([string[]]$WindowDump) { (Get-UpgradeFocusedActivity $WindowDump) -ceq $UpgradeTestViewsActivity }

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

# The data that the test makes in the old release $From for the new release $To (version names), by the old release's
# version: 'memory', 1.1.x's memory, which 1.2.0 and every later release convert at their first start (plan R3); or
# 'customizations', the customizations of 1.2.x through 1.9.0, which every later release keeps as they are (plan R4). $null for any other
# pair, and when $To is not newer than $From: a release that follows another version first teaches the test the data of
# that version.
function Get-UpgradeScenario([string]$From, [string]$To) {
    $parse = { param($Name) if ($Name -match '^(\d+)\.(\d+)\.(\d+)$') { [version]$Name } else { $null } }
    $old = & $parse $From
    $new = & $parse $To
    if ($null -eq $old -or $null -eq $new -or $new -le $old -or $old.Major -ne 1) { return $null }
    if ($old.Minor -eq 1 -and $new -ge [version]'1.2.0') { return 'memory' }
    if ($old -ge [version]'1.2.0' -and $old -le [version]'1.9.0') { return 'customizations' }
    $null
}

# The nodes of several 'uiautomator dump's of one scrolled page, as XML nodes; a dump that is not XML gives none.
function Get-UiDumpNodes([string[]]$Dumps) {
    foreach ($dump in $Dumps) {
        $xml = New-Object System.Xml.XmlDocument
        try { $xml.LoadXml($dump) } catch { continue }
        @($xml.SelectNodes('//node'))
    }
}

# Whether the network log, read as the dumps of its scrolled screens from its top to its end, shows the entry of the
# profile's check ($UpgradeTestLogEntry). The log shows the newest entry first, so after the old release's tasks the
# entry is far below its first screen.
function Test-UpgradeLogEntry([string[]]$Dumps) {
    @(Get-UiDumpNodes $Dumps | Where-Object { $_.GetAttribute('text') -ceq $UpgradeTestLogEntry }).Count -gt 0
}

# The text of the first row of the network log's page in a 'uiautomator dump' that stands for the requests for a
# profile's models, whose single requests show only after a tap on it; $null when the dump shows none, as an older
# release's page never does, which lists every request.
function Find-UpgradeModelsRow([string]$Dump) {
    @(Get-UiDumpNodes @($Dump) | ForEach-Object { $_.GetAttribute('text') } |
        Where-Object { $_ -cmatch '^Your AI provider''s list of models: \d+ requests?$' }) | Select-Object -First 1
}

# Whether a node in any screen of the page has a text that holds $Text, as a card's or a transcript's text holds Kestrel's
# sentence among others. A dump can hold the owner's notifications, so this only searches it and never prints it.
function Test-UiTextHeld([string[]]$Dump, [string]$Text) {
    @(Get-UiDumpNodes $Dump | Where-Object { $_.GetAttribute('text').Contains($Text) }).Count -gt 0
}

# What the old release's Memory page (1.1.0's MemoryPage), read as the dumps of its scrolled screens, shows of the test's
# memory: the fact by its key and its whole value of two lines (Fact), the alias by its key and its mark (Alias), the
# route notes in their path form, in any letter case of the fixture's check box, the active one without the mark of a
# note that only one task found and the waiting one with it (ActiveRoute, WaitingRoute), and the routine by its name
# (Routine); with the tools of the steps that the old release recorded for the routine, as its model request listed them
# (RecordedSteps, Get-UpgradeRecordedSteps).
function Get-UpgradeOldMemory([string[]]$Dumps, [string[]]$RecordedSteps) {
    $nodes = @(Get-UiDumpNodes $Dumps)
    $fields = @($nodes | Where-Object { $_.GetAttribute('class') -eq 'android.widget.EditText' })
    $new = 'new: not used until a second task finds the same route'
    # Whether the card of a note's field shows the mark of a note that only one task found.
    $marked = { param($Field) @($Field.ParentNode.SelectNodes('.//node') | Where-Object { $_.GetAttribute('text').Contains($new) }).Count -gt 0 }
    $route = { param($Path) @($fields | Where-Object { $_.GetAttribute('text') -ieq $Path }) }
    $active = @(& $route (Get-UpgradeRoute $UpgradeTestTapLabel))
    $waiting = @(& $route (Get-UpgradeRoute $UpgradeTestTapLabel -Waiting))
    [pscustomobject]@{
        Fact = @($nodes | Where-Object { $_.GetAttribute('text') -ceq $UpgradeTestFactKey }).Count -gt 0 -and
            @($fields | Where-Object { $_.GetAttribute('text') -ceq ((Get-UpgradeFactLines) -join "`n") }).Count -gt 0
        Alias = @($nodes | Where-Object { $_.GetAttribute('text') -ceq $UpgradeTestAliasKey }).Count -gt 0 -and
            @($nodes | Where-Object { $_.GetAttribute('text') -ceq 'Alias' }).Count -gt 0
        ActiveRoute = $active.Count -gt 0 -and -not @($active | Where-Object { & $marked $_ }).Count
        WaitingRoute = @($waiting | Where-Object { & $marked $_ }).Count -gt 0
        Routine = @($fields | Where-Object { $_.GetAttribute('text') -ceq $UpgradeTestRoutineName }).Count -gt 0
        RecordedSteps = @($RecordedSteps)
    }
}

# What the new release's activity log, in a dump of its page, shows of the conversion: how many entries are exactly its
# sentence for the test's memory (Sentences, Get-UpgradeConversionSentence), how many are a conversion's sentence of any
# counts (Moved, ConversionStart.sentence), and whether an entry says that a part of the memory saved before 1.2.0 did not
# move (ConversionStart.failed and .unreadable).
function Get-UpgradeConversionLog([string]$Dump) {
    $texts = @(Get-UiDumpNodes @($Dump) | ForEach-Object { $_.GetAttribute('text') })
    [pscustomobject]@{
        Sentences = @($texts | Where-Object { $_ -ceq (Get-UpgradeConversionSentence) }).Count
        Moved = @($texts | Where-Object { $_.StartsWith('Kestrel moved its memory into its store of customizations: ', [System.StringComparison]::Ordinal) }).Count
        Failed = @($texts | Where-Object { $_ -match '^Kestrel could not (move|read) the .* saved before 1\.2\.0' }).Count -gt 0
    }
}

# What the Customizations screen shows of the test's memory and customizations, from the dumps of its tabs, by the
# scenario (Get-UpgradeScenario): the Memory tab's facts (Facts), for 'memory' those saved before 1.2.0 with the private
# mark, and for 'customizations' the memory file's entries in their written form (Get-UpgradeMemoryFileEntries); the
# fixture app's instructions file on the Instructions tab (AppInstructions), the routine's skill folder on the Skills tab
# (Routine), and the folder's line with no folder (NoFolder).
function Get-UpgradeCustomizations([ValidateSet('memory', 'customizations')][string]$Scenario, [string[]]$Memory, [string[]]$Instructions, [string[]]$Skills) {
    $texts = { param($Dumps) @(Get-UiDumpNodes $Dumps | ForEach-Object { $_.GetAttribute('text') } | Where-Object { $_ }) }
    $memory = & $texts $Memory
    $facts = if ($Scenario -eq 'memory') {
        ($memory -ccontains 'Saved before 1.2.0') -and @($memory | Where-Object { $_.Contains("Kept only in Kestrel's encrypted store.") }).Count -gt 0
    } else {
        @(Get-UpgradeMemoryFileEntries | Where-Object { $memory -cnotcontains $_.Shown }).Count -eq 0
    }
    [pscustomobject]@{
        Facts = $facts
        AppInstructions = @(& $texts $Instructions | Where-Object { $_.Contains("instructions/apps/$UpgradeTestFixturePackage.instructions.md") }).Count -gt 0
        Routine = @(& $texts $Skills | Where-Object { $_.Contains((Get-UpgradeSkillName)) }).Count -gt 0
        NoFolder = $memory -ccontains 'Kestrel has no folder yet.'
    }
}

# The skill folder's name of the converted routine: its name in lower case, other characters as hyphens (spec 22.5.6).
function Get-UpgradeSkillName { ($UpgradeTestRoutineName.ToLowerInvariant() -replace '[^a-z0-9]+', '-').Trim('-') }

# A message for each piece of the test's memory that the old release's Memory page ($Before, Get-UpgradeOldMemory) does
# not show, and for a routine whose recorded steps are not $UpgradeTestRoutineSteps.
function Get-UpgradeOldMemoryChange($Before) {
    foreach ($name in 'Fact', 'Alias', 'ActiveRoute', 'WaitingRoute', 'Routine') {
        if (-not $Before.$name) { "memory: the old release's Memory page does not show the $($name.ToLowerInvariant()) that the test made" }
    }
    Get-UpgradeRecordingChange $Before.RecordedSteps
}

# A message for each of the test's customizations that the old release's Customizations screen does not show ($Before:
# Customizations, Get-UpgradeCustomizations of 'customizations'), and for a routine whose recorded steps (RecordedSteps)
# are not $UpgradeTestRoutineSteps.
function Get-UpgradeOldCustomizationsChange($Before) {
    $screen = $Before.Customizations
    if (-not $screen.Facts) { "customizations: the old release's Memory tab does not show the memory file's entries that the test saved" }
    if (-not $screen.AppInstructions) { "customizations: the old release's Instructions tab does not show the fixture app's instructions file of the accepted route" }
    if (-not $screen.Routine) { "customizations: the old release's Skills tab does not show the routine's skill" }
    if (-not $screen.NoFolder) { "customizations: the old release's folder line does not say that Kestrel has no folder" }
    Get-UpgradeRecordingChange $Before.RecordedSteps
}

# A message when the tools of the steps that the old release recorded for the routine, as its model request listed them
# (Get-UpgradeRecordedSteps), are not $UpgradeTestRoutineSteps.
function Get-UpgradeRecordingChange([string[]]$RecordedSteps) {
    if ((@($RecordedSteps) -join ',') -cne ($UpgradeTestRoutineSteps -join ',')) {
        "routine: the old release recorded its steps as $(@($RecordedSteps) -join ', '), not $($UpgradeTestRoutineSteps -join ', ')"
    }
}

# Whether Android's resolution of the fixture app's launcher intent ('cmd package resolve-activity --brief', whose last
# line names the component) is the test's entry, which lands on the Views page ($UpgradeTestFixtureEntry).
function Test-UpgradeFixtureEntry([string[]]$Resolved) { "$(@($Resolved | Where-Object { $_.Trim() }) | Select-Object -Last 1)".Trim() -ceq $UpgradeTestFixtureEntry }

# A message for each thing that the new release shows wrong of the test's memory or customizations ($After), by the
# scenario (Get-UpgradeScenario): Conversion and Restarted (Get-UpgradeConversionLog after the first start and after a
# second one: for 'memory' the one conversion of the test's memory, and for 'customizations' none, because the
# customizations of 1.2.x are in the store already), Customizations (Get-UpgradeCustomizations), Guidance (the stub's record
# of the first request of the task that names the app, the alias and the fact), Replayed (whether the routine's phrasing
# brought up the fixture's Views page and the transcript's sentence of the routine's run) and ReplayRequests (the chat
# requests during it).
function Get-UpgradeNewMemoryChange($After, [Parameter(Mandatory = $true)][ValidateSet('memory', 'customizations')][string]$Scenario) {
    if ($Scenario -eq 'memory') {
        if ($After.Conversion.Sentences -ne 1) { "conversion: the activity log holds $($After.Conversion.Sentences) entries '$(Get-UpgradeConversionSentence)', not 1" }
        elseif ($After.Conversion.Moved -ne 1) { "conversion: the activity log holds $($After.Conversion.Moved) entries of a conversion, not 1" }
    } elseif ($After.Conversion.Moved -ne 0) { "conversion: the activity log holds $($After.Conversion.Moved) entries of a conversion, not 0" }
    if ($After.Conversion.Failed -or $After.Restarted.Failed) { 'conversion: the activity log says that a part of the memory did not move' }
    if ($Scenario -eq 'memory') {
        if ($After.Restarted.Sentences -ne 1) { "conversion: after a second start the activity log holds $($After.Restarted.Sentences) entries of the conversion, not 1" }
    } elseif ($After.Restarted.Moved -ne 0) { "conversion: after a second start the activity log holds $($After.Restarted.Moved) entries of a conversion, not 0" }
    $screen = $After.Customizations
    if (-not $screen.Facts) {
        if ($Scenario -eq 'memory') { 'customizations: the Memory tab does not show the private facts saved before 1.2.0' }
        else { "customizations: the Memory tab does not show the memory file's entries that the test saved" }
    }
    if (-not $screen.AppInstructions) { "customizations: the Instructions tab does not show the fixture app's instructions file" }
    if (-not $screen.Routine) { "customizations: the Skills tab does not show the routine's skill" }
    if (-not $screen.NoFolder) { 'customizations: the folder line does not say that Kestrel has no folder' }
    if (-not $After.Guidance) { 'guidance: the task that names the fixture app, the alias and the fact sent no request' }
    else {
        if (-not $After.Guidance.Routes) { "guidance: the first request of the task that names the fixture app holds no line of its routes" }
        if (-not $After.Guidance.Alias) { 'guidance: the first request of the task that names the alias does not hold its value' }
        if (-not $After.Guidance.Fact) { 'guidance: the first request of the task that names the fact does not hold its whole value' }
    }
    if (-not $After.Replayed) { 'routine: its phrasing did not replay it to the Views page' }
    if ($After.ReplayRequests -gt 0) { "routine: its replay sent $($After.ReplayRequests) requests to the model" }
}
