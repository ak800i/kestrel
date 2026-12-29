#Requires -Version 7

# Inherit the terminal or CI streams. Waiting for EOF on a redirected pipe could wait for a grandchild, not the worker.
function Start-ShardProcess([string]$Shell, [string[]]$Arguments) {
    $info = [Diagnostics.ProcessStartInfo]::new($Shell)
    $info.UseShellExecute = $false
    $info.WorkingDirectory = (Get-Location).ProviderPath
    foreach ($word in @('-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File') + $Arguments) {
        $info.ArgumentList.Add($word)
    }
    # Unlike & powershell, Process.Start passes on PowerShell 7's modules, which can hide 5.1's own cmdlets.
    if ($Shell -eq 'powershell') { $null = $info.Environment.Remove('PSModulePath') }
    [Diagnostics.Process]::Start($info)
}

function Stop-ShardProcess([Diagnostics.Process]$Process) {
    try {
        if (!$Process.HasExited) {
            $Process.Kill($true)
            if (!$Process.WaitForExit(5000)) { throw "Could not stop PID $($Process.Id)." }
        }
    } finally { $Process.Dispose() }
}

function Invoke-ScriptShard([string]$Shell, [string]$Runner, [string]$Shard, [int]$TimeoutSeconds) {
    $folder = [IO.Directory]::CreateDirectory((Join-Path $PSScriptRoot '../../build'))
    $progress = Join-Path $folder.FullName "shard-$([guid]::NewGuid()).txt"
    $worker = Start-ShardProcess $Shell @($Runner, '-Part', 'Tests', '-Shard', $Shard, '-ShardProgress', $progress)
    try {
        if ($worker.WaitForExit($TimeoutSeconds * 1000)) { return $worker.ExitCode }
        $last = Get-Content -LiteralPath $progress -Tail 1 -ErrorAction SilentlyContinue
        if (!$last) { $last = 'no file has started' }
        Write-Host "Shard $Shard timed out after $TimeoutSeconds s (PID $($worker.Id)). Last event: $last"
        # Even a debugger connection or its cleanup can block. Give the snapshot its own process and deadline.
        $snapshot = Start-ShardProcess pwsh @((Join-Path $PSScriptRoot 'ScriptShardDiagnostics.ps1'), $worker.Id)
        try {
            if (!$snapshot.WaitForExit(15000)) { Write-Host 'Diagnostics did not finish within 15 s.' }
        } finally { Stop-ShardProcess $snapshot }
        return 1
    } finally {
        Stop-ShardProcess $worker
        Remove-Item -LiteralPath $progress -Force -ErrorAction SilentlyContinue
    }
}
