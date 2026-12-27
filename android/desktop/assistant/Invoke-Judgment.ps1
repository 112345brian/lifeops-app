#Requires -Version 7
# Called by the watcher: puts one message into today's session and prints the reply as one line of JSON.
param(
    [Parameter(Mandatory)][string]$MessageFile,
    [string]$Model,
    [string]$GrantFile,
    [string]$Claude
)

$ErrorActionPreference = 'Stop'
try {
    Import-Module (Join-Path $PSScriptRoot 'Judgment.psm1') -Force -DisableNameChecking
    [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
    $result = Invoke-Judgment -Message (Get-Content -LiteralPath $MessageFile -Raw) -ScriptDir $PSScriptRoot `
        -Model $Model -GrantFile $GrantFile -Claude $Claude
}
catch { $result = @{ status = 'notstarted'; reason = $_.Exception.Message } }
$result | ConvertTo-Json -Compress
exit 0
