@echo off
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0Set-PaletteMode.ps1" -Mode preset
set "result=%ERRORLEVEL%"
echo(
pause
exit /b %result%
