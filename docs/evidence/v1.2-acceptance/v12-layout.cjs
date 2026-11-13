/* v1.2 第四遍：页头高度 .layout-header + 三档表格宽度复核 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const BASE = process.env.BASE || 'http://127.0.0.1:8080';
const OUT = __dirname;
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const results = [];
const rec = (c, pass, d) => { results.push({ case: c, pass, detail: d }); console.log(`${pass ? 'PASS' : 'FAIL'}  ${c}  ${JSON.stringify(d)}`); };

const PAGES = [
  { name: '工作台', p: '/todos' },
  { name: '需求管理', p: '/requirements' },
  { name: '提测管理', p: '/submit-test' },
  { name: '迭代管理', p: '/sprints' },
  { name: '投产计划', p: '/release' },
  { name: '计划管理', p: '/plans' },
  { name: '用户管理', p: '/system' },
  { name: '审计日志', p: '/system-manage/audit' },
];

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, channel: 'msedge', args: ['--no-sandbox'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input#username, input[name="username"]', 'admin');
  await page.fill('input#password, input[name="password"]', '123456');
  await page.click('button[type="submit"], button:has-text("登录")');
  await page.waitForFunction(() => !location.pathname.includes('/login'), { timeout: 20000 });

  const out = {};
  for (const vp of [{ k: '1440', w: 1440, h: 900 }, { k: '2048', w: 2048, h: 1152 }, { k: '2560', w: 2560, h: 1440 }]) {
    await page.setViewportSize({ width: vp.w, height: vp.h });
    out[vp.k] = {};
    for (const pg of PAGES) {
      await page.goto(BASE + pg.p, { waitUntil: 'networkidle' });
      await page.waitForTimeout(450);
      const d = await page.evaluate(() => {
        const R = (el) => (el ? el.getBoundingClientRect() : null);
        const header = document.querySelector('.layout-header, [data-testid="topbar"]');
        const badge = document.querySelector('[data-testid="ai-mode-badge"], .ai-mode-badge');
        const shell = document.querySelector('.content-shell');
        const tables = [...document.querySelectorAll('.ant-table-wrapper .ant-table, .ant-table')].map((t) => {
          const tbl = t.querySelector('table');
          return tbl ? Math.round(R(tbl).width) : null;
        }).filter((x) => x !== null);
        const pagItems = [...document.querySelectorAll('.ant-pagination li.ant-pagination-item')];
        return {
          headerH: header ? Math.round(R(header).height) : null,
          headerOverflowRight: header ? Math.round(R(header).right - window.innerWidth) : null,
          badgeH: badge ? Math.round(R(badge).height) : null,
          badgeClipped: badge ? (badge.scrollWidth > badge.clientWidth + 1) : null,
          shellW: shell ? Math.round(R(shell).width) : null,
          tables: [...new Set(tables)],
          pagItemH: [...new Set(pagItems.map((i) => Math.round(i.getBoundingClientRect().height)))],
          pagFont: [...new Set(pagItems.map((i) => getComputedStyle(i).fontSize))],
          docOverflow: Math.max(0, document.documentElement.scrollWidth - document.documentElement.clientWidth),
        };
      });
      out[vp.k][pg.name] = d;
    }
  }
  for (const vp of Object.keys(out)) {
    for (const [name, d] of Object.entries(out[vp])) {
      if (d.headerH !== null) rec(`${vp} ${name} 页头 56px`, d.headerH === 56, { headerH: d.headerH });
      rec(`${vp} ${name} 无横向溢出`, d.docOverflow === 0, { docOverflow: d.docOverflow });
      if (d.pagItemH.length) rec(`${vp} ${name} 分页 32px/14px`, d.pagItemH.every((h) => h === 32) && d.pagFont.every((f) => f === '14px'), { h: d.pagItemH, f: d.pagFont });
    }
  }
  fs.writeFileSync(path.join(OUT, 'layout-v2.json'), JSON.stringify(out, null, 2));
  const pass = results.filter((r) => r.pass).length;
  console.log(`\n==== ${pass}/${results.length} PASS ====`);
  await browser.close();
})().catch((e) => { console.error(e); process.exit(2); });
