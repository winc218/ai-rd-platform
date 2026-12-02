import client from './client';
import type {
  FeatureVersionRollbackResponse,
  FeatureVersionVO,
  GenerationRetryResponse,
  GenerationStatusVO,
  PhaseRejectRequest,
  PhaseRejectResponse,
  RejectRequest,
  RejectResponse,
  StageApprovalRecord,
} from './reject';

/** 统一 API 模块（按域分组）。 */

/**
 * `silent: true` 的请求配置：失败时**不弹**全局 `message.error`。
 *
 * <p>用于「后端接口可能尚未就绪」的轮询/降级场景（§T04 验证要求 3）：调用方
 * 自己决定是渲染空态、还是提示「接口暂不可用」，避免控制台/屏幕被 404 刷屏。
 * axios 允许透传自定义配置键，故此处用 `as any` 桥接类型。</p>
 */
const SILENT = { silent: true } as any;

// ---------- 用户/角色/菜单 ----------
export const userApi = {
  list: () => client.get('/users'),
  options: () => client.get('/users/options'),
  create: (data: any) => client.post('/users', data),
  update: (id: number, data: any) => client.put(`/users/${id}`, data),
  assignRoles: (id: number, roleIds: number[]) => client.put(`/users/${id}/roles`, { roleIds }),
  setStatus: (id: number, active: boolean) => client.put(`/users/${id}/status`, { active }),
  resetPassword: (id: number, password: string) => client.put(`/users/${id}/reset-password`, { password }),
};
export const roleApi = {
  list: () => client.get('/roles'),
  create: (data: any) => client.post('/roles', data),
  update: (id: number, data: any) => client.put(`/roles/${id}`, data),
  remove: (id: number) => client.delete(`/roles/${id}`),
  setStatus: (id: number, active: boolean) => client.put(`/roles/${id}/status`, { active }),
  menus: (id: number) => client.get(`/roles/${id}/menus`),
  saveMenus: (id: number, menuIds: number[]) => client.post(`/roles/${id}/menus`, { menuIds }),
};
export const menuApi = {
  tree: () => client.get('/menus/tree'),
};

// ---------- 待办 ----------
export const todoApi = {
  list: () => client.get('/todos'),
};

// ---------- 需求计划 ----------
export const planApi = {
  list: () => client.get('/plans'),
  detail: (id: number) => client.get(`/plans/${id}`),
  create: (data: any) => client.post('/plans', data),
  update: (id: number, data: any) => client.put(`/plans/${id}`, data),
};

// ---------- 需求 ----------
export const requirementApi = {
  list: (archived: boolean) => client.get('/requirements', { params: { archived } }),
  /** 需求管理页 Tab 计数（`{doing, archived}`，服务端 COUNT 权威口径，与 `list` 筛选条件一致）。 */
  counts: () => client.get('/requirements/counts', SILENT),
  /** 顶栏全局搜索（编号/标题模糊；`silent`：失败不弹全局英文提示）。 */
  search: (keyword: string, limit = 8) =>
    client.get<{ code: number; message: string; data: any[] }>('/requirements/search', {
      ...SILENT,
      params: { keyword, limit },
    }),
  upload: (planId: number, title: string, file: File) => {
    const form = new FormData();
    form.append('planId', String(planId));
    form.append('title', title);
    form.append('file', file);
    return client.post('/requirements', form);
  },
  updateDocument: (id: number, file: File) => {
    const form = new FormData();
    form.append('file', file);
    return client.post(`/requirements/${id}/document`, form);
  },
  detail: (id: number) => client.get(`/requirements/${id}/detail`),
  /**
   * 验收核验汇总（v1.5，**只读**）。设计 §4.2。
   *
   * <p><b>关闭态 404</b>，语义是"这套数据在本部署里不存在"（与 `app.insights.enabled=false`
   * 时 `/insights/summary` 返回 404 同口径，先例见 `BasicLayout.tsx:56-59`），
   * 不是"查不到"，更不是错误。所以这里带 `silent`：**不弹全局错误、不打红日志**，
   * 调用方拿到 null 就当作"本部署没有验收核验"，把整块卡片<b>整块不渲染</b>
   * （渲染成"验收状态：—"就是给关闭态新增了展示，破坏零漂移）。</p>
   */
  acceptanceSummary: (id: number) =>
    client.get<{ code: number; message: string; data: AcceptanceSummaryVO }>(
      `/requirements/${id}/acceptance-summary`,
      SILENT,
    ),
  stages: (id: number) => client.get(`/requirements/${id}/stages`),
  milestones: (id: number, data: any) => client.put(`/requirements/${id}/milestones`, data),
  archive: (id: number, archived: boolean) => client.put(`/requirements/${id}/archive`, { archived }),
  /**
   * 阶段确认（v1.2 新增 `humanReviewed`）。
   *
   * <p>当该阶段 AI 产物被解析链判定为「需人工确认」（L4/L5）时，后端会 409 拦截，
   * 除非请求体带 `humanReviewed: true`（用户在确认前勾选了「已人工核对」）。
   * 校验在 `stateMachine.transition` <b>之前</b>，因此 409 时状态不会变。</p>
   * <p>v1.5 新增第 5 参 `silent`（可选）：⑧ 门禁开启时，被 409 挡下的提示是一段
   * <b>七项 + 附注的多行整句</b>，它会由 ⑧ 卡片整块渲染（`AcceptanceGateCard`）。
   * 若同时让全局拦截器弹一个 8 行 toast，就等于同一段话出现两次、且 toast 会把卡片挡住。
   * 因此仅该场景置 `silent`，并**由调用方自己**把非门禁类错误（403 / 其它 409）原样提示出去
   * ——不静默吞掉任何错误。关闭态不传该参数，报文与行为与改造前一致。</p>
   */
  confirm: (id: number, stage: string, comment?: string, humanReviewed?: boolean, silent?: boolean) =>
    client.post(`/requirements/${id}/stages/${stage}/confirm`, {
      comment,
      ...(humanReviewed ? { humanReviewed: true } : {}),
    }, silent ? SILENT : undefined),
  /**
   * 打回（§3.1 扩展现有）。
   *
   * <p>`rejectTarget` 缺省由服务端按阶段推导；⑧ 指定故事重跑必须带
   * `retestStoryIds`（否则后端 400）。保留旧 3 参调用方式（只传 reason）。</p>
   */
  reject: (
    id: number,
    stage: string,
    reasonOrBody: string | RejectRequest,
    rejectTarget?: RejectRequest['rejectTarget'],
  ) => {
    const body: RejectRequest = typeof reasonOrBody === 'string'
      ? { reason: reasonOrBody, rejectTarget }
      : reasonOrBody;
    return client.post<{ code: number; message: string; data: RejectResponse }>(
      `/requirements/${id}/stages/${stage}/reject`, body,
    );
  },
  /** 打回/确认/回滚记录时间线（§3.2）。`silent`：后端未就绪时不打断页面。 */
  stageApprovals: (id: number, stage?: string, action?: string, limit?: number) =>
    client.get<{ code: number; message: string; data: StageApprovalRecord[] }>(
      `/requirements/${id}/stage-approvals`,
      { ...SILENT, params: { ...(stage ? { stage } : {}), ...(action ? { action } : {}), ...(limit ? { limit } : {}) } },
    ),
  /** 生成状态轮询（§3.3）。 */
  generationStatus: (id: number, stage?: string) =>
    client.get<{ code: number; message: string; data: GenerationStatusVO }>(
      `/requirements/${id}/generation-status`,
      { ...SILENT, params: stage ? { stage } : {} },
    ),
  /** 生成失败重试（§3.4）。 */
  retryGeneration: (id: number, taskId: number) =>
    client.post<{ code: number; message: string; data: GenerationRetryResponse }>(
      `/requirements/${id}/generation-status/retry`, { taskId },
    ),
  /** ④ 版本清单（§3.5）。 */
  featureVersions: (id: number) =>
    client.get<{ code: number; message: string; data: FeatureVersionVO[] }>(
      `/requirements/${id}/feature-versions`, SILENT,
    ),
  /** ④ 版本回滚（§3.5，权限点 feature:version-rollback）。 */
  rollbackFeatureVersion: (id: number, version: number, reason: string) =>
    client.post<{ code: number; message: string; data: FeatureVersionRollbackResponse }>(
      `/requirements/${id}/feature-versions/${version}/rollback`, { reason },
    ),
  resubmit: (id: number) => client.post(`/requirements/${id}/resubmit`),
  blocks: (id: number) => client.get(`/requirements/${id}/blocks`),
  blockAction: (id: number, action: string, reason?: string) =>
    client.post(`/requirements/${id}/block/${action}`, { reason }),
  review: (id: number) => client.get(`/requirements/${id}/review`),
  saveReviewContent: (id: number, html: string) => client.put(`/requirements/${id}/review/content`, { html }),
  spec: (id: number) => client.get(`/requirements/${id}/spec`),
  /**
   * ③ 需规预评审（v1.2）。
   *
   * <p><b>只读</b>：不推进状态机、不改需规正文，AI 出意见、人拍板。
   * 回包含 `aiMode / score / decision / issues[] / suggestions[] / summary /
   * needsHumanConfirm / parseLevel / finalDecisionBy / signature`。</p>
   *
   * <p><b>为什么 `silent`</b>：真实模型下一次调用约 16 秒，失败原因千差万别
   * （503 模型不可用 / 502 输出解析失败 / 409 前置未满足），调用方要在块内
   * 按状态码给出**可操作**的提示，而不是让全局拦截器弹一句英文。超时也算失败，
   * 但绝不能显示成"成功"（用户红线）。</p>
   */
  preReviewSpec: (id: number) =>
    client.post<{ code: number; message: string; data: any }>(
      `/requirements/${id}/spec/pre-review`,
      {},
      SILENT,
    ),
  /**
   * 需规在线编辑保存。
   *
   * <p>`version`（可选，缺陷 P1-1 乐观锁）：传「我正在编辑的版本号」，后端与库中最新版不一致
   * 时返回 409（防止 AI 重新生成 v2 后被旧 v1 正文静默覆盖）。传 `version` 时本请求走
   * `silent`，由调用方区分 409（刷新提示）与其它错误（原样提示），避免重复弹两次错误。</p>
   */
  saveSpec: (id: number, html: string, version?: number) =>
    client.put(
      `/requirements/${id}/spec`,
      version == null ? { html } : { html, version },
      version == null ? undefined : SILENT,
    ),
  testReport: (id: number) => client.get(`/requirements/${id}/test-report`),
  /**
   * ⑥⑦ 外部测试报告上传（jacoco.xml / TEST-*.xml / build-info.json）。
   *
   * <p>`silent`：失败原因需要按后端返回的原文展示（不受理的类型 / 缺 build-info /
   * 归属不符），由调用方决定提示文案，而不是让全局拦截器弹一句通用错误。</p>
   */
  ingestReport: (id: number, stage: string, commitSha: string, files: File[]) => {
    const form = new FormData();
    form.append('stage', stage);
    if (commitSha) form.append('commitSha', commitSha);
    files.forEach((f) => form.append('files', f));
    return client.post<{ code: number; message: string; data: any }>(
      `/requirements/${id}/reports/ingest`,
      form,
      SILENT,
    );
  },
  /** 报告接收流水（新的在前）：收了哪几次、每次归属与结论。 */
  reportIngests: (id: number) => client.get(`/requirements/${id}/reports`),
  artifactResults: (id: number, stage: string) =>
    client.get(`/requirements/${id}/artifact-results`, { params: { stage } }),
  artifactDetail: (artifactId: number) => client.get(`/artifact-results/${artifactId}/detail`),
  /** 特性清单（§3.5：`version=latest|N`，缺省等价于改造前的 active 视图）。 */
  features: (id: number, version?: number | 'latest') =>
    client.get(`/requirements/${id}/features`, { params: version ? { version } : {} }),
  /** 故事清单（§3.5：`version=latest|N`；`featureId` 与 `version` 互斥优先 featureId）。 */
  userStories: (id: number, featureId?: number, version?: number | 'latest') =>
    client.get(`/requirements/${id}/user-stories`, {
      params: {
        ...(featureId ? { featureId } : {}),
        ...(!featureId && version ? { version } : {}),
      },
    }),
  submitTestSummary: (id: number) => client.get(`/requirements/${id}/submit-test-summary`),
  exportExcel: (id: number) =>
    client.get(`/requirements/${id}/export-excel`, { responseType: 'blob' }),
};

/** 触发浏览器下载。 */
export function downloadBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

// ---------- 特性 / 故事 / AC ----------
export const featureApi = {
  create: (data: any) => client.post('/features', data),
  update: (id: number, data: any) => client.put(`/features/${id}`, data),
  remove: (id: number) => client.delete(`/features/${id}`),
};
export const storyApi = {
  create: (data: any) => client.post('/user-stories', data),
  update: (id: number, data: any) => client.put(`/user-stories/${id}`, data),
  remove: (id: number) => client.delete(`/user-stories/${id}`),
  moveSprint: (id: number, sprintId: number, reason?: string) =>
    client.put(`/user-stories/${id}/sprint`, { sprintId, reason }),
  sprintHistory: (id: number) => client.get(`/user-stories/${id}/sprint-history`),
  acs: (id: number) => client.get(`/user-stories/${id}/acs`),
  /** ⑫ 从故事视角发起提测退回（§3.6，内部转父特性）。 */
  rejectSubmitTest: (storyId: number, body: PhaseRejectRequest) =>
    client.post<{ code: number; message: string; data: PhaseRejectResponse }>(
      `/stories/${storyId}/submit-test/reject`, body,
    ),
  /** ⑬ 从故事视角发起 UAT 退回（§3.6）。 */
  rejectUat: (storyId: number, body: PhaseRejectRequest) =>
    client.post<{ code: number; message: string; data: PhaseRejectResponse }>(
      `/stories/${storyId}/uat/reject`, body,
    ),
};
export const acApi = {
  clarify: (id: number, clarified: boolean) => client.put(`/acs/${id}/clarify`, { clarified }),
  update: (id: number, content: string) => client.put(`/acs/${id}`, { content }),
  /**
   * 验收确认（演示会）。**body 承载"表态"**（v1.5，设计 §4.3）。
   *
   * <p>三种用法：</p>
   * <ul>
   *   <li>不传第二参 = 关闭态的老调用（**线上报文与改造前完全一致**：不带 body）；</li>
   *   <li>`{ basis: [...] }` = 开启态挂依据；</li>
   *   <li>`{ exempt: { reason } }` = 开启态声明免证。</li>
   * </ul>
   *
   * <p><b>刻意不做 `declaration ?? {}` 的统一兜底</b>：关闭态的承诺是"关掉就是老系统"，
   * 报文形状也是其中一部分。多一个 `{}` 在协议上无害，但会让"关闭态零漂移"这条承诺
   * 从"可逐字节比对"退化成"应该没影响"。</p>
   */
  accept: (id: number, declaration?: AcDeclarationInput) => (declaration === undefined
    ? client.put(`/acs/${id}/accept`)
    : client.put(`/acs/${id}/accept`, declaration)),
  /**
   * 补挂验收依据（v1.5，**只追加**；写当前轮，`seq` = 历史最大 +1）。
   *
   * <p>本接口没有 `basisId` 入参，从签名上就改不了既有行。关闭态返回 400，
   * 非 `GATE_ON` 的那一轮验收返回 409（"不能事后补挂"）——本条 AC 的 VO 由服务端返回。</p>
   */
  appendBasis: (id: number, basis: BasisInputVO[]) => client.put(`/acs/${id}/bases`, { basis }),
  /**
   * 单条 AC 的依据明细（v1.5）。**关闭态 404** → `silent`，按"不可用"降级。
   *
   * <p>`totalRows`（含作废）与 `activeCount`（当前轮未作废）都要用：前者是
   * "撤销不删行"在接口上的可见证据，后者才是列表里显示的行数。</p>
   */
  bases: (id: number, includeVoided = false) =>
    client.get<{ code: number; message: string; data: AcBasisDetailVO }>(
      `/acs/${id}/bases`,
      { ...SILENT, params: { includeVoided } },
    ),
  unaccept: (id: number) => client.put(`/acs/${id}/unaccept`),
};

// ---------- 验收核验（v1.5：AC 验收依据 + ⑧ 前置门禁）类型 ----------
// 契约见设计 §4.2 / §4.7 / §4.8。**所有文案字段（label / statement / reason）都由服务端给**，
// 前端零字面量；这里的类型只是形状声明，不含任何中文。

/** 一条依据的入参（`accept` 的 `basis[]`、`appendBasis` 的 `basis[]` 同型）。 */
export interface BasisInputVO {
  /** `REPORT_INGEST` / `COMMIT_VERIFY` / `MANUAL`（大小写不敏感）。 */
  kind: string;
  /** 被指向的事实记录主键（`MANUAL` 传了 → 400）。 */
  factId?: number | null;
  /** 人工声明正文（系统类依据传了 → 400）。 */
  statement?: string | null;
  /** 人工声明的可选引用标识（单号 / 会议纪要号 / commit 短号）。 */
  refText?: string | null;
}

/** 验收动作的表态（`PUT /acs/{id}/accept` 的 body）。挂依据与声明免证**互斥**。 */
export interface AcDeclarationInput {
  basis?: BasisInputVO[];
  exempt?: { reason: string };
}

/**
 * `GET /user-stories/{id}/acs` 的元素（**形状随开关变化**，设计 §4.7）。
 *
 * <p>关闭态只有前 12 个键——`acceptanceState` / `acceptanceStateLabel` / `basisCount` /
 * `pendingReason` **根本不存在**（不是 null）。所以这 4 个字段必须写成可选，
 * 且渲染前必须判空：拿它当"布尔值"用就会在关闭态下变成"一片 false"的假展示。</p>
 */
export interface AcVO {
  id: number;
  userStoryId: number;
  code: string;
  content: string;
  status: string;
  statusLabel: string;
  clarifiedBy?: number | null;
  clarifiedByName?: string | null;
  clarifiedAt?: string | null;
  acceptedBy?: number | null;
  acceptedByName?: string | null;
  acceptedAt?: string | null;
  /** 开启态才有：六态 + `INCONSISTENT` 的枚举名（永不为 null）。 */
  acceptanceState?: string | null;
  /** 开启态才有：该状态的中文短标签（永不为 null 且非空）。 */
  acceptanceStateLabel?: string | null;
  /** 开启态才有：当前轮未作废的依据条数（0 = 没有依据，不是 null）。 */
  basisCount?: number | null;
  /** 开启态才有：未满足门禁的原因整句；**null = 已满足门禁**，不是"不知道"。 */
  pendingReason?: string | null;
}

/** 一条依据（`GET /acs/{id}/bases` 的 `bases[]`）。设计 §4.8。 */
export interface AcBasisVO {
  id: number;
  acceptRound: number;
  seq: number;
  kind: string;
  kindLabel: string;
  factId?: number | null;
  factLabel?: string | null;
  verdictAtRecord?: Record<string, unknown> | null;
  verdictNow?: Record<string, unknown> | null;
  state: string;
  stateLabel: string;
  stateStatement: string;
  voidedByUnaccept: boolean;
  statement?: string | null;
  refText?: string | null;
  recordedBy?: number | null;
  recordedByName?: string | null;
  recordedAt?: string | null;
}

/** `GET /acs/{id}/bases` 的响应体（`totalRows` 含作废，`activeCount` 为当前轮未作废）。 */
export interface AcBasisDetailVO {
  acId: number;
  acceptRound: number;
  totalRows: number;
  activeCount: number;
  bases: AcBasisVO[];
}

/** 一条阻断门禁的 AC（`acceptance-summary.blocking[]`，**全量不截断**）。 */
export interface BlockingAcVO {
  acId: number;
  acCode: string;
  storyId: number;
  storyCode: string | null;
  state: string;
  /** 六态中文短标签（由服务端给；页面与 409 文案必须是同一句话）。 */
  stateLabel: string;
  /** 所属故事的迭代；null = 界面上没有验收入口。 */
  sprintId?: number | null;
  /** `sprintId != null`：验收入口只在迭代详情（PRD §5.3 已登记的产品耦合）。 */
  hasAcceptEntry: boolean;
}

/**
 * 需求级验收核验汇总（`GET /requirements/{id}/acceptance-summary`）。设计 §4.2。
 *
 * <p>恒等式：`accepted = C+D+E+F`、`gateSatisfiedCount = C+D`、
 * `blockingByPriorAccept = E+F`、`blocking = total - gateSatisfiedCount`。
 * **`accepted` 与 `gateSatisfiedCount` 天生不等**（差集恰是 E+F），
 * 任何把二者"修成相等"的改动都是把门禁改没了。</p>
 */
export interface AcceptanceSummaryVO {
  requirementId: number;
  gateEnabled: boolean;
  storyCount: number;
  storiesWithoutAc: number;
  total: number;
  accepted: number;
  /** 六态逐态计数，键为枚举名，七键齐全（没有的态是 0，不是缺键）。 */
  counts: Record<string, number>;
  /** C 态再拆两类（PRD §4.0 禁令 1：不许只给一个"有依据"的布尔值）。 */
  cBasisSplit: Record<string, number>;
  blocking: BlockingAcVO[];
  /** 其中"所属故事未入迭代 → 没有验收入口"的条数。 */
  blockingByNoSprint: number;
  /** 其中"核验启用前完成、需重新验收"的条数（= E + F）。 */
  blockingByPriorAccept: number;
  /**
   * 门禁满足的条数（= C + D）。<b>服务端字段，前端不做任何推导</b>。
   *
   * <p>设计 §4.2 列了该字段。前端原先留了一条"缺字段时按 `counts[C] + counts[D]` 兜底"的
   * 路径，已删除：保留兜底就是保留第二条路，而两条路算的不是同一件事（服务端是逐条 `classify`
   * 的判定结果，前端只是两个计数相加）。分叉时不会报错，只会显示一个与门禁结论不一致的数
   * ——而这张卡片存在的意义正是"提前看到门禁会怎么判"。</p>
   */
  gateSatisfiedCount: number;
  /**
   * 上一版的版本号（"旧的还在哪"必须带 `v{N}`）。`null` = 没有上一版。
   *
   * <p>按设计 §8.6 口径由服务端判定（`active=false` 且小于当前版的最大版），
   * 前端不再从 `GET /feature-versions` 推导——同一口径两份实现，分叉时只会显示"上一版 v3"
   * 而 v3 根本不是上一版。</p>
   */
  previousVersion: number | null;
  /** 上一版是否有过验收（三态：null = 未判定 / true / false）。为 null 时不许渲染前两句。 */
  previousVersionHadAccepted?: boolean | null;
}

/** 一次测试报告接收（依据选择弹窗里可指认的事实记录，`GET /requirements/{id}/reports`）。 */
export interface ReportIngestVO {
  id: number;
  stage?: string | null;
  ownership?: string | null;
  receiptState?: string | null;
  commitSha?: string | null;
  ingestedAt?: string | null;
}

// ---------- 提测管理 ----------
export const submitTestApi = {
  list: (params: any) => client.get('/submit-tests', { params }),
  submit: (featureId: number, remark?: string) =>
    client.post(`/features/${featureId}/submit-test`, { remark }),
  uatComplete: (featureId: number, remark?: string) =>
    client.post(`/features/${featureId}/uat-complete`, { remark }),
  /** ⑫ 提测退回（§3.6，主入口：提测管理页按特性行）。 */
  rejectSubmitTest: (featureId: number, body: PhaseRejectRequest) =>
    client.post<{ code: number; message: string; data: PhaseRejectResponse }>(
      `/features/${featureId}/submit-test/reject`, body,
    ),
  /** ⑬ UAT 退回（§3.6）。 */
  rejectUat: (featureId: number, body: PhaseRejectRequest) =>
    client.post<{ code: number; message: string; data: PhaseRejectResponse }>(
      `/features/${featureId}/uat/reject`, body,
    ),
};

// ---------- 迭代 / Backlog ----------
export const sprintApi = {
  list: () => client.get('/sprints'),
  create: (data: any) => client.post('/sprints', data),
  update: (id: number, data: any) => client.put(`/sprints/${id}`, data),
  remove: (id: number) => client.delete(`/sprints/${id}`),
  stories: (id: number) => client.get(`/sprints/${id}/stories`),
  assignStories: (id: number, storyIds: number[]) =>
    client.post(`/sprints/${id}/user-stories`, { storyIds }),
  removeStory: (id: number, storyId: number) =>
    client.delete(`/sprints/${id}/user-stories/${storyId}`),
  summary: (id: number) => client.get(`/sprints/${id}/summary`),
  meetings: (id: number) => client.get(`/sprints/${id}/meetings`),
  recordMeeting: (id: number, type: string, acSummary: any[]) =>
    client.post(`/sprints/${id}/meetings/${type}`, { acSummary }),
  exportExcel: (id: number) =>
    client.get(`/sprints/${id}/export-excel`, { responseType: 'blob' }),
};
export const backlogApi = {
  list: (keyword?: string) => client.get('/backlog', { params: { keyword } }),
};

// ---------- 投产计划 ----------
export const releaseApi = {
  list: () => client.get('/release-plans'),
  create: (data: any) => client.post('/release-plans', data),
  detail: (id: number) => client.get(`/release-plans/${id}`),
  selectableTree: (id: number) => client.get(`/release-plans/${id}/selectable-tree`),
  addItem: (id: number, itemType: string, itemId: number) =>
    client.post(`/release-plans/${id}/items`, { itemType, itemId }),
  removeItem: (id: number, itemId: number) => client.delete(`/release-plans/${id}/items/${itemId}`),
  advance: (id: number, action: string) => client.post(`/release-plans/${id}/advance`, { action }),
  exportHtml: (id: number, mode?: string) =>
    client.post(`/release-plans/${id}/export-html`, null, { params: mode ? { mode } : {} }),
};

// ---------- Skill / 模板 / 模型 / 审计 ----------
export const skillApi = {
  list: () => client.get('/skills'),
  upload: (skillCode: string, stage: string, file: File) => {
    const form = new FormData();
    form.append('skillCode', skillCode);
    if (stage) form.append('stage', stage);
    form.append('file', file);
    return client.post('/skills', form);
  },
  update: (id: number, data: any) => client.put(`/skills/${id}`, data),
  rebindStage: (id: number, targetStage: string, makeDefault: boolean) =>
    client.put(`/skills/${id}/stage`, { targetStage, makeDefault }),
  setDefault: (id: number) => client.put(`/skills/${id}/default`),
  setStatus: (id: number, enabled: boolean) => client.put(`/skills/${id}/status`, { enabled }),
  remove: (id: number) => client.delete(`/skills/${id}`),
  versions: (id: number) => client.get(`/skills/${id}/versions`),
  /**
   * 重建内容基线（P0-2b）：把当前库里的正文签成该版本的新基线，解开装配期 422 死路。
   * 仅平台管理员（权限点 skill:rebaseline）。这是显式动作，后端不会自动重算。
   */
  rebaselineVersion: (id: number, versionId: number) =>
    client.post(`/skills/${id}/versions/${versionId}/rebaseline`),
  /**
   * 版本启停（A7 前置）。仅平台管理员（权限点 skill:version-ops）。
   * 回执里的 blockedNextRun=true 表示停的正是默认版本，下一次装配会阻断。
   */
  setVersionStatus: (id: number, versionId: number, enabled: boolean) =>
    client.put(`/skills/${id}/versions/${versionId}/status`, { enabled }),
  /**
   * 换版（A7「换版需确认」）。显式传版本号，不提供"换到最新"这种隐式写法——
   * 用户必须知道自己换到哪一版。仅平台管理员（权限点 skill:version-ops）。
   */
  setDefaultVersion: (id: number, version: string) =>
    client.put(`/skills/${id}/default-version`, { version }),
  /**
   * 给已有 Skill 追加一个版本（A7 前置）。
   * 注意：追加**不会**改默认版本——新版本要生效必须再调 setDefaultVersion。
   * 用 POST /skills 是加不了版本的：那个接口对已存在的编码一律 409。
   */
  addVersion: (id: number, file: File) => {
    const form = new FormData();
    form.append('file', file);
    return client.post(`/skills/${id}/versions`, form);
  },
};
export const templateApi = {
  list: (type: string) => client.get('/templates', { params: { type } }),
  upload: (type: string, name: string, file: File) => {
    const form = new FormData();
    form.append('type', type);
    form.append('name', name);
    form.append('file', file);
    return client.post('/templates', form);
  },
  setDefault: (id: number) => client.put(`/templates/${id}/default`),
  setStatus: (id: number, active: boolean) => client.put(`/templates/${id}/status`, { active }),
  remove: (id: number) => client.delete(`/templates/${id}`),
};
export const modelApi = {
  list: () => client.get('/model-configs'),
  save: (data: any) => client.post('/model-configs', data),
  remove: (id: number) => client.delete(`/model-configs/${id}`),
  /**
   * 连通性测试（v1.2）：发一次最小请求，结果**不落库**。
   *
   * <p>不落库是刻意的：否则「测通过一次」会被当成持久状态，掩盖之后 key 失效。
   * 失败不抛异常，返回 `ok=false` + 分类文案，供表格内联展示。</p>
   */
  test: (id: number) => client.post(`/model-configs/${id}/test`),
};
/**
 * 通用分页响应（对齐后端 `com.bank.aird.dto.repo.PageVO`：`records/total/page/size`）。
 *
 * <p>`page` 1 起（与 AntD Table `current` 一致）；`size` 由后端钳制在 1..100。</p>
 */
export interface PageVO<T> {
  records: T[];
  total: number;
  page: number;
  size: number;
}

/**
 * 审计日志行（`GET /api/v1/audit-logs` 的 `records` 项，契约见 ARCH §5.1）。
 *
 * <p>`stageFrom/stageTo` 是原始枚举名（可能为 null）；页面展示用服务端解析好的
 * `stageFromLabel/stageToLabel`，前端不维护枚举映射。`detailJson` 仅保留在响应里，
 * 页面<b>不展示、不展开</b>（审计页只读列表）。</p>
 */
export interface AuditLogVO {
  id: number;
  requirementId: number | null;
  /** 需求编号 / 标题（后端批量补齐；null = 系统级或需求已删除）。 */
  requirementCode: string | null;
  requirementTitle: string | null;
  actorId: number | null;
  actorName: string | null;
  action: string;
  stageFrom: string | null;
  stageTo: string | null;
  stageFromLabel: string | null;
  stageToLabel: string | null;
  detailJson: string | null;
  createdAt: string;
}

/** 审计日志分页查询参数（全部可选；不传时后端取第 1 页 20 条）。 */
export interface AuditLogQuery {
  page?: number;
  size?: number;
  /** 精确需求 ID（旧参数保留）。 */
  requirementId?: number;
  /** 需求编号 / 标题模糊（纯数字同时精确匹配 ID）。 */
  requirementKeyword?: string;
  /** 动作码精确匹配。 */
  action?: string;
  /** 时间下界（含），ISO-8601 带偏移。 */
  from?: string;
  /** 时间上界（含），ISO-8601 带偏移。 */
  to?: string;
}

/**
 * 审计日志（只读 + 服务端分页）。
 *
 * <p>请求带 `silent`：失败由审计页自己渲染「加载失败 + 重试」，不弹全局英文原文；
 * 30 万行场景下前端不做全量拉取，也不做二次过滤。</p>
 */
export const auditApi = {
  list: (params?: AuditLogQuery) =>
    client.get<{ code: number; message: string; data: PageVO<AuditLogVO> }>('/audit-logs', {
      ...SILENT,
      params: {
        ...(params?.page != null ? { page: params.page } : {}),
        ...(params?.size != null ? { size: params.size } : {}),
        ...(params?.requirementId != null ? { requirementId: params.requirementId } : {}),
        ...(params?.requirementKeyword ? { requirementKeyword: params.requirementKeyword } : {}),
        ...(params?.action ? { action: params.action } : {}),
        ...(params?.from ? { from: params.from } : {}),
        ...(params?.to ? { to: params.to } : {}),
      },
    }),
};

// ---------- 系统运行状态（只读：数据库状态） ----------
/**
 * 连接池实时指标（HikariCP；后端非 Hikari 池时整个 `pool` 为 null）。
 */
export interface DbStatusPoolVO {
  active: number | null;
  idle: number | null;
  total: number | null;
  max: number | null;
  waiting: number | null;
}

/**
 * Flyway 迁移状态（Flyway 未启用时整个 `flyway` 为 null）。
 */
export interface DbStatusFlywayVO {
  currentVersion: string | null;
  appliedCount: number | null;
  pendingCount: number | null;
}

/**
 * 数据库状态只读视图（后端 `GET /api/v1/system/db-status`，权限点 `system:config`）。
 *
 * <p>**只读**：不含账号口令（`url` 已由后端脱敏），前端也不提供任何「修改连接」入口——
 * 切换数据库只能改环境变量后重启。字段可能为 null（后端逐字段容错），页面统一显示「—」。</p>
 */
export interface DbStatusVO {
  databaseProduct: string | null;
  databaseVersion: string | null;
  driverName: string | null;
  url: string | null;
  pool: DbStatusPoolVO | null;
  flyway: DbStatusFlywayVO | null;
  tableCount: number | null;
  uptimeSeconds: number | null;
}

/**
 * 系统运行状态（只读）。
 *
 * <p>与 `systemConfigApi`（5 组运行配置）互补：本组回答「当前连的到底是哪个库」，
 * 数据来自运行时 DatabaseMetaData / Hikari 池 / Flyway 历史。</p>
 */
export const systemApi = {
  /** 数据库状态（只读；仅平台管理员，权限点 system:config）。 */
  dbStatus: () => client.get('/system/db-status'),
};

// ---------- 打回流程（去向选择 / 打回记录 / 生成状态 / ④ 版本化 / ⑫⑬ 退回） ----------
// 类型与展示元数据定义见 ./reject.ts（对应 docs/system_design.md §三），
// 请求实现统一在本文件的 requirementApi / submitTestApi / storyApi 分组内。
export {
  MAX_REJECT_ROUNDS,
  REJECT_OPTIONS_BY_STAGE,
  REJECT_TARGET_LABEL,
  REJECT_TO_LABEL,
  ESCALATION_LABEL,
  GENERATION_STATE_LABEL,
  STAGE_ACTION_LABEL,
  STAGE_API_KEY,
  rejectOptionsOf,
  defaultRejectTarget,
  isForcedManualRound,
  consecutiveRejects,
  latestReject,
  formatTime,
  formatTimeSeconds,
} from './reject';
export type {
  EscalationLevel,
  FeatureVersionRollbackResponse,
  FeatureVersionVO,
  GenerationRetryResponse,
  GenerationState,
  GenerationStatusVO,
  GenerationTaskVO,
  GenerationTrigger,
  PhaseRejectRequest,
  PhaseRejectResponse,
  RejectOption,
  RejectRequest,
  RejectResponse,
  RejectStageKey,
  RejectTarget,
  RejectTo,
  StageApprovalRecord,
  VersionedArtifactFields,
} from './reject';

// ---------- 仓库域（批①：仓库注册中心 / 档案 / 记忆 / 关联 / 牵头人 / 跨仓库协调） ----------
// 分组定义见 ./repo.ts，此处统一 re-export，保持 `index.ts` 为单一 API 入口。
export {
  repoApi,
  repoProfileApi,
  repoIndexApi,
  repoLeaderApi,
  repoLinkApi,
  crossRepoApi,
  identityApi,
  LEADER_SOURCE_LABEL,
  REPO_TYPE_OPTIONS,
  REPO_STATUS_OPTIONS,
} from './repo';
export type { RepoListParams, RepoOption } from './repo';

// ---------- 代码生成 / 提交身份 / 凭据 / 认领（批②） ----------
// 按域分组定义，见 ./codeGen.ts / ./identity.ts / ./credential.ts / ./claim.ts。
export {
  codeGenApi,
  CODEGEN_STATUS_LABEL,
  MODE_A_STEPS,
  MODE_B_STEPS,
} from './codeGen';
export type {
  CodeGenTaskCreateParams,
  CodeGenModeValue,
  CodegenConfigUpdateParams,
  GitlabUpdateParams,
} from './codeGen';

// 身份档位文案（原 IDENTITY_CHECK_LABEL）已从 api 层移除，唯一来源是 utils/identityClaim.ts
// —— 它承载的是「OK 只等于作者自述，不是平台已验证」这条口径，不能有两份。
export { identityApi as identityDomainApi, IDENTITY_PATH_OPTIONS } from './identity';
export type { GitIdentityUpdateParams, GitIdentityConfigParams } from './identity';

export { credentialApi, CREDENTIAL_STATUS_LABEL } from './credential';
export type {
  GitCredentialBindParams,
  GitCredentialTypeValue,
  CredentialConfigUpdateParams,
} from './credential';

export {
  claimApi,
  CLAIM_STATUS_LABEL,
  CLAIM_STATUS_COLOR,
  REMIND_CHANNEL_OPTIONS,
} from './claim';
export type {
  ClaimExceptionDisposeParams,
  ConsistencyCheckParams,
  ClaimConfigUpdateParams,
} from './claim';
