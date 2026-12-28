# Reads the month's YNAB categories through the YNAB connector of Claude on this computer.
# The figures come from the tool's own result; the model only makes the call. No side effects on import.

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot 'Judgment.psm1') -DisableNameChecking

$script:Server = 'claude.ai YNAB'
# The only tool this run may call. It reads. Never add a tool that writes.
$script:MoneyTools = , 'mcp__claude_ai_YNAB__list_current_month'
# Denied by name as well, so that a looser setting elsewhere cannot let one through.
$script:YnabWriteTools = @('create_category', 'create_scheduled_transaction', 'create_transaction', 'update_categories',
    'update_category_group', 'update_month_categories', 'update_scheduled_transaction', 'update_transactions' |
        ForEach-Object { "mcp__claude_ai_YNAB__$_" })

function Get-MoneyTools { $script:MoneyTools }
function Get-YnabWriteTools { $script:YnabWriteTools }

function Get-MoneyDecision([string]$ToolName) {
    if ($ToolName -cin $script:MoneyTools) { 'allow' } else { 'deny' }
}

function New-MoneySettings([string]$ScriptDir) {
    $guard = "pwsh -NoProfile -NonInteractive -File `"$($ScriptDir.Replace('\', '/'))/Guard-Money.ps1`""
    [ordered]@{
        permissions = @{
            allow = @($script:MoneyTools)
            deny  = @('Bash', 'PowerShell', 'Monitor', 'Read', 'Write', 'Edit', 'NotebookEdit', 'WebFetch', 'WebSearch') +
                $script:YnabWriteTools
        }
        hooks       = @{
            PreToolUse = @(@{ matcher = '*'; hooks = @(@{ type = 'command'; command = $guard; timeout = 30; onFailure = 'block' }) })
        }
    }
}

# Neither --restricted nor --strict-mcp-config: both leave the claude.ai connectors out.
function New-MoneyArguments([string]$SettingsFile, [string]$Model) {
    @('-p'
        '--no-session-persistence'
        '--setting-sources', ''          # no user or project permission rules, hooks or plugins
        '--settings', $SettingsFile
        '--tools', ''                    # no built-in tools
        '--allowedTools', ($script:MoneyTools -join ',')
        '--disallowedTools', ($script:YnabWriteTools -join ',')
        '--permission-mode', 'dontAsk'
        '--permission-prompts', 'none'
        '--disable-slash-commands'
        '--max-turns', '3'
        '--output-format', 'stream-json', '--verbose'
        '--model', $(if ($Model) { $Model } else { 'haiku' }))
}

# The connector connects in the background, so a short run has to wait for it.
function Get-MoneyEnvironment { @{ MCP_CONNECTION_NONBLOCKING = 'false'; ENABLE_TOOL_SEARCH = 'false' } }

# @{ status = 'ok'; text } with the tool's own result, 'unavailable' when this
# computer has no signed-in YNAB connector, or 'failed' when it could not be read now.
function ConvertFrom-MoneyOutput([string]$Output) {
    $server = $null; $started = $false; $call = $null; $text = $null
    foreach ($line in $Output -split "`n") {
        try { $event = $line | ConvertFrom-Json -AsHashtable } catch { continue }
        if ($event -isnot [Collections.IDictionary]) { continue }
        if ($event['type'] -eq 'system' -and $event['subtype'] -eq 'init') {
            $started = $true
            $server = $event['mcp_servers'] | Where-Object { $_['name'] -ceq $script:Server } | Select-Object -First 1
        }
        foreach ($part in @($event['message']?['content'])) {
            if ($part -isnot [Collections.IDictionary]) { continue }
            if ($part['type'] -eq 'tool_use' -and $part['name'] -cin $script:MoneyTools) { $call = $part['id'] }
            if ($part['type'] -eq 'tool_result' -and $call -and $part['tool_use_id'] -eq $call -and -not $part['is_error']) {
                $content = $part['content']
                $text = if ($content -is [string]) { $content } else { -join @($content | ForEach-Object { $_['text'] }) }
            }
        }
    }
    if ($text) { return @{ status = 'ok'; text = $text } }
    if ($started -and (-not $server -or $server['status'] -eq 'needs-auth')) {
        return @{ status = 'unavailable'; reason = 'Connect YNAB in Claude.' }
    }
    @{ status = 'failed'; reason = 'Claude did not read YNAB.' }
}

function Invoke-Money {
    param(
        [Parameter(Mandatory)][string]$ScriptDir,
        [string]$RuntimeDir = (Get-AssistantRuntimeDir),
        [string]$Claude,
        [string]$Model,
        [int]$TimeoutSeconds = 180
    )
    if (-not $Claude) {
        $Claude = (Get-Command claude -ErrorAction Ignore | Select-Object -First 1).Source
        if (-not $Claude) { return @{ status = 'unavailable'; reason = 'Install Claude Code on the computer.' } }
    }
    # A folder of its own: the run finds no project file to follow.
    $work = Join-Path $RuntimeDir 'money'
    New-Item -ItemType Directory -Force $work | Out-Null
    $settings = Join-Path $work 'settings.json'
    New-MoneySettings $ScriptDir | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $settings
    $run = Invoke-WithInput $Claude (New-MoneyArguments $settings $Model) `
        'Call list_current_month once, with no arguments. Then reply with only: done' $work $TimeoutSeconds (Get-MoneyEnvironment)
    if (-not $run -or $run.timedOut) { return @{ status = 'failed'; reason = 'Claude did not answer.' } }
    ConvertFrom-MoneyOutput $run.out
}

Export-ModuleMember -Function *-*
