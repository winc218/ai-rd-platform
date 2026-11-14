import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Empty, Form, Input, Modal, Space, Table, Tag, Tooltip, message } from 'antd';
import { PlusOutlined, ReloadOutlined, SwapOutlined, DeleteOutlined } from '@ant-design/icons';
import { repoLinkApi } from '../../api/repo';
import RepoSelect from '../../components/RepoSelect';
import { RepoProviderTag } from '../../components/RepoTag';
import { ConfidenceTag, LinkSourceTag, LowConfHint } from '../../components/LinkSourceTag';
import { usePermission } from '../../stores/auth';

/**
 * 需求仓库关联区（PRD §6.3 / §4H）。
 *
 * 需求级**粗定**：AI 推测（含推测理由 + 置信度）/ 人工指定 / 人工覆盖（保留
 * `aiSuggestedRepoJson` 留痕）/ 移除；`source=AI|MANUAL` 标签 + 确认状态。
 *
 * v2.1.0 位置变更：本组件由需求详情内区块迁入独立页「仓库与交付设定」① 涉及仓库，
 * 通过 `readOnly` 支持交付契约确认后的只读态。
 */
export default function RepoLinkPanel({
  requirementId,
  readOnly = false,
  onChanged,
  compact = false,
  repoProviders,
}: {
  requirementId: number;
  readOnly?: boolean;
  onChanged?: () => void;
  /** 详情页「交付设定」页签内嵌用：中列仅 ~616px，表格改固定布局按百分比分配，避免横向滚动 */
  compact?: boolean;
  /**
   * repoId → 平台信息的补充表。
   *
   * <p>`RepoLinkVO` 不含 provider（后端按需最小暴露），本面板自己也没有 `repo:manage`
   * 权限去取 `GET /repos`。调用方（交付设定页）有权限时可另取一份建表传进来；
   * 拿不到就不显示平台——<b>不推测</b>，否则会把 GitHub 仓库标成 GitLab，选错平台整套交付动作都会失败。</p>
   */
  repoProviders?: Record<number, { provider?: string; providerLabel?: string }>;
}) {
  const [links, setLinks] = useState<any[]>([]);
  const canRun = usePermission('codegen:run');
  const canConfirm = usePermission('repo:link-confirm');
  const canAudit = usePermission('repo:manage');

  const [addOpen, setAddOpen] = useState(false);
  const [addRepoId, setAddRepoId] = useState<number | undefined>();
  const [addReason, setAddReason] = useState('');
  const [overrideLink, setOverrideLink] = useState<any>(null);
  const [overrideRepoId, setOverrideRepoId] = useState<number | undefined>();
  const [auditOpen, setAuditOpen] = useState(false);
  const [auditRows, setAuditRows] = useState<any[]>([]);
  const [inferring, setInferring] = useState(false);

  const load = useCallback(async () => {
    const resp = await repoLinkApi.listReq(requirementId);
    setLinks(resp.data.data || []);
  }, [requirementId]);

  useEffect(() => {
    load().catch(() => undefined);
  }, [load]);

  const parseModules = (json?: string): any[] => {
    try {
      const arr = JSON.parse(json || '[]');
      return Array.isArray(arr) ? arr : [];
    } catch {
      return [];
    }
  };

  const infer = async () => {
    setInferring(true);
    try {
      const resp = await repoLinkApi.inferReq(requirementId);
      const r = resp.data.data;
      const persisted = (r.persisted || []).length;
      const suggest = (r.suggestions || []).length;
      message.success(
        `AI 已重新推测：落库 ${persisted} 项、仅建议 ${suggest} 项（阈值 ${r.threshold}）；请人工确认`,
      );
      load();
      onChanged?.();
    } finally {
      setInferring(false);
    }
  };

  const doAdd = async () => {
    if (!addRepoId) {
      message.warning('请选择仓库');
      return;
    }
    await repoLinkApi.addReq(requirementId, { repoId: addRepoId, reason: addReason || '人工指定' });
    message.success('已人工指定仓库关联（source=MANUAL），留痕已记录');
    setAddOpen(false);
    setAddRepoId(undefined);
    setAddReason('');
    load();
    onChanged?.();
  };

  const doRemove = async (link: any) => {
    await repoLinkApi.removeReq(requirementId, link.id);
    // P0#2：移除后只是「待确认」，不再用「未确认」这类告警腔；清单为空时才提示会被阻断。
    const remaining = Math.max(0, (links?.length ?? 0) - 1);
    message.success(remaining === 0
      ? '已移除该仓库关联；当前已无涉及仓库，④ 确认与进入 ⑤ 会被阻断，请重新关联后再继续。'
      : '已移除该仓库关联；清单变为「待确认」，继续进入代码生成前请重新确认。');
    load();
    onChanged?.();
  };

  const doOverride = async () => {
    if (!overrideLink || !overrideRepoId) {
      message.warning('请选择覆盖为的仓库');
      return;
    }
    await repoLinkApi.override(overrideLink.id, { repoId: overrideRepoId });
    message.success('已覆盖 AI 建议（humanOverridden=true），AI 原建议快照已保留');
    setOverrideLink(null);
    setOverrideRepoId(undefined);
    load();
    onChanged?.();
  };

  const openAudit = async () => {
    const resp = await repoLinkApi.auditReq(requirementId);
    setAuditRows(resp.data.data || []);
    setAuditOpen(true);
  };

  const columns: any[] = [
    {
      title: '仓库',
      dataIndex: 'repoName',
      width: compact ? '30%' : 220,
      ellipsis: { showTitle: true },
      render: (n: string, r: any) => {
        const p = repoProviders?.[r.repoId];
        const providerTag = p?.provider ? <RepoProviderTag provider={p.provider} label={p.providerLabel} /> : null;
        return compact ? (
          <div>
            <b>{n}</b>
            {r.repoKey && <div><code style={{ fontSize: 11 }}>{r.repoKey}</code></div>}
            {providerTag}
          </div>
        ) : (
          <Space size={6} wrap>
            <b>{n}</b>
            {r.repoKey && <code style={{ fontSize: 11 }}>{r.repoKey}</code>}
            {providerTag}
          </Space>
        );
      },
    },
    {
      title: '来源 / 置信度',
      width: compact ? '20%' : 220,
      render: (_: any, r: any) => (
        <Space size={4} wrap>
          <LinkSourceTag source={r.source} />
          <ConfidenceTag confidence={r.confidence} />
          <LowConfHint confidence={r.confidence} />
        </Space>
      ),
    },
    {
      title: '推测理由 / 关联依据',
      dataIndex: 'reason',
      width: compact ? '34%' : 360,
      ellipsis: { showTitle: true },
      render: (v: string, r: any) => (
        <div>
          <div style={{ fontSize: 12 }}>{v || '人工指定'}</div>
          {parseModules(r.matchedModulesJson).length > 0 && (
            <Space size={4} wrap style={{ marginTop: 4 }}>
              {parseModules(r.matchedModulesJson).map((m: any, i: number) => (
                <Tag key={i} style={{ fontSize: 11 }}>命中模块 {m.modulePath}</Tag>
              ))}
            </Space>
          )}
          {r.humanOverridden && (
            <div style={{ fontSize: 11, color: '#c88a1a', marginTop: 4 }}>
              ⚑ 已被人工覆盖（humanOverridden=true）｜AI 原建议快照：{r.aiSuggestedRepoJson || '—'}
            </div>
          )}
        </div>
      ),
    },
    {
      title: '操作',
      width: compact ? '16%' : 180,
      render: (_: any, r: any) =>
        readOnly ? (
          <span style={{ fontSize: 12, color: '#8a9bb0' }}>只读</span>
        ) : compact ? (
          <Space size={4}>
            <Tooltip title="覆盖 AI 建议">
              <Button
                type="link" size="small" icon={<SwapOutlined />}
                disabled={!canRun}
                aria-label="覆盖 AI 建议"
                onClick={() => {
                  setOverrideLink(r);
                  setOverrideRepoId(r.repoId);
                }}
              />
            </Tooltip>
            <Tooltip title="移除关联">
              <Button
                type="link" size="small" danger icon={<DeleteOutlined />}
                disabled={!canRun}
                aria-label="移除关联"
                onClick={() => doRemove(r)}
              />
            </Tooltip>
          </Space>
        ) : (
          <Space size={0}>
            <Button
              type="link" size="small" icon={<SwapOutlined />}
              disabled={!canRun}
              onClick={() => {
                setOverrideLink(r);
                setOverrideRepoId(r.repoId);
              }}
            >
              覆盖
            </Button>
            <Button
              type="link" size="small" danger icon={<DeleteOutlined />}
              disabled={!canRun}
              onClick={() => doRemove(r)}
            >
              移除
            </Button>
          </Space>
        ),
    },
  ];

  return (
    <Card size="small" className="repo-link-panel">
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12, flexWrap: 'wrap', gap: 8 }}>
        <Space size={6} wrap>
          <Tag color="blue">AI 推测</Tag>
          <Tag color="gold">人工指定</Tag>
          <span style={{ fontSize: 12, color: '#8a9bb0' }}>需求级粗定（ReqRepoLink）· 一需求可涉多仓库</span>
        </Space>
        {!readOnly && (
          <Space size={8} wrap>
            <Button size="small" icon={<ReloadOutlined />} loading={inferring} disabled={!canRun} onClick={infer}>
              AI 重新推测
            </Button>
            <Button size="small" type="primary" icon={<PlusOutlined />} disabled={!canRun} onClick={() => setAddOpen(true)}>
              手工添加仓库
            </Button>
            {canAudit && <Button size="small" onClick={openAudit}>AI 建议 vs 人工修正留痕</Button>}
          </Space>
        )}
      </div>

      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message={
          <span>
            <b>关联粒度（PRD §4H.1）：</b>需求级<b>粗定</b>（本需求涉及哪些仓库）→ 故事级<b>精调</b>（精确到模块
            <code> modulePath</code>）。AI 推测必须<b>可解释</b>（推测理由 + 置信度）；人工可指定/覆盖并保留
            <code> aiSuggestedRepoJson</code> 留痕。
          </span>
        }
      />

      {links.length === 0 ? (
        <Empty style={{ padding: '20px 0' }} description="暂无涉及仓库。请点击「AI 重新推测」或「手工添加仓库」。" />
      ) : (
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          columns={columns}
          dataSource={links}
          tableLayout={compact ? 'fixed' : undefined}
          scroll={compact ? undefined : { x: 'max-content' }}
        />
      )}

      {/* 手工添加 */}
      <Modal
        title={`手工添加仓库 · 需求 ${requirementId}`}
        open={addOpen}
        onCancel={() => setAddOpen(false)}
        onOk={doAdd}
        destroyOnClose
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={<>人工指定需求级关联（<code>source=MANUAL</code>）；如需精确到模块，请在故事清单做故事级精调。</>}
        />
        <Form layout="vertical">
          <Form.Item label="选择仓库" required>
            <RepoSelect value={addRepoId} onChange={(v) => setAddRepoId(v)} style={{ width: '100%' }} repoProviders={repoProviders} />
          </Form.Item>
          <Form.Item label="用途说明 reason">
            <Input.TextArea
              rows={2}
              value={addReason}
              onChange={(e) => setAddReason(e.target.value)}
              placeholder="如：人工指定，账户流水落订单库"
            />
          </Form.Item>
        </Form>
      </Modal>

      {/* 人工覆盖 */}
      <Modal
        title="人工覆盖 AI 建议 · 保留留痕"
        open={!!overrideLink}
        onCancel={() => setOverrideLink(null)}
        onOk={doOverride}
        destroyOnClose
      >
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <span>
              <b>覆盖留痕：</b>人工覆盖 AI 建议时，系统保留 <code>aiSuggestedRepoJson</code> 原建议快照，并标记
              <code> humanOverridden=true</code>（PRD §4H.3 / §4H.4）。
            </span>
          }
        />
        <Form layout="vertical">
          <Form.Item label="原关联">
            <Input disabled value={`${overrideLink?.repoName || ''}（来源 ${overrideLink?.source || ''}）`} />
          </Form.Item>
          <Form.Item label="覆盖为" required>
            <RepoSelect value={overrideRepoId} onChange={(v) => setOverrideRepoId(v)} style={{ width: '100%' }} repoProviders={repoProviders} />
          </Form.Item>
        </Form>
      </Modal>

      {/* 留痕审计 */}
      <Modal
        title="AI 建议 vs 人工修正留痕（优化燃料）"
        open={auditOpen}
        onCancel={() => setAuditOpen(false)}
        footer={null}
        width={760}
      >
        <Table
          rowKey="linkId"
          size="small"
          pagination={false}
          dataSource={auditRows}
          scroll={{ x: 'max-content' }}
          columns={[
            { title: '仓库', dataIndex: 'repoName', width: 200, ellipsis: { showTitle: true } },
            { title: '来源', dataIndex: 'source', width: 90, render: (s: string) => <LinkSourceTag source={s} /> },
            { title: '置信度', dataIndex: 'confidence', width: 90, render: (c: number) => <ConfidenceTag confidence={c} /> },
            { title: '是否人工覆盖', dataIndex: 'humanOverridden', width: 110, render: (v: boolean) => (v ? <Tag color="gold">是</Tag> : <Tag>否</Tag>) },
            { title: 'AI 原建议快照', dataIndex: 'aiSuggestedRepoJson', width: 360, ellipsis: { showTitle: true } },
          ]}
        />
      </Modal>
    </Card>
  );
}
