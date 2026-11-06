@echo off
rem ============================================================================
rem check-env.bat - Windows entry: environment self-check before first run.
rem
rem All real checks live in check-env.ps1 (PowerShell). This wrapper only:
rem   1) switches the console to UTF-8 so Chinese output is readable
rem   2) verifies that powershell.exe exists (fail loudly, never flash-close)
rem   3) pauses by default so a double-click keeps the result on screen
rem
rem Usage:
rem   check-env.bat             run the self-check, then wait for a key press
rem   check-env.bat -NoPause    run the self-check and exit immediately
rem
rem IMPORTANT: the first executable command must be "chcp 65001" and every
rem line above it must be pure ASCII (cmd.exe parsing rule). Chinese text is
rem only allowed below this header. See verify-win-scripts.sh / .gitattributes.
rem ============================================================================
chcp 65001 >nul
setlocal enabledelayedexpansion
set "ROOT_DIR=%~dp0"
set "NO_PAUSE=0"

rem ---------------------------------------------------------------------------
rem 0. 参数解析
rem ---------------------------------------------------------------------------
:parse_args
if "%~1"=="" goto args_done
if /i "%~1"=="-NoPause" (
    set "NO_PAUSE=1"
    shift
    goto parse_args
)
if /i "%~1"=="--no-pause" (
    set "NO_PAUSE=1"
    shift
    goto parse_args
)
echo [WARN]  忽略未知参数：%~1（本入口只接受 -NoPause）
shift
goto parse_args
:args_done

rem ---------------------------------------------------------------------------
rem 1. 前置：必须存在 Windows PowerShell，否则明确报错而不是静默闪退
rem ---------------------------------------------------------------------------
where powershell >nul 2>nul
if errorlevel 1 (
    echo [ERROR] Windows PowerShell ^(powershell.exe^) was not found in PATH.
    echo [ERROR] This entry needs Windows PowerShell 5.1 or later.
    echo [ERROR] Fix: make sure this folder is in PATH:
    echo [ERROR]      %SystemRoot%\System32\WindowsPowerShell\v1.0
    echo [ERROR] Meanwhile you can check manually: java -version / mvn -v / node -v
    goto fail
)

rem ---------------------------------------------------------------------------
rem 2. 调用真正的检查逻辑（-ExecutionPolicy Bypass 免去用户改系统设置）
rem ---------------------------------------------------------------------------
powershell -NoProfile -ExecutionPolicy Bypass -File "!ROOT_DIR!check-env.ps1"
set "RC=%ERRORLEVEL%"
if not "!RC!"=="0" goto fail
set "RC=0"
goto finish

:fail
if not defined RC set "RC=1"
if "!RC!"=="0" set "RC=1"

rem ---------------------------------------------------------------------------
rem 3. 结果停留：默认暂停（双击场景），仅 -NoPause 参数时跳过
rem    （刻意不看 CI 环境变量：很多 IDE/终端预设了 CI，会让失败窗口瞬间关闭）
rem ---------------------------------------------------------------------------
:finish
echo.
if "!RC!"=="0" (
    echo [OK] 环境自检通过，可以继续构建：build-all.bat
) else (
    echo [FAIL] 环境自检发现阻断项，请按上方 [FAIL] 提示修复后重跑 check-env.bat。
)
echo.
if "!NO_PAUSE!"=="1" goto no_pause
echo 按任意键关闭窗口……
pause >nul
:no_pause
endlocal & exit /b %RC%
