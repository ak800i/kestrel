# Inspect a script's exception, not PowerShell's terminal-width-dependent rendering of it.
param([string]$Script)
try {
    & $Script @args
    exit $LASTEXITCODE
} catch {
    [Console]::Error.WriteLine($_.Exception.Message)
    exit 1
}
