# The PowerShell side of plan 9B, Kestrel on Google's AndroidWorld: the benchmark AVD kestrel-aw's serial, the owner's
# one step there, his Copilot sign-in (scripts\androidworld.ps1 -Command profile), and the live probes (-Command probe). Dot-source it after
# scripts\lib\Kestrel.ps1, scripts\lib\Session.ps1 and scripts\lib\DeviceGuard.ps1.

# kestrel-aw's serial, emulator-<its fixed console port> (scripts\lib\test-avds.json).
function Get-BenchmarkSerial {
    $avd = Get-BenchmarkAvd
    if (-not $avd -or -not $avd.Port) { throw "$TestAvdsFile registers no benchmark AVD with a fixed port." }
    "emulator-$($avd.Port)"
}

# The device that the watchdog of scripts\androidworld.ps1 -Command $Command watches: kestrel-aw, or none for the
# commands that use no device (install, test and results).
function Get-BenchmarkWatchSerial([string]$Command) {
    if ($Command -in 'install', 'test', 'results') { return '' }
    Get-BenchmarkSerial
}
# Whether Kestrel's profiles on the benchmark AVD (Get-KestrelProfiles) have a Copilot profile with its credential as
# their default, which every live probe and trial needs.
function Test-BenchmarkProfile($Profiles) {
    [bool]($Profiles -and $Profiles.Profile -ceq 'copilot' -and $Profiles.Credential -ceq 'present')
}

# The owner's one step of plan 9B (Task 3): his Copilot sign-in in Kestrel on kestrel-aw, which only his hands may do.
# It reads Kestrel's profiles first and asks nothing when the default is a Copilot profile with its credential. Else it
# puts the device's automatic time back on (AndroidWorld turns it off, and a sign-in needs the true time), restarts the
# AVD with its window (Restart-KestrelEmulator), installs Kestrel when it is missing (Install-BenchmarkKestrel), asks the owner once (Read-OwnerAnswer) to sign in to Copilot in Kestrel's
# Providers page and to make that profile the default, reads the profiles again, and restarts the AVD without its window,
# also when he did not finish. Returns the profiles; throws when there is still no Copilot profile with its credential.
# It never signs anything in or out itself, and records the profile's ID only.
function Invoke-BenchmarkProfile([string]$Serial) {
    $profiles = Get-KestrelProfiles -Serial $Serial
    if (Test-BenchmarkProfile $profiles) {
        Write-Host "Kestrel on $Serial has its Copilot profile as the default, with its credential (id=$($profiles.Id)); nothing to ask."
        return $profiles
    }
    Invoke-SettingsCommand -Serial $Serial -Command 'settings put global auto_time 1' | Out-Null
    Install-BenchmarkKestrel -Serial $Serial
    $problem = Restart-KestrelEmulator -Serial $Serial -Window $true
    if ($problem) { throw "kestrel-aw could not start with its window for the owner's sign-in: $problem." }
    try {
        Read-OwnerAnswer "On kestrel-aw's window, open Kestrel, Settings > Providers, sign in to GitHub Copilot and make that profile the default. Press Enter when it is done" | Out-Null
        $profiles = Get-KestrelProfiles -Serial $Serial
    } finally {
        $closed = Restart-KestrelEmulator -Serial $Serial -Window $false
        if ($closed) { Write-Warning "kestrel-aw did not start again without its window: $closed. Close it with scripts\stop-emulator.ps1 -Serial $Serial and start it with scripts\start-emulator.ps1 -Avd kestrel-aw." }
    }
    if (-not (Test-BenchmarkProfile $profiles)) {
        throw "Kestrel on $Serial still has no Copilot profile with its credential as the default (profile=$($profiles.Profile) credential=$($profiles.Credential))."
    }
    Write-Host "Kestrel on $Serial has its Copilot profile as the default (id=$($profiles.Id))."
    $profiles
}

# Installs Kestrel on the benchmark AVD through scripts\install.ps1 when it is not installed there, so that the owner's
# sign-in finds it; an installed Kestrel stays as it is.
function Install-BenchmarkKestrel([string]$Serial) {
    if (@(Invoke-SettingsCommand -Serial $Serial -Command 'pm path dev.kestrel || true') -match '^package:') { return }
    Write-Host "Kestrel is not installed on $Serial; installing it with scripts\install.ps1."
    & (Join-Path $PSScriptRoot '..\install.ps1') -Serial $Serial
    if ($LASTEXITCODE -ne 0) { throw "scripts\install.ps1 -Serial $Serial ended with exit code $LASTEXITCODE." }
}

# The lock of kestrel-aw for a command of scripts\androidworld.ps1: taken in $Folder for the command and given back after
# it (Enter-AvdLock), or, with -LockHeld, checked to be held by the caller. Returns whether this call took it, so that
# the caller gives back only what it took; throws when another task holds it, or -LockHeld names no lock.
function Enter-BenchmarkLock([string]$Folder, [switch]$LockHeld) {
    $name = (Get-BenchmarkAvd).Name
    if ($LockHeld) {
        if (-not (Test-AvdLockHeld -AvdName $name -Folder $Folder)) { throw "-LockHeld says that the caller holds the lock of $name, but $(Format-AvdLockNames $name) does not exist in $Folder." }
        return $false
    }
    if (-not (Enter-AvdLock -AvdName $name -Folder $Folder -Owner 'androidworld.ps1')) {
        throw "Another task holds the lock of $name ($(Format-AvdLockNames $name)); wait for it to end."
    }
    $true
}

# Plan 9B, decision 27, B2: the folder of a live probe, eval-results\androidworld-probe-<stamp> (git-ignored), with its
# minimal manifest, which :tools:eval's open reads and holds the installed Kestrel to: the commit of this worktree and the
# SHA-256 of the debug APK that scripts\install.ps1 built from it, configuration (a) in a benchmark session (full-auto,
# screenshots of all apps, test mode off, the data tools on), the profile's own model, and the limits of decision 23.
# Returns the folder.
function New-BenchmarkProbeFolder([string]$Root, [string]$Stamp) {
    $folder = Join-Path $Root "eval-results\androidworld-probe-$Stamp"
    New-Item -ItemType Directory -Path $folder -Force | Out-Null
    Write-BenchmarkManifest -Root $Root -Folder $folder -Kind 'probe' -Configuration 'a'
    $folder
}
# Runs scripts\eval.ps1 with the arguments and throws when it does not end with 0.
function Invoke-BenchmarkEval([string[]]$Arguments) {
    & (Join-Path $PSScriptRoot '..\eval.ps1') @Arguments
    if ($LASTEXITCODE -ne 0) { throw "scripts\eval.ps1 $($Arguments[0..1] -join ' ') ended with exit code $LASTEXITCODE." }
}

# Plan 9B, decision 27, B3: one live probe in a folder of its own (New-BenchmarkProbeFolder), inside its own capture:
# androidworld open (which starts the capture and the probe's benchmark session), probe, with -FrozenDate under
# AndroidWorld's clock, then close with the end of the session, however the probe ended, and the egress check of the
# capture, whose other UIDs are recorded, not judged, before the benchmark's allowlist exists. Returns the folder.
function Invoke-BenchmarkProbe([string]$Root, [string]$Serial, [switch]$FrozenDate) {
    $folder = New-BenchmarkProbeFolder -Root $Root -Stamp (Get-Date -Format 'yyyyMMdd-HHmmss')
    Write-Host "The probe's folder is $folder."
    Invoke-BenchmarkEval @('androidworld', 'open', '--device', $Serial, '--trial', $folder)
    try {
        $probe = @('androidworld', 'probe', '--device', $Serial, '--trial', $folder)
        if ($FrozenDate) { $probe += '--frozen-date' }
        Invoke-BenchmarkEval $probe
    } finally {
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder, '--end-trial')
    }
    Invoke-BenchmarkEval @('androidworld', 'egress-check', '--device', $Serial, '--trial', $folder)
    $folder
}
# --- The toolchain, the phases and the runs of AndroidWorld (plan 9B, Tasks 5 and 6) -----------------------------------

# The folder of the adapter and its pinned toolchain, and its git-ignored folders: the extracted runtimes, the virtual
# environment and the caches (downloads, pip's cache, AndroidWorld's temporary files with its app data).
function Get-AndroidWorldPaths([string]$Root) {
    $folder = Join-Path $Root 'tools\androidworld'
    [pscustomobject]@{
        Folder = $folder
        Toolchain = Join-Path $folder 'toolchain.json'
        Lock = Join-Path $folder 'requirements.lock'
        AppData = Join-Path $folder 'app-data.lock.json'
        Allowlist = Join-Path $folder 'egress-allowlist.json'
        Runtime = Join-Path $folder '.runtime'
        Venv = Join-Path $folder '.venv'
        Cache = Join-Path $folder '.cache'
        Downloads = Join-Path $folder '.cache\downloads'
        Temp = Join-Path $folder '.cache\tmp'
        AppCache = Join-Path $folder '.cache\tmp\android_world\app_data'
        Python = Join-Path $folder '.venv\Scripts\python.exe'
        Platform = Join-Path $folder '.cache\platform.json'
        Installed = Join-Path $folder '.venv\kestrel-installed.json'
    }
}

function Get-AndroidWorldToolchain([string]$Root) {
    Get-Content -LiteralPath (Get-AndroidWorldPaths $Root).Toolchain -Raw | ConvertFrom-Json
}

# A pinned archive in the downloads' folder: downloaded when it is missing, and its SHA-256 checked before anything uses
# it; a file whose hash is not the pin's is deleted and refused, so that nothing is ever extracted from it.
function Get-PinnedDownload($Entry, [string]$Folder) {
    New-Item -ItemType Directory -Path $Folder -Force | Out-Null
    $file = Join-Path $Folder $Entry.file
    if (-not (Test-Path -LiteralPath $file)) {
        Write-Host "Downloading $($Entry.url)"
        Invoke-WebRequest -Uri $Entry.url -OutFile "$file.partial" -UseBasicParsing
        Move-Item -LiteralPath "$file.partial" -Destination $file -Force
    }
    $hash = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($hash -cne $Entry.sha256) {
        Remove-Item -LiteralPath $file -Force
        throw "$($Entry.file) has the SHA-256 $hash, not the pinned $($Entry.sha256); nothing was extracted from it."
    }
    $file
}

# The environment of every Python process of the adapter: TEMP and TMP in the git-ignored cache (where AndroidWorld keeps
# its app data), pip's cache there too, no user site and no user configuration, Python and ffmpeg on the PATH of that
# process only, and the eval tool's command line for the bridge (KESTREL_EVAL_COMMAND).
function Get-AndroidWorldEnvironment([string]$Root, $EvalTool) {
    $paths = Get-AndroidWorldPaths $Root
    New-Item -ItemType Directory -Path $paths.Temp -Force | Out-Null
    $ffmpeg = Join-Path $paths.Runtime 'ffmpeg\bin'
    $environment = [ordered]@{
        TEMP = $paths.Temp
        TMP = $paths.Temp
        PIP_CACHE_DIR = Join-Path $paths.Cache 'pip'
        PIP_CONFIG_FILE = 'NUL'
        PIP_DISABLE_PIP_VERSION_CHECK = '1'
        PYTHONNOUSERSITE = '1'
        PYTHONDONTWRITEBYTECODE = '1'
        PYTHONIOENCODING = 'utf-8'
        PYTHONPATH = $paths.Folder
        PATH = "$(Join-Path $paths.Venv 'Scripts');$ffmpeg;$env:PATH"
    }
    if ($EvalTool) {
        # android_env deletes ANDROID_HOME from the runner's environment, so the bridge gives it to the tool itself.
        $environment.KESTREL_EVAL_COMMAND = (@{
                command = @($EvalTool.Java) + @($EvalTool.Arguments); folder = $Root; environment = @{ ANDROID_HOME = $env:ANDROID_HOME }
            } | ConvertTo-Json -Compress)
    }
    $environment
}

# Runs the virtual environment's Python with the arguments in the adapter's environment (Get-AndroidWorldEnvironment),
# on this console, and returns its exit code.
function Invoke-AndroidWorldPython([string]$Root, [string[]]$Arguments, $EvalTool) {
    $paths = Get-AndroidWorldPaths $Root
    $saved = @{}
    $environment = Get-AndroidWorldEnvironment -Root $Root -EvalTool $EvalTool
    foreach ($name in $environment.Keys) { $saved[$name] = [Environment]::GetEnvironmentVariable($name); [Environment]::SetEnvironmentVariable($name, $environment[$name]) }
    try {
        & $paths.Python @Arguments | Out-Host
        $LASTEXITCODE
    } finally {
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }
}

# Runs a program of the toolchain's install and throws, naming $What, when it fails.
function Invoke-ToolchainProgram([string]$Program, [string[]]$Arguments, [string]$What) {
    & $Program @Arguments | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "$What failed (exit code $LASTEXITCODE)." }
}

# Plan 9B, decision 14 (B4): the pinned toolchain, natively, each step only when it is missing, so that a second run
# changes nothing: Python 3.11.9 from its checked NuGet package into .runtime, ffmpeg from its checked archive, the
# virtual environment .venv, requirements.lock with --require-hashes, and AndroidWorld from its checked archive with
# --no-deps --no-build-isolation; .venv\kestrel-installed.json records what was installed. Then the import check.
function Install-AndroidWorldToolchain([string]$Root) {
    $paths = Get-AndroidWorldPaths $Root
    $pins = Get-AndroidWorldToolchain $Root
    $python = Join-Path $paths.Runtime "python-$($pins.python.version)"
    $pythonExe = Join-Path $python 'python.exe'
    if (-not (Test-Path -LiteralPath $pythonExe)) {
        $package = Get-PinnedDownload $pins.python $paths.Downloads
        $unpacked = Join-Path $paths.Cache 'unpack-python'
        Remove-Item -LiteralPath $unpacked -Recurse -Force -ErrorAction SilentlyContinue
        Expand-Archive -LiteralPath $package -DestinationPath $unpacked
        New-Item -ItemType Directory -Path $python -Force | Out-Null
        Copy-Item -Path (Join-Path $unpacked 'tools\*') -Destination $python -Recurse -Force
        Remove-Item -LiteralPath $unpacked -Recurse -Force
    }
    $ffmpeg = Join-Path $paths.Runtime 'ffmpeg'
    if (-not (Test-Path -LiteralPath (Join-Path $ffmpeg 'bin\ffmpeg.exe'))) {
        $archive = Get-PinnedDownload $pins.ffmpeg $paths.Downloads
        $unpacked = Join-Path $paths.Cache 'unpack-ffmpeg'
        Remove-Item -LiteralPath $unpacked -Recurse -Force -ErrorAction SilentlyContinue
        Expand-Archive -LiteralPath $archive -DestinationPath $unpacked
        $inner = Get-ChildItem -LiteralPath $unpacked -Directory | Select-Object -First 1
        Remove-Item -LiteralPath $ffmpeg -Recurse -Force -ErrorAction SilentlyContinue
        Move-Item -LiteralPath $inner.FullName -Destination $ffmpeg
        Remove-Item -LiteralPath $unpacked -Recurse -Force
    }
    $want = [ordered]@{
        python = $pins.python.sha256
        requirements = (Get-FileHash -LiteralPath $paths.Lock -Algorithm SHA256).Hash.ToLowerInvariant()
        androidWorld = $pins.androidWorld.sha256
    }
    $have = if (Test-Path -LiteralPath $paths.Installed) { Get-Content -LiteralPath $paths.Installed -Raw | ConvertFrom-Json } else { $null }
    if ($have -and $have.python -ceq $want.python -and $have.requirements -ceq $want.requirements -and $have.androidWorld -ceq $want.androidWorld) {
        Write-Host 'The toolchain is installed as pinned; nothing to do.'
    } else {
        if (Test-Path -LiteralPath $paths.Venv) { Remove-Item -LiteralPath $paths.Venv -Recurse -Force }
        $environment = Get-AndroidWorldEnvironment -Root $Root
        foreach ($name in $environment.Keys) { [Environment]::SetEnvironmentVariable($name, $environment[$name]) }
        Invoke-ToolchainProgram $pythonExe @('-m', 'venv', $paths.Venv) 'python -m venv'
        Invoke-ToolchainProgram $paths.Python @('-m', 'pip', 'install', '--require-hashes', '--no-deps', '-r', $paths.Lock) "pip install --require-hashes -r $($paths.Lock)"
        $archive = Get-PinnedDownload $pins.androidWorld $paths.Downloads
        Invoke-ToolchainProgram $paths.Python @('-m', 'pip', 'install', '--no-deps', '--no-build-isolation', $archive) "AndroidWorld's install from $archive"
        New-Item -ItemType Directory -Path (Split-Path $paths.Installed) -Force | Out-Null
        [IO.File]::WriteAllText($paths.Installed, ($want | ConvertTo-Json) + "`n")
    }
    $check = Invoke-AndroidWorldPython -Root $Root -Arguments @('-c', 'import android_world.suite_utils, android_world.env.env_launcher, run_kestrel; print("imports=ok")')
    if ($check -ne 0) { throw 'The import check of the installed toolchain failed (android_world.suite_utils, env_launcher, run_kestrel).' }
}

# Plan 9B, decision 27: what a phase needs and is missing, by its name, or $null when nothing is.
function Get-AndroidWorldPhaseProblem([string]$Root, [ValidateSet('gate', 'forwarder', 'setup', 'run')][string]$Phase, [switch]$Record) {
    $paths = Get-AndroidWorldPaths $Root
    $lock = if (Test-Path -LiteralPath $paths.AppData) { Get-Content -LiteralPath $paths.AppData -Raw | ConvertFrom-Json } else { $null }
    if (-not (Test-Path -LiteralPath $paths.Installed)) { return 'B4: the toolchain (scripts\androidworld.ps1 -Command install)' }
    if ($Phase -eq 'forwarder') {
        if ($Record -and $lock -and $lock.forwarder) { return 'B4F: the lock already records the forwarder, which is recorded once' }
        if (-not $Record -and -not ($lock -and $lock.forwarder)) { return 'B4F: the forwarder''s record (-Command forwarder -Record)' }
        return $null
    }
    if (-not ($lock -and $lock.forwarder)) { return 'B4F: the forwarder''s record (-Command forwarder -Record)' }
    if ($Phase -eq 'gate') { return $null }
    $platform = if (Test-Path -LiteralPath $paths.Platform) { Get-Content -LiteralPath $paths.Platform -Raw | ConvertFrom-Json } else { $null }
    if (-not ($platform -and $platform.passed)) { return 'B5: a passed platform gate (-Command gate)' }
    if ($Phase -eq 'setup') {
        if ($Record -and $lock.apps) { return 'B6: the lock already records the apps, which are recorded once' }
        if (-not $Record -and -not $lock.apps) { return 'B6: the apps'' record (-Command setup -RecordAppData)' }
        return $null
    }
    if (-not $lock.apps) { return 'B6: AndroidWorld''s setup with its apps'' record (-Command setup -RecordAppData)' }
    if (-not (Test-Path -LiteralPath $paths.Allowlist)) { return 'B7: the reviewed egress allowlist (tools\androidworld\egress-allowlist.json)' }
    $null
}

# Plan 9B, decision 13: AndroidWorld's app data in its cache against the lock's apps section: a changed file, an unknown
# file and a missing one are each refused by name; with -Record, which is refused when the section exists, the cache's
# files are recorded instead. Returns the problems.
function Test-AndroidWorldAppData([string]$Root, [switch]$Record) {
    $paths = Get-AndroidWorldPaths $Root
    $lock = [ordered]@{}
    if (Test-Path -LiteralPath $paths.AppData) {
        $read = Get-Content -LiteralPath $paths.AppData -Raw | ConvertFrom-Json
        foreach ($property in $read.PSObject.Properties) { $lock[$property.Name] = $property.Value }
    }
    $files = if (Test-Path -LiteralPath $paths.AppCache) { @(Get-ChildItem -LiteralPath $paths.AppCache -File -Recurse | Sort-Object FullName) } else { @() }
    $seen = foreach ($file in $files) {
        [ordered]@{ file = [IO.Path]::GetRelativePath($paths.AppCache, $file.FullName).Replace('\', '/'); sha256 = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant(); size = $file.Length }
    }
    if ($Record) {
        if ($lock.Contains('apps')) { throw "$($paths.AppData) already records the apps; they are recorded once (plan 9B, decision 27, B6)." }
        if (@($seen).Count -eq 0) { throw "AndroidWorld's app cache $($paths.AppCache) is empty; run the setup first." }
        $lock['apps'] = @($seen)
        [IO.File]::WriteAllText($paths.AppData, ($lock | ConvertTo-Json -Depth 5) + "`n")
        return @()
    }
    if (-not $lock.Contains('apps')) { return @("$($paths.AppData) records no apps (plan 9B, decision 27, B6)") }
    $recorded = @{}
    foreach ($app in $lock['apps']) { $recorded[$app.file] = $app }
    $problems = [Collections.Generic.List[string]]::new()
    foreach ($item in $seen) {
        $want = $recorded[$item.file]
        if (-not $want) { $problems.Add("$($item.file) is not in the lock") }
        elseif ($want.sha256 -cne $item.sha256 -or $want.size -ne $item.size) { $problems.Add("$($item.file) is not the recorded file") }
    }
    foreach ($name in $recorded.Keys) { if (-not ($seen | Where-Object { $_.file -ceq $name })) { $problems.Add("$name is missing from the cache") } }
    @($problems)
}

# Plan 9B, decision 16: the tracked product sources of Kestrel (:app's src\main and src\debug, every :core module's src\main) must hold none
# of tools\androidworld\benchmark-terms.txt's words, outside the allow-listed debug files of the benchmark sessions and
# the one provenance note in the system prompt's documentation. Returns the files and terms found.
function Assert-BenchmarkBlind([string]$Root, [string[]]$Files) {
    $terms = @(Get-Content -LiteralPath (Join-Path $Root 'tools\androidworld\benchmark-terms.txt') | Where-Object { $_ -and -not $_.StartsWith('#') })
    $allowed = @('app/src/debug/kotlin/dev/kestrel/app/debug/Benchmark*.kt')
    if (-not $Files) {
        $Files = @(& git -C $Root ls-files -- 'app/src/main/*' 'app/src/debug/*' 'core/*/src/main/*' | Where-Object { $_ -match '\.(kt|kts|java|xml|json|txt|md)$' })
    }
    $found = [Collections.Generic.List[string]]::new()
    $pattern = '(?<![\w.])(' + (($terms | ForEach-Object { [regex]::Escape($_) }) -join '|') + ')(?![\w])'
    foreach ($file in $Files) {
        if ($allowed | Where-Object { $file -like $_ }) { continue }
        $path = Join-Path $Root $file
        if (-not (Test-Path -LiteralPath $path)) { continue }
        foreach ($match in [regex]::Matches((Get-Content -LiteralPath $path -Raw), $pattern)) { $found.Add("${file}: $($match.Value)") }
    }
    if ($found.Count -gt 0) { throw "Kestrel's product code names the benchmark (plan 9B, decision 16): $($found -join '; ')" }
}
# A trial's folder, eval-results\androidworld-<name>-<stamp> (git-ignored), with the Kestrel part of its manifest, which
# :tools:eval's open holds the installed Kestrel to (decision 21; New-BenchmarkProbeFolder writes a probe's).
function New-BenchmarkTrialFolder([string]$Root, [string]$Name, [string]$Kind, [ValidateSet('a', 'b')][string]$Configuration, [string]$Model) {
    $folder = Join-Path $Root "eval-results\androidworld-$Name-$(Get-Date -Format 'yyyyMMdd-HHmmss')"
    New-Item -ItemType Directory -Path $folder -Force | Out-Null
    Write-BenchmarkManifest -Root $Root -Folder $folder -Kind $Kind -Configuration $Configuration -Model $Model
    $folder
}

# The Kestrel part of a manifest in $Folder: this worktree's commit and its built debug APK's SHA-256, the configuration
# with its overrides (decisions 2, 6 and 20), the model and the limits of decision 23.
function Write-BenchmarkManifest([string]$Root, [string]$Folder, [string]$Kind, [string]$Configuration, [string]$Model) {
    $apk = Join-Path $Root 'app\build\outputs\apk\debug\app-debug.apk'
    if (-not (Test-Path -LiteralPath $apk)) { throw "$apk does not exist; install this worktree's build with scripts\install.ps1 -Serial $(Get-BenchmarkSerial) first." }
    $commit = (& git -C $Root rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $commit -notmatch '^[0-9a-f]{40}$') { throw "git rev-parse HEAD failed in $Root." }
    $manifest = [ordered]@{
        kind = $Kind
        kestrel = [ordered]@{
            commit = $commit
            apkSha256 = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
            configuration = $Configuration
            model = $(if ($Model) { $Model } else { $null })
            overrides = [ordered]@{ mode = 'full-auto'; screenshots = 'all'; testMode = 'off'; dataTools = $(if ($Configuration -eq 'b') { 'off' } else { 'on' }) }
            limits = [ordered]@{ minutes = 60; credits = 'none' }
        }
    }
    [IO.File]::WriteAllText((Join-Path $Folder 'manifest.json'), ($manifest | ConvertTo-Json -Depth 5) + "`n")
}

# The runner of tools\androidworld (run_kestrel.py, platform_gate.py or forwarder's record) with the arguments, started
# as a child process in the adapter's environment; while it connects to kestrel-aw, which AndroidWorld's setup does with
# adb root and so restarts adbd, a watch notice lets the device not answer, until the runner writes $Connected or
# $NoticeMinutes pass. Returns its exit code.
function Invoke-BenchmarkRunner([string]$Root, [string]$Serial, [string[]]$Arguments, $EvalTool, [string]$Connected, [int]$NoticeMinutes = 10) {
    $paths = Get-AndroidWorldPaths $Root
    $environment = Get-AndroidWorldEnvironment -Root $Root -EvalTool $EvalTool
    $saved = @{}
    foreach ($name in $environment.Keys) { $saved[$name] = [Environment]::GetEnvironmentVariable($name); [Environment]::SetEnvironmentVariable($name, $environment[$name]) }
    $notice = Open-WatchNotice -Reason "AndroidWorld's runner connecting to $Serial (adb root)" -Minutes $NoticeMinutes -Offline $Serial
    try {
        $process = Start-Process -FilePath $paths.Python -ArgumentList ($Arguments | ForEach-Object { '"' + $_.Replace('"', '\"') + '"' }) -NoNewWindow -PassThru
        $until = [DateTime]::UtcNow.AddMinutes($NoticeMinutes - 1)
        while (-not $process.HasExited -and $notice) {
            if (($Connected -and (Test-Path -LiteralPath $Connected)) -or [DateTime]::UtcNow -gt $until) { Close-WatchNotice $notice; $notice = $null }
            Start-Sleep -Seconds 2
        }
        $process.WaitForExit()
        $process.ExitCode
    } finally {
        Close-WatchNotice $notice
        foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
    }
}

$AndroidWorldForwarderService = 'com.google.androidenv.accessibilityforwarder/com.google.androidenv.accessibilityforwarder.AccessibilityForwarder'

# Throws unless Android has bound both services of a benchmark task (decision 9), Kestrel's and the forwarder, each read
# by its own state (Get-AccessibilityServiceState), since dumpsys accessibility names the bound services only by label.
function Assert-BenchmarkServicesBound([string]$Serial) {
    $states = Get-BenchmarkServiceStates -Serial $Serial
    foreach ($component in $states.Keys) {
        if (-not (Test-ServiceConnected $states[$component])) { throw "$component is not bound on $Serial ($(Format-ServiceState $states[$component]))." }
    }
}

# The states of both services of a benchmark task, by component, each read until Android has bound it or 30 s have
# passed: a uiautomator dump, such as the platform gate's, suppresses every accessibility service while it runs, and
# Android binds them again a moment after it.
function Get-BenchmarkServiceStates([string]$Serial) {
    $states = [ordered]@{}
    foreach ($component in $KestrelAccessibilityService, $AndroidWorldForwarderService) {
        $states[$component] = (Wait-AccessibilityServiceState -Serial $Serial -Component $component -Until { param($State) Test-ServiceConnected $State } -TimeoutSeconds 30).State
    }
    $states
}
# B4F: the forwarder's record (with -Record) or the install of the locked file, then both accessibility services through
# :tools:eval's open of a capture folder of its own, read back as bound in dumpsys accessibility. Returns the exit code.
function Invoke-BenchmarkForwarder([string]$Root, [string]$Serial, [switch]$Record) {
    $paths = Get-AndroidWorldPaths $Root
    $action = if ($Record) { 'record' } else { 'install' }
    $code = Invoke-AndroidWorldPython -Root $Root -Arguments @((Join-Path $paths.Folder 'forwarder.py'), $action, '--adb_path', (Get-Adb), '--serial', $Serial)
    if ($code -ne 0) { return $code }
    $folder = New-BenchmarkTrialFolder -Root $Root -Name 'forwarder' -Kind 'setup' -Configuration 'a'
    Invoke-BenchmarkEval @('androidworld', 'open', '--device', $Serial, '--trial', $folder)
    try {
        Assert-BenchmarkServicesBound -Serial $Serial
        Write-Host "Kestrel's service and the forwarder are both bound on $Serial."
    } finally {
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder, '--end-trial')
    }
    0
}

# B5: decision 22's platform gate natively, with both services set by :tools:eval's open; .cache\platform.json keeps its
# result, which every later phase reads. Returns the gate's exit code.
function Invoke-BenchmarkGate([string]$Root, [string]$Serial, [string]$Platform) {
    if ($Platform -eq 'wsl') { throw 'The WSL2 fallback of decision 22 is not pinned yet; it is used only when the native gate fails.' }
    $paths = Get-AndroidWorldPaths $Root
    $folder = New-BenchmarkTrialFolder -Root $Root -Name 'gate' -Kind 'setup' -Configuration 'a'
    $tool = Get-EvalToolCommand $Root
    Invoke-BenchmarkEval @('androidworld', 'open', '--device', $Serial, '--trial', $folder)
    try {
        $result = Join-Path $folder 'platform.json'
        $code = Invoke-BenchmarkRunner -Root $Root -Serial $Serial -EvalTool $tool -Arguments @((Join-Path $paths.Folder 'platform_gate.py'), '--adb_path', (Get-Adb), '--path', $Platform, '--out', $result) -NoticeMinutes 11
        if (Test-Path -LiteralPath $result) {
            # Both services' states, by the scripts' one rule, while the trial still has them set.
            $gate = Get-Content -LiteralPath $result -Raw | ConvertFrom-Json
            $states = Get-BenchmarkServiceStates -Serial $Serial
            $kestrel = [bool](Test-ServiceConnected $states[$KestrelAccessibilityService])
            $forwarder = [bool](Test-ServiceConnected $states[$AndroidWorldForwarderService])
            $gate | Add-Member -Force -NotePropertyName kestrelBound -NotePropertyValue $kestrel
            $gate | Add-Member -Force -NotePropertyName forwarderBound -NotePropertyValue $forwarder
            $gate | Add-Member -Force -NotePropertyName kestrelState -NotePropertyValue (Format-ServiceState $states[$KestrelAccessibilityService])
            $gate | Add-Member -Force -NotePropertyName forwarderState -NotePropertyValue (Format-ServiceState $states[$AndroidWorldForwarderService])
            $gate.passed = [bool]($gate.passed -and $kestrel -and $forwarder)
            [IO.File]::WriteAllText($result, ($gate | ConvertTo-Json -Depth 5 -Compress) + "`n")
            if (-not $gate.passed) { $code = 1 }
        }
    } finally {
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder, '--end-trial')
    }
    if (Test-Path -LiteralPath $result) {
        New-Item -ItemType Directory -Path $paths.Cache -Force | Out-Null
        Copy-Item -LiteralPath $result -Destination $paths.Platform -Force
        Get-Content -LiteralPath $result | Write-Host
    }
    $code
}

# B6: AndroidWorld's setup (--perform_emulator_setup) once, through the runner with no task and inside a capture; then its
# app data recorded into the lock (-RecordAppData) or checked against it. Returns the runner's exit code.
function Invoke-BenchmarkSetup([string]$Root, [string]$Serial, [switch]$RecordAppData) {
    $paths = Get-AndroidWorldPaths $Root
    $folder = New-BenchmarkTrialFolder -Root $Root -Name 'setup' -Kind 'setup' -Configuration 'a'
    $tool = Get-EvalToolCommand $Root
    Invoke-BenchmarkEval @('androidworld', 'open', '--device', $Serial, '--trial', $folder)
    try {
        $code = Invoke-BenchmarkRunner -Root $Root -Serial $Serial -EvalTool $tool -Connected (Join-Path $folder 'connected.json') -NoticeMinutes 60 -Arguments @(
            (Join-Path $paths.Folder 'run_kestrel.py'), '--console_port', "$((Get-BenchmarkAvd).Port)", '--adb_path', (Get-Adb),
            '--checkpoint_dir', (Join-Path $folder 'checkpoint'), '--trial', $folder, '--perform_emulator_setup')
    } finally {
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder, '--end-trial')
        Invoke-SettingsCommand -Serial $Serial -Command 'settings put global auto_time 1' | Out-Null
    }
    if ($code -ne 0) { return $code }
    $problems = @(Test-AndroidWorldAppData -Root $Root -Record:$RecordAppData)
    if ($problems.Count -gt 0) { throw "AndroidWorld's app data is not the recorded one: $($problems -join '; ')" }
    Invoke-BenchmarkEval @('androidworld', 'egress-check', '--device', $Serial, '--trial', $folder)
    0
}

# B7's capture: every app of AndroidWorld's setup opened once by its launcher, with Kestrel idle, for ten minutes, inside a
# capture whose other UIDs the egress check records for the controller's review.
function Invoke-BenchmarkAllowlistCapture([string]$Root, [string]$Serial) {
    $folder = New-BenchmarkTrialFolder -Root $Root -Name 'capture' -Kind 'setup' -Configuration 'a'
    $packages = @('net.gsantner.markor', 'com.simplemobiletools.calendar.pro', 'org.tasks', 'com.simplemobiletools.draw.pro', 'com.simplemobiletools.gallery.pro',
        'com.simplemobiletools.smsmessenger', 'com.dimowner.audiorecorder', 'com.arduia.expense', 'com.flauschcode.broccoli', 'net.osmand',
        'de.dennisguse.opentracks', 'org.videolan.vlc', 'net.cozic.joplin', 'code.name.monkey.retromusic', 'com.android.chrome', 'com.google.android.contacts',
        'com.google.android.deskclock', 'com.google.android.dialer', 'com.google.android.documentsui', 'com.android.camera2', 'com.android.settings')
    Invoke-BenchmarkEval @('androidworld', 'open', '--device', $Serial, '--trial', $folder)
    $until = [DateTime]::UtcNow.AddMinutes(10)
    try {
        foreach ($package in $packages) {
            Invoke-SettingsCommand -Serial $Serial -Command "monkey -p $package -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true" | Out-Null
            Start-Sleep -Seconds 20
            Invoke-SettingsCommand -Serial $Serial -Command 'input keyevent KEYCODE_HOME' | Out-Null
        }
        while ([DateTime]::UtcNow -lt $until) { Start-Sleep -Seconds 30 }
    } finally {
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder, '--end-trial')
    }
    Invoke-BenchmarkEval @('androidworld', 'egress-check', '--device', $Serial, '--trial', $folder)
    0
}

# B8: a trial (decision 4): a new folder with its manifest, or -Resume <folder>; the app data checked against the lock;
# then, until the suite is done, a cold boot of kestrel-aw, androidworld open (which creates or reopens the trial's
# session), the runner with --stop_after 10, and androidworld close; at the end the session's end and the egress check,
# and in every case the device's automatic time back on. Returns 0, 21 for an abort, 22 for a failed egress check, or the
# runner's code.
function Invoke-BenchmarkTrial([string]$Root, [string]$Serial, [string]$Tasks, [string]$Trial, [string]$Kind, [string]$Configuration, [string]$Model, [string]$Resume, [string]$AfterAbort) {
    $paths = Get-AndroidWorldPaths $Root
    if ($Resume) {
        $folder = (Resolve-Path -LiteralPath $Resume).Path
    } else {
        if (-not $Trial -or -not $Kind -or -not $Configuration) { throw 'run needs -Trial <name> -Kind <kind> -Configuration a|b, or -Resume <folder>.' }
        $folder = New-BenchmarkTrialFolder -Root $Root -Name $Trial -Kind $Kind -Configuration $Configuration -Model $Model
    }
    Write-Host "The trial's folder is $folder."
    $problems = @(Test-AndroidWorldAppData -Root $Root)
    if ($problems.Count -gt 0) { throw "AndroidWorld's app data is not the recorded one: $($problems -join '; ')" }
    $tool = Get-EvalToolCommand $Root
    $code = 10
    try {
        while ($code -eq 10) {
            Invoke-KestrelColdBoot -Serial $Serial
            Invoke-BenchmarkEval @('androidworld', 'open', '--device', $Serial, '--trial', $folder)
            $arguments = @((Join-Path $paths.Folder 'run_kestrel.py'), '--console_port', "$((Get-BenchmarkAvd).Port)", '--adb_path', (Get-Adb),
                '--checkpoint_dir', (Join-Path $folder 'checkpoint'), '--trial', $folder, '--stop_after', '10')
            if ($Tasks) { $arguments += @('--tasks', $Tasks) }
            if ($AfterAbort) { $arguments += @('--after_abort', $AfterAbort) }
            Remove-Item -LiteralPath (Join-Path $folder 'connected.json') -ErrorAction SilentlyContinue
            $code = Invoke-BenchmarkRunner -Root $Root -Serial $Serial -EvalTool $tool -Arguments $arguments -Connected (Join-Path $folder 'connected.json') -NoticeMinutes 15
            Invoke-BenchmarkEval @('androidworld', 'actions', '--device', $Serial, '--trial', $folder)
            Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder)
        }
        if ($code -ne 0) { return $code }
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder, '--end-trial')
        & (Join-Path $PSScriptRoot '..\eval.ps1') androidworld egress-check --device $Serial --trial $folder
        if ($LASTEXITCODE -ne 0) { return $LASTEXITCODE }
        Invoke-AndroidWorldPython -Root $Root -Arguments @((Join-Path $paths.Folder 'summary.py'), $folder) | Out-Null
        0
    } finally {
        Invoke-SettingsCommand -Serial $Serial -Command 'settings put global auto_time 1' | Out-Null
        Invoke-SettingsCommand -Serial $Serial -Command 'settings put global auto_time_zone 1' | Out-Null
    }
}
