/**
 * ⑤ 代码生成「占位模板」文案契约断言（无测试框架，用 esbuild 转译后直接跑）。
 *
 * 跑法：node scripts/codegen-template-contract.test.mjs
 *
 * 为什么要有这份断言：这条文案是产品口径的兜底——「分支是真的，里面的代码还是占位模板」。
 * 一旦有人把 alert 类型改回 success、或把「占位模板」从句首挪到第三行，
 * 用户又会以为自己拿到的是 AI 生成的业务代码。文案位置和措辞属于验收口径，不是措辞偏好。
 */
import { build } from 'esbuild';
import { mkdirSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

// 一切路径都从「脚本自身位置」推导，不用 cwd——否则从仓库根跑就会
// 找不到 `src/utils/...`，报出「失败 1」这种脚本自找的误报。
const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const OUT = join(FRONTEND, 'src', 'utils', 'codegenTemplate.ts');

let failures = 0;
let total = 0;
function check(name, actual, expected) {
  total += 1;
  const a = JSON.stringify(actual);
  const e = JSON.stringify(expected);
  if (a === e) {
    console.log(`OK   ${name}  = ${a}`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  期望 ${e}，实际 ${a}`);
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
function checkStartsWith(name, haystack, prefix) {
  total += 1;
  if (typeof haystack === 'string' && haystack.startsWith(prefix)) {
    console.log(`OK   ${name}  以「${prefix}」开头`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  期望以「${prefix}」开头，实际 ${JSON.stringify(haystack)}`);
  }
}

// 系统临时目录在本机 EPERM（WindowsApps 重定向），改在脚本同级的 .tmp 下建目录。
const dir = join(HERE, '.tmp-codegen-template');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
const outfile = join(dir, 'codegenTemplate.mjs');
try {
  await build({
    entryPoints: [OUT],
    outfile,
    bundle: true,
    format: 'esm',
    logLevel: 'silent',
  });
} catch (e) {
  console.error('esbuild 转译失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(outfile).href);

// ---------- 1. Alert 必须是警示态，且「占位模板」在句首 ----------
const alert = m.codegenTemplateAlert();
check('alert.type 不能是 success', alert.type, 'warning');
checkStartsWith('alert.headline 把「占位模板」放最前', alert.headline, '模式A 提交的是占位模板');

// 技术口径要保留（原来那条 Alert 里写对的部分不能丢）
checkContains('headline 说明是类骨架', alert.headline, '类骨架');
checkContains('headline 说明无业务逻辑', alert.headline, '无业务逻辑');
checkContains('detail 保留分布式锁口径', alert.detail, '需求级分布式锁');
checkContains('detail 保留需求级工作区口径', alert.detail, '需求级工作区');
checkContains('detail 保留代码不持久化口径', alert.detail, '代码不持久化在容器');
// 这条事实必须在 Alert 里出现——但不限定落在 headline 还是 detail：
// 需求是「用户看得到」，不是「必须写在某个字段里」。（断言写窄会把实现自由度也限死。）
checkContains('alert 说明真实落仓尚未上线', `${alert.headline} ${alert.detail}`, '尚未上线');

// ---------- 2. 交互提示要带限定 ----------
const toast = m.codegenModeAToast();
checkContains('模式A toast 带占位模板限定', toast, '占位模板');
checkContains('模式A toast 说明非 AI 生成业务代码', toast, '非 AI 生成业务代码');

// ---------- 3. 面板标识文案与对外口径一致 ----------
check('面板标识文案', m.CODEGEN_TEMPLATE_BADGE_TEXT, '占位模板 · 分支真实推送，代码为类骨架');

// ---------- 4. 两种模式不能混为一谈 ----------
// 模式B 是用户在本地 Agent 生成后登记分支，平台不产出代码，不能套用「平台提交了占位模板」
const alertB = m.codegenTemplateAlert('LOCAL');
check('模式B alert.type', alertB.type, 'info');
checkContains('模式B 说明平台不产出代码', alertB.headline, '平台不产出代码');
total += 1;
if (alertB.headline !== alert.headline) {
  console.log('OK   模式B 与模式A 文案不同（不能混为一谈）');
} else {
  failures += 1;
  console.log('FAIL 模式B 与模式A 文案相同，会把「本地生成」说成「平台占位模板」');
}

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
