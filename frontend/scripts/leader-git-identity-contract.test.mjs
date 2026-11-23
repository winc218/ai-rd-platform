/**
 * 牵头人「Git 身份」展示契约断言（无测试框架，用 esbuild 转译后直接跑）。
 *
 * 跑法：node scripts/leader-git-identity-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份断言：
 * 1) `RepoDetail.tsx` 曾经写过 `<GitVerifiedTag ok={true} />` —— 绿色「Git 身份已维护」，
 *    触发条件只是「这一行有 leaderId」，而当时的 `RepoLeaderVO` 连 gitName/gitEmail
 *    都没有返回。**凭空结论**比不显示更坏：不显示时人知道「不知道」，绿了之后人以为「核对过」。
 * 2) 绿色在本仓语义里是「平台已核实过这件事」。`OK` 这一档平台只核对了**配置**
 *    （邮箱域在白名单内 + 标记已验证），没核对提交人是谁，所以它不能是绿色。
 * 3) 未知档位必须显示「未知状态」而不是空白——空白会被读成「没问题」。
 *
 * 断言锁的是这三条口径，不是配色偏好。
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const SRC = join(FRONTEND, 'src', 'utils', 'leaderGitIdentity.ts');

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

// 临时目录放在脚本同级（系统临时目录在本机 EPERM）。跑完必删——否则每跑一次就攒一个
// `.tmp-leader-git`，虽然被 gitignore 挡着不会入库，但会一直堆在开发者的工作区里。
const dir = join(HERE, '.tmp-leader-git');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
// 无论从哪条路径退出（正常结束 / 断言失败 / 中途抛错）都把临时目录收掉。
// `exit` 回调里只能用同步 API，rmSync 正好是同步的。
process.on('exit', () => rmSync(dir, { recursive: true, force: true }));
const outfile = join(dir, 'leaderGitIdentity.mjs');
try {
  await build({ entryPoints: [SRC], outfile, bundle: true, format: 'esm', platform: 'node', logLevel: 'silent' });
} catch (e) {
  console.error('esbuild 转译失败：', e.message);
  rmSync(dir, { recursive: true, force: true });
  process.exit(1);
}
const m = await import(pathToFileURL(outfile).href);

// ---------- 1. 四个档位都有 label / tone / tooltip ----------
const STATES = ['NOT_MAINTAINED', 'DOMAIN_NOT_ALLOWED', 'EMAIL_UNVERIFIED', 'OK'];

for (const state of STATES) {
  const view = m.leaderGitIdentityOf({ state });
  checkTrue(`${state} 有 label`, typeof view.label === 'string' && view.label.length > 0,
    `实际 ${JSON.stringify(view.label)}`);
  checkTrue(`${state} 有 tooltip`, typeof view.tooltip === 'string' && view.tooltip.length > 0,
    `实际 ${JSON.stringify(view.tooltip)}`);
  checkTrue(`${state} 的 tone 在允许集合内`, ['neutral', 'danger', 'warning'].includes(view.tone),
    `实际 ${JSON.stringify(view.tone)}`);
}

// ---------- 1b. DOMAIN_NOT_ALLOWED 的映射必须保留（哪怕后端默认不再产出它） ----------
// v1.3 起 `app.git-identity.enforce-domain` 默认关闭，后端在该开关关闭时**不会**产出
// DOMAIN_NOT_ALLOWED（历史「域不合规」的用户会回到 OK）。这个映射因此看起来像死代码——
// 但开关一开它就要用，删掉会让「域校验开启」这条路径在界面上变成空白标签。
// 断言锁的是「别顺手删」这件事，不是配色偏好。
const domainView = m.leaderGitIdentityOf({ state: 'DOMAIN_NOT_ALLOWED' });
checkTrue('DOMAIN_NOT_ALLOWED 的 label 仍保留（开关关闭时后端不产出，开启时要用）',
  typeof domainView.label === 'string' && domainView.label.length > 0, `实际 ${JSON.stringify(domainView.label)}`);
checkContains('DOMAIN_NOT_ALLOWED 的文案仍指向「邮箱域/白名单」',
  domainView.label + domainView.tooltip, '白名单');
check('DOMAIN_NOT_ALLOWED 仍是橙（warning，不是绿也不是红）', domainView.tone, 'warning');

// ---------- 2. 一个绿色都不许有 ----------
// 绿色 = 平台核实过；这里核对的只是「配置填对了没有」。
total += 1;
const greenTones = STATES.map((s) => m.leaderGitIdentityOf({ state: s }).tone)
  .filter((t) => ['success', 'green'].includes(t));
if (greenTones.length === 0) {
  console.log('OK   四个档位没有任何 success/green（绿色只留给平台确实核实过的事）');
} else {
  failures += 1;
  console.log(`FAIL 这些档位用了通过色：${JSON.stringify(greenTones)}`);
}

check('OK 档用中性灰（平台只校验配置，不验证提交人身份）', m.leaderGitToneOf('OK'), 'neutral');
check('NOT_MAINTAINED 用红', m.leaderGitToneOf('NOT_MAINTAINED'), 'danger');
check('DOMAIN_NOT_ALLOWED 用橙', m.leaderGitToneOf('DOMAIN_NOT_ALLOWED'), 'warning');
check('EMAIL_UNVERIFIED 用橙', m.leaderGitToneOf('EMAIL_UNVERIFIED'), 'warning');

// 未配色的“知识型”断言：OK 的提示必须自己说清「不验证提交人身份」
checkContains('OK 的 tooltip 写明不验证提交人身份',
  m.leaderGitIdentityOf({ state: 'OK' }).tooltip, '不验证提交人身份');
// 其余三档的 tooltip 必须可操作（写出下一步去哪做）
for (const state of ['NOT_MAINTAINED', 'DOMAIN_NOT_ALLOWED', 'EMAIL_UNVERIFIED']) {
  checkContains(`${state} 的 tooltip 指出下一步（用户管理）`,
    m.leaderGitIdentityOf({ state }).tooltip, '用户管理');
}

// ---------- 3. 未知档位：显示「未知状态」，不许空白 ----------
const unknown = m.leaderGitIdentityOf({ state: 'SOME_FUTURE_STATE' });
check('未知档位 label = 未知状态', unknown.label, '未知状态');
check('未知档位 tone = neutral（保底中性，不红也不绿）', unknown.tone, 'neutral');
checkTrue('未知档位 tooltip 非空', unknown.tooltip.length > 0, `实际 ${JSON.stringify(unknown.tooltip)}`);
checkContains('未知档位 tooltip 带上后端返回的原始状态值（便于排查）', unknown.tooltip, 'SOME_FUTURE_STATE');

// 连 state 都没有（老接口/字段缺失）时也不许空白
const missing = m.leaderGitIdentityOf(undefined);
check('缺 git 对象时 label = 未知状态', missing.label, '未知状态');
check('缺 git 对象时 tone = neutral', missing.tone, 'neutral');
checkTrue('缺 git 对象时 tooltip 非空', missing.tooltip.length > 0, `实际 ${JSON.stringify(missing.tooltip)}`);
check('null 入参与 undefined 同结果', m.leaderGitIdentityOf(null).label, missing.label);

// ---------- 4. 文案优先取后端（同一语义不许两处各写一套） ----------
const fromBackend = m.leaderGitIdentityOf({
  state: 'DOMAIN_NOT_ALLOWED',
  stateLabel: '后端给的标签',
  hint: '后端给的提示',
});
check('label 优先使用后端 stateLabel', fromBackend.label, '后端给的标签');
check('tooltip 优先使用后端 hint', fromBackend.tooltip, '后端给的提示');
// 但配色仍由前端 state 决定（后端不返回颜色，颜色是本仓的语义纪律）
check('配色仍由前端 state 决定', fromBackend.tone, 'warning');

// 后端字段为空时回退到本地兜底，不得渲染成空白
const emptyBackend = m.leaderGitIdentityOf({ state: 'OK', stateLabel: '', hint: '   ' });
checkTrue('后端 label 为空时回退兜底', emptyBackend.label.length > 0, `实际 ${JSON.stringify(emptyBackend.label)}`);
checkTrue('后端 hint 为空白时回退兜底', emptyBackend.tooltip.trim().length > 0,
  `实际 ${JSON.stringify(emptyBackend.tooltip)}`);

// ---------- 5. tag color 映射里没有绿色 ----------
total += 1;
const colors = ['neutral', 'danger', 'warning'].map((t) => m.leaderGitTagColor(t));
if (!colors.includes('green') && !colors.includes('success')) {
  console.log(`OK   leaderGitTagColor 不产出绿色（${JSON.stringify(colors)}）`);
} else {
  failures += 1;
  console.log(`FAIL leaderGitTagColor 产出了绿色：${JSON.stringify(colors)}`);
}

// ---------- 6. 元断言：页面不许就地推断 ----------
// 只锁 util 是锁不住的：下一轮有人在页面里写 `<Tag color="green">{r.git?.maintained ? ...}`，
// 上面 1~5 组全绿而界面又撒谎了。所以扫真实文件内容。
// 去注释后扫描（与 identity-claim-contract 同一手法）：注释里必须允许写清「为什么删掉硬编码」，
// 否则等于逼下一个人别解释原因。
function stripComments(text) {
  return text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '');
}

const surfaces = [
  ['pages/RepoDetail.tsx', join(FRONTEND, 'src', 'pages', 'RepoDetail.tsx')],
  ['utils/leaderGitIdentity.ts', SRC],
];

const contents = new Map();
for (const [label, path] of surfaces) {
  let raw = '';
  try {
    raw = readFileSync(path, 'utf8');
  } catch (e) {
    raw = '';
  }
  // 元断言：读到内容才算数，路径写错必须判失败而不是静默通过
  checkTrue(`扫描到 ${label}（元断言：内容非空）`, raw.length > 200, `读到 ${raw.length} 字符，路径 ${path}`);
  contents.set(label, stripComments(raw));
}

const detail = contents.get('pages/RepoDetail.tsx') || '';

checkNotContains('RepoDetail 不含硬编码 ok={true}', detail, 'ok={true}');
checkNotContains('RepoDetail 不含 GitVerifiedTag 调用（已被 leaderGitIdentity 取代）', detail, '<GitVerifiedTag');
checkTrue('RepoDetail 的 Git 身份列经 leaderGitIdentityOf 渲染', detail.includes('leaderGitIdentityOf('),
  '页面没有调用 leaderGitIdentityOf，可能又在自己判断');
checkTrue('RepoDetail 不直接按 git.state 做三元/switch 判断（配色由 util 决定）',
  !/git\?\.\s*state\s*[=?]/.test(detail) && !/r\.git\.state\s*[=?]/.test(detail),
  '出现 `git.state ?` 这类就地推断');

// 精确截取「Git 身份」那一列的定义（到下一个列标题为止），只在这一小段里查绿色，
// 免得把页面上别的（合法的）绿色标签误判成本列的问题。
const GIT_COLUMN = /title:\s*'Git 身份'([\s\S]*?)(?=title:)/;
const gitColumnMatch = detail.match(GIT_COLUMN);
checkTrue('元断言：能定位到「Git 身份」列定义', !!gitColumnMatch, '没找到 title: \'Git 身份\'，下面的列内断言会失去意义');
const gitColumn = gitColumnMatch ? gitColumnMatch[1] : '';
checkTrue('「Git 身份」列确实走 leaderGitIdentityOf', gitColumn.includes('leaderGitIdentityOf('),
  `列定义：${JSON.stringify(gitColumn.slice(0, 200))}`);
checkNotContains('「Git 身份」列不含绿色', gitColumn, 'green');

// 逆向元断言：上面的正则要真能抓住旧写法，否则等于没跑
checkTrue('元断言：能抓住 <GitVerifiedTag ok={true} /> 这种旧写法',
  /<GitVerifiedTag/.test('<GitVerifiedTag ok={true} />'), '正则失效');
checkTrue('元断言：列内绿色扫描能抓住旧写法',
  GIT_COLUMN.test("title: 'Git 身份', render: () => <Tag color=\"green\">ok</Tag>, title: 'x'")
  && /green/.test("title: 'Git 身份', render: () => <Tag color=\"green\">ok</Tag>, title: 'x'"),
  '正则失效，列内绿色扫描等于没跑');

// util 自己也不许出现绿色字面量
const util = contents.get('utils/leaderGitIdentity.ts') || '';
checkTrue('leaderGitIdentity.ts 里没有向 Tag 传绿色（映射表内不含 green 取值）',
  !/return\s*['"]green['"]/.test(util) && !/:\s*['"]green['"]/.test(util),
  'util 里出现了 green 字面量');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
