import React from 'react';
import { Space, Tag, theme, Tooltip } from 'antd';
import { formatTime } from '../api/reject';
import { humanConfirmTriText, parseLevelMethodText, resolveHumanConfirm } from '../utils/specPreReview';

/**
 * 「需人工确认」标记的底色 `#fff7e6`（与 AI 模式徽标混合态同一常量，避免二次定义）。
 *
 * <p>对比度：与 `colorWarning` `#b45309` 实测 <b>4.71:1</b>，过 WCAG AA 正文。
 * 不用 `Tag color="orange"`：该预设实渲 `#d46b08` on `#fff7e6` 仅 3.34:1，不过 AA。</p>
 */
const HUMAN_CONFIRM_BG = '#fff7e6';

/**
 * 产物签名（后端 {@code AiArtifactSignature} 拼好的 8 字段）。
 *
 * <p>为什么由后端 join：产物表只有 `ai_mode` + `skill_run_id`，而签名条要的模型名 / token /
 * 耗时 / `skillCode@version` 都在 `skill_execution_log`；前端逐个面板再调一次留痕接口就是 N+1。</p>
 */
export interface ArtifactSignature {
  /** `MOCK` / `REAL`（空按 MOCK 呈现，历史行本来就都是 Mock）。 */
  aiMode?: string | null;
  modelName?: string | null;
  latencyMs?: number | null;
  promptTokens?: number | null;
  completionTokens?: number | null;
  skillCode?: string | null;
  skillVersion?: string | null;
  generatedAt?: string | null;
}

/**
 * 千分位格式化（token 数量要求 `1,834` 这种形态）。
 *
 * @param n 数值；null / undefined 原样返回 null（**不把缺失显示成 0**，缺失与 0 是两件事）
 */
export function fmtTokens(n?: number | null): string | null {
  if (n == null || !Number.isFinite(Number(n))) {
    return null;
  }
  return Number(n).toLocaleString('en-US');
}

/**
 * 耗时格式化：秒，保留一位小数（规格示例 `12.4s`）。
 *
 * @param ms 毫秒；缺失返回 null
 */
export function fmtLatency(ms?: number | null): string | null {
  if (ms == null || !Number.isFinite(Number(ms))) {
    return null;
  }
  return `${(Number(ms) / 1000).toFixed(1)}s`;
}

/** Mock 态的固定文案（§0.2 第 2 条，一字不差）。 */
export const SIGNATURE_MOCK_TEXT = '演示生成器 · 内容为拟真产出，非真实模型生成';

export interface ArtifactSignatureBarProps {
  /** 后端产物 VO 里的 `signature`；缺失时组件整体不渲染（不臆造五要素）。 */
  signature?: ArtifactSignature | null;
  /** 兼容：部分产物把 `aiMode` 放在顶层而非 signature 内。 */
  aiMode?: string | null;
  /**
   * 解析链判定「需人工确认」（L4/L5）。**三态**：`true` 需要 / `false` 查实不需要 /
   * `null` 未留痕（不知道）。
   *
   * <p>数据源是 `GET /ai/executions` 的 `needsHumanConfirm`（产物 VO 本身不含该字段）。
   * 三档都要能在界面上分辨——尤其是 `null`：它原来是和 `false` 撞在一起的，
   * 于是「没查到这条判定」被显示成「判定不需要」，用户直接跳过核对，故障被静默吞掉。
   * 统一由 `utils/specPreReview.ts` 的 `resolveHumanConfirm` / `HUMAN_CONFIRM_TRI_STATE`
   * 出口，调用点不许再写 `=== true` 或 `Boolean(...)`。</p>
   */
  needsHumanConfirm?: boolean | null;
  /** 解析级别（1~5），用于标记文案；仅在 `needsHumanConfirm` 为真时有意义。 */
  parseLevel?: number | null;
}

/**
 * 产物签名条（§0.2 第 2 条「一眼可见」位置之二）。
 *
 * <p>真实态固定格式：`真实生成 · {模型} · {耗时} · 输入 {N} / 输出 {M} tokens ·
 * {skillCode}@{version} · {时间}`。任一要素缺失都**显式标注「缺失」**而不是省略——
 * 产品口径是"真实模式下五要素缺任一 → 该产物判不合格"，藏起来就验收不出来。</p>
 *
 * <p>Mock 态固定文案：`演示生成器 · 内容为拟真产出，非真实模型生成`。</p>
 */
export default function ArtifactSignatureBar({
  signature,
  aiMode,
  needsHumanConfirm,
  parseLevel,
}: ArtifactSignatureBarProps) {
  const { token } = theme.useToken();
  const sig = signature || null;
  // 来源未知（既无 signature 也无顶层 aiMode）→ 不渲染，避免编造
  const mode = (sig?.aiMode || aiMode || '').toUpperCase();
  if (!mode) {
    return null;
  }

  /**
   * 「需人工确认」标记（L4/L5）。
   *
   * <p>独立于模式：Mock 产物也可能是低质量解析（虽然是确定性数据，但标记仍要显示，
   * 否则真实接入后用户会以为「以前不用核对，现在也不用」）。</p>
   *
   * <p><b>为什么不用 `Tag color="orange"`</b>：AntD 该预设实测渲染色为 `#d46b08`，
   * 落在 `#fff7e6` 浅底上只有 <b>3.34:1</b>，不过 WCAG AA 正文 4.5:1。
   * 改用与 AI 模式徽标混合态同一套色（底 `#fff7e6` + 字 `colorWarning` `#b45309` = <b>4.71:1</b>），
   * 既够对比度，又让「警示性弱标注」在全站只有一种配色语言。</p>
   */
  const tri = resolveHumanConfirm(needsHumanConfirm);
  const triText = humanConfirmTriText(tri);
  const humanFlag = tri === true ? (
    <Tooltip
      // 级别未知时不许出现任何 L 数字，也不许写成「L4/L5」这种区间猜测——
      // 那是把不确定渲染成看起来像事实的东西。
      // 已知时同样不能写死过程：L4 是字段级正则，L5 是「全部失败、只剩原文」，
      // 两者相反；过程说明一律由 parseLevelMethodText 按级别算出来。
      title={`该产物的解析链${parseLevel
        ? `命中 L${parseLevel}（${parseLevelMethodText(parseLevel)}）`
        : '判定需人工核对，解析级别未记录'}，`
        + '存在字段缺失或错位风险。确认为最终结果前请先核对内容。'}
    >
      <span
        data-testid="needs-human-tag"
        style={{
          display: 'inline-flex',
          alignItems: 'center',
          height: 20,
          lineHeight: '18px',
          padding: '0 8px',
          marginInlineStart: 8,
          borderRadius: 999,
          border: `1px solid ${token.colorWarning}`,
          background: HUMAN_CONFIRM_BG,
          color: token.colorWarning,
          fontSize: 12,
          whiteSpace: 'nowrap',
        }}
      >
        需人工确认{parseLevel ? ` · L${parseLevel}` : ''}
      </span>
    </Tooltip>
  ) : tri === null ? (
    // 「未留痕」必须显示出来。原来这里因为 `=== true` 的判断，null 直接走 null 分支
    // ——于是「没查到这条判定」和「查实不需要」在界面上完全一样，都是什么都不显示。
    // 「不需要」可以安静地不显示，因为那是查过之后的结论；「不知道」必须说出来。
    <Tooltip title={triText.hint}>
      <span
        data-testid="needs-human-unknown-tag"
        style={{
          display: 'inline-flex',
          alignItems: 'center',
          height: 20,
          lineHeight: '18px',
          padding: '0 8px',
          marginInlineStart: 8,
          borderRadius: 999,
          border: `1px solid ${token.colorBorder}`,
          background: token.colorFillQuaternary,
          color: token.colorTextTertiary,
          fontSize: 12,
          whiteSpace: 'nowrap',
        }}
      >
        {triText.tag}
      </span>
    </Tooltip>
  ) : null;

  if (mode !== 'REAL') {
    // 空白 ai_mode 按 MOCK 呈现，但要加 `?` 说明「来源未记录」（§3.2 第 4 条）
    const unknown = !sig?.aiMode && !aiMode;
    return (
      <div className="artifact-signature" data-testid="artifact-signature" data-signature-mode="MOCK">
        <span>{SIGNATURE_MOCK_TEXT}</span>
        {unknown && (
          <Tooltip title="该产物的来源字段为空（异常数据），按演示产出呈现。">
            <span style={{ marginLeft: 6, color: 'var(--aird-text-tertiary)' }}>?</span>
          </Tooltip>
        )}
        {humanFlag}
      </div>
    );
  }

  const model = sig?.modelName?.trim() || '模型未知';
  const latency = fmtLatency(sig?.latencyMs);
  const prompt = fmtTokens(sig?.promptTokens);
  const completion = fmtTokens(sig?.completionTokens);
  const skill = sig?.skillCode
    ? `${sig.skillCode}@${sig.skillVersion || '?'}`
    : 'Skill 未记录';
  const time = sig?.generatedAt ? formatTime(sig.generatedAt) : '时间未记录';

  /**
   * 真实态要素缺失清单（给用户与验收一张明牌：缺哪项就写哪项缺失）。
   *
   * <p>`latencyMs` 的 H3 硬判据是 ≥300ms，这里只做展示，不在此处判失败——
   * 判定归测试与验收脚本。</p>
   */
  const missing: string[] = [];
  if (!sig?.modelName) missing.push('模型名');
  if (sig?.latencyMs == null) missing.push('耗时');
  if (sig?.promptTokens == null && sig?.completionTokens == null) missing.push('token 用量');
  if (!sig?.skillCode) missing.push('Skill 版本');

  return (
    <div className="artifact-signature" data-testid="artifact-signature" data-signature-mode="REAL">
      <Space size={6} wrap={false}>
        <span>真实生成</span>
        <span className="sig-sep">·</span>
        <span>{model}</span>
        <span className="sig-sep">·</span>
        <span>{latency ?? <em className="sig-missing">耗时缺失</em>}</span>
        <span className="sig-sep">·</span>
        <span>
          输入 {prompt ?? '—'} / 输出 {completion ?? '—'} tokens
        </span>
        <span className="sig-sep">·</span>
        <span>{skill}</span>
        <span className="sig-sep">·</span>
        <span>{time}</span>
        {missing.length > 0 && (
          <Tooltip
            title={`该产物真实生成，但留痕缺少：${missing.join('、')}。`
              + '产品口径要求真实模式下五要素齐全，缺失项需排查后端留痕是否写全。'}
          >
            <Tag color="warning" style={{ marginInlineStart: 4, marginInlineEnd: 0 }}>
              留痕缺 {missing.length} 项
            </Tag>
          </Tooltip>
        )}
        {humanFlag}
      </Space>
    </div>
  );
}
