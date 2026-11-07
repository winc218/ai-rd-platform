# =============================================================================
# v1.0 端到端验收（八阶段 + 门禁反向 + 阻断放行 + 打回 + ⑫⑬ 退回重跑）
# -----------------------------------------------------------------------------
# 用法（需先起 S 档实例：java -jar <副本> --server.port=18080）：
#   powershell.exe -NoProfile -ExecutionPolicy Bypass -File docs\perf\e2e-acceptance.ps1
# 可选参数：-BaseUrl / -UploadFile
#
# 覆盖阶段 4 done-when：
#   「启动后 admin/123456 登录、八阶段跑通一条需求到 COMPLETED」，另加：
#   - ④ 门禁反向（无仓库关联确认 → 409）、补 MANUAL 关联后放行 → 200；
#   - ④ 打回（REGENERATE）→ 重生成 → 回到 ④ 待确认；
#   - 阻断放行反向（BLOCKED 需求无关联 FORCE_PASS → 409）→ 补关联 → 200；
#   - ⑫ 提测退回重跑（BACK_TO_SPEC_GEN 无关联 → 409）→ 补关联 → 200 → 回 ⑧ → 确认 → COMPLETED。
#
# 全部断言按 HTTP 码与需求状态机判定；结果写入 docs/evidence/v1.0/P4-E2E-acceptance.json。
# =============================================================================
param(
    [string]$BaseUrl = 'http://127.0.0.1:18080',
    [string]$User = 'admin',
    [string]$Pass = '123456',
    [string]$UploadFile
)

$ErrorActionPreference = 'Stop'
$Repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$WS   = Split-Path $Repo -Parent
$Perf = Join-Path $WS '.perf'
$OutDir = Join-Path $Repo 'docs\evidence\v1.0'
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
if (-not $UploadFile) { $UploadFile = Join-Path $Perf 'e2e-upload.txt' }

$steps = New-Object System.Collections.Generic.List[object]
function Add-Step([string]$name, [string]$expect, [string]$actual, [bool]$ok, [string]$detail) {
    $steps.Add([pscustomobject]@{ step = $name; expect = $expect; actual = $actual; pass = $ok; detail = $detail })
    $flag = if ($ok) { 'PASS' } else { 'FAIL' }
    Write-Host ("[{0}] {1}: 期望 {2} / 实际 {3}" -f $flag, $name, $expect, $actual)
}

# ---------- 登录 ----------
$login = Invoke-RestMethod -Uri "$BaseUrl/api/v1/auth/login" -Method Post `
    -ContentType 'application/json' -Body (@{ username = $User; password = $Pass } | ConvertTo-Json)
$token = $login.data.token
if (-not $token) { throw '登录失败' }
$H = @{ Authorization = "Bearer $token" }
Add-Step 'admin 登录' '200 + token' '200 + token' ($null -ne $token) "user=$User"

# ---------- 通用请求：用 curl 拿真实 HTTP 码 ----------
$tmp = Join-Path $Perf '.e2e-resp.json'
function Call([string]$method, [string]$path, [string]$json) {
    # 中文 body 经 Windows 命令行传参会按 GBK 落字节，服务端按 UTF-8 解析直接 500；
    # 统一写成 UTF-8 文件再 -d @file，避免编码问题。
    $args = @('-s', '-o', $tmp, '-w', '%{http_code}', '-X', $method,
        '-H', "Authorization: Bearer $token", '-H', 'Content-Type: application/json; charset=utf-8')
    if ($json) {
        $bf = Join-Path $Perf '.e2e-body.json'
        [System.IO.File]::WriteAllText($bf, $json, (New-Object System.Text.UTF8Encoding($false)))
        $args += @('-d', "@$bf")
    }
    $args += "$BaseUrl$path"
    $code = & curl.exe @args
    $body = if (Test-Path $tmp) { Get-Content $tmp -Raw -Encoding UTF8 } else { '' }
    return [pscustomobject]@{ code = [int]$code; body = $body }
}
function GetJson([string]$path) {
    return Invoke-RestMethod -Uri "$BaseUrl$path" -Headers $H -TimeoutSec 120
}
function ReqStatus([long]$id) {
    $list = (GetJson '/api/v1/requirements').data
    return ($list | Where-Object { $_.id -eq $id }).status
}
function WaitStatus([long]$id, [string]$expect, [int]$timeoutSec = 120) {
    $deadline = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $deadline) {
        $s = ReqStatus $id
        if ($s -eq $expect) { return $s }
        Start-Sleep -Milliseconds 800
    }
    return (ReqStatus $id)
}

# ---------- 基础数据 ----------
$plans = (GetJson '/api/v1/plans').data
$planId = $plans[0].id
$repos = (GetJson '/api/v1/repos/options').data
$repoId = $repos[0].id
$linkBody = (@{ repoId = $repoId; reason = '验收补齐' } | ConvertTo-Json -Compress)
Add-Step '取需求计划/仓库' 'planId + repoId' "planId=$planId, repoId=$repoId" ($null -ne $planId -and $null -ne $repoId) "plans=$($plans.Count), repos=$($repos.Count)"

# ---------- 1. 上传需求 → ① 待评审 ----------
$title = '端到端验收-' + (Get-Date).ToString('HHmmss')
$up = & curl.exe -s -X POST '-H' "Authorization: Bearer $token" -F "planId=$planId" -F "title=$title" -F "file=@$UploadFile" "$BaseUrl/api/v1/requirements"
$upObj = $up | ConvertFrom-Json
$reqId = $upObj.data.id
Add-Step '上传需求' '200 + 新需求 id' "code=$($upObj.data.code), id=$reqId" ($null -ne $reqId) "title=$title"

$st = WaitStatus $reqId 'PENDING_REVIEW' 60
Add-Step '① 需求待评审' 'PENDING_REVIEW' $st ($st -eq 'PENDING_REVIEW') ''

# ---------- 2. ① 确认 → ② 自动需规 → ③ 需规待评审 ----------
$r = Call 'POST' "/api/v1/requirements/$reqId/stages/REQ_REVIEW/confirm" '{"comment":"验收：需求评审通过"}'
Add-Step '① 确认放行' '200' "$($r.code)" ($r.code -eq 200) $r.body
$st = WaitStatus $reqId 'SPEC_PENDING_REVIEW' 120
Add-Step '② 自动生成需规 → ③' 'SPEC_PENDING_REVIEW' $st ($st -eq 'SPEC_PENDING_REVIEW') ''

# ---------- 3. ③ 确认 → ④ 特性故事待确认 ----------
$r = Call 'POST' "/api/v1/requirements/$reqId/stages/SPEC_REVIEW/confirm" '{"comment":"验收：需规评审通过"}'
Add-Step '③ 确认需规' '200' "$($r.code)" ($r.code -eq 200) $r.body
$st = WaitStatus $reqId 'FEATURE_STORY_PENDING_CONFIRM' 180
Add-Step '④ 特性故事待确认' 'FEATURE_STORY_PENDING_CONFIRM' $st ($st -eq 'FEATURE_STORY_PENDING_CONFIRM') ''

# ---------- 4. ④ 门禁反向：无仓库关联确认 → 409 ----------
$r = Call 'POST' "/api/v1/requirements/$reqId/stages/FEATURE_STORY/confirm" '{"comment":"验收：门禁反向"}'
$gateOk = ($r.code -eq 409 -and $r.body -match '仓库与交付设定')
Add-Step '④ 门禁反向（无关联）' '409 + 文案指引' "$($r.code)" $gateOk $r.body
$st = ReqStatus $reqId
Add-Step '④ 门禁拒绝后状态不变' 'FEATURE_STORY_PENDING_CONFIRM' $st ($st -eq 'FEATURE_STORY_PENDING_CONFIRM') ''

# ---------- 5. 补 MANUAL 关联 → ④ 打回（REGENERATE） ----------
$r = Call 'POST' "/api/v1/requirements/$reqId/repo-links" $linkBody
Add-Step '补 MANUAL 仓库关联' '200' "$($r.code)" ($r.code -eq 200) $r.body

$r = Call 'POST' "/api/v1/requirements/$reqId/stages/FEATURE_STORY/reject" '{"reason":"验收：打回重新生成","rejectTarget":"REGENERATE"}'
$taskId = $null
try { $taskId = ($r.body | ConvertFrom-Json).data.generationTaskId } catch { }
Add-Step '④ 打回 REGENERATE' '200 + generationTaskId' "$($r.code)" ($r.code -eq 200 -and $null -ne $taskId) "taskId=$taskId"
$st = WaitStatus $reqId 'FEATURE_STORY_PENDING_CONFIRM' 240
Add-Step '④ 重生成完成回到待确认' 'FEATURE_STORY_PENDING_CONFIRM' $st ($st -eq 'FEATURE_STORY_PENDING_CONFIRM') ''

# ---------- 6. ④ 确认（有仓库）→ ⑤⑥⑦ 自闭环 → ⑧ 待确认 ----------
$r = Call 'POST' "/api/v1/requirements/$reqId/stages/FEATURE_STORY/confirm" '{"comment":"验收：特性故事确认"}'
Add-Step '④ 确认放行（有仓库）' '200' "$($r.code)" ($r.code -eq 200) $r.body
$st = WaitStatus $reqId 'REPORT_PENDING_CONFIRM' 300
Add-Step '⑤⑥⑦ 自闭环 → ⑧' 'REPORT_PENDING_CONFIRM' $st ($st -eq 'REPORT_PENDING_CONFIRM') ''

# ---------- 7. ⑧ 确认 → COMPLETED ----------
$r = Call 'POST' "/api/v1/requirements/$reqId/stages/TEST_REPORT/confirm" '{"comment":"验收：报告确认"}'
Add-Step '⑧ 确认报告' '200' "$($r.code)" ($r.code -eq 200) $r.body
$st = WaitStatus $reqId 'COMPLETED' 120
Add-Step '八阶段跑通 → COMPLETED' 'COMPLETED' $st ($st -eq 'COMPLETED') "reqId=$reqId"

# ---------- 8. 阻断放行反向（种子 R5：BLOCKED 且无关联） ----------
$reqs = (GetJson '/api/v1/requirements').data
$blocked = $reqs | Where-Object { $_.code -eq 'REQ-PLAN2026002-002' } | Select-Object -First 1
if ($blocked) {
    $r = Call 'POST' "/api/v1/requirements/$($blocked.id)/block/FORCE_PASS" '{"reason":"验收：无关联放行"}'
    Add-Step '阻断放行反向（无关联）' '409' "$($r.code)" ($r.code -eq 409) $r.body
    $r = Call 'POST' "/api/v1/requirements/$($blocked.id)/repo-links" $linkBody
    Add-Step '阻断需求补仓库关联' '200' "$($r.code)" ($r.code -eq 200) $r.body
    $r = Call 'POST' "/api/v1/requirements/$($blocked.id)/block/FORCE_PASS" '{"reason":"验收：补齐后放行"}'
    Add-Step '阻断放行（补齐后）' '200' "$($r.code)" ($r.code -eq 200) $r.body
} else {
    Add-Step '阻断放行反向' '种子里找到 BLOCKED 需求' '未找到 REQ-PLAN2026002-002' $false ''
}

# ---------- 9. ⑫ 提测退回重跑（种子 R7：COMPLETED 且无关联） ----------
$r7 = $reqs | Where-Object { $_.code -eq 'REQ-PLAN2026001-005' } | Select-Object -First 1
if ($r7) {
    $feat = (GetJson "/api/v1/requirements/$($r7.id)/features").data | Select-Object -First 1
    $r = Call 'POST' "/api/v1/features/$($feat.id)/submit-test" '{}'
    Add-Step '⑫ 特性提测' '200' "$($r.code)" ($r.code -eq 200) $r.body
    $r = Call 'POST' "/api/v1/features/$($feat.id)/submit-test/reject" '{"reason":"验收：退回开发重跑","rejectTo":"BACK_TO_SPEC_GEN"}'
    Add-Step '⑫ 退回重跑反向（无关联）' '409' "$($r.code)" ($r.code -eq 409) $r.body
    $r = Call 'POST' "/api/v1/requirements/$($r7.id)/repo-links" $linkBody
    Add-Step '⑫ 需求补仓库关联' '200' "$($r.code)" ($r.code -eq 200) $r.body
    $r = Call 'POST' "/api/v1/features/$($feat.id)/submit-test/reject" '{"reason":"验收：补齐后重试退回","rejectTo":"BACK_TO_SPEC_GEN"}'
    Add-Step '⑫ 退回重跑（补齐后）' '200 + generationTaskId' "$($r.code)" ($r.code -eq 200) $r.body
    $st = WaitStatus $r7.id 'REPORT_PENDING_CONFIRM' 300
    Add-Step '⑫ 重跑回到 ⑧ 待确认' 'REPORT_PENDING_CONFIRM' $st ($st -eq 'REPORT_PENDING_CONFIRM') ''
} else {
    Add-Step '⑫ 退回重跑' '种子里找到 COMPLETED 需求' '未找到 REQ-PLAN2026001-005' $false ''
}

# ---------- 汇总 ----------
$failed = @($steps | Where-Object { -not $_.pass })
$result = [ordered]@{
    meta = [ordered]@{
        generatedAt = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
        baseUrl     = $BaseUrl
        operator    = $User
        requirement = $title
    }
    summary = [ordered]@{ total = $steps.Count; passed = $steps.Count - $failed.Count; failed = $failed.Count }
    steps   = $steps
}
$out = Join-Path $OutDir 'P4-E2E-acceptance.json'
[System.IO.File]::WriteAllText($out, ($result | ConvertTo-Json -Depth 6), (New-Object System.Text.UTF8Encoding($false)))
Write-Host ''
$steps | Format-Table -AutoSize
Write-Host "端到端结果：$($steps.Count - $failed.Count)/$($steps.Count) 通过；证据 $out"
if ($failed.Count -gt 0) { exit 1 }
