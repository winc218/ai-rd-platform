import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, message } from 'antd';
import { codeGenApi } from '../api/codeGen';
import type { MrReviewNotePageVO, MrReviewNoteSyncVO, MrReviewNoteVO } from '../api/codeGen';
import { TIMEOUT_MESSAGE, isTimeoutError } from '../api/client';
import { usePermission } from '../stores/auth';
import {
  ACTION_HANDLED,
  ACTION_LABELS,
  DATA_SOURCE_COPY,
  emptyStateCopy,
  errorCopy,
  groupNotes,
  hasError,
  lastSyncedCopy,
  noMrCopy,
  noteCountOf,
  previewBody,
  resolveActions,
  resolvedLabel,
  resolvedSummary,
  scopeCopy,
  shouldCollapseBody,
  sourceLabel,
  syncResultCopy,
} from '../utils/mrReviewNote';
import type { MrNoteActionKey } from '../utils/mrReviewNote';

/**
 * MR 评审意见（P0-3）——「平台看见了什么」。
 *
 * <h3>它为什么必须存在</h3>
 * <p>后端把意见收进 `mr_review_note` 之后，页面上<b>没有任何地方能看见</b>：
 * 评审人在 MR 上写"这里空指针"，平台知道，但用户不知道平台知道。这与本项目反复出现的那类
 * 「算得出来但没接上线」是同一种缺陷——接口全绿、界面无从进入，等于没做。</p>
 *
 * <h3>为什么容器 / 展示分离</h3>
 * <p>与 `ChangePlanPanel` / `FileRetryPanel` 同一条理由：本屏的红线<b>肉眼验不了</b>——
 * 「0 条意见给的是空态，读失败给的是重试」要恰好让接口返回 null 或抛错；
 * 「提示语提到的按钮真的画出来了」只能数 DOM 里的 `mr-note-action-*`。
 * 拆出 {@link MrReviewNoteView} 后，`scripts/mr-review-note-contract.test.mjs`
 * 直接对 `renderToStaticMarkup` 的真实 DOM 断言。</p>
 *
 * <h3>这一屏只说三件"平台不知道/不保证"的事</h3>
 * <ol>
 *   <li>数据来自 GitLab，平台只做镜像；</li>
 *   <li>最近一次同步是什么时候、来自 webhook 还是人点的同步；</li>
 *   <li>「已解决 N / 总 M」的主语是 GitLab，不是平台。</li>
 * </ol>
 * <p>以及一句口径边界：本版只展示，不自动修改代码。</p>
 */

function serverMessage(error: any): string {
  const msg = error?.response?.data?.message;
  if (typeof msg === 'string' && msg.trim().length > 0) {
    return msg.trim();
  }
  const fallback = typeof error?.message === 'string' ? error.message.trim() : '';
  return fallback || '请求没有成功，也没有拿到可显示的原因。';
}

export interface MrReviewNoteViewProps {
  /** 面板数据；null = 还没读到 / 没有（用 `loading` 与 `errorText` 区分）。 */
  page: MrReviewNotePageVO | null;
  loading: boolean;
  syncing: boolean;
  /** 服务端原话（读取失败的 502/503/409），空串 = 没失败。 */
  errorText?: string;
  /** 任务上有没有 MR；没有时给"去 GitLab 看 / 找管理员"，不给必然 409 的同步按钮。 */
  hasMr: boolean;
  /** 由 {@link resolveActions} 派生；按钮个数必须等于它（契约断言）。 */
  actions: MrNoteActionKey[];
  /** 最近一次同步的回执（六项核对数字）；null = 本次页面还没同步过。 */
  syncResult?: MrReviewNoteSyncVO | null;
  onAction?: (key: MrNoteActionKey) => void;
  onToggleBody?: (id: number) => void;
  /** 已展开正文的意见 id。 */
  expanded?: number[];
  /** 分页（整个 MR 的口径在 page.total，不在本页数组长度）。 */
  onPageChange?: (page: number) => void;
}

/** 展示层：只决定画什么，不发请求。 */
export function MrReviewNoteView(props: MrReviewNoteViewProps): React.ReactElement {
  const { page, loading, syncing, errorText, hasMr, actions, syncResult } = props;
  const expanded = props.expanded ?? [];
  const counts = groupNotes(page);
  const total = noteCountOf(page);
  const failed = hasError(errorText);

  const columns = (withFile: boolean) => {
    const cols: any[] = [];
    if (withFile) {
      cols.push({
        title: '文件:行号',
        key: 'file',
        width: 260,
        render: (_: any, row: MrReviewNoteVO) => (
          <code style={{ fontSize: 12, wordBreak: 'break-all' }}>
            {row.filePath ?? '（未锚定文件）'}
            {typeof row.lineNumber === 'number' ? `:${row.lineNumber}` : ''}
          </code>
        ),
      });
    }
    cols.push(
      {
        title: '作者',
        key: 'author',
        width: 150,
        render: (_: any, row: MrReviewNoteVO) => (
          <Space direction="vertical" size={0}>
            <span style={{ fontSize: 12 }}>{row.authorUsername}</span>
            {/* U5：未登记作者的意见照样收，这里只做纯展示说明，不阻塞任何操作 */}
            {row.authorIsPlatformUser ? null : (
              <span style={{ fontSize: 11, color: '#8a9bb0' }}>该账号未在平台登记</span>
            )}
          </Space>
        ),
      },
      {
        title: 'GitLab 时间',
        key: 'at',
        width: 170,
        render: (_: any, row: MrReviewNoteVO) => (
          <span style={{ fontSize: 12 }}>{row.gitlabCreatedAt ?? '—'}</span>
        ),
      },
      {
        title: '状态',
        key: 'resolved',
        width: 90,
        render: (_: any, row: MrReviewNoteVO) => {
          const label = resolvedLabel(row.resolved);
          // 三态各自一种颜色：null 是"不适用"，不能和"未解决"同色（同色 = 同一个结论）
          const color = row.resolved === true ? 'green' : row.resolved === false ? 'orange' : 'default';
          return <Tag color={color} style={{ fontSize: 11 }}>{label}</Tag>;
        },
      },
      {
        title: '来源',
        key: 'source',
        width: 100,
        render: (_: any, row: MrReviewNoteVO) => (
          <span style={{ fontSize: 12 }}>{sourceLabel(row.source)}</span>
        ),
      },
      {
        title: '意见内容（原文）',
        key: 'body',
        render: (_: any, row: MrReviewNoteVO) => {
          const open = expanded.includes(row.id);
          const collapsed = shouldCollapseBody(row.body, open);
          return (
            <div style={{ fontSize: 12, whiteSpace: 'pre-wrap', wordBreak: 'break-word' }}>
              {collapsed ? previewBody(row.body) : row.body}
              {shouldCollapseBody(row.body, false) ? (
                <Button
                  type="link"
                  size="small"
                  data-testid={`mr-note-body-toggle-${row.id}`}
                  onClick={() => props.onToggleBody?.(row.id)}
                >
                  {open ? '收起' : '展开全文'}
                </Button>
              ) : null}
            </div>
          );
        },
      },
    );
    return cols;
  };

  return (
    <Card
      size="small"
      style={{ marginBottom: 12 }}
      data-testid="mr-review-note-panel"
      title={
        <Space size={8} wrap>
          <span>评审意见</span>
          <span style={{ fontSize: 12, color: '#8a9bb0', fontWeight: 400 }}>
            {page?.mrIid ? `MR !${page.mrIid}` : 'MR 评审意见'}
          </span>
        </Space>
      }
    >
      {/* 三项知情边界恒常显示：不管 0 条、有意见、还是读失败，用户都要能判断"平台看到的是不是全量" */}
      <div data-testid="mr-note-boundaries" style={{ fontSize: 12, lineHeight: 2, marginBottom: 8 }}>
        <div>{DATA_SOURCE_COPY}</div>
        <div>{lastSyncedCopy(page?.lastSyncedAt, page?.lastSource)}</div>
        <div>{resolvedSummary(page?.resolvedCount ?? 0, total)}</div>
        <div style={{ color: '#8a9bb0' }}>{scopeCopy()}</div>
      </div>

      {/* 读失败：给具体原因 + 重试，绝不与"0 条意见"共用一个空态 */}
      {failed ? (
        <Alert type="error" showIcon style={{ marginBottom: 10 }} data-testid="mr-note-error"
          message={errorCopy(errorText)} />
      ) : null}

      {/* 没有 MR：说清出路（去 GitLab 核对 / 找管理员补录），不诱导点同步 */}
      {!hasMr ? (
        <Alert type="warning" showIcon style={{ marginBottom: 10 }} data-testid="mr-note-no-mr"
          message={noMrCopy()} />
      ) : null}

      {/* 0 条：空态。只在"确实是 0"时出现，不与读失败混用 */}
      {hasMr && !failed && total === 0 ? (
        <Alert type="info" showIcon style={{ marginBottom: 10 }} data-testid="mr-note-empty"
          message={emptyStateCopy({ hasMr, noteCount: total })} />
      ) : null}

      {syncResult ? (
        <Alert type="success" showIcon style={{ marginBottom: 10 }} data-testid="mr-note-sync-result"
          message={syncResultCopy(syncResult)} />
      ) : null}

      <div style={{ marginBottom: 8, fontSize: 12, color: '#8a9bb0' }}>
        {loading ? '正在读取…' : `本次读取 ${counts.diff.length + counts.overall.length} 条（该 MR 共 ${total} 条）`}
      </div>

      {counts.diff.length > 0 ? (
        <div style={{ marginBottom: 12 }}>
          <div style={{ fontSize: 12, fontWeight: 600, marginBottom: 4 }}>行内意见（{counts.diff.length}）</div>
          <div data-testid="mr-note-diff-table">
            <Table size="small" rowKey="id" pagination={false} dataSource={counts.diff} columns={columns(true)} />
          </div>
        </div>
      ) : null}

      {counts.overall.length > 0 ? (
        <div style={{ marginBottom: 12 }}>
          <div style={{ fontSize: 12, fontWeight: 600, marginBottom: 4 }}>整体评论（{counts.overall.length}）</div>
          <div data-testid="mr-note-overall-table">
            <Table size="small" rowKey="id" pagination={false} dataSource={counts.overall} columns={columns(false)} />
          </div>
        </div>
      ) : null}

      {/* 按钮由 actions 派生：文案提到哪个 key，这里就一定有对应按钮（结构上无法分叉） */}
      <Space size={10} wrap>
        {actions.filter((key) => ACTION_HANDLED[key]).map((key) => (
          <Button
            key={key}
            size="small"
            data-testid={`mr-note-action-${key}`}
            loading={key === 'SYNC_NOW' && syncing}
            disabled={key === 'SYNC_NOW' && syncing}
            onClick={() => props.onAction?.(key)}
          >
            {ACTION_LABELS[key]}
          </Button>
        ))}
        {page && page.total > page.size ? (
          <Space size={4}>
            <Button size="small" disabled={page.page <= 1}
              onClick={() => props.onPageChange?.(page.page - 1)}>
              上一页
            </Button>
            <span style={{ fontSize: 12 }}>
              第 {page.page} 页 / 共 {Math.max(1, Math.ceil(page.total / page.size))} 页
            </span>
            <Button size="small" disabled={page.page * page.size >= page.total}
              onClick={() => props.onPageChange?.(page.page + 1)}>
              下一页
            </Button>
          </Space>
        ) : null}
      </Space>
    </Card>
  );
}

/**
 * 容器：读列表、同步一次、翻页。
 *
 * @param props.task   目标代码生成任务（用到 `id` / `mrIid` / `mrUrl`）
 * @param props.onDone 同步后的回调（父级刷新任务行与需求）
 */
export default function MrReviewNotePanel({ task, onDone }: { task: any; onDone?: () => void }) {
  // 与后端 @PreAuthorize("hasAuthority('codegen:review-note:read')") 逐字对齐：
  // 没权限就整块不渲染，而不是画一个点了 403 的按钮——后者会让人以为是自己操作错了。
  const canRead = usePermission('codegen:review-note:read');
  const taskId = Number(task?.id);
  const mrIid = task?.mrIid === null || task?.mrIid === undefined ? '' : String(task.mrIid).trim();
  const hasMr = mrIid.length > 0;

  const [page, setPage] = useState<MrReviewNotePageVO | null>(null);
  const [pageNo, setPageNo] = useState(1);
  const [loading, setLoading] = useState(false);
  const [syncing, setSyncing] = useState(false);
  const [errorText, setErrorText] = useState('');
  const [syncResult, setSyncResult] = useState<MrReviewNoteSyncVO | null>(null);
  const [expanded, setExpanded] = useState<number[]>([]);
  /** 同一 tick 内重复点击的同步守卫（`disabled` 要等一次 re-render 才生效）。 */
  const inflightRef = useRef(false);

  const load = useCallback(async () => {
    if (!Number.isFinite(taskId)) {
      setPage(null);
      return;
    }
    setLoading(true);
    try {
      const resp: any = await codeGenApi.listMrReviewNotes(taskId, pageNo);
      setPage((resp?.data?.data ?? null) as MrReviewNotePageVO | null);
      setErrorText('');
    } catch (e: any) {
      // 读失败与"0 条意见"必须分开：先把数据清空，再由 errorText 决定渲染重试而不是空态。
      setPage(null);
      setErrorText(isTimeoutError(e) ? TIMEOUT_MESSAGE : serverMessage(e));
    } finally {
      setLoading(false);
    }
  }, [taskId, pageNo]);

  useEffect(() => {
    setPage(null);
    setErrorText('');
    setSyncResult(null);
    setExpanded([]);
    load();
  }, [load]);

  const doSync = async () => {
    if (inflightRef.current || syncing || !Number.isFinite(taskId)) {
      return;
    }
    inflightRef.current = true;
    setSyncing(true);
    setErrorText('');
    setSyncResult(null);
    // 失败文案要在 load() 之后写回：load 成功会 setErrorText('') 把它抹掉，
    // 而用户刚点的正是"同步"，抹掉之后他看到的是"什么都没发生"。
    let failure = '';
    let result: MrReviewNoteSyncVO | null = null;
    try {
      const resp: any = await codeGenApi.syncMrReviewNotes(taskId);
      result = (resp?.data?.data ?? null) as MrReviewNoteSyncVO | null;
    } catch (e: any) {
      failure = isTimeoutError(e) ? TIMEOUT_MESSAGE : serverMessage(e);
    }
    await load();
    if (failure) {
      setErrorText(failure);
    }
    if (result) {
      setSyncResult(result);
    }
    setSyncing(false);
    inflightRef.current = false;
    onDone?.();
  };

  const onAction = (key: MrNoteActionKey) => {
    if (key === 'SYNC_NOW') {
      doSync();
      return;
    }
    if (key === 'OPEN_MR') {
      const url = typeof task?.mrUrl === 'string' ? task.mrUrl.trim() : '';
      if (url) {
        window.open(url, '_blank', 'noopener,noreferrer');
      } else {
        // 没有链接就别假装能跳转：说清下一步是什么。
        message.info('这个任务上还没有 MR 链接。请到 GitLab 对应仓库的 Merge requests 里查看该 MR。');
      }
      return;
    }
    message.info('请联系平台管理员核对该任务的仓库映射与 MR 记录。');
  };

  if (!canRead) {
    return null;
  }

  return (
    <MrReviewNoteView
      page={page}
      loading={loading}
      syncing={syncing}
      errorText={errorText}
      hasMr={hasMr}
      actions={resolveActions({ hasMr, noteCount: noteCountOf(page), errorText })}
      syncResult={syncResult}
      expanded={expanded}
      onAction={onAction}
      onToggleBody={(id) => setExpanded((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]))}
      onPageChange={(next) => setPageNo(Math.max(1, next))}
    />
  );
}
