import React, { useEffect, useState } from 'react';
import { Alert, Button, Drawer, Input, List, Space, message } from 'antd';
import { repoLinkApi } from '../api/repo';
import { formatTime } from '../api/reject';
import { usePermission } from '../stores/auth';
import RepoSelect from './RepoSelect';
import { LinkSourceTag } from './LinkSourceTag';

/** `GET /requirements/{id}/repo-scope` 的展示子集（v1.1 起含最近确认留痕）。 */
export interface RepoScopeState {
  requirementId?: number;
  linkCount?: number;
  manuallyConfirmed?: boolean;
  confirmed?: boolean;
  confirmedAt?: string | null;
  confirmedByName?: string | null;
}

/**
 * 「关联涉及仓库」抽屉（B1 ④ 门禁内联，ARCH-v1.1 §7.1 / PROGRESS §9.3）。
 *
 * <p>目标：④ 需要补仓库时不离开详情页、不弹 409、1 个仓库 3 次点击完成
 * （打开抽屉 → 选仓库 → 「关联并确认」），随后由页面继续 ④ 确认。</p>
 *
 * <p>语义：人工指定即视为确认（后端 `addManualReqLink` 写 `REPO_LINK_CONFIRM` 留痕）；
 * AI 仅推测的关联必须点「确认这些仓库」才视为已确认。已确认态的第二行
 * 「关联人 / 时间」<b>只取后端真实审计</b>（`confirmedByName/confirmedAt`），取不到整段不显示，
 * 不用前端时间兜底。</p>
 */
export default function RepoQuickLinkDrawer({
  open,
  requirementId,
  scope,
  onClose,
  onLinked,
  repoProviders,
}: {
  open: boolean;
  requirementId: number;
  scope: RepoScopeState | null;
  onClose: () => void;
  onLinked: () => Promise<void> | void;
  /** repoId → 平台信息；由有 repo:manage 的调用方另取 GET /repos 建表，拿不到就不显示平台。 */
  repoProviders?: Record<number, { provider?: string; providerLabel?: string }>;
}) {
  const canConfirm = usePermission('repo:link-confirm');
  const [links, setLinks] = useState<any[]>([]);
  const [repoId, setRepoId] = useState<number | undefined>();
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!open) {
      return;
    }
    setRepoId(undefined);
    setReason('');
    repoLinkApi.listReq(requirementId)
      .then((resp) => setLinks(resp.data?.data || []))
      .catch(() => setLinks([]));
  }, [open, requirementId]);

  const linkCount = scope ? Number(scope.linkCount || 0) : links.length;
  const confirmed = !!scope?.confirmed;
  const aiLinks = links.filter((l) => l.source === 'AI' && !l.humanOverridden);
  // 第二行只在能取到真实审计（操作人 + 时间）时显示
  const auditKnown = !!scope?.confirmedByName && !!scope?.confirmedAt;

  const addAndConfirm = async () => {
    if (!repoId) {
      message.warning('请选择要关联的仓库');
      return;
    }
    setBusy(true);
    try {
      await repoLinkApi.addReq(requirementId, { repoId, reason: reason.trim() || undefined });
      message.success('已自动确认（人工指定即视为确认）');
      await onLinked();
      onClose();
    } catch {
      /* 全局错误提示已处理 */
    } finally {
      setBusy(false);
    }
  };

  const confirmAi = async () => {
    setBusy(true);
    try {
      await repoLinkApi.confirmReq(requirementId);
      message.success('已确认这些仓库（人工确认留痕）');
      await onLinked();
      onClose();
    } catch {
      /* 全局错误提示已处理 */
    } finally {
      setBusy(false);
    }
  };

  const width = typeof window !== 'undefined' && window.innerWidth <= 1280 ? 420 : 480;

  return (
    <Drawer title="关联涉及仓库" open={open} onClose={onClose} width={width} destroyOnClose>
      <div data-testid="repo-drawer">
        {confirmed ? (
          <Alert
            type="success"
            showIcon
            style={{ marginBottom: 12 }}
            message="已自动确认（人工指定即视为确认）"
            description={auditKnown
              ? `关联人：${scope?.confirmedByName} · 时间：${formatTime(scope?.confirmedAt)}`
              : undefined}
          />
        ) : linkCount === 0 ? (
          <Alert
            type="warning"
            showIcon
            style={{ marginBottom: 12 }}
            message="本需求还没有关联仓库"
            description="④ 特性故事确认需要至少 1 个关联仓库；⑤ 代码生成 / ⑥ 单测 / ⑦ 接口测试也需要它作为输入。"
          />
        ) : (
          <Alert
            type="info"
            showIcon
            style={{ marginBottom: 12 }}
            message={`已关联 ${linkCount} 个仓库，待人工确认`}
            description={aiLinks.length > 0
              ? `其中 ${aiLinks.length} 个为 AI 推测，需点「确认这些仓库」后才视为已确认。`
              : '人工关联的仓库会直接视为已确认。'}
          />
        )}

        {links.length > 0 && (
          <List
            size="small"
            style={{ marginBottom: 12 }}
            dataSource={links}
            renderItem={(l: any) => (
              <List.Item style={{ padding: '6px 0' }}>
                <Space size={6}>
                  <b>{l.repoName || l.repoKey || l.repoId}</b>
                  <LinkSourceTag source={l.source} />
                </Space>
              </List.Item>
            )}
          />
        )}

        {!confirmed && aiLinks.length > 0 && (
          <div style={{ marginBottom: 16 }}>
            <Button type="primary" size="small" loading={busy} disabled={!canConfirm} onClick={confirmAi}>
              确认这些仓库
            </Button>
            {!canConfirm && (
              <span style={{ marginLeft: 8, fontSize: 12, color: 'var(--aird-text-tertiary)' }}>需权限点 repo:link-confirm</span>
            )}
            <div style={{ fontSize: 11.5, color: 'var(--aird-text-tertiary)', marginTop: 6 }}>
              确认后写入审计留痕（操作人 + 时间），清单变为「已确认」。
            </div>
          </div>
        )}

        {!confirmed && (
          <div>
            <div style={{ fontSize: 12.5, fontWeight: 600, marginBottom: 6 }}>手动关联仓库（人工指定即视为确认）</div>
            <RepoSelect value={repoId} onChange={(v) => setRepoId(v)} style={{ width: '100%' }} placeholder="选择仓库" repoProviders={repoProviders} />
            <Input
              style={{ marginTop: 8 }}
              placeholder="关联原因（可选，留痕展示）"
              value={reason}
              onChange={(e) => setReason(e.target.value)}
            />
            <Button
              type="primary"
              size="small"
              style={{ marginTop: 10 }}
              loading={busy}
              disabled={!repoId}
              data-testid="repo-link-confirm"
              onClick={addAndConfirm}
            >
              关联并确认
            </Button>
            <div style={{ fontSize: 11.5, color: 'var(--aird-text-tertiary)', marginTop: 6 }}>
              关联后抽屉自动关闭；随后点「确认特性与故事」继续流程。
            </div>
          </div>
        )}
      </div>
    </Drawer>
  );
}
