/**
 * ⑤ 代码生成「任务列表顺序」契约断言（无测试框架，用 esbuild 转译后直接跑）。
 *
 * 跑法：node scripts/codegen-task-order-contract.test.mjs
 *
 * <p><b>为什么顺序要写断言：</b>面板里 `tasks[0]` 同时承担两件事——</p>
 * <ol>
 *   <li>「现在显示哪条任务」（状态流转条、冲突报告、模式判定都读它）；</li>
 *   <li>「凭什么证据说话」（它的 `skillRunId` 决定 ⑤ 产出归属是真实 / 演示 / 未确认）。</li>
 * </ol>
 *
 * <p>第 2 件事是 2026-11-15 才加上的，于是原来的隐含约定「第一条就是当前那条」变成了
 * 会撒谎的假设：后端 `CodeGenTaskRepository.findByRequirementId` 没有 ORDER BY，
 * 接口按插入顺序返回，`tasks[0]` 是<b>最老</b>那条。需求 `371104115318784` 的真实现场是：</p>
 *
 * <pre>
 * 371104781815808  MODE_SELECTED  skillRunId=null            ← 最老，从没跑过
 * 371106972139520  FAILED         skillRunId=371109626163200
 * 371110417448960  FAILED         skillRunId=371112957218816  ← 最新，留痕 aiMode=REAL
 * </pre>
 *
 * <p>页面拿第一条去问留痕，只能得到「未确认」或演示态，而真跑过真实模型的那个任务就在
 * 下面两行——<b>方向反了也是谎报</b>，和把真代码标成占位模板是同一类错误。</p>
 *
 * <p>所以顺序必须变成确定语义：<b>最新的在前</b>，让「徽标说的任务」和「表格第一行」
 * 是同一个任务，并且它带的是本任务自己的留痕。</p>
 */
import { build } from 'esbuild';
import { mkdirSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

// 路径从脚本自身位置推导，不用 cwd（从仓库根跑也不会误报失败 1）。
const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const OUT = join(FRONTEND, 'src', 'utils', 'codegenTaskOrder.ts');

let failures = 0;
let total = 0;
function check(name, actual, expected) {
  total += 1;
  const a = JSON.stringify(actual);
  const e = JSON.stringify(expected);
  if (a === e) {
    console.log(`OK   ${name}  = ${a}`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  期望 ${e}，实际 ${a}`);
  }
}
function checkContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && haystack.includes(needle)) {
    console.log(`OK   ${name}  含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  期望含「${needle}」，实际 ${JSON.stringify(haystack)}`);
  }
}

// 系统临时目录在本机 EPERM（WindowsApps 重定向），改在脚本同级的 .tmp 下建目录。
const dir = join(HERE, '.tmp-codegen-task-order');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
const outfile = join(dir, 'codegenTaskOrder.mjs');
try {
  await build({
    entryPoints: [OUT],
    outfile,
    bundle: true,
    format: 'esm',
    logLevel: 'silent',
  });
} catch (e) {
  console.error('esbuild 转译失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(outfile).href);

// ---------- 1. 空值与非法输入：不抛、给空数组（页面别因为一条脏数据白屏） ----------
check('null → 空数组', m.sortTasksNewestFirst(null), []);
check('undefined → 空数组', m.sortTasksNewestFirst(undefined), []);
check('非数组 → 空数组', m.sortTasksNewestFirst({ id: 1 }), []);
check('空数组 → 空数组', m.sortTasksNewestFirst([]), []);
check('单条 → 原样', m.sortTasksNewestFirst([{ id: 7 }]).map((t) => t.id), [7]);

// ---------- 2. 顺序语义：最新的（id 最大）在前 ----------
const realPayload = [
  { id: 371104781815808, status: 'MODE_SELECTED', skillRunId: null },
  { id: 371106972139520, status: 'FAILED', skillRunId: 371109626163200 },
  { id: 371110417448960, status: 'FAILED', skillRunId: 371112957218816 },
];
const ordered = m.sortTasksNewestFirst(realPayload);
check(
  '真实 3 条任务 → 最新在前',
  ordered.map((t) => t.id),
  [371110417448960, 371106972139520, 371104781815808],
);

// 这是本轮缺陷的核心：排序前 tasks[0] 是最老那条（skillRunId=null），
// 排序后 tasks[0] 必须带上真实留痕 id，页面才可能说出「本任务由真实模型产出」。
check('排序后第一条就是带真实留痕的那条任务', ordered[0].skillRunId, 371112957218816);
check('排序前第一条没有留痕（缺陷现场，用于对照）', realPayload[0].skillRunId, null);

// 乱序输入同样按 id 降序（不依赖后端偶然的插入顺序）
const shuffled = [{ id: 5 }, { id: 99 }, { id: 31 }];
check('乱序输入 → 降序', m.sortTasksNewestFirst(shuffled).map((t) => t.id), [99, 31, 5]);

// ---------- 3. 不许原地改：调用方可能还持有原数组 ----------
const beforeIds = realPayload.map((t) => t.id);
const result = m.sortTasksNewestFirst(realPayload);
check('入参数组顺序不被改动', realPayload.map((t) => t.id), beforeIds);
total += 1;
if (result !== realPayload) {
  console.log('OK   返回的是新数组，不是入参引用');
} else {
  failures += 1;
  console.log('FAIL 返回了入参同一个引用，原地排序会污染调用方的数据');
}

// ---------- 4. 脏数据：缺 id 的排最后，但一条都不能丢 ----------
const withBad = [{ id: 3 }, { status: 'NO_ID' }, { id: 9 }, { id: null }, { id: '' }];
const sortedBad = m.sortTasksNewestFirst(withBad);
check('有 id 的在前且降序', sortedBad.slice(0, 2).map((t) => t.id), [9, 3]);
check('缺 id / 空 id 的排到最后', sortedBad.slice(2).map((t) => t.status ?? t.id), ['NO_ID', null, '']);
check('长度不变（不丢任务）', sortedBad.length, 5);

// ---------- 5. id 的类型：字符串 id 也要按数值比较，不能按字典序 ----------
// '9' 与 '31' 按字符串比会得到 '9' > '31'（字典序），按数值比才是 31 > 9。
check(
  '字符串 id 按数值降序（不是字典序）',
  m.sortTasksNewestFirst([{ id: '9' }, { id: '31' }]).map((t) => t.id),
  ['31', '9'],
);
check(
  '数字与字符串混用也能比较',
  m.sortTasksNewestFirst([{ id: '371110417448960' }, { id: 371104781815808 }]).map((t) => t.id),
  ['371110417448960', 371104781815808],
);

// ---------- 6. 稳定性：id 相同（或都缺失）时保留原相对顺序 ----------
const dup = [{ id: 7, tag: 'a' }, { id: 7, tag: 'b' }, { id: 7, tag: 'c' }];
check('同 id 保持原相对顺序', m.sortTasksNewestFirst(dup).map((t) => t.tag), ['a', 'b', 'c']);

// ---------- 7. 接口层接线：直接喂一个真实形状的 ApiResponse ----------
// 3 个消费点（CodeGenModePanel / CodeGenStagePanel / DeliverySetting）都读 `resp.data.data[0]`，
// 所以排序必须落在接口层，让三处看到同一个语义，而不是各页面自己记得排。
const body = {
  code: 0,
  message: 'ok',
  data: [
    { id: 371104781815808, mode: 'PLATFORM', skillRunId: null },
    { id: 371106972139520, mode: 'PLATFORM', skillRunId: 371109626163200 },
    { id: 371110417448960, mode: 'PLATFORM', skillRunId: 371112957218816 },
  ],
};
const applied = m.applyTaskOrder(body);
check('接口回包 data 已按最新在前', applied.data.map((t) => t.id), [
  371110417448960,
  371106972139520,
  371104781815808,
]);
check('接口回包其余字段原样保留', [applied.code, applied.message], [0, 'ok']);
check('接口回包 null 安全', m.applyTaskOrder(null), null);
check('接口回包缺 data 时给空数组', m.applyTaskOrder({ code: 0 }).data, []);
check('接口回包 data 为 null 时给空数组', m.applyTaskOrder({ code: 0, data: null }).data, []);
check(
  '端到端 · 排序后的第一条能喂给留痕解析',
  m.applyTaskOrder(body).data[0]?.skillRunId,
  371112957218816,
);

// ---------- 8. 接线守卫：三个消费点都必须走接口层，不许有人绕过排序直连原始端点 ----------
// 排序落在 `api/codeGen.ts` 的 tasksOfRequirement 里。若将来有页面改成
// `client.get('/requirements/x/code-gen/tasks')` 裸调，它会拿回插入顺序，
// 于是同一个需求在不同页面上「第一条」不是同一条——这个断言就是拦这个。
import { readFileSync } from 'node:fs';

const CONSUMERS = [
  'src/pages/detail/CodeGenModePanel.tsx',
  'src/pages/detail/CodeGenStagePanel.tsx',
  'src/pages/DeliverySetting.tsx',
];
for (const rel of CONSUMERS) {
  const src = readFileSync(join(FRONTEND, rel), 'utf8');
  total += 1;
  if (src.includes('codeGenApi.tasksOfRequirement')) {
    console.log(`OK   ${rel} 走接口层 tasksOfRequirement`);
  } else {
    failures += 1;
    console.log(`FAIL ${rel} 没有走 codeGenApi.tasksOfRequirement（可能绕过排序直连端点）`);
  }
  total += 1;
  if (!src.includes("code-gen/tasks`") && !src.includes("code-gen/tasks'")) {
    console.log(`OK   ${rel} 没有裸调代码生成任务端点`);
  } else {
    failures += 1;
    console.log(`FAIL ${rel} 出现裸调的 code-gen/tasks 路径，会拿回未排序数据`);
  }
}

// 接口层自己必须真的调用了排序，否则上面几条都成了摆设
const apiSrc = readFileSync(join(FRONTEND, 'src/api/codeGen.ts'), 'utf8');
checkContains('接口层调用了 applyTaskOrder', apiSrc, 'applyTaskOrder(resp.data)');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
