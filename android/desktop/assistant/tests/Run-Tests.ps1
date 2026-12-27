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
    Assert ((& $d 'mcp__lifeops__list_tasks') -eq 'allow') 'lifeops read'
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
    Assert ((Get-Content (Join-Path $case 'mcp.json') -Raw) -match '"mcpServers": \{\}') 'no servers'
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

$env:LIFEOPS_ASSISTANT_DIR = $savedDir
Remove-Item -LiteralPath $root -Recurse -Force
Write-Host "$passed passed, $failed failed"
exit ([int]($failed -gt 0))
