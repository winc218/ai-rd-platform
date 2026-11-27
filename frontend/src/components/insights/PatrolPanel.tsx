import React from 'react';
import { Alert, Button, Collapse, Empty, Skeleton, Tag } from 'antd';
import { useNavigate } from 'react-router-dom';
import type { PatrolItemVO, PatrolVO } from '../../api/insights';
import ThresholdLine from './ThresholdLine';

/** P 码 → 中文名（与 ThresholdLine 的 label 同源，这里只是折叠面板的标题）。 */
const CODE_LABEL: Record<string, string> = {
  P1: '未认领超时',
  P2: '报告缺失',
  P3: '阻断未处置',
  P4: '卡点长期未确认',
  P5: '连续打回达上限未响应',
  P6: '生成任务 RUNNING 超时',
  P7: '认领异常',
};

/**
 * 巡检面板（默认展开，7 类折叠）。
 *
 * <p><b>顶部固定"只报不处置"文案</b>：这句话由服务端下发（{@code readOnlyNotice}），
 * 不是前端写的——承诺与实现必须出自同一处，否则改了一边另一边还在骗人。</p>
 *
 * <p><b>每条可点击跳转</b>：{@code navigateTo} 是服务端给的站内路径，
 * 点击只做路由跳转，<b>不发任何写请求</b>（AC9：点巡检条目不得有 POST/PUT/PATCH/DELETE）。</p>
 *
 * <p><b>空清单不画空表</b>：{@code total === 0} 时只显示一句「当前无需要处理的异常项」。</p>
 *
 * @param props 巡检数据
 */
export default function PatrolPanel({
  patrol,
  loading,
  error,
  onRetry,
}: {
  patrol: PatrolVO | null;
  loading: boolean;
  error: string | null;
  onRetry: () => void;
}) {
  const navigate = useNavigate();

  if (loading) {
    return (
      <section className="insights-section">
        <h3 className="insights-section-title">巡检</h3>
        <Skeleton active paragraph={{ rows: 3 }} />
      </section>
    );
  }

  if (error) {
    return (
      <section className="insights-section">
        <h3 className="insights-section-title">巡检</h3>
        <Alert
          type="error"
          showIcon
          message="巡检加载失败"
          description={error}
          action={
            <Button size="small" onClick={onRetry}>
              重试
            </Button>
          }
        />
      </section>
    );
  }

  if (!patrol) {
    return null;
  }

  const byCode = patrol.summary.byCode ?? {};
  const groups = Object.keys(CODE_LABEL).map((code) => ({
    code,
    label: CODE_LABEL[code],
    items: patrol.items.filter((it) => it.code === code),
  }));

  return (
    <section className="insights-section">
      <h3 className="insights-section-title">
        巡检
        <Tag color={patrol.summary.total > 0 ? 'orange' : 'green'}>
          共 {patrol.summary.total} 条
        </Tag>
      </h3>

      <Alert type="info" showIcon className="insights-readonly-notice" message={patrol.readOnlyNotice} />

      <ThresholdLine thresholds={patrol.effectiveThresholds} />

      {patrol.summary.total === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="当前无需要处理的异常项" />
      ) : (
        <Collapse
          defaultActiveKey={groups.filter((g) => g.items.length > 0).map((g) => g.code)}
          items={groups.map((group) => ({
            key: group.code,
            label: (
              <span>
                {group.code} {group.label}
                <Tag style={{ marginLeft: 8 }}>{byCode[group.code] ?? 0}</Tag>
              </span>
            ),
            children:
              group.items.length === 0 ? (
                <div className="insights-muted">本类无异常</div>
              ) : (
                <ul className="insights-patrol-list">
                  {group.items.map((item, index) => (
                    <li key={`${item.code}-${item.requirementId ?? 'x'}-${index}`}>
                      <PatrolRow item={item} onNavigate={() => navigate(item.navigateTo)} />
                    </li>
                  ))}
                </ul>
              ),
          }))}
        />
      )}
    </section>
  );
}

/**
 * 一条巡检项。
 *
 * @param item 命中项
 * @param onNavigate 点击跳转（只做路由跳转）
 */
function PatrolRow({ item, onNavigate }: { item: PatrolItemVO; onNavigate: () => void }) {
  return (
    <div className="insights-patrol-item">
      <button type="button" className="insights-patrol-title" onClick={onNavigate}>
        {item.title}
      </button>
      <div className="insights-patrol-meta">
        {item.waitedText ? <span className="insights-chip">{item.waitedText}</span> : null}
        {item.thresholdText ? <span className="insights-chip">{item.thresholdText}</span> : null}
        {item.approximate ? <Tag color="orange">下界</Tag> : null}
        {item.stage ? <Tag>{item.stage}</Tag> : null}
        {item.targetRoles.map((role) => (
          <Tag key={role}>{role}</Tag>
        ))}
      </div>
      <div className="insights-patrol-hint">{item.actionHint}</div>
    </div>
  );
}
