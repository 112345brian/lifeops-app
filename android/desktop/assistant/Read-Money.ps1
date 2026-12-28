#Requires -Version 7
# Called by the watcher: prints what the YNAB connector returned, as one line of JSON.
param([string]$Claude)

$ErrorActionPreference = 'Stop'
try {
    Import-Module (Join-Path $PSScriptRoot 'Money.psm1') -Force -DisableNameChecking
    [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
    $result = Invoke-Money -ScriptDir $PSScriptRoot -Claude $Claude
}
catch { $result = @{ status = 'failed'; reason = $_.Exception.Message } }
$result | ConvertTo-Json -Compress
exit 0
