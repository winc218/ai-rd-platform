/**
 * 「Git 邮箱校验 · 自定义后缀白名单」前端契约（无测试框架，esbuild 转译后直接跑）。
 *
 * 跑法：node scripts/identity-domain-whitelist-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份断言：
 * 1) 后端会把整单 400 并指出「第几项」。前端若自己再算一套编号（0 基、或先过滤空行再编号），
 *    用户会看到前端说「第 3 项」、后端说「第 2 项」，然后怀疑保存是否生效。
 *    所以编号规则必须被锁住：1 基、按用户看到的顺序、空行也占一个号。
 * 2) 生效摘要有三种状态（未启用 / 启用有后缀 / 启用但空白名单），第三种是**配置错误**，
 *    绝不能被渲染成「全部放行」的样子。
 * 3) 后端写库失败时会返回「本次已生效、重启会回默认」。前端统一弹「保存失败」会让人以为
 *    没生效，于是什么都不做——直到某次重启后配置悄悄回到默认。这条 message 必须原样透出。
 * 4) 术语统一：这一档叫「启用邮箱后缀校验」，不叫「强校验」（强校验会让人以为平台在验证身份）。
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const SRC = join(FRONTEND, 'src', 'utils', 'identityDomainConfig.ts');
const EDITOR = join(FRONTEND, 'src', 'components', 'GitEmailDomainEditor.tsx');
const PAGE = join(FRONTEND, 'src', 'pages', 'CodeGenConfigPage.tsx');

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
function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不应含「${needle}」，实际 ${JSON.stringify(haystack)}`);
  }
}

// 临时目录放在脚本同级（系统临时目录在本机 EPERM）；跑完必删，连断言失败/抛错也要收掉。
const dir = join(HERE, '.tmp-identity-domain');
// 预清理：本机沙箱会给 fs.rm 套一层「安全删除」shim，可能 EPERM。清理只是卫生问题，
// 不该让一条断言都跑不起来，所以失败就跳过（后面的 mkdir 会自行覆盖旧内容）。
try {
  rmSync(dir, { recursive: true, force: true });
} catch (e) {
  console.warn(`（提示）临时目录预清理跳过：${e.message}`);
}
mkdirSync(dir, { recursive: true });
// exit 回调里清理临时目录；失败只提示、不抛——否则「清理没做成」会把退出码改成非判据的那个值，
// 让一条本来通过的契约看起来像测试失败（本机沙箱会拦 rm 的锁目录创建，实测过）。
process.on('exit', () => {
  try {
    rmSync(dir, { recursive: true, force: true });
  } catch (e) {
    console.warn(`（提示）临时目录未能自动清理：${dir}（${e.message}）`);
  }
});
const outfile = join(dir, 'identityDomainConfig.mjs');
try {
  await build({ entryPoints: [SRC], outfile, bundle: true, format: 'esm', platform: 'node', logLevel: 'silent' });
} catch (e) {
  console.error('esbuild 转译失败：', e.message);
  rmSync(dir, { recursive: true, force: true });
  process.exit(1);
}
const m = await import(pathToFileURL(outfile).href);

// ---------- 1. 归一化：去 @、转小写、去空白 ----------
check('去前导 @ 并转小写', m.normalizeDomainEntry('@ABC-Bank.com'), 'abc-bank.com');
check('两端空白也去掉', m.normalizeDomainEntry('  Mail.ABC-bank.COM  '), 'mail.abc-bank.com');
check('空串归一化为空串（交给校验层报「第 N 项为空」）', m.normalizeDomainEntry('   '), '');
check('null/undefined 不炸', m.normalizeDomainEntry(null), '');

// ---------- 2. 条目校验：1 基编号，与后端同一套 ----------
const bad = m.validateDomainEntries(['abc-bank.com', 'bad entry.com']);
check('含空格的条目整单不通过', bad.ok, false);
check('错误编号是 1 基', bad.errors[0].index, 2);
checkContains('错误消息带「第 2 项」', bad.errors[0].message, '第 2 项');
checkContains('错误消息点出原来的输入（便于定位）', bad.errors[0].message, 'bad entry.com');

const blank = m.validateDomainEntries(['abc-bank.com', '', 'x@y']);
check('空行也算一项（不许被跳过重编号）', blank.errors[0].index, 2);
checkContains('空行提示是「为空」', blank.errors[0].message, '第 2 项为空');
check('第 3 项同样被指出（不是只报第一个）', blank.errors.length, 2);
check('第 3 项编号正确', blank.errors[1].index, 3);

const dup = m.validateDomainEntries([' ABC-Bank.com ', 'abc-bank.com', '@abc-bank.com']);
check('三种写法是同一后缀，去重后只剩一条', dup.entries, ['abc-bank.com']);
check('去重后 ok', dup.ok, true);

check('单段内网后缀允许', m.validateDomainEntries(['local']).ok, true);
check('@ 归一化后合法', m.validateDomainEntries(['@abc-bank.com']).ok, true);
check('下划线不合法', m.validateDomainEntries(['abc_bank.com']).ok, false);
check('连字符不能在段首', m.validateDomainEntries(['-abc-bank.com']).ok, false);
check('空数组是合法的（表示「启用时不允许任何域」）', m.validateDomainEntries([]).ok, true);

// 元断言：正则真的能拦住东西，否则上面几条「合法」的断言等于没跑
checkTrue('元断言：校验器能把 abc_bank.com 判非法', !m.validateDomainEntries(['abc_bank.com']).ok, '校验器失效');

// ---------- 3. 来源标签 ----------
check('DB → 数据库', m.sourceLabel('DB'), '数据库');
check('YML_DEFAULT → 配置文件', m.sourceLabel('YML_DEFAULT'), '配置文件');
check('未知来源原样返回（不猜）', m.sourceLabel('SOMETHING_NEW'), 'SOMETHING_NEW');
check('来源缺失不渲染成空白', m.sourceLabel(undefined), '未知');

// ---------- 4. 生效摘要三态 ----------
const off = {
  enforceDomain: false,
  enforceDomainKey: 'app.git-identity.enforce-domain',
  allowedDomains: ['abc-bank.com'],
  allowedDomainsSource: 'YML_DEFAULT',
  loadedFromDb: false,
};
const onEmpty = { ...off, enforceDomain: true, allowedDomains: [], allowedDomainsSource: 'DB' };
const onTwo = { ...off, enforceDomain: true, allowedDomains: ['abc-bank.com', 'mail.abc-bank.com'], allowedDomainsSource: 'DB' };

const sOff = m.effectiveSummary(off);
checkContains('未启用：说「不校验邮箱域」', sOff, '未启用，不校验邮箱域');
checkNotContains('未启用：不许让人以为白名单在起作用', sOff, '允许后缀');
checkContains('未启用：来源照样要写出来', sOff, '来源：配置文件');

const sEmpty = m.effectiveSummary(onEmpty);
checkContains('启用 + 空白名单：说「任何邮箱域都会被拒绝」', sEmpty, '任何邮箱域都会被拒绝');
checkNotContains('启用 + 空白名单：不许说成「全部放行」', sEmpty, '全部放行');
checkContains('启用 + 空白名单：来源是本条的判据', sEmpty, '来源：数据库');

const sTwo = m.effectiveSummary(onTwo);
checkContains('启用 + 有后缀：写出条数', sTwo, '允许后缀 2 条');
checkContains('启用 + 有后缀：来源', sTwo, '来源：数据库');

checkContains('读取失败时如实说「未知」', m.effectiveSummary(null), '未知');

checkContains('补充说明点明后缀语义会命中子域', m.effectiveDetail(onTwo), 'mail.abc-bank.com');
checkContains('补充说明写明开关要改部署配置', m.effectiveDetail(off), '部署配置');
checkContains('补充说明带出配置键名', m.effectiveDetail(onTwo), 'app.git-identity.enforce-domain');

// ---------- 5. 保存提示 ----------
checkContains('保存成功：说清已生效', m.saveSuccessMessage(onTwo), '已保存并立即生效');
checkContains('保存成功：说清存到哪（来源）', m.saveSuccessMessage(onTwo), '数据库');
checkContains('开关关着时提示「白名单暂不参与校验」', m.saveSuccessMessage(off), '开关未启用');

// 写库失败：后端 message 必须原样透出（那句「本次已生效、重启会回默认」是运维的动作依据）
const dbFail = {
  response: {
    status: 500,
    data: { code: 500, message: 'Git 邮箱后缀白名单本次已生效、重启会回默认：写库失败（db down）。请检查数据库可用性后重试保存。' },
  },
};
checkContains('失败提示保留「本次已生效、重启会回默认」', m.saveFailureMessage(dbFail), '本次已生效、重启会回默认');
checkTrue('失败提示非空（无响应体时也要说人话）',
  (m.saveFailureMessage(undefined) || '').trim().length > 0, `实际 ${JSON.stringify(m.saveFailureMessage(undefined))}`);
checkTrue('元断言：失败提示确实会读后端 message（不是常量）',
  m.saveFailureMessage(dbFail) !== m.saveFailureMessage({ response: { data: { message: '别的错' } } }),
  '两种情况返回了同一句，说明没读后端 message');

// ---------- 6. 编辑器行 ----------
check('空白名单给一行空输入（不要一个没有输入框的空卡）', m.toEditorRows({ ...onEmpty }), ['']);
check('有后缀时逐条铺开', m.toEditorRows(onTwo), ['abc-bank.com', 'mail.abc-bank.com']);
check('未加载到时也给一行', m.toEditorRows(null), ['']);
check('开关关着 → 白名单未生效', m.isWhitelistInactive(off), true);
check('开关开着 → 生效', m.isWhitelistInactive(onTwo), false);

// ---------- 7. 元断言：页面/组件不许就地造文案 ----------
function stripComments(text) {
  return text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '');
}

const editorRaw = readFileSync(EDITOR, 'utf8');
const pageRaw = readFileSync(PAGE, 'utf8');
checkTrue('元断言：读到编辑器组件（内容非空）', editorRaw.length > 500, `读到 ${editorRaw.length} 字符`);
checkTrue('元断言：读到配置页（内容非空）', pageRaw.length > 500, `读到 ${pageRaw.length} 字符`);
const editor = stripComments(editorRaw);
const page = stripComments(pageRaw);

checkNotContains('编辑器不自造「当前生效」摘要（必须来自 util）', editor, '当前生效');
checkNotContains('编辑器不自造「第 N 项」错误文案（必须来自 util）', editor, '项为空');
checkContains('编辑器用统一术语「启用邮箱后缀校验」', editor, '启用邮箱后缀校验');
checkNotContains('编辑器不再出现「强校验」这个会误导读者的说法', editor, '强校验');
checkContains('编辑器调用可写接口 updateIdentityConfig', editor, 'updateIdentityConfig(');
checkContains('编辑器保存失败走 saveFailureMessage（不吞后端 message）', editor, 'saveFailureMessage(');
checkContains('编辑器保存成功走 saveSuccessMessage', editor, 'saveSuccessMessage(');
checkContains('编辑器把开关标成只读（部署配置）', editor, 'disabled');
checkContains('配置页挂上了可编辑区块', page, '<GitEmailDomainEditor');

// 逆向元断言：上面的否定断言要真能抓住旧写法
checkTrue('元断言：能抓住「强校验」这种旧说法', '邮箱域强校验'.includes('强校验'), '子串检查失效');
checkTrue('元断言：「当前生效」扫描能抓住硬编码摘要',
  '当前生效：未启用'.includes('当前生效'), '子串检查失效');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
