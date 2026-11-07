import client from './client';

/**
 * 仓库域 API（批①：仓库注册中心 + 档案 + 记忆 + 关联 + 牵头人 + 跨仓库协调）。
 *
 * 分组导出，沿用 `src/api/index.ts` 既有风格：以域为单位导出对象，命名与后端
 * Controller（07 §9 / §21）一一对应。所有写操作权限点由后端 @PreAuthorize 强校验。
 */

/** 仓库列表/详情筛选参数。 */
export interface RepoListParams {
  keyword?: string;
  type?: string;
  status?: string;
}

/** 仓库下拉选项项（低权限 /repos/options 返回，仅启用仓库的最小字段集）。 */
export interface RepoOption {
  id: number;
  name: string;
  repoKey: string;
  type?: string;
  status?: string;
}

/** 仓库注册中心（对齐 07 §9.1 接口 1~11）。 */
export const repoApi = {
  list: (params?: RepoListParams) => client.get('/repos', { params }),
  /**
   * 仓库下拉选项（低权限：仅需登录）。用于关联/交付设定等选择场景，
   * 修复需求管理员无 repo:manage 时下拉为空的 403；仅返回启用仓库的最小非敏感字段。
   */
  options: () => client.get<{ data: RepoOption[] }>('/repos/options'),
  detail: (id: number) => client.get(`/repos/${id}`),
  create: (data: any) => client.post('/repos', data),
  update: (id: number, data: any) => client.put(`/repos/${id}`, data),
  setStatus: (id: number, status: string) => client.put(`/repos/${id}/status`, { status }),
  /** 删除仓库：被引用不可删（409）；`confirm=true` 表示已二次确认。 */
  remove: (id: number, confirm: boolean) => client.delete(`/repos/${id}`, { params: { confirm } }),
  // 模块清单（9.1 接口 7~11）
  modules: (id: number) => client.get(`/repos/${id}/modules`),
  createModule: (id: number, data: any) => client.post(`/repos/${id}/modules`, data),
  updateModule: (id: number, mid: number, data: any) => client.put(`/repos/${id}/modules/${mid}`, data),
  removeModule: (id: number, mid: number) => client.delete(`/repos/${id}/modules/${mid}`),
  /** 从全量索引自动导入模块清单（人工可再编辑）。 */
  importModules: (id: number) => client.post(`/repos/${id}/modules/import`),
};

/** 仓库档案（对齐 07 §9.2 接口 12~16）。 */
export const repoProfileApi = {
  /** AI 草拟档案（生成待确认草稿）。 */
  draft: (id: number) => client.post(`/repos/${id}/profile/draft`),
  /** 当前待确认草稿（可空 → data 为 null）。 */
  currentDraft: (id: number) => client.get(`/repos/${id}/profile/draft/current`),
  /** 人工确认并固化档案（权限点 repo:profile-confirm）。 */
  confirm: (id: number, data: { draftId?: number; editedContent?: Record<string, any> }) =>
    client.post(`/repos/${id}/profile/confirm`, data),
  /** 当前已确认档案（推理基线）。 */
  active: (id: number) => client.get(`/repos/${id}/profile`),
  /** 档案版本历史。 */
  history: (id: number) => client.get(`/repos/${id}/profile/history`),
};

/** 仓库记忆（三层，对齐 07 §9.3 接口 17~20）。 */
export const repoIndexApi = {
  full: (id: number, branch?: string) => client.post(`/repos/${id}/index/full`, { branch }),
  status: (id: number) => client.get(`/repos/${id}/index/status`),
  incremental: (id: number, data?: any) => client.post(`/repos/${id}/index/incremental`, data || {}),
  changes: (id: number, page = 0, size = 20) =>
    client.get(`/repos/${id}/index/changes`, { params: { page, size } }),
};

/** 仓库级牵头人（对齐 07 §21.2 接口 49~51）。 */
export const repoLeaderApi = {
  list: (id: number) => client.get(`/repos/${id}/leaders`),
  assign: (id: number, data: { leaderId: number; requirementId?: number; userStoryId?: number }) =>
    client.post(`/repos/${id}/leaders`, data),
  remove: (id: number, leaderRowId: number) => client.delete(`/repos/${id}/leaders/${leaderRowId}`),
};

/** 需求/故事 ↔ 仓库关联（对齐 07 §9.4 接口 22~30）。 */
export const repoLinkApi = {
  // 需求级（粗定）
  listReq: (reqId: number) => client.get(`/requirements/${reqId}/repo-links`),
  inferReq: (reqId: number) => client.post(`/requirements/${reqId}/repo-links/infer`),
  addReq: (reqId: number, data: { repoId: number; modulePath?: string; reason?: string }) =>
    client.post(`/requirements/${reqId}/repo-links`, data),
  removeReq: (reqId: number, linkId: number) => client.delete(`/requirements/${reqId}/repo-links/${linkId}`),
  /** 确认需求涉及仓库清单（人工卡点，权限点 repo:link-confirm）。 */
  confirmReq: (reqId: number) => client.post(`/requirements/${reqId}/repo-links/confirm`),
  /** AI 建议 vs 人工修正留痕（权限点 repo:manage）。 */
  auditReq: (reqId: number) => client.get(`/requirements/${reqId}/repo-links/audit`),
  // 故事级（精调）
  listStory: (storyId: number) => client.get(`/user-stories/${storyId}/repo-links`),
  inferStory: (storyId: number) => client.post(`/user-stories/${storyId}/repo-links/infer`),
  addStory: (storyId: number, data: { repoId: number; modulePath?: string; reason?: string }) =>
    client.post(`/user-stories/${storyId}/repo-links`, data),
  removeStory: (storyId: number, linkId: number) =>
    client.delete(`/user-stories/${storyId}/repo-links/${linkId}`),
  // 人工覆盖（保留 aiSuggestedRepoJson 留痕）
  override: (linkId: number, data: { repoId: number; modulePath?: string }) =>
    client.put(`/repo-links/${linkId}/override`, data),
};

/**
 * ④ 门禁状态真值（P0#2）。
 *
 * <p>后端 `GET /requirements/{id}/repo-scope` 只是把 `RepoScopeResolver` 的判定结果透出，
 * **不新增判定逻辑**。前端据此展示「未关联仓库 / 待确认 / 已确认 / 状态未知」四态；
 * 阻断条件只认 `linkCount === 0`，`confirmed === false` 只做中性提示，真正拦截由后端 409 决定。</p>
 */
export interface RepoScopeVO {
  requirementId: number;
  linkCount: number;
  manuallyConfirmed: boolean;
  confirmed: boolean;
}

export const repoScopeApi = {
  /** 失败静默：拿不到状态时页面显示「状态未知」，不弹全局错误、不误报未确认。 */
  get: (reqId: number) => client.get(`/requirements/${reqId}/repo-scope`, { silent: true } as any),
};

/** 跨仓库协调（对齐 07 §9.6 接口 40~42）。 */
export const crossRepoApi = {
  dependencies: (reqId: number) => client.get(`/requirements/${reqId}/repo-dependencies`),
  addDependency: (reqId: number, data: any) => client.post(`/requirements/${reqId}/repo-dependencies`, data),
  updateStatus: (id: number, status: string) => client.put(`/repo-dependencies/${id}/status`, { status }),
};

/** 提交身份预览（对齐 07 §21.2 接口 52）。批②迁至 ./identity，此处 re-export 保持兼容。 */
export { identityApi } from './identity';

/** 牵头人解析来源枚举（LeaderSource）展示文案。 */
export const LEADER_SOURCE_LABEL: Record<string, string> = {
  STORY: '故事级 STORY',
  REPO: '仓库级 REPO',
  REQ: '需求级 REQ',
  NONE: '未指定牵头人',
};

/** 仓库类型下拉选项（对齐 RepoType 枚举）。 */
export const REPO_TYPE_OPTIONS = [
  { value: 'BACKEND', label: '后端 BACKEND' },
  { value: 'FRONTEND', label: '前端 FRONTEND' },
  { value: 'BATCH', label: '批量 BATCH' },
  { value: 'OTHER', label: '其他 OTHER' },
];

/** 仓库状态下拉选项（对齐 RepoStatus 枚举）。 */
export const REPO_STATUS_OPTIONS = [
  { value: 'ACTIVE', label: '启用 ACTIVE' },
  { value: 'DISABLED', label: '停用 DISABLED' },
  { value: 'INDEXING', label: '索引中 INDEXING' },
  { value: 'INDEX_FAILED', label: '索引失败 INDEX_FAILED' },
];
