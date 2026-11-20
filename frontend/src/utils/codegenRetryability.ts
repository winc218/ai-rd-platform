/**
 * ⑤ 代码生成「重试提交」入口的三态判定（`CodeGenTaskVO.retryableState` 的消费侧唯一真值来源）。
 *
 * <p><b>为什么不是 boolean</b>：后端给的是三态字符串 + 一个 null，四个值各有不同含义
 * （见后端 {@code CodeGenRetryability}）：</p>
 * <ul>
 *   <li>{@code 'RETRYABLE'} —— 5xx/429/网络类失败，或分类判断不了时按可重试（对齐自动侧口径）。可点。</li>
 *   <li>{@code 'TERMINAL'} —— 401/403/400/404/409。重试一百次还是同一个结果，必须叫人来改凭据或解冲突。</li>
 *   <li>{@code 'UNKNOWN'} —— <b>查过</b> outbox，确实没有这一行（任务从未走到发布环节）。
 *       不是「不能重试」，是「这一层没有这个事实」，所以要放行并且把这件事说出来。</li>
 *   <li>{@code null} —— <b>调用方根本没查</b>（两参工厂 {@code CodeGenTaskVO.of(task, repoName)}）。
 *       它与 {@code 'UNKNOWN'} 必须区分：把 null 当可重试等于替后端编一个它没算过的结论。</li>
 * </ul>
 *
 * <p><b>这文件存在的理由是一个真实缺陷</b>：组件此前读的是 {@code task.retryable}——
 * 后端早已不发这个布尔，于是 {@code canRetry} 恒 true，「重试提交」按钮永远画得出来，
 * 点下去撞 {@code LocalAgentGenCoordinator.retry} 的 409，用户看到的是一个错误而不是按钮该有的样子。</p>
 *
 * <p><b>判据</b>（与三态字段其它位置一致）：三态在该位置是否承载不同语义？
 * 这里四个值分别对应「可点」「不可点并说明原因」「可点但要预警」「干脆不给入口」，
 * 四者都不同 —— 所以这里必须是四档，压成两档就是压平。</p>
 */

/** 后端 `retryableState` 的取值（含「没查」的 null 与外来字符串）。 */
export type RetryableStateInput = string | null | undefined;

/** 「重试提交」入口的形态。 */
export type RetryEntryShape =
  /** 正常可点 */
  | 'enabled'
  /** 可点，但旁边要带预警（这一档点了是有代价的） */
  | 'enabled-warn'
  /** 画出来但 disabled —— 让用户看到有入口，同时看到为什么不能用 */
  | 'disabled'
  /** 不画入口（后端没给判定，画出来就等于替他做了决定） */
  | 'hidden';

/** 三态判定结果。 */
export interface RetryDecision {
  /** 归一后的档位，供 UI 与断言分辨：'RETRYABLE' / 'TERMINAL' / 'UNKNOWN' / null（没查） / 'OTHER'（未知取值）。 */
  state: 'RETRYABLE' | 'TERMINAL' | 'UNKNOWN' | null | 'OTHER';
  /** 是否允许发起重试。 */
  canRetry: boolean;
  /** 入口形态。 */
  entry: RetryEntryShape;
  /** 不可重试时给用户的原因（要指得到凭据/内容冲突这一层，不是「不能重试」四个字）。 */
  reason: string;
  /** 需要额外提示的说明（null/UNKNOWN 两档靠它把「缺的是判定」说清楚）。 */
  note: string;
}

/** TERMINAL 的原因：必须指到凭据/内容冲突这一层，与后端 409 的说法对齐。 */
const TERMINAL_REASON =
  '该任务的发布失败属于终态（仓库凭据无效，或内容与仓库已有文件冲突），重试同一个操作结果不会改变。'
  + '请先更新仓库凭据或解决冲突，再重新发起代码生成。';

/**
 * UNKNOWN 的说明：说的每件事都能在后端代码里找到依据。
 *
 * <ol>
 *   <li>「没有发布记录」—— 后端 {@code CodeGenRetryability.stateOf(null)} 只在
 *       {@code publishOutboxService.findByTaskId(...)} 返回空时被调用，即该任务确实没有 outbox 行。</li>
 *   <li>「重试只把任务复位」—— {@code LocalAgentGenCoordinator.retry} 只改
 *       <code>status</code>（模式A → {@code MODE_SELECTED}，模式B → {@code WAIT_REGISTER}），
 *       不调用任何生成入口；全仓也没有监听 {@code MODE_SELECTED} 的定时任务。</li>
 *   <li>「不会自动再跑一轮」—— 生成入口只有 {@code POST /code-gen/tasks}
 *       （{@code PlatformGenCoordinator.run} → {@code generateArtifacts}），重试不会调它。</li>
 * </ol>
 *
 * <p><b>刻意不写「重试会重新生成」</b>：那句话不成立。重试只复位状态，
 * 一次模型调用都不会发生——写了它，用户会以为点一下就花钱，于是不敢点；
 * 而真正该说的风险是「这条任务本来就没有发布记录，你不知道上次卡在哪」。</p>
 */
const UNKNOWN_NOTE =
  '该任务没有发布记录（它从未走到发布环节，因此没有可参考的失败分类）。'
  + '重试只会把任务复位到「模式已选择」，不会自动再跑一轮生成、也不会产生模型调用。';

/** null 的说明：缺的是判定，不是权限 —— 用户不该去申请权限。 */
const NOT_PROVIDED_NOTE =
  '后端没有提供发布分类判定（这条数据来自不带 outbox 查询的接口），无法判断能不能重试。'
  + '为避免误重试，这里不提供重试入口；请刷新后重试，或改用任务详情接口。';

/**
 * `retryableState` → 「重试提交」入口的判定。
 *
 * <p>刻意写成查表而不是真值判断：{@code state === 'RETRYABLE' ? … : …} 这种写法一旦漏一档，
 * 漏掉的那档就静默落进 else 支，而这里 else 支的含义是「不能重试」——
 * 等于让本该放行的 UNKNOWN 悄悄变成禁用。</p>
 */
export function retryDecision(state: RetryableStateInput): RetryDecision {
  switch (state) {
    case 'RETRYABLE':
      return { state: 'RETRYABLE', canRetry: true, entry: 'enabled', reason: '', note: '' };
    case 'UNKNOWN':
      return { state: 'UNKNOWN', canRetry: true, entry: 'enabled-warn', reason: '', note: UNKNOWN_NOTE };
    case 'TERMINAL':
      return { state: 'TERMINAL', canRetry: false, entry: 'disabled', reason: TERMINAL_REASON, note: '' };
    case null:
    case undefined:
      return { state: null, canRetry: false, entry: 'hidden', reason: '', note: NOT_PROVIDED_NOTE };
    default:
      // 后端将来加了新档位时，这里不能替它猜「可以重试」：
      // 猜错的方向是放行一次注定失败的调用，而猜保守只影响一次点击。
      return {
        state: 'OTHER',
        canRetry: false,
        entry: 'hidden',
        reason: '',
        note: '这条任务的可重试性取值不在本页已知范围内，无法判断能不能重试，因此不提供重试入口。',
      };
  }
}

/** `performRetry` 的结果。 */
export interface RetryAttempt {
  /** 是否真的发起了重试请求。 */
  attempted: boolean;
  /** 没发起时的原因（会原样提示给用户）。 */
  reason: string;
  /** 发起时后端返回的任务对象。 */
  result?: unknown;
}

/**
 * 点击「重试提交」的唯一执行路径。
 *
 * <p><b>为什么判定要在这里再做一次</b>：{@code disabled} 只挡得住指针。
 * 回车键、自动化脚本、以及将来有人给按钮补一个 onClick，都会绕过它。
 * 把判定放进执行路径，才保证「TERMINAL / null 时绝不会发出请求」这件事与按钮长什么样无关。</p>
 */
export async function performRetry(input: {
  state: RetryableStateInput;
  taskId: number | null | undefined;
  retry: (id: number) => Promise<unknown>;
}): Promise<RetryAttempt> {
  const decision = retryDecision(input.state);
  if (!decision.canRetry) {
    return { attempted: false, reason: decision.reason };
  }
  if (input.taskId == null) {
    return { attempted: false, reason: '任务 id 缺失，无法发起重试。' };
  }
  const result = await input.retry(input.taskId);
  return { attempted: true, reason: '', result };
}
