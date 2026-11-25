# AGENTS.md — 协作者必读（人或 AI，任何平台）

> 本文件是接入本项目的**第一入口**。无论你在哪个平台、用什么工具接手，先读完这一页。
> 详细进度、待决策事项、性能结论见 [`docs/PROGRESS.md`](docs/PROGRESS.md)。

## 项目一句话

面向银行研发部门的「需求端到端 AI 研发交付平台」：八阶段流水线（① 需求评审 → ② 需规生成 → ③ 需规评审 → ④ 特性故事 → ⑤ 代码生成+评审 → ⑥ 单测生成+验证 → ⑦ 接口案例测试 → ⑧ 测试报告，**口径以 `MergedStageEnum` 为准**；「仓库与交付设定」是 ④ 之后的独立页面，不是流程阶段）+ RBAC + AI 生成 + 提测/投产 + 仓库代码记忆。
Java 17 / Spring Boot 3.2.5 / JPA / Flyway / H2，前端 React 18 + Vite + TS + AntD 5，**单 Jar 一体化部署**。

---

## 铁律（违反过一次，代价都很实在）

### 1. 每次代码更新后必须同步到 GitHub

**这是本项目最优先的约定。** 无论在哪台机器、哪个平台开发，只要改了代码，就要同步：

```bash
./sync.sh "说明这次改了什么"      # 提交 + 推送 + 校验，一条命令
```

推送前脚本会检查远程是否领先，避免分叉。远程是 `git@github.com:winc218/ai-rd-platform.git`（private，`main`）。
**不要**攒着一堆改动最后一次性推——换平台时丢的是全部进度。

> **SSH 不可用时改用 HTTPS + PAT**（22 端口不通、本机没有部署密钥的机器很常见）。
> Windows 上 schannel 可能报 `SEC_E_NO_CREDENTIALS`，必须显式指定 openssl backend；token **只从环境变量取，不落盘、不进 `.git/config`**：
>
> ```bash
> git -c http.sslBackend=openssl \
>     -c http.extraHeader="AUTHORIZATION: basic $(printf 'x-access-token:%s' "$GITHUB_PAT" | base64 -w0)" \
>     push origin main
> ```
>
> 首次拉取同理（`clone`/`fetch` 加同样两个 `-c`）。`git remote -v` 里应始终是无凭证的裸地址。

### 2. 构建必须走 `./build-all.sh`，不要只 `mvn package`

前者才会把前端 `dist` 打进 jar 的 `BOOT-INF/classes/static` 并做自检。只改源码不重新打包，用户访问到的还是旧界面——这个坑踩过，用户看到的是两天前的页面。

**前端产物形态若变（如改用内联脚本），改 `build-all.sh` 自检② 的判据，不要改回 `warn`**——fail-open 的后果是整页无 JS 却打印「自检通过」。判据认的是 `build-all.sh` 里那句 `自检失败②：index.html 中没有解析到任何 assets` 的分支（用文案做锚，别记行号，这个文件常因插入而移位）。同理，自检⓪ 与自检② 的前件都不能空转：前件为空时判据不是「通过」，是「不成立」。

### 3. 测试计数必须用 `mvn clean test`

`backend/target/` 里残留的 surefire 报告会让总数虚高（曾报「266 全绿」实为 264）。看到数字先怀疑是不是没 clean。

### 4. 界面缺陷必须在**真实入口**用浏览器验证

单元测试抓不到「数字闪一下」这类瞬时问题。必要手段：Playwright 驱动 Chromium，以 25ms 间隔采样 DOM，对比「出现过哪些状态」而非只看某一帧截图。

### 5. 门禁类校验必须放在 `stateMachine.transition` 之前

放之后会导致状态先推进再报错，用户看到「被拒了但状态变了」。

### 6. 阶段确认权按 `MergedStageEnum.getConfirmRole()` 判定

只改数据库授权**不生效**，必须同步改枚举。

---

## 快速上手

```bash
./check-env.sh          # 环境自检（JDK/Maven/Node/端口）
./build-all.sh          # 一体化构建 + 自检
java -jar backend/target/ai-rd-platform-1.0.0.jar
# 打开 http://localhost:8080
```

演示账号：`admin` / `reqm` / `dev` / `qa` / `biz`，密码均为 `123456`。
阶段确认权：①④ 需求管理员、③ 开发人员、⑧ **QA**；②⑤⑥⑦ 为 AI 自动流转，**无人工确认**（口径见 `MergedStageEnum.getConfirmRole()`）。

## 文档索引

| 文件 | 内容 |
|---|---|
| `README.md` | 项目介绍、技术栈、部署方式、数据库切换 |
| `docs/PROGRESS.md` | **当前进度、近期修复、待决策事项、压测结论** |
| `docs/product/` | **产品全貌**：PRD、架构设计、交互原型（HTML 可直接打开）、四轮设计校验、8 份开发验证报告。先读其中的 `README.md` 索引 |
| `docs/system_design.md` | 系统设计（比 `docs/product/02-架构设计.md` 更贴近当前代码） |
| `docs/session-logs/` | 历史协作记录快照（含更新与脱敏三步法） |

> **接手顺序建议**：`AGENTS.md`（本页）→ `docs/PROGRESS.md`（现在到哪了）→ `docs/product/README.md`（这套产品是怎么设计出来的）→ 代码。

## 不要做的事

- **不要**删除 `.codebuddy/` 目录（项目数据，非缓存）
- **不要**把 `node_modules`、`target`、`data/`、`_delivery/` 提交进仓库（`.gitignore` 已排除）
- **不要**把真实 token / 密钥写进任何提交。历史会话记录入库前必须脱敏并**回读自检残留为 0**
- **不要**在生产库上执行「系统管理 → 数据维护」的清除，除非确认要开始真实使用

## 环境建议（一次性，省很多眼力）

`docs/product/` 下有大量**中文文件名**。Git 默认会把它转义成八进制（`docs/product/03-\344\272\244\344\272\222...`），在任何终端或 IDE 里都很难读。先执行一次：

```bash
git config --global core.quotepath false
```

另外，若用 Windows 且看到 `build-all.bat` 报「此时不应有 xxx」，是换行符被转成了 LF —— 执行 `git add --renormalize .` 后重新检出即可（`.gitattributes` 已声明 `*.bat eol=crlf`）。
