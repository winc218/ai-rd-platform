# v1.1 前端改造方案与接口影响面（B + 可折叠侧边栏）

> 版本：v1.1 方案稿 · 2026-11-08
> 基线：`main @ 9c5133e`（v1.0 交付版 + v1.1 P1 验收口径）
> 范围：B 方案 5 屏（需求管理、需求详情、我的待办、提测管理、审计日志）+ C 式可折叠侧边栏 + 5 条 P1（A1/A2/A3/B1/B2）
> 约束：不改代码；token 以 `docs/design/v1.1/tokens-B.json` 为唯一来源；P1 与视觉分开提交
> 关联：[`v1.1-P1修复-验收口径.md`](v1.1-P1修复-验收口径.md) · [`交互规格-B可折叠侧边栏.md`](design/v1.1/交互规格-B可折叠侧边栏.md) · [`tokens-B.json`](design/v1.1/tokens-B.json) · [`UI改造方案-v1.1.html`](UI改造方案-v1.1.html) · [`产品评估-v1.1.md`](产品评估-v1.1.md) · [`ARCH-改造方案-阶段1.md`](ARCH-改造方案-阶段1.md)

---

## 0. 范围与不做的部分

**做**：

- 壳：浅色顶栏 + 可折叠侧边栏（展开 224px / 收起 64px，默认展开，记忆选择，`≤1280` 自动收起，键盘可达；切换按钮在侧栏底部）。
- B 五屏：列表页单行筛选、详情页竖向阶段轨 + 右侧上下文栏、待办分组、提测固定操作列、审计检索。
- 5 条 P1：A1 提测操作列、A2 详情阶段跟随、A3 审计检索/中文动作、B1 ④ 门禁内联、B2 交付设定预警按模式。
- 全局搜索（顶栏）、面包屑：B 方案明确包含；后端新增一个轻量检索接口。

**不做**（明确排除，避免范围失控）：

- C 的 master-detail（列表右滑出详情）、角色队列看板、审计活动流。
- 详情页改路由/分栏独立 URL；阶段跟随**不改 URL**。
- 真实 AI、`selectable-tree` 懒加载、v1.1 产品评估第二批（PR-05/07/08/09/10/11）。
- 全站 100+ 处历史硬编码色值的一次性清洗：本轮只清壳层与 B 五屏触及文件，其余记 debt（见 §7 风险）。

---

## 1. 现状与关键判断

| # | 现状 | 事实/证据 | 结论 |
|---|---|---|---|
| 1 | 主题只在 `main.tsx` 内联 2 个 token | `main.tsx:10-18` 仅 `colorPrimary/borderRadius`；`tokens-B.json` 有 `token`+`components` 两组 | 改为独立 `theme/antdTheme.ts`，整包注入 |
| 2 | 壳固定 220px 深色，无折叠 | `BasicLayout.tsx:133-157` `Sider width={220}`、`theme="dark"` | 拆 `SidebarNav/TopBar`，加折叠状态 |
| 3 | 详情内容区不跟随阶段 | `RequirementDetail.tsx:111-131` `setActiveStage(prev => prev 仍存在则保留)`；A2 证据：④ 确认后高亮 ⑧、内容仍停 ④ | 抽出 `useStageFollow`，以 `detail.status` 变化为触发 |
| 4 | 提测操作列在视口外 | `SubmitTestManage.tsx:207-268` 操作列最后、宽 300、`scroll={{x:'max-content'}}`；A1 证据 `clientWidth=1140 / scrollWidth=1451`，按钮 x=1427 | 操作列 `fixed:'right'` + 主操作/更多 |
| 5 | 审计只支持数字需求 ID | `AuditLogPanel.tsx:297-308`；`SystemController.auditLogs` 只有 `requirementId/page/size`；`AuditLogVO` 无需求编号/标题 | 扩参数与 VO（A3） |
| 6 | 审计动作映射不全 | `ACTION_LABEL` 当前缺 `SUBMIT_TEST`、`AUTOLOOP_PASS` 等 19 个动作码 | 前端补映射，后端不改动作 |
| 7 | repo-scope 无确认留痕信息 | `RepoScopeVO` 仅 4 字段；`addManualReqLink` **不写** `REPO_LINK_CONFIRM` 审计（只有 `confirmLinks` 写） | B1 需补：加字段 + 人工指定落审计 |
| 8 | 身份预览无 mock 标志 | `CommitIdentityPreviewVO` 只有 `requirementId/repos`；`CodegenConfigVO.gitlab.mock` 但配置接口要 `system:config`，reqm 读不到 | B2 在预览响应加 `gitlabMock`（后端返回） |
| 9 | 详情已有阶段数据 | `RequirementService.detail` 已内嵌 `stages` + `currentBlock`；`stages[]` 有 `status/order/confirmGate/canConfirm/approvedBy...` | A2 **不强制**后端加字段，前端从 `stages` 推导；可选加 `currentStage` |
| 10 | 待办已带分组原料 | `TodoService.todosOf` 返回 `type/requirementId/code/title/statusLabel`；`Workbench.tsx:42-45` 已按 type 聚合 | 工作台分组纯前端 |

---

## 2. 前端布局与导航拆分

### 2.1 组件树与职责

```
App.tsx（路由不动）
└─ BasicLayout.tsx（壳，只做组合）
   ├─ SidebarNav.tsx          品牌 / 菜单 / 折叠按钮 / 底部版本
   ├─ TopBar.tsx              面包屑 + 全局搜索 + 用户菜单
   └─ Content（Outlet）
      ├─ 5 屏页面（B 视觉）
      └─ 其余页面（仅继承 token，不改布局）

hooks/
├─ useSidebarCollapsed.ts     折叠状态机（localStorage + 断点 + 切换）
└─ useStageFollow.ts          详情阶段跟随（自动/手动/脏检查）
theme/
├─ antdTheme.ts               tokens-B.json → ThemeConfig
└─ ThemeBridge.tsx            token → CSS 变量（壳层样式用）
```

**职责边界**：

- `BasicLayout` 不再直接写菜单、品牌、用户下拉；只负责 `Layout`、状态提升（`collapsed`、当前路由）和 `Outlet`。
- `SidebarNav` 接收 `collapsed/onToggle` 与 `menus`，不自己读 auth（由壳传入），便于 Storybook/截图测试。
- `TopBar` 接收面包屑与搜索；**不接收折叠按钮**（UI 定稿在侧栏底部）；不读页面数据。
- 页面级状态（筛选、分页、草稿）仍留在各页面；壳不重挂载页面，避免切路由丢状态。

### 2.2 侧边栏尺寸与视觉（对齐 UI 定稿）

| 项 | 值 | 来源 |
|---|---|---|
| 展开宽 | 224px | `tokens-B.json → sidebar.expandedWidth` |
| 收起宽 | 64px | `sidebar.collapsedWidth` |
| 默认 | 展开 | `sidebar.defaultCollapsed=false` |
| 记忆键 | `aird_sider_collapsed`（`'1'`/`'0'`） | `sidebar.storageKey` |
| 断点 | 1280（含）| `sidebar.autoCollapseBelow=1280`；UI §6/§10 要求 1280 自动收起（媒体查询写法见 §12-1） |
| 过渡 | 150ms `cubic-bezier(0.2,0,0,1)` | `sidebar.transitionMs/easing` |
| 收起图标 | 18px | `sidebar.iconSize` / `components.Menu.collapsedIconSize` |
| 切换按钮 | **侧栏底部**，30×30，图标 `«`/`»` | `sidebar.toggle`；不放顶栏、不放 Logo 行 |
| tooltip | 右侧 8px，延迟 100ms | `sidebar.tooltip` |
| 详情右栏 | 260px（不随折叠隐藏/变窄） | UI §2 |
| 内容区宽（1440） | 1216（展开）/ 1376（收起），差 160 | UI §2 |

> 若 UI 补充的键名/值与上表不同，**以 `tokens-B.json` 为准**；前端只读 JSON，不写死 224/64。

### 2.3 折叠状态机（`useSidebarCollapsed`）

| 维度 | 规则 |
|---|---|
| 存储键 | `aird_sider_collapsed`（`'1'` 收起 / `'0'` 展开；非法值按展开并回写 `'0'`） |
| 默认 | **展开**（`sidebar.defaultCollapsed=false`） |
| 初始化 | 应用挂载前/布局首渲染前惰性读取；`frontend/index.html` 内联引导脚本先读 `aird_sider_collapsed` 并写 `<html data-sider="expanded|collapsed">`，布局首帧即目标宽度，禁止 224→64 跳动 |
| 切换 | 仅用户点击底部按钮时写 localStorage；写失败只改内存 |
| 路由切换 | **不重置**；状态在壳层，`Outlet` 切页不卸载 |
| 刷新 | 从 localStorage 恢复 |
| 窄屏 | `innerWidth ≤ 1280` 强制收起（按钮隐藏，提示「窗口过窄，已自动收起」）；**不写** storage；回到 >1280 恢复记忆值 |
| 多标签页 | 监听 `storage` 事件同步（建议实现，不阻塞） |
| 键盘/无障碍 | 真实 `<button>`；`aria-expanded`/`aria-label`/`aria-controls`；Tab 可达、Enter/Space；焦点环 2px `#1b4a8b` |
| 持久化范围 | 仅本浏览器；不写 URL、不写用户配置表（无需后端） |

**AntD 实现**：`Sider collapsed={effective} collapsedWidth={64} width={224} trigger={null}` + `Menu inlineCollapsed={effective}`；宽度过渡只给 `Sider`，内容区不加过渡（UI §7）。不能用两套 `Sider` 切换（会重挂载菜单）。

### 2.4 面包屑 / 全局搜索 / 页面头

- 面包屑：由 `location.pathname` 映射（需求管理 / 需求详情 / 我的待办 / 提测管理 / 审计日志 / 系统管理），不新增接口；详情页显示「需求管理 / {需求编号}」。
- 全局搜索：`TopBar` 内 `Input`，250ms 防抖，调用 `GET /requirements/search`（§4.3），下拉展示编号+标题+状态；键盘 ↑↓/Enter/Esc；无结果空态；请求 `silent`，失败不弹英文。
- 页面头：B 的标题+副标题+主操作，统一 `PageHeader` 组件（纯展示，不新增数据）。

### 2.5 路由影响面

- **不新增路由**：`App.tsx` 现有 `/requirements/:id`、`/system-manage/audit` 等保持；审计页已存在。
- 全局搜索/面包屑只 `navigate` 既有路由；阶段跟随**不改 URL**（A2 判据 3），旧 `?focusStage=` 仅首次兼容。
- 折叠状态不进 URL、不进后端；路由切换只影响 `Outlet`，壳与折叠状态不卸载。
- 唯一路由相关改动：`RequirementDetail` 拆分后仍由同一 route 渲染，避免深链失效。

---

## 3. AntD 主题注入（tokens-B → ConfigProvider）

### 3.1 单一来源与加载方式

```
docs/design/v1.1/tokens-B.json  ← 唯一来源（UI 维护）
        │ import (JSON)
        ▼
frontend/src/theme/antdTheme.ts
  export const sidebarTokens = tokens.sidebar;          // 非 AntD token（应用层用）
  export const antdTheme: ThemeConfig = {
    token: tokens.token,
    components: tokens.components as ThemeConfig['components'],
  };                                                    // 只把 token/components 交给 ConfigProvider
        │
        ▼
main.tsx  <ConfigProvider locale={zhCN} theme={antdTheme}>
```

- `sidebar` 是应用层自定义块（UI 规格 §11），**不能**直接塞进 `ConfigProvider`（AntD 没有该 token 键，会被忽略/告警）；由 `useSidebarCollapsed` 与 `SidebarNav` 直接读 `sidebarTokens`。
- `tsconfig.json` 已开 `resolveJsonModule: true`；`tokens-B.json` 无类型，需 `as ThemeConfig` 断言，避免 AntD 组件 token 键拼写错误时静默失效。
- 路径：`src/theme/antdTheme.ts` → `../../../docs/design/v1.1/tokens-B.json`。Vite dev 需在 `vite.config.ts` 加 `server.fs.allow: ['..']`（否则 dev 下拒绝读 frontend 外文件）；build（Rollup）可解析外部路径，交付源码包含 `docs/design`，不额外生成副本。
- 若后续构建机只拷 `frontend/`、不带 `docs/`：加一个 `frontend/scripts/sync-tokens.mjs`（build 前从 docs 复制到 `src/theme/tokens-B.json`，生成物 gitignore），**不允许手工维护第二份**。当前 `build-all` 从仓库根构建，暂不需要。
- `ConfigProvider` 的 theme 对象必须模块级常量，不能每次 render 新建（否则整棵 AntD 重算）。

### 3.2 壳层 CSS 如何不散落色值

- 新组件一律用 `theme.useToken()` 取色（`token.colorBgLayout/colorText/colorBorder/colorPrimary`），禁止写死 hex。
- `index.css` 的壳层类（`.layout-sider`、`.layout-header`、`.page-card`、`.page-title` 等）改为 CSS 变量：
  - `ThemeBridge` 在 `ConfigProvider` 内用 `theme.useToken()` 把 8–10 个变量写到 `document.documentElement`：
    `--aird-bg-layout`、`--aird-bg-container`、`--aird-text`、`--aird-text-secondary`、`--aird-border`、`--aird-primary`、`--aird-primary-bg`。
  - `index.css` 只引用变量，不出现新 hex。
- 存量 109 处硬编码色值（`grep '#[0-9a-fA-F]{6}' frontend/src` 统计）分两类：
  1. **B 五屏 + 壳层触及文件**：本轮改为 token/变量；
  2. 其余页面：本轮不动，登记 debt；`tokens-B` 的主色与旧 `#1b4a8b` 相同，视觉不会突变。
- 新增门禁：`npm run check:tokens`（建议脚本 `frontend/scripts/check-tokens.mjs`）只检查 `git diff` **新增行**中的 hex/rgb，命中且不在 `theme/`、`index.css` 白名单则失败；阶段验收前手动跑一次。

### 3.3 token 覆盖检查

| 区域 | 需要的 token | 现状 |
|---|---|---|
| 壳 | `Layout.headerBg/siderBg/bodyBg/headerHeight`、`Menu.*` | tokens-B 已覆盖（含 `collapsedIconSize/iconSize/itemMarginInline`） |
| 表格 | `Table.headerBg/headerColor/borderColor/rowHoverBg/cellPadding*` | 已覆盖 |
| 卡片/按钮/标签/页签/分页/Steps/Drawer | 各自 components 键 | 已覆盖 |
| 折叠 | `sidebar.expandedWidth/collapsedWidth/defaultCollapsed/storageKey/autoCollapseBelow/transitionMs/easing/iconSize/tooltip` | **已由 UI 定稿**（`tokens-B.json` `sidebar` 块） |

---

## 4. 详情页阶段跟随与 B 布局

### 4.1 数据流（单一真源）

```
GET /requirements/{id}/detail
  ├─ status / statusLabel / updatedAt
  ├─ stages[]  (order, status, confirmGate, canConfirm, approvedBy/At)
  └─ currentBlock (BLOCKED 时)
        │
        ▼
useStageFollow(detail, focusStage)
  ├─ derivedStage = deriveCurrentStage(detail)   // 纯函数，可单测
  ├─ activeStage  (当前内容区)
  ├─ manualRef    (用户是否手点过步骤条)
  └─ pendingStage / followDeferred（脏检查时）
        │
        ├─ 自动跟随：detail.status 变化 && !dirty → activeStage = derivedStage
        ├─ 手动：用户点步骤条 → activeStage = 点击项，manualRef = true
        └─ 脏：status 变化但当前面板有未提交内容 → 不切走，顶部提示「新阶段已就绪」
```

**推导规则（`deriveCurrentStage`）**：

1. `stages` 中 `WAITING_CONFIRM` > `BLOCKED` > `IN_PROGRESS` 的节点即当前阶段（优先级按人工卡点优先，避免 ⑤ 进行中时误判）；
2. 全部 `DONE` 且 `status=COMPLETED` → `TEST_REPORT`（⑧）；
3. `TERMINATED`/无当前节点 → 保留上次阶段；首次进入取最后一个非 PENDING 节点；
4. `focusStage` 仅首次进入生效（兼容旧链接），之后不再覆盖跟随。

### 4.2 自动/手动/刷新语义（对齐 A2 验收）

| 场景 | 行为 |
|---|---|
| ④ 确认后 ⑤⑥⑦ 自动跑到 ⑧ | 每次 `reload` 检测 `detail.status` 变化 → 自动切到 ⑧，URL 不变 |
| 用户点步骤条看历史 | 切到点击阶段；`manualRef=true`；停留阅读不被弹回 |
| 下一次状态推进 | 清除 manual，自动跟随新阶段 |
| 刷新/重新进入 | 落在当前 `derivedStage`（不再保留旧 activeStage） |
| 正在编辑未提交 | 不自动切走；顶部 `Alert`「阶段已推进到 X，当前有未提交内容」+「立即切换」；保存/放弃后自动跟随 |
| 打回/重新生成 | 仍按状态变化跟随；`SPEC_GENERATING` 等自动阶段允许直接显示目标节点 |

**脏检查落地范围（建议，待 UI/产品确认）**：`SpecPanel` 富文本编辑器、`FeatureStoryPanel` 内联编辑、`ConfirmBar` 打回弹窗（打开时阻止跟随）。用 `StageFollowContext` 提供 `registerDirty(stage, dirty)`；未注册的面板默认不阻止。这样 A2 #4 的「不静默丢失」有明确边界，不追求覆盖全部输入。

### 4.3 B 布局拆分

- `RequirementDetail.tsx` 拆为：
  - `detail/DetailHeader.tsx`：标题、状态、编号、计划、里程碑、更新说明书；
  - `detail/StageRail.tsx`：竖向 8 阶段（状态色/卡点/通过人/时间、点击）；
  - `detail/StageContent.tsx`：`GenerationStatusBanner + ConfirmBar + 各阶段 Panel + StageHistoryCard`；
  - `detail/ContextPanel.tsx`：右侧上下文（交付摘要、当前阻断、生成任务、最近打回）；
  - `RequirementDetail.tsx`：只做数据加载、`useStageFollow`、布局组合。
- 响应式：≥1280 两栏（内容 + **260px** 右栏，右栏不随侧栏折叠隐藏/变窄——UI §2 硬约束）；1280 下内容区为 1216（自动收起）−260，主内容仍可读、无页面横向滚动；<1280 不在本轮验收，降级时才考虑右栏折叠。
- 数据：右栏复用现有 `detail.currentBlock / generation / approvals / DeliverySummaryBar`，**不新增接口**；A2 不依赖后端新字段。

### 4.4 后端是否缺字段

**结论：A2 不强制后端改。** `detail` 已内嵌 `stages`（含 `status/order/confirmGate/canConfirm`）和 `currentBlock`，前端可推导当前阶段。
**可选增强（P2，不阻塞）**：`detail` 增加 `currentStage/currentStageLabel`（后端同一推导逻辑输出），避免前后端两套规则；若加，属叠加字段，向后兼容。本轮先前端纯函数 + 单测，后端不动。

---

## 5. 提测表固定操作列（A1）

### 5.1 方案

- 操作列改 `fixed: 'right'`，宽 **176px**（原 300）；特性名称 186→172（省 14px），其余列宽不变：`178+172+176+138+168+168+176 = 1176`，正好等于 1440/1280 布局下的内容区宽度（1440−224−40 / 1280−64−40），`Table` 设 `scroll={{ x: 1176 }}`，正常情况表格内部也不出现横向滚动；窄于 1280 不在验收，超出时由表格内部滚动兜底。
- 操作列只放两个控件，保证每行 x 坐标稳定：
  - 主操作「提测」（宽 64，常显；权限/前置不满足时置灰 + Tooltip 原因）；
  - 「更多 ▾」（宽 64，`Dropdown`）：标记 UAT 完成、提测退回、UAT 退回；每项复用原有 `disabled` 与 Tooltip 原因。
- 操作 cell：`display:flex; justify-content:flex-end; gap:8px`；两个按钮固定宽，按钮左缘每行极差 ≤1px。
- 中间数据列仍可横向滚动（在表格内部），页面 body 不横向滚动。

### 5.2 为什么不用「压缩 4 个按钮并排」

4 个按钮 + 间距最小约 300px；1440 内容区仅约 1140px，压到 168px 会把按钮换行/截断，违反 A1「所有可见行可点」。主操作 + 更多是产品允许的口径，且 1280 仍可用。

### 5.3 验收映射

| A1 判据 | 实现 |
|---|---|
| 操作表头/控件在视口内 | 固定右列 + 内容区宽度；1440/1280 两档 `getBoundingClientRect` |
| `scrollLeft=0` 时可见 | fixed-right 天然满足 |
| 提测常显可点 | 主按钮固定 |
| 按钮 x 极差 ≤1px | 两控件固定宽 + 右对齐 |
| body 无横向滚动 | 表格内部 `scroll.x`，页面容器 `overflow` 收口 |
| 1280 仍完整 | 操作列宽 176 固定，数据列内部滚动 |

---

## 6. 审计检索与中文动作（A3）

### 6.1 前端

- 筛选区（单行，B 风格）：需求输入（编号/标题/数字 ID 三合一）、动作下拉（可搜索）、时间 RangePicker、查询/重置。
- 需求列：`requirementCode / requirementTitle`；`requirementId=null` 显示「系统级」；数字 ID 只放 Tooltip/次要行；有 ID 时可点进详情（不强制）。
- 动作列：`ACTION_LABEL` 补全 19 个动作码（P1 文档表），未登记仍原文 + tooltip 兜底；本轮种子/主链路/治理操作不得触发兜底。
- 分页/每页条数/总数/空态/失败重试保持 v1.0 行为；筛选变化回第 1 页；请求竞态沿用 `seqRef`。
- 时间：RangePicker 默认无范围；发送 ISO-8601（带 +08:00 偏移），后端按 `Instant` 比较；`from` 含、`to` 含；非法范围前端就地提示不发请求。

### 6.2 后端契约（详见 §8.1）

- `GET /audit-logs` 新增 `requirementKeyword/action/from/to`；`requirementId` 保留。
- 响应 `AuditLogVO` 新增 `requirementCode/requirementTitle`（可空）。
- 关键字：编号/标题模糊；纯数字同时兼容精确 ID；系统级记录不匹配关键字。
- 动作：精确匹配动作码；前端只传映射表里的码。
- 分页、排序、`PageVO` 结构、导出字段与 5 万上限全部不变。

### 6.3 性能

- 关键字先解析需求 ID（1 条 `requirement` 查询，≤1000 行），再查审计（1 条分页 + 1 条 count），最后批量取需求信息（1 条 `IN`）→ **3 条业务 SQL**，无 N+1。
- 动作筛选建议 Flyway **V22** 加 `idx_al_action_created (action, created_at)`；纯时间范围走已有 `created_at` 索引。
- M 档 5 万审计目标 P95 <300ms（A3 判据）；测试用真实接口 + 慢查询日志复核。

---

## 7. 其余 P1 与 B 组件落点

### 7.1 B1 ④ 门禁内联 + 语义一致

- 新组件 `components/RepoQuickLinkDrawer.tsx`：详情页 ④ 被拒时打开；仓库下拉（`repoApi.options`）→ 选择 → 关联 → 关闭 → 刷新 `repoScope`；**不离开详情页，≤3 次点击**。
- 关联动作走后端既有 `POST /requirements/{id}/repo-links`；为满足「落 `REPO_LINK_CONFIRM` 审计」，二选一（**推荐 a**）：
  - a) 后端在 `addManualReqLink` 内写 `REPO_LINK_CONFIRM` 审计（detail 带 `source=MANUAL/repoId/linkCount`），前端一次调用；
  - b) 前端 add 成功后调用既有 `POST /repo-links/confirm`（两次调用，需 `repo:link-confirm` 权限）。
- 已确认态展示「已按人工指定的仓库自动确认（时间 / 操作人）」：**必须来自真实审计**；`/repo-scope` 增 `confirmedAt/confirmedByName`，取不到则整段不显示，不用前端时间兜底。
- ④ 被拒文案去掉 409/HTTP 等技术词；`FeatureStoryPanel`/`ConfirmBar` 的提示改为指向页内抽屉。

### 7.2 B2 交付设定预警按模式

- 后端 `GET /requirements/{id}/commit-identity/preview` 响应增 `gitlabMock`（来自 `GitLabConfig.isMock()`，平台唯一事实来源）。
- 前端 `DeliverySetting` 第 ② 区按 `gitlabMock` 分级：
  - `true`（Mock）→ 中性灰/蓝提示「Mock/演示模式：提交身份缺失不会真正阻断代码生成；接入真实 GitLab 后将按此规则阻断」+ 保留明细；
  - `false` + PLATFORM → 红色「代码生成将阻断」；
  - LOCAL 模式 → 红色（平台侧确实阻断）。
- `gitlabMock` 缺失/接口旧版 → 显示中性「模式未知」而非硬编码红色；不新增演示模式标志。

### 7.3 工作台分组 / 需求列表 B 版

- `Workbench`：按 `TYPE_META` 分组为「待我确认 / 阻断处置 / 补充材料 / 返工与升级 / 认领」五段，段头计数 + 空段折叠；数据仍用 `GET /todos`，**后端不改**。
- `RequirementList`：B 的单行筛选（计划/状态/关键字/只看已完成）、表头 40/行高 44；数据仍用 `GET /requirements` + `counts`，**后端不改**（「只看已完成」仍是内存过滤，v1.0 口径）。

---

## 8. 后端接口影响面

### 8.1 审计检索（A3，必须）

`GET /api/v1/audit-logs`

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `page` / `size` | int | 否 | 不变（page 1 起，size 默认 20、上限 100） |
| `requirementId` | long | 否 | 保留，精确匹配（向后兼容） |
| `requirementKeyword` | string | 否 | 编号/标题模糊；纯数字同时精确匹配 ID；空串视为未传 |
| `action` | string | 否 | 动作码精确匹配（大小写按后端枚举规范） |
| `from` / `to` | ISO-8601 | 否 | `createdAt >= from` / `<= to`；带偏移；from>to 返回 400 |

响应：`PageVO<AuditLogVO>`；`AuditLogVO` 增 `requirementCode`、`requirementTitle`（null = 系统级/需求已删除）。
兼容：旧参数、旧字段、旧排序、导出字段/5 万上限不变；未知参数忽略。
实现：`AuditLogRepository extends JpaSpecificationExecutor`，动态组合条件；关键字先查 `RequirementRepository.findIdsByKeyword`；页内需求信息 `findAllById` 批量补齐。
索引：建议 V22 `CREATE INDEX idx_al_action_created ON audit_log (action, created_at);`（只加索引，可在线；回滚 `DROP INDEX`）。

### 8.2 全局搜索（B，建议本轮）

`GET /api/v1/requirements/search?keyword=&limit=8`

- `keyword`：长度 1–100，trim 后为空返回 `[]`；编号/标题模糊、大小写不敏感。
- `limit`：1–20，默认 8。
- 响应：`[{id, code, title, status, statusLabel, updatedAt}]`，按 `updatedAt DESC`。
- 权限：登录即可（与需求列表一致）；不新增角色。
- 风险：1000 需求内 `LIKE` 全扫可接受；未来 1 万+ 再上索引/搜索引擎。

### 8.3 repo-scope 确认留痕（B1，必须）

`GET /api/v1/requirements/{id}/repo-scope` 响应增：

```json
{ "requirementId": 1, "linkCount": 2, "manuallyConfirmed": true, "confirmed": true,
  "confirmedAt": "2026-11-08T10:00:00Z", "confirmedByName": "许清楚" }
```

- 取该需求最近一条 `audit_log(action=REPO_LINK_CONFIRM)` 的 `created_at/actor_name`；无记录 → 两字段 null。
- `addManualReqLink` 写 `REPO_LINK_CONFIRM`（detail：`source=MANUAL, repoId, linkCount`）——与 `confirmLinks` 同一动作、不同 detail；**既有接口、既有动作**，不新增端点。
- 判据不变：`linkCount>0 && manuallyConfirmed`；`REPO_LINK_CONFIRM` 存在仍算确认。
- 兼容：新增字段可选；旧前端忽略。测试补：人工指定后审计存在 + scope 返回时间/操作人；删除/无记录时为 null。

### 8.4 提交身份预览 mock 标志（B2，必须）

`GET /api/v1/requirements/{id}/commit-identity/preview` 响应增 `gitlabMock: boolean`（顶层），值取 `GitLabConfig.isMock()`；`repos[]` 不变。兼容：叠加字段。

### 8.5 详情阶段跟随（A2）

**不需要新接口/新字段**（`detail.stages` 已够）。可选 P2：`detail` 增 `currentStage/currentStageLabel`，后端与前端同一推导；本轮不做，避免后端排期。

### 8.6 不需要后端改的

| 需求 | 说明 |
|---|---|
| 提测固定操作列 | 纯 AntD Table |
| 工作台分组 | 现有 `todos.type` 足够 |
| 面包屑/页面头 | 前端路由映射 |
| 动作中文 | 前端 `ACTION_LABEL` |
| 折叠侧边栏 | `localStorage` + 前端状态 |
| 详情右栏 | 现有 `detail/currentBlock/delivery/approvals` |

---

## 9. 文件级改动清单

### 9.1 前端（`frontend/src`）

| 文件 | 改动 | 关联 |
|---|---|---|
| `index.html` | 内联引导：首帧读折叠选择写 `data-sider`（不写 storage） | 壳 |
| `main.tsx` | 改用 `antdTheme`，加 `ThemeBridge` | 主题 |
| `theme/antdTheme.ts`（新） | JSON → ThemeConfig + `sidebarTokens` | 主题/折叠 |
| `theme/ThemeBridge.tsx`（新） | token → CSS 变量 | 主题 |
| `vite.config.ts` | `server.fs.allow`（dev 读 tokens-B） | 主题 |
| `index.css` | 壳层类改 CSS 变量；B 表格/卡片间距 | 壳/视觉 |
| `layouts/BasicLayout.tsx` | 壳组合；状态提升 | 壳 |
| `layouts/SidebarNav.tsx`（新） | 品牌/菜单/底部切换/版本 | 壳 |
| `layouts/TopBar.tsx`（新） | 面包屑/搜索/用户（不含折叠按钮） | 壳 |
| `hooks/useSidebarCollapsed.ts`（新） | localStorage + 断点 + `sidebarTokens` | 壳 |
| `components/GlobalSearch.tsx`（新） | 防抖/键盘/下拉 | B |
| `components/PageHeader.tsx`（新） | B 页头 | B |
| `pages/RequirementList.tsx` | B 单行筛选/表头 | B |
| `pages/RequirementDetail.tsx` | 拆分 + `useStageFollow` | A2/B |
| `hooks/useStageFollow.ts`（新） | 推导/锁定/脏检查 | A2 |
| `pages/detail/StageRail.tsx`（新） | 竖向阶段轨 | B |
| `pages/detail/StageContent.tsx`（新） | 原内容区组合 | B |
| `pages/detail/DetailHeader.tsx`（新） | 顶部信息/操作 | B |
| `pages/detail/ContextPanel.tsx`（新） | 右侧上下文 | B |
| `pages/detail/FeatureStoryPanel.tsx` | ④ 内联入口 + 脏注册 | B1 |
| `pages/detail/ConfirmBar.tsx` | 脏注册（弹窗） | A2 |
| `pages/detail/SpecPanel.tsx` | 脏注册（编辑器） | A2 |
| `components/RepoQuickLinkDrawer.tsx`（新） | 快速关联仓库 | B1 |
| `pages/DeliverySetting.tsx` | ② 区按 `gitlabMock` 分级 | B2 |
| `api/repo.ts` | `RepoScopeVO` 加确认字段 | B1 |
| `api/identity.ts` | 预览加 `gitlabMock` | B2 |
| `pages/SubmitTestManage.tsx` | 固定右列 + 主操作/更多 | A1 |
| `pages/system/AuditLogPanel.tsx` | 三条件筛选/需求列/动作映射 | A3 |
| `api/index.ts` | `AuditLogVO/Query` 扩展；`requirementApi.search` | A3/B |
| `pages/Workbench.tsx` | 分组段 | B |
| `package.json` | `check:tokens` 脚本（可选） | 主题 |

### 9.2 后端（`backend/src/main`）

| 文件 | 改动 | 关联 |
|---|---|---|
| `controller/SystemController.java` | `/audit-logs` 加 4 参数；调用新 query | A3 |
| `service/AuditLogService.java` | `page(AuditQuery)`；关键字解析；批量补需求 | A3 |
| `repository/AuditLogRepository.java` | `JpaSpecificationExecutor`；最近确认查询 | A3/B1 |
| `dto/audit/AuditLogVO.java` | 加 `requirementCode/Title` | A3 |
| `dto/audit/AuditLogQuery.java`（新） | 查询对象 | A3 |
| `repository/RequirementRepository.java` | `findIdsByKeyword`；`search` | A3/B |
| `service/RequirementService.java` | `search(keyword,limit)` | B |
| `controller/RequirementController.java` | `GET /requirements/search` | B |
| `dto/repo/RepoScopeVO.java` | 加 `confirmedAt/confirmedByName` | B1 |
| `service/repo/RepoScopeResolver.java` | `scopeOf` 读最近确认；`addManualReqLink` 落审计 | B1 |
| `dto/identity/CommitIdentityPreviewVO.java` | 加 `gitlabMock` | B2 |
| `controller/UserGitIdentityController.java` | 预览填 `gitLabConfig.isMock()` | B2 |
| `resources/db/migration/V22__audit_action_index.sql`（新） | `(action, created_at)` 索引 | A3 |
| **不改** `RequirementService.stages/detail` | 阶段数据已够 | A2 |
| **不改** `TodoService` / `SubmitTestService` | 分组/列纯前端 | B/A1 |

### 9.3 测试

| 文件/动作 | 内容 |
|---|---|
| `backend/.../AuditLogSearchTest`（新） | 关键字编号/标题/纯数字、动作、时间、组合、系统级、分页 total |
| `backend/.../RequirementSearchApiTest`（新） | 空/模糊/limit 钳制/权限 |
| `backend/.../RepoScopeConfirmAuditTest`（新） | 人工指定落 `REPO_LINK_CONFIRM`；scope 时间/操作人；无记录 null |
| `backend/.../CommitIdentityPreviewMockTest`（新） | mock=true/false 字段 |
| 现有 `RepoScopeResolverTest/FeatureStoryRepoGateTest` | 回归（审计新增不改变门禁） |
| 前端 Playwright（测试维护） | A1 两档坐标、A2 跟随/锁定/刷新、A3 筛选与中文、B1 ≤3 点击、B2 Mock 切换、折叠持久化/断点、5 屏 1440/1280 截图 |
| 构建门禁 | `npm run typecheck` + `vite build`；`mvn clean test`（含 javaagent）≥299 |

---

## 10. 实施顺序（P1 与视觉分开提交）

1. **后端 P1 接口批次**（A3/B1/B2 + 搜索）：审计参数/VO、repo-scope 字段+审计、预览 `gitlabMock`、需求搜索、V22 索引、测试。**先于前端上线**（旧后端会忽略新参数，筛选会静默失效）。
2. **前端 P1 批次**（与视觉分开 commit）：A1 固定列、A2 阶段跟随、A3 审计 UI、B1 抽屉、B2 预警。
3. **壳 + 主题批次**：`antdTheme/ThemeBridge`、`BasicLayout/SidebarNav/TopBar`、折叠 hook；先只换壳，不改 5 屏布局，便于回退。
4. **B 五屏视觉批次**：逐屏提交（列表→详情→待办→提测→审计），每屏 1440/1280 截图 + DOM 断言。
5. **回归**：`build-all`、`mvn clean test`、Playwright 两档、P1 五条 + 折叠 + 主题截图。

**提交建议**（可单独回退）：`fix(v1.1-p1-a1a2)`、`feat(v1.1-p1-backend)`、`fix(v1.1-p1-a3b1b2)`、`feat(v1.1-shell-theme)`、`feat(v1.1-b-screens-*)`。

---

## 11. 风险与回退

| # | 风险 | 影响 | 处置/回退 |
|---|---|---|---|
| R1 | `ConfigProvider` 全局换 token，影响所有页面 | 5 屏外页面出现细微视觉变化 | 壳/主题单独 commit；先只注入 token 截图对比；异常回退该 commit（其余功能不受影响） |
| R2 | 直接 import `docs/design` 外文件 | dev 拒绝读 / 构建机无 docs | `server.fs.allow:['..']`；构建机无 docs 时加 sync 脚本生成副本（不手写第二份） |
| R3 | 阶段跟随自动切换吞掉编辑 | 用户输入丢失（A2 明确不通过） | `StageFollowContext` 脏注册；`SpecPanel`/`FeatureStoryPanel`/`ConfirmBar` 阻止跟随并提示；未注册面板不阻止 |
| R4 | 审计检索慢 | A3 M 档 <300ms 不达标 | 关键字 3 条 SQL、动作索引 V22；压测验证；回退只回退参数/VO + 索引 |
| R5 | 新前端配旧后端 | 筛选参数被忽略、需求列空白 | 部署顺序后端先行；前端对 `requirementCode/Title` 缺失降级显示 `#id`；发布说明注明 |
| R6 | 固定操作列遮挡数据/1280 仍裁切 | A1 不通过 | 操作列 176 + 更多；两档真实 DOM 坐标验收；必要时再压中间列宽 |
| R7 | 折叠状态闪烁/断点抖动；1280 判定与 UI 媒体查询冲突 | 体验差 / 验收 #8 不通过 | localStorage 惰性初始化 + `data-sider` 首帧；断点按 §12-1 统一为 `≤1280`；<1024 不验收 |
| R8 | `addManualReqLink` 新增审计改变历史语义 | 审计量/测试断言变化 | 与 `confirmLinks` 同动作、detail 区分 `source`；补回归；可回退该 service 改动（scope 元数据仍可读旧确认） |
| R9 | 存量硬编码色值清理不彻底 | token 规则被破坏 | `check:tokens` 只守新增行；B 五屏触及文件迁移；其余登记 debt（见 §12） |

**回退方式**：前端按 commit 回退；后端新增字段/参数为叠加，回退对应 commit 即可；V22 只加索引，`DROP INDEX` 回退；不涉及数据迁移。

---

## 12. 待确认（阶段 1 内定掉）

1. **1280 断点写法冲突（需 UI/Chief 一句话确认）**：UI 规格 §0 写「窄于 1280 自动收起」，但 §6 与验收 #8 写「1280 自动 64」；其 `matchMedia('(max-width: 1279px)')` 在 1280 视口**不匹配**，会与验收 #8 冲突。建议统一为 **`innerWidth ≤ 1280` 自动收起**（`matchMedia('(max-width: 1280px)')`），既满足验收 #8，也覆盖 1280×720。方案默认按「≤1280」写，UI 若坚持 `<1280` 只改 hook 一行。
2. **tokens-B 折叠键名已定**：`sidebar.expandedWidth=224`、`collapsedWidth=64`、`defaultCollapsed=false`、`storageKey=aird_sider_collapsed`、`autoCollapseBelow=1280`、`transitionMs=150`、`easing`、`iconSize=18`；前端直接读，不重复硬编码。右栏 260px 以 UI §2 为准。
3. **A2 脏检查范围**：是否只覆盖 `SpecPanel/FeatureStoryPanel/ConfirmBar` 三处；其余面板有未提交内容时是否也阻止跟随（建议覆盖三处，其余不阻止但可后续补）。
4. **B1 审计落点**：后端 `addManualReqLink` 内写 `REPO_LINK_CONFIRM`（推荐，一次调用）还是前端 add 后再调 confirm（两次调用）；两者都需 `/repo-scope` 增字段。
5. **V22 动作索引**：是否批准新增 `(action, created_at)` 索引（只加索引，无数据迁移）。
6. **全局搜索**：是否本轮实现（B 方案包含；若砍，顶栏搜索框先隐藏，避免假搜索）。

---

## 13. 复核证据（写方案时执行）

```text
git log --oneline -8 → 9c5133e（v1.1 P1 验收口径）、d7a29b7（设计图对齐修复）、cc8d8fb（A/B/C 设计）
grep/read：
  main.tsx:10-18                       仅 colorPrimary/borderRadius
  BasicLayout.tsx:133-157              Sider width 220、dark、无折叠
  RequirementDetail.tsx:111-131        activeStage 保留 prev（A2 根因）
  SubmitTestManage.tsx:207-268         操作列最后、width 300、scroll x max-content
  AuditLogPanel.tsx:297-308            仅数字需求 ID
  AuditLogVO/SystemController          无 requirementCode/Title、无 keyword/action/from/to
  RepoScopeVO                          仅 4 字段；addManualReqLink 不写 REPO_LINK_CONFIRM
  CommitIdentityPreviewVO              无 gitlabMock
  RequirementService.stages/detail     已返回 stages/currentBlock（A2 不缺数据）
grep hardcoded colors frontend/src → 109 处（存量 debt）
```
