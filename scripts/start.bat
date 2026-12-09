@echo off
chcp 65001 >nul
title Iunx 手机访问服务
cd /d "%~dp0"
echo ============================================
echo   Iunx - DeepSeek Harness 手机访问服务
echo   手机和电脑连同一个 Wi-Fi，App 里填 电脑IP:8765
echo   关闭本窗口即停止服务
echo ============================================
echo.
node "%~dp0..\proxy\iunx-server.mjs"
echo.
echo 服务已退出。
pause
