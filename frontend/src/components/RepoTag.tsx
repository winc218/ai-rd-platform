import React from 'react';
import { Tag } from 'antd';

/** 仓库/索引/档案状态标签（严格对齐原型 V3.0 展示口径）。 */

const REPO_STATUS_COLOR: Record<string, string> = {
  ACTIVE: 'green',
  DISABLED: 'default',
  INDEXING: 'processing',
  INDEX_FAILED: 'red',
};

/** 仓库状态标签（RepoStatus）。 */
export function RepoStatusTag({ status, label }: { status?: string; label?: string }) {
  const text = label || { ACTIVE: '启用', DISABLED: '停用', INDEXING: '索引中', INDEX_FAILED: '索引失败' }[status || ''] || status || '-';
  return <Tag color={REPO_STATUS_COLOR[status || ''] || 'default'}>{text}</Tag>;
}

const REPO_TYPE_COLOR: Record<string, string> = {
  BACKEND: 'blue',
  FRONTEND: 'purple',
  BATCH: 'gold',
  OTHER: 'default',
};

/** 仓库类型标签（RepoType）。 */
export function RepoTypeTag({ type, label }: { type?: string; label?: string }) {
  const text = label || { BACKEND: '后端 BACKEND', FRONTEND: '前端 FRONTEND', BATCH: '批量 BATCH', OTHER: '其他 OTHER' }[type || ''] || type || '-';
  return <Tag color={REPO_TYPE_COLOR[type || ''] || 'default'}>{text}</Tag>;
}

const INDEX_STATUS_COLOR: Record<string, string> = {
  NOT_INDEXED: 'default',
  INDEXING: 'processing',
  INDEXED: 'green',
  SUCCESS: 'green',
  FAILED: 'red',
  INDEX_FAILED: 'red',
  STALE: 'orange',
};

/** 索引状态标签（IndexStatus）。 */
export function IndexStatusTag({ status, label }: { status?: string; label?: string }) {
  const text = label || status || '未索引';
  return <Tag color={INDEX_STATUS_COLOR[status || ''] || 'default'}>{text}</Tag>;
}

/** 检索模式标签（EmbeddingMode：VECTOR / KEYWORD）。 */
export function EmbeddingModeTag({ mode, label }: { mode?: string; label?: string }) {
  const vector = mode === 'VECTOR';
  return <Tag color={vector ? 'geekblue' : 'default'}>{label || (vector ? '向量检索 VECTOR' : '关键词降级 KEYWORD')}</Tag>;
}

/** 档案状态标签（DraftStatus / humanConfirmed）。 */
export function ProfileStatusTag({ status }: { status: string }) {
  if (status === 'CONFIRMED') return <Tag color="green">✓ 已确认</Tag>;
  if (status === 'DRAFT') return <Tag color="gold">AI 草拟待确认</Tag>;
  return <Tag color="default">未建立档案</Tag>;
}

/** 牵头人 Git 身份校验标签。 */
export function GitVerifiedTag({ ok }: { ok?: boolean }) {
  return ok ? <Tag color="green">✓ Git 身份已维护</Tag> : <Tag color="red">✗ 未维护 Git 身份（阻断代码生成）</Tag>;
}
