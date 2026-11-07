import React, { useEffect, useMemo, useState } from 'react';
import {
  Button, Card, Collapse, DatePicker, Empty, Form, Input, Modal, Segmented, Select,
  Space, Table, Tabs, Tag, Tooltip, Upload, message,
} from 'antd';
import {
  ApartmentOutlined, CalendarOutlined, UnorderedListOutlined,
  UploadOutlined, WarningOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import dayjs from 'dayjs';
import { planApi, requirementApi } from '../api';
import { DecisionTag, HasPermission, StatusTag } from '../components/Common';
import { usePermission } from '../stores/auth';

/**
 * 需求状态 → 8 阶段（流程展示口径）映射。
 *
 * 来源：后端 `RequirementStatus` 枚举中每个状态绑定的 `MergedStageEnum`（1~8），
 * 后端 VO 未直接返回阶段序号，故在前端按同一张映射表还原「当前阶段」列（非臆造数据）：
 * ①需求评审 ②需规生成 ③需规评审 ④特性故事生成 ⑤代码生成+评审 ⑥单测生成+验证
 * ⑦接口案例生成+测试 ⑧测试报告生成。
 */
const STATUS_STAGE: Record<string, { order: number; label: string }> = {
  PENDING_REVIEW: { order: 1, label: '需求评审' },
  SUPPLEMENTING: { order: 1, label: '需求评审' },
  REVIEWED: { order: 1, label: '需求评审' },
  SPEC_GENERATING: { order: 2, label: '需规生成' },
  SPEC_PENDING_REVIEW: { order: 3, label: '需规评审' },
  SPEC_APPROVED: { order: 3, label: '需规评审' },
  FEATURE_STORY_GENERATING: { order: 4, label: '特性故事生成' },
  FEATURE_STORY_PENDING_CONFIRM: { order: 4, label: '特性故事生成' },
  FEATURE_STORY_CONFIRMED: { order: 4, label: '特性故事生成' },
  CODE_GEN_REVIEWING: { order: 5, label: '代码生成+评审' },
  UNIT_TEST_VERIFYING: { order: 6, label: '单测生成+验证' },
  API_CASE_TESTING: { order: 7, label: '接口案例生成+测试' },
  REPORT_GENERATING: { order: 8, label: '测试报告生成' },
  REPORT_PENDING_CONFIRM: { order: 8, label: '测试报告生成' },
  COMPLETED: { order: 8, label: '测试报告生成' },
};

/** 当前阶段单元格：优先使用后端字段，缺失则按状态映射还原；终止/阻断显示状态文案。 */
function currentStageOf(r: any): string {
  if (r.currentStageLabel || r.currentStage) {
    const label = r.currentStageLabel || r.currentStage;
    return r.currentStageOrder ? `阶段 ${r.currentStageOrder} · ${label}` : String(label);
  }
  const hit = STATUS_STAGE[r.status];
  if (hit) return `阶段 ${hit.order} · ${hit.label}`;
  return r.statusLabel || '-';
}

/** 需求管理：在办/已归档标签页 + 按计划分组/平铺视图切换（记忆）+ 上传需求 + 里程碑设定。 */
export default function RequirementList() {
  const [tab, setTab] = useState<'doing' | 'archived'>('doing');
  /**
   * P0#1：「已完成」筛选（仅「在办」页签显示，默认「全部」）。
   *
   * <p>已完成的需求在**手动归档前仍留在在办**，默认隐藏会让用户以为需求丢了；
   * 因此默认展示全部，只提供可选过滤。列表本轮无服务端分页，故内存过滤（不新增接口）。</p>
   */
  const [statusFilter, setStatusFilter] = useState<'all' | 'completed'>('all');
  const [view, setView] = useState<string>(() => localStorage.getItem('req_list_view') || 'group');
  const [list, setList] = useState<any[]>([]);
  const [plans, setPlans] = useState<any[]>([]);
  // Tab 计数：服务端 COUNT 权威口径，与「当前激活哪个 tab」解耦（null = 首次加载未完成）
  const [counts, setCounts] = useState<{ doing: number; archived: number } | null>(null);
  const [loading, setLoading] = useState(false);
  const [uploadOpen, setUploadOpen] = useState(false);
  const [milestoneTarget, setMilestoneTarget] = useState<any>(null);
  const [form] = Form.useForm();
  const [msForm] = Form.useForm();
  const navigate = useNavigate();
  const canMilestone = usePermission('req:milestone');

  const load = async () => {
    setLoading(true);
    try {
      const [reqResp, planResp, countResp] = await Promise.all([
        requirementApi.list(tab === 'archived'),
        planApi.list(),
        // 计数失败不影响列表渲染；返回 null 时保留上一次的 counts（不清空 → 不闪「无括号」）
        requirementApi.counts().catch(() => null),
      ]);
      setList(reqResp.data.data || []);
      setPlans(planResp.data.data || []);
      const countData = countResp?.data?.data;
      if (countData) {
        setCounts({
          doing: Number(countData.doing) || 0,
          archived: Number(countData.archived) || 0,
        });
      }
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    // 切换 tab 先清空列表：避免上一 tab 的数据在 load() 异步期间被当成当前 tab 展示
    setList([]);
    load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tab]);

  const switchView = (v: string | number) => {
    const value = String(v);
    setView(value);
    localStorage.setItem('req_list_view', value); // 视图记忆
  };

  const doUpload = async (values: any) => {
    const file = values.file?.[0]?.originFileObj || values.file?.fileList?.[0]?.originFileObj;
    const rawFile = values.file?.fileList?.[0]?.originFileObj || values.file?.[0]?.originFileObj;
    const target = rawFile || file;
    if (!target) {
      message.warning('请选择需求说明书文件（docx/pdf/md）');
      return;
    }
    await requirementApi.upload(values.planId, values.title || '', target);
    message.success('上传成功，已进入 AI 评审（需求待评审）');
    setUploadOpen(false);
    form.resetFields();
    load();
  };

  const saveMilestones = async (values: any) => {
    await requirementApi.milestones(milestoneTarget.id, {
      planDevDate: values.planDevDate?.format('YYYY-MM-DD') || null,
      planTestDate: values.planTestDate?.format('YYYY-MM-DD') || null,
      planReleaseDate: values.planReleaseDate?.format('YYYY-MM-DD') || null,
    });
    message.success('里程碑已更新');
    setMilestoneTarget(null);
    load();
  };

  // 列对齐 03-交互原型「需求列表 · 平铺视图」（原型 1629-1632 行）：
  // 需求名称 / 需求计划 / 当前阶段 / 状态 / 总分 / 计划开发 / 计划提测 / 计划投产 / 结论（+ 操作列保留行内动作入口）
  const columns: any[] = [
    {
      title: '需求名称', dataIndex: 'title', width: 200, ellipsis: { showTitle: true },
      render: (title: string, r: any) => (
        <div>
          <Space size={4}>
            <a onClick={() => navigate(`/requirements/${r.id}`)}>{title}</a>
            {r.milestoneWarning && (
              <Tooltip title={r.milestoneWarning.text}>
                <WarningOutlined className={r.milestoneWarning.level === 'overdue' ? 'ms-warning' : 'ms-warning-high'} />
              </Tooltip>
            )}
          </Space>
          {/* 原型：名称下方小字为「编号 · 日期」，此处保留编号（后端无创建日期可选展示） */}
          <div style={{ fontSize: 11.5, color: '#8a9bb0' }}>{r.code}</div>
        </div>
      ),
    },
    {
      title: '需求计划', dataIndex: 'planCode', width: 118, ellipsis: { showTitle: true },
      render: (code: string) => <span style={{ fontSize: 12, color: '#5a6b7f' }}>{code || '-'}</span>,
    },
    {
      title: '当前阶段', width: 148,
      render: (_: any, r: any) => (
        <span style={{ fontSize: 12, color: '#5a6b7f' }}>{currentStageOf(r)}</span>
      ),
    },
    { title: '状态', dataIndex: 'status', width: 104, render: (s: string, r: any) => <StatusTag status={s} label={r.statusLabel} /> },
    {
      title: '总分', dataIndex: 'totalScore', width: 78,
      render: (score: number, r: any) => (
        <div>
          <span style={{ fontWeight: 600 }}>{score ?? '-'}</span>
          {/* 保留 P0/P1 未闭环信息（原型置于评审卡，此处作总分下方小字，不额外占列） */}
          <div style={{ fontSize: 11, color: '#8a9bb0' }}>P0/P1 {r.p0Unclosed ?? 0}/{r.p1Unclosed ?? 0}</div>
        </div>
      ),
    },
    {
      title: '计划开发', dataIndex: 'planDevDate', width: 94,
      render: (d: string, r: any) => milestoneCell(d, r, '计划开发'),
    },
    {
      title: '计划提测', dataIndex: 'planTestDate', width: 94,
      render: (d: string, r: any) => milestoneCell(d, r, '计划提测'),
    },
    {
      title: '计划投产', dataIndex: 'planReleaseDate', width: 94,
      render: (d: string, r: any) => milestoneCell(d, r, '计划投产'),
    },
    {
      title: '结论', dataIndex: 'decision', width: 98,
      render: (d: string, r: any) => <DecisionTag decision={d} label={r.decisionLabel} />,
    },
    {
      title: '操作', width: 64, render: (_: any, r: any) => (
        <Space size={0}>
          {canMilestone && tab === 'doing' && (
            <Tooltip title="开发里程碑设定">
              <Button
                type="link" size="small" icon={<CalendarOutlined />}
                onClick={() => {
                  setMilestoneTarget(r);
                  msForm.setFieldsValue({
                    planDevDate: r.planDevDate ? dayjs(r.planDevDate) : null,
                    planTestDate: r.planTestDate ? dayjs(r.planTestDate) : null,
                    planReleaseDate: r.planReleaseDate ? dayjs(r.planReleaseDate) : null,
                  });
                }}
              />
            </Tooltip>
          )}
        </Space>
      ),
    },
  ];

  function milestoneCell(date: string, r: any, name: string) {
    if (!date) return '-';
    const warn = r.milestoneWarning;
    const isWarn = warn && warn.milestone === name;
    return (
      <span className={isWarn ? (warn.level === 'overdue' ? 'ms-warning' : 'ms-warning-high') : undefined}>
        {date}
        {isWarn && <WarningOutlined style={{ marginLeft: 4 }} />}
      </span>
    );
  }

  const completedCount = useMemo(
    () => list.filter((r: any) => String(r.status || '').toUpperCase() === 'COMPLETED').length,
    [list],
  );
  const visibleList = useMemo(
    () => (statusFilter === 'completed'
      ? list.filter((r: any) => String(r.status || '').toUpperCase() === 'COMPLETED')
      : list),
    [list, statusFilter],
  );

  const grouped = useMemo(() => {
    const map = new Map<string, any[]>();
    for (const r of visibleList) {
      const key = r.planCode || '未分配计划';
      if (!map.has(key)) map.set(key, []);
      map.get(key)!.push(r);
    }
    return Array.from(map.entries()).map(([planCode, items]) => ({
      planCode,
      planName: items[0]?.planName || '',
      items,
      avgScore: items.filter((i: any) => i.totalScore != null).length
        ? (items.reduce((s: number, i: any) => s + (i.totalScore || 0), 0)
          / items.filter((i: any) => i.totalScore != null).length).toFixed(1)
        : '-',
    }));
  }, [visibleList]);

  return (
    <div className="page-card">
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
        <div>
          <div className="page-title">需求管理</div>
          <div className="page-sub">需求列表 · 按需求计划分组 · 里程碑预警（距最近未完成里程碑 &lt; 5 天高亮）</div>
        </div>
        <Space>
          <Segmented
            value={view}
            onChange={switchView}
            options={[
              { label: '按计划分组', value: 'group', icon: <ApartmentOutlined /> },
              { label: '平铺视图', value: 'flat', icon: <UnorderedListOutlined /> },
            ]}
          />
          <HasPermission code="req:upload">
            <Button type="primary" icon={<UploadOutlined />} onClick={() => setUploadOpen(true)}>
              上传需求
            </Button>
          </HasPermission>
        </Space>
      </div>
      {/* 说明条（对齐原型 1569 行：距最近里程碑 < 5 天的需求整行高亮） */}
      <div className="alert-red-note">
        <b>⚠ 里程碑预警：</b>距最近<b>未完成里程碑 &lt; 5 天</b>的需求整行高亮，并在「计划开发 / 计划提测 / 计划投产」列以 ⚠ 标记；点击行内「里程碑」可维护三个节点日期。
      </div>
      <Tabs
        activeKey={tab}
        onChange={(k) => {
          setTab(k as any);
          // 切页签重置筛选（「已归档」不显示该筛选，「在办」回到「全部」）
          setStatusFilter('all');
        }}
        tabBarExtraContent={tab === 'doing' ? (
          <Segmented
            size="small"
            value={statusFilter}
            onChange={(v) => setStatusFilter(v as 'all' | 'completed')}
            options={[
              { label: '全部', value: 'all' },
              { label: `只看已完成（${completedCount}）`, value: 'completed' },
            ]}
          />
        ) : undefined}
        items={[
          // 两个 tab 的数字同源、恒定同时显示；首次加载完成前才省略括号（绝不出现空括号）
          { key: 'doing', label: counts ? `在办（${counts.doing}）` : '在办' },
          { key: 'archived', label: counts ? `已归档（${counts.archived}）` : '已归档' },
        ]}
      />
      {statusFilter === 'completed' && visibleList.length === 0 ? (
        <Card size="small">
          <Empty
            description={
              <span>
                暂无已完成需求。⑧ 测试报告确认完成后，需求状态变为「已完成」；归档后才会移到「已归档」。
              </span>
            }
          >
            <Button size="small" onClick={() => setStatusFilter('all')}>查看全部</Button>
          </Empty>
        </Card>
      ) : view === 'flat' ? (
        <Table
          rowKey="id" loading={loading} columns={columns} dataSource={visibleList}
          pagination={{ pageSize: 10 }} scroll={{ x: 'max-content' }}
        />
      ) : (
        <Collapse
          // 数据异步到达后重新挂载，保证首次渲染即为展开态（否则 defaultActiveKey 在空数据时已消费）
          key={grouped.map((g) => g.planCode).join('|') || 'empty'}
          defaultActiveKey={grouped.map((g) => g.planCode)}
          items={grouped.map((g) => ({
            key: g.planCode,
            label: (
              <Space>
                <Tag color="blue">{g.planCode}</Tag>
                <b>{g.planName}</b>
                <span style={{ color: '#8a9bb0', fontSize: 12 }}>
                  共 {g.items.length} 条 · 平均评分 {g.avgScore}
                </span>
              </Space>
            ),
            children: (
              <Table
                rowKey="id" loading={loading} columns={columns} dataSource={g.items}
                pagination={false} size="small" scroll={{ x: 'max-content' }}
              />
            ),
          }))}
        />
      )}

      {/* 上传需求 */}
      <Modal
        title="上传需求（新建）"
        open={uploadOpen}
        onCancel={() => setUploadOpen(false)}
        onOk={() => form.submit()}
        destroyOnClose
      >
        <Form form={form} layout="vertical" onFinish={doUpload}>
          <Form.Item name="planId" label="所属需求计划" rules={[{ required: true, message: '请选择需求计划' }]}>
            <Select
              placeholder="选择需求计划（需求可随时增量新增）"
              options={plans.map((p) => ({ value: p.id, label: `${p.planCode} ${p.name}` }))}
            />
          </Form.Item>
          <Form.Item name="title" label="需求名称（留空取文件名）">
            <Input placeholder="如：个人手机银行转账限额管理优化" />
          </Form.Item>
          <Form.Item
            name="file" label="需求说明书（docx / pdf / md）"
            rules={[{ required: true, message: '请上传需求说明书' }]}
          >
            <Upload.Dragger beforeUpload={() => false} maxCount={1} accept=".docx,.pdf,.md,.markdown,.txt">
              <p className="ant-upload-drag-icon"><UploadOutlined /></p>
              <p className="ant-upload-text">点击或拖拽文件到此区域上传</p>
              <p className="ant-upload-hint">解析成功且正文非空后自动进入 AI 可行性评审</p>
            </Upload.Dragger>
          </Form.Item>
        </Form>
      </Modal>

      {/* 里程碑设定 */}
      <Modal
        title={`开发里程碑设定 — ${milestoneTarget?.code || ''}`}
        open={!!milestoneTarget}
        onCancel={() => setMilestoneTarget(null)}
        onOk={() => msForm.submit()}
        destroyOnClose
      >
        <Form form={msForm} layout="vertical" onFinish={saveMilestones}>
          <Form.Item name="planDevDate" label="计划开发日期">
            <DatePicker style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="planTestDate" label="计划提测日期">
            <DatePicker style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="planReleaseDate" label="计划投产日期">
            <DatePicker style={{ width: '100%' }} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
