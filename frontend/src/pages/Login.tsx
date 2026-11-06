import React, { useState } from 'react';
import { Button, Card, Form, Input, message } from 'antd';
import { LockOutlined, UserOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useAuthStore } from '../stores/auth';

const DEMO_ACCOUNTS = [
  ['admin', '平台管理员'],
  ['reqm', '需求管理员（许清楚）'],
  ['dev', '开发人员（张开发）'],
  ['qa', 'QA（王测试）'],
  ['biz', '业务需求提出人（李业务）'],
];

export default function Login() {
  const [loading, setLoading] = useState(false);
  const login = useAuthStore((s) => s.login);
  const navigate = useNavigate();

  const onFinish = async (values: { username: string; password: string }) => {
    setLoading(true);
    try {
      await login(values.username, values.password);
      message.success('登录成功');
      navigate('/todos', { replace: true });
    } catch {
      // 错误提示由拦截器统一处理
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="login-wrap">
      <Card className="login-card">
        <div className="login-brand">
          <div className="logo">AI</div>
          <div className="t">AI 研发交付平台</div>
          <div className="s">需求端到端 · 内网版 · 私有模型接入</div>
        </div>
        <Form onFinish={onFinish} size="large" initialValues={{ username: 'admin', password: '123456' }}>
          <Form.Item name="username" rules={[{ required: true, message: '请输入账号' }]}>
            <Input prefix={<UserOutlined />} placeholder="账号" />
          </Form.Item>
          <Form.Item name="password" rules={[{ required: true, message: '请输入密码' }]}>
            <Input.Password prefix={<LockOutlined />} placeholder="密码" />
          </Form.Item>
          <Form.Item>
            <Button type="primary" htmlType="submit" block loading={loading}>
              登 录
            </Button>
          </Form.Item>
        </Form>
        <div className="login-accounts">
          演示账号（密码均为 <b>123456</b>）：
          {DEMO_ACCOUNTS.map(([u, label]) => (
            <div key={u}>
              <code>{u}</code> — {label}
            </div>
          ))}
        </div>
      </Card>
    </div>
  );
}
