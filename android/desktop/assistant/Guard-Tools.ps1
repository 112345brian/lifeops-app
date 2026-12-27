#Requires -Version 7
# PreToolUse hook: anything that changes something asks first; shells are refused.
param([string]$RuntimeDir)

$ErrorActionPreference = 'Stop'
try {
    Import-Module (Join-Path $PSScriptRoot 'Assistant.psm1') -Force -DisableNameChecking
    if (-not $RuntimeDir) { $RuntimeDir = Get-AssistantRuntimeDir }
    $call = [Console]::In.ReadToEnd() | ConvertFrom-Json -AsHashtable
    if (-not $call['tool_name']) { throw 'No tool name.' }
    $decision = Get-ToolDecision $call['tool_name'] $call['tool_input'] $RuntimeDir
}
catch { $decision = 'ask' }

if ($decision) {
    @{ hookSpecificOutput = @{ hookEventName = 'PreToolUse'; permissionDecision = $decision; permissionDecisionReason = 'LifeOps assistant' } } |
        ConvertTo-Json -Compress -Depth 4
}
exit 0
