# Starts the local assistant on port 8765. Does not print ACCESS_TOKEN or the pairing QR.
$ErrorActionPreference = 'Continue'
Set-StrictMode -Version Latest
Set-Location -LiteralPath $PSScriptRoot

$env:NO_TERMINAL_QR = '1'
$env:PYTHONUTF8 = '1'
$env:PYTHONIOENCODING = 'utf-8'

$ffmpegBin = Join-Path $env:LOCALAPPDATA 'ffmpeg\ffmpeg-9.1-essentials_build\bin'
if (Test-Path -LiteralPath (Join-Path $ffmpegBin 'ffmpeg.exe')) {
    $env:Path = "$ffmpegBin;$env:Path"
}

Write-Host '== Ollama =='
$ollama = Get-Command ollama -ErrorAction SilentlyContinue
if (-not $ollama) {
    Write-Host 'Ollama was not found on PATH. Install it from https://ollama.com then run: ollama pull qwen3.5:4b'
} else {
    & ollama --version
    & ollama list
}

$python = Join-Path $PSScriptRoot '.venv\Scripts\python.exe'
if (-not (Test-Path -LiteralPath $python)) {
    Write-Host 'Missing .venv. From this folder run: py -3 -m venv .venv'
    exit 1
}

$listening = netstat -ano | Select-String -Pattern '[:\.]8765\s+.*LISTENING'
if ($listening) {
    Write-Host 'Port 8765 is already serving.'
    Write-Host 'Local: http://127.0.0.1:8765/'
    exit 0
}

$lan = $null
try {
    $lan = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction Stop |
        Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } |
        Select-Object -First 1 -ExpandProperty IPAddress
} catch {
    $lan = $null
}

Write-Host ''
Write-Host 'Local:     http://127.0.0.1:8765/'
if ($lan) { Write-Host "LAN:       http://${lan}:8765/" }
$tsCmd = Get-Command tailscale -ErrorAction SilentlyContinue
$tsExe = if ($tsCmd) { $tsCmd.Source } elseif (Test-Path -LiteralPath 'C:\Program Files\Tailscale\tailscale.exe') { 'C:\Program Files\Tailscale\tailscale.exe' } else { $null }
if ($tsExe) {
    $serveLines = & $tsExe serve status 2>&1
    $tsUrl = ($serveLines | Select-String -Pattern 'https://[^\s]+' | ForEach-Object { $_.Matches[0].Value } | Select-Object -First 1)
    if ($tsUrl) {
        Write-Host "Tailscale: $tsUrl"
    } else {
        Write-Host 'Tailscale: installed (no Serve proxy active). Run: tailscale serve --bg 8765'
    }
} else {
    Write-Host 'Tailscale: not installed. After you install it, run: tailscale serve --bg 8765'
}
Write-Host 'Log in with the ACCESS_TOKEN already stored in .env. This window does not print it.'
Write-Host ''

& $python -m uvicorn backend.main:app --host 0.0.0.0 --port 8765
exit $LASTEXITCODE
