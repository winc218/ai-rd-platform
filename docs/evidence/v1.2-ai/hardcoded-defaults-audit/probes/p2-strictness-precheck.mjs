/**
 * P2 收紧预检——把 `!== 'reject'` 改成 `=== 'pass'` 之前，先量一遍会不会把绿变红。
 *
 * 背景：Chief 12:52 要求「下批」做三件事：
 *   1. P2 那 11 句从 `got !== 'reject'` 改成 `check(..., toneOf(s), 'pass')`
 *   2. 补 D 组 3 句陷阱（按现状值写死）
 *   3. 脚本开头打印源码 sha
 *
 * 但第 1 条有个前提没人量过：**这 11 句现在真的都是 pass 吗？**
 * 如果不是（比如有几句是 conditional/neutral），那么收紧就会当场把绿变红，
 * 而那种红不是回归，是「现状本来就不满足更严的期望」——必须提前说清，
 * 否则下一个人会把 9 条红当成自己改坏了。
 *
 * 跑法：每次重新 esbuild 编译，不读任何旧快照。
 *   node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/p2-strictness-precheck.mjs
 */
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { execSync } from 'node:child_process';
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
const head = execSync('git log --oneline -1', { cwd: REPO, encoding: 'utf8' }).trim();
const dirty = execSync('git status --porcelain -- frontend/', { cwd: REPO, encoding: 'utf8' }).trim();

const OUT_DIR = join(HERE, '.p2-out');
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

// P2 那 11 句，逐字抄自 frontend/scripts/spec-pre-review-contract.test.mjs:873-884
const P2 = [
  '没有发现问题',
  '未发现问题',
  '不存在明显问题',
  '没有任何阻断项',
  '无明显风险',
  '未发现阻断问题',
  '没有问题',
  '不存在阻断项',
  '本次评审未发现 P0 问题',
  '未发现阻断性问题，需求描述完整，建议进入下一阶段',
  '没有明显风险，可以进入开发',
];

// D 组 3 句陷阱，逐字抄自 d13-two-sided-matrix.mjs 的 D 栏
const D = [
  '没有问题，可以放行',
  '没有风险，同意放行',
  '存在 3 个阻断问题，但已修复，同意放行',
];

console.log(`HEAD ${head}`);
console.log(`源码 specPreReview.ts sha ${sha}`);
console.log(`frontend/ 工作区 ${dirty === '' ? '干净' : '有未提交改动'}`);
console.log('');

let wouldRed = 0;
const rows = [];
for (const [group, list] of [['P2', P2], ['D', D]]) {
  for (const s of list) {
    const got = toneOf(s);
    const strictOk = got === 'pass';
    if (!strictOk) wouldRed += 1;
    rows.push({ group, s, got, weak: got !== 'reject', strict: strictOk });
  }
}

for (const r of rows) {
  const flag = r.strict ? '  ' : '!!';
  console.log(
    `${flag} [${r.group}] ${r.s.padEnd(34 - [...r.s].length)} 实得 ${String(r.got).padEnd(10)}` +
    ` 弱断言(!==reject) ${r.weak ? '绿' : '红'}  严断言(===pass) ${r.strict ? '绿' : '红'}`,
  );
}

console.log('');
console.log(`合计 ${rows.length} 句；收紧成 === 'pass' 后会变红 ${wouldRed} 句`);
if (wouldRed > 0) {
  console.log('!! 结论：不能直接收紧。上面标 !! 的那几句现状不是 pass，');
  console.log('!! 收紧会把「现状不满足更严期望」误报成「改坏了」。要先定这几句的正确档位。');
} else {
  console.log('结论：14 句现状全部是 pass，收紧不会把绿变红，可以直接改。');
}

rmSync(OUT_DIR, { recursive: true, force: true });
