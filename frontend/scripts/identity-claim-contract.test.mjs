/**
 * 提交身份「自述 vs 已验证」文案契约断言（无测试框架，用 esbuild 转译后直接跑）。
 *
 * 跑法：node scripts/identity-claim-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份断言：`OK` 这一档证明的只是 `git commit --author` 里那个字符串
 * 写得跟登记的牵头人一样。author 是提交者本地随便填的，`git commit --author="任何人 <任意邮箱>"`
 * 一条命令就能伪造。所以它证明「他会打字」，不证明「平台验证过他」。
 *
 * 一旦这里退回绿色 + 对勾 + 「一致」，审计视角就会读成「平台已验证过这个人」——
 * 这比不校验更危险：不校验时人知道不能依赖它，校验后反而让人以为验过了。
 * 断言锁的是这条口径，不是配色偏好。
 */
import { build } from 'esbuild';
import { mkdirSync, readFileSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const OUT = join(FRONTEND, 'src', 'utils', 'identityClaim.ts');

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
function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不应含「${needle}」，实际 ${JSON.stringify(haystack)}`);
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

const dir = join(HERE, '.tmp-identity-claim');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
const outfile = join(dir, 'identityClaim.mjs');
try {
  await build({ entryPoints: [OUT], outfile, bundle: true, format: 'esm', logLevel: 'silent' });
} catch (e) {
  console.error('esbuild 转译失败：', e.message);
  process.exit(1);
}
const m = await import(pathToFileURL(outfile).href);

// ---------- 1. OK 档：不许出现「已验证」的语义 ----------
const okLabel = m.identityClaimLabel('OK');
// 禁止的是「光秃秃的一致」——那两个字单独出现时，读者会默认有一次核对动作发生过。
// 「自述一致」可以：主语「自述」把证明力限定死了。（断言写成「不许含一致」会把
// Chief 明确要的那句话也判失败，那是断言写歪了，不是实现错了。）
checkTrue('OK 文案不能只是「一致」两个字', okLabel !== '一致', `实际 ${JSON.stringify(okLabel)}`);
checkContains('OK 文案点明是「自述」', okLabel, '自述');
checkNotContains('OK 文案不含「已验证」', okLabel, '已验证');
checkNotContains('OK 文案不含「校验通过」', okLabel, '校验通过');
// 比 `!== '一致'` 更彻底的一条：每次出现「一致」，前面两个字必须是「自述」。
// 于是「作者自述一致」算过，而「身份校验一致」「已核实一致」「一致」都会挂。
// 一票否决的是「光秃秃的一致」——那两个字单独出现时，读者会默认有一次核对动作发生过。
const BARE_CONSISTENT = /(?<!自述)一致/;
checkTrue('OK 文案里每次「一致」都紧跟在「自述」后面', !BARE_CONSISTENT.test(okLabel),
  `实际 ${JSON.stringify(okLabel)}`);
// 元断言：这条正则得真能抓住「光秃秃的一致」，否则上面那条恒真
checkTrue('元断言：/…一致/ 能抓住「身份校验一致」这类写法', BARE_CONSISTENT.test('身份校验一致'),
  '正则失效');

// OK 档的视觉必须是中性：绿 = 平台核实过，这里不是
const okTone = m.identityClaimTone('OK');
check('OK 档 tone 不能是 green', okTone, 'neutral');
// 「success」是很多主题里绿色的别名；把它们也一并钉住，否则换个主题名就绕过去了
checkTrue('OK 档 tone 也不能是 success / green 之类的「通过色」',
  !['success', 'green', 'OK', 'ok'].includes(okTone), `实际 ${JSON.stringify(okTone)}`);
checkTrue('OK 档不带对勾图标', m.identityClaimIcon('OK') === null, `实际 ${JSON.stringify(m.identityClaimIcon('OK'))}`);

// ---------- 2. MISMATCH 是真结论：查出来不对，绿色之外的红要保留 ----------
check('MISMATCH 保持 red（真结论）', m.identityClaimTone('MISMATCH'), 'danger');
checkContains('MISMATCH 文案点明不一致', m.identityClaimLabel('MISMATCH'), '不一致');
checkTrue('MISMATCH 带图标', m.identityClaimIcon('MISMATCH') !== null);

// MISMATCH 必须跟 OK 一样带「自述」，两档的可信度本来就是同一个级别的。
// 只让 OK 带「自述」，读者会以为「不一致」是平台核验出来的结论——恰恰相反，
// 它跟 OK 一样只是拿 author 字段跟登记值做字符串比对，只是结果不好看。
// 缺了这条，下一轮改文案时又会只改一半。
const mismatchLabel = m.identityClaimLabel('MISMATCH');
checkContains('MISMATCH 文案也必须点明是「自述」（与 OK 档同一可信度级别）', mismatchLabel, '自述');
checkTrue('MISMATCH 不许退回成「作者不一致」（不带自述的那版）',
  mismatchLabel !== '作者不一致', `实际 ${JSON.stringify(mismatchLabel)}`);
// OK / MISMATCH 两档措辞的「自述」口径必须对称：都有，或都没有，不许一档带一档不带
check('OK 与 MISMATCH 两档都带「自述」', [okLabel.includes('自述'), mismatchLabel.includes('自述')], [true, true]);

// ---------- 3. 其余档位语义不变 ----------
check('NOT_MAINTAINED tone', m.identityClaimTone('NOT_MAINTAINED'), 'neutral');
check('CREDENTIAL_MISSING tone', m.identityClaimTone('CREDENTIAL_MISSING'), 'warning');
check('CREDENTIAL_INVALID tone', m.identityClaimTone('CREDENTIAL_INVALID'), 'warning');
check('未知值兜底 tone', m.identityClaimTone('SOMETHING_NEW'), 'neutral');
check('空值文案', m.identityClaimLabel(null), '未校验');

// ---------- 4. 面板标题不许暗示存在一次真实验证 ----------
const heading = m.IDENTITY_CLAIM_HEADING;
checkNotContains('面板标题不含「身份一致性」（标题本身在暗示一个不存在的验证）', heading, '身份一致性');
checkContains('面板标题点明是作者自述', heading, '作者自述');

// 提示语要说清「能证明什么/不能证明什么」
const note = m.IDENTITY_SELF_DECLARED_NOTE;
checkContains('提示语说明 author 可本地随意填写', note, '本地');
checkContains('提示语说明这不是身份验证', note, '不证明');

// ---------- 5. 绿色语义唯一：只有「平台核实过」才 green ----------
// 除 OK 之外的任何档位都不许是 green（OK 自己也不能是）
const allResults = ['OK', 'MISMATCH', 'NOT_MAINTAINED', 'CREDENTIAL_MISSING', 'CREDENTIAL_INVALID', null, 'UNKNOWN'];
total += 1;
const greenOnes = allResults.filter((r) => m.identityClaimTone(r) === 'green');
if (greenOnes.length === 0) {
  console.log('OK   没有任何身份档位用绿色（绿色只留给平台确实核实过的事）');
} else {
  failures += 1;
  console.log(`FAIL 这些档位用了绿色：${JSON.stringify(greenOnes)}`);
}

// ---------- 6. 三态映射：null 不得渲染成 MISMATCH ----------
// 后端 `identityMatched=null` 的真实含义是「无法校验」（牵头人未解析 / 用户不存在 / 未配 gitEmail），
// 而 `false` 是「校验过了，不一致」。这两件事方向完全不同，界面上必须长得不一样。
// 曾经的写法 `identityMatched ? 'OK' : 'MISMATCH'` 会把 null 压成 MISMATCH ——
// 从「灰的、看不清」恶化成「红的、指名道姓说他不一致」，比原来更糟。
check('true → OK', m.identityResultOf(true), 'OK');
check('false → MISMATCH', m.identityResultOf(false), 'MISMATCH');
check('null → null（走「未校验」兜底，不得压成 MISMATCH）', m.identityResultOf(null), null);
check('undefined → null', m.identityResultOf(undefined), null);
total += 1;
if (m.identityClaimLabel(m.identityResultOf(null)) !== m.identityClaimLabel('MISMATCH')) {
  console.log('OK   null 与 false 渲染出的文案不同（没有合并成同一种）');
} else {
  failures += 1;
  console.log('FAIL null 与 false 渲染出同一个文案，一个值承担了两种含义');
}
check('null 的 tone 是中性而不是 danger', m.identityClaimTone(m.identityResultOf(null)), 'neutral');

// ---------- 7. 防分叉：其他面不许有第二份标签映射 ----------
// 这个仓反复栽在同一件事上：同一个语义在两处定义，改了一处、另一处还在说旧话。
// 上面 1~6 组只锁住 `identityClaim.ts` 自己，锁不住「有人在别处又抄了一份」。
// 所以这一组扫真实文件内容——**并且先确认扫描确实读到了内容**，
// 否则路径写错就会变成恒真的空断言（这种测试比没有测试更坏，它给假置信）。
const SURFACES = [
  ['api/identity.ts', join(FRONTEND, 'src', 'api', 'identity.ts')],
  ['components/IdentityMatchTag.tsx', join(FRONTEND, 'src', 'components', 'IdentityMatchTag.tsx')],
  ['pages/detail/GitLabVerifyPanel.tsx', join(FRONTEND, 'src', 'pages', 'detail', 'GitLabVerifyPanel.tsx')],
];

/** 引号包住的独立「一致」字面量：'一致'、"一致"，以及 `OK: '一致'` 这种映射值。 */
const BARE_CONSISTENT_LITERAL = /(['"`])一致\1/;

/**
 * 去掉注释后再扫描。
 *
 * <p>为什么必须去注释：本轮恰恰在 `api/identity.ts` 里留了一段注释，说明「原来的
 * 标签映射为什么被删掉而不是派生」，里面自然会引到那个标识符和那句旧文案。
 * 如果连注释一起判失败，等于逼下一个人「不要写清楚原因」——那比不分叉更糟。</p>
 *
 * <p>只处理块注释（含 JSX 的 `{/* … *\/}`）与整行 `//` 注释：
 * 这两份文件里没有「字符串里含 `//`」的写法，不值得为它引一个 parser。</p>
 */
function stripComments(text) {
  return text
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/^\s*\/\/.*$/gm, '');
}

/** 报错时只贴命中的那一小段，不要把整个文件打到终端里。 */
function checkNoRegex(name, text, regex, why) {
  total += 1;
  const hit = text.match(regex);
  if (!hit) {
    console.log(`OK   ${name}`);
  } else {
    failures += 1;
    const snippet = text.slice(Math.max(0, hit.index - 30), hit.index + 60).replace(/\s+/g, ' ');
    console.log(`FAIL ${name}  ${why || ''} 命中：…${snippet}…`);
  }
}

const contents = new Map();
for (const [label, path] of SURFACES) {
  let raw = '';
  try {
    raw = readFileSync(path, 'utf8');
  } catch (e) {
    raw = '';
  }
  // 元断言：读到内容了才算数。文件不存在/路径写错必须判失败，不能静默通过。
  checkTrue(`扫描到 ${label}（元断言：内容非空，避免路径写错导致恒真）`, raw.length > 200,
    `读到 ${raw.length} 字符，路径 ${path}`);
  contents.set(label, stripComments(raw));
}

for (const [label, code] of contents) {
  checkNoRegex(`${label} 不含独立的「一致」字面量（第二份真值来源）`, code,
    BARE_CONSISTENT_LITERAL, '文案必须来自 utils/identityClaim.ts，不许在此另立一份');
  checkNoRegex(`${label} 不再出现 IDENTITY_CHECK_LABEL（该导出已删除，不许复活）`, code,
    /IDENTITY_CHECK_LABEL/, '第二份真值来源');
}

// AC-12：回查面板的措辞落点
const panel = contents.get('pages/detail/GitLabVerifyPanel.tsx') || '';
checkNoRegex('回查面板不再写「身份一致性」', panel, /身份一致性/, '标题在暗示一次没发生过的核验');
checkContains('回查面板写「提交作者：」', panel, '提交作者：');
checkContains('回查面板表格列写「作者（自述）」', panel, '作者（自述）');
checkTrue('回查面板的 identityMatched 必须经 identityResultOf 转义（不得三元压平三态）',
  panel.includes('identityResultOf(') && !/identityMatched\s*\?/.test(panel),
  '出现 `identityMatched ?` 这类两态压平写法');

// 元断言反向验证：正则本身要能抓住旧写法，否则上面几条是空转
checkTrue('元断言：BARE_CONSISTENT_LITERAL 能抓住旧写法（OK 映射到光秃秃的一致）',
  BARE_CONSISTENT_LITERAL.test("const L = { OK: '" + '一致' + "' };"),
  '正则失效，上面的扫描等于没跑');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
