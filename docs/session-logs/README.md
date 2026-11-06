# 沟通记录（Session Logs）

本目录保存与 AI 协作过程中的完整对话记录，用于在多个平台之间共享开发进度与决策链。

## 文件

| 文件 | 覆盖范围 | 体积 | 说明 |
|---|---|---|---|
| `2026-11-06-session-01.jsonl` | 2026-10-01 ~ 2026-11-06 | ~20 MB | 平台从零搭建到 V2.0 的完整协作记录 |

## 格式

标准 JSONL：每行一个 JSON 对象，代表一次事件。常见 `type`：

| type | 含义 |
|---|---|
| `message` + `role=user` | 用户输入 |
| `message` + `role=assistant` | AI 回复，含 `reasoning`（推理过程）与 `content`（最终输出） |
| 工具调用结果 | 命令输出、文件读写结果，嵌在 `toolResult` / `rawContent` 中 |

读取示例：

```bash
# 只看用户说了什么
python3 -c "
import json
for line in open('2026-11-06-session-01.jsonl'):
    o = json.loads(line)
    if o.get('type')=='message' and o.get('role')=='user':
        c = o.get('content')
        t = ' '.join(x.get('text','') for x in c if isinstance(x, dict)) if isinstance(c, list) else str(c)
        if t.strip(): print('---'); print(t[:500])
"
```

## 已做的脱敏

入库前已处理，可安全放在 **Private** 仓库：

1. **剥离运行环境注入块**：`<system-reminder>`、`<task-notification>`、`<additional_data>` 共 91 处。这些是每次会话注入的平台说明（文件读写规则、工具规范等），不是对话内容，且包含内部实现细节。
2. **凭证扫描**：`ghp_*`、`github_pat_*`、`AKIA*`、`sk-*`、RSA 私钥 —— **0 处真实命中**。`glpat-*` 的 8 处均为源码测试常量（`glpat-SECRET-1234567890` 等假值）。出现的 `Bearer eyJ...` 均为被截断的片段（仅头部 + 长度标记），不是可用 token。
3. **保留的内容**：`123456`（演示账号密码，源码中本来就是明文）、`JWT_SECRET` 默认值（源码中可见）、沙箱路径与端口 —— 这些在源码里同样存在，非新增泄漏面。

> 仍建议保持仓库为 **Private**：源码 `application.yml` 的 JWT 默认密钥一旦公开，任何人可据此伪造 token 登录未改配置的实例。

## 注意

- 本文件是**快照**，不随对话实时更新；后续会话会以新文件名追加。
- 记录中包含 AI 的中间推理与失败尝试（例如多次重启服务、压测调参），这是刻意保留的——它反映了真实的决策过程，包括走错的路。
