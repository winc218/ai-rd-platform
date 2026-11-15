/**
 * D11 / D11b 守护强度实测（变异探针）。
 *
 * 背景：产品经理指出「行为对」和「有守护」是两件事，台账必须分两列写。
 * 架构师做过一次变异（去掉 hasVerdictWord 那道闸）只有 1 条变红。
 * 本探针不引用任何人的结论，自己把 D11/D11b 涉及的每一道闸逐个拆掉，看有几条断言能发现。
 *
 * 跑法：node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/d11-guard-strength.mjs
 *
 * 设计要点（沿用 k5b5 的教训）：
 *  - 备份到系统临时目录，不往仓库里丢 .tmp-* 副本；
 *  - 每个变异前后按 sha256 校验还原，还原失败直接抛；
 *  - 契约脚本本身跑前跑后比对 sha，变了就标记「结论无效」（多人在同一个工作树里改）。
 */
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');
const CONTRACT = join(REPO, 'frontend', 'scripts', 'spec-pre-review-contract.test.mjs');
const ORIGINAL = readFileSync(SRC, 'utf8');

const sha = (buf) => createHash('sha256').update(buf).digest('hex').slice(0, 16);
const BASE_SHA = sha(ORIGINAL);
const CONTRACT_SHA_BEFORE = sha(readFileSync(CONTRACT));

/**
 * 备份目录：优先系统临时目录；本机 AppData\Local\Temp 会 EPERM（沙箱），
 * 兜底放到探针旁边的隐藏目录，并在 finally 里删掉。
 * 磁盘备份的意义只在一种情况下生效：进程被硬杀，in-memory 的 ORIGINAL 也没了。
 */
function makeBackupDir() {
  const candidates = [
    () => mkdtempSync(join(tmpdir(), 'd11-probe-')),
    () => {
      const d = join(HERE, '.probe-backup');
      mkdirSync(d, { recursive: true });
      return d;
    },
  ];
  for (const make of candidates) {
    try {
      return make();
    } catch {
      /* 换下一个 */
    }
  }
  return null; // 都失败就只靠 in-memory（仍会做 sha 校验）
}

const BACKUP_DIR = makeBackupDir();
const BACKUP = BACKUP_DIR ? join(BACKUP_DIR, 'specPreReview.ts') : null;
if (BACKUP) writeFileSync(BACKUP, ORIGINAL);

function runContract() {
  try {
    const out = execFileSync(process.execPath, [CONTRACT], { cwd: REPO, encoding: 'utf8' });
    return out;
  } catch (e) {
    // 契约脚本失败时以非 0 退出，输出仍在 stdout/stderr 里
    return (e.stdout || '') + (e.stderr || '');
  }
}

function summarize(out) {
  const tail = out.match(/合计 (\d+) 条，失败 (\d+)/);
  const fails = [...out.matchAll(/^FAIL (.+)$/gm)].map((m) => m[1].trim());
  return {
    total: tail ? Number(tail[1]) : -1,
    failed: tail ? Number(tail[2]) : -1,
    fails,
  };
}

let weOwnTheFile = false; // 盘上的内容是不是我们写的
let lastWritten = null;

function restoreSafely() {
  const now = sha(readFileSync(SRC));
  // 盘上还是我们写的变异版 → 可以还原；
  // 已经不是我写的了（别人改了） → 一个字节都不许动，只报告。
  if (lastWritten !== null && now === sha(lastWritten)) {
    writeFileSync(SRC, ORIGINAL);
    weOwnTheFile = false;
    lastWritten = null;
    const after = sha(readFileSync(SRC));
    if (after !== BASE_SHA) throw new Error(`还原失败：${after} != ${BASE_SHA}`);
    return '已还原';
  }
  weOwnTheFile = false;
  return '盘上已非我写的内容，未还原（避免覆盖他人的编辑）';
}

/**
 * 并发写入保护：这是多人在同一个工作树里改的仓库，
 * 我读 ORIGINAL 之后、写变异之前，别人可能已经存了一笔真改动。
 * 直接覆盖会静默吃掉别人的编辑。所以每次写之前先确认「盘上还是我读的那一版」，
 * 不是我读的那一版就立刻收手——宁可探针作废，也不能覆盖别人的代码。
 */
function assertUnchanged() {
  const now = sha(readFileSync(SRC));
  if (now !== BASE_SHA) {
    throw new Error(
      `并发写入：specPreReview.ts 在本次探针运行期间被改动（${BASE_SHA} → ${now}），`
      + '已停止后续变异，且不还原（避免覆盖他人编辑）。结论作废，请重跑。',
    );
  }
}

const CASES = [
  {
    name: 'M0 基线（不改）',
    mutate: (s) => s,
  },
  {
    name: 'M1 拆掉 hasAnyConditionalHint 里的 || hasImplicitCondition',
    mutate: (s) =>
      s.replace(
        'return hasConditionalHint(raw) || hasImplicitCondition(raw);',
        'return hasConditionalHint(raw);',
      ),
  },
  {
    name: 'M2 拆掉 :562 的 if (hasImplicitCondition(raw)) return conditional',
    mutate: (s) =>
      s.replace('  if (hasImplicitCondition(raw)) return \'conditional\';', ''),
  },
  {
    name: 'M3 去掉动词前的 (?<![需待]) 反向断言（C6 该翻案）',
    mutate: (s) => s.replace('`(?<![需待])(${IMPLICIT_CONDITION_VERBS.join(\'|\')})`', '`(${IMPLICIT_CONDITION_VERBS.join(\'|\')})`'),
  },
  {
    name: 'M4 把「后」这个必需结构去掉（只剩动词）',
    mutate: (s) =>
      s.replace("  + '[^，。；！？,;!?、\\\\n]{0,16}?后'", "  + '[^，。；！？,;!?、\\\\n]{0,16}?'"),
  },
  {
    name: 'M5 动词表砍到只剩 2 个（模拟 R14a 双侧锁）',
    mutate: (s) =>
      s.replace(
        "'补充', '修改', '完善', '补齐', '调整', '修正', '优化', '澄清', '修复', '更新', '整改',",
        "'补充', '澄清',",
      ),
  },
  {
    name: 'M6 DEFER_HINT 退回逐字硬编码两个动词',
    mutate: (s) =>
      s.replace(
        "`(?:${IMPLICIT_CONDITION_VERBS.join('|')})后|待补充|需补充|后再评审|再评审`",
        "`补充后|待补充|需补充|澄清后|后再评审|再评审`",
      ),
  },
  {
    name: 'M7 把「后」与结论词之间的空隙放开（允许跨小句）',
    mutate: (s) => s.replace("+ '[^，。；！？,;!?、\\\\n]{0,16}?后'", "+ '[\\\\s\\\\S]{0,16}?后'"),
  },
  {
    name: 'M8 让 IMPLICIT_CONDITION 恒真（最简单的一种假实现）',
    mutate: (s) =>
      s.replace(
        'function hasImplicitCondition(raw: string): boolean {\n  return IMPLICIT_CONDITION.test(raw);\n}',
        'function hasImplicitCondition(_raw: string): boolean {\n  return true;\n}',
      ),
  },
];

const results = [];
let restoreReport = '（未进入变异循环）';
try {
  for (const c of CASES) {
    assertUnchanged();
    const mutated = c.mutate(ORIGINAL);
    if (mutated === ORIGINAL && c.name !== 'M0 基线（不改）') {
      results.push({ 写法: c.name, 状态: '跳过（锚点没命中，源码可能已变）' });
      continue;
    }
    if (mutated !== ORIGINAL) {
      lastWritten = mutated;
      weOwnTheFile = true;
      writeFileSync(SRC, mutated);
    }
    const r = summarize(runContract());
    const restored = restoreSafely();
    results.push({
      写法: c.name,
      总数: r.total,
      失败: r.failed,
      逃逸: r.failed === 0,
      红的是: r.fails.slice(0, 6),
      还原: restored,
    });
  }
} catch (e) {
  results.push({ 写法: '中止', 原因: String(e.message || e) });
} finally {
  restoreReport = (() => {
    try {
      return restoreSafely();
    } catch (e) {
      return `还原异常：${String(e.message || e)}`;
    }
  })();
  if (BACKUP_DIR) rmSync(BACKUP_DIR, { recursive: true, force: true });
}

const contractShaAfter = sha(readFileSync(CONTRACT));
console.log(`源码 sha256: ${BASE_SHA}（还原后 ${sha(readFileSync(SRC))}）`);
console.log(`契约 sha256: ${CONTRACT_SHA_BEFORE} → ${contractShaAfter}`);
if (contractShaAfter !== CONTRACT_SHA_BEFORE) {
  console.log('⚠️ 契约脚本在本次运行期间被改动过 —— 各行结果可能不可比，结论无效。');
}
console.log(JSON.stringify(results, null, 2));
