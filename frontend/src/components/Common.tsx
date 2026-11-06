import React from 'react';
import { Tag, Tooltip } from 'antd';
import { usePermission } from '../stores/auth';

/** 需求状态标签配色。 */
const STATUS_COLORS: Record<string, string> = {
  PENDING_REVIEW: 'gold',
  SUPPLEMENTING: 'orange',
  REVIEWED: 'blue',
  SPEC_GENERATING: 'processing',
  SPEC_PENDING_REVIEW: 'gold',
  SPEC_APPROVED: 'blue',
  FEATURE_STORY_GENERATING: 'processing',
  FEATURE_STORY_PENDING_CONFIRM: 'gold',
  FEATURE_STORY_CONFIRMED: 'blue',
  CODE_GEN_REVIEWING: 'processing',
  UNIT_TEST_VERIFYING: 'processing',
  API_CASE_TESTING: 'processing',
  BLOCKED: 'red',
  REPORT_GENERATING: 'processing',
  REPORT_PENDING_CONFIRM: 'gold',
  COMPLETED: 'success',
  TERMINATED: 'default',
};

export function StatusTag({ status, label }: { status: string; label?: string }) {
  return <Tag color={STATUS_COLORS[status] || 'default'}>{label || status}</Tag>;
}

/**
 * 特性级（⑫提测 / ⑬UAT）状态标签配色。
 *
 * <p>与需求主链 `STATUS_COLORS` 分开维护：这两组状态挂在 `feature_phase_record`
 * 上、不走 `RequirementStatus`（设计 §1.2「不新增需求状态枚举值」），提测管理页复用。</p>
 */
const FEATURE_PHASE_STATUS_COLORS: Record<string, string> = {
  NOT_SUBMITTED: 'default',
  SUBMITTED: 'green',
  SUBMIT_TEST_REJECTED: 'orange',
  NOT_DONE: 'default',
  DONE: 'purple',
  UAT_REJECTED: 'red',
};

/** 特性级状态标签（提测 / UAT）。 */
export function FeaturePhaseStatusTag({ status, label }: { status?: string; label?: string }) {
  if (!status) return <Tag>-</Tag>;
  return <Tag color={FEATURE_PHASE_STATUS_COLORS[status] || 'default'}>{label || status}</Tag>;
}

/** 评审结论标签（三档）。 */
export function DecisionTag({ decision, label }: { decision?: string; label?: string }) {
  if (!decision) return <Tag>-</Tag>;
  const color = decision === 'READY' ? 'green' : decision === 'CONDITIONAL' ? 'orange' : 'red';
  return <Tag color={color}>{label || decision}</Tag>;
}

/** 按权限点渲染（无权限则隐藏；灰度模式则置灰并提示）。 */
export function HasPermission({
  code,
  children,
  mode = 'hide',
  disabledReason,
}: {
  code: string;
  children: React.ReactElement;
  mode?: 'hide' | 'disable';
  disabledReason?: string;
}) {
  const allowed = usePermission(code);
  if (allowed) return children;
  if (mode === 'hide') return null;
  return (
    <Tooltip title={disabledReason || '无权限执行该操作'}>
      {React.cloneElement(children, { disabled: true } as any)}
    </Tooltip>
  );
}

/** AC 状态标签。 */
export function AcStatusTag({ status }: { status: string }) {
  return status === 'CLARIFIED'
    ? <Tag color="green">已澄清</Tag>
    : <Tag color="orange">未澄清</Tag>;
}
