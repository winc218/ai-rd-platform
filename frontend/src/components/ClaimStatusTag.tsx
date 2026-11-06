import React from 'react';
import { Tag } from 'antd';
import { CLAIM_STATUS_COLOR, CLAIM_STATUS_LABEL } from '../api/claim';

/**
 * 认领状态标签（对齐 ClaimStatus：WAIT_APPROVE / CLAIMED / CLAIM_EXCEPTION / TERMINATED）。
 *
 * <p>状态色对齐原型 V5.0：待 approve 金 / 已认领 绿 / 认领异常 红 / 已终止 灰。</p>
 */
export default function ClaimStatusTag({ status }: { status?: string | null }) {
  if (!status) {
    return <Tag style={{ fontSize: 11 }}>未认领</Tag>;
  }
  const color = CLAIM_STATUS_COLOR[status] || 'default';
  const label = CLAIM_STATUS_LABEL[status] || status;
  return (
    <Tag color={color} style={{ fontSize: 11, fontWeight: 600 }}>
      {label} {status}
    </Tag>
  );
}
