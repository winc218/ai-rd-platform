import React from 'react';
import { Button, Popover, Skeleton, Tag } from 'antd';
import { InfoCircleOutlined } from '@ant-design/icons';
import type { MetricMetaVO } from '../../api/insights';
import { formatDelta } from './formatValue';

/**
 * 数字卡（四态：loading / error / empty / ok）。
 *
 * <p><b>四种状态必须由本组件统一处理，不能各页各写</b>：本页最要命的失效形态是
 * "数字看着对但语义错"——空态被渲染成 0、loading 时闪一次 0、error 时留一个旧数字。
 * 所以这里只有一条渲染路径：`value === null` 只出 `emptyText`，<b>永远不 fallback 到 0</b>。</p>
 *
 * <p><b>ⓘ 由 {@code meta.precision} 驱动</b>（AC1 的验收点，设计 §9.2 R9）：
 * 只要服务端给了 meta 就渲染 ⓘ，不依赖调用方"记得传"。
 * `precision === '偏差'` 时用橙色标签提醒——有数字时没人会去点 tooltip。</p>
 *
 * @param props 见下方各字段
 */
export interface MetricCardProps {
  /** 卡标题（固定文案，别在页面里改写） */
  title: string;
  /** 主值：已由 formatValue 决策好的字符串；null 表示空态 */
  value: string | null;
  /** 空态文案（value 为 null 时唯一渲染的文本） */
  emptyText: string;
  /** 服务端给的环比短句 */
  deltaText?: string | null;
  /** 是否快照指标（在办存量/阻断数/Top5）：无环比，显示「快照」 */
  isSnapshot?: boolean;
  /** 值后缀（如「天」）；空态时不渲染 */
  suffix?: string;
  /** 口径元数据 */
  meta?: MetricMetaVO;
  /** 首次请求中 */
  loading?: boolean;
  /** 请求失败信息（非 401/403/404） */
  error?: string | null;
  /** 重试回调 */
  onRetry?: () => void;
  /** 附加说明（如样本数 n=3） */
  hint?: string | null;
}

/**
 * 数字卡。
 *
 * @param props 见 {@link MetricCardProps}
 * @returns 卡片
 */
export default function MetricCard({
  title,
  value,
  emptyText,
  deltaText,
  isSnapshot = false,
  suffix,
  meta,
  loading = false,
  error = null,
  onRetry,
  hint = null,
}: MetricCardProps) {
  if (loading) {
    return (
      <div className="insights-card" data-state="loading">
        <div className="insights-card-title">{title}</div>
        <Skeleton active paragraph={{ rows: 1 }} title={false} />
      </div>
    );
  }

  if (error) {
    return (
      <div className="insights-card" data-state="error">
        <div className="insights-card-title">{title}</div>
        <div className="insights-card-empty">加载失败</div>
        {onRetry ? (
          <Button size="small" type="link" onClick={onRetry}>
            重试
          </Button>
        ) : null}
      </div>
    );
  }

  // 空态只有一个来源：调用方用 formatValue.formatCardValue 决策后传 null 进来。
  // 组件自己**不做 fallback**（不把 null 变成 0），这是本页最容易犯的错。
  const empty = value === null;
  const delta = formatDelta(deltaText, isSnapshot);

  return (
    <div className="insights-card" data-state={empty ? 'empty' : 'ok'}>
      <div className="insights-card-title">
        {title}
        {meta ? (
          <Popover
            trigger="click"
            placement="top"
            content={
              <div className="insights-meta">
                <div>
                  <b>口径</b>：{meta.definition}
                </div>
                <div>
                  <b>数据源</b>：{meta.sourceTable}.{meta.sourceColumns}
                </div>
                {meta.biasNote ? (
                  <div>
                    <b>偏差（{meta.biasDirection ?? '—'}）</b>：{meta.biasNote}
                  </div>
                ) : null}
              </div>
            }
          >
            <InfoCircleOutlined className="insights-meta-icon" aria-label="查看口径与数据源" />
          </Popover>
        ) : null}
        {meta && meta.precision === '偏差' ? <Tag color="orange">偏差</Tag> : null}
      </div>

      {empty ? (
        <div className="insights-card-empty">{emptyText}</div>
      ) : (
        <>
          <div className="insights-card-value">
            {value}
            {suffix ? <span className="insights-card-suffix">{suffix}</span> : null}
          </div>
          {hint ? <div className="insights-card-hint">{hint}</div> : null}
          {delta ? <div className="insights-card-delta">{delta}</div> : null}
        </>
      )}
    </div>
  );
}
