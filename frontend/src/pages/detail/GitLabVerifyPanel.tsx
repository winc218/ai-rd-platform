import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Empty, Space, Table, Tag, message } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { codeGenApi } from '../../api/codeGen';
import { formatTimeSeconds } from '../../api/reject';
import IdentityMatchTag, { IdentityClaimLine } from '../../components/IdentityMatchTag';
import { identityResultOf } from '../../utils/identityClaim';
import { usePermission } from '../../stores/auth';

/**
 * GitLab 回查详情面板（对齐 08 增量 PRD §6.5、07 增量架构 §9.5 接口 36~37）。
 *
 * <p>回查详情（分支/commit/diff/author 一致性）+ 回查记录列表（只追加不可改，用于审计）+
 * 失败原因高亮 + 重试入口。</p>
 */
export default function GitLabVerifyPanel({ task, onChanged }: { task: any; onChanged?: () => void }) {
  const canVerify = usePermission('codegen:verify-branch');
  const canRun = usePermission('codegen:run');
  const [records, setRecords] = useState<any[]>([]);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    if (!task?.id) return;
    try {
      const resp = await codeGenApi.verifyRecords(task.id);
      setRecords(resp.data.data || []);
    } catch {
      setRecords([]);
    }
  }, [task?.id]);

  useEffect(() => {
    load();
  }, [load]);

  const latest = records[0];

  const doVerify = async () => {
    setBusy(true);
    try {
      await codeGenApi.verify(task.id);
      message.success('已触发 GitLab 回查');
      await load();
      onChanged?.();
    } catch {
      /* 全局提示 */
    } finally {
      setBusy(false);
    }
  };

  const doRetry = async () => {
    setBusy(true);
    try {
      await codeGenApi.retry(task.id);
      message.success('已重置任务，回到登记环节（→ WAIT_REGISTER）');
      await load();
      onChanged?.();
    } catch {
      /* 全局提示 */
    } finally {
      setBusy(false);
    }
  };

  const verifyGrid = latest ? (
    <div className="verify-grid">
      <div className={`verify-item ${latest.branchExists ? 'ok' : 'bad'}`}>
        <div className="vi-k">分支存在</div>
        <div className="vi-v">{latest.branchExists ? '是' : '否'}</div>
      </div>
      <div className={`verify-item ${latest.headCommit ? 'ok' : 'bad'}`}>
        <div className="vi-k">HEAD commit</div>
        <div className="vi-v">{latest.headCommit || '—'}</div>
      </div>
      <div className={`verify-item ${latest.commitExists ? 'ok' : 'bad'}`}>
        <div className="vi-k">commit 存在</div>
        <div className="vi-v">{latest.commitExists ? '是' : '否'}</div>
      </div>
      <div className="verify-item">
        <div className="vi-k">diff 摘要</div>
        <div className="vi-v" style={{ fontSize: 12 }}>{latest.diffSummary || '—'}</div>
      </div>
    </div>
  ) : null;

  return (
    <Card
      size="small"
      title="GitLab 回查核验结果（放行唯一依据）"
      extra={
        <Space>
          <Button size="small" icon={<ReloadOutlined />} disabled={!canVerify} loading={busy} onClick={doVerify}>
            手动触发回查
          </Button>
          <Button size="small" disabled={!canRun} loading={busy} onClick={doRetry}>
            重试 / 重新登记
          </Button>
        </Space>
      }
    >
      {verifyGrid}

      {latest && (
        <div style={{ margin: '8px 0' }}>
          <Space wrap size={12}>
            <span style={{ fontSize: 12 }}>author：<code>{latest.authorName || '—'} &lt;{latest.authorEmail || '—'}&gt;</code></span>
            <span style={{ fontSize: 12 }}>committer：<code>{latest.committerName || '—'} &lt;{latest.committerEmail || '—'}&gt;</code></span>
            {/* 前缀写「提交作者：」而不是「身份一致性：」——后者在暗示这里发生过一次身份核验。
                三态：true→OK / false→MISMATCH / null→null（无法校验，走「未校验」）。
                绝不能用 `identityMatched ? 'OK' : 'MISMATCH'`——null 是 falsy，
                会把「无法校验」压成红色的「作者不一致」。 */}
            <span style={{ fontSize: 12 }}>提交作者：</span>
            <IdentityClaimLine result={identityResultOf(latest.identityMatched)} />
          </Space>
        </div>
      )}

      {latest && !latest.passed && (
        <Alert
          type="error"
          showIcon
          style={{ margin: '8px 0' }}
          message="回查未通过"
          description={latest.identityMismatchReason || '分支不存在或 commit 不存在，或 diff 变更文件数为 0。请修正后重新登记并再次回查。'}
        />
      )}

      {records.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无回查记录（CodeGenVerifyRecord 只追加不可改，用于审计）" />
      ) : (
        <Table
          rowKey="id"
          size="small"
          pagination={false}
          dataSource={records}
          scroll={{ x: 'max-content' }}
          columns={[
            { title: '分支名', dataIndex: 'branchName', width: 220, ellipsis: { showTitle: true }, render: (v: string) => <code style={{ fontSize: 11.5 }}>{v}</code> },
            { title: '分支存在', dataIndex: 'branchExists', width: 90, render: (v: boolean) => (v ? <Tag color="green">是</Tag> : <Tag color="red">否</Tag>) },
            { title: 'HEAD commit', dataIndex: 'headCommit', width: 140, render: (v: string) => <span style={{ fontFamily: 'Consolas, monospace', fontSize: 11.5 }}>{v || '—'}</span> },
            { title: 'commit 存在', dataIndex: 'commitExists', width: 100, render: (v: boolean) => (v ? <Tag color="green">是</Tag> : <Tag color="red">否</Tag>) },
            { title: 'diff 摘要', dataIndex: 'diffSummary', width: 260, ellipsis: { showTitle: true }, render: (v: string) => <span style={{ fontSize: 11.5 }}>{v || '—'}</span> },
            /* 列名写「作者（自述）」：写「身份」时读者会以为这一列是平台认定的身份，
               而它实际只是 commit 里 author 字段的字符串比对结果。 */
            { title: '作者（自述）', width: 110, render: (_: any, r: any) => <IdentityMatchTag result={identityResultOf(r.identityMatched)} /> },
            { title: '结论', dataIndex: 'passed', width: 90, render: (v: boolean) => (v ? <Tag color="green">通过</Tag> : <Tag color="red">不通过</Tag>) },
            { title: '触发人/时间', width: 190, render: (_: any, r: any) => <span style={{ fontSize: 11.5, color: '#8a9bb0' }}>{r.operator} · {formatTimeSeconds(r.verifyTime)}</span> },
          ]}
        />
      )}
    </Card>
  );
}
