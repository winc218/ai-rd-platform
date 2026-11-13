/* 页头变矮根因：哪一行内容撑破了 56px 固定高度 */
const { chromium } = require('playwright-core');
const BASE = 'http://127.0.0.1:8080';
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, channel: 'msedge', args: ['--no-sandbox'] });
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input#username, input[name="username"]', 'admin');
  await page.fill('input#password, input[name="password"]', '123456');
  await page.click('button[type="submit"], button:has-text("登录")');
  await page.waitForFunction(() => !location.pathname.includes('/login'), { timeout: 20000 });

  for (const p of ['/sprints', '/submit-test', '/system-manage/audit', '/requirements']) {
    await page.goto(BASE + p, { waitUntil: 'networkidle' });
    await page.waitForTimeout(1500);
    const d = await page.evaluate(() => {
      const h = document.querySelector('.layout-header');
      const cs = getComputedStyle(h);
      const kids = [...h.children].map((k) => {
        const r = k.getBoundingClientRect();
        const ks = getComputedStyle(k);
        return { cls: k.className.slice(0, 50), h: Math.round(r.height), w: Math.round(r.width), top: Math.round(r.top),
          fontSize: ks.fontSize, lineHeight: ks.lineHeight, overflowX: ks.overflowX,
          scrollH: k.scrollHeight, clientH: k.clientHeight, wrap: k.scrollHeight > k.clientHeight + 1,
          text: (k.innerText || '').replace(/\s+/g, ' ').slice(0, 60) };
      });
      return { path: location.pathname, headerH: Math.round(h.getBoundingClientRect().height), cssH: cs.height,
        overflow: cs.overflow, alignItems: cs.alignItems, flexWrap: cs.flexWrap,
        display: cs.display, kids };
    });
    console.log(JSON.stringify(d, null, 1));
  }
  await browser.close();
})().catch((e) => { console.error(e); process.exit(2); });
