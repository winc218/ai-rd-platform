/* v1.2 终验：三档布局 + 徽标 + 表格 + 分页 + 折叠侧栏（8080 v6） */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const BASE = process.env.BASE || 'http://127.0.0.1:8080';
const OUT = __dirname;
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const results = [];
const rec = (c, pass, d) => { results.push({ case: c, pass, detail: d }); if (!pass) console.log(`FAIL  ${c}  ${JSON.stringify(d)}`); };

const PAGES = [
  { n: '工作台', p: '/todos' }, { n: '需求管理', p: '/requirements' },
  { n: '提测管理', p: '/submit-test' }, { n: '迭代管理', p: '/sprints' },
  { n: '投产计划', p: '/release' }, { n: '计划管理', p: '/plans' },
  { n: '用户管理', p: '/system' }, { n: '审计日志', p: '/system-manage/audit' },
];

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, channel: 'msedge', args: ['--no-sandbox'] });
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input#username, input[name="username"]', 'admin');
  await page.fill('input#password, input[name="password"]', '123456');
  await page.click('button[type="submit"], button:has-text("登录")');
  await page.waitForFunction(() => !location.pathname.includes('/login'), { timeout: 20000 });

  const data = {};
  for (const vp of [{ k: '1440', w: 1440, h: 900 }, { k: '2048', w: 2048, h: 1152 }, { k: '2560', w: 2560, h: 1440 }]) {
    await page.setViewportSize({ width: vp.w, height: vp.h });
    data[vp.k] = {};
    for (const pg of PAGES) {
      await page.goto(BASE + pg.p, { waitUntil: 'networkidle' });
      await page.waitForTimeout(1000);
      const d = await page.evaluate(() => {
        const R = (e) => (e ? e.getBoundingClientRect() : null);
        const h = document.querySelector('.layout-header');
        const badge = document.querySelector('[data-testid="ai-mode-badge"], .ai-mode-badge');
        const shell = document.querySelector('.content-shell');
        const tbls = [...new Set([...document.querySelectorAll('.ant-table table')].map((t) => Math.round(R(t).width)))];
        const pag = [...document.querySelectorAll('.ant-pagination')];
        return {
          headerH: h ? Math.round(R(h).height) : null,
          badge: badge ? { h: Math.round(R(badge).height), text: (badge.innerText || '').replace(/\s+/g, ' ').trim(),
            clip: badge.scrollWidth > badge.clientWidth + 1 || badge.scrollHeight > badge.clientHeight + 1,
            ws: getComputedStyle(badge).whiteSpace, bg: getComputedStyle(badge).backgroundColor, fg: getComputedStyle(badge).color } : null,
          shellW: shell ? Math.round(R(shell).width) : null,
          tables: tbls,
          pag: pag.map((p) => ({
            itemH: [...new Set([...p.querySelectorAll('li.ant-pagination-item')].map((i) => Math.round(R(i).height)))],
            font: [...new Set([...p.querySelectorAll('li.ant-pagination-item')].map((i) => getComputedStyle(i).fontSize))],
            size: (p.querySelector('.ant-pagination-options .ant-select-selection-item') || {}).innerText,
            total: (p.querySelector('.ant-pagination-total-text') || {}).innerText,
          })),
          overflow: Math.max(0, document.documentElement.scrollWidth - document.documentElement.clientWidth),
        };
      });
      data[vp.k][pg.n] = d;
      rec(`${vp.k} ${pg.n} 页头 56px`, d.headerH === 56, { headerH: d.headerH });
      rec(`${vp.k} ${pg.n} 无横向溢出`, d.overflow === 0, { overflow: d.overflow });
      if (d.badge) rec(`${vp.k} ${pg.n} 徽标22px不换行不裁切`, d.badge.h === 22 && !d.badge.clip && d.badge.ws === 'nowrap', d.badge);
      for (const p of d.pag) {
        if (p.itemH.length) rec(`${vp.k} ${pg.n} 分页32px/14px/每页10`, p.itemH.every((x) => x === 32) && p.font.every((x) => x === '14px') && (!p.size || p.size === '10 条/页'), p);
      }
    }
  }

  // 折叠侧栏
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto(BASE + '/requirements', { waitUntil: 'networkidle' });
  await page.waitForTimeout(600);
  const b4 = await page.evaluate(() => ({ s: Math.round(document.querySelector('.content-shell').getBoundingClientRect().width),
    side: Math.round(document.querySelector('.ant-layout-sider').getBoundingClientRect().width) }));
  const trig = await page.$('.ant-layout-sider-trigger, [data-testid="sider-toggle"], .sider-toggle, .ant-layout-sider-zero-width-trigger');
  let af = null;
  if (trig) {
    await trig.click();
    await page.waitForTimeout(700);
    af = await page.evaluate(() => ({ s: Math.round(document.querySelector('.content-shell').getBoundingClientRect().width),
      side: Math.round(document.querySelector('.ant-layout-sider').getBoundingClientRect().width) }));
  }
  rec('折叠侧栏：收起后内容变宽', !!af && af.s > b4.s && af.side < b4.side, { before: b4, after: af, triggerFound: !!trig });

  fs.writeFileSync(path.join(OUT, 'final-layout.json'), JSON.stringify({ data, results }, null, 2));
  const pass = results.filter((r) => r.pass).length;
  console.log(`\n==== ${pass}/${results.length} PASS, ${results.length - pass} FAIL ====`);
  await browser.close();
})().catch((e) => { console.error(e); process.exit(2); });
