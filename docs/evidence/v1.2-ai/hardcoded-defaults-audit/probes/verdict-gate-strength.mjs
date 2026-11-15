/**
 * hasVerdictWord 闸（「结论词优先」）的守护强度实测
 *
 * 起点：Chief 说「`hasVerdictWord` 闸只有 B10==H4 同一句重复（仅 1 句守着）」，
 * 要我补两句不同形态的双重否定。我先实测这句话本身是否成立。
 *
 * 背景（`frontend/src/utils/specPreReview.ts:492-493`）：
 *   const hasVerdictWord = negHits.length > 0 || posHits.length > 0;
 *   const defectEvidence = hasVerdictWord ? [] : collectDefectEvidence(raw);
 * 语义：句子里只要出现结论词（「通过/不通过」这类），缺陷维度整个不参与。
 *
 * 变异 M1：把 `hasVerdictWord` 恒设为 false（等价于「闸被整条去掉」）。
 * 若断言集真只有 1 句守着，M1 应当只让 1 条变红。
 *
 * 纪律：
 *  - 只 mutate 我自己备份后还原（sha 校验），跑完必还原。
 *  - 契约脚本 sha 跑前跑后比对，变了打印「结论无效」。
 *  - spawnSync 不 execFileSync（契约有失败时退出码 1，execFileSync 会抛）。
 */
import { readFileSync, writeFileSync, copyFileSync, existsSync, unlinkSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
// probes → hardcoded-defaults-audit → v1.2-ai → evidence → docs → 仓库根，共五层
const REPO = join(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');
const CONTRACT = join(REPO, 'frontend', 'scripts', 'spec-pre-review-contract.test.mjs');
const NODE = process.execPath;
const BAK = join(HERE, '.verdict-gate.bak');

const sha16 = (p) => createHash('sha256').update(readFileSync(p)).digest('hex').slice(0, 16);

function runContract() {
  const r = spawnSync(NODE, [CONTRACT], {
    cwd: join(REPO, 'frontend'), encoding: 'utf8', maxBuffer: 64 * 1024 * 1024,
  });
  const out = r.stdout || '';
  if (!out.trim()) throw new Error(`契约无输出，stderr=${(r.stderr || '').slice(0, 500)}`);
  const last = out.trim().split('\n').pop();
  const fails = [...out.matchAll(/^FAIL (.+)$/gm)].map((m) => m[1].trim());
  return { last, fails };
}

const headShort = spawnSync('git', ['rev-parse', '--short', 'HEAD'], { cwd: REPO, encoding: 'utf8' }).stdout.trim();
console.log(`HEAD ${headShort}`);
const srcSha0 = sha16(SRC);
const cfgSha0 = sha16(CONTRACT);
console.log(`源码 sha ${srcSha0}   契约 sha ${cfgSha0}\n`);

if (!existsSync(BAK)) copyFileSync(SRC, BAK);

const base = runContract();
console.log(`基线        : ${base.last}`);
console.log(`基线失败项  : ${base.fails.length ? base.fails.join(' | ') : '（无）'}\n`);

// ── 变异 M1：hasVerdictWord 恒为 false ──────────────────────────────
const original = readFileSync(SRC, 'utf8');
const ANCHOR = 'const hasVerdictWord = negHits.length > 0 || posHits.length > 0;';
if (!original.includes(ANCHOR)) {
  console.error('❌ 锚点不存在，中止（不改任何文件）');
  process.exit(1);
}
if (sha16(SRC) !== srcSha0) {
  console.error('❌ 盘上源码已变（别人改过），中止');
  process.exit(1);
}
const mutated = original.replace(ANCHOR, 'const hasVerdictWord = false; // MUTANT: 闸整条去掉');
writeFileSync(SRC, mutated, 'utf8');
const srcSha1 = sha16(SRC);

let mut;
try {
  console.log(`变异后源码 sha ${srcSha1}  （应与 ${srcSha0} 不同）\n`);
  mut = runContract();
} finally {
  // 还原：只在盘上仍是我写的那版时才覆盖（否则别人已接手）
  if (sha16(SRC) === srcSha1) {
    copyFileSync(BAK, SRC);
  }
}

const srcSha2 = sha16(SRC);
const cfgSha1 = sha16(CONTRACT);

console.log(`M1 hasVerdictWord 恒 false: ${mut.last}`);
console.log(`M1 失败项   : ${mut.fails.length ? mut.fails.join(' | ') : '（无）'}`);

const added = mut.fails.filter((f) => !base.fails.includes(f));
const removed = base.fails.filter((f) => !mut.fails.includes(f));
console.log(`\n新增失败（= 被这道闸的断言抓到的）: ${added.length ? added.join(' | ') : '（无）'}`);
console.log(`消失的失败                        : ${removed.length ? removed.join(' | ') : '（无）'}`);

console.log(`\n还原后源码 sha ${srcSha2}  ${srcSha2 === srcSha0 ? '== 基线 ✅' : '≠ 基线 ❌'}`);
console.log(`契约 sha 跑前 ${cfgSha0} / 跑后 ${cfgSha1}  ${cfgSha0 === cfgSha1 ? '未变 ✅' : '变了 ❌ 结论无效'}`);

if (existsSync(BAK) && sha16(SRC) === srcSha0) unlinkSync(BAK);

console.log(`\n结论: ${added.length === 0 ? '⚠️ 零守护——这条闸没有任何断言守着' : `✅ 有 ${added.length} 条断言抓到`}`);
process.exit(0);
