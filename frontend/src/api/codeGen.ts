import client from './client';
import { applyTaskOrder } from '../utils/codegenTaskOrder';

/**
 * 代码生成域 API（批②：双模式任务 / 分支登记 / GitLab 回查 / 身份与元数据 / 系统配置）。
 *
 * <p>对齐 07 增量架构 §9.5（接口 31~39）、§9.7（接口 44）、§21.3；08 增量 PRD §6.4 / §6.5 / §6.8。
 * 所有写操作权限点由后端 {@code @PreAuthorize} 强校验。</p>
 */

/** 代码生成模式：平台自动 / 本地 Agent。 */
export type CodeGenModeValue = 'PLATFORM' | 'LOCAL';

/** 创建代码生成任务入参。 */
export interface CodeGenTaskCreateParams {
  requirementId: number;
  mode: CodeGenModeValue;
  /** 目标仓库（可空：空则由 ReqRepoLink 解析）。 */
  repoIds?: number[];
}

/** GitLab 连接配置更新入参（token/webhookSecret 为空表示保持原值）。 */
export interface GitlabUpdateParams {
  enabled?: boolean;
  mock?: boolean;
  endpoint?: string;
  token?: string;
  webhookSecret?: string;
  defaultBranch?: string;
  timeoutSeconds?: number;
}

/** 代码生成系统配置更新入参（null 项不改；敏感开关开启需 authorizationRef）。 */
export interface CodegenConfigUpdateParams {
  maxConcurrency?: number;
  queueCapacity?: number;
  lockTtlSeconds?: number;
  lockStore?: string;
  gitlab?: GitlabUpdateParams;
  embeddingEnabled?: boolean;
  retrievalMode?: string;
  retrievalStrategy?: string;
  identityPath?: string;
  allowServiceAccountImpersonation?: boolean;
  claimRequireAllRepos?: boolean;
  multiRepoStrategy?: string;
  rejectRollbackNode?: string;
  retryDefault?: number;
  /** 敏感开关开启时的特例授权引用（授权人/授权时间/授权范围）。 */
  authorizationRef?: string;
}

/**
 * 代码生成配置视图（对应后端 `CodegenConfigVO`，此处只列前端会读的字段）。
 *
 * <p>`configLoadedFromDb` 是 v1.3 加的：本次运行<b>是否真的从库（`codegen_config`）读到了配置</b>。
 * `false` 有两种情形——首次运行库里还没有行，或上次的配置读不出来（后端已 `log.error` 并回落
 * `application.yml`）。前端必须把它显示出来：静默回落正是「看起来配好了、其实是默认值」的成因。</p>
 */
export interface CodegenConfigVO {
  maxConcurrency?: number;
  queueCapacity?: number;
  lockTtlSeconds?: number;
  lockStore?: string;
  gitlab?: {
    enabled?: boolean;
    mock?: boolean;
    endpoint?: string;
    tokenMasked?: string;
    webhookSecretMasked?: string;
    defaultBranch?: string;
    timeoutSeconds?: number;
  };
  embeddingEnabled?: boolean;
  retrievalMode?: string;
  retrievalStrategy?: string;
  identityPath?: string;
  allowServiceAccountImpersonation?: boolean;
  serviceAccountAuthorizationRef?: string;
  claimRequireAllRepos?: boolean;
  multiRepoStrategy?: string;
  rejectRollbackNode?: string;
  retryDefault?: number;
  /** 本次运行是否从库中读到配置；false = 当前显示的是 application.yml 默认值。 */
  configLoadedFromDb?: boolean;
}

/** 代码生成双模式 + 回查 + 身份/元数据 + 系统配置。 */
export const codeGenApi = {
  // ---- 任务（接口 31~33） ----
  create: (data: CodeGenTaskCreateParams) => client.post('/code-gen/tasks', data),
  task: (id: number) => client.get(`/code-gen/tasks/${id}`),
  /**
   * 需求下全部代码生成任务（按仓库）。
   *
   * <p><b>顺序在前端定为「最新的在前」</b>：后端 `findByRequirementId` 没有 `OrderBy`，
   * 接口按插入顺序返回，第一行是最老那条。而 `CodeGenModePanel` 的 `tasks[0]` 同时决定
   * 「显示哪条任务」和「拿谁的 `skillRunId` 去查产出归属」——顺序不定，徽标就会拿一个
   * 从没跑过的任务去问留痕，把真跑过真实模型的 ⑤ 显示成「未确认」。
   * 细节与实测数据见 `utils/codegenTaskOrder.ts` 顶部注释。</p>
   *
   * <p>排序放在接口层，让三个消费点（`CodeGenModePanel` / `CodeGenStagePanel` /
   * `DeliverySetting`）看到同一语义，不靠各页面自己记得排。</p>
   */
  tasksOfRequirement: (reqId: number) =>
    client.get(`/requirements/${reqId}/code-gen/tasks`).then((resp) => {
      resp.data = applyTaskOrder(resp.data);
      return resp;
    }),

  // ---- 模式B 分支登记 / 手动确认（接口 34~35） ----
  /** 登记分支：携带 branchName → WAIT_MANUAL_CONFIRM；不携带 → 进入登记环节（BLOCKED → WAIT_REGISTER）。 */
  registerBranch: (id: number, branchName?: string) =>
    client.post(`/code-gen/tasks/${id}/register-branch`, { branchName }),
  confirmLocal: (id: number, branchName?: string, comment?: string) =>
    client.post(`/code-gen/tasks/${id}/confirm-local`, { branchName, comment }),

  // ---- GitLab 回查（接口 36~37） ----
  verify: (id: number) => client.post(`/code-gen/tasks/${id}/verify`),
  /**
   * 「核对提交」：提交结果未知（`COMMIT_UNCONFIRMED`）时按分支上的文件内容哈希去认领那次提交。
   *
   * <p>返回 `CommitVerifyVO{outcome, outcomeLabel}`，四种结论：
   * `CLAIMED` / `BRANCH_EMPTY` / `MISMATCH` / `NOT_APPLICABLE`。
   * 前端不做二次判断，直接展示后端给的中文结论（`outcomeLabel`）。</p>
   */
  verifyCommit: (id: number) => client.post(`/code-gen/tasks/${id}/verify-commit`),
  verifyRecords: (id: number) => client.get(`/code-gen/tasks/${id}/verify-records`),

  /**
   * 路径C 形态1：下载补丁包（zip：README / COMMIT_MSG / manifest / files / patches）。
   *
   * <p>平台生成、人本地提交。下载后请原样 `git apply` 并 push——回查会按 manifest 逐文件比 sha256，
   * 改一个字节都会判不一致（理由里点名路径）。</p>
   *
   * <p><b>为什么这里要自己解 blob 错误</b>：本接口是 `responseType: 'blob'`，失败时
   * `error.response.data` 是一个 <b>Blob</b> 而不是对象。全局拦截器取的是
   * `error.response?.data?.message`（见 client.ts），对 Blob 取 `.message` 恒为 `undefined`，
   * 于是界面只剩一句「Request failed with status code 409」。后端写好的那几句
   * （「该任务没有落库的生成产物…」「读不到基线，无法判断新增还是修改…」出自 PatchBundleService；
   * 「读不到内容，无法判定…」出自 GeneratedContentVerifier）
   * 就一句也到不了人眼前——「值算得出来但没接上线」的又一例。
   * 所以在 API 层把 Blob 解回 JSON 并<b>交回拦截器</b>，任何调用方都受益，而不是只修某一个面板。</p>
   */
  patchBundle: async (id: number) => {
    try {
      return await client.post(`/code-gen/tasks/${id}/patch-bundle`, {}, { responseType: 'blob' });
    } catch (e: any) {
      const data = e?.response?.data;
      if (data instanceof Blob) {
        try {
          const j = JSON.parse(await data.text());
          // 只有拿到 message 才交回去；否则（代理页/HTML）保留原样，别伪造一个空提示
          if (j?.message) e.response.data = j;
        } catch {
          /* 非 JSON（反代错误页 / 登录页），保留原样 */
        }
      }
      throw e;
    }
  },

  // ---- 终止 / 重试（接口 38~39） ----
  terminate: (id: number, reason?: string) =>
    client.post(`/code-gen/tasks/${id}/terminate`, { reason }),
  retry: (id: number) => client.post(`/code-gen/tasks/${id}/retry`),

  // ---- 提交身份 / 元数据（接口 53~54） ----
  commitMetaPreview: (id: number) => client.get(`/code-gen/tasks/${id}/commit-meta/preview`),
  identitySnapshot: (id: number) => client.get(`/code-gen/tasks/${id}/identity-snapshot`),

  // ---- 系统配置（接口 44，仅 system:config） ----
  getConfig: () => client.get('/system/codegen-config'),
  updateConfig: (data: CodegenConfigUpdateParams) => client.put('/system/codegen-config', data),
  /**
   * 恢复默认：删掉落库那一行配置，回落 `application.yml`（后端同步把内存也回退，无需重启）。
   *
   * <p>没有这个入口，一旦在界面里录错值就无法自证——接口永远显示那个错值，而库里那行也没人能看见。</p>
   */
  resetConfig: () => client.delete<{ data: CodegenConfigVO }>('/system/codegen-config/persisted'),
};

/** 代码生成状态展示文案（对齐 CodeGenStatus）。 */
export const CODEGEN_STATUS_LABEL: Record<string, string> = {
  PENDING: '待启动',
  MODE_SELECTED: '模式已选择',
  GENERATING: '生成中',
  GENERATED: '已生成',
  PUSHED: '已推送分支',
  MR_CREATED: '已建 MR',
  REVIEWING: '代码评审中',
  BLOCKED: '模式B 阻断',
  WAIT_REGISTER: '待登记分支',
  WAIT_MANUAL_CONFIRM: '待手动确认',
  VERIFYING: '回查中',
  VERIFIED: '回查通过',
  BLOCKED_VERIFY_FAILED: '回查失败阻断',
  WAIT_APPROVE: '待 approve 认领',
  CLAIMED: '已认领',
  CLAIM_EXCEPTION: '认领异常',
  COMMIT_UNCONFIRMED: '提交待核对',
  FAILED: '失败',
  TERMINATED: '已终止',
};

/** 模式A 状态流转（对齐架构 §2.3 状态机）。 */
export const MODE_A_STEPS: { k: string; l: string }[] = [
  { k: 'MODE_SELECTED', l: '已选模式' },
  { k: 'GENERATING', l: '生成中' },
  { k: 'GENERATED', l: '已生成' },
  { k: 'PUSHED', l: '已推分支' },
  { k: 'MR_CREATED', l: '已建MR' },
  { k: 'REVIEWING', l: '评审中' },
];

/** 模式B 状态流转（对齐架构 §2.3 状态机）。 */
export const MODE_B_STEPS: { k: string; l: string }[] = [
  { k: 'BLOCKED', l: '已阻断' },
  { k: 'WAIT_REGISTER', l: '待登记分支' },
  { k: 'WAIT_MANUAL_CONFIRM', l: '待手动确认' },
  { k: 'VERIFYING', l: '回查核验中' },
  { k: 'VERIFIED', l: '已核验通过' },
];
