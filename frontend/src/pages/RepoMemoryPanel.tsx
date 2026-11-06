import React, { useCallback, useEffect, useState } from 'react';
import { Button, Card, Descriptions, Space, Table, Tag, message } from 'antd';
import { CloudSyncOutlined, ReloadOutlined, SyncOutlined } from '@ant-design/icons';
import { repoIndexApi } from '../api/repo';
import { EmbeddingModeTag, IndexStatusTag } from '../components/RepoTag';
import { usePermission } from '../stores/auth';

/**
 * 仓库记忆面板（PRD §9.3 / 07 §9.3 接口 17~20）。
 *
 * 记忆索引状态、全量/增量触发、变更记录分页。默认分支由调用方传入用于全量索引。
 */
export default function RepoMemoryPanel({ repoId, defaultBranch }: { repoId: number; defaultBranch?: string }) {
  const [status, setStatus] = useState<any>(null);
  const [changes, setChanges] = useState<any[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(10);
  const [busy, setBusy] = useState(false);
  const canManage = usePermission('repo:manage');

  const loadStatus = useCallback(async () => {
    try {
      const resp = await repoIndexApi.status(repoId);
      setStatus(resp.data.data || null);
    } catch {
      setStatus(null);
    }
  }, [repoId]);

  const loadChanges = useCallback(async () => {
    const resp = await repoIndexApi.changes(repoId, page, size);
    const d = resp.data.data || {};
    setChanges(d.records || []);
    setTotal(d.total || 0);
  }, [repoId, page, size]);

  useEffect(() => {
    loadStatus();
  }, [loadStatus]);

  useEffect(() => {
    loadChanges().catch(() => undefined);
  }, [loadChanges]);

  const fullIndex = async () => {
    setBusy(true);
    try {
      await repoIndexApi.full(repoId, defaultBranch);
      message.success('已触发全量索引（克隆仓库 → 解析模块/包/类 → 生成仓库地图）');
      await loadStatus();
    } finally {
      setBusy(false);
    }
  };

  const incremental = async () => {
    setBusy(true);
    try {
      await repoIndexApi.incremental(repoId, {});
      message.success('已手动触发增量更新（只处理变化文件，不重扫全量）');
      await Promise.all([loadStatus(), loadChanges()]);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div>
      <Card
        size="small"
        title="仓库记忆（三层）· 索引状态"
        extra={
          <Space>
            <Button size="small" icon={<ReloadOutlined />} onClick={() => loadStatus()}>刷新状态</Button>
            <Button size="small" type="primary" icon={<CloudSyncOutlined />} loading={busy} disabled={!canManage} onClick={fullIndex}>
              触发全量索引
            </Button>
            <Button size="small" icon={<SyncOutlined />} loading={busy} disabled={!canManage} onClick={incremental}>
              增量更新
            </Button>
          </Space>
        }
      >
        {status ? (
          <Descriptions size="small" column={3} bordered>
            <Descriptions.Item label="索引状态">
              <IndexStatusTag status={status.status} label={status.statusLabel} />
            </Descriptions.Item>
            <Descriptions.Item label="索引层级">
              <Tag>{status.level || 'MODULE'}（模块/包级 + 关键类摘要）</Tag>
            </Descriptions.Item>
            <Descriptions.Item label="分支">{status.branch || '—'}</Descriptions.Item>
            <Descriptions.Item label="检索模式">
              <EmbeddingModeTag mode={status.embeddingMode} label={status.embeddingModeLabel} />
              {status.embeddingModel ? `（${status.embeddingModel}）` : '（无 embedding → 关键词匹配 + 文件路径命中）'}
            </Descriptions.Item>
            <Descriptions.Item label="文件数">{status.fileCount ?? 0}</Descriptions.Item>
            <Descriptions.Item label="模块数">{status.moduleCount ?? 0}</Descriptions.Item>
            <Descriptions.Item label="向量数">{status.vectorCount ?? 0}</Descriptions.Item>
            <Descriptions.Item label="HEAD commit">
              <code style={{ fontSize: 11 }}>{status.commitSha || '—'}</code>
            </Descriptions.Item>
            <Descriptions.Item label="最近全量">
              {status.lastFullIndexAt ? String(status.lastFullIndexAt).slice(0, 19).replace('T', ' ') : '—'}
            </Descriptions.Item>
            <Descriptions.Item label="最近增量">
              {status.lastIncrementalAt ? String(status.lastIncrementalAt).slice(0, 19).replace('T', ' ') : '—'}
            </Descriptions.Item>
          </Descriptions>
        ) : (
          <div style={{ color: '#8a9bb0', padding: '12px 0' }}>
            尚未索引（未建立仓库记忆）。请点击「触发全量索引」建立仓库地图。
          </div>
        )}
      </Card>

      <Card size="small" title="增量变更记录（只追加不可改）" style={{ marginTop: 12 }}>
        <Table
          rowKey="id"
          size="small"
          dataSource={changes}
          scroll={{ x: 'max-content' }}
          pagination={{
            current: page + 1,
            pageSize: size,
            total,
            size: 'small',
            showSizeChanger: false,
            onChange: (p, ps) => {
              setPage(p - 1);
              setSize(ps);
            },
          }}
          columns={[
            {
              title: '区间', width: 260,
              render: (_: any, r: any) => (
                <span style={{ fontSize: 11 }}>
                  <code>{r.fromCommit ? r.fromCommit.slice(0, 8) : '—'}</code> → <code>{r.toCommit ? r.toCommit.slice(0, 8) : '—'}</code>
                </span>
              ),
            },
            { title: '来源', dataIndex: 'sourceLabel', width: 100, render: (v: string, r: any) => <Tag>{v || r.source}</Tag> },
            { title: '新增', dataIndex: 'addedCount', width: 70 },
            { title: '修改', dataIndex: 'modifiedCount', width: 70 },
            { title: '删除', dataIndex: 'deletedCount', width: 70 },
            { title: '状态', dataIndex: 'statusLabel', width: 100, render: (v: string, r: any) => <Tag color={r.status === 'DONE' || r.status === 'SUCCESS' ? 'green' : 'blue'}>{v || r.status}</Tag> },
            {
              title: '时间', dataIndex: 'createdAt', width: 170,
              render: (v: string) => (v ? String(v).slice(0, 19).replace('T', ' ') : '—'),
            },
          ]}
        />
      </Card>
    </div>
  );
}
