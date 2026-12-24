# Tests of scripts\lib\ClockScreens.ps1, the read-only helpers of Samsung Clock's recordings on the A71 (plan 9C, Task 7):
# synthetic trees in Samsung Clock's shape, with made-up values only. scripts\test-scripts.ps1 runs these tests in Windows
# PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\ClockScreens.ps1"
    $package = 'com.sec.android.app.clockpackage'
    # A list window with two cards, a toolbar and a tab; $Cards gives each card's time and label.
    function New-ClockTree([object[]]$Cards = @(@('07:30', 'Gym'), @('08:15', 'Work')), [int]$Top = 300) {
        $cards = foreach ($card in $Cards) {
            "<node index=`"0`" text=`"`" resource-id=`"$package`:id/alarm_item`" class=`"android.widget.LinearLayout`" package=`"$package`" content-desc=`"`" clickable=`"true`" scrollable=`"false`" bounds=`"[0,$Top][1080,$($Top + 300)]`">" +
            "<node index=`"0`" text=`"$($card[0])`" resource-id=`"$package`:id/alarm_time`" class=`"android.widget.TextView`" package=`"$package`" content-desc=`"`" clickable=`"false`" scrollable=`"false`" bounds=`"[40,$($Top + 20)][400,$($Top + 120)]`"/>" +
            "<node index=`"1`" text=`"$($card[1])`" resource-id=`"$package`:id/alarm_name`" class=`"android.widget.TextView`" package=`"$package`" content-desc=`"`" clickable=`"false`" scrollable=`"false`" bounds=`"[40,$($Top + 130)][400,$($Top + 200)]`"/>" +
            "<node index=`"2`" text=`"Tomorrow`" resource-id=`"$package`:id/alarm_repeat`" class=`"android.widget.TextView`" package=`"$package`" content-desc=`"`" clickable=`"false`" scrollable=`"false`" bounds=`"[600,$($Top + 20)][900,$($Top + 80)]`"/>" +
            '</node>'
            $Top += 300
        }
        [xml]("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=`"0`">" +
            "<node index=`"0`" text=`"`" resource-id=`"`" class=`"android.widget.FrameLayout`" package=`"$package`" content-desc=`"`" clickable=`"false`" scrollable=`"false`" bounds=`"[0,0][1080,2400]`">" +
            "<node index=`"0`" text=`"Alarm in 9 hours 12 minutes`" resource-id=`"$package`:id/toolbar_title`" class=`"android.widget.TextView`" package=`"$package`" content-desc=`"`" clickable=`"false`" scrollable=`"false`" bounds=`"[0,100][1080,200]`"/>" +
            "<node index=`"1`" text=`"`" resource-id=`"`" class=`"android.widget.ImageButton`" package=`"$package`" content-desc=`"More options`" clickable=`"true`" scrollable=`"false`" bounds=`"[960,100][1080,200]`"/>" +
            "<node index=`"2`" text=`"`" resource-id=`"$package`:id/alarm_list`" class=`"androidx.recyclerview.widget.RecyclerView`" package=`"$package`" content-desc=`"`" clickable=`"false`" scrollable=`"true`" bounds=`"[0,300][1080,2100]`">" +
            ($cards -join '') + '</node>' +
            "<node index=`"3`" text=`"Alarm`" resource-id=`"$package`:id/tab_title`" class=`"android.widget.TextView`" package=`"$package`" content-desc=`"`" clickable=`"true`" scrollable=`"false`" bounds=`"[0,2200][270,2300]`"/>" +
            '</node></hierarchy>')
    }
}

Describe 'Samsung Clock''s recordings' {
    It 'keeps a clipped edge fixture apart from the full window' {
        $tree = [xml]((New-ClockTree -Cards @(@('07:30','K123abcdA'), @('12:15','PrivateExample'))).OuterXml.Replace(':id/alarm_item"', ':id/alarm_list_cardView"'))
        $tree.SelectSingleNode("//node[@resource-id='$ClockCardId']").SetAttribute('bounds','[0,300][1080,360]')
        Save-ClockFixture $tree K123abcdA on $TestDrive
        Test-Path (Join-Path $TestDrive 'on-top.kinds') | Should -BeTrue
    }
    It 'reviews the full 25-character probe only when the complete label agrees' {
        $sent = 'K123abcd12345678901234567'
        $tree = [xml]((New-ClockTree -Cards @(@('07:30',$sent), @('12:15','PrivateExample'))).OuterXml.Replace(':id/alarm_item"', ':id/alarm_list_cardView"'))
        $card = $tree.SelectSingleNode("//node[@resource-id='$ClockCardId']")
        Test-RecordedAlarm $card $sent | Should -BeTrue
        Test-RecordedAlarm $card ($sent.Substring(0,20)) | Should -BeFalse
        Test-RecordedAlarm $card $sent -Review | Should -BeTrue
    }
    It 'reviews only an editor that visibly names this run and keeps no unknown value' {
        $tree = [xml]"<hierarchy><node package=`"$package`" resource-id=`"$package`:id/name`" text=`"K123abcdA`"/><node package=`"$package`" text=`"Synthetic private`"/></hierarchy>"
        Save-ClockFixture $tree K123abcdB editor $TestDrive
        Test-Path (Join-Path $TestDrive 'editor.kinds') | Should -BeFalse
        Save-ClockFixture $tree K123abcdA editor $TestDrive
        $kinds = [IO.File]::ReadAllText((Join-Path $TestDrive 'editor.kinds'))
        $kinds | Should -Match ':id/name'
        $kinds | Should -Not -Match 'Synthetic private|K123abcdA'
    }
    It 'includes the marked card layout in the allowlist review but never another card or its label' {
        $tree = [xml]((New-ClockTree -Cards @(@('07:30','K123abcdA'), @('12:15','PrivateExample'))).OuterXml.Replace(':id/alarm_item"', ':id/alarm_list_cardView"'))
        $other = $tree.SelectSingleNode('//node[@text="PrivateExample"]')
        $other.SetAttribute('resource-id', "$package`:id/only_on_other_card")
        $lines = @(Get-ClockSkeleton $tree -Marker 'K123abcdA')
        ($lines -join "`n") | Should -Match 'alarm_name'
        ($lines -join "`n") | Should -Not -Match 'only_on_other_card|K123abcdA|PrivateExample|12:15'
    }
    It 'saves only a review of kinds for an unknown layout with a verified marker' {
        $tree = [xml]((New-ClockTree -Top 350 -Cards @(@('07:30','K123abcdA'), @('12:15','PrivateExample'))).OuterXml.Replace(':id/alarm_item"', ':id/alarm_list_cardView"'))
        Save-ClockFixture $tree K123abcdA on $TestDrive
        Test-Path (Join-Path $TestDrive 'on.xml') | Should -BeFalse
        [IO.File]::ReadAllText((Join-Path $TestDrive 'on.kinds')) | Should -Not -Match '07:30|12:15|PrivateExample'
    }
    It 'identifies a new label control for review from the exact probe text without revealing any other card' {
        $tree = [xml]((New-ClockTree -Top 350 -Cards @(@('07:30','K123abcdA'), @('12:15','PrivateExample'))).OuterXml.Replace(':id/alarm_item"', ':id/alarm_list_cardView"'))
        $tree.SelectSingleNode('//node[@text="K123abcdA"]').SetAttribute('resource-id', "$package`:id/new_name_control")
        Save-ClockFixture $tree K123abcdA off $TestDrive
        $lines = [IO.File]::ReadAllText((Join-Path $TestDrive 'off.kinds'))
        $lines | Should -Match 'new_name_control'
        $lines | Should -Not -Match 'alarm_name|PrivateExample'
    }
    It 'omits the whole alarm card from diagnostics except for its existence' {
        $tree = [xml]( (New-ClockTree).OuterXml.Replace(':id/alarm_item"', ':id/alarm_list_cardView"') )
        $lines = @(Get-ClockSkeleton $tree)
        ($lines -join "`n") | Should -Not -Match 'alarm_name|alarm_time|alarm_repeat'
        $lines | Should -Contain "$package|android.widget.LinearLayout|$package`:id/alarm_list_cardView|$package`:id/alarm_list|text=|desc="
    }
    It 'finds the alarm list as the largest scrollable node or list of Samsung Clock, also when it does not scroll, and none on another screen' {
        $list = Get-ClockListNode (New-ClockTree) $package
        $list.GetAttribute('resource-id') | Should -Be "$package`:id/alarm_list"
        $still = New-ClockTree
        $still.SelectSingleNode('//node[@scrollable="true"]').SetAttribute('scrollable', 'false')
        (Get-ClockListNode $still $package).GetAttribute('resource-id') | Should -Be "$package`:id/alarm_list"
        $other = New-ClockTree
        foreach ($node in $other.SelectNodes('//node')) { $node.SetAttribute('package', 'com.example') }
        Get-ClockListNode $other $package | Should -BeNullOrEmpty
    }

    It 'gives a window the same signature only when its list shows the same cards in the same places' {
        $one = Get-ClockListSignature (New-ClockTree) $package
        $one | Should -Be (Get-ClockListSignature (New-ClockTree) $package)
        $one | Should -Not -Be (Get-ClockListSignature (New-ClockTree -Cards @(@('07:30', 'Gym'), @('08:16', 'Work'))) $package)
        $one | Should -Not -Be (Get-ClockListSignature (New-ClockTree -Top 280) $package)
        # The signature is a hash: it holds none of the cards' values.
        $one | Should -Match '^[0-9a-f]{64}$'
    }

    It 'swipes inside the list''s bounds, half its height, down to see the cards below and up to see the cards above' {
        $list = Get-ClockListNode (New-ClockTree) $package
        Get-ClockSwipe $list down | Should -Be 'input swipe 540 1650 540 750 600'
        Get-ClockSwipe $list up | Should -Be 'input swipe 540 750 540 1650 600'
    }

    It 'finds the centre of the one node that a rule names, and nothing when none or two match' {
        $tree = New-ClockTree
        Get-ClockNodeCentre $tree { param($Node) $Node.GetAttribute('content-desc') -ceq 'More options' } | Should -Be @(1020, 150)
        Get-ClockNodeCentre $tree { param($Node) $Node.GetAttribute('text') -ceq 'Edit' } | Should -BeNullOrEmpty
        Get-ClockNodeCentre $tree { param($Node) $Node.GetAttribute('resource-id') -like '*alarm_time' } | Should -BeNullOrEmpty
    }

    It 'describes a tree for its allowlist by kinds, and names only Samsung Clock''s fixed words, never a value or a state of an alarm' {
        $lines = @(Get-ClockSkeleton (New-ClockTree -Cards @(@('07:30', 'Gym'), @('08:15', 'Dentist 3'))))

        ($lines -join "`n") | Should -Not -Match 'Gym|Dentist|9 hours'
        $lines | Should -Contain "$package|android.widget.TextView|$package`:id/alarm_time|$package`:id/alarm_item|text={time}|desc="
        $lines | Should -Contain "$package|android.widget.TextView|$package`:id/alarm_name|$package`:id/alarm_item|text=other(3)|desc="
        $lines | Should -Contain "$package|android.widget.TextView|$package`:id/alarm_name|$package`:id/alarm_item|text=other(9)|desc="
        $lines | Should -Contain "$package|android.widget.TextView|$package`:id/alarm_repeat|$package`:id/alarm_item|text={ring}|desc="
        $lines | Should -Contain "$package|android.widget.TextView|$package`:id/toolbar_title||text={next-alarm}|desc="
        $lines | Should -Contain "$package|android.widget.ImageButton|||text=|desc=More options"
        @($lines | Where-Object { $_ -like '*alarm_time*' }).Count | Should -Be 1
    }

    It 'names a day''s dot of a weekly card by one id for every day, which marks the days on which it rings' {
        $tree = New-ClockTree
        foreach ($day in 'monday', 'friday') {
            $dot = $tree.CreateElement('node')
            foreach ($pair in @{ text = ''; 'resource-id' = "$package`:id/dot_$day"; class = 'android.view.View'; package = $package; 'content-desc' = ''; bounds = '[0,0][1,1]' }.GetEnumerator()) { $dot.SetAttribute($pair.Key, $pair.Value) }
            $null = $tree.SelectSingleNode('//node[@resource-id="' + $package + ':id/alarm_item"]').AppendChild($dot)
        }
        $lines = @(Get-ClockSkeleton $tree)
        ($lines -join "`n") | Should -Not -Match 'monday|friday'
        @($lines | Where-Object { $_ -like "*$package`:id/dot_{day}|*" }).Count | Should -Be 1
    }

    It 'gives each part of a description its kind, also where the list does not scroll' {
        # Repeated kinds count as one, so that the skeleton does not say on how many days an alarm rings.
        Get-ClockTextKind '07:30, Every Monday, Every Friday, Off, Double tap to edit.' | Should -Be '{time}, {repeat}+, {switch}, Double tap to edit.'
        Get-ClockTextKind 'Every Monday' | Should -Be '{repeat}+'
        Get-ClockTextKind 'All alarms are off' | Should -Be '{next-alarm}'
        Get-ClockTextKind 'Alarm in 2 hours 5 minutes' | Should -Be '{next-alarm}'
        Get-ClockTextKind 'Every day' | Should -Be '{repeat}+'
        Get-ClockTextKind 'On' | Should -Be '{switch}'
        Get-ClockTextKind 'Wake up' | Should -Be 'other(7)'
        Get-ClockTextKind 'More options' | Should -Be 'More options'
        Get-ClockTextKind '' | Should -Be ''
    }
}
