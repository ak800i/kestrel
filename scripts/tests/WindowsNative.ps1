# The one rule for the tests that only Windows can run, shared by the test files that have such tests and by
# scripts\test-scripts.ps1, which checks the rule and reports on it. The reasons, and the number of tests that is reviewed
# under each, are in WindowsNative.psd1. A test file dot-sources this file in a BeforeDiscovery at its top, and gives the
# Describe or It that needs Windows the splat of its reason:
#   BeforeDiscovery { . "$PSScriptRoot/WindowsNative.ps1"; $WindowsWmi = Get-WindowsNativeSkip -Reason Wmi }
#   Describe 'Start-DetachedProcess (Windows WMI)' @WindowsWmi { ... }
. "$PSScriptRoot/../lib/Host.ps1"

$WindowsNativeTagPrefix = 'WindowsNative:'

# The reasons of WindowsNative.psd1, each with its Name, its Why and the number of Tests reviewed under it: in the test
# files $Files, or in every file without them.
function Get-WindowsNativeReason([string[]]$Files) {
    foreach ($reason in (Import-PowerShellDataFile (Join-Path $PSScriptRoot 'WindowsNative.psd1')).Reasons) {
        $names = if ($Files) { $Files | ForEach-Object { Split-Path -Leaf $_ } } else { $reason.Tests.Keys }
        $tests = 0
        foreach ($name in $names) { if ($reason.Tests.ContainsKey($name)) { $tests += $reason.Tests[$name] } }
        @{ Name = $reason.Name; Why = $reason.Why; Tests = $tests }
    }
}

# The parameters of a Describe or an It that only Windows can run, for a reason that WindowsNative.psd1 names: Skip,
# unless this host is Windows, and the Tag WindowsNative:<Reason>, which the tests of a Describe inherit.
function Get-WindowsNativeSkip([string]$Reason, [bool]$Windows = (Test-KestrelWindows)) {
    $names = @(Get-WindowsNativeReason | ForEach-Object { $_.Name })
    if ($names -cnotcontains $Reason) {
        throw "Unknown Windows-native reason '$Reason'. scripts/tests/WindowsNative.psd1 names: $($names -join ', ')."
    }
    @{ Skip = -not $Windows; Tag = "$WindowsNativeTagPrefix$Reason" }
}

# The tests of a run (Pester's result) as records of their Name, of whether they were Skipped and of the Windows-native
# Reason names that they carry: by their own tags, and by the tags of the blocks around them, which Pester does not copy
# to a test.
function Get-WindowsNativeTest($Test) {
    foreach ($item in $Test) {
        $tags = @($item.Tag)
        for ($block = $item.Block; $block; $block = $block.Parent) { $tags += @($block.Tag) }
        $reasons = @($tags | Where-Object { $_ -clike "$WindowsNativeTagPrefix*" } |
            ForEach-Object { $_.Substring($WindowsNativeTagPrefix.Length) } | Select-Object -Unique)
        [pscustomobject]@{ Name = $item.ExpandedPath; Skipped = ($item.Result -eq 'Skipped'); Reason = $reasons }
    }
}

# What is wrong with the way that a run's tests are skipped for needing Windows, as one text for each problem: a reason on
# more or on fewer tests than WindowsNative.psd1 reviews, a tag of a reason that it does not name, a test that needs
# Windows and is skipped on Windows, and, on a host that is not Windows, a test that is skipped by no reason at all.
function Get-WindowsNativeProblem($Test, [object[]]$Reasons = (Get-WindowsNativeReason), [bool]$Windows = (Test-KestrelWindows)) {
    $carried = @(Get-WindowsNativeTest $Test)
    $named = @($Reasons | ForEach-Object { $_.Name })
    foreach ($reason in $Reasons) {
        $count = @($carried | Where-Object { $_.Reason -ccontains $reason.Name }).Count
        if ($count -ne $reason.Tests) {
            "The Windows-native reason '$($reason.Name)' is on $count tests, and scripts/tests/WindowsNative.psd1 reviews $($reason.Tests). " +
            'Review the change (the summary names the tests that carry it), then set the count.'
        }
    }
    foreach ($item in $carried) {
        foreach ($unknown in @($item.Reason | Where-Object { $named -cnotcontains $_ })) {
            "$($item.Name) carries the Windows-native reason '$unknown', which scripts/tests/WindowsNative.psd1 does not name."
        }
        if ($item.Skipped -and $Windows -and $item.Reason.Count -gt 0) {
            "$($item.Name) needs Windows and is skipped on this Windows host."
        }
        if ($item.Skipped -and -not $Windows -and $item.Reason.Count -eq 0) {
            "$($item.Name) is skipped on this host by no Windows-native reason. A test that only Windows can run takes its reason " +
            'through Get-WindowsNativeSkip (scripts/tests/WindowsNative.ps1).'
        }
    }
}

# $Text as a Markdown code span, whose fence is one backtick longer than the longest run of backticks in the text.
function ConvertTo-MarkdownCode([string]$Text) {
    $longest = ([regex]::Matches($Text, '`+') | ForEach-Object { $_.Length } | Measure-Object -Maximum).Maximum
    if (-not $longest) { return '`' + $Text + '`' }
    $fence = '`' * ($longest + 1)
    "$fence $Text $fence"
}

# The Markdown of the Windows-native tests of a run: how many there are, a table of each reason's tests, the skipped ones and
# the reviewed count, and the names of the skipped tests under their reasons. The Linux job's summary shows it, and a
# Windows job's shows that none was skipped.
function Format-WindowsNativeSummary($Test, [object[]]$Reasons = (Get-WindowsNativeReason)) {
    $native = @(Get-WindowsNativeTest $Test | Where-Object { $_.Reason.Count -gt 0 })
    '### Windows-native tests'
    ''
    "Tests that only Windows can run: $($native.Count); skipped on this host: $(@($native | Where-Object { $_.Skipped }).Count)."
    ''
    '| Reason | Why | Tests | Skipped here | Reviewed |'
    '| --- | --- | ---: | ---: | ---: |'
    foreach ($reason in $Reasons) {
        $tests = @($native | Where-Object { $_.Reason -ccontains $reason.Name })
        "| $(ConvertTo-MarkdownCode $reason.Name) | $($reason.Why) | $($tests.Count) | $(@($tests | Where-Object { $_.Skipped }).Count) | $($reason.Tests) |"
    }
    foreach ($reason in $Reasons) {
        $skipped = @($native | Where-Object { $_.Skipped -and $_.Reason -ccontains $reason.Name })
        if ($skipped.Count -eq 0) { continue }
        ''
        "#### $(ConvertTo-MarkdownCode $reason.Name) ($($skipped.Count))"
        ''
        foreach ($item in $skipped) { "- $(ConvertTo-MarkdownCode $item.Name)" }
    }
}
