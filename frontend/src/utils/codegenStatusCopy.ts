/**
 * ⑤ 代码生成「提交结果」文案的唯一真值来源。
 *
 * <p><b>红线（本文件存在的全部理由）</b>：{@code commitSha} 为空时，
 * 页面上不得出现任何表示成功的视觉元素 —— 无绿勾、无绿色 tag、
 * 文案里不得出现「已推送」「成功」「完成」。</p>
 *
 * <p>这条红线的反面是一个真实存在过的缺陷：{@code PlatformGenCoordinator} 在 GitLab 拒绝提交时
 * 拿到 {@code sha=null}，照样 {@code setStatus(PUSHED)}，页面上是绿色的「已推送分支」，
 * 而仓库里什么都没有。用户点开仓库看到两个空类，才发现被系统骗了。</p>
 *
 * <p>所以这里有一条比「按状态查表」更强的规则：<b>状态不作为成功判据，sha 才是</b>。
 * {@code status=PUSHED} 但 {@code sha} 为空，仍然不许给成功视觉——这正是那个缺陷的形状。</p>
 *
 * <p>文案来源：{@code docs/design/管线产物落仓打通方案.md} §4.1（客户可直接使用的原文）。</p>
 */

import { retryDecision, type RetryEntryShape } from './codegenRetryability';

/** 视觉语义档位。`success` 只允许出现在 sha 非空的场景。 */
export type CodegenCopyTone = 'success' | 'warning' | 'error' | 'info' | 'neutral';

/** 这个状态下不该有重试入口时的常量（写出来是为了让每个分支都显式做选择）。 */
const NO_RETRY = { retryEntry: 'hidden' as RetryEntryShape, retryNote: '' };

/** 状态文案的输入。除 status 外全部可选——字段缺失时不得凭空补成好话。 */
export interface CodegenCopyInput {
  /** `CodeGenStatus` 枚举名 */
  status?: string | null;
  /** 提交 sha；为空/空白一律按「没有提交」处理 */
  commitSha?: string | null;
  branchName?: string | null;
  /** 后端给的失败原因摘要（原始错误，不是重写过的「失败了」） */
  errorMessage?: string | null;
  /** 路径闸门阻断（模型给了没有仓库内路径的文件） */
  gateBlocked?: boolean;
  /** 闸门拒掉的文件数 */
  pathMissingCount?: number;
  /** 本次产出的文件总数 */
  totalFileCount?: number;
  /** 执行留痕 id，用户可据此自己去核 */
  skillRunId?: number | string | null;
  /**
   * 后端给的可重试性三态（`CodeGenTaskVO.retryableState`），并**原样**透传 null。
   *
   * <p>这里刻意不再收一个 `retryable?: boolean`：那个布尔字段后端早已不发，组件读它恒 undefined，
   * 于是「重试提交」按钮永远画得出来。三态判定统一在 `utils/codegenRetryability.ts`，
   * 本文件只负责把「这一档该说什么」写成人话。</p>
   */
  retryableState?: string | null;
  /** 分支已建但里面没有提交内容 */
  branchExistsEmpty?: boolean;
}

/** 状态文案的产出。 */
export interface CodegenCopy {
  /** 主句：以「仓库里现在有什么」为准，不以「平台想做什么」为准。 */
  title: string;
  /** 补充说明（可以没有）。 */
  detail: string;
  /** 徽标文案。空串表示不显示徽标。 */
  badge: string;
  tone: CodegenCopyTone;
  /** **最强约束**：为 false 时页面不得渲染任何成功视觉元素。 */
  showSuccessVisual: boolean;
  /** 是否显示「核对提交」按钮（仅 COMMIT_UNCONFIRMED）。 */
  canVerifyCommit: boolean;
  /** 是否显示重试入口（由 `utils/codegenRetryability.ts` 的三态判定得出，本文件不复算）。 */
  canRetry: boolean;
  /**
   * 重试入口的形态（`enabled` / `enabled-warn` / `disabled` / `hidden`）。
   *
   * <p>四档来自 `retryDecision` 对后端三态的分类；`hidden` 也包含「这个状态本身就不该有重试」
   * （例如 sha 已存在、或 COMMIT_UNCONFIRMED）。组件直接按它渲染，不再自己算一遍。</p>
   */
  retryEntry: RetryEntryShape;
  /**
   * 重试入口旁边的说明 / 原因，空串 = 不显示。
   *
   * <p>'TERMINAL' 放「为什么不能点」；'UNKNOWN' 放「没有发布记录、点下去会发生什么」；
   * 后端没查（null）放「缺的是判定，不是权限」。后两种即使不渲染按钮也要显示——
   * 静默无按钮会让用户以为是自己权限不够。</p>
   */
  retryNote: string;
}

/** 状态 → 默认徽标文案（不含「已推送」这类成功措辞）。 */
const STATUS_BADGE: Record<string, string> = {  PENDING: '待启动',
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

/** sha 是否是「真的有一个提交」。空白串按没有处理（后端可能给 ''）。 */
function hasSha(sha?: string | null): boolean {
  return typeof sha === 'string' && sha.trim().length > 0;
}

/**
 * 去掉后端 `errorMessage` 末尾已有的句读，供模板拼接使用。
 *
 * <p><b>为什么需要这一步</b>：{@code errorMessage}（{@code V26__codegen_task_failure_reason.sql}）
 * 是原样透传的异常文案，例如「……，故阻断。」——<b>它自己带句号</b>。
 * 模板里的 `提交到仓库失败：${err}。` 会拼出「故阻断。。仓库内容未改变。」
 * 用户看到的是一个语病句，会怀疑这条消息是前端凑出来的，而不是平台真的读过那个错误。</p>
 *
 * <p>只剥末尾的句读，正文一个字符不动 —— 中间的「。」「；」「（）」都属于原文语义。</p>
 */
function stripTrailingStop(raw?: string | null): string {
  const s = (raw || '').trim();
  if (!s) return '';
  // 句号/问号/叹号（全角半角都算），允许连续多个
  return s.replace(/[。．.！!？?]+$/, '').trim();
}

/**
 * 生成某一时刻的提交结果文案。
 *
 * <p>判定顺序是刻意的：<b>先判 sha，再判状态</b>。反过来的话，
 * `status=PUSHED + sha=null` 会走进「已推送」分支——那正是要防的那个缺陷。</p>
 */
export function codegenStatusCopy(input: CodegenCopyInput): CodegenCopy {
  const status = (input.status || '').trim();
  const shaOk = hasSha(input.commitSha);
  const badge = STATUS_BADGE[status] || status || '—';
  const branch = (input.branchName || '').trim();
  const branchText = branch ? `\`${branch}\`` : '该分支';
  // 原文保留：`detail` 里独立展示时必须是完整句子（含后端自己的句号）。
  const err = (input.errorMessage || '').trim();
  // 拼进句子里时才剥句读：`提交到仓库失败：${errInline}。` 否则会出现「。。」
  const errInline = stripTrailingStop(err);
  // 三态判定只做一次：各分支只决定「这个状态下该不该有重试入口」，
  // 「能不能点」永远由 retryDecision 说，不在分支里各自重算。
  const rd = retryDecision(input.retryableState);
  // 有重试入口的地方用它；不可重试时把 reason 也并进 retryNote ——
  // 「不能重试」这四个字没有信息量，用户要知道卡在哪一步（凭据 / 内容冲突 / 没有记录）。
  const withRetry = { retryEntry: rd.entry, retryNote: rd.note || rd.reason };

  // ---------- 1. 路径闸门阻断（最优先：这时连提交都没发生） ----------
  if (input.gateBlocked) {
    const missing = input.pathMissingCount ?? 0;
    const total = input.totalFileCount ?? 0;
    const runId = input.skillRunId;
    return {
      title:
        `模型产出 ${total} 个文件，其中 ${missing} 个没有可用的仓库内路径（例如 unknown-0）。`
        + '已停止提交，仓库未做任何改动。',
      detail:
        '请为这些文件指定路径后重试；模型输出已保存在执行留痕'
        + (runId != null ? ` ${runId} ` : '中')
        + '中，不需要重新生成。',
      badge: '已阻断',
      tone: 'error',
      showSuccessVisual: false,
      canVerifyCommit: false,
      canRetry: rd.canRetry,
      ...withRetry,
    };
  }

  // ---------- 2. 提交待核对：语义是「不知道」 ----------
  if (status === 'COMMIT_UNCONFIRMED') {
    return {
      title:
        `代码已提交到分支 ${branchText}，但平台没有收到提交确认（可能是网络中断或进程重启）。`
        + '这不代表失败，也不代表成功。',
      detail:
        '请点『核对提交』，平台会按文件内容比对认领这次提交；完成核对前，请不要按『已推送』处理。',
      badge,
      tone: 'warning',
      showSuccessVisual: false,
      canVerifyCommit: true,
      canRetry: false, // 重试会造出第二个 commit，这里绝不能给重试入口
      ...NO_RETRY,
    };
  }

  // ---------- 3. 失败 ----------
  if (status === 'FAILED' || status === 'TERMINATED') {
    if (input.branchExistsEmpty) {
      return {
        title: `分支 ${branchText} 已创建但里面没有提交内容。重试会复用该分支；如果不再需要，请人工删除。`,
        detail: err || '',
        badge,
        tone: 'error',
        showSuccessVisual: false,
        canVerifyCommit: false,
        canRetry: rd.canRetry,
        ...withRetry,
      };
    }
    // 标题按「后端明确说这是终态」分岔，不按「能不能重试」分岔。
    // 两者差一个档：retryableState=null 是「后端没查」，这时写「这类错误重试结果相同」
    // 是在替一个没查过的后端下结论。没查过就只说事实：提交失败、仓库内容未改变。
    if (rd.state === 'TERMINAL') {
      return {
        title: `提交被仓库拒绝：${errInline || '原因未记录'}。这类错误重试结果相同，请按提示处理后重新发起。`,
        detail: '',
        badge,
        tone: 'error',
        showSuccessVisual: false,
        canVerifyCommit: false,
        canRetry: false,
        ...withRetry,
      };
    }
    return {
      title: `提交到仓库失败：${errInline || '原因未记录'}。仓库内容未改变。`,
      // 这一支能走到，说明 rd 不是 TERMINAL —— 但也不是「可重试」：还可能是
      // UNKNOWN（放行并预警）或 null（后端没查，不给入口）。所以这里必须
      // 用 rd.canRetry，不能写死 true。
      detail: rd.canRetry ? '可重试；重试不会产生重复提交。' : '',
      badge,
      tone: 'warning',
      showSuccessVisual: false,
      canVerifyCommit: false,
      canRetry: rd.canRetry,
      ...withRetry,
    };
  }

  // ---------- 4. 已生成、但还没有提交成功（方向 B 的可重试失败） ----------
  if (status === 'GENERATED' && !shaOk) {
    if (input.branchExistsEmpty) {
      return {
        title: `分支 ${branchText} 已创建但里面没有提交内容。重试会复用该分支；如果不再需要，请人工删除。`,
        detail: err || '',
        badge,
        tone: 'warning',
        showSuccessVisual: false,
        canVerifyCommit: false,
        canRetry: rd.canRetry,
        ...withRetry,
      };
    }
    if (err) {
      return {
        title: `已生成代码，提交到仓库失败：${errInline}。仓库内容未改变。`,
        detail: '可重试；重试不会产生重复提交。',
        badge,
        tone: 'warning',
        showSuccessVisual: false,
        canVerifyCommit: false,
        canRetry: rd.canRetry,
        ...withRetry,
      };
    }
    return {
      // 2026-12-03 起这是**正常终态**而不是中间态：平台默认不代推送（platform-push-enabled=false），
      // 生成完就停在这里。所以这句不能说「尚未提交到仓库」——那读起来像「还差一步没做完、
      // 等平台继续」，而实际上是「轮到你动手了」。两步动作写清楚，人不用去猜下一步是什么。
      title: '代码已生成。平台不代推送，请导出补丁包在本机提交。',
      detail: '导出补丁包 → 本机 apply / commit / push → 回平台「核对提交」。',
      badge,
      tone: 'neutral',
      showSuccessVisual: false,
      canVerifyCommit: false,
      canRetry: rd.canRetry,
      ...withRetry,
    };
  }

  // ---------- 5. 走到这里还要求 sha：没有 sha 一律不许成功 ----------
  if (!shaOk) {
    // 包括 status=PUSHED/MR_CREATED/CLAIMED 但 sha 为空的情况 —— 这正是缺陷的形状：
    // 后端 setStatus(PUSHED) 而 sha=null。文案必须描述「仓库里现在有什么」，即「没有」。
    //
    // 注意这里刻意**不复述状态徽标**（不写「状态显示为『已推送分支』」）：
    // 那句话把「已推送」三个字又带回了页面，而红线是 sha 为空时这三个字根本不该出现。
    // 状态里说了什么，用户从上面的状态标签能自己看到；这里要说的只有「没有 commit 记录」。
    return {
      title: '平台没有记录到这次提交的 commit sha，仓库里可能没有任何本次改动。',
      detail: '请重新提交或联系管理员核对。',
      badge: '提交未确认',
      tone: 'warning',
      showSuccessVisual: false,
      canVerifyCommit: false,
      canRetry: rd.canRetry,
      ...withRetry,
    };
  }

  // ---------- 6. sha 存在：从这里起才允许出现「已推送」 ----------
  return {
    title: `已推送分支 ${branchText}，commit \`${input.commitSha!.trim().slice(0, 8)}\`。`,
    detail: `完整 sha：${input.commitSha!.trim()}`,
    badge,
    tone: 'success',
    showSuccessVisual: true,
    canVerifyCommit: false,
    canRetry: false,
    ...NO_RETRY,
  };
}

/** 「核对提交」的结论（对应后端 `CommitVerifyVO.outcome`）。 */
export interface CommitVerifyFeedbackInput {
  outcome?: string | null;
  outcomeLabel?: string | null;
}

/** 「核对提交」的反馈。 */
export interface CommitVerifyFeedback {
  message: string;
  tone: CodegenCopyTone;
  /** 是否要刷新任务（认领成功 / 没落地 / 对不上都要刷新，让页面看到新状态）。 */
  refresh: boolean;
}

/**
 * 点「核对提交」之后的反馈文案。
 *
 * <p>四种结论必须能分清，因为用户真正要判断的是「我该不该重试」：</p>
 * <ul>
 *   <li>`CLAIMED` —— 认领成功，已推进到「已推送」。**只有这一档可以绿。**</li>
 *   <li>`BRANCH_EMPTY` —— 分支上没有本次内容。平台<b>不自动重投</b>，要用户自己点重试。</li>
 *   <li>`MISMATCH` —— 分支上有同名文件但内容不对。需人工核对，重投只会再造一个 commit。</li>
 *   <li>`NOT_APPLICABLE` —— 没有可核对的记录。</li>
 * </ul>
 */
export function commitVerifyFeedback(input: CommitVerifyFeedbackInput): CommitVerifyFeedback {
  const outcome = (input.outcome || '').trim();
  const label = (input.outcomeLabel || '').trim();
  switch (outcome) {
    case 'CLAIMED':
      return {
        message: `已认领：分支上的内容与本次提交逐项一致，已推进到「已推送」。${label ? `（${label}）` : ''}`,
        tone: 'success',
        refresh: true,
      };
    case 'BRANCH_EMPTY':
      return {
        message:
          '核对结果：分支上没有本次提交的任何内容，提交确实未落地。'
          + '平台不自动重投——需要你点『重试』重新提交。',
        tone: 'warning',
        refresh: true,
      };
    case 'MISMATCH':
      return {
        message:
          '核对结果：分支上有同名文件，但内容与预期不符（与预期不符）。'
          + '平台不会自动重投，以免再产生一个 commit；请人工核对该分支。',
        tone: 'error',
        refresh: true,
      };
    default:
      return {
        message: `当前没有可核对的发布记录${label ? `（${label}）` : ''}。如需推进，请重新发起提交。`,
        tone: 'neutral',
        refresh: true,
      };
  }
}
