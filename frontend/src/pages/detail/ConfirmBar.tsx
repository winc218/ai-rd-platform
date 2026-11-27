import React, { useEffect, useState } from 'react';
import { Alert, Button, Checkbox, Divider, Input, Modal, Radio, Select, Space, Tag, Tooltip, message } from 'antd';
import { CheckOutlined, RollbackOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { requirementApi } from '../../api';
import type { AcceptanceSummaryVO } from '../../api';
import { isGateConflict } from '../../utils/acceptanceGate';
import { aiApi } from '../../api/ai';
import type { AiExecutionVO } from '../../api/ai';
import { SKILL_STAGES_OF_FLOW } from '../../hooks/useHumanConfirmFlag';
import {
  REJECT_TARGET_LABEL, STAGE_API_KEY, defaultRejectTarget, rejectOptionsOf,
} from '../../api/reject';
import type { RejectRequest, RejectTarget } from '../../api/reject';
import { usePermission } from '../../stores/auth';
import { humanConfirmTriText, parseLevelMethodText, resolveHumanConfirm, toParseLevel } from '../../utils/specPreReview';
import type { DetailContext } from '../RequirementDetail';

/**
 * 4 个人工确认卡点的统一右上角操作区（确认放行 / 打回；角色不符置灰）。
 *
 * <p>打回弹窗 = **去向选择（Radio，按 stage 动态渲染）+ 原因（必填）**：
 * 阶段 × 去向矩阵见 `api/reject.ts` 的 `REJECT_OPTIONS_BY_STAGE`；连续打回达阈值
 * （**第 4 次**打回起，与后端 `rejectSeq > maxRounds` 的 409 口径一致）时
 * 「按意见重新生成」置灰，只能转人工或退回上一节点。</p>
 */
export default function ConfirmBar({ ctx }: { ctx: DetailContext }) {
  const { requirement } = ctx;
  // A2 #2：确认/打回用「真实当前阶段」（derivedStageNode），不用内容区正在查看的历史阶段，
  // 否则用户点 stepper 回看历史时页头主行动会消失。
  const stage = ctx.derivedStageNode || ctx.currentStage;
  const navigate = useNavigate();
  const [rejectOpen, setRejectOpen] = useState(false);
  const [reason, setReason] = useState('');
  const [target, setTarget] = useState<RejectTarget>('REGENERATE');
  const [retestStoryIds, setRetestStoryIds] = useState<number[]>([]);
  const [stories, setStories] = useState<any[]>([]);
  const [storiesLoading, setStoriesLoading] = useState(false);
  const [storiesUnavailable, setStoriesUnavailable] = useState(false);
  const [loading, setLoading] = useState(false);
  /**
   * 本阶段最近一次 AI 产物是否需要人工核对（解析链 L4/L5）。
   *
   * <p>数据源：`GET /ai/executions?requirementId=&stage=` 的最近一条 `needsHumanConfirm`。
   * 为 `true` 时确认按钮旁必须出现「已人工核对」勾选——否则用户点确认会撞后端 409 却
   * 不知道该做什么（产品口径 §10 第 2 条：`needsHumanConfirm` 必须被消费）。</p>
   *
   * <p>`null` = 还没查到 / 接口不可用 → 不显示勾选（后端仍会兜底校验）。</p>
   */
  const [needsHuman, setNeedsHuman] = useState<boolean | null>(null);
  /**
   * 同一条留痕记录上的解析级别（`AiExecutionVO.parseLevel`）。
   *
   * <p>它本来就在 `latest` 那个对象上，取 `needsHumanConfirm` 的时候顺手就能拿到，
   * 之前被丢掉了，于是文案只能写死「L4/L5」这个区间——值就在手边，没人接。
   * 这和 `RealAiGateway` 里硬写 `0` 是同一个形状，属于接线缺陷，不是配色决策。</p>
   */
  const [parseLevel, setParseLevel] = useState<number | null>(null);
  const [humanReviewed, setHumanReviewed] = useState(false);

  /** 当前阶段对应的 `SkillStageEnum` 候选（一个流程阶段可能覆盖多个 Skill 阶段，如 ⑤⑥⑦）。 */
  const SKILL_STAGES_OF: Record<string, string[]> = SKILL_STAGES_OF_FLOW;

  // 拉最近一条留痕，判断是否需要人工核对（只对卡点阶段有意义）
  useEffect(() => {
    const flowStage = stage?.stage;
    const candidates = flowStage ? SKILL_STAGES_OF[flowStage] : undefined;
    if (!candidates || candidates.length === 0) {
      setNeedsHuman(null);
      setParseLevel(null);
      return undefined;
    }
    let alive = true;
    setNeedsHuman(null);
    // 切阶段时必须一起清：否则停在上一个阶段的级别上，说的是另一份产物的事
    setParseLevel(null);
    setHumanReviewed(false);
    (async () => {
      try {
        // 一个流程阶段可能对应多个 Skill 阶段：逐个查，取最近一条（id 最大）的标记
        const results = await Promise.all(candidates.map((s) =>
          aiApi.executions({ requirementId: requirement.id, stage: s, page: 1, size: 1 })
            .then((resp) => resp.data?.data?.records?.[0] as AiExecutionVO | undefined)
            .catch(() => undefined)));
        if (!alive) {
          return;
        }
        const latest = results
          .filter((r): r is AiExecutionVO => !!r)
          .sort((a, b) => Number(b.id) - Number(a.id))[0];
        // 三态原样透出：`Boolean(...)` 会把 null 变成 false，等于把「不知道」
        // 说成「不需要」，用户就不勾「已人工复核」了。未知时给 null，由渲染层说明。
        setNeedsHuman(latest ? resolveHumanConfirm(latest) : null);
        // 同一个对象上顺手取，不另外查一次，也不猜。
        // 必须带上 `parseLevelState`：状态 UNKNOWN / NOT_APPLICABLE 时不许显示数字。
        setParseLevel(toParseLevel(latest?.parseLevel, latest?.parseLevelState));
      } catch {
        if (alive) {
          setNeedsHuman(null);   // 接口不可用：不擅自加校验，后端兜底
          setParseLevel(null);
        }
      }
    })();
    return () => { alive = false; };
  }, [requirement.id, stage?.stage]);

  // A2 脏检查：打回弹窗打开期间视为有未提交内容，阶段推进不自动切走
  useEffect(() => {
    ctx.registerStageDirty(rejectOpen);
    return () => ctx.registerStageDirty(false);
  }, [rejectOpen, ctx.registerStageDirty]);

  const stageKey = stage ? STAGE_API_KEY[stage.stage] : undefined;
  const permission = !stage ? 'req:confirm'
    : stage.stage === 'REQUIREMENT_REVIEW' ? 'req:confirm'
    : stage.stage === 'SPEC_REVIEW' ? 'spec:confirm'
    : stage.stage === 'FEATURE_STORY' ? 'feature:confirm' : 'report:confirm';
  const allowed = usePermission(permission);
  const options = rejectOptionsOf(stageKey);
  const { rejectInfo } = ctx;
  const forcedManual = rejectInfo.forcedManual;

  /** 打回后状态不再是待确认，弹窗重置时同步复位去向与故事选择。 */
  useEffect(() => {
    if (!rejectOpen) {
      setRetestStoryIds([]);
      setStories([]);
      setStoriesUnavailable(false);
    }
  }, [rejectOpen]);

  if (!stage || !stage.confirmGate) {
    return null;
  }

  const waiting = stage.status === 'WAITING_CONFIRM';
  if (!waiting) {
    return null;
  }

  const openReject = async () => {
    // 达阈值时缺省落到第一个可选去向（非 REGENERATE），避免用户一进来就撞红线
    const preferred = forcedManual
      ? (options.find((o) => o.value !== 'REGENERATE')?.value || defaultRejectTarget(stageKey))
      : defaultRejectTarget(stageKey);
    setTarget(preferred);
    setReason('');
    setRejectOpen(true);
    if (stageKey === 'TEST_REPORT') {
      // ⑧ 指定故事重跑需要故事清单（接口未就绪时降级：只能选「全部重跑」）
      setStoriesLoading(true);
      setStoriesUnavailable(false);
      try {
        const resp = await requirementApi.userStories(requirement.id);
        setStories(resp.data?.data || []);
      } catch (err: any) {
        setStories([]);
        setStoriesUnavailable(true);
        // eslint-disable-next-line no-console
        console.warn(
          `[reject] 故事清单加载失败（HTTP ${err?.response?.status ?? '网络错误'}），`
          + '「指定故事重跑」暂不可用，已降级为「全部重跑」',
        );
      } finally {
        setStoriesLoading(false);
      }
    }
  };

  const doConfirm = async () => {
    // B1：④ 需要补仓库时先开内联抽屉（0 关联不发请求、不弹 409，也在抽屉里完成人工确认）
    const linkCount = ctx.repoScope ? Number(ctx.repoScope.linkCount || 0) : null;
    if (stage?.stage === 'FEATURE_STORY' && linkCount === 0) {
      ctx.openRepoDrawer();
      return;
    }
    /**
     * 【V45】⑧ 前置门禁**预检**（照 ④ 的 `openRepoDrawer` 范式：能就地解决的，不发那个注定失败的请求）。
     *
     * <p>三条口径，缺一条就会出错：</p>
     * <ol>
     *   <li><b>只对 ⑧ 预检</b>（其它阶段没有这道门禁，多打一次请求纯属浪费）；</li>
     *   <li><b>关闭态安静跳过</b>：`/acceptance-summary` 关闭态 404 → `refreshGateSummary()` 返回
     *       null → 直接走原路径。<b>读数 ≠ 阻断</b>：没开这道门禁时，即便历史上有未验收的 AC，
     *       确认按钮也必须照常可点且成功（判据：关闭态零漂移）；</li>
     *   <li><b>有阻断就不发请求</b>，直接把下面的 ⑧ 卡片展开。用户要的是"哪几条没过"，
     *       不是一句"操作失败"。</li>
     * </ol>
     */
    let gateChecked: AcceptanceSummaryVO | null = null;
    /** 本次请求是否在"门禁开启"下发出（决定 catch 里要不要自己提示错误）。 */
    let gateActive = false;
    setLoading(true);
    try {
      if (stage?.stage === 'TEST_REPORT') {
        // 预检也打网络，所以放进 loading 区间：否则按钮会在这一小段时间里看起来"没反应"
        gateChecked = await ctx.refreshGateSummary();
        const blocked = Array.isArray(gateChecked?.blocking) ? gateChecked!.blocking.length : 0;
        if (blocked > 0) {
          ctx.setGateExpanded(true);
          message.warning(`⑧ 验收核验未通过（阻断 ${blocked} 条）：已在下方展开清单，没有发出确认请求`);
          return;
        }
      }
      gateActive = gateChecked?.gateEnabled === true;
      // 需人工核对时带上勾选结果：后端在 stateMachine.transition 之前校验，
      // 未勾选会 409 且状态不变（不会出现「页面说失败、库里已推进」）。
      // 门禁开启时置 silent：被 409 挡下的是"七项 + 附注"的多行整句，由下方 ⑧ 卡片整块渲染，
      // 不能再让全局拦截器把同一段话弹一遍（toast 会把卡片盖住）。其它错误在这里自己提示。
      await requirementApi.confirm(
        requirement.id,
        stageKey as string,
        '',
        needsHuman === true ? humanReviewed : undefined,
        gateActive,
      );
      message.success('确认成功，流程已推进');
      // ⑧ 确认完成 = 全流程完成 → 自动跳提测管理页
      if (stage.stage === 'TEST_REPORT') {
        message.success('全流程已完成，即将进入提测管理页');
        setTimeout(() => navigate('/submit-test'), 600);
      } else {
        ctx.reload();
      }
    } catch (err: any) {
      const status = err?.response?.status;
      const msg = err?.response?.data?.message;
      /**
       * ⑧ 门禁 409：识别方式**只看首行序号 `①`**（`isGateConflict`），
       * 不在前端匹配任何文案片段——七项文案的唯一真值在服务端 `buildGateMessage`，
       * 前端只允许"取 `message` 并原样渲染"（PRD §4.4.2 文案归属）。
       * 这条分支是预检之后数据又变了（并发验收 / 刚被取消验收）时的兜底。
       */
      if (isGateConflict(status, msg)) {
        ctx.setGateExpanded(true);
        message.warning('⑧ 验收核验未通过：已展开下方「验收核验」区，按清单补齐后可原地重试');
        ctx.refreshGateSummary().catch(() => undefined);
        return;
      }
      // 409 = 需人工核对未勾选（后端在 transition 之前拦截，状态未变）。
      // 直接勾选会触发重新渲染，让用户看到勾选框后自己确认，避免"点了没反应"。
      if (status === 409 && /人工核对|人工确认/.test(String(msg || ''))) {
        setNeedsHuman(true);
        setHumanReviewed(false);
        message.warning('该阶段 AI 产物需要人工核对：请先核对产物内容，勾选「已人工核对」后再确认');
        return;
      }
      // 本次请求被置为 silent（门禁开启），其它失败必须自己提示出去，绝不静默吞掉
      if (gateActive) {
        message.error(msg || '确认失败，请稍后重试');
      }
      // 其它 409 / 403 已由全局拦截器提示后端 message
    } finally {
      setLoading(false);
    }
  };

  const doReject = async () => {
    if (!reason.trim()) {
      message.warning('请填写打回原因');
      return;
    }
    if (target === 'RETEST_STORY' && retestStoryIds.length === 0) {
      message.warning('「指定故事重跑」必须先选择返工故事');
      return;
    }
    const body: RejectRequest = { reason: reason.trim(), rejectTarget: target };
    if (target === 'RETEST_STORY') {
      body.retestStoryIds = retestStoryIds;
    }
    setLoading(true);
    try {
      const resp = await requirementApi.reject(requirement.id, stageKey as string, body);
      const data = resp.data?.data || null;
      if (data) {
        ctx.reportRejectResult(data);
      }
      const parts: string[] = [];
      parts.push(`已打回${data?.rejectSeq ? `（第 ${data.rejectSeq} 次打回）` : ''}`);
      const roles = (data?.submitterNotifiedRoles || []).filter(Boolean);
      if (roles.length > 0) {
        parts.push(`已生成重做待办给 ${roles.join('、')}`);
      }
      if (data?.generationTaskId != null) {
        parts.push('生成完成后本页自动刷新');
      } else if (data?.statusLabel) {
        parts.push(`需求状态：${data.statusLabel}`);
      }
      message.info(parts.join('；'));
      setRejectOpen(false);
      setReason('');
      ctx.refreshGeneration();
      ctx.refreshApprovals();
      ctx.reload();
    } catch (err: any) {
      // 全局拦截器已提示后端 message（400/403/409）；此处仅补充阈值场景的可行路径
      if (err?.response?.status === 409) {
        message.warning('连续打回已达上限：请改用「转人工编辑」或「退回上一节点」');
      }
    } finally {
      setLoading(false);
    }
  };

  const disabled = !allowed || !stage.canConfirm
    // 需人工核对但未勾选 → 置灰，避免用户点了才撞 409
    || (needsHuman === true && !humanReviewed);
  const blockReason = needsHuman === true && !humanReviewed
    ? '该阶段 AI 产物判定为「需人工确认」，请先勾选「已人工核对」'
    : '当前角色无权确认该阶段（按钮已置灰）';
  const button = (
    <Button
      type="primary"
      icon={<CheckOutlined />}
      disabled={disabled}
      loading={loading}
      onClick={doConfirm}
    >
      {stage.confirmButtonText}
    </Button>
  );

  const selectedOption = options.find((o) => o.value === target);
  const storyOptions = stories.map((s: any) => ({
    value: s.id,
    label: `${s.code || s.id} ${s.title || ''}`.trim(),
  }));

  return (
    <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 12 }}>
      <Space>
        <Tag color="gold">待人工确认（卡点）</Tag>
        {/* 三态里「未留痕」必须能看见。原来这里只有 `needsHuman === true` 一档，
            null（没留痕）和 false（查实不需要）都是什么都不显示——用户看不出
            系统是「查过了说不用」还是「根本没查着」，于是不会去核对。 */}
        {needsHuman === null && (
          <Tooltip title={humanConfirmTriText(null).hint}>
            <Tag color="default" style={{ borderStyle: 'dashed' }} data-testid="human-unknown-tag">
              {humanConfirmTriText(null).tag}
            </Tag>
          </Tooltip>
        )}
        {/* v1.2：解析链判定「需人工确认」（L4/L5）时，必须勾选后才能确认。
            后端在 stateMachine.transition 之前校验，未勾选 409 且状态不变。 */}
        {needsHuman === true && (
          <Tooltip title={`该阶段 AI 产物的解析链${parseLevel
            ? `命中 L${parseLevel}（${parseLevelMethodText(parseLevel)}）`
            : '判定需人工核对，解析级别未记录'}，存在字段缺失或错位风险。请先核对产物内容再勾选。`}>
            <Checkbox
              checked={humanReviewed}
              onChange={(e) => setHumanReviewed(e.target.checked)}
              data-testid="human-reviewed-checkbox"
            >
              <span style={{ fontSize: 12 }}>已人工核对</span>
            </Checkbox>
          </Tooltip>
        )}
        {disabled ? (
          <Tooltip title={blockReason}>{button}</Tooltip>
        ) : button}
        {allowed && stage.canConfirm && (
          <Button danger icon={<RollbackOutlined />} onClick={openReject}>
            打回
          </Button>
        )}
        <Modal
          title={`打回 — ${stage.label}`}
          open={rejectOpen}
          onCancel={() => setRejectOpen(false)}
          onOk={doReject}
          confirmLoading={loading}
          okText="确认打回"
          okButtonProps={{ danger: true }}
          width={560}
          destroyOnClose
        >
          {/* 连打次数与升级提示（数据来自 stage-approvals；不可用时不猜数字） */}
          <div style={{ marginBottom: 12 }}>
            {rejectInfo.source === 'none' ? (
              <Alert
                type="info"
                showIcon
                message="打回次数未知"
                description="打回记录接口暂不可用，无法展示这是第几次打回；连续打回上限仍由服务端校验。"
              />
            ) : (
              <Space direction="vertical" size={6} style={{ width: '100%' }}>
                <Space size={8}>
                  <Tag color="volcano">这是第 {rejectInfo.nextSeq} 次打回</Tag>
                  <span style={{ fontSize: 12, color: '#8a9bb0' }}>
                    （自上次通过以来已连续打回 {rejectInfo.consecutive} 次，上限 {rejectInfo.maxRounds} 次）
                  </span>
                </Space>
                {forcedManual ? (
                  <Alert
                    type="error"
                    showIcon
                    message={`已连续打回 ${rejectInfo.consecutive} 次，再次打回将只能转人工或退回上一节点`}
                    description={`与后端口径一致：第 ${rejectInfo.maxRounds + 1} 次打回起服务端会拒绝「按意见重新生成」（409）。同一问题反复重生成通常无法收敛，需人工介入。`}
                  />
                ) : rejectInfo.nextSeq >= 2 ? (
                  <Alert
                    type="warning"
                    showIcon
                    message={`已连续打回 ${rejectInfo.consecutive} 次，第 ${rejectInfo.maxRounds + 1} 次打回起需转人工（「按意见重新生成」将不可选）`}
                  />
                ) : null}
              </Space>
            )}
          </div>

          {/* 去向选择（按 stage 动态渲染） */}
          {options.length > 0 && (
            <>
              <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 6 }}>打回去向（选择本次返工由谁来做）</div>
              <Radio.Group
                value={target}
                onChange={(e) => setTarget(e.target.value as RejectTarget)}
                style={{ width: '100%' }}
              >
                <Space direction="vertical" size={8} style={{ width: '100%' }}>
                  {options.map((option) => {
                    const blocked = forcedManual && option.value === 'REGENERATE';
                    const storyBlocked = option.value === 'RETEST_STORY' && storiesUnavailable;
                    return (
                      <Radio
                        key={option.value}
                        value={option.value}
                        disabled={blocked || storyBlocked}
                        style={{ alignItems: 'flex-start' }}
                      >
                        <span style={{ fontWeight: 600 }}>{option.label}</span>
                        <div style={{ fontSize: 12, color: '#8a9bb0' }}>
                          {blocked
                            ? '已达连续打回上限，本项已置灰：请改用「转人工编辑」或「退回上一节点」。'
                            : storyBlocked
                              ? '故事清单加载失败，暂无法指定返工故事；请改用「全部重跑」。'
                              : option.hint}
                        </div>
                      </Radio>
                    );
                  })}
                </Space>
              </Radio.Group>
            </>
          )}

          {/* ⑧ 指定故事重跑：返工故事多选 */}
          {target === 'RETEST_STORY' && (
            <div style={{ marginTop: 12 }}>
              <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 6 }}>
                选择返工故事（只重跑选中故事的 ⑤⑥⑦ 文件级结果）
              </div>
              <Select
                mode="multiple"
                allowClear
                showSearch
                optionFilterProp="label"
                style={{ width: '100%' }}
                placeholder={storiesUnavailable ? '故事清单不可用' : '请选择返工故事'}
                loading={storiesLoading}
                disabled={storiesUnavailable}
                value={retestStoryIds}
                options={storyOptions}
                onChange={(values: number[]) => setRetestStoryIds(values)}
                maxTagCount="responsive"
              />
            </div>
          )}

          <Divider style={{ margin: '14px 0 10px' }} />

          <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 6 }}>
            打回原因（必填，将作为生成上下文的输入并留痕）
          </div>
          <Input.TextArea
            rows={4}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            placeholder={
              target === 'RETEST_ALL' || target === 'RETEST_STORY'
                ? '例如：接口用例 403 场景未通过，需退回⑤重跑后重新出报告'
                : '例如：需规缺少异常分支处理，且未定义批量导入回滚策略'
            }
          />

          <div style={{ fontSize: 11, color: '#8a9bb0', marginTop: 10 }}>
            提交后：本页不会跳转，会立即显示生成/重跑进度并自动刷新；
            记录会写入本阶段「操作记录」，包含操作人、时间、去向、第几次打回。
            {selectedOption ? `（本次去向：${REJECT_TARGET_LABEL[selectedOption.value]}）` : ''}
          </div>
        </Modal>
      </Space>
    </div>
  );
}
