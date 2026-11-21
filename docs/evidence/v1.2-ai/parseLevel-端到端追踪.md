# parseLevel 端到端追踪：从被算出来的那一行，到用户看见的那一格

**追踪基线**：`git rev-parse HEAD` = `154947d721241b65077050db82a5b6ffc0e0b993`（分支 `main`）

**为什么要做这件事**：今天收口的九处同型缺陷，位置全在「值算出来 → 传下去 → 落库/渲染」这条链的**中段或末段**。
没有一处在**第一段**（值被算出来、交给下游的那一刻）。也就是说一直在补下游，从没检查过上游有没有
把所有算出来的东西交出来。本文挑一个字段端到端走完，逐跳回答同一个问题：

> **这一跳如果拿到 `null` / 缺失键，它会变成什么？**

变成 `null` 是保留；变成 `false` / `0` / `"UNKNOWN"` / 某个默认值是压平。压平要说出是哪一个，
并且判断它是缺陷还是正解。判据不是「有没有压」，是「**这个字段的三态在该位置是否承载不同语义**」。

---

## 一、追踪对象与路线

字段：`parseLevel`（解析命中级别 L1~L5）+ 它的状态位 `parseLevelState`（`APPLIED` / `NOT_APPLICABLE` / `UNKNOWN`）。

11 跳：

| # | 位置 | 职责 |
|---|---|---|
| 1 | `backend/src/main/java/com/bank/aird/service/parse/ResilientJsonParser.java:84-123` | 算出 `level` |
| 2 | `backend/src/main/java/com/bank/aird/service/parse/AiStructuredOutputService.java:112-114`、`:144-146` | 装进 `StageParseResult` |
| 3 | `backend/src/main/java/com/bank/aird/ai/RealAiGateway.java:125`（及 `:139`/`:174`/`:214`/`:246`/`:300`/`:314`/`:389`） | 传给 `recordSuccess` |
| 4 | `backend/src/main/java/com/bank/aird/ai/RealAiGateway.java:486-488` | 写进 `extra` 映射，或**不写这个键** |
| 5 | `backend/src/main/java/com/bank/aird/ai/AiRunRecorder.java:102-108` | 归一化 + 落 `parse_level` + 推 `parse_level_state` |
| 6 | `backend/src/main/resources/db/migration/V13__ai_parse_quality.sql:9`、`V29__ai_parse_level_state.sql:53` | 两列 |
| 7 | `backend/src/main/java/com/bank/aird/ai/AiRunQueryService.java:173`、`:210` | 读出并装 VO |
| 8 | `backend/src/main/java/com/bank/aird/dto/ai/AiExecutionVO.java:34-35` | 对外契约 |
| 9 | `frontend/src/api/ai.ts:70`、`:76` | 前端类型 |
| 10 | `frontend/src/utils/specPreReview.ts:895-929`（`toParseLevel`）、`:69-72`（`parseLevelLabel`） | 归一 + 出文案（唯一出口） |
| 11 | `frontend/src/pages/detail/SpecPreReviewPanel.tsx:282`、`:419` | 渲染 |

---

## 二、逐跳

### 第 1 跳 · 算出来（`ResilientJsonParser.java:84`）

```java
int level = LEVEL_UNRESOLVED;
```

**拿到 null 会变成什么**：`rawOutput` 为 null 时先 `String json = rawOutput == null ? "" : rawOutput;`（`:85`），
随后 L1~L4 全部 `binds` 不成立，`level` 保持初值 `LEVEL_UNRESOLVED`（= 5）。最后
`:123 return new ParsedJson(json, level, degraded, needsHuman);`——`level` 是**原始 `int`**，
**永不为 null**。

**判断：这一跳是干净的。** 它不产生 null，只有 1~5 五个值。而且 L5 是一件真事
（`:50` 注释「全部失败 → 转人工校验（保留原文）」），不是「没算出来」的占位——
把它压成 null 反而是错的。**「不知道」在这一跳根本不存在**，它是从下游（写的人没说）才开始有的。

> 附带确认：`AiJsonParser.java:33` 的 `ParsedJson(String json, int level, boolean degraded, Boolean needsHumanConfirm)`
> 里只有 `needsHumanConfirm` 是三态；`level` 和 `degraded` 都是原始类型。这不是疏漏——它们在这一层确实恒有值。

---

### 第 2 跳 · 装进 `StageParseResult`（`AiStructuredOutputService.java:112-114`）

```java
return new StageParseResult<>(value, outcome.parsed().json(), outcome.parsed().level(),
        outcome.parsed().degraded(), outcome.parsed().needsHumanConfirm(), outcome.retried(),
        outcome.costMs());
```

`StageParseResult` 的形参表（`:258-265`）：

```java
public record StageParseResult<T>(T value, String json, int level, boolean degraded,
                                  Boolean needsHumanConfirm, boolean retried, long costMs)
```

**拿到 null 会变成什么**：`outcome.parsed().level()` 是 `int`，装进 `int level`，**不会变**。
`needsHumanConfirm` 这一格是 `Boolean`——今天早上刚改的（原先是 `boolean`，上游三态到此被自动拆箱压回两态）。

**判断：`level` 这一跳是干净的**（`int` → `int`，结构上装不下 null）。
**但同一行的 `degraded` 是压平的**，见 §三·发现二。

---

### 第 3 跳 · 交给 `recordSuccess`（`RealAiGateway.java:125`）

```java
Long runId = recordSuccess(ctx, out, parsed.level(), parsed.needsHumanConfirm(), parsed.retried());
```

七个调用点分两类：

| 调用点 | 第三个实参 | 语义 |
|---|---|---|
| `:125` ①、`:174` ③、`:246` ④、`:300`/`:314` ⑤⑥⑦ | `parsed.level()` | 真跑了解析链，恒有值 |
| `:139` ②、`:214` ④的结构化适配分支、`:389` ⑪ | `null` | **写的人明确知道**这条路径没有解析链 |

**拿到 null 会变成什么**：原样传下去，`null` 仍是 `null`，**没有被压平**。

`:136-138` 的注释把这件事说清了：

```java
// ② 是纯 Markdown 长文，不经分级解析链：没有级别、也没有修复重试可记。
// 传 null 而不是 0：0 从来不是合法级别，它过去只用来冒充「没级别」，
// 结果「没走解析链」和「解析出 L0」在库里长一个样。null 才是这句话的真话。
```

**判断：这一跳是干净的，而且是这条链上唯一被反绕过的地方**（原先 ④ 写死 `1`，②⑪ 写死 `0`）。

---

### 第 4 跳 · 写进 `extra`（`RealAiGateway.java:486-488`）

```java
if (parseLevel != null) {
    extra.put("parseLevel", parseLevel);
}
```

**拿到 null 会变成什么**：**键不落**。这是这套三态设计的核心约定：

```java
// 三态一律「知道才写」：键缺失 = 不知道，与 false/null 的显式取值是两件事。
// 之前 parseLevel 与 needsHumanConfirm 都是无条件写，于是 ④ 的假 1 和真 L1
// 在留痕里无法区分；守卫比默认值诚实。
```

**判断：这一跳是干净的。**（`:489-491` 的 `needsHumanConfirm`、`:493-495` 的 `retried` 同一套守卫。）

---

### 第 5 跳 · 归一化 + 落库 + 推状态（`AiRunRecorder.java:102-108`）★ 本跳有发现

```java
Integer parseLevel = intOrNull(extra == null ? null : extra.get(PARSE_LEVEL_KEY));
row.setParseLevel(parseLevel);
// ...
row.setParseLevelState(AiThreeState.parseStateOfSuccess(parseLevel));
```

`intOrNull`（`:352-379`）不是「取个整数」那么简单，它是一次**判可信**：

```java
if (raw instanceof Number number) {
    double value = number.doubleValue();
    if (Double.isNaN(value) || Double.isInfinite(value) || value != Math.rint(value)) {
        return null;          // 2.5 → null
    }
    ...
}
if (raw instanceof CharSequence text) {
    try { return Integer.valueOf(trimmed); }
    catch (NumberFormatException notANumber) { return null; }   // "L3" → null
}
return null;                  // 布尔 → null
```

于是 `parseLevel` 这个 `null` **有两个互不相同的来源**：

- **A**：`extra` 里根本没有这个键（②⑪④，写的人明确知道没有解析链）
- **B**：键在，但值不可信（`"L3"` / `2.5` / `true` / 空白串），归一化后是 `null`

而下一行把它们合流了：

```java
public static String parseStateOfSuccess(Integer parseLevel) {   // AiThreeState.java:34-36
    return parseLevel != null ? APPLIED : NOT_APPLICABLE;
}
```

**拿到 null 会变成什么**：**`NOT_APPLICABLE`**。

**这是压平，而且落在错的一档。** `NOT_APPLICABLE` 的语义是「该阶段根本没有解析链——**写的人明确知道**」
（`AiThreeState.java:21-22`）。来源 B 恰恰相反：解析链跑了、值也给了，只是读不懂。它应当是 `UNKNOWN`。

更麻烦的是这个压平**会沿着状态位继续往下走**：

- 读侧门禁 `AiRunQueryService.java:87-93`：`NOT_APPLICABLE` → `return Boolean.FALSE`（**不拦**）；
  `UNKNOWN` → `return Boolean.TRUE`（拦）。同一行数据，因为贴错了一个状态位，从「拦」变成「放行」。
- 库级对账 `backend/src/test/java/com/bank/aird/db/ParseLevelStateReconciliationTest.java` 只查
  `parse_level IS NOT NULL AND parse_level_state IS NULL`——本缺陷是 `parse_level IS NULL` 且 state **非** NULL，
  **这条判据抓不到**。
- 现有的 `AiRunRecorderResultJsonSourceTest` 正好构造了这三个输入（`"L3"` / `2.5` / `true`），
  但它只断言了**两列**：`assertNull(row.getParseLevel())` + JSON 里没有这个键。
  **第三列 `parseLevelState` 一次都没断言**——`dirtyStringAppearsInNeitherColumnNorJson`（`:94`）名字里的
  「neither」说的是「列」和「JSON」，不含状态位。

**这一跳的形状和今天早上那个 `confirmStateOf(Boolean)` 一模一样**：函数签名里拿不到区分两个 `null` 所需的事实，
于是最省事的一支把「不知道」答成了「不适用」。当时的处置是**把前提挪进签名**，不是加注释提醒。

**修复方向（不从代码上动手，只给形状）**：`AiRunRecorder` 手里就有那个事实——`extra.get(PARSE_LEVEL_KEY)`
到底是 `null`（键缺失）还是非 `null`（键在但不可信）。所以调用点能自己分流，不需要改 `parseStateOfSuccess` 的签名：

```java
Object rawLevel = extra == null ? null : extra.get(PARSE_LEVEL_KEY);
Integer parseLevel = intOrNull(rawLevel);
row.setParseLevel(parseLevel);
row.setParseLevelState(parseLevel == null && rawLevel != null
        ? AiThreeState.UNKNOWN                        // 键在、值不可信 = 不知道
        : AiThreeState.parseStateOfSuccess(parseLevel));
```

**诚实标注证据强度**：以上是**读代码**得出的结论，未实跑（本次是纯读任务，不新增测试文件）。
可复现的最小验证：在 `AiRunRecorderResultJsonSourceTest:94` 那个用例里补一行
`assertEquals("UNKNOWN", row.getParseLevelState())`，今天应当红在 `expected: <UNKNOWN> but was: <NOT_APPLICABLE>`。

**今天是可达的吗**：不是。生产上 `extra.put("parseLevel", ...)` 只有 `RealAiGateway.java:487` 一处，
实参是 `Integer`（`parsed.level()` 恒有值，或调用方显式传 `null`——那时守卫 `:486` 直接跳过，键都不落）。
所以**今天没有任何一条生产路径会走进来源 B**。这是一个**潜伏的洞，不是正在发作的缺陷**：
一旦有人给 `extra` 加一个新来源（或新增一个写入方直接塞字符串），错的就是「不适用」而不是报错，
而它比报错难查得多。

**判断：这一跳是缺陷位，但当前不可达。**

**处置（2026-11-21 已修，`a37df8f`）**：修法不是「调用点分流」而是**把事实挪进签名**——
新增 `AiThreeState.parseStateOfSuccessValue(Object rawValue, Integer normalizedLevel)`，
要求调用方把归一化**之前**的原始值一起交进来。理由与 `confirmStateOf(Object, String)` 同源：
只给归一后的 `null`，被调函数永远分不出来路；补注释救不了，因为「今天恰好只有 Integer」
靠的是调用点集合，而集合会变。原 `parseStateOfSuccess(Integer)` 保留——另两个调用点
（`SpecDocService:138`、`ParseQualityRecorder:87`）拿到的本来就是 `Integer` 形参或 `parsed.level()`
的 `int`，没有「键在值读不懂」这一档。

判据是**两条反向**：脏值（`"L3"` / `2.5` / `true`）必须 `UNKNOWN`，键缺失必须仍是
`NOT_APPLICABLE`。只测前一条的话，把方法改成恒 `UNKNOWN` 也能过——那是把「明确知道不适用」
诬成「不知道」，同样是假话。实测：改前 `Tests run: 14, Failures: 3`（三条
`expected: <UNKNOWN> but was: <NOT_APPLICABLE>`）、改后 14/0；变异恒 `NOT_APPLICABLE`
→ 同样三条红，还原 sha256 一致、`MUTANT` 全仓 0；全量 **1020/0/0/6 skipped**。

---

### 第 6 跳 · 两列（`V13__ai_parse_quality.sql:9`、`V29__ai_parse_level_state.sql:53`）

```sql
ALTER TABLE skill_execution_log ADD COLUMN parse_level INT;
```

```sql
ALTER TABLE skill_execution_log ADD COLUMN parse_level_state VARCHAR(16);
```

实体侧 `SkillExecutionLog.java:57-69`：`@Column(name = "parse_level") private Integer parseLevel;`、
`@Column(name = "parse_level_state", length = 16) private String parseLevelState;`——**两列都可空、无默认值**。

**拿到 null 会变成什么**：`NULL` 原样落库，没有被任何 `NOT NULL` / `DEFAULT` 改写。

**判断：这一跳是干净的。** V29 的取舍写在迁移注释里（`:41-45`）：三态里「不知道」是合法取值，
「没人写」不是；给默认值会让两者长得一样。历史行**一律回填 `UNKNOWN`**（`V29:56`）而不是按 `parse_level`
反推 `APPLIED`，理由是同一条迁移注释 `:47-52`——历史上有三类值（真实级别、②⑪ 写死的 `0`、④ 写死的假 `1`），
其中假 `1` 与真 L1 字节级相同，任何按值反推都会凭空升级出一批从未被解析过的 L1。
**这是上游对「不能凭值反推状态」的一次正确执行**，与本文字第 5 跳的发现是同一条原则。

---

### 第 7 跳 · 读出来装 VO（`AiRunQueryService.java:173`、`:210`）

```java
String parseLevelState = r.getParseLevelState();
```

```java
return new AiExecutionVO(r.getId(), r.getStage(), stageName, skillCode, skillVersion,
        r.getModelName(), r.getAiMode(), r.getExecStatus(), r.getParseLevel(), parseLevelState,
        needsHumanConfirm, needsHumanConfirmState, r.getLatencyMs(), r.getParseCostMs(),
        ...
```

**拿到 null 会变成什么**：**原样透传**。没有 `parseLevel == null ? 0 : parseLevel`，没有 `stateOf(...)` 兜底。

同一个方法对另外两个字段的处置可以印证这套纪律（`:181-191`）：

```java
// 写侧 @see RealAiGateway.java:494/:497 —— specVersion 与 retried 只在「知道」时才写键，
// 所以读侧也只能「有就转述、没有就 null」。补 0 / 补 false 都是替写的人编事实：
// specVersion=0 会显示成「评的是 v0」，retried=false 会显示成「确认没重试过」。
```

**判断：这一跳是干净的，而且它刻意什么都没做。** 这与 `needsHumanConfirm` 那一格形成对照——
那里有 `AiThreeState.confirmStateOf(flag, parseLevelState)` 做推导（`:174`），
因为「要不要拦」需要从两个事实推出来；而 `parseLevel` 不需要推导，它要么有值要么没有。

---

### 第 8 跳 · 对外契约（`AiExecutionVO.java:34-35`）

```java
Integer parseLevel,
String parseLevelState,
```

**拿到 null 会变成什么**：序列化成 `"parseLevel": null` / `"parseLevelState": null`。
查过 `backend/src/main/`：`NON_NULL` / `setSerializationInclusion` / `JsonInclude` **命中 0 处**，
`application.yml` 里也没有 `spring.jackson` 配置——没有全局空值过滤，字段**在 JSON 里存在，值为 null**。

这一点很重要：**「键在、值是 null」与「键不在」在同一条契约上是两件事**，前端能区分（见第 10 跳）。

**判断：这一跳是干净的。** 契约保持了三态（`Integer` / `String`，不是 `int` / 枚举 + 默认值），
这正是 `AiResult` 那次改动的要求（`AiResult.java:16`「这两个字段的可空性是**语义要求**，不是代码风格」）。

---

### 第 9 跳 · 前端类型（`frontend/src/api/ai.ts:70`、`:76`）

```ts
parseLevel?: number | null;
```

```ts
parseLevelState?: 'APPLIED' | 'NOT_APPLICABLE' | 'UNKNOWN' | null;
```

**拿到 null / 缺失键会变成什么**：类型上是 `number | null | undefined`——三种都与 `number` 不同，
**TypeScript 结构上不允许 `if (parseLevel)` 之外的地方静默把它当 0 用**（`0` 仍是 `number`，
所以真正危险的是运行时归一，落在下一跳）。同时 `undefined`（键缺失）与 `null`（键在、值是 null）
在类型上也被区分开了。

**判断：这一跳是干净的。**

---

### 第 10 跳 · 归一 + 出文案（`specPreReview.ts:895-929`）★ 本跳有发现（但结论是无害）

```ts
export function toParseLevel(raw: unknown, state?: unknown): number | null {
```

**拿到 null / 缺失键会变成什么**，按四支看：

| 输入 | 结果 | 判断 |
|---|---|---|
| `state === 'UNKNOWN'` 或 `'NOT_APPLICABLE'` | `null` | 保留。**状态位优先于取值，这是对的** |
| `raw == null` 或 `''` | `null` | 保留 |
| `typeof raw` 不是 number/string | `null` | 保留（挡住 `Number(true)`=1、`Number([3])`=3） |
| `raw` 是 `0` / `6` / `-1` / `2.5` | `null`（`:928 return n >= 1 && n <= 5 ? n : null;`） | 保留 |

`:890-893` 的注释说明了为什么不能用 `Number.isFinite(Number(raw))`：

```ts
// <p><b>不能用 {@code Number.isFinite(Number(raw))} 直接判</b>：`Number(null)` 与
// `Number('')` 都是 <b>0</b>，而 `Number.isFinite(0)` 为 true。后端明确返回 `null`
// （最典型的「我们确实不知道」）时会被算成 0，于是界面显示「降到 L0」——L0 在
// 解析链里根本不存在。0 也要当未知处理，不能当「第 0 档」。</p>
```

**发现**：`UNKNOWN` 与 `NOT_APPLICABLE` 在这一跳是**同一条分支**（`:910` `if (state === 'UNKNOWN' || state === 'NOT_APPLICABLE')`），
两者都归一成 `null`，最后都渲染成同一句「解析级别未记录」（`parseLevelLabel` `:69-72`）。

按 Chief 的判据「三态在该位置是否承载不同语义」——**这里承载，但压平是正解**：

- 这一跳的产物是**一个数字**（`number | null`），它无法表达「不适用」这个第三种含义。
  要区分就得把返回值改成对象或联合类型，而所有调用点（`AiExecutionsCard.tsx:166`、
  `ConfirmBar.tsx:94`、`useHumanConfirmFlag.ts:77`、`specPreReview.ts:996`）都在做
  `level === null ? 未知 : L${level}` 的二元渲染，改成三态要动五个消费点。
- **真正需要区分这两者的位置不在这一跳，而在 `resolveHumanConfirm`**（`:1202-1231`），
  那里就分了：`NOT_APPLICABLE` → `false`（「不需要」，正确的结构结论）、`UNKNOWN` → `null`（「不知道」，要暴露）。
  注释 `:1192-1196` 把这条分得很清楚。
- 而 `parseLevel` 这一支的压平**没有造成假话**：`NOT_APPLICABLE` 的行（②⑪④）显示「解析级别未记录」
  是诚实的（确实没记录，因为本就不该有）；`UNKNOWN` 的行显示同一句也是诚实的。
  两句话恰好相同，但两句都真——这不是「把不知道说成知道」。

**判断：这一跳是「压平，但是正解」**，理由如上（判据的第二支：三态在该位置只有一个输出有意义）。
**不建议改。** 顺带说明：`docs/design/v1.2-解析级别呈现规格.md` 是别人的未提交改动，本文未碰。

---

### 第 11 跳 · 渲染（`SpecPreReviewPanel.tsx:282`、`:419`）

```tsx
<Tooltip title={`解析链判定本次输出需人工核对（${result.parseLevelText}）`}>
```

```tsx
message={`本次意见${result.parseLevelText}，需人工核对后才能确认`}
```

两处都只读 `result.parseLevelText`，面板**不自己算级别**（`:283-284` 注释：
「级别文案由 utils 统一出（parseLevelText），面板不自己算 —— 同一个 null 原来 utils 算 0、这里算 5，
同一份数据两个答案」）。

**拿到 null 会变成什么**：不会拿到 null——`parseLevelText` 是 `string`（`:839`），
`parseLevelLabel` 已把 `null` 变成 `PARSE_LEVEL_UNKNOWN_TEXT`。面板看不到 null，也不需要处理它。

**判断：这一跳是干净的。** 它是「唯一出口」纪律的正确形态：**消费点只显示、不判断**。

---

## 三、沿途顺带发现的两个同型问题（都不是本次主线，但同属「第一段」）

### 发现二 · `degraded` 在成功路径上是硬写 FALSE，与同一文件里 `retried` 的处置相反

`AiRunRecorder.java:117-121`，**六行之内两种纪律**：

```java
// 修复重试：解析链真算出了 retried 的调用方会把它放进 extra，这里如实落库。
// 没放进来的（②⑪ 纯 Markdown、④ 的结构化适配分支）本来就没有解析链，
// 也就没有「重试过没有」这个事实——不写，落库就是 NULL；绝不在这里
// 硬写 Boolean.FALSE 冒充「我查过、确实没重试」。
Boolean retried = boolOrNull(extra == null ? null : extra.get("retried"));
if (retried != null) {
    row.setRetried(retried);
}
row.setDegraded(STATUS_DEGRADED.equals(status));       // ← :121
```

`STATUS_DEGRADED.equals(status)` 返回原始 `boolean`，自动装箱成 `Boolean`——**所以成功路径的
`degraded` 永远非 null**，只可能是 `TRUE` 或 `FALSE`。对 ②⑪④（无解析链）来说，`status` 是
`RealAiGateway.java:500-502` 算出来的 `STATUS_SUCCESS`（`parseLevel`/`needsHumanConfirm` 都是 null，
两个条件都不成立），于是 `degraded = FALSE` = 「查过、没降级」——**而这条路径压根没有「是否降级」这个事实**。

对照证据：
- 实体 `SkillExecutionLog.java:82-84` 自称三态：「是否降级（L3+，质量下降）。同样三态：`null` = 不知道。」
- `backend/src/main/resources/db/migration/V30__skill_execution_log_degraded_nullable.sql` 为了「失败路径压根没有这个事实」把列放开了 `NOT NULL`，
  但**只修了失败路径**（`writeFailureRow` 一次都没 `setDegraded`），成功路径的 ②⑪④ 分支没动。
- 同一方法里 `retried` 的注释逐字写明了正确做法（见上），`degraded` 却没照做。

**后果**：`degraded` 列在 ②⑪④ 行上是 `FALSE` 而不是 `NULL`；而 `UNKNOWN`/`FALSE` 在库里分不开了。
**当下无人受害**——`getDegraded()` 的生产读取点 = **0**（全仓只有
`backend/src/test/java/com/bank/aird/service/parse/ParseQualityRecorderTest.java:51` 一条断言读它）；
`stats()` 算 `degradedRatio` 用的是 `parseLevel >= 3`（`ParseQualityRecorder.java:160`），不读这一列。
**但这一列已经在 `docs/evidence/v1.2-ai/hardcoded-defaults-audit/三态字段×前端消费-五档清单.md:27`
被登记为「后端未暴露、前端 0 处消费」**，也就是说它一旦被接出去，第一个读到它的消费者拿到的
就是一批「查过、没降级」的假结论。

修复形状与发现一同源：`status` 能区分「真的没降级」与「没有降级这个概念」——但今天它区分不了，
因为 `STATUS_SUCCESS` 同时是「L1/L2 成功」和「②⑪④ 默认成功」的落点。要走通得让调用方把
`degraded` 也当三态传进 `extra`（与 `retried` 完全对称），而不是从 `status` 反推。
**成本显然比发现一大，且依赖打开这个字段的展示需求，不建议现在做。**

### 发现三 · `parse_cost_ms` 在主留痕行上恒为 null——**已登记，不是新发现**

`AiRunRecorder.java` 里 `grep -c setParseCostMs` = **0**，全仓唯一写入点是
`ParseQualityRecorder.java:90`；而 `RealAiGateway` 5 处 `parseStage` 全传 `recordQuality=false`，
所以生产上那唯一一条写入路径也不会被触发 → `AiExecutionVO.parseCostMs` 对真实调用**永远是 null**。

**这一条 `docs/evidence/v1.2-ai/hardcoded-defaults-audit/解析质量-观察点对照.md:43-46` 已原文记录过**：

> 「`ParseQualityRecorder.java:69` `setParseCostMs(parseCostMs)` 是全仓**唯一**写入 `parseCostMs` 的地方……
> 真实的 `AiRunRecorder` 主行**从不写这一列**……**但真实链路上这条永远是 null**，用户看到的是空。」

同文 `:78` 还给了修复形状（`RealAiGateway.recordSuccess` 加形参 + `parsed.costMs()` 透传）。
**不是新发现，本文只确认它仍然成立**（`parseCostMs` 的前端渲染点仍为 0 处）。

---

## 四、结论

**这条链上 11 跳里有 9 跳是干净的**，而且干净的方式值得记下来——三种不同形态：

1. **结构上装不下 null**（第 1、2 跳的 `int level`；第 11 跳的 `String parseLevelText`）。
   这不是「恰好安全」，是类型把可能性关掉了。
2. **有值就传、没值就不传**（第 3、4、7、8 跳）。null 从头到尾是 null，中间没有任何一处替它做主。
3. **消费点只显示、不判断**（第 11 跳）。归一与文案只在 `specPreReview.ts` 一处，面板不重算。

**1 跳是缺陷位（第 5 跳），当前不可达，已修（`a37df8f`）**：`parseStateOfSuccess` 分不出「没有这条链」
与「键在但值不可信」，后者被贴成 `NOT_APPLICABLE`。它与今天收口的 `confirmStateOf(Boolean)` 是同一种病——
**函数签名里缺了区分所需的事实**；修法也同源（把前提挪进签名：新增
`parseStateOfSuccessValue(Object rawValue, Integer normalizedLevel)`，调用方必须交原始值）。
**它不是正在发作的缺陷，是潜伏的洞**——今天生产上唯一写 `parseLevel` 的地方
（`RealAiGateway.java:487`）实参是 `Integer`，走不到「键在值读不懂」那一档。

**1 跳是压平但正解（第 10 跳）**：`UNKNOWN` 与 `NOT_APPLICABLE` 归一成同一个 `null`。
理由是这一跳的产物是一个数字，装不下第三种含义，而两句话恰好都真——**没有假话，只是不擅长**。

**关于「第一段」这个假设**：Chief 的假设是「九处缺陷都在中段或末段，我们来查上游有没有交出来」。
走完这一趟，**上游确实交出来了**——第 3、4 跳是全链最干净的两跳，而且是唯一被反绕过的地方
（④ 的假 `1`、②⑪ 的 `0` 都在这两跳被改成 null + 不落键）。
第一段的问题不在「没交出来」，而在**交出来之后、落库之前的那一次归一化**（第 5 跳）：
`intOrNull` 把「不可信」也收成了一个 null，于是下游拿到的两个 null 长得一样。
**这仍然是上游问题，但它发生在「归一」而不是「产出」**——这个区别值得记一句：
今天找到的十处缺陷，病灶都不是「值没算」，而是「值被算出来之后，在某一次转换里失去了它原本的区分度」。

---

## 五、复现命令（全部只读）

```bash
cd ai-rd-platform

# 基线
git rev-parse HEAD

# 第 1 跳：level 是原始 int，恒不为 null
grep -n "int level = LEVEL_UNRESOLVED\|return new ParsedJson" \
  backend/src/main/java/com/bank/aird/service/parse/ResilientJsonParser.java

# 第 2 跳：StageParseResult 的 level 是 int
sed -n '258,265p' backend/src/main/java/com/bank/aird/service/parse/AiStructuredOutputService.java

# 第 3 跳：七个调用点，三个传 null
grep -n "recordSuccess(ctx, out," backend/src/main/java/com/bank/aird/ai/RealAiGateway.java

# 第 4 跳：null 就不落键
sed -n '483,498p' backend/src/main/java/com/bank/aird/ai/RealAiGateway.java

# 第 5 跳（发现一）：两个 null 合流
sed -n '102,108p' backend/src/main/java/com/bank/aird/ai/AiRunRecorder.java
sed -n '34,36p' backend/src/main/java/com/bank/aird/ai/AiThreeState.java

# 第 5 跳旁证：现有测试只断言两列，没断言第三列
sed -n '92,123p' backend/src/test/java/com/bank/aird/ai/AiRunRecorderResultJsonSourceTest.java

# 库级对账抓不到这个形状
grep -n "parse_level IS NOT NULL" backend/src/test/java/com/bank/aird/db/ParseLevelStateReconciliationTest.java

# 第 6 跳：两列可空无默认
grep -n "parse_level" backend/src/main/resources/db/migration/V13__ai_parse_quality.sql
grep -n "parse_level_state" backend/src/main/resources/db/migration/V29__ai_parse_level_state.sql

# 第 7 跳：原样透传
sed -n '209,214p' backend/src/main/java/com/bank/aird/ai/AiRunQueryService.java

# 第 8 跳：没有全局空值过滤
grep -rn "NON_NULL\|setSerializationInclusion\|JsonInclude" backend/src/main/   # → 0

# 第 10 跳：两态同支
sed -n '910,912p' frontend/src/utils/specPreReview.ts

# 发现二：degraded 硬写 FALSE，与 retried 相反
sed -n '109,121p' backend/src/main/java/com/bank/aird/ai/AiRunRecorder.java
grep -rn "getDegraded()" backend/src/main/                                     # → 0
sed -n '27p' docs/evidence/v1.2-ai/hardcoded-defaults-audit/三态字段×前端消费-五档清单.md

# 发现三（已登记）：parseCostMs 主行不写
grep -c "setParseCostMs" backend/src/main/java/com/bank/aird/ai/AiRunRecorder.java  # → 0
grep -rn "setParseCostMs" backend/src/main/java                                     # → 只有 ParseQualityRecorder
sed -n '43,46p' docs/evidence/v1.2-ai/hardcoded-defaults-audit/解析质量-观察点对照.md
```

---

**本文没有修改任何代码、测试或前端文件。** 唯一的写操作是创建本文件。
