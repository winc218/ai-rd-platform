/**
 * provider 前端契约断言（无测试框架，用 esbuild 转译后直接跑）。
 *
 * 跑法：node scripts/provider-contract.test.mjs
 * 说明：项目没有 vitest/jest，这里只测「纯函数」——把最容易出错、又最容易回归的
 * 三条判断（回填默认值、保存是否带字段、标签取哪一份文案）从页面里抽出来断言，
 * 页面本身只做接线，线接错也走不出这个范围。
 */
import { build } from 'esbuild';
import { mkdirSync, rmSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

// 一切路径都从「脚本自身位置」推导，不用 cwd——否则从仓库根跑就会
// 找不到 `src/utils/...`，报出「失败 1」这种脚本自找的误报。
const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const OUT = join(FRONTEND, 'src', 'utils', 'repoProvider.ts');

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

// 系统临时目录在本机 EPERM（WindowsApps 重定向），改在脚本同级的 .tmp 下建目录。
const dir = join(HERE, '.tmp-provider-contract');
rmSync(dir, { recursive: true, force: true });
mkdirSync(dir, { recursive: true });
const outfile = join(dir, 'repoProvider.mjs');
try {
  await build({
    entryPoints: [OUT],
    outfile,
    bundle: true,
    format: 'esm',
    platform: 'node',
    logLevel: 'silent',
  });
} catch (e) {
  console.log(`FAIL 无法构建 ${OUT}：${e.message}`);
  console.log(`\n合计 ${total ? total : 0} 条，失败 1`);
  process.exit(1);
}

const m = await import(pathToFileURL(outfile).href);
const { providerOf, providerLabelOf, resolveEditProvider, providerPatchForSave, providerMapOf, REPO_PROVIDER_OPTIONS } = m;

// ── 1. 选项常量（取值严格 GITLAB / GITHUB，label 与后端 providerLabel 一致）
check('REPO_PROVIDER_OPTIONS 取值', REPO_PROVIDER_OPTIONS.map((o) => o.value), ['GITLAB', 'GITHUB']);
check('REPO_PROVIDER_OPTIONS 文案', REPO_PROVIDER_OPTIONS.map((o) => o.label), ['GitLab', 'GitHub']);

// ── 2. providerOf：后端已保证非 null，前端仍兜底 GITLAB（不能渲染成空白）
check('providerOf GITHUB', providerOf({ provider: 'GITHUB' }), 'GITHUB');
check('providerOf 老数据 null 兜底 GITLAB', providerOf({ provider: null }), 'GITLAB');
check('providerOf 字段缺失兜底 GITLAB', providerOf({}), 'GITLAB');
check('providerOf 入参 null 兜底 GITLAB', providerOf(null), 'GITLAB');

// ── 3. providerLabelOf：优先用后端 providerLabel（不自己映射），缺失时才本地兜底
check('providerLabelOf 用后端值', providerLabelOf({ provider: 'GITHUB', providerLabel: 'GitHub' }), 'GitHub');
check('providerLabelOf 以后端为准（不覆盖）', providerLabelOf({ provider: 'GITLAB', providerLabel: '后端给的' }), '后端给的');
check('providerLabelOf 缺 label 时本地兜底', providerLabelOf({ provider: 'GITHUB' }), 'GitHub');
check('providerLabelOf 全缺时兜底 GitLab', providerLabelOf({}), 'GitLab');

// ── 4. resolveEditProvider：编辑回填必须来自记录本身
//     这是 Chief 点名的「最危险的点」：一律填 GITLAB 会让 GitHub 仓库一保存就被改回 GitLab。
check('编辑回填 GitHub 不得回落默认', resolveEditProvider({ provider: 'GITHUB' }), 'GITHUB');
check('编辑回填 GitLab', resolveEditProvider({ provider: 'GITLAB' }), 'GITLAB');
check('编辑回填老数据兜底 GITLAB', resolveEditProvider({}), 'GITLAB');

// ── 5. providerPatchForSave：只在真的改过时才带 provider
//     后端 update 里 null = 不修改，但这个字段一旦显式传值就会覆盖，所以未改就不带。
check('编辑未改平台：不带 provider', providerPatchForSave('GITHUB', 'GITHUB', true), {});
check('编辑改了平台：带新值', providerPatchForSave('GITLAB', 'GITHUB', true), { provider: 'GITHUB' });
check('编辑改回 GitLab：带 GITLAB', providerPatchForSave('GITHUB', 'GITLAB', true), { provider: 'GITLAB' });
check('编辑老数据 GitLab 未动：不带', providerPatchForSave(undefined, 'GITLAB', true), {});
check('编辑明确选了与兜底一致的 GITLAB：不带', providerPatchForSave('GITLAB', 'GITLAB', true), {});
check('新增默认：显式带 GITLAB', providerPatchForSave(undefined, undefined, false), { provider: 'GITLAB' });
check('新增选 GitHub：带 GITHUB', providerPatchForSave(undefined, 'GITHUB', false), { provider: 'GITHUB' });
check('编辑传入 null 选中值：不带', providerPatchForSave('GITHUB', null, true), {});

// ── 6. providerMapOf：给不带 provider 的视图按 repoId 补平台，缺信息绝不推测
check('providerMapOf 按 id 建表', providerMapOf([{ id: 1, provider: 'GITHUB', providerLabel: 'GitHub' }]), {
  1: { provider: 'GITHUB', providerLabel: 'GitHub' },
});
check('providerMapOf 跳过无平台信息的行', providerMapOf([{ id: 2, name: 'x' }]), {});
check('providerMapOf 空入参', providerMapOf(undefined), {});
check('providerMapOf 跳过无 id 行', providerMapOf([{ provider: 'GITHUB' }]), {});

rmSync(dir, { recursive: true, force: true });
console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
