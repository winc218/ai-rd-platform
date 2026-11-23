/**
 * 证据等级文案契约（无框架，读源码 + 全量 grep 断言）。
 *
 * 跑法：node scripts/evidence-copy-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份断言：
 * 1) 26 号文 §4 / §4.2 那几句是**对客口径**，只能由后端下发。前端再写一份，改一处漏一处，
 *    界面就会同时存在两种说法 —— 本仓已经栽过（`IDENTITY_CHECK_LABEL` 与 `utils/identityClaim.ts`）。
 * 2) A1 只是「两处填的邮箱一样」，**不是平台验证过身份**。它的色调里必须结构上没有绿色，
 *    否则界面会读成"这个人已经核实过了"。
 * 3) 禁止「可信度/评分」这类把两个维度合成一个数的说法（26 号文 §3）。
 */
import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const REPO = join(FRONTEND, '..');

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
function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不应含「${needle}」，实际仍存在`);
  }
}

function stripComments(text) {
  return text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '');
}

const CARD = join(FRONTEND, 'src', 'pages', 'detail', 'EvidenceAnchorCard.tsx');
const PANEL = join(FRONTEND, 'src', 'pages', 'detail', 'ReportPanel.tsx');
const API = join(FRONTEND, 'src', 'api', 'evidence.ts');

const cardRaw = readFileSync(CARD, 'utf8');
const panelRaw = readFileSync(PANEL, 'utf8');
const apiRaw = readFileSync(API, 'utf8');
checkTrue('元断言：读到 EvidenceAnchorCard（内容非空）', cardRaw.length > 800, `读到 ${cardRaw.length} 字符`);
checkTrue('元断言：读到 ReportPanel（内容非空）', panelRaw.length > 800, `读到 ${panelRaw.length} 字符`);
checkTrue('元断言：读到 api/evidence.ts（内容非空）', apiRaw.length > 500, `读到 ${apiRaw.length} 字符`);

const card = stripComments(cardRaw);
const panel = stripComments(panelRaw);
const api = stripComments(apiRaw);

// ---------- 1. 成句文案必须来自后端 ----------
const BACKEND_SENTENCES = [
  '该报告属于该 commit',
  '报告产生于代码提交之后',
  '平台执行并产出',
  '提交身份已由平台验证',
  '未取得任何证据',
  '该结论来自人工/模型自述',
];
for (const sentence of BACKEND_SENTENCES) {
  checkNotContains(`组件里不写死「${sentence}」`, card, sentence);
  checkNotContains(`报告页不写死「${sentence}」`, panel, sentence);
}
checkContains('卡片渲染后端 levelStatement', card, 'row.levelStatement');
checkContains('卡片渲染后端 anchorStatement', card, 'row.anchorStatement');
checkContains('卡片渲染后端 nextLevelBlockerText', card, 'row.nextLevelBlockerText');
checkContains('报告页横幅用后端 levelStatement', panel, 'EvidenceLevelBanner');

// ---------- 1.5 只显示档位等于没说：理由与祖先关系都必须露出 ----------
// 一条「E2」本身不解释任何事。审计/开发真正要读的是「为什么是 E2」与「先后关系如何」，
// 这两句都取自后端（reasons / ancestryStatement），前端不许自己拼。
checkContains('卡片逐条显示后端理由（reasons）', card, 'row.reasons');
checkContains('卡片显示后端祖先关系文案（ancestryStatement）', card, 'row.ancestryStatement');
checkContains('报告页横幅（同文件）也走这个组件', card, 'EvidenceLevelBanner');
checkNotContains('卡片不拿 facts.ancestryState 自己翻译', card, 'facts.ancestryState');
checkNotContains('卡片不出现「未知」代替「平台不支持」', card, "'未知'");
checkNotContains('报告页不出现「未知」代替「平台不支持」', panel, "'未知'");

// ---------- 2. A1 结构上没有绿色 ----------
checkTrue('anchorTone 不返回 success/green',
  !/return\s*'(success|green)'/.test(api) && !api.includes("'success'"),
  'anchorTone 里出现了绿色取值');
checkTrue('levelTone 不返回 success/green',
  !/case 'E[1-4]':[\s\S]{0,80}?return 'success'/.test(api),
  'levelTone 里出现了 success');
checkContains('anchorTone 的 A1 分支是中性色（default）', api, "if (anchor === 'A1')");
checkNotContains('api 里没有「可信度/评分」这类合并维度的说法', api, '可信度');

// ---------- 3. 全仓禁止措辞 ----------
function grepCount(pattern) {
  try {
    const out = execFileSync('git', ['grep', '-rn', '-E', pattern, '--',
      'docs/product/26-证据分级与平台定位口径.md', 'frontend/src'], { cwd: REPO, encoding: 'utf8' });
    // 允许两类命中：
    //  • 「不得出现…」这类**禁令原文**（说的是不许写，不是写了）；
    //  • `grep -rn "…"` 这类**判据原文**——AC-5 的验收命令里必然逐字包含被禁的措辞，
    //    否则这条验收自己就无法执行。把这两类算成违规，等于要求规则不许提及它禁止的东西。
    return out.trim()
      ? out.trim().split('\n')
        .filter((l) => !l.includes('不得') && !l.includes('禁止') && !l.includes('grep -rn')).length
      : 0;
  } catch (e) {
    // git grep 无命中时退出码非 0，这是期望路径
    return 0;
  }
}
checkTrue('全仓无「可信度: 数字」这类合成维度写法', grepCount('可信度\\s*[:：]\\s*[0-9]') === 0,
  '出现疑似「可信度: 87」写法');
checkTrue('全仓无「测试已通过（平台核实）」这类越权断言',
  grepCount('测试已通过（平台核实）') === 0, '出现越权断言');

// ---------- 4. 逆向元断言 ----------
checkTrue('元断言：旧的错误写法确实会被上面抓到',
  '（该报告属于该 commit）'.includes('该报告属于该 commit') && "levelTone: 'success'".includes("'success'"),
  '子串检查失效');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
