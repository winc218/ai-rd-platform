import React, { useCallback, useEffect, useState } from 'react';
import { Button, Tooltip } from 'antd';
import { crossRepoApi, identityApi, repoLinkApi } from '../api/repo';
import { getDeliveryContract } from '../utils/delivery';

/**
 * 需求详情头部：一行紧凑摘要条（PRD §6.8.3 / 原型 `renderDeliverySummaryBar`）。
 *
 * 形如：📦 N 个仓库 · 👤 牵头人 X · 🔗 M 处跨仓库依赖 · ✅已确认 / ⚠未确认 [设定]
 *
 * ★ 关键约束：**单行紧凑、nowrap、超长省略**，且**只在需求详情顶层渲染一次**，
 *   不随阶段切换重复渲染成大区块（客户明确抱怨点）。
 */
export default function DeliverySummaryBar({
  requirementId,
  onOpen,
}: {
  requirementId: number;
  onOpen: () => void;
}) {
  const [repoCount, setRepoCount] = useState(0);
  const [leaderName, setLeaderName] = useState('未指定');
  const [depCount, setDepCount] = useState(0);
  const [confirmed, setConfirmed] = useState(false);

  const load = useCallback(async () => {
    const [linksResp, previewResp, depsResp] = await Promise.all([
      repoLinkApi.listReq(requirementId).catch(() => null),
      identityApi.commitIdentityPreview(requirementId, true).catch(() => null),
      crossRepoApi.dependencies(requirementId).catch(() => null),
    ]);
    setRepoCount((linksResp?.data?.data || []).length);
    const repos: any[] = previewResp?.data?.data?.repos || [];
    const hit = repos.find((r) => !r.blocked);
    setLeaderName(hit ? hit.gitName || hit.leaderName || '未指定' : repos.length ? (repos[0].leaderName || '未指定') : '未指定');
    setDepCount((depsResp?.data?.data || []).length);
    setConfirmed(getDeliveryContract(requirementId).confirmed);
  }, [requirementId]);

  useEffect(() => {
    load();
  }, [load]);

  return (
    <div className="deliv-summary" data-testid="delivery-summary-bar">
      <span className="ds-chip">
        📦 <b>{repoCount}</b> 个仓库
      </span>
      <span className="ds-sep">·</span>
      <span className="ds-chip">
        👤 牵头人 <b>{leaderName}</b>
      </span>
      <span className="ds-sep">·</span>
      <span className="ds-chip">
        🔗 <b>{depCount}</b> 处跨仓库依赖
      </span>
      <span className="ds-sep">·</span>
      <Tooltip title={confirmed ? '交付契约已确认（含涉及仓库 / 提交身份 / 跨仓库协调）' : '交付契约未确认，进入代码生成前需确认'}>
        <span className={`ds-state ${confirmed ? 'ok' : 'no'}`}>{confirmed ? '✅ 已确认' : '⚠ 未确认'}</span>
      </Tooltip>
      <span className="ds-btn">
        <Button size="small" type="primary" onClick={onOpen}>
          设定
        </Button>
      </span>
    </div>
  );
}
