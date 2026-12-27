#Requires -Version 7
# Registers the Windows scheduled task for the daily session. Run it yourself; -WhatIf shows what it would do.
[CmdletBinding(SupportsShouldProcess)]
param(
    [string]$At = '07:00',
    [string]$TaskName = 'LifeOps assistant',
    [switch]$Wake
)

$ErrorActionPreference = 'Stop'
$launcher = Join-Path $PSScriptRoot 'Start-Assistant.ps1'
if ($launcher -like '*\.claude\worktrees\*') {
    throw 'This copy is in a temporary worktree. Run the script from your main checkout.'
}
$pwsh = (Get-Command pwsh).Source
$user = "$env:USERDOMAIN\$env:USERNAME"

$action = New-ScheduledTaskAction -Execute $pwsh -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$launcher`""
# Logon trigger: brings today's session back after a restart.
$triggers = @(
    New-ScheduledTaskTrigger -Daily -At $At
    New-ScheduledTaskTrigger -AtLogOn -User $user
)
# Interactive: the session needs a real console window.
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
# Parallel: yesterday's window may still be open; the launcher's own lock prevents duplicates.
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances Parallel `
    -ExecutionTimeLimit ([TimeSpan]::Zero) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -WakeToRun:$Wake

if ($PSCmdlet.ShouldProcess($TaskName, "Register daily task at $At running $launcher")) {
    Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $triggers -Principal $principal -Settings $settings -Force
}
