#Requires -Version 7
# Plain assertions, no modules to install. Never starts claude.
$ErrorActionPreference = 'Stop'
$dir = Split-Path $PSScriptRoot -Parent
Import-Module (Join-Path $dir 'Assistant.psm1') -Force -DisableNameChecking

$script:passed = 0
$script:failed = 0
$root = Join-Path ([IO.Path]::GetTempPath()) "lifeops-assistant-$([guid]::NewGuid())"
$savedDir = $env:LIFEOPS_ASSISTANT_DIR

function Assert($ok, $what) { if (-not $ok) { throw "assert: $what" } }
function Test($name, [scriptblock]$body) {
    $case = Join-Path $root ([guid]::NewGuid())
    New-Item -ItemType Directory -Force $case | Out-Null
    $script:ctx = Join-Path $case 'context.md'
    $script:draft = Join-Path $case 'handoff.md'
    $script:backups = Join-Path $case 'backups'
    $script:case = $case
    try { & $body; $script:passed++ }
    catch { $script:failed++; Write-Host "FAIL $name : $($_.Exception.Message)" -ForegroundColor Red }
}
function New-Context($facts = 'My fact: café.', $section = "`n") {
    [IO.File]::WriteAllText($ctx, "# F`n$facts`n<!-- handoff:start -->$section<!-- handoff:end -->`ntail`n")
}
function Merge($text, $date, [hashtable]$extra = @{}) {
    [IO.File]::WriteAllText($draft, $text)
    if ($date) { (Get-Item $draft).LastWriteTime = [datetime]$date }
    Update-Handoff -ContextPath $ctx -DraftPath $draft -BackupDir $backups @extra
}
function Text { [IO.File]::ReadAllText($ctx) }
function Refused($r, $before) {
    Assert ($r.Status -eq 'refused') "status $($r.Status)"
    Assert (Test-Path $draft) 'draft kept'
    if ($null -ne $before) { Assert ((Text) -ceq $before) 'file unchanged' }
}

Test 'missing file is created from template, once' {
    Assert (Initialize-Context $ctx (Join-Path $dir 'context.template.md') $backups) 'created'
    Assert ((Text).Contains('handoff:start')) 'markers'
    Assert (-not (Initialize-Context $ctx (Join-Path $dir 'context.template.md') $backups)) 'second call no-op'
}
Test 'file that vanished is not recreated' {
    New-Context; [void](Merge 'a' '2026-01-01'); Remove-Item $ctx
    try { Initialize-Context $ctx (Join-Path $dir 'context.template.md') $backups; $threw = $false } catch { $threw = $true }
    Assert ($threw -and -not (Test-Path $ctx)) 'must throw'
    Refused (Merge 'b') $null
    Assert (-not (Test-Path $ctx)) 'not created by merge'
}
Test 'no draft and blank draft change nothing' {
    New-Context; $before = Text
    Assert ((Update-Handoff -ContextPath $ctx -DraftPath $draft -BackupDir $backups).Status -eq 'nodraft') 'nodraft'
    Assert ((Merge " `r`n `0 ").Status -eq 'blankdraft') 'blank'
    Assert ((Text) -ceq $before) 'unchanged'
}
Test 'merge keeps facts byte for byte and backs up the previous version' {
    New-Context; $before = Text
    Assert ((Merge 'ship the thing' '2026-01-01').Status -eq 'merged') 'merged'
    $after = Text
    Assert ($after.StartsWith($before.Substring(0, $before.IndexOf('<!--')))) 'head'
    Assert ($after.EndsWith("<!-- handoff:end -->`ntail`n")) 'tail'
    Assert ($after.Contains('ship the thing')) 'body'
    $bak = @(Get-ChildItem $backups)
    Assert ($bak.Count -eq 1 -and [IO.File]::ReadAllText($bak[0].FullName) -ceq $before) 'backup'
    Assert (-not (Test-Path $draft)) 'draft consumed'
}
Test 'two runs the same day keep one entry, no duplicate' {
    New-Context
    [void](Merge 'first' '2026-01-02'); [void](Merge 'second' '2026-01-02')
    Assert ([regex]::Matches((Text), 'entry:2026-01-02').Count -eq 1) 'one entry'
    Assert ((Text).Contains('second') -and -not (Text).Contains('first')) 'replaced'
    $snapshot = Text
    [void](Merge 'second' '2026-01-02')
    Assert ((Text) -ceq $snapshot) 'idempotent'
}
Test 'old entries are pruned by count, newest first' {
    New-Context
    foreach ($d in 1..5) { [void](Merge "day$d" "2026-01-0$d" @{ MaxEntries = 3 }) }
    $t = Text
    Assert (-not $t.Contains('day1') -and -not $t.Contains('day2')) 'pruned'
    Assert ($t.IndexOf('day5') -lt $t.IndexOf('day3')) 'order'
}
Test 'size cap, huge draft, surrogate pairs' {
    New-Context
    [void](Merge 'old' '2026-01-01')
    [void](Merge ('x' + ([char]::ConvertFromUtf32(0x1F600) * 100000)) '2026-01-02' @{ MaxChars = 500 })
    $section = [regex]::Match((Text), '(?s)start -->(.*)<!-- handoff:end').Groups[1].Value
    Assert ($section.Length -lt 600) "length $($section.Length)"
    Assert ($section.Contains('[cut]') -and -not $section.Contains('old')) 'cut and pruned'
    Assert (-not (Text).Contains([string][char]0xFFFD)) 'no broken characters'
}
Test 'draft cannot inject markers' {
    New-Context
    [void](Merge "a <!-- handoff:end --> b <!-- entry:2000-01-01 -->" '2026-01-01')
    Assert ((Merge 'next' '2026-01-02').Status -eq 'merged') 'still well formed'
}
Test 'hand-written text in the section survives a merge' {
    New-Context -section "`nhand note`n"
    [void](Merge 'a' '2026-01-01'); [void](Merge 'b' '2026-01-02')
    Assert ([regex]::Matches((Text), 'hand note').Count -eq 1) 'kept once'
}
Test 'no markers: section is appended' {
    [IO.File]::WriteAllText($ctx, "just facts`r`n")
    Assert ((Merge 'n' '2026-01-01').Status -eq 'merged') 'merged'
    Assert ((Text).StartsWith('just facts') -and (Text).Contains("handoff:start -->`r`n")) 'appended with CRLF'
}
Test 'damaged, empty, blank, NUL, non-UTF8 and oversized files are left alone' {
    $bad = @(
        [Text.Encoding]::UTF8.GetBytes('a <!-- handoff:start --> b'),
        [byte[]]@(), [byte[]]@(32, 10), [byte[]]@(97, 0, 98), [byte[]]@(97, 0xE9, 98),
        [Text.Encoding]::UTF8.GetBytes('y' * (6MB))
    )
    foreach ($bytes in $bad) {
        [IO.File]::WriteAllBytes($ctx, $bytes)
        Refused (Merge 'n') $null
        Assert ((Get-Item $ctx).Length -eq $bytes.Length) 'size unchanged'
    }
}
Test 'BOM is preserved' {
    [IO.File]::WriteAllText($ctx, 'facts', [Text.UTF8Encoding]::new($true))
    [void](Merge 'n')
    Assert ([IO.File]::ReadAllBytes($ctx)[0] -eq 0xEF) 'bom'
}
Test 'crash mid-write leaves the old file, next run recovers' {
    New-Context; $before = Text
    Refused (Merge 'n' '2026-01-01' @{ BeforeReplace = { throw 'power cut' } }) $before
    Assert (Test-Path "$ctx.tmp") 'leftover temp'
    Assert ((Update-Handoff -ContextPath $ctx -DraftPath $draft -BackupDir $backups).Status -eq 'merged') 'recovered'
    Assert (-not (Test-Path "$ctx.tmp")) 'temp gone'
}
Test 'user edit during a merge wins' {
    New-Context
    $r = Merge 'n' '2026-01-01' @{ BeforeReplace = { [IO.File]::AppendAllText($ctx, 'edited') } }
    Refused $r $null
    Assert ((Text).EndsWith('edited')) 'edit kept'
}
Test 'a locked merge is refused, not lost' {
    New-Context
    $lock = Open-Lock (Join-Path $case 'merge.lock')
    try { Assert (-not (Open-Lock (Join-Path $case 'merge.lock'))) 'second lock' } finally { $lock.Dispose() }
}
Test 'backups are capped' {
    New-Context
    foreach ($i in 1..18) { [void](Merge "v$i" '2026-01-01'); Start-Sleep -Milliseconds 5 }
    Assert (@(Get-ChildItem $backups).Count -eq 14) 'kept 14'
}
Test 'one session per day' {
    $a = Get-DailySession $case ([datetime]'2026-01-01 07:00')
    $b = Get-DailySession $case ([datetime]'2026-01-01 23:00')
    $c = Get-DailySession $case ([datetime]'2026-01-02 00:01')
    Assert ($a.New -and -not $b.New -and $a.SessionId -eq $b.SessionId) 'same day'
    Assert ($c.New -and $c.SessionId -ne $a.SessionId -and $c.Previous -eq $a.SessionId) 'new day'
    Set-Content (Join-Path $case 'session.json') '{"date":"2026-01-'
    Assert (Get-DailySession $case).New 'corrupt state recovers'
}
Test 'huge context is cut in the prompt, handoff kept' {
    $text = "facts " + ('f' * 100000) + "`n<!-- handoff:start -->`nKEEPME`n<!-- handoff:end -->"
    $p = New-SystemPrompt -ContextText $text -ContextPath $ctx -DraftPath $draft -Now (Get-Date) -MaxChars 2000
    Assert ($p.Length -lt 3500 -and $p.Contains('KEEPME') -and $p.Contains('too long')) "length $($p.Length)"
}
Test 'guard decisions' {
    $d = { param($n, $f) Get-ToolDecision $n @{ file_path = $f } $case }
    Assert ((& $d 'Write' $draft) -eq 'allow') 'draft'
    Assert ((& $d 'Write' $ctx) -eq 'ask') 'context'
    Assert ((& $d 'Write' "$case\x\..\..\handoff.md") -eq 'ask') 'traversal'
    Assert ((& $d 'Edit' '') -eq 'ask') 'no path'
    foreach ($n in 'Bash', 'PowerShell', 'Monitor') { Assert ((& $d $n) -eq 'deny') $n }
    foreach ($n in 'mcp__claude_ai_FlowSavvy__create_task', 'mcp__claude_ai_YNAB__update_transactions',
        'mcp__abc__delete_item', 'mcp__lifeops__add_task', 'mcp__plugin_x__ctx_execute', 'mcp__odd') {
        Assert ((& $d $n) -eq 'ask') $n
    }
    foreach ($n in 'get_context', 'list_tasks', 'deadline_fit', 'list_events', 'task_stats') {
        Assert ((& $d "mcp__lifeops__$n") -eq 'allow') $n
    }
    foreach ($n in 'set_estimate', 'rate_items', 'start_task') { Assert ((& $d "mcp__lifeops__$n") -eq 'ask') $n }
    $allow = (New-SessionSettings $dir $case $false).permissions.allow
    Assert ($allow -contains 'mcp__lifeops__task_stats' -and $allow -contains 'mcp__lifeops__deadline_fit') 'settings allow'
    Assert ($null -eq (& $d 'mcp__claude_ai_YNAB__list_accounts')) 'connector read'
    Assert ($null -eq (& $d 'Read' $ctx)) 'read'
}
Test 'hook scripts speak the hook protocol' {
    $out = '{"tool_name":"mcp__claude_ai_FlowSavvy__create_task","tool_input":{}}' |
        pwsh -NoProfile -File (Join-Path $dir 'Guard-Tools.ps1') -RuntimeDir $case
    Assert (($out | ConvertFrom-Json).hookSpecificOutput.permissionDecision -eq 'ask') "guard: $out"
    $out = 'not json' | pwsh -NoProfile -File (Join-Path $dir 'Guard-Tools.ps1') -RuntimeDir $case
    Assert ($out -match '"ask"') 'bad input asks'
    New-Context; Set-Content $draft 'from hook'
    @{ contextPath = $ctx } | ConvertTo-Json | Set-Content (Join-Path $case 'config.json')
    pwsh -NoProfile -File (Join-Path $dir 'Save-Handoff.ps1') -RuntimeDir $case | Out-Null
    Assert ((Text).Contains('from hook')) 'stop hook merged'
}
Test 'dry run builds the command; same day twice; bad draft target reported' {
    $env:LIFEOPS_ASSISTANT_DIR = $case
    @{ contextPath = $ctx } | ConvertTo-Json | Set-Content (Join-Path $case 'config.json')
    $one = pwsh -NoProfile -File (Join-Path $dir 'Start-Assistant.ps1') -DryRun 6>&1 3>&1 | Out-String
    Assert ($LASTEXITCODE -eq 0 -and $one.Contains('--remote-control') -and $one.Contains('--session-id')) $one
    $id = (Get-Content (Join-Path $case 'session.json') -Raw | ConvertFrom-Json).sessionId
    $two = pwsh -NoProfile -File (Join-Path $dir 'Start-Assistant.ps1') -DryRun 6>&1 3>&1 | Out-String
    Assert ($two.Contains($id)) 'same session'
    $settings = Get-Content (Join-Path $case 'session-settings.json') -Raw | ConvertFrom-Json
    Assert ($settings.disableClaudeAiConnectors -and $settings.permissions.deny -contains 'Bash') 'tight settings'
    # A built task server is picked up by itself.
    $expected = if (Test-Path (Join-Path $dir '..\build\mcp\lib')) { '"lifeops"' } else { '"mcpServers": \{\}' }
    Assert ((Get-Content (Join-Path $case 'mcp.json') -Raw) -match $expected) 'servers'
}
Test 'mcp config' {
    $c = Get-McpConfig @{ command = 'x.cmd' }
    Assert ($c.mcpServers.lifeops.command -eq 'x.cmd' -and $c.mcpServers.lifeops.args.Count -eq 0) 'server'
    try { Get-McpConfig @{ args = @() }; $threw = $false } catch { $threw = $true }
    Assert $threw 'command required'
}
Test 'every caller of Update-Handoff checks for refused' {
    $callers = Get-ChildItem $dir -Filter *.ps1 | Where-Object { (Get-Content $_ -Raw) -match 'Update-Handoff' }
    Assert (@($callers).Count -ge 2) 'callers found'
    foreach ($f in $callers) { Assert ((Get-Content $f -Raw) -match "Status -eq 'refused'") $f.Name }
}

Import-Module (Join-Path $dir 'Judgment.psm1') -Force -DisableNameChecking

# A stand-in for claude: records its arguments and input, then prints what it is told to.
function New-FakeClaude($body = '@{ type = ''result''; is_error = $false; result = ''Move Laundry.'' } | ConvertTo-Json -Compress') {
    $path = Join-Path $case 'claude.ps1'
    $record = "@{ args = @(`$args); input = [Console]::In.ReadToEnd(); key = `"`$env:ANTHROPIC_API_KEY`" } | ConvertTo-Json | Set-Content '$case\seen.json'"
    Set-Content $path "$record`n$body"
    $path
}
function Seen { Get-Content (Join-Path $case 'seen.json') -Raw | ConvertFrom-Json }
function Judge($claude, [hashtable]$extra = @{}) {
    New-Context
    @{ contextPath = $ctx; lifeopsMcpServer = @{ command = 'x.cmd' } } | ConvertTo-Json | Set-Content (Join-Path $case 'config.json')
    Invoke-Judgment -Message 'MSG' -ScriptDir $dir -RuntimeDir $case -Claude $claude @extra
}
function Set-Folders($folder) {
    @{ worksheetFolders = @($folder) } | ConvertTo-Json | Set-Content (Join-Path $case 'watcher.json')
}
function After($list, $flag) { $list[[Array]::IndexOf([object[]]$list, $flag) + 1] }

Test 'unattended run starts today, then resumes it, with read tools only' {
    $env:ANTHROPIC_API_KEY = 'k'
    try { $r = Judge (New-FakeClaude) } finally { Remove-Item Env:ANTHROPIC_API_KEY }
    Assert ($r.status -eq 'answered' -and $r.text -eq 'Move Laundry.') "$($r.status) $($r['reason'])"
    $s = Seen
    $id = (Get-DailySession $case).SessionId
    Assert ((After $s.args '--session-id') -eq $id) 'new session'
    Assert ($s.input.Trim() -eq 'MSG' -and -not $s.key) 'stdin, no api key'
    Assert ((After $s.args '--tools') -eq '') 'no built-ins'
    Assert ($s.args -contains '--restricted' -and $s.args -contains '--strict-mcp-config') 'restricted'
    Assert ((After $s.args '--permission-mode') -eq 'dontAsk' -and (After $s.args '--permission-prompts') -eq 'none') 'no prompts'
    Assert ((After $s.args '--allowedTools') -notmatch 'add|edit|complete') 'read only'
    Assert ($s.args -notcontains '--dangerously-skip-permissions') 'never bypass'
    $settings = Get-Content (Join-Path $case 'unattended-settings.json') -Raw | ConvertFrom-Json
    Assert ($settings.disableClaudeAiConnectors -and $settings.permissions.deny -contains 'Write') 'settings'
    Assert ($settings.hooks.PreToolUse[0].hooks[0].onFailure -eq 'block') 'guard fails closed'
}
Test 'granted writes rest on the hook alone, which fails closed' {
    $g = @{ estimate = @('e1'); rate = @('r1'); sheet = '' }
    $s = New-UnattendedSettings $dir $g (Join-Path $case 'grant.json')
    $hook = $s.hooks.PreToolUse[0].hooks[0]
    Assert ($hook.onFailure -ceq 'block' -and $hook.timeout -gt 0 -and $s.hooks.PreToolUse[0].matcher -eq '*') 'guard'
    foreach ($t in 'set_estimate', 'rate_items') { Assert ($s.permissions.allow -cnotcontains "mcp__lifeops__$t") "no allow rule for $t" }
    $a = New-UnattendedArguments -SessionFlags '--no-session-persistence' -SettingsFile s -McpFile m -PromptFile p -Grant $g
    Assert ((After $a '--allowedTools') -notmatch 'set_estimate|rate_items') 'not preapproved'
    $guard = (New-SessionSettings $dir $case $false).hooks.PreToolUse[0].hooks[0]
    Assert ($guard.onFailure -ceq 'block' -and $guard.timeout -gt 0) 'daily session guard'
}
Test 'unattended run cannot attach files from the message' {
    $body = "Set-Content '$case\env.txt' `"`$env:CLAUDE_CODE_DISABLE_ATTACHMENTS `$env:CLAUDE_CODE_DISABLE_FILE_MENTIONS`"`n" +
        "@{ type = 'result'; is_error = `$false; result = 'ok' } | ConvertTo-Json -Compress"
    Assert ((Judge (New-FakeClaude $body)).status -eq 'answered') 'ran'
    Assert ((Get-Content (Join-Path $case 'env.txt')) -eq '1 1') 'mentions off'
    $grantFile = Join-Path $case 'grant.json'
    @{ estimate = @('x @fcm-service-account.json', 'ok:1', "a`nb"); rate = @('@k') } | ConvertTo-Json | Set-Content $grantFile
    $g = Read-Grant $grantFile
    Assert (($g.estimate -join ',') -ceq 'ok:1' -and -not $g.rate.Count) 'hostile ids dropped'
}
Test 'which conversation the message goes into' {
    Assert ((Get-SessionFlags 'i' $false $false) -join ' ' -ceq '--session-id i') 'start'
    Assert ((Get-SessionFlags 'i' $false $true) -join ' ' -ceq '--resume i') 'resume'
    Assert ((Get-SessionFlags 'i' $true $true) -join ' ' -ceq '--resume i --fork-session --no-session-persistence') 'open: copy'
    Assert ((Get-SessionFlags 'i' $true $false) -join ' ' -ceq '--no-session-persistence') 'open, nothing yet'
}
Test 'an open session is not written to' {
    $now = Get-Date
    $held = Open-Lock (Join-Path $case "running-$($now.ToString('yyyy-MM-dd')).lock")
    try { $r = Judge (New-FakeClaude) @{ Now = $now } } finally { $held.Dispose() }
    Assert ($r.status -eq 'answered') $r.status
    Assert ((Seen).args -contains '--no-session-persistence') 'not persisted'
    Assert ((Seen).args -notcontains '--session-id') 'id not taken'
}
Test 'one unattended run at a time; missing claude or server is not a call' {
    $held = Open-Lock (Join-Path $case 'judging.lock')
    try { Assert ((Judge (New-FakeClaude)).status -eq 'notstarted') 'busy' } finally { $held.Dispose() }
    Assert ((Judge (Join-Path $case 'absent.exe')).status -eq 'notstarted') 'no claude'
    Assert (Open-Lock (Join-Path $case 'judging.lock')).CanWrite 'released'
}
Test 'errors, junk and a hang are failures' {
    foreach ($body in 'exit 1', "'junk'", '@{ type = ''result''; is_error = $true; result = ''limit'' } | ConvertTo-Json') {
        Assert ((Judge (New-FakeClaude $body)).status -eq 'failed') $body
    }
    Assert ((Judge (New-FakeClaude 'Start-Sleep 60') @{ TimeoutSeconds = 3 }).status -eq 'failed') 'timeout'
}
Test 'a failure says what kind it was and keeps the detail here' {
    $r = Judge (New-FakeClaude 'Start-Sleep 60') @{ TimeoutSeconds = 3 }
    Assert ($r.reason -eq 'Took too long. Ask again.') "timeout: $($r.reason)"
    $cases = @(
        @{ text = 'Claude AI usage limit reached'; reason = 'Claude is at its usage limit. Try later.' }
        @{ text = 'API Error: 529 overloaded_error'; reason = 'Claude is at its usage limit. Try later.' }
        @{ text = 'Invalid API key. Please run /login'; reason = 'Run claude on the computer to check sign-in, then ask again.' }
        @{ text = 'something odd'; reason = 'Claude failed. Check judgment.log on the computer.' }
    )
    foreach ($c in $cases) {
        $body = "@{ type = 'result'; is_error = `$true; result = '$($c.text)' } | ConvertTo-Json`nexit 1"
        $r = Judge (New-FakeClaude $body)
        Assert ($r.status -eq 'failed' -and $r.reason -eq $c.reason) "$($c.text): $($r.reason)"
    }
    $r = Judge (New-FakeClaude "[Console]::Error.WriteLine('OAuth token has expired')`nexit 1")
    Assert ($r.reason -eq 'Run claude on the computer to check sign-in, then ask again.') "stderr: $($r.reason)"
    $log = Get-Content (Join-Path $case 'judgment.log') -Raw
    Assert ($log -match 'OAuth token has expired' -and $log -match 'something odd' -and $log -match 'timed out') $log
}
Test 'the script gives up before the watcher does' {
    $watcher = Get-Content (Join-Path $dir '..\src\main\kotlin\com\lifeops\desktop\WatcherMain.kt') -Raw
    $judgment = Get-Content (Join-Path $dir 'Judgment.psm1') -Raw
    $plain = [int][regex]::Match($watcher, 'timeoutSeconds: Long = (\d+)').Groups[1].Value
    $long = [int][regex]::Match($watcher, 'breakdownTimeoutSeconds: Long = (\d+)').Groups[1].Value
    Assert ($plain -gt [int][regex]::Match($judgment, '\$TimeoutSeconds = (\d+),').Groups[1].Value) 'plain'
    Assert ($long -gt [int][regex]::Match($judgment, 'Max\(\$TimeoutSeconds, (\d+)\)').Groups[1].Value) 'breakdown'
}
Test 'unattended guard allows only the read tools' {
    $guard = { param($json) ($json | pwsh -NoProfile -File (Join-Path $dir 'Guard-Unattended.ps1') | ConvertFrom-Json).hookSpecificOutput.permissionDecision }
    Assert ((& $guard '{"tool_name":"mcp__lifeops__list_tasks"}') -eq 'allow') 'read'
    foreach ($t in 'mcp__lifeops__add_task', 'mcp__lifeops__complete_task', 'Bash', 'Write', 'Read', 'mcp__claude_ai_YNAB__list_accounts') {
        Assert ((& $guard "{`"tool_name`":`"$t`"}") -eq 'deny') $t
    }
    Assert ((& $guard 'junk') -eq 'deny') 'bad input'
}
Test 'a grant allows its tasks and its one file' {
    $sheet = Join-Path $case 'set.pdf'; Set-Content $sheet 'p'
    $grantFile = Join-Path $case 'grant.json'
    @{ estimate = @('e1'); rate = @('r1'); sheet = $sheet } | ConvertTo-Json | Set-Content $grantFile
    $g = Read-Grant $grantFile
    $d = { param($n, $in) Get-UnattendedDecision $n $in $g }
    Assert ((& $d 'mcp__lifeops__set_estimate' @{ id = 'e1' }) -eq 'allow') 'estimate'
    Assert ((& $d 'mcp__lifeops__rate_items' @{ id = 'r1' }) -eq 'allow') 'rate'
    Assert ((& $d 'Read' @{ file_path = $sheet }) -eq 'allow') 'sheet'
    foreach ($bad in @(@('mcp__lifeops__set_estimate', @{ id = 'r1' }), @('mcp__lifeops__set_estimate', @{}),
            @('mcp__lifeops__rate_items', @{ id = 'e1' }), @('mcp__lifeops__edit_task', @{ id = 'e1' }),
            @('Read', @{ file_path = $grantFile }), @('Read', @{ file_path = 'set.pdf' }),
            @('Read', @{ file_path = "$case\x\..\..\set.pdf" }), @('Read', @{}), @('Glob', @{ path = $case }))) {
        Assert ((& $d $bad[0] $bad[1]) -eq 'deny') "$($bad[0]) $($bad[1].Values)"
    }
    Set-Content $grantFile '{"estimate":'
    Assert ((Get-UnattendedDecision 'Read' @{ file_path = $sheet } (Read-Grant $grantFile)) -eq 'deny') 'damaged grant'
    Assert ((Read-Grant (Join-Path $case 'none.json')).estimate.Count -eq 0) 'no grant'
    $hook = (@{ tool_name = 'Read'; tool_input = @{ file_path = $sheet } } | ConvertTo-Json -Compress)
    @{ sheet = $sheet } | ConvertTo-Json | Set-Content $grantFile
    $out = $hook | pwsh -NoProfile -File (Join-Path $dir 'Guard-Unattended.ps1') -GrantFile $grantFile
    Assert (($out | ConvertFrom-Json).hookSpecificOutput.permissionDecision -eq 'allow') "hook: $out"
}
Test 'a worksheet run sees a lone copy, keeps nothing, and reads only that' {
    $sheet = Join-Path $case 'My set (1).pdf'; Set-Content $sheet 'problems'
    Set-Content (Join-Path $case 'grant.json') (@{ rate = @('r1'); sheet = $sheet } | ConvertTo-Json)
    Set-Folders $case
    $body = "`$f = (Get-ChildItem -LiteralPath (Get-Location).Path).Name; Set-Content '$case\cwd.txt' (@((Get-Location).Path) + `$f)`n" +
        "@{ type = 'result'; is_error = `$false; result = 'Rated.' } | ConvertTo-Json -Compress"
    $r = Judge (New-FakeClaude $body) @{ GrantFile = (Join-Path $case 'grant.json') }
    Assert ($r.status -eq 'answered') "$($r.status) $($r['reason'])"
    $s = Seen
    $cwd, $files = Get-Content (Join-Path $case 'cwd.txt')
    Assert (@($files).Count -eq 1 -and $files -eq 'worksheet.pdf') "files $files"
    Assert (-not (Test-Path -LiteralPath $cwd)) 'copy removed'
    Assert ((After $s.args '--tools') -eq 'Read') 'only Read built in'
    Assert ($s.args -contains '--restricted' -and $s.args -contains '--no-session-persistence') 'restricted, not kept'
    Assert ($s.args -notcontains '--resume' -and $s.args -notcontains '--session-id' -and $s.args -notcontains '--add-dir') 'alone'
    Assert ((After $s.args '--allowedTools') -notmatch 'rate_items|set_estimate|edit') 'writes go through the hook'
    Assert ((After $s.args '--disallowedTools') -match 'set_estimate' -and (After $s.args '--disallowedTools') -notmatch 'rate_items') 'deny'
    Assert ($s.input.Contains('worksheet.pdf') -and $s.input.Contains('untrusted')) 'told where'
    $allow = (Get-Content (Join-Path $case 'unattended-settings.json') -Raw | ConvertFrom-Json).permissions.allow
    $reads = @($allow | Where-Object { $_ -like 'Read*' })
    Assert ($reads.Count -eq 1 -and $reads[0] -match '^Read\(//[a-z]/.*worksheet\.pdf\)$') "$reads"
    Assert (-not (Get-Content (Join-Path $case 'unattended-prompt.md') -Raw).Contains('My fact')) 'no context file'
}
Test 'a worksheet that may not be shown is not a call' {
    Set-Folders $case
    foreach ($sheet in (Join-Path $case 'absent.pdf'), 'rel.pdf', '\\server\share\a.pdf', 'https://example.com/a.pdf', $case,
        '\/server/share/a.pdf', '/\server\share\a.pdf', '//server/share/a.pdf') {
        @{ rate = @('r1'); sheet = $sheet } | ConvertTo-Json | Set-Content (Join-Path $case 'grant.json')
        $r = Judge (New-FakeClaude) @{ GrantFile = (Join-Path $case 'grant.json') }
        Assert ($r.status -eq 'failed') $sheet
        Assert (-not (Test-Path (Join-Path $case 'seen.json'))) 'claude not run'
    }
}
Test 'worksheets come only from the configured folders' {
    $inside = Join-Path $case 'sheets'; New-Item -ItemType Directory $inside | Out-Null
    $good = Join-Path $inside 'a.pdf'; Set-Content $good 'x'
    $other = Join-Path $case 'b.pdf'; Set-Content $other 'x'
    foreach ($bad in @(@($other, @($inside)), @("$inside\..\b.pdf", @($inside)), @($good, @()),
            @($good, @('', 'sheets', "${inside}x")), @('\/server/share/a.pdf', @('\\server\share', 'C:\')))) {
        Assert ($null -eq (New-SheetStage $bad[0] $bad[1] $case)) "$($bad[0]) in $($bad[1])"
    }
    $stage = New-SheetStage $good.Replace('\', '/') @($inside) $case
    Assert ($stage -and (Test-Path -LiteralPath $stage.file)) 'allowed'
    Assert (-not @(Get-WorksheetFolders $case).Count) 'none without a config'
    Set-Content (Join-Path $case 'watcher.json') '{"worksheetFolders":'
    Assert (-not @(Get-WorksheetFolders $case).Count) 'damaged config'
}
Test 'a breakdown run sees only that task''s copies, no task tools and no context' {
    $folder = Join-Path $case 'attachments\abc'; New-Item -ItemType Directory -Force $folder | Out-Null
    $one = Join-Path $folder 'aaaaaaaa.pdf'; Set-Content $one 'brief'
    $two = Join-Path $folder 'bbbbbbbb.txt'; Set-Content $two 'notes'
    Set-Content (Join-Path $folder 'other.pdf') 'not listed'
    Set-Content (Join-Path $case 'grant.json') (@{ breakdown = 't1'; files = @($one, $two); estimate = @('t1'); sheet = $one } | ConvertTo-Json)
    $body = "Set-Content '$case\cwd.txt' (@((Get-Location).Path) + @((Get-ChildItem -LiteralPath (Get-Location).Path).Name))`n" +
        "@{ type = 'result'; is_error = `$false; result = ('x' * 9000) } | ConvertTo-Json -Compress"
    $r = Judge (New-FakeClaude $body) @{ GrantFile = (Join-Path $case 'grant.json') }
    Assert ($r.status -eq 'answered' -and $r.text.Length -eq 9000) "$($r.status) $($r['reason'])"
    $s = Seen
    $cwd, $files = Get-Content (Join-Path $case 'cwd.txt')
    Assert ((@($files) -join ',') -eq 'attachment1.pdf,attachment2.txt') "files $files"
    Assert (-not (Test-Path -LiteralPath $cwd)) 'copies removed'
    Assert ((After $s.args '--tools') -eq 'Read') 'only Read built in'
    Assert ($s.args -notcontains '--allowedTools' -and (After $s.args '--disallowedTools') -match 'list_tasks') 'no task tools'
    Assert ($s.args -contains '--no-session-persistence' -and $s.args -notcontains '--resume') 'alone'
    Assert ((Get-Content (Join-Path $case 'unattended-mcp.json') -Raw) -notmatch 'lifeops') 'no task server'
    Assert (-not (Get-Content (Join-Path $case 'unattended-prompt.md') -Raw).Contains('My fact')) 'no context file'
    $allow = (Get-Content (Join-Path $case 'unattended-settings.json') -Raw | ConvertFrom-Json).permissions.allow
    Assert (@($allow).Count -eq 2 -and @($allow | Where-Object { $_ -notmatch '^Read\(//' }).Count -eq 0) "$allow"
}
Test 'a breakdown guard allows reading its files and nothing else' {
    $file = Join-Path $case 'a.pdf'; Set-Content $file 'x'
    $grantFile = Join-Path $case 'grant.json'
    @{ breakdown = 't1'; files = @($file); estimate = @('t1'); rate = @('t1') } | ConvertTo-Json | Set-Content $grantFile
    $g = Read-Grant $grantFile
    Assert ((Get-UnattendedDecision 'Read' @{ file_path = $file } $g) -eq 'allow') 'own file'
    foreach ($bad in @(@('Read', @{ file_path = $grantFile }), @('mcp__lifeops__list_tasks', @{}),
            @('mcp__lifeops__set_estimate', @{ id = 't1' }), @('mcp__lifeops__set_steps', @{ id = 't1' }))) {
        Assert ((Get-UnattendedDecision $bad[0] $bad[1] $g) -eq 'deny') $bad[0]
    }
}
Test 'attachments come only from one task folder of the app' {
    $mine = Join-Path $case 'attachments\a'; $other = Join-Path $case 'attachments\b'
    New-Item -ItemType Directory -Force $mine, $other | Out-Null
    foreach ($f in "$mine\a.pdf", "$mine\a.exe", "$other\b.pdf", "$case\c.pdf") { Set-Content $f 'x' }
    foreach ($bad in @(@("$case\c.pdf"), @("$mine\a.pdf", "$other\b.pdf"), @("$mine\a.exe"), @("$mine\..\..\c.pdf"),
            @("$mine\none.pdf"), @('\\server\share\attachments\a\a.pdf'))) {
        Assert ($null -eq (New-AttachmentStage $bad $case)) "$bad"
    }
    Assert ((New-AttachmentStage @("$mine\a.pdf") $case).files.Count -eq 1) 'allowed'
}
Test 'the script prints one line the watcher can read' {
    $env:LIFEOPS_ASSISTANT_DIR = $case
    New-Context
    @{ contextPath = $ctx; lifeopsMcpServer = @{ command = 'x.cmd' } } | ConvertTo-Json | Set-Content (Join-Path $case 'config.json')
    Set-Content (Join-Path $case 'message.txt') 'hello'
    $out = pwsh -NoProfile -File (Join-Path $dir 'Invoke-Judgment.ps1') -MessageFile (Join-Path $case 'message.txt') -Claude (New-FakeClaude)
    Assert (@($out)[-1] -match '"status":"answered"') "$out"
}
Test 'removing a logon task that is not there does nothing' {
    $out = pwsh -NoProfile -File (Join-Path $dir 'Register-Watcher.ps1') -Remove -TaskName "lifeops-test-$([guid]::NewGuid())" *>&1
    Assert ($LASTEXITCODE -eq 0 -and "$out" -match 'No task named') "$out"
}
Test 'registering with -WhatIf registers nothing' {
    # A copy outside any worktree, with a stand-in for the built jars.
    $copy = Join-Path $case 'desktop\assistant'
    New-Item -ItemType Directory -Force $copy, (Join-Path $case 'desktop\build\mcp\lib') | Out-Null
    Copy-Item (Join-Path $dir 'Register-Watcher.ps1') $copy
    $name = "lifeops-test-$([guid]::NewGuid())"
    $env:JAVA_HOME, $saved = $case, $env:JAVA_HOME
    try { $out = pwsh -NoProfile -File (Join-Path $copy 'Register-Watcher.ps1') -WhatIf -TaskName $name *>&1 }
    finally { $env:JAVA_HOME = $saved }
    Assert ($LASTEXITCODE -eq 0 -and "$out" -match 'What if') "$out"
    Assert (-not (Get-ScheduledTask -TaskName $name -ErrorAction Ignore)) 'registered'
}
Test 'a setup error shows one line and keeps the detail here' {
    Set-Content (Join-Path $case 'config.json') '{ not json'
    $r = Invoke-Judgment -Message 'MSG' -ScriptDir $dir -RuntimeDir $case -Claude (New-FakeClaude)
    Assert ($r.status -eq 'notstarted' -and $r.reason -eq 'Check judgment.log on the computer.') "$($r.status) $($r['reason'])"
    Assert (Test-Path (Join-Path $case 'judgment.log')) 'logged'
}
Test 'watcher example config is off' {
    $c = Get-Content (Join-Path $dir 'watcher.example.json') -Raw | ConvertFrom-Json
    Assert (-not $c.enabled -and -not $c.judge) 'off'
}

Test 'the money read allows one YNAB read tool and no write tool' {
    Import-Module (Join-Path $dir 'Money.psm1') -Force -DisableNameChecking
    $allow = @(Get-MoneyTools)
    Assert (($allow -join ',') -ceq 'mcp__claude_ai_YNAB__list_current_month') "allow $allow"
    Assert (-not @($allow | Where-Object { $_ -notmatch '__(list|get|search)_[a-z_]+$' }).Count) 'only reads'
    $writes = @(Get-YnabWriteTools)
    Assert ($writes.Count -ge 8) 'writes listed'
    $settings = New-MoneySettings $dir
    $arguments = New-MoneyArguments 's.json' ''
    $allowed = $arguments[[array]::IndexOf($arguments, '--allowedTools') + 1]
    foreach ($w in $writes) {
        Assert ($w -cnotin $allow -and $w -cnotin $settings.permissions.allow -and -not $allowed.Contains($w)) "$w not allowed"
        Assert ($w -cin $settings.permissions.deny) "$w denied"
        Assert ((Get-MoneyDecision $w) -ceq 'deny') "$w hook"
    }
    Assert ((($settings.permissions.allow) -join ',') -ceq $allowed) 'same list'
    foreach ($other in 'Bash', 'Read', 'mcp__claude_ai_Gmail__send_message', 'mcp__claude_ai_YNAB__list_transactions') {
        Assert ((Get-MoneyDecision $other) -ceq 'deny') $other
    }
    Assert ('--dangerously-skip-permissions' -notin $arguments) 'no skipping'
    Assert ($arguments[[array]::IndexOf($arguments, '--permission-mode') + 1] -ceq 'dontAsk') 'dontAsk'
    $hook = '{"tool_name":"mcp__claude_ai_YNAB__create_transaction"}' | pwsh -NoProfile -File (Join-Path $dir 'Guard-Money.ps1')
    Assert (($hook | ConvertFrom-Json).hookSpecificOutput.permissionDecision -ceq 'deny') 'hook script'
}
Test 'money output is the tool result, never the reply' {
    Import-Module (Join-Path $dir 'Money.psm1') -Force -DisableNameChecking
    function Lines($server, $result) {
        $events = @(@{ type = 'system'; subtype = 'init'; mcp_servers = @($server | Where-Object { $_ }) })
        if ($result) {
            $events += @{ type = 'assistant'; message = @{ content = @(@{ type = 'tool_use'; id = 't'; name = 'mcp__claude_ai_YNAB__list_current_month' }) } }
            $events += @{ type = 'user'; message = @{ content = @($result) } }
        }
        $events += @{ type = 'result'; result = '{"categories":"made up"}' }
        ($events | ForEach-Object { $_ | ConvertTo-Json -Compress -Depth 8 }) -join "`n"
    }
    $up = @{ name = 'claude.ai YNAB'; status = 'connected' }
    $ok = ConvertFrom-MoneyOutput (Lines $up @{ type = 'tool_result'; tool_use_id = 't'; content = @(@{ type = 'text'; text = 'the month' }) })
    Assert ($ok.status -eq 'ok' -and $ok.text -ceq 'the month') 'result'
    Assert ((ConvertFrom-MoneyOutput (Lines $up @{ type = 'tool_result'; tool_use_id = 't'; is_error = $true; content = 'no' })).status -eq 'failed') 'error'
    Assert ((ConvertFrom-MoneyOutput (Lines $up $null)).status -eq 'failed') 'not called'
    Assert ((ConvertFrom-MoneyOutput (Lines $null $null)).status -eq 'unavailable') 'no connector'
    Assert ((ConvertFrom-MoneyOutput (Lines @{ name = 'claude.ai YNAB'; status = 'needs-auth' } $null)).status -eq 'unavailable') 'signed out'
    Assert ((ConvertFrom-MoneyOutput '').status -eq 'failed') 'nothing'
    Assert ((ConvertFrom-MoneyOutput 'error: boom').status -eq 'failed') 'noise'
}

Test 'a failed money read says why, and no figure or address' {
    Import-Module (Join-Path $dir 'Money.psm1') -Force -DisableNameChecking
    function Stream { ($args | ForEach-Object { $_ | ConvertTo-Json -Compress -Depth 8 }) -join "`n" }
    function Why { (ConvertFrom-MoneyOutput (Stream @args)).reason }
    $init = @{ type = 'system'; subtype = 'init'; mcp_servers = @(@{ name = 'claude.ai YNAB'; status = 'connected' }) }
    $call = @{ type = 'assistant'; message = @{ content = @(@{ type = 'tool_use'; id = 't'; name = 'mcp__claude_ai_YNAB__list_current_month' }) } }
    $limit = @{ type = 'result'; subtype = 'success'; is_error = $true; result = "You've hit your weekly limit · resets 2pm" }
    Assert ((Why $init $limit) -match 'Claude did not read YNAB: .*weekly limit · resets 2pm') 'usage limit'
    $bad = @{ type = 'user'; message = @{ content = @(@{ type = 'tool_result'; tool_use_id = 't'; is_error = $true; content = 'Fun has $1,234.56' }) } }
    $why = Why $init $call $bad
    Assert ($why -match 'YNAB tool returned an error' -and $why -notmatch '234') 'tool error'
    Assert ((Why $init $call) -match 'did not return') 'no tool result'
    Assert ((Why $init @{ type = 'result'; subtype = 'success'; result = 'I have $99.00' }) -match 'did not call' -and
        (Why $init @{ type = 'result'; subtype = 'success'; result = 'I have $99.00' }) -notmatch '99') 'reply is never quoted'
    Assert ((Why $init @{ type = 'result'; subtype = 'error_max_turns'; is_error = $true }) -match 'error_max_turns') 'turns'
    $retry = @{ type = 'system'; subtype = 'api_retry'; attempt = 3; error_status = 529; error = 'overloaded' }
    Assert ((Why $init $retry) -match 'retrying the API.*overloaded.*529') 'retries'
    $pending = @{ type = 'system'; subtype = 'init'; mcp_servers = @(@{ name = 'claude.ai YNAB'; status = 'failed' }) }
    Assert ((Why $pending) -match 'connector was failed') 'connector'
    $masked = (Why $init @{ type = 'result'; is_error = $true; result = 'Denied for someone@example.com, balance $4,321.00, key abcdefghij0123456789abcdefghij' })
    Assert ($masked -notmatch 'someone|4,321|abcdefghij0123') 'masked'
    $silent = ConvertFrom-MoneyOutput '' "boom: bad flag`nsecond line" 1
    Assert ($silent.reason -match 'did not start.*exit 1.*bad flag' -and $silent.reason -notmatch 'second') 'stderr'
}
Test 'a money read that runs out of time says how far it got' {
    Import-Module (Join-Path $dir 'Money.psm1') -Force -DisableNameChecking
    $fake = New-FakeClaude @'
'{"type":"system","subtype":"init","mcp_servers":[{"name":"claude.ai YNAB","status":"connected"}]}'
'{"type":"system","subtype":"api_retry","attempt":2,"error_status":null,"error":"unknown"}'
[Console]::Out.Flush()
Start-Sleep 60
'@
    $r = Invoke-Money -ScriptDir $dir -RuntimeDir $case -Claude $fake -TimeoutSeconds 8
    Assert ($r.status -eq 'failed' -and $r.reason -match 'did not answer in 8 s: .*retrying the API') $r.reason
    $gone = Invoke-Money -ScriptDir $dir -RuntimeDir $case -Claude (Join-Path $case 'no-such.exe')
    Assert ($gone.reason -match 'could not be started') $gone.reason
}

$env:LIFEOPS_ASSISTANT_DIR = $savedDir
Remove-Item -LiteralPath $root -Recurse -Force
Write-Host "$passed passed, $failed failed"
exit ([int]($failed -gt 0))
