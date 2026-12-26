# The PowerShell side of plan 9B, Kestrel on Google's AndroidWorld: the benchmark AVDs' serials (kestrel-aw and its clones
# kestrel-aw2 and kestrel-aw3), the owner's one step there, his Copilot sign-in (scripts\androidworld.ps1 -Command profile),
# the live probes (-Command probe), the runs and their shards side by side (-Parallel). Dot-source it after
# scripts\lib\Kestrel.ps1, scripts\lib\Session.ps1 and scripts\lib\DeviceGuard.ps1.

# The serial of the benchmark AVD $Name (kestrel-aw without a name), emulator-<its fixed console port> (scripts\lib\test-avds.json).
function Get-BenchmarkSerial([string]$Name) {
    $avd = Get-BenchmarkAvd -Name $Name
    if (-not $avd) { throw "$Name is no benchmark AVD of $TestAvdsFile; use one of: $(@(Get-BenchmarkAvds | ForEach-Object Name) -join ', ')." }
    "emulator-$($avd.Port)"
}


# The device that the watchdog of scripts\androidworld.ps1 -Command $Command watches: the benchmark AVD $Avd (kestrel-aw
# without a name), or none for the commands that use no device (install, test, results and scoreboard) and for a run
# with -Parallel, whose shards are watched runs of their own, each watching its AVD (Invoke-BenchmarkParallelRun).
function Get-BenchmarkWatchSerial([string]$Command, [string]$Avd, [switch]$Parallel) {
    if ($Parallel -or $Command -in 'install', 'test', 'results', 'scoreboard') { return '' }
    Get-BenchmarkSerial $Avd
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

# The lock of the benchmark AVD $Name (kestrel-aw without a name) for a command of scripts\androidworld.ps1: taken in
# $Folder for the command and given back after it (Enter-AvdLock), or, with -LockHeld, checked to be held by the caller.
# Returns whether this call took it, so that the caller gives back only what it took; throws when another task holds it,
# or -LockHeld names no lock.
function Enter-BenchmarkLock([string]$Folder, [switch]$LockHeld, [string]$Name) {
    $name = (Get-BenchmarkAvd -Name $Name).Name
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
# capture, which judges Kestrel's traffic and records every other UID's. Returns the folder.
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
        Runtime = Join-Path $folder '.runtime'
        Venv = Join-Path $folder '.venv'
        Cache = Join-Path $folder '.cache'
        Downloads = Join-Path $folder '.cache\downloads'
        Temp = Join-Path $folder '.cache\tmp'
        AppCache = Join-Path $folder '.cache\tmp\android_world\app_data'
        Python = Join-Path $folder '.venv\Scripts\python.exe'
        Platform = Join-Path $folder '.cache\platform.json'
        Installed = Join-Path $folder '.venv\kestrel-installed.json'
        RegressionSample = Join-Path $folder 'regression-sample.json'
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

# The environment of every Python process of the adapter: TEMP and TMP in the git-ignored cache, $Temp or by default
# the folder where AndroidWorld's setup keeps its app data, pip's cache there too, no user site and no user configuration,
# Python and ffmpeg on the PATH of that process only, and the eval tool's command line for the bridge (KESTREL_EVAL_COMMAND).
function Get-AndroidWorldEnvironment([string]$Root, $EvalTool, [string]$Temp) {
    $paths = Get-AndroidWorldPaths $Root
    if (-not $Temp) { $Temp = $paths.Temp }
    New-Item -ItemType Directory -Path $Temp -Force | Out-Null
    $ffmpeg = Join-Path $paths.Runtime 'ffmpeg\bin'
    $environment = [ordered]@{
        TEMP = $Temp
        TMP = $Temp
        KESTREL_APP_CACHE = $paths.AppCache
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
        [IO.File]::WriteAllText($paths.AppData, (($lock | ConvertTo-Json -Depth 5) -replace "`r`n", "`n") + "`n")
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
# A trial's folder, eval-results\androidworld-<name>-<stamp> (git-ignored), or with -Parent $Parent\<name>, with the Kestrel
# part of its manifest, which :tools:eval's open holds the installed Kestrel to (decision 21; New-BenchmarkProbeFolder writes a
# probe's).
function New-BenchmarkTrialFolder([string]$Root, [string]$Name, [string]$Kind, [ValidateSet('a', 'b')][string]$Configuration, [string]$Model, [string]$Parent) {
    $folder = if ($Parent) { Join-Path $Parent $Name } else { Join-Path $Root "eval-results\androidworld-$Name-$(Get-Date -Format 'yyyyMMdd-HHmmss')" }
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
    if ($Kind -in 'round', 'final') { $manifest.kestrel.overrides.routeLearning = 'auto' }
    [IO.File]::WriteAllText((Join-Path $Folder 'manifest.json'), ($manifest | ConvertTo-Json -Depth 5) + "`n")
}

# The temporary folder of AndroidWorld's runner on the benchmark AVD $Serial, one for each AVD in the cache's tmp folder:
# AndroidWorld writes a task's files under fixed names there (a browser task's task.html, Markor's receipt.png) before it
# pushes them, so runners side by side must not share one. Its setup keeps the shared folder, where it downloads the app
# data, which the trials read from KESTREL_APP_CACHE.
function Get-BenchmarkRunTemp([string]$Root, [string]$Serial) {
    Join-Path (Get-AndroidWorldPaths $Root).Temp (Get-BenchmarkAvdOfSerial $Serial).Name
}

# The runner of tools\androidworld (run_kestrel.py, platform_gate.py or forwarder's record) with the arguments, started
# as a child process in the adapter's environment, with $Temp as its temporary folder (Get-AndroidWorldEnvironment); while it connects to kestrel-aw, which AndroidWorld's setup does with
# adb root and so restarts adbd, a watch notice lets the device not answer, until the runner writes $Connected or
# $NoticeMinutes pass. Returns its exit code.
function Invoke-BenchmarkRunner([string]$Root, [string]$Serial, [string[]]$Arguments, $EvalTool, [string]$Connected, [int]$NoticeMinutes = 10, [string]$Temp) {
    $paths = Get-AndroidWorldPaths $Root
    $environment = Get-AndroidWorldEnvironment -Root $Root -EvalTool $EvalTool -Temp $Temp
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
# passed, since Android binds the forwarder a moment after the setting names it.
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
        $code = Invoke-BenchmarkRunner -Root $Root -Serial $Serial -EvalTool $tool -Arguments @((Join-Path $paths.Folder 'platform_gate.py'), '--console_port', "$((Get-BenchmarkAvdOfSerial $Serial).Port)", '--adb_path', (Get-Adb), '--path', $Platform, '--out', $result) -NoticeMinutes 11 -Temp (Get-BenchmarkRunTemp -Root $Root -Serial $Serial)
    } finally {
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $folder, '--end-trial')
    }
    if (Test-Path -LiteralPath $result) { Copy-Item -LiteralPath $result -Destination $paths.Platform -Force; Get-Content -LiteralPath $result | Write-Host }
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
            (Join-Path $paths.Folder 'run_kestrel.py'), '--console_port', "$((Get-BenchmarkAvdOfSerial $Serial).Port)", '--adb_path', (Get-Adb),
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

# B8: a trial (decision 4) in $Folder, a new one's (New-BenchmarkTrialFolder) or a resumed one's: the app data checked
# against the lock; then, until the suite is done, a cold boot of kestrel-aw, androidworld open (which creates or reopens
# the trial's session), the runner with --stop_after $BenchmarkBatch, and androidworld close, also when the runner failed;
# at the end the session's end and the egress check, and in every case the device's automatic time back on. The runner
# stops only with an instance left (run_kestrel.py), so no cold boot follows the last task, and a trial whose tasks are
# done is always ended and judged. -Warm starts the first batch on the running kestrel-aw that the caller verified,
# without a cold boot (a run of named tasks, Invoke-BenchmarkRun); every later batch starts after a cold boot. Returns 0,
# 21 for an abort, 22 for a failed egress check, or the runner's code.
function Invoke-BenchmarkTrial([string]$Root, [string]$Serial, [string]$Folder, [string]$Tasks, [string]$AfterAbort, [switch]$Warm) {
    $paths = Get-AndroidWorldPaths $Root
    Write-Host "The trial's folder is $Folder."
    $problems = @(Test-AndroidWorldAppData -Root $Root)
    if ($problems.Count -gt 0) { throw "AndroidWorld's app data is not the recorded one: $($problems -join '; ')" }
    $tool = Get-EvalToolCommand $Root
    $code = 10
    $first = $true
    try {
        while ($code -eq 10) {
            if (-not ($first -and $Warm)) { Invoke-KestrelColdBoot -Serial $Serial }
            $first = $false
            Invoke-BenchmarkEval @('androidworld', 'open', '--device', $Serial, '--trial', $Folder)
            $arguments = @((Join-Path $paths.Folder 'run_kestrel.py'), '--console_port', "$((Get-BenchmarkAvdOfSerial $Serial).Port)", '--adb_path', (Get-Adb),
                '--checkpoint_dir', (Join-Path $Folder 'checkpoint'), '--trial', $Folder, '--stop_after', "$BenchmarkBatch")
            if ($Tasks) { $arguments += @('--tasks', $Tasks) }
            if ($AfterAbort) { $arguments += @('--after_abort', $AfterAbort) }
            Remove-Item -LiteralPath (Join-Path $Folder 'connected.json') -ErrorAction SilentlyContinue
            try {
                $code = Invoke-BenchmarkRunner -Root $Root -Serial $Serial -EvalTool $tool -Arguments $arguments -Connected (Join-Path $Folder 'connected.json') -NoticeMinutes 15 `
                    -Temp (Get-BenchmarkRunTemp -Root $Root -Serial $Serial)
            } finally {
                # Every batch's capture is closed, also after a failed runner, so that the trial can be resumed or ended.
                try {
                    Invoke-BenchmarkEval @('androidworld', 'actions', '--device', $Serial, '--trial', $Folder)
                } finally {
                    Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $Folder)
                }
            }
        }
        if ($code -ne 0) { return $code }
        Invoke-BenchmarkEval @('androidworld', 'close', '--device', $Serial, '--trial', $Folder, '--end-trial')
        $egress = Invoke-BenchmarkEgressCheck -Serial $Serial -Folder $Folder
        if ($egress -ne 0) { return $egress }
        Invoke-AndroidWorldPython -Root $Root -Arguments @((Join-Path $paths.Folder 'summary.py'), $Folder) | Out-Null
        0
    } finally {
        Invoke-SettingsCommand -Serial $Serial -Command 'settings put global auto_time 1' | Out-Null
        Invoke-SettingsCommand -Serial $Serial -Command 'settings put global auto_time_zone 1' | Out-Null
    }
}

# The egress check of the trial in $Folder (scripts\eval.ps1 androidworld egress-check); returns its exit code, 22 when it failed.
function Invoke-BenchmarkEgressCheck([string]$Serial, [string]$Folder) {
    & (Join-Path $PSScriptRoot '..\eval.ps1') androidworld egress-check --device $Serial --trial $Folder | Out-Host
    $LASTEXITCODE
}

# The instances that the runner runs between two cold boots of kestrel-aw (run_kestrel.py's --stop_after).
$BenchmarkBatch = 10

# --- The fast loop of plan 9B: runs of named tasks and the targeted set (docs\evaluation.md, "The loop of a fix") ----------

# The trials of a round, of which the targeted set reads the causes, and the configuration of round 4's full trials.
$BenchmarkRoundTrials = 3
$BenchmarkRunConfiguration = 'b'

# The configuration of a run of named tasks and of the targeted set: $Configuration, or that of round 4's full trials.
function Get-BenchmarkRunConfiguration([string]$Configuration) { if ($Configuration) { $Configuration } else { $BenchmarkRunConfiguration } }

# Readies kestrel-aw for a run of named tasks: a degraded emulator is cold-booted, which is the guard's one remedy, and any
# other refusal of the health check (Get-EmulatorHealthRefusal), a busy or a misconfigured one, throws its message.
function Confirm-BenchmarkHealthy([string]$Serial) {
    $refusal = Get-EmulatorHealthRefusal -Serial $Serial
    if (-not $refusal) { return }
    if ($refusal.Kind -ne 'Degraded') { throw $refusal.Message }
    Write-Host "kestrel-aw ($Serial) has degraded ($($refusal.Message)); cold-booting it."
    Invoke-KestrelColdBoot -Serial $Serial
}

# Builds this worktree's Kestrel and installs it on kestrel-aw only when its APK is not the installed one (scripts\install.ps1
# -OnlyWhenChanged), then stops Gradle's daemon, all under gradle.lock, the lock of every heavy job, which it waits for as
# every job does (Invoke-JobLock). Its own scripts\gradle.ps1 --stop borrows that lock: under a lock taken by another name,
# the stop waited for the job that held the lock, which was itself (plan 9B, A77). Throws when the install fails.
function Install-BenchmarkBuild([string]$Serial) {
    Invoke-JobLock gradle {
        try {
            Invoke-BenchmarkInstall -Serial $Serial
        } finally {
            Stop-BenchmarkGradle
        }
    }
}

# Builds and installs this worktree's Kestrel on $Serial when its APK changed; throws when the install fails.
function Invoke-BenchmarkInstall([string]$Serial) {
    & (Join-Path $PSScriptRoot '..\install.ps1') -Serial $Serial -OnlyWhenChanged
    if ($LASTEXITCODE -ne 0) { throw "scripts\install.ps1 -Serial $Serial -OnlyWhenChanged ended with exit code $LASTEXITCODE." }
}

# Stops Gradle's daemon through scripts\gradle.ps1, which takes gradle.lock or borrows the caller's.
function Stop-BenchmarkGradle {
    & (Join-Path $PSScriptRoot '..\gradle.ps1') --stop | Out-Null
}

# Throws, naming them, when the worktree $Root has changes that nobody committed in the paths that change a run of Kestrel:
# every path but .gitattributes' kestrel-neutral ones, the rule by which the build records a worktree with changes
# (BuildCommitTask) and :tools:eval's open refuses such a build for a trial. A run of named tasks checks it before it builds.
function Assert-BenchmarkBuildCommitted([string]$Root) {
    $changes = @(& git -C $Root status --porcelain --untracked-files=all -- . ':(exclude,attr:kestrel-neutral)')
    if ($LASTEXITCODE -ne 0) { throw "git status failed in $Root." }
    if ($changes.Count -gt 0) {
        throw ("$Root has changes that nobody committed ($(($changes | ForEach-Object { $_.Substring(3) }) -join ', ')), and a trial runs only the build " +
            'of a commit: commit them first. A replay (-Command replay) sends a request with such a build.')
    }
}

# The first $Count tasks of the stored regression sample (tools\androidworld\regression-sample.json), which spans an app
# for each of its tasks; throws for a count outside 1 to the sample's size.
function Get-BenchmarkRegressionSample([string]$Root, [int]$Count) {
    $tasks = @((Get-Content -LiteralPath (Get-AndroidWorldPaths $Root).RegressionSample -Raw | ConvertFrom-Json).tasks | ForEach-Object { $_.task })
    if ($Count -lt 0 -or $Count -gt $tasks.Count) { throw "-Sample takes 0 to $($tasks.Count), the tasks of the stored regression sample, not $Count." }
    if ($Count -eq 0) { return @() }
    @($tasks[0..($Count - 1)])
}

# The newest $BenchmarkRoundTrials full trials of configuration $Configuration in $Root's eval-results whose causes were
# written (causes.jsonl): trials of kind round or final, newest first by the stamp that ends their folder's name.
function Get-BenchmarkFullTrials([string]$Root, [string]$Configuration) {
    $folders = Get-ChildItem -LiteralPath (Join-Path $Root 'eval-results') -Directory -Filter 'androidworld-*' | Where-Object {
        $manifest = Join-Path $_.FullName 'manifest.json'
        if (-not (Test-Path -LiteralPath (Join-Path $_.FullName 'causes.jsonl')) -or -not (Test-Path -LiteralPath $manifest)) { return $false }
        $read = Get-Content -LiteralPath $manifest -Raw | ConvertFrom-Json
        $read.kind -in 'round', 'final' -and $read.kestrel.configuration -eq $Configuration
    }
    @($folders | Sort-Object { $_.Name.Substring($_.Name.Length - 15) } -Descending | Select-Object -First $BenchmarkRoundTrials | ForEach-Object { $_.FullName })
}

# The tasks whose cause is $Cause (causes.jsonl's id, in any case) in the trials $Folders, each once, in the order of
# their first finding; throws, naming the causes that the trials hold, when none has it.
function Get-BenchmarkCauseTasks([string[]]$Folders, [string]$Cause) {
    $causes = @(foreach ($folder in $Folders) { Get-Content -LiteralPath (Join-Path $folder 'causes.jsonl') | Where-Object { $_.Trim() } | ConvertFrom-Json })
    $tasks = @($causes | Where-Object { $_.id -eq $Cause } | ForEach-Object { $_.task } | Select-Object -Unique)
    if ($tasks.Count -eq 0) {
        throw "No task of $($Folders -join ', ') has the cause '$Cause'; their causes are: $((@($causes | ForEach-Object { $_.id } | Sort-Object -Unique)) -join '; ')."
    }
    $tasks
}

# The targeted set of $Cause: its tasks in the trials $Trials, or in the newest full trials (Get-BenchmarkFullTrials),
# then the first $Sample tasks of the regression sample that are not among them.
function Get-BenchmarkTargetedTasks([string]$Root, [string]$Cause, [int]$Sample, [string[]]$Trials, [string]$Configuration) {
    $folders = if ($Trials) { @($Trials | ForEach-Object { (Resolve-Path -LiteralPath $_).Path }) } else { Get-BenchmarkFullTrials -Root $Root -Configuration $Configuration }
    if ($folders.Count -eq 0) { throw "eval-results holds no full trial of configuration $Configuration with its causes.jsonl; name the trials with -Trials." }
    Write-Host "The causes are read from $($folders -join ', ')."
    $tasks = @(Get-BenchmarkCauseTasks -Folders $folders -Cause $Cause)
    @($tasks) + @(Get-BenchmarkRegressionSample -Root $Root -Count $Sample | Where-Object { $_ -notin $tasks })
}

# The per-task scoreboard (tools\androidworld\scoreboard.py, docs\evaluation.md) of the trials under $Results of
# configuration $Configuration and model $Model at the commit $Head (HEAD by default) of $Root's repository, written into
# a new file eval-results\androidworld-scoreboard-<stamp>.json of $Root, whose path it returns; its summary goes to the
# console. Throws when scoreboard.py fails.
function Invoke-BenchmarkScoreboard([string]$Root, [string]$Results, [string]$Configuration, [string]$Model, [string]$Head) {
    $out = Join-Path $Root "eval-results\androidworld-scoreboard-$(Get-Date -Format 'yyyyMMdd-HHmmss').json"
    $arguments = @((Join-Path (Get-AndroidWorldPaths $Root).Folder 'scoreboard.py'), '--root', $Root, '--results', $Results, '--out', $out, '--configuration', $Configuration)
    if ($Model) { $arguments += @('--model', $Model) }
    if ($Head) { $arguments += @('--head', $Head) }
    $code = Invoke-AndroidWorldPython -Root $Root -Arguments $arguments
    if ($code -ne 0) { throw "scoreboard.py ended with exit code $code." }
    $out
}

# The scoreboard's tasks to measure again (its remeasure list: the stale and the never measured tasks, quickest first)
# over this worktree's eval-results, or the first $First of them; throws when there is none.
function Get-BenchmarkStaleTasks([string]$Root, [string]$Configuration, [string]$Model, [Nullable[int]]$First) {
    $board = Invoke-BenchmarkScoreboard -Root $Root -Results (Join-Path $Root 'eval-results') -Configuration $Configuration -Model $Model
    $tasks = @((Get-Content -LiteralPath $board -Raw | ConvertFrom-Json).remeasure | ForEach-Object { $_.task })
    if ($tasks.Count -eq 0) { throw 'The scoreboard has no task to measure again: every task is measured at HEAD.' }
    if ($null -eq $First) { return $tasks }
    if ($First -lt 1 -or $First -gt $tasks.Count) { throw "-First takes 1 to $($tasks.Count), the scoreboard's tasks to measure again, not $First." }
    @($tasks[0..($First - 1)])
}

# A run's lines, one for each task of each trial in $Trials: its trial, task, attempt, whether AndroidWorld scored it a
# pass, Kestrel's steps, AI Credits, end and audit, and the files of its transcript and of its requests' record.
function Get-BenchmarkRunLines([string[]]$Trials) {
    foreach ($trial in $Trials) {
        $tasks = Join-Path $trial 'tasks.jsonl'
        if (-not (Test-Path -LiteralPath $tasks)) { continue }
        foreach ($record in @(Get-Content -LiteralPath $tasks | Where-Object { $_.Trim() } | ConvertFrom-Json)) {
            $line = $record.line
            [pscustomobject]@{
                Trial = Split-Path -Leaf $trial
                Task = $record.task
                Attempt = $record.attempt
                Pass = ($record.score -eq 1.0)
                Steps = $line.steps
                Credits = $line.credits
                End = $line.termination
                Audit = $line.audit
                Transcript = if ($record.attempt) { Join-Path $trial "transcripts\$($record.attempt).jsonl" } else { $null }
                Requests = if ($record.attempt) { Join-Path $trial "requests\$($record.attempt).jsonl" } else { $null }
            }
        }
    }
}

# The console line of a run's line (Get-BenchmarkRunLines).
function Format-BenchmarkRunLine($Line) {
    $pass = if ($Line.Pass) { 'pass' } else { 'FAIL' }
    "{0,-40} {1,-4} steps={2} credits={3} end={4} audit={5} transcript={6}" -f $Line.Task, $pass, $Line.Steps, $Line.Credits, $Line.End, $Line.Audit, $Line.Transcript
}

# A run of the named tasks $Names on the running benchmark AVD $Serial that the caller verified (plan 9B's fast loop): this
# worktree's committed build (Assert-BenchmarkBuildCommitted), installed only when its APK changed (Install-BenchmarkBuild),
# then $Repeat trials of configuration $Configuration, each in a folder of its own under the run's folder
# eval-results\androidworld-<Name>-<stamp>, which starts without a cold boot (Invoke-BenchmarkTrial -Warm) after the health
# check (Confirm-BenchmarkHealthy). It writes the run's results.json (Complete-BenchmarkRun), prints a line for each task and
# the time of each part, and returns the first trial's code that is not 0, or 0. A shard of a run side by side
# (Invoke-BenchmarkParallelRun) runs -Into the parent's run folder, names its trials after its AVD (trial-<n>-<AVD>), and
# leaves the results to the parent, which merges every shard's.
function Invoke-BenchmarkRun([string]$Root, [string]$Serial, [string[]]$Names, [int]$Repeat, [string]$Configuration, [string]$Model, [string]$Name, [string]$Into) {
    if ($Names.Count -eq 0) { throw 'A run needs the tasks that it runs (-Tasks <a,b>).' }
    if ($Repeat -lt 1) { throw "-Repeat takes the number of trials, 1 or more, not $Repeat." }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    Assert-BenchmarkBuildCommitted -Root $Root
    Install-BenchmarkBuild -Serial $Serial
    Write-Host ("The build took {0:N0} s." -f $clock.Elapsed.TotalSeconds)
    $run = if ($Into) { $Into } else { New-BenchmarkRunFolder -Root $Root -Name $Name }
    $suffix = if ($Into) { "-$((Get-BenchmarkAvdOfSerial $Serial).Name)" } else { '' }
    Write-Host "The run's folder is $run; the tasks on $Serial are $($Names -join ', ')."
    $code = 0
    for ($number = 1; $number -le $Repeat; $number++) {
        $started = $clock.Elapsed
        Confirm-BenchmarkHealthy -Serial $Serial
        $trial = New-BenchmarkTrialFolder -Root $Root -Name "trial-$number$suffix" -Kind 'part' -Configuration $Configuration -Model $Model -Parent $run
        $ended = Invoke-BenchmarkTrial -Root $Root -Serial $Serial -Folder $trial -Tasks ($Names -join ',') -Warm
        Write-Host ("Trial {0} on {1} took {2:N0} s." -f $number, $Serial, ($clock.Elapsed - $started).TotalSeconds)
        if ($ended -ne 0) {
            $code = $ended
            break
        }
    }
    if (-not $Into) { Complete-BenchmarkRun -Run $run -Seconds $clock.Elapsed.TotalSeconds }
    $code
}

# A new run's folder, eval-results\androidworld-<Name>-<stamp> of $Root.
function New-BenchmarkRunFolder([string]$Root, [string]$Name) {
    $run = Join-Path $Root "eval-results\androidworld-$Name-$(Get-Date -Format 'yyyyMMdd-HHmmss')"
    New-Item -ItemType Directory -Path $run -Force | Out-Null
    $run
}

# Writes the lines of every trial of the run $Run (its trial-* folders, those of every AVD of a run side by side) into the
# run's one results.json, and prints a line for each task and the run's sum with its time, $Seconds. The trial folders stay
# as the runner wrote them, the run's folder and its trial folders, which the scoreboard reads (scoreboard.py, trial_folders).
function Complete-BenchmarkRun([string]$Run, [double]$Seconds) {
    $trials = @(Get-ChildItem -LiteralPath $Run -Directory -Filter 'trial-*' | Sort-Object Name | ForEach-Object { $_.FullName })
    $lines = @(Get-BenchmarkRunLines -Trials $trials)
    $results = Join-Path $Run 'results.json'
    [IO.File]::WriteAllText($results, (ConvertTo-Json -Depth 3 -InputObject @($lines)) + "`n")
    foreach ($line in $lines) { Write-Host (Format-BenchmarkRunLine $line) }
    Write-Host ("{0} of {1} passed; the run took {2:N0} s; its results are in {3}." -f @($lines | Where-Object Pass).Count, $lines.Count, $Seconds, $results)
}

# --- Runs side by side on the benchmark AVDs (-Parallel) ------------------------------------------------------------------

# Takes, in $Folder, the lock of every benchmark AVD that nobody holds now, in the registry's order, and returns their names;
# a held one is left as it is.
function Enter-FreeBenchmarkLocks([string]$Folder) {
    foreach ($avd in Get-BenchmarkAvds) {
        if (Enter-AvdLock -AvdName $avd.Name -Folder $Folder -Owner 'androidworld.ps1 -Parallel') { $avd.Name }
    }
}

# Starts the benchmark AVDs $Names that do not run, one after the other (Start-KestrelEmulator, under the lock of every
# emulator start, which checks this computer's room first), before any shard builds or runs, so that no start reads a
# room that a shard's work takes; returns the names of those that run. One that cannot start is left out of the run, with
# the reason, and its lock in $LockFolder is given back.
function Start-BenchmarkAvds([string[]]$Names, [string]$LockFolder) {
    foreach ($name in $Names) {
        try {
            Start-KestrelEmulator -AvdName $name -Window $false | Out-Null
            $name
        } catch {
            Write-Host "$name is left out of the run: $($_.Exception.Message)"
            Exit-AvdLock -AvdName $name -Folder $LockFolder
        }
    }
}

# The tasks $Names split for $Count benchmark AVDs: round robin in their order, so that each shard gets a like share of
# the list, and no more shards than tasks. Returns the shards, each an array.
function Split-BenchmarkTasks([string[]]$Names, [int]$Count) {
    if (@($Names).Count -eq 0) { throw 'A run needs the tasks that it runs (-Tasks <a,b>).' }
    if ($Count -lt 1) { throw "No benchmark AVD is free: another task holds the lock of each of $(@(Get-BenchmarkAvds | ForEach-Object Name) -join ', ')." }
    $shards = @(for ($shard = 0; $shard -lt [Math]::Min($Count, $Names.Count); $shard++) { , [Collections.Generic.List[string]]::new() })
    for ($index = 0; $index -lt $Names.Count; $index++) { $shards[$index % $shards.Count].Add($Names[$index]) }
    foreach ($shard in $shards) { , @($shard) }
}

# The parameters of scripts\androidworld.ps1 for the shard $Tasks on the benchmark AVD $Avd: a run of named tasks under
# the lock that the parent holds in $LockFolder, into the parent's run folder $Run.
function Get-BenchmarkShardArguments([string[]]$Tasks, [string]$Avd, [string]$LockFolder, [string]$Run, [int]$Repeat, [string]$Configuration, [string]$Model) {
    @('-Command', 'run', '-Tasks', ($Tasks -join ','), '-Avd', $Avd, '-LockHeld', '-LockFolder', $LockFolder, '-Into', $Run,
        '-Repeat', "$Repeat", '-Configuration', $Configuration) + $(if ($Model) { @('-Model', $Model) } else { @() })
}

# Starts the shard $Tasks on the benchmark AVD $Avd as a process of its own: scripts\androidworld.ps1 in this PowerShell,
# without this run's watch log, so that it is a watched run of its own whose watchdog watches its AVD, and whose output
# its watchdog shows on this run's output. Returns the shard: its AVD and its process.
function Start-BenchmarkShard([string[]]$Tasks, [string]$Avd, [string]$LockFolder, [string]$Run, [int]$Repeat, [string]$Configuration, [string]$Model) {
    $arguments = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', (Join-Path $PSScriptRoot '..\androidworld.ps1')) +
        (Get-BenchmarkShardArguments -Tasks $Tasks -Avd $Avd -LockFolder $LockFolder -Run $Run -Repeat $Repeat -Configuration $Configuration -Model $Model)
    $log = [Environment]::GetEnvironmentVariable($WatchdogLogVariable)
    try {
        [Environment]::SetEnvironmentVariable($WatchdogLogVariable, $null)
        $process = Start-Process -FilePath (Get-Process -Id $PID).Path -ArgumentList ($arguments | ForEach-Object { '"' + $_.Replace('"', '\"') + '"' }) -NoNewWindow -PassThru
        # The process's handle, read once at its start, keeps its exit code readable after it ends.
        $null = $process.Handle
    } finally {
        [Environment]::SetEnvironmentVariable($WatchdogLogVariable, $log)
    }
    [pscustomobject]@{ Avd = $Avd; Process = $process }
}

# The longest that a shard may run: the manifest's limit of a task's minutes for each of its tasks and trials, and an hour
# for the build, the emulator's start and the session's open and close.
function Get-BenchmarkShardMinutes([int]$Tasks, [int]$Repeat) { [Math]::Min(1440, 60 + 60 * $Tasks * $Repeat) }

# Waits for the processes of the shards $Shards to end, at most $Minutes, and returns their exit codes in their order; a
# shard that has not ended then is stopped (its watchdog's process ends, and its run stops as at Ctrl+C) and counts as
# stalled ($WatchdogStallExitCode).
function Wait-BenchmarkShards($Shards, [int]$Minutes) {
    $deadline = [DateTime]::UtcNow.AddMinutes($Minutes)
    foreach ($shard in $Shards) {
        $left = [Math]::Max(0, [int]($deadline - [DateTime]::UtcNow).TotalMilliseconds)
        if ($shard.Process.WaitForExit($left)) {
            $shard.Process.WaitForExit()
            $shard.Process.ExitCode
        } else {
            Write-Host "The shard on $($shard.Avd) did not end within $Minutes minutes; it is stopped."
            Stop-Process -Id $shard.Process.Id -ErrorAction SilentlyContinue
            $WatchdogStallExitCode
        }
    }
}

# A run of the named tasks $Names side by side on every benchmark AVD that is free (-Parallel; plan 9B's fast loop): this
# worktree's committed build is checked first (Assert-BenchmarkBuildCommitted) and the build's JDK named for every shard
# (Get-KestrelJdk); it takes the lock of each free benchmark
# AVD (Enter-FreeBenchmarkLocks), gives back those that the tasks do not need, starts those AVDs one after the other and
# leaves out one that cannot start (Start-BenchmarkAvds), splits the tasks across the rest (Split-BenchmarkTasks), starts
# each shard on its AVD (Start-BenchmarkShard, a run of named tasks with its own watchdog, build check,
# start of its emulator, health check, session, capture and egress check), waits for them all, merges their trials into
# the run's one results.json (Complete-BenchmarkRun) and gives the locks back. Returns the first shard's code that is not 0,
# or 0.
function Invoke-BenchmarkParallelRun([string]$Root, [string]$LockFolder, [string[]]$Names, [int]$Repeat, [string]$Configuration, [string]$Model, [string]$Name) {
    if ($Repeat -lt 1) { throw "-Repeat takes the number of trials, 1 or more, not $Repeat." }
    $clock = [Diagnostics.Stopwatch]::StartNew()
    Assert-BenchmarkBuildCommitted -Root $Root
    # The build's JDK, named once here (Get-KestrelJdk keeps it in KESTREL_BUILD_JDK), which every shard inherits: a shard
    # that asked Gradle itself ran Gradle outside gradle.lock, and another shard's stop of Gradle after its build ended it.
    Get-KestrelJdk | Out-Null
    $held = @(Enter-FreeBenchmarkLocks -Folder $LockFolder)
    $shards = @()
    try {
        foreach ($idle in @($held | Select-Object -Skip $Names.Count)) { Exit-AvdLock -AvdName $idle -Folder $LockFolder }
        $held = @(Start-BenchmarkAvds -Names @($held | Select-Object -First $Names.Count) -LockFolder $LockFolder)
        $split = @(Split-BenchmarkTasks -Names $Names -Count $held.Count)
        $run = New-BenchmarkRunFolder -Root $Root -Name $Name
        Write-Host "The run's folder is $run; its $($Names.Count) tasks run side by side on $($held -join ', ')."
        for ($index = 0; $index -lt $held.Count; $index++) {
            $shards += Start-BenchmarkShard -Tasks $split[$index] -Avd $held[$index] -LockFolder $LockFolder -Run $run -Repeat $Repeat -Configuration $Configuration -Model $Model
        }
        $minutes = Get-BenchmarkShardMinutes -Tasks (@($split | ForEach-Object { $_.Count }) | Measure-Object -Maximum).Maximum -Repeat $Repeat
        $notice = Open-WatchNotice -Reason "the shards on $($held -join ', '), each a watched run of its own" -Minutes $minutes -Quiet
        try {
            $codes = @(Wait-BenchmarkShards -Shards $shards -Minutes $minutes)
        } finally {
            Close-WatchNotice $notice
        }
        for ($index = 0; $index -lt $shards.Count; $index++) { Write-Host "The shard on $($shards[$index].Avd) ended with exit code $($codes[$index])." }
        Complete-BenchmarkRun -Run $run -Seconds $clock.Elapsed.TotalSeconds
        @($codes | Where-Object { $_ -ne 0 }) + @(0) | Select-Object -First 1
    } finally {
        foreach ($shard in $shards) {
            if ($shard.Process -and -not $shard.Process.HasExited) { Stop-Process -Id $shard.Process.Id -ErrorAction SilentlyContinue }
        }
        foreach ($avd in $held) { Exit-AvdLock -AvdName $avd -Folder $LockFolder }
    }
}

# The replay of $Task's request at $Step ($Request: step or audit) in the trial $Trial, sent $Samples times by the installed
# build on kestrel-aw (scripts\eval.ps1 androidworld replay, BenchmarkReplay in :tools:eval), which prints each sample's
# choice against the run's and keeps the result in the trial's replays folder. Returns its exit code.
function Invoke-BenchmarkReplay([string]$Serial, [string]$Trial, [string]$Task, [int]$Step, [string]$Request, [int]$Samples) {
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $folder = (Resolve-Path -LiteralPath $Trial).Path
    & (Join-Path $PSScriptRoot '..\eval.ps1') androidworld replay --device $Serial --trial $folder --task $Task --step "$Step" --kind $Request --samples "$Samples" | Out-Host
    $code = $LASTEXITCODE
    Write-Host ("The replay took {0:N0} s." -f $clock.Elapsed.TotalSeconds)
    $code
}
