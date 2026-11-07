# 阶段 3 · M 档压测原始数据（测试补跑）

> 生成时间：2026-11-07 14:0x · 执行人：测试
> 对应 done-when：「M 档压测较基线明显改善且有原始数据」。
> 基线口径见 [`docs/PROGRESS.md`](../../PROGRESS.md) 第五节：M 半年（200 需求 / 4000 故事 / 5 万审计）下，
> **审计日志页单次 13.5 MB、并发 10 时 P95 1.8s 并出现 500**。

## 一、环境与数据档位

| 项 | 值 |
|---|---|
| 被测 jar | `backend/target/ai-rd-platform-1.0.0.jar`，2026-11-07 13:46 构建（含 `cef5d5d`…`046cce7` 五项处方） |
| 数据库 | H2 **file** 库 `.perf/db/aird`（`AUTO_SERVER=TRUE`），非内存库，跨进程可写 |
| AI | 默认 Mock（本轮不接真实模型） |
| JVM | 默认堆，未加任何 `-Xmx`（与基线「加堆不能解决」的口径一致） |
| 端口 | 18090（压测专用实例，跑完已停，端口已释放） |
| 数据档位（实测 COUNT） | 需求 **200** / 特性 **775** / 故事 **4000** / 审计 **50000** |

播种脚本：[`docs/perf/m-tier-seed.ps1`](../../perf/m-tier-seed.ps1)。
灌库后实测输出：

```
SELECT COUNT(*) FROM requirement -> 200
SELECT COUNT(*) FROM feature     -> 775
SELECT COUNT(*) FROM user_story  -> 4000
SELECT COUNT(*) FROM audit_log   -> 50000
```

> 说明：200 需求中 10 条来自演示播种、190 条压测播种；故事按「每需求 20 条」铺满（190×4×5=3800 + 演示 35 + 补充 165 = 4000），与基线密度一致。

## 二、压测方法

脚本：[`docs/perf/m-tier-loadtest.ps1`](../../perf/m-tier-loadtest.ps1)（10 个独立进程 = 并发 10，进程内串行发请求，进程启动耗时不计入时延）。

- **场景 A（基线对照）**：10 并发 × 20 轮 × 审计首页 → **200 请求/轮**，共 2 轮。
- **场景 B（防回潮混合）**：10 并发 × 5 轮 × 6 接口（审计首页 / 审计按需求过滤 / requirements / todos / submit-tests / selectable-tree）→ **300 请求/轮**，共 2 轮。
- 预热 5 次不计入统计；每请求记录 `name / ms / status / bytes` 原始明细。

## 三、结果

### 3.1 基线对照（场景 A：审计日志首页 `?page=1&size=20`，10 并发）

| 轮次 | 请求数 | 非 200 | P50 | **P95** | P99 | Max | 响应体 |
|---|---|---|---|---|---|---|---|
| 第 1 轮 | 200 | **0** | 11.8 ms | **84.6 ms** | 126.7 ms | 1081.5 ms | 5.1 KB |
| 第 2 轮 | 200 | **0** | 8.6 ms | **59.9 ms** | 108.5 ms | 872.0 ms | 5.1 KB |
| 基线（PROGRESS 第五节） | — | **有 500** | — | **1800 ms** | — | 152 s 超时 | **13.5 MB** |

**结论**：同一档位（M）与同一并发（10）下，响应体 13.5 MB → 5.1 KB（**−99.96%**），P95 1800 ms → 60~85 ms，错误 500 → **0**。
进程 WorkingSet：压测前 602 MB → 压测后 592 MB（**无增长、无 OOM**）。

### 3.2 混合场景（场景 B，10 并发，每接口 50 请求）

| 接口 | 非 200 | P50 | P95 | 响应体 | 备注 |
|---|---|---|---|---|---|
| `audit-logs?page=1&size=20` | 0 | 9.5~13.1 ms | 127.6~143 ms | 5.1 KB | 处方 1 |
| `audit-logs?requirementId=…` | 0 | 12.3~13.5 ms | 44.8~65.4 ms | 5.7 KB | 处方 1（走 `idx_al_req_created`） |
| `requirements`（200 条） | 0 | 31~32 ms | 63.2~69 ms | 76.9 KB | 处方 3 |
| `todos` | 0 | 18.1~18.5 ms | 35.4~40.2 ms | 1.8 KB | 处方 4 |
| `submit-tests`（775 特性） | 0 | 16.1~17.0 ms | 26.7~34.2 ms | 15.8 KB | 处方 4 |
| `selectable-tree`（200 需求候选树） | 0 | 437.7~455.4 ms | 645.8~682.1 ms | **839.9 KB** | 处方 2；见遗留风险 1 |

## 四、遗留风险（本轮不改代码，交阶段 4/交付说明）

1. **`selectable-tree` 是响应体驱动的慢，不是 N+1**：M 档候选树 840 KB、P50≈450 ms。处方 2 已把 SQL 从 3051 降到 5 条（架构师复核），剩余耗时来自「一次性返回全部候选（200 需求 × 775 特性 × 4000 故事）」这一既有业务口径。L 档（1000 需求 / 2 万故事）会更慢，建议后续做懒加载/分层按需加载，不在本轮范围。
2. **审计深页在 H2 仍走 tableScan**：架构师阶段 3 报告已记（30 万行冷态 1.6 s/单请求，不 OOM）；本次 M 档只压了首页与过滤页，深页未纳入统计。MySQL/GoldenDB 侧需在部署检查项里补 `EXPLAIN`。
3. 本机未跑 L 档并发：L 档（300k 审计 + 10 并发）由架构师复跑（20/20 200、次轮 P95 337 ms），本文件只承担 M 档口径。

## 五、复现命令

```powershell
# 1) 起 file 型 H2 实例（一次成功启动即完成 Flyway + 演示播种）
java -jar backend\target\ai-rd-platform-1.0.0.jar --server.port=18090 `
  --spring.datasource.url="jdbc:h2:file:<工作区>/.perf/db/aird;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE"

# 2) 灌 M 档数据（另一进程连同一库）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File docs\perf\m-tier-seed.ps1

# 3) 压测（10 并发 × 两场景，跑完自动写原始明细）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File docs\perf\m-tier-loadtest.ps1
```

## 六、文件清单

| 文件 | 内容 |
|---|---|
| `P3-M-tier-loadtest-run1.json` / `P3-M-tier-raw-run1.jsonl` | 第 1 轮汇总 + 500 条请求明细 |
| `P3-M-tier-loadtest-run2.json` / `P3-M-tier-raw-run2.jsonl` | 第 2 轮汇总 + 500 条请求明细 |
| `P3-M-tier-loadtest.json` / `P3-M-tier-raw.jsonl` | 脚本最近一次运行（= 第 2 轮） |
| `../../perf/m-tier-seed.ps1` | M 档播种脚本（幂等性：固定 ID 段，重跑需删库） |
| `../../perf/m-tier-loadtest.ps1` | 并发压测脚本（PS 5.1 兼容，10 进程并发） |
