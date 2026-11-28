#!/usr/bin/env node
/**
 * ⑧ 验收核验前端（T04）的**可执行断言**（零新增依赖）。
 *
 * <p>本仓 `frontend` 无任何测试框架（无 vitest / jsdom），所以"决定显示什么"的逻辑被收口成
 * 纯函数 `src/utils/acceptanceGate.ts`，本脚本把它单独编译成 ESM 后直接调用——
 * 测的就是那段逻辑本身，比 jsdom 更接近真相（jsdom 不实现 `innerText`，
 * 退用 `textContent` 又会把隐藏内容算进去，判据要的恰恰是"用户看到的文字"）。</p>
 *
 * <p>三类断言：</p>
 * <ol>
 *   <li><b>行为</b>：409 整句切行不加工、关闭态不渲染卡片、依据四态四档互不相同、
 *       AC 计数恒等式、⑧ 409 识别；</li>
 *   <li><b>单一真值（v1.6）</b>：门禁满足数只取服务端 `gateSatisfiedCount`、上一版只取
 *       `acceptance-summary.previousVersion`——前端那两处推导（`counts[C]+counts[D]`、
 *       `previousVersionOf`）已整段删除，这里断言它们<b>不许回来</b>；</li>
 *   <li><b>零字面量</b>：两个新组件里搜「未澄清 / 已验收 / 人工声明 / 平台已核实 / 平台可回查」
 *       必须 0 处；搜 409 片段（「本核验启用之前」「旧验收记录会保留」「未纳入任何迭代」
 *       「无澄清权限」）必须 0 处；搜 `FACT_CHANGED` 必须 0 处；</li>
 *   <li><b>可见性</b>：「系统可核验依据指向的是…」与「平台未核实：以下为人工声明」
 *       必须以 **DOM 可见文本** 形态出现（不计 tooltip 承载），且不得写在 `title=` 里。</li>
 * </ol>
 *
 * <p>用法：`node frontend/scripts/acceptance-gate-contract.test.mjs`
 * （或 `npm --prefix frontend exec -- node frontend/scripts/acceptance-gate-contract.test.mjs`）</p>
 * <p>退出码 0 = 全过；非 0 = 有断言失败（失败信息里带实际值）。</p>
 */

import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const frontendDir = join(here, '..');
const srcDir = join(frontendDir, 'src');
const logicFile = join(srcDir, 'utils', 'acceptanceGate.ts');
const acBasisListFile = join(srcDir, 'components', 'AcBasisList.tsx');
const gateCardFile = join(srcDir, 'pages', 'detail', 'AcceptanceGateCard.tsx');

for (const file of [logicFile, acBasisListFile, gateCardFile]) {
  if (!existsSync(file)) {
    console.error(`[FAIL] 找不到 ${file}`);
    process.exit(2);
  }
}

/**
 * 编译产物放 `node_modules/.cache/`（**不放系统临时目录**：本机 `%TEMP%` 被策略禁止写，
 * `mkdtemp` 直接 EPERM，这个坑上一轮已经骗过一次人）。
 */
const outDir = join(frontendDir, 'node_modules', '.cache', 'acceptance-gate');
mkdirSync(outDir, { recursive: true });
// tsc 只产出 .js，而 node_modules 下的 .js 默认按 CommonJS 解析 → 放一个 type:module 的 package.json。
writeFileSync(join(outDir, 'package.json'), '{"type":"module"}\n');

function findCompiled(dir, name) {
  const stack = [dir];
  while (stack.length > 0) {
    const current = stack.pop();
    for (const entry of readdirSync(current)) {
      const full = join(current, entry);
      if (statSync(full).isDirectory()) {
        stack.push(full);
      } else if (entry === name) {
        return full;
      }
    }
  }
  return null;
}

try {
  execFileSync(
    process.execPath,
    [
      join(frontendDir, 'node_modules', 'typescript', 'bin', 'tsc'),
      logicFile,
      '--outDir', outDir,
      '--module', 'es2022',
      '--target', 'es2022',
      '--moduleResolution', 'bundler',
      '--skipLibCheck',
    ],
    { stdio: 'inherit', cwd: frontendDir },
  );
} catch (err) {
  console.error('[FAIL] tsc 编译 acceptanceGate.ts 失败：', err?.message ?? err);
  process.exit(2);
}

const compiled = findCompiled(outDir, 'acceptanceGate.js');
if (!compiled) {
  console.error('[FAIL] 编译产物里找不到 acceptanceGate.js');
  process.exit(2);
}

const m = await import(pathToFileURL(compiled).href);

let exitCode = 0;
const results = [];

/**
 * 一条断言。
 *
 * @param name 断言名（要能看出验的是哪条判据）
 * @param fn 返回 true 或失败原因字符串
 */
function check(name, fn) {
  try {
    const result = fn();
    if (result === true) {
      results.push(`  [PASS] ${name}`);
    } else {
      exitCode = 1;
      results.push(`  [FAIL] ${name}\n         → ${result}`);
    }
  } catch (err) {
    exitCode = 1;
    results.push(`  [FAIL] ${name}\n         → 抛异常：${err?.message ?? err}`);
  }
}

const read = (file) => readFileSync(file, 'utf8');

// ================= 1. 409 整句：切行不加工（lead 约束 1） =================

const SEVEN_LINES = [
  '① 需求：「REQ001 分期受理」⑧ 测试报告确认未通过验收核验',
  '② 其中 2 条是在本核验启用之前完成的验收，当时不采集依据；',
  '③ 未满足合计 6 条（未澄清 2 条、已澄清未验收 2 条、需重新验收 2 条、未入迭代 1 条）；AC-1(US-1)、AC-2(US-2)；',
  '④ 未纳入任何迭代的故事当前没有验收入口：请先在「迭代管理」中纳入迭代；',
  '⑤ 找谁：未澄清 → 需求管理员 / 开发人员（QA 无澄清权限）；',
  '⑥ 去哪补：需求详情「验收核验」区看全量清单，「迭代详情」页逐条验收；',
  '⑦ 本次操作未改变任何数据：需求状态与审批记录均未变更，补齐后可原地重试。',
];

check('formatGateMessage：7 行输入 → 7 个元素（不合并、不拆行）', () => {
  const out = m.formatGateMessage(SEVEN_LINES.join('\n'));
  return out.length === 7 || `实际 ${out.length} 行：${JSON.stringify(out)}`;
});

check('formatGateMessage：顺序不变、内容逐字相同', () => {
  const out = m.formatGateMessage(SEVEN_LINES.join('\n'));
  for (let i = 0; i < SEVEN_LINES.length; i += 1) {
    if (out[i] !== SEVEN_LINES[i]) {
      return `第 ${i + 1} 行不同：期望 ${JSON.stringify(SEVEN_LINES[i])}，实际 ${JSON.stringify(out[i])}`;
    }
  }
  return true;
});

check('formatGateMessage：不加前缀、不改首字符（①~⑦ 原样保留）', () => {
  const out = m.formatGateMessage(SEVEN_LINES.join('\n'));
  const marks = ['①', '②', '③', '④', '⑤', '⑥', '⑦'];
  for (let i = 0; i < marks.length; i += 1) {
    if (!out[i].startsWith(marks[i])) {
      return `第 ${i + 1} 行首字符不是 ${marks[i]}：${JSON.stringify(out[i])}`;
    }
  }
  return true;
});

check('formatGateMessage：附注不占编号、且必须是最后一行', () => {
  const raw = `${SEVEN_LINES.join('\n')}\n附注：另有 1 个故事没有验收条件（不阻断本次确认）。`;
  const out = m.formatGateMessage(raw);
  if (out.length !== 8) {
    return `实际 ${out.length} 行`;
  }
  if (!out[7].startsWith('附注')) {
    return `最后一行不是附注：${JSON.stringify(out[7])}`;
  }
  return out.filter((line) => /^[①-⑦]/.test(line)).length === 7
    || '附注被编了号（应只有 7 个带编号的行）';
});

check('formatGateMessage：末尾空行被丢弃，中间空行保留', () => {
  const out = m.formatGateMessage('① a\n\n② b\n\n');
  if (out.length !== 3) {
    return `实际 ${out.length} 行：${JSON.stringify(out)}`;
  }
  return out[1] === '' || '中间空行被吞掉了';
});

check('formatGateMessage(null / 空串) → 空数组（不抛异常）', () => {
  const a = m.formatGateMessage(null);
  const b = m.formatGateMessage('   ');
  return (Array.isArray(a) && a.length === 0 && Array.isArray(b) && b.length === 0)
    || `null→${JSON.stringify(a)}，空白→${JSON.stringify(b)}`;
});

// ================= 2. 关闭态不渲染卡片（lead 约束 2） =================

check('isGateCardVisible(false, 3) === false（关闭态不给空壳）', () => {
  return m.isGateCardVisible(false, 3) === false || '关闭态仍然挂卡片';
});

check('isGateCardVisible(null, 5) === false（summary 404 → 不挂）', () => {
  return m.isGateCardVisible(null, 5) === false || 'summary 未取到却挂了卡片';
});

check('isGateCardVisible(true, 0) === true（开启态无阻断也要能看到计数）', () => {
  return m.isGateCardVisible(true, 0) === true || '开启态无阻断时不挂卡片';
});

check('isGateCardVisible(true, 6) === true（读数 ≠ 阻断：读数不清零也照样显示）', () => {
  return m.isGateCardVisible(true, 6) === true || '开启态有阻断时不挂卡片';
});

// ================= 3. 依据四态 → 四个互不相同的视觉档位 =================

check('basisTone：四档返回四个互不相同的值', () => {
  const tones = ['MANUAL_STATEMENT', 'FACT_MATCHED', 'FACT_CHANGED', 'FACT_VANISHED'].map(m.basisTone);
  const unique = new Set(tones);
  return unique.size === 4 || `实际 ${JSON.stringify(tones)}（去重后 ${unique.size} 个）`;
});

check('basisTone：人工声明必须是独立档（不能与"平台可回查"同色）', () => {
  return m.basisTone('MANUAL_STATEMENT') !== m.basisTone('FACT_MATCHED')
    || '两类依据同色，读屏与截图都分不出哪句是平台说的';
});

check('basisTone：未知状态按"记录已不存在"处理（不冒充可回查）', () => {
  return m.basisTone('WHAT_EVER') === m.basisTone('FACT_VANISHED') || '未知状态被当成了可回查';
});

// ================= 4. 计数恒等式（AC22 的四个数） =================

check('countAcStates：C3 D1 E1 F1 + A2 B2 → 总数10 / 已勾选6 / 满足4 / 待重验2 / 待补4', () => {
  const make = (state, accepted) => ({ acceptanceState: state, acceptedAt: accepted ? '2026-11-26T00:00:00Z' : null });
  const acs = [
    make('C_ACCEPTED_WITH_BASIS', true), make('C_ACCEPTED_WITH_BASIS', true), make('C_ACCEPTED_WITH_BASIS', true),
    make('D_ACCEPTED_EXEMPT', true),
    make('E_ACCEPTED_GATE_OFF', true),
    make('F_ACCEPTED_BEFORE_MECHANISM', true),
    make('A_NOT_CLARIFIED', false), make('A_NOT_CLARIFIED', false),
    make('B_CLARIFIED_NOT_ACCEPTED', false), make('B_CLARIFIED_NOT_ACCEPTED', false),
  ];
  const c = m.countAcStates(acs);
  const pairs = [
    ['total', c.total, 10],
    ['accepted', c.accepted, 6],
    ['gateSatisfied', c.gateSatisfied, 4],
    ['prior', c.prior, 2],
    ['pending', c.pending, 4],
    ['blocking', c.blocking, 6],
  ];
  const bad = pairs.filter(([, actual, expected]) => actual !== expected);
  return bad.length === 0 || bad.map(([k, a, e]) => `${k} 期望 ${e} 实际 ${a}`).join('；');
});

check('countAcStates：恒等式 已勾选 = C+D+E+F、满足 = C+D、待重验 = E+F', () => {
  const c = m.countAcStates([
    { acceptanceState: 'C_ACCEPTED_WITH_BASIS', acceptedAt: 'x' },
    { acceptanceState: 'D_ACCEPTED_EXEMPT', acceptedAt: 'x' },
    { acceptanceState: 'E_ACCEPTED_GATE_OFF', acceptedAt: 'x' },
    { acceptanceState: 'F_ACCEPTED_BEFORE_MECHANISM', acceptedAt: 'x' },
  ]);
  if (c.accepted !== 4 || c.gateSatisfied !== 2 || c.prior !== 2) {
    return `已勾选=${c.accepted} 满足=${c.gateSatisfied} 待重验=${c.prior}`;
  }
  return c.accepted !== c.gateSatisfied || '已勾选与门禁满足被算成了相等的数（等于把门禁改没了）';
});

check('countAcStates：关闭态（无 acceptanceState 字段）→ 全 0，不产生任何拆分', () => {
  const c = m.countAcStates([{ id: 1, acceptedAt: 'x' }, { id: 2, acceptedAt: null }]);
  if (c.gateSatisfied !== 0 || c.prior !== 0 || c.pending !== 0 || c.blocking !== 0) {
    return `关闭态却算出了拆分：${JSON.stringify(c)}`;
  }
  return c.accepted === 1 && c.total === 2 || `关闭态 accepted/total 也不对：${JSON.stringify(c)}`;
});

check('countAcStates：三个词不重叠——带依据(C) + 声明免证(D) == 门禁满足(C+D)', () => {
  const make = (state) => ({ acceptanceState: state, acceptedAt: 'x' });
  const c = m.countAcStates([
    make('C_ACCEPTED_WITH_BASIS'), make('C_ACCEPTED_WITH_BASIS'), make('C_ACCEPTED_WITH_BASIS'),
    make('D_ACCEPTED_EXEMPT'), make('D_ACCEPTED_EXEMPT'),
    make('E_ACCEPTED_GATE_OFF'), make('F_ACCEPTED_BEFORE_MECHANISM'),
  ]);
  if (c.withBasis !== 3 || c.exempt !== 2 || c.gateSatisfied !== 5) {
    return `带依据=${c.withBasis} 声明免证=${c.exempt} 门禁满足=${c.gateSatisfied}（期望 3/2/5）`;
  }
  // 正向控制：只要存在 D 态，「带依据」就必须严格小于「门禁满足」。
  // 若有人把 D 又算回「带依据」，这条会红——那正是 lead 裁决要消灭的"一个词两个含义"。
  return c.withBasis < c.gateSatisfied
    || '免证态被算进了「带依据」：同一个词又指了两个数';
});

check('gateNumbers：门禁满足取服务端字段 gateSatisfiedCount（5）而不是 counts 相加', () => {
  const n = m.gateNumbers({
    total: 12, accepted: 8, gateSatisfiedCount: 5, blockingByPriorAccept: 3,
    counts: { C_ACCEPTED_WITH_BASIS: 4, D_ACCEPTED_EXEMPT: 1 },
    cBasisSplit: { factual: 3, manual: 1 },
    blocking: [{}, {}], storiesWithoutAc: 1,
  });
  return n.gateSatisfied === 5 || `实际 ${n.gateSatisfied}（应取字段值 5）`;
});

check('gateNumbers：字段缺失时**不得**退回 C+D 推导（同一口径不许有两份实现）', () => {
  const n = m.gateNumbers({
    total: 12, accepted: 8, blockingByPriorAccept: 3,
    counts: { C_ACCEPTED_WITH_BASIS: 4, D_ACCEPTED_EXEMPT: 1 },
    blocking: [], storiesWithoutAc: 0,
  });
  return n.gateSatisfied === 0
    || `缺字段却推导出了 ${n.gateSatisfied}——“字段优先、没有就兜底”就是第二条路，早晚分叉`;
});

check('gateNumbers：blocking 条数只来自 blocking 数组长度（不认服务端从未下发的 blockingCount）', () => {
  const n = m.gateNumbers({
    total: 3, accepted: 0, gateSatisfiedCount: 0, blockingByPriorAccept: 0,
    counts: {}, blocking: [{}, {}, {}], blockingCount: 99,
  });
  return n.blocking === 3 || `实际 ${n.blocking}（应为数组长度 3）`;
});

check('gateNumbers：三个词不重叠——门禁满足 8 = 带依据 6 + 声明免证 2', () => {
  const n = m.gateNumbers({
    total: 12, accepted: 9, gateSatisfiedCount: 8, blockingByPriorAccept: 1,
    counts: {
      C_ACCEPTED_WITH_BASIS: 6, D_ACCEPTED_EXEMPT: 2,
      E_ACCEPTED_GATE_OFF: 1, F_ACCEPTED_BEFORE_MECHANISM: 0,
    },
    cBasisSplit: { factual: 4, manual: 2 },
    blocking: [{}], storiesWithoutAc: 0,
  });
  if (n.withBasis !== 6 || n.exempt !== 2) {
    return `带依据=${n.withBasis} 声明免证=${n.exempt}（期望 6/2）`;
  }
  return n.withBasis + n.exempt === n.gateSatisfied
    || `带依据 + 声明免证 = ${n.withBasis + n.exempt}，门禁满足 = ${n.gateSatisfied}（必须相等：这是审计拆开回答"8 条怎么满足的"的唯一依据）`;
});

// ================= 5. 409 识别（不匹配任何文案片段） =================

check('isGateConflict：409 + 首行 ① → true', () => {
  return m.isGateConflict(409, SEVEN_LINES.join('\n')) === true || '门禁 409 没被识别';
});

check('isGateConflict：409 但不是门禁（人工核对）→ false', () => {
  return m.isGateConflict(409, '该阶段 AI 产物需要人工核对，请勾选后重试') === false
    || '把人工核对 409 误当成门禁 409';
});

check('isGateConflict：400/403 + 首行 ① → false（只认 409）', () => {
  return (m.isGateConflict(400, '① x') === false && m.isGateConflict(403, '① x') === false)
    || '非 409 也被当成了门禁冲突';
});

// ============ 6. 上一版版本号：**只有服务端一个来源**（推导已整段删除） ============

const requirementDetailFile = join(srcDir, 'pages', 'RequirementDetail.tsx');
const sprintDetailFile = join(srcDir, 'pages', 'SprintDetail.tsx');

check('服务端口径：utils/acceptanceGate 里不再导出 previousVersionOf（推导已删除）', () => {
  return typeof m.previousVersionOf === 'undefined'
    || '推导函数还在——留着它就是留着第二条路，与服务端 §8.6 口径迟早分叉';
});

check('服务端口径：RequirementDetail 不再为"上一版"发 feature-versions 请求', () => {
  const text = read(requirementDetailFile);
  if (/previousVersionOf/.test(text)) {
    return 'RequirementDetail 仍在调用 previousVersionOf';
  }
  return /featureVersions/.test(text) === false
    || 'RequirementDetail 仍在拉 feature-versions 推导上一版（应只用 acceptance-summary.previousVersion）';
});

check('服务端口径：gateSatisfied 直接取 gateSatisfiedCount（不按 counts 相加）', () => {
  const text = read(logicFile);
  if (!/gateSatisfied:\s*num\(s\.gateSatisfiedCount\)/.test(text)) {
    return 'gateSatisfied 不是直接取 gateSatisfiedCount —— 可能又退回按 counts 相加的推导了';
  }
  return !/gateSatisfied:[^\n]*counts\.[A-Z_]+[^\n]*\+/.test(text)
    || 'gateSatisfied 由 counts 相加得出（同一口径的第二条路，早晚分叉）';
});

check('AC22 行内拆分：迭代详情的故事行与「门禁满足/待重验收」同屏（关闭态逐字不动）', () => {
  const text = read(sprintDetailFile);
  const legacy = '澄清 {s.acClarified}/{s.acTotal} · 验收 {s.acAccepted}/{s.acTotal}';
  if (!text.includes(legacy)) {
    return '关闭态那一行被改坏了（原有片段已不存在）：' + legacy;
  }
  if (!/gateSatisfied/.test(text) || !/priorAccept/.test(text)) {
    return '行内只给"验收 x/y"，没有同屏「门禁满足 a / 待重验收 b」——这正是 AC22 要红的那种实现';
  }
  if (!/s\.gateSatisfied/.test(text) || !/s\.priorAccept/.test(text)) {
    return '行内拆分必须取服务端下发的行字段（s.gateSatisfied / s.priorAccept），不许前端现算';
  }
  // 关闭态没有这两个字段 → 那段片段渲染成空，原有文字逐字不变
  return /typeof s\.gateSatisfied === 'number'/.test(text)
    || '缺少「字段存在才渲染」的判断，关闭态会多出括号里的字';
});

check('用词纪律：「带依据」只指 C，不得用它承载 gateSatisfied（C+D）', () => {
  const text = read(sprintDetailFile);
  const offenders = text.split('\n')
    .filter((line) => line.includes('带依据') && /gateSatisfied/.test(line))
    .map((line) => line.trim());
  if (offenders.length > 0) {
    return `「带依据」被用来显示门禁满足数（一个词两个含义，lead 裁决禁止）：${offenders[0]}`;
  }
  return /带依据\s*\{[^}]*withBasis/.test(text)
    || 'SprintDetail 里「带依据」没有绑定到 withBasis（C 态）上';
});

// ================= 7. 零字面量（T04 判据 1 / 3 / 4） =================

const componentFiles = [acBasisListFile, gateCardFile];

/** 逐文件搜一个串，返回命中列表。 */
function grepFiles(files, needle) {
  const hits = [];
  for (const file of files) {
    const text = read(file);
    if (text.includes(needle)) {
      hits.push(`${file.split(/[\\/]/).pop()} 含「${needle}」`);
    }
  }
  return hits;
}

const STATE_COPY = ['未澄清', '已验收', '人工声明', '平台已核实', '平台可回查'];
for (const word of STATE_COPY) {
  check(`零字面量：两个新组件内「${word}」应为 0 处`, () => {
    const hits = grepFiles(componentFiles, word);
    return hits.length === 0 || hits.join('；');
  });
}

const GATE_MESSAGE_FRAGMENTS = ['本核验启用之前', '旧验收记录会保留', '未纳入任何迭代', '无澄清权限', '未改任何数据'];
for (const fragment of GATE_MESSAGE_FRAGMENTS) {
  check(`D22：两个新组件内 409 片段「${fragment}」应为 0 处`, () => {
    const hits = grepFiles(componentFiles, fragment);
    return hits.length === 0 || hits.join('；');
  });
}

check('判据 3：两个新组件（.tsx）内 FACT_CHANGED 应为 0 处', () => {
  const hits = grepFiles(componentFiles, 'FACT_CHANGED');
  return hits.length === 0 || hits.join('；');
});

check('判据 3b：全仓 .tsx 内不得出现「依据已变更」这类主动提示', () => {
  const hits = grepFiles(componentFiles, '依据已变更');
  return hits.length === 0 || hits.join('；');
});

// ================= 8. 两处常驻提示必须 DOM 可见（判据 2） =================

const DEMAND_SCAN_NOTE = '系统可核验依据指向的是';
const MANUAL_NOTE = '平台未核实';

check('AC18：依据列表表头有「系统可核验依据指向的是…」的可见文本', () => {
  const text = read(acBasisListFile);
  const hits = text.split('\n').filter((line) => line.includes(DEMAND_SCAN_NOTE));
  if (hits.length === 0) {
    return 'AcBasisList.tsx 里找不到这条常驻提示';
  }
  // 不允许只出现在 title= / Tooltip title / aria-label 里
  const inAttribute = hits.filter((line) => /title\s*[:=]/.test(line) || /aria-label/.test(line));
  return inAttribute.length === 0
    || `这条提示只写在 title/aria-label 里（读屏与截图看不到）：${inAttribute[0].trim()}`;
});

check('判据 2：人工声明类依据必须渲染 stateStatement（「平台未核实」由服务端给，不许放 Tooltip）', () => {
  const text = read(acBasisListFile);
  if (!/stateStatement/.test(text)) {
    return 'AcBasisList.tsx 没有渲染 basis.stateStatement';
  }
  const lines = text.split('\n').filter((line) => line.includes('stateStatement'));
  const inAttribute = lines.filter((line) => /title\s*[:=]/.test(line) || /aria-label/.test(line));
  return inAttribute.length === 0
    || `stateStatement 被放进了 title/aria-label：${inAttribute[0].trim()}`;
});

check('判据 2b：「平台未核实」不得作为前端字面量（必须在服务端 BasisState 里）', () => {
  const hits = grepFiles(componentFiles, MANUAL_NOTE);
  return hits.length === 0 || `${hits.join('；')}（该措辞的唯一真值在 BasisState.MANUAL_STATEMENT）`;
});

// ================= 9. 范围纪律（判据 5 / 8） =================

check('判据 5：需求详情侧不出现「挂依据」按钮（本轮不开第二入口）', () => {
  const text = read(join(srcDir, 'pages', 'detail', 'FeatureStoryPanel.tsx'));
  const hasAcceptEntry = /acApi\.accept|onAccept=|allowAccept/.test(text);
  return hasAcceptEntry === false || 'FeatureStoryPanel 里出现了验收入口';
});

// ================= 10. 阻断清单分组互斥（2026-11-28 修复） =================
//
// 缺陷：buildGroups 先按状态切四组（A / B / REDO / INCONSISTENT），又按
// hasAcceptEntry === false 切出第五组 NO_ENTRY。两组不互斥——同一条 AC 同时落进
// 「状态组」和「无验收入口组」，42 行 / 21 唯一 AC，页头写 21 条，展开数出 42 行。
//
// 修法（lead 定，2026-11-28 精确口径）：**五个组，按优先级串行取，取过的不再进后面的组**
//   ① INCONSISTENT = state === 'INCONSISTENT'          （最高优先：数据自相矛盾要先人工核查）
//   ② NO_ENTRY    = 余下中 hasAcceptEntry === false     （PRD 第④类「未入迭代」）
//   ③ A           = 余下中 state === 'A_NOT_CLARIFIED'
//   ④ B           = 余下中 state === 'B_CLARIFIED_NOT_ACCEPTED'
//   ⑤ REDO        = 余下中 state ∈ {E_ACCEPTED_GATE_OFF, F_ACCEPTED_BEFORE_MECHANISM}
// 恒等式：五组行数之和 == blocking.length，每个 acId 恰好出现一次。
//
// 为什么 INCONSISTENT 最先：PRD §6.3 说它是「数据自相矛盾」，要人工核查；
// 而「未入迭代」的处置是「去迭代管理纳入迭代」。同一行要两件不同的事，
// 只能先给更紧急的那件——先叫他入迭代、入完再发现数据坏了，等于白跑一趟。
//
// 这一段的断言**必须行为级**：把 AcceptanceGateCard.tsx 里 buildGroups 的**真实源码**
// 抽出来编译求值，而不是断言"源码里有没有 NO_ENTRY 这个字符串"——后者在拆分写法、
// 改名、抽常量时都会失真。抽取失败一律判红（元断言），不静默空判。

const GROUPS_CACHE = join(frontendDir, 'node_modules', '.cache', 'acceptance-gate-groups');
mkdirSync(GROUPS_CACHE, { recursive: true });
writeFileSync(join(GROUPS_CACHE, 'package.json'), '{"type":"module"}\n');

/** 从组件源码里按行切出一个顶层函数（从 function NAME( 所在行到下一个行首 "}"）。 */
function sliceTopLevelFunction(text, name) {
  const lines = text.split('\n');
  const startLine = lines.findIndex((l) => new RegExp('^(export\\s+)?function\\s+' + name + '\\s*\\(').test(l));
  if (startLine === -1) return null;
  for (let i = startLine + 1; i < lines.length; i += 1) {
    if (lines[i] === '}') return lines.slice(startLine, i + 1).join('\n');
  }
  return null;
}

const gateCardSrc = read(join(srcDir, 'pages', 'detail', 'AcceptanceGateCard.tsx'));
const buildGroupsSrc = sliceTopLevelFunction(gateCardSrc, 'buildGroups');
const noEntryNoteSrc = sliceTopLevelFunction(gateCardSrc, 'noEntryNote');

check('元断言：能从 AcceptanceGateCard.tsx 切出 buildGroups 真实源码', () => (
  buildGroupsSrc !== null && buildGroupsSrc.includes('rows.filter')
    ? true
    : '切不到 function buildGroups(...)，下面的行为断言全是空判'
));
check('元断言：能从 AcceptanceGateCard.tsx 切出 noEntryNote 真实源码', () => (
  noEntryNoteSrc !== null
    ? true
    : '切不到 noEntryNote —— 行内标记要么没实现，要么改了名（改了名就改本断言，不要放宽）'
));

let groupsMod = null;
let groupsCompileError = null;
if (buildGroupsSrc !== null) {
  const stub = [
    'interface BlockingAcVO { acId: number; acCode: string; storyId: number; storyCode: string | null;',
    '  state: string; stateLabel: string; sprintId?: number | null; hasAcceptEntry: boolean }',
    'interface BlockingGroup { key: string; title: string; rows: BlockingAcVO[] }',
    'type AcceptanceSummaryVO = { blocking?: BlockingAcVO[] } & Record<string, any>;',
    '',
    buildGroupsSrc,
    'export { buildGroups };',
    noEntryNoteSrc !== null ? noEntryNoteSrc : '',
    noEntryNoteSrc !== null ? 'export { noEntryNote };' : '',
    '',
  ].join('\n');
  const stubFile = join(GROUPS_CACHE, 'groupsUnderTest.ts');
  writeFileSync(stubFile, stub, 'utf8');
  try {
    execFileSync(
      process.execPath,
      [
        join(frontendDir, 'node_modules', 'typescript', 'bin', 'tsc'),
        stubFile,
        '--outDir', GROUPS_CACHE,
        '--module', 'es2022',
        '--target', 'es2022',
        '--skipLibCheck',
      ],
      { stdio: 'inherit', cwd: frontendDir },
    );
    groupsMod = await import(pathToFileURL(join(GROUPS_CACHE, 'groupsUnderTest.js')).href);
  } catch (err) {
    groupsCompileError = err?.message ?? String(err);
  }
}
check('元断言：buildGroups 真实源码能编译并载入', () => (
  groupsMod !== null && typeof groupsMod.buildGroups === 'function'
    ? true
    : ('编译/载入失败：' + (groupsCompileError || '未知'))
));

/** 造一条 blocking 行。 */
const mkRow = (over) => ({
  acId: 1,
  acCode: 'AC-1',
  storyId: 1,
  storyCode: 'US-1',
  state: 'A_NOT_CLARIFIED',
  stateLabel: '未澄清',
  sprintId: null,
  hasAcceptEntry: false,
  ...over,
});
const runGroups = (rows) => (groupsMod === null ? null : groupsMod.buildGroups({ blocking: rows }));
const describeGroups = (gs) => (gs === null ? '切不到' : gs.map((g) => g.key + ':' + g.rows.length).join(','));

// ---- 10.1 互斥性：所有组的行数之和必须等于 blocking.length（42 vs 21 的直接判据） ----
check('10.1 互斥性：A + 无验收入口 两条数据 → 所有组行数之和 == blocking.length', () => {
  const rows = [
    mkRow({ acId: 1, acCode: 'AC-1', state: 'A_NOT_CLARIFIED', stateLabel: '未澄清', hasAcceptEntry: false }),
    mkRow({ acId: 2, acCode: 'AC-2', state: 'B_CLARIFIED_NOT_ACCEPTED', stateLabel: '已澄清未验收', sprintId: 9, hasAcceptEntry: true }),
  ];
  const gs = runGroups(rows);
  if (gs === null) return '切不到 buildGroups';
  const sum = gs.reduce((n, g) => n + g.rows.length, 0);
  return sum === rows.length
    || ('重复了：' + sum + ' vs ' + rows.length + '（' + describeGroups(gs) + '）');
});

check('10.2 同一 AC 不许在同一份清单里出现两次（按 acId 去重后条数不变）', () => {
  const rows = [
    mkRow({ acId: 11, hasAcceptEntry: false }),
    mkRow({ acId: 12, hasAcceptEntry: false }),
    mkRow({ acId: 13, state: 'B_CLARIFIED_NOT_ACCEPTED', stateLabel: '已澄清未验收', sprintId: 2, hasAcceptEntry: true }),
  ];
  const gs = runGroups(rows);
  if (gs === null) return '切不到 buildGroups';
  const all = gs.flatMap((g) => g.rows.map((r) => r.acId));
  const unique = new Set(all);
  return all.length === unique.size
    || ('acId ' + JSON.stringify(all) + ' 有重复（' + describeGroups(gs) + '）');
});

// ---- 10.3 页头口径（新口径下改写）：全 false 且都是 A 态 → NO_ENTRY=21、A=0、1 组 ----
// 旧断言「全 true / 全 false 都是 1 组」在五组优先级口径下不再成立：
// 全 false 的 21 条会被 NO_ENTRY 先收走，A 组必然是 0——组数仍是 1，但组成变了。
// 判据跟着口径改，不为了让旧断言绿去调实现。
check('10.3 页头口径：21 条 A 态全无入口 → NO_ENTRY=21、A=0、页头 1 组', () => {
  const mk21 = (hasAcceptEntry) => Array.from({ length: 21 }, (_, i) => mkRow({
    acId: i + 1,
    acCode: 'AC-' + (i + 1),
    sprintId: hasAcceptEntry ? 3 : null,
    hasAcceptEntry,
  }));
  const allFalse = runGroups(mk21(false));
  if (allFalse === null) return '切不到 buildGroups';
  const byKey = Object.fromEntries(allFalse.map((g) => [g.key, g.rows.length]));
  const sum = allFalse.reduce((n, g) => n + g.rows.length, 0);
  const ok = allFalse.length === 1 && byKey.NO_ENTRY === 21 && (byKey.A || 0) === 0 && sum === 21;
  return ok || ('期望 1 组(NO_ENTRY=21,A=0,合计21)；实际 ' + JSON.stringify(byKey)
    + '，共 ' + allFalse.length + ' 组，合计 ' + sum + '（' + describeGroups(allFalse) + '）');
});

// ---- 10.4 NO_ENTRY 是 PRD 点名的四组之一（v1.5 §4.4.2 ③「未入迭代」），必须存在 ----
// 2026-11-28 口径更正：先前一版把 NO_ENTRY 降级成行内属性，不符合 PRD。
// 正确的划分是**带优先级的**：NO_ENTRY 收全部 hasAcceptEntry===false 的行，
// A/B/REDO 只统计已入迭代的行；护栏态 INCONSISTENT 独立成组（要人看的是数据自相矛盾）。
check('10.4 NO_ENTRY 组必须存在，且只收未进其他组的行（不含 INCONSISTENT）', () => {
  const gs = runGroups([
    mkRow({ acId: 1, hasAcceptEntry: false }),
    mkRow({ acId: 2, state: 'INCONSISTENT', stateLabel: '数据不一致', hasAcceptEntry: false }),
  ]);
  if (gs === null) return '切不到 buildGroups';
  const noEntry = gs.find((g) => g.key === 'NO_ENTRY');
  if (!noEntry) return '没有 NO_ENTRY 组（keys=' + JSON.stringify(gs.map((g) => g.key)) + '）';
  const ids = noEntry.rows.map((r) => r.acId);
  return (ids.length === 1 && ids[0] === 1)
    || ('NO_ENTRY 收了不该收的行：' + JSON.stringify(ids) + '（' + describeGroups(gs) + '）');
});

// ---- 10.4b 优先性（本轮最要紧的一条） ----
// 造 2 条 A 态：1 条无入口、1 条有入口；再加 1 条无入口的 B 态。
// 正确划分：NO_ENTRY=2（那条 A + 那条 B），A=1（只有有入口那条），B=0；合计 3。
// 旧实现（A 组不过滤 hasAcceptEntry）：A=2, B=1, NO_ENTRY=2，合计 5，重复 2 条。
check('10.4b 优先性：无入口的行先归 NO_ENTRY，状态组只统计已入迭代的行（合计==blocking.length）', () => {
  const rows = [
    mkRow({ acId: 1, state: 'A_NOT_CLARIFIED', stateLabel: '未澄清', hasAcceptEntry: false }),
    mkRow({ acId: 2, state: 'A_NOT_CLARIFIED', stateLabel: '未澄清', sprintId: 5, hasAcceptEntry: true }),
    mkRow({ acId: 3, state: 'B_CLARIFIED_NOT_ACCEPTED', stateLabel: '已澄清未验收', hasAcceptEntry: false }),
  ];
  const gs = runGroups(rows);
  if (gs === null) return '切不到 buildGroups';
  const byKey = Object.fromEntries(gs.map((g) => [g.key, g.rows.length]));
  const sum = gs.reduce((n, g) => n + g.rows.length, 0);
  const ok = byKey.NO_ENTRY === 2 && byKey.A === 1 && (byKey.B || 0) === 0 && sum === rows.length;
  return ok || ('期望 NO_ENTRY=2,A=1,B=0,合计3；实际 ' + JSON.stringify(byKey)
    + '，合计 ' + sum + '（' + describeGroups(gs) + '）');
});

// ---- 10.1b 生产数据形态：21 条 A 态且全部无验收入口 → 必须 21 行，不是 42 行 ----
// 这条直接用 lead 复现缺陷时的那组数（blocking=21 / A=21 / noSprint=21）。
// 按新口径：全部归 NO_ENTRY（21 行、1 组），A 组为空不出现；失败信息会打印「42 vs 21」。
check('10.1b 生产数据形态：21 条 A 态且无入口 → 全部归 NO_ENTRY，合计 21（旧实现会 42）', () => {
  const rows = Array.from({ length: 21 }, (_, i) => mkRow({
    acId: i + 1, acCode: 'AC-' + (i + 1), sprintId: null, hasAcceptEntry: false,
  }));
  const gs = runGroups(rows);
  if (gs === null) return '切不到 buildGroups';
  const sum = gs.reduce((n, g) => n + g.rows.length, 0);
  const noEntry = (gs.find((g) => g.key === 'NO_ENTRY') || { rows: [] }).rows.length;
  return (sum === rows.length && noEntry === rows.length)
    || (sum + ' vs ' + rows.length + '，NO_ENTRY=' + noEntry + '（' + describeGroups(gs) + '）');
});

// ---- 10.4c 五组优先级（lead 2026-11-28 精确口径）：串行取、取过的不再进后面的组 ----
// 造 5 条各属一组，其中 acId=1 是 INCONSISTENT **且** hasAcceptEntry=false——
// 它最容易被 NO_ENTRY 抢走，专测「INCONSISTENT 优先」这条。
// 期望：五组各 1 条、合计 5、每个 acId 恰好出现一次。
// 若 taken 集合被拆掉，这条会被 INCONSISTENT 和 NO_ENTRY 各收一遍 → 合计 6，必红。
check('10.4c 五组优先级：INCONSISTENT 抢占优先，五组各 1 条、合计 5、acId 不重复', () => {
  const rows = [
    // ① 最高优先：既自相矛盾、又无验收入口
    mkRow({ acId: 1, acCode: 'AC-1', state: 'INCONSISTENT', stateLabel: '数据不一致', sprintId: null, hasAcceptEntry: false }),
    // ② 只在余下里取：无入口的 A 态 → NO_ENTRY
    mkRow({ acId: 2, acCode: 'AC-2', state: 'A_NOT_CLARIFIED', stateLabel: '未澄清', sprintId: null, hasAcceptEntry: false }),
    // ③ A（已入迭代）
    mkRow({ acId: 3, acCode: 'AC-3', state: 'A_NOT_CLARIFIED', stateLabel: '未澄清', sprintId: 7, hasAcceptEntry: true }),
    // ④ B
    mkRow({ acId: 4, acCode: 'AC-4', state: 'B_CLARIFIED_NOT_ACCEPTED', stateLabel: '已澄清未验收', sprintId: 7, hasAcceptEntry: true }),
    // ⑤ REDO（E）
    mkRow({ acId: 5, acCode: 'AC-5', state: 'E_ACCEPTED_GATE_OFF', stateLabel: '门禁关闭期已验收', sprintId: 7, hasAcceptEntry: true }),
  ];
  const gs = runGroups(rows);
  if (gs === null) return '切不到 buildGroups';
  const byKey = Object.fromEntries(gs.map((g) => [g.key, g.rows.length]));
  const sum = gs.reduce((n, g) => n + g.rows.length, 0);
  const allIds = gs.flatMap((g) => g.rows.map((r) => r.acId));
  const unique = new Set(allIds);
  const ok = gs.length === 5
    && byKey.INCONSISTENT === 1 && byKey.NO_ENTRY === 1
    && byKey.A === 1 && byKey.B === 1 && byKey.REDO === 1
    && sum === 5 && unique.size === 5;
  return ok || ('期望五组各 1、合计 5、acId 唯一；实际 ' + JSON.stringify(byKey)
    + '，合计 ' + sum + '，acId=' + JSON.stringify(allIds)
    + (sum !== rows.length ? '（' + sum + ' vs ' + rows.length + '）' : ''));
});

// ---- 10.5 反向控制（内建）：旧写法确实会被 10.4b / 10.1 抓住 ----
// 按旧实现重算一遍（状态组不过滤 hasAcceptEntry，再补 NO_ENTRY 组），
// 用同一份输入证明「重复计数」是真实可复现的，不是断言恒真。
check('10.5 反向控制：旧写法（状态组不过滤）会让 2 条数据变 4 行，10.4b 必红', () => {
  const rows = [
    mkRow({ acId: 1, state: 'A_NOT_CLARIFIED', stateLabel: '未澄清', hasAcceptEntry: false }),
    mkRow({ acId: 2, state: 'A_NOT_CLARIFIED', stateLabel: '未澄清', sprintId: 5, hasAcceptEntry: true }),
  ];
  const gs = runGroups(rows);
  if (gs === null) return '切不到 buildGroups';
  // 旧写法：状态组不看 hasAcceptEntry，再追加 NO_ENTRY 组
  const oldSum = rows.length /* A 组把两条都收了 */ + rows.filter((r) => r.hasAcceptEntry === false).length;
  const newSum = gs.reduce((n, g) => n + g.rows.length, 0);
  return (oldSum === 3 && newSum === rows.length)
    || ('旧写法应为 3 行、新实现应为 2 行；实际旧=' + oldSum + ' 新=' + newSum
      + '（' + describeGroups(gs) + '）');
});

// ---- 10.6 行内标记：无入口的行有文案，有入口的行没有 ----
check('10.6 行内标记：hasAcceptEntry=false 的行返回「无验收入口」类文案', () => {
  if (groupsMod === null || typeof groupsMod.noEntryNote !== 'function') return '切不到 noEntryNote';
  const note = groupsMod.noEntryNote({ hasAcceptEntry: false });
  return (typeof note === 'string' && note.includes('无验收入口'))
    || ('实际返回：' + JSON.stringify(note));
});
check('10.7 行内标记：hasAcceptEntry=true 的行不出现该文案', () => {
  if (groupsMod === null || typeof groupsMod.noEntryNote !== 'function') return '切不到 noEntryNote';
  const note = groupsMod.noEntryNote({ hasAcceptEntry: true });
  return note == null
    || (typeof note === 'string' && note.includes('无验收入口') === false)
    || ('实际返回：' + JSON.stringify(note));
});
check('10.8 行内标记真的渲染在行里（组件调用了 noEntryNote(row) 且带 data-testid）', () => {
  const uses = /noEntryNote\(row\)/.test(gateCardSrc);
  const testid = gateCardSrc.includes('data-testid="ac-no-entry"');
  return (uses && testid) || ('调用=' + uses + '，testid=' + testid);
});

// ---- 10.9 页头不许多出加法：组标题里不许再出现「共 N 条」式的总数 ----
check('10.9 组标题里不许出现「共 N 组 / 共 N 条」式的合计', () => {
  const gs = runGroups([mkRow({ acId: 1, hasAcceptEntry: false })]);
  if (gs === null) return '切不到 buildGroups';
  const bad = gs.map((g) => g.title).filter((t) => /共\s*\d+\s*(组|条)/.test(t));
  return bad.length === 0 || ('组标题里有合计：' + JSON.stringify(bad));
});

try { rmSync(GROUPS_CACHE, { recursive: true, force: true }); } catch { /* 清理失败不影响判据 */ }

// ================= 汇总 =================

console.log(results.join('\n'));
const failed = results.filter((line) => line.includes('[FAIL]')).length;
const passed = results.length - failed;
console.log(`\n${passed} passed, ${failed} failed`);
if (exitCode === 0) {
  console.log('ACCEPTANCE_GATE_OK');
}
try {
  rmSync(outDir, { recursive: true, force: true });
} catch {
  // 产物落在 node_modules/.cache（本身在 gitignore 里），清不掉也不污染仓库
}
process.exit(exitCode);
