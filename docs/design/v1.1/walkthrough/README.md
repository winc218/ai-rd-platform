# B 方案逐屏走查 · 基线与方法

> 目的：前端交付 B 版构建后，用真实页面 1440/1280 截图与 `docs/design/v1.1` 定稿逐屏对比，输出偏差清单。
> 状态：**复检完成**（`main @ b0968fa`，8080 真实构建）：首轮 1 P0 / 4 P1 / 13 P2 → **P0/P1 清零**，剩余 P3 打磨；结论见 `../走查偏差-v1.1-B.md` §8。

## 1. 定稿基线（`tools/walkthrough/design-baseline.json`）

从 `preview.html` 的 B 两态 5 屏实测提取：

| 项 | 展开 | 收起 |
|---|---|---|
| 侧栏宽 | 224 | 64 |
| 内容区宽（1440） | 1216 | 1376 |
| 页面标题字号 | 20px | 20px |
| 表头高度（列表/详情/审计） | 37 | 37 |
| 表头高度（提测） | 39 | 39 |
| 筛选条高度（列表/提测/审计） | 48 | 48 |
| 详情阶段轨宽 | 210 | 210 |
| 详情上下文栏宽 | 260 | 260 |
| 待办右栏宽 | 300 | 300 |

## 2. 抓取口径

脚本：`tools/ui-audit/capture-real-b.cjs`（工作区工具，不随仓库提交）

- 组合：1440×900 / 1280×800 × 展开 / 收起 × 5 屏 = 20 张。
- 5 屏：`/requirements`、`/requirements/{id}`、`/todos`、`/submit-test`、`/system-manage/audit`。
- 每个组合记录：侧栏宽、内容区宽、`html[data-sider]`、`data-testid=app-sider` 的 `data-collapsed`、切换按钮 `aria-label/aria-expanded/可见性`、自动收起提示、表格表头/行高、固定操作列单元格数、表格溢出、收起态 tooltip 文案、页面顶层结构。
- 1280 期望：无论记忆值都收起为 64，且 `storage` 不被覆盖；按钮隐藏，显示「窗口过窄，已自动收起」。
- 1440 期望：展开 224 / 收起 64；切换按钮在侧栏底部；收起态 tooltip 显示菜单名。

## 3. 判定与等级

| 等级 | 判据 |
|---|---|
| P0 | 侧栏/内容区宽度偏差 >2px；折叠态未生效或首帧跳动；1280 未自动收起；1440 表格仍需横向滚动才能看到操作列；页面溢出 |
| P1 | 标题字号 ±1px 以上；表头/行高偏差 >4px；阶段轨/上下文栏宽度偏差 >4px；切换按钮/ tooltip/aria 缺失；筛选条或分组结构缺失 |
| P2 | 1~4px 间距/圆角/阴影偏差；非 token 色值；图标/文案细节 |

## 4. 2K 档（2560 / 2048 / 1920 / 1440 / 1280）

- 规格：`../2K视觉规格-v1.1.md`，参数在 `tokens-B.json → responsive`（11-08 22:05 定稿：表格 1840/1760/1632、密度阈值 1100、单行 60、≥2560 壳 1920 含 40 内边距）。
- 抓取：`tools/ui-audit/capture-2k.cjs` → `walkthrough/2k/`（50 张：五档 × 5 屏 × 展开/收起）；表单补拍 `walkthrough/2k/form/`（15 张：用户管理/弹窗/配置页 × 五档）。
- 首轮基线（2K 未接入，归档 `walkthrough/2k-before-fix/`）：2560 内容 2336 / 表格 2272 / 右栏 260 / 表头 37 / 行高 55；2048 内容 1824 / 表格 1760 / 260/37/55；1920 内容 1696 / 表格 1632 / 260/37/55。
- 复检（`26fdc35` + 配置页 `d469303`）：`check2k.cjs` **145/145**、`verify-2k-break.cjs` **31/31**；2560 壳 1920 / 表 1840、2048 表 1760、1920 表 1632、1440/1280 回归不变；首轮 P1×3 + P2×3 清零，配置页限宽 P2 已修复（嵌入入口 1400 / 卡 1400）。
- 偏差与复检结论：`../2K走查偏差-v1.1.md`（§1–§6 首轮、§7 复检）。

## 5. Token 硬编码扫描

脚本：`tools/ui-audit/scan-colors.cjs`

- 当前基线（`681e5e5`）：39 个文件、483 处颜色字面量（`index.css` 294 处）。
- B 交付后：扫描 `git diff 681e5e5..HEAD -- frontend/src` 新增行；`theme/` 与 `index.css` 的 `var(--aird-*)` 白名单外出现新 hex/rgb → P1 及以上。
- 运行期再扫一趟实际渲染颜色：与 `tokens-B.json` 的 `token`/`components` 色板比对，非灰阶且不在色板内 → 记 P2/P1。

## 6. 产物

| 路径 | 内容 |
|---|---|
| `tools/walkthrough/design-baseline.json` | 定稿 10 个状态的实测基线 |
| `walkthrough/before-p1/` | 改造前（P1 构建）20 张 1440/1280 截图 |
| `walkthrough/before-p1-measurements.json` | 改造前测量（侧栏 220 / 内容区 1220，作为对照） |
| `walkthrough/real/` | 复检 20 张 + 3 张故事表滚动图（`b0968fa`） |
| `walkthrough/round1-eda9935/` | 首轮 20 张 + 测量（问题现场，供对照） |
| `walkthrough/real-measurements.json` | 复检测量（侧栏 224/64、内容 1216/1376，故事表 616/616） |
| `walkthrough/element-measurements.json` | 首轮页面元素测量（问题定位用） |
| `walkthrough/hardcoded-colors.json` | 全量与 diff 新增硬编码颜色（新增行仅 index.css 兜底变量，463 处存量） |
| `走查偏差-v1.1-B.md` | 首轮偏差清单 + §8 二轮复检结论 |
| `walkthrough/2k/` | 五档 50 张 + `measurements.json`（复检 `26fdc35`） |
| `walkthrough/2k/form/` | 用户管理（含弹窗）与代码生成配置 15 张（五档） |
| `walkthrough/2k-before-fix/` | 首轮 30 张 + measurements（2K 未接入时基线，供对照） |
| `../2K视觉规格-v1.1.md` | 2K 断点、max-width、行高、右栏宽与验收判据 |
| `../2K走查偏差-v1.1.md` | 2K 首轮偏差（P1×3 + P2×4）与 §7 复检结论 |
