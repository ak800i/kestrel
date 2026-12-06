# The child process of a watched run (Start-WatchedChild in scripts\lib\Watchdog.ps1): runs the PowerShell command that
# $EncodedCommand holds in Base64 of UTF-16, as -EncodedCommand would. It runs as a -File script, because Windows
# PowerShell 5.1 writes the warnings and errors of an -EncodedCommand whose error output is redirected as CLIXML, which
# the run log would then hold instead of their text.
param([Parameter(Mandatory = $true)][string]$EncodedCommand)
. ([scriptblock]::Create([Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($EncodedCommand))))
