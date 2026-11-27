import React from 'react';

/**
 * 纯 CSS 横向比率条（一次通过率 / 四档状态构成）。
 *
 * <p><b>为什么不用图表库</b>：一条能用的横条只需要"宽度 = 比率"，引入 ECharts/Recharts
 * 会让打包体积涨几十 KB，收益是负的（设计 §9.4 #3 已把趋势图整项裁掉）。
 * 这里也不画趋势线——见设计 §5.4 的三条理由（缺坐标轴、缺空数据形态、单点退化）。</p>
 *
 * @param props 见下
 */
export interface BarRowProps {
  /** 左侧标签（阶段名 / 状态名） */
  label: string;
  /** 右侧文本（已由 formatValue 决策，如 `75.0% (n=4)`） */
  text: string;
  /** 0..1 的比率；null = 无数据 → 不画条，只显示 text */
  ratio: number | null;
  /** 色调 */
  tone?: 'primary' | 'success' | 'warning' | 'danger' | 'muted';
  /** 悬停说明（可选） */
  title?: string;
}

/**
 * 一条比率条。
 *
 * @param props 见 {@link BarRowProps}
 * @returns 条
 */
export default function BarRow({ label, text, ratio, tone = 'primary', title }: BarRowProps) {
  const pct = ratio === null ? 0 : Math.max(0, Math.min(1, ratio)) * 100;
  return (
    <div className="insights-bar-row" title={title}>
      <div className="insights-bar-label">{label}</div>
      <div className="insights-bar-track" aria-hidden={ratio === null}>
        {ratio === null ? null : (
          <div className={`insights-bar-fill tone-${tone}`} style={{ width: `${pct}%` }} />
        )}
      </div>
      <div className="insights-bar-text">{text}</div>
    </div>
  );
}
