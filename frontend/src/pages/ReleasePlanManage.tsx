import React, { useEffect, useState } from 'react';
import {
  Button, Card, DatePicker, Form, Input, Modal, Space, Table, Tag, Tooltip, message,
} from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { releaseApi } from '../api';
import { usePermission } from '../stores/auth';
import { tablePagination } from '../components/tablePagination';

const STATUS_COLORS: Record<string, string> = {
  DRAFT: 'default', PENDING_CONFIRM: 'gold', CONFIRMED: 'blue',
  RELEASED: 'green', ARCHIVED: 'default', CANCELLED: 'red',
};

/** 状态列直接推进按钮映射。 */
const NEXT_ACTIONS: Record<string, { action: string; label: string }[]> = {
  DRAFT: [
    { action: 'submit', label: '提交确认' },
    { action: 'cancel', label: '取消' },
  ],
  PENDING_CONFIRM: [
    { action: 'confirm', label: '确认' },
    { action: 'reject', label: '退回草稿' },
    { action: 'cancel', label: '取消' },
  ],
  CONFIRMED: [{ action: 'release', label: '标记投产' }],
  RELEASED: [{ action: 'archive', label: '归档' }],
};

/** 状态推进链路（「状态与推进」列的可视化步骤）。 */
const STATUS_STEPS: { key: string; label: string }[] = [
  { key: 'DRAFT', label: '草稿' },
  { key: 'PENDING_CONFIRM', label: '待确认' },
  { key: 'CONFIRMED', label: '已确认' },
  { key: 'RELEASED', label: '已投产' },
  { key: 'ARCHIVED', label: '已归档' },
];

/**
 * 投产计划管理（对齐 03-交互原型 page-release，原型 1788-1806 行）：
 * 列 = 投产编号 / 名称 / 投产日期 / 包含项数 / 状态与推进（进度条 + 推进按钮）/ 操作。
 * 状态机：草稿→待确认→已确认→已投产→已归档（导出 HTML 版本由详情页按状态自动区分）。
 */
export default function ReleasePlanManage() {
  const [list, setList] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);
  const [createOpen, setCreateOpen] = useState(false);
  const [form] = Form.useForm();
  const navigate = useNavigate();
  const canCreate = usePermission('release:create');
  const canAdvance = usePermission('release:advance');

  const load = async () => {
    setLoading(true);
    try {
      const resp = await releaseApi.list();
      setList(resp.data.data || []);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, []);

  // 列对齐原型 1797-1799 行：投产编号 / 名称 / 投产日期 / 包含项数 / 状态与推进 / 操作
  const columns: any[] = [
    { title: '投产编号', dataIndex: 'releaseCode', width: 140, render: (c: string) => <Tag color="blue">{c}</Tag> },
    {
      title: '名称', dataIndex: 'name', width: 240,
      ellipsis: { showTitle: true },
      render: (n: string, r: any) => <a onClick={() => navigate(`/release/${r.id}`)}>{n}</a>,
    },
    { title: '投产日期', dataIndex: 'releaseDate', width: 110 },
    {
      title: '包含项数', dataIndex: 'itemCount', width: 100,
      render: (c: number) => <span style={{ fontWeight: 600 }}>{c ?? 0}</span>,
    },
    {
      title: '状态与推进', dataIndex: 'status', width: 260,
      render: (s: string, r: any) => {
        const idx = STATUS_STEPS.findIndex((x) => x.key === s);
        const cancelled = s === 'CANCELLED';
        return (
          <div>
            {/* 推进态：草稿→待确认→已确认→已投产→已归档 */}
            <div className="rel-flow">
              {STATUS_STEPS.map((step, i) => {
                const state = cancelled ? 'todo' : i < idx ? 'done' : i === idx ? 'current' : 'todo';
                return (
                  <span key={step.key} className={`rel-node ${state}`} title={step.label}>
                    <span className="rn-dot">{i < idx && !cancelled ? '✓' : i + 1}</span>
                    <span className="rn-l">{step.label}</span>
                  </span>
                );
              })}
            </div>
            <Space size={4} style={{ marginTop: 4 }}>
              <Tag color={STATUS_COLORS[s]}>{cancelled ? r.statusLabel : (r.statusLabel || s)}</Tag>
              {canAdvance && (NEXT_ACTIONS[s] || []).map((a) => (
                <Button
                  key={a.action} type="link" size="small"
                  onClick={async () => {
                    try {
                      await releaseApi.advance(r.id, a.action);
                      message.success(`已${a.label}`);
                      load();
                    } catch {
                      /* 拦截器提示 */
                    }
                  }}
                >
                  {a.label}
                </Button>
              ))}
            </Space>
          </div>
        );
      },
    },
    {
      title: '操作', width: 90,
      render: (_: any, r: any) => (
        <Button type="link" size="small" onClick={() => navigate(`/release/${r.id}`)}>详情</Button>
      ),
    },
  ];

  return (
    <div className="page-card">
      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 12 }}>
        <div>
          <div className="page-title">投产计划管理</div>
          <div className="page-sub">状态机：草稿→待确认→已确认→已投产→已归档 · 导出 HTML 按状态自动区分开发/业务确认版</div>
        </div>
        {canCreate && (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreateOpen(true)}>创建投产计划</Button>
        )}
      </div>
      {/* 说明条（对齐原型 1795-1796 行）：三层级加入 + 去重规则 */}
      <div className="alert-blue-note">
        需求管理员设定<b>投产日期</b>创建投产计划；可加入<b>需求（自动带出其下满足投产标准的特性与故事）/ 特性（自动带出其下满足投产标准的故事）/ 用户故事</b>三层级对象，清单<b>统一按 需求 → 特性 → 用户故事 层级展示</b>并支持<b>导出 HTML</b>。
        <b>去重规则（V1.9 精确化）</b>：<b>用户故事</b>全局唯一——同一清单内仅一条，且一旦加入任意计划即不可再被其他计划加入；<b>特性 / 需求</b>在同一清单内唯一，但<b>可再次被其他计划加入</b>（其下故事可能分批投产）。
      </div>
      <Table
        rowKey="id" loading={loading} columns={columns} dataSource={list}
        pagination={tablePagination()} scroll={{ x: 'max-content' }}
      />

      <Modal
        title="创建投产计划"
        open={createOpen} onCancel={() => setCreateOpen(false)} onOk={() => form.submit()} destroyOnClose
      >
        <Form
          form={form} layout="vertical"
          onFinish={async (values) => {
            await releaseApi.create({
              name: values.name,
              releaseDate: values.releaseDate?.format('YYYY-MM-DD'),
            });
            message.success('投产计划已创建（草稿）');
            setCreateOpen(false);
            form.resetFields();
            load();
          }}
        >
          <Form.Item name="name" label="计划名称" rules={[{ required: true, message: '请输入名称' }]}>
            <Input placeholder="如 2026 年 3 月投产计划" />
          </Form.Item>
          <Form.Item name="releaseDate" label="投产日期" rules={[{ required: true, message: '请选择投产日期' }]}>
            <DatePicker style={{ width: '100%' }} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
