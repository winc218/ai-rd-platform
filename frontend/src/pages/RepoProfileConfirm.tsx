import React, { useCallback, useEffect, useState } from 'react';
import {
  Alert, Button, Card, Col, Descriptions, Empty, Form, Input, Modal, Row, Space, Table, Tag, message,
} from 'antd';
import { ArrowLeftOutlined, DiffOutlined, HistoryOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import { repoApi, repoProfileApi } from '../api/repo';
import { formatTimeSeconds } from '../api/reject';
import { usePermission } from '../stores/auth';

/** 安全解析草稿 JSON。 */
function parseJson(v?: string): any {
  try {
    return JSON.parse(v || '{}');
  } catch {
    return {};
  }
}

/**
 * 仓库档案确认页（PRD §6.2 / §4I.2 / 07 §9.2 接口 12~16）。
 *
 * AI 草拟档案（`RepoProfileDraft`）→ 人工确认固化（`RepoProfile`，`humanConfirmed=true`、
 * `version+1`）；草稿 vs 现有档案 diff；确认权限点 `repo:profile-confirm`；档案版本历史。
 */
export default function RepoProfileConfirm() {
  const { id } = useParams();
  const repoId = Number(id);
  const navigate = useNavigate();
  const canManage = usePermission('repo:manage');
  const canConfirm = usePermission('repo:profile-confirm');

  const [repo, setRepo] = useState<any>(null);
  const [active, setActive] = useState<any>(null);
  const [draft, setDraft] = useState<any>(null);
  const [history, setHistory] = useState<any[]>([]);
  const [busy, setBusy] = useState(false);
  const [editOpen, setEditOpen] = useState(false);
  const [form] = Form.useForm();

  const load = useCallback(async () => {
    const [r, a, d, h] = await Promise.all([
      repoApi.detail(repoId),
      repoProfileApi.active(repoId).catch(() => null),
      repoProfileApi.currentDraft(repoId).catch(() => null),
      repoProfileApi.history(repoId).catch(() => null),
    ]);
    setRepo(r.data.data);
    setActive(a?.data?.data || null);
    setDraft(d?.data?.data || null);
    setHistory(h?.data?.data || []);
  }, [repoId]);

  useEffect(() => {
    load().catch(() => undefined);
  }, [load]);

  const genDraft = async () => {
    setBusy(true);
    try {
      await repoProfileApi.draft(repoId);
      message.success('AI 已生成档案草拟 RepoProfileDraft（status=PENDING）· 请人工编辑后「确认档案」固化');
      load();
    } finally {
      setBusy(false);
    }
  };

  const openEdit = () => {
    const d = parseJson(draft?.draftJson);
    form.setFieldsValue({
      responsibility: d.responsibility || active?.responsibility || '',
      techStack: d.techStack || active?.techStack || '',
      architectureNotes: active?.architectureNotes || '',
    });
    setEditOpen(true);
  };

  const doConfirm = async () => {
    const edited = form.getFieldsValue();
    await repoProfileApi.confirm(repoId, {
      draftId: draft?.id,
      editedContent: {
        responsibility: edited.responsibility,
        techStack: edited.techStack,
        architectureNotes: edited.architectureNotes,
      },
    });
    message.success('档案已确认固化（humanConfirmed=true · version+1）· 已成为推理基线');
    setEditOpen(false);
    load();
  };

  const draftJson = parseJson(draft?.draftJson);
  const draftModules: any[] = draftJson.modules || [];
  const activeModules: any[] = parseJson(active?.moduleSummaryJson)?.modules || [];

  return (
    <div>
      <div className="page-card" style={{ marginBottom: 12 }}>
        <Space align="center">
          <Button icon={<ArrowLeftOutlined />} type="text" onClick={() => navigate(`/repos/${repoId}`)} />
          <span className="page-title" style={{ margin: 0 }}>仓库档案 · {repo?.name || ''}（{repo?.repoKey || ''}）</span>
          {active?.humanConfirmed ? <Tag color="green">已确认基线</Tag> : <Tag color="gold">未建立/待确认</Tag>}
        </Space>
        <div className="page-sub" style={{ marginTop: 8 }}>
          基线规则（决策8 / PRD §4I.2）：AI 只产出 <code>RepoProfileDraft</code>（草拟，status=PENDING）；
          <b>必须人工确认一次</b>后才生成/更新 <code>RepoProfile</code>（humanConfirmed=true、version+1）并固化。
          <b>未确认的档案不参与仓库/模块推测</b>——基线错则下游全错。
        </div>
      </div>

      <Row gutter={12} style={{ marginBottom: 12 }}>
        <Col span={12}>
          <Card
            size="small"
            title={<Space><Tag color="gold">AI 草拟</Tag> RepoProfileDraft{draft ? '（待确认 · PENDING）' : ''}</Space>}
          >
            {draft ? (
              <div style={{ fontSize: 13 }}>
                <div><b>仓库总职责：</b>{draftJson.responsibility || '—'}</div>
                <div style={{ marginTop: 6 }}><b>技术栈：</b>{draftJson.techStack || '—'}</div>
                <div style={{ marginTop: 6 }}><b>模块清单（{draftModules.length}）：</b></div>
                {draftModules.map((m: any, i: number) => (
                  <div key={i} style={{ marginTop: 4, fontSize: 12 }}>
                    · <code>{m.modulePath}</code> — {m.responsibility || m.moduleName || ''}
                  </div>
                ))}
                <div style={{ marginTop: 10, fontSize: 11.5, color: '#8a9bb0' }}>
                  source = AI_DRAFTED · status = {draft.statusLabel || draft.status} · aiModelName = {draft.aiModelName || '—'}
                </div>
              </div>
            ) : (
              <Empty
                style={{ padding: '18px 0' }}
                description="当前无待确认草稿。点击下方「AI 生成档案草拟」触发 AI 分析（读仓库 + 模块清单 + 仓库记忆）。"
              />
            )}
          </Card>
        </Col>
        <Col span={12}>
          <Card size="small" title={<Space><Tag color="green">已确认</Tag> RepoProfile（权威基线）</Space>}>
            {active?.humanConfirmed ? (
              <div style={{ fontSize: 13 }}>
                <div><b>仓库总职责：</b>{active.responsibility || '—'}</div>
                <div style={{ marginTop: 6 }}><b>技术栈：</b>{active.techStack || '—'}</div>
                <div style={{ marginTop: 6 }}><b>模块清单与职责快照：</b>{activeModules.length || repo?.moduleCount || 0} 个模块</div>
                <div style={{ marginTop: 6 }}><b>架构约定/规范：</b>{active.architectureNotes || '—'}</div>
                <div style={{ marginTop: 10, fontSize: 11.5, color: '#8a9bb0' }}>
                  humanConfirmed = <b style={{ color: '#12a150' }}>true</b> · version = v{active.version} ·
                  contentSha256 = {active.contentSha256 ? active.contentSha256.slice(0, 12) : '—'} · 确认人 {active.confirmedByName || '—'}
                </div>
              </div>
            ) : (
              <Empty style={{ padding: '18px 0' }} description={<span>尚未确认任何档案版本，<b>无权威基线</b>，该仓库暂不参与推理。</span>} />
            )}
          </Card>
        </Col>
      </Row>

      <Card size="small" title={<Space><DiffOutlined />档案能力操作</Space>} style={{ marginBottom: 12 }}>
        <Space wrap>
          <Button icon={<ThunderboltOutlined />} loading={busy} disabled={!canManage} onClick={genDraft}>
            AI 生成档案草拟
          </Button>
          <Button icon={<DiffOutlined />} disabled={!canManage || !draft} onClick={openEdit}>
            编辑草稿
          </Button>
          <Button
            type="primary"
            disabled={!canConfirm || !draft}
            onClick={() => {
              if (!draft) {
                message.warning('当前无待确认草稿，请先「AI 生成档案草拟」');
                return;
              }
              openEdit();
            }}
          >
            确认档案（固化基线）
          </Button>
          {!canConfirm && (
            <Tag color="orange">需权限点 repo:profile-confirm 方可确认固化</Tag>
          )}
        </Space>
        <Alert
          type="warning"
          showIcon
          style={{ marginTop: 12 }}
          message={
            <span>
              未确认的档案<b>不参与推理</b>（基线必须人工确认）；确认后写入 <code>humanConfirmed=true</code> 并
              <b> version+1</b>，成为仓库/模块推测的权威依据。
            </span>
          }
        />
      </Card>

      <Card size="small" title={<Space><HistoryOutlined />档案版本历史</Space>}>
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          dataSource={history}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: '暂无历史版本' }}
          columns={[
            { title: '版本', dataIndex: 'version', width: 80, render: (v: number) => <b>v{v}</b> },
            { title: '来源', dataIndex: 'sourceLabel', width: 120, render: (v: string) => <Tag>{v || '—'}</Tag> },
            { title: '总职责', dataIndex: 'responsibility', width: 320, ellipsis: { showTitle: true } },
            { title: '确认人', dataIndex: 'confirmedByName', width: 120, render: (v: string) => v || '—' },
            {
              title: '确认时间', dataIndex: 'confirmedAt', width: 180,
              render: (v: string) => formatTimeSeconds(v),
            },
          ]}
        />
      </Card>

      {/* 编辑草稿 + 确认固化 */}
      <Modal
        title="编辑草稿并确认固化"
        open={editOpen}
        onCancel={() => setEditOpen(false)}
        onOk={doConfirm}
        okText="确认档案（固化基线）"
        okButtonProps={{ disabled: !canConfirm }}
        destroyOnClose
        width={640}
      >
        <Form form={form} layout="vertical">
          <Form.Item name="responsibility" label="仓库总职责">
            <Input.TextArea rows={3} />
          </Form.Item>
          <Form.Item name="techStack" label="技术栈">
            <Input />
          </Form.Item>
          <Form.Item name="architectureNotes" label="架构约定 / 规范">
            <Input.TextArea rows={3} />
          </Form.Item>
        </Form>
        <Descriptions size="small" column={1}>
          <Descriptions.Item label="草稿 draftId">{draft?.id ?? '—'}</Descriptions.Item>
          <Descriptions.Item label="确认后版本">
            {active?.humanConfirmed ? `v${(active.version || 0) + 1}` : 'v1'}
          </Descriptions.Item>
        </Descriptions>
      </Modal>
    </div>
  );
}
