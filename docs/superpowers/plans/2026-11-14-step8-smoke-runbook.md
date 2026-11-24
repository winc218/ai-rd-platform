# Step 8 真模型冒烟 · 可复制的命令序列

配套 `docs/superpowers/plans/2026-11-14-artifact-landing.md` 的 Step 8。
**每条命令都在 2026-11-14 23:09 的 8080（Mock 模式）上实跑过**，输出附在每节下面。

然后还在同一台实例切到真模型（`mode=REAL`）后又实跑了两轮
（23:18:08 与 23:32:09，各约 11 分半），**两轮都停在「文件无法安全提交」闸门**。
真模型专属的差异（模型名 `deepseek-flash`、产出质量、留痕截断）记在 §9，
正文各节的 Mock 输出保持原样不动——那是 Mock 基线，用于对照。

前置：8080 已起、真模型已配好。本机没有 `jq`，所以下面统一用 `sed`/`grep` 取值；
如果你的机器有 `jq`，把 `sed` 换掉会更省事，但**不要两套混用**，容易取错字段。

变量先定好，后面每条都用它们：

```bash
BASE=http://127.0.0.1:8080
USER_NAME=dev          # demo 账号：admin / reqm / dev / qa / biz，密码统一 123456
PASS=123456
REQ_ID=371104115318784 # REQ-PLAN2026001-003，7 个特性故事
REPO_ID=371104115171328 # credit-loan-backend
```

注意 `REQ_ID` / `REPO_ID` 是**内存库实例**（PID 12428，jar `run-8080-v13-final21.jar`）
上的真实 id。8080 一旦重启，内存库重建，这些 id 会变——**重开服务后必须重新取一遍**：

```bash
# 取需求（按 code 找 id）
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/requirements?page=1&size=50" \
  | grep -o '"id":[0-9]*,"code":"REQ-PLAN2026001-003"'

# 取仓库（注意：这个接口要 admin，dev 是 403）
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" "$BASE/api/v1/repos" \
  | grep -o '"id":[0-9]*,"name":"信贷与理财服务（后端）"'
```

---

## 0. 登录拿 token

```bash
TOKEN=$(curl -s -X POST "$BASE/api/v1/auth/login" \
  -H "Content-Type: application/json" \
  -d "{\"username\":\"$USER_NAME\",\"password\":\"$PASS\"}" \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
echo "token 长度 ${#TOKEN}"
```

实跑输出：`token 长度 204`（admin 是 213）。

**token 会失效**。实测几十分钟后就报 `{"code":401,"message":"未登录或登录已过期"}`，
所以**每段操作前重新登一次**，不要一路用同一个 token 跑完全程。

---

## 1. 先确认这次真的是真实模型（否则后面全部无意义）

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/ai/runtime-status"
```

实跑输出（Mock 状态）：

```json
{"mode":"MOCK","reason":"MOCK_BASE_URL","forceMock":false,
 "modelConfigId":371104118476801,"modelConfigName":"Mock 内置模型（演示）",
 "baseUrl":"mock://local","model":"mock-llm-v1","apiKeyConfigured":false,"apiKeySource":"NONE"}
```

**判据：`mode` 必须是 `REAL`。** 只看 `modelConfigName` 不够——配置里写了 deepseek
但 `apiKeyConfigured=false` 时仍会落到 MOCK。`reason` 也要看：
`MOCK_BASE_URL`（baseUrl 还是 mock://）和 `FORCE_MOCK`（`AI_DEFAULT_MOCK=true` 强制）
是两种不同的「没走真模型」，修法不同。

---

## 2. 绑 dev 的 Git 凭据（不绑则第 3 步必 409）

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d "{\"repoId\":$REPO_ID,\"credentialType\":\"PAT\",\"secret\":\"glpat-smoke-doc-0001\",\"scope\":\"write_repository\"}" \
  "$BASE/api/v1/users/me/git-credentials"
```

实跑输出：

```json
{"code":0,"message":"success","data":{"id":371104760270848,"userId":371104114458624,
 "repoId":371104115171328,"credentialType":"PAT","fingerprintMasked":"****0b7f",
 "scope":"write_repository","expiresAt":null,"status":"ACTIVE","boundAt":"2026-11-14T15:09:08Z"}}
```

不绑就发 ⑤，报的是：

> ~~牵头人未绑定 Git 个人凭据，无法以本人身份提交（路径C 尚未实现）~~

这条错误信息说的是「凭据」，不是「权限」，容易看错。

> **补注（2026-11-24，路径C 形态1 上线后）**：上面引的是**当时的文案，已过时**。①「（路径C 尚未实现）」这半句**是错的**，必须删——路径C 现在有交付物；②当前文案给出**两条出路**：「牵头人未绑定 Git 个人凭据，平台不会以服务账号代 push（60-3）。有两条路：① 在『我的 Git 凭据』绑定 PAT/OAuth（scope 含 `write_repository`），平台直接代提交；② 直接点本任务的「导出补丁包」，在本机 apply 后自行 commit/push，再回来登记分支并回查。」
> **也就是说：不绑凭据不再是死路**。走 ② 的完整步骤见 [`v1.3-路径C补丁包-使用说明.md`](../../v1.3-路径C补丁包-使用说明.md)；此处"这条错误信息说的是凭据不是权限"的提醒仍然成立。

---

## 3. 发起 ⑤

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d "{\"requirementId\":$REQ_ID,\"repoIds\":[$REPO_ID],\"mode\":\"PLATFORM\"}" \
  "$BASE/api/v1/code-gen/tasks"
```

实跑输出（节选）：

```json
{"id":371104781815808,"requirementId":371104115318784,"mode":"PLATFORM",
 "status":"REVIEWING","branchName":"feature/REQ-PLAN2026001-003",
 "commitSha":"40ae371e47c32a6e6892abb9375ec04eaf61b2b1","mrIid":"1",
 "identitySnapshotId":371104782073856}
```

`mode` 只有 `PLATFORM`（模式A）/ `LOCAL`（模式B）两个值。
`repoIds` 可以省略，省略时由 `ReqRepoLink` 解析。

这一次调用是**同步**的：返回时任务已经跑完（模式A 全链路在请求线程里走完）。
耗时随故事数与上游模型而定，不是「提交后异步跑」。

---

## 4. 取详情 / 轮询

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/code-gen/tasks/$TASK_ID"
```

关键字段：`status`、`commitSha`、`mrIid`、`errorMessage`、`skillRunId`。
`status` 走到 `REVIEWING` 是模式A 的正常终点。

```bash
# 轮询到终态（模式A 是同步的，这里主要是防模型慢）
for i in $(seq 1 60); do
  S=$(curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/code-gen/tasks/$TASK_ID" \
      | sed -n 's/.*"status":"\([^"]*\)".*/\1/p')
  echo "$i $S"
  case "$S" in
    REVIEWING|MR_CREATED|PUSHED|FAILED|FAILED_TERMINAL|COMMIT_UNCONFIRMED|TERMINATED) break ;;
  esac
  sleep 5
done
```

---

## 5. 判据①：outbox 的 `expected_file_set` 与分支实际文件一一对应

### 5.1 机器判据：`verify-commit` 返回 `CLAIMED`

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" \
  "$BASE/api/v1/code-gen/tasks/$TASK_ID/verify-commit"
```

实跑输出：

```json
{"code":0,"message":"success","data":{"outcome":"CLAIMED","outcomeLabel":"已核对并认领"}}
```

四种结论（`RecoveryOutcome` 全集，前端按这个分支）：

| outcome | 中文 | 含义 / 用户该做什么 |
| --- | --- | --- |
| `CLAIMED` | 已核对并认领 | 分支上逐文件 SHA-256 全部对上 |
| `MISMATCH` | 内容不符，需人工核对 | 有同名文件但内容不同，**不能重投**（会冲掉别人的改动） |
| `BRANCH_EMPTY` | 提交未落地，可人工重试 | 一个预期文件都没有；平台**不自动重投**，要人点重试 |
| `NOT_APPLICABLE` | 无可核对记录 | 没有 outbox，或当前状态不允许核对 |

### 5.2 ⚠️ 这条判据有一个陷阱，必须先看

**在成功路径上，`verify-commit` 是短路的，它没有真的比对内容。**

`PublishRecoveryJob.verifyAndClaim`（`backend/src/main/java/com/bank/aird/service/codegen/PublishRecoveryJob.java:173`）
现在只把判定委托给 `verifyAndReport`（`:193`），短路在 `:201-206`：

```java
if (outbox.getState() == OutboxState.COMMITTED && outbox.getCommitSha() != null) {
    // 已经认领过了：重复点按钮应当幂等成功，而不是报错或再写一条「刚刚认领」的假审计。
    // 但这里没有查过任何东西，所以 verifiedNow=false——说 true 就是替一次没发生的核对背书。
    return new CommitVerifyVO(RecoveryOutcome.CLAIMED.name(),
            RecoveryOutcome.CLAIMED.getLabel(), false);
}
```

（这段是提交 `58a4284` 之后的形态。**在它之前**，同一位置是 `return RecoveryOutcome.CLAIMED;`
——没有 `verifiedNow`，所以回执只有 `outcome`/`outcomeLabel` 两个字段。
本节下面的实测证据都来自那个版本的代码，也正是 8080 上现在跑的 22:01 的 jar。）

⑤ 正常走完时 `markCommitted` 已把 outbox 置成 `COMMITTED`，所以此时点按钮拿到
`CLAIMED` **只证明「这条 outbox 已经是 COMMITTED」**，不证明分支上的内容与期望一致。
真正的 SHA-256 逐文件比对在 `verify()`（`:292` 起，`Verdict verify(CodegenPublishOutbox)`）里，
只有状态可恢复（典型是 `COMMIT_UNCONFIRMED`）时才会执行。

**证据**：本次 ⑤ 跑完立刻调 `verify-commit` 得到 `CLAIMED`，但审计日志里
**没有** `CODEGEN_COMMIT_VERIFIED` 这条记录（`/api/v1/audit-logs` 里只有
`GIT_CREDENTIAL_BIND`/`CODEGEN_IDENTITY_SNAPSHOT`/`CODEGEN_PLATFORM_MR_CREATED`/
`CODEGEN_PLATFORM_REVIEWING`/`CLAIM_WAIT_APPROVE`）。短路分支不写审计——这正是它没跑比对的证据。

**所以判据①的用法要分两种场景**：

- **成功路径（任务 `REVIEWING`）**：`CLAIMED` 只能当**必要不充分**证据。
  必须再看 5.3 的独立证据。
- **待核对路径（任务 `COMMIT_UNCONFIRMED`）**：这才是 `verify-commit` 设计的用武之地，
  此时 `CLAIMED` 是真的逐文件比对通过。

> **更新（2026-11-14 23:36，提交 `58a4284`）**：这个"回执不诚实"的问题已经修了——
> `verifyAndReport` 在回执里加了 `verifiedNow`：短路为 `false`，真跑过 SHA-256 比对为 `true`。
> **但 8080 上跑的 jar（22:01 打包）还没有这个字段**，所以本机实测仍然只看到
> `{"outcome":"CLAIMED","outcomeLabel":"已核对并认领"}`。要验新字段得重新打包重启——
> 而重启会清掉内存库和模型配置，所以到现在为止**没人在这台实例上见过 `verifiedNow` 的真实输出**。
> 在重启之前，5.2 讲的区分办法（看审计里有没有 `CODEGEN_COMMIT_VERIFIED`）仍然是唯一可用的。

### 5.3 成功路径的独立证据（这样才算「一一对应」）

三个角度，缺一不可：

```bash
# (a) 提交确实发生，且有 sha
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/code-gen/tasks/$TASK_ID" \
  | grep -o '"commitSha":"[^"]*"'

# (b) 文件数与故事数对得上：outbox 开单日志里的 files=N
grep "publish-outbox.*开单" tmp/app-8080-mem.log | tail -1
# 实测：[publish-outbox] 开单 task=371104781815808 ... files=21
# 21 = 7 个故事 × 3 个文件（Service/Controller/Repository）

# (c) 模型真的被逐故事调用了 N 次
curl -s -H "Authorization: Bearer $TOKEN" \
  "$BASE/api/v1/ai/executions?requirementId=$REQ_ID&page=1&size=50" \
  | grep -o '"stage":"CODE_GENERATE"' | wc -l
# 实测：7
```

(a)(b)(c) 三者数量一致（sha 有、files=21、调用 7 次 = 7 故事 × 3 文件），
才说明「模型给出的文件确实进了 outbox，且 outbox 确实提交成了那个 sha」。

**限制**：目前**没有对外端点能读 outbox 的 `expected_file_set`**，也没有端点能列分支文件
（`grep expectedFileSet` 在 controller 层零命中）。所以「路径逐条对齐」这一步
只能靠日志与 `verify()` 的内部路径。若要把这条做成可重复执行的机器判据，
需要一个 `GET /api/v1/code-gen/tasks/{id}/outbox` 之类的只读端点——**这是缺口，应另立任务**。

`/code-gen/tasks/{id}/verify-records` 恒为空数组，不要拿它当证据：那张表只由
`LocalAgentGenCoordinator:259-277`（模式B）写，模式A 从不写它。

---

## 6. 判据②：提交 message 里的模型名与执行留痕一致

```bash
curl -s -H "Authorization: Bearer $TOKEN" \
  "$BASE/api/v1/code-gen/tasks/$TASK_ID/identity-snapshot" \
  | tr ',' '\n' | grep -E 'Skill-Name|Skill-Version|Model|Stage|Requirement'
```

实跑输出：

```
"Skill-Name: code_generate"
"Skill-Version: 1.0.0"
"Model: mock-model"
"Stage: ⑤-code-generation"
"Requirement: REQ-PLAN2026001-003"
```

**判据：`Model:` 那行必须等于第 1 步 `runtime-status` 报的模型名**，
且不能是 `mock-model`，也不能是 `template-local`（后者是 Task 5 之前写死的假值）。
真模型跑通时这里应当是 `deepseek-flash`。

执行留痕侧（判据②的另一半）：

```bash
curl -s -H "Authorization: Bearer $TOKEN" \
  "$BASE/api/v1/ai/executions?requirementId=$REQ_ID&page=1&size=50"
```

```json
{"id":371104781889536,"stage":"CODE_GENERATE","skillCode":null,"skillVersion":null,
 "modelName":"mock-model","aiMode":"MOCK","execStatus":"SUCCESS","round":0}
```

**注意两件事**：

1. **这个接口缺 `requirementId` 会报 400**（不是可选参数）。
2. **列表接口的 `structuredOutputJson` 恒为空串**，模型原文只在详情接口里：
   ```bash
   curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/ai/executions/$RUN_ID"
   ```
   实测详情里 `structuredOutputJson` 是完整的文件数组（含 `content`），不截断。

另外：MOCK 模式下 `skillCode`/`skillVersion` 恒为 `null`（`MockAiGateway.recordMock` 写死），
所以**判据②只能拿 `modelName` 比**；走真模型后 `skillCode` 才有值，届时可一并核对。

---

## 7. 判据③：模型给出 `unknown-<i>` 时整批阻断

真模型跑出这个状态不能按需制造，两条路：

**(a) 正常跑碰上了**：任务成为 `FAILED`，`errorMessage` 含
「已停止提交，仓库未做任何改动」，且 `skillRunId` 非空：

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/code-gen/tasks/$TASK_ID" \
  | grep -o '"status":"[^"]*"\|"errorMessage":"[^"]*"\|"skillRunId":[0-9]*'

# 用 skillRunId 取回模型原文
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/ai/executions/$SKILL_RUN_ID"
```

**(b) 主动造**：给 `@MockBean AiGateway` 的测试造（`PlatformGenRealInputTest`
里 `模型产出含unknown0_阻断且仓库零调用` 就是这么做的），或前端用假 GitLab
（`frontend/scripts/fake-gitlab.mjs`）造提交侧的异常。**不要为了造这个状态去改生产代码。**

验证「仓库零改动」：阻断后任务不能是 `PUSHED`/`REVIEWING`，`commitSha` 必须为空。

---

## 8. 收尾

```bash
# 本次全部审计（这个接口要 admin）
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" \
  "$BASE/api/v1/audit-logs?page=1&size=20"
```

`keyword` 是模糊匹配，不是 action 精确过滤——传 `action=CODEGEN_COMMIT_VERIFIED`
会被忽略并返回全部记录。想精确筛 action，用 grep：

```bash
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" "$BASE/api/v1/audit-logs?page=1&size=50" \
  | grep -o '"action":"[^"]*"' | sort | uniq -c
```

---

## 附：本次实跑（Mock 模式）留下的数字，供对照

| 项 | 值 |
| --- | --- |
| 任务 id | `371104781815808` |
| 分支 | `feature/REQ-PLAN2026001-003` |
| commit sha | `40ae371e47c32a6e6892abb9375ec04eaf61b2b1` |
| outbox files | 21（7 故事 × 3 文件） |
| CODE_GENERATE 调用次数 | 7 |
| Model trailer | `mock-model` |
| verify-commit | `CLAIMED` |
| 审计里的 VERIFIED | **无**（短路分支不写） |

真模型跑通后，上表的 `Model trailer` 应变成 `deepseek-flash`，
其余结构应保持一致。

---

## 9. 真模型（`mode=REAL`）实测：两轮都没走到提交

**结论先放这里：截至 2026-11-14 23:43，判据①②在真模型下从未被验证过**——
两次真模型运行都在第 ④ 步（建分支/提交）**之前**被文件闸门拦死。
判据③ 的阻断机制成立，但触发原因不是 `unknown-<i>`。

### 9.1 两轮的实测事实

| | 第一轮 `371106972139520` | 第二轮 `371110417448960` |
| --- | --- | --- |
| 起止 | 23:18:08 → 23:29:42（11 分 34 秒） | 23:32:09 → 23:43:32（11 分 23 秒） |
| 产出文件 | 100 | 97 |
| 被拒文件 | 3（3.0%） | **20（20.6%）** |
| 真调用 | 7 生成 + 7 评审 = 14 | 7 生成 + 7 评审 = 14 |
| 结局 | `FAILED` | `FAILED` |
| `commitSha` / `mrIid` | `null` / `null` | `null` / `null` |
| `verify-commit` | `NOT_APPLICABLE` `/ 无可核对记录` | 同左 |
| `identity-snapshot` | `data:null` | `data:null` |

**两轮的输入一致**：同一需求 `REQ-PLAN2026001-003`（7 个特性故事）、同一仓库、
同一模型配置（`deepseek-flash` / `aiMode=REAL`）——这一点从留痕里 28 条 REAL 记录
逐条核对过。第一轮是别人发起的，我无法核对他当时的具体请求体；第二轮是我发的。
但两轮的产出形状和数据可以逐条比对，所以下面这些结论不依赖"命令相同"这个前提。

唯一实质区别是模型这次吐出多少坏文件：**3% → 20.6%**。
**说明这条路走不通是概率问题，不是偶发**：
按全批拒绝的规则，一个坏文件就让 7 个故事全部白跑。

### 9.2 判据①②③ 在真模型下的真实结论

- **判据①（outbox `expected_file_set` ↔ 分支文件一一对应）：无法验证。**
  `ArtifactGateBlockedException` 在 `PlatformGenCoordinator.generateArtifacts`
  （第 ② 步，`PlatformGenCoordinator.java:319` 起；catch 在 `:624`）抛出，
  而 outbox 是在第 ④ 步提交时才 `publishOutboxService.open(...)` 开单
  （`PlatformGenCoordinator.java:374`）。闸门在开单**之前**，所以 `verify-commit`
  只能返回 `NOT_APPLICABLE`，没有 `expected_file_set` 可比。要验这条，必须先让真模型跑过闸门。
- **判据②（commit message 模型名 ↔ 留痕）：无法验证，无法比对。**
  没有提交就没有 commit message。模型名这一半可以单独证明是对的
  （见 9.3），但 `identity-snapshot` 返回 `data:null` 就是因为这一步没发生过。
- **判据③（坏文件 ⇒ 整批阻断）：机制成立，但触发词不是 `unknown-<i>`。**
  阻断确实发生、仓库确实零改动（`commitSha` 空 + `mrIid` 空 + `verify-commit`
  `NOT_APPLICABLE` 三条互相印证）。但被拒的 3 / 20 个文件是**内容为空或其他路径问题**，
  `unknown-<i>` 一个都没有——`ModelArtifactAdapter.java:21`、`:93` 明确写了
  「模型没给路径 → 直接进 rejected，不补 `unknown-<i>`」。
  所以**判据③ 的措辞需要改**：它现在描述的是一个真模型下不可达的分支。

### 9.3 模型名：`deepseek-flash`（必须是 API id，不是显示名）

留痕里所有真调用都是 `modelName=deepseek-flash`、`aiMode=REAL`。
判据② 要的 `Model:` 行取的就是这几个字段，所以真跑通时它会是 `deepseek-flash`。

**模型名的坑必须记住**：`deepseek-v4.1-flash` 是**显示名**，当 API id 传过去会被 400：

```
The supported API model names are deepseek-flash, deepseek-v4-pro,
but you passed deepseek-v4.1-flash
```

而且**假 key 的测试查不出这个错**——鉴权在模型名校验之前。实测：

```bash
curl -s -o /dev/null -w "%{http_code}\n" https://api.deepseek.com/chat/completions \
  -H "Authorization: Bearer sk-0000" -H "Content-Type: application/json" \
  -d '{"model":"deepseek-v4.1-flash","messages":[{"role":"user","content":"ping"}]}'   # 401
curl -s -o /dev/null -w "%{http_code}\n" https://api.deepseek.com/chat/completions \
  -H "Authorization: Bearer sk-0000" -H "Content-Type: application/json" \
  -d '{"model":"deepseek-flash","messages":[{"role":"user","content":"ping"}]}'        # 401，完全一样
```

两次都是 401 `Authentication Fails`。**「假 key 拿到 401」只证明请求发得出去，
不证明模型名对。** 能查出模型名写错的只有真 key 那条
（`AiLiveProbeTest.realCallWithLiveKeyIfPresent()`，需 `AI_LIVE_PROBE=true`）。

### 9.4 留痕截断：错误信息让人"回查原文"，回查到的不是原文

真模型跑一次模型输出就有几万 token，而详情接口把它截到 8000 字符：

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/ai/executions/$SKILL_RUN_ID"
```

实测第二轮（`371112957218816`）：

- 任务说「模型产出 **97** 个文件，其中 **20** 个无法安全提交」；
- `structuredOutputJson` 长度 **8000**，`outputTruncated: true`；
- 里面只能数到 **6** 个 `fileName`，最后一个断在
  `...@Column(name = "updated_at")\n    private LocalDateTime`——连字段声明都没写完。

截断点在 `AiRunQueryService.java:35`（`MAX_OUTPUT_CHARS = 8000`，用在 `:173-174`）。
**落库没截断**（`AiRunRecorder.recordSuccess` 存全文），是详情接口截的。
但用户拿到的就是这 8000 字符，而那 20 个坏文件全在截断之后。

**怎么判断自己碰到的是这种情况**：`outputTruncated=true` 且 `fileName` 个数
远小于 `errorMessage` 里说的文件数。这时别拿留痕当依据，改用审计里的
`CODEGEN_PATH_BLOCKED` 的 `totalFiles` / `rejectedFiles`。

### 9.5 两轮留下的可复现命令

```bash
BASE=http://127.0.0.1:8080
USER_NAME=dev; PASS=123456
REQ_ID=371104115318784      # REQ-PLAN2026001-003，7 个特性故事
REPO_ID=371104115171328     # credit-loan-backend

TOKEN=$(curl -s -X POST "$BASE/api/v1/auth/login" -H "Content-Type: application/json" \
  -d "{\"username\":\"$USER_NAME\",\"password\":\"$PASS\"}" \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')

# ① 确认真的是真模型：mode 必须是 REAL，model 必须是 deepseek-flash
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/ai/runtime-status"

# ② 发起 ⑤。注意：这条是同步的，模型慢时要等十几分钟；
#    **绝对不要 --max-time 短超时**——客户端断开不会取消服务端任务，
#    你会凭空多跑一整轮真模型（14 次调用）。要么给足时间，要么用后台任务。
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d "{\"requirementId\":$REQ_ID,\"repoIds\":[$REPO_ID],\"mode\":\"PLATFORM\"}" \
  "$BASE/api/v1/code-gen/tasks" | tee /tmp/cg.json

TASK_ID=$(sed -n 's/.*"id":\([0-9]*\).*/\1/p' /tmp/cg.json | head -1)

# ③ 终态与失败原因
curl -s -H "Authorization: Bearer $TOKEN" "$BASE/api/v1/code-gen/tasks/$TASK_ID" \
  | tr ',' '\n' | grep -E '"status"|"commitSha"|"mrIid"|"errorMessage"|"skillRunId"'

# ④ 判据①：真模型下这两轮都只会得到 NOT_APPLICABLE
curl -s -X POST -H "Authorization: Bearer $TOKEN" \
  "$BASE/api/v1/code-gen/tasks/$TASK_ID/verify-commit"

# ⑤ 判据② 的另一半：留痕里的模型名
curl -s -H "Authorization: Bearer $TOKEN" \
  "$BASE/api/v1/ai/executions?requirementId=$REQ_ID&page=1&size=100" \
  | grep -o '"modelName":"[^"]*"' | sort | uniq -c
# 实测：28 "modelName":"deepseek-flash" + 7 "modelName":"mock-model"
# （那 7 条 mock 是 23:09 Mock 基线留下的，看 aiMode 就能分开）

# ⑥ 闸门的真实规模（这个接口要 admin）
ADMIN_TOKEN=$(curl -s -X POST "$BASE/api/v1/auth/login" -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"123456"}' | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" "$BASE/api/v1/audit-logs?page=1&size=40" \
  | grep -o '"detailJson":"{[^}]*}"' | grep -E 'PATH_BLOCKED|totalFiles'
# 实测：totalFiles=97, rejectedFiles=20, skillRunId=371112957218816
```

**注意**：`REQ_ID` / `REPO_ID` 与上面整份文档一样，是这台内存库实例上的 id，
重启即失效，必须按开头那段重新取。

### 9.6 要做完判据①②，还差什么

按重要性排：

1. **让真模型产出能过闸门**。这是前置条件，不是可选项。
   20.6% 的坏文件率下，判据①② 永远等不到。
   要么改进提示词/输出契约（让模型少产空文件、少产路径），
   要么闸门改成「拒掉坏文件、其余照常提交」——但后者是产品决策，**不是我能单方面改的**。
2. **闸门要给用户看清单**。现在 `ArtifactGateBlockedException` 带了 `rejected()`
   （每个坏文件+原因），但它继承 `BusinessException`，
   `GlobalExceptionHandler.handleBusiness` 只回 `code`/`message`，
   `CodeGenTaskVO` 也只有 `errorMessage`，前端全仓 `grep rejected` 零命中。
   所以「哪 20 个、为什么」在页面和日志里都查不到。
3. **留痕详情要能看全文**（或至少给个「按范围取」的入口）。
   8000 字符截断让 9.4 那条"回查原文"落空。
4. **判据③ 的措辞要改**：把 `unknown-<i>` 换成"任一路径不可信/内容为空的文件数 > 0"，
   否则这条判据在真模型下永远碰不到。
