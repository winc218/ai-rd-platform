import React from 'react';
import { Tag, Tooltip } from 'antd';
import { ClockCircleOutlined } from '@ant-design/icons';

/**
 * 等待天数徽标（认领卡点：WAIT_APPROVE 已等待 N 天）。
 *
 * <p>对齐 08 增量 PRD §4M.3：超过催办阈值（默认 2 天）显示为橙色警示，
 * 供 AI 认领面板「等待天数」列/行使用。</p>
 */
export default function WaitDaysBadge({
  days,
  threshold = 2,
}: {
  days?: number | null;
  threshold?: number;
}) {
  const n = days ?? 0;
  const overdue = n >= threshold;
  const tag = (
    <Tag
      color={overdue ? 'orange' : 'default'}
      icon={<ClockCircleOutlined />}
      style={{ fontSize: 11 }}
    >
      等待 {n} 天
    </Tag>
  );
  return overdue ? (
    <Tooltip title={`已等待 ${n} 天未 approve（阈值 ${threshold} 天，已触发催办）`}>{tag}</Tooltip>
  ) : (
    tag
  );
}
