import React, { useCallback, useEffect, useState } from 'react';
import {
  Alert, Button, Card, DatePicker, Input, Modal, Space, Tag, message,
} from 'antd';
import { KeyOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import { credentialApi, CREDENTIAL_STATUS_LABEL, GitCredentialTypeValue } from '../../api/credential';

/**
 * 我的 Git 凭据（个人中心 · 牵头人自助绑定个人 GitLab 凭据，路由 /my-git-credential）。
 *
 * <p>对齐 08 增量 PRD §4L.5 / §6.7D、07 增量架构 §21.6 接口 65~67，原型 V5.0 新增页。
 * PAT / OAuth 绑定、密码框显隐切换、<b>脱敏指纹展示（绝不明文回显）</b>、状态（有效/即将过期/失效）、
 * <b>解绑二次确认</b>、有效期与说明（AES-256-GCM 加密存储）。</p>
 */
export default function GitCredentialPanel() {
  const [list, setList] = useState<any[]>([]);
  const [credType, setCredType] = useState<GitCredentialTypeValue>('PAT');
  const [secret, setSecret] = useState('');
  const [expiresAt, setExpiresAt] = useState<any>(null);
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      const resp = await credentialApi.listMine();
      setList(resp.data.data || []);
    } catch {
      setList([]);
    }
  }, []);

  useEffect(() => {
    load();
  }, [load]);

  const statusOf = (c: any): { key: string; label: string; color: string } => {
    if (c.status === 'REVOKED') return { key: 'REVOKED', label: '❌ 已解绑', color: 'default' };
    if (c.status === 'EXPIRED') return { key: 'EXPIRED', label: '❌ 已过期', color: 'red' };
    if (c.status === 'INVALID') return { key: 'INVALID', label: '❌ 无效', color: 'red' };
    if (c.expiresAt && dayjs(c.expiresAt).diff(dayjs(), 'day') <= 7) {
      return { key: 'EXPIRING', label: '⚠️ 即将过期', color: 'orange' };
    }
    return { key: 'ACTIVE', label: CREDENTIAL_STATUS_LABEL.ACTIVE, color: 'green' };
  };

  const doBind = async () => {
    if (!secret.trim()) {
      message.warning('请输入凭据（PAT / OAuth token）');
      return;
    }
    setBusy(true);
    try {
      await credentialApi.bind({
        credentialType: credType,
        secret: secret.trim(),
        scope: 'api, read_repository, write_repository',
        expiresAt: expiresAt ? expiresAt.toISOString() : undefined,
      });
      message.success('凭据已绑定（明文仅提交一次，平台加密存储，绝不明文回显）');
      setSecret('');
      setExpiresAt(null);
      setShow(false);
      await load();
    } catch {
      /* 全局提示 */
    } finally {
      setBusy(false);
    }
  };

  const doVerify = async (id: number) => {
    // 无独立校验接口幂等性要求；此处调用校验（测试推送）
    setBusy(true);
    try {
      await credentialApi.verify(id);
      message.success('凭据校验已通过（测试推送成功）');
      await load();
    } catch {
      /* 全局提示 */
    } finally {
      setBusy(false);
    }
  };

  const doRevoke = (id: number) => {
    // 解绑二次确认
    Modal.confirm({
      title: '解绑该 Git 凭据？',
      content: '解绑后将以本人在本仓库无法推送代码（需重新绑定）；此操作将写入留痕。',
      okText: '确认解绑',
      okButtonProps: { danger: true },
      onOk: () =>
        credentialApi.revoke(id).then(() => {
          message.success('凭据已解绑');
          load();
        }),
    });
  };

  return (
    <div className="page-card">
      <div className="page-title">我的 Git 凭据</div>
      <div className="page-sub">个人中心 · 牵头人自助绑定个人 GitLab 凭据（以本人身份 push，author = committer = 牵头人本人）</div>

      <Alert
        type="info"
        showIcon
        icon={<SafetyCertificateOutlined />}
        style={{ marginBottom: 12 }}
        message={
          <span>
            <b>提交身份主路径（V5.0）：</b>代码提交采用<b>牵头人本人凭据 push</b>——{' '}
            <code>push 账号 = author = committer = 牵头人本人</code>，行内按 committer 统计提交量时牵头人被正常统计，
            <b>天然合规、零机器人账号</b>。请每位牵头人在此<b>自助绑定个人 GitLab 凭据</b>。
          </span>
        }
      />

      <Card size="small" title="已绑定凭据" style={{ marginBottom: 12 }}>
        {list.length === 0 ? (
          <div style={{ color: '#8a9bb0', fontSize: 13, padding: '8px 0' }}>
            尚未绑定 Git 凭据。请在下方选择凭据类型并绑定；绑定时平台以「测试推送」校验可用性。
          </div>
        ) : (
          list.map((c) => {
            const st = statusOf(c);
            return (
              <div className="cred-row" key={c.id}>
                <span className="cr-k">凭据类型</span>
                <Tag color={c.credentialType === 'PAT' ? 'blue' : 'purple'}>
                  {c.credentialType === 'PAT' ? 'PAT 个人访问令牌' : 'OAuth 授权'}
                </Tag>
                <span className="cr-k">凭据指纹</span>
                <span className="cred-fp">{c.fingerprintMasked || '****'}</span>
                <span style={{ fontSize: 11.5, color: '#8a9bb0' }}>脱敏展示 · 绝不明文回显</span>
                <span className="cr-k">作用域</span>
                <code style={{ fontSize: 12 }}>{c.scope || '—'}</code>
                <span className="cr-k">有效期</span>
                <b>{c.expiresAt ? dayjs(c.expiresAt).format('YYYY-MM-DD') : '—'}</b>
                <span className="cr-k">状态</span>
                <Tag color={st.color}>{st.label}</Tag>
                <span className="cr-k">最近校验</span>
                <span style={{ fontSize: 12, color: '#8a9bb0' }}>
                  {c.lastVerifiedAt ? dayjs(c.lastVerifiedAt).format('YYYY-MM-DD HH:mm') : '未校验'}
                </span>
                <Space style={{ marginLeft: 'auto' }}>
                  <Button size="small" loading={busy} onClick={() => doVerify(c.id)}>校验</Button>
                  <Button size="small" danger onClick={() => doRevoke(c.id)}>解绑</Button>
                </Space>
              </div>
            );
          })
        )}
      </Card>

      <Card
        size="small"
        title={<Space><KeyOutlined />绑定 / 重新绑定凭据</Space>}
        extra={<Tag color="blue">AES-256-GCM 加密存储</Tag>}
      >
        <div className="cred-type-tabs">
          <div className={`cred-type-card ${credType === 'PAT' ? 'selected' : ''}`} onClick={() => setCredType('PAT')}>
            <div className="ct-t">🔑 PAT 个人访问令牌</div>
            <div className="ct-d">在 GitLab 创建令牌并粘贴；勾选 api / read_repository / write_repository</div>
          </div>
          <div className={`cred-type-card ${credType === 'OAUTH' ? 'selected' : ''}`} onClick={() => setCredType('OAUTH')}>
            <div className="ct-t">🔐 OAuth 授权</div>
            <div className="ct-d">跳转 GitLab 授权并回调（推荐生产使用，令牌可自动续期）</div>
          </div>
        </div>

        {credType === 'PAT' ? (
          <>
            <div className="fm-row">
              <label>个人访问令牌 Token <span style={{ color: '#cf1322' }}>*</span></label>
              <Input.Password
                value={secret}
                onChange={(e) => setSecret(e.target.value)}
                placeholder="glpat-xxxxxxxxxxxxxxxxxxxx"
                visibilityToggle={{ visible: show, onVisibleChange: setShow }}
                autoComplete="off"
              />
              <div style={{ fontSize: 11.5, color: '#8a9bb0', marginTop: 4 }}>
                在 GitLab「Settings → Access Tokens」创建；平台仅展示<b>脱敏指纹</b>，<b>绝不明文回显</b>。
              </div>
            </div>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
              <div className="fm-row">
                <label>有效期</label>
                <DatePicker style={{ width: '100%' }} value={expiresAt} onChange={setExpiresAt} />
              </div>
              <div className="fm-row">
                <label>作用域 scope</label>
                <Input value="api, read_repository, write_repository" readOnly disabled />
              </div>
            </div>
          </>
        ) : (
          <Alert
            type="info"
            showIcon
            message="OAuth 授权：点击下方按钮跳转 GitLab 授权页并回调；令牌由平台托管并可自动续期（推荐生产使用）。"
            description="演示环境以粘贴 OAuth token 模拟授权回调（后端统一加密托管）。"
          />
        )}

        <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 8 }}>
          <Button onClick={() => { setSecret(''); setExpiresAt(null); }}>重置</Button>
          <Button type="primary" loading={busy} onClick={doBind}>
            {credType === 'PAT' ? '确认绑定' : '前往 GitLab 授权'}
          </Button>
        </div>

        <Alert
          type="warning"
          showIcon
          style={{ marginTop: 12 }}
          message={
            <span>
              <b>说明：</b>凭据由平台加密存储（AES-256-GCM，密钥由服务端持有、不入库也不下发），<b>仅用于以本人身份推送代码</b>
              （以及平台自身只读动作），<b>不用于其他用途</b>；接口与日志<b>绝不明文回显</b>。
            </span>
          }
        />
      </Card>
    </div>
  );
}
