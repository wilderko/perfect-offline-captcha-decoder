# Perfect Offline Captcha Decoder — Windows installer
$ErrorActionPreference = "Stop"
$ProjectDir = Split-Path -Parent $PSScriptRoot
$DataDir = Join-Path $env:LOCALAPPDATA "captcha-decoder"
New-Item -ItemType Directory -Force -Path $DataDir | Out-Null

Write-Host "=== Installing Perfect Offline Captcha Decoder for Windows ==="
$Python = Get-Command python -ErrorAction SilentlyContinue
if (-not $Python) {
  Write-Host "Python 3.11+ is required. Install it from https://www.python.org/downloads/windows/ and re-run."
  exit 1
}
$Venv = Join-Path $DataDir "venv"
if (-not (Test-Path (Join-Path $Venv "Scripts\python.exe"))) {
  & python -m venv $Venv
}
& (Join-Path $Venv "Scripts\pip.exe") install --quiet --upgrade pip
& (Join-Path $Venv "Scripts\pip.exe") install --quiet -r (Join-Path $ProjectDir "requirements.txt")

$Launcher = Join-Path $DataDir "captcha-decoder.cmd"
@"
@echo off
set PYTHONPATH=$ProjectDir;%PYTHONPATH%
"$Venv\Scripts\python.exe" -m captchadecoder.desktop_launcher %*
"@ | Set-Content -Encoding ASCII $Launcher

$Shell = New-Object -ComObject WScript.Shell
$Shortcut = Join-Path ([Environment]::GetFolderPath("Desktop")) "Perfect Offline Captcha Decoder.lnk"
$Link = $Shell.CreateShortcut($Shortcut)
$Link.TargetPath = $Launcher
$Link.WorkingDirectory = $ProjectDir
$Link.IconLocation = Join-Path $ProjectDir "assets\icon.ico"
$Link.Save()

Write-Host "Installed: $Launcher"
Write-Host "On first launch the app downloads the CaptchaKraken model from Hugging Face (~3.8 GB), then runs 100% offline."
