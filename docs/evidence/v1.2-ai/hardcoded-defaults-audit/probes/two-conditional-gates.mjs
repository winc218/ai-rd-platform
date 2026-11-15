/**
 * two-conditional-gates.mjs —— 查清 `hasConditionalHint`（显式条件词）与
 * `hasImplicitCondition`（隐含条件结构）这两道闸分别守住哪些句子。
 *
 * 为什么需要这个：这两道闸在 `hasAnyConditionalHint(raw) = hasConditionalHint(raw) || hasImplicitCondition(raw)`
 * 里是「或」的关系，而 `hasAnyConditionalHint` 又在 specPreReview.ts 里被调用两次。只关一道时，
 * 另一道仍在兜底，现象是「关了它，一条都不变红」——很容易被误读成「这道闸没用」。
 * 真正要回答的是：**关掉之后，哪几句的结论会翻**。
 *
 * 做法：三种变异各跑一遍，把每句的 tone 与基线比对，列出翻了的句子。
 *   M1  只让 hasConditionalHint 恒假（显式条件词失效）
 *   M2  只让 hasImplicitCondition 恒假（隐含条件结构失效）
 *   M3  两道同时恒假（等价整条 hasAnyConditionalHint 失效）
 *
 * 并发保护：写变异前校验盘上仍是我读到那版；还原只在盘上仍是我写的变异版时进行。
 * 本机 mkdtemp(tmpdir()) 会 EPERM，所以备份就地放在 .probe-backup/。
 *
 * 用法：node two-conditional-gates.mjs
 */
import { mkdirSync, readFileSync, rmSync, writeFileSync, existsSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { execFileSync, spawnSync } from 'node:child_process';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');
const CONTRACT = join(REPO, 'frontend', 'scripts', 'spec-pre-review-contract.test.mjs');
const OUTDIR = join(HERE, '.probe-out');
const BACKUP = join(HERE, '.probe-backup');
const ESBUILD = join(REPO, 'frontend', 'node_modules', 'esbuild', 'bin', 'esbuild');

const sha = (s) => createHash('sha256').update(s).digest('hex').slice(0, 16);
const read = (p) => readFileSync(p, 'utf8');

/** 编译当前盘上的源码并动态 import。 */
async function loadModule(tag) {
  mkdirSync(OUTDIR, { recursive: true });
  const outfile = join(OUTDIR, `m-${tag}.mjs`);
  if (existsSync(outfile)) rmSync(outfile, { force: true });
  const r = spawnSync(process.execPath, [ESBUILD, SRC, '--bundle', '--format=esm', `--outfile=${outfile}`, '--log-level=error'], { encoding: 'utf8' });
  if (r.status !== 0) throw new Error(`esbuild 失败: ${r.stderr || r.stdout}`);
  return import(pathToFileURL(outfile).href + `?t=${Date.now()}`);
}

/**
 * 句子表。每句标注它期望由哪道闸负责，用于和实测对照。
 * 这个标注只是「读代码后的预判」，真正的判据永远是下面跑出来的 tone 变化。
 */
const SENTENCES = [
  // ---- 预期只有【显式条件词】这道闸负责 ----
  ['显式', '需补充接口异常场景说明'],
  ['显式', '待澄清接口幂等语义'],
  ['显式', '需完善权限矩阵'],
  ['显式', '需复核数据字典'],
  ['显式', '有条件通过'],
  ['显式', '条件通过的前提是不解决这 3 个问题就不行的'],

  // ---- 预期只有【隐含条件结构】这道闸负责（D11 那十条的形状）----
  ['隐含', '补充接口异常场景说明后可放行'],
  ['隐含', '修改第 3 章的数据字典后同意进入开发'],
  ['隐含', '完善权限矩阵后可放行'],
  ['隐含', '补齐验收用例后可通过'],
  ['隐含', '修正字段校验规则后可放行'],
  ['隐含', '整改后再提交评审'],
  ['隐含', '优化性能指标后可放行'],

  // ---- 两道都可能命中的交叉句 ----
  ['交叉', '需补充接口异常场景说明后可放行'],

  // ---- 预期两道都不负责（对照：不管怎么关都不许翻）----
  ['对照', '同意进入开发'],
  ['对照', '通过'],
  ['对照', '补充说明，建议通过'],
  ['对照', '需修改后通过'],
  ['对照', '补充后重新评审通过'],
  ['对照', '不存在不通过的问题'],
  ['对照', '存在 3 个阻断问题，不能通过'],
];

/** 三种变异：分别把一道闸的判定函数改成恒假。 */
const MUTATIONS = [
  {
    id: 'M1',
    label: '只关【显式条件词】hasConditionalHint → false',
    at: 'function hasConditionalHint(raw: string): boolean {',
    body: '  return CONDITIONAL_HINT.test(raw);',
    patch: '  return false; // MUTANT M1',
  },
  {
    id: 'M2',
    label: '只关【隐含条件结构】hasImplicitCondition → false',
    at: 'function hasImplicitCondition(raw: string): boolean {',
    body: '  return IMPLICIT_CONDITION.test(raw);',
    patch: '  return false; // MUTANT M2',
  },
  {
    id: 'M3',
    label: '两道同时关（等价 hasAnyConditionalHint 失效）',
    at: 'function hasAnyConditionalHint(raw: string): boolean {',
    body: '  return hasConditionalHint(raw) || hasImplicitCondition(raw);',
    patch: '  return false; // MUTANT M3',
  },
  {
    id: 'M4',
    label: '只删 :577 那一行（证明它是否真冗余）',
    find: "  if (hasImplicitCondition(raw)) return 'conditional';",
    replace: "  // MUTANT M4: 这一行被删掉（等价于 not taken）",
  },
];

function applyMutation(src, m) {
  // 两种写法：at+body 精确替换函数体，或 find→replace 直接换一段。
  if (m.find !== undefined) {
    if (!src.includes(m.find)) {
      throw new Error(`${m.id} 锚点未命中。期望片段:\n${m.find}\n——源码可能已被别人改过。`);
    }
    return src.replace(m.find, m.replace);
  }
  const full = m.at + '\n' + m.body;
  if (!src.includes(full)) {
    throw new Error(`${m.id} 锚点未命中。期望片段:\n${full}\n——源码可能已被别人改过。`);
  }
  return src.replace(full, m.at + '\n' + m.patch);
}

function restoreIfMine(path, mutatedText, original) {
  const now = read(path);
  if (now === original) return 'unchanged';   // 本来就是原样
  if (now !== mutatedText) return 'CONFLICT'; // 别人改过，不动
  writeFileSync(path, original);
  return 'restored';
}

const runTones = async (tag) => {
  const m = await loadModule(tag);
  const tones = {};
  for (const [, s] of SENTENCES) {
    tones[s] = m.normalizePreReview({ decision: s }).decisionTone;
  }
  return tones;
};

// ---------------- 主流程 ----------------
const original = read(SRC);
const srcSha0 = sha(original);
const contractSha0 = sha(read(CONTRACT));
mkdirSync(BACKUP, { recursive: true });
writeFileSync(join(BACKUP, 'specPreReview.ts.orig'), original);

const head = execFileSync('git', ['rev-parse', '--short', 'HEAD'], { cwd: REPO, encoding: 'utf8' }).trim();
const dirty = execFileSync('git', ['status', '--porcelain', '--', 'frontend/src/utils/specPreReview.ts'], { cwd: REPO, encoding: 'utf8' }).trim();

console.log(`HEAD ${head}`);
console.log(`源码 sha ${srcSha0}   契约 sha ${contractSha0}`);
console.log(`工作区该文件: ${dirty || '(干净)'}`);
console.log(`句子 ${SENTENCES.length} 条\n`);

let base;
try {
  base = await runTones('base');
} catch (e) {
  console.error('基线加载失败:', e.message);
  process.exit(1);
}

const results = [];
for (const mut of MUTATIONS) {
  let mutatedText = null;
  let restoreState = 'n/a';
  try {
    if (sha(read(SRC)) !== srcSha0) throw new Error('在我运行期间源码被改动了，中止（结论无效）');
    mutatedText = applyMutation(original, mut);
    writeFileSync(SRC, mutatedText);

    const tones = await runTones(mut.id);
    const flips = SENTENCES
      .filter(([, s]) => tones[s] !== base[s])
      .map(([gate, s]) => ({ gate, s, from: base[s], to: tones[s] }));
    results.push({ mut, flips, ok: true });
  } catch (e) {
    results.push({ mut, flips: [], ok: false, err: e.message });
  } finally {
    if (mutatedText !== null) {
      restoreState = restoreIfMine(SRC, mutatedText, original);
      if (restoreState === 'CONFLICT') {
        writeFileSync(join(BACKUP, `CONFLICT-${mut.id}.ts`), read(SRC));
        console.error(`!! ${mut.id} 还原冲突：盘上已不是我的变异版，原样备份到 .probe-backup/CONFLICT-${mut.id}.ts，未覆盖`);
      }
    }
    results[results.length - 1].restoreState = restoreState;
  }
}

// ---------------- 报告 ----------------
console.log('===== 基线 =====');
for (const [gate, s] of SENTENCES) console.log(`  [${gate}] ${base[s].padEnd(12)} ${s}`);

for (const r of results) {
  console.log(`\n===== ${r.mut.id} ${r.mut.label} =====`);
  if (!r.ok) { console.log(`  变异未能执行: ${r.err}`); continue; }
  if (r.flips.length === 0) {
    console.log('  翻了 0 句 —— 这道闸单独关掉不改变任何结论（另一道在兜底，或它本身冗余）');
  } else {
    console.log(`  翻了 ${r.flips.length} 句：`);
    for (const f of r.flips) console.log(`    [${f.gate}] ${f.s}   ${f.from} → ${f.to}`);
  }
  console.log(`  还原: ${r.restoreState}`);
}

const srcSha1 = sha(read(SRC));
const contractSha1 = sha(read(CONTRACT));
console.log(`\n还原核对: 源码 ${srcSha0} → ${srcSha1} ${srcSha0 === srcSha1 ? '✅ 一致' : '❌ 不一致！'}`);
console.log(`          契约 ${contractSha0} → ${contractSha1} ${contractSha0 === contractSha1 ? '✅ 未变' : '⚠️ 期间被别人改过，上面的结论需复核'}`);

rmSync(OUTDIR, { recursive: true, force: true });
rmSync(BACKUP, { recursive: true, force: true });
console.log('清理: 编译产物与备份已删除');
