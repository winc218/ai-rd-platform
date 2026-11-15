/**
 * 交付设定「解除只读 = 留痕」文案契约断言（源码扫描型，无需 esbuild）。
 *
 * 跑法：node scripts/delivery-copy-contract.test.mjs（任意 cwd 均可）
 *
 * <p><b>守的是什么</b>：`DeliverySetting.tsx` 的 `doReset` 会弹出一句
 * 「已解除只读，可重新设定交付契约（留痕：<原因>）」。但同一次点击里调用的
 * `resetDeliveryContract`（`src/utils/delivery.ts:50-59`）**只写 localStorage**，
 * 后端 `controller/` 下没有任何 delivery/reset 端点，审计动作表里也没有对应项。
 *
 * <p>「已留痕」在银行场景是**合规断言**——说了就必须能查到。查不到却说已留痕，
 * 比不提示更危险：不提示时人知道要自己留痕，提示之后反而没人再留了。
 *
 * <p><b>为什么用源码扫描而不是渲染断言</b>：这个函数不返回值、只产生副作用
 * （写 localStorage + 弹 toast），把它拖进 jsdom 的成本远大于收益；而断言对象
 * 本身就是「这个函数体里有没有声称留痕」，扫源码是同一件事的更直接写法。
 * 代价是必须自己防「切片切歪导致假绿」——见下面的元断言 M1/M2。
 *
 * <p><b>断言写成双向的</b>：既禁「没写审计却声称留痕」，也禁「用删掉整句话来修」。
 * 后者是这类缺陷最常见的假修复——把话说没了，用户照样不知道这个动作只在本机生效。
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
// DELIVERY_SRC 允许指向另一份同名文件——唯一用途是**变异验证**：
// `git show HEAD~1:frontend/src/pages/DeliverySetting.tsx > /tmp/old.tsx` 之后
// 用它跑一遍，确认这份断言在旧代码上是红的。判据没被注入验证过等于没有判据。
const SRC = process.env.DELIVERY_SRC
  ? process.env.DELIVERY_SRC
  : join(FRONTEND, 'src', 'pages', 'DeliverySetting.tsx');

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
function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不应含「${needle}」，实际 ${JSON.stringify(haystack)}`);
  }
}
function checkContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && haystack.includes(needle)) {
    console.log(`OK   ${name}  含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  期望含「${needle}」，实际 ${JSON.stringify(haystack)}`);
  }
}

/**
 * 从 `const <name> = (...) => {` 起做括号配对，取出函数体。
 *
 * <p>必须跳过字符串、模板串、正则与注释里的花括号——`${...}` 在模板串里成对出现，
 * 但 `'}'` 这种字面量会立刻把计数器带偏，切出来的尾巴会短一截，
 * 于是「函数体里没有留痕」这种断言会在切片歪掉之后**假绿**。
 * 这不是理论风险：同仓 `PING-C` 就因为切片起点算错漏扫了 6 行关键代码。
 */
function sliceArrowFunction(text, name) {
  const head = new RegExp(`const\\s+${name}\\s*=\\s*\\([^)]*\\)\\s*=>\\s*\\{`);
  const m = head.exec(text);
  if (!m) return null;
  const start = m.index + m[0].length;
  let depth = 1;
  let i = start;
  let mode = 'code';
  while (i < text.length) {
    const c = text[i];
    const next = text[i + 1];
    if (mode === 'code') {
      if (c === '/' && next === '/') { mode = 'line'; i += 2; continue; }
      if (c === '/' && next === '*') { mode = 'block'; i += 2; continue; }
      if (c === "'") { mode = 'single'; i += 1; continue; }
      if (c === '"') { mode = 'double'; i += 1; continue; }
      if (c === '`') { mode = 'template'; i += 1; continue; }
      if (c === '{') depth += 1;
      if (c === '}') {
        depth -= 1;
        if (depth === 0) return text.slice(start, i);
      }
      i += 1;
      continue;
    }
    if (mode === 'line') { if (c === '\n') mode = 'code'; i += 1; continue; }
    if (mode === 'block') { if (c === '*' && next === '/') { mode = 'code'; i += 2; continue; } i += 1; continue; }
    if (mode === 'single') { if (c === '\\') { i += 2; continue; } if (c === "'") mode = 'code'; i += 1; continue; }
    if (mode === 'double') { if (c === '\\') { i += 2; continue; } if (c === '"') mode = 'code'; i += 1; continue; }
    if (mode === 'template') { if (c === '\\') { i += 2; continue; } if (c === '`') mode = 'code'; i += 1; continue; }
    i += 1;
  }
  return null;
}

/**
 * 剥掉注释，但保留字符串字面量。
 *
 * <p>「声称留痕」只能发生在**字符串**里（toast 文案），不能发生在注释里。
 * 这个区别是必须的：修这个缺陷时会在原地写一段解释性注释，里面必然出现「留痕」两个字；
 * 若不剥注释，**解释缺陷的注释会让缺陷断言一直红**，于是下一轮有人把注释删掉换绿——
 * 那是把一个诚实的注释换成了假绿，比原来更糟。
 */
function stripComments(text) {
  let out = '';
  let i = 0;
  let mode = 'code';
  while (i < text.length) {
    const c = text[i];
    const next = text[i + 1];
    if (mode === 'code') {
      if (c === '/' && next === '/') { mode = 'line'; i += 2; continue; }
      if (c === '/' && next === '*') { mode = 'block'; i += 2; continue; }
      if (c === "'") { mode = 'single'; out += c; i += 1; continue; }
      if (c === '"') { mode = 'double'; out += c; i += 1; continue; }
      if (c === '`') { mode = 'template'; out += c; i += 1; continue; }
      out += c; i += 1; continue;
    }
    if (mode === 'line') { if (c === '\n') { mode = 'code'; out += c; } i += 1; continue; }
    if (mode === 'block') { if (c === '*' && next === '/') { mode = 'code'; i += 2; continue; } i += 1; continue; }
    if (mode === 'single') { out += c; if (c === '\\') { out += next || ''; i += 2; continue; } if (c === "'") mode = 'code'; i += 1; continue; }
    if (mode === 'double') { out += c; if (c === '\\') { out += next || ''; i += 2; continue; } if (c === '"') mode = 'code'; i += 1; continue; }
    if (mode === 'template') { out += c; if (c === '\\') { out += next || ''; i += 2; continue; } if (c === '`') mode = 'code'; i += 1; continue; }
    i += 1;
  }
  return out;
}

const src = readFileSync(SRC, 'utf8');
const body = sliceArrowFunction(src, 'doReset');

// ---------- 元断言：先证明切片切到了真东西，否则后面全是假绿 ----------
checkTrue('M1 取到 doReset 函数体', body !== null, '未匹配到 `const doReset = () => {`');
checkTrue('M2 切片里确实有重置调用（证明切到了正文而不是空串）',
  body !== null && body.includes('resetDeliveryContract'), `实际 ${JSON.stringify((body || '').slice(0, 80))}`);

if (body !== null) {
  const code = stripComments(body);
  const claimsAudit = code.includes('留痕');
  const callsBackend = /(await\s+api\.|await\s+fetch\(|\.post\(|\.put\()/.test(code);

  // ---------- 核心不变式：声称留痕 ⟺ 真的调了后端 ----------
  checkTrue('A1 声称「留痕」当且仅当真的写了后端',
    claimsAudit === callsBackend,
    `claimsAudit=${claimsAudit} callsBackend=${callsBackend}（只写 localStorage 的动作不许说已留痕）`);

  // ---------- 不许用「删掉整句话」的方式修 ----------
  if (!claimsAudit) {
    checkTrue('B1 不声称留痕时，必须说清只在本机生效',
      code.includes('本机') || code.includes('未写入审计'),
      `实际 ${JSON.stringify(code.replace(/\s+/g, ' ').slice(0, 200))}`);
  }

  // ---------- 变更原因不是装饰：它确实被写进了本机记录 ----------
  checkContains('C1 仍然要求填写变更原因', code, 'resetReason');
}

// ---------- 全文件残留：假留痕只允许存在于注释里的历史说明 ----------
const fakeClaimLines = src
  .split('\n')
  .map((line, i) => ({ line, no: i + 1 }))
  .filter(({ line }) => /message\.(success|info)\(/.test(line) && line.includes('留痕'));
checkTrue('D1 没有任何 toast 在声称「留痕」',
  fakeClaimLines.length === 0,
  fakeClaimLines.map(({ no, line }) => `:${no} ${line.trim()}`).join(' | '));

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
