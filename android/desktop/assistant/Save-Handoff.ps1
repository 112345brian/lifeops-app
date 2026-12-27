#Requires -Version 7
# Stop hook: merges the session's handoff draft into the context file after each reply.
param([string]$RuntimeDir)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'Assistant.psm1') -Force -DisableNameChecking
if (-not $RuntimeDir) { $RuntimeDir = Get-AssistantRuntimeDir }

try {
    $config = Get-AssistantConfig $RuntimeDir
    $merge = Update-Handoff -ContextPath $config.contextPath -DraftPath (Join-Path $RuntimeDir 'handoff.md') `
        -BackupDir (Join-Path $RuntimeDir 'backups') -MaxChars $config.handoffMaxChars -MaxEntries $config.handoffMaxEntries
    if ($merge.Status -eq 'refused') {
        @{ systemMessage = "Handoff not saved: $($merge.Reason)" } | ConvertTo-Json -Compress
    }
}
catch { @{ systemMessage = "Handoff not saved: $($_.Exception.Message)" } | ConvertTo-Json -Compress }
exit 0
