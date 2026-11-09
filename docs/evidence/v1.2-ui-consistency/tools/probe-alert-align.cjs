/* 一次性探针：提测页说明条与表格内容的左边界对齐差 */
const { chromium } = require('playwright-core');
const BASE = 'http://127.0.0.1:8080';
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';

(async () => {
  const browser = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true, args: ['--disable-gpu'] });
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[placeholder="账号"]', 'admin').catch(() => {});
  await page.fill('input[placeholder="密码"]', '123456').catch(() => {});
  await page.click('button[type=submit]');
  await page.waitForFunction(() => !location.pathname.includes('/login'), null, { timeout: 20000 }).catch(() => {});
  await page.goto(BASE + '/submit-test', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1800);
  const out = await page.evaluate(() => {
    const txtLeft = (el) => {
      const range = document.createRange();
      range.selectNodeContents(el);
      const rects = [...range.getClientRects()].filter((r) => r.width > 1);
      return rects.length ? Math.round(Math.min(...rects.map((r) => r.left))) : null;
    };
    const box = (el) => Math.round(el.getBoundingClientRect().left);
    const card = document.querySelector('.page-card');
    const table = document.querySelector('.ant-table');
    const th = document.querySelector('.ant-table-thead th');
    const alerts = [...document.querySelectorAll('.alert-blue-note, .alert-purple-note')].map((el) => ({
      cls: el.className,
      boxLeft: box(el),
      textLeft: txtLeft(el),
      paddingLeft: getComputedStyle(el).paddingLeft,
    }));
    return {
      cardLeft: card ? box(card) : null,
      cardPaddingLeft: card ? getComputedStyle(card).paddingLeft : null,
      tableLeft: table ? box(table) : null,
      thBoxLeft: th ? box(th) : null,
      thTextLeft: th ? txtLeft(th) : null,
      alerts,
      pageTitleLeft: txtLeft(document.querySelector('.page-title, h1, h2') || document.body),
    };
  });
  console.log(JSON.stringify(out, null, 2));
  await browser.close();
})().catch((e) => { console.error(e); process.exit(2); });
