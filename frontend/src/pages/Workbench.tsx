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

/** 我的待办工作台：按当前登录角色聚合卡点待办。 */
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

  const groups = todos.reduce<Record<string, any[]>>((acc, t) => {
    (acc[t.type] ||= []).push(t);
    return acc;
  }, {});

  return (
    <div>
      <div className="summary-strip">
        <div className="stat">
          <div className="num">{todos.length}</div>
          <div className="label">全部待办</div>
        </div>
        <div className="stat">
          <div className="num">{groups.STAGE_CONFIRM?.length || 0}</div>
          <div className="label">待我确认（4 类人工卡点）</div>
        </div>
        <div className="stat">
          <div className="num">{groups.BLOCK_HANDLE?.length || 0}</div>
          <div className="label">阻断待处置</div>
        </div>
        <div className="stat">
          <div className="num">{groups.SUPPLEMENT?.length || 0}</div>
          <div className="label">打回补充材料</div>
        </div>
        <div className="stat">
          <div className="num">
            {(groups.STAGE_REWORK?.length || 0)
              + (groups.FEATURE_PHASE_REWORK?.length || 0)}
          </div>
          <div className="label">返工中（重做待办）</div>
        </div>
        <div className="stat">
          <div className="num">{groups.STAGE_ESCALATION?.length || 0}</div>
          <div className="label">打回升级需人工</div>
        </div>
      </div>
      <Card
        title={`我的待办（${user?.name} · 按当前角色聚合）`}
        extra={<Button onClick={load} loading={loading}>刷新</Button>}
      >
        {todos.length === 0 ? (
          <Empty description="当前没有待办事项" />
        ) : (
          <List
            loading={loading}
            dataSource={todos}
            renderItem={(item: any) => {
              const meta = TYPE_META[item.type] || TYPE_META.STAGE_CONFIRM;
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
                    avatar={<Badge count={<span style={{ color: meta.color, fontSize: 18 }}>{meta.icon}</span>} />}
                    title={
                      <Space>
                        <Tag color={meta.color}>{meta.label}</Tag>
                        <span>{item.requirementCode} {item.requirementTitle}</span>
                        <Tag>{item.statusLabel}</Tag>
                      </Space>
                    }
                    description={`${item.title} — ${item.description}`}
                  />
                </List.Item>
              );
            }}
          />
        )}
      </Card>
    </div>
  );
}
