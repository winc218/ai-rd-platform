# ⑤ 真实产物落仓 · 实施计划

> **For agentic workers:** 本计划按任务逐条执行，每个任务自成一个可独立合并的提交。步骤用 `- [ ]` 跟踪。
> 执行方式：主 Bot 派发到 @后端（本计划全部是后端 + 1 个前端提示），前端涉及的界面改动由 @前端 单独认领。

**Goal:** 让 ⑤ 代码生成提交进 Git 仓库的是模型真实产出的代码，而不是空方法体模板；并且在这条链路上任何一步没有真实证据时，界面与留痕都不得显示成成功。

> **构建与测试环境（本机必备，照抄可用）**
> `tools/run-tests-1114.sh` 在 `default-workspace/tools/`，**不在仓库里**（仓库没有 `tools/` 目录）。从 `ai-rd-platform/` 下执行时用：
> - 全量回归：`bash ../tmp/run-full-tests.sh`（`clean test`，基线 559 条）
> - 单类/单方法：`bash ../tmp/compile.sh test -Dtest=类名`
>
> 两个脚本都已内置三条本机适配：`JAVA_HOME` 用 Windows 路径、`-Dmaven.repo.local` 指向 `default-workspace\.m2\repository`、surefire 的 `-javaagent:byte-buddy-agent-1.14.13.jar`（不加载则 226 个用例报 MockMaker 初始化失败）。

**Architecture:** 分 6 步、可独立合并。第 0～2 步不改变用户可见行为（除了修掉假成功与假路径），第 3～4 步拆开「数据库行」与「仓库提交」的耦合（outbox + 事务边界），第 5 步才真正把输入从模板换成模型产物，第 6 步把 ⑧ 测试报告的门禁表格所有权从模型手里拿回来。

**Tech Stack:** Java 17 / Spring Boot 3.2.5 / Spring Data JPA / Flyway / H2 / OkHttp / JUnit 5 + Mockito

**Spec:** `docs/design/管线产物落仓打通方案.md`（518 行，8 节，含 20+ 条代码位置与 6 条未验证清单）
**Related:** `docs/product/26-证据分级与平台定位口径.md`（E0~E5 证据等级）、`docs/product/29-测试生成能力边界与多语言适配.md`

---

## Global Constraints

以下每条都来自 spec，每个任务的验收都隐含包含：

- **红线 1：不许为了让链路走通把「查不到」当成「通过」。** `exists` 不得默认成 `true`；路径校验失败必须阻断，不得降级为「跳过该文件」。
- **红线 2：不许替用户造证据。** 平台不得替用户把测试报告 commit 进仓库；不得用模型估一个覆盖率填进 `metrics`。
- **红线 3：没有 `commit_sha` 就不许出现任何成功视觉元素**（对勾、绿色标签、「已推送」「已建 MR」字样）。
- **红线 4：文案以「仓库里现在有什么」为准**，不以「平台想做什么」为准。
- 一次提交的原子单位是**任务**，不是文件：任一文件路径不可信 → 整批阻断，不做「可信的先提交」。
- 第 6 步（⑧ 去伪造化）**不能晚于**第 5 步（⑤ 换真实输入）发布。
- 所有新增数据库变更必须 additive（新表 / 新列 / 新索引），**不改历史表结构**。当前最新迁移版本是 `V24__repo_provider.sql`。
- 提交信息里 `SkillMeta` 的模型名必须与实际执行的模型一致，不得冒充。当前模板路径如实标 `template-local`。

## Review Focus

以下五类是 spec 隐含但没有任何任务的测试会覆盖、却最可能让人出问题的地方：

1. **模型返回空 `files[]`** —— 用户点「提交代码」，平台既没报错也没提交。期望：明确阻断并说明「模型未产出任何文件」。
2. **模型返回 10 个文件，其中 1 个是 `unknown-0`** —— 期望：整批阻断、仓库零改动、留痕里能看到全部 10 个文件的原文。
3. **提交发出后进程崩溃（HTTP 已到达 GitLab，但本地没收到响应）** —— 期望：状态是「提交待核对」，不是「已推送」也不是「失败」；人和系统都能通过内容比对认领这次提交。
4. **模型把覆盖率 0% 写成「全部达标」** —— 期望：最终报告结论仍是「未达标」，表格数值逐项等于传入值。
5. **同一任务的 outbox 行被两个恢复线程同时捞到** —— 期望：只有一个成功，另一个放弃，不产生第二次提交。

---

## 文件结构

**新增（8 个）：**

| 文件 | 职责 |
|---|---|
| `backend/src/main/java/com/bank/aird/infra/ModelFilePathGate.java` | 纯函数路径校验器，产出 accepted/rejected，无 IO |
| `backend/src/main/java/com/bank/aird/entity/CodegenPublishOutbox.java` | outbox 实体 |
| `backend/src/main/java/com/bank/aird/repository/CodegenPublishOutboxRepository.java` | 含乐观锁抢占查询 |
| `backend/src/main/java/com/bank/aird/service/codegen/PublishOutboxService.java` | outbox 状态机（写/推进/查超时/认领） |
| `backend/src/main/java/com/bank/aird/service/codegen/PublishRecoveryJob.java` | `@Scheduled` 恢复任务，先回查后重投 |
| `backend/src/main/java/com/bank/aird/service/codegen/ModelArtifactAdapter.java` | 模型 `files[]` → `GenArtifact`，含路径闸门 |
| `backend/src/main/java/com/bank/aird/service/codegen/TestReportComposer.java` | 平台渲染门禁表格 + 模型叙述，表格不许模型覆盖 |
| `backend/src/main/resources/db/migration/V25__codegen_publish_outbox.sql` | 建表 |

**修改（5 个）：**

| 文件 | 改什么 |
|---|---|
| `infra/GitLabApiClient.java` | `commitFiles` 在 sha 为空时抛错（**本轮 PR #5 已在 `PlatformGenCoordinator` 侧补了第二层防线，但 `commitFiles` 本身仍返回 null-sha 的「成功」**） |
| `service/codegen/PlatformGenCoordinator.java:459-480` | `generateArtifacts` 换成走 `ModelArtifactAdapter`；`runOne` 的提交段接 outbox |
| `enums/CodeGenStatus.java` | 新增 `COMMIT_UNCONFIRMED("提交待核对")` |
| `ai/AiStagePolicy.java:66-71` | `REAL_STAGES` 加 `CODE_GENERATE`（第 5 步） |
| `ai/RealAiGateway.java:345-365` | `testReport` 改为「平台表格 + 模型叙述」（第 6 步） |

**前端（1 个，@前端 认领）：**

| 文件 | 改什么 |
|---|---|
| `frontend/src/pages/detail/CodeGenStagePanel.tsx` + `LocalBranchRegisterPanel.tsx` | 新增 `COMMIT_UNCONFIRMED` 状态的呈现 + 「核对提交」按钮 + 4.1 节的文案 |

---

## 任务拆解

### Task 0: 修 `commitFiles` 的 null-sha「成功」

**为什么单独一步**：PR #5 只在调用方 `PlatformGenCoordinator:312-324` 加了第二层防线；`GitLabApiClient.commitFiles` 本身仍然在 HTTP 非 2xx 时返回 sha=null 的「成功」结果。任何**其他**调用方（含将来新增的）都会踩同一个坑。spec §4.3 明确要求在这一层收紧。

**Files:**
- Modify: `backend/src/main/java/com/bank/aird/infra/GitLabApiClient.java:96-152`（`commitFiles`）
- Test: `backend/src/test/java/com/bank/aird/infra/GitLabApiClientCommitGuardTest.java`（新建）

**Interfaces:**
- Consumes: `GitLabApiClient.call(method, url, json, token, toleratedStatuses...)` 现有签名；`BusinessException(int code, String message)`
- Produces: `commitFiles(...)` 在 `sha` 为 null/空白时抛 `BusinessException(502, "代码提交未获确认：仓库未返回 commit id，本次提交不能视为成功。")`；正常路径返回类型不变

- [ ] **Step 1: 写失败测试**

```java
@Test
void commitFiles_抛出异常_when_上游返回2xx但无id() {
    // 打桩：call() 返回 {"title":"x"}（无 id 字段）
    // 断言 BusinessException，message 含「未返回 commit id」
    // 断言：不返回 CommitResult
}

@Test
void commitFiles_抛出异常_when_上游非2xx() {
    // 打桩：call() 抛 BusinessException(400, "A file with this name already exists")
    // 断言：异常向上抛，不被吞
}

@Test
void commitFiles_正常返回时_sha非空() {
    // 打桩：{"id":"abc123", ...}
    // 断言：result.sha() 等于 "abc123"，fileCount 等于入参文件数
}
```

- [ ] **Step 2: 跑测试确认失败**

Run: `bash ../tmp/compile.sh test -Dtest=GitLabApiClientCommitGuardTest`
Expected: FAIL —— 前两个测试失败（当前返回 null-sha 的「成功」而非抛错）

- [ ] **Step 3: 改 `commitFiles`**

在 `:147` 处，把
```java
String sha = node == null ? null : node.path("id").asText(null);
return new CommitPublisher.CommitResult(sha, endpoint() + "/commit/" + sha, safeFiles.size());
```
改为：`sha` 为 null 或空白 → 先 `log.error` 打出请求的文件数与分支名 → `throw new BusinessException(502, "代码提交未获确认：仓库未返回 commit id，本次提交不能视为成功。请到仓库确认该分支是否已有内容，再决定重试。")`。

**不要改 `call()` 的公共行为**：其它调用方（`getMergeRequest` / `updateMergeRequestDescription` / `isEmailRegistered`）依赖它的宽松语义。

- [ ] **Step 4: 跑测试确认通过**

Run: `bash ../tmp/compile.sh test -Dtest=GitLabApiClientCommitGuardTest`
Expected: PASS 三条

- [ ] **Step 5: 跑全量回归**

Run: `bash ../tmp/run-full-tests.sh`
Expected: `Tests run: >=559, Failures: 0, Errors: 0`（基线 559；`PlatformGenCommitGuardTest` 必须仍绿）

- [ ] **Step 6: 提交**

```bash
git add backend/src/main/java/com/bank/aird/infra/GitLabApiClient.java \
        backend/src/test/java/com/bank/aird/infra/GitLabApiClientCommitGuardTest.java
git commit -m "fix(gitlab): commitFiles 缺 commit id 时抛错，不再返回 null-sha 的「成功」

调用方 PlatformGenCoordinator 在 PR #5 已补第二层防线，但 commitFiles 本身
仍会返回 sha=null 的 CommitResult。任何其它调用方都会踩同一个坑：
上游拒绝提交 → 页面显示「已推送」。在本层收紧，调用方防线保留（两层都要）。"
```

---

### Task 1: 路径闸门 `ModelFilePathGate`

**Files:**
- Create: `backend/src/main/java/com/bank/aird/infra/ModelFilePathGate.java`
- Test: `backend/src/test/java/com/bank/aird/infra/ModelFilePathGateTest.java`（新建）

**Interfaces:**
- Consumes: 无（纯函数，不依赖 Spring 上下文）
- Produces:
  ```java
  public final class ModelFilePathGate {
      public record Verdict(List<GateFile> accepted, List<Rejection> rejected) {
          public boolean blocked() { return !rejected.isEmpty() || accepted.isEmpty(); }
      }
      public record GateFile(String path, String content, String action) {}
      public record Rejection(String rawPath, String reason) {}

      public static Verdict validate(List<GateFile> files);
  }
  ```

**判定规则（spec §2.3 逐条）：**

| 判定 | 不通过 |
|---|---|
| 非空白 | 拒 |
| `\` 归一为 `/` 后再判 | 归一，不拒 |
| 不以 `/` 开头 | 拒 |
| 不匹配 `^[A-Za-z]:` | 拒 |
| 不以 `//` 开头 | 拒 |
| 分段不含 `.` 与 `..` | 拒 |
| 不匹配 `^unknown-\d+$` | 拒 |
| 长度 ≤ 256 | 拒 |
| 同批唯一 | 拒 |
| 不含控制字符 | 拒 |

**不做**：不要求 `src/main/java/` 前缀、不要求扩展名白名单（模型合法地会改 `pom.xml`、`*.sql`、`application.yml`）。

- [ ] **Step 1: 写表驱动测试**

```java
@ParameterizedTest
@ValueSource(strings = {
    "unknown-0", "unknown-12", "", "   ", "/abs/path/Foo.java",
    "C:\\x\\Foo.java", "c:/x/Foo.java", "//server/share/Foo.java",
    "../etc/passwd", "a/./b/Foo.java", "a/../../b/Foo.java",
    "a\u0000b.java"
})
void 拒绝不可信路径(String raw) { /* 断言 rejected 非空 */ }

@ParameterizedTest
@ValueSource(strings = {
    "src/main/java/com/bank/x/Foo.java", "pom.xml",
    "db/migration/V30.sql", "src/main/resources/application.yml",
    "a/b/c/Foo.java", "a\\b\\Foo.java"   // 反斜杠归一后合法
})
void 接受可信路径(String raw) { /* 断言 accepted 非空且 rejected 为空 */ }

@Test
void 重复路径拒() { /* 同一 path 出现两次 → rejected 有 1 条 */ }

@Test
void 超256字符拒() { /* 路径 257 字符 → rejected */ }

@Test
void 空列表阻断() { /* 传空 list → blocked() == true */ }
```

- [ ] **Step 2: 跑测试确认失败**

Run: `bash ../tmp/compile.sh test -Dtest=ModelFilePathGateTest`
Expected: FAIL —— 类不存在（编译失败）

- [ ] **Step 3: 实现 `ModelFilePathGate`**

按上表逐条实现，`rejected` 的 `reason` 必须是人能看懂的中文（例如 `"占位文件名（模型未给出路径）"`、`"路径含 ..（可能穿越到仓库外）"`），因为这段文案会出现在页面上。**不要**在这里做任何 IO、不读仓库。

- [ ] **Step 4: 跑测试确认通过**

Run: `bash ../tmp/compile.sh test -Dtest=ModelFilePathGateTest`
Expected: PASS 全部

- [ ] **Step 5: 提交**

```bash
git add backend/src/main/java/com/bank/aird/infra/ModelFilePathGate.java \
        backend/src/test/java/com/bank/aird/infra/ModelFilePathGateTest.java
git commit -m "feat(codegen): 模型产物路径闸门（纯函数，无 IO）

模型 files[] 的 fileName 允许缺失，SkillOutputAdapter 会补成 unknown-<i>。
那个名字让「落库」成立，但绝不能拿去提交仓库。本闸门按 10 条规则判定，
任一文件不可信即整批阻断——不做「可信的先提交」，因为一个特性的
Service + Controller + 测试互相引用，提交一半必然编译不过。"
```

---

### Task 2: `changeType` 缺失时按仓库索引推断 + 已存在文件预检

**现状**：PR #5 已移除硬编码 `"create"`，改为走 `CommitFileActions.actionOf(changeType)`；但 `changeType` 为 null 时仍一律落 `create`（`CommitFileActions.java:45-48`）。spec §2.4 要求：**缺失时按索引推断，推断不出就阻断，不要猜。**

**Files:**
- Modify: `backend/src/main/java/com/bank/aird/infra/CommitFileActions.java`（新增一个带推算入口的重载，保留 `actionOf` 不动）
- Modify: `backend/src/main/java/com/bank/aird/service/codegen/PlatformGenCoordinator.java:289-294`
- Test: `backend/src/test/java/com/bank/aird/service/codegen/ChangeTypeInferenceTest.java`（新建）
- Test: `backend/src/test/java/com/bank/aird/service/codegen/PublishBlobsGateTest.java`（新建，接线层）
- Test: `backend/src/test/java/com/bank/aird/service/codegen/RepoIndexAvailabilityTest.java`（新建，索引可用性）

**实施记录（2026-11-14，commit aa6332b）——计划外必须补的三件事：**

1. **「索引不可用」与「索引为空」必须分开**。`RepoMemoryChunkRepository.findByRepoId` 对
   「从没建过索引」和「空仓库」都返回空 `List`；两者都传空 `Set` 的话，没建索引的仓库里
   **所有文件都会判成新建而顺利通过**，闸门等于空转。现在按 `RepoMemoryIndex` 的状态判定：
   无记录 / `NOT_INDEXED` / `INDEXING` / `FAILED` → `null`（不可用）；
   `INDEXED` / `INCREMENTAL` → 真实路径集（可为空集）。状态不可用时**连残留片段也忽略**
   ——半截索引比没有索引更会骗人。
2. **模板产物显式声明 `CREATE`**（`generateArtifacts` 两处构造点）。模板文件是该方法自己
   拼出来的，「它们是新建的」是确知事实，不是猜测；留着 `null` 交给推断会让未建索引的
   演示环境整个模式A 被 409 阻断（`PlatformGenCoordinatorTest.platformFullChainReachesReviewing`
   实测红过，就是这条）。
3. **查索引走事务外只读查询**：`indexedPaths` 经 `run` → `runOne`，两者已无 `@Transactional`，
   所以这一步天然在事务外；Task 3 拆 outbox 时仍在事务外，提前按事务外写避免返工。

**额外边界（计划表没列，已由 `ModelFilePathGateTest` 钉住）：** 反斜杠归一后与已有路径
相同也算重复、恰好 256 字符放行、`null` 列表阻断、拒绝记录保留模型给的原始名、
`content` 与 `action` 不参与路径判定。

**验证方式提醒**：`../tmp/run-full-tests.sh` 带 `clean`，8080 运行中会因 jar 被锁失败；
8080 在跑时用 `../tools/run-tests-1114.sh`（不带 clean）。**同一工作树不能并行跑两个 mvn**，
`clean` 删共享 `target/` 会造成假失败（`NoClassDefFound ...$1`、`Unable to find a
@SpringBootConfiguration`）。

**Interfaces:**
- Consumes: `RepoMemoryChunkRepository.findByRepoId(Long)` 返回 `List<RepoMemoryChunk>`，每项有 `filePath`；`CommitFileActions.actionOf(String)` 现有语义
- Produces:
  ```java
  /** changeType 可信时直接用；缺失时按索引推断；推断不出返回 null（调用方必须阻断）。 */
  public static String actionOfOrInfer(String changeType, String filePath,
                                       java.util.Set<String> indexedPaths);
  ```

- [ ] **Step 1: 写测试**

```java
@Test void changeType为CREATE时_直接返回create() {}
@Test void changeType为MODIFY时_直接返回update() {}
@Test void changeType缺失_且索引有该路径_返回update() {}
@Test void changeType缺失_且索引无该路径_返回create() {}
@Test void changeType缺失_且索引为空_返回null() {}
@Test void changeType为MODIFY_但索引无该路径_返回null() {}  // 改一个不存在的文件，必然是错的
@Test void changeType为CREATE_但索引已有该路径_返回null() {}  // 新建一个已存在的文件，上游必然拒绝
```

- [ ] **Step 2: 跑测试确认失败**

Run: `bash ../tmp/compile.sh test -Dtest=ChangeTypeInferenceTest`
Expected: FAIL —— 方法不存在

- [ ] **Step 3: 实现 `actionOfOrInfer`**

`indexedPaths == null` 视为**索引不可用** → 缺失 `changeType` 时返回 `null`（阻断），不做任何猜测。`CREATE` 撞索引 + `MODIFY` 未撞索引都返回 `null`。

- [ ] **Step 4: 接到 `PlatformGenCoordinator`**

`:289-294` 的 `.map(a -> new CommitPublisher.FileBlob(...))` 改为先查 `repoMemoryChunkRepository.findByRepoId(repoId)` 建 `indexedPaths`（只取 `filePath`），再逐文件 `actionOfOrInfer`；任一返回 `null` → `markTaskFailed` + 抛 `BusinessException(409, "文件 <path> 的变化类型无法确定：模型未声明是新建还是修改，仓库索引中也没有该路径。请核对后再提交。")`。

- [ ] **Step 5: 跑测试**

Run: `bash ../tmp/compile.sh test -Dtest=ChangeTypeInferenceTest` → PASS
Run: `bash ../tmp/run-full-tests.sh` → `Failures: 0, Errors: 0`

- [ ] **Step 6: 提交**

```bash
git add backend/src/main/java/com/bank/aird/infra/CommitFileActions.java \
        backend/src/main/java/com/bank/aird/service/codegen/PlatformGenCoordinator.java \
        backend/src/test/java/com/bank/aird/service/codegen/ChangeTypeInferenceTest.java
git commit -m "feat(codegen): changeType 缺失时按仓库索引推断，推断不出则阻断

此前缺失一律落 create：模型说「改这个文件」却被当新建提交，上游必然拒绝。
现在能按索引判定就判，判不出（索引为空 / CREATE 撞已有 / MODIFY 撞不存在）
返回 null 由调用方阻断——宁可让用户看见失败，不要猜出来的成功。"
```

---

### Task 3: outbox 表 + 事务边界拆分

**这是本计划最容易做错的一步。** spec §3 明确：**做不到事务，也不假装做**。用 outbox，把「我要提交什么」变成可反复读取的事实先落库，再去做外部调用。

**Files:**
- Create: `backend/src/main/resources/db/migration/V25__codegen_publish_outbox.sql`
- Create: `backend/src/main/java/com/bank/aird/entity/CodegenPublishOutbox.java`
- Create: `backend/src/main/java/com/bank/aird/repository/CodegenPublishOutboxRepository.java`
- Create: `backend/src/main/java/com/bank/aird/service/codegen/PublishOutboxService.java`
- Modify: `backend/src/main/java/com/bank/aird/service/codegen/PlatformGenCoordinator.java:286-330`
- Test: `backend/src/test/java/com/bank/aird/service/codegen/PublishOutboxServiceTest.java`（新建）

**Interfaces:**
- Consumes: `TransactionTemplate`（`PlatformGenCoordinator:86` 已有 `failureTx` 范式）、`CodeGenTask` 实体
- Produces:
  ```java
  enum OutboxStep { BRANCH_READY, COMMITTING, COMMITTED, MR_CREATED }
  enum OutboxState { PENDING, SENDING, COMMITTED, FAILED_RETRYABLE, FAILED_TERMINAL, UNKNOWN }

  @Service
  public class PublishOutboxService {
      CodegenPublishOutbox open(Long taskId, Long requirementId, Long repoId,
                                String branchName, String baseRef,
                                List<OutboxFile> expectedFiles);   // 事务 1
      void markSending(Long id);                                  // 事务 2
      void markCommitted(Long id, String commitSha);               // 事务 3
      void markFailed(Long id, OutboxState state, String error);
      java.util.List<CodegenPublishOutbox> findStale(java.time.Instant before);
      boolean claimForRecovery(Long id, int expectedAttempt);      // 乐观锁
  }
  ```
  `OutboxFile(String path, String contentSha256, String action)`

- [ ] **Step 1: 写建表迁移**

按 spec §3.3 的 DDL 原文建 `codegen_publish_outbox`，附加两个索引。**注意 H2 的 `TEXT` 类型**——H2 支持 `VARCHAR` 但 `TEXT` 在部分模式下不被识别，用 `CLOB` 或 `VARCHAR(65535)`；先按 `CLOB` 写，跑集成测试确认 Flyway 迁移通过。

- [ ] **Step 2: 写实体与 Repository**

`CodegenPublishOutbox` 用 `@Entity @Table(name="codegen_publish_outbox")`，字段与 DDL 一一对应。`CodegenPublishOutboxRepository` 加：

```java
List<CodegenPublishOutbox> findByStateInAndUpdatedAtBefore(Collection<OutboxState> states, Instant before);

@Modifying
@Query("update CodegenPublishOutbox o set o.state = :to, o.attempt = o.attempt + 1, o.updatedAt = :now " +
       "where o.id = :id and o.attempt = :expectedAttempt")
int claimForRecovery(...);
```

- [ ] **Step 3: 写 service 单测（不起真实网络）**

```java
@Test void open_落PENDING_且expectedFileSet含内容哈希() {}
@Test void markCommitted_写入sha且state为COMMITTED() {}
@Test void markFailed_RETRYABLE与TERMINAL区分() {}
@Test void claimForRecovery_并发两次_只有一次成功() {}  // 第二次 attempt 已变，返回 0
@Test void findStale_只返回超时的SENDING() {}
```

- [ ] **Step 4: 跑测试确认失败**

Run: `bash ../tmp/compile.sh test -Dtest=PublishOutboxServiceTest`
Expected: FAIL —— 类不存在

- [ ] **Step 5: 实现 service**

`open()` 用 `TransactionTemplate` 包裹（单独一个 `TransactionTemplate`，`PROPAGATION_REQUIRES_NEW`，与 `failureTx` 并列）。`contentSha256` 用 `java.security.MessageDigest.getInstance("SHA-256")` 对 `content.getBytes(UTF_8)` 计算，十六进制小写。

- [ ] **Step 6: 跑测试确认通过**

Run: `bash ../tmp/compile.sh test -Dtest=PublishOutboxServiceTest`
Expected: PASS

- [ ] **Step 7: 拆 `runOne` 的提交段为四段式**

`:286-330` 改为 spec §3.3 的顺序：

```
事务1：写 outbox 行（PENDING）+ task 状态推进 → 提交
事务外：createBranch（幂等，node==null 走 getBranch 回查）
事务2：outbox.step=BRANCH_READY，state=SENDING，attempt+1 → 提交
事务外：commitFiles(...)                    ← 只在这里做外部 HTTP
事务3：成功 → COMMITTED + commit_sha；失败 → 按 3.4 分类 → 提交
事务外：createMergeRequest(...)
事务4：step=MR_CREATED + mr_iid/mr_url
```

**关键约束（必须写进代码注释）**：事务 2 必须先于事务外调用提交完成。这样进程在 HTTP 中途崩掉，库里留下 `SENDING`，恢复任务就知道「这一次的状态不知道」。

失败分类（spec §3.4 方向 B）：
- 网络异常 / 超时 / 5xx / 429 → `FAILED_RETRYABLE` + `next_retry_at`
- 401/403 / 400（文件冲突、路径非法）→ `FAILED_TERMINAL`，不自动重试

- [ ] **Step 8: 断言 `runOne` 期间没有打开的数据库事务**

```java
@Test
void runOne_执行期间不持有数据库事务() {
    // 用 TransactionSynchronizationManager.isActualTransactionActive() 在提交器桩里断言为 false
}
```

- [ ] **Step 9: 跑全量**

Run: `bash ../tmp/run-full-tests.sh`
Expected: `Failures: 0, Errors: 0`；`PlatformGenCoordinatorTest` / `PlatformGenCommitGuardTest` / `PlatformGenFailureTraceTest` 全绿（这三个原有的测试会因事务拆分而需要少量调整——若它们依赖「事务内抛异常则回滚」的语义，改为断言失败分类而不是回滚）

- [ ] **Step 10: 提交**

```bash
git add backend/src/main/resources/db/migration/V25__codegen_publish_outbox.sql \
        backend/src/main/java/com/bank/aird/entity/CodegenPublishOutbox.java \
        backend/src/main/java/com/bank/aird/repository/CodegenPublishOutboxRepository.java \
        backend/src/main/java/com/bank/aird/service/codegen/PublishOutboxService.java \
        backend/src/main/java/com/bank/aird/service/codegen/PlatformGenCoordinator.java \
        backend/src/test/java/com/bank/aird/service/codegen/PublishOutboxServiceTest.java
git commit -m "refactor(codegen): 拆开数据库行与仓库提交，用 outbox 承载跨系统一致性

两者不属于同一个事务，GitLab 也不提供事务接口，任何「@Transactional 里做
HTTP」的写法都只是把网络关在事务里：事务开到方法返回，全程持连接和行锁；
回滚时远端已经建好的分支和 commit 不会跟着回滚，DB 里却什么都没留下。

outbox 把「我要提交什么」（含内容哈希）先变成库里可反复读取的事实，
再去做外部调用。任何一侧出问题都能靠这条事实重建现场，不靠猜。"
```

---

### Task 4: 恢复任务（先回查，后重投）

**Files:**
- Create: `backend/src/main/java/com/bank/aird/service/codegen/PublishRecoveryJob.java`
- Modify: `backend/src/main/java/com/bank/aird/enums/CodeGenStatus.java`（加 `COMMIT_UNCONFIRMED`）
- Test: `backend/src/test/java/com/bank/aird/service/codegen/PublishRecoveryJobTest.java`（新建）

**Interfaces:**
- Consumes: `PublishOutboxService.findStale/claimForRecovery/markCommitted/markFailed`；`GitLabSyncService.getCommit`（PR #5 已支持 GitHub 与 GitLab 两侧）
- Produces: 无对外接口；`@Scheduled` 方法 `recover()`

- [ ] **Step 1: 加 `COMMIT_UNCONFIRMED` 状态**

`CodeGenStatus` 加 `COMMIT_UNCONFIRMED("提交待核对")`。**不要**放进任何「成功态」列表；检查 `CodeGenStatus` 里所有 `isSuccess` / `isTerminal` 之类的判定方法，确认新状态落在「需人工处理」那一侧。

- [ ] **Step 2: 写恢复任务测试**

```java
@Test void 回查一致_认领为COMMITTED_且不调提交接口() {}
@Test void 回查不一致_标FAILED_TERMINAL_不重投() {}
@Test void 分支为空_走重试() {}
@Test void 只处理超时的SENDING_不碰刚写入的() {}
@Test void 乐观锁_并发处理同一行只有一次成功() {}
```

- [ ] **Step 3: 跑测试确认失败** → FAIL（类不存在）

- [ ] **Step 4: 实现 `PublishRecoveryJob`**

照 `MrApprovalPoller.java:58-62` 的 `@Scheduled(initialDelayString=..., fixedDelayString="#{@...Config.pollIntervalMs()}")` 范式。逻辑：

  - 取 `findStale(now - 超时阈值)`，状态限 `SENDING` / `UNKNOWN`
  - 逐行 `claimForRecovery(id, attempt)`，返回 0 就跳过
  - **先回查**：按 `branch_name` 取该分支当前 HEAD 的 commit，取文件列表与内容哈希，与 `expected_file_set` 逐项比对
  - 完全一致 → `markCommitted(sha)` + task 推进 `PUSHED` + 记审计（复用 `AuditLogService.logRequiresNew`）
  - 不一致 → `markFailed(FAILED_TERMINAL, "分支内容与预期不符，需人工核对")`，**不重投**
  - 分支上什么都没有 → 退回 `FAILED_RETRYABLE`，走重投

- [ ] **Step 5: 手动触发接口**

`CodeGenController` 加 `POST /api/v1/code-gen/tasks/{id}/verify-commit`，调同一个回查逻辑。**回查结果不允许直接改成「通过」而不写留痕**——认领必须落一条审计，记录回查到的 sha 与比对结论。

- [ ] **Step 6: 跑全量** → `Failures: 0, Errors: 0`

- [ ] **Step 7: 提交**

```bash
git commit -m "feat(codegen): 提交待核对状态的恢复任务（先回查内容哈希，再决定重投）

「提交成功但不知道成功了」是 HTTP 超时的经典两难。重投会造出第二个 commit，
所以恢复路径必须能凭内容哈希认出「那次提交就是我的」。认领要落审计，
不能靠点一下按钮把状态改成通过。"
```

---

### Task 5: 把模板输入换成模型真实产物

**这一步才真正打通。它必须排在 0～4 之后**：没有路径闸门、没有 outbox、没有恢复路径，换输入等于把「空壳」换成「可能半截」的东西。

**Files:**
- Create: `backend/src/main/java/com/bank/aird/service/codegen/ModelArtifactAdapter.java`
- Modify: `backend/src/main/java/com/bank/aird/service/codegen/PlatformGenCoordinator.java:254`、`:459-480`
- Modify: `backend/src/main/java/com/bank/aird/ai/AiStagePolicy.java:66-71`
- Test: `backend/src/test/java/com/bank/aird/service/codegen/ModelArtifactAdapterTest.java`（新建）
- Test: `backend/src/test/java/com/bank/aird/service/codegen/PlatformGenRealInputTest.java`（新建）

**Interfaces:**
- Consumes: `AiGateway.fileResults(AiCallContext ctx, Requirement requirement, UserStory story, MergedStageEnum stage, int round, boolean forceBlockFile)` → `AiResult<List<Map<String,Object>>>`，每项含 `fileName`/`content`/`changeType`/`storyRefs`/`taskRefs`；`ModelFilePathGate.validate(...)`
- Produces:
  ```java
  @Component
  public class ModelArtifactAdapter {
      /** 模型 files[] → GenArtifact；任一路径不可信则抛 ArtifactGateBlockedException（含全部 rejected，供页面展示）。 */
      public List<GenArtifact> adapt(List<Map<String, Object>> files);
  }
  public class ArtifactGateBlockedException extends BusinessException {
      public List<ModelFilePathGate.Rejection> rejected();
      public int totalFiles();
      public Long skillRunId();   // 供页面提示「模型输出已保存在执行留痕 <id>」
  }
  ```

- [ ] **Step 1: 写 adapter 测试**

```java
@Test void 全部路径可信_产出等量GenArtifact() {}
@Test void 一个路径不可信_抛异常且异常里带全部rejected() {}
@Test void 空files_抛异常_说明模型未产出文件() {}
@Test void content为空的文件_拒() {}
@Test void changeType透传到GenArtifact() {}
@Test void exit时content逐字保留_不做任何trim或改写() {}
```

- [ ] **Step 2: 跑测试确认失败** → FAIL

- [ ] **Step 3: 实现 `ModelArtifactAdapter`**

按 `fileName → path` 取路径（与 `SkillOutputAdapter.normalizeFileNames:178-188` 同顺序），但**不**接受 `unknown-<i>` 兜底——若走完 `fileName`/`path` 都没有，直接进 `rejected`，理由写「模型未给出文件路径」。`content` 逐字保留。

- [ ] **Step 4: `PlatformGenCoordinator:254` 改调用**

```java
List<GenArtifact> artifacts = generateArtifacts(repo, hits);   // 旧
```
改为：先取本需求下的故事（`UserStory`，用 `UserStoryRepository.findByRequirementId`），对每个故事调 `aiGateway.fileResults(...)`；用 `ModelArtifactAdapter.adapt` 转换；`ArtifactGateBlockedException` → 记 `CODEGEN_PATH_BLOCKED` 审计 + `markTaskFailed` + 抛出（页面文案见 spec §4.1 第 4 行）。

**同时改** `:297-298` 的 `SkillMeta`：从 `("code_generate","1.0.0","template-local")` 换成真实 `skillMeta.model()` / 版本 / 实际模型名（`AiResult.meta()` 里有）。**这一条不改就是提交元数据说谎**——spec §6 第 5 步明确要求。

- [ ] **Step 5: `AiStagePolicy.REAL_STAGES` 加 `CODE_GENERATE`**

`SkillStageEnum.CODE_GENERATE` 加入名单。**同时确认** `AiGatewayRouter:102` 的注释与行为一致（⑤⑥⑦ 现在走真实），以及 `AiStagePolicy:12` 那条「徽标与行为必然不一致」的注释是否还成立——若不成立，改掉注释，不要留下过时的自我批评。

- [ ] **Step 6: 写 `PlatformGenRealInputTest`**

```java
@Test void 模型产出3个可信文件_全部进CommitBlob() {}
@Test void 模型产出含unknown0_阻断且仓库零调用() {}      // 用 Mockito verifyNoInteractions 断言 commitFiles 未被调用
@Test void 模型调用失败_不提交且任务标FAILED() {}
@Test void commitMessage的模型名与AiResult_meta一致() {}
```

- [ ] **Step 7: 跑全量** → `Failures: 0, Errors: 0`

- [ ] **Step 8: 真模型冒烟（不进 CI，人工执行）**

在 8080 上配好 `deepseek-flash`，建一条需求推到 ⑤，确认：

  - 仓库分支上的文件路径与 outbox 的 `expected_file_set` 一一对应（数量、路径、
    内容 SHA-256），用 `POST /api/v1/code-gen/tasks/{id}/verify-commit` 返回
    `{"outcome":"CLAIMED"}` 作为机器判据，再抽查分支上两个文件的真实内容。

    > **判据修正（2026-11-14，后端核实后拍板）**：原文写的是「与 `artifact_result`
    > 记录一一对应」，**这条永远对不上**。`PlatformGenCoordinator` 整个
    > `service/codegen` 包对 `artifact_result` 零引用，唯一写它的是
    > `AutoLoopOrchestrator:121`。8080 上发 ⑤ 走 `POST /api/v1/code-gen/tasks`，
    > 产物只进 outbox（`expectedFileSet`，每项 `{path, contentSha256, action}`）
    > 和 GitLab，不进 `artifact_result`——两个东西分属两条互不相通的路径。
    > 真实可验的等价物是 outbox 的 `expected_file_set` + `verify-commit` 的
    > SHA-256 逐文件比对。若将来要验 AutoLoop 路径，另立一条判据，不要混。

  - 若模型返回 `unknown-<i>` → 页面显示阻断、仓库零改动、留痕里能查到原文
  - 提交 message 里的模型名与 `/api/v1/ai/runtime-status` 报的模型一致

- [ ] **Step 9: 提交**

```bash
git commit -m "feat(codegen): ⑤ 提交进仓库的改成模型真实产物，不再是空方法体

原来 generateArtifacts 是确定性拼装：包名取 RAG 首命中、类名后缀取 repoKey
哈希、方法体是空的 execute(){}，全程无模型调用。用户点「提交代码」，
进仓库的是空壳，而页面说「平台自动生成」。

换输入的同时把 SkillMeta 的模型名从 template-local 换成真实值——
不改就是提交元数据说谎。"
```

---

### Task 6: ⑧ 门禁表格所有权还给平台

**不能晚于 Task 5 发布。** 一旦 ⑤ 变真实而 ⑧ 的表格仍由模型自己写，就是「真代码 + 可能假的测试结论」，比全演示更糟。

**Files:**
- Create: `backend/src/main/java/com/bank/aird/service/codegen/TestReportComposer.java`
- Modify: `backend/src/main/java/com/bank/aird/ai/RealAiGateway.java:345-365`
- Test: `backend/src/test/java/com/bank/aird/service/codegen/TestReportComposerTest.java`（新建）

**Interfaces:**
- Consumes: `CoverageSample`（`collected` + `percent`）；`MockAiService` 的门禁判定逻辑（`:336-371`，含三态 `PASS`/`FAIL`/`NOT_VERIFIED`）
- Produces:
  ```java
  @Component
  public class TestReportComposer {
      /** 平台渲染门禁表格（数值与结论由平台算），模型只提供叙述段落。 */
      public String compose(String platformGateTable, String modelNarrative);
  }
  ```

- [ ] **Step 1: 写测试**

```java
@Test void 传入全0_模型说全部达标_最终结论仍为未达标() {}
@Test void 表格数值逐项等于传入值() {}
@Test void 未采集项渲染为「未采集（未验证）」_不显示0() {}
@Test void 模型叙述里若含markdown表格_被剥离或降级为引用() {}
@Test void 模型叙述为空_报告仍有完整门禁表格() {}
```

- [ ] **Step 2: 跑测试确认失败** → FAIL

- [ ] **Step 3: 实现 `TestReportComposer`**

门禁表格由平台按 `MockAiService` 同样的阈值逻辑渲染（**把那段判定抽成公共方法，两处共用一份真值来源**，不要复制）。模型叙述里的 Markdown 表格必须处理——最简单可靠的做法是把叙述里的 `|...|` 行转义或降级为纯文本引用，避免出现两张互相矛盾的表格。

- [ ] **Step 4: 改 `RealAiGateway.testReport:345-365`**

当前实现是「把覆盖率塞进 prompt → 把模型写的 Markdown 原样当报告」。改为：平台先算好表格 → prompt 里让模型只写概述/风险/建议/未覆盖项 → 返回时用 `TestReportComposer.compose(平台表格, 模型叙述)` 组装。

- [ ] **Step 5: 跑全量** → `Failures: 0, Errors: 0`

- [ ] **Step 6: 提交**

```bash
git commit -m "fix(report): ⑧ 门禁表格由平台渲染，模型只写叙述

原来 testReport 把聚合出的覆盖率当文本塞进 prompt，然后把模型写的 Markdown
原样当报告——门禁表格是模型自由发挥的。传入 0%，模型照样能写出一张「全部
达标」的表，平台照发。这是当前代码里真实存在的伪造结论通道。

改法：平台自己渲染表格（阈值逻辑与 Mock 共用一份实现），模型只负责叙述。"
```

---

### Task 7（@前端 认领）: 新状态与新文案的界面呈现

**Files:**
- Modify: `frontend/src/pages/detail/CodeGenStagePanel.tsx`
- Modify: `frontend/src/pages/detail/LocalBranchRegisterPanel.tsx`
- Test: `frontend/scripts/codegen-status-copy-contract.test.mjs`（新建，照 `identity-claim-contract.test.mjs` 的范式）

**Interfaces:**
- Consumes: `GET /api/v1/code-gen/tasks`（返回含 `status`）；`POST /api/v1/code-gen/tasks/{id}/verify-commit`（Task 4 新增）
- Produces: 无（纯展示）

- [ ] **Step 1: 写契约测试**

断言四种情形各自的文案与颜色，**核心断言是「没有 commitSha 时不得出现任何成功视觉元素」**：

```js
// COMMIT_UNCONFIRMED + sha=null  → 文案含「不代表失败，也不代表成功」，颜色非绿，无对勾
// GENERATED + errorMessage       → 文案含「仓库内容未改变」，含重试入口
// FAILED + 路径阻断             → 文案含「已停止提交，仓库未做任何改动」+ 留痕 id
// PUSHED + sha 存在             → 才可以出现「已推送」
```

- [ ] **Step 2: 跑测试确认失败**

Run: `PATH=/c/Users/winc2/Documents/deepseek-harness/default-workspace/tools/node-v20.18.1-win-x64:$PATH node frontend/scripts/codegen-status-copy-contract.test.mjs`
Expected: FAIL

- [ ] **Step 3: 实现**

按 spec §4.1 的五条文案逐字实现（那是可以直接用的客户文案）。`COMMIT_UNCONFIRMED` 那一档要带「核对提交」按钮，点击调 `verify-commit`。

- [ ] **Step 4: 跑测试确认通过** → PASS

- [ ] **Step 5: 浏览器实测**

8080（被占则 8081）实跑，量测 1920 与 2560 两档布局，确认新状态卡片不破坏布局、文案不截断。

- [ ] **Step 6: 提交**

```bash
git commit -m "fix(frontend): 提交待核对等新状态的文案与呈现

红线：没有 commit_sha 就不许出现任何表示成功的视觉元素。
「提交待核对」的真实语义是「不知道」，文案就要说不知道，
不能用「部分成功」「基本完成」这类含糊词。"
```

---

## 执行顺序与依赖

```
Task 0 ─┐
Task 1 ─┼─→ Task 2 ─→ Task 3 ─→ Task 4 ─→ Task 5 ─→ Task 6
        │                                  （6 不能晚于 5）
Task 7 ─┘（依赖 4 的接口，可与 5 并行）
```

- **Task 0 / 1 可立即并行**，互不依赖，也不依赖打通。
- **Task 2 依赖 1**（闸门先有，推断才有意义）。
- **Task 3 依赖 2**（outbox 记录的是已校验过的文件集）。
- **Task 4 依赖 3**。
- **Task 5 依赖 0～4 全部**。
- **Task 7 依赖 4**（接口），可在 5 之前完成。

## 自检结果

- **Spec 覆盖**：§2 输入替换 → Task 1/2/5；§3 事务与 outbox → Task 3；§3.4 两个方向残留状态 → Task 3/4；§4 失败文案 → Task 7；§5 ⑧ 去伪造 → Task 6；§6 第 0 步 → Task 0。无遗漏。
- **Spec §7 未验证清单**有两条会影响实现：①GitLab Commits API 多文件提交的原子性（Task 3 假设原子，若实际允许部分成功，对账单位要改成逐文件）②回查接口能否给出完整文件内容而非 diff（Task 4 的回查实现依赖这条；若不能，改为「按 commit 的 tree + blobs 逐文件取」，方案不变但实现路径不同）。**Task 4 开工前必须先验证 ②**。
- **类型一致性**：`OutboxFile` / `GateFile` 两个 record 名字不同是刻意的——前者是待提交快照（含哈希），后者是闸门输入。`ModelArtifactAdapter` 产出的 `GenArtifact` 复用 `PlatformGenCoordinator:489` 现有 record。
