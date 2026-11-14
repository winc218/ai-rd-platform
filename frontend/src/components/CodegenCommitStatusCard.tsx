import React, { useState } from 'react';
import { Alert, Button, Space, Tag, message } from 'antd';
import { codeGenApi } from '../api/codeGen';
import { codegenStatusCopy, commitVerifyFeedback } from '../utils/codegenStatusCopy';

/**
 * ⑤ 提交结果状态卡：把「仓库里现在有什么」如实说清楚。
 *
 * <p><b>红线</b>：{@code commitSha} 为空时不得出现任何表示成功的视觉元素。
 * 判定不在本组件里做，全部交给 {@code utils/codegenStatusCopy.ts}，
 * 由 {@code scripts/codegen-status-copy-contract.test.mjs} 的 43 条断言守着。</p>
 *
 * <p><b>为什么「核对提交」按钮单独存在</b>：{@code COMMIT_UNCONFIRMED} 的真实语义是
 * 「我们不知道代码进没进仓库」。这种状态下：
 * 不给重试（重试会造出第二个 commit），也不给「已推送」（没有任何证据）。
 * 唯一的出路是让用户点一个按钮，平台按分支上的文件内容哈希去认领那次提交。</p>
 */
export default function CodegenCommitStatusCard({
  task,
  onChanged,
  style,
}: {
  task: any;
  onChanged?: () => void;
  style?: React.CSSProperties;
}) {
  const [busy, setBusy] = useState(false);
  const status = task?.status as string | undefined;

  // 正常推进中的状态不占版面：只在这些「需要用户看一眼」的状态下渲染
  const interesting = [
    'COMMIT_UNCONFIRMED',
    'GENERATED',
    'FAILED',
    'TERMINATED',
    'PUSHED',
    'MR_CREATED',
    'CLAIMED',
  ].includes(status || '');
  if (!interesting) return null;

  const copy = codegenStatusCopy({
    status,
    commitSha: task?.commitSha,
    branchName: task?.branchName,
    errorMessage: task?.errorMessage || task?.failureReason || null,
    gateBlocked: Boolean(task?.gateBlocked),
    pathMissingCount: task?.pathMissingCount,
    totalFileCount: task?.totalFileCount,
    skillRunId: task?.skillRunId,
    retryable: task?.retryable,
    branchExistsEmpty: Boolean(task?.branchExistsEmpty),
  });

  // 已经是「已推送」且 sha 在，说明这条线正常走通了，不需要再占一张卡
  if (copy.showSuccessVisual) return null;

  const tone = copy.tone === 'error' ? 'error' : copy.tone === 'warning' ? 'warning' : 'info';

  const doVerifyCommit = async () => {
    setBusy(true);
    try {
      const resp = await codeGenApi.verifyCommit(task.id);
      const vo = resp?.data?.data;
      const fb = commitVerifyFeedback({ outcome: vo?.outcome, outcomeLabel: vo?.outcomeLabel });
      if (fb.tone === 'success') message.success(fb.message);
      else if (fb.tone === 'error') message.error(fb.message);
      else message.warning(fb.message);
      // 四种结论都会改变任务状态（认领成功→PUSHED，没落地→仍是可重试，对不上→人工处理），
      // 所以一律刷新，让页面显示后端算出来的真状态而不是前端猜的。
      onChanged?.();
    } catch {
      /* 全局错误提示已处理 */
    } finally {
      setBusy(false);
    }
  };

  const doRetry = async () => {
    setBusy(true);
    try {
      await codeGenApi.retry(task.id);
      message.success('已重新发起提交；重试不会产生重复 commit。');
      onChanged?.();
    } catch {
      /* 全局错误提示已处理 */
    } finally {
      setBusy(false);
    }
  };

  return (
    <Alert
      data-testid="codegen-commit-status"
      type={tone}
      showIcon
      style={{ marginBottom: 12, ...style }}
      message={
        <Space size={8} wrap>
          <Tag>{copy.badge}</Tag>
          <span style={{ fontWeight: 600 }}>{copy.title}</span>
        </Space>
      }
      description={
        <div style={{ fontSize: 12.5, lineHeight: 1.8 }}>
          {copy.detail && <div>{copy.detail}</div>}
          {(copy.canVerifyCommit || copy.canRetry) && (
            <div style={{ marginTop: 10 }}>
              <Space wrap>
                {copy.canVerifyCommit && (
                  <Button
                    type="primary"
                    size="small"
                    loading={busy}
                    onClick={doVerifyCommit}
                    data-testid="verify-commit-button"
                  >
                    核对提交
                  </Button>
                )}
                {copy.canRetry && task?.id != null && (
                  <Button size="small" loading={busy} onClick={doRetry} data-testid="retry-commit-button">
                    重试提交
                  </Button>
                )}
              </Space>
            </div>
          )}
        </div>
      }
    />
  );
}
