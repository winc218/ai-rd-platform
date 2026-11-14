/**
 * ⑤ 代码生成任务列表的**顺序语义**（纯函数，被 scripts/codegen-task-order-contract.test.mjs 守着）。
 *
 * <p><b>为什么需要这个文件：</b>后端 `CodeGenTaskRepository.findByRequirementId(Long)` 没有
 * `OrderBy`，`CodeGenController.tasksOfRequirement`（`CodeGenController.java:88-93`）也不排序，
 * 接口按插入顺序（即最老在前）返回。而前端 `CodeGenModePanel` 组件里 `tasks[0]` 同时承担两件事：</p>
 *
 * <ol>
 *   <li>「现在显示哪条任务」——状态流转条、冲突报告卡片、模式判定都读它；</li>
 *   <li>「凭什么证据说话」——它的 `skillRunId` 决定 ⑤ 产出归属是真实 / 演示 / 未确认。</li>
 * </ol>
 *
 * <p>第 2 件事是 2026-11-15 才加的。加上之后，原来那个「第一条就是当前那条」的隐含约定
 * 变成会撒谎的假设。需求 `371104115318784` 的真实现场：</p>
 *
 * <pre>
 * 371104781815808  MODE_SELECTED  skillRunId=null            ← 最老，从没跑过
 * 371106972139520  FAILED         skillRunId=371109626163200
 * 371110417448960  FAILED         skillRunId=371112957218816  ← 最新，留痕 aiMode=REAL
 * </pre>
 *
 * <p>页面拿第一条去查留痕，只会得到「未确认」或演示态，而真跑过真实模型的任务就在下面两行。
 * <b>方向反了也是谎报</b>——和把真代码标成「占位模板」是同一类错误。</p>
 *
 * <p><b>这里定的规则只有一条：最新的在前。</b>于是「徽标说的任务」和「表格第一行」
 * 永远是同一个任务，且它带的是本任务自己的留痕，`basis === 'TASK'` 那句「本任务」
 * 才名副其实。</p>
 *
 * <p><b>为什么放在前端而不是改后端：</b>后端只补一个 `OrderBy` 也能解决，但那是后端仓库的
 * 改动（且 8080 上跑的是旧 jar，改完还要重建部署才有数据）。前端排序对<b>旧 jar 立即生效</b>，
 * 也能顺带修掉「同一需求多条任务、页面永远只看最老那条」这个既有毛病。两者不冲突；
 * 后端将来补了 `OrderBy`，这里的排序是幂等的，不会把事情弄坏。</p>
 *
 * <p><b>排序只影响「显示哪条」与「拿哪条任务取证」，不动任何一条任务的状态。</b>
 * 尤其不会在 `skillRunId == null` 时去翻同需求其它任务的留痕来凑数——
 * 那会让「本任务」这三个字变成假的。</p>
 */

/** 任务列表里本模块用到的字段（对齐后端 `dto/codegen/CodeGenTaskVO`）。 */
export interface CodegenTaskLike {
  id?: number | string | null;
  skillRunId?: number | string | null;
  [key: string]: any;
}

/**
 * 取出可用于排序的数值 id。
 *
 * @returns 数值 id；缺失 / 空串 / 非数字 → `null`（排到最后，不丢任务）。
 */
function numericId(task: CodegenTaskLike | null | undefined): number | null {
  if (!task) return null;
  const raw = task.id;
  if (raw === null || raw === undefined || raw === '') return null;
  // 后端 id 是雪花号（19 位），仍在 Number 的安全整数范围内；字符串 id 也按数值比较，
  // 否则 '9' > '31'（字典序）这种排序会把最新任务排到最后。
  const n = typeof raw === 'number' ? raw : Number(raw);
  return Number.isFinite(n) ? n : null;
}

/**
 * 任务列表排序：**最新的在前**（`id` 降序）。
 *
 * <ul>
 *   <li>null / undefined / 非数组 → 空数组（页面不因为一条脏数据白屏）；</li>
 *   <li>返回新数组，<b>不原地改</b>调用方的数据；</li>
 *   <li>缺 `id` 的排最后，但一条都不丢；</li>
 *   <li>字符串 id 按数值比较；</li>
 *   <li>id 相同时保留原相对顺序（`Array.prototype.sort` 在现代引擎里是稳定的）。</li>
 * </ul>
 *
 * @param tasks 接口 `GET /requirements/{id}/code-gen/tasks` 的 `data`（顺序不可信）
 * @returns 最新的在最前的新数组
 */
export function sortTasksNewestFirst<T extends CodegenTaskLike>(
  tasks?: readonly T[] | null,
): T[] {
  if (!Array.isArray(tasks)) return [];
  return [...tasks].sort((a, b) => {
    const ia = numericId(a);
    const ib = numericId(b);
    if (ia === null && ib === null) return 0; // 都缺 id → 保持原相对顺序
    if (ia === null) return 1; // 缺 id 的沉底，别顶到第一行去当「当前任务」
    if (ib === null) return -1;
    return ib - ia; // 降序：最新的在前
  });
}

/**
 * 把排序套到一个 `ApiResponse` 形状的回包上（接口层接线，见 `api/codeGen.ts`）。
 *
 * <p>排序必须落在接口层，让三个消费点（`CodeGenModePanel` / `CodeGenStagePanel` /
 * `DeliverySetting`）看到同一个语义，而不是各页面自己记得排一遍。</p>
 *
 * @param body 形如 `{ code, message, data }` 的回包
 * @returns 新回包（`data` 已排序）；`body` 为 null/undefined 时原样返回
 */
export function applyTaskOrder<T extends CodegenTaskLike, B extends { data?: readonly T[] | null }>(
  body?: B | null,
): B | null | undefined {
  if (body === null || body === undefined) return body;
  return { ...body, data: sortTasksNewestFirst(body.data) };
}
