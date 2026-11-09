import React, { useEffect, useState } from 'react';
import {
  Alert, Button, Divider, Dropdown, Input, Modal, Progress, Radio, Segmented, Select, Space, Table, Tag, Tooltip, message,
} from 'antd';
import { DownOutlined, ReloadOutlined, RollbackOutlined } from '@ant-design/icons';
import { requirementApi, REJECT_TO_LABEL, formatTime, submitTestApi } from '../api';
import type { PhaseRejectRequest, RejectTo } from '../api';
import { FeaturePhaseStatusTag } from '../components/Common';
import { tablePagination } from '../components/tablePagination';
import { usePermission } from '../stores/auth';

/** 退回弹窗模式：⑫ 提测退回 / ⑬ UAT 退回。 */
type RejectMode = 'SUBMIT_TEST' | 'UAT';

/**
 * 提测管理（特性级 12/13 阶段）：按特性列出 + 状态筛选 + 前置校验置灰提示。
 *
 * <p>P1-5：为「已提交」「已完成（UAT 完成）」的行增加 ⑫ 提测退回 / ⑬ UAT 退回，
 * 弹窗选去向（故事返工 / 退回需规生成）+ 原因 + 可选指定不合格故事（§3.6）。</p>
 */
export default function SubmitTestManage() {
  const [status, setStatus] = useState<string>('ALL');
  const [keyword, setKeyword] = useState('');
  const [list, setList] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);
  const canSubmit = usePermission('feature:submit-test');
  const canUat = usePermission('feature:uat-complete');
  const canRejectSubmitTest = usePermission('feature:submit-test-reject');
  const canRejectUat = usePermission('feature:uat-reject');

  // ---- 退回弹窗 ----
  const [rejectMode, setRejectMode] = useState<RejectMode | null>(null);
  const [rejectRow, setRejectRow] = useState<any>(null);
  const [rejectTo, setRejectTo] = useState<RejectTo>('STORY_REWORK');
  const [rejectReason, setRejectReason] = useState('');
  const [rejectStoryIds, setRejectStoryIds] = useState<number[]>([]);
  const [storyOptions, setStoryOptions] = useState<Array<{ value: number; label: string }>>([]);
  const [storiesLoading, setStoriesLoading] = useState(false);
  const [storiesUnavailable, setStoriesUnavailable] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  // B：批量选择条
  const [selectedKeys, setSelectedKeys] = useState<React.Key[]>([]);
  const [batchBusy, setBatchBusy] = useState(false);

  const load = async () => {
    setLoading(true);
    try {
      const resp = await submitTestApi.list({
        status: status === 'ALL' ? undefined : status,
        keyword: keyword || undefined,
      });
      setList(resp.data.data || []);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [status]);

  /** 打开退回弹窗：重置去向/原因，并按特性拉取故事清单（失败降级为不可指定故事）。 */
  const openReject = async (mode: RejectMode, row: any) => {
    setRejectMode(mode);
    setRejectRow(row);
    setRejectTo('STORY_REWORK');
    setRejectReason('');
    setRejectStoryIds([]);
    setStoryOptions([]);
    setStoriesUnavailable(false);
    setStoriesLoading(true);
    try {
      const resp = await requirementApi.userStories(row.requirementId, row.featureId);
      const stories = resp.data?.data || [];
      setStoryOptions(stories.map((s: any) => ({
        value: s.id,
        label: `${s.code || s.id} ${s.title || ''}`.trim(),
      })));
    } catch (err: any) {
      setStoriesUnavailable(true);
      // eslint-disable-next-line no-console
      console.warn(
        `[submit-test-reject] 故事清单加载失败（HTTP ${err?.response?.status ?? '网络错误'}），`
        + '本次退回将不指定具体故事（仅按特性整体退回）',
      );
    } finally {
      setStoriesLoading(false);
    }
  };

  const closeReject = () => {
    setRejectMode(null);
    setRejectRow(null);
    setSubmitting(false);
  };

  const submitReject = async () => {
    if (!rejectMode || !rejectRow) return;
    if (!rejectReason.trim()) {
      message.warning('请填写退回原因');
      return;
    }
    const body: PhaseRejectRequest = { reason: rejectReason.trim(), rejectTo };
    if (rejectStoryIds.length > 0) {
      body.storyIds = rejectStoryIds;
    }
    setSubmitting(true);
    try {
      const resp = rejectMode === 'SUBMIT_TEST'
        ? await submitTestApi.rejectSubmitTest(rejectRow.featureId, body)
        : await submitTestApi.rejectUat(rejectRow.featureId, body);
      const data = resp.data?.data || {};
      const roundText = data.rejectRound ? `（第 ${data.rejectRound} 次退回）` : '';
      const statusAfter = data.requirementStatus ? `，需求状态：${data.requirementStatus}` : '';
      const roles = (data.todosCreatedForRoles || []).filter(Boolean);
      const roleText = roles.length > 0 ? `，已生成返工待办给 ${roles.join('、')}` : '';
      message.success(
        `${rejectMode === 'SUBMIT_TEST' ? '提测已退回' : 'UAT 已退回'}${roundText}`
        + `，去向：${REJECT_TO_LABEL[rejectTo]}${roleText}${statusAfter}`,
      );
      closeReject();
      load();
    } finally {
      setSubmitting(false);
    }
  };

  // 列对齐 03-交互原型「特性提测清单」（原型 1689-1693 行）：
  // 特性编号 / 特性名称 / 所属需求 / 8 阶段完成情况 / 提测状态 / UAT 完成状态 / 操作
  const columns: any[] = [
    {
      title: '特性编号', dataIndex: 'featureCode', width: 150,
      render: (c: string) => (
        <span style={{ fontFamily: '"SFMono-Regular", Consolas, monospace', fontSize: 11.5, color: '#1b4a8b', whiteSpace: 'nowrap' }}>
          {c || '-'}
        </span>
      ),
    },
    {
      title: '特性名称', dataIndex: 'featureName', width: 160, ellipsis: true,
      render: (n: string) => <Tooltip title={n}><span style={{ fontWeight: 600 }}>{n || '-'}</span></Tooltip>,
    },
    {
      title: '所属需求', dataIndex: 'requirementCode', width: 150,
      render: (c: string, r: any) => (
        <span>
          <span style={{ fontSize: 11.5, color: '#1b4a8b', whiteSpace: 'nowrap' }}>{c || '-'}</span>
          <div style={{ fontSize: 11.5, color: '#8a9bb0', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
            {r.requirementName}
          </div>
        </span>
      ),
    },
    {
      title: '8 阶段完成情况', width: 132,
      render: (_: any, r: any) => (
        <Tooltip title={`${r.passedStoryCount}/${r.totalStoryCount} 故事已完成 8 阶段`}>
          <Progress
            percent={r.totalStoryCount ? Math.round((r.passedStoryCount / r.totalStoryCount) * 100) : 0}
            size="small" format={() => `${r.passedStoryCount}/${r.totalStoryCount}`}
          />
        </Tooltip>
      ),
    },
    {
      title: '提测状态', width: 160,
      render: (_: any, r: any) => (
        <div>
          <FeaturePhaseStatusTag status={r.submitTestStatus} label={r.submitTestStatusLabel} />
          {r.submitTestTime && (
            <div style={{ fontSize: 11, color: 'var(--aird-text-tertiary)' }}>
              {r.submitTestOperatorName} · {String(r.submitTestTime).slice(0, 10)}
            </div>
          )}
          {/* ⑫ 退回留痕：第 N 次退回 + 原因 + 时间（后端字段未就绪时不渲染） */}
          {(r.submitTestRejectReason || r.submitTestRejectTime) && (
            <Tooltip
              title={`${r.submitTestRejectOperatorName || ''} ${formatTime(r.submitTestRejectTime)}：${r.submitTestRejectReason || ''}`}
            >
              <div style={{ fontSize: 11, color: '#d46b08' }}>
                {r.submitTestRejectRound ? `第 ${r.submitTestRejectRound} 次退回` : '已退回'}
                {r.submitTestRejectStoryIds ? '（含指定故事）' : ''}
              </div>
            </Tooltip>
          )}
        </div>
      ),
    },
    {
      title: 'UAT 状态', width: 160,
      render: (_: any, r: any) => (
        <div>
          <FeaturePhaseStatusTag status={r.uatStatus} label={r.uatStatusLabel} />
          {r.uatCompleteTime && (
            <div style={{ fontSize: 11, color: 'var(--aird-text-tertiary)' }}>
              {r.uatOperatorName} · {String(r.uatCompleteTime).slice(0, 10)}
            </div>
          )}
          {(r.uatRejectReason || r.uatRejectTime) && (
            <Tooltip title={`${r.uatRejectOperatorName || ''} ${formatTime(r.uatRejectTime)}：${r.uatRejectReason || ''}`}>
              <div style={{ fontSize: 11, color: '#cf1322' }}>
                {r.uatRejectRound ? `第 ${r.uatRejectRound} 次退回` : 'UAT 退回'}
                {r.uatRejectStoryIds ? '（含指定故事）' : ''}
              </div>
            </Tooltip>
          )}
        </div>
      ),
    },
    {
      // A1：固定右列 176px，主操作「提测」常显，「更多」收纳其余三个动作。
      // 列宽合计 178+172+176+138+168+168+176 = 1176（1440/1280 内容区宽度）；
      // 中间数据列在表格内部横向滚动，页面 body 不横向滚动。
      title: '操作', width: 176, fixed: 'right',
      render: (_: any, r: any) => {
        // ⑫ 提测退回：仅「已提交」的行可用；⑬ UAT 退回：仅「已完成」的行可用
        const submitRejectable = r.submitTestStatus === 'SUBMITTED';
        const uatRejectable = r.uatStatus === 'DONE' || r.uatStatus === 'UAT_REJECTED';
        const submitRejectReason = !canRejectSubmitTest
          ? '无提测退回权限（需需求管理员 / QA）'
          : submitRejectable ? '' : '仅「已提交」的特性可退回';
        const uatRejectReason = !canRejectUat
          ? '无 UAT 退回权限（需需求管理员 / QA）'
          : uatRejectable ? '' : '仅「UAT 已完成」的特性可退回';
        // 「更多」里的三项：复用原按钮的 disabled 与 Tooltip 原因（A1 只改收纳形态，不改行为）
        const moreItems = [
          {
            key: 'uat-complete',
            disabled: !canUat || !r.canUatComplete,
            label: (
              <Tooltip title={!canUat ? '无 UAT 操作权限' : r.uatDisabledReason || ''}>
                <span>标记 UAT 完成</span>
              </Tooltip>
            ),
            onClick: async () => {
              await submitTestApi.uatComplete(r.featureId);
              message.success('已标记 UAT 完成');
              load();
            },
          },
          {
            key: 'reject-submit-test',
            disabled: !canRejectSubmitTest || !submitRejectable,
            label: (
              <Tooltip title={submitRejectReason}>
                <span><RollbackOutlined /> 提测退回</span>
              </Tooltip>
            ),
            onClick: () => openReject('SUBMIT_TEST', r),
          },
          {
            key: 'reject-uat',
            disabled: !canRejectUat || !uatRejectable,
            label: (
              <Tooltip title={uatRejectReason}>
                <span><RollbackOutlined /> UAT 退回</span>
              </Tooltip>
            ),
            onClick: () => openReject('UAT', r),
          },
        ];
        return (
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
            <Tooltip title={!canSubmit ? '无提测权限' : r.submitDisabledReason || ''}>
              <Button
                size="small" type="primary" style={{ width: 64, paddingInline: 0 }}
                disabled={!canSubmit || !r.canSubmitTest}
                onClick={async () => {
                  await submitTestApi.submit(r.featureId);
                  message.success('提测成功');
                  load();
                }}
              >
                提测
              </Button>
            </Tooltip>
            <Dropdown menu={{ items: moreItems }} trigger={['click']} placement="bottomRight">
              <Button size="small" style={{ width: 64, paddingInline: 0 }}>
                更多 <DownOutlined style={{ fontSize: 10 }} />
              </Button>
            </Dropdown>
          </div>
        );
      },
    },
  ];

  const selectedRows = list.filter((r: any) => selectedKeys.includes(r.featureId));
  const batchSubmittable = selectedRows.filter((r: any) => r.canSubmitTest);

  /** 批量提测：逐条调用既有提测接口，汇总成功/失败数（失败行由全局提示，不中断）。 */
  const batchSubmit = async () => {
    if (!canSubmit) {
      message.warning('无提测权限');
      return;
    }
    if (batchSubmittable.length === 0) {
      message.warning('所选特性均不满足提测前提（需该特性下全部故事完成 8 阶段）');
      return;
    }
    setBatchBusy(true);
    let ok = 0;
    let fail = 0;
    for (const row of batchSubmittable) {
      try {
        await submitTestApi.submit(row.featureId);
        ok += 1;
      } catch {
        fail += 1;
      }
    }
    setBatchBusy(false);
    setSelectedKeys([]);
    message.success(`批量提测完成：成功 ${ok} 项${fail ? `，失败 ${fail} 项` : ''}`);
    load();
  };

  return (
    <div className="page-card">
      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 12 }}>
        <div>
          <div className="page-title">提测管理</div>
          <div className="page-sub">特性级 12/13 阶段：提测前提 = 特性下所有故事完成 8 阶段；UAT 完成前提 = 已提测</div>
        </div>
        <Space>
          <Segmented
            value={status}
            onChange={(v) => setStatus(String(v))}
            options={[
              { label: '全部', value: 'ALL' },
              { label: '待提测', value: 'NOT_SUBMITTED' },
              { label: '已提测', value: 'SUBMITTED' },
              { label: 'UAT完成', value: 'UAT_DONE' },
              { label: '提测退回', value: 'SUBMIT_TEST_REJECTED' },
              { label: 'UAT不通过', value: 'UAT_REJECTED' },
            ]}
          />
          <Input.Search
            placeholder="特性编号/名称" allowClear style={{ width: 200 }}
            onSearch={(v) => { setKeyword(v); setTimeout(load, 0); }}
          />
          <Button icon={<ReloadOutlined />} onClick={load} loading={loading} />
        </Space>
      </div>
      {/* 说明条①（对齐原型 1667-1669 行）：本页以特性为单位 */}
      <div className="alert-blue-note">
        本页以<b>特性为单位</b>管理<b>提测</b>与 <b>UAT 完成</b>状态（特性级人工操作）；<b>8 阶段为需求级项目组内部流程</b>。
      </div>
      {/* 说明条②（对齐原型 1683 行）：操作前提（紫） */}
      <div className="alert-purple-note">
        <b>操作前提：</b>「提测」需该特性下<b>所有用户故事均完成前 8 阶段</b>，否则按钮置灰并提示「该特性下尚有用户故事未完成 8 阶段」；「标记UAT完成」需<b>该特性已提测</b>，否则置灰并提示「请先完成提测」。
      </div>
      {true && (
        <div className="batch-bar" data-testid="submit-batch-bar">
          <span>
            已选 <b>{selectedKeys.length}</b> 项{selectedRows.length !== selectedKeys.length ? '（当前页）' : ''}
            ，满足提测条件 {batchSubmittable.length} 项
          </span>
          <Space>
            <Button
              size="small"
              type="primary"
              loading={batchBusy}
              disabled={!canSubmit || batchSubmittable.length === 0}
              onClick={batchSubmit}
            >
              批量提测
            </Button>
            <Button size="small" onClick={() => setSelectedKeys([])}>清空选择</Button>
          </Space>
        </div>
      )}
      <Table
        className="b-table"
        rowKey="featureId" loading={loading} columns={columns} dataSource={list}
        rowSelection={{ selectedRowKeys: selectedKeys, onChange: (keys) => setSelectedKeys(keys) }}
        pagination={tablePagination()} tableLayout="fixed" scroll={{ x: 1088 }}
      />

      {/* ⑫⑬ 退回弹窗：去向 + 原因 + 指定不合格故事 */}
      <Modal
        title={`${rejectMode === 'SUBMIT_TEST' ? '提测退回' : 'UAT 退回'} — ${rejectRow?.featureCode || ''} ${rejectRow?.featureName || ''}`}
        open={rejectMode != null}
        onCancel={closeReject}
        onOk={submitReject}
        confirmLoading={submitting}
        okText="确认退回"
        okButtonProps={{ danger: true }}
        width={580}
        destroyOnClose
      >
        <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 6 }}>
          退回去向（默认「故事返工」不影响需求状态；「退回需规生成」会把需求回退并重跑 ⑤⑥⑦⑧）
        </div>
        <Radio.Group value={rejectTo} onChange={(e) => setRejectTo(e.target.value as RejectTo)} style={{ width: '100%' }}>
          <Space direction="vertical" size={8} style={{ width: '100%' }}>
            <Radio value="STORY_REWORK">
              <span style={{ fontWeight: 600 }}>{REJECT_TO_LABEL.STORY_REWORK}</span>
              <div style={{ fontSize: 12, color: '#8a9bb0' }}>
                特性标记为「已退回」，需求状态保持「已完成」，只给重做方挂返工待办。
              </div>
            </Radio>
            <Radio value="BACK_TO_SPEC_GEN">
              <span style={{ fontWeight: 600 }}>{REJECT_TO_LABEL.BACK_TO_SPEC_GEN}</span>
              <div style={{ fontSize: 12, color: '#8a9bb0' }}>
                需求从「已完成」回退到「代码生成评审中」，异步重跑 ⑤⑥⑦ 后重新出报告并回到 ⑧ 待确认；已纳入已投产计划的需求不可退回。
              </div>
            </Radio>
          </Space>
        </Radio.Group>

        <Divider style={{ margin: '14px 0 10px' }} />

        <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 6 }}>
          指定不合格故事（可选；仅记录到退回留痕，不指定则按特性整体退回）
        </div>
        <Select
          mode="multiple"
          allowClear
          showSearch
          optionFilterProp="label"
          style={{ width: '100%' }}
          placeholder={storiesUnavailable ? '故事清单不可用（可留空）' : '选择不合格的用户故事（可留空）'}
          loading={storiesLoading}
          value={rejectStoryIds}
          options={storyOptions}
          onChange={(values: number[]) => setRejectStoryIds(values)}
          maxTagCount="responsive"
        />

        <Divider style={{ margin: '14px 0 10px' }} />

        <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 6 }}>退回原因（必填）</div>
        <Input.TextArea
          rows={3}
          value={rejectReason}
          onChange={(e) => setRejectReason(e.target.value)}
          placeholder="例如：UAT 发现审批流退回后状态未回滚"
        />
        {storiesUnavailable && (
          <Alert
            type="warning" showIcon style={{ marginTop: 10 }}
            message="故事清单加载失败"
            description="本次退回将不指定具体故事；退回原因与去向仍会正常留痕。"
          />
        )}
      </Modal>
    </div>
  );
}
