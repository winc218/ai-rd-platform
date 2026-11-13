import React from 'react';
import { theme, Tooltip } from 'antd';

/**
 * AI 模式三态徽标（v1.2 真实接入 §5.3 / UI 组件规格 `docs/design/v1.1/v1.2-AI模式徽标组件规格.md`）。
 *
 * <p><b>数据源纪律</b>：三态**只由后端下发判定**，本组件不推断任何模式（不看 baseUrl、不看配置）。
 * 调用方（{@link useAiMode}）负责把 `runtime-status.mode` 与逐阶段 `applied` 折算成
 * {@link AiBadgeMode}；折算规则见该 hook 注释，禁止在本组件内重算。</p>
 *
 * <p><b>配色纪律</b>：除混合态底色 {@link AI_MODE_MIXED_BG} 外，全部经 `theme.useToken()`
 * 读已有 token，<b>不新增全局 token</b>（`tokens-B.json` 必须零变化）。</p>
 */
export type AiBadgeMode = 'REAL' | 'MIXED' | 'MOCK';

/**
 * 混合态底色 `#fff7e6`（本文件唯一字面色值）。
 *
 * <p>来源：v1.2 AI 接入验收口径 §5.3，产品经理定稿；UI 规格 §2.1 复核。
 * <b>为什么不走 token</b>：`colorWarningBg` 是 AntD 的全局 colorMap token，由 `colorWarning`
 * 派生、被 `alert` / `notification` 读取。本主题下若全局定义它，30 处
 * `<Alert type="warning">` 底色会从 `#f5ebdc` 变成 `#fff7e6`，属 v1.1 已验收视觉的范围外回归。</p>
 *
 * <p>对比度：与字色 `colorWarning` `#b45309` 实测 <b>4.71:1</b>，过 WCAG AA 正文 4.5:1
 * （改用浅蓝底 `#eef4fb` 只有 4.54:1，余量 0.04 不足，已弃用）。</p>
 *
 * <p>退役条件：若日后 `colorWarningBg` 作为全局 token 正式立项并通过 30 处 Alert 的影响评估，
 * 本常量替换为 `token.colorWarningBg`。</p>
 */
const AI_MODE_MIXED_BG = '#fff7e6';

/**
 * 圈号字符 ①~⑪（与详情页阶段轨一致，规格要求不用 1/2/3）。
 *
 * @param n 阶段序号，1 起
 */
function circled(n: number): string {
  // U+2460 = ①；11 个阶段落在 U+2460..U+246A
  return n >= 1 && n <= 20 ? String.fromCharCode(0x2460 + n - 1) : String(n);
}

/** 混合态括号内的阶段编号上限：超过则改「共 N 个阶段」，避免整条徽标挤掉右侧操作区。 */
const MAX_LISTED_STAGES = 6;

export interface AiModeBadgeProps {
  mode: AiBadgeMode;
  /**
   * 仍为 Mock 的阶段序号（1 起，升序）。仅 `mode === 'MIXED'` 时有意义。
   * 由后端 `stageSkills[].applied === false` 折算而来，**不得写死**。
   */
  mockStageOrders?: number[];
  /** 已配置的模型名（全真实态展示用；缺失时退化为「真实 AI」不带模型名）。 */
  modelName?: string | null;
  /** 单测/调试用的固定 title；缺省用规格规定的那句 tooltip。 */
  tooltipTitle?: string;
}

/** 规格固定 tooltip 文案（§5.3 规则三第 3 条：这句必须有，避免被误读为全部真实）。 */
const DEFAULT_TOOLTIP =
  '未接入真实模型的阶段仍由演示生成器产出，内容为拟真数据，不代表模型能力。';

/**
 * 三态徽标：高 22 / 字号 12 / `nowrap` / `flex: 0 0 auto`，三档（1440/2048/2560）不换行、页头高度不变。
 */
export default function AiModeBadge({
  mode,
  mockStageOrders,
  modelName,
  tooltipTitle,
}: AiModeBadgeProps) {
  const { token } = theme.useToken();

  const style = ((): { bg: string; fg: string; bd: string } => {
    if (mode === 'REAL') {
      return { bg: token.colorPrimaryBg, fg: token.colorPrimary, bd: token.colorPrimary };
    }
    if (mode === 'MIXED') {
      return { bg: AI_MODE_MIXED_BG, fg: token.colorWarning, bd: token.colorWarning };
    }
    // MOCK：字色必须 colorTextSecondary；colorTextTertiary #7b8a9b on #f4f7fb 仅 3.28:1，不过 AA
    return { bg: token.colorFillAlter, fg: token.colorTextSecondary, bd: token.colorBorderSecondary };
  })();

  const text = ((): string => {
    if (mode === 'REAL') {
      const model = (modelName || '').trim();
      return model ? `真实 AI · ${model}` : '真实 AI';
    }
    if (mode === 'MIXED') {
      const orders = (mockStageOrders || []).filter((n) => Number.isFinite(n) && n > 0);
      const listed = orders.length > MAX_LISTED_STAGES
        ? `共 ${orders.length} 个阶段`
        : orders.map(circled).join('');
      // 极端情况：判定为混合却没有可展示的阶段（后端数据不全）→ 不编造编号，只说"部分阶段"
      return `真实 AI（部分阶段仍为演示：${listed || '部分阶段'}）`;
    }
    return '演示生成器 · 当前全链路为拟真产出';
  })();

  return (
    <Tooltip title={tooltipTitle || DEFAULT_TOOLTIP}>
      <span
        className="ai-mode-badge"
        data-testid="ai-mode-badge"
        data-ai-mode={mode}
        style={{
          display: 'inline-flex',
          alignItems: 'center',
          height: 22,
          lineHeight: '22px',
          padding: '0 8px',
          borderRadius: 999,
          border: `1px solid ${style.bd}`,
          background: style.bg,
          color: style.fg,
          fontSize: 12,
          fontWeight: 400,
          whiteSpace: 'nowrap',
          flex: '0 0 auto',
          maxWidth: '100%',
          overflow: 'hidden',
          textOverflow: 'ellipsis',
        }}
      >
        {text}
      </span>
    </Tooltip>
  );
}
