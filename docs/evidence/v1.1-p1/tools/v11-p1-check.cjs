/* v1.1 P1 验收用例 · 1440/1280 布局量测 + 阶段跟随基础检查
 * -----------------------------------------------------------------------------
 * 用法（需要 playwright-core；本机用 tools/ui-audit/node_modules）：
 *   node docs/evidence/v1.1-p1/tools/v11-p1-check.cjs --base=http://127.0.0.1:8080
 *   node ... --cases=A1,A2
 * 产出：docs/evidence/v1.1-p1/measure-1440x900.json / measure-1280x720.json / *.png
 *
 * 判据来源：docs/PROGRESS.md 第九节 9.1 / 9.2（本节为准，冲突以本节为是）。
 * 说明：A3（④ 内联抽屉）、B1（审计检索）、B2（交付设定模式）依赖后端接口，
 *       对应函数留占位，P1 提交后逐项启用（--cases 追加即跑）。
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const argv = Object.fromEntries(
  process.argv.slice(2).map((a) => {
    const m = a.match(/^--([^=]+)=(.*)$/);
    return m ? [m[1], m[2]] : [a.replace(/^--/, ''), 'true'];
  })
);
const BASE = argv.base || 'http://127.0.0.1:8080';
const CASES = (argv.cases || 'A1,A2').split(',').map((s) => s.trim()).filter(Boolean);
const OUT = path.resolve(__dirname, '..');
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const USER = 'admin';
const PASS = '123456';

fs.mkdirSync(OUT, { recursive: true });
const results = [];
const record = (item, passed, detail) => {
  results.push({ case: item, pass: passed, detail });
  console.log(`${passed ? 'PASS' : 'FAIL'}  ${item}  ${JSON.stringify(detail)}`);
};

/* ---------------- 页面内量测脚本：提测操作列（9.1） ---------------- */
const SUBMIT_MEASURE = () => {
  const vw = window.innerWidth;
  const round = (n) => Math.round(n * 10) / 10;
  const rect = (el) => {
    const r = el.getBoundingClientRect();
    return { left: round(r.left), right: round(r.right), top: round(r.top), width: round(r.width), height: round(r.height) };
  };
  const visible = (el) => {
    const s = getComputedStyle(el);
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none';
  };
  const sider = document.querySelector('.ant-layout-sider');
  const siderRight = sider && visible(sider) ? round(sider.getBoundingClientRect().right) : 0;

  const table = document.querySelector('.ant-table');
  const headCells = [...document.querySelectorAll('.ant-table-thead th')];
  const opHead = headCells.find((th) => (th.innerText || '').trim().includes('操作'));
  const rows = [...document.querySelectorAll('.ant-table-tbody tr.ant-table-row')].filter(visible);
  const opCells = rows
    .map((r) => [...r.querySelectorAll('td')].filter(visible).pop())
    .filter(Boolean)
    .map((td) => {
      const btns = [...td.querySelectorAll('button, a')].filter(visible);
      const text = (td.innerText || '').replace(/\s+/g, ' ').trim();
      const inner = td.querySelector('div');
      return {
        cell: rect(td),
        text,
        clipped: td.scrollWidth > td.clientWidth + 1,
        buttons: btns.map((b) => ({
          label: (b.innerText || '').trim(),
          disabled: b.disabled === true || b.getAttribute('aria-disabled') === 'true',
          ...rect(b),
        })),
        rowButtons: inner ? [...inner.querySelectorAll('button')].length : btns.length,
      };
    });

  let scroller = null;
  for (const el of document.querySelectorAll('.ant-table-content, .ant-table-body, .ant-table-container')) {
    if (el.scrollWidth > el.clientWidth + 1) { scroller = el; break; }
  }

  const firstBtnLefts = opCells.map((c) => (c.buttons[0] ? c.buttons[0].left : null)).filter((x) => x !== null);
  const spread = firstBtnLefts.length > 1 ? round(Math.max(...firstBtnLefts) - Math.min(...firstBtnLefts)) : 0;

  return {
    viewport: { w: vw, h: window.innerHeight },
    siderRight,
    bodyScrollWidth: document.body.scrollWidth,
    docScrollWidth: document.documentElement.scrollWidth,
    table: table ? rect(table) : null,
    opHead: opHead ? rect(opHead) : null,
    opHeadText: opHead ? (opHead.innerText || '').trim() : null,
    rowCount: rows.length,
    opCells: opCells.slice(0, 8),
    allRowsInViewport: opCells.every((c) => c.cell.right <= vw + 1),
    allButtonsInViewport: opCells.every((c) => c.buttons.every((b) => b.right <= vw + 1 && b.left >= siderRight - 1)),
    clippedCells: opCells.filter((c) => c.clipped).length,
    firstBtnLeftSpread: spread,
    scroller: scroller
      ? { tag: scroller.className, scrollWidth: scroller.scrollWidth, clientWidth: scroller.clientWidth, scrollLeft: scroller.scrollLeft }
      : null,
  };
};

/* ---------------- 页面内量测：横向滚动后固定列 x 是否不变 ---------------- */
const SUBMIT_SCROLL_PROBE = () => {
  const round = (n) => Math.round(n * 10) / 10;
  const cells = [...document.querySelectorAll('.ant-table-tbody tr.ant-table-row td')];
  const visible = (el) => el.getBoundingClientRect().width > 0;
  const lastCells = [];
  for (const tr of document.querySelectorAll('.ant-table-tbody tr.ant-table-row')) {
    const tds = [...tr.querySelectorAll('td')].filter(visible);
    if (tds.length) lastCells.push(tds[tds.length - 1]);
  }
  const before = lastCells.map((td) => round(td.getBoundingClientRect().left));
  let scroller = null;
  for (const el of document.querySelectorAll('.ant-table-content, .ant-table-body, .ant-table-container')) {
    if (el.scrollWidth > el.clientWidth + 1) { scroller = el; break; }
  }
  if (!scroller) return { scrollable: false, before, after: before };
  scroller.scrollLeft = 240;
  const after = lastCells.map((td) => round(td.getBoundingClientRect().left));
  const drift = after.map((x, i) => Math.abs(x - before[i]));
  return { scrollable: true, scrollLeft: scroller.scrollLeft, before, after, maxDrift: Math.max(...drift) };
};

/* ---------------- 页面内：阶段跟随基础信息 ---------------- */
const STAGE_STATE = () => {
  const txt = (el) => (el.innerText || '').replace(/\s+/g, ' ').trim();
  const steps = [...document.querySelectorAll('.ant-steps-item')].map((el) => ({
    text: txt(el),
    active: el.className.includes('ant-steps-item-active'),
    process: el.className.includes('ant-steps-item-process'),
    finish: el.className.includes('ant-steps-item-finish'),
  }));
  const body = txt(document.body);
  return {
    steps,
    activeStep: steps.find((s) => s.active || s.process) ? (steps.find((s) => s.active || s.process).text) : null,
    lockHint: /查看历史阶段|回到当前阶段/.test(body),
    lockHintText: (body.match(/查看历史阶段[^|]{0,40}/) || [null])[0],
    url: location.pathname + location.search,
    panelTitles: [...document.querySelectorAll('h1,h2,h3,h4,.ant-card-head-title')].map(txt).filter(Boolean).slice(0, 12),
  };
};

(async () => {
  const browser = await chromium.launch({
    channel: 'msedge', executablePath: EDGE, headless: true,
    args: ['--disable-gpu', '--force-device-scale-factor=1'],
  });
  const contextAll = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await contextAll.newPage();

  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[placeholder="账号"]', USER).catch(() => {});
  await page.fill('input[placeholder="密码"]', PASS).catch(() => {});
  await page.click('button[type=submit]');
  // SPA 登录后是前端路由跳转，networkidle 不会等它；显式等 URL 离开 /login
  await page.waitForFunction(() => !location.pathname.includes('/login'), null, { timeout: 20000 }).catch(() => {});
  await page.waitForLoadState('networkidle').catch(() => {});
  const loggedIn = !page.url().includes('/login');
  record('0 登录', loggedIn, { url: page.url() });

  const shot = async (name) => {
    await page.screenshot({ path: path.join(OUT, name + '.png'), fullPage: false });
  };

  /* ============ A1 提测操作列（1440 / 1280） ============ */
  if (CASES.includes('A1')) {
    for (const vp of [{ w: 1440, h: 900 }, { w: 1280, h: 720 }]) {
      await page.setViewportSize({ width: vp.w, height: vp.h });
      await page.goto(BASE + '/submit-test', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('.ant-table-tbody', { timeout: 20000 }).catch(() => {});
      await page.waitForTimeout(1200);
      await shot(`A1-submit-${vp.w}`);
      const m = await page.evaluate(SUBMIT_MEASURE);
      const tag = `A1@${vp.w}`;
      record(`${tag} 操作表头存在`, !!m.opHead, { opHead: m.opHead, text: m.opHeadText });
      record(`${tag} 行内操作控件全部在视口内`, m.allButtonsInViewport && m.allRowsInViewport,
        { rows: m.rowCount, allButtonsInViewport: m.allButtonsInViewport, allRowsInViewport: m.allRowsInViewport });
      record(`${tag} body 无横向溢出`, m.bodyScrollWidth <= vp.w + 1 && m.docScrollWidth <= vp.w + 1,
        { bodyScrollWidth: m.bodyScrollWidth, docScrollWidth: m.docScrollWidth });
      record(`${tag} 按钮左沿对齐(极差≤1px)`, m.firstBtnLeftSpread <= 1, { spread: m.firstBtnLeftSpread });
      const labels = m.opCells.flatMap((c) => c.buttons.map((b) => b.label));
      // 判据以 Chief 本轮裁决为准：主操作「提测」常显 + 「更多」收其余三个（两档同一口径）
      record(`${tag} 提测常显`, labels.some((l) => l.replace(/\s/g, '').includes('提测')),
        { labels: [...new Set(labels)] });
      const firstRow = page.locator('.ant-table-tbody tr.ant-table-row').first();
      const moreBtn = firstRow.getByRole('button', { name: /更多/ });
      if (await moreBtn.count()) {
        await moreBtn.first().click();
        await page.waitForTimeout(500);
        const items = (await page.locator('.ant-dropdown-menu-item, .ant-dropdown-menu li').allInnerTexts())
          .map((s) => s.replace(/\s+/g, ' ').trim()).filter(Boolean);
        const need = ['标记 UAT', '提测退回', 'UAT 退回'];
        record(`${tag} 「更多」展开后三个动作可达`, need.every((k) => items.join(' ').includes(k)),
          { items });
        await shot(`A1-more-${vp.w}`);
        await page.keyboard.press('Escape');
        await page.waitForTimeout(300);
      } else {
        record(`${tag} 「更多」展开后三个动作可达`, false, { reason: '未找到「更多」按钮', labels });
      }
      const probe = await page.evaluate(SUBMIT_SCROLL_PROBE);
      const fixedOk = !probe.scrollable ? null : probe.maxDrift <= 1;
      record(`${tag} 横滚时固定列 x 不变`, !probe.scrollable ? true : fixedOk,
        { scrollable: probe.scrollable, maxDrift: probe.maxDrift });
      fs.writeFileSync(path.join(OUT, `measure-${vp.w}x${vp.h}.json`), JSON.stringify(m, null, 2));
    }
  }

  /* ============ A2 阶段跟随（基础：锁定提示 + 刷新落当前阶段） ============ */
  if (CASES.includes('A2')) {
    await page.setViewportSize({ width: 1440, height: 900 });
    const list = await page.evaluate(async (base) => {
      const raw = localStorage.getItem('token') || localStorage.getItem('aird_token') || '';
      let t = raw;
      try {
        const o = JSON.parse(raw);
        t = o.token || o.value || o.accessToken || raw;
      } catch (e) { /* 可能是裸 JWT 字符串 */ }
      const r = await fetch(base + '/api/v1/requirements', { headers: t ? { Authorization: 'Bearer ' + t } : {} });
      const j = await r.json();
      return (j.data || []).map((x) => ({ id: x.id, code: x.code, status: x.status }));
    }, BASE);
    const target = list.find((x) => ['REPORT_PENDING_CONFIRM', 'FEATURE_STORY_PENDING_CONFIRM', 'COMPLETED'].includes(x.status)) || list[0];
    if (!target) {
      record('A2 找到可测需求', false, { count: list.length });
    } else {
      await page.goto(`${BASE}/requirements/${target.id}`, { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(1500);
      await shot('A2-detail-before');
      const st0 = await page.evaluate(STAGE_STATE);
      record('A2 详情页渲染 stepper', st0.steps.length > 0, { steps: st0.steps.length, active: st0.activeStep, status: target.status });
      // 点一个非当前阶段的 stepper 节点，检查锁定提示
      const nodeIndex = 0; // 第一个节点即历史阶段
      const nodes = page.locator('.ant-steps-item');
      if ((await nodes.count()) > 1) {
        await nodes.nth(nodeIndex).click().catch(() => {});
        await page.waitForTimeout(800);
        const st1 = await page.evaluate(STAGE_STATE);
        await shot('A2-locked');
        record('A2 手点 stepper 出现锁定提示', st1.lockHint, { hint: st1.lockHintText, active: st1.activeStep });
        // 刷新：应回到当前 status 对应阶段，锁定不记忆
        await page.reload({ waitUntil: 'domcontentloaded' });
        await page.waitForTimeout(1500);
        const st2 = await page.evaluate(STAGE_STATE);
        await shot('A2-after-reload');
        record('A2 刷新后不保留锁定', !st2.lockHint || st2.activeStep !== st1.activeStep,
          { beforeReload: st1.activeStep, afterReload: st2.activeStep, hint: st2.lockHint });
      }
    }
  }

  /* ============ 占位：A3 / B1 / B2（依赖后端接口，P1 提交后启用） ============ */
  for (const c of ['A3', 'B1', 'B2']) {
    if (CASES.includes(c)) {
      record(`${c} 用例未实现（等待对应 P1 提交后在脚本内启用）`, false, { todo: true });
    }
  }

  const failed = results.filter((r) => !r.pass);
  fs.writeFileSync(path.join(OUT, 'p1-check-result.json'), JSON.stringify({
    generatedAt: new Date().toISOString(), base: BASE, cases: CASES,
    summary: { total: results.length, passed: results.length - failed.length, failed: failed.length },
    results,
  }, null, 2));
  await browser.close();
  console.log(`\n合计 ${results.length} 项，通过 ${results.length - failed.length}，失败 ${failed.length}`);
  process.exit(failed.length ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
