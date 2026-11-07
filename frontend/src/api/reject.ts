/**
 * 打回流程改造 · 前端接口契约与展示元数据（对应 `docs/system_design.md` §三）。
 *
 * <p>本文件只放**类型 + 常量 + 映射表**，不放任何请求实现——请求统一收敛在
 * `./index.ts` 的 `requirementApi / submitTestApi / storyApi` 分组里，保持
 * 「单一 API 入口」的既有约定。</p>
 *
 * <p>契约偏差容忍：后端 T02/T03 与本模块并行开发，所有新字段一律声明为可选
 * （`?` / `| null`），前端在字段缺失时降级展示而不是抛错。</p>
 */

// =====================================================================
// 1. 枚举（与后端 RejectTarget / EscalationLevel / GenerationState 对齐）
// =====================================================================

/** 打回去向（§3.1 合法矩阵）。 */
export type RejectTarget =
  | 'REGENERATE'
  | 'BACK_TO_PREV'
  | 'MANUAL_EDIT'
  | 'RETEST_ALL'
  | 'RETEST_STORY';

/** ⑫提测 / ⑬UAT 退回去向（§3.6）。 */
export type RejectTo = 'STORY_REWORK' | 'BACK_TO_SPEC_GEN';

/** 升级级别：第 2 次起 WARN，第 3 次起 FORCED_MANUAL（附录 B）。 */
export type EscalationLevel = 'NONE' | 'WARN' | 'FORCED_MANUAL';

/** 生成任务状态机：PENDING → RUNNING → SUCCESS | FAILED（附录 A 第 9 条）。 */
export type GenerationState = 'PENDING' | 'RUNNING' | 'SUCCESS' | 'FAILED';

/** 生成触发类型。 */
export type GenerationTrigger =
  | 'AUTO_ADVANCE'
  | 'REJECT_REGENERATE'
  | 'REJECT_RETEST'
  | 'MANUAL_RETRY';

/** 打回/生成接口使用的阶段键（与 `StageConfirmService` 一致，非 MergedStageEnum 名）。 */
export type RejectStageKey = 'REQ_REVIEW' | 'SPEC_REVIEW' | 'FEATURE_STORY' | 'TEST_REPORT';

/** 连续打回上限（附录 B：`app.stage-reject.max-rounds` 默认 3）。 */
export const MAX_REJECT_ROUNDS = 3;

// =====================================================================
// 2. 请求/响应类型（逐条对照 §3.1 ~ §3.6）
// =====================================================================

/** §3.1 打回入参。 */
export interface RejectRequest {
  /** 打回原因，必填非空。 */
  reason: string;
  /** 去向；缺省时后端按阶段默认值推导。 */
  rejectTarget?: RejectTarget;
  /** 显式目标阶段（MANUAL_EDIT / BACK_TO_PREV 时可选，服务端可自行推导）。 */
  targetStage?: string | null;
  /** 仅 TEST_REPORT + RETEST_STORY 必填。 */
  retestStoryIds?: number[];
}

/** §3.1 打回出参。 */
export interface RejectResponse {
  requirementId: number;
  status: string;
  statusLabel?: string | null;
  rejectRecordId?: number | null;
  /** 本次打回在该 stage 内的序号（第几次打回）。 */
  rejectSeq?: number | null;
  escalationLevel?: EscalationLevel | null;
  generationTaskId?: number | null;
  generationState?: GenerationState | null;
  submitterNotifiedRoles?: string[] | null;
}

/** §3.2 打回/确认记录（时间线单条）。 */
export interface StageApprovalRecord {
  id: number;
  stage: string;
  stageLabel?: string | null;
  /** REJECT / APPROVE / ROLLBACK（历史行可能是其它值）。 */
  action: string;
  rejectTarget?: RejectTarget | null;
  targetStage?: string | null;
  rejectSeq?: number | null;
  escalationLevel?: EscalationLevel | null;
  operatorId?: number | null;
  operatorName?: string | null;
  operatorRole?: string | null;
  operateTime?: string | null;
  comment?: string | null;
  generationTaskId?: number | null;
  generationState?: GenerationState | null;
  artifactVersion?: number | null;
  revisionNote?: string | null;
  respondedAt?: string | null;
}

/** §3.3 生成任务视图。 */
export interface GenerationTaskVO {
  id: number;
  stage: string;
  triggerType?: GenerationTrigger | null;
  state: GenerationState;
  reason?: string | null;
  revisionNote?: string | null;
  versionFrom?: number | null;
  versionTo?: number | null;
  startedAt?: string | null;
  finishedAt?: string | null;
  errorMessage?: string | null;
  progressText?: string | null;
}

/** §3.3 生成状态（轮询数据源）。 */
export interface GenerationStatusVO {
  requirementId: number;
  status: string;
  statusLabel?: string | null;
  running: boolean;
  task: GenerationTaskVO | null;
  /** 服务端下发的下一次轮询间隔（ms）；缺失时前端用默认值。 */
  pollAfterMs?: number | null;
}

/** §3.4 重试出参。 */
export interface GenerationRetryResponse {
  generationTaskId?: number | null;
  state?: GenerationState | null;
}

/** §3.5 ④ 版本清单单项。 */
export interface FeatureVersionVO {
  version: number;
  active: boolean;
  featureCount?: number | null;
  storyCount?: number | null;
  acTotal?: number | null;
  acClarified?: number | null;
  generationTaskId?: number | null;
  revisionNote?: string | null;
  createdAt?: string | null;
  supersededAt?: string | null;
}

/** §3.5 回滚出参。 */
export interface FeatureVersionRollbackResponse {
  activeVersion?: number | null;
  auditLogId?: number | null;
}

/** §3.5 特性/故事视图上新增的版本化字段（旧接口向后兼容，全部可选）。 */
export interface VersionedArtifactFields {
  version?: number | null;
  active?: boolean | null;
  carryKey?: string | null;
  supersededAt?: string | null;
  generationTaskId?: number | null;
}

/** §3.6 ⑫提测退回 / ⑬UAT 退回入参（4 个接口一致）。 */
export interface PhaseRejectRequest {
  reason: string;
  /** 缺省 STORY_REWORK（故事返工，需求状态不变）。 */
  rejectTo?: RejectTo;
  /** 可选：指定不合格故事。 */
  storyIds?: number[];
}

/** §3.6 退回出参。 */
export interface PhaseRejectResponse {
  featureId?: number | null;
  requirementId?: number | null;
  submitTestStatus?: string | null;
  submitTestStatusLabel?: string | null;
  uatStatus?: string | null;
  uatStatusLabel?: string | null;
  rejectRound?: number | null;
  requirementStatus?: string | null;
  generationTaskId?: number | null;
  todosCreatedForRoles?: string[] | null;
}

// =====================================================================
// 3. 展示元数据（文案、颜色、阶段 × 去向矩阵）
// =====================================================================

/** 去向文案。注意：**不写「内容已按意见重写」**（附录 A 第 13 条 Mock 诚实纪律）。 */
export const REJECT_TARGET_LABEL: Record<RejectTarget, string> = {
  REGENERATE: '按意见重新生成',
  BACK_TO_PREV: '退回上一节点',
  MANUAL_EDIT: '转人工编辑',
  RETEST_ALL: '全部重跑',
  RETEST_STORY: '指定故事重跑',
};

/** ⑫⑬ 退回去向文案。 */
export const REJECT_TO_LABEL: Record<RejectTo, string> = {
  STORY_REWORK: '故事返工（需求状态不变，只挂返工待办）',
  BACK_TO_SPEC_GEN: '退回需规生成（需求回退，重跑 ⑤⑥⑦⑧）',
};

/** 升级级别文案。 */
export const ESCALATION_LABEL: Record<EscalationLevel, string> = {
  NONE: '正常',
  WARN: '升级预警',
  FORCED_MANUAL: '强制转人工',
};

/** 生成任务状态文案。 */
export const GENERATION_STATE_LABEL: Record<GenerationState, string> = {
  PENDING: '排队中',
  RUNNING: '生成中',
  SUCCESS: '已成功',
  FAILED: '已失败',
};

/**
 * 生成任务触发来源 → 文案用词（**基于后端真实字段** `generation_task.trigger_type`，
 * 取值域见 {@link GenerationTrigger}）。
 *
 * <p><b>为什么不能写死「打回」</b>：同一件事在不同来源下叫法不同——③④ 的
 * `REGENERATE` 是「打回」（{@code StageRejectService#createGenerationTask} →
 * {@code REJECT_REGENERATE}）；⑧ 的 `RETEST_ALL`/`RETEST_STORY` 与 ⑫⑬ 的
 * `BACK_TO_SPEC_GEN` 是「退回」（{@code SubmitTestService} → `REJECT_RETEST`）；
 * 失败后的人工重试是「人工重试」（{@code GenerationStatusService#retry} → `MANUAL_RETRY`）。
 * 把退回场景写成「第 1 次打回触发」属于臆断来源。</p>
 *
 * <p>字段缺失时统一返回中性词「返工」：「返工」可同时覆盖打回与退回，不臆断来源。
 * 注意 `AUTO_ADVANCE` 目前后端<b>不会</b>落库（无 {@code setTriggerType(AUTO_ADVANCE)}
 * 调用点，③ 确认后的首次生成该列为 null），同样落入「返工」分支。</p>
 *
 * <p>本文件只放纯类型/常量/纯函数，不 import 任何运行时模块，因此把取词逻辑放这里
 * 不会引入循环依赖（`pages/**` 早已从这里取 `formatTime`）。</p>
 *
 * @param triggerType 生成任务触发来源（可空：历史任务 / 未落库）
 * @returns 打回 / 退回 / 人工重试 / 返工
 */
export function triggerWordOf(triggerType?: string | null): string {
  switch (triggerType) {
    case 'REJECT_REGENERATE':
      return '打回';
    case 'REJECT_RETEST':
      return '退回';
    case 'MANUAL_RETRY':
      return '人工重试';
    default:
      return '返工';
  }
}

/**
 * 触发来源对应的「意见」名词短语（横幅里「响应的 X：{reason}」用）。
 *
 * <p>与 {@link triggerWordOf} 同源，仅对 `MANUAL_RETRY` 例外：重试沿用原打回原因，
 * 称「人工重试意见」不通顺，改用「重试原因」。</p>
 *
 * @param triggerType 生成任务触发来源（可空）
 * @returns 打回意见 / 退回意见 / 返工意见 / 重试原因
 */
export function triggerOpinionLabel(triggerType?: string | null): string {
  if (triggerType === 'MANUAL_RETRY') {
    return '重试原因';
  }
  return `${triggerWordOf(triggerType)}意见`;
}

/** 卡点动作文案（时间线用）。 */
export const STAGE_ACTION_LABEL: Record<string, string> = {
  REJECT: '打回',
  APPROVE: '确认通过',
  ROLLBACK: '版本回滚',
};

/**
 * `MergedStageEnum.name()` → 打回/生成接口的 stage 键。
 *
 * <p>⑤⑥⑦ 阶段本身没有生成任务：⑧ 打回「重跑」期间 `generation_task.stage`
 * 记的是 `TEST_REPORT`，但需求状态落在 `CODE_GEN_REVIEWING`，因此这三个节点
 * 也要映射到 `TEST_REPORT` 才能在本页看到「已退回⑤重跑」进度。</p>
 */
export const STAGE_API_KEY: Record<string, RejectStageKey> = {
  REQUIREMENT_REVIEW: 'REQ_REVIEW',
  SPEC_GENERATE: 'SPEC_REVIEW',
  SPEC_REVIEW: 'SPEC_REVIEW',
  FEATURE_STORY: 'FEATURE_STORY',
  CODE_GEN_REVIEW: 'TEST_REPORT',
  UNIT_TEST_VERIFY: 'TEST_REPORT',
  API_CASE_TEST: 'TEST_REPORT',
  TEST_REPORT: 'TEST_REPORT',
};

/** 弹窗内单个去向选项。 */
export interface RejectOption {
  value: RejectTarget;
  label: string;
  /** 选中后的效果说明（如实描述状态/产物变化）。 */
  hint: string;
}

/**
 * **阶段 × 去向选项矩阵**（T04 验收标准 ①；合法性同 §3.1，缺省值取每一项的第 0 个）。
 *
 * - ① `REQ_REVIEW`：只有「补充材料」（REGENERATE，→ SUPPLEMENTING）与「转人工编辑」；
 * - ③ `SPEC_REVIEW`：三选一 —— 重新生成 / 退回需求补充（回 ①）/ 转人工编辑；
 * - ④ `FEATURE_STORY`：三选一 —— 重新拆解（版本化）/ 退回需规评审（回 ③）/ 转人工编辑；
 * - ⑧ `TEST_REPORT`：只有全部重跑 / 指定故事重跑（无可人工编辑的产物，故不提供退回上一节点）。
 */
export const REJECT_OPTIONS_BY_STAGE: Record<RejectStageKey, RejectOption[]> = {
  REQ_REVIEW: [
    {
      value: 'REGENERATE',
      label: '打回补充材料（回 ① 补充中）',
      hint: '需求进入「需求补充中」，业务方修改需求原文后重新提交评审。',
    },
    {
      value: 'MANUAL_EDIT',
      label: '转人工编辑',
      hint: '需求同样进入「需求补充中」，由人工修改需求说明书后重新提交。',
    },
  ],
  SPEC_REVIEW: [
    {
      value: 'REGENERATE',
      label: '按意见重新生成（版本化，旧版保留）',
      hint: 'AI 重新生成需规并生成新版本号；旧版正文不删除，可在操作记录中追溯。',
    },
    {
      value: 'BACK_TO_PREV',
      label: '退回需求补充（回 ①）',
      hint: '需求回退到「需求补充中」，由业务方修改需求原文后重新提交，需规暂不再生成。',
    },
    {
      value: 'MANUAL_EDIT',
      label: '转人工编辑',
      hint: '不重新生成，人工在线修改需规后回到需规评审复核。',
    },
  ],
  FEATURE_STORY: [
    {
      value: 'REGENERATE',
      label: '按意见重新拆解（版本化，旧版保留）',
      hint: 'AI 重新拆解特性与故事并生成新版本；旧版整体保留（active=false），人工成果按标题迁移。',
    },
    {
      value: 'BACK_TO_PREV',
      label: '退回需规评审（回 ③）',
      hint: '需求回退到「需规待评审」，需规需重新确认后才会再生成特性故事。',
    },
    {
      value: 'MANUAL_EDIT',
      label: '转人工编辑',
      hint: '不重新生成，人工修改特性/故事后回到本节点复核。',
    },
  ],
  TEST_REPORT: [
    {
      value: 'RETEST_ALL',
      label: '全部重跑（⑤⑥⑦ 全链重跑后重新出报告）',
      hint: '需求退回「代码生成评审中」，全链重跑 ⑤⑥⑦ 后再生成测试报告；本报告正文不会就地改写。',
    },
    {
      value: 'RETEST_STORY',
      label: '指定故事重跑（只重跑选中的故事）',
      hint: '只刷新选中故事的 ⑤⑥⑦ 文件级结果，其余故事结果保持不变；完成后重新汇总出报告。',
    },
  ],
};

/** 取某阶段的合法去向列表（未知阶段返回空数组，弹窗将退化为「仅原因」）。 */
export function rejectOptionsOf(stageKey: string | undefined | null): RejectOption[] {
  if (!stageKey) return [];
  return REJECT_OPTIONS_BY_STAGE[stageKey as RejectStageKey] || [];
}

/** 取某阶段的缺省去向（矩阵第 0 项）。 */
export function defaultRejectTarget(stageKey: string | undefined | null): RejectTarget {
  const options = rejectOptionsOf(stageKey);
  return options.length > 0 ? options[0].value : 'REGENERATE';
}

/**
 * 连续打回是否已达阈值（「按意见重新生成」置灰）。
 *
 * <p>**口径与后端对齐**（`docs/system_design.md`：`rejectSeq > maxRounds` 才 409，
 * 后端 `StageRejectService` 判定 `consecutive + 1 > maxRounds`）：即第 `maxRounds + 1`
 * 次打回才被服务端拒绝 `REGENERATE`。因此前端条件是「下一次打回序号 &gt; 上限」，
 * 等价于 `consecutive >= maxRounds`——第 3 次打回时（consecutive=2）仍**可**重新生成，
 * 第 4 次打回时（consecutive=3）才置灰，避免「按钮灰了但接口其实允许」的口径不一致。</p>
 */
export function isForcedManualRound(consecutive: number, maxRounds: number = MAX_REJECT_ROUNDS): boolean {
  return consecutive >= Math.max(maxRounds, 1);
}

/**
 * 全站展示时区：固定北京时间（银行内网统一口径），**不随浏览器/服务器时区变化**。
 *
 * <p>后端时间字段是 `java.time.Instant`，Jackson 按 UTC 输出 `...Z`；直接截断字符串会
 * 把 UTC 墙钟当本地时间（P1#5「慢 8 小时」的根因）。因此所有展示必须过本文件的
 * `formatTime` / `formatTimeSeconds`，禁止再用 `slice(0, 19)` 截断。</p>
 */
export const DISPLAY_TZ_OFFSET_MINUTES = 480;

/**
 * 把 ISO-8601 时间串换算到展示时区，返回**已偏移**的 ISO 串（用于切片），非法值返回 null。
 *
 * <p>不用 dayjs 的 `utcOffset`（依赖 utc 插件），直接按固定偏移平移时间戳，
 * 这样无论浏览器时区、`-Duser.timezone=UTC` 还是容器 TZ 都得到同一个北京时间。</p>
 */
function shiftedIso(value: string): string | null {
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) return null;
  return new Date(d.getTime() + DISPLAY_TZ_OFFSET_MINUTES * 60 * 1000).toISOString();
}

/** 统一时间显示：ISO-8601（`Z` 或带偏移）→ 北京时间 `yyyy-MM-dd HH:mm`；纯日期原样返回。 */
export function formatTime(value?: string | null): string {
  if (!value) return '—';
  const text = String(value);
  if (text.length <= 10) return text;
  const iso = shiftedIso(text);
  if (!iso) return text;
  return `${iso.slice(0, 10)} ${iso.slice(11, 16)}`;
}

/** 同 `formatTime`，精确到秒（审计日志、认领/催办时间线等场景）。 */
export function formatTimeSeconds(value?: string | null): string {
  if (!value) return '—';
  const text = String(value);
  if (text.length <= 10) return text;
  const iso = shiftedIso(text);
  if (!iso) return text;
  return `${iso.slice(0, 10)} ${iso.slice(11, 19)}`;
}

/**
 * 「自上次通过以来的连续打回次数」（§2.7 的服务端算法在前端的等价实现）。
 *
 * <p>入参须为**按 operate_time 倒序**的记录；从最新一条往前扫，遇到
 * `APPROVE`（通过）或 `ROLLBACK`（回滚）即停止计数。用于弹窗「这是第 N 次打回」
 * 与阈值置灰判断；数据缺失时返回 0（降级为不限阈值，后端仍会 409 兜底）。</p>
 */
export function consecutiveRejects(records: StageApprovalRecord[] | null | undefined): number {
  if (!records || records.length === 0) return 0;
  let count = 0;
  for (const record of records) {
    const action = String(record.action || '').toUpperCase();
    if (action === 'REJECT') {
      count += 1;
      continue;
    }
    if (action === 'APPROVE' || action === 'ROLLBACK') break;
    // 其它动作（历史数据）跳过，不打断连续打回计数
  }
  return count;
}

/** 取最近一条打回记录（无则 null）。 */
export function latestReject(records: StageApprovalRecord[] | null | undefined): StageApprovalRecord | null {
  if (!records) return null;
  return records.find((r) => String(r.action || '').toUpperCase() === 'REJECT') || null;
}
