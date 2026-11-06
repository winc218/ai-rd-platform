import React, { useEffect, useMemo, useState } from 'react';
import { Alert, Empty, List, Modal, Space, Spin, Statistic, Tag, Typography } from 'antd';
import { requirementApi } from '../../api';
import type { FeatureVersionVO, VersionedArtifactFields } from '../../api/reject';
import { formatTime } from '../../api/reject';

/** 特性/故事视图上会用到的字段（旧接口无版本字段时全部为 undefined）。 */
interface ArtifactVO extends VersionedArtifactFields {
  id: number;
  code?: string | null;
  title?: string | null;
  name?: string | null;
  description?: string | null;
  featureId?: number | null;
  storyPoint?: number | null;
  clarifyStatus?: string | null;
}

/**
 * 标题归一化：小写 + 去空白/全角空格 + 去标点，保留文字与数字。
 *
 * <p>与后端 `carryKey(title)`（§2.5）同口径；后端 `carry_key` 存在时优先用它，
 * 保证前端对齐结果与服务端迁移锚点一致。</p>
 */
export function normalizeCarryKey(text?: string | null): string {
  if (!text) return '';
  return String(text)
    .toLowerCase()
    .replace(/[\s\u3000]+/g, '')
    .replace(/[^\p{L}\p{N}]+/gu, '');
}

function keyOf(item: ArtifactVO): string {
  return item.carryKey || normalizeCarryKey(item.title || item.name);
}

function labelOf(item: ArtifactVO, withCode: boolean): string {
  const name = item.title || item.name || `#${item.id}`;
  return withCode && item.code ? `${item.code} ${name}` : name;
}

export interface FeatureVersionCompareModalProps {
  open: boolean;
  requirementId: number;
  /** 旧版本（对比基准）。 */
  fromVersion: number;
  /** 新版本。 */
  toVersion: number;
  /** 版本清单（取 revisionNote / 计数展示，缺失时降级）。 */
  versions: FeatureVersionVO[];
  onClose: () => void;
}

/**
 * ④ 版本对比弹窗（T04 验收标准 ⑤）。
 *
 * <p>**列表级差异**（设计 §3.5 明确不做字符级 diff、不做 AC 级 diff）：
 * 按 `carryKey/title` 对齐两版故事，输出「新增 / 删除 / 字段变更」三组清单。
 * 两版各拉一次 `features` + `user-stories`，客户端对齐，无需后端 diff 接口。</p>
 */
export default function FeatureVersionCompareModal({
  open, requirementId, fromVersion, toVersion, versions, onClose,
}: FeatureVersionCompareModalProps) {
  const [loading, setLoading] = useState(false);
  const [errorText, setErrorText] = useState<string | null>(null);
  const [fromStories, setFromStories] = useState<ArtifactVO[]>([]);
  const [toStories, setToStories] = useState<ArtifactVO[]>([]);
  const [fromFeatures, setFromFeatures] = useState<ArtifactVO[]>([]);
  const [toFeatures, setToFeatures] = useState<ArtifactVO[]>([]);

  useEffect(() => {
    if (!open) return undefined;
    let cancelled = false;
    setLoading(true);
    setErrorText(null);
    Promise.all([
      requirementApi.features(requirementId, fromVersion),
      requirementApi.features(requirementId, toVersion),
      requirementApi.userStories(requirementId, undefined, fromVersion),
      requirementApi.userStories(requirementId, undefined, toVersion),
    ])
      .then(([f1, f2, s1, s2]) => {
        if (cancelled) return;
        setFromFeatures(f1.data?.data || []);
        setToFeatures(f2.data?.data || []);
        setFromStories(s1.data?.data || []);
        setToStories(s2.data?.data || []);
      })
      .catch((err: any) => {
        if (cancelled) return;
        setErrorText(
          err?.response?.data?.message
          || `版本对比数据加载失败（HTTP ${err?.response?.status ?? '网络错误'}）：后端可能尚未支持 version 参数。`,
        );
        setFromFeatures([]);
        setToFeatures([]);
        setFromStories([]);
        setToStories([]);
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [open, requirementId, fromVersion, toVersion]);

  const diff = useMemo(() => {
    const fromMap = new Map<string, ArtifactVO>();
    fromStories.forEach((s) => {
      const key = keyOf(s);
      if (key) fromMap.set(key, s);
    });
    const toMap = new Map<string, ArtifactVO>();
    toStories.forEach((s) => {
      const key = keyOf(s);
      if (key) toMap.set(key, s);
    });
    const added: ArtifactVO[] = [];
    const removed: ArtifactVO[] = [];
    const changed: Array<{ before: ArtifactVO; after: ArtifactVO; fields: string[] }> = [];
    toMap.forEach((story, key) => {
      const before = fromMap.get(key);
      if (!before) {
        added.push(story);
        return;
      }
      const fields: string[] = [];
      if ((before.title || '') !== (story.title || '')) fields.push('故事名称');
      if ((before.storyPoint ?? null) !== (story.storyPoint ?? null)) {
        fields.push(`故事点（${before.storyPoint ?? '-'} → ${story.storyPoint ?? '-'}）`);
      }
      if ((before.featureId ?? null) !== (story.featureId ?? null)) fields.push('所属特性');
      if ((before.description || '') !== (story.description || '')) fields.push('故事描述');
      if (fields.length > 0) changed.push({ before, after: story, fields });
    });
    fromMap.forEach((story, key) => {
      if (!toMap.has(key)) removed.push(story);
    });
    return { added, removed, changed };
  }, [fromStories, toStories]);

  const fromMeta = versions.find((v) => v.version === fromVersion);
  const toMeta = versions.find((v) => v.version === toVersion);
  const identical = !loading && !errorText
    && diff.added.length === 0 && diff.removed.length === 0 && diff.changed.length === 0;

  const featureNameOf = (featureId?: number | null): string => {
    if (!featureId) return '—';
    const hit = toFeatures.find((f) => f.id === featureId) || fromFeatures.find((f) => f.id === featureId);
    return hit?.name || `#${featureId}`;
  };

  return (
    <Modal
      title={`特性/故事版本对比：v${fromVersion} ↔ v${toVersion}`}
      open={open}
      onCancel={onClose}
      footer={null}
      width={760}
      destroyOnClose
    >
      {loading ? (
        <div style={{ padding: 32, textAlign: 'center' }}><Spin tip="加载两版数据…" /></div>
      ) : errorText ? (
        <Alert type="warning" showIcon message="版本对比暂不可用" description={errorText} />
      ) : (
        <>
          <Space size={24} style={{ marginBottom: 12 }} wrap>
            <Statistic title={`v${fromVersion} 特性数`} value={fromMeta?.featureCount ?? fromFeatures.length} />
            <Statistic title={`v${toVersion} 特性数`} value={toMeta?.featureCount ?? toFeatures.length} />
            <Statistic title={`v${fromVersion} 故事数`} value={fromMeta?.storyCount ?? fromStories.length} />
            <Statistic title={`v${toVersion} 故事数`} value={toMeta?.storyCount ?? toStories.length} />
            <Statistic
              title="AC 澄清数变化"
              value={`${fromMeta?.acClarified ?? '-'} → ${toMeta?.acClarified ?? '-'}`}
            />
          </Space>

          <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 10 }}>
            v{fromVersion}：{fromMeta?.revisionNote || '（无生成说明）'}
            {fromMeta?.supersededAt ? ` · 被取代于 ${formatTime(fromMeta.supersededAt)}` : ''}
            <br />
            v{toVersion}：{toMeta?.revisionNote || '（无生成说明）'}
          </div>

          {identical && (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 12 }}
              message="两版故事清单一致（新增 0 / 删除 0 / 字段变更 0）"
              description="当前为演示生成器，内容差异需接入真实 AI 后体现；本次可见差异为版本号、操作记录与生成说明。"
            />
          )}

          <div style={{ maxHeight: 380, overflow: 'auto' }}>
            <Typography.Text strong>新增故事（v{toVersion} 独有，{diff.added.length} 条）</Typography.Text>
            {diff.added.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="无" />
            ) : (
              <List
                size="small"
                dataSource={diff.added}
                renderItem={(s) => (
                  <List.Item>
                    <Space size={8} wrap>
                      <Tag color="green">新增</Tag>
                      <span>{labelOf(s, true)}</span>
                      <span style={{ fontSize: 11, color: '#8a9bb0' }}>所属特性：{featureNameOf(s.featureId)}</span>
                    </Space>
                  </List.Item>
                )}
              />
            )}

            <Typography.Text strong>删除故事（v{fromVersion} 独有，{diff.removed.length} 条）</Typography.Text>
            {diff.removed.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="无" />
            ) : (
              <List
                size="small"
                dataSource={diff.removed}
                renderItem={(s) => (
                  <List.Item>
                    <Space size={8} wrap>
                      <Tag color="red">删除</Tag>
                      <span>{labelOf(s, true)}</span>
                      <span style={{ fontSize: 11, color: '#8a9bb0' }}>所属特性：{featureNameOf(s.featureId)}</span>
                    </Space>
                  </List.Item>
                )}
              />
            )}

            <Typography.Text strong>字段变更（{diff.changed.length} 条）</Typography.Text>
            {diff.changed.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="无" />
            ) : (
              <List
                size="small"
                dataSource={diff.changed}
                renderItem={(item) => (
                  <List.Item>
                    <Space size={8} wrap>
                      <Tag color="gold">变更</Tag>
                      <span>{labelOf(item.after, true)}</span>
                      <span style={{ fontSize: 11, color: '#8a9bb0' }}>{item.fields.join('、')}</span>
                    </Space>
                  </List.Item>
                )}
              />
            )}
          </div>

          <Alert
            type="info"
            showIcon
            style={{ marginTop: 12 }}
            message="对比口径说明"
            description="按故事标题（carryKey）对齐，只做列表级差异（新增/删除/字段变更），不做字符级 diff，也不比较 AC 条目内容。历史版本只读，回滚请使用版本切换器旁的「回滚到此版本」。"
          />
        </>
      )}
    </Modal>
  );
}
