import React from 'react';
import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom';
import { Spin } from 'antd';
import BasicLayout from './layouts/BasicLayout';
import Login from './pages/Login';
import Workbench from './pages/Workbench';
import RequirementList from './pages/RequirementList';
import RequirementDetail from './pages/RequirementDetail';
import PlanManage from './pages/PlanManage';
import SubmitTestManage from './pages/SubmitTestManage';
import SprintManage from './pages/SprintManage';
import SprintDetail from './pages/SprintDetail';
import ReleasePlanManage from './pages/ReleasePlanManage';
import ReleasePlanDetail from './pages/ReleasePlanDetail';
import SkillManage from './pages/SkillManage';
import TemplateManage from './pages/TemplateManage';
import SystemManage from './pages/SystemManage';
import RepoManage from './pages/RepoManage';
import RepoDetail from './pages/RepoDetail';
import RepoProfileConfirm from './pages/RepoProfileConfirm';
import DeliverySetting from './pages/DeliverySetting';
import GitCredentialPanel from './pages/system/GitCredentialPanel';
import CodeGenConfigPage from './pages/CodeGenConfigPage';
import Insights from './pages/Insights';
import { useAuthStore } from './stores/auth';

/** 路由守卫：未登录跳登录页。 */
function Protected({ children }: { children: React.ReactElement }) {
  const token = useAuthStore((s) => s.token);
  if (!token) {
    return <Navigate to="/login" replace />;
  }
  return children;
}

/**
 * 权限点守卫（D2）：无指定权限点时不渲染页面，直接回落到 `/todos`。
 *
 * <p>仅用于需要权限点兜底的独立路由（如 `/codegen-config`）。权限接口未返回前渲染居中 loading，
 * 避免把「权限还没加载完」误判成「无权限」而闪跳。</p>
 *
 * @param code 需要的权限点编码，例如 `system:config`
 * @param children 有权限时渲染的页面
 */
function RequirePermission({ code, children }: { code: string; children: React.ReactElement }) {
  const permissionsLoaded = useAuthStore((s) => s.permissionsLoaded);
  const permissions = useAuthStore((s) => s.permissions);
  if (!permissionsLoaded) {
    return (
      <div style={{ display: 'flex', justifyContent: 'center', padding: 80 }}>
        <Spin />
      </div>
    );
  }
  if (!permissions.includes(code)) {
    return <Navigate to="/todos" replace />;
  }
  return children;
}

export default function App() {
  return (
    <BrowserRouter>
      <Routes>
        <Route path="/login" element={<Login />} />
        <Route
          path="/"
          element={
            <Protected>
              <BasicLayout />
            </Protected>
          }
        >
          <Route index element={<Navigate to="/todos" replace />} />
          <Route path="todos" element={<Workbench />} />
          <Route path="requirements" element={<RequirementList />} />
          <Route path="requirements/:id" element={<RequirementDetail />} />
          <Route path="requirements/:id/delivery-setting" element={<DeliverySetting />} />
          <Route path="plans" element={<PlanManage />} />
          <Route path="submit-test" element={<SubmitTestManage />} />
          <Route path="sprints" element={<SprintManage />} />
          <Route path="sprints/:id" element={<SprintDetail />} />
          <Route path="release" element={<ReleasePlanManage />} />
          <Route path="release/:id" element={<ReleasePlanDetail />} />
          <Route path="skill-manage" element={<SkillManage />} />
          <Route path="template-manage" element={<TemplateManage />} />
          {/* 语义化别名路由（与交互原型页面 id 对齐；保留上述历史路径以兼容菜单与旧链接） */}
          <Route path="skills" element={<SkillManage />} />
          <Route path="templates" element={<TemplateManage />} />
          <Route path="testsubmit" element={<SubmitTestManage />} />
          <Route path="repos" element={<RepoManage />} />
          <Route path="repos/:id" element={<RepoDetail />} />
          <Route path="repos/:id/profile" element={<RepoProfileConfirm />} />
          <Route path="my-git-credential" element={<GitCredentialPanel />} />
          {/* 用量与质量看板（v1.4）：只读聚合页，须 `menu:insights` 权限点 */}
          <Route
            path="insights"
            element={
              <RequirePermission code="menu:insights">
                <Insights />
              </RequirePermission>
            }
          />
          {/* 代码生成配置独立入口：须 `system:config` 权限点（D2 修复，无权限回落 /todos） */}
          <Route
            path="codegen-config"
            element={
              <RequirePermission code="system:config">
                <CodeGenConfigPage />
              </RequirePermission>
            }
          />
          <Route path="system-manage/*" element={<SystemManage />} />
          <Route path="system" element={<SystemManage />} />
          <Route path="system/*" element={<SystemManage />} />
        </Route>
        <Route path="*" element={<Navigate to="/todos" replace />} />
      </Routes>
    </BrowserRouter>
  );
}
