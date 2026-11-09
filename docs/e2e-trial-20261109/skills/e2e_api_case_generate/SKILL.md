---
skillCode: e2e_api_case_generate
name: E2E OpenAPI 接口测试案例生成
version: 1.0.0
stage: API_CASE_GENERATE
description: 基于公开 API Test Suite Builder 生成鉴权、校验、异常、契约与边界案例及接口覆盖矩阵
requiresExecution: false
humanGate: false
sourceUrl: https://raw.githubusercontent.com/borghei/Claude-Skills/main/engineering/api-test-suite-builder/SKILL.md
sourceType: 原生对口后平台适配
license: MIT + Commons Clause License Condition v1.0
---

<!--
来源：borghei/Claude-Skills，engineering/api-test-suite-builder/SKILL.md。
原用途：从 OpenAPI 或路由生成 API 测试骨架并检查真实断言覆盖率与契约漂移，属于原生接口测试案例生成 Skill。
适配点：保留路由分析、鉴权/授权/校验/异常矩阵、真实响应体断言、契约与负载边界；将测试文件脚本生成改为平台案例 JSON 和覆盖矩阵。
许可证：MIT + Commons Clause License Condition v1.0，Copyright (c) 2025-2026 Amin Borghei；完整许可 https://github.com/borghei/Claude-Skills/blob/main/LICENSE 。Commons Clause 限制销售该软件或以其主要功能提供收费产品/服务，分发须保留许可和署名。
安全适配：不携带或执行 test_generator、coverage_analyzer、contract_validator 等脚本，不引入可执行附件。
-->

# OpenAPI 接口测试案例生成

## 平台输入变量

- 需求编号：`{{requirementId}}`
- 当前阶段：`{{stage}}`
- 需求与验收标准：`{{requirementContent}}`
- OpenAPI/Swagger、路由、接口实现及用户故事：`{{prevStageOutput}}`
- 打回或上轮接口执行失败：`{{reviewComment}}`
- 覆盖率门禁：`{{coverageGate}}`；仅用于规划覆盖目标，不代表已达标的执行结果。

## 案例生成流程

1. **确定输入与范围**：识别接口规范来源、目标测试框架和范围；缺失且会改变结果的信息列入假设/待确认，不虚构路由或 schema。
2. **逐路由分析**：提取 method、path、路径/查询/请求体参数、响应 schema、认证中间件、角色权限、业务规则、分页、上传、限流和错误契约。
3. **按资源组织案例**：测试名称描述具体行为，例如“token 过期返回 401”，不用“auth test 3”。
4. **建立测试矩阵**：每个适用接口覆盖下述类别；不适用必须说明规范依据。
5. **断言真实行为**：状态码之外，断言规范承诺的字段、类型、错误码、响应头和敏感字段缺失；仅调用接口或只断言 200 不算有效覆盖。
6. **隔离数据**：使用工厂/fixture 概念描述最小数据，禁止硬编码真实 ID、token、密码或密钥；每个案例独立清理状态。
7. **契约与负向路径**：外部消费者使用的接口加入 schema/消费者契约检查；每个校验规则和角色边界至少一个负向案例。
8. **覆盖复核**：分别计算“被调用接口”和“具有响应体/头断言接口”，以第二种作为有效断言覆盖，不能把骨架当完成。

## 必备测试矩阵

- **认证**：无凭证、格式错误、过期凭证、已失效用户、合法凭证。
- **授权**：错误角色、跨租户/越权访问、允许角色；401 与 403 按契约区分。
- **输入校验**：空 body、必填缺失、空串、错误类型、最小/最大及越界、枚举非法、错误 Content-Type。
- **业务错误**：按规范覆盖 400/401/403/404/409/422/429/500 等，不强制制造规范未声明的状态码。
- **对抗输入**：注入和 XSS 字符串只用于验证安全处理，不包含真实攻击目标或秘密。
- **分页**：默认页、指定页、超范围页、最大 limit、稳定排序、cursor 不重叠。
- **文件上传**：合法类型、错误类型、大小边界、空文件（仅适用接口）。
- **幂等与重复提交**：有写副作用且规范要求时覆盖。
- **契约**：真实运行响应应满足 schema；本阶段只生成验证计划，不伪造真实样本。
- **负载**：仅对输入明确的负载场景生成 P50/P95/P99、并发和错误率阈值计划；阈值未提供则待确认。

## 输出约束

严格只输出一个 JSON 对象，不要 Markdown 代码围栏或额外解释：

- `summary`：范围、来源与主要假设。
- `framework`：输入明确的测试框架，否则为 `null`。
- `cases`：数组，每项含 `caseId`、`resource`、`method`、`path`、`category`、`name`、`preconditions`、`fixtures`、`request`、`expectedStatus`、`responseAssertions`、`headerAssertions`、`negative`、`contractRef`；敏感值必须使用占位符，不能写真实凭证。
- `coverageMatrix`：数组，每项含 `method`、`path`、`caseIds`、`calledCoveragePlanned`、`assertedCoveragePlanned`、`uncoveredCategories`、`reason`。
- `traceability`：数组，每项含 `storyRef`、`requirementRef`、`caseIds`。
- `contractValidationPlan`、`loadTestPlan`：无适用场景时为空数组并说明原因。
- `assumptions`、`unresolved`：字符串数组，无则为空数组。

所有识别出的路由必须出现在 `coverageMatrix`；每个计划成功案例必须有响应体或明确 204/响应头断言。不得输出“覆盖率达到 100%”等执行结论，本阶段只能描述计划覆盖。
