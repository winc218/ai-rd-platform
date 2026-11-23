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
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

// 路径全部从脚本自身位置推导，不依赖 cwd（从仓库根跑也不会误报）
const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');

// ---------- 版本指纹：任何一次贴出去的输出都必须自带「跑的是哪一版」 ----------
//
// 为什么要有这一行：2026-11-15 一天之内，「拿旧提交当现状」把同一件事讨论了七次
// （G 段、becff5d、`:26`、G15、脚本崩溃、59fd4dd、21beef8）。每一次纠正都要花一轮，
// 而且**没有一次是判据写得不好，全是版本对不上**。
//
// 光靠"下次记得先看 git log"没用——今天每个人都记得，照样错。所以把版本号
// 打在输出的第一行：以后谁把这屏贴进群里，哈希就跟着走，不需要再问"你跑的是哪版"。
//
// 也顺带钉住一个更隐蔽的情形：工作区有未提交改动时，`HEAD` 和实际跑到的源码不同。
// 所以既打印 HEAD，也打印工作区是否有改动——两者不一致时，读者一眼能看出来。
function headFingerprint() {
  const git = (args) => execFileSync('git', args, { cwd: FRONTEND, encoding: 'utf8' }).trim();
  try {
    const hash = git(['rev-parse', '--short', 'HEAD']);
    const dirty = git(['status', '--porcelain', '--', 'src', 'scripts']).length > 0;
    return `${hash}${dirty ? ' + 工作区有未提交改动' : ''}`;
  } catch {
    // 不在 git 仓库里（例如导出的快照）时不能崩——崩溃会把"还没跑"伪装成"跑完了"。
    return 'unknown（不在 git 工作树内）';
  }
}
const FINGERPRINT = headFingerprint();
console.log(`=== 版本指纹: ${FINGERPRINT} ===\n`);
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

// ---------- 5b. 降级提示里不许替后端编一个解析级别（D10） ----------
//
// 后端没给 parseLevel 时不许编一个数字出来。L1~L5 在解析链里都是**真实级别**，
// 只有说「不知道」才诚实。注意根因不是 `?? 5` 那么简单——`Number(null)` 是 **0**，
// 所以后端显式返回 null / 空串时编出来的是 **L0**（解析链里根本不存在的级别），
// 只有字段整个缺失（undefined → NaN）才落到 L5。只钉「不含 L5」会漏掉 L0。
const lv = (patch) => m.normalizePreReview({ ...REAL_RESP, needsHumanConfirm: true, ...patch });

checkContains('J1 有级别时显示真实值 L5', lv({ parseLevel: 5 }).humanConfirmNote, 'L5');
checkContains('J2 有级别时显示真实值 L3（不是写死的 5）', lv({ parseLevel: 3 }).humanConfirmNote, 'L3');
checkNotContains('J2b 有 L3 时不得同时出现 L5', lv({ parseLevel: 3 }).humanConfirmNote, 'L5');
check('J2c 真实级别字段原样透出', lv({ parseLevel: 3 }).parseLevel, 3);

// 后端没给值的四种形态，都必须归成 null 且文案里不出现任何级别数字
for (const [tag, patch] of [
  ['显式 null', { parseLevel: null }],
  ['空串', { parseLevel: '' }],
  ['字段缺失', { parseLevel: undefined }],
  ['非数字', { parseLevel: 'abc' }],
]) {
  const r = lv(patch);
  check(`J3 无级别（${tag}）归一成 null`, r.parseLevel, null);
  checkTrue(`J4 无级别（${tag}）文案不含任何 L+数字`, !/L\s*\d/.test(r.humanConfirmNote),
    JSON.stringify(r.humanConfirmNote));
  checkTrue(`J5 无级别（${tag}）仍明确告知输出不可信（警示不能丢）`,
    /不可信|降级|已降/.test(r.humanConfirmNote), JSON.stringify(r.humanConfirmNote));
}

// J6 反向守卫：级别数字只在真有时出现，不能一路兜底成「L0」这种不存在的级别
const allNotes = [null, '', undefined, 'abc', 1, 3, 5].map((v) => lv({ parseLevel: v }).humanConfirmNote);
checkTrue('J6 任何输入都不产生 L0（L1~L5 之外无级别）', !allNotes.some((s) => /L\s*0/.test(s)),
  JSON.stringify(allNotes));

// ---------- 5c. 条件词的动词不对称（D11）留到下一批单独修，见缺陷清单 ----------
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
  // 下面三条是同句内先出现过程词/条件词、结论其实是「通过」，必须绿
  ['复审通过，可以进入开发', 'pass'],
  ['补充后重新评审通过', 'pass'],
  ['需修改后通过', 'pass'],
  // 「待补充材料后同意」原来判 pass —— D8 把这条改判 conditional：
  // 「同意」是真的，但它是**以补充材料为前提**的同意。取最后一个证据只看到「同意」，
  // 于是页面把「有条件同意」说成「同意」，用户照着点就放行了。
  ['待补充材料后同意', 'conditional'],
  // 过程词/条件词单独出现、没有任何结论词：这是「改完再来一轮」，不是「没拿到结论」。
  // 原判 neutral —— D8 改判 conditional，理由同上（金 ≠ 灰，灰是「不知道」）。
  ['建议补充后复审', 'conditional'],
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

// ============================================================================
// D1–D4 修复的验收断言。
//
// 预期先定、后判：本节每一条都抄自
// `docs/evidence/v1.2-ai/spec-prereview-audit/预评审-验收预期表.md`（由测试在实现改动
// 之前写定），**不是照着实现反推**。改实现时不许迁就断言，反过来也不行。
//
// 为什么这批断言值得存在：旧的 65 条全绿，但仍然把「无法作为通过依据」判成通过色。
// 正向用例全绿说明不了它不会说反话——颜色/三态这类东西必须用**反向句子**验。
// ============================================================================

const toneOf = (decision) => m.normalizePreReview({ ...REAL_RESP, decision }).decisionTone;
const labelOf = (decision) => m.normalizePreReview({ ...REAL_RESP, decision }).decisionLabel;

console.log('\n---------- A. 枚举值映射（SKILL 三值 + 兼容别名）----------');

// A1–A4：既有的 4 个主值，回归
check('A1 PASS → pass', toneOf('PASS'), 'pass');
check('A2 APPROVE → pass', toneOf('APPROVE'), 'pass');
check('A3 REJECT → reject', toneOf('REJECT'), 'reject');
check('A4 FAIL → reject', toneOf('FAIL'), 'reject');

// A5–A9：这 5 个值本来就在判定数组里（PASS_DECISIONS / REJECT_DECISIONS），
// 只是 DECISION_LABEL 没给它们文案，于是落进自由文本分支 → 英文裸值上屏 + 灰。
// 它们是**兼容别名**：来自前端早期猜测，不在 SKILL 契约里，但历史回包可能仍有。
check('A5 APPROVED → pass（兼容别名）', toneOf('APPROVED'), 'pass');
check('A6 OK → pass（兼容别名）', toneOf('OK'), 'pass');
check('A7 REJECTED → reject（兼容别名）', toneOf('REJECTED'), 'reject');
check('A8 DENY → reject（兼容别名）', toneOf('DENY'), 'reject');
check('A9 BLOCK → reject（兼容别名）', toneOf('BLOCK'), 'reject');

checkContains('A5 文案是中文建议口径', labelOf('APPROVED'), '建议通过');
checkContains('A7 文案是中文建议口径', labelOf('REJECTED'), '建议打回');

// A10：中间态——四态里的 `conditional`，不是 neutral 也不是 reject。
//
// 口径沿革留档：这里最初写的是 `neutral`（Chief 早期口径），后来按
// `docs/design/v1.2-预评审结论四态配色规格.md` §3.1 改成 `conditional`：
//   neutral     = 我们**没有结论**（模型没给 / 给了认不出的值）→ 灰
//   conditional = 模型**给了结论**，条件是「先补充」→ 金
// 把 conditional 涂成灰，等于把「有条件通过」降级成「不知道」——和涂成红是同一种错，
// 只是方向相反。断言按最终口径，改口径时必须先改这张表。
check('A10 REVIEW → conditional（中间态）', toneOf('REVIEW'), 'conditional');

// A10b：CONDITIONAL_PASS 是 SKILL 里的合法值，旧实现 grep 零命中，
// 收到后走自由文本分支 → 灰。它是中间态，最需要提示人工介入的那一档。
check('A10b CONDITIONAL_PASS → conditional（SKILL 中间态）', toneOf('CONDITIONAL_PASS'), 'conditional');
checkContains('A10b 文案点明是「有条件」', labelOf('CONDITIONAL_PASS'), '补充');
checkNotContains('A10b 文案不得把有条件通过说成通过', labelOf('CONDITIONAL_PASS'), '建议通过');

// A11：真正没见过的裸值才降级，且**不得英文裸值上屏**
for (const raw of ['PENDING', 'LGTM', 'PASS_WITH_COMMENTS', 'CONDITIONAL', 'NEED_REVIEW']) {
  const r = m.normalizePreReview({ ...REAL_RESP, decision: raw });
  check('A11 未知裸值 ' + raw + ' → neutral', r.decisionTone, 'neutral');
  checkNotContains(`A11 ${raw} 不得把英文裸值直接上屏`, r.decisionLabel, raw);
}

// A12：兼容别名一条都不许删。
//
// 架构师 `6231cbf` 给 schema 加了 enum，但**没有任何一层会拒绝旧值**：
// `OpenAiCompatAiClient.java:94` 只发 `json_object`、服务端不拿 schema 校验回包，
// `SpecReviewDraftDeserializer.decisionOf()` 也不做枚举映射。
// 所以「模型以后大概不再返回 APPROVED」是概率软化，不是契约断裂。
// 拿概率当契约把兜底删掉，等于主动放弃一个仍在发生的可能性。
//
// 这条断言的作用就是：将来谁看见 enum 就想顺手清别名，会在这里撞墙。
//
// ---- 2026-11-15 补：注释里的「等 enum 落地就删词表」是错的，删它前先读这一条 ----
//
// `specPreReview.ts` 的 `TODO(enum)` 写着「enum 落地后删除本函数与词表」。
// 这个方向是错的，而且比不写更糟——它会成为下一个人**删掉这套判定的依据**。
// 实测（HEAD 6efb4c4）：
//
//   1. `AiOutputSchemas.java:64` 的 enum 只进 **system prompt 文本**
//      （`PromptAssembler.java:205-213` 拼成「【输出 JSON Schema】」追加），
//      模型是"被请求"按 enum 说话，不是"被强制"。
//   2. 回包解析零校验：`grep -rn "CONDITIONAL_PASS\|NOT_READY" backend/src/main/java/com/bank/aird/ai/*.java`
//      在 `AiOutputSchemas.java` 之外 0 命中；全仓 `json_schema` 0 命中
//      （`OpenAiCompatAiClient` 只发 `json_object`，服务端不拿 schema 挡回包）。
//   3. 前端 `normalizePreReview` 收到的是 `String(raw.decision)`——**自由文本**，
//      不是枚举值。词表判的就是这段自由文本。
//
// 所以真实前提不是「enum 落地」，而是「**有某一层真的开始拒绝非法回包**」。
// 那件事今天没人做，也不在排期里，可能永远不来。
// 结论先钉在这里：**在回包校验出现之前，这两张词表不是临时补丁，是唯一防线。**
// 谁要删它，必须先把上面三条实测推翻，而不是引用那句 TODO。
// 直接读 ENTRY 而不是 join(SRC_ROOT, ...)：SRC_ROOT 定义在文件后段（G 段之后），
// 这里用它会撞 TDZ（`Cannot access 'SRC_ROOT' before initialization`，实测过）。
// 判据两侧都钉：①必须写出「前提是回包校验/拒收」，②必须写明前提（而不是只说"临时"）。
// 只查一侧会两种方式被绕过——只查「前提」时，把整段删回旧写法也命中；
// 只查「拒收回包」时，把前提改写成「校验回包」这种含糊说法仍算过。
const TODO_ENUM_GUARD = readFileSync(ENTRY, 'utf8');
checkTrue('A12b 判定函数的临时性说明必须写明「回包校验/拒收」是前提',
  /拒收回包|回包校验/.test(TODO_ENUM_GUARD),
  '注释仍在用「enum 落地后删除」当唯一前提——那件事已经发生了，而词表还得留着');
checkTrue('A12b 该说明必须点明删除的「前提」条件，不是只说「临时推断」',
  /前提/.test(TODO_ENUM_GUARD),
  '整段前提被删掉了，只剩「临时推断」四个字——下一个人找不到删除条件，就会自己编一个');
const LEGACY_ALIASES = ['APPROVE', 'APPROVED', 'OK', 'FAIL', 'REJECTED', 'DENY', 'BLOCK'];
for (const a of LEGACY_ALIASES) {
  const r = m.normalizePreReview({ ...REAL_RESP, decision: a });
  checkTrue(`A12 兼容别名 ${a} 必须仍有中文文案`, !/^[A-Z][A-Z0-9_]*$/.test(r.decisionLabel),
    `实际 ${JSON.stringify(r.decisionLabel)}`);
  checkTrue(`A12 兼容别名 ${a} 的 tone 不得是 neutral`, r.decisionTone !== 'neutral',
    `实际 ${r.decisionTone}`);
}

// A13：第 4 档「没有值」是独立兜底，不许并进 enum，也不许并进 conditional。
// enum 管「模型给了什么」，兜底管「模型没给」，两者不能互相替代。
for (const v of [null, '', '   ']) {
  const r = m.normalizePreReview({ ...REAL_RESP, decision: v });
  check(`A13 「没有值」${JSON.stringify(v)} → neutral`, r.decisionTone, 'neutral');
  checkNotContains(`A13 「没有值」${JSON.stringify(v)} 不得说成有条件通过`, r.decisionLabel, '补充');
}

// A14：两类 neutral 颜色相同、原因完全不同，文案必须让用户看出是哪一类。
//
//   「模型没说」     → 不该说成「词表漏了」
//   「模型说了我没接住」→ 不该说成「模型没说」——那是把平台的缺陷伪装成模型的问题，
//                        和「报告缺失显示 0%」「身份未核实显示一致」是同一条病。
// 只查颜色挡不住以后有人把两档合并，所以这里查文案本身。
console.log('\n---------- A14. 两类 neutral 必须可区分 ----------');
const unknownLabel = m.normalizePreReview({ ...REAL_RESP, decision: null }).decisionLabel;
const unrecognizedLabel = m.normalizePreReview({ ...REAL_RESP, decision: 'LGTM' }).decisionLabel;
checkContains('A14 未识别值必须写明「未识别」', unrecognizedLabel, '未识别');
checkNotContains('A14 「没有值」不得声称未识别（模型没说 ≠ 我们没接住）', unknownLabel, '未识别');
checkTrue('A14 两类文案必须真的不同', unknownLabel !== unrecognizedLabel,
  `实际都是 ${JSON.stringify(unknownLabel)}`);
checkTrue('A14 两类颜色都是 neutral', toneOf('LGTM') === 'neutral' && toneOf(null) === 'neutral');
// 契约值 CONDITIONAL_PASS 与未识别值 CONDITIONAL 名字像但档位必须不同
checkTrue('A14 CONDITIONAL_PASS 是 conditional，CONDITIONAL 是 neutral（名字像、档位不同）',
  toneOf('CONDITIONAL_PASS') === 'conditional' && toneOf('CONDITIONAL') === 'neutral',
  `实际 ${toneOf('CONDITIONAL_PASS')} / ${toneOf('CONDITIONAL')}`);

console.log('\n---------- B. 否定作用域（中文连写）----------');

// B1–B9：否定词 + 肯定词连写。旧实现比较的是**起点位置**，而屏蔽条件只能挡住
// "落在否定词区间内部" 的肯定词；连写时肯定词起点正好等于否定词终点，挡不住，
// 于是按位置胜出 → 否定句被判成通过。这是**颜色替模型改口**，比吞字更隐蔽。
//
// 关键：`无法作为` / `不可作为` / `不满足` **本来就在** NEGATIVE_HINTS 里，
// 却仍然判错 ⇒ 加词治不好，缺的是否定作用域建模。
const NEGATIVE_SENTENCES = [
  '无法作为通过依据',
  '不可作为通过依据',
  '不满足通过条件',
  '无法作为合格版本交付',
  '未达到可以通过的标准',
  '不能通过，请重新提交',
  '无法通过，存在阻断问题',
  '不建议通过当前版本',
  '不满足放行条件，不能通过',
];
NEGATIVE_SENTENCES.forEach((s, i) => {
  check(`B${i + 1} 「${s}」→ reject`, toneOf(s), 'reject');
});

// B10：双重否定。字面上有两个否定词（不存在 / 不通过），语义是肯定。
// 旧实现按"最后一个负向词起点"判 → reject。这条证明"位置比较"这个模型本身不够。
check('B10 「不存在不通过的问题」→ pass（双重否定）', toneOf('不存在不通过的问题'), 'pass');

console.log('\n---------- C. 回归：已修好的不得退回去 ----------');

// C1–C2：bb52a86 修的两条，任何改动都不得让它们退回
check('C1 「复审通过，可以进入开发」→ pass', toneOf('复审通过，可以进入开发'), 'pass');
check('C2 「不通过，需修改后重新评审」→ reject', toneOf('不通过，需修改后重新评审'), 'reject');

// C3–C5：过程词不得单独触发打回色
for (const w of ['建议补充后复审', '待补充', '复审']) {
  checkTrue(`C 过程词「${w}」→ 不判 reject`, toneOf(w) !== 'reject', `实际 ${toneOf(w)}`);
}

// C6：条件在前、结论在后，"通过" 在最后
check('C6 「需修改后通过」→ pass', toneOf('需修改后通过'), 'pass');

// C7：转折在结论之后
check('C7 「通过，但需修改后才能合并」→ reject', toneOf('通过，但需修改后才能合并'), 'reject');

console.log('\n---------- D. 归属后缀 ----------');

// D1–D3：「人工」二字出现，不等于已经标过归属。
// 旧实现 `raw.includes('人工')` 一见到这两个字就短路，于是最需要 "待人工拍板" 的句子
// 恰恰拿不到它。
for (const s of ['需人工复核后通过', '建议人工确认后放行', '已人工复核，不通过']) {
  checkContains(`D 「${s}」必须带归属后缀`, labelOf(s), '待人工拍板');
}

// D4：已经标过的不许重复追加
const d4 = labelOf('不通过，待人工拍板');
checkTrue('D4 已含「待人工拍板」→ 不重复追加',
  (d4.match(/待人工拍板/g) || []).length === 1, `实际 ${JSON.stringify(d4)}`);

// D5：普通自由文本要带后缀
checkContains('D5 「通过」带后缀', labelOf('通过'), '待人工拍板');

console.log('\n---------- E. 空值路径（回归）----------');
for (const v of [null, '', '   ']) {
  const r = m.normalizePreReview({ ...REAL_RESP, decision: v });
  check(`E 空值 ${JSON.stringify(v)} → neutral`, r.decisionTone, 'neutral');
  checkContains(`E 空值 ${JSON.stringify(v)} → 提示人工判断`, r.decisionLabel, '人工');
}

// ---------- F. 配色纪律 ----------
// 四态即全部，不许出现第五种表达（如 processing 转圈色）。
// 也不许出现绿色：站内 green 是「已成立」语义，AI 预评审是建议，不是核实结果。
console.log('\n---------- F. 配色纪律 ----------');
const tones = new Set(['pass', 'conditional', 'reject', 'neutral']);
for (const d of [...NEGATIVE_SENTENCES, 'PASS', 'REJECT', 'REVIEW', 'CONDITIONAL_PASS', '随便一句话']) {
  const t = toneOf(d);
  checkTrue(`F 「${d}」的 tone 必须在四态内`, tones.has(t), `实际 ${t}`);
}

// ---------- G. 组件层配色（读源码，不渲染） ----------
//
// 为什么这一段必须存在：F 段只测了 `tone` 的四个**字符串值**，一个色值都没碰。
// `toneStyle` 实际住在 `SpecPreReviewPanel.tsx` 里，而这个组件零测试覆盖 ——
// 于是「conditional 不许跟『需人工确认』徽标撞色」这条规则当时只写在注释和设计文档里，
// 明天有人把 CONDITIONAL_BG 改回 `#fff7e6`，整套 157 条照样全绿。
// 规则写进注释 = 没有规则；这里把它降级成读文件就能判的断言。
console.log('\n---------- G. 组件层配色（读源码，不渲染） ----------');
const PANEL_SRC = readFileSync(join(FRONTEND, 'src', 'pages', 'detail', 'SpecPreReviewPanel.tsx'), 'utf8');
const BADGE_SRC = readFileSync(join(FRONTEND, 'src', 'components', 'ArtifactSignatureBar.tsx'), 'utf8');

/** 取 `const NAME = '...'` 里的字面量；取不到返回 null，便于断言给出可读原因。 */
function constOf(src, name) {
  const m = src.match(new RegExp(`const\\s+${name}\\s*=\\s*'([^']+)'`));
  return m ? m[1] : null;
}

/**
 * 取常量的**解析值**：允许 `const A = B;` 这种一层别名（`CONDITIONAL_BORDER = CONDITIONAL_FG`）。
 * 规格 §3.3 要求「边框用字色」，实现上就是一个别名 —— 断言必须能穿过这一层，
 * 否则会因为「不是字面量」而误红。
 */
function constResolved(src, name, depth = 0) {
  if (depth > 4) return null;
  const lit = constOf(src, name);
  if (lit !== null) return lit;
  const alias = src.match(new RegExp(`const\\s+${name}\\s*=\\s*([A-Za-z_$][\\w$]*)\\s*;`));
  return alias ? constResolved(src, alias[1], depth + 1) : null;
}

const badgeBg = constOf(BADGE_SRC, 'HUMAN_CONFIRM_BG');
const condBg = constOf(PANEL_SRC, 'CONDITIONAL_BG');
const condFg = constOf(PANEL_SRC, 'CONDITIONAL_FG');
checkTrue('G1 「需人工确认」徽标底色取得到（源码契约还在）', badgeBg !== null, `实际 ${JSON.stringify(badgeBg)}`);
checkTrue('G2 conditional 底色取得到', condBg !== null, `实际 ${JSON.stringify(condBg)}`);
checkTrue('G3 conditional 字色取得到', condFg !== null, `实际 ${JSON.stringify(condFg)}`);

// G4 是本段的核心：两个徽标在 SpecPanel.tsx 里同屏上下相邻（:161 签名条 / :189 预评审块），
// 底色一旦相同，用户会把「产物解析质量差要人核」读成「AI 建议补充后复审」。
checkTrue(
  'G4 conditional 底色 ≠ 「需人工确认」徽标底色（同屏不许撞色）',
  condBg !== badgeBg,
  `conditional=${JSON.stringify(condBg)} 徽标=${JSON.stringify(badgeBg)}`,
);

// G5：`#b45309` 正是那个徽标的字色（ArtifactSignatureBar 用 token.colorWarning）。
// 只换底不换字，撞色只解决一半 —— 所以字色也不许落在 warning 色上。
const WARNING_FG = '#b45309';
checkTrue(
  `G5 conditional 字色不得是徽标字色 ${WARNING_FG}`,
  condFg !== WARNING_FG,
  `实际 ${JSON.stringify(condFg)}`,
);

// G6：`case 'conditional'` 分支内不得出现 `token.colorWarning`。
// 常量引用是对的写法，但有人图省事直接写 token.colorWarning 就绕过了 G4/G5 —— 堵住这条路。
const condBranch = PANEL_SRC.match(/case 'conditional':([\s\S]*?)(?=case |default:)/);
checkTrue('G6 conditional 分支可定位', Boolean(condBranch), '未匹配到 case 分支');
const condBranchSrc = condBranch ? condBranch[1] : '';
checkTrue(
  'G7 conditional 分支不直接引用 token.colorWarning',
  !/token\.colorWarning/.test(condBranchSrc),
  `实际分支源码：${JSON.stringify(condBranchSrc.trim())}`,
);

// G8：四态必须在 `toneStyle` 里各有一个分支 —— 少一个就说明有人把档位并回去了，
// 而并档正是 D3 那个缺陷（把「还没评完」涂成「没通过」）的形态。
// 取函数体时用 `\n}\n` 而非 `\n}`：参数的类型字面量结尾是 `\n}` 紧跟 `)`，
// 用 `\n}` 会在参数处就截断（第一版就是这么误报 4 条的）。
const toneStyleStart = PANEL_SRC.indexOf('function toneStyle(');
const toneStyleRest = toneStyleStart >= 0 ? PANEL_SRC.slice(toneStyleStart) : '';
const toneStyleEnd = toneStyleRest.search(/\n\}\n/);
const toneStyleSrc = toneStyleEnd > 0 ? toneStyleRest.slice(0, toneStyleEnd) : toneStyleRest;
checkTrue('G8 toneStyle 函数体取得到（源码结构还在）', toneStyleSrc.length > 0, `起点 ${toneStyleStart}`);
for (const t of ['pass', 'conditional', 'reject', 'neutral']) {
  // neutral 走 default 分支，不写 case
  const hit = t === 'neutral' ? /default:/.test(toneStyleSrc) : new RegExp(`case '${t}':`).test(toneStyleSrc);
  checkTrue(`G8 toneStyle 保留 ${t} 档`, hit, `toneStyle 源码里找不到 ${t} 分支`);
}

// G9/G10：对比度自查的口径必须写着「实测渲染色」，不许写成 token 值。
// 踩过的坑：注释写 pass 5.98:1（那是 token.colorPrimary 的值），而 Tag 实渲的是
// 色板 pal[6] `#0958d9` → 真值 5.50:1。差 0.48 不是小数，有人照 5.98 去凑组合会不过。
const passFg = constOf(PANEL_SRC, 'PASS_FG');
checkTrue('G9 pass 字色常量取得到', passFg !== null, `实际 ${JSON.stringify(passFg)}`);
checkTrue('G9 pass 字色是渲染色 #0958d9（不是 token.colorPrimary）',
  passFg === '#0958d9', `实际 ${JSON.stringify(passFg)}`);
checkTrue('G10 注释里的 conditional 字色对比度 6.84:1 与当前常量一致（改色必须同时改数）',
  condFg === '#92400e' && /6\.84:1/.test(PANEL_SRC), `字色=${JSON.stringify(condFg)}`);

// G13–G16：**边框按 WCAG 1.4.11 的 3:1 判**，且参照系必须是**卡片白底**，不是胶囊自身底。
// 这一栏之前整段漏测：所有人都在验字色，没人验「边框在白卡片上能不能被看见」。
// 参照系选错的代价是实打实的：`#fffbeb` 胶囊底 vs 白卡片只有 1.037:1 —— 胶囊的底
// 在白卡片上形不成任何边界，用户看到的边界 100% 来自那条 1px 边框。
// 所以「边框 vs 自身底」量的是错的（架构师第一版就量错了，本人已撤回），
// 「边框 vs 白卡片」才是 moment of truth。
const WHITE = '#ffffff';
function relLum(hex) {
  // 前置守卫（架构师指出的坑）：常量取不到时 return NaN，让断言去报「取不到」，
  // 而不是让 `.replace` 在断言还没机会说话时先把整个进程带走 —— 「先崩、后断言」
  // 会让一条本可以只说一句的失败，变成一条测试都没跑。
  if (typeof hex !== 'string' || !/^#[0-9a-fA-F]{6}$/.test(hex)) return NaN;
  const c = hex.replace('#', '').match(/../g).map((x) => parseInt(x, 16) / 255)
    .map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
  return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
}
function contrast(a, b) {
  const x = relLum(a);
  const y = relLum(b);
  if (Number.isNaN(x) || Number.isNaN(y)) return NaN;
  return Number(((Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05)).toFixed(2));
}
// 规格 §3.3 定稿后 `CONDITIONAL_BORDER` 常量已被删除，边框直接用 `CONDITIONAL_FG`
// （「边框 = 字色」规则）。所以这里取字色，语义上就是「这一档的边框色」。
const condBorder = condFg;
checkTrue('G13 conditional 边框色取得到（规格 §3.3：边框 = 字色，独立常量已删）',
  condBorder !== null, `实际 ${JSON.stringify(condBorder)}`);
// G13 的核心：边框在白卡片上要能看见（≥3:1）。浅金 #fcd34d 只有 1.44:1 = 等于没边框。
const condBorderOnWhite = contrast(condBorder, WHITE);
checkTrue('G13 conditional 边框 vs 卡片白底 ≥ 3:1（WCAG 1.4.11 非文本对比）',
  condBorderOnWhite >= 3, `${condBorder} vs ${WHITE} = ${condBorderOnWhite}:1`);
// G13b 钉住这次踩过的坑：不许退回那组浅金。不是审美，是 1.44:1 量出来的。
checkTrue('G13b conditional 边框不得退回不可见的浅金 #fcd34d（vs 白 1.44:1）',
  condBorder !== '#fcd34d', `实际 ${JSON.stringify(condBorder)}`);
// G14 定稿规格要求「边框用字色」（§3.3），少一个常量、改色只改一处。
// 断言它**等于字色**而不是硬写 #92400e，这样将来换金系时两条一起跟，不会只改一半。
checkTrue('G14 conditional 边框 === 字色（规格 §3.3 定稿：边框用字色，不用浅金）',
  condBorder === condFg, `边框=${JSON.stringify(condBorder)} 字色=${JSON.stringify(condFg)}`);

// G15：pass 边框 = 字色，且必须过 WCAG 1.4.11 的 3:1。
// （架构师指出原写法的病：第一版锁的是 `passBorderOnWhite === 1.74`，那是「已知不达标」
//   这个事实 —— 它会在有人把边框**修对**时变红，等于拦住正确改动。现在 pass 已按
//   「边框 = 字色」规则改成字色，这条断言改为钉规则本身，坏值和好值都判得出来。）
const passBranch = PANEL_SRC.match(/case 'pass':([\s\S]*?)(?=case )/);
const passSrc = passBranch ? passBranch[1] : '';
checkTrue('G15 pass 分支可定位', Boolean(passBranch), '未匹配到 case 分支');
checkTrue('G15 边框 = 字色（四档统一规则：pass / conditional / reject 一致）',
  /borderColor: PASS_FG/.test(passSrc) && /color: PASS_FG/.test(passSrc),
  `实际分支：${JSON.stringify(passSrc.trim())}`);
// 边框对白卡片 ≥3:1：这是 1.4.11 的线，也是「画了框还是没画框」的分界。
const passBorderOnWhite = contrast(passFg, WHITE);
checkTrue('G15 边框 vs 卡片白底 ≥ 3:1（WCAG 1.4.11 非文本对比）',
  passBorderOnWhite >= 3, `${passFg} vs ${WHITE} = ${passBorderOnWhite}:1`);
// 钉住那组被否掉的浅蓝：不是审美，是它 vs 白只有 1.74:1 = 用户看不到边界。
checkTrue('G15b pass 边框不得退回不可见的浅蓝 #91caff（vs 白 1.74:1）',
  passFg !== '#91caff', `实际 ${JSON.stringify(passFg)}`);

// G16：reject 的**字色/边框**必须走 token，不许硬编码十六进制（架构师指出的方向修正）。
// 原来说「必须硬编码」是反的：token.colorError 就是 tokens-B.json 的 #b91c1c，
// 硬编码等于把设计系统统一管理的值固化进组件，下次调色这处不会跟着变。
const rejectBranch = PANEL_SRC.match(/case 'reject':([\s\S]*?)(?=default:)/);
const rejectSrc = rejectBranch ? rejectBranch[1] : '';
checkTrue('G16 reject 分支可定位', Boolean(rejectBranch), '未匹配到 case 分支');
checkTrue('G16 reject 字色/边框走 token.colorError（不硬编码十六进制）',
  /borderColor: token\.colorError/.test(rejectSrc) && /color: token\.colorError/.test(rejectSrc),
  `实际分支：${JSON.stringify(rejectSrc.trim())}`);

// G16b：分支内不出现十六进制字面量 —— **注释也算**。
// Chief 抓到的真问题：断言扫的是分支文本，注释里写死 `#b91c1c`/`#fef2f2` 会让这条红，
// 而且那种注释是「假事实」：token 一调色，注释就过期，下一个人照着它改会改错方向。
// 处理方式是**把色值从注释里删掉、只留常量名与复算数**，不是把断言放宽成「只扫代码」。
checkTrue('G16b reject 分支内不出现十六进制字面量（含注释——注释里的色值会过期）',
  !/#[0-9a-fA-F]{6}/.test(rejectSrc), `实际分支：${JSON.stringify(rejectSrc.trim())}`);

// G16c：`REJECT_BG` 是具名常量而不是裸字面量，**且常量本身也要被钉住值**。
// Chief 说得对：把字面量从分支挪进常量，如果断言不跟着扫常量，就等于绕过了自己的断言。
// 所以这里明写「它是常量」+「它的值是这个」，两件事分开断。
const rejectBg = constOf(PANEL_SRC, 'REJECT_BG');
checkTrue('G16c REJECT_BG 是具名常量（设计 token 没有浅红底，只能是组件层常量）',
  rejectBg !== null, `实际 ${JSON.stringify(rejectBg)}`);
checkTrue('G16c REJECT_BG 的值被钉住（挪出分支不等于绕过断言）',
  rejectBg === '#fef2f2', `实际 ${JSON.stringify(rejectBg)}`);

// G16d：reject 的**字色 vs 自身胶囊底**必须过 WCAG 1.4.4 的 4.5:1（正文文字线）。
//
// 这条以前是缺的：G13/G15 只验了 conditional/pass 的**边框**（1.4.11 的 3:1），
// reject 的**字色**一直没人算。而 reject 是四档里唯一「结论是拒绝」的档，
// 字看不清等于判决书看不清。
//
// **不硬编码 #b91c1c，读产品代码读的那同一个文件。** 理由：设计侧真调色时，
// 硬编码的断言会红在错的地方——看起来像「有人改坏了代码」，实际是「设计改了 token」，
// 下一个人就会去改断言而不是去看颜色。读 `tokens-B.json` 则跟着一起变：
// 调成达标的颜色，断言仍然绿；调到不达标，断言红在「对比度」这件真事上。
// （`frontend/src/theme/antdTheme.ts:18-20` 是整块直传 `tokensB.token`，中间没有
//  重新映射或 fallback，所以文件里的值就是 `theme.useToken().colorError` 的值。）
const TOKENS_B = (() => {
  try {
    return JSON.parse(readFileSync(join(FRONTEND, '..', 'docs', 'design', 'v1.1', 'tokens-B.json'), 'utf8'));
  } catch {
    return null;
  }
})();
checkTrue('G16d tokens-B.json 读得到（reject 色值的唯一来源）',
  Boolean(TOKENS_B && TOKENS_B.token), '读不到 docs/design/v1.1/tokens-B.json');
const colorError = TOKENS_B?.token?.colorError;
checkTrue('G16d tokens-B.json 里有 colorError',
  typeof colorError === 'string' && /^#[0-9a-fA-F]{6}$/.test(colorError),
  `实际 ${JSON.stringify(colorError)}`);
const rejectFgOnBg = contrast(colorError, rejectBg);
checkTrue('G16d reject 字色 vs 胶囊底 ≥ 4.5:1（WCAG 1.4.4 正文；读 tokens-B.json 真值）',
  rejectFgOnBg >= 4.5,
  `token.colorError=${colorError} vs REJECT_BG=${rejectBg} = ${rejectFgOnBg}:1`);

// G16e：活体检查——把 token 换成一个确实不达标的浅红，G16d 的算法必须判失败。
// 不加这条，G16d 可能只是被某个恒真的比较碰巧满足（今天已经踩过四次同类假绿）。
const CONTRAST_PROBE_WEAK = contrast('#fca5a5', rejectBg);
checkTrue('G16e 活体检查：浅红 #fca5a5 必须被判不达标（断言不是恒绿）',
  CONTRAST_PROBE_WEAK < 4.5, `#fca5a5 vs ${rejectBg} = ${CONTRAST_PROBE_WEAK}:1，竟然达标`);

// G17：`toneStyle` 里不许出现**未命名的**十六进制字面量。
// 颜色要么走 token（reject 的 token.colorError），要么走具名常量（CONDITIONAL_* / PASS_*）。
// 这条把「颜色不许散落在组件里」的纪律变成机器可判的 —— 也是产品经理一直在守的那条。
checkTrue('G17 toneStyle 内不出现裸十六进制字面量（一律走 token 或具名常量）',
  !/#[0-9a-fA-F]{6}/.test(toneStyleSrc), `toneStyle 源码：${JSON.stringify(toneStyleSrc.slice(0, 300))}`);

// G18：conditional 与「需人工确认」徽标在**白卡片上的最强边界**必须拉开差距。
// 徽标边框是 token.colorWarning #b45309（ArtifactSignatureBar 用它当 border），vs 白 5.02:1。
// conditional 改后 7.09:1。两者都过 3:1，且不同族，形状也不同（药丸 vs 圆角矩形）。
checkTrue('G18 conditional 边框 vs 白 ≥ 徽标边框 vs 白（新档边界不弱于既有档）',
  condBorderOnWhite >= contrast(WARNING_FG, WHITE),
  `conditional ${condBorderOnWhite}:1 vs 徽标 ${contrast(WARNING_FG, WHITE)}:1`);

// G19：`neutral` 必须**明确无边框**，不是「画一条看不见的框」。
// UI设计师 的理由：前三档是「模型说了话」，neutral 是「我们没拿到结论」，
// 视觉权重必须更低 —— 它一旦被谁「补」上边框，就跟那三档一样重了，档位区分塌掉一层。
// 这条也顺手堵掉架构师点的那个坑：**「画一条看不见的框、再用断言钉住它看不见」
// 是三种选择里最差的一种**，要么不画，要么画得出来。neutral 选择了不画。
const neutralBranch = PANEL_SRC.match(/default:([\s\S]*?)\n  \}\n\}/);
const neutralSrc = neutralBranch ? neutralBranch[1] : '';
checkTrue('G19 neutral（default 分支）可定位', Boolean(neutralBranch), '未匹配到 default 分支');
checkTrue("G19 neutral 边框必须是 'transparent'（明确无框，不是半透明假框）",
  /borderColor:\s*'transparent'/.test(neutralSrc), `实际分支：${JSON.stringify(neutralSrc.trim())}`);

// G20：四档边框统一规则 —— pass / conditional / reject 边框等于字色，neutral 无框。
// 这是本段的总纲，把「某一档的某个色值」升级成「四档都要遵守的形状」：
// 任何一档边框被改浅都会红，而不是只挡住 conditional 那一处。
const borderRuleViolations = [];
for (const [tone, expectBorder] of [
  ['pass', 'PASS_FG'],
  ['conditional', 'CONDITIONAL_FG'],
  ['reject', 'token.colorError'],
]) {
  const branch = PANEL_SRC.match(new RegExp(`case '${tone}':([\\s\\S]*?)(?=case |default:)`));
  const src = branch ? branch[1] : '';
  if (!new RegExp(`borderColor:\\s*${expectBorder.replace('.', '\\.')}`).test(src)) {
    borderRuleViolations.push(`${tone} 边框不是 ${expectBorder}`);
  }
}
checkTrue('G20 四档边框统一规则：pass/conditional/reject 边框 = 各自字色',
  borderRuleViolations.length === 0, borderRuleViolations.join('；'));

// G11/G12：文案不许撞（产品经理提的「最后一道保障」）。
// 颜色将来还可能被谁改回去，但「两句话不能一样」不会过期。
// 徽标文案直接从一个 JSX 里抽：`需人工确认{parseLevel ? ...}`，字面量部分就是它。
const badgeTextMatch = BADGE_SRC.match(/>\s*([^<>{}\s][^<{}]*?)\{parseLevel/);
const badgeText = badgeTextMatch ? badgeTextMatch[1].trim() : null;
checkTrue('G11 「需人工确认」徽标文案抽得到', badgeText !== null, `实际 ${JSON.stringify(badgeText)}`);

const condLabelOf = (decision) => m.normalizePreReview({ ...REAL_RESP, decision }).decisionLabel;
// 走 conditional 的两个 decision 值（`NEUTRAL_DECISIONS` 是模块内常量，未导出，这里按契约写死）。
// 若将来词表变了而没同步这里，G12 的「文案取得到」会先红，不会静默漏测。
const CONDITIONAL_VALUES = ['CONDITIONAL_PASS', 'REVIEW'];
const condLabels = [...new Set(CONDITIONAL_VALUES.map(condLabelOf))];
checkTrue('G12 两条 conditional 文案都取得到', condLabels.length > 0 && condLabels.every(Boolean),
  `实际 ${JSON.stringify(condLabels)}`);
for (const lbl of condLabels) {
  checkTrue(`G12 conditional 文案不得与徽标文案「${badgeText}」相同`,
    lbl !== badgeText && !lbl.startsWith(badgeText), `实际 ${JSON.stringify(lbl)}`);
  // 语义保底：必须说清「有条件 / 补充后」，不许退化成含糊说法（产品经理明确禁止「建议通过」这类）
  checkTrue(`G12 conditional 文案「${lbl}」必须带条件语义（补充后 / 有条件）`,
    /补充后|有条件/.test(lbl), `实际 ${JSON.stringify(lbl)}`);
}

// ---------- H. D8：有条件的肯定不能说成「通过」（2026-11-15） ----------
//
// 缺陷（Chief/测试 独立复现，D8）：自由文本永远拿不到 `conditional`。
// `decideToneFromFreeText` 只有 pass / reject / neutral 三个出口，于是
// 「条件通过，需补充后复审」被判成 pass 蓝 —— 模型说的是「有条件」，
// 页面说的是「通过」，用户照着点就放行了。
//
// 判据收窄成一句能断言的话：**正倾向 + 条件词 → conditional**。
// 它不是「再加一批否定词」，而是判断「这个肯定是否完整」——和否定作用域同一层。
console.log('\n---------- H. D8：有条件通过必须判 conditional ----------');

// H1 正倾向 + 条件词 → conditional（Chief 实测的五条，一条不少）
for (const s of [
  '条件通过，需补充后复审',
  '有条件通过',
  '同意，但需补充接口异常说明',
  '通过，但需先补充接口文档',
  '澄清后可放行',
]) {
  check(`H1 「${s}」→ conditional`, toneOf(s), 'conditional');
}

// H2 无肯定词、但明显是「补充后再来一轮」：也不是「没拿到结论」
check('H2 「建议补充后复审」→ conditional（不是 neutral）', toneOf('建议补充后复审'), 'conditional');

// H3 **否定优先**（测试的 D9 交叉用例，最容易被条件词规则吞掉的一类）。
// 加了条件词规则之后，含「补充/条件」又含否定的句子会从 pass 变 conditional —— 还是错。
// 顺序必须是：先判否定 → reject，再看条件词。
for (const s of [
  '条件通过的前提是不解决这 3 个问题就不行的',
  '不满足放行条件，不能通过',
  '不满足通过条件',
]) {
  check(`H3 含条件词又含否定「${s}」→ reject（否定优先）`, toneOf(s), 'reject');
}

// H4 纯否定/纯肯定不得被条件词规则改坏（回归，Chief 点名三条）
check('H4 「无法作为通过依据」仍 reject', toneOf('无法作为通过依据'), 'reject');
check('H4 「不存在不通过的问题」仍 pass', toneOf('不存在不通过的问题'), 'pass');
check('H4 「复审通过，可以进入开发」仍 pass（复审是过程词不是条件词）',
  toneOf('复审通过，可以进入开发'), 'pass');

// ---------- P. D13：「有病 / 没病」这一维（两个方向） ----------
//
// 这套判定认识「通过 / 不通过」，但不认识「有病 / 没病」：
// `NEGATIVE_HINTS` 和 `DERIVED_NEGATIVE_HINTS` 里一个缺陷名词都没有
// （问题/风险/阻断/缺陷/异常/缺失），也没有「存在类动词 + 缺陷名词」这条规则。
// 于是同一处空白向左向右各错一次：
//
//   D13a（回退侧）「没有发现问题」→ 只看到否定标记 → reject
//        用户去查一个根本不存在的缺陷。
//   D13b（放行侧）「存在 3 个阻断问题，必须修复」→ 什么词都不命中 → neutral
//        模型明说有阻断，界面说「AI 未给出明确结论」，用户可能就这么放行了。
//
// **两向必须一起修、一起断言**。只修一头会让另一头变成新的假事实：
// 若只加缺陷名词、不管否定，那「没有发现问题」会从 reject 变成 reject（描述更准，结论仍错）；
// 若只处理否定作用域，那「存在严重缺陷」永远停在 neutral。
//
// 优先级不是同一个方向：D13b 更危险（放行有病的东西不可挽回），所以断言里先列它。
console.log('\n---------- P. D13：缺陷陈述与缺陷否定（两向） ----------');

// P1：**存在类动词 + 缺陷名词 → reject**。这些句子里没有任何「通过/不通过」结论词，
// 但它们不是「没给结论」——模型明确说了有病。落 neutral 等于把明确反对说成不知道。
for (const s of [
  '存在 3 个阻断问题，必须修复',
  '发现严重缺陷',
  '发现 2 个 P0 问题',
  '存在字段缺失',
  '有严重风险，需修复后重新评审',
  '本版本存在明显异常',
  '发现阻断性缺陷',
]) {
  check(`P1 缺陷陈述「${s}」→ reject（不是「没给结论」）`, toneOf(s), 'reject');
}

// P2：**否定标记 + 存在类动词 + 缺陷名词 → 语义肯定**，判 pass。
// 这类句子说的是「没病」，把它判成打回是反着说。
//
// 判据从 `!== 'reject'` 收紧成 `=== 'pass'`（Chief 2026-11-15 定）。理由：
// `conditional` 和 `neutral` 两个值都能通过 `!== 'reject'`。哪天的重构把
// 「没有发现问题」判成 neutral，P2 会全绿，而用户看到的结论从「可以放行」
// 变成「AI 未给出明确结论」——**判据不红，事实变了**。
// 「不得如何」和「必须如何」是两种断言，前者在值退化时是可渡过的；
// 今天 P2 一次、K5b 一次，是同一个错的两种外形。
// 收紧前先实测了 11 句全部已经是 pass（`tmp/probe-p2-strict.mjs`），才敢写成硬断言。
for (const s of [
  '没有发现问题',
  '未发现问题',
  '不存在明显问题',
  '没有任何阻断项',
  '无明显风险',
  '未发现阻断问题',
  '没有问题',
  '不存在阻断项',
  '本次评审未发现 P0 问题',
  '未发现阻断性问题，需求描述完整，建议进入下一阶段',
  '没有明显风险，可以进入开发',
  // 下面 6 句是测试 2026-11-15 在 `da97f91` 上点出来的缺口（当时契约里 0 命中）。
  // 归进 P2 而不是另起一组，理由是它们与上面已有的两句**结构完全相同**：
  // `不存在阻断项` ↔ `不存在缺陷`，`没有问题` ↔ `无异常`，都是
  // 「否定标记 + 存在类动词/名词」，没有结论词。既然 `不存在阻断项` 已经锁成 pass，
  // 同形的这 6 句锁成 conditional 就是自相矛盾。**这是把已有的口径补齐，不是新开口径。**
  // 加进来之前逐句实跑过，6 句全部已经是 pass。
  '不存在缺陷',
  '未发现风险',
  '无异常',
  '没有阻断问题',
  '不存在任何字段缺失',
  '未见异常',
]) {
  check(`P2 缺陷否定「${s}」→ pass（「没病」是证据，不是空白）`, toneOf(s), 'pass');
}

// P3：反向保护——加了「缺陷名词」这一维之后，真否定不许被顺手放过去。
// 这一组是已经验收过的行为，P3 用来证明新规则没有把它们吞掉。
for (const s of [
  '无法作为通过依据',
  '不满足放行条件，不能通过',
  '不能通过，请重新提交',
  '存在 3 个阻断问题，不能通过',
]) {
  check(`P3 真否定「${s}」仍 reject（新维度不许吞掉旧结论）`, toneOf(s), 'reject');
}

// P4：交叉——既有缺陷否定、又有肯定结论词时，取**最后一个证据**。
// 「未发现问题，同意进入开发」里「同意」是结论词且在后，应当 pass；
// 这保证 P2 的修复不是靠"见到否定标记就 pass"，而是靠真正的证据序列。
check('P4 「未发现问题，同意进入开发」→ pass（结论词在后）',
  toneOf('未发现问题，同意进入开发'), 'pass');

// P5：给 `hasVerdictWord` 这道闸（`const defectEvidence = hasVerdictWord ? [] : ...`）
// 补独立守护。起因：架构师把它整条去掉做变异，官方断言集里只有 1 条变红——因为
// 唯一那条 `不存在不通过的问题` 在 B10（`:473`）和 H4（`:801`）被写了两遍，是同一句话。
//
// 这 9 句的共同结构是「**否定结论词 + 缺陷名词**同句」：闸在时判 pass，
// 闸一去掉就落进「缺陷名词 → 存在类动词」的路径变成 reject。
// 注意别拿「零否定结论词的双重否定」来钉闸（`未发现不通过的情形`、`没有不能通过的项`
// 这类真实与变异同色，一句也钉不住）——必须同句里有否定结论词。
for (const s of [
  '不存在不通过的问题',
  '未发现不通过的缺陷',
  '没有任何不合格的问题',
  '不存在需修改的风险',
  '未发现退回的缺陷',
  '没有驳回的问题',
  '不存在打回的风险',
  '不存在不通过的风险',
  '没有任何不可作为的问题',
]) {
  check(`P5 闸「否定结论词 + 缺陷名词」同句「${s}」→ pass`, toneOf(s), 'pass');
}

// P6：`ATTRIBUTIVE_PREFIX` 定语豁免的守护。豁免的目的是不让「所」这种**定语**
// 被当成「存在」：`所有问题都需要补充说明` 说的是条件（要改），不是「有问题」。
// 去掉豁免它会变成 reject——把一句「有条件通过」说成打回，方向错了。
//
// 只有「所」是定语；`ATTRIBUTIVE_PREFIX` 里另外三个（具 / 拥 / 含）是**动词**，
// 见台账 D15。这两句是实测能钉住豁免的（另测 `所有测试均通过` 去掉豁免后仍是 pass，
// 钉不住，所以不拿它当守护）。
check('P6 定语「所有问题都需要补充说明」→ conditional（不是打回）',
  toneOf('所有问题都需要补充说明'), 'conditional');
check('P6 定语「所有风险都需要澄清」→ conditional（不是打回）',
  toneOf('所有风险都需要澄清'), 'conditional');
check('P6 对照：「所存在的问题需要修复」仍是 reject（真存在陈述不许被豁免吞掉）',
  toneOf('所存在的问题需要修复'), 'reject');

// ---------- P7（即 Chief 口中的「D 组」）：条件已满足 → 不翻案 ----------
//
// 这三句是今天三个人用三种方法摸到同一个点得到的（产品经理叫「完成态否决」，
// Chief 叫「结论在哪一小句」，测试叫「有病但已解决」）。**同一个规则的三次独立发现**，
// 说明它确实是核心规则，不是巧合。三句必须放在同一组，因为它们共用一条判据：
//
//   「先出现缺陷陈述、后出现条件已满足 + 肯定结论」→ pass，不得因为前面有病就判 reject。
//
// 第三句最关键：它的**前半截和 P1 那 7 句一字不差**（`存在 3 个阻断问题`）。
// P1 断言的是「只有缺陷陈述、没有结论」→ reject；P7 断言的是同一句话后面接了
// `但已修复，同意放行` → pass。两条判据看着相反，其实是同一条规则的两种输入：
// **判的是整句有没有结论词，不是句子里有没有出现过缺陷名词。**
//
// ⚠️ 机制已实测，比上面那句更弱，写准了免得下一个人照着注释去推断：
//
//     存在 3 个阻断问题，但已修复，同意放行   → pass
//     存在 3 个阻断问题，同意放行             → pass
//     存在 3 个阻断问题，尚未修复，同意放行     → pass   ← 不是「已修复」才过的
//     存在 3 个阻断问题，无修复计划，同意放行   → pass
//     存在 3 个阻断问题，拒绝修复，同意放行     → pass
//
// 所以这三句今天是**因为「句中有肯定结论词」而绿，不是因为「条件已满足」而绿**。
// 这条断言仍然值得留（它钉住了 P1 的边界：缺陷名词不许单独决定结论），
// 但它**不构成**「修复状态被正确识别」的证据 —— 那是 AC-26/R15 的事，至今未实现。
// 最后一句 `拒绝修复` 判 pass 是一个真实的 fail-open，已报给架构师与产品经理定口径，
// 本文件不写它的期望值：口径未定就写死，等于替他们拍板。
//
// 与 AC-26 的关系（写清楚免得下一个人以为这是两套规矩）：
// 产品经理那三条反例（`接口已补齐，之后可以放行` / `问题已修复，之后同意放行` /
// `已整改，之后可以放行`）是**同一条规则的另一个面**——条件是「已满足」还是
// 「之后才满足」。
//
// **那一面已经实现，别按旧注释推断。** 2026-11-15 `e782c0d` 起，R15/R16 两组
// 已经在契约末尾落地（A 组 6 条 / 陷阱组 7 条 / B 组 2 条 / C 组 6 条 / 过程词 3 条）。
// 这里原本写着「R15 一行代码都没有，四条全判 pass，等 R15 落地时加在同一组里」——
// 那句话在它写下的当天是对的，在实现落地之后就成了谎：**一条说「还没做」的注释
// 留在「已经做完」的代码里，比没有注释更容易让人误判**（Chief 与产品经理各自被它
// 误导过一次，都以为 R16 是新加且未验证的）。
//
// 两条判据的分工，别再合并成一个数字：
//   P7 回答「缺陷名词会不会单独把结论打成 reject」→ 不会，**今天已正确**
//   R16 回答「条件还没满足时会不会仍判 pass」→ **已修，见 R16 组**
console.log('\n---------- P7. 条件已满足 → 不翻案（与 AC-26 反例共用一条判据）----------');

for (const s of [
  '没有问题，可以放行',
  '没有风险，同意放行',
  '存在 3 个阻断问题，但已修复，同意放行',
]) {
  check(`P7 「${s}」→ pass（条件已满足，不因前半截的缺陷陈述翻案）`, toneOf(s), 'pass');
}

// P7 的反向控制：把第二句的「已修复」换成「未修复」，结论必须翻成 reject。
// 没有这条，「P7 三句都是 pass」可以被一个**永远返回 pass** 的实现满足。
check('P7 对照：「存在 3 个阻断问题，尚未修复，不能通过」仍 reject（有否定结论词时不得翻成 pass）',
  toneOf('存在 3 个阻断问题，尚未修复，不能通过'), 'reject');

// ---------- I. D9：多重否定与无结论词的否定句 ----------
//
// D9a 只支持一个词：《不存在**不通过**的问题》对，但《不存在**无法通过**的情况》错 ——
// 因为「无法通过 / 不能通过」压根不在 NEGATIVE_HINTS 里，双重否定翻不动它。
// D9b：没有结论词、但有明确否定标记的句子（「不解决这 3 个问题就不行」）不是「没意见」，
// 是「明确不行」。判 neutral 等于把反对说成不知道。
// ---------- R. D11：「动词 + 后 + 结论词」的隐含条件 ----------
//
// D8 修的是**显式条件词**（需/待 在 有条件/澄清后 之前）。D11 缺的是另一种：
// 「补充接口异常场景说明**后可放行**」——前面一个「需/待」都没有，
// 条件是靠「动词 + 后」这个结构说出来的，而结论词照样是「放行」。
//
// 判定链在这类句子上只看到最后一条证据是肯定（「同意」「可通过」），
// 于是判 pass。这不是颜色偏好问题：模型说的是「改了之后能放」，
// 页面说的是「能放」，用户据此放行的就是**现在这个还没改的版本**。
//
// 十条全部来自 Chief 在 `fd9e974` 上的实测（9 条 pass、1 条 neutral，0/10 全错）。
// 一条都不许漏：这条规则的价值全在覆盖面上，漏掉的句式会以同样的理由再错一次。
console.log('\n---------- R. D11：「动词 + 后 + 结论词」的隐含条件 ----------');

const D11_SENTENCES = [
  '补充接口异常场景说明后可放行',
  '修改第 3 章的数据字典后同意进入开发',
  '完善权限矩阵后可放行',
  '补齐验收用例后可通过',
  '调整非功能指标口径后同意',
  '修正字段校验规则后可放行',
  '优化性能指标后可放行',
  '补充异常分支用例后可通过',
  '澄清接口幂等语义后可进入开发',
  '修正金额精度问题后同意放行',
];
D11_SENTENCES.forEach((s, i) => {
  check(`R${i + 1} 「${s}」→ conditional`, toneOf(s), 'conditional');
});

// R11：结构维度不能反过来吃掉「改完了」的那类句子。
// `补充后重新评审通过` 的条件**已经满足**，结论就是通过——把它降级成 conditional
// 是从一个错换成另一个错（D8 那条注释里写的就是这个理由）。
// 「修改后重新评审通过」同理：没有结论词语气，但「改进」前的动作已完成。
for (const s of ['补充后重新评审通过', '复审通过，可以进入开发']) {
  check(`R11 条件已满足「${s}」→ pass`, toneOf(s), 'pass');
}

// R12：只有动词、没有「后」，仍必须保持原样——
// `补充接口异常场景说明` 是一句动作建议，没说放不放行。
// 认错这一条，会把「请你补说明」渲染成「有条件通过」。
for (const s of ['补充接口异常场景说明', '完善权限矩阵']) {
  check(`R12 只有动词无「后」「${s}」→ neutral`, toneOf(s), 'neutral');
}

// R13：跨小句不算。动词在逗号前、结论词在逗号后时，两者不是同一个条件结构
// （「补充说明，建议通过」——补说明是建议，不是放行前提）。
check('R13 跨小句「补充说明，建议通过」不构成隐含条件', toneOf('补充说明，建议通过'), 'pass');

// ---------- R14. D11b：延后型句子的动词覆盖面 ----------
//
// D11 上面那十条**全部带结论词**（后可放行 / 后同意 / 后可通过），走的是
// IMPLICIT_CONDITION 那条出口。同一个动词在**没有结论词**的句子里
// （`修改后重新评审`）走的是另一条出口 DEFER_HINT，而 DEFER_HINT 是逐字硬编码的，
// 只写进了「补充后」「澄清后」两个动词。
//
// 结果：`补充后重新评审` → conditional，`修改后重新评审` → neutral。
// 同一句意、换个动词就换个颜色，而 neutral 显示的是「AI 未给出明确结论」——
// 模型其实说了「改完再来一轮」，页面说「什么都没说」，用户不知道下一轮在哪。
//
// 为什么能错到今天还没被发现：D11 十条一条都不落这个出口，
// 「11 个动词」这个面在无结论词的句子上从来没被测过。
console.log('\n---------- R14. D11b：延后型句子的动词覆盖面 ----------');

const DEFER_VERBS = [
  '补充', '修改', '完善', '补齐', '调整', '修正', '优化', '澄清', '修复', '更新', '整改',
];

// R14a 双侧锁（照 M 段的库存式）：源码多一个动词而这里没覆盖 → 红；
// 这里留着而源码删了 → 红。只锁一侧的话，新加的动词会静默漏在覆盖面外，
// 而漏掉的动词正是这个缺陷当初的样子。
{
  const src = readFileSync(ENTRY, 'utf8');
  const block = src.match(/const IMPLICIT_CONDITION_VERBS = \[([\s\S]*?)\];/);
  const inSource = block ? [...block[1].matchAll(/'([^']+)'/g)].map((x) => x[1]) : null;
  check('R14a 断言里的动词清单与源码 IMPLICIT_CONDITION_VERBS 逐字一致', inSource, DEFER_VERBS);
}

// R14b：无结论词时，每个动词都必须落 conditional，不许漏。
for (const v of DEFER_VERBS) {
  const s = `${v}后重新评审`;
  check(`R14b 「${s}」→ conditional`, toneOf(s), 'conditional');
}

// R14c 反例：动词成面之后**不许**顺手把「条件已满足」的句子降级。
// `补充后重新评审通过` 的条件已经满足，结论就是通过（D11 注释里写的就是这个理由）；
// 十一个动词在这里必须同色，否则就是「改一个动词修好一个问题、又改坏另一个」。
for (const v of DEFER_VERBS) {
  const s = `${v}后重新评审通过`;
  check(`R14c 条件已满足「${s}」→ pass`, toneOf(s), 'pass');
}

console.log('\n---------- I. D9：多重否定 / 无结论词的否定句 ----------');

for (const s of [
  '不存在无法通过的情况',
  '没有不能通过的项',
]) {
  check(`I1 多重否定「${s}」→ pass`, toneOf(s), 'pass');
}

for (const s of [
  '不解决这 3 个问题就不行',
  '不澄清清楚无法进入开发',
]) {
  check(`I2 无结论词的否定句「${s}」→ reject`, toneOf(s), 'reject');
}

// I3 反向守卫：没有任何结论词、没有否定标记、也没有条件词的句子，仍必须是 neutral
// （「不知道」不许被造出来）。「待补充」已移出本组 —— D8 之后它属于 conditional 正例。
for (const s of ['复审', '相关说明见附件']) {
  check(`I3 「${s}」仍 neutral（没结论就是没结论）`, toneOf(s), 'neutral');
}

// ---------- K. 级别未知时，四个渲染点都不许编数字（读源码，不渲染） ----------
//
// 这一段存在的理由和 G 段一样：J 段只验了 utils 一个函数。可「编数」这件事
// 真正伤人的地方是**渲染点**——同一个 null 原来 utils 算 0、两个 Panel 算 5、
// 签名条算 'L4/L5'，四处四个答案。只验 utils 的话，明天有人把 `?? 5` 加回面板里，
// J 段照样全绿。
console.log('\n---------- K. 级别未知时四个渲染点都不许编数字 ----------');
const UTILS_SRC = readFileSync(join(FRONTEND, 'src', 'utils', 'specPreReview.ts'), 'utf8');

// 注释里谈论「不许写 L4/L5」是合法的，甚至必要——把规则的历史写清楚。
// 真正要钉的是**代码**：字符串字面量、JSX 表达式、兜底分支都不能编级别。
function stripComments(src) {
  // 块注释必须保留它跨过的换行：这里的产物会被拿去算行号，整块删掉会让
  // 后面所有行号往前塌（实测 FeatureStoryPanel.tsx 因此报 508，真值是 546）。
  // 行注释的规则本来就不吃换行，块注释对齐它即可。
  // 整行行注释那条也一样：缩进只能用 [^\S\n]*，用 \s* 会从上一行行首一路吃
  // 掉中间的空行换行，同样让后面的行号塌（实测还剩 7 行偏差就是这么来的）。
  return src
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, '')) // 块注释：留换行
    .replace(/^[^\S\n]*\/\/.*$/gm, '')      // 整行行注释
    .replace(/([^:])\/\/.*$/gm, '$1');      // 行尾行注释（避开 http:// 这类）
}

for (const [label, src, file] of [
  ['utils', UTILS_SRC, 'specPreReview.ts'],
  ['预评审面板', PANEL_SRC, 'SpecPreReviewPanel.tsx'],
  ['签名条', BADGE_SRC, 'ArtifactSignatureBar.tsx'],
]) {
  const code = stripComments(src);
  // K1 不许再出现「空值 → 编一个数字」的兜底写法
  checkTrue(`K1 ${label} 无 \`?? 5\` 兜底（未知不许说成最低档）`,
    !/\?\?\s*5/.test(code), `${file} 仍含 ?? 5`);
  // K2 不许出现编造区间的字面量（只看代码，注释里不许提这条规则反倒不近人情）
  checkTrue(`K2 ${label} 代码中无「L4/L5」区间猜测`,
    !/L\s*4\s*\/\s*L?5/.test(code), `${file} 代码中仍含 L4/L5`);
}

// K3 面板与签名条必须复用 utils 出的字段，不自己判 null（四份实现迟早漂移）
checkTrue('K3 预评审面板用 parseLevelText / humanConfirmBadge，不自己判 null',
  /parseLevelText|humanConfirmBadge/.test(PANEL_SRC),
  '未见复用 utils 的级别文案字段');
checkTrue('K4 面板里不再出现 `${...parseLevel ?? ...}` 形态的自算',
  !/parseLevel\s*\?\?\s*\d/.test(PANEL_SRC), '仍有面板侧自算兜底');
// K5：签名条里必须出现那句诚实说法——**字面量或常量引用都算**。
//
// 第一版只认字面量 `/解析级别未记录/`，于是「按正确方式重构」会被判红：
// 把 `'判定需人工核对，解析级别未记录'` 改成引用 `PARSE_LEVEL_UNKNOWN_TEXT`
// （`frontend/src/utils/specPreReview.ts:60`，本来就是这条断言想要的结果）之后，
// 签名条里再也没有那四个字的字面量，K5 + K5b 双双报错——**惩罚做对的人**。
// 测试在 hash `9e04c383f0a82e7f` 上实测过这一版：正确重构 → 失败 2 条。
checkTrue('K5 签名条未知时用「解析级别未记录」这句话（字面量或常量引用均可）',
  /解析级别未记录|PARSE_LEVEL_UNKNOWN_TEXT/.test(BADGE_SRC),
  '签名条既没有这句话的字面量，也没有引用 PARSE_LEVEL_UNKNOWN_TEXT');

// K5b：判据比的是**常量的值**，不是源码里的字。
//
// 历史：第一版扫「含 解析级别未记录 的字符串字面量」，再用 `literals.length > 0`
// 兜住。这有两个毛病，方向相反：
//   ① 正确重构（改引用常量）→ 字面量消失 → `length > 0` 恒假 → 假红；
//   ② 撒谎（往未知分支塞「（人工校验）」）→ 只查了「字段级正则」一个词 → 假绿。
// 测试实测四种谎话全逃逸：单行字面量加假括注、抽成常量、两段拼接、
// 换到第三个渲染点。根因是「按文本包含匹配」这条路，两头都不对。
//
// 所以改成两层：
//   K5b（这里）——**读常量的真值**，它必须含诚实说法、且不含任何无依据的括注词。
//     这条与写法无关：只要 `PARSE_LEVEL_UNKNOWN_TEXT` 的值是干净的，就绿。
//   M3（M 段）——结构面：全 `src` 除了唯一出口，代码层不许出现那四个词。
//     拼接、抽常量、换渲染点都拦得住，因为扫的是词本身而不是某一句的形状。
const UNKNOWN_TEXT = m.PARSE_LEVEL_UNKNOWN_TEXT;
const NO_BASIS_WORDS = ['L4/L5', '字段级正则', '人工校验', '≥L4', 'L4 或 L5'];
checkTrue('K5b PARSE_LEVEL_UNKNOWN_TEXT 的值含诚实说法，且不含无依据括注词',
  typeof UNKNOWN_TEXT === 'string'
    && UNKNOWN_TEXT.includes('解析级别未记录')
    && NO_BASIS_WORDS.every((w) => !UNKNOWN_TEXT.includes(w)),
  `实际值 ${JSON.stringify(UNKNOWN_TEXT)}`);

// K6 utils 只认 1~5：0 必须是「未知」，不是「第 0 档」
check('K6 toParseLevel(0) → null（L0 在解析链里不存在）', m.toParseLevel(0), null);
for (const [raw, want] of [[1, 1], [5, 5], ['3', 3]]) {
  check(`K6b toParseLevel(${JSON.stringify(raw)}) → ${want}`, m.toParseLevel(raw), want);
}
for (const [tag, raw] of [['null', null], ['空串', ''], ['undefined', undefined], ['2.5', 2.5], ['6', 6], ['-1', -1], ['true', true]]) {
  check(`K7 toParseLevel(${tag}) → null（越界/非整数一律未知）`, m.toParseLevel(raw), null);
}

// ---------- T. D16：括注必须按级别分支（L5 不是「字段级正则」） ----------
//
// D10 修的是「**未知**时说错」：null 被渲染成 L0 / L5 / 'L4/L5'。
// 这一段修的是「**已知**时说反」，它比前者更糟——因为它看起来有真值支撑。
//
// 后端真相（`ResilientJsonParser.java:41-50`，逐级降级、命中即止）：
//   L1 整体即合法 JSON   L2 代码块/分隔块   L3 首尾括号截取
//   L4 字段级正则逐字段抽取
//   L5 **全部失败** → 转人工校验/补录（保留 AI 原文）
//
// 所以 `命中 L4/L5（字段级正则 / 人工校验）` 这句在 L5 下完全不成立：
// 它把「全部解析都失败、只剩一段回复原文」说成「字段级正则解析成功」。
// 判据只有一条：**级别→过程的说明必须由级别算出来，不许写死在文案里。**
console.log('\n---------- T. D16：括注按级别分支（L5 不是字段级正则） ----------');
const CONFIRM_SRC = readFileSync(join(FRONTEND, 'src', 'pages', 'detail', 'ConfirmBar.tsx'), 'utf8');

// T1 出口必须是唯一的：两个渲染点都从 utils 拿，不在各自的 JSX 里拼。
checkTrue('T1 utils 导出 parseLevelMethodText，作为「级别→解析过程」的唯一出口',
  typeof m.parseLevelMethodText === 'function',
  'utils 未导出 parseLevelMethodText，说明各处仍在自己拼过程说明');

// T2 L4 才能说字段级正则；L5 必须说「全部失败」而不是任何成功语气。
// 这两条是同一件事的两面，缺一面就会出现「未知改对了、已知说反了」。
// 用 <缺失> 兜住「函数还不存在」：否则第一次跑是 TypeError 中断，
// 看起来像「崩了」而不是「红了 8 条」，和今天那条 TDZ 是同一个坑。
// 但兜住之后有个副作用要一起处理：**否定式断言会在 <缺失> 上假绿**
// （「<缺失>」里当然没有「字段级正则」）。所以否定式断言必须额外要求
// 「这一项确实是量出来的」，否则它们只是碰巧通过。
const methodText = (lv) => (typeof m.parseLevelMethodText === 'function'
  ? String(m.parseLevelMethodText(lv))
  : '<缺失>');
const methodTextReady = (s) => s !== '<缺失>';
{
  const t4 = methodText(4);
  const t5 = methodText(5);
  checkTrue('T2 L4 的说明里必须出现「字段级正则」（L4 就是它，不能含糊）',
    /字段级正则/.test(t4), `L4 说明缺少「字段级正则」：${JSON.stringify(t4)}`);
  checkTrue('T2b L5 的说明里不许出现「字段级正则」（L5 是全部失败，不是字段级正则）',
    methodTextReady(t5) && !/字段级正则/.test(t5), `L5 说明仍在说字段级正则：${JSON.stringify(t5)}`);
  checkTrue('T2c L5 必须说清「全部失败」（这是它和 L1–L4 的唯一区别）',
    /全部失败|均失败|解析失败/.test(t5), `L5 说明未表达失败：${JSON.stringify(t5)}`);
  // L1–L3 是「解析成功」的三档，同样不许借用 L4 的词，否则级别分支形同虚设。
  for (const lv of [1, 2, 3]) {
    const s = methodText(lv);
    checkTrue(`T2d L${lv} 说明里不许出现「字段级正则」（那是 L4 独有的降级手段）`,
      methodTextReady(s) && !/字段级正则/.test(s), `L${lv} 说明借用了 L4 的词：${JSON.stringify(s)}`);
  }
  // 未知仍是未知，不能因为加了「过程说明」就顺手给一个默认过程。
  check('T2e 级别未知时，过程说明就是「解析级别未记录」，不给任何默认过程',
    methodText(null), m.PARSE_LEVEL_UNKNOWN_TEXT);
}

// T3 渲染层不许再写死过程词。注释里解释这条规则是合法的（甚至是必要的），所以只看代码。
for (const [label, src, file] of [
  ['签名条', BADGE_SRC, 'components/ArtifactSignatureBar.tsx'],
  ['确认条', CONFIRM_SRC, 'pages/detail/ConfirmBar.tsx'],
]) {
  const code = stripComments(src);
  checkTrue(`T3 ${label} 代码里不写死「字段级正则」（必须由级别算出来）`,
    !/字段级正则/.test(code),
    `${file} 代码中仍有写死的「字段级正则」`);
  checkTrue(`T3b ${label} 复用 utils 的 parseLevelMethodText，不在 JSX 里自己拼过程`,
    /parseLevelMethodText/.test(code),
    `${file} 未复用 utils 的 parseLevelMethodText`);
}

// T4 `ConfirmBar` 那处是接线缺陷，不是配色决策：`AiExecutionVO` 里本来就有 `parseLevel`，
// 取 `needsHumanConfirm` 的时候在同一个对象上，顺手就能拿到，却被丢掉了。
//
// 判据不能只是「出现了 setParseLevel(」——实测那样写成 `setParseLevel(null)` 也命中，
// 变异不红。要钉住的是「把记录上的真实值归一进去」，所以要求实参里出现 toParseLevel：
// 写死 null 或写死一个数字都会红。
checkTrue('T4 确认条把最近一条留痕的 parseLevel 归一接出（不是写死 null/数字）',
  /setParseLevel\s*\(\s*toParseLevel\s*\(/.test(stripComments(CONFIRM_SRC)),
  'ConfirmBar 未从留痕记录的 parseLevel 接线，级别永远只能显示未知或区间');

// ---------- L. 留痕表「解析级别」列：0 是哨兵不是级别（读源码，不渲染） ----------
//
// K 段只覆盖了三个渲染点，漏了第四处：`AiExecutionsCard.tsx` 的
// `v == null ? '—' : <Tag color={v>=4?...}>L{v}</Tag>`。它不嵌在任何
// needsHumanConfirm 分支里，所以后端 `AiResult.of()` 硬写的 0 会直接渲染成灰 Tag「L0」——
// 一个解析链里根本不存在的档位，而且用户点开需求详情就能看到。
console.log('\n---------- L. 留痕表解析级别列：0 不许渲染成 L0 ----------');
const CARD_SRC = readFileSync(
  join(FRONTEND, 'src', 'pages', 'detail', 'AiExecutionsCard.tsx'), 'utf8');
const CARD_CODE = stripComments(CARD_SRC);

checkTrue('L1 留痕表用 toParseLevel 归一（0/越界一律归 null）',
  /toParseLevel\(/.test(CARD_CODE), 'AiExecutionsCard 未用 toParseLevel');
checkTrue('L2 留痕表不再只判 `== null`（那会把 0 放过去）',
  !/v\s*==\s*null\s*\?[\s\S]{0,80}L\{v\}/.test(CARD_CODE),
  '仍存在「只判 null 就直接渲染 L{v}」的写法');
checkTrue('L3 留痕表代码中无编造区间字面量',
  !/L\s*4\s*\/\s*L?5/.test(CARD_CODE), 'AiExecutionsCard 代码中仍含 L4/L5');
// L4 只数 import 行是不够的：import 了不用也照样命中。
// 要证明的是「未知时的占位带着说明」，所以必须出现在 import 之外的使用位置。
const CARD_NON_IMPORT = CARD_CODE.split('\n')
  .filter((l) => !/^\s*import\b/.test(l))
  .join('\n');
checkTrue('L4 未知时的占位带说明文字，不只是一个破折号',
  /PARSE_LEVEL_UNKNOWN_TEXT/.test(CARD_NON_IMPORT),
  '未知时没有可读说明（悬停也看不出「未记录」与「加载失败」的区别）');

// L5 直接验行为：0 与越界值都不许产出 L 数字
for (const [tag, raw] of [['0', 0], ['-1', -1], ['6', 6], ['2.5', 2.5], ['null', null], ['空串', '']]) {
  const label = m.parseLevelLabel(raw);
  checkTrue(`L5 parseLevelLabel(${tag}) 不含 L0/L 数字（实际 ${JSON.stringify(label)}）`,
    !/^L\d/.test(label), `产出了 ${label}`);
}
for (const [raw, want] of [[1, 'L1'], [4, 'L4'], [5, 'L5'], ['3', 'L3']]) {
  check(`L5b parseLevelLabel(${JSON.stringify(raw)}) → ${want}`, m.parseLevelLabel(raw), want);
}

// L6：`normalizePreReview().parseLevelText` 的**值**也必须被钉住。
//
// 测试（HEAD 快照上做的变异）抓到的缺口：把
//   const parseLevelText = parseLevelLabel(raw.parseLevel);
// 换成
//   const parseLevelText = parseLevel === null ? 'L5' : `L${parseLevel}`;
// 注入后 272 条全绿 —— 因为 L5 组验的是 `parseLevelLabel()` 这个函数本身，
// 而 `parseLevelText` 是 normalizePreReview 的**另一个出口**，只被 K3 用源码字符串
// 扫过（「出现没出现过这个字段名」），从没人验过它的实际值。
//
// 而它会被逐字渲染到三处：
//   SpecPreReviewPanel.tsx:228  Tooltip「解析链判定本次输出需人工核对（${result.parseLevelText}）」
//   SpecPreReviewPanel.tsx:365  Alert 「本次意见${result.parseLevelText}，需人工核对后才能确认」
//   specPreReview.ts:619        humanConfirmBadge「需人工核对 · ${parseLevelText}」
// 所以「D10 修好了」在这条出口上是没有守护的：今天改回去，全套断言照样绿。
//
// 与 L5 的分工：L5 验函数（单元），L6 验归一化结果（集成）——
// 只有 L6 能挡住「函数是对的、但 normalizePreReview 没用它」这种改法。
console.log('\n---------- L6. parseLevelText 的值本身（不是它引用的函数）----------');
const PARSE_LEVEL_UNKNOWN = m.PARSE_LEVEL_UNKNOWN_TEXT;
for (const bad of [null, undefined, 0, -1, 6, 2.5, true, '']) {
  const r = m.normalizePreReview({ ...REAL_RESP, parseLevel: bad });
  checkTrue(`L6 parseLevelText(parseLevel=${JSON.stringify(bad)}) 不得含 L 数字（实际 ${JSON.stringify(r.parseLevelText)}）`,
    !/L\s*\d/.test(r.parseLevelText), `产出了 ${JSON.stringify(r.parseLevelText)}`);
}
for (const [raw, want] of [[1, 'L1'], [3, 'L3'], [4, 'L4'], [5, 'L5']]) {
  const r = m.normalizePreReview({ ...REAL_RESP, parseLevel: raw });
  check(`L6b parseLevelText(parseLevel=${raw}) → ${want}`, r.parseLevelText, want);
}
// 未知时必须**等于**那个常量，不是「差不多」——防止有人写成 '未记录' 之类自造文案，
// 那样三处渲染会各说各的。
const unknownText = m.normalizePreReview({ ...REAL_RESP, parseLevel: null }).parseLevelText;
check('L6c parseLevelText(未知) 必须等于 PARSE_LEVEL_UNKNOWN_TEXT（唯一文案出口）',
  unknownText, PARSE_LEVEL_UNKNOWN);
// 顺带钉住 badge：它把 parseLevelText 拼进一句话里，同样不许在未知时带数字
const unknownBadge = m.normalizePreReview({ ...REAL_RESP, parseLevel: null }).humanConfirmBadge;
checkTrue(`L6d humanConfirmBadge(未知) 不得含 L 数字（实际 ${JSON.stringify(unknownBadge)}）`,
  !/L\s*\d/.test(String(unknownBadge || '')), `产出了 ${JSON.stringify(unknownBadge)}`);

// ---------- M. 全量路径扫描：还剩下几处编级别的「库存断言」 ----------
//
// 背景：D10 修的是「三处显示点」，但那三处是**我已知的**三处。K 段也只验了三个具名文件。
// 说话「只剩两处」之前必须先证明这是**全仓**结论，否则下一次又会在第四个文件里发现第五处
// （AiExecutionsCard 就是这么被发现的：K 段没扫它，它就在 JSX 里活着）。
//
// 这条断言因此写成**库存式**：
//   - 出现新的代码级 L4/L5 → 红（逼人来登记或修正）
//   - 已知两处被修掉却没更新清单 → 也红（逼人同步清单，而不是让清单独自腐烂）
// 只有「清单与代码逐字对齐」才绿。冻结期它记录缺陷；解冻后它就是验收进度表。
//
// 只扫代码不扫注释：注释里写「不许出现 L4/L5」是规则本身，扫注释等于把规则当违规。
console.log('\n---------- M. 全量扫描：编造级别的库存 ----------');
const SRC_ROOT = join(FRONTEND, 'src');
function walkSource(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    const st = statSync(p);
    if (st.isDirectory()) walkSource(p, out);
    else if (/\.(ts|tsx)$/.test(name)) out.push(p);
  }
  return out;
}
const L45 = /L\s*4\s*\/\s*L?5/i;
const foundL45 = [];
for (const file of walkSource(SRC_ROOT)) {
  const code = stripComments(readFileSync(file, 'utf8'));
  if (L45.test(code)) foundL45.push(file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/'));
}
foundL45.sort();

// 已知未修的一处（冻结令：只登记不改）。解冻修完一处就删一行。
//
// `prio` 的依据是**用户能不能看到**，不是文件名字母序、也不是「都在同一批顺手改」：
// - `P0`：用户真的会看到，而且是在做决定的那一刻看到。
// - `DEAD`：所在组件全仓零调用方，用户看不到；「不显示」的代码不是次一级的缺陷，
//   是另一种东西——它要么随组件一起删，要么等人接线时带着谎话上线。
// 把它错标成 `P1` 会误导排期：「P1 = 比 P0 轻一点但仍会出现」，而它根本不会出现。
//
// 已经销账的一条：`pages/detail/ConfirmBar.tsx`（原 P0）。它曾在 ④ 门禁的放行勾选框旁
// 写死「命中 L4/L5（字段级正则 / 人工校验）」——在用户决定放不放行的那一刻，给了
// 一个我们并不知道的级别。修法见 T 段：`parseLevel` 从同一条留痕记录上接出来，
// 过程说明由 `parseLevelMethodText` 按级别算。**销账和修复合在同一笔提交里**，
// 否则清单会自己腐烂成一个永远吓人的数字。
const KNOWN_L45 = [];
// 2026-11-23 09:15 销账：`components/LinkSourceTag.tsx` 的 `ParseQualityBar`（DEAD，零调用方）
// 已随 AC-19 单 2 整块删除，连同它里面那句「命中 L4/L5」与 `解析级别 {level}`。
// **销账与删除在同一笔提交里**，否则清单会自己腐烂成一个永远吓人的数字。
// 删除前先逐个导出了数了调用点（6 个导出合计 15 处，X 段逐个钉死），
// 因为产品经理最初报的是「整个文件零调用方」——照那个执行会删掉 15 个调用点。
// M1 的对比基准按文件名排序：fundL45 来自目录遍历 + sort，
// 这里也要同序，否则「顺序不同」会被报成「集合不同」，掩盖真正的差异。
const KNOWN_FILES = KNOWN_L45.map((k) => k.file).sort();

/** 数一个组件在 `src` 下的调用点（排除它自己的定义文件）。 */
function countCallers(component, ownerFile) {
  let n = 0;
  for (const f of walkSource(SRC_ROOT)) {
    if (f.slice(SRC_ROOT.length + 1).replace(/\\/g, '/') === ownerFile) continue;
    const code = stripComments(readFileSync(f, 'utf8'));
    n += (code.match(new RegExp(`\\b${component}\\b`, 'g')) || []).length;
  }
  return n;
}

// 先把欠账逐条打印出来再断言。为什么不用「一条恒红的断言」来记：
// 恒红会把套件变成「总是失败」，于是没人再读它，留痕反而消失。
// 所以用库存式两条锁——多一条红（新缺陷必须登记）、少一条也红（修好必须销账，
// 否则清单会烂成一个永远吓人的数字）。欠账本身以 RED 记号逐行打印，可见但不阻塞。
//
// 行号必须报**源文件里的真实行号**：stripComments 会把整行注释删掉、行号整体前移，
// 用它算出来的 `:76` 在源文件里是注释行，照着去找会扑空（第一次就踩了）。
// 所以这里逐行吞注释、保留原行号。
function codeLines(src) {
  const out = [];
  let inBlock = false;
  src.split(/\r?\n/).forEach((line, i) => {
    let rest = line;
    let kept = '';
    while (rest.length) {
      if (inBlock) {
        const end = rest.indexOf('*/');
        if (end === -1) { rest = ''; break; }
        rest = rest.slice(end + 2);
        inBlock = false;
      } else {
        const start = rest.indexOf('/*');
        const lineStart = rest.indexOf('//');
        if (lineStart !== -1 && (start === -1 || lineStart < start)) {
          kept += rest.slice(0, lineStart);
          rest = '';
        } else if (start !== -1) {
          kept += rest.slice(0, start);
          rest = rest.slice(start + 2);
          inBlock = true;
        } else {
          kept += rest;
          rest = '';
        }
      }
    }
    if (kept.trim()) out.push({ line: i + 1, text: kept });
  });
  return out;
}
for (const k of KNOWN_L45) {
  const hit = codeLines(readFileSync(join(SRC_ROOT, k.file), 'utf8'))
    .find((l) => L45.test(l.text));
  console.log(`RED  ${k.prio} 待修（已登记，冻结期不改）: src/${k.file}:${hit ? hit.line : '?'}`);
  console.log(`        ${k.why}`);
}
check('M1 代码级「L4/L5」库存与清单逐字一致（新出现=红，修掉没销账=红）',
  foundL45, KNOWN_FILES);
// M1b：优先级必须反映「用户能不能看到」，不能只写在注释里。
//
// 这里**不能**断言「排序后第一位恒为 ConfirmBar」。产品经理给了一个真实反例：
// 下一批先把 ConfirmBar 修好并正常销账（这是**正确**做法），清单里就只剩
// LinkSourceTag 一条，排序后第一位自然是它 —— 那条断言会假红，把「修好了」
// 报成「排期错了」。实测确认过：P0 修掉 + 销账后 M1b 红 1 条，其余全绿。
//
// 正确的约束是「不许有低优先级排在高于它的项之前」——它只对**同时存在的两项**
// 有意义，剩一项时自然成立。这样「先修门禁」被钉住，而「修好了」不会反过来挨骂。
const PRIO_RANK = { P0: 0, DEAD: 1 };
checkTrue('M1b 清单里不许有低优先级排在高于它的项之前（先修门禁那处）',
  KNOWN_L45.every((k, i) => i === 0
    || (PRIO_RANK[KNOWN_L45[i - 1].prio] ?? 9) <= (PRIO_RANK[k.prio] ?? 9)),
  `实际 ${KNOWN_L45.map((k) => `${k.prio}:${k.file}`).join(' , ')}`);
checkTrue('M1b-2 每处欠账都必须给出优先级（不许留空靠默认）',
  KNOWN_L45.every((k) => k.prio in PRIO_RANK),
  `实际 ${JSON.stringify(KNOWN_L45.map((k) => k.prio))}`);

// M1c：`DEAD` 这个优先级必须**事后可验**，不能只是我嘴上说「它没调用方」。
// 判据：标了 DEAD 的项，它所在组件在 `src` 下确实零调用点。
// 反过来说——如果哪天有人把 ParseQualityBar 接上线，这条会红，提醒把 DEAD 升级成 P0/P1。
// 这才是 DEAD 区别于 P1 的地方：P1 是「今天有人看得到」，DEAD 是「今天没人看得到」。
for (const k of KNOWN_L45.filter((x) => x.prio === 'DEAD')) {
  check(`M1c ${k.component} 标 DEAD 但仍有 ${countCallers(k.component, k.file)} 个调用点`,
    countCallers(k.component, k.file), 0);
}

// M1d：销账是一次性事实，不许被后来的登记推翻。
//
// M1 是「已发现集合 == 已登记集合」的库存式双向锁，它把 `KNOWN_L45` 当唯一权威。
// 于是存在一条**自证清白路线**：把假话写回代码，同时把它登记进 `KNOWN_L45`，
// 两边一起变，M1 照样绿。实测四步（每次都 cp 还原并逐字节比对）：
//   ①只登记不撒谎              → M1 红 1 条（双向锁这一半是好的）
//   ②只撒谎不登记              → 红 2 条（T3 + M1）
//   ③撒谎 + 登记               → 只红 1 条（只剩 T3 兜着，M1 被绕开）
//   ④撒谎 + 登记 + 故意不带「字段级正则」绕开 T3 → **379 条 0 失败，三种防守全部失效**
//
// 破法是加一份**不跟随代码变化**的已销账清单：`SERVED_L45` 只增不减、手写维护，
// 因为它故意不看当前代码。正是这种「不跟随」才抓得住自己改自己的变异——
// 代码和 `KNOWN_L45` 可以一起变，但没人有理由回头去删 `SERVED_L45` 里那一行。
// 一旦某个文件重新出现在 `KNOWN_L45` 里，说明它「修好又坏回去」，红。
const SERVED_L45 = [
  {
    file: 'pages/detail/ConfirmBar.tsx',
    prio: 'P0',
    // 这里记的不是「已修」，是**当年为什么它排在其余几处之前**。产品经理的判断：
    // 用户会在 ④ 门禁的放行勾选框旁做「这个阶段能不能过」的决定，而系统告诉他
    // 「解析链命中 L4/L5」——系统并不知道他面对的是 L4、L5，还是根本没有解析链。
    why: '用户会在 ④ 门禁的放行勾选框旁做「这个阶段能不能过」的决定，'
      + '而那里曾写死「命中 L4/L5（字段级正则 / 人工校验）」——在放行决策点'
      + '给了一个我们并不知道的事实，比在别处说错更严重，因为它影响用户敢不敢往下点。',
    fixedIn: '770f763',
    fix: '`parseLevel` 从同一条留痕记录接出（`toParseLevel` 归一），'
      + '过程说明由 `parseLevelMethodText` 按级别算。留在这里永不删除。',
  },
];
const SERVED_FILES = SERVED_L45.map((s) => s.file);
const relisted = KNOWN_FILES.filter((f) => SERVED_FILES.includes(f));
check('M1d 已销账的文件不许重新登记回欠账清单（销账是一次性事实）', relisted, []);

// M1e：`prio` 不能只是一个字母，`why` 必须回答「用户能不能看到、在不在做决定」。
//
// 产品经理对这个清单提的要求不是「文案要统一」，而是：这两处**严重程度不一样，
// 别一起排期**。理由是其中一处曾经在门禁的放行勾选框旁边——用户在那一刻决定
// 「这个阶段能不能过」，而系统告诉他「解析链命中 L4/L5」，但系统并不知道他面对的是
// L4、L5，还是根本没有解析链。**在放行决策点给了一个我们并不知道的事实，
// 比在别处说错更严重**，因为它影响用户敢不敢往下点。另一处用户根本看不到。
//
// 所以判据必须落在「用户视角」上，不能靠文件名字母序：
//   - 每项的 `why` 都必须出现「用户」——强制写的人先回答「他看不看得到」；
//   - 非 DEAD 的项（用户真会看到）还必须说出用户在那个位置做什么决定。
// 只写「文案不统一」「顺手一起改」过不了第二问。
// 这条对现存唯一的 DEAD 项也有约束力（第一问），不是空真。
// 已在 `SERVED_L45` 里结案的那处同样要过这两问：结案项更需要留得住理由，
// 它是唯一一处 P0，也是唯一一处真的发生在决策点上的。
const DECISION_WORDS = /决定|放行|确认|提交|通过/;
for (const k of [...KNOWN_L45, ...SERVED_L45]) {
  checkTrue(`M1e ${k.file} 的 why 必须从用户视角说明（含「用户」），不许只写「文案要统一」`,
    String(k.why || '').includes('用户'), `why = ${JSON.stringify(k.why)}`);
  if (k.prio !== 'DEAD') {
    checkTrue(`M1e-2 ${k.file} 标 ${k.prio} 却没说明用户在那一刻做什么决定（不许按文件名字母序排期）`,
      DECISION_WORDS.test(String(k.why || '')), `why = ${JSON.stringify(k.why)}`);
  }
}

// M2：`?? 5` 这类「未知说成最低合法档」的兜底，全仓代码里必须一处不剩。
// 与 M1 不同，这一条没有豁免清单——它不是待修项，是零容忍项。
const q5 = [];
for (const file of walkSource(SRC_ROOT)) {
  if (/\?\?\s*5/.test(stripComments(readFileSync(file, 'utf8')))) {
    q5.push(file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/'));
  }
}
check('M2 全仓无 `?? 5` 兜底（未知不许冒充 L5）', q5, []);

// M3：把「级别→过程」的写死面从一个词扩到一组词，并且扫**全 `src`**。
//
// 触发原因：测试在契约 hash `9e04c383f0a82e7f` 上实测，K5b 只查「字段级正则」一个词，
// 于是「人工校验」可以随便写，四种谎话全部逃逸：
//   ③ 单行字面量里加「（人工校验）」      ④ 抽成常量 AVOID 掉字面量匹配
//   ⑤ `'…未记录' + '（人工校验）'` 两段拼接  ⑥ 换到第三个渲染点
// 它们的共同点是**只覆盖了一种写法**——这正是今天反复出现的那个坑
// （`STATUS_META` 六档零断言、`--aird-success` 零消费者、`ParseQualityBar` 靠 tree-shaking 活着）。
//
// 判据的形状因此要改：不是「某一句长得对不对」，而是**这些词在 `src` 里只准出现在一个地方**——
// 唯一出口 `utils/specPreReview.ts`（那里它们才是事实：L4 就是字段级正则）。
// 拼接、抽常量、换文件都拦得住，因为扫的是词本身。
//
// 豁免只有登记在 `KNOWN_L45` 里的那条 DEAD 欠账（`components/LinkSourceTag.tsx`，
// `ParseQualityBar` 全仓零调用方）。**不是给文件名开白名单**：任何新文件写这些词都会红，
// 而「把自己登记进去」这条路已被 M1d 堵住一半——已销账的文件不许再登记回来。
// NO_BASIS_WORDS 在 K5b 处已声明（同一作用域，M 段在它之后，直接用）。
const basisHits = [];
for (const file of walkSource(SRC_ROOT)) {
  const rel = file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/');
  if (rel === 'utils/specPreReview.ts') continue;   // 唯一出口，这里的词是事实
  for (const { line, text } of codeLines(readFileSync(file, 'utf8'))) {
    const w = NO_BASIS_WORDS.filter((x) => text.includes(x));
    if (w.length) basisHits.push(`${rel}:${line} [${w.join(' , ')}]`);
  }
}
check('M3 级别说明词只准出现在唯一出口（其余文件一律红，DEAD 欠账除外）',
  // 只需要「命中文件的集合」与「已登记欠账的文件集合」一致；
  // 行号变、词变多都不该让这条红，否则它会变成一条天天要改的断言。
  [...new Set(basisHits.map((h) => h.split(':')[0]))].sort(), KNOWN_FILES);

// M3b：M3 有一整个文件的豁免，而五句级别说明的正文**恰好就在那个文件里**。
//
// 实测（Chief 2026-11-15 拿真实代码做变异，跑 384 条）：
//   L1 加「（人工校验）」→ 失败 0     L2 加「（人工校验）」→ 失败 0
//   L1 加「≥L4」        → 失败 0     L1 加「L4/L5」      → 失败 2（K2 + M1，不是 M3）
//   L3 加「字段级正则」  → 失败 1（T2d 抓的）
// 也就是说 `人工校验` 与 `≥L4` 这两个词在唯一出口**内部零断言覆盖**，
// `字段级正则` 只有 T2d 管、且只查 L1–L3。
//
// 「唯一出口」这个豁免本身是对的：L4 说明里出现「字段级正则」是**事实**，
// 不能禁。缺点是它把「按文件豁免」当成了「按词有依据」——一个文件里
// 同时住着有依据的用法和没有依据的用法，文件级豁免分不开。
//
// 所以判据要下沉到**值**：不看它写在哪、由谁拼出来的，只看每个级别
// 实际返回的那句话里有没有不属于它的词。这样拼接、抽常量、换分支都拦得住。
//   L4 可以带「字段级正则」——因为 L4 就是字段级正则
//   L5 可以带「人工校验」  ——因为 L5 就是全部失败、转人工
//   其余级别出现 NO_BASIS_WORDS 里任何词都红（含 L4/L5 / ≥L4 / L4 或 L5，一步没级别配得上）
const LEVEL_WORD_ALLOWED = new Map([[4, ['字段级正则']], [5, ['人工校验']]]);

/** 值级扫描：抽成函数是为了让 M3b-c 能拿夹具证明它自己是活的。 */
function scanLevelWords(getText, levels = [1, 2, 3, 4, 5, null]) {
  const hits = [];
  for (const lv of levels) {
    const text = getText(lv);
    // 「函数不存在 / 返回非字符串」必须算失败，不能因为「没东西可查」就绿——
    // 这正是上午 `CONFIG_KEYS` 拼错那次一整条断言静默失效的形态。
    if (typeof text !== 'string' || text === '<缺失>') {
      hits.push(`L${lv} [<缺失>：出口不存在或未返回字符串]`);
      continue;
    }
    const allowed = LEVEL_WORD_ALLOWED.get(lv) || [];
    const bad = NO_BASIS_WORDS.filter((w) => text.includes(w) && !allowed.includes(w));
    if (bad.length) hits.push(`L${lv} [${bad.join(' , ')}]`);
  }
  return hits;
}

check('M3b 每句级别说明只许带本级别有依据的词（字段级正则只属 L4、人工校验只属 L5）',
  scanLevelWords(methodText), []);

// M3b-c 正向控制：判据本身必须先被证明是活的。
// 不拿真实代码当活性证据（那正是「改坏了也不红」的老路），用两副夹具：
// 一副干净的必须全绿，一副逐档塞假词的必须逐档点出来。
const M3B_CLEAN = {
  1: '直接解析', 2: '代码块提取', 3: '括号截取',
  4: '逐字段正则（字段级正则）', 5: '全部失败，需人工校验',
  null: '解析级别未记录',
};
const M3B_DIRTY = {
  1: '直接解析（人工校验）', 2: '代码块提取，≥L4 才需确认', 3: '括号截取（字段级正则）',
  4: '逐字段正则（字段级正则）', 5: '全部失败（人工校验）', null: '未记录 L4/L5',
};
check('M3b-c 干净夹具必须零命中', scanLevelWords((lv) => M3B_CLEAN[lv]), []);
check('M3b-c 脏夹具必须逐档点出来（1/2/3 与未知档，L4/L5 只带自己的词不红）',
  scanLevelWords((lv) => M3B_DIRTY[lv]).map((h) => h.split(' ')[0]).sort(),
  ['L1', 'L2', 'L3', 'Lnull']);

// M4：措辞不许跟着配置走。
//
// 产品经理给的理由比「保守一点更安全」硬：**写得越具体，越像真的**。`L4/L5` 恰恰
// 因为它像一份精确的工程结论才危险——用户没有理由怀疑它。而它的真假取决于
// `ResilientJsonParser` 的 `level >= config.getHumanConfirmMinLevel()`，这两个值
// （`human-confirm-min-level` 默认 4、`l5-human-confirm-enabled` 默认 true）
// 在 `AiParseConfig` 里**没有任何范围校验**：
//   调到 3 → `needsHumanConfirm=true` 可能只是 L3 → 写 L4/L5 把升级告警说丢了
//   调到 6 → 一个级别都不剩               → 写 L4/L5 就是编造
// 所以今天写「未记录」的理由不是它更保守，而是**它的真假不取决于任何配置**。
//
// 这条断言守的是这个理由**不被时间偷走**：前端一旦开始读这两个配置键，就说明
// 措辞开始跟配置走，那时「阈值调回默认 4 就可以写回 L4/L5」的想法就会有人提。
// 现状是前端一处都没读（实测 grep 为空），所以这是零容忍项，不留豁免。
// 键名必须逐字取自 `AiParseConfig` / `application.yml`，不要凭印象拼：
// 本轮首版把第二个键写成 `humanConfirm-min-level`（驼峰 + 连字符混拼），
// 而真实键是 `human-confirm-min-level`，于是这条断言在「代码里明明读了配置」时仍然全绿。
// 一条永远绿的判据比没有判据更糟——它会被当成已经有保护。
// 键名的**唯一真相**：逐字取自后端权威面，不凭印象拼，也不在别处再维护第二份清单。
//   AiParseConfig.java:39  private int     humanConfirmMinLevel  = 4;
//   AiParseConfig.java:38  @Value("${app.ai.parse.human-confirm-min-level:4}")
//   AiParseConfig.java:35  private boolean l5HumanConfirmEnabled = true;
//   AiParseConfig.java:34  @Value("${app.ai.parse.l5-human-confirm-enabled:true}")
//   application.yml:120    l5-human-confirm-enabled: ${AI_PARSE_L5_HUMAN_CONFIRM_ENABLED:true}
//   application.yml:122    human-confirm-min-level: ${AI_PARSE_HUMAN_CONFIRM_MIN_LEVEL:4}
const CONFIG_KEYS = [
  'humanConfirmMinLevel',
  'human-confirm-min-level',
  'l5HumanConfirmEnabled',
  'l5-human-confirm-enabled',
];

/** 扫代码行（注释已剥）里的配置键；抽成函数是为了让 M4c 能拿夹具喂它。 */
function scanConfigKeys(sources) {
  const hits = [];
  for (const { rel, src } of sources) {
    for (const { line, text } of codeLines(src)) {
      const w = CONFIG_KEYS.filter((x) => text.includes(x));
      if (w.length) hits.push(`${rel}:${line} [${w.join(' , ')}]`);
    }
  }
  return hits;
}

const SRC_SOURCES = walkSource(SRC_ROOT).map((file) => ({
  rel: file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/'),
  src: readFileSync(file, 'utf8'),
}));

check('M4 解析级别的措辞不许依赖配置（前端不得读取 human-confirm 相关配置键）',
  scanConfigKeys(SRC_SOURCES), []);

// ---------- M4 的正向控制：判据本身必须先被证明是活的 ----------
//
// 为什么 M4 需要这几条：2026-11-15 这一轮，M4 的键表把真键写成了
// `humanConfirm-min-level`（驼峰前缀 + 连字符后缀的杂种），而真键是
// `human-confirm-min-level`。于是「代码里明明读着被禁的配置键」时 M4 仍报 OK，
// 385 条断言一条不红。**一条永远绿的判据比没有判据更糟**——它会被当成已经有保护。
//
// 修好那一个字符只是修好「这一次」。下面三条守的是**这一类**：
//   M4b 键名必须在后端权威面里逐字存在（拼错/不存在的键当场指名）
//   M4c 扫描函数对含键的夹具必须逐个点出来（扫描逻辑或词表静默失效即红）
//   M4d 键名不得驼峰与连字符混拼（混拼键永远匹配不到任何东西）
//
// 关于「若某键命中数为 0 就 FAIL」这条要求的一个刻意偏离：**不能拿
// `frontend/src` 的命中数当活性证据**。M4 守的恰恰是「前端一个键都不许读」，
// 前端全 0 命中正是它要的结果；拿 0 命中来判死词，会让 M4 自己变成永远红。
// 所以键的活性改由两处证明：后端权威面（M4b，真值从哪来）+ 夹具（M4c，扫描是否还活着），
// 而死词判据照旧「命中数 0 → FAIL → 指名是哪个键」。

// M4b：键名的活性来自后端权威面，不是来自「我印象里它叫这个」。
// 只 checkout 了前端快照（没有 backend/）时不许崩、也不许伪造成「核过了」，打 SKIP。
const CONFIG_AUTHORITY_FILES = [
  join(FRONTEND, '..', 'backend', 'src', 'main', 'java', 'com', 'bank', 'aird', 'config', 'AiParseConfig.java'),
  join(FRONTEND, '..', 'backend', 'src', 'main', 'resources', 'application.yml'),
];
let authorityText = '';
let authorityRead = 0;
for (const f of CONFIG_AUTHORITY_FILES) {
  try { authorityText += readFileSync(f, 'utf8'); authorityRead += 1; } catch { /* 快照里可能没有后端 */ }
}
if (authorityRead === 0) {
  console.log('SKIP M4b 后端权威面不在此工作树（只 checkout 了前端快照），无法证明键名活性');
} else {
  const deadKeys = CONFIG_KEYS.filter((k) => !authorityText.includes(k));
  check('M4b 每个配置键都能在 AiParseConfig.java / application.yml 里逐字命中',
    deadKeys, []);
}

// M4c：夹具控制——扫描函数对「含键的文本」必须一个不落地点出来。
// 这条与真实源码无关，它只回答一个问题：词表和扫描逻辑今天还活着吗？
const CONFIG_FIXTURE = [
  { rel: 'fixture/camel.ts', src: 'const a = cfg.humanConfirmMinLevel;' },
  { rel: 'fixture/kebab.yml.ts', src: "const b = Number('human-confirm-min-level');" },
  { rel: 'fixture/camelFlag.ts', src: 'const c = flags.l5HumanConfirmEnabled;' },
  { rel: 'fixture/kebabFlag.ts', src: "const d = env['l5-human-confirm-enabled'];" },
];
const fixtureFound = new Set();
for (const h of scanConfigKeys(CONFIG_FIXTURE)) {
  const m = h.match(/\[(.*)\]$/);
  if (m) m[1].split(' , ').forEach((k) => fixtureFound.add(k));
}
const fixtureMissed = CONFIG_KEYS.filter((k) => !fixtureFound.has(k));
check('M4c 夹具喂给扫描函数时每个键都必须被点出来（扫描逻辑或词表静默失效即红）',
  fixtureMissed, []);

// M4d：形状守卫。键名要么全驼峰（aaaBbb），要么全连字符小写（aaa-bbb），不许混拼。
// 本轮那个 `humanConfirm-min-level` 正是混拼——它在词表里「看起来像真键」，
// 却永远匹配不到任何东西。M4b 也能抓它（后端查不到），这条抓得更早、更指名。
const hybridKeys = CONFIG_KEYS.filter((k) => /[a-z][A-Z]/.test(k) && k.includes('-'));
check('M4d 键名不得驼峰与连字符混拼（混拼键永远匹配不到任何东西）', hybridKeys, []);

// ---------- N. 假动作：没有后端落库，就不许有成功提示 ----------
//
// 产品口径（Chief 原话）：「前端自己 message.success 的操作，如果没有对应的后端落库，
// 就不许出现 success 提示。」这是今天唯一一件「假动作」——其余缺陷都是显示错误，
// 只有它会让用户以为自己完成了一次真实操作。
//
// 判据可机械核对：**所有** `onConfirm` 属性都是假动作的候选出口，
// 传进去的只有一句 toast 的，就是编的。后端没有补录接口（grep 补录 → 只命中注释）。
//
// 历史注记（2026-11-15）：这条最初只盯 `ParseLevelTag` 那三个补录调用点，注释写的是
// 「`onConfirm` 是 ParseLevelTag 里补录动作的唯一出口」。`1f00f05` 把整条演示链删掉之后
// 那三个调用点没有了——**判据的适用范围必须同时从「那三个」改成「所有 onConfirm」**，
// 否则它会随被测对象一起失效而没人发现（删掉的那个组件正是它当初唯一覆盖的对象）。
// 今天的实现扫全部 `onConfirm`，所以删了组件之后 N1 仍然有效。
// 判断它还有没有牙：`grep -rn "onConfirm\s*=" src` 今天 8 处、5 个文件；
// 其中 4 处后面确实跟着 `message.success`，但都是 `await xxxApi.remove(...)` 之后的
// 真动作，**本来就该被放过**。这说明 N1 守的是「单行 onConfirm 里直接弹成功」，
// 不是「假动作门禁」全部——多行回调它抓不到，`DeliverySetting` 那种
// 「localStorage + success」也不在它的范围内（那是另一类：决策没传出去）。
console.log('\n---------- N. 假动作：补录回调不许假报成功 ----------');
const fakeSuccess = [];
for (const file of walkSource(SRC_ROOT)) {
  const rel = file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/');
  codeLines(readFileSync(file, 'utf8')).forEach(({ line, text }) => {
    if (!/\bonConfirm\s*=/.test(text)) return;
    if (/message\.success/.test(text)) fakeSuccess.push(`${rel}:${line}`);
  });
}
check('N1 没有任何 onConfirm 回调假报成功（补录无后端落库）', fakeSuccess, []);

// N2：**编出来的计数**必须消失，不是「已留痕」这三个字。
//
// 第一版写成「代码里不许出现『已留痕』」，结果误报一条：
//   SpecPreReviewPanel.tsx:153  '…本次已留痕为失败。'
// 这句是真的——后端 `RealAiGateway.java:117/163/221` 三处 `recordFailure`，
// 502 时确实会落一条失败留痕。扫关键词会把真话一起扫掉。
//
// 真正要钉的是**前端自己数出来的 N**：`已留痕${Object.keys(values).length} 项`。
// N 由前端算，后端从没见过这些字段——这个计数才是编的。
// 判据因此收紧到「已留痕」后紧跟模板插值或数字，即「有人在这里报了一个数」。
const fabricatedCount = [];
for (const file of walkSource(SRC_ROOT)) {
  const rel = file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/');
  codeLines(readFileSync(file, 'utf8')).forEach(({ line, text }) => {
    if (/已留痕\s*(?:\$\{|\d)/.test(text)) fabricatedCount.push(`${rel}:${line}`);
  });
}
check('N2 代码里不再出现「已留痕 N 项」（N 由前端数，后端从未收到这些字段）', fabricatedCount, []);

// N3：**决策类动作必须真的发出去**——函数体里只写 localStorage、没有 API 调用，
// 后面还跟一句 `message.success`，就是「决策没生效却报成功」。
//
// 与 N1 的区别（别混）：
//   N1 守的是「单行 onConfirm 里直接弹成功」——toast 与动作在同一行的写法；
//   N3 守的是「整个动作根本没有后端调用」——**这才是更深的那个洞**。
//
// 为什么不能按「localStorage.setItem 后跟 3 行有没有 message.success」判：
// 实测 HEAD `ca4eecd` 上 `grep -rn "localStorage.setItem" -A3 src | grep -c message.success`
// = **0**，而真实的漏报就在那儿——
//   写  utils/delivery.ts:81        localStorage.setItem(STRATEGY_KEY, …)
//   调  pages/DeliverySetting.tsx:200 setXrepoStrategy(reqId, v)
//   报  pages/DeliverySetting.tsx:202 message.success(…)
// 三者隔着一次函数调用和两个文件，`-A3` 永远数不到。**那 0 不是「干净」，是「漏报」。**
//
// 所以判据换成追「这个动作有没有碰后端」：抓 `const xxx = (…) => {` 到匹配的 `};`
// 这一段函数体，若体内既没有任何 `*Api.` 调用、也没有 `await` 网络动作，
// 却有 `message.success`，就报出来。
const DELIVERY_SRC = readFileSync(join(SRC_ROOT, 'pages', 'DeliverySetting.tsx'), 'utf8');
const strategyFnStart = DELIVERY_SRC.indexOf('const changeStrategy = (v:');
const strategyFn = strategyFnStart < 0
  ? ''
  : DELIVERY_SRC.slice(strategyFnStart, DELIVERY_SRC.indexOf('\n  };', strategyFnStart) + 4);
checkTrue('N3-1 找得到 changeStrategy 的函数体（判据自身活体检查）', strategyFn.length > 100,
  `实际切到 ${strategyFn.length} 字符`);
// **必须剥注释再判。** 函数体里那段说明本身带着 `message.success` 这几个字
// （它写的是「原先是 message.success(...)」），不剥的话判据会把自己的解释算成违规——
// 我自己第一版就这么红了，红得毫无意义。`codeLines` 已经在本文件里用于 N1。
const strategyCode = codeLines(strategyFn).map((c) => c.text).join('\n');
checkTrue('N3-2 changeStrategy 不许用 message.success（决策没到后端，报成功就是编的）',
  !/message\.success/.test(strategyCode), '仍在用 message.success');
checkTrue('N3-3 changeStrategy 必须明确写出「不会提交到后端 / 会丢」（诚实提示）',
  /不会随需求提交到后端|仅保存在本地/.test(strategyCode),
  `实际文案：${JSON.stringify(strategyCode.slice(0, 200))}`);
// 反向锁：把它改回 message.success 立刻红（上面 N3-2 已覆盖），
// 但如果有人把提示整个删掉、函数体只剩 setXrepoStrategy + setStrategy，
// N3-2 会绿而用户连「这个值会丢」都不知道了 —— 所以 N3-3 一起守。

// N3-4：**卡片标题也必须说实话**（产品经理 2026-11-15 的第一条判据）。
//
// 只改 toast 是不够的。实测当时那一屏上三处同时在说「这个配置已生效」：
//   :84   useState(getXrepoStrategy(reqId))        ← 刷新后仍显示上次选的值
//   :200  setXrepoStrategy(reqId, v)               ← 仍写 localStorage
//   :507  title「统一提交策略（可配 · xrepo-strategy）」+ 紫色 Tag
//
// toast 说了「仅保存在本地」，但旁边那条让它可信的线还在——用户会读成
// 「存本地但生效了」。**文案改了、让它显得可信的周边没改，等于把不生效的值包装得更像真的。**
//
// 保留 localStorage 读写是对的（删掉会让用户切页丢选择，那是真实的功能退步）；
// 要改的是标题：`可配`→`未接后端`，`xrepo-strategy`（内部配置键名）不许印在界面上，
// 紫色 Tag 降成 default（紫色在站内表示「已生效的配置」）。
const deliveryCode = codeLines(DELIVERY_SRC).map((c) => c.text).join('\n');
checkTrue('N3-4 策略卡片标题必须写明「未接后端 / 仅本机记忆」（不许写「可配」冒充已生效）',
  /未接后端|仅本机记忆/.test(deliveryCode), '标题仍在冒充已生效配置');
checkTrue('N3-5 界面文案里不许出现内部配置键名 `xrepo-strategy`（那是 localStorage 的 key）',
  !/xrepo-strategy/.test(deliveryCode), '内部键名被印在用户界面上');
checkTrue('N3-6 策略 Tag 不许用 purple（站内紫色 = 已生效配置，此值未生效）',
  !/Tag color="purple">\{strategy/.test(deliveryCode), 'Tag 仍是紫色');
// 反向锁：localStorage 读写必须保留。**不许为了消灭一个虚假承诺去删掉一个真实功能**，
// 删了用户切页就丢选择。这条守的是「别把 N3-4 修过头」。
checkTrue('N3-7 localStorage 读写必须保留（删了会让用户切页丢选择，是功能退步）',
  /setXrepoStrategy\(reqId, v\)/.test(deliveryCode) && /getXrepoStrategy\(reqId\)/.test(deliveryCode),
  'localStorage 读写被删掉了');
//
// 判据的边界（写清楚，免得下一个人以为 N3 能抓全部假动作）：
// 它只检查这一个已知函数。**通用版（扫全部函数体）需要按括号配对切函数**，
// 属下一批；今天先用「已知样本被钉死」这一半，比一个扫不全的通用正则更可靠。

// ---------- P. PING 的后端说明文案必须真的到得了界面 ----------
//
// 后端 `AiRuntimeStatusService` 的 `pingMessage` 把「这次测试连接到底算不算成功、
// 不成功是哪一种」算成了一句话，DTO `ModelConfigTestVO` 也有 `message` 字段，
// **但前端 `SystemManage.tsx` 的 `ok=true` 分支把它丢了**，硬编码成「连通正常 · {n} ms」。
// 于是用户点多少次「测试连接」，看到的都是同一句，与后端算出的是哪一种毫无关系。
//
// 上面这两句**不写档位数量、不写后端行号**，因为这两个数都会变：
//   · 档位数量——后端加一档，这里的数字就成了假话；
//   · `.java:NN`——方法挪一行就作废，而且改的往往不是这句话。
// 写具体数字的版本我已经写过一次（就是被 PING-D 判红的那一版），教训记在这：
// **注释里抄一个会随别的文件变化的数，没有任何机制能让它保持同步；那就只写谁负责。**
// 想知道现在分几种情况，去读 `pingMessage` 本身，别读这里。
//
// 这条禁令由下面的 PING-D 判据守着——**判据自己的说明书也得有判据**，
// 否则今天修的第六例会以第七例的形式长回来。
//
// 这就是「算好了没人看见」那一类：值是对的，但没有任何路径能让用户看到它。
//
// 判据必须**剥注释再判**：我把改法连理由一起写进了源码注释，注释里必然出现
// 「连通正常」四个字（那是原文引用）。不剥的话这条判据会把自己的解释算成违规，
// 和 N3-2 第一版踩的是同一个坑。
const SYSTEM_MANAGE_SRC = readFileSync(join(SRC_ROOT, 'pages', 'SystemManage.tsx'), 'utf8');
const SYSTEM_MANAGE_CODE = codeLines(SYSTEM_MANAGE_SRC).map((c) => c.text).join('\n');
check('P1 SystemManage 真代码里不再硬编码「连通正常」（该句必须来自后端 res.message）',
  /连通正常/.test(SYSTEM_MANAGE_CODE) ? ['SystemManage.tsx 仍有硬编码'] : [], []);
// P2 是 P1 的**反向锁**：只删掉那句话、不接 res.message，也会让 P1 变绿。
// 没有 P2，删掉整段渲染同样能过——那比硬编码更糟（用户什么都看不到）。
checkTrue('P2 ok 分支必须读 res.message（只删不用 = 用户什么都看不到）',
  /res\.message/.test(SYSTEM_MANAGE_CODE), 'ok 分支没读 res.message');
// P3：`res.message` 为空时必须有兜底，且**不许是空白**。
// 空白会被读成「连通但没信息」，比一句明说「后端未返回说明」更糟。
//
// **必须切片到 ok 分支里判，不能全文正则。** 我第一版写成
// `checkTrue(/res\.message\s*\|\|/.test(SYSTEM_MANAGE_CODE), ...)`，
// 而**失败分支里也有 `res.message || '测试失败'`**，于是把 ok 分支的兜底删掉
// （`const okText = res.message;`）判据照样绿——变异 M3 红 0，实测抓出来的。
// 今天的第 5 次假绿，错法还是同一个：**全文扫描 + 目标词在别处也出现**。
//
// 切片边界：从 `if (res.ok)` 到它自己的 `}` 为止。**不能用 `indexOf('return (')` 往后
// 数固定字符**——我第二版就是这么写的，+400 字符正好把失败分支的 `res.message ||` 圈进来，
// M3 依旧红 0。切到 `\n        }`（8 空格缩进的右花括号）才是这条 if 的出口。
const okBranchStart = SYSTEM_MANAGE_CODE.indexOf('if (res.ok)');
const okCloseOffset = okBranchStart < 0
  ? -1
  : SYSTEM_MANAGE_CODE.slice(okBranchStart).search(/\n\s{8}\}/);
const okBranch = okBranchStart < 0 || okCloseOffset < 0
  ? ''
  : SYSTEM_MANAGE_CODE.slice(okBranchStart, okBranchStart + okCloseOffset);
checkTrue('P3-0 切到了 ok 分支（判据自身活体检查）', okBranch.length > 100,
  `实际切到 ${okBranch.length} 字符`);
// 反向锁：切片里**不许**出现失败分支那句，否则这条判据又会退化成全文扫描。
checkTrue('P3-0b 切片必须只含 ok 分支（不得把失败分支圈进来）',
  !/测试失败/.test(okBranch), `切片里出现了失败分支的文案：${JSON.stringify(okBranch.slice(-120))}`);
checkTrue('P3 res.message 为空时必须回落到非空兜底（不许渲染成空白）',
  /res\.message\s*\|\|/.test(okBranch), 'ok 分支里没有兜底');
// P4：兜底文案不许再出现「连通正常」——否则 P1 与 P3 互相拆台：
// 为了让 P3 有兜底而写回那四个字，P1 就红；为了 P1 而不写兜底，P3 就红。
// 这条把两者钉在不冲突的写法上：说「已连通」，不说「连通正常」。
const okFallback = /res\.message\s*\|\|\s*'([^']*)'/.exec(okBranch);
checkTrue('P4 兜底文案不得复用「连通正常」四个字（否则 P1/P3 互相拆台）',
  okFallback !== null && !/连通正常/.test(okFallback[1]),
  `实际兜底：${JSON.stringify(okFallback && okFallback[1])}`);

// PING-C：ok 分支的注释**不许描述后端有几个档**。
//
// 命名用 PING-C 而不是 P5：`P1..P7` 在 R15/预评审段已经被占用了
// （`P5 闸「否定结论词 + 缺陷名词」`、`P6 定语…`、`P7 对照…`），
// 同前缀两套含义会在看输出时混淆。**编号重复本身就是一种「两份东西共用一个名字」**。
//
// 为什么单独钉这一条：同一处注释我写了三版，三版都是假话，而且方向相反——
//   第 1 版「后端已经把各档说明算好了」——写的时候后端还没分档；
//   第 2 版「后端实际只有两档」——写的时候后端已经分成四档（`073b1e3`）；
//   第 3 版我又想写「后端现在输出四档说明」，写完自己核了一遍，同一秒它也可能是旧快照。
//
// 三版共同的错法不是「写错」，是**在注释里抄一个会变的数**。
// 后端加一档，注释就变假话；而人读注释正是为了跳过检查，于是假话比没有注释更贵。
//
// 所以这条判据问的不是「写对了吗」，是「**它凭什么能一直是真话**」：
// 一个会随别的文件变化的数字，放在这里没有任何机制能保持同步 —— 那就干脆不许放。
// 正确写法只写责任归属（文案来自后端 pingMessage），档位数量去读那个方法。
//
// 这条是**长期断言**，不是本批收口判据：后端将来无论是三档、五档还是改成一个枚举，
// 这条都不该重新变红，因为它禁的是「抄数字」这个动作本身，不是某个具体的数。
// **切片必须取自 `SYSTEM_MANAGE_SRC`（未剥注释的原文），不能取自 `SYSTEM_MANAGE_CODE`。**
// 第一版我写的是 `SYSTEM_MANAGE_CODE`，而那是 `codeLines()` 剥掉注释后的结果，
// 于是 `okCommentLines.length` 恒为 0、PING-C-0 直接红（实测「实际注释 0 字符」）。
// 这条判据要查的对象**恰好是被剥掉的那部分**，取错变量等于永远看不到它。
//
// **起点和长度必须取自同一个坐标系。** 第二版改成从 SRC 切片后仍留着 bug：
// 起点 `SRC.indexOf('if (res.ok)')` 取自 SRC，长度却用 `okCloseOffset`——那是 CODE 上的偏移。
// CODE 比 SRC 短（注释被剥掉），于是切片提前 638 字符截断，ok 分支后半段的 6 条注释
// 落在框外，而 PING-C-0 只查 `length > 80`，照样绿。
// 实测：往被漏扫的注释里注入「后端现在输出四档说明」，PING-C 命中 0 个——假绿。
// 现在起点和长度都在 SRC 上算，并用 PING-C-0c 证明它切到了真代码（`okText`）。
const okRawStart = SYSTEM_MANAGE_SRC.indexOf('if (res.ok)');
const okRawCloseOffset = okRawStart < 0
  ? -1
  : SYSTEM_MANAGE_SRC.slice(okRawStart).search(/\n\s{8}\}/);
const okBranchRaw = okRawStart < 0 || okRawCloseOffset < 0
  ? ''
  : SYSTEM_MANAGE_SRC.slice(okRawStart, okRawStart + okRawCloseOffset);
const okCommentLines = (okBranchRaw.match(/^\s*\/\/.*$/gm) || []).join('\n');
checkTrue('PING-C-0 ok 分支切片里确实有注释（判据自身活体检查）', okCommentLines.length > 80,
  `实际注释 ${okCommentLines.length} 字符`);
// 正面控制：注释必须点名后端方法，否则「不写档数」可以靠整段删注释来满足，
// 而删掉注释等于把「为什么不能在这里拼文案」的理由也一起删了。
checkTrue('PING-C-0b 注释必须点名文案来源（`AiRuntimeStatusService`），不许靠删注释过关',
  /AiRuntimeStatusService/.test(okCommentLines), '注释里没点名后端方法');
// 核心：注释里不许出现「两档 / 三档 / 四档 / N 档」这类会过期的计数。
checkTrue('PING-C 注释不许抄后端档位数量（该数随后端变化，抄一次假一次）',
  !/[两二三四五六七八九十0-9]\s*档/.test(okCommentLines),
  `注释里出现档位计数：${JSON.stringify((okCommentLines.match(/[两二三四五六七八九十0-9]\s*档/g) || []))}`);

// PING-C-0c：切片必须和它要查的东西**同源**。这条是上面那个 bug 的活体检查。
// 第一版 `okBranchRaw` 的**起点**取自 `SYSTEM_MANAGE_SRC`、**长度**取自 `SYSTEM_MANAGE_CODE`
// 上的 `okCloseOffset`——两个坐标系混用。CODE 比 SRC 短（注释被剥掉了），
// 于是长度不够，切出来的 9 条注释里有 6 条被截在框外，而 PING-C-0 只查 `length > 80`，照样绿。
// 实测：往被漏扫的那几条注释里注入「后端现在输出四档说明」，PING-C 命中 0 个——假绿。
// 判据：原文切片里必须出现 ok 分支的**真代码**，证明它切到头了。
checkTrue('PING-C-0c ok 分支原文切片必须切到真代码（防「起点取 SRC、长度取 CODE」混坐标）',
  /okText/.test(okBranchRaw),
  `原文切片里没有 okText，末 100 字符：${JSON.stringify(okBranchRaw.slice(-100))}`);

// PING-D：PING-C 只守 `SystemManage.tsx` 的注释，**判据文件自己的注释没人守**——同一个坑的第六例。
//
// P 段开头那段背景说明原来写的是（原文已删，见下）：
//   「后端 `AiRuntimeStatusService.java:80-87` 把四档说明算好了（…）」
// 两处都会过期，而且是两种不同的过期法：
//   · `.java:80-87`——后端方法挪一行就作废（`pingMessage` 现在不在那儿）；
//   · 「四档」——今天是四档，明天三档五档，这个词自己会漂。
//
// 更要紧的是第三点：**同样的「四档」在不同提交上指的不是同一批档位**。
// `a0535c` 前后那版是（连通正常 / 达到 token 上限 / 正文为空 / 正常），
// `073b1e3` 那版的第四条是「上游未返回 finish_reason」——都是四个，切法不同。
// 所以就算行号对上了，「四档」这个词也可能已经指另外四件事。
//
// PING-C 管不到这里：它扫的是 `SystemManage.tsx`。这条补的是**判据自己的说明书**。
//
// 作用域要卡准，不能全文件扫：P 段后半段大量引用「第 1 版写了两档 / 第 3 版想写四档」
// 这类**历史错话的原文**，那是解释为什么要有这条判据，删掉等于把理由删了。
// 所以只扫 P 段开头到第一行代码之间的背景说明——那一段的职责是**陈述后端现状**，
// 它才必须一直是真话。
//
// **锚点必须唯一定位，不能用宽前缀。** 第一版我写 `indexOf('// ---------- P. ')`，
// 而文件里第一次出现它的地方是 :873 的 `P. D13`（另一段也叫 P.），于是切片
// 从 :873 一路跨到 :1946，把 R15 那一段十几处 `.java:NN` 全卷进来——判据红了，
// 但红的是别人的文字。**这又是「探针只认一种写法」，第 7 次，而且是判据自己犯的。**
// 所以锚点用 `P. PING`，并加 PING-D-0c 证明切到的是 PING 段而不是 D13 段
// （照 PING-C-0c 那一档：验证切片本身，不验证长度）。
const CONTRACT_SELF = readFileSync(join(HERE, 'spec-pre-review-contract.test.mjs'), 'utf8');
const P_INTRO_START = CONTRACT_SELF.indexOf('// ---------- P. PING');
const P_INTRO_END = CONTRACT_SELF.indexOf('const SYSTEM_MANAGE_SRC =');
const P_INTRO = P_INTRO_START >= 0 && P_INTRO_END > P_INTRO_START
  ? CONTRACT_SELF.slice(P_INTRO_START, P_INTRO_END)
  : '';
const P_INTRO_COMMENTS = (P_INTRO.match(/^\s*\/\/.*$/gm) || []).join('\n');
/** 会过期的两类抄写：档位计数、后端文件行号。返回命中片段，判据用「期望 []」比较。 */
function staleClaims(text) {
  const counts = (text.match(/[0-9两二三四五六七八九十]\s*档/g) || []);
  const lineNos = (text.match(/\.java:\d+(-\d+)?/g) || []);
  // 「四档」在段里出现两次：`P.` 段的标题行（描述这一节守什么）和背景说明里的引用。
  // 标题行也照样算——它同样会被读成「后端现在四档」，不能因为它在标题里就豁免。
  return [...counts, ...lineNos];
}
checkTrue('PING-D-0 P 段背景说明切片非空（判据自身活体检查）',
  P_INTRO_COMMENTS.length > 100, `实际 ${P_INTRO_COMMENTS.length} 字符`);
// PING-D-0c：**切片必须切到 PING 段本身，不是别的 P 段。**
// 这一条是上面那个 bug 的活体检查，形状照抄 PING-C-0c：验证检查者自己。
// 第一版锚点写成 `// ---------- P. `，落到 :873 的 `P. D13` 段，跨了 1073 行，
// 别人那段的 `.java:NN` 全被判出来，而 PING-D-0 只查长度，照样绿。
// 判据：切片里必须出现 PING 段的独有内容（`ModelConfigTestVO`），且不许出现 D13 段的内容。
checkTrue('PING-D-0c 切片必须切到 PING 段本身（防宽前缀锚点落到别的 P 段）',
  /ModelConfigTestVO/.test(P_INTRO_COMMENTS) && !/D13/.test(P_INTRO_COMMENTS),
  `切片首 80 字符：${JSON.stringify(P_INTRO_COMMENTS.slice(0, 80))}`);
// 正向控制：同一套判据必须认得出「它该抓的坏样子」，否则下面那条恒绿也是空的。
// 样本照抄bug 的原形（不是造一个新错法），这样它红了才等于「原文那两处会被抓」。
check('PING-D-0b 正向控制：staleClaims 认得出档位计数与后端行号',
  staleClaims('// 后端 `AiRuntimeStatusService.java:80-87` 把四档说明算好了'),
  ['四档', '.java:80-87']);
check('PING-D P 段背景说明不许抄后端档位数量与后端文件行号（都会过期，只写谁负责）',
  staleClaims(P_INTRO_COMMENTS), []);

// ---------- O. ParseLevelTag 整条演示链已被移除 ----------
//
// 为什么不是「改成 quality={undefined}」而是整段删：留一个永远 undefined 的 prop，
// 下一个人会以为"这里本来要传数据、忘了传"，真相是整个组件都是 v1.1 演示态。
//
// 为什么用「文件必须不存在」而不是「grep 某个字符串为 0」：
// 字符串判据能靠换个写法绕过（把文案抽成常量、把值藏进 map），而
// **文件不在，就没法渲染任何东西**。这是唯一绕不过的判据。
//
// 它同时也是「不许从 git 历史里捞回来」的闸：有人恢复这个文件，这条立刻红。
console.log('\n---------- O. ParseLevelTag 演示链已移除 ----------');
const PARSE_TAG_FILE = join(SRC_ROOT, 'components', 'ParseLevelTag.tsx');
let parseTagExists = true;
try { readFileSync(PARSE_TAG_FILE); } catch { parseTagExists = false; }
checkTrue('O1 ParseLevelTag.tsx 必须不存在（整条演示链已删，不许从历史捞回）',
  !parseTagExists, '文件仍在');

// O2：调用点归零。O1 已保证组件不在，这条防的是「有人重建组件后忘了这条规矩」时
// 至少还有一道闸——两道一起才叫"组件和用法都不许回来"。
const callSites = [];
for (const file of walkSource(SRC_ROOT)) {
  const rel = file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/');
  const src = readFileSync(file, 'utf8');
  if (/<ParseLevelTag\b/.test(src)) callSites.push(rel);
}
check('O2 全仓无 <ParseLevelTag 调用点', callSites, []);

// O3：`PARSE_PRESETS` 必须一处不剩（组件删了，这个常量表也该随之消失）。
// Chief 提到的「= 1」是清理完成后的副产物；这里直接断 0 更严格，
// 因为连定义都不该留——留着就是一份没人读的假数据，正等着下一个人接回去。
const presets = [];
for (const file of walkSource(SRC_ROOT)) {
  const rel = file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/');
  const src = readFileSync(file, 'utf8');
  if (/PARSE_PRESETS/.test(src)) presets.push(rel);
}
check('O3 全仓无 PARSE_PRESETS（假数据表随组件一起删，不留悬空定义）', presets, []);

// ---------- Q. 变异残留门禁 ----------
//
// 为什么这条值得单独设一道闸：`19873cf` 把 AiRunRecorder.java:304 的
// `m.remove(PARSE_LEVEL_KEY);` 换成了 `/* MUTANT */` 并**提交进了主干**，
// 靠 `efb86d7` 才补回来。也就是说主力测试当时是绿的（4 条红抓得住，
// 但那 4 条只在变异还在的时候跑过），而仓库里留了一段假代码。
//
// 变异验证的流程是「改 → 跑 → 还原」，中间任何一步被打断（切去回别的消息、
// 被别的进程清掉 target、忘了还原就 commit），残留就留在工作区里。判据只有
// 一行成本，但它抓的是"人"而不是"代码"，这类闸最便宜也最容易省掉。
//
// 扫两侧：只扫前端会漏掉后端那份残留（正是本案）。
//
// 不复用 walkSource 的两个原因：它只收 .ts/.tsx（扫不到 .java），
// 而且不过滤目录——backend 下的 target/ 是构建产物，既慢又可能带着
// 上一轮变异编译出来的旧副本，扫它会把"源码干净"误报成"有残留"。
const MUTANT_SKIP_DIRS = new Set(['target', 'build', 'dist', 'node_modules', '.git']);
function collectMutantFiles(dir, out = []) {
  let names;
  try {
    names = readdirSync(dir);
  } catch {
    return out;
  }
  for (const name of names) {
    if (MUTANT_SKIP_DIRS.has(name)) continue;
    const p = join(dir, name);
    let st;
    try {
      st = statSync(p);
    } catch {
      continue;
    }
    if (st.isDirectory()) collectMutantFiles(p, out);
    else if (/\.(java|kt|ts|tsx|js|jsx|mjs)$/.test(name)) out.push(p);
  }
  return out;
}
function collectMutants(root, label) {
  const hits = [];
  let exists = false;
  try {
    exists = statSync(root).isDirectory();
  } catch {
    exists = false;
  }
  if (!exists) {
    // 目录不存在（只 checkout 了前端的快照）时不能崩，也不能伪造成"扫过且干净"。
    console.log(`SKIP ${label} 目录不存在：${root}`);
    return hits;
  }
  for (const file of collectMutantFiles(root)) {
    const src = readFileSync(file, 'utf8');
    if (!/MUTANT/.test(src)) continue;
    const rel = file.slice(root.length + 1).replace(/\\/g, '/');
    src.split('\n').forEach((line, i) => {
      if (/MUTANT/.test(line)) hits.push(`${label}/${rel}:${i + 1}`);
    });
  }
  return hits;
}
console.log('\n---------- Q. 变异残留门禁（grep MUTANT 必须为 0） ----------');
// 仓库根。Q1 走 `git grep HEAD`、Q1b 走 `git status` + 按路径读文件，两处都要拼绝对路径。
const REPO_ROOT_FOR_Q = join(FRONTEND, '..');
// **Q1 读 HEAD，不读工作区。** 2026-11-15 Chief 批准了这个改法，理由是判据的观测对象选错了：
// 它想测的是「有没有变异残留进了仓库」，而工作区在别人跑变异时**天然是脏的**。
// 这一处判据今天误报了四次，四次都是别人的实验窗口（12:47 后端那 45 秒、13:38:30、
// 13:46:38、13:47:26），每次都要花时间自证「不是我改的」。
// **判据扫一个随时被改的目录，报出来的就不是证据。**
//
// Q1 报的路径还必须**能照着找到文件**。原来前端那一路传的是 `SRC_ROOT`（= frontend/src），
// 而 `rel` 是 `file.slice(root.length+1)`，于是报出来是 `frontend/java/...`——少了 `src/`。
// 扫描没漏文件，但收到报警的人会先去确认「这文件是不是不存在」。
const collectMutantsFromHead = (rev, paths) => {
  // `git grep -n MUTANT <rev> -- <paths>`：退出码 1 表示零命中（正常），不要当失败。
  let out = '';
  try {
    out = execFileSync('git', ['grep', '-n', 'MUTANT', rev, '--', ...paths], {
      cwd: join(FRONTEND, '..'), encoding: 'utf8',
    });
  } catch (e) {
    out = e && typeof e.stdout === 'string' ? e.stdout : '';
  }
  const hits = [];
  for (const line of out.split('\n')) {
    if (!line) continue;
    // 形如 `HEAD:frontend/src/x.ts:12:...` 或 `HEAD:backend/src/main/.../y.java:8:...`
    const m = /^[^:]+:([^:]+):(\d+):/.exec(line);
    if (!m) continue;
    // 扫描器自己的代码（本文件）里的 MUTANT 字样是字符串字面量，不是残留。
    if (m[1].endsWith('spec-pre-review-contract.test.mjs')) continue;
    hits.push(`${m[1]}:${m[2]}`);
  }
  return hits;
};
const mutantHits = collectMutantsFromHead('HEAD', ['frontend/src', 'backend/src/main']);
check('Q1 HEAD（不是工作区）里不得出现 MUTANT 残留', mutantHits, []);

// Q1b：**还原门禁**。Q1 读 HEAD 之后，「变异跑完忘了还原」就没人管了
// （HEAD 干净、工作区脏）。所以这条专门盯工作区，但它**不能**写成「工作区不许有 MUTANT」
// ——那又会把别人正在跑的实验当问题，正是 Q1 刚刚摆脱的那个错误。
//
// 判据：工作区有 MUTANT，且**这些文件在最近 N 分钟内没被改动过**。
// 正在跑变异的人一定在持续写文件；跑完忘了还原的人会留下一个静止的脏文件。
// 静止 = mtime 早于 10 分钟前。这是「能不能红」的关键：
//   - 别人的实验窗口  → mtime 是新的 → 绿（不误报）
//   - 忘了还原        → mtime 是旧的 → 红（真报）
// 用 `git diff --name-only` 拿工作区改动（含未跟踪用 --others），不自己 walk，
// 这样它和 Q1 的观测对象正好互补：Q1 看库里，Q1b 看工作区。
const WORKTREE_STALE_MS = 10 * 60 * 1000;
const worktreeMutants = [];
{
  let changed = '';
  try {
    changed = execFileSync('git', ['status', '--porcelain', '--', 'frontend/src', 'backend/src/main'],
      { cwd: join(FRONTEND, '..'), encoding: 'utf8' });
  } catch { changed = ''; }
  const now = Date.now();
  for (const line of changed.split('\n')) {
    if (!line.trim()) continue;
    const rel = line.slice(3).trim().replace(/^"|"$/g, '');
    if (!rel || rel.endsWith('spec-pre-review-contract.test.mjs')) continue;
    const abs = join(REPO_ROOT_FOR_Q, rel);
    let src = '';
    try { src = readFileSync(abs, 'utf8'); } catch { continue; }
    if (!/MUTANT/.test(src)) continue;
    let ageMs = 0;
    try { ageMs = now - statSync(abs).mtimeMs; } catch { ageMs = 0; }
    if (ageMs > WORKTREE_STALE_MS) {
      worktreeMutants.push(`${rel}（已静止 ${Math.round(ageMs / 60000)} 分钟，疑似跑完忘还原）`);
    }
  }
}
check(`Q1b 工作区里的 MUTANT 不许静止超过 ${WORKTREE_STALE_MS / 60000} 分钟（正在跑的变异放行）`,
  worktreeMutants, []);

// Q2：Q1 报出来的每一条路径都必须真的存在。这条守的是 Q1 报警的**可用性**，
// 不是重复扫一遍——路径错了的警报和不报一样，甚至更糟（会让人先怀疑文件本身）。
const mutantPathProblems = mutantHits
  .map((h) => {
    const rel = h.slice(0, h.lastIndexOf(':'));
    return existsSync(join(REPO_ROOT_FOR_Q, rel)) ? null : `${h} → ${join(REPO_ROOT_FOR_Q, rel)} 不存在`;
  })
  .filter(Boolean);
check('Q2 Q1 报出的路径必须都能照着找到（路径错 = 警报无效）', mutantPathProblems, []);

// ---------- S. 三态落地：`Boolean()` 不许把「不知道」压成「不需要」 ----------
//
// 产品经理与 Chief 各自独立指出同一件事：`Boolean(x)` 把 `null` 和 `false` 压成同一个值。
// 只要 VO 还是 `boolean`，「留痕缺失」到前端就必然变成 `false`，于是
// `ConfirmBar.tsx:282` 的 `{needsHuman === true && (` 不渲染勾选框——
// **而门禁在上游是 fail-closed 会拦，用户于是被锁在门外，且屏幕上没有任何可勾的地方。**
//
// 这不是「文案不好看」，是「界面表达了我们并不知道的事，并且让用户无路可走」。
// 三态要真的到得了界面，三处必须同时改，缺一处就退化：
//   ① 后端 `AiExecutionVO.needsHumanConfirm` 从 `boolean` 变 `Boolean`（含 `parseLevelState`）
//   ② `frontend/src/api/ai.ts` 的类型跟着改（`boolean | null`）
//   ③ 两处 `Boolean(...)` 摊平点改成不压平
// 断言按「三处都在」写，因为改一处的中间态是**比现在更糟**的：
// VO 变三态但前端还压平 → 看起来修了、实际更隐蔽。
const AI_API_TS = readFileSync(join(FRONTEND, 'src', 'api', 'ai.ts'), 'utf8');
const HOOK_SRC = readFileSync(
  join(FRONTEND, 'src', 'hooks', 'useHumanConfirmFlag.ts'), 'utf8');
const HOOK_CODE = stripComments(HOOK_SRC);
const VO_JAVA = readFileSync(join(FRONTEND, '..', 'backend', 'src', 'main', 'java',
  'com', 'bank', 'aird', 'dto', 'ai', 'AiExecutionVO.java'), 'utf8');

// S1：三态必须能穿过接口层。VO 仍是原始类型则「不知道」在序列化前就没了。
checkTrue('S1 AiExecutionVO.needsHumanConfirm 必须是 Boolean（不是 boolean），否则「不知道」出不了后端',
  /\bBoolean\s+needsHumanConfirm\b/.test(VO_JAVA),
  '仍是 boolean → null 在 VO 构造期就被压成 false，前端拿不到三态');

// S2：接口契约要说出「这条路径没有解析链」，不能只给 Integer parseLevel。
// 产品经理定死：`parseLevelState: APPLIED | NOT_APPLICABLE | UNKNOWN` 与 `Integer parseLevel`
// **并列不合并**——合并就等于让「不适用」和「未知」共用 null，那正是要治的病。
checkTrue('S2 AiExecutionVO 必须有 parseLevelState（与 parseLevel 并列，不许合并成一个字段）',
  /\bString\s+parseLevelState\b/.test(VO_JAVA),
  '没有该字段 → 前端只能靠 stage 白名单反推，等于把「哪些阶段有解析链」写成第二份契约');

// S3：前端类型不许比后端窄。后端给了三态、前端声明成 boolean，TS 会把 null 当非法，
// 下一个人就会顺手 `?? false` 补一个默认值——谎话从类型定义处进来。
checkTrue('S3 前端 AiExecutionVO.needsHumanConfirm 必须允许 null（与后端三态对齐）',
  /needsHumanConfirm\??\s*:\s*boolean\s*\|\s*null/.test(AI_API_TS),
  '前端类型仍是 boolean → 三态在类型层就被抹平');

// S4：两处摊平点。判据不看 `Boolean(` 出现过几次（那样会把正当用法也算上），
// 只要求这两处的赋值语句里不出现把 `needsHumanConfirm` 包进 `Boolean(` 的写法。
const FLATTEN_SITES = [
  { file: 'pages/detail/ConfirmBar.tsx', code: CONFIRM_SRC, label: '④ 门禁确认条' },
  // 传**原始源码**，不要再套一层 stripComments：`codeLines` 自己会逐行吞注释并保留
  // 原行号，先剥一遍会让行号整体前移（第一次就报成 :50，实际是 :70）。
  { file: 'hooks/useHumanConfirmFlag.ts', code: HOOK_SRC, label: '通用 hook' },
];
const flattened = [];
for (const site of FLATTEN_SITES) {
  // 只看代码层：注释里解释「为什么不能 Boolean()」是正常的，不该被算成违规。
  // `codeLines` 本身就是逐行吞注释、保留原行号的版本（M 段定义的），直接用。
  for (const { line, text } of codeLines(site.code)) {
    if (/Boolean\s*\(\s*[^)]*needsHumanConfirm/.test(text)) {
      flattened.push(`${site.file}:${line} [${site.label}]`);
    }
  }
}
check('S4 两处 Boolean(needsHumanConfirm) 摊平点必须去掉（否则「不知道」到界面变成「不需要」）',
  flattened, []);

// S5：**正向控制**——先证明这三条判据是活的。
//
// 起因是 M4 的真实事故：它全文报 OK，而键表里有一个键拼成了 `humanConfirm-min-level`
// （驼峰前缀 + 连字符后缀），真键是 `human-confirm-min-level`。键拼错 → 永远匹配不到 →
// 385 条断言一条不红，看起来「守住了」实际什么都没守。修好键以后（c79fc56）仍然
// **没有任何一条断言能证明还活着**，于是才补了 27ff4ae。
//
// 同样的体检对 S1–S3 做一遍：把「改好以后长什么样」的样本串喂给同一条正则，
// 必须命中。正则写错了（拼错、转义错、少了个 `\b`）这里会当场红，而不是等
// 后端真改好了才发现判据其实一直是瞎的。
const S_PROBES = [
  { id: 'S1', re: /\bBoolean\s+needsHumanConfirm\b/, ok: '        Boolean needsHumanConfirm,' },
  { id: 'S2', re: /\bString\s+parseLevelState\b/, ok: '        String parseLevelState,' },
  { id: 'S3', re: /needsHumanConfirm\??\s*:\s*boolean\s*\|\s*null/, ok: '  needsHumanConfirm?: boolean | null;' },
];
const deadProbes = S_PROBES.filter((p) => !p.re.test(p.ok)).map((p) => p.id);
check('S5 正向控制：S1–S3 的正则对「改好后的样本」必须命中（判据本身得是活的）',
  deadProbes, []);

// 结论行把版本一起带上：`HEAD <sha> → 合计 N 条，失败 M`。
// 只打 N/M 的话，这屏贴进群里仍要靠人记得"跑的是哪版"——今天已经因为
// 这一点白白讨论了七次。哈希跟在结论后面，转发一次就跟着走一次。
// ---------- S6–S9. 三态必须一路到界面，不许在中途被压平 ----------
//
// S1–S4 守的是「三态出得了后端、进得了类型、不在这两处被 Boolean() 压平」。
// 但压平点不止两处：`ArtifactSignatureBar` 的三个调用点都写着
// `needsHumanConfirm={humanFlag.needsHumanConfirm === true}`，
// 这行 `=== true` 干的事和 `Boolean(...)` 一模一样——null 变 false。
// `&&` / `||` / `!x` / 三元条件位同样是压平点，只是长得不像。
//
// 所以这一段不看「有没有 Boolean(」这个字面量，而是钉行为：
// 拿 null / false / true 三种取值，问渲染层给出的是不是三种不同的话。
// 只读源码、不渲染（项目没有 DOM 测试栈），所以判据落在一个纯函数上，
// 由它统一产出文案，再要求所有渲染点都必须走这个函数。
console.log('\n---------- S6. 三态渲染文案：null 不许显示成「不需要」 ----------');
const TRI = m.HUMAN_CONFIRM_TRI_STATE;
checkTrue('S6 HUMAN_CONFIRM_TRI_STATE 存在（三态文案的唯一出口）',
  TRI && typeof TRI === 'object',
  'utils 未导出 HUMAN_CONFIRM_TRI_STATE，说明三个渲染点仍各写各的');

if (TRI && typeof TRI === 'object') {
  // 三种取值必须给三句不同的话——只要求「不相等」，不指定具体措辞，
  // 因为措辞属于产品口径、会变；「三者必须可区分」才是这轮要钉死的东西。
  const triTexts = [TRI.null, TRI.false, TRI.true].map((v) => String((v && v.tag) || ''));
  checkTrue('S6b 三态文案互不相同（相同 = 至少两态在界面上不可分辨）',
    new Set(triTexts).size === 3, `实际 ${JSON.stringify(triTexts)}`);

  // 方向性：null 那句里不许出现「无需 / 不需要 / 不必」这类把「不知道」说成「不用」的词。
  // 这是产品口径 §1.1 的原话：把「未知」显示成「不适用」= 故障被隐藏，永远查不出来。
  for (const w of ['无需', '不需要', '不必', '不用']) {
    checkTrue(`S6c null 态文案不含「${w}」（未知不许说成不需要）`,
      !String((TRI.null && TRI.null.tag) || '').includes(w),
      `实际 ${JSON.stringify(TRI.null && TRI.null.tag)}`);
  }
  // 反向：false 必须真的说出「不需要」，否则用户看不出这是查过之后的结论。
  checkTrue('S6d false 态文案必须说明「无需/不需要」（这是查过之后的结论，不是沉默）',
    /无需|不需要/.test(String((TRI.false && TRI.false.tag) || '')),
    `实际 ${JSON.stringify(TRI.false && TRI.false.tag)}`);
  // true 必须说「需人工」。
  checkTrue('S6e true 态文案必须说明「需人工」（三个都被吞掉就没人知道要勾选）',
    /需人工/.test(String((TRI.true && TRI.true.tag) || '')),
    `实际 ${JSON.stringify(TRI.true && TRI.true.tag)}`);
  // null 态必须有解释「为什么不知道」，不能只一个问号——用户不知道该怎么办。
  checkTrue('S6f null 态必须给出可读解释（未留痕 / 未记录 / 查不到 之类）',
    /未留痕|未记录|查不到|没有留痕/.test(String((TRI.null && TRI.null.hint) || ''))
      || /未留痕|未记录|查不到|没有留痕/.test(String((TRI.null && TRI.null.tag) || '')),
    `hint=${JSON.stringify(TRI.null && TRI.null.hint)}`);
}

// ---------- S7. 判定函数：把 VO 上的原始三态归一，不许补默认值 ----------
console.log('\n---------- S7. resolveHumanConfirm 不许补默认值 ----------');
checkTrue('S7 utils 导出 resolveHumanConfirm（VO → 三态的唯一出口）',
  typeof m.resolveHumanConfirm === 'function', '未导出 resolveHumanConfirm');

if (typeof m.resolveHumanConfirm === 'function') {
  // 直接给 true / false / null：必须原样透出，不许任何一个被改写成别的值。
  // `Number(null)` 是 0、`Boolean(null)` 是 false——这类「恰好合法」的默认值
  // 正是产品口径 §1.2 说的最难清的一类，所以这里逐个钉。
  const triCases = [
    ['true', true, true],
    ['false', false, false],
    ['null', null, null],
    ['undefined', undefined, null],
  ];
  for (const [tag, raw, want] of triCases) {
    check(`S7b resolveHumanConfirm(needsHumanConfirm=${tag}) → ${JSON.stringify(want)}`,
      m.resolveHumanConfirm({ needsHumanConfirm: raw }), want);
  }
  // 状态位优先：VO 上同时有 needsHumanConfirmState 时，它比取值更能说明「不知道」。
  // NOT_APPLICABLE（结构上没有解析链）必须归成 false——那是从事实推出来的「不需要」，
  // 产品口径 §1.3 表格里明写这一格「绝对不动」。
  check('S7c state=NOT_APPLICABLE → false（结构上不需要，是从事实推出来的）',
    m.resolveHumanConfirm({ needsHumanConfirm: null, needsHumanConfirmState: 'NOT_APPLICABLE' }), false);
  // UNKNOWN（该产生却没采到）必须归 null——不许归 false，那等于默认放行。
  check('S7d state=UNKNOWN → null（该有却没有，不许默认成不需要）',
    m.resolveHumanConfirm({ needsHumanConfirm: null, needsHumanConfirmState: 'UNKNOWN' }), null);
  // DECIDED 时以取值为准。
  check('S7e state=DECIDED + 取值 true → true',
    m.resolveHumanConfirm({ needsHumanConfirm: true, needsHumanConfirmState: 'DECIDED' }), true);
  check('S7f state=DECIDED + 取值 false → false',
    m.resolveHumanConfirm({ needsHumanConfirm: false, needsHumanConfirmState: 'DECIDED' }), false);
  // 没有记录（null）必须是 null，不能因为「查不到记录」就落 false。
  check('S7g 没有留痕记录（传 null）→ null，不是 false', m.resolveHumanConfirm(null), null);
  // 反向守卫：NOT_APPLICABLE 与 UNKNOWN 处理必须相反，否则等于没分开。
  // 这两条如果都返回同一个值，中间那个「结构如此 vs 这次没采到」的区分就没了。
  checkTrue('S7h NOT_APPLICABLE 与 UNKNOWN 的结果必须不同（否则三态仍是二态）',
    m.resolveHumanConfirm({ needsHumanConfirmState: 'NOT_APPLICABLE' })
      !== m.resolveHumanConfirm({ needsHumanConfirmState: 'UNKNOWN' }),
    '两者返回了同一个值，等于「不适用」与「未知」不可分辨');
}

// ---------- S8. 渲染点必须走统一出口，不许自己压平 ----------
console.log('\n---------- S8. 五个渲染点都必须走 resolveHumanConfirm ----------');
const TRI_SITES = [
  { file: 'components/ArtifactSignatureBar.tsx', label: '签名条组件' },
  { file: 'pages/detail/SpecPanel.tsx', label: '②/③ 需规面板' },
  { file: 'pages/detail/ReviewPanel.tsx', label: '① 评审面板' },
  { file: 'pages/detail/ReportPanel.tsx', label: '⑪ 测试报告面板' },
  { file: 'pages/detail/AiExecutionsCard.tsx', label: '留痕表状态列' },
];
const triSiteSrc = new Map(TRI_SITES.map(
  (s) => [s.file, readFileSync(join(FRONTEND, 'src', s.file), 'utf8')],
));

// 类型层：签名条的 prop 必须允许 null。写死 boolean 的话，调用点传 null 会被 TS 拦下，
// 下一个人就顺手 `?? false` 补一个默认值——谎话从类型定义处进来（与 S3 同一个理由）。
const BADGE_CODE_S8 = stripComments(triSiteSrc.get('components/ArtifactSignatureBar.tsx'));
checkTrue('S8 签名条 prop 允许 null（否则调用点只能传 boolean，三态在类型层丢掉）',
  /needsHumanConfirm\??\s*:\s*boolean\s*\|\s*null/.test(BADGE_CODE_S8),
  'ArtifactSignatureBar 的 needsHumanConfirm 仍是 boolean');

// 行为层：每个调用点都不许出现「把三态压成两态」的写法。
// 用形如 `xxx.needsHumanConfirm === true` / `Boolean(x.needsHumanConfirm)` 的模式判，
// 因为它们都把 null 和 false 变成同一个值。
const FLATTEN_PATTERNS = [
  /\.needsHumanConfirm\s*===\s*true/,
  /Boolean\s*\(\s*[^)]*needsHumanConfirm/,
  /\.needsHumanConfirm\s*\?\?/,
  /\.needsHumanConfirm\s*\|\|/,
];
const triFlattenHits = [];
for (const [file, src] of triSiteSrc) {
  const code = stripComments(src);
  for (const re of FLATTEN_PATTERNS) {
    if (re.test(code)) triFlattenHits.push(`${file} [${re.source}]`);
  }
}
check('S8b 渲染点不得把三态压成两态（===true / Boolean() / ?? / ||）', triFlattenHits, []);

// 走统一出口：每个渲染点都必须 import 并使用 resolveHumanConfirm，
// 不许各自写 `x === true ? '需人工' : '无需'`。只查 import 不够（import 了不用也命中），
// 所以要求它出现在 import 行之外。
const triNoExit = [];
for (const [file, src] of triSiteSrc) {
  const code = stripComments(src);
  const nonImport = code.split('\n').filter((l) => !/^\s*import\b/.test(l)).join('\n');
  if (!/resolveHumanConfirm/.test(nonImport)) triNoExit.push(file);
}
check('S8c 五个渲染点都调用了 resolveHumanConfirm（不在各自 JSX 里自判）', triNoExit, []);

// ---------- S9. 正向控制：这一段的判据自己得是活的 ----------
//
// 同 M4/S5 的教训：一条断言如果连「该红的样子」都认不出来，它就是永远绿的摆设。
// 这里拿两串字面样本喂**同一条正则**，一串该命中、一串该放过。
const S8_PROBES = FLATTEN_PATTERNS.map((re, i) => ({
  re,
  dirty: ['x.needsHumanConfirm === true', 'Boolean(a.needsHumanConfirm)',
    'v.needsHumanConfirm ?? false', 'r.needsHumanConfirm || false'][i],
  clean: 'needsHumanConfirm={resolveHumanConfirm(r)}',
}));
const triS8Dead = S8_PROBES
  .filter((p) => !p.re.test(p.dirty) || p.re.test(p.clean))
  .map((p) => p.dirty);
check('S9 压平检测正则对「该红的样本」必须命中、对「干净写法」必须放过', triS8Dead, []);

// 文案判据的自证：把三句本该不同的话故意写成同一句，S6b 那类判据必须能发现。
const TRI_FAKE_SAME = new Set(['需人工确认', '需人工确认', '需人工确认']);
checkTrue('S9b 「三态必须互不相同」这条判据对三个同值样本会红（它是活的）',
  TRI_FAKE_SAME.size !== 3, `实际 size=${TRI_FAKE_SAME.size}`);

// ---------- S10. 三态在「确认动作」与「留痕表」上也必须分得开 ----------
//
// 前两段守的是签名条与三个面板，但用户真正**动手**的地方是 ConfirmBar
// （④ 门禁确认条的勾选框），真正**查证**的地方是 AiExecutionsCard（留痕表状态列）。
// 这两处原来也是两态写法：
//   - ConfirmBar：`needsHuman === true && (...)` —— null 与 false 都不显示任何东西
//   - AiExecutionsCard：`r.needsHumanConfirm ? A : B` —— null 走进 B，和「查实不需要」一样
// 两处都会让「未留痕」在界面里消失，而消失之后用户没有任何线索去核对。
console.log('\n---------- S10. ConfirmBar / 留痕表也要能分辨「未留痕」 ----------');

const CONFIRM_CODE_S10 = stripComments(CONFIRM_SRC);
const EXEC_CARD_SRC = readFileSync(
  join(FRONTEND, 'src', 'pages', 'detail', 'AiExecutionsCard.tsx'), 'utf8');
const EXEC_CARD_CODE = stripComments(EXEC_CARD_SRC);

// ConfirmBar：必须有 `needsHuman === null` 的独立分支，且该分支渲染出可辨认的东西。
// 判据必须锁在「null 分支内部」。第一版只查整个文件，三个变异全部 0 红：
// 把分支内容换成 `<span/>` 空占位、只在文件别处留一个 `humanConfirmTriText(null)`，
// S10b 照样通过——它实际守的是「文件里有这几个字」，不是「null 分支里渲染了这几个字」，
// 而后者才是标题要拦的东西（空占位分支）。这里按分支起点切片，只在切片内找。
// 片长 600 够用：两个分支的真实体量分别约 240 / 420 字符；截短不会漏，因为要查的东西
// 就在分支开头几行，而截长会把下一个分支（`needsHuman === true` / `tri === true`）卷进来。
const CONFIRM_NULL_BRANCH = (CONFIRM_CODE_S10.split(/needsHuman\s*===\s*null/)[1] || '').slice(0, 600);
const EXEC_NULL_BRANCH = (EXEC_CARD_CODE.split(/tri\s*===\s*null/)[1] || '').slice(0, 600);

// 只算**用户真能扫读到的**文字：`title=` 里的内容是要点开/悬停才有的，不算「渲染出来」。
// 第二版没做这一步，M8 把标签里的「· 未留痕」摘掉后断言仍绿——因为同一分支的
// Tooltip 正文里有「未留痕」四个字，它守的其实是一句悬停提示。这跟第一条假绿是同一个错：
// 判据量的地方和标题说的地方不是同一处。
const stripTitleAttrs = (s) => s
  .replace(/title\s*=\s*"[^"]*"/g, 'title=')
  .replace(/title\s*=\s*\{[^}]*\}/g, 'title=');

// 「分支存在」不等于「分支会执行」：`{false && needsHuman === null && (` 让下面那条
// 正则照样命中，而用户一个像素都看不到。这不是理论情形——变体验证里这就是 M4，
// 第一版 0 红。判据不能只问「代码里有没有这个条件」，还得问「这个条件有没有被短路」。
const DEAD_NULL_BRANCH = /false\s*&&\s*needsHuman\s*===\s*null|needsHuman\s*===\s*null\s*&&\s*false/.test(CONFIRM_CODE_S10);

checkTrue('S10 ConfirmBar 有独立的 `needsHuman === null` 分支（否则「未留痕」在确认动作处消失）',
  /needsHuman\s*===\s*null/.test(CONFIRM_CODE_S10),
  'ConfirmBar 没有 null 分支 → 用户看不出系统是「查过说不用」还是「没查着」');
checkTrue('S10 null 分支的条件没有被 `false &&` 之类短路（存在不等于会执行）',
  !DEAD_NULL_BRANCH,
  'ConfirmBar 的 null 分支被布尔常量短路掉了 → 条件在代码里、界面里没有');

// 「可辨认」有两条合法路径：① 直接写「未留痕」字样；② 走 utils 的三态文案出口
// （`humanConfirmTriText`）——后者才是本轮要推的写法（S10e 禁止硬编码）。两者任一即可，
// 因为本条守的是「null 分支不是空的」，不是「字面量长什么样」。
const CONFIRM_NULL_VISIBLE = stripTitleAttrs(CONFIRM_NULL_BRANCH);
checkTrue('S10b ConfirmBar 的 null 分支内要真的渲染出可辨认内容（不是空分支占位）',
  /未留痕/.test(CONFIRM_NULL_VISIBLE) || /humanConfirmTriText\s*\(\s*null\s*\)/.test(CONFIRM_NULL_VISIBLE),
  'ConfirmBar 的 null 分支内没有渲染任何可辨认文案（文件别处有、或只在 Tooltip 里都不算）');

// AiExecutionsCard：不许再用 `r.needsHumanConfirm ?` 这种两态三元。
// 它与 ConfirmBar 的 `Boolean()` 是同一类压平，只是写法更短、更容易被漏掉。
checkTrue('S10c 留痕表状态列不得用 `needsHumanConfirm ?` 两态三元（null 会落进 else 支）',
  !/\.needsHumanConfirm\s*\?/.test(EXEC_CARD_CODE),
  'AiExecutionsCard 仍在用两态三元判 needsHumanConfirm');
const EXEC_NULL_VISIBLE = stripTitleAttrs(EXEC_NULL_BRANCH);
checkTrue('S10d 留痕表 null 分支内要显示「未留痕」（不能和「不需要」共用一个干净标签）',
  /未留痕/.test(EXEC_NULL_VISIBLE),
  'AiExecutionsCard 的 null 分支内没有把「未留痕」写进界面（文件别处有、或只在 Tooltip 里都不算）');

// 六个渲染点合起来：三态文案必须只有一个来源（utils），不许各写一份。
// 判据只认**带引号的字面量**，不认句子里顺带出现的词：SpecPanel 那句
// 「该阶段无需人工确认；需规内容请在…」是 ② 生成阶段的 readOnlyHint，与三态无关，
// 按「含有该词」判会把它也算成违规（第一版就是这么误报的）。
const TRI_LITERALS = ['未留痕 · 需人工判断', '无需人工确认'];
const TRI_QUOTED = (src, lit) => src.includes(`'${lit}'`) || src.includes(`"${lit}"`)
  || src.includes(`\`${lit}\``);
const triHardcoded = [];
for (const [file, src] of [...triSiteSrc, ['pages/detail/ConfirmBar.tsx', CONFIRM_SRC],
  ['pages/detail/AiExecutionsCard.tsx', EXEC_CARD_SRC]]) {
  for (const lit of TRI_LITERALS) {
    if (TRI_QUOTED(src, lit)) triHardcoded.push(`${file} [${lit}]`);
  }
}
check('S10e 三态文案不得在渲染点硬编码成字面量（只能来自 utils 的 HUMAN_CONFIRM_TRI_STATE）',
  triHardcoded, []);

// ---------- S11. 正向控制：S10 的判据自己得是活的 ----------
//
// 拿同一批正则喂一段「该红」的假源码和一段「干净」的假源码。
// 判据如果连这两段都分不开，它就是在自说自话。
const S10_DIRTY = 'const v = r.needsHumanConfirm ? A : B;';
const S10_CLEAN = 'const tri = resolveHumanConfirm(r); if (tri === null) { x }';
const S10_DEAD = [];
if (S10_CLEAN.match(/\.needsHumanConfirm\s*\?/)) S10_DEAD.push('S10c 正则对干净写法误报');
if (!S10_DIRTY.match(/\.needsHumanConfirm\s*\?/)) S10_DEAD.push('S10c 正则认不出两态三元');
if (!'if (needsHuman === null) {'.match(/needsHuman\s*===\s*null/)) S10_DEAD.push('S10 正则认不出 null 分支');
if ('if (needsHuman === true) {'.match(/needsHuman\s*===\s*null/)) S10_DEAD.push('S10 正则把 true 分支误判成 null 分支');
check('S11 正向控制：S10 的判据对「该红的样本」必须命中、对「干净写法」必须放过', S10_DEAD, []);

// ---------- S12. 判定函数的三态必须真能区分（不是把 null 折成 false） ----------
//
// S7 只验了函数返回值，这里补一条端到端：三态各自取到文案之后，
// 三句话必须互不相同——否则界面上再怎么写分支也还是看不出来。
const triRendered = [null, false, true].map((v) => {
  const text = m.humanConfirmTriText(m.resolveHumanConfirm({ needsHumanConfirm: v }));
  return `${text.tag}|${text.hint}`;
});
checkTrue('S12 三态经 resolveHumanConfirm → humanConfirmTriText 后，三句文案互不相同',
  new Set(triRendered).size === 3, `实际 ${JSON.stringify(triRendered)}`);
// S12b 只查 `tag`：那是用户扫读时**唯一会被看见**的那一句，长度也就十几个字，
// 出现「不需要」就等于直接说了 false 的话。
//
// 第一版拿整句 `tag|hint` 去查，把下面这句判成了违规：
//   「本次执行没有留下…这条判定（未留痕），既不能当作需要，也不能当作不需要…」
// 这句是诚实的，而且「两头都不许当」正是 null 态要说的话。**判据把正确的话判成错，
// 比漏判更糟**——下一个人会为了让它变绿去删掉那句解释。所以拆开：tag 严查，hint 另立三条。
const nullTag = String((m.humanConfirmTriText(null) || {}).tag || '');
const nullHint = String((m.humanConfirmTriText(null) || {}).hint || '');
checkTrue('S12b null 态的 tag 里不许出现「无需/不需要」（tag 是扫读时唯一被看见的那句）',
  !/无需|不需要/.test(nullTag), `实际 ${JSON.stringify(nullTag)}`);
// hint 必须自己说出「没留痕」这个事实。只说「不知道」不够：用户要知道不知道的是哪一件事。
checkTrue('S12b-2 null 态的 hint 必须写出「未留痕」这类事实（说清不知道的是什么）',
  /未留痕|未记录|查不到|没有留下/.test(nullHint), `实际 ${JSON.stringify(nullHint)}`);
// 不许断言「判定发生过」。null 的定义就是这条判定不存在，任何过去时的判定说法都是编的。
// 刻意不查「查过」：hint 里合法的写法是「不等于查过判定」——那是解释，不是断言。
checkTrue('S12b-3 null 态的 hint 不许断言判定发生过（判定为/已核对/已确认/已判定）',
  !/判定为|已核对|已确认|已判定/.test(nullHint), `实际 ${JSON.stringify(nullHint)}`);
// 反向兜底：直接给出 false 态结论的词一个都不许有。
checkTrue('S12b-4 null 态的 hint 里不许出现「无需/不必/不用」这类否定结论',
  !/无需|不必|不用/.test(nullHint), `实际 ${JSON.stringify(nullHint)}`);
checkTrue('S12c false 态文案必须说「无需」（查实不需要是有证据的沉默，不是空白）',
  /无需|不需要/.test(triRendered[1]), `实际 ${JSON.stringify(triRendered[1])}`);
checkTrue('S12d true 态文案必须说「需人工」',
  /需人工/.test(triRendered[2]), `实际 ${JSON.stringify(triRendered[2])}`);

// ---------- S13. ③ 预评审面板：三态必须三出（这一屏唯一漏接的地方） ----------
//
// 背景（2026-11-15）：六处三态渲染点里，只有 ③ 面板没接。它不是漏了一个文件，
// 是漏了**一种写法**——`result.needsHumanConfirm && (...)` 是纯真值短路，
// 既不是 `Boolean(` 也不是 `??`，S4 那两条扫描正则天然抓不到，S8 的文件清单里也没它。
//
// 为什么**不**把它塞进 TRI_SITES：那张表里的五处是**直接消费留痕原始字段**的渲染点，
// S8c 因此可以要求它们各自调 `resolveHumanConfirm`。③ 面板消费的是已经归一过的
// `PreReviewResult`（它的三态由 utils 里的 resolveHumanConfirm 算出），
// 若把它塞进 TRI_SITES，S8c 会逼它在面板里再调一次 resolveHumanConfirm ——
// 那就是同一个判据两处实现，正是这一整轮在清的东西。所以这里单开一段，判它的**分支完整性**。
console.log('\n---------- S13. ③ 预评审面板三态必须三出 ----------');
const PRE_PANEL_SRC = readFileSync(
  join(FRONTEND, 'src', 'pages', 'detail', 'SpecPreReviewPanel.tsx'), 'utf8');
const PRE_PANEL_CODE = stripComments(PRE_PANEL_SRC);

// (a) 不许真值短路。这行的原样就是这次事故的形态，正则直接锁它。
checkTrue('S13a ③ 面板不得用真值短路判 needsHumanConfirm（null 会走空分支，和 false 撞）',
  !/\bneedsHumanConfirm\s*&&/.test(PRE_PANEL_CODE),
  '仍有 `needsHumanConfirm &&` 形态');

// (b) 必须同时存在 `=== true` 与 `=== null` 两个显式分支。
// 只查「没有 &&」不够：把 `&&` 改成 `!== false` 也同样把 null 压进了 true 一侧，
// 而 `!== false` 不匹配任何一条压平正则。三值全显式列出才是穷尽，才不需要猜。
checkTrue('S13b ③ 面板必须有 `=== true` 显式分支',
  /needsHumanConfirm\s*===\s*true/.test(PRE_PANEL_CODE), '缺 true 分支');
checkTrue('S13b-2 ③ 面板必须有 `=== null` 显式分支（未留痕必须可见）',
  /needsHumanConfirm\s*===\s*null/.test(PRE_PANEL_CODE), '缺 null 分支');
checkTrue('S13b-3 ③ 面板不得出现 `!== false` 之类把 null 混进 true 的写法',
  !/needsHumanConfirm\s*!==\s*false/.test(PRE_PANEL_CODE), '有 !== false 形态');

// (c) 行为层：同一个 raw，三种输入必须产出三种**互不相同**的结果。
// 这条不绑实现方式 —— 类型改了、正则加了、分支写法换了它都还成立，只有在
// 「null 被压成 false」时才会红。它是这一段的守门断言，(a)(b) 只是它的形状备忘。
const triOfRaw = (patch) => {
  const r = m.normalizePreReview({ ...REAL_RESP, ...patch });
  return {
    flag: r.needsHumanConfirm,
    badge: r.humanConfirmBadge,
    unknownText: r.humanConfirmUnknownText,
  };
};
const tNull = triOfRaw({ needsHumanConfirm: null, needsHumanConfirmState: 'UNKNOWN' });
const tFalse = triOfRaw({ needsHumanConfirm: false, needsHumanConfirmState: 'DECIDED' });
const tTrue = triOfRaw({ needsHumanConfirm: true, needsHumanConfirmState: 'DECIDED' });
check('S13c-1 未留痕（UNKNOWN）→ needsHumanConfirm 必须是 null，不许是 false', tNull.flag, null);
check('S13c-2 未留痕时 unknownText 必须非空（沉默但可见）', tNull.unknownText !== '', true);
check('S13c-3 查实不需要（DECIDED/false）→ 必须安静：unknownText 为空串', tFalse.unknownText, '');
checkContains('S13c-4 查实不需要的 tag 必须说「无需」', m.humanConfirmTriText(tFalse.flag).tag, '无需');
checkContains('S13c-5 需人工的 tag 必须说「需人工」', m.humanConfirmTriText(tTrue.flag).tag, '需人工');
// 「三出」的严格形态：三种输入的 (flag, 文案) 两两不同。少一样就说明有一档被吞了。
const triSignatures = [tNull, tFalse, tTrue].map((x) => `${String(x.flag)}|${x.unknownText}`);
checkTrue('S13d 三种输入必须产出三种互不相同的 (取值, 未留痕文案) 组合',
  new Set(triSignatures).size === 3, `实际 ${JSON.stringify(triSignatures)}`);

// (d) 自证：把 null 分支的文案换成空串，S13c-2 必须能发现它（这条判据是活的）。
// 不能写成 `!('' !== '')` —— 那是个恒真的表达式，它证明不了任何东西（今天已经栽过一次）。
// 这里拿**判据本身用的同一个谓词**喂两个样本，一个该过、一个该红。
const unknownTextNonEmpty = (s) => s !== '';
checkTrue('S13e 「未留痕文案必须非空」这条判据对空串会红、对真文案会绿（它是活的）',
  unknownTextNonEmpty('') === false && unknownTextNonEmpty(tNull.unknownText) === true,
  `空串样本=${unknownTextNonEmpty('')}，真实样本=${unknownTextNonEmpty(tNull.unknownText)}`);

// (f) 渲染层：值对不等于渲染出来。S13c-2 验的是 `humanConfirmUnknownText` 这个**字段**非空，
// 但如果有人把 `{result.humanConfirmUnknownText}` 换成 `<span/>`，字段仍然非空、判据全绿，
// 而界面上什么都不会显示。这正是 S10 那一批栽过的假绿（空占位分支）。
// 所以必须**按分支起点切片**，只在 null 分支内部找那个字段。
// 片长 500 够用：真实分支体约 200 字符；截长会把紧邻的 `{staleVersion && ...}` 卷进来。
const nullBranchStart = PRE_PANEL_CODE.search(/needsHumanConfirm\s*===\s*null/);
const nullBranch = nullBranchStart >= 0
  ? PRE_PANEL_CODE.slice(nullBranchStart, nullBranchStart + 500)
  : '';
checkTrue('S13f null 分支内部必须真的渲染出 humanConfirmUnknownText（不是只算出来）',
  /humanConfirmUnknownText/.test(nullBranch),
  `切片前 120 字：${JSON.stringify(nullBranch.slice(0, 120))}`);
// 反向：不许用 `false &&` 把整个 null 分支短路掉（结构上还在、实际上永不执行）。
//
// ⚠️ 这一条第一版写在切片**内部**找 `false &&`，实测 0 红：变异 `{false && result.needsHumanConfirm === null && (`
// 里那个 `false &&` 在切片起点**之前**，切片从 `needsHumanConfirm === null` 开始，正好把它切在外面。
// 同一个错误今天已经犯过两次（S10 的全文件 grep、S12 的 title 属性）。
// 修法：在**切片起点之前的同一行**里找，而不是在切片内部找。取该行行首到匹配点的前缀。
const nullBranchLineStart = PRE_PANEL_CODE.lastIndexOf('\n', nullBranchStart) + 1;
const nullBranchPrefix = PRE_PANEL_CODE.slice(nullBranchLineStart, nullBranchStart);
checkTrue('S13f-2 null 分支不得被 `false &&` / `!true &&` 短路（写法还在但不执行）',
  !/\bfalse\s*&&/.test(nullBranchPrefix) && !/!true\s*&&/.test(nullBranchPrefix),
  `分支起点同一行的前缀：${JSON.stringify(nullBranchPrefix)}`);
// 自证：这条判据认得「切片里没有那个字段」的样子（否则它只是恒绿）。
checkTrue('S13g 「null 分支必须渲染该字段」这条判据对不含它的样本会红（它是活的）',
  !/humanConfirmUnknownText/.test('<span/>') && /humanConfirmUnknownText/.test(nullBranch),
  '判据本身没有区分能力');

// ---------- S14. 第三种写法：全 src 扫「真值短路」，不再只扫名单 ----------
//
// S13a 只查了 `SpecPreReviewPanel.tsx` 一个文件，因为它就是这次事故的现场。
// 但「漏了一种写法」这件事不是这个文件的问题：`x.needsHumanConfirm && (...)`、
// `x.needsHumanConfirm || 兜底`、`x.needsHumanConfirm ? A : B`（不带 `?.`）
// 这三种写法都会把 `null` 和 `false` 折成同一个结果，而且**任何一种都不匹配**
// S4 那两条 `Boolean(` / `=== true` 正则。名单式扫描（TRI_SITES 五处）本质上
// 靠人记住「还有哪些文件读这个字段」，今天已经证明记不住。
//
// 所以这一条改成**全目录扫**：只要 frontend/src 下有任何一行用真值语义消费
// `needsHumanConfirm`，就红。注释里的举例不算（`codeLines` 逐行吞注释并保留行号）。
console.log('\n---------- S14. 全 src 扫真值短路（第三种压平写法） ----------');
// 三条正则都要能认**裸标识符**，不只是 `x.needsHumanConfirm`。
// 第一版只写了 `\.needsHumanConfirm`，于是 `ConfirmBar` 里真正存在的写法
// `needsHumanConfirm || false`（裸标识符，不带点号）一条都匹配不到——
// 这是第二次栽在同一个坑上（S13 之前只扫名单，这次只扫带点号的形态）。
//
// 前缀用 `(?<![\w])`：只排除「粘在更长的标识符后面」（`xneedsHumanConfirm`），
// **不排除点号**——第二版写成 `(?<![.\w])`，结果 `a.needsHumanConfirm &&` 反而认不出，
// S14b 当场自己抓到了（这就是正向控制存在的意义）。
// **压平 ≠ 二元。** 扫描只拦「本该三出却被压成两态」的写法，不拦合法的二元。
// 判据是这个字段的三态在该位置是否承载不同语义：
//   · 三态都要有不同结果（徽标显示哪一句、Alert 走哪一条）→ 二元就是压平，必须三档；
//   · 三态只有一个值有意义（409 说明只在 true 时成立）→ **二元是正解**，写三档反而错。
// 本仓现存的合法二元（都只表达 true，另两态由别的字段承担）：
//   · `specPreReview.ts` `humanConfirmNote`——「必须勾选已人工核对，否则 409」只在 true 成立
//   · `specPreReview.ts` `humanConfirmBadge`——null 由 `humanConfirmUnknownText` 承担
// 这两行**不许**被 S14 判红，也不许被「好心」改成三档：null 说 409 那句话是假的。
//
// 已知边界：**S14 自己**按行扫，跨行的三元它扫不到。`humanConfirmNote` 恰好就是
// 跨行写法（`= needsHumanConfirm` 与 `? ...` 分行），所以它天然不命中——这不是判据
// 识别对了，是它压根没被扫到。
//
// 这个缺口由下面的 **S14c** 补上（跨行扫描 + 白名单），所以现在「跨行」不再是无主地带。
// 但两张判据的分工要写清楚，免得下一个人以为 S14 一条就守住了：
//   · S14 —— 同一行内的三种写法，全 src，无需豁免；
//   · S14c —— 字段和运算符被换行隔开的写法，全 src，**必须有白名单**，
//     因为跨行扫描一开就会把 `parseLevel ?` 和 `humanConfirmNote` 这两类正解一起判掉。
// 上面那张「合法二元清单」的每一条在 S14c 里都必须落成一个**可执行的**行为守卫，
// 不是一句「已评审」——理由见 S14c 段。
const TRUTHY_PATTERNS = [
  { re: /(?<![\w])needsHumanConfirm\s*&&/, why: '`&&` 真值短路：null 与 false 都走空分支' },
  { re: /(?<![\w])needsHumanConfirm\s*\|\|/, why: '`||` 真值兜底：null 被当成「没给」而落进兜底值' },
  // `(?!:)` 排除**可选属性声明** `needsHumanConfirm?: boolean | null`：
  // 那个 `?` 属于类型语法，不是三元。第三版漏了这一条，三条类型声明被误报成压平点
  // （api/ai.ts:85、ArtifactSignatureBar.tsx:74、specPreReview.ts:948 全是同一行形状）。
  // 误报比漏报更危险：下一个人会为了让它变绿去改类型声明，而类型恰恰必须允许 null。
  { re: /(?<![\w])needsHumanConfirm\s*\?(?![:.?])/, why: '`? :` 两态三元：null 落进 else 支，和 false 撞' },
];
const truthyHits = [];
for (const file of walkSource(SRC_ROOT)) {
  const rel = file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/');
  for (const { line, text } of codeLines(readFileSync(file, 'utf8'))) {
    for (const { re, why } of TRUTHY_PATTERNS) {
      if (re.test(text)) truthyHits.push(`${rel}:${line} [${why}]`);
    }
  }
}
check('S14 全 src 不得用真值语义消费 needsHumanConfirm（&& / || / ? :）', truthyHits, []);

// 自证：同一批正则必须认得出三种写法，也必须放过归一后的写法。
// 没有这段，上面那条在「正则写错」时会永远绿——这正是 M4 的病。
const S14_DIRTY = ['a.needsHumanConfirm && (', 'b.needsHumanConfirm || false',
  'c.needsHumanConfirm ? A : B',
  // 裸标识符形态：ConfirmBar / hook 里真正出现过的那种（不带对象前缀）。
  // 第一版漏了这三条，M2b 变异 0 红才暴露出来 —— 判据的样本必须覆盖真实写法，
  // 否则它验的是「我想到的写法」而不是「代码里的写法」。
  'needsHumanConfirm && (', 'needsHumanConfirm || false', 'needsHumanConfirm ? A : B'];
const S14_CLEAN = ['const tri = resolveHumanConfirm(r);',
  'r?.needsHumanConfirm',            // `?.` 是可选链，不是三元，必须放过
  'needsHumanConfirm = resolveHumanConfirm(latest)',   // 赋值给具名出口的结果
  // 可选属性声明：`?` 属于类型语法。这三条是第一轮误报的真实形状，必须放过。
  'needsHumanConfirm?: boolean | null;',
  '  needsHumanConfirm?: boolean | null;',
  'if (tri === null) { x }'];
const S14_DEAD = [];
S14_DIRTY.forEach((s, i) => {
  if (!TRUTHY_PATTERNS.some((p) => p.re.test(s))) S14_DEAD.push(`认不出脏样本 ${i}：${s}`);
});
S14_CLEAN.forEach((s) => {
  const hit = TRUTHY_PATTERNS.find((p) => p.re.test(s));
  if (hit) S14_DEAD.push(`对干净样本误报 ${JSON.stringify(s)} [${hit.re.source}]`);
});
check('S14b 正向控制：S14 的三条正则认得出三种写法、且不误报 `?.` 与归一写法', S14_DEAD, []);

// ---------- S14c. 跨行写法：字段名和运算符被换行隔开 ----------
console.log('\n---------- S14c. 跨行真值消费（S14 按行扫，扫不到这一种） ----------');
//
// 为什么必须有这一条：`humanConfirmNote` 从建起来那天起就是跨行写法
// （`= needsHumanConfirm` 与 `? ...` 分行），S14 从来没扫到它，而它一直绿着。
// 今天全组栽的六次同型缺陷，共同点都是「我以为覆盖了」和「真的覆盖了」之间有缝——
// 这一次缝隙就写在 S14 自己的边界说明里（原文写着「跨行的三元扫不到」），写了却没人补。
//
// 做法：`codeLines` 剥注释但保留每一行的换行，把整篇 `join('\n')` 后正则里的 `\s*`
// 自然跨行。**不拼接相邻两行**——`humanConfirmNote` 中间夹了两行注释，按相邻行拼会漏；
// 也不把正则扩成贪婪吞多行，那会把「字段被比较」和「字段被消费」混成一件事。
//
// 要求①（区分「被比较」与「被消费」）落在正则本身，不靠事后排除：
// 只认**紧跟**在字段名后面的 `&&` / `||` / `?`（可隔空白与换行）。于是
// `typeof source.needsHumanConfirmState === 'string' ? ...` 里字段后面是 ` ===`，
// 根本匹配不上——它是负样本（正确的扫描不该命中它），不是白名单项。
// 第一版探针把这类算成「第 4 处命中」，是探针误报，不是漏扫。
const TRI_FIELDS = ['needsHumanConfirm', 'needsHumanConfirmState', 'parseLevel', 'parseLevelState'];
const crossRe = (field) => new RegExp(`(?<![\\w$])${field}\\s*(&&|\\|\\||\\?(?![:.?]))`, 'g');
const FN_DECL = /^(?:export\s+)?(?:default\s+)?(?:async\s+)?function\s+([A-Za-z_$][\w$]*)/;
/** 命中点所属的具名函数（白名单按 `文件:函数名` 定位，不按行号——行号今天漂过无数次）。 */
function enclosingFunction(lines, lineNo) {
  for (let i = lines.length - 1; i >= 0; i -= 1) {
    if (lines[i].line > lineNo) continue;
    const mm = lines[i].text.match(FN_DECL);
    if (mm) return mm[1];
  }
  return null;
}
/** 扫一批源码，只返回**跨行**命中（同一行的留给 S14，避免重复计账）。 */
function crossLineScan(entries) {
  const out = [];
  for (const { rel, src } of entries) {
    const lines = codeLines(src);
    const text = lines.map((l) => l.text).join('\n');
    const starts = [];
    let off = 0;
    for (const l of lines) { starts.push(off); off += l.text.length + 1; }
    const lineAt = (o) => {
      let lo = 0; let hi = starts.length - 1;
      while (lo < hi) { const mid = (lo + hi + 1) >> 1; if (starts[mid] <= o) lo = mid; else hi = mid - 1; }
      return lines[lo].line;
    };
    for (const field of TRI_FIELDS) {
      const re = crossRe(field);
      let mm;
      while ((mm = re.exec(text))) {
        const fieldLine = lineAt(mm.index);
        const opLine = lineAt(mm.index + mm[0].length - 1);
        if (fieldLine === opLine) continue;
        const fn = enclosingFunction(lines, fieldLine);
        out.push({
          rel, field, fn, opLine, key: `${rel}:${fn}`, op: mm[1],
        });
      }
    }
  }
  return out;
}
const S14C_HITS = crossLineScan(walkSource(SRC_ROOT).map((f) => ({
  rel: f.slice(SRC_ROOT.length + 1).replace(/\\/g, '/'),
  src: readFileSync(f, 'utf8'),
})));
S14C_HITS.forEach((h) => console.log(
  `       跨行命中 src/${h.rel}:${h.fn}←${h.field} op=${JSON.stringify(h.op)} @${h.opLine}`,
));

// 白名单：每一条都必须带 (a) 指向代码事实的「为什么合法」、(b) 一个**可执行**的行为守卫、
// (c) 一个能让该守卫变红的反例实现。只有 (a) 的叫批注，不叫豁免。
//
// 「白名单长度 > 有行为断言守卫的数量就 FAIL」这一条在这里落成 S14C-5：
// 没有 guard 或没有反例实现的条目直接算红。想加名字就得同时交一条能咬人的断言，
// 否则加不进来——这挡的正是「将来有人往数组里直接塞一行字符串」。
const S14C_WHITELIST = [
  {
    where: 'components/ArtifactSignatureBar.tsx:ArtifactSignatureBar',
    field: 'parseLevel',
    why: 'Tooltip 标题里是 `parseLevel ? 「命中 L${parseLevel}」 : 「解析级别未记录」`。'
      + '这里的三态不存在：`parseLevel` 的类型是 `number | null`，而它唯一的来源 '
      + '`toParseLevel` 只输出 null 或 1..5（值域封闭由本条的守卫断言）。'
      + 'null 那一支说的是「解析级别未记录」而不是 L0——「不知道」本来就该这么讲。',
    impl: m.toParseLevel,
    dirtyImpl: (raw) => { const n = Number(raw); return Number.isFinite(n) ? n : null; },
    guard: (fn) => {
      const bad = [];
      for (const raw of ['', 0, 6, -1, true, [3], 'abc']) {
        const got = fn(raw, undefined);
        if (got !== null && !(Number.isInteger(got) && got >= 1 && got <= 5)) {
          bad.push(`toParseLevel(${JSON.stringify(raw)}) = ${JSON.stringify(got)}（值域不封闭，二元三元就漏档）`);
        }
      }
      return bad.length ? bad.join('；') : null;
    },
  },
  {
    where: 'pages/detail/ConfirmBar.tsx:ConfirmBar',
    field: 'parseLevel',
    why: '同一处 parseLevel 二元。差别在来源：`toParseLevel(latest?.parseLevel, latest?.parseLevelState)`'
      + '把**取值和状态一起**传，所以「后端说 UNKNOWN、值却像个真级别」时结果是 null，'
      + 'else 支那句「解析级别未记录」才是对的。本条守卫断言的就是「状态压过取值」。',
    impl: m.toParseLevel,
    dirtyImpl: (raw) => Number(raw),
    guard: (fn) => {
      const bad = [];
      // 状态取后端真实输出的两个大写枚举。**第一版我在这里塞了小写 `'unknown'`，
      // 于是守卫在真实实现上就红了**——那不是实现有问题，是判据自己发明了一个
      // 后端从不发送的取值。判据红了先怀疑判据：这一条就是被自己的守卫抓住的。
      const pairs = [[3, 'UNKNOWN'], [5, 'NOT_APPLICABLE'], [1, 'UNKNOWN']];
      for (const [raw, state] of pairs) {
        if (fn(raw, state) !== null) bad.push(`toParseLevel(${JSON.stringify(raw)}, ${JSON.stringify(state)}) 没归成 null`);
      }
      return bad.length ? bad.join('；') : null;
    },
  },
  {
    where: 'utils/specPreReview.ts:normalizePreReview',
    field: 'needsHumanConfirm',
    why: '`humanConfirmNote` 是三态里**只有 true 有意义**的那一支：那句话是「必须勾选已人工核对，'
      + '否则后端 409」，`false` 和 `null` 说它都是假话。null 的可见性由同一函数返回的'
      + '`humanConfirmUnknownText` 承担（字段名就叫这个）。本条守卫同时断言两件事：'
      + '409 说明只在 true 出现、null 档的可见性确有另一个字段承担——少一条就会退化成「沉默」，'
      + '而规格要的是「沉默但可见」。',
    impl: (resp) => m.normalizePreReview(resp),
    dirtyImpl: (resp) => ({
      humanConfirmNote: resp.needsHumanConfirm !== false ? '409 说明' : '',
      humanConfirmUnknownText: resp.needsHumanConfirm === null ? '未留痕' : '',
    }),
    guard: (fn) => {
      const of = (tri) => fn({ aiMode: 'REAL', needsHumanConfirm: tri });
      const bad = [];
      if (!of(true).humanConfirmNote) bad.push('true 档没有 409 说明（该说的话丢了）');
      if (of(false).humanConfirmNote) bad.push('false 档出现了 409 说明（说假话）');
      if (of(null).humanConfirmNote) bad.push('null 档出现了 409 说明（说假话）');
      if (!of(null).humanConfirmUnknownText) bad.push('null 档没人承担可见性（沉默而非沉默但可见）');
      if (of(true).humanConfirmUnknownText || of(false).humanConfirmUnknownText) {
        bad.push('humanConfirmUnknownText 只该在 null 档有值');
      }
      return bad.length ? bad.join('；') : null;
    },
  },
];
const S14C_WHERE = new Set(S14C_WHITELIST.map((e) => e.where));
const S14C_UNKNOWN = S14C_HITS.filter((h) => !S14C_WHERE.has(h.key))
  .map((h) => `src/${h.rel}:${h.fn} [${h.field} ${JSON.stringify(h.op)} 跨行消费，且不在白名单]`);
check('S14C-1 白名单外的跨行真值消费必须为空（S14 的跨行盲区由这一条补上）', S14C_UNKNOWN, []);
// 反向：白名单里每一条都必须**真的**命中。否则白名单会腐烂成一份自我感觉良好的名单
// （文件改名了、函数被拆了，条目还留着，看着像"处理过"）。
const S14C_MISSING = S14C_WHITELIST.filter((e) => !S14C_HITS.some((h) => h.key === e.where))
  .map((e) => `${e.where}（白名单里有，代码里已经没有了）`);
check('S14C-2 白名单每一条都必须真的命中（文件改名/函数拆走后必须来销账）', S14C_MISSING, []);
// 每个条目必须有可执行守卫 + 能让它变红的反例实现。
const S14C_UNGARDED = S14C_WHITELIST
  .filter((e) => typeof e.guard !== 'function' || typeof e.dirtyImpl !== 'function')
  .map((e) => e.where);
check('S14C-5 白名单每条都要「行为守卫 + 反例实现」（防只往数组里加名字）', S14C_UNGARDED, []);
// 守卫必须一边绿一边红：在真实实现上通过，在它自己的反例实现上必须失败。
//
// **每一项都要先过形状检查再调用**：M4 变异（往数组里塞一条只有 `where/why` 的条目）
// 第一版在这里抛 `TypeError: e.guard is not a function`，脚本直接崩了。
// 崩溃不是红——红会指名「哪一条、缺什么」，崩溃只会留一行堆栈，读者得自己猜。
// 而且崩在循环里意味着**后面的断言一条都没跑**，等于把已知问题换成了未知问题。
// 现在缺守卫记成一条红并跳过调用，其余条目照常验完。
const S14C_GUARD_FAILS = [];
const S14C_GUARD_DEAD = [];
for (const e of S14C_WHITELIST) {
  if (typeof e.guard !== 'function' || typeof e.dirtyImpl !== 'function') {
    S14C_GUARD_FAILS.push(`${e.where}：条目缺 guard/dirtyImpl，跳过守卫验证（S14C-5 会单独判它）`);
    continue;
  }
  const realMsg = e.guard(e.impl);
  if (realMsg) S14C_GUARD_FAILS.push(`${e.where}：守卫在**真实实现**上就失败了——${realMsg}`);
  const dirtyMsg = e.guard(e.dirtyImpl);
  if (!dirtyMsg) S14C_GUARD_DEAD.push(`${e.where}：守卫对它自己的反例实现仍是绿的（守卫没有牙齿）`);
}
check('S14C-3 每条白名单守卫都必须在真实实现上通过', S14C_GUARD_FAILS, []);
check('S14C-4 每条白名单守卫都必须能判出自己的反例实现（否则它只是恒绿）', S14C_GUARD_DEAD, []);
// S14C-7：把「白名单长度 > 有行为断言守卫的数量就 FAIL」写成一条显式计数断言。
//
// S14C-5 判「有没有交守卫」，S14C-4 判「守卫有没有牙齿」，两条合起来已经有这个含意；
// 但单独写一条计数，是为了让**加名字的成本**在输出里看得见：
// 谁往数组里塞一条，报错会直接说「白名单 4 条，其中只有 3 条带有效守卫」，
// 而不是散在两条里要人拼。判据的可读性也是判据的一部分。
const S14C_GUARDED = S14C_WHITELIST.filter((e) => typeof e.guard === 'function'
  && typeof e.dirtyImpl === 'function'
  && !e.guard(e.impl)
  && Boolean(e.guard(e.dirtyImpl))).length;check('S14C-7 白名单条目数必须等于「带有效守卫的条目数」（加名字不加守卫就红）',
  S14C_WHITELIST.length, S14C_GUARDED);
// 正向控制：同一套扫描必须认得出跨行脏样本，也必须放过「字段被比较」那种形状。
const S14C_DIRTY_SRC = [
  'function dirtyOne(a) {',
  '  const v = a.needsHumanConfirm',
  '    ? 1 : 0;',
  '  return v;',
  '}',
].join('\n');
const S14C_NEG_SRC = [
  'function negOne(source) {',
  '  const state = typeof source.needsHumanConfirmState === \'string\'',
  '    ? source.needsHumanConfirmState.toUpperCase()',
  '    : null;',
  '  return state;',
  '}',
].join('\n');
const S14C_DIRTY_HITS = crossLineScan([{ rel: 'synthetic/dirty.ts', src: S14C_DIRTY_SRC }]);
const S14C_NEG_HITS = crossLineScan([{ rel: 'synthetic/neg.ts', src: S14C_NEG_SRC }]);
check('S14C-6a 正向控制：跨行脏样本必须被扫出来（判据不是恒绿）',
  S14C_DIRTY_HITS.map((h) => `${h.rel}:${h.fn}:${h.field}`), ['synthetic/dirty.ts:dirtyOne:needsHumanConfirm']);
check('S14C-6b 负样本：`typeof x === \'string\' ? …` 这种「字段被比较」不许命中（要求①）',
  S14C_NEG_HITS.map((h) => `${h.rel}:${h.fn}:${h.field}`), []);

// ---------- S15. 数据层只有一个出口：`=== true/false` 只许出现在具名函数体里 ----------
//
// 「压平 ≠ 二元」——同一条标准必须两端都写，否则下一轮又会把正解当漏项（或反过来）。
//
// 判据只对 `specPreReview.ts`（数据层）收紧，不对渲染层：渲染层里
// `result.needsHumanConfirm === true` / `=== null` 两支显式列全**是**正确的三次分派，
// 禁掉它反而会逼出 `!== false` 这种把 null 混进 true 的写法（S13b-3 就是为它立的）。
//
// 数据层要严，因为这里的 `=== true` 一旦带上默认值（`?? false`、`Boolean()`、
// 三元 else 支），谎话就从类型和归一化处进来了，渲染层再正确也救不回去。
console.log('\n---------- S15. specPreReview.ts 的三态判据只许在具名出口里 ----------');
const UTILS_RAW = UTILS_SRC;
/** 取某个具名函数的行号区间（1-based，含首尾）。找不到返回 null。 */
function bodyLineRange(src, name) {
  const lines = src.split(/\r?\n/);
  const startIdx = lines.findIndex((l) => new RegExp(`^export function ${name}\\s*\\(`).test(l));
  if (startIdx === -1) return null;
  for (let i = startIdx + 1; i < lines.length; i += 1) {
    if (lines[i] === '}') return [startIdx + 1, i + 1];
  }
  return [startIdx + 1, lines.length];
}
/** 三态判据的两个具名出口：归一（VO → 三态）与「只表达需人工」的单态谓词。 */
const EXIT_FNS = ['resolveHumanConfirm', 'isHumanConfirmRequired'];
const EXIT_RANGES = EXIT_FNS.map((n) => bodyLineRange(UTILS_RAW, n));
const inExit = (line) => EXIT_RANGES.some((r) => r && line >= r[0] && line <= r[1]);
const BARE_TRITEST = /(?<![.\w])needsHumanConfirm\s*===\s*(true|false)/;
const strayTriTests = codeLines(UTILS_RAW)
  .filter(({ line, text }) => BARE_TRITEST.test(text) && !inExit(line))
  .map(({ line, text }) => `specPreReview.ts:${line} ${text.trim()}`);
check('S15 specPreReview.ts 里 `needsHumanConfirm === true/false` 只许出现在具名出口函数体内',
  strayTriTests, []);

// 出口函数必须真的存在——否则下面的「在函数体内就放过」会变成「全都放过」。
check('S15b 两个具名出口都必须能被定位到（否则豁免范围退化成全文件）',
  EXIT_RANGES.filter(Boolean).length, EXIT_FNS.length);

// ---------- S15d. 具名出口的行为必须被钉住（形状对 ≠ 行为对）----------
//
// 变异 M4 抓到的缺口：把 `isHumanConfirmRequired` 的实现改成恒 `return false`，
// 465 条**全绿**。因为 S15 只查「`=== true` 出现在哪个函数体里」——它守的是
// 代码形状，不是行为。而这恰恰是最要命的一档：恒 false 意味着「需人工确认」的
// 徽标永远不出现，用户不会去勾核对，比原来的压平更糟（压平至少还会显示 false 态）。
//
// 这条与 S13c-5 的分工：S13c-5 验的是**文案表**（`humanConfirmTriText`），
// 这条验的是**谓词**（决定徽标渲不渲染的那一个）。两者可以各自独立改坏。
console.log('\n---------- S15d. isHumanConfirmRequired 的行为（不只是形状）----------');
checkTrue('S15d utils 导出 isHumanConfirmRequired（`需人工` 这一档的具名出口）',
  typeof m.isHumanConfirmRequired === 'function',
  '未导出该出口 → 数据层仍在各处散写 `=== true`');
if (typeof m.isHumanConfirmRequired === 'function') {
  const PREDICATE_CASES = [
    ['true（需人工）', true, true],
    ['false（查实不需要）', false, false],
    ['null（未留痕）', null, false],
    ['undefined（缺失）', undefined, false],
  ];
  for (const [tag, input, want] of PREDICATE_CASES) {
    check(`S15d-${String(input)} isHumanConfirmRequired(${tag}) → ${want}`,
      m.isHumanConfirmRequired(input), want);
  }
  // 状态位优先也要透传到谓词：UNKNOWN 的 `needsHumanConfirm=true` 是脏数据，
  // 谓词必须跟着归一结果走（否则徽标会按脏值渲染成「需人工」）。
  check('S15d-5 isHumanConfirmRequired({取值 true, state UNKNOWN}) → false（状态位优先）',
    m.isHumanConfirmRequired({ needsHumanConfirm: true, needsHumanConfirmState: 'UNKNOWN' }), false);
  check('S15d-6 isHumanConfirmRequired({取值 null, state NOT_APPLICABLE}) → false',
    m.isHumanConfirmRequired({ needsHumanConfirm: null, needsHumanConfirmState: 'NOT_APPLICABLE' }), false);
  // 三元必须互不相同：只有 true 那档能过，另两档都必须是 false。
  // 这条防的是「恒 true」这种反向改坏（那样 false 态会被涂成需人工）。
  const predSigs = [true, false, null].map((v) => String(m.isHumanConfirmRequired(v)));
  checkTrue('S15d-7 谓词对三态不能同值（恒 true / 恒 false 都会在这里红）',
    predSigs[0] === 'true' && predSigs[1] === 'false' && predSigs[2] === 'false',
    `实际 ${JSON.stringify(predSigs)}`);
}

// 自证：拿一段**合成源码**（有函数头、有体内命中、有体外命中）喂给同一个// `bodyLineRange` + `inExit`，体内的第 5 行必须被放过、体外的第 10 行必须被判出。
//
// 第一版这里写错了：我拿 `const value = source.needsHumanConfirm; if (value === true)`
// 当体内样本，而它根本不匹配 `needsHumanConfirm === true`（中间隔着 `value =`），
// 于是「认不出体内样本」红得莫名其妙。判据本身没错，是样本不代表真实形态——
// 合成一段真的含 `needsHumanConfirm === true` 在函数体内的源码，才验得准。
const S15_FAKE_SRC = [
  'export function resolveHumanConfirm(',            // 1
  '  source: HumanConfirmSource,',                   // 2
  '): HumanConfirmTri {',                            // 3
  '  const needsHumanConfirm = source.needsHumanConfirm;',   // 4
  '  if (needsHumanConfirm === true) {',              // 5 ← 体内，必须放过
  '    return true;',                                 // 6
  '  }',                                              // 7
  '}',                                                // 8
  '',                                                 // 9
  'export const badge = needsHumanConfirm === true ? x : y;', // 10 ← 体外，必须判出
].join('\n');
const S15_FAKE_RANGE = bodyLineRange(S15_FAKE_SRC, 'resolveHumanConfirm');
const inFakeExit = (line) => (S15_FAKE_RANGE
  && line >= S15_FAKE_RANGE[0] && line <= S15_FAKE_RANGE[1]) || false;
const s15Dead = [];
if (!S15_FAKE_RANGE) s15Dead.push('定位不到合成源码里的函数体');
if (!BARE_TRITEST.test('  if (needsHumanConfirm === true) {')) s15Dead.push('认不出裸的 === true');
if (inFakeExit(5) !== true) s15Dead.push('体内样本（第 5 行）没有被放过');
if (inFakeExit(10) !== false) s15Dead.push('体外样本（第 10 行）没有被判出');
check('S15c 正向控制：S15 的判据对「体内」会放过、对「体外」会判出（不是恒绿也不是恒红）',
  s15Dead, []);

// ---------- S16. 「压平 ≠ 二元」这条标准必须写进代码，不能只活在对话里 ----------
//
// 今天半天之内，同一条标准被两个人从两个方向判错：先是我把只该有 true 分支的
// 说明句算成压平点，再是 Chief 把 `humanConfirmBadge` 的二元判成漏了三态。
// 判据不是「有没有 else」，而是「该位置三态是否承载不同语义」：
//   · 三态都要有不同结果（徽标 / Alert 走哪一条）→ 二元就是压平，必须三档
//   · 三态只有一个值有意义（409 说明只在 true 时成立）→ 二元是正解，写三档反而错
// 把这条写进源码注释，读代码的人就不必再猜上一次的结论。
const STANDARD_RE = /压平\s*≠\s*二元/;
checkTrue('S16 「压平 ≠ 二元」的标准必须写在 specPreReview.ts 的注释里（不只活在对话中）',
  STANDARD_RE.test(UTILS_RAW),
  '未在 specPreReview.ts 找到该标准的说明，下一个人会重复今天两个方向的误判');

// ---------- S17. ④ 特性与故事页必须补回「需人工确认」真信号，且数据必须来自真实留痕 ----------
//
// 背景：`ParseLevelTag` 删除后（1f00f05），④ 页成了**全页零「需人工确认」提示**——
// 而这一页的阶段 `FEATURE_STORY_GENERATE` 本来就会落留痕（`FeatureVersionService:131`
// 走 `AiCallContext` → `AiRunRecorder`），真值拿得到，只是没人接。
//
// 补这一行时有两个坑，两个都必须被断言挡住，否则「补上了」只是交付出的一句空话：
//
//   坑① **照抄 ②⑪ 的写法不会渲染任何东西。** 那两页传的是 `signature={spec?.signature}`，
//        但 ④ 页的数据源是 Feature VO（`FeatureService.toVO` 只有 id/code/name/leader…），
//        压根没有 signature 字段。传过去是 undefined → `mode` 为空 →
//        `ArtifactSignatureBar.tsx:98 if (!mode) return null` 早退，
//        **连 `humanFlag` 一起吞掉**。补了个看不见的东西，比不补更糟：
//        交付说明会写「已补」，而用户屏幕上什么都没有。
//
//   坑② **为了让那个早退不触发而编一个 aiMode。** 例如 `aiMode="MOCK"`——页面立刻
//        显示「演示生成器」，可这一页的数据可能是 REAL 生成的真特性。这是今天
//        反复出现的「为了让界面有东西看而造假」的同一类。
//
// 所以判据不能只写「用了这个组件」，必须同时锁住「数据从留痕来」。
const STORY_PANEL_SRC = readFileSync(
  join(FRONTEND, 'src', 'pages', 'detail', 'FeatureStoryPanel.tsx'), 'utf8',
);
const STORY_CODE = stripComments(STORY_PANEL_SRC);

/** ④ 页里签名条那段 JSX（`<ArtifactSignatureBar … />`），找不到返回空串。 */
const S17_BAR = (() => {
  const i = STORY_CODE.indexOf('<ArtifactSignatureBar');
  if (i < 0) return '';
  const end = STORY_CODE.indexOf('/>', i);
  return end < 0 ? '' : STORY_CODE.slice(i, end + 2);
})();

checkTrue(
  'S17a ④ 页渲染签名条（该页删掉 ParseLevelTag 后，全页没有任何「需人工确认」提示）',
  S17_BAR.length > 0,
  '未在 FeatureStoryPanel.tsx 找到 <ArtifactSignatureBar …>；'
  + '该页的阶段 FEATURE_STORY_GENERATE 会落留痕，真值拿得到却没接',
);

// 「必须如何」：三态一律交给唯一出口。单写「不许 === true」是「不得如何」，
// 在整段被删掉时同样通过——今天已经踩过一次这种可渡过的判据。
// 注意断言的是**整页**而不是签名条那段：实现把标记拆出了签名条（见 S17b-2），
// 锁在签名条里就会锁住一种写法，而缺陷是按写法出现的。
checkTrue(
  'S17b ④ 页把三态交给 resolveHumanConfirm（不自己写 === true / Boolean()）',
  /const\s+tri\s*=\s*resolveHumanConfirm\(/.test(STORY_CODE),
  '未在 FeatureStoryPanel.tsx 看到 `const tri = resolveHumanConfirm(…)`，三态可能又在这一处被压平',
);

// 布局判据：三态标记必须**在签名条之外**独立渲染。
// 理由是可复现的：`ArtifactSignatureBar.tsx:98 if (!mode) { return null; }` 在 `humanFlag`
// 计算之前就早退。④ 页的留痕可能没有 aiMode（历史行 / 结构化适配路径），
// 把标记塞回签名条，这条留痕的「未留痕」提示会连人带标记一起消失。
checkTrue(
  'S17b-2 ④ 页的三态标记不交给签名条代渲（它来源缺失时会 return null，把标记一起吞掉）',
  !/<ArtifactSignatureBar[\s\S]{0,400}?needsHumanConfirm=/.test(S17_BAR),
  '签名条拿到了 needsHumanConfirm；④ 页留痕缺 aiMode 时该组件整体 return null，标记会静默消失',
);

// 坑①的正面判据：「signature 必须从留痕派生」。
// 之所以锁 `humanFlag.execution` 而不是锁「不许为 undefined」：后者无法用文本判，
// 而前者正是唯一能给出真值的来源，缺了它就只能编。
//
// **不能全文 grep。** 这段数据是 `useMemo` 派生的，`humanFlag.execution` 在文件里出现两次：
// 一次是 `const e = humanFlag.execution;`（真正的取数），一次是依赖数组 `[humanFlag.execution]`。
// 只改前者、留着后者，全文 grep 照样命中 → 判据恒绿。所以切片到 useMemo 的**函数体**里判。
const S17_SIG_BODY = (() => {
  const start = STORY_CODE.indexOf('const storySignature = useMemo(');
  if (start < 0) return '';
  // 依赖数组形如 `}, [humanFlag.execution]);`，以它作为函数体终点
  const end = STORY_CODE.indexOf('}, [humanFlag.execution]);', start);
  return end < 0 ? '' : STORY_CODE.slice(start, end + 2);
})();

checkTrue(
  'S17c ④ 页的 signature 从真实留痕派生（humanFlag.execution 是取数来源，不是只出现在依赖数组里）',
  /const\s+e\s*=\s*humanFlag\.execution/.test(S17_SIG_BODY)
  && /aiMode:\s*e\.aiMode/.test(S17_SIG_BODY),
  '签名条没有从留痕取数；Feature VO 不含 signature，这样传过去组件会在 if (!mode) 处整体早退',
);

// 坑②：字面量 aiMode 是「不得如何」，单独写会在整段被删时通过（S17a 已锁「必须在」），
// 这里再锁一次是因为它的危害不是「少了」而是「假了」——宁可红，不许静默造假。
checkTrue(
  'S17d ④ 页不许给签名条传字面量 aiMode（防为绕过早退而把真数据标成 MOCK）',
  !/aiMode\s*=\s*["'](?:MOCK|REAL)["']/.test(S17_BAR)
  && !/aiMode\s*=\s*\{\s*["'](?:MOCK|REAL)["']\s*\}/.test(S17_BAR),
  '签名条拿到了写死的 aiMode，页面来源徽标将不再反映真实留痕',
);

// 三态入口的活体检查：把最关键的 `humanFlag.execution` 拿掉，S17c 必须变红。
// 没有这一条，S17c 可能只是被另一处同名文本碰巧满足。
const S17_MUT = STORY_CODE.replace(/humanFlag\.execution/g, 'undefined');
checkTrue(
  'S17e 活体检查：去掉 humanFlag.execution 后 S17c 必须判失败（判据不是恒绿）',
  STORY_CODE.length > 0 && !/humanFlag\.execution/.test(S17_MUT),
  '变异后仍含 humanFlag.execution，说明该判据的匹配范围不对',
);

// 阶段参数必须走统一映射表，不许在页面里手写字符串——
// `SKILL_STAGES_OF_FLOW` 是与后端 `SkillStageEnum` 对齐的唯一出口。
checkTrue(
  'S17f ④ 页的留痕查询走 SKILL_STAGES_OF_FLOW.FEATURE_STORY（与后端枚举对齐的唯一出口）',
  /useHumanConfirmFlag\(/.test(STORY_CODE)
  && /SKILL_STAGES_OF_FLOW\.FEATURE_STORY/.test(STORY_CODE),
  '未用统一映射表查留痕阶段；手写字符串会在后端改枚举名时静默失效',
);

// ---------- 18. 级别展示必须看 parseLevelState，不能只看 parseLevel ----------
//
// 背景（本批实测）：`parse_level_state` 这一列 2026-11-15 之后在库里就有了，
// 但前端一个消费点都没有。于是 `UNKNOWN + parseLevel=3` 照样渲染成 `L3`，
// 而且因为 `>= 3` 还会被染成橙色——**一个「不知道」被画成了「知道且很严重」**。
//
// 「UNKNOWN + 有值」为什么危险：`877f76a` 之前 `RealAiGateway` 有三条路径往
// `parse_level` 里硬写 `0`/`1`/`0`（`:139`/`:215`/`:386`），与真实 L1 在库里
// **字节级相同**。V29 的迁移注释明确拒绝「1..5 就当 APPLIED」的回填，
// 理由正是任何按值显示的方案都会把那批假 1 包装成「有出处」。
// 所以 UNKNOWN 一律不显示数字，与值是多少无关。
//
// 判据只验行为、不验签名：`toParseLevel` 第二参数怎么写（可选参数 / 默认值 /
// 解构）都行，因为「参数个数」数不出这些写法（实测 `.length` 在四种合法写法里
// 三种仍是 1）。验签名会让下一个人为了迁就判据去改签名。
check('S18a APPLIED 才算「有级别」：toParseLevel(3, "APPLIED") 原样返回 3',
  m.toParseLevel(3, 'APPLIED'), 3);
check('S18b UNKNOWN + 有值 → null（不许把「不知道」画成 L3）',
  m.toParseLevel(3, 'UNKNOWN'), null);
check('S18c NOT_APPLICABLE + 有值 → null（本来就没走解析链）',
  m.toParseLevel(3, 'NOT_APPLICABLE'), null);
check('S18d UNKNOWN 时 L1 也不许显示（假 1 与真 L1 字节级相同）',
  m.toParseLevel(1, 'UNKNOWN'), null);
check('S18e APPLIED 仍受 1~5 边界约束（不因加了 state 就放松）',
  m.toParseLevel(9, 'APPLIED'), null);
check('S18f 单参调用保持向后兼容（老接口无该字段时不改变既有行为）',
  m.toParseLevel(3), 3);

// 状态字段缺失 ≠ 状态是 UNKNOWN：前者是「接口没告诉我们」（老后端/未部署），
// 后者是「后端明确说不知道」。两者都必须不显示数字吗？
// —— 不是。缺失时保持既有行为，否则一次前端发版会让所有未升级后端的
// 环境全站变成「未记录」。这条边界单独钉住。
check('S18g 状态字段整格缺失时保持既有行为（不因未升级后端就全站变「未记录」）',
  m.toParseLevel(3, undefined), 3);

// ---------- 18b. parseLevelLabel 第二实参判据（模式 D） ----------
//
// **这条为什么不是多余的，先看实测。** 2026-11-15 把 `parseLevelLabel` 的第二形参
// 从 `state?: unknown` 改成 `state: unknown`（去掉可选）之后，编译器只拦住三种
// 坏写法里的一种：
//
//   删掉第二实参 `parseLevelLabel(r.parseLevel)`        → error TS2554: Expected 2 arguments, but got 1.
//   写死 `parseLevelLabel(r.parseLevel, undefined)`     → tsc 绿
//   写死 `parseLevelLabel(r.parseLevel, "APPLIED")`     → tsc 绿
//
// 后两种和「省略」在运行时等价：`undefined` 走进 `toParseLevel` 的老后端兼容分支，
// 于是 `UNKNOWN + parseLevel=3` 照样被画成 `L3`——正是本段要消灭的那个画面。
// 形参类型是 `unknown`，`undefined` 与任意字符串都合法，编译器没有立场拒绝它们。
//
// 所以这条判据保的是**编译期拦不住的那两类写法**，不是「比类型系统更严」。
// 类型系统管「漏传」，这条管「传错」，两者不重叠。
//
// **扫两个函数，不只是 parseLevelLabel。** 第一版只扫 `parseLevelLabel`，
// 于是豁免分支是死代码：`parseLevelLabel` 的调用点里根本没有裸 `state`，
// 而真正接受状态的那个函数 `toParseLevel` 一个点都没被看见。
// 实测变异 `toParseLevel(raw, state)` → `toParseLevel(raw, state as any)`，判据照样绿。
// 判据扫不到的地方，就是它保护不到的地方——豁免写在哪儿，就得扫到哪儿。
//
// 干净态为什么红 0：`parseLevelLabel` 三处调用全带 `.parseLevelState`；
// `toParseLevel` 五处，四处带 `.parseLevelState`，唯一的裸标识符转手在
// `specPreReview.ts:70` 的 `toParseLevel(raw, state)`——utils 内部把形参原样往下传，
// 那里没有对象可点。豁免只给这一个文件 + 这一个裸标识符，别处不开口子。
const PARSE_STATE_EXEMPT_FILE = 'utils/specPreReview.ts';
const PARSE_STATE_FNS = ['parseLevelLabel', 'toParseLevel'];

// 从 `(` 起配平取实参串（认引号与转义，免得字符串里的括号把配平带歪）。
function argsTextAt(src, lparen) {
  let depth = 0;
  let quote = null;
  for (let i = lparen; i < src.length; i += 1) {
    const ch = src[i];
    if (quote) {
      if (ch === '\\') { i += 1; continue; }
      if (ch === quote) quote = null;
      continue;
    }
    if (ch === '"' || ch === "'" || ch === '`') { quote = ch; continue; }
    if (ch === '(') depth += 1;
    else if (ch === ')') {
      depth -= 1;
      if (depth === 0) return src.slice(lparen + 1, i);
    }
  }
  return null;
}

// 按顶层逗号切实参（嵌套的 ()/[]/{} 与引号里的逗号都不切）。
function splitTopArgs(text) {
  const out = [];
  let depth = 0;
  let quote = null;
  let cur = '';
  for (let i = 0; i < text.length; i += 1) {
    const ch = text[i];
    if (quote) {
      cur += ch;
      if (ch === '\\') { cur += text[i + 1] ?? ''; i += 1; continue; }
      if (ch === quote) quote = null;
      continue;
    }
    if (ch === '"' || ch === "'" || ch === '`') { quote = ch; cur += ch; continue; }
    if (ch === '(' || ch === '[' || ch === '{') depth += 1;
    else if (ch === ')' || ch === ']' || ch === '}') depth -= 1;
    if (ch === ',' && depth === 0) { out.push(cur.trim()); cur = ''; continue; }
    cur += ch;
  }
  if (cur.trim() !== '' || out.length > 0) out.push(cur.trim());
  return out;
}

// 扫 src，返回每个调用点（跳过函数定义行）。两个函数一起扫。
function findParseStateCalls(src) {
  const calls = [];
  for (const fn of PARSE_STATE_FNS) {
    const re = new RegExp(`${fn}\\s*\\(`, 'g');
    for (const mm of src.matchAll(re)) {
      const before = src.slice(Math.max(0, mm.index - 40), mm.index);
      if (/function\s+$/.test(before)) continue; // 定义，不是调用
      const lparen = src.indexOf('(', mm.index);
      const text = argsTextAt(src, lparen);
      if (text === null) continue;
      calls.push({
        fn,
        line: src.slice(0, mm.index).split('\n').length,
        args: splitTopArgs(text),
      });
    }
  }
  return calls;
}

// 判一个调用点是否合规：第二实参必须存在，且以 `.parseLevelState` 收尾；
// 豁免文件里的裸 `state`（唯一出口原样转手）。
function parseStateCallProblem(rel, call) {
  if (rel === PARSE_STATE_EXEMPT_FILE && call.args[1] === 'state') return null;
  const at = `${rel}:${call.line} ${call.fn}(...)`;
  if (call.args.length < 2) return `${at} 只传了 1 个实参（第二实参省略 = 状态永远丢失）`;
  const arg = call.args[1];
  if (arg === 'undefined') return `${at} 第二实参写死 undefined（与省略等价，tsc 拦不住）`;
  if (/^['"`]/.test(arg)) return `${at} 第二实参是字面量 ${arg}（必是假的，tsc 拦不住）`;
  if (!/\.parseLevelState$/.test(arg)) return `${at} 第二实参 ${arg} 不以 .parseLevelState 收尾`;
  return null;
}

const parseStateProblems = [];
let parseStateCallCount = 0;
for (const file of walkSource(SRC_ROOT)) {
  const rel = file.slice(SRC_ROOT.length + 1).replace(/\\/g, '/');
  for (const call of findParseStateCalls(stripComments(readFileSync(file, 'utf8')))) {
    parseStateCallCount += 1;
    const problem = parseStateCallProblem(rel, call);
    if (problem) parseStateProblems.push(problem);
  }
}
check('S18h parseLevelLabel / toParseLevel 的每个调用点都必须把状态传下去（模式 D：第二实参以 .parseLevelState 收尾）',
  parseStateProblems, []);
// 扫描器自身不能恒绿：一个调用点都没找到时，上面的空数组毫无意义。
checkTrue('S18i 扫描器确实找到了调用点（找不到就说明正则或 walkSource 坏了，S18h 成了空判）',
  parseStateCallCount >= 8, `只找到 ${parseStateCallCount} 个调用点`);
// 两个函数都得被扫到——只扫到一个时 S18i 仍可能满足，但豁免分支会重新变成死代码。
const scannedFns = [...new Set(
  walkSource(SRC_ROOT).flatMap((file) => findParseStateCalls(
    stripComments(readFileSync(file, 'utf8')),
  ).map((c) => c.fn)),
)].sort();
check('S18i2 两个函数都有调用点被扫到（只扫到一个时豁免分支会变回死代码）',
  scannedFns, [...PARSE_STATE_FNS].sort());

// S18h 的活体检查：拿合成源码喂给同一个判据，三种坏写法必须各自被判出。
// 没有这一条，S18h 可能只是「今天恰好没违规」，而不是「违规时真会红」。
const PARSE_STATE_FAKE = [
  'const a = parseLevelLabel(r.parseLevel, r.parseLevelState);', // 1 合规
  'const b = parseLevelLabel(r.parseLevel);',                    // 2 省略
  'const c = parseLevelLabel(r.parseLevel, undefined);',         // 3 写死 undefined
  'const d = parseLevelLabel(r.parseLevel, "APPLIED");',         // 4 字面量
  'const e = parseLevelLabel(x, humanFlag.execution?.parseLevelState);', // 5 合规
  'const f = toParseLevel(v, r.parseLevelState);',               // 6 合规
  'const g = toParseLevel(v, state as any);',                    // 7 非豁免文件的裸标识符
].join('\n');
const fakeProblems = findParseStateCalls(PARSE_STATE_FAKE)
  .map((call) => parseStateCallProblem('pages/T.tsx', call))
  .filter((p) => p !== null);
check('S18j 活体检查：合成源码里四种坏写法必须全被判出（判据不是恒绿）',
  fakeProblems.length, 4);
checkTrue('S18k 活体检查：合规的三处必须放过（判据不是恒红）',
  findParseStateCalls(PARSE_STATE_FAKE)
    .filter((call) => parseStateCallProblem('pages/T.tsx', call) === null).length === 3,
  '合规样本被误判');
// 豁免必须**只**认那个文件里的裸 `state`：同一个裸 `state` 换个文件就得判红。
// 这一条是第一版的教训——当时豁免分支从没被执行过，等于死代码。
check('S18k2 活体检查：裸 state 只在豁免文件里放过，换文件必红',
  parseStateCallProblem(PARSE_STATE_EXEMPT_FILE,
    findParseStateCalls('const x = toParseLevel(raw, state);')[0]), null);
checkTrue('S18k3 活体检查：同一个裸 state 在别处必须判红（豁免不能外溢）',
  parseStateCallProblem('pages/T.tsx',
    findParseStateCalls('const x = toParseLevel(raw, state);')[0]) !== null,
  '豁免外溢了：别的文件写裸 state 也能过');

// ---------- R16. 条件小句必须进入判定（R15 + C 组 + 过程词，同一个缺口） ----------
//
// 2026-11-15 实测：判定链今天只有一条规则——句里出现「同意放行/可以放行」就 pass，
// 出现「不能通过」就 reject。**两个结论词之间那段条件小句，一个字都没读。**
// 于是 `已整改，之后可以放行` 和 `尚未整改，之后同意放行` 同色，而这两句意思正好相反。
// 这不是十三条彼此独立的 bug，是同一个缺口：
//
//   A 组（带完成标记）      今天 pass，且**本来就该** pass → 写成反向锁（零风险）
//   B 组（无完成标记）      该 conditional，今天 pass/neutral → 跟实现同一笔
//   C 组（否定修饰条件动词）该 conditional，今天 pass       → 跟实现同一笔
//   陷阱组（否定修饰发现/存在动词或名词）  该 pass，今天 pass → 反向锁（**必须有**）
//
// 陷阱组为什么不能省：把 C 组写成「出现 尚未/未/没有/不 就判 conditional」，
// 这七句会一起翻成 conditional——用两个新 bug 换两个旧 bug。
// 而没有陷阱组，谁给「不」加一个短路，C 组立刻全绿且没有任何一条会红。
//
// A 组为什么也留：它防的是「下一个人为了让 B 组变绿，把完成标记那条路径砍掉」。
//
// **「测不出任何新 bug」这句原来是错的，2026-11-15 测试 用变异实验推翻了它。**
// 只去掉 `hasDeferredCondition` 里判断完成标记的那一维（其余一个字不动），
// A 组 6 条里塌 5 条，而 B/C/陷阱/过程词/I3/P2 全对：
//     M1' 命中 DEFERRED_CONDITION 就直接降级、不看 COMPLETION_MARKERS
//         接口已补齐，之后可以放行      pass → conditional
//         问题已修复，之后同意放行      pass → conditional
//         已整改，之后可以放行          pass → conditional
//         已整改完成，之后可以放行      pass → conditional
//         已提交补充说明，之后同意放行  pass → conditional
// 所以 A 组是「完成标记」这一维**在全仓唯一的守卫**，既不重叠也不含糊。
// 按旧注释把它读成摆设，下一个人就会把 `COMPLETION_MARKERS` 当多余代码删掉。
//
// 同样地，C 组 6 条里恰好 4 条只能靠「否定」这一维守着（`没有整改`/`不整改`/
// `未完成整改`/`尚未修复` 都没有「之后」，条件正则碰不到它们）——
// 只去掉否定维度，这 4 条会翻回 pass，其余全对。

// A 组：反向锁。带「已/完成」等完成标记 + 结论词在后 → 条件已满足，就是 pass。
const R16_A = [
  '接口已补齐，之后可以放行',
  '问题已修复，之后同意放行',
  '已整改，之后可以放行',
  '已整改完成，之后可以放行',
  '已提交补充说明，之后同意放行',
  '已复审通过，可以进入开发',
];
for (const s of R16_A) {
  check(`R16-A（反向锁）${JSON.stringify(s)} 条件已满足 → pass`, toneOf(s), 'pass');
}

// 陷阱组：否定词修饰的是「发现/存在」这类动词或「问题/风险」这类名词，
// 等于在说「条件成立」→ pass。这七句今天全绿，写进去零风险，
// 但它们是 C 组唯一的护栏。
const R16_TRAP = [
  '没有问题，可以放行',
  '没有风险，同意放行',
  '不存在阻断问题，同意放行',
  '未发现阻断项，同意放行',
  '没有遗留问题，可以放行',
  '无阻断问题，同意放行',
  '不影响放行，同意通过',
];
for (const s of R16_TRAP) {
  check(`R16-陷阱（反向锁）${JSON.stringify(s)} 否定不修饰条件 → pass`, toneOf(s), 'pass');
}

// B 组：无完成标记的条件句 → conditional。「之后」把条件与结论分到两个小句，
// 而结论词在后，今天取最后一个证据只看到结论，于是 pass。
const R16_B = [
  '补充说明，之后同意放行',
  '整改，之后可以放行',
];
for (const s of R16_B) {
  check(`R16-B ${JSON.stringify(s)} 条件未满足 → conditional`, toneOf(s), 'conditional');
}

// C 组：否定词作用于条件动词（整改/修复/完成），且句中没有任何完成标记
// → 条件是「还没做」→ conditional。与 A 组的差别只有一个「已」字。
//
// 带「之后」的版本**必须一起写**：R15 的难点全在「之后」把条件与结论切成两个小句，
// 不带「之后」的句子走的是另一条判定路径（同一小句内）。只写不带「之后」的，
// 等于最难覆盖的那一半没被测到——而它照样全绿，看不出缺口。
const R16_C = [
  '尚未整改，之后同意放行',
  '未整改，之后可以放行',
  '没有整改，之后同意放行',
  '不整改，之后同意放行',
  '未完成整改，之后可以放行',
  '尚未修复，之后同意放行',
  // 同一批动词的短句形态（无「之后」）：靠的是「否定词紧贴条件动词」那一维，
  // 与上面的跨小句维度互为补充，不能只写一边。
  '没有整改，同意放行',
  '不整改，同意放行',
  '未完成整改，同意放行',
  '尚未修复，同意放行',
];
for (const s of R16_C) {
  check(`R16-C ${JSON.stringify(s)} 条件被否定 → conditional`, toneOf(s), 'conditional');
}

// 过程词：只有「过程词 + 无结论词」才是有条件；加了结论词就是另一个分支。
// 「建议复审后再提交」= 改完再来一轮（conditional），
// 「已复审通过，可以进入开发」= 已经过了（pass）。两条必须同时成立，
// 否则把过程词加进条件词表就是一次纯粹的放宽。
const R16_PROC = ['建议复审后再提交', '建议重新评审后再提交', '建议补充材料后再提交'];
for (const s of R16_PROC) {
  check(`R16-过程词 ${JSON.stringify(s)} 无结论词 → conditional`, toneOf(s), 'conditional');
}

// R16 的方向一致性：conditional 与 pass 必须是两种颜色，不能靠一个分支同时满足。
checkTrue('R16 方向一致性：B/C/过程词不得与陷阱组同色（否则判据自相矛盾）',
  R16_B.concat(R16_C, R16_PROC).every((s) => toneOf(s) !== 'pass'),
  `实际 ${JSON.stringify(R16_B.concat(R16_C, R16_PROC).map((s) => [s, toneOf(s)]))}`);

// R16-C-2：否定词后面接**碰触类**动词（修改/调整/更新/刷新/优化/澄清/补充）
// 并且带了**触及对象**，意思是「没动过那些东西」= 影响面小 → pass。
//
// 这条是 Chief 抓到的一个真误报。我的 `CONDITION_NEGATED` 把两类动词混在一张表里：
//   `未整改`      ——「该做的没做」→ conditional
//   `未修改任何配置` ——「没动过，所以安全」→ 必须 pass
// 我原来的理由是「发现 / 存在 / 有 不在动词表里，所以不会被误伤」——
// 那个理由只覆盖了 half of the cases：`修改` / `调整` 恰恰**在**表里。
// 这就是「靠推论说安全」和「跑一条断言」的差别：前者漏了整整一类。
//
// **支点从「量化词」换成「动词类别 + 有对象」**（Chief 2026-11-15 裁决）：
// 我上一版把支点放在「任何/所有」上，但 `未调整现有逻辑` 与 `未调整任何代码`
// 在中文里是一个意思——量词只是语气，不是语义分界。实测三句：
//   未调整现有逻辑 → conditional（错，该 pass）
//   未修改配置     → conditional（错，该 pass）
//   未补充材料     → conditional（错，该 pass）
const R16_C2 = [
  '未修改任何配置，可以放行',
  '未调整任何代码，同意通过',
  '未补充任何材料，同意放行',
  '未修改配置，可以放行',
  '未调整现有逻辑，同意通过',
  '未补充材料，同意放行',
  '未更新文档，可以放行',
  '未优化指标，可以放行',
  '未澄清语义，同意放行',
];
for (const s of R16_C2) {
  check(`R16-C2 ${JSON.stringify(s)} 否定的是「碰触」且带对象 → pass`, toneOf(s), 'pass');
}

// R16-C-2b：**光秃秃一个动词、没对象** → conditional。
// `未修改，请补充` 说的是「还没改」，不是「没碰过」。分界不是量词，是**有没有对象**：
// 有对象 = 说这次改动的范围；无对象 = 说这件事还没做。
//
// 样本必须带**肯定结论词**：不带结论词的 `未修改，请补充` 走的是 D9b
// （有否定标记、没有结论词 → reject，见 I2 组），那是既有口径，不归 R16 管。
// 第一版就用了没结论词的句子，红了才发现红在别处——**样本选错，判据本身没错**。
for (const s of ['未修改，同意放行', '未调整，可以放行', '未澄清，同意通过']) {
  check(`R16-C-2b ${JSON.stringify(s)} 光秃秃动词没对象 → conditional`, toneOf(s), 'conditional');
}
// 反向锁：同一批动词**带对象**就翻成 pass。两边都在，才证明支点是对象而不是动词本身。
for (const s of ['未修改配置，同意放行', '未调整代码，可以放行']) {
  check(`R16-C-2b-2 ${JSON.stringify(s)} 同动词带对象 → pass（支点是对象）`, toneOf(s), 'pass');
}

// R16-C-3：「整改 / 修复 / 补齐」类**永远不开口子**，带不带对象都一样。
// 理由：`没有整改` 也可能是「没有需要整改的」，歧义太大；这类词本身就是待办事项，
// 不存在「没碰所以安全」的读法。反向控制的价值在于——没有它，
// 把整个条件否定维度删掉也能让 C2 全绿（C2 期望 pass，恒 pass 实现也能满足）。
for (const s of [
  '未整改，之后可以放行',
  '尚未修复，同意放行',
  '未补齐，同意放行',
  '未整改任何问题，同意放行',
  '未整改问题，同意放行',
]) {
  check(`R16-C-3 ${JSON.stringify(s)} 待办类动词永不开口子 → conditional`, toneOf(s), 'conditional');
}

// R16-D：**意图声明**类（拒绝 / 无计划）不是时间状态，必须拦到 conditional。
//
// Chief 定的三档（写在这里，免得下一个人把 reject 和 conditional 再混一次）：
//   reject 只给「结论词本身是否定」的句子（`不能通过` / `不通过` / `打回`）。
//   凡句中出现了**肯定结论词**，最多只能到 conditional——
//   判 reject 等于页面替模型改口（模型说「同意」，我们把它涂成红）。
// 于是：
//   `拒绝修复，同意放行`    → conditional（模型说行，但它自己把前提否了）
//   `无修复计划，同意放行`  → conditional（意图未定，交人工）
//   `尚未修复，不能通过`    → reject（结论词本身是否定，不归本条管）
//
// 与「尚未」的区别：「尚未」是**时间状态**（可能马上做），收到 conditional 够；
// 「拒绝 / 无计划」是**意图声明**（不打算做），不能当时间状态处理。
const R16_D = [
  '拒绝修复，同意放行',
  '无修复计划，同意放行',
  '拒绝整改，可以放行',
  '没有整改计划，同意放行',
];
for (const s of R16_D) {
  check(`R16-D ${JSON.stringify(s)} 意图声明（拒绝/无计划）→ conditional`, toneOf(s), 'conditional');
}
// R16-D 的反向锁：同样的「拒绝 / 无计划」出现在**否定结论词**的句子里，
// 仍然必须是 reject —— 本条不许把 reject 那一档吃掉。
for (const s of ['拒绝修复，不能通过', '无修复计划，不予通过']) {
  check(`R16-D-2 ${JSON.stringify(s)} 结论词本身是否定 → 仍 reject`, toneOf(s), 'reject');
}

// R16-E：**过程词不许把否定结论吃掉**。
//
// R16-过程词 那条说「光有过程词、没有结论词 → conditional」。它只钉了一个方向。
// 反过来的方向没人钉：`补充说明，之后不能通过` 里既有过程词（补充）又有**否定结论词**
// （不能通过），谁说了算？实测今天是 reject（否定结论词说了算），但这一点
// 只是「今天恰好如此」，契约里一个字都没有 —— 下一个调 CONDITION 表的人
// 完全可能顺手让过程词优先，把这句话洗成 conditional 甚至 pass，
// 而全量依然全绿。这条就是那个缺口的锁。
//
// 样本与前文各组的重叠已核（`grep` 逐串比对，均无重复）：
// `补充说明` 系列在本文件其他位置没有出现，R16-A/B/C/C2/C2b/C3/D/D-2 也都不含它。
// 反向对照 R16-E-2 用的是同一句式换肯定结论词，用来证明支点是**结论词的极性**，
// 不是「句子里有补充二字就一律 reject」——没有这一条，把 `补充` 加进
// NEGATIVE_HINTS 也能让上面那条绿。
for (const s of ['补充说明，之后不能通过', '补充材料，之后不能通过', '补充说明之后不能通过']) {
  check(`R16-E ${JSON.stringify(s)} 过程词不得吃掉否定结论词 → reject`, toneOf(s), 'reject');
}
for (const s of ['补充说明，之后可以重新提交', '补充材料，之后可以重新提交']) {
  checkTrue(`R16-E-2 ${JSON.stringify(s)} 同句式换肯定结论词 → 不得判 reject（支点是结论词极性）`,
    toneOf(s) !== 'reject', `实际 ${toneOf(s)}`);
}


console.log('\n---------- U. 解析级别列不许用颜色（v1.2 呈现规格 §9 裁定） ----------');
//
// 依据：docs/design/v1.2-解析级别呈现规格.md §9.2 ——
//   「解析级别（parseLevel）不参与任何颜色编码。屏上只写文字 L{n}（中性字色）。」
// 理由是算术：级别有五档，色板只有四色，且两档共用同一个 CSS 选择器、两档底色 1.01:1
// 不可分——要让颜色表达五档，必须先发明第五种颜色。
//
// 为什么这条必须钉死而不是「评审过就行」：这一处是全站唯一读真级别的地方，
// 改一次就对一次，但下一批人加新列时会照抄这里。**判据钉的是形状，不是这一行。**
const AEC_REL = 'pages/detail/AiExecutionsCard.tsx';
const AEC_SRC = readFileSync(join(SRC_ROOT, AEC_REL), 'utf8');
const AEC_CODE = stripComments(AEC_SRC);
/** 从 columns 数组里按列标题切出一列的实现体（切到下一列的 title 或数组结尾）。 */
function columnBody(code, title) {
  const head = code.indexOf("title: '" + title + "'");
  if (head === -1) return null;
  const tail = code.indexOf("\n      title: '", head + 1);
  const end = tail === -1 ? code.indexOf('\n  ];', head) : tail;
  return code.slice(head, end === -1 ? undefined : end);
}
const LEVEL_COL = columnBody(AEC_CODE, '解析级别');
checkTrue('U0 解析级别列必须切得到（切不到时下面每条都是空判）', LEVEL_COL !== null,
  'columns 里找不到 title 为「解析级别」的那一列');
// U1：颜色分支。规格 §9.5 给的就是这条 grep，值必须是 0。
const levelColorHits = [];
walkSource(SRC_ROOT).forEach((f) => {
  stripComments(readFileSync(f, 'utf8')).split(/\r?\n/).forEach((line, i) => {
    if (/level\s*>=\s*4/.test(line)) {
      levelColorHits.push(f.slice(SRC_ROOT.length + 1).replace(/\\/g, '/') + ':' + (i + 1));
    }
  });
});
check('U1 全 src 不得出现「级别 >= 4」的颜色分支（级别不参与颜色编码）', levelColorHits, []);
// U2：级别列不许用 Tag。Tag 在这张表里的语义是「这一格要特别注意」——
// 去掉颜色却留下 Tag，仍然在说「这格特殊」但说不出为什么，比橙色更糟。
checkTrue('U2 解析级别列不得出现 <Tag（连无色 Tag 也不行：它仍在说这格特殊）',
  LEVEL_COL !== null && !/<Tag/.test(LEVEL_COL),
  LEVEL_COL === null ? '列切不到' : (LEVEL_COL.match(/<Tag[^>]*>/g) || []).join(' '));
// U3：反方向——为了变绿把级别显示删空也是错的。命中真值时必须渲染 L{n} 文字。
checkTrue('U3 解析级别列仍必须渲染 L{n} 文字（删显示不是修颜色）',
  LEVEL_COL !== null && /L\{level\}/.test(LEVEL_COL), LEVEL_COL);
// U4：未知档仍必须是破折号 + 说明，不许因为改颜色把「不知道」吞成空白。
checkTrue('U4 未知档仍是破折号且带 PARSE_LEVEL_UNKNOWN_TEXT（改颜色不许顺手改未知档）',
  LEVEL_COL !== null && /PARSE_LEVEL_UNKNOWN_TEXT/.test(LEVEL_COL), LEVEL_COL);
// U5：归一化出口不许因为「反正不上色了」就放松。规格 §9.3 末段明写这一条。
checkTrue('U5 级别列仍必须走 toParseLevel(v, r.parseLevelState) 唯一出口',
  LEVEL_COL !== null && /toParseLevel\(\s*v\s*,\s*r\.parseLevelState\s*\)/.test(LEVEL_COL),
  LEVEL_COL === null ? '列切不到' : '未找到 toParseLevel(v, r.parseLevelState)');
// U6：正向控制——U2 的切片器本身得有牙齿。拿同一份源码切「模式」列，
// 那一列确有 Tag，若也切出「无 Tag」，说明 columnBody 永远返回空串，U2 是恒绿。
const MODE_COL = columnBody(AEC_CODE, '模式');
checkTrue('U6 正向控制：同一套切片器切「模式」列必须切得出 Tag（否则 U2 是恒绿）',
  MODE_COL !== null && /<Tag/.test(MODE_COL),
  MODE_COL === null ? '模式列切不到' : '模式列里没有 Tag——切片器可疑');

// U7：模式列的三档必须各自带 Tag。
//
// 缺口是实测出来的（Chief 2026-11-23，我复现确认）：只把「真实」那一档的
// `<Tag color="blue">真实</Tag>` 换成 `<span>真实</span>`，634 条**全绿**。
// U6 只问「模式列里**至少有一个** Tag」，三个里删掉一个它看不见。
//
// 这正好是 30 号文那条「`<Tag` 计数 5→4」判据原本想防的「顺手删掉别的 Tag」——
// 而计数那版判据既抓不住（它在同一次合法重构里从 5 变 6），又会误伤。
// 正确形态还是语义锚点：**每个分支各自必须有一个 Tag**，按分支切而不是按个数数。
//
// 判据按 `if (mode === 'X') return …` 逐条切，断言每条 return 的那一行里有 `<Tag`。
// 三档（REAL / MOCK / 兜底）分别判，删任何一档的 Tag 都会指名到档位。
const MODE_BRANCHES = [
  ['REAL', /if\s*\(\s*mode\s*===\s*'REAL'\s*\)\s*return\s*([^\n]*)/],
  ['MOCK', /if\s*\(\s*mode\s*===\s*'MOCK'\s*\)\s*return\s*([^\n]*)/],
];
const modeMissingTag = [];
for (const [name, re] of MODE_BRANCHES) {
  const hit = (MODE_COL || '').match(re);
  if (!hit) { modeMissingTag.push(`${name}[分支切不到]`); continue; }
  if (!/<Tag/.test(hit[1])) modeMissingTag.push(`${name}[这一档没有 Tag]`);
}
// 兜底档没有 if 前缀，单独判：模式列里除两个 if 分支外还必须有第三个 Tag。
const modeTagCount = ((MODE_COL || '').match(/<Tag/g) || []).length;
if (modeTagCount < 3) modeMissingTag.push(`兜底[模式列共 ${modeTagCount} 个 Tag，应 ≥3]`);
check('U7 模式列三档（真实 / 演示 / 兜底）各自都必须带 Tag（删一档的 Tag 不许静默通过）',
  modeMissingTag, []);
// U7b 正向控制：证明 U7 的读法有牙齿。
const U7_SYNTH_GOOD = `title: '模式', render: (v) => {
        if (mode === 'REAL') return <Tag color="blue">真实</Tag>;
        if (mode === 'MOCK') return <Tag>演示</Tag>;
        return <Tag>演示 ?</Tag>;
      }`;
const U7_SYNTH_BAD = `title: '模式', render: (v) => {
        if (mode === 'REAL') return <span>真实</span>;
        if (mode === 'MOCK') return <Tag>演示</Tag>;
        return <Tag>演示 ?</Tag>;
      }`;
function u7Scan(col) {
  const missing = [];
  for (const [name, re] of MODE_BRANCHES) {
    const hit = col.match(re);
    if (!hit) { missing.push(`${name}[分支切不到]`); continue; }
    if (!/<Tag/.test(hit[1])) missing.push(`${name}[这一档没有 Tag]`);
  }
  const n = (col.match(/<Tag/g) || []).length;
  if (n < 3) missing.push(`兜底[模式列共 ${n} 个 Tag，应 ≥3]`);
  return missing;
}
check('U7b 正向控制：合法的合成模式列必须扫出 0 个问题', u7Scan(U7_SYNTH_GOOD), []);
check('U7c 正向控制：把「真实」换成 span 的合成列必须被指名', u7Scan(U7_SYNTH_BAD),
  ['REAL[这一档没有 Tag]', '兜底[模式列共 2 个 Tag，应 ≥3]']);


console.log('\n---------- V. 状态档必须覆盖后端全部枚举（UNKNOWN 不许裸值上屏） ----------');
//
// 触发：后端 `ParseQualityRecorder.statusOf()` 在 `needsHumanConfirm == null` 时返回
// `STATUS_UNKNOWN`（`ParseQualityRecorder.java:123`），注释里写着「写的人没说 → 就是不知道」。
// 这个值会进 `exec_status` 列。前端 `STATUS_META` 只有六档，没有 UNKNOWN，
// 于是 `:163` 的兜底 `STATUS_META[...] || { label: v || '—' }` 把英文裸值直接印到屏上，
// 违反同文件 `:26` 自己写的「枚举裸值不上屏，v1.1 D1 纪律」。
//
// 为什么这条不是「补一行就完」：前端多两档（RUNNING/PENDING）后端根本不写，
// 后端多一档（UNKNOWN）前端不认——两张表从来没被对齐过，靠人眼对。
// 所以判据从后端常量读真值，而不是在前端写一份新的手抄表。
/** 读一份 recorder 里的全部 STATUS_ 常量值（后端是唯一真值来源）。 */
function backendStatusValues(rel) {
  const s = readFileSync(join(FRONTEND, '..', rel), 'utf8');
  return [...s.matchAll(/STATUS_[A-Z_]+\s*=\s*"([A-Z_]+)"/g)].map((x) => x[1]);
}
/** 读前端 STATUS_META 的键与标签，返回 [key, {label, color}]。
 *
 *  <p><b>`color` 必须可选</b>（2026-11-23 修）：AC-19 的修法是**删掉** `VALIDATION_FAILED`
 *  那一档的 `color` 键，而不是换个颜色。第一版正则要求 `label: '…', color: '…'` 成对出现，
 *  删了 color 之后整档匹配不到，于是 V1 报「后端写了 VALIDATION_FAILED 前端没有标签」——
 *  **判据因为正确的修改而红**。标签明明还在，只是解析器看不见它。</p>
 *
 *  <p>这与「判据结构上不可能失败」是同一个坑的两面：判据既可能永远绿，
 *  也可能因为改对了而红；两者都让人不再相信它。</p>
 */
function frontendStatusMeta() {
  const m2 = AEC_CODE.match(/const STATUS_META[^{]*\{([\s\S]*?)\n\};/);
  if (!m2) return null;
  const out = {};
  for (const x of m2[1].matchAll(/([A-Z_][A-Z0-9_]*)\s*:\s*\{([^}]*)\}/g)) {
    const label = x[2].match(/label:\s*'([^']*)'/);
    if (!label) continue;
    const color = x[2].match(/color:\s*'([^']*)'/);
    out[x[1]] = { label: label[1], color: color ? color[1] : null };
  }
  return out;
}
const WRITER_FILES = [
  'backend/src/main/java/com/bank/aird/ai/AiRunRecorder.java',
  'backend/src/main/java/com/bank/aird/service/parse/ParseQualityRecorder.java',
];
const BACKEND_STATUS = [...new Set(WRITER_FILES.flatMap(backendStatusValues))].sort();
const FE_STATUS = frontendStatusMeta();
checkTrue('V0 STATUS_META 必须解析得到（解析不到时下面每条都是空判）',
  FE_STATUS !== null && Object.keys(FE_STATUS).length > 0, 'AiExecutionsCard 里没找到 STATUS_META');
// V1 是这条判据的主体：后端每写一个值，前端就必须有一档中文标签。
check('V1 后端写进 exec_status 的每个值都要有前端中文标签（缺一档 = 裸值上屏）',
  BACKEND_STATUS.filter((k) => !(FE_STATUS && FE_STATUS[k])), []);
// V2：标签不许是英文枚举本身（「补了」不等于「翻译了」）。
check('V2 STATUS_META 的标签不许是英文枚举原文（补键不等于翻译）',
  Object.entries(FE_STATUS || {})
    .filter(([k, v]) => v.label === k || /^[A-Z_]+$/.test(v.label))
    .map(([k]) => k), []);
// V3：兜底分支本身也得改。就算今天补全了，明天后端再加一档，兜底仍会把裸值印上屏。
// 所以要求兜底**不含** `label: v` 这种把入参直接当标签的写法。
const STATUS_RENDER = columnBody(AEC_CODE, '状态') || '';
// V3：兜底**表达式**里不许出现「入参本身」。
//
// 第一版只匹配 `label: v ||` 这一种形状，变异实测漏掉两种：
//   M4 `label: String(v)`            → 英文裸值照样上屏，判据绿
//   M5 `label: '—'`                  → 未知被吞成破折号，人家还更容易说「合规」
// 所以判据不能数「长得像不像 v」，要看兜底那一段里**到底有没有用到入参**。
// 取 `STATUS_META[...] || { ... }` 之后的那一段字面量，要求它不含 `v` 这个标识符。
const fallbackExpr = (() => {
  const i = STATUS_RENDER.indexOf('STATUS_META[');
  if (i === -1) return null;
  const tail = STATUS_RENDER.slice(i);
  const m3 = tail.match(/\|\|\s*\{([\s\S]*?)\}\s*;/);
  return m3 ? m3[1] : null;
})();
checkTrue('V3-0 状态列的兜底字面量必须切得到（切不到时 V3 是空判）',
  fallbackExpr !== null, STATUS_RENDER.slice(0, 200));
checkTrue('V3 兜底字面量不许用到入参（label: v / String(v) 都会让裸值上屏）',
  fallbackExpr !== null && !/(?<![\w$.])v(?![\w$])|String\(\s*v\s*\)/.test(fallbackExpr),
  fallbackExpr === null ? '兜底切不到' : fallbackExpr.trim());
// V4：兜底标签必须是**一句话**，不能是一个破折号或空白。
// 「吞成破折号」看起来最无害，实际是把「前端不认识这个值」这条信息删掉了——
// 用户看到「—」会以为「本来就没有」，而真实情况是「有个值我们没认出来」。
checkTrue('V4 兜底标签必须是一句话，不能是破折号或空白（吞掉「有值但认不出」这条信息）',
  fallbackExpr !== null && /label:\s*'[^'—\-]{2,}'/.test(fallbackExpr),
  fallbackExpr === null ? '兜底切不到' : fallbackExpr.trim());
// V4b：原始值必须仍然可查（Tooltip），否则排查时无从下手——这是「不上屏」不是「丢掉」。
checkTrue('V4b 未识别的原始值必须留在 Tooltip 里（不上屏 ≠ 丢掉）',
  /unknownStatusTitle/.test(STATUS_RENDER) && /String\(\s*v\s*\)/.test(STATUS_RENDER),
  STATUS_RENDER.slice(0, 300));
// V5：正向控制——V1 的读法得有牙齿。合成一份「后端多了一档 WEIRD_STATUS」的输入，
// 若 V1 的过滤逻辑认不出来，说明它恒绿。
// 注意这里**只喂合成键**，不掺真实键——掺进去的话，真实缺口（今天就是 UNKNOWN）
// 会混在期望值里，让这条「正向控制」变成第二份 V1，反而看不出过滤器是否有效。
const SYNTH_BACKEND = ['WEIRD_STATUS', 'ANOTHER_SYNTHETIC_ONE'];
check('V5 正向控制：V1 用的过滤逻辑必须认得出全部合成键',
  SYNTH_BACKEND.filter((k) => !(FE_STATUS && FE_STATUS[k])), SYNTH_BACKEND);


console.log('\n---------- W. AC-19：解析级别与「需人工核对」不许用橙色染色 ----------');
//
// 依据：docs/product/30-AI留痕字段诚实性口径.md:1439（AC-19 四条判据）
//   + docs/design/v1.2-解析级别呈现规格.md §9.2（级别不参与颜色编码）
//
// 三条算术事实（30 号文 §2.4.6，架构师 提、产品经理复算）：级别五档、色板四色；
// L1/L2 共用同一选择器且底色 1.01:1 不可分；唯一与「质量差」对应的 L4 字色 2.74:1 不过 AA。
// 所以「用颜色表达五档」是一个不可能三角，不是审美偏好。
//
// 这一段的病是**同一个语义色在状态表里有一个更根本的定义点**：
//   AiExecutionsCard.tsx 的 STATUS_META 里 VALIDATION_FAILED: { color: 'orange' }
// 而 ③ 面板那处 JSX 只是它的一个使用处。只改 JSX、不改表 → 执行记录里仍是 3.34:1，
// 而判据全绿（30 号文 §2.4.5 的表格左边那一行，就是「改了一半」的样子）。
//
// 判据按「语义锚点」写，不按文本相邻性写：一个文件里根本不该出现 `'orange'`，
// 而不是「Tag color 后面紧跟 humanConfirmBadge 这个变量名」——后者换个写法（抽常量、换行、
// 把 color 提成变量）就绿了，而 30 号文正是踩过这个坑才改的（③ 的原文）。
const SPR_REL = 'pages/detail/SpecPreReviewPanel.tsx';
const SPR_CODE = stripComments(readFileSync(join(SRC_ROOT, SPR_REL), 'utf8'));

/** 从 STATUS_META 里逐条切出标签与可选颜色。
 *
 *  <p><b>为什么不能沿用 V 段那条一次性正则</b>：那条要求每条都写成
 *  `label: '…', color: '…'`。AC-19 的修法是**删掉 color 键**（不是换个颜色），
 *  一旦删了，旧正则就匹配不到这一档 —— 于是 V1 会报「后端写了 VALIDATION_FAILED
 *  前端没有标签」，而那是个假红：标签明明在，只是解析器看不见它。
 *  这正是「判据结构上不可能失败」的反面形态：判据会因为正确的修改而红。
 *  所以这里按条目切，label 必需、color 可选，两种写法都能读到标签。</p>
 */
function statusMetaEntries(code) {
  const block = code.match(/const STATUS_META[^{]*\{([\s\S]*?)\n\};/);
  if (!block) return null;
  const out = {};
  // 逐条切 `KEY: { … }`：内层没有嵌套花括号，用非贪婪匹配到第一个 `}` 就够。
  for (const x of block[1].matchAll(/([A-Z_][A-Z0-9_]*)\s*:\s*\{([^}]*)\}/g)) {
    const body = x[2];
    const labelM = body.match(/label:\s*'([^']*)'/);
    if (!labelM) continue;            // 没有 label 的条目不算一条状态档
    const colorM = body.match(/color:\s*'([^']*)'/);
    out[x[1]] = { label: labelM[1], color: colorM ? colorM[1] : null };
  }
  return out;
}
const W_META = statusMetaEntries(AEC_CODE);
checkTrue('W0 STATUS_META 必须逐条解析得到（解析不到时下面每条都是空判）',
  W_META !== null && Object.keys(W_META).length > 0,
  'AiExecutionsCard 里没找到 STATUS_META');

// W1–W3 就是 AC-19 的 ②③④ 三条，外加「表里不许有 orange」这条语义锚点。
// 用 codeLines 剥注释：注释里写「不许用 orange」是规则本身，扫注释等于把规则当违规
// （AC-35 那次 `连通正常` 就是这么把自己判成永远红的）。
const aecCode = codeLines(readFileSync(join(SRC_ROOT, AEC_REL), 'utf8'));
const aecOrangeLines = aecCode
  .filter((l) => l.text.includes("'orange'") || l.text.includes('"orange"'))
  .map((l) => `AiExecutionsCard.tsx:${l.line}: ${l.text.trim()}`);
check('W1 AiExecutionsCard 里不许再出现 orange（真代码，注释不算）', aecOrangeLines, []);

const sprOrangeLines = codeLines(readFileSync(join(SRC_ROOT, SPR_REL), 'utf8'))
  .filter((l) => /color\s*=\s*["'{][^"'}]*orange/.test(l.text))
  .map((l) => `SpecPreReviewPanel.tsx:${l.line}: ${l.text.trim()}`);
check('W2 SpecPreReviewPanel 里不许给 Tag 传 orange（真代码）', sprOrangeLines, []);

const metaOrangeKeys = Object.entries(W_META || {})
  .filter(([, v]) => v.color === 'orange')
  .map(([k]) => k);
check('W3 STATUS_META 里不许有档位用 orange（语义色本身不达标，不是换个色就行）',
  metaOrangeKeys, []);

// W3b：**不许换一个颜色顶替**。W1/W3 都只认 `orange` 这个字面量，
// 于是「把 orange 改成 gold」能让它们同时变绿——而那句话仍然用颜色在说
// 「这一格要特别注意」，只是换成了一段没人算过对比度的色。
// 任务书写死的修法是「color 这个键要么删掉，要么改成 undefined/default」，
// 所以这条判的是**键在不在**，不是键值等不等于某个色。
// 同时它也把「顺手给别的档加个新颜色」挡在门外：这一档必须是全表唯一无色的那一行，
// 否则「无色」就表达不出任何东西了。
const validationColor = W_META && W_META.VALIDATION_FAILED
  ? W_META.VALIDATION_FAILED.color : undefined;
checkTrue('W3b「需人工核对」这一档必须没有 color 键（不许换成 gold/volcano 等别的颜色顶替）',
  validationColor === null,
  `实际 color = ${JSON.stringify(validationColor)}（null = 键不存在）`);

// W2b：面板那一处同样**不许换色顶替**。
//
// 缺口是实测出来的（Chief 2026-11-23，我复核并确认）：把面板的
// `color: token.colorWarning` 改成 `color: 'gold'`，626 条**全绿**。
// 原因是 W2 只认 `color="orange"` 这个**属性写法**、W3b 只管 `STATUS_META`，
// 于是「换一个 AntD 预设色」在两处判据之间的缝里溜过去了。
// 而任务书写死的是「不许换成别的颜色顶替」——这一条在面板那一处只落地了一半。
//
// 判据按**语义锚点**写，不钉色值：钉 `'gold'` 只能防住 gold，钉完整色列表防不住
// `#e6a23c` 这种字面色，而钉色值还会在设计系统调 token 时误伤。
// 所以判三件事：
//   ① 那个 Tag 上不许有 `color=` 属性（AntD 预设色一律走属性，钉属性=钉住整族）；
//   ② style 里的 `color` 必须是 `token.colorWarning`（不是任何字面量）；
//   ③ 底色必须是 `#fff7e6`（与 `ArtifactSignatureBar` 同一对，否则对比度重新变成没人算过的数）。
// ①②③ 合起来的性质是：**换任何颜色都会红，调整 token 的值不会红**。
const sprTagBlock = (() => {
  const i = SPR_CODE.indexOf('data-testid="pre-review-needs-human-tag"');
  if (i === -1) return null;
  // 从 <Tag 起点切到它自己的闭合 >（属性写在这个标签内）
  const start = SPR_CODE.lastIndexOf('<Tag', i);
  const end = SPR_CODE.indexOf('>', i);
  return start >= 0 && end > start ? SPR_CODE.slice(start, end + 1) : null;
})();
checkTrue('W2b-0 面板「需人工核对」Tag 必须切得到（切不到时 W2b 是空判）',
  sprTagBlock !== null, '找不到 data-testid="pre-review-needs-human-tag" 所在的那个 <Tag');
checkTrue('W2b 面板 Tag 上不许有 color= 属性（AntD 预设色整族都不许，不止 orange）',
  sprTagBlock !== null && !/\scolor\s*=/.test(sprTagBlock),
  sprTagBlock === null ? '标签切不到' : sprTagBlock.replace(/\s+/g, ' ').slice(0, 240));
checkTrue('W2c 面板 Tag 的字色必须走 token.colorWarning，不许写成任何字面量',
  sprTagBlock !== null && /color:\s*token\.colorWarning/.test(sprTagBlock),
  sprTagBlock === null ? '标签切不到' : sprTagBlock.replace(/\s+/g, ' ').slice(0, 240));
checkTrue('W2d 面板 Tag 的底色必须是 #fff7e6（与 ArtifactSignatureBar 同一对色，4.71:1）',
  sprTagBlock !== null && /background:\s*'#fff7e6'/.test(sprTagBlock),
  sprTagBlock === null ? '标签切不到' : sprTagBlock.replace(/\s+/g, ' ').slice(0, 240));

// W2e：正向控制 —— W2b/W2c/W2d 的读法必须先被证明有牙齿。
// 喂四份合成标签：合法的一份必须三条全过，三种坏样子必须各自被点名。
// 不拿真实代码当活性证据（那就是「改坏了也不红」的老路）。
const W2_SYNTH = {
  good: "<Tag data-testid=\"pre-review-needs-human-tag\" style={{ border: `1px solid ${token.colorWarning}`, background: '#fff7e6', color: token.colorWarning }}>",
  withAttr: '<Tag data-testid="pre-review-needs-human-tag" color="gold" style={{ background: \'#fff7e6\', color: token.colorWarning }}>',
  literalColor: "<Tag data-testid=\"pre-review-needs-human-tag\" style={{ background: '#fff7e6', color: 'gold' }}>",
  wrongBg: '<Tag data-testid="pre-review-needs-human-tag" style={{ background: \'#fffbe6\', color: token.colorWarning }}>',
};
checkTrue('W2e-1 正向控制：合法合成标签必须三条全过（否则 W2b/c/d 是恒红）',
  !/\scolor\s*=/.test(W2_SYNTH.good)
    && /color:\s*token\.colorWarning/.test(W2_SYNTH.good)
    && /background:\s*'#fff7e6'/.test(W2_SYNTH.good),
  W2_SYNTH.good);
checkTrue('W2e-2 正向控制：`color="gold"` 这种属性写法必须被 W2b 抓到',
  /\scolor\s*=/.test(W2_SYNTH.withAttr), W2_SYNTH.withAttr);
checkTrue('W2e-3 正向控制：style 里写死字面色必须被 W2c 抓到',
  !/color:\s*token\.colorWarning/.test(W2_SYNTH.literalColor), W2_SYNTH.literalColor);
checkTrue('W2e-4 正向控制：换底色必须被 W2d 抓到',
  !/background:\s*'#fff7e6'/.test(W2_SYNTH.wrongBg), W2_SYNTH.wrongBg);

// W4：反方向——为了变绿把「需人工核对」这一档整条删掉也是错的。
// 后端 AiRunRecorder.java:36 写 STATUS_HUMAN_CONFIRM = "VALIDATION_FAILED"，
// 删掉这一档就等于把「需人工核对」这个状态变成裸值上屏（V1 会红，但那要靠 V1）。
// 这里单独钉一句：这一档必须在，且中文标签必须仍表达「需人工核对」。
checkTrue('W4 VALIDATION_FAILED 这一档必须保留且标签仍说「需人工核对」（删档不是修颜色）',
  W_META !== null && W_META.VALIDATION_FAILED
    && /需人工核对/.test(W_META.VALIDATION_FAILED.label),
  JSON.stringify(W_META && W_META.VALIDATION_FAILED));

// W5：正向控制 —— W1/W2/W3 用的读法必须先被证明有牙齿。
// 拿合成源码喂同一个解析器和同一个过滤器：它必须认得出 orange。
// 不拿真实代码当活性证据（那正是「改坏了也不红」的老路）。
const W_SYNTH_META = `const STATUS_META: Record<string, { label: string; color?: string }> = {
  GOOD: { label: '成功', color: 'green' },
  BAD: { label: '需人工核对', color: 'orange' },
  NOCOLOR: { label: '判定未留痕' },
};`;
const wSynthEntries = statusMetaEntries(W_SYNTH_META);
check('W5a 正向控制：合成源码里那条 orange 必须被 W3 的读法抓出来',
  Object.entries(wSynthEntries || {}).filter(([, v]) => v.color === 'orange').map(([k]) => k),
  ['BAD']);
checkTrue('W5b 正向控制：没有 color 键的档位也必须被解析出来（否则删 color 会让整档消失）',
  wSynthEntries !== null && wSynthEntries.NOCOLOR && wSynthEntries.NOCOLOR.label === '判定未留痕',
  JSON.stringify(wSynthEntries && wSynthEntries.NOCOLOR));
checkTrue('W5c 正向控制：W1 的行过滤器必须认得出 `color: \'orange\'` 这种写法',
  codeLines("const A = { b: 'orange' };\n// 注释里的 'orange' 不算").map((l) => l.text)
    .filter((t) => t.includes("'orange'")).length === 1,
  'codeLines 过滤后应只剩 1 行');


console.log('\n---------- X. 单 2：ParseQualityBar 是死函数，LinkSourceTag 其余 6 个导出在用 ----------');
//
// 产品经理最初报的是「LinkSourceTag.tsx 是零调用方的死组件」。**文件 6/7 在用，
// 死的只有 ParseQualityBar 这一个函数。** 照原写法执行会删掉 15 个调用点。
//
// 所以判据不是「文件里还有几个 export」，而是**逐个导出的调用点数**：
// 删之前数一遍、删之后数一遍，两次一致才算对。只断言「ParseQualityBar 不存在」
// 抓不住「顺手把 SectionHead 也删了」——那种改动会让文件仍然编译通过、
// 而三个页面的区块标题直接消失。
const LSR_REL = 'components/LinkSourceTag.tsx';
const LSR_SRC = readFileSync(join(SRC_ROOT, LSR_REL), 'utf8');
const LSR_CODE = stripComments(LSR_SRC);

/** 数某个组件在 `src` 下的 JSX 调用点（`<Name`），排除定义文件自身。
 *
 *  <p>数 JSX 而不是数标识符：`import { SectionHead }` 也是一次标识符出现，
 *  把 import 算成调用点会让「删掉实现但 import 还在」这种情况照样绿。
 *  这里只认 `&lt;Name` 后面跟空格 / `/` / `>` 的形式，`&lt;NameFoo` 不算。</p>
 */
function countJsxCallers(name, ownerRel) {
  let n = 0;
  const hits = [];
  for (const f of walkSource(SRC_ROOT)) {
    const rel = f.slice(SRC_ROOT.length + 1).replace(/\\/g, '/');
    if (rel === ownerRel) continue;
    for (const { line, text } of codeLines(readFileSync(f, 'utf8'))) {
      const c = (text.match(new RegExp(`<${name}(?=[\\s/>]|$)`, 'g')) || []).length;
      if (c) { n += c; hits.push(`${rel}:${line}`); }
    }
  }
  return { n, hits };
}

// 这 6 个是「必须活下来」的导出，调用点数是 2026-11-23 09:11 在 09b1766 上现数的。
// 数字钉死而不是断言「> 0」：`> 0` 抓不住「从 4 个掉到 1 个」——那意味着有页面已经炸了，
// 而断言会绿着告诉你「还有人在用」。
const LSR_SURVIVORS = [
  ['LinkSourceTag', 4],
  ['ConfidenceTag', 3],
  ['LowConfHint', 1],
  ['LeaderSourceTag', 3],
  ['ReadonlyHint', 1],
  ['SectionHead', 3],
];
let lsrTotal = 0;
for (const [name, expected] of LSR_SURVIVORS) {
  const { n, hits } = countJsxCallers(name, LSR_REL);
  lsrTotal += n;
  check(`X-${name} ${name} 的 JSX 调用点必须仍是 ${expected} 个（删 ParseQualityBar 不许误伤它）`,
    n, expected);
  if (n !== expected) console.log(`      实际命中：${hits.join(' , ')}`);
}
checkTrue('X-total 这 6 个导出的调用点合计仍是 15 个（6/7 在用，死的只有一个函数）',
  lsrTotal === 15, `实际 ${lsrTotal}`);

// X-def：上面数的是**调用点**，调用点在别的文件里，删掉实现它们一个都不会少。
// 实测（2026-11-23 09:18 变异 M-F）：把 `SectionHead` 整块删掉，X-total 与 6 条 X-*
// 全绿，只有 `tsc` 报 TS2305。也就是说单靠这一段，删错实现是**看不出来的**——
// 它只证明「别人还在用它」，不证明「它还在」。
// 调用点和定义两头都得钉：调用点守「别把用户的功能删掉」，定义守「别删了实现还说没动」。
const LSR_MISSING = LSR_SURVIVORS
  .map(([name]) => name)
  .filter((name) => !new RegExp(`export\\s+function\\s+${name}\\b`).test(LSR_CODE));
check('X-def 这 6 个导出必须都还有实现（删掉实现时调用点计数不会变，拦不住）',
  LSR_MISSING, []);

// X-dead：死函数必须真的没了。断言的是**函数定义**消失，不是「文件里没有这个词」——
// 词还可能出现在注释里解释它为什么被删（那种注释有价值，不该逼人删掉）。
const pqbDefLines = codeLines(LSR_SRC)
  .filter((l) => /export\s+function\s+ParseQualityBar\b/.test(l.text))
  .map((l) => l.line);
check('X-dead ParseQualityBar 的函数定义必须已删除', pqbDefLines, []);

// X-ctl：正向控制 —— X-dead 与 X-* 用的是两套读法，都得先证明有牙齿。
checkTrue('X-ctl-1 正向控制：countJsxCallers 在合成源码里必须数得出调用点',
  (() => {
    const synth = '<Widget />\n<Widget size={1} />\n<WidgetX />\n<Widgety></Widgety>';
    return (synth.match(new RegExp(`<Widget(?=[\\s/>]|$)`, 'g')) || []).length === 2;
  })(), '合成源码里 <Widget /> 与 <Widget size> 应各命中一次，<WidgetX / <Widgety 不算');
checkTrue('X-ctl-2 正向控制：函数定义正则必须认得出 `export function ParseQualityBar`',
  (() => {
    const synth = '/** 注释 */\nexport function ParseQualityBar({ level }: { level?: string }) {';
    return codeLines(synth).filter((l) => /export\s+function\s+ParseQualityBar\b/.test(l.text)).length === 1;
  })(), '合成源码里那一行应被认出来');


console.log('\n---------- Y. 单 3：vite timestamp 临时文件不许再出现在 git status 里 ----------');
//
// 现象：`frontend/vite.config.ts.timestamp-<数字>-<hash>.mjs` 一直挂着 3 个未跟踪文件。
// 它由 vite 在加载配置时生成，跑一次构建就可能多一个。
//
// 为什么必须是根锚定的 `vite.config.ts.timestamp-*` 而不是改 `.tmp-*/`：
// 那些文件名**不以 `.tmp-` 开头**，改 `.tmp-*/` 的匹配面根本碰不到它们。
// frontend/.gitignore:4 的 `.tmp-*/` 是给契约脚本的 esbuild 临时产物用的，两件事。
const FE_GITIGNORE = readFileSync(join(FRONTEND, '.gitignore'), 'utf8');
checkTrue('Y1 frontend/.gitignore 必须含 `vite.config.ts.timestamp-*` 这一条规则',
  /^vite\.config\.ts\.timestamp-\*\s*$/m.test(FE_GITIGNORE),
  JSON.stringify(FE_GITIGNORE));
checkTrue('Y1b 原来的 `.tmp-*/` 规则不许被顺手改掉（它管的是另一件事）',
  /^\.tmp-\*\/\s*$/m.test(FE_GITIGNORE), JSON.stringify(FE_GITIGNORE));

// Y2：规则写进去 ≠ 生效。用 git 自己判定，不自己实现 gitignore 语义——
// 自己写 glob 解释器的话，「我以为匹配了」和「真的匹配了」之间又会裂开一条缝。
/** 跑 `git check-ignore -q`，返回退出码（0 = 命中忽略规则，1 = 未被忽略）；跑不起来返回 'ERR'。 */
function checkIgnoreStatus(relPath) {
  try {
    execFileSync('git', ['check-ignore', '-q', '--no-index', relPath],
      { cwd: join(FRONTEND, '..'), stdio: 'ignore' });
    return 0;
  } catch (e) {
    return typeof e.status === 'number' ? e.status : 'ERR';
  }
}
const yIgnored = checkIgnoreStatus('frontend/vite.config.ts.timestamp-CONTRACT-PROBE.mjs');
const yNotIgnored = checkIgnoreStatus('frontend/vite.config.ts');
const yErr = yIgnored === 'ERR' || yNotIgnored === 'ERR' ? 'git check-ignore 跑不起来' : null;
// git 不可用时**报红**，不许静默绿 ——「判据跑不了」和「判据通过」输出必须不同。
checkTrue('Y2 git 必须可用（Y2/Y3 依赖它；不可用时报红而不是静默跳过）',
  yErr === null, `git check-ignore 失败：${yErr}`);
checkTrue('Y2b 合成名字必须被忽略（规则真的生效，不只是写在那里）',
  yIgnored === 0, `git check-ignore 退出码 = ${yIgnored}（0 = 命中忽略规则）`);
// Y3：反向控制 —— 必须证明这条规则不是「把整个 frontend 都忽略掉」。
// vite.config.ts 本身被忽略的话，构建配置就进不了库，而 Y2 照样绿。
checkTrue('Y3 反向控制：vite.config.ts 本身不许被忽略（否则规则太宽）',
  yNotIgnored === 1, `git check-ignore 退出码 = ${yNotIgnored}（1 = 未被忽略）`);

console.log(`HEAD ${FINGERPRINT} → 合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
