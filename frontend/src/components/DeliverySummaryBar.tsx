import React, { useCallback, useEffect, useState } from 'react';
import { Button, Tooltip } from 'antd';
import { crossRepoApi, identityApi, repoLinkApi, repoScopeApi } from '../api/repo';

/**
 * 需求详情头部：一行紧凑摘要条（PRD §6.8.3 / 原型 `renderDeliverySummaryBar`）。
 *
 * 形如：📦 N 个仓库 · 👤 牵头人 X · 🔗 M 处跨仓库依赖 · 待确认 [设定]
 *
 * ★ 关键约束：**单行紧凑、nowrap、超长省略**，且**只在需求详情顶层渲染一次**，
 *   不随阶段切换重复渲染成大区块（客户明确抱怨点）。
 *
 * ★ P0#2：状态真值改读后端 `GET /requirements/{id}/repo-scope`，不再用 localStorage 的
 *   `confirmed` 当依据。四态：未关联仓库 / 待确认 / 已确认 / 状态未知；除「已确认」外
 *   一律中性灰，不带 ⚠/⛔/红色——刺眼提示的根因就是前端把「没点确认」当成了阻断条件。
 */
type ScopeState = { known: boolean; linkCount: number; confirmed: boolean };

const STATE_TIP: Record<string, (n: number) => string> = {
  unknown: () => '涉及仓库状态加载失败，点「设定」查看；不影响浏览。',
  none: () => '本需求还没有关联仓库。④ 确认与进入 ⑤ 前需至少关联 1 个仓库。点「设定」去关联。',
  pending: (n) => `已关联 ${n} 个仓库，尚未人工确认。④ 确认时后端会校验人工确认（点「设定」可确认并留痕）。`,
  ok: (n) => `已人工确认（留痕）。涉及仓库 ${n} 个。`,
};

const STATE_LABEL: Record<string, string> = {
  unknown: '状态未知',
  none: '未关联仓库',
  pending: '待确认',
  ok: '已确认',
};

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
  const [scope, setScope] = useState<ScopeState>({ known: false, linkCount: 0, confirmed: false });

  const load = useCallback(async () => {
    const [linksResp, previewResp, depsResp, scopeResp] = await Promise.all([
      repoLinkApi.listReq(requirementId).catch(() => null),
      identityApi.commitIdentityPreview(requirementId, true).catch(() => null),
      crossRepoApi.dependencies(requirementId).catch(() => null),
      repoScopeApi.get(requirementId).catch(() => null),
    ]);
    const links: any[] = linksResp?.data?.data || [];
    setRepoCount(links.length);
    const repos: any[] = previewResp?.data?.data?.repos || [];
    const hit = repos.find((r) => !r.blocked);
    setLeaderName(hit ? hit.gitName || hit.leaderName || '未指定' : repos.length ? (repos[0].leaderName || '未指定') : '未指定');
    setDepCount((depsResp?.data?.data || []).length);
    const s: any = scopeResp?.data?.data;
    setScope(s
      ? { known: true, linkCount: Number(s.linkCount || 0), confirmed: !!s.confirmed }
      : { known: false, linkCount: links.length, confirmed: false });
  }, [requirementId]);

  useEffect(() => {
    load();
  }, [load]);

  const stateKey = !scope.known
    ? 'unknown'
    : scope.linkCount === 0
      ? 'none'
      : scope.confirmed
        ? 'ok'
        : 'pending';
  const chipStyle = stateKey === 'ok'
    ? undefined
    : { background: '#f2f4f7', color: '#5a6b7f', border: '1px solid #e4e9f0' };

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
      <Tooltip title={STATE_TIP[stateKey](scope.linkCount)}>
        <span className={`ds-state ${stateKey === 'ok' ? 'ok' : ''}`} style={chipStyle} onClick={onOpen} role="button">
          {STATE_LABEL[stateKey]}
        </span>
      </Tooltip>
      <span className="ds-btn">
        <Button size="small" type="primary" onClick={onOpen}>
          设定
        </Button>
      </span>
    </div>
  );
}
