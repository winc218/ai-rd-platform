import React, { useState } from 'react';
import { Alert, Button, Space, message } from 'antd';
import { downloadBlob } from '../api';
import { codeGenApi } from '../api/codeGen';
import { usePermission } from '../stores/auth';

/**
 * 路径C（半自动）形态1 —— 下载补丁包。
 *
 * <p>两条渲染分支都要能出现它：模式A 的身份阻断态（PLATFORM 任务，走 A 分支）与模式B 的登记链。</p>
 *
 * <h3>为什么按 patchBundleAvailable 判，而不是按状态</h3>
 * <p>状态回答不了「有没有产物」这件事：{@code FAILED} 既可能是生成失败、也可能是身份阻断；
 * {@code COMMIT_UNCONFIRMED} 也可能已经有产物；V42 之前的老任务甚至可能停在通过态却零产物。
 * 唯一可靠的判据是后端的 {@code patchBundleAvailable}（按 {@code code_gen_file} 有没有行算）。</p>
 *
 * <h3>身份阻断的任务为什么会显示「失败」</h3>
 * <p>{@code PlatformGenCoordinator.markTaskFailed} 把身份阻断落成 {@code FAILED}
 * （除非 outbox 显示提交可能已落地，那时是 {@code COMMIT_UNCONFIRMED}）。所以：
 * <b>失败的是"平台代你 push"这一步，生成本身是成功的、产物已经落库</b>。
 * 卡片里必须把这句话说出来——否则人看到"失败"就去重试，而重试会重新生成、覆盖这一版产物。</p>
 *
 * <h3>没有下载权限时不渲染</h3>
 * <p>端点要 {@code codegen:run} 或 {@code codegen:verify-branch}（源码全文，参照物是 {@code /outbox}）。
 * 前端必须与后端逐字对齐：让按钮「看不到」，而不是「看得到但点不动」——
 * 后者会让人以为是自己操作错了。</p>
 */
export default function PatchBundleDownloadCard({ task }: { task: any }) {
  // 与后端 @PreAuthorize("hasAnyAuthority('codegen:run','codegen:verify-branch')") 逐字对齐。
  // 注意 usePermission 只收一个权限点，不能写成"任一权限"的单个调用。
  const canDownload = usePermission('codegen:run') || usePermission('codegen:verify-branch');
  const [busy, setBusy] = useState(false);
  if (!canDownload) {
    return null;
  }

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
        <div style={{ fontSize: 12, color: '#595959' }}>
          {task?.status === 'FAILED' && (
            <div style={{ marginBottom: 4, color: '#ad6800' }}>
              任务状态是「失败」，但失败的是<b>平台代你 push</b> 这一步（提交身份未就绪，平台不代 push）；
              <b>生成本身是成功的</b>，产物已在库里，可导出本包在本机提交。
              直接重试会重新生成并覆盖这一版产物，建议先用这个包把活干完。
            </div>
          )}
          <span>
          包内有 <code>README.md</code>（该敲的命令）、<code>patches/</code>（相对基线的补丁）、
          <code>files/</code>（完整内容）与 <code>manifest.json</code>。回查时会按 manifest
          逐文件比 sha256，改动一个字节都会被判不一致并点名路径。
          </span>
        </div>
      }
    />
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
