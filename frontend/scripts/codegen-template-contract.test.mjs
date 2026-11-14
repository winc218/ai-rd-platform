/**
 * ⑤ 代码生成「产出归属」文案契约断言（无测试框架，用 esbuild 转译后直接跑）。
 *
 * 跑法：node scripts/codegen-template-contract.test.mjs
 *
 * <p><b>这份断言守护的是「不撒谎」，两个方向都守：</b></p>
 * <ol>
 *   <li><b>不许诬告真代码</b>：后端 `6bd3e41` 之后模式A 走 `aiGateway.fileResults`
 *       按特性故事拿模型产出、经 `ModelArtifactAdapter` 校验后落仓。此时若页面还把
 *       模型写的业务代码标成「占位模板 · 类骨架」，用户会不信真实的部分——比不提示更糟。</li>
 *   <li><b>不许冒充真代码</b>：MOCK 模式下出的仍是演示产物，说成「真实模型生成」
 *       就是 v1.2 验收里判「不通过」的造假风险。</li>
 * </ol>
 *
 * <p>所以文案不能写死任何一种，必须**按后端运行时状态渲染**；而且状态拿不到时
 * 必须老实说「未确认」，不许挑一边猜——猜真实是造假，猜模板是诬告，两种错一样重。</p>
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
function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不该含「${needle}」，实际 ${JSON.stringify(haystack)}`);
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

// ---------- 1. 产出归属的解析：只认后端字段，不推断 ----------
// 真值链分两级（v1.2 契约，2026-11-15 后端定稿）：
//   强证据 · 逐任务：CodeGenTaskVO.skillRunId → GET /api/v1/ai/executions/{id} 读那一条留痕的
//                    aiMode / modelName。这是「这条任务当时到底走的哪个模式」的事实。
//   弱证据 · 阶段兜底：/ai/runtime-status 的顶层 mode + stageSkills[stage=CODE_GENERATE].applied，
//                    语义是「⑤ 阶段**此刻**是否走真实模型」，老任务没有 skillRunId 时用。
// 关键：skillRunId 为 null 表示「本任务没有可用的留痕行」，**不等于「不是 REAL」**
//（MockAiGateway.recordMock 同样写留痕并返回 id，只有它 catch 住 RuntimeException 降级后 runId 才为 null）。
const rMock = m.resolveCodegenProvenance({ mode: 'MOCK' });
check('mode=MOCK → 演示产出', rMock.provenance, 'DEMO');

const rReal = m.resolveCodegenProvenance({ mode: 'REAL', stageApplied: true, model: 'deepseek-flash' });
check('mode=REAL + ⑤ 阶段 applied=true → 真实产出', rReal.provenance, 'REAL');
check('真实态带出模型名（不编造，取后端 model）', rReal.modelName, 'deepseek-flash');

const rStageOff = m.resolveCodegenProvenance({ mode: 'REAL', stageApplied: false });
check('mode=REAL 但 ⑤ 阶段 applied=false → 仍是演示产出', rStageOff.provenance, 'DEMO');

const rStageMissing = m.resolveCodegenProvenance({ mode: 'REAL' });
check('mode=REAL 但拿不到 ⑤ 阶段 applied → 未确认（不臆造）', rStageMissing.provenance, 'UNKNOWN');

check('回包为空 → 未确认', m.resolveCodegenProvenance(null).provenance, 'UNKNOWN');
check('mode 缺失 → 未确认', m.resolveCodegenProvenance({}).provenance, 'UNKNOWN');

const rNoModel = m.resolveCodegenProvenance({ mode: 'REAL', stageApplied: true });
check('真实态但模型名缺失 → 仍判真实，模型名给 null（不拼假名）', rNoModel.modelName, null);

// ---------- 1b. 从 runtime-status 原始回包提取（组件拿到的就是这个结构）----------
// ⑤ 在 stageSkills 里的枚举名是 CODE_GENERATE。取错阶段（比如取 SPEC_REVIEW 的 applied）
// 就会让「③ 走真实、⑤ 走演示」的环境下把演示代码标成真实产出——所以这里必须精确匹配。
const statusReal = {
  mode: 'REAL',
  model: 'deepseek-flash',
  stageSkills: [
    { stage: 'SPEC_REVIEW', order: 3, applied: true },
    { stage: 'CODE_GENERATE', order: 5, applied: true },
    { stage: 'CODE_REVIEW', order: 6, applied: false },
  ],
};
check('从 stageSkills 精确取 ⑤ 的 applied', m.provenanceInputFromStatus(statusReal).stageApplied, true);

const statusMixed = {
  mode: 'REAL',
  model: 'deepseek-flash',
  stageSkills: [
    { stage: 'SPEC_REVIEW', order: 3, applied: true },
    { stage: 'CODE_GENERATE', order: 5, applied: false },
  ],
};
check('⑤ 阶段 applied=false 时不许被其他阶段的 true 顶替', m.provenanceInputFromStatus(statusMixed).stageApplied, false);

const statusNoFive = {
  mode: 'REAL',
  stageSkills: [{ stage: 'SPEC_REVIEW', order: 3, applied: true }],
};
check('stageSkills 里没有 ⑤ → stageApplied 为 null（不拿别的阶段凑）', m.provenanceInputFromStatus(statusNoFive).stageApplied, null);

check('回包为空 → 输入全空', m.provenanceInputFromStatus(null).mode, null);
check('stageSkills 缺失 → stageApplied 为 null', m.provenanceInputFromStatus({ mode: 'REAL' }).stageApplied, null);
check('提取时带出 model', m.provenanceInputFromStatus(statusReal).model, 'deepseek-flash');

// 端到端：原始回包一路走到归属判定
check('端到端 · 真实回包 → REAL', m.resolveCodegenProvenance(m.provenanceInputFromStatus(statusReal)).provenance, 'REAL');
check('端到端 · 混合回包 → DEMO', m.resolveCodegenProvenance(m.provenanceInputFromStatus(statusMixed)).provenance, 'DEMO');
check('端到端 · 缺 ⑤ 阶段 → UNKNOWN', m.resolveCodegenProvenance(m.provenanceInputFromStatus(statusNoFive)).provenance, 'UNKNOWN');

// ---------- 1c. 强证据：skillRunId → 执行留痕（v1.2 契约，2026-11-15）----------
// 这是「这条任务当时到底走的哪个模式」的事实，比 runtime-status 的「阶段此刻状态」强。
// 取的是 CODE_GENERATE 那条：RealAiGateway.fileResults 里 lastMeta.runId() 就是 genRunId
//（AiRunMeta.withReview 只累加 token、不动 runId 字段）。
const taskReal = m.provenanceInputFromTask(998877, { aiMode: 'REAL', modelName: 'deepseek-flash' });
check('留痕 aiMode=REAL → 真实产出', m.resolveCodegenProvenance(taskReal).provenance, 'REAL');
check('真实态模型名取自那条留痕（不是 runtime-status 的 model）', m.resolveCodegenProvenance(taskReal).modelName, 'deepseek-flash');

const taskMock = m.provenanceInputFromTask(998877, { aiMode: 'MOCK', modelName: 'mock-model' });
check('留痕 aiMode=MOCK → 演示产出', m.resolveCodegenProvenance(taskMock).provenance, 'DEMO');
check('演示态不带出 mock-model 当模型名（别让页面显示成真实模型）', m.resolveCodegenProvenance(taskMock).modelName, null);

// 历史留痕 aiMode 为 null（V23 之前的行）——既有口径是按 MOCK 呈现，这里沿用，不猜真实。
check('留痕 aiMode 为 null（历史行）→ 按 MOCK 呈现', m.resolveCodegenProvenance(m.provenanceInputFromTask(1, { aiMode: null })).provenance, 'DEMO');

// **强证据优先于阶段兜底**：任务留痕说 REAL，就算 runtime-status 说⑤此刻走 Mock，也以留痕为准。
// 反过来如果让阶段状态盖住留痕，等于用「现在」的配置改写「当时」的事实。
const bothGiven = {
  skillRunId: 998877,
  execution: { aiMode: 'REAL', modelName: 'deepseek-flash' },
  mode: 'MOCK',
  stageApplied: false,
  model: 'mock-model',
};
check('留痕与阶段状态冲突时以留痕为准（事实优先于配置）', m.resolveCodegenProvenance(bothGiven).provenance, 'REAL');
check('冲突时模型名也取留痕那条', m.resolveCodegenProvenance(bothGiven).modelName, 'deepseek-flash');

// ---------- 1d. 「查得到但还没查」不是「未确认」----------
// skillRunId 有值、留痕详情还在路上 → PENDING（读取中），**绝不能**渲染成「来源未确认」。
// 否则页面会在每次加载时先诬告一次代码，等数据到了再改口。
const pending = m.provenanceInputFromTask(998877, null);
check('skillRunId 有值但留痕未回来 → PENDING（不是 UNKNOWN）', m.resolveCodegenProvenance(pending).provenance, 'PENDING');

// PENDING 必须是独立态：与三种确定态都不同，且文案要在说「正在读」而不是「查不到」。
total += 1;
if (m.resolveCodegenProvenance(pending).provenance !== m.resolveCodegenProvenance(null).provenance) {
  console.log('OK   PENDING 与 UNKNOWN 是两个状态（读取中不等于查不到）');
} else {
  failures += 1;
  console.log('FAIL PENDING 与 UNKNOWN 混为一谈：加载中的任务会被显示成「来源未确认」');
}
checkContains('PENDING 标识说明正在读取', m.codegenBadgeText(m.resolveCodegenProvenance(pending)), '读取');
checkNotContains('PENDING 标识不许说「未确认」', m.codegenBadgeText(m.resolveCodegenProvenance(pending)), '未确认');

// ---------- 1e. 弱证据兜底：只有老任务（skillRunId 为 null）才吃 runtime-status ----------
const legacyReal = {
  skillRunId: null,
  execution: null,
  mode: 'REAL',
  stageApplied: true,
  model: 'deepseek-flash',
};
check('老任务无留痕 → 兜底用阶段状态判真实', m.resolveCodegenProvenance(legacyReal).provenance, 'REAL');

const legacyDemo = { skillRunId: null, execution: null, mode: 'MOCK' };
check('老任务无留痕 → 兜底用阶段状态判演示', m.resolveCodegenProvenance(legacyDemo).provenance, 'DEMO');

// 两边都没有证据才落未确认
check('无留痕且阶段状态也拿不到 → 未确认', m.resolveCodegenProvenance({ skillRunId: null, mode: null }).provenance, 'UNKNOWN');
check('skillRunId 与阶段状态全空 → 未确认', m.resolveCodegenProvenance({}).provenance, 'UNKNOWN');

// ---------- 1f. 留痕拉取失败：不许卡死在「读取中」----------
// PENDING 是「正在读」。读失败了还挂在 PENDING，页面会永远停在「稍后给出结论」——
// 那不是诚实，是把失败藏起来。此时应放弃强证据、退到阶段兜底。
const failedFetch = {
  skillRunId: 998877,
  execution: null,
  executionFailed: true,
  mode: 'MOCK',
};
check('留痕拉取失败 → 不许停在 PENDING，退到阶段兜底', m.resolveCodegenProvenance(failedFetch).provenance, 'DEMO');

const failedFetchNoStage = { skillRunId: 998877, execution: null, executionFailed: true };
check('留痕拉取失败且无阶段状态 → 未确认（不是读取中）', m.resolveCodegenProvenance(failedFetchNoStage).provenance, 'UNKNOWN');

// 拉取失败但有阶段状态说真实 → 用阶段兜底判真实，且 basis 必须是 STAGE
// （措辞要说「当前阶段」，不许因为摸到过 skillRunId 就说成逐任务事实）。
const failedFetchReal = {
  skillRunId: 998877,
  execution: null,
  executionFailed: true,
  mode: 'REAL',
  stageApplied: true,
  model: 'deepseek-flash',
};
check('留痕拉取失败但有阶段真实状态 → 判真实', m.resolveCodegenProvenance(failedFetchReal).provenance, 'REAL');
check('留痕拉取失败时 basis 退回 STAGE（措辞不能说成本任务事实）', m.resolveCodegenProvenance(failedFetchReal).basis, 'STAGE');

// ---------- 2. 真实态：不许诬告真代码（本次改造的起因）----------
const realAlert = m.codegenTemplateAlert('PLATFORM', rReal);
checkNotContains('真实态 headline 不许出现「占位模板」', realAlert.headline, '占位模板');
checkNotContains('真实态 headline 不许出现「类骨架」', realAlert.headline, '类骨架');
checkNotContains('真实态 detail 不许出现「占位模板」', realAlert.detail, '占位模板');
checkNotContains('真实态 detail 不许出现「尚未上线」', realAlert.detail, '尚未上线');
checkContains('真实态 headline 说明是真实模型产出', realAlert.headline, '真实模型');

const realBadge = m.codegenBadgeText(rReal);
checkNotContains('真实态面板标识不许出现「占位模板」', realBadge, '占位模板');
checkNotContains('真实态面板标识不许出现「类骨架」', realBadge, '类骨架');
checkContains('真实态面板标识带出模型名', realBadge, 'deepseek-flash');

const realToast = m.codegenModeAToast(rReal);
checkNotContains('真实态 toast 不许出现「占位模板」', realToast, '占位模板');
checkNotContains('真实态 toast 不许说「非 AI 生成业务代码」', realToast, '非 AI 生成业务代码');

// 模型名缺失时也不许编造
const realBadgeNoModel = m.codegenBadgeText(rNoModel);
checkNotContains('模型名缺失时不拼假模型名', realBadgeNoModel, 'null');
checkNotContains('模型名缺失时不拼假模型名（undefined）', realBadgeNoModel, 'undefined');

// ---------- 3. 演示态：不许冒充真实 ----------
const demoAlert = m.codegenTemplateAlert('PLATFORM', rMock);
check('演示态必须是警示态', demoAlert.type, 'warning');
checkContains('演示态 headline 点名演示生成器', demoAlert.headline, '演示生成器');
checkNotContains('演示态 headline 不许自称真实 AI', demoAlert.headline, '真实 AI');
checkContains('演示态 detail 说清代码不是模型写的', `${demoAlert.headline} ${demoAlert.detail}`, '不是真实模型');
const demoBadge = m.codegenBadgeText(rMock);
checkContains('演示态面板标识标明演示', demoBadge, '演示');
const demoToast = m.codegenModeAToast(rMock);
checkContains('演示态 toast 带演示限定', demoToast, '演示');
// 断言拦的是「肯定式宣称」而不是「出现真实模型四个字」：
// 「非真实模型生成的业务代码」是免责句，把它一起拦掉就会逼实现删掉该说的否定，
// 反而更容易被误读成真实产出。所以精确到真实态那句 claim 的句式。
checkNotContains('演示态 toast 不许肯定式宣称真实产出', demoToast, '代码由真实模型产出');

// ---------- 4. 未确认态：两边都不许靠 ----------
const unknownAlert = m.codegenTemplateAlert('PLATFORM', rStageMissing);
check('未确认态必须是警示态', unknownAlert.type, 'warning');
checkContains('未确认态 headline 明说没确认', unknownAlert.headline, '未能确认');
checkNotContains('未确认态不许说「占位模板」', unknownAlert.headline, '占位模板');
checkNotContains('未确认态不许说「类骨架」', unknownAlert.headline, '类骨架');
// 同上：不许肯定式宣称。「无法判断这次是真实模型产出还是演示产物」是在说判断不了，
// 把它拦掉就等于禁止实现承认自己的不确定，方向反了。
checkNotContains('未确认态不许肯定式宣称真实产出', unknownAlert.headline, '代码由真实模型产出');
// 但「提到真实模型」时，句子里必须同时有表示不确定/否定的词，否则那四个字就是在下结论。
total += 1;
const hedgeWords = ['未能确认', '无法判断', '拿不到', '不是', '非'];
if (!unknownAlert.headline.includes('真实模型') || hedgeWords.some((w) => unknownAlert.headline.includes(w))) {
  console.log('OK   未确认态提到「真实模型」时带上了不确定表述');
} else {
  failures += 1;
  console.log(`FAIL 未确认态提到了「真实模型」却没带任何不确定表述，读起来像在下结论：${JSON.stringify(unknownAlert.headline)}`);
}

// 漏传 provenance 时走未确认，不许默认成任何一种断言（安全默认）
const defaultAlert = m.codegenTemplateAlert('PLATFORM');
check('漏传 provenance 走未确认（不是占位也不是真实）', defaultAlert.headline, unknownAlert.headline);
const defaultBadge = m.codegenBadgeText();
check('漏传 provenance 的标识等于未确认态', defaultBadge, m.codegenBadgeText(rStageMissing));

// ---------- 4b. 读取中（PENDING）：说「正在读」，不许说成「查不到」 ----------
// 这一态是为了「查得到但还没查」不显示成「来源未确认」——那会在每次加载时先诬告一次。
const rPending = m.resolveCodegenProvenance(pending);
const pendingAlert = m.codegenTemplateAlert('PLATFORM', rPending);
check('读取中不是警示态（还没出结论，不该报警）', pendingAlert.type, 'info');
checkNotContains('读取中 headline 不许说「未能确认」', pendingAlert.headline, '未能确认');
checkNotContains('读取中 headline 不许出现「占位模板」', pendingAlert.headline, '占位模板');
total += 1;
if (pendingAlert.headline !== unknownAlert.headline) {
  console.log('OK   读取中与未确认是两套文案（用户能分出「正在查」和「查不到」）');
} else {
  failures += 1;
  console.log('FAIL 读取中与未确认共用一套文案，加载中会显示成「来源未确认」');
}
checkContains('读取中 detail 指向留痕', pendingAlert.detail, '留痕');

// 读取中的标识与三种确定态都不同
const allBadges = [m.codegenBadgeText(rReal), m.codegenBadgeText(rMock), m.codegenBadgeText(rStageMissing)];
total += 1;
if (!allBadges.includes(m.codegenBadgeText(rPending))) {
  console.log('OK   读取中标识与三种确定态都不同');
} else {
  failures += 1;
  console.log('FAIL 读取中标识与某个确定态重复，界面分不出来');
}

// 技术口径在读取中态也要保留（不能因为「还没结论」就把既有的正确说明删掉）
total += 1;
if (pendingAlert.detail.includes('需求级分布式锁') && pendingAlert.detail.includes('需求级工作区')) {
  console.log('OK   读取中态保留技术口径');
} else {
  failures += 1;
  console.log(`FAIL 读取中态丢了技术口径：${JSON.stringify(pendingAlert.detail)}`);
}

// ---------- 4c. 强证据与弱证据的措辞边界 ----------
// 留痕态（事实）可以说「本任务」；纯阶段兜底态只能说「当前」——不许把阶段状态说成逐任务事实。
const realFromTask = m.codegenTemplateAlert('PLATFORM', m.resolveCodegenProvenance(taskReal));
checkContains('留痕真实态可以说「本任务」（这是事实）', realFromTask.headline, '本任务');
const realFromStage = m.codegenTemplateAlert('PLATFORM', rReal);
checkNotContains('纯阶段兜底态不许说「本任务」（那是配置不是事实）', realFromStage.headline, '本任务');
checkContains('纯阶段兜底态用「当前阶段」表述', realFromStage.headline, '当前');

// 三种态的标识必须互不相同（否则界面上分不出来）
const badges = [m.codegenBadgeText(rReal), m.codegenBadgeText(rMock), m.codegenBadgeText(rStageMissing)];
total += 1;
if (new Set(badges).size === 3) {
  console.log(`OK   三种态的面板标识互不相同：${JSON.stringify(badges)}`);
} else {
  failures += 1;
  console.log(`FAIL 三种态的面板标识有重复，界面分不出真实/演示/未确认：${JSON.stringify(badges)}`);
}

// ---------- 5. 技术口径要保留，不能借这次改造一起删掉 ----------
for (const [label, r] of [['真实态', rReal], ['演示态', rMock], ['未确认态', rStageMissing], ['读取中', rPending]]) {
  const a = m.codegenTemplateAlert('PLATFORM', r);
  const all = `${a.headline} ${a.detail}`;
  checkContains(`${label} 保留需求级分布式锁口径`, all, '需求级分布式锁');
  checkContains(`${label} 保留需求级工作区口径`, all, '需求级工作区');
  checkContains(`${label} 保留代码不持久化口径`, all, '代码不持久化在容器');
  checkNotContains(`${label} 不许出现后端内部术语 template-local`, all, 'template-local');
  checkNotContains(`${label} 不许出现过期事实「尚未上线」`, all, '尚未上线');
}

// ---------- 6. 模式B 不受影响，且不许与模式A 混为一谈 ----------
const b1 = m.codegenTemplateAlert('LOCAL', rReal);
const b2 = m.codegenTemplateAlert('LOCAL', rMock);
const b3 = m.codegenTemplateAlert('LOCAL', rStageMissing);
check('模式B 恒为 info', b1.type, 'info');
check('模式B 与产出归属无关（真实态文案相同）', b1.headline, b2.headline);
check('模式B 与产出归属无关（未确认态文案相同）', b1.headline, b3.headline);
checkContains('模式B 说明平台不产出代码', b1.headline, '平台不产出代码');
total += 1;
if (b1.headline !== realAlert.headline) {
  console.log('OK   模式B 与模式A 文案不同（不能把「本地生成」说成「平台产出」）');
} else {
  failures += 1;
  console.log('FAIL 模式B 与模式A 文案相同，会把「本地生成」说成「平台产出」');
}

// ---------- 7. 写死的老常量必须删掉，不能留着当第二个真值 ----------
check('旧的写死标识常量已删除', m.CODEGEN_TEMPLATE_BADGE_TEXT, undefined);

// ---------- 8. 模式选择卡（ModeRadios）的描述同样不许写死 ----------
// 选择模式是用户看到的第一句话。这里若还写「提交的是占位模板」，
// 用户会在按下按钮之前就被告知「代码不是你写的」——和前六处同一个错误。
const descReal = m.codegenModeADescription(rReal);
checkNotContains('选择卡真实态不许出现「占位模板」', descReal, '占位模板');
checkNotContains('选择卡真实态不许出现「类骨架」', descReal, '类骨架');
checkContains('选择卡真实态说明代码由模型产出', descReal, '真实模型');

const descDemo = m.codegenModeADescription(rMock);
checkContains('选择卡演示态点名演示生成器', descDemo, '演示生成器');
checkNotContains('选择卡演示态不许肯定式宣称真实产出', descDemo, '代码由真实模型产出');

const descUnknown = m.codegenModeADescription(rStageMissing);
checkContains('选择卡未确认态明说没确认', descUnknown, '未能确认');
checkNotContains('选择卡未确认态不许出现「占位模板」', descUnknown, '占位模板');
checkNotContains('选择卡未确认态不许肯定式宣称真实产出', descUnknown, '代码由真实模型产出');

// 三态描述必须互不相同，否则用户分不出这次会拿到什么
const descs = [descReal, descDemo, descUnknown];
total += 1;
if (new Set(descs).size === 3) {
  console.log('OK   选择卡三态描述互不相同');
} else {
  failures += 1;
  console.log(`FAIL 选择卡三态描述有重复：${JSON.stringify(descs)}`);
}

// 三种态都要保留「分支是真实的」这个既有正确口径（别把对的部分一起删掉）
for (const [label, r] of [['真实态', rReal], ['演示态', rMock], ['未确认态', rStageMissing]]) {
  checkContains(`选择卡${label}保留分支真实口径`, m.codegenModeADescription(r), '分支、MR');
}

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
