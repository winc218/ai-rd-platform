import React, { useEffect, useState } from 'react';
import {
  Button, Card, DatePicker, Form, Input, Modal, Select, Space, Table, Tag, message,
} from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import dayjs from 'dayjs';
import { backlogApi, sprintApi } from '../api';
import { usePermission } from '../stores/auth';
import { tablePagination } from '../components/tablePagination';

/**
 * 迭代管理（对齐 03-交互原型 page-sprints，原型 1696-1745 行）：
 * ① 迭代列表（迭代编号 / 名称 / 起止日期 / 状态 / 本迭代故事数 / 故事点合计 / 操作）；
 * ② 产品 Backlog：所有未加入任何迭代的用户故事（故事名称 / 所属需求 / 所属特性 / 故事点 / AC 状态 / 操作）。
 */
export default function SprintManage() {
  const [list, setList] = useState<any[]>([]);
  const [backlog, setBacklog] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);
  const [backlogLoading, setBacklogLoading] = useState(false);
  const [editOpen, setEditOpen] = useState(false);
  const [editing, setEditing] = useState<any>(null);
  const [assignStory, setAssignStory] = useState<any>(null);
  const [targetSprintId, setTargetSprintId] = useState<number | null>(null);
  const [form] = Form.useForm();
  const navigate = useNavigate();
  const canCreate = usePermission('sprint:create');
  const canEdit = usePermission('sprint:edit');

  const load = async () => {
    setLoading(true);
    try {
      const resp = await sprintApi.list();
      setList(resp.data.data || []);
    } finally {
      setLoading(false);
    }
  };

  const loadBacklog = async () => {
    setBacklogLoading(true);
    try {
      const resp = await backlogApi.list();
      setBacklog(resp.data.data || []);
    } finally {
      setBacklogLoading(false);
    }
  };

  useEffect(() => {
    load().catch(() => undefined);
    loadBacklog().catch(() => undefined);
  }, []);

  // 列对齐原型 1716-1718 行：迭代编号 / 名称 / 起止日期 / 状态 / 本迭代故事数 / 故事点合计 / 操作
  const columns: any[] = [
    { title: '迭代编号', dataIndex: 'code', width: 150, render: (c: string) => <Tag color="blue">{c}</Tag> },
    {
      title: '名称', dataIndex: 'name', width: 240,
      ellipsis: { showTitle: true },
      render: (n: string, r: any) => <a onClick={() => navigate(`/sprints/${r.id}`)}>{n}</a>,
    },
    {
      title: '起止日期', width: 200,
      render: (_: any, r: any) => (
        <span style={{ fontSize: 12.5, color: '#5a6b7f' }}>
          {r.startDate || '-'} ~ {r.endDate || '-'}
        </span>
      ),
    },
    {
      title: '状态', dataIndex: 'status', width: 100,
      render: (s: string, r: any) => (
        <Tag color={s === 'IN_PROGRESS' ? 'processing' : s === 'CLOSED' ? 'default' : 'gold'}>{r.statusLabel}</Tag>
      ),
    },
    {
      title: '本迭代故事数', width: 120,
      render: (_: any, r: any) => `${r.summary?.storyCount ?? 0} 个`,
    },
    {
      title: '故事点合计', width: 110,
      render: (_: any, r: any) => `${r.summary?.totalStoryPoint ?? 0}`,
    },
    {
      title: '操作', width: 140,
      render: (_: any, r: any) => (
        <Space>
          <Button type="link" size="small" onClick={() => navigate(`/sprints/${r.id}`)}>详情</Button>
          {canEdit && (
            <Button
              type="link" size="small"
              onClick={() => {
                setEditing(r);
                form.setFieldsValue({
                  ...r,
                  startDate: r.startDate ? dayjs(r.startDate) : null,
                  endDate: r.endDate ? dayjs(r.endDate) : null,
                });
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

  // 产品 Backlog 列对齐原型 1739-1741 行：故事名称 / 所属需求 / 所属特性 / 故事点 / AC 状态 / 操作
  const backlogColumns: any[] = [
    {
      title: '故事名称', dataIndex: 'storyTitle', width: 260,
      ellipsis: { showTitle: true },
      render: (t: string, r: any) => (
        <div>
          <div style={{ fontWeight: 600 }}>{t || '-'}</div>
          <div style={{ fontSize: 11.5, color: '#8a9bb0' }}>{r.storyCode}</div>
        </div>
      ),
    },
    {
      title: '所属需求', dataIndex: 'requirementCode', width: 220,
      ellipsis: { showTitle: true },
      render: (c: string, r: any) => (
        <span>
          {c || '-'}
          <div style={{ fontSize: 11.5, color: '#8a9bb0' }}>{r.requirementName}</div>
        </span>
      ),
    },
    {
      title: '所属特性', dataIndex: 'featureCode', width: 200,
      ellipsis: { showTitle: true },
      render: (c: string, r: any) => (
        <span>
          {c || '-'}
          <div style={{ fontSize: 11.5, color: '#8a9bb0' }}>{r.featureName}</div>
        </span>
      ),
    },
    {
      title: '故事点', dataIndex: 'storyPoint', width: 90,
      render: (p: number) => (p == null ? '-' : `${p}`),
    },
    {
      title: 'AC 状态', dataIndex: 'acStatus', width: 130,
      render: (s: string, r: any) => (
        <Tag color={r.allClarified ? 'green' : 'orange'}>
          {s || '未澄清确认'}（{r.acClarified ?? 0}/{r.acTotal ?? 0}）
        </Tag>
      ),
    },
    {
      title: '操作', width: 120,
      render: (_: any, r: any) => (
        <Button
          type="link" size="small"
          onClick={() => { setAssignStory(r); setTargetSprintId(null); }}
        >
          加入迭代
        </Button>
      ),
    },
  ];

  return (
    <div className="page-card">
      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 12 }}>
        <div>
          <div className="page-title">迭代管理</div>
          <div className="page-sub">迭代挂在用户故事层 · 仅静态归属展示与会议卡点（不做日常进度跟进，归 CICD）</div>
        </div>
        {canCreate && (
          <Button
            type="primary" icon={<PlusOutlined />}
            onClick={() => { setEditing(null); form.resetFields(); setEditOpen(true); }}
          >
            新建迭代
          </Button>
        )}
      </div>
      {/* 说明条①（对齐原型 1697-1699 行）：迭代维度定位 */}
      <div className="alert-blue-note">
        本页面用于从<b>迭代维度查看需求分布与进展</b>（故事所属需求/特性、当前 8 阶段、故事点、故事状态）；<b>迭代日常过程管理请在行内 CICD 平台进行</b>——本平台只做静态归属展示与会议卡点，不做每日站会、燃尽图、任务拆分。
      </div>
      <Table
        rowKey="id" loading={loading} columns={columns} dataSource={list}
        pagination={tablePagination()} scroll={{ x: 'max-content' }}
      />

      {/* 产品 Backlog（对齐原型 1728-1745 行）：所有未加入任何迭代的用户故事 */}
      <Card
        size="small"
        style={{ marginTop: 16 }}
        title={<span style={{ fontSize: 14, fontWeight: 700 }}>产品 Backlog</span>}
        extra={<span style={{ fontSize: 12, color: '#8a9bb0' }}>所有未加入任何迭代的用户故事 · 可加入迭代</span>}
      >
        <div className="alert-blue-note">
          产品 Backlog 汇总<b>所有尚未规划进任何迭代</b>的用户故事（迭代为故事级归属）；点击「加入迭代」选择目标迭代后将故事纳入迭代。
        </div>
        <Table
          rowKey="storyId"
          size="small"
          loading={backlogLoading}
          columns={backlogColumns}
          dataSource={backlog}
          pagination={tablePagination({
            showTotal: (total, range) => `第 ${range[0]}-${range[1]} 条 / 共 ${total} 条待规划用户故事`,
          })}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: '暂无待规划用户故事（所有故事已进入迭代）' }}
        />
      </Card>

      <Modal
        title={editing ? '编辑迭代' : '新建迭代'}
        open={editOpen} onCancel={() => setEditOpen(false)} onOk={() => form.submit()} destroyOnClose
      >
        <Form
          form={form} layout="vertical"
          onFinish={async (values) => {
            const payload = {
              ...values,
              startDate: values.startDate?.format('YYYY-MM-DD') || null,
              endDate: values.endDate?.format('YYYY-MM-DD') || null,
            };
            if (editing) {
              await sprintApi.update(editing.id, payload);
              message.success('迭代已更新');
            } else {
              await sprintApi.create(payload);
              message.success('迭代已创建');
            }
            setEditOpen(false);
            load();
          }}
        >
          <Form.Item name="code" label="迭代编号（留空自动生成 SPR-{year}-{seq}）">
            <Input placeholder="如 SPR-2026-03" disabled={!!editing} />
          </Form.Item>
          <Form.Item name="name" label="迭代名称" rules={[{ required: true, message: '请输入名称' }]}>
            <Input />
          </Form.Item>
          <Space size="large">
            <Form.Item name="startDate" label="开始日期">
              <DatePicker />
            </Form.Item>
            <Form.Item name="endDate" label="结束日期">
              <DatePicker />
            </Form.Item>
          </Space>
          <Form.Item name="status" label="状态" initialValue="NOT_STARTED">
            <Select options={[
              { value: 'NOT_STARTED', label: '未开始' },
              { value: 'IN_PROGRESS', label: '进行中' },
              { value: 'CLOSED', label: '已结束' },
            ]} />
          </Form.Item>
        </Form>
      </Modal>

      {/* 加入迭代（产品 Backlog → 迭代） */}
      <Modal
        title={`加入迭代 — ${assignStory?.storyCode || ''} ${assignStory?.storyTitle || ''}`}
        open={!!assignStory}
        onCancel={() => setAssignStory(null)}
        onOk={async () => {
          if (!targetSprintId) {
            message.warning('请选择目标迭代');
            return;
          }
          try {
            await sprintApi.assignStories(targetSprintId, [assignStory.storyId]);
            message.success('故事已加入迭代');
            setAssignStory(null);
            load();
            loadBacklog();
          } catch {
            /* 拦截器已提示 */
          }
        }}
        okText="加入"
        destroyOnClose
      >
        <Select
          style={{ width: '100%' }}
          placeholder="选择目标迭代"
          value={targetSprintId}
          onChange={(v) => setTargetSprintId(Number(v))}
          options={list.map((s) => ({ value: s.id, label: `${s.code} ${s.name}` }))}
        />
      </Modal>
    </div>
  );
}
