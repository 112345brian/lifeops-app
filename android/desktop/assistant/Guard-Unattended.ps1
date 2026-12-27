#Requires -Version 7
# PreToolUse hook for unattended runs: the LifeOps read tools, plus what this run's grant names.
param([string]$GrantFile)
$ErrorActionPreference = 'Stop'
try {
    Import-Module (Join-Path $PSScriptRoot 'Judgment.psm1') -Force -DisableNameChecking
    $call = [Console]::In.ReadToEnd() | ConvertFrom-Json -AsHashtable
    $decision = Get-UnattendedDecision "$($call['tool_name'])" $call['tool_input'] (Read-Grant $GrantFile)
}
catch { $decision = 'deny' }

@{ hookSpecificOutput = @{ hookEventName = 'PreToolUse'; permissionDecision = $decision; permissionDecisionReason = 'LifeOps unattended run' } } |
    ConvertTo-Json -Compress -Depth 4
exit 0
