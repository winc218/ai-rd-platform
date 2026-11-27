import client from './client';

/**
 * 用量与质量看板 API（v1.4）。
 *
 * <p><b>全部只读</b>：本文件里没有任何 `post` / `put` / `delete`。若以后有人想加，
 * 先读设计 §2 的「全部只读」约束与 PRD N4——看板不改变任何单据状态。</p>
 *
 * <p><b>字段名与后端 DTO 逐字对齐</b>（`dto/insights/*VO`）。前端不做口径换算：
 * `deltaText` / `emptyText` / `waitedText` / `thresholdText` 都是<b>服务端算好的中文短句</b>，
 * 前端只负责摆放。原因是这三类文案都带业务判据（上期为 0 时说「新增」而不是 +100%），
 * 前端重算必然与后端出现第二套口径。</p>
 *
 * <p><b>精度元数据</b>：每张卡都带 {@link MetricMetaVO}。`precision === '偏差'` 时
 * 卡片必须在数字旁渲染 ⓘ（AC1），这条由 `MetricCard` 按 `precision` 驱动，
 * 不依赖调用方记得传。</p>
 */

// ==================== 通用：精度元数据 ====================

/**
 * 单个指标的「口径 / 数据源 / 偏差」元数据（AC1 的 ⓘ 弹层内容）。
 *
 * `sourceTable` + `sourceColumns` 必须能在页面上看到「表.列」，这是 AC1 的硬要求：
 * 没有它，运营无法判断一个数字是统计出来的还是猜出来的。
 */
export interface MetricMetaVO {
  /** 精度档：准 / 偏差 / 算不出 */
  precision: '准' | '偏差' | '算不出';
  /** 一句话口径，含分母定义 */
  definition: string;
  /** 数据源表名，例如 skill_execution_log */
  sourceTable: string;
  /** 数据源列，例如 "ai_mode, prompt_tokens" */
  sourceColumns: string;
  /** 偏差方向：偏低 / 偏短；无偏差为 null */
  biasDirection: string | null;
  /** 偏差成因一句话 */
  biasNote: string | null;
}

/** 计数卡（value 为 null = 空态，前端<b>不显示 0</b>）。 */
export interface CountCardVO {
  value: number | null;
  previous: number | null;
  deltaText: string | null;
  emptyText: string;
  meta: MetricMetaVO;
}

/** 数值卡（小数指标，如平均天数）。 */
export interface NumberCardVO {
  value: number | null;
  sampleSize: number | null;
  previous: number | null;
  deltaText: string | null;
  emptyText: string;
  meta: MetricMetaVO;
}

// ==================== 窗口 ====================

/** 时间窗（服务端已按北京时间换算成 Instant）。 */
export interface InsightsWindowVO {
  windowDays: number;
  fromInclusive: string;
  toExclusive: string;
  prevFromInclusive: string;
  prevToExclusive: string;
  /** 日界时区标签，固定 "Asia/Shanghai"；页面文案从这里取，前端不硬编码 */
  zoneLabel: string;
}

// ==================== 筛选 ====================

/** 一区吞吐（M1–M4，无阶段维度）。 */
export interface ThroughputVO {
  created: CountCardVO;
  completed: CountCardVO;
  inProgress: CountCardVO;
  avgCycleDays: NumberCardVO;
}

/** 一次通过率一行（M6，固定 4 行：①③④⑧）。 */
export interface FirstPassRowVO {
  stage: string;
  label: string;
  order: number;
  rate: number | null;
  firstPass: number;
  pairs: number;
  emptyText: string;
  meta: MetricMetaVO;
}

/** 阶段停留 Top3 一行（M5）。 */
export interface DwellRowVO {
  stage: string;
  label: string;
  order: number;
  avgDays: number;
  sampleSize: number;
  /** 尚未结束的停留段条数（按截至时刻计） */
  openSegments: number;
}

/** 卡点滞留清单一行（M10）。 */
export interface StalledGateItemVO {
  requirementId: number;
  code: string;
  title: string;
  status: string;
  statusLabel: string;
  stage: string;
  enteredAt: string | null;
  waitedDays: number;
  /** true = 进入时刻早于可查范围，waitedDays 是下界 */
  approximate: boolean;
}

/** 二区卡点与质量（8 阶段 · 需求级）。 */
export interface StageQualityVO {
  /** 必须在可见文本中出现，不可折叠 */
  dimensionLabel: string;
  firstPassByStage: FirstPassRowVO[];
  dwellTop3: DwellRowVO[];
  dwellNote: string;
  escalation: {
    total: number | null;
    unresponded: number | null;
    previousTotal: number | null;
    deltaText: string | null;
    emptyText: string;
    meta: MetricMetaVO;
  };
  blocks: { openCount: number | null; emptyText: string; meta: MetricMetaVO };
  reportMissing: {
    total: number | null;
    noReport: number | null;
    notVerified: number | null;
    previousTotal: number | null;
    deltaText: string | null;
    emptyText: string;
    meta: MetricMetaVO;
  };
  stalledGates: { items: StalledGateItemVO[]; undecidable: number; meta: MetricMetaVO };
}

/** 模式分组的延迟/样本。 */
export interface ModeMetricVO {
  avgSeconds: number | null;
  samples: number;
}

/** 按模型分布一行（M14）。 */
export interface ModelDistRowVO {
  /** null → 前端显示「未记录」 */
  modelName: string | null;
  aiMode: string;
  calls: number;
  failed: number;
  failureRate: number | null;
  avgLatencySeconds: number | null;
  /** 仅 REAL 且非 null 的行有值，其他为 null */
  totalTokens: number | null;
  tokensCoveredCalls: number;
}

/** 三区 AI 执行（11 Skill 阶段 · 调用级）。 */
export interface AiExecutionVO {
  /** 必须在可见文本中出现 */
  dimensionLabel: string;
  calls: {
    total: number | null;
    byMode: { REAL: number; MOCK: number; UNKNOWN: number };
    previousTotal: number | null;
    deltaText: string | null;
    emptyText: string;
    meta: MetricMetaVO;
  };
  statusBreakdown: {
    success: number;
    degraded: number;
    validationFailed: number;
    failed: number;
    unknown: number;
    failureRate: number | null;
    previousFailureRate: number | null;
    deltaText: string | null;
    emptyText: string;
    meta: MetricMetaVO;
  };
  latency: {
    REAL: ModeMetricVO;
    MOCK: ModeMetricVO;
    UNKNOWN: ModeMetricVO;
    emptyText: string;
    meta: MetricMetaVO;
  };
  /**
   * token 卡（M15/M16）。
   *
   * <b>硬约束（PRD §8 Q1）</b>：展示必须同句带上「覆盖 N/M 次调用 · 仅真实模型」，
   * 覆盖信息不得折叠进 tooltip；`emptyState === true` 时数值位<b>不渲染任何数字</b>（尤其不得出现 0）。
   */
  realToken: {
    totalTokens: number | null;
    promptTokens: number | null;
    completionTokens: number | null;
    coveredCalls: number;
    totalRealCalls: number;
    coverageRate: number | null;
    emptyState: boolean;
    emptyText: string;
    meta: MetricMetaVO;
  };
  modelDistribution: ModelDistRowVO[];
  costUnavailable: { available: false; reason: string };
}

/** 已等待最久 Top5 一行（M19）。 */
export interface LongestWaitingRowVO {
  codeGenTaskId: number;
  requirementId: number;
  requirementCode: string | null;
  waitedDays: number;
  mrUrl: string | null;
  leaderId: number | null;
}

/** 四区认领与交付。 */
export interface ClaimDeliveryVO {
  approveWait: {
    avgDays: number | null;
    sampleSize: number;
    previousAvgDays: number | null;
    deltaText: string | null;
    emptyText: string;
    meta: MetricMetaVO;
  };
  longestWaiting: {
    items: LongestWaitingRowVO[];
    emptyText: string;
    meta: MetricMetaVO;
  };
  mergeDuration: { available: false; reason: string };
}

/** 筛选下拉可选项（全部来自本次窗口内实际出现的值，8/11 阶段为固定全集）。 */
export interface InsightsFilterVO {
  plans: { id: number; code: string; name: string }[];
  stages: { name: string; label: string; order: number }[];
  skillStages: { name: string; label: string; order: number }[];
  models: string[];
  aiModes: string[];
}

/**
 * 本次请求实际扫描行数（含慢查询提示）。
 *
 * **6 项都要给，不能只给 AI 那一项**：`audit_log` 有过 30 万行 / 81.5MB 的 OOM 前科，
 * `stage_approval` 在长周期需求上同样会堆。只盯 AI 表会漏掉这两类膨胀。
 * 字段名与后端 `WindowScanVO` 逐字一致（T03 冻结）。
 */
export interface WindowScanVO {
  windowDays: number;
  fromInclusive: string;
  toExclusive: string;
  /** Q-AI 命中行数（skill_execution_log） */
  aiRows: number;
  /** Q-APPR-WIN 命中行数（stage_approval 窗口内） */
  approvalRows: number;
  /** Q-AUDIT 命中行数（audit_log，含回溯段） */
  auditRows: number;
  /** Q-CLAIM 命中行数（code_gen_task 有认领状态的行） */
  claimRows: number;
  /** Q-REQ 命中行数（requirement 在办 + 窗口内新建） */
  reqRows: number;
  /** Q-INGEST 命中行数（test_report_ingest，M9 候选需求的回执） */
  ingestRows: number;
  slowWarning: boolean;
  /** 指出**是哪一类**超了（含表名与行数）；null = 无警告 */
  slowWarningText: string | null;
}

/** 页面级横幅（A/B/D 三类）。前端不做业务判定，只按布尔渲染。 */
export interface InsightsBannersVO {
  /** 场景B：全空库 */
  emptyDatabase: boolean;
  /** 场景D：清除后审计缺失（设计 §0.3 双分支判据） */
  purgeSuspected: boolean;
  /** AC8 要求三个计数同屏 */
  purgeCounts: { requirement: number; stageApproval: number; auditLog: number };
  /** DATA_PURGE 那行的 created_at，便于用户对上号 */
  auditPurgeDetectedAt: string | null;
}

/** `GET /insights/summary` 响应 data。 */
export interface InsightsSummaryVO {
  /** 本响应唯一的"数据截至"时刻，四区共用 */
  asOf: string;
  window: InsightsWindowVO;
  filters: InsightsFilterVO;
  throughput: ThroughputVO;
  stageQuality: StageQualityVO;
  aiExecution: AiExecutionVO;
  claimDelivery: ClaimDeliveryVO;
  scanStats: WindowScanVO;
  banners: InsightsBannersVO;
}

/** `GET /insights/summary` 查询参数。 */
export interface InsightsSummaryParams {
  /** 仅 7 / 30 / 90 */
  windowDays?: number;
  planId?: number;
  /** 8 阶段名，只影响二区 */
  stage?: string;
  /** 11 Skill 阶段名，只影响三区 */
  skillStage?: string;
  /** 精确匹配 model_name */
  model?: string;
  /** REAL / MOCK / UNKNOWN */
  aiMode?: string;
}

// ==================== 巡检 ====================

/**
 * 一条生效阈值（页面「判定口径」一行）。
 *
 * **`configKey` 与 `configKeyNote` 是两个字段，不是一个**：P2/P7 是状态类判据，
 * 没有可调阈值，它们的 `configKey` 是 `null`（可判的事实），说明走 `configKeyNote`。
 * `configKey === null` → 不要渲染"改这里"那一行；`configKeyNote` 有值就原样显示。
 * 同理 `unit` 对这两项是 `null`，破折号由前端自己画，不要指望数据里带。
 */
export interface ThresholdVO {
  /** P1..P7 */
  code: string;
  label: string;
  value: number;
  /** 天 / 分钟；状态类判据为 null */
  unit: string | null;
  /** 例如 app.insights.patrol.claim-timeout-days —— 运维按这个名字改配置；状态类判据为 null */
  configKey: string | null;
  /** 没有配置键时的说明；有键时为 null */
  configKeyNote: string | null;
  /** 有耦合时给出对齐目标，例如 P1 的 app.claim.remind-days */
  crossCheckKey: string | null;
  crossCheckValue: number | null;
}

/** 一条巡检命中项。 */
export interface PatrolItemVO {
  /** P1..P7 */
  code: string;
  type: string;
  title: string;
  requirementId: number | null;
  requirementCode: string | null;
  requirementTitle: string | null;
  stage: string | null;
  waitedMillis: number | null;
  /** 服务端算好的等待文案，如「3 天 4 小时」 */
  waitedText: string;
  /** 「阈值 2 天」—— 让人知道为什么它被挑出来 */
  thresholdText: string;
  targetRoles: string[];
  targetUserId: number | null;
  actionHint: string;
  /** 站内路径，如 /requirements/123 */
  navigateTo: string;
  extra: Record<string, unknown>;
  /** true = 进入时刻早于可查范围，waitedMillis 是下界 */
  approximate: boolean;
}

/** `GET /insights/patrol` 响应 data。 */
export interface PatrolVO {
  asOf: string;
  /** 固定文案：「只做发现与提示，不代为提交、不自动改变任何单据状态」 */
  readOnlyNotice: string;
  effectiveThresholds: ThresholdVO[];
  summary: { total: number; byCode: Record<string, number> };
  items: PatrolItemVO[];
}

// ==================== 自检 ====================

/** `GET /insights/self-check` 响应 data。 */
export interface SelfCheckVO {
  asOf: string;
  zoneLabel: string;
  tables: {
    requirement: number;
    stageApproval: number;
    auditLog: number;
    businessAuditLog: number;
    dataPurgeAudit: number;
    skillExecutionLog: number;
    generationTask: number;
    codeGenTask: number;
    stageBlockRecord: number;
    testReportIngest: number;
  };
  latestAudit: { action: string | null; requirementId: number | null; createdAt: string | null };
  purgeSuspected: boolean;
  purgeEvidence: string;
  newestBusinessAuditAt: string | null;
  dataWindow: {
    skillLogEarliest: string | null;
    skillLogLatest: string | null;
    skillLogCount: number;
    auditEarliest: string | null;
    auditLatest: string | null;
    auditCount: number;
    skewHint: string;
  };
  healthWarnings: string[];
  /** 仅当传了 windowDays 时非 null */
  windowScan: WindowScanVO | null;
}

/** `GET /insights/status` 响应 data。 */
export interface InsightsStatusVO {
  enabled: boolean;
}

// ==================== API ====================

/**
 * 看板 API 分组（照 `api/repo.ts` 范式：以域为对象导出）。
 *
 * 后端路径前缀 `/api/v1/insights`（`client` 的 baseURL 已含 `/api/v1`）。
 */
export const insightsApi = {
  /**
   * 开关探针。
   *
   * <b>`silent: true` + 失败按 true 处理是刻意的</b>：一次网络抖动不该让用户看到
   * 「功能已关闭」——那会让人去改配置白折腾。逻辑在 `hooks/useInsightsEnabled.ts` 统一收口。
   */
  status: () => client.get<{ data: InsightsStatusVO }>('/insights/status', { silent: true } as any),

  /** 四区统计。`app.insights.enabled=false` 时返回 404（页面据此显示「已在配置中关闭」屏）。 */
  summary: (params: InsightsSummaryParams) =>
    client.get<{ data: InsightsSummaryVO }>('/insights/summary', { params }),

  /** 巡检清单（P1–P7）。只报不处置。 */
  patrol: () => client.get<{ data: PatrolVO }>('/insights/patrol'),

  /**
   * 数据自检（排障入口）。
   *
   * @param windowDays 可选；不传则 `windowScan` 为 null。传了必须是 7 / 30 / 90
   */
  selfCheck: (windowDays?: number) =>
    client.get<{ data: SelfCheckVO }>('/insights/self-check', {
      params: windowDays == null ? {} : { windowDays },
    }),
};
