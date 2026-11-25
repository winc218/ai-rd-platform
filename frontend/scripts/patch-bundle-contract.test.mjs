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

// ---------- 5.5 ⑤ 已完成时不许再出「暂不能进入 ⑤」的阻断告警 ----------
//
// 真实入口点出来的缺陷（2026-11-25）：同一屏上两个互斥结论并存——
// 左轨 ⑤ = DONE、右栏「当前阶段」= DONE，而阶段内容面板却是
// 「本需求当前还没有关联仓库，暂不能进入 ⑤」。
//
// 根因两处并列，缺一处都不修：
//   (1) CodeGenStagePanel 算出了 stageCompleted，却只传给了 CommitIdentityPreview，没传给本面板；
//   (2) 本面板的 gateBlocked 只看 linkCount === 0，不看「⑤ 是否已经完成」。
//
// 种子数据里 DONE+linkCount=0 是合法的：DataInitializer 的 seedDemoRepoLinks 只给 r1..r4
// 补链，r7/r8 走 passAllAutoLoopStages() 把 ⑤~⑧ 跑完，从没经过 ④ 门禁。
// 所以这不是脏数据，是界面没考虑这种合法组合。
//
// 判据全部落在**接线**上，不钉文案：文案会改，接线断了才是缺陷本体。
const STAGE_PANEL = join(FRONTEND, 'src', 'pages', 'detail', 'CodeGenStagePanel.tsx');
const stagePanelRaw = readFileSync(STAGE_PANEL, 'utf8');

checkTrue('元断言：读到阶段容器面板', stagePanelRaw.length > 800, `读到 ${stagePanelRaw.length} 字符`);

// 5.5a props 里必须有 stageCompleted（否则调用方无从传、面板无从判）
// 锚在函数签名上，不锚在形参的收尾大括号上——实现可以写 `stageCompleted = false`
// 这种默认值（本实现就是这么写的），要求「紧跟 }」会把正确实现判红。
const propsSig = (modePanelRaw.match(/export\s+default\s+function\s+CodeGenModePanel\(([^)]*)\)/) || [])[1] || '';
checkTrue('模式面板的 props 里有 stageCompleted',
  /\bstageCompleted\b/.test(propsSig),
  `实际签名：(${propsSig.trim() || '（找不到函数签名）'})`);

// 5.5b gateBlocked 的定义里必须出现 !stageCompleted（承重条件，不是摆设的 prop）
const gateBlockedDef = (modePanelRaw.match(/const\s+gateBlocked\s*=\s*([^;]+);/) || [])[1] || '';
checkTrue('gateBlocked 的定义里出现 !stageCompleted',
  /!\s*stageCompleted/.test(gateBlockedDef),
  `实际定义：${gateBlockedDef.trim() || '（找不到 const gateBlocked = ...）'}`);

// 5.5c 调用处必须真的把它传下去（prop 有、定义对、但没传 = 静默失效，
// 这正是本次缺陷的形态之一：CodeGenStagePanel 明明算出了 stageCompleted）
checkTrue('阶段容器调用处真的把 stageCompleted 传下去了',
  /<CodeGenModePanel[^>]*stageCompleted=\{stageCompleted\}/.test(stagePanelRaw),
  '调用处没传 —— 面板里 stageCompleted 恒为 undefined，等于没修');

// 5.5d 阻断分支的原文案必须保留给「⑤ 未完成且 linkCount = 0」这一种情况。
// 别整段删掉：那种场景下这句话是对的。
checkTrue('阻断分支的原文案仍保留（⑤ 未完成时才该出现）',
  modePanelRaw.includes('本需求当前还没有关联仓库，暂不能进入 ⑤'),
  '整段删掉了 —— 「⑤ 未完成且无仓库」时用户就没有指路了');

// 5.5e 但这句话不许出现在「⑤ 已完成」的中性说明里。
// 做法：把中性说明那一段切出来，断言里面没有「暂不能进入」。
//
// 切法不锚在**某一种条件写法**上——第一版写死 `stageCompleted && linkCount === 0`，
// 而实现把这个条件提成了具名变量 `stageDoneNoLink`，于是判据因为正确的实现而红。
// （这正是本仓反复踩的那个坑：判据钉的是它想得到的写法，不是语义。）
// 现在两级锚：先找具名变量 `stageDoneNoLinkNote`（推荐写法），
// 找不到再退到内联条件（任何含 stageCompleted 与 linkCount === 0 的三元整段）。
const neutralBlock = (() => {
  const i = modePanelRaw.indexOf('stageDoneNoLinkNote');
  if (i !== -1) {
    // 具名变量：从声明处切到该三元表达式的收尾 `;`
    const declStart = modePanelRaw.lastIndexOf('const ', i);
    const end = modePanelRaw.indexOf(';', i);
    if (declStart !== -1 && end > declStart) return modePanelRaw.slice(declStart, end + 1);
  }
  // 退路：内联条件写法
  const inline = modePanelRaw.search(/stageCompleted\s*&&[^;]{0,120}linkCount\s*===\s*0/);
  if (inline !== -1) {
    const end = modePanelRaw.indexOf(';', inline);
    if (end > inline) return modePanelRaw.slice(inline, end + 1);
  }
  return null;
})();
checkTrue('元断言：⑤ 已完成的中性说明段必须切得到（切不到时下几条是空判）',
  neutralBlock !== null,
  '既找不到具名变量 stageDoneNoLinkNote，也找不到内联的 stageCompleted && linkCount === 0');
checkTrue('⑤ 已完成时那段说明里不许出现「暂不能进入」',
  neutralBlock !== null && !neutralBlock.includes('暂不能进入'),
  neutralBlock === null ? '切不到' : neutralBlock.replace(/\s+/g, ' ').slice(0, 200));

// 5.5f 中性说明必须走灰色、且不出现「阻断」字样（语义对齐 CommitIdentityPreview）
checkTrue('⑤ 已完成的中性说明用灰字（#8a9bb0，与 CommitIdentityPreview 同一支）',
  neutralBlock !== null && /#8a9bb0/.test(neutralBlock),
  neutralBlock === null ? '切不到' : neutralBlock.replace(/\s+/g, ' ').slice(0, 200));
checkTrue('⑤ 已完成的中性说明里不出现「阻断」',
  neutralBlock !== null && !neutralBlock.includes('阻断'),
  neutralBlock === null ? '切不到' : neutralBlock.replace(/\s+/g, ' ').slice(0, 200));

// 5.5g 渲染可读性：破折号必须紧贴前一个汉字，中间不能有空格。
//
// 为什么需要这条（2026-11-25，PM 从真实入口看出）：源码 :132 结尾是「…没有关联仓库」
// （无标点），:133 行首是「——这是历史事实…」。JSX 把这两行之间的换行折叠成一个空格，
// 用户实际看到的是「没有关联仓库 ——这是…」，破折号前后多出一个空格。
//
// 关键：断言必须做**空白归一化**再比。直接 grep『没有关联仓库 ——』在源码里是 0 命中
// （中间是换行，不是空格），那种写法永远绿、结构上不可能失败——正是今天在清的第七种外形。
//
// flat 同时被下一条通用断言复用。
const flat = neutralBlock === null ? null : neutralBlock.replace(/\s+/g, ' ');
const aroundDash = (s) => {
  if (s === null) return '切不到';
  const i = s.indexOf('没有关联仓库');
  return i === -1 ? s.slice(0, 220) : s.slice(Math.max(0, i - 24), i + 72);
};
checkTrue('⑤ 已完成的中性说明里，破折号紧贴「没有关联仓库」（归一化后不许出现空格）',
  neutralBlock !== null && !flat.includes('没有关联仓库 ——'),
  aroundDash(flat));

// 通用版：归一化后不许出现「空白紧跟破折号」。它比上一条更抗改词——
// 上面那条钉的是「没有关联仓库」这个具体词，文案一改就失效；这条钉的是形态。
// 已确认不误伤：这一段里只有 :133 一个破折号，改完后 flat 是「没有关联仓库——这是历史事实」，
// 破折号前无空白，`/\s——/` 不命中。（SystemManage.tsx:651 那种同一行内显式带空格的写法
// 不在 neutralBlock 切片范围内，不受影响。）
checkTrue('⑤ 已完成的中性说明里，任何位置都不许出现「空白 + 破折号」',
  neutralBlock !== null && !/\s——/.test(flat),
  aroundDash(flat));

// ---------- 5.6 正向控制：上面这套读法必须先证明有牙齿 ----------
// 不拿真实代码当活性证据（那就是「改坏了也不红」的老路）。
const G5_SYNTH = {
  goodProps: 'export default function CodeGenModePanel({ ctx, stageCompleted }: { ctx: DetailContext; stageCompleted?: boolean })',
  badProps: 'export default function CodeGenModePanel({ ctx }: { ctx: DetailContext })',
  goodGate: 'const gateBlocked = !scopeUnknown && linkCount === 0 && !stageCompleted;',
  badGate: 'const gateBlocked = !scopeUnknown && linkCount === 0;',
  goodCall: '<CodeGenModePanel ctx={ctx} stageCompleted={stageCompleted} />',
  badCall: '<CodeGenModePanel ctx={ctx} />',
};
checkTrue('正向控制：合法的 props 写法能被认出',
  /\{\s*ctx\s*,\s*stageCompleted\s*\}/.test(G5_SYNTH.goodProps), G5_SYNTH.goodProps);
checkTrue('正向控制：缺 stageCompleted 的 props 会被判红',
  !/\{\s*ctx\s*,\s*stageCompleted\s*\}/.test(G5_SYNTH.badProps)
    && !/\{\s*stageCompleted\s*,\s*ctx\s*\}/.test(G5_SYNTH.badProps), G5_SYNTH.badProps);
checkTrue('正向控制：带 !stageCompleted 的 gateBlocked 能通过',
  /!\s*stageCompleted/.test((G5_SYNTH.goodGate.match(/const\s+gateBlocked\s*=\s*([^;]+);/) || [])[1] || ''),
  G5_SYNTH.goodGate);
checkTrue('正向控制：不带 !stageCompleted 的 gateBlocked 会被判红',
  !/!\s*stageCompleted/.test((G5_SYNTH.badGate.match(/const\s+gateBlocked\s*=\s*([^;]+);/) || [])[1] || ''),
  G5_SYNTH.badGate);
checkTrue('正向控制：传了 stageCompleted 的调用处能通过',
  /<CodeGenModePanel[^>]*stageCompleted=\{stageCompleted\}/.test(G5_SYNTH.goodCall), G5_SYNTH.goodCall);
checkTrue('正向控制：没传的调用处会被判红',
  !/<CodeGenModePanel[^>]*stageCompleted=\{stageCompleted\}/.test(G5_SYNTH.badCall), G5_SYNTH.badCall);

// ---------- 5.7 行为级：把父子的真实算式串起来求值，跑真值表 ----------
//
// 为什么还要这一段（5.5a–5.5f 不够）：
// 前六条只守「接线的形状」——props 有名字、定义里有 `!stageCompleted`、调用处传了。
// 形状对不代表条件对。实测（第一次反向控制）：把父组件里 `stageCompleted` 常置 `false`
// （等价于「永远当作⑤未完成」），62 条依旧全绿，而那 4 条 DONE+linkCount=0 的真实需求
// 会全部退回阻断告警——条件不承重，等于没修。
//
// 第一次写这段时我只对子组件的 gateBlocked 做了抽象求值，枚举的是 stageCompleted 的开方值，
// 所以父组件写死 false 照样绿。**枚举输入而不走真实算式，等于把被测逻辑绕过去了。**
// 现在的做法是两段真求值：
//   ① 从 CodeGenStagePanel 真实源码取 `const stageCompleted = ...;`，用 (codeGenNode.status, hasArtifact) 求值；
//   ② 把①的结果代进 CodeGenModePanel 真实源码的 gateBlocked / stageDoneNoLink。
// 任何一段被写死，真值表就会红。取不到表达式一律 red（元断言），不静默空判。
const pickExprIn = (raw, name) => {
  const m = raw.match(new RegExp('const\\s+' + name + '\\s*=\\s*([^;]+);'));
  return m ? m[1] : null;
};
const stageCompletedExpr = pickExprIn(stagePanelRaw, 'stageCompleted');
const gateExpr = pickExprIn(modePanelRaw, 'gateBlocked');
const stageNoteExpr = pickExprIn(modePanelRaw, 'stageDoneNoLink');

checkTrue('元断言：能切到父组件 stageCompleted 的真实表达式',
  stageCompletedExpr !== null, '找不到 const stageCompleted = ...;');
checkTrue('元断言：能切到 gateBlocked 的真实表达式',
  gateExpr !== null, '找不到 const gateBlocked = ...;');
checkTrue('元断言：能切到 stageDoneNoLink 的真实表达式',
  stageNoteExpr !== null, '找不到 const stageDoneNoLink = ...;');

// 求值器：只把表达式当 5 个入参的函数体，不碰任何外部标识符。
const evalWith = (expr, argNames, args) => {
  // eslint-disable-next-line no-new-func
  return new Function(...argNames, 'return (' + expr + ');')(...args);
};
const computeStageCompleted = ({ nodeStatus, hasArtifact }) =>
  evalWith(stageCompletedExpr, ['codeGenNode', 'hasArtifact'],
    [nodeStatus === null ? null : { status: nodeStatus }, hasArtifact]);

// 真实数据（Chief 2026-11-25 10:58 在 8080 上现跑，8 条需求里 4 条命中 DONE+0）：
//   374812602548225 / 374812601974784 / 374812600967168 / 374812600250368
// 四条形态一致：⑤ 阶段节点 DONE、有产物、linkCount=0、repo-scope 已读到。
const SCEN = {
  doneNoLink: { nodeStatus: 'DONE', hasArtifact: true, scopeUnknown: false, linkCount: 0 },
  notDoneNoLink: { nodeStatus: 'RUNNING', hasArtifact: true, scopeUnknown: false, linkCount: 0 },
  doneWithLink: { nodeStatus: 'DONE', hasArtifact: true, scopeUnknown: false, linkCount: 2 },
  doneNoArtifact: { nodeStatus: 'DONE', hasArtifact: false, scopeUnknown: false, linkCount: 0 },
  scopeUnknownDone: { nodeStatus: 'DONE', hasArtifact: true, scopeUnknown: true, linkCount: 0 },
};
const verdict = (s) => {
  const stageCompleted = computeStageCompleted(s);
  const vars = ['stageCompleted', 'scopeUnknown', 'linkCount'];
  const args = [stageCompleted, s.scopeUnknown, s.linkCount];
  return {
    stageCompleted,
    gateBlocked: gateExpr === null ? null : evalWith(gateExpr, vars, args),
    stageDoneNoLink: stageNoteExpr === null ? null : evalWith(stageNoteExpr, vars, args),
  };
};
const fmt = (s) => JSON.stringify(s);

// 断言 1（承重条件）：⑤ 已完成 + 无仓库，就**不许**阻断。
// 「stageCompleted 常置 false」的变异下这条必然红——那正是 Chief 要的行为级证明。
checkTrue('行为：⑤完成且linkCount=0 时不许阻断（DONE+产物+0 → gateBlocked 必须为 false）',
  gateExpr !== null && verdict(SCEN.doneNoLink).gateBlocked === false,
  `实际 ${JSON.stringify(verdict(SCEN.doneNoLink))}，场景 ${fmt(SCEN.doneNoLink)}`);

// 断言 2：⑤ 已完成 + 无仓库，中性说明必须出现。
checkTrue('行为：⑤完成且linkCount=0 时必须出中性说明（stageDoneNoLink 必须为 true）',
  stageNoteExpr !== null && verdict(SCEN.doneNoLink).stageDoneNoLink === true,
  `实际 ${JSON.stringify(verdict(SCEN.doneNoLink))}，场景 ${fmt(SCEN.doneNoLink)}`);

// 断言 3（不误伤）：⑤ 未完成 + 无仓库，阻断必须还在——原文案要留的理由。
checkTrue('行为：⑤未完成且linkCount=0 时阻断必须保留（gateBlocked 必须为 true）',
  gateExpr !== null && verdict(SCEN.notDoneNoLink).gateBlocked === true,
  `实际 ${JSON.stringify(verdict(SCEN.notDoneNoLink))}，场景 ${fmt(SCEN.notDoneNoLink)}`);

// 断言 4（不误伤）：⑤ 已完成 + 有仓库，中性说明不许出现（有仓库就谈不上"没有关联仓库"）。
checkTrue('行为：⑤完成且linkCount>0 时中性说明不出现（stageDoneNoLink 必须为 false）',
  stageNoteExpr !== null && verdict(SCEN.doneWithLink).stageDoneNoLink === false,
  `实际 ${JSON.stringify(verdict(SCEN.doneWithLink))}，场景 ${fmt(SCEN.doneWithLink)}`);

// 断言 5（承重条件的另一半）：节点 DONE 但**没有产物**不算完成，仍要阻断。
// 这条证明 hasArtifact 也在判据里，不是只看 status。
checkTrue('行为：节点DONE但无产物时仍算未完成、必须阻断（hasArtifact 承重）',
  gateExpr !== null && verdict(SCEN.doneNoArtifact).gateBlocked === true,
  `实际 ${JSON.stringify(verdict(SCEN.doneNoArtifact))}，场景 ${fmt(SCEN.doneNoArtifact)}`);

// 断言 6（不误伤）：scope 未知（接口失败）时不阻断，也不出"没有关联仓库"的说明。
checkTrue('行为：仓库范围未知时不阻断（scopeUnknown=true → gateBlocked 必须为 false）',
  gateExpr !== null && verdict(SCEN.scopeUnknownDone).gateBlocked === false,
  `实际 ${JSON.stringify(verdict(SCEN.scopeUnknownDone))}，场景 ${fmt(SCEN.scopeUnknownDone)}`);
checkTrue('行为：仓库范围未知时不出"没有关联仓库"的说明（stageDoneNoLink 必须为 false）',
  stageNoteExpr !== null && verdict(SCEN.scopeUnknownDone).stageDoneNoLink === false,
  `实际 ${JSON.stringify(verdict(SCEN.scopeUnknownDone))}，场景 ${fmt(SCEN.scopeUnknownDone)}`);

// 断言 7（正向控制的内建版，证明求值器不是恒真）：
// 手工构造"旧写法"（gateBlocked 不看 stageCompleted）在 DONE+0 下必须为 true。
// 它红了才说明断言 1 的取值依赖表达式内容，不是求值器恒返回 false。
const OLD_GATE = '!scopeUnknown && linkCount === 0';
checkTrue('反向控制（内建）：旧写法 gateBlocked 在 DONE+0 下为 true，会被断言 1 抓住',
  evalWith(OLD_GATE, ['scopeUnknown', 'linkCount'], [SCEN.doneNoLink.scopeUnknown, SCEN.doneNoLink.linkCount]) === true,
  '旧写法在 DONE+0 下竟然不是 true —— 求值器可疑');

// 断言 8（元断言，防"表达式退化成字面量"）：
// 父组件的 stageCompleted 必须真的引用了阶段节点状态与产物两个事实。
// 这条与断言 1 是两种不同的抓法：断言 1 抓行为，这条抓"算式里还有没有真事实"。
checkTrue('父组件算式引用阶段节点状态与产物（不是写死的常量）',
  stageCompletedExpr !== null && /status/.test(stageCompletedExpr) && /hasArtifact/.test(stageCompletedExpr),
  `实际表达式：${(stageCompletedExpr || '（切不到）').trim()}`);

// ---------- 6. 逆向元断言 ----------
checkTrue('元断言：缺失的反向写法确实会被上面抓到',
  !'下载后在本地提交'.includes('平台会核对不存在的句子'),
  '子串检查失效');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
