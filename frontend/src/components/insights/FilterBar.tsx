import React from 'react';
import { Button, Segmented, Select, Space, Tooltip } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import type { InsightsFilterVO, InsightsSummaryParams } from '../../api/insights';

/**
 * 筛选栏：窗口切换 + 4 个筛选 + 刷新。
 *
 * <p><b>筛选的作用范围不同，必须置灰</b>（PRD §4.4）：
 * 计划 → 一/二/三区；8 阶段 → 只影响二区；Skill 阶段 / 模型 / 模式 → 只影响三区。
 * 不置灰的话，用户切了"模型"发现一区数字没变，会以为筛选坏了。</p>
 *
 * @param props 见下
 */
export interface FilterBarProps {
  /** 服务端下发的可选项（plans/models 来自本次窗口内实际出现的值） */
  filters: InsightsFilterVO | null;
  /** 当前选中 */
  value: InsightsSummaryParams;
  /** 变更回调（只回传变化的字段，页面负责 merge） */
  onChange: (next: InsightsSummaryParams) => void;
  /** 手动刷新（本页不自动刷新） */
  onRefresh: () => void;
  /** 请求中（刷新按钮转圈并禁用） */
  loading: boolean;
}

/**
 * 筛选栏。
 *
 * @param props 见 {@link FilterBarProps}
 * @returns 工具栏
 */
export default function FilterBar({ filters, value, onChange, onRefresh, loading }: FilterBarProps) {
  const windowDays = value.windowDays ?? 30;

  return (
    <div className="insights-filter-bar">
      <Space wrap size={8}>
        <Segmented
          value={windowDays}
          onChange={(v) => onChange({ ...value, windowDays: Number(v) })}
          options={[
            { label: '近 7 天', value: 7 },
            { label: '近 30 天', value: 30 },
            { label: '近 90 天', value: 90 },
          ]}
        />

        <Tooltip title="只影响一区 / 二区 / 三区；留空 = 全部计划">
          <Select
            allowClear
            placeholder="全部计划"
            style={{ width: 180 }}
            value={value.planId}
            onChange={(v) => onChange({ ...value, planId: v })}
            options={(filters?.plans ?? []).map((p) => ({
              value: p.id,
              label: `${p.code} ${p.name}`,
            }))}
          />
        </Tooltip>

        <Tooltip title="只影响二区（8 阶段 · 需求级）">
          <Select
            allowClear
            placeholder="全部阶段（只影响二区）"
            style={{ width: 200 }}
            value={value.stage}
            onChange={(v) => onChange({ ...value, stage: v })}
            options={(filters?.stages ?? []).map((s) => ({ value: s.name, label: s.label }))}
          />
        </Tooltip>

        <Tooltip title="只影响三区（11 Skill 阶段 · 调用级）">
          <Select
            allowClear
            placeholder="全部 Skill 阶段（只影响三区）"
            style={{ width: 220 }}
            value={value.skillStage}
            onChange={(v) => onChange({ ...value, skillStage: v })}
            options={(filters?.skillStages ?? []).map((s) => ({ value: s.name, label: s.label }))}
          />
        </Tooltip>

        <Tooltip title="只影响三区；精确匹配 model_name">
          <Select
            allowClear
            placeholder="全部模型（只影响三区）"
            style={{ width: 180 }}
            value={value.model}
            onChange={(v) => onChange({ ...value, model: v })}
            options={(filters?.models ?? []).map((m) => ({ value: m, label: m }))}
          />
        </Tooltip>

        <Tooltip title="只影响三区；UNKNOWN 表示库里未记录 ai_mode">
          <Select
            allowClear
            placeholder="全部模式（只影响三区）"
            style={{ width: 170 }}
            value={value.aiMode}
            onChange={(v) => onChange({ ...value, aiMode: v })}
            options={(filters?.aiModes ?? ['REAL', 'MOCK', 'UNKNOWN']).map((m) => ({
              value: m,
              label: m,
            }))}
          />
        </Tooltip>

        <Button icon={<ReloadOutlined />} loading={loading} onClick={onRefresh}>
          刷新
        </Button>
      </Space>
    </div>
  );
}
