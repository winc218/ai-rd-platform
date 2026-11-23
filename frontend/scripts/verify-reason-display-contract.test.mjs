/**
 * 「回查结论」展示契约（无框架，直接读源码文件断言）。
 *
 * 跑法：node scripts/verify-reason-display-contract.test.mjs（任意 cwd 均可）
 *
 * 为什么要有这份断言：
 * 1) 回查失败的位置原来写死了一句「分支不存在或无新提交，请修正后重新登记」——那是**猜的**。
 *    回查失败有六七种原因（分支不存在 / 凭据无权 / commit 不存在 / 变更数未知 / 无文件差异 /
 *    身份不一致），写死其中两种会把人推去改一个本来没问题的分支。后端已经把真实结论落到
 *    `task.verifyReason`（V36），界面必须显示它，不许再自己编。
 * 2) 「实际 vs 应为」两个邮箱是这个字段存在的唯一理由。只显示「回查失败」等于没显示。
 * 3) 顺手守住「没有结论」这个状态：null 不许被渲染成一句像结论的话（例如「通过」）。
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND = join(HERE, '..');
const PANEL = join(FRONTEND, 'src', 'pages', 'detail', 'LocalBranchRegisterPanel.tsx');
const MODE_PANEL = join(FRONTEND, 'src', 'pages', 'detail', 'CodeGenModePanel.tsx');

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
    console.log(`FAIL ${name}  期望含「${needle}」，实际未找到`);
  }
}
function checkNotContains(name, haystack, needle) {
  total += 1;
  if (typeof haystack === 'string' && !haystack.includes(needle)) {
    console.log(`OK   ${name}  不含「${needle}」`);
  } else {
    failures += 1;
    console.log(`FAIL ${name}  不应含「${needle}」，实际仍存在`);
  }
}

/** 去注释后扫描：注释里必须允许解释「为什么删掉那句猜的原因」。 */
function stripComments(text) {
  return text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '');
}

const panelRaw = readFileSync(PANEL, 'utf8');
const modeRaw = readFileSync(MODE_PANEL, 'utf8');
checkTrue('元断言：读到 LocalBranchRegisterPanel（内容非空）', panelRaw.length > 500,
  `读到 ${panelRaw.length} 字符，路径 ${PANEL}`);
checkTrue('元断言：读到 CodeGenModePanel（内容非空）', modeRaw.length > 500,
  `读到 ${modeRaw.length} 字符，路径 ${MODE_PANEL}`);

const panel = stripComments(panelRaw);
const mode = stripComments(modeRaw);

// ---------- 1. 阻断提示必须显示后端落库的结论 ----------
checkContains('阻断提示读 verifyReason', panel, 'task?.verifyReason');
checkNotContains('不再写死「分支不存在或无新提交」（那是猜的）', panel, '分支不存在或无新提交');
checkContains('提示里点明这是「回查结论」', panel, '回查结论');
checkContains('同时展示结论时间 verifyAt', panel, 'task?.verifyAt');
checkContains('没有结论时明说没有（不沉默、不编）', panel, '没有记录到结论');
checkTrue('长文本可折叠/展开（不把一段长原因硬塞进两行就截断）',
  panel.includes('expandable') || panel.includes('ellipsis'), '既没有 ellipsis 也没有 expandable');

// ---------- 2. 任务行（按仓库清单）也要有结论列 ----------
checkContains('任务表格新增「回查结论」列', mode, '回查结论');
checkContains('该列真的绑到 verifyReason（不是只写标题）', mode, "dataIndex: 'verifyReason'");
checkContains('长文本用 tooltip 给全文', mode, '<Tooltip');
// 反向：加列不许把原有的通过/未通过标签删掉（那是状态，不是原因）
checkContains('原有「回查」通过/未通过列仍在', mode, "dataIndex: 'gitlabVerified'");

// ---------- 3. null 的语义不许被写成结论 ----------
// 「没有结论」的渲染必须是「未记录/—」这类中性说法，不能出现「已通过」之类的断言
const nullBranch = mode.slice(mode.indexOf("dataIndex: 'verifyReason'"));
checkTrue('空 verifyReason 不会被渲染成「通过」之类结论',
  !nullBranch.slice(0, 600).includes('已通过'), 'null 分支里出现了肯定结论');
checkContains('失败态且无结论时明确提示「未记录原因」', mode, '未记录原因');

// ---------- 4. 逆向元断言：这些检查要真能抓住旧写法 ----------
checkTrue('元断言：旧文案确实会被 contains 抓到',
  !('分支不存在或无新提交，请修正后重新登记。'.includes('分支不存在或无新提交') === false), '子串检查失效');
checkTrue('元断言：dataIndex 检查对缺字段的文件会失败',
  !("title: '回查结论', width: 320".includes("dataIndex: 'verifyReason'")), '检查失效');

console.log(`\n合计 ${total} 条，失败 ${failures}`);
process.exit(failures === 0 ? 0 : 1);
