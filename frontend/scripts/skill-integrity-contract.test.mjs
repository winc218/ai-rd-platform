/**
 * P0-2「Skill 版本内容指纹」展示契约断言（无测试框架：esbuild 转译后直接跑）。
 *
 * 跑法：node frontend/scripts/skill-integrity-contract.test.mjs（任意 cwd 均可）
 * 退出码：0 = 全通过；1 = 有断言失败（process.exitCode，保证日志刷完再退出）
 *
 * 为什么要有这份脚本：后端已经能拦住"库里的正文被改"，但这一屏的失败方式**全都是"看起来对了"**——
 * 把 64 位哈希整串画出来也是"显示了信息"；把空值渲染成「内容指纹 」也是"没报错"；
 * 把 `builtin` 这种历史标记当基线显示成指纹，用户还以为受保护。这些结果用户都拿不到答案：
 * 这条版本到底有没有基线、基线是什么。所以断言不看源码字符串，看**真实 DOM 的可见文本**。
 *
 * 三个关键手法（沿用 skill-manifest-contract 的口径）：
 * 1. 剥掉 `title="..."` / `aria-label="..."` 属性再断言可见文本——否则组件只要把整串哈希挂进
 *    不可见属性就能"合规"，而用户依然看不见；本脚本额外对**未剥离的完整 markup** 也查一遍
 *    完整哈希，把"塞进属性里"这条路直接堵死。
 * 2. 还原 HTML 实体后再比对，否则 `&gt;` 之类会把正确渲染判成失败。
 * 3. 断言"不得含 `{`"与"不得含裸键名"：这是"接口对了但页面只显示一行原始 JSON / 一个字段名"的
 *    直接指纹。
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const REPO = join(FRONTEND, '..');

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
 * 2. 还原 HTML 实体（React 会转义），否则断言会假红。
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

/** 「算得出来但没有入口」的指纹：裸键名 / 对象字符串 / 裸 JSON，任何输入下都不许出现。 */
function checkNoRawPayload(name, html) {
  checkNotContains(`${name} 不得出现裸键名 templateSha256`, html, 'templateSha256');
  checkNotContains(`${name} 不得出现裸键名 sha256`, html, 'sha256');
  checkNotContains(`${name} 不得出现 [object Object]`, html, '[object Object]');
  checkNotContains(`${name} 不得出现裸 JSON（"{"）`, html, '{');
}

/** 文案纪律：我们只知道"当时算过一份哈希"，不等于内容被验证过。 */
function checkNoVerifiedWording(name, html) {
  checkNotContains(`${name} 不得说「校验通过」`, html, '校验通过');
  checkNotContains(`${name} 不得说「已校验」`, html, '已校验');
}

/**
 * 只保留"真的会执行"的代码行（剥掉 `//`、`/*`、javadoc 的 `* `、JSX 注释 `{/*`）。
 *
 * <p>为什么必须有这一步：源码文本断言最典型的假绿形态就是**把代码注释掉**——
 * `// vo.put("templateSha256", ...)` 里那个子串照样在文件里。本脚本对后端回吐字段做的是
 * 文本断言（见 F6 的说明），所以必须保证命中的是活代码，否则这条断言形同虚设。
 * 这一条是变异实验逼出来的：把 put 注释掉后 F6a 仍是绿的，加上本函数才变红。</p>
 */
function codeLinesOnly(src) {
  return src
    .split('\n')
    .filter((line) => !/^\s*(\/\/|\*|\/\*|\{\/\*)/.test(line))
    .join('\n');
}

// 产物目录放在 scripts/ 下（而不是系统临时目录）：这台机器上 os.tmpdir() 写不进去。
const dir = join(HERE, '.tmp-skill-fingerprint');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });

// ============================================================
// 第一部分：真实 DOM（renderToStaticMarkup 渲染展示层）
// ============================================================
const ssrEntry = join(dir, 'ssr-entry.tsx');
writeFileSync(ssrEntry, [
  "import React from 'react';",
  "import { renderToStaticMarkup } from 'react-dom/server';",
  "import { SkillFingerprint } from '../../src/components/SkillFingerprint';",
  'export function renderPrint(props) {',
  '  return renderToStaticMarkup(React.createElement(SkillFingerprint, props));',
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
  console.error('SSR 打包失败（SkillFingerprint 不存在或编译不过）：', e.message);
  process.exit(1);
}
const { renderPrint } = await import(pathToFileURL(ssrOut).href);

// 一份"真"的 64 位 hex 哈希：前 8 位可读，后面 56 位是用来被省略掉的。
const FULL_HASH = '3f9a1c7e' + 'a'.repeat(56);
const FULL_UPPER = '3F9A1C7E' + 'A'.repeat(56);

// ------------------------------------------------------------
// F1：有基线 → 只显示「前 8 位 + …」
//    红点：改成输出整串（页面变成一坨看不懂的字符）/ 去掉省略号（用户以为那是全部）/
//         顺手加上「校验通过」（替没发生的动作背书）。
// ------------------------------------------------------------
const htmlRecorded = renderPrint({ templateSha256: FULL_HASH });
const textRecorded = visibleText(htmlRecorded);

checkContains('F1a 有基线时可见文本含「内容指纹」', textRecorded, '内容指纹');
checkContains('F1b 有基线时显示前 8 位「3f9a1c7e」', textRecorded, '3f9a1c7e');
checkContains('F1c 有基线时带省略号「…」（说明后面还有）', textRecorded, '…');
checkNotContains('F1d 不得出现完整 64 位哈希（可见文本）', textRecorded, FULL_HASH);
checkNotContains('F1e 不得出现完整 64 位哈希（含 title/aria-label 的原始 markup）', htmlRecorded, FULL_HASH);
checkNotContains('F1f 不得出现整串哈希的尾部（省略号必须真的省掉了）', textRecorded, 'a'.repeat(56));
checkNotContains('F1g 有基线时不许说「校验通过」', textRecorded, '校验通过');
checkNotContains('F1h 有基线时不许说「一致」', textRecorded, '一致');
checkNotContains('F1i 有基线时不得用三个点代替省略号', textRecorded, '...');
checkNoVerifiedWording('F1j 有基线', textRecorded);
checkNoRawPayload('F1k 有基线', textRecorded);

// 大写哈希同样要截断（后端若改成大写输出，不能让整串漏出来）
const textUpper = visibleText(renderPrint({ templateSha256: FULL_UPPER }));
checkContains('F1l 大写哈希同样显示前 8 位', textUpper, '3F9A1C7E');
checkNotContains('F1m 大写哈希也不得整串出现', textUpper, FULL_UPPER);

// 带首尾空白（权限/粘贴链路常见）仍要认成基线，不能因为空格就降级成"未记录"
const textPadded = visibleText(renderPrint({ templateSha256: `  ${FULL_HASH}\n` }));
checkContains('F1n 首尾空白不影响识别基线', textPadded, '3f9a1c7e');

// ------------------------------------------------------------
// F2：未采集基线（null）→ 「内容指纹 未记录」
//    红点：写成「内容指纹 一致」或「校验通过」——用户会以为这条版本已被保护，
//    而这恰恰是"根本没有基线"的版本，改正文不会触发任何拦截。
// ------------------------------------------------------------
const textNull = visibleText(renderPrint({ templateSha256: null }));
checkContains('F2a null → 「内容指纹 未记录」', textNull, '内容指纹 未记录');
checkNotContains('F2b null 时不得说「一致」', textNull, '一致');
checkNoVerifiedWording('F2c null', textNull);
checkNoRawPayload('F2d null', textNull);

// undefined / 空串 / 不传 props：同一个口径（都是"没有基线"，不能出现"内容指纹 "后面空着）
for (const [label, props] of [
  ['F2e undefined', { templateSha256: undefined }],
  ['F2f 空串', { templateSha256: '' }],
  ['F2g 全空白', { templateSha256: '   ' }],
  ['F2h 不传 props', {}],
]) {
  const text = visibleText(renderPrint(props));
  checkContains(`${label} → 未记录`, text, '内容指纹 未记录');
  checkNoRawPayload(label, text);
}

// ------------------------------------------------------------
// F3：非 hex 的历史标记（种子里写过 "builtin"）→ 必须同样是「未记录」
//    红点：把"有值"当"有基线"。标记值不是哈希，也从来没被比对过，
//    画成指纹会让人误以为这条版本受校验保护。
// ------------------------------------------------------------
const textBuiltin = visibleText(renderPrint({ templateSha256: 'builtin' }));
checkContains('F3a "builtin" 标记 → 未记录', textBuiltin, '内容指纹 未记录');
checkNotContains('F3b 不得把标记值当指纹显示', textBuiltin, 'builtin');
checkNotContains('F3c 标记值下不得说「一致」', textBuiltin, '一致');
checkNoVerifiedWording('F3d builtin 标记', textBuiltin);
checkNoRawPayload('F3e builtin 标记', textBuiltin);

// 截断 / 拼错的 hex（长度不足 64）同样不能当基线：这种值永远匹配不上真哈希，
// 显示成指纹等于给一个假的"已记录"。
const textShortHex = visibleText(renderPrint({ templateSha256: '3f9a1c7e' }));
checkContains('F3f 只有 8 位的 hex → 未记录（长度不对不算基线）', textShortHex, '内容指纹 未记录');
const text65Hex = visibleText(renderPrint({ templateSha256: `0${FULL_HASH}` }));
checkContains('F3g 65 位 hex → 未记录', text65Hex, '内容指纹 未记录');

// 非字符串（后端字段形态变了）也不能崩，更不能把对象甩到屏幕上
const textObject = visibleText(renderPrint({ templateSha256: { hash: FULL_HASH } }));
checkContains('F3h 非字符串（对象）→ 未记录且不崩', textObject, '内容指纹 未记录');
checkNoRawPayload('F3i 非字符串（对象）', textObject);
checkNotContains('F3j 对象输入不得漏出整串哈希', textObject, FULL_HASH);

// ------------------------------------------------------------
// 第四种输入形态的兜底：极端串（含标签/花括号）也不许渲染出裸标记
// ------------------------------------------------------------
const textWeird = visibleText(renderPrint({ templateSha256: '<b>{sha256}</b>' }));
checkContains('F4a 含标签/花括号的脏值 → 未记录', textWeird, '内容指纹 未记录');
checkNoRawPayload('F4b 含标签/花括号的脏值', textWeird);

// F4 汇总：所有输入形态都不许出现裸键名 / [object Object] / 裸 JSON（上面每条已逐项断言，
// 这里对"全部样本"再横向扫一遍，防止将来新增分支时漏掉某个分支的清理）
const allSamples = [
  renderPrint({ templateSha256: FULL_HASH }),
  renderPrint({ templateSha256: FULL_UPPER }),
  renderPrint({ templateSha256: null }),
  renderPrint({ templateSha256: '' }),
  renderPrint({ templateSha256: 'builtin' }),
  renderPrint({ templateSha256: '3f9a1c7e' }),
  renderPrint({ templateSha256: { hash: FULL_HASH } }),
  renderPrint({ templateSha256: '<b>{sha256}</b>' }),
  renderPrint({}),
];
const allVisible = allSamples.map(visibleText).join('\n---\n');
checkNoRawPayload('F4c 全部样本横向汇总', allVisible);
checkTrue('F4d 全部样本都渲染出了「内容指纹」这一行', allSamples.every((h) => visibleText(h).includes('内容指纹')),
  '有样本没有渲染出「内容指纹」文案');

// ============================================================
// 第二部分：页面接线（组件再对，没接到版本卡片上等于没做）
// ============================================================
const managePath = join(FRONTEND, 'src', 'pages', 'SkillManage.tsx');
const manage = readFileSync(managePath, 'utf8');

checkTrue('F5a SkillManage 引入了 SkillFingerprint',
  /import\s*\{[^}]*SkillFingerprint[^}]*\}\s*from\s*'\.\.\/components\/SkillFingerprint'/.test(manage),
  'SkillManage.tsx 里没有从 ../components/SkillFingerprint 引入 SkillFingerprint');

checkTrue('F5b SkillManage 把 v.templateSha256 传给了 SkillFingerprint',
  /<SkillFingerprint[\s\S]{0,200}templateSha256=\{v\.templateSha256\}/.test(manage),
  'SkillManage.tsx 里没有把 v.templateSha256 传给 SkillFingerprint（页面会永远显示未记录）');

checkTrue('F5c 指纹行渲染在版本卡片内（紧跟 SkillManifestView 之后）',
  /<SkillManifestView[\s\S]{0,600}<SkillFingerprint/.test(manage),
  'SkillFingerprint 没有跟在版本卡片的 SkillManifestView 后面');

checkTrue('F5d 版本 state 的类型里声明了 templateSha256（否则 tsc 报错 / 字段拼错无人发现）',
  /templateSha256\?\s*:\s*string/.test(manage),
  'SkillManage.tsx 的版本类型里没有 templateSha256?: string');

// 页面代码（去掉注释行）不得出现"校验通过"——注释里解释"为什么不能说"是允许的
const manageCode = codeLinesOnly(manage);
checkTrue('F5e 页面代码里不出现「校验通过」', !manageCode.includes('校验通过'),
  'SkillManage.tsx 的代码里出现了「校验通过」——只能说「内容指纹 已记录 / 未记录」');

// ============================================================
// 第三部分：后端真的回吐了这个字段
// ============================================================
// 为什么这里是**文本断言**而不是行为断言：本脚本是前端脚本，跑不起来 Spring 容器
// （没有 DB、没有 Flyway、没有 DataInitializer 播种），起一个后端来验 `versionsOf` 的返回
// 等于把一次契约检查变成一次集成测试。而这一条要挡的失败模式非常具体且只有一种形态：
// **后端没回吐字段 → 前端永远拿 undefined → 页面永远显示「未记录」**。
// 这种"假绿"（组件测试全过、界面什么都不显示）只能靠在源码里确认那一行 put 存在来挡。
// 真正的行为验证在后端单测 SkillContentIntegrityTest / 装配校验 422 那一侧，各管一段。
const servicePath = join(REPO, 'backend', 'src', 'main', 'java', 'com', 'bank', 'aird', 'service', 'SkillService.java');
const service = readFileSync(servicePath, 'utf8');
// 必须先剥注释：`// vo.put("templateSha256", ...)` 这种"注释掉就以为做完了"的改法，
// 直接对原文做 includes 会假绿（变异实验实测过）。
const serviceCode = codeLinesOnly(service);
// 用 checkTrue 而不是 checkContains：失败时不要把整个 Java 文件吐进日志（噪音会淹没真正的红点）
checkTrue('F6a SkillService#versionsOf 回吐 templateSha256（活代码，非注释）',
  serviceCode.includes('vo.put("templateSha256"'),
  'SkillService.java 的活代码里没有 vo.put("templateSha256", ...)——前端会永远显示「未记录」');
checkTrue('F6b 回吐的是实体上的 templateSha256（不是别名字段）',
  /vo\.put\("templateSha256",\s*v\.getTemplateSha256\(\)\)/.test(serviceCode),
  'SkillService.java 里 templateSha256 的来源不是 v.getTemplateSha256()');

rmSync(dir, { recursive: true, force: true });

console.log('');
if (failures === 0) {
  console.log(`全部通过：${total} 条断言`);
  process.exitCode = 0;
} else {
  console.log(`失败 ${failures} / ${total} 条`);
  process.exitCode = 1;
}
