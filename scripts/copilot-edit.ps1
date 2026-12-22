#Requires -Version 7
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\lib\Repository.ps1"
. "$PSScriptRoot\lib\Outside.ps1"

function Test-Under([string]$Path, [string]$Folder) {
    $relative = [IO.Path]::GetRelativePath($Folder, $Path)
    ![IO.Path]::IsPathRooted($relative) -and $relative -notmatch '^\.\.([\\/]|$)'
}

try {
    $request = [Console]::In.ReadToEnd() | ConvertFrom-Json
    if ($request.toolName -notin 'edit','create','write','str_replace_editor','apply_patch') { '{}'; return }
    $root = Get-RepositoryRoot
    $cwd = [IO.Path]::GetFullPath($request.cwd)
    if (!(Test-Under $cwd $root)) { throw 'The session is outside the assigned worktree.' }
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
    $modules = @(Get-ModuleFolders)
    foreach ($target in $targets) {
        if ([string]::IsNullOrWhiteSpace($target)) { throw 'Empty edit path.' }
        $full = [IO.Path]::GetFullPath($target, $cwd)
        foreach ($folder in $modules) {
            if (Test-Under $full $folder) { throw 'Editing PowerShell modules is not allowed.' }
        }
        if (Test-Under $full $locks) {
            Assert-TreePath $main $full
        } else {
            Assert-TreePath $root $full
            if ($main -eq 'H:\Code\kestrel' -and (Test-Under $full $main)) { throw 'Start the agent in its assigned linked worktree.' }
        }
    }
    '{}'
} catch {
    @{ permissionDecision = 'deny'; permissionDecisionReason = $_.Exception.Message } | ConvertTo-Json -Compress
}
