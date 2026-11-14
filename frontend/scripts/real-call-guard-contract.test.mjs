/**
 * real-call-guard 的契约断言。
 *
 * 这个文件守的是一条用真金白银换来的规矩：会触发真实模型调用的脚本，
 * 必须经过显式参数 + 端口白名单，不能靠改一个字符串就指向真实实例。
 *
 * 每一条都对应一个真实的失误场景，不是想象出来的用例。
 */
import { FORBIDDEN_PORTS, resolveSafeBase, assertSafeTarget } from './real-call-guard.mjs';

let pass = 0;
const failures = [];

const check = (name, fn) => {
  try {
    fn();
    pass++;
  } catch (e) {
    failures.push(`${name}\n      ${e.message}`);
  }
};

const eq = (a, b, msg) => {
  if (a !== b) throw new Error(`${msg || ''}期望 ${JSON.stringify(b)}，实际 ${JSON.stringify(a)}`);
};

const throws = (fn, mustContain) => {
  let thrown = null;
  try { fn(); } catch (e) { thrown = e; }
  if (!thrown) {
    throw new Error(`期望抛错，但没有抛${mustContain ? `（应含「${mustContain}」）` : ''}`);
  }
  const text = String(thrown.message || '');
  if (mustContain && !text.includes(mustContain)) {
    throw new Error(`报错信息里应含「${mustContain}」，实际：${text.slice(0, 160)}`);
  }
};

// ---------- 1. 没传参数：必须报错，不能有默认值 ----------
check('1. 没传 base URL 时必须报错，不许有默认实例', () => {
  throws(() => resolveSafeBase([]), '必须显式传入');
});

check('1b. 传空串 / 空白也算没传', () => {
  throws(() => resolveSafeBase(['', '   ']), '必须显式传入');
});

check('1c. 报错信息里要给出正确用法，不能只说「错了」', () => {
  try {
    resolveSafeBase([], 'my-script');
  } catch (e) {
    if (!e.message.includes('my-script')) throw new Error('报错应带上脚本名');
    if (!e.message.includes('node scripts/my-script.mjs')) throw new Error('报错应给出可复制的命令');
    return;
  }
  throw new Error('没有抛错');
});

// ---------- 2. 8080 必须被拒：这是那天真正烧钱的地方 ----------
check('2. 8080 必须被拒绝', () => {
  throws(() => resolveSafeBase(['http://127.0.0.1:8080/api/v1']), '拒绝指向端口 8080');
});

check('2b. localhost:8080 同样被拒（不能只认 127.0.0.1 就放过）', () => {
  throws(() => resolveSafeBase(['http://localhost:8080/api/v1']), '拒绝指向端口 8080');
});

check('2c. 8080 的报错要说清「怎么才能放行」，不是干巴巴一句拒绝', () => {
  try {
    resolveSafeBase(['http://127.0.0.1:8080/api/v1']);
  } catch (e) {
    if (!e.message.includes('FORBIDDEN_PORTS')) throw new Error('应指明改哪里');
    if (!e.message.includes('diff')) throw new Error('应说明为什么要走代码评审');
    return;
  }
  throw new Error('没有抛错');
});

check('2d. FORBIDDEN_PORTS 里确实有 8080，且是冻结的', () => {
  if (!FORBIDDEN_PORTS.includes(8080)) throw new Error('8080 不在禁用列表里');
  if (!Object.isFrozen(FORBIDDEN_PORTS)) throw new Error('禁用列表应被冻结，防止运行时被 push 改掉');
});

// ---------- 3. 非回环 host 必须被拒：防止直接写线上地址 ----------
check('3. 内网地址必须被拒绝', () => {
  throws(() => resolveSafeBase(['http://10.0.0.5:8089/api/v1']), '拒绝非回环');
});

check('3b. 公网域名必须被拒绝', () => {
  throws(() => resolveSafeBase(['https://aird.example.com/api/v1']), '拒绝非回环');
});

check('3c. 回环的几种写法都放行', () => {
  eq(resolveSafeBase(['http://127.0.0.1:8089/api/v1']), 'http://127.0.0.1:8089/api/v1');
  eq(resolveSafeBase(['http://localhost:8089/api/v1']), 'http://localhost:8089/api/v1');
});

// ---------- 4. 合法目标原样返回，且去掉尾部斜杠 ----------
check('4. 合法端口原样返回', () => {
  eq(resolveSafeBase(['http://127.0.0.1:8089/api/v1'], 'x'), 'http://127.0.0.1:8089/api/v1');
});

check('4b. 尾部斜杠要去掉（否则拼出 //tasks）', () => {
  eq(resolveSafeBase(['http://127.0.0.1:8089/api/v1/']), 'http://127.0.0.1:8089/api/v1');
  eq(resolveSafeBase(['http://127.0.0.1:8089/api/v1///']), 'http://127.0.0.1:8089/api/v1');
});

check('4c. 取第一个非空参数（允许脚本带其他参数）', () => {
  eq(resolveSafeBase(['', 'http://127.0.0.1:8099/x', '--flag']), 'http://127.0.0.1:8099/x');
});

// ---------- 5. 非法 URL 要说清是 URL 不合法，不是别的 ----------
check('5. 不是 URL 的字符串要报「不合法 URL」', () => {
  throws(() => resolveSafeBase(['8089']), '不是合法 URL');
});

check('5b. 报错里要带上原始输入，方便定位', () => {
  try {
    resolveSafeBase(['not a url']);
  } catch (e) {
    if (!e.message.includes('not a url')) throw new Error('应回显原始输入');
    return;
  }
  throw new Error('没有抛错');
});

// ---------- 6. assertSafeTarget 可单独用于已解析的 URL ----------
check('6. assertSafeTarget 对 8080 同样拦截', () => {
  throws(() => assertSafeTarget(new URL('http://127.0.0.1:8080/api/v1'), 'y'), '拒绝指向端口 8080');
});

check('6b. assertSafeTarget 对合法目标返回 true', () => {
  eq(assertSafeTarget('http://127.0.0.1:8090/api/v1'), true);
});

check('6c. 没写端口的 http 按 80 处理（不能因为「没写端口」就绕过）', () => {
  // 80 不在禁用列表，但也不是回环问题；这里验的是端口解析正确
  eq(assertSafeTarget('http://127.0.0.1/api/v1'), true);
});

// ---------- 7. 关键回归：这两种写法以前是能跑通的 ----------
check('7. 回归：脚本里把 8089 改成 8080 —— 现在会在启动时就被拦住', () => {
  // 模拟「有人把端口一改就想跑真链路」
  throws(() => resolveSafeBase(['http://127.0.0.1:8080/api/v1'], 't7b-trigger'), '拒绝指向端口 8080');
});

check('7b. 回归：忘了传参数不会静默连到 8080（以前默认值就是它）', () => {
  // 老脚本写的是 const BASE = process.argv[2] || 'http://127.0.0.1:8080/api/v1'
  // 现在没默认值，忘了传直接报错
  throws(() => resolveSafeBase([]), '必须显式传入');
});

console.log(`合计 ${pass + failures.length} 条，失败 ${failures.length}`);
if (failures.length) {
  failures.forEach((f, i) => console.log(`  FAIL ${i + 1}. ${f}`));
  process.exitCode = 1;
}
