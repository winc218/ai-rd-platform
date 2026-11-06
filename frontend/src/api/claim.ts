import client from './client';

/**
 * 认领与催办域 API（批②：认领详情 / 需求认领汇总 / 回查 / approve 记录 / 异常处置 / 催办 / 巡检 / 配置）。
 *
 * <p>对齐 07 增量架构 §18（认领设计）、§19（催办）、§21.4（接口 55~63、70）；08 增量 PRD §4M、§6.7C。
 *
 * <p><b>设计硬约束</b>：approve 在 GitLab 端由牵头人执行，平台<b>只回查感知</b>，
 * 平台侧<b>不提供</b>「approve 按钮」；{@code claim:manage} 仅用于回查/异常处置。写操作权限点由后端强校验。</p>
 */

/** 认领异常处置入参。 */
export interface ClaimExceptionDisposeParams {
  /** {@code REWAIT}（重新等待）/ {@code TERMINATE}（终止）。 */
  action: 'REWAIT' | 'TERMINATE';
  comment?: string;
}

/** 认领一致性巡检入参（可空 = 全量巡检）。 */
export interface ConsistencyCheckParams {
  requirementId?: number;
  repoId?: number;
}

/** 认领 / 催办配置更新入参（null 项不改）。 */
export interface ClaimConfigUpdateParams {
  enforceClaim?: boolean;
  remindDays?: number;
  remindIntervalHours?: number;
  channels?: string[];
  ccAdmin?: boolean;
  requiredApprovals?: number;
  requireAllRepos?: boolean;
}

/** 认领与催办（回查感知，非 approve 本身）。 */
export const claimApi = {
  // ---- 认领详情 / 需求汇总（接口 55~56） ----
  detail: (taskId: number) => client.get(`/code-gen/tasks/${taskId}/claim`),
  ofRequirement: (reqId: number) => client.get(`/requirements/${reqId}/claims`),

  // ---- 手动刷新回查（接口 57） ----
  refresh: (taskId: number) => client.post(`/code-gen/tasks/${taskId}/claim/refresh`),

  // ---- approve 回查记录（接口 58） ----
  approvalRecords: (taskId: number) => client.get(`/code-gen/tasks/${taskId}/mr-approval-records`),

  // ---- 异常处置（接口 59） ----
  disposeException: (taskId: number, data: ClaimExceptionDisposeParams) =>
    client.post(`/code-gen/tasks/${taskId}/claim/exception-dispose`, data),

  // ---- 手动催办 / 催办记录（接口 60~61） ----
  remind: (taskId: number) => client.post(`/code-gen/tasks/${taskId}/remind`),
  remindRecords: (taskId: number) => client.get(`/code-gen/tasks/${taskId}/remind-records`),

  // ---- 待认领超时（接口 62，运营排查） ----
  pending: (minWaitDays = 0) => client.get('/requirements/claims/pending', { params: { minWaitDays } }),

  // ---- 认领 / 催办配置（接口 63） ----
  getConfig: () => client.get('/system/claim-config'),
  updateConfig: (data: ClaimConfigUpdateParams) => client.put('/system/claim-config', data),

  // ---- 一致性巡检（接口 70） ----
  consistencyCheck: (data?: ConsistencyCheckParams) =>
    client.post('/claim/consistency-check/run', data || {}),
};

/** 认领状态展示文案（对齐 ClaimStatus：WAIT_APPROVE/CLAIMED/CLAIM_EXCEPTION/TERMINATED）。 */
export const CLAIM_STATUS_LABEL: Record<string, string> = {
  WAIT_APPROVE: '待 approve',
  CLAIMED: '已认领',
  CLAIM_EXCEPTION: '认领异常',
  TERMINATED: '已终止',
};

/** 认领状态色（对齐原型状态色：WAIT_APPROVE 金 / CLAIMED 绿 / CLAIM_EXCEPTION 红）。 */
export const CLAIM_STATUS_COLOR: Record<string, string> = {
  WAIT_APPROVE: 'gold',
  CLAIMED: 'green',
  CLAIM_EXCEPTION: 'red',
  TERMINATED: 'default',
};

/** 催办渠道选项。 */
export const REMIND_CHANNEL_OPTIONS = [
  { value: 'IN_APP', label: '站内 IN_APP' },
  { value: 'EMAIL', label: '邮件 EMAIL' },
  { value: 'IM', label: '企业 IM' },
];
