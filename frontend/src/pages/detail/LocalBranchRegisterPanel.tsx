import React, { useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Input, Space, Tag, Typography, message } from 'antd';
import { downloadBlob } from '../../api';
import { codeGenApi, CODEGEN_STATUS_LABEL } from '../../api/codeGen';
import { usePermission } from '../../stores/auth';
import { suggestBranch } from '../../utils/branch';
import CodegenCommitStatusCard from '../../components/CodegenCommitStatusCard';

/**
 * 模式B · 本地 Agent 生成：登记分支 → 手动确认 → 回查核验（对齐 08 增量 PRD §6.5、07 增量架构 §9.5）。
 *
 * <p><b>核心约束</b>：用户点「我已完成本地生成」<b>仅声明「已 push」，不作放行依据</b>；
 * 平台以 <b>GitLab 回查为唯一放行依据</b>。登记分支默认建议 <code>feature/REQ-{'{planCode}'}-{'{seq}'}</code>。</p>
 */
export default function LocalBranchRegisterPanel({
  task,
  requirement,
  onChanged,
}: {
  task: any;
  requirement: any;
  onChanged?: () => void;
}) {
  const canRegister = usePermission('codegen:register-branch');
  const canVerify = usePermission('codegen:verify-branch');
  const [branchName, setBranchName] = useState<string>(task?.branchName || '');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setBranchName(task?.branchName || '');
  }, [task?.id, task?.branchName]);

  const status = task?.status as string;
  const suggestion = suggestBranch(requirement);
  const canEnterRegister = ['BLOCKED', 'BLOCKED_VERIFY_FAILED'].includes(status);
  const canSubmitRegister = ['WAIT_REGISTER', 'BLOCKED_VERIFY_FAILED', 'BLOCKED'].includes(status);
  const canConfirmLocal = ['WAIT_MANUAL_CONFIRM', 'BLOCKED_VERIFY_FAILED'].includes(status);
  const canTriggerVerify = ['VERIFYING', 'WAIT_MANUAL_CONFIRM', 'BLOCKED_VERIFY_FAILED'].includes(status);
  const inputEnabled = ['BLOCKED', 'WAIT_REGISTER', 'BLOCKED_VERIFY_FAILED'].includes(status);

  const run = async (fn: () => Promise<any>, successMsg: string) => {
    setBusy(true);
    try {
      await fn();
      message.success(successMsg);
      onChanged?.();
    } catch {
      /* 全局错误提示已处理 */
    } finally {
      setBusy(false);
    }
  };

  const doEnterRegister = () =>
    run(() => codeGenApi.registerBranch(task.id), '已进入「待登记分支」环节（→ WAIT_REGISTER）');

  const doSubmitRegister = () => {
    if (!branchName.trim()) {
      message.warning('请填写分支名');
      return;
    }
    return run(
      () => codeGenApi.registerBranch(task.id, branchName.trim()),
      '分支已登记（→ WAIT_MANUAL_CONFIRM）',
    );
  };

  const doConfirmLocal = () =>
    run(
      () => codeGenApi.confirmLocal(task.id, branchName.trim() || undefined),
      '已声明本地生成完成（→ VERIFYING，平台将回查 GitLab 核验）',
    );

  const doVerify = () =>
    run(() => codeGenApi.verify(task.id), '已触发 GitLab 回查');

  /**
   * 内容对账明细（P3）从 `verifyDetailJson` 里读。
   *
   * <p>解析失败就当没有——页面不能因为一段 JSON 变形而白屏；但也不能把它当成「一致」，
   * 所以这里返回 null，下面会明说「本次没有内容对账记录」。</p>
   */
  const contentCheck = useMemo(() => {
    try {
      const detail = task?.verifyDetailJson ? JSON.parse(task.verifyDetailJson) : null;
      return detail && detail.contentCheckApplied ? detail : null;
    } catch {
      return null;
    }
  }, [task?.verifyDetailJson]);

  /** 路径C 形态1：下载补丁包（平台生成、人本地提交）。 */
  const doDownloadBundle = async () => {
    setBusy(true);
    try {
      const resp: any = await codeGenApi.patchBundle(task.id);
      const payload: any = resp?.data ?? resp;
      const headers: any = resp?.headers ?? {};
      const contentType: string = String(
        headers['content-type'] ?? (payload instanceof Blob ? payload.type : '') ?? '',
      );
      // 反代 502 页、登录过期页都可能以 200 返回一段 HTML。存成 .zip 的后果是：用户双击打不开，
      // 以为是"补丁包坏了"，于是回头找平台重下——而真正的原因（被代理改写）一句都没说出来。
      // 所以"不是 zip 就不存"，并且明说原因。
      if (!contentType.toLowerCase().includes('zip')) {
        message.error('服务端未返回 zip（可能被代理改写），请重试');
        return;
      }
      const fileName = fileNameFromDisposition(headers['content-disposition'])
        || `patch-bundle-task-${task.id}.zip`;
      downloadBlob(payload instanceof Blob ? payload : new Blob([payload], { type: 'application/zip' }),
        fileName);
      message.success('补丁包已下载：按包内 README 提交并 push，平台会核对内容');
    } catch {
      /* 全局错误提示已处理——但前提是 api/codeGen.ts 里先把 blob 解回了 JSON，否则这里只会
         显示「Request failed with status code 409」，后端那几句中文一句都到不了人眼前。 */
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card
      size="small"
      title={
        <Space>
          <span>{task?.repoName || `仓库 ${task?.repoId}`}</span>
          <Tag color="orange">模式B 本地 Agent</Tag>
          <Tag>{CODEGEN_STATUS_LABEL[status] || status}</Tag>
        </Space>
      }
      style={{ borderLeft: '3px solid #e8831a' }}
    >
      <div className="gate-note-strong">
        <span>
          <b>核心约束（决策1 / PRD §4F.3）：</b>平台<b>不以用户「我传好了」为放行依据</b>，
          <b>以 GitLab 回查为唯一放行依据</b>（回查分支 + commit 真实存在 + diff 变更文件数 &gt; 0）。
          回查通过才置 <code>gitlabVerified=true</code> 并放行进入⑥。
        </span>
      </div>

      {status === 'BLOCKED_VERIFY_FAILED' && (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message="✗ 回查失败 · 已退回登记环节"
          description={
            <div>
              {/* 回查结论（V36）：
                  这里原来写的是「分支不存在或无新提交，请修正后重新登记」——**那是猜的**。
                  回查失败有六七种原因（分支不存在 / 凭据无权 / commit 不存在 / 变更数未知 /
                  无文件差异 / 身份不一致），写死其中两种会让人去改一个没问题的分支。
                  真正的原因由后端落库在 task.verifyReason 上，这里如实展示；没有就明说没有。 */}
              <div style={{ marginBottom: 6 }}>
                <b>回查结论：</b>
                {task?.verifyReason ? (
                  <Typography.Paragraph
                    style={{ margin: '4px 0 0', whiteSpace: 'pre-wrap', wordBreak: 'break-word' }}
                    ellipsis={task.verifyReason.length > 160 ? { rows: 2, expandable: true, symbol: '展开全文' } : false}
                  >
                    {task.verifyReason}
                  </Typography.Paragraph>
                ) : (
                  <span>
                    本次没有记录到结论（历史任务，或回查中途失败、没有取得任何结果）。
                    请重新登记分支后再回查一次。
                  </span>
                )}
              </div>
              {task?.verifyAt && (
                <div style={{ color: '#8c8c8c', fontSize: 12, marginBottom: 6 }}>
                  结论时间：{new Date(task.verifyAt).toLocaleString()}
                </div>
              )}
              <div>
                状态：<code>VERIFYING → BLOCKED_VERIFY_FAILED → WAIT_REGISTER</code>（回查失败自动退回登记，不放行）
              </div>
            </div>
          }
        />
      )}

      {/* 提交结果状态卡：模式B 下也会出现 COMMIT_UNCONFIRMED（本地 push 后平台没拿到确认时）。
          与模式A 共用同一个文案真值来源，不在这里另写一套说法。 */}
      <CodegenCommitStatusCard task={task} onChanged={onChanged} />

      {/* 路径C 形态1（半自动）：平台生成完了，但平台不 push（身份/凭据 fail-closed 是设计）。
          于是"人在本地提交"这件事需要一个出口——否则产物只活在库里，人拿不到。 */}
      {['BLOCKED', 'WAIT_REGISTER', 'BLOCKED_VERIFY_FAILED'].includes(status) && (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <Space size={10} wrap>
              <Button size="small" loading={busy} onClick={doDownloadBundle}>
                下载补丁包（路径C）
              </Button>
              <span style={{ fontSize: 12.5 }}>
                下载后在本地提交并 push，平台会核对内容是否与生成的一致
              </span>
            </Space>
          }
          description={
            <span style={{ fontSize: 12, color: '#595959' }}>
              包内有 <code>README.md</code>（该敲的命令）、<code>patches/</code>（相对基线的补丁）、
              <code>files/</code>（完整内容）与 <code>manifest.json</code>。回查时会按 manifest
              逐文件比 sha256，改动一个字节都会被判不一致并点名路径。
            </span>
          }
        />
      )}

      {/* 内容对账结果（P3）：三类分开显示。只报「不一致」会让人不知道该补推还是该退回改动。 */}
      {contentCheck && (
        <Alert
          type={contentCheck.contentMismatched?.length || contentCheck.contentMissing?.length ? 'error' : 'success'}
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <Space size={12} wrap>
              <span>内容对账</span>
              <Tag color="green">一致 {contentCheck.contentMatched?.length || 0}</Tag>
              <Tag color={(contentCheck.contentMismatched?.length || 0) > 0 ? 'red' : 'default'}>
                被改动 {contentCheck.contentMismatched?.length || 0}
              </Tag>
              <Tag color={(contentCheck.contentMissing?.length || 0) > 0 ? 'orange' : 'default'}>
                缺失 {contentCheck.contentMissing?.length || 0}
              </Tag>
            </Space>
          }
          description={
            <div style={{ fontSize: 12 }}>
              <PathList label="被改动" paths={contentCheck.contentMismatched} tone="#cf1322" />
              <PathList label="缺失（没推上来）" paths={contentCheck.contentMissing} tone="#d46b08" />
              <div style={{ color: '#8c8c8c', marginTop: 4 }}>
                判定口径：与平台生成内容逐字节比 sha256（行尾差异也算不一致），不做「差不多」判断。
              </div>
            </div>
          }
        />
      )}

      <div style={{ fontSize: 13, fontWeight: 600, marginBottom: 8 }}>① 登记分支名</div>
      {status === 'BLOCKED' && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 10 }}
          message={
            <span>
              流程已<b>阻断</b>（<code>CodeGenStatus.BLOCKED</code>）。下一步进入「<b>待登记分支</b>」环节
              （<code>WAIT_REGISTER</code>）后，方可填写分支名。
            </span>
          }
        />
      )}
      <div className="branch-row">
        <span className="br-repo">{task?.repoName}</span>
        <Input
          value={branchName}
          disabled={!inputEnabled}
          placeholder="请输入您的分支名"
          onChange={(e) => setBranchName(e.target.value)}
          style={{ fontFamily: 'Consolas, monospace' }}
        />
        <span style={{ fontSize: 11.5, color: '#8a9bb0' }}>
          建议命名 <code>{suggestion}</code>（仅提示不强制）
        </span>
        {inputEnabled && branchName !== suggestion && (
          <Button size="small" onClick={() => setBranchName(suggestion)}>
            采用建议
          </Button>
        )}
      </div>
      <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 4, flexWrap: 'wrap' }}>
        {canEnterRegister && (
          <Button size="small" disabled={!canRegister} loading={busy} onClick={doEnterRegister}>
            进入登记环节（→ WAIT_REGISTER）
          </Button>
        )}
        {canSubmitRegister && (
          <Button size="small" type="primary" disabled={!canRegister} loading={busy} onClick={doSubmitRegister}>
            提交登记
          </Button>
        )}
      </div>

      <div style={{ fontSize: 13, fontWeight: 600, margin: '14px 0 8px' }}>② 本地生成完成后手动确认</div>
      <Alert
        type="warning"
        showIcon
        style={{ marginBottom: 10 }}
        message={
          <span>
            请在本地使用 Agent（opencode / Claude Code 等）生成代码并 <b>push 到上述分支</b>后回来确认。
            <b>点「我已完成本地生成」仅声明“已 push”，不作放行依据</b>——平台将回查 GitLab 核验。
          </span>
        }
      />
      <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, flexWrap: 'wrap' }}>
        <Button size="small" disabled={!canConfirmLocal} loading={busy} onClick={doConfirmLocal}>
          我已完成本地生成
        </Button>
        <Button size="small" type="primary" disabled={!canTriggerVerify || !canVerify} loading={busy} onClick={doVerify}>
          手动触发回查 GitLab
        </Button>
      </div>

      {task?.gitlabVerified && (
        <Alert
          type="success"
          showIcon
          style={{ marginTop: 12 }}
          message={
            <span>
              <b>回查通过（passed=true）：</b>分支存在 + HEAD commit 真实存在 + diff 变更文件数 &gt; 0 →
              <code>gitlabVerified=true</code>，已放行进入⑥ 代码评审。
            </span>
          }
        />
      )}
    </Card>
  );
}

/**
 * 从 Content-Disposition 里取文件名。
 *
 * <p>优先 RFC 5987 的 `filename*=UTF-8''…`（后端将来若放中文名就走这条），取不到再回落 `filename=`。
 * 都取不到就返回 undefined，由调用方用 `patch-bundle-task-{id}.zip` 兜底——
 * 文件名不是这段代码的产线，拼不出来不该让下载失败。</p>
 */
function fileNameFromDisposition(header?: string): string | undefined {
  if (!header) {
    return undefined;
  }
  const star = /filename\*=UTF-8''([^;]+)/i.exec(header);
  if (star) {
    try {
      return decodeURIComponent(star[1].trim());
    } catch {
      /* 编码坏了就往下走，别为了文件名把下载搞失败 */
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(header);
  return plain ? plain[1].trim() : undefined;
}

/**
 * 路径明细（长列表可折叠）。
 *
 * <p>默认只显示前 5 个 + 总数：一次回查可能涉及几十个文件，全铺开会把上面的操作区挤出屏幕，
 * 而"有 37 个被改动"这件事本身比逐个看完更要紧。</p>
 */
function PathList({ label, paths, tone }: { label: string; paths?: string[]; tone: string }) {
  const list = Array.isArray(paths) ? paths : [];
  if (list.length === 0) {
    return null;
  }
  const head = list.slice(0, 5);
  const rest = list.slice(5);
  return (
    <div style={{ marginBottom: 4 }}>
      <span style={{ color: '#8c8c8c' }}>{label}：</span>
      <span style={{ color: tone, fontFamily: 'Consolas, monospace' }}>{head.join('、')}</span>
      {rest.length > 0 && (
        <Typography.Paragraph
          style={{ margin: '2px 0 0', fontFamily: 'Consolas, monospace', color: tone }}
          ellipsis={{ rows: 2, expandable: true, symbol: `展开其余 ${rest.length} 个` }}
        >
          {rest.join('、')}
        </Typography.Paragraph>
      )}
    </div>
  );
}
