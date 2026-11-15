/**
 * 同一批句子，在两个版本上各跑一遍——证明 Chief 的观测是真的，但他测的不是 HEAD。
 *
 * 4bf28c6（02:23:43）不含 cb99945（02:30:54，D13 修复），两者相差 7 分钟。
 *
 * 跑法：node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/d13-two-versions.mjs
 */
import { mkdirSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const { build } = await import(
  pathToFileURL(join(REPO, 'frontend', 'node_modules', 'esbuild', 'lib', 'main.js')).href
);

const OUT_DIR = join(HERE, '.d13v-out');
rmSync(OUT_DIR, { recursive: true, force: true });
mkdirSync(OUT_DIR, { recursive: true });

// 从 git 里取指定版本的源码文本，hash 后单独编译
function compileRev(rev) {
  const text = execFileSync('git', ['show', `${rev}:frontend/src/utils/specPreReview.ts`],
    { cwd: REPO, encoding: 'utf8', maxBuffer: 10 * 1024 * 1024 });
  const sha = createHash('sha256').update(text).digest('hex').slice(0, 16);
  const src = join(OUT_DIR, `sp-${rev}.ts`);
  writeFileSync(src, text);
  const outfile = join(OUT_DIR, `sp-${rev}.mjs`);
  return { src, outfile, sha };
}

const { writeFileSync } = await import('node:fs');

const REAL_RESP = {
  requirementId: 1, specVersion: 3, aiMode: 'REAL', needsHumanConfirm: false,
  parseLevel: 1, parseLevelMethod: '', decision: 'PASS', summary: 'ok', humanConfirmBadge: '',
};

// Chief 上一轮贴的 12 条（回退侧）+ 5 条（放行侧）
const CHIEF_BACK = [
  '没有发现问题', '未发现问题', '不存在明显问题', '没有任何阻断项', '无明显风险',
  '未发现阻断问题', '没有问题', '未发现阻断性问题，需求描述完整，建议进入下一阶段',
  '没有明显风险，可以进入开发', '本次评审未发现 P0 问题', '不存在阻断项', '无阻断问题，同意进入开发',
];
const CHIEF_FWD = [
  '存在 3 个阻断问题，必须修复', '发现严重缺陷', '发现 2 个 P0 问题', '存在字段缺失',
  '有严重风险，需修复后重新评审',
];

const REVS = ['4bf28c6', 'HEAD'];
const result = {};

for (const rev of REVS) {
  const { src, outfile, sha } = compileRev(rev);
  await build({ entryPoints: [src], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
  const m = await import(pathToFileURL(outfile).href);
  const toneOf = (s) => m.normalizePreReview({ ...REAL_RESP, decision: s }).decisionTone;
  result[rev] = { sha, back: CHIEF_BACK.map(s => [s, toneOf(s)]), fwd: CHIEF_FWD.map(s => [s, toneOf(s)]) };
}

console.log(`4bf28c6 源码 sha: ${result['4bf28c6'].sha}`);
console.log(`HEAD    源码 sha: ${result['HEAD'].sha}\n`);

console.log('── 回退侧（说「没问题」）──');
console.log('句子'.padEnd(40) + '4bf28c6'.padEnd(12) + 'HEAD');
for (let i = 0; i < CHIEF_BACK.length; i++) {
  const a = result['4bf28c6'].back[i][1], b = result['HEAD'].back[i][1];
  console.log(CHIEF_BACK[i].padEnd(38) + String(a).padEnd(12) + String(b) + (a !== b ? '   ← 变了' : ''));
}

console.log('\n── 放行侧（说「有病」）──');
console.log('句子'.padEnd(40) + '4bf28c6'.padEnd(12) + 'HEAD');
for (let i = 0; i < CHIEF_FWD.length; i++) {
  const a = result['4bf28c6'].fwd[i][1], b = result['HEAD'].fwd[i][1];
  console.log(CHIEF_FWD[i].padEnd(38) + String(a).padEnd(12) + String(b) + (a !== b ? '   ← 变了' : ''));
}

rmSync(OUT_DIR, { recursive: true, force: true });
