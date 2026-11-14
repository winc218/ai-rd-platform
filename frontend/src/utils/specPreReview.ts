/**
 * ③ 需规评审「AI 预评审意见」的呈现真值（唯一来源）。
 *
 * <p><b>为什么单独抽一个 pure TS 文件</b>：产品把这条定成了硬判据——
 * `docs/product/v1.2-AI真实接入验收口径.md` §5.2 第 3 条 / §7 DoD 第 7 条：
 * 「该阶段页面必须同时呈现『AI 预评审意见』与『人工确认动作』两块，
 * 不允许把 AI 预评审渲染成『已评审通过』；人工未点确认前，阶段状态不得是已通过」。</p>
 *
 * <p>这些文案要是散在 JSX 里，改一处漏一处，就会出现「AI 结论那块说建议打回、
 * 旁边的标签却是评审通过」这种自相矛盾的界面。所以文案在这里定死，
 * 由 `scripts/spec-pre-review-contract.test.mjs` 的断言守着。</p>
 *
 * <p><b>字段纪律</b>：本文件<b>不推断</b> AI 模式。`aiMode` 只认后端回包
 * （`POST /api/v1/requirements/{id}/spec/pre-review` 的 `aiMode`），
 * 折算成徽标三态只做「未知时按演示呈现」这一个保守降级，与 `AiModeBadge` 同一口径。</p>
 */

/** 徽标三态（与 `components/AiModeBadge.tsx` 的 `AiBadgeMode` 保持一致，不新造枚举）。 */
export type PreReviewBadgeMode = 'REAL' | 'MIXED' | 'MOCK';

/**
 * 一律不允许出现在预评审渲染结果里的说法。
 *
 * <p>这些词把「AI 的建议」说成「已经发生的结论」，正是 §5.2 点名禁止的渲染方式。
 * 断言把它们逐条扫一遍——包括后端可能塞进 `summary` / `issues` 的原话之外的
 * <b>本文件负责的那部分文案</b>。</p>
 */
export const PRE_REVIEW_FORBIDDEN_PHRASES = [
  '已评审通过',
  '评审通过',
  '已通过',
  'AI 已拍板',
  'AI 决定',
  '自动通过',
];

/**
 * 「已人工复核」这个勾选在确认弹窗里的原文。
 *
 * <p>与后端 409 的口径一致：`needsHumanConfirm=true` 时确认接口要求
 * 请求体带 `humanReviewed: true`，校验在状态机之前，409 时状态不变。</p>
 */
export const HUMAN_REVIEWED_LABEL = '已人工复核';

/** 触发按钮文案：真实模型一次约 16 秒，必须让用户先知道代价再点。 */
export const PRE_REVIEW_TRIGGER_LABEL = '发起 AI 预评审（约 16 秒）';

/** 触发按钮的补充说明（鼠标悬浮）。 */
export const PRE_REVIEW_TRIGGER_HINT =
  '调用一次真实模型，约 16 秒出结果；只读，不改需规正文、不推进阶段状态。';

/** 演示态的说明（沿用 AiModeBadge 的口径，不自造「模拟」「测试数据」这类词）。 */
const DEMO_NOTE = '演示生成器 · 本意见为拟真数据，非真实模型生成';

/** 演示态签名的固定文案（与 `ArtifactSignatureBar.SIGNATURE_MOCK_TEXT` 一字不差）。 */
const SIGNATURE_MOCK_TEXT = '演示生成器 · 内容为拟真产出，非真实模型生成';

/** 空态文案：AI 没列问题也是一种结论，不能留白让人以为没渲染出来。 */
const EMPTY_ISSUES_TEXT = 'AI 未列出具体问题（不代表已通过，结论仍以人工确认为准）';

/**
 * 结论的展示文案。**全部是「建议」口径**，没有一个词说「已经」。
 *
 * <p><b>表必须覆盖 `PASS_DECISIONS ∪ REJECT_DECISIONS ∪ NEUTRAL_DECISIONS` 的全键</b>：
 * 曾经 `APPROVED` / `OK` / `REJECTED` / `DENY` / `BLOCK` 在判定数组里、却不在本表里，
 * 于是查表失败落进自由文本分支——英文裸值直接上屏、配色退成灰色。
 * 判定数组和文案表是同一件事的两半，分开放就会漂移。</p>
 *
 * <p><b>判定基准只有一份：SKILL 的 `PASS` / `CONDITIONAL_PASS` / `REJECT`</b>
 * （`docs/e2e-trial-20261109/skills/e2e_spec_review/SKILL.md:60`）。
 * 其余值是<b>兼容别名</b>：前端早期按「常见枚举」猜的，不在契约里，但历史回包和
 * Mock 可能仍会出现，所以保留映射、标注来源，不再作为基准。</p>
 */
const DECISION_LABEL: Record<string, string> = {
  // —— SKILL 契约三值（基准）——
  PASS: '建议通过（待人工拍板）',
  CONDITIONAL_PASS: '建议补充后复审——有条件通过（待人工拍板）',
  REJECT: '建议打回（待人工拍板）',
  // —— 兼容别名：通过类 ——
  APPROVE: '建议通过（待人工拍板）',
  APPROVED: '建议通过（待人工拍板）',
  OK: '建议通过（待人工拍板）',
  // —— 兼容别名：打回类 ——
  FAIL: '建议打回（待人工拍板）',
  REJECTED: '建议打回（待人工拍板）',
  DENY: '建议打回（待人工拍板）',
  BLOCK: '建议打回（待人工拍板）',
  // —— 兼容别名：中间态 ——
  REVIEW: '建议补充后复审（待人工拍板）',
};

/** 枚举里的「通过」类结论。 */
const PASS_DECISIONS = ['PASS', 'APPROVE', 'APPROVED', 'OK'];

/** 枚举里的「不通过」类结论。 */
const REJECT_DECISIONS = ['REJECT', 'FAIL', 'REJECTED', 'DENY', 'BLOCK'];

/**
 * 中间态结论：既不是通过也不是打回。
 *
 * <p>`CONDITIONAL_PASS` 来自 SKILL 契约（「有条件通过」），`REVIEW` 是历史兼容别名。
 * 它们必须走中性色：中间态被涂成打回红，等于把「还没评完」说成「没通过」——
 * 这是三态问题（`NOT_VERIFIED` 不许显示成 `FAIL`）在颜色层的同一个病。</p>
 */
const NEUTRAL_DECISIONS = ['CONDITIONAL_PASS', 'REVIEW'];

/** 未识别枚举值的降级文案：中文可读，**不含英文裸值**。 */
const DECISION_UNRECOGNIZED_LABEL = 'AI 给出了未识别的结论（请人工判断）';

/**
 * 自由文本结论里的**否定结论词**。
 *
 * <p><b>只放结论词，不放过程词</b>。这里曾经混进「重新评审 / 重新提交 / 复审 / 待补充 /
 * 补充后」五个过程词，它们说的是「流程还没走完」，不是「结论没通过」。旧判定又是
 * 「先查负向、命中即 reject」，于是「复审通过，可以进入开发」被「复审」两个字拖成
 * 红色打回色——文案显示通过、颜色显示打回，用户读文字对、看颜色错。
 * 颜色是页面自己加的判断，它替模型改口，比吞字更隐蔽。</p>
 */
const NEGATIVE_HINTS = [
  '不通过', '未通过', '不予通过', '不满足', '不合格', '不可作为', '无法作为',
  '退回', '打回', '驳回', '需修改',
];

/** 自由文本结论里的肯定结论词。 */
const POSITIVE_HINTS = ['通过', '满足', '合格', '同意', '可以放行', '可放行'];

/**
 * 逐一匹配词表里的词，**长词优先、区间不重叠**。
 *
 * <p>长词优先是为了让「不通过」先于「通过」被匹配到，这样「通过」就不会作为一个
 * 独立的肯定证据出现在「不通过」内部。旧实现是分别 findHits 两套词表再按起点比大小，
 * 重叠只能事后过滤，过滤条件又只挡「落在区间内部」——中文连写时肯定词起点正好等于
 * 否定词终点，挡不住。</p>
 *
 * @returns 按起点升序、互不重叠的命中区间
 */
function findVerdictHits(hints: string[], raw: string): { word: string; start: number; end: number }[] {
  const all: { word: string; start: number; end: number }[] = [];
  for (const h of hints) {
    for (let i = raw.indexOf(h); i >= 0; i = raw.indexOf(h, i + 1)) {
      all.push({ word: h, start: i, end: i + h.length });
    }
  }
  // 长词优先；同长取靠前的
  all.sort((a, b) => (b.word.length - a.word.length) || (a.start - b.start));
  const taken: { word: string; start: number; end: number }[] = [];
  for (const hit of all) {
    if (taken.some((t) => hit.start < t.end && t.start < hit.end)) continue;
    taken.push(hit);
  }
  return taken.sort((a, b) => a.start - b.start);
}

/** 否定字符：出现在否定结论词里，或单独出现时都表示否定。 */
const NEGATION_CHARS = ['不', '未', '无', '非', '没', '否'];

/** 词里**自带否定字符**的否定结论词，才会「吞掉」紧跟其后的肯定词。 */
function carriesNegation(word: string): boolean {
  return NEGATION_CHARS.some((c) => word.includes(c));
}

/** 否定标记的作用域上限（字符数）：超过就认为它管不到那么远。 */
const NEGATION_SCOPE = 6;

/** 小句分隔符：否定标记不跨小句作用。 */
const CLAUSE_BREAK = /[，。；！？,;!?、\n]/;

/**
 * 自由文本结论的倾向判定。
 *
 * // TODO(enum): 临时推断，enum 落地后删除。
 * //
 * // 为什么它是临时的：这是在**猜**模型一句话的倾向。今天修好否定作用域，明天模型换一种
 * // 说法（「本版本尚有 3 处需澄清，澄清后可放行」），它还会猜错。这不是能靠补丁修完的逻辑，
 * // 而是一个不该由前端承担的判断——颜色的唯一依据应当是后端给出的结构化字段。
 * // 一旦 `AiOutputSchemas.java:64` 的 enum（`6231cbf` 已落地）真正被用于回包解析，
 * // 本函数与下面两张词表一并删除，tone 只由「枚举值 → tone」的静态映射得到。
 * //
 * // 产品经理的原话：「推理逻辑和它的正则词表，在代码里要标成『临时推断，enum 落地后删除』。
 * // 我不接受这套词表就这么长期留在产品里：它是隐式契约，换个模型就会失效，而且没人会记得改它。」
 *
 * <p>判定模型：把句子切成「证据序列」，每个证据带极性，取<b>最后一个</b>证据的极性。
 * 中文结论句的判定词通常落在后半句，前面是条件和过程（「需修改后通过」——条件在前）。</p>
 *
 * <p>否定作用域是这里唯一的难点：中文连写时（「无法作为」+「通过」），肯定词的起点
 * 正好等于否定词的终点，所以**位置比较**这种模型根本不成立——旧实现就是这么错的。
 * 现在的做法是：先按长词优先切出互不重叠的结论词，再判定每个肯定词是否落在
 * 「带否定字符的否定结论词」或「单独否定标记」的作用域内，落在里面的**极性翻转**。</p>
 */
function decideToneFromFreeText(raw: string): PreReviewDecisionTone {
  const negHits = findVerdictHits(NEGATIVE_HINTS, raw);
  const posHits = findVerdictHits(POSITIVE_HINTS, raw);

  // 单独的否定标记（不属于任何否定结论词的那部分「不/未/无/非/没/否」）
  const markers: number[] = [];
  for (let i = 0; i < raw.length; i += 1) {
    if (!NEGATION_CHARS.includes(raw[i])) continue;
    if (negHits.some((n) => i >= n.start && i < n.end)) continue;
    markers.push(i);
  }

  /**
   * 证据序列：每个元素是 `{ pos, polarity }`。
   *
   * <p>否定结论词自带 `−`；肯定词默认 `+`，但**被否定作用域覆盖时翻成 `−`**。
   * 最终倾向取序列里**最后一个**证据的极性——中文结论句的判定词通常落在后半句。</p>
   */
  const evidence: { pos: number; polarity: 1 | -1 }[] = [];

  /** 某个否定结论词是否被前面的否定标记反掉（双重否定）。 */
  const isDoubleNegated = (n: { start: number }): boolean => markers.some((m) => n.start > m
    && n.start - m <= NEGATION_SCOPE
    && !CLAUSE_BREAK.test(raw.slice(m, n.start)));

  /** 某肯定词是否被否定作用域覆盖。 */
  const isNegatedPos = (p: { start: number; end: number }): boolean => {
    // 1) 落在否定结论词区间内部（「不通过」的「通过」）
    //    双重否定时这个内部肯定词也随之反掉（「不存在不通过的问题」= 肯定）
    const inside = negHits.find((n) => p.start >= n.start && p.start < n.end);
    if (inside) return !isDoubleNegated(inside);
    // 2) 紧跟在带否定字符的否定结论词之后（「无法作为」+「通过」连写）
    if (negHits.some((n) => carriesNegation(n.word) && p.start >= n.end
      && p.start - n.end <= 2 && !CLAUSE_BREAK.test(raw.slice(n.end, p.start)))) return true;
    // 3) 前面有单独的否定标记，同小句、作用域之内（「未达到可以」+「通过」）
    return markers.some((m) => p.start > m && p.start - m <= NEGATION_SCOPE
      && !CLAUSE_BREAK.test(raw.slice(m, p.start)));
  };

  for (const n of negHits) {
    // 双重否定：「不存在不通过的问题」——否定标记否定掉这个否定词
    evidence.push({ pos: n.start, polarity: isDoubleNegated(n) ? 1 : -1 });
  }
  for (const p of posHits) {
    // 「不通过」里的「通过」是那个否定结论词的一部分，不是一条独立证据。
    // 旧实现把它计入并以 − 记，于是「不存在不通过的问题」（否定标记把「不通过」翻成肯定）
    // 会变成「+1 打头、−1 收尾」→ 被判成打回。碎片不入序列，双重否定才判得回 pass。
    if (negHits.some((n) => p.start >= n.start && p.start < n.end)) continue;
    evidence.push({ pos: p.start, polarity: isNegatedPos(p) ? -1 : 1 });
  }

  if (evidence.length === 0) return 'neutral';
  evidence.sort((a, b) => a.pos - b.pos);
  return evidence[evidence.length - 1].polarity > 0 ? 'pass' : 'reject';
}

/** 结论缺失/给不出时的占位：不许编一个结论，也不许留空。 */
const DECISION_UNKNOWN_LABEL = 'AI 未给出明确结论（请人工判断）';

/** 自由文本结论后补的归属后缀——模型说了什么就显示什么，但归属必须挂在后面。 */
const DECISION_SUFFIX = '（待人工拍板）';

/**
 * 结论的倾向，只决定标签配色，**不参与文案**。
 *
 * <p>不能用 `decision === 'PASS'` 直接判色：真实回包是自由文本（「不通过，需修改后
 * 重新评审」），按枚举判会让一句明确的打回结论显示成中性的未知色。</p>
 *
 * <p><b>四态，不含第五种</b>（`docs/design/v1.2-预评审结论四态配色规格.md` §3）：</p>
 * <ul>
 *   <li>{@code pass} —— AI 建议通过，<b>尚未成立</b> → 蓝（站内 blue = 「AI 推测」）</li>
 *   <li>{@code conditional} —— 中间态：需补充后复审 / 有条件通过 → 金</li>
 *   <li>{@code reject} —— AI 建议打回 → 红</li>
 *   <li>{@code neutral} —— <b>真未知</b>：模型没给 / 给了认不出的值 → 灰</li>
 * </ul>
 *
 * <p><b>`conditional` 与 `neutral` 不许合并</b>：前者是「知道但没定」，后者是「不知道」。
 * 把有条件通过涂成灰，等于把它降级成「不知道」——和把它涂成红一样，都是颜色改了口径，
 * 只是方向相反。</p>
 */
export type PreReviewDecisionTone = 'pass' | 'conditional' | 'reject' | 'neutral';

/**
 * 把后端的 `decision` 变成一句可显示的话。
 *
 * <p><b>为什么要处理自由文本</b>：`SpecReviewDraft.decision` 是 `String`，
 * 后端 `SpecReviewDraftDeserializer.decisionOf()` 只做 `textOf`，不做枚举映射——
 * 真实模型下发的是「不通过，需修改后重新评审」这类完整句子，Mock 网关下发的是「人工拍板」。
 * 只按 `PASS/REJECT` 查表会把模型明确给出的结论吞成「未给出明确结论」，
 * 那等于让页面替模型改口。</p>
 */
function resolveDecision(decision: string | null): { label: string; tone: PreReviewDecisionTone } {
  const raw = (decision || '').trim();
  if (!raw) {
    return { label: DECISION_UNKNOWN_LABEL, tone: 'neutral' };
  }
  const upper = raw.toUpperCase();
  const mapped = DECISION_LABEL[upper];
  if (mapped) {
    // 三档都要显式判：中间态不许落进任何一边。
    // 旧实现只有 `PASS_DECISIONS.includes(upper) ? 'pass' : 'reject'` 两路，
    // 于是 REVIEW / CONDITIONAL_PASS 这种中间态被涂成打回红——把「还没评完」
    // 说成「没通过」，和 NOT_VERIFIED 显示成 FAIL 是同一个病。
    const tone: PreReviewDecisionTone = NEUTRAL_DECISIONS.includes(upper)
      ? 'conditional'
      : (PASS_DECISIONS.includes(upper) ? 'pass' : 'reject');
    return { label: mapped, tone };
  }
  // 纯 ASCII 的裸枚举串：不认识的枚举**不许原样上屏**。
  // 模型真的返回了没见过的值，用户看到 "PENDING（待人工拍板）" 只会更困惑；
  // 降级成中文可读的「未识别」，比露出一个内部枚举名诚实。
  if (/^[A-Z][A-Z0-9_]*$/.test(upper)) {
    return { label: DECISION_UNRECOGNIZED_LABEL, tone: 'neutral' };
  }
  // 自由文本：原样显示模型的话，只补归属后缀。
  // 短路条件必须是「已经含『人工拍板』」，不能是「含『人工』」——否则
  // 「需人工复核后通过」这种最需要标归属的句子，恰恰因为出现「人工」二字而拿不到后缀。
  const label = raw.includes('人工拍板') ? raw : `${raw}${DECISION_SUFFIX}`;
  return { label, tone: decideToneFromFreeText(raw) };
}

/**
 * 归一化后的预评审结果（组件只读这个结构，不再碰原始回包）。
 */
export interface PreReviewResult {
  /** 后端原样下发的 `aiMode`；回包缺失时为 `UNKNOWN`。 */
  aiMode: string;
  /** 是否按「演示产出」呈现。`aiMode !== REAL` 一律为 `true`（不确定时不许宣称真实）。 */
  isDemo: boolean;
  /** 徽标三态，直接喂给 `AiModeBadge`。 */
  badgeMode: PreReviewBadgeMode;
  /** 建议评分；非数字/缺失恒为 `null`（不显示成 0）。 */
  score: number | null;
  /** 后端原始 decision（可能是 `REJECT` 这类枚举裸值）。 */
  decision: string | null;
  /** 结论的展示文案（中文建议口径；自由文本原样透出并补「待人工拍板」）。 */
  decisionLabel: string;
  /** 结论倾向，只用于标签配色，不参与文案。 */
  decisionTone: PreReviewDecisionTone;
  /** `finalDecisionBy === 'HUMAN'`：拍板权在人，UI 必须显出来。 */
  finalDecisionByHuman: boolean;
  /** 归属说明文案（无论 `finalDecisionBy` 是什么都非空）。 */
  finalDecisionLabel: string;
  /** 区块标题。 */
  title: string;
  /** 「接下来该做什么」的指引，指向人工确认动作。 */
  humanActionHint: string;
  /** 后端一段式结论。 */
  summary: string | null;
  /** 问题清单（逐条，级别前缀原样保留）。 */
  issues: string[];
  /** 修改建议。 */
  suggestions: string[];
  /** 问题清单为空时的文案；非空时为 `''`。 */
  emptyIssuesText: string;
  /** 解析链 L4/L5 判定需人工确认。 */
  needsHumanConfirm: boolean;
  /** `needsHumanConfirm` 为真时的提示（说清确认前必须勾什么）；否则 `''`。 */
  humanConfirmNote: string;
  /** 解析级别 1~5。 */
  parseLevel: number | null;
  /** 命中的模型名（签名缺失时退回顶层字段）。 */
  modelName: string | null;
  /** 签名条文案（真实态五要素 / 演示态固定文案）。 */
  signatureText: string;
  /** 演示态声明；真实态为 `''`。 */
  demoNote: string;
  /** 后端回显的需规版本（用于「这份意见评的是哪一版」）。 */
  specVersion: number | null;
}

/** 千分位（与 `ArtifactSignatureBar.fmtTokens` 同口径）。 */
function fmtTokens(n: unknown): string | null {
  if (n == null || !Number.isFinite(Number(n))) {
    return null;
  }
  return Number(n).toLocaleString('en-US');
}

/** 毫秒 → `16.0s`（与 `ArtifactSignatureBar.fmtLatency` 同口径）。 */
function fmtLatency(ms: unknown): string | null {
  if (ms == null || !Number.isFinite(Number(ms))) {
    return null;
  }
  return `${(Number(ms) / 1000).toFixed(1)}s`;
}

/** 把可能是数字/数字字符串的分数归一；其它一律 `null`。 */
function toScore(raw: unknown): number | null {
  if (raw == null || raw === '') {
    return null;
  }
  const n = Number(raw);
  return Number.isFinite(n) ? n : null;
}

/** 字符串数组归一（去空、去非字符串，级别前缀原样保留）。 */
function toStringArray(raw: unknown): string[] {
  if (!Array.isArray(raw)) {
    return [];
  }
  return raw
    .filter((x) => x != null)
    .map((x) => String(x).trim())
    .filter((x) => x.length > 0);
}

/** 真实态签名：五要素缺失位置显式标「缺失」，按产品口径不藏。 */
function buildRealSignature(sig: any): string {
  const model = sig?.modelName ? String(sig.modelName) : '模型名缺失';
  const latency = fmtLatency(sig?.latencyMs) || '耗时缺失';
  const prompt = fmtTokens(sig?.promptTokens);
  const completion = fmtTokens(sig?.completionTokens);
  const tokens = prompt == null && completion == null
    ? 'token 缺失'
    : `输入 ${prompt ?? '缺失'} / 输出 ${completion ?? '缺失'} tokens`;
  const skill = sig?.skillCode
    ? `${sig.skillCode}@${sig.skillVersion ?? '缺失'}`
    : 'skill 缺失';
  const at = sig?.generatedAt ? String(sig.generatedAt) : '';
  return ['真实生成', model, latency, tokens, skill, at].filter((s) => s !== '').join(' · ');
}

/**
 * 把后端回包归一成组件直接可用的结构。
 *
 * <p>对坏回包（`null`、字段缺失、分数是中文）一律降级呈现，**不抛异常**：
 * 用户点了一次 16 秒的模型调用，页面不能因为一个字段格式怪就整块白屏。</p>
 *
 * @param resp `POST /requirements/{id}/spec/pre-review` 的 `data`
 */
export function normalizePreReview(resp: any): PreReviewResult {
  const raw = resp && typeof resp === 'object' ? resp : {};
  const aiMode = raw.aiMode ? String(raw.aiMode) : 'UNKNOWN';
  const isDemo = aiMode !== 'REAL';
  const decision = raw.decision ? String(raw.decision) : null;
  const resolvedDecision = resolveDecision(decision);
  const score = toScore(raw.score);
  const issues = toStringArray(raw.issues);
  const suggestions = toStringArray(raw.suggestions);
  const sig = raw.signature && typeof raw.signature === 'object' ? raw.signature : null;
  const needsHumanConfirm = raw.needsHumanConfirm === true;
  const parseLevel = Number.isFinite(Number(raw.parseLevel)) ? Number(raw.parseLevel) : null;

  const humanConfirmNote = needsHumanConfirm
    ? `本次意见的解析级别降到 L${parseLevel ?? 5}（判定为不可信输出）：`
      + `确认阶段前必须勾选「${HUMAN_REVIEWED_LABEL}」，否则后端会拒绝确认（409），阶段状态不会变。`
    : '';

  return {
    aiMode,
    isDemo,
    // 未知模式按演示呈现：宁可说小了，不能把没验证的东西说成真实的
    badgeMode: isDemo ? 'MOCK' : 'REAL',
    score,
    decision,
    decisionLabel: resolvedDecision.label,
    decisionTone: resolvedDecision.tone,
    finalDecisionByHuman: raw.finalDecisionBy === 'HUMAN',
    // 无论后端给什么，这句都必须出现在界面上：AI 只出建议，拍板是人做的事
    finalDecisionLabel: '最终结论由人工拍板（AI 只出建议，不构成阶段结论）',
    title: 'AI 预评审意见',
    humanActionHint:
      '以上为 AI 的预评审意见。请人工阅读后，在页面右上角「确认放行 / 打回」中完成人工确认；'
      + '在你点确认之前，本阶段不会推进。',
    summary: raw.summary ? String(raw.summary) : null,
    issues,
    suggestions,
    emptyIssuesText: issues.length === 0 ? EMPTY_ISSUES_TEXT : '',
    needsHumanConfirm,
    humanConfirmNote,
    parseLevel,
    modelName: (sig?.modelName ? String(sig.modelName) : null) || (raw.modelName ? String(raw.modelName) : null),
    signatureText: isDemo ? SIGNATURE_MOCK_TEXT : buildRealSignature(sig),
    demoNote: isDemo ? DEMO_NOTE : '',
    specVersion: Number.isFinite(Number(raw.specVersion)) ? Number(raw.specVersion) : null,
  };
}

/**
 * 发起预评审的请求体。
 *
 * <p><b>刻意为空对象</b>：该接口只读，后端只按路径上的 requirementId 工作，
 * 不接受任何「指定版本 / 强制结论」之类的入参。写在这里是为了让「我们没有偷偷
 * 传额外参数」这件事可被断言验证，而不是靠读代码时相信。</p>
 */
export function buildPreReviewRequest(): Record<string, never> {
  return {};
}
