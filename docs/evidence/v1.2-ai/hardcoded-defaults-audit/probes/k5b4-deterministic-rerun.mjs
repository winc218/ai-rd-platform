// 确定性复跑：把「正确重构会变红」这个结论复现 3 次，排除偶发。
// 契约脚本 hash 固定：3abd5103a973d1b0（== HEAD，无人并发编辑）。
import { readFileSync, writeFileSync, copyFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, 'frontend');
const BADGE = join(FRONTEND, 'src', 'components', 'ArtifactSignatureBar.tsx');
const ORIG = join(HERE, '.tmp-badge.orig.tsx');
const SCRIPT = join(FRONTEND, 'scripts', 'spec-pre-review-contract.test.mjs');

const sha = (f) => createHash('sha256').update(readFileSync(f)).digest('hex').slice(0, 16);

function run() {
  let out = '';
  try {
    out = execFileSync(process.execPath, [SCRIPT], { encoding: 'utf8', cwd: FRONTEND });
  } catch (e) { out = (e.stdout || '') + (e.stderr || ''); }
  const m = out.match(/合计\s*(\d+)\s*条，失败\s*(\d+)/);
  return {
    failed: m ? +m[2] : null,
    dirtyFlag: /工作区有未提交改动/.test(out),
    fails: out.split('\n').filter((l) => l.startsWith('FAIL')).slice(0, 4),
  };
}

const UNKNOWN = `        : '判定需人工核对，解析级别未记录'}，`;
const IMPORT_ANCHOR = `export function fmtTokens`;

function correctRefactor() {
  let src = readFileSync(ORIG, 'utf8');
  src = src.replace(UNKNOWN, `        : PARSE_LEVEL_UNKNOWN_TEXT}，`);
  src = src.replace(IMPORT_ANCHOR,
    `import { PARSE_LEVEL_UNKNOWN_TEXT } from '../utils/specPreReview';\n\n${IMPORT_ANCHOR}`);
  return src;
}

console.log('契约脚本 sha:', sha(SCRIPT), '| badge 基线 sha:', sha(ORIG));
console.log('\n[基线] 未改动:', JSON.stringify(run()), '\n');

const rows = [];
for (let i = 1; i <= 3; i++) {
  writeFileSync(BADGE, correctRefactor(), 'utf8');
  const r = run();
  rows.push({ 轮次: i, 失败数: r.failed, 工作区脏标记: r.dirtyFlag, 失败的判据: r.fails.map((f) => f.slice(0, 46)) });
  copyFileSync(ORIG, BADGE);
  console.log(`[正确重构 第${i}次] 失败=${r.failed} 脏标记=${r.dirtyFlag}`);
  r.fails.forEach((f) => console.log('   ', f.slice(0, 120)));
}

copyFileSync(ORIG, BADGE);
console.log('\n[还原] badge sha:', sha(BADGE), '与基线一致:', sha(BADGE) === sha(ORIG));
console.log('\n汇总:', JSON.stringify(rows, null, 2));
