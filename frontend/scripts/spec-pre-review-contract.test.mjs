/**
 * ③ 需规预评审「AI 意见 + 人工拍板」双块呈现的契约断言（无测试框架，esbuild 转译后直接跑）。
 *
 * 跑法：node scripts/spec-pre-review-contract.test.mjs
 *
 * 为什么要有这份断言（产品硬判据，不是措辞偏好）：
 * `docs/product/v1.2-AI真实接入验收口径.md` §5.2 第 3 条 + §7 DoD 第 7 条写明——
 * 「该阶段页面必须同时呈现『AI 预评审意见』与『人工确认动作』两块，
 *   不允许把 AI 预评审渲染成『已评审过去』；人工未点确认前，阶段状态不得是已通过」。
 *
 * 所以这里守三件事：
 * 1. AI 的结论必须被标注成「AI 预评审意见」，且**永远**附带「人工拍板」的归属说明；
 * 2. 任何文案里都不许出现「已评审通过 / 评审通过 / 已通过」这类把建议说成结论的词；
 * 3. aiMode 不是 REAL 时必须自报是演示产出（沿用 AiModeBadge 口径，不新造词）。
 */
import { build } from 'esbuild';
import { mkdirSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

// 路径全部从脚本自身位置推导，不依赖 cwd（从仓库根跑也不会误报）
const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const ENTRY = join(FRONTEND, 'src', 'utils', 'specPreReview.ts');

let failures = 0;
let total = 0;
function ok(name) {
  total += 1;
  console.log(`OK   ${name}`);
}
function fail(name, detail) {
  total += 1;
  failures += 1;
  console.log(`FAIL ${name}  ${detail}`);
}
function check(name, actual, expected) {
  const a = JSON.stringify(actual);
  const e = JSON.stringify(expected);
  if (a === e) ok(`${name} = ${a}`);
  else fail(name, `期望 ${e}，实际 ${a}`);
}
function checkContains(name, haystack, needle) {
  if (typeof haystack === 'string' && haystack.includes(needle)) ok(`${name} 含「${needle}」`);
  else fail(name, `期望含「${needle}」，实际 ${JSON.stringify(haystack)}`);
}
function checkNotContains(name, haystack, needle) {
  if (typeof haystack === 'string' && !haystack.includes(needle)) ok(`${name} 不含「${needle}」`);
  else fail(name, `不得含「${needle}」，实际 ${JSON.stringify(haystack)}`);
}
function checkTrue(name, cond, detail) {
  if (cond) ok(name);
  else fail(name, detail || '条件不成立');
}

const dir = join(HERE, '.tmp-spec-pre-review');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
const outfile = join(dir, 'specPreReview.mjs');
try {
  await build({ entryPoints: [ENTRY], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
} catch (e) {
  console.error('esbuild 转译失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(outfile).href);

/** 真实模式下的后端回包形状（取自 SpecDocService.preReview 的 vo）。 */
const REAL_RESP = {
  requirementId: 1,
  specVersion: 3,
  aiMode: 'REAL',
  needsHumanConfirm: false,
  parseLevel: 1,
  finalDecisionBy: 'HUMAN',
  score: '58',
  decision: 'REJECT',
  issues: ['P0 缺少异常场景的验收标准', 'P1 未说明并发下的数据一致性'],
  suggestions: ['补充超时与回滚的验收语句'],
  summary: '整体框架完整，但异常路径缺失，建议补充后再评审。',
  signature: {
    aiMode: 'REAL',
    modelName: 'deepseek-v4.1-flash',
    latencyMs: 16000,
    promptTokens: 781,
    completionTokens: 2428,
    skillCode: 'spec_review',
    skillVersion: '1.0.0',
    generatedAt: '2026-11-14T21:03:11Z',
  },
};

/** 演示模式回包：aiMode=MOCK，其余字段结构一致。 */
const MOCK_RESP = {
  ...REAL_RESP,
  aiMode: 'MOCK',
  score: '85',
  decision: 'PASS',
  issues: [],
  suggestions: [],
  summary: '演示生成器的固定意见。',
  signature: {
    aiMode: 'MOCK',
    modelName: 'mock-model',
    latencyMs: 12,
    promptTokens: null,
    completionTokens: null,
    skillCode: 'spec_review',
    skillVersion: '1.0.0',
    generatedAt: '2026-11-14T21:03:11Z',
  },
};

// ---------- 1. 真实模式：结论、分数、问题、人工拍板归属 ----------
const real = m.normalizePreReview(REAL_RESP);
check('real.aiMode 原样透传', real.aiMode, 'REAL');
check('real.isDemo 为 false', real.isDemo, false);
check('real.score 归一成数字 58', real.score, 58);
checkTrue('real.decisionLabel 是中文（不是裸枚举 REJECT）', real.decisionLabel !== 'REJECT',
  `实际 ${JSON.stringify(real.decisionLabel)}`);
check('real.issues 逐条保留', real.issues.length, 2);
checkContains('real.issues[0] 原样保留级别前缀', real.issues[0], 'P0');
check('real.modelName 取自 signature', real.modelName, 'deepseek-v4.1-flash');

// ---------- 2. 硬判据：永远不把 AI 意见说成「已通过」 ----------
check('real.finalDecisionByHuman 为 true（finalDecisionBy=HUMAN）', real.finalDecisionByHuman, true);
checkContains('real.title 自称「AI 预评审意见」', real.title, 'AI 预评审意见');
checkContains('real.finalDecisionLabel 说明拍板归人', real.finalDecisionLabel, '人工');
checkContains('real.humanActionHint 指向人工确认动作', real.humanActionHint, '人工');
checkContains('real.humanActionHint 提到确认入口', real.humanActionHint, '确认');

// 全量文案（标题 + 结论 + 归属 + 提示）都不许出现「已评审通过」类说法
const realAllText = [real.title, real.decisionLabel, real.finalDecisionLabel,
  real.humanActionHint, real.summary || '', real.signatureText].join(' ');
for (const forbidden of m.PRE_REVIEW_FORBIDDEN_PHRASES) {
  checkNotContains(`real 全量文案不含「${forbidden}」`, realAllText, forbidden);
}

// ---------- 3. 演示模式必须自报家门（沿用 AiModeBadge 口径） ----------
const mock = m.normalizePreReview(MOCK_RESP);
check('mock.aiMode 原样透传', mock.aiMode, 'MOCK');
check('mock.isDemo 为 true', mock.isDemo, true);
checkContains('mock.badgeMode 落到 AiModeBadge 的 MOCK 档', mock.badgeMode, 'MOCK');
checkContains('mock 文案自报演示产出', mock.demoNote, '演示');

// ---------- 4. 空问题清单不许留白 ----------
check('issues 为空时给空态文案', mock.emptyIssuesText.length > 0, true);
check('issues 非空时不出现空态文案', real.emptyIssuesText, '');

// ---------- 5. needsHumanConfirm（L4/L5 降级）要说清「确认前要做什么」 ----------
const degraded = m.normalizePreReview({ ...REAL_RESP, needsHumanConfirm: true, parseLevel: 5 });
check('degraded.needsHumanConfirm 为 true', degraded.needsHumanConfirm, true);
checkTrue('degraded 有专门提示（非空）', degraded.humanConfirmNote.length > 0);
checkContains('degraded 提示里点名「已人工复核」', degraded.humanConfirmNote, '已人工复核');
const normal = m.normalizePreReview({ ...REAL_RESP, needsHumanConfirm: false });
check('无降级时不出该提示', normal.humanConfirmNote, '');

// ---------- 6. 请求侧：必须用户主动触发，且提示耗时代价 ----------
checkContains('按钮文案提示耗时', m.PRE_REVIEW_TRIGGER_LABEL, '秒');
const reqBody = m.buildPreReviewRequest();
check('预评审请求不带任何越权字段（只读）', Object.keys(reqBody).length, 0);

// ---------- 7. 空回包/坏回包不许崩 ----------
const empty = m.normalizePreReview(null);
check('null 回包 → aiMode 退化为 UNKNOWN', empty.aiMode, 'UNKNOWN');
check('null 回包 → isDemo 为 true（不确定时不许宣称真实）', empty.isDemo, true);
checkTrue('null 回包 → 仍给出结论占位而不是空白', empty.decisionLabel.length > 0);
check('null 回包 → issues 为空数组', empty.issues.length, 0);

const noScore = m.normalizePreReview({ ...REAL_RESP, score: undefined });
check('score 缺失 → null（不显示成 0）', noScore.score, null);
const weirdScore = m.normalizePreReview({ ...REAL_RESP, score: '六十八' });
check('score 非数字 → null（不编造）', weirdScore.score, null);

// ---------- 8. 签名字面量：真实模式五要素缺一不藏 ----------
const realSig = m.normalizePreReview(REAL_RESP).signatureText;
checkContains('签名含模型名', realSig, 'deepseek-v4.1-flash');
checkContains('签名含耗时（秒）', realSig, '16.0s');
checkContains('签名含 token', realSig, '781');
const mockSig = m.normalizePreReview(MOCK_RESP).signatureText;
checkContains('演示态签名不伪装真实五要素', mockSig, '演示');

// ---------- 9. 真机回放：后端下发的是自由文本结论，不是 PASS/REJECT 枚举 ----------
// 2026-11-15 真机实测（需求 371125834747904，REAL，10.7s）后端原样回包：
//   decision: "不通过，需修改后重新评审"   score: "50"
// 原因：SpecReviewDraft.decision 是 String，来自模型输出的自由文本（SpecReviewDraftDeserializer
// 的 decisionOf 只做 textOf，不做枚举映射）。前端若只按 PASS/REJECT 查表，真实结论会被
// 吞成「AI 未给出明确结论」，方向刚好反了——模型给了明确结论，页面却说没给。
const REAL_LIVE_RESP = {
  ...REAL_RESP,
  score: '50',
  decision: '不通过，需修改后重新评审',
  issues: ['缺少业务规则与流程节点定义'],
  suggestions: ['补充状态机与字段清单'],
  summary: '本轮为第0轮人工评审。上游需求正文信息量极少……',
};
const live = m.normalizePreReview(REAL_LIVE_RESP);
checkTrue('真机自由文本结论 → 必须原样透出，不得吞成「未给出明确结论」',
  live.decisionLabel !== 'AI 未给出明确结论（请人工判断）',
  `实际 ${JSON.stringify(live.decisionLabel)}`);
checkContains('真机结论文案保留模型原意（不通过）', live.decisionLabel, '不通过');
checkContains('真机结论仍标注待人工拍板', live.decisionLabel, '人工');

// 真机回包里 score 是字符串 '50'，必须照样归一成数字（既有用例只覆盖了 '58'）
check('真机 score "50" → 数字 50', live.score, 50);

// 任意未知结论文本都不许丢：它是模型说的话，前端无权改写或吞掉
const freeText = m.normalizePreReview({ ...REAL_RESP, decision: '建议补充后复审' });
checkContains('自由文本结论原样保留', freeText.decisionLabel, '建议补充后复审');

// 模型没给结论时仍要有占位（既有的 null 回包用例之外，补 decision 为空串的场景）
const noDecision = m.normalizePreReview({ ...REAL_RESP, decision: '' });
checkContains('decision 为空串 → 仍给占位，不留白', noDecision.decisionLabel, '人工');

// Mock 网关给的是 "人工拍板"（MockAiGateway.java:110-114），也不在枚举表里，同样不许吞
const mockLive = m.normalizePreReview({ ...MOCK_RESP, decision: '人工拍板' });
checkContains('Mock 的「人工拍板」结论原样透出', mockLive.decisionLabel, '人工拍板');

// 方向性守卫：结论文案的「建议/不通过/通过」倾向必须能被看出来，不能一律糊成同一句
const passLike = m.normalizePreReview({ ...REAL_RESP, decision: 'PASS' });
const rejectLike = m.normalizePreReview({ ...REAL_RESP, decision: 'REJECT' });
checkTrue('通过类结论与打回类结论文案不同',
  passLike.decisionLabel !== rejectLike.decisionLabel,
  `两者都是 ${JSON.stringify(passLike.decisionLabel)}`);

// ---------- 10. 结论标签配色（tone）不许替模型改口 ----------
// 第 9 组只守住了「文案不吞字」。文案对了、颜色错了，用户读文字对、看颜色错，两处互相打脸，
// 而颜色是页面自己加的判断——它比文案更容易替模型改口。
//
// 根因（2026-11-15 Chief 实测）：原 NEGATIVE_HINTS 里混进了「重新评审 / 重新提交 / 复审 /
// 补充后 / 待补充」这五个**过程词**。它们说的是「流程还没走完」，不是「结论没通过」。
// 判定又是「先查负向、命中即 reject」，于是「复审通过」被「复审」拖成红色打回色。
const TONE_CASES = [
  // 真机原话：结论就是打回，必须红
  ['不通过，需修改后重新评审', 'reject'],
  // 下面四条是同句内先出现过程词/条件词、结论其实是「通过」，必须绿
  ['复审通过，可以进入开发', 'pass'],
  ['补充后重新评审通过', 'pass'],
  ['需修改后通过', 'pass'],
  ['待补充材料后同意', 'pass'],
  // 过程词单独出现、没有任何结论词：既不能说通过也不能说打回
  ['建议补充后复审', 'neutral'],
  ['退回修改，补充后复审', 'reject'],
  // 空结论沿用占位，中立色
  ['', 'neutral'],
];

for (const [text, expected] of TONE_CASES) {
  const r = m.normalizePreReview({ ...REAL_RESP, decision: text });
  check(`tone: ${JSON.stringify(text)} → ${expected}`, r.decisionTone, expected);
}

// 机制性守卫（比逐条枚举更值钱）：文案与颜色方向必须一致。
// 模型写的是「……通过」而页面没看到任何否定结论词时，标签不许是打回色。
const NEGATED_PASS = /不通过|未通过|不予通过/;
for (const [text] of TONE_CASES) {
  const r = m.normalizePreReview({ ...REAL_RESP, decision: text });
  const saysPass = r.decisionLabel.includes('通过') && !NEGATED_PASS.test(r.decisionLabel);
  if (!saysPass) continue;
  checkTrue(
    `守卫: ${JSON.stringify(text)} 文案含「通过」且无否定 → tone 不得是 reject`,
    r.decisionTone !== 'reject',
    `文案 ${JSON.stringify(r.decisionLabel)} 却给了 tone=${r.decisionTone}（红色打回色）`,
  );
  checkTrue(
    `守卫: ${JSON.stringify(text)} 文案说通过 → tone 必须是 pass`,
    r.decisionTone === 'pass',
    `实际 tone=${r.decisionTone}`,
  );
}

// 过程词不得单独触发打回色：它们是流程词，不是结论词
for (const word of ['复审', '重新评审', '补充材料']) {
  const r = m.normalizePreReview({ ...REAL_RESP, decision: `建议${word}后再提交` });
  checkTrue(
    `过程词「${word}」单独出现 → 不判 reject`,
    r.decisionTone !== 'reject',
    `实际 tone=${r.decisionTone}`,
  );
}

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
