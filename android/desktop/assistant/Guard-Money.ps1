#Requires -Version 7
# PreToolUse hook for the money read: the one YNAB read tool and nothing else.
$ErrorActionPreference = 'Stop'
try {
    Import-Module (Join-Path $PSScriptRoot 'Money.psm1') -Force -DisableNameChecking
    $call = [Console]::In.ReadToEnd() | ConvertFrom-Json -AsHashtable
    $decision = Get-MoneyDecision "$($call['tool_name'])"
}
catch { $decision = 'deny' }

@{ hookSpecificOutput = @{ hookEventName = 'PreToolUse'; permissionDecision = $decision; permissionDecisionReason = 'LifeOps money read' } } |
    ConvertTo-Json -Compress -Depth 4
exit 0
