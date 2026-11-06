import React, { useEffect, useState } from 'react';
import { Card, Empty, Space, Table, Tag } from 'antd';
import { identityApi } from '../../api/identity';

/**
 * commit message 元数据（Trailer）预览（对齐 08 增量 PRD §4L.2、07 增量架构 §17 / §21.3 接口 53）。
 *
 * <p>固定 <b>8 字段 Trailer</b>：Generated-By / Skill-Name / Skill-Version / Requirement / Stage /
 * Model / Reviewed-by / Co-authored-by。「AI 生成」信息由 Trailer 承载，<b>不污染 committer 字段</b>。</p>
 */
export default function CommitMetaPreview({ taskId, style }: { taskId: number; style?: React.CSSProperties }) {
  const [meta, setMeta] = useState<any>(null);

  useEffect(() => {
    if (!taskId) return;
    identityApi
      .commitMetaPreview(taskId)
      .then((resp) => setMeta(resp.data.data))
      .catch(() => setMeta(null));
  }, [taskId]);

  if (!meta) {
    return (
      <Card size="small" style={style} title="commit 元数据预览（commit message Trailer 模板 · 8 字段）">
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无元数据预览（需先创建代码生成任务）" />
      </Card>
    );
  }

  const trailers: string[] = meta.trailers || [];
  const rows = trailers.map((line) => {
    const idx = line.indexOf(':');
    return { key: idx >= 0 ? line.slice(0, idx).trim() : line, value: idx >= 0 ? line.slice(idx + 1).trim() : '' };
  });
  const OPTIONAL = new Set(['Reviewed-by']);
  const generatedBy = rows.find((r) => r.key === 'Generated-By')?.value || '';

  return (
    <Card
      size="small"
      style={{ ...style, marginTop: 12 }}
      title={
        <Space wrap>
          <span>commit 元数据预览（commit message Trailer 模板 · 8 字段）</span>
          <Tag>{meta.requirementCode}</Tag>
          {meta.mode === 'LOCAL' ? <Tag color="orange">模式B LOCAL</Tag> : <Tag color="blue">模式A PLATFORM</Tag>}
        </Space>
      }
    >
      <div className="alert-purple-note">
        <b>决策B（PRD §4L.2）：</b>「AI 生成」信息<b>不放 committer</b>，改由{' '}
        <b>commit message 元数据（Git Trailer 尾注）</b>承载，<b>不污染提交人字段</b>；
        <b>写入时机：</b>模式A 由平台在 <code>commitFiles</code> 时注入；模式B 由平台在<b>回查后统一回填</b>。
      </div>

      <div className="trailer-box">
        <pre>{meta.messagePreview || trails(rows)}</pre>
      </div>

      <Table
        rowKey="key"
        size="small"
        pagination={false}
        dataSource={rows}
        scroll={{ x: 'max-content' }}
        columns={[
          { title: '字段（Trailer）', dataIndex: 'key', width: 180, render: (v: string) => <code>{v}</code> },
          { title: '必填', width: 100, render: (_: any, r: any) => (OPTIONAL.has(r.key) ? <Tag color="gold">认领后</Tag> : <Tag color="green">✅</Tag>) },
          { title: '取值', dataIndex: 'value', width: 420, ellipsis: { showTitle: true }, render: (v: string, r: any) => <span style={{ fontSize: 12 }}><code>{v || '—'}</code>{r.key === 'Generated-By' && <span style={{ color: '#8a9bb0', marginLeft: 8 }}>{generatedBy.includes('LOCAL') ? '（模式B 本地 Agent）' : '（模式A 平台）'}</span>}</span> },
        ]}
      />
    </Card>
  );
}

/** 无 messagePreview 时的回退渲染（纯 Trailer 列表）。 */
function trails(rows: { key: string; value: string }[]): string {
  return rows.map((r) => `${r.key}: ${r.value}`).join('\n');
}
