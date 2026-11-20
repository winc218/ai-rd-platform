/**
 * ⑤ 代码生成「提交结果」文案契约断言（无测试框架，用 esbuild 转译后直接跑）。
 *
 * 跑法：node frontend/scripts/codegen-status-copy-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份断言：这段界面的红线只有一条 ——
 * **`commitSha` 为空时，页面上不得出现任何表示成功的视觉元素。**
 *
 * 这条红线的反面是真实存在过的缺陷：`PlatformGenCoordinator` 在 GitLab 拒绝提交时
 * 拿到 sha=null，照样 `setStatus(PUSHED)`，页面显示绿色的「已推送分支」，
 * 而仓库里什么都没有。用户点开仓库看到两个空文件，才意识到被骗了。
 *
 * 另一个同源问题：`COMMIT_UNCONFIRMED`（提交待核对）的真实语义是**「不知道」**。
 * 它既不是失败（代码可能真的进仓了），也不是成功（没有任何证据）。
 * 文案必须说「不知道」，不能用「部分成功」「基本完成」这类含糊词蒙混过去。
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const OUT = join(FRONTEND, 'src', 'utils', 'codegenStatusCopy.ts');

let failures = 0;
let total = 0;
function check(name, actual, expected) {
  total += 1;
  const a = JSON.stringify(actual);
  const e = JSON.stringify(expected);
  if (a === e) {
    console.log(`OK   ${name}  = ${a}`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  期望 ${e}，实际 ${a}`);
  }
}
function checkTrue(name, cond, detail) {
  total += 1;
  if (cond) console.log(`OK   ${name}`);
  else {
    failures += 1;
    console.log(`FAIL ${name}  ${detail || ''}`);
  }
}
function checkContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && haystack.includes(needle)) {
    console.log(`OK   ${name}  含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  期望含「${needle}」，实际 ${JSON.stringify(haystack)}`);
  }
}
function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不应含「${needle}」，实际 ${JSON.stringify(haystack)}`);
  }
}

const dir = join(HERE, '.tmp-codegen-status-copy');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
const outfile = join(dir, 'codegenStatusCopy.mjs');
try {
  await build({ entryPoints: [OUT], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
} catch (e) {
  console.error('esbuild 转译失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(outfile).href);

// 三态判定模块（components/CodegenCommitStatusCard.tsx 的消费侧）
const triFile = join(dir, 'codegenRetryability.mjs');
try {
  await build({
    entryPoints: [join(FRONTEND, 'src', 'utils', 'codegenRetryability.ts')],
    outfile: triFile, bundle: true, format: 'esm', logLevel: 'silent',
  });
} catch (e) {
  console.error('esbuild 转译 retryability 失败：', e.message);
  process.exit(1);
}
const tri = await import(pathToFileURL(triFile).href);

// ============================================================
// 断言 1：COMMIT_UNCONFIRMED + sha=null
//   文案含「不代表失败，也不代表成功」，颜色非绿，无对勾
// ============================================================
const unconfirmed = m.codegenStatusCopy({
  status: 'COMMIT_UNCONFIRMED',
  commitSha: null,
  branchName: 'feature/REQ-PLAN2026001-003',
});
checkContains('1. 文案说「不代表失败，也不代表成功」', unconfirmed.title, '不代表失败，也不代表成功');
checkTrue('1. tone 不是 success', unconfirmed.tone !== 'success', `实际 ${unconfirmed.tone}`);
checkTrue('1. 不给成功视觉', unconfirmed.showSuccessVisual === false, `实际 ${unconfirmed.showSuccessVisual}`);
checkTrue('1. 要带「核对提交」按钮', unconfirmed.canVerifyCommit === true, `实际 ${unconfirmed.canVerifyCommit}`);
checkNotContains('1. 徽标不得写「已推送」', unconfirmed.badge, '已推送');
checkContains('1. 文案带分支名，用户知道去哪里看', unconfirmed.title, 'feature/REQ-PLAN2026001-003');
// 含糊词禁令：方向 A 的真实语义是「不知道」
checkNotContains('1. 不许用「部分成功」', unconfirmed.title + unconfirmed.detail, '部分成功');
checkNotContains('1. 不许用「基本完成」', unconfirmed.title + unconfirmed.detail, '基本完成');

// ============================================================
// 断言 2：GENERATED + errorMessage
//   文案含「仓库内容未改变」，含重试入口
// ============================================================
const retryable = m.codegenStatusCopy({
  status: 'GENERATED',
  commitSha: null,
  errorMessage: 'connect timed out after 30000ms',
  // 夹具必须显式给三态：不给状态 = 后端没查 = 不给重试入口（见 R5）。
  // 这条断言问的是「可重试的那一档有没有入口」，所以这里给 'RETRYABLE'，
  // 不能靠「字段缺失」凑出 true —— 那正是被修掉的那个 bug。
  retryableState: 'RETRYABLE',
});
checkContains('2. 文案说「仓库内容未改变」', retryable.title, '仓库内容未改变');
checkTrue('2. 含重试入口', retryable.canRetry === true, `实际 ${retryable.canRetry}`);
checkTrue('2. 不给成功视觉', retryable.showSuccessVisual === false);
checkContains('2. 带原始错误摘要，不是笼统的「失败了」', retryable.title, 'connect timed out after 30000ms');
checkNotContains('2. 不得写「已推送」', retryable.title + retryable.badge, '已推送');

// 分支已建但空：同一档位的另一种说明
const branchEmpty = m.codegenStatusCopy({
  status: 'GENERATED',
  commitSha: null,
  branchName: 'feature/REQ-PLAN2026001-004',
  branchExistsEmpty: true,
});
checkContains('2b. 空分支时说明「已创建但里面没有提交内容」', branchEmpty.title, '但里面没有提交内容');
checkContains('2b. 提醒重试会复用该分支', branchEmpty.title, '复用该分支');

// ============================================================
// 断言 3：FAILED + 路径阻断
//   文案含「已停止提交，仓库未做任何改动」+ 留痕 id
// ============================================================
const pathBlocked = m.codegenStatusCopy({
  status: 'FAILED',
  commitSha: null,
  gateBlocked: true,
  pathMissingCount: 2,
  totalFileCount: 7,
  skillRunId: 998877,
});
checkContains('3. 文案说「已停止提交，仓库未做任何改动」', pathBlocked.title, '已停止提交，仓库未做任何改动');
checkContains('3. 带留痕 id（用户能自己去核）', pathBlocked.detail, '998877');
checkContains('3. 说明不需要重新生成', pathBlocked.detail, '不需要重新生成');
checkTrue('3. 不给成功视觉', pathBlocked.showSuccessVisual === false);
checkContains('3. 说清几个文件有问题', pathBlocked.title, '2');
checkContains('3. 说清总共几个文件', pathBlocked.title, '7');

// 不可重试失败（401/403 之类）
const terminal = m.codegenStatusCopy({
  status: 'FAILED',
  commitSha: null,
  errorMessage: '401 Unauthorized',
  retryableState: 'TERMINAL',
});
checkContains('3b. 不可重试也要说清原因', terminal.title, '401 Unauthorized');
checkTrue('3b. 不可重试不给重试入口', terminal.canRetry === false, `实际 ${terminal.canRetry}`);
checkNotContains('3b. 不可重试不得诱导「请重试」', terminal.title, '可重试');

// ------------------------------------------------------------
// 3c. 真实后端的 errorMessage 自带句号
//   后端 File `V26__codegen_task_failure_reason.sql` 上线后，errorMessage 是原样透传的
//   业务异常文案，例如「牵头人未绑定 Git 个人凭据，……，故阻断。」——**它自己带「。」**。
//   模板再补一个句号，页面上就会出现「。。」。这不是排版洁癖：
//   用户看到的是一个语病句子，会怀疑这条消息是拼出来的、不是平台真的读过错误。
//   所以：拼接前先剥掉末尾已有的句读，再由模板补唯一一个。
// ------------------------------------------------------------
const REAL_NO_CREDENTIAL =
  '牵头人未绑定 Git 个人凭据，无法以本人身份提交；请先在『我的 Git 凭据』绑定 PAT/OAuth'
  + '（scope 含 write_repository）。路径C（半自动，牵头人本机提交、平台不代 push）尚未实现，'
  + '平台默认不以服务账号代 push（60-3），故阻断。';
const realFailed = m.codegenStatusCopy({
  status: 'FAILED',
  commitSha: null,
  errorMessage: REAL_NO_CREDENTIAL,
  branchName: 'feature/REQ-PLAN2026001-003',
});
checkTrue(
  '3c. 后端原文自带句号时，不得出现「。。」',
  !realFailed.title.includes('。。'),
  `实际 ${JSON.stringify(realFailed.title)}`,
);
checkContains('3c. 后端原文正文完整保留', realFailed.title, '牵头人未绑定 Git 个人凭据');
checkContains('3c. 后端原文中间的标点不被压平', realFailed.title, 'write_repository）。路径C');
checkTrue(
  '3c. 拼完仍以一个句号收尾',
  realFailed.title.replace(/\s+$/, '').endsWith('。'),
  `实际 ${JSON.stringify(realFailed.title)}`,
);
checkContains('3c. 模板自己的后半句还在', realFailed.title, '仓库内容未改变。');

// 半角句号、感叹号、问号同样处理（后端可能有别的异常文案）
const halfStop = m.codegenStatusCopy({
  status: 'FAILED',
  commitSha: null,
  errorMessage: 'repository not found.',
});
checkTrue(
  '3c2. 半角句号收尾也不重复',
  !halfStop.title.includes('。.' ) && !halfStop.title.includes('..'),
  `实际 ${JSON.stringify(halfStop.title)}`,
);

// 「已生成」分支走的是另一条模板，同样不能重复
const genDup = m.codegenStatusCopy({
  status: 'GENERATED',
  commitSha: null,
  errorMessage: 'connect timed out after 30000ms。',
});
checkTrue(
  '3c3. GENERATED 分支同样不出现「。。」',
  !genDup.title.includes('。。'),
  `实际 ${JSON.stringify(genDup.title)}`,
);

// 不可重试分支
const termDup = m.codegenStatusCopy({
  status: 'FAILED',
  commitSha: null,
  errorMessage: '403 Forbidden。',
  retryableState: 'TERMINAL',
});
checkTrue(
  '3c4. 不可重试分支同样不出现「。。」',
  !termDup.title.includes('。。'),
  `实际 ${JSON.stringify(termDup.title)}`,
);

// 3c5. `detail` 是**独立展示**后端原文的位置，不属于拼接句 ——
//   所以这里必须保留后端自己的句号，剥掉反而把句子截断了。
const independent = m.codegenStatusCopy({
  status: 'FAILED',
  commitSha: null,
  errorMessage: REAL_NO_CREDENTIAL,
  branchName: 'feature/REQ-PLAN2026001-003',
  branchExistsEmpty: true,
});
checkTrue(
  '3c5. 独立展示的 detail 保留后端原句号',
  independent.detail.endsWith('。'),
  `实际 ${JSON.stringify(independent.detail)}`,
);
check(
  '3c5. 独立展示的 detail 与后端原文逐字相同',
  independent.detail,
  REAL_NO_CREDENTIAL,
);

// ============================================================
// 断言 4：PUSHED + sha 存在 → 才可以出现「已推送」
// ============================================================
const pushed = m.codegenStatusCopy({
  status: 'PUSHED',
  commitSha: '6c44da9ce0e27cfd30cd5637b605cf4f2f39a3d9',
  branchName: 'feature/REQ-PLAN2026001-003',
});
checkTrue('4. 有 sha 才允许成功视觉', pushed.showSuccessVisual === true, `实际 ${pushed.showSuccessVisual}`);
check('4. tone 是 success', pushed.tone, 'success');
checkContains('4. 这时才可以写「已推送」', pushed.badge, '已推送');
checkContains('4. 展示真实 commit sha', pushed.detail, '6c44da9c');

// ============================================================
// 红线（最强形式）：状态是 PUSHED 但 sha 为空 —— 仍然不算成功
//   这正是那个真实缺陷的形状：后端 setStatus(PUSHED) + sha=null
// ============================================================
const pushedWithoutSha = m.codegenStatusCopy({
  status: 'PUSHED',
  commitSha: null,
  branchName: 'feature/REQ-PLAN2026001-005',
});
checkTrue('红线：PUSHED 但 sha 为空时不得给成功视觉', pushedWithoutSha.showSuccessVisual === false, `实际 ${pushedWithoutSha.showSuccessVisual}`);
checkNotContains('红线：此时徽标不得写「已推送」', pushedWithoutSha.badge, '已推送');
checkNotContains('红线：此时正文不得写「已推送」', pushedWithoutSha.title, '已推送');
checkNotContains('红线：此时不得写「成功」', pushedWithoutSha.title + pushedWithoutSha.badge, '成功');
checkNotContains('红线：此时不得写「完成」', pushedWithoutSha.title + pushedWithoutSha.badge, '完成');
checkTrue('红线：此时 tone 不是 success', pushedWithoutSha.tone !== 'success', `实际 ${pushedWithoutSha.tone}`);

// 同一条红线扫所有状态：只要 sha 为空，就一律不许有成功视觉
const allStatuses = ['PENDING', 'MODE_SELECTED', 'GENERATING', 'GENERATED', 'PUSHED', 'MR_CREATED',
  'REVIEWING', 'BLOCKED', 'WAIT_REGISTER', 'WAIT_MANUAL_CONFIRM', 'VERIFYING', 'VERIFIED',
  'BLOCKED_VERIFY_FAILED', 'WAIT_APPROVE', 'CLAIMED', 'CLAIM_EXCEPTION', 'COMMIT_UNCONFIRMED',
  'FAILED', 'TERMINATED'];
total += 1;
const offenders = allStatuses.filter((s) => m.codegenStatusCopy({ status: s, commitSha: null }).showSuccessVisual);
if (offenders.length === 0) {
  console.log('红线：sha 为空时，19 个状态全部不给成功视觉');
} else {
  failures += 1;
  console.log(`FAIL 这些状态在 sha 为空时给了成功视觉：${JSON.stringify(offenders)}`);
}

// 空字符串、空白串也要按「没有」处理（后端可能出现 ''）
total += 1;
const blankShaStates = ['PUSHED', 'MR_CREATED', 'CLAIMED'].filter((s) =>
  m.codegenStatusCopy({ status: s, commitSha: '   ' }).showSuccessVisual);
if (blankShaStates.length === 0) {
  console.log('红线：sha 是空白字符串时同样不给成功视觉');
} else {
  failures += 1;
  console.log(`FAIL 空白 sha 仍给了成功视觉：${JSON.stringify(blankShaStates)}`);
}

// ============================================================
// 核对结果四态：字段是 CommitVerifyVO 的 outcome
//   用户点「核对提交」之后，必须能分清「认领了」「没落地」「对不上」「没得核」
// ============================================================
const o1 = m.commitVerifyFeedback({ outcome: 'CLAIMED', outcomeLabel: '已核对并认领' });
checkContains('核对 CLAIMED：说明已认领', o1.message, '已认领');
checkTrue('核对 CLAIMED：可以给成功视觉（这时 sha 已经有了）', o1.tone === 'success');

const o2 = m.commitVerifyFeedback({ outcome: 'BRANCH_EMPTY', outcomeLabel: '提交未落地，可人工重试' });
checkContains('核对 BRANCH_EMPTY：说明平台不自动重投', o2.message, '不自动重投');
checkTrue('核对 BRANCH_EMPTY：不给成功视觉', o2.tone !== 'success', `实际 ${o2.tone}`);

const o3 = m.commitVerifyFeedback({ outcome: 'MISMATCH', outcomeLabel: '内容不符，需人工核对' });
checkContains('核对 MISMATCH：说明内容与预期不符', o3.message, '与预期不符');
checkTrue('核对 MISMATCH：不给成功视觉', o3.tone !== 'success', `实际 ${o3.tone}`);

const o4 = m.commitVerifyFeedback({ outcome: 'NOT_APPLICABLE', outcomeLabel: '无可核对记录' });
checkTrue('核对 NOT_APPLICABLE：不给成功视觉', o4.tone !== 'success', `实际 ${o4.tone}`);


// ============================================================
// R. 三态可重试性（retryableState）—— 第六缺陷的界面一半
//
// 后端（CodeGenRetryability）给的是四值：'RETRYABLE' / 'TERMINAL' / 'UNKNOWN' / null。
//   'RETRYABLE' 5xx/429/网络类，或分类判断不了时按可重试（对齐自动侧）
//   'TERMINAL'  401/403/400/404/409，重试一百次还是同一个结果
//   'UNKNOWN'   查过 outbox，确实没有这一行（任务从未走到发布环节）
//   null        调用方根本没查（CodeGenTaskVO.of(task, repoName) 两参工厂）
//
// 界面这半边的病：组件读的是 task.retryable（后端早已不发这个布尔），
// 于是 canRetry 恒 true ——「重试提交」按钮永远画得出来，点下去撞
// LocalAgentGenCoordinator.retry 的 409（FAILED_TERMINAL 分支）。
//
// 这里刻意**渲染真实组件**再断言 DOM，而不是只断言文案字符串：
// 文案对了但按钮还画得出来，正是这轮反复出现的「改对了字、没改对行为」。
// ============================================================
{
  const ssrEntry = join(dir, 'ssr-entry.tsx');
  writeFileSync(ssrEntry, [
    "import React from 'react';",
    "import { renderToStaticMarkup } from 'react-dom/server';",
    "import Card from '../../src/components/CodegenCommitStatusCard';",
    'export function renderCard(task) {',
    '  return renderToStaticMarkup(React.createElement(Card, { task }));',
    '}',
  ].join('\n'), 'utf8');
  const ssrOut = join(dir, 'ssr-card.cjs');
  try {
    await build({
      entryPoints: [ssrEntry], outfile: ssrOut, bundle: true, format: 'cjs',
      platform: 'node', jsx: 'automatic', logLevel: 'silent',
    });
  } catch (e) {
    console.error('SSR 打包失败：', e.message);
    process.exit(1);
  }
  const { createRequire } = await import('node:module');
  const req = createRequire(import.meta.url);
  const { renderCard } = req(ssrOut);

  /** 取出带某 data-testid 的 <button> 开标签。属性顺序不稳，不能整段硬匹配。 */
  const buttonTag = (markup, tid) => {
    const i = String(markup).indexOf(`data-testid="${tid}"`);
    if (i < 0) return null;
    const start = String(markup).lastIndexOf('<button', i);
    const end = String(markup).indexOf('>', i);
    return start >= 0 && end > start ? String(markup).slice(start, end + 1) : null;
  };
  const isDisabled = (tag) => tag != null && /\sdisabled(=|\s|>)/.test(tag);
  const base = {
    id: 99, status: 'FAILED', commitSha: null,
    errorMessage: '401 Unauthorized', branchName: 'feature/REQ-1',
  };

  // R0：先证明 SSR 真的画出了这张卡，否则下面全是空转
  const mkTerminal = renderCard({ ...base, retryableState: 'TERMINAL' });
  checkTrue('R0 SSR 渲染出提交结果卡（下面断言的前提）',
    String(mkTerminal).includes('data-testid="codegen-commit-status"'),
    `实际 ${JSON.stringify(String(mkTerminal).slice(0, 120))}`);

  // R1/R2：TERMINAL —— 入口要看得见（否则用户不知道为什么没有按钮），但点不动，并给出原因
  const tagTerminal = buttonTag(mkTerminal, 'retry-commit-button');
  checkTrue('R1 TERMINAL 时重试按钮仍显示（让用户看到入口，以及它为什么不能用）',
    tagTerminal != null, `实际 ${tagTerminal}`);
  checkTrue('R1b TERMINAL 时重试按钮 disabled（点了只会撞一次注定 409 的请求）',
    isDisabled(tagTerminal), `按钮开标签实际 ${tagTerminal}`);
  checkContains('R2 TERMINAL 的原因指到凭据/内容冲突这一层（不是「不能重试」四个字）', mkTerminal, '凭据');
  checkContains('R2b TERMINAL 说明重试结果不会改变', mkTerminal, '结果不会改变');

  // R3：UNKNOWN —— 放行，但必须说清「没有发布记录」，不许静默放行
  const mkUnknown = renderCard({ ...base, retryableState: 'UNKNOWN' });
  checkContains('R3 UNKNOWN 必须出现「没有发布记录」（静默放行等于让用户闭眼烧一次调用）',
    mkUnknown, '没有发布记录');
  const tagUnknown = buttonTag(mkUnknown, 'retry-commit-button');
  checkTrue('R3b UNKNOWN 时按钮可点（这一档不是「不能重试」）',
    tagUnknown != null && !isDisabled(tagUnknown), `按钮开标签实际 ${tagUnknown}`);
  // 文案必须属实：retry() 只把任务复位（模式A→MODE_SELECTED，模式B→WAIT_REGISTER），
  // 不会自己再跑一轮生成（全仓没有监听 MODE_SELECTED 的定时任务）。
  checkNotContains('R3c UNKNOWN 不得承诺「重试会重新生成」（后端 retry 只复位状态）',
    mkUnknown, '重试会重新生成');
  checkContains('R3d UNKNOWN 必须说明重试只复位、不会自动再跑（否则用户以为点一下就花钱）',
    mkUnknown, '不会自动再跑一轮');

  // R4：RETRYABLE —— 正常可点，且不该出现「没有发布记录」
  const mkRetryable = renderCard({ ...base, retryableState: 'RETRYABLE' });
  const tagRetryable = buttonTag(mkRetryable, 'retry-commit-button');
  checkTrue('R4 RETRYABLE 时按钮可点',
    tagRetryable != null && !isDisabled(tagRetryable), `按钮开标签实际 ${tagRetryable}`);
  checkNotContains('R4b RETRYABLE 不得出现「没有发布记录」', mkRetryable, '没有发布记录');

  // R5：null / 字段缺失 —— 后端没查，不许拿它当 RETRYABLE
  const mkNull = renderCard({ ...base, retryableState: null });
  checkTrue('R5 后端没查（null）时不渲染重试按钮，不许当成可重试',
    buttonTag(mkNull, 'retry-commit-button') == null, `实际 ${buttonTag(mkNull, 'retry-commit-button')}`);
  checkContains('R5b null 时说明缺的是「发布分类判定」而不是权限', mkNull, '没有提供发布分类');
  const mkMissing = renderCard(base);
  checkTrue('R5c 字段整个缺失（老后端）时同样不渲染重试按钮',
    buttonTag(mkMissing, 'retry-commit-button') == null, `实际 ${buttonTag(mkMissing, 'retry-commit-button')}`);

  // R6：点击路径自己也要守 —— disabled 只挡指针，键盘/自动化/将来加个 onClick 都绕得过去
  const { retryDecision, performRetry } = tri;
  const spy = [];
  const fakeRetry = async (id) => { spy.push(id); return {}; };
  const run = async (state) => (typeof performRetry === 'function'
    ? performRetry({ state, taskId: 7, retry: fakeRetry })
    : { attempted: null, reason: null });

  const aTerminal = await run('TERMINAL');
  checkTrue('R6 TERMINAL 时点击不触发生成（api 一次都没被调用）',
    aTerminal.attempted === false && spy.length === 0,
    `attempted=${aTerminal.attempted}，调用次数=${spy.length}`);
  checkTrue('R6b 拦下时必须带原因', typeof aTerminal.reason === 'string' && aTerminal.reason.length > 0,
    `实际 ${JSON.stringify(aTerminal.reason)}`);

  const aNull = await run(null);
  checkTrue('R6c state=null 时点击不触发生成', aNull.attempted === false && spy.length === 0,
    `attempted=${aNull.attempted}，调用次数=${spy.length}`);

  const aUnknown = await run('UNKNOWN');
  checkTrue('R6d UNKNOWN 时点击真的会调一次（放行是这一档的语义）',
    aUnknown.attempted === true && spy.length === 1,
    `attempted=${aUnknown.attempted}，调用次数=${spy.length}`);
  spy.length = 0;
  const aRetryable = await run('RETRYABLE');
  checkTrue('R6e RETRYABLE 时点击真的会调一次',
    aRetryable.attempted === true && spy.length === 1,
    `attempted=${aRetryable.attempted}，调用次数=${spy.length}`);

  // R7：三档 + 没查 的判定必须两两可分辨（三态压平在这里就露馅）
  const dec = (s) => (typeof retryDecision === 'function'
    ? retryDecision(s)
    : { state: s, canRetry: null, entry: null, reason: null, note: null });
  const dRetryable = dec('RETRYABLE');
  const dTerminal = dec('TERMINAL');
  const dUnknown = dec('UNKNOWN');
  const dNull = dec(null);
  const shape = (d) => `${d.canRetry}|${d.entry}`;
  checkTrue('R7 三档 + 没查 的 (canRetry, 入口形态) 组合两两不同',
    new Set([shape(dRetryable), shape(dTerminal), shape(dUnknown), shape(dNull)]).size === 4,
    `实际 ${JSON.stringify([dRetryable, dTerminal, dUnknown, dNull].map(shape))}`);
  checkTrue('R7b 不认识的取值不放假（当「不能重试」，不许落进可重试）',
    dec('SOMETHING_ELSE').canRetry === false && dec('SOMETHING_ELSE').entry === 'hidden',
    `实际 ${JSON.stringify(dec('SOMETHING_ELSE'))}`);

  // R8：源码里不许再用真值语义消费 retryableState（今天的全组禁令）
  //   真值消费 = 字段后面直接跟 ?/&&/||/===/!==。查表、switch、三元里比字符串不算。
  //   这里剥注释再扫：注释里写着「不许写 x ? a : b」并不是违规。
  const stripCommentsKeepLines = (src) => src
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ''))
    .replace(/(^|[^:\\])\/\/[^\n]*/g, (m, p1) => p1 + ' '.repeat(m.length - p1.length));
  const TRUTHY_CONSUME = /(?<![\w$])retryableState\s*(===|!==|&&|\|\||\?(?![:.?]))/;
  const offenders = [];
  for (const f of ['components/CodegenCommitStatusCard.tsx', 'utils/codegenStatusCopy.ts']) {
    const lines = stripCommentsKeepLines(readFileSync(join(FRONTEND, 'src', f), 'utf8')).split('\n');
    lines.forEach((text, i) => {
      if (TRUTHY_CONSUME.test(text)) offenders.push(`${f}:${i + 1}`);
    });
  }
  check('R8 组件与文案层不得用真值语义消费 retryableState（压平三态）', offenders, []);
}

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
