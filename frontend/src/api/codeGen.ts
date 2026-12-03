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

/**
 * 一条已落库的生成产物（`GET /api/v1/code-gen/tasks/{id}/files` 的列表项）。
 *
 * <p><b>不含正文</b>：这个端点的语义是「清单」（勾选用），不是内容接口。正文仍由
 * `patch-bundle` 负责——那里有成套的护栏（整包、按 manifest 逐文件比 sha256）。</p>
 */
export interface CodeGenFileVO {
  /** 仓库内相对路径（`(task_id, file_path)` 唯一）。 */
  path: string;
  /** 内容 SHA-256（小写十六进制）；重做前用作 `expectedSha256` 乐观校验。 */
  sha256: string;
  /** `create` / `update` / `delete` / `BINARY_UNSUPPORTED`（后者<b>不可被选为重做目标</b>）。 */
  changeHint: string;
  /**
   * 内容字节数（UTF-8）。<b>为空内容是 `null`，不是 `0`</b>：`content == null` 有二进制行与
   * 删除项两种情形，它们不是「零字节的空文件」。渲染成 `0 B` 会让人以为这个文件可以随便重做，
   * 而它恰恰是不能重做的那一类。所以调用方必须把 null 显示成「未知」，不能兜底成 0。
   */
  size: number | null;
}

/** 「按文件重做」请求体（对齐后端 `FileRetryRequest`）。 */
export interface FileRetryParams {
  /** 要重做的仓库内相对路径；必须都在该任务的产物里（空白/重复项由服务端归一后丢弃）。 */
  paths: string[];
  /**
   * <b>可选</b>的乐观校验：`path → 期望的 sha256`（映射，不是单个字符串）。
   *
   * <p>为什么是映射：一次可以勾多个文件，单个值只能覆盖一个；只勾一个时这份映射就一个键，
   * 成本为零。传了就要求库内当前 sha256 与之逐字相同，不同即 409「产物已被改变」——
   * 它挡的是「清单是几分钟前读的，期间别人重做过一轮」。不传 = 不做该校验。</p>
   */
  expectedSha256?: Record<string, string>;
  /** 为什么重做这几个文件。<b>只进审计</b>，不参与任何判定。 */
  reason?: string;
}

/**
 * 「按文件重做」结果（对齐后端 `FileRetryVO`）。
 *
 * <p><b>三态不能压成「成功/失败」</b>：`PARTIAL` 是「勾选的有文件没回来，但已更新的照常合并、
 * 不回滚」——做成「要么全成要么全不动」会让用户白等一轮模型调用。反过来，
 * <b>「未返回」绝不等于「完成」</b>：漏掉的那个文件在导出包里缺席，直到 `git apply` 后回查
 * 才判缺失，那时人已经把 commit 推上去了。</p>
 *
 * <p>字段粒度也是刻意的：`updated` / `unchanged` 是数（用户只需知道改了几个），
 * `extraDiscarded` / `missing` 是<b>路径清单</b>（对应两个不同动作：再点一次 / 把那几个也勾上）。
 * 只给数字，用户无从下手。</p>
 */
export interface FileRetryVO {
  /** `SUCCESS`（missing 空）/ `PARTIAL`（missing 非空）/ `FAILED`（模型返回空或异常）。 */
  result: string;
  /** 本次之后该任务的 `file_retry_round`（<b>只在真的写入时 +1</b>）。 */
  round: number;
  /** 实际写入并被采纳的路径数。 */
  updated: number;
  /** 模型返回了、但内容与旧行逐字节相同（因此<b>没有写库</b>）的路径数。 */
  unchanged: number;
  /** 模型返回了、但用户没勾且内容真的变了、因此被丢弃的路径（未落库）。 */
  extraDiscarded: string[];
  /** 用户勾了、但模型没返回的路径（行保持原样，`result` 因此不是 SUCCESS）。 */
  missing: string[];
}

/**
 * 改动计划（P0-1）。
 *
 * <p><b>字段叫 `changePlanId` 不叫 `planId`</b>：任务上的 `planId` 是**投产计划**，
 * 两者是完全不同的东西，同名会在日志与代码里互相冒充。</p>
 */
export interface ChangePlanVO {
  id: number;
  taskId: number;
  /** `PENDING`（等确认）/ `CONFIRMED`（已确认，正在或已经生成）/ `ABANDONED`（人放弃）。 */
  status: string;
  items: ChangePlanItemVO[];
  /** 生成时被丢弃的越界路径（`、`分隔）；未生成时为 null。 */
  extraDiscarded?: string | null;
  modelName?: string | null;
  confirmedBy?: string | null;
  confirmedAt?: string | null;
  createdAt?: string | null;
}

/** 计划里的一行。 */
export interface ChangePlanItemVO {
  path: string;
  /** 模型给的一句话意图；**为 null 就是"未说明"**，界面不许用路径反推。 */
  intent?: string | null;
  storyId?: number | null;
  changeType?: string | null;
  kept: boolean;
}

/**
 * 一条 MR 评审意见（P0-3，只读镜像）。
 *
 * <p><b>`resolved` 是三态</b>：`true` 已解决 / `false` 未解决 / `null` <b>不适用</b>
 * （整体评论在 GitLab 侧不可 resolve）。<b>null 不能显示成"未解决"</b>——
 * 那是平台替 GitLab 判定，与 PRD U2 冲突。</p>
 *
 * <p>`authorIsPlatformUser` 只是展示标记（作者能否对上平台账号），<b>不表示授权</b>。</p>
 */
export interface MrReviewNoteVO {
  id: number;
  /** `DIFF_NOTE`（带文件与行号）/ `OVERALL_NOTE`（整体评论）。 */
  noteType: string;
  filePath?: string | null;
  lineNumber?: number | null;
  authorUsername: string;
  authorIsPlatformUser: boolean;
  /** 意见原文，后端不截断；界面按行数折叠，不改写。 */
  body: string;
  resolved?: boolean | null;
  /** 最近一次写入来源：`WEBHOOK` / `MANUAL_SYNC`。 */
  source: string;
  gitlabCreatedAt?: string | null;
}

/**
 * 面板数据（P0-3）。
 *
 * <p><b>`total` / `resolvedCount` 是整个 MR 的口径，不是当前页</b>：翻页时这两个数不该变。
 * 拿当前页数组长度去算，会让"已解决 2 / 总 5"随翻页跳来跳去，用户以为意见凭空增减。</p>
 *
 * <p>两组意见由服务端分好（`diffNotes` / `overallNotes`）：前端再按 `noteType` 过滤一遍，
 * 就是两处口径，一旦出现第三种类型，它会在两边都消失。</p>
 */
export interface MrReviewNotePageVO {
  mrIid: string;
  total: number;
  resolvedCount: number;
  /** 最近一次写入时间（全体行 updated_at 的最大值）；null = 从未同步。 */
  lastSyncedAt?: string | null;
  lastSource?: string | null;
  diffNotes: MrReviewNoteVO[];
  overallNotes: MrReviewNoteVO[];
  page: number;
  size: number;
}

/**
 * 【同步一次】的回执（六项一个不缺）。
 *
 * <p>失败时后端整体不返回本对象（走业务异常），所以响应里<b>天然没有 `syncedAt`</b>——
 * 前端据此区分"同步失败"与"同步成功但 0 条"。</p>
 */
export interface MrReviewNoteSyncVO {
  fetched: number;
  inserted: number;
  updated: number;
  skippedSystem: number;
  failed: number;
  syncedAt: string;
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
  tasksOfRequirement: (reqId: number, scope: 'mine' | 'all' = 'mine') =>
    // V52：默认只取自己的产物。同需求同仓库现在可以有多份（每人一份），
    // 不传 scope 会拿到别人的任务——那正是"两个人看到同一个任务"的来源。
    // scope=all 需要后端权限 codegen:view-all，无权限时后端 403（不静默降级）。
    client.get(`/requirements/${reqId}/code-gen/tasks`, { params: { scope } }).then((resp) => {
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

  // ---- 按文件粒度重做（P0-2，接口 40/40b） ----
  /**
   * 该任务已落库的产物清单（**纯读**：不改状态、不写审计、不动 `updated_at`）。
   *
   * <p><b>返回码三档写死</b>：任务不存在 → 404；任务存在但零产物 → 200 + `[]`；
   * 有产物 → 200 + 列表。所以「空数组」是<b>正常形态</b>而不是错误——纯自动闭环 ④→⑧
   * 只写 `artifact_result`，根本不进 `code_gen_file`。调用方必须把 `[]` 渲染成
   * 「该任务没有落库的产物」，<b>不许</b>画一个点了必 409 的按钮。</p>
   *
   * <p>`silent`：清单读不出来时由面板就地说明并给「重新读取」入口，不弹一条会飘走的 toast。</p>
   */
  listFiles: (id: number) =>
    client.get<{ data: CodeGenFileVO[] }>(`/code-gen/tasks/${id}/files`, { silent: true } as any),

  /**
   * 按文件粒度重做：勾选 1..N 个路径，只让模型重写这几个，再就地合并回同一批产物。
   *
   * <p><b>与 `retry`（39）是两件事</b>：那一条重置轮次、把<b>全部</b>产物换成新的一版；
   * 这一条只动被勾选的路径，未勾选行<b>逐字节不动</b>。</p>
   *
   * <p><b>这个接口不是幂等的</b>：连点两次 = 花两次 token、改两遍（第二次是在第一次结果上再改），
   * 调用方必须 `disabled={submitting}`，并且点击路径本身也要挡（`disabled` 只挡指针）。</p>
   *
   * <p><b>`silent` 是必须的</b>：五类 409（已推送 / 无产物 / 取不到上一版 / 额度用尽 /
   * 同需求正在生成）的 `message` 里写着<b>两条出路</b>，例如「…两条出路：① 新建一个代码生成
   * 任务重新生成…② 直接在特性分支上改完自行提交…」。这类文案必须<b>原样、常驻</b>显示，
   * 交给一条 3 秒就消失的 toast 等于把出路弄丢了。前端也不许自己总结成「操作失败」。</p>
   */
  retryFiles: (id: number, body: FileRetryParams) =>
    client.post<{ data: FileRetryVO }>(`/code-gen/tasks/${id}/retry-files`, body, { silent: true } as any),

  // ---- P0-1 改动计划 ----
  /**
   * 读某任务的改动计划。
   *
   * <p><b>`data` 为 `null` 是正常形态</b>：开关关闭、模式B、还没出计划，都返回 null。
   * 调用方据此「什么都不渲染」，不要当成错误弹提示——那会让每一次刷新都报一次假故障。</p>
   */
  changePlanOfTask: (id: number) =>
    client.get<{ data: ChangePlanVO | null }>(`/code-gen/tasks/${id}/change-plan`),
  /**
   * 确认改动计划并继续生成。
   *
   * <p>`silent: true`：409 的 `message` 里写着两条出路（绑定凭据 / 导出补丁包），
   * 要让面板常驻显示，不能被全局拦截器弹成一条会消失的 toast。</p>
   *
   * <p>服务端**幂等**（条件 UPDATE 抢占），但前端仍要禁用按钮：
   * 让用户看见"我以为点成了两次"本身就是体验缺陷。</p>
   */
  confirmChangePlan: (id: number, paths: string[], reason?: string) =>
    client.post<{ data: ChangePlanVO }>(`/code-gen/change-plans/${id}/confirm`, { paths, reason },
      { silent: true } as any),
  /** 放弃改动计划：任务置 TERMINATED，不调任何模型。 */
  abandonChangePlan: (id: number) =>
    client.post<{ data: ChangePlanVO }>(`/code-gen/change-plans/${id}/abandon`, {}, { silent: true } as any),

  // ---- P0-3 MR 评审意见（只读镜像 + 按任务同步一次） ----
  /**
   * 读某任务的 MR 评审意见（分页；两组已由服务端分好）。
   *
   * <p><b>读失败与"0 条意见"是两件事</b>：本方法读失败会 reject，调用方必须把失败
   * 与 `total === 0` 分开渲染。把两者混成一块空态，会让用户以为"这条 MR 真没意见"，
   * 而实际上只是没读到。</p>
   */
  listMrReviewNotes: (taskId: number, page = 1, size = 50) =>
    client.get<{ data: MrReviewNotePageVO }>(`/code-gen/tasks/${taskId}/mr-review-notes`, {
      params: { page, size },
    }),

  /**
   * 按任务拉取一次（幂等：重复点不出重复行）。
   *
   * <p><b>`silent: true` 是必须的</b>：失败时后端给的是 502/503 且 message 里带着上游原因，
   * 面板要把它<b>常驻</b>显示（"拉取失败：<原因>。<按钮名>重试"）。交给一条 3 秒就消失的
   * toast，等于把"具体原因 + 出路"一起弄丢——AC11 要的正是这两样。</p>
   */
  syncMrReviewNotes: (taskId: number) =>
    client.post<{ data: MrReviewNoteSyncVO }>(`/code-gen/tasks/${taskId}/mr-review-notes/sync`, {},
      { silent: true } as any),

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
  // P0-1 改动计划：这两个状态**产物为零**。标签必须与后端 label 一致，
  // 差异会让人以为是两条不同的任务（一个说"待确认"，一个说"计划已确认"）。
  PLAN_PENDING: '待确认改动计划',
  PLAN_CONFIRMED: '改动计划已确认',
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
