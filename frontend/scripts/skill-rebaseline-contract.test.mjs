/**
 * P0-2b「重建内容基线」文案契约（无测试框架：esbuild 转译后直接跑）。
 *
 * 跑法：node frontend/scripts/skill-rebaseline-contract.test.mjs
 * 退出码：0 = 全通过；1 = 有断言失败
 *
 * 为什么要有这份脚本：这个按钮是本系统里唯一一个"点一下就把当前库里的内容认定为合法"的动作。
 * 它最容易的三种错法，都是用眼睛看不出问题的：
 *   1. 只说"刷新指纹"，不说"装配期不再拦截它" → 管理员不知道自己解除了什么；
 *   2. 说"修复内容 / 校验通过" → 平台**并不判断正文对不对**，这句话是替系统许下它没做的承诺；
 *   3. 文案说"自动重算" → 那正好是 A4 明文禁止的行为（篡改会被重启洗白）。
 *
 * 所以断言分三类：必须出现的词、不许出现的词、以及"权限码与 V50 迁移逐字一致"。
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

function ok(name, cond, detail) {
  total += 1;
  if (cond) {
    console.log(`OK   ${name}`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  ${detail || ''}`);
  }
}

const dir = join(HERE, '.tmp-skill-rebaseline');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });

const entry = join(dir, 'entry.ts');
writeFileSync(entry, [
  "export * from '../../src/utils/skillRebaseline';",
].join('\n'), 'utf8');

const out = join(dir, 'copy.cjs');
try {
  await build({
    entryPoints: [entry], outfile: out, bundle: true, format: 'cjs',
    platform: 'node', logLevel: 'silent',
  });
} catch (e) {
  console.error('打包失败（utils/skillRebaseline.ts 不存在或编译不过）：', e.message);
  process.exit(1);
}

const m = await import(pathToFileURL(out).href);

// ---------- 一、权限码必须与迁移逐字一致 ----------
ok('权限码为 skill:rebaseline（与 V50 迁移一致）',
  m.REBASELINE_PERMISSION === 'skill:rebaseline',
  `实际：${m.REBASELINE_PERMISSION}`);

// ---------- 二、按钮文字只有一份 ----------
ok('按钮文字为「重建内容基线」', m.REBASELINE_BUTTON === '重建内容基线', `实际：${m.REBASELINE_BUTTON}`);
ok('页面里不手写第二份按钮文字（源码只从常量引用）', (() => {
  const src = readFileSync(join(FRONTEND, 'src/pages/SkillManage.tsx'), 'utf8');
  // 允许出现在 import 列表里；不允许作为 JSX 文本直接写死
  return !/>\s*重建内容基线\s*</.test(src);
})(), 'SkillManage.tsx 里出现了写死的「重建内容基线」JSX 文本');

// ---------- 三、必须说清后果：装配期不再拦截 ----------
const body = m.REBASELINE_CONFIRM_BODY || '';
ok('确认文案写明「当前库里的正文」将成为基线',
  body.includes('当前库里的正文'), `实际：${body}`);
ok('确认文案写明「装配期不再拦截它」（后果，不是"刷新指纹"）',
  body.includes('装配期不再拦截'), `实际：${body}`);
ok('确认文案写明「承认现在这份内容是对的」（前提：需先核对）',
  body.includes('承认') && body.includes('核对'), `实际：${body}`);
ok('确认文案写明会记审计', body.includes('审计'), `实际：${body}`);

// ---------- 四、不许出现"平台校验过内容"这类背书 ----------
for (const w of m.REBASELINE_FORBIDDEN_WORDS) {
  const inBody = body.includes(w);
  const inTooltip = (m.REBASELINE_TOOLTIP || '').includes(w);
  ok(`文案不含禁用词「${w}」（平台不判断正文对错）`, !inBody && !inTooltip,
    `确认文案=${inBody} 提示=${inTooltip}`);
}

// ---------- 五、回执能让人自己核对改的是哪一版 ----------
const done = m.rebaselineDoneCopy('4158120652d875e836ad0da9c447b388f9f6c9a152e595d1a6d3f08d159297ca',
  'b8ae6746413909eae4b34fee6762c749c3c88d470912ed2ed0ef997cb79fe7ad');
ok('成功回执含旧指纹短写（可核对改前是什么）', done.includes('41581206'), `实际：${done}`);
ok('成功回执含新指纹短写', done.includes('b8ae6746'), `实际：${done}`);
ok('成功回执不展示完整 64 位哈希（太长了，人眼比不了）',
  !/4158120652d875e836ad0da9c447b388/.test(done), `实际：${done}`);
ok('未变化时回执明确说"未做改动"',
  (m.REBASELINE_UNCHANGED_COPY || '').includes('未做改动'), `实际：${m.REBASELINE_UNCHANGED_COPY}`);

// ---------- 六、页面必须真的用权限点做门，而不是渲染后让接口 403 ----------
const pageSrc = readFileSync(join(FRONTEND, 'src/pages/SkillManage.tsx'), 'utf8');
ok('页面用 usePermission(REBASELINE_PERMISSION) 控制渲染',
  /usePermission\(\s*REBASELINE_PERMISSION\s*\)/.test(pageSrc), '未找到 usePermission(REBASELINE_PERMISSION)');
ok('重建动作绑定在 Popconfirm 的 onConfirm 上（显式二次确认）',
  /<Popconfirm[\s\S]{0,900}onConfirm=\{\(\)\s*=>\s*rebaseline\(/.test(pageSrc),
  '未找到 Popconfirm.onConfirm 绑定 rebaseline');
ok('按钮上没有 onClick 直连（防"一键就把内容合法化"）',
  !/onClick=\{\(\)\s*=>\s*rebaseline\(/.test(pageSrc),
  '按钮上出现了 onClick 直连 rebaseline，等于绕过了二次确认');

// ---------- 七、接口层存在对应调用 ----------
const apiSrc = readFileSync(join(FRONTEND, 'src/api/index.ts'), 'utf8');
ok('api 有 rebaselineVersion 且路径与后端一致',
  /rebaselineVersion:\s*\([^)]*\)\s*=>\s*client\.post\(`\/skills\/\$\{[^}]+\}\/versions\/\$\{[^}]+\}\/rebaseline`\)/.test(apiSrc),
  '未找到匹配的 rebaselineVersion 定义');

rmSync(dir, { recursive: true, force: true });

console.log('');
if (failures > 0) {
  console.log(`失败 ${failures} 条 / 共 ${total} 条`);
  process.exitCode = 1;
} else {
  console.log(`全部通过：${total} 条断言`);
  process.exitCode = 0;
}
