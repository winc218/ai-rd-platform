# frontend/scripts

前端没有引入测试框架（没有 vitest / jest），这里放两类东西：

1. `*.test.mjs` —— **契约断言**，纯 node 脚本，把被测的 pure TS 用 esbuild 转译后 import 进来断言
2. `fake-gitlab.mjs` —— 测试替身，用来稳定复现一个线上状态

两者都不需要安装任何依赖：只用到仓库里已有的 `esbuild` 和 node 内置模块。

## 跑契约断言

```bash
cd frontend
node scripts/codegen-status-copy-contract.test.mjs   # 53 条
node scripts/codegen-template-contract.test.mjs      # 14 条
node scripts/identity-claim-contract.test.mjs        # 25 条
node scripts/provider-contract.test.mjs              # 25 条
```

退出码非 0 表示有失败，可以直接挂到 CI 里。从哪个目录跑都行（脚本用
`import.meta.url` 定位自身，不依赖 cwd）—— 早先依赖 `process.cwd()` 时，从仓库根跑会误报失败。

转译产物写在脚本同级的 `.tmp-*/` 下（见 `.gitignore`）。这里不落系统临时目录，是本机的
WindowsApps 重定向会让 `mkdtemp` 报 EPERM。

## 假 GitLab

```bash
node scripts/fake-gitlab.mjs                          # 8091，提交返回 201 但无 id
FAKE_MODE=normal node scripts/fake-gitlab.mjs         # 提交返回 201 带 id
FAKE_PORT=8092 node scripts/fake-gitlab.mjs           # 换端口
```

**它解决什么问题**：真实的 GitLab 不会恰好在你需要的时候返回一个「没有 id 的 201」，
所以「提交发出去了、但我们没拿到 commit id」这条路径没法靠真链路反复验证。
这个服务故意制造那个响应，让任务稳定落到 `COMMIT_UNCONFIRMED`（提交待核对）。

`FAKE_MODE=normal` 不是多余的：没有「带 id 的正例」，就验不了
「有 sha 的任务不该渲染待核对卡」这条断言 —— 它会变成空对空。

怎么把它接上去、以及接之前必须先备好哪四样数据（用户 Git 身份、个人凭据、
仓库牵头人、已确认的特性故事），都写在脚本开头的注释里。缺一样都走不到提交那步。

> 这是测试替身，只该指向临时实例。指向真实环境等于让所有提交都判定为「结果未知」。
