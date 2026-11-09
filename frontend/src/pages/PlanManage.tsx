import React, { useEffect, useState } from 'react';
import {
  Button, Card, Drawer, Form, Input, InputNumber, Modal, Select, Space, Table, Tag, message,
} from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { planApi, userApi } from '../api';
import { DecisionTag } from '../components/Common';
import { tablePagination } from '../components/tablePagination';
import { usePermission } from '../stores/auth';

/** 需求计划管理：CRUD + 计划详情评分汇总。 */
export default function PlanManage() {
  const [list, setList] = useState<any[]>([]);
  const [users, setUsers] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);
  const [editOpen, setEditOpen] = useState(false);
  const [editing, setEditing] = useState<any>(null);
  const [detail, setDetail] = useState<any>(null);
  const [form] = Form.useForm();
  const navigate = useNavigate();
  const canManage = usePermission('menu:plans');

  const load = async () => {
    setLoading(true);
    try {
      const [p, u] = await Promise.all([planApi.list(), userApi.options()]);
      setList(p.data.data || []);
      setUsers(u.data.data || []);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, []);

  const columns: any[] = [
    { title: '需求计划编号', dataIndex: 'planCode', width: 160, render: (c: string) => <Tag color="blue">{c}</Tag> },
    { title: '计划名称', dataIndex: 'name', width: 240, ellipsis: { showTitle: true } },
    { title: '年度', dataIndex: 'year', width: 90 },
    { title: '负责人', dataIndex: 'ownerName', width: 150, ellipsis: { showTitle: true } },
    { title: '需求数', dataIndex: 'requirementCount', width: 90 },
    {
      title: '状态', dataIndex: 'status', width: 100,
      render: (s: string, r: any) => <Tag color={s === 'IN_PROGRESS' ? 'processing' : 'success'}>{r.statusLabel}</Tag>,
    },
    {
      title: '操作', width: 170,
      render: (_: any, r: any) => (
        <Space>
          <Button
            type="link" size="small"
            onClick={async () => {
              const resp = await planApi.detail(r.id);
              setDetail(resp.data.data);
            }}
          >
            评分汇总
          </Button>
          {canManage && (
            <Button
              type="link" size="small"
              onClick={() => {
                setEditing(r);
                form.setFieldsValue({ ...r });
                setEditOpen(true);
              }}
            >
              编辑
            </Button>
          )}
        </Space>
      ),
    },
  ];

  return (
    <div className="page-card">
      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 12 }}>
        <div>
          <div className="page-title">需求计划管理</div>
          <div className="page-sub">计划建立后需求可随时增量新增（一个年度可有 N 多个计划）</div>
        </div>
        {canManage && (
          <Button
            type="primary" icon={<PlusOutlined />}
            onClick={() => { setEditing(null); form.resetFields(); setEditOpen(true); }}
          >
            新建需求计划
          </Button>
        )}
      </div>
      {/* 说明条（对齐原型 1771 行） */}
      <div className="alert-blue-note">
        需求计划由<b>需求管理员创建维护</b>：含<b>需求计划编号</b>、名称、年度、负责人、状态；一个年度可有 N 多个计划，计划建立后<b>需求可随时逐步新增（增量填充）</b>，需求归属计划但状态独立流转。
      </div>
      <Table
        rowKey="id" loading={loading} columns={columns} dataSource={list}
        pagination={tablePagination()} scroll={{ x: 'max-content' }}
      />

      <Modal
        title={editing ? '编辑需求计划' : '新建需求计划'}
        open={editOpen} onCancel={() => setEditOpen(false)} onOk={() => form.submit()} destroyOnClose
      >
        <Form
          form={form} layout="vertical"
          onFinish={async (values) => {
            if (editing) {
              await planApi.update(editing.id, values);
              message.success('计划已更新');
            } else {
              await planApi.create(values);
              message.success('计划已创建');
            }
            setEditOpen(false);
            load();
          }}
        >
          <Form.Item name="planCode" label="需求计划编号（行内业务编号，唯一）" rules={[{ required: true, message: '请输入编号' }]}>
            <Input placeholder="如 PLAN2026003" disabled={!!editing} />
          </Form.Item>
          <Form.Item name="name" label="计划名称" rules={[{ required: true, message: '请输入名称' }]}>
            <Input />
          </Form.Item>
          <Form.Item name="year" label="年度" rules={[{ required: true, message: '请输入年度' }]}>
            <InputNumber style={{ width: '100%' }} min={2020} max={2100} />
          </Form.Item>
          <Form.Item name="ownerId" label="负责人">
            <Select allowClear showSearch optionFilterProp="label"
              options={users.map((u) => ({ value: u.id, label: `${u.name}（${u.username}）` }))} />
          </Form.Item>
          <Form.Item name="description" label="描述">
            <Input.TextArea rows={3} />
          </Form.Item>
          {editing && (
            <Form.Item name="status" label="状态">
              <Select options={[
                { value: 'IN_PROGRESS', label: '进行中' },
                { value: 'COMPLETED', label: '已完成' },
              ]} />
            </Form.Item>
          )}
        </Form>
      </Modal>

      <Drawer
        title={`计划详情 · ${detail?.planCode} ${detail?.name}`}
        open={!!detail} onClose={() => setDetail(null)} width={760}
      >
        {detail && (
          <Card size="small" title="本计划需求评分汇总">
            <Table
              rowKey="id" size="small" pagination={false}
              dataSource={detail.requirements}
              scroll={{ x: 'max-content' }}
              columns={[
                {
                  title: '需求编号', dataIndex: 'code', width: 190,
                  ellipsis: { showTitle: true },
                  render: (c: string, r: any) => <a onClick={() => navigate(`/requirements/${r.id}`)}>{c}</a>,
                },
                { title: '需求名称', dataIndex: 'title', width: 240, ellipsis: { showTitle: true } },
                { title: '总分', dataIndex: 'totalScore', width: 90, render: (v: number) => v ?? '-' },
                { title: 'P0 未闭环', dataIndex: 'p0Unclosed', width: 100 },
                { title: 'P1 未闭环', dataIndex: 'p1Unclosed', width: 100 },
                {
                  title: '结论', dataIndex: 'decision', width: 110,
                  render: (d: string, r: any) => <DecisionTag decision={d} label={r.decisionLabel} />,
                },
                { title: '状态', dataIndex: 'statusLabel', width: 120, render: (s: string) => <Tag>{s}</Tag> },
              ]}
            />
          </Card>
        )}
      </Drawer>
    </div>
  );
}
