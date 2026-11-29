import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, Button, Collapse, Descriptions, Space, Spin, Table, Tag } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import {
  insightsApi,
  type InsightsSummaryParams,
  type InsightsSummaryVO,
  type PatrolVO,
  type SelfCheckVO,
} from '../api/insights';
import FilterBar from '../components/insights/FilterBar';
import MetricCard from '../components/insights/MetricCard';
import BarRow from '../components/insights/BarRow';
import AiSection from '../components/insights/AiSection';
import PatrolPanel from '../components/insights/PatrolPanel';
import SelfCheckBanner from '../components/insights/SelfCheckBanner';
import {
  formatAsOf,
  formatCardValue,
  formatDays,
  formatFirstPass,
  formatSampleSize,
  isEmptyCard,
} from '../components/insights/formatValue';
import {
  COMPLETED_HINT,
  IN_PROGRESS_HINT,
  THROUGHPUT_NOTE,
  throughputTitle,
} from '../components/insights/throughputCopy';

/**
 * 用量与质量看板（`/insights`）。
 *
 * <p><b>只读、不自动刷新</b>：页面所有请求都是 GET，且只在挂载 / 改筛选 / 点刷新时发起。
 * 没有轮询——一块运营看板每隔几秒重算 6~8 条查询，是给数据库找麻烦。</p>
 *
 * <p><b>关闭态</b>（{@code app.insights.enabled=false}）：`summary` 返回 404 → 渲染
 * 「用量看板已在配置中关闭」，3 秒自动回 {@code /todos} + 「立即返回」按钮。
 * 泛化 404 与系统故障在用户眼里长一样，那样这个降级就是坏的（设计 §5.2.1②）。</p>
 *
 * <p><b>文案全部来自服务端 + formatValue</b>：本文件不拼统计文案，只摆放。
 * AC2/AC6/AC7/AC13 的前端半边因此可以脱离浏览器断言
 * （见 {@code frontend/scripts/verify-insights-format.mjs}）。</p>
 */

/** 页面壳的状态。 */
type Phase = 'loading' | 'ready' | 'disabled';

/** 关闭屏文案（照设计 §5.2.1② 逐字，不要改写成"页面不存在"）。 */
const DISABLED_TITLE = '用量看板已在配置中关闭';
const DISABLED_BODY =
  '当前部署将 app.insights.enabled 设为 false，本页面不可用。'
  + '如需启用请联系平台管理员把该配置改为 true 后重启服务。';

/**
 * 看板页面。
 *
 * @returns 页面
 */
export default function Insights() {
  const navigate = useNavigate();
  const [phase, setPhase] = useState<Phase>('loading');
  const [params, setParams] = useState<InsightsSummaryParams>({ windowDays: 30 });
  const [summary, setSummary] = useState<InsightsSummaryVO | null>(null);
  const [patrol, setPatrol] = useState<PatrolVO | null>(null);
  const [selfCheck, setSelfCheck] = useState<SelfCheckVO | null>(null);
  const [loading, setLoading] = useState(false);
  const [summaryError, setSummaryError] = useState<string | null>(null);
  const [patrolError, setPatrolError] = useState<string | null>(null);

  /**
   * 拉一次全部数据。
   *
   * <p>`summary` 的 404 是<b>明确答案</b>（配置关闭），不是错误：不弹全局提示、不给重试
   * ——重启服务前重试一万次也是 404。其余错误按"加载失败 + 重试"处理。</p>
   */
  const load = useCallback(async (next: InsightsSummaryParams) => {
    setLoading(true);
    setSummaryError(null);
    setPatrolError(null);
    try {
      const resp = await insightsApi.summary(next);
      setSummary(resp.data?.data ?? null);
      setPhase('ready');
    } catch (err: any) {
      if (err?.response?.status === 404) {
        setPhase('disabled');
        setLoading(false);
        return;
      }
      setSummaryError(err?.response?.data?.message || err?.message || '请求失败');
      setPhase('ready');
    }
    // 巡检与自检互相独立：任一失败不清空另一块，错误各自显示
    try {
      const resp = await insightsApi.patrol();
      setPatrol(resp.data?.data ?? null);
    } catch (err: any) {
      setPatrolError(err?.response?.data?.message || err?.message || '请求失败');
    }
    try {
      const resp = await insightsApi.selfCheck();
      setSelfCheck(resp.data?.data ?? null);
    } catch {
      // 自检是排障辅助，失败不阻断主视图（主视图自己有 summaryError）
      setSelfCheck(null);
    }
    setLoading(false);
  }, []);

  useEffect(() => {
    load(params).catch(() => undefined);
    // 只在挂载时跑一次；后续由用户操作触发
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // 关闭态 3 秒后自动回「我的待办」（设计 §5.2.1②）
  useEffect(() => {
    if (phase !== 'disabled') {
      return undefined;
    }
    const timer = window.setTimeout(() => navigate('/todos', { replace: true }), 3000);
    return () => window.clearTimeout(timer);
  }, [phase, navigate]);

  const onFilterChange = (next: InsightsSummaryParams) => {
    setParams(next);
    load(next).catch(() => undefined);
  };

  const throughput = summary?.throughput;
  const quality = summary?.stageQuality;
  const claim = summary?.claimDelivery;
  const asOfText = summary ? formatAsOf(summary.asOf) : '';

  /** 二区「打点滞留清单」的表格列。 */
  const stalledColumns = useMemo(
    () => [
      {
        title: '需求',
        dataIndex: 'code',
        render: (v: string, row: { requirementId: number }) => (
          <a onClick={() => navigate(`/requirements/${row.requirementId}`)}>{v}</a>
        ),
      },
      { title: '阶段', dataIndex: 'stage', render: (v: string | null) => v ?? '—' },
      { title: '状态', dataIndex: 'statusLabel' },
      {
        title: '已等待',
        dataIndex: 'waitedDays',
        render: (v: number, row: { approximate: boolean }) =>
          row.approximate ? <Tag color="orange">≥ {v} 天</Tag> : `${v} 天`,
      },
      { title: '进入时刻', dataIndex: 'enteredAt', render: (v: string | null) => v ?? '查不到' },
    ],
    [navigate],
  );

  if (phase === 'loading') {
    return (
      <div style={{ padding: 80, textAlign: 'center' }}>
        <Spin />
      </div>
    );
  }

  if (phase === 'disabled') {
    return (
      <div style={{ maxWidth: 720 }}>
        <h2 className="page-title">{DISABLED_TITLE}</h2>
        <div className="page-sub">{DISABLED_BODY}</div>
        <Button type="primary" onClick={() => navigate('/todos', { replace: true })}>
          立即返回我的待办
        </Button>
      </div>
    );
  }

  return (
    <div>
      <h2 className="page-title">用量与质量看板</h2>
      <div className="page-sub">
        {asOfText ? `数据截至 ${asOfText}（北京时间）` : '数据截至加载中'} · 只读，不自动刷新
      </div>

      <FilterBar
        filters={summary?.filters ?? null}
        value={params}
        onChange={onFilterChange}
        onRefresh={() => load(params).catch(() => undefined)}
        loading={loading}
      />

      <SelfCheckBanner banners={summary?.banners ?? null} scanStats={summary?.scanStats ?? null} />

      {summaryError ? (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message="统计加载失败"
          description={summaryError}
          action={
            <Button size="small" icon={<ReloadOutlined />} onClick={() => load(params)}>
              重试
            </Button>
          }
        />
      ) : null}

      {/* ---------- 一区 ---------- */}
      <section className="insights-section">
        <h3 className="insights-section-title">一、需求吞吐</h3>
        {/* 标题带时态 + 这一行说明，是 D5 的修法：三个数没有错，错在排成一排让人做减法。
            文案真值在 components/insights/throughputCopy.ts，由契约断言钉住。
            说明必须放在可见文本里（不进 tooltip）：做减法发生在扫视阶段，扫视不读浮层。 */}
        <div className="insights-muted" data-testid="insights-throughput-note" style={{ marginBottom: 8 }}>
          {THROUGHPUT_NOTE}
        </div>
        <div className="insights-cards">
          <MetricCard
            title={throughputTitle('created', params.windowDays)}
            value={throughput ? (isEmptyCard(throughput.created) ? null : formatCardValue(throughput.created)) : null}
            emptyText={throughput?.created.emptyText ?? '暂无数据'}
            deltaText={throughput?.created.deltaText}
            meta={throughput?.created.meta}
            loading={loading && !throughput}
            error={summaryError}
            onRetry={() => load(params)}
          />
          <MetricCard
            title={throughputTitle('completed', params.windowDays)}
            value={throughput ? (isEmptyCard(throughput.completed) ? null : formatCardValue(throughput.completed)) : null}
            emptyText={throughput?.completed.emptyText ?? '暂无数据'}
            deltaText={throughput?.completed.deltaText}
            hint={COMPLETED_HINT}
            meta={throughput?.completed.meta}
            loading={loading && !throughput}
          />
          <MetricCard
            title={throughputTitle('inProgress', params.windowDays)}
            value={
              throughput ? (isEmptyCard(throughput.inProgress) ? null : formatCardValue(throughput.inProgress)) : null
            }
            emptyText={throughput?.inProgress.emptyText ?? '暂无数据'}
            isSnapshot
            hint={IN_PROGRESS_HINT}
            meta={throughput?.inProgress.meta}
            loading={loading && !throughput}
          />
          <MetricCard
            title={throughputTitle('avgCycleDays', params.windowDays)}
            value={throughput ? (isEmptyCard(throughput.avgCycleDays) ? null : formatDays(throughput.avgCycleDays)) : null}
            emptyText={throughput?.avgCycleDays.emptyText ?? '暂无数据'}
            deltaText={throughput?.avgCycleDays.deltaText}
            hint={throughput ? formatSampleSize(throughput.avgCycleDays) : null}
            meta={throughput?.avgCycleDays.meta}
            loading={loading && !throughput}
          />
        </div>
      </section>

      {/* ---------- 二区 ---------- */}
      <section className="insights-section">
        <h3 className="insights-section-title">
          二、卡点与质量
          <span className="insights-dimension">{quality?.dimensionLabel ?? '8 阶段 · 需求级'}</span>
        </h3>

        {quality ? (
          <>
            <div className="insights-bars">
              {quality.firstPassByStage.map((row) => (
                <BarRow
                  key={row.stage}
                  label={row.label}
                  ratio={row.rate}
                  text={formatFirstPass(row)}
                  tone={row.rate === null ? 'muted' : row.rate >= 0.8 ? 'success' : row.rate >= 0.5 ? 'warning' : 'danger'}
                  title={row.emptyText}
                />
              ))}
            </div>

            <div className="insights-dwell">
              <div className="insights-dwell-title">阶段停留 Top3</div>
              {quality.dwellTop3.length === 0 ? (
                <div className="insights-muted">本期无阶段流转记录</div>
              ) : (
                <ol>
                  {quality.dwellTop3.map((row) => (
                    <li key={row.stage}>
                      {row.label} · 均值 {row.avgDays.toFixed(1)} 天 · n={row.sampleSize}
                      {row.openSegments > 0 ? `（含 ${row.openSegments} 条仍在停留）` : ''}
                    </li>
                  ))}
                </ol>
              )}
              <div className="insights-muted">{quality.dwellNote}</div>
            </div>

            <div className="insights-cards">
              <MetricCard
                title="打回升级"
                value={quality.escalation.total === null ? null : String(quality.escalation.total)}
                emptyText={quality.escalation.emptyText}
                deltaText={quality.escalation.deltaText}
                hint={quality.escalation.total === null ? null : `其中未响应 ${quality.escalation.unresponded ?? 0}`}
                meta={quality.escalation.meta}
              />
              <MetricCard
                title="阻断未处置"
                value={quality.blocks.openCount === null ? null : String(quality.blocks.openCount)}
                emptyText={quality.blocks.emptyText}
                isSnapshot
                meta={quality.blocks.meta}
              />
              <MetricCard
                title="报告缺失"
                value={quality.reportMissing.total === null ? null : String(quality.reportMissing.total)}
                emptyText={quality.reportMissing.emptyText}
                // previousTotal 恒 null（需求状态是快照，没有上期历史）→ 不显示环比
                hint={
                  quality.reportMissing.total === null
                    ? null
                    : `无报告 ${quality.reportMissing.noReport ?? 0} · 报告不成立 ${quality.reportMissing.notVerified ?? 0}`
                }
                meta={quality.reportMissing.meta}
              />
            </div>

            <div className="insights-table-block">
              <div className="insights-dwell-title">
                卡点滞留清单
                {quality.stalledGates.undecidable > 0 ? (
                  <Tag color="orange" style={{ marginLeft: 8 }}>
                    另有 {quality.stalledGates.undecidable} 条查不到进入时刻，未纳入
                  </Tag>
                ) : null}
              </div>
              <Table
                size="small"
                rowKey="requirementId"
                pagination={false}
                dataSource={quality.stalledGates.items}
                columns={stalledColumns}
                locale={{ emptyText: '没有超过阈值的卡点' }}
              />
            </div>
          </>
        ) : (
          <div className="insights-muted">暂无数据</div>
        )}
      </section>

      {/* ---------- 三区 ---------- */}
      {summary?.aiExecution ? <AiSection aiExecution={summary.aiExecution} /> : null}

      {/* ---------- 四区 ---------- */}
      <section className="insights-section">
        <h3 className="insights-section-title">四、认领与交付</h3>
        <div className="insights-cards">
          <MetricCard
            title="approve 平均等待"
            value={claim ? (isEmptyCard({ value: claim.approveWait.avgDays, emptyText: claim.approveWait.emptyText }) ? null : `${claim.approveWait.avgDays?.toFixed(1)} 天`) : null}
            emptyText={claim?.approveWait.emptyText ?? '暂无数据'}
            deltaText={claim?.approveWait.deltaText}
            hint={claim && claim.approveWait.sampleSize > 0 ? `n=${claim.approveWait.sampleSize}` : null}
            meta={claim?.approveWait.meta}
          />
        </div>

        <div className="insights-table-block">
          <div className="insights-dwell-title">已等待最久 Top5</div>
          <Table
            size="small"
            rowKey="codeGenTaskId"
            pagination={false}
            dataSource={claim?.longestWaiting.items ?? []}
            locale={{ emptyText: claim?.longestWaiting.emptyText ?? '当前无待认领任务' }}
            columns={[
              {
                title: '需求',
                dataIndex: 'requirementCode',
                render: (v: string | null, row: { requirementId: number }) =>
                  v ? <a onClick={() => navigate(`/requirements/${row.requirementId}`)}>{v}</a> : '—',
              },
              { title: '已等待', dataIndex: 'waitedDays', render: (v: number) => `${v} 天` },
              {
                title: 'MR',
                dataIndex: 'mrUrl',
                render: (v: string | null) => (v ? <a href={v} target="_blank" rel="noreferrer">打开</a> : '—'),
              },
              { title: '牵头人', dataIndex: 'leaderId', render: (v: number | null) => v ?? '—' },
            ]}
          />
        </div>

        <div className="insights-unavailable">{claim?.mergeDuration.reason}</div>
      </section>

      {/* ---------- 巡检 ---------- */}
      <PatrolPanel
        patrol={patrol}
        loading={loading && !patrol}
        error={patrolError}
        onRetry={() => load(params).catch(() => undefined)}
      />

      {/* ---------- 自检小卡 ---------- */}
      {selfCheck ? (
        <section className="insights-section">
          <Collapse
            items={[
              {
                key: 'self-check',
                label: `数据自检（判定依据：${selfCheck.purgeEvidence}）`,
                children: (
                  <Space direction="vertical" style={{ width: '100%' }} size={12}>
                    <Descriptions size="small" column={3} bordered>
                      <Descriptions.Item label="需求">{selfCheck.tables.requirement}</Descriptions.Item>
                      <Descriptions.Item label="审批留痕">{selfCheck.tables.stageApproval}</Descriptions.Item>
                      <Descriptions.Item label="审计">{selfCheck.tables.auditLog}</Descriptions.Item>
                      <Descriptions.Item label="业务审计">{selfCheck.tables.businessAuditLog}</Descriptions.Item>
                      <Descriptions.Item label="清除审计">{selfCheck.tables.dataPurgeAudit}</Descriptions.Item>
                      <Descriptions.Item label="AI 留痕">{selfCheck.tables.skillExecutionLog}</Descriptions.Item>
                      <Descriptions.Item label="生成任务">{selfCheck.tables.generationTask}</Descriptions.Item>
                      <Descriptions.Item label="编码任务">{selfCheck.tables.codeGenTask}</Descriptions.Item>
                      <Descriptions.Item label="阻断记录">{selfCheck.tables.stageBlockRecord}</Descriptions.Item>
                      <Descriptions.Item label="报告回执">{selfCheck.tables.testReportIngest}</Descriptions.Item>
                      <Descriptions.Item label="最新审计动作">
                        {selfCheck.latestAudit.action ?? '（无审计）'}
                      </Descriptions.Item>
                      <Descriptions.Item label="最新业务审计">
                        {selfCheck.newestBusinessAuditAt
                          ? formatAsOf(selfCheck.newestBusinessAuditAt)
                          : '（无）'}
                      </Descriptions.Item>
                    </Descriptions>
                    <div className="insights-muted">
                      AI 留痕：{selfCheck.dataWindow.skillLogEarliest ? formatAsOf(selfCheck.dataWindow.skillLogEarliest) : '—'}
                      {' ~ '}
                      {selfCheck.dataWindow.skillLogLatest ? formatAsOf(selfCheck.dataWindow.skillLogLatest) : '—'}
                      （共 {selfCheck.dataWindow.skillLogCount} 条）
                    </div>
                    <div className="insights-muted">{selfCheck.dataWindow.skewHint}</div>
                    {selfCheck.healthWarnings.length > 0 ? (
                      <Alert
                        type="warning"
                        showIcon
                        message="数据健康提示"
                        description={
                          <ul style={{ margin: 0, paddingLeft: 18 }}>
                            {selfCheck.healthWarnings.map((w) => (
                              <li key={w}>{w}</li>
                            ))}
                          </ul>
                        }
                      />
                    ) : null}
                  </Space>
                ),
              },
            ]}
          />
        </section>
      ) : null}
    </div>
  );
}
