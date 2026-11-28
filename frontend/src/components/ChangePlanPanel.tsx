import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Checkbox, Space, Tag } from 'antd';
import { codeGenApi } from '../api/codeGen';
import type { ChangePlanVO } from '../api/codeGen';
import { TIMEOUT_MESSAGE, isTimeoutError } from '../api/client';
import { usePermission } from '../stores/auth';
import {
  canConfirm,
  canShowPlan,
  formatIntent,
  isPending,
  keptPaths,
  summarizePlan,
} from '../utils/changePlan';

/**
 * 改动计划（P0-1）——出计划、勾选、确认、放弃。
 *
 * <h3>它为什么必须存在</h3>
 * <p>后端 T01–T07 全部做完时，页面上<b>没有任何入口</b>：任务停在「待确认改动计划」，
 * 人却只能看着状态发呆。这正是本项目反复出现的那类「算得出来但没接上线」——
 * 接口全绿、界面无从进入，等于没做。</p>
 *
 * <h3>为什么容器 / 展示分离</h3>
 * <p>与 `FileRetryPanel` 同一条理由：三条红线（没有计划不渲染、一个都不保留不能确认、
 * 意图为 null 显示"未说明"）都<b>无法靠肉眼在页面上验</b>。拆出 {@link ChangePlanView}
 * 后，`scripts/change-plan-contract.test.mjs` 能直接断言真实 DOM。</p>
 *
 * <h3>这一屏上所有"为什么不能"的话都来自服务端</h3>
 * <p>确认的 409 里写着两条出路（绑定 Git 凭据 / 导出补丁包本地提交）。前端<b>原样显示</b>，
 * 不总结成「操作失败」，也不自己写一套解释——凭据与流程是后端与配置决定的，会变。</p>
 */

function serverMessage(error: any): string {
  const msg = error?.response?.data?.message;
  if (typeof msg === 'string' && msg.trim().length > 0) {
    return msg.trim();
  }
  const fallback = typeof error?.message === 'string' ? error.message.trim() : '';
  return fallback || '请求没有成功，也没有拿到可显示的原因。';
}

export interface ChangePlanViewProps {
  plan: ChangePlanVO;
  /** 当前勾选（`kept`）的路径。 */
  selected: string[];
  submitting: boolean;
  /** 服务端原话（409/403/超时），空串 = 不显示。 */
  errorText?: string;
  onToggle?: (path: string) => void;
  onConfirm?: () => void;
  onAbandon?: () => void;
}

/** 展示层：只决定画什么，不发请求。 */
export function ChangePlanView(props: ChangePlanViewProps): React.ReactElement | null {
  const { plan, selected, submitting, errorText } = props;
  // 红线一：没有计划（null / 结构不对）→ 整块不渲染。画空面板会被读成"让我确认一个空白计划"。
  if (!canShowPlan(plan)) {
    return null;
  }
  const summary = summarizePlan(plan);
  const pending = isPending(plan);
  // 【必须用 selected 数，不能用 plan.items 数】
  // 勾选框改的是界面的 selected；`plan.items[].kept` 只有确认时才落库。
  // 从 items 数会得到一个"永远等于初始值"的数字——真机上就出现过
  // "取消了 2 个、底部仍写已保留 21 个"。
  const kept = selected.length;
  const total = plan.items.length;

  return (
    <Card
      size="small"
      style={{ marginBottom: 12 }}
      data-testid="change-plan-panel"
      title={
        <Space size={8} wrap>
          <span>改动计划</span>
          <span style={{ fontSize: 12, color: '#8a9bb0', fontWeight: 400 }}>
            确认之后才调用模型；这一步还没有生成任何文件
          </span>
          <Tag style={{ fontSize: 11 }} color={pending ? 'orange' : 'default'}>
            {pending ? '待确认' : plan.status === 'ABANDONED' ? '已放弃' : '已确认'}
          </Tag>
        </Space>
      }
    >
      <Alert
        type={summary.tone === 'pending' ? 'info' : summary.tone === 'confirmed' ? 'success' : 'warning'}
        showIcon
        style={{ marginBottom: 10 }}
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

      <div style={{ maxHeight: 260, overflowY: 'auto', marginBottom: 10 }}>
        {plan.items.map((item) => {
          const checked = selected.includes(item.path);
          return (
            <div
              key={item.path}
              data-testid="change-plan-row"
              style={{ display: 'flex', alignItems: 'center', gap: 8, padding: '2px 0' }}
            >
              <Checkbox
                checked={checked}
                // 提交中禁勾：勾选集合一变，人就会以为"刚才提交的是新集合"，
                // 而这次请求体是点击那一刻的快照。
                disabled={!pending || submitting}
                onChange={() => props.onToggle?.(item.path)}
              >
                <code style={{ fontSize: 12 }}>{item.path}</code>
              </Checkbox>
              <Tag style={{ fontSize: 11 }}>{item.changeType || 'update'}</Tag>
              <span style={{ fontSize: 12 }}>{formatIntent(item.intent)}</span>
            </div>
          );
        })}
      </div>

      {pending ? (
        <Space size={10} wrap>
          <Button
            type="primary"
            size="small"
            data-testid="change-plan-confirm"
            // 红线二：一个都不保留 = 放弃，不是"确认"。禁用 + 旁边一句话指路。
            disabled={!canConfirm(plan, selected, submitting)}
            loading={submitting}
            onClick={() => props.onConfirm?.()}
          >
            确认并开始生成
          </Button>
          <Button size="small" danger data-testid="change-plan-abandon" disabled={submitting}
            onClick={() => props.onAbandon?.()}>
            放弃这次计划
          </Button>
          <span style={{ fontSize: 12, color: '#8a9bb0' }}>
            已保留 {kept} 个 / 共 {total} 个
            {kept === 0 ? '（一个都不保留时不能确认，请用「放弃这次计划」）' : ''}
          </span>
        </Space>
      ) : (
        <span style={{ fontSize: 12, color: '#8a9bb0' }}>
          保留 {kept} 个 / 共 {total} 个
          {plan.confirmedBy ? ` · 由 ${plan.confirmedBy} 确认` : ''}
        </span>
      )}

      {/* 服务端原话：409 里写着两条出路，原样显示，不做二次总结。 */}
      {errorText ? (
        <div data-testid="change-plan-error" style={{ marginTop: 10 }}>
          <Alert type="error" showIcon message={errorText} />
        </div>
      ) : null}
    </Card>
  );
}

/**
 * 容器：取计划、维护勾选、确认、放弃。
 *
 * @param props.task   目标代码生成任务（只用到 `id`）
 * @param props.onDone 确认/放弃后的回调（父级刷新任务行与需求）
 */
export default function ChangePlanPanel({ task, onDone }: { task: any; onDone?: () => void }) {
  // 与后端 @PreAuthorize("hasAuthority('codegen:run')") 逐字对齐：没权限就整块不渲染，
  // 而不是画一个点了 403 的按钮——后者会让人以为是自己操作错了。
  const canRun = usePermission('codegen:run');
  const taskId = Number(task?.id);

  /** null = 该任务没有计划（正常形态）；undefined = 还没读到。 */
  const [plan, setPlan] = useState<ChangePlanVO | null | undefined>(undefined);
  const [selected, setSelected] = useState<string[]>([]);
  const [submitting, setSubmitting] = useState(false);
  const [errorText, setErrorText] = useState('');
  /**
   * 同一 tick 内重复点击的同步守卫。
   *
   * <p>`disabled` 要等一次 re-render 才生效，而 `setSubmitting(true)` 是异步的；
   * 两次点击落在同一批事件里时，两次都读到 `submitting=false`。
   * 确认接口虽然服务端幂等（条件 UPDATE），但"以为点成了两次"本身就是缺陷，
   * 不该靠后端兜底来避免。</p>
   */
  const inflightRef = useRef(false);

  const load = useCallback(async (): Promise<ChangePlanVO | null> => {
    if (!Number.isFinite(taskId)) {
      setPlan(null);
      return null;
    }
    try {
      const resp: any = await codeGenApi.changePlanOfTask(taskId);
      const vo: ChangePlanVO | null = resp?.data?.data ?? null;
      setPlan(vo);
      setSelected(canShowPlan(vo) ? keptPaths(vo!.items) : []);
      setErrorText('');
      return vo;
    } catch (e: any) {
      // 读失败与"没有计划"必须分开：前者要让用户重试，后者什么都不该显示。
      setPlan(undefined);
      setErrorText(isTimeoutError(e) ? TIMEOUT_MESSAGE : serverMessage(e));
      return null;
    }
  }, [taskId]);

  useEffect(() => {
    setPlan(undefined);
    setSelected([]);
    setErrorText('');
    load();
  }, [taskId, load]);

  const toggle = (path: string) => {
    setSelected((prev) => (prev.includes(path) ? prev.filter((p) => p !== path) : [...prev, path]));
  };

  const runAction = async (action: () => Promise<any>) => {
    if (inflightRef.current || submitting) {
      return;
    }
    inflightRef.current = true;
    setSubmitting(true);
    setErrorText('');
    // 【必须把失败文案留在 load 之后写回】
    // 真机上抓到的 bug：catch 里 setErrorText(服务端原文)，紧接着 finally 里 load() 成功
    // 会 setErrorText('') 把它抹掉——用户点了确认、什么都没发生、也看不到原因。
    // 而后端 409 里写着两条出路（绑定凭据 / 导出补丁包），那正是他需要的下一步。
    // 所以先存进局部变量，等 load 完再放回去。
    let failure = '';
    try {
      await action();
    } catch (e: any) {
      failure = isTimeoutError(e) ? TIMEOUT_MESSAGE : serverMessage(e);
    }
    // 无论成败都重读：成功时状态已跃迁；失败时也可能已经被别人确认过。
    await load();
    if (failure) {
      setErrorText(failure);
    }
    setSubmitting(false);
    inflightRef.current = false;
    onDone?.();
  };

  const onConfirm = () => {
    if (!plan) {
      return;
    }
    const paths = [...selected];
    runAction(() => codeGenApi.confirmChangePlan(plan.id, paths));
  };

  const onAbandon = () => {
    if (!plan) {
      return;
    }
    runAction(() => codeGenApi.abandonChangePlan(plan.id));
  };

  if (!canRun) {
    return null;
  }
  // 读失败：给一个明确的重试入口，而不是静默不渲染（静默会让人以为本需求不支持）。
  if (plan === undefined && errorText) {
    return (
      <Alert
        type="warning"
        showIcon
        style={{ marginBottom: 12 }}
        message={errorText}
        action={<Button size="small" onClick={() => load()}>重新读取改动计划</Button>}
      />
    );
  }
  if (!canShowPlan(plan as ChangePlanVO)) {
    return null;
  }

  return (
    <ChangePlanView
      plan={plan as ChangePlanVO}
      selected={selected}
      submitting={submitting}
      errorText={errorText}
      onToggle={toggle}
      onConfirm={onConfirm}
      onAbandon={onAbandon}
    />
  );
}
