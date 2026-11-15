import client from './client';
import type { PageVO } from './index';

/**
 * v1.2 AI 真实接入：运行时状态 + 执行留痕（只读）。
 *
 * <p><b>模式唯一真源</b>：前端不得自行推断 MOCK / REAL（不看 `baseUrl`、不看配置、不看默认开关），
 * 一律只认 {@link AiRuntimeStatusVO.mode}。</p>
 */

/** `GET /api/v1/ai/runtime-status` 回包（对齐后端 `dto/ai/AiRuntimeStatusVO`）。 */
export interface AiStageSkillVO {
  /** `SkillStageEnum` 枚举名，如 `SPEC_GENERATE`。 */
  stage: string;
  /** 阶段中文名，如「需规生成」。 */
  stageName: string;
  /**
   * 阶段序号 1~11（后端 `SkillStageEnum.getOrder()`）。
   * 可能缺失（旧构建）——缺失时徽标退化为「共 N 个阶段」，不臆造编号。
   */
  order?: number | null;
  /** 该阶段绑定的 Skill 编码（阶段 3 装配后有值）。 */
  skillCode?: string | null;
  /** Skill 版本。 */
  version?: string | null;
  /** Skill 是否启用。 */
  enabled?: boolean;
  /** 本轮该阶段是否真的走真实模型（混合态逐阶段标注的唯一数据源）。 */
  applied?: boolean;
}

/** `GET /api/v1/ai/runtime-status` 回包。 */
export interface AiRuntimeStatusVO {
  /** `MOCK` / `REAL` —— 唯一模式字段。 */
  mode: 'MOCK' | 'REAL';
  /** 判定原因：FORCE_MOCK / NO_DEFAULT_CONFIG / CONFIG_INACTIVE / MOCK_BASE_URL / NO_MODEL / DEFAULT_CONFIG_ACTIVE。 */
  reason?: string | null;
  forceMock?: boolean;
  modelConfigId?: number | null;
  modelConfigName?: string | null;
  baseUrl?: string | null;
  /** 命中的模型名（真实数据源，徽标"全真实"态展示用）。 */
  model?: string | null;
  apiKeyConfigured?: boolean;
  /** DB / ENV / NONE。 */
  apiKeySource?: string | null;
  /** 检测到多条默认配置（脏数据）。 */
  degradedConfig?: boolean;
  /** 逐阶段真实执行状态。 */
  stageSkills?: AiStageSkillVO[];
}

/**
 * `GET /api/v1/ai/executions` 单条执行留痕（对齐后端 `dto/ai/AiExecutionVO`）。
 *
 * <p>列表接口**不回**大字段：`renderedPrompt` / `structuredOutputJson` 为 null，
 * 详情接口才回且截断。</p>
 */
export interface AiExecutionVO {
  id: number;
  stage?: string | null;
  stageName?: string | null;
  skillCode?: string | null;
  skillVersion?: string | null;
  modelName?: string | null;
  /** `MOCK` / `REAL`；历史行为 null（按 MOCK 呈现）。 */
  aiMode?: string | null;
  /** PENDING / RUNNING / SUCCESS / FAILED / DEGRADED / VALIDATION_FAILED。 */
  execStatus?: string | null;
  parseLevel?: number | null;
  /**
   * 解析级别状态：`APPLIED`（有解析链且有结果）/ `NOT_APPLICABLE`（这条路径结构上没有
   * 解析链）/ `UNKNOWN`（该有却没有）。与 `parseLevel` **并列不合并**——合并就等于让
   * 「不适用」和「未知」共用 `null`，那正是要治的病。
   */
  parseLevelState?: 'APPLIED' | 'NOT_APPLICABLE' | 'UNKNOWN' | null;
  /**
   * 是否需人工确认（L4/L5 降级）。**三态**，`null` 表示不知道。
   *
   * <p>原来声明成 `boolean`，于是 `false` 同时表达「判定不需要」和「没有这条判定」，
   * 界面只能把「不知道」显示成「不需要」，用户会直接跳过核对。改成 `boolean | null`
   * 后不许再在调用点写 `Boolean(...)` 或 `?? false` 补默认值——那等于把三态又压回两态，
   * 谎话从类型定义处进来。统一走 `utils/specPreReview.ts` 的 `resolveHumanConfirm`。</p>
   */
  needsHumanConfirm?: boolean | null;
  /** 需求确认状态位（`APPLIED` / `NOT_APPLICABLE` / `UNKNOWN` / `DECIDED`）。 */
  needsHumanConfirmState?: 'APPLIED' | 'NOT_APPLICABLE' | 'UNKNOWN' | 'DECIDED' | null;
  latencyMs?: number | null;
  parseCostMs?: number | null;
  promptTokens?: number | null;
  completionTokens?: number | null;
  finishReason?: string | null;
  errorCode?: string | null;
  round?: number | null;
  startedAt?: string | null;
  finishedAt?: string | null;
  /** 仅详情接口有值（截断 4000 字符）。 */
  renderedPrompt?: string | null;
  promptTruncated?: boolean;
  /** 仅详情接口有值（截断 8000 字符）。 */
  structuredOutputJson?: string | null;
  outputTruncated?: boolean;
}

/** 执行留痕查询参数（`requirementId` 必填，其余可选）。 */
export interface AiExecutionQuery {
  requirementId: number;
  stage?: string;
  aiMode?: string;
  page?: number;
  size?: number;
}

export const aiApi = {
  /**
   * 运行时状态（徽标唯一数据源）。
   *
   * <p>`silent`：该接口在旧构建上返回 404，不能让它把顶栏刷成红色错误提示；
   * 调用方（`useAiMode`）自己决定降级为不渲染徽标。</p>
   */
  runtimeStatus: () =>
    client.get<{ code: number; message: string; data: AiRuntimeStatusVO }>('/ai/runtime-status', {
      silent: true,
    } as any),

  /** 执行留痕分页（`silent`：详情页可降级为空态，不弹全局错误）。 */
  executions: (params: AiExecutionQuery) =>
    client.get<{ code: number; message: string; data: PageVO<AiExecutionVO> }>('/ai/executions', {
      silent: true,
      params: {
        requirementId: params.requirementId,
        ...(params.stage ? { stage: params.stage } : {}),
        ...(params.aiMode ? { aiMode: params.aiMode } : {}),
        ...(params.page != null ? { page: params.page } : {}),
        ...(params.size != null ? { size: params.size } : {}),
      },
    } as any),

  /** 执行留痕详情（含截断后的 prompt 与模型原文）。 */
  execution: (id: number) =>
    client.get<{ code: number; message: string; data: AiExecutionVO }>(`/ai/executions/${id}`, {
      silent: true,
    } as any),

  /** 按阶段聚合的 token 成本（`{ 阶段: { promptTokens, completionTokens, calls } }`）。 */
  cost: (requirementId: number) =>
    client.get<{ code: number; message: string; data: Record<string, any> }>('/ai/executions/cost', {
      silent: true,
      params: { requirementId },
    } as any),
};
