import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
const ROOT='frontend/src';

// 前件：扫得到文件。没有这一条，「扫了 96 个文件、0 命中」与「一个文件都没读到、0 命中」
// 在输出里长得一样，而后者是环境错，不是结论。必须先证明自己站在文件上，再谈命中。
if(!fs.existsSync(ROOT)){
  console.error(`PRECONDITION FAIL: 目录不存在 ${ROOT}（cwd 应在仓库根，当前 ${process.cwd()}）`);
  process.exit(2);
}
const files=[];(function walk(d){for(const e of fs.readdirSync(d,{withFileTypes:true})){const p=path.join(d,e.name);if(e.isDirectory())walk(p);else if(/\.(ts|tsx)$/.test(e.name))files.push(p);}})(ROOT);
const MIN_FILES=50; // 低于这个数不是「扫完了」，是「扫坏了」；96→94 这种规模变化属正常
if(files.length<MIN_FILES){
  console.error(`PRECONDITION FAIL: 只找到 ${files.length} 个 .ts/.tsx，低于下限 ${MIN_FILES}（${ROOT}）`);
  process.exit(2);
}
// 反向前件在 FLATTEN/LEGIT 定义之后（见文件末尾），因为金丝雀要先有匹配器才能验。

function stripLines(raw){const out=[];let inBlock=false;for(const ln of raw.split(/\r?\n/)){let s='',j=0;while(j<ln.length){if(inBlock){const e=ln.indexOf('*/',j);if(e<0){j=ln.length;}else{inBlock=false;j=e+2;}}else{const b=ln.indexOf('/*',j),l=ln.indexOf('//',j);if(l>=0&&(b<0||l<b)){s+=ln.slice(j,l);j=ln.length;}else if(b>=0){s+=ln.slice(j,b);inBlock=true;j=b+2;}else{s+=ln.slice(j);j=ln.length;}}}out.push(s);}return out;}
function isTypeDecl(s){return /\b\w+\s*\?\s*:\s*(boolean|number|string|'[^']*'|true|false|any|unknown|null)/.test(s)||/^\s*(readonly\s+)?\w+\s*:\s*(boolean|number)\b/.test(s);}

// 精化：把「压平」与「三态判别」分开。压平 = 丢掉了 null 这一档。
const FIELDS={
  needsHumanConfirm:'门禁类（true/false/null 三态，null=未留痕）',
  parseLevel:'显示类（级别 1~5，null=不知道；0 非法）',
  parseLevelState:'状态位（APPLIED/NOT_APPLICABLE/UNKNOWN）',
  needsHumanConfirmState:'状态位（APPLIED/NOT_APPLICABLE/UNKNOWN/DECIDED）',
  retried:'显示类（后端计划可空，前端未接）',
  degraded:'显示类（后端未三态）',
  applied:'阶段是否走真实（后端 boolean，两态）',
  stageApplied:'同 applied（前端派生，可 null）',
  executionFailed:'拉取失败标志（前端本地状态，两态）',
  retryable:'可重试（后端无此字段）',
  identityMatched:'身份一致（null=未知）',
};
// 压平判定：真正丢掉 null 档的写法
const FLATTEN = {
  F1_boolcast: f => new RegExp(`Boolean\\s*\\([^()]*\\b${f}\\b[^()]*\\)`),
  F2_truthyshort: f => new RegExp(`\\b${f}\\b\\s*&&`),          // null 与 false 同路
  F3_ternary: f => new RegExp(`\\b${f}\\b\\s*\\?(?![.:?])`),     // null 落 falsy 支（排除 ?. 与 ??）
  F4_noteqfalse: f => new RegExp(`\\b${f}\\b\\s*!==\\s*false`),  // null 被当 true
  F5_noteqnull: f => new RegExp(`\\b${f}\\b\\s*!==\\s*null`),
  F6_nullish: f => new RegExp(`\\b${f}\\b\\s*\\?\\?(?!\\s*null)`),// ?? false 之类补默认值
  F7_doublebang: f => new RegExp(`!!\\s*\\(?[^()]*\\b${f}\\b`),
};
// 合法三态判别（不丢档，只做分支）
const LEGIT = {
  L1_eqnull: f => new RegExp(`\\b${f}\\b\\s*===\\s*null`),
  L2_eqtruenull: f => new RegExp(`\\b${f}\\b\\s*===\\s*true`),
  L3_eqfalse: f => new RegExp(`\\b${f}\\b\\s*===\\s*false`),
  L4_resolver: f => new RegExp(`resolveHumanConfirm\\s*\\(`),
};

// 反向前件：已知必然命中的样本必须命中。没有这一条，正则写坏、剥注释写坏、字段表清空，
// 三种坏法在输出里都长成「0 命中」——而 0 命中同时也可能是真的没有。所以先证明匹配器活着。
const CANARY='const __canary = needsHumanConfirm !== false;';
const canaryHit=Object.entries(FLATTEN).some(([,mk])=>mk('needsHumanConfirm').test(CANARY));
if(!canaryHit){
  console.error('PRECONDITION FAIL: 金丝雀样本未被任何 F* 正则命中，说明匹配器已失效');
  process.exit(2);
}

const rows=[];const hashes={};
for(const f of files){
  const raw=fs.readFileSync(f,'utf8');
  hashes[f.replace(/\\/g,'/')]=crypto.createHash('sha256').update(raw).digest('hex').slice(0,12);
  const code=stripLines(raw);
  code.forEach((ln,i)=>{
    if(!ln.trim()||isTypeDecl(ln))return;
    for(const field of Object.keys(FIELDS)){
      for(const [pid,mk] of Object.entries(FLATTEN)) if(mk(field).test(ln)) rows.push({kind:'FLATTEN',pid,field,file:f.replace(/\\/g,'/'),line:i+1,code:ln.trim()});
      for(const [pid,mk] of Object.entries(LEGIT)) if(mk(field).test(ln)) rows.push({kind:'LEGIT',pid,field,file:f.replace(/\\/g,'/'),line:i+1,code:ln.trim()});
    }
  });
}
const seen=new Set();const uniq=[];
for(const r of rows){const k=`${r.file}:${r.line}:${r.pid}:${r.field}`;if(seen.has(k))continue;seen.add(k);uniq.push(r);}

// 后件：三个数必须共同把「扫了多少」说清楚，缺一项就可能被读成「还有 N 条待看」。
// rows 是「行×字段」不是行数，见 §2 口径；这里把两种口径都打出来，让读者不用猜。
const flatN=uniq.filter(r=>r.kind==='FLATTEN').length;
const legitN=uniq.filter(r=>r.kind==='LEGIT').length;
const uniqLines=new Set(uniq.map(r=>r.file+':'+r.line)).size;
if(uniq.length!==flatN+legitN){
  console.error(`POSTCONDITION FAIL: rows=${uniq.length} 与 FLATTEN+LEGIT=${flatN+legitN} 不等`);
  process.exit(2);
}
console.error(`[summary] fileCount=${files.length} rows=${uniq.length} (行×字段) uniqLines=${uniqLines} (行) FLATTEN=${flatN} LEGIT=${legitN} 膨胀=${(uniq.length/Math.max(uniqLines,1)).toFixed(2)}`);

console.log(JSON.stringify({fileCount:files.length,generatedAt:new Date().toISOString(),hashes,rows:uniq},null,1));
