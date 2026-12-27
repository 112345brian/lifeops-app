#Requires -Version 7
# Starts (or resumes) today's planning session with Remote Control on.
# -DryRun prepares the files and prints the command without starting anything.
param([switch]$DryRun)

$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'Assistant.psm1') -Force -DisableNameChecking

function Stop-WithMessage([string]$Message) {
    Write-Host $Message -ForegroundColor Red
    "$(Get-Date -Format s) $Message" | Add-Content -LiteralPath (Join-Path $runtime 'launcher.log')
    # Keep the window from vanishing when the scheduled task opened it.
    if (-not $DryRun -and -not [Console]::IsInputRedirected) { Read-Host 'Enter to close' | Out-Null }
    exit 1
}

$runtime = Get-AssistantRuntimeDir
New-Item -ItemType Directory -Force $runtime | Out-Null
try {
    $config = Get-AssistantConfig $runtime
    $now = Get-Date
    $context = $config.contextPath
    $draft = Join-Path $runtime 'handoff.md'
    $backups = Join-Path $runtime 'backups'

    # Held for as long as today's session runs; released by the OS if anything crashes.
    $lock = $null
    if (-not $DryRun) {
        # A short wait: the watcher takes this lock for an instant to see whether it is held.
        $lock = Open-Lock (Join-Path $runtime "running-$($now.ToString('yyyy-MM-dd')).lock") -WaitSeconds 2
        if (-not $lock) { Write-Host "Today's session is already running."; exit 0 }
        # Let a message the watcher is putting into this session finish first.
        $judging = Open-Lock (Join-Path $runtime 'judging.lock') -WaitSeconds 330
        if ($judging) { $judging.Dispose() }
    }

    if (Initialize-Context $context (Join-Path $PSScriptRoot 'context.template.md') $backups) {
        Write-Host "Created $context. Fill in the facts section."
    }
    $merge = Update-Handoff -ContextPath $context -DraftPath $draft -BackupDir $backups `
        -MaxChars $config.handoffMaxChars -MaxEntries $config.handoffMaxEntries
    if ($merge.Status -eq 'refused') { Write-Warning "Handoff not saved: $($merge.Reason) Draft kept at $draft" }

    $session = Get-DailySession $runtime $now
    $processes = @(Get-CimInstance Win32_Process -Filter "Name='claude.exe' OR Name='node.exe'" |
            Where-Object { $_.CommandLine })
    if (-not $DryRun -and ($processes | Where-Object { $_.CommandLine.Contains($session.SessionId) })) {
        Write-Host "Today's session is already running."; exit 0
    }
    if (-not $DryRun -and $config.closePreviousDays -and $session.Previous) {
        # Only processes this launcher started: their command line carries the id it generated.
        $processes | Where-Object { $_.CommandLine.Contains($session.Previous) } |
            ForEach-Object { Stop-Process -Id $_.ProcessId -ErrorAction SilentlyContinue }
    }

    $promptFile = Join-Path $runtime 'system-prompt.md'
    $settingsFile = Join-Path $runtime 'session-settings.json'
    $mcpFile = Join-Path $runtime 'mcp.json'
    New-SystemPrompt -ContextText (Read-ContextText $context).Text -ContextPath $context -DraftPath $draft -Now $now `
        -MaxChars $config.promptMaxChars -HandoffMaxChars $config.handoffMaxChars | Set-Content -LiteralPath $promptFile
    New-SessionSettings $PSScriptRoot $runtime ([bool]$config.claudeAiConnectors) | ConvertTo-Json -Depth 8 |
        Set-Content -LiteralPath $settingsFile
    $config.lifeopsMcpServer = Resolve-LifeOpsServer $config.lifeopsMcpServer $PSScriptRoot
    Get-McpConfig $config.lifeopsMcpServer | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $mcpFile
    if (-not $config.lifeopsMcpServer) { Write-Warning 'No task server: run gradlew :desktop:mcpInstall, or set lifeopsMcpServer in config.json.' }

    $flag = if (Test-TranscriptExists $session.SessionId) { '--resume' } else { '--session-id' }
    $claudeArgs = @(
        '--remote-control', "LifeOps $($session.Date)"
        $flag, $session.SessionId
        '--append-system-prompt-file', $promptFile
        '--settings', $settingsFile
        '--strict-mcp-config', '--mcp-config', $mcpFile
        '--permission-mode', 'manual'
    )
    if (-not $config.useUserSettings) { $claudeArgs += '--setting-sources', 'project,local' }

    if ($DryRun) {
        Write-Host "cd $runtime"
        Write-Host ('claude ' + (($claudeArgs | ForEach-Object { if ($_ -match '\s') { "`"$_`"" } else { $_ } }) -join ' '))
        exit 0
    }

    # Subscription login only: Remote Control refuses API keys.
    Remove-Item Env:ANTHROPIC_API_KEY, Env:ANTHROPIC_AUTH_TOKEN -ErrorAction SilentlyContinue
    Set-Location -LiteralPath $runtime
    & claude @claudeArgs
    if ($LASTEXITCODE -ne 0) { Stop-WithMessage "claude exited with code $LASTEXITCODE." }
}
catch { Stop-WithMessage $_.Exception.Message }
