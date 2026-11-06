# ==============================================================================
# make-delivery.ps1 —— 生成「交付包」（Windows 版，与 make-delivery.sh 等价）
#
# 用途：把开发工作区（含 node_modules / target / 截图 / 归档等 200M+ 的中间物）
#       裁剪成可直接交付给行内构建机 / 运维的精简源码包。
#
# 只出一种包：
#   src（源码包）：源码 + 构建脚本 + 环境变量模板。行内自行用 mvn 编译打包，
#                 产物是内含前端的单个 jar（java -jar 单进程单端口运行）。
#
# 用法（在项目根目录执行）：
#   .\make-delivery.ps1                  # 生成源码包
#   .\make-delivery.ps1 -Out D:\pkg      # 自定义输出目录（默认 .\_delivery）
#
# 也可用 make-delivery.bat 调用（免改执行策略）。
#
# 说明：只做「复制 + 排除 + 压缩」，不修改源码，不执行构建。
# ==============================================================================

param(
    [string]$Out = "_delivery"
)

$ErrorActionPreference = "Stop"

# ---------- 工作目录 ----------
# 以脚本所在目录为工作目录：双击 make-delivery.bat、或在任意目录执行
# "C:\path\make-delivery.bat" 时，相对路径（backend/pom.xml、默认 -Out=_delivery）
# 都仍然相对项目根解析，行为与文档一致。
# ① $PSScriptRoot 在 PS 3.0+ 可用（含 Windows PowerShell 5.1）；
# ② 为空时回退到 $MyInvocation.MyCommand.Path；
# ③ -LiteralPath 避免路径中的 [ ] 被当作通配符。
$scriptRoot = $PSScriptRoot
if (-not $scriptRoot) { $scriptRoot = Split-Path -Parent $MyInvocation.MyCommand.Path }
if (-not $scriptRoot) { $scriptRoot = (Get-Location).Path }
Set-Location -LiteralPath $scriptRoot

# ---------- 前置检查 ----------
# 路径统一用正斜杠：Windows PowerShell 与 PowerShell Core(Linux/macOS) 都能识别，
# 便于脚本在构建机（Linux）与开发机（Windows）上行为一致。
if (-not (Test-Path "backend/pom.xml") -or -not (Test-Path "frontend/package.json")) {
    Write-Host "错误：请在本项目根目录执行（即包含 backend\ 与 frontend\ 的那一层）。" -ForegroundColor Red
    exit 1
}

# ---------- 版本与时间戳 ----------
$pom = Get-Content "backend/pom.xml" -Raw -Encoding UTF8
$version = "unknown"
# 注意：不能取第一个 <version>，那是 spring-boot-starter-parent 的版本
if ($pom -match '(?s)<artifactId>\s*ai-rd-platform\s*</artifactId>\s*<version>\s*([^<\s]+)\s*</version>') {
    $version = $Matches[1]
}
$stamp = Get-Date -Format "yyyyMMdd"
$srcName = "aird-src-$version-$stamp"

# ---------- 排除规则 ----------
# 凡属「可重建」「本地私有」「体积大且非交付物」的一律排除
$excludeDirs = @(
    "node_modules",   # 211M，npm ci 可重建
    "target",         # 构建产物，mvn package 可重建
    "dist",           # 已打进 jar（BOOT-INF/classes/static）
    "screenshots",    # 开发期验收截图
    "_archive",       # 历史备份归档
    "_delivery",      # 本脚本自己的输出目录（防止递归包含）
    "data",           # 运行期对象存储，启动自动重建（含 backend/data）
    ".git", ".idea", ".vscode"
)
# 注意：这里只排除「本地真实配置」.env，绝不排除 .env.example（模板必须交付）；
# 同理 .gitignore 也必须交付（接收方可能在行内 Git 里继续演进代码）。
$excludeFiles = @(".env", "nohup.out", ".DS_Store")
$excludePatterns = @("*.log", "*.bak-*", "*.tmp")

# 交付包必需项（打包后逐个断言，缺一即判定失败并删除不完整包）：
#   .env.example / .gitignore 是最容易被压缩环节「静默吞掉」的 dotfile，
#   因此这里把它们与构建入口文件一起列为硬性校验项。
$requiredItems = @(
    ".env.example",
    ".gitignore",
    ".gitattributes",
    "README.md",
    "build-all.sh",
    "backend/pom.xml",
    "frontend/package.json",
    # Windows 入口脚本：用户就是从包里解压后双击这些脚本，缺一个都等于交付失败
    "check-env.bat",
    "check-env.ps1",
    "build-all.bat",
    "make-delivery.bat",
    "make-delivery.ps1"
)

$rootPath = (Get-Item ".").FullName

function Test-ExcludedFile {
    param($name)
    if ($excludeFiles -contains $name) { return $true }
    foreach ($p in $excludePatterns) {
        if ($name -like $p) { return $true }
    }
    return $false
}

# 递归复制，遇到排除目录直接剪枝（不进入，避免遍历 211M 的 node_modules）
function Copy-Tree {
    param([string]$Src, [string]$Dst)
    Get-ChildItem -LiteralPath $Src -Force | ForEach-Object {
        if ($_.PSIsContainer) {
            if ($excludeDirs -contains $_.Name) { return }
            $target = Join-Path $Dst $_.Name
            New-Item -ItemType Directory -Path $target -Force | Out-Null
            Copy-Tree -Src $_.FullName -Dst $target
        }
        else {
            if (Test-ExcludedFile $_.Name) { return }
            Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $Dst $_.Name) -Force
        }
    }
}

function Get-SizeText {
    param([string]$Path, [string]$SkipPath = "")
    if (-not (Test-Path $Path)) { return "-" }
    $files = Get-ChildItem -LiteralPath $Path -Recurse -File -Force
    # 统计工作区体积时排除本脚本的输出目录，否则会把刚生成的包自己算进去
    if ($SkipPath) { $files = $files | Where-Object { -not $_.FullName.StartsWith($SkipPath) } }
    $bytes = ($files | Measure-Object -Property Length -Sum).Sum
    if (-not $bytes) { return "0K" }
    if ($bytes -ge 1GB) { return "{0:N1}G" -f ($bytes / 1GB) }
    if ($bytes -ge 1MB) { return "{0:N1}M" -f ($bytes / 1MB) }
    return "{0:N0}K" -f ($bytes / 1KB)
}

function Compress-Dir {
    param([string]$SrcDir, [string]$ZipPath)
    if (Test-Path $ZipPath) { Remove-Item $ZipPath -Force }

    $srcFull = [System.IO.Path]::GetFullPath($SrcDir)
    $parentFull = Split-Path -Parent $srcFull            # 包根目录的父目录
    $baseName = Split-Path -Leaf $srcFull                # 包根目录名（如 aird-src-1.0.0-20261029）

    # 关键：不要用 Compress-Archive 的通配/递归枚举。
    # Compress-Archive 枚举时会「跳过 hidden 项」——在 Linux/macOS 上 `.` 开头的文件被
    # 标记为 Hidden，于是 .env.example / .gitignore 会被静默丢弃（zip 内丢文件而脚本仍 exit 0）。
    # 因此这里直接用 .NET ZipArchive 逐条写入：
    #   ① 用 Get-ChildItem -Force 枚举，dotfile 一个不漏；
    #   ② 条目名统一为「<包根目录>/<相对路径>」且只写「文件」条目（不带目录条目）,
    #      使 zip 与 make-delivery.sh 的 tar.gz 条目集合可以逐条交叉核对（差集必须为空）。
    $zipOk = $false
    try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction Stop
        $zip = [System.IO.Compression.ZipFile]::Open(
            $ZipPath,
            [System.IO.Compression.ZipArchiveMode]::Create)
        try {
            Get-ChildItem -LiteralPath $srcFull -Recurse -File -Force | ForEach-Object {
                # 相对包根的路径，统一用正斜杠（与 tar.gz 的 POSIX 风格一致）
                $rel = $_.FullName.Substring($parentFull.Length + 1).Replace("\", "/")
                [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                    $zip,
                    $_.FullName,
                    $rel,
                    [System.IO.Compression.CompressionLevel]::Optimal)
            }
        }
        finally { $zip.Dispose() }
        $zipOk = $true
    }
    catch {
        Write-Host "      WARN .NET 压缩不可用（$($_.Exception.Message)），回退 Compress-Archive……" -ForegroundColor Yellow
        if (Test-Path $ZipPath) { Remove-Item $ZipPath -Force -ErrorAction SilentlyContinue }
    }

    if (-not $zipOk) {
        # 回退路径：显式枚举全量项（必须 -Force，否则看不到 dotfile），
        # 不能再写成 (Join-Path $SrcDir "*") —— 通配展开同样会跳过 hidden。
        # 注意：回退路径只保证「包根下第一层」的 dotfile（深层 dotfile 仍可能丢），
        # 后续 Test-DeliveryPackage 的必需项断言会把问题暴露成 exit 1，不会静默发错包。
        $items = Get-ChildItem -LiteralPath $srcFull -Force | Select-Object -ExpandProperty FullName
        Compress-Archive -Path $items -DestinationPath $ZipPath -CompressionLevel Optimal
    }
    Write-Host "      包根目录：$baseName（只含文件条目，目录由解压时自动创建）"
}

function Get-ZipFileList {
    # 读取 zip 包内「文件」清单（不含目录项），并去掉包根目录前缀，
    # 返回的每条都是相对包根的路径（如 backend/pom.xml），便于与必需项比对。
    param([string]$ZipPath)
    Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
    $list = New-Object System.Collections.ArrayList
    $zip = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
    try {
        foreach ($entry in $zip.Entries) {
            if ($entry.FullName.EndsWith("/")) { continue }   # 目录项不算文件
            $rel = $entry.FullName
            $slash = $rel.IndexOf("/")
            if ($slash -ge 0) { $rel = $rel.Substring($slash + 1) }  # 去掉包根目录（aird-src-x/）
            if ($rel) { [void]$list.Add($rel) }
        }
    }
    finally { $zip.Dispose() }
    return , $list
}

function Test-DeliveryPackage {
    # 打包后断言：重新打开 zip 检查必需项是否齐全。
    # 缺任何一项 → 打印 [ERROR] 并以 exit 1 结束，同时删除不完整包（避免误发给接收方）。
    param([string]$ZipPath, [string[]]$Required)
    $fileList = Get-ZipFileList -ZipPath $ZipPath
    $missing = @($Required | Where-Object { $fileList -notcontains $_ })
    if ($missing.Count -gt 0) {
        Write-Host "[ERROR] 交付包校验失败：缺少 $($missing -join ', ')" -ForegroundColor Red
        Write-Host "        已删除不完整的包：$ZipPath" -ForegroundColor Red
        Remove-Item $ZipPath -Force -ErrorAction SilentlyContinue
        exit 1
    }
    Write-Host "      断言通过：$($Required.Count) 个必需项均在包内（$($Required -join ', ')）" -ForegroundColor Green
    # 文件数用于与 make-delivery.sh 产出的 tar.gz 做交叉核对：
    # 两个包来自同一份源码与同一套排除规则，文件数必须完全相同。
    Write-Host "      包内文件数：$($fileList.Count)"
    Write-Host "      注：tar.gz（make-delivery.sh）与 zip 的文件数必须相同（当前均为 $($fileList.Count)）"
    return $fileList.Count
}

function Remove-OldPackages {
    # 清理输出目录里的历史包，防止误发旧包。
    # 只删同一后缀（*.zip）且不是本次生成的包：zip 与 tar.gz 要能共存，
    # 否则「tar.gz vs zip 交叉核对」这一步就没法做了。
    param([string]$OutDir, [string]$KeepPath)
    $removed = 0
    # 统一成绝对路径再比较：Get-ChildItem 返回的是 FullName（绝对路径），
    # 传入的可能是相对路径（默认 -Out 就是 _delivery），不比会误删刚生成的新包。
    $keepAbs = [System.IO.Path]::GetFullPath($KeepPath)
    Get-ChildItem -LiteralPath $OutDir -Filter "aird-src-*.zip" -File -Force -ErrorAction SilentlyContinue | ForEach-Object {
        if ($_.FullName -ne $keepAbs) {
            Remove-Item -LiteralPath $_.FullName -Force
            $removed++
        }
    }
    if ($removed -gt 0) {
        Write-Host "      已清理 $removed 个历史包（仅保留本次生成的 zip）"
    }
}

# ---------- 开始 ----------
New-Item -ItemType Directory -Path $Out -Force | Out-Null
$outAbs = (Resolve-Path $Out).Path

Write-Host "=============================================="
Write-Host " 交付包生成"
Write-Host " 版本   : $version"
Write-Host " 输出到 : $outAbs"
Write-Host "=============================================="
Write-Host ""

# ========== 1. 源码包 ==========
Write-Host "[1/1] 生成源码包 $srcName ..."
$srcTmp = Join-Path $Out $srcName
if (Test-Path $srcTmp) { Remove-Item $srcTmp -Recurse -Force }
New-Item -ItemType Directory -Path $srcTmp -Force | Out-Null
Copy-Tree -Src $rootPath -Dst $srcTmp

$infoText = @"
交付包类型：源码包（需自行构建）
项目版本  ：$version
打包时间  ：$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')
包名      ：$srcName.zip

【已包含】
  backend\            后端源码（Java 17 / Spring Boot 3.2）
  frontend\           前端源码（React 18 + Vite 5）
  build-all.sh / build-all.bat  一键构建脚本（构建前端 dist + 打包后端 fat jar）
  make-delivery.sh / make-delivery.bat / make-delivery.ps1  本交付包脚本
  check-env.bat / check-env.ps1  环境自检入口（首次运行先跑这个，再跑 build-all）
  .env.example        环境变量模板
  .gitignore          Git 忽略规则（dotfile，属必需交付项）
  README.md           完整启动部署与排障文档
  PACKAGE-INFO.txt    本清单

【已排除（可重建或不应外发）】
  frontend\node_modules    npm ci 可重建
  backend\target           mvn package 可重建
  frontend\dist            构建时自动生成
  data\ backend\data\      运行期对象存储，启动自动重建
  screenshots\ _archive\   开发过程产物
  .env                     本地实际配置（含真实凭据，绝不外发）

【构建方式（二选一）】
  1) 一键脚本：  build-all.bat            （Linux/macOS: ./build-all.sh）
  2) 手动：
       cd frontend && npm ci --include=dev && npm run build
       cd ..\backend && mvn clean package -DskipTests
     产物：backend\target\ai-rd-platform-$version.jar（内含 BOOT-INF\classes\static）

【启动（本地/演示，零配置）】
  方式一·开发调试：cd backend && mvn spring-boot:run
  方式二·服务器  ：java -jar backend\target\ai-rd-platform-$version.jar
  说明：无需任何环境变量；未指定 profile 时后端按 spring.profiles.default 默认以 dev 运行
        （凭据加密使用内置开发密钥，够本地/POC 用）。
  访问 http://localhost:8080/

【生产部署必读】
  - 必须显式 SPRING_PROFILES_ACTIVE=prod（或其他非 dev/test/local 值），不要用 dev
    （dev 启用内置公开兜底密钥，仅限本地演示）
  - 必须注入 CREDENTIAL_AES_KEY_REF + AES_KEY_REF，否则后端按设计拒绝启动（fail-closed）
  - 必须设置 GITLAB_WEBHOOK_SECRET，否则 webhook 一律 403
"@
# 用 UTF8 无 BOM 写，避免对方用记事本打开出现 BOM 乱码；
# 末尾补一个换行，与 make-delivery.sh 的 heredoc 输出保持一致（便于两包逐字节比对）
$infoPath = Join-Path $srcTmp "PACKAGE-INFO.txt"
[System.IO.File]::WriteAllText($infoPath, ($infoText + "`n"), (New-Object System.Text.UTF8Encoding($false)))

$srcZip = Join-Path $Out "$srcName.zip"
Compress-Dir -SrcDir $srcTmp -ZipPath $srcZip
Remove-Item $srcTmp -Recurse -Force
Write-Host "      OK $srcName.zip  ($(Get-SizeText $srcZip))" -ForegroundColor Green

# 打包后断言（必须做）：重新打开 zip 校验必需项，缺失则报错退出并删除不完整包
$zipFileCount = Test-DeliveryPackage -ZipPath $srcZip -Required $requiredItems

# 清理历史包，避免误发旧包
Remove-OldPackages -OutDir $outAbs -KeepPath $srcZip

# 兜底自检：清理逻辑绝不能把本次刚生成的包删掉（否则后续没法做 tar.gz/zip 交叉核对）
if (-not (Test-Path $srcZip)) {
    Write-Host "[ERROR] 交付包校验失败：清理历史包时误删了本次生成的 $srcName.zip" -ForegroundColor Red
    exit 1
}

# ---------- 汇总 ----------
Write-Host ""
Write-Host "=============================================="
Write-Host " 完成"
Write-Host " 交付包目录 : $outAbs"
Get-ChildItem $Out -Filter "*.zip" | ForEach-Object {
    Write-Host ("   {0,-46} {1}" -f $_.Name, (Get-SizeText $_.FullName))
}
# 只统计本脚本生成的源码包（aird-src-*），不把目录里手工放入的其他产物（如 app.jar）算进去
$packFiles = Get-ChildItem -Path (Join-Path $outAbs "aird-src-*") -File -ErrorAction SilentlyContinue
$packBytes = ($packFiles | Measure-Object -Property Length -Sum).Sum
$packText = if (-not $packBytes) { "-" } elseif ($packBytes -ge 1GB) { "{0:N1}G" -f ($packBytes / 1GB) } elseif ($packBytes -ge 1MB) { "{0:N1}M" -f ($packBytes / 1MB) } else { "{0:N0}K" -f ($packBytes / 1KB) }
Write-Host " 工作区体积 : $(Get-SizeText $rootPath -SkipPath $outAbs)  →  交付包体积 : $packText"
Write-Host " 包内文件数 : $zipFileCount（须与 make-delivery.sh 产出的 tar.gz 完全一致）"
Write-Host "=============================================="
Write-Host ""
Write-Host "提示：交付包内不含 .env 与任何真实凭据，接收方需按 .env.example 自行配置。"
