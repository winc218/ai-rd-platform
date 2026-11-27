/**
 * ⑧ 验收核验（AC 验收依据 + 前置门禁）前端「决定显示什么」的**纯函数**集合。
 *
 * <h3>为什么单独一个文件（而不是写在组件里）</h3>
 * <p>本仓 `frontend` 没有任何测试框架（零 vitest / 零 jsdom），组件里的判断等于没有断言。
 * 上一轮（v1.4 看板）的做法是把"决定显示什么字符串"收口成纯函数，用零依赖 Node 脚本
 * 编译后直接调用（`scripts/verify-insights-format.mjs`）。本文件沿用同一套路：
 * `scripts/acceptance-gate-contract.test.mjs` 会把这些函数编译成 ESM 后逐条断言。</p>
 *
 * <h3>这里**不产生任何中文状态文案**</h3>
 * <p>AC 六态标签（`acceptanceStateLabel`）、依据四态标签与整句（`stateLabel` /
 * `stateStatement`）、待办原因（`pendingReason`）、依据类型名（`kindLabel`）、
 * 事实记录标识（`factLabel`）**全部由服务端下发**，本文件只做三件事：</p>
 * <ol>
 *   <li><b>切行</b>：把 409 的多行整句按 {@code \n} 切成行（顺序与内容一字不动）；</li>
 *   <li><b>配色</b>：把依据四态映射成一个视觉档位（颜色 + 图标），不产生文案；</li>
 *   <li><b>计数</b>：把服务端已判定好的状态聚合成几个数（口径见下方恒等式）。</li>
 * </ol>
 *
 * <h3>计数为什么不是"另算一遍口径"</h3>
 * <p>依赖的输入是服务端**已经判定好的** {@code acceptanceState}（`AcAcceptanceStates.classify`
 * 的产物）。这里只做"哪些态算满足"的聚合，且聚合规则与设计 §4.2 的恒等式逐条对应：</p>
 * <pre>
 *   已勾选   = C + D + E + F      （口令义：acceptedAt != null，比门禁满足宽）
 *   门禁满足 = C + D              （`gateSatisfied`，设计 §3.1）
 *   待重新验收 = E + F            （`blockingByPriorAccept`，PRD 禁令 2 合并成一个数）
 *   待补     = A + B
 *   total    = A + B + C + D + E + F
 * </pre>
 * <p><b>「已勾选」与「门禁满足」永不相等、也不该相等</b>（PRD §4.4.2 第 6 项 / A10）：
 * 差集恰是 E+F。任何"把这两个数修成相等"的改动都是把门禁改没了。</p>
 */

/** 依据四态的视觉档位（只有颜色/图标，不含文案）。 */
export type BasisTone = 'matched' | 'changed' | 'vanished' | 'manual';

/** AC 六态中"满足门禁"的两个（设计 §3.1：只有 C/D 为 true）。 */
export const GATE_SATISFIED_STATES: readonly string[] = [
  'C_ACCEPTED_WITH_BASIS',
  'D_ACCEPTED_EXEMPT',
];

/**
 * "验收过、但需重新验收"的两个（E = 核验关闭期完成，F = 机制启用前完成）。
 *
 * <p>内部计数分开（PRD 禁令 2），**给用户只给一个合并数**
 * （`blockingByPriorAccept`）——两者要做的事完全相同：重新验收。</p>
 */
export const PRIOR_ACCEPT_STATES: readonly string[] = [
  'E_ACCEPTED_GATE_OFF',
  'F_ACCEPTED_BEFORE_MECHANISM',
];

/** 从未验收过的两个（待补）。 */
export const PENDING_STATES: readonly string[] = [
  'A_NOT_CLARIFIED',
  'B_CLARIFIED_NOT_ACCEPTED',
];

/**
 * 依据四态 → 视觉档位。
 *
 * <p><b>四档必须互不相同</b>：人工声明那档要灰、且必须与"平台能回查"那档在**视觉上分得开**
 * （PRD §0.3：一类是平台能点开回查的，一类是平台只能转述人说的话）。</p>
 *
 * <p><b>当前 UI 走不到 `changed` 档</b>（两类事实表都是只追加不可改，设计 §3.2 末段 /
 * §8.3）。保留映射是为了识别"将来某张事实表变成可变表"的数据，但组件里**没有**任何
 * 针对该档的额外提示分支，也不会出现"依据已变更"这类主动提示。</p>
 *
 * @param state 服务端下发的 `bases[].state`（四态枚举名）
 * @return 视觉档位；未知值按"记录已不存在"处理（宁可显示更保守的视觉，也不冒充可回查）
 */
export function basisTone(state: string | null | undefined): BasisTone {
  switch (state) {
    case 'MANUAL_STATEMENT':
      return 'manual';
    case 'FACT_MATCHED':
      return 'matched';
    case 'FACT_CHANGED':
      return 'changed';
    case 'FACT_VANISHED':
      return 'vanished';
    default:
      return 'vanished';
  }
}

/**
 * 把服务端下发的多行 409 整句按 `\n` 切成行（**唯一允许的处理方式**）。
 *
 * <p><b>为什么一个字都不许改</b>（设计 §6 硬约束 4 / PRD §4.4.2）：七项的顺序、项数与
 * 每项归属是被判据钉死的（① 只管识别需求、行内零条数；② 独立成行；④ 不含数字；
 * 附注不占编号）。前端一旦加前缀、重排、或把某行拆成"标题 + 详情"，服务端那套判据就白做了。</p>
 *
 * <p>实现只做两件事：按 `\n` 切分、丢掉末尾的空行（服务端文案不以换行结尾，末尾空行只可能
 * 来自传输层），<b>不做 trim、不做合并、不补序号</b>。</p>
 *
 * @param raw 服务端 `message` 原文
 * @return 逐行文本（顺序与内容与入参一致）；空输入返回空数组
 */
export function formatGateMessage(raw: string | null | undefined): string[] {
  if (raw == null) {
    return [];
  }
  const text = String(raw);
  if (text.trim() === '') {
    return [];
  }
  const lines = text.split('\n');
  while (lines.length > 0 && lines[lines.length - 1].trim() === '') {
    lines.pop();
  }
  return lines;
}

/**
 * ⑧ 卡片是否渲染。
 *
 * <p><b>关闭态完全不渲染，不是渲染成空壳</b>（lead 约束 2）：关闭态 `/acs` 只有 12 键、
 * `/acceptance-summary` 直接 404，此时任何"验收状态：—"之类的占位都是**给关闭态新增了展示**，
 * 破坏零漂移。</p>
 *
 * @param gateEnabled 开关是否开启（`acceptance-summary.gateEnabled`；404 时为 null/undefined）
 * @param blocking    阻断条数（只有开关开启时才有意义）
 * @return true = 挂卡片
 */
export function isGateCardVisible(
  gateEnabled: boolean | null | undefined,
  blocking: number,
): boolean {
  if (gateEnabled !== true) {
    return false;
  }
  // 开关开启时卡片**总是**显示（`blocking === 0` 时要能看到"允许确认"与各项计数）；
  // 入参 blocking 只用于排除"开关不明 / 数据未到"的中间态。
  return typeof blocking === 'number' && blocking >= 0;
}

/** 一个 AC 列表片段的聚合结果（口径见文件头恒等式）。 */
export interface AcStateCounts {
  /** AC 总数（= A+B+C+D+E+F，与既有 `acTotal` 同源同值）。 */
  total: number;
  /** 已勾选（`acceptedAt != null`，= C+D+E+F）。 */
  accepted: number;
  /** 门禁满足（= C+D）。 */
  gateSatisfied: number;
  /** 待重新验收（= E+F）。 */
  prior: number;
  /** 待补（= A+B）。 */
  pending: number;
  /** 不满足门禁的合计（= A+B+E+F+其它护栏态）。 */
  blocking: number;
}

/**
 * 聚合一批 `GET /user-stories/{id}/acs` 的元素（**故事级**口径，供迭代详情 AC 抽屉）。
 *
 * <p>为什么不直接读 `acceptance-summary`：那是**需求级**汇总，而迭代详情那一行说的是
 * "这个故事的 AC"（PRD AC22 的判据是"某故事 10 条 AC，其中 C3 D1 E1 F1"）。
 * 需求详情用服务端的 `counts` / `blockingByPriorAccept`，两页的**口径同源**（都是
 * 服务端逐条 `classify` 的产物），只是聚合粒度不同。</p>
 *
 * <p>关闭态（元素上**没有** `acceptanceState`）返回全 0 且 `blocking = 0`，
 * 调用方据此不渲染任何拆分——关闭态一个字节都不许变。</p>
 *
 * @param acs `/acs` 响应元素（开启态含 `acceptanceState`）
 */
export function countAcStates(acs: ReadonlyArray<Record<string, any>> | null | undefined): AcStateCounts {
  const list = Array.isArray(acs) ? acs : [];
  const result: AcStateCounts = {
    total: list.length,
    accepted: 0,
    gateSatisfied: 0,
    prior: 0,
    pending: 0,
    blocking: 0,
  };
  for (const ac of list) {
    if (ac == null) {
      continue;
    }
    const state = ac.acceptanceState as string | null | undefined;
    if (ac.acceptedAt != null) {
      result.accepted += 1;
    }
    if (state != null && GATE_SATISFIED_STATES.includes(state)) {
      result.gateSatisfied += 1;
    } else if (state != null && PRIOR_ACCEPT_STATES.includes(state)) {
      result.prior += 1;
      result.blocking += 1;
    } else if (state != null && PENDING_STATES.includes(state)) {
      result.pending += 1;
      result.blocking += 1;
    } else if (state != null) {
      // 护栏态（数据异常）：不满足门禁，但既不算"待补"也不算"需重新验收"
      result.blocking += 1;
    }
  }
  return result;
}

/** 需求级汇总里要摆上屏的那几个数（缺字段时的兜底口径也在这里，只有一处）。 */
export interface GateNumbers {
  total: number;
  accepted: number;
  gateSatisfied: number;
  prior: number;
  /** C 态里的"系统可回查"条数（`cBasisSplit.factual`）。 */
  factual: number;
  /** C 态里的"人工声明"条数（`cBasisSplit.manual`）。 */
  manual: number;
  blocking: number;
  storiesWithoutAc: number;
}

/**
 * 从 `acceptance-summary` 取出要展示的数。
 *
 * <p><b>为什么要有兜底</b>：`gateSatisfiedCount` 在服务端汇总里是可由 `counts[C]+counts[D]`
 * 唯一确定的派生量。字段在时**优先用字段**（单一真值），缺字段时按恒等式推导，
 * 而不是显示「—」（那会让"门禁满足"看起来像不可知）。推导只发生在这一个函数里。</p>
 *
 * @param summary `/requirements/{id}/acceptance-summary` 的 `data`（可为 null）
 */
export function gateNumbers(summary: Record<string, any> | null | undefined): GateNumbers {
  const s = summary || {};
  const counts: Record<string, number> = s.counts || {};
  const split: Record<string, number> = s.cBasisSplit || {};
  const num = (v: any): number => (typeof v === 'number' && Number.isFinite(v) ? v : 0);
  const c = num(counts.C_ACCEPTED_WITH_BASIS);
  const d = num(counts.D_ACCEPTED_EXEMPT);
  const derivedSatisfied = c + d;
  const blockingList: any[] = Array.isArray(s.blocking) ? s.blocking : [];
  return {
    total: num(s.total),
    accepted: num(s.accepted),
    gateSatisfied: typeof s.gateSatisfiedCount === 'number'
      ? num(s.gateSatisfiedCount)
      : derivedSatisfied,
    prior: num(s.blockingByPriorAccept),
    factual: num(split.factual),
    manual: num(split.manual),
    blocking: typeof s.blockingCount === 'number' ? num(s.blockingCount) : blockingList.length,
    storiesWithoutAc: num(s.storiesWithoutAc),
  };
}

/**
 * 判断一个 409 是不是 ⑧ 前置门禁抛的（而不是"需人工核对"或其它 409）。
 *
 * <p><b>只看首行序号，不匹配任何文案片段</b>：把「本核验启用之前」「旧验收记录会保留」
 * 之类的片段写进 `.tsx` 会与后端各自演化（PRD §4.4.2 文案归属硬要求）。
 * 服务端七项文案的首字符固定是 `①`（`buildGateMessage` 的第一项），识别它即可。</p>
 *
 * @param status HTTP 状态码
 * @param message 服务端 `message` 原文
 */
export function isGateConflict(status: number | null | undefined, message: unknown): boolean {
  if (status !== 409) {
    return false;
  }
  return /^\s*①/.test(String(message == null ? '' : message));
}

/**
 * 从 ④ 版本清单里推出"上一版"的版本号（UI 的「上一版 v{N}」必须带版本号，设计 §8.6）。
 *
 * <p>口径与 `AcceptanceQueryService` 的判定一致：当前版 = `active` 里**最小**版本号
 * （回滚后 active 可能不是最大号），上一版 = 小于当前版的历史版里**最大**的那个。
 * 判定**不读时间戳**（A5），也不猜。</p>
 *
 * @param versions `GET /requirements/{id}/feature-versions` 的 `data`
 * @return 有上一版时返回其版本号，否则 null（`null` 时 UI **不得**出现"上一版"这种没有指代的词）
 */
export function previousVersionOf(
  versions: ReadonlyArray<{ version?: number | null; active?: boolean | null }> | null | undefined,
): number | null {
  const list = Array.isArray(versions) ? versions : [];
  const numbers = list
    .map((v) => (v && typeof v.version === 'number' ? v.version : null))
    .filter((v): v is number => v != null);
  if (numbers.length === 0) {
    return null;
  }
  const activeNumbers = list
    .filter((v) => v && v.active === true && typeof v.version === 'number')
    .map((v) => Number(v.version));
  const current = activeNumbers.length > 0 ? Math.min(...activeNumbers) : Math.min(...numbers);
  const previous = numbers.filter((v) => v < current);
  return previous.length > 0 ? Math.max(...previous) : null;
}
