/**
 * 真实调用守门员 —— 会触发真实模型调用的脚本，必须经过这里拿 base URL。
 *
 * ## 为什么要有这个东西
 *
 * 2026-11-14 那天，8080 上跑了 12 轮真实代码生成、烧掉 429,602 token。
 * 起因不是谁想压测，而是「为了排查一个问题再跑一次」—— 跑一次真链路，
 * 只需要把脚本里的端口从一个数字改成另一个数字。成本近乎为零，代价是钱。
 *
 * 所以这里的规矩是：**想跑真链路，必须改代码，不能只改一个字符串。**
 *
 * 具体做三件事：
 *
 * 1. base URL 必须是**显式传入的参数**，没有默认值。忘了传就报错，不会悄悄指向某个实例。
 * 2. 端口写死在 `FORBIDDEN_PORTS` 里的一律拒绝。8080 是真实实例，真实模型配置在那里。
 * 3. host 必须是回环地址。防止有人把参数直接写成内网/线上地址。
 *
 * ## 真要在 8080 上跑怎么办
 *
 * 先去问负责人，拿到明确许可；然后把 `8080` 从这个文件里**删掉**，改完提交，
 * 让别人在 diff 里看得见。这就是「改代码」和「改字符串」的区别：
 * 前者在评审里暴露，后者不会。
 *
 * 反过来，如果哪天真实实例搬到别的端口，同样要把新端口加进来 —— 也是改代码。
 *
 * ## 用法
 *
 * ```js
 * import { resolveSafeBase } from './real-call-guard.mjs';
 *
 * // 用户忘了传参数 → 直接抛，不会默认连到任何地方
 * const base = resolveSafeBase(process.argv.slice(2), 't7b-trigger');
 * // node scripts/t7b-trigger.mjs http://127.0.0.1:8089/api/v1
 * ```
 */

/** 绝对不允许被脚本指向的端口（真实实例 / 真实模型配置所在）。 */
export const FORBIDDEN_PORTS = Object.freeze([8080]);

/** 允许的 host（只认回环，别的都当线上处理）。 */
const LOOPBACK_HOSTS = Object.freeze(['127.0.0.1', 'localhost', '[::1]', '::1']);

/** 报错前缀，方便在日志里一眼看出是谁拦的。 */
const TAG = '[real-call-guard]';

/**
 * 校验并返回一个可以安全用于「会触发真实调用」的 base URL。
 *
 * @param {string[]} argv      通常是 `process.argv.slice(2)`
 * @param {string}   scriptName 调用方脚本名，只用于报错信息
 * @returns {string} 规范化后的 base URL
 * @throws {Error} 未传参数 / 端口被禁 / host 非回环 / 不是合法 URL
 */
export function resolveSafeBase(argv, scriptName = 'unknown') {
  const raw = (argv || []).find((a) => typeof a === 'string' && a.trim() !== '');

  if (!raw) {
    throw new Error(
      `${TAG} ${scriptName}: 必须显式传入 base URL，例如\n`
      + `  node scripts/${scriptName}.mjs http://127.0.0.1:8089/api/v1\n`
      + '这里没有默认值 —— 默认值会让人在不知情的情况下连到真实实例。',
    );
  }

  let url;
  try {
    url = new URL(raw);
  } catch {
    throw new Error(`${TAG} ${scriptName}: ${JSON.stringify(raw)} 不是合法 URL`);
  }

  assertSafeTarget(url, scriptName);
  return url.origin + url.pathname.replace(/\/+$/, '');
}

/**
 * 只做校验，不解析参数。给「base 已经在别处解析好」的脚本用。
 *
 * @param {URL|string} target
 * @param {string} scriptName
 */
export function assertSafeTarget(target, scriptName = 'unknown') {
  const url = target instanceof URL ? target : new URL(String(target));
  const port = portOf(url);
  const host = url.hostname;

  if (!LOOPBACK_HOSTS.includes(host)) {
    throw new Error(
      `${TAG} ${scriptName}: 拒绝非回环 host ${JSON.stringify(host)}。\n`
      + '会触发真实模型调用的脚本只允许指向本机临时实例。',
    );
  }

  if (FORBIDDEN_PORTS.includes(port)) {
    throw new Error(
      `${TAG} ${scriptName}: 拒绝指向端口 ${port}。\n`
      + '那是真实实例，真实模型配置在那里，一次误跑就是真金白银。\n'
      + `确认要在它上面跑，先把 ${port} 从 real-call-guard.mjs 的 FORBIDDEN_PORTS 里删掉并提交 —— `
      + '这样这次放行会出现在 diff 里被人看见，而不是只改一个数字。',
    );
  }

  return true;
}

/** 取端口；URL 没写端口时按协议给默认值。 */
function portOf(url) {
  if (url.port) return Number(url.port);
  return url.protocol === 'https:' ? 443 : 80;
}
