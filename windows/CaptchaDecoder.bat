@echo off
setlocal
set "HERE=%~dp0"
if exist "%HERE%PerfectOfflineCaptchaDecoder.exe" (
  "%HERE%PerfectOfflineCaptchaDecoder.exe" %*
) else (
  python "%HERE%run_desktop.py" %*
)
endlocal
