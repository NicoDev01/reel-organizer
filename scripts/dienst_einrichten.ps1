# Richtet den Reel-Inbox-Dienst in der Windows-Aufgabenplanung ein (Start bei Anmeldung, unsichtbar) und startet ihn.
# Aufruf:  powershell -ExecutionPolicy Bypass -File scripts\dienst_einrichten.ps1
# Entfernen: Unregister-ScheduledTask -TaskName "Reel-Inbox Dienst" -Confirm:$false

$root = Split-Path -Parent $PSScriptRoot
$name = "Reel-Inbox Dienst"

$action = New-ScheduledTaskAction -Execute "$root\.venv\Scripts\pythonw.exe" `
    -Argument "`"$root\scripts\inbox_dienst.py`"" -WorkingDirectory $root
$trigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\$env:USERNAME"
$trigger.Delay = "PT1M"   # kurz warten, bis das Netz da ist
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 5)

Register-ScheduledTask -TaskName $name -Action $action -Trigger $trigger -Settings $settings `
    -Description "Holt neue Reels aus der Reel-Inbox-App (Supabase) und wertet sie aus." -Force | Out-Null
Start-ScheduledTask -TaskName $name
Get-ScheduledTask -TaskName $name | Select-Object TaskName, State
