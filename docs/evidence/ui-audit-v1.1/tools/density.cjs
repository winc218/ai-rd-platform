const { chromium } = require('playwright-core');
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const BASE = 'http://127.0.0.1:8080';

(async () => {
  const browser = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' });
  const page = await ctx.newPage();
  await page.goto(BASE + '/login'); await page.waitForTimeout(500);
  await page.click('button[type=submit]'); await page.waitForURL('**/todos'); await page.waitForTimeout(1200);
  const reqs = await page.evaluate(async () => (await (await fetch('/api/v1/requirements?archived=false', { headers: { Authorization: 'Bearer ' + localStorage.getItem('aird_token') } })).json()).data);
  const r4 = reqs.find(r => String(r.status).startsWith('FEATURE_STORY')) || reqs[0];

  const pages = [
    ['/todos', '工作台'], ['/requirements', '需求管理'], ['/requirements/' + r4.id, '需求详情'],
    ['/requirements/' + r4.id + '/delivery-setting', '仓库与交付设定'], ['/plans', '需求计划'],
    ['/submit-test', '提测管理'], ['/release', '投产计划'], ['/skill-manage', 'Skill 管理'],
    ['/repos', '仓库管理'], ['/system-manage/users', '系统管理-用户'], ['/system-manage/audit', '系统管理-审计'],
  ];
  for (const [p, name] of pages) {
    await page.goto(BASE + p, { waitUntil: 'domcontentloaded' }); await page.waitForTimeout(1000);
    const m = await page.evaluate(() => {
      const content = document.querySelector('.layout-content');
      const cTop = content ? content.getBoundingClientRect().top : 0;
      const alerts = document.querySelectorAll('.ant-alert').length;
      const customBanners = document.querySelectorAll('.value-banner,.drag-hint,.obs-note,.deliv-readonly,.alert-red-note,.stage-audit-bar,.ai-auto-note,[class*="banner"]').length;
      const cards = document.querySelectorAll('.ant-card').length;
      const firstTable = document.querySelector('.ant-table');
      const firstTableTop = firstTable ? Math.round(firstTable.getBoundingClientRect().top - cTop) : null;
      const title = document.querySelector('.page-title');
      const sub = document.querySelector('.page-sub');
      return {
        alerts, customBanners, cards, firstTableTop,
        title: title ? title.textContent.trim() : null,
        subLen: sub ? sub.textContent.trim().length : 0,
        sub: sub ? sub.textContent.trim().slice(0, 30) : null,
        h1: document.querySelectorAll('h1').length, h2: document.querySelectorAll('h2').length,
        buttons: document.querySelectorAll('.ant-btn').length,
        links: document.querySelectorAll('a').length,
      };
    });
    console.log(name.padEnd(16), JSON.stringify(m));
  }
  await browser.close();
})();
