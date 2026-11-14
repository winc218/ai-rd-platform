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

/** 结论的展示文案。**全部是「建议」口径**，没有一个词说「已经」。 */
const DECISION_LABEL: Record<string, string> = {
  PASS: '建议通过（待人工拍板）',
  APPROVE: '建议通过（待人工拍板）',
  REJECT: '建议打回（待人工拍板）',
  FAIL: '建议打回（待人工拍板）',
  REVIEW: '建议补充后复审（待人工拍板）',
};

/** 枚举里的「通过」类结论。 */
const PASS_DECISIONS = ['PASS', 'APPROVE', 'APPROVED', 'OK'];

/** 枚举里的「不通过」类结论。 */
const REJECT_DECISIONS = ['REJECT', 'FAIL', 'REJECTED', 'DENY', 'BLOCK'];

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
 * 找出句子里所有出现位置（含重叠，用于屏蔽「不通过」内部的「通过」）。
 *
 * @returns 每个命中词的 [起始, 结束) 区间及其起始下标
 */
function findHits(hints: string[], raw: string): { start: number; end: number }[] {
  const hits: { start: number; end: number }[] = [];
  for (const h of hints) {
    for (let i = raw.indexOf(h); i >= 0; i = raw.indexOf(h, i + 1)) {
      hits.push({ start: i, end: i + h.length });
    }
  }
  return hits;
}

/**
 * 按句子里的**最后一个决定性结论词**判倾向。
 *
 * <p>为什么取最后一个：中文结论句的判定词通常落在后半句，前面是条件和过程
 * （「需修改后通过」——条件在前，结论「通过」在后）。</p>
 *
 * <p>为什么要屏蔽被否定的肯定词：「不通过」里的「通过」是同一个词的一部分，
 * 不算肯定证据，否则打回会被读成放行。</p>
 */
function decideToneFromFreeText(raw: string): PreReviewDecisionTone {
  const negHits = findHits(NEGATIVE_HINTS, raw);
  const lastNeg = negHits.reduce((m, h) => Math.max(m, h.start), -1);

  // 落在否定词区间内部的肯定词是词的一部分（「不通过」的「通过」），不算数
  const posHits = findHits(POSITIVE_HINTS, raw).filter(
    (p) => !negHits.some((n) => p.start >= n.start && p.start < n.end),
  );
  const lastPos = posHits.reduce((m, h) => Math.max(m, h.start), -1);

  if (lastNeg < 0 && lastPos < 0) return 'neutral';
  if (lastNeg < 0) return 'pass';
  if (lastPos < 0) return 'reject';
  return lastPos > lastNeg ? 'pass' : 'reject';
}

/** 结论缺失/给不出时的占位：不许编一个结论，也不许留空。 */
const DECISION_UNKNOWN_LABEL = 'AI 未给出明确结论（请人工判断）';

/** 自由文本结论后补的归属后缀——模型说了什么就显示什么，但归属必须挂在后面。 */
const DECISION_SUFFIX = '（待人工拍板）';

/**
 * 结论的倾向，只决定标签颜色，**不参与文案**。
 *
 * <p>不能用 `decision === 'PASS'` 直接判色：真实回包是自由文本（「不通过，需修改后
 * 重新评审」），按枚举判会让一句明确的打回结论显示成中性的未知色。</p>
 */
export type PreReviewDecisionTone = 'pass' | 'reject' | 'neutral';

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
    return {
      label: mapped,
      tone: PASS_DECISIONS.includes(upper) ? 'pass' : 'reject',
    };
  }
  // 自由文本：原样显示模型的话，只补归属后缀
  const label = raw.includes('人工') ? raw : `${raw}${DECISION_SUFFIX}`;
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
