import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Alert, Button, Card, Checkbox, Collapse, Descriptions, Input, Modal, Result, Space, Spin, Switch,
  Table, Tag, Typography, message,
} from 'antd';
import {
  CopyOutlined, ExclamationCircleOutlined, ReloadOutlined, UndoOutlined, WarningOutlined,
} from '@ant-design/icons';
import { dataPurgeApi } from '../../api/dataPurge';
import type { PurgeDomainVO, PurgeReceiptVO, PurgeScopeVO, SeedGuardVO } from '../../api/dataPurge';
import { usePermission } from '../../stores/auth';

const { Paragraph, Text } = Typography;

/** 服务端常量：确认短语必须逐字等于该值（此处仅用于前端提示与预校验）。 */
const CONFIRM_PHRASE = '清除数据';

/** 域明细表格列。 */
const TABLE_COLUMNS = [
  { title: '数据表', dataIndex: 'table', width: 260 },
  {
    title: '当前行数',
    dataIndex: 'rows',
    width: 120,
    render: (rows: number, record: { missing?: boolean }) =>
      record.missing ? <Tag color="default">表不存在（按 0 处理）</Tag> : <Text>{rows}</Text>,
  },
];

/** 回执域明细列。 */
const RECEIPT_COLUMNS = [
  { title: '清理域', dataIndex: 'name', width: 200 },
  { title: '编码', dataIndex: 'code', width: 160 },
  { title: '删除行数', dataIndex: 'deletedRows', width: 120 },
];

/**
 * 数据维护面板（系统管理 → 数据维护）。
 *
 * <p><b>不可逆操作</b>：清除试用期产生的业务数据，开始真实使用。设计原则：
 * 范围可选（默认全不勾）、默认开启备份、服务端二次校验、全程审计。</p>
 */
export default function DataPurgePanel() {
  const allowed = usePermission('system:data-purge');

  const [scope, setScope] = useState<PurgeScopeVO | null>(null);
  const [scopeError, setScopeError] = useState<string>('');
  const [loadingScope, setLoadingScope] = useState(false);

  const [selected, setSelected] = useState<string[]>([]);
  const [backup, setBackup] = useState<boolean>(true);
  const [phrase, setPhrase] = useState<string>('');
  const [password, setPassword] = useState<string>('');

  const [previewing, setPreviewing] = useState(false);
  const [running, setRunning] = useState(false);
  const [receipt, setReceipt] = useState<PurgeReceiptVO | null>(null);
  const [executeError, setExecuteError] = useState<string>('');

  const [guard, setGuard] = useState<SeedGuardVO | null>(null);

  /** 拉取各域行数（失败不清空已选，仅提示）。 */
  const loadScope = useCallback(async () => {
    setLoadingScope(true);
    setScopeError('');
    try {
      const resp = await dataPurgeApi.scope();
      setScope((resp?.data?.data ?? null) as PurgeScopeVO | null);
    } catch (e: any) {
      setScope(null);
      setScopeError(e?.response?.data?.message || e?.message || '加载清理范围失败');
    } finally {
      setLoadingScope(false);
    }
  }, []);

  /** 拉取播种封锁状态。 */
  const loadGuard = useCallback(async () => {
    try {
      const resp = await dataPurgeApi.seedGuard();
      setGuard((resp?.data?.data ?? null) as SeedGuardVO | null);
    } catch {
      setGuard(null);
    }
  }, []);

  useEffect(() => {
    loadScope().catch(() => undefined);
    loadGuard().catch(() => undefined);
  }, [loadScope, loadGuard]);

  const domains: PurgeDomainVO[] = useMemo(() => scope?.domains ?? [], [scope]);

  /** 已勾选域的行数合计（用于二次确认弹窗与按钮文案）。 */
  const selectedRows = useMemo(
    () => domains.filter((d) => selected.includes(d.code)).reduce((sum, d) => sum + d.totalRows, 0),
    [domains, selected],
  );

  const canOperate = selected.length > 0 && phrase.length > 0 && password.length > 0 && !running;

  /** 勾选 / 取消勾选单个域（默认全不勾）。 */
  const toggleDomain = (code: string, checked: boolean) => {
    setSelected((prev) => (checked ? [...prev, code] : prev.filter((c) => c !== code)));
  };

  /** 预演：只统计，不删除。 */
  const onPreview = async () => {
    setPreviewing(true);
    setExecuteError('');
    try {
      const resp = await dataPurgeApi.preview(selected);
      const data = (resp?.data?.data ?? {}) as PurgeScopeVO;
      Modal.info({
        title: '预演结果（未删除任何数据）',
        okText: '知道了',
        content: (
          <div>
            <Paragraph>
              将删除 <Text strong>{data.totalDomains ?? 0}</Text> 个域，共{' '}
              <Text strong type="danger">{data.totalRows ?? 0}</Text> 行数据。
            </Paragraph>
            <Paragraph type="secondary" style={{ marginBottom: 0 }}>
              预演只做统计，不会修改数据库；正式执行前仍会要求再次确认。
            </Paragraph>
          </div>
        ),
      });
    } catch (e: any) {
      setExecuteError(e?.response?.data?.message || e?.message || '预演失败');
    } finally {
      setPreviewing(false);
    }
  };

  /** 真正执行清除。 */
  const doExecute = async () => {
    setRunning(true);
    setExecuteError('');
    setReceipt(null);
    try {
      const resp = await dataPurgeApi.execute({
        domains: selected,
        confirmPhrase: phrase,
        password,
        backup,
      });
      setReceipt((resp?.data?.data ?? null) as PurgeReceiptVO | null);
      setPassword('');
      setPhrase('');
      setSelected([]);
      message.success('数据清除完成');
      await loadScope();
      await loadGuard();
    } catch (e: any) {
      // 后端 message 原文展示，不吞异常（全局拦截器已提示一次，这里保留详情供回执区查阅）
      setExecuteError(e?.response?.data?.message || e?.message || '执行失败');
    } finally {
      setRunning(false);
    }
  };

  /** 执行前二次确认。 */
  const onExecute = () => {
    if (phrase !== CONFIRM_PHRASE) {
      message.error(`确认短语不正确，请输入「${CONFIRM_PHRASE}」四个字`);
      return;
    }
    if (!password) {
      message.error('请输入当前账号的登录密码');
      return;
    }
    Modal.confirm({
      title: `将永久删除 ${selectedRows} 行数据`,
      icon: <ExclamationCircleOutlined />,
      content: backup ? (
        <div>
          <Paragraph>
            已开启执行前备份：删除前会把所选域的数据导出为 JSON 快照到服务端本地目录。
          </Paragraph>
          <Paragraph type="danger" style={{ marginBottom: 0 }}>
            删除后业务数据不可恢复（备份仅用于事后追溯/恢复，不在页面提供一键还原）。
          </Paragraph>
        </div>
      ) : (
        <div>
          <Paragraph type="danger" strong>
            ⚠ 未开启执行前备份：删除后数据无法恢复。
          </Paragraph>
          <Paragraph style={{ marginBottom: 0 }}>确认继续执行数据清除？</Paragraph>
        </div>
      ),
      okText: '确认执行清除',
      okType: 'danger',
      cancelText: '取消',
      onOk: doExecute,
    });
  };

  /** 恢复演示数据播种（重启后生效）。 */
  const onRestoreSeed = () => {
    Modal.confirm({
      title: '确认恢复演示数据播种？',
      icon: <ExclamationCircleOutlined />,
      content:
        '恢复后，下次启动若库中无用户数据，将重新生成演示数据。该操作不会立即播种，需重启服务后生效。',
      okText: '恢复',
      cancelText: '取消',
      onOk: async () => {
        await dataPurgeApi.restoreSeed();
        message.success('已恢复演示数据播种，重启后生效');
        await loadGuard();
      },
    });
  };

  /** 复制备份路径。 */
  const copyBackupPath = async (path: string) => {
    try {
      await navigator.clipboard.writeText(path);
      message.success('备份路径已复制');
    } catch {
      message.error('复制失败，请手动选择路径复制');
    }
  };

  if (!allowed) {
    return (
      <Alert
        type="warning"
        showIcon
        message="无权限"
        description="仅平台管理员可执行数据清除（权限点 system:data-purge）。"
      />
    );
  }

  return (
    <Space direction="vertical" size={12} style={{ width: '100%' }}>
      {/* 1. 红色警告条 */}
      <Alert
        type="error"
        showIcon
        icon={<WarningOutlined />}
        message="本操作不可恢复，请谨慎确认"
        description="将清除试用期产生的业务数据。账号、角色、菜单、模板、Skill、模型配置永久保留，不受本操作影响；演示账号 reqm/dev/qa/biz 仅在勾选「演示业务账号」时删除，admin 永不删除。"
      />

      {/* 2. 域卡片列表 */}
      <Card
        size="small"
        title="清理范围（默认全不勾选）"
        extra={
          <Button size="small" icon={<ReloadOutlined />} loading={loadingScope} onClick={() => loadScope()}>
            刷新行数
          </Button>
        }
      >
        {scopeError ? (
          <Alert type="error" showIcon style={{ marginBottom: 12 }} message="清理范围加载失败" description={scopeError} />
        ) : null}
        <Spin spinning={loadingScope}>
          <Space direction="vertical" size={10} style={{ width: '100%' }}>
            {domains.map((domain) => (
              <Card
                key={domain.code}
                size="small"
                type="inner"
                title={
                  <Space size={8}>
                    <Checkbox
                      checked={selected.includes(domain.code)}
                      onChange={(e) => toggleDomain(domain.code, e.target.checked)}
                    >
                      <Text strong>{domain.name}</Text>
                    </Checkbox>
                    <Tag color="blue">共 {domain.totalRows} 行</Tag>
                  </Space>
                }
                extra={<Text type="secondary">{domain.code}</Text>}
              >
                <Paragraph style={{ marginBottom: 8 }}>{domain.desc}</Paragraph>
                <Paragraph type="danger" style={{ marginBottom: 8 }}>
                  <WarningOutlined /> {domain.risk}
                </Paragraph>
                <Collapse
                  ghost
                  size="small"
                  items={[
                    {
                      key: 'detail',
                      label: `表级明细（${domain.tables.length} 张表）`,
                      children: (
                        <Table
                          rowKey="table"
                          size="small"
                          pagination={false}
                          columns={TABLE_COLUMNS as any}
                          dataSource={domain.tables}
                        />
                      ),
                    },
                  ]}
                />
              </Card>
            ))}
            {!loadingScope && domains.length === 0 && !scopeError ? (
              <Text type="secondary">暂无可清理范围</Text>
            ) : null}
          </Space>
        </Spin>
      </Card>

      {/* 3. 备份开关 */}
      <Card size="small" title="执行前备份">
        <Space size={12}>
          <Switch checked={backup} onChange={setBackup} />
          <Text>执行前自动导出快照（推荐）</Text>
          <Text type="secondary">
            导出为 JSON，按「域-表」分文件写入服务端本地目录；备份文件不受数据库事务回滚影响。
          </Text>
        </Space>
      </Card>

      {/* 4. 危险操作区 */}
      <Card
        size="small"
        style={{ borderColor: '#ff4d4f' }}
        title={<Text strong type="danger">危险操作区</Text>}
      >
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <div>
            <Text strong>确认短语</Text>
            <Input
              value={phrase}
              onChange={(e) => setPhrase(e.target.value)}
              placeholder={`请输入 ${CONFIRM_PHRASE} 四个字确认`}
              maxLength={16}
              disabled={running}
              style={{ marginTop: 4 }}
            />
            <Text type="secondary">需逐字输入「{CONFIRM_PHRASE}」，服务端还会再校验一次。</Text>
          </div>
          <div>
            <Text strong>登录密码</Text>
            <Input.Password
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              placeholder="输入你当前账号的登录密码"
              disabled={running}
              style={{ marginTop: 4 }}
            />
            <Text type="secondary">校验的是你本人（当前登录管理员）的密码，不是其他账号。</Text>
          </div>
          <Space>
            <Button onClick={onPreview} loading={previewing} disabled={selected.length === 0 || running}>
              预演（不删除）
            </Button>
            <Button danger type="primary" onClick={onExecute} loading={running} disabled={!canOperate}>
              执行清除
            </Button>
            {selected.length > 0 ? (
              <Text type="secondary">
                已勾选 {selected.length} 个域，预计 {selectedRows} 行
              </Text>
            ) : (
              <Text type="secondary">请先勾选至少一个清理域</Text>
            )}
          </Space>
        </Space>
      </Card>

      {/* 5. 执行回执 / 失败详情 */}
      {receipt ? (
        <Card size="small" title="执行回执">
          <Result
            status="success"
            title="数据清除已完成"
            subTitle={`共删除 ${receipt.totalDeleted} 行数据，耗时 ${receipt.durationMs} ms`}
            style={{ padding: '8px 0' }}
          />
          <Descriptions column={2} size="small" bordered>
            <Descriptions.Item label="执行时间">{receipt.purgedAt}</Descriptions.Item>
            <Descriptions.Item label="操作人">{receipt.operator}</Descriptions.Item>
            <Descriptions.Item label="删除总行数">{receipt.totalDeleted}</Descriptions.Item>
            <Descriptions.Item label="耗时">{receipt.durationMs} ms</Descriptions.Item>
            <Descriptions.Item label="编号序列重置">
              {receipt.sequenceReset ? '是（需求编号将从 1 开始）' : '否'}
            </Descriptions.Item>
            <Descriptions.Item label="演示数据播种">
              {receipt.seedDisabled ? '已封锁（重启后不再播种）' : '未变更'}
            </Descriptions.Item>
            <Descriptions.Item label="备份路径" span={2}>
              {receipt.backupPath ? (
                <Space size={4}>
                  <Text code>{receipt.backupPath}</Text>
                  <Button
                    type="link"
                    size="small"
                    icon={<CopyOutlined />}
                    onClick={() => copyBackupPath(receipt.backupPath as string)}
                  >
                    复制
                  </Button>
                </Space>
              ) : (
                '未生成（未开启备份）'
              )}
            </Descriptions.Item>
            {receipt.auditNote ? (
              <Descriptions.Item label="说明" span={2}>
                {receipt.auditNote}
              </Descriptions.Item>
            ) : null}
          </Descriptions>
          <Table
            style={{ marginTop: 12 }}
            rowKey="code"
            size="small"
            pagination={false}
            columns={RECEIPT_COLUMNS as any}
            dataSource={receipt.domains}
          />
        </Card>
      ) : null}

      {executeError ? (
        <Alert
          type="error"
          showIcon
          closable
          message="执行失败"
          description={executeError}
          onClose={() => setExecuteError('')}
        />
      ) : null}

      {/* 6. 演示数据播种开关区 */}
      <Card size="small" title="演示数据播种">
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Alert
            type={guard?.seedDisabled ? 'warning' : 'success'}
            showIcon
            message={
              guard?.seedDisabled
                ? '已封锁：重启后不会再自动生成演示数据'
                : '未封锁：空库启动时会自动生成演示数据'
            }
            description={
              guard
                ? `配置文件 app.demo.seed-enabled=${guard.seedEnabled}；重启后${guard.willSeedOnRestart ? '仍会' : '不会'}播种。`
                : '状态加载中…'
            }
          />
          <Space>
            <Button icon={<UndoOutlined />} onClick={onRestoreSeed} disabled={!guard?.seedDisabled}>
              恢复演示数据播种
            </Button>
            <Text type="secondary">恢复后需重启服务生效；当前进程内不会立即重新播种。</Text>
          </Space>
        </Space>
      </Card>
    </Space>
  );
}
