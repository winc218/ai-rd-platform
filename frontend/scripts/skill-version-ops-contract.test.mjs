/**
 * A7「版本运维」（换版 / 版本启停）文案与行为契约（无测试框架：esbuild 转译后直接跑）。
 *
 * 跑法：node frontend/scripts/skill-version-ops-contract.test.mjs
 * 退出码：0 = 全通过；1 = 有断言失败
 *
 * 为什么要有这份脚本：A7 的形态是「固定版本被停用 → 阻断，文案给出换版 / 恢复版本两个动作」。
 * 这条需求最容易的几种错法，用眼睛都看不出来：
 *   1. 状态直接显示库里原文 `(DISABLED)` —— 用户不知道这是"已停用"还是"出错了"；
 *   2. 停用默认版本来一句轻飘飘的"已停用" —— 下一个需求跑挂时没人把它和这次操作联系起来；
 *   3. 换版做成下拉框即时生效 —— A7 原文要求「换版需确认」，它改的是整条 Skill；
 *   4. 文案暗示"系统自动换到了最新版" —— 平台不做这种决定，那正是 A7 要废掉的行为。
 *
 * 所以断言分五类：常量一致性、状态可读性、后果必须被说清、动作必须真能点到（Popconfirm 绑定）、
 * 以及"不许替用户做决定"的禁用词。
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

const dir = join(HERE, '.tmp-skill-version-ops');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });

const entry = join(dir, 'entry.ts');
writeFileSync(entry, "export * from '../../src/utils/skillVersionOps';\n", 'utf8');

const out = join(dir, 'copy.cjs');
try {
  await build({
    entryPoints: [entry], outfile: out, bundle: true, format: 'cjs',
    platform: 'node', logLevel: 'silent',
  });
} catch (e) {
  console.error('打包失败（utils/skillVersionOps.ts 不存在或编译不过）：', e.message);
  process.exit(1);
}

const m = await import(pathToFileURL(out).href);
const pageSrc = readFileSync(join(FRONTEND, 'src/pages/SkillManage.tsx'), 'utf8');
const apiSrc = readFileSync(join(FRONTEND, 'src/api/index.ts'), 'utf8');

// ---------- 一、权限码必须与 V51 迁移逐字一致 ----------
ok('权限码为 skill:version-ops（与 V51 迁移一致）',
  m.VERSION_OPS_PERMISSION === 'skill:version-ops', `实际：${m.VERSION_OPS_PERMISSION}`);

// 迁移文件里必须真有这个权限码，否则前端永远 403
const migration = readFileSync(
  join(REPO, 'backend/src/main/resources/db/migration/V51__skill_version_ops_permission.sql'), 'utf8');
ok('V51 迁移里登记了同一个权限码', migration.includes("'skill:version-ops'"),
  'V51 迁移里找不到 skill:version-ops');

// ---------- 二、状态必须可读，不许把库里的英文原文丢给用户 ----------
ok('ENABLED 显示为「启用中」', m.versionStatusLabel('ENABLED') === '启用中',
  `实际：${m.versionStatusLabel('ENABLED')}`);
ok('DISABLED 显示为「已停用」', m.versionStatusLabel('DISABLED') === '已停用',
  `实际：${m.versionStatusLabel('DISABLED')}`);
ok('空状态显示为「未知状态」而不是空白', m.versionStatusLabel(null) === '未知状态',
  `实际：${m.versionStatusLabel(null)}`);
ok('未知取值不被伪装成已知状态（保留原始值并标记）',
  m.versionStatusLabel('SOMETHING_NEW').includes('SOMETHING_NEW'),
  `实际：${m.versionStatusLabel('SOMETHING_NEW')}`);
ok('页面不再把 v.status 直接拼进标题', !/（\$\{v\.status\}）/.test(pageSrc),
  'SkillManage.tsx 里还残留 `（${v.status}）` 这种英文原文直出');

// ---------- 三、停用默认版本：后果必须当场说清，且给出两条真出路 ----------
const warn = m.disabledDefaultWarnsNextRun('1.0.0');
ok('警告文案写明「下一个需求会停止」', warn.includes('下一个需求') && warn.includes('停止'),
  `实际：${warn}`);
ok('警告文案给出【换版】', warn.includes('换版'), `实际：${warn}`);
ok('警告文案给出【启用版本】（恢复的路，否则停用是单向门）', warn.includes('启用版本'),
  `实际：${warn}`);
ok('警告文案点名是哪个版本', warn.includes('1.0.0'), `实际：${warn}`);

// ---------- 四、换版：必须说清它影响的是整条 Skill，且是显式确认 ----------
const switchTitle = m.VERSION_SWITCH_CONFIRM_TITLE('2.0.0');
ok('换版确认标题带目标版本号', switchTitle.includes('2.0.0'), `实际：${switchTitle}`);
ok('换版确认文案说清影响范围是「整条 Skill」',
  m.VERSION_SWITCH_CONFIRM_BODY.includes('整条 Skill'), `实际：${m.VERSION_SWITCH_CONFIRM_BODY}`);
ok('换版确认文案说明已在跑的任务不受影响',
  m.VERSION_SWITCH_CONFIRM_BODY.includes('已经在跑'), `实际：${m.VERSION_SWITCH_CONFIRM_BODY}`);
ok('换版确认文案写明会记审计',
  m.VERSION_SWITCH_CONFIRM_BODY.includes('审计'), `实际：${m.VERSION_SWITCH_CONFIRM_BODY}`);
ok('换版成功回执含改前版本（能自己核对从哪换过来）',
  m.switchDoneCopy('1.0.0', '2.0.0').includes('v1.0.0'), `实际：${m.switchDoneCopy('1.0.0', '2.0.0')}`);

// ---------- 五、不许替用户做决定 ----------
const allCopy = [
  m.VERSION_DISABLE_CONFIRM_BODY,
  m.VERSION_ENABLE_CONFIRM_BODY,
  m.VERSION_SWITCH_CONFIRM_BODY,
  warn,
].join('\n');
for (const w of m.VERSION_OPS_FORBIDDEN_WORDS) {
  ok(`文案不含禁用词「${w}」（平台不自动换版/回退）`, !allCopy.includes(w), `命中：${w}`);
}

// ---------- 六、按钮名只有一份，页面不写死 ----------
ok('停用按钮名为「停用版本」', m.VERSION_DISABLE_BUTTON === '停用版本');
ok('启用按钮名为「启用版本」', m.VERSION_ENABLE_BUTTON === '启用版本');
ok('换版按钮名为「换版」', m.VERSION_SWITCH_BUTTON === '换版');
for (const [label, zh] of [[m.VERSION_DISABLE_BUTTON, '停用版本'],
  [m.VERSION_ENABLE_BUTTON, '启用版本'], [m.VERSION_SWITCH_BUTTON, '换版']]) {
  const re = new RegExp(`>\\s*${zh}\\s*<`);
  ok(`页面不写死「${zh}」JSX 文本（只从常量引用）`, !re.test(pageSrc),
    `SkillManage.tsx 里出现了写死的「${zh}」`);
}

// ---------- 七、动作必须真的能点到（绑定 + 权限门 + 禁用态） ----------
ok('页面用 usePermission(VERSION_OPS_PERMISSION) 控制渲染',
  /usePermission\(\s*VERSION_OPS_PERMISSION\s*\)/.test(pageSrc), '未找到 usePermission(VERSION_OPS_PERMISSION)');
ok('停用绑定在 Popconfirm.onConfirm（显式二次确认）',
  /<Popconfirm[\s\S]{0,1400}onConfirm=\{\(\)\s*=>\s*toggleVersion\(v,\s*false\)\}/.test(pageSrc),
  '未找到停用的 Popconfirm.onConfirm 绑定');
ok('启用绑定在 Popconfirm.onConfirm',
  /<Popconfirm[\s\S]{0,1400}onConfirm=\{\(\)\s*=>\s*toggleVersion\(v,\s*true\)\}/.test(pageSrc),
  '未找到启用的 Popconfirm.onConfirm 绑定');
ok('换版绑定在 Popconfirm.onConfirm（A7 要求「需确认」）',
  /<Popconfirm[\s\S]{0,1600}onConfirm=\{\(\)\s*=>\s*switchVersion\(v\)\}/.test(pageSrc),
  '未找到换版的 Popconfirm.onConfirm 绑定');
ok('换版没有用 onClick 直连（那等于绕过确认）',
  !/onClick=\{\(\)\s*=>\s*switchVersion\(/.test(pageSrc), '换版出现了 onClick 直连');
ok('已停用版本的换版按钮是禁用态（点了必然 409，不该让它可点）',
  /disabled=\{v\.status\s*!==\s*'ENABLED'\}/.test(pageSrc), '未找到换版按钮的 disabled 条件');
ok('停用默认版本的后果用 warning 而不是 success（必须让人读到）',
  /message\.warning\(\s*disabledDefaultWarnsNextRun/.test(pageSrc),
  '停用默认版本没有用 message.warning 提示后果');

// ---------- 八、追加版本：必须存在，且必须说清"还没生效" ----------
ok('追加版本按钮名为「上传新版本」（与"上传 Skill"区分开）',
  m.VERSION_ADD_BUTTON === '上传新版本', `实际：${m.VERSION_ADD_BUTTON}`);
const addDone = m.addVersionDoneCopy('1.1.0', '1.0.0');
ok('追加成功回执说明当前生效的仍是旧版本', addDone.includes('仍是') && addDone.includes('v1.0.0'),
  `实际：${addDone}`);
ok('追加成功回执给出【换版】这条路', addDone.includes('换版'), `实际：${addDone}`);
ok('追加成功回执点名新版本号', addDone.includes('v1.1.0'), `实际：${addDone}`);
ok('页面不写死「上传新版本」JSX 文本', !/>\s*上传新版本\s*</.test(pageSrc),
  'SkillManage.tsx 里出现了写死的「上传新版本」');
ok('页面有追加版本的入口（Upload + beforeUpload 绑定）',
  /beforeUpload=\{addVersionFile\}/.test(pageSrc), '未找到 beforeUpload=addVersionFile');
ok('追加版本入口带 data-testid（可在真机/脚本里定位）',
  /data-testid="skill-version-add"/.test(pageSrc), '未找到 data-testid="skill-version-add"');

// ---------- 九、接口路径必须与后端一致 ----------
ok('api 层有 setVersionStatus 且路径为 /skills/{id}/versions/{vid}/status',
  /setVersionStatus[\s\S]{0,120}versions\/\$\{versionId\}\/status/.test(apiSrc),
  '路径与后端 SkillController 不一致');
ok('api 层有 setDefaultVersion 且路径为 /skills/{id}/default-version',
  /setDefaultVersion[\s\S]{0,120}default-version/.test(apiSrc),
  '路径与后端 SkillController 不一致');
ok('api 层有 addVersion 且路径为 /skills/{id}/versions',
  /addVersion[\s\S]{0,160}skills\/\$\{id\}\/versions/.test(apiSrc),
  '路径与后端 SkillController 不一致（不能复用 POST /skills，那个对已存在编码一律 409）');

// ---------- 结果 ----------
console.log(`\n=== ${total - failures}/${total} 条通过 ===`);
rmSync(dir, { recursive: true, force: true });
if (failures > 0) {
  console.error(`失败 ${failures} 条`);
  process.exit(1);
}
process.exit(0);
