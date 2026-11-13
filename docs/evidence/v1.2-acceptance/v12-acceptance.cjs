/* v1.2 验收 · 第一部分（不依赖真 key）
 * 用法：node v12-acceptance.cjs --base=http://127.0.0.1:8080
 * 只读：不重启服务、不改数据（除登录）。
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const argv = Object.fromEntries(process.argv.slice(2).map((a) => {
  const m = a.match(/^--([^=]+)=(.*)$/);
  return m ? [m[1], m[2]] : [a.replace(/^--/, ''), 'true'];
}));
const BASE = argv.base || 'http://127.0.0.1:8080';
const OUT = __dirname;
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const results = [];
const rec = (c, pass, detail) => {
  results.push({ case: c, pass, detail });
  console.log(`${pass ? 'PASS' : 'FAIL'}  ${c}  ${JSON.stringify(detail)}`);
};

const VIEWPORTS = [
  { key: '1440', w: 1440, h: 900 },
  { key: '2048', w: 2048, h: 1152 },
  { key: '2560', w: 2560, h: 1440 },
];

const PROBE_LAYOUT = () => {
  const r = (el) => (el ? el.getBoundingClientRect() : null);
  const header = document.querySelector('.app-header, header, .top-bar, .ant-layout-header');
  const badge = document.querySelector('[data-testid="ai-mode-badge"], .ai-mode-badge');
  const br = r(badge);
  const tables = [...document.querySelectorAll('.ant-table')].map((t) => {
    const tbl = t.querySelector('table');
    return {
      wrapW: Math.round(r(t).width),
      tableW: tbl ? Math.round(r(tbl).width) : null,
      cls: t.className.slice(0, 60),
    };
  });
  const shell = document.querySelector('.content-shell') || document.querySelector('.ant-layout-content');
  const docOverflow = Math.max(0, document.documentElement.scrollWidth - document.documentElement.clientWidth);
  return {
    vw: window.innerWidth,
    headerH: header ? Math.round(r(header).height) : null,
    badge: badge ? {
      text: (badge.innerText || '').replace(/\s+/g, ' ').trim(),
      h: Math.round(br.height), w: Math.round(br.width),
      x: Math.round(br.left), right: Math.round(br.right),
      fontSize: getComputedStyle(badge).fontSize,
      whiteSpace: getComputedStyle(badge).whiteSpace,
      wrapped: br.height > 26,
      clipped: badge.scrollWidth > badge.clientWidth + 1 || badge.scrollHeight > badge.clientHeight + 1,
      bg: getComputedStyle(badge).backgroundColor,
      fg: getComputedStyle(badge).color,
    } : null,
    shellW: shell ? Math.round(r(shell).width) : null,
    tables,
    docOverflow,
    bodyScrollW: document.documentElement.scrollWidth,
    bodyClientW: document.documentElement.clientWidth,
  };
};

const PROBE_PAGINATION = () => {
  const ps = [...document.querySelectorAll('.ant-pagination')];
  return ps.map((p) => {
    const items = [...p.querySelectorAll('li.ant-pagination-item')];
    const sizeSel = p.querySelector('.ant-pagination-options .ant-select-selection-item');
    const totalText = p.querySelector('.ant-pagination-total-text');
    return {
      itemHeights: [...new Set(items.map((i) => Math.round(i.getBoundingClientRect().height)))],
      fontSizes: [...new Set(items.map((i) => getComputedStyle(i).fontSize))],
      pageSizeText: sizeSel ? (sizeSel.innerText || '').trim() : null,
      hasJumper: !!p.querySelector('.ant-pagination-options-quick-jumper'),
      totalText: totalText ? totalText.innerText.replace(/\s+/g, ' ').trim() : null,
      inCard: !!p.closest('.ant-card, .page-card'),
      afterTable: !!(p.closest('.ant-table-wrapper') || p.closest('.ant-card-body')),
    };
  });
};

(async () => {
  fs.mkdirSync(OUT, { recursive: true });
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, channel: 'msedge', args: ['--no-sandbox'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(String(e).slice(0, 200)));

  // ---- 登录 ----
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input#username, input[name="username"], input[placeholder*="用户"]', 'admin');
  await page.fill('input#password, input[name="password"], input[type="password"]', '123456');
  await page.click('button[type="submit"], button:has-text("登录")');
  await page.waitForFunction(() => !location.pathname.includes('/login'), { timeout: 20000 });
  rec('登录 admin 成功', true, { url: page.url() });

  // ---- 各角色登录 ----
  for (const u of ['reqm', 'dev', 'qa', 'biz']) {
    const c2 = await browser.newContext({ viewport: { width: 1440, height: 900 } });
    const p2 = await c2.newPage();
    try {
      await p2.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
      await p2.fill('input#username, input[name="username"], input[placeholder*="用户"]', u);
      await p2.fill('input#password, input[name="password"], input[type="password"]', '123456');
      await p2.click('button[type="submit"], button:has-text("登录")');
      await p2.waitForFunction(() => !location.pathname.includes('/login'), { timeout: 20000 });
      rec(`登录 ${u} 成功`, true, { url: p2.url() });
    } catch (e) {
      rec(`登录 ${u} 成功`, false, { err: String(e).slice(0, 160) });
    }
    await c2.close();
  }

  // ---- 三档布局 ----
  const pages = [
    { name: '工作台', p: '/todos' },
    { name: '需求管理', p: '/requirements' },
    { name: '提测管理', p: '/submit-test' },
    { name: '迭代管理', p: '/sprints' },
    { name: '投产计划', p: '/release' },
    { name: '计划管理', p: '/plans' },
    { name: '用户管理', p: '/system' },
  ];
  const layoutOut = {};
  for (const vp of VIEWPORTS) {
    await page.setViewportSize({ width: vp.w, height: vp.h });
    layoutOut[vp.key] = {};
    for (const pg of pages) {
      await page.goto(BASE + pg.p, { waitUntil: 'networkidle' });
      await page.waitForTimeout(400);
      const d = await page.evaluate(PROBE_LAYOUT);
      const pag = await page.evaluate(PROBE_PAGINATION);
      layoutOut[vp.key][pg.name] = { ...d, pagination: pag };
      if (d.headerH !== null) rec(`${vp.key} ${pg.name} 页头 56px`, d.headerH === 56, { headerH: d.headerH });
      rec(`${vp.key} ${pg.name} 无横向溢出`, d.docOverflow <= 0, { docOverflow: d.docOverflow, scrollW: d.bodyScrollW, clientW: d.bodyClientW });
      if (d.badge) {
        rec(`${vp.key} ${pg.name} 徽标 22px 不换行不裁切`,
          d.badge.h === 22 && !d.badge.wrapped && !d.badge.clipped,
          { h: d.badge.h, whiteSpace: d.badge.whiteSpace, wrapped: d.badge.wrapped, clipped: d.badge.clipped, text: d.badge.text });
      }
      if (pag.length) {
        const ok = pag.every((x) => x.itemHeights.every((h) => h === 32) && x.fontSizes.every((f) => f === '14px') && (!x.pageSizeText || x.pageSizeText === '10 条/页'));
        rec(`${vp.key} ${pg.name} 分页 32px/字号14/每页10`, ok, pag.map((x) => ({ h: x.itemHeights, f: x.fontSizes, size: x.pageSizeText, total: x.totalText, jumper: x.hasJumper })));
      }
      await page.screenshot({ path: path.join(OUT, `layout-${vp.key}-${pg.p.replace(/\//g, '_')}.png`), fullPage: false });
    }
  }

  // ---- 折叠侧栏 ----
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto(BASE + '/requirements', { waitUntil: 'networkidle' });
  await page.waitForTimeout(500);
  const beforeShell = await page.evaluate(() => {
    const s = document.querySelector('.content-shell') || document.querySelector('.ant-layout-content');
    const sider = document.querySelector('.ant-layout-sider');
    return { shellW: s ? Math.round(s.getBoundingClientRect().width) : null, siderW: sider ? Math.round(sider.getBoundingClientRect().width) : null };
  });
  const toggle = await page.$('.ant-layout-sider-trigger, [data-testid="sider-toggle"], .sider-toggle');
  let afterShell = null;
  if (toggle) {
    await toggle.click();
    await page.waitForTimeout(600);
    afterShell = await page.evaluate(() => {
      const s = document.querySelector('.content-shell') || document.querySelector('.ant-layout-content');
      const sider = document.querySelector('.ant-layout-sider');
      return { shellW: s ? Math.round(s.getBoundingClientRect().width) : null, siderW: sider ? Math.round(sider.getBoundingClientRect().width) : null };
    });
  }
  rec('折叠侧栏：收起后内容区变宽、侧栏变窄', !!afterShell && afterShell.shellW > beforeShell.shellW && afterShell.siderW < beforeShell.siderW,
    { before: beforeShell, after: afterShell, toggleFound: !!toggle });
  await page.screenshot({ path: path.join(OUT, 'sider-collapsed-1440.png') });

  // ---- 需求详情：执行留痕卡 + 签名条 ----
  const reqs = await page.evaluate(async () => {
    const t = localStorage.getItem('aird_token') || localStorage.getItem('token') || localStorage.getItem('accessToken');
    const r = await fetch('/api/v1/requirements', { headers: { Authorization: 'Bearer ' + t } });
    const j = await r.json();
    return (j.data || []).map((x) => ({ id: x.id, status: x.status, title: x.title }));
  });
  rec('需求列表接口可用', reqs.length > 0, { count: reqs.length, first: reqs[0] });

  const detailProbe = {};
  for (const rq of reqs.slice(0, 3)) {
    await page.goto(`${BASE}/requirements/${rq.id}`, { waitUntil: 'networkidle' });
    await page.waitForTimeout(900);
    const tabs = await page.$$eval('.ant-tabs-tab', (els) => els.map((e) => (e.innerText || '').trim()));
    let card = null;
    if (tabs.some((t) => t.includes('操作记录'))) {
      await page.click('.ant-tabs-tab:has-text("操作记录")');
      await page.waitForTimeout(1200);
      card = await page.evaluate(() => {
        const cards = [...document.querySelectorAll('.ant-card')];
        const c = cards.find((x) => (x.innerText || '').includes('AI 执行记录'));
        if (!c) return null;
        const tbl = c.querySelector('.ant-table');
        const rows = [...c.querySelectorAll('tbody tr.ant-table-row')];
        const heads = [...c.querySelectorAll('thead th')].map((th) => (th.innerText || '').trim()).filter(Boolean);
        return {
          found: true,
          title: (c.querySelector('.ant-card-head-title') || {}).innerText || '',
          headCols: heads,
          rowCount: rows.length,
          emptyText: (c.querySelector('.ant-empty-description') || {}).innerText || null,
          text: (c.innerText || '').replace(/\s+/g, ' ').slice(0, 400),
          hasTable: !!tbl,
        };
      });
      await page.screenshot({ path: path.join(OUT, `detail-${rq.id}-history.png`) });
    }
    // 签名条
    const sig = await page.evaluate(() => {
      const bars = [...document.querySelectorAll('[data-testid="artifact-signature"], .artifact-signature-bar, .ai-signature')];
      return bars.map((b) => ({ text: (b.innerText || '').replace(/\s+/g, ' ').trim(), h: Math.round(b.getBoundingClientRect().height) }));
    });
    detailProbe[rq.id] = { tabs, card, sig, status: rq.status };
  }
  fs.writeFileSync(path.join(OUT, 'detail-probe.json'), JSON.stringify(detailProbe, null, 2));

  const anyCard = Object.values(detailProbe).find((x) => x.card && x.card.found);
  rec('需求详情「操作记录」页签内 AI 执行记录卡可渲染', !!anyCard, anyCard ? anyCard.card : { detailProbe });
  if (anyCard) {
    rec('留痕卡表头含 H1–H4 四列（模型/token/耗时/Skill）',
      ['模型', '输入', '输出', '耗时', 'Skill'].every((k) => anyCard.card.headCols.some((h) => h.includes(k))),
      { headCols: anyCard.card.headCols });
  }

  fs.writeFileSync(path.join(OUT, 'layout-probe.json'), JSON.stringify(layoutOut, null, 2));
  fs.writeFileSync(path.join(OUT, 'page-errors.json'), JSON.stringify(errors, null, 2));
  fs.writeFileSync(path.join(OUT, 'results.json'), JSON.stringify(results, null, 2));

  const pass = results.filter((r) => r.pass).length;
  const fail = results.filter((r) => !r.pass).length;
  console.log(`\n==== ${pass}/${results.length} PASS, ${fail} FAIL ====`);
  await browser.close();
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
