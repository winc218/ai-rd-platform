# ==============================================================================
# 运行环境自检（Windows PowerShell）
# ------------------------------------------------------------------------------
# 用途：启动本项目前，确认 JDK / Maven / Node / 端口 / 产物 是否就绪。
#       重点校验「mvn 实际使用的 JDK」——它与 java -version 不一致是最常见的坑。
# 用法：.\check-env.ps1   或双击 check-env.bat
# 退出码：0=可以运行；1=有阻断项（FAIL）
# ==============================================================================

$ErrorActionPreference = 'SilentlyContinue'
$script:Ok = 0; $script:Warn = 0; $script:Fail = 0

function Write-Ok   { param($m) Write-Host "  [OK]   $m" -ForegroundColor Green;  $script:Ok++ }
function Write-Warn { param($m) Write-Host "  [WARN] $m" -ForegroundColor Yellow; $script:Warn++ }
function Write-Fail { param($m) Write-Host "  [FAIL] $m" -ForegroundColor Red;    $script:Fail++ }
function Write-Fix  { param($m) Write-Host "         $m" -ForegroundColor DarkGray }

# 取某个 java 可执行文件的主版本号（兼容 1.8.0_xxx 老格式）
function Get-JavaMajor {
    param([string]$JavaExe)
    $out = & $JavaExe -version 2>&1 | Out-String
    if ($out -match 'version\s+"([0-9]+)(?:\.([0-9]+))?') {
        $major = $Matches[1]
        if ($major -eq '1' -and $Matches[2]) { return [int]$Matches[2] }
        return [int]$major
    }
    return $null
}

# 以脚本所在目录为工作目录：
# ① $PSScriptRoot 在 PS 3.0+ 可用（含 Windows PowerShell 5.1），双击 / 从任意目录调用都能取到项目根；
# ② 旧版或点源调用时 $PSScriptRoot 为空，回退到 $MyInvocation.MyCommand.Path；
# ③ -LiteralPath 避免路径中的 [ ] 被当作通配符。
$root = $PSScriptRoot
if (-not $root) { $root = Split-Path -Parent $MyInvocation.MyCommand.Path }
if (-not $root) { $root = (Get-Location).Path }
Set-Location -LiteralPath $root

Write-Host "=============================================================="
Write-Host " 运行环境自检 · ai-rd-platform"
Write-Host " 操作系统：$([System.Environment]::OSVersion.VersionString)  ($env:PROCESSOR_ARCHITECTURE)"
Write-Host "=============================================================="

# ---------------- 1. JDK ----------------
Write-Host ""
Write-Host "【1】JDK（必须 17 或 21）"
$javaCmd = Get-Command java -ErrorAction SilentlyContinue
$jdkMajor = $null
if ($javaCmd) {
    $raw = (& java -version 2>&1 | Out-String).Trim().Split("`n")[0].Trim()
    $jdkMajor = Get-JavaMajor "java"
    if ($jdkMajor -ge 17) {
        Write-Ok "java -version → $raw（主版本 $jdkMajor）"
    } else {
        Write-Fail "java 主版本为 $jdkMajor，低于 17。项目按 Java 17 编译，8/11 会报「无效的目标发行版: -release」"
        Write-Fix  "修复：安装 JDK 17 或 21，把 JAVA_HOME 指向它，并把 %JAVA_HOME%\bin 放到 PATH 最前"
    }
} else {
    Write-Fail "未找到 java 命令（PATH 中没有）"
}

if ($env:JAVA_HOME) {
    # Windows 下可执行文件是 java.exe；Linux/macOS 下是 java（本脚本也允许跨平台运行便于排查）
    $javaExeName = if ($env:OS -eq 'Windows_NT') { 'java.exe' } else { 'java' }
    $jhJava = Join-Path (Join-Path $env:JAVA_HOME 'bin') $javaExeName
    if (Test-Path $jhJava) {
        $jhMajor = Get-JavaMajor $jhJava
        Write-Ok "JAVA_HOME=$env:JAVA_HOME（其中 java 主版本 $jhMajor）"
        if ($jdkMajor -and $jhMajor -ne $jdkMajor) {
            Write-Warn "JAVA_HOME 指向的 JDK（$jhMajor）与 PATH 中 java（$jdkMajor）不是同一个，容易混淆"
        }
    } else {
        Write-Warn "JAVA_HOME 已设置但找不到 $jhJava"
    }
} else {
    Write-Warn "JAVA_HOME 未设置（若 mvn 能正常工作可忽略，但 IDE/脚本常依赖它）"
}

# ---------------- 2. Maven ----------------
Write-Host ""
Write-Host "【2】Maven（必须 3.6+，且其使用的 JDK 必须 ≥17）"
$mvnCmd = Get-Command mvn -ErrorAction SilentlyContinue
if ($mvnCmd) {
    $mvnOut = (& mvn -v 2>&1 | Out-String)
    if ($mvnOut -match 'Apache Maven\s+([0-9.]+)') { Write-Ok "Maven 版本 $($Matches[1])" }

    # 关键：mvn 实际生效的 JDK 未必等于 java -version（受 MAVEN_HOME、IDE 内置 Maven、mvn.cmd 影响）
    if ($mvnOut -match '(?:Java version|Java 版本):\s*([0-9]+)') {
        $mvnJdk = [int]$Matches[1]
        if ($mvnJdk -ge 17) {
            Write-Ok "mvn 实际使用 JDK $mvnJdk（这是编译真正生效的版本）"
        } else {
            Write-Fail "mvn 实际使用 JDK $mvnJdk —— 即使 java -version 是 17+，mvn 仍会用这个版本编译，导致失败"
            Write-Fix  "修复：确认 JAVA_HOME 指向 JDK 17/21；检查系统环境变量里是否有 MAVEN_OPTS/JDK 相关旧配置"
        }
    } else {
        Write-Warn "无法解析 mvn 使用的 JDK 版本，请手动执行 mvn -v 查看「Java version」一行"
    }
} else {
    Write-Fail "未找到 mvn 命令（PATH 中没有）"
}

# ---------------- 3. Node / npm ----------------
Write-Host ""
Write-Host "【3】Node / npm（仅构建前端需要；只跑现成 jar 可跳过）"
$nodeCmd = Get-Command node -ErrorAction SilentlyContinue
if ($nodeCmd) {
    $nodeVer = (& node -v 2>&1 | Out-String).Trim()
    $nodeMajor = [int](($nodeVer -replace '^v','') -split '\.')[0]
    if ($nodeMajor -ge 18) { Write-Ok "node $nodeVer" }
    else { Write-Warn "node $nodeVer 低于 18，Vite 5 可能无法构建" }
} else {
    Write-Warn "未找到 node（若只用现成 jar 不需要；若要构建前端需装 Node 18+）"
}

$npmCmd = Get-Command npm -ErrorAction SilentlyContinue
if ($npmCmd) {
    Write-Ok "npm $((& npm -v 2>&1 | Out-String).Trim())"
    $reg = (& npm config get registry 2>&1 | Out-String).Trim()
    Write-Fix "registry: $reg"
} elseif ($nodeCmd) {
    Write-Warn "有 node 但未找到 npm"
}

# ---------------- 4. 端口占用 ----------------
Write-Host ""
Write-Host "【4】端口占用（8080=应用，5173=前端开发服务器）"
function Test-Port {
    param([int]$Port, [string]$Name)
    $lines = netstat -ano 2>$null | Select-String ":$Port\s" | Select-String "LISTENING"
    if ($lines) {
        $pids = ($lines | ForEach-Object { ($_ -split '\s+')[-1] } | Sort-Object -Unique) -join ','
        $procNames = @()
        foreach ($p in ($pids -split ',')) {
            $pn = (Get-Process -Id ([int]$p) -ErrorAction SilentlyContinue).ProcessName
            if ($pn) { $procNames += "$pn($p)" }
        }
        Write-Warn "端口 $Port（$Name）已被占用：$($procNames -join ', ')。启动会失败，可用 taskkill /PID <pid> /F 结束"
    } else {
        Write-Ok "端口 $Port（$Name）空闲"
    }
}
Test-Port 8080 "应用"
Test-Port 5173 "前端 dev"

# ---------------- 5. 项目产物 ----------------
Write-Host ""
Write-Host "【5】项目产物"
if (Test-Path "backend\pom.xml") { Write-Ok "backend\pom.xml 存在" }
else { Write-Fail "当前目录不像项目根（缺 backend\pom.xml）" }

if (Test-Path "frontend\dist\index.html") {
    $cnt = (Get-ChildItem "frontend\dist" -Recurse -File | Measure-Object).Count
    Write-Ok "frontend\dist 已构建（$cnt 个文件）"
} else {
    Write-Warn "frontend\dist 缺失 —— 直接 mvn 打包后访问 8080 会 404/白屏"
    Write-Fix  "先执行：cd frontend; npm ci --include=dev; npm run build"
}

$jar = Get-ChildItem "backend\target\ai-rd-platform-*.jar" -ErrorAction SilentlyContinue |
       Where-Object { $_.Name -notlike "*original*" } | Select-Object -First 1
if ($jar) { Write-Ok "已打包：$($jar.Name)（$([math]::Round($jar.Length/1MB,1))MB）" }
else { Write-Warn "尚未打包（backend\target 下无 jar），需执行 mvn clean package 或 build-all.bat" }

if (Test-Path "frontend\node_modules") { Write-Ok "frontend\node_modules 已安装" }
else { Write-Warn "frontend\node_modules 缺失，构建前端前需 npm install" }

# ---------------- 6. 磁盘空间 ----------------
Write-Host ""
Write-Host "【6】磁盘可用空间"
$drive = (Get-Item -LiteralPath $root).PSDrive
if ($drive -and $drive.Free) {
    $freeGB = [math]::Round($drive.Free / 1GB, 1)
    if ($freeGB -ge 2) { Write-Ok "当前盘可用 ${freeGB}GB（构建需 ~1.5GB）" }
    else { Write-Warn "当前盘可用仅 ${freeGB}GB，构建可能因空间不足失败" }
}

# ---------------- 汇总 ----------------
Write-Host ""
Write-Host "=============================================================="
Write-Host " 结果：OK $script:Ok 项 / WARN $script:Warn 项 / FAIL $script:Fail 项"
if ($script:Fail -gt 0) {
    Write-Host " 结论：X 存在阻断项，请先按上面 [FAIL] 的提示修复" -ForegroundColor Red
    Write-Host "=============================================================="
    exit 1
} elseif ($script:Warn -gt 0) {
    Write-Host " 结论：! 可运行，但建议处理上面的 [WARN]" -ForegroundColor Yellow
    Write-Host "=============================================================="
    exit 0
} else {
    Write-Host " 结论：OK 环境就绪" -ForegroundColor Green
    Write-Host "=============================================================="
    exit 0
}
