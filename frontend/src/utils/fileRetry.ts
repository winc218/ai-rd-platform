import type { CodeGenFileVO, FileRetryVO } from '../api/codeGen';

/**
 * 按文件重做（P0-2）的**展示判定唯一真值来源**。
 *
 * <p>本文件只放纯函数：不碰 React、不碰 axios、不碰 DOM。理由不是洁癖——
 * 「界面上显示什么」这件事有 5 条互相独立的红线，而这些红线全都<b>无法靠肉眼在页面上验</b>
 * （要造出 PARTIAL、要造出 extraDiscarded、要让 files 恰好为空）。抽成纯函数后，
 * `scripts/file-retry-contract.test.mjs` 能用零依赖 Node 脚本逐条钉死。</p>
 *
 * <h3>红线清单（每条都对应一个真实会犯的错）</h3>
 * <ol>
 *   <li><b>空产物不渲染入口</b>：`code_gen_file` 里 0 行是<b>正常形态</b>（纯自动闭环只写
 *       `artifact_result`）。画一个「点了必 409」的按钮，用户会把它读成权限或网络问题。</li>
 *   <li><b>`PARTIAL` 不许说成「完成」</b>：模型漏掉的路径在产物里仍是上一版，
 *       说成完成 → 人以为改完了 → 导出包里少那个文件一路无人提及 → `git apply` 后回查判缺失，
 *       而 commit 已经推上去了。</li>
 *   <li><b>三种「没结果」必须分开</b>：`missing`（再点一次）/ `extraDiscarded`（把那几个也勾上）/
 *       `unchanged`（不用管）对应三个不同动作。合成一句「部分失败」，用户既不知道发生了什么，
 *       也不知道该点哪个。</li>
 *   <li><b>`size` 为 `null` 不是 `0 B`</b>：二进制行与删除项的正文是 null，不是空文件。
 *       显示 `0 B` 会让人以为它能随便重做——它恰好是不能重做的那一类。</li>
 *   <li><b>`expectedSha256` 只装勾选的路径</b>：多塞一个就是替用户承诺了他没勾的文件不会被改，
 *       而后端会拿这个映射逐字比较 sha256，对不上即 409。</li>
 * </ol>
 */

/** 结果块的视觉档位。`ok` 只允许出现在「勾选的路径全部回来了」这一档。 */
export type FileRetryTone = 'ok' | 'partial' | 'failed';

/** 结果块的展示内容。`lines[0]` 是主句，其余是明细（路径逐条一行）。 */
export interface FileRetrySummary {
  tone: FileRetryTone;
  lines: string[];
}

/** 后端 `FileRetryVO.result` 的三态字面量。 */
const RESULT_SUCCESS = 'SUCCESS';
const RESULT_PARTIAL = 'PARTIAL';
const RESULT_FAILED = 'FAILED';

/**
 * 二进制行的 `changeHint`：平台<b>不保存正文</b>，因此不能被选为重做目标。
 *
 * <p>后端在服务层会再挡一次并返回点名路径的 409；前端先把勾选框禁掉，是为了让用户
 * <b>一开始就知道</b>这几个不能选，而不是勾上、点、再被拒。</p>
 */
export const CHANGE_HINT_BINARY_UNSUPPORTED = 'BINARY_UNSUPPORTED';

/** 归一化路径清单：去空白、去空项、去重复，保持原顺序。 */
function normalizePaths(raw?: string[] | null): string[] {
  const out: string[] = [];
  if (!Array.isArray(raw)) {
    return out;
  }
  for (const item of raw) {
    const p = typeof item === 'string' ? item.trim() : '';
    if (p && !out.includes(p)) {
      out.push(p);
    }
  }
  return out;
}

/** 归一化计数：非数字 / 负数 / NaN 一律按 0（不猜）。 */
function toCount(raw: unknown): number {
  const n = Number(raw);
  return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0;
}

/**
 * 把越界 / 未返回清单压成展示行（一条路径一行）。
 *
 * <p>逐条列出而不是「等 N 个」：这两份清单是<b>可执行的动作清单</b>——
 * `extraDiscarded` 要「把那几个也勾上」，`missing` 要「再点一次」。只给数字用户无从下手。</p>
 */
function pushPathLines(lines: string[], paths: string[]): void {
  for (const p of paths) {
    lines.push(`· ${p}`);
  }
}

/**
 * 把 `FileRetryVO` 翻成「该显示什么」。
 *
 * <p><b>三态分开，绝不合并成一句「部分失败」</b>（见文件头红线 2、3）。判定优先级是刻意的：
 * 先判「没约定的结果值」，再判 `FAILED`，再判 `missing` 非空（`PARTIAL`），最后才是 `SUCCESS`。</p>
 *
 * @param vo 后端响应体（`data` 那一层）；null / undefined 表示没拿到结果
 * @returns 档位 + 展示行（`lines[0]` 是主句）
 */
export function summarizeResult(vo?: FileRetryVO | null): FileRetrySummary {
  if (!vo) {
    return {
      tone: 'failed',
      lines: ['没有拿到这次重做的结果，请先刷新产物清单确认产物有没有被改动，再决定是否重做。'],
    };
  }

  const result = typeof vo.result === 'string' ? vo.result.trim().toUpperCase() : '';
  const missing = normalizePaths(vo.missing);
  const extra = normalizePaths(vo.extraDiscarded);
  const updated = toCount(vo.updated);
  const unchanged = toCount(vo.unchanged);

  const known = result === RESULT_SUCCESS || result === RESULT_PARTIAL || result === RESULT_FAILED;
  if (!known) {
    // 不认识的结果值：不放假成功，也不放假失败——如实说「判断不了」，并给一个自证动作。
    return {
      tone: 'failed',
      lines: [
        `平台返回了一个没有约定的结果值（${result || '空'}），这一次算不算成功无法判断。`,
        '请刷新产物清单，逐个文件核对 sha256 与大小，再决定是否重做。',
      ],
    };
  }

  const lines: string[] = [];

  // ---------- 1. FAILED：模型侧什么都没给出 ----------
  // 注意这一档「少给了几个」这个描述本身不成立（后端 resultOf 只在 modelGaveNothing
  // && updated === 0 时给 FAILED），所以说的是「没有任何内容」，不是「少了几条」。
  if (result === RESULT_FAILED) {
    lines.push('模型这次没有返回任何可用内容，本次没有写入任何文件（库里的产物与调用前逐字节相同）。');
    if (unchanged > 0) {
      lines.push(`${unchanged} 个文件内容未变（模型返回了，但内容与原来一样，未写库）。`);
    }
    if (extra.length > 0) {
      lines.push(`模型还改动了 ${extra.length} 个你没勾的文件，已丢弃（未落库）：`);
      pushPathLines(lines, extra);
    }
    return { tone: 'failed', lines };
  }

  // ---------- 2. PARTIAL：勾选的路径没全回来 ----------
  // 「未返回」绝不等于「完成」：已更新的部分照常合并、不回滚，但漏掉的仍是上一版内容。
  // 判据用 missing 是否非空（与后端 `resultOf` 同一口径），不掺 updated。
  if (result === RESULT_PARTIAL || missing.length > 0) {
    if (missing.length > 0) {
      lines.push(
        `有 ${missing.length} 个文件未返回（模型漏掉了这几个），它们在产物里仍是原来的内容；`
        + `已返回的 ${updated} 个已就地合并（不回滚）。`,
      );
      pushPathLines(lines, missing);
    } else {
      // 服务端说 PARTIAL 却没给清单：只能如实说「清单缺失」，不能让用户以为改完了。
      lines.push('服务端把这次标记为 PARTIAL（有文件没回来），但没有给出未返回的路径；请刷新产物清单逐个核对。');
    }
    if (unchanged > 0) {
      lines.push(`${unchanged} 个文件内容未变（模型返回了，但内容与原来一样，未写库）。`);
    }
    if (extra.length > 0) {
      lines.push(`模型还改动了 ${extra.length} 个你没勾的文件，已丢弃（未落库）：`);
      pushPathLines(lines, extra);
    }
    return { tone: 'partial', lines };
  }

  // ---------- 3. SUCCESS：勾选的路径全部回来了 ----------
  // 这里也要分清「改了几个」与「一个都没改」：updated=0 且 unchanged>0 是模型原样回显，
  // 不是失败，但也不能写成「已重写 N 个文件」——库里逐字节没变。
  if (updated > 0) {
    lines.push(`模型重写了 ${updated} 个文件，已就地合并回这一任务的产物（未勾选的文件逐字节未动）。`);
  } else {
    lines.push('勾选的文件模型都返回了，但内容与原来逐字节相同，没有写库（产物保持原样）。');
  }
  if (unchanged > 0) {
    // 「内容未变」不是错误，单独一行说清，避免用户把它读成失败。
    lines.push(`${unchanged} 个文件内容未变（不是错误：模型返回了，但内容与原来一模一样）。`);
  }
  if (extra.length > 0) {
    lines.push(`模型还改动了 ${extra.length} 个你没勾的文件，已丢弃（未落库）：`);
    pushPathLines(lines, extra);
  }
  return { tone: 'ok', lines };
}

/**
 * 要不要渲染整块「按文件重做」界面。
 *
 * <p>三条都要 false：**还没读到**（null，请求未回）、**读失败**、**读到空数组**（该任务零产物）。
 * 空数组是最容易做错的一条——它是 200 + `[]` 的<b>正常形态</b>，不是错误，也不是权限问题；
 * 渲染一个按钮只会制造一次 409（后端会说「该任务没有已落库的产物…」，而用户以为是网络坏了）。</p>
 *
 * @param files 产物清单；null / undefined 表示未读到
 * @returns true = 有产物，可以显示勾选界面
 */
export function canShowRetryPanel(files?: unknown[] | null): boolean {
  return Array.isArray(files) && files.length > 0;
}

/**
 * 把一批路径并进当前勾选（「加入本次勾选」用）。
 *
 * <p>只做<b>预填</b>：调用点不得在这里发请求（AC2）。重复项不重复加，空项丢掉，
 * 顺序是「原有勾选在前、新增在后」，用户能看出加了哪几个。</p>
 *
 * @param current 当前勾选
 * @param add 要并进来的路径（例如 `extraDiscarded`）
 * @returns 新的勾选数组（新对象，不改入参）
 */
export function mergeIntoSelection(
  current?: string[] | null,
  add?: string[] | null,
): string[] {
  const out = normalizePaths(current);
  for (const p of normalizePaths(add)) {
    if (!out.includes(p)) {
      out.push(p);
    }
  }
  return out;
}

/**
 * 构造 `expectedSha256`（乐观校验映射）：**只装勾选的路径**。
 *
 * <p>为什么必须是「只装勾选的」：后端拿这份映射逐字比较库内 sha256，对不上即 409
 * 「产物已被改变」。多塞没勾的文件 = 替用户承诺了他没勾的东西也没被别人改过，
 * 这会让一次本来合法的重做被拒。另外，`sha256` 为空/空白时不进映射（不传 = 不校验
 * 那一条，比传一个空串假装很严谨要好）。</p>
 *
 * @param files 产物清单（可以是 null：未读到则返回空映射 = 不做校验）
 * @param selected 用户勾选的路径
 * @returns `path → sha256` 映射
 */
export function buildExpectedSha256(
  files?: CodeGenFileVO[] | null,
  selected?: string[] | null,
): Record<string, string> {
  const out: Record<string, string> = {};
  if (!Array.isArray(files)) {
    return out;
  }
  const wanted = new Set(normalizePaths(selected));
  for (const f of files) {
    const path = typeof f?.path === 'string' ? f.path.trim() : '';
    const sha = typeof f?.sha256 === 'string' ? f.sha256.trim() : '';
    if (path && sha && wanted.has(path)) {
      out[path] = sha;
    }
  }
  return out;
}

/**
 * 过滤掉已经不存在的路径（重做后清单刷新时用）。
 *
 * <p>一次重做之后库里的行不会消失（未返回的保持原样、更新的就地覆盖），所以正常情况下
 * 一个都不会被滤掉。留着这个函数是为了让「勾选了库里没有的路径」在界面上根本不可能发生——
 * 那种请求必然 409「这些文件在该任务的产物里没有记录」。</p>
 */
export function pickExistingSelection(
  files?: CodeGenFileVO[] | null,
  selected?: string[] | null,
): string[] {
  const wanted = normalizePaths(selected);
  if (!Array.isArray(files)) {
    return [];
  }
  const exists = new Set(
    files.map((f) => (typeof f?.path === 'string' ? f.path.trim() : '')).filter((p) => p.length > 0),
  );
  return wanted.filter((p) => exists.has(p));
}

/**
 * 一行文件是否可以被选为重做目标。
 *
 * <p>只按 `BINARY_UNSUPPORTED` 判（后端契约里唯一「不可选」的取值）。`delete` 行<b>可以</b>选：
 * 它是一条有 `sha256`、有语义（删掉这个文件）的产物，重做它就是让模型重新决定这一行——
 * 把它也禁掉会凭空少一个合法入口。</p>
 */
export function isSelectableFile(file?: CodeGenFileVO | null): boolean {
  const path = typeof file?.path === 'string' ? file.path.trim() : '';
  if (!path) {
    return false;
  }
  return file?.changeHint !== CHANGE_HINT_BINARY_UNSUPPORTED;
}

/**
 * 文件大小的展示文案。
 *
 * <p><b>`null` → `—`，不是 `0 B`</b>（见文件头红线 4）。`0` 才显示 `0 B`。</p>
 *
 * @param size 字节数；null 表示平台不保存正文
 */
export function formatFileSize(size?: number | null): string {
  if (size == null || !Number.isFinite(Number(size)) || Number(size) < 0) {
    return '—';
  }
  const n = Math.floor(Number(size));
  if (n < 1024) {
    return `${n} B`;
  }
  if (n < 1024 * 1024) {
    return `${(n / 1024).toFixed(1)} KB`;
  }
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}
