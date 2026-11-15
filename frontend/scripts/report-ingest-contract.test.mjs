#!/usr/bin/env node
/**
 * 契约：报告上传入口的「不许说假话」边界。
 *
 * <p>这次要守的不是「按钮在不在」，而是三件容易在后续改动里悄悄退化的事：</p>
 * <ol>
 *   <li><b>只有 ⑥⑦ 出现上传入口</b>：⑤ 代码生成没有测试报告这回事，给它加一个上传按钮，
 *       用户会以为代码评审也能靠报告放行。</li>
 *   <li><b>未验证不许提示成功</b>：`receiptState=NOT_VERIFIED` 时弹 success，等于告诉用户
 *       「报告有效」——而它恰恰是「归属对不上/解析失败，不能用于判定」。这与本项目反复修的
 *       「界面替后端撒谎」同型。</li>
 *   <li><b>必须显示后端给的 note</b>：只显示「未验证」标签，用户不知道该重传还是改文件；
 *       note 是唯一写清原因的地方（归属不符 / 缺 build-info / 解析失败）。</li>
 *   <li><b>能力与提示不能绑反</b>：上传入口按 report:ingest 渲染，有权限看到按钮、
 *       没权限看到「无上传权限」。分支对调是最典型的退化，且用户看到的是完全相反的结论，
 *       所以这里用「判序」而不是「块内出现某字符串」来断言（见 E2/E3）。</li>
 * </ol>
 *
 * <p>断言方式与同目录其他脚本一致：读源码 + 切片，跑不过就退出码非 0。</p>
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const SRC = join(HERE, '..', 'src');
const PANEL = join(SRC, 'pages', 'detail', 'AutoLoopPanel.tsx');
const API = join(SRC, 'api', 'index.ts');

let failed = 0;
let total = 0;

function check(name, ok, detail) {
  total += 1;
  if (ok) {
    console.log(`  PASS ${name}`);
  } else {
    failed += 1;
    console.log(`  FAIL ${name}${detail ? `\n       ${detail}` : ''}`);
  }
}

const panel = readFileSync(PANEL, 'utf8');
const api = readFileSync(API, 'utf8');

// ---------- 1. 只有 ⑥⑦ 出现上传入口 ----------

check(
  'A1 上传入口受 isReportStage 约束（只含 ⑥⑦）',
  /const isReportStage\s*=\s*stage === 'UNIT_TEST_VERIFY' \|\| stage === 'API_CASE_TEST'/.test(panel),
  '找不到 isReportStage 的两个阶段判定',
);

check(
  'A2 报告卡片包在 isReportStage 条件里',
  /\{isReportStage && \(\s*<Card/.test(panel),
  '报告卡片没有被 isReportStage 包住：⑤ 也会看到上传入口',
);

// ---------- 2. 未验证不许提示成功 ----------

const submitStart = panel.indexOf('const submitIngest');
const submitEnd = panel.indexOf('const blocked', submitStart) >= 0
  ? panel.indexOf('const blocked', submitStart)
  : panel.length;
const submitBody = submitStart >= 0 ? panel.slice(submitStart, submitEnd) : '';

check(
  'B1 找到 submitIngest 实现',
  submitStart >= 0 && submitBody.length > 100,
  `submitStart=${submitStart} len=${submitBody.length}`,
);

/**
 * 取某个分支的**块体**：从 marker 起，到第一个 `} else` 之前。
 *
 * <p>第一版这里用的是 `{0,200}` 字符窗口，结果变异测试（把 NOT_VERIFIED 改成 success）
 * 竟然照样全绿——因为 200 字内紧跟着 FAIL 分支的 `message.warning`，正则匹配到了**下一个分支**
 * 的提示。这类「切片切错 → 判据自证」是同组最常见的假绿来源，所以这里改成按块切，
 * 并额外断言「切到的块里确实有这一支独有的字符串」（M1 元断言）。</p>
 */
function branchBody(src, marker) {
  const i = src.indexOf(marker);
  if (i < 0) return '';
  const rest = src.slice(i);
  const end = rest.indexOf('} else');
  return end > 0 ? rest.slice(0, end) : rest.slice(0, 240);
}

const notVerifiedBranch = branchBody(submitBody, "receiptState === 'NOT_VERIFIED'");

check(
  'M1 切到了 NOT_VERIFIED 分支本体（元断言）',
  notVerifiedBranch.includes('d.note'),
  `切片内容不像该分支：${JSON.stringify(notVerifiedBranch.slice(0, 80))}`,
);

check(
  'B2 NOT_VERIFIED 分支只说警告，不许出现成功提示',
  notVerifiedBranch.includes('message.warning') && !notVerifiedBranch.includes('message.success'),
  '未验证时弹 success 等于告诉用户「报告有效」——而它恰恰是不能用于判定的那种',
);

const successBranch = branchBody(submitBody, '} else {');
check(
  'B3 成功提示只出现在最后的 else（PASS 分支）',
  successBranch.includes('message.success') && !successBranch.includes('message.warning'),
  `成功分支内容：${JSON.stringify(successBranch.slice(0, 100))}`,
);

check(
  'B4 失败原因按后端原文展示',
  /response\?\.data\?\.message/.test(submitBody),
  '上传被拒（缺 build-info / 类型不受理）时，后端 message 是唯一可操作的说明',
);

// ---------- 3. 必须显示 note ----------

check(
  'C1 接收流水卡片展示 note',
  /latestIngest\.note/.test(panel),
  '不显示 note，用户只能看到「未验证」标签猜原因',
);

check(
  'C2 空态说明「没有报告不会判通过」',
  /报告缺失 ≠ 测试没通过/.test(panel),
  '空态必须说清：没报告时门禁不会放行，避免用户以为「不传也能过」',
);

// ---------- 4. API 封装契约 ----------

check(
  'D1 API 打到 /reports/ingest',
  /\/requirements\/\$\{id\}\/reports\/ingest/.test(api),
  '找不到上传端点',
);

check(
  'D2 multipart 字段名与后端一致（stage/commitSha/files）',
  /form\.append\('stage'/.test(api)
    && /form\.append\('commitSha'/.test(api)
    && /form\.append\('files'/.test(api),
  '字段名不一致会导致后端收不到文件（@RequestParam("files")）',
);

// ---------- 5. 上传入口受 report:ingest 约束（权限点拆分后新增） ----------

/**
 * 按大括号配对切出 `attr={` 这个 JSX 属性的**值本体**。
 *
 * <p>不用 `{0,200}` 字符窗口：历史上这里出过假绿——窗口越界把隔壁的 `canIngest`
 * 或下一段属性一起圈进来，按钮被改成无条件渲染也照样匹配。这里从 `{` 开始数括号，
 * 配不平时返回空串，交给调用处判「切片失败」。</p>
 */
function jsxAttrBody(src, attr) {
  const marker = `${attr}={`;
  const i = src.indexOf(marker);
  if (i < 0) return '';
  const start = i + marker.length - 1;
  let depth = 0;
  for (let p = start; p < src.length; p += 1) {
    if (src[p] === '{') depth += 1;
    else if (src[p] === '}') {
      depth -= 1;
      if (depth === 0) return src.slice(start + 1, p);
    }
  }
  return '';
}

check(
  'E1 面板按 usePermission(\'report:ingest\') 判上传权限',
  /usePermission\(\s*'report:ingest'\s*\)/.test(panel),
  '没有独立权限点判定，上传入口就无法与 ⑧ 的 report:confirm 分开',
);

const extraBody = jsxAttrBody(panel, 'extra');

/**
 * 三个锚点在切片里的位置：`canIngest` → 上传按钮文案 → 拒绝文案。
 *
 * <p>为什么改成**判序**而不是「块内是否出现某字符串」：QA 做的第 5 个变异是把三元分支
 * 对调（`canIngest ? <Tag>无上传权限</Tag> : <Button>`），原来的判据 15 条全绿——
 * 「有权限的人看到无上传权限」这种极性写反的事故，靠 includes 一点都测不出来。
 * 判序才分得清「谁在条件为真的那一支」。</p>
 */
const iCan = extraBody.indexOf('canIngest');
const iBtn = extraBody.indexOf('上传 jacoco / junit');
const iDeny = extraBody.indexOf('无上传权限');
const iTip = extraBody.indexOf('<Tooltip');

check(
  'M2 extra 切片里三个锚点齐全（元断言）',
  iCan >= 0 && iBtn >= 0 && iDeny >= 0 && iTip >= 0,
  `切片没切对就别谈判序，判切片失败而非通过：iCan=${iCan} iBtn=${iBtn} iDeny=${iDeny} iTip=${iTip}`
    + ` body=${JSON.stringify(extraBody.slice(0, 120))}`,
);

check(
  'E2 有权限分支在前：canIngest → 上传按钮 → 拒绝文案（极性写反会被抓）',
  iCan >= 0 && iCan < iBtn && iBtn < iDeny,
  `顺序不对说明能力与提示绑到了相反的分支（有权限的人会看到「无上传权限」）：`
    + `iCan=${iCan} iBtn=${iBtn} iDeny=${iDeny}`,
);

check(
  'E3 拒绝文案挂在 Tooltip 里（不是裸 Tag 摆在卡片上）',
  iTip >= 0 && iTip < iDeny,
  `「无上传权限」必须是被 Tooltip 包住的 Tag，与阻断处置的「无处置权限」同款；iTip=${iTip} iDeny=${iDeny}`,
);

console.log(`\n${total - failed}/${total} 条通过`);
if (failed > 0) {
  console.log(`FAILED ${failed}`);
  process.exit(1);
}
