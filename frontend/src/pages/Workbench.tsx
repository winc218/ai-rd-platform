import React, { useEffect, useState } from 'react';
import { Badge, Button, Card, Empty, List, Space, Tag } from 'antd';
import {
  AuditOutlined, BlockOutlined, EditOutlined, ExclamationCircleOutlined, RedoOutlined,
  RightOutlined, RollbackOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { todoApi } from '../api';
import { useAuthStore } from '../stores/auth';

const TYPE_META: Record<string, { icon: React.ReactNode; color: string; label: string }> = {
  STAGE_CONFIRM: { icon: <AuditOutlined />, color: 'gold', label: '卡点确认' },
  BLOCK_HANDLE: { icon: <BlockOutlined />, color: 'red', label: '阻断处置' },
  SUPPLEMENT: { icon: <EditOutlined />, color: 'orange', label: '补充材料' },
  // 打回流程改造（P1-3 / P1-5）：待办重塑后的三类新待办
  STAGE_REWORK: { icon: <RedoOutlined />, color: 'blue', label: '重做中' },
  STAGE_ESCALATION: { icon: <ExclamationCircleOutlined />, color: 'red', label: '打回升级需人工' },
  FEATURE_PHASE_REWORK: { icon: <RollbackOutlined />, color: 'volcano', label: '特性返工' },
};

/** B 分组定义（ARCH §7.3：待我确认 / 阻断处置 / 补充材料 / 返工与升级 / 认领）。 */
const GROUP_DEFS: Array<{ key: string; label: string; color: string; icon: React.ReactNode }> = [
  { key: 'confirm', label: '待我确认', color: 'gold', icon: <AuditOutlined /> },
  { key: 'block', label: '阻断处置', color: 'red', icon: <BlockOutlined /> },
  { key: 'supplement', label: '补充材料', color: 'orange', icon: <EditOutlined /> },
  { key: 'rework', label: '返工与升级', color: 'blue', icon: <RedoOutlined /> },
  { key: 'claim', label: '认领', color: 'purple', icon: <RollbackOutlined /> },
];

/** 待办类型 → B 分组 key（未知类型归入「返工与升级」，不丢待办）。 */
function groupKeyOf(type: string): string {
  switch (type) {
    case 'STAGE_CONFIRM': return 'confirm';
    case 'BLOCK_HANDLE': return 'block';
    case 'SUPPLEMENT': return 'supplement';
    case 'STAGE_REWORK':
    case 'FEATURE_PHASE_REWORK':
    case 'STAGE_ESCALATION': return 'rework';
    default:
      return String(type || '').includes('CLAIM') ? 'claim' : 'rework';
  }
}

/** 我的待办工作台：按卡点类型分组 + 统计条（B 版，数据仍用 GET /todos）。 */
export default function Workbench() {
  const [todos, setTodos] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);
  const user = useAuthStore((s) => s.user);
  const navigate = useNavigate();

  const load = async () => {
    setLoading(true);
    try {
      const resp = await todoApi.list();
      setTodos(resp.data.data || []);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, []);

  const countByGroup = (key: string) => todos.filter((t) => groupKeyOf(t.type) === key).length;

  return (
    <div>
      <div className="page-title">我的待办</div>
      <div className="page-sub">按卡点类型分组 · {user?.name} · 当前角色聚合（数据源 GET /todos）</div>
      <div className="summary-strip">
        <div className="stat">
          <div className="num">{countByGroup('confirm')}</div>
          <div className="label">待我确认</div>
        </div>
        <div className="stat">
          <div className="num">{countByGroup('block')}</div>
          <div className="label">阻断处置</div>
        </div>
        <div className="stat">
          <div className="num">{countByGroup('rework')}</div>
          <div className="label">返工与升级</div>
        </div>
        <div className="stat">
          <div className="num">{todos.length}</div>
          <div className="label">全部待办</div>
        </div>
      </div>
      <div className="wb-body">
        <div className="wb-main">
      {todos.length === 0 ? (
        <Card size="small"><Empty description="当前没有待办事项" /></Card>
      ) : GROUP_DEFS.map((g) => {
        const items = todos.filter((t) => groupKeyOf(t.type) === g.key);
        if (items.length === 0) {
          return null;
        }
        return (
          <Card
            size="small"
            key={g.key}
            style={{ marginBottom: 12 }}
            title={(
              <Space>
                <Tag color={g.color}>{g.label}</Tag>
                <span style={{ fontSize: 12, color: 'var(--aird-text-secondary)' }}>{items.length} 项</span>
              </Space>
            )}
          >
            <List
              loading={loading}
              dataSource={items}
              renderItem={(item: any) => {
                const meta = TYPE_META[item.type] || { icon: g.icon, color: g.color, label: g.label };
                return (
                  <List.Item
                    actions={[
                      <Button
                        key="go"
                        type="link"
                        icon={<RightOutlined />}
                        onClick={() => navigate(`/requirements/${item.requirementId}`)}
                      >
                        进入处理
                      </Button>,
                    ]}
                  >
                    <List.Item.Meta
                      avatar={<span style={{ color: meta.color, fontSize: 18 }}>{meta.icon}</span>}
                      title={(
                        <Space>
                          <Tag color={meta.color}>{meta.label}</Tag>
                          <span>{item.requirementCode} {item.requirementTitle}</span>
                          <Tag>{item.statusLabel}</Tag>
                        </Space>
                      )}
                      description={`${item.title} — ${item.description}`}
                    />
                  </List.Item>
                );
              }}
            />
          </Card>
        );
      })}
        </div>
        <aside className="wb-side">
          <Card size="small" title="卡点角色">
            <div className="rd-ctx-row"><span>当前账号</span><b>{user?.name || '—'}</b></div>
            <div className="rd-ctx-row"><span>角色</span><span>{({ PLATFORM_ADMIN: '平台管理员', REQ_MANAGER: '需求管理员', DEVELOPER: '开发人员', QA: 'QA', BUSINESS_OWNER: '业务需求提出人' } as Record<string, string>)[user?.role || ''] || user?.role || '—'}</span></div>
          </Card>
          <Card size="small" title="处理顺序">
            <div style={{ fontSize: 12, color: 'var(--aird-text-secondary)', lineHeight: 1.9 }}>
              阻断处置 → 补充材料 → 返工与升级 → 卡点确认
            </div>
          </Card>
          <Card size="small" title="待办来源">
            <div style={{ fontSize: 12, color: 'var(--aird-text-secondary)', lineHeight: 1.9 }}>
              数据来自 <code>GET /todos</code>，按当前角色聚合；刷新按钮在分组卡内不重复提供，页面切换自动重拉。
            </div>
          </Card>
        </aside>
      </div>
    </div>
  );
}
