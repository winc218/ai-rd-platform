import React from 'react';
import { Tag } from 'antd';
import { LockOutlined } from '@ant-design/icons';

/**
 * 关联来源标签（source=AI|MANUAL）：AI 推测（蓝）/ 人工指定（橙）。
 * 对齐原型 `.link-src.AI` / `.link-src.MANUAL`。
 */
export function LinkSourceTag({ source }: { source?: string }) {
  if (source === 'MANUAL') return <Tag color="gold">人工指定</Tag>;
  return <Tag color="blue">AI 推测</Tag>;
}

/** 置信度标签：≥0.5 蓝，<0.5 橙（低于阈值仅建议不落库）。 */
export function ConfidenceTag({ confidence, threshold = 0.5 }: { confidence?: number | null; threshold?: number }) {
  if (confidence === null || confidence === undefined) return null;
  const low = confidence < threshold;
  return (
    <Tag color={low ? 'orange' : 'blue'} style={{ fontSize: 11 }}>
      置信度 {Number(confidence).toFixed(2)}
    </Tag>
  );
}

/** 低于阈值提示（仅建议、不落库）。 */
export function LowConfHint({ confidence, threshold = 0.5 }: { confidence?: number | null; threshold?: number }) {
  if (confidence === null || confidence === undefined || confidence >= threshold) return null;
  return <span style={{ fontSize: 11, color: '#c88a1a' }}>低于阈值 {threshold} · 仅建议不落库</span>;
}

/** 牵头人解析来源标签（LeaderSource：STORY / REPO / REQ / NONE）。 */
export function LeaderSourceTag({ source, manualOverride }: { source?: string; manualOverride?: boolean }) {
  const map: Record<string, { label: string; color: string }> = {
    STORY: { label: '故事级 STORY', color: 'purple' },
    REPO: { label: '仓库级 REPO', color: 'geekblue' },
    REQ: { label: '需求级 REQ', color: 'cyan' },
  };
  if (!source || source === 'NONE') {
    return <Tag color="red">未指定牵头人</Tag>;
  }
  const meta = map[source] || { label: source, color: 'default' };
  return (
    <Tag color={meta.color}>
      {meta.label}
      {manualOverride && <span style={{ marginLeft: 4 }}>⚑人工指定</span>}
    </Tag>
  );
}

/** 只读态提示条（交付契约已确认）。 */
export function ReadonlyHint({ children }: { children: React.ReactNode }) {
  return (
    <div className="deliv-readonly">
      <LockOutlined />
      <div style={{ marginLeft: 8 }}>{children}</div>
    </div>
  );
}

/** 区块小标题（① / ② / ③），对齐原型 `.sec-no`。 */
export function SectionHead({ no, title, sub }: { no: string; title: string; sub?: string }) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 8, margin: '18px 0 8px' }}>
      <span className="sec-no">{no}</span>
      <b style={{ fontSize: 14.5 }}>{title}</b>
      {sub && <span style={{ fontSize: 12, color: '#8a9bb0' }}>{sub}</span>}
    </div>
  );
}
