# The split of the Pester files over CI's parallel jobs: scripts\test-scripts.ps1 -Shard <i>/<n> runs the files of shard i
# of n. The split is computed from the files that exist and the measured times of Shards.psd1, so every file is in exactly
# one shard, a new one too, and a wrong time only makes the jobs less even.

# The time in seconds of each Pester file that Shards.psd1 measures, by its file name.
function Get-ShardSeconds {
    (Import-PowerShellDataFile (Join-Path $PSScriptRoot 'Shards.psd1')).Seconds
}

# The files of $Files that shard $Shard ('<i>/<n>') runs, in the order of their names. Each file, the slowest first, goes
# to the shard with the least time so far; a file that $Seconds does not name counts as 1 s.
function Get-ShardFile([string]$Shard, [string[]]$Files, [hashtable]$Seconds = (Get-ShardSeconds)) {
    $index, $count = if ($Shard -match '^(\d{1,3})/(\d{1,3})$') { [int]$Matches[1]; [int]$Matches[2] } else { 0; 0 }
    if ($index -lt 1 -or $index -gt $count) { throw "'$Shard' is no shard: use -Shard <i>/<n> with i from 1 to n, such as 2/3." }
    $timed = @(foreach ($file in $Files) {
            $name = Split-Path -Leaf $file
            [pscustomobject]@{ File = $file; Name = $name; Seconds = $(if ($Seconds.ContainsKey($name)) { $Seconds[$name] } else { 1 }) }
        })
    $total = [double[]]::new($count)
    $timed | Sort-Object @{ Expression = 'Seconds'; Descending = $true }, Name, File | ForEach-Object {
        $least = [Array]::IndexOf($total, ($total | Measure-Object -Minimum).Minimum)
        $total[$least] += $_.Seconds
        if ($least -eq $index - 1) { $_ }
    } | Sort-Object Name, File | ForEach-Object { $_.File }
}
