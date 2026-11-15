/**
 * 针对 d11-guard-strength 里两个逃逸变异（M2 / M7）做定点确认：
 * 它们是真的漏检，还是「改了但行为没变」。
 *
 * 跑法：node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/d11-escape-triage.mjs
 */
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');

// esbuild 装在 frontend/node_modules 里，探针不在那条 node_modules 链上，
// 所以按绝对路径 import，而不是裸 import 'esbuild'。
const { build } = await import(
  pathToFileURL(join(REPO, 'frontend', 'node_modules', 'esbuild', 'lib', 'main.js')).href
);
const { createHash } = await import('node:crypto');
const ORIGINAL = readFileSync(SRC, 'utf8');
const sha = (b) => createHash('sha256').update(b).digest('hex').slice(0, 16);
const BASE = sha(ORIGINAL);

const OUT_DIR = join(HERE, '.triage-out');
rmSync(OUT_DIR, { recursive: true, force: true });
mkdirSync(OUT_DIR, { recursive: true });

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

async function toneUnder(source, tag, sentences) {
  const outfile = join(OUT_DIR, `${tag}.mjs`);
  writeFileSync(SRC, source);
  try {
    await build({ entryPoints: [SRC], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
    const m = await import(`${pathToFileURL(outfile).href}?t=${Date.now()}${tag}`);
    return sentences.map((s) => ({
      句子: s,
      tone: m.normalizePreReview({ ...REAL_RESP, decision: s }).decisionTone,
    }));
  } finally {
    writeFileSync(SRC, ORIGINAL);
  }
}

const SENTENCES = [
  // M2 相关：只走「没有结论词」那条出口的句子
  '澄清接口幂等语义后可进入开发',
  '澄清接口幂等语义后进入开发',
  // M7 相关：跨小句但带「后」——现有断言里没有这一条
  '补充说明，随后确认通过',
  '补充说明，之后同意放行',
  '修改了接口，后经复审通过',
  // 已有的对照
  '补充说明，建议通过',
  '补充接口异常场景说明后可放行',
];

const cases = [
  ['原样', (s) => s],
  [
    'M2 拆掉 :562',
    (s) => s.replace("  if (hasImplicitCondition(raw)) return 'conditional';\n", ''),
  ],
  [
    'M7 跨小句放开',
    (s) => s.replace("+ '[^，。；！？,;!?、\\\\n]{0,16}?后'", "+ '[\\\\s\\\\S]{0,16}?后'"),
  ],
];

const rows = {};
let restoreNote = '';
try {
  for (const [tag, fn] of cases) {
    const mutated = fn(ORIGINAL);
    if (mutated === ORIGINAL && tag !== '原样') {
      rows[tag] = '锚点没命中';
      continue;
    }
    rows[tag] = await toneUnder(mutated, tag.replace(/[^a-zA-Z0-9]/g, '_'), SENTENCES);
  }
} finally {
  writeFileSync(SRC, ORIGINAL);
  restoreNote = sha(readFileSync(SRC)) === BASE ? '已还原且 sha 一致' : '⚠️ 还原后 sha 不一致';
  rmSync(OUT_DIR, { recursive: true, force: true });
}

// 先按句子、再按变异，横着看差异更直观
const bySentence = SENTENCES.map((s) => {
  const row = { 句子: s };
  for (const [tag] of cases) {
    const list = rows[tag];
    row[tag] = Array.isArray(list) ? list.find((x) => x.句子 === s)?.tone ?? '?' : list;
  }
  row['有差异'] =
    row['原样'] !== row['M2 拆掉 :562'] || row['原样'] !== row['M7 跨小句放开'];
  return row;
});

console.log(JSON.stringify({ 源码sha: BASE, 还原: restoreNote, 对照: bySentence }, null, 2));
