/**
 * P7 差额（unmatched）呈现契约：无框架，读源码断言。
 *
 * 跑法：node scripts/unmatched-shown-contract.test.mjs
 *
 * 为什么要有这份断言：
 * 1) **UNKNOWN / TRUNCATED 绝不许渲染成「0 个」或「全部在核对范围内」**。本仓在这个坑里栽过四次
 *    （changedCount=null vs 0、覆盖率「未采集」vs 0.0%、NOT_VERIFIED vs FAIL、applied=false vs「一致」），
 *    这一条只能用"断言源码里必须出现某句话"来钉——否则某次重构把分支拍平，测试全绿而界面开始说谎。
 * 2) **总数必须是真数**：落库文本会被 2000 字符截断，`paths.length` 可能小于真数；界面必须用后端给的
 *    `unmatchedCount`。同时禁止出现 `50+` / `超过 50` / `50 及以上` 这类"看起来像总数"的写法。
 * 3) 中性色：红=出问题、绿=平台已核实，差额两者都不是。
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const PANEL = join(FRONTEND, 'src', 'pages', 'detail', 'LocalBranchRegisterPanel.tsx');

const panelRaw = readFileSync(PANEL, 'utf8');

let failures = 0;
let total = 0;
function checkTrue(name, cond, detail) {
  total += 1;
  if (cond) {
    console.log(`OK   ${name}`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  ${detail || ''}`);
  }
}
function checkContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && haystack.includes(needle)) {
    console.log(`OK   ${name}  含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  期望含「${needle}」，实际未找到`);
  }
}

checkTrue('元断言：读到面板', panelRaw.length > 1500, `读到 ${panelRaw.length} 字符`);

// ---------- 1. 数据来源：四态 + 真数都来自后端快照 ----------
checkContains('读 unmatchedState', panelRaw, 'unmatchedState');
checkContains('总数优先取后端给的 unmatchedCount（不是 paths.length）', panelRaw,
  "typeof d.unmatchedCount === 'number' ? d.unmatchedCount : paths.length");
checkContains('路径来自 unmatchedFiles', panelRaw, 'd.unmatchedFiles');
checkContains('NOT_APPLICABLE 不渲染这一块', panelRaw, "d.unmatchedState === 'NOT_APPLICABLE'");

// ---------- 2. 四态各说各的（不许压成两态） ----------
checkContains('UNKNOWN 有独立文案', panelRaw, '未能取得本次提交的变更清单');
checkContains('UNKNOWN 明说「这不是没有」', panelRaw, '这不是「没有」');
checkContains("TRUNCATED 说「不完整」", panelRaw, '清单不完整，可能还有遗漏');
checkContains('KNOWN 且无差额时说明全部在范围内', panelRaw, '本次提交的全部变更均在核对范围内');
checkContains('KNOWN 且非空时给出「不在对账范围 N 个」', panelRaw, '不在对账范围 ${unmatched.count} 个');

// ---------- 3. 50 条上限：总数是真数，不许 50+ ----------
checkContains('预览上限常量 = 50', panelRaw, 'const UNMATCHED_PREVIEW_LIMIT = 50');
checkContains('列表按上限截断', panelRaw, 'unmatched.paths.slice(0, UNMATCHED_PREVIEW_LIMIT)');
checkContains('超出时写「另有 N 个」（N = 真数 - 50）', panelRaw,
  'unmatched.count - UNMATCHED_PREVIEW_LIMIT');
checkTrue('硬禁止：不出现 50+ / 超过 50 / 50 及以上', !/50\+|超过\s*50|50\s*及以上/.test(panelRaw),
  '这三种写法会让人以为"只多了 50 个"');

// ---------- 4. 中性色（红=出问题，绿=已核实，差额都不是） ----------
checkContains('用 info + 灰色底，不用 error/success', panelRaw, "background: '#fafafa'");
checkContains('文案里说明「不会因此判失败」', panelRaw, '但不会因此判失败');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
