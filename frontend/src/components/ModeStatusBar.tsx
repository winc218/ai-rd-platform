import React from 'react';
import { Tag, Tooltip } from 'antd';
import { modeLabel, modeTech, statusLabel, statusTech } from '../utils/statusText';

/**
 * ⑤ 页顶部的「当前模式 + 任务状态」一行。
 *
 * <h3>为什么抽成独立组件</h3>
 * <p>它原来是 `CodeGenModePanel` 里两行 JSX，混在一个带数据加载的容器里——
 * 那种位置没法写断言，于是枚举名又漏回正文里也没人发现（巡检 D4）。
 * 抽成纯展示组件后，`scripts/visible-copy-contract.test.mjs` 能用
 * `renderToStaticMarkup` 断言**真实 DOM 上用户读得到的字**。</p>
 *
 * <h3>技术标识为什么放浮层而不是删掉</h3>
 * <p>看到阻断的通常不是管理员（QA 的待办里就有阻断处置），他们要把现象说给厂商听时，
 * 唯一能对齐的词就是这个枚举名。中文占正文、枚举名进 `title`，两件事同时成立。</p>
 */
export interface ModeStatusBarProps {
  /** true = 模式A（平台自动生成）。 */
  isA: boolean;
  /** 当前任务状态（后端枚举值）；无任务时为 null。 */
  status?: string | null;
}

export function ModeStatusBar({ isA, status }: ModeStatusBarProps): React.ReactElement {
  return (
    // 不套 <Space>：它要嵌在调用方已有的 <Space wrap> 里，再套一层会多出一层 flex 容器
    <span
      data-testid="codegen-mode-status"
      style={{ display: 'inline-flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}
    >
      <b>当前模式：</b>
      {/* Tag 的 title 属性在浏览器里就是原生浮层：鼠标停一下就能看到枚举名 */}
      <Tooltip title={modeTech(isA)}>
        <Tag color={isA ? 'blue' : 'orange'} title={modeTech(isA)}>
          {modeLabel(isA)}
        </Tag>
      </Tooltip>
      <span style={{ fontSize: 12, color: '#8a9bb0' }} data-testid="codegen-status-text">
        状态{' '}
        <Tooltip title={statusTech(status)}>
          <span title={statusTech(status)} style={{ color: '#4a5b70' }}>
            {statusLabel(status)}
          </span>
        </Tooltip>
      </span>
    </span>
  );
}

export default ModeStatusBar;
