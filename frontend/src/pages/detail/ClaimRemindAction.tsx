import React, { useCallback, useEffect, useState } from 'react';
import { Button, Modal, Space, Table, Tag, message } from 'antd';
import { BellOutlined, ReloadOutlined } from '@ant-design/icons';
import { claimApi } from '../../api/claim';
import { formatTimeSeconds } from '../../api/reject';
import { usePermission } from '../../stores/auth';

/**
 * 手动催办 + 催办记录（对齐 08 增量 PRD §4M.3、07 增量架构 §19 / §21.4 接口 60~61）。
 *
 * <p>用于认领面板中单个仓库行：WAIT_APPROVE 且已发送催办时展示催办提醒条；
 * 提供「手动催办」（claim:remind）与「催办记录」（claim:manage）入口。</p>
 */
export default function ClaimRemindAction({ claim, onChanged }: { claim: any; onChanged?: () => void }) {
  const remind = usePermission('claim:remind');
  const manage = usePermission('claim:manage');
  const [busy, setBusy] = useState(false);
  const [recordsOpen, setRecordsOpen] = useState(false);
  const [records, setRecords] = useState<any[]>([]);

  const loadRecords = useCallback(async () => {
    if (!claim?.taskId) return;
    try {
      const resp = await claimApi.remindRecords(claim.taskId);
      setRecords(resp.data.data || []);
    } catch {
      setRecords([]);
    }
  }, [claim?.taskId]);

  useEffect(() => {
    if (recordsOpen) loadRecords();
  }, [recordsOpen, loadRecords]);

  const doRemind = async () => {
    setBusy(true);
    try {
      await claimApi.remind(claim.taskId);
      message.success('已发送催办提醒');
      await loadRecords();
      onChanged?.();
    } catch {
      /* 全局提示 */
    } finally {
      setBusy(false);
    }
  };

  const waiting = claim?.claimStatus === 'WAIT_APPROVE';
  const remindRound = claim?.remindRound || 0;

  if (!waiting) return null;

  return (
    <>
      {remindRound > 0 ? (
        <div className="remind-bar" style={{ width: '100%' }}>
          <span className="rb-ic">🔔</span>
          <span>
            已等待 <b>{claim.waitDays} 天</b>未 approve，已发送催办提醒{' '}
            <span className="rb-round">第 {remindRound} 轮</span>
            <span style={{ color: '#9a5a10' }}>
              （最近催办：{formatTimeSeconds(claim.lastRemindAt)}）
            </span>
          </span>
          <Space style={{ marginLeft: 'auto' }}>
            {remind && (
              <Button size="small" icon={<BellOutlined />} loading={busy} onClick={doRemind}>
                手动催办
              </Button>
            )}
            {manage && (
              <Button size="small" icon={<ReloadOutlined />} onClick={() => setRecordsOpen(true)}>
                催办记录
              </Button>
            )}
          </Space>
        </div>
      ) : (
        <div style={{ width: '100%', display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
          {remind && (
            <Button size="small" icon={<BellOutlined />} loading={busy} onClick={doRemind}>
              手动催办
            </Button>
          )}
          {manage && (
            <Button size="small" type="link" onClick={() => setRecordsOpen(true)}>
              催办记录
            </Button>
          )}
        </div>
      )}

      <Modal
        title={`催办记录 — ${claim?.repoName || ''}`}
        open={recordsOpen}
        onCancel={() => setRecordsOpen(false)}
        footer={null}
        width={720}
      >
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          dataSource={records}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: '暂无催办记录' }}
          columns={[
            { title: '轮次', dataIndex: 'remindRound', width: 80, render: (v: number) => `第 ${v} 轮` },
            { title: '渠道', dataIndex: 'channel', width: 110, render: (v: string) => <Tag>{v}</Tag> },
            { title: '目标用户', dataIndex: 'targetUserId', width: 100 },
            { title: '结果', dataIndex: 'success', width: 90, render: (v: boolean) => (v ? <Tag color="green">成功</Tag> : <Tag color="red">失败</Tag>) },
            { title: '时间', dataIndex: 'sentAt', width: 160, render: (v: string) => formatTimeSeconds(v) },
          ]}
        />
      </Modal>
    </>
  );
}
