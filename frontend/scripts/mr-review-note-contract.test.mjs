/**
 * P0-3「MR 评审意见」界面契约断言（无测试框架：esbuild 转译后直接跑）。
 *
 * 跑法：node frontend/scripts/mr-review-note-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份脚本：这一屏的红线**肉眼验不了**——
 * 「0 条意见的空态」与「读失败」要恰好让接口返回 0 条 / 抛错才能分别看到；
 * 「提示语提到的按钮都真的画出来了」只能数 DOM 里 `mr-note-action-*` 的个数；
 * 「resolved 为 null 时显示不适用」要库里有那一行。所以：
 *   ① 判定与文案抽到 `src/utils/mrReviewNote.ts`（纯函数），逐条断言；
 *   ② 展示层 `MrReviewNoteView` 抽出来（容器/展示分离），用 renderToStaticMarkup
 *      断言**真实 DOM**，而不是只比文案字符串。
 *
 * 这条产品线踩过的 D11：空态文案引导"重新上传可补齐"，而那条路实际走不通——
 * 文案指的路与能点的按钮分叉，用户按文案做完一切仍然失败。本脚本对它做了三重防守：
 * 禁用词逐条断言（AC15）、action key 与按钮数量对齐（AC16）、
 * 以及「文案里提到的每个按钮名，在该上下文的 actions 里必须存在」（比 AC16 更强）。
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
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

/** 禁用词全表（PRD AC15/AC17 + §P0-5 文案红线）。逐条断言不出现。 */
const BANNED = [
  '重新上传', '重新生成即可', '重新提交需求', '自动恢复', '稍后自动恢复', '同步即可获取',
  'AI 已开始修复', '意见已采纳', '评审已通过', '意见已全部解决', '已确认无遗漏',
];

// 产物目录放在 scripts/ 下（而不是系统临时目录）：这台机器上 os.tmpdir() 写不进去
// （`Access is denied`），与 H2 被判只读、Mockito 起不来是同一个环境问题。
const dir = join(HERE, '.tmp-mr-review-note');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });

// ============================================================
// 第一部分：纯函数
// ============================================================
const utilOut = join(dir, 'mrReviewNote.mjs');
try {
  await build({
    entryPoints: [join(FRONTEND, 'src', 'utils', 'mrReviewNote.ts')],
    outfile: utilOut, bundle: true, format: 'esm', logLevel: 'silent',
  });
} catch (e) {
  console.error('esbuild 转译 utils/mrReviewNote.ts 失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(utilOut).href);

// ------------------------------------------------------------
// 断言 1（AC16 前提）：三张 action 表的 key 集合彼此相等
// ------------------------------------------------------------
const keysA = [...m.MR_NOTE_ACTIONS].sort();
const keysB = Object.keys(m.ACTION_LABELS).sort();
const keysC = Object.keys(m.ACTION_HANDLED).sort();
check('1. MR_NOTE_ACTIONS 与 ACTION_LABELS 的 key 集合相等', keysB, keysA);
check('1b. MR_NOTE_ACTIONS 与 ACTION_HANDLED 的 key 集合相等', keysC, keysA);
check('1c. HANDLED 全部为 true（不存在登记了却没实现的按钮）',
  Object.values(m.ACTION_HANDLED).every((v) => v === true), true);
check('1d. 每个 key 都有非空按钮名',
  keysA.every((k) => typeof m.ACTION_LABELS[k] === 'string' && m.ACTION_LABELS[k].trim().length > 0), true);

// ------------------------------------------------------------
// 断言 2（AC15）：0 条意见的空态文案不含任何禁用词，且必须至少有一个可点 action
// ------------------------------------------------------------
const ctxNoMr = { hasMr: false, noteCount: 0 };
const ctxEmpty = { hasMr: true, noteCount: 0 };
const ctxHasNotes = { hasMr: true, noteCount: 5 };
const ctxFailed = { hasMr: true, noteCount: 0, errorText: 'GitLab 返回 500' };

const emptyCopy = m.emptyStateCopy(ctxEmpty);
for (const word of BANNED) {
  checkNotContains(`2. 空态文案不含「${word}」`, emptyCopy, word);
}
const actsEmpty = m.resolveActions(ctxEmpty);
checkTrue('2b. 0 条意见时至少有一个 action', actsEmpty.length >= 1, JSON.stringify(actsEmpty));
checkTrue('2c. 0 条意见时必须给 SYNC_NOW 或 OPEN_MR',
  actsEmpty.includes('SYNC_NOW') || actsEmpty.includes('OPEN_MR'), JSON.stringify(actsEmpty));
const actsNoMr = m.resolveActions(ctxNoMr);
checkTrue('2d. 没有 MR 时至少有一个 action', actsNoMr.length >= 1, JSON.stringify(actsNoMr));
checkTrue('2e. 没有 MR 时必须给 SYNC_NOW 或 OPEN_MR',
  actsNoMr.includes('SYNC_NOW') || actsNoMr.includes('OPEN_MR'), JSON.stringify(actsNoMr));
checkTrue('2f. 没有 MR 时不许给 SYNC_NOW（同步必然 409，点了必失败）',
  !actsNoMr.includes('SYNC_NOW'), JSON.stringify(actsNoMr));
checkTrue('2g. 读失败时给 SYNC_NOW（重试）', m.resolveActions(ctxFailed).includes('SYNC_NOW'),
  JSON.stringify(m.resolveActions(ctxFailed)));

// ------------------------------------------------------------
// 断言 3（比 AC16 更强）：文案里提到的每个按钮名，都必须在该上下文的 actions 里
//     D11 的形态就是"文案指了 X，按钮里没有 X"。这一条把它变成不可能。
// ------------------------------------------------------------
const COPY_CASES = [
  ['空态', m.emptyStateCopy(ctxEmpty), ctxEmpty],
  ['读失败', m.errorCopy('GitLab 返回 500'), ctxFailed],
  ['无 MR', m.noMrCopy(), ctxNoMr],
  ['有意见', m.emptyStateCopy(ctxHasNotes), ctxHasNotes],
];
for (const [label, text, ctx] of COPY_CASES) {
  const acts = m.resolveActions(ctx);
  const mentioned = keysA.filter((k) => text.includes(m.ACTION_LABELS[k]));
  checkTrue(`3. ${label}文案提到的按钮都在 actions 里`, mentioned.every((k) => acts.includes(k)),
    `文案提到 ${JSON.stringify(mentioned)}，actions 只有 ${JSON.stringify(acts)}`);
  checkTrue(`3b. ${label}文案若提到按钮则至少提到一个`, mentioned.length > 0 || text === m.scopeCopy(),
    `${label}文案没提到任何按钮，用户不知道下一步点什么：${text}`);
}

// ------------------------------------------------------------
// 断言 4（AC17）：resolved 的文案主语必须是 GitLab，且逐字
// ------------------------------------------------------------
check('4. resolvedSummary(2,5) 逐字', m.resolvedSummary(2, 5), 'GitLab 侧标记：已解决 2 / 总 5');
checkContains('4b. 主语是 GitLab', m.resolvedSummary(0, 0), 'GitLab 侧标记');
for (const word of ['评审已通过', '意见已全部解决', '已确认无遗漏']) {
  checkNotContains(`4c. 汇总文案不含「${word}」`, m.resolvedSummary(2, 5), word);
}

// ------------------------------------------------------------
// 断言 5：resolved 是三态 —— null 是"不适用"，不是"未解决"
//    （后端 resolved 可空；把它画成未解决 = 平台替 GitLab 判定，PRD U2）
// ------------------------------------------------------------
check('5. true → 已解决', m.resolvedLabel(true), '已解决');
check('5b. false → 未解决', m.resolvedLabel(false), '未解决');
check('5c. null → 不适用', m.resolvedLabel(null), '不适用');
check('5d. undefined → 不适用', m.resolvedLabel(undefined), '不适用');
checkTrue('5e. 不适用 与 未解决 必须是两句不同的话', m.resolvedLabel(null) !== m.resolvedLabel(false), true);

// ------------------------------------------------------------
// 断言 6：来源与"最近同步"文案
// ------------------------------------------------------------
check('6. WEBHOOK → 自动接收', m.sourceLabel('WEBHOOK'), '自动接收');
check('6b. MANUAL_SYNC → 手工同步', m.sourceLabel('MANUAL_SYNC'), '手工同步');
checkContains('6c. 最近同步文案带来源', m.lastSyncedCopy('2024-05-06T09:12:31Z', 'MANUAL_SYNC'), '来源：手工同步');
checkContains('6d. 最近同步文案带时间', m.lastSyncedCopy('2024-05-06T09:12:31Z', 'WEBHOOK'), '2024-05-06T09:12:31Z');
checkContains('6e. 从未同步时说清"还没有"', m.lastSyncedCopy(null, null), '还没有同步过');
checkNotContains('6f. 从未同步时不得暗示已同步', m.lastSyncedCopy(null, null), '最近同步：2');

// ------------------------------------------------------------
// 断言 7：分组是"分类"，不是"过滤"——不认识的类型也不许消失
// ------------------------------------------------------------
const page = {
  mrIid: '7', total: 3, resolvedCount: 1, lastSyncedAt: '2024-05-06T09:12:31Z', lastSource: 'WEBHOOK',
  page: 1, size: 50,
  diffNotes: [{ id: 1, noteType: 'DIFF_NOTE', filePath: 'a/A.java', lineNumber: 42, authorUsername: 'u',
    authorIsPlatformUser: false, body: 'x', resolved: false, source: 'WEBHOOK', gitlabCreatedAt: 't' }],
  overallNotes: [{ id: 2, noteType: 'OVERALL_NOTE', filePath: null, lineNumber: null, authorUsername: 'u',
    authorIsPlatformUser: false, body: 'y', resolved: null, source: 'WEBHOOK', gitlabCreatedAt: 't' }],
};
const grouped = m.groupNotes(page);
check('7. diff 组只放行内意见', grouped.diff.map((n) => n.id), [1]);
check('7b. overall 组放整体评论', grouped.overall.map((n) => n.id), [2]);
check('7c. 总数口径取整个 MR 的 total', m.noteCountOf(page), 3);
check('7d. null page 不炸也不编数', [m.noteCountOf(null), m.groupNotes(null).diff.length], [0, 0]);

// ------------------------------------------------------------
// 断言 8：同步回执六项都在（PRD P0-4「不得只返回 200 空体」）
// ------------------------------------------------------------
const syncCopy = m.syncResultCopy({ fetched: 3, inserted: 2, updated: 1, skippedSystem: 4, failed: 1,
  syncedAt: '2024-05-06T09:12:31Z' });
for (const part of ['本次拉取 3 条', '新增 2', '更新 1', '跳过系统消息 4 条', '结构异常未收 1 条',
  '2024-05-06T09:12:31Z']) {
  checkContains(`8. 同步回执含「${part}」`, syncCopy, part);
}
check('8b. 没有回执时不编文案', m.syncResultCopy(null), '');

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
  "import { MrReviewNoteView } from '../../src/components/MrReviewNotePanel';",
  'export function renderView(props) {',
  '  return renderToStaticMarkup(React.createElement(MrReviewNoteView, props));',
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

const baseProps = { page, loading: false, syncing: false, errorText: '', hasMr: true, expanded: [] };

/** 0 条意见的那一屏：同一个 MR，但库里一行都没有。 */
const emptyPage = { ...page, total: 0, resolvedCount: 0, diffNotes: [], overallNotes: [] };

// ------------------------------------------------------------
// 断言 9（AC16）：按钮个数 == actions 个数（遍历 1/2/3 个 action）
// ------------------------------------------------------------
function countActions(html) {
  return (html.match(/data-testid="mr-note-action-/g) || []).length;
}
for (const actions of [['SYNC_NOW'], ['SYNC_NOW', 'OPEN_MR'], ['SYNC_NOW', 'OPEN_MR', 'CONTACT_ADMIN']]) {
  const html = renderView({ ...baseProps, actions });
  check(`9. actions=${actions.join('+')} 时按钮数一致`, countActions(html), actions.length);
  for (const key of actions) {
    checkContains(`9b. 渲染出 ${key} 的按钮`, html, `data-testid="mr-note-action-${key}"`);
    checkContains(`9c. 按钮文案取自 ACTION_LABELS（${key}）`, html, m.ACTION_LABELS[key]);
  }
}
const htmlEmpty = renderView({ ...baseProps, page: emptyPage,
  actions: m.resolveActions(ctxEmpty) });
check('9d. 0 条意见时按钮数 == actions 数', countActions(htmlEmpty), m.resolveActions(ctxEmpty).length);

// ------------------------------------------------------------
// 断言 10（AC17）：渲染结果剥掉 title / aria-label 后不含三个禁语
// ------------------------------------------------------------
function stripAttrs(html) {
  return html.replace(/title="[^"]*"/g, '').replace(/aria-label="[^"]*"/g, '');
}
const htmlHasNotes = renderView({ ...baseProps, actions: m.resolveActions(ctxHasNotes) });
const visible = stripAttrs(htmlHasNotes);
for (const word of ['评审已通过', '意见已全部解决', '已确认无遗漏']) {
  checkNotContains(`10. 渲染结果不含「${word}」`, visible, word);
}
// 全部 11 个禁用词对整块 DOM 也不能出现（比 AC15/AC17 更宽的网）
for (const word of BANNED) {
  checkNotContains(`10b. 整块 DOM 不含「${word}」`, visible, word);
}

// ------------------------------------------------------------
// 断言 11：三项知情边界恒常显示（0 条 / 有意见 / 读失败都要在）
// ------------------------------------------------------------
const htmlFailed = renderView({ ...baseProps, page: null, errorText: 'GitLab 返回 500',
  actions: m.resolveActions(ctxFailed) });
for (const [label, html, shown] of [
  ['有意见', htmlHasNotes, page],
  ['0 条', htmlEmpty, emptyPage],
  // 读失败时 page 为 null：边界三项仍然必须显示（否则用户无法判断"平台到底看到多少"），
  // 此时它们显示的是"还没有同步过 / 已解决 0 / 总 0"——**不是编的数**，是事实。
  ['读失败', htmlFailed, null],
]) {
  checkContains(`11. ${label}时显示"数据来自 GitLab"`, html, m.DATA_SOURCE_COPY);
  checkContains(`11b. ${label}时显示最近同步`, html, m.lastSyncedCopy(shown?.lastSyncedAt, shown?.lastSource));
  checkContains(`11c. ${label}时显示已解决口径`, html, m.resolvedSummary(shown?.resolvedCount ?? 0, shown?.total ?? 0));
  checkContains(`11d. ${label}时显示"只展示不修改"`, html, m.scopeCopy());
}

// ------------------------------------------------------------
// 断言 12：读失败 ≠ 0 条意见（两者绝不能共用一块空态）
// ------------------------------------------------------------
checkContains('12. 读失败给具体原因', htmlFailed, '拉取失败：GitLab 返回 500');
checkContains('12b. 读失败给可点的下一步', htmlFailed, m.ACTION_LABELS.SYNC_NOW);
checkNotContains('12c. 读失败时不得显示"暂时没有评审意见"', htmlFailed, '暂时没有评审意见');
checkContains('12d. 0 条时给空态文案', htmlEmpty, '暂时没有评审意见');
checkNotContains('12e. 0 条时不得显示"拉取失败"', htmlEmpty, '拉取失败');

// ------------------------------------------------------------
// 断言 13：没有 MR → 说清"还没有关联 MR"，且不出现"同步即可获取"这类不可执行指引
// ------------------------------------------------------------
const htmlNoMr = renderView({ ...baseProps, page: { ...page, total: 0, resolvedCount: 0, diffNotes: [], overallNotes: [] },
  hasMr: false, actions: m.resolveActions(ctxNoMr) });
checkContains('13. 无 MR 时说明还没有关联 MR', htmlNoMr, '还没有关联 MR');
checkNotContains('13b. 无 MR 时不得出现"同步即可获取"', htmlNoMr, '同步即可获取');
checkNotContains('13c. 无 MR 时不渲染同步按钮', htmlNoMr, 'mr-note-action-SYNC_NOW');

// ------------------------------------------------------------
// 断言 14：三态在真实 DOM 里画得不一样（null 不能和 false 一样）
// ------------------------------------------------------------
checkContains('14. resolved=null 渲染"不适用"', htmlHasNotes, '不适用');
checkContains('14b. resolved=false 渲染"未解决"', htmlHasNotes, '未解决');

// ============================================================
// 第三部分：源码纪律（防止有人在别处手写按钮名）
// ============================================================
function codeLinesOnly(src) {
  return src
    .split('\n')
    .filter((line) => !/^\s*(\/\/|\*|\/\*)/.test(line))
    .join('\n');
}

for (const rel of ['src/utils/mrReviewNote.ts', 'src/components/MrReviewNotePanel.tsx']) {
  const code = codeLinesOnly(readFileSync(join(FRONTEND, rel), 'utf8'));
  for (const label of Object.values(m.ACTION_LABELS)) {
    // 手写按钮名会表现为 `【同步一次】` 这样的中文字面量；插值写法是 `【${ACTION_LABELS.X}】`。
    checkNotContains(`${rel} 代码里不手写按钮名（【${label}】）`, code, `【${label}】`);
  }
  checkNotContains(`${rel} 代码里不出现"自动恢复"`, code, '自动恢复');
  checkNotContains(`${rel} 代码里不出现"同步即可获取"`, code, '同步即可获取');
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
