# Host conventions shared by the build scripts. Windows PowerShell 5.1 has no $IsWindows.
function Test-KestrelWindows { [Environment]::OSVersion.Platform -eq [PlatformID]::Win32NT }

function Get-HostProgramName([string]$Name, [string]$WindowsSuffix = '.exe') {
    if (Test-KestrelWindows) { "$Name$WindowsSuffix" } else { $Name }
}

function Get-HostHome {
    if (Test-KestrelWindows) {
        if ($env:USERPROFILE) { return $env:USERPROFILE }
    } elseif ($env:HOME) {
        return $env:HOME
    }

    [Environment]::GetFolderPath('UserProfile')
}

function Get-HostTar {
    if (Test-KestrelWindows) { Join-Path $env:SystemRoot 'System32/tar.exe' } else { 'tar' }
}

function Resolve-ToolchainDirectory([string]$Path, [string]$Setting) {
    if (-not $Path) { throw "Set $Setting to an existing directory." }
    if (-not (Test-Path -LiteralPath $Path -PathType Container)) { throw "$Setting directory not found at $Path." }
    (Get-Item -LiteralPath $Path).FullName
}

# The Android SDK that the scripts use. The JDK is not part of it: the build has one JDK, which
# gradle\gradle-daemon-jvm.properties defines and Gradle provisions, and the scripts that run a tool of a JDK take that one
# (Use-KestrelJdk in scripts\lib\Repository.ps1).
function Get-KestrelToolchain {
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk -and (Test-KestrelWindows)) { $sdk = 'D:\AndroidVMs\SDK' }
    $sdk = Resolve-ToolchainDirectory -Path $sdk -Setting 'ANDROID_HOME or ANDROID_SDK_ROOT'
    if ($env:ANDROID_HOME -and $env:ANDROID_SDK_ROOT) {
        $other = Resolve-ToolchainDirectory -Path $env:ANDROID_SDK_ROOT -Setting 'ANDROID_SDK_ROOT'
        $comparison = if (Test-KestrelWindows) { [StringComparison]::OrdinalIgnoreCase } else { [StringComparison]::Ordinal }
        if (-not [string]::Equals($sdk, $other, $comparison)) {
            throw 'ANDROID_HOME and ANDROID_SDK_ROOT name different SDK directories; set them to the same SDK.'
        }
    }
    [pscustomobject]@{ AndroidHome = $sdk }
}

# Whether this host runs the scripts' devices: their emulators, the test devices on adb and the watchdog of their runs.
# The hosted job opts in only after checking KVM's API and the pinned emulator's own accelerator check.
function Test-DeviceHost {
    (Test-KestrelWindows) -or ($env:GITHUB_ACTIONS -ceq 'true' -and $env:RUNNER_ENVIRONMENT -ceq 'github-hosted' -and
        $env:RUNNER_OS -ceq 'Linux' -and $env:KESTREL_CLEAN_KVM -ceq 'verified' -and (Test-Path -LiteralPath '/dev/kvm'))
}

# Refuses $Operation, a device script ('scripts/<name>.ps1') or a native device operation, on a host that runs no device
# (Test-DeviceHost), before it reads the toolchain, starts a process or reaches a device.
function Assert-DeviceHost([string]$Operation) {
    if (-not (Test-DeviceHost)) {
        throw "$Operation runs only on a device host: use Windows or the hosted clean KVM gate (docs/testing.md, `"Linux and cloud device runs`")."
    }
}
