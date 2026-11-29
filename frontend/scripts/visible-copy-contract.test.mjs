/**
 * 「业务看得懂」界面契约：技术标识不许出现在**可见文本**里 + 看板卡片标题必须带时态。
 *
 * 跑法：node frontend/scripts/visible-copy-contract.test.mjs（任意 cwd 均可）
 *
 * <h3>为什么要有这份脚本</h3>
 * <p>巡检 D4（2026-11-28）指出 ⑤ 页面把 `CodeGenStatus.PLAN_PENDING` 直接拼在"状态"这个位置上。
 * 那一处**没有契约保护**，所以下一次有人加状态时会把枚举名再拼回去——光改一次代码不解决问题。</p>
 *
 * <h3>断言为什么写成"不许出现"，而不是"必须有中文"</h3>
 * <p>改之前那一屏**中文和枚举名是同时存在的**（"模式A 平台自动生成 CodeGenMode.PLATFORM"）。
 * 任何"有没有中文"的断言今天就已经通过，抓不到这个缺陷。只有"可见文本里不许出现 CodeGenStatus /
 * CodeGenMode"才描述目标状态。</p>
 *
 * <h3>判据怎么区分"可见"与"浮层"</h3>
 * <p>渲染成静态 HTML 后，先把所有 `title="..."` / `aria-label="..."` 属性**剥掉**再判，
 * 剩下的才是用户真正会读到的字。技术标识允许活在浮层里（报障时要能指出来），
 * 但不许躺在正文。</p>
 *
 * <h3>看板那一半（D5）</h3>
 * <p>三个数加不起来不是算错，是标题不带时态、让人以为能相减。判据落在
 * `throughputTitle()` 这个纯函数上：两张"这段时间"的卡必须带窗口天数，在办那张必须写"此刻"。</p>
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const REPO = join(FRONTEND, '..');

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

/** 把 HTML 去掉属性和标签，只留用户读得到的字。 */
function visibleText(html) {
  return String(html)
    .replace(/<[^>]*>/g, ' ') // 标签与属性一起去掉（title/aria-label 都在属性里）
    .replace(/&quot;/g, '"')
    .replace(/&amp;/g, '&')
    .replace(/\s+/g, ' ')
    .trim();
}

const dir = join(HERE, '.tmp-visible-copy');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
writeFileSync(join(dir, 'package.json'), '{"type":"module"}\n');

async function bundle(entry, outfile, extra = {}) {
  await build({
    entryPoints: [join(FRONTEND, entry)],
    outfile: join(dir, outfile),
    bundle: true,
    format: 'esm',
    platform: 'node',
    jsx: 'automatic',
    logLevel: 'silent',
    // 第三方包交给 node 自己解析：axios / antd 是 CJS，打进来会撞上
    // "Dynamic require of util is not supported"（esbuild 的 ESM 输出限制）。
    packages: 'external',
    loader: { '.css': 'empty' },
    ...extra,
  });
  return import(pathToFileURL(join(dir, outfile)).href);
}

// ============================================================
// 第一部分：纯函数（技术标识与中文字面量分开存）
// ============================================================
let statusText;
try {
  statusText = await bundle('src/utils/statusText.ts', 'statusText.mjs');
} catch (e) {
  console.log(`FAIL 无法编译 src/utils/statusText.ts：${e.message}`);
  process.exit(1);
}

check('1.1 PLAN_PENDING 的中文', statusText.statusLabel('PLAN_PENDING'), '待确认改动计划');
check('1.2 BLOCKED 的中文', statusText.statusLabel('BLOCKED'), '模式B 阻断');
check('1.3 未知状态不裸露枚举名', statusText.statusLabel('SOMETHING_NEW'), '状态待确认');
check('1.4 空状态不裸露枚举名', statusText.statusLabel(null), '状态待确认');
check('1.5 技术标识带前缀可追溯', statusText.statusTech('PLAN_PENDING'), 'CodeGenStatus.PLAN_PENDING');
check('1.6 模式A 中文', statusText.modeLabel(true), '模式A 平台自动生成');
check('1.7 模式B 中文', statusText.modeLabel(false), '模式B 本地 Agent 生成');
check('1.8 模式技术标识', statusText.modeTech(true), 'CodeGenMode.PLATFORM');
check('1.9 中文里不含枚举名（状态）', statusText.statusLabel('PLAN_PENDING').includes('CodeGenStatus'), false);
check('1.10 中文里不含枚举名（模式）', statusText.modeLabel(true).includes('CodeGenMode'), false);

// 回查列三态：真机上「待确认改动计划」的任务被写成「未通过」（2026-11-29 抓到的 D6）
check('1.11 已回查通过写"已通过"', statusText.verifyColumnLabel(true, 'PLAN_PENDING'), '已通过');
check('1.12 计划待确认时不算"未通过"', statusText.verifyColumnLabel(false, 'PLAN_PENDING'), '—');
check('1.13 还没生成时也不算"未通过"', statusText.verifyColumnLabel(false, 'GENERATING'), '—');
check('1.14 真回查过但没过才是"未通过"', statusText.verifyColumnLabel(false, 'BLOCKED_VERIFY_FAILED'), '未通过');
check('1.15 已认领（分支已推）未过才算未通过', statusText.verifyColumnLabel(false, 'CLAIMED'), '未通过');
check('1.16 没给状态时保守按"未通过"', statusText.verifyColumnLabel(false, null), '未通过');
check('1.17 模式B 阻断（还没登记分支）不算未通过', statusText.verifyColumnLabel(false, 'BLOCKED'), '—');

// ============================================================
// 第二部分：真实 DOM（展示层渲染后判"看得见的字"）
// ============================================================
let bar;
try {
  bar = await bundle('src/components/ModeStatusBar.tsx', 'ModeStatusBar.mjs');
} catch (e) {
  console.log(`FAIL 无法编译 src/components/ModeStatusBar.tsx：${e.message}`);
  process.exit(1);
}

const React = (await import('react')).default;
const { renderToStaticMarkup } = await import('react-dom/server');

function renderBar(props) {
  const html = renderToStaticMarkup(React.createElement(bar.ModeStatusBar, props));
  return { html, text: visibleText(html) };
}

const r1 = renderBar({ isA: true, status: 'PLAN_PENDING' });
checkContains('2.1 模式A 计划待确认：正文是中文', r1.text, '待确认改动计划');
checkNotContains('2.2 模式A 计划待确认：正文无 CodeGenStatus', r1.text, 'CodeGenStatus');
checkNotContains('2.3 模式A 计划待确认：正文无 CodeGenMode', r1.text, 'CodeGenMode');
checkNotContains('2.4 模式A 计划待确认：正文无裸枚举值', r1.text, 'PLAN_PENDING');
checkContains('2.5 技术标识没被删掉，只是进了浮层', r1.html, 'title="CodeGenStatus.PLAN_PENDING"');
checkContains('2.6 模式标签的浮层也是技术标识的家', r1.html, 'title="CodeGenMode.PLATFORM"');
checkContains('2.7 状态位仍带中文前缀', r1.text, '状态');

const r2 = renderBar({ isA: false, status: 'BLOCKED' });
checkContains('2.8 模式B 阻断：正文中文', r2.text, '模式B 阻断');
checkNotContains('2.9 模式B 阻断：正文无枚举名', r2.text, 'CodeGenStatus');
checkContains('2.10 模式B 阻断：浮层保留 BLOCKED', r2.html, 'title="CodeGenStatus.BLOCKED"');

const r3 = renderBar({ isA: true, status: 'SOMETHING_NEW' });
checkNotContains('2.11 未知状态：正文不出现后端枚举名', r3.text, 'SOMETHING_NEW');
checkContains('2.12 未知状态：给出人话兜底', r3.text, '状态待确认');

// ============================================================
// 第三部分：源码级防复发（不许再把枚举名拼回正文）
// ============================================================
function readSrc(rel) {
  return readFileSync(join(FRONTEND, rel), 'utf8');
}

/**
 * 去掉注释后再判：这两处文件里到处是"为什么不能写 CodeGenStatus"的解释性注释，
 * 直接 grep 源码会被自己的注释命中，得到一个永远绿的断言。
 */
function codeOnly(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/^\s*\/\/.*$/gm, ' ').replace(/\{\/\*[\s\S]*?\*\/\}/g, ' ');
}

const modePanel = codeOnly(readSrc('src/pages/detail/CodeGenModePanel.tsx'));
checkTrue(
  '3.1 模式面板里不再出现任何 CodeGenMode. 字面量',
  !modePanel.includes('CodeGenMode.'),
  'CodeGenModePanel.tsx 的代码（非注释）里还有 CodeGenMode. 字样——说明枚举名又被拼回正文了',
);
checkTrue(
  '3.2 模式面板改用 ModeStatusBar',
  modePanel.includes('<ModeStatusBar'),
  '没有找到 <ModeStatusBar',
);

const localPanel = codeOnly(readSrc('src/pages/detail/LocalBranchRegisterPanel.tsx'));
checkTrue(
  '3.3 本地生成面板正文不再内联 CodeGenStatus 字面量',
  !/CodeGenStatus\./.test(localPanel) || localPanel.includes('statusTech('),
  'LocalBranchRegisterPanel.tsx 里 CodeGenStatus 是拼进去的、不是 statusTech() 产出的',
);
checkTrue(
  '3.4 本地生成面板的技术标识走浮层',
  localPanel.includes('statusTech('),
  '没有找到 statusTech(',
);
checkTrue(
  '3.5 回查列改用三态（不再直接写未通过）',
  modePanel.includes('verifyColumnLabel('),
  'CodeGenModePanel.tsx 的回查列没走 verifyColumnLabel()，会把"还没查"说成"没通过"',
);

// ============================================================
// 第四部分：看板卡片标题必须带时态（D5）
// ============================================================
let throughput;
try {
  throughput = await bundle('src/components/insights/throughputCopy.ts', 'throughputCopy.mjs');
} catch (e) {
  console.log(`FAIL 无法编译 src/components/insights/throughputCopy.ts：${e.message}`);
  process.exit(1);
}

check('4.1 新建需求标题带窗口天数', throughput.throughputTitle('created', 30), '新建需求（近 30 天）');
check('4.2 完成需求标题带窗口天数', throughput.throughputTitle('completed', 30), '完成需求（近 30 天）');
check('4.3 在办存量标题写"此刻"', throughput.throughputTitle('inProgress', 30), '在办需求（此刻）');
check('4.4 平均交付周期标题限定人群', throughput.throughputTitle('avgCycleDays', 30), '平均交付周期（近 30 天完成的）');
check('4.5 换窗口后天数跟着变', throughput.throughputTitle('created', 7), '新建需求（近 7 天）');
checkNotContains('4.6 标题里不许出现"快照"这类术语', throughput.throughputTitle('inProgress', 30), '快照');
checkContains('4.7 说明那句话点明"这段时间 / 今天"', throughput.THROUGHPUT_NOTE, '这段时间');
checkContains('4.8 说明那句话点明"今天手上"', throughput.THROUGHPUT_NOTE, '今天手上');
checkNotContains('4.9 说明里不许写"不可相加"（那是在训读者）', throughput.THROUGHPUT_NOTE, '不可相加');
checkNotContains('4.10 说明里不许写"口径/存量"这类术语', throughput.THROUGHPUT_NOTE, '口径');
checkContains('4.11 在办卡的辅助小字解释归档', throughput.IN_PROGRESS_HINT, '归档的不算');
checkContains('4.12 完成卡的辅助小字点名依据', throughput.COMPLETED_HINT, '以测试报告被确认为准');

const insightsSrc = readSrc('src/pages/Insights.tsx');
checkTrue(
  '4.13 看板页面真的渲染了那句说明',
  insightsSrc.includes('data-testid="insights-throughput-note"'),
  'Insights.tsx 里没找到 data-testid="insights-throughput-note"',
);
checkTrue(
  '4.14 四张卡的标题都走 throughputTitle()',
  (insightsSrc.match(/throughputTitle\(/g) || []).length >= 4,
  `只在 Insights.tsx 找到 ${(insightsSrc.match(/throughputTitle\(/g) || []).length} 处 throughputTitle(`,
);

// ============================================================
// 第五部分：自闭环结果的新鲜度（D7，2026-11-29 真机抓到）
// ============================================================
// 现象：一条停在「待确认改动计划」、产物零行、分支都没建的任务，⑤ 面板上仍写着
// 「达标故事 7/7 · 阶段结论 全部达标」。那是**上一次**执行的遗留行，界面上没有任何
// 一个字说"这是旧的"。判据不能只断言"有这行字"——改之前面板是空的，加一行谁都绿；
// 所以断言落在三件事上：有时间戳才写、没时间戳不许编、这行真的被渲染出来。
let fresh;
try {
  fresh = await bundle('src/pages/detail/autoLoopCopy.ts', 'autoLoopCopy.mjs');
} catch (e) {
  console.log(`FAIL 无法编译 src/pages/detail/autoLoopCopy.ts：${e.message}`);
  process.exit(1);
}

checkContains('5.1 点明这是"最近一次"的结果', fresh.freshnessLine('2026-11-29T14:30:00'), '最近一次执行结果');
check('5.2 时间戳格式化成月日时分', fresh.freshnessLine('2026-11-29T14:30:00'), '以上为最近一次执行结果（11-29 14:30）');
check('5.3 没有时间戳就不编造', fresh.freshnessLine(null), null);
check('5.4 空串同样不编造', fresh.freshnessLine(''), null);
check('5.5 时间串坏掉时也不抛异常', fresh.freshnessLine('not-a-date'), null);
checkContains('5.6 说明点明"上一次"', fresh.FRESHNESS_CAVEAT, '上一次');
checkNotContains('5.7 说明里不许写"缓存"', fresh.FRESHNESS_CAVEAT, '缓存');
checkNotContains('5.8 说明里不许写"快照"', fresh.FRESHNESS_CAVEAT, '快照');

// 光查源码里有没有字符串是假判据：把渲染那行删掉，"freshnessLine(" 还留在注释/属性里，照样绿。
// 所以真把组件渲染出来，判"看得见的字"。
const freshMod = await bundle('src/pages/detail/AutoLoopFreshness.tsx', 'AutoLoopFreshness.mjs');
const renderFresh = (props) => {
  const html = renderToStaticMarkup(React.createElement(freshMod.default, props));
  return { html, text: visibleText(html) };
};
const f1 = renderFresh({ lastUpdatedAt: '2026-11-29T14:30:00' });
checkContains('5.9 有时间戳：正文点明这是最近一次', f1.text, '最近一次执行结果');
checkContains('5.10 有时间戳：带上具体时间', f1.text, '11-29 14:30');
checkContains('5.11 有时间戳：提醒这是上一次', f1.text, '上一次的结果');
const f2 = renderFresh({ lastUpdatedAt: null });
check('5.12 没有时间戳：一个字都不渲染', f2.text.trim(), '');
const f3 = renderFresh({ lastUpdatedAt: 'not-a-date' });
check('5.13 坏时间：同样一个字都不渲染', f3.text.trim(), '');

const autoLoopSrc = readSrc('src/pages/detail/AutoLoopPanel.tsx');
checkTrue(
  '5.14 ⑤⑥⑦ 面板真的挂上了这行',
  autoLoopSrc.includes('<AutoLoopFreshness'),
  'AutoLoopPanel.tsx 里没找到 <AutoLoopFreshness',
);
const arsSrc = readSrc('../backend/src/main/java/com/bank/aird/service/ArtifactResultService.java');
checkTrue(
  '5.15 后端 summary 真的给出了记录时间（否则前端只能编）',
  arsSrc.includes('lastUpdatedAt'),
  'ArtifactResultService.java 里没找到 lastUpdatedAt',
);

// ============================================================
console.log(`\n合计 ${total} 条，失败 ${failures}`);
rmSync(dir, { recursive: true, force: true });
process.exit(failures === 0 ? 0 : 1);
