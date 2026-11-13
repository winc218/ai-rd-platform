import React, { useEffect, useRef, useState } from 'react';
import { Avatar, Breadcrumb, Dropdown, Input, Tag } from 'antd';
import { LogoutOutlined, SearchOutlined, UserOutlined } from '@ant-design/icons';
import { useLocation, useNavigate } from 'react-router-dom';
import { requirementApi } from '../api';
import { StatusTag } from '../components/Common';
import AiModeBadge from '../components/AiModeBadge';
import { useAiMode } from '../hooks/useAiMode';
import type { UserInfo } from '../stores/auth';

const ROLE_LABELS: Record<string, string> = {
  PLATFORM_ADMIN: '平台管理员',
  REQ_MANAGER: '需求管理员',
  DEVELOPER: '开发人员',
  QA: 'QA',
  BUSINESS_OWNER: '业务需求提出人',
};

/** 一级路径 → 面包屑文案（无后端接口，纯前端映射，ARCH §2.4）。 */
const SEGMENT_LABEL: Record<string, string> = {
  todos: '我的待办',
  requirements: '需求管理',
  'submit-test': '提测管理',
  testsubmit: '提测管理',
  plans: '需求计划',
  sprints: '迭代管理',
  release: '投产计划',
  'skill-manage': 'Skill 管理',
  skills: 'Skill 管理',
  'template-manage': '模板管理',
  templates: '模板管理',
  repos: '仓库管理',
  'codegen-config': '代码生成配置',
  'system-manage': '系统管理',
  system: '系统管理',
  'my-git-credential': '我的 Git 凭据',
};

/** 系统管理页签文案。 */
const SYSTEM_TAB_LABEL: Record<string, string> = {
  users: '用户管理',
  roles: '角色管理',
  model: 'AI 模型配置',
  audit: '审计日志',
  codegen: '代码生成配置',
  datapurge: '数据维护',
  dbstatus: '数据库状态',
};

/**
 * 面包屑：由 `location.pathname` 映射，不新增接口（ARCH §2.4）。
 *
 * @param pathname 当前路径
 * @returns 面包屑层级（最后一项为当前页）
 */
function breadcrumbOf(pathname: string, reqCode?: string): string[] {
  const segs = pathname.split('/').filter(Boolean);
  if (segs.length === 0) {
    return ['我的待办'];
  }
  const root = SEGMENT_LABEL[segs[0]] || segs[0];
  if (segs[0] === 'requirements' && segs[1]) {
    const detail: string[] = [root, reqCode || '需求详情'];
    if (segs[2] === 'delivery-setting') {
      detail.push('仓库与交付设定');
    }
    return detail;
  }
  if ((segs[0] === 'system-manage' || segs[0] === 'system') && segs[1]) {
    return [root, SYSTEM_TAB_LABEL[segs[1]] || segs[1]];
  }
  return [root];
}

/**
 * 顶栏：面包屑 + 全局搜索 + 用户菜单（ARCH §2.4）。
 *
 * <p>全局搜索 250ms 防抖调用 `GET /requirements/search`（silent，失败不弹英文），
 * 下拉展示编号+标题+状态，支持 ↑↓ 选择、Enter 跳转、Esc 关闭。</p>
 */
export default function TopBar({ user, onLogout }: { user: UserInfo | null; onLogout: () => void }) {
  const location = useLocation();
  const navigate = useNavigate();
  const [keyword, setKeyword] = useState('');
  const [open, setOpen] = useState(false);
  const [items, setItems] = useState<any[]>([]);
  const [activeIdx, setActiveIdx] = useState(0);
  const timerRef = useRef<number | undefined>(undefined);
  const panelRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    window.clearTimeout(timerRef.current);
    const kw = keyword.trim();
    if (!kw) {
      setItems([]);
      setOpen(false);
      return undefined;
    }
    timerRef.current = window.setTimeout(async () => {
      try {
        const resp = await requirementApi.search(kw, 8);
        setItems(resp.data?.data || []);
      } catch {
        setItems([]);
      } finally {
        setOpen(true);
        setActiveIdx(0);
      }
    }, 250);
    return () => window.clearTimeout(timerRef.current);
  }, [keyword]);

  useEffect(() => {
    const onClickOutside = (e: MouseEvent) => {
      if (panelRef.current && !panelRef.current.contains(e.target as Node)) {
        setOpen(false);
      }
    };
    document.addEventListener('mousedown', onClickOutside);
    return () => document.removeEventListener('mousedown', onClickOutside);
  }, []);

  const goDetail = (id: number) => {
    setOpen(false);
    setKeyword('');
    navigate(`/requirements/${id}`);
  };

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (!open) {
      return;
    }
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setActiveIdx((i) => Math.min(i + 1, Math.max(items.length - 1, 0)));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      setActiveIdx((i) => Math.max(i - 1, 0));
    } else if (e.key === 'Enter') {
      const hit = items[activeIdx];
      if (hit) {
        e.preventDefault();
        goDetail(hit.id);
      }
    } else if (e.key === 'Escape') {
      setOpen(false);
    }
  };

  const [reqCode, setReqCode] = useState('');

  // v1.2 AI 模式徽标（§5.3）：全站唯一数据源 `GET /ai/runtime-status`。
  // 只认后端下发的 mode / stageSkills[].applied，前端不推断；不可用时整体不渲染（不让顶栏报错）。
  const { badgeMode, mockStageOrders, modelName } = useAiMode(true);

  // 详情页面包屑显示真实需求编号（P2-7）：从路径取 id，静默拉详情，失败退回「需求详情」
  useEffect(() => {
    const m = location.pathname.match(/^\/requirements\/(\d+)/);
    if (!m) {
      setReqCode('');
      return undefined;
    }
    let alive = true;
    requirementApi.detail(Number(m[1]))
      .then((resp) => { if (alive) setReqCode(resp.data?.data?.code || ''); })
      .catch(() => { /* silent：失败显示「需求详情」 */ });
    return () => { alive = false; };
  }, [location.pathname]);

  const crumbs = ['工作台', ...breadcrumbOf(location.pathname, reqCode)];

  return (
    <div className="layout-header" data-testid="topbar">
      <Breadcrumb
        className="topbar-crumb"
        items={crumbs.map((c, i) => ({
          title: i === crumbs.length - 1 ? <span className="crumb-current">{c}</span> : c,
        }))}
      />
      <div className="top-search" ref={panelRef}>
        <Input
          allowClear
          prefix={<SearchOutlined />}
          placeholder="搜索需求编号 / 名称"
          value={keyword}
          onChange={(e) => setKeyword(e.target.value)}
          onKeyDown={onKeyDown}
          onFocus={() => keyword.trim() && setOpen(true)}
          aria-label="搜索需求"
        />
        {open && (
          <div className="top-search-panel" role="listbox" aria-label="需求搜索结果">
            {items.length === 0 ? (
              <div className="top-search-empty">无匹配需求</div>
            ) : items.map((it, i) => (
              <div
                key={it.id}
                role="option"
                aria-selected={i === activeIdx}
                className={`top-search-item${i === activeIdx ? ' active' : ''}`}
                onMouseEnter={() => setActiveIdx(i)}
                onMouseDown={(e) => e.preventDefault()}
                onClick={() => goDetail(it.id)}
              >
                <div className="ts-code">{it.code}</div>
                <div className="ts-title">{it.title}</div>
                <StatusTag status={it.status} label={it.statusLabel} />
              </div>
            ))}
          </div>
        )}
      </div>
      {/* 右侧操作区：AI 模式徽标 + 用户菜单。
          两者包进同一个 flex 容器，保持 `.layout-header` 仍是「面包屑 / 搜索 / 操作区」三段式，
          不改变既有 space-between 布局（v1.1 已验收形态）。 */}
      <div className="topbar-actions">
        {badgeMode && (
          <AiModeBadge mode={badgeMode} mockStageOrders={mockStageOrders} modelName={modelName} />
        )}
        <Dropdown
          menu={{
            items: [{ key: 'logout', icon: <LogoutOutlined />, label: '退出登录', onClick: onLogout }],
          }}
        >
          <div className="topbar-user">
            <Avatar icon={<UserOutlined />} style={{ background: 'var(--aird-primary)' }} />
            <span>{user?.name}</span>
            <Tag color="blue">{ROLE_LABELS[user?.role || ''] || user?.role}</Tag>
          </div>
        </Dropdown>
      </div>
    </div>
  );
}
