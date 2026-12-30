# Compares the files of core\voice\src\main\cpp\speexdsp with SpeexDSP's release, from which they were copied unchanged, or
# copies them again with -Update, as for a new version: change $Version and $Hash here first, then run the measurement of
# the design spec's section 8.11 again. COPYING is the release's licence, which licences\speexdsp.txt repeats for the app.
# Example: scripts\speexdsp-sources.ps1
[CmdletBinding()]
param([switch]$Update)
$ErrorActionPreference = 'Stop'
$Version = '1.2.1'
$Hash = '8C777343E4A6399569C72ABC38A95B24DB56882C83DBDB6C6424A5F4AEB54D3D'

$root = Split-Path -Parent $PSScriptRoot
$sources = Join-Path $root 'core\voice\src\main\cpp\speexdsp'
$work = Join-Path $root 'build\speexdsp'
$archive = Join-Path $work "speexdsp-$Version.tar.gz"
New-Item -ItemType Directory -Force $work | Out-Null
try {
    Invoke-WebRequest "https://downloads.xiph.org/releases/speex/speexdsp-$Version.tar.gz" -OutFile $archive -UseBasicParsing
    if ((Get-FileHash $archive -Algorithm SHA256).Hash -ne $Hash) { throw "The archive of SpeexDSP $Version has another SHA-256 hash" }
    & tar -xf $archive -C $work
    if ($LASTEXITCODE -ne 0) { throw 'tar could not extract the archive' }
    $release = Join-Path $work "speexdsp-$Version"
    $different = foreach ($file in Get-ChildItem $sources -Recurse -File) {
        $name = $file.FullName.Substring($sources.Length + 1)
        $folder = if ($name -eq 'COPYING') { $release } elseif ($name.StartsWith('speex\')) { Join-Path $release 'include' } else { Join-Path $release 'libspeexdsp' }
        $original = Join-Path $folder $name
        if ($Update) {
            Copy-Item -LiteralPath $original -Destination $file.FullName
        } elseif ((Get-FileHash $original).Hash -ne (Get-FileHash $file.FullName).Hash) {
            $name
        }
    }
    if ($different) { throw "These files differ from SpeexDSP ${Version}: $($different -join ', ')" }
    Write-Output $(if ($Update) { "The files are SpeexDSP $Version's now." } else { "The files are SpeexDSP $Version's." })
} finally {
    Remove-Item -LiteralPath $work -Recurse -Force
}
