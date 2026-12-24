#Requires -Version 7
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\Outside.ps1"

function Test-Under([string]$Path, [string]$Folder) {
    $relative = [IO.Path]::GetRelativePath($Folder, $Path)
    ![IO.Path]::IsPathRooted($relative) -and $relative -notmatch '^\.\.([\\/]|$)'
}

try {
    # The request is UTF-8 JSON, whatever the console's code page; a byte order mark before it, as Windows PowerShell 5.1
    # writes one, is no part of it.
    $reader = [IO.StreamReader]::new([Console]::OpenStandardInput(), [Text.UTF8Encoding]::new($false), $true)
    $request = $reader.ReadToEnd() | ConvertFrom-Json
    if ($request.toolName -notin 'edit','create','write','str_replace_editor','apply_patch') { '{}'; return }
    $trees = @(Get-KestrelWorktrees | Sort-Object Length -Descending)
    $cwd = [IO.Path]::GetFullPath($request.cwd)
    if (!($trees | Where-Object { Test-Under $cwd $_ })) { throw 'The session is outside the repository.' }
    $data = $request.toolArgs
    if ($data -is [string] -and $data -notmatch '^\s*\*\*\*') { $data = $data | ConvertFrom-Json }
    $targets = @(if ($request.toolName -eq 'apply_patch') {
        $patch = if ($data -is [string]) { $data } else { $data.patch ?? $data.input }
        foreach ($line in $patch -split '\r?\n') {
            if ($line -match '^\*\*\* (?:Add File|Update File|Delete File|Move to): (.+)$') { $Matches[1] }
        }
    } else { $data.path ?? $data.file_path })
    if (!$targets.Count) { throw 'No edit target was supplied.' }
    $main = Get-MainWorktree
    $locks = Get-LockFolder
    $sessions = Join-Path $HOME '.copilot/session-state'
    $modules = @(Get-ModuleFolders)
    foreach ($target in $targets) {
        if ([string]::IsNullOrWhiteSpace($target)) { throw 'Empty edit path.' }
        $full = [IO.Path]::GetFullPath($target, $cwd)
        foreach ($folder in $modules) {
            if (Test-Under $full $folder) { throw 'Editing PowerShell modules is not allowed.' }
        }
        if (Test-Under $full $sessions) {
            Assert-TreePath $HOME $full
            continue
        }
        $tree = $trees | Where-Object { Test-Under $full $_ } | Select-Object -First 1
        if (!$tree) { throw 'The path is outside the registered worktrees.' }
        Assert-TreePath $tree $full
        if ($tree -eq $main -and !(Test-Under $full $locks)) {
            $tracked = git -C $main --literal-pathspecs ls-files -z -- ([IO.Path]::GetRelativePath($main, $full))
            if ($LASTEXITCODE -or $tracked) { throw 'Use a linked worktree to edit tracked files.' }
        }
    }
    '{}'
} catch {
    @{ permissionDecision = 'deny'; permissionDecisionReason = $_.Exception.Message } | ConvertTo-Json -Compress
}
