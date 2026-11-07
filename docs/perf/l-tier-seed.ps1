# =============================================================================
# L 档压测数据播种（1000 需求 / 2 万故事 / 30 万审计）
# -----------------------------------------------------------------------------
# 用途：阶段 4「三档压测」的 L 档（原 OOM 档位）。基线见 docs/PROGRESS.md 第五节：
#       L 三年 = 1000 需求 / 2 万故事 / 30 万审计；审计接口单次 81.5 MB，
#       并发 10 时 OOM（36.7% 请求 500）或 152s 超时。
#
# 做法：把已灌好的 M 档库（.perf/db/aird）**复制**到 L 库（.perf/db/l/aird），
#       再增量插入 800 需求 / 3200 特性 / 16000 故事 / 250000 审计 —— 避免重新播种演示数据，
#       也避免与应用启动竞争（复制必须在应用未占用 M 库时进行）。
#
# 用法（本机 execution policy 限制）：
#   powershell.exe -NoProfile -ExecutionPolicy Bypass -File docs\perf\l-tier-seed.ps1
# =============================================================================
param(
    [int]$ReqCount = 800,          # M 档 200 需求 → 1000
    [int]$FeaturePerReq = 4,       # 800 × 4 = 3200 特性
    [int]$StoryPerFeature = 5,     # 3200 × 5 = 16000 故事
    [int]$AuditRows = 250000       # M 档 5 万 → 30 万
)

$ErrorActionPreference = 'Stop'
$Repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$WS   = Split-Path $Repo -Parent
$Perf = Join-Path $WS '.perf'
$H2Jar = Join-Path $WS '.m2\repository\com\h2database\h2\2.2.224\h2-2.2.224.jar'
$Mdb  = Join-Path $Perf 'db\aird.mv.db'
$LDir = Join-Path $Perf 'db\l'
$Ldb  = Join-Path $LDir 'aird.mv.db'
$SqlFile = Join-Path $Perf 'seed-l.sql'
$DbUrl = 'jdbc:h2:file:' + ((Join-Path $LDir 'aird') -replace '\\', '/') +
         ';MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE'

if (-not (Test-Path $H2Jar)) { throw "找不到 H2 jar：$H2Jar" }
if (-not (Test-Path $Mdb)) { throw "找不到 M 档库：$Mdb（先跑 m-tier-seed.ps1）" }
New-Item -ItemType Directory -Force -Path $LDir | Out-Null

# 复制 M 库 → L 库（M 库必须没有应用在跑，否则文件锁失败）
Copy-Item $Mdb $Ldb -Force
Write-Host "已复制 M 档库 → $Ldb"

$now = Get-Date
$sb  = [System.Text.StringBuilder]::new()
$reqIds = New-Object System.Collections.Generic.List[long]

# ---------- 需求 800（ID 段与 M 档 900… 隔离） ----------
$rows = New-Object System.Collections.Generic.List[string]
for ($i = 1; $i -le $ReqCount; $i++) {
    $id = 901000000000000 + $i
    [void]$reqIds.Add($id)
    $t = $now.AddDays(-($i % 365)).ToString('yyyy-MM-dd HH:mm:ss')
    $rows.Add("($id,'REQ-PERF-L-$('{0:D4}' -f $i)','性能压测 L 档需求 $i（已完成）','COMPLETED',NULL,FALSE,'$t','$t')")
}
$head = 'INSERT INTO requirement (id,code,title,status,plan_id,archived,created_at,updated_at) VALUES '
for ($i = 0; $i -lt $rows.Count; $i += 200) {
    $take = [Math]::Min(200, $rows.Count - $i)
    [void]$sb.AppendLine($head + (($rows.GetRange($i, $take) -join "`n,")) + ';')
}

# ---------- 特性 3200 ----------
$rows = New-Object System.Collections.Generic.List[string]
for ($i = 1; $i -le $ReqCount; $i++) {
    $reqId = 901000000000000 + $i
    for ($j = 1; $j -le $FeaturePerReq; $j++) {
        $fid = 911000000000000 + ($i * 100) + $j
        $t = $now.AddDays(-($i % 365)).ToString('yyyy-MM-dd HH:mm:ss')
        $rows.Add("($fid,'F-REQ-PERF-L-$('{0:D4}' -f $i)-$j',$reqId,'特性 L-$i-$j','压测播种',NULL,'AI_GENERATED','$t','$t')")
    }
}
$head = 'INSERT INTO feature (id,code,requirement_id,name,description,leader,source,created_at,updated_at) VALUES '
for ($i = 0; $i -lt $rows.Count; $i += 200) {
    $take = [Math]::Min(200, $rows.Count - $i)
    [void]$sb.AppendLine($head + (($rows.GetRange($i, $take) -join "`n,")) + ';')
}

# ---------- 故事 16000 ----------
$rows = New-Object System.Collections.Generic.List[string]
for ($i = 1; $i -le $ReqCount; $i++) {
    $reqId = 901000000000000 + $i
    for ($j = 1; $j -le $FeaturePerReq; $j++) {
        $fid = 911000000000000 + ($i * 100) + $j
        for ($k = 1; $k -le $StoryPerFeature; $k++) {
            $sid = 921000000000000 + ($i * 10000) + ($j * 100) + $k
            $t = $now.AddDays(-($i % 365)).ToString('yyyy-MM-dd HH:mm:ss')
            $rows.Add("($sid,'US-REQ-PERF-L-$('{0:D4}' -f $i)-$j-$k',$reqId,$fid,'故事 L-$i-$j-$k','压测播种',3,'AI_GENERATED','$t','$t')")
        }
    }
}
$head = 'INSERT INTO user_story (id,code,requirement_id,feature_id,title,description,priority,source,created_at,updated_at) VALUES '
for ($i = 0; $i -lt $rows.Count; $i += 250) {
    $take = [Math]::Min(250, $rows.Count - $i)
    [void]$sb.AppendLine($head + (($rows.GetRange($i, $take) -join "`n,")) + ';')
}

# ---------- 审计 250000（叠在 M 档 5 万之上 = 30 万；时间覆盖约 3 年，同秒同 id 段冲突已避开） ----------
$actions = @('PERF_SEED_L', 'STAGE_APPROVE', 'GENERATION_RETRY')
$rows = New-Object System.Collections.Generic.List[string]
for ($i = 0; $i -lt $AuditRows; $i++) {
    $id = 931000000000000 + $i
    $req = if ($i % 11 -eq 0) { 'NULL' } else { [string]$reqIds[$i % $reqIds.Count] }
    $act = $actions[$i % $actions.Count]
    # 时间从 M 档最早的 174 天前继续往前推，覆盖约 3 年
    $t = $now.AddMinutes(-(250000 + $i * 4)).ToString('yyyy-MM-dd HH:mm:ss')
    $rows.Add("($id,$req,NULL,'perf-seed','$act',NULL,NULL,'{""seq"":$i}','$t')")
}
$head = 'INSERT INTO audit_log (id,requirement_id,actor_id,actor_name,action,stage_from,stage_to,detail_json,created_at) VALUES '
for ($i = 0; $i -lt $rows.Count; $i += 500) {
    $take = [Math]::Min(500, $rows.Count - $i)
    [void]$sb.AppendLine($head + (($rows.GetRange($i, $take) -join "`n,")) + ';')
}

[System.IO.File]::WriteAllText($SqlFile, $sb.ToString(), (New-Object System.Text.UTF8Encoding($false)))
$sizeMB = [Math]::Round((Get-Item $SqlFile).Length / 1MB, 2)
Write-Host "生成 $SqlFile（$sizeMB MB），开始灌库…"

& java -cp $H2Jar org.h2.tools.RunScript -url $DbUrl -user sa -script $SqlFile
if ($LASTEXITCODE -ne 0) { throw "RunScript 失败，退出码 $LASTEXITCODE" }

Write-Host 'L 档数据就绪：'
foreach ($q in @(
    'SELECT COUNT(*) AS C FROM requirement',
    'SELECT COUNT(*) AS C FROM feature',
    'SELECT COUNT(*) AS C FROM user_story',
    'SELECT COUNT(*) AS C FROM audit_log')) {
    & java -cp $H2Jar org.h2.tools.Shell -url $DbUrl -user sa -sql $q
}
