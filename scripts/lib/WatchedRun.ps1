# The child process of a watched run (Start-WatchedChild in scripts\lib\Watchdog.ps1): runs the PowerShell command that
# $EncodedCommand holds in Base64 of UTF-16 through Invoke-WatchedCommand, which stops it when its watchdog, the process
# $WatchdogId, asks for it or has ended, with the job $JobName and the grace period $GraceSeconds, and ends this process
# with the command's exit code. It runs as a -File script, because Windows PowerShell 5.1 writes the warnings and errors
# of an -EncodedCommand whose error output is redirected as CLIXML, which the run log would then hold instead of their
# text.
param(
    [Parameter(Mandatory = $true)][string]$EncodedCommand,
    [int]$WatchdogId,
    [string]$JobName,
    [int]$GraceSeconds = 180
)
$env:KESTREL_SILENT = '1'
. "$PSScriptRoot\Kestrel.ps1"
$code = Invoke-WatchedCommand -Command ([Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($EncodedCommand))) -WatchdogId $WatchdogId -JobName $JobName -GraceSeconds $GraceSeconds
# Unlike a completed runspace, Environment.Exit or a killed worker must not release its descendants.
if (-not (Test-KestrelWindows)) {
    $folder = Get-WatchFolder
    if ($folder) { [IO.File]::WriteAllText((Join-Path $folder 'released'), 'the runspace ended') }
}
# pwsh -File ends a stopped script with exit code 0, even after 'exit 1', unless the script gives the host its exit code.
$Host.SetShouldExit($code)
exit $code
