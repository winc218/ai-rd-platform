import React, { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Alert, Button, Checkbox, Empty, Input, List, Modal, Popconfirm, Radio, Select, Space, Spin, Tag, Tooltip, message,
} from 'antd';
import { CheckOutlined, DownOutlined, LinkOutlined, RightOutlined } from '@ant-design/icons';
import { acApi, requirementApi } from '../api';
import type {
  AcBasisDetailVO, AcBasisVO, AcDeclarationInput, BasisInputVO, ReportIngestVO,
} from '../api';
import { formatTime } from '../api/reject';
import { basisTone, GATE_SATISFIED_STATES } from '../utils/acceptanceGate';
import type { BasisTone } from '../utils/acceptanceGate';

/**
 * AC 清单 + 验收依据明细（v1.5）。设计 §6 / §4.7 / §4.8。
 *
 * <h3>这个组件为什么存在</h3>
 * <p>同一份 AC 数据有两个使用者：需求详情 ④ 的澄清抽屉（**只读 + 澄清**）与迭代详情的
 * 演示会抽屉（**验收 / 挂依据 / 免证 / 补挂**）。两边各写一份的结果必然是"一处显示六态、
 * 一处只显示两态"，所以收口成一个组件，**能做什么由 `allowClarify` / `allowAccept` 决定**。</p>
 *
 * <h3>四条实现纪律（都有判据）</h3>
 * <ol>
 *   <li><b>零状态文案字面量</b>：六态标签取 `acceptanceStateLabel`、待办原因取
 *       `pendingReason`、依据四态取 `stateLabel` / `stateStatement`、类型取 `kindLabel`、
 *       事实标识取 `factLabel`。本文件<b>不做枚举名 → 中文的映射</b>（映射一旦落在 .tsx 里，
 *       改文案就要改前端，而本仓前端零测试等于没有断言）。本文件出现的字面量只有
 *       按钮名与"依据"这类**非状态词**。</li>
 *   <li><b>人工书写那一类的实话必须是实心可见文本</b>：直接渲染 `stateStatement`
 *       （服务端 `BasisState.MANUAL_STATEMENT` 的整句，措辞的唯一真值在后端枚举里），
 *       **不放 Tooltip / title / aria-label**（那样读屏与截图都看不到，等于没写）。</li>
 *   <li><b>关闭态零漂移</b>：`/acs` 关闭态只有 12 个键，`acceptanceState` 等 4 个字段
 *       **根本不存在**。所以本组件所有新展示都挂在 `gateEnabled` 上——由"元素里有没有
 *       `acceptanceState`"判定，缺失时整块不渲染（不是渲染成空壳）。</li>
 *   <li><b>依据明细按需拉</b>：列表态只用 `/acs` 的 3 个条件字段；明细（事实快照、
 *       作废行）在展开某条时才请求 `GET /acs/{id}/bases`（关闭态该端点 404 → 安静降级）。</li>
 * </ol>
 */

/**
 * 常驻实话之一（PRD §4.2 要求 2 ①）：系统可核验依据指向**需求**，不细分到每条 AC。
 *
 * <p><b>必须是 DOM 可见文本</b>，不得由 tooltip / `title` / `aria-label` 承载：
 * 两类事实源（`test_report_ingest` 需求×阶段、`code_gen_verify_record` 需求×任务）
 * 都没有故事维度，不写这句，用户就会以为平台能指到"这条 AC 由哪个用例证明"。
 * 它出现在**两处**：依据选择弹窗内 + 依据列表表头。</p>
 */
export const BASIS_SCOPE_NOTE = '系统可核验依据指向的是这个需求的报告 / 提交记录，不细分到某条验收条件。';

/** 依据四态 → antd Tag 颜色（只决定视觉，不产生文案）。 */
const TONE_COLOR: Record<BasisTone, string> = {
  matched: 'blue',
  changed: 'volcano',
  vanished: 'orange',
  manual: 'default',
};

/**
 * AC 六态 → 颜色（**只按枚举名比较，不产生中文**）。
 *
 * <p>满足门禁的两态用绿色、需重新验收的两态用金色、护栏态用红色：
 * 用户扫一眼就能分出"够格的"与"要重做的"，而不需要读标签。</p>
 */
function stateColor(state?: string | null): string {
  switch (state) {
    case 'C_ACCEPTED_WITH_BASIS':
    case 'D_ACCEPTED_EXEMPT':
      return 'green';
    case 'E_ACCEPTED_GATE_OFF':
    case 'F_ACCEPTED_BEFORE_MECHANISM':
      return 'gold';
    case 'INCONSISTENT':
      return 'red';
    default:
      return 'default';
  }
}

/** 该状态是否"门禁满足"（只有 C/D，判据与 `utils/acceptanceGate` 的恒等式同源）。 */
function gateSatisfied(state?: string | null): boolean {
  return state != null && GATE_SATISFIED_STATES.includes(state);
}

export interface AcBasisListProps {
  /** `GET /user-stories/{id}/acs` 的元素（开启态含 `acceptanceState` 等 4 个字段）。 */
  acs: any[];
  /** 需求 id：依据选择弹窗拉"测试报告接收记录"用；不传则只能选人工书写那一类。 */
  requirementId?: number | null;
  /** 允许澄清确认（需求详情 ④，计划会）。 */
  allowClarify?: boolean;
  /** 澄清按钮置灰（故事历史版本只读 / 无权限），置灰原因放 `clarifyDisabledReason`。 */
  clarifyDisabled?: boolean;
  clarifyDisabledReason?: string;
  onClarify?: (ac: any, clarified: boolean) => void | Promise<void>;
  /**
   * 允许验收 / 挂依据 / 免证 / 补挂（迭代详情，演示会）。
   *
   * <p><b>需求详情必须不传</b>：本轮不开第二个验收入口（PRD §5.3 / lead 范围纪律）。
   * 传了以后还要先有 `ac:accept` 权限。</p>
   */
  allowAccept?: boolean;
  /** 验收按钮置灰（故事 AC 未全澄清）。 */
  acceptDisabled?: boolean;
  acceptDisabledReason?: string;
  /** 验收（开启态必须带表态：`{basis}` 或 `{exempt}`）。 */
  onAccept?: (ac: any, declaration: AcDeclarationInput) => void | Promise<void>;
  /** 补挂依据（只追加；仅 `GATE_ON` 那一轮可补，E/F 会被服务端 409 挡下）。 */
  onAppendBasis?: (ac: any, basis: BasisInputVO[]) => void | Promise<void>;
  /** 取消验收（重新验收的唯一正确入口：先 `unaccept` 再 `accept`）。 */
  onUnaccept?: (ac: any) => void | Promise<void>;
  /** 空态文案（默认沿用 List 的空态）。 */
  emptyText?: string;
}

/**
 * AC 清单 + 依据明细（关闭态下自动退化为改造前的两态展示）。
 */
export default function AcBasisList({
  acs,
  requirementId,
  allowClarify = false,
  clarifyDisabled = false,
  clarifyDisabledReason,
  onClarify,
  allowAccept = false,
  acceptDisabled = false,
  acceptDisabledReason,
  onAccept,
  onAppendBasis,
  onUnaccept,
  emptyText,
}: AcBasisListProps) {
  const list = Array.isArray(acs) ? acs : [];
  /**
   * 开关是否开启的唯一判据：**元素上有没有 `acceptanceState` 这个键**。
   * 关闭态 `/acs` 是 12 键、该字段不存在（不是 null），所以用"存在性"而不是真值判断。
   */
  const gateEnabled = useMemo(
    () => list.some((ac) => ac != null && ac.acceptanceState != null),
    [list],
  );

  /** 展开中的 AC（同时只展开一条，避免一屏几十个 `/bases` 请求）。 */
  const [expandedId, setExpandedId] = useState<number | null>(null);
  /** 依据明细缓存：`acId → {data | error | loading}`。 */
  const [details, setDetails] = useState<Record<number, {
    loading: boolean; data: AcBasisDetailVO | null; error: string | null; includeVoided: boolean;
  }>>({});
  /** 单条 AC 的忙碌标记（验收 / 补挂 / 取消）。 */
  const [busyId, setBusyId] = useState<number | null>(null);
  /** 依据选择弹窗：`{ac, mode}`；`mode = 'accept'` 表示"验收并同时挂依据"。 */
  const [picker, setPicker] = useState<{ ac: any; mode: 'accept' | 'append' } | null>(null);

  const loadBases = useCallback(async (acId: number, includeVoided: boolean) => {
    setDetails((prev) => ({
      ...prev,
      [acId]: { loading: true, data: null, error: null, includeVoided },
    }));
    try {
      const resp = await acApi.bases(acId, includeVoided);
      setDetails((prev) => ({
        ...prev,
        [acId]: { loading: false, data: resp.data?.data || null, error: null, includeVoided },
      }));
    } catch (err: any) {
      // 关闭态 404 / 后端未就绪：安静降级成一句"暂不可用"，不弹全局错误、不刷屏
      setDetails((prev) => ({
        ...prev,
        [acId]: {
          loading: false,
          data: null,
          error: `依据明细暂不可用（HTTP ${err?.response?.status ?? '网络错误'}）`,
          includeVoided,
        },
      }));
    }
  }, []);

  const toggleExpand = (ac: any) => {
    const id = Number(ac.id);
    if (expandedId === id) {
      setExpandedId(null);
      return;
    }
    setExpandedId(id);
    if (!details[id]?.data) {
      loadBases(id, false).catch(() => undefined);
    }
  };

  const runAccept = async (ac: any, declaration: AcDeclarationInput) => {
    if (!onAccept) {
      return;
    }
    setBusyId(Number(ac.id));
    try {
      await onAccept(ac, declaration);
    } finally {
      setBusyId(null);
    }
  };

  const runAppend = async (ac: any, basis: BasisInputVO[]) => {
    if (!onAppendBasis) {
      return;
    }
    setBusyId(Number(ac.id));
    try {
      await onAppendBasis(ac, basis);
      // 补挂成功后刷新该条明细（行数变了）
      if (details[Number(ac.id)]?.data) {
        await loadBases(Number(ac.id), details[Number(ac.id)]?.includeVoided || false);
      }
    } finally {
      setBusyId(null);
    }
  };

  const runUnaccept = async (ac: any) => {
    if (!onUnaccept) {
      return;
    }
    setBusyId(Number(ac.id));
    try {
      await onUnaccept(ac);
    } finally {
      setBusyId(null);
    }
  };

  const renderBasisDetail = (ac: any) => {
    const id = Number(ac.id);
    const state = details[id];
    if (!state || state.loading) {
      return (
        <div style={{ padding: '8px 0' }}>
          <Spin size="small" /> <span style={{ fontSize: 12, color: '#8a9bb0' }}>正在读取依据明细…</span>
        </div>
      );
    }
    if (state.error) {
      return <div style={{ fontSize: 12, color: '#8a9bb0', padding: '8px 0' }}>{state.error}</div>;
    }
    const data = state.data;
    if (!data) {
      return <div style={{ fontSize: 12, color: '#8a9bb0', padding: '8px 0' }}>本轮没有可显示的依据行。</div>;
    }
    return (
      <div style={{ padding: '4px 0 8px' }}>
        <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 6 }}>
          {/* 两个数都要给：activeCount 是本轮未作废，totalRows 含作废 —— "撤销不删行"的可见证据 */}
          本轮依据 {data.activeCount} 条 · 含作废合计 {data.totalRows} 条 · 第 {data.acceptRound} 轮
          <Checkbox
            style={{ marginLeft: 12 }}
            checked={state.includeVoided}
            onChange={(e) => loadBases(id, e.target.checked).catch(() => undefined)}
          >
            <span style={{ fontSize: 12 }}>含已作废</span>
          </Checkbox>
        </div>
        {(data.bases || []).length === 0 ? (
          <div style={{ fontSize: 12, color: '#8a9bb0' }}>
            {data.totalRows > 0
              ? '当前轮的依据都已在取消验收时作废（行仍保留）；勾选「含已作废」可对照。'
              : '本轮没有依据行。'}
          </div>
        ) : (
          (data.bases || []).map((basis: AcBasisVO) => (
            <BasisRow key={basis.id} basis={basis} />
          ))
        )}
      </div>
    );
  };

  const renderActions = (ac: any) => {
    const actions: React.ReactNode[] = [];
    if (allowClarify) {
      const checked = ac.status === 'CLARIFIED';
      const box = (
        <Checkbox
          key="clarify"
          checked={checked}
          disabled={clarifyDisabled}
          onChange={(e) => onClarify?.(ac, e.target.checked)}
        >
          澄清确认
        </Checkbox>
      );
      actions.push(clarifyDisabled
        ? <Tooltip key="clarify" title={clarifyDisabledReason || '当前不可澄清'}>{box}</Tooltip>
        : box);
    }
    if (allowAccept) {
      if (ac.acceptedAt != null && onUnaccept) {
        actions.push(
          <Popconfirm
            key="unaccept"
            title="取消本次验收？"
            description="会作废本轮依据（行保留、只标记作废），之后可重新验收。"
            okText="取消验收"
            cancelText="再想想"
            onConfirm={() => runUnaccept(ac)}
          >
            <Button size="small" danger type="link" loading={busyId === Number(ac.id)}>取消验收</Button>
          </Popconfirm>,
        );
      }
      if (ac.acceptedAt == null) {
        const acceptBtn = (
          <Button
            key="accept"
            size="small"
            type="primary"
            icon={<CheckOutlined />}
            disabled={acceptDisabled}
            loading={busyId === Number(ac.id)}
            onClick={() => {
              if (gateEnabled) {
                // 开启态：验收必须同时表态（挂依据或免证），先开选择弹窗
                setPicker({ ac, mode: 'accept' });
                return;
              }
              runAccept(ac, {}).catch(() => undefined);
            }}
          >
            验收
          </Button>
        );
        actions.push(acceptDisabled
          ? <Tooltip key="accept" title={acceptDisabledReason || '当前不可验收'}>{acceptBtn}</Tooltip>
          : acceptBtn);
      }
      if (gateEnabled && onAppendBasis && gateSatisfied(ac.acceptanceState)) {
        actions.push(
          <Button
            key="append"
            size="small"
            type="link"
            icon={<LinkOutlined />}
            loading={busyId === Number(ac.id)}
            onClick={() => setPicker({ ac, mode: 'append' })}
          >
            补挂依据
          </Button>,
        );
      }
    }
    /*
     * 依据明细是**只读**，与"能不能验收"无关：
     * 需求详情（只读 + 澄清）里也要能点开看清"这条验收当时以什么为据"
     * ——那正是本版要回答的问题，锁在演示会抽屉里等于没做。
     */
    if (gateEnabled) {
      const count = typeof ac.basisCount === 'number' ? ac.basisCount : 0;
      actions.push(
        <Button key="detail" size="small" type="link" onClick={() => toggleExpand(ac)}>
          {expandedId === Number(ac.id) ? <DownOutlined /> : <RightOutlined />}
          <span style={{ marginLeft: 2 }}>依据明细 {count}</span>
        </Button>,
      );
    }
    return actions;
  };

  return (
    <div className="ac-basis-list">
      {/* 依据列表表头的常驻实话（DOM 可见文本，PRD §4.2 要求 2 ①）；关闭态不渲染 */}
      {gateEnabled && (
        <div
          style={{
            fontSize: 12, color: '#5a6b7f', background: '#f2f4f7',
            border: '1px solid #e4e9f0', borderRadius: 4, padding: '6px 8px', marginBottom: 8,
          }}
        >
          {BASIS_SCOPE_NOTE}
        </div>
      )}
      <List
        dataSource={list}
        locale={{ emptyText: emptyText || <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无验收条件" /> }}
        renderItem={(ac: any) => {
          const rows: React.ReactNode[] = [];
          rows.push(
            <List.Item.Meta
              key="meta"
              title={(
                <Space wrap size={6}>
                  <code style={{ fontSize: 12 }}>{ac.code}</code>
                  {ac.statusLabel && <Tag>{ac.statusLabel}</Tag>}
                  {ac.acceptanceStateLabel && (
                    <Tag color={stateColor(ac.acceptanceState)}>{ac.acceptanceStateLabel}</Tag>
                  )}
                  {gateEnabled && typeof ac.basisCount === 'number' && (
                    <Tag color={ac.basisCount > 0 ? 'blue' : 'default'}>依据 {ac.basisCount}</Tag>
                  )}
                  {ac.acceptedByName && (
                    <span style={{ fontSize: 12, color: '#8a9bb0' }}>
                      {ac.acceptedByName} · {formatTime(ac.acceptedAt)}
                    </span>
                  )}
                </Space>
              )}
              description={(
                <div>
                  <div>{ac.content}</div>
                  {ac.clarifiedByName && (
                    <div style={{ fontSize: 12, color: '#8a9bb0', marginTop: 4 }}>
                      澄清人：{ac.clarifiedByName} · {formatTime(ac.clarifiedAt)}
                    </div>
                  )}
                  {/* 待办原因原样渲染服务端整句（null = 已满足门禁，不写"未知"） */}
                  {gateEnabled && ac.pendingReason && (
                    <div style={{ fontSize: 12, color: '#8a6d3b', marginTop: 4 }}>{ac.pendingReason}</div>
                  )}
                </div>
              )}
            />,
          );
          if (gateEnabled && expandedId === Number(ac.id)) {
            rows.push(<div key="bases">{renderBasisDetail(ac)}</div>);
          }
          return (
            <List.Item actions={renderActions(ac)}>
              <div style={{ width: '100%' }}>{rows}</div>
            </List.Item>
          );
        }}
      />
      <BasisPicker
        open={picker != null}
        mode={picker?.mode || 'accept'}
        ac={picker?.ac || null}
        requirementId={requirementId}
        onCancel={() => setPicker(null)}
        onSubmit={async (payload) => {
          const target = picker;
          setPicker(null);
          if (!target) {
            return;
          }
          if (target.mode === 'accept') {
            await runAccept(target.ac, payload);
          } else if (payload.basis && payload.basis.length > 0) {
            await runAppend(target.ac, payload.basis);
          }
        }}
      />
    </div>
  );
}

/** 一条依据行：类型 + 事实标识/声明正文 + 四态标签 + **整句实话**（实心可见）。 */
function BasisRow({ basis }: { basis: AcBasisVO }) {
  const tone = basisTone(basis.state);
  return (
    <div
      style={{
        borderLeft: `3px solid ${tone === 'matched' ? '#2f6fd0' : tone === 'manual' ? '#b6bfc9' : '#e08b3a'}`,
        background: tone === 'manual' ? '#f7f8fa' : '#fbfdff',
        padding: '6px 8px',
        marginBottom: 6,
        borderRadius: 3,
      }}
    >
      <Space wrap size={6}>
        <Tag color={TONE_COLOR[tone]}>{basis.stateLabel}</Tag>
        <span style={{ fontSize: 12, color: '#5a6b7f' }}>{basis.kindLabel}</span>
        {basis.factLabel && <code style={{ fontSize: 12 }}>{basis.factLabel}</code>}
        {basis.voidedByUnaccept && <Tag color="default">随取消验收作废</Tag>}
        {basis.recordedByName && (
          <span style={{ fontSize: 11, color: '#8a9bb0' }}>
            {basis.recordedByName} · {formatTime(basis.recordedAt)}
          </span>
        )}
      </Space>
      {/*
        整句实话：**实心可见文本，不进 Tooltip**。
        文案来自服务端 `BasisState` 的 `statement`（人工书写那一类与系统可回查那一类各一句），
        前端只渲染。同一屏两类依据并排时，这两句是用户分辨"哪句是平台说的"的唯一依据
        ——这正是 PRD §0.3 要求的实心可见，而不是塞进 title。
      */}
      <div style={{ fontSize: 12, color: tone === 'manual' ? '#5a6b7f' : '#2f4f6f', marginTop: 2 }}>
        {basis.stateStatement}
      </div>
      {basis.statement && (
        <div style={{ fontSize: 12, marginTop: 2 }}>
          声明正文：{basis.statement}
          {basis.refText && (
            <span style={{ color: '#8a9bb0' }}>（引用：{basis.refText}）</span>
          )}
        </div>
      )}
      {(basis.verdictAtRecord || basis.verdictNow) && (
        <div style={{ fontSize: 11, color: '#8a9bb0', marginTop: 2 }}>
          挂载时：{JSON.stringify(basis.verdictAtRecord ?? null)}
          {' · '}
          当前：{basis.verdictNow == null ? '记录已查不到' : JSON.stringify(basis.verdictNow)}
        </div>
      )}
    </div>
  );
}

/**
 * 依据选择弹窗（开启态验收必须表态 / 补挂依据）。
 *
 * <p>三类输入：</p>
 * <ul>
 *   <li><b>测试报告接收记录</b>（`REPORT_INGEST`，系统可核验）：从本需求已接收的报告里点选
 *       ——`factId` 是"从选择器点出来"的，不是人手打的；</li>
 *   <li><b>由人工书写的指认</b>（`MANUAL`）：陈述正文必填，引用标识可选；</li>
 *   <li><b>声明免证</b>（`exempt`）：仅"验收"可用（补挂依据不能免证），理由必填。</li>
 * </ul>
 *
 * <p><b>代码提交校验记录（`COMMIT_VERIFY`）本轮不在选择器里</b>：后端没有列出
 * `code_gen_verify_record` 的端点，前端无法"点选一条记录"，手打 id 等于把"系统可核验"
 * 变成"人声明的数字"——与本版要防的错法同型。已记入交付说明的已知偏差。</p>
 */
function BasisPicker({
  open,
  mode,
  ac,
  requirementId,
  onCancel,
  onSubmit,
}: {
  open: boolean;
  mode: 'accept' | 'append';
  ac: any;
  requirementId?: number | null;
  onCancel: () => void;
  onSubmit: (payload: AcDeclarationInput) => void | Promise<void>;
}) {
  const [kind, setKind] = useState<'REPORT_INGEST' | 'MANUAL' | 'EXEMPT'>('MANUAL');
  const [factId, setFactId] = useState<number | null>(null);
  const [statement, setStatement] = useState('');
  const [refText, setRefText] = useState('');
  const [reason, setReason] = useState('');
  const [reports, setReports] = useState<ReportIngestVO[]>([]);
  const [reportsLoading, setReportsLoading] = useState(false);
  const [reportsUnavailable, setReportsUnavailable] = useState(false);
  const [submitting, setSubmitting] = useState(false);

  useEffect(() => {
    if (!open) {
      return;
    }
    // 每次打开都重置：上一份草稿串到另一条 AC 上，会变成"给 A 挂的依据跑到 B 上"
    setKind('MANUAL');
    setFactId(null);
    setStatement('');
    setRefText('');
    setReason('');
  }, [open, ac?.id]);

  useEffect(() => {
    if (!open || requirementId == null) {
      return undefined;
    }
    let alive = true;
    setReportsLoading(true);
    setReportsUnavailable(false);
    requirementApi.reportIngests(requirementId)
      .then((resp) => {
        if (!alive) return;
        setReports((resp.data?.data || []) as ReportIngestVO[]);
      })
      .catch(() => {
        if (!alive) return;
        setReports([]);
        setReportsUnavailable(true);
      })
      .finally(() => {
        if (alive) setReportsLoading(false);
      });
    return () => { alive = false; };
  }, [open, requirementId]);

  const submit = async () => {
    if (kind === 'EXEMPT') {
      if (!reason.trim()) {
        message.warning('请填写"本条不需要依据"的理由');
        return;
      }
      setSubmitting(true);
      try {
        await onSubmit({ exempt: { reason: reason.trim() } });
      } finally {
        setSubmitting(false);
      }
      return;
    }
    if (kind === 'REPORT_INGEST') {
      if (factId == null) {
        message.warning('请选择一条测试报告接收记录');
        return;
      }
      setSubmitting(true);
      try {
        await onSubmit({ basis: [{ kind: 'REPORT_INGEST', factId }] });
      } finally {
        setSubmitting(false);
      }
      return;
    }
    if (!statement.trim()) {
      message.warning('请填写人工书写的指认正文');
      return;
    }
    setSubmitting(true);
    try {
      await onSubmit({
        basis: [{ kind: 'MANUAL', statement: statement.trim(), refText: refText.trim() || undefined }],
      });
    } finally {
      setSubmitting(false);
    }
  };

  const reportOptions = reports.map((r) => ({
    value: r.id,
    label: `#${r.id} · ${r.stage || '-'} · ${r.receiptState || '-'} · ${formatTime(r.ingestedAt)}`,
  }));

  return (
    <Modal
      title={mode === 'accept' ? `验收并表态 — ${ac?.code || ''}` : `补挂依据 — ${ac?.code || ''}`}
      open={open}
      onCancel={onCancel}
      onOk={submit}
      okText={mode === 'accept' ? '确认验收' : '补挂'}
      confirmLoading={submitting}
      width={620}
      destroyOnClose
    >
      {/* 常驻实话之一（选择弹窗内）：DOM 可见文本，不放 Tooltip */}
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={BASIS_SCOPE_NOTE} />
      <Radio.Group
        value={kind}
        onChange={(e) => setKind(e.target.value)}
        style={{ marginBottom: 12 }}
      >
        <Space direction="vertical" size={6}>
          <Radio value="REPORT_INGEST">指认本需求的一条测试报告接收记录（可点开原记录核对）</Radio>
          <Radio value="MANUAL">由人工书写一段指认（平台不核验其内容）</Radio>
          {mode === 'accept' && <Radio value="EXEMPT">声明本条不需要依据（理由必填）</Radio>}
        </Space>
      </Radio.Group>

      {kind === 'REPORT_INGEST' && (
        <div>
          <Select
            style={{ width: '100%' }}
            placeholder={reportsUnavailable ? '报告接收记录暂不可用' : '选择一条报告接收记录'}
            loading={reportsLoading}
            disabled={reportsUnavailable}
            value={factId ?? undefined}
            options={reportOptions}
            onChange={(v: number) => setFactId(v)}
            showSearch
            optionFilterProp="label"
          />
          <div style={{ fontSize: 11, color: '#8a9bb0', marginTop: 6 }}>
            没有可选记录时，可改用「由人工书写一段指认」——平台不核验人工书写的内容。
          </div>
        </div>
      )}

      {kind === 'MANUAL' && (
        <Space direction="vertical" size={8} style={{ width: '100%' }}>
          <Input.TextArea
            rows={4}
            value={statement}
            onChange={(e) => setStatement(e.target.value)}
            placeholder="例如：演示会现场逐条走查，参与人：张三、李四"
          />
          <Input
            value={refText}
            onChange={(e) => setRefText(e.target.value)}
            placeholder="引用标识（可选）：会议纪要号 / 单号 / commit 短号"
          />
        </Space>
      )}

      {kind === 'EXEMPT' && (
        <Space direction="vertical" size={6} style={{ width: '100%' }}>
          <Input.TextArea
            rows={3}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            placeholder="例如：本条为文案类验收条件，交付物为需规正文本身，无独立产物可指"
          />
          <div style={{ fontSize: 11, color: '#8a9bb0' }}>
            理由不能是「无」「/」「-」「n/a」这类占位符（服务端会拒绝）。
          </div>
        </Space>
      )}
    </Modal>
  );
}
