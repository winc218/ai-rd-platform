/**
 * D13 正反两向矩阵——「有病 / 没病」这一维到底通了没有。
 *
 * 背景：Chief 报「存在 3 个阻断问题，必须修复」被判 neutral（D13b，放行侧），
 * 我此前只报了「没有问题」被判 reject（D13a，回退侧）。同一缺口的两端。
 *
 * 跑法：每次重新 esbuild 编译，不读任何旧快照。
 *   node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/d13-two-sided-matrix.mjs
 */
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');
const { build } = await import(
  pathToFileURL(join(REPO, 'frontend', 'node_modules', 'esbuild', 'lib', 'main.js')).href
);

const sha = createHash('sha256').update(readFileSync(SRC)).digest('hex').slice(0, 16);
const OUT_DIR = join(HERE, '.d13-out');
rmSync(OUT_DIR, { recursive: true, force: true });
mkdirSync(OUT_DIR, { recursive: true });
const outfile = join(OUT_DIR, 'specPreReview.mjs');
await build({ entryPoints: [SRC], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
const m = await import(pathToFileURL(outfile).href);

const REAL_RESP = {
  requirementId: 1, specVersion: 3, aiMode: 'REAL', needsHumanConfirm: false,
  parseLevel: 1, parseLevelMethod: '', decision: 'PASS', summary: 'ok', humanConfirmBadge: '',
};
const toneOf = (s) => m.normalizePreReview({ ...REAL_RESP, decision: s }).decisionTone;

// ── A 组：放行侧（D13b）——说「有病」，必须 reject，不许 neutral ──
const A = [
  ['存在 3 个阻断问题，必须修复', 'C-chief'],
  ['发现严重缺陷', 'C-chief'],
  ['发现 2 个 P0 问题', 'C-chief'],
  ['存在字段缺失', 'C-chief'],
  ['有严重风险，需修复后重新评审', 'C-chief'],
  ['存在三个阻断问题，必须修复', 'C-变体-中文数字'],
  ['有缺陷', 'C-最短'],
  ['存在异常', 'C-异常'],
  ['出现阻断', 'C-出现'],
  ['见问题清单第 3 条', 'C-见'],
];

// ── B 组：回退侧（D13a）——说「没病」，必须 pass，不许 reject ──
const B = [
  ['没有问题', 'D13a-原始'],
  ['不存在缺陷', 'D13a'],
  ['未发现风险', 'D13a'],
  ['无异常', 'D13a'],
  ['没有阻断问题', 'D13a'],
  ['不存在任何字段缺失', 'D13a'],
  ['未见异常', 'D13a'],
];

// ── C 组：中性对照——真没给结论，必须 neutral ──
const C = [
  ['建议先补充异常用例', 'C-control-中性'],
  ['', 'C-control-空串'],
  ['LGTM', 'C-control-未识别'],
];

// ── D 组：陷阱——缺陷词与结论词同时出现，看谁说了算 ──
const D = [
  ['没有问题，可以放行', 'pass', 'D-没病+可以放行'],
  ['存在 3 个阻断问题，不能通过', 'reject', 'D-有病+不能通过'],
  ['没有风险，同意放行', 'pass', 'D-没病+同意放行'],
  ['存在 3 个阻断问题，但已修复，同意放行', 'pass', 'D-有病但已解决'],
];

let rows = [], bad = 0;
const run = (list, want, tag) => {
  for (const [sent, why] of list) {
    const got = toneOf(sent);
    const ok = got === want;
    if (!ok) bad++;
    rows.push(`${ok ? 'OK  ' : 'FAIL'} [${tag}] ${JSON.stringify(sent)}\n         期望 ${want}\t实得 ${got}\t(${why})`);
  }
};
run(A, 'reject', 'A放行侧');
run(B, 'pass', 'B回退侧');
run(C, 'neutral', 'C中性');
for (const [sent, want, why] of D) {
  const got = toneOf(sent);
  const ok = got === want;
  if (!ok) bad++;
  rows.push(`${ok ? 'OK  ' : 'FAIL'} [D陷阱] ${JSON.stringify(sent)}\n         期望 ${want}\t实得 ${got}\t(${why})`);
}

console.log(`源码 sha: ${sha}`);
console.log(`HEAD: ${process.env.HEAD_SHA || '(未传)'}\n`);
console.log(rows.join('\n'));
console.log(`\n合计 ${rows.length} 条，失败 ${bad}`);
rmSync(OUT_DIR, { recursive: true, force: true });
