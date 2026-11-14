/**
 * 假 GitLab —— 用来**稳定复现**「提交已发出、但没拿到 commit id」那个状态。
 *
 * ## 为什么需要它
 *
 * 线上那个洞长这样：`GitLabApiClient.commitFiles` 收到 2xx 但响应体里**没有 id** 时返回 null，
 * 而 `PlatformGenCoordinator` 早期版本仍然把任务置成 `PUSHED` —— 页面显示「已推送」，
 * 代码却可能根本没进仓。现在任务会落到 `COMMIT_UNCONFIRMED`（提交待核对），
 * 但**真实 GitLab 不会恰好在你需要的时候返回一个没有 id 的 201**，所以这件事没法靠真链路反复验证。
 *
 * 要持续验证它，只能自建一个「会错误地返回成功」的对面。这就是本脚本。
 *
 * ## 用法
 *
 * ```bash
 * node frontend/scripts/fake-gitlab.mjs                 # 默认 8091，模式 no-commit-id
 * FAKE_MODE=normal node frontend/scripts/fake-gitlab.mjs  # 反例：正常的 201 带 id
 * FAKE_PORT=8092 node frontend/scripts/fake-gitlab.mjs    # 换端口
 * ```
 *
 * 两个模式的区别只有 `POST /repository/commits` 一处：
 *
 * | 模式            | 响应                                | 任务最终状态         |
 * |-----------------|-------------------------------------|----------------------|
 * | `no-commit-id`  | `201` + `{short_id,title,message}`  | `COMMIT_UNCONFIRMED` |
 * | `normal`        | `201` + `{id: <40 位 sha>, ...}`    | `PUSHED`（有 sha）   |
 *
 * `normal` 模式不是多余的：没有它就无法验证「有 sha 的正例页面上不该出现待核对卡」，
 * 那条断言会变成空对空。
 *
 * ## 把它接上去（改的是运行中实例的配置，不碰代码）
 *
 * `PUT /api/v1/system/codegen-config`，**必须是嵌套的 gitlab 对象**（平铺字段会被静默忽略，踩过）：
 *
 * ```json
 * {
 *   "maxConcurrency": 4, "queueCapacity": 100, "lockTtlSeconds": 1800,
 *   "lockStore": "memory",
 *   "gitlab": {
 *     "enabled": true, "mock": false,
 *     "endpoint": "http://127.0.0.1:8091",
 *     "defaultBranch": "main", "timeoutSeconds": 5
 *   },
 *   "embeddingEnabled": false, "retrievalMode": "keyword",
 *   "identityPath": "AUTO_PATH_A", "allowServiceAccountImpersonation": false,
 *   "claimRequireAllRepos": true, "multiRepoStrategy": "STRICT",
 *   "rejectRollbackNode": "AUTO_BY_DEFECT", "retryDefault": 3
 * }
 * ```
 *
 * ## 光起这个服务还不够 —— 前置数据缺一个都走不到提交那步
 *
 * 1. **用户 Git 身份**：`PUT /api/v1/users/{id}/git-identity`
 *    body `{"gitName":"…","gitEmail":"…","gitAccountRef":"…"}`
 *    邮箱必须在 `@abc-bank.com` 白名单域内，且**全局唯一**（`dev@abc-bank.com` 已被 dev 用户占用）。
 * 2. **个人 Git 凭据**：`POST /api/v1/users/me/git-credentials`
 *    body `{"credentialType":"PAT","secret":"…","scope":"read_repository,write_repository"}`
 *    （字段名是 `secret`，不是 `token`；空值报「凭据明文不能为空」）
 * 3. **仓库牵头人**：`POST /api/v1/repos/{id}/leaders` body `{"leaderId": <User.id>}`
 *    （字段名是 `leaderId`，不是 `userId`）
 * 4. **需求里要有已确认的特性故事**，否则 `POST /code-gen/tasks` 直接 409
 *    「本需求还没有确认的特性故事，无法生成代码」。
 *
 * 缺第 1、2 条时任务会 FAILED，错误摘要是「牵头人未绑定 Git 个人凭据……故阻断。」
 * —— 那是另一条路径，不是本脚本要复现的。
 *
 * ## 这个服务的 `/users` 为什么要回显调用方传的邮箱
 *
 * 提交前的身份校验 R3 会拿牵头人邮箱去 GitLab 查注册用户。查不到就报
 * 「邮箱未注册为 GitLab 用户：xxx@abc-bank.com」并直接 FAILED，根本走不到提交。
 * 所以这里不能写死某一个邮箱 —— 按 `search` 参数回显匹配的那个。
 *
 * ## 不要做的事
 *
 * 这是**测试替身**，只该指向临时实例（如 `--server.port=8089`）。
 * 指向真实环境意味着「所有提交都会被判定为结果未知」，别这么干。
 */
import http from 'node:http';

const PORT = Number(process.env.FAKE_PORT || 8091);
const MODE = process.env.FAKE_MODE === 'normal' ? 'normal' : 'no-commit-id';

/** 已注册的 GitLab 用户（按 `search` 参数回显其中一个）。 */
const USERS = [
  { id: 1, username: 'dev', email: 'dev@abc-bank.com', name: '张开发' },
  { id: 2, username: 'admin', email: 'admin@abc-bank.com', name: '安平台' },
  { id: 3, username: 'qa', email: 'qa@abc-bank.com', name: '齐质量' },
];

const FULL_SHA = 'a1b2c3d4e5f60718293a4b5c6d7e8f9012345678';

const send = (res, code, body) => {
  const payload = body == null ? '' : JSON.stringify(body);
  res.writeHead(code, {
    'Content-Type': 'application/json',
    'Content-Length': Buffer.byteLength(payload),
  });
  res.end(payload);
};

const log = (...a) => console.log(new Date().toISOString(), ...a);

http
  .createServer((req, res) => {
    let raw = '';
    req.on('data', (c) => (raw += c));
    req.on('end', () => {
      const url = req.url || '';
      log(req.method, url, raw ? `body=${raw.slice(0, 120)}` : '');

      // 用户查询：按 search 回显匹配的那个（提交前身份校验 R3 靠它）
      if (url.includes('/users')) {
        const q = new URL(url, 'http://x').searchParams.get('search') || '';
        const hit = USERS.find((u) => u.email === q || u.username === q) || USERS[0];
        log('  -> users 回显', hit.email);
        return send(res, 200, [hit]);
      }

      // 建提交：这是整个脚本唯一有意义的分歧点
      if (url.includes('/repository/commits')) {
        if (MODE === 'normal') {
          log('  -> 201 带 commit id（正常路径，任务应推进到 PUSHED）');
          return send(res, 201, {
            id: FULL_SHA,
            short_id: FULL_SHA.slice(0, 8),
            title: 'fake commit',
            message: 'fake commit',
          });
        }
        // 故意不给 id：复现「2xx 却拿不到 commitId」→ COMMIT_UNCONFIRMED
        log('  -> 201 但无 commit id（这是故意的，任务应落到 COMMIT_UNCONFIRMED）');
        return send(res, 201, { short_id: '', title: 'fake commit', message: 'fake commit' });
      }

      if (url.includes('/repository/branches')) {
        return send(res, 201, { name: 'main', commit: { id: FULL_SHA } });
      }

      if (url.includes('/merge_requests')) {
        return send(res, 201, { id: 1, iid: 1, web_url: `http://127.0.0.1:${PORT}/mr/1` });
      }

      // 文件 / 归档等读路径：404，让「分支上有没有内容」的判定落到空分支
      return send(res, 404, { message: '404 Not Found' });
    });
  })
  .listen(PORT, '127.0.0.1', () => {
    log(`假 GitLab 监听 http://127.0.0.1:${PORT} 模式=${MODE}`);
    if (MODE === 'no-commit-id') {
      log('  → 提交响应 201 但无 id：任务会落到 COMMIT_UNCONFIRMED');
    } else {
      log('  → 提交响应 201 带 id：任务会正常推进到 PUSHED');
    }
  });
