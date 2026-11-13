/* v1.2 第二遍：真实数据下的留痕卡 / 签名条 / 徽标三态 浏览器实测 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const BASE = process.env.BASE || 'http://127.0.0.1:8080';
const OUT = __dirname;
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const RID = process.env.RID || '370556752437248';
const results = [];
const rec = (c, pass, d) => { results.push({ case: c, pass, detail: d }); console.log(`${pass ? 'PASS' : 'FAIL'}  ${c}  ${JSON.stringify(d)}`); };

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, channel: 'msedge', args: ['--no-sandbox'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  const consoleMsgs = [];
  page.on('console', (m) => { if (m.type() === 'error' || m.type() === 'warning') consoleMsgs.push(m.text().slice(0, 200)); });

  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input#username, input[name="username"]', 'admin');
  await page.fill('input#password, input[name="password"], input[type="password"]', '123456');
  await page.click('button[type="submit"], button:has-text("登录")');
  await page.waitForFunction(() => !location.pathname.includes('/login'), { timeout: 20000 });

  // 徽标
  for (const vp of [{ k: '1440', w: 1440, h: 900 }, { k: '2048', w: 2048, h: 1152 }, { k: '2560', w: 2560, h: 1440 }]) {
    await page.setViewportSize({ width: vp.w, height: vp.h });
    await page.goto(BASE + '/requirements', { waitUntil: 'networkidle' });
    await page.waitForTimeout(600);
    const b = await page.evaluate(() => {
      const el = document.querySelector('[data-testid="ai-mode-badge"], .ai-mode-badge');
      if (!el) return null;
      const r = el.getBoundingClientRect();
      const cs = getComputedStyle(el);
      return { text: (el.innerText || '').replace(/\s+/g, ' ').trim(), h: Math.round(r.height), w: Math.round(r.width),
        fontSize: cs.fontSize, whiteSpace: cs.whiteSpace, bg: cs.backgroundColor, fg: cs.color,
        clipped: el.scrollWidth > el.clientWidth + 1 || el.scrollHeight > el.clientHeight + 1 };
    });
    rec(`${vp.k} 徽标实测`, !!b && b.h === 22 && !b.clipped, b);
    await page.screenshot({ path: path.join(OUT, `badge-${vp.k}.png`), clip: { x: 0, y: 0, width: vp.w, height: 120 } });
  }

  // 需求详情：留痕卡
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto(`${BASE}/requirements/${RID}`, { waitUntil: 'networkidle' });
  await page.waitForTimeout(1200);
  await page.click('.ant-tabs-tab:has-text("操作记录")');
  await page.waitForTimeout(1500);
  const card = await page.evaluate(() => {
    const cs = [...document.querySelectorAll('.ant-card')];
    const c = cs.find((x) => (x.innerText || '').includes('AI 执行留痕'));
    if (!c) return null;
    const heads = [...c.querySelectorAll('thead th')].map((t) => (t.innerText || '').trim()).filter(Boolean);
    const rows = [...c.querySelectorAll('tbody tr.ant-table-row')].map((tr) =>
      [...tr.querySelectorAll('td')].map((td) => (td.innerText || '').replace(/\s+/g, ' ').trim()));
    const pag = c.querySelector('.ant-pagination');
    return {
      found: true, heads, rows,
      rowCount: rows.length,
      total: pag ? (pag.querySelector('.ant-pagination-total-text') || {}).innerText : null,
      pagItemH: [...new Set([...c.querySelectorAll('li.ant-pagination-item')].map((i) => Math.round(i.getBoundingClientRect().height)))],
      text: (c.innerText || '').replace(/\s+/g, ' ').slice(0, 600),
    };
  });
  rec('留痕卡渲染出真实执行记录（非空态）', !!card && card.rowCount > 0, card && { rowCount: card.rowCount, heads: card.heads, total: card.total });
  if (card && card.heads.length) {
    const need = ['阶段', '模型', '输入', '输出', '耗时', 'Skill'];
    rec('留痕卡表头含 H1–H4 列', need.every((k) => card.heads.some((h) => h.includes(k))), { heads: card.heads });
    const flat = (card.rows[0] || []).join(' | ');
    rec('H1 模型名显示 deepseek-flash', flat.includes('deepseek-flash'), { row0: card.rows[0] });
    rec('H2 token 两列有值', card.rows[0] && card.rows[0].some((c) => /\d/.test(c) && c.includes('350')) && card.rows[0].some((c) => c.includes('3,979') || c.includes('3979')), { row0: card.rows[0] });
    rec('H3 耗时 ≥300ms（22.6s）', flat.includes('22.6') || /2[0-9]\.[0-9]s/.test(flat), { row0: card.rows[0] });
    rec('H4 skillCode@version 一致', flat.includes('spec_writing') && flat.includes('1.0.0'), { row0: card.rows[0] });
    rec('留痕卡分页 item 32px', card.pagItemH.every((h) => h === 32), { h: card.pagItemH });
  }
  await page.screenshot({ path: path.join(OUT, 'executions-card-1440.png'), fullPage: false });

  // 签名条：② 需规生成面板
  await page.click('.ant-tabs-tab:has-text("阶段内容")').catch(() => {});
  await page.waitForTimeout(800);
  const sig = await page.evaluate(() => {
    const cand = [...document.querySelectorAll('div, span')].filter((e) => (e.innerText || '').includes('真实生成') && e.children.length < 12);
    const el = cand.sort((a, b) => a.innerText.length - b.innerText.length)[0];
    if (!el) return null;
    const r = el.getBoundingClientRect();
    return { text: (el.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 300), h: Math.round(r.height), w: Math.round(r.width) };
  });
  rec('② 面板签名条含五要素', !!sig && /deepseek-flash/.test(sig.text) && /tokens/.test(sig.text) && /spec_writing@1\.0\.0/.test(sig.text), sig);
  await page.screenshot({ path: path.join(OUT, 'signature-1440.png'), fullPage: false });

  fs.writeFileSync(path.join(OUT, 'part2-results.json'), JSON.stringify({ results, consoleMsgs }, null, 2));
  const pass = results.filter((r) => r.pass).length;
  console.log(`\n==== ${pass}/${results.length} PASS ====`);
  await browser.close();
})().catch((e) => { console.error(e); process.exit(2); });
