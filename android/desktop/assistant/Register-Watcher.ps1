#Requires -Version 7
# Registers the watcher to start at logon, without a window; -Remove undoes it. Run it yourself; -WhatIf shows what it would do.
[CmdletBinding(SupportsShouldProcess)]
param([string]$TaskName = 'LifeOps watcher', [switch]$Remove)

$ErrorActionPreference = 'Stop'
# Before the checks below: removing works from any copy, built or not.
if ($Remove) {
    if (-not (Get-ScheduledTask -TaskName $TaskName -ErrorAction Ignore)) { Write-Host "No task named '$TaskName'."; return }
    if ($PSCmdlet.ShouldProcess($TaskName, 'Remove the logon task')) {
        Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false
    }
    return
}
if ($PSScriptRoot -like '*\.claude\worktrees\*') {
    throw 'This copy is in a temporary worktree. Run the script from your main checkout.'
}
$lib = Join-Path $PSScriptRoot '..\build\mcp\lib'
if (-not (Test-Path -LiteralPath $lib)) { throw 'Build first: gradlew :desktop:mcpInstall' }
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\javaw.exe' } else { (Get-Command javaw).Source }
$classpath = Join-Path (Resolve-Path $lib) '*'
$script = Join-Path $PSScriptRoot 'Invoke-Judgment.ps1'
$user = "$env:USERDOMAIN\$env:USERNAME"

$action = New-ScheduledTaskAction -Execute $java `
    -Argument "-cp `"$classpath`" com.lifeops.desktop.WatcherMainKt --script `"$script`""
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
# Interactive: the sync key can only be read as this user, and claude uses this user's sign-in.
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 5)

if ($PSCmdlet.ShouldProcess($TaskName, "Register the watcher at logon running $java")) {
    Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Principal $principal -Settings $settings -Force
}
