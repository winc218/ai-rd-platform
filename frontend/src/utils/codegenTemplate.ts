/**
 * ⑤ 代码生成「产出归属」文案的唯一来源。
 *
 * <p><b>为什么单独抽一个文件</b>：这件事要在面板 Alert、交互 toast、面板标识三处出现。
 * 散着写，改一处漏两处，就会出现「面板说占位模板、另两处说真实生成」这种自相矛盾的界面。</p>
 *
 * <h2>口径沿革（别照旧注释理解现在）</h2>
 * <p>旧版本一律标「占位模板 · 分支真实推送，代码为类骨架」，理由是后端
 * `PlatformGenCoordinator` 的 `SkillMeta` 写死 `template-local`、产出空方法体类骨架。
 * <b>这条事实已经过期</b>：后端在 `6bd3e41`（11-14 21:16）改成
 * `generateArtifacts` 调 `aiGateway.fileResults` 按特性故事拿模型产出、
 * 经 `ModelArtifactAdapter` 校验后才落仓，`PlatformGenCoordinator.java:641` 明写「绝不再写 template-local」。</p>
 *
 * <p>所以旧文案的影响方向是<b>反的</b>：它会把真正由模型生成的业务代码标成「类骨架」，
 * 用户看到「这不是 AI 写的」——比不提示更糟，它会让人不信真实的部分。</p>
 *
 * <h2>但也别一刀切成「真实 AI」</h2>
 * <p>⑤ 现在<b>两种都可能</b>：REAL 模式走 `aiGateway.fileResults` 出真代码；
 * MOCK 模式下 `MockAiGateway.fileResults` 出的是 `mockAiService` 的演示产物。
 * （注意 `AiGatewayRouter` 按 skillStage 选 delegate，所以「调了 aiGateway」不等于「真模型」。）</p>
 *
 * <h2>真值从哪来（不推断，两级证据）</h2>
 * <p><b>强证据 · 逐任务事实</b>：`CodeGenTaskVO.skillRunId` → `GET /api/v1/ai/executions/{id}`
 * 读那一条留痕的 `aiMode` / `modelName`。这是「<b>这条任务当时</b>到底走的哪个模式」，
 * 来自 {@code skill_execution_log} 那条真实记录，不是现在的配置。</p>
 *
 * <p><b>弱证据 · 阶段兜底</b>：`GET /api/v1/ai/runtime-status` 的顶层 `mode` +
 * `stageSkills[stage='CODE_GENERATE'].applied`（后端由 `AiStagePolicy.usesReal` 算，
 * `AiRuntimeStatusService.java:86`）。语义是「⑤ 阶段<b>此刻</b>是否走真实模型」，
 * 只在老任务没有 `skillRunId` 时兜底。</p>
 *
 * <p><b>为什么强证据优先</b>：让阶段状态盖住留痕，等于用「现在」的配置改写「当时」的事实。
 * 所以两者冲突时一律以留痕为准。</p>
 *
 * <p><b>`skillRunId == null` 的含义（别搞错）</b>：它是「本任务没有可用的留痕行」，
 * <b>不等于「不是 REAL」</b>。`MockAiGateway.recordMock` 同样写留痕并返回 id，
 * 只有它 catch 住 `RuntimeException` 降级后 `runId` 才为 null。拿 null 当「非真实」的证据
 * 会把纯演示任务误判成「来源未确认」。</p>
 *
 * <p><b>还有一个已知限制</b>：后端 `lastMeta` 取的是循环里<b>最后一个</b>特性故事的 meta
 * （`PlatformGenCoordinator.java:598` 循环、`:612` 赋值），所以这个 `skillRunId` 是
 * 「本任务生成留痕<b>之一</b>」，不是「唯一一次调用」。文案只说「本任务」，不说「全部调用」。</p>
 */

/** Alert 的语义类型（限定为 AntD Alert 支持的类型子集）。 */
export type CodegenTemplateAlertType = 'warning' | 'info';

/** 面板 Alert 的可渲染结构。 */
export interface CodegenTemplateAlert {
  type: CodegenTemplateAlertType;
  /** 主句：必须把结论放在最前面，不能让人读到第三行才知道。 */
  headline: string;
  /** 细节：保留原有技术口径（分布式锁 / 需求级工作区 / 代码不持久化）。 */
  detail: string;
}

/**
 * ⑤ 产出的归属四态。
 *
 * <ul>
 *   <li>`REAL` —— 后端确认走真实模型，仓库里的代码是模型产出的业务代码；</li>
 *   <li>`DEMO` —— 后端确认走演示生成器，代码是拟真产物；</li>
 *   <li>`PENDING` —— 有 `skillRunId` 但留痕详情还在读取，<b>尚未出结论</b>；</li>
 *   <li>`UNKNOWN` —— 没有任何可用的后端证据，<b>不下结论</b>。</li>
 * </ul>
 *
 * <p>`PENDING` 与 `UNKNOWN` 必须分开：把「查得到但还没查」渲染成「来源未确认」，
 * 页面会在每次加载时先诬告一次代码，等数据到了再改口。</p>
 */
export type CodegenProvenance = 'REAL' | 'DEMO' | 'PENDING' | 'UNKNOWN';

/** 解析产出归属的输入。 */
export interface CodegenProvenanceInput {
  /**
   * 强证据：`CodeGenTaskVO.skillRunId`（成功与失败都可能有值）。
   *
   * <p>`null` / `undefined` 表示<b>本任务没有可用的留痕行</b>——不等于「不是 REAL」，
   * 只是没有强证据，转而用阶段状态兜底。</p>
   */
  skillRunId?: number | string | null;
  /**
   * 强证据的载荷：`GET /ai/executions/{id}` 的回包。
   *
   * <p>`skillRunId` 有值时为 `null` 表示<b>还在读取</b>（PENDING），
   * 不是「读到了但没有模式」。</p>
   */
  execution?: ExecutionLike | null;
  /**
   * 留痕详情<b>拉取失败</b>（非 2xx / 网络错误）。
   *
   * <p>不区分这个的话，读失败会永远停在 `PENDING`（「稍后给出结论」）——
   * 那不是诚实，是把失败藏起来。此时应放弃强证据、退到阶段状态兜底。</p>
   */
  executionFailed?: boolean | null;
  /** 弱证据：顶层 `mode`（`MOCK` / `REAL`）—— 后端唯一模式裁决字段。 */
  mode?: string | null;
  /** 弱证据：`stageSkills` 里 `stage === 'CODE_GENERATE'` 那条的 `applied`。 */
  stageApplied?: boolean | null;
  /** 弱证据的模型名（顶层 `model`）。 */
  model?: string | null;
}

/** 留痕里本模块用到的字段（对齐后端 `dto/ai/AiExecutionVO`）。 */
export interface ExecutionLike {
  aiMode?: string | null;
  modelName?: string | null;
}

/** 解析结果。 */
export interface CodegenProvenanceResult {
  provenance: CodegenProvenance;
  /** 真实态的模型名；缺失时 `null`（不拼假名，不写「未知模型」充当已知）。 */
  modelName: string | null;
  /**
   * 这个结论来自哪一级证据。
   *
   * <p>`TASK`：逐任务留痕（事实，文案可以说「本任务」）；
   * `STAGE`：阶段运行时状态（配置，文案只能说「当前」）；
   * `NONE`：没有证据。</p>
   */
  basis: 'TASK' | 'STAGE' | 'NONE';
}

/** 后端的 `MOCK` 模型名——它不是真实模型，不能拿去显示成「真实模型产出 · mock-model」。 */
const MOCK_MODEL_NAMES = ['mock-model'];

/** 归一化模型名：空串/纯空白/mock 名一律视为「没有真实模型名」。 */
function realModelName(raw?: string | null): string | null {
  if (typeof raw !== 'string') return null;
  const s = raw.trim();
  if (!s) return null;
  if (MOCK_MODEL_NAMES.includes(s.toLowerCase())) return null;
  return s;
}

/** 强证据优先：解析逐任务留痕。返回 `null` 表示这条强证据不成立，交给下一级。 */
function fromExecution(execution: ExecutionLike): CodegenProvenanceResult | null {
  // 历史行 aiMode 可能为 null（V23 之前）。既有口径是按 MOCK 呈现——沿用，
  // 因为「有留痕但模式列没值」只可能出现在这些老行上，那时确实没有真实模型接入。
  const mode = typeof execution.aiMode === 'string' ? execution.aiMode.trim() : '';
  if (!mode) {
    return { provenance: 'DEMO', modelName: null, basis: 'TASK' };
  }
  if (mode.toUpperCase() === 'REAL') {
    return { provenance: 'REAL', modelName: realModelName(execution.modelName), basis: 'TASK' };
  }
  return { provenance: 'DEMO', modelName: null, basis: 'TASK' };
}

/**
 * 由两级后端证据解析「⑤ 产出归属」。
 *
 * <p><b>规则（严格按字段，不推断、不挑边猜）</b>：</p>
 * <ol>
 *   <li>`skillRunId` 有值 + `execution` 有值 → 按留痕判 `REAL` / `DEMO`，`basis='TASK'`；</li>
 *   <li>`skillRunId` 有值 + `execution` 为 `null` → `PENDING`（还在读，别急着说未确认）；</li>
 *   <li>`skillRunId` 为空（老任务 / 无留痕）→ 用阶段状态兜底：
 *       `mode !== 'REAL'` → `DEMO`；`mode === 'REAL'` 且 `stageApplied === true` → `REAL`；
 *       `mode === 'REAL'` 且 `stageApplied === false` → `DEMO`；</li>
 *   <li>两级都没有证据 → `UNKNOWN`。</li>
 * </ol>
 *
 * <p>第 4 条是关键：猜真实是造假，猜演示是诬告，两种错一样重。
 * 拿不到就说不确定，让用户自己去看仓库。</p>
 *
 * @param input 两级证据（可空）
 */
export function resolveCodegenProvenance(
  input?: CodegenProvenanceInput | null,
): CodegenProvenanceResult {
  if (!input) {
    return { provenance: 'UNKNOWN', modelName: null, basis: 'NONE' };
  }

  // ① 强证据：逐任务留痕
  const hasRunId = input.skillRunId !== null && input.skillRunId !== undefined && input.skillRunId !== '';
  if (hasRunId && !input.executionFailed) {
    if (!input.execution) {
      // 有 id 但详情还没回来 —— 这是「读取中」，不是「查不到」。
      return { provenance: 'PENDING', modelName: null, basis: 'TASK' };
    }
    const byTask = fromExecution(input.execution);
    if (byTask) return byTask;
  }
  // 拉取失败时落到下面的阶段兜底：读失败总不能一直挂「读取中」。

  // ② 弱证据：阶段运行时状态（只在没有强证据时兜底）
  if (!input.mode) {
    return { provenance: 'UNKNOWN', modelName: null, basis: 'NONE' };
  }
  if (input.mode !== 'REAL') {
    return { provenance: 'DEMO', modelName: null, basis: 'STAGE' };
  }
  if (input.stageApplied === true) {
    return { provenance: 'REAL', modelName: realModelName(input.model), basis: 'STAGE' };
  }
  if (input.stageApplied === false) {
    return { provenance: 'DEMO', modelName: null, basis: 'STAGE' };
  }
  return { provenance: 'UNKNOWN', modelName: realModelName(input.model), basis: 'STAGE' };
}

/** ⑤ 代码生成在 `stageSkills` 里的枚举名（后端 `SkillStageEnum.CODE_GENERATE`）。 */
export const CODEGEN_STAGE = 'CODE_GENERATE';

/** `stageSkills` 单条（只声明这里用到的字段，避免和 `api/ai.ts` 重复定义）。 */
interface StageSkillLike {
  stage?: string | null;
  applied?: boolean | null;
}

/** `runtime-status` 回包中本模块用到的部分。 */
interface RuntimeStatusLike {
  mode?: string | null;
  model?: string | null;
  stageSkills?: StageSkillLike[] | null;
}

/**
 * 从 `GET /ai/runtime-status` 原始回包里提取 {@link CodegenProvenanceInput}。
 *
 * <p><b>为什么必须精确匹配 `CODE_GENERATE`</b>：`stageSkills` 里同时有 ③④⑥ 等阶段，
 * 取错一条（比如拿 `SPEC_REVIEW` 的 `applied`）就会在「③ 走真实、⑤ 走演示」的环境下
 * 把演示代码标成真实产出。找不到 ⑤ 一律给 `null`，不拿别的阶段凑。</p>
 *
 * @param status 原始回包（可空）
 */
export function provenanceInputFromStatus(status?: RuntimeStatusLike | null): CodegenProvenanceInput {
  if (!status) {
    return { mode: null, stageApplied: null, model: null };
  }
  const stages = Array.isArray(status.stageSkills) ? status.stageSkills : [];
  const five = stages.find((s) => s && s.stage === CODEGEN_STAGE);
  return {
    mode: status.mode ?? null,
    stageApplied: five && typeof five.applied === 'boolean' ? five.applied : null,
    model: status.model ?? null,
  };
}

/**
 * 从「任务 + 它的执行留痕」组装 {@link CodegenProvenanceInput}（强证据优先）。
 *
 * <p><b>为什么留痕要单独传</b>：`skillRunId` 有值和「留痕读回来了」是两件事。
 * 前者为真、后者为 `null` 时是 {@code PENDING}（读取中），
 * 不能当成「查不到」——否则页面每次加载都先诬告一次代码。</p>
 *
 * <p><b>`skillRunId` 为 `null` 不要慌</b>：那是「本任务没有可用的留痕行」，
 * 不是「不是 REAL」。Mock 模式同样写留痕并返回 id，只有它写留痕抛异常降级后才是 null。
 * 这时交给阶段状态兜底即可。</p>
 *
 * @param skillRunId       `CodeGenTaskVO.skillRunId`（成功与失败都可能有值）
 * @param execution        `GET /ai/executions/{id}` 的回包；传 `null` 表示还在读取
 * @param executionFailed  留痕详情拉取失败（非 2xx / 网络错误）。为真时不再停在 PENDING。
 * @param status           弱证据：`/ai/runtime-status` 原始回包（强证据不成立时兜底）
 */
export function provenanceInputFromTask(
  skillRunId?: number | string | null,
  execution?: ExecutionLike | null,
  executionFailed?: boolean,
  status?: RuntimeStatusLike | null,
): CodegenProvenanceInput {
  const fallback = provenanceInputFromStatus(status);
  const hasRunId = skillRunId !== null && skillRunId !== undefined && skillRunId !== '';
  if (hasRunId && !executionFailed) {
    return {
      skillRunId,
      execution: execution ?? null,
      executionFailed: false,
      // 强证据在场时不填弱证据，让「以留痕为准」这条规则在读代码时就是显然的。
      // 但拉取失败要带着兜底数据——否则失败后会直接掉进「未确认」，用户拿不到任何信息。
      mode: null,
      stageApplied: null,
      model: null,
    };
  }
  // 没有强证据（或强证据读失败）→ 全部交给阶段状态兜底。
  return { ...fallback, skillRunId: skillRunId ?? null, execution: null, executionFailed: !!executionFailed };
}

/** 保留的技术口径（三种态共用，不能借这次改造一起删掉）。 */
const TECH_DETAIL =
  '保留下述既有技术口径：生成过程加需求级分布式锁（按 reqCode）+ 分配需求级工作区'
  + ' {planCode}/{reqCode}，代码不持久化在容器。';

/**
 * ⑤ 模式面板的说明 Alert。
 *
 * @param mode `PLATFORM`（模式A，平台自动生成并推送）或 `LOCAL`（模式B，本地 Agent 生成后登记分支）
 * @param provenance ⑤ 产出归属（由 {@link resolveCodegenProvenance} 解析后端状态得到）；
 *                   漏传时按 `UNKNOWN` 处理——安全默认，两边都不站。
 * @returns 模式A 按归属分三种说法；模式B 恒为「平台不产出代码」（与归属无关，
 *          否则会把用户自己在本地生成的代码也诬告成平台产物）。
 */
export function codegenTemplateAlert(
  mode: 'PLATFORM' | 'LOCAL' = 'PLATFORM',
  provenance?: CodegenProvenanceResult | null,
): CodegenTemplateAlert {
  if (mode === 'LOCAL') {
    return {
      type: 'info',
      headline:
        '模式B：平台不产出代码，代码由你在本地 Agent 生成后登记分支，平台只做回查与认领校验。',
      detail:
        '平台不会向仓库推送任何内容，因此不存在「平台产出的是什么」这个问题；'
        + '回查（分支是否存在、commit 是否带 Trailer、MR 是否关联）才是本模式下平台的责任边界。',
    };
  }

  const p = provenance?.provenance ?? 'UNKNOWN';
  const model = provenance?.modelName ?? null;
  const byTask = provenance?.basis === 'TASK';

  if (p === 'REAL') {
    return {
      type: 'info',
      headline: byTask
        ? `本任务的代码由真实模型产出（${model || '模型名未回传'}），经产物校验后提交进仓库，`
          + '分支推送、MR 创建、commit SHA 也都是真实的。'
        : `模式A 当前阶段的代码由真实模型产出（${model || '模型名未回传'}），经产物校验后提交进仓库，`
          + '分支推送、MR 创建、commit SHA 也都是真实的。',
      detail: byTask
        ? '口径：分支和代码都是真的。这条判定取自本任务那次生成调用的执行留痕（'
          + 'skill_execution_log 的 aiMode / modelName），是任务当时的实际模式，不是现在的配置。'
          + '代码由 aiGateway 按特性故事逐个生成，未通过 ModelArtifactAdapter 校验的产物不会落仓。'
          + TECH_DETAIL
        : '口径：分支和代码都是真的。代码由 aiGateway 按特性故事逐个生成，'
          + '未通过 ModelArtifactAdapter 校验的产物不会落仓。'
          + '注意这是「⑤ 阶段当前走真实模型」的运行时判定，不是对每一条历史任务的逐条回溯'
          + '（本任务没有可用的执行留痕）。'
          + TECH_DETAIL,
    };
  }

  if (p === 'DEMO') {
    return {
      type: 'warning',
      headline: byTask
        ? '本任务提交进仓库的是演示生成器的拟真产物，不是真实模型生成的业务代码；'
          + '分支推送、MR 创建、commit SHA 是真的。'
        : '模式A 当前提交进仓库的是演示生成器的拟真产物，不是真实模型生成的业务代码；'
          + '分支推送、MR 创建、commit SHA 是真的。',
      detail:
        '「分支推送成功」是真的，「分支里的代码是真实模型写的」不是。'
        + (byTask
          ? '这条判定取自本任务那次生成调用的执行留痕（aiMode 为 MOCK 或早于 V23 的历史行）。'
          : '')
        + '把模型配置切到真实并重新生成后，此处会改为真实产出标识。'
        + TECH_DETAIL,
    };
  }

  if (p === 'PENDING') {
    return {
      type: 'info',
      headline: '正在读取本任务的执行留痕，代码来源稍后给出结论。',
      detail:
        '本任务已经有关联的执行留痕，正在读那一条记录的模型模式。'
        + '在读完之前这里不显示「真实」也不显示「演示」——'
        + '猜真实是造假，猜演示是诬告，两种错一样重。'
        + TECH_DETAIL,
    };
  }

  return {
    type: 'warning',
    headline:
      '模式A 的代码来源未能确认：拿不到本任务的执行留痕，也拿不到 ⑤ 阶段的运行时状态，'
      + '无法判断这次是真实模型产出还是演示产物。',
    detail:
      '分支推送、MR 创建、commit SHA 是真实的，这部分不受影响；只有「代码是谁写的」这一项没有依据。'
      + '请以仓库里的实际代码为准，或到「模型配置」页确认 AI 模式后重试。'
      + '这里不会猜——猜真实是造假，猜演示是诬告。'
      + TECH_DETAIL,
  };
}

/**
 * 面板标识（挂在 codegen 面板模式A 标题旁的小标签）。
 *
 * @param provenance 同 {@link codegenTemplateAlert}；漏传按 `UNKNOWN`。
 */
export function codegenBadgeText(provenance?: CodegenProvenanceResult | null): string {
  const p = provenance?.provenance ?? 'UNKNOWN';
  const model = provenance?.modelName ?? null;
  if (p === 'REAL') {
    return `真实模型产出${model ? ` · ${model}` : ''} · 分支真实推送`;
  }
  if (p === 'DEMO') {
    return '演示生成器产出 · 分支真实推送，代码非真实模型生成';
  }
  if (p === 'PENDING') {
    return '正在读取执行留痕 · 分支真实推送';
  }
  return '代码来源未确认 · 分支真实推送';
}

/** 面板标识的悬停说明（与标识文案同源，避免两处口径打架）。 */
export function codegenBadgeTooltip(provenance?: CodegenProvenanceResult | null): string {
  const p = provenance?.provenance ?? 'UNKNOWN';
  const byTask = provenance?.basis === 'TASK';
  if (p === 'REAL') {
    return (byTask
      ? '本任务的执行留痕确认那次生成走的是真实模型：代码由模型生成、经产物校验后提交进仓库。'
      : '后端运行时状态确认 ⑤ 阶段当前走真实模型：代码由模型生成、经产物校验后提交进仓库。')
      + '分支推送、MR 创建、commit SHA 同样真实。';
  }
  if (p === 'DEMO') {
    return (byTask
      ? '本任务的执行留痕显示那次生成仍走演示生成器：仓库里的代码是拟真产物。'
      : '后端运行时状态显示 ⑤ 阶段仍走演示生成器：仓库里的代码是拟真产物。')
      + '分支推送、MR 创建、commit SHA 是真实的，区别只在于代码不是真实模型写的。';
  }
  if (p === 'PENDING') {
    return '本任务有关联的执行留痕，正在读取那一行的模型模式。读完之前不会给出结论，'
      + '也不会先按某一边显示。';
  }
  return '拿不到本任务的执行留痕，也拿不到 ⑤ 阶段的运行时状态，无法判断代码来源。'
    + '分支推送、MR 创建、commit SHA 是真实的，只有「代码是谁写的」没有依据——'
    + '请在「模型配置」页确认 AI 模式，或直接看仓库里的实际代码。';
}

/**
 * 模式选择卡（`ModeRadios`）里模式A 的说明文字。
 *
 * <p>这是用户<b>按下按钮之前</b>看到的第一句话，所以不能写死任何一种归属：
 * 写死「占位模板」等于在用户动手前就告诉他「代码不是你写的」（诬告真代码），
 * 写死「真实模型产出」则在演示模式下变成造假。</p>
 *
 * @param provenance 同 {@link codegenTemplateAlert}；漏传按 `UNKNOWN`。
 */
export function codegenModeADescription(provenance?: CodegenProvenanceResult | null): string {
  const p = provenance?.provenance ?? 'UNKNOWN';
  if (p === 'REAL') {
    return '由平台在容器内自动生成并推送 GitLab 分支、创建 MR；代码由真实模型产出，'
      + '经产物校验后提交，分支、MR 与代码都是真的。';
  }
  if (p === 'DEMO') {
    return '由平台在容器内自动生成并推送 GitLab 分支、创建 MR；当前为演示生成器产出，'
      + '不是真实模型生成的业务代码（分支、MR 本身是真实的）。';
  }
  if (p === 'PENDING') {
    return '由平台在容器内自动生成并推送 GitLab 分支、创建 MR；分支、MR 是真实的，'
      + '代码来源正在读取本任务的执行留痕，稍后给出结论。';
  }
  return '由平台在容器内自动生成并推送 GitLab 分支、创建 MR；分支、MR 是真实的，'
    + '但代码来源未能确认——拿不到本任务的执行留痕，也拿不到 ⑤ 阶段的运行时状态。';
}

/**
 * 选择模式A 后的成功提示。
 *
 * <p>原有文案只写「已选择模式A 平台自动生成」，用户会以为接下来产出的一定是真实代码。
 * 归属限定必须跟在同一句里，不能靠旁边的 Alert 补。</p>
 *
 * @param provenance 同 {@link codegenTemplateAlert}；漏传按 `UNKNOWN`。
 */
export function codegenModeAToast(provenance?: CodegenProvenanceResult | null): string {
  const p = provenance?.provenance ?? 'UNKNOWN';
  if (p === 'REAL') {
    return '已选择模式A 平台自动生成（代码由真实模型产出，经产物校验后提交进仓库）';
  }
  if (p === 'DEMO') {
    return '已选择模式A 平台自动生成（注意：当前为演示生成器产出，非真实模型生成的业务代码）';
  }
  if (p === 'PENDING') {
    return '已选择模式A 平台自动生成（代码来源正在读取执行留痕，稍后给出结论）';
  }
  return '已选择模式A 平台自动生成（注意：代码来源未能确认，请到「模型配置」页确认 AI 模式）';
}
