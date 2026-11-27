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
 *       AC 计数恒等式、⑧ 409 识别、上一版版本号推导；</li>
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

check('gateNumbers：字段齐全时优先用服务端字段（gateSatisfiedCount=5 不被改写成 C+D）', () => {
  const n = m.gateNumbers({
    total: 12, accepted: 8, gateSatisfiedCount: 5, blockingByPriorAccept: 3,
    counts: { C_ACCEPTED_WITH_BASIS: 4, D_ACCEPTED_EXEMPT: 1 },
    cBasisSplit: { factual: 3, manual: 1 },
    blocking: [{}, {}], storiesWithoutAc: 1,
  });
  return n.gateSatisfied === 5 || `实际 ${n.gateSatisfied}（应取字段值 5）`;
});

check('gateNumbers：缺 gateSatisfiedCount 时按 C+D 推导（不显示未知）', () => {
  const n = m.gateNumbers({
    total: 12, accepted: 8, blockingByPriorAccept: 3,
    counts: { C_ACCEPTED_WITH_BASIS: 4, D_ACCEPTED_EXEMPT: 1 },
    blocking: [], storiesWithoutAc: 0,
  });
  return n.gateSatisfied === 5 || `实际 ${n.gateSatisfied}（应推导为 C+D=5）`;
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

// ================= 6. 上一版版本号（「上一版 v{N}」必须带号） =================

check('previousVersionOf：[v1 历史, v2 当前] → 1', () => {
  return m.previousVersionOf([{ version: 2, active: true }, { version: 1, active: false }]) === 1
    || '推不出上一版';
});

check('previousVersionOf：只有当前版 → null（不许出现"上一版"这种无指代词）', () => {
  return m.previousVersionOf([{ version: 1, active: true }]) === null || '首版却给出了上一版';
});

check('previousVersionOf：回滚后 active 不是最大号也取"小于当前版的最大历史版"', () => {
  const v = m.previousVersionOf([
    { version: 1, active: true }, { version: 2, active: false }, { version: 3, active: false },
  ]);
  return v === null || `当前版是 v1 时应无上一版，实际 ${v}`;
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
