import React, { useEffect, useState } from 'react';
import { Alert, Button, Divider, Input, Modal, Radio, Select, Space, Tag, Tooltip, message } from 'antd';
import { CheckOutlined, RollbackOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { requirementApi } from '../../api';
import {
  REJECT_TARGET_LABEL, STAGE_API_KEY, defaultRejectTarget, rejectOptionsOf,
} from '../../api/reject';
import type { RejectRequest, RejectTarget } from '../../api/reject';
import { usePermission } from '../../stores/auth';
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
    setLoading(true);
    try {
      await requirementApi.confirm(requirement.id, stageKey as string, '');
      message.success('确认成功，流程已推进');
      // ⑧ 确认完成 = 全流程完成 → 自动跳提测管理页
      if (stage.stage === 'TEST_REPORT') {
        message.success('全流程已完成，即将进入提测管理页');
        setTimeout(() => navigate('/submit-test'), 600);
      } else {
        ctx.reload();
      }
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

  const disabled = !allowed || !stage.canConfirm;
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
        {disabled ? (
          <Tooltip title="当前角色无权确认该阶段（按钮已置灰）">{button}</Tooltip>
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
