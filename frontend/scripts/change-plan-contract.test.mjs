/**
 * P0-1「改动计划」界面契约断言（无测试框架：esbuild 转译后直接跑）。
 *
 * 跑法：node frontend/scripts/change-plan-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份脚本：这一屏的红线**肉眼验不了**——
 * 「没有计划不渲染」要恰好让 data 为 null；「一个都不保留时确认按钮禁用」要手点掉所有勾；
 * 「意图为 null 时显示未说明」要模型恰好不给 intent。所以：
 *   ① 判定抽到 `src/utils/changePlan.ts`（纯函数），逐条断言；
 *   ② 展示层 `ChangePlanView` 抽出来（容器/展示分离），用 renderToStaticMarkup
 *      断言**真实 DOM**，而不是只比文案字符串。
 *
 * 展示层断言是刻意的：文案对了但按钮还画得出来，正是这个项目反复出现的「改对了字、没改对行为」。
 */
import { build } from 'esbuild';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');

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
function checkTrue(name, cond, detail) {
  total += 1;
  if (cond) {
    console.log(`OK   ${name}`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  ${detail || ''}`);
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
function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不应含「${needle}」，实际 ${JSON.stringify(haystack)}`);
  }
}

// 产物目录放在 scripts/ 下（而不是系统临时目录）：这台机器上 os.tmpdir() 写不进去
// （`Access is denied`），与 H2 被判只读、Mockito 起不来是同一个环境问题。
// 路径固定 + 每次先清空，避免残留文件让断言读到上一轮的东西。
const dir = join(HERE, '.tmp-change-plan');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });

// ============================================================
// 第一部分：纯函数
// ============================================================
const utilOut = join(dir, 'changePlan.mjs');
try {
  await build({
    entryPoints: [join(FRONTEND, 'src', 'utils', 'changePlan.ts')],
    outfile: utilOut, bundle: true, format: 'esm', logLevel: 'silent',
  });
} catch (e) {
  console.error('esbuild 转译 utils/changePlan.ts 失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(utilOut).href);

const P1 = 'src/main/java/com/bank/gen/AlphaService.java';
const P2 = 'src/main/java/com/bank/gen/BetaService.java';

const pending = {
  id: 1, taskId: 10, status: 'PENDING',
  items: [
    { path: P1, intent: '新增开户入口', storyId: 7, changeType: 'create', kept: true },
    { path: P2, intent: null, storyId: 7, changeType: 'create', kept: true },
  ],
};

// ------------------------------------------------------------
// 断言 1（j24 的前半）：没有计划 → 不渲染；空 items 不算"有计划"的可用形态
// ------------------------------------------------------------
check('1. null 不渲染', m.canShowPlan(null), false);
check('1b. undefined 不渲染', m.canShowPlan(undefined), false);
check('1c. 结构不完整不渲染', m.canShowPlan({ id: 1, status: 'PENDING' }), false);
check('1d. 有 items 才渲染', m.canShowPlan(pending), true);

// ------------------------------------------------------------
// 断言 2（j24）：一个都不保留 → 不能确认（这不是"全部保留"，是"放弃"）
//    服务端也会 400，但前端必须先让用户看见"不能这样"。
// ------------------------------------------------------------
// ★ 这里必须传 selected：真机上出过"取消勾选后计数器不变"的 bug，
//   根因是视图从 plan.items 数而不是从勾选集合数。只构造 kept=false 的夹具
//   验不出那个 bug —— 它验的是"计划初始态"，不是"交互后的态"。
check('2. 全选可确认', m.canConfirm(pending, [P1, P2], false), true);
check('2b. 提交中不可确认', m.canConfirm(pending, [P1, P2], true), false);
const noneKept = { ...pending, items: pending.items.map((i) => ({ ...i, kept: false })) };
check('2c. 勾掉全部不可确认', m.canConfirm(pending, [], false), false);
check('2d. 只留 1 个可确认', m.canConfirm(pending, [P2], false), true);
check('2e. 非待确认态一律不可确认',
  m.canConfirm({ ...pending, status: 'CONFIRMED' }, [P1, P2], false), false);

// ------------------------------------------------------------
// 断言 3（j26）：意图为 null → "未说明"，**不许用路径反推**
// ------------------------------------------------------------
check('3. null → 未说明', m.formatIntent(null), '未说明');
check('3b. 空白 → 未说明', m.formatIntent('   '), '未说明');
check('3c. 有值原样返回', m.formatIntent(' 新增开户入口 '), '新增开户入口');
checkNotContains('3d. 未说明不得掺入文件名', m.formatIntent(null), 'AlphaService');

// ------------------------------------------------------------
// 断言 4：三态分开（不合并成一句"已处理"）
// ------------------------------------------------------------
check('4. 待确认 tone', m.summarizePlan(pending).tone, 'pending');
checkContains('4b. 待确认要说清"确认后才生成"', m.summarizePlan(pending).lines.join('\n'), '确认后才会真正生成');
check('4c. 已确认 tone', m.summarizePlan({ ...pending, status: 'CONFIRMED' }).tone, 'confirmed');
check('4d. 已放弃 tone', m.summarizePlan({ ...pending, status: 'ABANDONED' }).tone, 'abandoned');
checkContains('4e. 已放弃要说"一个文件都没产出"',
  m.summarizePlan({ ...pending, status: 'ABANDONED' }).lines.join('\n'), '一个文件都没产出');
checkContains('4f. 已确认要回显越界路径',
  m.summarizePlan({ ...pending, status: 'CONFIRMED', extraDiscarded: 'x/Y.java' }).lines.join('\n'), 'x/Y.java');

// ------------------------------------------------------------
// 断言 5（j27）：任何一态的文案都不许出现"已生成""产物"
//    此刻一个文件都还没有；说"产物"会让人去补丁包里找不存在的东西。
// ------------------------------------------------------------
for (const status of ['PENDING', 'CONFIRMED', 'ABANDONED']) {
  const text = m.summarizePlan({ ...pending, status }).lines.join('\n');
  checkNotContains(`5. ${status} 不得出现"已生成"`, text, '已生成');
  checkNotContains(`5. ${status} 不得出现"产物"`, text, '产物');
}

// ============================================================
// 第二部分：真实 DOM（renderToStaticMarkup 渲染展示层）
// ============================================================
// 组件模块会连带 import stores/auth（zustand 在模块顶层读 localStorage），
// node 里没有 localStorage —— 这是**环境**缺件，补一个最小 shim。
globalThis.localStorage = globalThis.localStorage ?? {
  getItem: () => null,
  setItem: () => {},
  removeItem: () => {},
};

const ssrEntry = join(dir, 'ssr-entry.tsx');
writeFileSync(ssrEntry, [
  "import React from 'react';",
  "import { renderToStaticMarkup } from 'react-dom/server';",
  "import { ChangePlanView } from '../../src/components/ChangePlanPanel';",
  'export function renderView(props) {',
  '  return renderToStaticMarkup(React.createElement(ChangePlanView, props));',
  '}',
].join('\n'), 'utf8');

const ssrOut = join(dir, 'ssr-view.cjs');
try {
  await build({
    entryPoints: [ssrEntry], outfile: ssrOut, bundle: true, format: 'cjs',
    platform: 'node', jsx: 'automatic', logLevel: 'silent',
    define: { 'process.env.NODE_ENV': '"production"' },
  });
} catch (e) {
  console.error('SSR 打包失败：', e.message);
  process.exit(1);
}
const { renderView } = await import(pathToFileURL(ssrOut).href);

const htmlPending = renderView({ plan: pending, selected: [P1, P2], submitting: false });

// j24：没有计划 → 空字符串（不是一块空面板，也不是禁用按钮）
check('j24 无计划时渲染为空', renderView({ plan: null, selected: [], submitting: false }), '');

// 待确认态：确认按钮在
checkContains('待确认渲染出确认按钮', htmlPending, 'change-plan-confirm');
checkContains('待确认渲染出放弃按钮', htmlPending, 'change-plan-abandon');
checkContains('待确认渲染出"已保留 2 个 / 共 2 个"', htmlPending, '已保留 2 个 / 共 2 个');

// j28：取消 1 个之后，计数必须跟着变。
//    这条是真机上抓到的 bug：视图原先从 plan.items 数（它的 kept 只有确认时才落库），
//    于是取消了 2 个、底部仍写「已保留 21 个」。
const htmlOneKept = renderView({ plan: pending, selected: [P1], submitting: false });
checkContains('j28 取消 1 个后计数跟着变', htmlOneKept, '已保留 1 个 / 共 2 个');
checkNotContains('j28b 取消后不得仍显示旧计数', htmlOneKept, '已保留 2 个');

// j25：提交中 → 两个按钮都 disabled
const htmlSubmitting = renderView({ plan: pending, selected: [P1, P2], submitting: true });
checkTrue('j25 提交中确认按钮禁用',
  /data-testid="change-plan-confirm"[^>]*disabled/.test(htmlSubmitting)
  || /disabled[^>]*data-testid="change-plan-confirm"/.test(htmlSubmitting),
  'real DOM 里没找到 change-plan-confirm 的 disabled 属性');
checkTrue('j25 提交中放弃按钮禁用',
  /data-testid="change-plan-abandon"[^>]*disabled/.test(htmlSubmitting)
  || /disabled[^>]*data-testid="change-plan-abandon"/.test(htmlSubmitting),
  'real DOM 里没找到 change-plan-abandon 的 disabled 属性');

// j24 后半：一个都不保留 → 确认按钮 disabled，且给一句指路
const htmlNone = renderView({ plan: noneKept, selected: [], submitting: false });
checkTrue('j24b 全不保留时确认按钮禁用',
  /data-testid="change-plan-confirm"[^>]*disabled/.test(htmlNone)
  || /disabled[^>]*data-testid="change-plan-confirm"/.test(htmlNone),
  '全不保留时确认按钮仍可点');
checkContains('j24b 要指路到"放弃"', htmlNone, '请用「放弃这次计划」');

// j26：intent=null 的行渲染"未说明"，且不出现由路径派生的句子
checkContains('j26 null 意图渲染未说明', htmlPending, '未说明');

// j27：整块 DOM 不许出现"已生成""产物"
checkNotContains('j27 面板不得出现"已生成"', htmlPending, '已生成');
checkNotContains('j27 面板不得出现"产物"', htmlPending, '产物');

// 非待确认态：不给勾选/不给确认按钮（已确认的计划不该还能改）
const htmlConfirmed = renderView({ plan: { ...pending, status: 'CONFIRMED' }, selected: [P1, P2], submitting: false });
checkNotContains('已确认后不再渲染确认按钮', htmlConfirmed, 'change-plan-confirm');

// ============================================================
// 第三部分：源码纪律（防止有人在容器里把文案写死）
// ============================================================
// 只看**代码行**，跳过注释：`changePlan.ts` 的红线注释里就写着"已生成/产物"这几个字
// （"文案里不许出现…"本身要把这三个字写出来）。第一版没跳过注释，于是断言把一条
// 正确注释判成了违规——**判据必须能分清"提到"和"使用了"**。
function codeLinesOnly(src) {
  return src
    .split('\n')
    .filter((line) => !/^\s*(\/\/|\*|\/\*)/.test(line))
    .join('\n');
}

for (const rel of ['src/components/ChangePlanPanel.tsx', 'src/utils/changePlan.ts']) {
  const code = codeLinesOnly(readFileSync(join(FRONTEND, rel), 'utf8'));
  checkTrue(`${rel} 代码行不出现"已生成"`, !code.includes('已生成'), `${rel} 的代码里出现了"已生成"`);
  checkTrue(`${rel} 代码行不出现"产物"`, !code.includes('产物'), `${rel} 的代码里出现了"产物"`);
}

rmSync(dir, { recursive: true, force: true });

console.log('');
if (failures === 0) {
  console.log(`全部通过：${total} 条断言`);
  process.exit(0);
} else {
  console.log(`失败 ${failures} / ${total} 条`);
  process.exit(1);
}
