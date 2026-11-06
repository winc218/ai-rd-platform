import React, { useEffect, useMemo, useState } from 'react';
import {
  Alert, Button, Card, Empty, Input, Modal, Space, Table, Tag, Tree, message,
} from 'antd';
import {
  ArrowLeftOutlined, CloseOutlined, ExportOutlined, PlusOutlined, SearchOutlined,
} from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import { releaseApi } from '../api';
import { usePermission } from '../stores/auth';

/** 候选树节点（后端 selectable-tree 返回结构：需求 → 特性 → 故事）。 */
interface CandidateNode {
  key: string;
  type: string;
  id: number;
  /** 形如「REQ-2026-001 需求标题」，code 为其中第一段。 */
  name: string;
  selectable?: boolean;
  disabledReason?: string | null;
  children?: CandidateNode[];
}

/** 取出节点编号（name 的第一段，如 REQ-xxx / F-xxx / US-xxx）。 */
function nodeCode(name: string): string {
  const parts = (name || '').trim().split(/\s+/);
  return parts.length > 0 ? parts[0] : '';
}

/** 命中判定：编号与标题都参与，大小写不敏感、子串匹配。 */
function hitNode(node: CandidateNode, lowerKeyword: string): boolean {
  const name = (node.name || '').toLowerCase();
  return name.includes(lowerKeyword) || nodeCode(node.name).toLowerCase().includes(lowerKeyword);
}

/**
 * 关键词过滤（保留祖先链）。
 *
 * <p>作用范围严格限定在入参 nodes（后端已过滤掉「已加入」的对象），因此检索绝不会把已加入项搜出来。
 * 命中父节点 → 保留其完整子树；仅子孙命中 → 只保留命中的子孙路径，祖先仍在，
 * 保证树不会断掉、能看到「需求 → 特性 → 故事」的完整路径。</p>
 */
export function filterTree(nodes: CandidateNode[], keyword: string): CandidateNode[] {
  const lower = keyword.trim().toLowerCase();
  if (!lower) {
    return nodes;
  }
  const walk = (list: CandidateNode[]): CandidateNode[] => {
    const kept: CandidateNode[] = [];
    for (const node of list) {
      if (hitNode(node, lower)) {
        kept.push(node); // 命中父节点：整棵（已过滤的）子树一起保留
        continue;
      }
      const hitChildren = walk(node.children || []);
      if (hitChildren.length > 0) {
        kept.push({ ...node, children: hitChildren }); // 仅子孙命中：保留祖先链接点
      }
    }
    return kept;
  };
  return walk(nodes);
}

/** 命中节点的祖先 key 集合（用于搜索时自动展开命中路径；命中父节点自身也展开）。 */
export function collectMatchKeys(nodes: CandidateNode[], keyword: string): React.Key[] {
  const lower = keyword.trim().toLowerCase();
  if (!lower) {
    return [];
  }
  const keys = new Set<React.Key>();
  const walk = (list: CandidateNode[], ancestors: React.Key[]): void => {
    for (const node of list) {
      if (hitNode(node, lower)) {
        ancestors.forEach((key) => keys.add(key));
        if ((node.children || []).length > 0) {
          keys.add(node.key);
        }
      }
      walk(node.children || [], [...ancestors, node.key]);
    }
  };
  walk(nodes, []);
  return Array.from(keys);
}

/** 全部父节点的 key（「全部展开」用；叶子无需展开）。 */
export function collectAllKeys(nodes: CandidateNode[]): React.Key[] {
  const keys: React.Key[] = [];
  const walk = (list: CandidateNode[]): void => {
    for (const node of list) {
      if ((node.children || []).length > 0) {
        keys.push(node.key);
        walk(node.children || []);
      }
    }
  };
  walk(nodes);
  return keys;
}

/** 投产计划详情：三层级清单（特性成块）+ 加入投产项（级联勾选）+ 逐项 × 移除 + 双版本 HTML 导出。 */
export default function ReleasePlanDetail() {
  const { id } = useParams();
  const planId = Number(id);
  const [detail, setDetail] = useState<any>(null);
  const [addOpen, setAddOpen] = useState(false);
  const [treeData, setTreeData] = useState<CandidateNode[]>([]);
  const [checkedKeys, setCheckedKeys] = useState<React.Key[]>([]);
  const [expandedKeys, setExpandedKeys] = useState<React.Key[]>([]);
  const [keyword, setKeyword] = useState('');
  const [exportResult, setExportResult] = useState<any>(null);
  const navigate = useNavigate();
  const canItem = usePermission('release:item');
  const canExport = usePermission('release:export-html');

  const load = async () => {
    const resp = await releaseApi.detail(planId);
    setDetail(resp.data.data);
  };

  useEffect(() => {
    load().catch(() => undefined);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [planId]);

  // 搜索在「后端已过滤（未加入）」的候选树上做，不额外请求接口
  const filteredTree = useMemo(() => filterTree(treeData, keyword), [treeData, keyword]);
  const treeNodes = useMemo(() => filteredTree.map((node) => toTreeNode(node)), [filteredTree]);

  // 搜索时自动展开命中路径；清空搜索框恢复折叠态（展开/折叠只影响展示，不动 checkedKeys）
  useEffect(() => {
    if (!addOpen) {
      return;
    }
    setExpandedKeys(keyword.trim() ? collectMatchKeys(treeData, keyword) : []);
  }, [addOpen, keyword, treeData]);

  const openAddModal = async () => {
    const resp = await releaseApi.selectableTree(planId);
    setTreeData(resp.data.data || []);
    setCheckedKeys([]);
    setKeyword('');
    setExpandedKeys([]); // 每次打开都回到「全部折叠」初始态
    setAddOpen(true);
  };

  const doAdd = async () => {
    // 级联勾选：仅提交被显式勾选的父层级（需求/特性/故事三类节点都可能是顶层勾选）
    const keys = checkedKeys.filter((k) => String(k).includes('-'));
    for (const key of keys) {
      const [type, rawId] = String(key).split('-');
      try {
        await releaseApi.addItem(planId, type, Number(rawId));
      } catch (e: any) {
        // 单个失败不阻断其余（如已在清单中）
      }
    }
    message.success('投产项已加入（按层级自动带全下级）');
    setAddOpen(false);
    load();
  };

  const doExport = async (mode?: string) => {
    const resp = await releaseApi.exportHtml(planId, mode);
    setExportResult(resp.data.data);
  };

  const doRemove = async (itemId: number) => {
    await releaseApi.removeItem(planId, itemId);
    message.success('已移除该投产项（不影响其余层级项）');
    load();
  };

  if (!detail) {
    return <div style={{ padding: 40, textAlign: 'center' }}>加载中…</div>;
  }
  const plan = detail.plan;
  const items = detail.items || [];
  const editable = ['DRAFT', 'PENDING_CONFIRM'].includes(plan.status);

  return (
    <div className="page-card">
      <Space style={{ marginBottom: 12, justifyContent: 'space-between', width: '100%' }}>
        <Space>
          <Button icon={<ArrowLeftOutlined />} type="text" onClick={() => navigate('/release')} />
          <span className="page-title" style={{ margin: 0 }}>{plan.name}</span>
          <Tag color="blue">{plan.releaseCode}</Tag>
          <Tag>{plan.statusLabel}</Tag>
          <Tag color={plan.exportMode === 'dev' ? 'geekblue' : 'purple'}>
            导出：{plan.exportMode === 'dev' ? '开发确认版' : '业务确认版'}
          </Tag>
        </Space>
        <Space>
          {canItem && editable && (
            <Button type="primary" icon={<PlusOutlined />} onClick={openAddModal}>加入投产项</Button>
          )}
          {canExport && (
            <Button icon={<ExportOutlined />} onClick={() => doExport()}>导出为 HTML</Button>
          )}
        </Space>
      </Space>
      {!editable && (
        <Alert type="info" style={{ marginBottom: 12 }} showIcon
          message={`计划已「${plan.statusLabel}」，投产项已锁定（仅可查看与导出）`} />
      )}

      {/* 三层级清单（需求 → 特性成块 → 故事） */}
      {items.length === 0 ? (
        <Alert type="info" message="投产清单为空" description="点击右上角「加入投产项」，按需求/特性/故事三层级加入（仅 8 阶段全部通过的对象可加入）。" />
      ) : (
        items.map((req: any) => (
          <Card
            key={req.id} size="small" style={{ marginBottom: 14 }}
            title={
              <span className="release-node">
                {req.itemName}
                {canItem && editable && (
                  <CloseOutlined className="release-item-remove" onClick={() => doRemove(req.id)} />
                )}
              </span>
            }
          >
            {(req.children || []).map((feature: any) => (
              <div className="release-feature-block" key={feature.id}>
                <div className="release-feature-head release-node">
                  <span>
                    {feature.itemName}
                    {canItem && editable && (
                      <CloseOutlined className="release-item-remove" onClick={() => doRemove(feature.id)} />
                    )}
                  </span>
                  <span style={{ fontWeight: 400, fontSize: 12, color: '#5d7894' }}>
                    特性牵头人：{feature.leaderName || '未指派'}
                  </span>
                </div>
                <Table
                  rowKey="id" size="small" pagination={false} showHeader={false}
                  dataSource={feature.children || []}
                  scroll={{ x: 'max-content' }}
                  // 故事是叶子数据：显式关闭展开列，即使后端将来又带回 children 也不出无效「+」图标
                  expandable={{ showExpandColumn: false }}
                  columns={[
                    {
                      title: '故事', dataIndex: 'itemName', width: 320,
                      ellipsis: { showTitle: true },
                      render: (name: string, s: any) => (
                        <span className="release-node">
                          {name}
                          {canItem && editable && (
                            <CloseOutlined className="release-item-remove" onClick={() => doRemove(s.id)} />
                          )}
                        </span>
                      ),
                    },
                    {
                      title: '指派人', dataIndex: 'leaderName', width: 120,
                      render: (n: string) => n || '未指派',
                    },
                  ]}
                />
              </div>
            ))}
          </Card>
        ))
      )}

      {/* 加入投产项（三层级勾选 + 级联 + 已加入项隐藏 + 全文检索 + 折叠控制） */}
      <Modal
        title="加入投产项"
        open={addOpen} onCancel={() => setAddOpen(false)} onOk={doAdd}
        width={900} style={{ maxWidth: '92vw' }} okText="加入"
      >
        <Alert
          type="info" style={{ marginBottom: 8 }} showIcon
          message="三层级勾选：勾选需求/特性会自动带出其下全部可加入故事；已加入本计划、已加入其他计划的对象不再出现在候选中。"
        />
        <Space style={{ width: '100%', justifyContent: 'space-between', marginBottom: 8 }}>
          <Input
            allowClear
            prefix={<SearchOutlined />}
            placeholder="搜索需求 / 特性 / 故事编号或标题"
            value={keyword}
            onChange={(e) => setKeyword(e.target.value)}
            style={{ width: 380 }}
          />
          <Space size={8}>
            <Button size="small" onClick={() => setExpandedKeys(collectAllKeys(filteredTree))}>
              全部展开
            </Button>
            <Button size="small" onClick={() => setExpandedKeys([])}>全部折叠</Button>
          </Space>
        </Space>
        {/* 纵向滚动收敛在容器内，弹窗不再被长树撑高 */}
        <div style={{ maxHeight: 480, overflow: 'auto' }}>
          {filteredTree.length === 0 ? (
            <Empty
              image={Empty.PRESENTED_IMAGE_SIMPLE}
              style={{ padding: '32px 0' }}
              description={treeData.length === 0 ? '暂无可加入的投产项' : '未找到匹配项'}
            />
          ) : (
            <Tree
              checkable
              blockNode
              expandedKeys={expandedKeys}
              onExpand={(keys) => setExpandedKeys(keys as React.Key[])}
              treeData={treeNodes}
              checkedKeys={checkedKeys}
              onCheck={(keys) => setCheckedKeys(keys as React.Key[])}
            />
          )}
        </div>
      </Modal>

      {/* 导出结果预览 */}
      <Modal
        title={`投产清单 HTML — ${exportResult?.modeLabel || ''}（v${exportResult?.version || 1}）`}
        open={!!exportResult} onCancel={() => setExportResult(null)} width={960}
        footer={
          <Button
            onClick={() => {
              const blob = new Blob([exportResult.html], { type: 'text/html;charset=utf-8' });
              const url = URL.createObjectURL(blob);
              const a = document.createElement('a');
              a.href = url;
              a.download = `${plan.releaseCode}-${exportResult.mode}.html`;
              a.click();
              URL.revokeObjectURL(url);
            }}
          >
            下载 HTML
          </Button>
        }
      >
        {exportResult && (
          <iframe
            title="preview"
            srcDoc={exportResult.html}
            style={{ width: '100%', height: 560, border: '1px solid #eef1f6', borderRadius: 6 }}
          />
        )}
      </Modal>
    </div>
  );
}

/** 树节点的三个业务层级（后端 selectableTree 口径）。 */
type NodeLayer = 'REQUIREMENT' | 'FEATURE' | 'USER_STORY';

/** 编号使用等宽字体，让三层级的编号在视觉上对齐成一列。 */
const MONO_FONT =
  'ui-monospace, SFMono-Regular, "SF Mono", Menlo, Consolas, "Liberation Mono", monospace';

/** 单层级的视觉取值（字号 / 字重 / 颜色 / 底色 / 边框 / 内边距）。 */
interface LayerStyle {
  /** 标题字号 */
  fontSize: number;
  /** 标题字重 */
  fontWeight: number;
  /** 标题文字色 */
  color: string;
  /** 编号（弱化小字）颜色 */
  codeColor: string;
  /** 底色块（需求层） */
  background?: string;
  borderRadius?: number;
  paddingTop?: number;
  paddingRight?: number;
  paddingBottom?: number;
  paddingLeft?: number;
  /** 需求之间的分隔线 */
  borderBottom?: string;
  /** 需求块之间的留白，进一步强调边界 */
  marginBottom?: number;
  /** 特性层左侧竖色条（暗示从属关系） */
  borderLeft?: string;
}

/**
 * 三层级视觉层次表：需求最重 → 特性中等 → 故事最轻。
 *
 * <p>需求层用深墨蓝 + 600 字重 + 浅底色块 + 底部分隔线，成为可辨识的「一条需求」；
 * 特性层降为蓝灰 + 500 字重 + 3px 竖色条；故事层回到常规正文色 400 字重。</p>
 */
const LAYER_STYLES: Record<NodeLayer, LayerStyle> = {
  REQUIREMENT: {
    fontSize: 14,
    fontWeight: 600,
    color: '#16324f',
    codeColor: '#7f95ab',
    background: '#f2f6fb',
    borderRadius: 4,
    paddingTop: 4,
    paddingRight: 8,
    paddingBottom: 4,
    paddingLeft: 8,
    borderBottom: '1px solid #dbe4ef',
    marginBottom: 6,
  },
  FEATURE: {
    fontSize: 13,
    fontWeight: 500,
    color: '#2f5d8a',
    codeColor: '#8fa3b8',
    paddingTop: 2,
    paddingBottom: 2,
    paddingLeft: 8,
    borderLeft: '3px solid #a8c0da',
  },
  USER_STORY: {
    fontSize: 13,
    fontWeight: 400,
    color: '#4a5b6b',
    codeColor: '#a9b8c6',
    paddingTop: 2,
    paddingBottom: 2,
    paddingLeft: 0,
  },
};

/** 未知 type 时退到最轻层级兜底，样式不会被污染。 */
const FALLBACK_LAYER: NodeLayer = 'USER_STORY';

/** 取节点所属视觉层级（type 不在已知三档时用 FALLBACK_LAYER）。 */
function layerOf(node: CandidateNode): NodeLayer {
  const type = (node.type || '') as NodeLayer;
  return type in LAYER_STYLES ? type : FALLBACK_LAYER;
}

/**
 * 转 AntD Tree 节点：三层级视觉分层（颜色 / 字重 / 分隔），标题单行不换行、超长省略
 * （原生 title 供 hover 查看全名）；不可选节点禁用勾选框（隐藏口径下已不会出现，保留兜底）。
 *
 * <p>name 形如「REQ-PLAN2026001-005 手机银行消息推送中心」：第一段编号用弱化等宽小字单独渲染，
 * 其余作为标题；flex 布局下标题 span 必须 minWidth: 0，否则省略号失效。</p>
 */
function toTreeNode(node: CandidateNode): any {
  const children = node.children || [];
  const layer = layerOf(node);
  const style = LAYER_STYLES[layer];
  const code = nodeCode(node.name);
  // 编号已单独渲染，标题部分去掉冗余的编号前缀，避免重复
  const titleText = code ? node.name.slice(code.length).trim() : node.name;
  return {
    key: node.key,
    title: (
      <span
        title={node.name}
        style={{
          display: 'flex',
          alignItems: 'center',
          gap: 6,
          boxSizing: 'border-box',
          minWidth: 0,
          maxWidth: '100%',
          lineHeight: '20px',
          fontSize: style.fontSize,
          fontWeight: style.fontWeight,
          color: style.color,
          background: style.background,
          borderRadius: style.borderRadius,
          borderBottom: style.borderBottom,
          borderLeft: style.borderLeft,
          marginBottom: style.marginBottom,
          padding: `${style.paddingTop ?? 0}px ${style.paddingRight ?? 0}px ${style.paddingBottom ?? 0}px ${style.paddingLeft ?? 0}px`,
          whiteSpace: 'nowrap',
          overflow: 'hidden',
          textOverflow: 'ellipsis',
        }}
      >
        {code !== '' && (
          <span
            style={{
              flex: '0 0 auto',
              fontFamily: MONO_FONT,
              fontSize: 12,
              fontWeight: 400,
              color: style.codeColor,
            }}
          >
            {code}
          </span>
        )}
        <span
          style={{
            flex: '1 1 auto',
            minWidth: 0,
            overflow: 'hidden',
            whiteSpace: 'nowrap',
            textOverflow: 'ellipsis',
          }}
        >
          {titleText}
        </span>
        {layer === 'FEATURE' && (
          <span
            style={{
              flex: '0 0 auto',
              fontSize: 12,
              fontWeight: 400,
              lineHeight: '18px',
              padding: '0 6px',
              borderRadius: 9,
              background: '#f4f7fb',
              color: '#8fa3b8',
            }}
          >
            {children.length} 个故事
          </span>
        )}
      </span>
    ),
    disableCheckbox: node.selectable === false,
    isLeaf: children.length === 0,
    ...(children.length > 0 ? { children: children.map((child) => toTreeNode(child)) } : {}),
  };
}
