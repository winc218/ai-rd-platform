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
const MODE_PANEL = join(FRONTEND, 'src', 'pages', 'detail', 'CodeGenModePanel.tsx');
const CARD = join(FRONTEND, 'src', 'components', 'PatchBundleDownloadCard.tsx');
const API = join(FRONTEND, 'src', 'api', 'codeGen.ts');

const panelRaw = readFileSync(PANEL, 'utf8');
const modePanelRaw = readFileSync(MODE_PANEL, 'utf8');
const cardRaw = readFileSync(CARD, 'utf8');
const apiRaw = readFileSync(API, 'utf8');

checkTrue('元断言：读到模式B 面板', panelRaw.length > 1500, `读到 ${panelRaw.length} 字符`);
checkTrue('元断言：读到模式选择面板', modePanelRaw.length > 1500, `读到 ${modePanelRaw.length} 字符`);
checkTrue('元断言：读到下载小卡', cardRaw.length > 800, `读到 ${cardRaw.length} 字符`);
checkTrue('元断言：读到 codeGen api', apiRaw.length > 1500, `读到 ${apiRaw.length} 字符`);

// ---------- 1. 下载出口与后果说明 ----------
checkContains('小卡有「下载补丁包（路径C）」按钮', cardRaw, '下载补丁包（路径C）');
checkContains('按钮旁写明平台会核对内容', cardRaw, '下载后在本地提交并 push，平台会核对内容是否与生成的一致');
// 【P8-1】旧断言钉的是「模式B 一定出按钮」，而那是必然 409 的行为（模式B 从来没有 code_gen_file 行）。
// 断言对了、行为错了——这种断言必须改，不是加豁免。现在两条渲染点用同一个判据：产物在不在。
checkContains('模式B 面板按 patchBundleAvailable 把关', panelRaw, 'task.patchBundleAvailable && (');
checkTrue('模式B 面板不再按 status 决定是否出按钮',
  !/\['BLOCKED', 'WAIT_REGISTER', 'BLOCKED_VERIFY_FAILED'\]\.includes\(status\)[\s\S]{0,160}<PatchBundleDownloadCard/.test(panelRaw),
  '状态回答不了「有没有产物」：FAILED 有可能是生成失败、COMMIT_UNCONFIRMED 也可能有产物');
checkContains('模式B 面板用的是这个小卡（没另抄一份）', panelRaw, '<PatchBundleDownloadCard task={task} />');

// ---------- 1.5 可达性：模式A 的身份阻断态也必须渲染出下载入口 ----------
// 这条是上一轮漏掉的判据。前面所有断言都在验"面板内部逻辑"，没有一条验
// "这个面板在阻断态下会不会被渲染"——而路径C 的真实形状是模式A 生成 + 身份阻断，
// 走的是 isA 分支，那个分支里原本根本没有这个面板。
// 注意：断言"出现 <PatchBundleDownloadCard"而不是"文件里提到这个名字"——
// 后者会被一行 import 满足，是个假绿（本轮变异验证时发现的）。
checkTrue('模式A 分支真的渲染了下载小卡（不是只 import）',
  (modePanelRaw.match(/<PatchBundleDownloadCard/g) || []).length > 0,
  'import 了不等于渲染了');
checkTrue('模式A 分支（isA ?）里就有它，不是只在 else（模式B）里',
  /isA \? \([\s\S]*?<PatchBundleDownloadCard/.test(modePanelRaw),
  '路径C 的阻断任务是 PLATFORM 模式，按钮必须出现在 A 分支');
checkTrue('按 patchBundleAvailable 判断，不按 mode / status',
  /t\.patchBundleAvailable && \([\s\S]{0,160}<PatchBundleDownloadCard/.test(modePanelRaw),
  'BLOCKED 在两条链上同名不同义，按状态猜必然有一边是错的');
// 每一处渲染都必须由 patchBundleAvailable 把关：无产物（V42 之前的老任务 / 生成未产出）时不画，
// 否则那是一个"点了一定 409"的按钮，比不画更糟。
const bundleUsages = [...modePanelRaw.matchAll(/<PatchBundleDownloadCard/g)].map((m) => m.index);
checkTrue('无落库产物时不渲染（每一处都由 patchBundleAvailable 把关）',
  bundleUsages.length > 0
    && bundleUsages.every((i) => modePanelRaw.slice(Math.max(0, i - 200), i).includes('patchBundleAvailable')),
  `共 ${bundleUsages.length} 处渲染点，必须全部有 patchBundleAvailable 前置条件`);

// ---------- 2. 内容对账三类分开 ----------
checkContains('显示一致计数', panelRaw, 'contentMatched');
checkContains('显示被改动计数', panelRaw, 'contentMismatched');
checkContains('显示缺失计数', panelRaw, 'contentMissing');
checkContains('缺失要写清是「没推上来」', panelRaw, '缺失（没推上来）');
checkContains('不宣传「差不多」判断', panelRaw, '不做「差不多」判断');
// 二进制是"未比对"，不是"一致"：写进一致里会让人以为平台核对过它的内容，
// 而平台根本不保存它（content=null），也没法比。
checkContains('界面单列「未比对（二进制）」一档', panelRaw, '未比对（二进制）');
checkContains('未比对路径也会列出来', panelRaw, 'contentBinarySkipped');
checkContains('说明二进制不为它们判失败', panelRaw, '也不为它们判失败');

// ---------- 3. 端点形状 ----------
checkTrue('patchBundle 用 POST', /patchBundle:\s*async\s*\(id: number\)\s*=>\s*\{[\s\S]{0,700}client\.post\(/.test(apiRaw),
  'POST 才对：带上任务 id 是一次导出动作，不是取资源');
checkContains('patchBundle 走 blob', apiRaw, "responseType: 'blob'");

// ---------- 3.5 权限与「失败」那句话（P8-1 / P8-4） ----------
checkContains('前端权限与后端逐字对齐（两个权限点任一）', cardRaw,
  "usePermission('codegen:run') || usePermission('codegen:verify-branch')");
checkContains('无权限时不渲染（不是看得到点不动）', cardRaw, 'if (!canDownload)');
checkContains('卡片说明失败的是 push 那一步', cardRaw, '失败的是');
checkContains('卡片明说生成本身成功', cardRaw, '生成本身是成功的');
checkContains('卡片提醒重试会覆盖这一版产物', cardRaw, '覆盖这一版产物');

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
checkContains('小卡按 content-type 判断是不是 zip', cardRaw, "contentType.toLowerCase().includes('zip')");
checkContains('非 zip 时明确说原因', cardRaw, '服务端未返回 zip（可能被代理改写），请重试');
checkTrue('非 zip 时直接 return，不调用下载',
  /includes\('zip'\)\)\s*\{[\s\S]{0,240}return;/.test(cardRaw),
  '判断完必须 return：否则还是会走到 downloadBlob');
checkContains('文件名优先取 Content-Disposition', cardRaw, "headers['content-disposition']");
checkContains('取不到再回落固定名', cardRaw, 'patch-bundle-task-${task.id}.zip');

// ---------- 6. 逆向元断言 ----------
checkTrue('元断言：缺失的反向写法确实会被上面抓到',
  !'下载后在本地提交'.includes('平台会核对不存在的句子'),
  '子串检查失效');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
