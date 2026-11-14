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
import { mkdirSync, rmSync } from 'node:fs';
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
  retryable: false,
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
  retryable: false,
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

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
