# Tests of scripts\lib\Speaker.ps1, which the A71 sessions use to play the corpus's clips to the phone. No test plays a
# sound. scripts\test-scripts.ps1 runs these tests in Windows PowerShell 5.1 and in PowerShell 7.
[Diagnostics.CodeAnalysis.SuppressMessageAttribute('PSUseDeclaredVarsMoreThanAssignments', '',
    Justification = 'Pester shares the variables of BeforeAll with the It blocks.')]
param()

BeforeAll {
    . "$PSScriptRoot\..\lib\Session.ps1"
    . "$PSScriptRoot\..\lib\Speaker.ps1"

    # 16-bit samples of $Milliseconds ms at 16 kHz, all with the value $Value.
    function New-Samples([int]$Milliseconds, [int16]$Value) {
        $pair = [BitConverter]::GetBytes($Value)
        $bytes = New-Object byte[] ($Milliseconds * 32)
        for ($i = 0; $i -lt $bytes.Length; $i += 2) {
            $bytes[$i] = $pair[0]
            $bytes[$i + 1] = $pair[1]
        }
        , $bytes
    }
}

Describe 'Owner audio' {
    It 'keeps native playback calls inside the one guarded output function' {
        $unguarded = foreach ($file in Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot '..') -Filter '*.ps1' -File -Recurse) {
            $tree = [Management.Automation.Language.Parser]::ParseFile($file.FullName, [ref]$null, [ref]$null)
            $calls = $tree.FindAll({
                param($node)
                $node -is [Management.Automation.Language.InvokeMemberExpressionAst] -and
                    $node.Member.Value -in 'Beep','Play','PlaySync','PlayLooping'
            }, $true)
            foreach ($call in $calls) {
                $parent = $call.Parent
                while ($parent -and $parent -isnot [Management.Automation.Language.FunctionDefinitionAst]) { $parent = $parent.Parent }
                if ($file.Name -ne 'Session.ps1' -or $parent.Name -ne 'Invoke-PhysicalSound') {
                    "$($file.Name):$($call.Extent.StartLineNumber)"
                }
            }
        }
        $unguarded | Should -BeNullOrEmpty
    }

    It 'never starts a player or emits a beep under Pester, even for an owner item' {
        Mock Invoke-PhysicalSound { throw 'reached sound output' }
        Mock Get-ScaledClip { throw 'read a clip' }
        Invoke-Beep -OwnerItem -Reason 'owner prompt'
        Invoke-Clip -Path 'unused' -OwnerItem | Should -BeNullOrEmpty
        Start-ClipLoop -Path 'unused' -OwnerItem | Should -BeNullOrEmpty
        Should -Invoke Invoke-PhysicalSound -Times 0 -Exactly
        Should -Invoke Get-ScaledClip -Times 0 -Exactly
    }

    It 'requires an attended interactive owner item and honors the silent override' {
        $saved = $env:KESTREL_SILENT
        try {
            $env:KESTREL_SILENT = $null
            Mock Test-InteractiveConsole { $true }
            Mock Get-Module { $null } -ParameterFilter { $Name -eq 'Pester' }
            Test-OwnerSound | Should -BeFalse
            Test-OwnerSound -OwnerItem | Should -BeTrue
            $env:KESTREL_SILENT = '1'
            Test-OwnerSound -OwnerItem | Should -BeFalse
            $env:KESTREL_SILENT = $null
            Mock Test-InteractiveConsole { $false }
            Test-OwnerSound -OwnerItem | Should -BeFalse
        } finally { $env:KESTREL_SILENT = $saved }
    }

    It 'logs just the reason once after a successful beep' {
        Mock Test-OwnerSound { $true }
        Mock Invoke-PhysicalSound { }
        Mock Write-Host { }
        Invoke-Beep -OwnerItem -Reason 'touch the clock'
        Should -Invoke Invoke-PhysicalSound -Times 1 -Exactly
        Should -Invoke Write-Host -Times 1 -Exactly -ParameterFilter { $Object -eq 'beep: touch the clock' }
    }

    It 'fails the entire gate if a test catches a real playback attempt' {
        $fixture = Join-Path $TestDrive 'guard'
        $tests = Join-Path $fixture 'tests'
        New-Item -ItemType Directory -Path $tests | Out-Null
        Copy-Item -LiteralPath "$PSScriptRoot\..\test-scripts.ps1" -Destination $fixture
        Copy-Item -LiteralPath "$PSScriptRoot\..\lib" -Destination $fixture -Recurse
        . "$PSScriptRoot\ScriptLibrary.ps1"
        Use-TestLockNames -Folder (Join-Path $fixture 'lib')
        Copy-Item -LiteralPath "$PSScriptRoot\WindowsNative.ps1","$PSScriptRoot\WindowsNative.psd1" -Destination $tests
        Set-Content -LiteralPath (Join-Path $tests 'Trip.Tests.ps1') -Value @'
Describe 'Sound tripwire' {
    It 'catches the error' {
        . "$PSScriptRoot\..\lib\Session.ps1"
        $env:KESTREL_SILENT | Should -Be '1'
        try { Invoke-PhysicalSound -Player ([pscustomobject]@{}) } catch { Write-Verbose 'caught' }
    }
}
'@
        $previous = $env:KESTREL_SILENT
        try {
            $env:KESTREL_SILENT = $null
            $output = & pwsh -NoProfile -File "$fixture\test-scripts.ps1" -Part Tests
            $output -join ' ' | Should -Match 'A test reached physical sound output'
            $LASTEXITCODE | Should -Be 1
        } finally { $env:KESTREL_SILENT = $previous }
    }
}

Describe 'The speaker''s clips' {
    It 'writes and reads a clip, and finds where its speech ends before the silence' {
        $samples = [byte[]]((New-Samples 200 0) + (New-Samples 500 8000) + (New-Samples 300 -20000) + (New-Samples 1000 100))
        $path = Join-Path $TestDrive 'clip.wav'

        Write-WavFile -Path $path -Samples $samples -SampleRate 16000

        $wav = Read-WavFile $path
        $wav.SampleRate | Should -Be 16000
        $wav.Channels | Should -Be 1
        $wav.Samples.Length | Should -Be $samples.Length
        $end = Get-ClipSpeechEnd $path
        $end.SpeechEndMs | Should -Be 1000
        $end.LengthMs | Should -Be 2000
        (Get-ClipSpeechEnd (Join-Path $TestDrive 'clip.wav') -ThresholdDb -60).SpeechEndMs | Should -Be 2000
    }

    It 'refuses a file that is not a 16-bit PCM WAV file' {
        $path = Join-Path $TestDrive 'text.wav'
        [IO.File]::WriteAllText($path, 'not a clip')

        { Read-WavFile $path } | Should -Throw 'Not a WAV file*'
    }

    It 'multiplies the samples by the gain, within the 16-bit range' {
        $path = Join-Path $TestDrive 'loud.wav'
        Write-WavFile -Path $path -Samples ([byte[]]((New-Samples 1 8000) + (New-Samples 1 -30000))) -SampleRate 16000

        $scaled = Read-WavFile -Path $path
        $half = [KestrelSpeech]::Scale($scaled.Samples, 0.5)
        $double = [KestrelSpeech]::Scale($scaled.Samples, 2)

        [BitConverter]::ToInt16($half, 0) | Should -Be 4000
        [BitConverter]::ToInt16($half, 32) | Should -Be -15000
        [BitConverter]::ToInt16($double, 0) | Should -Be 16000
        [BitConverter]::ToInt16($double, 32) | Should -Be -32768
    }
}

Describe 'The phone''s clock and the loudness' {
    It 'finds the offset between this computer''s clock and the phone''s from the read with the shortest round trip' {
        $read = {
            $phone = (Get-PcMilliseconds) + 5000000
            ($phone / 1000).ToString('0.000', [Globalization.CultureInfo]::InvariantCulture) + ' 100.00'
        }

        $clock = Get-PhoneClock -ReadUptime $read -Reads 5

        [math]::Abs($clock.OffsetMs - 5000000) | Should -BeLessThan 50
        $clock.ErrorMs | Should -BeGreaterOrEqual 10
    }

    It 'finds the gain that brings the phone''s level into the band, and says when this computer is too quiet' {
        # The phone hears the clip at -20 dBFS at gain 1.
        $measure = { param($Gain) -20 + 20 * [math]::Log10($Gain) }

        $level = Set-SpeakerLevel -Measure $measure -TargetDb -30

        $level.InBand | Should -BeTrue
        [math]::Abs($level.LevelDb + 30) | Should -BeLessOrEqual 3
        $level.Gain | Should -BeLessThan 0.5

        $quiet = Set-SpeakerLevel -Measure { param($Gain) -60 + 20 * [math]::Log10($Gain) } -TargetDb -30
        $quiet.InBand | Should -BeFalse
        $quiet.Gain | Should -Be 1

        (Set-SpeakerLevel -Measure { $null } -TargetDb -30).InBand | Should -BeFalse
    }
}
