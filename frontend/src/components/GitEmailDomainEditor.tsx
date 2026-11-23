import React, { useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Input, Space, Switch, Tag, message } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { identityApi } from '../api/identity';
import {
  DomainEntryError,
  IdentityConfigView,
  effectiveDetail,
  effectiveSummary,
  isWhitelistInactive,
  normalizeDomainEntry,
  saveFailureMessage,
  saveSuccessMessage,
  sourceLabel,
  toEditorRows,
  validateDomainEntries,
} from '../utils/identityDomainConfig';

/**
 * 「Git 邮箱校验」区块：**可编辑的后缀白名单** + 只读的开关。
 *
 * <p><b>为什么要可编辑</b>：白名单原来是 `app.git-identity.allowed-domains`（yml / 环境变量），
 * 内网多一个统一后缀就要改部署脚本 + 重启。后缀是运营数据，不该走发布流程。</p>
 *
 * <p><b>为什么开关仍然只读</b>：`app.git-identity.enforce-domain` 是<b>部署决策</b>（默认关闭），
 * 归属部署配置。给一个「点了却存不住」的开关比不给更糟——那正是「看起来配置好了、其实没存」。
 * 所以这里如实显示生效值，并把要改的键名和「需重启」写在同一行。</p>
 *
 * <p><b>文案只有一份</b>：摘要、来源标签、保存提示全部来自 `utils/identityDomainConfig.ts`，
 * 页面不做就地拼接（同一句话写三遍一定会漂）。</p>
 */
export interface GitEmailDomainEditorProps {
  /** 容器样式（与同页其它卡片对齐）。 */
  style?: React.CSSProperties;
}

export function GitEmailDomainEditor({ style }: GitEmailDomainEditorProps) {
  const [vo, setVo] = useState<IdentityConfigView | null>(null);
  const [rows, setRows] = useState<string[]>(['']);
  const [errors, setErrors] = useState<DomainEntryError[]>([]);
  const [loading, setLoading] = useState<boolean>(false);
  const [saving, setSaving] = useState<boolean>(false);

  /** 拉取当前生效值（来源、开关、时间戳都在里面）。 */
  const load = () => {
    setLoading(true);
    identityApi
      .identityConfig()
      .then((resp: any) => {
        const data: IdentityConfigView | null = resp?.data?.data ?? null;
        setVo(data);
        setRows(toEditorRows(data));
        setErrors([]);
      })
      .catch(() => {
        // 读不到就把「未知」显示出来，不假装成空配置（空配置在这里等于「谁都不许」）
        setVo(null);
      })
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    load();
    // 只在挂载时拉一次：本卡不随其它配置区块联动，避免反复请求
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  /** 未保存的改动（用于「放弃修改」按钮的禁用与提示）。 */
  const dirty = useMemo(() => {
    const current = validateDomainEntries(rows);
    const saved = vo?.allowedDomains || [];
    if (current.ok) {
      return JSON.stringify(current.entries) !== JSON.stringify(saved);
    }
    return rows.some((r) => (r ?? '').trim().length > 0);
  }, [rows, vo]);

  const updateRow = (index: number, value: string) => {
    setRows((prev) => prev.map((item, i) => (i === index ? value : item)));
    // 改了就把那一项的错误清掉，别让红字挂着吓人（保存时会重新校验）
    setErrors((prev) => prev.filter((e) => e.index !== index + 1));
  };

  const addRow = () => setRows((prev) => [...prev, '']);

  const removeRow = (index: number) => {
    setRows((prev) => (prev.length <= 1 ? [''] : prev.filter((_, i) => i !== index)));
    setErrors([]);
  };

  /** 保存：先本地校验（与后端同一套 1 基编号）→ 再 PUT。 */
  const save = () => {
    const result = validateDomainEntries(rows);
    if (!result.ok) {
      setErrors(result.errors);
      message.error(result.errors[0].message);
      return;
    }
    setSaving(true);
    identityApi
      .updateIdentityConfig({ allowedDomains: result.entries })
      .then((resp: any) => {
        const data: IdentityConfigView | null = resp?.data?.data ?? null;
        setVo(data);
        setRows(toEditorRows(data));
        setErrors([]);
        // 口径：说清「已生效」与「存到哪」；开关关着时额外提醒「暂不参与校验」
        message.success(saveSuccessMessage(data));
        if (isWhitelistInactive(data)) {
          message.warning('白名单已保存，但开关未启用——当前不校验邮箱域');
        }
      })
      // 失败提示必须原样透出后端 message：写库失败时那句「本次已生效、重启会回默认」是关键信息
      .catch((err: any) => message.error(saveFailureMessage(err)))
      .finally(() => setSaving(false));
  };

  const reset = () => {
    setRows(toEditorRows(vo));
    setErrors([]);
  };

  /** 某个输入行是否有错（1 基编号）。 */
  const errorOf = (index: number) => errors.find((e) => e.index === index + 1)?.message;

  const updatedText = vo?.updatedAt
    ? `最近保存：${new Date(vo.updatedAt).toLocaleString()}`
      + (vo.updatedBy ? `（操作人 ID ${vo.updatedBy}）` : '')
    : '尚未在界面保存过（当前用的是配置文件默认值）';

  return (
    <Card
      size="small"
      style={style}
      title="Git 邮箱校验（后缀白名单）"
      extra={
        <Space size={8}>
          <Tag>{`来源：${sourceLabel(vo?.allowedDomainsSource)}`}</Tag>
          <Tag color={dirty ? 'orange' : undefined}>{dirty ? '有未保存的改动' : '已保存'}</Tag>
        </Space>
      }
      loading={loading && !vo}
    >
      {/* 开关：只读显示生效值 + 指明配置键与「需重启」 */}
      <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 6 }}>
        <Switch checked={!!vo?.enforceDomain} disabled />
        <span>启用邮箱后缀校验</span>
        <span style={{ color: '#8c8c8c' }}>
          {vo?.enforceDomain ? '（已启用）' : '（未启用 · 默认）'}
          {' '}· 开关属部署配置，改它要改
          <code style={{ margin: '0 4px' }}>{vo?.enforceDomainKey || 'app.git-identity.enforce-domain'}</code>
          并重启；下面的白名单保存后<b>立即生效</b>。
        </span>
      </div>

      {/* 实时生效值：一行摘要 + 一行补充说明（都由 utils 产出，页面不拼） */}
      <Alert
        style={{ marginBottom: 12 }}
        type={vo && vo.enforceDomain && (vo.allowedDomains || []).length === 0 ? 'error'
          : isWhitelistInactive(vo) ? 'warning' : 'info'}
        showIcon
        message={effectiveSummary(vo)}
        description={effectiveDetail(vo) || undefined}
      />

      {/* 后缀多值编辑 */}
      <div style={{ marginBottom: 8 }}>
        {rows.map((row, index) => (
          <div key={index} style={{ marginBottom: 8 }}>
            <Space.Compact style={{ width: '100%' }}>
              <Input
                value={row}
                status={errorOf(index) ? 'error' : undefined}
                placeholder={index === 0 ? 'abc-bank.com（也命中 mail.abc-bank.com）' : 'mail.abc-bank.com'}
                onChange={(e) => updateRow(index, e.target.value)}
                // 失焦时顺手归一化（去 @、转小写），让用户当场看到「存进去到底是什么」
                onBlur={() => updateRow(index, normalizeDomainEntry(row))}
              />
              <Button
                icon={<DeleteOutlined />}
                onClick={() => removeRow(index)}
                title={rows.length <= 1 ? '至少保留一行（空数组表示「启用时不允许任何域」）' : '删除这一项'}
              />
            </Space.Compact>
            {errorOf(index) && (
              <div style={{ color: '#cf1322', fontSize: 12, marginTop: 4 }}>{errorOf(index)}</div>
            )}
          </div>
        ))}
        <Button type="dashed" block icon={<PlusOutlined />} onClick={addRow}>
          新增一项后缀
        </Button>
      </div>

      <div style={{ color: '#8c8c8c', fontSize: 12, marginBottom: 12 }}>{updatedText}</div>

      <Space>
        <Button type="primary" loading={saving} disabled={!dirty} onClick={save}>
          保存后缀白名单
        </Button>
        <Button disabled={!dirty} onClick={reset}>
          放弃修改
        </Button>
        <Button onClick={load} loading={loading}>
          重新读取
        </Button>
      </Space>
    </Card>
  );
}

export default GitEmailDomainEditor;
