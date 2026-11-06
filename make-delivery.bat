@echo off
rem ============================================================================
rem make-delivery.bat - Windows entry: build the delivery (source) package.
rem
rem All real work is done by make-delivery.ps1. This wrapper only:
rem   1) switches the console to UTF-8 so Chinese output is readable
rem   2) verifies that powershell.exe exists (fail loudly, never flash-close)
rem   3) bypasses the execution policy so users need no system change
rem   4) forwards -Out / every other argument except -NoPause
rem
rem Usage:
rem   make-delivery.bat                 build the source package
rem   make-delivery.bat -Out D:\pkg     custom output directory
rem   make-delivery.bat -NoPause        do not pause at the end
rem
rem IMPORTANT: the first executable command must be "chcp 65001" and every
rem line above it must be pure ASCII (cmd.exe parsing rule). Chinese text is
rem only allowed below this header. See verify-win-scripts.sh / .gitattributes.
rem ============================================================================
chcp 65001 >nul
setlocal enabledelayedexpansion
set "ROOT_DIR=%~dp0"
set "NO_PAUSE=0"
set "PS_ARGS="

rem ---------------------------------------------------------------------------
rem 0. 参数解析：-NoPause 由本脚本消费，其余原样透传给 make-delivery.ps1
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
set "PS_ARGS=!PS_ARGS! %1"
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
    goto fail
)

rem ---------------------------------------------------------------------------
rem 2. 调用真正的打包逻辑
rem ---------------------------------------------------------------------------
powershell -NoProfile -ExecutionPolicy Bypass -File "!ROOT_DIR!make-delivery.ps1" !PS_ARGS!
set "RC=%ERRORLEVEL%"
if not "!RC!"=="0" goto fail
set "RC=0"
goto finish

:fail
if not defined RC set "RC=1"
if "!RC!"=="0" set "RC=1"

rem ---------------------------------------------------------------------------
rem 3. 结果停留：默认暂停，仅 -NoPause 参数时跳过
rem    （刻意不看 CI 环境变量：很多 IDE/终端预设了 CI，会让失败窗口瞬间关闭）
rem ---------------------------------------------------------------------------
:finish
echo.
if "!RC!"=="0" (
    echo [OK] 交付包已生成，目录：!ROOT_DIR!_delivery
) else (
    echo [FAIL] 交付包生成失败，退出码 !RC!，请查看上方错误信息。
)
echo.
if "!NO_PAUSE!"=="1" goto no_pause
echo 按任意键关闭窗口……
pause >nul
:no_pause
endlocal & exit /b %RC%
