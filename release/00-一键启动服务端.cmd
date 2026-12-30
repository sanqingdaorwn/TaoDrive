@echo off
setlocal DisableDelayedExpansion
chcp 65001 >nul
if not exist "%~dp0TaoDesk.exe" goto missing
if not exist "%~dp0TaoDrive.exe" goto missing
start "" /D "%~dp0." "%~dp0TaoDesk.exe"
if errorlevel 1 goto failed
exit /b 0

:missing
echo 未找到完整的服务端程序。请先解压整个 Windows 服务端压缩包。
echo 请把本启动文件、TaoDesk.exe 和 TaoDrive.exe 放在同一个文件夹里。
echo 已有资料时请在原 NAS 安装目录启动，以免打开空库。
pause
exit /b 1

:failed
echo 管理中心启动失败，请查看 Windows 提示或双击同目录的 TaoDesk.exe。
pause
exit /b 1
