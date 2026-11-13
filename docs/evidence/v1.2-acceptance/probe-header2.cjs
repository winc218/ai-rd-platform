/* 页头高度复测：充分等待 + 多次采样，排除加载时序 */
const { chromium } = require('playwright-core');
const BASE = 'http://127.0.0.1:8080';
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const results = [];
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

  for (const vp of [{ k: '1440', w: 1440, h: 900 }, { k: '2048', w: 2048, h: 1152 }, { k: '2560', w: 2560, h: 1440 }]) {
    await page.setViewportSize({ width: vp.w, height: vp.h });
    for (const pg of PAGES) {
      await page.goto(BASE + pg.p, { waitUntil: 'networkidle' });
      // 三次采样，取稳定值
      const samples = [];
      for (let i = 0; i < 3; i++) {
        await page.waitForTimeout(900);
        samples.push(await page.evaluate(() => {
          const el = document.querySelector('.layout-header');
          if (!el) return null;
          const r = el.getBoundingClientRect();
          const cs = getComputedStyle(el);
          return { h: Math.round(r.height), cssH: cs.height, minH: cs.minHeight, boxSizing: cs.boxSizing,
            badgeH: (() => { const b = document.querySelector('[data-testid="ai-mode-badge"], .ai-mode-badge'); return b ? Math.round(b.getBoundingClientRect().height) : null; })(),
            overflow: (() => { const b = document.querySelector('[data-testid="ai-mode-badge"], .ai-mode-badge'); return b ? b.scrollHeight > b.clientHeight + 1 : null; })() };
        }));
      }
      const last = samples[samples.length - 1];
      results.push({ vp: vp.k, page: pg.n, samples: samples.map((s) => s && s.h), final: last });
      console.log(`${vp.k} ${pg.n} -> hs=${samples.map((s) => s && s.h).join(',')} cssH=${last && last.cssH} minH=${last && last.minH} box=${last && last.boxSizing} badge=${last && last.badgeH} clip=${last && last.overflow}`);
    }
  }
  require('fs').writeFileSync(__dirname + '/header-probe2.json', JSON.stringify(results, null, 2));
  await browser.close();
})().catch((e) => { console.error(e); process.exit(2); });
