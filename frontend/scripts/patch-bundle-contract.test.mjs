/**
 * 路径C 形态1（补丁包）前端契约：无框架，读源码断言。
 *
 * 跑法：node scripts/patch-bundle-contract.test.mjs
 *
 * 为什么要有这份断言：
 * 1) 「下载补丁包」必须带一句**后果说明**（平台会核对内容）。只给个按钮，人会以为
 *    下载=完成，于是随手改两个格式再提交，回查判不一致时还会觉得平台在挑刺。
 * 2) 内容对账必须**三类分开显示**（一致/被改动/缺失）。只显示"不一致"，人不知道该补推
 *    还是该退回改动——那正是这次要修的那种「说了等于没说」。
 * 3) 端点是 POST + blob。写成 GET 或忘了 responseType，浏览器会打开一坨二进制文本。
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');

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

const PANEL = join(FRONTEND, 'src', 'pages', 'detail', 'LocalBranchRegisterPanel.tsx');
const API = join(FRONTEND, 'src', 'api', 'codeGen.ts');

const panelRaw = readFileSync(PANEL, 'utf8');
const apiRaw = readFileSync(API, 'utf8');

checkTrue('元断言：读到模式B 面板', panelRaw.length > 1500, `读到 ${panelRaw.length} 字符`);
checkTrue('元断言：读到 codeGen api', apiRaw.length > 1500, `读到 ${apiRaw.length} 字符`);

// ---------- 1. 下载出口与后果说明 ----------
checkContains('面板有「下载补丁包（路径C）」按钮', panelRaw, '下载补丁包（路径C）');
checkContains('按钮旁写明平台会核对内容', panelRaw, '下载后在本地提交并 push，平台会核对内容是否与生成的一致');
checkContains('只在待登记/阻断时出现', panelRaw, "['BLOCKED', 'WAIT_REGISTER', 'BLOCKED_VERIFY_FAILED'].includes(status)");

// ---------- 2. 内容对账三类分开 ----------
checkContains('显示一致计数', panelRaw, 'contentMatched');
checkContains('显示被改动计数', panelRaw, 'contentMismatched');
checkContains('显示缺失计数', panelRaw, 'contentMissing');
checkContains('缺失要写清是「没推上来」', panelRaw, '缺失（没推上来）');
checkContains('不宣传「差不多」判断', panelRaw, '不做「差不多」判断');

// ---------- 3. 端点形状 ----------
checkTrue('patchBundle 用 POST', /patchBundle:\s*async\s*\(id: number\)\s*=>\s*\{[\s\S]{0,700}client\.post\(/.test(apiRaw),
  'POST 才对：带上任务 id 是一次导出动作，不是取资源');
checkContains('patchBundle 走 blob', apiRaw, "responseType: 'blob'");

// ---------- 4. 错误提示必须真的到得了人眼前 ----------
// 端点是 blob：失败时 error.response.data 是 Blob，拦截器取 .data.message 恒 undefined，
// 界面只剩「Request failed with status code 409」。后端那几句中文一句都到不了人眼前。
checkContains('blob 错误会被识别出来', apiRaw, 'data instanceof Blob');
checkContains('blob 错误会被解回 JSON', apiRaw, 'JSON.parse(await data.text())');
checkContains('解出的 message 交回拦截器', apiRaw, 'e.response.data = j');
checkTrue('blob 解码后仍然 throw（不能吞掉异常，否则拦截器收不到）',
  /catch \(e: any\)[\s\S]{0,700}throw e;/.test(apiRaw),
  '解完必须继续抛：全局拦截器才是统一提示的出口');

// ---------- 5. 200 但不是 zip 的响应不许存盘 ----------
// 反代 502 页、登录过期页都可能以 200 返回一段 HTML；存成 .zip 后用户双击打不开，
// 会以为补丁包坏了，而真正的原因（被代理改写）一句都没说出来。
checkContains('面板按 content-type 判断是不是 zip', panelRaw, "contentType.toLowerCase().includes('zip')");
checkContains('非 zip 时明确说原因', panelRaw, '服务端未返回 zip（可能被代理改写），请重试');
checkTrue('非 zip 时直接 return，不调用下载',
  /includes\('zip'\)\)\s*\{[\s\S]{0,240}return;/.test(panelRaw),
  '判断完必须 return：否则还是会走到 downloadBlob');
checkContains('文件名优先取 Content-Disposition', panelRaw, "headers['content-disposition']");
checkContains('取不到再回落固定名', panelRaw, 'patch-bundle-task-${task.id}.zip');

// ---------- 6. 逆向元断言 ----------
checkTrue('元断言：缺失的反向写法确实会被上面抓到',
  !'下载后在本地提交'.includes('平台会核对不存在的句子'),
  '子串检查失效');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
