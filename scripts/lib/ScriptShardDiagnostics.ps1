#Requires -Version 7
# A snapshot for Invoke-ScriptShard. Show names and locations only, never arguments, source lines or variable values.
param([Parameter(Mandatory = $true)][int]$WorkerId)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/Kestrel.ps1"

function Show-ShardStack([int]$ProcessId) {
    $connection = [System.Management.Automation.Runspaces.NamedPipeConnectionInfo]::new($ProcessId, $null, 2000)
    $remote = [runspacefactory]::CreateRunspace($connection)
    $command = [powershell]::Create()
    try {
        $remote.Open()
        $command.Runspace = $remote
        $null = $command.AddScript({
            foreach ($space in Get-Runspace) {
                if ($space.Id -eq [runspace]::DefaultRunspace.Id) { continue }
                "Stack for PID $PID runspace $($space.Id):"
                foreach ($frame in $space.Debugger.GetCallStack()) {
                    "  $($frame.FunctionName) at $([IO.Path]::GetFileName($frame.ScriptName)):$($frame.ScriptLineNumber)"
                }
            }
        })
        $command.Invoke()
        if ($command.HadErrors) { "Some stacks for PID $ProcessId were unavailable." }
    } catch {
        "Stack unavailable for PID $ProcessId ($($_.Exception.GetType().Name))."
    } finally {
        $command.Dispose()
        $remote.Dispose()
    }
}

$processes = Get-Process | Select-Object ProcessName, @{ Name = 'ProcessId'; Expression = { $_.Id } },
    @{ Name = 'ParentProcessId'; Expression = { $_.Parent.Id } }, @{ Name = 'CreationDate'; Expression = { $_.StartTime } }
$tree = @(Get-ProcessTree $processes $WorkerId)
"Process tree of PID ${WorkerId}:"
foreach ($item in $tree) { "PID $($item.ProcessId) parent $($item.ParentProcessId) $($item.ProcessName)" }
foreach ($item in $tree) {
    if ($item.ProcessName -in 'powershell', 'pwsh') { Show-ShardStack $item.ProcessId }
}
