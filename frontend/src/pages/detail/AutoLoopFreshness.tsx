import React from 'react';
import { freshnessLine, FRESHNESS_CAVEAT } from './autoLoopCopy';

/**
 * ⑤⑥⑦ 面板标题下面那行「以上为最近一次执行结果（…）」。
 *
 * <p>单独成组件是为了能被真的渲染出来验证：这条判据如果只查源码里有没有某个字符串，
 * 把渲染删掉它照样是绿的（2026-11-29 变异实测过）。</p>
 */
export default function AutoLoopFreshness({ lastUpdatedAt }: { lastUpdatedAt?: string | null }) {
  const line = freshnessLine(lastUpdatedAt);
  if (!line) return null;
  return (
    <div data-testid="autoloop-freshness" style={{ marginTop: 10, fontSize: 12, color: '#8c8c8c' }}>
      {line}。{FRESHNESS_CAVEAT}
    </div>
  );
}
