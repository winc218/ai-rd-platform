import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Empty, Space, Steps, Tabs, Tag, Tooltip, Upload, message } from 'antd';
import {
  ArrowLeftOutlined, CheckCircleFilled, ClockCircleOutlined,
  CloseCircleFilled, UploadOutlined, WarningOutlined,
} from '@ant-design/icons';
import { useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { requirementApi } from '../api';
import { repoScopeApi } from '../api/repo';
import {
  MAX_REJECT_ROUNDS, STAGE_API_KEY, consecutiveRejects, formatTime, isForcedManualRound, latestReject,
} from '../api/reject';
import type { RejectResponse, StageApprovalRecord } from '../api/reject';
import { DecisionTag, StatusTag } from '../components/Common';
import DeliverySummaryBar from '../components/DeliverySummaryBar';
import { usePermission } from '../stores/auth';
import { useGenerationPolling } from '../hooks/useGenerationPolling';
import { useStageFollow } from '../hooks/useStageFollow';
import ReviewPanel from './detail/ReviewPanel';
import SpecPanel from './detail/SpecPanel';
import FeatureStoryPanel from './detail/FeatureStoryPanel';
import AutoLoopPanel from './detail/AutoLoopPanel';
import ReportPanel from './detail/ReportPanel';
import ConfirmBar from './detail/ConfirmBar';
import CodeGenStagePanel from './detail/CodeGenStagePanel';
import GenerationStatusBanner, { buildGeneratedText } from './detail/GenerationStatusBanner';
import StageHistoryCard from './detail/StageHistoryCard';
import AiExecutionsCard from './detail/AiExecutionsCard';
import RepoLinkPanel from './detail/RepoLinkPanel';
import RepoQuickLinkDrawer from '../components/RepoQuickLinkDrawer';
import AcceptanceGateCard from './detail/AcceptanceGateCard';
import { previousVersionOf } from '../utils/acceptanceGate';
import type { AcceptanceSummaryVO } from '../api';
import type { GenerationPollingResult } from '../hooks/useGenerationPolling';

/**
 * 打回统计（用于弹窗「这是第 N 次打回」、阈值置灰与文案）。
 *
 * <p>`source` 标明数据可信度：`record` = 打回记录接口；`stage` = 阶段节点兜底
 * （`rejectCount`）；`none` = 接口与兜底字段均不可用（阈值判断退化为后端 409 兜底）。</p>
 */
export interface RejectInfo {
  /** 自上次通过以来的连续打回次数。 */
  consecutive: number;
  /** 下一次打回将产生的序号（= consecutive + 1）。 */
  nextSeq: number;
  maxRounds: number;
  /**
   * 下次打回是否只能「转人工编辑 / 退回上一节点」（`REGENERATE` 置灰）。
   *
   * <p>口径与后端一致：`consecutive >= maxRounds`（第 `maxRounds + 1` 次打回起），
   * 对应后端 `rejectSeq > maxRounds` 才 409 的判定。</p>
   */
  forcedManual: boolean;
  lastReject: StageApprovalRecord | null;
  source: 'record' | 'stage' | 'none';
  unavailable: boolean;
  refresh: () => void;
}

export interface DetailContext {
  requirement: any;
  stages: any[];
  /** 内容区当前展示的阶段节点（用户可手动切到历史阶段）。 */
  currentStage: any | null;
  /**
   * 当前**真实**阶段节点（由 `detail.status + stages` 推导，不受手动查看历史影响）。
   * 页头的确认/打回用它，避免用户点 stepper 看历史时主行动消失。
   */
  derivedStageNode: any | null;
  reload: () => void;
  /** 生成状态轮询结果（§3.3）。 */
  generation: GenerationPollingResult;
  /** 立即拉一次生成状态（打回成功 / 重试后调用）。 */
  refreshGeneration: () => void;
  /** 当前阶段的打回/确认记录（时间线数据源，§3.2）。 */
  approvals: StageApprovalRecord[];
  approvalsLoading: boolean;
  /** 打回记录接口不可用（后端未就绪）→ 时间线走空态降级。 */
  approvalsUnavailable: boolean;
  refreshApprovals: () => void;
  /** 打回统计（次数 / 阈值 / 最近一次打回）。 */
  rejectInfo: RejectInfo;
  /** 打回成功后由 ConfirmBar 回填本次 `rejectSeq`，用于「第 M 次{打回|退回|返工}触发」文案。 */
  reportRejectResult: (resp: RejectResponse) => void;
  /** 最近一次打回返回的序号（可能来自本页会话，刷新后为 null）。 */
  pendingRejectSeq: number | null;
  /**
   * 数据代（单调递增）：每 +1 表示「服务端产物可能已变化」，各产物面板把它放进
   * `useEffect` 依赖里，即可在生成完成 / 打回成功 / 手动 reload 时**强制重拉**。
   *
   * <p>引入原因（缺陷 P1-1 根因 A）：面板原先只依赖 `requirement.status/updatedAt`，
   * 生成完成时若这些字段未变（或两次渲染落在同一毫秒），effect 不重跑，面板会继续
   * 展示旧版本（v1），随后保存即把库里的 v2 静默覆盖。</p>
   */
  dataEpoch: number;
  /** 手动推进数据代（保存撞 409 等场景由面板自行触发重拉）。 */
  bumpDataEpoch: () => void;
  /** 面板注册「有未提交内容」（A2 阶段跟随脏检查；true 时状态推进不自动切走）。 */
  registerStageDirty: (dirty: boolean) => void;
  /** ④/⑤ 门禁真值（`GET /repo-scope`，含 confirmedAt/ByName）；null = 未取到。 */
  repoScope: any | null;
  /** 重新拉取 /repo-scope（抽屉关联/确认成功后调用）。 */
  refreshRepoScope: () => void;
  /** 打开「关联涉及仓库」抽屉（④ 内联补仓库，B1）。 */
  openRepoDrawer: () => void;
  /**
   * 验收核验汇总（v1.5）。**null = 本部署没有开启验收核验**（端点 404）——
   * 此时页面上**不挂任何验收核验组件**，也不显示"验收 x/y"（那属于新增展示，会破坏关闭态零漂移）。
   */
  gateSummary: AcceptanceSummaryVO | null;
  /** 重新拉取验收核验汇总（⑧ 预检、409 后、AC 动作成功后）。关闭态返回 null，不弹错。 */
  refreshGateSummary: () => Promise<AcceptanceSummaryVO | null>;
  /** ⑧ 卡片是否展开（ConfirmBar 预检 / 409 catch 会把它置 true）。 */
  gateExpanded: boolean;
  /** 展开 / 收起 ⑧ 卡片。 */
  setGateExpanded: (expanded: boolean) => void;
}

/** 已提示过「打回记录接口不可用」的阶段（避免页面反复 refetch 时刷屏）。 */
const warnedApprovalStages = new Set<string>();

/** 需求详情（瞬时状态视图）：8 阶段紧凑步骤条 + 节点点击联动 + 顶部需求级汇总。 */
export default function RequirementDetail() {
  const { id } = useParams();
  const reqId = Number(id);
  const [searchParams] = useSearchParams();
  const [detail, setDetail] = useState<any>(null);
  const [stages, setStages] = useState<any[]>([]);
  /**
   * 关键接口（detail / stages）的加载错误文案。
   *
   * <p>v1.2 Bug 2：没有它时，`Promise.all` 一失败页面就永远显示「加载中…」，
   * 用户分不清"在加载"和"已经失败"。有值即渲染错误态 + 重试按钮。</p>
   */
  const [loadError, setLoadError] = useState<string | null>(null);
  const [approvals, setApprovals] = useState<StageApprovalRecord[]>([]);
  const [approvalsLoading, setApprovalsLoading] = useState(false);
  const [approvalsUnavailable, setApprovalsUnavailable] = useState(false);
  const [approvalsNonce, setApprovalsNonce] = useState(0);
  // A2 #2：页头「确认 / 打回」的统计（打回次数、阈值、最近打回）按**真实当前阶段**单独取一份；
  // 「操作记录」页签仍用 activeStage 的时间线（用户看历史时该页签要显示历史阶段记录）。
  const [headApprovals, setHeadApprovals] = useState<StageApprovalRecord[]>([]);
  const [headApprovalsUnavailable, setHeadApprovalsUnavailable] = useState(false);
  const [pendingRejectSeq, setPendingRejectSeq] = useState<number | null>(null);
  const [dataEpoch, setDataEpoch] = useState(0);
  // B1：④ 门禁真值 + 内联关联仓库抽屉
  const [repoScope, setRepoScope] = useState<any>(null);
  const [repoDrawerOpen, setRepoDrawerOpen] = useState(false);
  /**
   * ⑧ 验收核验汇总（v1.5）。
   *
   * <p>`null` 的语义是**"本部署没有这套数据"**（`GET /acceptance-summary` 关闭态 404），
   * 不是"还没加载"、更不是"0 条"。所以它只驱动两件事：挂不挂卡片、能不能预检；
   * 页面其余部分（含页头的验收进度）一概不感知它 —— 关闭态与改造前逐字一致。</p>
   */
  const [gateSummary, setGateSummary] = useState<AcceptanceSummaryVO | null>(null);
  const [gateExpanded, setGateExpanded] = useState(false);
  /**
   * 「上一版 v{N}」（④ 重新生成三要素第 2 句必须带版本号）。
   *
   * <p>优先用汇总里服务端下发的 `previousVersion`；**服务端未下发时**才从版本清单按同一口径
   * 推导（当前版 = active 里最小版本号，上一版 = 小于它的最大历史版）。推导只在
   * `utils/acceptanceGate.previousVersionOf` 一处，两个来源不会各算一遍。</p>
   */
  const [previousVersion, setPreviousVersion] = useState<number | null>(null);
  const notifiedTaskRef = useRef<string>('');
  const navigate = useNavigate();
  const canUpdateDoc = usePermission('req:update-doc');

  // A2：阶段跟随（status 跨阶段流转 → 自动跟随；手动点步骤条锁定；脏检查暂缓切换）
  const focusStage = searchParams.get('focusStage');
  const {
    activeStage,
    derivedStage,
    locked: stageLocked,
    pendingStage: pendingFollowStage,
    selectStage,
    backToCurrent,
    followPending,
    registerDirty: registerStageDirty,
  } = useStageFollow({ status: detail?.status, stages, focusStage });

  /** 推进数据代：所有产物面板（需规/特性故事/测试报告）据此立即重拉。 */
  const bumpDataEpoch = useCallback(() => setDataEpoch((n) => n + 1), []);

  /** 只刷 ④ 门禁真值（抽屉关联/确认成功后调用，避免整页重载闪烁）。 */
  const refreshRepoScope = useCallback(async () => {
    const resp = await repoScopeApi.get(reqId).catch(() => null);
    setRepoScope(resp?.data?.data || null);
  }, [reqId]);

  /**
   * 拉一次 ⑧ 验收核验汇总。
   *
   * <p><b>关闭态走到这里是安静的</b>：接口 404 + 请求带 `silent` → 不弹全局错误、不打红日志，
   * 结果落成 `null`，页面因此**不挂卡片**（不是挂一个空壳）。这是本仓既有约定
   * （`app.insights.enabled=false` 时 `/insights/summary` 返 404，见 `BasicLayout.tsx:56-59`）。</p>
   *
   * @returns 开启态返回汇总；关闭态 / 请求失败返回 null
   */
  const refreshGateSummary = useCallback(async (): Promise<AcceptanceSummaryVO | null> => {
    const resp = await requirementApi.acceptanceSummary(reqId).catch(() => null);
    const data = (resp?.data?.data ?? null) as AcceptanceSummaryVO | null;
    const usable = data && data.gateEnabled === true ? data : null;
    setGateSummary(usable);
    return usable;
  }, [reqId]);

  const reload = useCallback(async () => {
    /**
     * v1.2 Bug 2 修复：`Promise.all` 原先没有 catch。
     *
     * <p>失败时（401 / 网络错误 / 后端 500）`setDetail` 永不执行 → `detail` 恒为 null
     * → 页面永久停在「加载中…」，且<b>没有任何错误提示</b>，用户只能反复刷新。
     * 后端重启导致 token 失效时这是必现路径。</p>
     *
     * <p>现在区分两类失败：</p>
     * <ul>
     *   <li><b>关键接口</b>（detail / stages）失败 → 记录错误并渲染错误态（含重试按钮）；</li>
     *   <li><b>可选接口</b>（repo-scope）失败 → 保持既有降级（null），不阻断页面。</li>
     * </ul>
     *
     * <p>401 由 `client.ts` 拦截器统一跳登录，这里只需不再静默。</p>
     */
    setLoadError(null);
    try {
      const [detailResp, stagesResp, scopeResp] = await Promise.all([
        requirementApi.detail(reqId),
        requirementApi.stages(reqId),
        // 可选接口：失败不影响主体（交付设定的门禁真值，缺失时显示「状态未知」）
        repoScopeApi.get(reqId).catch(() => null),
      ]);
      setDetail(detailResp.data.data);
      setRepoScope(scopeResp?.data?.data || null);
      const stageList = stagesResp.data.data || [];
      setStages(stageList);
      // 阶段定位交由 useStageFollow 统一处理（A2）：首次进入落当前阶段，
      // 此后只在 detail.status 跨阶段流转时跟随；不再在这里保留旧 activeStage。
      // 兜底：任何一次 reload（打回成功 / 生成完成 / 用户手动刷新）都推进数据代，
      // 保证面板不依赖 `updatedAt` 是否真的变化（缺陷 P1-1 根因 A）。
      bumpDataEpoch();
      // ⑧ 验收核验汇总：与主体并行、失败不阻断（关闭态 404 是正常情形，不是错误）
      refreshGateSummary().catch(() => undefined);
    } catch (err: any) {
      // 401 时拦截器已在跳转，此处不再刷错误文案（页面即将离开）
      if (err?.__airdUnauthorized) {
        return;
      }
      const status = err?.response?.status;
      const serverMsg = err?.response?.data?.message;
      setLoadError(
        status
          ? `加载失败（HTTP ${status}）：${serverMsg || '请稍后重试'}`
          : `加载失败：${err?.message || '网络异常，请检查服务是否可用'}`,
      );
      // eslint-disable-next-line no-console
      console.error('[requirement-detail] 关键接口加载失败', err);
    }
  }, [reqId, bumpDataEpoch, refreshGateSummary]);

  useEffect(() => {
    reload();
  }, [reload]);

  /**
   * 只有"上一版确有验收记录"时才需要版本号（第 2 句要带 `v{N}`）。
   * 服务端已给 `previousVersion` 时不再发请求；拿不到就保持 null，
   * 由卡片决定**不渲染**那一句（不许写"上一版"这种没有指代的词）。
   */
  useEffect(() => {
    const hadAccepted = gateSummary?.previousVersionHadAccepted === true;
    const fromServer = typeof gateSummary?.previousVersion === 'number'
      ? gateSummary!.previousVersion
      : null;
    if (fromServer != null) {
      setPreviousVersion(fromServer);
      return;
    }
    if (!hadAccepted) {
      setPreviousVersion(null);
      return;
    }
    let alive = true;
    requirementApi.featureVersions(reqId)
      .then((resp) => {
        if (alive) {
          setPreviousVersion(previousVersionOf((resp.data?.data || []) as any[]));
        }
      })
      .catch(() => {
        if (alive) {
          setPreviousVersion(null);
        }
      });
    return () => { alive = false; };
  }, [gateSummary, reqId]);

  /** 打回/生成接口用的阶段键（⑤⑥⑦ 统一映射到 TEST_REPORT，见 STAGE_API_KEY 注释）。 */
  const stageKey = STAGE_API_KEY[activeStage];
  /**
   * ⑤⑥⑦ 是 AI 自闭环阶段，没有人工确认/打回动作。
   *
   * <p>它们的 `STAGE_API_KEY` 为了复用打回/生成接口被映射到 `TEST_REPORT`，
   * 若沿用该键去拉「操作记录」，会把 ⑧ 测试报告的确认人串到 ⑤⑥⑦ 上
   * （表现为「代码生成+评审 · 确认通过 王测试（QA）」这类不存在的记录），故此处直接置空。</p>
   */
  const autoLoopStage = Boolean((stages.find((s) => s.stage === activeStage) as { autoLoop?: boolean } | undefined)?.autoLoop);
  const generation = useGenerationPolling(reqId, stageKey, Boolean(stageKey));
  const generationRefresh = generation.refresh;
  const refreshApprovals = useCallback(() => setApprovalsNonce((n) => n + 1), []);

  // 打回记录：按当前阶段拉取（operate_time desc）
  const detailUpdatedAt = detail?.updatedAt;
  useEffect(() => {
    if (!stageKey || autoLoopStage) {
      setApprovals([]);
      setApprovalsUnavailable(false);
      return undefined;
    }
    let cancelled = false;
    setApprovalsLoading(true);
    requirementApi.stageApprovals(reqId, stageKey, undefined, 50)
      .then((resp) => {
        if (cancelled) return;
        setApprovals((resp.data?.data || []) as StageApprovalRecord[]);
        setApprovalsUnavailable(false);
      })
      .catch((err: any) => {
        if (cancelled) return;
        const httpStatus = err?.response?.status;
        setApprovals([]);
        setApprovalsUnavailable(true);
        const key = `${reqId}:${stageKey}`;
        if (httpStatus === 404 && !warnedApprovalStages.has(key)) {
          warnedApprovalStages.add(key);
          // eslint-disable-next-line no-console
          console.warn(
            `[stage-approvals] 接口不可用（HTTP 404），操作记录区降级为空态：`
            + `requirement=${reqId}, stage=${stageKey}`,
          );
        }
      })
      .finally(() => {
        if (!cancelled) setApprovalsLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [reqId, stageKey, autoLoopStage, detailUpdatedAt, approvalsNonce]);

  const currentNode = stages.find((s) => s.stage === activeStage) || null;
  // A2 #2：页头主行动（确认/打回）跟随「真实当前阶段」，手动查看历史阶段时仍可用
  const derivedStageNode = stages.find((s) => s.stage === derivedStage) || null;

  // 页头主行动的阶段键/自闭环标记（⑤⑥⑦ 无人工打回，不走 stage-approvals）
  const headStageKey = STAGE_API_KEY[derivedStage];
  const headAutoLoopStage = Boolean(
    (stages.find((s) => s.stage === derivedStage) as { autoLoop?: boolean } | undefined)?.autoLoop,
  );
  const headHasRecordApi = Boolean(headStageKey && !headAutoLoopStage);
  // 仅当「查看的历史阶段」与「真实当前阶段」不同时，才需要为页头单独取一份记录
  const headNeedsOwnApprovals = Boolean(headHasRecordApi && headStageKey !== stageKey);

  useEffect(() => {
    if (!headNeedsOwnApprovals || !headStageKey) {
      setHeadApprovals([]);
      setHeadApprovalsUnavailable(false);
      return undefined;
    }
    let cancelled = false;
    requirementApi.stageApprovals(reqId, headStageKey, undefined, 50)
      .then((resp) => {
        if (cancelled) return;
        setHeadApprovals((resp.data?.data || []) as StageApprovalRecord[]);
        setHeadApprovalsUnavailable(false);
      })
      .catch(() => {
        if (cancelled) return;
        // 接口不可用时由 rejectInfo 退回 stages[].rejectCount，不猜数字
        setHeadApprovals([]);
        setHeadApprovalsUnavailable(true);
      });
    return () => {
      cancelled = true;
    };
  }, [headNeedsOwnApprovals, headStageKey, reqId, detailUpdatedAt, approvalsNonce]);

  // ---- 打回统计（连续打回次数 / 阈值） ----
  const rejectInfo: RejectInfo = useMemo(() => {
    const fallbackCount = typeof derivedStageNode?.rejectCount === 'number' ? derivedStageNode.rejectCount : null;
    // 页头统计的数据源：能取真实当前阶段记录时用 headApprovals；
    // 同阶段直接复用时间线；⑤⑥⑦ 无记录接口时退回 stages[].rejectCount。
    const recordApprovals = headNeedsOwnApprovals ? headApprovals : approvals;
    const recordUnavailable = headNeedsOwnApprovals
      ? headApprovalsUnavailable
      : (!headHasRecordApi ? true : approvalsUnavailable);
    const hasRecords = !recordUnavailable;
    const consecutive = hasRecords ? consecutiveRejects(recordApprovals) : (fallbackCount ?? 0);
    const source: RejectInfo['source'] = hasRecords ? 'record' : fallbackCount !== null ? 'stage' : 'none';
    return {
      consecutive,
      nextSeq: consecutive + 1,
      maxRounds: MAX_REJECT_ROUNDS,
      forcedManual: isForcedManualRound(consecutive, MAX_REJECT_ROUNDS),
      lastReject: latestReject(recordApprovals),
      source,
      unavailable: !hasRecords && fallbackCount === null,
      refresh: refreshApprovals,
    };
  }, [
    approvals, approvalsUnavailable, headApprovals, headApprovalsUnavailable,
    headNeedsOwnApprovals, headHasRecordApi, derivedStageNode, refreshApprovals,
  ]);

  const reportRejectResult = useCallback((resp: RejectResponse) => {
    if (resp && typeof resp.rejectSeq === 'number') {
      setPendingRejectSeq(resp.rejectSeq);
    }
    notifiedTaskRef.current = '';
  }, []);

  // ---- 生成完成/失败的统一提示（完成后自动刷新面板） ----
  useEffect(() => {
    const task = generation.status?.task;
    if (!task) return;
    const key = `${task.id}:${task.state}`;
    if (notifiedTaskRef.current === key) return;
    if (task.state === 'SUCCESS') {
      notifiedTaskRef.current = key;
      const seq = pendingRejectSeq ?? (rejectInfo.source === 'record' ? rejectInfo.consecutive : null);
      message.success(buildGeneratedText(
        task.versionTo ?? null, seq, task.revisionNote ?? null, task.triggerType ?? null,
      ));
      // reload() 内会 bumpDataEpoch() → SpecPanel 等产物面板强制重拉新版本（缺陷 P1-1）
      reload();
      refreshApprovals();
    } else if (task.state === 'FAILED') {
      notifiedTaskRef.current = key;
      message.error(`AI 生成失败：${task.errorMessage || '未知原因'}（可在顶部横幅点「重试」）`);
    }
    // 仅在状态对象变化时判断，reload/refresh 引用稳定
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [generation.status]);

  // ---- 生成结束（RUNNING/PENDING → 终态）时兜底刷新 ----
  // `SUCCESS` 分支已会 reload()；这里再用「running 由 true 变 false」做一次兜底，
  // 覆盖轮询恰好错过 SUCCESS 帧（任务已结束但本条分支没进）的场景。
  const prevRunningRef = useRef(false);
  useEffect(() => {
    const wasRunning = prevRunningRef.current;
    prevRunningRef.current = generation.running;
    if (wasRunning && !generation.running) {
      // reload() 内部会 bumpDataEpoch()，面板据此强制重拉
      reload();
    }
    // 仅在 running 翻转时触发；reload 引用稳定
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [generation.running]);

  if (!detail) {
    // 加载失败必须明确说出来，不能一直显示「加载中…」让用户反复刷新
    if (loadError) {
      return (
        <div style={{ padding: 40 }} data-testid="detail-load-error">
          <Alert
            type="error"
            showIcon
            message="需求详情加载失败"
            description={(
              <div>
                <div>{loadError}</div>
                <div style={{ marginTop: 8, color: 'var(--aird-text-secondary)', fontSize: 12 }}>
                  若刚重启过服务，登录态会失效（H2 内存库每次重启清空），请重新登录后再试。
                </div>
              </div>
            )}
            action={(
              <Space direction="vertical" size={6}>
                <Button size="small" type="primary" onClick={() => { setLoadError(null); reload(); }}>
                  重试
                </Button>
                <Button size="small" onClick={() => navigate('/requirements')}>
                  返回列表
                </Button>
              </Space>
            )}
          />
        </div>
      );
    }
    return <div style={{ padding: 40, textAlign: 'center' }}>加载中…</div>;
  }

  // stepper 高亮跟随内容区（手动查看历史阶段时两者保持一致）；无匹配时回退 0
  const stepIndex = Math.max(stages.findIndex((s: any) => s.stage === (activeStage || derivedStage)), 0);
  const stepStatus = (s: any) => {
    if (s.status === 'DONE') return 'finish';
    if (s.status === 'BLOCKED') return 'error';
    if (s.status === 'WAITING_CONFIRM' || s.status === 'IN_PROGRESS') return 'process';
    return 'wait';
  };
  /** 阶段 key → 中文标签（后端 `stages[].label`；缺失时退回 key）。 */
  const stageLabelOf = (key: string) => (stages.find((s: any) => s.stage === key)?.label) || key;

  const ctx: DetailContext = {
    requirement: detail,
    stages,
    currentStage: currentNode,
    derivedStageNode,
    reload,
    generation,
    refreshGeneration: generationRefresh,
    approvals,
    approvalsLoading,
    approvalsUnavailable,
    refreshApprovals,
    rejectInfo,
    reportRejectResult,
    pendingRejectSeq,
    dataEpoch,
    bumpDataEpoch,
    registerStageDirty,
    repoScope,
    refreshRepoScope,
    openRepoDrawer: () => setRepoDrawerOpen(true),
    gateSummary,
    refreshGateSummary,
    gateExpanded,
    setGateExpanded,
  };

  return (
    <div>
      {/* 顶部需求级汇总 */}
      <div className="page-card" style={{ marginBottom: 12 }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start' }}>
          <Space direction="vertical" size={4}>
            <Space>
              <Button icon={<ArrowLeftOutlined />} type="text" onClick={() => navigate(-1)} />
              <span className="page-title" style={{ margin: 0 }}>{detail.title}</span>
              <StatusTag status={detail.status} label={detail.statusLabel} />
              <DecisionTag decision={detail.decision} label={detail.decisionLabel} />
              {generation.running && <Tag color="processing">AI 生成中（第 {generation.status?.task?.versionTo ?? generation.status?.task?.versionFrom ?? '-'} 版）</Tag>}
              {detail.milestoneWarning && (
                <Tag icon={<WarningOutlined />} color={detail.milestoneWarning.level === 'overdue' ? 'red' : 'orange'}>
                  {detail.milestoneWarning.text}
                </Tag>
              )}
            </Space>
            <Space style={{ fontSize: 12, color: '#8a9bb0' }} split="·">
              <span>{detail.code}</span>
              <span>计划：{detail.planCode} {detail.planName}</span>
              <span>特性 {detail.featureCount} 个 · 故事 {detail.storyCount} 条</span>
              <span>提测进度：{detail.submitTestProgress?.progressText || '-'}</span>
            </Space>
          </Space>
          <Space align="center">
            {/* P1-2：主行动（确认 / 打回）放页头右侧 */}
            <ConfirmBar ctx={ctx} />
            {canUpdateDoc && (
              <Upload
                showUploadList={false}
                accept=".docx,.pdf,.md,.markdown,.txt"
                beforeUpload={async (file) => {
                  await requirementApi.updateDocument(reqId, file);
                  message.success('已覆盖说明书并重新进入需求评审（不保留版本历史）');
                  reload();
                  return false;
                }}
              >
                <Button size="small" icon={<UploadOutlined />}>更新说明书</Button>
              </Upload>
            )}
          </Space>
        </div>
      </div>

      {/* V5.0：交付契约摘要条（单行紧凑，仅此处渲染一次，不随阶段切换膨胀） */}
      <DeliverySummaryBar
        requirementId={reqId}
        onOpen={() => navigate(`/requirements/${reqId}/delivery-setting`)}
      />

      {/*
        ⑧ 验收核验区（v1.5）：**只有开启态才挂**。
        关闭态 gateSummary 恒为 null → 这里不渲染任何东西（不是渲染成空壳），
        页面与改造前逐字一致：不挂卡片、不显示任何"验收 x/y"、两个新端点 404 不弹错。
        注意：本区**不含任何验收动作按钮**（本轮不开第二个验收入口，PRD §5.3）。
      */}
      <AcceptanceGateCard
        summary={gateSummary}
        expanded={gateExpanded}
        onToggle={setGateExpanded}
        previousVersion={previousVersion}
        onNavigate={(path: string) => navigate(path)}
      />

      {/* B：左竖向阶段轨 + 中阶段内容 + 右 260px 上下文栏（ARCH §4.3） */}
      <div className="rd-body">
        <aside className="page-card rd-rail" data-testid="stage-rail">
          <div className="rd-rail-title">流程阶段</div>
          <Steps
            direction="vertical"
            size="small"
            current={stepIndex}
            items={stages.map((s: any, idx: number) => ({
              title: (
                <span
                  data-testid={`stage-step-${s.order ?? idx + 1}`}
                  onClick={() => selectStage(s.stage)}
                  style={{ cursor: 'pointer' }}
                >
                  {s.label}
                  {stageLocked && activeStage === s.stage && (
                    <Tag color="blue" style={{ marginLeft: 4, fontSize: 10 }}>查看中</Tag>
                  )}
                  {s.confirmGate && <Tooltip title="人工确认卡点"><ClockCircleOutlined style={{ color: 'var(--aird-warning)', marginLeft: 4 }} /></Tooltip>}
                </span>
              ),
              status: stepStatus(s) as any,
              icon: s.status === 'DONE' ? <CheckCircleFilled /> :
                s.status === 'BLOCKED' ? <CloseCircleFilled /> : undefined,
              description: (
                <span onClick={() => selectStage(s.stage)} style={{ cursor: 'pointer', fontSize: 11 }}>
                  {s.status === 'WAITING_CONFIRM' && <Tag color="gold" style={{ fontSize: 11 }}>待确认</Tag>}
                  {s.status === 'BLOCKED' && <Tag color="red" style={{ fontSize: 11 }}>已阻断</Tag>}
                  {s.status === 'IN_PROGRESS' && <Tag color="processing" style={{ fontSize: 11 }}>进行中</Tag>}
                  {s.approvedBy && (
                    <div style={{ color: 'var(--aird-text-tertiary)' }}>
                      {s.approvedBy} · {String(s.approvedAt).slice(0, 10)}
                    </div>
                  )}
                </span>
              ),
            }))}
          />
        </aside>

        <main className="stage-panel rd-main">
          <Tabs
            defaultActiveKey="stage"
            items={[
              {
                key: 'stage',
                label: currentNode?.stage === 'FEATURE_STORY' ? '特性与故事' : '阶段内容',
                children: (
                  <>
          {/* A2：手动查看历史阶段 / 有未提交内容暂缓跟随（不静默丢输入） */}
          {stageLocked && derivedStage && (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 12 }}
              message={`查看历史阶段（当前阶段：${stageLabelOf(derivedStage)}）`}
              description="你正在查看历史阶段；需求再次推进时会自动跟随到新阶段。"
              action={<Button size="small" onClick={backToCurrent}>回到当前阶段</Button>}
            />
          )}
          {pendingFollowStage && (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 12 }}
              message={`阶段已推进到「${stageLabelOf(pendingFollowStage)}」`}
              description="当前面板有未提交内容，已暂缓自动切换；保存或放弃后会自动跟随。"
              action={<Button size="small" type="primary" onClick={followPending}>立即切换</Button>}
            />
          )}
          {/* 生成中可观测：生成中 Spin / 失败重试 / 完成后版本提示 */}
          <GenerationStatusBanner ctx={ctx} />
          {activeStage === 'REQUIREMENT_REVIEW' && <ReviewPanel ctx={ctx} />}
          {activeStage === 'SPEC_GENERATE' && <SpecPanel ctx={ctx} readOnlyHint="② 需规生成为 AI 自动阶段，生成完成后自动进入需规评审。" />}
          {activeStage === 'SPEC_REVIEW' && <SpecPanel ctx={ctx} />}
          {activeStage === 'FEATURE_STORY' && <FeatureStoryPanel ctx={ctx} />}
          {activeStage === 'CODE_GEN_REVIEW' && <CodeGenStagePanel ctx={ctx} />}
          {['CODE_GEN_REVIEW', 'UNIT_TEST_VERIFY', 'API_CASE_TEST'].includes(activeStage) && (
            <AutoLoopPanel ctx={ctx} stage={activeStage} />
          )}
          {activeStage === 'TEST_REPORT' && <ReportPanel ctx={ctx} />}
                  </>
                ),
              },
              {
                key: 'delivery',
                label: '交付设定',
                children: (
                  <div>
                    <Alert
                      type="info"
                      showIcon
                      style={{ marginBottom: 12 }}
                      message="交付设定（需求级）：涉及仓库 / 提交身份 / 跨仓库协调"
                      action={<Button size="small" onClick={() => navigate(`/requirements/${reqId}/delivery-setting`)}>打开完整设定</Button>}
                    />
                    <RepoLinkPanel requirementId={reqId} onChanged={reload} compact />
                  </div>
                ),
              },
              {
                key: 'history',
                label: '操作记录',
                children: (
                  <div>
                    {/* v1.2 §0.2 第 3 条：执行留痕可查（不新增页签，卡放在既有「操作记录」内） */}
                    <div style={{ marginBottom: 12 }}>
                      <AiExecutionsCard requirementId={reqId} />
                    </div>
                    <StageHistoryCard ctx={ctx} />
                  </div>
                ),
              },
            ]}
          />
        </main>

        <aside className="rd-context" data-testid="detail-context">
          <Card size="small" title="交付状态">
            <div className="rd-ctx-row"><span>涉及仓库</span><b>{repoScope ? Number(repoScope.linkCount || 0) : '—'}</b></div>
            <div className="rd-ctx-row"><span>人工确认</span><span>{repoScope ? (repoScope.confirmed ? '已确认' : '待确认') : '状态未知'}</span></div>
            <div className="rd-ctx-row"><span>交付设定</span><a onClick={() => navigate(`/requirements/${reqId}/delivery-setting`)}>查看</a></div>
          </Card>
          <Card size="small" title="当前阶段">
            <div className="rd-ctx-row"><span>阶段</span><b>{currentNode?.label || '—'}</b></div>
            <div className="rd-ctx-row"><span>状态</span><span>{currentNode?.status || '—'}</span></div>
            <div className="rd-ctx-row"><span>确认人</span><span>{currentNode?.approvedBy || '—'}</span></div>
            <div className="rd-ctx-row"><span>打回次数</span><span>{typeof currentNode?.rejectCount === 'number' ? currentNode.rejectCount : '—'}</span></div>
          </Card>
          <Card size="small" title="生成任务">
            {generation.status?.task ? (
              <>
                <div className="rd-ctx-row"><span>状态</span><b>{generation.status.task.state}</b></div>
                <div className="rd-ctx-row"><span>版本</span><span>v{generation.status.task.versionFrom ?? '-'} → v{generation.status.task.versionTo ?? '-'}</span></div>
                <div className="rd-ctx-row"><span>完成时间</span><span>{formatTime(generation.status.task.finishedAt)}</span></div>
              </>
            ) : <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无生成任务" />}
          </Card>
          <Card size="small" title="最近打回">
            {rejectInfo.lastReject ? (
              <>
                <div className="rd-ctx-row"><span>操作人</span><b>{rejectInfo.lastReject.operatorName || '—'}</b></div>
                <div className="rd-ctx-row"><span>时间</span><span>{formatTime(rejectInfo.lastReject.operateTime)}</span></div>
                <div style={{ fontSize: 12, color: 'var(--aird-text-secondary)' }}>{rejectInfo.lastReject.comment || '—'}</div>
              </>
            ) : <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无打回记录" />}
          </Card>
          {detail.currentBlock && (
            <Card size="small" title="当前阻断">
              <div className="rd-ctx-row"><span>阶段</span><b>{detail.currentBlock.stageLabel || detail.currentBlock.stage}</b></div>
              <div style={{ fontSize: 12, color: 'var(--aird-text-secondary)' }}>{detail.currentBlock.reason || '—'}</div>
            </Card>
          )}
        </aside>
      </div>

      {/* B1：④ 内联补仓库抽屉（不离开详情页、不弹 409） */}
      <RepoQuickLinkDrawer
        open={repoDrawerOpen}
        requirementId={reqId}
        scope={repoScope}
        onClose={() => setRepoDrawerOpen(false)}
        onLinked={async () => {
          await refreshRepoScope();
          reload();
        }}
      />
    </div>
  );
}
