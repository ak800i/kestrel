# Tests of scripts\lib\FileTime.ps1.
BeforeAll {
    . "$PSScriptRoot\..\lib\FileTime.ps1"
}

Describe 'Set-ItemWriteTimeUtc' {
    It 'sets the write time of a folder that another handle holds open for reading, as a watcher or a virus scanner does' {
        $folder = Join-Path $TestDrive "held-$([guid]::NewGuid().ToString('N'))"
        New-Item -ItemType Directory -Path $folder | Out-Null
        $time = [DateTime]::new(2026, 11, 1, 12, 0, 0, [DateTimeKind]::Utc)
        # A watcher opens the folder for reading (FILE_LIST_DIRECTORY), which Windows PowerShell 5.1's own setter does
        # not share.
        $watcher = [IO.FileSystemWatcher]::new($folder)
        $watcher.EnableRaisingEvents = $true
        try {
            Set-ItemWriteTimeUtc -Path $folder -Time $time
        } finally {
            $watcher.Dispose()
        }
        (Get-Item -LiteralPath $folder).LastWriteTimeUtc | Should -Be $time
    }

    It 'sets the write time of a file that another handle reads without sharing writes' {
        $file = Join-Path $TestDrive "held-$([guid]::NewGuid().ToString('N')).txt"
        [IO.File]::WriteAllText($file, 'x')
        $time = [DateTime]::new(2026, 11, 2, 12, 0, 0, [DateTimeKind]::Utc)
        $reader = [IO.File]::Open($file, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
        try {
            Set-ItemWriteTimeUtc -Path $file -Time $time
        } finally {
            $reader.Dispose()
        }
        (Get-Item -LiteralPath $file).LastWriteTimeUtc | Should -Be $time
    }

    It 'throws with the path when the item does not exist' {
        $missing = Join-Path $TestDrive 'missing.txt'
        { Set-ItemWriteTimeUtc -Path $missing -Time ([DateTime]::UtcNow) } | Should -Throw "*$missing*"
    }
}
