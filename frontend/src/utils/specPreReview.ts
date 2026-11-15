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

/**
 * 解析级别未知时的展示文案（**全站唯一出处**）。
 *
 * <p>为什么必须是这句话而不是某个级别：解析链只使用 L1–L5，没有 L0。
 * 后端没给级别时，写 L0 是把「不知道」说成「降到 0 档」，写 L5 是说成「降到最低档」，
 * 写「L4/L5」是把不确定渲染成一个区间猜测——三个都是在编事实。
 * 「未记录」才是这一刻唯一成立的说法。</p>
 */
export const PARSE_LEVEL_UNKNOWN_TEXT = '解析级别未记录';

/**
 * 级别的唯一文案出口：`L3` / `解析级别未记录`。
 *
 * <p>为什么要有这个函数，而不是让每处自己写 `parseLevel === null ? ... : \`L${n}\``：
 * 这句话本轮已经出现过四份实现（utils 算 0、两个 Panel 算 5、签名条算出区间 `L4/L5`），
 * 四份里有三份在编数字。**同一件事只要还有第二份实现，迟早会漂移回编数字那条路。**</p>
 */
export function parseLevelLabel(raw: unknown, state: unknown): string {
  const level = toParseLevel(raw, state);
  return level === null ? PARSE_LEVEL_UNKNOWN_TEXT : `L${level}`;
}

/**
 * 级别 → **当初是怎么解析出来的**，全站唯一出处。
 *
 * <p><b>为什么不能把过程写死在文案里</b>：「命中 L4/L5（字段级正则 / 人工校验）」
 * 这句话在 L4 下成立，在 L5 下完全相反。按 `ResilientJsonParser.java:41-50`
 * 的逐级降级口径：L1 整体即合法 JSON、L2 代码块、L3 括号截取、L4 字段级正则、
 * <b>L5 是「全部失败 → 转人工校验/补录（保留 AI 原文）」</b>。所以在 L5 下写
 * 「字段级正则」等于把「只剩一段模型原文」说成「一次成功的降级解析」——
 * 这比「未知时说错」更糟，因为它看起来有真值支撑。</p>
 *
 * <p>D10 修的是未知那一支（不许编 L0/L5/区间），这一段修的是已知那一支
 * （不许把过程说反）。两支都用同一个出口，下一级消费点只显示、不自己判断。</p>
 *
 * <p><b>为什么「未记录」不写成「L4/L5」——因为它像真的才危险。</b>写「未记录」
 * 是在说实话：我们不知道。写「命中 L4/L5（字段级正则 / 人工校验）」读起来像
 * 一份精确的工程结论，用户没有理由怀疑它——这正是它比一个明显的错字更危险的地方。
 * 而且这个结论的**真假取决于一个没人校验的配置**：`ResilientJsonParser` 走的是
 * `level >= config.getHumanConfirmMinLevel()`，而 `AiParseConfig` 对这两个值
 * （`human-confirm-min-level` 默认 4、`l5-human-confirm-enabled` 默认 true）
 * 没有任何范围校验。往低调到 3，`needsHumanConfirm=true` 可能只是 L3，写 L4/L5
 * 就把升级告警说丢了；往高调到 6，一个级别都不剩，写 L4/L5 就是编造。
 * 「解析级别未记录」的真假不取决于任何配置——<b>这是它被选中的唯一理由，
 * 不是它更保守</b>。</p>
 *
 * <p>由此，这个出口的措辞**不许依赖上述任一配置项的取值**，也不许有人因为
 * 「阈值调回 4 了」就想着把「L4/L5」写回来。契约脚本里有断言钉住这一点：
 * 前端代码不得读取这两个配置键（读了就说明措辞开始跟配置走）。</p>
 */
export function parseLevelMethodText(level: number | null): string {
  switch (level) {
    case 1: return '模型整体输出即合法 JSON，无需降级';
    case 2: return '从代码块或分隔块中提取后解析';
    case 3: return '截取首尾括号后解析';
    case 4: return '逐字段用正则抽取后重新组装（字段级正则）';
    case 5: return '各级解析全部失败，已保留模型原文，需人工校验或补录';
    default: return PARSE_LEVEL_UNKNOWN_TEXT;
  }
}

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

/**
 * 未识别枚举值的降级文案。
 *
 * <p><b>约束不是「不含英文」，而是「不含内部枚举名、必须是人话」</b>。只写「不含英文」约束力不够：
 * 下一个人把 `CONDITIONAL_PASS` 渲染成「条件通过」，仍是把代码里的常量名端给了用户，却绕过了
 * 一条只查英文的断言。所以这里要求的是：用户看到的是解释，不是我们代码里的标识符。</p>
 *
 * <p>文案必须含「未识别」三个字：它和 `DECISION_UNKNOWN_LABEL` 的「未给出」是<span>责任归属</span>
 * 的区别——前者是<b>我们没收住</b>（词表没覆盖这个值），后者是<b>模型没说</b>。合并二者，
 * 等于让平台自己的漏接伪装成模型的问题。</p>
 */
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
 * 「否定标记 + 肯定词」拼出来的否定短语（不在 {@link NEGATIVE_HINTS} 里的那一类）。
 *
 * <p>为什么单列：`isDoubleNegated` 只对 `NEGATIVE_HINTS` 里的词生效，所以
 * 「不存在**不通过**的问题」能翻回来（「不通过」在表里），而
 * 「不存在**无法通过**的情况」翻不回来——「无法通过」是「无法」+「通过」拼的，
 * 匹配到的是肯定词 `通过`，翻成 −1 就到此为止，前面那个「不存在」没机会再翻第二次。
 * 同一个句式两种结果，不是结构支持双重否定，是运气。</p>
 *
 * <p>做法：把这些短语也当作**否定结论词**参与匹配（长词优先，会先于 `通过` 被切走），
 * 这样它们就能和表内的词一样享受「被前面的否定标记再翻一次」。</p>
 */
const DERIVED_NEGATIVE_HINTS = [
  '无法通过', '不能通过', '不可通过', '无法放行', '不能放行', '无法达成', '不能达成',
  '无法交付', '不能交付', '不予放行', '不能发布', '无法发布', '不可发布',
  // 光杆的「无法 / 不能 / 不行」也要收：否则「不澄清清楚无法进入开发」
  // 「不解决这 3 个问题就不行」这类**没有结论词、但有明确否定**的句子会判成 neutral，
  // 等于把「明确不行」说成「没意见」。
  '无法', '不能', '不可', '不了', '不行',
];

/**
 * 条件词：**肯定是否完整**的判断依据（D8）。
 *
 * <p>「条件通过，需补充后复审」的正倾向是真的，但这个肯定是<b>有条件的</b>。
 * 取最后一个证据只会看到「通过」，于是页面把「有条件」说成「通过」——模型说的是前者，
 * 用户读到的是后者，一点就放行了。这比判错颜色危险，因为错在「放行」这一侧。</p>
 *
 * <p>它不是「再加一批否定词」：否定词管「结论是不是否」，
 * 条件词管「这个肯定成不成立」，是两个正交的维度。</p>
 *
 * <p><b>刻意不含「补充后」「复审」「修改后」</b>：那是**过程词**，句子可以是
 * 「补充后重新评审通过」（条件早已满足、结论就是通过）。把它们算条件词，
 * 会把已经通过的结论降级成有条件——从一个错误换成另一个错误。</p>
 */
const CONDITIONAL_HINT = /[需待][^，。；！？,;!?、\n]{0,3}?(补充|补全|澄清|复核|完善|确认后)|有条件|条件通过/;

/** 句子是否带「这个肯定还不完整」的条件词。 */
function hasConditionalHint(raw: string): boolean {
  return CONDITIONAL_HINT.test(raw);
}

/**
 * 「动词 + 后 + 结论词」这种**隐含条件**（D11）。
 *
 * <p>{@link CONDITIONAL_HINT} 认的是显式条件词（需/待 在 补充/澄清 之前）。还有一类句子
 * 前面一个「需/待」都没有，条件是靠「动词 + 后」这个**结构**说出来的：</p>
 * <ul>
 *   <li>{@code 补充接口异常场景说明后可放行}</li>
 *   <li>{@code 修正字段校验规则后可放行}</li>
 * </ul>
 *
 * <p>判定链在这类句子上只看到最后一条证据是肯定（「放行」「同意」），于是判 pass。
 * 这不是配色偏好：模型说的是「改完之后能放」，页面说的是「能放」，
 * 用户据此放行的就是<b>现在这个还没改的版本</b>。与 D8 同一类错误，错在放行那一侧。</p>
 *
 * <p><b>为什么必须写成结构而不是加词</b>：加「补充/修改」这些动词会把
 * {@code 补充说明，建议通过}（补说明是建议，不是放行前提）一起拖下水；
 * 而动词本身早在 {@link CONDITIONAL_HINT} 里就有，缺的是「后 + 结论词」这个位置关系。</p>
 */
const IMPLICIT_CONDITION_VERBS = [
  '补充', '修改', '完善', '补齐', '调整', '修正', '优化', '澄清', '修复', '更新', '整改',
];

/**
 * 隐含条件结构：动词 …（不跨小句）… 后 + （可 / 可以 / 即可 / 才能）+ 结论词。
 *
 * <p>三处收紧，每一处都对应一个真实的误判：</p>
 * <ol>
 *   <li><b>后 与结论词之间几乎不留空隙</b>（只允许 可/可以/即可/才能 这类情态词）。
 *       否则 {@code 补充后重新评审通过} 会被算成条件——那句的「重新评审」是过程，
 *       条件早就满足了，结论就是通过。降级它等于把错从一个方向换到另一个方向。</li>
 *   <li><b>不跨小句</b>：{@code 补充说明，建议通过} 里「补说明」是建议、不是放行前提。</li>
 *   <li><b>动词前不能紧挨 需/待</b>：{@code 需修改后通过} 那句由
 *       {@link CONDITIONAL_HINT} 的历史口径判 pass（C6 断言），不能在这里翻案。</li>
 * </ol>
 */
const IMPLICIT_CONDITION = new RegExp(
  `(?<![需待])(${IMPLICIT_CONDITION_VERBS.join('|')})`
  + '[^，。；！？,;!?、\\n]{0,16}?后'
  + '(?:即可|可以|能够|还能|才能|可)?'
  + `(?=${POSITIVE_HINTS.join('|')}|进入|放行|上线|交付|合并)`,
);

/** 句子是否靠「动词 + 后 + 结论词」隐含地表达了一个条件。 */
function hasImplicitCondition(raw: string): boolean {
  return IMPLICIT_CONDITION.test(raw);
}

/**
 * 「补充之后再评审」这类**没有结论词**的延后型句子：我们确实拿到了倾向
 * （「现在不行，改完再来一轮」），不是「没拿到结论」。
 *
 * <p>只在这个分支里认「动词 + 后」，不放进 {@link CONDITIONAL_HINT}——理由同上，
 * 「补充后重新评审通过」已经是通过。</p>
 *
 * <p><b>动词表必须与 {@link IMPLICIT_CONDITION_VERBS} 同源，不许再逐字硬编码。</b>
 * 这里原来写死的是 {@code /补充后|待补充|需补充|澄清后|后再评审|再评审/}，只覆盖了两个动词；
 * 于是 {@code 补充后重新评审} 判 conditional 而 {@code 修改后重新评审} 判 neutral——
 * 同一句意换个动词就换个颜色，而 neutral 显示成「AI 未给出明确结论」，
 * 模型明明说了「改完再来一轮」，页面说「什么都没说」。
 * D11 那十条一条都不落这个出口，所以这个洞在「动词」这个面上一直没被测到（R14 补上）。</p>
 *
 * <p>定义必须在这个文件里的动词表之后：{@code const} 在模块顶层同样受 TDZ 约束，
 * 提前引用会直接抛 {@code Cannot read properties of undefined (reading 'join')}。</p>
 */
const DEFER_HINT = new RegExp(
  `(?:${IMPLICIT_CONDITION_VERBS.join('|')})后|待补充|需补充|后再评审|再评审`
  // 过程词：`建议复审后再提交` 这种「改完再来一轮」的说法，今天落到 :582 兜底 → neutral
  // （界面显示「AI 未给出明确结论」），而模型明明给了处置意见。
  //
  // **必须带「后再」这个结构，不能只写裸词。** 契约 I3 守着「复审」单独出现仍是 neutral——
  // 那是一个词，不是一句话，「没结论就是没结论」这条不能被我这一改推翻
  // （实测第一版就是因为写了裸词 `|复审|` 把 I3 弄红的）。
  //
  // 加进这张表也是安全的：**本表只在「一个结论词都没有」时才被查到**，
  // 所以「已复审通过，可以进入开发」在上面的证据分支就 return 了，不受影响。
  + `|(?:复审|重新评审|补充材料)[^，。；！？,;!?\\n]{0,4}?后再`,
);

/**
 * 「条件小句 + 之后/以后/然后 + 结论词」：条件与结论被**逗号隔开**的句式。
 *
 * <p>2026-11-15 的实测缺口：判定链只看「同一小句里的动词+后+结论词」，
 * 句号一断就什么都看不见了。于是下面这两句今天同色：</p>
 * <ul>
 *   <li>{@code 已整改，之后可以放行} → pass（对，条件已满足）</li>
 *   <li>{@code 尚未整改，之后同意放行} → pass（错，东西还没改）</li>
 * </ul>
 * <p>两句意思正好相反，颜色一样。**根因不是优先级排错，是条件小句根本没进判定。**</p>
 */
const DEFERRED_CONDITION = new RegExp(
  `(?:${IMPLICIT_CONDITION_VERBS.join('|')})[^，。；！？]{0,10}[，。；！？][^，。；！？]{0,4}`
  + '(?:之后|以后|然后再|然后)[^，。；！？]{0,12}'
  + `(?:${POSITIVE_HINTS.join('|')}|进入|放行|上线|交付|合并)`,
);

/** 完成标记。**只用在「跨小句那个判断」里**，见 {@link hasDeferredCondition}。 */
const COMPLETION_MARKERS = /已|已经|完成|齐备|到位/;

/**
 * 跨小句的条件句，且条件**尚未满足**。
 *
 * <p>为什么要先看完成标记再判：</p>
 * <ul>
 *   <li>{@code 已整改，之后可以放行} —— 条件已满足，结论就是通过，<b>不许降级</b>；</li>
 *   <li>{@code 已提交补充说明，之后同意放行} —— 同上，完成标记在条件小句里；</li>
 *   <li>{@code 整改，之后可以放行} —— 没有完成标记，是「改完才能放」。</li>
 * </ul>
 * <p>把前两句一起降成 conditional，等于把「从一个错误换成另一个错误」——
 * 与 {@link IMPLICIT_CONDITION} 刻意不认「补充后重新评审通过」是同一条理由。</p>
 */
function hasDeferredCondition(raw: string): boolean {
  const hit = DEFERRED_CONDITION.exec(raw);
  if (!hit) return false;
  // 条件小句要**从它所在小句的起点**切起，不能从动词本身切。
  // `已整改，之后可以放行` 里那个「已」在动词前面，从动词切就把它丢了，
  // 于是「已整改」和「整改」会一起被判成 conditional —— 一个错换成另一个错。
  const sepIdx = hit[0].search(/之后|以后|然后再|然后/);
  const clauseStart = clauseSegmentStart(raw, hit.index);
  const conditionClause = raw.slice(clauseStart, hit.index + (sepIdx < 0 ? 0 : sepIdx));
  return !COMPLETION_MARKERS.test(conditionClause);
}

/**
 * 否定词直接作用于**条件动词**（未整改 / 尚未修复 / 不整改）。
 *
 * <p>这一条比「条件小句没进判定」更尖锐：</p>
 * <pre>
 * 已整改，之后可以放行     pass
 * 尚未整改，之后同意放行   pass   ← 只差一个字，意思相反，颜色一样
 * </pre>
 *
 * <p><b>不能写成「出现 未/不/没有 就判 conditional」。</b> 否定词修饰谁决定了答案：</p>
 * <ul>
 *   <li>{@code 尚未整改} —— 否定修饰<b>条件本身</b>（整改这件事没发生）→ conditional</li>
 *   <li>{@code 未发现阻断项} —— 否定修饰<b>发现动作</b>，条件（无阻断）其实已满足 → pass</li>
 *   <li>{@code 没有问题} —— 否定修饰名词的存在性，等于说条件成立 → pass</li>
 * </ul>
 * <p>所以只在「否定词紧贴条件动词表里的词」时才降级。"发现 / 存在 / 有" 不在动词表里，
 * 「问题 / 风险 / 阻断项」也不在，后两类天然不会被误伤。</p>
 */
const CONDITION_NEGATED = new RegExp(
  // 前缀：否定词 + **意图声明**词。
  // `无修复计划` / `拒绝修复` 不是时间状态，是「不打算做」——它们和「尚未修复」
  // 一样让条件不成立，但要靠 `无` / `拒绝` 这两个前缀才抓得到（`无` 原本不在
  // NEGATION_CHARS 里，所以 `无修复计划，同意放行` 一直判 pass）。
  // 加 `无` 不会误伤 `无阻断问题`：`阻断` 不在动词表里。
  `(?:尚未|未完成|未曾|没有|暂无|无|拒绝|拒不|未|不)`
  + `(?:${IMPLICIT_CONDITION_VERBS.join('|')})`,
);

/**
 * 碰触类动词：否定之后是「这次没动过那些东西」= 影响面小 → **不降级**。
 *
 * <p>与整改 / 修复 / 补齐 的区别：那三个**本身就是待办事项**，不存在
 * 「没碰所以安全」的读法（`未整改` 只可能是「该做的没做」）。</p>
 */
const TOUCH_VERBS = ['修改', '调整', '更新', '刷新', '优化', '澄清', '补充'];

/**
 * 「否定 + 碰触类动词 + **对象**」：说的是**改动范围**，不是待办没做完。
 *
 * <pre>
 * 未整改          该做的没做          → conditional
 * 未修改配置      没动过，所以安全    → pass
 * 未修改，请补充  「还没改」，无对象  → conditional
 * </pre>
 *
 * <p><b>支点是「有没有对象」，不是「有没有量词」。</b> 我上一版把支点放在
 * 「任何 / 所有」上，被 Chief 用三句实测推翻：</p>
 * <pre>
 * 未调整现有逻辑 → conditional（错，该 pass）
 * 未修改配置     → conditional（错，该 pass）
 * 未补充材料     → conditional（错，该 pass）
 * </pre>
 * <p>中文里量词只是语气，不是语义分界；而「有没有对象」是：</p>
 * <ul>
 *   <li>有对象 = 在说<b>这次改动的范围</b>（一处都没碰）；</li>
 *   <li>无对象 = 在说<b>这件事还没做</b>（`未修改，请补充`）。</li>
 * </ul>
 * <p>实现上用「动词后面紧跟至少一个非标点字符」表示有对象。</p>
 */
const NEGATED_NO_IMPACT = new RegExp(
  `(?:尚未|未完成|未曾|没有|暂无|无|未|不)(?:${TOUCH_VERBS.join('|')})`
  + '[^，。；！？,;!?\\n]',
);


/**
 * 句子是否表达了「这个肯定还不完整」。
 *
 * <p>两个来源，缺一不可：显式条件词（{@link CONDITIONAL_HINT}）与
 * 隐含条件结构（{@link IMPLICIT_CONDITION}）。D11 那十条里九条只有后者。</p>
 */
function hasAnyConditionalHint(raw: string): boolean {
  return hasConditionalHint(raw) || hasImplicitCondition(raw);
}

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
 * 缺陷名词（D13）：与「存在类动词」组合时构成「有病」判断。
 *
 * <p>这一维此前<b>完全缺失</b>：两张词表里只有「通过 / 不通过」，没有「有病 / 没病」。
 * 于是同一处空白向左向右各错一次：</p>
 * <ul>
 *   <li>{@code 存在 3 个阻断问题，必须修复} —— 什么都不命中 → neutral。
 *       模型明说有阻断，界面却说「AI 未给出明确结论」，用户可能就这么放行了。</li>
 *   <li>{@code 没有发现问题} —— 只剩一个否定标记 → reject。
 *       说「没问题」被判成打回，用户去查一个根本不存在的缺陷。</li>
 * </ul>
 *
 * <p><b>两端都不是加词能修的</b>：缺的是维度，不是词条。只加缺陷名词，
 * 「没问题」仍是 reject；只修否定作用域，「有严重缺陷」永远停在 neutral。</p>
 */
const DEFECT_NOUNS = ['问题', '风险', '阻断', '缺陷', '异常', '缺失'];

/** 存在类动词：与缺陷名词组合时表示「有这个东西」。 */
const EXISTENCE_VERBS = ['发现', '存在', '出现', '有', '见'];

/**
 * 「存在类动词 + 缺陷名词」——一个缺陷陈述。
 *
 * <p>中间允许 0~8 个字符（{@code 发现 2 个 P0 问题}、{@code 存在字段缺失}），
 * 但不跨小句：跨小句的两半不是同一个判断。</p>
 */
const DEFECT_STATEMENT = new RegExp(
  `(${EXISTENCE_VERBS.join('|')})[^，。；！？,;!?、\\n]{0,8}?(${DEFECT_NOUNS.join('|')})`,
  'g',
);

/** 「有」被这些字前缀时是定语（所有 / 具有 / 拥有 / 含有），不是存在断言。 */
const ATTRIBUTIVE_PREFIX = ['所', '具', '拥', '含'];

/** 从 `end` 往前找最近的小句边界（不含边界字符本身）。 */
function clauseSegmentStart(raw: string, end: number): number {
  let s = end;
  while (s > 0 && !CLAUSE_BREAK.test(raw[s - 1])) s -= 1;
  return s;
}

/**
 * 「有病 / 没病」这一维的证据（D13）。
 *
 * <p>对每个缺陷名词回看同一小句内的前文，分三种情形：</p>
 * <ol>
 *   <li>前面有否定标记（{@code 不/未/无/非/没/否}）→ 这是「说没病」→ <b>+1</b>。
 *       注意它<b>不是</b>「否定掉通过」，所以不能让否定标记进 {@code markers} 去推 reject。</li>
 *   <li>前面有存在类动词 → 这是「说有病」→ <b>−1</b>。</li>
 *   <li>都没有 → 不是在判断有没有病（{@code 需补充问题说明}），<b>不产生证据</b>。</li>
 * </ol>
 *
 * <p>为什么不能把这几个名词直接塞进 {@link NEGATIVE_HINTS}：「没有问题」会命中「问题」
 * 变成否定，「没有发现问题」也会——D13a 会从 1/12 变成 0/12，越修越坏。
 * 缺的是维度，不是词条。</p>
 */
function collectDefectEvidence(raw: string): { pos: number; polarity: 1 | -1 }[] {
  const out: { pos: number; polarity: 1 | -1 }[] = [];
  const seen = new Set<string>();
  for (const noun of DEFECT_NOUNS) {
    for (let i = raw.indexOf(noun); i >= 0; i = raw.indexOf(noun, i + 1)) {
      const segStart = clauseSegmentStart(raw, i);
      const seg = raw.slice(segStart, i);
      // 1) 小句内先看否定标记：说「没病」
      const negIdx = seg.search(new RegExp(`[${NEGATION_CHARS.join('')}]`));
      if (negIdx >= 0) {
        const pos = segStart + negIdx;
        const key = `${pos}:1`;
        if (!seen.has(key)) { seen.add(key); out.push({ pos, polarity: 1 }); }
        continue;
      }
      // 2) 再看存在类动词：说「有病」
      const verbIdx = seg.search(new RegExp(`(${EXISTENCE_VERBS.join('|')})`));
      if (verbIdx < 0) continue;
      const verb = seg[verbIdx];
      // 「所有问题」里的「有」是定语，不是存在断言
      if (verb === '有' && verbIdx > 0 && ATTRIBUTIVE_PREFIX.includes(seg[verbIdx - 1])) continue;
      const pos = segStart + verbIdx;
      const key = `${pos}:-1`;
      if (!seen.has(key)) { seen.add(key); out.push({ pos, polarity: -1 }); }
    }
  }
  return out;
}


/**
 * 自由文本结论的倾向判定。
 *
 * // TODO(enum): 临时推断——但要删它，前提是「回包校验」出现，不是「enum 落地」。
 * //
 * // 这句注释原来写的是「enum 落地后删除」，方向是错的，而且比不写更糟：
 * // 它会成为下一个人删掉这套判定的依据。实测（2026-11-15，HEAD 6efb4c4）：
 * //
 * // 1. `AiOutputSchemas.java:64` 的 enum 只进 **system prompt 文本**
 * //    （`PromptAssembler.java:205-213` 把它拼成「【输出 JSON Schema】」追加），
 * //    模型是"被请求"按 enum 说话，不是"被强制"。
 * // 2. 没有任何一层拒绝非法回包：全仓 `json_schema` 0 命中，
 * //    `OpenAiCompatAiClient` 只发 `json_object`，服务端不拿 schema 校验回包。
 * // 3. 本函数收到的是 `String(raw.decision)`——自由文本，不是枚举值。
 * //
 * // 所以真实前提是「**有某一层真的开始拒收回包**」。那件事今天没人做，
 * // 也不在排期里，可能永远不来。在它出现之前，这套判定不是临时补丁，是唯一防线。
 * //
 * // 为什么它是临时的：这是在**猜**模型一句话的倾向。今天修好否定作用域，明天模型换一种
 * // 说法（「本版本尚有 3 处需澄清，澄清后可放行」），它还会猜错。这不是能靠补丁修完的逻辑，
 * // 而是一个不该由前端承担的判断——颜色的唯一依据应当是后端给出的结构化字段。
 * //
 * // 产品经理的原话：「推理逻辑和它的正则词表，在代码里要标成『临时推断，enum 落地后删除』。
 * // 我不接受这套词表就这么长期留在产品里：它是隐式契约，换个模型就会失效，而且没人会记得改它。」
 * // —— 前半句照办（就标在下面这套常量上），后半句的删除条件按上面三条实测更正。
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
  // 否定词表 = 表内的否定结论词 + 「否定标记 + 肯定词」拼出来的那类（见 DERIVED_NEGATIVE_HINTS）。
  // 合并后它们参与同一套切词与双重否定逻辑，否则同一个「不存在 X」句式会得到两种结果。
  const negHits = findVerdictHits([...NEGATIVE_HINTS, ...DERIVED_NEGATIVE_HINTS], raw);
  const posHits = findVerdictHits(POSITIVE_HINTS, raw);

  // D13：先把「有病 / 没病」这一维的证据切出来。
  //
  // <b>结论词优先</b>：句子里只要出现了「通过/不通过」这类结论词，就以证据序列为准，
  // 缺陷维度整个不参与。理由是一个实打实的反例——
  // `不存在不通过的问题` 里，「问题」前面也有「不存在」，缺陷维度会把它当成「说没病」+1，
  // 同时又把那个「不」从 markers 里剔走，于是「不通过」的双重否定失效，句子被翻成 reject。
  // 也就是说：**缺陷维度只在「有结论吗」这一维答不上来时补位**，不与它抢。
  const hasVerdictWord = negHits.length > 0 || posHits.length > 0;
  const defectEvidence = hasVerdictWord ? [] : collectDefectEvidence(raw);
  const defectNegPos = new Set(defectEvidence.filter((d) => d.polarity > 0).map((d) => d.pos));

  // 单独的否定标记（不属于任何否定结论词的那部分「不/未/无/非/没/否」）
  const markers: number[] = [];
  for (let i = 0; i < raw.length; i += 1) {
    if (!NEGATION_CHARS.includes(raw[i])) continue;
    if (negHits.some((n) => i >= n.start && i < n.end)) continue;
    // 缺陷否定里的否定标记不参与「否决通过」的推断（见上）。
    if (defectNegPos.has(i)) continue;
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
  const isDoubleNegated = (n: { start: number }): boolean => markers.some((m) => {
    if (!(n.start > m) || CLAUSE_BREAK.test(raw.slice(m, n.start))) return false;
    // 光看距离不够：「不澄清清楚无法进入开发」里「不澄清」和「无法」相隔 5 个字符，
    // 按距离会误判成双重否定，把「明确不行」翻成「通过」。
    // 真正的双重否定，否定标记后面紧跟的是一个**独立的否定词**（不存在 / 没有 / 并非 /
    // 未发现 / 无不），或是直接贴着结论词（不能用 / 无不可）。
    if (n.start - m === 1) return true;
    return /^(存在|有|发现|见|出现|会)/.test(raw.slice(m + 1, n.start));
  });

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
  // D13 的缺陷证据并入同一序列，一起参与「取最后一个证据」——
  // 「未发现问题，同意进入开发」里「同意」在后，所以 pass；
  // 「存在 3 个阻断问题，不能通过」里「不能通过」在后，所以 reject。
  for (const d of defectEvidence) evidence.push(d);

  // ---- D8 / D9：三步判定，顺序不能换 ----
  //
  // ① 否定优先。只要最后一条证据是否定，就是 reject —— 条件词没有资格把它翻成
  //    conditional。反例（测试的 A2，实测过）：「条件通过的前提是不解决这 3 个问题就不行的」
  //    若先看条件词，会从「说通过」变成「说有条件下一步」，仍然是错的。
  // ② 否定没命中、但有否定标记而没有结论词 → 也是 reject。这不是「没意见」，
  //    是「明确不行」：`不解决这 3 个问题就不行` 判 neutral 等于把反对说成不知道。
  // ③ 正倾向才轮到条件词：**有条件的肯定不能说成通过**。
  if (evidence.length > 0) {
    evidence.sort((a, b) => a.pos - b.pos);
    const last = evidence[evidence.length - 1];
    if (last.polarity < 0) return 'reject';
    // ④ 条件小句必须先于「有结论就是通过」生效。
    //
    // 顺序不能换成「先看结论词」——`已整改，之后可以放行` 和 `尚未整改，之后同意放行`
    // 的最后一条证据都是 +1，只按证据判，这两句必然同色，而它们意思相反。
    // 所以补两条结构判断，都只看条件那一侧：
    //   a. 否定词紧贴条件动词（尚未整改 / 未整改 / 不整改）→ 条件是「还没做」
    //   b. 条件小句 + 之后/然后 + 结论词，且条件小句没有完成标记 → 「改完才能放」
    // a 在 b 之前：`尚未整改，之后同意放行` 两条都命中，结论相同，但 a 不依赖
    // 「之后」这个连接词，短句 `尚未整改，同意放行` 也要能判出来。
    //
    // `NEGATED_NO_IMPACT` 例外先判：`未修改任何配置，可以放行` 说的是「没碰过」，
    // 不是「该做的没做」。它排在 CONDITION_NEGATED 前面不是优先级问题——
    // 两句话命中的是同一个正则前缀，区别只在后面有没有量化词。
    if (!NEGATED_NO_IMPACT.test(raw) && (CONDITION_NEGATED.test(raw) || hasDeferredCondition(raw))) {
      return 'conditional';
    }
    return hasAnyConditionalHint(raw) ? 'conditional' : 'pass';
  }

  // 没有任何结论词，但句子里有明确的否定标记：倾向是「不行」，不是「没拿到结论」。
  if (markers.length > 0) return 'reject';

  // D11 第 10 条走这条分支：「澄清接口幂等语义后可进入开发」。
  // 「进入开发」不在 POSITIVE_HINTS 里（那是放行口径，不是流转口径），
  // 所以连证据都没有。但它确实说了「改完就能进」——有倾向，不是没意见。
  // 判 neutral 等于把一句明确的「有条件可以走」说成「不知道」。
  if (hasImplicitCondition(raw)) return 'conditional';

  // 也没有否定标记：这时条件词本身就是结论（「建议补充后复审」「待补充」= 改完再来一轮）。
  if (hasAnyConditionalHint(raw) || DEFER_HINT.test(raw)) return 'conditional';

  return 'neutral';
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
  /**
   * 需人工确认的**三态**：`true` 需人工核对 / `false` 查实不需要 / `null` 未留痕不知道。
   *
   * <p><b>不许写成 `boolean`</b>：那样 `null` 在类型层就先被压成 `false` 了，
   * 而本屏的「沉默」承载的是「查实不需要」这个含义——两者处置正好相反
   * （规格 §7.2.3：null 必须沉默但可见）。这一处是六处渲染点里唯一漏接的，
   * `=== true` 恰好既不是 `Boolean(` 也不是 `??` 写法，两种扫描都没命中它。</p>
   */
  needsHumanConfirm: boolean | null;
  /** `needsHumanConfirm` 为真时的提示（说清确认前必须勾什么）；否则 `''`。 */
  humanConfirmNote: string;
  /** 解析级别 1~5；后端没给（或给了非法值）时为 `null`，表示**不知道**，不是「最低档」。 */
  parseLevel: number | null;
  /**
   * 级别的展示文案，**唯一来源**。
   *
   * <p>为什么由 utils 出而不是让各渲染点自己拼：同一个 null 原来有两套兜底，
   * utils 算出 `0`、两个 Panel 算出 `5`、`ArtifactSignatureBar` 算出 `'L4/L5'` 区间
   * ——同一份数据四个答案。级别未知时这里给「解析级别未记录」，一个数字都不出现。</p>
   */
  parseLevelText: string;
  /**
   * 「需人工核对 · Lx」徽标文案。**这一栏只表达 `true`（需人工）**，其余两态为空串。
   *
   * <p><b>不要在名字上把它读成三态</b>：`null`（未留痕）由 `humanConfirmUnknownText`
   * 承担，`false`（查实不需要）本来就该安静——那是有证据支撑的沉默。两个字段配成一对，
   * 一个管 `true`、一个管 `null`，所以这里二元是**正解**不是压平
   * （判据见 `isHumanConfirmRequired` 上方的「压平 ≠ 二元」）。</p>
   *
   * <p>判据走 `isHumanConfirmRequired` 这个具名出口，不在这里裸写 `=== true`：
   * 那样数据层就多一处「把三态当二态用」的机会，契约 S15 逐行守着这条边界。</p>
   */
  humanConfirmBadge: string;
  /**
   * `needsHumanConfirm` 为 `null`（未留痕）时的说明文案；其余两态为空串。
   *
   * <p>为什么不复用 `humanConfirmBadge`：那个字段只在 `true` 时有内容，`null` 时
   * 天然是空串，而空串在这一屏的含义是「查实不需要」——两者处置相反。
   * 三态文案统一由 `humanConfirmTriText` 出，这里只是把它转出来给面板用，
   * 面板不自己判，免得第三份文案。</p>
   */
  humanConfirmUnknownText: string;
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

/**
 * 解析级别归一：只认 1~5 的真实整数，其它一律 `null`（= 不知道）。
 *
 * <p><b>不能用 {@code Number.isFinite(Number(raw))} 直接判</b>：`Number(null)` 与
 * `Number('')` 都是 <b>0</b>，而 `Number.isFinite(0)` 为 true。后端明确返回 `null`
 * （最典型的「我们确实不知道」）时会被算成 0，于是界面显示「降到 L0」——L0 在
 * 解析链里根本不存在。0 也要当未知处理，不能当「第 0 档」。</p>
 */
export function toParseLevel(raw: unknown, state?: unknown): number | null {
  // 「状态」比「取值」更能说明「不知道」。
  //
  // `parse_level_state` 这一列 2026-11-15 起就在库里，但在此之前没有一处前端读它，
  // 于是 `UNKNOWN` + `parseLevel=3` 被画成 `L3`（还因为 `>= 3` 染成橙色）——
  // 一个「不知道」被画成了「知道且很严重」。
  //
  // 为什么 UNKNOWN 时连 L1 都不显示：`877f76a` 之前 `RealAiGateway.java` 有三条路径
  // 往 `parse_level` 里硬写 `0`/`1`/`0`（`:139`/`:215`/`:386`），与真实 L1 在库里
  // **字节级相同**，没有第三列能区分。V29 的迁移注释明确拒绝「1..5 就当 APPLIED」
  // 的回填，理由正是任何按值显示的方案都会把那批假值包装成「有出处」。
  //
  // 注意 `state === undefined`（字段整格缺失）**不等于** `'UNKNOWN'`：
  // 前者是「接口没告诉我们」（老后端 / 未升级环境），后者是「后端明确说不知道」。
  // 缺失时保持既有行为，否则一次前端发版会让所有未升级后端的环境全站变「未记录」。
  if (state === 'UNKNOWN' || state === 'NOT_APPLICABLE') {
    return null;
  }
  // 只接受 number 与「纯数字字符串」。不能直接 Number(raw)：`Number(true)` 是 1、
  // `Number([3])` 是 3，会把布尔真值当成「命中了 L1」。先把类型挡在门外。
  if (raw == null || raw === '') {
    return null;
  }
  if (typeof raw !== 'number' && typeof raw !== 'string') {
    return null;
  }
  if (typeof raw === 'string' && !/^\s*\d+\s*$/.test(raw)) {
    return null;
  }
  const n = Number(raw);
  if (!Number.isFinite(n) || !Number.isInteger(n)) {
    return null;
  }
  return n >= 1 && n <= 5 ? n : null;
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
  // 三态的唯一出口。**不许再写 `raw.needsHumanConfirm === true`**：那是这一屏唯一
  // 的压平点，把「未留痕」（null）压成「查实不需要」（false），而两者在本屏的处置
  // 正好相反——规格 §7.2.3：`false` 可以沉默，`null` 必须「沉默但可见」。
  // 传整个 raw 而不是单个字段，因为 `needsHumanConfirmState` 比取值更能说明「不知道」
  // （后者是后端 AiThreeState 的 UNKNOWN，前者才是 DECIDED/false）。
  const needsHumanConfirm = resolveHumanConfirm(raw);
  // 解析级别只认 1~5 的**真实整数**。`Number(null)` 是 0、`Number('')` 是 0，
  // 所以不能只靠 `Number.isFinite`——那样后端明确返回 null（我们确实不知道）时
  // 会得到 0，而 L0 在解析链里根本不存在，等于把「不知道」说成「降到了 0 档」。
  // 第二个参数是 `parseLevelState`：状态说 UNKNOWN/NOT_APPLICABLE 时，取值再像
  // 真级别也不显示（`877f76a` 之前那三条硬写路径与真实值字节级相同，无法区分）。
  const parseLevel = toParseLevel(raw.parseLevel, raw.parseLevelState);
  // 级别未知时的诚实说法：不写 L0、不写 L5、更不写区间猜测（如「L4/L5」）。
  // 这里必须带上 state：否则上面已经按 state 归成 null 了，这句却还显示 `L3`，
  // 同一屏两处对同一个级别给出不同答案。
  const parseLevelText = parseLevelLabel(raw.parseLevel, raw.parseLevelState);

  const humanConfirmNote = needsHumanConfirm
    // 级别未知时不许出现数字（详见 PARSE_LEVEL_UNKNOWN_TEXT）。
    // 「需人工核对」这个结论是确定的、级别是不确定的，句子里把两件事分开说。
    ? `本次意见${parseLevel === null
      ? '已被判定为不可信输出（解析级别未记录）'
      : `的解析级别降到 L${parseLevel}（判定为不可信输出）`}：`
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
    parseLevelText,
    humanConfirmBadge: isHumanConfirmRequired(needsHumanConfirm)
      ? `需人工核对 · ${parseLevelText}` : '',
    // null 态的文案与 hint 都由 HUMAN_CONFIRM_TRI_STATE 出（唯一出口），面板只负责渲染。
    humanConfirmUnknownText: needsHumanConfirm === null ? humanConfirmTriText(null).tag : '',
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

/** 读侧（`GET /spec` 的 `preReview`）该被渲染成什么。 */
export type PersistedPreReview =
  /** 没有任何留痕：空态，用户还没评过。 */
  | { kind: 'none' }
  /** 有留痕但没有可用的意见（失败 / 未跑完 / 被跳过）：必须说清为什么。 */
  | {
    kind: 'noOpinion';
    title: string;
    hint: string;
    executionId: number | null;
  }
  /** 有可用意见：走与 POST 回包同一套归一化。 */
  | { kind: 'opinion'; result: PreReviewResult };

/**
 * `GET /spec` 带回的 `preReview` → 该渲染成什么。
 *
 * <p><b>为什么需要这一层</b>：面板以前只认「本次 POST 的回包」。刷新之后回包没了，
 * 面板就回到空态——用户看到的是"没评过"，而库里明明有一条。现在读侧把留痕带回来了，
 * 但它和回包**权威性不同**：可能是一次失败、一次没跑完。</p>
 *
 * <p><b>最容易写错的一处</b>：失败行没有 `score` / `decision`。任何 `?? 0` 之类的兜底
 * 都会把「这次没评出来」渲染成「评了 0 分」——一个明确的差评。所以失败分支<b>不产出
 * `result`</b>，只产出说明。</p>
 */
export function persistedPreReviewOf(raw: unknown): PersistedPreReview {
  if (raw == null || typeof raw !== 'object') {
    return { kind: 'none' };
  }
  const r = raw as Record<string, any>;
  const status = typeof r.execStatus === 'string' ? r.execStatus : '';
  const executionId = Number.isFinite(Number(r.executionId)) ? Number(r.executionId) : null;
  const hasResult = r.score != null || r.decision != null || r.summary != null;

  // 既没有状态也没有结果 → 这不是一条留痕，当空态处理。
  // （`GET /spec` 在没有留痕时给的是 null，但契约要能扛住空对象。）
  if (!status && !hasResult) {
    return { kind: 'none' };
  }

  if (status === 'FAILED') {
    const reason = r.errorMessage ? String(r.errorMessage) : '后端未返回失败原因';
    return {
      kind: 'noOpinion',
      title: '上次预评审失败',
      hint: `${reason}。这一次没有产出意见，不要按"评过"对待；可重新发起一次，`
        + '或到「操作记录 · AI 执行」按 executionId 查这次留痕。',
      executionId,
    };
  }

  if (status === 'PENDING' || status === 'SKIPPED') {
    return {
      kind: 'noOpinion',
      title: status === 'PENDING' ? '上次预评审还没跑完' : '上次预评审被跳过',
      hint: status === 'PENDING'
        ? '留痕显示这次调用尚未结束（进程可能中断）。没有结论可看，请重新发起一次。'
        : '这一步被跳过，所以没有意见。如需意见请重新发起。',
      executionId,
    };
  }

  // 其余状态（SUCCESS / DEGRADED / VALIDATION_FAILED / UNKNOWN）都可能有结果，
  // 交给同一个归一化出口——`UNKNOWN` 尤其不能自己另写一套：它的含义是
  // 「跑成功了但没人判断要不要人看」，三态由 normalizePreReview 统一处理。
  return { kind: 'opinion', result: normalizePreReview(r) };
}

/**
 * `needsHumanConfirm` 三态的唯一出口（文案 + 判定）。
 *
 * <p><b>为什么必须是三态</b>：这个字段原来是 `boolean`，于是 `false` 一个值同时承担了
 * 两件性质相反的事——「解析链查过，判定不需要人工核对」和「压根没有这条判定」。
 * 前者是从事实推出的结论，后者是我们不知道。合并之后界面只能把「不知道」显示成
 * 「不需要」，而「不需要」会让用户直接跳过核对——故障被静默吞掉，且事后查不出来
 * （`docs/product/30-AI留痕字段诚实性口径.md` §1.1 / §1.3）。</p>
 *
 * <p><b>三档各自的含义，不许互相顶替</b>：
 * <ul>
 *   <li>`true` —— 判定需人工核对（L4/L5 降级），必须显示橙色标记，没有它用户不会去勾</li>
 *   <li>`false` —— 查过、结论是不需要。沉默是可以的，因为沉默在这里有证据支撑</li>
 *   <li>`null` —— 不知道（未留痕 / 该有却没有）。<b>不许沉默</b>：沉默就和 `false` 撞了，
 *       必须显示一条灰色的「未留痕」说明，让用户知道这是系统没查着，不是系统说不用管</li>
 * </ul></p>
 *
 * <p>键名用 `'null' | 'false' | 'true'` 而不是 `unknown/not-needed/needed`：
 * 判定结果就是这三种原始取值，直接拿它索引，少一层翻译就少一次翻错的机会。</p>
 */
export const HUMAN_CONFIRM_TRI_STATE: Record<'null' | 'false' | 'true', {
  /** 徽标/标签文案（`false` 态为空串：查实不需要时应该沉默，不是满屏「无需确认」）。 */
  tag: string;
  /** 展开说明，必须能独立看懂为什么是这个结论。 */
  hint: string;
}> = {
  null: {
    tag: '未留痕 · 需人工判断',
    // 注意这一段里一个「无需/不需要」都不能有：它们的字面意思和「不知道」正好相反，
    // 而用户是扫读的，只会看见那几个字。断言 S6c / S12b 守着这条。
    // 「不等于查过判定」这句是为了留住原意——未知既不是「要」，也不是「查过了说不要」。
    hint: '本次执行没有留下「是否需人工确认」这条判定（未留痕），不等于查过判定；'
      + '请按需要人工核对对待。',
  },
  false: {
    tag: '无需人工确认',
    hint: '解析链查过这条产物，判定为结构完整，无需人工核对。',
  },
  true: {
    tag: '需人工确认',
    hint: '解析链判定这条产物存在字段缺失或错位风险，需人工核对后才能当作结果沿用。',
  },
};

/** 三态取值（`true` 需人工 / `false` 查实不需要 / `null` 未留痕不知道）。 */
export type HumanConfirmTri = boolean | null;

/** 三态取值 → 查表用的字符串键（`'true'` / `'false'` / `'null'`）。 */
function triKey(tri: HumanConfirmTri): 'null' | 'false' | 'true' {
  if (tri === true) {
    return 'true';
  }
  return tri === false ? 'false' : 'null';
}

/** 留痕行上与本判定相关的两个字段（`AiExecutionVO` 的子集，便于纯函数测试）。 */
export interface HumanConfirmSource {
  needsHumanConfirm?: boolean | null;
  /** `APPLIED` / `NOT_APPLICABLE` / `UNKNOWN` / `DECIDED`（后端 `AiThreeState`）。 */
  needsHumanConfirmState?: string | null;
}

/**
 * 把留痕行上的原始两字段归一成三态，**不补默认值**。
 *
 * <p>规则按「状态位优先」：
 * <ol>
 *   <li>`NOT_APPLICABLE` → `false`。这条路径结构上就没有解析链（如 ① 需求评审），
 *       「不需要」是从事实推出来的，产品口径 §1.3 明写这一格为正确结论，不能改成「未知」</li>
 *   <li>`UNKNOWN` → `null`。该产生却没采到，正是要暴露的那一格；<b>绝不许归 false</b>，
 *       那等于替系统默认放行</li>
 *   <li>其余按取值：`true`/`false` 原样透出；缺失或非布尔 → `null`</li>
 * </ol></p>
 *
 * <p>刻意不写成 `Boolean(x)` 或 `x ?? false`：`Boolean(null)` 恰好是 `false`，
 * 这类「凑巧合法」的默认值是产品口径 §1.2 点名的头号陷阱。</p>
 */
export function resolveHumanConfirm(
  source: HumanConfirmSource | boolean | null | undefined,
): HumanConfirmTri {
  // 已经归一过的三态（渲染层从 prop 接到的就是这个）原样返回，不再过一遍对象分支：
  // 调用点写 resolveHumanConfirm(needsHumanConfirm) 时不该被当成「缺字段」而落成 null。
  if (source === true || source === false || source === null || source === undefined) {
    return source === false ? false : (source === true ? true : null);
  }
  if (!source) {
    return null;
  }
  const state = typeof source.needsHumanConfirmState === 'string'
    ? source.needsHumanConfirmState.toUpperCase()
    : null;
  if (state === 'NOT_APPLICABLE') {
    return false;
  }
  if (state === 'UNKNOWN') {
    return null;
  }
  const value = source.needsHumanConfirm;
  if (value === true) {
    return true;
  }
  if (value === false) {
    return false;
  }
  // 字段缺失、null、或后端给了个非布尔值：一律「不知道」，不猜
  return null;
}

/**
 * 「需人工确认」这一档的**具名出口**（三态里只有 `true` 有意义的那一支）。
 *
 * <p><b>压平 ≠ 二元</b>——判据是这个字段的三态在该位置<b>是否承载不同语义</b>：
 * <ul>
 *   <li>三态在该位置<b>都要有不同结果</b>（徽标显示哪一句、Alert 走哪一条）→
 *       二元就是压平，必须三档显式分派</li>
 *   <li>三态在该位置<b>只有一个值有意义</b>（例如 409 提示只在 `true` 时成立、
 *       `false`/`null` 说这句话都是错的）→ <b>二元是正解</b>，硬写三档反而错</li>
 * </ul>
 * 这一条同一天里被从两个方向判错过（一次把只该有 `true` 的说明句算成压平点，
 * 一次把这里的二元判成漏了三态），所以写进代码，读完不用再猜上一次的结论。</p>
 *
 * <p>为什么不直接写 `tri === true`：`needsHumanConfirm` 在数据层出现 `=== true`
 * 的地方越少越好——每一处都是「把三态当二态用」的机会。收进具名函数后，
 * 全文件只剩这里（和 `resolveHumanConfirm` 内部的取值归一）会碰到布尔比较，
 * 契约 S15 逐行守着这条边界。</p>
 *
 * @param tri 已归一的三态（或原始取值，内部会再归一一次，调用点不必自行处理）
 * @returns 只有该产物判定为「需人工核对」时才 `true`；`false`/`null` 一律 `false`
 */
export function isHumanConfirmRequired(tri: HumanConfirmTri): boolean {
  return resolveHumanConfirm(tri) === true;
}

/** 取三态对应文案（漏传按 `null`，即「不知道」——两边都不站）。 */
export function humanConfirmTriText(tri: HumanConfirmTri): { tag: string; hint: string } {  return HUMAN_CONFIRM_TRI_STATE[triKey(tri)] || HUMAN_CONFIRM_TRI_STATE.null;
}
