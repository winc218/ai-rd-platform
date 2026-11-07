import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Empty, Input, Modal, Space, Table, Tag, message } from 'antd';
import { ExclamationCircleOutlined, ReloadOutlined, WarningFilled } from '@ant-design/icons';
import { claimApi } from '../../api/claim';
import { formatTimeSeconds } from '../../api/reject';
import ClaimStatusTag from '../../components/ClaimStatusTag';
import WaitDaysBadge from '../../components/WaitDaysBadge';
import { usePermission } from '../../stores/auth';
import ClaimRemindAction from './ClaimRemindAction';

/**
 * ⑥代码评审 · 认领卡点面板（对齐 08 增量 PRD §4M / §6.7C、07 增量架构 §18 / §19，原型 V5.0）。
 *
 * <p>状态：WAIT_APPROVE / CLAIMED / CLAIM_EXCEPTION / TERMINATED；多仓库逐仓库展示 MR + approve
 * 状态 + 认领人 + approve 时间，及需求下各仓库认领汇总 + 门槛满足情况。</p>
 *
 * <p><b>设计硬约束</b>：认领由<b>牵头人在 GitLab approve</b>，平台<b>只回查感知</b>；
 * 平台侧<b>不放</b>任何「approve 按钮」。</p>
 */
export default function ClaimStatusPanel({
  requirementId,
  onChanged,
}: {
  requirementId: number;
  onChanged?: () => void;
}) {
  const manage = usePermission('claim:manage');
  const [data, setData] = useState<any>(null);
  const [busy, setBusy] = useState(false);
  const [exceptionOf, setExceptionOf] = useState<any>(null);
  const [exceptionComment, setExceptionComment] = useState('');
  const [approvalOf, setApprovalOf] = useState<any>(null);
  const [approvalRows, setApprovalRows] = useState<any[]>([]);

  const load = useCallback(async () => {
    try {
      const resp = await claimApi.ofRequirement(requirementId);
      setData(resp.data.data);
    } catch {
      setData(null);
    }
  }, [requirementId]);

  useEffect(() => {
    load();
  }, [load]);

  const claims: any[] = data?.claims || [];
  const allDone = claims.length > 0 && claims.every((c) => c.claimStatus === 'CLAIMED');
  const anyException = claims.some((c) => c.claimStatus === 'CLAIM_EXCEPTION');

  const refreshOne = async (taskId: number) => {
    setBusy(true);
    try {
      await claimApi.refresh(taskId);
      message.success('已回查 approve 状态');
      await load();
      onChanged?.();
    } catch {
      /* 全局提示 */
    } finally {
      setBusy(false);
    }
  };

  const refreshAll = async () => {
    setBusy(true);
    try {
      await Promise.all(claims.filter((c) => c.claimStatus === 'WAIT_APPROVE').map((c) => claimApi.refresh(c.taskId)));
      message.success('已刷新全部仓库认领状态');
      await load();
      onChanged?.();
    } catch {
      /* 全局提示 */
    } finally {
      setBusy(false);
    }
  };

  const dispose = async (action: 'REWAIT' | 'TERMINATE') => {
    if (!exceptionOf) return;
    try {
      await claimApi.disposeException(exceptionOf.taskId, { action, comment: exceptionComment });
      message.success(action === 'REWAIT' ? '已处置：重新等待 approve' : '已处置：终止认领');
      setExceptionOf(null);
      setExceptionComment('');
      await load();
      onChanged?.();
    } catch {
      /* 全局提示 */
    }
  };

  const openApprovalRecords = async (claim: any) => {
    setApprovalOf(claim);
    try {
      const resp = await claimApi.approvalRecords(claim.taskId);
      setApprovalRows(resp.data.data || []);
    } catch {
      setApprovalRows([]);
    }
  };

  if (!data) {
    return (
      <Card size="small">
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无认领数据" />
      </Card>
    );
  }

  const headStatus = allDone ? (
    <Tag color="green">已认领 CLAIMED</Tag>
  ) : anyException ? (
    <Tag color="red">认领异常 CLAIM_EXCEPTION</Tag>
  ) : (
    <Tag color="gold">待 approve WAIT_APPROVE</Tag>
  );

  return (
    <Card
      size="small"
      style={{ borderLeft: '3px solid #1b4a8b', marginTop: 12 }}
      title={
        <Space wrap>
          <span>⑥ 代码评审 · 认领卡点（CODE_REVIEW_APPROVE）</span>
          {headStatus}
          <span style={{ fontSize: 12, color: '#8a9bb0' }}>卡点类型 <code>CODE_REVIEW_APPROVE</code></span>
        </Space>
      }
      extra={
        <Space>
          {manage && (
            <Button size="small" icon={<ReloadOutlined />} loading={busy} onClick={refreshAll}>
              刷新认领状态
            </Button>
          )}
        </Space>
      }
    >
      <Alert
        type="warning"
        showIcon
        icon={<WarningFilled />}
        style={{ marginBottom: 10 }}
        message={
          <span>
            <b>阻断语义（决策C / PRD §4M.2）：</b>需牵头人在 <b>GitLab approve</b> 后<b>平台回查确认</b>，方可进入⑦；
            <b>未 approve 则流程阻断</b>（<b>卡流程，不超时放行</b>）。
            <b>平台不设 approve 按钮</b>（回查为唯一感知依据）；<b>模式A / 模式B 走同一套卡点</b>。
          </span>
        }
      />

      {claims.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="本需求暂无涉及仓库，无法认领" />
      ) : (
        claims.map((c) => (
          <div className="claim-row" key={c.taskId}>
            <div className="cr-repo">
              {c.repoName}
              {c.mode && <Tag style={{ marginLeft: 6, fontSize: 10 }}>{c.mode}</Tag>}
            </div>
            <span className="cr-mr">
              MR {c.mrIid || '—'}
              {c.mrUrl && (
                <>
                  {' · '}
                  <a href={c.mrUrl} target="_blank" rel="noreferrer">GitLab MR 直达</a>
                </>
              )}
            </span>
            <ClaimStatusTag status={c.claimStatus} />
            <WaitDaysBadge days={c.waitDays} threshold={2} />
            {c.claimStatus === 'CLAIMED' ? (
              <span style={{ fontSize: 12, color: '#5a6b7f' }}>
                认领人：<b>{c.claimedByName || c.claimedBy || '—'}</b> · approve 时间：<b>{formatTimeSeconds(c.approvedAt)}</b>
              </span>
            ) : c.claimStatus === 'CLAIM_EXCEPTION' ? (
              <span style={{ fontSize: 12, color: '#cf1322' }}>异常原因：{c.exceptionReason || 'approve 人非牵头人'}</span>
            ) : (
              <span style={{ fontSize: 12, color: '#5a6b7f' }}>
                牵头人：<b>{c.leaderName || '—'}</b> 待 approve
              </span>
            )}
            <div className="cr-ops">
              {c.claimStatus === 'WAIT_APPROVE' && manage && (
                <Button size="small" loading={busy} onClick={() => refreshOne(c.taskId)}>
                  回查 approve 状态
                </Button>
              )}
              {c.claimStatus === 'CLAIM_EXCEPTION' && manage && (
                <Button size="small" danger onClick={() => { setExceptionOf(c); setExceptionComment(''); }}>
                  异常处置
                </Button>
              )}
              {manage && (
                <Button size="small" type="link" onClick={() => openApprovalRecords(c)}>
                  approve 回查记录
                </Button>
              )}
            </div>
            <ClaimRemindAction claim={c} onChanged={load} />
          </div>
        ))
      )}

      <div className={`cp-gate ${allDone ? 'ok' : ''}`}>
        {allDone ? (
          <span>
            <b>⑥通过 = 认领完成：</b>本需求<b>全部涉及仓库 MR 均已 approve 并认领</b>，<code>ClaimGate</code> 放行。
          </span>
        ) : (
          <span>
            <b>认领门槛：</b>已认领 <b>{data.claimedCount}</b> / 共 <b>{data.totalCount}</b> 个仓库
            {data.requireAllRepos ? '（全仓库门槛：requireAllRepos=true）' : ''}；门槛满足：
            <b>{data.gateSatisfied ? '是' : '否'}</b>。未全部 approve 则⑦单元测试生成及后续阶段阻断。
          </span>
        )}
      </div>

      {/* 异常处置 */}
      <Modal
        title="认领异常处置"
        open={!!exceptionOf}
        onCancel={() => setExceptionOf(null)}
        footer={[
          <Button key="c" onClick={() => setExceptionOf(null)}>取消</Button>,
          <Button key="rewait" onClick={() => dispose('REWAIT')}>处置 → 重新等待</Button>,
          <Button key="term" danger onClick={() => dispose('TERMINATE')}>终止认领</Button>,
        ]}
        destroyOnClose
      >
        <Alert
          type="warning"
          showIcon
          icon={<ExclamationCircleOutlined />}
          style={{ marginBottom: 12 }}
          message={`仓库 ${exceptionOf?.repoName || ''} · ${exceptionOf?.exceptionReason || 'approve 人非牵头人'}`}
          description="REWAIT：清空异常、重新进入等待 approve；TERMINATE：终止该仓库认领流程（留痕）。"
        />
        <Input.TextArea
          rows={3}
          value={exceptionComment}
          onChange={(e) => setExceptionComment(e.target.value)}
          placeholder="处置说明（留痕）"
        />
      </Modal>

      {/* approve 回查记录 */}
      <Modal
        title={`approve 回查记录 — ${approvalOf?.repoName || ''}`}
        open={!!approvalOf}
        onCancel={() => setApprovalOf(null)}
        footer={null}
        width={760}
      >
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          dataSource={approvalRows}
          scroll={{ x: 'max-content' }}
          locale={{ emptyText: '暂无 approve 回查记录' }}
          columns={[
            { title: 'MR', dataIndex: 'mrIid', width: 100 },
            { title: 'approve 原始状态', dataIndex: 'approveStateRaw', width: 140 },
            { title: 'approvers', dataIndex: 'approversJson', width: 300, ellipsis: { showTitle: true } },
            { title: '归属匹配', dataIndex: 'approvalMatched', width: 100, render: (v: boolean) => (v ? <Tag color="green">已匹配</Tag> : <Tag color="red">不匹配</Tag>) },
            { title: '感知来源', dataIndex: 'detectSource', width: 130 },
            { title: '时间', dataIndex: 'detectedAt', width: 170, render: (v: string) => formatTimeSeconds(v) },
          ]}
        />
      </Modal>
    </Card>
  );
}
