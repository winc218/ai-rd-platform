@echo off
rem ============================================================================
rem sync.bat - Windows entry: commit + push local changes to GitHub.
rem
rem All real logic lives in sync.ps1 (PowerShell). This wrapper only:
rem   1) switches the console to UTF-8 so Chinese output is readable
rem   2) verifies that powershell.exe exists (fail loudly, never flash-close)
rem   3) forwards the commit message to sync.ps1
rem
rem Usage:
rem   sync.bat "what changed"    commit with this message, then push
rem   sync.bat                   push existing local commits only
rem
rem No pause on purpose: this is a command-line tool. Run it from a terminal
rem so you can see the exit code (0=ok, 1=no message, 2=remote ahead, 3=failed).
rem
rem IMPORTANT: the first executable command must be "chcp 65001" and every
rem line above it must be pure ASCII (cmd.exe parsing rule). Chinese text is
rem only allowed below this header. See verify-win-scripts.sh / .gitattributes.
rem ============================================================================
chcp 65001 >nul
setlocal enabledelayedexpansion
set "ROOT_DIR=%~dp0"

rem ---------------------------------------------------------------------------
rem 0. 前置：必须存在 Windows PowerShell，否则明确报错而不是静默闪退
rem ---------------------------------------------------------------------------
where powershell >nul 2>nul
if errorlevel 1 (
    echo [ERROR] Windows PowerShell ^(powershell.exe^) was not found in PATH.
    echo [ERROR] This entry needs Windows PowerShell 5.1 or later.
    exit /b 3
)

rem ---------------------------------------------------------------------------
rem 1. 转发提交说明（未提供时为空，由 sync.ps1 判断是否需要）
rem ---------------------------------------------------------------------------
powershell -NoProfile -ExecutionPolicy Bypass -File "!ROOT_DIR!sync.ps1" -Message "%~1"
set "RC=%ERRORLEVEL%"

rem ---------------------------------------------------------------------------
rem 2. 失败时给出可操作的下一步提示
rem ---------------------------------------------------------------------------
if "!RC!"=="1" echo [FAIL] 缺少提交说明：sync.bat "说明这次改了什么"
if "!RC!"=="2" echo [FAIL] 远程有更新，请先执行：git pull --rebase origin main
if "!RC!"=="3" echo [FAIL] 推送失败，请检查 SSH：ssh -T git@github.com

endlocal & exit /b %RC%
