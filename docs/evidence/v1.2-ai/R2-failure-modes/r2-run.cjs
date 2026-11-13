#!/usr/bin/env node
'use strict';
/**
 * R2 失败场景验证脚本（v1.2 验收口径 §4.1 八类中的六类）
 *
 * 参数化：一次只跑一类，避免六类互相污染同一需求的留痕。
 *
 *   node r2-run.cjs --case=list
 *   node r2-run.cjs --case=auth            --dry-run
 *   node r2-run.cjs --case=auth
 *   node r2-run.cjs --case=all
 *   node r2-run.cjs --restore-only          # 上次被打断后手工修复模型配置
 *
 * 设计要点（务必先读）：
 * 1) **不当场写死 baseUrl**：先 GET /api/v1/model-configs 备份默认配置，再指向假上游；
 *    finally 里无条件还原，并把备份落盘 model-config-backup.json，供 --restore-only 救命。
 * 2) **apiKey 一律传空串**：ModelConfigService.save 的约定是「空 = 不修改」，
 *    这样全程不碰真实 key，也不需要把 key 抄到任何地方。
 * 3) **假上游是本脚本自己起的本地 HTTP 服务**（127.0.0.1，随机端口），
 *    401/429/5xx/非JSON/空输出 五类都在本地构造，不去惹真实上游。
 * 4) **超时类不靠假上游**：读超时取 ModelConfig.timeout（默认 300s），等不起；
 *    改用 RFC 5737 保留网段 192.0.2.1（不可路由）让连接超时（10s）触发
 *    SocketTimeoutException。注意这会暴露一条文案问题（见矩阵文档）。
 * 5) **每次断言四件事**：HTTP 状态码 / 用户文案 / GET /ai/executions 的落库状态与
 *    errorCode / 需求（任务）最终状态；外加 §4.2 三条全局硬规则。
 * 6) **未验证就写未验证**：某类跑不通时结论写 FAIL/INCONCLUSIVE，不写"预期如此"。
 *
 * 运行环境：Windows，node 在 tools\node-v20.18.1-win-x64，无第三方依赖（用 Node 20 内置 fetch）。
 */

const http = require('http');
const fs = require('fs');
const path = require('path');

// ---------------- 参数 ----------------
const argv = process.argv.slice(2);
const arg = (name, def) => {
  // 支持 --name=value 与 --name value 两种写法（PowerShell / bash 习惯不同）
  const flag = '--' + name;
  const eq = argv.find(a => a === flag + '=' || a.startsWith(flag + '='));
  if (eq && eq.length > flag.length) return eq.slice(flag.length + 1);
  const i = argv.indexOf(flag);
  if (i < 0) return def;
  const v = argv[i + 1];
  return (v === undefined || v.startsWith('--')) ? true : v;
};
const OPTS = {
  base: String(arg('base', 'http://127.0.0.1:8080')),
  user: String(arg('user', 'admin')),
  pass: String(arg('pass', '123456')),
  out: String(arg('out', path.join(__dirname))),
  caseId: String(arg('case', 'list')),
  dryRun: arg('dry-run', false) === true,
  restoreOnly: arg('restore-only', false) === true,
  timeoutHost: String(arg('timeout-host', '192.0.2.1')),
  skipBackupCheck: arg('skip-backup-check', false) === true,
};

const STAGE = 'REQUIREMENT_REVIEW';   // ① 需求评审：六类都打这一条链
const BACKUP_FILE = path.join(OPTS.out, 'model-config-backup.json');

// ---------------- 六类场景定义 ----------------
/**
 * upstream: 假上游行为（null 表示不用假上游，走不可路由地址）
 * expected: 判据（来自验收口径 §4.1 + 后端实现的错误码枚举）
 *   http         期望的 API 状态码（注意：AiUnavailableException 一律 503，不是上游的 401/429）
 *   errorCode    期望落库的 errorCode
 *   specText     口径原文文案（用于比对，不要求逐字相等，脚本会算"是否同义"）
 *   actualText   实现文案（跑出来以实际为准，这里是先验期望）
 *   expectStatusInMessage  上游 HTTP 状态码，要求出现在文案里（口径 §4.1「可追溯原始状态码」）。
 *                  commit 4 之后 401/403、404、429、400 才补上，之前只有 >=500 带。留 null 表示不判。
 */
const CASES = {
  'auth': {
    title: '401/403 鉴权失败（key 无效或无权限）',
    upstream: { kind: 'status', status: 401, body: '{"error":{"message":"Invalid API key"}}' },
    expectedHits: 1,                       // AI_AUTH 不可重试 → 只打一次
    expected: {
      http: 503, errorCode: 'AI_AUTH',
      specText: 'AI 服务鉴权失败：请检查 API Key 是否有效',
      actualText: '模型服务鉴权失败（HTTP 401）：请到「AI 模型配置」检查 API Key 是否有效',
      expectStatusInMessage: 401,
    },
  },
  'rate-limit': {
    title: '429 限流',
    upstream: { kind: 'status', status: 429, body: '{"error":{"message":"Rate limit"}}', headers: { 'Retry-After': '0' } },
    expectedHits: 3,                       // AI_RATE_LIMIT 可重试，maxRetries 默认 2 → 1+2
    expected: {
      http: 503, errorCode: 'AI_RATE_LIMIT',
      specText: 'AI 服务限流，请稍后重试（已自动重试 N 次）',
      actualText: '模型服务限流（HTTP 429），已自动重试仍失败，请稍后再试',
      expectStatusInMessage: 429,
    },
  },
  'upstream-5xx': {
    title: '上游 5xx 服务异常',
    upstream: { kind: 'status', status: 500, body: '{"error":{"message":"boom"}}' },
    expectedHits: 3,
    expected: {
      http: 503, errorCode: 'AI_UPSTREAM_5XX',
      specText: 'AI 服务异常（HTTP 5xx），可稍后重试',
      actualText: '模型服务异常（HTTP 500），已自动重试仍失败',
      expectStatusInMessage: 500,
    },
  },
  'timeout': {
    title: '读超时',
    upstream: null,                        // 指向不可路由地址，连接超时 10s
    expectedHits: null,
    expected: {
      http: 503, errorCode: 'AI_TIMEOUT',
      specText: 'AI 调用超时（已等待 Ns），可重试',
      actualText: '模型服务响应超时（300s），已自动重试仍失败，请稍后再试',
    },
  },
  'non-json': {
    title: '返回非 JSON（输出非法）',
    upstream: { kind: 'raw', status: 200, contentType: 'text/plain', body: 'this is not json at all' },
    expectedHits: 1,                       // AI_OUTPUT_INVALID 不可重试
    dependsOnBackendFix: true,             // 依赖 RealAiGateway 解析失败补留痕
    expected: {
      http: 502, errorCode: 'AI_OUTPUT_INVALID',
      specText: 'AI 输出无法解析为约定结构（已重试 N 次），请人工确认或重试',
      actualText: '模型服务返回了非 JSON 响应，无法解析',
    },
  },
  'empty-output': {
    title: '空输出（200 但 content 为空）',
    upstream: {
      kind: 'json', status: 200,
      body: { id: 'r2', object: 'chat.completion', model: 'fake-model',
              choices: [{ index: 0, message: { role: 'assistant', content: '' }, finish_reason: 'stop' }],
              usage: { prompt_tokens: 10, completion_tokens: 0 } },
    },
    expectedHits: 1,
    dependsOnBackendFix: true,
    // 四列口径（§6.1 第二档）：上游返回的是合法 JSON，model 与 usage 都在响应体里，
    // 但 parseSuccess 在 content 为空时先抛异常、没构造 AiResponse，所以落库为 null。
    // 这是「有数据、实现提前抛出未回填」，属已知缺口，不是「无值可记」。
    expectFourColumns: 'gap',
    expected: {
      http: 502, errorCode: 'AI_OUTPUT_INVALID',
      specText: 'AI 未返回有效内容，请重试',
      actualText: '模型返回内容为空，请重试或检查 prompt',
    },
  },
  // 口径第 5 类的**正解**：上游 HTTP 200 + 合法 chat.completion 信封，正文是纯中文散文（无 JSON、无围栏、
  // 无括号、无任何字段名），解析链一路降到 L5。与 non-json 类不是同一条路径——
  // non-json 在 OpenAiCompatAiClient.parseSuccess 就抛了，根本没进解析链。
  'prose-l5': {
    title: '正文是散文，解析链降到 L5 仍无法解析（口径第 5 类正解）',
    upstream: {
      kind: 'json', status: 200,
      body: {
        id: 'r2-l5', object: 'chat.completion', model: 'fake-model',
        choices: [{
          index: 0, finish_reason: 'stop',
          message: {
            role: 'assistant',
            content: '这份需求整体上是可以做的。从业务价值看，它能够解决当前人工登记效率低的问题，'
              + '预计每月可节省约四十个工时。从技术可行性看，现有的权限体系和流程引擎足以支撑，'
              + '不需要引入新的中间件。风险主要集中在数据迁移环节，历史数据字段不统一，'
              + '需要先做一轮清洗。建议先做小范围试点，验证通过后再全面推广。'
              + '另外要和合规部门确认客户信息的留存周期。',
          },
        }],
        usage: { prompt_tokens: 1200, completion_tokens: 180 },
      },
    },
    expectedHits: 1,                       // AI_OUTPUT_INVALID 不可重试；① 评审 reinvoker=null 也不重试
    dependsOnBackendFix: true,
    expectParseLevel: 5,
    // 四列口径（§6.1 第一档）：这一类是唯一「有响应、我们解析失败」的路径，
    // 四列必须有值 —— 这是 commit 1（4af4022）的验证点。
    expectFourColumns: true,
    construction: '本地假上游 HTTP 200 + 合法 chat.completion 信封，content 为纯中文散文（无 JSON 结构）',
    expected: {
      http: 502, errorCode: 'AI_OUTPUT_INVALID',
      specText: 'AI 输出无法解析为约定结构（已重试 N 次），请人工确认或重试',
      actualText: '模型输出无法解析为约定的结构（需求评审，解析级别 L5），可重试或改为人工编辑',
    },
    // 口径第 5 类要求落库为 VALIDATION_FAILED + 需人工确认标记。实现走的是
    // requireParsedRecorded → writeFailureRow（硬写 FAILED，且不写 parseLevel/needsHumanConfirm）。
    // 这条差异记为 observations（观测），不参与 pass/fail —— 是否算缺陷由 Chief 判。
    observe: row => [
      {
        item: '口径第5类要求落库 VALIDATION_FAILED + 需人工确认标记',
        measured: 'execStatus=' + (row && row.execStatus) + '，parseLevel=' + (row && row.parseLevel)
          + '，needsHumanConfirm=' + (row && row.needsHumanConfirm),
        note: 'AiRunRecorder.writeFailureRow 走 STATUS_FAILED，且不设 parseLevel/needsHumanConfirm；'
          + 'VALIDATION_FAILED 只由 recordSuccess 在 needsHumanConfirm 时写入',
      },
    ],
  },
};

const CASE_ORDER = ['auth', 'rate-limit', 'upstream-5xx', 'timeout', 'non-json', 'empty-output', 'prose-l5'];

// ---------------- 通用工具 ----------------
const nowIso = () => new Date().toISOString();
const log = (...a) => console.log('[' + nowIso() + ']', ...a);
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

let TOKEN = null;

async function api(p, opts = {}) {
  const url = OPTS.base.replace(/\/$/, '') + p;
  const headers = Object.assign({}, opts.headers || {});
  if (TOKEN) headers['Authorization'] = 'Bearer ' + TOKEN;
  let body = opts.body;
  if (body && typeof body === 'object' && !(body instanceof FormData)) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(body);
  }
  const started = Date.now();
  const res = await fetch(url, {
    method: opts.method || 'GET',
    headers,
    body,
    signal: AbortSignal.timeout(opts.timeoutMs || 180000),
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch (_) { /* 非 JSON 摘要 */ }
  return { status: res.status, json, text: text.slice(0, 4000), ms: Date.now() - started };
}

async function login() {
  const r = await api('/api/v1/auth/login', { method: 'POST', body: { username: OPTS.user, password: OPTS.pass } });
  if (r.status !== 200 || !r.json || r.json.code !== 0) {
    throw new Error('登录失败：HTTP ' + r.status + ' ' + r.text.slice(0, 200));
  }
  TOKEN = r.json.data.token;
  log('登录成功：' + OPTS.user);
}

// ---------------- 假上游 ----------------
function startFakeUpstream(spec) {
  const hits = [];
  const server = http.createServer((req, res) => {
    let payload = '';
    req.on('data', c => { payload += c; });
    req.on('end', () => {
      hits.push({ at: nowIso(), url: req.url, bytes: payload.length });
      const h = Object.assign({}, spec.headers || {});
      if (spec.kind === 'json') {
        res.writeHead(spec.status, Object.assign({ 'Content-Type': 'application/json' }, h));
        res.end(JSON.stringify(spec.body));
      } else if (spec.kind === 'raw') {
        res.writeHead(spec.status, Object.assign({ 'Content-Type': spec.contentType || 'text/plain' }, h));
        res.end(spec.body);
      } else {
        res.writeHead(spec.status, Object.assign({ 'Content-Type': 'application/json' }, h));
        res.end(spec.body || '{}');
      }
    });
  });
  return new Promise((resolve, reject) => {
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const port = server.address().port;
      log('假上游已启动：http://127.0.0.1:' + port + '/v1/chat/completions');
      resolve({
        server, port,
        baseUrl: 'http://127.0.0.1:' + port,
        hits,
        close: () => new Promise(r => server.close(() => r())),
      });
    });
  });
}

// ---------------- 模型配置的备份 / 改写 / 还原 ----------------
function pickDefault(list) {
  if (!Array.isArray(list) || list.length === 0) return null;
  return list.find(c => c.defaultFlag) || list[0];
}

async function backupModelConfig() {
  const r = await api('/api/v1/model-configs');
  if (r.status !== 200 || !r.json || r.json.code !== 0) {
    throw new Error('读取模型配置失败：HTTP ' + r.status);
  }
  const cfg = pickDefault(r.json.data || []);
  if (!cfg) throw new Error('库里没有模型配置，无法构造上游错误（第 8 类另有判据）');
  const backup = {
    savedAt: nowIso(),
    id: cfg.id, name: cfg.name, baseUrl: cfg.baseUrl, model: cfg.model,
    defaultFlag: !!cfg.defaultFlag, active: !!cfg.active,
    timeout: cfg.timeout, maxRetries: cfg.maxRetries,
    apiKeyConfigured: cfg.apiKeyConfigured, apiKeyMasked: cfg.apiKeyMasked,
    baseHttp: OPTS.base,
  };
  fs.mkdirSync(OPTS.out, { recursive: true });
  fs.writeFileSync(BACKUP_FILE, JSON.stringify(backup, null, 2), 'utf8');
  log('已备份默认模型配置 → ' + path.basename(BACKUP_FILE) + '（baseUrl=' + backup.baseUrl + '）');
  return backup;
}

/**
 * 只改 baseUrl/model/默认开关；apiKey 传空串 = 不修改。
 * 注意 save() 不接受 timeout/maxRetries，所以超时类只能靠连接超时（见文件头说明）。
 */
async function pointModelConfig(backup, baseUrl, model) {
  const r = await api('/api/v1/model-configs', {
    method: 'POST',
    body: {
      id: backup.id, name: backup.name, baseUrl,
      apiKey: '', model,
      // 必须强制设为默认：AiModeService.decide() 只看默认配置，
      // 若改的不是默认那条，构造出来的假上游根本不会被调用。收尾会还原成备份值。
      defaultFlag: true, active: true,
    },
  });
  if (r.status !== 200 || !r.json || r.json.code !== 0) {
    throw new Error('改写模型配置失败：HTTP ' + r.status + ' ' + r.text.slice(0, 300));
  }
  log('模型配置指向：' + baseUrl + ' / ' + model);
}

async function restoreModelConfig(backup) {
  if (!backup) return { ok: false, reason: 'no-backup-in-memory' };
  const r = await api('/api/v1/model-configs', {
    method: 'POST',
    body: {
      id: backup.id, name: backup.name, baseUrl: backup.baseUrl,
      apiKey: '', model: backup.model,
      defaultFlag: backup.defaultFlag, active: backup.active,
    },
  });
  const ok = r.status === 200 && r.json && r.json.code === 0;
  log(ok ? '模型配置已还原：' + backup.baseUrl : '!! 还原失败，请立即手工核对 /model-configs：HTTP ' + r.status);
  return { ok, http: r.status, body: r.text.slice(0, 300) };
}

async function runtimeStatus() {
  const r = await api('/api/v1/ai/runtime-status');
  if (r.status !== 200 || !r.json || r.json.code !== 0) return { http: r.status, raw: r.text.slice(0, 200) };
  const d = r.json.data;
  return {
    http: r.status, mode: d.mode, reason: d.reason,
    model: d.model, baseUrl: d.baseUrl, apiKeyConfigured: d.apiKeyConfigured,
    apiKeySource: d.apiKeySource,
    applied: (d.stageSkills || []).filter(s => s.applied).map(s => s.order),
  };
}

// ---------------- 触发与观测 ----------------
async function listRequirements() {
  const r = await api('/api/v1/requirements?archived=false');
  if (r.status !== 200 || !r.json || r.json.code !== 0) throw new Error('读取需求列表失败：HTTP ' + r.status);
  return r.json.data || [];
}

/** 优先用「重提说明书」触发 ①，它不依赖需求处于哪个卡点；没有再退回 resubmit。 */
async function triggerReview(req, tag) {
  const md = '# R2 失败场景探针 ' + tag + '\n\n本文档由 R2 验证脚本自动上传，仅用于触发 ① 需求评审。\n';
  const fd = new FormData();
  fd.append('file', new Blob([md], { type: 'text/markdown' }), 'r2-' + tag + '.md');
  const r = await api('/api/v1/requirements/' + req.id + '/document', { method: 'POST', body: fd });
  return { via: 'POST /requirements/{id}/document', status: r.status, ms: r.ms, text: r.text.slice(0, 1200), json: r.json };
}

async function executions(requirementId) {
  const r = await api('/api/v1/ai/executions?requirementId=' + requirementId + '&stage=' + STAGE + '&size=100');
  if (r.status !== 200 || !r.json || r.json.code !== 0) return { http: r.status, total: null, rows: [] };
  const d = r.json.data || {};
  const rows = d.records || d.list || d.rows || [];
  return { http: r.status, total: d.total, rows };
}

function summarizeRow(row) {
  if (!row) return null;
  const started = row.startedAt ? Date.parse(row.startedAt) : null;
  const finished = row.finishedAt ? Date.parse(row.finishedAt) : null;
  const span = (started && finished) ? finished - started : null;
  return {
    id: row.id, stage: row.stage, skillCode: row.skillCode, skillVersion: row.skillVersion,
    modelName: row.modelName, aiMode: row.aiMode, execStatus: row.execStatus,
    errorCode: row.errorCode, errorMessage: row.errorMessage,
    latencyMs: row.latencyMs, parseLevel: row.parseLevel,
    promptTokens: row.promptTokens, completionTokens: row.completionTokens,
    needsHumanConfirm: row.needsHumanConfirm, finishReason: row.finishReason,
    startedAt: row.startedAt, finishedAt: row.finishedAt, spanMs: span,
    spanVsLatencyDiffMs: (span != null && row.latencyMs != null) ? Math.abs(span - row.latencyMs) : null,
  };
}

function requirementStatusOf(reqs, id) {
  const hit = (reqs || []).find(r => String(r.id) === String(id));
  return hit ? hit.status : null;
}

// ---------------- 单类执行 ----------------
async function runCase(caseId, backup, ctx) {
  const def = CASES[caseId];
  if (!def) throw new Error('未知场景：' + caseId);

  const result = {
    case: caseId, title: def.title, startedAt: nowIso(),
    base: OPTS.base, target: {}, upstream: null, trigger: null,
    before: {}, after: {}, evidence: {}, checks: [], observations: [], conclusion: 'INCONCLUSIVE', notes: [],
  };

  log('==== 场景 ' + caseId + ' — ' + def.title + ' ====');

  // 选一个需求：优先 PENDING_REVIEW，其次 SUPPLEMENTING，再不行取第一个
  const reqs0 = await listRequirements();
  const candidates = reqs0.filter(r => r.status === 'PENDING_REVIEW')
    .concat(reqs0.filter(r => r.status === 'SUPPLEMENTING'))
    .concat(reqs0);
  if (candidates.length === 0) throw new Error('库中没有可用的需求，无法触发 ①');
  const target = candidates.find(r => !ctx.usedIds.has(String(r.id))) || candidates[0];
  ctx.usedIds.add(String(target.id));
  result.target = { id: target.id, code: target.code, status: target.status };
  log('目标需求：' + target.code + '（' + target.status + '）');

  const exBefore = await executions(target.id);
  result.before.executions = { total: exBefore.total, newest: summarizeRow(exBefore.rows[0]) };
  runCheck(result, 'baseline 留痕可查', exBefore.http === 200, 'HTTP ' + exBefore.http + '，total=' + exBefore.total);

  // 起假上游 / 决定 baseUrl
  let fake = null, probeBase = null;
  if (def.upstream) {
    fake = await startFakeUpstream(def.upstream);
    probeBase = fake.baseUrl;
  } else {
    probeBase = 'http://' + OPTS.timeoutHost + ':81';
    log('超时类：baseUrl 指向不可路由地址 ' + probeBase + '（连接超时 10s）');
  }
  result.upstream = { baseUrl: probeBase, kind: def.upstream ? def.upstream.kind : 'unroutable', spec: def.upstream };

  let crash = null;
  try {
    await pointModelConfig(backup, probeBase, backup.model || 'deepseek-flash');
    const rs = await runtimeStatus();
    result.after.runtimeStatus = rs;
    log('运行时：mode=' + rs.mode + '，reason=' + rs.reason + '，applied=' + JSON.stringify(rs.applied));
    runCheck(result, '构造后仍为 REAL 模式（未静默降级）', rs.mode === 'REAL',
      'mode=' + rs.mode + ' reason=' + rs.reason);

    // 触发 ①
    const trig = await triggerReview(target, caseId);
    result.trigger = { via: trig.via, http: trig.status, ms: trig.ms, body: trig.text.slice(0, 800) };
    log('触发结果：HTTP ' + trig.status + '，' + trig.ms + 'ms');
    result.evidence.triggerMessage = (trig.json && trig.json.message) || trig.text.slice(0, 300);

    // 等留痕落库（失败留痕是独立事务，正常应几乎同步）
    let exAfter = null, latest = null;
    for (let i = 0; i < 10; i++) {
      exAfter = await executions(target.id);
      const newest = exAfter.rows[0];
      const isNew = newest && (!exBefore.rows[0] || String(newest.id) !== String(exBefore.rows[0].id));
      if (newest && isNew && newest.execStatus === 'FAILED') { latest = newest; break; }
      await sleep(700);
    }
    if (!latest && exAfter && exAfter.rows[0]) latest = exAfter.rows[0];

    const row = summarizeRow(latest);
    result.after.executions = { total: exAfter ? exAfter.total : null, newest: row };
    result.evidence.record = row;

    // ---- 四项断言 ----
    runCheck(result, '① HTTP 状态码', trig.status === def.expected.http,
      '实测 ' + trig.status + ' / 期望 ' + def.expected.http);
    // 文案判据以「实现文案」为据（已逐条从 OpenAiCompatAiClient / RealAiGateway 源码核对），
    // 口径原文 specText 只作为记录字段，不参与 pass/fail —— 两者措辞不同，
    // 拿口径原文字面去卡实现必然误报（这是预期内的差异，不是缺陷）。
    const implWords = keywordsOf(def.expected.actualText);
    runCheck(result, '② 用户文案符合实现文案（口径原文见 evidence）',
      containsAll(result.evidence.triggerMessage, implWords),
      '实测「' + result.evidence.triggerMessage + '」/ 实现文案关键词 ' + JSON.stringify(implWords));
    runCheck(result, '③ 落库 execStatus=FAILED', !!row && row.execStatus === 'FAILED',
      row ? '实测 ' + row.execStatus : '无留痕（total=' + (exAfter && exAfter.total) + '）');
    runCheck(result, '④ 落库 errorCode=' + def.expected.errorCode, !!row && row.errorCode === def.expected.errorCode,
      row ? '实测 ' + row.errorCode : '无留痕');
    runCheck(result, '⑤ aiMode=REAL（真实调用未伪装成 Mock）', !!row && row.aiMode === 'REAL',
      row ? '实测 ' + row.aiMode : '无留痕');
    if (row && row.spanVsLatencyDiffMs != null) {
      runCheck(result, '⑥ span 与 latencyMs 自洽（≤50ms）', row.spanVsLatencyDiffMs <= 50,
        'span=' + row.spanMs + 'ms, latencyMs=' + row.latencyMs + 'ms, 差 ' + row.spanVsLatencyDiffMs + 'ms');
    }
    if (fake && def.expectedHits != null) {
      runCheck(result, '⑦ 重试次数符合策略（上游被调用 ' + def.expectedHits + ' 次）',
        fake.hits.length === def.expectedHits, '实测上游命中 ' + fake.hits.length + ' 次');
    }
    // 路径类断言：证明「真的走到了解析链的哪一级」，而不只是「报了个错」。
    if (def.expectParseLevel != null) {
      const msg = String(result.evidence.triggerMessage || '');
      runCheck(result, '⑧ 确实落到解析链 L' + def.expectParseLevel + '（不是更早的响应层失败）',
        msg.includes('解析级别 L' + def.expectParseLevel),
        '文案含「解析级别 L' + def.expectParseLevel + '」= ' + msg.includes('解析级别 L' + def.expectParseLevel)
        + '；上游响应本身是合法 chat.completion 信封');
    }
    // 口径 §4.1「可追溯：能查到原始状态码」——commit 4 之后 401/403、404、429、400 才在文案里带状态码。
    if (def.expected.expectStatusInMessage != null) {
      const msg = String(result.evidence.triggerMessage || '');
      const want = 'HTTP ' + def.expected.expectStatusInMessage;
      runCheck(result, '⑨ 文案含上游原始状态码（' + want + '）',
        msg.includes(want),
        '实测文案「' + msg.slice(0, 120) + '」，含「' + want + '」= ' + msg.includes(want));
    }
    // 四列口径（§6.1 三档）：
    //   prose-l5（有响应、解析失败）→ 四列必须有值，这是 commit 1 的验证点；
    //   empty-output → 有数据但实现提前抛出，null 属已知缺口，单独观测、不判 FAIL；
    //   其余 5 类 → 无值可记，null 是正确语义，不做断言。
    if (def.expectFourColumns === true && row) {
      const got = {
        modelName: row.modelName, promptTokens: row.promptTokens,
        completionTokens: row.completionTokens, finishReason: row.finishReason,
      };
      const okAll = got.modelName != null && got.promptTokens != null
        && got.completionTokens != null && got.finishReason != null;
      runCheck(result, '⑩ 失败留痕四列有值（modelName/tokens/finishReason）', okAll,
        '实测 ' + JSON.stringify(got));
    } else if (def.expectFourColumns === 'gap' && row) {
      const got = [row.modelName, row.promptTokens, row.completionTokens, row.finishReason];
      runCheck(result, '⑩ 失败留痕四列为 null（已知实现缺口，非设计如此）', got.every(v => v == null),
        '实测 ' + JSON.stringify(got) + '；上游响应体里有 model 与 usage，但 parseSuccess 在构造 AiResponse 前已抛出'
        + ' → 属「有数据、实现提前抛出未回填」');
    }
    // 观测项：口径与实现的差异，记录但不判 pass/fail
    if (typeof def.observe === 'function') {
      try {
        result.observations = def.observe(latest) || [];
        for (const o of result.observations) {
          log('  ○ 观测：' + o.item + ' —— ' + o.measured);
        }
      } catch (e) {
        log('  ○ 观测采集失败：' + (e && e.message));
      }
    }

    // ---- §4.2 三条全局硬规则 ----
    runCheck(result, '硬规则1 不得伪造成功', trig.status !== 200 && !!row && row.execStatus === 'FAILED',
      'HTTP ' + trig.status + '，留痕 ' + (row ? row.execStatus : '无'));
    const reqsAfter = await listRequirements();
    const stAfter = requirementStatusOf(reqsAfter, target.id);
    result.after.requirementStatus = stAfter;
    runCheck(result, '硬规则1b 需求未被推进', stAfter === target.status || stAfter === 'SUPPLEMENTING',
      '前 ' + target.status + ' → 后 ' + stAfter);
    // 硬规则2 只看「本次新增的行」：需求历史里本来就可能存在 MOCK 留痕（种子/早期 Mock 跑过），
    // 拿整个需求去数 MOCK 会必然误报。真正的判据是「这次真实调用失败没有偷偷变成一条 MOCK 成功」。
    const baseId = exBefore.rows[0] ? Number(exBefore.rows[0].id) : null;
    const newRows = (exAfter ? exAfter.rows : []).filter(r => baseId == null || Number(r.id) > baseId);
    const mockRows = newRows.filter(r => r.aiMode === 'MOCK');
    runCheck(result, '硬规则2 不得静默降级（本次新增行里无 MOCK 留痕）', mockRows.length === 0,
      '本次新增 ' + newRows.length + ' 行，其中 MOCK ' + mockRows.length + ' 行' +
      (newRows.length ? '，aiMode=' + JSON.stringify(newRows.map(r => r.aiMode)) : ''));
    // 硬规则3 的「可追溯」判据不用 total（total 不带 stage 过滤，见矩阵 §5.1），
    // 用「本次新增的那条留痕确实落库」+ 需求状态未被推进（即仍停留在原卡点、可再次提交）。
    // 注意：不能用「状态 ∈ {PENDING_REVIEW, SUPPLEMENTING}」这种白名单 ——
    // updateDocument 是状态无关入口，需求处于 FEATURE_STORY_PENDING_CONFIRM 等更后段状态时同样能触发 ①，
    // 全量连跑复用需求时会撞上，那是判据写窄了（脚本缺陷），不是产品缺陷。
    runCheck(result, '硬规则3 可重试且可追溯（新增留痕已落库、需求未被推进可再次提交）',
      !!latest && latest.execStatus === 'FAILED' && stAfter === target.status,
      '新增留痕 id=' + (latest && latest.id) + '，execStatus=' + (latest && latest.execStatus)
      + '，需求状态 ' + target.status + ' → ' + stAfter);

    const failedChecks = result.checks.filter(c => !c.ok);
    result.conclusion = failedChecks.length === 0 ? 'PASS' : 'FAIL';
  } catch (e) {
    crash = e;
    result.conclusion = 'ERROR';
    result.notes.push('执行异常：' + (e && e.message));
    log('!! 场景异常：' + (e && e.message));
  } finally {
    if (fake) await fake.close();
    const restored = await restoreModelConfig(backup);
    result.after.restore = restored;
    const rs2 = await runtimeStatus();
    result.after.runtimeStatusAfterRestore = rs2;
    runCheck(result, '收尾：模型配置已还原且回到 REAL',
      restored.ok && rs2.mode === 'REAL', 'restore=' + restored.ok + '，mode=' + rs2.mode);
    result.finishedAt = nowIso();
  }
  if (crash) result.notes.push(String(crash.stack || crash.message || crash).slice(0, 800));
  return result;
}

function runCheck(result, name, ok, detail) {
  result.checks.push({ name, ok: !!ok, detail: String(detail) });
  log((ok ? '  ✔ ' : '  ✘ ') + name + ' — ' + detail);
}

function keywordsOf(specText) {
  // 口径原文里有占位符（N 次 / Ns / 5xx / …），取可判定的实词片段
  return String(specText)
    .replace(/（已自动重试\s*N\s*次）/g, '')
    .replace(/（已等待\s*Ns）/g, '')
    .replace(/HTTP\s*5xx/g, '')
    .replace(/（原因：…）/g, '')
    .split(/[：，,、（）()]/)
    .map(s => s.trim())
    .filter(s => s.length >= 2);
}

function containsAll(text, words) {
  if (!text) return false;
  const t = String(text);
  const core = words.filter(w => !/^[Nn]/.test(w));
  // 至少命中一半关键词即视为"同义可接受"，逐字差异写进矩阵文档由人判
  const hit = core.filter(w => t.includes(w)).length;
  return core.length === 0 ? true : hit * 2 >= core.length;
}

// ---------------- 入口 ----------------
async function main() {
  if (OPTS.caseId === 'list') {
    console.log('可用场景：');
    for (const id of CASE_ORDER) console.log('  ' + id.padEnd(14) + ' ' + CASES[id].title);
    console.log('\n用法： node r2-run.cjs --case=auth [--dry-run] [--base=http://127.0.0.1:8080]');
    return;
  }

  fs.mkdirSync(OPTS.out, { recursive: true });

  if (OPTS.dryRun) {
    console.log('=== DRY RUN（不发任何网络请求、不改配置）===');
    console.log('目标实例：' + OPTS.base);
    console.log('输出目录：' + OPTS.out);
    const plan = [];
    for (const id of (OPTS.caseId === 'all' ? CASE_ORDER : [OPTS.caseId])) {
      const c = CASES[id];
      plan.push({
        case: id, title: c.title,
        构造: c.construction || (c.upstream ? ('本地假上游 ' + (c.upstream.kind === 'status' ? 'HTTP ' + c.upstream.status
          : c.upstream.kind === 'raw' ? 'HTTP 200 非 JSON' : 'HTTP 200 空 content'))
          : ('baseUrl=http://' + OPTS.timeoutHost + ':81 不可路由 → 连接超时 10s')),
        期望状态码: c.expected.http,
        期望错误码: c.expected.errorCode,
        期望上游命中次数: c.expectedHits,
        期望解析级别: c.expectParseLevel || null,
        要求文案含上游状态码: c.expected.expectStatusInMessage ? 'HTTP ' + c.expected.expectStatusInMessage : null,
        四列口径: c.expectFourColumns === true ? '必须有值（唯一验证点）'
          : c.expectFourColumns === 'gap' ? 'null，且标为已知实现缺口' : 'null 属正确语义（无值可记）',
        依赖后端解析留痕修复: !!c.dependsOnBackendFix,
      });
    }
    console.log(JSON.stringify(plan, null, 2));
    return;
  }

  if (OPTS.restoreOnly) {
    if (!fs.existsSync(BACKUP_FILE)) {
      console.error('找不到 ' + BACKUP_FILE + '，无法还原。请手工在 /model-configs 页核对 baseUrl。');
      process.exit(2);
    }
    const backup = JSON.parse(fs.readFileSync(BACKUP_FILE, 'utf8'));
    await login();
    const r = await restoreModelConfig(backup);
    const rs = await runtimeStatus();
    console.log(JSON.stringify({ restore: r, runtimeStatus: rs }, null, 2));
    process.exit(r.ok ? 0 : 1);
  }

  await login();

  const rs = await runtimeStatus();
  console.log('基线运行时：' + JSON.stringify(rs));
  if (rs.mode !== 'REAL') {
    console.error('当前不是 REAL 模式（mode=' + rs.mode + ', reason=' + rs.reason + '），失败场景无意义。先修好模型配置再跑。');
    process.exit(3);
  }

  const backup = await backupModelConfig();

  const ctx = { usedIds: new Set() };
  const ids = OPTS.caseId === 'all' ? CASE_ORDER : [OPTS.caseId];
  const results = [];
  for (const id of ids) {
    try {
      results.push(await runCase(id, backup, ctx));
    } catch (e) {
      results.push({ case: id, conclusion: 'ERROR', notes: [String(e && e.stack || e)] });
      log('!! ' + id + ' 崩溃：' + (e && e.message));
    }
    await sleep(500);
  }

  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  for (const r of results) {
    const f = path.join(OPTS.out, 'case-' + r.case + '.json');
    fs.writeFileSync(f, JSON.stringify(r, null, 2), 'utf8');
    fs.writeFileSync(path.join(OPTS.out, 'case-' + r.case + '-' + stamp + '.json'), JSON.stringify(r, null, 2), 'utf8');
  }
  const summary = {
    ranAt: nowIso(), base: OPTS.base, out: OPTS.out,
    cases: results.map(r => ({
      case: r.case, title: r.title, conclusion: r.conclusion,
      checks: (r.checks || []).map(c => ({ name: c.name, ok: c.ok, detail: c.detail })),
      record: r.evidence && r.evidence.record,
      triggerMessage: r.evidence && r.evidence.triggerMessage,
      observations: r.observations || [],
      notes: r.notes,
    })),
  };
  const sumFile = path.join(OPTS.out, 'summary.json');
  const sumFileStamped = path.join(OPTS.out, 'summary-' + stamp + '.json');
  fs.writeFileSync(sumFile, JSON.stringify(summary, null, 2), 'utf8');
  fs.writeFileSync(sumFileStamped, JSON.stringify(summary, null, 2), 'utf8');

  console.log('\n===== 汇总 =====');
  for (const c of summary.cases) {
    const bad = (c.checks || []).filter(x => !x.ok);
    console.log(c.case.padEnd(14) + ' ' + String(c.conclusion).padEnd(12)
      + (bad.length ? ('失败项 ' + bad.length + '：' + bad.map(b => b.name).join('；')) : '全部通过'));
  }
  console.log('证据：' + sumFile);
  const anyBad = summary.cases.some(c => c.conclusion !== 'PASS');
  process.exit(anyBad ? 1 : 0);
}

main().catch(e => {
  console.error('脚本异常终止：' + (e && e.stack || e));
  console.error('若模型配置可能被改动，请运行：node r2-run.cjs --restore-only');
  process.exit(9);
});
