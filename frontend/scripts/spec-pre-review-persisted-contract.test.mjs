/**
 * ③ 预评审「刷新后显示什么」的判定契约（源码转译后直接跑）。
 *
 * 跑法：node scripts/spec-pre-review-persisted-contract.test.mjs（任意 cwd 均可）
 *
 * <p><b>守的是什么</b>：读侧（`GET /spec`）现在会带出上次预评审的留痕，前端拿到的
 * 不再是"本次 POST 的回包"，而是"库里那条记录"。两者形状相似但**权威性不同**：
 * 库里的记录可能是一次失败、一次未完成，甚至只是没有。把三种情况都渲染成
 * 「AI 预评审意见」是最坏的一种——用户会以为系统给过结论。</p>
 *
 * <p>尤其是失败：失败行没有 score、没有 decision。任何"N/A 就补 0 分"的兜底都会
 * 把「这次没评出来」渲染成「评了 0 分」，那是把不知道写成事实。所以断言里专门有一条
 * 钉死失败分支**不得产出 result**。</p>
 */
import { build } from 'esbuild';
import { mkdirSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const SRC = join(FRONTEND, 'src', 'utils', 'specPreReview.ts');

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
  if (cond) {
    console.log(`OK   ${name}`);
  } else {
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

const dir = join(HERE, '.tmp-spec-persisted');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
const outfile = join(dir, 'specPreReview.mjs');
try {
  await build({ entryPoints: [SRC], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
} catch (e) {
  console.error('esbuild 转译失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(outfile).href);

// ---------- 1. 没有留痕 → none（不是空对象、不是"意见"） ----------
check('null → none', m.persistedPreReviewOf(null).kind, 'none');
check('undefined → none', m.persistedPreReviewOf(undefined).kind, 'none');
check('空对象 → none', m.persistedPreReviewOf({}).kind, 'none');

// ---------- 2. 成功留痕 → opinion，且版本号原样带出 ----------
const success = m.persistedPreReviewOf({
  executionId: 9001,
  specVersion: 7,
  aiMode: 'REAL',
  execStatus: 'SUCCESS',
  score: 78,
  decision: 'CONDITIONAL',
  summary: '覆盖主流程',
  issues: ['缺少异常分支'],
  needsHumanConfirm: false,
  needsHumanConfirmState: 'DECIDED',
  parseLevel: 1,
  parseLevelState: 'APPLIED',
});
check('成功留痕 → opinion', success.kind, 'opinion');
check('成功留痕带出评分', success.result && success.result.score, 78);
check('成功留痕带出结论', success.result && success.result.decision, 'CONDITIONAL');
check('成功留痕带出「评的是哪一版」', success.result && success.result.specVersion, 7);
check('REAL 模式不标成演示', success.result && success.result.isDemo, false);

// ---------- 3. 失败留痕 → noOpinion，且**不得产出结果** ----------
const failed = m.persistedPreReviewOf({
  executionId: 9002,
  specVersion: 7,
  aiMode: 'REAL',
  execStatus: 'FAILED',
  errorMessage: '模型输出未能解析（HTTP 502）',
});
check('失败留痕 → noOpinion', failed.kind, 'noOpinion');
checkTrue('失败留痕不得产出 result（不许补 0 分）', failed.result === undefined, `实际 ${JSON.stringify(failed.result)}`);
checkContains('失败提示写清原因', failed.hint, '模型输出未能解析');
checkContains('失败提示说明这次没有意见', failed.hint, '没有产出意见');
check('失败留痕保留 executionId 供排查', failed.executionId, 9002);

// ---------- 4. 未完成留痕 → noOpinion（另给标题，不冒充失败） ----------
const pending = m.persistedPreReviewOf({ execStatus: 'PENDING', specVersion: 7 });
check('PENDING → noOpinion', pending.kind, 'noOpinion');
checkTrue('PENDING 的标题与 FAILED 不同', pending.title !== failed.title,
  `两者都是 ${JSON.stringify(pending.title)} 的话，用户分不清"挂了"和"还没跑完"`);

// ---------- 5. 版本不匹配时的口径：判定留给面板，但版本值必须准确 ----------
const v3 = m.persistedPreReviewOf({ execStatus: 'SUCCESS', specVersion: 3, score: 90, aiMode: 'REAL' });
check('低版本意见带出自己的版本号', v3.result && v3.result.specVersion, 3);

// ---------- 6. 缺 aiMode 时按演示呈现（宁可说小，不许宣称真实） ----------
const noMode = m.persistedPreReviewOf({ execStatus: 'SUCCESS', specVersion: 7, score: 60 });
check('缺 aiMode → 按演示呈现', noMode.result && noMode.result.isDemo, true);

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
