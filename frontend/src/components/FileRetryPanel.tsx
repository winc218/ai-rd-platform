import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Checkbox, Space, Tag } from 'antd';
import { codeGenApi } from '../api/codeGen';
import type { CodeGenFileVO, FileRetryVO } from '../api/codeGen';
import { TIMEOUT_MESSAGE, isTimeoutError } from '../api/client';
import { usePermission } from '../stores/auth';
import {
  buildExpectedSha256,
  canShowRetryPanel,
  formatFileSize,
  isSelectableFile,
  mergeIntoSelection,
  pickExistingSelection,
  summarizeResult,
} from '../utils/fileRetry';
import type { FileRetryTone } from '../utils/fileRetry';

/**
 * 按文件重做（P0-2）——勾选、提交、结果回显。
 *
 * <h3>它为什么必须存在</h3>
 * <p>在这个面板之前，`code_gen_file` 里到底有哪些文件，前端<b>没有任何地方可查</b>：
 * 只有详情、`artifacts-rejected`（被拒明细）、`outbox`（分支真实内容）和 `patch-bundle`
 * （整包 zip）。没有清单，人就<b>没有地方勾文件</b>，"按文件重做"在界面上根本没有入口——
 * 后端接口全绿、界面无从进入，是这轮反复出现的那类「算得出来但没接上线」。</p>
 *
 * <h3>结构：容器 / 展示分离，是为了让红线能被断言</h3>
 * <p>{@link FileRetryPanel} 负责取数与提交；{@link FileRetryView} 是纯展示（props 进、JSX 出）。
 * 分开不是为了好看——「空产物不渲染按钮」「提交中禁用按钮」「三种没结果分开显示」这三条
 * 都<b>无法靠肉眼在页面上验</b>（要造 PARTIAL、要造 extraDiscarded、要让列表恰好为空）。
 * 展示层拆出来后，`scripts/file-retry-contract.test.mjs` 可以用 `renderToStaticMarkup`
 * 直接断言真实 DOM，而不是只比文案字符串。</p>
 *
 * <h3>这一屏上所有"解释性"的话都来自服务端</h3>
 * <p>409 有五类（已推送 / 无产物 / 取不到上一版 / 额度用尽 / 同需求正在生成），每类的
 * `message` 里都写清了<b>两条出路</b>。前端<b>原样显示</b>它，绝不总结成「操作失败」，
 * 也不自己写「已推送的文件不能改」这类解释——那等于把服务端的出路又猜一遍，
 * 而后端的白名单/额度是配置项，会变。</p>
 */

/** 「提交结果」三种档位 → AntD Alert 的类型。 */
function alertTypeOf(tone: FileRetryTone): 'success' | 'warning' | 'error' {
  if (tone === 'ok') {
    return 'success';
  }
  return tone === 'partial' ? 'warning' : 'error';
}

/** 从 axios 错误里取服务端原话（取不到才回落到 axios 自己的 message）。 */
function serverMessage(error: any): string {
  const msg = error?.response?.data?.message;
  if (typeof msg === 'string' && msg.trim().length > 0) {
    return msg.trim();
  }
  const fallback = typeof error?.message === 'string' ? error.message.trim() : '';
  return fallback || '请求没有成功，也没有拿到可显示的原因。';
}

/** 展示层入参。全部回调都可选，缺省即「点了没反应」——SSR 断言只需要传数据。 */
export interface FileRetryViewProps {
  /** 已读到的产物清单（空数组 = 该任务零产物，是正常形态）。 */
  files: CodeGenFileVO[];
  /** 当前勾选的路径。 */
  selected: string[];
  /** 请求进行中。<b>必须用它 disabled 提交按钮</b>——本接口不幂等。 */
  submitting: boolean;
  /** 上一次的结果（null = 还没提交过）。 */
  result?: FileRetryVO | null;
  /** 服务端原话（409/403/超时），空串 = 不显示。 */
  errorText?: string;
  onToggle?: (path: string) => void;
  onSubmit?: () => void;
  onContinueMissing?: (missing: string[]) => void;
  onAddExtra?: (extra: string[]) => void;
}

/**
 * 展示层：**只**决定这一块画什么，不发任何请求。
 *
 * <p>红线一：{@link canShowRetryPanel} 为 false 时<b>整块不渲染</b>，只留一句
 * 「该任务没有落库的产物」。不是「渲染一个禁用按钮」——禁用按钮会被读成权限不足。</p>
 */
export function FileRetryView(props: FileRetryViewProps): React.ReactElement {
  const { files, selected, submitting, result, errorText } = props;

  // 红线一：空清单/未加载 → 不是「不可用」，是「没有东西可重做」。
  if (!canShowRetryPanel(files)) {
    return (
      <div data-testid="file-retry-empty" style={{ fontSize: 12, color: '#8a9bb0', margin: '8px 0' }}>
        该任务没有落库的产物
      </div>
    );
  }

  const summary = summarizeResult(result);
  const missing = Array.isArray(result?.missing) ? result!.missing : [];
  const extra = Array.isArray(result?.extraDiscarded) ? result!.extraDiscarded : [];
  const selectableCount = files.filter((f) => isSelectableFile(f)).length;

  return (
    <Card
      size="small"
      style={{ marginBottom: 12 }}
      data-testid="file-retry-panel"
      title={
        <Space size={8} wrap>
          <span>按文件重做</span>
          <span style={{ fontSize: 12, color: '#8a9bb0', fontWeight: 400 }}>
            只重写勾选的文件，其余文件逐字节不动
          </span>
        </Space>
      }
    >
      <div style={{ maxHeight: 260, overflowY: 'auto', marginBottom: 10 }}>
        {files.map((f) => {
          const selectable = isSelectableFile(f);
          const checked = selected.includes(f.path);
          return (
            <div
              key={f.path}
              data-testid="file-retry-row"
              style={{ display: 'flex', alignItems: 'center', gap: 8, padding: '2px 0' }}
            >
              <Checkbox
                checked={checked}
                // 提交中禁勾：勾选集合一变，人就会以为「上一次提交的是新集合」。
                // 而这一次的请求体是点击那一刻的快照，改勾选只影响下一次。
                disabled={!selectable || submitting}
                onChange={() => props.onToggle?.(f.path)}
              >
                <code style={{ fontSize: 12 }}>{f.path}</code>
              </Checkbox>
              <Tag style={{ fontSize: 11 }}>{f.changeHint}</Tag>
              <span style={{ fontSize: 11.5, color: '#8a9bb0' }}>{formatFileSize(f.size)}</span>
              {!selectable && (
                <span style={{ fontSize: 11.5, color: '#8a9bb0' }}>
                  平台不保存该文件的正文，不能按文件重做
                </span>
              )}
            </div>
          );
        })}
      </div>

      <Space size={10} wrap>
        <Button
          type="primary"
          size="small"
          data-testid="file-retry-submit"
          // 红线二：这个接口不是幂等的——连点两次 = 花两次 token、改两遍
          // （第二次是在第一次结果上再改）。disabled 必须有，且点击路径自己也要挡。
          disabled={submitting || selected.length === 0}
          loading={submitting}
          onClick={() => props.onSubmit?.()}
        >
          重做这些文件
        </Button>
        <span style={{ fontSize: 12, color: '#8a9bb0' }}>
          已勾选 {selected.length} 个 / 共 {files.length} 个
          {selectableCount < files.length ? `（${files.length - selectableCount} 个不可选）` : ''}
        </span>
      </Space>

      {/* 服务端原话：409 里写着两条出路，原样显示，不做二次总结。 */}
      {errorText ? (
        <div data-testid="file-retry-error" style={{ marginTop: 10 }}>
          <Alert type="error" showIcon message={errorText} />
        </div>
      ) : null}

      {result ? (
        <div data-testid="file-retry-result" style={{ marginTop: 10 }}>
          <Alert
            type={alertTypeOf(summary.tone)}
            showIcon
            message={summary.lines[0]}
            description={
              summary.lines.length > 1 ? (
                <div style={{ fontSize: 12, lineHeight: 1.9, wordBreak: 'break-all' }}>
                  {summary.lines.slice(1).map((line, i) => (
                    <div key={`${i}-${line}`}>{line}</div>
                  ))}
                </div>
              ) : null
            }
          />
          {/* 三种「没结果」各对应一个不同动作，按钮分开给，不合成一句话：
              missing → 再点一次；extraDiscarded → 把那几个也勾上；unchanged → 不用管（无按钮）。 */}
          {(missing.length > 0 || extra.length > 0) && (
            <Space size={10} wrap style={{ marginTop: 8 }}>
              {missing.length > 0 && (
                <Button
                  size="small"
                  data-testid="file-retry-missing-continue"
                  disabled={submitting}
                  onClick={() => props.onContinueMissing?.(missing)}
                >
                  继续重做这几个
                </Button>
              )}
              {extra.length > 0 && (
                <Button
                  size="small"
                  data-testid="file-retry-extra-add"
                  disabled={submitting}
                  onClick={() => props.onAddExtra?.(extra)}
                >
                  加入本次勾选
                </Button>
              )}
            </Space>
          )}
        </div>
      ) : null}
    </Card>
  );
}

/**
 * 容器：取产物清单、维护勾选、提交、刷新。
 *
 * @param props.task 目标代码生成任务（只用到 `id`）
 * @param props.onDone 重做成功后的回调（父级刷新任务行/需求，让状态与产物标记同步）
 */
export default function FileRetryPanel({ task, onDone }: { task: any; onDone?: () => void }) {
  // 与后端 @PreAuthorize("hasAuthority('codegen:run')") 逐字对齐：
  // 两个端点（清单 + 重做）都要这个权限点。没权限就<b>整块不渲染</b>，
  // 而不是画一个点了 403 的按钮——后者会让人以为是自己操作错了。
  const canRun = usePermission('codegen:run');
  const taskId = Number(task?.id);

  /** null = 还没读到（加载中或读失败）；数组 = 读到了（含空数组这个正常形态）。 */
  const [files, setFiles] = useState<CodeGenFileVO[] | null>(null);
  const [loadingFiles, setLoadingFiles] = useState(false);
  const [loadError, setLoadError] = useState('');
  const [selected, setSelected] = useState<string[]>([]);
  const [submitting, setSubmitting] = useState(false);
  const [result, setResult] = useState<FileRetryVO | null>(null);
  const [submitError, setSubmitError] = useState('');
  /**
   * 同一 tick 内的重复点击保护。
   *
   * <p>`disabled` 依赖一次 re-render 才生效，而 `setSubmitting(true)` 是异步的——
   * 两次点击如果落在同一批事件里，守卫读到的 `submitting` 都还是 `false`，
   * 于是<b>两次请求都发出去</b>。本接口不幂等（连点两次 = 花两次 token、改两遍），
   * 所以在这条路径上用一个同步的 ref 挡，不依赖渲染。</p>
   */
  const inflightRef = useRef(false);

  /**
   * 读清单，返回读到的数组（读失败返回空数组，且已置 loadError）。
   *
   * <p>返回数组是为了让调用方在 `await` 之后能立刻用新清单过滤勾选——用 state 读会拿到
   * 上一次渲染的旧值（闭包），那正是「勾选了刚被覆盖的 sha256」的形状。</p>
   */
  const loadFiles = useCallback(async (): Promise<CodeGenFileVO[]> => {
    if (!Number.isFinite(taskId)) {
      setFiles(null);
      setLoadError('');
      return [];
    }
    setLoadingFiles(true);
    try {
      const resp: any = await codeGenApi.listFiles(taskId);
      const raw = resp?.data?.data;
      if (!Array.isArray(raw)) {
        // 200 但不是数组（反代改写页 / 老后端）——不能当「零产物」，那会把一次真实故障
        // 显示成「这个任务没产物」，用户于是去找别的原因。
        setFiles(null);
        setLoadError('服务端返回的产物清单格式无法识别，请重试或联系管理员。');
        return [];
      }
      const list = raw as CodeGenFileVO[];
      setFiles(list);
      setLoadError('');
      return list;
    } catch (e: any) {
      setFiles(null);
      setLoadError(isTimeoutError(e) ? TIMEOUT_MESSAGE : serverMessage(e));
      return [];
    } finally {
      setLoadingFiles(false);
    }
  }, [taskId]);

  useEffect(() => {
    // 换任务时把上一次的结果清掉：留着会让「A 任务的结果」显示在 B 任务上。
    setFiles(null);
    setSelected([]);
    setResult(null);
    setSubmitError('');
    setLoadError('');
    loadFiles();
  }, [taskId, loadFiles]);

  const toggle = (path: string) => {
    setSelected((prev) => (prev.includes(path) ? prev.filter((p) => p !== path) : [...prev, path]));
  };

  /**
   * 用给定路径发起一次重做。
   *
   * <p><b>显式入参而不是读 state</b>：「继续重做这几个」要在<b>同一次点击</b>里把
   * `missing` 送出去，而 state 更新是异步的（`setSelected` 之后立刻读仍是旧值）。
   * 传参数就没有这个时间差，也顺带让「点击路径自己挡一次」变得直白。</p>
   */
  const submitPaths = async (paths: string[]) => {
    const wanted = pickExistingSelection(files, paths);
    if (inflightRef.current || submitting || wanted.length === 0 || !Number.isFinite(taskId)) {
      return;
    }
    inflightRef.current = true;
    setSubmitting(true);
    setSubmitError('');
    try {
      const resp: any = await codeGenApi.retryFiles(taskId, {
        paths: wanted,
        // 乐观校验：只装勾选的路径。清单是上一次读的快照，期间若有人重做过一轮，
        // 后端会按这个映射逐字比 sha256 并返回点名的 409，而不是把别人的改动盖掉。
        expectedSha256: buildExpectedSha256(files, wanted),
      });
      const vo: FileRetryVO | null = resp?.data?.data ?? null;
      setResult(vo);
    } catch (e: any) {
      // 409/403 的 message 里写着出路，原样留给界面常驻显示（这也是 api 层设 silent 的原因）。
      setSubmitError(isTimeoutError(e) ? TIMEOUT_MESSAGE : serverMessage(e));
      setResult(null);
    } finally {
      // 无论成败都重读清单：成功时 sha256 变了（不刷新下一次校验必 409），
      // 失败时也可能已经变了（别人的重做、或超时但其实写成功了）。
      const fresh = await loadFiles();
      setSelected(pickExistingSelection(fresh, wanted));
      setSubmitting(false);
      inflightRef.current = false;
    }
    onDone?.();
  };

  const onSubmit = () => {
    // 快照一次：避免提交过程中勾选变化影响这次请求的语义。
    submitPaths([...selected]);
  };

  const onContinueMissing = (records: string[]) => {
    // 「继续重做这几个」是<b>动作</b>而不是预填：按钮文案就是「重做」，用户意图明确，
    // 直接以这些路径发起一次。反过来「加入本次勾选」只预填不发请求（AC2）。
    submitPaths(records);
  };

  const onAddExtra = (records: string[]) => {
    // 只预填勾选，<b>不发请求</b>：越界的文件本来就没被勾，直接拿去重做等于替用户扩大范围。
    setSelected((prev) => mergeIntoSelection(prev, records));
  };

  if (!canRun) {
    return null;
  }

  if (loadingFiles && files === null) {
    return (
      <div data-testid="file-retry-loading" style={{ fontSize: 12, color: '#8a9bb0', margin: '8px 0' }}>
        正在读取该任务的产物清单…
      </div>
    );
  }

  if (loadError && files === null) {
    return (
      <Alert
        type="warning"
        showIcon
        style={{ marginBottom: 12 }}
        message={loadError}
        action={
          <Button size="small" onClick={() => loadFiles()}>
            重新读取产物清单
          </Button>
        }
      />
    );
  }

  if (files === null) {
    return null;
  }

  return (
    <FileRetryView
      files={files}
      selected={selected}
      submitting={submitting}
      result={result}
      errorText={submitError}
      onToggle={toggle}
      onSubmit={onSubmit}
      onContinueMissing={onContinueMissing}
      onAddExtra={onAddExtra}
    />
  );
}
