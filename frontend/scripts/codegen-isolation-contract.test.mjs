/**
 * 代码产物按个人隔离（V52）的契约。
 *
 * 跑法：node frontend/scripts/codegen-isolation-contract.test.mjs
 * 退出码：0 = 全通过；1 = 有断言失败
 *
 * 为什么要有这份脚本：隔离最容易的三种"看起来做了其实没做"：
 *   1. 接口默认返回全部，只在前端过滤 → 换个客户端就能看到别人的；
 *   2. 页面不告诉用户"你只看得到自己的" → 少了几条任务被当成数据丢失；
 *   3. 管理员一键看全部但没走权限 → "谁看了全部"在权限页里查不到。
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const REPO = join(FRONTEND, '..');

let failures = 0;
let total = 0;
function ok(name, cond, detail) {
  total += 1;
  if (cond) console.log(`OK   ${name}`);
  else { failures += 1; console.log(`FAIL ${name}  ${detail || ''}`); }
}

const apiSrc = readFileSync(join(FRONTEND, 'src/api/codeGen.ts'), 'utf8');
const panelSrc = readFileSync(join(FRONTEND, 'src/pages/detail/CodeGenModePanel.tsx'), 'utf8');
const migration = readFileSync(
  join(REPO, 'backend/src/main/resources/db/migration/V52__code_gen_task_owner.sql'), 'utf8');

// ---------- 一、接口层默认必须是 mine ----------
ok('tasksOfRequirement 的 scope 默认值是 mine',
  /tasksOfRequirement:\s*\([^)]*scope[^)]*=\s*'mine'/.test(apiSrc),
  '默认值不是 mine：不传 scope 就会拿到全部产物');
ok('调用时把 scope 作为查询参数传给后端',
  /params:\s*\{\s*scope\s*\}/.test(apiSrc),
  'scope 没有传给后端，等于前端过滤——换个客户端就能拿到别人的');

// ---------- 二、迁移必须真的登记了数据列与权限点 ----------
ok('V52 加了 owner_id 列', /ADD COLUMN owner_id/.test(migration));
ok('V52 加了 owner_name 列', /ADD COLUMN owner_name/.test(migration));
ok('V52 回填历史数据（claimed_by → leader_id）',
  /COALESCE\(claimed_by,\s*leader_id\)/.test(migration), '历史任务没有归属，隔离后会被当成"无主"');
ok('V52 登记了 codegen:view-all 权限点',
  migration.includes("'codegen:view-all'"), '缺少权限点：管理员也无法显式查看全部');
ok('权限点只授管理员（role_id = 1）',
  /role_id,\s*menu_id\)[\s\S]{0,80}1110,\s*1,\s*110/.test(migration), '授权范围与设计不一致');

// ---------- 三、页面必须告诉用户"只看得到自己的" ----------
ok('面板默认状态是"只看我的"',
  /useState\(false\)[\s\S]{0,80}viewAll|const \[viewAll,\s*setViewAll\]\s*=\s*useState\(false\)/.test(panelSrc),
  'viewAll 默认必须是 false');
ok('页面上明确写出当前范围',
  panelSrc.includes('你自己发起的代码产物') && panelSrc.includes('所有人的代码产物'),
  '没有说明当前看到的范围——少了几条会被当成数据丢失');
ok('"查看全部"入口受 codegen:view-all 控制',
  /usePermission\(\s*'codegen:view-all'\s*\)/.test(panelSrc),
  '没有权限判定：等于所有人都能看全部');
ok('"查看全部"入口带 data-testid（可在脚本/真机定位）',
  /data-testid="codegen-view-all-toggle"/.test(panelSrc));
ok('切换时真的把 scope 传下去（不是只改了个 UI 状态）',
  /tasksOfRequirement\(reqId,\s*viewAll\s*\?\s*'all'\s*:\s*'mine'\)/.test(panelSrc),
  'scope 没有随开关变化，开关是假的');

console.log(`\n=== ${total - failures}/${total} 条通过 ===`);
if (failures > 0) { console.error(`失败 ${failures} 条`); process.exit(1); }
process.exit(0);
