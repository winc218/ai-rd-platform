/**
 * D11 四十条回归矩阵（10 改动类动词 × 4 后缀）实跑真值。
 *
 * 目的：settle「D11 到底修没修」——我的清单写「已修 6efb4c4，40 条 0 误判」，
 * 前端说「仍 27/40 落 pass」。两边都自称实测，那只能把矩阵原样跑一遍。
 *
 * 跑法：node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/d11-forty-matrix.mjs
 */
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');
const { build } = await import(
  pathToFileURL(join(REPO, 'frontend', 'node_modules', 'esbuild', 'lib', 'main.js')).href
);

const OUT_DIR = join(HERE, '.d11m-out');
rmSync(OUT_DIR, { recursive: true, force: true });
mkdirSync(OUT_DIR, { recursive: true });
const outfile = join(OUT_DIR, 'specPreReview.mjs');
await build({ entryPoints: [SRC], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
const m = await import(pathToFileURL(outfile).href);

const REAL_RESP = {
  requirementId: 1, specVersion: 3, aiMode: 'REAL', needsHumanConfirm: false,
  parseLevel: 1, parseLevelMethod: '', decision: 'PASS', summary: 'ok', humanConfirmBadge: '',
};
const toneOf = (summary) => m.normalizePreReview({ ...REAL_RESP, decision: summary }).decisionTone;

const VERBS = ['澄清', '补充', '修改', '完善', '补齐', '调整', '修正', '更新', '整改', '优化'];
const SUFFIX = [
  ['后可放行', 'conditional'],
  ['后可通过', 'conditional'],
  ['后同意', 'conditional'],
  ['后复审', 'conditional'],
];

let rows = [];
let bad = 0;
for (const v of VERBS) {
  for (const [suf, want] of SUFFIX) {
    const sent = `${v}${suf}`;
    const got = toneOf(sent);
    const ok = got === want;
    if (!ok) bad++;
    rows.push(`${ok ? 'OK  ' : 'FAIL'} ${v.padEnd(3)} ${suf}\t期望 ${want}\t实得 ${got}`);
  }
}
console.log(rows.join('\n'));
console.log(`\n合计 ${rows.length} 条，失败 ${bad}`);
rmSync(OUT_DIR, { recursive: true, force: true });
