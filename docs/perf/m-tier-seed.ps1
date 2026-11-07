# =============================================================================
# M 档压测数据播种（200 需求 / 800 特性 / 4000 故事 / 5 万审计）
# -----------------------------------------------------------------------------
# 用途：阶段 3「M 档压测较基线明显改善」的原始数据准备。基线口径见 docs/PROGRESS.md
#      第五节：M 半年 = 200 需求 / 4000 故事 / 5 万审计，审计日志页单次 13.5 MB、
#      并发 10 时 P95 1.8s 并出现 500。
#
# 前置：应用已用 **file 型 H2 + AUTO_SERVER=TRUE** 起过一次（Flyway 建表 + 演示播种），
#      且保持运行（本脚本用另一个进程连同一库写入，不重启应用）。
#
# 用法（PowerShell，工作区根目录）：
#   pwsh -File ai-rd-platform\docs\perf\m-tier-seed.ps1
# 可选参数：-ReqCount / -FeaturePerReq / -StoryPerFeature / -AuditRows
#
# 幂等性：按固定 ID 段写入；重复执行会主键冲突（预期）。重跑前删掉
#       .perf\db\aird.mv.db 让应用重建库即可。
# =============================================================================
param(
    [int]$ReqCount = 190,          # 演示数据已有 10 条需求，补 190 条 = 200
    [int]$FeaturePerReq = 4,       # 190 × 4 = 760 特性（+演示 15 ≈ 775）
    [int]$StoryPerFeature = 5,     # 760 × 5 = 3800 故事（+演示 35 ≈ 3835）
    [int]$AuditRows = 50000        # 审计 5 万行
)

$ErrorActionPreference = 'Stop'
$Repo   = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$WS     = Split-Path $Repo -Parent
$H2Jar  = Join-Path $WS '.m2\repository\com\h2database\h2\2.2.224\h2-2.2.224.jar'
$Perf   = Join-Path $WS '.perf'
$SqlFile = Join-Path $Perf 'seed-m.sql'
$DbUrl  = 'jdbc:h2:file:' + ((Join-Path $Perf 'db\aird') -replace '\\', '/') +
          ';MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE'

if (-not (Test-Path $H2Jar)) { throw "找不到 H2 jar：$H2Jar" }
New-Item -ItemType Directory -Force -Path $Perf | Out-Null

$now = Get-Date
$sb  = [System.Text.StringBuilder]::new()
$reqIds = New-Object System.Collections.Generic.List[long]

# ---------- 需求（status=COMPLETED，archived=false：吃满 requirements 列表与 selectable-tree 候选） ----------
$rows = New-Object System.Collections.Generic.List[string]
for ($i = 1; $i -le $ReqCount; $i++) {
    $id = 900000000000000 + $i
    [void]$reqIds.Add($id)
    # 建单时间摊在 180 天里，模拟「半年」存量
    $t = $now.AddDays(-($i % 180)).ToString('yyyy-MM-dd HH:mm:ss')
    $rows.Add("($id,'REQ-PERF-$('{0:D3}' -f $i)','性能压测需求 $i（M 档播种·已完成）','COMPLETED',NULL,FALSE,'$t','$t')")
}
$head = 'INSERT INTO requirement (id,code,title,status,plan_id,archived,created_at,updated_at) VALUES '
for ($i = 0; $i -lt $rows.Count; $i += 200) {
    $take = [Math]::Min(200, $rows.Count - $i)
    [void]$sb.AppendLine($head + (($rows.GetRange($i, $take) -join "`n,") ) + ';')
}

# ---------- 特性（每个需求 4 个） ----------
$featIds = New-Object System.Collections.Generic.List[long]
$rows = New-Object System.Collections.Generic.List[string]
for ($i = 1; $i -le $ReqCount; $i++) {
    $reqId = 900000000000000 + $i
    for ($j = 1; $j -le $FeaturePerReq; $j++) {
        $fid = 910000000000000 + ($i * 100) + $j
        [void]$featIds.Add($fid)
        $t = $now.AddDays(-($i % 180)).ToString('yyyy-MM-dd HH:mm:ss')
        $rows.Add("($fid,'F-REQ-PERF-$('{0:D3}' -f $i)-$j',$reqId,'特性 $i-$j（压测）','压测播种特性',NULL,'AI_GENERATED','$t','$t')")
    }
}
$head = 'INSERT INTO feature (id,code,requirement_id,name,description,leader,source,created_at,updated_at) VALUES '
for ($i = 0; $i -lt $rows.Count; $i += 200) {
    $take = [Math]::Min(200, $rows.Count - $i)
    [void]$sb.AppendLine($head + (($rows.GetRange($i, $take) -join "`n,") ) + ';')
}

# ---------- 用户故事（每个特性 5 个） ----------
$storyRows = New-Object System.Collections.Generic.List[string]
for ($i = 1; $i -le $ReqCount; $i++) {
    $reqId = 900000000000000 + $i
    for ($j = 1; $j -le $FeaturePerReq; $j++) {
        $fid = 910000000000000 + ($i * 100) + $j
        for ($k = 1; $k -le $StoryPerFeature; $k++) {
            $sid = 920000000000000 + ($i * 10000) + ($j * 100) + $k
            $t = $now.AddDays(-($i % 180)).ToString('yyyy-MM-dd HH:mm:ss')
            $storyRows.Add("($sid,'US-REQ-PERF-$('{0:D3}' -f $i)-$j-$k',$reqId,$fid,'故事 $i-$j-$k（压测）','压测播种故事',3,'AI_GENERATED','$t','$t')")
        }
    }
}
$head = 'INSERT INTO user_story (id,code,requirement_id,feature_id,title,description,priority,source,created_at,updated_at) VALUES '
for ($i = 0; $i -lt $storyRows.Count; $i += 250) {
    $take = [Math]::Min(250, $storyRows.Count - $i)
    [void]$sb.AppendLine($head + (($storyRows.GetRange($i, $take) -join "`n,") ) + ';')
}

# ---------- 审计日志（5 万行，按 created_at 覆盖约半年，含按需求过滤样本） ----------
$actions = @('PERF_SEED_LOAD', 'STAGE_APPROVE', 'GENERATION_RETRY')
$rows = New-Object System.Collections.Generic.List[string]
for ($i = 0; $i -lt $AuditRows; $i++) {
    $id = 930000000000000 + $i
    # 每 13 行留一条全局（requirement_id=NULL），其余轮转到压测需求上
    $req = if ($i % 13 -eq 0) { 'NULL' } else { [string]$reqIds[$i % $reqIds.Count] }
    $act = $actions[$i % $actions.Count]
    $stage = if ($i % 10 -eq 0) { "'COMPLETED'" } else { 'NULL' }
    $t = $now.AddMinutes(-($i * 5)).ToString('yyyy-MM-dd HH:mm:ss')
    $rows.Add("($id,$req,NULL,'perf-seed','$act',$stage,$stage,'{""seq"":$i}','$t')")
}
$head = 'INSERT INTO audit_log (id,requirement_id,actor_id,actor_name,action,stage_from,stage_to,detail_json,created_at) VALUES '
for ($i = 0; $i -lt $rows.Count; $i += 500) {
    $take = [Math]::Min(500, $rows.Count - $i)
    [void]$sb.AppendLine($head + (($rows.GetRange($i, $take) -join "`n,") ) + ';')
}

# ---------- 落盘 + 灌库 ----------
[System.IO.File]::WriteAllText($SqlFile, $sb.ToString(), (New-Object System.Text.UTF8Encoding($false)))
$stmts = ([regex]::Matches($sb.ToString(), ';')).Count
$sizeMB = [Math]::Round((Get-Item $SqlFile).Length / 1MB, 2)
Write-Host "生成 $SqlFile（$stmts 条语句 / $sizeMB MB），开始灌库…"

& java -cp $H2Jar org.h2.tools.RunScript -url $DbUrl -user sa -script $SqlFile
if ($LASTEXITCODE -ne 0) { throw "RunScript 失败，退出码 $LASTEXITCODE" }

Write-Host '灌库完成：'
foreach ($q in @(
    'SELECT COUNT(*) AS C FROM requirement',
    'SELECT COUNT(*) AS C FROM feature',
    'SELECT COUNT(*) AS C FROM user_story',
    'SELECT COUNT(*) AS C FROM audit_log')) {
    & java -cp $H2Jar org.h2.tools.Shell -url $DbUrl -user sa -sql $q
}
