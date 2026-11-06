import React, { useEffect, useState } from 'react';
import {
  Button, Card, Form, Input, Modal, Popconfirm, Space, Switch, Table, Tabs, Tag, Upload, message,
} from 'antd';
import { DeleteOutlined, StarFilled, StarOutlined, UploadOutlined } from '@ant-design/icons';
import { templateApi } from '../api';

const TYPES = [
  { key: 'REQ_SPEC', label: '需求说明书模板' },
  { key: 'SRS', label: '需求规格说明书模板（需规模板）' },
];

/** 模板管理（仅平台管理员）：两类分页签上传 / 设默认 / 启停 / 删除。 */
export default function TemplateManage() {
  const [tab, setTab] = useState('REQ_SPEC');
  const [list, setList] = useState<any[]>([]);
  const [uploadOpen, setUploadOpen] = useState(false);
  const [form] = Form.useForm();

  const load = async () => {
    const resp = await templateApi.list(tab);
    setList(resp.data.data || []);
  };

  useEffect(() => {
    load().catch(() => undefined);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tab]);

  const columns: any[] = [
    { title: '模板名称', dataIndex: 'name', width: 240, ellipsis: { showTitle: true } },
    {
      title: '占位符', dataIndex: 'placeholders', width: 320, ellipsis: { showTitle: true },
      render: (p: string) => {
        try {
          const arr = JSON.parse(p || '[]');
          return arr.length ? arr.map((k: string) => <Tag key={k} style={{ fontSize: 11 }}>{'${' + k + '}'}</Tag>) : '-';
        } catch {
          return '-';
        }
      },
    },
    {
      title: '默认', dataIndex: 'defaultFlag', width: 80,
      render: (d: boolean, r: any) => d
        ? <StarFilled style={{ color: '#faad14' }} />
        : (
          <StarOutlined
            style={{ cursor: 'pointer', color: '#b3c0cf' }}
            onClick={async () => { await templateApi.setDefault(r.id); message.success('已设为默认'); load(); }}
          />
        ),
    },
    {
      title: '启用', dataIndex: 'active', width: 80,
      render: (a: boolean, r: any) => (
        <Switch size="small" checked={a} onChange={async (v) => { await templateApi.setStatus(r.id, v); load(); }} />
      ),
    },
    {
      title: '操作', width: 90,
      render: (_: any, r: any) => (
        <Popconfirm title="删除该模板？" onConfirm={async () => {
          try {
            await templateApi.remove(r.id);
            message.success('已删除');
            load();
          } catch { /* 默认模板拒绝 */ }
        }}>
          <Button type="link" size="small" danger icon={<DeleteOutlined />} />
        </Popconfirm>
      ),
    },
  ];

  return (
    <div className="page-card">
      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 12 }}>
        <div>
          <div className="page-title">模板管理</div>
          <div className="page-sub">docx 模板占位符约定：{'${key}'}（导出时按键填充；无模板时导出 Markdown）</div>
        </div>
        <Button type="primary" icon={<UploadOutlined />} onClick={() => setUploadOpen(true)}>上传模板</Button>
      </div>
      <Tabs activeKey={tab} onChange={setTab} items={TYPES} />
      {/* 说明条（对齐原型 1981 / 2003 行）：两类模板用途明确区分 */}
      {tab === 'REQ_SPEC' ? (
        <div className="alert-blue-note">
          上传类型已明确标注为<b>「需求说明书模板」</b>（.docx / .md），用于需求上传时的规范结构校验与解析引导；有模板按模板、无模板使用内置默认，避免与需规模板混淆。
        </div>
      ) : (
        <div className="alert-blue-note">
          上传类型已明确标注为<b>「需求规格说明书模板」</b>（.docx 占位符模板），用于需规生成与导出；已上传模板 → 按模板样式导出 Word，未上传模板 → 导出 Markdown，避免与需求说明书模板混淆。
        </div>
      )}
      <Table rowKey="id" columns={columns} dataSource={list} pagination={false} scroll={{ x: 'max-content' }} />

      <Modal
        title={`上传${TYPES.find((t) => t.key === tab)?.label}`}
        open={uploadOpen} onCancel={() => setUploadOpen(false)} onOk={() => form.submit()} destroyOnClose
      >
        <Form
          form={form} layout="vertical"
          onFinish={async (values) => {
            const file = values.file?.fileList?.[0]?.originFileObj || values.file?.[0]?.originFileObj;
            if (!file) {
              message.warning('请选择模板文件');
              return;
            }
            await templateApi.upload(tab, values.name || '', file);
            message.success('模板已上传');
            setUploadOpen(false);
            form.resetFields();
            load();
          }}
        >
          <Form.Item name="name" label="模板名称（留空取文件名）">
            <Input />
          </Form.Item>
          <Form.Item name="file" label="模板文件（.docx / .md）" rules={[{ required: true, message: '请上传模板文件' }]}>
            <Upload.Dragger beforeUpload={() => false} maxCount={1} accept=".docx,.md">
              <p className="ant-upload-drag-icon"><UploadOutlined /></p>
              <p className="ant-upload-text">点击或拖拽模板文件到此上传</p>
              <p className="ant-upload-hint">docx 中使用 {'${title}'}、{'${content}'} 等占位符</p>
            </Upload.Dragger>
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
