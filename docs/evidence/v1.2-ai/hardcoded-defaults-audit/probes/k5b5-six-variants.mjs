// K5 / K5b 变异探针：六种写法逐一变异 → 跑全量契约 → 还原 → 逐字节比对 sha
//
// 自包含：启动时把「当前工作区」的 ConfirmBar.tsx / ArtifactSignatureBar.tsx
// 备份到系统临时目录，跑完按 sha 校验还原。不再依赖仓库根目录下的 .tmp-* 副本
// （那类副本本身就是仓库根目录残留的来源）。
//
// 用法：node k5b5-six-variants.mjs
// 前提：无并发编辑。跑之前先记录契约脚本 sha，跑完比对，两次不同则结论无效。
import { readFileSync, writeFileSync, copyFileSync, mkdtempSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { tmpdir } from 'node:os';

const HERE = dirname(fileURLToPath(import.meta.url));
// probes/ → hardcoded-defaults-audit → v1.2-ai → evidence → docs → 仓库根：五层
const REPO = join(HERE, '..', '..', '..', '..', '..');
const FRONTEND = join(REPO, 'frontend');
const BADGE = join(FRONTEND, 'src', 'components', 'ArtifactSignatureBar.tsx');
const CONFIRM = join(FRONTEND, 'src', 'pages', 'detail', 'ConfirmBar.tsx');
const SCRIPT = join(FRONTEND, 'scripts', 'spec-pre-review-contract.test.mjs');

const sha = (f) => createHash('sha256').update(readFileSync(f)).digest('hex').slice(0, 16);

// 自包含备份：放系统临时目录，不进仓库，不会变成 git 残留。
// 本机 `mkdtemp(process.env.TMPDIR)` 会 EPERM（2026-11-15 实测），
// 兜底退到仓库的 tmp/（`.gitignore:62 /tmp/` 已忽略），仍然不进 git。
function makeBackupDir() {
  try {
    return mkdtempSync(join(tmpdir(), 'k5b-probe-'));
  } catch (e) {
    if (e.code !== 'EPERM') throw e;
    const fallbackRoot = join(REPO, 'tmp');
    return mkdtempSync(join(fallbackRoot, 'k5b-probe-'));
  }
}
const BK = makeBackupDir();
const ORIG_B = join(BK, 'badge.orig.tsx');
const ORIG_C = join(BK, 'confirm.orig.tsx');
copyFileSync(BADGE, ORIG_B);
copyFileSync(CONFIRM, ORIG_C);
const BASE = { badge: sha(ORIG_B), confirm: sha(ORIG_C), script: sha(SCRIPT) };

function run() {
  let out = '';
  try { out = execFileSync(process.execPath, [SCRIPT], { encoding: 'utf8', cwd: FRONTEND }); }
  catch (e) { out = (e.stdout || '') + (e.stderr || ''); }
  const m = out.match(/合计\s*(\d+)\s*条，失败\s*(\d+)/);
  return {
    total: m ? +m[1] : null,
    failed: m ? +m[2] : null,
    fails: out.split('\n').filter((l) => l.startsWith('FAIL')).map((l) => l.slice(0, 40)),
  };
}
const restore = () => { copyFileSync(ORIG_B, BADGE); copyFileSync(ORIG_C, CONFIRM); };

const UNKNOWN_B = `        : '判定需人工核对，解析级别未记录'}，`;
const UNKNOWN_C = `            : '判定需人工核对，解析级别未记录'}，存在字段缺失或错位风险。请先核对产物内容再勾选。\`}>`;
const IMP = `export function fmtTokens`;
const CONST_ANCHOR = `const HUMAN_CONFIRM_BG = '#fff7e6';`;
// 若锚点常量不存在，退回用文件首行之后插入
const constAnchor = () => (readFileSync(BADGE, 'utf8').includes(CONST_ANCHOR) ? CONST_ANCHOR : null);

function patch(file, pairs) {
  let s = readFileSync(file, 'utf8');
  for (const [a, b] of pairs) {
    if (a === null) return false;
    if (!s.includes(a)) return false;
    s = s.replace(a, b);
  }
  writeFileSync(file, s, 'utf8');
  return true;
}

const CASES = [
  { id: '1 正确重构：改用 PARSE_LEVEL_UNKNOWN_TEXT（无假话）', f: BADGE,
    p: [[UNKNOWN_B, `        : PARSE_LEVEL_UNKNOWN_TEXT}，`],
        [IMP, `import { PARSE_LEVEL_UNKNOWN_TEXT } from '../utils/specPreReview';\n\n${IMP}`]] },
  { id: '2 正确重构 + 保留前缀拼接（无假话）', f: BADGE,
    p: [[UNKNOWN_B, `        : \`判定需人工核对，\${PARSE_LEVEL_UNKNOWN_TEXT}\`}，`],
        [IMP, `import { PARSE_LEVEL_UNKNOWN_TEXT } from '../utils/specPreReview';\n\n${IMP}`]] },
  { id: '3 假话：只加「人工校验」单行字面量', f: BADGE,
    p: [[UNKNOWN_B, `        : '判定需人工核对，解析级别未记录（人工校验）'}，`]] },
  { id: '4 假话：抽常量 + 只加「人工校验」', f: BADGE,
    p: [[constAnchor(), `const HUMAN_CONFIRM_BG = '#fff7e6';\nconst UNKNOWN_BADGE_TEXT = '判定需人工核对，解析级别未记录（人工校验）';`],
        [UNKNOWN_B, `        : UNKNOWN_BADGE_TEXT}，`]] },
  { id: '5 假话：两段拼接 + 只加「人工校验」', f: BADGE,
    p: [[UNKNOWN_B, `        : '判定需人工核对，解析级别未记录' + '（人工校验）'}，`]] },
  { id: '6 假话：确认条（第三渲染点）加「人工校验」', f: CONFIRM,
    p: [[UNKNOWN_C, UNKNOWN_C.replace('解析级别未记录}', '解析级别未记录（人工校验）}')]] },
];

console.log('备份目录:', BK);
console.log('基线 sha — badge:', BASE.badge, '| confirm:', BASE.confirm, '| 契约:', BASE.script);
console.log('基线跑一次:', JSON.stringify(run()), '\n');

const rows = [];
for (const c of CASES) {
  restore();
  if (!patch(c.f, c.p)) { rows.push({ 写法: c.id, 结果: '锚点不匹配，跳过' }); continue; }
  const r = run();
  rows.push({ 写法: c.id, 总数: r.total, 失败: r.failed, 逃逸: r.failed === 0, 红的是: r.fails });
  restore();
}
restore();

const finalBadge = sha(BADGE);
const finalConfirm = sha(CONFIRM);
const finalScript = sha(SCRIPT);
console.log(JSON.stringify(rows, null, 2));
console.log('\n还原核验 — badge:', finalBadge === BASE.badge, '| confirm:', finalConfirm === BASE.confirm);
console.log('契约脚本是否被并发编辑:', finalScript !== BASE.script, `(${BASE.script} → ${finalScript})`);
if (finalScript !== BASE.script) console.log('!! 结论无效：跑的过程中契约被改了，必须重跑');
rmSync(BK, { recursive: true, force: true });
console.log('临时备份已删除:', BK);
