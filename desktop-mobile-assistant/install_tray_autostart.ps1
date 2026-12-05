# Opt-in per-user startup shortcut. Run from this project folder in PowerShell.
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$PythonW = Join-Path $Root '.venv\Scripts\pythonw.exe'
$Script = Join-Path $Root 'windows_tray.py'
if (!(Test-Path $PythonW) -or !(Test-Path $Script)) { throw 'Create .venv and install requirements first.' }
$Startup = [Environment]::GetFolderPath('Startup')
$ShortcutPath = Join-Path $Startup 'Desktop Mobile Assistant.lnk'
$Shell = New-Object -ComObject WScript.Shell
$Shortcut = $Shell.CreateShortcut($ShortcutPath)
$Shortcut.TargetPath = $PythonW
$Shortcut.Arguments = '"' + $Script + '"'
$Shortcut.WorkingDirectory = $Root
$Shortcut.Description = 'Start Desktop & Mobile Assistant after user sign-in'
$Shortcut.Save()
Write-Host "Installed per-user sign-in shortcut: $ShortcutPath"
