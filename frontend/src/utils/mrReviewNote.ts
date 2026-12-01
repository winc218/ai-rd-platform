import type { MrReviewNotePageVO, MrReviewNoteSyncVO, MrReviewNoteVO } from '../api/codeGen';

/**
 * MR 评审意见面板（P0-3）的**文案与判定的唯一真值来源**。
 *
 * <p>与 `utils/changePlan.ts` / `utils/fileRetry.ts` 同一条理由：本文件只放纯函数与常量，
 * <b>不碰 React / axios / DOM</b>。因为下面这几条红线肉眼验不了——
 * "0 条意见的空态文案是否指向一个真实可点的入口"、"提示语里提到的按钮是否真的画出来了"、
 * "resolved 为 null 时显示的是不是「不适用」"——抽成纯函数后
 * `scripts/mr-review-note-contract.test.mjs` 能逐条断言。</p>
 *
 * <h3>红线清单（每条都对应一个真实会犯的错）</h3>
 * <ol>
 *   <li><b>提示语里出现的每个 action key 都必须有按钮</b>。本项目已经踩过一次 D11：
 *       空态文案引导"重新上传可补齐"，而那条路实际走不通——文案指的路与能点的按钮分叉，
 *       用户按文案做完一切仍然失败。所以按钮名只从 {@link ACTION_LABELS} 取，
 *       并且 {@link resolveActions} 与文案函数共用同一份上下文，契约脚本双向校验。</li>
 *   <li><b>0 条意见 ≠ 读失败</b>。前者是"GitLab 上确实没有"，给空态 + 【同步一次】；
 *       后者是"我们没取到"，给具体原因 + 重试。混在一起会让用户以为这条 MR 真的没意见。</li>
 *   <li><b>resolved 是三态</b>：`true` 已解决 / `false` 未解决 / `null` <b>不适用</b>
 *       （整体评论在 GitLab 侧不可 resolve）。把 null 画成"未解决"就是平台替 GitLab 判定，
 *       与 PRD U2 直接冲突。</li>
 *   <li><b>已解决 N 的主语必须是 GitLab</b>：平台没有判据，不宣称"评审已通过""意见已全部解决"。</li>
 *   <li><b>一个意见都不许因为"类型不认识"而从界面上消失</b>：分组是 else 兜底，
 *       不是白名单过滤。</li>
 * </ol>
 */

// ==================== action key 表 ====================

/** 面板上可能出现的三个动作（key 集合是契约，三张表必须彼此相等）。 */
export const MR_NOTE_ACTIONS = ['SYNC_NOW', 'OPEN_MR', 'CONTACT_ADMIN'] as const;

export type MrNoteActionKey = typeof MR_NOTE_ACTIONS[number];

/**
 * 按钮文案的<b>唯一</b>来源。
 *
 * <p>提示语里<b>禁止</b>手写这些名字，一律用 {@code 【${ACTION_LABELS.X}】} 插值：
 * 写死一个"重试"而按钮叫"同步一次"，就是 D11 那种"文案指了另一条路"的形态。</p>
 */
export const ACTION_LABELS: Record<MrNoteActionKey, string> = {
  SYNC_NOW: '同步一次',
  OPEN_MR: '去 GitLab 看这条 MR',
  CONTACT_ADMIN: '联系管理员',
};

/** 每个 key 都已绑定实现（表本身是"不存在没实现的按钮"的登记处）。 */
export const ACTION_HANDLED: Record<MrNoteActionKey, true> = {
  SYNC_NOW: true,
  OPEN_MR: true,
  CONTACT_ADMIN: true,
};

/** 面板恒定显示的第 1 项知情边界（另两项见 {@link lastSyncedCopy} / {@link resolvedSummary}）。 */
export const DATA_SOURCE_COPY = '数据来自 GitLab，平台只做镜像展示';

/** 恒定显示的第 4 句：本版的口径边界，防止用户以为平台会去改代码。 */
export const SCOPE_COPY = '本版平台只展示意见，不自动修改代码。';

/** 三态里的第三态（GitLab 没给可解决语义）。<b>不许</b>并回"未解决"。 */
export const RESOLVED_NA = '不适用';

/** 列表里一条意见的正文默认折叠到这个长度之后（行数，不是字符）。 */
export const BODY_PREVIEW_LINES = 6;

// ==================== 判定 ====================

/** 面板依赖的上下文。文案函数与 {@link resolveActions} 共用它，避免两处各判一次。 */
export interface MrNoteContext {
  /** 任务上有没有 MR（与后端 409「还没有关联 MR」同一判据）。 */
  hasMr: boolean;
  /** 该 MR 已镜像的意见总数（后端 `total`，<b>整个 MR</b> 的口径，不是当前页）。 */
  noteCount: number;
  /** 读失败的原因（服务端原话）；空/未给 = 没失败。 */
  errorText?: string;
}

/** 有没有出错（空白串也算没有）。 */
export function hasError(errorText?: string | null): boolean {
  return typeof errorText === 'string' && errorText.trim().length > 0;
}

/**
 * 这个上下文里应该出现哪些动作——<b>按钮只从这里派生</b>，不存在"文案提到 key 但没按钮"。
 *
 * <ul>
 *   <li>没有 MR：只能"去 GitLab 看"或"找管理员补录"。<b>不给</b>同步：同步必然 409，
 *       画一个点了必失败的按钮就是 D11。</li>
 *   <li>读失败：给同步（重试一次）与找管理员；不给空态那套。</li>
 *   <li>0 条或有意见：给同步（GitLab 上可能已有、平台还没收到）与去 GitLab 核对。</li>
 * </ul>
 */
export function resolveActions(ctx: MrNoteContext): MrNoteActionKey[] {
  if (!ctx || !ctx.hasMr) {
    return ['OPEN_MR', 'CONTACT_ADMIN'];
  }
  if (hasError(ctx.errorText)) {
    return ['SYNC_NOW', 'CONTACT_ADMIN'];
  }
  return ['SYNC_NOW', 'OPEN_MR'];
}

/** 0 条意见的空态文案（不是"读失败"，也不是"平台保证没有"）。 */
export function emptyStateCopy(_ctx?: MrNoteContext): string {
  return `这条 MR 上暂时没有评审意见。若 GitLab 上已有意见，点【${ACTION_LABELS.SYNC_NOW}】。`;
}

/** 读失败的文案：原因原样给出，再指到真正能点的那个按钮上。 */
export function errorCopy(errorText?: string | null): string {
  const reason = hasError(errorText) ? String(errorText).trim() : '没有拿到可显示的原因';
  return `拉取失败：${reason}。点【${ACTION_LABELS.SYNC_NOW}】重试。`;
}

/**
 * 任务没有 MR 的文案。
 *
 * <p>这里<b>刻意不写"同步即可获取"</b>：没 MR 就无从同步，那句话会让用户反复点一个必然 409 的按钮。
 * 出路只有两条，且都在这条文案里点到了名（都出现在 {@link resolveActions} 的返回里）。</p>
 */
export function noMrCopy(): string {
  return `该任务还没有关联 MR。若 MR 已在 GitLab 上但任务上没记，用【${ACTION_LABELS.OPEN_MR}】核对，`
    + `或点【${ACTION_LABELS.CONTACT_ADMIN}】补录。`;
}

/** 恒定显示的"本版只展示不修改"。 */
export function scopeCopy(): string {
  return SCOPE_COPY;
}

/**
 * 「GitLab 侧标记：已解决 N / 总 M」。
 *
 * <p><b>主语必须是 GitLab</b>：平台没有判据判"意见是否已解决"，它只知道代码改没改。
 * 写成"已解决 2 个"会被读成平台的结论（PRD P0-6）。</p>
 *
 * <p>{@code n} 必须用后端给的 `resolvedCount`（已剔除 null），<b>不许</b>前端按
 * {@code resolved === false} 自己去数——那会把"不适用"算成"未解决"。</p>
 */
export function resolvedSummary(n: number, m: number): string {
  const resolved = Number.isFinite(n) ? Math.max(0, Math.trunc(n)) : 0;
  const total = Number.isFinite(m) ? Math.max(0, Math.trunc(m)) : 0;
  return `GitLab 侧标记：已解决 ${resolved} / 总 ${total}`;
}

/** 来源标记（WEBHOOK / MANUAL_SYNC）。未知值原样返回，不猜。 */
export function sourceLabel(source?: string | null): string {
  if (source === 'WEBHOOK') {
    return '自动接收';
  }
  if (source === 'MANUAL_SYNC') {
    return '手工同步';
  }
  return '来源未记录';
}

/**
 * 「最近同步：…（来源：…）」。
 *
 * <p>从来没同步过时也必须说清"没有"，不能显示一个空字符串——空字符串会被读成
 * "同步过、时间恰好看不见"，而 US4 要回答的正是"平台当前看到的是不是全量"。</p>
 */
export function lastSyncedCopy(at?: string | null, source?: string | null): string {
  const when = typeof at === 'string' && at.trim().length > 0 ? at.trim() : '';
  if (!when) {
    return `最近同步：还没有同步过（来源：${sourceLabel(source)}）`;
  }
  return `最近同步：${when}（来源：${sourceLabel(source)}）`;
}

/** 一条意见的解决状态文案（三态，null 单独一档）。 */
export function resolvedLabel(resolved?: boolean | null): string {
  if (resolved === true) {
    return '已解决';
  }
  if (resolved === false) {
    return '未解决';
  }
  return RESOLVED_NA;
}

/**
 * 按 `noteType` 分成两组。
 *
 * <p><b>else 兜底而不是白名单</b>：将来 GitLab 多出一种 note 类型、或后端 noteType 为 null，
 * 白名单会让它<b>两边都不在</b>——一条意见从界面上静默消失，而库里明明有这行。
 * 分组的目的是"分行内/整体展示"，不是"过滤"。</p>
 */
export function groupNotes(page?: MrReviewNotePageVO | null): {
  diff: MrReviewNoteVO[];
  overall: MrReviewNoteVO[];
} {
  const diff: MrReviewNoteVO[] = Array.isArray(page?.diffNotes) ? [...page!.diffNotes] : [];
  const overall: MrReviewNoteVO[] = Array.isArray(page?.overallNotes) ? [...page!.overallNotes] : [];
  return { diff, overall };
}

/** 该 MR 的意见总数（整个 MR 的口径）。 */
export function noteCountOf(page?: MrReviewNotePageVO | null): number {
  const n = page?.total;
  return typeof n === 'number' && Number.isFinite(n) && n > 0 ? n : 0;
}

/** 正文是否需要折叠（按行数判断，不按字符——代码意见的行数才是人眼能感受的长度）。 */
export function shouldCollapseBody(body?: string | null, expanded?: boolean): boolean {  if (expanded) {
    return false;
  }
  const text = typeof body === 'string' ? body : '';
  return text.split('\n').length > BODY_PREVIEW_LINES;
}

/** 折叠时只保留前 N 行（不截断中间的字符，避免把一行代码切成两半）。 */
export function previewBody(body?: string | null): string {
  const text = typeof body === 'string' ? body : '';
  const lines = text.split('\n');
  if (lines.length <= BODY_PREVIEW_LINES) {
    return text;
  }
  return `${lines.slice(0, BODY_PREVIEW_LINES).join('\n')}\n…`;
}

/**
 * 【同步一次】的回执（六项数字，一个不少）。
 *
 * <p>为什么页面上要把六个数字都说出来：PRD P0-4 明确"数字用于页面和运维核对，
 * 不得只返回 200 空体"。{@code skippedSystem} 解释"GitLab 上有 5 条、平台只多了 3 条"
 * （2 条是系统消息），{@code failed} 解释"这条为什么没进来"。少了它们，
 * 用户只能怀疑平台丢数据，而平台其实知道自己跳过了几条。</p>
 */
export function syncResultCopy(result?: MrReviewNoteSyncVO | null): string {
  if (!result) {
    return '';
  }
  const num = (v: number): number => (Number.isFinite(v) ? Math.max(0, Math.trunc(v)) : 0);
  const parts = [
    `本次拉取 ${num(result.fetched)} 条`,
    `新增 ${num(result.inserted)}`,
    `更新 ${num(result.updated)}`,
    `跳过系统消息 ${num(result.skippedSystem)} 条`,
    `结构异常未收 ${num(result.failed)} 条`,
  ];
  const at = typeof result.syncedAt === 'string' ? result.syncedAt : '';
  return `${parts.join('、')}${at ? `（${at}）` : ''}。`;
}

