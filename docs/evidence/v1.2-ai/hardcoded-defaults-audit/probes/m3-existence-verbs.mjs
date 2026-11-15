/**
 * M3 复核：清空 EXISTENCE_VERBS 之后，D13a（说「没问题」）还守不守得住。
 *
 * Chief 的原话：「清空 EXISTENCE_VERBS 之后 0 条失败，等于 D13a 这条修复现在没有断言守着」。
 * 我不引用他的结论，自己跑一遍。
 *
 * 做法：备份 → 变异 → 跑契约 → 还原 → sha 比对。任何一步 sha 不符就中止。
 *
 * 跑法：node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/m3-existence-verbs.mjs
 */
import { readFileSync, writeFileSync, copyFileSync, existsSync } from 'node:fs';
import { execFileSync, spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');
const CONTRACT = join(REPO, 'frontend', 'scripts', 'spec-pre-review-contract.test.mjs');
const BACKUP = SRC + '.m3bak';

const NODE = process.execPath;
const sha = (p) => createHash('sha256').update(readFileSync(p)).digest('hex').slice(0, 16);
const headSha = execFileSync('git', ['rev-parse', '--short', 'HEAD'], { cwd: REPO, encoding: 'utf8' }).trim();

const original = readFileSync(SRC, 'utf8');
const origSha = sha(SRC);
const contractShaBefore = sha(CONTRACT);
console.log(`HEAD ${headSha}`);
console.log(`源码 sha ${origSha}  契约 sha ${contractShaBefore}\n`);

function runContract() {
  // 契约脚本有失败时退出码是 1，不能用 execFileSync（它会抛）。spawnSync 允许非零。
  const r = spawnSync(NODE, [CONTRACT], { cwd: join(REPO, 'frontend'), encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });
  const out = r.stdout || '';
  if (!out.trim()) throw new Error(`契约无输出，stderr=${(r.stderr || '').slice(0, 500)}`);
  const last = out.trim().split('\n').pop();
  const fails = [...out.matchAll(/^FAIL (\S+)/gm)].map(m => m[1]);
  return { last, fails };
}

const baseline = runContract();
console.log(`基线        : ${baseline.last}`);
console.log(`基线失败项  : [${baseline.fails.join(', ')}]\n`);

// ── 找 EXISTENCE_VERBS 定义 ──
const line = original.split('\n').find(l => /const EXISTENCE_VERBS/.test(l));
if (!line) { console.log('!! 没找到 EXISTENCE_VERBS 定义'); process.exit(1); }
console.log(`找到定义: ${line.trim()}\n`);

copyFileSync(SRC, BACKUP);
let restored = false;
const restore = () => {
  if (restored) return;
  restored = true;
  if (existsSync(BACKUP)) { copyFileSync(BACKUP, SRC); }
};
process.on('exit', restore);
process.on('SIGINT', () => { restore(); process.exit(1); });

try {
  // 变异：把数组清空，保持语法合法
  const mutated = original.replace(/const EXISTENCE_VERBS = \[[^\]]*\];/, 'const EXISTENCE_VERBS = [];');
  if (mutated === original) { console.log('!! 变异没生效（正则没匹配）'); process.exit(1); }
  writeFileSync(SRC, mutated);
  console.log(`变异后源码 sha ${sha(SRC)}  （应为 ${origSha} 不同的值）\n`);

  const m3 = runContract();
  console.log(`M3 清空 EXISTENCE_VERBS: ${m3.last}`);
  console.log(`M3 失败项   : [${m3.fails.join(', ')}]`);

  const newFails = m3.fails.filter(f => !baseline.fails.includes(f));
  const goneFails = baseline.fails.filter(f => !m3.fails.includes(f));
  console.log(`\n新增失败（= 抓到变异）: [${newFails.join(', ')}]  共 ${newFails.length} 条`);
  console.log(`消失的失败            : [${goneFails.join(', ')}]  共 ${goneFails.length} 条`);
  console.log(`\n结论: ${newFails.length === 0 ? '⚠️ 逃逸——D13a 这条修复没有断言守着' : '✅ 守住了，'+newFails.length+' 条断言抓到'}`);
} finally {
  restore();
  const backSha = sha(SRC);
  console.log(`\n还原后源码 sha ${backSha}  ${backSha === origSha ? '== 基线 ✅' : '!! 不等于基线'}`);
  const contractShaAfter = sha(CONTRACT);
  console.log(`契约 sha 跑前 ${contractShaBefore} / 跑后 ${contractShaAfter}  ${contractShaAfter === contractShaBefore ? '未变 ✅' : '!! 变了，结论无效'}`);
  try { execFileSync('rm', ['-f', BACKUP]); } catch {}
}
