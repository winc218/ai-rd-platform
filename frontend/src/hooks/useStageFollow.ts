import { useCallback, useEffect, useMemo, useRef, useState } from 'react';

/** 阶段节点最小字段（`GET /requirements/{id}/stages` 的子集）。 */
interface StageNode {
  stage: string;
  status?: string;
  label?: string;
}

/**
 * 从 `stages[]` + `status` 推导「当前阶段」（ARCH-v1.1 §4.1，纯函数，可单测）。
 *
 * <p>规则：</p>
 * <ol>
 *   <li>{@code WAITING_CONFIRM} &gt; {@code BLOCKED} &gt; {@code IN_PROGRESS}——人工卡点优先，
 *       避免 ⑤ 自动链路进行中时把 ④ 待确认误判为当前阶段；</li>
 *   <li>全部 {@code DONE} 且 {@code status=COMPLETED} → {@code TEST_REPORT}（⑧）；</li>
 *   <li>无当前节点（{@code TERMINATED}、脏数据）→ 最后一个非 {@code PENDING} 节点；
 *       全部 PENDING 时取最后一项（不返回空，避免内容区无面板）；</li>
 *   <li>空数组返回空串，由调用方保留上次阶段。</li>
 * </ol>
 *
 * @param stages 阶段节点列表（可空）
 * @param status 需求当前状态（`detail.status`，可空）
 * @returns 当前阶段 key（`MergedStageEnum.name()`）
 */
export function deriveCurrentStage(stages: StageNode[] | null | undefined, status?: string | null): string {
  if (!stages || stages.length === 0) {
    return '';
  }
  const findByStatus = (s: string) => stages.find((x) => x.status === s);
  const waiting = findByStatus('WAITING_CONFIRM');
  if (waiting) {
    return waiting.stage;
  }
  const blocked = findByStatus('BLOCKED');
  if (blocked) {
    return blocked.stage;
  }
  const inProgress = findByStatus('IN_PROGRESS');
  if (inProgress) {
    return inProgress.stage;
  }
  if (status === 'COMPLETED') {
    const report = stages.find((x) => x.stage === 'TEST_REPORT');
    if (report) {
      return report.stage;
    }
  }
  const lastTouched = [...stages].reverse().find((x) => x.status && x.status !== 'PENDING');
  return lastTouched?.stage || stages[stages.length - 1].stage || '';
}

export interface StageFollowOptions {
  /** `detail.status`：只有它变化（跨阶段流转完成）才触发自动跟随。 */
  status?: string | null;
  /** `GET /requirements/{id}/stages` 返回的阶段节点。 */
  stages: StageNode[];
  /** 旧链接 `?focusStage=`：仅首次进入生效，之后不再覆盖跟随。 */
  focusStage?: string | null;
}

export interface StageFollowResult {
  /** 内容区当前展示的阶段。 */
  activeStage: string;
  /** 由 status + stages 推导出的当前阶段（stepper 的「当前阶段」）。 */
  derivedStage: string;
  /** 用户正在查看历史阶段（手动点过步骤条）。 */
  locked: boolean;
  /** 状态已推进但当前面板有未提交内容，暂缓切换的目标阶段。 */
  pendingStage: string | null;
  /** 用户点击步骤条：切到该阶段并锁定（点当前阶段则等价解锁）。 */
  selectStage: (stage: string) => void;
  /** 回到当前阶段（清除锁定与暂缓切换）。 */
  backToCurrent: () => void;
  /** 放弃暂缓、立即切到 pendingStage。 */
  followPending: () => void;
  /** 面板注册「有未提交内容」：true 时状态推进不自动切走（A2 #5 不静默丢输入）。 */
  registerDirty: (dirty: boolean) => void;
}

/**
 * 详情页阶段跟随（A2，ARCH-v1.1 §4.1/§4.2）。
 *
 * <p>语义：</p>
 * <ul>
 *   <li><b>自动跟随</b>：仅当 `detail.status` 变化时按推导阶段切换；同阶段内的数据更新
 *       （版本号 +1、生成完成但仍在 ④）不切；</li>
 *   <li><b>手动锁定</b>：点步骤条即锁定，可停留阅读；<b>下一次状态流转</b>时解除锁定并跟随
 *       到新阶段（一次锁定只影响当前停留，不永久拦截跟随）；</li>
 *   <li><b>刷新/重进</b>：不保留锁定，首次进入直接落在当前 `status` 对应阶段；</li>
 *   <li><b>脏检查</b>：有未提交内容时暂缓切换并给出「立即切换」，不静默清空输入。</li>
 * </ul>
 */
export function useStageFollow({ status, stages, focusStage }: StageFollowOptions): StageFollowResult {
  const derivedStage = useMemo(() => deriveCurrentStage(stages, status), [stages, status]);
  const [activeStage, setActiveStage] = useState('');
  const [locked, setLocked] = useState(false);
  const [pendingStage, setPendingStage] = useState<string | null>(null);
  // 脏标记变化时触发一次重渲染，供「保存后自动跟随」的 effect 重新求值
  const [dirtyTick, setDirtyTick] = useState(0);

  const dirtyRef = useRef(false);
  const derivedRef = useRef('');
  derivedRef.current = derivedStage;
  const initialisedRef = useRef(false);
  const lastStatusRef = useRef<string | null>(null);
  /**
   * 上一次「已处理过」的推导阶段。
   *
   * <p>只比较 `detail.status` 不够：`RequirementStatus` 有多个状态同属一个阶段
   * （如 ④ 内 `FEATURE_STORY_GENERATING → FEATURE_STORY_PENDING_CONFIRM`），
   * 同阶段 status 变化不应解锁历史查看、不应弹「阶段已推进」假提示。因此这里
   * 记录 derivedStage 的上次值，只有它**真变了**才跟随。</p>
   */
  const lastDerivedRef = useRef('');

  // 首次进入：focusStage（旧链接）优先，否则落当前阶段；初始化后不再被 reload 覆盖
  useEffect(() => {
    if (initialisedRef.current || stages.length === 0 || !derivedStage) {
      return;
    }
    initialisedRef.current = true;
    lastStatusRef.current = status ?? null;
    lastDerivedRef.current = derivedStage;
    const target = focusStage && stages.some((x) => x.stage === focusStage) ? focusStage : derivedStage;
    setActiveStage(target);
  }, [stages, derivedStage, focusStage, status]);

  // 自动跟随：只认「cross-stage 流转」；同阶段 status 变化不切、不解锁、不提示
  useEffect(() => {
    if (!initialisedRef.current || stages.length === 0) {
      return;
    }
    const prevStatus = lastStatusRef.current;
    const nextStatus = status ?? null;
    if (prevStatus === nextStatus) {
      return;
    }
    lastStatusRef.current = nextStatus;
    if (!derivedStage) {
      return;
    }
    // 同阶段数据/状态更新（derivedStage 未变）：不动锁定、面板与提示
    if (lastDerivedRef.current === derivedStage) {
      return;
    }
    lastDerivedRef.current = derivedStage;
    // 一次锁定只挡当前停留：跨阶段流转即解锁并跟随
    if (locked) {
      setLocked(false);
    }
    if (dirtyRef.current) {
      // 有未提交内容：不切走，顶部提示「阶段已推进」
      setPendingStage(derivedStage);
      return;
    }
    setActiveStage(derivedStage);
    setPendingStage(null);
  }, [status, stages, derivedStage, locked]);

  // 暂缓切换后，脏标记被清除（保存/放弃）→ 自动跟随到新阶段
  useEffect(() => {
    if (!pendingStage || dirtyRef.current) {
      return;
    }
    setActiveStage(pendingStage);
    setPendingStage(null);
    // dirtyTick 仅用于在 registerDirty 后重新求值
  }, [pendingStage, dirtyTick]);

  const selectStage = useCallback((stage: string) => {
    setActiveStage(stage);
    setPendingStage(null);
    // 点当前阶段 = 取消「历史阶段」查看态
    setLocked(stage !== derivedRef.current);
  }, []);

  const backToCurrent = useCallback(() => {
    if (derivedRef.current) {
      setActiveStage(derivedRef.current);
    }
    setLocked(false);
    setPendingStage(null);
  }, []);

  const followPending = useCallback(() => {
    if (pendingStage) {
      setActiveStage(pendingStage);
    }
    setPendingStage(null);
  }, [pendingStage]);

  const registerDirty = useCallback((dirty: boolean) => {
    dirtyRef.current = dirty;
    setDirtyTick((t) => t + 1);
  }, []);

  // 页面切走 / 重新进入时清空脏标记，避免下次进入误挡
  useEffect(() => () => {
    dirtyRef.current = false;
  }, []);

  return {
    activeStage,
    derivedStage,
    locked,
    pendingStage,
    selectStage,
    backToCurrent,
    followPending,
    registerDirty,
  };
}
