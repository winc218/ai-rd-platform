const { chromium } = require('playwright-core');
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const BASE = 'http://127.0.0.1:8080';

(async () => {
  const browser = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' });
  const page = await ctx.newPage();
  await page.goto(BASE + '/login');
  await page.waitForTimeout(500);
  await page.click('button[type=submit]');
  await page.waitForURL('**/todos');
  await page.waitForTimeout(1200);

  const tokens = await page.evaluate(() => {
    const cs = (sel, props) => {
      const el = document.querySelector(sel);
      if (!el) return null;
      const s = getComputedStyle(el);
      const o = {};
      props.forEach(p => o[p] = s[p]);
      return o;
    };
    return {
      body: cs('body', ['fontFamily', 'fontSize', 'color', 'background']),
      link: cs('a', ['color', 'fontSize']),
      primaryBtn: cs('.ant-btn-primary', ['background', 'color', 'height', 'borderRadius', 'fontSize', 'boxShadow']),
      normalBtn: cs('.ant-btn-default', ['background', 'color', 'height', 'borderRadius', 'borderColor']),
      sider: cs('.layout-sider', ['background', 'width']),
      header: cs('.layout-header', ['height', 'background', 'boxShadow']),
      pageTitle: cs('.page-title', ['fontSize', 'fontWeight', 'color', 'lineHeight']),
      pageSub: cs('.page-sub', ['fontSize', 'color', 'lineHeight']),
      tag: cs('.ant-tag', ['color', 'background', 'borderColor', 'fontSize', 'borderRadius', 'height']),
      tableHead: cs('.ant-table-thead th', ['background', 'color', 'fontSize', 'fontWeight', 'padding', 'height']),
      tableCell: cs('.ant-table-tbody td', ['fontSize', 'color', 'padding', 'height']),
      card: cs('.ant-card', ['borderRadius', 'boxShadow', 'borderColor']),
      menuItem: cs('.ant-menu-item', ['height', 'fontSize', 'color']),
      alert: cs('.ant-alert', ['borderRadius', 'fontSize']),
    };
  });
  console.log('TOKENS', JSON.stringify(tokens, null, 2));

  const measure = async (path, name) => {
    await page.goto(BASE + path, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1000);
    const m = await page.evaluate(() => {
      const scrollers = Array.from(document.querySelectorAll('.ant-table-content, .ant-table-body, .ant-table'))
        .map(el => ({ cls: el.className.toString().slice(0, 40), cw: el.clientWidth, sw: el.scrollWidth }))
        .filter(x => x.sw > x.cw + 1);
      const steps = document.querySelector('.ant-steps');
      const stepInfo = steps ? Array.from(document.querySelectorAll('.ant-steps-item')).map(it => {
        const t = it.querySelector('.ant-steps-item-title');
        const tail = it.querySelector('.ant-steps-item-tail');
        const r = it.getBoundingClientRect();
        return {
          w: Math.round(r.width),
          titleW: t ? Math.round(t.getBoundingClientRect().width) : null,
          titleSW: t ? t.scrollWidth : null,
          text: (t ? t.textContent : '').trim().slice(0, 20),
          overflow: t ? t.scrollWidth > t.clientWidth + 1 : false,
        };
      }) : null;
      return { path: location.pathname, tableOverflow: scrollers.slice(0, 5), steps: stepInfo, stepsCount: stepInfo ? stepInfo.length : 0 };
    });
    console.log('MEASURE', name, JSON.stringify(m));
  };

  await measure('/requirements', 'requirements-1440');
  await page.click('text=平铺视图').catch(() => {});
  await page.waitForTimeout(500);

  const reqs = await page.evaluate(async () => (await (await fetch('/api/v1/requirements?archived=false', { headers: { Authorization: 'Bearer ' + localStorage.getItem('aird_token') } })).json()).data);
  const r4 = reqs.find(r => String(r.status).startsWith('FEATURE_STORY')) || reqs[0];
  await measure('/requirements/' + r4.id, 'detail-1440');
  await measure('/system-manage/users', 'users-1440');
  await measure('/system-manage/audit', 'audit-1440');

  const ctx2 = await browser.newContext({ viewport: { width: 1280, height: 800 }, storageState: await ctx.storageState(), locale: 'zh-CN' });
  const p2 = await ctx2.newPage();
  const measure2 = async (path, name) => {
    await p2.goto(BASE + path, { waitUntil: 'domcontentloaded' });
    await p2.waitForTimeout(1000);
    const m = await p2.evaluate(() => {
      const scrollers = Array.from(document.querySelectorAll('.ant-table-content, .ant-table-body, .ant-table'))
        .map(el => ({ cls: el.className.toString().slice(0, 40), cw: el.clientWidth, sw: el.scrollWidth }))
        .filter(x => x.sw > x.cw + 1);
      const steps = document.querySelector('.ant-steps');
      const stepInfo = steps ? Array.from(document.querySelectorAll('.ant-steps-item')).map(it => {
        const t = it.querySelector('.ant-steps-item-title');
        return { w: Math.round(it.getBoundingClientRect().width), text: (t ? t.textContent : '').trim().slice(0, 20), overflow: t ? t.scrollWidth > t.clientWidth + 1 : false };
      }) : null;
      const title = document.querySelector('.page-title');
      return {
        tableOverflow: scrollers.slice(0, 5),
        steps: stepInfo,
        pageTitleClipped: title ? title.scrollWidth > title.clientWidth + 1 : null,
        bodyOverflowX: document.documentElement.scrollWidth - innerWidth,
      };
    });
    console.log('MEASURE1280', name, JSON.stringify(m));
  };
  await measure2('/requirements', 'requirements-1280');
  await measure2('/requirements/' + r4.id, 'detail-1280');
  await measure2('/system-manage/users', 'users-1280');
  await measure2('/system-manage/audit', 'audit-1280');
  await p2.goto(BASE + '/requirements', { waitUntil: 'domcontentloaded' });
  await p2.waitForTimeout(800);
  await p2.screenshot({ path: __dirname + '/1280-flat.png' });
  await browser.close();
})();
