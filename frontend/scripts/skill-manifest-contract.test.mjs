/**
 * P0-1「Skill 版本能力清单」展示契约断言（无测试框架：esbuild 转译后直接跑）。
 *
 * 跑法：node frontend/scripts/skill-manifest-contract.test.mjs（任意 cwd 均可）
 * 退出码：0 = 全通过；1 = 有断言失败（process.exitCode，保证日志刷完再退出）
 *
 * 为什么要有这份脚本：这一屏的红线**肉眼很容易看成"对了"**——
 * 清单渲染成 JSON 也"显示了内容"，把 `provides` / `outputs` 原样画出来也"显示了信息"，
 * 内置 Skill 的空清单渲染成一张空表也"没报错"。但用户从这三种结果里都得不到答案：
 * 这个包能干什么、要什么、产出什么。所以断言不看源码字符串，看**真实 DOM 的可见文本**。
 *
 * 三个关键手法：
 * 1. 剥掉 `title="..."` / `aria-label="..."` 属性再断言：否则组件只要挂一个用户看不见的
 *    `title="provides"` 就能让断言假绿/假红——判据必须只针对真的看得见的字。
 * 2. 还原 HTML 实体（`&gt;` → `>` 等）后再比对期望值，否则会把正确的渲染判成失败。
 * 3. 断言"不得含 `{`"：这是"接口对了但页面只显示一行原始 JSON"的**直接指纹**。
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');

let failures = 0;
let total = 0;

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

function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不应含「${needle}」，实际 ${JSON.stringify(haystack)}`);
  }
}

/**
 * 只保留「用户看得见的文本」：
 * 1. 剥掉 title/aria-label 属性（用户看不见，不能拿它凑/躲关键字）；
 * 2. 还原 HTML 实体——React 会把 `>=1.0 <2.0` 转义成 `&gt;=1.0 &lt;2.0`，
 *    而用户看到的是原文。不还原的话相关断言会假红。
 */
function visibleText(html) {
  return String(html)
    .replace(/\s(title|aria-label)="[^"]*"/g, '')
    .replace(/&gt;/g, '>')
    .replace(/&lt;/g, '<')
    .replace(/&quot;/g, '"')
    .replace(/&#x27;/g, "'")
    .replace(/&amp;/g, '&');
}

/** 原始 JSON / [object Object] 的指纹：任何清单形态都不许出现。 */
function checkNoRawPayload(name, html) {
  checkNotContains(`${name} 不得出现 [object Object]`, html, '[object Object]');
  checkNotContains(`${name} 不得出现裸 JSON（"{"）`, html, '{');
}

// 产物目录放在 scripts/ 下（而不是系统临时目录）：这台机器上 os.tmpdir() 写不进去。
const dir = join(HERE, '.tmp-skill-manifest');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });

// ============================================================
// 第一部分：真实 DOM（renderToStaticMarkup 渲染展示层）
// ============================================================
const ssrEntry = join(dir, 'ssr-entry.tsx');
writeFileSync(ssrEntry, [
  "import React from 'react';",
  "import { renderToStaticMarkup } from 'react-dom/server';",
  "import { SkillManifestView, normalizeManifest } from '../../src/components/SkillManifestView';",
  'export function renderView(props) {',
  '  return renderToStaticMarkup(React.createElement(SkillManifestView, props));',
  '}',
  'export function normalize(manifest, frontMatterJson) {',
  '  return normalizeManifest(manifest, frontMatterJson);',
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
  console.error('SSR 打包失败（SkillManifestView 不存在或编译不过）：', e.message);
  process.exit(1);
}
const { renderView, normalize } = await import(pathToFileURL(ssrOut).href);

// ------------------------------------------------------------
// 用例 1：完整清单 → 展开组看得见条目，折叠组标题带数量
// ------------------------------------------------------------
const full = {
  name: '断言引擎', stage: 'CODE_GENERATE', version: '1.0.0',
  provides: ['断言引擎', '用例生成'],
  requires: ['git', 'maven'],
  inputs: ['需求条目'],
  outputs: [{ name: 'test-report', type: 'markdown' }, { name: 'coverage-summary', type: 'json' }],
  apiRange: '>=1.0 <2.0',
};
const htmlFull = visibleText(renderView({ manifest: full }));

checkContains('1a 默认展开「提供能力」', htmlFull, '提供能力');
checkContains('1b 看得到能力条目「断言引擎」', htmlFull, '断言引擎');
checkContains('1c 看得到第 2 个能力条目「用例生成」', htmlFull, '用例生成');
checkContains('1d 默认展开「输出」', htmlFull, '输出');
checkContains('1e 对象项显示为「name（type）」', htmlFull, 'test-report（markdown）');
checkContains('1f 折叠组标题带数量「依赖平台能力 · 2」', htmlFull, '依赖平台能力 · 2');
checkContains('1g 折叠组标题带数量「输入 · 1」', htmlFull, '输入 · 1');
// 折叠组用原生 <details>：条目留在 DOM 里（只是视觉折叠），所以能验条目文字本身
checkContains('1h 折叠组内条目「maven」也在 DOM 里', htmlFull, 'maven');
checkContains('1i 折叠组内条目「需求条目」也在 DOM 里', htmlFull, '需求条目');

// 不得把原始键名 / 永不生效的字段画给用户
checkNotContains('1j 不出现原始键名 provides', htmlFull, 'provides');
checkNotContains('1k 不出现原始键名 outputs', htmlFull, 'outputs');
checkNotContains('1l 不出现原始键名 apiRange', htmlFull, 'apiRange');
checkNotContains('1m 不展示 apiRange 的标题', htmlFull, '适配平台版本');
checkNotContains('1n 不展示 apiRange 的值（平台没有对外版本号，永不生效）', htmlFull, '>=1.0');
checkNoRawPayload('1o 完整清单', htmlFull);

// ------------------------------------------------------------
// 用例 2：空态分两种来源（内置 vs 早期上传）
//    内置 Skill 是种子播种的，没清单是"自带"；早期上传没清单是"未登记"。
//    措辞只说事实、**不承诺动作**：同 skillCode 重传必 409、平台也没有"新版本"接口，
//    所以在文案里写"重新上传可补齐"等于给用户指一条走不通的路（QA 实测过）。
// ------------------------------------------------------------
const htmlBuiltinEmpty = visibleText(renderView({ manifest: null, builtin: true }));
checkContains('2a builtin=true 空态文案', htmlBuiltinEmpty, '未声明能力清单（内置 Skill 自带）');
checkNotContains('2b 内置空态不得说「未登记」', htmlBuiltinEmpty, '未登记');
checkNoRawPayload('2c 内置空态', htmlBuiltinEmpty);

const htmlUploadedEmpty = visibleText(renderView({ manifest: null, builtin: false }));
checkContains('2d builtin=false 空态文案', htmlUploadedEmpty, '未声明能力清单（早期上传，未登记）');
checkNotContains('2e 上传空态不得说「内置」', htmlUploadedEmpty, '内置');
// 不承诺动作：文案里不许再出现"重新上传可补齐"这类走不通的指路
checkNotContains('2e2 空态不得承诺「重新上传可补齐」', htmlUploadedEmpty, '重新上传');
checkNoRawPayload('2f 上传空态', htmlUploadedEmpty);

// 内置 Skill 真实形态：manifest 里只有标量（非空对象！）→ 仍必须是空态，
// 否则会渲染出一张只有标题、没有内容的空面板（用户以为页面坏了）。
const htmlBuiltinScalars = visibleText(renderView({
  manifest: { name: '单元测试验证', stage: 'UNIT_TEST', version: '1.0.0' }, builtin: true,
}));
checkContains('2g 只有标量的内置清单 → 空态', htmlBuiltinScalars, '未声明能力清单（内置 Skill 自带）');
checkNotContains('2h 只有标量的清单不得渲染空分组标题', htmlBuiltinScalars, '提供能力');
checkNoRawPayload('2i 只有标量的清单', htmlBuiltinScalars);

// 不传 props（被别的页面复用时的容错）
const htmlNoProp = visibleText(renderView({}));
checkContains('2j 什么都不传也不崩，按早期上传空态处理', htmlNoProp, '未声明能力清单（早期上传，未登记）');
checkNoRawPayload('2k 空 props', htmlNoProp);

// ------------------------------------------------------------
// 用例 3：降级 —— manifest 缺失时用 frontMatter（历史 JSON 字符串）自行解析
// ------------------------------------------------------------
const legacyJson = JSON.stringify({
  name: '旧包', stage: 'CODE_GENERATE', version: '1.0.0',
  provides: ['断言引擎'],
  outputs: [{ name: 'test-report', type: 'markdown' }],
});
const htmlLegacy = visibleText(renderView({ manifest: null, frontMatter: legacyJson }));
checkContains('3a frontMatter 降级后仍看得到条目', htmlLegacy, '断言引擎');
checkContains('3b frontMatter 降级后仍有「提供能力」', htmlLegacy, '提供能力');
checkContains('3c frontMatter 降级后输出项也在', htmlLegacy, 'test-report（markdown）');
checkNoRawPayload('3d frontMatter 降级', htmlLegacy);

// manifest 存在时以 manifest 为准（不被旧 frontMatter 覆盖）
const htmlPreferManifest = visibleText(renderView({
  manifest: { provides: ['新清单能力'], outputs: ['新报告'] },
  frontMatter: JSON.stringify({ provides: ['旧清单能力'], outputs: ['旧报告'] }),
}));
checkContains('3e manifest 优先', htmlPreferManifest, '新清单能力');
checkNotContains('3f 不得混入 frontMatter 里的旧值', htmlPreferManifest, '旧清单能力');

// 坏 JSON（PM 点名的 "{oops"）→ 落空态，且绝不把原串甩出来
const htmlBadJson = visibleText(renderView({ manifest: null, frontMatter: '{oops' }));
checkContains('3g 坏 frontMatter 落到空态文案', htmlBadJson, '未声明能力清单');
checkNotContains('3h 坏 frontMatter 不得把原串甩出来', htmlBadJson, 'oops');
checkNoRawPayload('3i 坏 frontMatter', htmlBadJson);

// 数组形态的历史值也要能收住（不是对象就当没有）
const htmlArrayJson = visibleText(renderView({ manifest: null, frontMatter: '["a","b"]' }));
checkContains('3j 数组形态 frontMatter 落到空态', htmlArrayJson, '未声明能力清单');
checkNoRawPayload('3k 数组形态 frontMatter', htmlArrayJson);

// ------------------------------------------------------------
// 用例 4：normalizeManifest 纯函数契约（组件与页面共用的归一入口）
// ------------------------------------------------------------
checkTrue('4a manifest 是对象时原样返回',
  JSON.stringify(normalize({ provides: ['a'] }, '{"provides":["b"]}')) === '{"provides":["a"]}',
  '实际：' + JSON.stringify(normalize({ provides: ['a'] }, '{"provides":["b"]}')));
checkTrue('4b manifest 为空时用 frontMatter 解析',
  JSON.stringify(normalize(null, '{"provides":["b"]}')) === '{"provides":["b"]}',
  '实际：' + JSON.stringify(normalize(null, '{"provides":["b"]}')));
checkTrue('4c 坏 JSON → 空对象（永不为 null）',
  JSON.stringify(normalize(null, '{oops')) === '{}',
  '实际：' + JSON.stringify(normalize(null, '{oops')));
checkTrue('4d 数组 frontMatter → 空对象',
  JSON.stringify(normalize(null, '["a"]')) === '{}',
  '实际：' + JSON.stringify(normalize(null, '["a"]')));
checkTrue('4e 两者都空 → 空对象',
  JSON.stringify(normalize(undefined, undefined)) === '{}',
  '实际：' + JSON.stringify(normalize(undefined, undefined)));

// ============================================================
// 第二部分：页面接线（组件再对，没接到版本卡片上等于没做）
// ============================================================
const managePath = join(FRONTEND, 'src', 'pages', 'SkillManage.tsx');
const manage = readFileSync(managePath, 'utf8');

checkTrue('5a SkillManage 引入了 SkillManifestView',
  /import\s*\{[^}]*SkillManifestView[^}]*\}\s*from\s*'\.\.\/components\/SkillManifestView'/.test(manage),
  'SkillManage.tsx 里没有从 ../components/SkillManifestView 引入 SkillManifestView');

checkTrue('5b SkillManage 传了 manifest', /<SkillManifestView[\s\S]{0,200}manifest=\{v\.manifest\}/.test(manage),
  'SkillManage.tsx 里没有把 v.manifest 传给 SkillManifestView');

checkTrue('5c SkillManage 传了 frontMatter 作为降级数据源',
  /<SkillManifestView[\s\S]{0,200}frontMatter=\{v\.frontMatter\}/.test(manage),
  'SkillManage.tsx 里没有把 v.frontMatter 传给 SkillManifestView');

checkTrue('5d SkillManage 传了 builtin={detailOf?.builtin === true}',
  /<SkillManifestView[\s\S]{0,300}builtin=\{detailOf\?\.builtin === true\}/.test(manage),
  'SkillManage.tsx 里没有按「=== true」传 builtin（truthy 判定会把 undefined 当成"非内置"以外的语义，易错）');

// 版本卡片里 promptTemplate 的 <pre> 必须还在（清单是新增信息，不是替换掉原文）
checkContains('5e 版本卡片仍保留 Prompt 原文', manage, 'v.promptTemplate');

// ------------------------------------------------------------
// 第三部分：文案纪律
// ------------------------------------------------------------
function codeLinesOnly(src) {
  return src
    .split('\n')
    .filter((line) => !/^\s*(\/\/|\*|\/\*)/.test(line))
    .join('\n');
}

const manageCode = codeLinesOnly(manage);
// 只校验了 front-matter 的文本格式，不能说成"规范已被平台认证"
checkTrue('6a 页面代码里不出现「校验通过」', !manageCode.includes('校验通过'),
  'SkillManage.tsx 的代码里出现了「校验通过」——只能说「清单已登记」');
checkTrue('6b 上传成功提示说「登记」', manageCode.includes('已上传并登记'),
  'SkillManage.tsx 的上传成功提示改动了或不再说「登记」');

const viewSource = codeLinesOnly(readFileSync(join(FRONTEND, 'src', 'components', 'SkillManifestView.tsx'), 'utf8'));
checkTrue('6c 组件代码行不出现「校验通过」', !viewSource.includes('校验通过'),
  'SkillManifestView.tsx 里出现了「校验通过」');

rmSync(dir, { recursive: true, force: true });

console.log('');
if (failures === 0) {
  console.log(`全部通过：${total} 条断言`);
  process.exitCode = 0;
} else {
  console.log(`失败 ${failures} / ${total} 条`);
  process.exitCode = 1;
}
