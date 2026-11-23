import React, { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Empty, Space, Table, Tag, Tooltip, message } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { aiApi } from '../../api/ai';
import type { AiExecutionVO } from '../../api/ai';
import { formatTime } from '../../api/reject';
import { tablePagination } from '../../components/tablePagination';
import { PARSE_LEVEL_UNKNOWN_TEXT, parseLevelLabel, resolveHumanConfirm, toParseLevel } from '../../utils/specPreReview';

/**
 * AI 执行留痕（v1.2 §0.2 第 3 条「执行留痕可查」）。
 *
 * <p>放在需求详情「操作记录」页签内的一张卡，<b>不新增页签</b>（不改 v1.1 已验收的页面结构）。</p>
 *
 * <p>数据源 `GET /ai/executions`（列表不回大字段）。核心列全部对应 H1–H4：
 * 模型名（H1）、输入/输出 token 两列（H2）、耗时（H3）、`skillCode@version`（H4）。</p>
 */
export interface AiExecutionsCardProps {
  requirementId: number;
  /** 只显示某阶段（`SkillStageEnum` 名）。缺省显示全部阶段。 */
  stage?: string;
  /** 卡片标题（不同页签复用同一张卡时的文案区分）。 */
  title?: string;
}

/**
 * `execStatus` → 中文 + 颜色（枚举裸值不上屏，v1.1 D1 纪律）。
 *
 * <p>`color` 是**可选**的，且「需人工核对」这一档刻意不给颜色（AC-19，30 号文 :1439）。</p>
 *
 * <p><b>为什么不是换一个颜色</b>：AntD `orange` 实渲 `#d46b08`，on `#fff7e6` 只有
 * <b>3.34:1</b>，不过 WCAG AA 正文 4.5:1；而同一张表里不需要注意的 `default` 档是
 * <b>16.61:1</b>——「最该被看见的」是这一列对比度最低的那个。换成 gold / 别的橙色系
 * 只是把 3.34 换成另一个没算过的数，问题原样保留。</p>
 *
 * <p><b>为什么不干脆删掉这一档</b>：`VALIDATION_FAILED` 是后端真写的状态
 * （`AiRunRecorder.java:36` 的 `STATUS_HUMAN_CONFIRM`）。删档会让英文裸值上屏，
 * 那是比配色更糟的倒退——V4 段专防这一种「为了变绿把话说没了」的修法。</p>
 *
 * <p><b>信号去哪了</b>：颜色不是唯一的信号通道。「需人工核对」这件事由状态列里
 * `resolveHumanConfirm(r) === true` 那条路径用 Tooltip 说出具体原因（级别 + 为什么不能当作成功沿用）；
 * 未留痕那一档另有可见的「未留痕」标签。颜色去掉，话说得更具体了。</p>
 */
const STATUS_META: Record<string, { label: string; color?: string }> = {
  SUCCESS: { label: '成功', color: 'green' },
  DEGRADED: { label: '降级', color: 'gold' },
  // AC-19：不许用橙色。这一档原来带 `color` 键指向 AntD 的橙色预设（3.34:1，不过 AA），
  // 现在是删掉这个键而不是换色——换任何色都只是把 3.34 换成另一个没算过的数。
  // 注意这段注释里刻意不写出那句被禁的字面量：30 号文 AC-19 的判据就是一条 grep，
  // 注释里写一遍就会让它永远红，然后没人再信它（AC-35 的 `连通正常` 正是这么废掉的）。
  VALIDATION_FAILED: { label: '需人工核对' },
  FAILED: { label: '失败', color: 'red' },
  RUNNING: { label: '执行中', color: 'blue' },
  PENDING: { label: '排队中', color: 'default' },
  // 后端 `ParseQualityRecorder.statusOf()` 在 `needsHumanConfirm == null` 时写这个值
  // （`ParseQualityRecorder.java:123`）。含义是「本次没留下判定」——**不是**「查实不需要」，
  // 所以标签不能叫「成功」，也不能与「需人工核对」混：前者把「没人判断」说成「查过、很好」，
  // 后者把「不知道」说成「需要」。灰色 + 白底，与六档里任何一档都不同色。
  UNKNOWN: { label: '判定未留痕', color: 'default' },
};

const PAGE_SIZE = 10;

export default function AiExecutionsCard({ requirementId, stage, title }: AiExecutionsCardProps) {
  const [rows, setRows] = useState<AiExecutionVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(PAGE_SIZE);
  const [loading, setLoading] = useState(false);
  /** 接口不可用（旧构建 404）→ 整卡降级为提示，不刷全局错误。 */
  const [unavailable, setUnavailable] = useState(false);

  const load = useCallback(async (p: number, size: number = PAGE_SIZE) => {
    if (!requirementId) {
      return;
    }
    setLoading(true);
    try {
      const resp = await aiApi.executions({ requirementId, stage, page: p, size });
      const data = resp.data?.data || null;
      setRows(data?.records || []);
      setTotal(Number(data?.total || 0));
      setUnavailable(false);
    } catch (err: any) {
      const status = err?.response?.status;
      // 404 = 后端未提供该接口（旧构建）；其它错误也降级为空态，但保留 console 线索
      setRows([]);
      setTotal(0);
      setUnavailable(true);
      // eslint-disable-next-line no-console
      console.warn(
        `[ai-executions] 执行留痕接口不可用（${status ? `HTTP ${status}` : err?.message || '网络错误'}），`
        + `需求 ${requirementId} 的留痕卡降级为空态。v1.2 阶段 3 之后不应再出现 404。`,
      );
    } finally {
      setLoading(false);
    }
  }, [requirementId, stage]);

  useEffect(() => {
    setPage(1);
    load(1, PAGE_SIZE);
  }, [load]);

  const columns: any[] = [
    {
      title: '时间', dataIndex: 'startedAt', width: 156,
      render: (v: string | null, r: AiExecutionVO) => (
        <Tooltip title={`开始 ${formatTime(v)}${r.finishedAt ? ` · 结束 ${formatTime(r.finishedAt)}` : ''}`}>
          <span style={{ fontSize: 12 }}>{formatTime(v)}</span>
        </Tooltip>
      ),
    },
    {
      title: '阶段', dataIndex: 'stageName', width: 132,
      render: (v: string | null, r: AiExecutionVO) => (
        <span style={{ fontSize: 12 }}>{v || r.stage || '—'}</span>
      ),
    },
    {
      title: 'Skill@版本', width: 196,
      render: (_: any, r: AiExecutionVO) => (
        r.skillCode
          ? <span style={{ fontSize: 12 }}>{r.skillCode}@{r.skillVersion || '—'}</span>
          : <Tooltip title="该行留痕未记录 Skill 标识（旧数据或装配未生效）">
            <span style={{ fontSize: 12, color: 'var(--aird-text-tertiary)' }}>未记录</span>
          </Tooltip>
      ),
    },
    {
      title: '模型', dataIndex: 'modelName', width: 168,
      render: (v: string | null) => (
        v ? <span style={{ fontSize: 12 }}>{v}</span>
          : <span style={{ fontSize: 12, color: 'var(--aird-text-tertiary)' }}>—</span>
      ),
    },
    {
      title: '模式', dataIndex: 'aiMode', width: 84,
      render: (v: string | null) => {
        const mode = (v || '').toUpperCase();
        if (mode === 'REAL') return <Tag color="blue" style={{ marginInlineEnd: 0 }}>真实</Tag>;
        if (mode === 'MOCK') return <Tag color="default" style={{ marginInlineEnd: 0 }}>演示</Tag>;
        return (
          <Tooltip title="来源未记录（历史行或异常数据），按演示产出处理">
            <Tag color="default" style={{ marginInlineEnd: 0 }}>演示 ?</Tag>
          </Tooltip>
        );
      },
    },
    {
      title: '耗时', dataIndex: 'latencyMs', width: 92, align: 'right' as const,
      render: (v: number | null) => (
        v == null ? <span style={{ color: 'var(--aird-text-tertiary)' }}>—</span>
          : <span style={{ fontSize: 12 }}>{v >= 1000 ? `${(v / 1000).toFixed(1)}s` : `${v}ms`}</span>
      ),
    },
    {
      title: '输入 token', dataIndex: 'promptTokens', width: 108, align: 'right' as const,
      render: (v: number | null) => (
        v == null ? <span style={{ color: 'var(--aird-text-tertiary)' }}>—</span>
          : <span style={{ fontSize: 12 }}>{Number(v).toLocaleString('en-US')}</span>
      ),
    },
    {
      title: '输出 token', dataIndex: 'completionTokens', width: 108, align: 'right' as const,
      render: (v: number | null) => (
        v == null ? <span style={{ color: 'var(--aird-text-tertiary)' }}>—</span>
          : <span style={{ fontSize: 12 }}>{Number(v).toLocaleString('en-US')}</span>
      ),
    },
    {
      title: '解析级别', dataIndex: 'parseLevel', width: 92,
      // 必须同时看 `parseLevelState`：状态是 UNKNOWN / NOT_APPLICABLE 时，取值再像
      // 真级别也不显示。`877f76a` 之前 `RealAiGateway.java:139/:215/:386` 往这一列
      // 硬写过 0/1/0，与真实 L1 在库里字节级相同——按值显示会把假 1 包装成「有出处」。
      //
      // 下面这行注释原来说「`0` 是哨兵，`AiResult.of()` 硬写 0」，已过期：
      // `AiResult.of()` 现在返回 null，0 只是那批历史行的遗留。别再据此判断。
      //
      // **级别不上色**（`docs/design/v1.2-解析级别呈现规格.md` §9.2 裁定）：
      // 五档级别只有四色，必然两档同色；且 L4 用的 AntD `orange` 实渲 3.34:1，
      // 同一列 default 档却是 16.61:1——「最该被看见的」对比度最低，颜色选反了。
      // 所以这里只写文字 `L{n}`，与同表其余列一样用 `fontSize: 12` 的纯 `<span>`。
      // 不用 Tag：Tag 在这张表里的语义是「这一格要特别注意」，去掉颜色仍留着那句话，
      // 却说不出为什么——比橙色更糟。「要不要核对」由状态列与签名条各自表达。
      render: (v: unknown, r: AiExecutionVO) => {
        const level = toParseLevel(v, r.parseLevelState);
        return level === null
          ? <span style={{ color: 'var(--aird-text-tertiary)' }} title={PARSE_LEVEL_UNKNOWN_TEXT}>—</span>
          : <span style={{ fontSize: 12 }}>L{level}</span>;
      },
    },
    {
      title: '状态', dataIndex: 'execStatus', width: 118,
      render: (v: string | null, r: AiExecutionVO) => {
        // 兜底**不许**把入参直接当标签：那等于「后端加一档、前端裸值上屏」，
        // 而这正是这条兜底存在的理由被反过来用了。认不出的值要说「认不出」，
        // 原始值放进 Tooltip 供排查，不上屏。
        const raw = String(v || '').toUpperCase();
        const meta = STATUS_META[raw] || { label: '未识别状态', color: 'default' };
        const unknownStatusTitle = STATUS_META[raw] ? undefined
          : `后端返回了前端未识别的执行状态「${v === null || v === undefined ? '（空）' : String(v)}」；`
            + '这属于前后端枚举没对齐，请把原始值报给开发核查。';
        // `color` 现在可选：AC-19 把「需人工核对」那一档的颜色删了。
        // 传 `color={undefined}` 虽然 antd 也会走默认样式，但那样写等于把「不给颜色」
        // 表达成「颜色恰好是 undefined」——将来有人给 Tag 加默认色，这一档会静默变色。
        // 显式分开渲染，让「这一档没有颜色」是代码里看得见的事实。
        const statusTag = meta.color
          ? <Tag color={meta.color} style={{ marginInlineEnd: 0 }}>{meta.label}</Tag>
          : <Tag style={{ marginInlineEnd: 0 }}>{meta.label}</Tag>;
        const tag = unknownStatusTitle
          ? <Tooltip title={unknownStatusTitle}>{statusTag}</Tooltip>
          : statusTag;
        // 三态：原来写的是 `r.needsHumanConfirm ? A : B`，null 和 false 走同一条路
        // ——「没留痕」被显示成「查过、不需要」，用户不会去核对。现在三档分开。
        const tri = resolveHumanConfirm(r);
        if (tri === true) {
          return (
            <Tooltip title={`解析链判定需人工核对（${parseLevelLabel(r.parseLevel, r.parseLevelState)}）；该产物在真实模式下不得当作成功沿用`}>
              {tag}
            </Tooltip>
          );
        }
        if (tri === null) {
          // 不能说成「不需要」：这里根本没有这条判定。给一个可点开的说明，
          // 让它和「查实不需要」在表里长得不一样（后者就是干净的状态标签）。
          //
          // 也不能像第一版那样把 execStatus 的标签当前缀拼成「需人工核对 · 未留痕」：
          // 那句话读起来是一条断言（需要人工核对，只是没留痕），而系统实际只知道
          // 「这条判定没记下来」。两个事实各自说自己那一句，不合并成一句。
          return (
            <Tooltip title="本次执行没有留下「是否需人工确认」这条判定（未留痕）；既不能当作需要，也不能当作不需要。">
              <span style={{ display: 'inline-flex', gap: 4, alignItems: 'center' }}>
                {tag}
                <Tag
                  color="default"
                  data-testid="needs-human-unknown"
                  style={{ marginInlineEnd: 0, borderStyle: 'dashed', color: 'var(--aird-text-tertiary)' }}
                >
                  未留痕
                </Tag>
              </span>
            </Tooltip>
          );
        }
        return tag;
      },
    },
  ];

  return (
    <Card
      size="small"
      title={title || 'AI 执行留痕'}
      data-testid="ai-executions-card"
      extra={(
        <Space size={8}>
          <span style={{ fontSize: 12, color: 'var(--aird-text-secondary)' }}>
            一次模型调用一行，可核对模型名 / token / 耗时 / Skill 版本
          </span>
          <Button
            size="small" icon={<ReloadOutlined />} loading={loading}
            onClick={() => load(page)}
          >
            刷新
          </Button>
        </Space>
      )}
    >
      {unavailable && rows.length === 0 ? (
        <Alert
          type="info"
          showIcon
          message="执行留痕接口暂不可用"
          description="该构建未提供 GET /ai/executions（或请求失败）。留痕数据仍在库中，不影响其它功能；v1.2 阶段 3 交付后此处应能看到记录。"
        />
      ) : rows.length === 0 && !loading ? (
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description="该需求暂无 AI 执行记录（首次生成后出现）"
        />
      ) : (
        <Table
          className="b-table"
          rowKey="id"
          size="small"
          loading={loading}
          columns={columns}
          dataSource={rows}
          tableLayout="fixed"
          scroll={{ x: 1224 }}
          pagination={tablePagination({
            current: page,
            pageSize,
            total,
            onChange: (p: number, size: number) => {
              const nextSize = size || pageSize;
              // 改每页条数时回到第 1 页，避免落在空页
              const nextPage = nextSize !== pageSize ? 1 : p;
              setPageSize(nextSize);
              setPage(nextPage);
              load(nextPage, nextSize);
            },
          })}
        />
      )}
    </Card>
  );
}
