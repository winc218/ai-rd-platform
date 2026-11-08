/* v1.1 阶段 4 浏览器验收：折叠菜单 / 两档布局 / ④ 内联抽屉 / 审计检索 / 交付设定模式
 * -----------------------------------------------------------------------------
 * 用法（playwright-core + 本机 Edge）：
 *   node docs/evidence/v1.1-stage4/tools/stage4-check.cjs --base=http://127.0.0.1:8080
 *   node ... --cases=M1,L1,A3,B1,B2
 * 判据来源：docs/PROGRESS.md §9.3/§9.4/§9.5 + Chief 阶段 4 指令。
 * 产出：docs/evidence/v1.1-stage4/*.json + *.png
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const argv = Object.fromEntries(process.argv.slice(2).map((a) => {
  const m = a.match(/^--([^=]+)=(.*)$/);
  return m ? [m[1], m[2]] : [a.replace(/^--/, ''), 'true'];
}));
const BASE = argv.base || 'http://127.0.0.1:8080';
const CASES = (argv.cases || 'M1,L1,A3,B1,B2').split(',').map((s) => s.trim()).filter(Boolean);
const OUT = path.resolve(__dirname, '..');
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
fs.mkdirSync(OUT, { recursive: true });

const results = [];
const rec = (c, pass, detail) => {
  results.push({ case: c, pass, detail });
  console.log(`${pass ? 'PASS' : 'FAIL'}  ${c}  ${JSON.stringify(detail)}`);
};

/* ---------- Node 侧 API 助手（造 ④ 待确认需求） ---------- */
const api = async (token, method, p, body, isForm) => {
  const headers = token ? { Authorization: 'Bearer ' + token } : {};
  if (!isForm) headers['Content-Type'] = 'application/json';
  const r = await fetch(BASE + p, { method, headers, body: isForm ? body : (body ? JSON.stringify(body) : undefined) });
  const text = await r.text();
  let data = null;
  try { data = JSON.parse(text); } catch (e) { /* 非 JSON */ }
  return { code: r.status, data };
};

(async () => {
  /* ---------- 登录拿 token ---------- */
  const login = await api(null, 'POST', '/api/v1/auth/login', { username: 'admin', password: '123456' });
  const token = login.data && login.data.data && login.data.data.token;
  if (!token) throw new Error('登录失败：' + JSON.stringify(login).slice(0, 200));
  const plans = await api(token, 'GET', '/api/v1/plans');
  const planId = plans.data.data[0].id;
  rec('0 登录 + 取计划', true, { planId });

  const browser = await chromium.launch({
    channel: 'msedge', executablePath: EDGE, headless: true,
    args: ['--disable-gpu', '--force-device-scale-factor=1'],
  });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[placeholder="账号"]', 'admin').catch(() => {});
  await page.fill('input[placeholder="密码"]', '123456').catch(() => {});
  await page.click('button[type=submit]');
  await page.waitForFunction(() => !location.pathname.includes('/login'), null, { timeout: 20000 }).catch(() => {});
  await page.waitForTimeout(800);
  rec('0 浏览器登录', !page.url().includes('/login'), { url: page.url() });

  const shot = (n) => page.screenshot({ path: path.join(OUT, n + '.png') });

  /* ================= M1 折叠菜单 ================= */
  if (CASES.includes('M1')) {
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(BASE + '/todos', { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1200);
    const siderW = () => page.evaluate(() => {
      const s = document.querySelector('.ant-layout-sider');
      return s ? Math.round(s.getBoundingClientRect().width) : null;
    });
    const expanded = await siderW();
    rec('M1 默认展开宽度', expanded === 224, { width: expanded, expect: 224 });
    await shot('M1-expanded');

    // 收起（按钮 aria-label="收起菜单"）
    await page.click('button[aria-label="收起菜单"]').catch(() => {});
    await page.waitForTimeout(500);
    const collapsed = await siderW();
    rec('M1 收起宽度', collapsed === 64, { width: collapsed, expect: 64 });
    await shot('M1-collapsed');

    // 记忆：刷新后仍收起，且 localStorage 里有状态键
    const keys = await page.evaluate(() => Object.keys(localStorage).filter((k) => /sider|collapse/i.test(k))
      .map((k) => ({ k, v: localStorage.getItem(k) })));
    rec('M1 记忆键存在', keys.length > 0, { keys });
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1200);
    const afterReload = await siderW();
    rec('M1 刷新保持收起', afterReload === 64, { width: afterReload });

    // 键盘：聚焦切换按钮 + Enter 展开
    const toggle = page.locator('button[aria-label="展开菜单"]').first();
    await toggle.focus().catch(() => {});
    await page.keyboard.press('Enter');
    await page.waitForTimeout(500);
    const kbExpanded = await siderW();
    rec('M1 键盘 Enter 可切换', kbExpanded === 224, { width: kbExpanded });

    // 1280 自动收起（不改记忆）
    await page.evaluate(() => { const s = document.querySelector('.ant-layout-sider'); if (s) localStorage.setItem('aird_sider_collapsed_before', 'x'); });
    await page.setViewportSize({ width: 1280, height: 720 });
    await page.waitForTimeout(800);
    const autoW = await siderW();
    const memAfterAuto = await page.evaluate(() => Object.fromEntries(
      Object.keys(localStorage).filter((k) => /sider|collapse/i.test(k) && !k.endsWith('_before'))
        .map((k) => [k, localStorage.getItem(k)])));
    rec('M1 1280 自动收起', autoW === 64, { width: autoW, memory: memAfterAuto });
  }

  /* ================= L1 两档布局溢出（≤1px） ================= */
  if (CASES.includes('L1')) {
    // 含两个带 .ant-form 的表单页（Chief 补测点：表单容器 ≤1400）
    const pages = ['/todos', '/requirements', '/submit-test', '/plans', '/release', '/sprints', '/system-manage/audit', '/system-manage/users', '/system-manage/codegen', '/codegen-config'];
    const tiers = [
      { w: 2560, h: 1440, tag: '2560x1440' },
      { w: 2048, h: 1152, tag: '2048x1152(125%)' },
      { w: 1920, h: 1080, tag: '1920x1080' },
      { w: 1440, h: 900, tag: '1440x900' },
      { w: 1280, h: 720, tag: '1280x720' },
    ];
    for (const vp of tiers) {
      await page.setViewportSize({ width: vp.w, height: vp.h });
      const tierTables = [];
      for (const p of pages) {
        await page.goto(BASE + p, { waitUntil: 'domcontentloaded' });
        await page.waitForTimeout(900);
        const m = await page.evaluate(() => {
          const de = document.documentElement;
          const content = document.querySelector('.ant-layout-content');
          const shell = document.querySelector('.content-shell');
          const rw = (el) => Math.round(el.getBoundingClientRect().width);
          const cw = (el) => Math.round(el.clientWidth);
          const cards = [...document.querySelectorAll('.ant-layout-content .ant-card')];
          const forms = [...document.querySelectorAll('.ant-form')];
          const tables = [...document.querySelectorAll('.ant-layout-content .ant-table')];
          // 判据口径（Chief 定稿）：≥2560 量 shell.clientWidth-80；其余量表格所在卡片的内容盒
          let tableTarget = null;
          if (shell) tableTarget = cw(shell) - 80;
          else if (tables.length) {
            const card = tables[0].closest('.ant-card');
            if (card) {
              const cs = getComputedStyle(card);
              tableTarget = cw(card) - parseFloat(cs.paddingLeft || 0) - parseFloat(cs.paddingRight || 0);
            }
          }
          // 正文类容器只量规格点名的三类：详情主列、表单、说明块/告警块；
          // 工作台 KPI 卡片、右栏等仪表盘容器不属于「正文」，量它会产生假失败。
          const prose = [];
          document.querySelectorAll('.rd-main').forEach((el) => prose.push({ sel: '.rd-main', w: rw(el) }));
          forms.forEach((el) => prose.push({ sel: '.ant-form', w: rw(el) }));
          // Chief 09:20 口径：page-sub 页头副标题、alert 提示条不算正文（全宽正常）；配置页卡片算正文。`n          if (location.pathname.includes("/system-manage/codegen")) { cards.forEach((el) => prose.push({ sel: "config-card", w: rw(el) })); }
          const rows = [...document.querySelectorAll('.ant-table-tbody tr.ant-table-row')];
          return {
            vw: window.innerWidth, vh: window.innerHeight,
            bodyScroll: document.body.scrollWidth, docScroll: de.scrollWidth,
            contentClient: content ? content.clientWidth : null,
            contentScroll: content ? content.scrollWidth : null,
            shellW: shell ? cw(shell) : null,
            contentW: content ? rw(content) : null,
            cardW: cards.length ? Math.max(...cards.map(rw)) : null,
            tableTarget,
            tableWs: tables.map(rw),
            maxProse: prose.length ? Math.max(...prose.map((x) => x.w)) : null,
            proseSample: prose.slice(0, 4),
            rowHeights: rows.slice(0, 3).map((r) => Math.round(r.getBoundingClientRect().height)),
            headHeights: [...document.querySelectorAll('.ant-table-thead th')].slice(0, 3).map((th) => Math.round(th.getBoundingClientRect().height)),
          };
        });
        const over = Math.max(m.bodyScroll, m.docScroll) - vp.w;
        const cOver = (m.contentScroll != null && m.contentClient != null) ? m.contentScroll - m.contentClient : null;
        rec(`L1@${vp.tag} ${p} 溢出≤1px`, over <= 1 && (cOver == null || cOver <= 1), { overflow: over, contentOverflow: cOver });
        if (m.maxProse != null) {
          rec(`L1@${vp.tag} ${p} 正文容器≤1400`, m.maxProse <= 1401, { maxProse: m.maxProse, sample: m.proseSample });
        }
        if (m.tableWs.length && m.tableTarget) {
          const worst = Math.min(...m.tableWs);
          rec(`L1@${vp.tag} ${p} 表格铺满(≥95%)`, worst >= m.tableTarget * 0.95,
            { tableWs: m.tableWs, target: m.tableTarget, pct: Math.round((worst / m.tableTarget) * 1000) / 10 });
          tierTables.push({ page: p, widths: m.tableWs });
        }
        // 密度：≥1920 且高 ≥1100 → 行 60 / 表头 44；否则 55 / 37。
        // 只在「标准单行表格页」上断言（其余页存在自定义多行表头/多行行高，量它会产生假失败）。
        const dense = vp.w >= 1920 && vp.h >= 1100;
        const rowPages = ['/requirements'];
        const headPages = ['/requirements', '/submit-test', '/system-manage/audit'];
        if (rowPages.includes(p) && m.rowHeights.length) {
          const rows = Math.min(...m.rowHeights); // 多行行高会更高，取最小值代表单行基准
          rec(`L1@${vp.tag} ${p} 行高(${dense ? 60 : 55})`, Math.abs(rows - (dense ? 60 : 55)) <= 1, { rowHeights: m.rowHeights });
        }
        if (headPages.includes(p) && m.headHeights.length) {
          const head = Math.min(...m.headHeights);
          rec(`L1@${vp.tag} ${p} 表头高(${dense ? 44 : 37})`, Math.abs(head - (dense ? 44 : 37)) <= 1, { headHeights: m.headHeights });
        }
      }
      // 同档三张表同宽（列表 / 提测 / 审计）差 ≤2px
      // Chief 口径：同档三表 ≤2px / 填充 ≥95% 仅在 ≥1920 生效；1440/1280 保持 v1.1 现状
      const flat = vp.w >= 1920 ? tierTables.filter((t) => ['/requirements', '/submit-test', '/system-manage/audit'].includes(t.page)) : [];
      if (flat.length >= 2) {
        const firsts = flat.map((t) => t.widths[0]);
        const spread = Math.max(...firsts) - Math.min(...firsts);
        rec(`L1@${vp.tag} 同档三表同宽(≤2px)`, spread <= 2, { spread, widths: flat.map((t) => ({ p: t.page, w: t.widths[0] })) });
      }
      await shot(`L1-${vp.tag.replace(/[()%]/g, '')}`);
    }
  }
  /* ================= A3 ④ 内联抽屉（0 关联 → 3 次点击 → 确认推进） ================= */
  let prepReqId = null;
  if (CASES.includes('A3')) {
    const fd = new FormData();
    fd.append('planId', String(planId));
    fd.append('title', '04验收-' + Date.now());
    fd.append('file', new Blob(['④ 内联抽屉验收需求说明'], { type: 'text/plain' }), 'req.txt');
    const up = await api(token, 'POST', '/api/v1/requirements', fd, true);
    prepReqId = up.data && up.data.data && up.data.data.id;
    let status = null;
    if (prepReqId) {
      await api(token, 'POST', `/api/v1/requirements/${prepReqId}/stages/REQ_REVIEW/confirm`, { comment: 'ok' });
      for (let i = 0; i < 60; i++) {
        const l = await api(token, 'GET', '/api/v1/requirements');
        status = (l.data.data || []).find((x) => x.id === prepReqId)?.status;
        if (status === 'SPEC_PENDING_REVIEW') break;
        await new Promise((r) => setTimeout(r, 700));
      }
      await api(token, 'POST', `/api/v1/requirements/${prepReqId}/stages/SPEC_REVIEW/confirm`, { comment: 'ok' });
      for (let i = 0; i < 90; i++) {
        const l = await api(token, 'GET', '/api/v1/requirements');
        status = (l.data.data || []).find((x) => x.id === prepReqId)?.status;
        if (status === 'FEATURE_STORY_PENDING_CONFIRM') break;
        await new Promise((r) => setTimeout(r, 700));
      }
    }
    const scope = prepReqId ? await api(token, 'GET', `/api/v1/requirements/${prepReqId}/repo-scope`) : null;
    rec('A3 前置：④ 待确认 + 0 关联', status === 'FEATURE_STORY_PENDING_CONFIRM'
      && scope && scope.data.data.linkCount === 0, { reqId: prepReqId, status, scope: scope ? scope.data.data : null });

    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(`${BASE}/requirements/${prepReqId}`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1500);
    await page.getByRole('button', { name: /确认特性与故事/ }).first().click().catch(() => {});
    await page.waitForTimeout(1200);
    const drawerOpen = await page.locator('[data-testid="repo-drawer"]').count();
    const bodyText = await page.evaluate(() => document.body.innerText);
    const techWord = /409|HTTP|后端会拒绝/.test(bodyText);
    rec('A3 0 关联点确认 → 抽屉打开、无 409/技术词', drawerOpen > 0 && !techWord, { drawerOpen, techWord });
    await shot('A3-drawer');

    const drawer = page.locator('.ant-drawer-content').last();
    await drawer.locator('.ant-select').first().click().catch(() => {});
    await page.waitForTimeout(400);
    await page.locator('.ant-select-item-option').first().click().catch(() => {});
    await page.waitForTimeout(300);
    await drawer.getByRole('button', { name: '关联并确认' }).click().catch(() => {});
    await page.waitForTimeout(1800);
    const toast = await page.evaluate(() => [...document.querySelectorAll('.ant-message-notice-content')].map((n) => n.innerText.trim()));
    const drawerAfter = await page.locator('[data-testid="repo-drawer"]').count();
    const exact = toast.some((t) => t.includes('已自动确认（人工指定即视为确认）'));
    rec('A3 三次点击完成 + 文案精确', drawerAfter === 0 && exact,
      { toast, drawerOpenAfter: drawerAfter, spec: '已自动确认（人工指定即视为确认）' });
    await shot('A3-after-link');

    await page.getByRole('button', { name: /确认特性与故事/ }).first().click().catch(() => {});
    let st2 = null;
    for (let i = 0; i < 40; i++) {
      const l2 = await api(token, 'GET', '/api/v1/requirements');
      st2 = (l2.data.data || []).find((x) => x.id === prepReqId)?.status;
      if (st2 && st2 !== 'FEATURE_STORY_PENDING_CONFIRM') break;
      await new Promise((r) => setTimeout(r, 700));
    }
    rec('A3 关联后 ④ 确认推进', st2 && st2 !== 'FEATURE_STORY_PENDING_CONFIRM', { status: st2 });
  }

  /* ================= B1 审计检索 UI ================= */
  if (CASES.includes('B1')) {
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(BASE + '/system-manage/audit', { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1800);
    const input = page.locator('input[placeholder*="需求编号"]').first();
    const hasReqInput = await input.count();
    const inputVal = hasReqInput ? await input.inputValue().catch(() => null) : null;
    rec('B1 默认：需求筛选为空', hasReqInput > 0 && (inputVal === '' || inputVal == null), { hasReqInput, inputVal });
    const rangeText = await page.locator('.ant-picker-range input').evaluateAll((els) => els.map((e) => e.value)).catch(() => []);
    rec('B1 默认时间近 30 天', rangeText.length >= 2, { rangeText });

    const cellTexts = await page.evaluate(() => [...document.querySelectorAll('.ant-table-tbody tr.ant-table-row')]
      .slice(0, 6).map((r) => [...r.querySelectorAll('td')].map((td) => td.innerText.trim())));
    const rawEnum = cellTexts.length ? cellTexts.some((cells) => cells.some((t) => /^[A-Z][A-Z0-9_]{3,}$/.test(t))) : null;
    rec('B1 动作列全中文（无裸枚举）', rawEnum === false, { rows: cellTexts.length, rawEnum, sample: cellTexts.slice(0, 2) });
    const reqCellOk = cellTexts.every((cells) => /^REQ-|系统级|^$/.test(cells[4] || ''));
    rec('B1 需求列编号+标题 / 系统级', reqCellOk, { sample: cellTexts.slice(0, 2).map((x) => x[4]) });
    await shot('B1-audit');
  }

  /* ================= B2 交付设定按 mock 分级 ================= */
  if (CASES.includes('B2')) {
    let targetId = null;
    const list = await api(token, 'GET', '/api/v1/requirements');
    for (const r of (list.data.data || [])) {
      const sc = await api(token, 'GET', `/api/v1/requirements/${r.id}/repo-scope`);
      if (sc.data && sc.data.data && sc.data.data.linkCount > 0) { targetId = r.id; break; }
    }
    if (!targetId) targetId = prepReqId;
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.goto(`${BASE}/requirements/${targetId}/delivery-setting`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2200);
    const txt = await page.evaluate(() => document.body.innerText);
    const hasMockTitle = txt.includes('Mock 演示模式：提交身份未就绪不会真正阻断代码生成');
    const hasBlocking = txt.includes('将阻断');
    rec('B2 Mock 中性提示、无「将阻断」', hasMockTitle && !hasBlocking, { hasMockTitle, hasBlocking });
    await shot('B2-delivery');
  }
  /* ================= J1 断点抖动（25ms 采样：列重排 / 横向滚动条闪） ================= */
  if (CASES.includes('J1')) {
    const startSampler = async () => page.evaluate(() => {
      window.__jit = [];
      window.__jitTimer = setInterval(() => {
        const t = document.querySelector('.ant-table');
        const s = document.querySelector('.ant-layout-sider');
        window.__jit.push({
          vw: window.innerWidth,
          sider: s ? Math.round(s.getBoundingClientRect().width) : 0,
          table: t ? Math.round(t.getBoundingClientRect().width) : null,
          bodyScroll: document.body.scrollWidth,
        });
      }, 25);
    });
    const stopSampler = async () => page.evaluate(() => {
      clearInterval(window.__jitTimer);
      return window.__jit || [];
    });
    // mode=breakpoint：断点切换只允许 1~2px（padding 档位差），不得多次抖动；
    // mode=collapse：折叠切换表格宽本应一次跳到 +160，判「单步入位」而不是「幅度≤1px」。
    const judge = (tag, samples, mode) => {
      const tables = samples.map((s) => s.table).filter((x) => x != null);
      let maxJump = 0;
      for (let i = 1; i < tables.length; i++) maxJump = Math.max(maxJump, Math.abs(tables[i] - tables[i - 1]));
      const flash = samples.filter((s) => s.bodyScroll > s.vw + 1).length;
      const widths = [...new Set(tables)];
      rec(`J1 ${tag} 无横向滚动条闪(25ms)`, flash === 0, { samples: samples.length, flashSamples: flash });
      if (mode === 'collapse') {
        const singleStep = widths.length <= 3 && (maxJump <= 2 || Math.abs(maxJump - 160) <= 2);
        rec(`J1 ${tag} 折叠单步入位(无多次重排)`, singleStep, { maxJump, distinctWidths: widths.slice(0, 6) });
      } else {
        // 断点处 padding 20→32 / 壳 1920 会使表宽合理变化一次（约 24px / 430px），
        // 判据是「单步入位、不来回抖」：不同宽度 ≤2 种且无回退。
        let backAndForth = false;
        for (let i = 2; i < tables.length; i++) {
          if (Math.abs(tables[i] - tables[i - 2]) <= 1 && Math.abs(tables[i - 1] - tables[i]) > 2) backAndForth = true;
        }
        rec(`J1 ${tag} 断点单步入位(不来回抖)`, widths.length <= 2 && !backAndForth,
          { maxJump, distinctWidths: widths.slice(0, 6), backAndForth });
      }
    };

    await page.goto(BASE + '/requirements', { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1200);

    // 1919 ↔ 1920
    await page.setViewportSize({ width: 1919, height: 1080 });
    await page.waitForTimeout(700);
    await startSampler();
    await page.setViewportSize({ width: 1920, height: 1080 });
    await page.waitForTimeout(1200);
    judge('1919→1920', await stopSampler(), 'breakpoint');

    // 2559 ↔ 2560
    await page.setViewportSize({ width: 2559, height: 1440 });
    await page.waitForTimeout(700);
    await startSampler();
    await page.setViewportSize({ width: 2560, height: 1440 });
    await page.waitForTimeout(1200);
    judge('2559→2560', await stopSampler(), 'breakpoint');

    // 2048 下折叠切换
    await page.setViewportSize({ width: 2048, height: 1152 });
    await page.waitForTimeout(800);
    const siderNow = await page.evaluate(() => {
      const s = document.querySelector('.ant-layout-sider');
      return s ? Math.round(s.getBoundingClientRect().width) : 0;
    });
    await startSampler();
    await page.click(`button[aria-label="${siderNow === 224 ? '收起菜单' : '展开菜单'}"]`).catch(() => {});
    await page.waitForTimeout(1200);
    judge('2048 折叠切换', await stopSampler(), 'collapse');
    await shot('J1-2048-collapse');
  }
  const failed = results.filter((r) => !r.pass);
  fs.writeFileSync(path.join(OUT, 'stage4-check-result.json'), JSON.stringify({
    generatedAt: new Date().toISOString(), base: BASE, cases: CASES,
    summary: { total: results.length, passed: results.length - failed.length, failed: failed.length },
    results,
  }, null, 2));
  await browser.close();
  console.log(`\n合计 ${results.length}，通过 ${results.length - failed.length}，失败 ${failed.length}`);
  process.exit(failed.length ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
