# =============================================================================
# M 档并发压测（基线对照 + 混合接口）
# -----------------------------------------------------------------------------
# 用途：阶段 3 done-when「M 档压测较基线明显改善且有原始数据」。
# 基线（docs/PROGRESS.md 第五节，M 半年：200 需求 / 4000 故事 / 5 万审计）：
#   审计日志页单次 13.5 MB、并发 10 时 P95 1.8s 并出现 500。
#
# 前置：应用已用 file 型 H2 起在 -BaseUrl，且 docs/perf/m-tier-seed.ps1 已灌 M 档数据。
#
# 用法（本机 execution policy 限制，需 powershell.exe -ExecutionPolicy Bypass）：
#   powershell.exe -NoProfile -ExecutionPolicy Bypass -File docs\perf\m-tier-loadtest.ps1
# 可选参数：-BaseUrl / -Concurrency / -AuditRounds / -MixedRounds / -OutJson
#
# 说明：并发用「N 个独立 PowerShell 进程」实现（PS 5.1 无 ForEach-Object -Parallel），
#       每个工作进程内串行发请求，进程启动耗时不计入请求时延。
# =============================================================================
param(
    [string]$BaseUrl = 'http://127.0.0.1:18090',
    [string]$User = 'admin',
    [string]$Pass = '123456',
    [int]$Concurrency = 10,
    [int]$AuditRounds = 20,          # 场景 A：10 并发 × 20 = 200 请求，全打审计首页
    [int]$MixedRounds = 5,           # 场景 B：10 并发 × 5 轮 × 6 接口 = 300 请求
    [int]$Warmup = 5,
    [long]$PerfRequirementId = 900000000000001,
    [long]$ReleasePlanId = 368489452990464,
    [string]$Label = 'M',            # 档位名（S/M/L），用于证据文件与报告
    [string]$OutSuffix = '-M',       # 证据文件名后缀，避免三档互相覆盖
    [string]$DataTier = 'M: 200 需求 / 775 特性 / 4000 故事 / 50000 审计',
    [switch]$AuditOnly               # 只跑场景 A（审计首页），用于隔离 L 档长尾
)

$ErrorActionPreference = 'Stop'
$Repo    = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$OutDir  = Join-Path $Repo 'docs\evidence\v1.0'
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$OutJson = Join-Path $OutDir ("P4-tier-loadtest" + $OutSuffix + ".json")

$hdr = @{ Authorization = '' }

# ---------- 登录 ----------
$login = Invoke-RestMethod -Uri "$BaseUrl/api/v1/auth/login" -Method Post `
    -ContentType 'application/json' -Body (@{ username = $User; password = $Pass } | ConvertTo-Json)
$token = $login.data.token
if (-not $token) { throw '登录失败：未拿到 token' }
Write-Host "登录成功（$User），开始 $Label 档压测：并发 $Concurrency"

$auditTarget = @(@{ name = 'audit_page1'; url = '/api/v1/audit-logs?page=1&size=20' })
$mixedTargets = @(
    @{ name = 'audit_page1';    url = '/api/v1/audit-logs?page=1&size=20' },
    @{ name = 'audit_filter';   url = "/api/v1/audit-logs?requirementId=$PerfRequirementId&page=1&size=20" },
    @{ name = 'requirements';   url = '/api/v1/requirements' },
    @{ name = 'todos';          url = '/api/v1/todos' },
    @{ name = 'submit_tests';   url = '/api/v1/submit-tests' },
    @{ name = 'selectable_tree'; url = "/api/v1/release-plans/$ReleasePlanId/selectable-tree" }
)

# ---------- 工作进程脚本块（独立进程内串行，父进程统计） ----------
$worker = {
    param($Base, $Token, $Targets, $Rounds)
    $out = New-Object System.Collections.Generic.List[object]
    $auth = @{ Authorization = "Bearer $Token" }
    foreach ($r in 1..$Rounds) {
        foreach ($t in $Targets) {
            $sw = [System.Diagnostics.Stopwatch]::StartNew()
            $status = 0; $bytes = 0
            try {
                $resp = Invoke-WebRequest -Uri ($Base + $t.url) -Headers $auth -UseBasicParsing -TimeoutSec 120
                $status = [int]$resp.StatusCode
                $bytes = $resp.RawContentLength
                if ($bytes -le 0) { $bytes = [System.Text.Encoding]::UTF8.GetByteCount([string]$resp.Content) }
            } catch {
                try { $status = [int]$_.Exception.Response.StatusCode } catch { $status = 0 }
                if ($_.Exception.Response -and $_.Exception.Response.ContentLength) { $bytes = [long]$_.Exception.Response.ContentLength }
            }
            $sw.Stop()
            $out.Add([pscustomobject]@{ name = $t.name; ms = [Math]::Round($sw.Elapsed.TotalMilliseconds, 1); status = $status; bytes = $bytes })
        }
    }
    , $out
}

function Invoke-Scenario {
    param([string]$Scenario, [object[]]$Targets, [int]$Rounds)
    $jobs = 1..$Concurrency | ForEach-Object {
        Start-Job -ScriptBlock $worker -ArgumentList $BaseUrl, $token, $Targets, $Rounds
    }
    $jobs | Wait-Job | Out-Null
    $rows = New-Object System.Collections.Generic.List[object]
    foreach ($j in $jobs) {
        $res = Receive-Job -Job $j -ErrorAction SilentlyContinue
        if ($res) { foreach ($x in $res) { $rows.Add($x) } }
    }
    $jobs | Remove-Job -Force
    foreach ($x in $rows) { $x | Add-Member -NotePropertyName scenario -NotePropertyValue $Scenario -Force }
    return , $rows
}

function Get-Stat {
    param([object[]]$Items, [string]$Name)
    if (-not $Items -or $Items.Count -eq 0) { return [pscustomobject]@{ name = $Name; count = 0 } }
    $ms = @($Items | ForEach-Object { [double]$_.ms } | Sort-Object)
    $bytes = @($Items | ForEach-Object { [long]$_.bytes })
    $err = @($Items | Where-Object { $_.status -ne 200 }).Count
    function P([double]$q) {
        if ($ms.Count -eq 0) { return 0 }
        $idx = [Math]::Min($ms.Count - 1, [Math]::Max(0, [Math]::Ceiling($q * $ms.Count) - 1))
        return [Math]::Round($ms[$idx], 1)
    }
    [pscustomobject]@{
        name   = $Name
        count  = $ms.Count
        errors = $err
        min    = [Math]::Round($ms[0], 1)
        p50    = (P 0.50)
        p95    = (P 0.95)
        p99    = (P 0.99)
        max    = [Math]::Round($ms[$ms.Count - 1], 1)
        avgKB  = [Math]::Round((($bytes | Measure-Object -Average).Average / 1KB), 1)
        maxKB  = [Math]::Round((($bytes | Measure-Object -Maximum).Maximum / 1KB), 1)
    }
}

# ---------- 预热（不计入统计） ----------
$auth = @{ Authorization = "Bearer $token" }
foreach ($i in 1..$Warmup) {
    Invoke-WebRequest -Uri "$BaseUrl/api/v1/audit-logs?page=1&size=20" -Headers $auth -UseBasicParsing | Out-Null
}
Write-Host "预热 $Warmup 次完成"

$app = Get-Process -Name java -ErrorAction SilentlyContinue | Sort-Object WorkingSet64 -Descending | Select-Object -First 1
$memBeforeMB = if ($app) { [Math]::Round($app.WorkingSet64 / 1MB) } else { 0 }

# ---------- 场景 A：审计首页 10 并发（基线对照） ----------
$t0 = Get-Date
$auditRows = Invoke-Scenario -Scenario 'A_audit_10c' -Targets $auditTarget -Rounds $AuditRounds
$auditSec = [Math]::Round(((Get-Date) - $t0).TotalSeconds, 1)
Write-Host "场景A 完成：$($auditRows.Count) 请求 / ${auditSec}s"

# ---------- 场景 B：混合接口 10 并发（防回潮：处方 2/3/4 一起打；-AuditOnly 时跳过） ----------
$mixedRows = @()
$mixedSec = 0
if (-not $AuditOnly) {
    $t0 = Get-Date
    $mixedRows = Invoke-Scenario -Scenario 'B_mixed_10c' -Targets $mixedTargets -Rounds $MixedRounds
    $mixedSec = [Math]::Round(((Get-Date) - $t0).TotalSeconds, 1)
    Write-Host "场景B 完成：$($mixedRows.Count) 请求 / ${mixedSec}s"
}

$all = New-Object System.Collections.Generic.List[object]
foreach ($x in $auditRows) { $all.Add($x) }
foreach ($x in $mixedRows) { $all.Add($x) }

# 先落原始明细（每请求一行），再算统计：任何统计失误都不至于丢数据
$rawJsonl = Join-Path $OutDir ("P4-tier-raw" + $OutSuffix + ".jsonl")
$lines = New-Object System.Collections.Generic.List[string]
foreach ($x in $all) {
    $lines.Add(([pscustomobject]@{ scenario = $x.scenario; name = $x.name; ms = $x.ms; status = $x.status; bytes = $x.bytes } | ConvertTo-Json -Compress))
}
[System.IO.File]::WriteAllLines($rawJsonl, $lines, (New-Object System.Text.UTF8Encoding($false)))

$nameList = New-Object System.Collections.Generic.List[string]
foreach ($x in $all) { if (-not $nameList.Contains([string]$x.name)) { $nameList.Add([string]$x.name) } }
$nameList.Add('ALL')

$statRows = New-Object System.Collections.Generic.List[object]
foreach ($n in $nameList) {
    $lat = New-Object System.Collections.Generic.List[double]
    $sizes = New-Object System.Collections.Generic.List[long]
    $err = 0
    foreach ($x in $all) {
        if ($n -ne 'ALL' -and [string]$x.name -ne $n) { continue }
        $lat.Add([double]$x.ms)
        $sizes.Add([long]$x.bytes)
        if ([int]$x.status -ne 200) { $err = $err + 1 }
    }
    $arr = $lat.ToArray()
    [Array]::Sort($arr)
    $cnt = $arr.Length
    if ($cnt -eq 0) { continue }
    $i50 = [Math]::Max(0, [Math]::Min($cnt - 1, [int][Math]::Ceiling(0.50 * $cnt) - 1))
    $i95 = [Math]::Max(0, [Math]::Min($cnt - 1, [int][Math]::Ceiling(0.95 * $cnt) - 1))
    $i99 = [Math]::Max(0, [Math]::Min($cnt - 1, [int][Math]::Ceiling(0.99 * $cnt) - 1))
    $sumB = 0L; $maxB = 0L
    foreach ($b in $sizes) { $sumB = $sumB + $b; if ($b -gt $maxB) { $maxB = $b } }
    $statRows.Add([pscustomobject]@{
        name  = $n
        count = $cnt
        errors = $err
        min   = [Math]::Round($arr[0], 1)
        p50   = [Math]::Round($arr[$i50], 1)
        p95   = [Math]::Round($arr[$i95], 1)
        p99   = [Math]::Round($arr[$i99], 1)
        max   = [Math]::Round($arr[$cnt - 1], 1)
        avgKB = [Math]::Round(($sumB / $cnt) / 1024.0, 1)
        maxKB = [Math]::Round($maxB / 1024.0, 1)
    })
}

$app = Get-Process -Name java -ErrorAction SilentlyContinue | Sort-Object WorkingSet64 -Descending | Select-Object -First 1
$memAfterMB = if ($app) { [Math]::Round($app.WorkingSet64 / 1MB) } else { 0 }

$result = [ordered]@{
    meta = [ordered]@{
        generatedAt  = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
        baseUrl      = $BaseUrl
        dataTier     = $DataTier
        concurrency  = $Concurrency
        auditRounds  = $AuditRounds
        mixedRounds  = $MixedRounds
        baseline     = '审计日志页单次 13.5 MB、并发 10 时 P95 1.8s 并出现 500（PROGRESS 第五节）'
        appHeap      = 'default（未调堆参数）'
        workingSetMB = @{ before = $memBeforeMB; after = $memAfterMB }
        scenarioAsec = $auditSec
        scenarioBsec = $mixedSec
        rawFile      = $rawJsonl
    }
    endpoints = $statRows
}

$json = $result | ConvertTo-Json -Depth 6
[System.IO.File]::WriteAllText($OutJson, $json, (New-Object System.Text.UTF8Encoding($false)))
Write-Host ''
$statRows | Format-Table -AutoSize
Write-Host "汇总：$OutJson"
Write-Host "原始明细：$rawJsonl（$($all.Count) 条，每行 scenario/name/ms/status/bytes）"
