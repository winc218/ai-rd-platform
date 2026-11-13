/* 排查：页头高度为何在某些页面 <56 */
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

  for (const p of ['/todos', '/submit-test', '/sprints', '/system-manage/audit', '/requirements']) {
    await page.goto(BASE + p, { waitUntil: 'networkidle' });
    await page.waitForTimeout(1200);
    const d = await page.evaluate(() => {
      const hs = [...document.querySelectorAll('.layout-header, [data-testid="topbar"]')].map((el) => {
        const r = el.getBoundingClientRect();
        const cs = getComputedStyle(el);
        return { cls: el.className, h: Math.round(r.height), top: Math.round(r.top), padTop: cs.paddingTop, padBot: cs.paddingBottom,
          minH: cs.minHeight, children: el.children.length, innerH: el.querySelector('.topbar-inner') ? Math.round(el.querySelector('.topbar-inner').getBoundingClientRect().height) : null };
      });
      return { url: location.pathname, count: hs.length, hs };
    });
    console.log(JSON.stringify(d, null, 1));
  }
  await browser.close();
})().catch((e) => { console.error(e); process.exit(2); });
