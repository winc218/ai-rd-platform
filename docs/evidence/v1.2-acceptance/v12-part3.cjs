/* v1.2 第三遍：签名条（data-testid 定位）+ ①③⑪ 面板 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const BASE = process.env.BASE || 'http://127.0.0.1:8080';
const OUT = __dirname;
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const results = [];
const rec = (c, pass, d) => { results.push({ case: c, pass, detail: d }); console.log(`${pass ? 'PASS' : 'FAIL'}  ${c}  ${JSON.stringify(d)}`); };

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, channel: 'msedge', args: ['--no-sandbox'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input#username, input[name="username"]', 'admin');
  await page.fill('input#password, input[name="password"], input[type="password"]', '123456');
  await page.click('button[type="submit"], button:has-text("登录")');
  await page.waitForFunction(() => !location.pathname.includes('/login'), { timeout: 20000 });

  // 遍历若干需求 × 阶段轨，找签名条
  const reqs = await page.evaluate(async () => {
    const t = localStorage.getItem('aird_token');
    const r = await fetch('/api/v1/requirements', { headers: { Authorization: 'Bearer ' + t } });
    return (await r.json()).data.map((x) => ({ id: x.id, status: x.status, title: x.title }));
  });

  const found = [];
  for (const rq of reqs) {
    await page.goto(`${BASE}/requirements/${rq.id}`, { waitUntil: 'networkidle' });
    await page.waitForTimeout(1000);
    const stageTabs = await page.$$eval('.ant-tabs-tab', (els) => els.map((e) => (e.innerText || '').trim()));
    const bars = await page.evaluate(() => [...document.querySelectorAll('[data-testid="artifact-signature"]')].map((el) => ({
      mode: el.getAttribute('data-signature-mode'),
      text: (el.innerText || '').replace(/\s+/g, ' ').trim(),
      h: Math.round(el.getBoundingClientRect().height),
      w: Math.round(el.getBoundingClientRect().width),
    })));
    if (bars.length) found.push({ id: rq.id, status: rq.status, bars });
  }
  rec('需求详情页存在签名条', found.length > 0, { count: found.length, sample: found.slice(0, 2) });

  const realBar = found.flatMap((f) => f.bars).find((b) => b.mode === 'REAL');
  rec('存在 REAL 态签名条', !!realBar, realBar || { all: found.flatMap((f) => f.bars).slice(0, 3) });
  if (realBar) {
    rec('REAL 签名含模型名', realBar.text.includes('deepseek-flash'), { text: realBar.text });
    rec('REAL 签名含 token 数', /输入\s*[\d,]+\s*\/\s*输出\s*[\d,]+/.test(realBar.text), { text: realBar.text });
    rec('REAL 签名含耗时', /\d+(\.\d+)?\s*s/.test(realBar.text), { text: realBar.text });
    rec('REAL 签名含 skillCode@version', /@\d+\.\d+\.\d+/.test(realBar.text), { text: realBar.text });
    rec('REAL 签名单行不溢出', realBar.h <= 40, { h: realBar.h, w: realBar.w });
  }

  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto(`${BASE}/requirements/370556752437248`, { waitUntil: 'networkidle' });
  await page.waitForTimeout(1200);
  await page.screenshot({ path: path.join(OUT, 'detail-full-1440.png'), fullPage: false });

  // 阶段轨 ①..⑪ 是否可见
  const rail = await page.evaluate(() => {
    const els = [...document.querySelectorAll('.stage-rail, .rd-stage-rail, .stage-track, .ant-steps')];
    const circles = [...document.querySelectorAll('*')].filter((e) => e.children.length === 0 && /^[①②③④⑤⑥⑦⑧⑨⑩⑪]$/.test((e.innerText || '').trim()));
    return { railFound: els.length > 0, circledCount: new Set(circles.map((c) => c.innerText.trim())).size, circled: [...new Set(circles.map((c) => c.innerText.trim()))] };
  });
  rec('详情页阶段轨 11 个圈号可见', rail.circledCount === 11, rail);

  fs.writeFileSync(path.join(OUT, 'part3-results.json'), JSON.stringify({ results, found }, null, 2));
  const pass = results.filter((r) => r.pass).length;
  console.log(`\n==== ${pass}/${results.length} PASS ====`);
  await browser.close();
})().catch((e) => { console.error(e); process.exit(2); });
