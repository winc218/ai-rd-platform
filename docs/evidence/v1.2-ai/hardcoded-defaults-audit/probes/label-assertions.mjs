/**
 * UI设计师 提的三条判据 + 四个退化样例，实测能不能抓住。
 *
 * 目的：他给的判据是「文字描述」，不是可执行断言。判据必须真跑一遍，
 * 否则会出现「判据写得很严，喂退化样例全放过」。
 *
 * 跑法：node docs/evidence/v1.2-ai/hardcoded-defaults-audit/probes/label-assertions.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';

const HERE = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(HERE, '..', '..', '..', '..', '..');
const SRC = join(REPO, 'frontend', 'src', 'utils', 'specPreReview.ts');
const text = readFileSync(SRC, 'utf8');
console.log(`源码 sha: ${createHash('sha256').update(text).digest('hex').slice(0, 16)}`);
console.log(`(HEAD 由外层传入，本脚本只读工作区文件)\n`);

// 从源码里抓 DECISION_LABEL 的真值，不手抄
const block = text.match(/const DECISION_LABEL[^{]*\{([\s\S]*?)\n\};/);
if (!block) { console.log('!! 没抓到 DECISION_LABEL'); process.exit(1); }
const LABEL = {};
for (const m of block[1].matchAll(/^\s*([A-Z_]+):\s*'([^']*)'/gm)) LABEL[m[1]] = m[2];

const CP = LABEL.CONDITIONAL_PASS, RV = LABEL.REVIEW, PS = LABEL.PASS;
console.log('当前真值：');
console.log(`  PASS             = ${JSON.stringify(PS)}`);
console.log(`  CONDITIONAL_PASS = ${JSON.stringify(CP)}`);
console.log(`  REVIEW           = ${JSON.stringify(RV)}\n`);

// ── 四个退化样例（把 CONDITIONAL_PASS 换成这些，必须被抓住）──
const DEGENERATE = [
  ['D1 退化成 REVIEW 那串', RV],
  ['D2 退化成「建议通过（待人工确认）」', '建议通过（待人工确认）'],
  ['D3 退化成「建议通过（待人工拍板）」', PS],
  ['D4 退化成含「建议复审」的短句', '建议复审（待人工拍板）'],
];

// ── 三条判据（UI设计师 版）──
const A1 = (s) => !s.includes('人工确认');
const A2a = (s) => s.includes('条件') || s.includes('补充后');   // 他原本的写法
const A2b = (s) => s.includes('有条件通过');                      // 他建议改成的写法
const A3 = (s) => s.includes('待人工') ;                          // 占位，见下

// 第三条真实含义：「必须保留人工拍板的指引」。用三个词的任一即可
const A3real = (s) => /人工(拍板|确认|判断)/.test(s);
const A3b = (s) => s.includes('建议复审');

const rows = [];
const check = (name, fn) => {
  const mine = fn(CP);
  const d1 = fn(RV), d2 = fn('建议通过（待人工确认）'), d3 = fn(PS), d4 = fn('建议复审（待人工拍板）');
  rows.push(`${name}\n   现值CP=${mine ? '过' : '不过'}  退化后是否仍放过: D1=${d1?'放过':'-'} D2=${d2?'放过':'-'} D3=${d3?'放过':'-'} D4=${d4?'放过':'-'}`);
  return { mine, d1, d2, d3, d4 };
};

console.log('判据实测：');
const r1 = check('判据1  不含「人工确认」', A1);
const r2a = check('判据2a 含「条件」或「补充后」（他原版）', A2a);
const r2b = check('判据2b 含「有条件通过」（他建议版）', A2b);
const r3 = check('判据3  含「人工拍板/确认/判断」', A3real);
const r3b = check('判据3b 含「建议复审」', A3b);
console.log(rows.join('\n'));

console.log('\n── 组合判据（三条同时）──');
const combo = (s) => A1(s) && A2b(s) && A3real(s);
const comboOld = (s) => A1(s) && A2a(s) && A3real(s);
for (const [name, s] of [['现值 CP', CP], ...DEGENERATE]) {
  console.log(`  ${combo(s) ? '过  ' : '抓住'}  用2b: ${name}`);
}
console.log('');
for (const [name, s] of [['现值 CP', CP], ...DEGENERATE]) {
  console.log(`  ${comboOld(s) ? '过  ' : '抓住'}  用2a: ${name}`);
}

console.log('\n── 唯一性断言 ──');
const uniq = new Set(Object.values(LABEL));
console.log(`  DECISION_LABEL.CONDITIONAL_PASS !== DECISION_LABEL.REVIEW → ${CP !== RV}`);
console.log(`  全部文案去重后 ${uniq.size} 个 / 共 ${Object.keys(LABEL).length} 个键`);
const dup = {};
for (const [k, v] of Object.entries(LABEL)) (dup[v] ||= []).push(k);
for (const [v, ks] of Object.entries(dup)) if (ks.length > 1) console.log(`    同文案 ${ks.join(',')} = ${JSON.stringify(v)}`);
