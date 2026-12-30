@echo off
chcp 65001 >nul
"%~dp0TaoDrive.exe" --check-archive "%~1"
pause
