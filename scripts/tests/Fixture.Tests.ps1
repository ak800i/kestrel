[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Kestrel.ps1"
    . "$PSScriptRoot\..\lib\Fixture.ps1"
}

Describe 'Converting an A71 recording' {
    BeforeEach {
        $raw = Join-Path $TestDrive 'screen.xml'
        $out = Join-Path $TestDrive "$([guid]::NewGuid()).xml"
        $rules = Join-Path $TestDrive 'app.json'
        [IO.File]::WriteAllText($rules, @'
{
 "packages":["example.clock"],
 "nodes":[
  {"id":"card","class":"Card","parent":"","text":["Alarm"],"description":["{time}, {days}, {date}, {label}"]},
  {"id":"label","class":"Name","parent":"card","text":["{label}","{marker}"]},
  {"id":"time","class":"Time","parent":"card","text":["{time}"]}
 ]
}
'@)
        $source = @'
<hierarchy extra="private"><node package="example.clock" class="Card" resource-id="card" index="0" bounds="[1,2][3,4]" clickable="true" extra="private" text="Alarm" content-desc="16:25, Mon Tue, 2027-02-21, private">
 <node package="example.clock" class="Name" resource-id="label" text="private"/>
 <node package="example.clock" class="Name" resource-id="label" text="run-7"/>
 <node package="example.clock" class="Time" resource-id="time" text="16:25"/>
 <node package="foreign" class="Name" resource-id="label" text="private" content-desc="private"/>
</node></hierarchy>
'@
        function Convert-Sample([string]$InputXml) {
            [IO.File]::WriteAllText($raw, $InputXml)
            ConvertTo-Fixture -Path $raw -Marker run-7 -Allowlist $rules -Out $out
        }
    }

    It 'keeps only app words, the exact marker and structural attributes, replacing typed fields' {
        $result = Convert-Sample $source
        $result.Kept | Should -Be 2
        $result.Replaced | Should -Be 3
        $result.Emptied | Should -Be 2
        $xml = [IO.File]::ReadAllText($out)
        $xml | Should -Not -Match 'private|extra|foreign|16:25|2027|Mon Tue'
        $card = ([xml]$xml).hierarchy.node
        $card.text | Should -BeExactly 'Alarm'
        $card.'content-desc' | Should -BeExactly '08:00, Wed, 2030-01-01, Example'
        $card.node[1].text | Should -BeExactly 'run-7'
        $card.clickable | Should -BeExactly 'true'
        $card.bounds | Should -BeExactly '[1,2][3,4]'
    }

    It 'replaces a whole sentence only in the label slot and empties foreign node text' {
        $null = Convert-Sample ($source.Replace('private', 'a private sentence').Replace('package="foreign"', 'package="example.clock.private"'))
        [IO.File]::ReadAllText($out) | Should -Not -Match 'private'
        ([xml][IO.File]::ReadAllText($out)).hierarchy.node.node[0].text | Should -BeExactly 'Example'
    }

    It 'keeps only the existence of an unmarked alarm even when its fields are allowed' {
        $app = 'com.sec.android.app.clockpackage'
        $id = "$app`:id/alarm_list_cardView"
        $json = [IO.File]::ReadAllText($rules).Replace('example.clock', $app).Replace('"card"', "`"$id`"")
        [IO.File]::WriteAllText($rules, $json)
        $sample = $source.Replace('example.clock', $app).Replace('"card"', "`"$id`"").Replace('run-7', 'Kabcdef1').Replace('clickable="true"', 'checked="true"')
        $null = Convert-Sample $sample
        [IO.File]::ReadAllText($out).Trim() | Should -BeExactly "<hierarchy><node resource-id=`"$id`" /></hierarchy>"
    }

    It 'drops an opaque subtree including the next alarm summary and its bounds' {
        [IO.File]::WriteAllText($rules, [IO.File]::ReadAllText($rules).Replace('"id":"card"', '"id":"card","opaque":true'))
        $null = Convert-Sample $source
        [IO.File]::ReadAllText($out).Trim() | Should -BeExactly '<hierarchy><node resource-id="card" /></hierarchy>'
    }

    It 'retains allowed fields for just the one card with the exact run label in its own name node' {
        $app = 'com.sec.android.app.clockpackage'
        $id = "$app`:id/alarm_list_cardView"
        $label = "$app`:id/alarm_item_name"
        $json = [IO.File]::ReadAllText($rules).Replace('example.clock', $app).Replace('"card"', "`"$id`"").Replace('"id":"label"', "`"id`":`"$label`"")
        [IO.File]::WriteAllText($rules, $json)
        $body = "<node package=`"$app`" resource-id=`"$id`" class=`"Card`" checked=`"true`"><node package=`"$app`" class=`"Name`" resource-id=`"$label`" text=`"K123abcdA`"/></node>"
        $xml = [xml]("<hierarchy>" + $body + $body.Replace('K123abcdA','xK123abcdA') + $body.Replace('K123abcdA','K123abcdB') + '</hierarchy>')
        $null = ConvertTo-Fixture -Tree $xml -Marker K123abcdA -Allowlist $rules -Out $out
        $cards = ([xml][IO.File]::ReadAllText($out)).hierarchy.node
        $cards[0].node.text | Should -BeExactly 'K123abcdA'
        foreach ($i in 1,2) {
            $cards[$i].HasChildNodes | Should -BeFalse
            $cards[$i].Attributes.Count | Should -Be 1
        }
    }

    It 'keeps launcher tab names without keeping the current timer' {
        $tree = [xml]@'
<hierarchy><node class="android.widget.RelativeLayout" package="com.sec.android.app.clockpackage">
 <node class="android.widget.LinearLayout" package="com.sec.android.app.clockpackage" content-desc="Timer"/>
</node></hierarchy>
'@
        $null = ConvertTo-Fixture -Tree $tree -Allowlist "$PSScriptRoot\..\lib\fixtures\samsung-clock.json" -Out $out
        ([xml][IO.File]::ReadAllText($out)).hierarchy.node.node.'content-desc' | Should -BeExactly 'Timer'
    }

    It 'scrubs the recorded one-time alarm and leaves another card as existence only' {
        $app = 'com.sec.android.app.clockpackage'
        $tree = [xml]@"
<hierarchy><node package="$app" class="android.widget.FrameLayout" resource-id="$app`:id/alarm_list_cardView">
 <node package="$app" class="android.view.ViewGroup" resource-id="$app`:id/alarm_list_item" content-desc="K123abcdA, 13 , Tomorrow, 4 February, on, Double tap to edit.">
  <node package="$app" class="android.widget.TextView" resource-id="$app`:id/alarm_list_alarm_name" text="K123abcdA"/>
  <node package="$app" class="android.widget.TextView" resource-id="$app`:id/alarm_item_time" text="13:00" content-desc="13 "/>
  <node package="$app" class="android.widget.Switch" resource-id="$app`:id/alarm_onoff_switch" checked="true" content-desc="K123abcdA, 13 , Tomorrow, 4 February"/>
 </node>
</node><node package="$app" class="android.widget.FrameLayout" resource-id="$app`:id/alarm_list_cardView" checked="true" text="private"/></hierarchy>
"@
        $null = ConvertTo-Fixture -Tree $tree -Marker K123abcdA -Allowlist "$PSScriptRoot\..\lib\fixtures\samsung-clock.json" -Out $out
        $fixture = [IO.File]::ReadAllText($out)
        $fixture | Should -Not -Match 'private|13:00|4 February'
        $fixture | Should -Match 'K123abcdA'
        ([xml]$fixture).hierarchy.node[1].Attributes.Count | Should -Be 1
    }

    It 'normalizes the recorded uppercase switch and the check box suffix without copying the ring date' {
        $rulesPath = "$PSScriptRoot\..\lib\fixtures\samsung-clock.json"
        $app = 'com.sec.android.app.clockpackage'
        $tree = [xml]@"
<hierarchy><node package="$app" class="android.widget.FrameLayout" resource-id="$app`:id/alarm_list_cardView">
 <node package="$app" class="android.view.ViewGroup" resource-id="$app`:id/alarm_list_item" content-desc="K123abcdA, 13 , Tomorrow, 4 February, ON, Double tap to edit.">
  <node package="$app" class="android.widget.TextView" resource-id="$app`:id/alarm_list_alarm_name" text="K123abcdA"/>
  <node package="$app" class="android.widget.CheckBox" resource-id="$app`:id/alarmListCheckBox" checked="true" content-desc="K123abcdA, 13 , Tomorrow, 4 February Off"/>
 </node>
</node></hierarchy>
"@
        $null = ConvertTo-Fixture -Tree $tree -Marker K123abcdA -Allowlist $rulesPath -Out $out
        $fixture = [IO.File]::ReadAllText($out)
        $fixture | Should -Not -Match '4 February'
        $fixture | Should -Match '3 February Off'
    }

    It 'keeps the selection count instead of a next-alarm heading only on the verified selection screen' {
        $rulesPath = "$PSScriptRoot\..\lib\fixtures\samsung-clock.json"
        $app = 'com.sec.android.app.clockpackage'
        $xml = @"
<hierarchy><node package="$app" class="android.widget.LinearLayout" resource-id="$app`:id/collapsing_appbar_title_layout">
 <node package="$app" class="android.widget.LinearLayout" resource-id="$app`:id/alarm_app_bar_text">
  <node package="$app" class="android.widget.TextView" resource-id="$app`:id/alarm_app_bar_title" text="1 selected"/>
 </node>
</node></hierarchy>
"@
        $config = Get-Content $rulesPath -Raw | ConvertFrom-Json
        $config.nodes | Where-Object id -eq "$app`:id/collapsing_appbar_title_layout" | ForEach-Object { $_.parent = '' }
        [IO.File]::WriteAllText($rules, ($config | ConvertTo-Json -Depth 8))
        $null = ConvertTo-Fixture -Tree ([xml]$xml) -Marker K123abcdA -Allowlist $rules -Out $out
        [IO.File]::ReadAllText($out) | Should -Match '1 selected'
        $null = ConvertTo-Fixture -Tree ([xml]$xml.Replace('1 selected', 'private')) -Marker K123abcdA -Allowlist $rules -Out $out
        [IO.File]::ReadAllText($out) | Should -Not -Match 'private|alarm_app_bar_title'
    }

    It 'rejects <Old> outside its rule and writes nothing' -ForEach @(
        @{ Old = 'text="Alarm"'; New = 'text="Alarm private"' }
        @{ Old = '16:25, Mon Tue'; New = 'private time' }
        @{ Old = 'resource-id="time"'; New = 'resource-id="time-private"' }
        @{ Old = 'class="Card"'; New = 'class="Card private"' }
        @{ Old = '[1,2][3,4]'; New = '16:25' }
        @{ Old = 'index="0"'; New = 'index="0 private"' }
        @{ Old = 'clickable="true"'; New = 'clickable="true private"' }
        @{ Old = 'text="16:25"'; New = 'text="a private sentence"' }
        @{ Old = 'class="Name"'; New = 'class="Time"' }
    ) {
        { Convert-Sample ($source.Replace($Old, $New)) } | Should -Throw '*fixture rule*'
        Test-Path -LiteralPath $out | Should -BeFalse
    }
}

Describe 'The lifetime of an A71 recording' {
    BeforeEach {
        $root = Join-Path $TestDrive 'a71-raw'
        $folder = Join-Path $root 'current'
        Mock Get-RawRoot { $root }
    }

    It 'clears abandoned recordings before saving and removes the new one on <_>' -ForEach 'success', 'error' {
        $old = New-Item -ItemType Directory -Path (Join-Path $root 'previous') -Force
        $mode = $_
        $saved = [Collections.Generic.List[bool]]::new()
        try {
            Invoke-RawRecording -Folder $folder -Record {
                $saved.Add(-not (Test-Path -LiteralPath $old.FullName))
                [IO.File]::WriteAllText((Join-Path $folder 'capture.xml'), 'synthetic')
                if ($mode -eq 'error') { throw 'fake adb failed' }
            }
            $mode | Should -Be 'success'
        } catch {
            $_.Exception.Message | Should -BeExactly 'fake adb failed'
            $mode | Should -Be 'error'
        }
        $saved | Should -Be @($true)
        Test-Path -LiteralPath $folder | Should -BeFalse
    }

    It 'unwinds the recording when the pipeline is stopped like Ctrl+C' {
        $shell = [PowerShell]::Create()
        try {
            $null = $shell.AddScript({
                param($Library, $Folder)
                . $Library
                function Get-RawRoot([string]$Path) { [IO.Path]::GetDirectoryName($Path) }
                Invoke-RawRecording -Folder $Folder -Record {
                    [IO.File]::WriteAllText((Join-Path $Folder 'capture.xml'), 'synthetic')
                    Start-Sleep -Seconds 30
                }
            }).AddArgument("$PSScriptRoot\..\lib\Fixture.ps1").AddArgument($folder)
            $job = $shell.BeginInvoke()
            $until = [datetime]::UtcNow.AddSeconds(10)
            while (-not $job.IsCompleted -and -not (Test-Path (Join-Path $folder 'capture.xml')) -and [datetime]::UtcNow -lt $until) { Start-Sleep -Milliseconds 50 }
            Test-Path (Join-Path $folder 'capture.xml') | Should -BeTrue
            $shell.Stop()
            Test-Path $folder | Should -BeFalse
        } finally { $shell.Dispose() }
    }

    It 'removes the recording after a watched child dies by force' {
        Mock Assert-DeviceHost {}
        Mock Use-KestrelToolchain {}
        Mock Start-WatchedRun {
            $child = Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList '-NoProfile', '-Command', "New-Item -ItemType Directory -Path '$folder' -Force | Out-Null; Start-Sleep 30" -PassThru
            [pscustomobject]@{ Process = $child }
        }
        Mock Watch-Run {
            $until = [datetime]::UtcNow.AddSeconds(10)
            while (-not (Test-Path $folder) -and [datetime]::UtcNow -lt $until) { Start-Sleep -Milliseconds 50 }
            Stop-Process -Id $Run.Process.Id -Force
            $Run.Process.WaitForExit(5000) | Should -BeTrue
            Test-Path $folder | Should -BeTrue
            [pscustomobject]@{ ExitCode = 1 }
        }
        Invoke-WatchedRun -Script "$PSScriptRoot\..\screen.ps1" -RawFolder $folder | Should -Be 1
        Test-Path $folder | Should -BeFalse
    }
}
