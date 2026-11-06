# ==============================================================================
# 一键同步（Windows PowerShell）：提交 + 推送 + 一致性校验
# ------------------------------------------------------------------------------
# 用途：项目约定「每次代码更新后必须同步到 GitHub」。本脚本把提交、推送、
#       校验收成一条命令，避免改完忘记推。与 Linux/macOS 的 sync.sh 行为一致。
# 用法：.\sync.ps1 "说明这次改了什么"
#       .\sync.ps1            # 无改动时可直接跑，仅推送已有的本地提交
# 退出码：0=已同步或无需同步；1=缺提交说明；2=远程领先需先拉取；3=推送失败
# ==============================================================================
[CmdletBinding()]
param(
    [Parameter(Position = 0)]
    [string]$Message = ''
)

$ErrorActionPreference = 'Continue'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Root

$Branch = 'main'

function Write-Ok   { param($m) Write-Host "  [OK]   $m" -ForegroundColor Green }
function Write-Info { param($m) Write-Host "  [INFO] $m" -ForegroundColor Gray }
function Write-Fail { param($m) Write-Host "  [FAIL] $m" -ForegroundColor Red }

# ------------------------------------------------------------------ 0. 身份
# 未配置身份时兜底（仓库级配置，不影响全局）
$null = git config --get user.name
if ($LASTEXITCODE -ne 0) {
    $null = git config user.name 'winc218'
    $null = git config user.email 'winc218@users.noreply.github.com'
}

# ------------------------------------------------------------------ 1. 提交
$dirty = @(git status --porcelain)
if ($dirty.Count -gt 0) {
    if ([string]::IsNullOrWhiteSpace($Message)) {
        Write-Fail '有未提交的改动，必须提供提交说明'
        Write-Host '         用法：.\sync.ps1 "说明这次改了什么"' -ForegroundColor DarkGray
        Write-Host '         当前改动：' -ForegroundColor DarkGray
        $dirty | Select-Object -First 20 | ForEach-Object { Write-Host "         $_" -ForegroundColor DarkGray }
        exit 1
    }
    Write-Info '待提交改动：'
    $dirty | Select-Object -First 20 | ForEach-Object { Write-Host "         $_" -ForegroundColor DarkGray }
    $null = git add -A
    if ($LASTEXITCODE -ne 0) { Write-Fail 'git add 失败'; exit 3 }
    $null = git commit -q -m $Message
    if ($LASTEXITCODE -ne 0) { Write-Fail '提交失败'; exit 3 }
    Write-Ok ("已提交 " + (git log --oneline -1))
}
else {
    Write-Ok '工作区无未提交改动'
}

# ------------------------------------------- 2. 推送前确认远程没有领先
$null = git fetch -q origin $Branch 2>$null
$behind = 0
$rawBehind = git rev-list --count "HEAD..origin/$Branch" 2>$null
if ($rawBehind) { $behind = [int]($rawBehind -join '') }
if ($behind -gt 0) {
    Write-Fail "远程有 $behind 个本地没有的提交，直接推会失败或造成分叉"
    Write-Host "         请先执行：git pull --rebase origin $Branch" -ForegroundColor DarkGray
    exit 2
}

$ahead = 0
$rawAhead = git rev-list --count "origin/$Branch..HEAD" 2>$null
if ($rawAhead) { $ahead = [int]($rawAhead -join '') }
if ($ahead -eq 0) {
    Write-Ok '已与远程一致，无需推送'
    exit 0
}

# ------------------------------------------------------------------ 3. 推送
Write-Info "推送 $ahead 个提交到 origin/$Branch ..."
$null = git push -q origin $Branch 2>$null
if ($LASTEXITCODE -ne 0) {
    Write-Fail '推送失败（检查 SSH 认证：ssh -T git@github.com）'
    exit 3
}

# -------------------------------------------------------------- 4. 结果校验
$localSha = (git rev-parse HEAD).Trim()
$remoteSha = (git rev-parse "origin/$Branch").Trim()
if ($localSha -eq $remoteSha) {
    Write-Ok ("同步完成 " + $localSha.Substring(0, 7))
}
else {
    Write-Fail "本地与 origin/$Branch 的 SHA 不一致，请人工核对"
    exit 3
}
