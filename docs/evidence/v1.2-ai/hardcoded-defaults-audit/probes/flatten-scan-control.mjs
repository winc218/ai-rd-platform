// 正面控制：每种模式造「该红的样本」与「必须放过的样本」，验证正则本身是活的。
const FIELDS=['needsHumanConfirm'];
const pats = {
  P1: f => new RegExp(`Boolean\\s*\\([^()]*\\b${f}\\b[^()]*\\)`),
  P2: f => new RegExp(`\\b${f}\\b\\s*(?:===|!==)\\s*(?:true|false)`),
  P3: f => new RegExp(`\\b${f}\\b\\s*&&`),
  P4: f => new RegExp(`\\b${f}\\b\\s*\\?(?![.:?])`),
};
const f='needsHumanConfirm';
// 该红：四种压平写法
const RED=[
  ['P1', `const v = Boolean(${f});`],
  ['P1', `if (Boolean(row.${f})) {`],
  ['P2', `if (row.${f} === true) {`],
  ['P2', `const x = ${f} !== false;`],
  ['P3', `{result && result.${f} && <Tag/>}`],
  ['P3', `if (${f} && level > 3) {}`],
  ['P4', `{${f} ? <A/> : ''}`],
  ['P4', `badge: ${f} ? 'X' : '',`],
];
// 必须放过：类型声明、干净三态分支、与三态无关
const GREEN=[
  [`${f}?: boolean | null;`],
  [`${f}?: boolean;`],
  [`if (${f} === null) return 'unknown';`],
  [`if (${f} === false) return 'no';`],
  [`const tri = resolveHumanConfirm(${f});`],
  [`${f}State?: 'APPLIED' | 'UNKNOWN' | null;`],
];
let fail=0;
console.log('--- 该红（四模式必须各自命中）---');
for (const [want, src] of RED) {
  const hits = Object.entries(pats).filter(([,mk])=>mk(f).test(src)).map(([k])=>k);
  const ok = hits.includes(want);
  if(!ok) fail++;
  console.log(`${ok?'OK  ':'FAIL'} 期望 ${want}  实测 [${hits.join(',')||'无'}]  ${src}`);
}
console.log('--- 必须放过（不得被当压平）---');
for (const [src] of GREEN) {
  const isType = /\b\w+\s*\?\s*:\s*(boolean|number|string|null)/.test(src);
  const hits = isType ? [] : Object.entries(pats).filter(([,mk])=>mk(f).test(src)).map(([k])=>k);
  const ok = hits.length===0;
  if(!ok) fail++;
  console.log(`${ok?'OK  ':'FAIL'} 实测 [${hits.join(',')||'无'}]  ${src}`);
}
// === null / === false 是合法三态判别，P2 会命中它们 —— 这是已知的「宽」，必须说清楚
console.log('--- 已知过宽：P2 会命中 === null 吗 ---');
console.log('  === null 命中:', pats.P2(f).test(`if (${f} === null)`));
console.log('（P2 正则只认 true/false，故 === null 不命中；但 === false 会计入统计，需人工分辨）');
console.log(`\n控制结论：${fail===0?'全部通过':'有 '+fail+' 条失败'}`);
process.exit(fail===0?0:1);
