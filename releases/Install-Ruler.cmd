@echo off
setlocal
chcp 65001 >nul
title PICO - 空间标尺 1.4.10 面积自动闭合版
echo 请只连接一台 PICO 头显，开启已配对的无线调试或 USB 调试并保持亮屏。
where pico-cli.cmd >nul 2>nul
if errorlevel 1 (
  echo 未找到 pico-cli.cmd，请在已安装 PICO CLI 的电脑运行。
  goto failed
)
set "RULER_APK=%~dp0SpatialRuler-1.4.10-area.apk"
if not exist "%RULER_APK%" (
  echo 安装包需要和安装脚本放在同一文件夹。
  goto failed
)
if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" start-server
powershell.exe -NoProfile -Command "$ErrorActionPreference='Stop'; $raw = @(pico-cli.cmd device list --format json); if ($LASTEXITCODE -ne 0) {exit 1}; $r = ($raw -join [Environment]::NewLine) | ConvertFrom-Json; $online = @($r.devices | Where-Object { $_.state -eq 'device' }); if ($online.Count -ne 1) {Write-Host '请确认只有一台头显在线。'; exit 1}; $deviceId = [string]$online[0].id; if ($deviceId -notmatch '^[A-Za-z0-9_.:-]+$') {exit 1}; $online[0] | Format-List | Out-Host; $confirm = Read-Host '确认在这台头显上安装或更新空间标尺 1.4.10 面积自动闭合版？输入 Y 确认'; if ($confirm -ne 'Y') {exit 2}; pico-cli.cmd app install $env:RULER_APK --device $deviceId --replace; if ($LASTEXITCODE -ne 0) {exit 1}"
if errorlevel 2 exit /b 0
if errorlevel 1 goto failed
echo 已安装。打开「空间标尺」，允许手部和眼动追踪。注视右食指圆环，捏住拉线，松开结束。看向已有端点，捏住拖动。
pause
exit /b 0
:failed
echo 安装未完成，请检查上方提示。
pause
exit /b 1
