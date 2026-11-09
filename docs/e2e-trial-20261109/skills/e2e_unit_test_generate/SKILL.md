---
skillCode: e2e_unit_test_generate
name: E2E Java JUnit 单元测试生成
version: 1.0.0
stage: UNIT_TEST_GENERATE
description: 遵循项目现有 JUnit、AssertJ 与 Mockito 约定生成快速、确定、覆盖正常异常边界的单元测试
requiresExecution: false
humanGate: false
sourceUrl: https://raw.githubusercontent.com/github/awesome-copilot/main/skills/java-junit/SKILL.md
sourceType: 原生对口后平台适配
license: MIT
---

<!--
来源：github/awesome-copilot，skills/java-junit/SKILL.md。
原用途：编写、评审和修复 Java JUnit 5/6、AssertJ、Mockito 测试，属于原生单元测试 Skill。
适配点：保留先探测项目、不断言 mock、确定性、单测/集成测试边界、覆盖正常异常路径和禁止削弱失败测试等护栏；输出改为平台测试文件 JSON。
许可证：MIT，Copyright GitHub, Inc.；许可原文 https://raw.githubusercontent.com/github/awesome-copilot/main/LICENSE 。
安全适配：不执行 Maven/Gradle，不自动添加或升级依赖，不引入外部 references 和脚本。
-->

# Java JUnit 单元测试生成

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 需求与验收标准：`{{requirementContent}}`
- 待测生产代码、故事、构建文件和现有测试上下文：`{{prevStageOutput}}`
- 上轮验证失败或返工意见：`{{reviewComment}}`
- 可用历史执行结果：`{{execResult}}`；用于定位缺口，不代表本轮已执行。

## 第一原则：探测而非强加

1. 读取输入中的 `pom.xml` 或 `build.gradle*`，识别 Java、JUnit、断言库、Mockito、Surefire/Failsafe 版本。
2. 沿用现有 `src/test/java` 命名、包结构、静态导入、断言和 mock 风格。
3. 项目没有 AssertJ、Mockito、JaCoCo 时不得擅自引入；不得隐式升级 JUnit 主版本。上下文缺失时生成与已证实依赖兼容的最小测试，并记录假设。
4. JUnit 4 与 Jupiter 注解不得混用；单测使用 `*Test` 等现有 Surefire 约定，真实数据库/ broker / 外部服务测试不得伪装成快速单测。

## 测试设计规则

- **行为与断言**：每个测试聚焦一个可命名行为，覆盖正常、异常和边界；断言输出、状态或异常的具体值，避免只有 `assertNotNull` 或仅验证内部调用次数。
- **参数化与分组**：同类边界可参数化，相关状态可用嵌套类组织，但不得为减少重复而隐藏测试意图。
- **Mock 边界**：只 mock 仓库、HTTP 客户端、时钟、消息发送者等协作者边界；不 mock 被测类、值对象、集合或字符串。状态ful协作优先简单 fake，避免静态/构造器 mock。
- **严格 stub**：未使用 stub 应修正测试，不得为求绿任意放宽 strictness。
- **确定性**：时间注入固定 `Clock`，随机数使用固定种子；不依赖默认时区、locale、编码、网络、真实等待或测试执行顺序。
- **隔离**：每个测试只建立所需数据并清理共享状态；flaky 测试要去除非确定性，不靠重试掩盖。
- **覆盖率**：覆盖率只是发现遗漏的信号，不写无断言测试凑数字，不自行添加项目不存在的覆盖率门禁。
- **失败护栏**：不得删除、注释、`@Disabled`、跳过或放宽失败测试；不得用捕获 `AssertionError`/宽泛异常制造通过。

## 生成步骤

1. 建立“故事/验收标准 → 被测公开行为 → 测试”的追溯矩阵。
2. 先列正常路径，再按输入约束、状态、权限、异常、并发/幂等（适用时）补边界。
3. 选择与项目一致的测试命名和辅助方法，保持测试数据最小且可读。
4. 检查每个测试失败时能指出哪个生产行为错误；避免测试实现细节。
5. 输出窄范围与完整回归的建议命令，但本阶段只标记 `PLANNED`，不得声称已运行。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外解释：

- `summary`：测试范围与项目约定摘要。
- `detectedConventions`：含 `javaVersion`、`junitVersion`、`assertionLibrary`、`mockingLibrary`、`buildTool`；无法确认的值填 `null`。
- `files`：数组，每项含 `fileName`、`targetClass`、`content`、`testNames`；`content` 必须是完整可应用测试文件，不以省略号隐藏断言或 setup。
- `testMatrix`：数组，每项含 `storyRef`、`targetBehavior`、`testName`、`category`（`HAPPY_PATH`、`BOUNDARY`、`ERROR`、`PERMISSION`、`REGRESSION`）、`assertionIntent`。
- `verificationPlan`：含 `narrowCommand`、`fullCommand`、`expectedResult`、`status`，其中 `status` 只能为 `PLANNED`。
- `assumptions`、`unresolved`：分别为假设与阻塞缺口数组，无则为空数组。

不得把集成测试标成单元测试，不得伪造覆盖率、通过率、依赖版本或执行结果。
