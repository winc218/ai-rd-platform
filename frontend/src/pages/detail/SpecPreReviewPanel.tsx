import React, { useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Empty, List, Space, Spin, Tag, Tooltip, Typography, theme } from 'antd';
import { ExperimentOutlined, HistoryOutlined, ReloadOutlined } from '@ant-design/icons';
import { requirementApi } from '../../api';
import AiModeBadge from '../../components/AiModeBadge';
import {
  HUMAN_REVIEWED_LABEL,
  PRE_REVIEW_TRIGGER_HINT,
  PRE_REVIEW_TRIGGER_LABEL,
  humanConfirmTriText,
  normalizePreReview,
  persistedPreReviewOf,
} from '../../utils/specPreReview';
import type { PreReviewResult, PreReviewDecisionTone } from '../../utils/specPreReview';

/**
 * `conditional` 档（中间态：需补充后复审 / 有条件通过）的组件层色对。
 *
 * <p>与 `ArtifactSignatureBar.tsx:11` 的 `HUMAN_CONFIRM_BG` 一样是组件层常量，
 * <b>不往 `tokens-B.json` 加东西</b>（那份文件是本项目视觉基线，改动要单独评审）。</p>
 *
 * <p>为什么不复用「需人工确认」徽标的 `#fff7e6 + #b45309`：两者在 `SpecPanel.tsx` 里
 * 同屏上下相邻（`:161` 与 `:189`），同色同形会让「解析质量差」和「建议补充后复审」
 * 看起来是同一件事。见下方 `toneStyle` 的大段注释。</p>
 *
 * <p><b>边框为什么等于字色</b>（规格 §3.3 定稿，四档统一一条规则，零新增色值）：
 * 参照系是<b>卡片白底</b>，不是胶囊自身底 —— `#fffbeb` 胶囊底 vs 白卡片只有
 * <b>1.037:1</b>，胶囊在白卡片上形不成可见边界，用户看到的边界 100% 来自那条 1px 边框。
 * 按 WCAG 1.4.11 非文本元素 3:1 判，「边框 vs 内侧底」和「边框 vs 外侧白」取较小值：
 * `#fcd34d` 1.39:1、`#f0d9a8` 1.33:1（浅金，等于没画框）；
 * <b>`#92400e` 6.84:1 / 7.09:1</b>（定稿值，且与徽标边框不同族）。
 * 用同字色还有个额外好处：少一个常量，改色只改一处。</p>
 */
const CONDITIONAL_FG = '#92400e';
const CONDITIONAL_BG = '#fffbeb';

/**
 * `pass` 档色值。
 *
 * <p><b>边框 = 字色</b>（与 `reject` 同一条规则，见文件头）：`#0958d9` 在 `#e6f4ff` 上是
 * <b>5.50:1</b>、在白卡片上是 <b>6.16:1</b>，取较小值 5.50:1 仍远超 WCAG 1.4.11 的 3:1。
 * 原来的 `#91caff` 边框只有 1.74:1（vs 白）——那不是「浅一点的边框」，那是**没有边界**，
 * 用户看到的是「一团浅蓝底」而不是一个胶囊。</p>
 */
const PASS_BG = '#e6f4ff';
const PASS_FG = '#0958d9';

/** `reject` 档底。字色/边框走 `token.colorError`（`tokens-B.json` 里统一管理，不硬编码）。 */
const REJECT_BG = '#fef2f2';

/**
 * 结论标签的配色。
 *
 * <p><b>为什么不用 `Tag color="gold"` / `color="volcano"` 这两个预设名</b>：
 * 实测（`docs/design/v1.2-预评审结论四态配色规格.md` §5.1）AntD 预设名的渲染色是
 * `gold #d48806` 落在 `#fffbe6` 上只有 <b>2.76:1</b>、`volcano #d4380d` 落在 `#fff2e8` 上
 * 只有 <b>4.37:1</b>，都不过 WCAG AA 正文 4.5:1。预设名只是<b>色相对</b>，明度不一定达标。</p>
 *
 * <p><b>`conditional` 为什么不用 `#b45309 on #fff7e6`</b>：那一对已经被
 * `ArtifactSignatureBar.tsx:114-132` 的「需人工确认」徽标占用，而两个元素在
 * `SpecPanel.tsx` 里是同屏上下相邻的（`:161` 签名条、`:189` 预评审块）。同色、同圆角、
 * 同字号的胶囊并排出现，一个说「产物解析质量差要人工核对」、一个说「AI 建议补充后复审」，
 * 语义不同却长得一样 —— 用户会把它们读成同一件事。所以 `conditional` 换成
 * `#92400e on #fffbeb`（<b>6.84:1</b>），`#fff7e6 + #b45309` 留给那个已验收的徽标。
 * 备选值实测：`gold-7 #ad6800` 只有 4.25:1 不过 AA；`gold-8 #874d00` 够 6.53:1 但深到发黑、金色感丢失。</p>
 *
 * <p>这四个值是从 `theme.useToken()` 读的既有 token（不新增全局 token，`tokens-B.json` 零变化）。
 * 对比度：pass 5.50:1（`blue` 预设渲染色 `#0958d9`/`#e6f4ff`）、conditional 6.84:1、
 * reject 5.91:1、neutral 4.68:1，全部过 AA。</p>
 *
 * <p><b>`pass` 必须是蓝不是绿</b>：站内 `green` 28 处全是「已成立」语义（已确认/通过/成功），
 * AI 建议用绿等于把建议说成结论；`blue` 是「AI 说的 / 平台注入」，正好是这一层。
 * 而且 `green` 预设 `#389e0d` on `#f6ffed` 只有 3.37:1，本身也没过 AA —— 两条独立理由。</p>
 */
function toneStyle(tone: PreReviewDecisionTone, token: {
  colorPrimary: string;
  colorWarning: string;
  colorError: string;
  colorTextSecondary: string;
  colorFillAlter: string;
}): React.CSSProperties {
  const base: React.CSSProperties = {
    display: 'inline-flex',
    alignItems: 'center',
    height: 22,
    lineHeight: '20px',
    padding: '0 8px',
    margin: 0,
    borderRadius: 4,
    border: '1px solid',
    fontSize: 12,
    whiteSpace: 'nowrap',
  };
  switch (tone) {
    case 'pass':
      // 边框 = 字色（5.50:1 on 自身底 / 6.16:1 vs 白，取小值仍远超 1.4.11 的 3:1）。
      return { ...base, borderColor: PASS_FG, background: PASS_BG, color: PASS_FG };
    case 'conditional':
      // 边框 = 字色（6.84:1 on 自身底 / 7.09:1 vs 白）；底色刻意避开「需人工确认」徽标。
      return { ...base, borderColor: CONDITIONAL_FG, background: CONDITIONAL_BG, color: CONDITIONAL_FG };
    case 'reject':
      // 边框 = 字色 = token.colorError（设计系统统一管理，不硬编码）。
      // 底色用具名常量 REJECT_BG —— 设计 token 里没有浅红底这一项，它只能是组件层常量，
      // 但值照样被断言钉着：挪出分支不等于绕过断言。
      return { ...base, borderColor: token.colorError, background: REJECT_BG, color: token.colorError };
    default:
      return {
        ...base,
        borderColor: 'transparent',
        background: token.colorFillAlter,
        color: token.colorTextSecondary,
      };
  }
}

/**
 * ③ 需规评审 · 「AI 预评审意见」块（v1.2）。
 *
 * <p><b>产品硬判据</b>（`docs/product/v1.2-AI真实接入验收口径.md` §5.2 第 3 条 /
 * §7 DoD 第 7 条）：本阶段页面必须<b>同时</b>呈现「AI 预评审意见」与「人工确认动作」两块，
 * <b>不允许</b>把 AI 预评审渲染成「已评审通过」；人工未点确认前阶段状态不得是已通过。</p>
 *
 * <p>因此本组件刻意<b>只在面板内展示 AI 的意见</b>，把「确认 / 打回」留给页面右上角
 * 既有的 {@code ConfirmBar}（那里才是状态机的唯一入口）。块内用一句
 * {@code humanActionHint} 把用户指过去——「AI 说了什么」和「人点了什么」在视觉上
 * 必须是两件不同的事，不能合成一个绿勾。</p>
 *
 * <p><b>为什么不自动请求</b>：真实模型一次约 16 秒且计费。页面打开就打，等于用户
 * 每翻一次需求就付一次钱。必须由用户点按钮触发。</p>
 *
 * <p><b>为什么与正文编辑器并存</b>：AI 意见要看，正文也要能改，两者不是替代关系。
 * 这块挂在签名条之后、编辑器之前，不占用「保存编辑 / 导出需规」的位置。</p>
 */
export interface SpecPreReviewPanelProps {
  requirementId: number;
  /** 当前需规版本（用于提示「这份意见评的是哪一版」）。 */
  specVersion?: number | null;
  /** 是否已有需规正文（无正文时后端会 404，故先置灰按钮）。 */
  hasSpec: boolean;
  /**
   * 读侧带回的上次预评审（`GET /spec` 的 `preReview`）。
   *
   * <p>没有它，刷新页面后这一块就回到空态——用户看到的是「没评过」，
   * 而库里明明有一条。契约见 `utils/specPreReview.ts#persistedPreReviewOf`。</p>
   */
  preReview?: unknown;
}

/** 按 HTTP 状态码给出**可操作**的失败提示（silent 请求，全局不弹窗）。 */
function failureText(err: any): { title: string; hint: string } {
  const status = err?.response?.status;
  if (status === 503) {
    return {
      title: '真实模型当前不可用',
      hint: '后端返回 503：模型配置未启用或无可用凭据。请管理员在「系统设置 · 模型配置」检查后再试；'
        + '系统不会伪造意见（真实失败不静默回退演示）。',
    };
  }
  if (status === 502) {
    return {
      title: '模型输出未能解析',
      hint: '后端返回 502：模型回复不符合预评审结构，本次已留痕为失败。'
        + '可以重试一次；连续失败请把留痕 id 报给后端排查 prompt。',
    };
  }
  if (status === 409) {
    return {
      title: '当前状态不允许预评审',
      hint: '后端返回 409，多半是需规尚未生成或状态已推进。请先确认需规正文存在。',
    };
  }
  if (status === 404) {
    return {
      title: '需规尚不存在',
      hint: '该需求还没有需规文档，无法预评审。',
    };
  }
  if (err?.code === 'ECONNABORTED' || status === 504) {
    return {
      title: '等待超时（未拿到结论）',
      hint: '真实模型调用超过前端等待上限。这不代表失败已经确认——'
        + '请稍后重新发起一次，或到「操作记录 · AI 执行」查看本次留痕结果。',
    };
  }
  return {
    title: '预评审请求失败',
    hint: err?.response?.data?.message || err?.message || '未知错误，请查看浏览器控制台与后端日志。',
  };
}

export default function SpecPreReviewPanel({
  requirementId,
  specVersion,
  hasSpec,
  preReview,
}: SpecPreReviewPanelProps) {
  /** 配色统一走 token：不新增全局 token，`tokens-B.json` 零变化。 */
  const { token } = theme.useToken();
  /** `null` = 用户还没点（不发任何请求）。 */
  const [result, setResult] = useState<PreReviewResult | null>(null);
  const [loading, setLoading] = useState(false);
  const [failure, setFailure] = useState<{ title: string; hint: string } | null>(null);
  /** 这份意见评的是哪一版（回包里的 specVersion 优先）。 */
  const [evaluatedVersion, setEvaluatedVersion] = useState<number | null>(null);
  /** 展示的是「上一次预评审的留痕」还是「本次刚跑的」——这两件事在界面上必须能分开。 */
  const [seeded, setSeeded] = useState(false);
  /**
   * 用户一旦自己发起过，就不再拿历史留痕覆盖他的结果。
   *
   * <p>为什么需要这个 ref：`preReview` 是父组件异步取回的，可能在用户已经点了
   * 「发起预评审」之后才到。那时若再用它播种，会把用户刚看到的结果换回旧的那条，
   * 而且没有任何提示——比空态更糟。</p>
   */
  const hasRunRef = useRef(false);

  /**
   * 读侧留痕播种：刷新页面后仍能看到上次意见。
   *
   * <p>这是「刷新即空态」那个洞的正面——洞的反面不是"多发一次请求"，
   * 而是"把库里已有的东西读出来"。三类结果各自的处置见
   * {@link persistedPreReviewOf}：opinion 渲染、noOpinion 说明原因、none 保持空态。</p>
   */
  useEffect(() => {
    if (hasRunRef.current) {
      return;
    }
    const persisted = persistedPreReviewOf(preReview);
    if (persisted.kind === 'opinion') {
      setResult(persisted.result);
      setEvaluatedVersion(persisted.result.specVersion);
      setFailure(null);
      setSeeded(true);
    } else if (persisted.kind === 'noOpinion') {
      // 失败/未完成：说清原因，而不是显示成"没评过"。
      // 空态会让人以为系统没给结论；实际上给过，只是这次挂了。
      setResult(null);
      setFailure({ title: persisted.title, hint: persisted.hint });
      setSeeded(true);
    }
    // kind === 'none'：保持空态。没有留痕就是没有，不编一条出来。
  }, [preReview]);

  const run = async () => {
    hasRunRef.current = true;
    setSeeded(false);
    setLoading(true);
    setFailure(null);
    try {
      const resp = await requirementApi.preReviewSpec(requirementId);
      const data = resp?.data?.data ?? null;
      // 回包为空也要渲染：至少让用户看到「AI 没给出结论」，而不是空白块
      const normalized = normalizePreReview(data);
      setResult(normalized);
      setEvaluatedVersion(normalized.specVersion);
    } catch (err: any) {
      setResult(null);
      setFailure(failureText(err));
    } finally {
      setLoading(false);
    }
  };

  // 需规版本与「这份意见评的版本」不一致 → 意见可能过期，必须说出来
  const staleVersion = result != null
    && evaluatedVersion != null
    && specVersion != null
    && Number(evaluatedVersion) !== Number(specVersion);

  const header = (
    <Space wrap>
      <ExperimentOutlined />
      <span>{result ? result.title : 'AI 预评审意见'}</span>
      {result && <AiModeBadge mode={result.badgeMode} modelName={result.modelName} />}
      {/* 「来自上次」必须显式说出来：否则用户分不清这是刚跑出来的，还是刷新前就有的。 */}
      {result && seeded && (
        <Tooltip title="这条意见来自上一次预评审的留痕，不是本次点击产生的；刷新前后内容一致">
          <Tag icon={<HistoryOutlined />} data-testid="pre-review-seeded">来自上次预评审</Tag>
        </Tooltip>
      )}
      {result && evaluatedVersion != null && <Tag>评的是 v{evaluatedVersion}</Tag>}
      {result && result.needsHumanConfirm === true && (
        <Tooltip title={`解析链判定本次输出需人工核对（${result.parseLevelText}）`}>
          {/* 级别文案由 utils 统一出（parseLevelText），面板不自己算 ——
              同一个 null 原来 utils 算 0、这里算 5，同一份数据两个答案。

              AC-19（30 号文 :1439）：**不许用 AntD 的橙色预设**。它实渲
              `#d46b08`，on `#fff7e6` 仅 3.34:1，不过 AA。这里改用与 `ArtifactSignatureBar`
              同一对色（底 `#fff7e6` + 字 `colorWarning` `#b45309` = 4.71:1）——
              两处说的是同一句话「需人工核对」，就该只有一种配色。

              （这段注释刻意不写出被禁的那个字面量：AC-19 判据是一条 grep，
              注释里写一遍会让它永远红，然后没人再信它。）

              刻意**不换一个 AntD 预设色顶替**（`gold` 之类）：那不是修好，是把一个
              没算过的对比度换成另一个没算过的。也不用 `Tag color="default"`——
              中性色让这句话和「评的是 v3」这种纯信息标签长得一样，反而更难分辨。 */}
          <Tag
            data-testid="pre-review-needs-human-tag"
            style={{
              marginInlineEnd: 0,
              border: `1px solid ${token.colorWarning}`,
              background: '#fff7e6',
              color: token.colorWarning,
            }}
          >
            {result.humanConfirmBadge}
          </Tag>
        </Tooltip>
      )}
      {/* 三态第三档：`null` = 未留痕（后端 UNKNOWN）。它必须**沉默但可见**——
          `false`（查实不需要）可以什么都不显示，`null` 不行：不显示就和 `false` 撞了，
          用户会以为系统查过。
          这里原来写的是 `result.needsHumanConfirm &&`（纯真值短路），null 直接走空分支，
          而这一处既不是 `Boolean(` 也不是 `??`，两种扫描正则都没抓到它——
          所以它不是「漏了一个文件」，是「漏了一种写法」。 */}
      {result && result.needsHumanConfirm === null && (
        <Tooltip title={humanConfirmTriText(null).hint}>
          <Tag data-testid="pre-review-human-unknown" color="default">
            {result.humanConfirmUnknownText}
          </Tag>
        </Tooltip>
      )}
      {staleVersion && (
        <Tooltip title={`当前正文已是 v${specVersion}，这份意见评的是 v${evaluatedVersion}`}>
          <Tag color="gold">意见可能已过期</Tag>
        </Tooltip>
      )}
    </Space>
  );

  const trigger = (
    <Tooltip title={PRE_REVIEW_TRIGGER_HINT}>
      <Button
        type={result ? 'default' : 'primary'}
        size="small"
        icon={result ? <ReloadOutlined /> : <ExperimentOutlined />}
        loading={loading}
        disabled={!hasSpec}
        onClick={run}
      >
        {result ? '重新发起预评审' : PRE_REVIEW_TRIGGER_LABEL}
      </Button>
    </Tooltip>
  );

  return (
    <Card
      size="small"
      data-testid="spec-pre-review-panel"
      style={{ marginBottom: 12 }}
      title={header}
      extra={trigger}
    >
      {!hasSpec && (
        <Alert
          type="info"
          showIcon
          message="需规尚未生成，暂无可预评审的内容"
          description="等 ② 需规生成完成后，本块才可发起 AI 预评审。"
        />
      )}

      {hasSpec && loading && (
        <div style={{ padding: '16px 0', textAlign: 'center' }}>
          <Spin />
          <div style={{ marginTop: 8, fontSize: 12.5, color: '#5f7183' }}>
            正在调用真实模型（约 16 秒）… 期间可继续查看正文，不会自动刷新。
          </div>
        </div>
      )}

      {hasSpec && !loading && failure && (
        <Alert
          type="error"
          showIcon
          message={failure.title}
          description={
            <Space direction="vertical" size={4}>
              <span style={{ fontSize: 12.5 }}>{failure.hint}</span>
              <Button size="small" onClick={run}>重试</Button>
            </Space>
          }
        />
      )}

      {hasSpec && !loading && !failure && !result && (
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description={
            <span style={{ fontSize: 12.5 }}>
              尚未发起 AI 预评审。点右上角按钮后，AI 会给出一份<b>建议</b>，
              最终结论仍由人工拍板。
            </span>
          }
        />
      )}

      {hasSpec && !loading && result && (
        <div data-testid="spec-pre-review-body">
          {/* 演示产出必须自报家门，不能让人误以为看到了模型能力 */}
          {result.isDemo && (
            <Alert
              type="info"
              showIcon
              style={{ marginBottom: 10 }}
              message={result.demoNote}
              description="后端本次回包的 aiMode 不是 REAL。意见内容来自演示生成器，不代表模型能力，不能作为评审依据。"
            />
          )}

          {/* 结论 + 分数：一律「建议」口径。
              配色走 decisionTone 而不是枚举等值判断——真实回包的 decision 是
              「不通过，需修改后重新评审」这类自由文本，拿 'PASS' 比会永远落进 else。 */}
          <Space wrap size={8} style={{ marginBottom: 8 }}>
            <span
              data-testid="decision-tone-tag"
              data-tone={result.decisionTone}
              style={toneStyle(result.decisionTone, token)}
            >
              {result.decisionLabel}
            </span>
            <Tag>{result.score == null ? 'AI 未给评分' : `建议评分 ${result.score} / 100`}</Tag>
            {result.finalDecisionByHuman && <Tag color="green">拍板权：人工</Tag>}
          </Space>

          {/* 归属说明：无论后端给什么，这句都必须出现 */}
          <Alert
            type="warning"
            showIcon
            style={{ marginBottom: 10 }}
            message={result.finalDecisionLabel}
            description={result.humanActionHint}
          />

          {/* L4/L5 降级：明确告知确认前要做什么（对应后端 409） */}
          {result.needsHumanConfirm === true && (
            <Alert
              type="error"
              showIcon
              style={{ marginBottom: 10 }}
              message={`本次意见${result.parseLevelText}，需人工核对后才能确认`}
              description={
                <span style={{ fontSize: 12.5 }}>
                  {result.humanConfirmNote}
                  {' '}勾选项在页面右上角确认弹窗内，标签为「{HUMAN_REVIEWED_LABEL}」。
                </span>
              }
            />
          )}
          {/* 三态第三档：未留痕。用 warning 不是 error——
              我们不知道要不要核对，不等于「已判定要核对」。
              error 是给「结论已知且是坏消息」用的，这里没有结论。 */}
          {result.needsHumanConfirm === null && (
            <Alert
              data-testid="pre-review-human-unknown-alert"
              type="warning"
              showIcon
              style={{ marginBottom: 10 }}
              message="本次预评审未留下「是否需人工确认」的判定（未留痕）"
              description={
                <span style={{ fontSize: 12.5 }}>
                  {humanConfirmTriText(null).hint}
                  {' '}如果你要拿这份意见做阶段决策，请自行人工核对内容后再确认。
                </span>
              }
            />
          )}

          {result.summary && (
            <Typography.Paragraph style={{ marginBottom: 10, fontSize: 13 }}>
              <b>总体结论：</b>{result.summary}
            </Typography.Paragraph>
          )}

          {/* 问题清单逐条列出；为空也要说清楚为什么空 */}
          <div style={{ marginBottom: 10 }}>
            <b style={{ fontSize: 13 }}>问题清单（{result.issues.length} 条）</b>
            {result.issues.length === 0 ? (
              <div style={{ fontSize: 12.5, color: '#5f7183', marginTop: 4 }}>
                {result.emptyIssuesText}
              </div>
            ) : (
              <List
                size="small"
                dataSource={result.issues}
                renderItem={(it, idx) => (
                  <List.Item style={{ padding: '4px 0', fontSize: 12.5 }}>
                    <Space align="start">
                      <Tag>{idx + 1}</Tag>
                      <span>{it}</span>
                    </Space>
                  </List.Item>
                )}
              />
            )}
          </div>

          {result.suggestions.length > 0 && (
            <div style={{ marginBottom: 10 }}>
              <b style={{ fontSize: 13 }}>修改建议（{result.suggestions.length} 条）</b>
              <List
                size="small"
                dataSource={result.suggestions}
                renderItem={(it, idx) => (
                  <List.Item style={{ padding: '4px 0', fontSize: 12.5 }}>
                    <Space align="start">
                      <Tag color="geekblue">{idx + 1}</Tag>
                      <span>{it}</span>
                    </Space>
                  </List.Item>
                )}
              />
            </div>
          )}

          {/* 签名条：真实五要素 / 演示固定文案 */}
          <div
            data-testid="spec-pre-review-signature"
            style={{
              marginTop: 6,
              paddingTop: 8,
              borderTop: '1px solid #eef2f7',
              fontSize: 12,
              color: '#5f7183',
            }}
          >
            {result.signatureText}
          </div>
        </div>
      )}
    </Card>
  );
}
