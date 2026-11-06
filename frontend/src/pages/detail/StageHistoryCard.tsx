import React, { useMemo, useState } from 'react';
import { Button, Card, Empty, Space, Tag, Tooltip, Typography } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { Timeline } from 'antd';
import {
  ESCALATION_LABEL, GENERATION_STATE_LABEL, REJECT_TARGET_LABEL, STAGE_ACTION_LABEL, formatTime,
} from '../../api/reject';
import type { StageApprovalRecord } from '../../api/reject';
import type { DetailContext } from '../RequirementDetail';

/** 默认展示的最近记录条数（避免长历史撑爆卡点区）。 */
const DEFAULT_VISIBLE = 8;

/** 动作 → 时间线颜色（与 AntD 既有语义色一致，不引入新视觉）。 */
function actionColor(action: string): string {
  const key = String(action || '').toUpperCase();
  if (key === 'REJECT') return 'red';
  if (key === 'ROLLBACK') return 'orange';
  if (key === 'APPROVE') return 'green';
  return 'gray';
}

function actionLabel(action: string): string {
  const key = String(action || '').toUpperCase();
  return STAGE_ACTION_LABEL[key] || key || '操作';
}

/**
 * 卡点区「操作记录」时间线（T04 验收标准 ④）。
 *
 * <p>数据来自 `GET /requirements/{id}/stage-approvals?stage=...`（§3.2），
 * 单表混排打回 / 确认 / 回滚，天然按 `operate_time desc`。接口不可用时降级为空态，
 * 不白屏、不弹错。</p>
 */
export default function StageHistoryCard({ ctx }: { ctx: DetailContext }) {
  const { approvals, approvalsLoading, approvalsUnavailable, currentStage } = ctx;
  const [expanded, setExpanded] = useState(false);

  const shown = useMemo(
    () => (expanded ? approvals : approvals.slice(0, DEFAULT_VISIBLE)),
    [approvals, expanded],
  );

  const rejectCount = approvals.filter((a) => String(a.action).toUpperCase() === 'REJECT').length;

  const items = shown.map((record: StageApprovalRecord) => {
    const key = `${record.action}:${record.id}`;
    const target = record.rejectTarget ? REJECT_TARGET_LABEL[record.rejectTarget] || record.rejectTarget : null;
    const escalation = record.escalationLevel && record.escalationLevel !== 'NONE'
      ? ESCALATION_LABEL[record.escalationLevel] || record.escalationLevel
      : null;
    return {
      key,
      color: actionColor(record.action),
      children: (
        <div style={{ fontSize: 12.5, lineHeight: 1.75 }}>
          <Space size={6} wrap>
            <b>{actionLabel(record.action)}</b>
            {typeof record.rejectSeq === 'number' && (
              <Tag color={record.action === 'REJECT' ? 'volcano' : 'default'} style={{ marginInlineEnd: 0 }}>
                第 {record.rejectSeq} 次打回
              </Tag>
            )}
            {target && <Tag color="geekblue" style={{ marginInlineEnd: 0 }}>去向：{target}</Tag>}
            {escalation && (
              <Tooltip title="连续打回达阈值：第 2 次起预警，第 3 次起必须先转人工">
                <Tag color="red" style={{ marginInlineEnd: 0 }}>{escalation}</Tag>
              </Tooltip>
            )}
            {record.generationState && (
              <Tag color={record.generationState === 'FAILED' ? 'red' : record.generationState === 'SUCCESS' ? 'green' : 'processing'} style={{ marginInlineEnd: 0 }}>
                生成：{GENERATION_STATE_LABEL[record.generationState] || record.generationState}
              </Tag>
            )}
            {typeof record.artifactVersion === 'number' && (
              <Tag style={{ marginInlineEnd: 0 }}>产物 v{record.artifactVersion}</Tag>
            )}
          </Space>
          <div style={{ color: '#8a9bb0' }}>
            {record.operatorName || '系统'}
            {record.operatorRole ? `（${record.operatorRole}）` : ''}
            {' · '}
            {formatTime(record.operateTime)}
            {record.generationTaskId != null ? ` · 生成任务 #${record.generationTaskId}` : ''}
          </div>
          {record.comment && (
            <div style={{ marginTop: 2 }}>
              <span style={{ color: '#8a9bb0' }}>原因：</span>
              {record.comment}
            </div>
          )}
          {record.revisionNote && (
            <div style={{ marginTop: 2 }}>
              <span style={{ color: '#8a9bb0' }}>生成说明：</span>
              {record.revisionNote}
            </div>
          )}
          {record.respondedAt && (
            <div style={{ color: '#8a9bb0', marginTop: 2 }}>已响应：{formatTime(record.respondedAt)}</div>
          )}
        </div>
      ),
    };
  });

  const stageLabel = currentStage?.label ? `${currentStage.label} · ` : '';

  return (
    <Card
      size="small"
      style={{ marginTop: 12 }}
      title={`${stageLabel}操作记录`}
      extra={
        <Space size={8}>
          {rejectCount > 0 && (
            <Tag color="red">本阶段累计打回 {rejectCount} 次</Tag>
          )}
          <Button size="small" icon={<ReloadOutlined />} loading={approvalsLoading} onClick={ctx.refreshApprovals}>
            刷新
          </Button>
        </Space>
      }
    >
      {approvals.length === 0 ? (
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description={
            <Typography.Text type="secondary">
              {approvalsUnavailable
                ? '操作记录接口暂不可用（后端可能尚未部署该接口），已降级为空态；不影响确认/打回操作'
                : (currentStage as { autoLoop?: boolean } | null)?.autoLoop
                  ? '该阶段为 AI 自闭环（无人工确认/打回）；生成产物与通过轮次见上方面板'
                  : '暂无操作记录：本阶段的打回 / 确认 / 退回动作会在此按时间倒序留痕'}
            </Typography.Text>
          }
        />
      ) : (
        <>
          <Timeline items={items} />
          {approvals.length > DEFAULT_VISIBLE && !expanded && (
            <Button type="link" size="small" onClick={() => setExpanded(true)}>
              展开全部 {approvals.length} 条
            </Button>
          )}
          {expanded && approvals.length > DEFAULT_VISIBLE && (
            <Button type="link" size="small" onClick={() => setExpanded(false)}>
              收起（仅显示最近 {DEFAULT_VISIBLE} 条）
            </Button>
          )}
        </>
      )}
    </Card>
  );
}
