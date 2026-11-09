import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  Alert, Button, Card, DatePicker, Empty, Input, Select, Space, Table, Tag, Tooltip, message,
} from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { Link, useNavigate } from 'react-router-dom';
import dayjs from 'dayjs';
import type { Dayjs } from 'dayjs';
import { auditApi } from '../../api';
import type { AuditLogQuery, AuditLogVO } from '../../api';
import { formatTimeSeconds } from '../../api/reject';
import { tablePagination } from '../../components/tablePagination';

/**
 * 动作码 → 中文标签（`UI-交互说明-阶段1.md` A4 首版映射，统一维护这一份）。
 *
 * <p>规则：先查映射，查不到就显示动作码原文（等宽小字 + 悬浮「未登记的动作码」），
 * <b>绝不臆造中文</b>。新增动作码只改这里一处。</p>
 */
const ACTION_LABEL: Record<string, string> = {
  // 仓库与交付
  REPO_LINK_CONFIRM: '确认涉及仓库清单',
  REPO_SCOPE_RESOLVE: '仓库范围解析',
  // 用户 / 角色 / Git 身份 / 凭据
  USER_CREATE: '新建用户',
  USER_ASSIGN_ROLE: '分配角色',
  USER_RESET_PASSWORD: '重置密码',
  USER_GIT_IDENTITY_UPDATE: '维护 Git 身份',
  USER_GIT_IDENTITY_IMPORT: '导入 Git 身份',
  GIT_CREDENTIAL_BIND: '绑定凭据',
  GIT_CREDENTIAL_REBIND: '重新绑定凭据',
  GIT_CREDENTIAL_VERIFY: '校验凭据',
  GIT_CREDENTIAL_REVOKE: '解绑凭据',
  CREDENTIAL_CONFIG_UPDATE: '凭据配置更新',
  // 仓库牵头人 / 索引 / 跨仓库依赖
  REPO_LEADER_ASSIGN: '指定牵头人',
  REPO_LEADER_UPDATE: '更新牵头人',
  REPO_LEADER_REMOVE: '移除牵头人',
  REPO_INDEX_FULL: '全量索引',
  REPO_INDEX_INCREMENTAL: '增量索引',
  REPO_DEPENDENCY_CREATED: '登记跨仓库依赖',
  REPO_DEPENDENCY_STATUS: '依赖状态变更',
  // Skill / 投产计划 / 验收标准
  SKILL_SET_DEFAULT: '设默认 Skill',
  SKILL_REBIND_STAGE: 'Skill 改绑阶段',
  RELEASE_PLAN_CREATE: '新建投产计划',
  RELEASE_ITEM_ADD: '加入投产项',
  RELEASE_ITEM_REMOVE: '移除投产项',
  AC_CARRY_CONTENT_CHANGED: '验收标准携带内容变更',
  // 阶段流转 / 打回
  STAGE_CONFIRM: '阶段确认',
  STAGE_ESCALATION: '阶段升级',
  STAGE_REWORK: '返工',
  STAGE_REJECT_REGENERATE: '打回重新生成',
  STAGE_REJECT_BACK_TO_PREV: '打回上一节点',
  STAGE_REJECT_MANUAL_EDIT: '打回转人工编辑',
  STAGE_REJECT_RETEST: '打回重跑',
  // 自动链 / 阻断（状态机写入，必须登记，否则审计页出现裸枚举）
  AUTO_ADVANCE: '阶段自动流转',
  AUTOLOOP_PASS: '自闭环通过',
  AUTOLOOP_BLOCKED: '自闭环阻断',
  BLOCK_RETRY: '阻断后重试',
  BLOCK_FORCE_PASS: '阻断强制放行',
  BLOCK_TERMINATE: '阻断终止',
  FORCE_PASS_ADVANCE: '强制放行推进',
  GENERATION_RETRY: '重试生成',
  // 各阶段产物生成完成
  SPEC_GENERATED: '需规生成完成',
  FEATURE_STORY_GENERATED: '特性故事生成完成',
  TEST_REPORT_GENERATED: '测试报告生成完成',
  // 提测 / UAT / 特性返工
  SUBMIT_TEST: '提交提测',
  SUBMIT_TEST_REJECT: '提测退回',
  UAT_COMPLETE: 'UAT 完成',
  UAT_REJECT: 'UAT 退回',
  FEATURE_PHASE_BACK_TO_SPEC: '特性退回需规',
  FEATURE_VERSION_ROLLBACK: '特性版本回滚',
  // 投产计划状态推进
  RELEASE_PLAN_SUBMIT: '投产计划提交',
  RELEASE_PLAN_CONFIRM: '投产计划确认',
  RELEASE_PLAN_REJECT: '投产计划退回',
  RELEASE_PLAN_RELEASE: '投产计划发布',
  RELEASE_PLAN_ARCHIVE: '投产计划归档',
  RELEASE_PLAN_CANCEL: '投产计划取消',
  // 数据维护
  DATA_PURGE: '数据清除',
  // 代码生成
  CODEGEN_CONFIG_UPDATE: '代码生成配置更新',
  CODEGEN_CONFIG_SENSITIVE_UPDATE: '代码生成敏感项更新',
  CODEGEN_LOCAL_REGISTER_BRANCH: '登记本地分支',
  CODEGEN_LOCAL_ENTER_REGISTER: '进入本地分支登记',
  CODEGEN_LOCAL_CONFIRM: '本地生成完成声明',
  CODEGEN_LOCAL_BLOCKED: '本地生成阻断',
  CODEGEN_LOCAL_VERIFIED: 'GitLab 回查通过',
  CODEGEN_LOCAL_VERIFY_FAILED: 'GitLab 回查失败',
  CODEGEN_LOCAL_MR_CREATE_FAILED: 'MR 创建失败',
  CODEGEN_PLATFORM_MR_CREATED: '平台创建 MR',
  CODEGEN_PLATFORM_REVIEWING: '平台生成评审中',
  CODEGEN_CROSS_REPO_SUBMIT: '跨仓库提交',
  CODEGEN_IDENTITY_SNAPSHOT: '提交身份快照',
  CODEGEN_IDENTITY_BLOCKED: '提交身份阻断',
  CODEGEN_RETRY: '重试生成',
  CODEGEN_TERMINATE: '终止生成',
  // MR 认领
  CLAIM_WAIT_APPROVE: '等待 MR 认领',
  CLAIM_APPROVE: '认领审批',
  CLAIM_CONFIRMED: '认领确认',
  CLAIM_REMIND: '认领提醒',
  CLAIM_GATE_EMPTY_SET: '认领门禁拦截',
  CLAIM_EXCEPTION: '认领异常',
  CLAIM_EXCEPTION_REWAIT: '认领异常重新等待',
  CLAIM_EXCEPTION_TERMINATE: '认领异常终止',
  CLAIM_RELEASED: '认领释放',
  CLAIM_CONSISTENCY_INCONSISTENT: '认领不一致',
  CLAIM_CONFIG_UPDATE: '认领配置更新',
};

/** 动作下拉选项（全中文，按标签排序；未登记动作码不进下拉，但表格仍原文兜底）。 */
const ACTION_OPTIONS = Object.entries(ACTION_LABEL)
  .map(([value, label]) => ({ value, label }))
  .sort((a, b) => a.label.localeCompare(b.label, 'zh-Hans-CN'));

/** 默认每页条数（契约默认 20；审计行单行紧凑、量大）。 */
const DEFAULT_PAGE_SIZE = 10;
/** 可选每页条数（契约 `size` 上限 100，越界由后端钳制不报错）。 */
const PAGE_SIZE_OPTIONS = [10, 20, 50, 100];
/** 5 列宽度之和：160 + 120 + 170 + 220 + 220 = 890（窄屏横向滚动，不折行）。 */
const TABLE_WIDTH = 890;

/** 默认时间范围：近 30 天（含今天），对齐 PROGRESS §9.4。 */
function defaultRange(): [Dayjs, Dayjs] {
  const end = dayjs().startOf('day');
  return [end.subtract(29, 'day'), end];
}

/** 起始日 00:00:00（含），带北京时间偏移。 */
function fromIso(d: Dayjs): string {
  return `${d.format('YYYY-MM-DD')}T00:00:00+08:00`;
}

/** 结束日 23:59:59.999（含），等价于「不含结束日次日 00:00」。 */
function toIso(d: Dayjs): string {
  return `${d.format('YYYY-MM-DD')}T23:59:59.999+08:00`;
}

/**
 * 操作人展示：`SYSTEM` / `system` / 空值统一显示「系统」；`AI` 原样。
 *
 * @param name 后端 `actorName`（可空）
 * @returns 展示文案
 */
function actorText(name?: string | null): string {
  const text = (name || '').trim();
  if (!text || text.toUpperCase() === 'SYSTEM') {
    return '系统';
  }
  return text;
}

/**
 * 审计日志（系统管理页签 · 只读 · 服务端分页 + 三条件检索）。
 *
 * <p>范围（ARCH-v1.1 §6 / PROGRESS §9.4）：需求（编号/名称/数字 ID）、动作、时间范围三条件；
 * 默认时间近 30 天；重置回默认并回第 1 页。<b>不提供</b>详情展开、编辑、删除、导出入口；
 * `detailJson` 留在接口里但页面不展示。</p>
 *
 * <p>数据流：请求 `page`（1 起）/`size`/`requirementKeyword`/`action`/`from`/`to`，
 * 响应 `PageVO{records,total,page,size}`；前端不缓存全量、不做二次过滤。接口带 `silent`，
 * 失败由本页渲染「加载失败 + 重试」，不弹全局英文原文。</p>
 */
export default function AuditLogPanel() {
  const navigate = useNavigate();
  const [records, setRecords] = useState<AuditLogVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  // 初始即为加载态：避免首帧（useEffect 触发拉取前）先渲染空态造成闪空
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [forbidden, setForbidden] = useState(false);
  // 输入草稿 vs 已生效条件：点「查询」/回车才生效，并回第 1 页
  const [reqInput, setReqInput] = useState('');
  const [actionInput, setActionInput] = useState<string | undefined>(undefined);
  const [rangeInput, setRangeInput] = useState<[Dayjs, Dayjs]>(defaultRange);
  const [appliedKeyword, setAppliedKeyword] = useState('');
  const [appliedAction, setAppliedAction] = useState<string | undefined>(undefined);
  const [appliedFrom, setAppliedFrom] = useState<string>(() => fromIso(defaultRange()[0]));
  const [appliedTo, setAppliedTo] = useState<string>(() => toIso(defaultRange()[1]));
  // 手动刷新 / 筛选同值时强制拉取一次
  const [reloadToken, setReloadToken] = useState(0);
  // 请求竞态：快速连点/连改筛选时，只采纳最后一次请求的响应
  const seqRef = useRef(0);

  const load = useCallback(async (query: AuditLogQuery) => {
    const seq = ++seqRef.current;
    setLoading(true);
    setError('');
    try {
      const resp = await auditApi.list(query);
      if (seq !== seqRef.current) return;
      const data = resp?.data?.data;
      const rows: AuditLogVO[] = data?.records || [];
      const totalCount = Number(data?.total) || 0;
      setRecords(rows);
      setTotal(totalCount);
      // 越界兜底（并发/数据变化导致当前页为空但总量 > 0）：自动回第 1 页并提示一次
      if (rows.length === 0 && totalCount > 0 && (query.page ?? 1) > 1) {
        message.info('已回到第 1 页');
        setPage(1);
      }
    } catch (e: any) {
      if (seq !== seqRef.current) return;
      setRecords([]);
      setTotal(0);
      setForbidden(e?.response?.status === 403);
      setError(e?.response?.data?.message || e?.message || '加载失败，请重试');
    } finally {
      if (seq === seqRef.current) {
        setLoading(false);
      }
    }
  }, []);

  useEffect(() => {
    load({
      page,
      size,
      requirementKeyword: appliedKeyword || undefined,
      action: appliedAction || undefined,
      from: appliedFrom,
      to: appliedTo,
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [page, size, appliedKeyword, appliedAction, appliedFrom, appliedTo, reloadToken]);

  /** 应用三条件：时间非法就地提示、不发请求；生效即回第 1 页。 */
  const applyFilters = () => {
    const [start, end] = rangeInput;
    if (!start || !end) {
      message.warning('请选择时间范围');
      return;
    }
    if (end.isBefore(start, 'day')) {
      message.warning('开始日期不能晚于结束日期');
      return;
    }
    if (end.isAfter(dayjs(), 'day')) {
      message.warning('结束日期不能晚于今天');
      return;
    }
    setAppliedKeyword(reqInput.trim());
    setAppliedAction(actionInput);
    setAppliedFrom(fromIso(start));
    setAppliedTo(toIso(end));
    setPage(1);
    setReloadToken((t) => t + 1);
  };

  /** 刷新：保留当前条件与页码，不白屏、不清空旧数据。 */
  const refresh = () => setReloadToken((t) => t + 1);

  /** 重置/清除筛选：恢复默认（近 30 天、需求空、动作全部）并回第 1 页。 */
  const resetFilters = () => {
    const [start, end] = defaultRange();
    setReqInput('');
    setActionInput(undefined);
    setRangeInput([start, end]);
    setAppliedKeyword('');
    setAppliedAction(undefined);
    setAppliedFrom(fromIso(start));
    setAppliedTo(toIso(end));
    setPage(1);
    setReloadToken((t) => t + 1);
  };

  /** 翻页 / 改每页条数：改条数回第 1 页（避免 offset 漂移）。 */
  const handlePageChange = (nextPage: number, nextSize: number) => {
    if (nextSize !== size) {
      setSize(nextSize);
      setPage(1);
      return;
    }
    setPage(nextPage);
  };

  const columns: any[] = [
    {
      title: '时间', dataIndex: 'createdAt', width: 160,
      render: (v: string) => (
        <span style={{ fontSize: 12, color: 'var(--aird-text-secondary)', whiteSpace: 'nowrap' }}>{formatTimeSeconds(v)}</span>
      ),
    },
    {
      title: '操作人', dataIndex: 'actorName', width: 120, ellipsis: { showTitle: true },
      render: (v: string | null) => <span style={{ fontSize: 12.5 }}>{actorText(v)}</span>,
    },
    {
      title: '动作', dataIndex: 'action', width: 170,
      render: (v: string) => {
        const label = ACTION_LABEL[v];
        if (label) {
          return <Tag style={{ fontSize: 11.5, marginInlineEnd: 0 }}>{label}</Tag>;
        }
        return (
          <Tooltip title="未登记的动作码">
            <code style={{ fontSize: 11.5 }}>{v || '—'}</code>
          </Tooltip>
        );
      },
    },
    {
      title: '阶段变化', width: 220,
      render: (_: any, r: AuditLogVO) => {
        const from = r.stageFromLabel;
        const to = r.stageToLabel;
        if (!from || !to) {
          return <span style={{ color: 'var(--aird-text-tertiary)' }}>—</span>;
        }
        if (from === to) {
          return <span style={{ fontSize: 12.5 }}>{from}（未变）</span>;
        }
        return (
          <span style={{ fontSize: 12.5 }}>
            {from} <span style={{ color: 'var(--aird-text-tertiary)' }}>→</span> {to}
          </span>
        );
      },
    },
    {
      title: '需求', width: 220,
      render: (_: any, r: AuditLogVO) => {
        if (r.requirementId == null) {
          return <span style={{ color: 'var(--aird-text-tertiary)' }}>系统级</span>;
        }
        return (
          <Tooltip title={`需求 ID ${r.requirementId}`}>
            <Link to={`/requirements/${r.requirementId}`} style={{ display: 'block', lineHeight: 1.35 }}>
              <div style={{ fontSize: 12, color: 'var(--aird-primary)' }}>{r.requirementCode || `#${r.requirementId}`}</div>
              {r.requirementTitle && (
                <div
                  style={{
                    fontSize: 11.5, color: 'var(--aird-text-tertiary)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap',
                  }}
                >
                  {r.requirementTitle}
                </div>
              )}
            </Link>
          </Tooltip>
        );
      },
    },
  ];

  if (forbidden) {
    return (
      <Card size="small" title="审计日志（只读）">
        <Alert
          type="warning"
          showIcon
          message="无权限查看审计日志"
          action={<Button size="small" onClick={() => navigate('/system-manage/users')}>返回用户管理</Button>}
        />
      </Card>
    );
  }

  const emptyText = loading ? (
    <span style={{ color: 'var(--aird-text-tertiary)' }}>加载中…</span>
  ) : error ? (
    <span style={{ color: 'var(--aird-text-tertiary)' }}>加载失败，请重试</span>
  ) : (
    <Empty description="没有符合条件的审计记录">
      <Button size="small" onClick={resetFilters}>清除筛选</Button>
    </Empty>
  );

  return (
    <div>
      <div className="page-title">审计日志</div>
      <div className="page-sub">只读 · 全量留存 · 只追加不可改 · 支持需求 / 动作 / 时间三条件检索</div>
      <Card
        size="small"
        title="审计记录"
        extra={
          <Button size="small" icon={<ReloadOutlined />} loading={loading} onClick={refresh}>
            刷新
          </Button>
        }
      >
      <Space wrap className="req-filter-bar" data-testid="audit-filters">
        <Input
          data-testid="audit-req"
          allowClear
          style={{ width: 240 }}
          placeholder="需求编号 / 名称 / 数字 ID（回车查询）"
          value={reqInput}
          onChange={(e) => setReqInput(e.target.value)}
          onPressEnter={applyFilters}
        />
        <Select
          data-testid="audit-action"
          allowClear
          showSearch
          optionFilterProp="label"
          style={{ width: 200 }}
          placeholder="全部动作"
          value={actionInput}
          onChange={(v) => setActionInput(v)}
          options={ACTION_OPTIONS}
        />
        <DatePicker.RangePicker
          data-testid="audit-range"
          value={rangeInput}
          allowClear={false}
          format="YYYY-MM-DD"
          onChange={(v) => {
            if (v && v[0] && v[1]) {
              setRangeInput([v[0], v[1]]);
            }
          }}
        />
        <Button size="small" type="primary" onClick={applyFilters}>查询</Button>
        <Button size="small" onClick={resetFilters}>重置</Button>
      </Space>

      {error ? (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message="加载失败，请重试"
          description={error}
          action={<Button size="small" onClick={refresh}>重试</Button>}
        />
      ) : null}

      <Table<AuditLogVO>
        className="b-table audit-table"
        rowKey="id"
        size="small"
        loading={loading}
        columns={columns}
        dataSource={records}
        tableLayout="fixed"
        scroll={{ x: TABLE_WIDTH }}
        locale={{ emptyText }}
        pagination={tablePagination({
          current: page,
          pageSize: size,
          total,
          pageSizeOptions: PAGE_SIZE_OPTIONS,
          // 总数文案常显：单页也显示；total=0 时只显示「共 0 条」
          showTotal: (t, range) =>
            (t === 0 ? '共 0 条' : `第 ${range[0]}-${range[1]} 条 / 共 ${t} 条`),
          onChange: handlePageChange,
        })}
      />
    </Card>
    </div>
  );
}
