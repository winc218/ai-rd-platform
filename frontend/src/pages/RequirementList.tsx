import React, { useEffect, useMemo, useState } from 'react';
import {
  Button, Card, Collapse, DatePicker, Empty, Form, Input, Modal, Segmented, Select,
  Space, Table, Tabs, Tag, Tooltip, Upload, message,
} from 'antd';
import {
  ApartmentOutlined, CalendarOutlined, UnorderedListOutlined,
  SearchOutlined, UploadOutlined, WarningOutlined,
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
  // B：单行筛选（计划 / 状态 / 关键字）；列表仍全量返回，本轮内存过滤
  const [keyword, setKeyword] = useState('');
  const [planFilter, setPlanFilter] = useState<string>('all');
  const [view, setView] = useState<string>(() => localStorage.getItem('req_list_view_v2') || 'flat');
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
    localStorage.setItem('req_list_view_v2', value); // 视图记忆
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

  // B 稿列：需求名称 / 计划 / 当前阶段 / 状态 / 总分 / 计划投产 / 操作（右固定）
  const columns: any[] = [
    {
      title: '需求名称', dataIndex: 'title', width: 320, ellipsis: { showTitle: true },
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
          <div style={{ fontSize: 11.5, color: 'var(--aird-text-tertiary)' }}>{r.code}</div>
        </div>
      ),
    },
    {
      title: '计划', dataIndex: 'planCode', width: 170, ellipsis: { showTitle: true },
      render: (code: string) => <span style={{ fontSize: 12, color: 'var(--aird-text-secondary)' }}>{code || '-'}</span>,
    },
    {
      title: '当前阶段', width: 170,
      render: (_: any, r: any) => (
        <span style={{ fontSize: 12, color: 'var(--aird-text-secondary)' }}>{currentStageOf(r)}</span>
      ),
    },
    { title: '状态', dataIndex: 'status', width: 110, render: (s: string, r: any) => <StatusTag status={s} label={r.statusLabel} /> },
    {
      title: '总分', dataIndex: 'totalScore', width: 80,
      render: (score: number) => <span style={{ fontWeight: 600 }}>{score ?? '-'}</span>,
    },
    {
      title: '计划投产', dataIndex: 'planReleaseDate', width: 130,
      render: (d: string, r: any) => milestoneCell(d, r, '计划投产'),
    },
    {
      title: '操作', width: 120, fixed: 'right',
      render: (_: any, r: any) => (canMilestone && tab === 'doing' ? (
        <Button
          type="link"
          size="small"
          onClick={() => {
            setMilestoneTarget(r);
            msForm.setFieldsValue({
              planDevDate: r.planDevDate ? dayjs(r.planDevDate) : null,
              planTestDate: r.planTestDate ? dayjs(r.planTestDate) : null,
              planReleaseDate: r.planReleaseDate ? dayjs(r.planReleaseDate) : null,
            });
          }}
        >
          设定里程碑
        </Button>
      ) : <span style={{ color: 'var(--aird-text-tertiary)' }}>—</span>),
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
  /** B 单行筛选：计划 / 状态（只看已完成）/ 关键字 内存过滤。 */
  const visibleList = useMemo(() => {
    const kw = keyword.trim().toLowerCase();
    return list.filter((r: any) => {
      if (statusFilter === 'completed' && String(r.status || '').toUpperCase() !== 'COMPLETED') {
        return false;
      }
      if (planFilter !== 'all' && String(r.planId ?? r.planCode ?? '') !== planFilter) {
        return false;
      }
      if (kw) {
        const hit = String(r.title || '').toLowerCase().includes(kw)
          || String(r.code || '').toLowerCase().includes(kw);
        if (!hit) return false;
      }
      return true;
    });
  }, [list, statusFilter, planFilter, keyword]);
  const warnCount = useMemo(() => list.filter((r: any) => r.milestoneWarning).length, [list]);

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
    <div>
      <div className="req-page-head">
        <div>
          <div className="page-title">需求管理</div>
          <div className="page-sub" style={{ marginBottom: 0 }}>
            {counts ? `${counts.doing} 条在办 · ` : ''}
            <a
              onClick={() => {
                setTab(tab === 'doing' ? 'archived' : 'doing');
                setStatusFilter('all');
                setKeyword('');
                setPlanFilter('all');
              }}
            >
              {tab === 'doing' ? `${counts ? `${counts.archived} 条` : ''}已归档` : '返回在办'}
            </a>
            {tab === 'doing' ? ` · ${completedCount} 条已完成待归档` : ''}
          </div>
        </div>
        <Space>
          <HasPermission code="req:upload">
            <Button type="primary" icon={<UploadOutlined />} onClick={() => setUploadOpen(true)}>
              上传需求
            </Button>
          </HasPermission>
        </Space>
      </div>

      {/* B：单行筛选（关键字 / 计划 / 状态）+ 视图切换 + 里程碑预警计数 */}
      <div className="req-filter-bar">
        <Input
          allowClear
          prefix={<SearchOutlined />}
          placeholder="搜索需求 / 编号"
          style={{ width: 240 }}
          value={keyword}
          onChange={(e) => setKeyword(e.target.value)}
        />
        <Select
          style={{ width: 170 }}
          value={planFilter}
          onChange={(v) => setPlanFilter(v)}
          options={[
            { value: 'all', label: '全部计划' },
            ...plans.map((p) => ({ value: String(p.id), label: `${p.planCode} ${p.name}` })),
          ]}
        />
        <Segmented
          value={statusFilter}
          onChange={(v) => setStatusFilter(v as 'all' | 'completed')}
          options={[
            { label: '全部', value: 'all' },
            { label: `只看已完成（${completedCount}）`, value: 'completed' },
          ]}
        />
        <span style={{ marginLeft: 'auto' }} />
        <span className="req-warn-summary">
          <span style={{ color: 'var(--aird-warning)' }}>●</span> 距里程碑 &lt;5 天 <b>{warnCount}</b>
        </span>
        <Segmented
          value={view}
          onChange={switchView}
          options={[
            { label: '分组', value: 'group', icon: <ApartmentOutlined /> },
            { label: '平铺', value: 'flat', icon: <UnorderedListOutlined /> },
          ]}
        />
      </div>

      <div className="page-card" style={{ padding: 12 }}>
        <div className="req-table-head">
          <b>{tab === 'doing' ? '全部需求' : '已归档需求'}</b>
          <span>共 {visibleList.length} 条 · 按创建时间倒序</span>
        </div>
        {visibleList.length === 0 ? (
          <Empty
            description={statusFilter === 'completed'
              ? '暂无已完成需求。⑧ 测试报告确认完成后，需求状态变为「已完成」；归档后才会移到「已归档」。'
              : '暂无需求，点击右上角「上传需求」新建'}
          >
            {(statusFilter === 'completed' || keyword || planFilter !== 'all') && (
              <Button size="small" onClick={() => { setStatusFilter('all'); setKeyword(''); setPlanFilter('all'); }}>
                查看全部
              </Button>
            )}
          </Empty>
        ) : view === 'flat' ? (
          <Table
            className="b-table"
            rowKey="id"
            loading={loading}
            columns={columns}
            dataSource={visibleList}
            tableLayout="fixed"
            scroll={{ x: 1100 }}
            pagination={{
              pageSize: 10,
              showTotal: (t, range) => `第 ${range[0]}-${range[1]} 条 / 共 ${t} 条`,
            }}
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
                  <span style={{ color: 'var(--aird-text-tertiary)', fontSize: 12 }}>
                    共 {g.items.length} 条 · 平均评分 {g.avgScore}
                  </span>
                </Space>
              ),
              children: (
                <Table
                  className="b-table"
                  rowKey="id" loading={loading} columns={columns} dataSource={g.items}
                  pagination={false} size="small" tableLayout="fixed" scroll={{ x: 1100 }}
                />
              ),
            }))}
          />
        )}
      </div>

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
