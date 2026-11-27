#!/usr/bin/env node
/**
 * 看板文案决策层的**可执行断言**（不引入任何新依赖）。
 *
 * <p><b>为什么不装 vitest / jsdom</b>（lead 已裁决）：</p>
 * <ol>
 *   <li>jsdom <b>不实现 {@code innerText}</b>（长期未实现，拿到的是 {@code undefined}），
 *       判据里写的 {@code document.body.innerText.includes(...)} 在 jsdom 里是「取不到值」而不是「断言失败」；</li>
 *   <li>退用 {@code textContent} 会把隐藏元素、{@code display:none} 的内容都算进去，
 *       而这几条判据要的恰恰是「用户看到的文字」；</li>
 *   <li>真要验「看到的」得上真实浏览器（Playwright），为一块内部只读看板不值。</li>
 * </ol>
 *
 * <p>所以前端职责被收口成一句：<b>"该显示什么字符串"由
 * {@code src/components/insights/formatValue.ts} 的纯函数决定</b>，
 * 组件只负责摆放。本脚本把那个文件单独编译成 ESM，再用 Node 直接调它，
 * 断言 AC2 / AC6 / AC7 / AC13 的**前端半边**。这比 jsdom 更接近真相，
 * 因为它测的就是"决定显示什么"的那段逻辑。</p>
 *
 * <p>用法：{@code node frontend/scripts/verify-insights-format.mjs}
 * 退出码 0 = 全过；非 0 = 有断言失败（信息里带实际值）。</p>
 */

import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const frontendDir = join(here, '..');
const sourceFile = join(frontendDir, 'src', 'components', 'insights', 'formatValue.ts');

if (!existsSync(sourceFile)) {
  console.error(`[FAIL] 找不到 ${sourceFile}`);
  process.exit(2);
}

/**
 * 编译产物放哪：**不放系统临时目录**。
 *
 * <p>本机（以及 CI 的某些受限账户）{@code %TEMP%} 被安全策略禁止写，{@code mkdtemp} 直接
 * {@code EPERM}。这个坑在本轮已经骗过一次人（Tomcat 的 {@code Unable to create tempDir}
 * 会被 Maven 报成"Bean 装配失败"）。所以临时目录固定放 {@code node_modules/.cache/} 下
 * ——那里一定可写，且一定在 gitignore 里。</p>
 */
const outDir = join(frontendDir, 'node_modules', '.cache', 'insights-format');
mkdirSync(outDir, { recursive: true });
// tsc 只产出 .js；而 node_modules 下的 .js 默认按 CommonJS 解析（最近的 package.json 是依赖包的）。
// 放一个 type:module 的 package.json 让 ESM 生效，比改扩展名稳（tsc 不接受 --outExtension）。
writeFileSync(join(outDir, 'package.json'), '{"type":"module"}\n');
let exitCode = 0;
const results = [];

/** 找到编译产物里的 formatValue.js（tsc 可能保留相对目录结构）。 */
function findCompiled(dir) {
  const stack = [dir];
  while (stack.length > 0) {
    const current = stack.pop();
    for (const name of readdirSync(current)) {
      const full = join(current, name);
      if (statSync(full).isDirectory()) {
        stack.push(full);
      } else if (name === 'formatValue.js') {
        return full;
      }
    }
  }
  return null;
}

try {
  // 只编译这一个文件（含它 import 的类型文件），输出到临时目录
  execFileSync(
    process.execPath,
    [
      join(frontendDir, 'node_modules', 'typescript', 'bin', 'tsc'),
      sourceFile,
      '--outDir', outDir,
      '--module', 'es2022',
      '--target', 'es2022',
      '--moduleResolution', 'bundler',
      '--skipLibCheck',
    ],
    { stdio: 'inherit', cwd: frontendDir },
  );
} catch (err) {
  console.error('[FAIL] tsc 编译 formatValue.ts 失败：', err?.message ?? err);
  process.exit(2);
}

const compiled = findCompiled(outDir);
if (!compiled) {
  console.error('[FAIL] 编译产物里找不到 formatValue.js');
  process.exit(2);
}

const m = await import(pathToFileURL(compiled).href);

/**
 * 一条断言。
 *
 * @param name 断言名（要能看出在验哪条 AC）
 * @param fn 返回 true/字符串（字符串 = 失败原因）
 */
function check(name, fn) {
  try {
    const result = fn();
    if (result === true) {
      results.push(`  [PASS] ${name}`);
    } else {
      exitCode = 1;
      results.push(`  [FAIL] ${name}\n         → ${result}`);
    }
  } catch (err) {
    exitCode = 1;
    results.push(`  [FAIL] ${name}\n         → 抛异常：${err?.message ?? err}`);
  }
}

// ---------------- AC2：空态绝不渲染 0 ----------------

check('AC2 formatCardValue(null 值) 只返回 emptyText，不含 0', () => {
  const out = m.formatCardValue({ value: null, emptyText: '近 30 天无新建需求' });
  if (out !== '近 30 天无新建需求') {
    return `实际返回 "${out}"`;
  }
  return true;
});

check('AC2 isEmptyCard(null 值) === true', () => {
  return m.isEmptyCard({ value: null, emptyText: 'x' }) === true || '空态未被识别';
});

check('AC2 formatDays(null 值) 不返回 "0.0 天"', () => {
  const out = m.formatDays({ value: null, emptyText: '近 30 天无完成需求，无法计算' });
  if (out.includes('0.0')) {
    return `实际返回 "${out}"，出现了 0.0`;
  }
  if (!out.includes('无法计算')) {
    return `实际返回 "${out}"，没走空态文案`;
  }
  return true;
});

check('AC3 formatFirstPass(rate=null) 返回 —，不是 0%', () => {
  const out = m.formatFirstPass({ rate: null, pairs: 0, firstPass: 0 });
  if (out !== '—') {
    return `实际返回 "${out}"`;
  }
  return true;
});

// ---------------- AC6：全 MOCK（空态）时不得出现 "0 tokens" ----------------

check('AC6 token 空态：主行 = emptyText 且不含 0 tokens', () => {
  const out = m.formatTokenMain({
    totalTokens: null,
    promptTokens: null,
    completionTokens: null,
    coveredCalls: 0,
    totalRealCalls: 0,
    coverageRate: 0,
    emptyState: true,
    emptyText: '本期无可用 token 数据（真实模型调用 0 次 / 均未返回用量）',
  });
  if (out.includes('0 tokens') || out.includes('0K')) {
    return `实际返回 "${out}"，出现了 0 tokens / 0K`;
  }
  if (!out.includes('本期无可用 token 数据')) {
    return `实际返回 "${out}"，没走空态文案`;
  }
  return true;
});

check('AC6 token 空态：副行与覆盖率追认为 null（不渲染数字）', () => {
  const card = {
    totalTokens: null, promptTokens: null, completionTokens: null,
    coveredCalls: 0, totalRealCalls: 0, coverageRate: 0, emptyState: true, emptyText: 'x',
  };
  const sub = m.formatTokenSub(card);
  const warn = m.tokenCoverageWarn(card);
  return (sub === null && warn === null) || `副行=${sub} / 追认=${warn}`;
});

// ---------------- AC7：覆盖率必须同句给出 ----------------

check('AC7 token 正常态：主行匹配 /tokens（覆盖 \\d+\\/\\d+ 次调用 · 仅真实模型）/ 且无空格差异', () => {
  const out = m.formatTokenMain({
    totalTokens: 412345,
    promptTokens: 318000,
    completionTokens: 94345,
    coveredCalls: 279,
    totalRealCalls: 312,
    coverageRate: 279 / 312,
    emptyState: false,
    emptyText: 'x',
  });
  const re = /tokens（覆盖 \d+\/\d+ 次调用 · 仅真实模型）/;
  if (!re.test(out)) {
    return `实际返回 "${out}"，不匹配 ${re}`;
  }
  return true;
});

check('AC7 覆盖率 <95% 时出现「实际用量更高」', () => {
  const out = m.tokenCoverageWarn({
    totalTokens: 1, promptTokens: 1, completionTokens: 0,
    coveredCalls: 279, totalRealCalls: 312, coverageRate: 279 / 312, emptyState: false, emptyText: 'x',
  });
  if (out !== '实际用量更高') {
    return `实际返回 "${out}"（279/312 = 89%，应提示）`;
  }
  return true;
});

check('AC7 覆盖率 >=95% 时不出「实际用量更高」', () => {
  const out = m.tokenCoverageWarn({
    totalTokens: 1, promptTokens: 1, completionTokens: 0,
    coveredCalls: 99, totalRealCalls: 100, coverageRate: 0.99, emptyState: false, emptyText: 'x',
  });
  return out === null || `实际返回 "${out}"，99% 不该提示`;
});

// ---------------- AC13：两个维度标签由服务端给，前端原样输出 ----------------

check('AC13 前端源码不出现「总通过率」「整体成功率」「综合质量分」这类造出来的汇总词', () => {
  const forbidden = ['总通过率', '整体成功率', '综合质量分'];
  const dir = join(frontendDir, 'src', 'components', 'insights');
  const files = readdirSync(dir)
    .filter((f) => f.endsWith('.ts') || f.endsWith('.tsx'))
    .map((f) => join(dir, f));
  files.push(join(frontendDir, 'src', 'pages', 'Insights.tsx'));
  const hits = [];
  for (const file of files) {
    const text = readFileSync(file, 'utf8');
    for (const word of forbidden) {
      if (text.includes(word)) {
        hits.push(`${file} 含「${word}」`);
      }
    }
  }
  return hits.length === 0 || hits.join('；');
});

// ---------------- 阈值行：configKey 为 null 时不得拼"改 xxx" ----------------

check('Threshold：P2（configKey=null）显示 configKeyNote，不显示配置键', () => {
  const out = m.describeThreshold({
    code: 'P2', label: '报告缺失', value: 0, unit: null,
    configKey: null, configKeyNote: '无阈值·按当前状态实时判定',
    crossCheckKey: null, crossCheckValue: null,
  });
  if (!out.includes('无阈值·按当前状态实时判定')) {
    return `实际返回 "${out}"`;
  }
  if (out.includes('app.')) {
    return `实际返回 "${out}"，configKey 为 null 却出现了配置键`;
  }
  return true;
});

check('Threshold：P1 同时给出配置键与对齐值 app.claim.remind-days=2', () => {
  const out = m.describeThreshold({
    code: 'P1', label: '未认领超时', value: 2, unit: '天',
    configKey: 'app.insights.patrol.claim-timeout-days', configKeyNote: null,
    crossCheckKey: 'app.claim.remind-days', crossCheckValue: 2,
  });
  if (!out.includes('app.insights.patrol.claim-timeout-days')) {
    return `实际返回 "${out}"`;
  }
  if (!out.includes('对齐 app.claim.remind-days=2')) {
    return `实际返回 "${out}"`;
  }
  return true;
});

// ---------------- 其它 ----------------

check('formatNumber：1284 → 1,284；412345 → 412K；1234567 → 1.2M', () => {
  const a = m.formatNumber(1284);
  const b = m.formatNumber(412345);
  const c = m.formatNumber(1234567);
  if (a !== '1,284' || b !== '412K' || c !== '1.2M') {
    return `实际 ${a} / ${b} / ${c}`;
  }
  return true;
});

check('slowWarning 非空时才返回文案（且带上表名）', () => {
  const none = m.slowWarningText({ slowWarning: false, slowWarningText: null });
  if (none !== null) {
    return `不慢时应为 null，实际 "${none}"`;
  }
  const some = m.slowWarningText({
    slowWarning: true,
    slowWarningText: '数据量大（skill_execution_log 近 30 天 21.4 万行），本页查询可能变慢；建议缩短时间范围。',
  });
  if (!some.includes('skill_execution_log')) {
    return `实际 "${some}"，没指出是哪张表`;
  }
  return true;
});

check('formatAsOf：按 Asia/Shanghai 输出，与浏览器时区无关', () => {
  const out = m.formatAsOf('2026-11-26T02:00:00Z');
  if (out !== '2026-11-26 10:00:00') {
    return `实际 "${out}"（UTC 02:00 应为北京 10:00）`;
  }
  return true;
});

// ---------------- 汇总 ----------------

console.log(results.join('\n'));
const failed = results.filter((r) => r.includes('[FAIL]')).length;
console.log(`\n${results.length - failed} passed, ${failed} failed`);
if (exitCode === 0) {
  console.log('INSIGHTS_FORMAT_OK');
}
// 清理放在最后且允许失败：本机的删除走 safe-delete shim，对目录递归删除会 EPERM。
// 产物落在 node_modules/.cache 下，本身就在 gitignore 里，清不掉也不会污染仓库。
try {
  rmSync(outDir, { recursive: true, force: true });
} catch {
  // 忽略：见上面的说明
}
process.exit(exitCode);
