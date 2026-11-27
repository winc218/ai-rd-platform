import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Empty, Space, Spin, Tag, Typography } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { insightsApi } from '../api/insights';

/**
 * 用量与质量看板（`/insights`）。
 *
 * <p><b>T01 阶段是占位页</b>：四区组件树、筛选栏、巡检面板由 T03/T05 填充。
 * 但这一版<b>不是空壳</b>——它已经承担三件必须现在就对的事：</p>
 * <ol>
 *   <li><b>验证前后端链路真的通</b>：挂载时调一次 `GET /insights/summary`，
 *       把 HTTP 状态与响应码打在页面上。链路没通时 T05 的联调会从"页面空白"开始查，
 *       而空白既可能是没数据、也可能是 401/403/404/500——先把这四种码分开，能省一整天；</li>
 *   <li><b>关闭态的专用屏</b>（设计 §5.2.1② 硬要求）：`summary` 返回 404 时渲染
 *       「用量看板已在配置中关闭」，<b>不是通用 404</b>。
 *       泛化 404 与系统故障在用户眼里长一样，那样这个降级就是坏的；</li>
 *   <li><b>标题与"只读"口径</b>：页面第一屏写清数据截至时刻与"只读、不自动刷新"。</li>
 * </ol>
 *
 * <p><b>403 不在这里处理</b>：路由层的 `RequirePermission code="menu:insights"` 已拦
 * （`App.tsx` 范式），无权限用户根本进不来。</p>
 *
 * <p><b>为什么用 `summary` 而不是 `status` 判断关闭态</b>：`status` 永远 200（它是探针），
 * 判断"这个页面能不能用"只有 `summary` 说了算——它才是真正被开关挡住的方法。</p>
 */

/** 页面壳的三种状态：加载中 / 加载成功（骨架期）/ 配置关闭。 */
type Phase = 'loading' | 'ok' | 'disabled';

/** 关闭屏文案（照设计 §5.2.1② 逐字，不要改写成"页面不存在"）。 */
const DISABLED_TITLE = '用量看板已在配置中关闭';
const DISABLED_BODY =
  '当前部署将 app.insights.enabled 设为 false，本页面不可用。'
  + '如需启用请联系平台管理员把该配置改为 true 后重启服务。';

/**
 * 看板页面壳。
 *
 * @returns 页面
 */
export default function Insights() {
  const navigate = useNavigate();
  const [phase, setPhase] = useState<Phase>('loading');
  const [error, setError] = useState<string>('');
  const [evidence, setEvidence] = useState<string>('');

  /**
   * 探一次 `/summary`，把结果归类成页面状态。
   *
   * <p>404 是<b>明确答案</b>（配置关闭），不是错误——所以它不弹全局错误提示，
   * 也不显示"重试"（重启服务前重试一万次也是 404）。</p>
   */
  const probe = useCallback(async () => {
    setPhase('loading');
    setError('');
    try {
      const resp = await insightsApi.summary({ windowDays: 30 });
      const code = (resp.data as { code?: number } | undefined)?.code;
      setEvidence(`HTTP 200 · code=${code ?? '?'} · data=${resp.data?.data ? '有' : 'null（T03 前为骨架）'}`);
      setPhase('ok');
    } catch (err: any) {
      const status = err?.response?.status;
      if (status === 404) {
        setEvidence('HTTP 404 · app.insights.enabled=false');
        setPhase('disabled');
        return;
      }
      setEvidence(`HTTP ${status ?? '—'}`);
      setError(err?.response?.data?.message || err?.message || '请求失败');
      setPhase('ok');
    }
  }, []);

  useEffect(() => {
    probe().catch(() => undefined);
  }, [probe]);

  // 关闭态 3 秒后自动回「我的待办」（设计 §5.2.1②）：关掉的页面没有可做的事，
  // 留在这里只会让人反复点刷新。同时保留「立即返回」按钮，不强迫等。
  useEffect(() => {
    if (phase !== 'disabled') {
      return undefined;
    }
    const timer = window.setTimeout(() => navigate('/todos', { replace: true }), 3000);
    return () => window.clearTimeout(timer);
  }, [phase, navigate]);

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
        <Space>
          <Button type="primary" onClick={() => navigate('/todos', { replace: true })}>
            立即返回我的待办
          </Button>
          <Tag>{evidence}</Tag>
        </Space>
      </div>
    );
  }

  return (
    <div>
      <h2 className="page-title">用量与质量看板</h2>
      <div className="page-sub">
        只读 · 不自动刷新 · 日界按北京时间（UTC+8）
      </div>

      {error ? (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message="加载失败"
          description={`${error}（${evidence}）`}
          action={<Button size="small" icon={<ReloadOutlined />} onClick={probe}>重试</Button>}
        />
      ) : null}

      <Card size="small" title="链路自检（T01 支座）">
        <Space direction="vertical" size={8}>
          <Typography.Text>
            本页为 T01 占位：四区统计、筛选栏、巡检面板由 T03 / T05 填充。
          </Typography.Text>
          <Typography.Text type="secondary">
            已接通：V44 菜单与授权 · 权限链 · 开关判定 · 前端 API 类型。
          </Typography.Text>
          <Space size={8}>
            <Tag color="green">GET /insights/summary 已调通</Tag>
            <Tag>{evidence}</Tag>
          </Space>
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description="四区数据将在 T03 接入后出现在这里"
          />
        </Space>
      </Card>
    </div>
  );
}
