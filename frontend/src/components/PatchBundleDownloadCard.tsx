import React, { useState } from 'react';
import { Alert, Button, Space, message } from 'antd';
import { downloadBlob } from '../api';
import { codeGenApi } from '../api/codeGen';

/**
 * 路径C（半自动）形态1 —— 下载补丁包。
 *
 * <p><b>这是一个独立小卡，不是模式B 面板的一部分。</b>它必须在<b>两条渲染分支</b>里都能出现：</p>
 * <ol>
 *   <li>模式B 的登记/阻断态（原本就有的位置）；</li>
 *   <li><b>模式A 的身份阻断态</b>——路径C 的真实形状是「模式A 生成 → 身份 fail-closed 阻断 →
 *       任务 BLOCKED」。这是 PLATFORM 模式的任务，走的是 A 分支。</li>
 * </ol>
 *
 * <p><b>为什么不能继续把它写在模式B 面板里</b>：那样按钮在它唯一该出现的场景里根本渲染不出来。
 * 后端不看状态、BLOCKED 可用（{@code PatchBundleService.export} 只判断有没有落库产物），
 * 前端却按"这个面板属于模式B"把它关在门外——门开在了另一侧，功能等于没做。</p>
 *
 * <p><b>是否渲染由调用方按 {@code task.patchBundleAvailable} 判断</b>（后端按产物表算），
 * 不按 {@code mode} 也不按 {@code status}：{@code BLOCKED} 在两条链上同名不同义，
 * 而 V42 之前的老任务没有任何产物，画出一个"点了一定 409"的按钮比不画更糟。</p>
 */
export default function PatchBundleDownloadCard({ task }: { task: any }) {
  const [busy, setBusy] = useState(false);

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
        <span style={{ fontSize: 12, color: '#595959' }}>
          包内有 <code>README.md</code>（该敲的命令）、<code>patches/</code>（相对基线的补丁）、
          <code>files/</code>（完整内容）与 <code>manifest.json</code>。回查时会按 manifest
          逐文件比 sha256，改动一个字节都会被判不一致并点名路径。
        </span>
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
