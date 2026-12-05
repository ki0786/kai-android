$Path = Join-Path ([Environment]::GetFolderPath('Startup')) 'Desktop Mobile Assistant.lnk'
if (Test-Path $Path) { Remove-Item -LiteralPath $Path; Write-Host 'Startup shortcut removed.' } else { Write-Host 'No startup shortcut found.' }
