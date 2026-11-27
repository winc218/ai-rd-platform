import React from 'react';
import { Popover, Table, Tag } from 'antd';
import { InfoCircleOutlined } from '@ant-design/icons';
import type { AiExecutionVO, MetricMetaVO } from '../../api/insights';
import {
  formatNumber,
  formatTokenMain,
  formatTokenSub,
  tokenCoverageWarn,
} from './formatValue';

/**
 * 三区：AI 执行（11 Skill 阶段 · 调用级）。
 *
 * <p><b>维度标签必须可见</b>（AC13）：二区按需求计、三区按调用计，两个分母不同名不可比。
 * 少这一行，读者会把"5 个需求里 4 个一次通过"和"4200 次调用里 4199 次成功"当成同类指标。</p>
 *
 * <p><b>token 卡的文案全部来自 formatValue</b>（AC6/AC7）：空态时不出现任何数字，
 * 正常态必须同句给出覆盖率。这两条有可执行断言
 * （`frontend/scripts/verify-insights-format.mjs`），不靠肉眼。</p>
 *
 * @param props 三区数据
 */
export default function AiSection({ aiExecution }: { aiExecution: AiExecutionVO }) {
  const { calls, statusBreakdown, latency, realToken, modelDistribution } = aiExecution;
  const total = calls.total;
  const tokenMain = formatTokenMain(realToken);
  const tokenSub = formatTokenSub(realToken);
  const tokenWarn = tokenCoverageWarn(realToken);

  return (
    <section className="insights-section">
      <h3 className="insights-section-title">
        三、AI 执行
        <span className="insights-dimension">{aiExecution.dimensionLabel}</span>
      </h3>

      <div className="insights-cards">
        <div className="insights-card">
          <div className="insights-card-title">
            调用次数
            <MetaIcon meta={calls.meta} />
          </div>
          {total === null ? (
            <div className="insights-card-empty">{calls.emptyText}</div>
          ) : (
            <>
              <div className="insights-card-value">{formatNumber(total)}</div>
              <div className="insights-card-hint">
                REAL {formatNumber(calls.byMode.REAL)} · MOCK {formatNumber(calls.byMode.MOCK)} · UNKNOWN{' '}
                {formatNumber(calls.byMode.UNKNOWN)}
              </div>
              {calls.deltaText ? <div className="insights-card-delta">{calls.deltaText}</div> : null}
            </>
          )}
        </div>

        <div className="insights-card">
          <div className="insights-card-title">
            失败率
            <MetaIcon meta={statusBreakdown.meta} />
          </div>
          {statusBreakdown.failureRate === null ? (
            <div className="insights-card-empty">{statusBreakdown.emptyText}</div>
          ) : (
            <>
              <div className="insights-card-value">
                {(statusBreakdown.failureRate * 100).toFixed(1)}%
              </div>
              <div className="insights-card-hint">
                成功 {statusBreakdown.success} · 降级 {statusBreakdown.degraded} · 需人工确认{' '}
                {statusBreakdown.validationFailed} · 失败 {statusBreakdown.failed} · 未知{' '}
                {statusBreakdown.unknown}
              </div>
              {statusBreakdown.deltaText ? (
                <div className="insights-card-delta">{statusBreakdown.deltaText}</div>
              ) : null}
            </>
          )}
        </div>

        <div className="insights-card">
          <div className="insights-card-title">
            平均延迟
            <MetaIcon meta={latency.meta} />
          </div>
          {latency.REAL.avgSeconds === null &&
          latency.MOCK.avgSeconds === null &&
          latency.UNKNOWN.avgSeconds === null ? (
            <div className="insights-card-empty">{latency.emptyText}</div>
          ) : (
            <div className="insights-card-hint">
              REAL {latency.REAL.avgSeconds === null ? '—' : `${latency.REAL.avgSeconds.toFixed(2)} 秒`}（
              {latency.REAL.samples} 次） · MOCK{' '}
              {latency.MOCK.avgSeconds === null ? '—' : `${latency.MOCK.avgSeconds.toFixed(3)} 秒`}（
              {latency.MOCK.samples} 次）
            </div>
          )}
        </div>

        <div className="insights-card" data-state={realToken.emptyState ? 'empty' : 'ok'}>
          <div className="insights-card-title">
            真实模型调用 token
            <MetaIcon meta={realToken.meta} />
          </div>
          {realToken.emptyState ? (
            <div className="insights-card-empty">{tokenMain}</div>
          ) : (
            <>
              <div className="insights-card-value insights-token-value">{tokenMain}</div>
              {tokenSub ? <div className="insights-card-hint">{tokenSub}</div> : null}
              {tokenWarn ? <div className="insights-card-delta">{tokenWarn}</div> : null}
            </>
          )}
        </div>
      </div>

      <Table
        size="small"
        rowKey={(r) => `${r.modelName ?? '未记录'}|${r.aiMode}`}
        pagination={false}
        locale={{ emptyText: '本期无调用' }}
        dataSource={modelDistribution}
        columns={[
          {
            title: '模型',
            dataIndex: 'modelName',
            render: (v: string | null) => (v === null ? <span className="insights-muted">未记录</span> : v),
          },
          { title: '模式', dataIndex: 'aiMode', render: (v: string) => <Tag>{v}</Tag> },
          { title: '调用', dataIndex: 'calls' },
          { title: '失败', dataIndex: 'failed' },
          {
            title: '失败率',
            dataIndex: 'failureRate',
            render: (v: number | null) => (v === null ? '—' : `${(v * 100).toFixed(1)}%`),
          },
          {
            title: '平均延迟',
            dataIndex: 'avgLatencySeconds',
            render: (v: number | null) => (v === null ? '—' : `${v.toFixed(2)} s`),
          },
          {
            title: 'token（仅真实模型）',
            dataIndex: 'totalTokens',
            render: (v: number | null) => (v === null ? '—' : formatNumber(v)),
          },
        ]}
      />

      <div className="insights-unavailable">
        {aiExecution.costUnavailable.reason}
      </div>
    </section>
  );
}

/**
 * ⓘ 口径弹层（AC1：必须含"数据源表.列"）。
 *
 * @param meta 口径元数据
 */
function MetaIcon({ meta }: { meta: MetricMetaVO }) {
  return (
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
  );
}
