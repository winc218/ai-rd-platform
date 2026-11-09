import React, { useEffect, useState } from 'react';
import {
  Button, Card, Checkbox, Drawer, List, Space, Table, Tabs, Tag, Tooltip, message,
} from 'antd';
import {
  ArrowLeftOutlined, DownloadOutlined, ExportOutlined, SwapOutlined,
} from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import {
  acApi, backlogApi, downloadBlob, sprintApi, storyApi,
} from '../api';
import { AcStatusTag } from '../components/Common';
import { tablePagination } from '../components/tablePagination';
import { formatTime } from '../api/reject';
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

  const doAccept = async (ac: any) => {
    await acApi.accept(ac.id);
    message.success(`已验收 ${ac.code}`);
    openAcs(expandedStory);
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
        open={!!expandedStory} onClose={() => setExpandedStory(null)} width={620}
      >
        {!expandedStory?.allClarified && (
          <Tag color="orange" style={{ marginBottom: 12 }}>
            该故事尚有 AC 未澄清，验收确认按钮已置灰（澄清确认与验收确认相互独立）
          </Tag>
        )}
        <List
          dataSource={acs}
          renderItem={(ac: any) => (
            <List.Item
              actions={[
                ac.acceptedBy ? (
                  <Tag key="a" color="purple">已验收 · {ac.acceptedByName} · {String(ac.acceptedAt).slice(0, 10)}</Tag>
                ) : (
                  <Tooltip key="a" title={!expandedStory?.allClarified ? '故事未全澄清，不可验收' : !canAccept ? '无验收权限' : '演示会验收确认'}>
                    <Checkbox
                      disabled={!expandedStory?.allClarified || !canAccept}
                      onChange={() => doAccept(ac)}
                    >
                      验收确认
                    </Checkbox>
                  </Tooltip>
                ),
              ]}
            >
              <List.Item.Meta
                title={<Space><code style={{ fontSize: 12 }}>{ac.code}</code><AcStatusTag status={ac.status} /></Space>}
                description={ac.content}
              />
            </List.Item>
          )}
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
