@echo off
rem ============================================================================
rem build-all.bat - one-shot build: frontend dist + backend fat jar
rem ----------------------------------------------------------------------------
rem What it does (single command, the recommended flow on a Windows dev box):
rem   1) Preflight: JDK ^>= 17 (17/21 baseline), node ^>= 18, npm, mvn
rem   2) Build frontend  -^> frontend\dist (reuses node_modules when usable)
rem   3) Package backend -^> backend\target\ai-rd-platform-<ver>.jar
rem      The jar embeds frontend\dist (BOOT-INF\classes\static), so "java -jar"
rem      runs the whole system: single process, single port 8080.
rem   4) Self-check: index.html and its hashed assets really made it into the jar
rem      (guards against "blank page" and "hash mismatch -^> assets 404").
rem
rem Usage:
rem   build-all.bat                  full build (frontend + backend)
rem   build-all.bat -SkipFrontend    backend only, reuse existing frontend\dist
rem   build-all.bat -NoPause         do not pause at the end (CI / scripts)
rem
rem IMPORTANT: the first executable command must be "chcp 65001" and every
rem line above it must be pure ASCII (cmd.exe parses the file with the current
rem code page before chcp takes effect). Chinese text is only allowed below
rem this header. Enforced by verify-win-scripts.sh and .gitattributes.
rem ============================================================================
chcp 65001 >nul 2>&1

rem ---------------------------------------------------------------------------
rem Guard: a '!' inside the project path breaks delayed expansion, so the check
rem is deliberately done BEFORE "setlocal enabledelayedexpansion" and without
rem any parenthesised block (a '!' would otherwise be eaten while parsing).
rem ---------------------------------------------------------------------------
set "ROOT_DIR=%~dp0"
set "BAD_PATH=0"
set "ROOT_DIR_NOBANG=%ROOT_DIR:!=%"
if "%ROOT_DIR%"=="%ROOT_DIR_NOBANG%" goto path_ok
set "BAD_PATH=1"
:path_ok
set "ROOT_DIR_NOBANG="

setlocal enabledelayedexpansion
if "!BAD_PATH!"=="1" (
    echo [ERROR] 工程路径不能包含感叹号（exclamation mark）：!ROOT_DIR!
    echo [ERROR] cmd.exe 的延迟展开会吃掉路径里的感叹号，导致变量解析错误。
    echo [ERROR] 请把工程移动到不含感叹号的路径（例：C:\work\ai-rd-platform）后重试。
    goto fail
)

set "FRONTEND_DIR=!ROOT_DIR!frontend"
set "BACKEND_DIR=!ROOT_DIR!backend"
set "SKIP_FRONTEND=0"
set "NO_PAUSE=0"

rem ---------------------------------------------------------------------------
rem 0. 参数解析
rem ---------------------------------------------------------------------------
:parse_args
if "%~1"=="" goto args_done
if /i "%~1"=="-SkipFrontend" (
    set "SKIP_FRONTEND=1"
    shift
    goto parse_args
)
if /i "%~1"=="--skip-frontend" (
    set "SKIP_FRONTEND=1"
    shift
    goto parse_args
)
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
echo [ERROR] 未知参数：%~1（可用 -SkipFrontend / -NoPause）
goto fail
:args_done

echo [INFO]  工程根目录：!ROOT_DIR!

rem ---------------------------------------------------------------------------
rem 1. 环境检查
rem ---------------------------------------------------------------------------
where java >nul 2>&1
if errorlevel 1 (
    echo [ERROR] 未找到 java，请安装 JDK 17 或 JDK 21，并把 %%JAVA_HOME%%\bin 加入 PATH。
    goto fail
)
where mvn >nul 2>&1
if errorlevel 1 (
    echo [ERROR] 未找到 mvn，请安装 Maven 3.8+ 并把 bin 目录加入 PATH。
    goto fail
)

rem 解析 java -version 首行中的版本号（形如 java version "17.0.9" / openjdk version "21" / "1.8.0_202"）
set "JAVA_VER="
for /f "tokens=3" %%v in ('java -version 2^>^&1 ^| findstr /i "version"') do (
    if not defined JAVA_VER set "JAVA_VER=%%~v"
)
if not defined JAVA_VER (
    echo [ERROR] 无法识别 JDK 版本，请切换到 JDK 17 或 JDK 21。
    goto fail
)

set "JAVA_MAJOR="
for /f "tokens=1,2 delims=._-" %%a in ("!JAVA_VER!") do (
    if "%%a"=="1" (set "JAVA_MAJOR=%%b") else (set "JAVA_MAJOR=%%a")
)
if not defined JAVA_MAJOR (
    echo [ERROR] 无法识别 JDK 版本：!JAVA_VER!，请切换到 JDK 17 或 JDK 21。
    goto fail
)
echo(!JAVA_MAJOR!| findstr /r "^[0-9][0-9]*$" >nul
if errorlevel 1 (
    echo [ERROR] 无法解析 JDK 主版本号：!JAVA_VER!
    goto fail
)
if !JAVA_MAJOR! LSS 17 (
    echo [ERROR] 当前 JDK 版本为 !JAVA_MAJOR!（!JAVA_VER!），本项目要求 JDK 17 或 JDK 21。
    echo [ERROR] 请把 JAVA_HOME 指向 JDK 17/21 后重试（例：set JAVA_HOME=C:\Program Files\Java\jdk-17）。
    goto fail
)
if "!JAVA_MAJOR!"=="17" goto jdk_ok
if "!JAVA_MAJOR!"=="21" goto jdk_ok
echo [WARN]  当前 JDK 版本为 !JAVA_MAJOR!（!JAVA_VER!），建议使用 JDK 17 或 JDK 21（行内生产基线）。构建将继续。
:jdk_ok

if "!SKIP_FRONTEND!"=="1" goto check_skip
where node >nul 2>&1
if errorlevel 1 (
    echo [ERROR] 未找到 node，请安装 Node.js 18+（前端构建必需）。
    goto fail
)
where npm >nul 2>&1
if errorlevel 1 (
    echo [ERROR] 未找到 npm，请确认 Node.js 安装完整。
    goto fail
)
set "NODE_VER="
set "NODE_MAJOR="
for /f "delims=" %%v in ('node -v') do set "NODE_VER=%%v"
if not defined NODE_VER (
    echo [ERROR] 无法获取 Node.js 版本（node -v 无输出）。
    goto fail
)
for /f "tokens=1 delims=." %%a in ("!NODE_VER:v=!") do set "NODE_MAJOR=%%a"
if not defined NODE_MAJOR (
    echo [ERROR] 无法识别 Node.js 版本：!NODE_VER!
    goto fail
)
echo(!NODE_MAJOR!| findstr /r "^[0-9][0-9]*$" >nul
if errorlevel 1 (
    echo [ERROR] 无法解析 Node.js 主版本号：!NODE_VER!
    goto fail
)
if !NODE_MAJOR! LSS 18 (
    echo [ERROR] 当前 Node.js 版本为 !NODE_VER!，Vite 5 需要 Node.js 18+，请升级后重试。
    goto fail
)
echo [INFO]  环境检查通过：JDK !JAVA_VER! / Node !NODE_VER!
goto check_done

:check_skip
rem 跳过前端构建时不需要 node/npm，但必须已经有可用的 dist，否则打出来的 jar 是白屏
if not exist "!FRONTEND_DIR!\dist\index.html" (
    echo [ERROR] 已指定 -SkipFrontend，但 !FRONTEND_DIR!\dist\index.html 不存在。
    echo [ERROR] 请先执行一次完整构建：build-all.bat
    goto fail
)
echo [INFO]  环境检查通过：JDK !JAVA_VER!（-SkipFrontend：复用现成 frontend\dist）
:check_done

rem ---------------------------------------------------------------------------
rem 2. 构建前端 -^> frontend\dist
rem ---------------------------------------------------------------------------
if "!SKIP_FRONTEND!"=="1" goto skip_fe

echo.
echo [INFO]  ========== [1/3] 构建前端（npm install --include=dev ^&^& npm run build）==========
cd /d "!FRONTEND_DIR!"
if errorlevel 1 (
    echo [ERROR] 无法进入前端目录：!FRONTEND_DIR!
    goto fail
)

rem 兼容性处理：本工程历史上用 pnpm（存在 pnpm-lock.yaml）。若 node_modules 是 pnpm 装的
rem （存在 .pnpm 目录 / .modules.yaml），npm 无法复用该结构，会报
rem "Cannot read properties of null (reading 'matches')"。该目录可再生，清理后重装。
if exist "!FRONTEND_DIR!\node_modules\.pnpm" (
    echo [WARN]  检测到 pnpm 安装的 node_modules，npm 无法复用该结构，正在清理后重新安装……
    rd /s /q "!FRONTEND_DIR!\node_modules"
)
if exist "!FRONTEND_DIR!\node_modules\.modules.yaml" (
    echo [WARN]  检测到 pnpm 安装的 node_modules，npm 无法复用该结构，正在清理后重新安装……
    rd /s /q "!FRONTEND_DIR!\node_modules"
)

rem --include=dev：vite/typescript/@vitejs 均在 devDependencies，缺了无法构建
rem 前置保护（P2-9）：npm ci 会「先删 node_modules 再装」。在完全离线、只靠预置
rem node_modules 的机器上，一旦 registry / 本地缓存不可达，npm ci 会把原本可用的依赖弄没。
rem 因此先判断「node_modules 已存在且依赖树自洽（npm ls --depth=0 exit 0）」-^> 直接复用。
set "REUSE_DEPS=0"
if not exist "!FRONTEND_DIR!\node_modules" goto install_deps
call npm ls --depth=0 >nul 2>&1
if errorlevel 1 goto install_deps
set "REUSE_DEPS=1"
goto deps_ready

:install_deps
if not exist "!FRONTEND_DIR!\package-lock.json" goto npm_install
echo [INFO]  使用 npm ci 按 package-lock.json 精确安装依赖
call npm ci --include=dev --no-audit --no-fund
if not errorlevel 1 goto deps_ready
echo [WARN]  npm ci 失败（lock 可能与 package.json 不同步），回退 npm install 重新解析……
:npm_install
call npm install --include=dev --no-audit --no-fund
if errorlevel 1 (
    echo [ERROR] 依赖安装失败：请检查 npm registry 是否可达（行内可配置 https://nexus.xxx/repository/npm-public/）。
    goto fail
)
:deps_ready
if "!REUSE_DEPS!"=="1" echo [INFO]  检测到可用的 node_modules 且 npm ls --depth=0 通过，复用已有依赖（跳过安装）

call npm run build
if errorlevel 1 (
    echo [ERROR] 前端构建（npm run build）失败：请查看上方 vite 报错（常见为 TS 类型错误）。
    goto fail
)
if not exist "!FRONTEND_DIR!\dist\index.html" (
    echo [ERROR] 前端构建产物缺失：!FRONTEND_DIR!\dist\index.html 不存在。
    goto fail
)
echo [INFO]  前端产物就绪：!FRONTEND_DIR!\dist
goto fe_done

:skip_fe
echo.
echo [WARN]  ========== [1/3] 跳过前端构建（-SkipFrontend），复用 !FRONTEND_DIR!\dist ==========
:fe_done

rem ---------------------------------------------------------------------------
rem 3. 打包后端（默认路径：maven-resources-plugin 把 ..\frontend\dist 拷进 jar）
rem ---------------------------------------------------------------------------
echo.
echo [INFO]  ========== [2/3] 打包后端（mvn clean package -DskipTests）==========
cd /d "!BACKEND_DIR!"
if errorlevel 1 (
    echo [ERROR] 无法进入后端目录：!BACKEND_DIR!
    goto fail
)

call mvn clean package -DskipTests
if errorlevel 1 (
    echo [ERROR] 后端打包失败：请查看上方 Maven 报错（若为依赖下载失败，请检查行内 Maven 私服配置）。
    goto fail
)

rem ---------------------------------------------------------------------------
rem 4. 产物自检（关键：防止交付一个白屏包）
rem ---------------------------------------------------------------------------
echo.
echo [INFO]  ========== [3/3] 产物自检 ==========

rem 取非 .original 的 jar（Spring Boot repackage 会把原包重命名为 *.jar.original）
rem 注意：%%~f 去掉引号，否则 JAR_PATH 会带双引号，后面 jar tf "!JAR_PATH!" 会变成 ""path""
set "JAR_PATH="
for %%f in ("!BACKEND_DIR!\target\*.jar") do (
    if /i not "%%~xf"==".original" (
        if not defined JAR_PATH set "JAR_PATH=%%~ff"
    )
)
if not defined JAR_PATH (
    echo [ERROR] 未找到打包产物：!BACKEND_DIR!\target\*.jar 不存在。
    goto fail
)

set "JAR_SIZE_BYTES="
for %%f in ("!JAR_PATH!") do set "JAR_SIZE_BYTES=%%~zf"
if not defined JAR_SIZE_BYTES (
    echo [ERROR] 无法读取打包产物体积：!JAR_PATH!
    goto fail
)
set /a JAR_SIZE_MB=!JAR_SIZE_BYTES!/1048576

echo [INFO]  打包完成
echo [INFO]  产物路径：!JAR_PATH!
echo [INFO]  产物体积：!JAR_SIZE_MB! MB（!JAR_SIZE_BYTES! 字节）

where jar >nul 2>&1
if errorlevel 1 (
    echo [ERROR] 未找到 jar 命令（JDK 自带），无法自检产物，请把 %%JAVA_HOME%%\bin 加入 PATH。
    goto fail
)

rem 一次性把 jar 条目列表落到临时文件，避免后续多次读 jar（大 jar 反复解压索引很慢）
set "JAR_ENTRIES=%TEMP%\aird_jar_entries.txt"
if not defined TEMP set "JAR_ENTRIES=!BACKEND_DIR!target\aird_jar_entries.txt"
jar tf "!JAR_PATH!" > "!JAR_ENTRIES!"
if errorlevel 1 (
    echo [ERROR] 读取 jar 条目失败：!JAR_PATH!
    goto fail
)

rem 自检①：前端首页是否进了 jar
findstr /i /c:"BOOT-INF/classes/static/index.html" "!JAR_ENTRIES!" >nul
if errorlevel 1 (
    echo [ERROR] 自检失败①：前端产物未进入 jar，请检查 frontend\dist 是否构建成功。
    echo [ERROR] 排查：① 确认 !FRONTEND_DIR!\dist\index.html 存在；
    echo [ERROR]       ② 确认 mvn 执行时未加 -Dskip.frontend.copy=true；
    echo [ERROR]       ③ 不要用 mvn package（不加 clean）复用旧的 target\classes。
    del "!JAR_ENTRIES!" >nul 2>&1
    goto fail
)
echo [INFO]  自检通过①：jar 内已包含 BOOT-INF/classes/static/index.html

rem 自检②：index.html 里引用的带 hash 的 assets 文件名是否也都在 jar 内。
rem 作用：防止「index.html 是新的、assets 是旧的」这类 hash 不匹配 —— 页面能打开但 JS/CSS 全 404，表现为白屏。
rem 用 PowerShell 做正则提取 + 比对（cmd 的 findstr 不支持 + / 分组，无法解析 hash 文件名）。
rem 说明：这段内联 PowerShell 刻意只用 ASCII 输出 —— 参数经过 cmd 与 code page 双重解析，
rem       ASCII 能消除任何编码歧义；中文解释由上一行的 rem 承担。
set "AIRD_JAR_FILE=!JAR_PATH!"
set "AIRD_DIST=!FRONTEND_DIR!\dist"
set "AIRD_ENTRIES=!JAR_ENTRIES!"
where powershell >nul 2>&1
if errorlevel 1 (
    echo [WARN]  powershell not found, self-check 2/2 skipped (hash consistency not verified).
    goto selfcheck2_done
)
powershell -NoProfile -ExecutionPolicy Bypass -Command "$idx = Join-Path $env:AIRD_DIST 'index.html'; $entries = Get-Content -LiteralPath $env:AIRD_ENTRIES; $refs = @([regex]::Matches((Get-Content -Raw -Encoding UTF8 -LiteralPath $idx), 'assets/[A-Za-z0-9._-]+\.(js|css)') | ForEach-Object { $_.Value } | Sort-Object -Unique); if ($refs.Count -eq 0) { Write-Host '[WARN]  self-check 2/2: no asset reference parsed from index.html, skipped'; exit 0 }; $missing = @($refs | Where-Object { $entries -notcontains ('BOOT-INF/classes/static/' + $_) }); if ($missing.Count -gt 0) { foreach ($m in $missing) { Write-Host ('[WARN]  missing in jar: ' + $m) }; exit 1 }; Write-Host ('[INFO]  self-check 2/2 passed: all ' + $refs.Count + ' referenced asset(s) are inside the jar'); exit 0"
if errorlevel 1 (
    echo [ERROR] 自检失败②：index.html 引用的资源在 jar 内不存在（hash 不匹配会导致白屏）。
    echo [ERROR] 处理：执行 mvn clean 后重新完整打包（build-all.bat），不要复用旧的 target\classes。
    del "!JAR_ENTRIES!" >nul 2>&1
    goto fail
)
:selfcheck2_done
del "!JAR_ENTRIES!" >nul 2>&1

rem ---------------------------------------------------------------------------
rem 5. 运行提示（单 jar 一条命令即可运行）
rem ---------------------------------------------------------------------------
echo.
echo ----------------------------------------------------------------------------
echo 构建完成：前端 dist + 后端 fat jar -^> 单个可运行 jar（已自检通过）
echo.
echo 【运行】java -jar !JAR_PATH!
echo        ^(零配置直跑：未指定 profile 时默认按 dev 运行；生产须显式 SPRING_PROFILES_ACTIVE=prod 并注入 AES_KEY_REF^)
echo 访问 http://localhost:8080/
echo 【说明】该 jar 已内含前端，单进程单端口，无需单独部署前端
echo ----------------------------------------------------------------------------
set "RC=0"
goto finish

:fail
set "RC=1"

rem ---------------------------------------------------------------------------
rem 6. 结果停留：成功/失败都停下来，让用户看清；仅 -NoPause 参数时跳过
rem    （刻意不看 CI 环境变量：很多 IDE/终端预设了 CI，会让失败窗口瞬间关闭）
rem ---------------------------------------------------------------------------
:finish
echo.
if "!RC!"=="0" (
    echo [OK] 构建成功，产物可直接运行：java -jar !JAR_PATH!
) else (
    echo [FAIL] 构建失败，请按上方 [ERROR] 提示修复后重跑 build-all.bat。
)
echo.
if "!NO_PAUSE!"=="1" goto finish_nopause
echo 按任意键关闭窗口……
pause >nul
:finish_nopause
endlocal & exit /b %RC%
