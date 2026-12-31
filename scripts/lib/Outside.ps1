function Get-WatchEnvironment {
    [pscustomobject]@{
        ModulePath = $env:PSModulePath
        Documents = [Environment]::GetFolderPath('MyDocuments')
        Programs = $env:ProgramFiles
        User = $HOME
        AppData = $env:APPDATA
        Profiles = @($PROFILE.AllUsersAllHosts, $PROFILE.AllUsersCurrentHost, $PROFILE.CurrentUserAllHosts, $PROFILE.CurrentUserCurrentHost)
    }
}

function Get-ModuleFolders($Locations = (Get-WatchEnvironment)) {
    $folders = @($Locations.ModulePath -split [IO.Path]::PathSeparator)
    if (Test-KestrelWindows) {
        foreach ($edition in 'PowerShell', 'WindowsPowerShell') {
            $folders += Join-Path $Locations.Documents "$edition\Modules"
            $folders += Join-Path $Locations.Programs "$edition\Modules"
        }
        $folders += Join-Path $Locations.Programs 'PowerShell\7\Modules'
        $folders += Get-ServicedModuleFolders
    }
    $folders | Where-Object { $_ -and (Test-ReadableFolder $_) } | Sort-Object -Unique
}

# A folder that this user may not read, such as another user's module folder in PSModulePath on Linux, is none that this
# user's tools could write either. Depending on PowerShell's version, Linux denies it already at Test-Path or only at its
# listing, so a folder counts as readable only once its listing has begun.
function Test-ReadableFolder([string]$Path) {
    try {
        if (!(Test-Path -LiteralPath $Path -PathType Container)) { return $false }
        $null = [IO.Directory]::EnumerateFileSystemEntries($Path) | Select-Object -First 1
        $true
    } catch {
        for ($e = $_.Exception; $e; $e = $e.InnerException) { if ($e -is [UnauthorizedAccessException]) { return $false } }
        throw
    }
}

# The module folder that Windows itself services, as Defender's updates of its own module do: no edit may go there, but the
# watch leaves it out, because it changes without any tool of this computer's user.
function Get-ServicedModuleFolders {
    if (Test-KestrelWindows) { Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\Modules' }
}

function Get-WatchedState([switch]$ModulesOnly) {
    $locations = Get-WatchEnvironment
    $serviced = @(Get-ServicedModuleFolders)
    $trees = @(Get-ModuleFolders $locations | Where-Object { $folder = $_; !($serviced | Where-Object { [string]::Equals([IO.Path]::GetFullPath($folder).TrimEnd('\', '/'), [IO.Path]::GetFullPath($_).TrimEnd('\', '/'), [StringComparison]::OrdinalIgnoreCase) }) })
    $singles = @()
    if (!$ModulesOnly) {
        foreach ($name in '.config','.ssh','.aws','.azure','.kube','.secrets','.agents','.android','.gradle/init.d','.copilot/hooks') {
            $trees += Join-Path $locations.User $name
        }
        foreach ($name in '.gitconfig','.npmrc','.gradle/gradle.properties','.gradle/init.gradle','.gradle/init.gradle.kts',
            '.docker/config.json','.copilot/settings.json','.copilot/config.json') {
            $singles += Join-Path $locations.User $name
        }
        if (Test-KestrelWindows) {
            foreach ($edition in 'PowerShell','WindowsPowerShell') {
                $trees += Join-Path $locations.Documents $edition
            }
            foreach ($name in 'settings.json','keybindings.json') { $singles += Join-Path $locations.AppData "Code\User\$name" }
        }
        $singles += $locations.Profiles
    }
    $state = @{}
    $skip = '[/\\]\.android[/\\](avd[/\\]|cache[/\\]|breakpad[/\\]|[^/\\]*\.lock$|emu-|analytics|adb\.\d+$|adb_usb|modem-nv-ram-)|[/\\]\.config[/\\](gh[/\\]hosts\.yml$|.*[/\\]logs?[/\\])|[/\\]\.agents[/\\].*[/\\]\.cache[/\\]'
    $files = @(
        foreach ($tree in $trees) {
            if (Test-ReadableFolder $tree) { Get-ChildItem -LiteralPath $tree -Recurse -Force -File }
        }
        foreach ($path in $singles) {
            if ($path -and (Test-Path -LiteralPath $path -PathType Leaf)) { Get-Item -LiteralPath $path -Force }
        }
    )
    foreach ($file in $files) {
        $path = $file.FullName
        if ($state.ContainsKey($path) -or $path -match $skip) { continue }
        $hash = (Get-FileHash -LiteralPath $path -Algorithm SHA256 -ErrorAction Stop).Hash
        $state[$path] = "$($file.Length)|$($file.LastWriteTimeUtc.Ticks)|$hash"
    }
    $state
}

function Compare-WatchedState($Before, $After) {
    foreach ($path in $Before.Keys) {
        if (!$After.ContainsKey($path)) { "removed $path" }
        elseif ($Before[$path] -cne $After[$path]) { "modified $path" }
    }
    foreach ($path in $After.Keys) {
        if (!$Before.ContainsKey($path)) { "added $path" }
    }
}
