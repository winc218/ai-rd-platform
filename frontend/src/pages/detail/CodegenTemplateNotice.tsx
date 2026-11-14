import React from 'react';
import { Alert } from 'antd';
import { codegenTemplateAlert } from '../../utils/codegenTemplate';
import type { CodegenProvenanceResult } from '../../utils/codegenTemplate';

/**
 * ⑤ 代码生成模式的「产出归属」说明条。
 *
 * <p><b>为什么单独成一个组件</b>：两处（模式A 面板、模式B 面板）都要说这件事，但说法不同——
 * 模式A 按后端运行时状态分「真实模型产出 / 演示生成器产出 / 来源未确认」三种，
 * 模式B 是「平台根本不产出代码」。共用 Alert 结构但不共用文案，
 * 避免把「用户自己在本地生成的代码」也诬告成平台产物。</p>
 *
 * <p>文案真值在 `utils/codegenTemplate.ts`，由 `scripts/codegen-template-contract.test.mjs`
 * 守着位置与措辞（两个方向都守：不许诬告真代码，也不许冒充真代码）。
 * 这里只负责接线，不写任何字面量。</p>
 *
 * @param mode 模式A / 模式B
 * @param provenance ⑤ 产出归属；模式A 必须传（漏传会落到「来源未确认」），模式B 忽略
 */
export default function CodegenTemplateNotice({
  mode,
  provenance,
}: {
  mode: 'PLATFORM' | 'LOCAL';
  provenance?: CodegenProvenanceResult | null;
}) {
  const a = codegenTemplateAlert(mode, provenance);
  return (
    <Alert
      data-testid="codegen-template-notice"
      type={a.type}
      showIcon
      style={{ marginBottom: 12 }}
      message={a.headline}
      description={<div style={{ fontSize: 12.5, lineHeight: 1.8 }}>{a.detail}</div>}
    />
  );
}
