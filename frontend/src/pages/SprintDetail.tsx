import React, { useEffect, useMemo, useState } from 'react';
import {
  Button, Card, Drawer, List, Space, Table, Tabs, Tag, Tooltip, message,
} from 'antd';
import {
  ArrowLeftOutlined, DownloadOutlined, ExportOutlined, SwapOutlined,
} from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import {
  acApi, backlogApi, downloadBlob, sprintApi, storyApi,
} from '../api';
import type { AcDeclarationInput, BasisInputVO } from '../api';
import AcBasisList from '../components/AcBasisList';
import { tablePagination } from '../components/tablePagination';
import { formatTime } from '../api/reject';
import { countAcStates } from '../utils/acceptanceGate';
import { usePermission } from '../stores/auth';

/** 迭代详情：故事清单（7 列）+ 产品 Backlog 拉入 + AC 展开验收 + 迁移留痕 + Excel 导出。 */
export default function SprintDetail() {
  const { id } = useParams();
  const sprintId = Number(id);
  const [stories, setStories] = useState<any[]>([]);
  const [backlog, setBacklog] = useState<any[]>([]);
  const [summary, setSummary] = useState<any>({});
  const [selectedBacklog, setSelectedBacklog] = useState<number[]>([]);
  const [expandedStory, setExpandedStory] = useState<any>(null);
  const [acs, setAcs] = useState<any[]>([]);
  const [historyOf, setHistoryOf] = useState<any>(null);
  const [history, setHistory] = useState<any[]>([]);
  const navigate = useNavigate();
  const canAssign = usePermission('story:sprint-assign');
  const canAccept = usePermission('ac:accept');
  const canExport = usePermission('excel:export');

  /**
   * 开启态的 AC 计数（**故事级**，抽屉里那一行用）。
   *
   * <p>关掉开关时 `/acs` 只有 12 个键、元素上没有 `acceptanceState`，这里返回 `null`
   * ——抽屉里那块拆分**整块不渲染**（不是渲染成 0/0）。这是"关闭态逐字不动"的落点。</p>
   *
   * <p>为什么不读 `/acceptance-summary`：那是**需求级**汇总，而这个抽屉说的是"这个故事的
   * AC"（PRD AC22 的判据就是"某故事 10 条 AC，其中 C3 D1 E1 F1"）。两页口径同源
   * ——都是服务端逐条 `classify` 的产物，只是聚合粒度不同。</p>
   */
  const gateCounts = useMemo(
    () => (acs.some((ac) => ac?.acceptanceState != null) ? countAcStates(acs) : null),
    [acs],
  );

  const load = async () => {
    const [s, b, sum] = await Promise.all([
      sprintApi.stories(sprintId),
      backlogApi.list(),
      sprintApi.summary(sprintId),
    ]);
    setStories(s.data.data || []);
    setBacklog(b.data.data || []);
    setSummary(sum.data.data || {});
  };

  useEffect(() => {
    load().catch(() => undefined);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sprintId]);

  const openAcs = async (story: any) => {
    setExpandedStory(story);
    const resp = await storyApi.acs(story.storyId);
    setAcs(resp.data.data || []);
  };

  /**
   * 验收（演示会）。**签名带"表态"**（v1.5，设计 §4.3）：
   * 门禁开启时必须二选一——挂依据或声明免证，未表态后端会 400 且不产生"半条验收"。
   */
  const doAccept = async (ac: any, declaration: AcDeclarationInput) => {
    await acApi.accept(ac.id, declaration);
    message.success(`已验收 ${ac.code}`);
    await openAcs(expandedStory);
    load();
  };

  /** 补挂依据（只追加；写当前轮）。E/F 那两轮会被服务端 409 挡下——不能事后补挂洗白。 */
  const doAppendBasis = async (ac: any, basis: BasisInputVO[]) => {
    await acApi.appendBasis(ac.id, basis);
    message.success(`已补挂 ${basis.length} 条依据（${ac.code}）`);
    await openAcs(expandedStory);
    load();
  };

  /** 取消验收（只作废该轮依据，行数不减）。重新验收的唯一正确入口，避免旧轮依据留成孤儿。 */
  const doUnaccept = async (ac: any) => {
    await acApi.unaccept(ac.id);
    message.success(`已取消验收 ${ac.code}`);
    await openAcs(expandedStory);
    load();
  };

  const columns: any[] = [
    { title: '编号', dataIndex: 'storyCode', width: 240, ellipsis: { showTitle: true }, render: (c: string) => <code style={{ fontSize: 12 }}>{c}</code> },
    {
      title: '名称', dataIndex: 'storyTitle', width: 240,
      ellipsis: { showTitle: true },
      // 点击其他位置（名称）→ 展开 AC 并验收
      render: (t: string, s: any) => <a onClick={() => openAcs(s)}>{t}</a>,
    },
    { title: '所属需求', dataIndex: 'requirementCode', width: 190, ellipsis: { showTitle: true }, render: (c: string, s: any) => <span>{c}<div style={{ fontSize: 11, color: '#8a9bb0' }}>{s.requirementName}</div></span> },
    { title: '所属特性', dataIndex: 'featureName', width: 160, ellipsis: { showTitle: true } },
    {
      title: '当前所处阶段', dataIndex: 'currentStage', width: 130,
      // 只有点击「当前所处阶段」→ 跳需求详情定位节点
      render: (stage: string, s: any) => (
        <a onClick={() => navigate(`/requirements/${s.requirementId}?focusStage=&storyId=${s.storyId}`)}>
          <Tag color="processing">{stage}</Tag>
        </a>
      ),
    },
    {
      title: '故事点', dataIndex: 'storyPoint', width: 80,
      render: (p: number, s: any) => (
        <Tag color={s.storyPointSource === 'AI_ESTIMATED' ? 'geekblue' : 'purple'}>{p ?? '-'}</Tag>
      ),
    },
    {
      title: 'AC 状态', width: 130,
      render: (_: any, s: any) => (
        <a onClick={() => openAcs(s)}>
          <Tag color={s.allClarified ? 'green' : 'orange'}>{s.acStatus}</Tag>
          <span style={{ fontSize: 11, color: '#8a9bb0' }}>
            澄清 {s.acClarified}/{s.acTotal} · 验收 {s.acAccepted}/{s.acTotal}
            {/* 开启态必须与拆分同屏（PRD AC22）：只给"验收 x/y"的实现要红。
                `x/y` 只说"勾过几条"，不区分那次验收发生在开关的哪个状态 ——
                10 条全勾过、其中 2 条是关闭期验收的（E 态）时，行显示 10/10 而 ⑧ 会拦。
                用词纪律（lead 裁决，三个词不重叠）：「门禁满足」= C+D（含免证）、
                「带依据」只指 C、「待重验收」只指 E+F。这里只有前两者之一，故叫「门禁满足」。
                两个数由服务端按门禁口径逐条判定后下发；关闭态没有这两个字段，本行**逐字不动**。 */}
            {typeof s.gateSatisfied === 'number' && typeof s.priorAccept === 'number' && (
              <>（门禁满足 {s.gateSatisfied} / 待重验收 {s.priorAccept}）</>
            )}
          </span>
        </a>
      ),
    },
    {
      title: '操作', width: 150,
      render: (_: any, s: any) => (
        <Space size={0}>
          <Tooltip title="迁移到其他迭代（留痕）">
            <Button
              type="link" size="small" icon={<SwapOutlined />}
              onClick={async () => {
                setHistoryOf(s);
                const resp = await storyApi.sprintHistory(s.storyId);
                setHistory(resp.data.data || []);
              }}
            >
              留痕
            </Button>
          </Tooltip>
          {canAssign && (
            <Tooltip title="移出迭代（回到 Backlog）">
              <Button
                type="link" size="small" danger icon={<ExportOutlined />}
                onClick={async () => {
                  await sprintApi.removeStory(sprintId, s.storyId);
                  message.success('已移出迭代');
                  load();
                }}
              />
            </Tooltip>
          )}
        </Space>
      ),
    },
  ];

  return (
    <div className="page-card">
      <Space style={{ marginBottom: 12 }}>
        <Button icon={<ArrowLeftOutlined />} type="text" onClick={() => navigate('/sprints')} />
        <span className="page-title" style={{ margin: 0 }}>迭代详情</span>
        <Tag color="blue">故事 {summary.storyCount ?? 0} 条</Tag>
        <Tag color="purple">故事点合计 {summary.totalStoryPoint ?? 0}</Tag>
        {canExport && (
          <Button
            size="small" icon={<DownloadOutlined />}
            onClick={async () => {
              const resp = await sprintApi.exportExcel(sprintId);
              downloadBlob(resp.data, `sprint-${sprintId}-清单.xlsx`);
              message.success('已导出 9 列 Excel 清单（含指派人）');
            }}
          >
            导出 Excel 清单
          </Button>
        )}
      </Space>
      <Tabs
        items={[
          {
            key: 'stories',
            label: `迭代故事清单（${stories.length}）`,
            children: (
              <Table
                rowKey="storyId" size="small" columns={columns} dataSource={stories}
                pagination={tablePagination()} scroll={{ x: 'max-content' }}
              />
            ),
          },
          {
            key: 'meetings',
            label: '会议卡点',
            children: <MeetingBoard sprintId={sprintId} onChanged={load} />,
          },
          {
            key: 'backlog',
            label: `产品 Backlog（${backlog.length}）`,
            children: (
              <Card
                size="small"
                title="未加入任何迭代的用户故事"
                extra={
                  canAssign && (
                    <Button
                      type="primary" size="small" disabled={selectedBacklog.length === 0}
                      onClick={async () => {
                        const resp = await sprintApi.assignStories(sprintId, selectedBacklog);
                        const failures = resp.data.data?.failures || [];
                        if (failures.length) {
                          message.warning(`部分拉入失败：${failures.join('；')}`);
                        } else {
                          message.success(`已拉入 ${selectedBacklog.length} 条故事（留痕）`);
                        }
                        setSelectedBacklog([]);
                        load();
                      }}
                    >
                      拉入本迭代（{selectedBacklog.length}）
                    </Button>
                  )
                }
              >
                <Table
                  rowKey="storyId" size="small"
                  scroll={{ x: 'max-content' }}
                  rowSelection={{
                    selectedRowKeys: selectedBacklog,
                    onChange: (keys) => setSelectedBacklog(keys as number[]),
                  }}
                  dataSource={backlog}
                  pagination={tablePagination()}
                  columns={[
                    { title: '故事编号', dataIndex: 'storyCode', width: 240, ellipsis: { showTitle: true }, render: (c: string) => <code style={{ fontSize: 12 }}>{c}</code> },
                    { title: '故事名称', dataIndex: 'storyTitle', width: 240, ellipsis: { showTitle: true } },
                    { title: '所属需求', dataIndex: 'requirementName', width: 180, ellipsis: { showTitle: true } },
                    { title: '所属特性', dataIndex: 'featureName', width: 160, ellipsis: { showTitle: true } },
                    { title: '故事点', dataIndex: 'storyPoint', width: 90, render: (p: number) => p ?? '-' },
                    {
                      title: 'AC 状态', width: 110,
                      render: (_: any, s: any) => <Tag color={s.allClarified ? 'green' : 'orange'}>{s.acStatus}</Tag>,
                    },
                  ]}
                />
              </Card>
            ),
          },
        ]}
      />

      {/* AC 验收抽屉（演示会：验收确认，独立于澄清；未全澄清置灰） */}
      <Drawer
        title={`AC 清单 — ${expandedStory?.storyCode} ${expandedStory?.storyTitle || ''}`}
        open={!!expandedStory} onClose={() => setExpandedStory(null)} width={720}
      >
        {!expandedStory?.allClarified && (
          <Tag color="orange" style={{ marginBottom: 12 }}>
            该故事尚有 AC 未澄清，验收确认按钮已置灰（澄清确认与验收确认相互独立）
          </Tag>
        )}
        {!canAccept && (
          <div style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 12 }}>
            当前角色没有验收权限（ac:accept），验收 / 挂依据按钮已隐藏。
          </div>
        )}
        {/*
          开启态的进度必须**自洽**（PRD §4.4.2 第 6 项 / AC22 / A10）：
          只给一个"验收 x/y"即红 —— 必须同屏给出「其中带依据 a 条 / 待重新验收 b 条」。
          两个数的口径与服务端恒等式一致（已勾选 = C+D+E+F，满足 = C+D，待重做 = E+F，
          见 utils/acceptanceGate.ts 文件头）；关闭态整块**不渲染**，一个字节都不加。
        */}
        {gateCounts && (
          <div
            style={{
              fontSize: 13, background: '#f7f9fc', border: '1px solid #e4e9f0',
              borderRadius: 4, padding: '8px 10px', marginBottom: 10,
            }}
          >
            <div>
              已勾选 <b>{gateCounts.accepted}</b>/{gateCounts.total}
              {' · '}
              门禁满足 <b>{gateCounts.gateSatisfied}</b> 条
            </div>
            <div style={{ fontSize: 12, color: '#5a6b7f', marginTop: 2 }}>
              {/* 三个词不重叠（lead 裁决）：「门禁满足」= C+D，「带依据」只指 C，「声明免证」只指 D，
                  三者满足「带依据 + 声明免证 == 门禁满足」，审计问"这 8 条怎么满足的"时能拆开答。 */}
              其中 带依据 {gateCounts.withBasis} 条 + 声明免证 {gateCounts.exempt} 条
              {' · '}待重验收 {gateCounts.prior} 条
            </div>
          </div>
        )}
        <AcBasisList
          acs={acs}
          requirementId={expandedStory?.requirementId}
          allowAccept={canAccept}
          acceptDisabled={!expandedStory?.allClarified || !canAccept}
          acceptDisabledReason={!expandedStory?.allClarified
            ? '故事未全澄清，不可验收'
            : '无验收权限'}
          onAccept={doAccept}
          onAppendBasis={doAppendBasis}
          onUnaccept={doUnaccept}
        />
      </Drawer>

      {/* 迁移留痕抽屉 */}
      <Drawer
        title={`迁移留痕 — ${historyOf?.storyCode || ''}`}
        open={!!historyOf} onClose={() => setHistoryOf(null)} width={480}
      >
        <List
          dataSource={history}
          locale={{ emptyText: '暂无迁移记录' }}
          renderItem={(h: any) => (
            <List.Item>
              <List.Item.Meta
                title={`${h.fromSprintId ? `迭代 #${h.fromSprintId}` : 'Backlog'} → ${h.toSprintId ? `迭代 #${h.toSprintId}` : 'Backlog'}`}
                description={`${h.operatorName} · ${formatTime(h.operateTime)}${h.reason ? ` · ${h.reason}` : ''}`}
              />
            </List.Item>
          )}
        />
      </Drawer>
    </div>
  );
}

/** 迭代会卡点：计划会（AC 澄清/故事点/任务模板）与演示会（AC 验收）记录，仅 AC 清单快照，不留纪要。 */
function MeetingBoard({ sprintId, onChanged }: { sprintId: number; onChanged: () => void }) {
  const [meetings, setMeetings] = useState<any[]>([]);

  const load = async () => {
    const resp = await sprintApi.meetings(sprintId);
    setMeetings(resp.data.data || []);
  };

  useEffect(() => {
    load().catch(() => undefined);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sprintId]);

  const record = async (type: 'PLANNING' | 'DEMO') => {
    await sprintApi.recordMeeting(sprintId, type, [
      { note: type === 'PLANNING' ? '计划会：AC 澄清确认 + 故事点/任务模板修正（快照）' : '演示会：AC 逐条验收确认（快照）' },
    ]);
    message.success(type === 'PLANNING' ? '迭代计划会卡点已登记' : '迭代演示会卡点已登记');
    load();
    onChanged();
  };

  return (
    <Card
      size="small"
      title="迭代的两个会议（卡点 + 留痕，不记会议纪要正文）"
      extra={
        <Space>
          <Button size="small" onClick={() => record('PLANNING')}>登记迭代计划会</Button>
          <Button size="small" onClick={() => record('DEMO')}>登记迭代演示会</Button>
        </Space>
      }
    >
      <List
        dataSource={meetings}
        locale={{ emptyText: '暂无会议卡点记录' }}
        renderItem={(m: any) => (
          <List.Item>
            <List.Item.Meta
              title={
                <Space>
                  <Tag color={m.meetingType === 'PLANNING' ? 'blue' : 'purple'}>
                    {m.meetingType === 'PLANNING' ? '迭代计划会' : '迭代演示会'}
                  </Tag>
                  <span style={{ fontSize: 12, color: '#8a9bb0' }}>
                    {m.operatorName} · {formatTime(m.meetingTime)}
                  </span>
                </Space>
              }
              description={<code style={{ fontSize: 12 }}>{m.acSummaryJson}</code>}
            />
          </List.Item>
        )}
      />
    </Card>
  );
}
