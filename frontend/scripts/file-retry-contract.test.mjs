/**
 * P0-2「按文件重做」界面契约断言（无测试框架：esbuild 转译后直接跑）。
 *
 * 跑法：node frontend/scripts/file-retry-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份脚本：这块界面上的红线全都**无法靠肉眼在页面上验**——
 * 「空产物不渲染按钮」要恰好让清单为 `[]`；「提交中禁用」要在请求进行中截屏；
 * 「三种没结果分开显示」要后端真的漏文件 / 真的越界改别的文件。所以：
 *   ① 判定抽到 `src/utils/fileRetry.ts`（纯函数），逐条断言；
 *   ② 展示层 `FileRetryView` 抽出来（容器/展示分离），用 renderToStaticMarkup
 *      断言**真实 DOM**，而不是只比文案字符串。
 *
 * 展示层断言是刻意的：文案对了但按钮还画得出来，正是这轮反复出现的「改对了字、没改对行为」。
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');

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

const dir = join(HERE, '.tmp-file-retry');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });

// ============================================================
// 第一部分：纯函数
// ============================================================
const utilOut = join(dir, 'fileRetry.mjs');
try {
  await build({
    entryPoints: [join(FRONTEND, 'src', 'utils', 'fileRetry.ts')],
    outfile: utilOut, bundle: true, format: 'esm', logLevel: 'silent',
  });
} catch (e) {
  console.error('esbuild 转译 utils/fileRetry.ts 失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(utilOut).href);

/** 断言里用到的路径夹具。 */
const P1 = 'src/main/java/com/bank/aird/service/OrderService.java';
const P2 = 'src/main/java/com/bank/aird/service/PayService.java';
const P3 = 'src/main/java/com/bank/aird/controller/OrderController.java';

// ------------------------------------------------------------
// 断言 1：SUCCESS（missing=[]）→ tone ok，且**不含**「未返回」
// ------------------------------------------------------------
const success = m.summarizeResult({
  result: 'SUCCESS', round: 1, updated: 2, unchanged: 0, extraDiscarded: [], missing: [],
});
check('1. SUCCESS → tone ok', success.tone, 'ok');
checkTrue('1. SUCCESS 的 lines 是数组且非空',
  Array.isArray(success.lines) && success.lines.length > 0, `实际 ${JSON.stringify(success.lines)}`);
checkNotContains('1. SUCCESS 不得出现「未返回」', success.lines.join('\n'), '未返回');
checkContains('1. SUCCESS 说清改了几个', success.lines.join('\n'), '2 个文件');

// SUCCESS 但 updated=0 / unchanged>0：模型原样回显 —— 不是失败，也不许写成「已重写」
const echoed = m.summarizeResult({
  result: 'SUCCESS', round: 1, updated: 0, unchanged: 3, extraDiscarded: [], missing: [],
});
check('1b. SUCCESS+updated0 → 仍是 ok', echoed.tone, 'ok');
checkNotContains('1b. 一个都没改时不得写「重写了」', echoed.lines.join('\n'), '重写了');
checkContains('1b. 要说明内容未变', echoed.lines.join('\n'), '内容未变');

// ------------------------------------------------------------
// 断言 2：PARTIAL（missing 2 条、updated 0）→ tone partial、含两条路径、**不含**「完成」
//    这一条是整个功能最要紧的一格：漏掉的文件在产物里仍是上一版，
//    说成「完成」→ 导出包少一个文件 → 直到 git apply 后回查才判缺失，而 commit 已经推上去了。
// ------------------------------------------------------------
const partial = m.summarizeResult({
  result: 'PARTIAL', round: 2, updated: 0, unchanged: 0, extraDiscarded: [], missing: [P1, P2],
});
check('2. PARTIAL → tone partial', partial.tone, 'partial');
const partialText = partial.lines.join('\n');
checkContains('2. 说「未返回」', partialText, '未返回');
checkNotContains('2. 不得出现「完成」', partialText, '完成');
checkNotContains('2. 不得出现「成功」', partialText, '成功');
checkContains('2. 列出第 1 条缺失路径（不是只给数字）', partialText, P1);
checkContains('2. 列出第 2 条缺失路径（不是只给数字）', partialText, P2);
checkContains('2. 说清这几个仍保持原样', partialText, '仍是原来的内容');
checkNotContains('2. 解释性文案（已推送/额度/上一版）一律取服务端 message，前端不写', partialText, '上一版');

// PARTIAL + updated>0：已更新的照常合并、**不回滚**，这句话必须说
const partialMerged = m.summarizeResult({
  result: 'PARTIAL', round: 2, updated: 3, unchanged: 0, extraDiscarded: [], missing: [P3],
});
checkContains('2b. 部分更新时说「已就地合并」', partialMerged.lines.join('\n'), '已就地合并');
checkNotContains('2b. 部分更新也不许写「完成」', partialMerged.lines.join('\n'), '完成');
checkContains('2b. 点名未返回的那一条', partialMerged.lines.join('\n'), P3);

// ------------------------------------------------------------
// 断言 3：extraDiscarded 3 条 → lines 里出现这 3 条路径（不是只给数字）
//    越界清单对应一个动作：「把那几个也勾上重做」。只给数字用户无从下手。
// ------------------------------------------------------------
const extra3 = m.summarizeResult({
  result: 'SUCCESS', round: 1, updated: 1, unchanged: 0,
  extraDiscarded: [P1, P2, P3], missing: [],
});
const extraText = extra3.lines.join('\n');
checkContains('3. 说清越界了几个', extraText, '3 个');
checkContains('3. 出现第 1 条越界路径', extraText, P1);
checkContains('3. 出现第 2 条越界路径', extraText, P2);
checkContains('3. 出现第 3 条越界路径', extraText, P3);
checkContains('3. 说清已丢弃', extraText, '已丢弃');

// ------------------------------------------------------------
// 断言 3b：FAILED（模型什么都没给）→ tone failed，不说「部分」也不说「完成」
// ------------------------------------------------------------
const failed = m.summarizeResult({
  result: 'FAILED', round: 0, updated: 0, unchanged: 0, extraDiscarded: [], missing: [],
});
check('3b. FAILED → tone failed', failed.tone, 'failed');
checkContains('3b. 说「没有返回任何可用内容」', failed.lines.join('\n'), '没有返回任何可用内容');
checkContains('3b. 说清产物与调用前逐字节相同', failed.lines.join('\n'), '逐字节相同');
checkNotContains('3b. 不得出现「完成」', failed.lines.join('\n'), '完成');

// 三态必须两两可分辨（压平在这里就露馅）
checkTrue('3c. SUCCESS / PARTIAL / FAILED 的 (tone, 首行) 两两不同',
  new Set([success, partial, failed].map((s) => `${s.tone}|${s.lines[0]}`)).size === 3,
  `实际 ${JSON.stringify([success, partial, failed].map((s) => `${s.tone}|${s.lines[0]}`))}`);

// 没约定的结果值不放假：既不许当成功，也不许静默当失败
const unknown = m.summarizeResult({
  result: 'SOMETHING_NEW', round: 1, updated: 1, unchanged: 0, extraDiscarded: [], missing: [],
});
check('3d. 不认识的结果值 → tone failed（不放假成功）', unknown.tone, 'failed');
checkContains('3d. 如实说「无法判断」', unknown.lines.join('\n'), '无法判断');
check('3e. 没有结果（null）→ tone failed', m.summarizeResult(null).tone, 'failed');

// ------------------------------------------------------------
// 断言 4：canShowRetryPanel —— 空 / 未加载 → false；有 1 条 → true
// ------------------------------------------------------------
check('4. canShowRetryPanel([]) = false（零产物是正常形态，不许画按钮）',
  m.canShowRetryPanel([]), false);
check('4. canShowRetryPanel(null) = false（还没读到）', m.canShowRetryPanel(null), false);
check('4. canShowRetryPanel(undefined) = false', m.canShowRetryPanel(undefined), false);
check('4. 有 1 条 = true', m.canShowRetryPanel([{ path: P1 }]), true);

// ------------------------------------------------------------
// 断言 5：buildExpectedSha256 只含勾选路径（未勾选的不进映射）
// ------------------------------------------------------------
const filesFixture = [
  { path: P1, sha256: 'aaa', changeHint: 'update', size: 120 },
  { path: P2, sha256: 'bbb', changeHint: 'create', size: 0 },
  { path: P3, sha256: 'ccc', changeHint: 'delete', size: null },
];
check('5. 只勾 1 个 → 映射只有 1 个键',
  m.buildExpectedSha256(filesFixture, [P2]), { [P2]: 'bbb' });
check('5. 勾 2 个 → 恰好这 2 个键（未勾选的 P3 不在里面）',
  m.buildExpectedSha256(filesFixture, [P1, P2]), { [P1]: 'aaa', [P2]: 'bbb' });
check('5. 未勾任何 → 空映射（= 不校验）', m.buildExpectedSha256(filesFixture, []), {});
check('5. 清单未读到 → 空映射', m.buildExpectedSha256(null, [P1]), {});
check('5. 勾了清单里没有的路径 → 不进映射',
  m.buildExpectedSha256(filesFixture, ['nope/Nope.java']), {});
check('5. sha256 为空的行不进映射（不传 = 不校验这一条，不假装严谨）',
  m.buildExpectedSha256([{ path: P1, sha256: '  ', changeHint: 'update', size: 1 }], [P1]), {});

// ------------------------------------------------------------
// 断言 6：「加入本次勾选」= mergeIntoSelection，不重复、不改入参
// ------------------------------------------------------------
const before = [P1];
const merged = m.mergeIntoSelection(before, [P2, P1, P3]);
check('6. 合并结果去重且保持顺序', merged, [P1, P2, P3]);
check('6. 不改入参（纯函数）', before, [P1]);
check('6. 空 add → 原样', m.mergeIntoSelection([P1], []), [P1]);
check('6. null 安全', m.mergeIntoSelection(null, [P1]), [P1]);

// ------------------------------------------------------------
// 断言 7：size 为 null 不是 0 B（后端契约：null = 平台不保存正文，不是空文件）
// ------------------------------------------------------------
check('7. formatFileSize(null) = —', m.formatFileSize(null), '—');
check('7. formatFileSize(0) = 0 B（真空文件才显示 0 B）', m.formatFileSize(0), '0 B');
check('7. formatFileSize(2048) = 2.0 KB', m.formatFileSize(2048), '2.0 KB');

// ------------------------------------------------------------
// 断言 8：BINARY_UNSUPPORTED 不可勾选；delete 可勾选（别把合法入口禁掉）
// ------------------------------------------------------------
check('8. BINARY_UNSUPPORTED 不可选',
  m.isSelectableFile({ path: P1, sha256: 'a', changeHint: 'BINARY_UNSUPPORTED', size: null }), false);
check('8. delete 可选',
  m.isSelectableFile({ path: P1, sha256: 'a', changeHint: 'delete', size: null }), true);
check('8. 空路径不可选', m.isSelectableFile({ path: '  ', sha256: 'a', changeHint: 'update', size: 1 }), false);

// ------------------------------------------------------------
// 断言 9：pickExistingSelection 让「勾选了库里没有的路径」不可能发生
// ------------------------------------------------------------
check('9. 过滤掉清单里没有的路径',
  m.pickExistingSelection(filesFixture, [P1, 'gone/Gone.java', P3]), [P1, P3]);

// ============================================================
// 第二部分：真实 DOM（renderToStaticMarkup 渲染展示层）
// ============================================================
// 组件模块会连带 import stores/auth（zustand store 在模块顶层读 localStorage），
// 而 node 里没有 localStorage —— 这是**环境**缺件，不是代码问题，补一个最小 shim 即可。
globalThis.localStorage = globalThis.localStorage ?? {
  getItem: () => null,
  setItem: () => {},
  removeItem: () => {},
};

const ssrEntry = join(dir, 'ssr-entry.tsx');
writeFileSync(ssrEntry, [
  "import React from 'react';",
  "import { renderToStaticMarkup } from 'react-dom/server';",
  "import { FileRetryView } from '../../src/components/FileRetryPanel';",
  'export function renderView(props) {',
  '  return renderToStaticMarkup(React.createElement(FileRetryView, props));',
  '}',
].join('\n'), 'utf8');

const ssrOut = join(dir, 'ssr-view.cjs');
try {
  await build({
    entryPoints: [ssrEntry], outfile: ssrOut, bundle: true, format: 'cjs',
    platform: 'node', jsx: 'automatic', logLevel: 'silent',
    define: { 'process.env.NODE_ENV': '"production"' },
  });
} catch (e) {
  console.error('SSR 打包失败：', e.message);
  process.exit(1);
}
const { createRequire } = await import('node:module');
const req = createRequire(import.meta.url);
const { renderView } = req(ssrOut);

/** 取出带某 data-testid 的 <button> 开标签。属性顺序不稳，不能整段硬匹配。 */
function buttonTag(markup, tid) {
  const s = String(markup);
  const i = s.indexOf(`data-testid="${tid}"`);
  if (i < 0) return null;
  const start = s.lastIndexOf('<button', i);
  const end = s.indexOf('>', i);
  return start >= 0 && end > start ? s.slice(start, end + 1) : null;
}
const isDisabled = (tag) => tag != null && /\sdisabled(=|\s|>|\/)/.test(tag);

/** 所有勾选框 input 的开标签。属性顺序不稳（disabled 可能在 type 前后），所以分开判。 */
function checkboxInputs(markup) {
  return (String(markup).match(/<input\b[^>]*>/g) || []).filter((t) => t.includes('type="checkbox"'));
}
const anyCheckboxDisabled = (markup) =>
  checkboxInputs(markup).some((t) => /\sdisabled(=|\s|>|\/)/.test(t));
const allCheckboxDisabled = (markup) =>
  checkboxInputs(markup).length > 0 && checkboxInputs(markup).every((t) => /\sdisabled(=|\s|>|\/)/.test(t));

const noop = () => {};
const render = (over) => renderView({
  files: filesFixture, selected: [], submitting: false, result: null, errorText: '',
  onToggle: noop, onSubmit: noop, onContinueMissing: noop, onAddExtra: noop,
  ...over,
});

// ------------------------------------------------------------
// D1（AC18）：清单为空 → 只有一句话，**没有按钮**，也没有勾选框
// ------------------------------------------------------------
const emptyMarkup = render({ files: [] });
checkContains('D1 空产物时只留一句说明', emptyMarkup, '该任务没有落库的产物');
checkTrue('D1 空产物时不渲染任何按钮（画一个点了必 409 的按钮 = 被读成权限/网络问题）',
  buttonTag(emptyMarkup, 'file-retry-submit') == null, `实际 ${emptyMarkup}`);
checkNotContains('D1 空产物时连按钮文案都不出现', emptyMarkup, '重做这些文件');
checkNotContains('D1 空产物时没有勾选框', emptyMarkup, 'ant-checkbox');
checkContains('D1 空状态带自己的 data-testid（面板整块没渲染）', emptyMarkup, 'file-retry-empty');

// ------------------------------------------------------------
// D2：有产物 → 面板画出来了（下面断言的前提）
// ------------------------------------------------------------
const normal = render({ files: filesFixture, selected: [P1] });
checkContains('D2 有产物时面板渲染出来（下面断言的前提）', normal, 'data-testid="file-retry-panel"');
checkTrue('D2 提交按钮存在', buttonTag(normal, 'file-retry-submit') != null);
checkNotContains('D2 有产物时不再出现「没有落库的产物」', normal, '该任务没有落库的产物');
checkContains('D2 逐条列出路径', normal, P2);
checkContains('D2 显示 changeHint', normal, 'update');
// size=null 与 size=0 分两次单独渲染，避免「反正页面上有 0 B」这种假阳性：
// 夹具里 P2 的 size 就是合法的 0（真空文件），P3 是 null（平台不保存正文）。
const nullSizeDom = render({ files: [filesFixture[2]], selected: [] });
checkContains('D2 size=null 显示 —', nullSizeDom, '—');
checkNotContains('D2 size=null 不得显示 0 B（那是另一个文件类型）', nullSizeDom, '0 B');
const zeroSizeDom = render({ files: [filesFixture[1]], selected: [] });
checkContains('D2 size=0 才显示 0 B', zeroSizeDom, '0 B');

// ------------------------------------------------------------
// D3（AC12⑤）：提交中按钮 disabled
//    接口不幂等：连点两次 = 花两次 token、改两遍。
// ------------------------------------------------------------
const submittingTag = buttonTag(render({ selected: [P1], submitting: true }), 'file-retry-submit');
checkTrue('D3 提交中按钮 disabled', isDisabled(submittingTag), `按钮开标签实际 ${submittingTag}`);
// 反向：不在提交中、且勾了东西 → 必须**可点**（证明 disabled 不是写死的 true）
const idleTag = buttonTag(render({ selected: [P1], submitting: false }), 'file-retry-submit');
checkTrue('D3b 非提交中且已勾选 → 按钮可点', idleTag != null && !isDisabled(idleTag), `实际 ${idleTag}`);
// 一个都没勾 → 禁用（后端对空 paths 直接 400，不该发出去）
const emptySelTag = buttonTag(render({ selected: [], submitting: false }), 'file-retry-submit');
checkTrue('D3c 未勾选任何文件 → 按钮 disabled', isDisabled(emptySelTag), `实际 ${emptySelTag}`);

// ------------------------------------------------------------
// D4：三种「没结果」在 DOM 上分开，且各带自己的动作按钮
// ------------------------------------------------------------
const partialDom = render({
  selected: [P1],
  result: { result: 'PARTIAL', round: 2, updated: 0, unchanged: 0, extraDiscarded: [P3], missing: [P1, P2] },
});
checkContains('D4 PARTIAL 说「未返回」', partialDom, '未返回');
checkNotContains('D4 PARTIAL 不得出现「完成」', partialDom, '完成');
checkContains('D4 PARTIAL 列出缺失路径 1', partialDom, P1);
checkContains('D4 PARTIAL 列出缺失路径 2', partialDom, P2);
checkTrue('D4 PARTIAL 给「继续重做这几个」',
  buttonTag(partialDom, 'file-retry-missing-continue') != null, `实际 ${partialDom}`);
checkContains('D4 按钮文案是「继续重做这几个」', partialDom, '继续重做这几个');
checkTrue('D4 extraDiscarded 也同时给出「加入本次勾选」',
  buttonTag(partialDom, 'file-retry-extra-add') != null, `实际 ${partialDom}`);
checkContains('D4 越界路径逐条列出', partialDom, P3);
checkContains('D4 说明越界已丢弃', partialDom, '已丢弃');

const successDom = render({
  selected: [P1],
  result: { result: 'SUCCESS', round: 1, updated: 1, unchanged: 2, extraDiscarded: [], missing: [] },
});
checkNotContains('D4 SUCCESS 不得出现「未返回」', successDom, '未返回');
checkContains('D4 SUCCESS 说明有几个内容未变（不是错误）', successDom, '内容未变');
checkTrue('D4 SUCCESS 不给「继续重做」（没有缺失）',
  buttonTag(successDom, 'file-retry-missing-continue') == null, `实际 ${successDom}`);
checkTrue('D4 SUCCESS 不给「加入本次勾选」（没有越界）',
  buttonTag(successDom, 'file-retry-extra-add') == null, `实际 ${successDom}`);

const failedDom = render({
  selected: [P1],
  result: { result: 'FAILED', round: 0, updated: 0, unchanged: 0, extraDiscarded: [], missing: [] },
});
checkContains('D4 FAILED 说没返回可用内容', failedDom, '没有返回任何可用内容');
checkNotContains('D4 FAILED 不得出现「完成」', failedDom, '完成');
checkTrue('D4 FAILED 不给「继续重做」（这不是"漏了几个"，是模型什么都没给）',
  buttonTag(failedDom, 'file-retry-missing-continue') == null, `实际 ${failedDom}`);

// ------------------------------------------------------------
// D5：409 / 403 的服务端原话原样显示，且不被改写成「操作失败」
//    这段文案里写着两条出路，前端不许总结。
// ------------------------------------------------------------
const SERVER_MSG = '该任务的产物已推进到仓库（已推送/已建 MR/评审中/已核实），平台不允许只改库不重推——'
  + '否则库里与分支会是两份真相。两条出路：① 新建一个代码生成任务重新生成这几个文件，再走一次提交流程；'
  + '② 直接在特性分支上改完自行提交，并重新触发一次核对提交。';
const errorDom = render({ selected: [P1], errorText: SERVER_MSG });
checkContains('D5 服务端原话逐字出现（含两条出路）', errorDom, '两条出路：① 新建一个代码生成任务重新生成这几个文件');
checkContains('D5 出路②也还在', errorDom, '② 直接在特性分支上改完自行提交');
checkNotContains('D5 前端不得自己总结成「操作失败」', errorDom, '操作失败');
checkNotContains('D5 前端不得自己再解释一遍「已推送」', errorDom, '已推送的文件不能改');

// ------------------------------------------------------------
// D6：BINARY_UNSUPPORTED 的勾选框 disabled（点了会在服务层被 409 点名）
// ------------------------------------------------------------
const binaryDom = render({
  files: [{ path: P1, sha256: 'x', changeHint: 'BINARY_UNSUPPORTED', size: null }],
  selected: [],
});
checkContains('D6 提示该文件不能按文件重做', binaryDom, '不能按文件重做');
checkTrue('D6 BINARY_UNSUPPORTED 的勾选框 disabled', anyCheckboxDisabled(binaryDom),
  `勾选框实际 ${JSON.stringify(checkboxInputs(binaryDom))}`);

// ------------------------------------------------------------
// D7：提交中连勾选也禁（勾选集合一变，人会以为上一次提交的是新集合）
// ------------------------------------------------------------
const submittingDom = render({ selected: [P1], submitting: true });
checkTrue('D7 提交中所有勾选框都 disabled', allCheckboxDisabled(submittingDom),
  `勾选框实际 ${JSON.stringify(checkboxInputs(submittingDom))}`);
// 反向：非提交中时至少有一个可勾（证明上面不是恒真）
const idleDom = render({ selected: [P1], submitting: false });
checkTrue('D7b 非提交中时可勾选框存在（不恒 disabled）',
  checkboxInputs(idleDom).some((t) => !/\sdisabled(=|\s|>|\/)/.test(t)),
  `勾选框实际 ${JSON.stringify(checkboxInputs(idleDom))}`);

// ------------------------------------------------------------
// D8：零文案字面量 —— 「已推送 / 额度 / 上一版」这类解释一律取服务端 message
//    前端只写按钮名与结果块标签。这里剥注释后扫源码（注释里写着「不许写…」不是违规）。
// ------------------------------------------------------------
{
  const stripComments = (src) => src
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ''))
    .replace(/(^|[^:\\])\/\/[^\n]*/g, (m, p1) => p1 + ' '.repeat(m.length - p1.length));
  const banned = ['已推送', '额度', '上一版'];
  const offenders = [];
  for (const rel of ['src/components/FileRetryPanel.tsx', 'src/utils/fileRetry.ts']) {
    const code = stripComments(readFileSync(join(FRONTEND, rel), 'utf8'));
    const lines = code.split('\n');
    lines.forEach((line, i) => {
      banned.forEach((word) => {
        if (line.includes(word)) offenders.push(`${rel}:${i + 1} 含「${word}」`);
      });
    });
  }
  check('D8 组件与判定层不得自己写「已推送/额度/上一版」这类解释（一律取服务端 message）',
    offenders, []);
}

console.log(`\n合计 ${total} 条，失败 ${failures}`);

rmSync(dir, { recursive: true, force: true });
process.exit(failures === 0 ? 0 : 1);
