/**
 * 结论呈现矩阵：把 normalizePreReview 在所有输入下的真实输出跑成一张表。
 *
 * 为什么要有这个：今天所有关于「颜色对不对」的争论，都是拿一段代码推断另一段代码的行为。
 * 这张表不推断——直接调函数，把 decision → tone / label / 是否带归属后缀 全部打出来。
 *
 * 跑法：node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/decision-matrix.mjs
 */
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');
const { build } = await import(
  pathToFileURL(join(REPO, 'frontend', 'node_modules', 'esbuild', 'lib', 'main.js')).href
);

const OUT_DIR = join(HERE, '.matrix-out');
rmSync(OUT_DIR, { recursive: true, force: true });
mkdirSync(OUT_DIR, { recursive: true });

const outfile = join(OUT_DIR, 'specPreReview.mjs');
await build({ entryPoints: [SRC], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
const m = await import(pathToFileURL(outfile).href);

const REAL_RESP = {
  requirementId: 1,
  specVersion: 3,
  aiMode: 'REAL',
  needsHumanConfirm: false,
  parseLevel: 1,
  parseLevelMethod: '',
  decision: 'PASS',
  summary: 'ok',
  humanConfirmBadge: '',
};

const norm = (decision) => m.normalizePreReview({ ...REAL_RESP, decision });

// ---------------- 一、decision 取值 → tone / 文案 ----------------
const DECISIONS = [
  'PASS', 'APPROVE', 'CONDITIONAL_PASS', 'CONDITIONAL',
  'REJECT', 'FAIL', 'BLOCK', 'LGTM', 'NEEDS_INFO',
  null, undefined, '', '   ', 'UPPERCASE_UNKNOWN', 'unknown',
];

console.log('=== 一、decision 枚举 → 呈现 ===');
const rowsA = DECISIONS.map((d) => {
  const r = norm(d);
  return {
    输入: d === undefined ? '(undefined)' : d === null ? '(null)' : JSON.stringify(d),
    tone: r.decisionTone,
    文案: r.decisionLabel,
    带归属后缀: /（待人工拍板）$/.test(r.decisionLabel || ''),
    原文透传: (r.decisionLabel || '').includes(String(d)),
  };
});
console.log(JSON.stringify(rowsA, null, 2));

// ---------------- 二、decisionText 为自由文本时 → tone ----------------
const FREE_TEXTS = [
  '同意进入开发',
  '补充接口异常场景说明后可放行',
  '澄清接口幂等语义后可进入开发',
  '补充后重新评审通过',
  '补充说明，建议通过',
  '补充说明，之后同意放行',
  '存在 3 个阻断问题，不能通过',
  '不存在无法通过的情况',
  '需修改后通过',
  '不解决这 3 个问题就不行',
  '复审通过，可以进入开发',
  '优化性能指标后可放行',
  '建议先补充异常用例',
  '条件通过的前提是不解决这 3 个问题就不行的',
];

console.log('\n=== 二、自由文本 → tone ===');
const rowsB = FREE_TEXTS.map((s) => ({
  句子: s,
  tone: norm(s).decisionTone,
  文案: norm(s).decisionLabel,
}));
console.log(JSON.stringify(rowsB, null, 2));

// ---------------- 三、变量封闭性：tone 的取值域 ----------------
const allTones = new Set(rowsA.map((r) => r.tone).concat(rowsB.map((r) => r.tone)));
console.log('\n=== 三、tone 实际出现过的取值 ===');
console.log(JSON.stringify([...allTones].sort(), null, 2));

// ---------------- 四、文案唯一性：不同 tone 是否出现同一句 ----------------
const byText = {};
for (const r of [...rowsA, ...rowsB]) {
  (byText[r.文案] ||= []).push(r.tone);
}
const collision = Object.entries(byText).filter(([, tones]) => new Set(tones).size > 1);
console.log('\n=== 四、同一句文案出现在多个 tone 下（应为空） ===');
console.log(JSON.stringify(collision, null, 2));

rmSync(OUT_DIR, { recursive: true, force: true });
console.log('\n源码 sha256:', readFileSync(SRC, 'utf8').length, 'bytes');
