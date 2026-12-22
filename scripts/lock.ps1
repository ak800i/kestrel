# PowerShell consumes -- in a script call but passes it through with -File.
# Read the fixed prefix only, leaving the child command's options untouched.
$Action, $Name, $option, $Job = $args | Select-Object -First 4
if ($Action -ne 'status' -and ($option -ne '-Job' -or !$Job)) { throw 'Use lock.ps1 <take|release|with> <name> -Job <job> or lock.ps1 status.' }
if (($Action -eq 'status' -and $args.Count -ne 1) -or ($Action -in 'take','release' -and $args.Count -ne 4)) {
    throw 'Unexpected arguments. Use with to run a command.'
}
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\TestAvds.ps1"
. "$PSScriptRoot\lib\Session.ps1"
switch ($Action) {
    'status' {
        $folder = Get-LockFolder
        if (Test-Path -LiteralPath $folder) {
            foreach ($file in Get-ChildItem -LiteralPath $folder -Filter '*.lock' -File) {
                "$($file.Name): $([IO.File]::ReadAllText($file.FullName).Trim())"
            }
        }
    }
    'take' { $null = Set-JobLock $Name $Job }
    'release' { Set-JobLock $Name $Job -Release }
    'with' {
        $start = if ($args[4] -eq '--') { 5 } else { 4 }
        $command = $args[$start]
        $arguments = @($args | Select-Object -Skip ($start + 1))
        if (!$command -or !$Job) { throw 'Use lock.ps1 with <name> -Job <job> -- <command> [arguments].' }
        $result = @{ Code = 0 }
        Invoke-JobLock -Name $Name -Job $Job -Run {
            $global:LASTEXITCODE = 0
            & $command @arguments
            $result.Code = $LASTEXITCODE
        }
        exit $result.Code
    }
    default { throw 'Use take, release, with or status.' }
}
