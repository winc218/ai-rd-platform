// 把「后端 三选一判据」实现出来，在 HEAD 的 RealAiGateway.java 上跑，看谁红谁绿。
//
// 判据（后端 提出）：
//   recordSuccess 第 3 参（parseLevel）：
//     ① parsed.level() / genParsed.level() / revParsed.level()  → 通过
//     ② NOT_APPLICABLE_PARSE_LEVEL 具名常量                      → 通过
//     ③ 裸数字 → 红，除非同函数体内有一行注释同时满足：
//          提到该处的字面值（0 或 1）+ 说明为什么不能取真值
//
// 探针 v2 修正两处（v1 的误判，已实测确认）：
//   修① v1 只向下扫注释，而 139 的注释写在调用行**上方** → 漏读，误判为「红」。
//       现改为「向上扫连续注释块 + 向下扫到语句结束」。
//   修② v1 把 :458 的 6 参重载转发判红。那是 `recordSuccess(ctx, out, parseLevel, ...)`
//       传的是**变量名**（上游已知值），不是写死的字面量 → 属合法转发，应通过。
//       判据补第 ④ 条：传已有名的变量/参数 → 通过（来源在别处）。
//
// 我额外补一条后端没覆盖的：`new AiResult<>(..., parseLevel)` 第 4 参是同一语义，
// 必须同判，否则 :216 那个 1 从 AiResult 这条路线逃逸。
import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';

const SRC = 'backend/src/main/java/com/bank/aird/ai/RealAiGateway.java';
const text = execFileSync('git', ['show', `HEAD:${SRC}`], { encoding: 'utf8' });
const lines = text.split('\n');

const isComment = (s) => /^\s*(\/\/|\*|\/\*)/.test(s);

// 注释窗口：向上扫连续注释块，向下扫到该语句结束（以 ; 结尾或以 记录调用结束）
function commentWindow(lineIdx) {
  const collected = [];
  // 向上
  for (let i = lineIdx - 1; i >= 0; i--) {
    if (isComment(lines[i])) collected.push(lines[i]);
    else if (lines[i].trim() === '') { if (collected.length) break; } // 空行后不再跨
    else break;
  }
  // 向下
  for (let i = lineIdx + 1; i < Math.min(lines.length, lineIdx + 8); i++) {
    if (isComment(lines[i])) collected.push(lines[i]);
    else if (lines[i].trim() === '') continue;
    else break;
  }
  return collected.join('\n');
}

const CALL = /recordSuccess\(ctx,\s*out,\s*([^,]+),/;
const results = [];

lines.forEach((ln, i) => {
  const ln0 = ln.trim();
  // 只看真正的调用行（不是方法定义）
  if (!CALL.test(ln0)) return;
  const m = ln0.match(CALL);
  const arg = m[1].trim();
  const v = { 行: i + 1, 第3参: arg, 判定: null, 依据: '' };

  if (/[Pp]arsed\.level\(\)$/.test(arg)) {
    v.判定 = '通过'; v.依据 = '① 带来源的表达式';
  } else if (/^NOT_APPLICABLE_PARSE_LEVEL$/.test(arg)) {
    v.判定 = '通过'; v.依据 = '② 具名常量';
  } else if (/^[A-Za-z_$][\w$]*$/.test(arg)) {
    v.判定 = '通过'; v.依据 = '④ 转发已有变量（来源在别处，需上游保证）';
  } else if (/^\d+$/.test(arg)) {
    const body = commentWindow(i);
    const 提及字面值 = new RegExp(`(^|[^\\d])${arg}([^\\d]|$)`).test(body);
    const 说明为何不能取真值 = /(说不出|无法表达|不能取|不是真值|无从谈起|占位|冒充|不知道)/.test(body);
    v.判定 = 提及字面值 && 说明为何不能取真值 ? '通过' : '红';
    v.依据 = `③ 裸数字 ${arg}｜注释提及该值=${提及字面值} 说明为何不能取真值=${说明为何不能取真值}`;
  } else {
    v.判定 = '红'; v.依据 = '未归类写法（既非表达式、常量、变量，也非裸数字）';
  }
  results.push(v);
});

// AiResult 第 4 参（后端判据未覆盖的第二个写死点）
const aiResult = [];
lines.forEach((ln, i) => {
  const m = ln.trim().match(/new AiResult<[^>]*>\((.*)\);$/);
  if (!m) return;
  const args = m[1].split(/,(?![^()]*\))/).map((s) => s.trim());
  const p = args[3];
  const v = { 行: i + 1, 第4参: p ?? '(无)', 判定: null };
  if (p === undefined) v.判定 = '通过';
  else if (/^\d+$/.test(p)) v.判定 = '红';
  else if (/[Pp]arsed\.level\(\)$/.test(p)) v.判定 = '通过';
  else v.判定 = '通过';
  aiResult.push(v);
});

console.log('=== recordSuccess 第 3 参 ===');
console.table(results);
console.log('\n=== AiResult 第 4 参（后端判据未覆盖，我补的）===');
console.table(aiResult);

const red = results.filter((r) => r.判定 === '红').length + aiResult.filter((r) => r.判定 === '红').length;
console.log(`\n总计红 ${red} 条。`);
